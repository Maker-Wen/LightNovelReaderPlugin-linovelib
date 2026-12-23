package io.nightfish.lightnovelreader.plugin.linovelib.source

import com.sun.net.httpserver.HttpExchange
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicLong

class LinovelibSearchVerificationTest {
    @Test
    fun verificationPostsTheUsersAnswerAndReturnsTheOriginalSearchResult() = runBlocking {
        val submissions = mutableListOf<Map<String, String>>()
        LinovelibHttpTestSite { exchange ->
            when {
                exchange.requestURI.path == "/checkcode.php" -> {
                    exchange.responseHeaders.add("Set-Cookie", "imageSession=one; Path=/; HttpOnly")
                    exchange.respond(200, "image-one", "Image/PNG")
                }
                exchange.requestMethod == "POST" -> {
                    submissions += exchange.postFields()
                    exchange.respond(200, searchPage(listOf("123")))
                }
                else -> exchange.challenge()
            }
        }.use { site ->
            val client = site.client(prompt = { image, retry ->
                assertEquals("image-one", image.decodeToString())
                assertFalse(retry)
                SearchAnswer.Submit("a1B9")
            })
            val url = LinovelibUrls.search(site.host, "川原 礫&+")
            val response = client.loadSearchPage(url)

            assertEquals(searchPage(listOf("123")), response.html)
            val page = requireNotNull(response.listPage(LinovelibHtmlParser(site.host)))
            assertEquals("123", page.books.single().id)
            assertSame(page, response.listPage(LinovelibHtmlParser(site.host)))
            assertEquals(url, response.finalUrl)
            assertEquals(listOf("/search.html", "/checkcode.php", "/search.html"), site.requests.map { it.path })
            assertEquals("challenge=first", site.requests[1].query)
            assertEquals(url, site.requests[1].headers["referer"])
            assertEquals(site.requests.first().query, site.requests.last().query)
            assertEquals(mapOf(COOKIE to "pending"), site.requests[1].cookies)
            assertEquals(mapOf(COOKIE to "pending", "imageSession" to "one"), site.requests.last().cookies)
            assertEquals(listOf(mapOf(
                "searchkey" to "川原 礫&+", "searchtype" to "all",
                "search_challenge" to "first", "search_code" to "a1B9"
            )), submissions)
        }
    }

    @Test
    fun redirectSharesOnlyTheVerifiedCookieAndOnlyTheServerCanRenewIt() = runBlocking {
        var now = 10_000L
        var prompts = 0
        LinovelibHttpTestSite { exchange ->
            when {
                exchange.requestURI.path == "/checkcode.php" -> exchange.respond(200, "picture", "image/png")
                exchange.requestMethod == "POST" -> {
                    exchange.responseHeaders.add("Set-Cookie", "$COOKIE=verified; Max-Age=10; Path=/; HttpOnly")
                    exchange.responseHeaders.add("Set-Cookie", "temporary=one; Path=/")
                    exchange.responseHeaders.add("Location", "/search/Book_1.html")
                    exchange.respond(303)
                }
                exchange.requestHeaders.getFirst("Cookie").orEmpty().contains("$COOKIE=verified") -> {
                    if (exchange.requestURI.path == "/search/Book_2.html") {
                        exchange.responseHeaders.add("Set-Cookie", "$COOKIE=verified; Max-Age=60; Path=/")
                    }
                    exchange.respond(200, searchPage(listOf("42")))
                }
                else -> exchange.challenge()
            }
        }.use { site ->
            val client = site.client(prompt = { _, _ ->
                prompts++
                SearchAnswer.Submit("Z234")
            }, nowMillis = { now })
            val result = client.loadSearchPage(LinovelibUrls.search(site.host, "Book"))
            assertEquals("${site.host}/search/Book_1.html", result.finalUrl)
            assertEquals(searchPage(listOf("42")), result.html)
            now += 5_000
            client.loadSearchPage("${site.host}/search/Book_2.html")
            assertEquals(mapOf(COOKIE to "verified"), site.requests.last().cookies)
            now += 59_999
            client.loadSearchPage(LinovelibUrls.search(site.host, "Other"))
            assertEquals(1, prompts)
            assertEquals(mapOf(COOKIE to "verified"), site.requests.last().cookies)
            val beforeExpiry = site.requests.size
            now++
            client.loadSearchPage(LinovelibUrls.search(site.host, "Again"))
            assertTrue(site.requests[beforeExpiry].cookies.isEmpty())
            assertEquals(2, prompts)
        }
    }

