package game.shared

import munit.FunSuite

class ObjectivesSuite extends FunSuite:
  test("objectives start empty and none are done") {
    val objs = Objectives.forStats(RunStats())
    assertEquals(objs.size, Objectives.all.size)
    assert(objs.forall(!_.done))
    assert(objs.forall(o => o.progress == 0 || o.id == "wave5"))
    assertEquals(objs.find(_.id == "wave5").map(_.progress), Some(1))
  }

  test("progress is clamped and completion is derived from the target") {
    val objs = Objectives.forStats(RunStats(pellets = 999, maxCombo = 6))
    val eat  = objs.find(_.id == "pellets20").get
    assertEquals(eat.progress, eat.target)
    assertEquals(eat.done, true)
    assert(objs.find(_.id == "combo6").exists(_.done))
    assert(!objs.find(_.id == "wave5").exists(_.done))
  }

  test("every objective pays a positive reward") {
    assert(Objectives.all.forall(_.reward > 0))
    assert(Objectives.all.forall(_.target > 0))
  }
