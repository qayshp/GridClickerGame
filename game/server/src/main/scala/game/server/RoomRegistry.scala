package game.server

import cats.effect.*
import cats.effect.std.{Mutex, Queue}
import cats.syntax.all.*
import game.shared.*
import upickle.default.*
import java.util.UUID
import scala.concurrent.duration.*

final case class RoomSettings(
  maxPlayers: Int = RoomCode.MaxPlayers,
  tickRate: Int = 1,
  reconnectTtlMs: Long = 5.minutes.toMillis,
  hostGraceMs: Long = 60.seconds.toMillis,
  idleRoomMs: Long = 10.minutes.toMillis,
  heartbeatTimeoutMs: Long = 30.seconds.toMillis,
  ratePerSecond: Int = 20,
  rateBurst: Int = 40,
  rateClosePerSecond: Int = 100
)

final case class RoomMember(connId: String, name: String, joinedAtMs: Long, lastSeenMs: Long)

final case class RoomMeta(
  hostId: Option[String] = None,
  hostAwaySinceMs: Option[Long] = None,
  members: Map[String, RoomMember] = Map.empty,
  away: Map[String, Long] = Map.empty,
  tokens: Map[String, String] = Map.empty,
  emptySinceMs: Option[Long] = None
)

final case class RoomEntry(room: Room, pump: Fiber[IO, Throwable, Unit])

final case class RoomHealth(
  status: String,
  rooms: Int,
  connections: Int,
  players: Int,
  tickLagMs: Long,
  build: String = "unknown"
) derives ReadWriter

/**
 * One private room: a shared GameState plus its connections, host and
 * reconnect tokens. All membership changes are serialised by one mutex so a
 * fast refresh cannot race its own old socket's close handler.
 */