    @Test
    fun refreshFetchesAnotherPictureAndRejectedInputUsesTheNewForm() = runBlocking {
        val prompted = mutableListOf<Pair<String, Boolean>>()
        val submitted = mutableListOf<Map<String, String>>()
        LinovelibHttpTestSite { exchange ->
            when {
                exchange.requestURI.path == "/checkcode.php" ->
                    exchange.respond(200, exchange.requestURI.query.substringBefore('&'), "image/png")
                exchange.requestMethod == "POST" -> {
                    submitted += exchange.postFields()
                    if (submitted.size == 1) exchange.challenge("next")
                    else exchange.respond(200, searchPage(listOf("7")))
                }
                else -> exchange.challenge()
            }
        }.use { site ->
            val client = site.client(prompt = { image, retry ->
                prompted += image.decodeToString() to retry
                when (prompted.size) {
                    1 -> SearchAnswer.Refresh
                    2 -> SearchAnswer.Submit("1111")
                    3 -> SearchAnswer.Submit("2222")
                    else -> error("Unexpected prompt")
                }
            })
            val page = client.loadSearchPage(LinovelibUrls.search(site.host, "Book"))
            assertEquals(searchPage(listOf("7")), page.html)
            assertEquals(listOf("challenge=first" to false, "challenge=first" to false, "challenge=next" to true), prompted)
            assertTrue(site.requests[2].query!!.startsWith("challenge=first&refresh="))
            assertEquals(listOf("first", "next"), submitted.map { it["search_challenge"] })
            assertEquals(listOf("1111", "2222"), submitted.map { it["search_code"] })
        }
    }

    @Test
    fun earlyRecheckKeepsTheNewCookieWhenTheOldOneExpiresDuringInput() = runBlocking {
        assertRecheckCookies(at = 1_790_000, replacement = "new")
    }

    @Test
    fun earlyRecheckWithoutAReplacementDropsTheRejectedCookie() = runBlocking {
        assertRecheckCookies(at = 60_000, replacement = null)
    }

    private suspend fun assertRecheckCookies(at: Long, replacement: String?) {
        var now = 0L
        LinovelibHttpTestSite { exchange ->
            when {
                exchange.requestURI.path == "/checkcode.php" -> exchange.respond(200, "image", "image/png")
                exchange.requestMethod == "POST" || exchange.requestURI.query == "searchkey=Next" ->
                    exchange.respond(200, searchPage(listOf("7")))
                exchange.requestURI.query == "searchkey=Recheck" -> exchange.challenge(cookie = replacement)
                else -> exchange.challenge()
            }
        }.use { site ->
            val client = site.client(prompt = { _, _ ->
                now += 15_000
                SearchAnswer.Submit("A111")
            }, nowMillis = { now })
            client.loadSearchPage(LinovelibUrls.search(site.host, "First"))
            now = at
            val before = site.requests.size
            client.loadSearchPage(LinovelibUrls.search(site.host, "Recheck"))
            client.loadSearchPage(LinovelibUrls.search(site.host, "Next"))
            val cookies = site.requests.drop(before).map { it.cookies[COOKIE] }
            assertEquals(listOf("pending", replacement, replacement, replacement), cookies)
        }
    }

    @Test
    fun aFailedRedirectCannotRestoreACookieDeletedByTheServer() = runBlocking {
        LinovelibHttpTestSite { exchange ->
            when {
                exchange.requestURI.path == "/checkcode.php" -> exchange.respond(200, "image", "image/png")
                exchange.requestMethod == "POST" || exchange.requestURI.query == "searchkey=Next" ->
                    exchange.respond(200, searchPage(listOf("7")))
                exchange.requestURI.query == "searchkey=Expired" -> {
                    exchange.responseHeaders.add("Set-Cookie", "$COOKIE=; Max-Age=0; Path=/")
                    exchange.responseHeaders.add("Location", "/missing")
                    exchange.respond(302)
                }
                exchange.requestURI.path == "/missing" -> exchange.respond(404)
                else -> exchange.challenge()
            }
        }.use { site ->
            val client = site.client(prompt = { _, _ -> SearchAnswer.Submit("A111") })
            client.loadSearchPage(LinovelibUrls.search(site.host, "First"))
            assertTrue(runCatching { client.loadSearchPage(LinovelibUrls.search(site.host, "Expired")) }.isFailure)
            client.loadSearchPage(LinovelibUrls.search(site.host, "Next"))
            assertTrue(site.requests.last().cookies.isEmpty())
        }
    }

    @Test
    fun cancellingAnEarlyRecheckDiscardsThePreviousVerification() = runBlocking {
        var prompts = 0
        LinovelibHttpTestSite { exchange ->
            when {
                exchange.requestURI.path == "/checkcode.php" -> exchange.respond(200, "image", "image/png")
                exchange.requestMethod == "POST" -> exchange.respond(200, searchPage(listOf("7")))
                else -> exchange.challenge()
            }
        }.use { site ->
            val client = site.client(prompt = { _, _ ->
                if (++prompts == 1) SearchAnswer.Submit("A111") else SearchAnswer.Cancel
            })
            client.loadSearchPage(LinovelibUrls.search(site.host, "A"))
            repeat(2) { index ->
                val before = site.requests.size
                val failure = runCatching { client.loadSearchPage(LinovelibUrls.search(site.host, "B")) }.exceptionOrNull()
                assertTrue(failure is SearchVerificationCancelled)
                assertEquals(index == 0, COOKIE in site.requests[before].cookies)
                assertEquals(before + 2, site.requests.size)
            }
        }
    }

