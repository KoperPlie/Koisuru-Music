package com.ai.assistance.koisuru.musicdemo.data

import com.ai.assistance.koisuru.musicdemo.*

/** Provider-neutral contract consumed by the player and library screens. */
interface MusicRepository {
    val hasSession: Boolean
    val searchPageSize: Int get() = 30
    fun saveCredential(value: String)
    fun clearSession()
    suspend fun account(): Account
    suspend fun recommended(): List<Playlist>
    suspend fun dailyPlaylists(): List<Playlist>
    suspend fun dailyTracks(): List<Track>
    suspend fun likedIds(userId: Long): Set<Long>
    suspend fun setLiked(trackId: Long, liked: Boolean)
    suspend fun addTrack(playlistId: Long, trackId: Long)
    suspend fun removeTrack(playlistId: Long, trackId: Long)
    suspend fun createPlaylist(name: String, isPrivate: Boolean = false): Playlist
    suspend fun renamePlaylist(playlistId: Long, name: String)
    suspend fun deletePlaylist(playlistId: Long)
    suspend fun setPlaylistSubscribed(playlistId: Long, subscribed: Boolean)
    suspend fun playlists(userId: Long): List<Playlist>
    suspend fun playlistTracks(id: Long): List<Track>
    suspend fun resolveArtwork(track: Track): Track
    suspend fun listeningRecords(userId: Long, ranking: Boolean): List<ListeningRecord>
    suspend fun suggestions(query: String): SearchSuggestions
    suspend fun search(query: String, offset: Int = 0): List<Track>
    suspend fun searchArtists(query: String, offset: Int = 0): List<MusicArtist>
    suspend fun searchAlbums(query: String, offset: Int = 0): List<MusicAlbum>
    suspend fun artistDetails(artist: MusicArtist): CatalogDetails
    suspend fun albumDetails(album: MusicAlbum): CatalogDetails
    suspend fun restoreTrack(track: Track) {}
    /** Optional: report a successful playback start to the provider's account history. */
    suspend fun reportPlayed(trackId: Long) {}
    suspend fun stream(id: Long, quality: Quality): Stream
    suspend fun supportedQualities(id: Long): List<Quality>
    suspend fun lyrics(id: Long): List<LyricLine>
}
