package com.skydive.fold.core.routing

import android.util.Log
import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.config.AgentConfigStore
import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.config.CloudProvider
import com.skydive.fold.core.config.VisionAttachMode
import com.skydive.fold.core.llm.GeminiClient
import com.skydive.fold.core.llm.LlmClient
import com.skydive.fold.core.llm.LlmResponse
import com.skydive.fold.core.llm.OpenAiCompatibleClient
import com.skydive.fold.core.llm.SystemPrompts
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.memory.TaskRecord
import com.skydive.fold.core.memory.ThreeTierMemoryManager
import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.perception.UiTreePruner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bridge interface implemented by Android services (Accessibility + MediaProjection + Intents).
 */
interface DeviceExecutorBridge {
    suspend fun captureSnapshot(includeScreenshot: Boolean, forceFresh: Boolean = false): ScreenSnapshot
    suspend fun executeAction(action: AgentAction, snapshot: ScreenSnapshot): String
    fun showTapIndicator(xNorm: Int, yNorm: Int)
    fun speakIfEnabled(text: String)
}

/**
 * The 3-Tier Orchestrator:
 *   Layer 0: FastPathEngine (Rp 0, <0.25s)
 *   Layer 1: Optional Local NPU llama.cpp (Sico-GUI-4B, Rp 0)
 *   Layer 2: Cloud Frontier (GPT-6.1 Terra / Gemini 3.8 Flash) + optional UI-TARS Visual Fallback
 */
