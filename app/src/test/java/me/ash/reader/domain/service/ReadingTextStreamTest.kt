package me.ash.reader.domain.service

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.ash.reader.domain.service.ReadingTextUpdate.Complete
import me.ash.reader.domain.service.ReadingTextUpdate.Paragraphs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTextStreamTest {
    @Test
    fun summaryShowsACompletePointBeforeTheResponseEndsAndIncludesTheLastPoint() = runBlocking {
        verifyEarlyOutput(
            firstChunks = listOf("1. Fir", "st point\r", "\n2. Sec"),
            laterChunks = listOf("ond point\n\n", "3. Last point"),
            first = "1. First point",
            second = "1. First point\r\n2. Second point",
        )
    }

    @Test
    fun failedResponseLeavesNoCompletedResultAndCanBeRetried() = runBlocking {
        val displayed = mutableListOf<ReadingTextUpdate>()
        val result = runCatching {
            streamSummaryText { delta ->
                delta("First point\nUnfinished point")
                throw IOException("Synthetic failure")
            }.toList(displayed)
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals("Synthetic failure", result.exceptionOrNull()?.message)
        assertEquals(listOf(Paragraphs("First point")), displayed)

        val retried = streamSummaryText { delta ->
            delta("Retry result")
            "Retry result"
        }.toList()
        assertEquals(listOf(Complete("Retry result")), retried)
    }

    @Test
    fun cancellingAndOpeningAnotherArticleIgnoresLateDeltasAndDoesNotComplete() = runBlocking {
        val displayed = mutableListOf<ReadingTextUpdate>()
        val firstShown = CompletableDeferred<Unit>()
        lateinit var oldCallback: (String) -> Unit
        val previous = launch {
            streamSummaryText { delta ->
                oldCallback = delta
                delta("Old article\n\n")
                awaitCancellation()
            }.collect {
                displayed += it
                firstShown.complete(Unit)
            }
        }
        withTimeout(3000) { firstShown.await() }
        previous.cancelAndJoin()
        oldCallback("Late output\n\n")
        assertEquals(listOf(Paragraphs("Old article")), displayed)

        val newArticle = streamSummaryText { delta ->
            delta("New article\n\nTail")
            "New article\n\nTail"
        }.toList()
        assertEquals(listOf(Paragraphs("New article"), Complete("New article\n\nTail")), newArticle)
    }

    private suspend fun verifyEarlyOutput(
        firstChunks: List<String>,
        laterChunks: List<String>,
        first: String,
        second: String,
    ) = coroutineScope {
        val updates = mutableListOf<ReadingTextUpdate>()
        val firstShown = CompletableDeferred<String>()
        val releaseRemaining = CompletableDeferred<Unit>()
        var requests = 0
        val request = launch {
            streamSummaryText { delta ->
                requests++
                firstChunks.forEach(delta)
                releaseRemaining.await()
                laterChunks.forEach(delta)
                (firstChunks + laterChunks).joinToString("")
            }.collect { update ->
                updates += update
                if (update is Paragraphs) firstShown.complete(update.text)
            }
        }
        try {
            assertEquals(first, withTimeout(3000) { firstShown.await() })
            assertTrue(request.isActive)
            assertFalse(updates.any { it is Complete })
            assertEquals(listOf(Paragraphs(first)), updates)
        } finally {
            releaseRemaining.complete(Unit)
        }
        request.join()
        assertEquals(1, requests)
        assertEquals(
            listOf(Paragraphs(first), Paragraphs(second), Complete((firstChunks + laterChunks).joinToString(""))),
            updates,
        )
    }
}
