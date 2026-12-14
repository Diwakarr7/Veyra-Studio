package studio.veyra.app

import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Serialized native preview worker; no CPU pixel readback. */
class VulkanPreview(private val view: SurfaceView, private val status: TextView) : SurfaceHolder.Callback {
    private external fun nativeOpen(surface: Surface, width: Int, height: Int): String?
    private external fun nativeFrame(width: Int, height: Int): Long
    private external fun nativeClose()
    private external fun nativeUpload(w: Int, h: Int, rotation: Int, standard: Int, range: Int, y: ByteArray?, u: ByteArray?, v: ByteArray?): String?
    private external fun nativeClear()
    private external fun nativeUploadFrame(id: Long): String?
    private external fun nativeUploadComposite(w: Int, h: Int, description: String, planes: Array<ByteArray>): String?

    companion object {
        private val worker = Executors.newSingleThreadScheduledExecutor()
    }
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var backendName = "Kotlin MediaCodec"
    @Volatile private var detail = "Select a video and press Play to test native decoding."
    @Volatile private var selected: Any? = null
    @Volatile private var uploaded: Any? = null
    @Volatile private var presented: Any? = null
    @Volatile private var presentedPts = -1L
    @Volatile private var playing = false
    @Volatile private var held = false
    @Volatile private var renderFailed = false
    @Volatile private var generation = 0
    @Volatile private var width = 0
    @Volatile private var height = 0
    @Volatile private var enabled = true
    @Volatile private var available = false
    @Volatile private var metricFrames = 0L
    @Volatile private var metricFirstNs = 0L
    @Volatile private var metricLastNs = 0L
    @Volatile private var metricUploadNs = 0L
    @Volatile private var metricUploads = 0L
    private var lastStatusNs = 0L

    init { view.holder.addCallback(this) }
    private fun pts(frame: Any): Long = when (frame) {
        is CompositeFrame -> frame.pts
        is VideoFrame -> frame.pts
        else -> error("Unknown preview frame")
    }
    fun setBackend(value: String) { backendName = value }
    fun setDecoderDiagnostic(value: String) { detail = value }
    fun decoderDiagnostic(): String = detail
    fun position(): Long = presentedPts
    fun failed(): Boolean = renderFailed
    fun holdPresentation(value: Boolean) { held = value }
    fun setPlaying(value: Boolean) {
        if (value && !playing) {
            metricFrames = 0; metricFirstNs = 0; metricLastNs = 0; metricUploadNs = 0; metricUploads = 0
        }
        playing = value
    }
    fun performanceSummary(): String {
        val n = metricFrames
        val span = metricLastNs - metricFirstNs
        val fps = if (span > 0) String.format(Locale.ROOT, "%.2f", (n-1)*1e9/span) else "N/A"
        val uploads = metricUploads
        val mean = if (uploads > 0) String.format(Locale.ROOT, "%.2f", metricUploadNs/1e6/uploads) else "N/A"
        return "Presented video frames: $n\nObserved FPS (active segment, approximate): $fps\nMean upload call ms: $mean\nLast presented PTS (µs): $presentedPts\n$detail"
    }
    fun pending(): Boolean { val f = selected; return f != null && f !== presented }
    fun hasFrame(): Boolean = selected != null
    fun showFrame(frame: VideoFrame) { renderFailed = false; selected = frame }
    fun showComposite(frame: CompositeFrame) { renderFailed = false; selected = frame }
    fun clearFrame() { held = false; selected = null; presented = null; presentedPts = -1; playing = false }