final class Room private (
  val code: String,
  val game: GameState,
  settings: RoomSettings,
  metaRef: Ref[IO, RoomMeta],
  outboxesRef: Ref[IO, Map[String, Room.Outbox]],
  mutex: Mutex[IO],
  clock: IO[Long],
  log: String => IO[Unit]
):
  import Room.*

  private def broadcastRaw(json: String): IO[Unit] =
    outboxesRef.get.flatMap(_.values.toList.parTraverse_(_.tryOffer(Some(json)).void))

  private def broadcast(msg: ServerMsg): IO[Unit] = broadcastRaw(write(msg))

  private def pump(frames: Queue[IO, Option[String]]): IO[Unit] =
    frames.take.flatMap {
      case Some(raw) =>
        val step = IO(read[ServerState](raw)).flatMap(state => broadcastRaw(write[ServerMsg](ServerMsg.State(state))))
        step.handleErrorWith(err => log(s"[room $code] bad frame: ${err.getMessage}")) *> pump(frames)
      case None => IO.unit
    }

  private def sendTo(connId: String, msg: ServerMsg): IO[Unit] =
    outboxesRef.get.flatMap(_.get(connId).traverse_(_.tryOffer(Some(write(msg))).void))

  /** Remove bodies whose reconnect window has ended. */
  private def evictAwayLocked(now: Long): IO[Unit] =
    metaRef.get.flatMap { meta =>
      val expired = meta.away.collect { case (pid, since) if now - since > settings.reconnectTtlMs => pid }.toList
      expired.traverse_ { pid =>
        for
          dropped <- metaRef.modify { m =>
            if m.away.get(pid).exists(since => now - since > settings.reconnectTtlMs) then
              val wasHost = m.hostId.contains(pid)
              val updated = m.copy(
                away = m.away - pid,
                tokens = m.tokens.filterNot(_._2 == pid),
                hostId = if wasHost then None else m.hostId,
                hostAwaySinceMs = if wasHost then None else m.hostAwaySinceMs
              )
              (updated, true)
            else (m, false)
          }
          _ <- if dropped then game.removePlayer(pid) *> log(s"[room $code] evict $pid") else IO.unit
        yield ()
      }
    }

  private def leaveLocked(connId: String, now: Long): IO[Unit] =
    for
      meta <- metaRef.get
      member = meta.members.find(_._2.connId == connId)
      removedOutbox <- outboxesRef.modify(m => (m - connId, m.get(connId)))
      _ <- removedOutbox.traverse_(close)
      _ <- member match
        case None => IO.unit
        case Some((playerId, _)) =>
          val remaining = meta.members - playerId
          val next = meta.copy(
            members = remaining,
            away = meta.away + (playerId -> now),
            hostAwaySinceMs =
              if meta.hostId.contains(playerId) then meta.hostAwaySinceMs.orElse(Some(now))
              else meta.hostAwaySinceMs,
            emptySinceMs = if remaining.isEmpty then meta.emptySinceMs.orElse(Some(now)) else None
          )
          metaRef.set(next) *>
            game.disconnect(connId, keepGuests = true) *>
            log(s"[room $code] leave $playerId")
    yield ()

  private def timeoutSilentLocked(now: Long): IO[Unit] =
    metaRef.get.flatMap { meta =>
      val silent = meta.members.collect {
        case (_, m) if now - m.lastSeenMs > settings.heartbeatTimeoutMs => m.connId
      }.toList
      silent.traverse_ { cid =>
        log(s"[room $code] heartbeat timeout $cid") *> leaveLocked(cid, now)
      }
    }

  private def transferHostIfNeededLocked(now: Long): IO[Unit] =
    metaRef.get.flatMap { meta =>
      meta.hostAwaySinceMs match
        case Some(since) if now - since >= settings.hostGraceMs =>
          val hostPresent = meta.hostId.exists(meta.members.contains)
          if hostPresent then metaRef.update(_.copy(hostAwaySinceMs = None))
          else
            meta.members.minByOption(_._2.joinedAtMs) match
              case Some((newHost, _)) =>
                metaRef.update(m => m.copy(hostId = Some(newHost), hostAwaySinceMs = None)) *>
                  log(s"[room $code] host -> $newHost") *> broadcast(ServerMsg.HostChanged(newHost))
              case None => IO.unit
        case _ => IO.unit
    }

  def join(outbox: Outbox, connId: String, msg: ClientMsg.Join): IO[Either[ServerMsg.Error, ServerMsg.Welcome]] =
    mutex.lock.surround {
      val requested = RoomCode.normalize(msg.room)
      if msg.version != ProtocolVersion then
        IO.pure(Left(ServerMsg.Error(ErrorCodes.VersionMismatch, "Update the page to join this server.")))
      else if requested.nonEmpty && requested != code then
        IO.pure(Left(ServerMsg.Error(ErrorCodes.BadRoom, "Room code does not match this room.")))
      else
        for
          now  <- clock
          _    <- evictAwayLocked(now)
          meta <- metaRef.get
          resumePid = Option(msg.resumeToken).filter(_.nonEmpty).flatMap(meta.tokens.get)
            .filter(pid => meta.members.contains(pid) || meta.away.contains(pid))
          playerId =
            if msg.userId.nonEmpty then msg.userId
            else resumePid.getOrElse(Option(msg.clientId).filter(_.nonEmpty).getOrElse(connId))
          known  = meta.members.contains(playerId) || meta.away.contains(playerId)
          used   = meta.members.size + meta.away.size
          result <-
            if !known && used >= settings.maxPlayers then
              IO.pure(Left(ServerMsg.Error(ErrorCodes.RoomFull, s"Room $code is full (${settings.maxPlayers} players).")))
            else
              for
                // A second tab or a fast refresh replaces the earlier socket for the same player.
                _ <- meta.members.get(playerId).map(_.connId).filter(_ != connId) match
                  case Some(oldConn) =>
                    outboxesRef.modify(m => (m - oldConn, m.get(oldConn))).flatMap {
                      case Some(q) => close(q)
                      case None    => IO.unit
                    }.flatTap(_ => game.disconnect(oldConn, keepGuests = true))
                  case None => IO.unit
                hostStillHere = meta.hostId.exists(id => meta.members.contains(id) || meta.away.contains(id))
                baseHost      = if hostStillHere then meta.hostId else None
                newHost       = baseHost.getOrElse(playerId)
                joinedAt      = meta.members.get(playerId).map(_.joinedAtMs).getOrElse(now)
                token         = UUID.randomUUID().toString.replace("-", "").take(32)
                next = meta.copy(
                  hostId = Some(newHost),
                  hostAwaySinceMs =
                    if baseHost.contains(playerId) || baseHost.isEmpty then None
                    else meta.hostAwaySinceMs,
                  members = meta.members.updated(playerId, RoomMember(connId, safeName(msg.name), joinedAt, now)),
                  away = meta.away - playerId,
                  tokens = meta.tokens.filterNot(_._2 == playerId) + (token -> playerId),
                  emptySinceMs = None
                )
                _ <- metaRef.set(next)
                _ <- game.connect(connId).void
                _ <- game.handle(connId, msg.copy(clientId = playerId, room = code))
                welcome = ServerMsg.Welcome(code, playerId, newHost, settings.tickRate, token)
                _ <- outbox.tryOffer(Some(write[ServerMsg](welcome))).void
                _ <- outboxesRef.update(_ + (connId -> outbox))
                state <- game.currentState
                _ <- outbox.tryOffer(Some(write[ServerMsg](ServerMsg.State(state)))).void
                _ <- log(s"[room $code] ${if known then "rejoin" else "join"} $playerId")
              yield Right(welcome)
        yield result
    }

  /** Run when a socket closes. Keeps the body for the reconnect window. */
  def leave(connId: String): IO[Unit] =
    clock.flatMap(now => mutex.lock.surround(leaveLocked(connId, now)))

  /** Remember that a connection is alive; the heartbeat timeout uses this. */
  def touch(connId: String): IO[Unit] =
    clock.flatMap { now =>
      metaRef.update { m =>
        m.members.find(_._2.connId == connId) match
          case Some((pid, member)) => m.copy(members = m.members.updated(pid, member.copy(lastSeenMs = now)))
          case None                => m
      }
    }

  def isHostConnection(connId: String): IO[Boolean] =
    metaRef.get.map(m => m.hostId.exists(h => m.members.get(h).exists(_.connId == connId)))

  /** Client messages after a successful join. Reset stays host-only. */
  def handleMessage(connId: String, msg: ClientMsg): IO[Unit] = msg match
    case ClientMsg.Join(_, _, _, _, _, _, _) => IO.unit
    case ClientMsg.Reset() =>
      isHostConnection(connId).flatMap {
        case true  => touch(connId) *> game.handle(connId, msg)
        case false => sendTo(connId, ServerMsg.Error(ErrorCodes.NotHost, "Only the host can reset the room."))
      }
    case other => touch(connId) *> game.handle(connId, other)

  def housekeeping: IO[Unit] =
    clock.flatMap { now =>
      mutex.lock.surround {
        // Promote a new host before the away host's reconnect window expires,
        // otherwise eviction would clear the host with nobody promoted.
        timeoutSilentLocked(now) *> transferHostIfNeededLocked(now) *> evictAwayLocked(now)
      }
    }

  def tickIfActive: IO[Unit] =
    hasMembers.flatMap(active => if active then game.tick() else IO.unit)

  def hasMembers: IO[Boolean] = metaRef.get.map(_.members.nonEmpty)
  def connectionCount: IO[Int] = metaRef.get.map(_.members.size)
  def host: IO[Option[String]] = metaRef.get.map(_.hostId)
  def awayPlayers: IO[Set[String]] = metaRef.get.map(_.away.keySet)
  def connectionIds: IO[Set[String]] = metaRef.get.map(_.members.values.map(_.connId).toSet)

  def healthCounts: IO[(Int, Int)] =
    for
      meta <- metaRef.get
      ps   <- game.playersSnapshot
    yield (meta.members.size, ps.size)

  /** True once the room has had no connections for the idle timeout. */
  def dropIfIdle: IO[Boolean] =
    clock.flatMap { now =>
      mutex.lock.surround {
        metaRef.get.map(m => m.members.isEmpty && m.emptySinceMs.exists(t => now - t >= settings.idleRoomMs))
      }
    }

