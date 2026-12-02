package me.ash.reader.infrastructure.chatgpt

import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.core.http.AsyncStreamResponse
import com.openai.credential.BearerTokenCredential
import com.openai.errors.OpenAIException
import com.openai.errors.OpenAIServiceException
import com.openai.models.Reasoning
import com.openai.models.ReasoningEffort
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
import me.ash.reader.domain.service.ChatGptModel
import me.ash.reader.domain.service.ChatGptModelChoice
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.executeAsync
import org.json.JSONObject

internal class ChatGptInference(private val http: OkHttpClient) {
    @Volatile private var cachedModels: Pair<String, List<ChatGptModel>>? = null

    suspend fun complete(
        token: String, instructions: String, input: String, choice: ChatGptModelChoice,
        onDelta: ((String) -> Unit)? = null,
    ): String {
        val models = listModels(token)
        val model = if (choice.slug == null) {
            models.firstOrNull { it.slug == "gpt-6.2-sol" } ?: models.firstOrNull()
        } else models.firstOrNull { it.slug == choice.slug }
        if (model == null || choice.effort !in model.efforts) {
            throw ChatGptException(
                ChatGptFailure.RequestFailed, "所选模型或思考强度不可用，请在「设置 → ChatGPT」重新选择。"
            )
        }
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
            .model(model.slug)
            .instructions(instructions)
            .inputOfResponse(listOf(ResponseInputItem.ofMessage(message)))
            .store(false)
            .apply {
                choice.effort.value?.let {
                    reasoning(Reasoning.builder().effort(ReasoningEffort.of(it)).build())
                }
            }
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
                        event.outputTextDelta().ifPresent {
                            val delta = it.delta()
                            output.append(delta)
                            onDelta?.invoke(delta)
                        }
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

    suspend fun listModels(token: String, refresh: Boolean = false): List<ChatGptModel> {
        val sessionKey = sha256Base64Url(token)
        if (!refresh) cachedModels?.let { (owner, models) -> if (owner == sessionKey) return models }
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
                val entry = available.optJSONObject(index)?.takeIf { it.optString("visibility") == "list" }
                    ?: return@mapNotNull null
                val slug = entry.stringOrNull("slug") ?: return@mapNotNull null
                if (!slug.startsWith("gpt-") || unsupportedTextModels.any { it in slug }) return@mapNotNull null
                ChatGptModel(slug, entry.stringOrNull("display_name") ?: slug)
            }.distinctBy(ChatGptModel::slug)
        }
        cachedModels = sessionKey to models
        return models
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
