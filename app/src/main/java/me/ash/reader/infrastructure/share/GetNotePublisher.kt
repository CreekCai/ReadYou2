package me.ash.reader.infrastructure.share

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.ash.reader.R
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

internal object GetNotePublisher {
    fun upload(
        context: Context,
        apiKey: String,
        clientId: String,
        topicId: String,
        title: String,
        link: String,
        content: String,
    ) {
        if (apiKey.isBlank() || clientId.isBlank()) {
            showShareToast(context, context.getString(R.string.get_note_missing_config))
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val body =
                    Gson().toJson(
                        buildMap<String, Any> {
                            put("note_type", "plain_text")
                            put("title", title.ifBlank { context.getString(R.string.share_to_get_note) })
                            val markdownContent = content.toGetNoteMarkdown(link)
                            put(
                                "content",
                                buildString {
                                    append(markdownContent)
                                    if (link.isNotBlank()) {
                                        append("\n\n")
                                        append("[原文链接]($link)")
                                    }
                                }.trim(),
                            )
                            if (topicId.isNotBlank()) put("topic_id", topicId.trim())
                        }
                    )
                val response = postGetNote(apiKey.trim(), clientId.trim(), body)
                if (response.code !in 200..299) {
                    error("HTTP ${response.code}${response.body.shortErrorSuffix()}")
                }
                val root = runCatching { JsonParser.parseString(response.body).asJsonObject }.getOrNull()
                    ?: error("Invalid JSON response")
                val success = root.get("success")?.takeIf { it.isJsonPrimitive }?.asBoolean
                if (success == false) {
                    error(root.getApiErrorMessage().ifBlank { "API returned failure" })
                }
                val noteId =
                    root.getAsJsonObjectOrNull("data")
                        ?.get("note_id")
                        ?.takeIf { it.isJsonPrimitive }
                        ?.asString
                        .orEmpty()
                if (noteId.isBlank()) {
                    error(root.getApiErrorMessage().ifBlank { "Missing note id" })
                }
            }.onSuccess {
                showShareToast(context, context.getString(R.string.get_note_upload_success))
            }.onFailure {
                showShareToast(context, context.getString(R.string.get_note_upload_failed, it.message ?: "unknown"))
            }
        }
    }

    private fun postGetNote(apiKey: String, clientId: String, body: String): HttpTextResponse {
        val payload = body.toByteArray(StandardCharsets.UTF_8)
        val connection =
            (URL("https://openapi.biji.com/open/api/v1/resource/note/save").openConnection() as HttpURLConnection)
                .apply {
                    connectTimeout = TimeUnit.SECONDS.toMillis(15).toInt()
                    readTimeout = TimeUnit.SECONDS.toMillis(30).toInt()
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("User-Agent", "ReadYou GetNote Publisher")
                    setRequestProperty("Authorization", apiKey)
                    setRequestProperty("X-Client-ID", clientId)
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setFixedLengthStreamingMode(payload.size)
                }
        return try {
            connection.outputStream.use { it.write(payload) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            HttpTextResponse(code, stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }

    private fun String.toGetNoteMarkdown(baseUrl: String): String {
        val source = trim()
        if (source.isBlank()) return ""
        if (!source.containsHtmlTag()) return source

        val body = Jsoup.parseBodyFragment(source, baseUrl).body()
        return body.childNodes()
            .joinToString("\n\n") { it.toMarkdown().trim() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private data class HttpTextResponse(val code: Int, val body: String)

    private fun Node.toMarkdown(): String =
        when (this) {
            is TextNode -> text()
            is Element -> elementToMarkdown()
            else -> childNodes().joinToString("") { it.toMarkdown() }
        }

    private fun Element.elementToMarkdown(): String {
        val tag = tagName().lowercase()
        return when (tag) {
            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                val level = tag.removePrefix("h").toIntOrNull()?.coerceIn(1, 6) ?: 1
                "${"#".repeat(level)} ${childrenMarkdown().trim()}"
            }
            "p" -> childrenMarkdown().trim()
            "br" -> "  \n"
            "strong", "b" -> childrenMarkdown().trim().takeIf { it.isNotBlank() }?.let { "**$it**" }.orEmpty()
            "em", "i" -> childrenMarkdown().trim().takeIf { it.isNotBlank() }?.let { "_${it}_" }.orEmpty()
            "code" -> {
                val code = text()
                if (parent()?.tagName()?.lowercase() == "pre") code else "`$code`"
            }
            "pre" -> "\n```\n${text().trimEnd()}\n```\n"
            "a" -> {
                val label = childrenMarkdown().trim().ifBlank { text().trim() }
                val href = absUrl("href").ifBlank { attr("href") }
                if (href.isBlank()) label else "[$label]($href)"
            }
            "img" -> {
                val alt = attr("alt").trim()
                val src = absUrl("src").ifBlank { attr("src") }
                if (src.isBlank()) "" else "![$alt]($src)"
            }
            "ul" -> listItems(ordered = false)
            "ol" -> listItems(ordered = true)
            "li" -> childrenMarkdown().trim()
            "blockquote" ->
                childrenMarkdown()
                    .trim()
                    .lineSequence()
                    .joinToString("\n") { "> $it" }
            "hr" -> "---"
            "table" -> tableMarkdown()
            "thead", "tbody", "tfoot", "tr", "th", "td" -> childrenMarkdown().trim()
            "script", "style", "noscript" -> ""
            else -> childrenMarkdown().trim()
        }
    }

    private fun Element.childrenMarkdown(): String =
        childNodes().joinToString("") { it.toMarkdown() }

    private fun Element.listItems(ordered: Boolean): String =
        children()
            .filter { it.tagName().equals("li", ignoreCase = true) }
            .mapIndexed { index, item ->
                val prefix = if (ordered) "${index + 1}. " else "- "
                item.childrenMarkdown()
                    .trim()
                    .lineSequence()
                    .mapIndexed { lineIndex, line ->
                        if (lineIndex == 0) prefix + line else "  $line"
                    }
                    .joinToString("\n")
            }
            .joinToString("\n")

    private fun Element.tableMarkdown(): String {
        val rows = select("tr").map { row ->
            row.select("th,td").map { it.childrenMarkdown().trim().replace("|", "\\|") }
        }.filter { it.isNotEmpty() }
        if (rows.isEmpty()) return ""
        val header = rows.first()
        val separator = header.map { "---" }
        val bodyRows = rows.drop(1)
        return buildString {
            appendLine(header.joinToString(" | ", "| ", " |"))
            appendLine(separator.joinToString(" | ", "| ", " |"))
            bodyRows.forEach { appendLine(it.joinToString(" | ", "| ", " |")) }
        }.trim()
    }

    private fun JsonObject.getAsJsonObjectOrNull(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.getApiErrorMessage(): String {
        val error = getAsJsonObjectOrNull("error")
        return listOfNotNull(
            get("message")?.takeIf { it.isJsonPrimitive }?.asString,
            error?.get("message")?.takeIf { it.isJsonPrimitive }?.asString,
            error?.get("reason")?.takeIf { it.isJsonPrimitive }?.asString,
            get("code")?.takeIf { it.isJsonPrimitive }?.asString,
        ).firstOrNull { it.isNotBlank() }.orEmpty()
    }
}
