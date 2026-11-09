package io.nightfish.lightnovelreader.plugin.linovelib.source

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinovelibRequestPolicyTest {
    @Test
    fun requestDelayKeepsMinimumInterval() {
        assertEquals(800L, LinovelibRequestPolicy.requestDelayMillis(1_000L, 1_400L))
        assertEquals(0L, LinovelibRequestPolicy.requestDelayMillis(1_000L, 2_200L))
    }

    @Test
    fun retryAfterSecondsTakePriorityForRateLimitAndServiceUnavailable() {
        for (status in listOf(429, 503)) {
            assertEquals(0L, LinovelibRequestPolicy.retryDelayMillis(status, "0", 0))
            assertEquals(7_000L, LinovelibRequestPolicy.retryDelayMillis(status, "7", 0))
            assertEquals(120_000L, LinovelibRequestPolicy.retryDelayMillis(status, "120", 0))
        }
    }

    @Test
    fun veryLargeRetryAfterSecondsDoNotOverflowToAShortDelay() {
        assertEquals(Long.MAX_VALUE, LinovelibRequestPolicy.retryDelayMillis(429, Long.MAX_VALUE.toString(), 0))
        assertEquals(Long.MAX_VALUE, LinovelibRequestPolicy.retryDelayMillis(503, "99999999999999999999", 0))
    }

    @Test
    fun retryAfterAcceptsHttpDatesIncludingLegacyFormats() {
        val now = Instant.parse("1994-11-06T08:47:37Z").toEpochMilli()
        val dates = listOf(
            "Sun, 06 Nov 1994 08:49:37 GMT",
            "Sunday, 06-Nov-94 08:49:37 GMT",
            "Sun Nov  6 08:49:37 1994"
        )
        for (date in dates) {
            assertEquals(120_000L, LinovelibRequestPolicy.retryAfterDelayMillis(429, date, now))
            assertEquals(0L, LinovelibRequestPolicy.retryAfterDelayMillis(503, date, now + 121_000L))
        }
    }

    @Test
    fun malformedRetryAfterUsesTheStatusFallback() {
        assertEquals(3_000L, LinovelibRequestPolicy.retryDelayMillis(429, "-1", 0))
        assertEquals(1_000L, LinovelibRequestPolicy.retryDelayMillis(503, "Sun, 31 Nov 1994 08:49:37 GMT", 0))
        assertEquals(1_000L, LinovelibRequestPolicy.retryDelayMillis(500, "120", 0))
    }

    @Test
    fun networkRetriesUseProgressiveDelays() {
        assertEquals(1_000L, LinovelibRequestPolicy.networkRetryDelayMillis(0))
        assertEquals(2_000L, LinovelibRequestPolicy.networkRetryDelayMillis(1))
        assertEquals(4_000L, LinovelibRequestPolicy.networkRetryDelayMillis(2))
    }

    @Test
    fun rateLimitUsesProgressiveDelayWithoutHeader() {
        assertEquals(3_000L, LinovelibRequestPolicy.retryDelayMillis(429, null, 0))
        assertEquals(6_000L, LinovelibRequestPolicy.retryDelayMillis(429, null, 1))
        assertEquals(12_000L, LinovelibRequestPolicy.retryDelayMillis(429, null, 2))
        assertEquals(24_000L, LinovelibRequestPolicy.retryDelayMillis(429, null, 3))
    }

    @Test
    fun transientServerErrorsCanRetryButClientErrorsCannot() {
        assertEquals(1_000L, LinovelibRequestPolicy.retryDelayMillis(503, null, 0))
        assertEquals(2_000L, LinovelibRequestPolicy.retryDelayMillis(503, null, 1))
        assertEquals(4_000L, LinovelibRequestPolicy.retryDelayMillis(503, null, 2))
        assertNull(LinovelibRequestPolicy.retryDelayMillis(404, null, 0))
    }
}
