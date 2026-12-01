package me.ash.reader.domain.service

import androidx.room.withTransaction
import androidx.work.WorkManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.ash.reader.domain.model.article.Article
import me.ash.reader.domain.model.feed.Feed
import me.ash.reader.domain.model.feed.FeedRewriteSettings
import me.ash.reader.domain.model.feed.FeedRewriteStatus
import me.ash.reader.domain.model.feed.GroupRewriteSettings
import me.ash.reader.domain.model.feed.PendingFeedRewrite
import me.ash.reader.domain.repository.ArticleDao
import me.ash.reader.domain.repository.FeedDao
import me.ash.reader.infrastructure.android.NotificationHelper
import me.ash.reader.infrastructure.db.AndroidDatabase
import me.ash.reader.infrastructure.di.ApplicationScope
import me.ash.reader.infrastructure.rss.RssHelper

@Singleton
class FeedRewriteService @Inject constructor(
    private val database: AndroidDatabase,
    private val articleDao: ArticleDao,
    private val feedDao: FeedDao,
    private val chatGpt: ChatGptService,
    private val rssHelper: RssHelper,
    private val notifications: NotificationHelper,
    private val workManager: WorkManager,
    @ApplicationScope scope: CoroutineScope,
) {
    private val dao = database.feedRewriteDao()

    init {
        scope.launch {
            chatGpt.authorizedAccountId.collect { accountId ->
                if (accountId != null) {
                    dao.pendingFeeds(accountId).forEach(::schedule)
                }
            }
        }
        scope.launch {
            dao.observeIneligiblePending().collect { hasIneligibleArticles ->
                if (hasIneligibleArticles && dao.releaseIneligiblePending() > 0) {
                    WidgetUpdateWorker.enqueueOneTimeWork(workManager)
                }
            }
        }
    }

    fun observe(feedId: String): Flow<FeedRewriteSettings?> = dao.observe(feedId)

    fun observeGroup(groupId: String) = dao.observeGroup(groupId)

    fun observeGroupManagedFeed(feedId: String) = dao.observeGroupManagesFeed(feedId)

    fun observeGroupEnabledCount(groupId: String) = dao.observeEnabledCount(groupId)

    fun observePending(feedId: String): Flow<List<PendingFeedRewrite>> =
        dao.observePending(feedId)

    fun isAuthorized(settings: FeedRewriteSettings): Boolean =
        chatGpt.session.value.canUseAi && chatGpt.accountId == settings.accountId

    suspend fun enable(feedId: String, language: String) {
        database.withTransaction {
            check(!dao.groupManagesFeed(feedId))
            val enabledAt = dao.find(feedId)?.enabledAt ?: System.currentTimeMillis()
            dao.save(FeedRewriteSettings(feedId, validatedLanguage(language), requireAuthorizedAccount(), enabledAt))
        }
        schedule(feedId)
    }

    suspend fun disable(feedId: String) {
        database.withTransaction {
            check(!dao.groupManagesFeed(feedId))
            dao.remove(feedId)
            dao.releasePending(feedId)
        }
        FeedRewriteWorker.cancel(workManager, feedId)
        WidgetUpdateWorker.enqueueOneTimeWork(workManager)
    }

    suspend fun enableGroup(groupId: String, language: String) {
        val accountId = requireAuthorizedAccount()
        database.withTransaction {
            val enabledAt = dao.findGroup(groupId)?.enabledAt ?: System.currentTimeMillis()
            dao.saveGroup(GroupRewriteSettings(groupId, validatedLanguage(language), accountId, enabledAt))
        }
        dao.pendingFeeds(accountId, groupId = groupId).forEach(::schedule)
    }

    suspend fun disableGroup(groupId: String) {
        val affectedFeeds = database.withTransaction {
            val feedIds = dao.groupFeedIds(groupId)
            dao.removeGroup(groupId)
            dao.removeGroupFeedSettings(groupId)
            dao.releaseGroupPending(groupId)
            feedIds
        }
        affectedFeeds.forEach { FeedRewriteWorker.cancel(workManager, it) }
        WidgetUpdateWorker.enqueueOneTimeWork(workManager)
    }

    private fun requireAuthorizedAccount(): String = checkNotNull(chatGpt.accountId) {
        "请先登录 ChatGPT 并授权使用套餐。"
    }

    private fun validatedLanguage(language: String): String = language.trim().also {
        require(it.isNotEmpty() && it.length <= 80)
    }

    fun retry(feedId: String) {
        FeedRewriteWorker.enqueue(workManager, feedId, expediteRetry = true)
    }

    internal suspend fun schedulePending(rssAccountId: Int) {
        val accountId = chatGpt.accountId ?: return
        dao.pendingFeeds(accountId, rssAccountId).forEach(::schedule)
    }

    /**
     * Store the original and its pending state together so a list observer never receives
     * the original briefly between ingestion and applying the gate.
     */
    suspend fun ingest(articles: List<Article>, localFeed: Feed? = null): List<Article> {
        if (articles.isEmpty()) return emptyList()
        val inserted = database.withTransaction {
            val fresh = if (localFeed != null) {
                val existingLinks = articles.map { it.link }.distinct().chunked(500).flatMap { links ->
                    articleDao.queryArticlesByLinks(links, localFeed.id, localFeed.accountId)
                }.mapTo(mutableSetOf()) { it.link }
                articles.filter { existingLinks.add(it.link) }
            } else articles
            val settings = fresh.map { it.feedId }.distinct().chunked(500)
                .flatMap { dao.findAll(it) }.associateBy { it.feedId }
            val staged = fresh.map { article -> article.stageForRewrite(settings[article.feedId]) }
            staged.zip(articleDao.insertNewList(staged)).mapNotNull { (article, rowId) ->
                article.takeIf { rowId != -1L }
            }
        }
        return inserted.filter { it.rewriteStatus == 0 }
    }

    internal suspend fun process(feedId: String): Boolean {
        val settings = dao.find(feedId) ?: return true
        if (!isAuthorized(settings)) return true

        val pending = dao.pending(feedId, settings.accountId, ITEMS_PER_RUN)
        var retryNeeded = pending.size == ITEMS_PER_RUN
        val readyToNotify = mutableListOf<Article>()
        try {
            for (candidate in pending) {
                currentCoroutineContext().ensureActive()
                if (!isAuthorized(settings)) break
                val article = dao.pendingArticle(candidate.id, settings.accountId) ?: continue
                try {
                    val source = readRewriteSource(article, rssHelper::parseFullContent)
                    if (source == null) {
                        dao.setPendingStatus(article.id, settings.accountId, FeedRewriteStatus.WAITING_FOR_SOURCE)
                        retryNeeded = true
                        continue
                    }
                    if (!isAuthorized(settings)) break
                    if (dao.pendingArticle(article.id, settings.accountId) == null) continue
                    val language = checkNotNull(article.rewriteLanguage)
                    val result = chatGpt.rewrite(article.title, source.text, language, settings.accountId)
                    if (!isAuthorized(settings)) break
                    val title = result.title.trim()
                    val content = result.content.trim()
                    check(title.isNotBlank() && content.isNotBlank())
                    if (dao.complete(article.id, settings.accountId, title, source.markFallback(content)) != 0) {
                        articleDao.queryById(article.id)?.article?.takeIf { it.isUnread }
                            ?.let(readyToNotify::add)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: ChatGptException) {
                    dao.setPendingStatus(article.id, settings.accountId, error.reason.rewriteStatus)
                    when (error.reason) {
                        ChatGptFailure.Authentication, ChatGptFailure.PlanAuthorization -> break
                        ChatGptFailure.UsageLimit, ChatGptFailure.Network -> {
                            retryNeeded = true
                            break
                        }
                        ChatGptFailure.RequestFailed -> retryNeeded = true
                    }
                } catch (_: Exception) {
                    dao.setPendingStatus(article.id, settings.accountId, FeedRewriteStatus.FAILED)
                    retryNeeded = true
                }
            }
        } finally {
            if (readyToNotify.isNotEmpty()) {
                withContext(NonCancellable) {
                    WidgetUpdateWorker.enqueueOneTimeWork(workManager)
                    feedDao.queryById(feedId)?.let { notifications.notify(it, readyToNotify) }
                }
            }
        }
        return !isAuthorized(settings) || !retryNeeded
    }

    private fun schedule(feedId: String) = FeedRewriteWorker.enqueue(workManager, feedId)

    private val ChatGptFailure.rewriteStatus: Int
        get() = when (this) {
            ChatGptFailure.Authentication -> FeedRewriteStatus.AUTHENTICATION_REQUIRED
            ChatGptFailure.PlanAuthorization -> FeedRewriteStatus.PLAN_REQUIRED
            ChatGptFailure.UsageLimit -> FeedRewriteStatus.USAGE_LIMIT
            ChatGptFailure.Network -> FeedRewriteStatus.NETWORK_ERROR
            ChatGptFailure.RequestFailed -> FeedRewriteStatus.FAILED
        }

    private companion object {
        const val ITEMS_PER_RUN = 20
    }
}

internal data class FeedRewriteSource(val text: String, val fromRss: Boolean = false) {
    fun markFallback(content: String): String =
        if (fromRss) "链接正文获取失败\n\n$content" else content
}

internal fun Article.stageForRewrite(settings: FeedRewriteSettings?): Article {
    if (settings == null || !hasPublishedDate || date.time <= settings.enabledAt) return this
    return copy(rewriteStatus = FeedRewriteStatus.QUEUED, rewriteLanguage = settings.language)
}

internal suspend fun readRewriteSource(
    article: Article,
    fetchPage: suspend (String, String) -> String,
): FeedRewriteSource? {
    if (article.rewriteLinkIsArticle && article.link.isNotBlank()) {
        try {
            return FeedRewriteSource(articleText(fetchPage(article.link, article.title)))
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Fall back to the text supplied by the feed.
        }
    }
    return runCatching {
        FeedRewriteSource(articleText(article.rawDescription, article.link), fromRss = true)
    }.getOrNull()
}
