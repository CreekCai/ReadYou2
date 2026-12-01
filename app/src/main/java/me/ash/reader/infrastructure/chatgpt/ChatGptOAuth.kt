package me.ash.reader.infrastructure.chatgpt

import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.executeAsync
import org.json.JSONArray
import org.json.JSONObject

internal const val CHATGPT_RESOURCE = "https://api.openai.com/v1"
internal const val CHATGPT_PLAN_SCOPE = "chatgpt.tokens.use.direct"
private const val AUTHORITY = "https://auth.openai.com"
private const val CALLBACK = "/auth/callback"

private val random = SecureRandom()
private val base64Url = Base64.getUrlEncoder().withoutPadding()
private val base64Decoder = Base64.getUrlDecoder()

internal fun sha256Base64Url(value: String): String =
    base64Url.encodeToString(MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()))

internal fun openAiConnection(): OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .callTimeout(25, TimeUnit.SECONDS)
    .build()

internal class ChatGptOAuth(private val http: OkHttpClient) {
    suspend fun authorize(
        saved: ChatGptCredentials,
        reconsent: Boolean,
        openBrowser: suspend (String) -> Unit,
        saveRegistration: (String) -> Unit,
    ): ChatGptCredentials {
        val state = randomValue()
        val nonce = randomValue()
        val verifier = randomValue()
        val callback = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { listener ->
            val uri = "http://127.0.0.1:${listener.localPort}$CALLBACK"
            val authorizeUrl = "$AUTHORITY/api/accounts/authorize".toHttpUrl().newBuilder()
                .addQueryParameter("client_id", saved.clientId ?: "dynamic_agent_client")
                .addQueryParameter("response_type", "code")
                .addQueryParameter("redirect_uri", uri)
                .addQueryParameter("resource", CHATGPT_RESOURCE)
                .addQueryParameter("ext_agent_host_id", saved.hostId)
                .addQueryParameter("scope", "openid profile email offline_access resource.invoke $CHATGPT_PLAN_SCOPE")
                .addQueryParameter("state", state)
                .addQueryParameter("nonce", nonce)
                .addQueryParameter("code_challenge", sha256Base64Url(verifier))
                .addQueryParameter("code_challenge_method", "S256")
                .apply {
                    if (saved.clientId == null) addQueryParameter("agent_name_hint", "Read You")
                    if (saved.clientId != null && reconsent) addQueryParameter("prompt", "consent")
                    if (saved.clientId != null) {
                        saved.email?.let { addQueryParameter("login_hint", it) }
                    }
                }.build()
            openBrowser(authorizeUrl.toString())
            awaitCallback(listener, state) to uri
        }
        val (result, callbackUri) = callback
        if (result.queryParameter("error") != null) throw OAuthFailure("access_denied")
        val code = result.queryParameter("code")?.takeIf(String::isNotBlank)
            ?: throw OAuthFailure("invalid_callback")
        val returnedClientId = result.queryParameter("client_id")
        if (saved.clientId != null && returnedClientId != null && returnedClientId != saved.clientId) {
            throw OAuthFailure("invalid_callback")
        }
        val client = saved.clientId ?: returnedClientId?.takeIf {
            it.isNotBlank() && it != "dynamic_agent_client"
        }
            ?: throw OAuthFailure("invalid_callback")
        saveRegistration(client)
        val token = tokenRequest(
            "grant_type" to "authorization_code",
            "client_id" to client,
            "code" to code,
            "code_verifier" to verifier,
            "redirect_uri" to callbackUri,
        )
        val idToken = token.stringOrNull("id_token") ?: throw OAuthFailure("invalid_identity")
        val identity = verifyIdentity(idToken, client, nonce)
        val subject = identity.stringOrNull("sub") ?: throw OAuthFailure("invalid_identity")
        if (saved.subject != null && saved.subject != subject) throw OAuthFailure("account_changed")
        return saved.copy(
            clientId = client,
            subject = subject,
            email = identity.stringOrNull("email"),
            idToken = idToken,
            accessToken = token.stringOrNull("access_token"),
            refreshToken = token.stringOrNull("refresh_token"),
            expiresAt = System.currentTimeMillis() + token.optLong("expires_in", 0) * 1000,
            scopes = token.stringOrNull("scope")?.split(' ')?.filter(String::isNotBlank)?.toSet().orEmpty(),
        )
    }

    suspend fun refresh(saved: ChatGptCredentials): ChatGptCredentials {
        val token = tokenRequest(
            "grant_type" to "refresh_token",
            "client_id" to requireNotNull(saved.clientId),
            "refresh_token" to requireNotNull(saved.refreshToken),
        )
        return saved.copy(
            accessToken = token.stringOrNull("access_token") ?: throw OAuthFailure("invalid_grant"),
            refreshToken = token.stringOrNull("refresh_token") ?: throw OAuthFailure("invalid_grant"),
            expiresAt = System.currentTimeMillis() + token.optLong("expires_in", 0) * 1000,
            scopes = token.stringOrNull("scope")?.split(' ')?.filter(String::isNotBlank)?.toSet()
                ?: saved.scopes,
        )
    }

