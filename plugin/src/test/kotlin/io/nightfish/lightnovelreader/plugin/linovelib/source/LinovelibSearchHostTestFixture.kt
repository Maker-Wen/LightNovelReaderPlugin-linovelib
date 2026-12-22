package io.nightfish.lightnovelreader.plugin.linovelib.source

import android.content.ContextWrapper
import java.io.File

/** 只替换搜索和普通网页响应。首页推荐和在线检查仍使用真实网络。 */
internal fun testWebDataSource(
    metadata: LinovelibMetadataStore = LinovelibMetadataStore(),
    diagnostics: LinovelibDiagnostics = LinovelibDiagnostics { _, _, _, _ -> },
    htmlLoader: suspend (String) -> String = { error("Unexpected page: $it") },
    searchHtmlLoader: suspend (String) -> LinovelibHtmlResponse = { error("Unexpected search: $it") }
) = LinovelibWebDataSource(
    object : ContextWrapper(null) {
        override fun getFilesDir() = File("/data/local/tmp/linovelib-host-test-unused")
    },
    metadata,
    diagnostics,
    htmlLoader,
    searchHtmlLoader
)

internal fun searchPage(ids: List<String>, next: String? = null): String = """
    <ol class="book-ol">
      ${ids.joinToString("") { "<li class=\"book-li\"><a class=\"book-layout\" href=\"/novel/$it.html\"><h4 class=\"book-title\">Book $it</h4></a></li>" }}
    </ol>
    ${next?.let { "<div id=\"pagelink\"><a class=\"next\" href=\"$it\">下一页</a></div>" }.orEmpty()}
""".trimIndent()
