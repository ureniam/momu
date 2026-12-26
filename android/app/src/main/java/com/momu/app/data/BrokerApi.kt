package com.momu.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class BrokerApi(private val prefs: PrefsStore) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(600, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build()

    private fun baseUrl(): String = prefs.activeBaseUrl().trimEnd('/')

    private fun authBuilder(path: String): Request.Builder {
        val b = Request.Builder().url("${baseUrl()}$path")
        if (prefs.sessionToken.isNotBlank()) {
            b.header("Authorization", "Bearer ${prefs.sessionToken}")
        }
        return b
    }

    private fun executeJson(req: Request): JSONObject {
        client.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string() ?: "{}"
            if (!resp.isSuccessful) {
                val detail = runCatching { JSONObject(bodyStr).optString("detail") }.getOrNull()
                throw IOException(detail?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}: $bodyStr")
            }
            return JSONObject(bodyStr)
        }
    }

    suspend fun login(brokerUrl: String, username: String, password: String, remember: Boolean = true): Pair<String, String> =
        withContext(Dispatchers.IO) {
            val cleanUrl = brokerUrl.trim().trimEnd('/')
            val payload = JSONObject()
                .put("username", username.trim())
                .put("password", password)
                .put("remember", remember)
            val req = Request.Builder()
                .url("$cleanUrl/api/auth/login")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            val obj = executeJson(req)
            val token = obj.getString("token")
            val pairCode = obj.optString("pairing_code", "")
            prefs.brokerUrl = cleanUrl
            prefs.username = obj.optString("username", username.trim())
            prefs.userRole = obj.optString("role", "user")
            prefs.rememberLogin = remember
            prefs.sessionToken = token
            Pair(token, pairCode)
        }

    suspend fun register(brokerUrl: String, username: String, password: String, remember: Boolean = true): Pair<String, String> =
        withContext(Dispatchers.IO) {
            val cleanUrl = brokerUrl.trim().trimEnd('/')
            val payload = JSONObject()
                .put("username", username.trim())
                .put("password", password)
                .put("remember", remember)
            val req = Request.Builder()
                .url("$cleanUrl/api/auth/register")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            val obj = executeJson(req)
            val token = obj.getString("token")
            val pairCode = obj.optString("pairing_code", "")
            prefs.brokerUrl = cleanUrl
            prefs.username = obj.optString("username", username.trim())
            prefs.userRole = obj.optString("role", "user")
            prefs.rememberLogin = remember
            prefs.sessionToken = token
            Pair(token, pairCode)
        }

    suspend fun authMe(): JSONObject = withContext(Dispatchers.IO) {
        val req = authBuilder("/api/auth/me").get().build()
        val obj = executeJson(req)
        prefs.username = obj.optString("username", prefs.username)
        prefs.userRole = obj.optString("role", prefs.userRole)
        obj
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        runCatching {
            val req = authBuilder("/api/auth/logout")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().close()
        }
    }

    suspend fun verifyHfToken(hfToken: String): String = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("hf_token", hfToken.trim())
            .put("save_on_broker", true)
        val req = authBuilder("/api/hf/verify")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        val obj = executeJson(req)
        val uname = obj.optString("username", "hf-user")
        prefs.hfToken = hfToken.trim()
        prefs.hfUsername = uname
        uname
    }

    suspend fun disconnectHf() = withContext(Dispatchers.IO) {
        val req = authBuilder("/api/hf/disconnect").delete().build()
        executeJson(req)
        prefs.hfToken = ""
        prefs.hfUsername = ""
    }

    suspend fun getPairing(rotate: Boolean = false): PairingInfo = withContext(Dispatchers.IO) {
        val req = if (rotate) {
            authBuilder("/api/colab/pairing/rotate").post("{}".toRequestBody(jsonMedia)).build()
        } else {
            authBuilder("/api/colab/pairing").get().build()
        }
        val obj = executeJson(req)
        val code = obj.optString("code", "")
        PairingInfo(
            code = code,
            brokerUrl = obj.optString("broker_url", baseUrl()),
            launcherUrl = obj.optString("launcher_url", "${baseUrl()}/colab?code=$code"),
            notebookDownloadUrl = obj.optString("notebook_download_url", "${baseUrl()}/colab/notebook.ipynb?code=$code"),
            colabCreateUrl = obj.optString("colab_create_url", "https://colab.research.google.com/#create=true"),
            oneLiner = obj.optString("one_liner", "")
        )
    }

    suspend fun getStatus(): WorkerStatus = withContext(Dispatchers.IO) {
        val obj = executeJson(authBuilder("/api/status").get().build())
        val p = obj.optJSONObject("progress") ?: JSONObject()
        val status = WorkerStatus(
            workerOnline = obj.optBoolean("worker_online", false),
            gpuName = obj.optString("gpu_name", "Offline"),
            gpuAvailable = obj.optBoolean("gpu_available", false),
            vramTotalMb = obj.optInt("vram_total_mb", 0),
            vramUsedMb = obj.optInt("vram_used_mb", 0),
            vramFreeMb = obj.optInt("vram_free_mb", 0),
            vramTotalGb = obj.optDouble("vram_total_gb", 15.0),
            previewGpu = obj.optBoolean("preview_gpu", true),
            ramTotalGb = obj.optDouble("ram_total_gb", 0.0),
            ramUsedGb = obj.optDouble("ram_used_gb", 0.0),
            diskFreeGb = obj.optDouble("disk_free_gb", 0.0),
            modelId = obj.optString("model_id", "").takeIf { it.isNotBlank() && it != "null" },
            modelCategory = obj.optString("model_category", "").takeIf { it.isNotBlank() && it != "null" },
            modelTask = obj.optString("model_task", "").takeIf { it.isNotBlank() && it != "null" },
            modelStatus = obj.optString("model_status", "offline"),
            modelError = obj.optString("model_error", "").takeIf { it.isNotBlank() && it != "null" },
            use4bit = obj.optBoolean("use_4bit", true),
            progress = ProgressInfo(
                percent = p.optDouble("percent", 0.0).toFloat(),
                downloadedGb = p.optDouble("downloaded_gb", 0.0),
                totalGb = p.optDouble("total_gb", 0.0),
                speedMbps = p.optDouble("speed_mbps", 0.0),
                etaSeconds = p.optInt("eta_seconds", -1),
                phase = p.optString("phase", "offline"),
                message = p.optString("message", "")
            ),
            readyEventId = obj.optInt("ready_event_id", 0),
            readyModelId = obj.optString("ready_model_id", "").takeIf { it.isNotBlank() && it != "null" },
            hfConnected = obj.optBoolean("hf_connected", false),
            hfUsername = obj.optString("hf_username", "")
        )
        if (status.hfConnected && status.hfUsername.isNotBlank()) {
            prefs.hfUsername = status.hfUsername
        }
        status
    }

    private fun parseModels(arr: JSONArray): List<HfModelItem> {
        val list = mutableListOf<HfModelItem>()
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            list.add(
                HfModelItem(
                    repoId = m.optString("repo_id"),
                    name = m.optString("name", m.optString("repo_id")),
                    category = m.optString("category", "text"),
                    task = m.optString("task", "chat"),
                    uncensored = m.optBoolean("uncensored", false),
                    gated = m.optBoolean("gated", false),
                    paramsB = m.optDouble("params_b", 7.0),
                    requiredVramGb = m.optDouble("required_vram_gb", 5.0),
                    gpuVramGb = m.optDouble("gpu_vram_gb", 15.0),
                    diskGb = m.optDouble("disk_gb", 8.0),
                    supports4bit = m.optBoolean("supports_4bit", true),
                    compatible = m.optBoolean("compatible", false),
                    fitStatus = m.optString("fit_status", "red"),
                    fitReason = m.optString("fit_reason", ""),
                    description = m.optString("description", "")
                )
            )
        }
        return list
    }

    suspend fun getCatalog(category: String, uncensoredOnly: Boolean, use4bit: Boolean): CatalogResponse =
        withContext(Dispatchers.IO) {
            val obj = executeJson(
                authBuilder("/api/models/catalog?category=$category&uncensored_only=$uncensoredOnly&use_4bit=$use4bit")
                    .get()
                    .build()
            )
            CatalogResponse(
                gpuName = obj.optString("gpu_name", "Tesla T4 (Preview)"),
                gpuVramGb = obj.optDouble("gpu_vram_gb", 15.0),
                previewGpu = obj.optBoolean("preview_gpu", true),
                use4bit = obj.optBoolean("use_4bit", use4bit),
                models = parseModels(obj.optJSONArray("models") ?: JSONArray())
            )
        }

    suspend fun searchModels(query: String, category: String, use4bit: Boolean): CatalogResponse =
        withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val obj = executeJson(
                authBuilder("/api/models/search?q=$encoded&category=$category&use_4bit=$use4bit")
                    .get()
                    .build()
            )
            CatalogResponse(
                gpuName = obj.optString("gpu_name", "Tesla T4 (Preview)"),
                gpuVramGb = obj.optDouble("gpu_vram_gb", 15.0),
                previewGpu = obj.optBoolean("preview_gpu", true),
                use4bit = obj.optBoolean("use_4bit", use4bit),
                models = parseModels(obj.optJSONArray("models") ?: JSONArray())
            )
        }

    suspend fun loadModel(
        repoId: String,
        category: String,
        task: String,
        use4bit: Boolean
    ) = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("repo_id", repoId.trim())
            .put("category", category)
            .put("task", task)
            .put("use_4bit", use4bit)
        if (prefs.hfToken.isNotBlank()) {
            payload.put("hf_token", prefs.hfToken)
        }
        executeJson(
            authBuilder("/api/models/load")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
        )
    }

    suspend fun unloadModel() = withContext(Dispatchers.IO) {
        executeJson(
            authBuilder("/api/models/unload")
                .post("{}".toRequestBody(jsonMedia))
                .build()
        )
    }

    suspend fun uploadMedia(context: Context, uri: Uri): Pair<String, String> = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        val mime = cr.getType(uri) ?: "application/octet-stream"
        var fileName = "upload_${System.currentTimeMillis()}"
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) fileName = c.getString(idx) ?: fileName
            }
        }
        val bytes = cr.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("Could not read selected file")
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, bytes.toRequestBody(mime.toMediaType()))
            .build()
        val obj = executeJson(authBuilder("/api/media/upload").post(body).build())
        val mediaId = obj.getString("media_id")
        val mediaUrl = obj.optString("url", "${baseUrl()}/api/media/$mediaId")
        Pair(mediaId, mediaUrl)
    }

    suspend fun runInference(
        task: String?,
        prompt: String,
        systemPrompt: String?,
        mediaId: String?,
        mediaType: String?,
        temperature: Float,
        steps: Int,
        width: Int,
        height: Int,
        durationSec: Int
    ): InferResult = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("prompt", prompt)
            .put("temperature", temperature.toDouble())
            .put("steps", steps)
            .put("width", width)
            .put("height", height)
            .put("duration_sec", durationSec)
            .put("max_tokens", 512)
        if (!task.isNullOrBlank()) payload.put("task", task)
        if (!systemPrompt.isNullOrBlank()) payload.put("system_prompt", systemPrompt)
        if (!mediaId.isNullOrBlank()) payload.put("media_id", mediaId)
        if (!mediaType.isNullOrBlank()) payload.put("media_type", mediaType)

        val obj = executeJson(
            authBuilder("/api/infer")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
        )
        val outId = obj.optString("media_id", "").takeIf { it.isNotBlank() && it != "null" }
        val rawUrl = obj.optString("media_url", "").takeIf { it.isNotBlank() && it != "null" }
        val authUrl = if (rawUrl != null && prefs.sessionToken.isNotBlank()) {
            val sep = if (rawUrl.contains("?")) "&" else "?"
            "${rawUrl}${sep}token=${URLEncoder.encode(prefs.sessionToken, "UTF-8")}"
        } else rawUrl

        InferResult(
            model = obj.optString("model", ""),
            task = obj.optString("task", task ?: "chat"),
            text = obj.optString("text", ""),
            mediaId = outId,
            mediaType = obj.optString("media_type", "").takeIf { it.isNotBlank() && it != "null" },
            mediaUrl = authUrl,
            elapsedSec = obj.optDouble("elapsed_sec", 0.0)
        )
    }

    suspend fun listApiKeys(): Pair<String, List<ApiKeyItem>> = withContext(Dispatchers.IO) {
        val obj = executeJson(authBuilder("/api/keys").get().build())
        val v1Url = obj.optString("base_url", "${baseUrl()}/v1")
        val arr = obj.optJSONArray("keys") ?: JSONArray()
        val list = mutableListOf<ApiKeyItem>()
        for (i in 0 until arr.length()) {
            val k = arr.getJSONObject(i)
            list.add(
                ApiKeyItem(
                    id = k.getString("id"),
                    name = k.optString("name", "Key"),
                    keyPrefix = k.optString("key_prefix", "sk-momu-..."),
                    requestsCount = k.optInt("requests_count", 0),
                    revoked = k.optBoolean("revoked", false)
                )
            )
        }
        Pair(v1Url, list)
    }

    suspend fun createApiKey(name: String): ApiKeyItem = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("name", name.ifBlank { "MoMu Key" })
        val obj = executeJson(
            authBuilder("/api/keys")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
        )
        val k = obj.getJSONObject("key_info")
        ApiKeyItem(
            id = k.getString("id"),
            name = k.optString("name", name),
            keyPrefix = k.optString("key_prefix", ""),
            rawKey = k.optString("key", ""),
            requestsCount = 0,
            revoked = false
        )
    }

    suspend fun revokeApiKey(id: String) = withContext(Dispatchers.IO) {
        executeJson(authBuilder("/api/keys/$id/revoke").post("{}".toRequestBody(jsonMedia)).build())
    }

    suspend fun deleteApiKey(id: String) = withContext(Dispatchers.IO) {
        executeJson(authBuilder("/api/keys/$id").delete().build())
    }

    suspend fun downloadBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Download failed: HTTP ${resp.code}")
            resp.body?.bytes() ?: throw IOException("Empty media body")
        }
    }
}
