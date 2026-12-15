package game.shared

import cats.effect.*
import cats.effect.std.*
import cats.syntax.all.*
import game.shared.Rules.*
import upickle.default.*
import scala.util.Random
import scala.concurrent.duration.*

val PLAYER_COLORS = Vector(
  "#e74c3c", "#3498db", "#2ecc71", "#f39c12",
  "#9b59b6", "#1abc9c", "#e67e22", "#e91e63",
  "#00bcd4", "#ff5722", "#8bc34a", "#673ab7"
)

def openCells: Vector[(Int, Int)] =
  (for
    x <- (0 until GRID_W).toVector
    y <- (0 until GRID_H).toVector
    if !Rules.isWall(x, y)
  yield (x, y))

def spawnOne(players: Map[String, Player], food: Set[(Int, Int)]): Option[(Int, Int)] =
  val occupied = players.values.map(p => (p.x, p.y)).toSet ++ food
  val free = openCells.filterNot(occupied.contains)
  if free.isEmpty then None
  else Some(free(Random.nextInt(free.size)))

def initialFood(n: Int): Set[(Int, Int)] =
  val rng = Random
  var s = Set.empty[(Int, Int)]
  var attempts = 0
  while s.size < n && attempts < n * 20 do
    val x = rng.nextInt(GRID_W)
    val y = rng.nextInt(GRID_H)
    if !Rules.isWall(x, y) then s += ((x, y))
    attempts += 1
  s

// Returns (dx, dy) stepping toward the nearest food pellet
def dirTowardFood(p: Player, food: Set[(Int, Int)], dirs: Vector[(Int, Int)]): (Int, Int) =
  val open = dirs.filter(d => Rules.isOpen(p.x + d._1, p.y + d._2))
  if open.isEmpty then (0, 0)
  else if food.isEmpty then open(Random.nextInt(open.size))
  else
    val nearest = food.minBy(f => Math.abs(f._1 - p.x) + Math.abs(f._2 - p.y))
    open.minBy { d =>
      Math.abs(nearest._1 - (p.x + d._1)) + Math.abs(nearest._2 - (p.y + d._2))
    }

private case class ConnectionPlayer(playerId: String, userId: Option[String])
private case class ScheduledSave(
  userId: String,
  player: Player,
  previous: Option[Deferred[IO, Unit]],
  completion: Deferred[IO, Unit]
)

