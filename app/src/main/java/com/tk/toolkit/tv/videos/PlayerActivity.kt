package com.tk.toolkit.tv.videos

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Toolkit's video player. It decodes with the TV's own decoders, like the TV's player (smooth),
 * adds FFmpeg for the audio formats the TV lacks (DTS, TrueHD…), reads the PC's shared folder
 * directly, and hands the file to VLC when the TV can't decode the picture or the file.
 *
 * Remote, controls hidden: OK pause/play, ◀ −10 s, ▶ +30 s, ▲▼ show the controls (subtitles
 * and audio tracks are in them). Back closes the controls, then the player.
 */
class PlayerActivity : ComponentActivity() {

    private lateinit var playerView: PlayerView
    private lateinit var message: TextView
    private lateinit var videoUri: Uri
    private var player: ExoPlayer? = null
    private val prefs by lazy { VideoPrefs(this) }
    private var server: SmbServer? = null
    private var title = ""

    /** Key whose press was handled here, so its release doesn't reach the controls either. */
    private var handledKey: Int? = null
    private var failed = false
    private var handedToVlc = false
    private val hideMessage = Runnable { message.visibility = View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        if (uri == null) {
            finish()
            return
        }
        videoUri = uri
        server = prefs.server
        title = intent.getStringExtra(EXTRA_TITLE) ?: Uri.decode(uri.lastPathSegment.orEmpty()).substringAfterLast('/')

        playerView = PlayerView(this).apply {
            setShowSubtitleButton(true)
            setShowNextButton(false)
            setShowPreviousButton(false)
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            setKeepContentOnPlayerReset(true)
            controllerShowTimeoutMs = CONTROLS_TIMEOUT_MS
            subtitleView?.apply {
                // Readable from the couch: white with a black outline, a bit larger than usual.
                setApplyEmbeddedFontSizes(false)
                setStyle(
                    CaptionStyleCompat(
                        Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT,
                        CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null,
                    )
                )
                setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * 1.15f)
            }
        }
        val density = resources.displayMetrics.density
        message = TextView(this).apply {
            textSize = 20f
            setTextColor(Color.WHITE)
            setBackgroundColor(0xC0000000.toInt())
            val pad = (16 * density).toInt()
            setPadding(pad * 2, pad, pad * 2, pad)
            visibility = View.GONE
        }
        setContentView(
            FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(playerView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(
                    message,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START,
                    ).apply { setMargins((48 * density).toInt(), (32 * density).toInt(), (48 * density).toInt(), 0) },
                )
            }
        )
        onBackPressedDispatcher.addCallback(this) {
            if (playerView.isControllerFullyVisible) playerView.hideController() else finish()
        }
        start()
    }

    private fun start() {
        val platform = DefaultDataSource.Factory(this)
        val smb = server
        val dataSources = DataSource.Factory {
            VideoDataSource(smb?.let(::SmbDataSource), platform.createDataSource())
        }
        // The TV's decoders first; FFmpeg only for audio formats they can't decode.
        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        // A deep buffer rides out Wi-Fi slowdowns; capped by memory (it lives in the app's heap).
        val bufferBytes = (Runtime.getRuntime().maxMemory() / 3).coerceAtMost(MAX_BUFFER_BYTES).toInt()
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(MIN_BUFFER_MS, MAX_BUFFER_MS, START_BUFFER_MS, REBUFFER_MS)
            .setTargetBufferBytes(bufferBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val exo = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSources))
            .setLoadControl(loadControl)
            .setSeekBackIncrementMs(SEEK_BACK_MS)
            .setSeekForwardIncrementMs(SEEK_FORWARD_MS)
            .build()
        exo.addListener(listener)
        player = exo
        playerView.player = exo
        playerView.requestFocus()

        lifecycleScope.launch {
            val subtitles = withContext(Dispatchers.IO) { externalSubtitles() }
            val item = MediaItem.Builder().setUri(videoUri).setSubtitleConfigurations(subtitles).build()
            val resume = prefs.resumePosition(videoUri.toString())
            exo.setMediaItem(item, resume)
            exo.prepare()
            exo.playWhenReady = true
            show(if (resume > 0) "$title\nReprise à ${time(resume)}" else title, TITLE_MS)
        }
    }

    /** Subtitle files next to the video whose name starts like it ("Film.fr.srt" for "Film.mkv"). */
    private fun externalSubtitles(): List<MediaItem.SubtitleConfiguration> {
        val smb = server ?: return emptyList()
        val path = Smb.pathOf(smb, videoUri) ?: return emptyList()
        val folder = path.substringBeforeLast('/', "")
        val base = path.substringAfterLast('/').substringBeforeLast('.')
        val files = runCatching { Smb.list(smb, folder) }.getOrDefault(emptyList())
            .filter { !it.isFolder && Smb.isSubtitle(it.name) && it.name.startsWith(base, ignoreCase = true) }
        return files.mapIndexed { index, entry ->
            val extension = entry.name.substringAfterLast('.').lowercase()
            val tag = entry.name.substring(base.length).substringBeforeLast('.').lowercase()
            MediaItem.SubtitleConfiguration.Builder(Smb.uriOf(smb, entry.path))
                .setMimeType(
                    when (extension) {
                        "srt" -> MimeTypes.APPLICATION_SUBRIP
                        "vtt" -> MimeTypes.TEXT_VTT
                        else -> MimeTypes.TEXT_SSA
                    }
                )
                .setLanguage(languageOf(tag))
                .setLabel(entry.name)
                // A subtitle file put next to the video is meant to be shown.
                .setSelectionFlags(if (index == 0) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }
    }

    private fun languageOf(tag: String): String? {
        val words = tag.split('.', ' ', '_', '-', '[', ']', '(', ')').filter { it.isNotEmpty() }
        return when {
            words.any { it in FRENCH_TAGS } -> "fr"
            words.any { it in ENGLISH_TAGS } -> "en"
            else -> null
        }
    }

    private val listener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            for (type in listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)) {
                val groups = tracks.groups.filter { it.type == type }
                // Only when no track of the kind plays: a file can carry one odd extra audio track.
                if (groups.isNotEmpty() && groups.none { it.isSupported(true) }) {
                    val format = groups.first().getTrackFormat(0)
                    val codec = format.codecs ?: format.sampleMimeType ?: "?"
                    val what = if (type == C.TRACK_TYPE_VIDEO) "l'image" else "le son"
                    handToVlc("La TV ne sait pas décoder $what de ce fichier ($codec)")
                    return
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            when {
                error.errorCode in UNPLAYABLE -> handToVlc("La TV ne sait pas lire ce fichier (${error.errorCodeName})")
                error.errorCode in NETWORK_ERRORS -> fail(
                    "Lecture interrompue : " + Smb.describe(error.cause ?: error) +
                        "\nSi ça arrive souvent, le Wi-Fi est trop lent pour ce fichier."
                )
                else -> fail("Erreur de lecture (${error.errorCodeName})")
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // The screen stays on while a video plays; paused, the TV's screensaver can start.
            if (isPlaying) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                prefs.saveResumePosition(videoUri.toString(), 0, 0)
                finish()
            }
        }
    }

    /** Passes the file to VLC, at the same spot, when the TV can't play it. */
    private fun handToVlc(reason: String) {
        if (handedToVlc) return
        handedToVlc = true
        val exo = player
        val position = exo?.currentPosition ?: 0L
        exo?.stop()
        val smb = server
        val target = if (smb != null && videoUri.scheme == Smb.SCHEME) Smb.uriWithLogin(smb, videoUri) else videoUri
        val vlc = Intent(Intent.ACTION_VIEW)
            .setDataAndType(target, "video/*")
            .setPackage(VLC)
            .putExtra("position", position)
            .putExtra("title", title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(vlc)
            Toast.makeText(this, "$reason : ouverture dans VLC", Toast.LENGTH_LONG).show()
            finish()
        } catch (_: ActivityNotFoundException) {
            fail("$reason.\nInstalle VLC (Google Play) pour ce genre de fichier.")
        } catch (_: SecurityException) {
            fail("$reason, et VLC refuse de l'ouvrir.")
        }
    }

    private fun fail(text: String) {
        failed = true
        show("$text\n\nOK : réessayer · Retour : quitter", 0)
    }

    private fun retry() {
        failed = false
        handedToVlc = false
        message.visibility = View.GONE
        player?.apply {
            prepare()
            playWhenReady = true
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val exo = player
        if (exo == null || !::playerView.isInitialized) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP && event.keyCode == handledKey) {
            handledKey = null
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && handle(exo, event)) {
            handledKey = event.keyCode
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** Shortcuts while the controls are hidden; with the controls shown, the arrows move between them. */
    private fun handle(exo: ExoPlayer, event: KeyEvent): Boolean {
        val ok = event.keyCode in OK_KEYS
        if (failed) {
            if (ok && event.repeatCount == 0) retry()
            return ok
        }
        if (playerView.isControllerFullyVisible) return false
        when {
            event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> seekBy(exo, -SEEK_BACK_MS)
            event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> seekBy(exo, SEEK_FORWARD_MS)
            ok -> {
                if (event.repeatCount == 0) {
                    exo.playWhenReady = !exo.playWhenReady
                    playerView.showController()
                }
            }
            else -> return false
        }
        return true
    }

    private fun seekBy(exo: ExoPlayer, deltaMs: Long) {
        val duration = exo.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        val target = (exo.currentPosition + deltaMs).coerceIn(0L, duration)
        exo.seekTo(target)
        val sign = if (deltaMs < 0) "⏪ −" else "⏩ +"
        val total = if (duration == Long.MAX_VALUE) "" else " / ${time(duration)}"
        show("$sign${abs(deltaMs) / 1000} s   ${time(target)}$total", SEEK_MESSAGE_MS)
    }

    /** Shows [text] in the corner; for [durationMs] ms, or until hidden if 0. */
    private fun show(text: String, durationMs: Long) {
        message.text = text
        message.visibility = View.VISIBLE
        message.removeCallbacks(hideMessage)
        if (durationMs > 0) message.postDelayed(hideMessage, durationMs)
    }

    private fun time(ms: Long): String {
        val seconds = ms / 1000
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    override fun onStop() {
        super.onStop()
        player?.let {
            if (!handedToVlc && it.playbackState != Player.STATE_ENDED) {
                prefs.saveResumePosition(videoUri.toString(), it.currentPosition, it.duration)
            }
            it.pause()
        }
    }

    override fun onDestroy() {
        player?.release()
        player = null
        if (::message.isInitialized) message.removeCallbacks(hideMessage)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TITLE = "title"
        private const val VLC = "org.videolan.vlc"

        private const val SEEK_BACK_MS = 10_000L
        private const val SEEK_FORWARD_MS = 30_000L
        private const val CONTROLS_TIMEOUT_MS = 4_000
        private const val TITLE_MS = 4_000L
        private const val SEEK_MESSAGE_MS = 1_500L

        private const val MIN_BUFFER_MS = 30_000
        private const val MAX_BUFFER_MS = 120_000
        private const val START_BUFFER_MS = 2_500
        private const val REBUFFER_MS = 5_000
        private const val MAX_BUFFER_BYTES = 160L * 1024 * 1024

        private val OK_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
        private val FRENCH_TAGS = setOf("fr", "fre", "fra", "french", "francais", "français", "vf", "vff", "vostfr")
        private val ENGLISH_TAGS = setOf("en", "eng", "english", "vo", "vost")

        /** The TV can't decode or read the file: VLC may. */
        private val UNPLAYABLE = setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        )

        /** Reading the file over the network failed (PC asleep, Wi-Fi dropped). */
        private val NETWORK_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        )
    }
}
