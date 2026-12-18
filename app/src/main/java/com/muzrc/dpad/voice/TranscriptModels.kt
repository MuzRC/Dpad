package com.muzrc.dpad.voice

import com.muzrc.dpad.data.DpadPrefs

data class TranscriptUiState(
    val isRunning: Boolean = false,
    val isProcessing: Boolean = false,
    val source: String = DpadPrefs.SOURCE_MIC,
    val latestChunk: String = "",
    val fullTranscript: String = "",
    val errorMessage: String? = null,
    val livePartial: String = "",
    val activeEngineLabel: String = "",
    val statusDetail: String = ""
) {
    val displayTranscript: String
        get() {
            val committed = fullTranscript.trim()
            val partial = livePartial.trim()
            return when {
                committed.isNotEmpty() && partial.isNotEmpty() -> "$committed\n$partial"
                partial.isNotEmpty() -> partial
                else -> committed
            }
        }
}
