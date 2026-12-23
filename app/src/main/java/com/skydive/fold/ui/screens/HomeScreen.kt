package com.skydive.fold.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.skydive.fold.ui.theme.SkydiveIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.service.SkydiveAccessibilityService
import com.skydive.fold.ui.components.MinimalCard
import com.skydive.fold.ui.components.PermissionRow
import com.skydive.fold.ui.components.SectionLabel
import com.skydive.fold.ui.components.StatusBadge
import com.skydive.fold.ui.components.formatIdrEstimate
import com.skydive.fold.ui.theme.LocalSkydiveColors
import com.skydive.fold.ui.theme.SkydiveColors

data class PermissionSnapshot(
    val accessibilityGranted: Boolean,
    val micGranted: Boolean,
    val notificationsGranted: Boolean = true,
    val hardwareShortcutActive: Boolean = false
)

@Composable
fun HomeScreen(
    permissions: PermissionSnapshot,
    isExpandedScreen: Boolean,
    onToggleOverlay: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestNotifPermission: () -> Unit = {},
    onOpenAppInfo: () -> Unit,
    onGoToSettings: () -> Unit
) {
    val config by SkydiveApp.instance.configStore.config.collectAsState()
    val uiState by SkydiveApp.instance.orchestrator.uiState.collectAsState()
    val geometry by SkydiveApp.instance.foldDisplayManager.geometry.collectAsState()
    val accessibilityConnected by SkydiveAccessibilityService.isConnected.collectAsState()
    val orbVisible by SkydiveAccessibilityService.isOverlayVisible.collectAsState()
    val handsFreeOn by SkydiveApp.instance.voiceController.handsFreeEnabled.collectAsState()
    val liveState by SkydiveApp.instance.liveEngine.state.collectAsState()

    val effectivePermissions = permissions.copy(
        accessibilityGranted = accessibilityConnected
    )

    val scroll = rememberScrollState()

    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = if (isExpandedScreen) 28.dp else 18.dp, vertical = 16.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                Text(
                    text = "Skydive Fold Classic",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Classic ${com.skydive.fold.BuildConfig.VERSION_NAME.substringBefore('-')} · Kursor Sky",
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalSkydiveColors.current.textSecondary
                )
            }
            StatusBadge(
                label = geometry.posture.label,
                color = if (orbVisible) SkydiveColors.Emerald else MaterialTheme.colorScheme.primary
            )
        }

        MinimalCard {
            Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth()) {
                Text("Kirim otomatis WhatsApp",style=MaterialTheme.typography.titleMedium,
                    modifier=Modifier.weight(1f))
                androidx.compose.material3.Switch(
                    modifier=Modifier.semantics { contentDescription="Kirim otomatis WhatsApp" },
                    checked=config.autoWhatsApp,
                    onCheckedChange={ on ->
                        SkydiveApp.instance.configStore.update{it.copy(autoWhatsApp=on)}
                    },enabled=!liveState.isActive)
            }
            Text(if(config.autoWhatsApp)
                "Mode Action mengirim langsung tanpa konfirmasi. Sebut penerima dan isi, atau ucapkan “Kirim pesan aku OTW” di chat aktif. “Kirim draf ini” mengirim draf yang terlihat. Suara sekitar bisa ikut terdengar."
                else "Aktifkan untuk mengirim pesan langsung dari chat terbuka. “Ketik pesan” hanya mengisi draf.",
                style=MaterialTheme.typography.bodySmall,color=LocalSkydiveColors.current.textSecondary)
        }

        if (isExpandedScreen) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.weight(1.05f)
                ) {
                    HeroControlCard(
                        orbVisible = orbVisible,
                        handsFreeOn = handsFreeOn,
                        liveActive = liveState.isActive,
                        liveReady = config.hasGeminiLiveReady,
                        readyToLaunch = effectivePermissions.accessibilityGranted,
                        hardwareShortcutActive = effectivePermissions.hardwareShortcutActive,
                        mode = uiState.mode,
                        hasCloudKey = config.hasCloudCredentials,
                        localFastEnabled = config.enableFastPath,
                        localNpuEnabled = config.enableLocalNpu,
                        onModeChange = { SkydiveApp.instance.orchestrator.setMode(it) },
                        onToggleLive = {
                            if (!orbVisible && effectivePermissions.accessibilityGranted) onToggleOverlay()
                            SkydiveApp.instance.liveEngine.toggleLiveSession()
                        },
                        onToggleOverlay = onToggleOverlay,
                        onEnterBankingMode = { SkydiveAccessibilityService.enterBankingMode() },
                        onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                        onGoToSettings = onGoToSettings
                    )
                    TelemetryStripCard(
                        localSaved = uiState.localActionsSaved,
                        cloudCalls = uiState.cloudCallsMade,
                        sessionCostUsd = uiState.sessionCostUsd
                    )
                    QuickExamplesCard(
                        onRunCommand = { cmd ->
                            if (!orbVisible && effectivePermissions.accessibilityGranted) {
                                onToggleOverlay()
                            }
                            if (liveState.isActive) {
                                SkydiveApp.instance.liveEngine.sendUserText(cmd)
                            } else {
                                SkydiveApp.instance.orchestrator.submitCommand(cmd)
                            }
                        }
                    )
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.weight(0.95f)
                ) {
                    ReadinessChecklistCard(
                        permissions = effectivePermissions,
                        onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                        onRequestMicPermission = onRequestMicPermission,
                        onRequestNotifPermission = onRequestNotifPermission
                    )
                    OneUiGuideCard(onOpenAppInfo = onOpenAppInfo)
                }
            }
        } else {
            HeroControlCard(
                orbVisible = orbVisible,
                handsFreeOn = handsFreeOn,
                liveActive = liveState.isActive,
                liveReady = config.hasGeminiLiveReady,
                readyToLaunch = effectivePermissions.accessibilityGranted,
                hardwareShortcutActive = effectivePermissions.hardwareShortcutActive,
                mode = uiState.mode,
                hasCloudKey = config.hasCloudCredentials,
                localFastEnabled = config.enableFastPath,
                localNpuEnabled = config.enableLocalNpu,
                onModeChange = { SkydiveApp.instance.orchestrator.setMode(it) },
                onToggleLive = {
                    if (!orbVisible && effectivePermissions.accessibilityGranted) onToggleOverlay()
                    SkydiveApp.instance.liveEngine.toggleLiveSession()
                },
                onToggleOverlay = onToggleOverlay,
                onEnterBankingMode = { SkydiveAccessibilityService.enterBankingMode() },
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onGoToSettings = onGoToSettings
            )

            TelemetryStripCard(
                localSaved = uiState.localActionsSaved,
                cloudCalls = uiState.cloudCallsMade,
                sessionCostUsd = uiState.sessionCostUsd
            )

            ReadinessChecklistCard(
                permissions = effectivePermissions,
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onRequestMicPermission = onRequestMicPermission,
                onRequestNotifPermission = onRequestNotifPermission
            )

            QuickExamplesCard(
                onRunCommand = { cmd ->
                    if (!orbVisible && effectivePermissions.accessibilityGranted) {
                        onToggleOverlay()
                    }
                    if (liveState.isActive) {
                        SkydiveApp.instance.liveEngine.sendUserText(cmd)
                    } else {
                        SkydiveApp.instance.orchestrator.submitCommand(cmd)
                    }
                }
            )

            OneUiGuideCard(onOpenAppInfo = onOpenAppInfo)
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun HeroControlCard(
    orbVisible: Boolean,
    handsFreeOn: Boolean,
    liveActive: Boolean,
    liveReady: Boolean,
    readyToLaunch: Boolean,
    hardwareShortcutActive: Boolean,
    mode: AgentMode,
    hasCloudKey: Boolean,
    localFastEnabled: Boolean,
    localNpuEnabled: Boolean,
    onModeChange: (AgentMode) -> Unit,
    onToggleLive: () -> Unit,
    onToggleOverlay: () -> Unit,
    onEnterBankingMode: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onGoToSettings: () -> Unit
) {
    val ext = LocalSkydiveColors.current

    MinimalCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                ) {
                    Icon(
                        imageVector = SkydiveIcons.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column {
                    Text(
                        text = when {
                            liveActive -> "Skydive Live Aktif"
                            orbVisible && handsFreeOn -> "Hands-Free Aktif"
                            orbVisible -> "Kursor Sky Aktif"
                            else -> "Siap Mengudara"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = buildString {
                            val tiers = buildList {
                                if (liveReady) add("Gemini Live")
                                if (localFastEnabled) add("Fast-Path")
                                if (localNpuEnabled) add("NPU 4B")
                                if (hasCloudKey) add("Cloud")
                            }
                            append(if (tiers.isEmpty()) "Atur izin & mesin AI" else tiers.joinToString(" · "))
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.textSecondary
                    )
                }
            }
            StatusBadge(
                label = when {
                    liveActive -> "LIVE ON"
                    orbVisible && handsFreeOn -> "MIC ON"
                    orbVisible -> "JOY ON"
                    else -> "IDLE"
                },
                color = when {
                    liveActive -> SkydiveColors.Violet
                    orbVisible -> SkydiveColors.Emerald
                    else -> ext.textSecondary
                }
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = if (liveReady) {
                "Ketuk Sky 1× untuk masuk mode Skydive Live (suara 2-arah + layar real-time + kursor maskot hidup). Tahan Sky untuk mengetik atau ganti mode."
            } else {
                "Ketuk Sky 1× untuk menyalakan/mematikan dengar otomatis (tanpa ketuk ulang setiap kalimat). Tahan Sky untuk mengetik atau ganti mode."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = ext.textSecondary,
            fontSize = 12.5.sp
        )

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(ext.surfaceElevated)
                .padding(4.dp)
        ) {
            ModeSegmentButton(
                title = "Action Mode",
                subtitle = "Eksekusi otomatis",
                icon = SkydiveIcons.TouchApp,
                selected = mode == AgentMode.ACTION,
                modifier = Modifier.weight(1f),
                onClick = { onModeChange(AgentMode.ACTION) }
            )
            ModeSegmentButton(
                title = "Guidance Mode",
                subtitle = "Panah & sorotan",
                icon = SkydiveIcons.Visibility,
                selected = mode == AgentMode.GUIDANCE,
                modifier = Modifier.weight(1f),
                onClick = { onModeChange(AgentMode.GUIDANCE) }
            )
        }

        if (liveReady && readyToLaunch) {
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onToggleLive,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (liveActive) SkydiveColors.Rose else SkydiveColors.Violet,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Icon(
                    imageVector = if (liveActive) SkydiveIcons.Stop else SkydiveIcons.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (liveActive) "Hentikan Skydive Live" else "Mulai Skydive Live",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 1
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = onToggleOverlay,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (orbVisible) SkydiveColors.Rose else MaterialTheme.colorScheme.primary,
                contentColor = if (orbVisible) Color.White else MaterialTheme.colorScheme.onPrimary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Icon(
                imageVector = if (orbVisible) SkydiveIcons.Stop else SkydiveIcons.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = when {
                    orbVisible -> "Sembunyikan Kursor Sky"
                    readyToLaunch -> "Tampilkan Kursor Sky"
                    else -> "Aktifkan Aksesibilitas Dulu"
                },
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp
            )
        }

        if (readyToLaunch) {
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = onEnterBankingMode,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(
                    imageVector = SkydiveIcons.Security,
                    contentDescription = null,
                    tint = SkydiveColors.Amber,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Mode m-Banking (Jeda Aksesibilitas 1-Ketuk)",
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.5.sp,
                    maxLines = 1
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(
                    if (hardwareShortcutActive) {
                        SkydiveColors.Emerald.copy(alpha = 0.11f)
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.09f)
                    }
                )
                .clickable(onClick = onOpenAccessibilitySettings)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Icon(
                imageVector = SkydiveIcons.Security,
                contentDescription = null,
                tint = if (hardwareShortcutActive) SkydiveColors.Emerald else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (hardwareShortcutActive) {
                        "Pintasan Fisik m-Banking Aktif (0,5 detik)"
                    } else {
                        "Jalur Cepat m-Banking (Tanpa Buka Pengaturan!)"
                    },
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (hardwareShortcutActive) {
                        "Tekan tombol pintasan (Power + Vol Naik) untuk matikan & nyalakan Skydive seketika sebelum/sesudah m-Banking."
                    } else {
                        "Aktifkan 'Pintasan Skydive Fold Classic' 1× (pilih Tombol Samping + Vol Naik) agar nanti cukup 1 tekan tombol fisik untuk ON/OFF!"
                    },
                    fontSize = 11.5.sp,
                    lineHeight = 15.5.sp,
                    color = ext.textSecondary
                )
            }
            if (!hardwareShortcutActive) {
                Text(
                    text = "Atur",
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp
                )
            }
        }

        if (!hasCloudKey && !localNpuEnabled) {
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SkydiveColors.Amber.copy(alpha = 0.11f))
                    .clickable(onClick = onGoToSettings)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(
                    text = "Fast-Path lokal aktif (Rp 0). Tempel API Key Gemini / GLM-5.4 untuk tugas kompleks.",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Atur",
                    color = SkydiveColors.Amber,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp
                )
            }
        }
    }
}

