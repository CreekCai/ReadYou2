package me.ash.reader.ui.page.adaptive

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CompletedTranslationTest {
    @Test
    fun batchesLeaveTheCurrentDocumentAndViewKeyInPlaceUntilOneCompleteTranslation() = runBlocking {
        val original = article("article-a")
        val reader = MutableStateFlow(original)
        val observed = mutableListOf<ReaderState>()
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { reader.take(2).toList(observed) }
        val batches = Channel<String>()
        val received = Channel<Unit>()
        val translation = launch {
            reader.showCompletedTranslation(original) {
                buildString {
                    for (batch in batches) {
                        append(batch)
                        received.send(Unit)
                    }
                }
            }
        }

        val splitEmoji = "🙂"
        withTimeout(3000) {
            for (batch in listOf("第一段\n\n", "第二段 <b>文本</b> ", splitEmoji.take(1), splitEmoji.drop(1))) {
                batches.send(batch)
                received.receive()
                assertSame(original, reader.value)
                assertEquals(listOf(original), observed)
            }
            batches.close()
            translation.join()
            observer.join()
        }

        val complete = reader.value.content as ReaderState.TranslatedContent
        assertEquals(listOf(original, reader.value), observed)
        assertEquals(original.readingViewKey, reader.value.readingViewKey)
        assertSame(original.content, complete.source)
        val body = Jsoup.parseBodyFragment(complete.content).body()
        assertEquals("第一段 第二段 <b>文本</b> $splitEmoji", body.text())
        assertEquals(2, body.select("br").size)
        assertTrue(body.select("b").isEmpty())
    }

    @Test
    fun failureKeepsTheCurrentDocumentAndTheNextAttemptCanReplaceIt() = runBlocking {
        val original = article("article-a")
        val reader = MutableStateFlow(original)
        val result = runCatching {
            reader.showCompletedTranslation(original) { throw IOException("Synthetic stream failed") }
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertSame(original, reader.value)

        reader.showCompletedTranslation(original) { "Retry finished" }
        assertEquals("Retry finished", reader.value.content.text)
        assertSame(original.content, (reader.value.content as ReaderState.TranslatedContent).source)
    }

    @Test
    fun aLateResultCannotReplaceAnotherArticleOrAppearAfterCancellation() = runBlocking {
        val first = article("article-a")
        val second = article("article-b")
        val reader = MutableStateFlow(first)
        val oldReply = CompletableDeferred<String>()
        val oldRequest = launch(start = CoroutineStart.UNDISPATCHED) {
            reader.showCompletedTranslation(first) { oldReply.await() }
        }
        reader.value = second
        oldReply.complete("Old article translated")
        oldRequest.join()
        assertSame(second, reader.value)

        val cancelledReply = CompletableDeferred<String>()
        val cancelledRequest = launch(start = CoroutineStart.UNDISPATCHED) {
            reader.showCompletedTranslation(second) {
                withContext(NonCancellable) { cancelledReply.await() }
            }
        }
        cancelledRequest.cancel()
        cancelledReply.complete("Late finish after cancel")
        cancelledRequest.cancelAndJoin()
        assertSame(second, reader.value)
    }

    private fun article(id: String) =
        ReaderState(articleId = id, content = ReaderState.Description("<p>Original article</p>"))
}
