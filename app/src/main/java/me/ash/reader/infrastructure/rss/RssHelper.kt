package me.ash.reader.infrastructure.rss

import android.content.Context
import android.util.Log
import com.rometools.modules.mediarss.MediaEntryModule
import com.rometools.modules.mediarss.MediaModule
import com.rometools.modules.mediarss.types.UrlReference
import com.rometools.rome.feed.synd.SyndEntry
import com.rometools.rome.feed.synd.SyndFeed
import com.rometools.rome.feed.synd.SyndImageImpl
import com.rometools.rome.io.SyndFeedInput
import com.rometools.rome.io.XmlReader
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.Charset
import java.util.*
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import me.ash.reader.domain.model.article.Article
import me.ash.reader.domain.model.feed.Feed
import me.ash.reader.domain.repository.FeedDao
import me.ash.reader.infrastructure.di.IODispatcher
import me.ash.reader.infrastructure.html.Readability
import me.ash.reader.ui.ext.decodeHTML
import me.ash.reader.ui.ext.extractDomain
import me.ash.reader.ui.ext.isFuture
import me.ash.reader.ui.ext.spacerDollar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.executeAsync
import okio.IOException
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

val enclosureRegex = """<enclosure\s+url="([^"]+)"\s+type=".*"\s*/>""".toRegex()
val imgRegex = """img.*?src=(["'])((?!data).*?)\1""".toRegex(RegexOption.DOT_MATCHES_ALL)

