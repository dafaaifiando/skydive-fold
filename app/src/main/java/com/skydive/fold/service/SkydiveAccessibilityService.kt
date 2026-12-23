package com.skydive.fold.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.skydive.fold.MainActivity
import com.skydive.fold.R
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.device.AccessibilityShortcutHelper
import com.skydive.fold.core.device.BankingAppDetector
import com.skydive.fold.core.device.DeviceControlManager
import com.skydive.fold.core.fold.OrbPositionPlanner
import com.skydive.fold.core.fold.PixelRect
import com.skydive.fold.core.live.LiveConnectionStatus
import com.skydive.fold.core.live.LiveSessionState
import com.skydive.fold.core.llm.SkydiveHttpClient
import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.RawAccessibilityElement
import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.perception.SetOfMarkRenderer
import com.skydive.fold.core.perception.UiNode
import com.skydive.fold.core.perception.UiTreePruner
import com.skydive.fold.core.routing.AgentAction
import com.skydive.fold.core.routing.AgentPhase
import com.skydive.fold.core.routing.AgentUiState
import com.skydive.fold.core.routing.DeepIntentKind
import com.skydive.fold.core.routing.DeviceExecutorBridge
import com.skydive.fold.core.routing.LiveTargetLockOn
import com.skydive.fold.core.routing.MultiCursorBatchGuard
import com.skydive.fold.core.routing.SwipeDirection
import com.skydive.fold.core.routing.SystemKeyAction
import com.skydive.fold.ui.overlay.OverlayCaptionAndDrawerHud
import com.skydive.fold.ui.overlay.SkydivePointer
import com.skydive.fold.ui.overlay.CursorDock
import com.skydive.fold.ui.overlay.VisualAnnotationOverlay
import com.skydive.fold.ui.theme.SkydiveFoldTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import com.skydive.fold.core.live.LiveFrames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Unified Skydive Accessibility Engine (Android 11-16 / One UI 8):
 * - ZERO MediaProjection popup & ZERO screen-sharing notification icon (uses official
 *   AccessibilityService.takeScreenshot() automatically in the background!)
 * - ZERO Foreground Service / AlertWindow notification clutter (hosts the minimalist Skydive orb
 *   directly as TYPE_ACCESSIBILITY_OVERLAY on a proper visual WindowContext!)
 * - Proper Android 16 DisplayManager + WindowContext handling (no getDisplay() crash!)
 * - Hardware Volume Down instant kill-switch while active.
 */
