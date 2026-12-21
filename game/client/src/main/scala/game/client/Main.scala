package game.client

import org.scalajs.dom
import org.scalajs.dom.*
import org.scalajs.dom.html.Canvas
import game.shared.*
import upickle.default.*
import scala.scalajs.js

case class EatAnim(x: Int, y: Int, startMs: Double)
case class WanderAnim(x: Int, y: Int, startMs: Double)
case class HallEntry(name: String, points: Int, wave: Int) derives ReadWriter

object Main:
  val HALL_KEY    = "pixelGridHall"
  val RUN_KEY     = "pixelGridRun"
  val GRID_W      = 30
  val GRID_H      = 20
  val MAX_CELL    = 28
  val MIN_CELL    = 8
  val ANIM_DUR    = 500.0
  val WANDER_DUR  = 280.0

  var cell: Int = MAX_CELL
  var players: Map[String, Player]  = Map.empty
  var food: List[FoodPos]           = Nil
  var monsters: List[Monster]       = Nil
  var tickCount: Int                = 0
  var wave: Int                     = 1
  var modifier: String              = ""
  var lastWave: Int                 = 0
  var waveBannerStart: Double       = 0.0
  var eatAnims: List[EatAnim]       = Nil
  var wanderAnims: List[WanderAnim] = Nil
  var animating: Boolean            = false
  var myId: String  = ""
  var roomClient: RoomClient = null
  var roomBar: RoomBar = null
  var hostId: String = ""
  var roomCode: String = ""
  var soloSession: SoloSession = null

  /** Local hall of fame: the best runs finished on this browser. */
  var hall: List[HallEntry] = Nil
  var runBestPoints: Int = 0
  var runBestWave: Int   = 1
  var muted: Boolean = false
  var audioCtx: js.Dynamic = null
  var hitFlashUntil: Double = 0.0
  var renderCtx: CanvasRenderingContext2D = null
  var renderCanvas: Canvas = null

  def redraw(): Unit =
    if renderCtx != null && renderCanvas != null then renderFrame(renderCtx, renderCanvas)

  /** Tiny synthesized blips; failures are silent so audio never breaks play. */
  def beep(freq: Double, ms: Int, kind: String = "sine"): Unit =
    if muted then return
    try
      if audioCtx == null then
        val modern = js.Dynamic.global.selectDynamic("AudioContext")
        val ctor   = if !js.isUndefined(modern) && modern != null then modern
                     else js.Dynamic.global.selectDynamic("webkitAudioContext")
        audioCtx = js.Dynamic.newInstance(ctor)()
      val ctx  = audioCtx
      // Browsers create the context suspended until the first user gesture.
      if ctx.state.asInstanceOf[String] == "suspended" then ctx.resume()
      val osc  = ctx.createOscillator()
      val gain = ctx.createGain()
      osc.`type` = kind
      osc.frequency.value = freq
      gain.gain.value = 0.04
      osc.connect(gain)
      gain.connect(ctx.destination)
      osc.start()
      dom.window.setTimeout(
        () => try { osc.stop(); gain.disconnect() } catch case _: Throwable => (),
        ms
      )
    catch case _: Throwable => ()

  def loadHall(): List[HallEntry] =
    Option(dom.window.localStorage.getItem(HALL_KEY)).toList
      .flatMap(_.split("\n").toList)
      .flatMap { line =>
        line.split(",").toList match
          case name :: points :: wave :: Nil =>
            for
              p <- points.toIntOption
              w <- wave.toIntOption
            yield HallEntry(name, p, w)
          case _ => None
      }
      .sortBy(-_.points)
      .take(5)

  def saveHall(): Unit =
    dom.window.localStorage.setItem(HALL_KEY, hall.map(e => s"${e.name},${e.points},${e.wave}").mkString("\n"))

  def loadSavedRun(): Option[RunSnapshot] =
    Option(dom.window.localStorage.getItem(RUN_KEY))
      .flatMap(raw => scala.util.Try(read[RunSnapshot](raw)).toOption)
      .filter(s => s.version == 1 && s.players.contains("solo") && s.food.nonEmpty)

  def computeCell(): Int =
    val availW = dom.window.innerWidth.toInt - 4
    val availH = (dom.window.innerHeight * 0.60).toInt
    val c = Math.min(availW / GRID_W, availH / GRID_H)
    Math.max(MIN_CELL, Math.min(MAX_CELL, c))

  def main(args: Array[String]): Unit =
    dom.document.addEventListener("DOMContentLoaded", (_: Event) => init())

  def init(): Unit =
    val canvas = dom.document.getElementById("gameCanvas").asInstanceOf[Canvas]
    val ctx    = canvas.getContext("2d").asInstanceOf[CanvasRenderingContext2D]
    val status = dom.document.getElementById("status")

    def resize(): Unit =
      renderCtx    = ctx
      renderCanvas = canvas
      cell = computeCell()
      canvas.width  = cell * GRID_W
      canvas.height = cell * GRID_H
      renderFrame(ctx, canvas)

    hall  = loadHall()
    muted = Option(dom.window.localStorage.getItem("pixelGridMuted")).contains("1")
    resize()
    dom.window.addEventListener("resize", (_: Event) => resize())
    status.textContent = "Checking login…"

    // Build stamp injected by deploy/sites/prepare.sh; shows the short commit
    // in the footer so a deployed page can be matched to a commit.
    val buildEl  = dom.document.getElementById("build-label")
    val buildRaw = dom.window.asInstanceOf[js.Dynamic].selectDynamic("__pixelGridBuild")
    val build    =
      if js.isUndefined(buildRaw) || buildRaw == null then "dev"
      else buildRaw.toString.trim match
        case "" => "dev"
        case b  => b
    if buildEl != null then
      buildEl.textContent = s"build ${build.take(7)}"
      buildEl.setAttribute("title", s"Page build ${build}")

    def startGuest(): Unit =
      val loginBtn = dom.document.getElementById("login-btn")
      if loginBtn != null then loginBtn.asInstanceOf[html.Anchor].style.display = "inline-block"
      connectGame("Guest", "", canvas, ctx, status)

    val xhr = new dom.XMLHttpRequest()
    xhr.open("GET", "/api/auth/user")
    xhr.withCredentials = true
    xhr.onload = (_: dom.Event) =>
      if xhr.status == 200 then
        val data = js.JSON.parse(xhr.responseText).asInstanceOf[js.Dynamic]
        val user = data.user
        if user == null || js.isUndefined(user) then
          startGuest()
        else
          val firstName = user.firstName.asInstanceOf[js.UndefOr[String]].getOrElse("")
          val userId    = user.id.asInstanceOf[js.UndefOr[String]].getOrElse("")
          val name = firstName.trim match
            case "" => "Player"
            case n  => n
          val logoutBtn = dom.document.getElementById("logout-btn")
          if logoutBtn != null then
            logoutBtn.asInstanceOf[html.Button].style.display = "inline-block"
          connectGame(name, userId, canvas, ctx, status)
      else
        startGuest()
    xhr.onerror = (_: dom.Event) => startGuest()
    xhr.send()

  def connectGame(
    playerName: String,
    userId: String,
    canvas: Canvas,
    ctx: CanvasRenderingContext2D,
    status: dom.Element
  ): Unit =
    val proto = if dom.window.location.protocol == "https:" then "wss:" else "ws:"
    val params = new dom.URLSearchParams(dom.window.location.search)

    /** Accept only a non-empty ws:// or wss:// URL; RoomClient also catches parser errors. */
    def wsUrl(raw: String): Option[String] =
      val u = raw.trim
      val ok =
        (u.startsWith("ws://") && u.length > "ws://".length) ||
          (u.startsWith("wss://") && u.length > "wss://".length)
      if ok then Some(u) else None

    def urlForRoom(code: String): String =
      val p = new dom.URLSearchParams(dom.window.location.search)
      p.set("room", code)
      s"${dom.window.location.origin}${dom.window.location.pathname}?${p.toString()}${dom.window.location.hash}"

    // `?ws=wss://host/ws` overrides the game server baked in at build time
    // (`window.__pixelGridWs`); with neither, local dev uses the page's origin.
    val wsOverride = Option(params.get("ws")).flatMap(wsUrl)
    // Read both flags as properties of `window`: a missing global would throw
    // a ReferenceError, while a missing window property is simply undefined.
    val win            = dom.window.asInstanceOf[js.Dynamic]
    val configuredFlag = win.selectDynamic("__pixelGridWs")
    val configuredWs =
      if js.isUndefined(configuredFlag) || configuredFlag == null then None
      else wsUrl(configuredFlag.toString)

    // A static build with no game server URL flags itself as solo-only (see
    // deploy/sites/prepare.sh), so it starts the shared simulation in the
    // browser immediately instead of attempting a handshake that cannot succeed.
    val soloFlag   = win.selectDynamic("__pixelGridSolo")
    val staticSolo = wsOverride.isEmpty && !js.isUndefined(soloFlag) && soloFlag.asInstanceOf[Boolean]
    val serverUrl: Option[String] =
      wsOverride.orElse(configuredWs).orElse(if staticSolo then None else Some(s"${proto}//${dom.window.location.host}/ws"))

    // Wire up the shop buttons
    val pfBtn = dom.document.getElementById("upgrade-pathfinder-btn")
    if pfBtn != null then
      pfBtn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("pathfinder")))
    val mgBtn = dom.document.getElementById("upgrade-magnet-btn")
    if mgBtn != null then
      mgBtn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("magnet")))
    val spBtn = dom.document.getElementById("upgrade-sprint-btn")
    if spBtn != null then
      spBtn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("sprint")))
    val bnBtn = dom.document.getElementById("upgrade-bounty-btn")
    if bnBtn != null then
      bnBtn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("bounty")))
    val auBtn = dom.document.getElementById("upgrade-aura-btn")
    if auBtn != null then
      auBtn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("aura")))
    val rpBtn = dom.document.getElementById("upgrade-repel-btn")
    if rpBtn != null then
      rpBtn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("repel")))
    val blBtn = dom.document.getElementById("upgrade-blink-btn")
    if blBtn != null then
      blBtn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("blink")))
    val sp2Btn = dom.document.getElementById("upgrade-sprint2-btn")
    if sp2Btn != null then
      sp2Btn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("sprint2")))
    val wd2Btn = dom.document.getElementById("upgrade-ward2-btn")
    if wd2Btn != null then
      wd2Btn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("ward2")))
    val mg2Btn = dom.document.getElementById("upgrade-magnet2-btn")
    if mg2Btn != null then
      mg2Btn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("magnet2")))
    val ocBtn = dom.document.getElementById("upgrade-overclock-btn")
    if ocBtn != null then
      ocBtn.addEventListener("click", (_: dom.Event) => send(ClientMsg.BuyUpgrade("overclock")))
    def recordRun(): Unit =
      if runBestPoints > 0 then
        val safeName = playerName.replace(",", " ").replace("\n", " ").take(12)
        hall       = (HallEntry(safeName, runBestPoints, runBestWave) :: hall).sortBy(-_.points).take(5)
        saveHall()
        runBestPoints = 0
        runBestWave   = 1

    val prBtn = dom.document.getElementById("prestige-btn")
    if prBtn != null then
      prBtn.addEventListener("click", (_: dom.Event) =>
        if dom.window.confirm("Prestige now? Your points, upgrades and combo reset, but every pellet is worth 15% more forever.") then
          recordRun()
          send(ClientMsg.Prestige())
      )
    val giftBtn = dom.document.getElementById("gift-btn")
    if giftBtn != null then
      giftBtn.addEventListener("click", (_: dom.Event) =>
        players.values.filter(p => p.online && p.id != myId).toList.sortBy(_.points).headOption.foreach { target =>
          send(ClientMsg.Gift(target.id))
        }
      )
    def togglePlayerList(): Unit =
      val btn = dom.document.getElementById("players-btn")
      if btn != null then
        val nextOpen = btn.getAttribute("aria-expanded") != "true"
        btn.setAttribute("aria-expanded", nextOpen.toString)
        val listEl = dom.document.getElementById("player-list")
        if listEl != null then
          if nextOpen then listEl.removeAttribute("hidden") else listEl.setAttribute("hidden", "")
    val listBtn = dom.document.getElementById("players-btn")
    if listBtn != null then
      listBtn.addEventListener("click", (_: dom.Event) => togglePlayerList())
      // Space is the dash key, so the toggle handles it directly instead of
      // letting the document shortcut fire.
      listBtn.addEventListener("keydown", (e: dom.KeyboardEvent) =>
        if e.key == " " then
          e.preventDefault()
          e.stopPropagation()
          togglePlayerList()
      )
    def toggleShop(): Unit =
      val btn = dom.document.getElementById("shop-toggle")
      if btn != null then
        val nextOpen = btn.getAttribute("aria-expanded") != "true"
        btn.setAttribute("aria-expanded", nextOpen.toString)
        val body = dom.document.getElementById("shop-body")
        if body != null then
          if nextOpen then body.removeAttribute("hidden") else body.setAttribute("hidden", "")
    val shopBtn = dom.document.getElementById("shop-toggle")
    if shopBtn != null then
      shopBtn.addEventListener("click", (_: dom.Event) => toggleShop())
      shopBtn.addEventListener("keydown", (e: dom.KeyboardEvent) =>
        if e.key == " " then
          e.preventDefault()
          e.stopPropagation()
          toggleShop()
      )
    val rstBtn = dom.document.getElementById("reset-btn")
    if rstBtn != null then
      rstBtn.addEventListener("click", (_: dom.Event) =>
        val allowed = roomClient == null || (myId.nonEmpty && hostId == myId)
        if allowed && dom.window.confirm("Reset the game? All scores, upgrades, food, monsters and waves will be reset for everyone.") then
          recordRun()
          send(ClientMsg.Reset())
      )

    // ---------- manual controls ----------
    // Steering overrides the auto-pilot for a few ticks; clicking, tapping and
    // swiping all work so the game stays playable on touch screens.
    canvas.style.cursor = "crosshair"
    var lastDx = 1
    var lastDy = 0

    val soundBtn = dom.document.getElementById("sound-btn")
    val dashBtn  = dom.document.getElementById("dash-btn")
    val pauseBtn = dom.document.getElementById("pause-btn")
    val speedBtn = dom.document.getElementById("speed-btn")
    val resumePrompt = dom.document.getElementById("resume-prompt")
    val resumeText   = dom.document.getElementById("resume-text")
    val resumeRunBtn = dom.document.getElementById("resume-run-btn")
    val discardRunBtn = dom.document.getElementById("discard-run-btn")
    val maxTouchPoints = dom.window.navigator.asInstanceOf[js.Dynamic].maxTouchPoints
    val touchCapable =
      (!js.isUndefined(maxTouchPoints) && maxTouchPoints.asInstanceOf[Double] > 0) ||
        dom.window.matchMedia("(pointer: coarse)").matches

    def refreshSoloButtons(): Unit =
      if soundBtn != null then
        soundBtn.textContent = if muted then "🔇 Muted" else "🔊 Sound"
      if pauseBtn != null then
        pauseBtn.textContent = if soloSession != null && soloSession.isPaused then "▶ Resume" else "⏸ Pause"
      if speedBtn != null then
        speedBtn.textContent = s"▶ ${if soloSession != null then soloSession.currentSpeed else 1}×"

    /** Touch-only dash control: disabled while the shared cooldown is counting down. */
    def refreshDashButton(): Unit =
      if dashBtn != null then
        val btn = dashBtn.asInstanceOf[html.Button]
        if !touchCapable then btn.style.display = "none"
        else
          btn.style.display = "inline-block"
          players.get(myId) match
            case Some(me) =>
              val ready = Rules.dashReady(me, tickCount)
              val speed = if soloSession != null then soloSession.currentSpeed else 1
              val left  = Rules.dashSecondsLeft(me, tickCount, speed)
              btn.textContent = if ready then "⚡ Dash" else s"⚡ Dash ${left}s"
              btn.disabled = !ready
            case None =>
              btn.textContent = "⚡ Dash"
              btn.disabled = true

    refreshSoloButtons()
    refreshDashButton()

    if soundBtn != null then
      soundBtn.addEventListener("click", (_: dom.Event) =>
        muted = !muted
        dom.window.localStorage.setItem("pixelGridMuted", if muted then "1" else "0")
        refreshSoloButtons()
      )
    if pauseBtn != null then
      pauseBtn.addEventListener("click", (_: dom.Event) =>
        if soloSession != null then
          soloSession.setPaused(!soloSession.isPaused)
          refreshSoloButtons()
          redraw()
      )
    if speedBtn != null then
      speedBtn.addEventListener("click", (_: dom.Event) =>
        if soloSession != null then
          soloSession.cycleSpeed()
          refreshSoloButtons()
      )
    if dashBtn != null then
      dashBtn.addEventListener("click", (_: dom.Event) =>
        players.get(myId) match
          case Some(me) if Rules.dashReady(me, tickCount) =>
            send(ClientMsg.Dash(lastDx, lastDy))
          case _ => ()
      )

    def steerTo(gx: Int, gy: Int): Unit =
      players.get(myId).foreach { me =>
        val (dx, dy) = Rules.normalizeDir(gx - me.x, gy - me.y)
        if dx != 0 || dy != 0 then
          lastDx = dx
          lastDy = dy
          send(ClientMsg.Dir(dx, dy))
      }

    val onKey: js.Function1[dom.KeyboardEvent, Unit] = (e: dom.KeyboardEvent) =>
      val dir = e.key match
        case "ArrowUp" | "w" | "W"    => Some((0, -1))
        case "ArrowDown" | "s" | "S"  => Some((0, 1))
        case "ArrowLeft" | "a" | "A"  => Some((-1, 0))
        case "ArrowRight" | "d" | "D" => Some((1, 0))
        case _                        => None
      dir match
        case Some((dx, dy)) =>
          lastDx = dx
          lastDy = dy
          send(ClientMsg.Dir(dx, dy))
          e.preventDefault()
        case None if e.key == " " =>
          send(ClientMsg.Dash(lastDx, lastDy))
          e.preventDefault()
        case None if e.key == "p" || e.key == "P" =>
          if soloSession != null then
            soloSession.setPaused(!soloSession.isPaused)
            refreshSoloButtons()
            redraw()
        case None => ()
    dom.document.addEventListener("keydown", onKey)

    canvas.addEventListener("click", (e: dom.MouseEvent) =>
      val rect = canvas.getBoundingClientRect()
      steerTo(((e.clientX - rect.left) / cell).toInt, ((e.clientY - rect.top) / cell).toInt)
    )

    var touchStart: Option[(Double, Double)] = None
    canvas.addEventListener("touchstart", (e: dom.TouchEvent) =>
      if e.touches.length > 0 then
        val t = e.touches.item(0)
        touchStart = Some((t.clientX, t.clientY))
    )
    canvas.addEventListener("touchend", (e: dom.TouchEvent) =>
      touchStart.foreach { case (sx, sy) =>
        if e.changedTouches.length > 0 then
          val t  = e.changedTouches.item(0)
          val dx = (t.clientX - sx).toInt
          val dy = (t.clientY - sy).toInt
          if Math.abs(dx) > 12 || Math.abs(dy) > 12 then
            val (nx, ny) = Rules.normalizeDir(dx, dy)
            lastDx = nx
            lastDy = ny
            send(ClientMsg.Dir(nx, ny))
          else
            val rect = canvas.getBoundingClientRect()
            steerTo(((t.clientX - rect.left) / cell).toInt, ((t.clientY - rect.top) / cell).toInt)
      }
      touchStart = None
    )

    var gotState = false

    /** Reset is always available in solo; in a room only the host may reset. */
    def refreshResetVisibility(): Unit =
      val el = dom.document.getElementById("reset-btn")
      if el != null then
        val btn = el.asInstanceOf[html.Button]
        if soloSession != null then btn.style.display = ""
        else if roomClient != null && myId.nonEmpty && hostId.nonEmpty then
          btn.style.display = if hostId == myId then "" else "none"
        else btn.style.display = "none"

    def applyState(state: ServerState): Unit =
      gotState = true
      val now        = dom.window.performance.now()
      val prevPoints = players.get(myId).map(_.points).getOrElse(-1)
      val newEats    = state.eaten.map(f => EatAnim(f.x, f.y, now))
      val newWanders = state.wandered.map(f => WanderAnim(f.x, f.y, now))

      val prevWave = wave
      adoptBoard(state.players, state.food, state.monsters, state.tick, state.wave, state.modifier)
      if lastWave > 0 && state.wave > lastWave then waveBannerStart = now
      if state.wave > lastWave then lastWave = state.wave

      if newEats.nonEmpty || newWanders.nonEmpty then
        eatAnims    = eatAnims.filter(a => now - a.startMs < ANIM_DUR) ++ newEats
        wanderAnims = wanderAnims.filter(a => now - a.startMs < WANDER_DUR) ++ newWanders
        kickAnims(ctx, canvas)

      if prevPoints >= 0 then
        if state.players.get(myId).exists(_.points > prevPoints + 1) then beep(920, 45)
        else if state.players.get(myId).exists(_.points < prevPoints) then
          hitFlashUntil = now + 350
          beep(110, 140, "square")
      if state.wave > prevWave && prevWave > 0 then
        dom.window.setTimeout(() => beep(760, 90), 90)

      updateLeaderboard(state.players)
      updateObjectives(state.objectives)
      players.get(myId).foreach { me =>
        val pts    = s"${me.points} pts"
        val combo  = if me.combo >= 2 then s"  •  ×${me.combo} combo" else ""
        val fever  = if Rules.isFever(me.combo) then "  •  FEVER ×2" else ""
        val manual = if Rules.isSteering(me, tickCount) then "  •  manual" else ""
        val dash   = if Rules.dashReady(me, tickCount) then "  •  ⚡ dash" else ""
        val mod    = if modifier.nonEmpty then s"  •  ${Rules.modifierShort(modifier)}" else ""
        val fx     = if me.effects.isEmpty then ""
                     else "  •  " + me.effects.toList.sortBy(_._1).map((n, t) => s"${Rules.powerupLabel(n)} ${t}s").mkString(", ")
        if me.points > runBestPoints then
          runBestPoints = me.points
          runBestWave   = wave
        val pres   = if me.prestige > 0 then s"  •  ✦P${me.prestige}" else ""
        status.textContent =
          if soloSession != null then s"Solo practice  •  $pts$combo$fever$manual$dash$fx$pres  •  Wave $wave$mod"
          else if userId.isEmpty then s"Guest  •  $pts$combo$fever$manual$dash$fx$pres  •  Wave $wave$mod  •  login to save"
          else s"$playerName  •  $pts$combo$fever$manual$dash$fx$pres  •  Wave $wave$mod"
        updateShopUI(me)
        updatePrestigeUI(me)
        updateGiftUI(me)

        // Remember prestige locally so solo practice keeps it across reloads.
        val stored = Option(dom.window.localStorage.getItem("pixelGridPrestige"))
          .flatMap(s => scala.util.Try(s.toInt).toOption).getOrElse(0)
        if me.prestige > stored then
          dom.window.localStorage.setItem("pixelGridPrestige", me.prestige.toString)
      }

      dom.window.asInstanceOf[js.Dynamic].updateDynamic("__pixelGridState")(write(state))
      if roomBar != null && roomClient != null then
        roomBar.setCount(state.players.values.count(_.online))
      refreshDashButton()
      refreshResetVisibility()
      renderFrame(ctx, canvas)

    var soloStarted = false
    def startSolo(resume: Option[RunSnapshot] = None): Unit =
      if !soloStarted then
        soloStarted = true
        if resumePrompt != null then resumePrompt.asInstanceOf[html.Div].style.display = "none"
        if roomClient != null then
          roomClient.stop()
          roomClient = null
        if roomBar != null then roomBar.hide()
        hostId = ""
        roomCode = ""
        myId = "solo"
        // The preview board is not this run's previous frame: clear the score
        // baseline so starting or resuming does not read as a monster hit.
        players = Map.empty
        val loginBtn = dom.document.getElementById("login-btn")
        if loginBtn != null then loginBtn.asInstanceOf[html.Anchor].style.display = "none"
        val shopPanel = dom.document.getElementById("shop-panel")
        if shopPanel != null then shopPanel.asInstanceOf[html.Div].style.display = "block"
        val resetBtn = dom.document.getElementById("reset-btn")
        if resetBtn != null then resetBtn.asInstanceOf[html.Button].style.display = ""
        val prestigeBtn = dom.document.getElementById("prestige-btn")
        if prestigeBtn != null then prestigeBtn.asInstanceOf[html.Button].style.display = ""
        val giftBtn = dom.document.getElementById("gift-btn")
        if giftBtn != null then giftBtn.asInstanceOf[html.Button].style.display = ""
        status.textContent = if resume.isDefined then "Resuming run…" else "Starting solo practice…"
        val storedPrestige = Option(dom.window.localStorage.getItem("pixelGridPrestige"))
          .flatMap(s => scala.util.Try(s.toInt).toOption).getOrElse(0)
        // Debug-only hooks for inspecting later waves from a static build:
        // ?debugTick=662&debugPoints=600&debugAt=4,4
        val debugTick   = Option(params.get("debugTick")).flatMap(_.toIntOption).getOrElse(0)
        val debugPoints = Option(params.get("debugPoints")).flatMap(_.toIntOption).getOrElse(0)
        val debugAt     = Option(params.get("debugAt")).flatMap { raw =>
          raw.split(",").toList match
            case x :: y :: Nil => for a <- x.toIntOption; b <- y.toIntOption yield (a, b)
            case _             => None
        }
        // SoloSession logs a warning if the browser refuses the write.
        val onSave: String => Unit = raw => dom.window.localStorage.setItem(RUN_KEY, raw)
        soloSession = new SoloSession(
          playerName,
          raw => applyState(read[ServerState](raw)),
          storedPrestige,
          debugTick,
          debugPoints,
          debugAt,
          resume = resume,
          onSave = onSave
        )
        soloSession.start()
        if pauseBtn != null then pauseBtn.asInstanceOf[html.Button].style.display = "inline-block"
        if speedBtn != null then speedBtn.asInstanceOf[html.Button].style.display = "inline-block"
        refreshSoloButtons()

    /** Paint the saved run behind the prompt so the choice shows the board it restores. */
    def showSavedBoard(snapshot: RunSnapshot): Unit =
      val savedWave = Rules.waveAt(snapshot.tick)
      adoptBoard(snapshot.players, snapshot.food, snapshot.monsters, snapshot.tick, savedWave, Rules.modifierFor(savedWave))
      myId = "solo"
      updateLeaderboard(players)
      renderFrame(ctx, canvas)

    def offerResume(snapshot: RunSnapshot): Unit =
      showSavedBoard(snapshot)
      val points = snapshot.players.get("solo").map(_.points).getOrElse(0)
      if resumeText != null then
        resumeText.textContent = s"Resume wave ${Rules.waveAt(snapshot.tick)} · $points pts?"
      if resumePrompt != null then resumePrompt.asInstanceOf[html.Div].style.display = "flex"
      status.textContent = "Saved run found — resume or start fresh."

    if resumeRunBtn != null then
      resumeRunBtn.addEventListener("click", (_: dom.Event) =>
        loadSavedRun() match
          case Some(snapshot) => startSolo(Some(snapshot))
          case None =>
            if resumePrompt != null then resumePrompt.asInstanceOf[html.Div].style.display = "none"
            startSolo()
      )
    if discardRunBtn != null then
      discardRunBtn.addEventListener("click", (_: dom.Event) =>
        dom.window.localStorage.removeItem(RUN_KEY)
        if resumePrompt != null then resumePrompt.asInstanceOf[html.Div].style.display = "none"
        startSolo()
      )

    dom.window.addEventListener("pagehide", (_: dom.Event) =>
      if soloSession != null then soloSession.saveNow()
    )

    /**
     * Enter solo practice from any state: static solo build, unreachable server
     * fallback, or the Play solo button. Keeps the saved-run prompt behavior.
     */
    def enterSoloMode(): Unit =
      if roomClient != null then
        roomClient.stop()
        roomClient = null
      if roomBar != null then roomBar.hide()
      hostId = ""
      roomCode = ""
      if resumePrompt != null then resumePrompt.asInstanceOf[html.Div].style.display = "none"
      // Once solo is chosen, drop the room parameter so a refresh is a plain
      // visit again (which falls back to solo if the server stays offline).
      val soloParams = new dom.URLSearchParams(dom.window.location.search)
      if soloParams.has("room") then
        soloParams.delete("room")
        val qs = soloParams.toString()
        try
          dom.window.history.replaceState(
            null,
            "",
            s"${dom.window.location.pathname}${if qs.nonEmpty then s"?$qs" else ""}${dom.window.location.hash}"
          )
        catch case _: Throwable => ()
      // Keep run-only controls out of the resume prompt.
      val promptLoginBtn = dom.document.getElementById("login-btn")
      if promptLoginBtn != null then promptLoginBtn.asInstanceOf[html.Anchor].style.display = "none"
      val promptResetBtn = dom.document.getElementById("reset-btn")
      if promptResetBtn != null then promptResetBtn.asInstanceOf[html.Button].style.display = "none"
      val promptDashBtn = dom.document.getElementById("dash-btn")
      if promptDashBtn != null then promptDashBtn.asInstanceOf[html.Button].style.display = "none"
      val promptPrestigeBtn = dom.document.getElementById("prestige-btn")
      if promptPrestigeBtn != null then promptPrestigeBtn.asInstanceOf[html.Button].style.display = "none"
      val promptGiftBtn = dom.document.getElementById("gift-btn")
      if promptGiftBtn != null then promptGiftBtn.asInstanceOf[html.Button].style.display = "none"
      // Debug URLs always start a deterministic fresh run instead of prompting.
      val hasDebug = List("debugTick", "debugPoints", "debugAt")
        .exists(key => Option(params.get(key)).exists(_.nonEmpty))
      loadSavedRun() match
        case Some(snapshot) if !hasDebug => offerResume(snapshot)
        case _                           => startSolo()

    if serverUrl.isEmpty then
      // No game server is configured (static solo build).
      enterSoloMode()
    else
      val rawRoom = Option(params.get("room")).map(RoomCode.normalize).filter(_.nonEmpty)
      val hadRoom = rawRoom.nonEmpty
      val chosen  = rawRoom.getOrElse(RoomCode.generate())
      // The auto-generated code is written to the address bar only after the
      // join succeeds, so an offline plain visit stays a plain visit on refresh.
      roomCode = chosen
      roomBar  = new RoomBar(() => enterSoloMode())
      roomBar.show(chosen)
      roomBar.setInviteUrl(urlForRoom(chosen))
      roomBar.setStatus("Connecting…", "warn")
      roomBar.showPlaySolo(false)
      if resumePrompt != null then resumePrompt.asInstanceOf[html.Div].style.display = "none"
      val resetBtn = dom.document.getElementById("reset-btn")
      if resetBtn != null then resetBtn.asInstanceOf[html.Button].style.display = "none"
      if !RoomCode.isValid(chosen) then
        roomBar.setStatus("Invalid invite code", "err")
        roomBar.showPlaySolo(true)
        status.textContent = "That invite link has an invalid room code. Play solo or ask for a new link."
      else
        val storedPrestige = Option(dom.window.localStorage.getItem("pixelGridPrestige"))
          .flatMap(s => scala.util.Try(s.toInt).toOption).getOrElse(0)
        val bar = roomBar
        roomClient = new RoomClient(
          serverUrl = serverUrl.get,
          roomCode = chosen,
          playerName = playerName,
          userId = userId,
          prestige = storedPrestige,
          handlers = RoomHandlers(
            onConnecting = () => {
              if !gotState then bar.setStatus("Connecting…", "warn")
            },
            onReconnecting = (attempt) => {
              bar.setStatus(if attempt <= 1 then "Reconnecting…" else s"Reconnecting… ($attempt)", "warn")
            },
            onWelcome = (w) => {
              myId = w.youId
              hostId = w.hostId
              roomCode = w.room
              if !hadRoom then
                params.set("room", w.room)
                dom.window.history.replaceState(
                  null,
                  "",
                  s"${dom.window.location.pathname}?${params.toString()}${dom.window.location.hash}"
                )
              bar.show(w.room)
              bar.setInviteUrl(urlForRoom(w.room))
              bar.setStatus("Connected", "ok")
              bar.showPlaySolo(false)
              val shopPanel = dom.document.getElementById("shop-panel")
              if shopPanel != null then shopPanel.asInstanceOf[html.Div].style.display = "block"
              refreshResetVisibility()
            },
            onState = (state) => applyState(state),
            onHostChanged = (newHost) => {
              hostId = newHost
              updateLeaderboard(players)
              refreshResetVisibility()
            },
            onNotice = (err) => {
              bar.setStatus(err.message, "warn")
              status.textContent = err.message
            },
            onUnavailable = (message, neverConnected) => {
              bar.setStatus(message, "err")
              status.textContent = message
              hostId = ""
              refreshResetVisibility()
              // A plain visit falls back to solo on its own; an invite link
              // offers the button instead of switching silently.
              if !hadRoom && neverConnected then enterSoloMode()
              else bar.showPlaySolo(true)
            },
            onFatal = (err) => {
              bar.setStatus(err.message, "err")
              status.textContent = err.message
              bar.showPlaySolo(true)
              hostId = ""
              myId = ""
              refreshResetVisibility()
            }
          )
        )
        roomClient.start()

  def updateShopUI(me: Player): Unit =
    val items = List(
      ("upgrade-pathfinder-btn", "pathfinder", "Pathfinder ★",  "Moves toward nearest food",             Rules.UPGRADE_COSTS("pathfinder")),
      ("upgrade-sprint-btn",     "sprint",     "Sprint ⚡",     "2 squares/tick, eats both",              Rules.UPGRADE_COSTS("sprint")),
      ("upgrade-bounty-btn",     "bounty",     "Bounty ✦",     "Doubles the value of every pellet",      Rules.UPGRADE_COSTS("bounty")),
      ("upgrade-magnet-btn",     "magnet",     "Magnet ◆",     "Pulls a pellet 1 step closer/tick",      Rules.UPGRADE_COSTS("magnet")),
      ("upgrade-repel-btn",      "repel",      "Repel ⊗",      "Pushes monsters away within 3 squares",  Rules.UPGRADE_COSTS("repel")),
      ("upgrade-ward-btn",       "ward",       "Ward ▣",       "Monster hits cost 2 instead of 5",       Rules.UPGRADE_COSTS("ward")),
      ("upgrade-aura-btn",       "aura",       "Aura ◉",       "Auto-eats adjacent food after moving",   Rules.UPGRADE_COSTS("aura")),
      ("upgrade-feast-btn",      "feast",      "Feast ✹",      "Food is worth 50% more",                 Rules.UPGRADE_COSTS("feast")),
      ("upgrade-blink-btn",      "blink",      "Blink ◈",      "Teleport away instead of taking damage", Rules.UPGRADE_COSTS("blink")),
      ("upgrade-sprint2-btn",    "sprint2",    "Sprint II ⚡",  "Moves 3 squares per tick",               Rules.UPGRADE_COSTS("sprint2")),
      ("upgrade-ward2-btn",      "ward2",      "Ward II ▣",    "Monster hits cost 1 point",              Rules.UPGRADE_COSTS("ward2")),
      ("upgrade-magnet2-btn",    "magnet2",    "Magnet II ◆",  "Pulls two pellets closer each tick",     Rules.UPGRADE_COSTS("magnet2"))
    )

    // Bought upgrades leave the grid entirely. A button with a price is always
    // something you can still buy; bought items live in the green Owned strip.
    val ownedChips = scala.collection.mutable.ListBuffer.empty[String]
    var ownedCount = 0
    items.foreach { case (btnId, upgradeId, label, desc, cost) =>
      val el = dom.document.getElementById(btnId)
      if el != null then
        val b = el.asInstanceOf[html.Button]
        if me.upgrades.contains(upgradeId) then
          ownedCount += 1
          val hadFocus = dom.document.activeElement == b
          b.style.display = "none"
          b.disabled = true
          b.setAttribute("data-state", "owned")
          ownedChips += s"""<span class="owned-chip" title="$desc">$label</span>"""
          // Do not drop focus on the floor when the bought button disappears.
          if hadFocus then
            val toggle = dom.document.getElementById("shop-toggle")
            if toggle != null then toggle.asInstanceOf[html.Button].focus()
        else
          b.style.display = ""
          b.title = desc
          val d = s"""<span class="btn-desc">$desc</span>"""
          if me.points >= cost then
            b.innerHTML = s"$label &mdash; $cost pts$d"
            b.disabled = false
            b.setAttribute("data-state", "ready")
          else
            b.innerHTML = s"""$label &mdash; $cost pts &nbsp;<span class="btn-need">need ${cost - me.points} more</span>$d"""
            b.disabled = true
            b.setAttribute("data-state", "short")
    }

    // Repeatable endgame upgrade: cost rises 50% each level, +1 point per pellet per level.
    val oc = dom.document.getElementById("upgrade-overclock-btn")
    if oc != null then
      val b        = oc.asInstanceOf[html.Button]
      val ocCost   = Rules.overclockCost(me.overclock)
      b.style.display = ""
      b.innerHTML  = s"""Overclock ⟳ &mdash; $ocCost pts &nbsp;<span class="oc-level">Lv ${me.overclock}</span><span class="btn-desc">Repeatable: +1 point per pellet at every level</span>"""
      b.disabled   = me.points < ocCost
      b.setAttribute("data-state", if me.points >= ocCost then "ready" else "short")

    val count = dom.document.getElementById("shop-count")
    if count != null then count.textContent = s"$ownedCount/${items.size} owned"
    val wrap = dom.document.getElementById("owned-wrap")
    val list = dom.document.getElementById("owned-list")
    if wrap != null && list != null then
      if ownedChips.isEmpty then
        wrap.setAttribute("hidden", "")
        list.innerHTML = ""
      else
        wrap.removeAttribute("hidden")
        list.innerHTML = ownedChips.mkString

  def escapeHtml(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

  def updateLeaderboard(ps: Map[String, Player]): Unit =
    val el = dom.document.getElementById("leaderboard")
    if el == null then return
    val sorted = ps.values.toList.sortWith { (a, b) =>
      if a.online != b.online then a.online
      else a.points > b.points
    }
    val chips = sorted.map { p =>
      val you  = if p.id == myId then """ <span class="lb-you">YOU</span>""" else ""
      val dotColor = if p.online then p.color else "#666688"
      val dot  = s"""<span class="lb-dot" style="color:${escapeHtml(dotColor)}">●</span>"""
      val cls  = (if p.online then "" else " lb-offline") + (if p.id == myId then " lb-mine" else "")
      s"""<span class="lb-chip$cls">$dot ${escapeHtml(p.name)}$you <span class="lb-score">${p.points}</span></span>"""
    }.mkString
    val best = hall.take(3).map { e =>
      s"""<span class="lb-chip lb-hall">🏆 ${escapeHtml(e.name)} <span class="lb-score">${e.points}</span></span>"""
    }.mkString
    val bestBlock = if best.nonEmpty then s"""<span class="lb-label">Best</span>$best""" else ""
    el.innerHTML = s"""<span class="lb-label">Players</span>$chips$bestBlock"""

    // Full player list, readable at a glance and independent of the chip row.
    val list = dom.document.getElementById("player-list")
    if list != null then
      val rows = sorted.map { p =>
        // Away pieces are grey on the board, so their swatch is grey too.
        val swatchColor = if p.online then " style=\"background:" + escapeHtml(p.color) + "\"" else ""
        val swatch = s"""<span class="pl-swatch${if p.online then "" else " off"}"$swatchColor aria-hidden="true"></span>"""
        val you    = if p.id == myId then """<span class="pl-you">YOU</span>""" else ""
        val host   = if hostId.nonEmpty && p.id == hostId then """<span class="pl-host">HOST</span>""" else ""
        val state  = if p.online then "online" else "away"
        val pres   = if p.prestige > 0 then s" · Prestige Lv ${p.prestige}" else ""
        val cls    = if p.id == myId then " you" else ""
        val here   = if p.id == myId then " aria-current=\"true\"" else ""
        s"""<div class="pl-row$cls"$here>$swatch<span class="pl-who"><span class="pl-name">${escapeHtml(p.name)}$you$host</span><span class="pl-meta">$state$pres</span></span><span class="pl-score">${p.points}</span></div>"""
      }.mkString
      list.innerHTML = if rows.isEmpty then """<div class="pl-empty">No players yet.</div>""" else rows
    val count = dom.document.getElementById("players-count")
    if count != null then count.textContent = ps.size.toString

  def updateGiftUI(me: Player): Unit =
    val el = dom.document.getElementById("gift-btn")
    if el == null then return
    val b = el.asInstanceOf[html.Button]
    players.values.filter(p => p.online && p.id != myId).toList.sortBy(_.points).headOption match
      case Some(target) =>
        b.textContent = s"🎁 ${Rules.GIFT_COST}→${Rules.GIFT_VALUE} · ${target.name}"
        b.title       = s"Send ${Rules.GIFT_COST} points; ${target.name} gets ${Rules.GIFT_VALUE}."
        b.disabled = me.points < Rules.GIFT_COST
      case None =>
        b.textContent = "🎁 Gift — no one to gift"
        b.title       = ""
        b.disabled = true

  def updatePrestigeUI(me: Player): Unit =
    val el = dom.document.getElementById("prestige-btn")
    if el == null then return
    val b    = el.asInstanceOf[html.Button]
    val can  = me.points >= Rules.PRESTIGE_COST
    b.innerHTML =
      if can then s"✦ Prestige ready · Lv ${me.prestige}"
      else s"✦ Prestige · ${Rules.PRESTIGE_COST - me.points} more"
    b.disabled = !can

  def updateObjectives(objs: List[Objective]): Unit =
    val el = dom.document.getElementById("objectives")
    if el == null then return
    if objs.isEmpty then el.innerHTML = ""
    else
      val chips = objs.map { o =>
        val done = if o.done then " done" else ""
        val mark = if o.done then "✔ " else ""
        s"""<span class="obj-chip$done">$mark${o.label} <span class="obj-prog">${o.progress}/${o.target}</span> <span class="obj-reward">+${o.reward}</span></span>"""
      }.mkString
      el.innerHTML = s"""<span class="obj-label">Objectives</span>$chips"""

  def send(msg: ClientMsg): Unit =
    if soloSession != null then soloSession.send(msg)
    else if roomClient != null then roomClient.send(msg)

  // ---------- animation loop ----------

  def kickAnims(ctx: CanvasRenderingContext2D, canvas: Canvas): Unit =
    if !animating && (eatAnims.nonEmpty || wanderAnims.nonEmpty) then
      animating = true
      dom.window.requestAnimationFrame((_: Double) => tickAnims(ctx, canvas))

  def tickAnims(ctx: CanvasRenderingContext2D, canvas: Canvas): Unit =
    val now = dom.window.performance.now()
    eatAnims    = eatAnims.filter(a => now - a.startMs < ANIM_DUR)
    wanderAnims = wanderAnims.filter(a => now - a.startMs < WANDER_DUR)
    renderFrame(ctx, canvas)
    if eatAnims.nonEmpty || wanderAnims.nonEmpty then
      dom.window.requestAnimationFrame((_: Double) => tickAnims(ctx, canvas))
    else
      animating = false

  // ---------- rendering ----------

  /** Single writer for the board state shared by live frames and the resume preview. */
  def adoptBoard(
    ps: Map[String, Player],
    fd: List[FoodPos],
    ms: List[Monster],
    tick: Int,
    wv: Int,
    mod: String
  ): Unit =
    players   = ps
    food      = fd
    monsters  = ms
    tickCount = tick
    wave      = wv
    modifier  = mod

  def renderFrame(ctx: CanvasRenderingContext2D, canvas: Canvas): Unit =
    val w = canvas.width
    val h = canvas.height
    val c = cell

    ctx.fillStyle = "#0d0d1a"
    ctx.fillRect(0, 0, w, h)

    ctx.strokeStyle = "#1a1a36"
    ctx.lineWidth = 1
    for x <- 0 to GRID_W do
      ctx.beginPath(); ctx.moveTo(x * c, 0); ctx.lineTo(x * c, h); ctx.stroke()
    for y <- 0 to GRID_H do
      ctx.beginPath(); ctx.moveTo(0, y * c); ctx.lineTo(w, y * c); ctx.stroke()

    for
      gx <- 0 until GRID_W
      gy <- 0 until GRID_H
      if Rules.isWall(gx, gy)
    do drawWall(ctx, gx, gy, c)
    for ((gx, gy), partner) <- Rules.PORTALS do drawPortal(ctx, gx, gy, partner, c)

    for f <- food do drawFood(ctx, f, c)
    for m <- monsters do drawMonster(ctx, m, c)
    for (_, p) <- players do drawPlayer(ctx, p, p.id == myId, c, w, h)

    val now = dom.window.performance.now()
    for a <- wanderAnims do drawWanderAnim(ctx, a, c, now)
    for a <- eatAnims do drawEatAnim(ctx, a, c, now)

    // Fog modifier: only a square around the current player stays visible.
    if modifier == Rules.FOG then
      players.get(myId).foreach { me =>
        val r  = 5
        val x0 = Math.max(0, me.x - r) * c
        val y0 = Math.max(0, me.y - r) * c
        val x1 = Math.min(GRID_W, me.x + r + 1) * c
        val y1 = Math.min(GRID_H, me.y + r + 1) * c
        ctx.save()
        ctx.fillStyle = "rgba(4,4,10,0.94)"
        ctx.fillRect(0, 0, w, y0)
        ctx.fillRect(0, y1, w, h - y1)
        ctx.fillRect(0, y0, x0, y1 - y0)
        ctx.fillRect(x1, y0, w - x1, y1 - y0)
        ctx.strokeStyle = "#26304a"
        ctx.lineWidth = 1
        ctx.strokeRect(x0, y0, x1 - x0, y1 - y0)
        ctx.restore()
      }

    // Tick counter — bottom-right corner of canvas
    ctx.save()
    ctx.font      = s"${Math.max(7, c / 4)}px monospace"
    ctx.fillStyle = "#2a2a55"
    ctx.textAlign = "right"
    ctx.fillText(s"tick $tickCount", w - 4, h - 4)
    ctx.textAlign = "left"
    ctx.fillStyle = "#47477a"
    ctx.fillText(s"wave $wave", 4, h - 4)
    ctx.restore()

    // Hit flash and pause overlay.
    val nowMs = dom.window.performance.now()
    if nowMs < hitFlashUntil then
      ctx.save()
      ctx.globalAlpha = Math.min(1.0, (hitFlashUntil - nowMs) / 350.0) * 0.28
      ctx.fillStyle   = "#ff2200"
      ctx.fillRect(0, 0, w, h)
      ctx.restore()
    if soloSession != null && soloSession.isPaused then
      ctx.save()
      ctx.fillStyle = "rgba(4,4,12,0.55)"
      ctx.fillRect(0, 0, w, h)
      ctx.fillStyle = "#ccddff"
      ctx.font      = s"bold ${Math.max(14, c).toInt}px monospace"
      ctx.textAlign = "center"
      ctx.fillText("PAUSED", w / 2, h / 2)
      ctx.font      = s"${Math.max(9, c / 2).toInt}px monospace"
      ctx.fillStyle = "#7b8ff5"
      ctx.fillText("press P to resume", w / 2, h / 2 + Math.max(14, c))
      ctx.restore()

    // Active timed power-ups, listed in the top-left corner.
    players.get(myId).foreach { me =>
      if me.effects.nonEmpty then
        ctx.save()
        ctx.font      = s"bold ${Math.max(8, c / 3)}px monospace"
        ctx.textAlign = "left"
        var ey        = Math.max(12, c / 2)
        me.effects.toList.sortBy(_._1).foreach { case (name, ticks) =>
          val col = name match
            case Rules.RUSH   => "#ffaa33"
            case Rules.SHIELD => "#66ddff"
            case Rules.FRENZY => "#ff66cc"
            case _            => "#ffffff"
          ctx.fillStyle   = col
          ctx.shadowColor = col; ctx.shadowBlur = 8
          ctx.fillText(s"${Rules.powerupLabel(name)} ${ticks}s", 6, ey)
          ey += Math.max(11, c / 2)
        }
        ctx.restore()
    }

    // Fever banner while the current player's streak is hot
    players.get(myId).filter(p => p.online && Rules.isFever(p.combo)).foreach { p =>
      ctx.save()
      ctx.font      = s"bold ${Math.max(12, c * 0.9).toInt}px monospace"
      ctx.textAlign = "center"
      ctx.fillStyle = "#ff9922"
      ctx.shadowColor = "#ff5500"; ctx.shadowBlur = 16
      ctx.fillText(s"FEVER ×${p.combo}", w / 2, 22)
      ctx.restore()
    }

    // Wave banner: one second of glow when a new wave starts
    val bannerAge = now - waveBannerStart
    if waveBannerStart > 0 && bannerAge < 1500 then
      ctx.save()
      ctx.globalAlpha = Math.max(0.0, 1.0 - bannerAge / 1500.0) * 0.9
      ctx.font        = s"bold ${Math.max(16, c * 1.4).toInt}px monospace"
      ctx.textAlign = "center"
      ctx.fillStyle = "#ffe84d"
      ctx.shadowColor = "#ffe84d"; ctx.shadowBlur = 18
      ctx.fillText(s"WAVE $wave", w / 2, h / 3)
      var lineY = h / 3 + Math.max(14, c * 1.2)
      if Rules.isBossWave(wave) then
        ctx.font      = s"bold ${Math.max(11, c * 0.8).toInt}px monospace"
        ctx.fillStyle = "#ff4433"
        ctx.fillText("BOSS WAVE", w / 2, lineY)
        lineY += Math.max(14, c * 1.1)
      if modifier.nonEmpty then
        ctx.font      = s"bold ${Math.max(10, c * 0.7).toInt}px monospace"
        ctx.fillStyle = "#ffaa44"
        ctx.fillText(Rules.modifierShort(modifier), w / 2, lineY)
      ctx.restore()

  def drawWall(ctx: CanvasRenderingContext2D, x: Int, y: Int, c: Int): Unit =
    val px = x * c
    val py = y * c
    ctx.save()
    ctx.fillStyle = "#1b2333"
    ctx.fillRect(px, py, c, c)
    ctx.fillStyle = "#2b3750"
    ctx.fillRect(px, py, c, Math.max(2, c / 7))
    ctx.strokeStyle = "#3a4a6a"
    ctx.lineWidth = 1
    ctx.strokeRect(px + 0.5, py + 0.5, c - 1, c - 1)
    ctx.restore()

  def drawPortal(
    ctx: CanvasRenderingContext2D,
    x: Int,
    y: Int,
    partner: (Int, Int),
    c: Int
  ): Unit =
    val px    = x * c
    val py    = y * c
    val color = if y < GRID_H / 2 then "#44ddff" else "#cc66ff"
    ctx.save()
    ctx.globalAlpha = 0.16
    ctx.fillStyle   = color
    ctx.fillRect(px, py, c, c)
    ctx.globalAlpha = 0.85
    ctx.strokeStyle = color
    ctx.shadowColor = color
    ctx.shadowBlur  = 10
    ctx.lineWidth   = 1.5
    ctx.beginPath(); ctx.arc(px + c / 2.0, py + c / 2.0, c * 0.30, 0, 2 * Math.PI); ctx.stroke()
    ctx.fillStyle = color
    ctx.beginPath(); ctx.arc(px + c / 2.0, py + c / 2.0, (c * 0.10).max(1.5), 0, 2 * Math.PI); ctx.fill()
    ctx.restore()

  /** Filled triangle on the leading edge: where the last step went. */
  def drawDirArrow(
    ctx: CanvasRenderingContext2D,
    px: Int,
    py: Int,
    c: Int,
    dx: Int,
    dy: Int,
    color: String
  ): Unit =
    if (dx == 0 && dy == 0) || c < 8 then return
    val small = c < 16
    val cx    = px + c / 2.0
    val cy    = py + c / 2.0
    // Small phone cells need a bigger solid fill; a thick outline would eat it.
    val edge  = c / 2.0 - (if small then 0.5 else Math.max(1.0, c * 0.08))
    val len   = if small then Math.max(5.0, c * 0.50) else Math.max(4.0, c * 0.38)
    val half  = if small then Math.max(2.5, c * 0.22) else Math.max(2.0, c * 0.19)
    val tipX  = cx + dx * edge
    val tipY  = cy + dy * edge
    val baseX = cx + dx * (edge - len)
    val baseY = cy + dy * (edge - len)
    val perpX = if dy != 0 then half else 0.0
    val perpY = if dx != 0 then half else 0.0
    ctx.save()
    ctx.beginPath()
    ctx.moveTo(tipX, tipY)
    ctx.lineTo(baseX + perpX, baseY + perpY)
    ctx.lineTo(baseX - perpX, baseY - perpY)
    ctx.closePath()
    ctx.fillStyle   = color
    ctx.lineJoin    = "round"
    if small then
      // A soft dark halo gives contrast without shrinking the visible fill.
      ctx.shadowColor = "rgba(0,0,0,0.95)"
      ctx.shadowBlur  = 2
      ctx.fill()
    else
      ctx.strokeStyle = "rgba(0,0,0,0.9)"
      ctx.lineWidth   = Math.max(1.0, c * 0.06)
      ctx.shadowBlur  = 0
      ctx.fill()
      ctx.stroke()
    ctx.restore()

  def drawMonster(ctx: CanvasRenderingContext2D, m: Monster, c: Int): Unit =
    val mx  = m.x * c
    val my  = m.y * c
    val pad = (if m.kind == Rules.BRUTE then c / 9 else c / 6).max(1)
    val bw  = c - pad * 2
    val bh  = c - pad * 2
    val (body, highlight, glow, eye) = m.kind match
      case Rules.STALKER => ("#4a0d66", "#7a1faa", "#bb33ff", "#66ffcc")
      case Rules.DRIFTER => ("#1d4a5c", "#2d7a99", "#66ddff", "#e8fbff")
      case Rules.BRUTE   => ("#5c0008", "#a80018", "#ff2200", "#ffdd33")
      case _             => ("#771100", "#bb1100", "#ff2200", "#ffcc00")

    ctx.save()
    ctx.shadowColor = glow; ctx.shadowBlur = if m.kind == Rules.BRUTE then 22 else 14

    // Body
    ctx.fillStyle = body
    ctx.fillRect(mx + pad, my + pad, bw, bh)

    // Upper highlight
    ctx.fillStyle = highlight
    ctx.fillRect(mx + pad, my + pad, bw, bh / 2)

    // Jagged bottom edge (teeth)
    ctx.fillStyle = "#0d0d1a"
    val teeth = 3
    val tw    = bw / (teeth * 2)
    for i <- 0 until teeth do
      ctx.fillRect(mx + pad + i * tw * 2, my + pad + bh - (c / 5).max(2), tw, (c / 5).max(2))

    // Brutes wear a crown so bosses read instantly
    if m.kind == Rules.BRUTE then
      ctx.fillStyle = "#ffd166"
      val crown = (c / 5).max(3)
      for i <- 0 until 3 do
        ctx.fillRect(mx + pad + i * (bw / 3) + 1, my + pad - crown / 2, (bw / 5).max(2), crown / 2)

    // Eyes
    ctx.shadowColor = glow; ctx.shadowBlur = 10
    ctx.fillStyle   = eye
    val ew = (c / 7).max(2)
    val ey = my + pad + bh * 2 / 5
    ctx.fillRect(mx + pad + bw / 4 - ew / 2, ey, ew, ew)
    ctx.fillRect(mx + pad + bw * 3 / 4 - ew / 2, ey, ew, ew)

    // Face the way the monster last walked, even when it jumps two cells.
    ctx.shadowBlur = 0
    drawDirArrow(ctx, mx, my, c, m.moveDx, m.moveDy, "#ffffff")

    ctx.restore()

  def drawWanderAnim(ctx: CanvasRenderingContext2D, a: WanderAnim, c: Int, now: Double): Unit =
    val t   = ((now - a.startMs) / WANDER_DUR).min(1.0)
    val cx  = a.x * c + c / 2.0
    val cy  = a.y * c + c / 2.0
    val r   = (1.0 - t * 0.6) * c * 0.38
    ctx.save()
    ctx.globalAlpha = (1.0 - t) * 0.45
    ctx.strokeStyle = "#9988bb"
    ctx.lineWidth   = 1.2
    ctx.beginPath(); ctx.arc(cx, cy, r.max(1), 0, 2 * Math.PI); ctx.stroke()
    ctx.globalAlpha = (1.0 - t) * 0.2
    ctx.fillStyle = "#6655aa"
    ctx.beginPath(); ctx.arc(cx, cy, (r * 0.5).max(1), 0, 2 * Math.PI); ctx.fill()
    ctx.restore()

  def drawEatAnim(ctx: CanvasRenderingContext2D, a: EatAnim, c: Int, now: Double): Unit =
    val t     = ((now - a.startMs) / ANIM_DUR).min(1.0)
    val cx    = a.x * c + c / 2.0
    val cy    = a.y * c + c / 2.0
    val eased = 1.0 - Math.pow(1.0 - t, 2)
    val alpha = (1.0 - t) * 0.9

    ctx.save()
    ctx.globalAlpha = alpha

    val outerR = eased * c * 0.9
    ctx.strokeStyle = "#ffe84d"
    ctx.lineWidth   = (3 * (1.0 - t)).max(0.5)
    ctx.shadowColor = "#ffe84d"
    ctx.shadowBlur  = 10
    ctx.beginPath(); ctx.arc(cx, cy, outerR, 0, 2 * Math.PI); ctx.stroke()

    val innerR = eased * c * 0.45
    ctx.strokeStyle = "#ffffff"
    ctx.lineWidth   = (2 * (1.0 - t)).max(0.3)
    ctx.shadowBlur  = 0
    ctx.beginPath(); ctx.arc(cx, cy, innerR, 0, 2 * Math.PI); ctx.stroke()

    ctx.fillStyle   = "#ffe84d"
    ctx.shadowColor = "#ffe84d"
    ctx.shadowBlur  = 6
    val dotR = (c / 10).max(2).toDouble
    for i <- 0 until 6 do
      val angle = (i * Math.PI / 3.0) + t * 0.8
      val dist  = eased * c * 0.75
      val dx    = cx + Math.cos(angle) * dist
      val dy    = cy + Math.sin(angle) * dist
      ctx.beginPath(); ctx.arc(dx, dy, dotR * (1.0 - t * 0.6), 0, 2 * Math.PI); ctx.fill()

    ctx.restore()

  def drawFood(ctx: CanvasRenderingContext2D, f: FoodPos, c: Int): Unit =
    val fx   = f.x * c
    val fy   = f.y * c
    val size = (c / 3).max(4)
    val off  = (c - size) / 2
    ctx.save()
    ctx.shadowColor = "#ffe84d"; ctx.shadowBlur = 12
    ctx.fillStyle   = "#ffe84d"
    ctx.fillRect(fx + off, fy + off, size, size)
    val dot = (size / 3).max(1)
    ctx.fillStyle = "#fff9c4"
    ctx.fillRect(fx + off + dot, fy + off + dot, dot, dot)
    ctx.restore()

  def drawPlayer(ctx: CanvasRenderingContext2D, p: Player, isMe: Boolean, c: Int, w: Int, h: Int): Unit =
    val px = p.x * c
    val py = p.y * c
    val hasPf = p.upgrades.contains("pathfinder")

    ctx.save()

    // Blink ring — teal, outermost (drawn first)
    val hasBl = p.upgrades.contains("blink")
    if hasBl && p.online then
      ctx.globalAlpha = 0.22
      ctx.strokeStyle = "#00ccee"
      ctx.lineWidth   = 1.5
      ctx.strokeRect(px - 5, py - 5, c + 10, c + 10)
      ctx.globalAlpha = 0.07
      ctx.fillStyle   = "#00aacc"
      ctx.fillRect(px - 5, py - 5, c + 10, c + 10)
      ctx.globalAlpha = 1.0

    // Repel ring — blue, slightly larger than cell (drawn first)
    val hasRp = p.upgrades.contains("repel")
    if hasRp && p.online then
      ctx.globalAlpha = 0.30
      ctx.strokeStyle = "#4488ff"
      ctx.lineWidth   = 1.5
      ctx.strokeRect(px - 3, py - 3, c + 6, c + 6)
      ctx.globalAlpha = 0.10
      ctx.fillStyle   = "#2266cc"
      ctx.fillRect(px - 3, py - 3, c + 6, c + 6)
      ctx.globalAlpha = 1.0

    // Aura ring (drawn first, behind everything)
    val hasAu = p.upgrades.contains("aura")
    if hasAu && p.online then
      ctx.globalAlpha = 0.28
      ctx.strokeStyle = "#88ff88"
      ctx.lineWidth   = 2
      ctx.strokeRect(px - 1, py - 1, c + 2, c + 2)
      ctx.globalAlpha = 1.0

    // Power-up auras
    if p.online && p.effects.contains(Rules.SHIELD) then
      ctx.globalAlpha = 0.45
      ctx.strokeStyle = "#66ddff"
      ctx.lineWidth   = 2
      ctx.strokeRect(px + 0.5, py + 0.5, c - 1, c - 1)
      ctx.globalAlpha = 1.0
    if p.online && (p.effects.contains(Rules.RUSH) || p.effects.contains(Rules.FRENZY)) then
      ctx.globalAlpha = 0.30
      ctx.fillStyle   = if p.effects.contains(Rules.FRENZY) then "#ff66cc" else "#ffaa33"
      ctx.fillRect(px + c / 4, py + c / 4, c / 2, c / 2)
      ctx.globalAlpha = 1.0

    // Ward ring — pale steel inset showing damage reduction
    val hasWd = p.upgrades.contains("ward")
    if hasWd && p.online then
      ctx.globalAlpha = 0.55
      ctx.strokeStyle = "#9fb4ff"
      ctx.lineWidth   = 1
      ctx.strokeRect(px + 3.5, py + 3.5, c - 7, c - 7)
      ctx.globalAlpha = 1.0

    if !p.online then ctx.globalAlpha = 0.35

    if p.online && Rules.isFever(p.combo) then
      ctx.shadowColor = "#ff8800"; ctx.shadowBlur = 18
    else if isMe && p.online then
      ctx.shadowColor = "#ffe84d"; ctx.shadowBlur = 18
    else ctx.shadowBlur = 0

    // Body
    ctx.fillStyle = if p.online then p.color else "#666688"
    ctx.fillRect(px + c/5, py + c*3/8, c*3/5, c*5/8 - 2)
    ctx.fillRect(px + c*3/10, py + c/10, c*2/5, c*3/8)

    // Eyes
    if p.online then
      ctx.fillStyle = "#ffffff"
      ctx.fillRect(px + c*2/5, py + c/7, (c/9).max(2), (c/9).max(2))
      ctx.fillRect(px + c - c*2/5 - (c/9).max(2), py + c/7, (c/9).max(2), (c/9).max(2))
    else
      ctx.fillStyle = "#888899"
      ctx.fillRect(px + c*2/5, py + c/7 + (c/9).max(2)/2, (c/9).max(2), 1)
      ctx.fillRect(px + c - c*2/5 - (c/9).max(2), py + c/7 + (c/9).max(2)/2, (c/9).max(2), 1)

    // My-player border
    if isMe && p.online then
      ctx.strokeStyle = "#ffffff"; ctx.lineWidth = 1.0
      ctx.strokeRect(px + 1, py + 1, c - 2, c - 2)

    ctx.shadowBlur = 0

    // Active-player brackets: white arms with a gold halo outside the cell,
    // so your piece is the easiest one to find on a busy board.
    if isMe && p.online then
      val arm = Math.max(3.0, c * 0.25)
      val out = Math.max(2.0, c * 0.10)
      // Clamp to the canvas so the frame stays visible on an edge cell.
      val left   = Math.max(0.75, px - out)
      val top    = Math.max(0.75, py - out)
      val right  = Math.min(w - 0.75, px + c + out)
      val bottom = Math.min(h - 0.75, py + c + out)
      ctx.save()
      ctx.strokeStyle = "#ffffff"
      ctx.lineWidth   = Math.max(1.5, c * 0.07)
      ctx.lineJoin    = "miter"
      ctx.shadowColor = "#ffe84d"
      ctx.shadowBlur  = 9
      ctx.beginPath()
      ctx.moveTo(left, py + arm)
      ctx.lineTo(left, top)
      ctx.lineTo(px + arm, top)
      ctx.moveTo(px + c - arm, top)
      ctx.lineTo(right, top)
      ctx.lineTo(right, py + arm)
      ctx.moveTo(right, py + c - arm)
      ctx.lineTo(right, bottom)
      ctx.lineTo(px + c - arm, bottom)
      ctx.moveTo(px + arm, bottom)
      ctx.lineTo(left, bottom)
      ctx.lineTo(left, py + c - arm)
      ctx.stroke()
      ctx.restore()

    // Direction arrow: the last step the player took, so multi-cell moves read at once.
    // Gold on your own white border; white for everyone else.
    if p.online then drawDirArrow(ctx, px, py, c, p.moveDx, p.moveDy, if isMe then "#ffe84d" else "#ffffff")

    // Corner badges
    val hasMg = p.upgrades.contains("magnet")
    val hasSp = p.upgrades.contains("sprint")
    val hasBn = p.upgrades.contains("bounty")
    if (hasPf || hasMg || hasSp || hasBn || hasAu) && p.online && c >= 14 then
      val badgeSize = Math.max(8, c / 3)
      ctx.font = s"${badgeSize}px monospace"
      ctx.shadowBlur = 8
      if hasPf then                          // top-right: gold ★
        ctx.textAlign = "right"
        ctx.shadowColor = "#ffe84d"; ctx.fillStyle = "#ffe84d"
        ctx.fillText("★", px + c - 1, py + badgeSize + 1)
      if hasMg then                          // top-left: cyan ◆
        ctx.textAlign = "left"
        ctx.shadowColor = "#44ddff"; ctx.fillStyle = "#44ddff"
        ctx.fillText("◆", px + 1, py + badgeSize + 1)
      if hasSp then                          // bottom-right: orange ⚡
        ctx.textAlign = "right"
        ctx.shadowColor = "#ff6622"; ctx.fillStyle = "#ff6622"
        ctx.fillText("⚡", px + c - 1, py + c - 2)
      if hasBn then                          // bottom-left: purple ✦
        ctx.textAlign = "left"
        ctx.shadowColor = "#bb44ff"; ctx.fillStyle = "#bb44ff"
        ctx.fillText("✦", px + 1, py + c - 2)
      ctx.shadowBlur = 0

    // Name + pts labels, outlined, widened-clamped and kept inside the canvas.
    if c >= 14 then
      ctx.save()
      val fontSize = Math.max(9, Math.round(c * 0.5).toInt)
      val ptsSize  = Math.max(8, fontSize - 2)
      val nameLine = if p.online then p.name else s"${p.name} (away)"
      val ptsLine  = s"${p.points} pts"
      ctx.textAlign  = "center"
      ctx.lineJoin   = "round"
      ctx.shadowBlur = 0
      ctx.font       = s"bold ${fontSize}px monospace"
      val nameW      = ctx.measureText(nameLine).width
      ctx.font       = s"bold ${ptsSize}px monospace"
      val ptsW       = ctx.measureText(ptsLine).width
      val labelW     = Math.max(nameW, ptsW)
      val cx         = Math.max(labelW / 2 + 2, Math.min(px + c / 2, w - labelW / 2 - 2))
      // Stack both lines above the cell when below would run off the edge.
      val below = py + c + fontSize + ptsSize <= h - 1
      val nameY = if below then py + c + fontSize else py - ptsSize - 5
      val ptsY  = if below then nameY + ptsSize else py - 3
      ctx.font      = s"bold ${fontSize}px monospace"
      ctx.lineWidth = Math.max(2, fontSize / 4)
      ctx.strokeStyle = "rgba(4,4,14,0.92)"
      ctx.fillStyle   = if isMe then "#ffffff" else if p.online then "#e2e2ff" else "#b0b0d4"
      ctx.strokeText(nameLine, cx, nameY)
      ctx.fillText(nameLine, cx, nameY)
      ctx.font      = s"bold ${ptsSize}px monospace"
      ctx.lineWidth = Math.max(2, ptsSize / 4)
      ctx.fillStyle = if isMe then "#b8ffb8" else if p.online then "#c2c2ea" else "#9a9ac4"
      ctx.strokeText(ptsLine, cx, ptsY)
      ctx.fillText(ptsLine, cx, ptsY)
      ctx.restore()

    // Combo streak above the player (or inside the top of the cell on row 0)
    if p.online && p.combo >= 2 && c >= 12 then
      val fs      = Math.max(8, c / 3)
      val comboY  = if py < fs + 4 then py + fs + 2 else py - 2
      ctx.font = s"bold ${fs}px monospace"
      ctx.textAlign = "center"
      ctx.fillStyle = if Rules.isFever(p.combo) then "#ff9922" else "#ffcc33"
      ctx.shadowColor = "#ff8800"; ctx.shadowBlur = 8
      ctx.fillText(s"×${p.combo}", px + c / 2, comboY)
      ctx.shadowBlur = 0

      // Decay bar: how much of the combo window is left before the streak drops.
      val age  = Math.max(0, tickCount - p.lastEatTick)
      val frac = Math.max(0.0, 1.0 - age.toDouble / (Rules.COMBO_WINDOW + 1))
      if frac > 0 && c >= 16 then
        val bw = (c * 0.8).toInt
        ctx.fillStyle = if Rules.isFever(p.combo) then "#ffaa22" else "#ffe066"
        ctx.fillRect(px + (c - bw) / 2, comboY + 2, (bw * frac).toInt.max(1), 2)

    // Feast pip — small rose square at the bottom of the cell
    if p.online && p.upgrades.contains("feast") && c >= 12 then
      val pip = Math.max(2, c / 8)
      ctx.fillStyle = "#ff77aa"
      ctx.textAlign = "center"
      ctx.fillRect(px + c / 2 - pip / 2, py + c - pip - 2, pip, pip)

    ctx.restore()