@Composable
private fun ModeSegmentButton(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val ext = LocalSkydiveColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
            .border(
                width = if (selected) 1.dp else 0.dp,
                color = if (selected) ext.border else Color.Transparent,
                shape = RoundedCornerShape(11.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else ext.textSecondary,
            modifier = Modifier.size(18.dp)
        )
        Column {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = ext.textSecondary
            )
        }
    }
}

@Composable
private fun TelemetryStripCard(
    localSaved: Int,
    cloudCalls: Int,
    sessionCostUsd: Double
) {
    val ext = LocalSkydiveColors.current
    MinimalCard {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            MetricColumn(
                label = "LOKAL (RP 0)",
                value = localSaved.toString(),
                accent = SkydiveColors.Emerald,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(36.dp)
                    .background(ext.border)
                    .align(Alignment.CenterVertically)
            )
            MetricColumn(
                label = "CLOUD AI",
                value = cloudCalls.toString(),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(36.dp)
                    .background(ext.border)
                    .align(Alignment.CenterVertically)
            )
            MetricColumn(
                label = "BIAYA SESI",
                value = formatIdrEstimate(sessionCostUsd),
                accent = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1.1f)
            )
        }
    }
}

@Composable
private fun MetricColumn(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        Text(
            text = value,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = accent
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = LocalSkydiveColors.current.textSecondary
        )
    }
}

