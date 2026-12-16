package com.momu.app.data

data class ProgressInfo(
    val percent: Float = 0f,
    val downloadedGb: Double = 0.0,
    val totalGb: Double = 0.0,
    val speedMbps: Double = 0.0,
    val etaSeconds: Int = -1,
    val phase: String = "offline",
    val message: String = "Tap Start Colab GPU to connect"
) {
    fun formatEta(): String {
        if (etaSeconds < 0) return "Estimating..."
        if (etaSeconds == 0) return "Done"
        val m = etaSeconds / 60
        val s = etaSeconds % 60
        return if (m > 0) "${m}m ${s}s left" else "${s}s left"
    }
}

data class WorkerStatus(
    val workerOnline: Boolean = false,
    val gpuName: String = "Offline (Preview: T4 15 GB)",
    val gpuAvailable: Boolean = false,
    val vramTotalMb: Int = 0,
    val vramUsedMb: Int = 0,
    val vramFreeMb: Int = 0,
    val vramTotalGb: Double = 15.0,
    val previewGpu: Boolean = true,
    val ramTotalGb: Double = 0.0,
    val ramUsedGb: Double = 0.0,
    val diskFreeGb: Double = 0.0,
    val modelId: String? = null,
    val modelCategory: String? = null,
    val modelTask: String? = null,
    val modelStatus: String = "offline", // offline | idle | downloading | loading | ready | error
    val modelError: String? = null,
    val use4bit: Boolean = true,
    val progress: ProgressInfo = ProgressInfo(),
    val readyEventId: Int = 0,
    val readyModelId: String? = null,
    val hfConnected: Boolean = false,
    val hfUsername: String = ""
)

data class PairingInfo(
    val code: String = "",
    val brokerUrl: String = "https://momu.duckdns.org",
    val launcherUrl: String = "",
    val notebookDownloadUrl: String = "",
    val colabCreateUrl: String = "https://colab.research.google.com/#create=true",
    val oneLiner: String = ""
)

data class HfModelItem(
    val repoId: String,
    val name: String,
    val category: String, // text | image | video | audio
    val task: String,     // chat | vision_chat | text2img | img2img | text2vid | img2vid | stt | tts | music
    val uncensored: Boolean,
    val gated: Boolean,
    val paramsB: Double,
    val requiredVramGb: Double,
    val gpuVramGb: Double,
    val diskGb: Double,
    val supports4bit: Boolean,
    val compatible: Boolean,
    val fitStatus: String, // "green" | "red"
    val fitReason: String,
    val description: String
)

data class CatalogResponse(
    val gpuName: String,
    val gpuVramGb: Double,
    val previewGpu: Boolean,
    val use4bit: Boolean,
    val models: List<HfModelItem>
)

data class ApiKeyItem(
    val id: String,
    val name: String,
    val keyPrefix: String,
    val rawKey: String? = null,
    val requestsCount: Int = 0,
    val revoked: Boolean = false
)

data class StudioMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val mediaUrl: String? = null,
    val mediaType: String? = null, // image | video | audio
    val localUri: String? = null,
    val elapsedSec: Double = 0.0
)

data class InferResult(
    val model: String,
    val task: String,
    val text: String,
    val mediaId: String?,
    val mediaType: String?,
    val mediaUrl: String?,
    val elapsedSec: Double
)
