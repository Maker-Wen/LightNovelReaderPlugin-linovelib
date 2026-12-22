package io.nightfish.lightnovelreader.plugin.linovelib

import android.content.Context
import android.util.Log
import io.nightfish.lightnovelreader.api.book.LocalBookDataSourceApi
import io.nightfish.lightnovelreader.api.plugin.LightNovelReaderPlugin
import io.nightfish.lightnovelreader.api.plugin.Plugin
import io.nightfish.lightnovelreader.api.userdata.UserDataRepositoryApi
import io.nightfish.lightnovelreader.api.web.WebDataSourceItem
import io.nightfish.lightnovelreader.plugin.linovelib.source.LinovelibWebDataSource
import io.nightfish.lightnovelreader.plugin.linovelib.source.LinovelibHostDataSource
import io.nightfish.lightnovelreader.plugin.linovelib.source.LinovelibMetadataStore
import io.nightfish.lightnovelreader.api.web.WebBookDataSourceManagerApi
import io.nightfish.lightnovelreader.plugin.linovelib.migration.LinovelibMigrationController

@Suppress("unused")
@Plugin(
    version = BuildConfig.VERSION_CODE,
    name = "Linovelib",
    versionName = BuildConfig.VERSION_NAME,
    author = "LightNovelReader contributor",
    description = "Linovelib 简体站数据源",
    updateUrl = "",
    apiVersion = 3
)
class LinovelibPlugin(
    context: Context,
    localBooks: LocalBookDataSourceApi,
    userData: UserDataRepositoryApi,
    private val sourceManager: WebBookDataSourceManagerApi,
) : LightNovelReaderPlugin {
    private val source = LinovelibWebDataSource(context, LinovelibMetadataStore(localBooks::getBookInformation))
    private val hostSource = LinovelibHostDataSource.wrap(source, source::openRelatedPage)
    private val migration = LinovelibMigrationController(context, userData)

    override fun onLoad() {
        Log.i("LinovelibPlugin", "Linovelib plugin loaded")
        source.reenabledSource = null
        source.searchDialog.onLoad()
        sourceManager.registerWebDataSource(hostSource, WebDataSourceItem(source.id, "Linovelib", "linovelib.com"))
        migration.onLoad()
    }

    override fun onUnload() {
        source.reenabledSource = { sourceManager.getWebDataSource().takeUnless { it === hostSource } }
        source.searchDialog.onUnload()
        migration.onUnload()
        sourceManager.unregisterWebDataSource(source.id)
    }

}
