package eu.kanade.tachiyomi.extension.en.watchanimeworld

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.ParsedHttpSource
import eu.kanade.tachiyomi.util.asJsoup
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import rx.Observable

class WatchAnimeWorld : ParsedHttpSource() {
    override val name = "WatchAnimeWorld"
    override val baseUrl = "https://watchanimeworld.in"
    override val lang = "en"
    override val supportsLatest = true
    override val client: OkHttpClient = network.client

    // --- Listings (popular/latest) ---
    override fun popularMangaRequest(page: Int): Request = GET("$baseUrl/series/", headers)
    override fun popularMangaSelector(): String = ".series-card, .post, article"
    override fun popularMangaFromElement(element: Element): SManga {
        val manga = SManga.create()
        val a = element.selectFirst("a[href*='/series/']") ?: element.selectFirst("a")
        val title = element.selectFirst(".title, h3, h2") ?: a
        manga.setUrlWithoutDomain(a?.attr("href") ?: "")
        manga.title = title?.text()?.trim() ?: a?.text()?.trim() ?: "Unknown"
        manga.thumbnail_url = element.selectFirst("img")?.attr("src")
        return manga
    }
    override fun popularMangaNextPageSelector(): String = ""

    override fun latestUpdatesRequest(page: Int): Request = popularMangaRequest(page)
    override fun latestUpdatesSelector(): String = popularMangaSelector()
    override fun latestUpdatesFromElement(element: Element): SManga = popularMangaFromElement(element)
    override fun latestUpdatesNextPageSelector(): String = ""

    // --- Search ---
    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val url = "$baseUrl/?s=${java.net.URLEncoder.encode(query, "utf-8")}"
        return GET(url, headers)
    }
    override fun searchMangaSelector(): String = ".post, article"
    override fun searchMangaFromElement(element: Element): SManga = popularMangaFromElement(element)
    override fun searchMangaNextPageSelector(): String = ""

    // --- Details (series page) ---
    override fun fetchMangaDetails(manga: SManga): Observable<SManga> {
        val req = GET(manga.url, headers)
        return client.newCall(req).asObservable()
            .map { it.asJsoup() }
            .map { doc ->
                manga.thumbnail_url = doc.selectFirst(".cover img, .post-thumbnail img, .wp-post-image")?.attr("src")
                manga.description = doc.selectFirst(".summary, .entry-content, .post-content")?.text()
                manga.genre = doc.select(".genres a, .tags a").joinToString { it.text() }
                manga
            }
    }

    // --- Chapters (episodes) ---
    override fun chapterListParse(response: Response): List<SChapter> {
        val doc = response.asJsoup()
        val chapters = mutableListOf<SChapter>()

        val content = doc.selectFirst(".series-content, .entry-content, .post-content, .content") ?: doc.body()

        val anchors = content.select("a[href]").filter { el ->
            val href = el.attr("href")
            (href.contains("/series/") || href.contains("/episode/") || el.text().contains("View", true) || el.attr("class").contains("episode", true))
        }

        val candidates = if (anchors.isNotEmpty()) anchors else content.select("a[href*='/series/'], a[href*='/episode/'], a[href*='/watch/']")

        for (el in candidates) {
            val href = el.absUrl("href").ifBlank { el.attr("href") }
            if (href.isBlank()) continue
            if (href.contains("javascript:") || href.startsWith("mailto:")) continue
            val chapter = SChapter.create()
            chapter.setUrlWithoutDomain(href)
            val text = el.text().trim()
            val heading = el.closest("li")?.selectFirst("h3, h4, strong, span")?.text()
                ?: el.closest("div")?.selectFirst("h3, h4, strong, span")?.text()
            chapter.name = when {
                !text.isBlank() && text.length > 2 -> text
                !heading.isNullOrBlank() -> heading
                else -> href
            }
            chapters.add(chapter)
        }

        return chapters.distinctBy { it.url }
    }
    override fun chapterFromElement(element: Element): SChapter = throw UnsupportedOperationException("Not used")

    // --- Pages (resolve stream URL) ---
    override fun pageListParse(response: Response): List<Page> {
        val doc = response.asJsoup()
        val pages = mutableListOf<Page>()

        // 1) <video> sources
        val videoSource = doc.selectFirst("video source[src], video[src]")
        if (videoSource != null) {
            val src = videoSource.attr("src").ifBlank { videoSource.attr("data-src") }
            if (src.isNotBlank()) pages.add(Page(0, "", src))
            return pages
        }

        // 2) iframe players
        val iframe = doc.selectFirst("iframe[src], iframe[data-src]")
        if (iframe != null) {
            var src = iframe.attr("src").ifBlank { iframe.attr("data-src") }
            if (src.isNotBlank()) {
                src = response.request().url().resolve(src)?.toString() ?: src
                pages.add(Page(0, "", src))
                return pages
            }
        }

        // 3) script-contained URLs (m3u8/mp4)
        val scripts = doc.select("script")
        val urlCandidates = mutableListOf<String>()
        for (s in scripts) {
            val text = s.data()
            val regex = Regex("(https?:\\\\?/\\\\?/[^\"'\\s]+\\.(m3u8|mp4)[^\"'\\s]*)")
            val matches = regex.findAll(text)
            for (m in matches) {
                val u = m.groupValues[1].replace("\\/", "/")
                urlCandidates.add(u)
            }
        }
        if (urlCandidates.isNotEmpty()) {
            pages.add(Page(0, "", urlCandidates.first()))
            return pages
        }

        // 4) fallback: return page itself
        pages.add(Page(0, "", response.request().url().toString()))
        return pages
    }

    override fun imageUrlParse(document: Document): String = document.selectFirst("img")?.attr("src") ?: ""
}
