package com.skydive.fold.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.skydive.fold.ui.theme.SkydiveIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.config.CloudProvider
import com.skydive.fold.core.config.GlmEndpointMode
import com.skydive.fold.core.config.ThemePreference
import com.skydive.fold.core.config.VisionAttachMode
import com.skydive.fold.core.llm.GeminiClient
import com.skydive.fold.core.llm.OpenAiCompatibleClient
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.service.WakeWordForegroundService
import com.skydive.fold.ui.components.MinimalCard
import com.skydive.fold.ui.components.SectionLabel
import com.skydive.fold.ui.theme.LocalSkydiveColors
import com.skydive.fold.ui.theme.SkydiveColors
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(isExpandedScreen: Boolean) {
    val store = SkydiveApp.instance.configStore
    val config by store.config.collectAsState()
    val ext = LocalSkydiveColors.current
    val scope = rememberCoroutineScope()

    var showKey by remember { mutableStateOf(false) }
    var npuStatusMsg by remember { mutableStateOf<String?>(null) }
    var cloudTestMsg by remember { mutableStateOf<String?>(null) }
    var cloudTestOk by remember { mutableStateOf<Boolean?>(null) }

    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (isExpandedScreen) 28.dp else 18.dp, vertical = 16.dp)
    ) {
        Column {
            Text(
                text = "Setelan Mesin 3-Tier",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "Atur jalur lokal gratis, server NPU, dan otak Cloud Frontier",
                style = MaterialTheme.typography.bodyMedium,
                color = ext.textSecondary
            )
        }

        // LAYER 0 & LAYER 1: Local Routing
        SectionLabel("Layer 0 & Layer 1 · Lokal (Rp 0)")
        MinimalCard {
            SettingToggleRow(
                title = "Layer 0: Instant Local Fast-Path",
                subtitle = "Buka app, intent, dan ketuk UI langsung (<0,3 dtk, Rp 0)",
                checked = config.enableFastPath,
                onCheckedChange = { v -> store.update { it.copy(enableFastPath = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Layer 1: Local NPU (llama.cpp / Sico-GUI-4B)",
                subtitle = "Sambungkan ke server llama.cpp Hexagon NPU lokal di HP",
                checked = config.enableLocalNpu,
                onCheckedChange = { v -> store.update { it.copy(enableLocalNpu = v) } }
            )
            if (config.enableLocalNpu) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = config.localNpuBaseUrl,
                    onValueChange = { v -> store.update { it.copy(localNpuBaseUrl = v) } },
                    label = { Text("Endpoint Lokal (mis. http://127.0.0.1:8080/v1)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = config.localNpuModel,
                    onValueChange = { v -> store.update { it.copy(localNpuModel = v) } },
                    label = { Text("Nama Model NPU") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        npuStatusMsg = "Menguji koneksi lokal..."
                        scope.launch {
                            val ok = OpenAiCompatibleClient(
                                baseUrl = config.localNpuBaseUrl,
                                apiKey = "",
                                modelId = config.localNpuModel,
                                tier = ExecutionTier.LOCAL_NPU,
                                isLocal = true
                            ).pingHealth()
                            npuStatusMsg = if (ok) "Server NPU lokal aktif & siap!" else "Server NPU tidak merespons di alamat tersebut."
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Tes Koneksi Server NPU Lokal")
                }
                npuStatusMsg?.let { msg ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = msg,
                        fontSize = 12.sp,
                        color = if (msg.contains("aktif")) SkydiveColors.Emerald else SkydiveColors.Amber
                    )
                }
            }
        }

        // LAYER 2: Cloud Frontier Brain
        SectionLabel("Layer 2 · Cloud Frontier Brain")
        MinimalCard {
            SettingToggleRow(
                title = "Aktifkan Otak Cloud Frontier",
                subtitle = "Dipakai untuk tugas rumit, lintas-app, dan konteks panjang",
                checked = config.enableCloudBrain,
                onCheckedChange = { v -> store.update { it.copy(enableCloudBrain = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))

            // Provider Selector Pills (Clean 2x2 Grid so labels never clip on Cover 6.5")
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(4.dp)
            ) {
                CloudProvider.entries.chunked(2).forEach { pair ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        pair.forEach { p ->
                            BoxChip(
                                label = p.displayName,
                                selected = config.cloudProvider == p,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    store.update { cur ->
                                        val savedMap = cur.customModelsByProvider + (cur.cloudProvider to cur.customModelId)
                                        cur.copy(
                                            cloudProvider = p,
                                            customModelId = savedMap[p].orEmpty(),
                                            customModelsByProvider = savedMap
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            val keyLabel = "${config.cloudProvider.displayName} API Key"
            val persistedKey = when (config.cloudProvider) {
                CloudProvider.GEMINI -> config.geminiApiKey
                CloudProvider.ZAI_GLM -> config.glmApiKey
                CloudProvider.OPENAI -> config.openAiApiKey
                CloudProvider.OPENROUTER -> config.openRouterApiKey
            }
            var draftKey by remember(config.cloudProvider, persistedKey) { mutableStateOf(persistedKey) }
            LaunchedEffect(draftKey, config.cloudProvider) {
                if (draftKey == persistedKey) return@LaunchedEffect
                delay(280L)
                val targetProvider = config.cloudProvider
                val toSave = draftKey
                store.update { cur ->
                    when (targetProvider) {
                        CloudProvider.GEMINI -> cur.copy(geminiApiKey = toSave)
                        CloudProvider.ZAI_GLM -> cur.copy(glmApiKey = toSave)
                        CloudProvider.OPENAI -> cur.copy(openAiApiKey = toSave)
                        CloudProvider.OPENROUTER -> cur.copy(openRouterApiKey = toSave)
                    }
                }
            }

            OutlinedTextField(
                value = draftKey,
                onValueChange = { draftKey = it },
                label = { Text(keyLabel) },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            imageVector = if (showKey) SkydiveIcons.VisibilityOff else SkydiveIcons.Visibility,
                            contentDescription = "Tampilkan API Key"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(10.dp))

            var draftModel by remember(config.cloudProvider, config.customModelId) { mutableStateOf(config.customModelId) }
            LaunchedEffect(draftModel, config.cloudProvider) {
                if (draftModel == config.customModelId) return@LaunchedEffect
                delay(280L)
                val targetProvider = config.cloudProvider
                val toSave = draftModel
                store.update { cur ->
                    cur.copy(
                        customModelId = toSave,
                        customModelsByProvider = cur.customModelsByProvider + (targetProvider to toSave)
                    )
                }
            }

            OutlinedTextField(
                value = draftModel,
                onValueChange = { draftModel = it },
                label = { Text("Model ID Opsional (kosongkan = ${config.cloudProvider.defaultModel})") },
                singleLine = true,
                isError = config.customModelLooksLikeKey,
                modifier = Modifier.fillMaxWidth()
            )

            // Guard against accidental API key paste in Model ID field!
            if (config.customModelLooksLikeKey) {
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(SkydiveColors.Amber.copy(alpha = 0.14f))
                        .border(1.dp, SkydiveColors.Amber.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        text = "Teks di kolom Model ID terlihat seperti API Key! Sistem otomatis mengabaikannya agar tidak error.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    OutlinedButton(
                        onClick = {
                            val misplaced = draftModel.trim().ifEmpty { config.customModelId.trim() }
                            draftKey = misplaced
                            draftModel = ""
                            store.update { cur ->
                                val moved = when (cur.cloudProvider) {
                                    CloudProvider.GEMINI -> cur.copy(geminiApiKey = misplaced)
                                    CloudProvider.ZAI_GLM -> cur.copy(glmApiKey = misplaced)
                                    CloudProvider.OPENAI -> cur.copy(openAiApiKey = misplaced)
                                    CloudProvider.OPENROUTER -> cur.copy(openRouterApiKey = misplaced)
                                }
                                moved.copy(
                                    customModelId = "",
                                    customModelsByProvider = cur.customModelsByProvider + (cur.cloudProvider to "")
                                )
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Pindahkan ke kolom ${config.cloudProvider.displayName} API Key")
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    val keyToTest = draftKey.trim().ifEmpty { config.activeApiKey }
                    val modelToTest = draftModel.trim().takeIf { it.isNotEmpty() && !config.customModelLooksLikeKey }
                        ?: config.activeModelId
                    // Flush any in-flight debounced edits immediately so Test uses exact visible text!
                    val targetProvider = config.cloudProvider
                    if (draftKey != persistedKey || draftModel != config.customModelId) {
                        store.update { cur ->
                            val updatedKey = when (targetProvider) {
                                CloudProvider.GEMINI -> cur.copy(geminiApiKey = draftKey)
                                CloudProvider.ZAI_GLM -> cur.copy(glmApiKey = draftKey)
                                CloudProvider.OPENAI -> cur.copy(openAiApiKey = draftKey)
                                CloudProvider.OPENROUTER -> cur.copy(openRouterApiKey = draftKey)
                            }
                            updatedKey.copy(
                                customModelId = draftModel,
                                customModelsByProvider = cur.customModelsByProvider + (targetProvider to draftModel)
                            )
                        }
                    }
                    cloudTestMsg = "Menguji koneksi ${config.cloudProvider.displayName} ($modelToTest)..."
                    cloudTestOk = null
                    scope.launch {
                        if (keyToTest.isBlank()) {
                            cloudTestOk = false
                            cloudTestMsg = "API Key ${config.cloudProvider.displayName} masih kosong."
                            return@launch
                        }
                        val (ok, msg) = when (config.cloudProvider) {
                            CloudProvider.GEMINI -> GeminiClient(
                                baseUrl = config.activeBaseUrl,
                                apiKey = keyToTest,
                                modelId = modelToTest
                            ).testConnection()
                            else -> OpenAiCompatibleClient(
                                baseUrl = config.activeBaseUrl,
                                apiKey = keyToTest,
                                modelId = modelToTest,
                                tier = ExecutionTier.CLOUD_FRONTIER,
                                reasoningEffort = if (config.cloudProvider == CloudProvider.ZAI_GLM) {
                                    if (config.glmReasoningEffort == "auto") "low" else config.glmReasoningEffort
                                } else null
                            ).testConnection()
                        }
                        cloudTestOk = ok
                        cloudTestMsg = msg
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Tes Koneksi ${config.cloudProvider.displayName} Sekarang")
            }
            cloudTestMsg?.let { msg ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = msg,
                    fontSize = 12.sp,
                    color = when (cloudTestOk) {
                        true -> SkydiveColors.Emerald
                        false -> SkydiveColors.Rose
                        null -> ext.textSecondary
                    }
                )
            }

            // Z.ai / BigModel GLM-5.4 Specific Controls (shown when GLM is primary OR configured as fallback)
            if (config.cloudProvider == CloudProvider.ZAI_GLM ||
                (config.enableAutoFallback && config.glmApiKey.isNotBlank())
            ) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Server & Reasoning GLM-5.4",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.surfaceElevated)
                        .padding(4.dp)
                ) {
                    GlmEndpointMode.entries.forEach { ep ->
                        BoxChip(
                            label = ep.label,
                            selected = config.glmEndpointMode == ep,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(glmEndpointMode = ep) } }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.surfaceElevated)
                        .padding(4.dp)
                ) {
                    listOf("auto" to "Auto", "low" to "Cepat", "high" to "Seimbang", "max" to "Max").forEach { (eff, lbl) ->
                        BoxChip(
                            label = lbl,
                            selected = config.glmReasoningEffort == eff,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(glmReasoningEffort = eff) } }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            SettingToggleRow(
                title = "Auto-Fallback Cloud Cadangan",
                subtitle = config.secondaryFallbackProvider?.let { fb ->
                    "Aktif: otomatis pindah ke ${fb.displayName} jika provider utama limit/error"
                } ?: "Isi API Key cadangan di bawah (mis. Z.ai GLM-5.4) agar tidak pernah mandek",
                checked = config.enableAutoFallback,
                onCheckedChange = { v -> store.update { it.copy(enableAutoFallback = v) } }
            )
            if (config.enableAutoFallback) {
                Spacer(modifier = Modifier.height(8.dp))
                if (config.cloudProvider != CloudProvider.ZAI_GLM) {
                    OutlinedTextField(
                        value = config.glmApiKey,
                        onValueChange = { v -> store.update { it.copy(glmApiKey = v) } },
                        label = { Text("API Key Cadangan: Z.ai / BigModel GLM-5.4") },
                        singleLine = true,
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    OutlinedTextField(
                        value = config.geminiApiKey,
                        onValueChange = { v -> store.update { it.copy(geminiApiKey = v) } },
                        label = { Text("API Key Cadangan: Google Gemini") },
                        singleLine = true,
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Strategi Lampiran Visual (Mode Classic)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(4.dp)
            ) {
                VisionAttachMode.entries.forEach { vm ->
                    BoxChip(
                        label = vm.label,
                        selected = config.visionAttachMode == vm,
                        modifier = Modifier.weight(1f),
                        onClick = { store.update { it.copy(visionAttachMode = vm) } }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Fallback Visual UI-TARS 1.5 (OpenRouter)",
                subtitle = "Otomatis tebak koordinat piksel pada Canvas/Game (~\$0.10/1M)",
                checked = config.enableUiTarsFallback,
                onCheckedChange = { v -> store.update { it.copy(enableUiTarsFallback = v) } }
            )
            if (config.enableUiTarsFallback && config.cloudProvider != CloudProvider.OPENROUTER) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = config.openRouterApiKey,
                    onValueChange = { v -> store.update { it.copy(openRouterApiKey = v) } },
                    label = { Text("OpenRouter API Key (khusus UI-TARS)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // SKYDIVE 2.0 ALIVE EDITION
        SectionLabel("Skydive 2.0 — Alive Edition (Live & Kursor)")
        MinimalCard {
            SettingToggleRow(
                title = "Mode Skydive Live (Suara 2-Arah + Layar Real-Time)",
                subtitle = if (config.geminiApiKey.isNotBlank()) {
                    "Aktif via Gemini Live WebSocket (bisa ngobrol & sela kapan saja)"
                } else {
                    "Isi Gemini API Key di atas untuk membuka mode ngobrol 2-arah"
                },
                checked = config.enableGeminiLive,
                onCheckedChange = { v -> store.update { it.copy(enableGeminiLive = v) } }
            )
            if (config.enableGeminiLive) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Suara Asisten Sky (Gemini Live)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.surfaceElevated)
                        .padding(4.dp)
                ) {
                    listOf("Aoede", "Puck", "Kore", "Fenrir").forEach { voice ->
                        BoxChip(
                            label = voice,
                            selected = config.geminiLiveVoice == voice,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(geminiLiveVoice = voice) } }
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Peredam bising adaptif",
                subtitle = "Saring derau dan dengung sebelum suara diteruskan ke pengenal Indonesia dan Gemini Live. Suara orang lain masih bisa terdengar. Berlaku mulai sesi berikutnya.",
                checked = config.enableVoiceDenoise,
                onCheckedChange = { v -> store.update { it.copy(enableVoiceDenoise = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Pemeriksaan dikte lokal • Classic ${com.skydive.fold.BuildConfig.VERSION_NAME.substringBefore('-')}",
                subtitle = "Membantu memeriksa dikte saat Kirim otomatis WhatsApp aktif. Gemini Live tetap menerima suara dan memilih tindakan. Berlaku mulai sesi berikutnya.",
                checked = config.enableInstantVoice,
                onCheckedChange = { v -> store.update { it.copy(enableInstantVoice = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Pelacakan lokal saat Live",
                subtitle = "Minta izin layar tiap sesi. Periksa target bergerak di HP. Gambar pelacak tidak diunggah. Cuplikan Live biasa tetap dikirim ke Gemini.",
                checked = config.enableLocalVision,
                onCheckedChange = { v -> store.update { it.copy(enableLocalVision = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Kursor Sky",
                subtitle = "Kursor kecil mengikuti gerakan dan menetap di titik terakhir. Geser kursor untuk memindahkannya.",
                checked = config.enableGlidingCursor,
                onCheckedChange = { v -> store.update { it.copy(enableGlidingCursor = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Auto-Kecilkan Volume Video Saat Live",
                subtitle = "Turunkan volume video sementara ke ~22% tanpa mem-pause agar mic jelas, lalu otomatis kembali saat Live selesai",
                checked = config.autoDuckMediaDuringLive,
                onCheckedChange = { v -> store.update { it.copy(autoDuckMediaDuringLive = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Privacy Shield (Auto-Sensor Rahasia)",
                subtitle = "Tutup otomatis password, OTP, nomor kartu & API key sebelum dikirim ke Cloud",
                checked = config.enablePrivacyRedaction,
                onCheckedChange = { v -> store.update { it.copy(enablePrivacyRedaction = v) } }
            )
        }

        // WAKE WORD & DEFAULT DIGITAL ASSISTANT ("HEY GOOGLE" STYLE SUMMON)
        SectionLabel("Panggil Seperti 'Hey Google'")
        val ctx = LocalContext.current
        MinimalCard {
            SettingToggleRow(
                title = "Wake Word Offline \"Sky\" / \"Halo Sky\"",
                subtitle = "Neural KWS offline Sherpa-ONNX (Rp 0, video/musik tetap jalan mulus tanpa ter-pause, jeda saat layar mati)",
                checked = config.enableWakeWord,
                onCheckedChange = { enabled ->
                    if (enabled) {
                        val micGranted = androidx.core.content.ContextCompat.checkSelfPermission(
                            ctx,
                            android.Manifest.permission.RECORD_AUDIO
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        store.update { it.copy(enableWakeWord = enabled) }
                        if (micGranted) {
                            WakeWordForegroundService.start(ctx)
                        }
                    } else {
                        store.update { it.copy(enableWakeWord = false) }
                        WakeWordForegroundService.stop(ctx)
                    }
                }
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = {
                    val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { ctx.startActivity(intent) }.onFailure {
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Jadikan Skydive Asisten Digital Default (0% Baterai)")
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Tip Galaxy Z Fold 7: Buka Pengaturan → Fitur Lanjutan → Tombol Samping → Tekan 2× → Buka aplikasi → pilih \"Skydive Live\" untuk panggil instan 2× klik Power dari aplikasi mana saja.",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = ext.textSecondary
            )
        }

        // SAFETY, VOICE & APPEARANCE
        SectionLabel("Keamanan, Suara & Tampilan")
        MinimalCard {
            SettingToggleRow(
                title = "Minta konfirmasi tindakan sensitif",
                subtitle = "Default mati. Jika aktif, Sky meminta persetujuan tindakan sensitif. Hitung mundur hanya di luar Live. Kirim otomatis WhatsApp punya sakelar tersendiri.",
                checked = config.confirmSensitiveActions,
                onCheckedChange = { v -> store.update { it.copy(confirmSensitiveActions = v) } }
            )
            if (config.confirmSensitiveActions) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.surfaceElevated)
                        .padding(4.dp)
                ) {
                    listOf(2 to "2 dtk", 3 to "3 dtk (Standar)", 5 to "5 dtk").forEach { (sec, lbl) ->
                        BoxChip(
                            label = lbl,
                            selected = config.confirmCountdownSeconds == sec,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(confirmCountdownSeconds = sec) } }
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Balasan Suara TTS (Mode Classic)",
                subtitle = "Bacakan jawaban teks saat Mode Live sedang tidak aktif",
                checked = config.speakReplies,
                onCheckedChange = { v -> store.update { it.copy(speakReplies = v) } }
            )

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Bahasa Pengenalan Suara",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(4.dp)
            ) {
                BoxChip(
                    label = "Bahasa Indonesia",
                    selected = config.speechLanguage == "id-ID",
                    modifier = Modifier.weight(1f),
                    onClick = { store.update { it.copy(speechLanguage = "id-ID") } }
                )
                BoxChip(
                    label = "English (US)",
                    selected = config.speechLanguage == "en-US",
                    modifier = Modifier.weight(1f),
                    onClick = { store.update { it.copy(speechLanguage = "en-US") } }
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Tema Antarmuka",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(4.dp)
            ) {
                ThemePreference.entries.forEach { t ->
                    BoxChip(
                        label = t.label,
                        selected = config.themePreference == t,
                        modifier = Modifier.weight(1f),
                        onClick = { store.update { it.copy(themePreference = t) } }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalSkydiveColors.current.textSecondary,
                fontSize = 12.sp
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun BoxChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val ext = LocalSkydiveColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
            .border(
                width = if (selected) 1.dp else 0.dp,
                color = if (selected) ext.border else Color.Transparent,
                shape = RoundedCornerShape(9.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface else ext.textSecondary,
            maxLines = 1
        )
    }
}