    override fun surfaceCreated(holder: SurfaceHolder) { available = true }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
        width = w; height = h; available = true
        if (enabled) restart()
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) { available = false; stop() }
    fun pause() { enabled = false; stop() }
    fun resume() { enabled = true; if (available && width > 0 && height > 0) restart() }
    fun dispose() { enabled = false; available = false; view.holder.removeCallback(this); stop() }
    private fun stop() { generation++; worker.execute { nativeClose() } }
    private fun message(token: Int, text: String) { ui.post { if (token == generation) status.text = text } }
    private fun restart() {
        val token = ++generation
        val surface = view.holder.surface
        worker.execute {
            nativeClose(); uploaded = null; presented = null; renderFailed = false
            if (token != generation || !enabled || !available || !surface.isValid) return@execute
            val result = nativeOpen(surface, width, height)
            if (token != generation) { nativeClose(); return@execute }
            if (result == null || !result.startsWith("OK:")) {
                renderFailed = true; message(token, "Preview unavailable: $result"); nativeClose(); return@execute
            }
            lastStatusNs = 0
            message(token, "$result · target 30 FPS")
            tick(token, System.nanoTime(), 0)
        }
    }
    private fun tick(token: Int, started: Long, previous: Long) {
        if (token != generation || !enabled || !available) return
        val begin = System.nanoTime()
        if (held) {
            worker.schedule({ tick(token, started, previous) }, 10, TimeUnit.MILLISECONDS)
            return
        }
        val wanted = selected
        if (wanted !== uploaded) {
            if (wanted == null) {
                nativeClear(); uploaded = null
            } else {
                val uploadStart = System.nanoTime()
                val result = when (wanted) {
                    is CompositeFrame -> nativeUploadComposite(wanted.width, wanted.height, wanted.description, wanted.planes)
                    is VideoFrame -> if (wanted.nativeId != 0L) nativeUploadFrame(wanted.nativeId)
                        else nativeUpload(wanted.w, wanted.h, wanted.rotation, wanted.standard, wanted.range, wanted.y, wanted.u, wanted.v)
                    else -> "Unknown preview frame"
                }
                if (result != "OK") {
                    renderFailed = true; selected = null; uploaded = null; presented = null
                    nativeClear(); message(token, "Video upload failed: $result")
                    worker.schedule({ tick(token, started, previous) }, 1000, TimeUnit.MILLISECONDS)
                    return
                }
                if (playing) { metricUploadNs += System.nanoTime()-uploadStart; metricUploads++ }
                uploaded = wanted
            }
        }
        val current = uploaded
        if (current != null && current === wanted && presented === current && previous > 0) {
            worker.schedule({ tick(token, started, previous) }, if (playing) 5L else 25L, TimeUnit.MILLISECONDS)
            return
        }
        val frames = nativeFrame(width, height)
        if (frames < 0) {
            renderFailed = true
            message(token, "Vulkan presentation failed. Leave and reopen Edit to retry.")
            nativeClose(); return
        }
        val elapsed = System.nanoTime()-started
        if (current != null && current === selected && frames > previous) {
            presentedPts = pts(current); presented = current
            if (playing) {
                val now = System.nanoTime()
                if (metricFrames == 0L) metricFirstNs = now
                metricLastNs = now; metricFrames++
            }
            if (System.nanoTime()-lastStatusNs >= 250_000_000L || !playing) {
                lastStatusNs = System.nanoTime()
                when (current) {
                    is CompositeFrame -> message(token, "Vulkan composition · ${current.layerCount} layers · PTS ${current.pts} µs · silent preview")
                    is VideoFrame -> message(token, "Vulkan video frame · ${current.w} × ${current.h} · PTS ${current.pts} µs · ${if (playing) "playing" else "paused"} · $backendName")
                }
            }
        } else if (frames == 1L || frames/30 > previous/30) {
            val fps = frames*1e9/elapsed.coerceAtLeast(1)
            message(token, String.format(Locale.ROOT, "Vulkan live preview · %d frames · %.1f FPS", frames, fps))
        }
        val interval = if (uploaded != null) (if (playing) 5_000_000L else 25_000_000L) else 33_333_333L
        val delay = (interval-(System.nanoTime()-begin)).coerceAtLeast(0)
        worker.schedule({ tick(token, started, frames) }, delay, TimeUnit.NANOSECONDS)
    }
}
