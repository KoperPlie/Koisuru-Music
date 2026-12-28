package com.ai.assistance.koisuru.musicdemo

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Exposes only bounded song search to the paired Koisuru host. */
class MusicCatalogProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun checkHost() {
        check(callingPackage == MusicCatalogContract.HOST_PACKAGE) { "音乐目录只允许 Koisuru 访问" }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        checkHost()
        check(method == MusicCatalogContract.SEARCH_CANDIDATES) { "音乐目录请求无效" }
        val query = arg.orEmpty().trim().take(400)
        check(query.isNotBlank()) { "搜索词不能为空" }
        val limit = extras?.getInt("limit", MusicCatalogContract.MAX_RESULTS)
            ?.coerceIn(1, MusicCatalogContract.MAX_RESULTS) ?: MusicCatalogContract.MAX_RESULTS
        val controller = MusicController.get(requireNotNull(context))
        val tracks = runBlocking(Dispatchers.IO) {
            controller.searchListeningCandidates(query, limit)
        }
        return Bundle().apply {
            putString("platform", controller.platform.name)
            putString("tracks", JSONArray(tracks.map { it.toCatalogJson(controller.platform) }).toString())
        }
    }

    private fun Track.toCatalogJson(platform: MusicPlatform): JSONObject = JSONObject()
        .put("key", MusicListeningPlayerPolicy.canonicalKey(this))
        .put("platform", platform.name)
        .put("trackId", id)
        .put("title", title)
        .put("artists", artists)
        .put("album", album)
        .put("sourceId", sourceId)
        .put("sourceAudioId", sourceAudioId)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        throw UnsupportedOperationException("音乐目录不支持 query")

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("音乐目录不支持 insert")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("音乐目录不支持 delete")
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("音乐目录不支持 update")
}
