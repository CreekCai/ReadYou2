package me.ash.reader.infrastructure.preference

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import me.ash.reader.ui.ext.dataStore

object ChatGptTranslationPreference {
    const val keyName = "chatGptTranslationLanguage"
    const val defaultLanguage = "简体中文"
    private val key = stringPreferencesKey(keyName)
    private val previewKey = booleanPreferencesKey("chatGptTranslationPreview")
    private val languagePattern = Regex("[\\p{L}\\p{M}\\p{N} ()-]{1,64}")

    fun isValid(value: String) = languagePattern.matches(value.trim())

    fun language(preferences: Preferences): String =
        preferences[key]?.trim()?.takeIf(::isValid) ?: defaultLanguage

    fun previewEnabled(preferences: Preferences): Boolean = preferences[previewKey] ?: false

    suspend fun savePreview(context: Context, enabled: Boolean) {
        context.dataStore.edit { it[previewKey] = enabled }
    }

    suspend fun save(context: Context, value: String) {
        require(isValid(value))
        context.dataStore.edit { it[key] = value.trim() }
    }
}

internal object RemoveLegacyAiPreferences : DataMigration<Preferences> {
    val keyNames = setOf(
        "aiProvider", "geminiApiKey", "geminiModel", "geminiTranslationModel", "geminiInsightModel",
        "geminiPrompt", "geminiTranslationPrompt", "geminiInsightPrompt", "codexApiKey",
        "codexModel", "codexTranslationModel", "codexInsightModel", "openAiBaseUrl",
        "geminiExplanationModel", "codexExplanationModel", "explanationPrompt", "explanationSearch",
    )

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData.asMap().keys.any { it.name in keyNames }

    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData.toMutablePreferences().apply {
            currentData.asMap().keys.filter { it.name in keyNames }.forEach { remove(it) }
        }

    override suspend fun cleanUp() = Unit
}
