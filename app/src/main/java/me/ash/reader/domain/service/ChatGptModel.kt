package me.ash.reader.domain.service

data class ChatGptModel(val slug: String, val displayName: String) {
    val efforts: List<ChatGptEffort>
        get() = when (slug) {
            "gpt-6.2-sol", "gpt-6.2-astra" -> reasoningEfforts
            "gpt-6.1-terra", "gpt-6-luna" -> ChatGptEffort.entries
            else -> listOf(ChatGptEffort.Default)
        }
}

enum class ChatGptEffort(val value: String?) {
    Default(null), None("none"), Low("low"), Medium("medium"), High("high"),
    ExtraHigh("xhigh"), Max("max"),
}

private val reasoningEfforts = ChatGptEffort.entries.filterNot { it == ChatGptEffort.None }

data class ChatGptModelChoice(
    val slug: String? = null,
    val effort: ChatGptEffort = ChatGptEffort.Default,
)
