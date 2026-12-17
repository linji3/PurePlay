package com.pureplay.video

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class AudioTrack(
    val uri: String,
    val title: String,
    val artist: String = "",
    val durationMs: Long = 0L,
    val folderName: String = "",
    val folderUri: String = "",
    val displayName: String = "",
    val folderKey: String = "",
    val albumArtUri: String = ""
)

data class UserPlaylist(
    val id: String,
    val name: String,
    val tracks: MutableList<AudioTrack>
)

object PlaylistRepository {

    private const val PREFS_NAME = "pureplay_playlists"
    private const val KEY_DATA = "playlists_json"
    private const val FILE_NAME = "playlists.json"
    private const val CORRUPT_BACKUP_NAME = "playlists.json.corrupt"

    private val lock = Any()

    private fun dataFile(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    private fun readRaw(context: Context): String? {
        val file = dataFile(context)
        if (file.exists()) {
            return try {
                file.readText(Charsets.UTF_8)
            } catch (_: Exception) {
                null
            }
        }
        // Migrate legacy SharedPreferences storage once.
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val legacy = prefs.getString(KEY_DATA, null)
        if (!legacy.isNullOrEmpty()) {
            writeRaw(context, legacy)
            prefs.edit().remove(KEY_DATA).apply()
        }
        return legacy
    }

    private fun writeRaw(context: Context, raw: String) {
        val file = dataFile(context)
        val tmp = File(file.parentFile, "$FILE_NAME.tmp")
        try {
            tmp.writeText(raw, Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(raw, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
            try {
                tmp.delete()
            } catch (_: Exception) {
            }
        }
    }

    fun getAllPlaylists(context: Context): MutableList<UserPlaylist> = synchronized(lock) {
        val raw = readRaw(context) ?: return mutableListOf()
        val list = mutableListOf<UserPlaylist>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.getString("id")
                val name = obj.getString("name")
                val tracksArr = obj.optJSONArray("tracks") ?: JSONArray()
                val tracks = mutableListOf<AudioTrack>()
                for (j in 0 until tracksArr.length()) {
                    val t = tracksArr.getJSONObject(j)
                    tracks.add(
                        AudioTrack(
                            uri = t.getString("uri"),
                            title = t.getString("title"),
                            artist = t.optString("artist", ""),
                            durationMs = t.optLong("durationMs", 0L),
                            folderName = t.optString("folderName", ""),
                            folderUri = t.optString("folderUri", ""),
                            displayName = t.optString("displayName", ""),
                            folderKey = t.optString("folderKey", ""),
                            albumArtUri = t.optString("albumArtUri", "")
                        )
                    )
                }
                list.add(UserPlaylist(id, name, tracks))
            }
        } catch (_: Exception) {
            // Keep a backup of corrupted data instead of silently overwriting it later.
            try {
                val file = dataFile(context)
                if (file.exists()) {
                    file.copyTo(File(file.parentFile, CORRUPT_BACKUP_NAME), overwrite = true)
                }
            } catch (_: Exception) {
            }
            return mutableListOf()
        }
        return list
    }

    fun getPlaylist(context: Context, id: String): UserPlaylist? = synchronized(lock) {
        getAllPlaylists(context).firstOrNull { it.id == id }
    }

    fun createPlaylist(context: Context, name: String): UserPlaylist = synchronized(lock) {
        val all = getAllPlaylists(context)
        val playlist = UserPlaylist(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { context.getString(R.string.untitled_playlist) },
            tracks = mutableListOf()
        )
        all.add(0, playlist)
        saveAll(context, all)
        playlist
    }

    fun renamePlaylist(context: Context, id: String, newName: String) {
        synchronized(lock) {
            val trimmed = newName.trim()
            if (trimmed.isEmpty()) return
            val all = getAllPlaylists(context)
            val idx = all.indexOfFirst { it.id == id }
            if (idx >= 0) {
                all[idx] = all[idx].copy(name = trimmed)
                saveAll(context, all)
            }
        }
    }

    fun deletePlaylist(context: Context, id: String) {
        synchronized(lock) {
            val all = getAllPlaylists(context)
            if (all.removeAll { it.id == id }) {
                saveAll(context, all)
            }
        }
    }

    fun addTrack(context: Context, playlistId: String, track: AudioTrack): Boolean {
        return addTracks(context, playlistId, listOf(track)) > 0
    }

    fun addTracks(context: Context, playlistId: String, newTracks: List<AudioTrack>): Int {
        synchronized(lock) {
            if (newTracks.isEmpty()) return 0
            val all = getAllPlaylists(context)
            val playlist = all.firstOrNull { it.id == playlistId } ?: return 0
            val existingUris = playlist.tracks.map { it.uri }.toHashSet()
            var added = 0
            for (track in newTracks) {
                if (existingUris.add(track.uri)) {
                    playlist.tracks.add(track)
                    added++
                }
            }
            if (added > 0) {
                saveAll(context, all)
            }
            return added
        }
    }

    fun removeTrack(context: Context, playlistId: String, uri: String) {
        synchronized(lock) {
            val all = getAllPlaylists(context)
            val playlist = all.firstOrNull { it.id == playlistId } ?: return
            if (playlist.tracks.removeAll { it.uri == uri }) {
                saveAll(context, all)
            }
        }
    }

    private fun saveAll(context: Context, playlists: List<UserPlaylist>) {
        val arr = JSONArray()
        for (p in playlists) {
            val obj = JSONObject()
            obj.put("id", p.id)
            obj.put("name", p.name)
            val tracksArr = JSONArray()
            for (t in p.tracks) {
                val tObj = JSONObject()
                tObj.put("uri", t.uri)
                tObj.put("title", t.title)
                tObj.put("artist", t.artist)
                tObj.put("durationMs", t.durationMs)
                if (t.folderName.isNotEmpty()) tObj.put("folderName", t.folderName)
                if (t.folderUri.isNotEmpty()) tObj.put("folderUri", t.folderUri)
                if (t.displayName.isNotEmpty()) tObj.put("displayName", t.displayName)
                if (t.folderKey.isNotEmpty()) tObj.put("folderKey", t.folderKey)
                if (t.albumArtUri.isNotEmpty()) tObj.put("albumArtUri", t.albumArtUri)
                tracksArr.put(tObj)
            }
            obj.put("tracks", tracksArr)
            arr.put(obj)
        }
        writeRaw(context, arr.toString())
    }
}
