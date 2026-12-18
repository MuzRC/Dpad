package com.muzrc.dpad

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.muzrc.dpad.data.DpadPrefs
import com.muzrc.dpad.databinding.ActivityMainBinding
import com.muzrc.dpad.service.DpadAccessibilityService
import com.muzrc.dpad.ui.AppPickerDialog
import com.muzrc.dpad.updater.InstallLaunchResult
import com.muzrc.dpad.updater.UpdateInfo
import com.muzrc.dpad.updater.UpdateManager
import com.muzrc.dpad.updater.UpdateState
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: DpadPrefs

    private var isUpdatingUiFromState = false
    private var pendingDownloadAfterNotifPerm: UpdateInfo? = null
    private var autoInstallHandledForPath: String? = null

    private val requestNotificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        val pendingInfo = pendingDownloadAfterNotifPerm
        pendingDownloadAfterNotifPerm = null
        if (pendingInfo != null) {
            UpdateManager.startBackgroundDownload(this, pendingInfo)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = DpadPrefs(this)

        setupStaticInfo()
        setupRemoteControls()
        setupAppearanceSliders()
        setupAutoShowControls()
        setupUpdaterControls()
        observeUpdateState()

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        UpdateManager.isMainActivityInForeground = true
        DpadAccessibilityService.onStateChangedListener = {
            runOnUiThread { refreshServiceAndSwitchUi() }
        }
        refreshServiceAndSwitchUi()
        refreshSelectedAppsSummary()
        checkPendingAutoInstallOnResume()
    }

    override fun onPause() {
        UpdateManager.isMainActivityInForeground = false
        DpadAccessibilityService.onStateChangedListener = null
        super.onPause()
    }

    private fun setupStaticInfo() {
        binding.tvVersion.text = getString(
            R.string.version_format,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        binding.tvAndroidStatus.text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getString(R.string.android_supported_dpad)
        } else {
            getString(R.string.android_limited_dpad)
        }
        binding.btnOpenAccessibility.setOnClickListener {
            openAccessibilitySettings()
        }
    }

    private fun setupRemoteControls() {
        binding.switchOverlay.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUiFromState) return@setOnCheckedChangeListener
            if (isChecked && !DpadAccessibilityService.isRunning) {
                Toast.makeText(
                    this,
                    getString(R.string.accessibility_needed_toast),
                    Toast.LENGTH_LONG
                ).show()
                isUpdatingUiFromState = true
                binding.switchOverlay.isChecked = false
                isUpdatingUiFromState = false
                openAccessibilitySettings()
                return@setOnCheckedChangeListener
            }
            if (!DpadAccessibilityService.setOverlayEnabled(isChecked)) {
                prefs.isOverlayEnabled = isChecked
            }
        }

        binding.switchMinimized.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUiFromState) return@setOnCheckedChangeListener
            prefs.isMinimized = isChecked
        }

        binding.btnResetPosition.setOnClickListener {
            prefs.overlayX = 40
            prefs.overlayY = 260
            if (DpadAccessibilityService.isOverlayCurrentlyVisible) {
                DpadAccessibilityService.setOverlayEnabled(false)
                DpadAccessibilityService.setOverlayEnabled(true)
            }
            Toast.makeText(this, getString(R.string.toast_position_reset), Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupAppearanceSliders() {
        val initialScale = prefs.overlayScalePercent.coerceIn(65, 145)
        val initialAlpha = prefs.overlayAlphaPercent.coerceIn(30, 100)
        val initialRepeat = snapToStep(prefs.autoRepeatIntervalMs.toInt(), 60, 300, 10)

        binding.sliderSize.value = initialScale.toFloat()
        binding.tvSizeLabel.text = getString(R.string.label_remote_size, initialScale)
        binding.sliderSize.addOnChangeListener { _, value, fromUser ->
            val intVal = value.roundToInt().coerceIn(65, 145)
            binding.tvSizeLabel.text = getString(R.string.label_remote_size, intVal)
            if (fromUser) {
                prefs.overlayScalePercent = intVal
            }
        }

        binding.sliderAlpha.value = initialAlpha.toFloat()
        binding.tvAlphaLabel.text = getString(R.string.label_remote_alpha, initialAlpha)
        binding.sliderAlpha.addOnChangeListener { _, value, fromUser ->
            val intVal = value.roundToInt().coerceIn(30, 100)
            binding.tvAlphaLabel.text = getString(R.string.label_remote_alpha, intVal)
            if (fromUser) {
                prefs.overlayAlphaPercent = intVal
            }
        }

        binding.sliderRepeat.value = initialRepeat.toFloat()
        binding.tvRepeatLabel.text = getString(R.string.label_repeat_speed, initialRepeat)
        binding.sliderRepeat.addOnChangeListener { _, value, fromUser ->
            val intVal = snapToStep(value.roundToInt(), 60, 300, 10)
            binding.tvRepeatLabel.text = getString(R.string.label_repeat_speed, intVal)
            if (fromUser) {
                prefs.autoRepeatIntervalMs = intVal.toLong()
            }
        }

        binding.switchShowVolume.isChecked = prefs.showVolumeButtons
        binding.switchShowVolume.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingUiFromState) {
                prefs.showVolumeButtons = isChecked
            }
        }

        binding.switchHaptic.isChecked = prefs.hapticFeedbackEnabled
        binding.switchHaptic.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingUiFromState) {
                prefs.hapticFeedbackEnabled = isChecked
            }
        }
    }

    private fun setupAutoShowControls() {
        binding.switchAutoShow.isChecked = prefs.autoShowMode
        binding.switchAutoShow.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUiFromState) return@setOnCheckedChangeListener
            prefs.autoShowMode = isChecked
            if (isChecked && prefs.targetPackages.isEmpty()) {
                openAppPicker()
            }
        }

        binding.btnPickApps.setOnClickListener {
            openAppPicker()
        }
    }

    private fun openAppPicker() {
        AppPickerDialog.show(
            context = this,
            scope = lifecycleScope,
            initiallySelected = prefs.targetPackages
        ) { selectedSet ->
            prefs.targetPackages = selectedSet
            refreshSelectedAppsSummary()
        }
    }

    private fun refreshSelectedAppsSummary() {
        val count = prefs.targetPackages.size
        binding.tvSelectedAppsSummary.text = if (count == 0) {
            getString(R.string.auto_show_none_selected)
        } else {
            getString(R.string.auto_show_count_selected, count)
        }
    }

    private fun refreshServiceAndSwitchUi() {
        val active = DpadAccessibilityService.isRunning
        val colorRes = if (active) R.color.accent_ok else R.color.status_warn
        val color = ContextCompat.getColor(this, colorRes)

        binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(color)
        binding.tvServiceStatus.setTextColor(color)
        binding.tvServiceStatus.text = getString(
            if (active) R.string.status_service_active else R.string.status_service_inactive
        )

        isUpdatingUiFromState = true
        binding.switchOverlay.isChecked = active && (
            DpadAccessibilityService.isOverlayCurrentlyVisible || prefs.isOverlayEnabled
        )
        binding.switchMinimized.isChecked = prefs.isMinimized
        binding.switchAutoShow.isChecked = prefs.autoShowMode
        isUpdatingUiFromState = false
    }

    // --- In-App Manual Updater (Peraturan 8) ---

    private fun setupUpdaterControls() {
        binding.btnUpdateAction.setOnClickListener {
            when (val current = UpdateManager.state.value) {
                is UpdateState.Idle,
                is UpdateState.UpToDate -> {
                    triggerManualUpdateCheck()
                }
                is UpdateState.Checking -> Unit
                is UpdateState.UpdateAvailable -> {
                    startDownloadWithPermissionCheck(current.info)
                }
                is UpdateState.Downloading -> {
                    UpdateManager.cancelDownload(this)
                }
                is UpdateState.ReadyToInstall -> {
                    triggerSafeInstall(File(current.apkPath), current.info)
                }
                is UpdateState.Installing -> {
                    triggerSafeInstall(File(current.apkPath), current.info)
                }
                is UpdateState.Error -> {
                    val retry = current.retryInfo
                    if (retry != null) {
                        startDownloadWithPermissionCheck(retry)
                    } else {
                        triggerManualUpdateCheck()
                    }
                }
            }
        }

        binding.btnUpdateSecondary.setOnClickListener {
            triggerManualUpdateCheck()
        }
    }

    private fun observeUpdateState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                UpdateManager.state.collect { state ->
                    renderUpdateState(state)
                }
            }
        }
    }

    private fun renderUpdateState(state: UpdateState) {
        when (state) {
            is UpdateState.Idle -> {
                binding.tvUpdateStatus.text = getString(R.string.updater_idle_desc)
                binding.tvReleaseNotes.visibility = View.GONE
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_check_update)
                binding.btnUpdateSecondary.visibility = View.GONE
            }
            is UpdateState.Checking -> {
                binding.tvUpdateStatus.text = getString(R.string.updater_checking)
                binding.tvReleaseNotes.visibility = View.GONE
                binding.progressUpdate.visibility = View.VISIBLE
                binding.progressUpdate.isIndeterminate = true
                binding.btnUpdateAction.isEnabled = false
                binding.btnUpdateAction.text = getString(R.string.btn_check_update)
                binding.btnUpdateSecondary.visibility = View.GONE
            }
            is UpdateState.UpToDate -> {
                binding.tvUpdateStatus.text = getString(R.string.updater_up_to_date, state.currentVersion)
                binding.tvReleaseNotes.visibility = View.GONE
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_check_update)
                binding.btnUpdateSecondary.visibility = View.GONE
            }
            is UpdateState.UpdateAvailable -> {
                binding.tvUpdateStatus.text = getString(
                    R.string.updater_available_title,
                    state.info.latestVersion,
                    state.info.versionCode
                )
                showReleaseNotes(state.info.releaseNotes)
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_download_install)
                binding.btnUpdateSecondary.visibility = View.VISIBLE
                binding.btnUpdateSecondary.text = getString(R.string.btn_check_update)
            }
            is UpdateState.Downloading -> {
                val sizeStr = if (state.totalBytes > 0L) {
                    "${UpdateManager.formatBytes(state.downloadedBytes)} / ${UpdateManager.formatBytes(state.totalBytes)}"
                } else {
                    UpdateManager.formatBytes(state.downloadedBytes)
                }
                binding.tvUpdateStatus.text = if (state.totalBytes > 0L) {
                    getString(
                        R.string.updater_downloading_progress,
                        state.info.latestVersion,
                        state.progressPercent,
                        sizeStr
                    )
                } else {
                    getString(
                        R.string.updater_downloading_indeterminate,
                        state.info.latestVersion,
                        sizeStr
                    )
                }
                showReleaseNotes(state.info.releaseNotes)
                binding.progressUpdate.visibility = View.VISIBLE
                if (state.totalBytes > 0L) {
                    binding.progressUpdate.isIndeterminate = false
                    binding.progressUpdate.setProgressCompat(state.progressPercent, true)
                } else {
                    binding.progressUpdate.isIndeterminate = true
                }
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_cancel_download)
                binding.btnUpdateSecondary.visibility = View.GONE
            }
            is UpdateState.ReadyToInstall -> {
                binding.tvUpdateStatus.text = getString(
                    R.string.updater_ready_to_install,
                    state.info.latestVersion
                )
                showReleaseNotes(state.info.releaseNotes)
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_install_now)
                binding.btnUpdateSecondary.visibility = View.VISIBLE
                binding.btnUpdateSecondary.text = getString(R.string.btn_check_update)

                if (autoInstallHandledForPath != state.apkPath && UpdateManager.isMainActivityInForeground) {
                    autoInstallHandledForPath = state.apkPath
                    triggerSafeInstall(File(state.apkPath), state.info)
                }
            }
            is UpdateState.Installing -> {
                binding.tvUpdateStatus.text = getString(
                    R.string.updater_launching_installer,
                    state.info.latestVersion
                )
                showReleaseNotes(state.info.releaseNotes)
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_install_now)
                binding.btnUpdateSecondary.visibility = View.VISIBLE
                binding.btnUpdateSecondary.text = getString(R.string.btn_check_update)
            }
            is UpdateState.Error -> {
                binding.tvUpdateStatus.text = getString(R.string.updater_error_format, state.message)
                binding.tvReleaseNotes.visibility = View.GONE
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_retry)
                binding.btnUpdateSecondary.visibility = View.GONE
            }
        }
    }

    private fun showReleaseNotes(notes: String) {
        if (notes.isBlank()) {
            binding.tvReleaseNotes.visibility = View.GONE
        } else {
            binding.tvReleaseNotes.visibility = View.VISIBLE
            binding.tvReleaseNotes.text = notes
        }
    }

    private fun triggerManualUpdateCheck() {
        autoInstallHandledForPath = null
        lifecycleScope.launch {
            UpdateManager.checkForUpdate(this@MainActivity)
        }
    }

    private fun startDownloadWithPermissionCheck(info: UpdateInfo) {
        autoInstallHandledForPath = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingDownloadAfterNotifPerm = info
                requestNotificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        UpdateManager.startBackgroundDownload(this, info)
    }

    private fun triggerSafeInstall(apkFile: File, info: UpdateInfo) {
        val result = UpdateManager.launchApkInstallerSafely(this, apkFile, info)
        if (result == InstallLaunchResult.NEED_UNKNOWN_SOURCES_PERMISSION) {
            promptUnknownSourcesPermission()
        }
    }

    private fun promptUnknownSourcesPermission() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.updater_perm_unknown_sources_title)
            .setMessage(R.string.updater_perm_unknown_sources_msg)
            .setPositiveButton(R.string.btn_open_settings) { _, _ ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                    runCatching { startActivity(intent) }
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_AUTO_INSTALL, false) == true) {
            intent.removeExtra(EXTRA_AUTO_INSTALL)
            UpdateManager.setAutoInstallPending(this, true)
            autoInstallHandledForPath = null
        }
    }

    private fun checkPendingAutoInstallOnResume() {
        val pending = UpdateManager.restorePendingUpdateIfValid(this) ?: return
        val (info, file) = pending
        if (UpdateManager.isAutoInstallPending(this) && UpdateManager.canRequestPackageInstalls(this)) {
            autoInstallHandledForPath = file.absolutePath
            triggerSafeInstall(file, info)
        }
    }

    private fun openAccessibilitySettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    private fun snapToStep(value: Int, min: Int, max: Int, step: Int): Int {
        val clamped = value.coerceIn(min, max)
        val steps = ((clamped - min).toFloat() / step).roundToInt()
        return (min + steps * step).coerceIn(min, max)
    }

    companion object {
        const val EXTRA_AUTO_INSTALL = "extra_auto_install"
    }
}
