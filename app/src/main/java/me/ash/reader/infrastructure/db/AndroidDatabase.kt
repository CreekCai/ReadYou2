package me.ash.reader.infrastructure.db

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import me.ash.reader.domain.model.account.*
import me.ash.reader.domain.model.account.security.DESUtils
import me.ash.reader.domain.model.article.ArchivedArticle
import me.ash.reader.domain.model.article.Article
import me.ash.reader.domain.model.article.ArticleAiContent
import me.ash.reader.domain.model.feed.Feed
import me.ash.reader.domain.model.feed.EFFECTIVE_REWRITES_QUERY
import me.ash.reader.domain.model.feed.EFFECTIVE_REWRITES_QUERY_V15
import me.ash.reader.domain.model.feed.EffectiveFeedRewriteSettings
import me.ash.reader.domain.model.feed.FeedRewriteSettings
import me.ash.reader.domain.model.feed.GroupRewriteSettings
import me.ash.reader.domain.model.group.Group
import me.ash.reader.domain.repository.AccountDao
import me.ash.reader.domain.repository.ArticleAiContentDao
import me.ash.reader.domain.repository.ArticleDao
import me.ash.reader.domain.repository.FeedDao
import me.ash.reader.domain.repository.FeedRewriteDao
import me.ash.reader.domain.repository.GroupDao
import me.ash.reader.infrastructure.preference.*
import me.ash.reader.ui.ext.toInt
import java.util.*

@Database(
    entities = [
        Account::class,
        Feed::class,
        Article::class,
        Group::class,
        ArchivedArticle::class,
        ArticleAiContent::class,
        FeedRewriteSettings::class,
        GroupRewriteSettings::class,
    ],
    views = [EffectiveFeedRewriteSettings::class],
    version = 16,
    autoMigrations = [
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 5, to = 7),
        AutoMigration(from = 6, to = 7),
    ]
)
@TypeConverters(
    AndroidDatabase.DateConverters::class,
    AccountTypeConverters::class,
    SyncIntervalConverters::class,
    SyncOnStartConverters::class,
    SyncOnlyOnWiFiConverters::class,
    SyncOnlyWhenChargingConverters::class,
    KeepArchivedConverters::class,
    SyncBlockListConverters::class,
)
abstract class AndroidDatabase : RoomDatabase() {

    abstract fun accountDao(): AccountDao
    abstract fun feedDao(): FeedDao
    abstract fun feedRewriteDao(): FeedRewriteDao
    abstract fun articleDao(): ArticleDao
    abstract fun articleAiContentDao(): ArticleAiContentDao
    abstract fun groupDao(): GroupDao

    companion object {

        private var instance: AndroidDatabase? = null

        fun getInstance(context: Context): AndroidDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AndroidDatabase::class.java,
                    "Reader"
                ).addMigrations(*allMigrations).build().also {
                    instance = it
                }
            }
        }
    }

    class DateConverters {

        @TypeConverter
        fun toDate(dateLong: Long?): Date? {
            return dateLong?.let { Date(it) }
        }

        @TypeConverter
        fun fromDate(date: Date?): Long? {
            return date?.time
        }
    }
}

val allMigrations = arrayOf(
    MIGRATION_1_2,
    MIGRATION_2_3,
    MIGRATION_3_4,
    MIGRATION_4_5,
    MIGRATION_7_8,
    *Array(5) { RetireKnowledgeMigration(8 + it) },
    FeedRewriteMigration,
    GroupRewriteMigration,
    RewritePublicationDateMigration,
)

object RewritePublicationDateMigration : Migration(15, 16) {
    override fun migrate(database: SupportSQLiteDatabase) {
        val upgradedAt = System.currentTimeMillis()
        database.execSQL("DROP VIEW `effective_feed_rewrite_settings`")
        for (table in listOf("feed_rewrite_settings", "group_rewrite_settings")) {
            database.execSQL("ALTER TABLE $table ADD COLUMN enabledAt INTEGER NOT NULL DEFAULT 0")
            database.execSQL("UPDATE $table SET enabledAt = ?", arrayOf(upgradedAt))
        }
        database.execSQL("CREATE VIEW `effective_feed_rewrite_settings` AS $EFFECTIVE_REWRITES_QUERY")
        // Earlier versions did not record when automatic rewriting was enabled.
        database.execSQL(
            "UPDATE article SET rewriteStatus = 0, rewriteLanguage = NULL, rewriteAttemptAt = NULL " +
                "WHERE rewriteStatus <> 0"
        )
    }
}

