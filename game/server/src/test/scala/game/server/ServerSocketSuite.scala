package game.server

import cats.effect.*
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import com.comcast.ip4s.*
import game.shared.*
import munit.FunSuite
import org.http4s.ember.server.EmberServerBuilder
import upickle.default.*
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse, WebSocket}
import java.util.concurrent.{CompletableFuture, CompletionStage, LinkedBlockingQueue, TimeUnit}

/** Collects complete text frames from a Java WebSocket client. */
final class WsInbox extends WebSocket.Listener:
  private val lines = new LinkedBlockingQueue[String]()
  private val buf   = new StringBuilder

  override def onOpen(ws: WebSocket): Unit = ws.request(1)

  override def onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage[?] =
    buf.append(data)
    if last then
      lines.put(buf.toString)
      buf.clear()
    ws.request(1)
    CompletableFuture.completedFuture[AnyRef](null)

  override def onClose(ws: WebSocket, statusCode: Int, reason: String): CompletionStage[?] =
    lines.put(WsInbox.Closed)
    CompletableFuture.completedFuture[AnyRef](null)

  def poll(seconds: Long): Option[String] = Option(lines.poll(seconds, TimeUnit.SECONDS))

object WsInbox:
  val Closed = "__closed__"

final case class WsClient(socket: WebSocket, inbox: WsInbox)

