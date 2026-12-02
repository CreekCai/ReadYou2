package me.ash.reader.ui.component.webview

import me.ash.reader.ui.page.adaptive.plainTextReadingHtml
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class ReadingHtmlSafetyTest {
    @Test fun `reader accepts valueless attributes and still strips unsafe attributes`() {
        val html = safeReadingHtml(
            """<details open title="Reading notes"><summary onclick>Local article</summary>
                <p id="notes"><a href="#notes" class="">Read the notes</a></p></details>"""
        )
        val doc = Jsoup.parseBodyFragment(html)
        val details = requireNotNull(doc.selectFirst("details"))
        val summary = requireNotNull(details.selectFirst("summary"))
        val link = requireNotNull(details.selectFirst("a"))

        assertTrue(details.hasAttr("open"))
        assertEquals("Reading notes", details.attr("title"))
        assertEquals("Local article", summary.text())
        assertFalse(summary.hasAttr("onclick"))
        assertEquals("#notes", link.attr("href"))
        assertTrue(link.hasAttr("class"))
        assertEquals("", link.attr("class"))
    }

    @Test fun `reader strips active content while preserving text and images`() {
        val html = safeReadingHtml("""<p onclick="noop()">safe <b>term</b><img src="https://example.com/image" onerror="noop()"></p><script>noop()</script><iframe srcdoc="example"></iframe><a href="java&#x09;script:noop()">link</a>""")
        val doc = Jsoup.parse(html)
        assertTrue(doc.select("script,iframe").isEmpty())
        assertFalse(html.contains("onclick"))
        assertFalse(html.contains("onerror"))
        assertFalse(doc.selectFirst("a")!!.hasAttr("href"))
        assertEquals("term", doc.selectFirst("b")!!.text())
        assertEquals("https://example.com/image", doc.selectFirst("img")!!.attr("src"))
    }

    @Test fun `AI reading output keeps line breaks and renders markup as text`() {
        val html = plainTextReadingHtml("文字 <b>原样</b>\nNew line & more")
        val body = Jsoup.parseBodyFragment(html).body()

        assertEquals("文字 <b>原样</b> New line & more", body.text())
        assertTrue(body.select("b").isEmpty())
        assertEquals(1, body.select("br").size)
    }
}
