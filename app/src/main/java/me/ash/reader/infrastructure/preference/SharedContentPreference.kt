package me.ash.reader.infrastructure.preference

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.ash.reader.R
import me.ash.reader.infrastructure.share.GetNotePublisher
import me.ash.reader.infrastructure.share.TypeChoPublisher
import me.ash.reader.ui.ext.DataStoreKey
import me.ash.reader.ui.ext.DataStoreKey.Companion.sharedContent
import me.ash.reader.ui.ext.dataStore
import me.ash.reader.ui.ext.orNotEmpty
import me.ash.reader.ui.ext.put

val LocalSharedContent = compositionLocalOf<SharedContentPreference> { SharedContentPreference.default }

sealed class SharedContentPreference(val value: Int) : Preference() {
    object TitleAndLink : SharedContentPreference(1)
    object FullContent : SharedContentPreference(2)
    object TypeCho : SharedContentPreference(3)
    object GetNote : SharedContentPreference(4)

    override fun put(context: Context, scope: CoroutineScope) {
        scope.launch {
            context.dataStore.put(
                DataStoreKey.sharedContent,
                value
            )
        }
    }

    @Stable
    fun toDesc(context: Context): String =
        when (this) {
            TitleAndLink -> context.getString(R.string.title_and_link)
            FullContent -> context.getString(R.string.share_original_content)
            TypeCho -> context.getString(R.string.share_to_typecho)
            GetNote -> context.getString(R.string.share_to_get_note)
        }

    fun share(
        context: Context,
        title: String?,
        link: String?,
        content: String? = null,
        typeChoEndpoint: String = "",
        typeChoHomeUrl: String = "",
        typeChoUsername: String = "",
        typeChoPassword: String = "",
        typeChoExpirationMinutes: String = "",
        getNoteApiKey: String = "",
        getNoteClientId: String = "",
        getNoteTopicId: String = "",
    ) {
        when (this) {
            TitleAndLink -> share(context, title.orNotEmpty { it + "\n" } + link.orEmpty())
            FullContent -> share(context, content.orEmpty().ifBlank { link.orEmpty() })
            TypeCho ->
                TypeChoPublisher.upload(
                    context = context,
                    endpoint = typeChoEndpoint,
                    homeUrl = typeChoHomeUrl,
                    username = typeChoUsername,
                    password = typeChoPassword,
                    expirationMinutes = typeChoExpirationMinutes,
                    title = title.orEmpty(),
                    link = link.orEmpty(),
                    content = content.orEmpty(),
                )
            GetNote ->
                GetNotePublisher.upload(
                    context = context,
                    apiKey = getNoteApiKey,
                    clientId = getNoteClientId,
                    topicId = getNoteTopicId,
                    title = title.orEmpty(),
                    link = link.orEmpty(),
                    content = content.orEmpty(),
                )
        }
    }

    private fun share(context: Context, content: String) {
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_TEXT, content)
            type = "text/plain"
        }, context.getString(R.string.share)))
    }

    companion object {

        val default = TitleAndLink
        val values = listOf(TitleAndLink, FullContent, TypeCho)

        fun fromPreferences(preferences: Preferences): SharedContentPreference =
            when (preferences[DataStoreKey.keys[sharedContent]?.key as Preferences.Key<Int>]) {
                0 -> TitleAndLink
                1 -> TitleAndLink
                2 -> FullContent
                3 -> TypeCho
                4 -> default
                else -> default
            }
    }
}
