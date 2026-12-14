package studio.veyra.app

import android.content.Context
import android.graphics.ImageFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** One immutable batch; YUV copies are bounded by two 1080p sources. */
class CompositeFrame(
    @JvmField val width: Int, @JvmField val height: Int, @JvmField val pts: Long,
    @JvmField val description: String, @JvmField val planes: Array<ByteArray>,
    @JvmField val layerCount: Int
)

/** Each active clip owns its decoder on the same serial worker, with one lookahead frame. */
private class LayerDecoder(context: Context, uri: Uri, seek: Long, private val input: Long, private val out: Long) : AutoCloseable {
    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private lateinit var format: MediaFormat
    private var inputEnd = false
    private var outputEnd = false
    private var previous: VideoFrame? = null
    private var next: VideoFrame? = null
    private var lastTarget = -1L

    init {
        try {
            extractor.setDataSource(context, uri, null)
            var track = -1
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                if (candidate.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    format = candidate; track = i; break
                }
            }
            if (track < 0) throw IOException("Missing video track")
            val w = format.getInteger(MediaFormat.KEY_WIDTH)
            val h = format.getInteger(MediaFormat.KEY_HEIGHT)
            require(w in 1..1920 && h in 1..1920 && w.toLong()*h <= 2_073_600L) { "Live layers support up to 1080p sources" }
            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw IOException("Missing video MIME")
            extractor.selectTrack(track)
            extractor.seekTo(seek, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
        } catch (e: Exception) { close(); throw e }
    }

    private fun pull(cancel: AtomicBoolean): VideoFrame? {
        if (outputEnd) return null
        val c = codec ?: throw IOException("Decoder closed")
        val info = MediaCodec.BufferInfo()
        val deadline = System.nanoTime() + 8_000_000_000L
        while (!outputEnd && System.nanoTime() < deadline) {
            if (cancel.get()) throw CancellationException()
            if (!inputEnd) {
                val i = c.dequeueInputBuffer(2000)
                if (i >= 0) {
                    val buffer = c.getInputBuffer(i) ?: throw IOException("Missing decoder input")
                    buffer.clear()
                    if (android.os.Build.VERSION.SDK_INT >= 28 && extractor.sampleSize > buffer.capacity()) throw IOException("Encoded sample too large")
                    val n = extractor.readSampleData(buffer, 0)
                    if (n < 0) {
                        c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEnd = true
                    } else {
                        if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0) throw IOException("Encrypted source")
                        c.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance()
                    }
                }
            }
            val index = c.dequeueOutputBuffer(info, 2000)
            if (index >= 0) {
                try {
                    outputEnd = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val pts = info.presentationTimeUs
                        if (pts >= out) { outputEnd = true; return null }
                        if (pts >= input) {
                            val image = c.getOutputImage(index) ?: throw IOException("Missing YUV image")
                            image.use {
                                val crop = image.cropRect
                                if (image.format != ImageFormat.YUV_420_888 || crop.width() !in 1..1920 || crop.height() !in 1..1920 || crop.width().toLong()*crop.height()>2_073_600L)
                                    throw IOException("Unsupported live YUV output")
                                return VideoFrame.copy(image, c.outputFormat, format, pts)
                            }
                        }
                    }
                } finally { c.releaseOutputBuffer(index, false) }
            }
        }
        if (cancel.get()) throw CancellationException()
        if (outputEnd) return null
        throw IOException("Layer decoder timed out")
    }

    /** Hold the latest sample at/before target, or the first in-range sample for initial preroll. */
    fun at(target: Long, cancel: AtomicBoolean): VideoFrame {
        require(target in input until out && target >= lastTarget) { "Non-monotonic layer request" }
        lastTarget = target
        while (true) {
            val f = next ?: pull(cancel) ?: break
            if (f.pts > target) { next = f; break }
            previous = f; next = null
        }
        return previous ?: next ?: throw IOException("No video frame inside trim range")
    }
    override fun close() {
        val c = codec; codec = null
        try { c?.stop() } catch (_: Exception) {}
        try { c?.release() } catch (_: Exception) {}
        try { extractor.release() } catch (_: Exception) {}
        previous = null; next = null
    }
}

/** Rational project frame schedule from a Rust-validated immutable clip plan. */
object CompositePlayback {
    private data class Clip(val id: Long, val uri: Uri, val start: Long, val duration: Long, val input: Long, val style: JSONObject)
    private fun time(frame: Long, num: Long, den: Long): Long =
        BigInteger.valueOf(frame).multiply(BigInteger.valueOf(1_000_000L))
            .multiply(BigInteger.valueOf(den)).divide(BigInteger.valueOf(num)).longValueExact()
    @JvmStatic @Throws(Exception::class)
    fun stream(context: Context, plan: JSONObject, seekUs: Long, play: Boolean, session: PlaybackSession, target: VulkanPreview) {
        frames(context,plan,seekUs,session.cancel,{session.awaitRunning()}) { frame ->
            session.offerComposite(frame,target,play);play
        }
        session.drain(target)
    }
    internal fun frames(context:Context,plan:JSONObject,seekUs:Long,cancel:AtomicBoolean,before:()->Unit,sink:(CompositeFrame)->Boolean) {
        val num = plan.getLong("fps_num"); val den = plan.getLong("fps_den")
        val duration = plan.getLong("duration_frames")
        val width = plan.getInt("width"); val height = plan.getInt("height")
        require(num > 0 && den > 0 && duration > 0)
        val raw = plan.getJSONArray("clips")
        val clips = (0 until raw.length()).map { i -> raw.getJSONObject(i).let {
            Clip(it.getLong("id"), Uri.parse(it.getString("uri")), it.getLong("start"), it.getLong("duration"), it.getLong("source_in"), it.getJSONObject("style"))
        } }
        var low = 0L; var high = duration - 1
        while (low < high) { val mid = low + (high-low+1)/2; if (time(mid,num,den)<=seekUs) low=mid else high=mid-1 }
        var frame = low
        val decoders = LinkedHashMap<Long,LayerDecoder>()
        try {
            while (frame < duration) {
                if(cancel.get())throw CancellationException();before()
                val active = clips.filter { frame >= it.start && frame-it.start < it.duration }
                require(active.size <= 2) { "Too many active layers" }
                val activeIds = active.map { it.id }.toSet()
                for (id in decoders.keys.toList()) if (id !in activeIds) decoders.remove(id)?.close()
                val descriptors = JSONArray(); val planes = ArrayList<ByteArray>(active.size*3)
                for (clip in active) {
                    if (cancel.get()) throw CancellationException()
                    val sourceIn = time(clip.input,num,den)
                    val sourceOut = time(Math.addExact(clip.input,clip.duration),num,den)
                    val source = time(Math.addExact(clip.input,frame-clip.start),num,den)
                    val decoder = decoders[clip.id] ?: LayerDecoder(context,clip.uri,source,sourceIn,sourceOut).also { decoders[clip.id]=it }
                    val f = decoder.at(source,cancel)
                    descriptors.put(JSONObject().put("width",f.w).put("height",f.h).put("rotation",f.rotation)
                        .put("standard",f.standard).put("range",f.range).put("style",clip.style))
                    planes.add(f.y ?: throw IOException("Missing Y plane"));planes.add(f.u ?: throw IOException("Missing U plane"));planes.add(f.v ?: throw IOException("Missing V plane"))
                }
                if (!sink(CompositeFrame(width,height,time(frame,num,den),descriptors.toString(),planes.toTypedArray(),active.size))) break
                frame++
            }
        } finally { for (decoder in decoders.values) decoder.close() }
    }
}
