package me.ash.reader.domain.model.feed

import androidx.room.ColumnInfo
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
    @ColumnInfo(defaultValue = "0") val enabledAt: Long,
)

private const val REWRITE_SETTINGS_COLUMNS =
    "SELECT feed.id AS feedId, COALESCE(group_setting.language, feed_setting.language) AS language, " +
        "COALESCE(group_setting.accountId, feed_setting.accountId) AS accountId"

private const val REWRITE_SETTINGS_JOINS =
    " FROM feed LEFT JOIN group_rewrite_settings AS group_setting ON group_setting.groupId = feed.groupId " +
        "LEFT JOIN feed_rewrite_settings AS feed_setting ON feed_setting.feedId = feed.id " +
        "WHERE group_setting.groupId IS NOT NULL OR feed_setting.feedId IS NOT NULL"

internal const val EFFECTIVE_REWRITES_QUERY_V15 = REWRITE_SETTINGS_COLUMNS + REWRITE_SETTINGS_JOINS

internal const val EFFECTIVE_REWRITES_QUERY =
    REWRITE_SETTINGS_COLUMNS + ", COALESCE(group_setting.enabledAt, feed_setting.enabledAt) AS enabledAt" +
        REWRITE_SETTINGS_JOINS

@DatabaseView(value = EFFECTIVE_REWRITES_QUERY, viewName = "effective_feed_rewrite_settings")
data class EffectiveFeedRewriteSettings(
    val feedId: String,
    val language: String,
    val accountId: String,
    val enabledAt: Long,
)
