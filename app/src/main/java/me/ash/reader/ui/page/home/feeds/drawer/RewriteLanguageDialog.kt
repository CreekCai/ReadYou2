package me.ash.reader.ui.page.home.feeds.drawer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.ash.reader.R
import me.ash.reader.ui.component.base.RYDialog

@Composable
internal fun RewriteLanguageDialog(
    title: String,
    consent: String,
    language: String,
    saving: Boolean,
    saveFailed: Boolean,
    canUseAi: Boolean,
    onLanguageChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    RYDialog(
        visible = true,
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(consent)
                OutlinedTextField(
                    value = language,
                    onValueChange = { if (it.length <= 80) onLanguageChange(it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.feed_rewrite_language)) },
                    singleLine = true,
                    enabled = !saving,
                )
                if (saveFailed) {
                    Text(
                        stringResource(R.string.feed_rewrite_save_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && language.isNotBlank() && canUseAi, onClick = onSave) {
                Text(stringResource(R.string.feed_rewrite_consent_save))
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
