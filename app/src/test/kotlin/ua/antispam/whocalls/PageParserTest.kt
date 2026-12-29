package ua.antispam.whocalls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic pages that follow the markup of telefonnyjdovidnyk.com.ua number pages. */
class PageParserTest {
    private val url = "https://www.telefonnyjdovidnyk.com.ua/nomer/0501234567"

    private fun page(percent: Int, rank: Int, count: Int, comments: String, owner: String = "") = """
        <html><body><div id="content">
        $owner
        <table class="first detail"><tbody>
        <tr class="tr"><td id="progress-bar-desc" class="td22"><strong>Ступінь небезпеки:</strong></td>
        <td class="td78"><div id="progress-bar-wrapper">
        <div id="progress-bar-inner" class="progress-bar-rank$rank"><div id="progress-bar-inner-slide" style="background-position:-32px 0"></div>
        <span id="progress-bar-inner-text">$percent %</span></div></div></td></tr>
        <tr class="tr"><td class="td22"><strong>Кількість оцінок:</strong></td>
        <td class="td78"><span id="count-comments">$count</span><span>&times;</span></td></tr>
        <tr class="tr"><td class="td22"><strong>Остання оцінка:</strong></td>
        <td class="td78 " style="line-height:23px">06.05.2026 </td></tr>
        </tbody></table>
        <div class="comments-container comment-list">$comments</div>
        </div></body></html>
    """.trimIndent()

    private fun comment(rank: Int, label: String, text: String, date: String, extra: String = "") = """
        <div class="comment-item  " id="id-comment$rank$date">
        <div class="td-rank"><strong class="rank r$rank">$label</strong></div>
        <div class="comment"><p class="comment-text">$text</p>
        <div class="flex-between"><p class="flex"><span class="td-rank2"><strong class="rank r$rank">$label</strong></span>
        <span class="date"><i class="fa fa-clock-o"></i>$date</span></p></div></div></div>$extra
    """.trimIndent()

    @Test
    fun parsesLevelCountAndOwner() {
        val html = page(
            percent = 80, rank = 4, count = 10,
            owner = "<h2><span>Цей номер належить компанії: ПРИКЛАД, ТОВ</span> <a>edit</a></h2>",
            comments = comment(1, "Небезпечний", "Шахраї", "18.09.2026"),
        )
        val info = PageParser.parse(html, url)!!
        assertEquals(80, info.percent)
        assertEquals(Level.ANNOYING, info.level)
        assertEquals(10, info.ratingCount)
        assertEquals("06.05.2026", info.lastRatingDate)
        assertEquals("ПРИКЛАД, ТОВ", info.owner)
        assertEquals(url, info.url)
    }

    @Test
    fun rankFiveIsDangerous() {
        val info = PageParser.parse(page(100, 5, 4, comment(1, "Небезпечний", "x", "01.01.2026")), url)!!
        assertEquals(Level.DANGEROUS, info.level)
    }

    @Test
    fun parsesCommentsInOrderWithLevelsAndDates() {
        val html = page(
            75, 4, 2,
            comment(1, "Небезпечний", "Перший", "18.09.2026") + comment(3, "Нейтральний", "Другий", "17.09.2026"),
        )
        val comments = PageParser.parse(html, url)!!.comments
        assertEquals(2, comments.size)
        assertEquals(PageComment(Level.DANGEROUS, "Небезпечний", "Перший", "18.09.2026"), comments[0])
        assertEquals(Level.NEUTRAL, comments[1].level)
        assertEquals("17.09.2026", comments[1].date)
    }

    @Test
    fun commentTextIsCleaned() {
        val raw = "в курси <br>0950001676, 0950003265<br/>&quot;Продавець&quot; &amp; &laquo;банк&raquo; &#1030; &#x41;<b>bold</b>"
        val html = page(75, 4, 1, comment(2, "Надокучливий", raw, "01.01.2026"))
        val text = PageParser.parse(html, url)!!.comments.single().text
        assertEquals("в курси\n0950001676, 0950003265\n\"Продавець\" & «банк» І Abold", text)
    }

