package io.nightfish.lightnovelreader.plugin.linovelib.source

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

internal object LinovelibRequestPolicy {
    const val maxAttempts = 4
    const val minimumRequestIntervalMillis = 1_200L
    private const val MILLIS_PER_SECOND = 1_000L
    private const val RFC_850_DATE = "EEEE, dd-MMM-yy HH:mm:ss 'GMT'"
    private val httpDateFormats = listOf(
        "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
        RFC_850_DATE,
        "EEE MMM d HH:mm:ss yyyy"
    )
    private val gmt = TimeZone.getTimeZone("GMT")

    fun requestDelayMillis(
        lastRequestStartedAtMillis: Long,
        nowMillis: Long,
        minimumIntervalMillis: Long = minimumRequestIntervalMillis
    ): Long = (lastRequestStartedAtMillis + minimumIntervalMillis - nowMillis).coerceAtLeast(0L)

    fun retryDelayMillis(statusCode: Int, retryAfter: String?, attempt: Int): Long? {
        return retryAfterDelayMillis(statusCode, retryAfter) ?: when {
            statusCode == 429 -> progressiveDelay(3_000L, attempt)
            statusCode == 408 || statusCode == 425 || statusCode in 500..599 ->
                progressiveDelay(1_000L, attempt)
            else -> null
        }
    }

    fun retryAfterDelayMillis(
        statusCode: Int,
        retryAfter: String?,
        nowMillis: Long = System.currentTimeMillis()
    ): Long? {
        if (statusCode != 429 && statusCode != 503) return null
        val value = retryAfter?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.all { it in '0'..'9' }) {
            val seconds = value.toLongOrNull() ?: Long.MAX_VALUE
            return if (seconds > Long.MAX_VALUE / MILLIS_PER_SECOND) Long.MAX_VALUE else seconds * MILLIS_PER_SECOND
        }

        for (format in httpDateFormats) {
            val parser = SimpleDateFormat(format, Locale.US).apply {
                timeZone = gmt
                isLenient = false
                if (format == RFC_850_DATE) {
                    // Interpret a two-digit year within 50 years on either side of today.
                    set2DigitYearStart(Calendar.getInstance(gmt, Locale.US).apply {
                        timeInMillis = nowMillis
                        add(Calendar.YEAR, -50)
                    }.time)
                }
            }
            val position = ParsePosition(0)
            val retryAt = parser.parse(value, position) ?: continue
            if (position.index == value.length) return (retryAt.time - nowMillis).coerceAtLeast(0L)
        }
        return null
    }

    fun networkRetryDelayMillis(attempt: Int): Long = progressiveDelay(1_000L, attempt)

    private fun progressiveDelay(baseMillis: Long, attempt: Int): Long =
        baseMillis * (1L shl attempt)
}