/** Some operations on RSS. */
class RssHelper
@Inject
constructor(
    @ApplicationContext private val context: Context,
    @IODispatcher private val ioDispatcher: CoroutineDispatcher,
    private val okHttpClient: OkHttpClient,
) {

    @Throws(Exception::class)
    suspend fun searchFeed(feedLink: String): SyndFeed {
        return withContext(ioDispatcher) {
            val response = response(okHttpClient, feedLink)
            val contentType = response.header("Content-Type")
            val httpContentType =
                contentType?.let {
                    if (it.contains("charset=", ignoreCase = true)) it
                    else "$it; charset=UTF-8"
                } ?: "text/xml; charset=UTF-8"


            response.body.byteStream().use { inputStream ->
                    SyndFeedInput().build(XmlReader(inputStream, httpContentType)).also {
                    it.icon = SyndImageImpl()
                    it.icon.link = queryRssIconLink(feedLink)
                    it.icon.url = it.icon.link
                }
            }
        }
    }

    @Throws(Exception::class)
    suspend fun parseFullContent(link: String, title: String): String {
        return withContext(ioDispatcher) {
            var url = link.toHttpUrlOrNull() ?: throw IOException("Invalid article link")
            val visited = mutableSetOf<HttpUrl>()
            repeat(6) {
                if (!visited.add(url)) throw IOException("Article redirect loop")
                url.googleRedirectTarget()?.let {
                    url = it
                    return@repeat
                }
                val (pageUrl, html) = response(okHttpClient, url.toString()).use { page ->
                    if (!page.isSuccessful) throw IOException("Article request failed: ${page.code}")
                    page.request.url to page.readArticleHtml()
                }
                val document = Jsoup.parse(html, pageUrl.toString())
                val target = pageUrl.googleRedirectTarget() ?: pageUrl.refreshTarget(document)
                if (target != null) {
                    url = target
                    return@repeat
                }
                document.select("a[href]").forEach { anchor ->
                    if (!anchor.attr("href").startsWith("#")) {
                        anchor.absUrl("href").toHttpUrlOrNull()?.let { anchor.attr("href", it.toString()) }
                    }
                }
                val article = Readability.parseToElement(document.outerHtml(), pageUrl.toString())
                    ?: throw IOException("Article body not found")
                article.selectFirst("h1")?.takeIf { it.text() == title }?.remove()
                if (!article.hasText()) throw IOException("Article body is empty")
                return@withContext article.toString()
            }
            throw IOException("Too many article redirects")
        }
    }

    private fun Response.readArticleHtml(): String = body.source().use { source ->
        body.contentType()?.charset()?.let { return@use source.readString(it) }
        val utf8 = source.peek().readString(Charsets.UTF_8)
        val charset = runCatching {
            val meta = Jsoup.parse(utf8).selectFirst("meta[http-equiv=content-type]")
            meta?.attr("content")?.substringAfter("charset=")?.removeSurrounding("\"")
                ?.let(Charset::forName)
        }.getOrNull()
        if (charset == null || charset == Charsets.UTF_8) utf8 else source.readString(charset)
    }

    suspend fun queryRssXml(
        feed: Feed,
        latestLink: String?,
        preDate: Date = Date(),
    ): List<Article> =
        try {
            val accountId = feed.accountId
            val response = response(okHttpClient, feed.url)
            val contentType = response.header("Content-Type")

            val httpContentType =
                contentType?.let {
                    if (it.contains("charset=", ignoreCase = true)) it
                    else "$it; charset=UTF-8"
                } ?: "text/xml; charset=UTF-8"

            response.body.byteStream().use { inputStream ->
                SyndFeedInput()
                    .apply { isPreserveWireFeed = true }
                    .build(XmlReader(inputStream, httpContentType))
                    .entries
                    .asSequence()
                    .takeWhile { latestLink == null || latestLink != it.link }
                    .map { buildArticleFromSyndEntry(feed, accountId, it, preDate) }
                    .toList()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e("RLog", "queryRssXml[${feed.name}]: ${e.message}")
            listOf()
        }

    fun buildArticleFromSyndEntry(
        feed: Feed,
        accountId: Int,
        syndEntry: SyndEntry,
        preDate: Date = Date(),
    ): Article {
        val desc = syndEntry.description?.value
        val publishedDate = syndEntry.publishedDate?.takeUnless { it.isFuture(preDate) }
        val content =
            syndEntry.contents
                .takeIf { it.isNotEmpty() }
                ?.let { it.joinToString("\n") { it.value } }
        //        Log.i(
        //            "RLog",
        //            "request rss:\n" +
        //                    "name: ${feed.name}\n" +
        //                    "feedUrl: ${feed.url}\n" +
        //                    "url: ${syndEntry.link}\n" +
        //                    "title: ${syndEntry.title}\n" +
        //                    "desc: ${desc}\n" +
        //                    "content: ${content}\n"
        //        )
        return Article(
            id = accountId.spacerDollar(UUID.randomUUID().toString()),
            accountId = accountId,
            feedId = feed.id,
            date =
                (syndEntry.publishedDate ?: syndEntry.updatedDate)?.takeIf { !it.isFuture(preDate) }
                    ?: preDate,
            title = syndEntry.title.decodeHTML() ?: feed.name,
            author = syndEntry.author,
            rawDescription = content ?: desc ?: "",
            shortDescription = Readability.parseToText(desc ?: content, syndEntry.link).take(280),
            //            fullContent = content,
            img = findThumbnail(syndEntry) ?: findThumbnail(content ?: desc),
            link = syndEntry.link ?: "",
            updateAt = preDate,
            rewriteSourceIsFull = !content.isNullOrBlank(),
        ).also { it.hasPublishedDate = publishedDate != null }
    }

    fun findThumbnail(syndEntry: SyndEntry): String? {
        if (syndEntry.enclosures?.firstOrNull()?.url != null) {
            return syndEntry.enclosures.first().url
        }

        val mediaModule = syndEntry.getModule(MediaModule.URI) as? MediaEntryModule
        if (mediaModule != null) {
            return findThumbnail(mediaModule)
        }

        return null
    }

    private fun findThumbnail(mediaModule: MediaEntryModule): String? {
        val candidates =
            buildList {
                    add(mediaModule.metadata)
                    addAll(mediaModule.mediaGroups.map { mediaGroup -> mediaGroup.metadata })
                    addAll(mediaModule.mediaContents.map { content -> content.metadata })
                }
                .flatMap { it.thumbnail.toList() }

        val thumbnail = candidates.firstOrNull()

        if (thumbnail != null) {
            return thumbnail.url.toString()
        } else {
            val imageMedia = mediaModule.mediaContents.firstOrNull { it.medium == "image" }
            if (imageMedia != null) {
                return (imageMedia.reference as? UrlReference)?.url.toString()
            }
        }
        return null
    }

    fun findThumbnail(text: String?): String? {
        text ?: return null
        val enclosure = enclosureRegex.find(text)?.groupValues?.get(1)
        if (enclosure?.isNotBlank() == true) {
            return enclosure
        }
        // From https://gitlab.com/spacecowboy/Feeder
        // Using negative lookahead to skip data: urls, being inline base64
        // And capturing original quote to use as ending quote
        // Base64 encoded images can be quite large - and crash database cursors
        return imgRegex.find(text)?.groupValues?.get(2)?.takeIf { !it.startsWith("data:") }
    }

    suspend fun queryRssIconLink(feedLink: String?): String? {
        if (feedLink.isNullOrEmpty()) return null
        val iconFinder = BestIconFinder(okHttpClient)
        val domain = feedLink.extractDomain()
        return iconFinder.findBestIcon(domain ?: feedLink).also {
            Log.i("RLog", "queryRssIconByLink: get $it from $domain")
        }
    }

    suspend fun saveRssIcon(feedDao: FeedDao, feed: Feed, iconLink: String) {
        feedDao.update(feed.copy(icon = iconLink))
    }

    private suspend fun response(client: OkHttpClient, url: String): Response =
        client.newCall(Request.Builder().url(url).build()).executeAsync()
}

private fun HttpUrl.googleRedirectTarget(): HttpUrl? {
    if ((host != "google.com" && host != "www.google.com") || encodedPath != "/url") return null
    return sequenceOf(queryParameter("url"), queryParameter("q"))
        .mapNotNull { it?.toHttpUrlOrNull() }
        .firstOrNull() ?: throw IOException("Google redirect has no valid article link")
}

private val refreshUrl = Regex(""";\s*url\s*=\s*(.+)""", RegexOption.IGNORE_CASE)

private fun HttpUrl.refreshTarget(document: Document): HttpUrl? {
    val refresh = document.selectFirst("meta[http-equiv=refresh]") ?: return null
    val target = refreshUrl.find(refresh.attr("content"))?.groupValues?.get(1) ?: return null
    return resolve(target.trim().trim('"', '\''))
        ?: throw IOException("Invalid article refresh target")
}
