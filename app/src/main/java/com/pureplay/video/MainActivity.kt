package com.pureplay.video

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.common.util.concurrent.ListenableFuture
import com.pureplay.video.databinding.ActivityMainBinding
import java.io.File

class MainActivity : AppCompatActivity() {

    private enum class Tab { VIDEO, AUDIO, PLAYLIST }

    private lateinit var binding: ActivityMainBinding
    private var currentTab = Tab.VIDEO

    private val videoList = mutableListOf<VideoItem>()
    private val audioList = mutableListOf<AudioTrack>()
    private val audioRows = mutableListOf<AudioRow>()
    private val playlistList = mutableListOf<UserPlaylist>()

    private var videoAdapter: VideoAdapter? = null
    private var audioAdapter: AudioAdapter? = null
    private var playlistAdapter: PlaylistAdapter? = null

    private var videosLoaded = false
    private var audiosLoaded = false
    private var playlistsLoaded = false
    private var videosDirty = true
    private var audiosDirty = true
    private var playlistsDirty = true
    private var videosLoading = false
    private var audiosLoading = false

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val mediaObserver = object : ContentObserver(uiHandler) {
        override fun onChange(selfChange: Boolean) {
            videosDirty = true
            audiosDirty = true
            if (isDestroyed || isFinishing) return
            when (currentTab) {
                Tab.VIDEO -> if (hasPermissionFor(Tab.VIDEO)) {
                    updatePermissionUi(Tab.VIDEO)
                    loadLocalVideos()
                }
                Tab.AUDIO -> if (hasPermissionFor(Tab.AUDIO)) {
                    updatePermissionUi(Tab.AUDIO)
                    loadLocalAudios()
                }
                Tab.PLAYLIST -> {}
            }
        }
    }

    data class VideoItem(
        val uri: Uri,
        val title: String,
        val durationMs: Long,
        val sizeBytes: Long
    )

    private sealed class AudioRow {
        data class FolderHeader(val folderName: String, val count: Int, val firstIndex: Int) : AudioRow()
        data class TrackItem(val track: AudioTrack, val playIndex: Int) : AudioRow()
    }

