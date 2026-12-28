package com.ai.assistance.koisuru.musicdemo

import org.json.JSONObject

/** Explicit field names are shared with the independently built music app and survive R8. */
internal object MusicInvitationJsonCodec {
    fun encode(invitation: MusicInvitation): JSONObject = invitation.validated().let {
        JSONObject()
            .put("version", 1)
            .put("id", it.id)
            .put("platform", it.platform)
            .put("trackId", it.trackId)
            .put("sourceId", it.sourceId)
            .put("sourceAudioId", it.sourceAudioId)
            .put("title", it.title)
            .put("artists", it.artists)
            .put("album", it.album)
            .put("coverUrl", it.coverUrl)
            .put("durationMs", it.durationMs)
            .put("companionId", it.companionId)
            .put("companionName", it.companionName)
    }

    fun decode(payload: String): MusicInvitation {
        require(payload.length <= 32_768) { "邀请内容过长" }
        return decode(JSONObject(payload))
    }

    fun decode(json: JSONObject): MusicInvitation {
        require(json.getInt("version") == 1) { "请更新音乐应用后重试" }
        return MusicInvitation(
            id = json.getString("id"),
            platform = json.getString("platform"),
            trackId = json.getLong("trackId"),
            sourceId = json.optString("sourceId"),
            sourceAudioId = json.optString("sourceAudioId"),
            title = json.getString("title"),
            artists = json.optString("artists"),
            album = json.optString("album"),
            coverUrl = json.optString("coverUrl"),
            durationMs = json.optLong("durationMs"),
            companionId = json.optString("companionId"),
            companionName = json.optString("companionName"),
        ).validated()
    }
}