    @Test
    fun concurrentKeywordsShareOneVerificationAndDoNotBlockOtherPages() = runBlocking {
        val shown = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var prompts = 0
        LinovelibHttpTestSite { exchange ->
            when {
                exchange.requestURI.path == "/normal" -> exchange.respond(200, "ordinary")
                exchange.requestURI.path == "/checkcode.php" -> exchange.respond(200, "picture", "image/png")
                exchange.requestMethod == "POST" -> exchange.respond(200, searchPage(listOf("1")))
                exchange.requestHeaders.getFirst("Cookie") == "$COOKIE=pending" ->
                    exchange.respond(200, searchPage(listOf("2")))
                else -> exchange.challenge()
            }
        }.use { site ->
            val client = site.client(prompt = { _, _ ->
                prompts++
                shown.complete(Unit)
                proceed.await()
                SearchAnswer.Submit("1234")
            })
            withTimeout(5_000) {
                val first = async { client.loadSearchPage(LinovelibUrls.search(site.host, "First")) }
                shown.await()
                val second = async { client.loadSearchPage(LinovelibUrls.search(site.host, "Second")) }
                assertEquals("ordinary", client.loadHtml("${site.host}/normal"))
                assertTrue(site.requests.last().cookies.isEmpty())
                proceed.complete(Unit)
                assertEquals(searchPage(listOf("1")), first.await().html)
                assertEquals(searchPage(listOf("2")), second.await().html)
            }
            assertEquals(1, prompts)
            assertEquals("searchkey=Second", site.requests.last().query)
        }
    }

    @Test
    fun captchaSubmissionsAreNeverReplayedAndCredentialsDoNotEnterDiagnostics() = runBlocking {
        for (status in listOf(429, 503, 307)) {
            val events = mutableListOf<String>()
            val diagnostics = LinovelibDiagnostics { _, _, text, failure ->
                events += text + failure?.stackTraceToString().orEmpty()
            }
            LinovelibHttpTestSite { exchange ->
                when {
                    exchange.requestURI.path == "/checkcode.php" -> exchange.respond(200, "image", "image/png")
                    exchange.requestMethod == "POST" -> {
                        exchange.responseHeaders.add("Location", "/again")
                        exchange.respond(status)
                    }
                    else -> exchange.challenge("not-for-logs")
                }
            }.use { site ->
                val client = site.client(diagnostics, prompt = { _, _ -> SearchAnswer.Submit("T8y6") })
                val result = runCatching { client.loadSearchPage(LinovelibUrls.search(site.host, "Book")) }
                assertTrue("POST $status", result.isFailure)
                assertEquals(3, site.requests.size)
                assertFalse(client.isOffLineFlow.value)
                assertTrue(events.none { "not-for-logs" in it || "T8y6" in it || COOKIE in it })
            }
        }
    }

    @Test
    fun verificationFollowsTheServerCookieLifetimeAndDeletion() = runBlocking {
        val lifetimes = mapOf(
            "Max-Age=-100" to 0L,
            "Max-Age=-1" to 0L,
            "Max-Age=0" to 0L,
            "Expires=Wed, 01 Jan 2020 00:00:00 GMT" to 0L,
            "Max-Age=9" to 9_000L,
            "Max-Age=3600" to 3_600_000L,
            "HttpOnly" to null,
            "Max-Age=${Long.MAX_VALUE}" to null
        )
        for ((attribute, lifetimeMillis) in lifetimes) {
            var now = 100_000L
            var asked = 0
            LinovelibHttpTestSite { exchange ->
                when {
                    exchange.requestURI.path == "/checkcode.php" -> exchange.respond(200, "image", "image/png")
                    exchange.requestMethod == "POST" -> {
                        exchange.responseHeaders.add("Set-Cookie", "$COOKIE=valid; $attribute; Path=/")
                        exchange.respond(200, searchPage(listOf("7")))
                    }
                    exchange.requestHeaders.getFirst("Cookie") == "$COOKIE=valid" ->
                        exchange.respond(200, searchPage(listOf("8")))
                    else -> exchange.challenge()
                }
            }.use { site ->
                val client = site.client(prompt = { _, _ ->
                    asked++
                    SearchAnswer.Submit("a234")
                }, nowMillis = { now })
                client.loadSearchPage(LinovelibUrls.search(site.host, "Verify"))
                if (lifetimeMillis != 0L) {
                    now += lifetimeMillis?.minus(1) ?: 86_400_000L
                    client.loadSearchPage(LinovelibUrls.search(site.host, "Before"))
                    assertEquals(attribute, "valid", site.requests.last().cookies[COOKIE])
                    if (lifetimeMillis == null) return@use
                    now++
                }
                val before = site.requests.size
                client.loadSearchPage(LinovelibUrls.search(site.host, "Again"))
                assertEquals(attribute, 2, asked)
                assertTrue(attribute, site.requests[before].cookies.isEmpty())
            }
        }
    }

