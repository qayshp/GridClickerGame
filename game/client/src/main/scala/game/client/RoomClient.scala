package game.client

import game.shared.*
import org.scalajs.dom
import upickle.default.*
import scala.scalajs.js
import scala.util.Try

final case class RoomHandlers(
  onConnecting: () => Unit,
  onReconnecting: Int => Unit,
  onWelcome: ServerMsg.Welcome => Unit,
  onState: ServerState => Unit,
  onHostChanged: String => Unit,
  onNotice: ServerMsg.Error => Unit,
  /** message, neverConnected */
  onUnavailable: (String, Boolean) => Unit,
  onFatal: ServerMsg.Error => Unit
)

/**
 * WebSocket link to one private room: join, heartbeat, resume token and
 * reconnect backoff. The board stays on screen between retries.
 */
final class RoomClient(
  serverUrl: String,
  val roomCode: String,
  playerName: String,
  userId: String,
  prestige: Int,
  handlers: RoomHandlers
):
  private val ClientKey = "pixelGridClientId"
  private val tokenKey  = s"pixelGridRoomToken:$roomCode"

  /** 128 random bits as hex, enough to keep unrelated tabs apart. */
  private def randomToken(): String =
    val sb = new StringBuilder
    var i  = 0
    while i < 4 do
      val part = (js.Math.random() * 0x100000000L).toLong.toHexString
      sb.append("0" * (8 - part.length)).append(part)
      i += 1
    sb.toString

  private val clientId: String = readStorage(ClientKey).getOrElse {
    val id = "p-" + randomToken()
    writeStorage(ClientKey, id)
    id
  }

  // Static pages have no login, so every player starts as "Guest". A short
  // per-tab suffix keeps the room's player list readable across refreshes.
  private val joinName: String =
    val trimmed = playerName.trim
    if trimmed.isEmpty || trimmed == "Guest" then s"Guest-${clientId.takeRight(4).toUpperCase}"
    else trimmed

  private var socket: dom.WebSocket = null
  private var joined = false
  private var stopped = false
  private var everJoined = false
  private var retryAttempts = 0
  private var retryTimer = 0
  private var heartbeatTimer = 0
  private var connectTimer = 0

  private def readStorage(key: String): Option[String] =
    Try(dom.window.sessionStorage.getItem(key)).toOption.flatMap(Option(_))

  private def writeStorage(key: String, value: String): Unit =
    Try(dom.window.sessionStorage.setItem(key, value))

  private def removeStorage(key: String): Unit = Try(dom.window.sessionStorage.removeItem(key))

  private def socketUrl: String =
    val sep = if serverUrl.contains("?") then "&" else "?"
    val encoded = js.Dynamic.global.encodeURIComponent(roomCode).asInstanceOf[String]
    s"$serverUrl${sep}room=$encoded"

  def start(): Unit =
    stopped = false
    connect()

  private def connect(): Unit =
    var ws: dom.WebSocket = null
    try ws = new dom.WebSocket(socketUrl)
    catch
      case _: Throwable =>
        // A malformed or blocked URL must not leave the page stuck on Connecting.
        stopped = true
        handlers.onUnavailable("Can't reach the game server.", !everJoined)
        return
    socket = ws
    handlers.onConnecting()
    ws.onopen = (_: dom.Event) =>
      if !stopped && (socket eq ws) then
        startHeartbeat()
        sendRaw(
          ClientMsg.Join(
            name = joinName,
            clientId = clientId,
            userId = userId,
            prestige = prestige,
            room = roomCode,
            resumeToken = readStorage(tokenKey).getOrElse(""),
            version = ProtocolVersion
          )
        )
    ws.onmessage = (e: dom.MessageEvent) =>
      if !stopped && (socket eq ws) then handleMessage(e.data.toString)
    ws.onclose = (_: dom.CloseEvent) =>
      if socket eq ws then handleClosed(ws)
    ws.onerror = (_: dom.Event) => () // a close event always follows
    // If the handshake hangs (blocked proxy), fail like a closed socket.
    connectTimer = dom.window.setTimeout(() => {
      if !stopped && (socket eq ws) && !joined then
        try ws.close() catch case _: Throwable => ()
        handleClosed(ws)
    }, 4000)

  private def sendRaw(msg: ClientMsg): Unit =
    if socket != null && socket.readyState == dom.WebSocket.OPEN then socket.send(write(msg))

  /** Send a game command; commands before Welcome are dropped. */
  def send(msg: ClientMsg): Unit =
    if joined && !stopped then sendRaw(msg)

  /** Stop without callbacks, for example when the player picks solo. */
  def stop(): Unit =
    stopped = true
    joined = false
    clearTimers()
    val ws = socket
    socket = null
    if ws != null then try ws.close() catch case _: Throwable => ()

  private def clearTimers(): Unit =
    if retryTimer != 0 then { dom.window.clearTimeout(retryTimer); retryTimer = 0 }
    if heartbeatTimer != 0 then { dom.window.clearInterval(heartbeatTimer); heartbeatTimer = 0 }
    if connectTimer != 0 then { dom.window.clearTimeout(connectTimer); connectTimer = 0 }

  private def startHeartbeat(): Unit =
    if heartbeatTimer != 0 then dom.window.clearInterval(heartbeatTimer)
    heartbeatTimer = dom.window.setInterval(() => {
      if joined then sendRaw(ClientMsg.Heartbeat())
    }, 10000)

  private def handleMessage(raw: String): Unit =
    Try(read[ServerMsg](raw)).toEither match
      case Left(err) =>
        js.Dynamic.global.console.warn("Unreadable server message", err.toString)
      case Right(msg) =>
        msg match
          case w: ServerMsg.Welcome =>
            joined = true
            everJoined = true
            retryAttempts = 0
            if connectTimer != 0 then { dom.window.clearTimeout(connectTimer); connectTimer = 0 }
            if w.resumeToken.nonEmpty then writeStorage(tokenKey, w.resumeToken)
            handlers.onWelcome(w)
          case ServerMsg.State(state)        => handlers.onState(state)
          case ServerMsg.HostChanged(hostId) => handlers.onHostChanged(hostId)
          case err: ServerMsg.Error          => handleServerError(err)

  private def handleServerError(err: ServerMsg.Error): Unit =
    val fatal = err.code match
      case ErrorCodes.RoomFull | ErrorCodes.BadRoom | ErrorCodes.VersionMismatch | ErrorCodes.RateLimited => true
      case _                                                                                                => false
    if fatal then
      stopped = true
      joined = false
      clearTimers()
      if err.code == ErrorCodes.BadRoom then removeStorage(tokenKey)
      val ws = socket
      socket = null
      if ws != null then try ws.close() catch case _: Throwable => ()
      handlers.onFatal(err)
    else handlers.onNotice(err)

  private def handleClosed(ws: dom.WebSocket): Unit =
    if (socket ne ws) || stopped then ()
    else
      socket = null
      joined = false
      clearTimers()
      if !everJoined then handlers.onUnavailable("Can't reach the game server.", true)
      else if retryAttempts >= 5 then
        stopped = true
        handlers.onUnavailable("Lost the connection to the game server.", false)
      else
        retryAttempts += 1
        val delayMs = Math.min(8000, 500 * (1 << (retryAttempts - 1)))
        handlers.onReconnecting(retryAttempts)
        retryTimer = dom.window.setTimeout(() => {
          retryTimer = 0
          if !stopped then connect()
        }, delayMs.toDouble)
