package io.nightfish.lightnovelreader.plugin.linovelib.source

internal object LinovelibDataSourceConfiguration {
    const val cacheEntriesPerType = 256
    const val cacheTimeoutMillis = 21_600_000
    const val exploreTabCacheMillis = 5 * 60_000L
    val recommendationTitles = listOf("勇者新推", "新书抢鲜", "人气完本")
}
