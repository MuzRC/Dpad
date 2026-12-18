package com.muzrc.dpad.voice

import android.util.Base64
import com.muzrc.dpad.BuildConfig
import com.muzrc.dpad.data.DpadPrefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder

object CloudTranscriber {

    private val NOISE_ONLY_REGEX = Regex(
        """^[\[\(\s]*(silence|senyap|music|muzik|noise|applause|laughter|inaudible|tiada ucapan|blank_audio|no speech|\.+|-+)[\]\)\s]*$""",
        RegexOption.IGNORE_CASE
    )

    fun transcribePcm16(
        provider: String,
        apiKey: String,
        model: String,
        mode: String,
        pcmData: ByteArray,
        sampleRate: Int = 16000
    ): Result<String> {
        if (apiKey.isBlank()) {
            return Result.failure(IllegalStateException("API Key belum ditetapkan."))
        }
        if (pcmData.isEmpty()) {
            return Result.success("")
        }

        val wavBytes = encodePcm16ToWav(pcmData, sampleRate = sampleRate, channels = 1)
        return runCatching {
            val rawText = if (provider == DpadPrefs.PROVIDER_GROQ) {
                callGroqWhisper(apiKey, model, wavBytes)
            } else {
                callGeminiAudio(apiKey, model, mode, wavBytes)
            }
            sanitizeTranscript(rawText)
        }
    }

    fun testConnection(
        provider: String,
        apiKey: String,
        model: String
    ): Result<String> {
        if (apiKey.isBlank()) {
            return Result.failure(IllegalStateException("API Key kosong."))
        }
        return runCatching {
            if (provider == DpadPrefs.PROVIDER_GROQ) {
                testGroqKey(apiKey)
            } else {
                testGeminiKey(apiKey, model)
            }
        }
    }

    private fun callGeminiAudio(
        apiKey: String,
        model: String,
        mode: String,
        wavBytes: ByteArray
    ): String {
        val safeModel = model.trim().ifEmpty { DpadPrefs.DEFAULT_GEMINI_MODEL }
        val encodedKey = URLEncoder.encode(apiKey.trim(), "UTF-8")
        val endpoint =
            "https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent?key=$encodedKey"

        val instruction = if (mode == DpadPrefs.MODE_TRANSLATE_MS) {
            "Dengar klip audio ini dan terjemahkan ucapan manusia kepada Bahasa Melayu yang ringkas dan semula jadi seperti sari kata. " +
                "Pulangkan HANYA teks sari kata tanpa komen, tanpa tanda masa, dan tanpa format markdown. " +
                "Jika tiada ucapan manusia yang jelas atau hanya muzik/bunyi latar, pulangkan teks kosong."
        } else {
            "Transkrip ucapan manusia dalam klip audio ini dengan tepat dalam bahasa asal yang dituturkan (termasuk Bahasa Melayu, Inggeris, atau bahasa lain). " +
                "Pulangkan HANYA teks transkrip tanpa komen, tanpa tanda masa, dan tanpa format markdown. " +
                "Jika tiada ucapan manusia yang jelas atau hanya muzik/bunyi latar, pulangkan teks kosong."
        }

        val audioBase64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

        val parts = JSONArray()
            .put(JSONObject().put("text", instruction))
            .put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "audio/wav")
                        .put("data", audioBase64)
                )
            )

        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.1)
                    .put("maxOutputTokens", 256)
            )
            .toString()

        val responseBody = httpPostJson(endpoint, payload)
        val json = JSONObject(responseBody)
        val candidates = json.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
        val outParts = content.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until outParts.length()) {
            val partText = outParts.optJSONObject(i)?.optString("text", "").orEmpty()
            if (partText.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(partText.trim())
            }
        }
        return sb.toString()
    }

    private fun callGroqWhisper(
        apiKey: String,
        model: String,
        wavBytes: ByteArray
    ): String {
        val safeModel = model.trim().ifEmpty { DpadPrefs.DEFAULT_GROQ_MODEL }
        val boundary = "----DpadAudioBoundary${System.currentTimeMillis()}"
        val endpoint = "https://api.groq.com/openai/v1/audio/transcriptions"

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 25_000
            useCaches = false
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setRequestProperty("User-Agent", "Dpad-Android/${BuildConfig.VERSION_NAME}")
        }

        try {
            DataOutputStream(conn.outputStream).use { out ->
                // Field: model
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"model\"\r\n\r\n")
                out.writeBytes("$safeModel\r\n")

                // Field: response_format
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"response_format\"\r\n\r\n")
                out.writeBytes("json\r\n")

                // Field: temperature
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"temperature\"\r\n\r\n")
                out.writeBytes("0\r\n")

                // Field: file
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"chunk.wav\"\r\n")
                out.writeBytes("Content-Type: audio/wav\r\n\r\n")
                out.write(wavBytes)
                out.writeBytes("\r\n")

                out.writeBytes("--$boundary--\r\n")
                out.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException(extractApiErrorMessage(code, body))
            }
            val json = JSONObject(body)
            return json.optString("text", "")
        } finally {
            conn.disconnect()
        }
    }

    private fun testGeminiKey(apiKey: String, model: String): String {
        val safeModel = model.trim().ifEmpty { DpadPrefs.DEFAULT_GEMINI_MODEL }
        val encodedKey = URLEncoder.encode(apiKey.trim(), "UTF-8")
        val endpoint =
            "https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent?key=$encodedKey"
        val payload = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", "Reply OK only."))
                    )
                )
            )
            .put("generationConfig", JSONObject().put("maxOutputTokens", 8))
            .toString()

        httpPostJson(endpoint, payload)
        return "Gemini ($safeModel)"
    }

    private fun testGroqKey(apiKey: String): String {
        val conn = (URL("https://api.groq.com/openai/v1/models").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 15_000
            useCaches = false
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            setRequestProperty("User-Agent", "Dpad-Android/${BuildConfig.VERSION_NAME}")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException(extractApiErrorMessage(code, body))
            }
            "Groq Whisper"
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(endpoint: String, jsonBody: String): String {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 25_000
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "Dpad-Android/${BuildConfig.VERSION_NAME}")
        }
        return try {
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException(extractApiErrorMessage(code, body))
            }
            body
        } finally {
            conn.disconnect()
        }
    }

    private fun extractApiErrorMessage(httpCode: Int, body: String): String {
        val parsed = runCatching {
            val json = JSONObject(body)
            val errObj = json.optJSONObject("error")
            errObj?.optString("message")?.takeIf { it.isNotBlank() }
        }.getOrNull()
        return if (!parsed.isNullOrBlank()) {
            "HTTP $httpCode: $parsed"
        } else {
            "HTTP $httpCode"
        }
    }

    private fun sanitizeTranscript(raw: String): String {
        val cleaned = raw
            .replace("```", "")
            .replace("\r", "")
            .trim()
        if (cleaned.isEmpty()) return ""
        if (NOISE_ONLY_REGEX.matches(cleaned)) return ""
        return cleaned
    }

    fun encodePcm16ToWav(
        pcmData: ByteArray,
        sampleRate: Int = 16000,
        channels: Int = 1
    ): ByteArray {
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataSize = pcmData.size
        val chunkSize = 36 + dataSize

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        return ByteArrayOutputStream(44 + dataSize).apply {
            write(header)
            write(pcmData)
        }.toByteArray()
    }
}
