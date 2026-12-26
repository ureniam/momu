package com.momu.app.ui

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.momu.app.BuildConfig
import com.momu.app.data.*
import com.momu.app.service.ColabKeepAliveService
import com.momu.app.service.ModelMonitorService
import java.io.File
import com.momu.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun MoMuApp(
    requestedTab: String? = null,
    onConsumeRequestedTab: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val prefs = remember { PrefsStore(ctx) }
    val api = remember { BrokerApi(prefs) }

    var activeTab by remember { mutableStateOf(requestedTab ?: "connect") }
    val keepAliveRunning by ColabKeepAliveService.isRunning.collectAsState()

    LaunchedEffect(requestedTab) {
        if (!requestedTab.isNullOrBlank()) {
            activeTab = requestedTab
            onConsumeRequestedTab()
        }
    }
    var isLoggedIn by remember { mutableStateOf(prefs.isLoggedIn()) }
    var busy by remember { mutableStateOf(false) }

    var status by remember { mutableStateOf(WorkerStatus()) }
    var pairing by remember { mutableStateOf(PairingInfo()) }
    var catalog by remember { mutableStateOf<CatalogResponse?>(null) }
    var selectedCategory by remember { mutableStateOf("all") }
    var uncensoredOnly by remember { mutableStateOf(false) }
    var use4bit by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var loadingModels by remember { mutableStateOf(false) }

    var messages by remember { mutableStateOf<List<StudioMessage>>(emptyList()) }
    var runningInference by remember { mutableStateOf(false) }

    var apiBaseV1 by remember { mutableStateOf("${prefs.activeBaseUrl()}/v1") }
    var apiKeys by remember { mutableStateOf<List<ApiKeyItem>>(emptyList()) }
    var newlyCreatedKey by remember { mutableStateOf<ApiKeyItem?>(null) }

    var pendingUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var updatingApk by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableIntStateOf(0) }
    var downloadedApkFile by remember { mutableStateOf<File?>(null) }

    fun toast(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    fun checkUpdates(manual: Boolean) {
        scope.launch {
            runCatching { AppUpdater.checkForUpdate(prefs.brokerUrl) }
                .onSuccess { info ->
                    if (info != null) {
                        pendingUpdate = info
                    } else if (manual) {
                        toast("You are on the latest version (v${BuildConfig.VERSION_NAME})!")
                    }
                }
                .onFailure { err ->
                    if (manual) toast("Update check failed: ${err.message}")
                }
        }
    }

    // Automatic silent update check whenever MoMu opens
    LaunchedEffect(Unit) {
        checkUpdates(manual = false)
    }

    fun refreshModels() {
        if (!isLoggedIn) return
        scope.launch {
            loadingModels = true
            runCatching {
                if (searchQuery.isNotBlank()) {
                    api.searchModels(searchQuery, selectedCategory, use4bit)
                } else {
                    api.getCatalog(selectedCategory, uncensoredOnly, use4bit)
                }
            }.onSuccess { catalog = it }
                .onFailure { toast("Models load error: ${it.message}") }
            loadingModels = false
        }
    }

    fun refreshPairing() {
        if (!isLoggedIn) return
        scope.launch {
            runCatching { api.getPairing(false) }.onSuccess { pairing = it }
        }
    }

    fun refreshKeys() {
        if (!isLoggedIn) return
        scope.launch {
            runCatching { api.listApiKeys() }
                .onSuccess { (v1, list) ->
                    apiBaseV1 = v1
                    apiKeys = list
                }
        }
    }

    fun refreshStatusOnce() {
        if (!isLoggedIn) return
        scope.launch {
            runCatching { api.getStatus() }
                .onSuccess { st ->
                    val prevOnline = status.workerOnline
                    val prevVram = status.vramTotalMb
                    status = st
                    if (prevOnline != st.workerOnline || prevVram != st.vramTotalMb) {
                        refreshModels()
                    }
                }
                .onFailure { err ->
                    if ((err.message ?: "").contains("401")) {
                        prefs.clearSession()
                        isLoggedIn = false
                        toast("Session expired. Please sign in again.")
                    }
                }
        }
    }

    // Initial load when logged in (validate saved session token automatically)
    LaunchedEffect(isLoggedIn) {
        if (isLoggedIn) {
            runCatching { api.authMe() }
                .onSuccess {
                    refreshStatusOnce()
                    refreshPairing()
                    refreshModels()
                    refreshKeys()
                }
                .onFailure { err ->
                    if ((err.message ?: "").contains("401")) {
                        prefs.clearSession()
                        isLoggedIn = false
                        toast("Session expired. Please sign in again.")
                    } else {
                        refreshStatusOnce()
                        refreshPairing()
                        refreshModels()
                        refreshKeys()
                    }
                }
        }
    }

    // Periodic status polling (faster during download/load for live ETA!)
    LaunchedEffect(isLoggedIn, status.modelStatus) {
        while (isLoggedIn && isActive) {
            val interval = if (status.modelStatus in listOf("downloading", "loading")) 2000L else 4000L
            delay(interval)
            runCatching { api.getStatus() }.onSuccess { st ->
                val changedGpu = st.workerOnline != status.workerOnline || st.vramTotalMb != status.vramTotalMb
                status = st
                if (changedGpu) refreshModels()
            }
        }
    }

    // Reload models when filters change
    LaunchedEffect(selectedCategory, uncensoredOnly, use4bit) {
        if (isLoggedIn) refreshModels()
    }

    if (pendingUpdate != null) {
        val upd = pendingUpdate!!
        AlertDialog(
            onDismissRequest = { if (!updatingApk) pendingUpdate = null },
            containerColor = CardSlate,
            title = {
                Text(
                    "MoMu Update Available (v${upd.versionName})",
                    fontWeight = FontWeight.ExtraBold,
                    color = FitGreen
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Current: v${BuildConfig.VERSION_NAME} -> New: v${upd.versionName}",
                        fontSize = 12.sp,
                        color = AccentCyan,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (upd.changelog.isNotBlank()) {
                        Text(upd.changelog, fontSize = 13.sp, color = TextPrimary)
                    }
                    if (updatingApk) {
                        LinearProgressIndicator(
                            progress = { (updateProgress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = FitGreen,
                            trackColor = BgObsidian
                        )
                        Text("Downloading APK... $updateProgress%", fontSize = 12.sp, color = TextSecondary)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !updatingApk,
                    onClick = {
                        val existing = downloadedApkFile
                        if (existing != null && existing.exists()) {
                            val started = AppUpdater.launchInstall(ctx, existing)
                            if (!started) toast("Allow 'Install unknown apps' for MoMu, then tap Install again.")
                            else pendingUpdate = null
                        } else {
                            scope.launch {
                                updatingApk = true
                                updateProgress = 0
                                runCatching {
                                    AppUpdater.downloadApk(ctx, upd.apkUrl) { pct -> updateProgress = pct }
                                }.onSuccess { file ->
                                    downloadedApkFile = file
                                    updatingApk = false
                                    val started = AppUpdater.launchInstall(ctx, file)
                                    if (!started) {
                                        toast("Allow 'Install unknown apps' for MoMu, then tap Install Now!")
                                    } else {
                                        pendingUpdate = null
                                    }
                                }.onFailure { err ->
                                    updatingApk = false
                                    toast("Update download failed: ${err.message}")
                                }
                            }
                        }
                    }
                ) {
                    Text(
                        if (downloadedApkFile?.exists() == true) "Install Now" else "Update Now",
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                if (!updatingApk) {
                    TextButton(onClick = { pendingUpdate = null }) { Text("Later") }
                }
            }
        )
    }

    Scaffold(
        containerColor = BgObsidian,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (isLoggedIn) {
                NavigationBar(containerColor = CardSlate) {
                    NavigationBarItem(
                        selected = activeTab == "connect",
                        onClick = { activeTab = "connect" },
                        icon = { Icon(Icons.Default.Hub, contentDescription = "Connect") },
                        label = { Text("Connect") }
                    )
                    NavigationBarItem(
                        selected = activeTab == "colab",
                        onClick = { activeTab = "colab" },
                        icon = {
                            Icon(
                                Icons.Default.Terminal,
                                contentDescription = "Colab",
                                tint = if (status.workerOnline) FitGreen else LocalContentColor.current
                            )
                        },
                        label = { Text("Colab") }
                    )
                    NavigationBarItem(
                        selected = activeTab == "models",
                        onClick = {
                            activeTab = "models"
                            refreshModels()
                        },
                        icon = { Icon(Icons.Default.Memory, contentDescription = "Models") },
                        label = { Text("Models") }
                    )
                    NavigationBarItem(
                        selected = activeTab == "studio",
                        onClick = { activeTab = "studio" },
                        icon = { Icon(Icons.Default.AutoAwesome, contentDescription = "Studio") },
                        label = { Text("Studio") }
                    )
                    NavigationBarItem(
                        selected = activeTab == "keys",
                        onClick = {
                            activeTab = "keys"
                            refreshKeys()
                        },
                        icon = { Icon(Icons.Default.VpnKey, contentDescription = "API Keys") },
                        label = { Text("Keys") }
                    )
                }
            }
        }
    ) { innerPadding ->
        val toggleKeepAlive: (Boolean) -> Unit = { enable ->
            if (enable) {
                runCatching { ColabKeepAliveService.start(ctx) }
                toast("Keep-Alive ON: Colab stays awake in background!")
            } else {
                runCatching { ColabKeepAliveService.stop(ctx) }
                toast("Keep-Alive turned OFF")
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Persistent Embedded Colab WebView (always mounted when logged in so it NEVER disconnects on tab switch!)
            if (isLoggedIn) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(if (activeTab == "colab") 2f else 0f)
                ) {
                    PersistentColabPane(
                        visible = activeTab == "colab",
                        status = status,
                        pairing = pairing,
                        keepAliveOn = keepAliveRunning,
                        onToggleKeepAlive = toggleKeepAlive,
                        onToast = ::toast
                    )
                }
            }

            if (!isLoggedIn || activeTab != "colab") {
                Surface(
                    color = BgObsidian,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(1f)
                ) {
            when (if (!isLoggedIn) "connect" else activeTab) {
                "connect" -> ConnectScreen(
                    prefs = prefs,
                    isLoggedIn = isLoggedIn,
                    status = status,
                    pairing = pairing,
                    keepAliveOn = keepAliveRunning,
                    busy = busy,
                    onLogin = { url, user, pass, remember ->
                        scope.launch {
                            busy = true
                            runCatching { api.login(url, user, pass, remember) }
                                .onSuccess {
                                    isLoggedIn = true
                                    toast("Welcome back, @${prefs.username}!")
                                }
                                .onFailure { toast("Sign in failed: ${it.message}") }
                            busy = false
                        }
                    },
                    onRegister = { url, user, pass, remember ->
                        scope.launch {
                            busy = true
                            runCatching { api.register(url, user, pass, remember) }
                                .onSuccess {
                                    isLoggedIn = true
                                    toast("Account @${prefs.username} created!")
                                }
                                .onFailure { toast("Sign up failed: ${it.message}") }
                            busy = false
                        }
                    },
                    onLogout = {
                        runCatching { ColabKeepAliveService.stop(ctx) }
                        scope.launch { api.logout() }
                        prefs.clearSession()
                        messages = emptyList()
                        apiKeys = emptyList()
                        newlyCreatedKey = null
                        status = WorkerStatus()
                        pairing = PairingInfo()
                        isLoggedIn = false
                        activeTab = "connect"
                        toast("Signed out")
                    },
                    onVerifyHf = { token ->
                        scope.launch {
                            busy = true
                            runCatching { api.verifyHfToken(token) }
                                .onSuccess { uname ->
                                    toast("HuggingFace connected as @$uname!")
                                    refreshStatusOnce()
                                }
                                .onFailure { toast("HF error: ${it.message}") }
                            busy = false
                        }
                    },
                    onDisconnectHf = {
                        scope.launch {
                            runCatching { api.disconnectHf() }
                                .onSuccess {
                                    toast("HuggingFace disconnected")
                                    refreshStatusOnce()
                                }
                        }
                    },
                    onRotatePairing = {
                        scope.launch {
                            runCatching { api.getPairing(rotate = true) }
                                .onSuccess {
                                    pairing = it
                                    toast("New pairing code generated!")
                                }
                        }
                    },
                    onRefreshStatus = { refreshStatusOnce() },
                    onUnloadModel = {
                        scope.launch {
                            runCatching { api.unloadModel() }
                                .onSuccess {
                                    toast("Unloading GPU VRAM...")
                                    refreshStatusOnce()
                                }
                        }
                    },
                    onToggleKeepAlive = toggleKeepAlive,
                    onOpenInAppColab = { activeTab = "colab" },
                    onCheckUpdates = { checkUpdates(manual = true) },
                    onToggleDirectMode = { enabled, directUrl ->
                        prefs.directMode = enabled
                        prefs.directUrl = directUrl
                        toast(if (enabled) "Direct Tunnel mode enabled" else "Central Broker mode active")
                        refreshStatusOnce()
                    },
                    onGoToModels = {
                        activeTab = "models"
                        refreshModels()
                    },
                    onToast = ::toast
                )

                "models" -> ModelsScreen(
                    status = status,
                    catalog = catalog,
                    selectedCategory = selectedCategory,
                    uncensoredOnly = uncensoredOnly,
                    use4bit = use4bit,
                    searchQuery = searchQuery,
                    loadingList = loadingModels,
                    onSelectCategory = { selectedCategory = it },
                    onToggleUncensored = { uncensoredOnly = it },
                    onToggle4bit = { use4bit = it },
                    onSearchChange = { searchQuery = it },
                    onRunSearch = { refreshModels() },
                    onClearSearch = {
                        searchQuery = ""
                        refreshModels()
                    },
                    onLoadModel = { model ->
                        scope.launch {
                            runCatching {
                                api.loadModel(model.repoId, model.category, model.task, use4bit)
                            }.onSuccess {
                                toast("Loading ${model.name} on Colab GPU! Notification armed.")
                                runCatching { ModelMonitorService.start(ctx, model.repoId) }
                                refreshStatusOnce()
                            }.onFailure {
                                toast("Load failed: ${it.message}")
                            }
                        }
                    },
                    onGoToStudio = { activeTab = "studio" }
                )

                "studio" -> StudioScreen(
                    status = status,
                    messages = messages,
                    runningInference = runningInference,
                    onSendPrompt = { prompt, sysPrompt, uri, mType, temp, steps, w, h, dur ->
                        scope.launch {
                            runningInference = true
                            messages = messages + StudioMessage(
                                id = UUID.randomUUID().toString(),
                                isUser = true,
                                text = prompt.ifBlank { "[Attached ${(mType ?: "media").uppercase()}]" },
                                mediaType = mType,
                                localUri = uri?.toString()
                            )
                            runCatching {
                                var uploadedId: String? = null
                                if (uri != null) {
                                    val (mid, _) = api.uploadMedia(ctx, uri)
                                    uploadedId = mid
                                }
                                api.runInference(
                                    task = status.modelTask,
                                    prompt = prompt,
                                    systemPrompt = sysPrompt,
                                    mediaId = uploadedId,
                                    mediaType = mType,
                                    temperature = temp,
                                    steps = steps,
                                    width = w,
                                    height = h,
                                    durationSec = dur
                                )
                            }.onSuccess { res ->
                                messages = messages + StudioMessage(
                                    id = UUID.randomUUID().toString(),
                                    isUser = false,
                                    text = res.text,
                                    mediaUrl = res.mediaUrl,
                                    mediaType = res.mediaType,
                                    elapsedSec = res.elapsedSec
                                )
                            }.onFailure { err ->
                                messages = messages + StudioMessage(
                                    id = UUID.randomUUID().toString(),
                                    isUser = false,
                                    text = "Error: ${err.message}"
                                )
                            }
                            runningInference = false
                        }
                    },
                    onClearChat = { messages = emptyList() },
                    onSaveMedia = { url, mediaType ->
                        scope.launch {
                            runCatching {
                                val bytes = api.downloadBytes(url)
                                saveBytesToGallery(ctx, bytes, mediaType)
                            }.onSuccess { savedName ->
                                toast("Saved to phone: $savedName")
                            }.onFailure { err ->
                                toast("Save failed: ${err.message}")
                            }
                        }
                    },
                    onGoToModels = { activeTab = "models" },
                    onToast = ::toast
                )

                "keys" -> ApiKeysScreen(
                    baseUrlV1 = apiBaseV1,
                    status = status,
                    keys = apiKeys,
                    newlyCreatedKey = newlyCreatedKey,
                    busy = busy,
                    onCreateKey = { label ->
                        scope.launch {
                            busy = true
                            runCatching { api.createApiKey(label) }
                                .onSuccess { created ->
                                    newlyCreatedKey = created
                                    refreshKeys()
                                    toast("API Key created!")
                                }
                                .onFailure { toast("Create key error: ${it.message}") }
                            busy = false
                        }
                    },
                    onRevokeKey = { id ->
                        scope.launch {
                            runCatching { api.revokeApiKey(id) }
                                .onSuccess {
                                    refreshKeys()
                                    toast("API Key revoked")
                                }
                        }
                    },
                    onDeleteKey = { id ->
                        scope.launch {
                            runCatching { api.deleteApiKey(id) }
                                .onSuccess {
                                    refreshKeys()
                                    toast("API Key deleted")
                                }
                        }
                    },
                    onRefreshKeys = { refreshKeys() },
                    onToast = ::toast
                )
            }
                }
            }
        }
    }
}

private suspend fun saveBytesToGallery(context: Context, bytes: ByteArray, mediaType: String): String =
    withContext(Dispatchers.IO) {
        val ts = System.currentTimeMillis()
        val (filename, mime, collection, relDir) = when (mediaType) {
            "video" -> Quad("MoMu_$ts.mp4", "video/mp4", MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MOVIES + "/MoMu")
            "audio" -> Quad("MoMu_$ts.wav", "audio/wav", MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MUSIC + "/MoMu")
            else -> Quad("MoMu_$ts.png", "image/png", MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_PICTURES + "/MoMu")
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(collection, values) ?: error("MediaStore insert failed")
        resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Could not open output stream")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        filename
    }

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
