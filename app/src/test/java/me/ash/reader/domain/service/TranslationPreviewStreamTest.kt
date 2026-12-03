package me.ash.reader.domain.service

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationPreviewStreamTest {
    @Test
    fun firstCharactersArriveDuringTheOnlyRequestAndFinishDoesNotReplaceText() = runBlocking {
        val firstShown = CompletableDeferred<TranslationPreviewText>()
        val continueRequest = CompletableDeferred<Unit>()
        val buffer = TranslationPreviewBuffer()
        val states = mutableListOf<TranslationPreviewText>()
        var requests = 0
        val worker = launch {
            streamTranslationPreview(batchIntervalMs = 10) { delta ->
                requests++
                delta("   今")
                delta("天")
                continueRequest.await()
                delta("读完。\r")
                delta("\n\n下一段")
                "今天读完。\r\n\n下一段"
            }.collect { update ->
                when (update) {
                    is TranslationPreviewUpdate.Append -> {
                        val text = buffer.append(update.text)
                        states += text
                        firstShown.complete(text)
                    }
                    is TranslationPreviewUpdate.Complete -> {
                        assertEquals(states.last(), buffer.finish(update.text))
                    }
                }
            }
        }
        try {
            assertEquals("今天", withTimeout(3000) { firstShown.await() }.tail)
            assertTrue(worker.isActive)
        } finally {
            continueRequest.complete(Unit)
        }
        withTimeout(3000) { worker.join() }
        assertEquals(1, requests)
        assertEquals(TranslationPreviewText(listOf("今天读完。", ""), "下一段"), states.last())
    }

    @Test
    fun fixedLinesStayInOrderAndUnicodeAndWhitespaceStayIntactAcrossBatches() {
        val buffer = TranslationPreviewBuffer()
        assertEquals(TranslationPreviewText(), buffer.append(" \n"))
        assertEquals(TranslationPreviewText(tail = "First"), buffer.append(" First\r"))
        assertEquals(TranslationPreviewText(tail = "First"), buffer.append("\n\n\uD83D"))
        val completeLine = buffer.append("\uDE42")
        assertEquals(TranslationPreviewText(listOf("First", ""), "🙂"), completeLine)
        assertEquals(completeLine.copy(tail = "🙂 next"), buffer.append(" next  "))
        assertEquals(completeLine.copy(tail = "🙂 next"), buffer.finish("First\r\n\n🙂 next"))
    }

    @Test
    fun failureOrCancellationNeverEmitsCompletion() = runBlocking {
        val failureUpdates = mutableListOf<TranslationPreviewUpdate>()
        val failure = runCatching {
            streamTranslationPreview(batchIntervalMs = 10) { delta ->
                delta("Partial")
                throw IOException("Local test error")
            }.toList(failureUpdates)
        }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals(listOf(TranslationPreviewUpdate.Append("Partial")), failureUpdates)
        val first = CompletableDeferred<Unit>()
        val updates = mutableListOf<TranslationPreviewUpdate>()
        lateinit var lateDelta: (String) -> Unit
        val worker = launch {
            streamTranslationPreview(batchIntervalMs = 10) { delta ->
                lateDelta = delta
                delta("Old article")
                awaitCancellation()
            }.collect {
                updates += it
                first.complete(Unit)
            }
        }
        withTimeout(3000) { first.await() }
        worker.cancelAndJoin()
        lateDelta("Late")
        assertEquals(listOf(TranslationPreviewUpdate.Append("Old article")), updates)
        assertFalse(updates.any { it is TranslationPreviewUpdate.Complete })
    }
}
