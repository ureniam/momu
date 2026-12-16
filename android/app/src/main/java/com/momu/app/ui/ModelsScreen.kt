package com.momu.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.momu.app.data.CatalogResponse
import com.momu.app.data.HfModelItem
import com.momu.app.data.WorkerStatus
import com.momu.app.ui.theme.*

@Composable
fun ModelsScreen(
    status: WorkerStatus,
    catalog: CatalogResponse?,
    selectedCategory: String,
    uncensoredOnly: Boolean,
    use4bit: Boolean,
    searchQuery: String,
    loadingList: Boolean,
    onSelectCategory: (String) -> Unit,
    onToggleUncensored: (Boolean) -> Unit,
    onToggle4bit: (Boolean) -> Unit,
    onSearchChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onClearSearch: () -> Unit,
    onLoadModel: (HfModelItem) -> Unit,
    onGoToStudio: () -> Unit
) {
    var confirmRedModel by remember { mutableStateOf<HfModelItem?>(null) }

    if (confirmRedModel != null) {
        val m = confirmRedModel!!
        AlertDialog(
            onDismissRequest = { confirmRedModel = null },
            containerColor = CardSlate,
            title = { Text("Model Marked RED (Exceeds VRAM)", color = FitRed, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "${m.repoId} needs ~${m.requiredVramGb} GB VRAM, but your connected GPU has ${m.gpuVramGb} GB.\n\nLoading it on a free T4 GPU will very likely fail with CUDA Out-of-Memory. Load anyway?",
                    color = TextPrimary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRedModel = null
                        onLoadModel(m)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = FitRed, contentColor = Color.White)
                ) { Text("Force Try") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRedModel = null }) { Text("Cancel") }
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ==================== GPU FIT HEADER ====================
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CardSlate),
                border = BorderStroke(1.dp, BorderHairline),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("HuggingFace Model Explorer", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                            Text(
                                text = if (status.workerOnline) {
                                    "Live GPU: ${status.gpuName} (${String.format("%.1f", status.vramTotalGb)} GB VRAM)"
                                } else {
                                    "GPU Offline - Previewing for free Colab T4 (15.0 GB VRAM)"
                                },
                                fontSize = 12.sp,
                                color = if (status.workerOnline) FitGreen else ColabAmber
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("4-bit", fontSize = 12.sp, color = TextSecondary)
                            Spacer(Modifier.width(4.dp))
                            Switch(checked = use4bit, onCheckedChange = onToggle4bit)
                        }
                    }

                    // Green / Red Legend
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(color = FitGreenBg, shape = RoundedCornerShape(6.dp), border = BorderStroke(1.dp, FitGreenBorder)) {
                            Text(
                                "GREEN = Runs on GPU",
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                color = FitGreen,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Surface(color = FitRedBg, shape = RoundedCornerShape(6.dp), border = BorderStroke(1.dp, FitRedBorder)) {
                            Text(
                                "RED = Too Big (OOM)",
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                color = FitRed,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // ==================== LIVE DOWNLOAD PROGRESS & ETA CARD ====================
        if (status.modelStatus in listOf("downloading", "loading", "ready", "error")) {
            item {
                val p = status.progress
                val borderCol = when (status.modelStatus) {
                    "ready" -> FitGreenBorder
                    "error" -> FitRedBorder
                    else -> AccentCyan.copy(alpha = 0.6f)
                }
                val bgCol = when (status.modelStatus) {
                    "ready" -> FitGreenBg
                    "error" -> FitRedBg
                    else -> CardElevated
                }
                Card(
                    colors = CardDefaults.cardColors(containerColor = bgCol),
                    border = BorderStroke(1.5.dp, borderCol),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    when (status.modelStatus) {
                                        "downloading" -> "DOWNLOADING FROM HUGGINGFACE"
                                        "loading" -> "LOADING ONTO COLAB GPU"
                                        "ready" -> "MODEL READY ON COLAB GPU"
                                        else -> "MODEL LOAD ERROR"
                                    },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = when (status.modelStatus) {
                                        "ready" -> FitGreen
                                        "error" -> FitRed
                                        else -> AccentCyan
                                    }
                                )
                                Text(
                                    status.modelId ?: "Model",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                            }
                            if (status.modelStatus == "downloading" || status.modelStatus == "loading") {
                                Surface(color = BgObsidian, shape = RoundedCornerShape(8.dp)) {
                                    Text(
                                        "ETA: ${p.formatEta()}",
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        color = ColabAmber,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        if (status.modelStatus == "downloading" || status.modelStatus == "loading") {
                            LinearProgressIndicator(
                                progress = { (p.percent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = AccentCyan,
                                trackColor = BgObsidian
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    String.format("%.0f%% (%.2f / %.2f GB)", p.percent, p.downloadedGb, p.totalGb),
                                    fontSize = 12.sp,
                                    color = TextPrimary
                                )
                                Text(
                                    if (p.speedMbps > 0) "${p.speedMbps} MB/s" else p.phase,
                                    fontSize = 12.sp,
                                    color = AccentCyan,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Text(
                                "You can minimize MoMu -- a notification will alert you when ready!",
                                fontSize = 11.sp,
                                color = TextSecondary
                            )
                        } else if (status.modelStatus == "ready") {
                            Button(
                                onClick = onGoToStudio,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Open Studio & Run Model", fontWeight = FontWeight.Bold)
                            }
                        } else if (!status.modelError.isNullOrBlank()) {
                            Text(status.modelError, fontSize = 12.sp, color = FitRed)
                        }
                    }
                }
            }
        }

        // ==================== LIVE HF SEARCH BAR ====================
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text("Search HuggingFace or paste owner/model", fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    trailingIcon = {
                        if (searchQuery.isNotBlank()) {
                            IconButton(onClick = onClearSearch) {
                                Icon(Icons.Default.Close, contentDescription = "Clear")
                            }
                        }
                    }
                )
                FilledIconButton(
                    onClick = onRunSearch,
                    modifier = Modifier.size(52.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Search, contentDescription = "Search HuggingFace")
                }
            }
        }

        // ==================== 4 CATEGORY TABS + UNCENSORED FILTER ====================
        item {
            val categories = listOf(
                "all" to "All",
                "text" to "Text",
                "image" to "Image",
                "video" to "Video",
                "audio" to "Audio"
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                categories.forEach { (key, label) ->
                    FilterChip(
                        selected = selectedCategory == key,
                        onClick = { onSelectCategory(key) },
                        label = { Text(label, fontWeight = FontWeight.SemiBold) }
                    )
                }
                FilterChip(
                    selected = uncensoredOnly,
                    onClick = { onToggleUncensored(!uncensoredOnly) },
                    label = { Text("Uncensored Only", color = if (uncensoredOnly) Color.Black else ColabAmber) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ColabAmber,
                        selectedLabelColor = Color.Black
                    )
                )
            }
        }

        // ==================== MODEL CARDS (GREEN vs RED) ====================
        if (loadingList) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = FitGreen)
                }
            }
        } else {
            val models = catalog?.models.orEmpty()
            if (models.isEmpty()) {
                item {
                    Text(
                        "No models matched. Try another category or search any HuggingFace repo ID.",
                        color = TextSecondary,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else {
                items(models, key = { "${it.category}_${it.repoId}" }) { m ->
                    val isGreen = m.compatible
                    val cardBg = if (isGreen) FitGreenBg.copy(alpha = 0.55f) else FitRedBg.copy(alpha = 0.55f)
                    val borderColor = if (isGreen) FitGreenBorder else FitRedBorder
                    val badgeColor = if (isGreen) FitGreen else FitRed
                    val isCurrentlyLoaded = status.modelId == m.repoId && status.modelStatus == "ready"

                    Card(
                        colors = CardDefaults.cardColors(containerColor = cardBg),
                        border = BorderStroke(1.5.dp, borderColor),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(m.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = TextPrimary)
                                    Text(
                                        m.repoId,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = TextSecondary
                                    )
                                }
                                Surface(
                                    color = badgeColor.copy(alpha = 0.18f),
                                    border = BorderStroke(1.dp, badgeColor),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        if (isGreen) "FITS GPU" else "TOO BIG",
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        color = badgeColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                }
                            }

                            // Category / Uncensored / Gated Badges
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TagChip(m.category.uppercase(), AccentCyan)
                                TagChip(m.task.uppercase(), TextSecondary)
                                if (m.uncensored) TagChip("UNCENSORED", ColabAmber)
                                if (m.gated) TagChip("HF TOKEN", HfYellow)
                            }

                            Text(m.description, fontSize = 12.sp, color = TextSecondary)

                            // Exact VRAM Fit Reason Line
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (isGreen) Icons.Default.CheckCircle else Icons.Default.Cancel,
                                    contentDescription = null,
                                    tint = badgeColor,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    m.fitReason,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = badgeColor
                                )
                            }

                            // Run Button
                            if (isCurrentlyLoaded) {
                                Button(
                                    onClick = onGoToStudio,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color.Black)
                                ) {
                                    Text("Running Now - Open Studio", fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Button(
                                    onClick = {
                                        if (isGreen) onLoadModel(m) else confirmRedModel = m
                                    },
                                    enabled = status.workerOnline && status.modelStatus != "downloading" && status.modelStatus != "loading",
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isGreen) FitGreen else FitRed.copy(alpha = 0.85f),
                                        contentColor = if (isGreen) Color(0xFF042210) else Color.White
                                    )
                                ) {
                                    Text(
                                        when {
                                            !status.workerOnline -> "Start Colab GPU First"
                                            isGreen -> "Load & Run on Colab GPU"
                                            else -> "Too Big for GPU (Force Try)"
                                        },
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TagChip(text: String, color: Color) {
    Surface(
        color = BgObsidian.copy(alpha = 0.7f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.4f))
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = color
        )
    }
}
