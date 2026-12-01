package me.ash.reader.infrastructure.share

import android.content.ClipData
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.ash.reader.R
import me.ash.reader.ui.ext.orNotEmpty
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal object TypeChoPublisher {
    fun upload(
        context: Context,
        endpoint: String,
        homeUrl: String,
        username: String,
        password: String,
        expirationMinutes: String,
        title: String,
        link: String,
        content: String,
    ) {
        if (
            endpoint.isBlank() ||
                homeUrl.isBlank() ||
                username.isBlank() ||
                password.isBlank()
        ) {
            showShareToast(context, context.getString(R.string.typecho_missing_config))
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val preparedContent =
                    buildString {
                        append(content.ifBlank { link })
                        if (link.isNotBlank()) {
                            append("\n\n")
                            append(link)
                        }
                    }
                        .prepareTypeChoContent(
                            endpoint = endpoint.trim(),
                            username = username,
                            password = password,
                            baseUrl = link,
                        )
                val body =
                    xmlRpcBody(
                        username = username,
                        password = password,
                        title = title,
                        content = preparedContent,
                        categories = listOfNotNull(
                            expirationMinutes.toTypeChoExpirationCategory().takeIf { it.isNotBlank() }
                        ),
                    )
                val response = postXmlRpc(endpoint.trim(), body)
                val responseText = response.body
                if (response.code !in 200..299) {
                    error("HTTP ${response.code}${responseText.shortErrorSuffix()}")
                }
                if (responseText.contains("<fault>", ignoreCase = true)) {
                    error(responseText.extractXmlRpcFault().ifBlank { "XML-RPC fault" })
                }
                val postId = responseText.extractXmlRpcValue()
                if (postId.isBlank()) {
                    error("Missing post id")
                }
                val postUrl = typeChoPostUrl(homeUrl, postId)
                copyToClipboard(
                    context = context,
                    label = title.ifBlank { context.getString(R.string.share_to_typecho) },
                    text = title.orNotEmpty { "$it\n" } + postUrl,
                )
            }.onSuccess {
                showShareToast(context, context.getString(R.string.typecho_upload_success_copied))
            }.onFailure {
                showShareToast(context, context.getString(R.string.typecho_upload_failed, it.message ?: "unknown"))
            }
        }
    }

    private data class XmlRpcResponse(val code: Int, val body: String)

    private fun postXmlRpc(endpoint: String, body: String): XmlRpcResponse {
        val payload = body.toByteArray(StandardCharsets.UTF_8)
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = TimeUnit.SECONDS.toMillis(15).toInt()
            readTimeout = TimeUnit.SECONDS.toMillis(30).toInt()
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("User-Agent", "ReadYou TypeCho Publisher")
            setRequestProperty("Content-Type", "text/xml; charset=utf-8")
            setFixedLengthStreamingMode(payload.size)
        }
        return try {
            connection.outputStream.use { it.write(payload) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            XmlRpcResponse(code, stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }

    private data class TypeChoImage(
        val name: String,
        val contentType: String,
        val bytes: ByteArray,
    )

    private fun String.prepareTypeChoContent(
        endpoint: String,
        username: String,
        password: String,
        baseUrl: String,
    ): String {
        val source = trim()
        if (source.isBlank() || !source.containsHtmlTag()) return source

        val body = Jsoup.parseBodyFragment(source, baseUrl).body()
        body.select("img").forEach { image ->
            val imageUrl = image.absUrl("src").ifBlank { image.attr("src") }
            if (imageUrl.isNotBlank()) {
                uploadTypeChoImage(
                    endpoint = endpoint,
                    username = username,
                    password = password,
                    imageUrl = imageUrl,
                )?.let { uploadedUrl ->
                    image.attr("src", uploadedUrl)
                    image.removeAttr("srcset")
                    image.removeAttr("data-src")
                }
            }
            image.removeAttr("width")
            image.removeAttr("height")
            image.attr("loading", "lazy")
            image.attr("decoding", "async")
            image.normalizeTypeChoImageStyle()
        }
        return body.html()
    }

    private fun uploadTypeChoImage(
        endpoint: String,
        username: String,
        password: String,
        imageUrl: String,
    ): String? =
        runCatching {
            val image = downloadTypeChoImage(imageUrl)
            val body =
                xmlRpcMediaBody(
                    username = username,
                    password = password,
                    name = image.name,
                    contentType = image.contentType,
                    bits = Base64.encodeToString(image.bytes, Base64.NO_WRAP),
                )
            val response = postXmlRpc(endpoint, body)
            val responseText = response.body
            if (response.code !in 200..299) {
                error("HTTP ${response.code}${responseText.shortErrorSuffix()}")
            }
            if (responseText.contains("<fault>", ignoreCase = true)) {
                error(responseText.extractXmlRpcFault().ifBlank { "XML-RPC fault" })
            }
            responseText.extractXmlRpcMemberValue("url").ifBlank {
                responseText.extractXmlRpcValue()
            }.ifBlank {
                error("Missing uploaded image url")
            }
        }.getOrNull()

    private fun downloadTypeChoImage(imageUrl: String): TypeChoImage {
        val connection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = TimeUnit.SECONDS.toMillis(15).toInt()
            readTimeout = TimeUnit.SECONDS.toMillis(30).toInt()
            requestMethod = "GET"
            setRequestProperty("User-Agent", "ReadYou TypeCho Publisher")
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) {
                error("HTTP $code")
            }
            val contentType =
                connection.contentType
                    ?.substringBefore(";")
                    ?.trim()
                    ?.takeIf { it.startsWith("image/", ignoreCase = true) }
                    ?: imageUrl.inferImageContentType()
            TypeChoImage(
                name = imageUrl.inferImageFileName(contentType),
                contentType = contentType,
                bytes = connection.inputStream.use { it.readBytes() },
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun Element.normalizeTypeChoImageStyle() {
        val declarations =
            attr("style")
                .split(";")
                .mapNotNull { declaration ->
                    val parts = declaration.split(":", limit = 2)
                    val name = parts.getOrNull(0)?.trim()?.lowercase().orEmpty()
                    val value = parts.getOrNull(1)?.trim().orEmpty()
                    if (name.isBlank() || value.isBlank()) return@mapNotNull null
                    name to value
                }
                .toMap(LinkedHashMap())
        declarations["max-width"] = "100%"
        declarations["height"] = "auto"
        attr("style", declarations.entries.joinToString("; ") { "${it.key}: ${it.value}" })
    }

    private fun xmlRpcBody(
        username: String,
        password: String,
        title: String,
        content: String,
        categories: List<String> = emptyList(),
    ): String =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <methodCall>
          <methodName>metaWeblog.newPost</methodName>
          <params>
            <param><value><string>1</string></value></param>
            <param><value><string>${username.xmlEscape()}</string></value></param>
            <param><value><string>${password.xmlEscape()}</string></value></param>
            <param>
              <value>
                <struct>
                  <member>
                    <name>title</name>
                    <value><string>${title.xmlEscape()}</string></value>
                  </member>
                  <member>
                    <name>description</name>
                    <value><string>${content.xmlEscape()}</string></value>
                  </member>
                  ${categoriesXml(categories)}
                </struct>
              </value>
            </param>
            <param><value><boolean>1</boolean></value></param>
          </params>
        </methodCall>
        """.trim()

    private fun categoriesXml(categories: List<String>): String {
        if (categories.isEmpty()) return ""
        val values = categories.joinToString("\n") {
            "<value><string>${it.xmlEscape()}</string></value>"
        }
        return """
        <member>
          <name>categories</name>
          <value>
            <array>
              <data>
                $values
              </data>
            </array>
          </value>
        </member>
        """.trimIndent()
    }

    private fun xmlRpcMediaBody(
        username: String,
        password: String,
        name: String,
        contentType: String,
        bits: String,
    ): String =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <methodCall>
          <methodName>metaWeblog.newMediaObject</methodName>
          <params>
            <param><value><string>1</string></value></param>
            <param><value><string>${username.xmlEscape()}</string></value></param>
            <param><value><string>${password.xmlEscape()}</string></value></param>
            <param>
              <value>
                <struct>
                  <member>
                    <name>name</name>
                    <value><string>${name.xmlEscape()}</string></value>
                  </member>
                  <member>
                    <name>type</name>
                    <value><string>${contentType.xmlEscape()}</string></value>
                  </member>
                  <member>
                    <name>bits</name>
                    <value><base64>$bits</base64></value>
                  </member>
                  <member>
                    <name>overwrite</name>
                    <value><boolean>0</boolean></value>
                  </member>
                </struct>
              </value>
            </param>
          </params>
        </methodCall>
        """.trim()

    private fun String.inferImageContentType(): String =
        when (substringBefore("?").substringAfterLast(".", "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            else -> "image/jpeg"
        }

    private fun String.inferImageFileName(contentType: String): String {
        val path =
            runCatching { URI(this).path }
                .getOrNull()
                ?.substringAfterLast("/")
                .orEmpty()
        val cleanName = path.substringBefore("?").sanitizeFileName()
        if (cleanName.isNotBlank() && cleanName.contains(".")) return cleanName
        val extension =
            when (contentType.lowercase()) {
                "image/png" -> "png"
                "image/gif" -> "gif"
                "image/webp" -> "webp"
                "image/svg+xml" -> "svg"
                else -> "jpg"
            }
        return "${cleanName.ifBlank { "readyou-image-${System.currentTimeMillis()}" }}.$extension"
    }

    private fun String.sanitizeFileName(): String =
        replace(Regex("""[^\w.\-]+"""), "-")
            .trim('-', '.', '_')
            .take(96)

    private fun String.toTypeChoExpirationCategory(): String {
        val source = trim()
        if (source.isBlank()) return ""
        val match = Regex("""^(\d+(?:\.\d+)?)\s*([^\d\s]+)?$""").matchEntire(source) ?: return source
        val amount = match.groupValues.getOrNull(1)?.toDoubleOrNull() ?: return source
        val unit = match.groupValues.getOrNull(2).orEmpty().lowercase()
        val expirationDays = when (unit) {
            "", "d", "day", "days", "\u5929", "\u65e5" -> amount
            else -> return source
        }
        return (expirationDays * 1440).roundToLong().coerceAtLeast(0).toString()
    }

    private fun String.xmlEscape(): String =
        filter { it == '\t' || it == '\n' || it == '\r' || it >= ' ' }
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    private fun String.extractXmlRpcValue(): String =
        Regex("<(?:string|int|i4)>(.*?)</(?:string|int|i4)>", RegexOption.DOT_MATCHES_ALL)
            .find(this)
            ?.groupValues
            ?.getOrNull(1)
            ?.xmlUnescape()
            ?.trim()
            .orEmpty()

    private fun String.extractXmlRpcMemberValue(memberName: String): String =
        Regex(
            "<name>${Regex.escape(memberName)}</name>\\s*<value>\\s*<(?:string|int|i4)>(.*?)</(?:string|int|i4)>",
            RegexOption.DOT_MATCHES_ALL,
        )
            .find(this)
            ?.groupValues
            ?.getOrNull(1)
            ?.xmlUnescape()
            ?.trim()
            .orEmpty()

    private fun String.extractXmlRpcFault(): String =
        Regex("<name>faultString</name>\\s*<value>\\s*<string>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
            .find(this)
            ?.groupValues
            ?.getOrNull(1)
            ?.xmlUnescape()
            ?.trim()
            .orEmpty()

    private fun String.xmlUnescape(): String =
        replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")

    private fun typeChoPostUrl(homeUrl: String, postId: String): String =
        "${homeUrl.trim().trimEnd('/')}/post/${postId.trim().trimStart('/')}"

    private fun copyToClipboard(context: Context, label: String, text: String) {
        Handler(Looper.getMainLooper()).post {
            val clipboard =
                context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        }
    }
}
