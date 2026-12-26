package com.momu.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.momu.app.BuildConfig
import com.momu.app.data.PairingInfo
import com.momu.app.data.PrefsStore
import com.momu.app.data.WorkerStatus
import com.momu.app.ui.theme.*

@Composable
fun ConnectScreen(
    prefs: PrefsStore,
    isLoggedIn: Boolean,
    status: WorkerStatus,
    pairing: PairingInfo,
    keepAliveOn: Boolean,
    busy: Boolean,
    onLogin: (brokerUrl: String, username: String, password: String, remember: Boolean) -> Unit,
    onRegister: (brokerUrl: String, username: String, password: String, remember: Boolean) -> Unit,
    onLogout: () -> Unit,
    onVerifyHf: (token: String) -> Unit,
    onDisconnectHf: () -> Unit,
    onRotatePairing: () -> Unit,
    onRefreshStatus: () -> Unit,
    onUnloadModel: () -> Unit,
    onToggleKeepAlive: (Boolean) -> Unit,
    onOpenInAppColab: () -> Unit,
    onCheckUpdates: () -> Unit,
    onToggleDirectMode: (enabled: Boolean, directUrl: String) -> Unit,
    onGoToModels: () -> Unit,
    onToast: (String) -> Unit
) {
    val ctx = LocalContext.current
    val scroll = rememberScrollState()

    var brokerUrl by remember { mutableStateOf(prefs.brokerUrl) }
    var username by remember { mutableStateOf(prefs.username) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var rememberLogin by remember { mutableStateOf(prefs.rememberLogin) }
    var isSignupMode by remember { mutableStateOf(false) }
    var hfTokenInput by remember { mutableStateOf(prefs.hfToken) }
    var directEnabled by remember { mutableStateOf(prefs.directMode) }
    var directUrlInput by remember { mutableStateOf(prefs.directUrl) }
    var showHybrid by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Brand Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    "MoMu v${BuildConfig.VERSION_NAME}",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = TextPrimary
                )
                Text(
                    "Colab GPU AI Broker - Colab GPU Broker",
                    fontSize = 12.sp,
                    color = AccentCyan
                )
            }
            if (isLoggedIn) {
                Row {
                    IconButton(onClick = onCheckUpdates) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = "Check Update", tint = FitGreen)
                    }
                    IconButton(onClick = onRefreshStatus) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = AccentCyan)
                    }
                }
            }
        }

        if (!isLoggedIn) {
            // Broker Sign-In / Create Account Card
            Card(
                colors = CardDefaults.cardColors(containerColor = CardSlate),
                border = BorderStroke(1.dp, BorderHairline),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (isSignupMode) "Create MoMu Account" else "Sign In to MoMu Broker",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                    Text(
                        "Each account has strictly isolated Colab GPU pairing, HuggingFace token, API keys, and media.",
                        fontSize = 13.sp,
                        color = TextSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!isSignupMode) {
                            Button(
                                onClick = { isSignupMode = false },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Sign In") }
                            OutlinedButton(
                                onClick = { isSignupMode = true },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Create Account") }
                        } else {
                            OutlinedButton(
                                onClick = { isSignupMode = false },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Sign In") }
                            Button(
                                onClick = { isSignupMode = true },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Create Account") }
                        }
                    }
                    OutlinedTextField(
                        value = brokerUrl,
                        onValueChange = { brokerUrl = it },
                        label = { Text("Broker Server URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Username (3-32 chars)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Password (min 6 chars)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isSignupMode) {
                        OutlinedTextField(
                            value = confirmPassword,
                            onValueChange = { confirmPassword = it },
                            label = { Text("Confirm Password") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Remember login (auto sign-in)", fontSize = 13.sp, color = TextSecondary)
                        Switch(
                            checked = rememberLogin,
                            onCheckedChange = { rememberLogin = it }
                        )
                    }
                    Button(
                        onClick = {
                            if (isSignupMode) {
                                if (password != confirmPassword) {
                                    onToast("Passwords do not match")
                                } else {
                                    onRegister(brokerUrl, username, password, rememberLogin)
                                }
                            } else {
                                onLogin(brokerUrl, username, password, rememberLogin)
                            }
                        },
                        enabled = !busy && brokerUrl.isNotBlank() && username.isNotBlank() && password.length >= 6 &&
                            (!isSignupMode || confirmPassword.isNotBlank()),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.Black)
                        } else {
                            Icon(if (isSignupMode) Icons.Default.PersonAdd else Icons.Default.Login, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (isSignupMode) "Create Account & Connect" else "Sign In to Broker", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else {

        // ==================== LIVE GPU STATUS CARD ====================
        val online = status.workerOnline
        Card(
            colors = CardDefaults.cardColors(containerColor = if (online) FitGreenBg else CardSlate),
            border = BorderStroke(1.5.dp, if (online) FitGreenBorder else BorderHairline),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(if (online) FitGreen else FitRed)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (online) "COLAB GPU ONLINE" else "COLAB GPU OFFLINE",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.sp,
                            color = if (online) FitGreen else FitRed
                        )
                    }
                    Surface(
                        color = CardElevated,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            status.gpuName,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary
                        )
                    }
                }

                if (online) {
                    val vramTotal = (status.vramTotalMb / 1024f).coerceAtLeast(0.1f)
                    val vramUsed = status.vramUsedMb / 1024f
                    val frac = (vramUsed / vramTotal).coerceIn(0f, 1f)

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("VRAM Usage", fontSize = 12.sp, color = TextSecondary)
                            Text(
                                String.format("%.1f / %.1f GB", vramUsed, vramTotal),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = FitGreen
                            )
                        }
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = FitGreen,
                            trackColor = CardElevated
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            String.format("RAM: %.1f/%.1f GB", status.ramUsedGb, status.ramTotalGb),
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                        Text(
                            String.format("Disk Free: %.1f GB", status.diskFreeGb),
                            fontSize = 12.sp,
                            color = TextSecondary
                        )
                    }

                    if (!status.modelId.isNullOrBlank()) {
                        HorizontalDivider(color = BorderHairline)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Active Model (${status.modelStatus.uppercase()})", fontSize = 11.sp, color = TextSecondary)
                                Text(status.modelId, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AccentCyan)
                            }
                            TextButton(onClick = onUnloadModel) {
                                Text("Unload", color = FitRed)
                            }
                        }
                    }

                    Button(
                        onClick = onGoToModels,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.Memory, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Pick HuggingFace Model (Green/Red)", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Text(
                        "Connect your HuggingFace account below, then tap Start Colab GPU to boot a free T4 GPU runtime.",
                        fontSize = 13.sp,
                        color = TextSecondary
                    )
                }
            }
        }

        // ==================== STEP 1: HUGGINGFACE ACCOUNT ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = CardSlate),
            border = BorderStroke(1.dp, if (status.hfConnected) FitGreenBorder else BorderHairline),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Hub, contentDescription = null, tint = HfYellow)
                        Spacer(Modifier.width(8.dp))
                        Text("1. HuggingFace Account", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    if (status.hfConnected) {
                        Surface(color = FitGreenBg, shape = RoundedCornerShape(999.dp)) {
                            Text(
                                "@${status.hfUsername.ifBlank { prefs.hfUsername }}",
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                color = FitGreen,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Text(
                    "Connect your HF token (hf_...) to browse & download gated, private, censored, or uncensored models.",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
                OutlinedTextField(
                    value = hfTokenInput,
                    onValueChange = { hfTokenInput = it },
                    label = { Text("HuggingFace Access Token (hf_...)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onVerifyHf(hfTokenInput) },
                        enabled = !busy && hfTokenInput.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = HfYellow, contentColor = Color.Black)
                    ) {
                        Text(if (status.hfConnected) "Update HF Token" else "Connect HuggingFace", fontWeight = FontWeight.Bold)
                    }
                    if (status.hfConnected) {
                        OutlinedButton(
                            onClick = {
                                hfTokenInput = ""
                                onDisconnectHf()
                            },
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Disconnect", color = FitRed)
                        }
                    }
                }
            }
        }

        // ==================== STEP 2: CONNECT & START COLAB GPU ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = CardSlate),
            border = BorderStroke(1.dp, ColabAmber.copy(alpha = 0.55f)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.RocketLaunch, contentDescription = null, tint = ColabAmber)
                    Spacer(Modifier.width(8.dp))
                    Text("2. Connect & Start Colab GPU", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
                Text(
                    "Run Google Colab directly INSIDE MoMu! Tap below to open the T4 GPU notebook in the built-in Colab tab with Keep-Alive active so your GPU stays connected while you switch to Models & Studio.",
                    fontSize = 12.sp,
                    color = TextSecondary
                )

                // Big Start Colab GPU Button (opens IN-APP persistent Colab tab + enables Keep-Alive!)
                Button(
                    onClick = {
                        if (pairing.code.isNotBlank()) {
                            copyToClipboard(ctx, "MoMu Pairing Code", pairing.code)
                            onToast("Pairing code copied! Paste in Colab tab & press Play.")
                        }
                        if (!keepAliveOn) onToggleKeepAlive(true)
                        onOpenInAppColab()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ColabAmber, contentColor = Color(0xFF1C1404))
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Start Colab GPU (Inside App)", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                }

                // Keep-Alive + Battery Unrestricted Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = keepAliveOn,
                        onClick = { onToggleKeepAlive(!keepAliveOn) },
                        label = {
                            Text(
                                if (keepAliveOn) "Keep-Alive: ON" else "Keep-Alive: OFF",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Bolt,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = if (keepAliveOn) Color.Black else FitGreen
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FitGreen,
                            selectedLabelColor = Color.Black
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { openBatteryUnrestricted(ctx, onToast) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(16.dp), tint = ColabAmber)
                        Spacer(Modifier.width(4.dp))
                        Text("No Sleep", fontSize = 12.sp, color = ColabAmber)
                    }
                }

                OutlinedButton(
                    onClick = {
                        if (pairing.code.isNotBlank()) {
                            copyToClipboard(ctx, "MoMu Pairing Code", pairing.code)
                            onToast("Pairing code copied! Opening in Chrome...")
                        }
                        val colabUrl = pairing.colabCreateUrl.ifBlank {
                            "https://colab.research.google.com/github/ureniam/momu/blob/main/colab/momu_worker.ipynb"
                        }
                        runCatching {
                            CustomTabsIntent.Builder().setShowTitle(true).build()
                                .launchUrl(ctx, Uri.parse(colabUrl))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp), tint = AccentCyan)
                    Spacer(Modifier.width(6.dp))
                    Text("Or Open Colab in Chrome (Fallback)", fontSize = 12.sp, color = AccentCyan)
                }

                // Pairing Code & 1-liner helper
                if (pairing.code.isNotBlank()) {
                    Surface(
                        color = BgObsidian,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text("Worker Pairing Code", fontSize = 11.sp, color = TextSecondary)
                                    Text(
                                        pairing.code,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        color = AccentCyan
                                    )
                                }
                                Row {
                                    IconButton(onClick = {
                                        copyToClipboard(ctx, "MoMu Pair Code", pairing.code)
                                        onToast("Pairing code copied!")
                                    }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = TextPrimary)
                                    }
                                    IconButton(onClick = onRotatePairing) {
                                        Icon(Icons.Default.Autorenew, contentDescription = "Rotate", tint = ColabAmber)
                                    }
                                }
                            }

                            if (pairing.oneLiner.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        copyToClipboard(ctx, "Colab 1-Line Command", pairing.oneLiner)
                                        onToast("1-Line Colab command copied!")
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy 1-Line Colab Run Command", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // ==================== HYBRID MODE & ACCOUNT ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = CardSlate),
            border = BorderStroke(1.dp, BorderHairline),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Hybrid Connection & Session", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    TextButton(onClick = { showHybrid = !showHybrid }) {
                        Text(if (showHybrid) "Hide" else "Configure", color = AccentCyan)
                    }
                }
                if (showHybrid) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Direct Tunnel Fallback Mode", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text("Use direct Cloudflare/ngrok URL instead of central Broker", fontSize = 11.sp, color = TextSecondary)
                        }
                        Switch(
                            checked = directEnabled,
                            onCheckedChange = {
                                directEnabled = it
                                onToggleDirectMode(it, directUrlInput)
                            }
                        )
                    }
                    if (directEnabled) {
                        OutlinedTextField(
                            value = directUrlInput,
                            onValueChange = { directUrlInput = it },
                            label = { Text("Direct Colab Tunnel URL") },
                            placeholder = { Text("https://xxxx.trycloudflare.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { onToggleDirectMode(true, directUrlInput) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Save Direct URL")
                        }
                    }
                    HorizontalDivider(color = BorderHairline)
                    Text(
                        "Signed in as @${prefs.username} (${prefs.userRole.uppercase()})",
                        fontSize = 12.sp,
                        color = AccentCyan
                    )
                    OutlinedButton(
                        onClick = onLogout,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.Logout, contentDescription = null, tint = FitRed)
                        Spacer(Modifier.width(8.dp))
                        Text("Sign Out of Broker", color = FitRed)
                    }
                }
            }
        }
        }
    }
}

fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