class AgentOrchestrator(
    private val configStore: AgentConfigStore,
    private val memory: ThreeTierMemoryManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var activeJob: Job? = null
    private var confirmationGate: CompletableDeferred<Boolean>? = null
    private var handoffResumeGate: CompletableDeferred<Boolean>? = null
    @Volatile
    private var localNpuBackoffUntilMs: Long = 0L

    @Volatile
    private var bridge: DeviceExecutorBridge? = null

    private val _uiState = MutableStateFlow(
        AgentUiState(mode = configStore.config.value.defaultMode)
    )
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    fun attachBridge(deviceBridge: DeviceExecutorBridge?) {
        bridge = deviceBridge
    }

    fun setMode(mode: AgentMode) {
        configStore.update { it.copy(defaultMode = mode) }
        _uiState.update { it.copy(mode = mode) }
    }

    fun updateLiveTranscript(text: String, isListening: Boolean) {
        _uiState.update {
            it.copy(
                phase = if (isListening) AgentPhase.LISTENING else if (it.phase == AgentPhase.LISTENING) AgentPhase.IDLE else it.phase,
                liveTranscript = text,
                statusHeadline = if (isListening) "Mendengarkan..." else it.statusHeadline
            )
        }
    }

    fun confirmPendingAction(proceed: Boolean) {
        confirmationGate?.complete(proceed)
        confirmationGate = null
        if (!proceed) {
            stop("Dibatalkan oleh kamu")
        }
    }

    fun resumeFromSecureHandoff() {
        handoffResumeGate?.complete(true)
        handoffResumeGate = null
    }

    fun stop(reason: String = "Dihentikan") {
        confirmationGate?.complete(false)
        confirmationGate = null
        handoffResumeGate?.complete(false)
        handoffResumeGate = null
        activeJob?.cancel()
        activeJob = null
        _uiState.update {
            it.copy(
                phase = AgentPhase.IDLE,
                statusHeadline = reason,
                detailMessage = "",
                pendingConfirmation = null,
                handoffReason = null,
                visualAnnotation = null
            )
        }
    }

    fun clearTransientMessage() {
        _uiState.update { state ->
            if (state.phase == AgentPhase.DONE || state.phase == AgentPhase.IDLE || state.phase == AgentPhase.ERROR) {
                state.copy(
                    phase = AgentPhase.IDLE,
                    statusHeadline = "",
                    detailMessage = "",
                    liveTranscript = "",
                    visualAnnotation = null
                )
            } else {
                state
            }
        }
    }

    fun showGlidingAnnotation(action: AgentAction, snapshot: ScreenSnapshot) {
        when (action) {
            is AgentAction.TapNode -> {
                snapshot.nodes.firstOrNull { it.somId == action.somId }?.let { node ->
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                boundsNorm = node.boundsNorm,
                                tapPointNorm = node.boundsNorm.centerX to node.boundsNorm.centerY,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                }
            }
            is AgentAction.TapNormalized -> {
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = action.xNorm to action.yNorm,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            is AgentAction.LongPressNode -> {
                snapshot.nodes.firstOrNull { it.somId == action.somId }?.let { node ->
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                boundsNorm = node.boundsNorm,
                                tapPointNorm = node.boundsNorm.centerX to node.boundsNorm.centerY,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                }
            }
            is AgentAction.LongPressNormalized -> {
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = action.xNorm to action.yNorm,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            is AgentAction.DoubleTapNode -> {
                snapshot.nodes.firstOrNull { it.somId == action.somId }?.let { node ->
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                boundsNorm = node.boundsNorm,
                                tapPointNorm = node.boundsNorm.centerX to node.boundsNorm.centerY,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                }
            }
            is AgentAction.DoubleTapNormalized -> {
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = action.xNorm to action.yNorm,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            is AgentAction.DragNormalized -> {
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = action.startXNorm to action.startYNorm,
                            swipeEndNorm = action.endXNorm to action.endYNorm,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            is AgentAction.PinchZoom -> {
                val (f1, f2) = action.computeTwoFingerEndpoints()
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = f1.first,
                            swipeEndNorm = f1.second,
                            secondaryStartNorm = f2.first,
                            secondaryEndNorm = f2.second,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            is AgentAction.ActionBatch -> {
                val pts = MultiCursorBatchGuard.extractBatchTargetPoints(action.steps, snapshot)
                if (pts.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                tapPointNorm = pts.first(),
                                multiTargetsNorm = pts,
                                multiActiveIndex = 0,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                }
            }
            is AgentAction.TypeText -> {
                val target = action.somId?.let { id -> snapshot.nodes.firstOrNull { it.somId == id } }
                    ?: snapshot.nodes.firstOrNull { it.isEditable }
                if (target != null) {
                    _uiState.update {
                        it.copy(
                            visualAnnotation = VisualAnnotation(
                                boundsNorm = target.boundsNorm,
                                tapPointNorm = target.boundsNorm.centerX to target.boundsNorm.centerY,
                                caption = action.label,
                                isGuidance = false
                            )
                        )
                    }
                }
            }
            is AgentAction.Swipe -> {
                val (startPt, endPt) = when (action.direction) {
                    SwipeDirection.DOWN -> (500 to 740) to (500 to 280)
                    SwipeDirection.UP -> (500 to 280) to (500 to 740)
                    SwipeDirection.LEFT -> (780 to 500) to (220 to 500)
                    SwipeDirection.RIGHT -> (220 to 500) to (780 to 500)
                }
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            tapPointNorm = startPt,
                            swipeEndNorm = endPt,
                            caption = action.label,
                            isGuidance = false
                        )
                    )
                }
            }
            else -> Unit
        }
    }

    fun showMultiCursorBatchStep(
        allPointsNorm: List<Pair<Int, Int>>,
        activeIndex: Int,
        activePointNorm: Pair<Int, Int>? = allPointsNorm.getOrNull(activeIndex),
        caption: String = ""
    ) {
        val targetPt = activePointNorm ?: allPointsNorm.getOrNull(activeIndex) ?: return
        _uiState.update {
            it.copy(
                visualAnnotation = VisualAnnotation(
                    tapPointNorm = targetPt,
                    multiTargetsNorm = allPointsNorm,
                    multiActiveIndex = activeIndex.coerceIn(0, allPointsNorm.size),
                    caption = caption,
                    isGuidance = false
                )
            )
        }
    }

    fun clearVisualAnnotation() {
        _uiState.update { it.copy(visualAnnotation = null) }
    }

    fun syncExternalPhase(phase: AgentPhase, headline: String, detail: String) {
        _uiState.update {
            it.copy(
                phase = phase,
                statusHeadline = headline,
                detailMessage = detail,
                lastAnswer = if (phase == AgentPhase.DONE && detail.isNotBlank()) detail else it.lastAnswer
            )
        }
    }

    fun injectSteering(note: String) {
        val clean = note.trim()
        if (clean.isEmpty()) return
        val phase = _uiState.value.phase
        if (phase == AgentPhase.THINKING || phase == AgentPhase.ACTING) {
            memory.injectMidTaskSteering(clean)
            _uiState.update {
                it.copy(
                    statusHeadline = "Arahan baru diterima",
                    detailMessage = "Mengarahkan: $clean"
                )
            }
        } else {
            submitCommand(clean)
        }
    }

    fun submitCommand(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isEmpty()) return

        // Instant voice stop command
        val lower = command.lowercase()
        if (lower in setOf("stop", "berhenti", "batal", "cancel", "diam")) {
            com.skydive.fold.SkydiveApp.instance.liveEngine.stopSession("Dihentikan lewat suara")
            stop("Dihentikan lewat suara")
            return
        }

        // If a task is currently running mid-flight and user sends a short steering phrase, steer instead of resetting!
        val currentPhase = _uiState.value.phase
        if ((currentPhase == AgentPhase.THINKING || currentPhase == AgentPhase.ACTING) && activeJob?.isActive == true) {
            injectSteering(command)
            return
        }

        val currentBridge = bridge
        if (currentBridge == null) {
            _uiState.update {
                it.copy(
                    phase = AgentPhase.ERROR,
                    statusHeadline = "Layanan Aksesibilitas belum aktif",
                    detailMessage = "Aktifkan Skydive Fold di Pengaturan Aksesibilitas terlebih dahulu."
                )
            }
            return
        }

        // Strict mutual exclusion: if Gemini Live is running, cleanly stop Live before Classic takes over
        runCatching {
            val live = com.skydive.fold.SkydiveApp.instance.liveEngine
            if (live.state.value.isActive) {
                live.stopSession("Beralih ke eksekusi Classic")
            }
        }

        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                runTaskLoop(command, currentBridge)
            } finally {
                // Seamlessly resume hands-free listening as soon as execution completes
                runCatching { com.skydive.fold.SkydiveApp.instance.voiceController.resumeIfHandsFreeActive() }
            }
        }
    }

    private suspend fun runTaskLoop(command: String, executor: DeviceExecutorBridge) {
        val cfg = configStore.config.value
        val mode = _uiState.value.mode
        val taskStart = System.currentTimeMillis()
        var taskCostUsd = 0.0
        var dominantTier = ExecutionTier.LOCAL_FAST
        var stepsExecuted = 0

        runCatching { com.skydive.fold.SkydiveApp.instance.voiceController.pauseForAgentExecution() }
        memory.startNewTask(command)
        memory.recordConversationTurn("user", command)
        _uiState.update {
            it.copy(
                phase = AgentPhase.THINKING,
                currentGoal = command,
                statusHeadline = "Memahami perintah...",
                detailMessage = command,
                stepNumber = 0,
                maxSteps = cfg.maxStepsPerTask,
                plan = emptyList(),
                visualAnnotation = null,
                pendingConfirmation = null,
                handoffReason = null,
                liveTranscript = ""
            )
        }

        try {
            // =========================================================================
            // LAYER 0: Instant Local Fast-Path (Rp 0, <0.25s) — inspired by @redp314
            // =========================================================================
            if (cfg.enableFastPath) {
                val fastStart = System.currentTimeMillis()
                val fastSnapshot = executor.captureSnapshot(includeScreenshot = false)
                val fastMatch = FastPathEngine.tryMatch(command, fastSnapshot.nodes, mode)
                if (fastMatch != null) {
                    val allowed = guardIfSensitive(fastMatch.action, cfg)
                    if (!allowed) return

                    val rawOutcome = executeAndAnnotate(fastMatch.action, fastSnapshot, executor)
                    val continueAfter = fastMatch.shouldContinueToCloudAfter || rawOutcome.startsWith("CONTINUE_CLOUD:")
                    val cleanOutcome = rawOutcome.removePrefix("CONTINUE_CLOUD:").trim()
                    val elapsed = (System.currentTimeMillis() - fastStart).coerceAtLeast(1L)
                    stepsExecuted = 1
                    memory.recordStep(
                        tier = ExecutionTier.LOCAL_FAST,
                        actionSummary = fastMatch.action.label,
                        outcome = cleanOutcome,
                        latencyMs = elapsed,
                        newFingerprint = fastSnapshot.stateFingerprint
                    )
                    if (!continueAfter) {
                        memory.recordCompletedTask(
                            TaskRecord(
                                goal = command,
                                status = "Selesai (Fast-Path)",
                                dominantTier = ExecutionTier.LOCAL_FAST,
                                stepsCount = 1,
                                totalLatencyMs = elapsed,
                                estimatedCostUsd = 0.0
                            )
                        )
                        val isGuide = fastMatch.action is AgentAction.GuideHighlight
                        if (!isGuide && _uiState.value.visualAnnotation != null) {
                            // Let the gliding mascot finish its brief press ripple, then clear annotation
                            // so VisualAnnotationCanvas does not stay pinned at 120Hz forever!
                            delay(380L)
                        }
                        val isInformativeOutcome = cleanOutcome.isNotBlank() &&
                            cleanOutcome !in setOf("OK", "Aplikasi dibuka", "Intent dijalankan", "Teks terisi")
                        val displayDetail = if (isInformativeOutcome) {
                            cleanOutcome
                        } else {
                            "${fastMatch.action.label} · ${elapsed} ms · Rp 0"
                        }
                        _uiState.update {
                            it.copy(
                                phase = if (isGuide) AgentPhase.GUIDING else AgentPhase.DONE,
                                activeTier = ExecutionTier.LOCAL_FAST,
                                lastLatencyMs = elapsed,
                                stepNumber = 1,
                                localActionsSaved = it.localActionsSaved + 1,
                                statusHeadline = fastMatch.action.label,
                                detailMessage = displayDetail,
                                lastAnswer = if (isInformativeOutcome) cleanOutcome else it.lastAnswer,
                                visualAnnotation = if (isGuide) it.visualAnnotation else null
                            )
                        }
                        executor.speakIfEnabled(if (isInformativeOutcome) cleanOutcome else fastMatch.action.label)
                        return
                    } else {
                        // Hybrid Layer 0 -> Layer 2 handoff (e.g., opened Quick Settings / Wi-Fi panel)
                        _uiState.update {
                            it.copy(
                                activeTier = ExecutionTier.LOCAL_FAST,
                                localActionsSaved = it.localActionsSaved + 1,
                                statusHeadline = fastMatch.action.label,
                                detailMessage = cleanOutcome.ifBlank { fastMatch.action.label }
                            )
                        }
                        delay(650L)
                    }
                }
            }

            // =========================================================================
            // FAST-TRACK B: Pure Knowledge / General Q&A (ZERO screenshot waste!)
            // =========================================================================
            if (isPureKnowledgeQuestion(command)) {
                val cloudFastClient = buildCloudClient(cfg, cfg.cloudProvider, ExecutionTier.CLOUD_FRONTIER, forceLowEffort = true)
                val fallbackFastClient = cfg.secondaryFallbackProvider?.let { fb ->
                    buildCloudClient(cfg, fb, ExecutionTier.CLOUD_FALLBACK, forceLowEffort = true)
                }
                if (cloudFastClient != null || fallbackFastClient != null) {
                    val qaSystem = "You are Skydive Fold, a concise helpful AI assistant. " +
                        "Answer the user's question directly in Bahasa Indonesia (or match their language) in 2-4 crisp sentences. " +
                        "Output strictly valid JSON: {\"action\":\"done\",\"answer\":\"<your concise answer>\"}"
                    val qaResp = try {
                        (cloudFastClient ?: fallbackFastClient)!!.decideNextAction(qaSystem, command, screenshotBase64Jpeg = null)
                    } catch (e: Exception) {
                        if (cloudFastClient != null && fallbackFastClient != null) {
                            fallbackFastClient.decideNextAction(qaSystem, command, screenshotBase64Jpeg = null)
                        } else throw e
                    }
                    val answer = qaResp.payload.answer?.takeIf { it.isNotBlank() } ?: qaResp.rawText.take(360)
                    val totalMs = System.currentTimeMillis() - taskStart
                    memory.recordCompletedTask(
                        TaskRecord(
                            goal = command,
                            status = "Q&A Langsung",
                            dominantTier = qaResp.tier,
                            stepsCount = 1,
                            totalLatencyMs = totalMs,
                            estimatedCostUsd = qaResp.estimatedCostUsd
                        )
                    )
                    Log.d("SkydiveAgent", "Pure Q&A answered in ${totalMs}ms without screenshot!")
                    _uiState.update {
                        it.copy(
                            phase = AgentPhase.DONE,
                            activeTier = qaResp.tier,
                            lastLatencyMs = totalMs,
                            stepNumber = 1,
                            cloudCallsMade = it.cloudCallsMade + 1,
                            sessionCostUsd = it.sessionCostUsd + qaResp.estimatedCostUsd,
                            statusHeadline = "Jawaban",
                            detailMessage = answer,
                            lastAnswer = answer,
                            visualAnnotation = null
                        )
                    }
                    executor.speakIfEnabled(answer)
                    return
                }
            }

            // =========================================================================
            // LAYER 1 (Local NPU) & LAYER 2 (Cloud Frontier + Auto-Fallback) Multi-Step Loop
            // =========================================================================
            val cloudClient = buildCloudClient(cfg, cfg.cloudProvider, ExecutionTier.CLOUD_FRONTIER, effortOverride = if (cfg.glmReasoningEffort == "auto") "low" else null)
            val cloudHighClient = when {
                cfg.cloudProvider == CloudProvider.ZAI_GLM && cfg.glmReasoningEffort == "auto" ->
                    buildCloudClient(cfg, CloudProvider.ZAI_GLM, ExecutionTier.CLOUD_FRONTIER, effortOverride = "high")
                cfg.cloudProvider == CloudProvider.GEMINI ->
                    buildCloudClient(cfg, CloudProvider.GEMINI, ExecutionTier.CLOUD_FRONTIER, deepThinking = true)
                else -> cloudClient
            }
            val fallbackCloudClient = cfg.secondaryFallbackProvider?.let { fbProvider ->
                buildCloudClient(cfg, fbProvider, ExecutionTier.CLOUD_FALLBACK, effortOverride = if (cfg.glmReasoningEffort == "auto") "low" else null)
            }
            val fallbackHighClient = when (val fb = cfg.secondaryFallbackProvider) {
                CloudProvider.ZAI_GLM -> if (cfg.glmReasoningEffort == "auto") {
                    buildCloudClient(cfg, CloudProvider.ZAI_GLM, ExecutionTier.CLOUD_FALLBACK, effortOverride = "high")
                } else fallbackCloudClient
                CloudProvider.GEMINI -> buildCloudClient(cfg, CloudProvider.GEMINI, ExecutionTier.CLOUD_FALLBACK, deepThinking = true)
                else -> fallbackCloudClient
            }
            val localNpuClient = if (cfg.enableLocalNpu && System.currentTimeMillis() >= localNpuBackoffUntilMs) {
                OpenAiCompatibleClient(
                    baseUrl = cfg.localNpuBaseUrl,
                    apiKey = "",
                    modelId = cfg.localNpuModel,
                    tier = ExecutionTier.LOCAL_NPU,
                    isLocal = true
                )
            } else {
                null
            }

            if (localNpuClient == null && cloudClient == null && fallbackCloudClient == null) {
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.ERROR,
                        statusHeadline = "API Key Cloud / NPU belum diatur",
                        detailMessage = "Perintah kompleks butuh API Key (Gemini / Z.ai GLM-5.4 / OpenAI) atau Server NPU Lokal di tab Setelan."
                    )
                }
                return
            }

            val systemPrompt = SystemPrompts.buildMainSystemPrompt(mode, cfg.speechLanguage)
            var prevNodeCount = 0
            var lastActionOpenedScreen = true

            for (step in 1..cfg.maxStepsPerTask) {
                stepsExecuted = step
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.THINKING,
                        stepNumber = step,
                        statusHeadline = "Menganalisis layar (Langkah $step)..."
                    )
                }

                val needScreenshot = when (cfg.visionAttachMode) {
                    VisionAttachMode.ALWAYS -> true
                    VisionAttachMode.TEXT_ONLY -> false
                    // True Smart Hybrid: attach JPEG on step 1, when stuck, after app/panel launch,
                    // or on sparse canvas screens (<8 nodes); save tokens on crisp native sequential steps!
                    VisionAttachMode.SMART -> step == 1 ||
                        memory.working.value.unchangedStateStreak >= 1 ||
                        lastActionOpenedScreen ||
                        prevNodeCount < 8
                }
                var snapshot = executor.captureSnapshot(includeScreenshot = needScreenshot, forceFresh = step > 1)
                prevNodeCount = snapshot.nodes.size

                // Detect FLAG_SECURE black screen immediately
                if (snapshot.isFlagSecureDetected) {
                    val resumed = pauseForSecureHandoff("Layar sensitif (FLAG_SECURE) terdeteksi. Selesaikan manual lalu ketuk Lanjut.")
                    if (!resumed) return
                    continue
                }

                val userPrompt = buildString {
                    appendLine(memory.buildMemoryContextPrompt(snapshot.packageName))
                    if (snapshot.installedAppsHint.isNotBlank() &&
                        (step == 1 || snapshot.packageName.contains("launcher") || snapshot.packageName == com.skydive.fold.BuildConfig.APPLICATION_ID)
                    ) {
                        appendLine()
                        appendLine("### Installed Apps on This Phone")
                        appendLine(snapshot.installedAppsHint)
                    }
                    appendLine()
                    appendLine("### Current Screen Observation")
                    appendLine(UiTreePruner.formatCompactPrompt(snapshot))
                }

                // Choose tier: try Local NPU first if enabled & Cloud is disabled or streak == 0;
                // escalate automatically to Cloud Frontier (with Auto-Fallback e.g. Gemini -> GLM-5.4)!
                val llmResp: LlmResponse = selectAndCallModel(
                    cfg = cfg,
                    localClient = localNpuClient,
                    cloudClient = cloudClient,
                    cloudHighClient = cloudHighClient,
                    fallbackCloudClient = fallbackCloudClient,
                    fallbackHighClient = fallbackHighClient,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    snapshot = snapshot
                )

                taskCostUsd += llmResp.estimatedCostUsd
                dominantTier = llmResp.tier

                val payload = llmResp.payload
                payload.plan?.takeIf { it.isNotEmpty() }?.let { memory.updatePlan(it) }
                payload.remember_fact?.let { rf ->
                    if (ThreeTierMemoryManager.isSafeMemoryWrite(rf.key, rf.value)) {
                        memory.saveUserFact(rf.key, rf.value)
                    } else {
                        Log.w("SkydiveAgent", "Blocked suspicious remember_fact write: '${rf.key.take(40)}'")
                    }
                }
                payload.learn_playbook?.takeIf { it.isNotBlank() && snapshot.packageName.isNotBlank() }?.let { tip ->
                    if (ThreeTierMemoryManager.isSafeMemoryWrite(snapshot.packageName, tip)) {
                        memory.saveAppPlaybook(snapshot.packageName, snapshot.packageName.substringAfterLast('.'), tip)
                    } else {
                        Log.w("SkydiveAgent", "Blocked suspicious learn_playbook write for ${snapshot.packageName}")
                    }
                }

                val action = mapPayloadToAction(payload, snapshot)
                val xyHint = if (payload.x != null && payload.y != null) " xy=(${payload.x},${payload.y})" else ""
                Log.d(
                    "SkydiveAgent",
                    "Step $step [${llmResp.tier.badge} ${llmResp.latencyMs}ms] pkg=${snapshot.packageName} " +
                        "action=${payload.action} som=${payload.som_id}$xyHint thought=${payload.thought}"
                )

                _uiState.update {
                    it.copy(
                        activeTier = llmResp.tier,
                        lastLatencyMs = llmResp.latencyMs,
                        plan = memory.working.value.plan,
                        sessionCostUsd = it.sessionCostUsd + llmResp.estimatedCostUsd,
                        cloudCallsMade = if (llmResp.tier != ExecutionTier.LOCAL_NPU) it.cloudCallsMade + 1 else it.cloudCallsMade,
                        localActionsSaved = if (llmResp.tier == ExecutionTier.LOCAL_NPU) it.localActionsSaved + 1 else it.localActionsSaved,
                        detailMessage = payload.thought.ifBlank { action.label }
                    )
                }

                when (action) {
                    is AgentAction.Done -> {
                        val totalMs = System.currentTimeMillis() - taskStart
                        memory.recordCompletedTask(
                            TaskRecord(
                                goal = command,
                                status = "Selesai",
                                dominantTier = dominantTier,
                                stepsCount = stepsExecuted,
                                totalLatencyMs = totalMs,
                                estimatedCostUsd = taskCostUsd
                            )
                        )
                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.DONE,
                                statusHeadline = "Selesai",
                                detailMessage = action.answer,
                                lastAnswer = action.answer,
                                visualAnnotation = null
                            )
                        }
                        memory.recordConversationTurn("assistant", action.answer)
                        executor.speakIfEnabled(action.answer)
                        return
                    }

                    is AgentAction.RequestSecureHandoff -> {
                        val resumed = pauseForSecureHandoff(action.reason)
                        if (!resumed) return
                        continue
                    }

                    is AgentAction.GuideHighlight -> {
                        executeAndAnnotate(action, snapshot, executor)
                        val totalMs = System.currentTimeMillis() - taskStart
                        memory.recordCompletedTask(
                            TaskRecord(
                                goal = command,
                                status = "Panduan",
                                dominantTier = dominantTier,
                                stepsCount = stepsExecuted,
                                totalLatencyMs = totalMs,
                                estimatedCostUsd = taskCostUsd
                            )
                        )
                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.GUIDING,
                                statusHeadline = "Panduan Visual",
                                detailMessage = action.instruction
                            )
                        }
                        executor.speakIfEnabled(action.instruction)
                        return
                    }

                    else -> {
                        val allowed = guardIfSensitive(action, cfg)
                        if (!allowed) return
                        val effectiveAction = if (action is AgentAction.ActionBatch && action.isSensitive) {
                            action.copy(preConfirmed = true)
                        } else {
                            action
                        }

                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.ACTING,
                                statusHeadline = effectiveAction.label
                            )
                        }

                        val rawStepOutcome = executeAndAnnotate(effectiveAction, snapshot, executor)
                        val outcome = rawStepOutcome.removePrefix("CONTINUE_CLOUD:").trim()
                        lastActionOpenedScreen = effectiveAction is AgentAction.OpenApp ||
                            effectiveAction is AgentAction.LaunchDeepIntent ||
                            effectiveAction is AgentAction.DeviceControl ||
                            effectiveAction is AgentAction.SystemKey ||
                            effectiveAction is AgentAction.ActionBatch
                        Log.d("SkydiveAgent", "Step $step executed -> $outcome")
                        // OpenApp already waits smartly via waitForAppInForeground(); shorter settle here!
                        delay(
                            when (effectiveAction) {
                                is AgentAction.OpenApp -> 250L
                                is AgentAction.PinchZoom -> 380L
                                is AgentAction.ActionBatch -> 450L
                                is AgentAction.TypeText -> if (effectiveAction.submit) 1250L else 550L
                                is AgentAction.DeviceControl -> when (effectiveAction.kind) {
                                    DeviceControlKind.OPEN_WIFI_PANEL,
                                    DeviceControlKind.OPEN_VOLUME_PANEL,
                                    DeviceControlKind.OPEN_NFC_PANEL,
                                    DeviceControlKind.OPEN_BLUETOOTH_SETTINGS,
                                    DeviceControlKind.QUICK_SETTINGS,
                                    DeviceControlKind.BRIGHTNESS_UP,
                                    DeviceControlKind.BRIGHTNESS_DOWN,
                                    DeviceControlKind.BRIGHTNESS_SET -> 650L
                                    else -> 300L
                                }
                                else -> 750L
                            }
                        )

                        val afterSnapshot = executor.captureSnapshot(includeScreenshot = false)
                        val stepFingerprint = if (action is AgentAction.DeviceControl) {
                            "${afterSnapshot.stateFingerprint}|ctrl:$step:$outcome"
                        } else {
                            afterSnapshot.stateFingerprint
                        }
                        memory.recordStep(
                            tier = llmResp.tier,
                            actionSummary = action.label,
                            outcome = outcome,
                            latencyMs = llmResp.latencyMs,
                            newFingerprint = stepFingerprint
                        )
                    }
                }
            }

            // Reached max steps cleanly
            val totalMs = System.currentTimeMillis() - taskStart
            memory.recordCompletedTask(
                TaskRecord(
                    goal = command,
                    status = "Batas langkah",
                    dominantTier = dominantTier,
                    stepsCount = stepsExecuted,
                    totalLatencyMs = totalMs,
                    estimatedCostUsd = taskCostUsd
                )
            )
            _uiState.update {
                it.copy(
                    phase = AgentPhase.DONE,
                    statusHeadline = "Mencapai batas ${cfg.maxStepsPerTask} langkah",
                    detailMessage = "Ketuk Lanjutkan atau beri instruksi tambahan jika masih perlu diteruskan.",
                    visualAnnotation = null
                )
            }
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(visualAnnotation = null) }
            throw ce
        } catch (e: Exception) {
            Log.e("SkydiveAgent", "Task loop failed: ${e.message}", e)
            _uiState.update {
                it.copy(
                    phase = AgentPhase.ERROR,
                    statusHeadline = "Terjadi kendala",
                    detailMessage = e.message?.take(180) ?: "Gagal memproses perintah.",
                    visualAnnotation = null
                )
            }
        } finally {
            // Never leave non-Guidance visualAnnotation dangling after a task ends
            _uiState.update { cur ->
                if (cur.phase != AgentPhase.GUIDING && cur.visualAnnotation != null) {
                    cur.copy(visualAnnotation = null)
                } else {
                    cur
                }
            }
        }
    }

    private suspend inline fun <T> runSuspendCatching(block: suspend () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun selectAndCallModel(
        cfg: AgentConfig,
        localClient: OpenAiCompatibleClient?,
        cloudClient: LlmClient?,
        cloudHighClient: LlmClient?,
        fallbackCloudClient: LlmClient?,
        fallbackHighClient: LlmClient?,
        systemPrompt: String,
        userPrompt: String,
        snapshot: ScreenSnapshot
    ): LlmResponse {
        val stuck = memory.working.value.unchangedStateStreak >= 2

        // Optional UI-TARS 1.5 visual specialist fallback when canvas is empty or stuck
        if (cfg.enableUiTarsFallback &&
            cfg.openRouterApiKey.isNotBlank() &&
            (snapshot.nodes.isEmpty() || stuck) &&
            !snapshot.screenshotBase64Jpeg.isNullOrBlank()
        ) {
            val uiTarsClient = OpenAiCompatibleClient(
                baseUrl = CloudProvider.OPENROUTER.defaultBaseUrl,
                apiKey = cfg.openRouterApiKey.trim(),
                modelId = cfg.uiTarsModel,
                tier = ExecutionTier.CLOUD_VISUAL_FALLBACK,
                isLocal = false
            )
            val uiTarsAttempt = runSuspendCatching {
                uiTarsClient.decideNextAction(
                    systemPrompt = SystemPrompts.visualGroundingPrompt,
                    userPrompt = "Goal: ${memory.working.value.goal}\nFind the right UI element to tap on this screen.",
                    screenshotBase64Jpeg = snapshot.screenshotBase64Jpeg
                )
            }
            if (uiTarsAttempt.isSuccess) return uiTarsAttempt.getOrThrow()
        }

        // Layer 1: Try Local NPU (Sico-GUI-4B) when enabled, healthy, and not stuck
        if (localClient != null &&
            System.currentTimeMillis() >= localNpuBackoffUntilMs &&
            (!cfg.enableCloudBrain || (!stuck && snapshot.nodes.isNotEmpty()))
        ) {
            val localAttempt = runSuspendCatching {
                localClient.decideNextAction(systemPrompt, userPrompt, snapshot.screenshotBase64Jpeg)
            }
            if (localAttempt.isSuccess) return localAttempt.getOrThrow()
            // Back off unreachable localhost NPU for 2 minutes so subsequent steps stay fast!
            localNpuBackoffUntilMs = System.currentTimeMillis() + 120_000L
            if (cloudClient == null && fallbackCloudClient == null) throw localAttempt.exceptionOrNull()!!
        }

        // Dynamic adaptive reasoning client: escalates Gemini (deepThinking=true) and GLM-5.4 ("high") whenever stuck!
        val escalateReasoning = memory.working.value.unchangedStateStreak >= 1
        val activePrimary = if (escalateReasoning) (cloudHighClient ?: cloudClient) else cloudClient
        val activeFallback = if (escalateReasoning) (fallbackHighClient ?: fallbackCloudClient) else fallbackCloudClient

        // Layer 2: Primary Cloud Frontier Brain with Automatic Failover (e.g. Gemini <-> Z.ai GLM-5.4)
        if (activePrimary != null) {
            val primaryAttempt = runSuspendCatching {
                activePrimary.decideNextAction(systemPrompt, userPrompt, snapshot.screenshotBase64Jpeg)
            }
            if (primaryAttempt.isSuccess) return primaryAttempt.getOrThrow()

            if (activeFallback != null) {
                val fbName = cfg.secondaryFallbackProvider?.displayName ?: "Cadangan"
                _uiState.update {
                    it.copy(
                        statusHeadline = "Auto-fallback ke $fbName...",
                        detailMessage = "Provider utama sedang sibuk/limit, otomatis beralih ke $fbName."
                    )
                }
                return activeFallback.decideNextAction(systemPrompt, userPrompt, snapshot.screenshotBase64Jpeg)
            }
            throw primaryAttempt.exceptionOrNull()!!
        }

        return activeFallback!!.decideNextAction(systemPrompt, userPrompt, snapshot.screenshotBase64Jpeg)
    }

    private suspend fun guardIfSensitive(action: AgentAction, cfg: AgentConfig): Boolean {
        if (!cfg.confirmSensitiveActions || !action.isSensitive) return true

        val deferred = CompletableDeferred<Boolean>()
        confirmationGate = deferred

        val totalSec = cfg.confirmCountdownSeconds.coerceIn(2, 8)
        for (sec in totalSec downTo 1) {
            if (deferred.isCompleted) break
            _uiState.update {
                it.copy(
                    phase = AgentPhase.AWAITING_CONFIRMATION,
                    statusHeadline = "Konfirmasi Aksi Sensitif",
                    detailMessage = action.label,
                    pendingConfirmation = PendingConfirmation(
                        action = action,
                        description = action.label,
                        secondsRemaining = sec
                    )
                )
            }
            // Instant wakeup on user tap (0ms instead of waiting out full 1000ms delay!)
            val tapped = withTimeoutOrNull(1000L) { deferred.await() }
            if (tapped != null) {
                _uiState.update { it.copy(pendingConfirmation = null) }
                return tapped
            }
        }

        // Show 0 ("Menunggu konfirmasi") cleanly instead of freezing at (1s)
        _uiState.update {
            it.copy(
                pendingConfirmation = PendingConfirmation(
                    action = action,
                    description = action.label,
                    secondsRemaining = 0
                )
            )
        }
        val proceed = deferred.await()
        _uiState.update { it.copy(pendingConfirmation = null) }
        return proceed
    }

    private suspend fun pauseForSecureHandoff(reason: String): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        handoffResumeGate = deferred
        _uiState.update {
            it.copy(
                phase = AgentPhase.SECURE_HANDOFF,
                statusHeadline = "Layar Keamanan (Manual)",
                detailMessage = reason,
                handoffReason = reason,
                visualAnnotation = null
            )
        }
        val resumed = deferred.await()
        _uiState.update { it.copy(handoffReason = null) }
        return resumed
    }

    private suspend fun executeAndAnnotate(
        action: AgentAction,
        snapshot: ScreenSnapshot,
        executor: DeviceExecutorBridge
    ): String {
        val glideEnabled = configStore.config.value.enableGlidingCursor
        when (action) {
            is AgentAction.TapNode,
            is AgentAction.TapNormalized,
            is AgentAction.LongPressNode,
            is AgentAction.LongPressNormalized,
            is AgentAction.DoubleTapNode,
            is AgentAction.DoubleTapNormalized,
            is AgentAction.DragNormalized,
            is AgentAction.PinchZoom,
            is AgentAction.ActionBatch,
            is AgentAction.TypeText,
            is AgentAction.Swipe -> {
                showGlidingAnnotation(action, snapshot)
                if (glideEnabled && (action is AgentAction.TapNode || action is AgentAction.TapNormalized ||
                        action is AgentAction.LongPressNode || action is AgentAction.LongPressNormalized)
                ) {
                    delay(240L)
                } else if (glideEnabled && action is AgentAction.ActionBatch) {
                    delay(140L)
                }
            }
            is AgentAction.GuideHighlight -> {
                val bounds = action.boundsNorm ?: action.somId?.let { id ->
                    snapshot.nodes.firstOrNull { it.somId == id }?.boundsNorm
                }
                _uiState.update {
                    it.copy(
                        visualAnnotation = VisualAnnotation(
                            boundsNorm = bounds,
                            tapPointNorm = bounds?.let { it.centerX to it.centerY },
                            caption = action.instruction,
                            isGuidance = true
                        )
                    )
                }
                return "Ditampilkan panduan visual"
            }
            else -> Unit
        }
        return executor.executeAction(action, snapshot)
    }

    private fun mapPayloadToAction(payload: LlmActionPayload, snapshot: ScreenSnapshot): AgentAction {
        val sensitive = payload.sensitive == true
        return when (payload.action.lowercase().trim()) {
            "tap" -> {
                val id = payload.som_id
                val node = id?.let { target -> snapshot.nodes.firstOrNull { it.somId == target } }
                if (node != null) {
                    AgentAction.TapNode(
                        somId = node.somId,
                        label = "Ketuk \"${node.displayLabel}\"",
                        isSensitive = sensitive || FastPathEngine.isSensitiveLabel(node.displayLabel, node.viewId, payload.thought)
                    )
                } else if (payload.x != null && payload.y != null) {
                    AgentAction.TapNormalized(
                        xNorm = payload.x,
                        yNorm = payload.y,
                        label = payload.instruction ?: "Ketuk layar",
                        isSensitive = sensitive
                    )
                } else {
                    AgentAction.Wait(600L, "Menyesuaikan tampilan...")
                }
            }
            "tap_xy" -> AgentAction.TapNormalized(
                xNorm = (payload.x ?: 500).coerceIn(0, 1000),
                yNorm = (payload.y ?: 500).coerceIn(0, 1000),
                label = payload.instruction ?: "Ketuk koordinat (${payload.x},${payload.y})",
                isSensitive = sensitive
            )
            "long_press" -> {
                val id = payload.som_id
                val node = id?.let { target -> snapshot.nodes.firstOrNull { it.somId == target } }
                val dur = (payload.duration_ms ?: 750).coerceIn(450, 2200).toLong()
                if (node != null) {
                    AgentAction.LongPressNode(
                        somId = node.somId,
                        durationMs = dur,
                        label = "Tekan lama \"${node.displayLabel}\"",
                        isSensitive = sensitive || FastPathEngine.isSensitiveLabel(node.displayLabel, node.viewId, payload.thought)
                    )
                } else {
                    AgentAction.LongPressNormalized(
                        xNorm = (payload.x ?: 500).coerceIn(0, 1000),
                        yNorm = (payload.y ?: 500).coerceIn(0, 1000),
                        durationMs = dur,
                        label = payload.instruction ?: "Tekan lama layar",
                        isSensitive = sensitive
                    )
                }
            }
            "long_press_xy" -> AgentAction.LongPressNormalized(
                xNorm = (payload.x ?: 500).coerceIn(0, 1000),
                yNorm = (payload.y ?: 500).coerceIn(0, 1000),
                durationMs = (payload.duration_ms ?: 750).coerceIn(450, 2200).toLong(),
                label = payload.instruction ?: "Tekan lama (${payload.x},${payload.y})",
                isSensitive = sensitive
            )
            "double_tap" -> {
                val id = payload.som_id
                val node = id?.let { target -> snapshot.nodes.firstOrNull { it.somId == target } }
                if (node != null) {
                    AgentAction.DoubleTapNode(node.somId, "Ketuk ganda \"${node.displayLabel}\"")
                } else {
                    AgentAction.DoubleTapNormalized(
                        xNorm = (payload.x ?: 500).coerceIn(0, 1000),
                        yNorm = (payload.y ?: 500).coerceIn(0, 1000),
                        label = payload.instruction ?: "Ketuk ganda"
                    )
                }
            }
            "drag_xy" -> AgentAction.DragNormalized(
                startXNorm = (payload.x ?: 500).coerceIn(0, 1000),
                startYNorm = (payload.y ?: 500).coerceIn(0, 1000),
                endXNorm = (payload.x2 ?: 500).coerceIn(0, 1000),
                endYNorm = (payload.y2 ?: 500).coerceIn(0, 1000),
                durationMs = (payload.duration_ms ?: 450).coerceIn(180, 1800).toLong(),
                label = payload.instruction ?: "Seret (${payload.x},${payload.y})->(${payload.x2},${payload.y2})"
            )
            "pinch_zoom" -> {
                val zoomIn = payload.zoom_in ?: !(payload.direction?.lowercase()?.trim() in setOf("out", "zoom_out", "perkecil"))
                AgentAction.PinchZoom(
                    centerXNorm = (payload.x ?: 500).coerceIn(180, 820),
                    centerYNorm = (payload.y ?: 500).coerceIn(180, 820),
                    zoomIn = zoomIn,
                    spreadNorm = (payload.spread ?: 220).coerceIn(100, 360),
                    durationMs = (payload.duration_ms ?: 420).coerceIn(220, 1400).toLong(),
                    label = payload.instruction ?: if (zoomIn) "Zoom in (2 kursor)" else "Zoom out (2 kursor)"
                )
            }
            "action_batch", "run_action_batch" -> {
                val mapped = MultiCursorBatchGuard.mapSubStepsToActions(payload.steps.orEmpty(), snapshot)
                if (mapped.isNotEmpty()) {
                    AgentAction.ActionBatch(
                        steps = mapped,
                        allowAppChange = false,
                        label = payload.instruction ?: "Multi-Kursor (${mapped.size} aksi)"
                    )
                } else {
                    AgentAction.Wait(450L, "Langkah batch kosong")
                }
            }
            "deep_action" -> {
                val q = (payload.query ?: payload.text).orEmpty().trim()
                if (q.isBlank()) return AgentAction.Wait(350L, "Query deep_action kosong")
                val kind = when (payload.intent_kind?.lowercase()?.trim()) {
                    "youtube_search" -> DeepIntentKind.YOUTUBE_SEARCH
                    "spotify_search" -> DeepIntentKind.SPOTIFY_SEARCH
                    "maps_navigate" -> DeepIntentKind.MAPS_NAVIGATION
                    "maps_search" -> DeepIntentKind.MAPS_SEARCH
                    "play_store_search" -> DeepIntentKind.PLAY_STORE_SEARCH
                    "shopee_search" -> DeepIntentKind.SHOPEE_SEARCH
                    "tokopedia_search" -> DeepIntentKind.TOKOPEDIA_SEARCH
                    "open_url" -> DeepIntentKind.WEB_URL
                    "whatsapp_chat" -> DeepIntentKind.WHATSAPP_CHAT
                    else -> DeepIntentKind.WEB_SEARCH
                }
                val safeUri = when (kind) {
                    DeepIntentKind.WEB_URL -> {
                        val cleaned = q.removePrefix("http://")
                        val candidate = if (cleaned.startsWith("https://", ignoreCase = true)) cleaned else "https://$cleaned"
                        if (Regex("^https://[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(/.*)?$").matches(candidate)) candidate
                        else return AgentAction.Wait(350L, "URL tidak valid ditolak keamanan")
                    }
                    DeepIntentKind.WHATSAPP_CHAT -> {
                        if (q.startsWith("https://wa.me/", ignoreCase = true)) q
                        else {
                            val digits = q.filter { it.isDigit() }.let { d ->
                                if (d.startsWith("0")) "62" + d.drop(1) else d
                            }
                            if (digits.length >= 8) "https://wa.me/$digits"
                            else return AgentAction.Wait(350L, "Nomor WhatsApp tidak valid")
                        }
                    }
                    else -> q
                }
                AgentAction.LaunchDeepIntent(kind, safeUri, payload.instruction ?: "Aksi cepat: $q")
            }
            "type" -> AgentAction.TypeText(
                somId = payload.som_id,
                text = payload.text.orEmpty(),
                submit = payload.submit == true,
                append = payload.append == true,
                clearOnly = payload.clear_only == true,
                label = if (payload.clear_only == true) "Hapus isi kolom" else "Ketik \"${payload.text.orEmpty().take(32)}\"",
                isSensitive = sensitive
            )
            "swipe" -> {
                val dir = when (payload.direction?.lowercase()) {
                    "up" -> SwipeDirection.UP
                    "left" -> SwipeDirection.LEFT
                    "right" -> SwipeDirection.RIGHT
                    else -> SwipeDirection.DOWN
                }
                val distFrac = when (payload.amount?.lowercase()?.trim()) {
                    "short", "small", "sedikit" -> 0.28f
                    "long", "far", "jauh" -> 0.72f
                    else -> 0.50f
                }
                val rep = (payload.repeat ?: 1).coerceIn(1, 4)
                val pane = payload.pane?.lowercase()?.trim()?.takeIf { it in setOf("left", "right", "full") } ?: "full"
                AgentAction.Swipe(dir, "Geser ${dir.name.lowercase()}", distanceFraction = distFrac, repeat = rep, pane = pane)
            }
            "key" -> {
                val key = when (payload.key?.lowercase()) {
                    "home" -> SystemKeyAction.HOME
                    "recents" -> SystemKeyAction.RECENTS
                    "notifications" -> SystemKeyAction.NOTIFICATIONS
                    "quick_settings" -> SystemKeyAction.QUICK_SETTINGS
                    else -> SystemKeyAction.BACK
                }
                AgentAction.SystemKey(key, "Tombol ${key.name.lowercase()}")
            }
            "device_control" -> mapDeviceControlPayload(payload, sensitive)
            "open_app" -> {
                val pkg = payload.package_name?.takeIf { it.isNotBlank() }
                    ?: FastPathEngine.knownApps[payload.app_name?.lowercase().orEmpty()]?.first
                    ?: ""
                AgentAction.OpenApp(
                    packageName = pkg,
                    appName = payload.app_name ?: pkg.substringAfterLast('.'),
                    label = "Buka ${payload.app_name ?: pkg}"
                )
            }
            "guide" -> {
                val bounds = payload.som_id?.let { id ->
                    snapshot.nodes.firstOrNull { it.somId == id }?.boundsNorm
                } ?: if (payload.x != null && payload.y != null) {
                    NodeRect(
                        (payload.x - 45).coerceAtLeast(0),
                        (payload.y - 25).coerceAtLeast(0),
                        (payload.x + 45).coerceAtMost(1000),
                        (payload.y + 25).coerceAtMost(1000)
                    )
                } else null
                AgentAction.GuideHighlight(
                    somId = payload.som_id,
                    boundsNorm = bounds,
                    instruction = payload.instruction ?: payload.answer ?: "Ketuk area yang disorot"
                )
            }
            "wait" -> AgentAction.Wait(1100L, payload.instruction ?: "Menunggu...")
            "handoff" -> AgentAction.RequestSecureHandoff(
                reason = payload.instruction ?: "Diperlukan konfirmasi manual pada layar keamanan."
            )
            "error" -> AgentAction.Wait(700L, payload.answer ?: "Mencoba ulang analisis layar...")
            "ask_user" -> AgentAction.Done(
                answer = payload.answer ?: payload.instruction ?: payload.thought.ifBlank { "Bisa diperjelas maksudnya?" }
            )
            else -> AgentAction.Done(
                answer = payload.answer ?: payload.instruction ?: payload.thought.ifBlank { "Tugas selesai." }
            )
        }
    }

    private fun mapDeviceControlPayload(payload: LlmActionPayload, sensitive: Boolean): AgentAction {
        val ctrl = payload.control?.lowercase()?.trim().orEmpty()
        val kind = when (ctrl) {
            "volume_up" -> DeviceControlKind.VOLUME_UP
            "volume_down" -> DeviceControlKind.VOLUME_DOWN
            "volume_set" -> DeviceControlKind.VOLUME_SET
            "volume_mute" -> DeviceControlKind.VOLUME_MUTE
            "volume_unmute" -> DeviceControlKind.VOLUME_UNMUTE
            "ringer_silent" -> DeviceControlKind.RINGER_SILENT
            "ringer_vibrate" -> DeviceControlKind.RINGER_VIBRATE
            "ringer_normal" -> DeviceControlKind.RINGER_NORMAL
            "media_play_pause" -> DeviceControlKind.MEDIA_PLAY_PAUSE
            "media_next" -> DeviceControlKind.MEDIA_NEXT
            "media_previous" -> DeviceControlKind.MEDIA_PREVIOUS
            "torch_on" -> DeviceControlKind.TORCH_ON
            "torch_off" -> DeviceControlKind.TORCH_OFF
            "torch_toggle" -> DeviceControlKind.TORCH_TOGGLE
            "screenshot" -> DeviceControlKind.TAKE_SCREENSHOT
            "lock_screen" -> DeviceControlKind.LOCK_SCREEN
            "quick_settings" -> DeviceControlKind.QUICK_SETTINGS
            "split_screen" -> DeviceControlKind.SPLIT_SCREEN
            "power_dialog" -> DeviceControlKind.POWER_DIALOG
            "rotation_on" -> DeviceControlKind.ROTATION_ON
            "rotation_off" -> DeviceControlKind.ROTATION_OFF
            "brightness_up" -> DeviceControlKind.BRIGHTNESS_UP
            "brightness_down" -> DeviceControlKind.BRIGHTNESS_DOWN
            "brightness_set" -> DeviceControlKind.BRIGHTNESS_SET
            "set_alarm" -> DeviceControlKind.SET_ALARM
            "set_timer" -> DeviceControlKind.SET_TIMER
            "show_alarms" -> DeviceControlKind.SHOW_ALARMS
            "show_timers" -> DeviceControlKind.SHOW_TIMERS
            "camera_photo" -> DeviceControlKind.OPEN_CAMERA_PHOTO
            "camera_video" -> DeviceControlKind.OPEN_CAMERA_VIDEO
            "camera_selfie" -> DeviceControlKind.OPEN_CAMERA_SELFIE
            "clipboard_copy" -> DeviceControlKind.CLIPBOARD_COPY
            "clipboard_read" -> DeviceControlKind.CLIPBOARD_READ
            "clipboard_paste" -> DeviceControlKind.CLIPBOARD_PASTE
            "calendar_event" -> DeviceControlKind.CREATE_CALENDAR_EVENT
            "share_text" -> DeviceControlKind.SHARE_TEXT
            "send_sms" -> DeviceControlKind.SEND_SMS
            "compose_email" -> DeviceControlKind.COMPOSE_EMAIL
            "open_wifi_panel" -> DeviceControlKind.OPEN_WIFI_PANEL
            "open_volume_panel" -> DeviceControlKind.OPEN_VOLUME_PANEL
            "open_bluetooth_settings" -> DeviceControlKind.OPEN_BLUETOOTH_SETTINGS
            "open_nfc_panel" -> DeviceControlKind.OPEN_NFC_PANEL
            "open_display_settings" -> DeviceControlKind.OPEN_DISPLAY_SETTINGS
            "open_airplane_settings" -> DeviceControlKind.OPEN_AIRPLANE_SETTINGS
            "open_hotspot_settings" -> DeviceControlKind.OPEN_HOTSPOT_SETTINGS
            "open_dnd_settings" -> DeviceControlKind.OPEN_DND_SETTINGS
            "dial" -> DeviceControlKind.DIAL_NUMBER
            "get_time" -> DeviceControlKind.GET_TIME_DATE
            "get_battery" -> DeviceControlKind.GET_BATTERY_STATUS
            "get_volume" -> DeviceControlKind.GET_VOLUME_STATUS
            "get_storage" -> DeviceControlKind.GET_STORAGE_STATUS
            "get_network" -> DeviceControlKind.GET_NETWORK_STATUS
            "hide_orb" -> DeviceControlKind.HIDE_ORB
            "move_orb" -> DeviceControlKind.MOVE_ORB
            "banking_mode" -> DeviceControlKind.BANKING_MODE
            else -> return AgentAction.Wait(400L, payload.instruction ?: "Kontrol perangkat tidak dikenal")
        }
        val strArg = when (kind) {
            DeviceControlKind.VOLUME_UP,
            DeviceControlKind.VOLUME_DOWN,
            DeviceControlKind.VOLUME_SET,
            DeviceControlKind.VOLUME_MUTE,
            DeviceControlKind.VOLUME_UNMUTE -> payload.stream ?: "media"
            else -> payload.text
        }
        return AgentAction.DeviceControl(
            kind = kind,
            valueInt = payload.value,
            secondaryInt = payload.minutes,
            valueStr = strArg,
            label = payload.instruction ?: "Kontrol: $ctrl",
            isSensitive = sensitive
        )
    }

    companion object {
        fun isPureKnowledgeQuestion(command: String): Boolean {
            val lower = command.lowercase().trim()
            val uiOrActionMarkers = listOf(
                "buka ", "open ", "klik ", "tap ", "tekan ", "geser ", "scroll ", "ketik ", "tulis ",
                "posting ", "post ", "kirim ", "balas ", "putar ", "mainkan ", "play ", "cari ",
                "search ", "tunjukkan ", "show ", "atur ", "ubah ", "nyalakan ", "matikan ",
                "naikkan ", "naikan ", "turunkan ", "kecilkan ", "besarkan ", "pasang ",
                "volume", "suara", "senter", "flashlight", "alarm", "timer", "kecerahan",
                "brightness", "screenshot", "wifi", "wi-fi", "bluetooth", "baterai",
                "penyimpanan", "storage", "memori", "jaringan", "clipboard", "rotasi",
                "hotspot", "mode gelap", "mode pesawat", "kalender", "jadwal", "kamera",
                "selfie", "navigasi", "rute", "sms", "email", "salin ", "copy ", "tempel",
                "di layar", "layar ini", "menu ini", "foto ini", "gambar ini", "halaman ini",
                "on this screen", "this menu", "this photo", "di hp", "kalkulator", "maps",
                "youtube", "spotify", "instagram", "tokopedia", "shopee", "whatsapp", "gmail", "chrome"
            )
            if (uiOrActionMarkers.any { lower.contains(it) }) return false
            val questionStarters = listOf(
                "jelaskan", "apa itu", "apa beda", "apa perbedaan", "bedanya", "perbedaan",
                "siapa ", "kapan ", "mengapa ", "kenapa ", "bagaimana cara ", "artinya ",
                "terjemahkan ", "translate ", "explain ", "what is ", "what's the difference",
                "who is ", "why ", "how does "
            )
            return questionStarters.any { lower.startsWith(it) || lower.contains(" $it") }
        }
    }

    private fun buildCloudClient(
        cfg: AgentConfig,
        provider: CloudProvider,
        tier: ExecutionTier,
        forceLowEffort: Boolean = false,
        effortOverride: String? = null,
        deepThinking: Boolean = false
    ): LlmClient? {
        if (!cfg.enableCloudBrain) return null
        val key = when (provider) {
            CloudProvider.GEMINI -> cfg.geminiApiKey.trim()
            CloudProvider.ZAI_GLM -> cfg.glmApiKey.trim()
            CloudProvider.OPENAI -> cfg.openAiApiKey.trim()
            CloudProvider.OPENROUTER -> cfg.openRouterApiKey.trim()
        }
        if (key.isBlank()) return null

        val isPrimary = provider == cfg.cloudProvider
        val modelId = if (isPrimary) cfg.activeModelId else (cfg.customModelsByProvider[provider]?.trim()?.takeIf { it.isNotBlank() && !com.skydive.fold.core.config.looksLikeApiKey(it) } ?: provider.defaultModel)
        val baseUrl = when {
            isPrimary && cfg.customBaseUrl.isNotBlank() -> cfg.customBaseUrl.trim()
            provider == CloudProvider.ZAI_GLM -> cfg.glmBaseUrl
            else -> provider.defaultBaseUrl
        }

        val resolvedGlmEffort = when {
            effortOverride != null -> effortOverride
            forceLowEffort -> "low"
            cfg.glmReasoningEffort == "auto" -> "low"
            else -> cfg.glmReasoningEffort
        }

        return when (provider) {
            CloudProvider.GEMINI -> GeminiClient(
                baseUrl = baseUrl,
                apiKey = key,
                modelId = modelId,
                tier = tier,
                deepThinking = deepThinking
            )
            CloudProvider.ZAI_GLM -> OpenAiCompatibleClient(
                baseUrl = baseUrl,
                apiKey = key,
                modelId = modelId,
                tier = tier,
                isLocal = false,
                reasoningEffort = resolvedGlmEffort
            )
            CloudProvider.OPENAI, CloudProvider.OPENROUTER -> OpenAiCompatibleClient(
                baseUrl = baseUrl,
                apiKey = key,
                modelId = modelId,
                tier = tier,
                isLocal = false
            )
        }
    }
}
