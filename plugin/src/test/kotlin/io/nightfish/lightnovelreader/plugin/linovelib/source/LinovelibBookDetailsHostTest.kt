package io.nightfish.lightnovelreader.plugin.linovelib.source

import android.content.Context
import android.content.ContextWrapper
import io.nightfish.lightnovelreader.api.web.search.SearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LinovelibBookDetailsHostTest {
    @Test
    fun ordinaryDetailsKeepLiveFirstAndBothFallbackLevels() = runBlocking {
        val metadata = LinovelibMetadataStore()
        metadata.rememberBooks(listOf(ParsedExploreBook("1", "Summary", "Writer", "")))
        var html = "<html>Verification required</html>"
        var failure: Throwable? = null
        val requests = mutableListOf<String>()
        val events = mutableListOf<String>()
        val source = source(metadata, events) { url ->
            requests += url
            failure?.let { throw it }
            html
        }

        assertEquals("Summary", source.getBookInformation("1").title)
        html = detail("Fresh")
        assertEquals("Fresh", source.getBookInformation("1").title)
        assertEquals("${LinovelibUrls.HOST}/author/a.html", metadata.relatedTarget("作者：Author"))
        html = "<html>Verification required</html>"
        assertEquals("Fresh", source.getBookInformation("1").title)
        assertTrue(events.isEmpty())
        failure = IllegalStateException("Unavailable")
        assertEquals("Fresh", source.getBookInformation("1").title)
        assertTrue(source.getBookInformation("2").isEmpty())
        assertEquals(5, requests.size)
        assertEquals(2, events.count { it.startsWith("BOOK_ERROR ") })

        val other = source(LinovelibMetadataStore(), mutableListOf()) { html }
        assertTrue(other.getBookInformation("1").isEmpty())
    }

    @Test
    fun directSearchDefersTheDetailRequestToNavigation() = runBlocking {
        val requests = mutableListOf<String>()
        val events = mutableListOf<String>()
        val source = source(LinovelibMetadataStore(), events) { url ->
            requests += url
            detail("Full detail")
        }
        val search = source.searchProvider
        val result = search.search(search.searchTypes.single(), "1").toList().first() as SearchResult.SingleBook
        assertEquals("1", result.bookId)
        assertTrue(requests.isEmpty())
        assertEquals("Full detail", source.getBookInformation(result.bookId).title)
        assertEquals(listOf(LinovelibUrls.book(LinovelibUrls.HOST, "1")), requests)
        assertFalse(events.any { it.contains("ERROR") })
    }

    @Test
    fun detailCancellationPropagatesWithoutFallbackOrFailureLog() = runBlocking {
        val metadata = LinovelibMetadataStore()
        metadata.rememberBooks(listOf(ParsedExploreBook("1", "Summary", "", "")))
        val cancelled = CancellationException("Cancelled")
        val events = mutableListOf<String>()
        val source = source(metadata, events) { throw cancelled }
        assertSame(cancelled, runCatching { source.getBookInformation("1") }.exceptionOrNull())
        assertFalse(events.any { it.contains("ERROR") })
        assertNull(metadata.bookInformation("1"))
    }

    @Test
    fun canonicalSearchRedirectSuppliesFullDetailsForTheMatchingBookOnlyOnce() = runBlocking {
        val metadata = LinovelibMetadataStore()
        val host = LinovelibUrls.HOST
        val detailUrl = LinovelibUrls.book(host, "1")
        val unrelatedUrl = LinovelibUrls.book(host, "2")
        val requests = mutableListOf<String>()
        val source = source(metadata, mutableListOf()) { url ->
            requests += url
            detail(if (url == unrelatedUrl) "Other book" else "Fresh detail")
        }
        val redirectedHtml = """
            ${detail("Redirected")}
            <div id="bookSummary"><content>Full synopsis from the redirect</content></div>
            <div class="book-detail-info"><span class="book-meta book-layout-inline">72.1万字</span></div>
            <div class="book-status">最后更新 2026-10-20</div>
        """.trimIndent()
        val provider = testSearchProvider(
            htmlLoader = { url ->
                requests += url
                error("Redirect must not request details")
            },
            searchHtmlLoader = { url ->
                requests += url
                LinovelibHtmlResponse(detailUrl, redirectedHtml)
            },
            metadata = metadata
        )
        val searchUrl = LinovelibUrls.search(host, "query")

        val results = provider.search(provider.searchTypes.single(), "query").toList()
        val card = (results.first() as SearchResult.MultipleBook).bookInformation
        assertTrue(results.last() is SearchResult.End)
        assertEquals(listOf(searchUrl), requests)

        assertEquals("Other book", source.getBookInformation("2").title)
        val opened = source.getBookInformation(card.id)
        assertEquals(listOf(searchUrl, unrelatedUrl), requests)
        assertNotSame(card, opened)
        assertEquals("1", opened.id)
        assertEquals("Redirected", opened.title)
        assertEquals("Author", opened.author)
        assertEquals("Full synopsis from the redirect", opened.description)
        assertEquals(721_000, opened.wordCount.count)
        assertEquals("2026-10-20T00:00", opened.lastUpdated.toString())

        assertEquals("Fresh detail", source.getBookInformation(card.id).title)
        assertEquals(listOf(searchUrl, unrelatedUrl, detailUrl), requests)
    }

    @Test
    fun invalidCanonicalRedirectClearsPriorHandoffAndKeepsSingleBookFallback() = runBlocking {
        val metadata = LinovelibMetadataStore()
        val detailUrl = LinovelibUrls.book(LinovelibUrls.HOST, "1")
        var html = detail("Redirected")
        val requests = mutableListOf<String>()
        val provider = testSearchProvider(
            htmlLoader = { url ->
                requests += url
                error("Redirect must not request details")
            },
            searchHtmlLoader = { LinovelibHtmlResponse(detailUrl, html) },
            metadata = metadata
        )
        val source = source(metadata, mutableListOf()) { url ->
            requests += url
            detail("Fresh detail")
        }

        val invalidPages = listOf(
            "<html>Verification required</html>",
            detail("Redirected") + "<div class=\"book-status\">最后更新 2026-02-30</div>"
        )
        for ((index, invalidPage) in invalidPages.withIndex()) {
            html = detail("Redirected")
            assertTrue(provider.search(provider.searchTypes.single(), "query").toList().first() is SearchResult.MultipleBook)
            html = invalidPage
            val fallback = provider.search(provider.searchTypes.single(), "query").toList().first() as SearchResult.SingleBook
            assertEquals("Redirected", metadata.bookInformation("1")?.title)
            assertEquals(index, requests.size)
            assertEquals("Fresh detail", source.getBookInformation(fallback.bookId).title)
        }
        assertEquals(List(invalidPages.size) { detailUrl }, requests)
    }

    @Test
    fun noncanonicalRedirectCanRenderACardButOpeningItStillFetchesDetails() = runBlocking {
        val metadata = LinovelibMetadataStore()
        val requests = mutableListOf<String>()
        val provider = testSearchProvider(
            htmlLoader = { url ->
                requests += url
                error("Redirect must not request details")
            },
            searchHtmlLoader = { LinovelibHtmlResponse("https://example.test/novel/1.html", detail("Redirected")) },
            metadata = metadata
        )
        val source = source(metadata, mutableListOf()) { url ->
            requests += url
            detail("Fresh detail")
        }

        val results = provider.search(provider.searchTypes.single(), "query").toList()
        val card = (results.first() as SearchResult.MultipleBook).bookInformation
        assertEquals("Redirected", card.title)
        assertEquals("Fresh detail", source.getBookInformation(card.id).title)
        assertEquals(listOf(LinovelibUrls.book(LinovelibUrls.HOST, "1")), requests)
    }

    @Test
    fun repeatedLoadKeepsTheActiveOfflineProbeJob() {
        val source = source(LinovelibMetadataStore(), mutableListOf()) { error("No detail request expected") }
        val probe = Job()
        val field = LinovelibWebDataSource::class.java.getDeclaredField("offlineProbeJob").apply {
            isAccessible = true
            set(source, probe)
        }
        try {
            source.onLoad()
            source.onLoad()
            assertSame(probe, field.get(source))
            assertTrue(probe.isActive)
        } finally {
            (field.get(source) as Job).cancel()
            probe.cancel()
        }
    }

    @Test
    fun publicHostConstructorRemainsAvailable() {
        assertNotNull(LinovelibWebDataSource::class.java.getConstructor(Context::class.java))
    }

    private fun source(
        metadata: LinovelibMetadataStore,
        events: MutableList<String>,
        load: suspend (String) -> String
    ) = LinovelibWebDataSource(
        object : ContextWrapper(null) {
            // The constructor only retains this path; these tests never localize images.
            override fun getFilesDir() = File("/data/local/tmp/linovelib-book-details-unused")
        }, metadata, LinovelibDiagnostics { _, _, message, _ -> events += message }, load
    )

    private fun detail(title: String) =
        "<h1 class=\"book-title\">$title</h1><span class=\"authorname\"><a href=\"/author/a.html\">Author</a></span>"
}
