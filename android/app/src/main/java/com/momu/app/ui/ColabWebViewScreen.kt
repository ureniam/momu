package com.momu.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.momu.app.data.PairingInfo
import com.momu.app.data.WorkerStatus
import com.momu.app.service.ColabKeepAliveService
import com.momu.app.ui.theme.*

private const val DEFAULT_COLAB_NOTEBOOK_URL =
    "https://colab.research.google.com/github/ureniam/momu/blob/main/colab/momu_worker.ipynb"

private const val DESKTOP_CHROME_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private const val MOBILE_CHROME_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

/**
 * Persistent Embedded Google Colab WebView.
 * Kept mounted across bottom-tab switches in MoMuApp so switching to Models/Studio
 * NEVER reloads or disconnects the running Colab GPU session!
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PersistentColabPane(
    visible: Boolean,
    status: WorkerStatus,
    pairing: PairingInfo,
    keepAliveOn: Boolean,
    onToggleKeepAlive: (Boolean) -> Unit,
    onToast: (String) -> Unit
) {
    val ctx = LocalContext.current
    var desktopMode by remember { mutableStateOf(false) }
    var keepScreenOn by remember { mutableStateOf(true) }
    var pageProgress by remember { mutableIntStateOf(0) }
    var currentUrl by remember { mutableStateOf(pairing.colabCreateUrl.ifBlank { DEFAULT_COLAB_NOTEBOOK_URL }) }
    var hasLoadedOnce by remember { mutableStateOf(false) }

    // Single persistent WebView instance held across tab switches
    val webView = remember {
        WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(false)
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = MOBILE_CHROME_UA
                mediaPlaybackRequiresUserGesture = false
            }
            val wv = this
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(wv, true)
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val u = request?.url?.toString() ?: return false
                    if (u.startsWith("http://") || u.startsWith("https://")) {
                        currentUrl = u
                        return false
                    }
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) currentUrl = url
                    CookieManager.getInstance().flush()
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    pageProgress = newProgress
                }
            }
        }
    }

    // Load the MoMu T4 Colab notebook the first time user opens the Colab tab
    // Keep View.INVISIBLE (not GONE/destroyed) when on other tabs so Colab JS/WebSocket stays live!
    LaunchedEffect(visible) {
        webView.visibility = if (visible) android.view.View.VISIBLE else android.view.View.INVISIBLE
        if (visible && !hasLoadedOnce) {
            hasLoadedOnce = true
            val target = pairing.colabCreateUrl.ifBlank { DEFAULT_COLAB_NOTEBOOK_URL }
            webView.loadUrl(target)
        }
    }

    // Apply Keep Screen On flag dynamically
    LaunchedEffect(keepScreenOn, visible) {
        webView.keepScreenOn = keepScreenOn && visible
    }

    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().flush()
            webView.destroy()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgObsidian)
    ) {
        // Compact GPU + Keep-Alive Control Header
        Surface(color = CardSlate, tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (status.workerOnline) FitGreen else FitRed)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (status.workerOnline) "${status.gpuName} ONLINE" else "In-App Colab",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = if (status.workerOnline) FitGreen else ColabAmber
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { if (webView.canGoBack()) webView.goBack() },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.ArrowBack, contentDescription = "Back", modifier = Modifier.size(18.dp), tint = TextPrimary)
                        }
                        IconButton(
                            onClick = { webView.reload() },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reload", modifier = Modifier.size(18.dp), tint = AccentCyan)
                        }
                        IconButton(
                            onClick = {
                                val target = pairing.colabCreateUrl.ifBlank { DEFAULT_COLAB_NOTEBOOK_URL }
                                webView.loadUrl(target)
                                onToast("Loading MoMu T4 Notebook...")
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.Home, contentDescription = "MoMu Notebook", modifier = Modifier.size(18.dp), tint = ColabAmber)
                        }
                        IconButton(
                            onClick = {
                                runCatching {
                                    CustomTabsIntent.Builder().setShowTitle(true).build()
                                        .launchUrl(ctx, Uri.parse(currentUrl.ifBlank { DEFAULT_COLAB_NOTEBOOK_URL }))
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.OpenInBrowser, contentDescription = "Open in Chrome", modifier = Modifier.size(18.dp), tint = TextSecondary)
                        }
                    }
                }

                // Action Chips Strip: Copy Pair Code | Keep Alive | Screen On | Desktop Mode | Battery Unrestricted
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (pairing.code.isNotBlank()) {
                        AssistChip(
                            onClick = {
                                copyToClipboard(ctx, "MoMu Pairing Code", pairing.code)
                                onToast("Code copied: ${pairing.code}")
                            },
                            label = {
                                Text(
                                    pairing.code,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = AccentCyan
                                )
                            },
                            leadingIcon = {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp), tint = AccentCyan)
                            }
                        )
                    }

                    FilterChip(
                        selected = keepAliveOn,
                        onClick = { onToggleKeepAlive(!keepAliveOn) },
                        label = {
                            Text(
                                if (keepAliveOn) "Keep-Alive ON" else "Keep-Alive OFF",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Bolt,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = if (keepAliveOn) Color.Black else FitGreen
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FitGreen,
                            selectedLabelColor = Color.Black
                        )
                    )

                    FilterChip(
                        selected = keepScreenOn,
                        onClick = {
                            keepScreenOn = !keepScreenOn
                            onToast(if (keepScreenOn) "Screen stays awake on Colab tab" else "Normal screen sleep")
                        },
                        label = { Text("Screen On", fontSize = 11.sp) }
                    )

                    FilterChip(
                        selected = desktopMode,
                        onClick = {
                            desktopMode = !desktopMode
                            webView.settings.userAgentString = if (desktopMode) DESKTOP_CHROME_UA else MOBILE_CHROME_UA
                            webView.reload()
                            onToast(if (desktopMode) "Desktop Colab Mode ON" else "Mobile Colab Mode ON")
                        },
                        label = { Text("Desktop", fontSize = 11.sp) }
                    )

                    AssistChip(
                        onClick = { openBatteryUnrestricted(ctx, onToast) },
                        label = { Text("No Sleep", fontSize = 11.sp, color = ColabAmber) },
                        leadingIcon = {
                            Icon(Icons.Default.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(14.dp), tint = ColabAmber)
                        }
                    )
                }

                if (pageProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { pageProgress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                        color = ColabAmber,
                        trackColor = BgObsidian
                    )
                }
            }
        }

        // Embedded Colab WebView (always alive!)
        AndroidView(
            factory = { webView },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        )
    }
}

fun openBatteryUnrestricted(ctx: android.content.Context, onToast: (String) -> Unit) {
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${ctx.packageName}")
            }
            ctx.startActivity(intent)
        }
    }.onFailure {
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }.onFailure {
            onToast("Set MoMu battery to Unrestricted in Android Settings.")
        }
    }
}
