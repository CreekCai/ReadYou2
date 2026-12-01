package me.ash.reader.infrastructure.chatgpt

import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.core.http.AsyncStreamResponse
import com.openai.credential.BearerTokenCredential
import com.openai.errors.OpenAIException
import com.openai.errors.OpenAIServiceException
import com.openai.models.responses.ResponseCreateParams
import com.openai.models.responses.ResponseInputItem
import com.openai.models.responses.ResponseStreamEvent
import java.io.IOException
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import me.ash.reader.domain.service.ChatGptException
import me.ash.reader.domain.service.ChatGptFailure
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.executeAsync
import org.json.JSONObject

internal class ChatGptInference(private val http: OkHttpClient) {
    @Volatile private var cachedModel: Pair<String, String>? = null

    suspend fun complete(token: String, instructions: String, input: String): String {
        val model = findModel(token)
        val client = OpenAIOkHttpClient.builder()
            .baseUrl(CHATGPT_RESOURCE)
            .credential(BearerTokenCredential.create(token))
            .timeout(Duration.ofMinutes(3))
            .maxRetries(0)
            .build()
        val message = ResponseInputItem.Message.builder()
            .role(ResponseInputItem.Message.Role.USER)
            .addInputTextContent(input)
            .build()
        val params = ResponseCreateParams.builder()
            .model(model)
            .instructions(instructions)
            .inputOfResponse(listOf(ResponseInputItem.ofMessage(message)))
            .store(false)
            .build()

        try {
            return suspendCancellableCoroutine { continuation ->
                val stream = client.async().responses().createStreaming(params)
                continuation.invokeOnCancellation { stream.close() }
                stream.subscribe(object : AsyncStreamResponse.Handler<ResponseStreamEvent> {
                    private val output = StringBuilder()
                    private var completed = false
                    private var failure: ChatGptException? = null

                    override fun onNext(event: ResponseStreamEvent) {
                        event.outputTextDelta().ifPresent { output.append(it.delta()) }
                        if (event.isCompleted()) completed = true
                        if (event.isFailed()) {
                            failure = serviceFailure(0, event.asFailed().response().error().orElse(null)?.code()?.asString())
                        }
                        if (event.isError()) {
                            failure = serviceFailure(0, event.asError().code().orElse(null))
                        }
                    }

                    override fun onComplete(error: Optional<Throwable>) {
                        val exception = error.orElse(null)
                        val text = output.toString().trim()
                        when {
                            failure != null -> continuation.resumeWithException(requireNotNull(failure))
                            exception != null -> continuation.resumeWithException(asChatGptFailure(exception))
                            completed && text.isNotEmpty() -> continuation.resume(text)
                            else -> continuation.resumeWithException(ChatGptException(ChatGptFailure.RequestFailed))
                        }
                    }
                })
            }
        } finally {
            client.close()
        }
    }

    private suspend fun findModel(token: String): String {
        val sessionKey = sha256Base64Url(token)
        cachedModel?.let { (owner, model) -> if (owner == sessionKey) return model }
        val request = Request.Builder().url("$CHATGPT_RESOURCE/models")
            .header("Authorization", "Bearer $token").build()
        val models = http.newCall(request).executeAsync().use { response ->
            val body = runCatching { JSONObject(response.body.string()) }.getOrNull()
            if (!response.isSuccessful) {
                throw serviceFailure(response.code, body?.optJSONObject("error")?.stringOrNull("code"))
            }
            val available = body?.optJSONArray("models")
                ?: throw ChatGptException(ChatGptFailure.RequestFailed)
            (0 until available.length()).mapNotNull { index ->
                available.optJSONObject(index)?.takeIf { it.optString("visibility") == "list" }
                    ?.stringOrNull("slug")
            }
        }
        val model = models.firstOrNull { it == "gpt-6.2-sol" }
            ?: models.firstOrNull {
                it.startsWith("gpt-") && unsupportedTextModels.none { part -> part in it }
            }
            ?: throw ChatGptException(
                ChatGptFailure.PlanAuthorization, "这个 ChatGPT 账户没有可用于阅读的模型。"
            )
        cachedModel = sessionKey to model
        return model
    }

    private fun asChatGptFailure(error: Throwable): ChatGptException = when (error) {
        is OpenAIServiceException -> serviceFailure(error.statusCode(), error.code().orElse(null))
        is IOException -> ChatGptException(ChatGptFailure.Network)
        is CompletionException, is ExecutionException, is OpenAIException ->
            error.cause?.let(::asChatGptFailure)
            ?: ChatGptException(ChatGptFailure.RequestFailed)
        else -> ChatGptException(ChatGptFailure.RequestFailed)
    }

    private companion object {
        val unsupportedTextModels = listOf("codex", "audio", "realtime", "transcribe", "image", "search")
    }
}

private fun serviceFailure(status: Int, code: String?): ChatGptException {
    val reason = when (code) {
        "subscription_sharing_user_not_eligible", "chatpass_v2_scope_not_authorized",
        "chatpass_v2_invalid_authorization_context" -> ChatGptFailure.PlanAuthorization
        "subscription_sharing_usage_limit_exceeded" -> ChatGptFailure.UsageLimit
        "subscription_sharing_invalid_user" -> ChatGptFailure.Authentication
        "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable" -> ChatGptFailure.Network
        else -> when {
            status == 401 -> ChatGptFailure.Authentication
            status == 403 -> ChatGptFailure.PlanAuthorization
            status == 429 -> ChatGptFailure.UsageLimit
            status >= 500 -> ChatGptFailure.Network
            else -> ChatGptFailure.RequestFailed
        }
    }
    return when (code) {
        "subscription_sharing_user_not_eligible" -> ChatGptException(
            reason, "当前 ChatGPT 账号或工作区不符合使用套餐的条件。"
        )
        "chatpass_v2_scope_not_authorized", "chatpass_v2_invalid_authorization_context" ->
            ChatGptException(reason, "请重新授权使用 ChatGPT 套餐。", needsPlanConsent = true)
        else -> ChatGptException(reason)
    }
}
