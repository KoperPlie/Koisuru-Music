package com.ai.assistance.koisuru.musicdemo.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.ai.assistance.koisuru.musicdemo.Track
import com.ai.assistance.koisuru.musicdemo.ListeningRecord
import org.json.JSONArray

/** One row per track and local profile. A replacement gets a fresh sequence even if the wall clock changes. */
internal class ListeningStore(context: Context) : SQLiteOpenHelper(context, "listening.db", null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE listening (
                seq INTEGER PRIMARY KEY AUTOINCREMENT,
                owner INTEGER NOT NULL, song INTEGER NOT NULL, title TEXT NOT NULL,
                artists TEXT NOT NULL, album TEXT NOT NULL, cover TEXT NOT NULL,
                duration INTEGER NOT NULL, plays INTEGER NOT NULL, recent INTEGER NOT NULL,
                artist_ids TEXT NOT NULL DEFAULT '[]',
                source_id TEXT NOT NULL DEFAULT '', album_id TEXT NOT NULL DEFAULT '',
                source_audio_id TEXT NOT NULL DEFAULT '',
                UNIQUE(owner, song)
            )"""
        )
        db.execSQL("CREATE INDEX recent_songs ON listening(owner, recent, seq DESC)")
        db.execSQL("CREATE INDEX frequent_songs ON listening(owner, plays DESC, seq DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE listening ADD COLUMN artist_ids TEXT NOT NULL DEFAULT '[]'")
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE listening ADD COLUMN source_id TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE listening ADD COLUMN album_id TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE listening ADD COLUMN source_audio_id TEXT NOT NULL DEFAULT ''")
        }
    }

    fun record(owner: Long, track: Track) {
        // INSERT OR REPLACE is available on Android 8, including devices without SQLite UPSERT.
        writableDatabase.execSQL(
            """INSERT OR REPLACE INTO listening(owner,song,title,artists,album,cover,duration,plays,recent,artist_ids,source_id,album_id,source_audio_id)
               VALUES(?,?,?,?,?,?,?,1+COALESCE((SELECT plays FROM listening WHERE owner=? AND song=?),0),1,?,?,?,?)""",
            arrayOf<Any>(owner, track.id, track.title, track.artists, track.album, track.coverUrl, track.durationMs,
                owner, track.id, JSONArray(track.artistIds).toString(), track.sourceId, track.albumId, track.sourceAudioId),
        )
    }

    fun loadFrequent(owner: Long): List<ListeningRecord> = readableDatabase.rawQuery(
        """SELECT song,title,artists,album,cover,duration,artist_ids,source_id,album_id,source_audio_id,plays FROM listening
            WHERE owner=? AND plays>0 ORDER BY plays DESC, seq DESC LIMIT 100""",
        arrayOf(owner.toString()),
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val artistIds = runCatching { JSONArray(cursor.getString(6)).let { ids ->
                    buildList { for (index in 0 until ids.length()) add(ids.optString(index)) }
                } }.getOrDefault(emptyList())
                val track = Track(cursor.getLong(0), cursor.getString(1), cursor.getString(2),
                    cursor.getString(3), cursor.getString(4), cursor.getLong(5), artistIds = artistIds,
                    sourceId = cursor.getString(7), albumId = cursor.getString(8), sourceAudioId = cursor.getString(9))
                add(ListeningRecord(track, cursor.getInt(10)))
            }
        }
    }

    fun clearRecent(owner: Long) {
        writableDatabase.execSQL("UPDATE listening SET recent=0 WHERE owner=? AND recent=1", arrayOf(owner))
    }

    fun load(owner: Long): List<Track> = readableDatabase.rawQuery(
        """SELECT song,title,artists,album,cover,duration,artist_ids,source_id,album_id,source_audio_id FROM listening
            WHERE owner=? AND recent=1 ORDER BY seq DESC LIMIT 100""",
        arrayOf(owner.toString()),
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val artistIds = runCatching { JSONArray(cursor.getString(6)).let { ids ->
                    buildList { for (index in 0 until ids.length()) add(ids.optString(index)) }
                } }.getOrDefault(emptyList())
                add(Track(cursor.getLong(0), cursor.getString(1), cursor.getString(2),
                    cursor.getString(3), cursor.getString(4), cursor.getLong(5), artistIds = artistIds,
                    sourceId = cursor.getString(7), albumId = cursor.getString(8), sourceAudioId = cursor.getString(9)))
            }
        }
    }
}
