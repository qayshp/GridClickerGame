package game.server

import cats.effect.*
import cats.effect.std.Queue
import cats.syntax.all.*
import cats.effect.unsafe.implicits.global
import game.shared.*
import munit.FunSuite
import upickle.default.*
import scala.concurrent.duration.*

class RoomRegistrySuite extends FunSuite:
  private final case class Fixture(clock: Ref[IO, Long], registry: RoomRegistry)

  private def newRegistry(
    settings: RoomSettings = RoomSettings(),
    startMs: Long = 1_000_000L
  ): IO[Fixture] =
    for
      clock    <- Ref.of[IO, Long](startMs)
      registry <- RoomRegistry(settings = settings, clock = clock.get, log = _ => IO.unit)
    yield Fixture(clock, registry)

  private def outbox: IO[Queue[IO, Option[String]]] = Queue.bounded[IO, Option[String]](64)

  private def drainAll(queue: Queue[IO, Option[String]]): IO[List[Option[String]]] =
    queue.tryTake.flatMap {
      case Some(item) => drainAll(queue).map(item :: _)
      case None       => IO.pure(Nil)
    }

  private def joinMsg(name: String, clientId: String, room: String, token: String = ""): ClientMsg.Join =
    ClientMsg.Join(name = name, clientId = clientId, userId = "", prestige = 0, room = room, resumeToken = token)

  test("room codes normalize lower case and reject look-alikes") {
    assertEquals(RoomCode.normalize("  game42 "), "GAME42")
    assert(RoomCode.isValid("GAME42"))
    assert(RoomCode.isValid(RoomCode.generate(new scala.util.Random(7))))
    // 0, O, 1, I and L look like each other, so generated codes never use them.
    assert(!RoomCode.isValid("GAME0O"))
    assert(!RoomCode.isValid("GAME1I"))
    assert(!RoomCode.isValid("GAMEL2"))
    assert(!RoomCode.isValid("AB"))
    assert(!RoomCode.isValid("ABCDEFGHI"))
    val rng = new scala.util.Random(7)
    (1 to 200).foreach { _ =>
      val code = RoomCode.generate(rng)
      assertEquals(code.length, RoomCode.Length)
      assert(RoomCode.isValid(code), code)
    }
  }

  test("the room envelope round-trips through upickle") {
    val joinMsg: ClientMsg = ClientMsg.Join("Alice", "client-a", "", 0, "GAME42", "token", ProtocolVersion)
    assertEquals(read[ClientMsg](write(joinMsg)), joinMsg)
    val emptyState = ServerState(Map.empty, Nil, Nil, Nil, Nil, tick = 1)
    val messages: List[ServerMsg] = List(
      ServerMsg.Welcome("GAME42", "p1", "p1", 1, "token"),
      ServerMsg.State(emptyState),
      ServerMsg.Error(ErrorCodes.RoomFull, "full"),
      ServerMsg.HostChanged("p2")
    )
    messages.foreach(msg => assertEquals(read[ServerMsg](write(msg)), msg))
  }

  test("two rooms keep separate boards, players and ticks") {
    val (sameRoom, welcomeA, welcomeB, stateA, stateB) = (for
      fx            <- newRegistry()
      registry       = fx.registry
      roomA         <- registry.getOrCreate("GAME42")
      roomB         <- registry.getOrCreate("RAMP27")
      same          <- registry.getOrCreate("game42")
      qa            <- outbox
      qb            <- outbox
      welcomeA      <- roomA.join(qa, "conn-a", joinMsg("Alice", "client-a", "GAME42"))
      welcomeB      <- roomB.join(qb, "conn-b", joinMsg("Bob", "client-b", "RAMP27"))
      _             <- roomA.tickIfActive
      stateA        <- roomA.game.currentState
      stateB        <- roomB.game.currentState
    yield (same eq roomA, welcomeA, welcomeB, stateA, stateB)).unsafeRunSync()

    assert(sameRoom)
    assertEquals(welcomeA.toOption.map(w => (w.room, w.youId, w.hostId, w.tickRate)), Some(("GAME42", "client-a", "client-a", 1)))
    assertEquals(welcomeB.toOption.map(w => (w.room, w.youId, w.hostId)), Some(("RAMP27", "client-b", "client-b")))
    assertEquals(stateA.players.keySet, Set("client-a"))
    assertEquals(stateB.players.keySet, Set("client-b"))
    assertEquals(stateA.tick, 1)
    assertEquals(stateB.tick, 0)
  }

  test("a ninth player is refused with RoomFull and the room stays at eight") {
    val (results, players, connections) = (for
      fx            <- newRegistry()
      registry       = fx.registry
      room          <- registry.getOrCreate("GAME42")
      results <- (1 to 9).toList.traverse { i =>
                   for
                     q   <- outbox
                     res <- room.join(q, s"conn-$i", joinMsg(s"P$i", s"client-$i", "GAME42"))
                   yield res
                 }
      players      <- room.game.playersSnapshot
      connections  <- room.connectionCount
    yield (results, players, connections)).unsafeRunSync()

    assert(results.take(RoomCode.MaxPlayers).forall(_.isRight))
    assertEquals(results.last.left.toOption.map(_.code), Some(ErrorCodes.RoomFull))
    assertEquals(players.size, RoomCode.MaxPlayers)
    assertEquals(connections, RoomCode.MaxPlayers)
  }

  test("legacy userId does not override guest identity or a valid resume token") {
    val (first, resumed) = (for
      fx    <- newRegistry()
      room  <- fx.registry.getOrCreate("GAME42")
      q1    <- outbox
      join   = joinMsg("Guest", "guest-a", "GAME42").copy(userId = "legacy-a")
      first <- room.join(q1, "conn-a", join)
      token  = first.toOption.map(_.resumeToken).getOrElse("")
      _     <- room.leave("conn-a")
      q2    <- outbox
      next   = join.copy(clientId = "guest-b", userId = "legacy-b", resumeToken = token)
      back  <- room.join(q2, "conn-b", next)
    yield (first, back)).unsafeRunSync()

    assertEquals(first.toOption.map(_.youId), Some("guest-a"))
    assertEquals(resumed.toOption.map(_.youId), Some("guest-a"))
  }

  test("a reconnect token returns the same body and position") {
    val settings = RoomSettings(heartbeatTimeoutMs = 10.minutes.toMillis)
    val (welcome1, welcome2, away, back, awayAfter, firstToken) = (for
      fx            <- newRegistry(settings)
      registry       = fx.registry
      room          <- registry.getOrCreate("GAME42")
      q1            <- outbox
      w1            <- room.join(q1, "conn-a", joinMsg("Guest", "guest-a", "GAME42"))
      token          = w1.toOption.map(_.resumeToken).getOrElse("")
      _             <- room.game.debugPlace("conn-a", 10, 10)
      _             <- room.leave("conn-a")
      away          <- room.game.playersSnapshot
      q2            <- outbox
      w2            <- room.join(q2, "conn-b", joinMsg("Guest", "other-client", "GAME42", token))
      back          <- room.game.playersSnapshot
      awayAfter     <- room.awayPlayers
    yield (w1, w2, away, back, awayAfter, token)).unsafeRunSync()

    val id = welcome1.toOption.map(_.youId).getOrElse("")
    assertEquals(id, "guest-a")
    assert(firstToken.nonEmpty)
    assertEquals(away.get(id).map(_.online), Some(false))
    assertEquals(away.get(id).map(p => (p.x, p.y)), Some((10, 10)))
    assertEquals(welcome2.toOption.map(_.youId), Some(id))
    val secondToken = welcome2.toOption.map(_.resumeToken).getOrElse("")
    assert(secondToken.nonEmpty && secondToken != firstToken)
    assertEquals(back.get(id).map(_.online), Some(true))
    assertEquals(back.get(id).map(p => (p.x, p.y)), Some((10, 10)))
    assertEquals(back.keySet, Set(id))
    assert(!awayAfter.contains(id))
  }

  test("an expired reconnect window removes the away body") {
    val settings = RoomSettings(heartbeatTimeoutMs = 10.minutes.toMillis)
    val (players, away) = (for
      fx                <- newRegistry(settings)
      clock              = fx.clock
      registry           = fx.registry
      room              <- registry.getOrCreate("GAME42")
      q                 <- outbox
      _                 <- room.join(q, "conn-a", joinMsg("Guest", "guest-a", "GAME42"))
      _                 <- room.leave("conn-a")
      _                 <- clock.update(_ + 5.minutes.toMillis + 1)
      _                 <- room.housekeeping
      players           <- room.game.playersSnapshot
      away              <- room.awayPlayers
    yield (players, away)).unsafeRunSync()

    assert(players.isEmpty, s"expected the body to be evicted, got ${players.keys}")
    assert(away.isEmpty)
  }

  test("reset is host-only and the host moves after the grace period") {
    val settings = RoomSettings(heartbeatTimeoutMs = 30.seconds.toMillis)
    val (beforeGrace, afterGrace, guestErrors, hostFrames, guestWasHost) = (for
      fx                <- newRegistry(settings)
      clock              = fx.clock
      registry           = fx.registry
      room              <- registry.getOrCreate("GAME42")
      q1                <- outbox
      _                 <- room.join(q1, "conn-host", joinMsg("Host", "client-host", "GAME42"))
      q2                <- outbox
      _                 <- room.join(q2, "conn-guest", joinMsg("Guest", "client-guest", "GAME42"))
      _                 <- room.handleMessage("conn-guest", ClientMsg.Reset())
      errors            <- drainAll(q2).map(_.flatten.flatMap(s => scala.util.Try(read[ServerMsg](s)).toOption.collect {
                             case e: ServerMsg.Error => e.code
                           }))
      _                 <- room.leave("conn-host")
      _                 <- clock.update(_ + 30.seconds.toMillis)
      _                 <- room.touch("conn-guest")
      _                 <- room.housekeeping
      beforeGrace       <- room.host
      _                 <- clock.update(_ + 31.seconds.toMillis)
      _                 <- room.touch("conn-guest")
      _                 <- room.housekeeping
      afterGrace        <- room.host
      frames            <- drainAll(q2).map(_.flatten.flatMap(s => scala.util.Try(read[ServerMsg](s)).toOption))
      guestWasHost      <- room.isHostConnection("conn-guest")
    yield (beforeGrace, afterGrace, errors, frames, guestWasHost)).unsafeRunSync()

    assertEquals(beforeGrace, Some("client-host"))
    assertEquals(guestErrors, List(ErrorCodes.NotHost))
    assertEquals(afterGrace, Some("client-guest"))
    assert(hostFrames.contains(ServerMsg.HostChanged("client-guest")), hostFrames.toString)
    assert(guestWasHost)
  }

  test("a connected player becomes host before an away host is evicted") {
    val settings = RoomSettings(heartbeatTimeoutMs = 10.minutes.toMillis)
    val (hostBefore, hostAfter, frames, guestIsHost, awayAfter) = (for
      fx           <- newRegistry(settings)
      clock         = fx.clock
      registry      = fx.registry
      room         <- registry.getOrCreate("GAME42")
      qh           <- outbox
      _            <- room.join(qh, "conn-host", joinMsg("Host", "client-host", "GAME42"))
      _            <- room.leave("conn-host")
      // A guest joins late, while the away host is past grace but still inside the reconnect window.
      _            <- clock.update(_ + 4.minutes.toMillis + 50.seconds.toMillis)
      qg           <- outbox
      _            <- room.join(qg, "conn-guest", joinMsg("Guest", "client-guest", "GAME42"))
      hostBefore   <- room.host
      // The next housekeeping tick reaches the host's reconnect expiry.
      _            <- clock.update(_ + 15.seconds.toMillis)
      _            <- room.touch("conn-guest")
      _            <- room.housekeeping
      hostAfter    <- room.host
      frames       <- drainAll(qg).map(_.flatten.flatMap(s => scala.util.Try(read[ServerMsg](s)).toOption))
      guestIsHost  <- room.isHostConnection("conn-guest")
      awayAfter    <- room.awayPlayers
    yield (hostBefore, hostAfter, frames, guestIsHost, awayAfter)).unsafeRunSync()

    assertEquals(hostBefore, Some("client-host"))
    assertEquals(hostAfter, Some("client-guest"))
    assert(frames.contains(ServerMsg.HostChanged("client-guest")), frames.toString)
    assert(guestIsHost)
    assert(!awayAfter.contains("client-host"))
  }

  test("a silent connection is moved away and gets a close marker") {
    val settings = RoomSettings(heartbeatTimeoutMs = 30.seconds.toMillis)
    val (ids, away, closedA) = (for
      fx                <- newRegistry(settings)
      clock              = fx.clock
      registry           = fx.registry
      room              <- registry.getOrCreate("GAME42")
      qa                <- outbox
      _                 <- room.join(qa, "conn-a", joinMsg("A", "client-a", "GAME42"))
      qb                <- outbox
      _                 <- room.join(qb, "conn-b", joinMsg("B", "client-b", "GAME42"))
      _                 <- clock.update(_ + 30.seconds.toMillis + 1)
      _                 <- room.touch("conn-b")
      _                 <- room.housekeeping
      ids               <- room.connectionIds
      away              <- room.awayPlayers
      framesA           <- drainAll(qa)
    yield (ids, away, framesA.contains(None))).unsafeRunSync()

    assertEquals(ids, Set("conn-b"))
    assertEquals(away, Set("client-a"))
    assert(closedA, "the silent socket should get a close signal")
  }

  test("a silent connection still gets a close signal when its outbox is full") {
    val settings = RoomSettings(heartbeatTimeoutMs = 30.seconds.toMillis)
    def fill(queue: Queue[IO, Option[String]]): IO[Unit] =
      queue.tryOffer(Some("queued")).flatMap {
        case true  => fill(queue)
        case false => IO.unit
      }
    val (ids, away, closedA) = (for
      fx       <- newRegistry(settings)
      clock     = fx.clock
      registry  = fx.registry
      room     <- registry.getOrCreate("GAME42")
      qa       <- outbox
      _        <- room.join(qa, "conn-a", joinMsg("A", "client-a", "GAME42"))
      _        <- clock.update(_ + 30.seconds.toMillis + 1)
      _        <- fill(qa)
      _        <- room.housekeeping
      ids      <- room.connectionIds
      away     <- room.awayPlayers
      framesA  <- drainAll(qa)
    yield (ids, away, framesA.contains(None))).unsafeRunSync()

    assertEquals(ids, Set.empty[String])
    assertEquals(away, Set("client-a"))
    assert(closedA, "a full outbox must still receive a close signal")
  }

  test("an empty room is dropped after ten minutes without connections") {
    val (early, late, foundAfter) = (for
      fx                <- newRegistry()
      clock              = fx.clock
      registry           = fx.registry
      room              <- registry.getOrCreate("GAME42")
      q                 <- outbox
      _                 <- room.join(q, "conn-a", joinMsg("A", "client-a", "GAME42"))
      _                 <- room.leave("conn-a")
      _                 <- clock.update(_ + 9.minutes.toMillis)
      early             <- room.dropIfIdle
      _                 <- clock.update(_ + 1.minute.toMillis + 1)
      late              <- room.dropIfIdle
      _                 <- registry.housekeeping
      foundAfter        <- registry.room("GAME42")
    yield (early, late, foundAfter)).unsafeRunSync()

    assert(!early)
    assert(late)
    assertEquals(foundAfter, None)
  }

  test("message rate limiter allows a burst, drops excess and closes floods") {
    var state = RateState.initial(0L, 40)
    val burst = (1 to 45).map { _ =>
      val (next, decision) = state.onMessage(0L, perSecond = 20, burst = 40, closePerSecond = 100)
      state = next
      decision
    }
    assertEquals(burst.count(_.allow), 40)
    assert(burst.drop(40).forall(d => !d.allow && !d.close))

    val (refilled, afterWait) = state.onMessage(1000L, perSecond = 20, burst = 40, closePerSecond = 100)
    assert(afterWait.allow, "one second of idle time refills tokens")

    var flood   = refilled.copy(windowStartMs = 2000L, windowCount = 0, tokens = 40.0, lastRefillMs = 2000L)
    var closed  = false
    (1 to 100).foreach { _ =>
      val (next, decision) = flood.onMessage(2000L, perSecond = 20, burst = 40, closePerSecond = 100)
      flood = next
      closed ||= decision.close
    }
    assert(!closed)
    val (_, last) = flood.onMessage(2000L, perSecond = 20, burst = 40, closePerSecond = 100)
    assert(last.close && !last.allow)
  }

  test("origin policy accepts the static hosts and local dev only") {
    val (origins, allowLocal) = OriginPolicy.fromEnv(None)
    assert(OriginPolicy.allowed(Some("https://qayshp.github.io"), origins, allowLocal))
    assert(OriginPolicy.allowed(Some("http://localhost:24402"), origins, allowLocal))
    assert(OriginPolicy.allowed(None, origins, allowLocal))
    assert(!OriginPolicy.allowed(Some("https://evil.example"), origins, allowLocal))

    val (custom, customLocal) = OriginPolicy.fromEnv(Some("https://games.example"))
    assert(OriginPolicy.allowed(Some("https://games.example"), custom, customLocal))
    assert(!OriginPolicy.allowed(Some("http://localhost:24402"), custom, customLocal))
  }
