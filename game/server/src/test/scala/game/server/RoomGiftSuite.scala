package game.server

import cats.effect.IO
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import game.shared.*
import munit.FunSuite

/** Deterministic gift test through a Room, independent of tick scoring. */
class RoomGiftSuite extends FunSuite:
  private def outbox: IO[Queue[IO, Option[String]]] = Queue.bounded[IO, Option[String]](64)

  private def join(name: String, clientId: String): ClientMsg.Join =
    ClientMsg.Join(name = name, clientId = clientId, userId = "", prestige = 0, room = "GIFT42")

  test("a gift costs 5 points, gives 8 and waits 10 ticks") {
    def ticks(room: Room, n: Int): IO[Unit] =
      (1 to n).toList.foldLeft(IO.unit)((acc, _) => acc *> room.game.tick())

    val (afterGift, afterSameTick, beforeAllowed, beforeSecond, afterSecond) = (for
      registry <- RoomRegistry(clock = IO.pure(1_000_000L), log = _ => IO.unit)
      room     <- registry.getOrCreate("GIFT42")
      qa       <- outbox
      qb       <- outbox
      _        <- room.join(qa, "conn-a", join("Sender", "sender"))
      _        <- room.join(qb, "conn-b", join("Receiver", "receiver"))
      _        <- room.game.debugGrant("conn-a", 10)
      _        <- room.handleMessage("conn-a", ClientMsg.Gift("receiver"))
      afterGift <- room.game.playersSnapshot
      // A second gift on the same tick is refused while the cooldown runs.
      _        <- room.handleMessage("conn-a", ClientMsg.Gift("receiver"))
      afterSameTick <- room.game.playersSnapshot
      _        <- ticks(room, Rules.GIFT_COOLDOWN - 1)
      _        <- room.handleMessage("conn-a", ClientMsg.Gift("receiver"))
      beforeAllowed <- room.game.playersSnapshot
      _        <- room.game.debugGrant("conn-a", 10)
      _        <- ticks(room, 1)
      beforeSecond <- room.game.playersSnapshot
      _        <- room.handleMessage("conn-a", ClientMsg.Gift("receiver"))
      afterSecond <- room.game.playersSnapshot
    yield (afterGift, afterSameTick, beforeAllowed, beforeSecond, afterSecond)).unsafeRunSync()

    assertEquals(afterGift("sender").points, 5)
    assertEquals(afterGift("receiver").points, 8)
    assertEquals(afterGift("sender").lastGiftTick, 0)
    assertEquals(afterSameTick("sender").points, 5)
    assertEquals(afterSameTick("receiver").points, 8)
    assertEquals(afterSameTick("sender").lastGiftTick, 0)
    assertEquals(beforeAllowed("sender").lastGiftTick, 0)
    assertEquals(afterSecond("sender").lastGiftTick, Rules.GIFT_COOLDOWN)
    assertEquals(afterSecond("sender").points, beforeSecond("sender").points - Rules.GIFT_COST)
    assertEquals(afterSecond("receiver").points, beforeSecond("receiver").points + Rules.GIFT_VALUE)
  }
