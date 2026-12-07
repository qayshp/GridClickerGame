package game.shared

import munit.FunSuite

class RulesSuite extends FunSuite:
  test("waveAt starts at 1 and advances every 60 ticks") {
    assertEquals(Rules.waveAt(0), 1)
    assertEquals(Rules.waveAt(59), 1)
    assertEquals(Rules.waveAt(60), 2)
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
    assertEquals(Rules.pelletValue(3, Set.empty, 1, 0), base + 2)
    assertEquals(
      Rules.pelletValue(99, Set.empty, 1, 0),
      Rules.BASE_FOOD_POINTS + Rules.MAX_WAVE_FOOD_BONUS
    )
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

  test("ward reduces monster damage") {
    assertEquals(Rules.monsterDamage(Set.empty), Rules.MONSTER_DAMAGE)
    assertEquals(Rules.monsterDamage(Set("ward")), Rules.WARD_DAMAGE)
  }
