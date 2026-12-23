package io.nightfish.lightnovelreader.plugin.linovelib.source

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.jsoup.Connection
import org.jsoup.Jsoup
import java.io.IOException

internal const val LINOVELIB_CONTENT_USER_AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Mobile Safari/537.36 EdgA/135.0.0.0"

internal class LinovelibHtmlResponse(val finalUrl: String, val html: String) {
    // 确认验证成功时已解析过的书目，直接交给搜索列表。
    private var parsedList: ParsedListPage? = null

    fun listPage(parser: LinovelibHtmlParser): ParsedListPage? =
        parsedList ?: parser.parseListPage(html, finalUrl)?.also { parsedList = it }
}

internal class LinovelibHttpResponse(val raw: Connection.Response, val html: String)

internal class LinovelibHttpStatusException(statusCode: Int, url: String) :
    IOException("HTTP $statusCode for $url")

internal class LinovelibHttpClient(
    private val host: String = LinovelibUrls.HOST,
    private val diagnostics: LinovelibDiagnostics = LinovelibDiagnostics(),
    private val requestCoordinator: LinovelibRequestCoordinator = LinovelibRequestCoordinator(),
    searchPrompt: LinovelibSearchPrompt? = null,
    searchNowMillis: () -> Long = System::currentTimeMillis
) {
    // Until a request confirms availability, let API 3 hosts show their loading state.
    private val offlineStateFlow = MutableStateFlow(false)
    val isOffLineFlow: StateFlow<Boolean> = offlineStateFlow.asStateFlow()
    private val sessionCookies = mutableMapOf<String, String>()
    private val parser = LinovelibHtmlParser(host)
    private val homepage = LinovelibSharedPage<Result<List<ParsedExploreRow>>>(
        cacheMillis = LinovelibDataSourceConfiguration.exploreTabCacheMillis,
        accepts = { parsed ->
            parsed.getOrNull().orEmpty().any { it.title in LinovelibDataSourceConfiguration.recommendationTitles }
        }
    )

    suspend fun checkOffline(): Boolean = checkHomepage(allowCached = false)

    suspend fun checkStartupOffline(): Boolean = checkHomepage(allowCached = !offlineStateFlow.value)

    private suspend fun checkHomepage(allowCached: Boolean): Boolean = withContext(Dispatchers.IO) {
        var performedProbe = false
        try {
            homepage.load(allowCached) {
                performedProbe = true
                fetchHomepageRows(availabilityCheck = true)
            }
            false
        } catch (_: IOException) {
            if (performedProbe || offlineStateFlow.value) return@withContext true
            // A failed recommendation load did not publish availability. Probe normally so
            // the result is ordered with other network responses by the request coordinator.
            try {
                loadPlainHtml(host, availabilityCheck = true)
                false
            } catch (_: IOException) {
                true
            }
        }
    }

    suspend fun loadHomepageRows(): List<ParsedExploreRow> =
        homepage.load(allowCached = !offlineStateFlow.value) { fetchHomepageRows() }.getOrThrow()

    private suspend fun fetchHomepageRows(availabilityCheck: Boolean = false): Result<List<ParsedExploreRow>> {
        val html = loadPlainHtml(host, availabilityCheck)
        // Availability depends on the HTTP response. The recommendation page handles parse failures.
        return try {
            Result.success(parser.parseExploreRows(html))
        } catch (failure: RuntimeException) {
            failure.rethrowIfCancellation()
            Result.failure(failure)
        }
    }

    suspend fun loadHtml(url: String): String = loadPlainHtml(url)

    private suspend fun loadPlainHtml(url: String, availabilityCheck: Boolean = false): String = executeRequest(
        url = url,
        userAgent = USER_AGENT,
        referrer = host,
        availabilityCheck = availabilityCheck
    ).html

    suspend fun loadChapterPage(url: String): LinovelibHtmlResponse = executeRequest(
        url = url,
        userAgent = LINOVELIB_CONTENT_USER_AGENT,
        referrer = "${host}/",
        cookies = mapOf("night" to "0"),
        cacheControl = true
    ).let { LinovelibHtmlResponse(it.raw.url().toString(), it.html) }

    private val searchSession = LinovelibSearchSession(host, searchPrompt, searchNowMillis) { search ->
        executeRequest(
            url = search.url,
            userAgent = LINOVELIB_CONTENT_USER_AGENT,
            referrer = search.referrer,
            cacheControl = true,
            search = search
        )
    }

    suspend fun loadSearchPage(url: String): LinovelibHtmlResponse = searchSession.load(url)

    private suspend fun executeRequest(
        url: String,
        userAgent: String,
        referrer: String,
        cookies: Map<String, String> = emptyMap(),
        cacheControl: Boolean = false,
        search: SearchRequest? = null,
        availabilityCheck: Boolean = false
    ): LinovelibHttpResponse {
        // 翻页链接的路径也可能含有搜索词。
        val logUrl = when {
            search == null -> url
            search.image -> "captcha"
            else -> "search"
        }
        val startedAt = System.nanoTime()
        try {
            var attempt = 0
            while (true) {
                val (response, retryDelay) = try {
                    executeSingleRequest(
                        url = url,
                        userAgent = userAgent,
                        referrer = referrer,
                        cookies = cookies,
                        cacheControl = cacheControl,
                        search = search,
                        attempt = attempt,
                        availabilityCheck = availabilityCheck
                    )
                } catch (throwable: Throwable) {
                    // 验证码由用户提交一次。网络失败时也不能自行重放表单。
                    if (search?.form != null || throwable !is IOException || attempt == LinovelibRequestPolicy.maxAttempts - 1) {
                        throw throwable
                    }
                    val retryDelay = LinovelibRequestPolicy.networkRetryDelayMillis(attempt)
                    diagnostics.info(
                        "HTTP_RETRY",
                        mapOf(
                            "requested" to logUrl,
                            "attempt" to attempt + 1,
                            "delayMs" to retryDelay,
                            "reason" to throwable.javaClass.simpleName
                        )
                    )
                    attempt++
                    continue
                }

                val html = if (search?.image == true) "" else response.body()
                val finalUrl = if (search == null) response.url().toString() else logUrl
                val successful = diagnostics.isSuccessfulHttpStatus(response.statusCode())
                diagnostics.info(
                    if (successful) "HTTP_OK" else "HTTP_STATUS_ERROR",
                    linkedMapOf(
                        "requested" to logUrl,
                        "final" to finalUrl,
                        "status" to response.statusCode(),
                        "chars" to html.length,
                        "elapsedMs" to elapsedMilliseconds(startedAt),
                        "loadFailure" to diagnostics.hasLoadFailure(html)
                    )
                )
                if (successful) {
                    return LinovelibHttpResponse(response, html)
                }

                if (retryDelay == null) {
                    throw LinovelibHttpStatusException(response.statusCode(), finalUrl)
                }
                diagnostics.info(
                    "HTTP_RETRY",
                    mapOf(
                        "requested" to logUrl,
                        "status" to response.statusCode(),
                        "attempt" to attempt + 1,
                        "delayMs" to retryDelay
                    )
                )
                attempt++
            }
        } catch (throwable: Throwable) {
            throwable.rethrowIfCancellation()
            val fields = linkedMapOf(
                "requested" to logUrl,
                "elapsedMs" to elapsedMilliseconds(startedAt)
            )
            if (search == null) diagnostics.error("HTTP_ERROR", throwable, fields)
            else diagnostics.searchError("HTTP_ERROR", throwable, fields)
            throw throwable
        }
    }

    private suspend fun executeSingleRequest(
        url: String,
        userAgent: String,
        referrer: String,
        cookies: Map<String, String>,
        cacheControl: Boolean,
        search: SearchRequest?,
        attempt: Int,
        availabilityCheck: Boolean
    ): AttemptResponse = requestCoordinator.execute(
        cooldownAfter = { result ->
            if (attempt < LinovelibRequestPolicy.maxAttempts - 1 && result.exceptionOrNull() is IOException) {
                LinovelibRequestPolicy.networkRetryDelayMillis(attempt)
            } else null
        }
    ) {
        try {
            // 排队或重试期间，之前取得的搜索验证可能已经过期。
            val requestCookies = search?.cookies?.invoke() ?: (sessionCookies + cookies)
            val connection = Jsoup.connect(url)
                .userAgent(userAgent)
                .header("Accept", "*/*")
                .header("Accept-Language", ACCEPT_LANGUAGE)
                .referrer(referrer)
                .cookies(requestCookies)
                .ignoreHttpErrors(true)
                .ignoreContentType(true)
                .timeout(12_000)
            if (cacheControl) connection.header("Cache-Control", "no-cache")
            if (search != null) {
                connection.followRedirects(false)
                if (search.image) connection.maxBodySize(256 * 1024)
                if (search.form != null) {
                    connection.method(Connection.Method.POST).header("Origin", host).data(search.form)
                }
            }
            // Buffer within the request slot before publishing cookies or availability.
            val hasRemainingAttempts = search?.form == null && attempt < LinovelibRequestPolicy.maxAttempts - 1
            val attemptResponse = withContext(Dispatchers.IO) {
                val received = connection.execute()
                val cooldown: Long?
                val response = try {
                    received.readFully()
                } finally {
                    // Apply a received cooldown before cancellation or a body error can discard the response.
                    val status = received.statusCode()
                    val retryAfter = received.header("Retry-After")
                    cooldown = if (hasRemainingAttempts || status == 429) {
                        LinovelibRequestPolicy.retryDelayMillis(status, retryAfter, attempt)
                    } else {
                        // A valid header still applies to other requests after the last attempt.
                        LinovelibRequestPolicy.retryAfterDelayMillis(status, retryAfter)
                    }
                    cooldown?.let(requestCoordinator::scheduleCooldown)
                }
                AttemptResponse(response, if (hasRemainingAttempts) cooldown else null)
            }
            currentCoroutineContext().ensureActive()
            val response = attemptResponse.raw
            if (search == null) sessionCookies.putAll(response.cookies())
            // Publish while this request still owns the slot. A late outer callback
            // must not overwrite the result of a newer request or availability check.
            if (diagnostics.isSuccessfulHttpStatus(response.statusCode())) {
                offlineStateFlow.value = false
            } else if (availabilityCheck && attemptResponse.retryDelayMillis == null) {
                offlineStateFlow.value = true
            }
            attemptResponse
        } catch (throwable: Throwable) {
            throwable.rethrowIfCancellation()
            currentCoroutineContext().ensureActive()
            if (availabilityCheck && throwable is IOException && attempt == LinovelibRequestPolicy.maxAttempts - 1) {
                offlineStateFlow.value = true
            }
            throw throwable
        }
    }

    private data class AttemptResponse(val raw: Connection.Response, val retryDelayMillis: Long?)

    private fun elapsedMilliseconds(startedAt: Long): Long =
        (System.nanoTime() - startedAt) / 1_000_000

    private companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125 Mobile Safari/537.36"
        const val ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,en;q=0.7"
    }
}
