package me.ash.reader.ui.page.settings.ai

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import me.ash.reader.R
import me.ash.reader.domain.service.ChatGptException
import me.ash.reader.domain.service.ChatGptFailure
import me.ash.reader.domain.service.ChatGptService
import me.ash.reader.domain.service.ChatGptModel
import me.ash.reader.domain.service.ChatGptModelChoice
import me.ash.reader.infrastructure.preference.ChatGptReadingTask
import me.ash.reader.infrastructure.preference.ChatGptTranslationPreference
import me.ash.reader.ui.ext.dataStore

@HiltViewModel
class AiSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val chatGptService: ChatGptService,
) : ViewModel() {
    val session = chatGptService.session
    val email = chatGptService.email
    val hasRegistration = chatGptService.hasRegistration
    val showWelcome = chatGptService.showWelcome
    val preferences = context.dataStore.data
    private val refresh = MutableStateFlow(0)
    private val _modelCatalog = MutableStateFlow(ModelCatalog())
    val modelCatalog = _modelCatalog.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _message = MutableStateFlow<Int?>(null)
    val message = _message.asStateFlow()

    init {
        viewModelScope.launch {
            combine(chatGptService.authorizedAccountId, refresh) { account, _ -> account }
                .collectLatest { account ->
                    _modelCatalog.value = ModelCatalog(loading = account != null)
                    if (account != null) {
                        try {
                            _modelCatalog.value = ModelCatalog(models = chatGptService.availableModels(account))
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            _modelCatalog.value = ModelCatalog(failed = true)
                        }
                    }
                }
        }
    }

    fun refreshModels() { refresh.value++ }

    fun saveModel(task: ChatGptReadingTask, choice: ChatGptModelChoice) =
        runAction(R.string.chatgpt_language_save_failed) { task.save(context, choice) }

    fun connect(otherAccount: Boolean = false) = runAction(R.string.chatgpt_sign_in_failed) {
        chatGptService.signIn(otherAccount)
    }

    fun signOut() = runAction(R.string.chatgpt_sign_out_failed) {
        if (!chatGptService.signOut()) _message.value = R.string.chatgpt_revoke_unconfirmed
    }

    fun saveLanguage(language: String) = runAction(R.string.chatgpt_language_save_failed) {
        ChatGptTranslationPreference.save(context, language)
    }

    fun saveTranslationPreview(enabled: Boolean) = runAction(R.string.chatgpt_language_save_failed) {
        ChatGptTranslationPreference.savePreview(context, enabled)
    }

    fun dismissWelcome() = runAction(R.string.chatgpt_language_save_failed) {
        chatGptService.dismissWelcome()
    }

    private fun runAction(@StringRes errorMessage: Int, action: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        _message.value = null
        viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: ChatGptException) {
                _message.value = when (error.reason) {
                    ChatGptFailure.Network -> R.string.chatgpt_unreachable
                    else -> errorMessage
                }
            } catch (_: Exception) {
                _message.value = errorMessage
            } finally {
                _busy.value = false
            }
        }
    }
}

data class ModelCatalog(
    val models: List<ChatGptModel> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
)
