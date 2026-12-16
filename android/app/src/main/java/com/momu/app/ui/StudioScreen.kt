package com.momu.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.momu.app.data.StudioMessage
import com.momu.app.data.WorkerStatus
import com.momu.app.ui.theme.*

@Composable
fun StudioScreen(
    status: WorkerStatus,
    messages: List<StudioMessage>,
    runningInference: Boolean,
    onSendPrompt: (
        prompt: String,
        systemPrompt: String?,
        attachedUri: Uri?,
        attachedType: String?,
        temperature: Float,
        steps: Int,
        width: Int,
        height: Int,
        durationSec: Int
    ) -> Unit,
    onClearChat: () -> Unit,
    onSaveMedia: (url: String, mediaType: String) -> Unit,
    onGoToModels: () -> Unit,
    onToast: (String) -> Unit
) {
    val ctx = LocalContext.current
    val listState = rememberLazyListState()

    var prompt by remember { mutableStateOf("") }
    var attachedUri by remember { mutableStateOf<Uri?>(null) }
    var attachedType by remember { mutableStateOf<String?>(null) } // image | video | audio
    var showParams by remember { mutableStateOf(false) }
    var systemPrompt by remember { mutableStateOf("") }
    var temperature by remember { mutableFloatStateOf(0.7f) }
    var steps by remember { mutableIntStateOf(20) }
    var imgSize by remember { mutableIntStateOf(512) }
    var durationSec by remember { mutableIntStateOf(4) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            attachedUri = uri
            attachedType = "image"
            onToast("Photo attached!")
        }
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            attachedUri = uri
            attachedType = "video"
            onToast("Video attached!")
        }
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            attachedUri = uri
            attachedType = "audio"
            onToast("Audio attached!")
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Active Model Top Strip
        Surface(
            color = CardSlate,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (status.modelStatus == "ready" && !status.modelId.isNullOrBlank()) {
                            status.modelId
                        } else {
                            "No Ready Model Loaded"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = if (status.modelStatus == "ready") FitGreen else ColabAmber
                    )
                    Text(
                        if (status.modelStatus == "ready") {
                            "Task: ${(status.modelTask ?: "chat").uppercase()} | GPU: ${status.gpuName}"
                        } else {
                            "Pick a GREEN model in Models tab to start"
                        },
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                }
                Row {
                    IconButton(onClick = { showParams = !showParams }) {
                        Icon(Icons.Default.Tune, contentDescription = "Parameters", tint = AccentCyan)
                    }
                    if (messages.isNotEmpty()) {
                        IconButton(onClick = onClearChat) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "Clear", tint = TextSecondary)
                        }
                    }
                }
            }
        }

        // Collapsible Generation Parameters
        if (showParams) {
            Surface(color = CardElevated, modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = systemPrompt,
                        onValueChange = { systemPrompt = it },
                        label = { Text("System Prompt (Optional)", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Temp: ${String.format("%.1f", temperature)}", fontSize = 12.sp, color = TextSecondary)
                        Slider(
                            value = temperature,
                            onValueChange = { temperature = it },
                            valueRange = 0.0f..1.5f,
                            modifier = Modifier.width(150.dp)
                        )
                        Text("Steps: $steps", fontSize = 12.sp, color = TextSecondary)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(512, 768, 1024).forEach { sz ->
                            FilterChip(
                                selected = imgSize == sz,
                                onClick = { imgSize = sz },
                                label = { Text("${sz}px", fontSize = 11.sp) }
                            )
                        }
                        FilterChip(
                            selected = false,
                            onClick = { durationSec = if (durationSec >= 8) 3 else durationSec + 2 },
                            label = { Text("Dur: ${durationSec}s", fontSize = 11.sp) }
                        )
                    }
                }
            }
        }

        // Messages / Outputs Area
        if (status.modelStatus != "ready" && messages.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(48.dp))
                    Text("MoMu AI Studio", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    Text(
                        "Load any GREEN HuggingFace model (Text, Photo, Video, or Audio) on your Colab GPU to run it right here.",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                    Button(onClick = onGoToModels, shape = RoundedCornerShape(10.dp)) {
                        Text("Browse HuggingFace Models", fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages, key = { it.id }) { msg ->
                    StudioMessageBubble(
                        msg = msg,
                        onCopy = {
                            copyToClipboard(ctx, "MoMu Reply", msg.text)
                            onToast("Copied!")
                        },
                        onSaveMedia = onSaveMedia
                    )
                }
                if (runningInference) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = CardSlate),
                            border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = AccentCyan)
                                Text("Running on Colab GPU...", fontSize = 13.sp, color = AccentCyan)
                            }
                        }
                    }
                }
            }
        }

        // Attachment preview chip
        if (attachedUri != null) {
            Surface(
                color = CardElevated,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            when (attachedType) {
                                "video" -> Icons.Default.Videocam
                                "audio" -> Icons.Default.Audiotrack
                                else -> Icons.Default.Image
                            },
                            contentDescription = null,
                            tint = FitGreen,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Attached ${(attachedType ?: "file").uppercase()}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = FitGreen
                        )
                    }
                    IconButton(
                        onClick = {
                            attachedUri = null
                            attachedType = null
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Remove", tint = FitRed, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        // Bottom Multimodal Composer Bar
        Surface(color = CardSlate, tonalElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(
                        onClick = {
                            imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        label = { Text("Photo", fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    AssistChip(
                        onClick = {
                            videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                        },
                        label = { Text("Video", fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Default.Videocam, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    AssistChip(
                        onClick = { audioPicker.launch("audio/*") },
                        label = { Text("Audio", fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Default.Audiotrack, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        placeholder = { Text("Prompt for text / photo / video / audio...", fontSize = 13.sp) },
                        maxLines = 4,
                        modifier = Modifier.weight(1f)
                    )
                    FilledIconButton(
                        onClick = {
                            val p = prompt.trim()
                            val uri = attachedUri
                            val typ = attachedType
                            prompt = ""
                            attachedUri = null
                            attachedType = null
                            onSendPrompt(
                                p,
                                systemPrompt.takeIf { it.isNotBlank() },
                                uri,
                                typ,
                                temperature,
                                steps,
                                imgSize,
                                imgSize,
                                durationSec
                            )
                        },
                        enabled = !runningInference && status.modelStatus == "ready" && (prompt.isNotBlank() || attachedUri != null),
                        modifier = Modifier.size(52.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Send, contentDescription = "Send")
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioMessageBubble(
    msg: StudioMessage,
    onCopy: () -> Unit,
    onSaveMedia: (url: String, mediaType: String) -> Unit
) {
    val bg = if (msg.isUser) CardElevated else CardSlate
    val border = if (msg.isUser) BorderHairline else FitGreenBorder.copy(alpha = 0.7f)

    Card(
        colors = CardDefaults.cardColors(containerColor = bg),
        border = BorderStroke(1.dp, border),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (msg.isUser) "YOU" else "MOMU GPU",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (msg.isUser) AccentCyan else FitGreen
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!msg.isUser && msg.elapsedSec > 0) {
                        Text("${msg.elapsedSec}s", fontSize = 11.sp, color = TextSecondary)
                        Spacer(Modifier.width(6.dp))
                    }
                    if (msg.text.isNotBlank()) {
                        IconButton(onClick = onCopy, modifier = Modifier.size(26.dp)) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(15.dp), tint = TextSecondary)
                        }
                    }
                }
            }

            if (msg.text.isNotBlank()) {
                Text(msg.text, fontSize = 14.sp, color = TextPrimary)
            }

            val displayUrl = msg.mediaUrl ?: msg.localUri
            if (!displayUrl.isNullOrBlank()) {
                when (msg.mediaType) {
                    "image" -> {
                        AsyncImage(
                            model = displayUrl,
                            contentDescription = "AI Image",
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                        )
                    }
                    "video" -> {
                        InlineMediaPlayer(url = displayUrl, heightDp = 240)
                    }
                    "audio" -> {
                        InlineMediaPlayer(url = displayUrl, heightDp = 92)
                    }
                }
                if (!msg.isUser && !msg.mediaUrl.isNullOrBlank() && !msg.mediaType.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = { onSaveMedia(msg.mediaUrl, msg.mediaType) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save ${msg.mediaType.uppercase()} to Phone", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineMediaPlayer(url: String, heightDp: Int) {
    val ctx = LocalContext.current
    val player = remember(url) {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    AndroidView(
        factory = { c ->
            PlayerView(c).apply {
                this.player = player
                useController = true
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .clip(RoundedCornerShape(10.dp))
    )
}
