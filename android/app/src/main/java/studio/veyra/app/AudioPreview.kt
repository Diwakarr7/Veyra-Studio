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
    private var aligned = false
    private var driftSince = -1L
    private var corrections = 0
    private var rate = 1f
    private var stalled = false
    private var lastRateChange = 0L
    private var preparedTarget = -1L
    private var prepareEnd = 0L
    private var seekTarget = -1L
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
        ready = false; seeking = false; ended = false; aligned = false; driftSince = -1L; stalled = false; rate = 1f; lastRateChange = 0; preparedTarget = -1; seekTarget = -1
        try { old?.release() } catch (_: Exception) {}
    }

    fun stop() {
        releasePlayer(); key = null; lastVideo = -1; lastAdvance = 0; corrections = 0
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
                if (try { p.trackInfo.none { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO } } catch (_: Exception) { false }) {
                    releasePlayer(); status = "Source has no audio"; return@setOnPreparedListener
                }
                ready = true; status = "Audio ready"
                primePrepared(p)
            }
            p.setOnSeekCompleteListener { if (player === p) { seeking = false; primePrepared(p) } }
            p.setOnCompletionListener { if (player === p) { ended = true; status = "Source audio ended" } }
            p.setOnErrorListener { _, what, extra ->
                if (player === p) { releasePlayer(); status = "Audio unavailable ($what/$extra)" }
                true
            }
            p.prepareAsync()
        } catch (e: Exception) { releasePlayer(); status = "Audio unavailable: " + e.javaClass.simpleName }
    }

    /** Prepare/seek audio without starting it. Safe while video decoder is warming up. */
    fun prepare(uri: String, segment: String, ptsUs: Long, endUs: Long) {
        if (ptsUs < 0 || ptsUs >= endUs) return
        if (key != segment) open(uri, segment)
        val p = player ?: return
        pause()
        preparedTarget = ptsUs / 1000
        prepareEnd = endUs
        aligned = false
        lastVideo = -1; driftSince = -1; stalled = false
        if (ready && !seeking) primePrepared(p)
    }
    private fun primePrepared(p: MediaPlayer) {
        if (preparedTarget < 0 || seeking || player !== p || !ready) return
        val desired = preparedTarget
        try {
            if (desired * 1000 >= prepareEnd) { preparedTarget = -1; return }
            if (seekTarget != desired && kotlin.math.abs(p.currentPosition.toLong()-desired)>40) {
                seeking=true; seekTarget=desired; lastSeek=SystemClock.elapsedRealtime()
                p.seekTo(desired,MediaPlayer.SEEK_CLOSEST)
                return
            }
            preparedTarget=-1; seekTarget=-1; aligned=true
        } catch(e:Exception) { seeking=false; preparedTarget=-1; seekTarget=-1; aligned=false; status="Audio prepare seek unavailable" }
    }
    /** Recheck alignment on explicit resume, not on every frame. */
    fun resumeAlignment() { aligned=false; lastVideo=-1; driftSince=-1; stalled=false }

    // Small drift is corrected without stopping the audio stream. Some codecs reject
    // PlaybackParams; in that case retain normal speed and use rare hard correction.
    private fun adjustRate(p: MediaPlayer, wanted: Float, now: Long) {
        if (abs(rate-wanted)<0.005f || now-lastRateChange<500) return
        lastRateChange=now
        try {
            p.playbackParams = p.playbackParams.setSpeed(wanted).setPitch(1f)
            rate=wanted
        } catch (_: Exception) {}
    }

    /** Call on the main looper with the currently presented source timestamp. */
    fun sync(uri: String, segment: String, ptsUs: Long, endUs: Long) {
        if (ptsUs < 0 || endUs <= ptsUs || blocked) { pause(); return }
        if (key != segment) open(uri, segment)
        val now = SystemClock.elapsedRealtime()
        if (ptsUs != lastVideo) { lastVideo = ptsUs; lastAdvance = now }
        if (!ready || seeking || ended || preparedTarget >= 0) return
        val p = player ?: return
        try {
            // A brief missed video frame must not repeatedly interrupt audio.
            if (now - lastAdvance > 1200) {
                if (!stalled) { pause(); stalled = true; driftSince = -1; status = "Audio waiting for video" }
                return
            }
            val desired = ptsUs / 1000
            val actual = p.currentPosition.toLong()
            val drift = actual - desired
            if (endUs - ptsUs <= 30_000 || actual * 1000 >= endUs) { pause(); return }
            val needsInitialSeek = (!aligned || stalled) && abs(drift) > 80
            if (abs(drift) > 650) { if (driftSince < 0) driftSince = now } else driftSince = -1
            val sustained = driftSince >= 0 && now - driftSince >= 1500 && now - lastSeek >= 5000
            if (needsInitialSeek || sustained) {
                pause(); seeking = true; lastSeek = now; aligned = true; stalled = false; driftSince = -1; corrections++
                p.seekTo(desired, MediaPlayer.SEEK_CLOSEST)
                return
            }
            aligned = true; stalled = false
            if (!focus) {
                focus = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (!focus) { blocked = true; status = "Audio focus unavailable"; return }
            }
            if (!p.isPlaying) p.start()
            val wanted = when { drift > 80 -> 0.97f; drift < -80 -> 1.03f; abs(drift) < 45 -> 1f; else -> rate }
            adjustRate(p, wanted, now)
            status = "Source audio · drift ${drift}ms · seeks $corrections · speed ${rate}x"
        } catch (e: Exception) { releasePlayer(); status = "Audio unavailable: " + e.javaClass.simpleName }
    }
}
