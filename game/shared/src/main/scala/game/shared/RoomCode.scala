package game.shared

import scala.util.Random

/** Rules for private room codes, shared by the browser and the server. */
object RoomCode:
  val MaxPlayers = 8
  val MinLength  = 4
  val MaxLength  = 8
  val Length     = 6

  /** Upper-case letters and digits without look-alikes (0/O, 1/I, L). */
  val Alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

  /** Trim spaces and fold ASCII letters to upper case without locale rules. */
  def normalize(raw: String): String =
    raw.trim.map(c => if c >= 'a' && c <= 'z' then (c - 32).toChar else c)

  def isValid(code: String): Boolean =
    code.length >= MinLength && code.length <= MaxLength && code.forall(Alphabet.contains(_))

  def generate(rng: Random = Random): String =
    val sb = new StringBuilder(Length)
    var i = 0
    while i < Length do
      sb.append(Alphabet.charAt(rng.nextInt(Alphabet.length)))
      i += 1
    sb.toString
