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
  val WARD2_DAMAGE     = 1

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

  /** Every third wave carries a twist, cycling through these four. */
  val GOLD_RUSH = "gold"
  val SWARM     = "swarm"
  val DROUGHT   = "drought"
  val FOG       = "fog"

  /** During a drought the board only keeps half its usual pellets. */
  val DROUGHT_FOOD = FOOD_COUNT / 2

  /** Monster kinds: plain grunts, relentless stalkers, fast drifters and bosses. */
  val GRUNT   = "grunt"
  val STALKER = "stalker"
  val DRIFTER = "drifter"
  val BRUTE   = "brute"

  def isBossWave(wave: Int): Boolean = wave % 5 == 0

  /** Bends the spawn mix toward nastier kinds as the waves climb. */
  def monsterKindFor(wave: Int, index: Int): String =
    if isBossWave(wave) && index == 0 then BRUTE
    else if wave >= 2 && index % 4 == 3 then STALKER
    else if wave >= 4 && index % 5 == 4 then DRIFTER
    else GRUNT

  def monsterChaseChance(kind: String): Double = kind match
    case `STALKER` => 1.0
    case `BRUTE`   => 0.75
    case `DRIFTER` => 0.0
    case _         => 0.5

  def monsterSteps(kind: String): Int = if kind == DRIFTER then 2 else 1

  /** Timed power-ups that occasionally drop from a pellet. */
  val RUSH   = "rush"
  val SHIELD = "shield"
  val FRENZY = "frenzy"

  val POWERUP_CHANCE = 0.08
  val POWERUP_TICKS  = 20
  val POWERUPS       = Vector(RUSH, SHIELD, FRENZY)

  def rollPowerup(roll: Double): Option[String] =
    if roll < POWERUP_CHANCE then Some(POWERUPS((roll * 10_000).toInt % POWERUPS.size)) else None

  def powerupLabel(name: String): String = name match
    case `RUSH`   => "Rush"
    case `SHIELD` => "Shield"
    case `FRENZY` => "Frenzy"
    case _        => name

  def moveSteps(upgrades: Set[String], effects: Set[String]): Int =
    val base = if upgrades.contains("sprint2") then 3 else if upgrades.contains("sprint") then 2 else 1
    base + (if effects.contains(RUSH) then 1 else 0)

  /** How many pellets a player's magnet pulls each tick. */
  def magnetReach(upgrades: Set[String]): Int =
    if upgrades.contains("magnet2") then 2 else if upgrades.contains("magnet") then 1 else 0

  def monsterName(kind: String): String = kind match
    case `STALKER` => "Stalker"
    case `DRIFTER` => "Drifter"
    case `BRUTE`   => "Brute"
    case _         => "Grunt"

  val UPGRADE_COSTS: Map[String, Int] = Map(
    "pathfinder" -> 5,
    "sprint"     -> 15,
    "bounty"     -> 20,
    "magnet"     -> 25,
    "repel"      -> 30,
    "ward"       -> 35,
    "aura"       -> 40,
    "feast"      -> 55,
    "blink"      -> 60,
    "sprint2"    -> 75,
    "ward2"      -> 85,
    "magnet2"    -> 90
  )

  /** Repeatable endgame sink: each level adds +1 point per pellet and costs 50% more. */
  val OVERCLOCK_BASE_COST = 60

  /** Prestige wipes the run for a permanent pellet multiplier. */
  val PRESTIGE_COST  = 500
  val PRESTIGE_BONUS = 0.15

  def prestigeMultiplier(level: Int): Double = 1.0 + PRESTIGE_BONUS * Math.max(0, level)

  /** Co-op support: gifting points and standing by a teammate softens hits. */
  val GIFT_COST     = 5
  val GIFT_VALUE    = 8
  val GIFT_COOLDOWN = 10
  val GUARD_RADIUS  = 1
  val GUARD_REWARD  = 2

  def guardDamage(damage: Int): Int = Math.max(1, (damage + 1) / 2)

  /** True when `ally` is close enough to shield `victim`. */
  def canGuard(victim: Player, ally: Player): Boolean =
    victim.id != ally.id && ally.online &&
      Math.abs(ally.x - victim.x) + Math.abs(ally.y - victim.y) <= GUARD_RADIUS

  def overclockCost(level: Int): Int =
    (OVERCLOCK_BASE_COST * Math.pow(1.5, level)).toInt

  def waveAt(tick: Int): Int = tick / TICKS_PER_WAVE + 1

  /** Deterministic pillar walls that break up the open board. */
  def isWall(x: Int, y: Int): Boolean =
    x > 0 && y > 0 && x < GRID_W - 1 && y < GRID_H - 1 &&
      (((x % 7 == 3) || (x % 7 == 4)) && y % 5 == 2 || (x == 15 && y >= 7 && y <= 12))

  /** Paired teleport pads. Stepping onto one moves you to its partner. */
  val PORTALS: Map[(Int, Int), (Int, Int)] = Map(
    (5, 4)   -> (24, 15),
    (24, 15) -> (5, 4),
    (24, 4)  -> (5, 15),
    (5, 15)  -> (24, 4)
  )

  def portalAt(x: Int, y: Int): Option[(Int, Int)] = PORTALS.get((x, y))

  def isOpen(x: Int, y: Int): Boolean =
    x >= 0 && y >= 0 && x < GRID_W && y < GRID_H && !isWall(x, y)

  /** Monsters the board should hold during a wave: 3 at wave 1, +1 per wave, capped at 8. */
  def targetMonsters(wave: Int): Int =
    Math.min(MAX_MONSTERS, MONSTER_COUNT + (wave - 1))

  def modifierFor(wave: Int): String =
    if wave % 3 != 0 then ""
    else (wave / 3) % 4 match
      case 1 => GOLD_RUSH
      case 2 => SWARM
      case 3 => DROUGHT
      case _ => FOG

  def modifierShort(modifier: String): String = modifier match
    case `GOLD_RUSH` => "GOLD RUSH"
    case `SWARM`     => "SWARM"
    case `DROUGHT`   => "DROUGHT"
    case `FOG`       => "FOG"
    case _           => ""

  def modifierLabel(modifier: String): String = modifier match
    case `GOLD_RUSH` => "Gold rush — pellets ×2"
    case `SWARM`     => "Swarm — extra monsters"
    case `DROUGHT`   => "Drought — half the pellets"
    case `FOG`       => "Fog — limited visibility"
    case _           => ""

  /** Monsters the board should hold, including the swarm bonus. */
  def monsterTarget(wave: Int): Int =
    targetMonsters(wave) + (if modifierFor(wave) == SWARM then 3 else 0)

  /** How many points one pellet is worth for a player right now. */
  def pelletValue(
    wave: Int,
    upgrades: Set[String],
    combo: Int,
    overclock: Int,
    effects: Set[String] = Set.empty,
    prestige: Int = 0
  ): Int =
    val base   = BASE_FOOD_POINTS + Math.min(wave - 1, MAX_WAVE_FOOD_BONUS)
    val bounty = if upgrades.contains("bounty") then base * 2 else base
    val feast  = if upgrades.contains("feast") then (bounty * 3 + 1) / 2 else bounty
    val comboBonus = Math.min(Math.max(combo - 1, 0), MAX_COMBO_STEPS) * 2
    val value      = feast + comboBonus + overclock
    val gold       = if modifierFor(wave) == GOLD_RUSH then value * 2 else value
    val frenzy     = if effects.contains(FRENZY) then gold * 2 else gold
    val total = if isFever(combo) then frenzy * 2 else frenzy
    Math.round(total * prestigeMultiplier(prestige)).toInt

  def isFever(combo: Int): Boolean = combo >= FEVER_COMBO

  /** Extend the streak when pellets land close together, otherwise start a new one. */
  def nextCombo(combo: Int, lastEatTick: Int, tick: Int): Int =
    if combo > 0 && tick - lastEatTick <= COMBO_WINDOW then combo + 1 else 1

  def monsterDamage(upgrades: Set[String], kind: String = GRUNT): Int =
    val base =
      if upgrades.contains("ward2") then WARD2_DAMAGE
      else if upgrades.contains("ward") then WARD_DAMAGE
      else MONSTER_DAMAGE
    if kind == BRUTE then base * 2 else base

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

  /** Whole seconds left on the cooldown, since higher speeds consume ticks faster. */
  def dashSecondsLeft(p: Player, tick: Int, speed: Int): Int =
    val left = DASH_COOLDOWN - (tick - p.lastDashTick)
    if left <= 0 then 0
    else
      val s = Math.max(1, speed)
      (left + s - 1) / s
