package me.ash.reader.ui.page.home.reading

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import me.ash.reader.R
import me.ash.reader.infrastructure.preference.LocalReadingTextLineHeight
import me.ash.reader.ui.component.reader.LocalTextContentWidth
import me.ash.reader.ui.component.reader.bodyStyle
import me.ash.reader.ui.component.reader.textHorizontalPadding
import me.ash.reader.ui.page.adaptive.ReaderTranslationPreview

@Composable
internal fun TranslationPreviewModeButtons(
    showingTranslation: Boolean,
    translationAvailable: Boolean,
    onSelect: (Boolean) -> Unit,
) {
    Row {
        for (translation in listOf(false, true)) {
            val label = when {
                !translation -> R.string.reader_translation_original_tab
                translationAvailable -> R.string.reader_translation_preview_tab
                else -> R.string.reader_translation_preparing
            }
            val active = showingTranslation == translation
            TextButton(
                onClick = { onSelect(translation) },
                enabled = !translation || translationAvailable,
                contentPadding = PaddingValues(horizontal = 7.dp),
                modifier = Modifier.semantics { selected = active },
            ) {
                Text(
                    text = stringResource(label),
                    color = if (active) MaterialTheme.colorScheme.primary else
                        MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun TranslationPreviewPane(preview: ReaderTranslationPreview, listState: LazyListState) {
    val text = preview.text
    val width = LocalTextContentWidth.current
    val style = bodyStyle()
    val lineHeight = LocalReadingTextLineHeight.current
    val horizontalPadding = textHorizontalPadding().dp
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        SelectionContainer {
            Box(
                modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                LazyColumn(
                    modifier = Modifier.widthIn(max = width).fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(
                        start = horizontalPadding,
                        end = horizontalPadding,
                        top = 72.dp,
                        bottom = 76.dp,
                    ),
                ) {
                    // The growing line keeps its key when it becomes fixed.
                    items(count = text.fixedLines.size + 1, key = { it }) { index ->
                        Text(
                            text = text.fixedLines.getOrNull(index) ?: text.tail,
                            modifier = Modifier.fillMaxWidth(),
                            style = style,
                            lineHeight = if (style.lineHeight.isSpecified) {
                                (style.lineHeight.value * lineHeight).sp
                            } else {
                                (style.fontSize.value * lineHeight).sp
                            },
                            onTextLayout = { preview.timing.firstParagraphShown() },
                        )
                    }
                }
            }
        }
    }
}