    private val createPlaylistFromFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri == null) return@registerForActivityResult
        Toast.makeText(this, R.string.scanning_folder, Toast.LENGTH_SHORT).show()
        Thread {
            val folderName = FolderAudioScanner.getTreeFolderName(this, treeUri)
            val scanned = FolderAudioScanner.scanAudioFiles(this, treeUri) {
                isDestroyed || isFinishing
            }
            if (isDestroyed || isFinishing) return@Thread
            if (scanned.isEmpty()) {
                runOnUiThread {
                    if (!isDestroyed && !isFinishing) {
                        Toast.makeText(this, R.string.folder_no_audio, Toast.LENGTH_SHORT).show()
                    }
                }
                return@Thread
            }
            val playlist = PlaylistRepository.createPlaylist(this, folderName)
            PlaylistRepository.addTracks(this, playlist.id, scanned)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                playlistsDirty = true
                if (currentTab == Tab.PLAYLIST) {
                    loadPlaylists()
                }
                Toast.makeText(
                    this,
                    getString(R.string.playlist_created, playlist.name, scanned.size),
                    Toast.LENGTH_SHORT
                ).show()
                startActivity(
                    Intent(this, PlaylistDetailActivity::class.java).apply {
                        putExtra(PlaylistDetailActivity.EXTRA_PLAYLIST_ID, playlist.id)
                    }
                )
            }
        }.start()
    }

    private val openVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistable(uri)
            openVideoPlayer(uri, FormatUtils.resolveDisplayName(this, uri))
        }
    }

    private val openAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistable(uri)
            val displayName = FormatUtils.resolveDisplayName(this, uri)
            val title = displayName.substringBeforeLast('.').ifEmpty { displayName }
            val track = AudioTrack(
                uri = uri.toString(),
                title = title,
                displayName = displayName
            )
            AudioPlaybackHelper.playTracks(this, listOf(track), 0) {
                startActivity(Intent(this, AudioPlayerActivity::class.java))
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        videosDirty = true
        audiosDirty = true
        refreshCurrentTabData()
        val grantedAny = result.values.any { it }
        if (!grantedAny && !isDestroyed) {
            val tab = currentTab
            if (tab != Tab.PLAYLIST && isPermissionPermanentlyDenied(tab)) {
                Toast.makeText(this, R.string.permission_denied_permanently, Toast.LENGTH_LONG).show()
            }
        }
    }

    private val miniPlayerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateMiniPlayer()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updateMiniPlayer()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            updateMiniPlayer()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.recyclerList.layoutManager = LinearLayoutManager(this)

        binding.tabVideo.setOnClickListener { switchTab(Tab.VIDEO) }
        binding.tabAudio.setOnClickListener { switchTab(Tab.AUDIO) }
        binding.tabPlaylist.setOnClickListener { switchTab(Tab.PLAYLIST) }

        binding.btnPrimaryAction.setOnClickListener {
            when (currentTab) {
                Tab.VIDEO -> openVideoLauncher.launch(arrayOf("video/*"))
                Tab.AUDIO -> openAudioLauncher.launch(arrayOf("audio/*"))
                Tab.PLAYLIST -> showCreatePlaylistOptions()
            }
        }

        binding.btnGrantPermission.setOnClickListener {
            handlePermissionButtonClick()
        }

        contentResolver.registerContentObserver(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            true,
            mediaObserver
        )
        contentResolver.registerContentObserver(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            true,
            mediaObserver
        )

        setupMiniPlayer()
        switchTab(Tab.VIDEO)
    }

    override fun onResume() {
        super.onResume()
        // Playlist details may have changed while away; video/audio caches stay valid
        // unless the ContentObserver marked them dirty.
        playlistsDirty = true
        refreshCurrentTabData()
        updateMiniPlayer()
    }

    private fun setupMiniPlayer() {
        binding.miniPlayerBar.setOnClickListener {
            startActivity(Intent(this, AudioPlayerActivity::class.java))
        }
        binding.btnMiniPrev.setOnClickListener {
            controller?.seekToPrevious()
        }
        binding.btnMiniPlayPause.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            if (c.isPlaying) c.pause() else c.play()
        }
        binding.btnMiniNext.setOnClickListener {
            controller?.seekToNextMediaItem()
        }

        val future = AudioPlaybackHelper.buildControllerFuture(this)
        controllerFuture = future
        future.addListener({
            try {
                val c = future.get()
                if (isDestroyed || isFinishing) return@addListener
                controller = c
                c.addListener(miniPlayerListener)
                updateMiniPlayer()
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun updateMiniPlayer() {
        val c = controller
        val item = c?.currentMediaItem
        if (c == null || item == null || c.mediaItemCount == 0) {
            binding.miniPlayerBar.visibility = View.GONE
            return
        }
        binding.miniPlayerBar.visibility = View.VISIBLE
        val title = item.mediaMetadata.title?.toString() ?: getString(R.string.now_playing_audio)
        val artist = item.mediaMetadata.artist?.toString().orEmpty()
        binding.tvMiniTitle.text = if (artist.isNotEmpty() && artist != getString(R.string.unknown_artist)) {
            "$title · $artist"
        } else {
            title
        }
        binding.btnMiniPlayPause.setImageResource(
            if (c.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        binding.btnMiniPlayPause.contentDescription = getString(
            if (c.isPlaying) R.string.pause else R.string.play
        )
    }

    private fun switchTab(tab: Tab) {
        currentTab = tab
        updateTabStyles()
        when (tab) {
            Tab.VIDEO -> {
                binding.tvSubtitle.setText(R.string.pick_video_hint)
                binding.btnPrimaryAction.setText(R.string.pick_video)
                binding.btnPrimaryAction.setIconResource(R.drawable.ic_folder)
                binding.tvSectionTitle.setText(R.string.local_videos)
            }
            Tab.AUDIO -> {
                binding.tvSubtitle.setText(R.string.pick_audio_hint)
                binding.btnPrimaryAction.setText(R.string.pick_audio)
                binding.btnPrimaryAction.setIconResource(R.drawable.ic_music)
                binding.tvSectionTitle.setText(R.string.local_audios)
            }
            Tab.PLAYLIST -> {
                binding.tvSubtitle.setText(R.string.pick_audio_hint)
                binding.btnPrimaryAction.setText(R.string.create_playlist)
                binding.btnPrimaryAction.setIconResource(R.drawable.ic_add)
                binding.tvSectionTitle.setText(R.string.my_playlists)
            }
        }
        refreshCurrentTabData()
    }

    private fun updateTabStyles() {
        val activeText = ContextCompat.getColor(this, R.color.text_primary)
        val inactiveText = ContextCompat.getColor(this, R.color.text_secondary)

        val tabs = listOf(
            binding.tabVideo to (currentTab == Tab.VIDEO),
            binding.tabAudio to (currentTab == Tab.AUDIO),
            binding.tabPlaylist to (currentTab == Tab.PLAYLIST)
        )
        for ((view, active) in tabs) {
            if (active) {
                view.setBackgroundResource(R.drawable.bg_tab_active)
            } else {
                view.setBackgroundColor(Color.TRANSPARENT)
            }
            view.setTextColor(if (active) activeText else inactiveText)
            view.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            view.isSelected = active
        }
    }

    private fun refreshCurrentTabData() {
        when (currentTab) {
            Tab.VIDEO -> {
                updatePermissionUi(Tab.VIDEO)
                if (hasPermissionFor(Tab.VIDEO)) {
                    if (!videosLoaded || videosDirty) loadLocalVideos()
                } else {
                    showEmpty(getString(R.string.no_videos))
                }
            }
            Tab.AUDIO -> {
                updatePermissionUi(Tab.AUDIO)
                if (hasPermissionFor(Tab.AUDIO)) {
                    if (!audiosLoaded || audiosDirty) loadLocalAudios()
                } else {
                    showEmpty(getString(R.string.no_audios))
                }
            }
            Tab.PLAYLIST -> {
                updatePermissionUi(Tab.PLAYLIST)
                binding.btnGrantPermission.visibility = View.GONE
                if (!playlistsLoaded || playlistsDirty) loadPlaylists()
            }
        }
        updateEmptyState()
    }

    private fun updateEmptyState() {
        when (currentTab) {
            Tab.VIDEO -> {
                val hasPerm = hasPermissionFor(Tab.VIDEO)
                if (!hasPerm) {
                    binding.tvEmpty.text = getString(R.string.no_videos)
                    binding.tvEmpty.visibility = View.VISIBLE
                } else {
                    binding.tvEmpty.text = getString(R.string.no_videos)
                    binding.tvEmpty.visibility =
                        if (videosLoaded && videoList.isEmpty()) View.VISIBLE else View.GONE
                }
            }
            Tab.AUDIO -> {
                val hasPerm = hasPermissionFor(Tab.AUDIO)
                if (!hasPerm) {
                    binding.tvEmpty.text = getString(R.string.no_audios)
                    binding.tvEmpty.visibility = View.VISIBLE
                } else {
                    binding.tvEmpty.text = getString(R.string.no_audios)
                    binding.tvEmpty.visibility =
                        if (audiosLoaded && audioList.isEmpty()) View.VISIBLE else View.GONE
                }
            }
            Tab.PLAYLIST -> {
                binding.tvEmpty.text = getString(R.string.no_playlists)
                binding.tvEmpty.visibility =
                    if (playlistsLoaded && playlistList.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun requiredPermissions(): Array<String> {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                Manifest.permission.POST_NOTIFICATIONS
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun hasPermissionFor(tab: Tab): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (tab == Tab.VIDEO) {
                return isGranted(Manifest.permission.READ_MEDIA_VIDEO) ||
                    isGranted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            }
            if (tab == Tab.AUDIO) {
                return isGranted(Manifest.permission.READ_MEDIA_AUDIO)
            }
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val perm = if (tab == Tab.AUDIO) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_MEDIA_VIDEO
            }
            return isGranted(perm)
        }
        return isGranted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun permissionRequestedBefore(): Boolean {
        return getSharedPreferences("ui_prefs", MODE_PRIVATE)
            .getBoolean("media_permission_requested", false)
    }

    private fun markPermissionRequested() {
        getSharedPreferences("ui_prefs", MODE_PRIVATE)
            .edit()
            .putBoolean("media_permission_requested", true)
            .apply()
    }

    private fun shouldShowRationaleFor(tab: Tab): Boolean {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val list = mutableListOf<String>()
            if (tab == Tab.AUDIO) {
                list.add(Manifest.permission.READ_MEDIA_AUDIO)
            } else {
                list.add(Manifest.permission.READ_MEDIA_VIDEO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    list.add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                }
            }
            list
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return perms.any { ActivityCompat.shouldShowRequestPermissionRationale(this, it) }
    }

    private fun isPermissionPermanentlyDenied(tab: Tab): Boolean {
        return permissionRequestedBefore() &&
            !hasPermissionFor(tab) &&
            !shouldShowRationaleFor(tab)
    }

    private fun updatePermissionUi(tab: Tab) {
        if (tab == Tab.PLAYLIST) {
            binding.btnGrantPermission.visibility = View.GONE
            return
        }
        val hasPerm = hasPermissionFor(tab)
        binding.btnGrantPermission.visibility = if (hasPerm) View.GONE else View.VISIBLE
        if (!hasPerm) {
            binding.btnGrantPermission.setText(
                if (isPermissionPermanentlyDenied(tab)) R.string.grant_permission_settings
                else R.string.grant_permission
            )
        }
    }

    private fun handlePermissionButtonClick() {
        val tab = currentTab
        if (tab == Tab.PLAYLIST || hasPermissionFor(tab)) return
        if (permissionRequestedBefore() && !shouldShowRationaleFor(tab)) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                )
            } catch (_: Exception) {
                Toast.makeText(this, R.string.permission_denied_permanently, Toast.LENGTH_LONG).show()
            }
            return
        }
        val launch = {
            markPermissionRequested()
            permissionLauncher.launch(requiredPermissions())
        }
        if (permissionRequestedBefore() && shouldShowRationaleFor(tab)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.permission_rationale_title)
                .setMessage(R.string.permission_rationale_message)
                .setPositiveButton(R.string.grant_permission) { _, _ -> launch() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        } else {
            launch()
        }
    }

    private fun loadLocalVideos() {
        if (videosLoading) return
        videosLoading = true
        videosDirty = false
        Thread {
            val items = mutableListOf<VideoItem>()
            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE
            )
            try {
                contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                    val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: getString(R.string.video_fallback)
                        val duration = cursor.getLong(durCol)
                        val size = cursor.getLong(sizeCol)
                        val uri = ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            id
                        )
                        items.add(VideoItem(uri, name, duration, size))
                    }
                }
            } catch (_: Exception) {
            }

            runOnUiThread {
                videosLoading = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                videosLoaded = true
                videosDirty = false
                videoList.clear()
                videoList.addAll(items)
                if (videoAdapter == null) {
                    videoAdapter = VideoAdapter(videoList) { item ->
                        openVideoPlayer(item.uri, item.title)
                    }
                }
                val adapter = videoAdapter
                if (binding.recyclerList.adapter !== adapter) {
                    binding.recyclerList.adapter = adapter
                } else {
                    adapter?.notifyDataSetChanged()
                }
                if (currentTab == Tab.VIDEO) updateEmptyState()
            }
        }.start()
    }

    private fun showCreatePlaylistOptions() {
        val options = arrayOf(
            getString(R.string.new_blank_playlist),
            getString(R.string.create_playlist_from_folder)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.create_playlist_title)
            .setItems(options) { _, which ->
                if (which == 0) {
                    PlaylistDialogs.showCreatePlaylistDialog(this) {
                        loadPlaylists()
                    }
                } else {
                    createPlaylistFromFolderLauncher.launch(null)
                }
            }
            .show()
    }

    private fun loadLocalAudios() {
        if (audiosLoading) return
        audiosLoading = true
        audiosDirty = false
        val fallbackGroupName = getString(R.string.local_music_group)
        Thread {
            val items = mutableListOf<AudioTrack>()
            val isQ = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            val projection = mutableListOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DISPLAY_NAME
            )
            if (isQ) {
                projection.add(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                projection.add(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                projection.add(MediaStore.Audio.Media.DATA)
            }
            val hasAlbumIdCol = try {
                contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Audio.Media._ID),
                    null,
                    null,
                    null
                )?.use { true } ?: false
            } catch (_: Exception) {
                false
            }
            if (hasAlbumIdCol) {
                projection.add(MediaStore.Audio.Media.ALBUM_ID)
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
                    val bucketCol = if (isQ) {
                        cursor.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                    } else -1
                    val relativeCol = if (isQ) {
                        cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                    } else -1
                    val dataCol = if (!isQ) {
                        cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                    } else -1
                    val albumCol = if (hasAlbumIdCol) {
                        cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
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
                        items.add(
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

            val orderedTracks = mutableListOf<AudioTrack>()
            val rows = mutableListOf<AudioRow>()
            val grouped = linkedMapOf<String, MutableList<AudioTrack>>()
            for (t in items) {
                val key = t.folderKey.ifEmpty { t.folderName.ifEmpty { fallbackGroupName } }
                grouped.getOrPut(key) { mutableListOf() }.add(t)
            }
            for ((_, groupTracks) in grouped) {
                val firstIdx = orderedTracks.size
                val headerName = groupTracks.firstOrNull()?.folderName?.ifEmpty { fallbackGroupName }
                    ?: fallbackGroupName
                rows.add(AudioRow.FolderHeader(headerName, groupTracks.size, firstIdx))
                for (t in groupTracks) {
                    rows.add(AudioRow.TrackItem(t, orderedTracks.size))
                    orderedTracks.add(t)
                }
            }

            runOnUiThread {
                audiosLoading = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                audiosLoaded = true
                audiosDirty = false
                audioList.clear()
                audioList.addAll(orderedTracks)
                audioRows.clear()
                audioRows.addAll(rows)
                if (audioAdapter == null) {
                    audioAdapter = AudioAdapter(
                        rows = audioRows,
                        onPlay = { index ->
                            AudioPlaybackHelper.playTracks(this, audioList, index) {
                                startActivity(Intent(this, AudioPlayerActivity::class.java))
                            }
                        },
                        onAddToPlaylist = { track ->
                            PlaylistDialogs.showAddToPlaylistDialog(this, track)
                        }
                    )
                }
                val adapter = audioAdapter
                if (binding.recyclerList.adapter !== adapter) {
                    binding.recyclerList.adapter = adapter
                } else {
                    adapter?.notifyDataSetChanged()
                }
                if (currentTab == Tab.AUDIO) updateEmptyState()
            }
        }.start()
    }

    private fun loadPlaylists() {
        playlistList.clear()
        playlistList.addAll(PlaylistRepository.getAllPlaylists(this))
        playlistsLoaded = true
        playlistsDirty = false
        if (playlistAdapter == null) {
            playlistAdapter = PlaylistAdapter(
                items = playlistList,
                onClick = { playlist ->
                    val intent = Intent(this, PlaylistDetailActivity::class.java).apply {
                        putExtra(PlaylistDetailActivity.EXTRA_PLAYLIST_ID, playlist.id)
                    }
                    startActivity(intent)
                },
                onRename = { playlist ->
                    PlaylistDialogs.showRenamePlaylistDialog(this, playlist) {
                        loadPlaylists()
                    }
                },
                onDelete = { playlist ->
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.delete_playlist)
                        .setMessage(getString(R.string.delete_playlist_confirm, playlist.name))
                        .setPositiveButton(R.string.delete) { _, _ ->
                            PlaylistRepository.deletePlaylist(this, playlist.id)
                            loadPlaylists()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            )
        }
        val adapter = playlistAdapter
        if (currentTab == Tab.PLAYLIST) {
            if (binding.recyclerList.adapter !== adapter) {
                binding.recyclerList.adapter = adapter
            } else {
                adapter?.notifyDataSetChanged()
            }
        }
        updateEmptyState()
    }

    private fun showEmpty(msg: String) {
        binding.recyclerList.adapter = null
        binding.tvEmpty.text = msg
        binding.tvEmpty.visibility = View.VISIBLE
    }

    private fun takePersistable(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
    }

    private fun openVideoPlayer(uri: Uri, title: String) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            data = uri
            putExtra(PlayerActivity.EXTRA_TITLE, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(intent)
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(mediaObserver)
        uiHandler.removeCallbacksAndMessages(null)
        controller?.removeListener(miniPlayerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    private class VideoAdapter(
        private val items: MutableList<VideoItem>,
        private val onClick: (VideoItem) -> Unit
    ) : RecyclerView.Adapter<VideoAdapter.VH>() {

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvTitle: TextView = view.findViewById(R.id.tvTitle)
            val tvMeta: TextView = view.findViewById(R.id.tvMeta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_video, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.tvTitle.text = item.title
            val dur = FormatUtils.formatDuration(item.durationMs)
            val size = FormatUtils.formatSize(item.sizeBytes)
            holder.tvMeta.text = if (size.isNotEmpty()) "$dur  ·  $size" else dur
            holder.itemView.setOnClickListener { onClick(item) }
        }

        override fun getItemCount(): Int = items.size
    }

    private class AudioAdapter(
        private val rows: MutableList<AudioRow>,
        private val onPlay: (Int) -> Unit,
        private val onAddToPlaylist: (AudioTrack) -> Unit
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
                is AudioRow.FolderHeader -> TYPE_HEADER
                is AudioRow.TrackItem -> TYPE_TRACK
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
                is AudioRow.FolderHeader -> {
                    val h = holder as HeaderVH
                    h.tvFolderName.text = row.folderName
                    h.tvFolderCount.text = h.itemView.context.getString(R.string.song_count, row.count)
                    h.itemView.setOnClickListener { onPlay(row.firstIndex) }
                }
                is AudioRow.TrackItem -> {
                    val h = holder as TrackVH
                    val item = row.track
                    h.tvTitle.text = item.title
                    val context = h.itemView.context
                    val artist = if (item.artist.isNotEmpty() && item.artist != "<unknown>") {
                        item.artist
                    } else {
                        context.getString(R.string.local_audio)
                    }
                    val dur = if (item.durationMs > 0) {
                        "  ·  ${FormatUtils.formatDuration(item.durationMs)}"
                    } else ""
                    h.tvMeta.text = "$artist$dur"
                    h.btnAction.setImageResource(R.drawable.ic_add)
                    h.btnAction.contentDescription = context.getString(R.string.add_to_playlist)
                    h.itemView.setOnClickListener { onPlay(row.playIndex) }
                    h.btnAction.setOnClickListener { onAddToPlaylist(item) }
                }
            }
        }

        override fun getItemCount(): Int = rows.size
    }

    private class PlaylistAdapter(
        private val items: MutableList<UserPlaylist>,
        private val onClick: (UserPlaylist) -> Unit,
        private val onRename: (UserPlaylist) -> Unit,
        private val onDelete: (UserPlaylist) -> Unit
    ) : RecyclerView.Adapter<PlaylistAdapter.VH>() {

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvName: TextView = view.findViewById(R.id.tvName)
            val tvCount: TextView = view.findViewById(R.id.tvCount)
            val btnDelete: ImageButton = view.findViewById(R.id.btnDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_playlist, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val context = holder.itemView.context
            holder.tvName.text = item.name
            holder.tvCount.text = context.getString(R.string.playlist_song_count, item.tracks.size)
            holder.itemView.setOnClickListener { onClick(item) }
            holder.itemView.setOnLongClickListener {
                onRename(item)
                true
            }
            holder.btnDelete.contentDescription = context.getString(R.string.delete_playlist)
            holder.btnDelete.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
