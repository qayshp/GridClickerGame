package game.shared

import cats.effect.IO
import upickle.default.*

case class SavedPlayerData(x: Int, y: Int, points: Int, upgrades: String) derives ReadWriter

/** Persistence hook for logged-in players. The browser solo build uses [[PlayerStore.noop]]. */
trait PlayerStore:
  def load(userId: String): IO[Option[SavedPlayerData]]
  def save(userId: String, x: Int, y: Int, points: Int, upgrades: Set[String]): IO[Unit]

object PlayerStore:
  val noop: PlayerStore = new PlayerStore:
    def load(userId: String): IO[Option[SavedPlayerData]] = IO.pure(None)
    def save(userId: String, x: Int, y: Int, points: Int, upgrades: Set[String]): IO[Unit] = IO.unit
