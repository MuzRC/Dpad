package com.muzrc.dpad.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.CopyOnWriteArrayList

object TranscriptStateHolder {

    private const val MAX_HISTORY_CHARS = 800

    private val _state = MutableStateFlow(TranscriptUiState())
    val state: StateFlow<TranscriptUiState> = _state.asStateFlow()

    private val listeners = CopyOnWriteArrayList<(TranscriptUiState) -> Unit>()

    fun addListener(listener: (TranscriptUiState) -> Unit) {
        listeners.add(listener)
        listener(_state.value)
    }

    fun removeListener(listener: (TranscriptUiState) -> Unit) {
        listeners.remove(listener)
    }

    fun setRunning(running: Boolean, source: String = _state.value.source) {
        updateAndNotify {
            it.copy(
                isRunning = running,
                isProcessing = if (running) it.isProcessing else false,
                source = source,
                errorMessage = if (running) null else it.errorMessage
            )
        }
    }

    fun setProcessing(processing: Boolean) {
        updateAndNotify { it.copy(isProcessing = processing) }
    }

    fun appendTranscript(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        updateAndNotify { current ->
            val combined = if (current.fullTranscript.isBlank()) {
                cleaned
            } else {
                "${current.fullTranscript}\n$cleaned"
            }
            val trimmed = if (combined.length > MAX_HISTORY_CHARS) {
                combined.takeLast(MAX_HISTORY_CHARS)
            } else {
                combined
            }
            current.copy(
                latestChunk = cleaned,
                fullTranscript = trimmed,
                errorMessage = null
            )
        }
    }

    fun setError(message: String) {
        updateAndNotify { it.copy(isProcessing = false, errorMessage = message) }
    }

    fun clearTranscript() {
        updateAndNotify {
            it.copy(
                latestChunk = "",
                fullTranscript = "",
                errorMessage = null
            )
        }
    }

    private fun updateAndNotify(transform: (TranscriptUiState) -> TranscriptUiState) {
        var latest: TranscriptUiState = _state.value
        _state.update { cur ->
            val next = transform(cur)
            latest = next
            next
        }
        for (listener in listeners) {
            listener(latest)
        }
    }
}