class SkydiveAccessibilityService :
    AccessibilityService(),
    DeviceExecutorBridge,
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    private var lastForegroundPackage: String = ""
    private var lastScreenshotTimestampMs: Long = 0L
    private val captureLock=kotlinx.coroutines.sync.Mutex()
    @Volatile private var minCaptureGap=LiveFrames.captureInterval
    @Volatile private var tooFast=false
    @Volatile private var cachedInstalledAppsHint: String? = null
    private val loadingAppIndex=java.util.concurrent.atomic.AtomicBoolean(false)

    // PackageManager can take seconds on a cold process. Never delay a screen,
    // gesture or Live connection for this optional, local launcher index.
    private fun warmAppIndex() {
        if(cachedInstalledAppsHint!=null || !loadingAppIndex.compareAndSet(false,true))return
        serviceScope.launch(Dispatchers.IO) {
            val since=android.os.SystemClock.elapsedRealtime()
            try { getInstalledAppsHint() }
            finally {
                loadingAppIndex.set(false)
                Log.i("ClassicRT","app_index_ms="+(android.os.SystemClock.elapsedRealtime()-since))
            }
        }
    }

    private var overlayWindowContext: Context? = null
    private var overlayWindowManager: WindowManager? = null
    private var annotationView: ComposeView? = null
    private var orbView: SkydivePointer? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var captionView: ComposeView? = null
    private var captionParams: WindowManager.LayoutParams? = null
    private val showQuickDrawerFlow = MutableStateFlow(false)
    @Volatile
    private var desiredCaptionTouchable: Boolean = false
    @Volatile
    private var desiredCaptionFocusable: Boolean = false
    @Volatile
    private var isTouchPassThroughActive: Boolean = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val screenshotExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SkydiveScreenshot").apply { isDaemon = true }
    }
    private var overlayWatchJob: Job? = null
    private var annotationDetachJob: Job? = null
    private var captionDetachJob: Job? = null
    private var orbMoveAnimator: ValueAnimator? = null
    private var userPinnedOrb: Boolean = false
    // Session-local normalized anchor only. Do not persist screen coordinates.
    private var lastLanding: Pair<Float,Float>? = null
    private var holdingPointer=false
    @Volatile
    private var orbHiddenForBankingApp: Boolean = false
    private var lastDisplayConfigKey: Triple<Int, Int, Int> = Triple(0, 0, 0)
    private val autoDodgeRunnable = Runnable { evaluateOrbAutoDodge() }

    private val deviceControls: DeviceControlManager by lazy { DeviceControlManager(applicationContext) }

    override fun onCreate() {
        super.onCreate()
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        initVisualWindowContext()
        refreshDisplayMetrics()
        deviceControls.registerCallbacks()
        warmAppIndex()
        SkydiveApp.instance.orchestrator.attachBridge(this)
        SkydiveApp.instance.liveEngine.attachBridge(
            executor = this,
            onCursorAction = { action, snap ->
                SkydiveApp.instance.orchestrator.showGlidingAnnotation(action, snap)
            },
            onClearCursor = {
                SkydiveApp.instance.orchestrator.clearVisualAnnotation()
            },
            onPhaseSync = { phase, headline, detail ->
                SkydiveApp.instance.orchestrator.syncExternalPhase(phase, headline, detail)
            },
            onStopClassic = {
                SkydiveApp.instance.orchestrator.stop("")
            }
        )

        // Dismiss any lingering "Mode m-Banking" reminder notification now that Accessibility is back ON!
        cancelBankingModeNotification()
        orbHiddenForBankingApp = false
        AccessibilityShortcutHelper.requestTilesRefresh(applicationContext)

        // Automatically show the minimalist Skydive orb as soon as Accessibility connects!
        showOrbOverlay()
        if (SkydiveApp.instance.configStore.config.value.enableWakeWord &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                applicationContext,
                android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            WakeWordForegroundService.start(applicationContext)
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        detachOrbOverlayImmediate()
        _isConnected.value = false
        instance = null
        SkydiveApp.instance.liveEngine.stopSession("Service unbound")
        SkydiveApp.instance.liveEngine.attachBridge(null, { _, _ -> }, {}, { _, _, _ -> })
        SkydiveApp.instance.orchestrator.attachBridge(null)
        WakeWordForegroundService.stop(applicationContext)
        AccessibilityShortcutHelper.requestTilesRefresh(applicationContext)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        deviceControls.unregisterCallbacks()
        detachOrbOverlayImmediate()
        _isConnected.value = false
        instance = null
        SkydiveApp.instance.liveEngine.stopSession("Service destroyed")
        SkydiveApp.instance.liveEngine.attachBridge(null, { _, _ -> }, {}, { _, _, _ -> })
        SkydiveApp.instance.orchestrator.attachBridge(null)
        SkydiveApp.instance.voiceController.stopHandsFree()
        SkydiveApp.instance.voiceController.stopSpeaking()
        WakeWordForegroundService.stop(applicationContext)
        runCatching { screenshotExecutor.shutdownNow() }
        serviceScope.cancel()
        store.clear()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        cachedInstalledAppsHint = null
        SkydiveHttpClient.evictIdleConnections()
        mainExecutor.execute {
            if (SkydiveApp.instance.orchestrator.uiState.value.visualAnnotation == null) {
                detachAnnotationView()
            }
            if (!isCaptionNeededNow()) {
                detachCaptionView()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplayMetrics()
        val g = SkydiveApp.instance.foldDisplayManager.geometry.value
        val nextKey = Triple(g.widthPx, g.heightPx, g.densityDpi)
        // Only re-dock & resize Orb when display geometry/DPI actually changes (Cover <-> Main fold or rotation),
        // NOT when dark mode or soft keyboard toggles!
        if (nextKey != lastDisplayConfigKey) {
            lastDisplayConfigKey = nextKey
            val newOrbPx = getOrbSizePx()
            orbParams?.let { lp ->
                val v = orbView
                if (v != null && (lp.width != newOrbPx || lp.height != newOrbPx)) {
                    lp.width = newOrbPx
                    lp.height = newOrbPx
                    runCatching { overlayWindowManager?.updateViewLayout(v, lp) }
                }
            }
            uiHandler.removeCallbacks(autoDodgeRunnable)
            val last=lastLanding
            if(last!=null){
                settlePointer(last.first*g.widthPx,last.second*g.heightPx)
            } else {
                userPinnedOrb=false
                uiHandler.postDelayed(autoDodgeRunnable,240L)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString().orEmpty()
        if (pkg.isNotBlank() && pkg != packageName) {
            val type = event?.eventType ?: 0
            val isTransientSystemUi = pkg == "com.android.systemui" ||
                pkg == "android" ||
                pkg == "com.google.android.gms" ||
                pkg.contains("honeyboard", ignoreCase = true) ||
                pkg.contains("inputmethod", ignoreCase = true) ||
                pkg.contains("biometrics", ignoreCase = true) ||
                pkg.contains("authfw", ignoreCase = true) ||
                pkg.contains("samsungpass", ignoreCase = true) ||
                pkg.contains("credentialmanager", ignoreCase = true)

            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !isTransientSystemUi) {
                if (BankingAppDetector.isBankingOrWalletApp(pkg)) {
                    // Respect banking privacy & anti-overlay security: pause Live/mic/WakeWord & hide Orb automatically!
                    if (SkydiveApp.instance.liveEngine.state.value.isActive) {
                        SkydiveApp.instance.liveEngine.stopSession("Mode privasi m-Banking")
                    }
                    SkydiveApp.instance.voiceController.stopHandsFree()
                    WakeWordForegroundService.stop(applicationContext)
                    val phase = SkydiveApp.instance.orchestrator.uiState.value.phase
                    if (phase == AgentPhase.THINKING || phase == AgentPhase.ACTING) {
                        SkydiveApp.instance.orchestrator.stop("Dijeda saat aplikasi perbankan aktif")
                    }
                    if (orbView != null && !orbHiddenForBankingApp) {
                        orbHiddenForBankingApp = true
                        Log.d("SkydivePrivacy", "Banking/Wallet app detected ($pkg) -> auto-hiding Orb overlay")
                        detachOrbOverlay()
                    }
                    lastForegroundPackage = pkg
                    return
                } else if (orbHiddenForBankingApp) {
                    orbHiddenForBankingApp = false
                    Log.d("SkydivePrivacy", "Left banking app -> restoring Skydive Orb ($pkg)")
                    showOrbOverlay()
                }
            }

            lastForegroundPackage = pkg
            if (!orbHiddenForBankingApp && (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            ) {
                scheduleOrbAutoDodgeCheck()
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            // Only act as emergency kill-switch when an autonomous UI action is actively executing,
            // NOT while user is casually lowering YouTube/TikTok video volume during Live listening!
            val liveEngine = SkydiveApp.instance.liveEngine
            if (liveEngine.hasPendingConfirmation()) {
                // Cancel ONLY the pending 3s countdown / hard-confirm cleanly without ending Live!
                liveEngine.resolveLiveConfirmation(false)
                return true
            }
            val liveStatus = liveEngine.state.value.status
            if (liveStatus == LiveConnectionStatus.ACTING) {
                liveEngine.stopSession("Aksi dihentikan lewat Volume Bawah")
                return true
            }
            val phase = SkydiveApp.instance.orchestrator.uiState.value.phase
            if (!SkydiveApp.instance.liveEngine.state.value.isActive &&
                (phase == AgentPhase.THINKING ||
                    phase == AgentPhase.ACTING ||
                    phase == AgentPhase.AWAITING_CONFIRMATION)
            ) {
                SkydiveApp.instance.orchestrator.stop("Dihentikan lewat Volume Bawah")
                return true
            }
        }
        return super.onKeyEvent(event)
    }

    /**
     * Android 16-compliant visual context creation via DisplayManager (avoids getDisplay() crash).
     */
    private fun initVisualWindowContext() {
        runCatching {
            val dm = getSystemService(DisplayManager::class.java)
            val defaultDisplay = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            val ctx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && defaultDisplay != null) {
                createDisplayContext(defaultDisplay)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
            } else if (defaultDisplay != null) {
                createDisplayContext(defaultDisplay)
            } else {
                this
            }
            overlayWindowContext = ctx
            overlayWindowManager = ctx.getSystemService(WindowManager::class.java)
        }
    }

    private fun refreshDisplayMetrics() {
        runCatching {
            val ctx = overlayWindowContext ?: this
            val wm = overlayWindowManager ?: ctx.getSystemService(WindowManager::class.java)
            val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                wm.maximumWindowMetrics.bounds
            } else {
                val dm = resources.displayMetrics
                Rect(0, 0, dm.widthPixels, dm.heightPixels)
            }
            val dpi = ctx.resources.configuration.densityDpi
                .takeIf { it > 0 } ?: resources.displayMetrics.densityDpi
            SkydiveApp.instance.foldDisplayManager.updateMetrics(
                widthPx = bounds.width(),
                heightPx = bounds.height(),
                densityDpi = dpi
            )
        }
    }

    // =========================================================================
    // TYPE_ACCESSIBILITY_OVERLAY Management (ZERO Notification Icon!)
    // =========================================================================

    fun showOrbOverlay() {
        mainExecutor.execute {
            if (orbView != null) {
                _isOverlayVisible.value = true
                return@execute
            }
            if (overlayWindowManager == null) initVisualWindowContext()
            val wm = overlayWindowManager ?: return@execute
            val ctx = overlayWindowContext ?: this

            if (lifecycleRegistry.currentState == Lifecycle.State.CREATED ||
                lifecycleRegistry.currentState == Lifecycle.State.INITIALIZED
            ) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }

            // A 48 dp touch target around the compact Sky cursor.
            val orbPx = getOrbSizePx()
            val edgePx = dpToPx(14)
            val topSafeY = getTopSafeOrbY()
            val geom = SkydiveApp.instance.foldDisplayManager.geometry.value
            val startSlot = OrbPositionPlanner.candidateSlots(
                screenW = geom.widthPx,
                screenH = geom.heightPx,
                orbSizePx = orbPx,
                topSafeY = topSafeY,
                edgeMarginPx = edgePx
            ).first()
            userPinnedOrb = false
            lastLanding=null
            holdingPointer=false

            val lp = WindowManager.LayoutParams(
                orbPx,
                orbPx,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = startSlot.x
                y = startSlot.y
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    fitInsetsTypes = 0
                }
            }
            orbParams = lp
            lastDisplayConfigKey = Triple(geom.widthPx, geom.heightPx, geom.densityDpi)

            val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop.coerceAtLeast(dpToPx(6))
            val touchSlopSq = (touchSlop * touchSlop).toFloat()
            val view = SkydivePointer(ctx, isControl=true).apply {
                targetChanged(true)
                onLand = { x,y -> if(orbView===this)settlePointer(x,y) }
                // Unified native 120Hz raw-screen touch controller for Tap, 420ms Long-Press, and 1:1 Drag.
                // Completely eliminates Compose pointerInput tap-vs-drag contention AND WindowManager drag jitter!
                var downRawX = 0f
                var downRawY = 0f
                var startWinX = 0
                var startWinY = 0
                var isDragging = false
                var longPressFired = false
                val longPressRunnable = Runnable {
                    if (!isDragging) {
                        longPressFired = true
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        showQuickDrawerFlow.value = !showQuickDrawerFlow.value
                    }
                }
                setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            holdingPointer=true
                            orbMoveAnimator?.cancel()
                            downRawX = ev.rawX
                            downRawY = ev.rawY
                            startWinX = orbParams?.x ?: 0
                            startWinY = orbParams?.y ?: 0
                            isDragging = false
                            longPressFired = false
                            uiHandler.removeCallbacks(longPressRunnable)
                            uiHandler.postDelayed(longPressRunnable, 420L)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (longPressFired) return@setOnTouchListener true
                            val dx = ev.rawX - downRawX
                            val dy = ev.rawY - downRawY
                            if (!isDragging && (dx * dx + dy * dy) >= touchSlopSq) {
                                isDragging = true
                                userPinnedOrb = true
                                lastLanding=null
                                uiHandler.removeCallbacks(longPressRunnable)
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            if (isDragging) {
                                orbParams?.let { params ->
                                    val curOrbPx = getOrbSizePx()
                                    val g = SkydiveApp.instance.foldDisplayManager.geometry.value
                                    val nextX = (startWinX + dx.toInt())
                                        .coerceIn(0, (g.widthPx - curOrbPx).coerceAtLeast(0))
                                    val nextY = (startWinY + dy.toInt())
                                        .coerceIn(dpToPx(8), (g.heightPx - curOrbPx - dpToPx(8)).coerceAtLeast(dpToPx(8)))
                                    if (params.x != nextX || params.y != nextY) {
                                        params.x = nextX
                                        params.y = nextY
                                        runCatching { wm.updateViewLayout(v, params) }
                                    }
                                }
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            holdingPointer=false
                            uiHandler.removeCallbacks(longPressRunnable)
                            if (isDragging) {
                                orbParams?.let { params ->
                                    val curOrbPx = getOrbSizePx()
                                    val g = SkydiveApp.instance.foldDisplayManager.geometry.value
                                    val safeTop = getTopSafeOrbY()
                                    if (OrbPositionPlanner.isNearTopCenter(params.x, params.y, g.widthPx, curOrbPx, safeTop)) {
                                        userPinnedOrb = false
                                        evaluateOrbAutoDodge()
                                    }
                                }
                            } else if (!longPressFired) {
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                handleOrbPrimaryTap()
                            }
                            isDragging = false
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            holdingPointer=false
                            uiHandler.removeCallbacks(longPressRunnable)
                            isDragging = false
                            true
                        }
                        else -> false
                    }
                }
            }
            orbView = view
            runCatching { wm.addView(view, lp) }

            _isOverlayVisible.value = true
            startLazyOverlayWatchers()
            scheduleOrbAutoDodgeCheck(delayMs = 260L)
        }
    }

    private fun startLazyOverlayWatchers() {
        overlayWatchJob?.cancel()
        overlayWatchJob = serviceScope.launch {
            launch {
                val app = SkydiveApp.instance
                combine(app.liveEngine.state,app.liveEngine.planning,
                        app.orchestrator.uiState,app.voiceController.handsFreeEnabled){ live,waiting,ui,handsFree ->
                    val busy = waiting || ui.phase==AgentPhase.THINKING || ui.phase==AgentPhase.ACTING ||
                        live.status==LiveConnectionStatus.CONNECTING || live.status==LiveConnectionStatus.ACTING
                    Triple(live.isActive || handsFree,busy,live.status==LiveConnectionStatus.SPEAKING)
                }.distinctUntilChanged().collect { (on,busy,talking) ->
                    orbView?.indicate(on,busy,talking)
                }
            }
            // Keep the non-touchable gesture window warm throughout Live.
            launch {
                combine(
                    SkydiveApp.instance.orchestrator.uiState,
                    SkydiveApp.instance.liveEngine.state
                ) { ui, live ->
                    ui.visualAnnotation != null ||
                        live.isActive ||
                        ui.phase == AgentPhase.ACTING ||
                        ui.phase == AgentPhase.GUIDING
                }.distinctUntilChanged().collect { needsAnn ->
                    if (!_isOverlayVisible.value) return@collect
                    if (needsAnn) {
                        annotationDetachJob?.cancel()
                        ensureAnnotationViewAttached()
                    } else {
                        annotationDetachJob?.cancel()
                        annotationDetachJob = launch {
                            delay(2400L)
                            val uiNow = SkydiveApp.instance.orchestrator.uiState.value
                            val liveNow = SkydiveApp.instance.liveEngine.state.value
                            val stillNeeded = uiNow.visualAnnotation != null ||
                                liveNow.isActive ||
                                uiNow.phase == AgentPhase.ACTING ||
                                uiNow.phase == AgentPhase.GUIDING
                            if (!stillNeeded) {
                                detachAnnotationView()
                            }
                        }
                    }
                }
            }

            // Watcher 2: Lazily attach centered caption/drawer window ONLY when text, confirmation, or drawer is active!
            launch {
                combine(
                    showQuickDrawerFlow,
                    SkydiveApp.instance.liveEngine.state,
                    SkydiveApp.instance.orchestrator.uiState
                ) { drawer, live, ui ->
                    computeNeedsCaptionWindow(drawer, live, ui)
                }.distinctUntilChanged().collect { needsCap ->
                    if (!_isOverlayVisible.value) return@collect
                    if (needsCap) {
                        captionDetachJob?.cancel()
                        ensureCaptionViewAttached()
                    } else {
                        captionDetachJob?.cancel()
                        captionDetachJob = launch {
                            delay(360L)
                            if (!isCaptionNeededNow()) {
                                detachCaptionView()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun computeNeedsCaptionWindow(
        drawerOpen: Boolean,
        live: LiveSessionState,
        ui: AgentUiState
    ): Boolean {
        return drawerOpen ||
            live.pendingConfirmation != null ||
            live.status == LiveConnectionStatus.CONNECTING ||
            (live.status == LiveConnectionStatus.ACTING && live.toolStatus.isNotBlank()) ||
            (live.isActive && (live.aiTranscript.isNotBlank() || live.userTranscript.isNotBlank() || live.transientNotice.isNotBlank())) ||
            (live.status == LiveConnectionStatus.ERROR && live.errorMessage.isNotBlank()) ||
            (!live.isActive && (
                ui.liveTranscript.isNotBlank() ||
                    ui.phase == AgentPhase.THINKING ||
                    ui.phase == AgentPhase.ACTING ||
                    ui.phase == AgentPhase.DONE ||
                    ui.phase == AgentPhase.GUIDING ||
                    ui.phase == AgentPhase.ERROR ||
                    ui.phase == AgentPhase.AWAITING_CONFIRMATION ||
                    ui.phase == AgentPhase.SECURE_HANDOFF
                ))
    }

    private fun isCaptionNeededNow(): Boolean {
        return computeNeedsCaptionWindow(
            drawerOpen = showQuickDrawerFlow.value,
            live = SkydiveApp.instance.liveEngine.state.value,
            ui = SkydiveApp.instance.orchestrator.uiState.value
        )
    }

    private fun ensureAnnotationViewAttached() {
        if (annotationView != null || !_isOverlayVisible.value) return
        val wm = overlayWindowManager ?: return
        val ctx = overlayWindowContext ?: this
        val annParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
        val annView = ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(this@SkydiveAccessibilityService)
            setViewTreeSavedStateRegistryOwner(this@SkydiveAccessibilityService)
            setViewTreeViewModelStoreOwner(this@SkydiveAccessibilityService)
            setContent {
                SkydiveFoldTheme {
                    VisualAnnotationOverlay()
                }
            }
        }
        runCatching {
            wm.addView(annView, annParams)
            annotationView = annView
            Log.d("SkydiveCursor", "Attached warm full-screen VisualAnnotationOverlay")
        }.onFailure { err ->
            Log.e("SkydiveCursor", "Failed to attach VisualAnnotationOverlay: ${err.message}", err)
        }
    }

    private fun detachAnnotationView() {
        val wm = overlayWindowManager
        annotationView?.let { v ->
            runCatching { v.disposeComposition() }
            runCatching { wm?.removeViewImmediate(v) }
        }
        annotationView = null
    }

    private fun ensureCaptionViewAttached() {
        if (captionView != null || !_isOverlayVisible.value) return
        val wm = overlayWindowManager ?: return
        val ctx = overlayWindowContext ?: this
        val capLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = if (LocalVision.enabled) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        captionParams = capLp

        val capView = ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(this@SkydiveAccessibilityService)
            setViewTreeSavedStateRegistryOwner(this@SkydiveAccessibilityService)
            setViewTreeViewModelStoreOwner(this@SkydiveAccessibilityService)
            // Tap anywhere outside Quick Drawer dismisses it cleanly!
            setOnTouchListener { _, ev ->
                if (ev.action == android.view.MotionEvent.ACTION_OUTSIDE && showQuickDrawerFlow.value) {
                    showQuickDrawerFlow.value = false
                }
                false
            }
            setContent {
                SkydiveFoldTheme {
                    OverlayCaptionAndDrawerHud(
                        showQuickDrawerFlow = showQuickDrawerFlow,
                        onDismissQuickDrawer = { showQuickDrawerFlow.value = false },
                        onHudWindowModeChanged = { touchable, focusable ->
                            desiredCaptionTouchable = touchable
                            desiredCaptionFocusable = focusable
                            applyCaptionWindowLayout()
                        },
                        onHideOrb = {
                            orbHiddenForBankingApp = false
                            detachOrbOverlay()
                        },
                        onEnterBankingMode = { enterBankingSafeMode() }
                    )
                }
            }
        }
        captionView = capView
        runCatching { wm.addView(capView, capLp) }
    }

    private fun applyCaptionWindowLayout() {
        val wm = overlayWindowManager ?: return
        val v = captionView ?: return
        val params = captionParams ?: return
        val effectiveTouchable = !isTouchPassThroughActive && desiredCaptionTouchable
        val effectiveFocusable = !isTouchPassThroughActive && desiredCaptionFocusable
        val newFlags = when {
            effectiveFocusable -> WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            effectiveTouchable -> WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            else -> WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        // Position Quick Drawer near top-center below Orb when keyboard-focusable so Samsung Keyboard NEVER covers input!
        val newGravity = when {
            effectiveFocusable -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // Keep passive speech captions off the object being tracked in the centre.
            LocalVision.enabled && !desiredCaptionTouchable -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            else -> Gravity.CENTER
        }
        val newY = if (effectiveFocusable) (getTopSafeOrbY() + getOrbSizePx() + dpToPx(14)) else 0
        if (params.flags != newFlags || params.gravity != newGravity || params.y != newY) {
            params.flags = newFlags
            params.gravity = newGravity
            params.y = newY
            runCatching { wm.updateViewLayout(v, params) }
        }
    }

    private fun detachCaptionView() {
        val wm = overlayWindowManager
        captionView?.let { v ->
            runCatching { v.disposeComposition() }
            runCatching { wm?.removeViewImmediate(v) }
        }
        captionView = null
        captionParams = null
        desiredCaptionTouchable = false
        desiredCaptionFocusable = false
    }

    fun detachOrbOverlay() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            detachOrbOverlayImmediate()
        } else {
            mainExecutor.execute { detachOrbOverlayImmediate() }
        }
    }

    private fun handleOrbPrimaryTap() {
        val app = SkydiveApp.instance
        val liveEngine = app.liveEngine
        val orchestrator = app.orchestrator
        val voice = app.voiceController
        val cfg = app.configStore.config.value

        val liveStatus = liveEngine.state.value.status
        val isLiveActive = liveStatus != LiveConnectionStatus.DISCONNECTED && liveStatus != LiveConnectionStatus.ERROR
        val agentPhase = orchestrator.uiState.value.phase
        val isWorking = agentPhase == AgentPhase.THINKING || agentPhase == AgentPhase.ACTING ||
            liveStatus == LiveConnectionStatus.CONNECTING || liveStatus == LiveConnectionStatus.ACTING

        when {
            isLiveActive && liveEngine.isAiCurrentlySpeaking() -> {
                // 1-Tap Instant Barge-In: silence Sky immediately & keep Live listening!
                liveEngine.bargeInNow("Disela lewat ketukan Orb")
            }
            isLiveActive -> liveEngine.stopSession("Sesi Live dimatikan")
            isWorking -> orchestrator.stop("")
            voice.handsFreeEnabled.value -> {
                voice.stopHandsFree()
                orchestrator.clearTransientMessage()
            }
            cfg.hasGeminiLiveReady -> {
                voice.stopHandsFree()
                liveEngine.startSession(enableMic = true)
            }
            else -> {
                voice.startHandsFree(
                    languageTag = cfg.speechLanguage,
                    onPartial = { partial ->
                        orchestrator.updateLiveTranscript(partial, isListening = true)
                    },
                    onFinalResult = { spoken ->
                        orchestrator.updateLiveTranscript(spoken, isListening = false)
                        orchestrator.submitCommand(spoken)
                    },
                    onFatalError = { err ->
                        orchestrator.stop(err)
                    }
                )
            }
        }
    }

    fun moveOrbToPosition(hint: String): String {
        val g = SkydiveApp.instance.foldDisplayManager.geometry.value
        val orbPx = getOrbSizePx()
        val edgePx = dpToPx(14)
        val topY = getTopSafeOrbY()
        val midY = ((g.heightPx - orbPx) / 2).coerceAtLeast(topY)
        val botY = (g.heightPx - orbPx - dpToPx(96)).coerceAtLeast(topY)
        val leftX = edgePx
        val centerX = ((g.widthPx - orbPx) / 2).coerceAtLeast(edgePx)
        val rightX = (g.widthPx - orbPx - edgePx).coerceAtLeast(edgePx)

        val h = hint.lowercase()
        val wantsLeft = h.contains("kiri") || h.contains("left")
        val wantsRight = h.contains("kanan") || h.contains("right")
        val wantsBottom = h.contains("bawah") || h.contains("bottom")
        val wantsTop = h.contains("atas") || h.contains("top")
        val wantsCenter = h.contains("tengah") || h.contains("center") || h.contains("reset")

        val targetX = when {
            wantsLeft -> leftX
            wantsRight -> rightX
            wantsCenter -> centerX
            else -> rightX
        }
        val targetY = when {
            wantsBottom -> botY
            wantsTop -> topY
            wantsCenter && !wantsLeft && !wantsRight -> topY
            else -> midY
        }
        lastLanding=null
        userPinnedOrb = !(wantsCenter && wantsTop && !wantsLeft && !wantsRight)
        mainExecutor.execute {
            animateOrbTo(targetX, targetY)
        }
        return "Orb digeser"
    }

    /**
     * Official 1-tap / voice "Mode m-Banking" (Android public SDK disableSelf()):
     * - Cleanly stops Live, Classic, Hands-Free, Wake Word, and detaches Orb.
     * - Posts a 1-tap notification to open Accessibility Settings once banking is finished.
     * - Officially disables Skydive's AccessibilityService via disableSelf() so even the strictest
     *   Indonesian m-Banking apps (Livin', BRImo, BCA/myBCA, BNI wondr, BSI) open cleanly & safely!
     */
    fun enterBankingSafeMode() {
        mainExecutor.execute {
            Log.d("SkydivePrivacy", "Entering safe Mode m-Banking -> pausing all services & calling disableSelf()")
            orbHiddenForBankingApp = false
            SkydiveApp.instance.liveEngine.stopSession("Mode m-Banking aktif")
            SkydiveApp.instance.orchestrator.stop("Mode m-Banking aktif")
            SkydiveApp.instance.voiceController.stopHandsFree()
            SkydiveApp.instance.voiceController.stopSpeaking()
            WakeWordForegroundService.stop(applicationContext)
            detachOrbOverlayImmediate()
            postBankingModeResumeNotification()
            runCatching { disableSelf() }.onFailure { err ->
                Log.w("SkydivePrivacy", "disableSelf() failed, opening Accessibility Settings: ${err.message}")
                runCatching {
                    startActivity(AccessibilityShortcutHelper.buildDirectAccessibilityIntent(this))
                }
            }
            AccessibilityShortcutHelper.requestTilesRefresh(applicationContext)
        }
    }

    private fun postBankingModeResumeNotification() {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(BANKING_CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    BANKING_CHANNEL_ID,
                    "Mode m-Banking (Jeda Skydive)",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Pintasan 1-ketuk untuk menyalakan kembali Skydive setelah selesai m-Banking"
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(ch)
            }
            val a11yPending = PendingIntent.getActivity(
                this,
                101,
                AccessibilityShortcutHelper.buildDirectAccessibilityIntent(this),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val appPending = PendingIntent.getActivity(
                this,
                102,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val hasHwShortcut = AccessibilityShortcutHelper.isNativeShortcutConfigured(this)
            val shortText = if (hasHwShortcut) {
                "Selesai transaksi? Tekan pintasan tombol fisik (Power + Vol Naik) atau ketuk di sini."
            } else {
                "Selesai transaksi? Ketuk di sini untuk langsung menyalakan Skydive kembali."
            }
            val bigText = if (hasHwShortcut) {
                "Aksesibilitas & Orb dimatikan aman untuk m-Banking. " +
                    "Setelah selesai transaksi, cukup tekan pintasan tombol fisik Samsung (Power + Volume Naik) " +
                    "untuk menyalakan Skydive dalam 0,5 detik — atau ketuk notifikasi ini."
            } else {
                "Aksesibilitas, Orb, dan Wake Word dimatikan sepenuhnya agar m-Banking berjalan lancar. " +
                    "Ketuk 'Nyalakan Skydive' setelah selesai. Tip: aktifkan 'Pintasan Skydive Fold' (Power + Vol Naik) " +
                    "1x saja agar ke depan bisa nyala/mati instan tanpa buka menu Pengaturan!"
            }
            val notif = Notification.Builder(this, BANKING_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_sky_status)
                .setContentTitle("Mode m-Banking Aktif (Skydive Dijeda)")
                .setContentText(shortText)
                .setStyle(Notification.BigTextStyle().bigText(bigText))
                .setContentIntent(a11yPending)
                .addAction(Notification.Action.Builder(null, "Nyalakan Skydive", a11yPending).build())
                .addAction(Notification.Action.Builder(null, "Buka Aplikasi", appPending).build())
                .setAutoCancel(false)
                .build()
            nm.notify(BANKING_NOTIF_ID, notif)
        }
    }

    private fun cancelBankingModeNotification() {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(BANKING_NOTIF_ID)
        }
    }

    private fun detachOrbOverlayImmediate() {
        overlayWatchJob?.cancel()
        overlayWatchJob = null
        annotationDetachJob?.cancel()
        annotationDetachJob = null
        captionDetachJob?.cancel()
        captionDetachJob = null
        uiHandler.removeCallbacks(autoDodgeRunnable)
        orbMoveAnimator?.cancel()
        orbMoveAnimator = null
        showQuickDrawerFlow.value = false
        val wm = overlayWindowManager
        orbView?.let { v ->
            runCatching { wm?.removeViewImmediate(v) }
        }
        detachCaptionView()
        detachAnnotationView()
        orbView = null
        lastLanding=null
        holdingPointer=false
        orbParams = null
        _isOverlayVisible.value = false
        SkydiveApp.instance.voiceController.stopHandsFree()
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
    }

    private fun dpToPx(dp: Int): Int {
        val density = (overlayWindowContext ?: this).resources.displayMetrics.density
        return (dp * density).toInt()
    }

    private fun getOrbSizePx(): Int = dpToPx(CursorDock.CONTROL_DP)

    private fun settlePointer(x:Float,y:Float) {
        val view=orbView?:return
        val lp=orbParams?:return
        val wm=overlayWindowManager?:return
        if(holdingPointer || !view.isAttachedToWindow)return
        val g=SkydiveApp.instance.foldDisplayManager.geometry.value
        if(g.widthPx<=0 || g.heightPx<=0)return
        val density=view.resources.displayMetrics.density
        val dx=CursorDock.axis(x,g.widthPx,lp.width,density)
        val dy=CursorDock.axis(y,g.heightPx,lp.height,density)
        userPinnedOrb=true
        uiHandler.removeCallbacks(autoDodgeRunnable)
        orbMoveAnimator?.cancel()
        lastLanding=(x/g.widthPx).coerceIn(0f,1f) to (y/g.heightPx).coerceIn(0f,1f)
        view.placeTip(dx.tip,dy.tip)
        lp.x=dx.origin
        lp.y=dy.origin
        runCatching { wm.updateViewLayout(view,lp) }
            .onSuccess { Log.i("ClassicRT","cursor_parked=true") }
    }

    private fun getTopSafeOrbY(): Int {
        val insetTop = runCatching {
            val wm = overlayWindowManager ?: return@runCatching 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                wm.currentWindowMetrics.windowInsets.getInsets(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
                ).top
            } else {
                dpToPx(34)
            }
        }.getOrDefault(dpToPx(34))
        return insetTop.coerceAtLeast(dpToPx(28)) + dpToPx(6)
    }

    private fun scheduleOrbAutoDodgeCheck(delayMs: Long = 380L) {
        if (orbView == null || userPinnedOrb) return
        // Always cancel any pending callback to properly debounce rapid scroll bursts!
        uiHandler.removeCallbacks(autoDodgeRunnable)
        uiHandler.postDelayed(autoDodgeRunnable, delayMs)
    }

    private fun evaluateOrbAutoDodge() {
        if (orbView == null || orbParams == null || userPinnedOrb) return
        val geom = SkydiveApp.instance.foldDisplayManager.geometry.value
        val orbPx = getOrbSizePx()
        val edgePx = dpToPx(14)
        val topSafeY = getTopSafeOrbY()
        val maxRelevantY = topSafeY + (orbPx * 2.5f).toInt()

        val root = findTargetAppRootWindow()
        val interactiveRects = mutableListOf<PixelRect>()
        if (root != null) {
            collectTopInteractiveRects(root, interactiveRects, maxRelevantY, depth = 0)
        }

        val best = OrbPositionPlanner.chooseBestSlot(
            screenW = geom.widthPx,
            screenH = geom.heightPx,
            orbSizePx = orbPx,
            topSafeY = topSafeY,
            edgeMarginPx = edgePx,
            rawInteractiveRects = interactiveRects
        )
        animateOrbTo(best.x, best.y)
    }

    private fun collectTopInteractiveRects(
        node: AccessibilityNodeInfo,
        out: MutableList<PixelRect>,
        maxY: Int,
        depth: Int
    ) {
        if (depth > 20 || out.size > 90) return
        if (!node.isVisibleToUser) return
        val r = Rect()
        node.getBoundsInScreen(r)
        // Prune entire subtrees that start strictly below the top orb zone!
        if (r.top >= maxY || r.bottom <= 0) return
        if (r.width() > 0 && r.height() > 0) {
            if (node.isClickable || node.isEditable || node.isCheckable) {
                out.add(PixelRect(r.left, r.top, r.right, r.bottom))
            }
        }
        val count = node.childCount.coerceAtMost(36)
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            collectTopInteractiveRects(child, out, maxY, depth + 1)
        }
    }

    private fun animateOrbTo(targetX: Int, targetY: Int) {
        val view = orbView ?: return
        val params = orbParams ?: return
        val wm = overlayWindowManager ?: return
        val startX = params.x
        val startY = params.y
        if (kotlin.math.abs(startX - targetX) <= 6 && kotlin.math.abs(startY - targetY) <= 6) return

        orbMoveAnimator?.cancel()
        orbMoveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                params.x = (startX + (targetX - startX) * f).toInt()
                params.y = (startY + (targetY - startY) * f).toInt()
                runCatching { wm.updateViewLayout(view, params) }
            }
            start()
        }
    }

    // withOverlayTouchPassThrough already makes the control transparent for
    // automated taps and swipes. No cursor relocation on the dispatch path.
    // =========================================================================
    // Automatic Background Smart Vision (AccessibilityService.takeScreenshot)
    // =========================================================================

    private suspend fun takeSilentBackgroundScreenshot(
        nodes: List<UiNode>,
        extraSensitiveRects: List<NodeRect>
    ): Pair<String?, Boolean> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return (null to false)

        val rawDeferred = CompletableDeferred<Pair<Bitmap?, Boolean>>()
        lastScreenshotTimestampMs = android.os.SystemClock.elapsedRealtime()

        // Run HardwareBuffer -> ARGB_8888 copy OFF the Main Thread on dedicated screenshotExecutor!
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        try {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            if (hwBitmap == null) {
                                rawDeferred.complete(null to false)
                                return
                            }
                            val softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap.recycle()
                            // If caller timed out/cancelled before callback fired, recycle immediately -> 0 leak!
                            if (!rawDeferred.complete(softBitmap to false)) {
                                softBitmap?.recycle()
                            }
                        } catch (t: Throwable) {
                            Log.e("SkydiveVision", "Screenshot copy error: ${t.message}")
                            rawDeferred.complete(null to false)
                        } finally {
                            runCatching { buffer.close() }
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.w("SkydiveVision", "takeScreenshot failed code=$errorCode")
                        if(errorCode==AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT){
                            minCaptureGap=LiveFrames.onThrottle(minCaptureGap)
                            tooFast=true
                        }
                        // Android API 30-36: ERROR_TAKE_SCREENSHOT_SECURE_WINDOW == 6 (NOT 4 which is INVALID_DISPLAY!)
                        val isSecureWindow = errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
                        rawDeferred.complete(null to isSecureWindow)
                    }
                }
            )
        }.onFailure {
            rawDeferred.complete(null to false)
        }

        val (softBitmap, failedSecure) = try {
            withTimeoutOrNull(2800L) { rawDeferred.await() } ?: run {
                // Cancel deferred so late onSuccess immediately recycles any allocated bitmap
                rawDeferred.cancel()
                null to false
            }
        } catch (t: Throwable) {
            rawDeferred.cancel()
            throw t
        }

        if (softBitmap == null) return (null to failedSecure)

        // Heavy downscaling, Set-of-Mark drawing, and JPEG Base64 encoding off Main Thread!
        return withContext(Dispatchers.Default) {
            try {
                val isSecure = SetOfMarkRenderer.isLikelyFlagSecureFrame(softBitmap)
                val encoded = if (isSecure) {
                    null
                } else {
                    val redact = SkydiveApp.instance.configStore.config.value.enablePrivacyRedaction
                    SetOfMarkRenderer.renderAnnotatedBase64(
                        source = softBitmap,
                        nodes = nodes,
                        drawMarks = true,
                        redactSecrets = redact,
                        extraSensitiveRects = extraSensitiveRects
                    )
                }
                val pair = encoded to isSecure
                pair
            } catch (t: Throwable) {
                Log.e("SkydiveVision", "Render SoM error: ${t.message}")
                null to false
            } finally {
                softBitmap.recycle()
            }
        }
    }

    private fun getInstalledAppsHint(): String {
        cachedInstalledAppsHint?.let { return it }
        val hint = runCatching {
            val pm = packageManager
            val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(query, 0)
            val exactPriorityPackages = setOf(
                "com.twitter.android",
                "com.google.android.youtube",
                "com.spotify.music",
                "com.google.android.apps.youtube.music",
                "com.whatsapp",
                "com.whatsapp.w4b",
                "com.instagram.android",
                "com.instagram.barcelona",
                "com.ss.android.ugc.trill",
                "com.zhiliaoapp.musically",
                "com.android.chrome",
                "com.google.android.apps.maps",
                "com.google.android.gm",
                "com.shopee.id",
                "com.tokopedia.tkpd",
                "com.gojek.app",
                "com.grabtaxi.passenger",
                "org.telegram.messenger",
                "com.android.settings",
                "com.samsung.android.app.notes",
                "com.samsung.android.calendar",
                "com.sec.android.app.clockpackage",
                "com.sec.android.gallery3d",
                "com.sec.android.app.camera"
            )
            val priorityWords = listOf(
                "youtube", "spotify", "twitter", "whatsapp", "instagram", "tiktok",
                "chrome", "maps", "gmail", "shopee", "tokopedia", "gojek", "grab",
                "telegram", "notes", "calendar", "clock", "settings", "gallery", "camera", "music"
            )
            val entries = resolved.map { ri ->
                val label = ri.loadLabel(pm).toString().trim()
                val pkg = ri.activityInfo.packageName
                label to pkg
            }.distinctBy { it.second }
                .sortedWith(
                    compareByDescending<Pair<String, String>> { (_, pkg) -> pkg in exactPriorityPackages }
                        .thenByDescending { (label, pkg) ->
                            val l = (label + " " + pkg).lowercase()
                            priorityWords.any { l.contains(it) }
                        }
                        .thenBy { it.first.lowercase() }
                )
                .take(140)
            entries.joinToString(", ") { (label, pkg) -> "$label ($pkg)" }
        }.getOrDefault("")
        cachedInstalledAppsHint = hint
        return hint
    }

    /**
     * Collapses the Quick Settings / Notification shade cleanly after tapping our Quick Settings Tile
     * (Android 12+ official GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE, fallback BACK on API 30).
     */
    fun dismissNotificationShade() {
        mainExecutor.execute {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                } else {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
            }
        }
    }

    override suspend fun captureSnapshot(includeScreenshot: Boolean, forceFresh: Boolean): ScreenSnapshot {
        if(!includeScreenshot)return readSnapshot(false)
        // Wait before sampling nodes, badges and redaction rectangles.
        val requestedAt=android.os.SystemClock.elapsedRealtime()
        captureLock.lock()
        var waited=0L
        try {
            for(attempt in 0..1){
                val remaining=LiveFrames.waitForCapture(android.os.SystemClock.elapsedRealtime(),lastScreenshotTimestampMs,minCaptureGap)
                if(remaining>0){ waited+=remaining;delay(remaining) }
                tooFast=false
                val snap=readSnapshot(true)
                if(tooFast && attempt==0)continue
                if(snap.screenshotBase64Jpeg!=null){
                    val front=withContext(Dispatchers.Main){
                        findTargetAppRootWindows().mapNotNull { it.packageName?.toString() }
                            .firstOrNull { it.isNotBlank() && it!=packageName }
                    }
                    if(front!=snap.packageName || snap.geometry!=SkydiveApp.instance.foldDisplayManager.geometry.value){
                        Log.i("ClassicRT","frame_drop=context_changed")
                        return readSnapshot(false)
                    }
                }
                return snap
            }
            return readSnapshot(false)
        }finally{
            captureLock.unlock()
            Log.i("ClassicRT","capture_ms="+(android.os.SystemClock.elapsedRealtime()-requestedAt)+" cooldown_ms="+waited)
        }
    }

    private suspend fun readSnapshot(includeScreenshot:Boolean):ScreenSnapshot {
        refreshDisplayMetrics()
        val geometry = SkydiveApp.instance.foldDisplayManager.geometry.value

        var keyboardOpen = false
        val (pkgName, visiblePkgs, rawElements) = withContext(Dispatchers.Main) {
            keyboardOpen = windows?.any {
                it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
            } == true
            val targetRoots = findTargetAppRootWindows()
            val pkgs = targetRoots.mapNotNull { it.packageName?.toString()?.takeIf { p -> p.isNotBlank() && p != packageName } }
                .distinct()
            val primaryPkg = pkgs.firstOrNull() ?: lastForegroundPackage.ifBlank { "android" }
            val list = mutableListOf<RawAccessibilityElement>()
            // Per-window cap prevents Window 1 from starving Window 2 in Samsung Z Fold 7 Split-Screen!
            val maxPerWindow = if (targetRoots.size > 1) 380 else 750
            for (root in targetRoots) {
                val winPkg = root.packageName?.toString().orEmpty()
                val startSize = list.size
                collectNodes(
                    node = root,
                    out = list,
                    depth = 0,
                    windowPkg = winPkg,
                    maxOutSize = startSize + maxPerWindow
                )
            }
            Triple(primaryPkg, pkgs, list)
        }

        val pruned = UiTreePruner.prune(rawElements, geometry)
        var base64: String? = null
        var isFlagSecure = false
        if (includeScreenshot) {
            val extraSensitiveRects = UiTreePruner.extractAllSensitiveRects(rawElements, geometry)
            val (img, secure) = takeSilentBackgroundScreenshot(pruned, extraSensitiveRects)
            base64 = img
            isFlagSecure = secure
        }

        return ScreenSnapshot(
            packageName = pkgName,
            nodes = pruned,
            geometry = geometry,
            screenshotBase64Jpeg = base64,
            isFlagSecureDetected = isFlagSecure,
            installedAppsHint = cachedInstalledAppsHint ?: run { warmAppIndex(); "" },
            visibleWindowPackages = visiblePkgs,
            isKeyboardOpen = keyboardOpen
        )
    }

    /**
     * Collects ALL visible target application windows (essential on Samsung Galaxy Z Fold 7
     * Split-Screen / Multi-Window where 2-3 apps are visible side-by-side simultaneously!).
     */
    private fun findTargetAppRootWindows(): List<AccessibilityNodeInfo> {
        val allWindows = windows
        if (!allWindows.isNullOrEmpty()) {
            val ranked = allWindows
                .filter { w ->
                    val rootPkg = w.root?.packageName?.toString()
                    w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                        rootPkg != null && rootPkg != packageName && rootPkg != "com.android.systemui"
                }
                .sortedWith(
                    compareByDescending<android.view.accessibility.AccessibilityWindowInfo> { it.isFocused }
                        .thenByDescending { it.isActive }
                        .thenByDescending { it.layer }
                )
            val roots = ranked.mapNotNull { it.root }.distinctBy { it.windowId }
            if (roots.isNotEmpty()) return roots
        }
        return listOfNotNull(findTargetAppRootWindow())
    }

    private fun findTargetAppRootWindow(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        val activePkg = active?.packageName?.toString()
        if (active != null && activePkg != null && activePkg != packageName && activePkg != "com.android.systemui") {
            return active
        }

        val allWindows = windows
        if (!allWindows.isNullOrEmpty()) {
            val ranked = allWindows
                .filter { w ->
                    val rootPkg = w.root?.packageName?.toString()
                    w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                        rootPkg != null && rootPkg != packageName && rootPkg != "com.android.systemui"
                }
                .sortedWith(
                    compareByDescending<android.view.accessibility.AccessibilityWindowInfo> { it.isFocused }
                        .thenByDescending { it.isActive }
                        .thenByDescending { it.layer }
                )
            ranked.firstOrNull()?.root?.let { return it }
        }
        return if (activePkg != packageName) active else null
    }

    @Suppress("DEPRECATION")
    private fun collectNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<RawAccessibilityElement>,
        depth: Int,
        windowPkg: String = "",
        maxOutSize: Int = 750
    ) {
        if (depth > 36 || out.size >= maxOutSize) return
        // Skip offscreen/recycled invisible subtrees early so they never starve visible elements!
        if (depth > 1 && !node.isVisibleToUser) return
        val rect = Rect()
        node.getBoundsInScreen(rect)

        var ownText = node.text?.toString().orEmpty().trim()
        val ownDesc = node.contentDescription?.toString().orEmpty().trim()

        // Critical for YouTube cards, Spotify song rows, X buttons, Shopee/Tokopedia 2-column product grids:
        // Deeply aggregate descendant labels (up to depth 9) for clickable/editable cards so product cards
        // like `dd_module_product_card_3` carry their real product title & price instead of a blind viewId,
        // while flagging `isAggregatedCard = true` so Safety Gate NEVER blocks browsing a product card or WA chat!
        val geom = SkydiveApp.instance.foldDisplayManager.geometry.value
        val isFullScreenWrapper = rect.width() >= (geom.widthPx * 0.90f) && rect.height() >= (geom.heightPx * 0.78f)
        var wasAggregatedCard = false
        if ((node.isClickable || node.isEditable) && !isFullScreenWrapper && ownText.isBlank() && ownDesc.isBlank()) {
            ownText = aggregateChildLabels(node, maxDepth = 9)
            wasAggregatedCard = ownText.isNotBlank()
        }

        val actionList = if (node.isScrollable) node.actionList else emptyList()
        val canScrollFwd = actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
        val canScrollBwd = actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD }

        out.add(
            RawAccessibilityElement(
                text = ownText,
                contentDescription = ownDesc,
                viewId = node.viewIdResourceName.orEmpty(),
                className = node.className?.toString().orEmpty(),
                isClickable = node.isClickable,
                isEditable = node.isEditable,
                isScrollable = node.isScrollable,
                isCheckable = node.isCheckable,
                isChecked = node.isChecked,
                isVisible = node.isVisibleToUser,
                isEnabled = node.isEnabled,
                boundsPx = NodeRect(rect.left, rect.top, rect.right, rect.bottom),
                isLeaf = node.childCount == 0,
                isPassword = node.isPassword,
                isFocused = node.isFocused,
                isSelected = node.isSelected,
                isAggregatedCard = wasAggregatedCard,
                canScrollForward = canScrollFwd,
                canScrollBackward = canScrollBwd,
                windowPackage = windowPkg
            )
        )

        val count = node.childCount
        for (i in 0 until count) {
            if (out.size >= maxOutSize) break
            val child = node.getChild(i) ?: continue
            collectNodes(child, out, depth + 1, windowPkg, maxOutSize)
        }
    }

    private fun aggregateChildLabels(parent: AccessibilityNodeInfo, maxDepth: Int): String {
        val parts = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo, d: Int) {
            if (d > maxDepth || parts.size >= 6) return
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                if (!c.isVisibleToUser || c.isPassword) continue
                val t = c.text?.toString()?.trim().orEmpty()
                val desc = c.contentDescription?.toString()?.trim().orEmpty()
                val candidate = t.ifBlank { desc }
                if (candidate.isNotBlank() && parts.none { it.equals(candidate, ignoreCase = true) }) {
                    parts.add(candidate.take(85))
                }
                if (parts.size < 6) walk(c, d + 1)
            }
        }
        walk(parent, 1)
        return parts.joinToString(" · ").take(240)
    }

    override suspend fun executeAction(action: AgentAction, snapshot: ScreenSnapshot): String {
        val geom = SkydiveApp.instance.foldDisplayManager.geometry.value
        return when (action) {
            is AgentAction.TapNode -> {
                val origNode = snapshot.nodes.firstOrNull { it.somId == action.somId }
                    ?: return "Elemen #${action.somId} tidak ditemukan"
                val liveTarget = resolveLiveLockOnTarget(origNode)
                    ?: return "TARGET_MOVED_OFFSCREEN: Elemen '${origNode.displayLabel}' sudah bergeser keluar layar sebelum diketuk (dibatalkan agar tidak salah pencet elemen lain)."
                if (rootInActiveWindow?.packageName?.toString() != snapshot.packageName)
                    return "ACTION_BLOCKED_VISUAL: aplikasi berganti"
                var rejected = false
                val ok = performTap(liveTarget.boundsPx.centerX.toFloat(), liveTarget.boundsPx.centerY.toFloat()) { rejected = true }
                if (rejected) "DISPATCH_REJECTED" else if (ok) "OK" else "Gagal ketuk"
            }

            is AgentAction.TapNormalized -> {
                val (px, py) = geom.toPixels(action.xNorm, action.yNorm)
                if (rootInActiveWindow?.packageName?.toString() != snapshot.packageName)
                    return "ACTION_BLOCKED_VISUAL: aplikasi berganti"
                var rejected = false
                val ok = performTap(px, py) { rejected = true }
                if (rejected) "DISPATCH_REJECTED" else if (ok) "OK" else "Gagal ketuk"
            }

            is AgentAction.LongPressNode -> {
                val origNode = snapshot.nodes.firstOrNull { it.somId == action.somId }
                    ?: return "Elemen #${action.somId} tidak ditemukan"
                val liveTarget = resolveLiveLockOnTarget(origNode)
                    ?: return "TARGET_MOVED_OFFSCREEN: Elemen '${origNode.displayLabel}' sudah bergeser keluar layar sebelum ditekan lama."
                val ok = performLongPress(liveTarget.boundsPx.centerX.toFloat(), liveTarget.boundsPx.centerY.toFloat(), action.durationMs)
                if (ok) "OK" else "Gagal tekan lama"
            }

            is AgentAction.LongPressNormalized -> {
                val (px, py) = geom.toPixels(action.xNorm, action.yNorm)
                val ok = performLongPress(px, py, action.durationMs)
                if (ok) "OK" else "Gagal tekan lama"
            }

            is AgentAction.DoubleTapNode -> {
                val origNode = snapshot.nodes.firstOrNull { it.somId == action.somId }
                    ?: return "Elemen #${action.somId} tidak ditemukan"
                val liveTarget = resolveLiveLockOnTarget(origNode)
                    ?: return "TARGET_MOVED_OFFSCREEN: Elemen '${origNode.displayLabel}' sudah bergeser keluar layar sebelum diketuk ganda."
                val ok = performDoubleTap(liveTarget.boundsPx.centerX.toFloat(), liveTarget.boundsPx.centerY.toFloat())
                if (ok) "OK" else "Gagal ketuk ganda"
            }

            is AgentAction.DoubleTapNormalized -> {
                val (px, py) = geom.toPixels(action.xNorm, action.yNorm)
                val ok = performDoubleTap(px, py)
                if (ok) "OK" else "Gagal ketuk ganda"
            }

            is AgentAction.DragNormalized -> {
                val (sx, sy) = geom.toPixels(action.startXNorm, action.startYNorm)
                val (ex, ey) = geom.toPixels(action.endXNorm, action.endYNorm)
                val ok = performDrag(sx, sy, ex, ey, action.durationMs)
                if (ok) "OK" else "Gagal geser drag"
            }

            is AgentAction.PinchZoom -> {
                val (f1, f2) = action.computeTwoFingerEndpoints()
                val (f1Sx, f1Sy) = geom.toPixels(f1.first.first, f1.first.second)
                val (f1Ex, f1Ey) = geom.toPixels(f1.second.first, f1.second.second)
                val (f2Sx, f2Sy) = geom.toPixels(f2.first.first, f2.first.second)
                val (f2Ex, f2Ey) = geom.toPixels(f2.second.first, f2.second.second)
                val ok = performPinchZoom(f1Sx, f1Sy, f1Ex, f1Ey, f2Sx, f2Sy, f2Ex, f2Ey, action.durationMs)
                if (ok) "OK" else "Gagal zoom 2 jari"
            }

            is AgentAction.ActionBatch -> executeActionBatch(action, snapshot)

            is AgentAction.TypeText -> {
                val explicitTargetNode = action.somId?.let { id ->
                    snapshot.nodes.firstOrNull { it.somId == id }
                }

                // 1. Check if an editable input ALREADY has system focus AND matches explicit som_id (if provided!).
                //    Fixes multi-field forms (Gmail To/Subject/Body, Calendar, Chat) where a different input had focus!
                var focused = withContext(Dispatchers.Main) {
                    runCatching {
                        super.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    }.getOrNull()?.takeIf { node ->
                        if (!node.isEditable || node.packageName?.toString() == packageName) return@takeIf false
                        if (explicitTargetNode == null) return@takeIf true
                        val r = Rect()
                        node.getBoundsInScreen(r)
                        val tb = explicitTargetNode.boundsPx
                        kotlin.math.abs(r.centerX() - tb.centerX) <= 60 && kotlin.math.abs(r.centerY() - tb.centerY) <= 60
                    }
                }

                // 2. Tap to focus when nothing matching is focused yet (prioritizing explicit som_id!)
                if (focused == null) {
                    val tapTarget = explicitTargetNode ?: snapshot.nodes.firstOrNull { it.isEditable }
                    if (tapTarget != null) {
                        performTap(tapTarget.boundsPx.centerX.toFloat(), tapTarget.boundsPx.centerY.toFloat())
                        delay(420L)
                    }

                    focused = withContext(Dispatchers.Main) {
                        runCatching {
                            super.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                        }.getOrNull()?.takeIf { it.isEditable && it.packageName?.toString() != packageName }
                            ?: explicitTargetNode?.let { t ->
                                findTargetAppRootWindows().firstNotNullOfOrNull { root ->
                                    findNodeAtPoint(root, t.boundsPx.centerX, t.boundsPx.centerY)?.takeIf { it.isEditable }
                                }
                            }
                            ?: findTargetAppRootWindow()?.let { r ->
                                r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
                                    ?: findEditableNode(r)
                            }
                            ?: windows?.firstNotNullOfOrNull { w ->
                                val r = w.root
                                if (r != null && r.packageName?.toString() != packageName) {
                                    r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
                                        ?: findEditableNode(r)
                                } else null
                            }
                    }
                }

                var effectiveText = action.text
                val typedResult = withContext(Dispatchers.Main) {
                    val target = focused
                    if (target != null) {
                        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        effectiveText = when {
                            action.clearOnly -> ""
                            action.append -> {
                                val existing = target.text?.toString().orEmpty()
                                when {
                                    existing.isBlank() -> action.text
                                    action.text.isBlank() -> existing
                                    existing.last().isWhitespace() -> existing + action.text
                                    else -> "$existing ${action.text}"
                                }
                            }
                            else -> action.text
                        }
                        val args = Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                effectiveText
                            )
                        }
                        var setOk = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                        if (!setOk) {
                            // Select-all + clipboard paste (or clear) fallback for custom WebViews / Instagram / TikTok inputs
                            runCatching {
                                val existingLen = target.text?.length ?: 0
                                if (existingLen > 0) {
                                    val selArgs = Bundle().apply {
                                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
                                    }
                                    target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                                }
                                if (effectiveText.isEmpty()) {
                                    setOk = target.performAction(AccessibilityNodeInfo.ACTION_CUT)
                                } else {
                                    val cm = getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(ClipData.newPlainText("skydive_input", effectiveText))
                                    setOk = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                                }
                            }
                        }
                        var imeSubmitted = false
                        if (action.submit && !action.clearOnly && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            imeSubmitted = target.performAction(
                                AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                            )
                        }
                        val targetBounds = Rect()
                        target.getBoundsInScreen(targetBounds)
                        Log.d(
                            "SkydiveAgent",
                            "TypeText node=${target.className} setOk=$setOk submit=${action.submit} append=${action.append} clearOnly=${action.clearOnly} ime=$imeSubmitted"
                        )
                        Triple(setOk, imeSubmitted, targetBounds)
                    } else {
                        Log.w("SkydiveAgent", "TypeText: no editable/focused node found")
                        Triple(false, false, Rect())
                    }
                }

                // Auto-submit fallback for apps like Tokopedia/Shopee that ignore ACTION_IME_ENTER
                // and put an explicit "Cari" / "Search" button right next to the search bar!
                if (typedResult.first && action.submit && !action.clearOnly) {
                    delay(260L)
                    val stillShowingSameInput = withContext(Dispatchers.Main) {
                        val cur = runCatching { super.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                        val curText = cur?.text?.toString().orEmpty()
                        cur != null && curText.equals(effectiveText, ignoreCase = true)
                    }
                    if (stillShowingSameInput) {
                        val submitBtn = snapshot.nodes.firstOrNull { n ->
                            val lbl = n.displayLabel.lowercase().trim()
                            val sameRow = kotlin.math.abs(n.boundsPx.centerY - typedResult.third.centerY()) <= 110
                            sameRow && n.isClickable && !n.isEditable &&
                                lbl in setOf("cari", "search", "go", "telusuri")
                        }
                        if (submitBtn != null) {
                            Log.d("SkydiveAgent", "Auto-tapping adjacent submit button '${submitBtn.displayLabel}'")
                            performTap(submitBtn.boundsPx.centerX.toFloat(), submitBtn.boundsPx.centerY.toFloat())
                        }
                    }
                }
                if (typedResult.first) {
                    if (action.clearOnly) "Kolom dikosongkan" else "Teks terisi"
                } else {
                    "Kolom input tidak ditemukan"
                }
            }

            is AgentAction.Swipe -> {
                val count = action.repeat.coerceIn(1, 4)
                var ok = true
                for (i in 0 until count) {
                    ok = performSwipe(
                        direction = action.direction,
                        w = geom.widthPx,
                        h = geom.heightPx,
                        distanceFraction = action.distanceFraction,
                        pane = action.pane,
                        activePackage = snapshot.packageName
                    )
                    if (!ok) break
                    if (i < count - 1) delay(240L)
                }
                if (ok) "OK" else "Gagal geser"
            }

            is AgentAction.SystemKey -> {
                val globalAction = when (action.key) {
                    SystemKeyAction.BACK -> GLOBAL_ACTION_BACK
                    SystemKeyAction.HOME -> GLOBAL_ACTION_HOME
                    SystemKeyAction.RECENTS -> GLOBAL_ACTION_RECENTS
                    SystemKeyAction.NOTIFICATIONS -> GLOBAL_ACTION_NOTIFICATIONS
                    SystemKeyAction.QUICK_SETTINGS -> GLOBAL_ACTION_QUICK_SETTINGS
                }
                val ok = performGlobalAction(globalAction)
                if (ok) "OK" else "Gagal tombol sistem"
            }

            is AgentAction.OpenApp -> {
                val (res, resolvedPkg) = launchApp(action.packageName, action.appName)
                if (res == "Aplikasi dibuka" && !resolvedPkg.isNullOrBlank()) {
                    waitForAppInForeground(resolvedPkg)
                }
                res
            }

            is AgentAction.LaunchDeepIntent -> launchDeepIntent(action)

            is AgentAction.DeviceControl -> deviceControls.execute(
                action = action,
                performGlobalAction = { id -> withContext(Dispatchers.Main) { performGlobalAction(id) } },
                takeCleanScreenshot = { takeCleanUserScreenshot() },
                pasteIntoFocusedInput = { pasteClipboardIntoFocusedInput() },
                hideOrb = {
                    orbHiddenForBankingApp = false
                    detachOrbOverlay()
                },
                moveOrb = { posHint -> moveOrbToPosition(posHint) },
                enterBankingMode = { enterBankingSafeMode() }
            )

            is AgentAction.Wait -> {
                delay(action.durationMs)
                "Menunggu selesai"
            }

            is AgentAction.GuideHighlight,
            is AgentAction.RequestSecureHandoff,
            is AgentAction.Done -> "OK"
        }
    }

    override fun showTapIndicator(xNorm: Int, yNorm: Int) = Unit

    private suspend fun takeCleanUserScreenshot(): Boolean {
        var capturedControl: SkydivePointer? = null
        var prevCapVis: Int? = null
        var prevAnnVis: Int? = null
        return try {
            withContext(Dispatchers.Main) {
                capturedControl = orbView
                prevCapVis = captionView?.visibility
                prevAnnVis = annotationView?.visibility
                capturedControl?.hideForCapture(true)
                captionView?.visibility = View.INVISIBLE
                annotationView?.visibility = View.INVISIBLE
            }
            delay(70L)
            val ok = withContext(Dispatchers.Main) {
                performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            }
            delay(360L)
            ok
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                capturedControl?.hideForCapture(false)
                if (prevCapVis != null) captionView?.visibility = prevCapVis!!
                if (prevAnnVis != null) annotationView?.visibility = prevAnnVis!!
            }
        }
    }

    private suspend fun pasteClipboardIntoFocusedInput(): Boolean {
        return withContext(Dispatchers.Main) {
            val target = runCatching { super.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
                ?.takeIf { it.isEditable }
                ?: findEditableNode(findTargetAppRootWindow())
                ?: return@withContext false
            if (target.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return@withContext true
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this@SkydiveAccessibilityService)?.toString().orEmpty()
            if (clipText.isBlank()) return@withContext false
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, clipText)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
    }

    override fun speakIfEnabled(text: String) {
        val cfg = SkydiveApp.instance.configStore.config.value
        if (cfg.speakReplies) {
            SkydiveApp.instance.voiceController.speak(text, cfg.speechLanguage)
        }
    }

    /**
     * Makes our floating orb + caption temporarily touch-transparent during automated gestures
     * so our own overlay NEVER intercepts taps or accidentally stops itself (fixes Spotify, Instagram, Chrome!).
     * Uses NonCancellable in finally so cancelling a task NEVER leaves the orb permanently untouchable!
     */
    private suspend fun <T> withOverlayTouchPassThrough(tapX:Float?=null,tapY:Float?=null,block: suspend () -> T): T {
        val view = orbView
        val params = orbParams
        val wm = overlayWindowManager
        var addedOrbFlag = false
        var changedCaption = false
        if (wm != null) {
            withContext(Dispatchers.Main) {
                isTouchPassThroughActive = true
                // Skip the window relayout only for a stationary control clearly outside a single tap.
                val outside=if(view!=null && tapX!=null && tapY!=null && view.isShown &&
                    view.width>0 && view.height>0 && orbMoveAnimator?.isRunning!=true){
                    val xy=IntArray(2)
                    view.getLocationOnScreen(xy)
                    val margin=dpToPx(4)
                    tapX<xy[0]-margin || tapX>xy[0]+view.width+margin ||
                        tapY<xy[1]-margin || tapY>xy[1]+view.height+margin
                }else false
                if (!outside && view != null && params != null &&
                    (params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0
                ) {
                    params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    runCatching { wm.updateViewLayout(view, params) }
                    addedOrbFlag = true
                }
                if (captionView != null && captionParams != null &&
                    (captionParams!!.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0
                ) {
                    applyCaptionWindowLayout()
                    changedCaption = true
                }
            }
            if (addedOrbFlag || changedCaption) delay(28L)
        }
        return try {
            block()
        } finally {
            if (wm != null) {
                withContext(NonCancellable + Dispatchers.Main) {
                    isTouchPassThroughActive = false
                    if (addedOrbFlag && view != null && params != null && orbView === view) {
                        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                        runCatching { wm.updateViewLayout(view, params) }
                    }
                    // Single-source-of-truth restoration: respects any mid-gesture onHudWindowModeChanged updates!
                    applyCaptionWindowLayout()
                }
            }
        }
    }

    /**
     * Smart foreground waiter after OpenApp: exits fast (~0.7s) for warm apps,
     * waits cleanly up to ~3.2s for heavy cold-starts (Tokopedia/Shopee/Spotify) so we never waste an AI step!
     */
    private suspend fun waitForAppInForeground(targetPackage: String) {
        val deadline = System.currentTimeMillis() + 3200L
        while (System.currentTimeMillis() < deadline) {
            delay(200L)
            val currentPkg = withContext(Dispatchers.Main) {
                findTargetAppRootWindow()?.packageName?.toString().orEmpty()
            }
            if (currentPkg == targetPackage) {
                delay(550L) // Brief render settle
                return
            }
        }
    }

    private suspend fun performTap(x: Float, y: Float, onRejected: () -> Unit = {}): Boolean {
        return withOverlayTouchPassThrough(x,y) {
            withContext(Dispatchers.Main) {
                val path = Path().apply { moveTo(x, y) }
                val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val deferred = CompletableDeferred<Boolean>()
                val dispatched = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            deferred.complete(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            deferred.complete(false)
                        }
                    },
                    null
                )
                if (!dispatched) { onRejected(); false } else (withTimeoutOrNull(1400L) { deferred.await() } ?: false)
            }
        }
    }

    private suspend fun performLongPress(x: Float, y: Float, durationMs: Long = 750L): Boolean {
        return withOverlayTouchPassThrough() {
            withContext(Dispatchers.Main) {
                val path = Path().apply { moveTo(x, y) }
                val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(450L, 2500L))
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val deferred = CompletableDeferred<Boolean>()
                val dispatched = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            deferred.complete(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            deferred.complete(false)
                        }
                    },
                    null
                )
                if (!dispatched) false else (withTimeoutOrNull(durationMs + 1200L) { deferred.await() } ?: true)
            }
        }
    }

    private suspend fun performDoubleTap(x: Float, y: Float): Boolean {
        val first = performTap(x, y)
        if (!first) return false
        delay(85L)
        return performTap(x, y)
    }

    private suspend fun performDrag(
        sx: Float,
        sy: Float,
        ex: Float,
        ey: Float,
        durationMs: Long = 450L
    ): Boolean {
        return withOverlayTouchPassThrough {
            withContext(Dispatchers.Main) {
                val path = Path().apply {
                    moveTo(sx, sy)
                    lineTo(ex, ey)
                }
                val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(180L, 2000L))
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val deferred = CompletableDeferred<Boolean>()
                val dispatched = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            deferred.complete(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            deferred.complete(false)
                        }
                    },
                    null
                )
                if (!dispatched) false else (withTimeoutOrNull(durationMs + 1400L) { deferred.await() } ?: true)
            }
        }
    }

    /**
     * True physical 2-finger simultaneous multi-touch gesture (Pinch-to-Zoom In / Out)
     * via Android AccessibilityService multi-stroke GestureDescription.
     */
    private suspend fun performPinchZoom(
        f1StartX: Float,
        f1StartY: Float,
        f1EndX: Float,
        f1EndY: Float,
        f2StartX: Float,
        f2StartY: Float,
        f2EndX: Float,
        f2EndY: Float,
        durationMs: Long = 420L
    ): Boolean {
        return withOverlayTouchPassThrough {
            withContext(Dispatchers.Main) {
                val dur = durationMs.coerceIn(220L, 1400L)
                val path1 = Path().apply {
                    moveTo(f1StartX, f1StartY)
                    lineTo(f1EndX, f1EndY)
                }
                val path2 = Path().apply {
                    moveTo(f2StartX, f2StartY)
                    lineTo(f2EndX, f2EndY)
                }
                val stroke1 = GestureDescription.StrokeDescription(path1, 0L, dur)
                val stroke2 = GestureDescription.StrokeDescription(path2, 0L, dur)
                val gesture = GestureDescription.Builder()
                    .addStroke(stroke1)
                    .addStroke(stroke2)
                    .build()
                val deferred = CompletableDeferred<Boolean>()
                val dispatched = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            deferred.complete(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            deferred.complete(false)
                        }
                    },
                    null
                )
                if (!dispatched) false else (withTimeoutOrNull(dur + 1400L) { deferred.await() } ?: true)
            }
        }
    }

    /**
     * Executes up to 5 queued same-screen actions in a single AI turn ("1 Brain, Many Fast Hands")
     * guarded by Zero-Blindness pre-flight sensitive check + <15ms inter-step UI tree verification
     * and live coordinate remapping so comprehension NEVER degrades.
     */
    private suspend fun executeActionBatch(
        action: AgentAction.ActionBatch,
        initialSnapshot: ScreenSnapshot
    ): String {
        val steps = action.steps.take(MultiCursorBatchGuard.MAX_BATCH_STEPS)
        if (steps.isEmpty()) return "Batch kosong"

        val cfg = SkydiveApp.instance.configStore.config.value
        if (!action.preConfirmed) {
            MultiCursorBatchGuard.findFirstSensitiveStep(steps, cfg.confirmSensitiveActions)?.let { sensitive ->
                return "SENSITIVE_CONFIRMATION_REQUIRED: Langkah batch '${sensitive.label}' bersifat sensitif. Konfirmasi dulu ke pengguna sebelum mengeksekusi."
            }
        }

        // Map each step to its optional normalized point and index inside allPoints for synchronized visual cursors
        val allPoints = mutableListOf<Pair<Int, Int>>()
        val stepToVisualIdx = IntArray(steps.size) { -1 }
        steps.forEachIndexed { i, st ->
            val pt = MultiCursorBatchGuard.extractBatchTargetPoints(listOf(st), initialSnapshot).firstOrNull()
            if (pt != null) {
                stepToVisualIdx[i] = allPoints.size
                allPoints.add(pt)
            }
        }

        val completedLogs = mutableListOf<String>()
        var currentSnap = initialSnapshot

        for (idx in steps.indices) {
            val rawStep = steps[idx]

            // Zero-Blindness inter-step check (<15ms zero-screenshot UI tree check) before step 2..N
            if (idx > 0) {
                currentSnap = captureSnapshot(includeScreenshot = false, forceFresh = false)
                val abort = MultiCursorBatchGuard.shouldAbortBetweenSteps(
                    initialPackage = initialSnapshot.packageName,
                    initialVisiblePackages = initialSnapshot.visibleWindowPackages,
                    liveSnapshot = currentSnap,
                    nextStep = rawStep,
                    initialSnapshot = initialSnapshot,
                    allowAppChange = action.allowAppChange
                )
                if (abort.shouldAbort) {
                    Log.w("SkydiveBatch", "Zero-Blindness Early Abort at step ${idx + 1}/${steps.size}: ${abort.reason}")
                    val doneSummary = completedLogs.joinToString("; ").ifBlank { "belum ada" }
                    return "Batch berhenti aman di langkah ${idx + 1}/${steps.size} (${abort.reason}). Selesai: $doneSummary"
                }
            }

            // Live coordinate remapping: if an element shifted slightly after prior tap, hit its live node!
            var livePointOverride: Pair<Int, Int>? = null
            val effectiveStep: AgentAction = if (idx == 0) {
                rawStep
            } else {
                when (rawStep) {
                    is AgentAction.TapNode -> {
                        val orig = initialSnapshot.nodes.firstOrNull { it.somId == rawStep.somId }
                        val live = orig?.let { MultiCursorBatchGuard.findMatchingLiveNode(it, currentSnap) }
                        if (live != null) {
                            livePointOverride = live.boundsNorm.centerX to live.boundsNorm.centerY
                            rawStep.copy(somId = live.somId)
                        } else rawStep
                    }
                    is AgentAction.DoubleTapNode -> {
                        val orig = initialSnapshot.nodes.firstOrNull { it.somId == rawStep.somId }
                        val live = orig?.let { MultiCursorBatchGuard.findMatchingLiveNode(it, currentSnap) }
                        if (live != null) {
                            livePointOverride = live.boundsNorm.centerX to live.boundsNorm.centerY
                            rawStep.copy(somId = live.somId)
                        } else rawStep
                    }
                    is AgentAction.TypeText -> {
                        val orig = rawStep.somId?.let { id -> initialSnapshot.nodes.firstOrNull { it.somId == id } }
                        val live = orig?.let { MultiCursorBatchGuard.findMatchingLiveNode(it, currentSnap) }
                        if (live != null) {
                            livePointOverride = live.boundsNorm.centerX to live.boundsNorm.centerY
                            rawStep.copy(somId = live.somId)
                        } else if (rawStep.somId != null) {
                            // Input field may have expanded/refocused; let TypeText target active FOCUS_INPUT cleanly
                            rawStep.copy(somId = null)
                        } else rawStep
                    }
                    else -> rawStep
                }
            }

            // Update Living Multi-Cursor Overlay to highlight active waypoint & mark previous waypoints emerald!
            val visIdx = stepToVisualIdx[idx]
            if (visIdx >= 0 && allPoints.isNotEmpty()) {
                val curAnn = SkydiveApp.instance.orchestrator.uiState.value.visualAnnotation
                val alreadyShowingStep0 = idx == 0 &&
                    curAnn != null &&
                    curAnn.multiTargetsNorm == allPoints &&
                    curAnn.multiActiveIndex == 0
                if (!alreadyShowingStep0) {
                    SkydiveApp.instance.orchestrator.showMultiCursorBatchStep(
                        allPointsNorm = allPoints,
                        activeIndex = visIdx,
                        activePointNorm = livePointOverride ?: allPoints[visIdx],
                        caption = effectiveStep.label
                    )
                    if (cfg.enableGlidingCursor) {
                        delay(if (idx == 0) 110L else 85L)
                    }
                }
            }

            val stepOutcome = executeAction(effectiveStep, currentSnap)
            val failed = stepOutcome.startsWith("Gagal", ignoreCase = true) ||
                stepOutcome.contains("tidak ditemukan", ignoreCase = true) ||
                stepOutcome.startsWith("TARGET_MOVED_OFFSCREEN:", ignoreCase = true) ||
                stepOutcome.startsWith("SENSITIVE_CONFIRMATION_REQUIRED:", ignoreCase = true)
            completedLogs.add("${idx + 1}. ${effectiveStep.label} -> $stepOutcome")
            if (failed) {
                Log.w("SkydiveBatch", "Stopping batch at step ${idx + 1}/${steps.size} due to step failure: $stepOutcome")
                return "Batch berhenti di langkah ${idx + 1}/${steps.size} ($stepOutcome). Selesai: ${completedLogs.joinToString("; ")}"
            }

            val nextStep = steps.getOrNull(idx + 1)
            if (nextStep != null) {
                val settleMs = when {
                    nextStep is AgentAction.TypeText -> 380L
                    effectiveStep is AgentAction.TypeText -> if (effectiveStep.submit) 520L else 280L
                    effectiveStep is AgentAction.Swipe || effectiveStep is AgentAction.DragNormalized -> 300L
                    else -> 150L
                }
                delay(settleMs)
            }
        }

        // Briefly mark all waypoints emerald when finishing a multi-step batch
        if (allPoints.size >= 2) {
            SkydiveApp.instance.orchestrator.showMultiCursorBatchStep(
                allPointsNorm = allPoints,
                activeIndex = allPoints.size,
                activePointNorm = allPoints.last(),
                caption = "Multi-Kursor selesai"
            )
        }

        return "Batch ${completedLogs.size}/${steps.size} selesai: ${completedLogs.joinToString("; ")}"
    }

    /**
     * Pre-Tap Live Lock-On (<12 ms zero-screenshot UI tree check right before finger contact):
     * Re-tracks moving list items (e.g. "Dafa" shifted by scroll inertia or incoming messages)
     * and aborts safely if the labeled element scrolled off-screen so Sky NEVER taps someone else!
     */
    private suspend fun resolveLiveLockOnTarget(origNode: UiNode): UiNode? {
        val liveSnap = runCatching {
            captureSnapshot(includeScreenshot = false, forceFresh = false)
        }.getOrNull() ?: return null

        return when (val lock = LiveTargetLockOn.resolveBeforeTouch(origNode, liveSnap)) {
            is LiveTargetLockOn.LockResult.Locked -> {
                if (lock.shiftedPx > 22) {
                    Log.d(
                        "SkydiveLockOn",
                        "Re-locked '${origNode.displayLabel}' shifted ${lock.shiftedPx}px -> (${lock.liveNode.boundsPx.centerX},${lock.liveNode.boundsPx.centerY})"
                    )
                    // Update Sky Mascot Cursor immediately so visual glide matches exact live lock-on point!
                    SkydiveApp.instance.orchestrator.showGlidingAnnotation(
                        AgentAction.TapNormalized(
                            xNorm = lock.liveNode.boundsNorm.centerX,
                            yNorm = lock.liveNode.boundsNorm.centerY,
                            label = "Kunci \"${lock.liveNode.displayLabel}\""
                        ),
                        liveSnap
                    )
                }
                lock.liveNode
            }
            is LiveTargetLockOn.LockResult.MovedOffScreen -> {
                Log.w("SkydiveLockOn", "ABORTED stale tap: '${lock.label}' moved off-screen before touch!")
                null
            }
        }
    }

    private suspend fun performSwipe(
        direction: SwipeDirection,
        w: Int,
        h: Int,
        distanceFraction: Float = 0.50f,
        pane: String = "full",
        activePackage: String = ""
    ): Boolean = withOverlayTouchPassThrough {
        withContext(Dispatchers.Main) {
            val frac = distanceFraction.coerceIn(0.22f, 0.78f)
            val normPane = pane.lowercase().trim()
            val halfSpanV = (h * frac) / 2f
            val paneWidth = if (normPane == "left" || normPane == "right") w * 0.48f else w.toFloat()
            val halfSpanH = (paneWidth * (frac * 1.15f).coerceIn(0.28f, 0.80f)) / 2f
            val cx = when (normPane) {
                "left" -> w * 0.25f
                "right" -> w * 0.75f
                else -> w * 0.50f
            }
            val minX = when (normPane) {
                "left" -> w * 0.05f
                "right" -> w * 0.54f
                else -> w * 0.10f
            }
            val maxX = when (normPane) {
                "left" -> w * 0.46f
                "right" -> w * 0.95f
                else -> w * 0.90f
            }
            val cy = h * 0.52f
            val (sx, sy, ex, ey) = when (direction) {
                SwipeDirection.DOWN -> listOf(cx, (cy + halfSpanV).coerceAtMost(h * 0.86f), cx, (cy - halfSpanV).coerceAtLeast(h * 0.16f))
                SwipeDirection.UP -> listOf(cx, (cy - halfSpanV).coerceAtLeast(h * 0.16f), cx, (cy + halfSpanV).coerceAtMost(h * 0.86f))
                SwipeDirection.LEFT -> listOf((cx + halfSpanH).coerceAtMost(maxX), cy, (cx - halfSpanH).coerceAtLeast(minX), cy)
                SwipeDirection.RIGHT -> listOf((cx - halfSpanH).coerceAtLeast(minX), cy, (cx + halfSpanH).coerceAtMost(maxX), cy)
            }
            val dragPath = Path().apply {
                moveTo(sx, sy)
                lineTo(ex, ey)
            }
            val dragDuration = (210L + (frac * 150f).toLong()).coerceIn(210L, 380L)

            // Context-aware Zero-Inertia Precision Brake:
            // - Horizontal swipes (Stories, Carousels, Gallery, Home pages) & full-screen vertical video pagers
            //   (TikTok / large full-page Reels/Shorts flicks) need natural fling momentum (NO 80ms brake!).
            // - Standard vertical list scrolling (WhatsApp, Shopee, Tokopedia, Settings, Feed) uses the 80ms brake
            //   so items stop dead on screen with 0 inertial overshoot!
            val pkgLower = activePackage.lowercase()
            val isFullScreenVideoPager = pkgLower.contains("tiktok") ||
                pkgLower.contains("ugc.trill") ||
                pkgLower.contains("musically")
            val useBrake = (direction == SwipeDirection.UP || direction == SwipeDirection.DOWN) &&
                !isFullScreenVideoPager &&
                frac < 0.68f

            if (!useBrake) {
                val stroke = GestureDescription.StrokeDescription(dragPath, 0L, dragDuration)
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                val done = CompletableDeferred<Boolean>()
                val dispatched = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            done.complete(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            done.complete(false)
                        }
                    },
                    null
                )
                return@withContext if (!dispatched) false else (withTimeoutOrNull(dragDuration + 1000L) { done.await() } ?: true)
            }

            val holdPath = Path().apply {
                moveTo(ex, ey)
            }
            val dragStroke = GestureDescription.StrokeDescription(dragPath, 0L, dragDuration, true)
            val stage1Gesture = GestureDescription.Builder().addStroke(dragStroke).build()
            val stage1Done = CompletableDeferred<Boolean>()
            val dispatched1 = dispatchGesture(
                stage1Gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        stage1Done.complete(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        stage1Done.complete(false)
                    }
                },
                null
            )
            if (!dispatched1) return@withContext false

            var stage2Completed = false
            try {
                val ok1 = withTimeoutOrNull(dragDuration + 1000L) { stage1Done.await() } ?: false
                if (!ok1) return@withContext false
                val brakeStroke = dragStroke.continueStroke(holdPath, 0L, 80L, false)
                val stage2Gesture = GestureDescription.Builder().addStroke(brakeStroke).build()
                val stage2Done = CompletableDeferred<Boolean>()
                val dispatched2 = dispatchGesture(
                    stage2Gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            stage2Done.complete(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            stage2Done.complete(false)
                        }
                    },
                    null
                )
                stage2Completed = true
                if (!dispatched2) true else (withTimeoutOrNull(900L) { stage2Done.await() } ?: true)
            } finally {
                // Guarantee finger-up even if coroutine is cancelled mid-swipe (prevents stuck touch state!)
                if (!stage2Completed) {
                    withContext(NonCancellable + Dispatchers.Main) {
                        runCatching {
                            val releaseStroke = dragStroke.continueStroke(holdPath, 0L, 16L, false)
                            dispatchGesture(GestureDescription.Builder().addStroke(releaseStroke).build(), null, null)
                        }
                    }
                }
            }
        }
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findNodeAtPoint(node: AccessibilityNodeInfo?, x: Int, y: Int): AccessibilityNodeInfo? {
        if (node == null || !node.isVisibleToUser) return null
        val r = Rect()
        node.getBoundsInScreen(r)
        if (!r.contains(x, y)) return null
        for (i in 0 until node.childCount) {
            val childMatch = findNodeAtPoint(node.getChild(i), x, y)
            if (childMatch != null) return childMatch
        }
        return if (node.isEditable || node.isFocusable) node else null
    }

    private fun launchApp(packageName: String, appName: String): Pair<String, String?> {
        val pm = packageManager
        val direct = if (packageName.isNotBlank()) pm.getLaunchIntentForPackage(packageName) else null
        val intent = direct ?: findInstalledAppByLabel(appName)
        if (intent == null) return "Aplikasi \"$appName\" tidak terpasang" to null
        val resolvedPkg = intent.`package` ?: intent.component?.packageName ?: packageName.ifBlank { null }
        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            "Aplikasi dibuka" to resolvedPkg
        }.getOrElse { err ->
            "Gagal membuka \"$appName\": ${err.message}" to null
        }
    }

    private fun findInstalledAppByLabel(appName: String): Intent? {
        if (appName.isBlank()) return null
        val pm = packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = pm.queryIntentActivities(query, 0)
        val target = appName.lowercase().trim()
        val compactTarget = target.replace(Regex("[^a-z0-9]"), "")
        val targetTokens = target.split(Regex("\\s+")).filter { it.length >= 2 }

        var bestPkg: String? = null
        var bestScore = 0
        for (ri in matches) {
            val label = ri.loadLabel(pm).toString().lowercase().trim()
            val compactLabel = label.replace(Regex("[^a-z0-9]"), "")
            val pkg = ri.activityInfo.packageName.lowercase()
            val score = when {
                label == target || compactLabel == compactTarget -> 100
                label.startsWith(target) || compactLabel.startsWith(compactTarget) -> 85
                targetTokens.isNotEmpty() && targetTokens.all { label.contains(it) } -> 75
                label.contains(target) || (compactTarget.length >= 3 && compactLabel.contains(compactTarget)) -> 65
                compactTarget.length >= 3 && pkg.contains(compactTarget) -> 50
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                bestPkg = ri.activityInfo.packageName
            }
        }
        return bestPkg?.let { pm.getLaunchIntentForPackage(it) }
    }

    private fun launchDeepIntent(action: AgentAction.LaunchDeepIntent): String {
        return runCatching {
            val intent = when (action.intentKind) {
                DeepIntentKind.MAPS_SEARCH -> {
                    val encoded = URLEncoder.encode(action.queryOrUri, "UTF-8")
                    Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).apply {
                        setPackage("com.google.android.apps.maps")
                    }
                }
                DeepIntentKind.MAPS_NAVIGATION -> {
                    val encoded = URLEncoder.encode(action.queryOrUri, "UTF-8")
                    Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded")).apply {
                        setPackage("com.google.android.apps.maps")
                    }
                }
                DeepIntentKind.YOUTUBE_SEARCH -> {
                    val encoded = URLEncoder.encode(action.queryOrUri, "UTF-8")
                    val ytIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://www.youtube.com/results?search_query=$encoded")
                    ).apply { setPackage("com.google.android.youtube") }
                    if (ytIntent.resolveActivity(packageManager) != null) ytIntent
                    else Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded"))
                }
                DeepIntentKind.SPOTIFY_SEARCH -> {
                    val encoded = URLEncoder.encode(action.queryOrUri, "UTF-8")
                    Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$encoded"))
                }
                DeepIntentKind.PLAY_STORE_SEARCH -> {
                    val encoded = URLEncoder.encode(action.queryOrUri, "UTF-8")
                    Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$encoded&c=apps"))
                }
                DeepIntentKind.SHOPEE_SEARCH -> {
                    val encoded = URLEncoder.encode(action.queryOrUri, "UTF-8")
                    val uri = Uri.parse("https://shopee.co.id/search?keyword=$encoded")
                    val appIntent = Intent(Intent.ACTION_VIEW, uri).apply { setPackage("com.shopee.id") }
                    if (appIntent.resolveActivity(packageManager) != null) appIntent
                    else Intent(Intent.ACTION_VIEW, uri)
                }
                DeepIntentKind.TOKOPEDIA_SEARCH -> {
                    val encoded = URLEncoder.encode(action.queryOrUri, "UTF-8")
                    val uri = Uri.parse("https://www.tokopedia.com/search?q=$encoded")
                    val appIntent = Intent(Intent.ACTION_VIEW, uri).apply { setPackage("com.tokopedia.tkpd") }
                    if (appIntent.resolveActivity(packageManager) != null) appIntent
                    else Intent(Intent.ACTION_VIEW, uri)
                }
                DeepIntentKind.WEB_URL -> {
                    val safeUrl = action.queryOrUri.trim()
                    if (!safeUrl.startsWith("https://", ignoreCase = true)) {
                        return "Gagal jalankan intent: hanya URL https:// yang diizinkan"
                    }
                    Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl))
                }
                DeepIntentKind.WEB_SEARCH -> {
                    val encoded = URLEncoder.encode(action.queryOrUri, "UTF-8")
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded"))
                }
                DeepIntentKind.SETTINGS_PAGE -> {
                    val act = action.queryOrUri.trim()
                    if (!act.startsWith("android.settings.") && !act.startsWith("android.provider.Settings")) {
                        return "Gagal jalankan intent: action settings tidak diizinkan"
                    }
                    Intent(act)
                }
                DeepIntentKind.WHATSAPP_CHAT -> {
                    val waUri = action.queryOrUri.trim()
                    if (!waUri.startsWith("https://wa.me/", ignoreCase = true)) {
                        return "Gagal jalankan intent: hanya tautan https://wa.me/ yang diizinkan"
                    }
                    Intent(Intent.ACTION_VIEW, Uri.parse(waUri))
                }
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            "Intent dijalankan"
        }.getOrElse { e -> "Gagal jalankan intent: ${e.message}" }
    }

    companion object {
        private const val BANKING_CHANNEL_ID = "skydive_banking_mode"
        private const val BANKING_NOTIF_ID = 4209

        @Volatile
        var instance: SkydiveAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isOverlayVisible = MutableStateFlow(false)
        val isOverlayVisible: StateFlow<Boolean> = _isOverlayVisible.asStateFlow()

        fun enterBankingMode(): Boolean {
            val svc = instance ?: return false
            svc.enterBankingSafeMode()
            return true
        }

        fun toggleOverlay(): Boolean {
            val svc = instance ?: return false
            return if (_isOverlayVisible.value) {
                svc.orbHiddenForBankingApp = false
                svc.detachOrbOverlay()
                false
            } else {
                svc.orbHiddenForBankingApp = false
                svc.showOrbOverlay()
                true
            }
        }
    }
}
