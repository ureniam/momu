package com.momu.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.momu.app.data.ApiKeyItem
import com.momu.app.data.WorkerStatus
import com.momu.app.ui.theme.*

@Composable
fun ApiKeysScreen(
    baseUrlV1: String,
    status: WorkerStatus,
    keys: List<ApiKeyItem>,
    newlyCreatedKey: ApiKeyItem?,
    busy: Boolean,
    onCreateKey: (name: String) -> Unit,
    onRevokeKey: (id: String) -> Unit,
    onDeleteKey: (id: String) -> Unit,
    onRefreshKeys: () -> Unit,
    onToast: (String) -> Unit
) {
    val ctx = LocalContext.current
    var keyName by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // OpenAI-Compatible Endpoint Info
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CardSlate),
                border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("OpenAI-Compatible API Gateway", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                        IconButton(onClick = onRefreshKeys) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = AccentCyan)
                        }
                    }
                    Text(
                        "Use your generated MoMu API keys inside Tanzia, Hermes, Cursor, SillyTavern, or Python scripts -- routed straight to your active Colab GPU model!",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                    Surface(
                        color = BgObsidian,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Permanent Base URL", fontSize = 10.sp, color = TextSecondary)
                                Text(
                                    baseUrlV1,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    color = AccentCyan
                                )
                            }
                            IconButton(onClick = {
                                copyToClipboard(ctx, "MoMu Base URL", baseUrlV1)
                                onToast("Base URL copied!")
                            }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = TextPrimary)
                            }
                        }
                    }
                    Text(
                        "Active Model ID: ${status.modelId ?: "Load a model in Models tab"}",
                        fontSize = 12.sp,
                        color = if (status.modelStatus == "ready") FitGreen else ColabAmber,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Generate Key Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CardSlate),
                border = BorderStroke(1.dp, BorderHairline),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Generate New API Key", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    OutlinedTextField(
                        value = keyName,
                        onValueChange = { keyName = it },
                        label = { Text("Key Label (e.g. Tanzia, My Python Bot)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            onCreateKey(keyName.ifBlank { "MoMu Key" })
                            keyName = ""
                        },
                        enabled = !busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.VpnKey, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Generate API Key (sk-momu-...)", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Highlight newly created raw key once
        if (newlyCreatedKey != null && !newlyCreatedKey.rawKey.isNullOrBlank()) {
            item {
                val rawKey = newlyCreatedKey.rawKey
                val activeModel = status.modelId ?: "your-loaded-model"
                val curlSample = "curl $baseUrlV1/chat/completions -H \"Authorization: Bearer $rawKey\" -H \"Content-Type: application/json\" -d '{\"model\":\"$activeModel\",\"messages\":[{\"role\":\"user\",\"content\":\"Hello!\"}]}'"

                Card(
                    colors = CardDefaults.cardColors(containerColor = FitGreenBg),
                    border = BorderStroke(1.5.dp, FitGreenBorder),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "NEW API KEY CREATED (COPY NOW!)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = FitGreen
                        )
                        Text(
                            rawKey,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = TextPrimary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    copyToClipboard(ctx, "MoMu API Key", rawKey)
                                    onToast("API key copied!")
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Copy Key", fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = {
                                    copyToClipboard(ctx, "MoMu curl", curlSample)
                                    onToast("curl example copied!")
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Copy curl", color = AccentCyan)
                            }
                        }
                    }
                }
            }
        }

        // Existing Keys List
        item {
            Text(
                "Saved API Keys (${keys.size})",
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = TextSecondary
            )
        }

        if (keys.isEmpty()) {
            item {
                Text(
                    "No API keys generated yet. Tap Generate API Key above to create one.",
                    fontSize = 13.sp,
                    color = TextSecondary
                )
            }
        } else {
            items(keys, key = { it.id }) { k ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = CardSlate),
                    border = BorderStroke(1.dp, if (k.revoked) FitRedBorder else BorderHairline),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(k.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                k.keyPrefix,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = AccentCyan
                            )
                            Text(
                                "${k.requestsCount} calls | ${if (k.revoked) "REVOKED" else "ACTIVE"}",
                                fontSize = 11.sp,
                                color = if (k.revoked) FitRed else FitGreen
                            )
                        }
                        Row {
                            if (!k.revoked) {
                                TextButton(onClick = { onRevokeKey(k.id) }) {
                                    Text("Revoke", color = ColabAmber, fontSize = 12.sp)
                                }
                            }
                            IconButton(onClick = { onDeleteKey(k.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = FitRed)
                            }
                        }
                    }
                }
            }
        }
    }
}
