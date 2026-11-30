package com.a11yskip.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.a11yskip.app.core.Match
import com.a11yskip.app.core.Rect01
import com.a11yskip.app.core.ScreenKind
import com.a11yskip.app.core.UiNode
import com.a11yskip.app.core.describePlacement
import com.a11yskip.app.service.Actions
import com.a11yskip.app.service.NowState
import com.a11yskip.app.service.Outcome
import com.a11yskip.app.service.OverlayController
import com.a11yskip.app.service.Phrases
import com.a11yskip.app.service.PreState
import com.a11yskip.app.service.RuleRepository
import com.a11yskip.app.service.Settings
import com.a11yskip.app.service.Snapshot
import com.a11yskip.app.service.Speaker
import com.a11yskip.app.service.Verifier
import com.a11yskip.app.service.VisionClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.resume

/**
 * Orchestrates one decision per screen change.
 *
 * The order never varies: look -> match locally -> ask the user -> tap -> check what
 * actually happened -> log.
 *
 * The vision service appears in exactly two situations: a rule matched but the tap
 * demonstrably did nothing, or a page looks like an ad and no rule knows it. It never
 * fires a tap by itself, and a rejected or unavailable answer degrades to speech rather
 * than to a guess.
 */
class SkipService : AccessibilityService() {

    private lateinit var overlay: OverlayController
    private lateinit var speaker: Speaker
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val repository by lazy { RuleRepository(this) }
    private var lastEventAt = 0L

    /** Package currently in front, and since when: tells us "just launched". */
    private var foregroundPkg = ""
    private var foregroundScreen = ""
    private var foregroundSince = 0L

    /** Last time the model was asked, for the launch-look cooldown. */
    @Volatile
    private var lastVisionAt = 0L
    private var lastOfferedKey = ""
    private var lastOfferedAt = 0L
    private var overlayPkg = ""

    /** Last activity class reported by a window-state event; our only view of navigation. */
    @Volatile
    private var lastActivity: String = ""

    /**
     * True from the moment a panel is decided on until the user answers it.
     *
     * The panel is added on the main thread, so between "we decided to ask" and "the
     * window exists" a second accessibility event can arrive and decide to ask again.
     * That gap is what produced two or three stacked panels for one ad.
     */
    @Volatile
    private var awaitingUser = false

    /**
     * Hardware-key answer for the current panel.
     *
     * A reader cannot move focus into an accessibility overlay window, so the panel is a
     * dead end for a blind user unless there is a second way to answer it. Volume up and
     * down work without any focus at all, and the panel says so in its own text.
     */
    @Volatile
    private var keyConfirm: (() -> Unit)? = null

    /** True while a delayed re-check is queued, so a burst yields one extra look. */
    @Volatile
    private var secondLookPending = false

    @Volatile
    private var keyCancel: (() -> Unit)? = null


    /** Guards against a stale timeout clearing a newer panel's gate. */
    private var panelGeneration = 0

    /** Rules that just failed on this page, and when. Cleared after the cooldown. */
    private val failedRules = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun failedPredicate(): (String) -> Boolean {
        val now = System.currentTimeMillis()
        failedRules.entries.removeAll { now - it.value > RULE_FAIL_COOLDOWN_MS }
        return { ruleId -> failedRules.containsKey(ruleId) }
    }

    /** Keep a failed rule out of the running for a while: re-proposing it is a loop. */
    private fun rememberFailure(ruleId: String) {
        if (ruleId.isEmpty()) return
        failedRules[ruleId] = System.currentTimeMillis()
    }
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun clearKeyState() {
        keyConfirm = null
        keyCancel = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Ask for key filtering again at runtime. The XML flag is granted on bind, but
        // when another screen reader is running the delivery is not always re-established
        // after a rebind; setting the flag here is the documented way to request it.
        serviceInfo = serviceInfo?.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        }
        Log.i(TAG, "key filtering requested flags=${serviceInfo?.flags}")
        overlay = OverlayController(this).also { controller ->
            controller.onHide = { clearKeyState() }
        }
        speaker = Speaker(this).also { it.start() }
        instance = this
        Log.i(TAG, "connected flags=${serviceInfo?.flags}")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ev = event ?: return
        val pkg = ev.packageName?.toString() ?: return
        Log.v(TAG, "raw ev pkg=$pkg type=${ev.eventType} cls=${ev.className}")

        // Cheap filters first: this callback is on the main thread and fires constantly.
        if (pkg == packageName) return
        if (!Settings(this).isEnabledFor(pkg)) return

