package me.ash.reader.infrastructure.share

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast

internal fun String.containsHtmlTag(): Boolean =
    Regex("""<\s*/?\s*[a-zA-Z][^>]*>""").containsMatchIn(this)

internal fun String.shortErrorSuffix(): String {
    val text =
        replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(160)
    return if (text.isBlank()) "" else ": $text"
}

internal fun showShareToast(context: Context, message: String) {
    Handler(Looper.getMainLooper()).post {
        Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
    }
}
