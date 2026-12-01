package me.ash.reader.infrastructure.rss

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Date
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.ash.reader.domain.model.article.Article
import me.ash.reader.domain.model.feed.FeedRewriteSettings
import me.ash.reader.domain.model.feed.FeedRewriteStatus
import me.ash.reader.domain.service.readRewriteSource
import me.ash.reader.domain.service.stageForRewrite
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock

class FeedRewriteSourceTest {
    @Test
    fun onlyAConfirmedPublicationAfterEnableTimeEntersTheQueue() {
        val settings = FeedRewriteSettings("feed", "Chinese", "account", enabledAt = 1000)
        fun synced(date: Long, published: Boolean = true) = article("https://example.com/article")
            .copy(date = Date(date)).also { it.hasPublishedDate = published }

        assertEquals(0, synced(999).stageForRewrite(settings).rewriteStatus)
        assertEquals(0, synced(1000).stageForRewrite(settings).rewriteStatus)
        assertEquals(0, synced(1001, published = false).stageForRewrite(settings).rewriteStatus)
        assertEquals(0, synced(1001).stageForRewrite(null).rewriteStatus)
        val eligible = synced(1001).stageForRewrite(settings)
        assertEquals(FeedRewriteStatus.QUEUED, eligible.rewriteStatus)
        assertEquals("Chinese", eligible.rewriteLanguage)
    }

    @Test
    fun fetchesPublisherThroughGoogleAlertHttpAndHtmlRedirectsEvenWithRssBody() = runBlocking {
        val publisherText = "The publisher measured an increase in local rail passengers over the past year. "
        val publisherHtml = "<html><body><article><p>" + publisherText.repeat(6) + "</p>" +
            """<p>See the <a href="report">annual report</a> for all figures.</p></article></body></html>"""
        val refreshHtml = """<html><head><meta http-equiv="refresh" content="0; URL=/news/article"></head>
            <body>Redirecting to the publisher</body></html>"""
        ServerSocket(0, 3, InetAddress.getByName("127.0.0.1")).use { server ->
            val responder = thread(isDaemon = true) {
                try {
                    repeat(3) {
                        server.accept().use { socket ->
                            val request = socket.getInputStream().bufferedReader()
                            val path = request.readLine().split(' ')[1]
                            while (!request.readLine().isNullOrEmpty()) Unit
                            val reply = when (path) {
                                "/start" -> "302 Found\r\nLocation: /refresh\r\n" +
                                    "Content-Length: 0\r\nConnection: close\r\n\r\n"
                                "/refresh" -> htmlReply(refreshHtml)
                                else -> htmlReply(publisherHtml)
                            }
                            socket.getOutputStream().write(("HTTP/1.1 " + reply).toByteArray())
                        }
                    }
                } catch (_: IOException) {
                    // Closing the test server interrupts any remaining accept.
                }
            }
            val base = "http://127.0.0.1:" + server.localPort
            val googleAlert = "https://www.google.com/url?rct=j&ct=ga".toHttpUrl().newBuilder()
                .addQueryParameter("url", "$base/start").build().toString()
            val rss = RssHelper(mock(), Dispatchers.IO, OkHttpClient())
            val source = checkNotNull(readRewriteSource(article(googleAlert), rss::parseFullContent))

            assertTrue(source.text.contains(publisherText.trim()))
            assertTrue(source.text, source.text.contains("$base/news/report"))
            assertFalse(source.text.contains("RSS excerpt"))
            assertEquals("改写结果", source.markFallback("改写结果"))
            responder.join(1000)
        }
    }

    @Test
    fun marksRssFallbackAfterTheSourceRequestFails() = runBlocking {
        val source = checkNotNull(readRewriteSource(article("https://example.com/article")) { _, _ ->
            throw IOException("Unavailable")
        })

        assertEquals("RSS excerpt", source.text)
        assertEquals("链接正文获取失败\n\n改写结果", source.markFallback("改写结果"))
        val noContent = article("https://example.com/article").copy(rawDescription = "")
        assertNull(readRewriteSource(noContent) { _, _ -> throw IOException("Unavailable") })
    }

    private fun article(link: String) = Article(
        id = "article",
        date = Date(0),
        title = "Title",
        rawDescription = "<p>RSS excerpt</p>",
        shortDescription = "RSS excerpt",
        link = link,
        feedId = "feed",
        accountId = 1,
        rewriteSourceIsFull = true,
    )

    private fun htmlReply(html: String) =
        "200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: " + html.toByteArray().size + "\r\nConnection: close\r\n\r\n" + html
}
