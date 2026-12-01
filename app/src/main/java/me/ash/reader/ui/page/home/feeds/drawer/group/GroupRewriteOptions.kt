package me.ash.reader.ui.page.home.feeds.drawer.group

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.ash.reader.R
import me.ash.reader.domain.model.feed.GroupRewriteSettings
import me.ash.reader.domain.model.group.Group
import me.ash.reader.domain.service.ChatGptSessionState
import me.ash.reader.ui.component.base.RYSwitch
import me.ash.reader.ui.component.base.Subtitle
import me.ash.reader.ui.page.home.feeds.drawer.RewriteLanguageDialog

@Composable
internal fun GroupRewriteOptions(
    group: Group,
    viewModel: GroupOptionViewModel,
    onNavigateToChatGpt: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val session by viewModel.chatGptSession.collectAsState()
    val accountId by viewModel.chatGptAccountId.collectAsState()
    val observed by remember(group.id, viewModel) {
        viewModel.observeRewriteSettings(group.id).map(::ObservedGroupRewrite)
    }.collectAsState(initial = null)
    val enabledCount by remember(group.id, viewModel) {
        viewModel.observeEnabledRewrites(group.id)
    }.collectAsState(initial = 0)
    val settings = observed?.settings
    val title = stringResource(R.string.group_rewrite_title)
    val defaultLanguage = stringResource(R.string.feed_rewrite_default_language)
    var setupLanguage by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }

    fun save(language: String?) {
        if (saving) return
        saving = true
        saveFailed = false
        scope.launch {
            try {
                if (language == null) viewModel.disableRewrite(group.id)
                else viewModel.enableRewrite(group.id, language)
                setupLanguage = null
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                saveFailed = true
            } finally {
                saving = false
            }
        }
    }

    Column(
        modifier = Modifier.padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Subtitle(text = title)
                Text(
                    text = if (settings != null) {
                        stringResource(R.string.feed_rewrite_selected_language, settings.language)
                    } else stringResource(R.string.group_rewrite_description),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            RYSwitch(
                modifier = Modifier.semantics { contentDescription = title },
                activated = settings != null,
                enable = observed != null && !saving &&
                    (settings != null || session != ChatGptSessionState.Loading),
            ) {
                when {
                    settings != null -> save(null)
                    session.canUseAi -> setupLanguage = defaultLanguage
                    else -> onNavigateToChatGpt()
                }
            }
        }

        if (settings != null) {
            val authorized = accountId == settings.accountId
            if (!authorized && session != ChatGptSessionState.Loading) {
                Text(stringResource(R.string.feed_rewrite_paused), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(
                enabled = !saving && session != ChatGptSessionState.Loading,
                onClick = {
                    if (session.canUseAi) setupLanguage = settings.language
                    else onNavigateToChatGpt()
                },
            ) {
                Text(stringResource(when {
                    authorized -> R.string.feed_rewrite_change_language
                    session.canUseAi -> R.string.feed_rewrite_authorize_again
                    else -> R.string.feed_rewrite_connect
                }))
            }
        } else if (observed != null && enabledCount > 0) {
            TextButton(enabled = !saving, onClick = { save(null) }) {
                Text(stringResource(R.string.group_rewrite_disable_all))
            }
        }
        if (saveFailed && setupLanguage == null) {
            Text(stringResource(R.string.feed_rewrite_save_failed), color = MaterialTheme.colorScheme.error)
        }
    }

    setupLanguage?.let { language ->
        RewriteLanguageDialog(
            title = title,
            consent = stringResource(R.string.group_rewrite_consent, group.name),
            language = language,
            saving = saving,
            saveFailed = saveFailed,
            canUseAi = session.canUseAi,
            onLanguageChange = { setupLanguage = it },
            onSave = { save(language.trim()) },
            onDismiss = {
                setupLanguage = null
                saveFailed = false
            },
        )
    }
}

private data class ObservedGroupRewrite(val settings: GroupRewriteSettings?)
