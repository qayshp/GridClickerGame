package game.shared

/** Game rules shared by the JVM server and the Scala.js client. */
object Rules:
  val GRID_W      = 30
  val GRID_H      = 20
  val FOOD_COUNT  = 20

  val BASE_FOOD_POINTS = 5
  val MONSTER_COUNT    = 3
  val MAX_MONSTERS     = 8
  val MONSTER_DAMAGE   = 5
  val WARD_DAMAGE      = 2

  /** One wave every 60 ticks (one tick per second). */
  val TICKS_PER_WAVE = 60

  /** Pellet value stops growing after this many waves. */
  val MAX_WAVE_FOOD_BONUS = 5

  /** A pellet eaten within this many ticks of the last one keeps the combo alive. */
  val COMBO_WINDOW = 2

  /** Combo bonus caps at 6 steps: +12 points per pellet. */
  val MAX_COMBO_STEPS = 6

  /** Reaching this streak triggers fever: every pellet is worth double. */
  val FEVER_COMBO = 8

  /** After a monster hit, the player is knocked clear and cannot be hit again for this many ticks. */
  val HIT_GRACE_TICKS = 2

  /** Manual steering overrides auto-pilot for this many ticks after the last input. */
  val STEER_TICKS = 4

  /** A dash covers up to this many cells and phases through monsters. */
  val DASH_STEPS = 3

  /** Ticks between dashes (one tick per second). */
  val DASH_COOLDOWN = 8

  val UPGRADE_COSTS: Map[String, Int] = Map(
    "pathfinder" -> 5,
    "sprint"     -> 15,
    "bounty"     -> 20,
    "magnet"     -> 25,
    "repel"      -> 30,
    "ward"       -> 35,
    "aura"       -> 40,
    "feast"      -> 55,
    "blink"      -> 60
  )

  /** Repeatable endgame sink: each level adds +1 point per pellet and costs 50% more. */
  val OVERCLOCK_BASE_COST = 60

  def overclockCost(level: Int): Int =
    (OVERCLOCK_BASE_COST * Math.pow(1.5, level)).toInt

  def waveAt(tick: Int): Int = tick / TICKS_PER_WAVE + 1

  /** Monsters the board should hold during a wave: 3 at wave 1, +1 per wave, capped at 8. */
  def targetMonsters(wave: Int): Int =
    Math.min(MAX_MONSTERS, MONSTER_COUNT + (wave - 1))

  /** How many points one pellet is worth for a player right now. */
  def pelletValue(wave: Int, upgrades: Set[String], combo: Int, overclock: Int): Int =
    val base   = BASE_FOOD_POINTS + Math.min(wave - 1, MAX_WAVE_FOOD_BONUS)
    val bounty = if upgrades.contains("bounty") then base * 2 else base
    val feast  = if upgrades.contains("feast") then (bounty * 3 + 1) / 2 else bounty
    val comboBonus = Math.min(Math.max(combo - 1, 0), MAX_COMBO_STEPS) * 2
    val value      = feast + comboBonus + overclock
    if isFever(combo) then value * 2 else value

  def isFever(combo: Int): Boolean = combo >= FEVER_COMBO

  /** Extend the streak when pellets land close together, otherwise start a new one. */
  def nextCombo(combo: Int, lastEatTick: Int, tick: Int): Int =
    if combo > 0 && tick - lastEatTick <= COMBO_WINDOW then combo + 1 else 1

  def monsterDamage(upgrades: Set[String]): Int =
    if upgrades.contains("ward") then WARD_DAMAGE else MONSTER_DAMAGE

  /** Collapse arbitrary input into one grid step along the dominant axis. */
  def normalizeDir(dx: Int, dy: Int): (Int, Int) =
    if dx == 0 && dy == 0 then (0, 0)
    else if Math.abs(dx) >= Math.abs(dy) then (dx.sign, 0)
    else (0, dy.sign)

  /** True while a fresh manual direction is still overriding the auto-pilot. */
  def isSteering(p: Player, tick: Int): Boolean =
    (p.steerDx != 0 || p.steerDy != 0) && tick - p.steerTick <= STEER_TICKS

  def dashReady(p: Player, tick: Int): Boolean =
    tick - p.lastDashTick >= DASH_COOLDOWN
