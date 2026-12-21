package game.shared

import cats.effect.IO
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import munit.FunSuite
import upickle.default.*

class GameStateSuite extends FunSuite:
  test("a joined player is online and named") {
    val player = (for
      gs <- GameState.make(PlayerStore.noop)
      _  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", ""))
      ps <- gs.playersSnapshot
    yield ps.get("c1")).unsafeRunSync()

    assert(player.exists(_.online))
    assertEquals(player.map(_.name), Some("Tester"))
    assertEquals(player.map(_.points), Some(0))
  }

  test("reset clears points, combo and upgrades") {
    val player = (for
      gs <- GameState.make(PlayerStore.noop)
      _  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", ""))
      _  <- gs.reset()
      ps <- gs.playersSnapshot
    yield ps.get("c1")).unsafeRunSync()

    assert(player.exists(_.online))
    assertEquals(player.map(_.points), Some(0))
    assertEquals(player.map(_.combo), Some(0))
    assertEquals(player.map(_.upgrades), Some(Set.empty[String]))
  }

  test("debug fast-forward reaches later waves without flooding the frame queue") {
    def drain(q: Queue[IO, Option[String]]): IO[List[String]] =
      q.tryTake.flatMap {
        case Some(Some(json)) => drain(q).map(json :: _)
        case _                => IO.pure(Nil)
      }

    val frames = (for
      gs <- GameState.make(PlayerStore.noop)
      q  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", ""))
      _  <- gs.debugFastForward(661)
      fs <- drain(q)
    yield fs).unsafeRunSync()

    val state = read[ServerState](frames.last)
    assertEquals(state.tick, 661)
    assertEquals(state.wave, 12)
    assertEquals(state.modifier, "fog")
    assert(frames.size < 5, s"fast-forward queued ${frames.size} frames")
  }

  test("tick broadcasts a frame and moves the player at most one cell") {
    val frames = (for
      gs <- GameState.make(PlayerStore.noop)
      q  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", ""))
      before <- gs.playersSnapshot
      _  <- gs.tick()
      frame <- q.take
    yield (before("c1"), frame)).unsafeRunSync()

    val (before, frame) = frames
    val moved           = read[ServerState](frame.get).players("c1")
    assertEquals(moved.points >= before.points, true)
    assertEquals(Math.abs(moved.x - before.x) + Math.abs(moved.y - before.y) <= 2, true)
  }

  // Spawns are random, so tests that need room to move place the player on a
  // corridor that is guaranteed open for DASH_STEPS cells to the right.
  private val rightwardCorridor: (Int, Int) =
    (for
      x <- 1 until Rules.GRID_W - Rules.DASH_STEPS
      y <- 1 until Rules.GRID_H - 1
      if Rules.isOpen(x, y) && Rules.portalAt(x, y).isEmpty &&
        (1 to Rules.DASH_STEPS).forall(i => Rules.isOpen(x + i, y) && Rules.portalAt(x + i, y).isEmpty)
    yield (x, y)).head

  test("a manual direction is followed on the next tick") {
    val (before, after) = (for
      gs <- GameState.make(PlayerStore.noop)
      _  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", ""))
      _  <- gs.debugPlace("c1", rightwardCorridor._1, rightwardCorridor._2)
      ps <- gs.playersSnapshot
      p   = ps("c1")
      _  <- gs.handle("c1", ClientMsg.Dir(1, 0))
      _  <- gs.tick()
      ps2 <- gs.playersSnapshot
    yield (p, ps2("c1"))).unsafeRunSync()

    assertEquals(after.x, before.x + 1)
    assertEquals(after.y, before.y)
    // The renderer follows this direction to point the player arrow.
    assertEquals(after.moveDx, 1)
    assertEquals(after.moveDy, 0)
  }

  test("pieces saved before direction tracking still load with a zero direction") {
    val player = read[Player](
      """{"id":"p","x":1,"y":2,"color":"#fff","name":"P","online":true,"points":0,"upgrades":[]}"""
    )
    val monster = read[Monster]("""{"x":3,"y":4,"kind":"grunt"}""")

    assertEquals(player.moveDx, 0)
    assertEquals(player.moveDy, 0)
    assertEquals(monster.moveDx, 0)
    assertEquals(monster.moveDy, 0)
  }

  test("dash moves several cells then waits for its cooldown") {
    val (before, first, afterSecond) = (for
      gs <- GameState.make(PlayerStore.noop)
      _  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", ""))
      _  <- gs.debugPlace("c1", rightwardCorridor._1, rightwardCorridor._2)
      ps <- gs.playersSnapshot
      p   = ps("c1")
      _  <- gs.handle("c1", ClientMsg.Dash(1, 0))
      ps2 <- gs.playersSnapshot
      _  <- gs.handle("c1", ClientMsg.Dash(1, 0))
      ps3 <- gs.playersSnapshot
    yield (p, ps2("c1"), ps3("c1"))).unsafeRunSync()

    assert(Math.abs(first.x - before.x) > 1, s"expected a multi-cell dash, got ${before.x} -> ${first.x}")
    assertEquals(first.y, before.y)
    assertEquals(afterSecond.x, first.x)
    assertEquals(afterSecond.lastDashTick, first.lastDashTick)
  }

  test("prestige is refused without enough points") {
    val player = (for
      gs <- GameState.make(PlayerStore.noop)
      _  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", ""))
      _  <- gs.handle("c1", ClientMsg.Prestige())
      ps <- gs.playersSnapshot
    yield ps("c1")).unsafeRunSync()

    assertEquals(player.prestige, 0)
    assertEquals(player.points, 0)
  }

  test("a guest can carry local prestige into a new run") {
    val player = (for
      gs <- GameState.make(PlayerStore.noop)
      _  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", "", prestige = 3))
      ps <- gs.playersSnapshot
    yield ps("c1")).unsafeRunSync()

    assertEquals(player.prestige, 3)
  }

  test("buying an unaffordable upgrade leaves points untouched") {
    val player = (for
      gs <- GameState.make(PlayerStore.noop)
      _  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", ""))
      _  <- gs.handle("c1", ClientMsg.BuyUpgrade("sprint"))
      ps <- gs.playersSnapshot
    yield ps("c1")).unsafeRunSync()

    assertEquals(player.points, 0)
    assertEquals(player.upgrades.contains("sprint"), false)
  }

  test("a gift costs 5 points, gives 8 and waits 10 ticks") {
    def ticks(gs: GameState, n: Int): IO[Unit] =
      (1 to n).toList.foldLeft(IO.unit)((acc, _) => acc *> gs.tick())

    val (afterGift, afterSameTick, beforeAllowed, beforeSecond, afterSecond) = (for
      gs <- GameState.make(PlayerStore.noop)
      _  <- gs.connect("c1")
      _  <- gs.connect("c2")
      _  <- gs.handle("c1", ClientMsg.Join("Sender", "c1", ""))
      _  <- gs.handle("c2", ClientMsg.Join("Receiver", "c2", ""))
      _  <- gs.debugGrant("c1", 10)
      _  <- gs.handle("c1", ClientMsg.Gift("c2"))
      afterGift <- gs.playersSnapshot
      _  <- gs.handle("c1", ClientMsg.Gift("c2")) // same tick: still cooling down
      afterSameTick <- gs.playersSnapshot
      _  <- ticks(gs, Rules.GIFT_COOLDOWN - 1)
      _  <- gs.handle("c1", ClientMsg.Gift("c2")) // 9 ticks later: still cooling down
      beforeAllowed <- gs.playersSnapshot
      _  <- gs.debugGrant("c1", 10)
      _  <- ticks(gs, 1)
      beforeSecond <- gs.playersSnapshot
      _  <- gs.handle("c1", ClientMsg.Gift("c2")) // 10 ticks later: allowed again
      afterSecond <- gs.playersSnapshot
    yield (afterGift, afterSameTick, beforeAllowed, beforeSecond, afterSecond)).unsafeRunSync()

    assertEquals(afterGift("c1").points, 5)
    assertEquals(afterGift("c2").points, 8)
    assertEquals(afterGift("c1").lastGiftTick, 0)
    assertEquals(afterSameTick("c1").points, 5)
    assertEquals(afterSameTick("c2").points, 8)
    assertEquals(afterSameTick("c1").lastGiftTick, 0)
    assertEquals(beforeAllowed("c1").lastGiftTick, 0)
    assertEquals(afterSecond("c1").lastGiftTick, Rules.GIFT_COOLDOWN)
    assertEquals(afterSecond("c1").points, beforeSecond("c1").points - Rules.GIFT_COST)
    assertEquals(afterSecond("c2").points, beforeSecond("c2").points + Rules.GIFT_VALUE)
  }
