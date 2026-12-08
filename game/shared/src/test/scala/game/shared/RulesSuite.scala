package game.shared

import munit.FunSuite

class RulesSuite extends FunSuite:
  test("waveAt starts at 1 and advances every 60 ticks") {
    assertEquals(Rules.waveAt(0), 1)
    assertEquals(Rules.waveAt(59), 1)
    assertEquals(Rules.waveAt(60), 99) // deliberate failure to prove the Pages gate
    assertEquals(Rules.waveAt(119), 2)
  }

  test("combo chains inside the window and resets outside it") {
    assertEquals(Rules.nextCombo(0, -1000, 10), 1)
    assertEquals(Rules.nextCombo(3, 10, 12), 4)
    assertEquals(Rules.nextCombo(3, 10, 13), 1)
  }

  test("pellet value counts bounty, combo, overclock and the wave bonus") {
    val base = Rules.pelletValue(1, Set.empty, 1, 0)
    assertEquals(base, Rules.BASE_FOOD_POINTS)
    assertEquals(Rules.pelletValue(1, Set("bounty"), 1, 0), base * 2)
    assertEquals(Rules.pelletValue(1, Set.empty, 3, 0), base + 4)
    assertEquals(Rules.pelletValue(1, Set.empty, 1, 2), base + 2)
    assertEquals(Rules.pelletValue(2, Set.empty, 1, 0), base + 1)
    assertEquals(
      Rules.pelletValue(98, Set.empty, 1, 0),
      Rules.BASE_FOOD_POINTS + Rules.MAX_WAVE_FOOD_BONUS
    )
  }

  test("fever doubles pellet value from the fever streak onward") {
    val steady = Rules.pelletValue(1, Set.empty, Rules.FEVER_COMBO - 1, 0)
    val fever  = Rules.pelletValue(1, Set.empty, Rules.FEVER_COMBO, 0)
    assertEquals(Rules.isFever(Rules.FEVER_COMBO - 1), false)
    assertEquals(Rules.isFever(Rules.FEVER_COMBO), true)
    assertEquals(fever, (Rules.BASE_FOOD_POINTS + Rules.MAX_COMBO_STEPS * 2) * 2)
    assert(fever > steady)
  }

  test("every third wave carries a cycling modifier") {
    assertEquals(Rules.modifierFor(1), "")
    assertEquals(Rules.modifierFor(2), "")
    assertEquals(Rules.modifierFor(3), Rules.GOLD_RUSH)
    assertEquals(Rules.modifierFor(6), Rules.SWARM)
    assertEquals(Rules.modifierFor(9), Rules.DROUGHT)
    assertEquals(Rules.modifierFor(12), Rules.FOG)
    assertEquals(Rules.modifierFor(15), Rules.GOLD_RUSH)
  }

  test("gold rush doubles pellets and swarm waves add monsters") {
    val normal = Rules.pelletValue(2, Set.empty, 1, 0)
    val gold   = Rules.pelletValue(3, Set.empty, 1, 0)
    assertEquals(normal, Rules.BASE_FOOD_POINTS + 1)
    assertEquals(gold, (Rules.BASE_FOOD_POINTS + 2) * 2)
    assertEquals(Rules.monsterTarget(6), Rules.targetMonsters(6) + 3)
    assertEquals(Rules.monsterTarget(3), Rules.targetMonsters(3))
  }

  test("walls stay inside the board and leave the border open") {
    assert(!Rules.isWall(0, 0))
    assert(!Rules.isWall(Rules.GRID_W - 1, 5))
    assert(!Rules.isWall(5, Rules.GRID_H - 1))
    assert(Rules.isWall(3, 2))
    assert(!Rules.isWall(5, 4))
  }

  test("portals pair up and sit on open cells") {
    Rules.PORTALS.foreach { case (from, to) =>
      assertEquals(Rules.portalAt(to._1, to._2), Some(from))
      assert(Rules.isOpen(from._1, from._2), s"portal $from must be open")
      assert(Rules.isOpen(to._1, to._2), s"portal $to must be open")
    }
  }

  test("pathfinder steers around a wall instead of into it") {
    val p   = Player("p", 2, 2, "#fff", "p", true, 0, Set.empty)
    val dir = dirTowardFood(p, Set((5, 2)), Vector((0, -1), (0, 1), (-1, 0), (1, 0)))
    assert(Rules.isOpen(2 + dir._1, 2 + dir._2), s"$dir runs into a wall")
    assert(dir != (0, 0))
  }

  test("targetMonsters grows to the cap") {
    assertEquals(Rules.targetMonsters(1), Rules.MONSTER_COUNT)
    assertEquals(Rules.targetMonsters(4), Rules.MONSTER_COUNT + 3)
    assertEquals(Rules.targetMonsters(20), Rules.MAX_MONSTERS)
  }

  test("overclock cost rises 50% per level") {
    assertEquals(Rules.overclockCost(0), Rules.OVERCLOCK_BASE_COST)
    assertEquals(Rules.overclockCost(1), 90)
    assertEquals(Rules.overclockCost(2), 135)
  }

  test("manual input collapses to one step on the dominant axis") {
    assertEquals(Rules.normalizeDir(3, -1), (1, 0))
    assertEquals(Rules.normalizeDir(-1, 2), (0, 1))
    assertEquals(Rules.normalizeDir(0, 0), (0, 0))
  }

  test("steering expires after the steer window") {
    val steered = Player("p", 0, 0, "#fff", "p", true, 0, Set.empty, steerDx = 1, steerTick = 10)
    assert(Rules.isSteering(steered, 10))
    assert(Rules.isSteering(steered, 10 + Rules.STEER_TICKS))
    assert(!Rules.isSteering(steered, 11 + Rules.STEER_TICKS))
  }

  test("dash respects its cooldown") {
    val p = Player("p", 0, 0, "#fff", "p", true, 0, Set.empty, lastDashTick = 10)
    assert(!Rules.dashReady(p, 10 + Rules.DASH_COOLDOWN - 1))
    assert(Rules.dashReady(p, 10 + Rules.DASH_COOLDOWN))
  }

  test("dash cooldown labels real seconds at every speed") {
    val p = Player("p", 0, 0, "#fff", "p", true, 0, Set.empty, lastDashTick = 10)
    assertEquals(Rules.dashSecondsLeft(p, 10, 1), Rules.DASH_COOLDOWN)
    assertEquals(Rules.dashSecondsLeft(p, 10, 2), 4)
    assertEquals(Rules.dashSecondsLeft(p, 10, 3), 3)
    assertEquals(Rules.dashSecondsLeft(p, 13, 3), 2)
    assertEquals(Rules.dashSecondsLeft(p, 10 + Rules.DASH_COOLDOWN - 1, 1), 1)
    assertEquals(Rules.dashSecondsLeft(p, 10 + Rules.DASH_COOLDOWN, 1), 0)
    // A stale or impossible speed still behaves like 1x.
    assertEquals(Rules.dashSecondsLeft(p, 10, 0), Rules.DASH_COOLDOWN)
  }

  test("boss waves lead with a brute and later waves mix kinds") {
    assertEquals(Rules.isBossWave(5), true)
    assertEquals(Rules.isBossWave(4), false)
    assertEquals(Rules.monsterKindFor(5, 0), Rules.BRUTE)
    assertEquals(Rules.monsterKindFor(1, 0), Rules.GRUNT)
    assertEquals(Rules.monsterKindFor(2, 3), Rules.STALKER)
    assertEquals(Rules.monsterKindFor(4, 4), Rules.DRIFTER)
  }

  test("monster kinds differ in speed and chase behaviour") {
    assertEquals(Rules.monsterSteps(Rules.DRIFTER), 2)
    assertEquals(Rules.monsterSteps(Rules.GRUNT), 1)
    assertEquals(Rules.monsterChaseChance(Rules.STALKER), 1.0)
    assertEquals(Rules.monsterChaseChance(Rules.DRIFTER), 0.0)
  }

  test("brutes hit twice as hard, ward still halves it") {
    assertEquals(Rules.monsterDamage(Set.empty, Rules.BRUTE), Rules.MONSTER_DAMAGE * 2)
    assertEquals(Rules.monsterDamage(Set("ward"), Rules.BRUTE), Rules.WARD_DAMAGE * 2)
  }

  test("power-up rolls are rare and map to a known effect") {
    assertEquals(Rules.rollPowerup(0.5), None)
    assert(Rules.rollPowerup(0.01).exists(Rules.POWERUPS.contains))
    assert(Rules.rollPowerup(0.07).exists(Rules.POWERUPS.contains))
  }

  test("frenzy doubles pellets and rush adds a step") {
    val normal = Rules.pelletValue(2, Set.empty, 1, 0)
    assertEquals(Rules.pelletValue(2, Set.empty, 1, 0, Set(Rules.FRENZY)), normal * 2)
    assertEquals(Rules.moveSteps(Set.empty, Set.empty), 1)
    assertEquals(Rules.moveSteps(Set.empty, Set(Rules.RUSH)), 2)
    assertEquals(Rules.moveSteps(Set("sprint"), Set(Rules.RUSH)), 3)
  }

  test("prestige raises the pellet multiplier") {
    val base = Rules.pelletValue(2, Set.empty, 1, 0)
    assertEquals(Rules.prestigeMultiplier(0), 1.0)
    assertEquals(Rules.pelletValue(2, Set.empty, 1, 0, prestige = 2), Math.round(base * 1.3).toInt)
    assertEquals(Rules.pelletValue(2, Set.empty, 1, 0, prestige = 10), Math.round(base * 2.5).toInt)
  }

  test("a nearby teammate halves incoming damage") {
    val victim = Player("a", 4, 4, "#fff", "A", true, 0, Set.empty)
    val ally   = Player("b", 4, 5, "#fff", "B", true, 0, Set.empty)
    val far    = Player("c", 9, 9, "#fff", "C", true, 0, Set.empty)
    assert(Rules.canGuard(victim, ally))
    assert(!Rules.canGuard(victim, far))
    assert(!Rules.canGuard(victim, victim))
    assertEquals(Rules.guardDamage(5), 3)
    assertEquals(Rules.guardDamage(2), 1)
  }

  test("gifting costs less than it gives") {
    assert(Rules.GIFT_VALUE > Rules.GIFT_COST)
    assert(Rules.GIFT_COOLDOWN > 0)
  }

  test("ward reduces monster damage") {
    assertEquals(Rules.monsterDamage(Set.empty), Rules.MONSTER_DAMAGE)
    assertEquals(Rules.monsterDamage(Set("ward")), Rules.WARD_DAMAGE)
    assertEquals(Rules.monsterDamage(Set("ward", "ward2")), Rules.WARD2_DAMAGE)
  }

  test("tiered upgrades extend sprint, magnet and ward") {
    assertEquals(Rules.moveSteps(Set("sprint"), Set.empty), 2)
    assertEquals(Rules.moveSteps(Set("sprint", "sprint2"), Set.empty), 3)
    assertEquals(Rules.magnetReach(Set.empty), 0)
    assertEquals(Rules.magnetReach(Set("magnet")), 1)
    assertEquals(Rules.magnetReach(Set("magnet", "magnet2")), 2)
  }
