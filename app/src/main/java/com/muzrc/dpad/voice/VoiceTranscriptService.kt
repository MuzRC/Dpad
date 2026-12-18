package com.muzrc.dpad.voice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.muzrc.dpad.MainActivity
import com.muzrc.dpad.R
import com.muzrc.dpad.data.DpadPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

class VoiceTranscriptService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var prefs: DpadPrefs
    private lateinit var notificationManager: NotificationManager

    private var captureJob: Job? = null
    private var senderJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var mediaProjection: MediaProjection? = null
    private var chunkChannel: Channel<ByteArray>? = null

    private var geminiLiveClient: GeminiLiveClient? = null
    private var androidSpeechEngine: AndroidSpeechEngine? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopEverything()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = DpadPrefs(this)
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_START_MIC -> {
                if (!hasRecordAudioPermission()) {
                    TranscriptStateHolder.setError(getString(R.string.voice_perm_mic_denied))
                    stopEverything()
                    return START_NOT_STICKY
                }
                val engine = resolveRunnableEngine(DpadPrefs.SOURCE_MIC)
                if (engine != DpadPrefs.ENGINE_SPEECH_RECOGNIZER && prefs.getActiveApiKey().isBlank()) {
                    TranscriptStateHolder.setError(getString(R.string.toast_api_key_missing))
                    stopEverything()
                    return START_NOT_STICKY
                }
                startForegroundForSource(DpadPrefs.SOURCE_MIC, engine)
                startPipelineForEngine(engine, DpadPrefs.SOURCE_MIC, projection = null)
            }
            ACTION_START_APP_AUDIO -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    TranscriptStateHolder.setError(getString(R.string.voice_app_audio_requires_q))
                    stopEverything()
                    return START_NOT_STICKY
                }
                if (!hasRecordAudioPermission()) {
                    TranscriptStateHolder.setError(getString(R.string.voice_perm_mic_denied))
                    stopEverything()
                    return START_NOT_STICKY
                }
                val engine = resolveRunnableEngine(DpadPrefs.SOURCE_APP_AUDIO)
                if (prefs.getActiveApiKey().isBlank()) {
                    TranscriptStateHolder.setError(getString(R.string.toast_api_key_missing))
                    stopEverything()
                    return START_NOT_STICKY
                }

                val resultCode = intent.getIntExtra(EXTRA_PROJECTION_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    TranscriptStateHolder.setError(getString(R.string.voice_perm_projection_denied))
                    stopEverything()
                    return START_NOT_STICKY
                }

                // Android 14+ WAJIB: Mula foreground service mediaProjection SEBELUM getMediaProjection
                startForegroundForSource(DpadPrefs.SOURCE_APP_AUDIO, engine)

                val pm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val projection = runCatching { pm.getMediaProjection(resultCode, resultData) }.getOrNull()
                if (projection == null) {
                    TranscriptStateHolder.setError(getString(R.string.voice_perm_projection_denied))
                    stopEverything()
                    return START_NOT_STICKY
                }

                mediaProjection = projection
                projection.registerCallback(projectionCallback, mainHandler)
                startPipelineForEngine(engine, DpadPrefs.SOURCE_APP_AUDIO, projection = projection)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cleanupAudioAndJobs()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun resolveRunnableEngine(source: String): String {
        val preferred = prefs.resolveEffectiveEngine(source, prefs.transcriptMode)
        if (preferred == DpadPrefs.ENGINE_SPEECH_RECOGNIZER &&
            !SpeechRecognizer.isRecognitionAvailable(this)
        ) {
            if (prefs.cloudProvider == DpadPrefs.PROVIDER_GEMINI && prefs.geminiApiKey.isNotBlank()) {
                return DpadPrefs.ENGINE_GEMINI_LIVE
            }
        }
        return preferred
    }

    private fun startForegroundForSource(source: String, engine: String) {
        val notif = buildNotification(source, engine)
        val fgsType = when {
            source == DpadPrefs.SOURCE_APP_AUDIO && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            source == DpadPrefs.SOURCE_MIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            else -> 0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
    }

    private fun startPipelineForEngine(
        engine: String,
        source: String,
        projection: MediaProjection?
    ) {
        when (engine) {
            DpadPrefs.ENGINE_SPEECH_RECOGNIZER -> startSpeechRecognizerPipeline(source)
            DpadPrefs.ENGINE_GEMINI_LIVE -> startGeminiLivePipeline(source, projection)
            else -> startRestChunkPipeline(source, projection)
        }
    }

    private fun startSpeechRecognizerPipeline(source: String) {
        cleanupAudioAndJobs(keepProjection = false)

        TranscriptStateHolder.setRunning(
            running = true,
            source = source,
            engineLabel = getString(R.string.engine_badge_speech)
        )
        TranscriptStateHolder.setStatusDetail(getString(R.string.caption_status_speech_ready))

        val speech = AndroidSpeechEngine(
            context = this,
            languageSetting = prefs.speechLanguage,
            onStatus = { statusText ->
                TranscriptStateHolder.setStatusDetail(statusText)
            },
            onPartialResult = { partial ->
                TranscriptStateHolder.setLivePartial(partial)
            },
            onFinalResult = { finalText ->
                val committed = TranscriptStateHolder.commitLivePartial(finalText)
                if (committed.isNotBlank() && prefs.autoCopyTranscript) {
                    copyToClipboard(committed)
                }
            },
            onFatalError = { errorMsg ->
                TranscriptStateHolder.setError(errorMsg)
                stopEverything()
            }
        )

        androidSpeechEngine = speech
        speech.start()
    }

    private fun startGeminiLivePipeline(source: String, projection: MediaProjection?) {
        cleanupAudioAndJobs(keepProjection = true)

        val record = buildAudioRecord(source, projection)
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            TranscriptStateHolder.setError("Gagal memulakan perakam audio sistem.")
            stopEverything()
            return
        }

        audioRecord = record
        TranscriptStateHolder.setRunning(
            running = true,
            source = source,
            engineLabel = getString(R.string.engine_badge_live)
        )

        val liveClient = GeminiLiveClient(
            scope = serviceScope,
            apiKey = prefs.geminiApiKey,
            model = prefs.geminiLiveModel,
            mode = prefs.transcriptMode,
            onStatus = { statusText ->
                TranscriptStateHolder.setStatusDetail(statusText)
            },
            onPartialDelta = { delta ->
                val flushed = TranscriptStateHolder.appendLivePartialDelta(delta)
                if (!flushed.isNullOrBlank() && prefs.autoCopyTranscript) {
                    copyToClipboard(flushed)
                }
            },
            onTurnCommitted = {
                val committed = TranscriptStateHolder.commitLivePartial()
                if (committed.isNotBlank() && prefs.autoCopyTranscript) {
                    copyToClipboard(committed)
                }
            },
            onError = { errMsg, isFatal ->
                TranscriptStateHolder.setError(errMsg)
                if (isFatal) {
                    stopEverything()
                }
            }
        )

        geminiLiveClient = liveClient
        liveClient.start()

        captureJob = serviceScope.launch {
            try {
                record.startRecording()
                val frameSamples = SAMPLE_RATE / 10
                val shortBuf = ShortArray(frameSamples)

                while (isActive) {
                    val read = record.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) continue

                    val pcmBytes = shortsToLittleEndianBytes(shortBuf, read)
                    liveClient.sendPcm16Audio(pcmBytes)
                }
            } catch (_: CancellationException) {
                // Dihentikan oleh pengguna
            } catch (e: Exception) {
                TranscriptStateHolder.setError(
                    e.localizedMessage?.takeIf { it.isNotBlank() } ?: "Ralat tangkapan audio."
                )
            }
        }
    }

    private fun startRestChunkPipeline(source: String, projection: MediaProjection?) {
        cleanupAudioAndJobs(keepProjection = true)

        val record = buildAudioRecord(source, projection)
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            TranscriptStateHolder.setError("Gagal memulakan perakam audio sistem.")
            stopEverything()
            return
        }

        audioRecord = record
        TranscriptStateHolder.setRunning(
            running = true,
            source = source,
            engineLabel = getString(R.string.engine_badge_rest)
        )

        val channel = Channel<ByteArray>(
            capacity = 2,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        chunkChannel = channel

        senderJob = serviceScope.launch {
            for (pcmChunk in channel) {
                if (!isActive) break
                TranscriptStateHolder.setProcessing(true)
                val res = CloudTranscriber.transcribePcm16(
                    provider = prefs.cloudProvider,
                    apiKey = prefs.getActiveApiKey(),
                    model = prefs.getActiveModel(),
                    mode = prefs.transcriptMode,
                    pcmData = pcmChunk,
                    sampleRate = SAMPLE_RATE
                )
                TranscriptStateHolder.setProcessing(false)
                res.onSuccess { text ->
                    if (text.isNotBlank()) {
                        TranscriptStateHolder.appendTranscript(text)
                        if (prefs.autoCopyTranscript) {
                            copyToClipboard(text)
                        }
                    }
                }.onFailure { err ->
                    val msg = err.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: "Ralat API transkrip awan."
                    TranscriptStateHolder.setError(msg)
                }
            }
        }

        captureJob = serviceScope.launch {
            try {
                record.startRecording()
                val frameSamples = SAMPLE_RATE / 10
                val shortBuf = ShortArray(frameSamples)
                val segmentBytes = ByteArrayOutputStream()

                var hasSpeech = false
                var speechFrames = 0
                var silenceFramesAfterSpeech = 0
                val rmsThreshold = if (source == DpadPrefs.SOURCE_APP_AUDIO) {
                    VAD_THRESHOLD_APP_AUDIO
                } else {
                    VAD_THRESHOLD_MIC
                }

                while (isActive) {
                    val read = record.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) continue

                    val rms = computeRms(shortBuf, read)
                    val maxFrames = (prefs.transcriptChunkSeconds.coerceIn(2, 8)) * 10

                    if (rms >= rmsThreshold) {
                        hasSpeech = true
                        silenceFramesAfterSpeech = 0
                        speechFrames++
                        appendShortsLittleEndian(segmentBytes, shortBuf, read)
                    } else if (hasSpeech) {
                        silenceFramesAfterSpeech++
                        speechFrames++
                        appendShortsLittleEndian(segmentBytes, shortBuf, read)
                    }

                    val reachedPauseEnd = hasSpeech &&
                        speechFrames >= MIN_SPEECH_FRAMES &&
                        silenceFramesAfterSpeech >= SILENCE_CUTOFF_FRAMES
                    val reachedMaxChunk = hasSpeech && speechFrames >= maxFrames

                    if (reachedPauseEnd || reachedMaxChunk) {
                        val payload = segmentBytes.toByteArray()
                        segmentBytes.reset()
                        hasSpeech = false
                        speechFrames = 0
                        silenceFramesAfterSpeech = 0

                        if (payload.size >= MIN_PCM_BYTES) {
                            channel.trySend(payload)
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Dihentikan oleh pengguna
            } catch (e: Exception) {
                TranscriptStateHolder.setError(
                    e.localizedMessage?.takeIf { it.isNotBlank() } ?: "Ralat tangkapan audio."
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun buildAudioRecord(source: String, projection: MediaProjection?): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE * 2)

        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        return runCatching {
            if (source == DpadPrefs.SOURCE_APP_AUDIO &&
                projection != null &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            ) {
                val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()

                AudioRecord.Builder()
                    .setAudioFormat(audioFormat)
                    .setBufferSizeInBytes(minBuf * 2)
                    .setAudioPlaybackCaptureConfig(config)
                    .build()
            } else {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(audioFormat)
                    .setBufferSizeInBytes(minBuf * 2)
                    .build()
            }
        }.getOrNull()
    }

    private fun cleanupAudioAndJobs(keepProjection: Boolean = false) {
        captureJob?.cancel()
        captureJob = null
        senderJob?.cancel()
        senderJob = null
        chunkChannel?.close()
        chunkChannel = null

        androidSpeechEngine?.stop()
        androidSpeechEngine = null

        geminiLiveClient?.stop()
        geminiLiveClient = null

        runCatching {
            audioRecord?.stop()
        }
        runCatching {
            audioRecord?.release()
        }
        audioRecord = null

        if (!keepProjection) {
            runCatching {
                mediaProjection?.unregisterCallback(projectionCallback)
                mediaProjection?.stop()
            }
            mediaProjection = null
        }
    }

    private fun stopEverything() {
        TranscriptStateHolder.commitLivePartial()
        cleanupAudioAndJobs(keepProjection = false)
        TranscriptStateHolder.setRunning(false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun computeRms(buffer: ShortArray, count: Int): Double {
        var sum = 0.0
        for (i in 0 until count) {
            val v = buffer[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / count.coerceAtLeast(1))
    }

    private fun appendShortsLittleEndian(out: ByteArrayOutputStream, buf: ShortArray, count: Int) {
        for (i in 0 until count) {
            val s = buf[i].toInt()
            out.write(s and 0xFF)
            out.write((s shr 8) and 0xFF)
        }
    }

    private fun shortsToLittleEndianBytes(buf: ShortArray, count: Int): ByteArray {
        val out = ByteArray(count * 2)
        for (i in 0 until count) {
            val s = buf[i].toInt()
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun copyToClipboard(text: String) {
        mainHandler.post {
            runCatching {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Dpad Transcript", text))
            }
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_VOICE,
            getString(R.string.notif_channel_voice_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_voice_desc)
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(source: String, engine: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val openPending = PendingIntent.getActivity(
            this,
            3001,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, VoiceTranscriptService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            3002,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sourceLabel = if (source == DpadPrefs.SOURCE_APP_AUDIO) {
            getString(R.string.source_app_audio)
        } else {
            getString(R.string.source_mic)
        }
        val engineTag = when (engine) {
            DpadPrefs.ENGINE_SPEECH_RECOGNIZER -> getString(R.string.engine_badge_speech)
            DpadPrefs.ENGINE_GEMINI_LIVE -> getString(R.string.engine_badge_live)
            else -> getString(R.string.engine_badge_rest)
        }

        return NotificationCompat.Builder(this, CHANNEL_VOICE)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.notif_voice_title, "$sourceLabel • $engineTag"))
            .setContentText(getString(R.string.notif_voice_body))
            .setContentIntent(openPending)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, getString(R.string.btn_stop), stopPending)
            .build()
    }

    companion object {
        const val ACTION_START_MIC = "com.muzrc.dpad.action.VOICE_START_MIC"
        const val ACTION_START_APP_AUDIO = "com.muzrc.dpad.action.VOICE_START_APP_AUDIO"
        const val ACTION_STOP = "com.muzrc.dpad.action.VOICE_STOP"

        const val EXTRA_PROJECTION_CODE = "extra_projection_code"
        const val EXTRA_PROJECTION_DATA = "extra_projection_data"

        private const val CHANNEL_VOICE = "dpad_voice_transcript"
        private const val NOTIF_ID = 4201
        private const val SAMPLE_RATE = 16000
        private const val VAD_THRESHOLD_MIC = 340.0
        private const val VAD_THRESHOLD_APP_AUDIO = 180.0
        private const val MIN_SPEECH_FRAMES = 6
        private const val SILENCE_CUTOFF_FRAMES = 6
        private const val MIN_PCM_BYTES = 16000

        fun startMic(context: Context) {
            val intent = Intent(context.applicationContext, VoiceTranscriptService::class.java).apply {
                action = ACTION_START_MIC
            }
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun startAppAudio(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context.applicationContext, VoiceTranscriptService::class.java).apply {
                action = ACTION_START_APP_AUDIO
                putExtra(EXTRA_PROJECTION_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, data)
            }
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, VoiceTranscriptService::class.java).apply {
                action = ACTION_STOP
            }
            context.applicationContext.startService(intent)
        }
    }
}
