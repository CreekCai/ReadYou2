package me.ash.reader.domain.repository

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import me.ash.reader.domain.model.article.Article
import me.ash.reader.domain.model.feed.FeedRewriteSettings
import me.ash.reader.domain.model.feed.GroupRewriteSettings
import me.ash.reader.domain.model.feed.PendingFeedRewrite

@Dao
interface FeedRewriteDao {
    @Query("SELECT * FROM effective_feed_rewrite_settings WHERE feedId = :feedId")
    fun observe(feedId: String): Flow<FeedRewriteSettings?>

    @Query("SELECT * FROM effective_feed_rewrite_settings WHERE feedId = :feedId")
    suspend fun find(feedId: String): FeedRewriteSettings?

    @Query("SELECT * FROM effective_feed_rewrite_settings WHERE feedId IN (:feedIds)")
    suspend fun findAll(feedIds: List<String>): List<FeedRewriteSettings>

    @Upsert
    suspend fun save(settings: FeedRewriteSettings)

    @Query("DELETE FROM feed_rewrite_settings WHERE feedId = :feedId")
    suspend fun remove(feedId: String)

    @Query("SELECT * FROM group_rewrite_settings WHERE groupId = :groupId")
    fun observeGroup(groupId: String): Flow<GroupRewriteSettings?>

    @Query("SELECT EXISTS(SELECT 1 FROM feed JOIN group_rewrite_settings USING (groupId) WHERE feed.id = :feedId)")
    fun observeGroupManagesFeed(feedId: String): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM feed JOIN group_rewrite_settings USING (groupId) WHERE feed.id = :feedId)")
    suspend fun groupManagesFeed(feedId: String): Boolean

    @Query("SELECT COUNT(*) FROM feed JOIN effective_feed_rewrite_settings ON feed.id = feedId WHERE groupId = :groupId")
    fun observeEnabledCount(groupId: String): Flow<Int>

    @Query("SELECT id FROM feed WHERE groupId = :groupId")
    suspend fun groupFeedIds(groupId: String): List<String>

    @Upsert
    suspend fun saveGroup(settings: GroupRewriteSettings)

    @Query("DELETE FROM group_rewrite_settings WHERE groupId = :groupId")
    suspend fun removeGroup(groupId: String)

    @Query("DELETE FROM feed_rewrite_settings WHERE feedId IN (SELECT id FROM feed WHERE groupId = :groupId)")
    suspend fun removeGroupFeedSettings(groupId: String)

    @Query(
        """
        UPDATE article SET rewriteStatus = 0, rewriteLanguage = NULL, rewriteAttemptAt = NULL
        WHERE rewriteStatus <> 0 AND feedId IN (SELECT id FROM feed WHERE groupId = :groupId)
        """
    )
    suspend fun releaseGroupPending(groupId: String)

    @Query(
        """
        SELECT EXISTS(SELECT 1 FROM article WHERE rewriteStatus <> 0
        AND NOT EXISTS (SELECT 1 FROM effective_feed_rewrite_settings WHERE feedId = article.feedId))
        """
    )
    fun observeOrphanedPending(): Flow<Boolean>

    @Query(
        """
        UPDATE article SET rewriteStatus = 0, rewriteLanguage = NULL, rewriteAttemptAt = NULL
        WHERE rewriteStatus <> 0
        AND NOT EXISTS (SELECT 1 FROM effective_feed_rewrite_settings WHERE feedId = article.feedId)
        """
    )
    suspend fun releaseOrphanedPending(): Int

    @Query(
        """
        SELECT id AS articleId, title, rewriteStatus AS status FROM article
        WHERE feedId = :feedId AND rewriteStatus <> 0
        ORDER BY date DESC, id
        """
    )
    fun observePending(feedId: String): Flow<List<PendingFeedRewrite>>

    @Query(
        """
        SELECT DISTINCT article.feedId FROM article
        INNER JOIN effective_feed_rewrite_settings ON effective_feed_rewrite_settings.feedId = article.feedId
        INNER JOIN feed ON feed.id = article.feedId
        WHERE article.rewriteStatus <> 0 AND effective_feed_rewrite_settings.accountId = :accountId
        AND (:rssAccountId IS NULL OR article.accountId = :rssAccountId)
        AND (:groupId IS NULL OR feed.groupId = :groupId)
        """
    )
    suspend fun pendingFeeds(accountId: String, rssAccountId: Int? = null, groupId: String? = null): List<String>

    @Query(
        """
        SELECT * FROM article WHERE feedId = :feedId AND rewriteStatus <> 0
        AND EXISTS (
            SELECT 1 FROM effective_feed_rewrite_settings
            WHERE feedId = :feedId AND accountId = :accountId
        )
        ORDER BY rewriteAttemptAt, date, id
        LIMIT :limit
        """
    )
    suspend fun pending(feedId: String, accountId: String, limit: Int): List<Article>

    @Query(
        """
        SELECT * FROM article WHERE id = :articleId AND rewriteStatus <> 0
        AND EXISTS (
            SELECT 1 FROM effective_feed_rewrite_settings
            WHERE feedId = article.feedId AND accountId = :accountId
        )
        """
    )
    suspend fun pendingArticle(articleId: String, accountId: String): Article?

    @Query(
        """
        UPDATE article SET rewriteStatus = :status, rewriteAttemptAt = :now WHERE id = :articleId AND rewriteStatus <> 0
        AND EXISTS (
            SELECT 1 FROM effective_feed_rewrite_settings
            WHERE feedId = article.feedId AND accountId = :accountId
        )
        """
    )
    suspend fun setPendingStatus(articleId: String, accountId: String, status: Int, now: Long = System.currentTimeMillis())

    @Query(
        """
        UPDATE article
        SET rewriteStatus = 0, rewriteLanguage = NULL, rewriteAttemptAt = NULL, rewrittenTitle = :title,
            rewrittenContent = :content
        WHERE id = :articleId AND rewriteStatus <> 0
        AND EXISTS (
            SELECT 1 FROM effective_feed_rewrite_settings
            WHERE feedId = article.feedId AND accountId = :accountId
        )
        """
    )
    suspend fun complete(articleId: String, accountId: String, title: String, content: String): Int

    @Query(
        """
        UPDATE article SET rewriteStatus = 0, rewriteLanguage = NULL, rewriteAttemptAt = NULL
        WHERE feedId = :feedId AND rewriteStatus <> 0
        """
    )
    suspend fun releasePending(feedId: String)
}
