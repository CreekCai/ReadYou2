package me.ash.reader.ui.component.webview

import org.jsoup.Jsoup

private val urlWhitespace = Regex("[\\u0000-\\u0020]")

/** Remove active content from a feed before rendering it in the reader's WebView. */
internal fun safeReadingHtml(content: String): String {
    val document = Jsoup.parseBodyFragment(content)
    document.select(
        "script,iframe,frame,frameset,object,embed,form,input,textarea,button,link,meta,base,style,svg,math"
    ).remove()
    document.allElements.forEach { element ->
        element.attributes().asList().forEach { attribute ->
            val key = attribute.key.lowercase()
            val value = attribute.value.orEmpty().trim().lowercase().replace(urlWhitespace, "")
            val isActiveUrl =
                (key == "href" || key == "src" || key == "xlink:href") &&
                    (value.startsWith("javascript:") || value.startsWith("vbscript:") ||
                        value.startsWith("data:text/html"))
            if (key.startsWith("on") || key == "srcdoc" || key == "contenteditable" || isActiveUrl) {
                element.removeAttr(attribute.key)
            }
        }
    }
    return document.body().html()
}
