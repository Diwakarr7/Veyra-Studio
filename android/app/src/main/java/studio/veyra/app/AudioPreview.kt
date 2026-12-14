package studio.veyra.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.SystemClock
import kotlin.math.abs

/**
 * UI-thread-only source audio preview. Video presentation is the reference clock.
 * This is a compatibility preview path, not the final Rust PCM output/mixing engine.
 */
class AudioPreview(context: Context) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    private var focus = false
    private var blocked = false
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attrs).setOnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_GAIN) { focus = true; blocked = false }
            else { focus = false; blocked = true; pause() }
        }.build()
    private var player: MediaPlayer? = null
    private var key: String? = null
    private var ready = false
    private var seeking = false
    private var ended = false
    private var lastSeek = 0L
    private var lastVideo = -1L
    private var lastAdvance = 0L
    private var volume = 1f
    private var muted = false
    var status: String = "Audio idle"
        private set

    fun gain(value: Float, mute: Boolean) {
        volume = value.coerceIn(0f, 1f); muted = mute
        try { player?.setVolume(if (muted) 0f else volume, if (muted) 0f else volume) } catch (_: Exception) {}
    }

    private fun releasePlayer() {
        val old = player; player = null
        ready = false; seeking = false; ended = false
        try { old?.release() } catch (_: Exception) {}
    }

    fun stop() {
        releasePlayer(); key = null; lastVideo = -1; lastAdvance = 0
        try { manager.abandonAudioFocusRequest(request) } catch (_: Exception) {}
        focus = false; blocked = false; status = "Audio idle"
    }

    fun pause() {
        try { if (ready && player?.isPlaying == true) player?.pause() } catch (_: Exception) {}
    }

    private fun open(uri: String, segment: String) {
        releasePlayer(); key = segment; lastVideo = -1; lastSeek = 0
        val p = MediaPlayer(); player = p; status = "Preparing source audio"
        try {
            p.setAudioAttributes(attrs)
            p.setDataSource(app, Uri.parse(uri))
            p.setVolume(if (muted) 0f else volume, if (muted) 0f else volume)
            p.setOnPreparedListener {
                if (player !== p) return@setOnPreparedListener
                if (p.trackInfo.none { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO }) {
                    releasePlayer(); status = "Source has no audio"; return@setOnPreparedListener
                }
                ready = true; status = "Audio ready"
            }
            p.setOnSeekCompleteListener { if (player === p) seeking = false }
            p.setOnCompletionListener { if (player === p) { ended = true; status = "Source audio ended" } }
            p.setOnErrorListener { _, what, extra ->
                if (player === p) { releasePlayer(); status = "Audio unavailable ($what/$extra)" }
                true
            }
            p.prepareAsync()
        } catch (e: Exception) { releasePlayer(); status = "Audio unavailable: " + e.javaClass.simpleName }
    }

    /** Call on the main looper with the currently presented source timestamp. */
    fun sync(uri: String, segment: String, ptsUs: Long, endUs: Long) {
        if (ptsUs < 0 || endUs <= ptsUs || blocked) { pause(); return }
        if (key != segment) open(uri, segment)
        val now = SystemClock.elapsedRealtime()
        if (ptsUs != lastVideo) { lastVideo = ptsUs; lastAdvance = now }
        if (!ready || seeking || ended) return
        val p = player ?: return
        try {
            if (now - lastAdvance > 350) { pause(); return }
            val desired = ptsUs / 1000
            val actual = p.currentPosition.toLong()
            if (actual * 1000 >= endUs || endUs - ptsUs <= 30_000) { pause(); return }
            if (abs(actual - desired) > 250 && now - lastSeek >= 750) {
                pause(); seeking = true; lastSeek = now
                p.seekTo(desired, MediaPlayer.SEEK_CLOSEST)
                return
            }
            if (!focus) {
                focus = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (!focus) { blocked = true; status = "Audio focus unavailable"; return }
            }
            if (!p.isPlaying) p.start()
            status = "Source audio · video-clock correction"
        } catch (e: Exception) { releasePlayer(); status = "Audio unavailable: " + e.javaClass.simpleName }
    }
}
