package com.muzrc.dpad

import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.muzrc.dpad.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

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
    }
}
