package game.client

import game.shared.RoomCode
import org.scalajs.dom
import org.scalajs.dom.*
import org.scalajs.dom.html.Button
import scala.scalajs.js

/** The room strip: code, online count, connection state, invite copy and solo exit. */
final class RoomBar(onPlaySolo: () => Unit):
  private val bar     = Option(dom.document.getElementById("room-bar"))
  private val codeEl  = Option(dom.document.getElementById("room-code"))
  private val countEl = Option(dom.document.getElementById("room-players"))
  private val stateEl = Option(dom.document.getElementById("room-state"))
  private val copyBtn = Option(dom.document.getElementById("copy-invite-btn")).map(_.asInstanceOf[Button])
  private val soloBtn = Option(dom.document.getElementById("play-solo-btn")).map(_.asInstanceOf[Button])

  private var inviteUrl   = ""
  private var copyTimer   = 0

  copyBtn.foreach(_.addEventListener("click", (_: dom.Event) => copyInviteLink()))
  soloBtn.foreach(_.addEventListener("click", (_: dom.Event) => onPlaySolo()))

  def show(code: String): Unit =
    bar.foreach(_.removeAttribute("hidden"))
    codeEl.foreach(_.textContent = code)
    countEl.foreach(_.textContent = s"1/${RoomCode.MaxPlayers}")

  def hide(): Unit = bar.foreach(_.setAttribute("hidden", ""))

  def setInviteUrl(url: String): Unit = inviteUrl = url

  def setCount(online: Int): Unit = countEl.foreach(_.textContent = s"$online/${RoomCode.MaxPlayers}")

  def setStatus(text: String, tone: String): Unit =
    stateEl.foreach { el =>
      el.textContent = text
      el.setAttribute("data-tone", tone)
    }

  def showPlaySolo(visible: Boolean): Unit =
    soloBtn.foreach { b =>
      if visible then b.removeAttribute("hidden") else b.setAttribute("hidden", "")
    }

  private def legacyCopy(text: String): Boolean =
    try
      val ta = dom.document.createElement("textarea").asInstanceOf[html.TextArea]
      ta.value = text
      ta.setAttribute("readonly", "")
      ta.style.position = "fixed"
      ta.style.opacity = "0"
      dom.document.body.appendChild(ta)
      ta.select()
      val ok = dom.document.asInstanceOf[js.Dynamic].applyDynamic("execCommand")("copy").asInstanceOf[Boolean]
      dom.document.body.removeChild(ta)
      ok
    catch case _: Throwable => false

  private def finishCopy(ok: Boolean): Unit =
    copyBtn.foreach { b =>
      b.textContent = if ok then "✓ Invite link copied" else "Copy failed — use the address bar"
      if copyTimer != 0 then dom.window.clearTimeout(copyTimer)
      copyTimer = dom.window.setTimeout(() => {
        b.textContent = "🔗 Copy invite link"
        copyTimer = 0
      }, 2200)
    }

  /** Copy the current invite URL; fall back to the older execCommand path when needed. */
  def copyInviteLink(): Unit =
    val text = if inviteUrl.nonEmpty then inviteUrl else dom.window.location.href
    val nav  = dom.window.navigator.asInstanceOf[js.Dynamic]
    val clipboard = nav.selectDynamic("clipboard")
    if !js.isUndefined(clipboard) && clipboard != null then
      try
        val promise = clipboard.applyDynamic("writeText")(text)
        promise.applyDynamic("then")(
          js.Any.fromFunction1((_: js.Any) => finishCopy(true)),
          js.Any.fromFunction1((_: js.Any) => finishCopy(legacyCopy(text)))
        )
      catch case _: Throwable => finishCopy(legacyCopy(text))
    else finishCopy(legacyCopy(text))
