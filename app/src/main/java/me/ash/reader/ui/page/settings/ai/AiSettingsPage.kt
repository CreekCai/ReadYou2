package me.ash.reader.ui.page.settings.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import me.ash.reader.R
import me.ash.reader.domain.service.ChatGptSessionState
import me.ash.reader.infrastructure.preference.ChatGptTranslationPreference
import me.ash.reader.infrastructure.preference.LocalSettings
import me.ash.reader.ui.component.base.DisplayText
import me.ash.reader.ui.component.base.FeedbackIconButton
import me.ash.reader.ui.component.base.RYScaffold

@Composable
fun AiSettingsPage(
    onBack: () -> Unit,
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val session by viewModel.session.collectAsState()
    val email by viewModel.email.collectAsState()
    val hasRegistration by viewModel.hasRegistration.collectAsState()
    val showWelcome by viewModel.showWelcome.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val message by viewModel.message.collectAsState()
    val uriHandler = LocalUriHandler.current
    val savedLanguage = LocalSettings.current.chatGptTranslationLanguage
    var language by rememberSaveable(savedLanguage) { mutableStateOf(savedLanguage) }
    val canSave = !busy && language.trim() != savedLanguage &&
        ChatGptTranslationPreference.isValid(language)
    fun saveLanguage() {
        if (canSave) viewModel.saveLanguage(language)
    }

    RYScaffold(
        navigationIcon = {
            FeedbackIconButton(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.back),
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = onBack,
            )
        },
        content = {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { DisplayText(text = stringResource(R.string.chatgpt_title), desc = "") }
                item {
                    Text(
                        stringResource(R.string.chatgpt_plan_desc),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                item {
                    val status = when (session) {
                        ChatGptSessionState.Loading -> R.string.loading
                        ChatGptSessionState.SignedOut -> R.string.chatgpt_signed_out
                        ChatGptSessionState.NeedsPlanAuthorization -> R.string.chatgpt_needs_plan
                        ChatGptSessionState.Connected -> R.string.chatgpt_connected
                    }
                    Text(stringResource(status), style = MaterialTheme.typography.titleMedium)
                    email?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
                if (busy || session == ChatGptSessionState.Loading) {
                    item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
                }
                if (!session.canUseAi && session != ChatGptSessionState.Loading) {
                    item {
                        Button(onClick = { viewModel.connect() }, enabled = !busy) {
                            Text(stringResource(R.string.chatgpt_sign_in))
                        }
                    }
                    if (hasRegistration) {
                        item {
                            TextButton(onClick = { viewModel.connect(otherAccount = true) }, enabled = !busy) {
                                Text(stringResource(R.string.chatgpt_use_other_account))
                            }
                        }
                    }
                }
                item {
                    TextButton(onClick = { uriHandler.openUri(CHATGPT_USAGE_PAGE) }) {
                        Text(stringResource(R.string.chatgpt_manage_usage))
                    }
                }
                if (session.canUseAi || session == ChatGptSessionState.NeedsPlanAuthorization) {
                    item {
                        TextButton(onClick = viewModel::signOut, enabled = !busy) {
                            Text(stringResource(R.string.chatgpt_sign_out))
                        }
                    }
                }
                message?.let { messageId ->
                    item { Text(stringResource(messageId), color = MaterialTheme.colorScheme.error) }
                }
                item {
                    OutlinedTextField(
                        value = language,
                        onValueChange = { if (it.length <= 64) language = it },
                        label = { Text(stringResource(R.string.chatgpt_translation_language)) },
                        supportingText = { Text(stringResource(R.string.chatgpt_translation_language_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { saveLanguage() }),
                    )
                }
                item {
                    Button(onClick = ::saveLanguage, enabled = canSave) {
                        Text(stringResource(R.string.save))
                    }
                }
            }
        },
    )
    if (showWelcome) {
        AlertDialog(
            onDismissRequest = viewModel::dismissWelcome,
            title = { Text(stringResource(R.string.chatgpt_connected)) },
            text = { Text(stringResource(R.string.chatgpt_plan_desc)) },
            confirmButton = {
                TextButton(onClick = viewModel::dismissWelcome) {
                    Text(stringResource(R.string.chatgpt_welcome_done))
                }
            },
        )
    }
}

private const val CHATGPT_USAGE_PAGE = "https://chatgpt.com/settings/usage"
