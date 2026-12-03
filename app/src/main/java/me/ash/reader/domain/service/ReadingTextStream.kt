package me.ash.reader.domain.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

internal sealed interface ReadingTextUpdate {
    data class Paragraphs(val text: String) : ReadingTextUpdate
    data class Complete(val text: String) : ReadingTextUpdate
}

internal fun streamSummaryText(
    request: suspend (onDelta: (String) -> Unit) -> String,
): Flow<ReadingTextUpdate> = flow {
    coroutineScope {
        val deltas = Channel<String>(Channel.UNLIMITED)
        val result = async {
            try {
                Result.success(request { deltas.trySend(it) })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                deltas.close()
            }
        }
        val text = StringBuilder()
        var hasUnshownText = false
        for (delta in deltas) {
            for (char in delta) {
                text.append(char)
                if (char == '\n') {
                    if (hasUnshownText) {
                        emit(ReadingTextUpdate.Paragraphs(text.toString().trim()))
                        hasUnshownText = false
                    }
                } else if (!char.isWhitespace()) {
                    hasUnshownText = true
                }
            }
        }
        // The successful full response also carries any final line without a separator.
        emit(ReadingTextUpdate.Complete(result.await().getOrThrow()))
    }
}