    @Test
    fun adBlockInsideCommentDoesNotLeakIntoText() {
        val ad = """<div class="ad-comments"><script>(adsbygoogle=window.adsbygoogle || []).push({});</script><ins>ad</ins></div>"""
        val html = page(75, 4, 2, comment(2, "Надокучливий", "Мошенники", "16.04.2021", extra = ad) + comment(3, "Нейтральний", "ок", "15.04.2021"))
        val comments = PageParser.parse(html, url)!!.comments
        assertEquals(listOf("Мошенники", "ок"), comments.map { it.text })
    }

    @Test
    fun zeroRatingsMeansNoLevel() {
        val info = PageParser.parse(page(0, 1, 0, ""), url)!!
        assertEquals(Level.NONE, info.level)
        assertEquals(0, info.ratingCount)
        assertTrue(info.comments.isEmpty())
    }

    @Test
    fun siteAdministratorPlaceholderIsNotAComment() {
        val placeholder = """
            <div class="comment-item"><div class="td-rank"><strong class="rank r3">Нейтральний</strong></div>
            <div class="comment"><p class="comment-text comment-text-default"><strong>Повідомлення від адміністратора</strong>
            <br><em>Допоможіть іншим відвідувачам</em></p>
            <p class="comment-meta"><span class="date"><i class="fa fa-clock-o"></i>05.07.2026</span></p></div></div>
        """.trimIndent()
        val info = PageParser.parse(page(0, 1, 0, placeholder), url)!!
        assertTrue(info.comments.isEmpty())
        assertEquals(Level.NONE, info.level)
    }

    @Test
    fun missingRankClassFallsBackToPercent() {
        val html = page(40, 3, 3, "").replace("progress-bar-rank3", "")
        assertEquals(Level.NEUTRAL, PageParser.parse(html, url)!!.level)
    }

    @Test
    fun captchaOrUnrelatedPageIsNotANumberPage() {
        assertNull(PageParser.parse("<body class=\"ctrl-recaptcha\"><div>Підтвердіть, що ви не робот</div></body>", url))
        assertNull(PageParser.parse("", url))
    }

    private val pagination = """
        <ul id="pagination" class="pagination">
        <li class="active"><a href="#" data-page="1">1</a></li>
        <li><a href="/nomer/0501234567/p/2" data-page="2">2</a></li>
        <li><a href="/nomer/0501234567/p/3" data-page="3">3</a></li>
        <li><a href="/nomer/0501234567/p/2" data-page="2">&raquo;</a></li>
        </ul>
    """.trimIndent()

    @Test
    fun numberOfPagesComesFromThePaginationLinks() {
        val html = page(75, 4, 30, comment(4, "Надокучливий", "текст", "01.01.2026")) + pagination
        assertEquals(3, PageParser.parsePages(html))
        assertEquals(3, PageParser.parse(html, url)!!.pages)
    }

    @Test
    fun aPageWithoutPaginationHasOnePage() {
        val html = page(75, 4, 2, comment(4, "Надокучливий", "текст", "01.01.2026"))
        assertEquals(1, PageParser.parsePages(html))
        assertEquals(1, PageParser.parse(html, url)!!.pages)
    }

    @Test
    fun aFurtherPageYieldsItsOwnComments() {
        val html = page(75, 4, 30, comment(4, "Надокучливий", "з другої сторінки", "02.01.2026") + comment(5, "Небезпечний", "ще одна", "03.01.2026"))
        assertEquals(listOf("з другої сторінки", "ще одна"), PageParser.parseComments(html).map { it.text })
    }

    @Test
    fun entityDecoderLeavesUnknownEntitiesAlone() {
        assertEquals("a &unknown; b", PageParser.decodeEntities("a &unknown; b"))
        assertEquals("a &#99999999999; b", PageParser.decodeEntities("a &#99999999999; b"))
        assertNotNull(PageParser.htmlToText("<p>x</p>"))
    }
}