class GameState(
  store:         PlayerStore,
  // Room mode sends snapshots to the server's single room queue; the
  // per-connection queues stay empty (they only mark live connections).
  roomOnly:      Boolean,
  playersRef:    Ref[IO, Map[String, Player]],
  connsRef:      Ref[IO, Map[String, Queue[IO, Option[String]]]],
  connPlayersRef: Ref[IO, Map[String, ConnectionPlayer]],
  lifecycleMutex: Mutex[IO],
  saveTailsRef:   Ref[IO, Map[String, Deferred[IO, Unit]]],
  colorIdxRef:   Ref[IO, Int],
  foodRef:       Ref[IO, Set[(Int, Int)]],
  eatenRef:      Ref[IO, List[(Int, Int)]],
  wanderRef:     Ref[IO, List[(Int, Int)]],
  monstersRef:   Ref[IO, List[Monster]],
  tickCountRef:  Ref[IO, Int],
  statsRef:      Ref[IO, RunStats],
  claimedRef:    Ref[IO, Set[String]]
):
  private val DIRS = Vector((0,-1),(0,1),(-1,0),(1,0))

  /** The full board snapshot that a browser renders. */
  def currentState: IO[ServerState] =
    for
      ps       <- playersRef.get
      food     <- foodRef.get
      eaten    <- eatenRef.get
      wandered <- wanderRef.get
      monsters <- monstersRef.get
      ticks    <- tickCountRef.get
      stats    <- statsRef.get
      wave      = waveAt(ticks)
    yield ServerState(
      ps,
      food.map(p => FoodPos(p._1, p._2)).toList,
      eaten.map(p => FoodPos(p._1, p._2)),
      wandered.map(p => FoodPos(p._1, p._2)),
      monsters,
      ticks,
      wave,
      modifierFor(wave),
      Objectives.forStats(stats.copy(wave = wave))
    )

  private def broadcastCurrent(): IO[Unit] =
    for
      state <- currentState
      json   = write(state)
      conns <- connsRef.get
      queues = if roomOnly then conns.get("__room__").toList else conns.values.toList
      _     <- queues.parTraverse_(_.tryOffer(Some(json)).void)
    yield ()

  def connect(connId: String): IO[Queue[IO, Option[String]]] =
    for
      q <- Queue.bounded[IO, Option[String]](256)
      _ <- connsRef.update(_ + (connId -> q))
    yield q

  private def persistScheduled(save: ScheduledSave): IO[Unit] =
    val persistLatest =
      save.previous.traverse_(_.get) *>
        saveTailsRef.get.map(_.get(save.userId).contains(save.completion)).flatMap {
          case false => IO.unit
          case true =>
            val player = save.player
            // Keep Overclock in the existing upgrades string so it survives reconnects
            // without a schema change; it is stripped again on load.
            val persistedUpgrades =
              player.upgrades ++
                (if player.overclock > 0 then Set(s"overclock:${player.overclock}") else Set.empty) ++
                (if player.prestige > 0 then Set(s"prestige:${player.prestige}") else Set.empty)
            store.save(
              save.userId,
              player.x,
              player.y,
              player.points,
              persistedUpgrades
            )
        }

    IO.uncancelable(_ => persistLatest).guarantee {
      save.completion.complete(()).void *>
        saveTailsRef.update { tails =>
          if tails.get(save.userId).contains(save.completion) then tails - save.userId
          else tails
        }
    }

  /**
   * Drop a connection. Signed-in players stay as away bodies. Set `keepGuests`
   * for rooms so a guest body can return during the reconnect window; solo
   * keeps the default of removing a guest at once.
   */
  def disconnect(connId: String, keepGuests: Boolean = false): IO[Unit] =
    IO.uncancelable { _ =>
      for
        queue <- connsRef.modify(conns => (conns - connId, conns.get(connId)))
        _     <- queue.traverse_(_.tryOffer(None).void)
        result <- lifecycleMutex.lock.surround {
                    for
                      finalConnection <- connPlayersRef.modify { connections =>
                                           val connection = connections.get(connId)
                                           val remaining  = connections - connId
                                           val isLast     = connection.filterNot { current =>
                                             remaining.values.exists(_.playerId == current.playerId)
                                           }
                                           (remaining, isLast)
                                         }
                      result <- finalConnection match
                                  case None => IO.pure((false, Option.empty[(String, Player)]))
                                  case Some(connection) =>
                                    playersRef.modify { players =>
                                      players.get(connection.playerId) match
                                        case None =>
                                          (players, (false, Option.empty[(String, Player)]))
                                        case Some(player) =>
                                          connection.userId match
                                            case Some(userId) =>
                                              val next = players.updated(
                                                connection.playerId,
                                                player.copy(online = false)
                                              )
                                              (next, (true, Some((userId, player))))
                                            case None if keepGuests =>
                                              val next = players.updated(
                                                connection.playerId,
                                                player.copy(online = false)
                                              )
                                              (next, (true, None))
                                            case None =>
                                              (players - connection.playerId, (true, None))
                                    }
                      (changed, save) = result
                      scheduled <- save.traverse { case (userId, player) =>
                                     for
                                       completion <- Deferred[IO, Unit]
                                       previous <- saveTailsRef.modify { tails =>
                                                     (tails.updated(userId, completion), tails.get(userId))
                                                   }
                                     yield ScheduledSave(userId, player, previous, completion)
                                   }
                    yield (changed, scheduled)
                  }
        (changed, scheduled) = result
        _ <- scheduled.traverse_(persistScheduled)
        _ <- if changed then broadcastCurrent() else IO.unit
      yield ()
    }

  /** Remove an offline body, for example after its reconnect window ends. */
  def removePlayer(playerId: String): IO[Boolean] =
    playersRef.modify { ps =>
      ps.get(playerId) match
        case Some(p) if !p.online => (ps - playerId, true)
        case _                    => (ps, false)
    }.flatTap(removed => if removed then broadcastCurrent() else IO.unit)

  def handle(connId: String, msg: ClientMsg): IO[Unit] = msg match
    case ClientMsg.Join(name, clientId, userId, claimedPrestige, _, _, _) =>
      val playerId = if userId.nonEmpty then userId
                     else if clientId.nonEmpty then clientId
                     else connId
      for
        alreadyLoaded <- playersRef.get.map(_.contains(playerId))
        saved         <- if alreadyLoaded then IO.pure(None) else store.load(userId)
        joined <- lifecycleMutex.lock.surround {
          for
            stillConnected <- connsRef.get.map(_.contains(connId))
            joined <- if !stillConnected then IO.pure(false)
                      else
                        for
                          _ <- connPlayersRef.update(_.updated(
                                 connId,
                                 ConnectionPlayer(playerId, Option(userId).filter(_.nonEmpty))
                               ))
                          allPlayers  <- playersRef.get
                          existing     = allPlayers.get(playerId)
                          foodNow     <- foodRef.get
                          monstersNow <- monstersRef.get
                          _ <- existing match
                                 case Some(p) =>
                                   playersRef.update(_.updated(playerId, p.copy(name = name, online = true)))
                                 case None =>
                                   for
                                     idx  <- colorIdxRef.getAndUpdate(i => (i + 1) % PLAYER_COLORS.size)
                                     color = PLAYER_COLORS(idx)
                                     safeName = name.take(12).trim match
                                       case "" => "Player"
                                       case n  => n
                                     spawnPos  = spawnOne(allPlayers, foodNow ++ monstersNow.map(m => (m.x, m.y))).getOrElse((GRID_W / 2, GRID_H / 2))
                                     savedPos  = saved.filter { s =>
                                                   allPlayers.values.forall(p => p.x != s.x || p.y != s.y) &&
                                                   !foodNow.contains((s.x, s.y)) &&
                                                   !monstersNow.exists(m => m.x == s.x && m.y == s.y)
                                                 }.map(s => (s.x, s.y))
                                     pos       = savedPos.getOrElse(spawnPos)
                                     sx        = pos._1
                                     sy        = pos._2
                                     sp        = saved.map(_.points).getOrElse(0)
                                     // A saved "overclock:<level>" token preserves the repeatable
                                     // upgrade without a database migration; strip it before play.
                                     rawUpgrades = saved.map(_.upgrades).getOrElse("").split(",").filter(_.nonEmpty).toSet
                                     savedOverclock = rawUpgrades.collectFirst {
                                       case u if u.startsWith("overclock:") => u.stripPrefix("overclock:").toIntOption
                                     }.flatten.getOrElse(0)
                                     savedPrestige = rawUpgrades.collectFirst {
                                       case u if u.startsWith("prestige:") => u.stripPrefix("prestige:").toIntOption
                                     }.flatten.getOrElse(0)
                                     // Guests report their local prestige; logged-in players
                                     // always load the value stored for their account.
                                     prestige  = Math.max(savedPrestige, if userId.isEmpty then Math.max(0, claimedPrestige) else 0)
                                     su        = rawUpgrades.filterNot(u => u.startsWith("overclock:") || u.startsWith("prestige:"))
                                     p         = Player(playerId, sx, sy, color, safeName, online = true, points = sp, upgrades = su, combo = 0, lastEatTick = -1000, lastHitTick = -1000, overclock = savedOverclock, prestige = prestige)
                                     _        <- playersRef.update(_.updated(playerId, p))
                                   yield ()
                        yield true
          yield joined
        }
        _ <- if joined then broadcastCurrent() else IO.unit
      yield ()

    case ClientMsg.Reset() =>
      reset()

    case ClientMsg.Heartbeat() =>
      IO.unit

    case ClientMsg.Dir(dx, dy) =>
      steer(connId, dx, dy)

    case ClientMsg.Dash(dx, dy) =>
      dash(connId, dx, dy)

    case ClientMsg.Prestige() =>
      prestige(connId)

    case ClientMsg.Gift(targetId) =>
      gift(connId, targetId)

    case ClientMsg.BuyUpgrade(upgradeId) =>
      for
        connPlayers <- connPlayersRef.get
        changed <- connPlayers.get(connId) match
                     case None => IO.pure(false)
                     case Some(connection) =>
                       playersRef.modify { players =>
                         players.get(connection.playerId) match
                           case Some(player) if player.online =>
                             val repeatable = upgradeId == "overclock"
                             val cost       =
                               if repeatable then overclockCost(player.overclock)
                               else UPGRADE_COSTS.getOrElse(upgradeId, Int.MaxValue)
                             val owned = !repeatable && player.upgrades.contains(upgradeId)
                             if player.points >= cost && !owned then
                               val upgraded =
                                 if repeatable then
                                   player.copy(
                                     points     = player.points - cost,
                                     overclock  = player.overclock + 1
                                   )
                                 else
                                   player.copy(
                                     points   = player.points - cost,
                                     upgrades = player.upgrades + upgradeId
                                   )
                               (players.updated(connection.playerId, upgraded), true)
                             else (players, false)
                           case _ => (players, false)
                       }
        _ <- if changed then {
             statsRef.update(s => s.copy(upgradesBought = s.upgradesBought + 1)) *>
               awardObjectives *> broadcastCurrent()
           } else IO.unit
      yield ()

  /// Manual steering: remember the direction so the next ticks follow it.
  private def steer(connId: String, dx: Int, dy: Int): IO[Unit] =
    for
      conns <- connPlayersRef.get
      tick  <- tickCountRef.get
      _ <- conns.get(connId) match
             case None => IO.unit
             case Some(connection) =>
               val (sx, sy) = Rules.normalizeDir(dx, dy)
               playersRef.update { players =>
                 players.get(connection.playerId) match
                   case Some(p) if p.online =>
                     players.updated(
                       connection.playerId,
                       p.copy(steerDx = sx, steerDy = sy, steerTick = tick)
                     )
                   case _ => players
               }
    yield ()

  /// Dash: a short burst that eats what it crosses and phases through monsters.
  private def dash(connId: String, dx: Int, dy: Int): IO[Unit] =
    for
      conns <- connPlayersRef.get
      tick  <- tickCountRef.get
      started <- conns.get(connId) match
                   case None => IO.pure(Option.empty[(String, Int, Int)])
                   case Some(connection) =>
                     playersRef.modify { players =>
                       players.get(connection.playerId) match
                         case Some(p) if p.online && Rules.dashReady(p, tick) =>
                           val (sx, sy) = Rules.normalizeDir(dx, dy)
                           val dirX     = if sx == 0 && sy == 0 then 1 else sx
                           val dirY     = if sx == 0 && sy == 0 then 0 else sy
                           (players.updated(
                              connection.playerId,
                              p.copy(
                                lastDashTick = tick,
                                lastHitTick = tick,
                                steerDx = dirX,
                                steerDy = dirY,
                                steerTick = tick
                              )
                            ), Some((connection.playerId, dirX, dirY)))
                         case _ => (players, None)
                     }
      _ <- started.traverse_ { case (playerId, dirX, dirY) =>
             List.fill(Rules.DASH_STEPS)(()).traverse_(_ => movePlayer(playerId, dirX, dirY, tick))
           }
      _ <- if started.nonEmpty then {
             statsRef.update(s => s.copy(dashes = s.dashes + 1)) *>
               awardObjectives *> broadcastCurrent()
           } else IO.unit
    yield ()

  /// Prestige: trade the whole run for a permanent pellet multiplier.
  private def prestige(connId: String): IO[Unit] =
    for
      conns <- connPlayersRef.get
      changed <- conns.get(connId) match
                   case None => IO.pure(false)
                   case Some(connection) =>
                     playersRef.modify { players =>
                       players.get(connection.playerId) match
                         case Some(p) if p.online && p.points >= PRESTIGE_COST =>
                           (players.updated(
                              connection.playerId,
                              p.copy(
                                points = 0,
                                upgrades = Set.empty,
                                overclock = 0,
                                combo = 0,
                                effects = Map.empty,
                                lastEatTick = -1000,
                                prestige = p.prestige + 1
                              )
                            ), true)
                         case _ => (players, false)
                     }
      _ <- if changed then broadcastCurrent() else IO.unit
    yield ()

  /// Gift 5 points to another online player, who receives 8.
  private def gift(connId: String, targetId: String): IO[Unit] =
    for
      conns <- connPlayersRef.get
      tick  <- tickCountRef.get
      changed <- conns.get(connId) match
                   case None => IO.pure(false)
                   case Some(connection) =>
                     playersRef.modify { players =>
                       (players.get(connection.playerId), players.get(targetId)) match
                         case (Some(from), Some(to))
                             if from.online && to.online && from.id != to.id &&
                               from.points >= GIFT_COST && tick - from.lastGiftTick >= GIFT_COOLDOWN =>
                           (players
                              .updated(from.id, from.copy(points = from.points - GIFT_COST, lastGiftTick = tick))
                              .updated(to.id, to.copy(points = to.points + GIFT_VALUE)), true)
                         case _ => (players, false)
                     }
      _ <- if changed then broadcastCurrent() else IO.unit
    yield ()

  private def movePlayer(playerId: String, dx: Int, dy: Int, tick: Int): IO[Unit] =
    for
      food <- foodRef.get
      move <- playersRef.modify { players =>
                players.get(playerId) match
                  case Some(player) if player.online =>
                    val nx = (player.x + dx).max(0).min(GRID_W - 1)
                    val ny = (player.y + dy).max(0).min(GRID_H - 1)
                    if nx == player.x && ny == player.y then (players, None)
                    else if Rules.isWall(nx, ny) then (players, None)
                    else
                      val jump     = Rules.portalAt(nx, ny).filter(_ => tick - player.lastPortalTick > 2)
                      val (tx, ty) = jump.getOrElse((nx, ny))
                      val stepped  = player.copy(
                        x = tx,
                        y = ty,
                        // Keep the last real step direction; a portal is not a direction.
                        moveDx = if jump.isEmpty then dx else player.moveDx,
                        moveDy = if jump.isEmpty then dy else player.moveDy,
                        lastPortalTick = if jump.isDefined then tick else player.lastPortalTick
                      )
                      val ateFood = food.contains((tx, ty))
                      val moved =
                        if ateFood then
                          val streak  = nextCombo(player.combo, player.lastEatTick, tick)
                          val effect  = Rules.rollPowerup(Random.nextDouble())
                          val effects = effect.fold(player.effects)(e => player.effects.updated(e, POWERUP_TICKS))
                          stepped.copy(
                            points = stepped.points + 1 + pelletValue(waveAt(tick), player.upgrades, streak, player.overclock, effects.keySet),
                            combo = streak,
                            lastEatTick = tick,
                            effects = effects
                          )
                        else stepped.copy(points = stepped.points + 1)
                      (players.updated(playerId, moved), Some((tx, ty, ateFood, if ateFood then moved.combo else 0)))
                  case _ => (players, None)
              }
      _ <- move.traverse_ { case (nx, ny, ateFood, combo) =>
             if ateFood then
               statsRef.update(s => s.copy(pellets = s.pellets + 1, maxCombo = s.maxCombo.max(combo))) *>
                 eatenRef.update(_ :+ (nx, ny)) *> eatFood(food, nx, ny, tick)
             else IO.unit
           }
    yield ()

  private def eatFood(food: Set[(Int, Int)], nx: Int, ny: Int, tick: Int): IO[Unit] =
    for
      ps2       <- playersRef.get
      newFood    = food - ((nx, ny))
      // Drought: the board stops refilling once it drops to half its normal food.
      dry        = modifierFor(waveAt(tick)) == DROUGHT && newFood.size >= DROUGHT_FOOD
      respawned  = if dry then None else spawnOne(ps2, newFood)
      _         <- foodRef.set(respawned.fold(newFood)(newFood + _))
    yield ()

  private def trimFood(keep: Int): IO[Unit] =
    foodRef.update(f => if f.size <= keep then f else Random.shuffle(f.toVector).take(keep).toSet)

  private def wanderOneFood(): IO[Unit] =
    for
      food <- foodRef.get
      ps   <- playersRef.get
      _    <- if food.isEmpty then IO.unit
              else
                val pellets = food.toVector
                val picked  = pellets(Random.nextInt(pellets.size))
                val without = food - picked
                spawnOne(ps, without) match
                  case None         => IO.unit
                  case Some(newPos) => wanderRef.update(_ :+ picked) *> foodRef.set(without + newPos)
    yield ()

  // Collect any food adjacent to p (aura upgrade)
  private def applyAura(p: Player, tick: Int): IO[Unit] =
    val adjacent = Set(
      (p.x - 1, p.y), (p.x + 1, p.y),
      (p.x, p.y - 1), (p.x, p.y + 1)
    ).filter((x, y) => x >= 0 && x < GRID_W && y >= 0 && y < GRID_H)
    for
      food  <- foodRef.get
      nearby = food.intersect(adjacent)
      _     <- nearby.toList.traverse_ { pos =>
                 for
                   cur <- foodRef.get                        // re-check in case a prior eat cleared it
                   _   <- if !cur.contains(pos) then IO.unit
                          else
                            for
                              awarded <- playersRef.modify { players =>
                                           players.get(p.id) match
                                             case Some(current) if current.online =>
                                               val streak = nextCombo(current.combo, current.lastEatTick, tick)
                                               val effect = Rules.rollPowerup(Random.nextDouble())
                                               val effects = effect.fold(current.effects)(e => current.effects.updated(e, POWERUP_TICKS))
                                               val updated = current.copy(
                                                 points = current.points + pelletValue(waveAt(tick), current.upgrades, streak, current.overclock, effects.keySet),
                                                 combo = streak,
                                                 lastEatTick = tick,
                                                 effects = effects
                                               )
                                               (players.updated(p.id, updated), true)
                                             case _ => (players, false)
                                         }
                              _ <- (if awarded then
                                      statsRef.update(s => s.copy(pellets = s.pellets + 1)) *>
                                        eatenRef.update(_ :+ pos) *> eatFood(cur, pos._1, pos._2, tick)
                                    else IO.unit)
                            yield ()
                 yield ()
               }
    yield ()

  // Pure: step the pellet at the given rank (1 = second closest) toward p
  private def applyMagnet(p: Player, food: Set[(Int, Int)], rank: Int = 1): Set[(Int, Int)] =
    if food.size < 2 then food
    else
      val sorted  = food.toVector.sortBy(f => Math.abs(f._1 - p.x) + Math.abs(f._2 - p.y))
      val target  = sorted(Math.min(rank, sorted.size - 1))
      val rx      = p.x - target._1
      val ry      = p.y - target._2
      if rx == 0 && ry == 0 then food
      else
        val (mx, my)  = if Math.abs(rx) >= Math.abs(ry) then (rx.sign, 0) else (0, ry.sign)
        val newPos    = (target._1 + mx, target._2 + my)
        val otherFood = food - target
        if otherFood.contains(newPos) then food   // blocked — leave in place
        else otherFood + newPos

  private def moveMonsters(tick: Int): IO[Unit] =
    for
      ps <- playersRef.get
      online    = ps.values.filter(_.online).toVector
      repellers = online.filter(_.upgrades.contains("repel"))
      _ <- monstersRef.update { ms =>
              ms.map { m =>
                // Each kind has its own chase behaviour and speed.
                val chaseDir =
                  if online.isEmpty || Random.nextDouble() >= Rules.monsterChaseChance(m.kind) then None
                  else
                    val t  = online.minBy(p => Math.abs(p.x - m.x) + Math.abs(p.y - m.y))
                    val rx = t.x - m.x; val ry = t.y - m.y
                    if rx == 0 && ry == 0 then None
                    else if Math.abs(rx) >= Math.abs(ry) then Some((rx.sign, 0))
                    else Some((0, ry.sign))
                val openDirs = DIRS.filter(d => Rules.isOpen(m.x + d._1, m.y + d._2))
                val (dx, dy) = chaseDir.filter(d => Rules.isOpen(m.x + d._1, m.y + d._2))
                  .getOrElse(if openDirs.isEmpty then (0, 0) else openDirs(Random.nextInt(openDirs.size)))
                val steps    = Rules.monsterSteps(m.kind)
                def stepFrom(pos: (Int, Int)): (Int, Int) =
                  val nx = (pos._1 + dx).max(0).min(GRID_W - 1)
                  val ny = (pos._2 + dy).max(0).min(GRID_H - 1)
                  if Rules.isWall(nx, ny) then pos else (nx, ny)
                val after = (1 to steps).foldLeft((m.x, m.y))((pos, _) => stepFrom(pos))
                val moved = m.copy(x = after._1, y = after._2)
                // Repel: push monster 1 step away from each nearby repeller (radius 3)
                val pushed = repellers.foldLeft(moved) { (mon, p) =>
                  val dist = Math.abs(p.x - mon.x) + Math.abs(p.y - mon.y)
                  if dist > 0 && dist <= 3 then
                    val rx = mon.x - p.x; val ry = mon.y - p.y
                    val (pdx, pdy) = if Math.abs(rx) >= Math.abs(ry) then (rx.sign, 0) else (0, ry.sign)
                    val next = mon.copy(
                      x = (mon.x + pdx).max(0).min(GRID_W - 1),
                      y = (mon.y + pdy).max(0).min(GRID_H - 1)
                    )
                    if Rules.isWall(next.x, next.y) then mon else next
                  else mon
                }
                // Remember the net step so the renderer can point an arrow after it.
                val ndx = pushed.x - m.x
                val ndy = pushed.y - m.y
                if ndx != 0 || ndy != 0 then pushed.copy(moveDx = ndx.sign, moveDy = ndy.sign)
                else pushed
              }
           }
      // Damage (or blink) any player sharing a cell with a monster
      ms     <- monstersRef.get
      mPos    = ms.map(m => (m.x, m.y)).toSet
      food   <- foodRef.get
      curPs  <- playersRef.get
      // A hit knocks the player to a free neighbouring cell and grants a short grace
      // period, so standing on a monster cannot drain points every tick.
      hitList = curPs.values.filter { p =>
                  p.online &&
                  mPos.contains((p.x, p.y)) &&
                  tick - p.lastHitTick > Rules.HIT_GRACE_TICKS
                }.toList
      _      <- hitList.traverse_ { p =>
                   val kind = ms.find(m => m.x == p.x && m.y == p.y).map(_.kind).getOrElse(GRUNT)
                   if p.upgrades.contains("blink") then
                     // Teleport to a random free cell (excludes players, food, and monster positions)
                     val othersMap = curPs.view.filterKeys(_ != p.id).toMap
                     spawnOne(othersMap, food ++ mPos) match
                       case None         => IO.unit   // grid full — no damage, no move
                       case Some((tx,ty)) =>
                         playersRef.update { players =>
                           players.get(p.id) match
                             case Some(current) if current.online =>
                               players.updated(p.id, current.copy(x = tx, y = ty, lastHitTick = tick))
                             case _ => players
                         }
                   else
                     playersRef.update { players =>
                       players.get(p.id) match
                         case Some(current) if current.online =>
                           val helpers = players.values.filter(q => Rules.canGuard(current, q)).map(_.id).toSet
                           val guarded = helpers.nonEmpty
                           val blocked = players.values.filter(_.id != p.id).map(q => (q.x, q.y)).toSet ++ mPos ++ food
                           val neighbours = Random.shuffle(List(
                             (current.x + 1, current.y), (current.x - 1, current.y),
                             (current.x, current.y + 1), (current.x, current.y - 1),
                             (current.x + 1, current.y + 1), (current.x - 1, current.y - 1),
                             (current.x + 1, current.y - 1), (current.x - 1, current.y + 1)
                           )).filter { case (x, y) =>
                             x >= 0 && x < GRID_W && y >= 0 && y < GRID_H && !blocked.contains((x, y))
                           }
                           val fallback  = spawnOne(players - p.id, mPos ++ food)
                           val (nx, ny)  = neighbours.headOption.orElse(fallback).getOrElse((current.x, current.y))
                           val raw   = monsterDamage(current.upgrades, kind)
                           val taken = if p.effects.contains(SHIELD) then 0 else if guarded then guardDamage(raw) else raw
                           val after = players.updated(
                             p.id,
                             current.copy(
                               points = (current.points - taken).max(0),
                               combo = if p.effects.contains(SHIELD) || guarded then current.combo else 0,
                               x = nx,
                               y = ny,
                               lastHitTick = tick
                             )
                           )
                           // A nearby teammate absorbs part of the hit and earns a small reward.
                           if guarded then after.map { case (id, q) =>
                             if helpers.contains(id) then id -> q.copy(points = q.points + GUARD_REWARD) else id -> q
                           } else after
                         case _ => players
                     }
                 }
    yield ()

  /** Add one monster per wave, avoiding cells already taken by players, food or monsters. */
  private def spawnWave(wave: Int): IO[Unit] =
    for
      ps     <- playersRef.get
      food   <- foodRef.get
      ms     <- monstersRef.get
      target  = monsterTarget(wave)
      // A swarm wave adds three monsters; later waves trim back to their target.
      fresh   = if ms.size > target then ms.take(target)
                else if ms.size >= target then ms
                else
                  val occupied = ps.values.map(p => (p.x, p.y)).toSet ++ ms.map(m => (m.x, m.y)).toSet ++ food
                  val free = for
                    x <- (0 until GRID_W).toVector
                    y <- (0 until GRID_H).toVector
                    if !occupied.contains((x, y)) && !Rules.isWall(x, y)
                  yield (x, y)
                  ms ++ Random.shuffle(free).take(target - ms.size).zipWithIndex.map { case ((x, y), i) =>
                    Monster(x, y, Rules.monsterKindFor(wave, ms.size + i))
                  }
      _ <- monstersRef.set(fresh)
    yield ()

  def tick(): IO[Unit] = advance(broadcast = true)

  /** One simulation step. Debug fast-forward skips the per-tick broadcast so a
    * long jump cannot overflow a client's bounded frame queue.
    */
  private def advance(broadcast: Boolean): IO[Unit] =
    for
      currentTick <- tickCountRef.updateAndGet(_ + 1)
      _    <- playersRef.update { ps =>
                ps.map { case (id, p) =>
                  id -> p.copy(effects = p.effects.flatMap { case (name, left) =>
                    if left > 1 then Some(name -> (left - 1)) else None
                  })
                }
              }
      _    <- eatenRef.set(Nil)
      _    <- wanderRef.set(Nil)
      _    <- if currentTick % TICKS_PER_WAVE == 0 then {
                spawnWave(waveAt(currentTick)) *>
                  (if modifierFor(waveAt(currentTick)) == DROUGHT then trimFood(DROUGHT_FOOD) else IO.unit)
              } else IO.unit
      ps   <- playersRef.get
      food <- foodRef.get   // snapshot for pathfinder direction
      _    <- ps.values.toList.filter(_.online).traverse_ { p =>
                val (dx, dy) =
                  if Rules.isSteering(p, currentTick) then (p.steerDx, p.steerDy)
                  else if p.upgrades.contains("pathfinder") then dirTowardFood(p, food, DIRS)
                  else
                    val open = DIRS.filter(d => Rules.isOpen(p.x + d._1, p.y + d._2))
                    if open.isEmpty then (0, 0) else open(Random.nextInt(open.size))
                val steps = Rules.moveSteps(p.upgrades, p.effects.keySet)
                List.fill(steps)(()).traverse_(_ => movePlayer(p.id, dx, dy, currentTick))
              }
      ps2  <- playersRef.get   // re-read after moves for accurate positions
      // Aura: collect adjacent food for each aura player
      _    <- ps2.values.toList.filter(p => p.online && p.upgrades.contains("aura")).traverse_(applyAura(_, currentTick))
      // Magnet: pull the next-closest pellets one step toward each owner
      _    <- ps2.values.toList.filter(p => p.online && Rules.magnetReach(p.upgrades) > 0).traverse_ { p =>
                (1 to Rules.magnetReach(p.upgrades)).toList.foldLeft(IO.unit) { (acc, rank) =>
                  acc *> foodRef.update(applyMagnet(p, _, rank))
                }
              }
      _    <- moveMonsters(currentTick)
      _    <- wanderOneFood()
      _    <- awardObjectives
      _    <- if broadcast then broadcastCurrent() else IO.unit
    yield ()

  def reset(): IO[Unit] =
    val freshFood = initialFood(FOOD_COUNT)
    for
      _ <- playersRef.update { ps =>
             val cells = Random.shuffle(openCells)
             ps.toList.zipWithIndex.map { case ((id, p), idx) =>
               val (nx, ny) = cells(idx % cells.size)
               id -> p.copy(
                 points     = 0,
                 upgrades   = Set.empty,
                 combo      = 0,
                 overclock  = 0,
                 effects    = Map.empty,
                 lastEatTick = -1000,
                 lastHitTick = -1000,
                 steerDx = 0,
                 steerDy = 0,
                 steerTick = -1000,
                 lastDashTick = -1000,
                 lastPortalTick = -1000,
                 lastGiftTick = -1000,
                 moveDx = 0,
                 moveDy = 0,
                 x = nx,
                 y = ny
               )
             }.toMap
           }
      _ <- foodRef.set(freshFood)
      _ <- eatenRef.set(Nil)
      _ <- wanderRef.set(Nil)
      _ <- playersRef.get.flatMap { ps =>
             val taken  = ps.values.map(p => (p.x, p.y)).toSet ++ freshFood
             val placed = (0 until MONSTER_COUNT).foldLeft((List.empty[Monster], taken)) {
               case ((acc, occ), i) =>
                 spawnOne(Map.empty, occ) match
                   case Some((mx, my)) => (acc :+ Monster(mx, my, Rules.monsterKindFor(1, i)), occ + ((mx, my)))
                   case None           => (acc, occ)
             }
             monstersRef.set(placed._1)
           }
      _ <- tickCountRef.set(0)
      _ <- statsRef.set(RunStats())
      _ <- claimedRef.set(Set.empty)
      _ <- broadcastCurrent()
    yield ()

  def startTickLoop(): IO[Nothing] =
    (IO.sleep(1.second) *> tick()).foreverM

  /** Snapshot of the current players, used by the solo-mode bot loop. */
  def playersSnapshot: IO[Map[String, Player]] = playersRef.get

  /** Everything a solo run needs to continue after a page refresh. */
  def snapshot: IO[RunSnapshot] =
    for
      ps       <- playersRef.get
      food     <- foodRef.get
      monsters <- monstersRef.get
      tick     <- tickCountRef.get
      stats    <- statsRef.get
      claimed  <- claimedRef.get
    yield RunSnapshot(
      ps,
      food.toList.map(p => FoodPos(p._1, p._2)),
      monsters,
      tick,
      stats,
      claimed
    )

  /** Load a snapshot over a freshly joined solo session (and its bots). */
  def restore(saved: RunSnapshot): IO[Unit] =
    for
      _ <- playersRef.set(saved.players.map { case (id, p) => id -> p.copy(online = true) })
      _ <- foodRef.set(saved.food.map(f => (f.x, f.y)).toSet)
      _ <- monstersRef.set(saved.monsters)
      _ <- tickCountRef.set(saved.tick)
      _ <- statsRef.set(saved.stats.copy(wave = waveAt(saved.tick)))
      _ <- claimedRef.set(saved.claimed)
      _ <- eatenRef.set(Nil)
      _ <- wanderRef.set(Nil)
      _ <- broadcastCurrent()
    yield ()

  // Debug hooks used only by the browser solo build's ?debugTick/?debugPoints/?debugAt
  // parameters, so a deployed page can be inspected at later waves without waiting.
  def debugFastForward(ticks: Int): IO[Unit] =
    (1 to ticks).toList.foldLeft(IO.unit)((acc, _) => acc *> advance(broadcast = false)) *>
      broadcastCurrent()

  def debugPlace(connId: String, x: Int, y: Int): IO[Unit] =
    for
      conns <- connPlayersRef.get
      _ <- conns.get(connId) match
             case Some(connection) =>
               playersRef.update { ps =>
                 ps.get(connection.playerId) match
                   case Some(p) => ps.updated(
                     connection.playerId,
                     p.copy(x = x.max(0).min(GRID_W - 1), y = y.max(0).min(GRID_H - 1))
                   )
                   case None => ps
               }
             case None => IO.unit
      _ <- broadcastCurrent()
    yield ()

  def debugGrant(connId: String, points: Int): IO[Unit] =
    for
      conns <- connPlayersRef.get
      _ <- conns.get(connId) match
             case Some(connection) =>
               playersRef.update { ps =>
                 ps.get(connection.playerId) match
                   case Some(p) => ps.updated(connection.playerId, p.copy(points = p.points + points))
                   case None    => ps
               }
             case None => IO.unit
      _ <- broadcastCurrent()
    yield ()

  /** Pay out any objective that just completed (each pays once per run). */
  private def awardObjectives: IO[Unit] =
    for
      tick    <- tickCountRef.get
      stats   <- statsRef.get
      claimed <- claimedRef.get
      earned   = Objectives.forStats(stats.copy(wave = waveAt(tick)))
                   .filter(o => o.done && !claimed.contains(o.id))
      _ <- if earned.isEmpty then IO.unit
           else
             for
               _ <- playersRef.update { ps =>
                      ps.map { case (id, p) =>
                        if p.online then id -> p.copy(points = p.points + earned.map(_.reward).sum)
                        else id -> p
                      }
                    }
               _ <- claimedRef.update(_ ++ earned.map(_.id))
             yield ()
    yield ()