        // The ad can disappear on its own (countdown expiry). Without this the panel
        // would float over an unrelated screen.
        if (overlay.isShowing() && overlayPkg.isNotEmpty() && pkg != overlayPkg) {
            overlay.hide()
            overlayPkg = ""
        }
        if (overlay.isShowing()) return

        // A splash ad lives for a few seconds. Throttling the very first event of a screen
        // means the ad is usually gone by the time we look, so the first look is immediate.
        val isFirstOfScreen = ev.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            (pkg != foregroundPkg)
        val now = SystemClock.uptimeMillis()

        // A long silence means the user left and came back — from recents there is often no
        // window-state event at all, so silence is the only evidence of a new session.
        if (now - lastEventAt > SESSION_GAP_MS) {
            foregroundSince = android.os.SystemClock.elapsedRealtime()
        }

        if (!isFirstOfScreen && now - lastEventAt < THROTTLE_MS) return
        lastEventAt = now
        // Reset the "one look per launch" budget on real screen changes only. Content
        // changes fire constantly and carry view class names, so they would reset it on
        // every frame and turn the model into a polling loop.
        if (ev.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val screenKey = pkg + "/" + (ev.className?.toString() ?: "")
            // Both the package and the screen matter: relaunching the same app lands on the
            // same activity name, so a screen-only comparison would never see a new launch.
            if (pkg != foregroundPkg || screenKey != foregroundScreen) {
                foregroundPkg = pkg
                foregroundScreen = screenKey
                foregroundSince = android.os.SystemClock.elapsedRealtime()
            }
        }

