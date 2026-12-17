package com.pureplay.video

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.common.util.concurrent.ListenableFuture
import com.pureplay.video.databinding.ActivityAudioPlayerBinding
import java.io.File
import java.util.Locale

class AudioPlayerActivity : AppCompatActivity() {

    companion object {
        private const val SEEKBAR_MAX = 10_000
        private const val PREFS = "audio_player_prefs"
        private const val KEY_LYRICS_MODE = "lyrics_user_mode" // -1 auto, 0 cover, 1 lyrics
        private const val KEY_LYRIC_OFFSET = "lyric_offset_ms"
        private const val LYRIC_OFFSET_STEP = 500L
        private const val LYRIC_OFFSET_LIMIT = 10_000L
    }

    private lateinit var binding: ActivityAudioPlayerBinding
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var isUserSeeking = false
    private val handler = Handler(Looper.getMainLooper())
    private var progressRunning = false
    private var isStarted = false
    private var pendingExternalUri: Uri? = null

    private var showLyrics = false
    private var currentTrackKey = ""
    private var lyricLines: List<LyricLine> = emptyList()
    private var currentLyricIndex = -1
    private var userLyricsMode = -1
    private var lyricOffsetMs = 0L
    private lateinit var lyricsAdapter: LyricsAdapter
    private lateinit var lyricsLayoutManager: LinearLayoutManager

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (!progressRunning) return
            updateProgress()
            if (progressRunning) handler.postDelayed(this, 300)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateMetadata()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePlayPauseIcon(isPlaying)
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            updatePlayModeLabel()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            updatePlayModeLabel()
        }

        override fun onPlayerError(error: PlaybackException) {
            Toast.makeText(
                this@AudioPlayerActivity,
                getString(R.string.audio_play_error, error.errorCodeName),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAudioPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        userLyricsMode = prefs.getInt(KEY_LYRICS_MODE, -1)
        lyricOffsetMs = prefs.getLong(KEY_LYRIC_OFFSET, 0L)

        setupControls()
        updateLyricOffsetLabel()
        connectController()
    }

    override fun onStart() {
        super.onStart()
        isStarted = true
        if (controller != null) startProgressLoop()
    }

    override fun onStop() {
        isStarted = false
        stopProgressLoop()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExternalAudioIntent(intent)
    }

    private fun connectController() {
        val future = AudioPlaybackHelper.buildControllerFuture(this)
        controllerFuture = future
        future.addListener({
            try {
                val c = future.get()
                if (isDestroyed || isFinishing) return@addListener
                controller = c
                c.addListener(playerListener)
                val pending = pendingExternalUri
                if (pending != null) {
                    pendingExternalUri = null
                    playExternalUri(pending)
                } else {
                    handleExternalAudioIntent(intent)
                }
                updateMetadata()
                updatePlayModeLabel()
                updatePlayPauseIcon(c.isPlaying)
                startProgressLoop()
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun handleExternalAudioIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        intent.data = null
        val c = controller
        if (c == null) {
            pendingExternalUri = uri
            return
        }
        playExternalUri(uri)
    }

    private fun playExternalUri(uri: Uri) {
        Thread {
            val track = buildExternalTrack(uri)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val live = controller ?: return@runOnUiThread
                live.setMediaItem(AudioPlaybackHelper.toMediaItem(track))
                live.prepare()
                live.play()
            }
        }.start()
    }

    private fun buildExternalTrack(uri: Uri): AudioTrack {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }
        val displayName = FormatUtils.resolveDisplayName(this, uri)
        var title = displayName.substringBeforeLast('.').ifEmpty { displayName }
        var artist = ""
        var durationMs = 0L
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(this, uri)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() } ?: title
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
        var folderName = ""
        var folderKey = ""
        if (uri.scheme == "file") {
            val file = File(uri.path ?: "")
            folderName = file.parentFile?.name.orEmpty()
            folderKey = file.parent.orEmpty()
        } else if (uri.scheme == "content") {
            try {
                contentResolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst() && cursor.columnCount > 0) {
                        val path = cursor.getString(0).orEmpty().trimEnd('/')
                        if (path.isNotEmpty()) {
                            folderKey = path
                            folderName = path.substringAfterLast('/')
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return AudioTrack(
            uri = uri.toString(),
            title = title,
            artist = artist,
            durationMs = durationMs,
            folderName = folderName,
            displayName = displayName,
            folderKey = folderKey
        )
    }

    private fun setupControls() {
        lyricsLayoutManager = LinearLayoutManager(this)
        lyricsAdapter = LyricsAdapter { line ->
            if (line.timeMs >= 0L) {
                controller?.seekTo(line.timeMs)
            }
        }
        binding.recyclerLyrics.layoutManager = lyricsLayoutManager
        binding.recyclerLyrics.adapter = lyricsAdapter

        binding.btnLyricsToggle.setOnClickListener {
            setLyricsMode(!showLyrics, fromUser = true)
        }
        binding.tvMiniLyric.setOnClickListener {
            setLyricsMode(true, fromUser = true)
        }

        binding.btnLyricEarlier.setOnClickListener {
            adjustLyricOffset(LYRIC_OFFSET_STEP)
        }
        binding.btnLyricLater.setOnClickListener {
            adjustLyricOffset(-LYRIC_OFFSET_STEP)
        }
        binding.tvLyricOffset.setOnClickListener {
            lyricOffsetMs = 0L
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(KEY_LYRIC_OFFSET, 0L).apply()
            updateLyricOffsetLabel()
            updateProgress()
            Toast.makeText(this, R.string.lyric_offset_reset, Toast.LENGTH_SHORT).show()
        }

        binding.btnBack.setOnClickListener { finish() }

        binding.btnPlayPause.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            if (c.isPlaying) c.pause() else c.play()
        }

        binding.btnPrev.setOnClickListener {
            controller?.seekToPrevious()
        }

        binding.btnNext.setOnClickListener {
            controller?.seekToNextMediaItem()
        }

        binding.btnPlayMode.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            when {
                c.shuffleModeEnabled -> {
                    c.shuffleModeEnabled = false
                    c.repeatMode = Player.REPEAT_MODE_ALL
                }
                c.repeatMode == Player.REPEAT_MODE_ONE -> {
                    c.repeatMode = Player.REPEAT_MODE_ALL
                    c.shuffleModeEnabled = true
                }
                else -> {
                    c.shuffleModeEnabled = false
                    c.repeatMode = Player.REPEAT_MODE_ONE
                }
            }
            updatePlayModeLabel()
        }

        binding.btnAddToPlaylist.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            val item = c.currentMediaItem
            if (item == null) {
                Toast.makeText(this, R.string.no_current_song, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val uriStr = item.mediaId.ifEmpty { item.localConfiguration?.uri?.toString() ?: "" }
            val title = item.mediaMetadata.title?.toString() ?: getString(R.string.unknown_song)
            val rawArtist = item.mediaMetadata.artist?.toString().orEmpty()
            val artist = if (rawArtist == getString(R.string.unknown_artist)) "" else rawArtist
            val dur = c.duration.coerceAtLeast(0L)
            val extras = item.mediaMetadata.extras
            PlaylistDialogs.showAddToPlaylistDialog(
                this,
                AudioTrack(
                    uri = uriStr,
                    title = title,
                    artist = artist,
                    durationMs = dur,
                    folderName = extras?.getString(AudioPlaybackHelper.EXTRA_FOLDER_NAME).orEmpty(),
                    folderUri = extras?.getString(AudioPlaybackHelper.EXTRA_FOLDER_URI).orEmpty(),
                    displayName = extras?.getString(AudioPlaybackHelper.EXTRA_DISPLAY_NAME).orEmpty(),
                    folderKey = extras?.getString(AudioPlaybackHelper.EXTRA_FOLDER_KEY).orEmpty(),
                    albumArtUri = item.mediaMetadata.artworkUri?.toString().orEmpty()
                )
            )
        }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = controller?.duration?.coerceAtLeast(1L) ?: 1L
                    binding.tvCurrentTime.text =
                        FormatUtils.formatDuration((dur * progress) / SEEKBAR_MAX)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                isUserSeeking = false
                val dur = controller?.duration?.coerceAtLeast(0L) ?: 0L
                controller?.seekTo((dur * (sb?.progress ?: 0)) / SEEKBAR_MAX)
            }
        })
    }

    private fun adjustLyricOffset(deltaMs: Long) {
        lyricOffsetMs = (lyricOffsetMs + deltaMs).coerceIn(-LYRIC_OFFSET_LIMIT, LYRIC_OFFSET_LIMIT)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(KEY_LYRIC_OFFSET, lyricOffsetMs).apply()
        updateLyricOffsetLabel()
        updateProgress()
        if (lyricLines.isNotEmpty()) {
            val c = controller ?: return
            val effective = (c.currentPosition.coerceAtLeast(0L) + lyricOffsetMs).coerceAtLeast(0L)
            applyActiveLyric(LyricsManager.findActiveLineIndex(lyricLines, effective))
        }
    }

    private fun updateLyricOffsetLabel() {
        val sign = if (lyricOffsetMs > 0) "+" else ""
        val text = String.format(Locale.US, "%s%.1fs", sign, lyricOffsetMs / 1000.0)
        binding.tvLyricOffset.text = getString(R.string.lyric_offset_format, text)
    }

    private fun updateMetadata() {
        val c = controller ?: return
        val item = c.currentMediaItem
        val title = item?.mediaMetadata?.title?.toString() ?: getString(R.string.no_current_song)
        val rawArtist = item?.mediaMetadata?.artist?.toString()
        val artist = if (rawArtist.isNullOrEmpty()) getString(R.string.unknown_artist) else rawArtist
        binding.tvTrackTitle.text = title
        binding.tvTrackArtist.text = artist
        binding.tvLyricsTitle.text = title
        binding.tvLyricsArtist.text = artist
        val count = c.mediaItemCount.coerceAtLeast(1)
        val idx = (c.currentMediaItemIndex + 1).coerceIn(1, count)
        binding.tvQueueInfo.text = "$idx/$count"

        val trackKey = item?.mediaId?.ifEmpty { item.localConfiguration?.uri?.toString() ?: "" } ?: ""
        if (trackKey != currentTrackKey) {
            currentTrackKey = trackKey
            loadAlbumArtAsync(item, trackKey)
            loadLyricsAsync(item, trackKey)
        }
        updateProgress()
    }

    private fun loadAlbumArtAsync(item: MediaItem?, trackKey: String) {
        resetCoverArt()
        if (item == null) return
        Thread {
            val bitmap = loadAlbumBitmap(item)
            runOnUiThread {
                if (isDestroyed || isFinishing || trackKey != currentTrackKey) return@runOnUiThread
                if (bitmap != null) {
                    binding.ivCover.setPadding(0, 0, 0, 0)
                    binding.ivCover.imageTintList = null
                    binding.ivCover.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    binding.ivCover.setImageBitmap(bitmap)
                } else {
                    resetCoverArt()
                }
            }
        }.start()
    }

    private fun resetCoverArt() {
        val pad = (60 * resources.displayMetrics.density).toInt()
        binding.ivCover.setPadding(pad, pad, pad, pad)
        binding.ivCover.imageTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent))
        binding.ivCover.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        binding.ivCover.setImageResource(R.drawable.ic_music)
    }

    private fun loadAlbumBitmap(item: MediaItem): Bitmap? {
        val artworkUri = item.mediaMetadata.artworkUri
        if (artworkUri != null) {
            try {
                val bitmap = contentResolver.openInputStream(artworkUri)?.use { input ->
                    decodeSampled(input.readBytes(), 640)
                }
                if (bitmap != null) return bitmap
            } catch (_: Exception) {
            }
        }
        val uri = item.localConfiguration?.uri ?: return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val bytes = retriever.embeddedPicture
            if (bytes != null && bytes.isNotEmpty()) decodeSampled(bytes, 640) else null
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun decodeSampled(bytes: ByteArray, reqSize: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > reqSize || bounds.outHeight / sample > reqSize) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Exception) {
            null
        }
    }

    private fun loadLyricsAsync(item: MediaItem?, trackKey: String) {
        lyricLines = emptyList()
        currentLyricIndex = -1
        lyricsAdapter.submitList(emptyList(), -1)
        binding.tvMiniLyric.visibility = View.GONE
        binding.tvLyricsEmpty.visibility = View.VISIBLE
        binding.tvLyricsEmpty.setText(R.string.lyrics_not_found_default)

        if (item == null || trackKey.isEmpty()) return

        val hasFolderExtra = !item.mediaMetadata.extras
            ?.getString(AudioPlaybackHelper.EXTRA_FOLDER_URI).isNullOrEmpty()
        Thread {
            val loaded = LyricsManager.loadLyricsForMediaItem(this, item)
            runOnUiThread {
                if (isDestroyed || isFinishing || trackKey != currentTrackKey) return@runOnUiThread
                lyricLines = loaded
                currentLyricIndex = -1
                lyricsAdapter.submitList(loaded, -1)
                if (loaded.isNotEmpty()) {
                    binding.tvLyricsEmpty.visibility = View.GONE
                    binding.tvMiniLyric.visibility = View.VISIBLE
                    binding.tvMiniLyric.text = loaded.firstOrNull()?.text ?: ""
                    setLyricsMode(userLyricsMode != 0, fromUser = false)
                } else {
                    binding.tvLyricsEmpty.setText(
                        if (hasFolderExtra) R.string.lyrics_not_found_default
                        else R.string.lyrics_not_found_hint
                    )
                    binding.tvLyricsEmpty.visibility = View.VISIBLE
                    binding.tvMiniLyric.visibility = View.GONE
                    setLyricsMode(false, fromUser = false)
                }
                updateProgress()
            }
        }.start()
    }

    private fun setLyricsMode(enabled: Boolean, fromUser: Boolean = false) {
        showLyrics = enabled
        if (fromUser) {
            userLyricsMode = if (enabled) 1 else 0
            getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit()
                .putInt(KEY_LYRICS_MODE, userLyricsMode)
                .apply()
        }
        binding.discContainer.visibility = if (enabled) View.GONE else View.VISIBLE
        binding.lyricsContainer.visibility = if (enabled) View.VISIBLE else View.GONE
        binding.btnLyricsToggle.text = getString(if (enabled) R.string.cover else R.string.lyrics)
        binding.btnLyricsToggle.setTextColor(
            ContextCompat.getColor(this, if (enabled) R.color.accent else R.color.text_secondary)
        )
    }

    private fun updatePlayModeLabel() {
        val c = controller ?: return
        binding.btnPlayMode.text = getString(
            when {
                c.shuffleModeEnabled -> R.string.shuffle
                c.repeatMode == Player.REPEAT_MODE_ONE -> R.string.single_loop
                else -> R.string.order
            }
        )
    }

    private fun updatePlayPauseIcon(isPlaying: Boolean) {
        binding.btnPlayPause.setImageResource(
            if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        binding.btnPlayPause.contentDescription =
            getString(if (isPlaying) R.string.pause else R.string.play)
    }

    private fun updateProgress() {
        val c = controller ?: return
        if (isUserSeeking) return
        val dur = c.duration.coerceAtLeast(0L)
        val pos = c.currentPosition.coerceAtLeast(0L)
        binding.tvCurrentTime.text = FormatUtils.formatDuration(pos)
        binding.tvTotalTime.text = FormatUtils.formatDuration(dur)
        binding.seekBar.progress = if (dur > 0) {
            ((pos * SEEKBAR_MAX) / dur).toInt().coerceIn(0, SEEKBAR_MAX)
        } else 0

        if (lyricLines.isNotEmpty()) {
            val effective = (pos + lyricOffsetMs).coerceAtLeast(0L)
            applyActiveLyric(LyricsManager.findActiveLineIndex(lyricLines, effective))
        }
    }

    private fun applyActiveLyric(active: Int) {
        if (active == currentLyricIndex) return
        currentLyricIndex = active
        lyricsAdapter.setActiveIndex(active)
        if (active >= 0 && active < lyricLines.size) {
            binding.tvMiniLyric.text = lyricLines[active].text
            val lineHalf = (22 * resources.displayMetrics.density).toInt()
            val centerOffset = (binding.recyclerLyrics.height / 2 - lineHalf).coerceAtLeast(0)
            lyricsLayoutManager.scrollToPositionWithOffset(active, centerOffset)
        }
    }

    private fun startProgressLoop() {
        if (!isStarted || controller == null || progressRunning) return
        progressRunning = true
        handler.removeCallbacks(progressRunnable)
        handler.post(progressRunnable)
    }

    private fun stopProgressLoop() {
        progressRunning = false
        handler.removeCallbacks(progressRunnable)
    }

    private class LyricsAdapter(
        private val onLineClick: (LyricLine) -> Unit
    ) : RecyclerView.Adapter<LyricsAdapter.VH>() {

        private var lines: List<LyricLine> = emptyList()
        private var activeIndex: Int = -1

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvLine: TextView = view.findViewById(R.id.tvLyricLine)
        }

        fun submitList(newLines: List<LyricLine>, active: Int) {
            lines = newLines
            activeIndex = active
            notifyDataSetChanged()
        }

        fun setActiveIndex(active: Int) {
            val old = activeIndex
            activeIndex = active
            if (old in lines.indices) notifyItemChanged(old)
            if (active in lines.indices) notifyItemChanged(active)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_lyric_line, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = lines[position]
            val isActive = position == activeIndex
            holder.tvLine.text = item.text
            holder.tvLine.textSize = if (isActive) 17f else 14f
            holder.tvLine.setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
            holder.tvLine.setTextColor(
                ContextCompat.getColor(
                    holder.itemView.context,
                    if (isActive) R.color.accent else R.color.text_secondary
                )
            )
            holder.itemView.setOnClickListener { onLineClick(item) }
        }

        override fun getItemCount(): Int = lines.size
    }

    override fun onDestroy() {
        stopProgressLoop()
        handler.removeCallbacksAndMessages(null)
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }
}
