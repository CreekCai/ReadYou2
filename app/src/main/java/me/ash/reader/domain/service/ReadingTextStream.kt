package me.ash.reader.domain.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import me.ash.reader.infrastructure.preference.ChatGptReadingTask

internal sealed interface ReadingTextUpdate {
    data class Paragraphs(val text: String) : ReadingTextUpdate
    data class Complete(val text: String) : ReadingTextUpdate
}

internal fun ChatGptReadingTask.streamReadingText(
    request: suspend (onDelta: (String) -> Unit) -> String,
): Flow<ReadingTextUpdate> = flow {
    coroutineScope {
        val onePointPerLine = this@streamReadingText == ChatGptReadingTask.Summary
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
        var lineHasText = false
        var hasUnshownText = false
        for (delta in deltas) {
            for (char in delta) {
                text.append(char)
                if (char == '\n') {
                    if (hasUnshownText && (onePointPerLine || !lineHasText)) {
                        emit(ReadingTextUpdate.Paragraphs(text.toString().trim()))
                        hasUnshownText = false
                    }
                    lineHasText = false
                } else if (!char.isWhitespace()) {
                    lineHasText = true
                    hasUnshownText = true
                }
            }
        }
        // The successful full response also carries any final paragraph without a separator.
        emit(ReadingTextUpdate.Complete(result.await().getOrThrow()))
    }
}