    suspend fun revoke(saved: ChatGptCredentials): Boolean {
        val refreshToken = saved.refreshToken ?: return true
        val client = saved.clientId ?: return false
        val discovery = getJson("$AUTHORITY/.well-known/openid-configuration")
        if (discovery.stringOrNull("issuer") != AUTHORITY) return false
        val endpoint = discovery.stringOrNull("revocation_endpoint")?.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && it.host == "auth.openai.com" && it.port == 443 }
            ?: return false
        val request = Request.Builder().url(endpoint).post(
            FormBody.Builder()
                .add("token", refreshToken)
                .add("token_type_hint", "refresh_token")
                .add("client_id", client)
                .build()
        ).build()
        return http.newCall(request).executeAsync().use { it.isSuccessful }
    }

    private suspend fun tokenRequest(vararg parameters: Pair<String, String>): JSONObject {
        val form = FormBody.Builder().add("resource", CHATGPT_RESOURCE)
        parameters.forEach { (key, value) -> form.add(key, value) }
        val request = Request.Builder().url("$AUTHORITY/api/accounts/oauth/token")
            .post(form.build()).build()
        return http.newCall(request).executeAsync().use { response ->
            val json = parseJson(response.body.string())
            if (!response.isSuccessful) {
                throw OAuthFailure(json?.stringOrNull("error") ?: "token_exchange_failed", response.code)
            }
            json ?: throw OAuthFailure("invalid_token_response")
        }
    }

    private suspend fun verifyIdentity(token: String, client: String, nonce: String): JSONObject {
        val parts = token.split('.')
        if (parts.size != 3 || token.length > 32_768) throw OAuthFailure("invalid_identity")
        val header = JSONObject(base64Decoder.decode(parts[0]).decodeToString())
        val keyId = header.stringOrNull("kid") ?: throw OAuthFailure("invalid_identity")
        if (header.stringOrNull("alg") != "RS256") throw OAuthFailure("invalid_identity")
        val keys = getJson("$AUTHORITY/.well-known/jwks.json").getJSONArray("keys")
        val key = (0 until keys.length()).asSequence().map(keys::getJSONObject)
            .firstOrNull { it.optString("kid") == keyId && it.optString("kty") == "RSA" }
            ?: throw OAuthFailure("invalid_identity")
        val modulus = BigInteger(1, base64Decoder.decode(key.getString("n")))
        val exponent = BigInteger(1, base64Decoder.decode(key.getString("e")))
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
        val validSignature = Signature.getInstance("SHA256withRSA").run {
            initVerify(publicKey)
            update("${parts[0]}.${parts[1]}".encodeToByteArray())
            verify(base64Decoder.decode(parts[2]))
        }
        if (!validSignature) throw OAuthFailure("invalid_identity")
        val claims = JSONObject(base64Decoder.decode(parts[1]).decodeToString())
        val audience = when (val aud = claims.opt("aud")) {
            is String -> listOf(aud)
            is JSONArray -> (0 until aud.length()).map(aud::optString)
            else -> emptyList()
        }
        val now = System.currentTimeMillis() / 1000
        if (claims.stringOrNull("iss") != AUTHORITY || client !in audience ||
            (audience.size > 1 && claims.stringOrNull("azp") != client) ||
            claims.optLong("exp") <= now - 30 || claims.optLong("nbf") > now + 30 ||
            claims.stringOrNull("nonce") != nonce
        ) throw OAuthFailure("invalid_identity")
        return claims
    }

    private suspend fun getJson(url: String): JSONObject =
        http.newCall(Request.Builder().url(url).build()).executeAsync().use {
            if (!it.isSuccessful) throw OAuthFailure("discovery_failed", it.code)
            JSONObject(it.body.string())
        }
}

private suspend fun awaitCallback(listener: ServerSocket, expectedState: String): HttpUrl {
    listener.soTimeout = 400
    while (true) {
        val coroutine = currentCoroutineContext()
        coroutine.ensureActive()
        val socket = try {
            listener.accept()
        } catch (_: SocketTimeoutException) {
            continue
        }
        socket.use {
            it.soTimeout = 600
            val target = try {
                val input = it.getInputStream().buffered()
                val line = StringBuilder()
                while (line.length < 4096) {
                    coroutine.ensureActive()
                    val char = input.read()
                    if (char == -1 || char == '\n'.code) break
                    line.append(char.toChar())
                }
                Regex("GET (/[^ ]*) HTTP/1\\.[01]").matchEntire(line.toString().trimEnd())
                    ?.groupValues?.get(1)
            } catch (_: java.io.IOException) {
                null
            }
            val url = target?.let { path -> "http://127.0.0.1:${listener.localPort}$path".toHttpUrlOrNull() }
            val valid = url?.encodedPath == CALLBACK &&
                url.queryParameterValues("state") == listOf(expectedState)
            val body = if (valid) {
                "Read You received the sign-in result. Return to Read You to continue."
            } else "Not found."
            val status = if (valid) "200 OK" else "404 Not Found"
            try {
                it.getOutputStream().write(
                    ("HTTP/1.1 $status\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                        "Content-Length: ${body.encodeToByteArray().size}\r\n" +
                        "Cache-Control: no-store\r\nConnection: close\r\n\r\n$body").encodeToByteArray()
                )
            } catch (_: java.io.IOException) {
                // A closed browser tab does not invalidate an already received callback.
            }
            if (valid) return requireNotNull(url)
        }
    }
}

internal class OAuthFailure(val code: String, val status: Int = 0) : Exception()

internal fun JSONObject.stringOrNull(key: String): String? =
    (opt(key) as? String)?.takeIf(String::isNotBlank)

private fun parseJson(text: String): JSONObject? =
    runCatching { JSONObject(text) }.getOrNull()

private fun randomValue(): String = base64Url.encodeToString(ByteArray(32).also(random::nextBytes))
