package com.pureplay.video

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewParent
import android.view.animation.DecelerateInterpolator
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pureplay.video.databinding.ActivityPlayerBinding
import kotlin.math.abs

class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TITLE = "extra_title"
        private const val PREFS_POSITIONS = "playback_positions"
        private const val SEEK_STEP_MS = 10_000L
        private const val SEEKBAR_MAX = 10_000L
        private const val SCRUB_MIN_INTERVAL_MS = 32L
        private const val AUTO_HIDE_DELAY_MS = 3_500L
        private const val MIN_SCALE = 0.75f
        private const val MAX_SCALE = 6.0f
        private const val ORIENTATION_AUTO = 0
        private const val ORIENTATION_PORTRAIT = 1
        private const val ORIENTATION_LANDSCAPE = 2
    }

    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private var currentUri: Uri? = null

    private val handler = Handler(Looper.getMainLooper())
    private var controlsVisible = true
    private var isLocked = false
    private var isUserSeeking = false
    private var wasPlayingBeforeSeek = false
    private var pendingScrubMs = -1L
    private var lastDispatchedScrubMs = -1L
    private var lastScrubDispatchTime = 0L
    private var scrubFlushScheduled = false
    private var isLongPressSpeed = false
    private var normalSpeed = 1.0f
    private val speedOptions = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    private var speedIndex = 2
    private var progressRunning = false
    private var errorDialogShowing = false
    private var isInPip = false

    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
        AspectRatioFrameLayout.RESIZE_MODE_FILL
    )
    private val resizeLabelRes = intArrayOf(
        R.string.aspect_fit,
        R.string.aspect_crop,
        R.string.aspect_fill
    )
    private var resizeIndex = 0
    private var orientationMode = ORIENTATION_AUTO
    private var lastVideoWidth = 0
    private var lastVideoHeight = 0

    // Pinch-to-zoom & pan state
    private var scaleFactor = 1.0f
    private var transX = 0f
    private var transY = 0f
    private var isScaling = false
    private var lastPanX = 0f
    private var lastPanY = 0f
    private var lastFocusX = 0f
    private var lastFocusY = 0f

    // Swipe gesture state
    private enum class SwipeMode { NONE, PAN, SEEK, BRIGHTNESS, VOLUME }
    private var swipeMode = SwipeMode.NONE
    private var downX = 0f
    private var downY = 0f
    private var touchSlop = 0
    private var swipeStartPosition = 0L
    private var swipeTargetPosition = 0L
    private var swipeStartBrightness = 0.5f
    private var swipeVolumeFloat = 0f
    private lateinit var audioManager: AudioManager
    private var maxVolume = 15

    // Consecutive double-tap accumulation
    private var lastDoubleTapSide = 0 // -1 left, 1 right
    private var doubleTapAccumMs = 0L
    private var lastDoubleTapTime = 0L

    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var gestureDetector: GestureDetector

    private val hideControlsRunnable = Runnable { hideControls() }
    private val hideHudRunnable = Runnable {
        binding.tvCenterHud.animate().alpha(0f).setDuration(200).withEndAction {
            binding.tvCenterHud.visibility = View.GONE
            binding.tvCenterHud.alpha = 1f
        }.start()
    }
    private val hideDoubleTapLeftRunnable = Runnable { binding.tvDoubleTapLeft.visibility = View.GONE }
    private val hideDoubleTapRightRunnable = Runnable { binding.tvDoubleTapRight.visibility = View.GONE }
    private val hideUnlockRunnable = Runnable { binding.btnUnlockFloating.visibility = View.GONE }
    private val flushScrubRunnable = Runnable {
        scrubFlushScheduled = false
        if ((isUserSeeking || swipeMode == SwipeMode.SEEK) &&
            pendingScrubMs >= 0L && pendingScrubMs != lastDispatchedScrubMs
        ) {
            dispatchScrubSeek(pendingScrubMs)
        }
    }

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (!progressRunning) return
            updateProgress()
            if (progressRunning) handler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        enterFullscreen()
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isLocked) {
                    toggleFloatingUnlock()
                    showCenterHud(getString(R.string.locked_back_hint))
                } else {
                    finish()
                }
            }
        })

        setupControls()
        setupGestures()
        binding.playerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val target = getVideoSurface() ?: return@addOnLayoutChangeListener
            ensureUnclipped(target)
            clampTranslation(target)
            applyTransform(target)
            updateResetZoomButton()
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        saveCurrentPosition()
        handleIntent(intent)
    }

    private fun enterFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun handleIntent(intent: Intent?) {
        val uri = intent?.data ?: run {
            finish()
            return
        }
        currentUri = uri
        val title = intent.getStringExtra(EXTRA_TITLE)
            ?: FormatUtils.resolveDisplayName(this, uri)
        binding.tvVideoTitle.text = title
        initPlayer(uri, title)
    }

    private fun initPlayer(uri: Uri, title: String? = null) {
        releasePlayer()
        resetZoom(animated = false)
        errorDialogShowing = false

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        exoPlayer.setSeekParameters(SeekParameters.EXACT)
        player = exoPlayer
        binding.playerView.player = exoPlayer

        val savedPos = getSavedPosition(uri)
        val mediaTitle = title ?: FormatUtils.resolveDisplayName(this, uri)
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(mediaTitle).build())
            .build()
        exoPlayer.setMediaItem(mediaItem)
        if (savedPos > 2000L) {
            exoPlayer.seekTo(savedPos)
        }
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true

        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isUserSeeking && swipeMode != SwipeMode.SEEK) {
                    updatePlayPauseIcon(isPlaying)
                }
                if (isPlaying) {
                    scheduleAutoHide()
                } else {
                    handler.removeCallbacks(hideControlsRunnable)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    showControls()
                    updatePlayPauseIcon(false)
                    savePosition(uri, 0L)
                }
                updateProgress()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    lastVideoWidth = videoSize.width
                    lastVideoHeight = videoSize.height
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                showPlaybackError(error)
            }
        })

        startProgressLoop()
        scheduleAutoHide()
    }

    private fun showPlaybackError(error: PlaybackException) {
        if (isFinishing || isDestroyed || errorDialogShowing) return
        errorDialogShowing = true
        val uri = currentUri
        val title = binding.tvVideoTitle.text?.toString()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.playback_error_title)
            .setMessage(getString(R.string.playback_error_message, error.errorCodeName))
            .setPositiveButton(R.string.retry) { _, _ ->
                errorDialogShowing = false
                uri?.let { initPlayer(it, title) }
            }
            .setNeutralButton(R.string.open_with_other_app) { _, _ ->
                errorDialogShowing = false
                openWithOtherApp(uri)
            }
            .setNegativeButton(R.string.exit) { _, _ ->
                errorDialogShowing = false
                finish()
            }
            .setOnCancelListener { errorDialogShowing = false }
            .show()
    }

    private fun openWithOtherApp(uri: Uri?) {
        if (uri == null) return
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.open_with_other_app)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.playback_error_title, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startProgressLoop() {
        if (progressRunning) return
        progressRunning = true
        handler.removeCallbacks(progressRunnable)
        handler.post(progressRunnable)
    }

    private fun stopProgressLoop() {
        progressRunning = false
        handler.removeCallbacks(progressRunnable)
    }

    private fun setupControls() {
        binding.btnBack.contentDescription = getString(R.string.back)
        binding.btnRotate.contentDescription = getString(R.string.rotate_screen)
        binding.btnLock.contentDescription = getString(R.string.lock_screen)
        binding.btnUnlockFloating.contentDescription = getString(R.string.unlock_screen)
        binding.btnResetZoom.text = getString(R.string.reset_zoom)
        binding.btnAspect.text = getString(resizeLabelRes[resizeIndex])
        binding.btnBack.setOnClickListener { finish() }

        binding.btnPlayPause.setOnClickListener {
            togglePlayPause()
            scheduleAutoHide()
        }

        binding.btnRewind.setOnClickListener {
            seekBy(-SEEK_STEP_MS)
            showDoubleTapFeedback(-1, SEEK_STEP_MS)
            scheduleAutoHide()
        }

        binding.btnForward.setOnClickListener {
            seekBy(SEEK_STEP_MS)
            showDoubleTapFeedback(1, SEEK_STEP_MS)
            scheduleAutoHide()
        }

        binding.btnResetZoom.setOnClickListener {
            resetZoom(animated = true)
            scheduleAutoHide()
        }

        binding.btnRotate.setOnClickListener {
            orientationMode = (orientationMode + 1) % 3
            applyOrientation()
            val label = getString(
                when (orientationMode) {
                    ORIENTATION_PORTRAIT -> R.string.orientation_portrait
                    ORIENTATION_LANDSCAPE -> R.string.orientation_landscape
                    else -> R.string.orientation_auto
                }
            )
            showCenterHud(getString(R.string.orientation_hud, label))
            scheduleAutoHide()
        }

        binding.btnLock.setOnClickListener {
            setLocked(true)
        }

        binding.btnUnlockFloating.setOnClickListener {
            setLocked(false)
        }

        binding.btnSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % speedOptions.size
            normalSpeed = speedOptions[speedIndex]
            player?.setPlaybackSpeed(normalSpeed)
            binding.btnSpeed.text = "${normalSpeed}x"
            showCenterHud(getString(R.string.speed_hud, normalSpeed))
            scheduleAutoHide()
        }

        binding.btnAspect.setOnClickListener {
            resizeIndex = (resizeIndex + 1) % resizeModes.size
            binding.playerView.resizeMode = resizeModes[resizeIndex]
            val label = getString(resizeLabelRes[resizeIndex])
            binding.btnAspect.text = label
            resetZoom(animated = true)
            showCenterHud(getString(R.string.aspect_hud, label))
            scheduleAutoHide()
        }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = player?.duration?.coerceAtLeast(1L) ?: 1L
                    val target = (dur * progress.toLong()) / SEEKBAR_MAX
                    binding.tvCurrentTime.text = FormatUtils.formatDuration(target)
                    showCenterHud(
                        "${FormatUtils.formatDurationWithMs(target)} / ${FormatUtils.formatDuration(dur)}"
                    )
                    requestScrubSeek(target)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                isUserSeeking = true
                wasPlayingBeforeSeek = player?.isPlaying == true
                if (wasPlayingBeforeSeek) {
                    player?.pause()
                }
                // Ensure a fresh immediate frame update when the user starts dragging.
                lastDispatchedScrubMs = -1L
                lastScrubDispatchTime = 0L
                handler.removeCallbacks(hideControlsRunnable)
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                val dur = player?.duration?.coerceAtLeast(0L) ?: 0L
                val target = (dur * (sb?.progress ?: 0).toLong()) / SEEKBAR_MAX
                finishScrubSeek(target)
                isUserSeeking = false
                if (wasPlayingBeforeSeek) {
                    wasPlayingBeforeSeek = false
                    player?.play()
                }
                updatePlayPauseIcon(player?.isPlaying == true)
                scheduleAutoHide()
            }
        })
    }

    private fun applyOrientation() {
        requestedOrientation = when (orientationMode) {
            ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun setupGestures() {
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (isLocked || isInPip) return false
                isScaling = true
                swipeMode = SwipeMode.NONE
                lastFocusX = detector.focusX
                lastFocusY = detector.focusY
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val target = getVideoSurface() ?: return false
                val oldScale = scaleFactor
                val newScale = (oldScale * detector.scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
                val factor = newScale / oldScale

                val cx = binding.playerView.width / 2f
                val cy = binding.playerView.height / 2f
                val fx = detector.focusX
                val fy = detector.focusY

                // Keep focal point stationary while zooming + follow two-finger pan
                transX = (transX - (lastFocusX - cx)) * factor + (fx - cx)
                transY = (transY - (lastFocusY - cy)) * factor + (fy - cy)
                lastFocusX = fx
                lastFocusY = fy

                scaleFactor = newScale
                ensureUnclipped(target)
                clampTranslation(target)
                applyTransform(target)

                val hudText = if (scaleFactor > 1.05f) {
                    getString(R.string.scale_pan_hint, scaleFactor)
                } else {
                    String.format(java.util.Locale.US, "%.1fx", scaleFactor)
                }
                showCenterHud(hudText)
                updateResetZoomButton()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isScaling = false
                if (scaleFactor < 1.03f) {
                    resetZoom(animated = true)
                }
            }
        })

        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isLocked) {
                    toggleFloatingUnlock()
                } else {
                    toggleControls()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (isLocked) return true
                val w = binding.gestureLayer.width.coerceAtLeast(1)
                val x = e.x
                val now = System.currentTimeMillis()
                when {
                    x < w * 0.35f -> {
                        if (lastDoubleTapSide == -1 && now - lastDoubleTapTime < 850L) {
                            doubleTapAccumMs += SEEK_STEP_MS
                        } else {
                            doubleTapAccumMs = SEEK_STEP_MS
                        }
                        lastDoubleTapSide = -1
                        lastDoubleTapTime = now
                        seekBy(-SEEK_STEP_MS)
                        showDoubleTapFeedback(-1, doubleTapAccumMs)
                    }
                    x > w * 0.65f -> {
                        if (lastDoubleTapSide == 1 && now - lastDoubleTapTime < 850L) {
                            doubleTapAccumMs += SEEK_STEP_MS
                        } else {
                            doubleTapAccumMs = SEEK_STEP_MS
                        }
                        lastDoubleTapSide = 1
                        lastDoubleTapTime = now
                        seekBy(SEEK_STEP_MS)
                        showDoubleTapFeedback(1, doubleTapAccumMs)
                    }
                    else -> {
                        togglePlayPause()
                        val playing = player?.isPlaying == true
                        showCenterHud(getString(if (playing) R.string.play else R.string.pause))
                    }
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (isLocked || isInPip || isScaling || swipeMode != SwipeMode.NONE) return
                if (player?.isPlaying == true) {
                    isLongPressSpeed = true
                    player?.setPlaybackSpeed(2.0f)
                    binding.tvSpeedBadge.visibility = View.VISIBLE
                }
            }
        })

        binding.gestureLayer.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    lastPanX = event.x
                    lastPanY = event.y
                    swipeMode = SwipeMode.NONE
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    swipeMode = SwipeMode.NONE
                }

                MotionEvent.ACTION_POINTER_UP -> {
                    swipeMode = SwipeMode.NONE
                    val remainingIdx = if (event.actionIndex == 0) 1 else 0
                    if (remainingIdx < event.pointerCount) {
                        downX = event.getX(remainingIdx)
                        downY = event.getY(remainingIdx)
                        lastPanX = downX
                        lastPanY = downY
                    }
                }

                MotionEvent.ACTION_MOVE -> {
                    if (isLocked || isInPip || isScaling || isLongPressSpeed || event.pointerCount > 1) {
                        return@setOnTouchListener true
                    }

                    val dx = event.x - downX
                    val dy = event.y - downY

                    if (swipeMode == SwipeMode.NONE) {
                        val target = getVideoSurface()
                        if (target != null && canPan(target) && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                            swipeMode = SwipeMode.PAN
                            lastPanX = event.x
                            lastPanY = event.y
                        } else if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.2f) {
                            swipeMode = SwipeMode.SEEK
                            swipeStartPosition = player?.currentPosition ?: 0L
                            swipeTargetPosition = swipeStartPosition
                            wasPlayingBeforeSeek = player?.isPlaying == true
                            if (wasPlayingBeforeSeek) {
                                player?.pause()
                            }
                        } else if (abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.2f) {
                            val halfWidth = binding.gestureLayer.width / 2f
                            if (downX < halfWidth) {
                                swipeMode = SwipeMode.BRIGHTNESS
                                val lp = window.attributes
                                swipeStartBrightness = if (lp.screenBrightness >= 0f) lp.screenBrightness else 0.5f
                            } else {
                                swipeMode = SwipeMode.VOLUME
                                swipeVolumeFloat = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                            }
                        }
                    }

                    when (swipeMode) {
                        SwipeMode.PAN -> {
                            val target = getVideoSurface()
                            if (target != null) {
                                transX += event.x - lastPanX
                                transY += event.y - lastPanY
                                lastPanX = event.x
                                lastPanY = event.y
                                ensureUnclipped(target)
                                clampTranslation(target)
                                applyTransform(target)
                                updateResetZoomButton()
                            }
                        }

                        SwipeMode.SEEK -> {
                            val p = player ?: return@setOnTouchListener true
                            val dur = p.duration.coerceAtLeast(0L)
                            if (dur > 0) {
                                val width = binding.gestureLayer.width.coerceAtLeast(1)
                                val maxSwipeMs = minOf(120_000L, dur)
                                val deltaMs = ((dx / width) * maxSwipeMs).toLong()
                                swipeTargetPosition = (swipeStartPosition + deltaMs).coerceIn(0L, dur)
                                val diff = swipeTargetPosition - swipeStartPosition
                                val diffStr = (if (diff >= 0) "+" else "") + FormatUtils.formatDuration(diff)
                                showCenterHud(
                                    "${FormatUtils.formatDurationWithMs(swipeTargetPosition)} / ${FormatUtils.formatDuration(dur)}\n$diffStr"
                                )
                                binding.tvCurrentTime.text = FormatUtils.formatDuration(swipeTargetPosition)
                                binding.seekBar.progress = ((swipeTargetPosition * SEEKBAR_MAX) / dur).toInt()
                                    .coerceIn(0, SEEKBAR_MAX.toInt())
                                requestScrubSeek(swipeTargetPosition)
                            }
                        }

                        SwipeMode.BRIGHTNESS -> {
                            val h = binding.gestureLayer.height.coerceAtLeast(1)
                            val delta = -dy / (h * 0.65f)
                            val newBright = (swipeStartBrightness + delta).coerceIn(0.01f, 1.0f)
                            val lp = window.attributes
                            lp.screenBrightness = newBright
                            window.attributes = lp
                            showCenterHud(getString(R.string.brightness_hud, (newBright * 100).toInt()))
                        }

                        SwipeMode.VOLUME -> {
                            val h = binding.gestureLayer.height.coerceAtLeast(1)
                            val delta = -(event.y - lastPanY) / (h * 0.65f) * maxVolume
                            lastPanY = event.y
                            swipeVolumeFloat = (swipeVolumeFloat + delta).coerceIn(0f, maxVolume.toFloat())
                            val volInt = swipeVolumeFloat.toInt()
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volInt, 0)
                            val pct = ((volInt.toFloat() / maxVolume) * 100).toInt()
                            showCenterHud(getString(R.string.volume_hud, pct))
                        }

                        SwipeMode.NONE -> {}
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isLongPressSpeed) {
                        isLongPressSpeed = false
                        player?.setPlaybackSpeed(normalSpeed)
                        binding.tvSpeedBadge.visibility = View.GONE
                    }
                    if (swipeMode == SwipeMode.SEEK) {
                        finishScrubSeek(swipeTargetPosition)
                        if (wasPlayingBeforeSeek) {
                            wasPlayingBeforeSeek = false
                            player?.play()
                        }
                        updatePlayPauseIcon(player?.isPlaying == true)
                    }
                    swipeMode = SwipeMode.NONE
                }
            }
            true
        }
    }

    private fun getVideoSurface(): View? = binding.playerView.videoSurfaceView

    private fun ensureUnclipped(target: View) {
        var p: ViewParent? = target.parent
        while (p is ViewGroup) {
            if (p.clipChildren) p.clipChildren = false
            if (p.clipToPadding) p.clipToPadding = false
            if (p.id == binding.rootContainer.id) break
            p = p.parent
        }
    }

    private fun canPan(target: View): Boolean {
        if (scaleFactor > 1.02f) return true
        val pw = binding.playerView.width
        val ph = binding.playerView.height
        if (pw <= 0 || ph <= 0) return false
        return target.width * scaleFactor > pw + 4f ||
            target.height * scaleFactor > ph + 4f
    }

    private fun updateResetZoomButton() {
        val visible = scaleFactor > 1.02f || abs(transX) > 4f || abs(transY) > 4f
        binding.btnResetZoom.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun clampTranslation(target: View) {
        val viewW = binding.playerView.width.toFloat()
        val viewH = binding.playerView.height.toFloat()
        if (viewW <= 0f || viewH <= 0f || target.width <= 0 || target.height <= 0) return

        val scaledW = target.width * scaleFactor
        val scaledH = target.height * scaleFactor

        val maxTx = when {
            scaledW > viewW -> (scaledW - viewW) / 2f + 120f
            scaleFactor > 1.02f -> (viewW - scaledW) / 2f
            else -> 0f
        }
        val maxTy = when {
            scaledH > viewH -> (scaledH - viewH) / 2f + 120f
            scaleFactor > 1.02f -> (viewH - scaledH) / 2f
            else -> 0f
        }
        transX = transX.coerceIn(-maxTx, maxTx)
        transY = transY.coerceIn(-maxTy, maxTy)
    }

    private fun applyTransform(target: View) {
        target.scaleX = scaleFactor
        target.scaleY = scaleFactor
        target.translationX = transX
        target.translationY = transY
    }

    private fun resetZoom(animated: Boolean) {
        scaleFactor = 1.0f
        transX = 0f
        transY = 0f
        binding.btnResetZoom.visibility = View.GONE
        val target = getVideoSurface() ?: return
        if (!animated) {
            applyTransform(target)
            return
        }
        val animSet = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(target, View.SCALE_X, target.scaleX, 1f),
                ObjectAnimator.ofFloat(target, View.SCALE_Y, target.scaleY, 1f),
                ObjectAnimator.ofFloat(target, View.TRANSLATION_X, target.translationX, 0f),
                ObjectAnimator.ofFloat(target, View.TRANSLATION_Y, target.translationY, 0f)
            )
            duration = 220
            interpolator = DecelerateInterpolator()
        }
        animSet.start()
    }

    private fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            if (p.playbackState == Player.STATE_ENDED) {
                p.seekTo(0)
            }
            p.play()
        }
    }

    private fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val dur = p.duration.coerceAtLeast(0L)
        val target = if (dur > 0) {
            (p.currentPosition + deltaMs).coerceIn(0L, dur)
        } else {
            (p.currentPosition + deltaMs).coerceAtLeast(0L)
        }
        p.seekTo(target)
        updateProgress()
    }

    private fun updatePlayPauseIcon(isPlaying: Boolean) {
        binding.btnPlayPause.setImageResource(
            if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        binding.btnPlayPause.contentDescription = getString(
            if (isPlaying) R.string.pause else R.string.play
        )
    }

    private fun requestScrubSeek(targetMs: Long) {
        pendingScrubMs = targetMs
        if (targetMs == lastDispatchedScrubMs) return
        val now = SystemClock.uptimeMillis()
        val elapsed = now - lastScrubDispatchTime
        if (elapsed >= SCRUB_MIN_INTERVAL_MS) {
            handler.removeCallbacks(flushScrubRunnable)
            scrubFlushScheduled = false
            dispatchScrubSeek(targetMs)
        } else if (!scrubFlushScheduled) {
            // Coalesce rapid drag events and always seek to the latest position.
            scrubFlushScheduled = true
            handler.postDelayed(flushScrubRunnable, SCRUB_MIN_INTERVAL_MS - elapsed)
        }
    }

    private fun dispatchScrubSeek(targetMs: Long) {
        val p = player ?: return
        lastDispatchedScrubMs = targetMs
        lastScrubDispatchTime = SystemClock.uptimeMillis()
        p.seekTo(targetMs)
    }

    private fun finishScrubSeek(targetMs: Long) {
        handler.removeCallbacks(flushScrubRunnable)
        scrubFlushScheduled = false
        val shouldSeek = targetMs != lastDispatchedScrubMs
        pendingScrubMs = -1L
        lastDispatchedScrubMs = -1L
        lastScrubDispatchTime = 0L
        if (shouldSeek) {
            player?.seekTo(targetMs)
        }
    }

    private fun updateProgress() {
        val p = player ?: return
        if (isUserSeeking || swipeMode == SwipeMode.SEEK) return
        val dur = p.duration.coerceAtLeast(0L)
        val pos = p.currentPosition.coerceAtLeast(0L)
        binding.tvCurrentTime.text = FormatUtils.formatDuration(pos)
        binding.tvTotalTime.text = FormatUtils.formatDuration(dur)
        if (dur > 0) {
            binding.seekBar.progress = ((pos * SEEKBAR_MAX) / dur).toInt().coerceIn(0, SEEKBAR_MAX.toInt())
        } else {
            binding.seekBar.progress = 0
        }
    }

    private fun toggleControls() {
        if (controlsVisible) hideControls() else showControls()
    }

    private fun showControls() {
        if (isInPip) return
        controlsVisible = true
        binding.controlsOverlay.animate().cancel()
        binding.controlsOverlay.visibility = View.VISIBLE
        binding.controlsOverlay.animate().alpha(1f).setDuration(150).start()
        scheduleAutoHide()
    }

    private fun hideControls() {
        controlsVisible = false
        handler.removeCallbacks(hideControlsRunnable)
        binding.controlsOverlay.animate().cancel()
        binding.controlsOverlay.animate().alpha(0f).setDuration(180).withEndAction {
            if (!controlsVisible) binding.controlsOverlay.visibility = View.GONE
        }.start()
    }

    private fun hideTransientOverlays() {
        handler.removeCallbacks(hideHudRunnable)
        handler.removeCallbacks(hideDoubleTapLeftRunnable)
        handler.removeCallbacks(hideDoubleTapRightRunnable)
        handler.removeCallbacks(hideUnlockRunnable)
        binding.tvCenterHud.animate().cancel()
        binding.tvCenterHud.visibility = View.GONE
        binding.tvCenterHud.alpha = 1f
        binding.tvDoubleTapLeft.visibility = View.GONE
        binding.tvDoubleTapRight.visibility = View.GONE
        binding.tvSpeedBadge.visibility = View.GONE
        binding.btnUnlockFloating.visibility = View.GONE
    }

    private fun scheduleAutoHide() {
        handler.removeCallbacks(hideControlsRunnable)
        if (player?.isPlaying == true && !isUserSeeking && !isInPip) {
            handler.postDelayed(hideControlsRunnable, AUTO_HIDE_DELAY_MS)
        }
    }

    private fun setLocked(locked: Boolean) {
        isLocked = locked
        if (locked) {
            hideControls()
            binding.btnUnlockFloating.visibility = View.VISIBLE
            handler.removeCallbacks(hideUnlockRunnable)
            handler.postDelayed(hideUnlockRunnable, 2000)
            showCenterHud(getString(R.string.locked_hint))
        } else {
            binding.btnUnlockFloating.visibility = View.GONE
            showControls()
            showCenterHud(getString(R.string.unlocked_hint))
        }
    }

    private fun toggleFloatingUnlock() {
        if (binding.btnUnlockFloating.visibility == View.VISIBLE) {
            binding.btnUnlockFloating.visibility = View.GONE
        } else {
            binding.btnUnlockFloating.visibility = View.VISIBLE
            handler.removeCallbacks(hideUnlockRunnable)
            handler.postDelayed(hideUnlockRunnable, 2500)
        }
    }

    private fun showCenterHud(text: String) {
        if (isInPip) return
        handler.removeCallbacks(hideHudRunnable)
        binding.tvCenterHud.animate().cancel()
        binding.tvCenterHud.alpha = 1f
        binding.tvCenterHud.text = text
        binding.tvCenterHud.visibility = View.VISIBLE
        handler.postDelayed(hideHudRunnable, 900)
    }

    private fun showDoubleTapFeedback(side: Int, accumMs: Long) {
        if (isInPip) return
        val sec = (accumMs / 1000).toInt()
        if (side < 0) {
            handler.removeCallbacks(hideDoubleTapLeftRunnable)
            binding.tvDoubleTapLeft.text = "-${sec}s"
            binding.tvDoubleTapLeft.visibility = View.VISIBLE
            handler.postDelayed(hideDoubleTapLeftRunnable, 650)
        } else {
            handler.removeCallbacks(hideDoubleTapRightRunnable)
            binding.tvDoubleTapRight.text = "+${sec}s"
            binding.tvDoubleTapRight.visibility = View.VISIBLE
            handler.postDelayed(hideDoubleTapRightRunnable, 650)
        }
    }

    private fun saveCurrentPosition() {
        val uri = currentUri ?: return
        val p = player ?: return
        val dur = p.duration
        val pos = p.currentPosition
        if (dur > 0 && pos > 2000L && pos < dur - 3000L) {
            savePosition(uri, pos)
        } else if (dur > 0 && pos >= dur - 3000L) {
            savePosition(uri, 0L)
        }
    }

    private fun savePosition(uri: Uri, posMs: Long) {
        getSharedPreferences(PREFS_POSITIONS, MODE_PRIVATE)
            .edit()
            .putLong(uri.toString(), posMs)
            .apply()
    }

    private fun getSavedPosition(uri: Uri): Long {
        return getSharedPreferences(PREFS_POSITIONS, MODE_PRIVATE)
            .getLong(uri.toString(), 0L)
    }

    private fun enterPipIfPossible() {
        if (isFinishing || isDestroyed || isInPip || isLocked) return
        if (player?.isPlaying != true) return
        val ratio = if (lastVideoWidth > 0 && lastVideoHeight > 0) {
            Rational(lastVideoWidth, lastVideoHeight)
        } else {
            Rational(16, 9)
        }
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(ratio)
            .build()
        try {
            enterPictureInPictureMode(params)
        } catch (_: Exception) {
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterPipIfPossible()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPip = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            if (isLocked) {
                isLocked = false
            }
            controlsVisible = false
            handler.removeCallbacks(hideControlsRunnable)
            binding.controlsOverlay.animate().cancel()
            binding.controlsOverlay.visibility = View.GONE
            hideTransientOverlays()
        } else {
            updateResetZoomButton()
            showControls()
            startProgressLoop()
            updateProgress()
        }
    }

    override fun onResume() {
        super.onResume()
        if (player != null) startProgressLoop()
    }

    override fun onPause() {
        super.onPause()
        saveCurrentPosition()
        if (!isInPictureInPictureMode && !isInPip) {
            player?.pause()
        }
        stopProgressLoop()
    }

    override fun onDestroy() {
        stopProgressLoop()
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        super.onDestroy()
    }

    private fun releasePlayer() {
        stopProgressLoop()
        handler.removeCallbacks(flushScrubRunnable)
        handler.removeCallbacks(hideControlsRunnable)
        scrubFlushScheduled = false
        pendingScrubMs = -1L
        lastDispatchedScrubMs = -1L
        lastScrubDispatchTime = 0L
        wasPlayingBeforeSeek = false
        isLongPressSpeed = false
        binding.playerView.player = null
        player?.release()
        player = null
    }
}
