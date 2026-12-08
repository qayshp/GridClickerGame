package game.client

import cats.effect.IO
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import game.shared.*
import upickle.default.write
import scala.concurrent.duration.*
import scala.scalajs.js

/**
 * Serverless practice mode: runs the shared authoritative simulation in the browser,
 * with two bots on the board. Used when no game server is reachable.
 */
final class SoloSession(
  playerName: String,
  onFrame: String => Unit,
  prestige: Int = 0,
  debugTick: Int = 0,
  debugPoints: Int = 0,
  debugAt: Option[(Int, Int)] = None,
  resume: Option[RunSnapshot] = None,
  onSave: String => Unit = _ => ()
):
  private val connId = "solo"
  private var game: GameState = null
  private var paused = false
  private var speed  = 1

  def setPaused(value: Boolean): Unit = paused = value
  def isPaused: Boolean = paused
  def currentSpeed: Int = speed
  def cycleSpeed(): Int =
    speed = if speed >= 3 then 1 else speed + 1
    speed

  /** Persist the whole run so a refresh can offer to resume it. */
  private def save(gs: GameState): IO[Unit] =
    gs.snapshot.flatMap { snapshot =>
      IO(onSave(write(snapshot)))
        .handleErrorWith(e => IO(js.Dynamic.global.console.warn("Autosave failed:", e.toString)))
    }

  def saveNow(): Unit =
    val gs = game
    if gs != null then save(gs).unsafeRunAndForget()

  /** Solo-only tick loop so practice can be paused and sped up. */
  private def tickLoop(gs: GameState): IO[Nothing] =
    IO.defer {
      IO.sleep((1000 / speed).millis) *>
        IO.defer(if paused then IO.unit else gs.tick() *> save(gs))
    }.foreverM

  def start(): Unit =
    val boot =
      for
        gs     <- GameState.make(PlayerStore.noop)
        frames <- gs.connect(connId)
        _      <- gs.handle(connId, ClientMsg.Join(playerName, connId, "", prestige))
        _      <- resume.fold(
                    (if debugTick > 0 then gs.debugFastForward(debugTick) else IO.unit) *>
                      (debugAt match
                        case Some((x, y)) => gs.debugPlace(connId, x, y)
                        case None         => IO.unit) *>
                      (if debugPoints > 0 then gs.debugGrant(connId, debugPoints) else IO.unit)
                  )(gs.restore)
        _      <- addBot(gs, "bot-nova", "Nova")
        _      <- addBot(gs, "bot-rex", "Rex")
        _      <- tickLoop(gs).start
        _      <- botLoop(gs, "bot-nova").start
        _      <- botLoop(gs, "bot-rex").start
      yield (gs, frames)

    boot
      .flatMap { case (gs, frames) =>
        IO {
          game = gs
          pump(frames).unsafeRunAndForget()
        } *> save(gs)
      }
      .unsafeRunAndForget()

  def send(msg: ClientMsg): Unit =
    val gs = game
    if gs != null then gs.handle(connId, msg).flatMap(_ => save(gs)).unsafeRunAndForget()

  private def addBot(gs: GameState, id: String, name: String): IO[Unit] =
    gs.connect(id) *> gs.handle(id, ClientMsg.Join(name, id, "")).void

  private def pump(frames: Queue[IO, Option[String]]): IO[Unit] =
    frames.take.flatMap {
      case Some(json) =>
        IO(onFrame(json))
          .handleErrorWith(e => IO(js.Dynamic.global.console.error("Solo frame failed:", e.toString)))
          .flatMap(_ => pump(frames))
      case None => IO.unit
    }

  /** Bots buy the cheap upgrades whenever they can afford them, so the board keeps progressing. */
  private def botLoop(gs: GameState, id: String): IO[Nothing] =
    (IO.sleep(3.seconds) *> gs.playersSnapshot.flatMap { ps =>
      ps.get(id) match
        case Some(p) if p.online && !paused =>
          val wants = List("pathfinder", "sprint", "bounty", "ward", "aura", "feast", "blink", "sprint2", "ward2", "magnet2")
          wants.find(u => !p.upgrades.contains(u) && p.points >= Rules.UPGRADE_COSTS(u)) match
            case Some(u) => gs.handle(id, ClientMsg.BuyUpgrade(u))
            case None if p.points >= Rules.overclockCost(p.overclock) =>
              gs.handle(id, ClientMsg.BuyUpgrade("overclock"))
            case None => IO.unit
        case _ => IO.unit
    }).foreverM
