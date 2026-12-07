package game.shared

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

  test("a manual direction is followed on the next tick") {
    val (before, dir, after) = (for
      gs <- GameState.make(PlayerStore.noop)
      _  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", ""))
      ps <- gs.playersSnapshot
      p   = ps("c1")
      d   = List((1, 0), (-1, 0), (0, 1), (0, -1)).find { case (dx, dy) =>
              Rules.isOpen(p.x + dx, p.y + dy) && Rules.portalAt(p.x + dx, p.y + dy).isEmpty
            }.getOrElse((1, 0))
      _  <- gs.handle("c1", ClientMsg.Dir(d._1, d._2))
      _  <- gs.tick()
      ps2 <- gs.playersSnapshot
    yield (p, d, ps2("c1"))).unsafeRunSync()

    assertEquals(after.x, before.x + dir._1)
    assertEquals(after.y, before.y + dir._2)
  }

  test("dash moves several cells then waits for its cooldown") {
    val (before, first, afterSecond) = (for
      gs <- GameState.make(PlayerStore.noop)
      _  <- gs.connect("c1")
      _  <- gs.handle("c1", ClientMsg.Join("Tester", "c1", ""))
      ps <- gs.playersSnapshot
      p   = ps("c1")
      d   = List((1, 0), (-1, 0), (0, 1), (0, -1)).find { case (dx, dy) =>
              (1 to Rules.DASH_STEPS).forall { i =>
                Rules.isOpen(p.x + dx * i, p.y + dy * i) && Rules.portalAt(p.x + dx * i, p.y + dy * i).isEmpty
              }
            }.getOrElse((1, 0))
      _  <- gs.handle("c1", ClientMsg.Dash(d._1, d._2))
      ps2 <- gs.playersSnapshot
      _  <- gs.handle("c1", ClientMsg.Dash(d._1, d._2))
      ps3 <- gs.playersSnapshot
    yield (p, ps2("c1"), ps3("c1"))).unsafeRunSync()

    assert(Math.abs(first.x - before.x) > 1, s"expected a multi-cell dash, got ${before.x} -> ${first.x}")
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