@Composable
private fun ReadinessChecklistCard(
    permissions: PermissionSnapshot,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestNotifPermission: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel("Kesiapan Perangkat")
        MinimalCard {
            PermissionRow(
                icon = SkydiveIcons.AccessibilityNew,
                title = "Layanan Aksesibilitas",
                subtitle = "Kontrol UI, Smart Vision otomatis, dan kursor Sky",
                granted = permissions.accessibilityGranted,
                onClick = onOpenAccessibilitySettings
            )
            PermissionRow(
                icon = SkydiveIcons.Mic,
                title = "Akses Mikrofon",
                subtitle = "Mode dengar otomatis hands-free Bahasa Indonesia / Inggris",
                granted = permissions.micGranted,
                onClick = onRequestMicPermission
            )
            if (!permissions.notificationsGranted) {
                PermissionRow(
                    icon = SkydiveIcons.Info,
                    title = "Izin Notifikasi (Android 13–16)",
                    subtitle = "Agar pintasan 1-ketuk Mode m-Banking & Wake Word tampil stabil",
                    granted = false,
                    onClick = onRequestNotifPermission
                )
            }
            PermissionRow(
                icon = SkydiveIcons.RemoveRedEye,
                title = "Smart Vision Background",
                subtitle = if (permissions.accessibilityGranted) {
                    "Otomatis aktif di background · Tanpa ikon berbagi layar"
                } else {
                    "Otomatis aktif begitu Aksesibilitas dinyalakan"
                },
                granted = permissions.accessibilityGranted,
                actionLabel = "Otomatis",
                onClick = onOpenAccessibilitySettings
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickExamplesCard(
    onRunCommand: (String) -> Unit
) {
    val ext = LocalSkydiveColors.current
    val samples = listOf(
        "Naikkan volume",
        "Nyalakan senter",
        "Cek penyimpanan",
        "Hitung 150rb kali 15",
        "Cari kopi terdekat di Maps"
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel("Coba Cepat (Layer 0 · Rp 0)")
        MinimalCard {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                samples.forEach { sample ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(ext.surfaceElevated)
                            .border(1.dp, ext.border, RoundedCornerShape(12.dp))
                            .clickable { onRunCommand(sample) }
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    ) {
                        Text(
                            text = sample,
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Tip: Tekan Volume Bawah kapan saja untuk berhenti darurat.",
                fontSize = 11.5.sp,
                color = ext.textSecondary
            )
        }
    }
}

@Composable
private fun OneUiGuideCard(onOpenAppInfo: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val ext = LocalSkydiveColors.current

    MinimalCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = SkydiveIcons.Security,
                    contentDescription = null,
                    tint = SkydiveColors.Amber,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = "Panduan Samsung One UI 8 (Z Fold 7)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Jika Aksesibilitas terkunci 'Restricted setting'",
                        fontSize = 12.sp,
                        color = ext.textSecondary
                    )
                }
            }
            Icon(
                imageVector = if (expanded) SkydiveIcons.ExpandLess else SkydiveIcons.ExpandMore,
                contentDescription = null,
                tint = ext.textSecondary
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 12.dp)
            ) {
                Text(
                    text = "1. Coba aktifkan Skydive Fold Classic di Aksesibilitas hingga muncul Restricted setting.\n" +
                        "2. Ketuk Buka Info Aplikasi → ikon titik tiga (kanan atas) → Allow restricted settings.\n" +
                        "3. Atur Baterai aplikasi ke Unrestricted agar tidak dimatikan sistem.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.textSecondary,
                    lineHeight = 20.sp
                )
                OutlinedButton(
                    onClick = onOpenAppInfo,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = SkydiveIcons.Info,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Buka Info Aplikasi Skydive Fold Classic")
                }
            }
        }
    }
}
