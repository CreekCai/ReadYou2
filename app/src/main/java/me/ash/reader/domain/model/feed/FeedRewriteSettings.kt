package me.ash.reader.domain.model.feed

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

@Entity(
    tableName = "feed_rewrite_settings",
    foreignKeys = [
        ForeignKey(
            entity = Feed::class,
            parentColumns = ["id"],
            childColumns = ["feedId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        )
    ],
)
data class FeedRewriteSettings(
    @PrimaryKey val feedId: String,
    val language: String,
    val accountId: String,
    @ColumnInfo(defaultValue = "0") val enabledAt: Long,
)

data class PendingFeedRewrite(val articleId: String, val title: String, val status: Int)
object FeedRewriteStatus {
    const val QUEUED = 1
    const val WAITING_FOR_SOURCE = 2
    const val FAILED = 3
    const val AUTHENTICATION_REQUIRED = 4
    const val PLAN_REQUIRED = 5
    const val USAGE_LIMIT = 6
    const val NETWORK_ERROR = 7
}
