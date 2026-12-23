package com.skydive.fold.ui.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.live.LiveConnectionStatus
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.routing.AgentPhase
import com.skydive.fold.ui.theme.SkydiveColors
import com.skydive.fold.ui.theme.SkydiveIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * WINDOW B: Detached Center Floating Caption & Quick-Drawer HUD.
 * Lives in its OWN WindowManager layer centered on screen so showing/hiding text NEVER moves the Orb!
 * - Passive subtitle captions are 100% touch-transparent (FLAG_NOT_TOUCHABLE) so scrolling works right through them.
 * - Confirmation dialogs, FLAG_SECURE handoffs, and the Long-Press Quick Drawer automatically enable touch/keyboard.
 */
@Composable
fun OverlayCaptionAndDrawerHud(
    showQuickDrawerFlow: StateFlow<Boolean>,
    onDismissQuickDrawer: () -> Unit,
    onHudWindowModeChanged: (touchable: Boolean, focusable: Boolean) -> Unit,
    onHideOrb: () -> Unit,
    onEnterBankingMode: () -> Unit = {}
) {
    val orchestrator = SkydiveApp.instance.orchestrator
    val liveEngine = SkydiveApp.instance.liveEngine
    val configStore = SkydiveApp.instance.configStore
    val liveToggleConfig by remember {
        configStore.config
            .map { it.geminiApiKey.isNotBlank() to it.enableGeminiLive }
            .distinctUntilChanged()
    }.collectAsState(initial = configStore.config.value.let { it.geminiApiKey.isNotBlank() to it.enableGeminiLive })
    val hasGeminiKey = liveToggleConfig.first
    val enableGeminiLive = liveToggleConfig.second
    val uiState by orchestrator.uiState.collectAsState()
    val liveState by liveEngine.state.collectAsState()
    val showQuickInput by showQuickDrawerFlow.collectAsState()

    var textCommand by remember { mutableStateOf("") }

    val isLiveActive = liveState.isActive
    val isLiveError = liveState.status == LiveConnectionStatus.ERROR && liveState.errorMessage.isNotBlank()
    val isLiveSpeaking = liveState.status == LiveConnectionStatus.SPEAKING
    val isWorking = uiState.phase == AgentPhase.THINKING || uiState.phase == AgentPhase.ACTING ||
        liveState.status == LiveConnectionStatus.CONNECTING || liveState.status == LiveConnectionStatus.ACTING
    val liveConfirm = liveState.pendingConfirmation
    val needsInteraction = liveConfirm != null ||
        uiState.phase == AgentPhase.AWAITING_CONFIRMATION ||
        uiState.phase == AgentPhase.SECURE_HANDOFF

    // Never hide sensitive confirmation or FLAG_SECURE handoff behind the Quick Drawer
    LaunchedEffect(needsInteraction) {
        if (needsInteraction && showQuickInput) {
            onDismissQuickDrawer()
        }
    }

    // Smart reading-time auto-clear for Classic mode replies
    LaunchedEffect(uiState.phase, uiState.detailMessage, uiState.statusHeadline, isLiveActive) {
        if (!isLiveActive && (uiState.phase == AgentPhase.DONE || uiState.phase == AgentPhase.ERROR)) {
            val textLen = uiState.detailMessage.ifBlank { uiState.statusHeadline }.length
            val readDelayMs = when {
                uiState.phase == AgentPhase.ERROR -> 6500L
                textLen >= 55 -> 12_000L
                else -> 4200L
            }
            delay(readDelayMs)
            orchestrator.clearTransientMessage()
        }
    }

    // Auto-fade Live caption, user transcript, AND Live ERROR cleanly so passive HUD never lingers!
    LaunchedEffect(liveState.status, liveState.aiTranscript, liveState.userTranscript, liveState.errorMessage) {
        if (liveState.status == LiveConnectionStatus.LISTENING && liveState.aiTranscript.isNotBlank()) {
            val len = liveState.aiTranscript.length
            val fadeMs = when {
                len <= 10 -> 1800L
                len >= 55 -> 6000L
                else -> 3600L
            }
            delay(fadeMs)
            liveEngine.clearTransientTranscript()
        } else if (liveState.status == LiveConnectionStatus.LISTENING && liveState.userTranscript.isNotBlank()) {
            delay(2800L)
            liveEngine.clearTransientTranscript()
        } else if (liveState.status == LiveConnectionStatus.ERROR && liveState.errorMessage.isNotBlank()) {
            delay(6500L)
            liveEngine.clearTransientTranscript()
        }
    }

    // 120Hz zero-recomposition-storm Auto-Countdown progress bar + 1Hz text ticker
    val countdownProgress = remember { Animatable(1f) }
    var countdownDisplaySec by remember { mutableIntStateOf(3) }
    LaunchedEffect(liveConfirm?.startedAtMs, liveConfirm?.isAutoCountdown, liveConfirm?.totalMs) {
        val confirm = liveConfirm
        if (confirm != null && confirm.isAutoCountdown && confirm.totalMs > 0L) {
            val now = System.currentTimeMillis()
            val rem = confirm.remainingMsAt(now)
            val startFrac = (rem.toFloat() / confirm.totalMs.toFloat()).coerceIn(0f, 1f)
            countdownDisplaySec = confirm.secondsLeftAt(now)
            countdownProgress.snapTo(startFrac)
            countdownProgress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = rem.toInt().coerceAtLeast(16), easing = LinearEasing)
            )
        } else {
            countdownProgress.snapTo(1f)
        }
    }
    LaunchedEffect(liveConfirm?.startedAtMs, liveConfirm?.isAutoCountdown) {
        val confirm = liveConfirm ?: return@LaunchedEffect
        if (!confirm.isAutoCountdown) return@LaunchedEffect
        while (true) {
            val now = System.currentTimeMillis()
            val sec = confirm.secondsLeftAt(now)
            if (sec != countdownDisplaySec) countdownDisplaySec = sec
            if (confirm.remainingMsAt(now) <= 0L) break
            delay(200L)
        }
    }

    // Update separate WindowManager touchability & keyboard focus cleanly
    LaunchedEffect(showQuickInput, needsInteraction, isLiveError) {
        onHudWindowModeChanged(
            showQuickInput || needsInteraction || isLiveError,
            showQuickInput
        )
    }

    val activeCaptionText = remember(
        liveState,
        countdownDisplaySec,
        uiState.phase,
        uiState.liveTranscript,
        uiState.statusHeadline,
        uiState.detailMessage
    ) {
        when {
            liveConfirm != null ->
                if (liveConfirm.isAutoCountdown) "${liveConfirm.title} dalam $countdownDisplaySec dtk"
                else liveConfirm.title
            liveState.status == LiveConnectionStatus.CONNECTING ->
                liveState.toolStatus.ifBlank { "Menghubungkan..." }
            liveState.isActive && liveState.transientNotice.isNotBlank() ->
                liveState.transientNotice
            liveState.status == LiveConnectionStatus.ACTING && liveState.toolStatus.isNotBlank() ->
                liveState.toolStatus
            liveState.isActive && liveState.aiTranscript.isNotBlank() ->
                liveState.aiTranscript
            liveState.isActive && liveState.userTranscript.isNotBlank() ->
                liveState.userTranscript
            liveState.status == LiveConnectionStatus.ERROR && liveState.errorMessage.isNotBlank() ->
                liveState.errorMessage
            liveState.isActive -> ""
            uiState.liveTranscript.isNotBlank() -> uiState.liveTranscript
            uiState.phase == AgentPhase.THINKING || uiState.phase == AgentPhase.ACTING ->
                uiState.statusHeadline
            uiState.phase == AgentPhase.DONE ->
                uiState.detailMessage.ifBlank { uiState.statusHeadline }
            uiState.phase == AgentPhase.GUIDING ->
                uiState.detailMessage.ifBlank { uiState.statusHeadline }
            uiState.phase == AgentPhase.ERROR ->
                uiState.detailMessage.ifBlank { uiState.statusHeadline }
            uiState.phase == AgentPhase.AWAITING_CONFIRMATION ->
                uiState.pendingConfirmation?.let {
                    if (it.secondsRemaining > 0) "${it.description} (${it.secondsRemaining}s)"
                    else "${it.description} · Ketuk Lanjut / Batal"
                } ?: ""
            uiState.phase == AgentPhase.SECURE_HANDOFF ->
                uiState.handoffReason ?: "Selesaikan layar aman secara manual"
            else -> ""
        }
    }

    val showCaption = activeCaptionText.isNotBlank() || needsInteraction

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.padding(horizontal = 20.dp)
    ) {
        // =========================================================================
        // 1. CENTERED FLOATING CAPTION HUD (Independent of Orb — 0px Orb movement!)
        // =========================================================================
        AnimatedVisibility(
            visible = showCaption && !showQuickInput,
            enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 6 },
            exit = fadeOut(tween(220)) + slideOutVertically(tween(180)) { -it / 6 }
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .widthIn(min = 104.dp, max = 320.dp)
                    .heightIn(max = 220.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xEB101016))
                    .border(1.dp, Color(0x36FFFFFF), RoundedCornerShape(20.dp))
                    .then(
                        if (isLiveError) Modifier.clickable { liveEngine.clearTransientTranscript() }
                        else Modifier
                    )
                    .padding(horizontal = 16.dp, vertical = 11.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                ) {
                    val isShowingNotice = liveConfirm == null && liveState.isActive && liveState.transientNotice.isNotBlank()
                    val isShowingTool = liveConfirm == null && !isShowingNotice &&
                        liveState.status == LiveConnectionStatus.ACTING && liveState.toolStatus.isNotBlank()
                    val isShowingUser = liveConfirm == null && !isShowingNotice && !isShowingTool &&
                        liveState.isActive && liveState.aiTranscript.isBlank() && liveState.userTranscript.isNotBlank()

                    val dotColor = when {
                        liveConfirm != null -> if (liveConfirm.isAutoCountdown) SkydiveColors.Sky else SkydiveColors.Amber
                        isShowingNotice -> SkydiveColors.Amber
                        isShowingTool || liveState.status == LiveConnectionStatus.CONNECTING -> SkydiveColors.Sky
                        isShowingUser -> SkydiveColors.Emerald
                        liveState.status == LiveConnectionStatus.SPEAKING -> Color(0xFFF472B6)
                        liveState.status == LiveConnectionStatus.LISTENING -> SkydiveColors.Emerald
                        uiState.phase == AgentPhase.ERROR || liveState.status == LiveConnectionStatus.ERROR -> SkydiveColors.Rose
                        uiState.phase == AgentPhase.AWAITING_CONFIRMATION ||
                            uiState.phase == AgentPhase.SECURE_HANDOFF ||
                            uiState.phase == AgentPhase.GUIDING -> SkydiveColors.Amber
                        uiState.activeTier == ExecutionTier.LOCAL_FAST -> SkydiveColors.Emerald
                        uiState.activeTier == ExecutionTier.LOCAL_NPU -> SkydiveColors.Violet
                        else -> SkydiveColors.Sky
                    }
                    if (isLiveActive) {
                        val badgeLabel = when {
                            liveConfirm != null -> if (liveConfirm.isAutoCountdown) "CEK" else "AMAN"
                            isShowingNotice -> "INFO"
                            isShowingTool -> "AKSI"
                            isShowingUser -> "KAMU"
                            isLiveSpeaking -> "SKY"
                            else -> "LIVE"
                        }
                        Text(
                            text = badgeLabel,
                            color = dotColor,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(dotColor.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                    }
                    Text(
                        text = activeCaptionText,
                        color = Color(0xFFF4F4F5),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Normal,
                        lineHeight = 19.sp,
                        maxLines = 8,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }

                // Live 2-Tier Smart Safety Gate Pill (120Hz GPU-drawn Auto-Countdown OR Hard-Confirm)
                if (liveConfirm != null) {
                    if (liveConfirm.isAutoCountdown) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(999.dp))
                        ) {
                            drawRect(color = Color(0x28FFFFFF))
                            val frac = countdownProgress.value.coerceIn(0.01f, 1f)
                            drawRect(
                                color = SkydiveColors.Sky,
                                size = Size(size.width * frac, size.height)
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        MiniChip(
                            label = if (liveConfirm.isAutoCountdown) "Sekarang" else "Lanjut",
                            tint = SkydiveColors.Emerald,
                            modifier = Modifier.weight(1f),
                            onClick = { liveEngine.resolveLiveConfirmation(true) }
                        )
                        MiniChip(
                            label = "Batal",
                            tint = SkydiveColors.Rose,
                            modifier = Modifier.weight(1f),
                            onClick = { liveEngine.resolveLiveConfirmation(false) }
                        )
                    }
                }

                // Inline minimal confirmation buttons (only on sensitive actions in Classic mode)
                if (liveConfirm == null && uiState.phase == AgentPhase.AWAITING_CONFIRMATION) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        MiniChip(
                            label = "Lanjut",
                            tint = SkydiveColors.Emerald,
                            modifier = Modifier.weight(1f),
                            onClick = { orchestrator.confirmPendingAction(true) }
                        )
                        MiniChip(
                            label = "Batal",
                            tint = SkydiveColors.Rose,
                            modifier = Modifier.weight(1f),
                            onClick = { orchestrator.confirmPendingAction(false) }
                        )
                    }
                }

                // Inline minimal FLAG_SECURE handoff buttons
                if (uiState.phase == AgentPhase.SECURE_HANDOFF) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        MiniChip(
                            label = "Selesai · Lanjut",
                            tint = SkydiveColors.Sky,
                            modifier = Modifier.weight(1f),
                            onClick = { orchestrator.resumeFromSecureHandoff() }
                        )
                        MiniChip(
                            label = "Tutup",
                            tint = SkydiveColors.Rose,
                            onClick = { orchestrator.stop("") }
                        )
                    }
                }
            }
        }

        // =========================================================================
        // 2. CENTERED LONG-PRESS QUICK DRAWER (Hidden by default — zero clutter!)
        // =========================================================================
        AnimatedVisibility(
            visible = showQuickInput,
            enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 6 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 6 }
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .widthIn(min = 264.dp, max = 316.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xF2101016))
                    .border(1.dp, Color(0x30FFFFFF), RoundedCornerShape(22.dp))
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type == KeyEventType.KeyUp &&
                            keyEvent.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_BACK
                        ) {
                            onDismissQuickDrawer()
                            true
                        } else {
                            false
                        }
                    }
                    .padding(12.dp)
            ) {
                // Compact wrap-safe header so buttons NEVER overflow on 6.5" Z Fold 7 Cover screen!
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (hasGeminiKey) {
                            MiniChip(
                                label = if (enableGeminiLive) "Live ON" else "Classic",
                                tint = if (enableGeminiLive) SkydiveColors.Emerald else SkydiveColors.Sky,
                                onClick = {
                                    val next = !enableGeminiLive
                                    configStore.update { it.copy(enableGeminiLive = next) }
                                    if (!next && isLiveActive) liveEngine.stopSession("Pindah ke mode Classic")
                                }
                            )
                        }
                        MiniChip(
                            label = "m-Banking",
                            tint = SkydiveColors.Amber,
                            onClick = {
                                onDismissQuickDrawer()
                                onEnterBankingMode()
                            }
                        )
                        MiniChip(
                            label = "Tutup Sky",
                            tint = SkydiveColors.Rose,
                            onClick = {
                                onDismissQuickDrawer()
                                onHideOrb()
                            }
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1F1F28))
                            .clickable { onDismissQuickDrawer() }
                    ) {
                        Icon(
                            imageVector = SkydiveIcons.Close,
                            contentDescription = "Tutup Drawer",
                            tint = Color(0xFFA1A1AA),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MiniModeToggle(
                        label = "Action",
                        icon = SkydiveIcons.TouchApp,
                        selected = uiState.mode == AgentMode.ACTION,
                        onClick = { orchestrator.setMode(AgentMode.ACTION) }
                    )
                    MiniModeToggle(
                        label = "Guidance",
                        icon = SkydiveIcons.Visibility,
                        selected = uiState.mode == AgentMode.GUIDANCE,
                        onClick = { orchestrator.setMode(AgentMode.GUIDANCE) }
                    )
                }

                // Recap of last answer so user can always re-read it after auto-fade
                if (uiState.lastAnswer.isNotBlank()) {
                    Text(
                        text = uiState.lastAnswer,
                        color = Color(0xFFD4D4D8),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF181820))
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF1A1A22))
                        .padding(start = 12.dp, end = 5.dp, top = 5.dp, bottom = 5.dp)
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (textCommand.isEmpty()) {
                            Text(
                                text = when {
                                    isLiveActive -> "Ketik ke sesi Live..."
                                    isWorking -> "Arahkan AI (steering)..."
                                    else -> "Ketik perintah..."
                                },
                                color = Color(0xFF71717A),
                                fontSize = 13.sp
                            )
                        }
                        BasicTextField(
                            value = textCommand,
                            onValueChange = { textCommand = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                            cursorBrush = SolidColor(SkydiveColors.Sky),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (textCommand.isNotBlank()) {
                                        val cmd = textCommand
                                        textCommand = ""
                                        onDismissQuickDrawer()
                                        if (isLiveActive) liveEngine.sendUserText(cmd) else orchestrator.submitCommand(cmd)
                                    }
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(if (textCommand.isNotBlank()) SkydiveColors.Sky else Color(0xFF272732))
                            .clickable(enabled = textCommand.isNotBlank()) {
                                val cmd = textCommand
                                textCommand = ""
                                onDismissQuickDrawer()
                                if (isLiveActive) liveEngine.sendUserText(cmd) else orchestrator.submitCommand(cmd)
                            }
                    ) {
                        Icon(
                            imageVector = SkydiveIcons.Send,
                            contentDescription = "Kirim",
                            tint = if (textCommand.isNotBlank()) Color(0xFF04131A) else Color(0xFF71717A),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniChip(
    label: String,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(tint.copy(alpha = 0.18f))
            .border(1.dp, tint.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            color = tint,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun MiniModeToggle(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) Color(0xFF282834) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) SkydiveColors.Sky else Color(0xFF71717A),
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = label,
            color = if (selected) Color.White else Color(0xFFA1A1AA),
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}