object GroupRewriteMigration : Migration(14, 15) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE group_rewrite_settings (
                groupId TEXT NOT NULL PRIMARY KEY, language TEXT NOT NULL, accountId TEXT NOT NULL,
                FOREIGN KEY(groupId) REFERENCES `group`(id) ON UPDATE CASCADE ON DELETE CASCADE
            )
            """.trimIndent()
        )
        database.execSQL("CREATE VIEW `effective_feed_rewrite_settings` AS $EFFECTIVE_REWRITES_QUERY_V15")
    }
}

object FeedRewriteMigration : Migration(13, 14) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE article ADD COLUMN rewriteStatus INTEGER NOT NULL DEFAULT 0")
        database.execSQL("ALTER TABLE article ADD COLUMN rewriteLanguage TEXT")
        database.execSQL("ALTER TABLE article ADD COLUMN rewriteAttemptAt INTEGER")
        database.execSQL("ALTER TABLE article ADD COLUMN rewriteSourceIsFull INTEGER NOT NULL DEFAULT 0")
        database.execSQL("ALTER TABLE article ADD COLUMN rewriteLinkIsArticle INTEGER NOT NULL DEFAULT 1")
        database.execSQL("ALTER TABLE article ADD COLUMN rewrittenTitle TEXT")
        database.execSQL("ALTER TABLE article ADD COLUMN rewrittenContent TEXT")
        database.execSQL(
            """
            CREATE TABLE feed_rewrite_settings (
                feedId TEXT NOT NULL PRIMARY KEY, language TEXT NOT NULL, accountId TEXT NOT NULL,
                FOREIGN KEY(feedId) REFERENCES feed(id) ON UPDATE CASCADE ON DELETE CASCADE
            )
            """.trimIndent()
        )
    }
}

@Suppress("ClassName")
object MIGRATION_1_2 : Migration(1, 2) {

    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            ALTER TABLE article ADD COLUMN img TEXT DEFAULT NULL
            """.trimIndent()
        )
    }
}

@Suppress("ClassName")
object MIGRATION_2_3 : Migration(2, 3) {

    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            ALTER TABLE article ADD COLUMN updateAt INTEGER DEFAULT ${System.currentTimeMillis()}
            """.trimIndent()
        )
        database.execSQL(
            """
            ALTER TABLE account ADD COLUMN syncInterval INTEGER NOT NULL DEFAULT ${SyncIntervalPreference.default.value}
            """.trimIndent()
        )
        database.execSQL(
            """
            ALTER TABLE account ADD COLUMN syncOnStart INTEGER NOT NULL DEFAULT ${SyncOnStartPreference.default.value.toInt()}
            """.trimIndent()
        )
        database.execSQL(
            """
            ALTER TABLE account ADD COLUMN syncOnlyOnWiFi INTEGER NOT NULL DEFAULT ${SyncOnlyOnWiFiPreference.default.value.toInt()}
            """.trimIndent()
        )
        database.execSQL(
            """
            ALTER TABLE account ADD COLUMN syncOnlyWhenCharging INTEGER NOT NULL DEFAULT ${SyncOnlyWhenChargingPreference.default.value.toInt()}
            """.trimIndent()
        )
        database.execSQL(
            """
            ALTER TABLE account ADD COLUMN keepArchived INTEGER NOT NULL DEFAULT ${KeepArchivedPreference.default.value}
            """.trimIndent()
        )
        database.execSQL(
            """
            ALTER TABLE account ADD COLUMN syncBlockList TEXT NOT NULL DEFAULT ''
            """.trimIndent()
        )
    }
}

@Suppress("ClassName")
object MIGRATION_3_4 : Migration(3, 4) {

    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            ALTER TABLE account ADD COLUMN securityKey TEXT DEFAULT '${DESUtils.empty}'
            """.trimIndent()
        )
    }
}

@Suppress("ClassName")
object MIGRATION_4_5 : Migration(4, 5) {

    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            ALTER TABLE account ADD COLUMN lastArticleId TEXT DEFAULT NULL
            """.trimIndent()
        )
    }
}

@Suppress("ClassName")
object MIGRATION_7_8 : Migration(7, 8) {

    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS article_ai_content (
                articleId TEXT NOT NULL,
                type TEXT NOT NULL,
                status INTEGER NOT NULL,
                content TEXT DEFAULT NULL,
                model TEXT DEFAULT NULL,
                prompt TEXT DEFAULT NULL,
                errorMessage TEXT DEFAULT NULL,
                updatedAt INTEGER NOT NULL,
                PRIMARY KEY(articleId, type),
                FOREIGN KEY(articleId) REFERENCES article(id)
                ON UPDATE CASCADE ON DELETE CASCADE
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE INDEX IF NOT EXISTS index_article_ai_content_articleId
            ON article_ai_content(articleId)
            """.trimIndent()
        )
    }
}

/** Retired tables are deliberately left intact for recovery; Room ignores extra tables. */
class RetireKnowledgeMigration(from: Int) : Migration(from, 13) {
    override fun migrate(database: SupportSQLiteDatabase) = Unit
}
