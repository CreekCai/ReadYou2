package me.ash.reader.ui.page.home.feeds.drawer.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import me.ash.reader.domain.model.feed.Feed
import me.ash.reader.domain.model.feed.FeedRewriteSettings
import me.ash.reader.domain.model.feed.FeedRewriteStatus
import me.ash.reader.domain.model.feed.PendingFeedRewrite
import me.ash.reader.domain.service.ChatGptSessionState
import me.ash.reader.ui.component.base.RYDialog
import me.ash.reader.ui.component.base.RYSwitch
import me.ash.reader.ui.component.base.Subtitle

@Composable
internal fun FeedRewriteOptions(
    feed: Feed,
    viewModel: FeedOptionViewModel,
    onNavigateToChatGpt: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val session by viewModel.chatGptSession.collectAsState()
    val observed by remember(feed.id, viewModel) {
        viewModel.observeRewriteSettings(feed.id).map(::ObservedRewriteSettings)
    }.collectAsState(initial = null)
    val settings = observed?.settings
    val enabled = settings != null
    val authorized = settings?.let(viewModel::isRewriteAuthorized) == true
    val pending by remember(feed.id, viewModel) {
        viewModel.observePendingRewrites(feed.id)
    }.collectAsState(initial = emptyList())
    val defaultLanguage = stringResource(R.string.feed_rewrite_default_language)
    val title = stringResource(R.string.feed_rewrite_title)
    var setupLanguage by remember { mutableStateOf<String?>(null) }
    var showPending by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }

    fun save(language: String?) {
        if (saving) return
        saving = true
        saveFailed = false
        scope.launch {
            try {
                if (language == null) {
                    viewModel.disableRewrite(feed.id)
                } else {
                    viewModel.saveRewriteLanguage(feed.id, language)
                }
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

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    } else {
                        stringResource(R.string.feed_rewrite_description)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            RYSwitch(
                modifier = Modifier.semantics { contentDescription = title },
                activated = enabled,
                enable = observed != null && !saving && (enabled || session != ChatGptSessionState.Loading),
            ) {
                when {
                    enabled -> save(language = null)
                    session.canUseAi -> setupLanguage = defaultLanguage
                    else -> onNavigateToChatGpt()
                }
            }
        }

        if (settings != null) {
            if (!authorized && session != ChatGptSessionState.Loading) {
                Text(
                    text = stringResource(R.string.feed_rewrite_paused),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                enabled = !saving && session != ChatGptSessionState.Loading,
                onClick = {
                    if (session.canUseAi) {
                        setupLanguage = settings.language
                    } else {
                        onNavigateToChatGpt()
                    }
                },
            ) {
                val label = when {
                    authorized -> R.string.feed_rewrite_change_language
                    session.canUseAi -> R.string.feed_rewrite_authorize_again
                    else -> R.string.feed_rewrite_connect
                }
                Text(text = stringResource(label))
            }
            if (pending.isEmpty()) {
                Text(
                    text = stringResource(R.string.feed_rewrite_no_pending),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                TextButton(onClick = { showPending = true }) {
                    Text(text = stringResource(R.string.feed_rewrite_pending_count, pending.size))
                }
            }
        }
        if (saveFailed && setupLanguage == null) {
            Text(
                text = stringResource(R.string.feed_rewrite_save_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }

    setupLanguage?.let { language ->
        RYDialog(
            visible = true,
            onDismissRequest = {
                if (!saving) {
                    setupLanguage = null
                    saveFailed = false
                }
            },
            title = { Text(text = title) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(text = stringResource(R.string.feed_rewrite_consent, feed.name))
                    OutlinedTextField(
                        value = language,
                        onValueChange = { if (it.length <= 80) setupLanguage = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(text = stringResource(R.string.feed_rewrite_language)) },
                        singleLine = true,
                        enabled = !saving,
                    )
                    if (saveFailed) {
                        Text(
                            text = stringResource(R.string.feed_rewrite_save_failed),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !saving && language.isNotBlank() && session.canUseAi,
                    onClick = { save(language.trim()) },
                ) {
                    Text(text = stringResource(R.string.feed_rewrite_consent_save))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        setupLanguage = null
                        saveFailed = false
                    },
                ) {
                    Text(text = stringResource(R.string.cancel))
                }
            },
        )
    }

    if (showPending) {
        PendingFeedRewriteDialog(
            pending = pending,
            canRetry = authorized,
            onRetry = { viewModel.retryRewrites(feed.id) },
            onDismiss = { showPending = false },
        )
    }
}

private data class ObservedRewriteSettings(val settings: FeedRewriteSettings?)

@Composable
private fun PendingFeedRewriteDialog(
    pending: List<PendingFeedRewrite>,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    RYDialog(
        visible = true,
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.feed_rewrite_pending_title)) },
        text = {
            if (pending.isEmpty()) {
                Text(text = stringResource(R.string.feed_rewrite_no_pending))
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(pending, key = { it.articleId }) { article ->
                        Column {
                            Text(text = article.title, style = MaterialTheme.typography.bodyMedium)
                            val status = when (article.status) {
                                FeedRewriteStatus.WAITING_FOR_SOURCE -> R.string.feed_rewrite_waiting_source
                                FeedRewriteStatus.FAILED -> R.string.feed_rewrite_failed
                                FeedRewriteStatus.AUTHENTICATION_REQUIRED -> R.string.feed_rewrite_authentication_required
                                FeedRewriteStatus.PLAN_REQUIRED -> R.string.feed_rewrite_plan_required
                                FeedRewriteStatus.USAGE_LIMIT -> R.string.feed_rewrite_usage_limit
                                FeedRewriteStatus.NETWORK_ERROR -> R.string.feed_rewrite_network_error
                                else -> R.string.feed_rewrite_queued
                            }
                            Text(
                                text = stringResource(status),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (pending.isNotEmpty() && canRetry) {
                TextButton(onClick = {
                    onRetry()
                    onDismiss()
                }) {
                    Text(text = stringResource(R.string.feed_rewrite_retry))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.close))
            }
        },
    )
}
