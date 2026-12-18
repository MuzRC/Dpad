package com.muzrc.dpad.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.CopyOnWriteArrayList

object TranscriptStateHolder {

    private const val MAX_HISTORY_CHARS = 800
    private const val MAX_LIVE_PARTIAL_CHARS = 180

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

    fun setRunning(
        running: Boolean,
        source: String = _state.value.source,
        engineLabel: String = if (running) _state.value.activeEngineLabel else ""
    ) {
        updateAndNotify {
            it.copy(
                isRunning = running,
                isProcessing = if (running) it.isProcessing else false,
                source = source,
                activeEngineLabel = engineLabel,
                livePartial = if (running) it.livePartial else "",
                statusDetail = if (running) it.statusDetail else "",
                errorMessage = if (running) null else it.errorMessage
            )
        }
    }

    fun setProcessing(processing: Boolean) {
        updateAndNotify { it.copy(isProcessing = processing) }
    }

    fun setStatusDetail(detail: String) {
        updateAndNotify {
            it.copy(
                statusDetail = detail,
                errorMessage = if (detail.isNotBlank()) null else it.errorMessage
            )
        }
    }

    fun setLivePartial(partial: String) {
        val cleaned = partial.replace("\r", "").replace("\n", " ").trim()
        updateAndNotify {
            it.copy(
                livePartial = cleaned,
                errorMessage = if (cleaned.isNotEmpty()) null else it.errorMessage
            )
        }
    }

    fun appendLivePartialDelta(delta: String): String? {
        val normalized = delta.replace("\r", "").replace("\n", " ")
        if (normalized.isEmpty()) return null

        var flushedLine: String? = null
        updateAndNotify { current ->
            val combinedPartial = (current.livePartial + normalized)
                .replace(Regex(" {2,}"), " ")

            if (combinedPartial.length >= MAX_LIVE_PARTIAL_CHARS) {
                val splitIdx = combinedPartial.lastIndexOf(' ', startIndex = MAX_LIVE_PARTIAL_CHARS - 20)
                if (splitIdx > 24) {
                    val toCommit = combinedPartial.substring(0, splitIdx).trim()
                    val remainder = combinedPartial.substring(splitIdx + 1).trimStart()
                    flushedLine = toCommit
                    val newHistory = appendLineToHistory(current.fullTranscript, toCommit)
                    current.copy(
                        latestChunk = toCommit,
                        fullTranscript = newHistory,
                        livePartial = remainder,
                        isProcessing = false,
                        errorMessage = null
                    )
                } else {
                    current.copy(
                        livePartial = combinedPartial,
                        isProcessing = false,
                        errorMessage = null
                    )
                }
            } else {
                current.copy(
                    livePartial = combinedPartial,
                    isProcessing = false,
                    errorMessage = null
                )
            }
        }
        return flushedLine
    }

    fun commitLivePartial(overrideFinalText: String? = null): String {
        var committed = ""
        updateAndNotify { current ->
            val text = (overrideFinalText ?: current.livePartial)
                .replace("\r", "")
                .replace("\n", " ")
                .replace(Regex(" {2,}"), " ")
                .trim()
            if (text.isEmpty()) {
                current.copy(livePartial = "", isProcessing = false)
            } else {
                committed = text
                current.copy(
                    latestChunk = text,
                    fullTranscript = appendLineToHistory(current.fullTranscript, text),
                    livePartial = "",
                    isProcessing = false,
                    errorMessage = null
                )
            }
        }
        return committed
    }

    fun appendTranscript(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        updateAndNotify { current ->
            current.copy(
                latestChunk = cleaned,
                fullTranscript = appendLineToHistory(current.fullTranscript, cleaned),
                livePartial = "",
                errorMessage = null
            )
        }
    }

    fun setError(message: String) {
        updateAndNotify {
            it.copy(
                isProcessing = false,
                statusDetail = "",
                errorMessage = message
            )
        }
    }

    fun clearTranscript() {
        updateAndNotify {
            it.copy(
                latestChunk = "",
                fullTranscript = "",
                livePartial = "",
                errorMessage = null
            )
        }
    }

    private fun appendLineToHistory(existing: String, line: String): String {
        val combined = if (existing.isBlank()) {
            line
        } else {
            "$existing\n$line"
        }
        return if (combined.length > MAX_HISTORY_CHARS) {
            combined.takeLast(MAX_HISTORY_CHARS)
        } else {
            combined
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
