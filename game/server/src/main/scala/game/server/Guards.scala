package game.server

final case class RateDecision(allow: Boolean, close: Boolean)

/**
 * Per-connection message rate guard: a token bucket for bursts on top of a
 * one-second window that closes the socket above `closePerSecond`.
 */
final case class RateState(windowStartMs: Long, windowCount: Int, tokens: Double, lastRefillMs: Long):
  def onMessage(nowMs: Long, perSecond: Int, burst: Int, closePerSecond: Int): (RateState, RateDecision) =
    val elapsed   = (nowMs - lastRefillMs).max(0L)
    val refilled  = Math.min(burst.toDouble, tokens + elapsed.toDouble * perSecond.toDouble / 1000.0)
    val reset     = nowMs - windowStartMs >= 1000L
    val start     = if reset then nowMs else windowStartMs
    val count     = (if reset then 0 else windowCount) + 1
    val base      = copy(windowStartMs = start, windowCount = count, tokens = refilled, lastRefillMs = nowMs)
    if count > closePerSecond then (base, RateDecision(allow = false, close = true))
    else if refilled >= 1.0 then (base.copy(tokens = refilled - 1.0), RateDecision(allow = true, close = false))
    else (base, RateDecision(allow = false, close = false))

object RateState:
  def initial(nowMs: Long, burst: Int): RateState = RateState(nowMs, 0, burst.toDouble, nowMs)

/** Which browser origins may open a room socket. Requests without an Origin header pass. */
object OriginPolicy:
  val DefaultAllowed: Set[String] = Set(
    "https://qayshp.github.io",
    "https://gridclicker.freebuff.site",
    "https://pixel-grid-3q91gr-preview.freebuff.site"
  )

  def fromEnv(raw: Option[String]): (Set[String], Boolean) =
    raw.map(_.trim).filter(_.nonEmpty) match
      case Some(list) => (list.split(",").map(_.trim).filter(_.nonEmpty).toSet, false)
      case None       => (DefaultAllowed, true)

  def allowed(origin: Option[String], allowedOrigins: Set[String], allowLocal: Boolean): Boolean =
    origin match
      case None => true
      case Some(o) if allowedOrigins.contains(o) => true
      case Some(o)
          if allowLocal && (
            o.startsWith("http://localhost:") || o == "http://localhost" ||
              o.startsWith("http://127.0.0.1:") || o == "http://127.0.0.1" ||
              o.startsWith("http://[::1]:") || o == "http://[::1]"
          ) =>
        true
      case _ => false
