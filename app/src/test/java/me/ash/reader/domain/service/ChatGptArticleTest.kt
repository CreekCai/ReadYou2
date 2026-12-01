package me.ash.reader.domain.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatGptArticleTest {
    @Test
    fun rewriteRequiresBothTextFields() {
        assertEquals(
            ChatGptRewrite("标题", "第一段\n第二段"),
            parseRewrite("""{"title":"标题","content":"第一段\n第二段"}"""),
        )
        listOf("""{"title":"标题"}""", """{"title":"标题","content":3}""", "partial response").forEach {
            assertThrows(ChatGptException::class.java) { parseRewrite(it) }
        }
    }

    @Test
    fun extractionKeepsParagraphsAndSources() {
        val text = articleText(
            """<p>第一段</p><p>引用<a href="https://example.com/source">来源</a></p>"""
        )
        assertTrue(text.contains("第一段\n引用"))
        assertTrue(text.contains("来源 (https://example.com/source)"))
    }
}