    @Test
    fun aRetryAfterExpiryCannotCarryOrRenewVerification() = runBlocking {
        val now = AtomicLong(0)
        var retries = 0
        LinovelibHttpTestSite { exchange ->
            when {
                exchange.requestURI.path == "/checkcode.php" -> exchange.respond(200, "image", "image/png")
                exchange.requestMethod == "POST" -> exchange.respond(200, searchPage(listOf("7")))
                exchange.requestURI.query == "searchkey=Later" && retries++ == 0 -> {
                    now.set(1_800_000)
                    exchange.respond(503)
                }
                exchange.requestURI.query == "searchkey=Later" -> {
                    exchange.responseHeaders.add("Set-Cookie", "$COOKIE=unverified; Max-Age=60; Path=/")
                    exchange.respond(200, searchPage(listOf("8")))
                }
                else -> exchange.challenge()
            }
        }.use { site ->
            val client = site.client(prompt = { _, _ -> SearchAnswer.Submit("A234") }, nowMillis = now::get)
            client.loadSearchPage(LinovelibUrls.search(site.host, "First"))
            now.set(1_799_999)
            client.loadSearchPage(LinovelibUrls.search(site.host, "Later"))
            assertEquals(mapOf(COOKIE to "pending"), site.requests[3].cookies)
            assertTrue(site.requests.last().cookies.isEmpty())
            val next = site.requests.size
            client.loadSearchPage(LinovelibUrls.search(site.host, "Next"))
            assertTrue(site.requests[next].cookies.isEmpty())
        }
    }

    @Test
    fun aKeywordMatchingTheHiddenFieldNameIsStillAValidResult() = runBlocking {
        val page = "<title>search_challenge</title>" + searchPage(listOf("9"))
        LinovelibHttpTestSite { it.respond(200, page) }.use { site ->
            val client = site.client()
            assertEquals(page, client.loadSearchPage(LinovelibUrls.search(site.host, "search_challenge")).html)
            assertEquals(1, site.requests.size)
        }
    }

    @Test
    fun verificationCannotSendCookiesOrInputToAnotherOrigin() = runBlocking {
        LinovelibHttpTestSite { it.respond(200, "Other host") }.use { other ->
            for (entry in listOf("image", "action", "redirect", "page")) {
                LinovelibHttpTestSite { exchange ->
                    when (entry) {
                        "image" -> exchange.challenge(picture = "${other.host}/checkcode.php")
                        "action" -> exchange.challenge(action = "${other.host}/search.html")
                        else -> {
                            exchange.responseHeaders.add("Location", "${other.host}/novel/1.html")
                            exchange.respond(302)
                        }
                    }
                }.use { site ->
                    var prompted = false
                    val client = site.client(prompt = { _, _ -> prompted = true; SearchAnswer.Cancel })
                    val host = if (entry == "page") other.host else site.host
                    val failure = runCatching { client.loadSearchPage(LinovelibUrls.search(host, "Book")) }.exceptionOrNull()
                    assertTrue(entry, failure is IllegalArgumentException)
                    assertFalse(prompted)
                    assertTrue(other.requests.isEmpty())
                    assertFalse(client.isOffLineFlow.value)
                }
            }
        }
    }

    private fun HttpExchange.challenge(
        id: String = "first", action: String = "", picture: String = "/checkcode.php?challenge=$id",
        cookie: String? = "pending"
    ) {
        if (cookie != null) responseHeaders.add("Set-Cookie", "$COOKIE=$cookie; Max-Age=1800; Path=/; HttpOnly")
        respond(200, """
            <main><h1>搜索验证</h1><form method="post" action="$action">
              <input type="hidden" name="searchkey" value="川原 礫&amp;+">
              <input type="hidden" name="searchtype" value="all">
              <input type="hidden" name="search_challenge" value="$id">
              <input name="search_code" maxlength="4">
              <img id="search-captcha" src="$picture">
            </form></main>
        """.trimIndent())
    }

    private fun HttpExchange.postFields() = requestBody.bufferedReader().readText().split("&").associate {
        it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), "UTF-8")
    }

    private companion object {
        const val COOKIE = "jieqiSearchVerified_article"
    }
}
