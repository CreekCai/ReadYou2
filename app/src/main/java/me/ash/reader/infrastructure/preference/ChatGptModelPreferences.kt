package me.ash.reader.infrastructure.preference

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import me.ash.reader.domain.service.ChatGptEffort
import me.ash.reader.domain.service.ChatGptModelChoice
import me.ash.reader.ui.ext.dataStore

enum class ChatGptReadingTask(modelName: String, effortName: String) {
    Summary("chatGptSummaryModel", "chatGptSummaryEffort"),
    Translation("chatGptTranslationModel", "chatGptTranslationEffort"),
    FeedRewrite("chatGptFeedRewriteModel", "chatGptFeedRewriteEffort");

    private val modelKey = stringPreferencesKey(modelName)
    private val effortKey = stringPreferencesKey(effortName)

    fun choice(preferences: Preferences): ChatGptModelChoice = ChatGptModelChoice(
        slug = preferences[modelKey],
        effort = ChatGptEffort.entries.firstOrNull { it.value == preferences[effortKey] }
            ?: ChatGptEffort.Default,
    )

    suspend fun save(context: Context, choice: ChatGptModelChoice) {
        context.dataStore.edit { preferences ->
            choice.slug?.let { preferences[modelKey] = it } ?: preferences.remove(modelKey)
            choice.effort.value?.let { preferences[effortKey] = it } ?: preferences.remove(effortKey)
        }
    }
}