class ServerSocketSuite extends FunSuite:
  private final case class TestServer(port: Int, registry: RoomRegistry)

  private def freePort: IO[Int] = IO.blocking {
    val socket = new java.net.ServerSocket(0)
    try socket.getLocalPort
    finally socket.close()
  }

  private def serverResource(settings: RoomSettings = RoomSettings()): Resource[IO, TestServer] =
    for
      registry <- Resource.eval(RoomRegistry(settings = settings, log = _ => IO.unit, build = "test-build"))
      port     <- Resource.eval(freePort)
      cfg       = ServerSettings(port, Set("https://qayshp.github.io"), allowLocalOrigins = true)
      _ <- EmberServerBuilder.default[IO]
        .withHost(ipv4"127.0.0.1")
        .withPort(Port.fromInt(port).get)
        .withShutdownTimeout(scala.concurrent.duration.DurationInt(1).second)
        .withHttpWebSocketApp(wsb => Server.routes(registry, cfg, wsb).orNotFound)
        .build
    yield TestServer(port, registry)

  private def connect(port: Int, query: String, origin: Option[String] = None): IO[WsClient] =
    IO.blocking {
      val builder = HttpClient.newHttpClient().newWebSocketBuilder()
      origin.foreach(o => builder.header("Origin", o))
      val inbox = new WsInbox
      val ws    = builder.buildAsync(URI.create(s"ws://127.0.0.1:$port$query"), inbox).get(5, TimeUnit.SECONDS)
      WsClient(ws, inbox)
    }

  private def send(client: WsClient, msg: ClientMsg): IO[Unit] =
    IO.blocking(client.socket.sendText(write(msg), true).get(5, TimeUnit.SECONDS)).void

  private def nextMsg(inbox: WsInbox): IO[ServerMsg] =
    IO.blocking(inbox.poll(5)).flatMap {
      case Some(text) if text != WsInbox.Closed => IO.pure(read[ServerMsg](text))
      case _                                    => IO.raiseError(new RuntimeException("no server frame arrived"))
    }

  private def await[A](inbox: WsInbox)(pf: PartialFunction[ServerMsg, A]): IO[A] =
    nextMsg(inbox).flatMap { msg =>
      if pf.isDefinedAt(msg) then IO.pure(pf(msg))
      else IO.defer(await(inbox)(pf))
    }

  private def awaitClosed(inbox: WsInbox): IO[String] =
    IO.blocking(inbox.poll(5)).flatMap {
      case Some(WsInbox.Closed) => IO.pure(WsInbox.Closed)
      case Some(_)              => awaitClosed(inbox)
      case None                 => IO.raiseError(new RuntimeException("socket stayed open"))
    }

  private def close(client: WsClient): IO[Unit] =
    IO.blocking {
      try client.socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(2, TimeUnit.SECONDS)
      catch case _: Throwable => client.socket.abort()
    }.attempt.void

  test("two browsers join one room, a third room stays separate, and /healthz reports counts") {
    val program = serverResource().use { server =>
      val port = server.port
      for
        connA      <- connect(port, "/ws?room=GAME42")
        _          <- send(connA, ClientMsg.Join("Alice", "client-a", "", 0, "GAME42"))
        welcomeA   <- await(connA.inbox) { case w: ServerMsg.Welcome => w }
        stateA     <- await(connA.inbox) { case ServerMsg.State(s) => s }
        connB      <- connect(port, "/ws?room=GAME42")
        _          <- send(connB, ClientMsg.Join("Bob", "client-b", "", 0, "GAME42"))
        welcomeB   <- await(connB.inbox) { case w: ServerMsg.Welcome => w }
        stateB     <- await(connB.inbox) { case ServerMsg.State(s) => s }
        // Bob's join broadcasts a fresh snapshot to Alice's already-open socket.
        stateA2    <- await(connA.inbox) {
                        case ServerMsg.State(s) if s.players.keySet == Set("client-a", "client-b") => s
                      }
        connC      <- connect(port, "/ws?room=RAMP27")
        _          <- send(connC, ClientMsg.Join("Cara", "client-c", "", 0, "RAMP27"))
        welcomeC   <- await(connC.inbox) { case w: ServerMsg.Welcome => w }
        stateC     <- await(connC.inbox) { case ServerMsg.State(s) => s }
        health     <- IO.blocking(
                        HttpClient.newHttpClient().send(
                          HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/healthz")).GET().build(),
                          HttpResponse.BodyHandlers.ofString()
                        )
                      )
        _          <- List(close(connA), close(connB), close(connC)).sequence_ *> IO.sleep(scala.concurrent.duration.DurationInt(200).millis)
      yield (welcomeA, stateA, welcomeB, stateB, stateA2, welcomeC, stateC, health.statusCode(), health.body())
    }

    val result = program.unsafeRunSync()
    val (wA, sA, wB, sB, sA2, wC, sC, healthStatus, healthBody) = result
    assertEquals((wA.room, wA.youId, wA.hostId), ("GAME42", "client-a", "client-a"))
    assertEquals(sA.players.keySet, Set("client-a"))
    assertEquals((wB.room, wB.youId, wB.hostId), ("GAME42", "client-b", "client-a"))
    assertEquals(sB.players.keySet, Set("client-a", "client-b"))
    assert(wB.resumeToken.nonEmpty)
    assertEquals(sA2.players.keySet, Set("client-a", "client-b"))
    assertEquals(wC.room, "RAMP27")
    assertEquals(sC.players.keySet, Set("client-c"))
    assertEquals(healthStatus, 200)
    val health = read[RoomHealth](healthBody)
    assertEquals(health.status, "ok")
    assertEquals(health.rooms, 2)
    assertEquals(health.connections, 3)
    assertEquals(health.players, 3)
    assertEquals(health.build, "test-build")
  }

  test("the socket refuses bad rooms, old versions, full rooms and unknown origins") {
    val program = serverResource().use { server =>
      val port = server.port
      val registry = server.registry
      for
        room <- registry.getOrCreate("GAME42")
        _ <- (1 to RoomCode.MaxPlayers).toList.traverse { i =>
               for
                 q <- Queue.bounded[IO, Option[String]](64)
                 _ <- room.join(q, s"filler-$i", ClientMsg.Join(s"Filler$i", s"filler-$i", "", 0, "GAME42"))
               yield ()
             }
        connFull   <- connect(port, "/ws?room=GAME42")
        _          <- send(connFull, ClientMsg.Join("Ninth", "client-9", "", 0, "GAME42"))
        fullError  <- await(connFull.inbox) { case e: ServerMsg.Error => e }
        connBad    <- connect(port, "/ws?room=bad!")
        _          <- send(connBad, ClientMsg.Join("Bad", "client-bad", "", 0, "bad!"))
        badError   <- await(connBad.inbox) { case e: ServerMsg.Error => e }
        connOld    <- connect(port, "/ws?room=RAMP27")
        _          <- send(connOld, ClientMsg.Join("Old", "client-old", "", 0, "RAMP27", version = 999))
        oldError   <- await(connOld.inbox) { case e: ServerMsg.Error => e }
        rejected   <- connect(port, "/ws?room=RAMP27", Some("https://evil.example")).attempt
        _          <- List(close(connFull), close(connBad), close(connOld)).sequence_
      yield (fullError, badError, oldError, rejected)
    }

    val result = program.unsafeRunSync()
    val (fullError, badError, oldError, rejected) = result
    assertEquals(fullError.code, ErrorCodes.RoomFull)
    assertEquals(badError.code, ErrorCodes.BadRoom)
    assertEquals(oldError.code, ErrorCodes.VersionMismatch)
    assert(rejected.isLeft, "an unknown browser origin must not open a socket")
  }

  test("a silent socket is closed after the heartbeat timeout") {
    val settings = RoomSettings(heartbeatTimeoutMs = 100L)
    val program = serverResource(settings).use { server =>
      val port = server.port
      for
        conn   <- connect(port, "/ws?room=TEST99")
        _      <- send(conn, ClientMsg.Join("Silent", "client-silent", "", 0, "TEST99"))
        _      <- await(conn.inbox) { case w: ServerMsg.Welcome => w }
        _      <- IO.sleep(scala.concurrent.duration.DurationInt(250).millis)
        _      <- server.registry.housekeeping
        closed <- awaitClosed(conn.inbox)
        health <- server.registry.health
      yield (closed, health.connections)
    }

    val (closed, connections) = program.unsafeRunSync()
    assertEquals(closed, WsInbox.Closed)
    assertEquals(connections, 0)
  }
