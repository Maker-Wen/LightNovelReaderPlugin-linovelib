package io.nightfish.lightnovelreader.plugin.linovelib.source

import io.nightfish.lightnovelreader.api.util.local
import io.nightfish.lightnovelreader.api.web.search.SearchProvider
import io.nightfish.lightnovelreader.api.web.search.SearchResult
import io.nightfish.lightnovelreader.api.web.search.SearchType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow

// 关联书单也走当前搜索入口，但纯数字作者名或标签不能被当成书号。
private val relatedType = SearchType("related", "关联书单".local(), "".local())

internal fun SearchProvider.searchRelated(keyword: String) = search(relatedType, keyword)

internal class LinovelibSearchProvider(
    private val searchHtmlLoader: suspend (String) -> LinovelibHtmlResponse,
    private val parser: LinovelibHtmlParser,
    private val diagnostics: LinovelibDiagnostics,
    private val metadata: LinovelibMetadataStore,
    private val details: LinovelibBookDetails,
    private val host: String = LinovelibUrls.HOST
) : SearchProvider {
    private val cache = LinovelibRecentPages<List<ParsedExploreBook>>()

    override val searchTypes: List<SearchType> = listOf(
        SearchType(
            type = "book",
            name = "综合".local(),
            tip = "搜索书名、作者、标签".local()
        )
    )

    override fun search(searchType: SearchType, keyword: String): Flow<SearchResult> = flow {
        emitResults(searchType, keyword.trim())
        emit(SearchResult.End())
    }

    private suspend fun FlowCollector<SearchResult>.emitResults(searchType: SearchType, query: String) {
        val allowDirectNavigation = searchType.type != relatedType.type
        val bookId = if (allowDirectNavigation) parser.bookIdFromKeyword(query) else null
        diagnostics.info(
            "SEARCH_START",
            linkedMapOf("type" to searchType.type, "keyword" to query, "directBookId" to bookId)
        )
        if (bookId != null) {
            emit(SearchResult.SingleBook(bookId))
            diagnostics.info("SEARCH_DONE", mapOf("mode" to "direct", "results" to 1, "bookId" to bookId))
            return
        }
        if (query.isEmpty()) return emit(SearchResult.Empty())

        val searchUrl = LinovelibUrls.search(host, query)
        val cachedBooks = cache.get(searchUrl)
        if (cachedBooks != null) {
            emitBooks(cachedBooks)
            if (cachedBooks.isEmpty()) emit(SearchResult.Empty())
            diagnostics.info("SEARCH_DONE", mapOf("mode" to "cache", "keyword" to query, "results" to cachedBooks.size))
            return
        }
        emitPages(query, searchUrl, allowDirectNavigation)
    }

    private suspend fun FlowCollector<SearchResult>.emitPages(
        query: String, searchUrl: String, allowDirectNavigation: Boolean
    ) {
        val books = mutableListOf<ParsedExploreBook>()
        val visitedPageUrls = mutableSetOf<String>()
        var pagesLoaded = 0
        var declaredLastPage = 1
        var pageUrl: String? = searchUrl
        var pageError: String? = null
        var repeatedPageUrl: String? = null
        while (pageUrl != null) {
            val url = pageUrl
            val requestedPage = pageIdentity(url)
            if (!visitedPageUrls.add(requestedPage)) {
                repeatedPageUrl = url
                break
            }
            val searchResponse = try {
                searchHtmlLoader(url)
            } catch (_: SearchVerificationCancelled) {
                // 宿主收到 Error 会隐藏已显示的书籍。取消只结束本次搜索，不缓存部分结果。
                diagnostics.info("SEARCH_CANCELLED", mapOf("pages" to pagesLoaded))
                return
            } catch (failure: Throwable) {
                failure.rethrowIfCancellation()
                diagnostics.searchError("SEARCH_REQUEST_ERROR", failure, mapOf("page" to pagesLoaded + 1))
                pageError = "Linovelib 搜索请求失败，请稍后重试"
                break
            }

            val finalPage = pageIdentity(searchResponse.finalUrl)
            if (finalPage != requestedPage && !visitedPageUrls.add(finalPage)) {
                repeatedPageUrl = searchResponse.finalUrl
                break
            }

            val redirectedBookId = parser.bookIdFromKeyword(searchResponse.finalUrl)
            if (redirectedBookId != null) {
                return emitRedirect(redirectedBookId, searchResponse, allowDirectNavigation)
            }

            val page = searchResponse.listPage(parser)
            if (page == null) {
                pageError = "无法识别 Linovelib 搜索结果，请稍后重试"
                break
            }
            diagnostics.info(
                "SEARCH_SOURCE",
                mapOf("source" to "site-search", "keyword" to query, "url" to url, "books" to page.books.size)
            )
            emitBooks(page.books)
            books += page.books
            pagesLoaded++
            declaredLastPage = maxOf(declaredLastPage, page.lastPage)
            pageUrl = page.nextPageUrl
        }
        if (repeatedPageUrl != null) {
            diagnostics.info("SEARCH_PAGINATION_LOOP", mapOf("url" to repeatedPageUrl, "pages" to pagesLoaded))
            pageError = "Linovelib 搜索分页出现循环，请稍后重试"
        }
        if (pageError != null) {
            // 官方阅读器收到 Error 会隐藏整张列表。后续页失败时保留已展示的书。
            if (books.isEmpty()) emit(SearchResult.Error(pageError))
        } else {
            currentCoroutineContext().ensureActive()
            // A missing next link on a page that advertises more results is not cacheable.
            if (pagesLoaded >= declaredLastPage) cache.remember(searchUrl, books.toList())
            if (books.isEmpty()) emit(SearchResult.Empty())
        }
        diagnostics.info(
            "SEARCH_DONE",
            linkedMapOf("mode" to "text", "keyword" to query, "results" to books.size)
        )
    }

    private suspend fun FlowCollector<SearchResult>.emitRedirect(
        bookId: String, response: LinovelibHtmlResponse, allowDirectNavigation: Boolean
    ) {
        val book = runCatching {
            val canonical = pageIdentity(response.finalUrl) == LinovelibUrls.book(host, bookId)
            details.acceptHtml(bookId, response.html, fromSearchRedirect = canonical)?.toMutableBookInformation()
        }.onFailure {
            it.rethrowIfCancellation()
            diagnostics.error("SEARCH_REDIRECT_ERROR", it, mapOf("bookId" to bookId))
        }.getOrNull()
        when {
            book != null -> emit(SearchResult.MultipleBook(book))
            allowDirectNavigation -> emit(SearchResult.SingleBook(bookId))
            else -> emit(SearchResult.Error("无法识别 Linovelib 搜索结果，请稍后重试"))
        }
        diagnostics.info("SEARCH_DONE", mapOf("mode" to "redirect", "results" to 1, "bookId" to bookId))
    }

    private fun pageIdentity(url: String): String = url.substringBefore('#')

    private suspend fun FlowCollector<SearchResult>.emitBooks(books: List<ParsedExploreBook>) {
        metadata.rememberBooks(books)
        books.forEach { book ->
            emit(SearchResult.MultipleBook(metadata.createListCard(book)))
        }
    }
}
