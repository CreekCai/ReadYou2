package me.ash.reader.domain.model.feed

import androidx.room.DatabaseView
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import me.ash.reader.domain.model.group.Group

@Entity(
    tableName = "group_rewrite_settings",
    foreignKeys = [ForeignKey(
        entity = Group::class,
        parentColumns = ["id"],
        childColumns = ["groupId"],
        onDelete = ForeignKey.CASCADE,
        onUpdate = ForeignKey.CASCADE,
    )],
)
data class GroupRewriteSettings(
    @PrimaryKey val groupId: String,
    val language: String,
    val accountId: String,
)

internal const val EFFECTIVE_REWRITES_QUERY =
    "SELECT feed.id AS feedId, COALESCE(group_setting.language, feed_setting.language) AS language, " +
        "COALESCE(group_setting.accountId, feed_setting.accountId) AS accountId FROM feed " +
        "LEFT JOIN group_rewrite_settings AS group_setting ON group_setting.groupId = feed.groupId " +
        "LEFT JOIN feed_rewrite_settings AS feed_setting ON feed_setting.feedId = feed.id " +
        "WHERE group_setting.groupId IS NOT NULL OR feed_setting.feedId IS NOT NULL"

@DatabaseView(value = EFFECTIVE_REWRITES_QUERY, viewName = "effective_feed_rewrite_settings")
data class EffectiveFeedRewriteSettings(val feedId: String, val language: String, val accountId: String)