object Room:
  type Outbox = Queue[IO, Option[String]]

  /**
   * Ask the socket writer to stop. If the bounded outbox is full, drop its
   * oldest frames so the close marker always has room.
   */
  def close(outbox: Outbox): IO[Unit] =
    outbox.tryOffer(None).flatMap {
      case true  => IO.unit
      case false => outbox.tryTake *> close(outbox)
    }

  def safeName(raw: String): String =
    raw.take(12).trim match
      case "" => "Player"
      case n  => n

  private[server] def create(
    code: String,
    settings: RoomSettings,
    clock: IO[Long],
    log: String => IO[Unit]
  ): IO[(Room, Fiber[IO, Throwable, Unit])] =
    for
      now      <- clock
      meta     <- Ref.of[IO, RoomMeta](RoomMeta(emptySinceMs = Some(now)))
      outboxes <- Ref.of[IO, Map[String, Outbox]](Map.empty)
      mutex    <- Mutex[IO]
      game     <- GameState.make(PlayerStore.noop, roomOnly = true)
      frames   <- game.connect("__room__")
      room      = new Room(code, game, settings, meta, outboxes, mutex, clock, log)
      pump     <- room.pump(frames).handleErrorWith(err => log(s"[room $code] pump stopped: ${err.getMessage}")).start
    yield (room, pump)

