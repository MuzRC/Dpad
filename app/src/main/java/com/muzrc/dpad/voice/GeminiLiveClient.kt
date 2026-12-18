package com.muzrc.dpad.voice

import android.util.Base64
import com.muzrc.dpad.data.DpadPrefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class GeminiLiveClient(
    private val scope: CoroutineScope,
    private val apiKey: String,
    private val model: String,
    private val mode: String,
    private val onStatus: (String) -> Unit,
    private val onPartialDelta: (String) -> Unit,
    private val onTurnCommitted: () -> Unit,
    private val onError: (String, Boolean) -> Unit
) {

    private val stopped = AtomicBoolean(false)
    private val setupReady = AtomicBoolean(false)
    private val reconnectAttempts = AtomicInteger(0)

    @Volatile
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var sessionRefreshJob: Job? = null

    private val isNativeAudioModel: Boolean
        get() = model.contains("native-audio", ignoreCase = true)

    fun start() {
        stopped.set(false)
        reconnectAttempts.set(0)
        openSocket(isReconnect = false)
    }

    fun sendPcm16Audio(pcmBytes: ByteArray) {
        if (stopped.get() || !setupReady.get() || pcmBytes.isEmpty()) return
        val ws = webSocket ?: return
        if (ws.queueSize() > MAX_WS_QUEUE_BYTES) return

        val base64 = Base64.encodeToString(pcmBytes, Base64.NO_WRAP)
        val payload = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "audio",
                JSONObject()
                    .put("mimeType", "audio/pcm;rate=16000")
                    .put("data", base64)
            )
        ).toString()

        ws.send(payload)
    }

    fun stop() {
        stopped.set(true)
        setupReady.set(false)
        reconnectJob?.cancel()
        reconnectJob = null
        sessionRefreshJob?.cancel()
        sessionRefreshJob = null
        runCatching {
            webSocket?.close(1000, "Stopped by user")
        }
        webSocket = null
    }

    private fun openSocket(isReconnect: Boolean) {
        if (stopped.get()) return
        setupReady.set(false)
        sessionRefreshJob?.cancel()

        onStatus(if (isReconnect) "Menyambung semula Live…" else "Menyambung Gemini Live…")

        val safeModel = model.trim().ifEmpty { DpadPrefs.DEFAULT_GEMINI_LIVE_MODEL }
        val wsUrl = buildLiveEndpointUrl(apiKey)
        val request = Request.Builder().url(wsUrl).build()

        val ws = sharedClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (stopped.get()) {
                    webSocket.close(1000, "Stopped")
                    return
                }
                val setupJson = buildSetupJson(safeModel, mode, isNativeAudioModel)
                webSocket.send(setupJson)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerFrame(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerFrame(bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                setupReady.set(false)
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                setupReady.set(false)
                if (stopped.get()) return
                if (isFatalCloseCode(code, reason)) {
                    val detail = reason.ifBlank { "Kod $code" }
                    onError("Gemini Live ditolak ($code): $detail", true)
                } else {
                    scheduleReconnect("Sesi Live terputus ($code), menyambung semula…")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                setupReady.set(false)
                if (stopped.get()) return
                val httpCode = response?.code
                if (httpCode != null && httpCode in listOf(400, 401, 403, 404)) {
                    val msg = response.message.ifBlank { t.localizedMessage ?: "Ralat HTTP $httpCode" }
                    onError("Gemini Live gagal (HTTP $httpCode): $msg", true)
                    return
                }
                val reason = t.localizedMessage?.takeIf { it.isNotBlank() } ?: "Sambungan terputus"
                scheduleReconnect("Live terputus ($reason), cuba sambung…")
            }
        })

        webSocket = ws
    }

    private fun handleServerFrame(rawJson: String) {
        if (stopped.get() || rawJson.isBlank()) return
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return

        if (json.has("setupComplete")) {
            setupReady.set(true)
            reconnectAttempts.set(0)
            onStatus("Live Aktif")
            scheduleProactiveSessionRefresh()
            return
        }

        if (json.has("goAway")) {
            onTurnCommitted()
            scheduleReconnect("Menyegarkan sesi Live…", immediate = true)
            return
        }

        val serverContent = json.optJSONObject("serverContent") ?: return

        val inputTransText = serverContent.optJSONObject("inputTranscription")
            ?.optString("text", "")
            .orEmpty()
        val outputTransText = serverContent.optJSONObject("outputTranscription")
            ?.optString("text", "")
            .orEmpty()
        val modelTurnText = extractModelTurnText(serverContent.optJSONObject("modelTurn"))

        if (mode == DpadPrefs.MODE_TRANSLATE_MS) {
            val delta = when {
                outputTransText.isNotEmpty() -> outputTransText
                modelTurnText.isNotEmpty() -> modelTurnText
                else -> ""
            }
            if (delta.isNotEmpty()) {
                onPartialDelta(delta)
            }
        } else {
            val delta = when {
                inputTransText.isNotEmpty() -> inputTransText
                !isNativeAudioModel && modelTurnText.isNotEmpty() -> modelTurnText
                !isNativeAudioModel && outputTransText.isNotEmpty() -> outputTransText
                else -> ""
            }
            if (delta.isNotEmpty()) {
                onPartialDelta(delta)
            }
        }

        val turnDone = serverContent.optBoolean("turnComplete", false) ||
            serverContent.optBoolean("generationComplete", false) ||
            serverContent.optBoolean("interrupted", false)
        if (turnDone) {
            onTurnCommitted()
        }
    }

    private fun extractModelTurnText(modelTurn: JSONObject?): String {
        if (modelTurn == null) return ""
        val parts = modelTurn.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought", false)) continue
            val text = part.optString("text", "")
            if (text.isNotEmpty()) {
                sb.append(text)
            }
        }
        return sb.toString()
    }

    private fun scheduleProactiveSessionRefresh() {
        sessionRefreshJob?.cancel()
        sessionRefreshJob = scope.launch(Dispatchers.IO) {
            delay(PROACTIVE_REFRESH_MS)
            if (isActive && !stopped.get()) {
                onTurnCommitted()
                runCatching { webSocket?.close(1000, "Proactive refresh") }
                openSocket(isReconnect = true)
            }
        }
    }

    private fun scheduleReconnect(statusMsg: String, immediate: Boolean = false) {
        if (stopped.get()) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch(Dispatchers.IO) {
            val attempt = reconnectAttempts.incrementAndGet()
            if (attempt > MAX_RECONNECT_ATTEMPTS) {
                onError("Gemini Live gagal disambung selepas $MAX_RECONNECT_ATTEMPTS cubaan.", true)
                return@launch
            }
            onStatus(statusMsg)
            runCatching { webSocket?.close(1000, "Reconnecting") }
            webSocket = null
            if (!immediate) {
                val backoffMs = (1000L * attempt).coerceAtMost(5000L)
                delay(backoffMs)
            }
            if (isActive && !stopped.get()) {
                openSocket(isReconnect = true)
            }
        }
    }

    private fun isFatalCloseCode(code: Int, reason: String): Boolean {
        if (code == 1007 || code == 1008 || code == 1003) return true
        val lower = reason.lowercase()
        return lower.contains("api key") ||
            lower.contains("not found") ||
            lower.contains("not supported") ||
            lower.contains("permission") ||
            lower.contains("quota")
    }

    companion object {
        private const val MAX_WS_QUEUE_BYTES = 128L * 1024L
        private const val MAX_RECONNECT_ATTEMPTS = 5
        private const val PROACTIVE_REFRESH_MS = 9L * 60L * 1000L

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build()
        }

        private fun buildLiveEndpointUrl(apiKey: String): String {
            val encodedKey = URLEncoder.encode(apiKey.trim(), "UTF-8")
            return "wss://generativelanguage.googleapis.com/ws/" +
                "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent" +
                "?key=$encodedKey"
        }

        private fun buildSetupJson(
            modelName: String,
            mode: String,
            isNativeAudio: Boolean
        ): String {
            val normalizedModel = if (modelName.startsWith("models/")) {
                modelName
            } else {
                "models/$modelName"
            }

            val instruction = if (mode == DpadPrefs.MODE_TRANSLATE_MS) {
                "Anda adalah penterjemah sari kata langsung (live subtitle translator). " +
                    "Dengar ucapan manusia dalam audio dan terjemahkan secara langsung ke Bahasa Melayu yang ringkas, tepat, dan semula jadi. " +
                    "JANGAN berbual, JANGAN menjawab soalan, dan JANGAN tambah komen atau format markdown. " +
                    "Jika hanya bunyi latar atau muzik tanpa ucapan jelas, diam sahaja."
            } else if (isNativeAudio) {
                "You are a silent live audio listener for real-time captioning. " +
                    "Do not reply, do not converse, and do not add commentary."
            } else {
                "Transkrip ucapan manusia dalam strim audio ini dengan tepat dalam bahasa asal yang dituturkan. " +
                    "Pulangkan HANYA teks sari kata tanpa komen, tanpa tanda masa, dan tanpa format markdown. " +
                    "Jika tiada ucapan manusia yang jelas, diam sahaja."
            }

            val genConfig = JSONObject()
                .put(
                    "responseModalities",
                    JSONArray().put(if (isNativeAudio) "AUDIO" else "TEXT")
                )
                .put("temperature", 0.1)

            val setupObj = JSONObject()
                .put("model", normalizedModel)
                .put("generationConfig", genConfig)
                .put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", instruction))
                    )
                )
                .put("inputAudioTranscription", JSONObject())

            if (isNativeAudio) {
                setupObj.put("outputAudioTranscription", JSONObject())
            }

            return JSONObject().put("setup", setupObj).toString()
        }

        suspend fun testHandshake(apiKey: String, model: String): Result<String> {
            if (apiKey.isBlank()) {
                return Result.failure(IllegalStateException("API Key kosong."))
            }
            val safeModel = model.trim().ifEmpty { DpadPrefs.DEFAULT_GEMINI_LIVE_MODEL }
            val isNative = safeModel.contains("native-audio", ignoreCase = true)
            val deferred = CompletableDeferred<Result<String>>()
            val request = Request.Builder().url(buildLiveEndpointUrl(apiKey)).build()

            val wsRef = sharedClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(buildSetupJson(safeModel, DpadPrefs.MODE_TRANSCRIBE, isNative))
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    checkSetupFrame(webSocket, text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    checkSetupFrame(webSocket, bytes.utf8())
                }

                private fun checkSetupFrame(webSocket: WebSocket, raw: String) {
                    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
                    if (json.has("setupComplete")) {
                        if (!deferred.isCompleted) {
                            deferred.complete(Result.success("Gemini Live WS ($safeModel)"))
                        }
                        webSocket.close(1000, "Handshake test OK")
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!deferred.isCompleted) {
                        val detail = reason.ifBlank { "Kod $code" }
                        deferred.complete(
                            Result.failure(IllegalStateException("Live WS ditutup ($code): $detail"))
                        )
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!deferred.isCompleted) {
                        val codePart = response?.code?.let { "HTTP $it: " }.orEmpty()
                        val msg = response?.message?.takeIf { it.isNotBlank() }
                            ?: t.localizedMessage
                            ?: "Ralat sambungan WebSocket"
                        deferred.complete(Result.failure(IllegalStateException("$codePart$msg")))
                    }
                }
            })

            return try {
                withTimeout(10_000L) {
                    deferred.await()
                }
            } catch (e: Exception) {
                runCatching { wsRef.cancel() }
                Result.failure(IllegalStateException("Tamat masa sambungan Gemini Live WebSocket."))
            }
        }
    }
}
