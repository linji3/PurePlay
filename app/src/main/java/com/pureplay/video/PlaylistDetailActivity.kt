package com.pureplay.video

import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.pureplay.video.databinding.ActivityPlaylistDetailBinding
import java.io.File

class PlaylistDetailActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PLAYLIST_ID = "extra_playlist_id"
    }

    private sealed class PlaylistRow {
        data class FolderHeader(val folderName: String, val count: Int, val firstIndex: Int) : PlaylistRow()
        data class TrackItem(val track: AudioTrack, val playIndex: Int) : PlaylistRow()
    }

    private lateinit var binding: ActivityPlaylistDetailBinding
    private var playlistId: String = ""
    private val tracks = mutableListOf<AudioTrack>()
    private val rows = mutableListOf<PlaylistRow>()
    private lateinit var adapter: TrackAdapter

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri == null) return@registerForActivityResult
        Toast.makeText(this, R.string.scanning_folder, Toast.LENGTH_SHORT).show()
        Thread {
            val scanned = FolderAudioScanner.scanAudioFiles(this, treeUri) {
                isDestroyed || isFinishing
            }
            if (isDestroyed || isFinishing) return@Thread
            val addedCount = PlaylistRepository.addTracks(this, playlistId, scanned)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                reloadPlaylist()
                val msg = when {
                    scanned.isEmpty() -> getString(R.string.folder_no_audio)
                    addedCount == 0 -> getString(R.string.folder_all_in_playlist)
                    else -> getString(R.string.folder_scan_result_added, addedCount)
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private val pickAudioFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        val picked = mutableListOf<AudioTrack>()
        for (uri in uris) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            val displayName = FormatUtils.resolveDisplayName(this, uri)
            val title = displayName.substringBeforeLast('.').ifEmpty { displayName }
            picked.add(AudioTrack(uri = uri.toString(), title = title, displayName = displayName))
        }
        Thread {
            val addedCount = PlaylistRepository.addTracks(this, playlistId, picked)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                reloadPlaylist()
                Toast.makeText(
                    this,
                    getString(R.string.added_songs, addedCount),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlaylistDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        playlistId = intent.getStringExtra(EXTRA_PLAYLIST_ID) ?: run {
            finish()
            return
        }

        binding.btnBack.setOnClickListener { finish() }

        adapter = TrackAdapter(
            rows = rows,
            onPlay = { index ->
                AudioPlaybackHelper.playTracks(this, tracks, index) {
                    if (!isDestroyed && !isFinishing) {
                        startActivity(Intent(this, AudioPlayerActivity::class.java))
                    }
                }
            },
            onRemove = { track ->
                PlaylistRepository.removeTrack(this, playlistId, track.uri)
                reloadPlaylist()
                Snackbar.make(
                    binding.root,
                    getString(R.string.removed_track, track.title),
                    Snackbar.LENGTH_LONG
                ).setAction(R.string.undo) {
                    PlaylistRepository.addTrack(this, playlistId, track)
                    reloadPlaylist()
                }.show()
            }
        )
        binding.recyclerTracks.layoutManager = LinearLayoutManager(this)
        binding.recyclerTracks.adapter = adapter

        binding.btnPlayAll.setOnClickListener {
            if (tracks.isEmpty()) {
                Toast.makeText(this, R.string.playlist_empty_toast, Toast.LENGTH_SHORT).show()
            } else {
                AudioPlaybackHelper.playTracks(this, tracks, 0) {
                    if (!isDestroyed && !isFinishing) {
                        startActivity(Intent(this, AudioPlayerActivity::class.java))
                    }
                }
            }
        }

        binding.btnAddFromFiles.setOnClickListener {
            showAddSourceMenu()
        }

        reloadPlaylist()
    }

    private fun showAddSourceMenu() {
        val options = arrayOf(
            getString(R.string.add_source_folder),
            getString(R.string.add_source_local),
            getString(R.string.add_source_files)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.add_source_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pickFolderLauncher.launch(null)
                    1 -> pickFromMediaStore()
                    else -> pickAudioFilesLauncher.launch(arrayOf("audio/*"))
                }
            }
            .show()
    }

    private fun pickFromMediaStore() {
        Thread {
            val localTracks = mutableListOf<AudioTrack>()
            val isQ = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            val projection = mutableListOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.ALBUM_ID
            )
            if (isQ) {
                projection.add(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                projection.add(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                projection.add(MediaStore.Audio.Media.DATA)
            }
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
            try {
                contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection.toTypedArray(),
                    selection,
                    null,
                    "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val nameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                    val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                    val bucketCol = if (isQ) {
                        cursor.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                    } else -1
                    val relativeCol = if (isQ) {
                        cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                    } else -1
                    val dataCol = if (!isQ) {
                        cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                    } else -1
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val title = cursor.getString(titleCol) ?: getString(R.string.unknown_song)
                        val artist = cursor.getString(artistCol) ?: ""
                        val dur = cursor.getLong(durCol)
                        val displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "" else ""
                        val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                        val relativePath = if (relativeCol >= 0) {
                            cursor.getString(relativeCol).orEmpty().trimEnd('/')
                        } else null
                        val folderName = when {
                            bucketCol >= 0 -> cursor.getString(bucketCol).orEmpty()
                            !dataPath.isNullOrEmpty() -> File(dataPath).parentFile?.name.orEmpty()
                            !relativePath.isNullOrEmpty() -> relativePath.substringAfterLast('/')
                            else -> ""
                        }
                        val folderKey = when {
                            !relativePath.isNullOrEmpty() -> relativePath
                            !dataPath.isNullOrEmpty() -> File(dataPath).parent.orEmpty()
                            else -> folderName
                        }
                        val albumId = if (albumCol >= 0) cursor.getLong(albumCol) else -1L
                        val albumArtUri = if (albumId > 0) {
                            ContentUris.withAppendedId(
                                Uri.parse("content://media/external/audio/albumart"),
                                albumId
                            ).toString()
                        } else ""
                        val uri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            id
                        )
                        localTracks.add(
                            AudioTrack(
                                uri = uri.toString(),
                                title = title,
                                artist = artist,
                                durationMs = dur,
                                folderName = folderName,
                                displayName = displayName,
                                folderKey = folderKey,
                                albumArtUri = albumArtUri
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }

            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (localTracks.isEmpty()) {
                    Toast.makeText(this, R.string.scan_no_local_music, Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val labels = localTracks.map {
                    if (it.artist.isNotEmpty() && it.artist != "<unknown>") {
                        "${it.title} - ${it.artist}"
                    } else {
                        it.title
                    }
                }.toTypedArray()
                val checked = BooleanArray(localTracks.size)
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.pick_songs_title)
                    .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                        checked[which] = isChecked
                    }
                    .setPositiveButton(R.string.add) { _, _ ->
                        val selected = localTracks.filterIndexed { i, _ -> checked[i] }
                        if (selected.isNotEmpty()) {
                            Thread {
                                val count = PlaylistRepository.addTracks(this, playlistId, selected)
                                runOnUiThread {
                                    if (!isDestroyed && !isFinishing) {
                                        reloadPlaylist()
                                        Toast.makeText(
                                            this,
                                            getString(R.string.added_songs, count),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            }.start()
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }.start()
    }

    private fun reloadPlaylist() {
        val playlist = PlaylistRepository.getPlaylist(this, playlistId) ?: run {
            finish()
            return
        }
        binding.tvPlaylistName.text = playlist.name
        binding.tvTrackCount.text = getString(R.string.song_count, playlist.tracks.size)

        tracks.clear()
        rows.clear()

        val ungrouped = getString(R.string.ungrouped_tracks)
        val grouped = linkedMapOf<String, MutableList<AudioTrack>>()
        for (t in playlist.tracks) {
            val key = t.folderKey.ifEmpty { t.folderName.ifEmpty { ungrouped } }
            grouped.getOrPut(key) { mutableListOf() }.add(t)
        }

        for ((_, groupTracks) in grouped) {
            val firstIdx = tracks.size
            val headerName = groupTracks.firstOrNull()?.folderName?.ifEmpty { ungrouped } ?: ungrouped
            rows.add(PlaylistRow.FolderHeader(headerName, groupTracks.size, firstIdx))
            for (t in groupTracks) {
                rows.add(PlaylistRow.TrackItem(t, tracks.size))
                tracks.add(t)
            }
        }

        adapter.notifyDataSetChanged()
        binding.tvEmpty.visibility = if (tracks.isEmpty()) View.VISIBLE else View.GONE
    }

    private class TrackAdapter(
        private val rows: MutableList<PlaylistRow>,
        private val onPlay: (Int) -> Unit,
        private val onRemove: (AudioTrack) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        companion object {
            private const val TYPE_HEADER = 0
            private const val TYPE_TRACK = 1
        }

        class HeaderVH(view: View) : RecyclerView.ViewHolder(view) {
            val tvFolderName: TextView = view.findViewById(R.id.tvFolderName)
            val tvFolderCount: TextView = view.findViewById(R.id.tvFolderCount)
        }

        class TrackVH(view: View) : RecyclerView.ViewHolder(view) {
            val tvTitle: TextView = view.findViewById(R.id.tvTitle)
            val tvMeta: TextView = view.findViewById(R.id.tvMeta)
            val btnAction: ImageButton = view.findViewById(R.id.btnAction)
        }

        override fun getItemViewType(position: Int): Int {
            return when (rows[position]) {
                is PlaylistRow.FolderHeader -> TYPE_HEADER
                is PlaylistRow.TrackItem -> TYPE_TRACK
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_HEADER) {
                HeaderVH(inflater.inflate(R.layout.item_folder_header, parent, false))
            } else {
                TrackVH(inflater.inflate(R.layout.item_audio, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is PlaylistRow.FolderHeader -> {
                    val h = holder as HeaderVH
                    h.tvFolderName.text = row.folderName
                    h.tvFolderCount.text = h.itemView.context.getString(R.string.song_count, row.count)
                    h.itemView.setOnClickListener { onPlay(row.firstIndex) }
                }
                is PlaylistRow.TrackItem -> {
                    val h = holder as TrackVH
                    val item = row.track
                    val context = h.itemView.context
                    h.tvTitle.text = item.title
                    val artist = if (item.artist.isNotEmpty() && item.artist != "<unknown>") {
                        item.artist
                    } else {
                        context.getString(R.string.local_audio)
                    }
                    val dur = if (item.durationMs > 0) {
                        "  ·  ${FormatUtils.formatDuration(item.durationMs)}"
                    } else ""
                    h.tvMeta.text = "$artist$dur"
                    h.btnAction.setImageResource(R.drawable.ic_delete)
                    h.btnAction.contentDescription = context.getString(R.string.remove_from_playlist)
                    h.itemView.setOnClickListener { onPlay(row.playIndex) }
                    h.btnAction.setOnClickListener { onRemove(item) }
                }
            }
        }

        override fun getItemCount(): Int = rows.size
    }
}
