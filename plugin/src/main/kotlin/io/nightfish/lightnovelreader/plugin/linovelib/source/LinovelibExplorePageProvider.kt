package io.nightfish.lightnovelreader.plugin.linovelib.source

import android.net.Uri
import io.nightfish.lightnovelreader.api.explore.ExploreBooksRow
import io.nightfish.lightnovelreader.api.explore.ExploreDisplayBook
import io.nightfish.lightnovelreader.api.web.explore.AbstractDefaultExplorePageProvider
import io.nightfish.lightnovelreader.api.web.explore.ExploreExpandedPageDataSource
import io.nightfish.lightnovelreader.api.web.explore.ExploreTapPageDataSource
import io.nightfish.lightnovelreader.api.web.search.SearchResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.IOException

internal class LinovelibExplorePageProvider(
    private val htmlLoader: suspend (String) -> String,
    private val parser: LinovelibHtmlParser,
    private val searchRelated: (String) -> Flow<SearchResult>,
    private val host: String = LinovelibUrls.HOST,
    private val metadata: LinovelibMetadataStore,
    private val loadHomepageRows: suspend () -> List<ParsedExploreRow>,
    private val reenabledPages: () -> Map<String, ExploreExpandedPageDataSource> = { emptyMap() },
    private val listPageParser: (String) -> ParsedListPage? = { parser.parseListPage(it) }
) : AbstractDefaultExplorePageProvider() {
    private data class ExpandedPageDefinition(val title: String, val targetUrl: String?)

    private val definitionLock = Any()
    private val expandedPageDefinitions = linkedMapOf<String, ExpandedPageDefinition>()
    private val defaultWenkuUrl = LinovelibUrls.wenku(host, "lastupdate", 1)
    private val defaultWenku = LinovelibSharedPage<ParsedListPage?>(
        cacheMillis = LinovelibDataSourceConfiguration.exploreTabCacheMillis,
        accepts = { it != null }
    )
    private val booklists = LinovelibRecentPages<ParsedListPage>()
    private val rankings = LinovelibRecentPages<List<ParsedExploreRow>>(
        cacheMillis = LinovelibDataSourceConfiguration.exploreTabCacheMillis
    )

    override val exploreExpandedPageDataSourceMap: MutableMap<String, ExploreExpandedPageDataSource>
        get() {
            val definitions = synchronized(definitionLock) { expandedPageDefinitions.toMap() }
            // ponytail: API 3 exposes a Map, so each read creates O(definitions) lightweight pages.
            // The host keeps one page per ViewModel; construction must never start I/O.
            val pages = reenabledPages().toMutableMap()
            for ((id, definition) in definitions) {
                if (definition.targetUrl != null || id !in pages) pages[id] = createExpandedPage(id, definition)
            }
            return pages
        }

    init {
        registerExpandedPageDefinition(WENKU_PAGE_ID, ExpandedPageDefinition("文库", defaultWenkuUrl))
        registerTapPage(LinovelibRowsExploreTapPage("推荐") {
            val rows = loadHomepageRows()
            LinovelibDataSourceConfiguration.recommendationTitles
                .mapNotNull { title -> rows.firstOrNull { it.title == title } }
                .map { displayRow(it) }
        })
        registerTapPage(LinovelibRowsExploreTapPage("排行") {
            val url = LinovelibUrls.top(host)
            rankings.load(url) {
                parser.parseRankingRows(htmlLoader(url)).takeIf { it.isNotEmpty() }
            }.orEmpty().map { displayRow(it) }
        })
        registerTapPage(LinovelibRowsExploreTapPage("文库") {
            val books = loadListPage(defaultWenkuUrl)?.books.orEmpty()
                .take(MAX_WENKU_PREVIEW_BOOKS)
            val row = ParsedExploreRow("全部轻小说", books)
            listOf(displayRow(row, WENKU_PAGE_ID))
        })
    }

    private suspend fun loadListPage(url: String): ParsedListPage? {
        val fetch: suspend () -> ParsedListPage? = { listPageParser(htmlLoader(url)) }
        return if (url == defaultWenkuUrl) defaultWenku.load(fetch = fetch) else booklists.load(url, fetch)
    }

    private fun displayRow(row: ParsedExploreRow, fixedExpandedPageId: String? = null): ExploreBooksRow {
        metadata.rememberBooks(row.books)
        val pageId = fixedExpandedPageId ?: row.expandedUrl?.let { url ->
            "linovelib-list-${url.removePrefix(host)}".also { id ->
                registerExpandedPageDefinition(id, ExpandedPageDefinition(row.title, url))
            }
        }
        return ExploreBooksRow(
            title = row.title,
            expandable = pageId != null,
            expandedPageDataSourceId = pageId,
            bookList = row.books.map { book ->
                ExploreDisplayBook(
                    id = book.id,
                    title = book.title,
                    author = book.author,
                    coverUri = Uri.parse(book.coverUrl)
                )
            }
        )
    }

    private fun registerExpandedPageDefinition(id: String, definition: ExpandedPageDefinition) {
        // Do not use the inherited registration method: it would write into a disposable snapshot.
        synchronized(definitionLock) {
            if (id !in expandedPageDefinitions) expandedPageDefinitions[id] = definition
        }
    }

    fun registerRelatedPage(tag: String): String {
        val displayTag = tag.trim()
        val baseId = "$RELATED_PAGE_ID-${Integer.toHexString(displayTag.hashCode())}"
        synchronized(definitionLock) {
            val targetUrl = metadata.relatedTarget(displayTag)
            var pageId = baseId
            var suffix = 2
            while (true) {
                val existing = expandedPageDefinitions[pageId]
                if (existing == null) {
                    expandedPageDefinitions[pageId] = ExpandedPageDefinition(displayTag, targetUrl)
                    return pageId
                }
                if (existing.title == displayTag) {
                    if (targetUrl != null && targetUrl != existing.targetUrl) {
                        expandedPageDefinitions[pageId] = existing.copy(targetUrl = targetUrl)
                    }
                    return pageId
                }
                pageId = "$baseId-${suffix++}"
            }
        }
    }

    private fun createExpandedPage(id: String, definition: ExpandedPageDefinition): ExploreExpandedPageDataSource {
        val targetUrl = definition.targetUrl
            ?: return LinovelibRelatedExpandedPageDataSource(searchRelated, definition.title)
        val wenkuFilters = if (id == WENKU_PAGE_ID) LinovelibWenkuFilters(host) else null
        return LinovelibLinkedExpandedPageDataSource(
            displayTag = definition.title,
            targetUrl = targetUrl,
            loadPage = ::loadListPage,
            filters = wenkuFilters?.filters.orEmpty(),
            filteredUrl = wenkuFilters?.let { filters -> { filters.url() } },
            metadata = metadata
        )
    }

    companion object {
        private const val MAX_WENKU_PREVIEW_BOOKS = 12
        const val RELATED_PAGE_ID = "linovelib-related"
        const val WENKU_PAGE_ID = "linovelib-wenku"
    }
}

private class LinovelibRowsExploreTapPage(
    override val title: String,
    private val rowsLoader: suspend () -> List<ExploreBooksRow>
) : ExploreTapPageDataSource {
    override fun getRowsFlow(): Flow<List<ExploreBooksRow>> = flow {
        // API 3 hosts retain the previous tab's rows until this flow emits.
        emit(emptyList())
        val rows = try {
            rowsLoader()
        } catch (_: IOException) {
            // API 3 宿主把空列表视为加载中，失败时用一行标题提示重试。
            listOf(ExploreBooksRow("加载失败，请下拉刷新", emptyList()))
        }
        emit(rows)
    }
}