/** All private rooms on this server: one shared 1 Hz tick and idle cleanup. */
final class RoomRegistry private (
  roomsRef: Ref[IO, Map[String, RoomEntry]],
  createMutex: Mutex[IO],
  lastTickMsRef: Ref[IO, Long],
  settings: RoomSettings,
  clock: IO[Long],
  log: String => IO[Unit],
  val build: String
):
  /** Callers must hold `createMutex`, so joins and idle drops never overtake each other. */
  private def getOrCreateLocked(code: String): IO[Room] =
    roomsRef.get.flatMap { rooms =>
      rooms.get(code) match
        case Some(entry) => IO.pure(entry.room)
        case None =>
          Room.create(code, settings, clock, log).flatMap { case (room, pump) =>
            roomsRef.update(_ + (code -> RoomEntry(room, pump))) *> log(s"[room $code] created").as(room)
          }
    }

  def getOrCreate(rawCode: String): IO[Room] =
    val code = RoomCode.normalize(rawCode)
    createMutex.lock.surround(getOrCreateLocked(code))

  /**
   * Look up or create the room and join it under one registry lock. Idle-room
   * removal takes the same lock, so a join can never land in a room that is
   * dropped from the registry in the same instant.
   */
  def join(
    rawCode: String,
    outbox: Room.Outbox,
    connId: String,
    msg: ClientMsg.Join
  ): IO[(Room, Either[ServerMsg.Error, ServerMsg.Welcome])] =
    val code = RoomCode.normalize(rawCode)
    createMutex.lock.surround {
      getOrCreateLocked(code).flatMap(room => room.join(outbox, connId, msg).map(result => (room, result)))
    }

  def room(rawCode: String): IO[Option[Room]] =
    roomsRef.get.map(_.get(RoomCode.normalize(rawCode)).map(_.room))

  /** Advance every room that has at least one connected player. */
  def tickAll: IO[Unit] =
    for
      started <- IO.monotonic
      entries <- roomsRef.get
      _ <- entries.values.toList.traverse_ { entry =>
             entry.room.tickIfActive.handleErrorWith(e => log(s"[room ${entry.room.code}] tick error: ${e.getMessage}"))
           }
      finished <- IO.monotonic
      _ <- lastTickMsRef.set((finished - started).toMillis.max(0L))
    yield ()

  /** Per-room timers, then drop rooms that stayed empty for ten minutes. */
  def housekeeping: IO[Unit] =
    for
      entries <- roomsRef.get
      _ <- entries.values.toList.traverse_ { entry =>
             entry.room.housekeeping.handleErrorWith(e =>
               log(s"[room ${entry.room.code}] housekeeping error: ${e.getMessage}")
             )
           }
      _ <- createMutex.lock.surround {
             roomsRef.get.flatMap { current =>
               current.toList.traverse_ { case (code, entry) =>
                 entry.room.dropIfIdle.flatMap { drop =>
                   if drop then
                     roomsRef.modify(m => (m - code, m.get(code))).flatMap {
                       case Some(removed) => removed.pump.cancel *> log(s"[room $code] idle timeout, dropped")
                       case None          => IO.unit
                     }
                   else IO.unit
                 }
               }
             }
           }
    yield ()

  def health: IO[RoomHealth] =
    for
      entries <- roomsRef.get
      counts  <- entries.values.toList.traverse(_.room.healthCounts)
      lag     <- lastTickMsRef.get
    yield RoomHealth("ok", entries.size, counts.map(_._1).sum, counts.map(_._2).sum, lag, build)

  /** Start the shared 1 Hz tick and the 5 s housekeeping loop. */
  def runLoops: IO[Unit] =
    for
      _ <- (IO.sleep(1.second) *> tickAll.handleErrorWith(e => log(s"[tick] error: ${e.getMessage}"))).foreverM.start
      _ <- (IO.sleep(5.seconds) *> housekeeping.handleErrorWith(e => log(s"[housekeeping] error: ${e.getMessage}"))).foreverM.start
    yield ()

object RoomRegistry:
  /** Build stamp from the environment, passed as a Docker build argument on deploy. */
  val defaultBuild: String =
    sys.env.get("PIXEL_GRID_BUILD").map(_.trim).filter(_.nonEmpty).getOrElse("unknown")

  def apply(
    settings: RoomSettings = RoomSettings(),
    clock: IO[Long] = IO.realTime.map(_.toMillis),
    log: String => IO[Unit] = (line: String) => IO.println(line),
    build: String = defaultBuild
  ): IO[RoomRegistry] =
    for
      rooms <- Ref.of[IO, Map[String, RoomEntry]](Map.empty)
      mutex <- Mutex[IO]
      lag   <- Ref.of[IO, Long](0L)
    yield new RoomRegistry(rooms, mutex, lag, settings, clock, log, build)
