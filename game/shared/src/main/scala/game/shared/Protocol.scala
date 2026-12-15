package game.shared

import upickle.default.*

/** Wire version for the room envelope. Bump when the message shapes change. */
val ProtocolVersion = 1

case class Player(
  id: String,
  x: Int,
  y: Int,
  color: String,
  name: String,
  online: Boolean,
  points: Int,
  upgrades: Set[String],
  combo: Int = 0,
  lastEatTick: Int = -1000,
  lastHitTick: Int = -1000,
  overclock: Int = 0,
  steerDx: Int = 0,
  steerDy: Int = 0,
  steerTick: Int = -1000,
  lastDashTick: Int = -1000,
  effects: Map[String, Int] = Map.empty,
  lastPortalTick: Int = -1000,
  prestige: Int = 0,
  lastGiftTick: Int = -1000,
  moveDx: Int = 0,
  moveDy: Int = 0
) derives ReadWriter

sealed trait ClientMsg derives ReadWriter
object ClientMsg:
  case class Join(
    name: String,
    clientId: String,
    userId: String = "",
    prestige: Int = 0,
    room: String = "",
    resumeToken: String = "",
    version: Int = ProtocolVersion
  ) extends ClientMsg derives ReadWriter
  case class Heartbeat() extends ClientMsg derives ReadWriter
  case class BuyUpgrade(upgradeId: String) extends ClientMsg derives ReadWriter
  case class Reset() extends ClientMsg derives ReadWriter
  case class Dir(dx: Int, dy: Int) extends ClientMsg derives ReadWriter
  case class Dash(dx: Int, dy: Int) extends ClientMsg derives ReadWriter
  case class Prestige() extends ClientMsg derives ReadWriter
  case class Gift(targetId: String) extends ClientMsg derives ReadWriter

/** Messages sent from the room server to a browser. */
sealed trait ServerMsg derives ReadWriter
object ServerMsg:
  /** Sent once after a join is accepted, and again on a valid reconnect. */
  case class Welcome(
    room: String,
    youId: String,
    hostId: String,
    tickRate: Int,
    resumeToken: String = "",
    version: Int = ProtocolVersion
  ) extends ServerMsg derives ReadWriter
  /** A full board snapshot, sent at the room tick rate. */
  case class State(state: ServerState) extends ServerMsg derives ReadWriter
  case class Error(code: String, message: String) extends ServerMsg derives ReadWriter
  /** The first player left for long enough that another connected player became host. */
  case class HostChanged(hostId: String) extends ServerMsg derives ReadWriter

object ErrorCodes:
  val RoomFull        = "RoomFull"
  val BadRoom         = "BadRoom"
  val RateLimited     = "RateLimited"
  val NotHost         = "NotHost"
  val VersionMismatch = "VersionMismatch"
  val BadMessage      = "BadMessage"
  val NotJoined       = "NotJoined"

case class Objective(
  id: String,
  label: String,
  progress: Int,
  target: Int,
  reward: Int,
  done: Boolean
) derives ReadWriter

case class FoodPos(x: Int, y: Int) derives ReadWriter
case class Monster(
  x: Int,
  y: Int,
  kind: String = "grunt",
  moveDx: Int = 0,
  moveDy: Int = 0
) derives ReadWriter

case class ServerState(
  players: Map[String, Player],
  food: List[FoodPos],
  eaten: List[FoodPos],
  wandered: List[FoodPos],
  monsters: List[Monster],
  tick: Int,
  wave: Int = 1,
  modifier: String = "",
  objectives: List[Objective] = Nil
) derives ReadWriter

/** Complete solo run saved in the browser, including objective payouts already claimed. */
case class RunSnapshot(
  players: Map[String, Player],
  food: List[FoodPos],
  monsters: List[Monster],
  tick: Int,
  stats: RunStats,
  claimed: Set[String],
  version: Int = 1
) derives ReadWriter