object GameState:
  def make(store: PlayerStore, roomOnly: Boolean = false): IO[GameState] =
    for
      players    <- Ref.of[IO, Map[String, Player]](Map.empty)
      conns      <- Ref.of[IO, Map[String, Queue[IO, Option[String]]]](Map.empty)
      connPlayers <- Ref.of[IO, Map[String, ConnectionPlayer]](Map.empty)
      lifecycle  <- Mutex[IO]
      saveTails  <- Ref.of[IO, Map[String, Deferred[IO, Unit]]](Map.empty)
      colorIdx   <- Ref.of[IO, Int](0)
      food       <- Ref.of[IO, Set[(Int, Int)]](initialFood(FOOD_COUNT))
      eaten      <- Ref.of[IO, List[(Int, Int)]](Nil)
      wandered   <- Ref.of[IO, List[(Int, Int)]](Nil)
      initMs      = Random.shuffle(openCells).take(MONSTER_COUNT).map((x, y) => Monster(x, y, GRUNT)).toList
      monsters   <- Ref.of[IO, List[Monster]](initMs)
      tickCount  <- Ref.of[IO, Int](0)
      stats      <- Ref.of[IO, RunStats](RunStats())
      claimed    <- Ref.of[IO, Set[String]](Set.empty)
    yield GameState(store, roomOnly, players, conns, connPlayers, lifecycle, saveTails, colorIdx, food, eaten, wandered, monsters, tickCount, stats, claimed)
