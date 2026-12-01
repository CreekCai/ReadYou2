package me.ash.reader.infrastructure.preference

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import me.ash.reader.domain.service.ChatGptEffort
import me.ash.reader.domain.service.ChatGptModelChoice
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatGptModelPreferencesTest {
    @Test
    fun feedRewriteUsesItsOwnModelAndEffort() {
        val preferences = preferencesOf(
            stringPreferencesKey("chatGptSummaryModel") to "gpt-6.2-sol",
            stringPreferencesKey("chatGptTranslationEffort") to "high",
            stringPreferencesKey("chatGptFeedRewriteModel") to "gpt-6.1-terra",
            stringPreferencesKey("chatGptFeedRewriteEffort") to "low",
        )

        assertEquals(
            ChatGptModelChoice("gpt-6.1-terra", ChatGptEffort.Low),
            ChatGptReadingTask.FeedRewrite.choice(preferences),
        )
        assertEquals(ChatGptModelChoice("gpt-6.2-sol"), ChatGptReadingTask.Summary.choice(preferences))
        assertEquals(ChatGptEffort.High, ChatGptReadingTask.Translation.choice(preferences).effort)
        assertEquals(ChatGptModelChoice(), ChatGptReadingTask.FeedRewrite.choice(emptyPreferences()))
    }
}
