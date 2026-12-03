package me.ash.reader.domain.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

internal sealed interface TranslationPreviewUpdate {
    data class Append(val text: String) : TranslationPreviewUpdate
    data class Complete(val text: String) : TranslationPreviewUpdate
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun streamTranslationPreview(
    batchIntervalMs: Long = 100,
    request: suspend (onDelta: (String) -> Unit) -> String,
) = flow {
    coroutineScope {
        val deltas = Channel<String>(Channel.UNLIMITED)
        val result = async {
            try {
                Result.success(request { if (it.isNotEmpty()) deltas.trySend(it) })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                deltas.close()
            }
        }
        for (first in deltas) {
            val batch = StringBuilder(first)
            val started = System.nanoTime()
            while (true) {
                val remainingMs = batchIntervalMs - (System.nanoTime() - started) / 1_000_000
                if (remainingMs <= 0) break
                val delta = select<ChannelResult<String>?> {
                    onTimeout(remainingMs) { null }
                    deltas.onReceiveCatching { it }
                }?.getOrNull() ?: break
                batch.append(delta)
            }
            emit(TranslationPreviewUpdate.Append(batch.toString()))
        }
        emit(TranslationPreviewUpdate.Complete(result.await().getOrThrow()))
    }
}

internal data class TranslationPreviewText(
    val fixedLines: List<String> = emptyList(),
    val tail: String = "",
) {
    val hasText: Boolean get() = fixedLines.isNotEmpty() || tail.isNotEmpty()
}

internal class TranslationPreviewBuffer {
    private val fixedLines = mutableListOf<String>()
    private val tail = StringBuilder()
    private val shown = StringBuilder()
    private val pending = StringBuilder()

    fun append(delta: String): TranslationPreviewText {
        pending.append(delta)
        if (shown.isEmpty()) {
            val start = pending.indexOfFirst { !it.isWhitespace() }
            if (start == -1) {
                pending.clear()
                return snapshot()
            }
            pending.delete(0, start)
        }
        // The SDK trims the final response. Wait until whitespace belongs between visible characters.
        // A supplementary character may also arrive with its UTF-16 code units in different batches.
        var end = pending.length
        while (end > 0 && (pending[end - 1].isWhitespace() || pending[end - 1].isHighSurrogate())) end--
        for (index in 0 until end) {
            val char = pending[index]
            shown.append(char)
            if (char == '\n') {
                fixedLines += tail.toString().removeSuffix("\r")
                tail.clear()
            } else tail.append(char)
        }
        pending.delete(0, end)
        return snapshot()
    }

    fun finish(text: String): TranslationPreviewText {
        check(text.startsWith(shown.toString())) { "The completed translation differs from the preview." }
        pending.clear()
        return append(text.substring(shown.length))
    }

    private fun snapshot() = TranslationPreviewText(fixedLines.toList(), tail.toString())
}
