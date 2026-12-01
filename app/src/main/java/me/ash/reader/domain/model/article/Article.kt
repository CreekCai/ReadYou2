package me.ash.reader.domain.model.article

import androidx.room.*
import me.ash.reader.domain.model.feed.Feed
import java.util.*

/**
 * TODO: Add class description
 */
@Entity(
    tableName = "article",
    foreignKeys = [ForeignKey(
        entity = Feed::class,
        parentColumns = ["id"],
        childColumns = ["feedId"],
        onDelete = ForeignKey.CASCADE,
        onUpdate = ForeignKey.CASCADE
    )]
)
data class Article(
    @PrimaryKey
    var id: String,
    @ColumnInfo
    var date: Date,
    @ColumnInfo
    var title: String,
    @ColumnInfo
    var author: String? = null,
    @ColumnInfo
    var rawDescription: String,
    @ColumnInfo
    var shortDescription: String,
    @ColumnInfo
    @Deprecated("fullContent is the same as rawDescription")
    var fullContent: String? = null,
    @ColumnInfo
    var img: String? = null,
    @ColumnInfo
    var link: String,
    @ColumnInfo(index = true)
    var feedId: String,
    @ColumnInfo(index = true)
    var accountId: Int,
    @ColumnInfo
    var isUnread: Boolean = true,
    @ColumnInfo
    var isStarred: Boolean = false,
    @ColumnInfo
    var isReadLater: Boolean = false,
    @ColumnInfo
    var updateAt: Date? = null,
    @ColumnInfo(defaultValue = "0")
    val rewriteStatus: Int = 0,
    val rewriteLanguage: String? = null,
    val rewriteAttemptAt: Long? = null,
    @ColumnInfo(defaultValue = "0")
    val rewriteSourceIsFull: Boolean = false,
    @ColumnInfo(defaultValue = "1")
    val rewriteLinkIsArticle: Boolean = true,
    val rewrittenTitle: String? = null,
    val rewrittenContent: String? = null,
) {

    @Ignore
    var hasPublishedDate: Boolean = false

    @Ignore
    var dateString: String? = null

    val displayTitle: String
        get() = rewrittenTitle ?: title

    val displayDescription: String
        get() = rewrittenContent?.take(280) ?: shortDescription
}
