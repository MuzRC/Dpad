package com.muzrc.dpad.voice

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.muzrc.dpad.R
import com.muzrc.dpad.data.DpadPrefs

class MediaProjectionRequestActivity : AppCompatActivity() {

    private var requestedSource: String = DpadPrefs.SOURCE_MIC

    private val requestAudioPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

        if (!micGranted) {
            Toast.makeText(this, getString(R.string.voice_perm_mic_denied), Toast.LENGTH_LONG).show()
            finish()
            return@registerForActivityResult
        }

        proceedAfterMicPermission()
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            VoiceTranscriptService.startAppAudio(this, result.resultCode, data)
        } else {
            Toast.makeText(
                this,
                getString(R.string.voice_perm_projection_denied),
                Toast.LENGTH_SHORT
            ).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = DpadPrefs(this)
        requestedSource = intent.getStringExtra(EXTRA_SOURCE) ?: prefs.transcriptSource

        if (prefs.getActiveApiKey().isBlank()) {
            Toast.makeText(this, getString(R.string.toast_api_key_missing), Toast.LENGTH_LONG).show()
            finish()
            return
        }

        if (requestedSource == DpadPrefs.SOURCE_APP_AUDIO &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        ) {
            Toast.makeText(
                this,
                getString(R.string.voice_app_audio_requires_q),
                Toast.LENGTH_LONG
            ).show()
            finish()
            return
        }

        val permsToAsk = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permsToAsk.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permsToAsk.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (permsToAsk.isNotEmpty()) {
            requestAudioPermLauncher.launch(permsToAsk.toTypedArray())
        } else {
            proceedAfterMicPermission()
        }
    }

    private fun proceedAfterMicPermission() {
        if (requestedSource == DpadPrefs.SOURCE_APP_AUDIO) {
            val pm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(pm.createScreenCaptureIntent())
        } else {
            VoiceTranscriptService.startMic(this)
            finish()
        }
    }

    companion object {
        private const val EXTRA_SOURCE = "extra_source"

        fun launch(context: Context, source: String) {
            val intent = Intent(context, MediaProjectionRequestActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(EXTRA_SOURCE, source)
            }
            context.startActivity(intent)
        }
    }
}