        val kind = if (ev.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            ScreenKind.POPUP
        } else {
            ScreenKind.SPLASH
        }
        val activity = ev.className?.toString().orEmpty()
        if (ev.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && activity.isNotEmpty()) {
            // Window-state events carry the activity class; content-change events do not.
            lastActivity = activity
        }
        scope.launch { evaluate(pkg, kind, activity) }
    }

    /**
     * Volume up confirms, volume down cancels.
     *
     * Returning true while a panel is pending keeps the keys from also changing the media
     * volume; at every other moment they behave normally.
     */
    override fun onKeyEvent(event: android.view.KeyEvent): Boolean {
        Log.i(TAG, "onKeyEvent code=${event.keyCode} action=${event.action} pending=${keyConfirm != null || overlay.isShowing()}")
        // The panel is the source of truth. Registering the answer per call site left the
        // model-proposed panel without a hardware route, which is why only the rule-driven
        // scenes answered the volume keys.
        val pending = keyConfirm != null || overlay.isShowing()
        if (!pending) return false

        when (event.keyCode) {
            android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (event.action == android.view.KeyEvent.ACTION_UP) {
                    val up = event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP
                    keyConfirm = null
                    keyCancel = null
                    val handled = if (up) overlay.confirmFromKey() else overlay.dismissFromKey()
                    Log.i(TAG, "key ${if (up) "confirm" else "cancel"} handled=$handled")
                }
                return true
            }
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        overlay.hide()
        speaker.shutdown()
        instance = null
        return super.onUnbind(intent)
    }

    // ---------------------------------------------------------------- decision

    private suspend fun evaluate(pkg: String, kind: ScreenKind, activity: String) {
        // One decision at a time: overlapping events would otherwise ask the user twice
        // and, worse, call the model twice for the same screen.
        if (!busy.compareAndSet(false, true)) {
            // Do not drop the event: the page it describes may be the one that matters.
            mainHandler.postDelayed({ scope.launch { evaluate(pkg, kind, activity) } }, RECHECK_MS)
            return
        }
        try {
            evaluateLocked(pkg, kind, activity)
        } finally {
            busy.set(false)
        }
    }

    private suspend fun evaluateLocked(pkg: String, kind: ScreenKind, activity: String) {
        if (awaitingUser) return
        val (width, height) = Snapshot.screenSize(this)
        var nodes = Snapshot.flatten(rootInActiveWindow, width, height)
        if (nodes.isEmpty()) return

        val rules = repository.rulesFor(pkg)
        val engine = com.a11yskip.app.core.RuleEngine(rules)
        var snapshot = nodes
        var match = engine.match(pkg, snapshot, kind, skip = failedPredicate())
        var attempt = 0
        while (match == null && attempt < SCAN_RETRIES) {
            delay(SCAN_RETRY_MS)
            attempt++
            snapshot = Snapshot.flatten(rootInActiveWindow, width, height)
            match = engine.match(pkg, snapshot, kind, skip = failedPredicate())
        }
        Log.i(
            TAG,
            "eval pkg=$pkg kind=$kind nodes=${snapshot.size} rules=${rules.size} " +
                "retries=$attempt match=${match?.rule?.id ?: "none"}",
        )
        nodes = snapshot
        if (match != null) {
            if (onCooldown(pkg, match.rule.id)) return
            propose(pkg, kind, activity, match, width, height)
            return
        }

        // Nothing matched. Some pages — a canvas ad, for one — emit no further
        // accessibility events after the first one, so this single look can happen before
        // the ad is even on screen. Take one more look shortly after, without touching the
        // network, before concluding the page is quiet.
        scheduleSecondLook(pkg, kind, activity)

        // A refused rule still proves this is an ad page: the trigger matched, only the
        // target was unsafe. That is precisely when the model should be asked.
        val ruleWasRefused = engine.refusedTargets > 0
        if (!Settings(this).aiFallbackEnabled) return

        // A real app's launch screen has hundreds of nodes, so the strict "looks like an
        // ad" test never fires there and an app with no rules gets no help at all. The
        // launch moment is different from ordinary browsing: an ad is the likely
        // explanation for a page that offers to skip something, and getting it wrong
        // costs one request, not a wrong tap.
        // "Just launched" is a time fact, not an event-type fact: a real app keeps
        // emitting content changes from the first frame, so the event type says POPUP
        // even while its splash ad is on screen.
        val freshLaunch = android.os.SystemClock.elapsedRealtime() - foregroundSince < FRESH_LAUNCH_MS

        // At launch, look at the page with the model without asking the heuristics first.
        // Real splash ads are drawn in ways the tree cannot describe — a video frame, an
        // image with no description — so requiring a readable "跳过" means never helping
        // on exactly the screens that need it. One look per launch keeps the cost bounded.
        // Rate-limited rather than one-shot: a flag that has to be reset by the right
        // event silently disables itself whenever that event is missed, which is exactly
        // how a launch screen with a model available ends up doing nothing.
        val mayAutoLook = freshLaunch &&
            SystemClock.elapsedRealtime() - lastVisionAt > VISION_COOLDOWN_MS
        if (!ruleWasRefused && !looksLikeAd(nodes) && !mayAutoLook) return
        askVision(pkg, kind, activity, width, height, nodes, failedRuleId = null, failedPoint = null)
    }

    /**
     * One delayed re-check after a page that produced nothing.
     *
     * Cheap on purpose: it re-reads the accessibility tree only, and only once per burst.
     */
    private fun scheduleSecondLook(pkg: String, kind: ScreenKind, activity: String) {
        if (secondLookPending) return
        secondLookPending = true
        mainHandler.postDelayed({
            secondLookPending = false
            if (!awaitingUser && !overlay.isShowing()) {
                scope.launch { evaluate(pkg, kind, activity) }
            }
        }, SECOND_LOOK_MS)
    }

    /**
     * Borrow the accessibility shortcut: turn the screen reader off, tap, turn it back on.
     *
     * Self-drawn pages expose no node, so the only way in is an injected touch, and a
     * running screen reader swallows those. The user starts this from the panel; the
     * reader is restored immediately afterwards whether the tap worked or not.
     */
    private fun tapWithReaderOff(target: Rect01, width: Int, height: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            say(Phrases.FAILED)
            return
        }
        scope.launch {
            performGlobalAction(GLOBAL_ACTION_ACCESSIBILITY_SHORTCUT)
            Log.i(TAG, "reader off for one tap")
            delay(READER_SWITCH_MS)
            val tapped = Actions.gesture(this@SkipService, target, width, height)
            delay(READER_SWITCH_MS)
            performGlobalAction(GLOBAL_ACTION_ACCESSIBILITY_SHORTCUT)
            Log.i(TAG, "reader restored tapped=$tapped")
            delay(VERIFY_DELAY_MS)
            val closed = !isSelfDrawn()
            if (closed) {
                say(Phrases.DONE)
                overlay.flash("已跳过")
            } else {
                say(Phrases.FAILED)
            }
        }
    }

    /** True while the page still looks like the same drawn ad layer. */
    private fun isStillThere(): Boolean = isSelfDrawn()

    /** Does a node sit in the cell the model pointed at? */
    private fun overlaps(node: UiNode, cell: Rect01): Boolean {
        val cx = (node.bounds.l + node.bounds.r) / 2f
        val cy = (node.bounds.t + node.bounds.b) / 2f
        return cx in cell.l..cell.r && cy in cell.t..cell.b
    }

    private fun propose(
        pkg: String,
        kind: ScreenKind,
        activity: String,
        match: Match,
        width: Int,
        height: Int,
    ) {
        val where = describePlacement(match.bounds)
        val message = Phrases.DISCOVERY
        val panelText = buildString {
            append(message)
            append("\n关闭按钮在")
            append(where)
            append("。\n音量上键跳过，音量下键取消")
        }
        // Verify by what the rule claims to be, not by which event happened to fire:
        // a splash ad keeps emitting CONTENT_CHANGED while its countdown ticks.
        val verifyKind = if (match.rule.kind == ScreenKind.ANY) kind else match.rule.kind
        val anchors = (
            match.rule.triggers.map { it.value } +
                listOfNotNull(match.node?.readable?.takeIf { it.isNotBlank() })
            ).distinct()
        markAwaiting()
        val confirmAction = {
            scope.launch { runTap(pkg, verifyKind, activity, match.bounds, match.rule.id, width, height, anchors) }
            Unit
        }
        val cancelAction = { clearAwaiting() }
        keyConfirm = confirmAction
        keyCancel = cancelAction
        mainHandler.post {
            say(message)
            overlayPkg = pkg
            overlay.show(
                panelText,
                "跳过",
                onAction = confirmAction,
                onDismiss = {
                    clearAwaiting()
                    say(Phrases.CANCELLED)
                },
            )
        }
    }

    private suspend fun runTap(
        pkg: String,
        kind: ScreenKind,
        activity: String,
        bounds: Rect01,
        ruleId: String,
        width: Int,
        height: Int,
        anchors: List<String>,
    ) {
        // The panel sits at the bottom of the screen; a close control can sit there too.
        // Tapping before the panel is gone sends the tap to our own window instead.
        // Wait for our own confirmation surface to leave the screen. While it is still
        // up, the root window is ours: a tap would land on our own window, and the
        // "after" snapshot would describe our dialog instead of the page.
        awaitQuietPage(pkg)

        // Re-match at the moment of confirmation. The panel can sit on screen for as long
        // as the user needs, and an ad that moves in the meantime leaves the remembered
        // rectangle pointing at nothing — the difference between "always" and "sometimes".
        val freshNodes = Snapshot.flatten(rootInActiveWindow, width, height)
        val fresh = com.a11yskip.app.core.RuleEngine(repository.rulesFor(pkg))
            .match(pkg, freshNodes, kind)
            ?.takeIf { it.rule.id == ruleId }
        val target = fresh?.bounds ?: bounds
        if (fresh != null) Log.i(TAG, "refreshed target from $bounds to $target")

        val wasSelfDrawn = isSelfDrawn()
        Log.i(TAG, "runTap selfDrawn=$wasSelfDrawn target=${target.centerX},${target.centerY}")
        val windowBefore = activeWindowId()
        // One failed dispatch right after a dialog closes is a timing artefact, not a bad
        // rule: retry briefly before concluding anything.
        var dispatched = false
        for (attempt in 1..TAP_ATTEMPTS) {
            // A self-drawn page has no node to click: asking for ACTION_CLICK would hit
            // whatever the tree reports underneath the canvas. Inject a real touch there.
            dispatched = if (wasSelfDrawn) {
                Actions.gesture(this, target, width, height)
            } else {
                Actions.tap(this, target, width, height)
            }
            Log.i(TAG, "tap attempt=$attempt dispatched=$dispatched at=${target.centerX},${target.centerY}")
            if (dispatched) break
            delay(TAP_RETRY_MS)
        }
        delay(VERIFY_DELAY_MS)

        stableRoot()
        var now = nowState()
        // A null root is a transition, not evidence. Retry once before judging.
        if (now.pkg.isEmpty()) {
            delay(QUIET_POLL_MS * 3)
            now = nowState()
        }
        Log.i(TAG, "verify preAct=$activity nowAct=${now.activity} prePkg=$pkg nowPkg=${now.pkg}")
        val outcome = Verifier.classify(
            // Same source as the post-state: lastActivity is only set by window-state
            // events. The event that triggered this evaluation carries a view class name
            // (android.widget.FrameLayout), so comparing it with an activity name would
            // make every successful close look like navigation.
            PreState(pkg, lastActivity, kind, anchors, selfDrawn = wasSelfDrawn, windowId = windowBefore),
            now,
        )
        log(ruleId, "rule", outcome, target)
        if (outcome == Outcome.STILL_THERE || outcome == Outcome.NAVIGATED) rememberFailure(ruleId)

        when (outcome) {
            Outcome.CLOSED -> {
                clearAwaiting()
                say(Phrases.DONE)
                overlay.flash("已跳过")
            }
            Outcome.NAVIGATED -> {
                // Only go back while the ad's app is still in front. If the foreground is
                // something else (the launcher, another app), pressing back would carry the
                // user even further from where they were.
                val front = rootInActiveWindow?.packageName?.toString().orEmpty()
                if (front == pkg) performGlobalAction(GLOBAL_ACTION_BACK)
                delay(NAV_RETURN_MS)
                askVision(
                    pkg, kind, activity, width, height,
                    Snapshot.flatten(rootInActiveWindow, width, height),
                    failedRuleId = ruleId,
                    failedPoint = bounds,
                )
            }
            Outcome.STILL_THERE, Outcome.UNKNOWN -> askVision(
                pkg, kind, activity, width, height,
                Snapshot.flatten(rootInActiveWindow, width, height),
                failedRuleId = ruleId,
                failedPoint = bounds,
            )
        }
    }

    // ---------------------------------------------------------------- vision fallback

    private suspend fun askVision(
        pkg: String,
        kind: ScreenKind,
        activity: String,
        width: Int,
        height: Int,
        nodes: List<UiNode>,
        failedRuleId: String?,
        failedPoint: Rect01?,
    ) {
        if (!Settings(this).aiFallbackEnabled) {
            // silent: the next event may still succeed, so no result yet
            return
        }
        // silent: narration is only at the start and the end

        // The panel must be gone before the screenshot, otherwise the model is asked to
        // find a close button on an image our own overlay is covering.
        mainHandler.post { overlay.hide() }
        delay(OVERLAY_HIDE_MS)

        val png = capturePng()
        if (png == null) {
            clearAwaiting()
            return
        }

        // Debug: keep the exact image sent to the model. A blank capture looks exactly
        // like "no ad here" from the model's side, and only the pixels can tell them apart.
        runCatching { java.io.File(filesDir, "last-upload.jpg").writeBytes(png) }

        lastVisionAt = android.os.SystemClock.elapsedRealtime()
        val settings = Settings(this)
        val result = VisionClient(settings.serverUrl)
            .analyze(png, pkg, width, height, nodes, failedRuleId, failedPoint)
        if (result == null) {
            log(failedRuleId ?: "-", "vision-miss", Outcome.UNKNOWN, null)
            clearAwaiting()
            return
        }

        // The model is asked "where is the close button", so it tends to answer even when
        // there is none — on a busy app page that turns into a tap on a random corner.
        // Refuse the answer unless the page itself backs it up.
        val readable = nodes.mapNotNull { it.readable.takeIf(String::isNotBlank) }
        val adWords = readable.filter { it.contains("跳过") || it.trim() == "关闭" || it.trim() == "关闭广告" }
        val selfDrawnPage = nodes.any { it.leaf && it.readable.isBlank() && it.bounds.area >= 0.5f }
        if (adWords.isEmpty() && !selfDrawnPage && readable.size > 40) {
            Log.i(TAG, "vision answer ignored: ordinary page with ${readable.size} labels and no skip control")
            log(failedRuleId ?: "-", "vision-miss", Outcome.UNKNOWN, null)
            clearAwaiting()
            return
        }

        // If a real skip control sits in the chosen cell, its centre beats the cell corner.
        val snapped = nodes.firstOrNull { node ->
            node.readable in adWords && overlaps(node, result.bounds)
        }
        val target = snapped?.bounds ?: result.bounds
        if (snapped != null) Log.i(TAG, "anchored onto control: ${snapped.readable}")

        // Launch screens are the one place where waiting costs more than being wrong: the
        // ad is gone in a few seconds and a mis-tap only lands inside the ad the user was
        // about to leave anyway. Act at once; keep asking everywhere else.
        // Few nodes is not evidence of an ad — a menu or a list is sparse too. Auto-tap
        // needs the page itself to look like an ad: either painted (nothing to read) or
        // carrying a skip/close label.
        val looksAdLike = selfDrawnPage || adWords.isNotEmpty()
        // The first second or so is usually a logo animation; a tap there hits the app
        // itself rather than a close control.
        val sinceLaunch = SystemClock.elapsedRealtime() - foregroundSince
        val freshNow = sinceLaunch < FRESH_LAUNCH_MS
        val autoTap = freshNow && sinceLaunch >= ANIMATION_GRACE_MS && looksAdLike &&
            nodes.size <= 60 && result.confidence >= AUTO_TAP_CONFIDENCE
        if (autoTap) {
            Log.i(TAG, "auto tap at ${target.centerX},${target.centerY} conf=${result.confidence}")
            say(Phrases.DISCOVERY)
            runTap(pkg, kind, activity, target, "vision-auto", width, height, adWords)
            return
        }

        val where = describePlacement(target)
        val message = Phrases.DISCOVERY
        val panelText = buildString {
            append(message)
            append("\n关闭按钮在")
            append(where)
            append("。\n音量上键跳过，音量下键取消")
        }
        markAwaiting()
        mainHandler.post {
            // The dialog carries this sentence; a screen reader reads it as dialog
            // content. Only speak it ourselves when there is no reader to do it.
            if (!screenReaderOn()) speaker.speak(message)
            overlayPkg = pkg
            val needsReaderOff = screenReaderOn() && nodes.any {
                it.leaf && it.readable.isBlank() && it.bounds.area >= 0.5f
            }
            overlay.show(
                panelText,
                "试试这里",
                extraLabel = if (needsReaderOff) "临时关闭读屏并点击" else null,
                onExtra = if (needsReaderOff) {
                    { tapWithReaderOff(result.bounds, width, height) }
                } else {
                    null
                },
                onAction = {
                    scope.launch {
                        val beforeTexts = currentTexts()
                        awaitQuietPage(pkg)

                        val wasSelfDrawn = isSelfDrawn()
                        val windowBefore = activeWindowId()
                        var dispatched = false
                        for (attempt in 1..TAP_ATTEMPTS) {
                            // The model answers with a picture coordinate, so the node at
                            // that pixel may well be the ad container rather than the skip
                            // button drawn on top of it. Click the node first, then make
                            // sure with a real touch at the same point.
                            dispatched = Actions.tap(this@SkipService, result.bounds, width, height)
                            delay(VERIFY_DELAY_MS)
                            if (isStillThere()) {
                                Log.i(TAG, "node click did not close it, retrying with a touch")
                                Actions.gesture(this@SkipService, result.bounds, width, height)
                                delay(VERIFY_DELAY_MS)
                            }
                            Log.i(TAG, "tap attempt=$attempt dispatched=$dispatched at=${result.bounds.centerX},${result.bounds.centerY}")
                            if (dispatched) break
                            delay(TAP_RETRY_MS)
                        }
                        delay(VERIFY_DELAY_MS)
                        val outcome = Verifier.classify(
                            PreState(pkg, lastActivity, kind, emptyList(), beforeTexts, wasSelfDrawn, windowBefore),
                            nowState(),
                        )
                        log(failedRuleId ?: "vision", "vision", outcome, result.bounds)
                        when (outcome) {
                            Outcome.CLOSED -> {
                            clearAwaiting()
                            say(Phrases.DONE)
                            overlay.flash("已跳过")
                        }
                            Outcome.NAVIGATED -> {
                                // silent: narration is only at the start and the end
                                performGlobalAction(GLOBAL_ACTION_BACK)
                            }
                            else -> say(Phrases.FAILED)
                        }
                    }
                },
                onDismiss = {
                    clearAwaiting()
                    say(Phrases.CANCELLED)
                },
            )
        }
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Screenshots are rate limited by the platform (error 3 = too soon after the last
     * one). A single retry after a short pause turns a spurious failure into a result.
     */
    private suspend fun capturePng(): ByteArray? {
        repeat(SCREENSHOT_ATTEMPTS) { attempt ->
            val png = capturePngOnce()
            if (png != null) return png
            if (attempt < SCREENSHOT_ATTEMPTS - 1) delay(SCREENSHOT_RETRY_MS)
        }
        return null
    }

    /** Downscale for upload: keeps latency flat regardless of the phone's resolution. */
    private fun scaleForUpload(source: Bitmap): Bitmap {
        val width = source.width
        if (width <= UPLOAD_MAX_WIDTH) return source
        val ratio = UPLOAD_MAX_WIDTH.toFloat() / width
        val height = (source.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, UPLOAD_MAX_WIDTH, height, true)
    }

    private suspend fun capturePngOnce(): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { continuation ->
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    val bitmap = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                    buffer.close()
                    if (bitmap == null) {
                        continuation.resume(null)
                        return
                    }
                    // A 2K screen is 1440x3168; sending that to the model costs latency
                    // and tokens for detail no answer needs. Shrink to a fixed width, keep
                    // the aspect ratio, and convert to JPEG: the model only needs to see
                    // where a cross is, not count pixels.
                    val scaled = scaleForUpload(bitmap)
                    if (scaled !== bitmap) bitmap.recycle()
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    scaled.recycle()
                    continuation.resume(out.toByteArray())
                }

                override fun onFailure(errorCode: Int) {
                    Log.w(TAG, "screenshot failed: $errorCode")
                    continuation.resume(null)
                }
            })
        }
    }

    private fun currentTexts(): List<String> {
        val (width, height) = Snapshot.screenSize(this)
        return Snapshot.flatten(rootInActiveWindow, width, height)
            .mapNotNull { it.readable.takeIf(String::isNotBlank) }
    }

    /**
     * Wait until the page behind our own surface is the one being measured again.
     *
     * Closing a dialog leaves a gap where there is no active window at all. Treating that
     * gap as "quiet" makes the tap fire into nothing and the verification compare against
     * an empty package, so the page has to be foreign *and* seen twice in a row.
     */
    /** True when a screen reader is driving touches; it will do the talking. */
    private fun screenReaderOn(): Boolean =
        getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            ?.isTouchExplorationEnabled == true

    /**
     * One voice at a time.
     *
     * With a screen reader running, the sentence is handed to it as an announcement
     * instead of being spoken by our own engine. Two engines describing the same screen is
     * the single biggest source of noise: the dialog gets read, our line plays over it,
     * and the result lands somewhere in the middle of both.
     */
    private fun say(text: String) {
        Log.i(TAG, "say=$text")
        speaker.speak(text)
    }

    private suspend fun awaitQuietPage(targetPkg: String) {
        if (pollForPage(targetPkg)) return

        pollForPage(targetPkg)
    }

    private suspend fun pollForPage(targetPkg: String): Boolean {
        var previous = ""
        repeat(QUIET_POLLS) {
            val current = rootInActiveWindow?.packageName?.toString().orEmpty()
            // Wait for the *page we are about to act on*, not merely "not us": between the
            // two there is a gap where the root is null, and acting then taps nothing.
            if (current == targetPkg && current == previous) return true
            previous = current
            delay(QUIET_POLL_MS)
        }
        return false
    }

    /** Wait for a non-null root before reading the page: transitions leave a gap. */
    private suspend fun stableRoot() {
        repeat(QUIET_POLLS) {
            if (rootInActiveWindow != null) return
            delay(QUIET_POLL_MS)
        }
    }

    /** Close the gate: one question at a time, cleared when the user answers. */
    private fun markAwaiting() {
        awaitingUser = true
        val generation = ++panelGeneration
        mainHandler.postDelayed({
            if (generation == panelGeneration) awaitingUser = false
        }, PANEL_GUARD_MS)
    }

    private fun clearAwaiting() {
        awaitingUser = false
        panelGeneration++
    }

    private fun rootPkg(): String = rootInActiveWindow?.packageName?.toString().orEmpty()

    /** Id of the focused accessibility window; a new activity gets a new one. */    private fun activeWindowId(): Int = runCatching {
        // The window that owns the current root, not "the active window": a running screen
        // reader keeps an overlay window of its own, and that one is frequently the active
        // window even though the page below it did not change.
        rootInActiveWindow?.windowId ?: -1
    }.getOrDefault(-1)

    /** True when a full-bleed textless layer covers the page (a self-drawn ad). */
    private fun isSelfDrawn(): Boolean {
        val (width, height) = Snapshot.screenSize(this)
        return Snapshot.flatten(rootInActiveWindow, width, height)
            .any { it.leaf && it.readable.isBlank() && it.bounds.area >= 0.5f }
    }

    private fun nowState(): NowState {
        val (width, height) = Snapshot.screenSize(this)
        val nodes = Snapshot.flatten(rootInActiveWindow, width, height)
        return NowState(
            pkg = rootPkg(),
            activity = lastActivity,
            texts = nodes.mapNotNull { it.readable.takeIf(String::isNotBlank) },
            selfDrawn = nodes.any { it.leaf && it.readable.isBlank() && it.bounds.area >= 0.5f },
            windowId = activeWindowId(),
        )
    }

    /**
     * Guard for "no rule matched, but this page smells like an ad". Without it the model
     * would be consulted on ordinary screens, which is slow and unsettling.
     *
     * The second condition is what keeps a normal page from qualifying: a screen with a
     * few lines of text is just a screen, while a full-bleed view with almost no text is
     * the shape of a self-drawn ad.
     */
    /**
     * Weaker test, used only at launch: a page that offers to skip or close something, or
     * that paints over the whole screen, is worth one look from the model.
     */
    private fun looksLikeSplashAd(nodes: List<UiNode>): Boolean {
        val readable = nodes.mapNotNull { it.readable.takeIf(String::isNotBlank) }

        // "跳过" is specific enough to trust anywhere on a launch screen.
        if (readable.any { it.contains("跳过") }) return true

        // "关闭" alone is too common to trust in long copy, but a short label that says
        // exactly that is a control. This also stops app names like "广告测试宿主" from
        // making every home screen look like an ad.
        if (readable.any { it.length <= 6 && (it.contains("关闭") || it.contains("跳过")) }) return true

        // Painted rather than composed: nothing to read, yet it fills the screen.
        return nodes.any { it.leaf && it.readable.isBlank() && it.bounds.area >= 0.5f }
    }

    private fun looksLikeAd(nodes: List<UiNode>): Boolean {
        val readable = nodes.mapNotNull { it.readable.takeIf(String::isNotBlank) }
        val adWord = readable.any { text ->
            text.contains("跳过") || text.contains("关闭广告") || text.contains("广告")
        }
        // A screen full of readable controls is an ordinary page, not an ad. Without this
        // guard any app whose copy mentions "广告" gets sent to the model.
        if (adWord && readable.size <= 5) return true
        // Must be a leaf: the root container is also full-screen and textless, and on a
        // normal page it would make every screen look like an ad.
        val bigTextless = nodes.any { it.leaf && it.readable.isBlank() && it.bounds.area >= 0.5f }
        return bigTextless && readable.size <= 2
    }

    /**
     * Texts that identify the ad itself, used to judge whether it disappeared.
     *
     * The longest strings are the ad copy ("恭喜获得抽奖机会"), while short ones like "×"
     * are exactly the controls we are tapping, so they must not be anchors: they vanish
     * for the wrong reason.
     */
    private fun adAnchors(texts: List<String>): List<String> =
        texts.filter { it.length >= 4 }.sortedByDescending { it.length }.take(3)

    private fun onCooldown(pkg: String, ruleId: String): Boolean {
        val key = "$pkg/$ruleId"
        val now = SystemClock.uptimeMillis()
        if (key == lastOfferedKey && now - lastOfferedAt < COOLDOWN_MS) return true
        lastOfferedKey = key
        lastOfferedAt = now
        return false
    }

    private fun log(ruleId: String, source: String, outcome: Outcome, bounds: Rect01?) {
        runCatching {
            val dir = File(filesDir, "logs").apply { mkdirs() }
            val file = File(dir, "decisions.csv")
            if (!file.exists()) file.writeText("ts,rule_id,source,outcome,cx,cy\n")
            file.appendText(
                "${System.currentTimeMillis()},$ruleId,$source,$outcome," +
                    "${bounds?.centerX ?: -1f},${bounds?.centerY ?: -1f}\n"
            )
        }.onFailure { Log.w(TAG, "log failed: ${it.message}") }
    }

    companion object {
        private const val TAG = "SkipService"
        private const val THROTTLE_MS = 400L
        private const val COOLDOWN_MS = 10_000L
        private const val VERIFY_DELAY_MS = 500L
        private const val NAV_RETURN_MS = 900L
        private const val RULE_FAIL_COOLDOWN_MS = 60_000L

        /** Time for the panel window to leave the screen before a gesture is dispatched. */
        private const val TAP_SETTLE_MS = 160L

        /** How long a panel may wait for an answer before we allow a new one. */
        private const val PANEL_GUARD_MS = 16_000L

        /** How long to wait for our own dialog to leave the window stack. */
        /** Dispatch retries: the window stack settles slowly after a dialog closes. */
        private const val TAP_ATTEMPTS = 3
        private const val TAP_RETRY_MS = 250L

        private const val SECOND_LOOK_MS = 1_500L

        /**
         * How long after an app comes to the front we keep watching for a launch ad.
         *
         * Six seconds was too short in practice: real apps play a logo animation first and
         * only then put the ad up, so the window kept closing before the thing we were
         * waiting for appeared.
         */
        private const val FRESH_LAUNCH_MS = 15_000L

        /** Minimum gap between automatic model calls, so a long window costs a few looks. */
        private const val VISION_COOLDOWN_MS = 3_000L

        /** Confidence needed to act on a launch ad without asking. */
        private const val AUTO_TAP_CONFIDENCE = 0.4

        /** Logo animation time, during which tapping would hit the app, not an ad. */
        private const val ANIMATION_GRACE_MS = 1_200L

        /** Silence long enough to mean the user left and came back. */
        private const val SESSION_GAP_MS = 3_000L

        /** Upload width: big enough to locate a cross, small enough to stay fast. */
        private const val UPLOAD_MAX_WIDTH = 900

        /** How long the screen reader takes to actually leave or come back. */
        private const val READER_SWITCH_MS = 900L

        private const val QUIET_POLLS = 40
        private const val QUIET_POLL_MS = 80L
        private const val OVERLAY_HIDE_MS = 250L
        private const val RECHECK_MS = 700L
        private const val SCAN_RETRIES = 2
        private const val SCAN_RETRY_MS = 350L
        private const val SCREENSHOT_ATTEMPTS = 3
        private const val SCREENSHOT_RETRY_MS = 900L

        @Volatile
        var instance: SkipService? = null
            private set

        fun isEnabled(context: android.content.Context): Boolean {
            val expected = "${context.packageName}/${SkipService::class.java.name}"
            val enabled = android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
