package game.server

import cats.effect.*
import cats.effect.std.Queue
import cats.syntax.all.*
import com.comcast.ip4s.*
import fs2.*
import game.shared.*
import org.http4s.*
import org.http4s.dsl.io.*
import org.http4s.ember.server.EmberServerBuilder
import org.http4s.server.websocket.WebSocketBuilder2
import org.http4s.websocket.WebSocketFrame
import org.typelevel.ci.CIString
import upickle.default.*
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Try

final case class ServerSettings(
  port: Int,
  allowedOrigins: Set[String],
  allowLocalOrigins: Boolean,
  rooms: RoomSettings = RoomSettings()
)

object Server extends IOApp:
  def defaultSettings: ServerSettings =
    val port = sys.env.get("SCALA_PORT").flatMap(_.toIntOption).getOrElse(8081)
    val (origins, allowLocal) = OriginPolicy.fromEnv(sys.env.get("ALLOWED_ORIGINS"))
    ServerSettings(port, origins, allowLocal)

  def run(args: List[String]): IO[ExitCode] =
    val cfg = defaultSettings
    for
      registry <- RoomRegistry(cfg.rooms)
      _ <- IO.println(
             s"Starting Pixel Grid room server on port ${cfg.port} (${cfg.rooms.tickRate} Hz, ${cfg.rooms.maxPlayers} players per room)"
           )
      _ <- registry.runLoops
      _ <- EmberServerBuilder.default[IO]
        .withHost(ipv4"0.0.0.0")
        .withPort(Port.fromInt(cfg.port).get)
        .withIdleTimeout(2.minutes)
        .withHttpWebSocketApp(wsb => routes(registry, cfg, wsb).orNotFound)
        .build
        .useForever
    yield ExitCode.Success

  def routes(registry: RoomRegistry, cfg: ServerSettings, wsb: WebSocketBuilder2[IO]): HttpRoutes[IO] =
    HttpRoutes.of[IO]:
      case GET -> Root / "healthz" =>
        registry.health.flatMap(h => Ok(write(h), Header.Raw(CIString("Content-Type"), "application/json")))

      case req @ GET -> Root / "ws" =>
        val origin = req.headers.get(CIString("Origin")).map(_.head.value)
        if !OriginPolicy.allowed(origin, cfg.allowedOrigins, cfg.allowLocalOrigins) then
          Forbidden("Origin not allowed")
        else
          val roomParam = req.uri.query.params.get("room").map(RoomCode.normalize).filter(_.nonEmpty)
          val connId    = UUID.randomUUID().toString.take(12)
          for
            outbox     <- Queue.bounded[IO, Option[String]](256)
            closed     <- Ref.of[IO, Boolean](false)
            rate       <- Ref.of[IO, RateState](RateState.initial(0L, cfg.rooms.rateBurst))
            joinedRoom <- Ref.of[IO, Option[Room]](None)
            response <- wsb
              .withOnClose(
                joinedRoom.get.flatMap(_.traverse_(_.leave(connId))) *> outbox.tryOffer(None).void
              )
              .build(
                send = Stream.fromQueueNoneTerminated(outbox).map(WebSocketFrame.Text(_)),
                // End the send side when the browser side ends so the socket releases at once.
                receive = frames =>
                  receiveLoop(registry, cfg, connId, roomParam, outbox, closed, rate, joinedRoom)(frames)
                    .onFinalize(outbox.tryOffer(None).void)
              )
          yield response

  private def sendError(outbox: Queue[IO, Option[String]], code: String, message: String): IO[Unit] =
    outbox.tryOffer(Some(write[ServerMsg](ServerMsg.Error(code, message)))).void

  private def receiveLoop(
    registry: RoomRegistry,
    cfg: ServerSettings,
    connId: String,
    roomParam: Option[String],
    outbox: Queue[IO, Option[String]],
    closed: Ref[IO, Boolean],
    rate: Ref[IO, RateState],
    joinedRoom: Ref[IO, Option[Room]]
  ): Pipe[IO, WebSocketFrame, Unit] =
    _.evalMap {
      case WebSocketFrame.Text(text, _) =>
        closed.get.flatMap {
          case true => IO.unit
          case false =>
            for
              now <- IO.realTime.map(_.toMillis)
              decision <- rate.modify(state =>
                            state.onMessage(now, cfg.rooms.ratePerSecond, cfg.rooms.rateBurst, cfg.rooms.rateClosePerSecond)
                          )
              _ <-
                if decision.close then
                  closed.set(true) *>
                    sendError(outbox, ErrorCodes.RateLimited, "Too many messages. Connection closed.") *>
                    outbox.tryOffer(None).void
                else if !decision.allow then IO.unit
                else handleText(registry, connId, roomParam, outbox, joinedRoom, text)
            yield ()
        }
      case _ => IO.unit
    }

  private def handleText(
    registry: RoomRegistry,
    connId: String,
    roomParam: Option[String],
    outbox: Queue[IO, Option[String]],
    joinedRoom: Ref[IO, Option[Room]],
    text: String
  ): IO[Unit] =
    Try(read[ClientMsg](text)).toEither match
      case Left(err) =>
        IO.println(s"[ws $connId] bad message: ${err.getMessage}") *>
          joinedRoom.get.flatMap {
            case Some(_) => sendError(outbox, ErrorCodes.BadMessage, "Could not read message.")
            case None =>
              sendError(outbox, ErrorCodes.BadMessage, "Could not read message.") *> outbox.tryOffer(None).void
          }

      case Right(ClientMsg.Join(name, clientId, userId, prestige, room, resumeToken, version)) =>
        joinedRoom.get.flatMap {
          case Some(_) => IO.unit
          case None =>
            val normalizedJoin = Option(room).map(RoomCode.normalize).filter(_.nonEmpty)
            val code           = normalizedJoin.orElse(roomParam).getOrElse("")
            val mismatch       = roomParam.exists(rp => normalizedJoin.exists(_ != rp))
            if mismatch || !RoomCode.isValid(code) then
              sendError(outbox, ErrorCodes.BadRoom, "Room code is not valid.") *> outbox.tryOffer(None).void
            else if version != ProtocolVersion then
              sendError(outbox, ErrorCodes.VersionMismatch, "Update the page to join this server.") *> outbox.tryOffer(None).void
            else
              for
                joined <- registry.join(
                            code,
                            outbox,
                            connId,
                            ClientMsg.Join(name, clientId, userId, prestige, code, resumeToken, version)
                          )
                (target, result) = joined
                _ <- result match
                       case Right(_)  => joinedRoom.set(Some(target))
                       case Left(err) => sendError(outbox, err.code, err.message) *> outbox.tryOffer(None).void
              yield ()
        }

      case Right(ClientMsg.Heartbeat()) =>
        joinedRoom.get.flatMap(_.traverse_(_.touch(connId)))

      case Right(other) =>
        joinedRoom.get.flatMap {
          case Some(target) => target.handleMessage(connId, other)
          case None         => sendError(outbox, ErrorCodes.NotJoined, "Join a room first.")
        }
