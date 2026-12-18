package com.muzrc.dpad.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.muzrc.dpad.data.DpadPrefs
import java.util.Locale

class AndroidSpeechEngine(
    private val context: Context,
    private val languageSetting: String,
    private val onStatus: (String) -> Unit,
    private val onPartialResult: (String) -> Unit,
    private val onFinalResult: (String) -> Unit,
    private val onFatalError: (String) -> Unit
) {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var speechRecognizer: SpeechRecognizer? = null
    private var isRunning = false
    private var consecutiveErrors = 0

    private val restartRunnable = Runnable {
        if (isRunning) {
            startListeningInternal()
        }
    }

    fun start() {
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onFatalError("Perkhidmatan pengecaman suara Android tiada pada peranti ini.")
                return@post
            }
            isRunning = true
            consecutiveErrors = 0
            destroyRecognizerInternal()
            createAndStartRecognizer()
        }
    }

    fun stop() {
        mainHandler.post {
            isRunning = false
            mainHandler.removeCallbacks(restartRunnable)
            destroyRecognizerInternal()
        }
    }

    private fun createAndStartRecognizer() {
        val recognizer = runCatching {
            SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
        }.getOrNull()

        if (recognizer == null) {
            isRunning = false
            onFatalError("Gagal memulakan Android SpeechRecognizer.")
            return
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                consecutiveErrors = 0
                onStatus("Speech Aktif")
            }

            override fun onBeginningOfSpeech() {
                onStatus("Mendengar suara…")
            }

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() = Unit

            override fun onPartialResults(partialResults: Bundle?) {
                if (!isRunning) return
                val text = extractBestText(partialResults)
                if (text.isNotBlank()) {
                    onPartialResult(text)
                }
            }

            override fun onResults(results: Bundle?) {
                if (!isRunning) return
                consecutiveErrors = 0
                val text = extractBestText(results)
                if (text.isNotBlank()) {
                    onFinalResult(text)
                }
                scheduleRestart(180L)
            }

            override fun onError(error: Int) {
                if (!isRunning) return
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        scheduleRestart(280L)
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                        scheduleRestart(650L)
                    }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        isRunning = false
                        onFatalError("Izin mikrofon diperlukan untuk Android SpeechRecognizer.")
                    }
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER -> {
                        consecutiveErrors++
                        if (consecutiveErrors >= 5) {
                            isRunning = false
                            onFatalError("Ralat rangkaian pengecaman suara Android (kod $error).")
                        } else {
                            onStatus("Menyambung semula Speech…")
                            scheduleRestart(900L)
                        }
                    }
                    else -> {
                        consecutiveErrors++
                        if (consecutiveErrors >= 4) {
                            isRunning = false
                            onFatalError("Ralat Android SpeechRecognizer (kod $error).")
                        } else {
                            destroyRecognizerInternal()
                            mainHandler.postDelayed({
                                if (isRunning) createAndStartRecognizer()
                            }, 700L)
                        }
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        speechRecognizer = recognizer
        startListeningInternal()
    }

    private fun startListeningInternal() {
        val recognizer = speechRecognizer ?: return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)

            val langTag = resolveLanguageTag(languageSetting)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag)
        }

        runCatching {
            recognizer.startListening(intent)
        }.onFailure {
            scheduleRestart(600L)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.postDelayed(restartRunnable, delayMs)
    }

    private fun destroyRecognizerInternal() {
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
    }

    private fun extractBestText(bundle: Bundle?): String {
        val list = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        return list?.firstOrNull()?.trim().orEmpty()
    }

    private fun resolveLanguageTag(setting: String): String {
        return when (setting) {
            DpadPrefs.SPEECH_LANG_MS -> "ms-MY"
            DpadPrefs.SPEECH_LANG_EN -> "en-US"
            else -> Locale.getDefault().toLanguageTag().ifBlank { "ms-MY" }
        }
    }
}
