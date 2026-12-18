package com.muzrc.dpad.voice

import com.muzrc.dpad.data.DpadPrefs

data class TranscriptUiState(
    val isRunning: Boolean = false,
    val isProcessing: Boolean = false,
    val source: String = DpadPrefs.SOURCE_MIC,
    val latestChunk: String = "",
    val fullTranscript: String = "",
    val errorMessage: String? = null
)
