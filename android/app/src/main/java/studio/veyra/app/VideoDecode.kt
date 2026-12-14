package studio.veyra.app

import android.content.Context
import android.net.Uri
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.graphics.ImageFormat
import android.os.Build
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import org.json.JSONArray
import org.json.JSONObject

/** Compatibility decoder: bounded CPU-readable YUV frames, independent of the playback clock. */
object VideoDecode {
    const val MAX_FRAMES = 30
    const val TIMEOUT_NS = 15_000_000_000L

    private fun rank(info: MediaCodecInfo): Int {
        if (Build.VERSION.SDK_INT >= 29)
            return if (info.isHardwareAccelerated) 0 else if (info.isSoftwareOnly) 2 else 1
        val name = info.name.lowercase(Locale.ROOT)
        return if (name.startsWith("omx.google.") || name.startsWith("c2.android.")) 2 else 1
    }
    private fun classification(info: MediaCodecInfo): String {
        if (Build.VERSION.SDK_INT >= 29)
            return if (info.isHardwareAccelerated) "Hardware accelerated" else if (info.isSoftwareOnly) "Software" else "Unclassified"
        return if (rank(info) == 2) "Likely software (name heuristic)" else "Unknown (Android API <29)"
    }
    @JvmStatic @Throws(Exception::class)
    fun run(context: Context, uri: Uri, cancel: AtomicBoolean): JSONObject =
        run(context, uri, cancel, null)

    @JvmStatic @Throws(Exception::class)
    fun run(context: Context, uri: Uri, cancel: AtomicBoolean, sink: Consumer<VideoFrame>?): JSONObject =
        decodeCandidates(context, uri, cancel, sink, 0, false)

    @JvmStatic @Throws(Exception::class)
    fun stream(context: Context, uri: Uri, cancel: AtomicBoolean, sink: Consumer<VideoFrame>, seekUs: Long, playing: Boolean): JSONObject =
        decodeCandidates(context, uri, cancel, sink, seekUs, playing)

    private fun decodeCandidates(context: Context, uri: Uri, cancel: AtomicBoolean, sink: Consumer<VideoFrame>?, seekUs: Long, playing: Boolean): JSONObject {
        val probe = MediaExtractor()
        val candidates = ArrayList<MediaCodecInfo>()
        var track = -1
        val mime: String
        try {
            probe.setDataSource(context, uri, null)
            var selected: MediaFormat? = null
            for (i in 0 until probe.trackCount) {
                val format = probe.getTrackFormat(i)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    track = i; selected = format; break
                }
            }
            val format = selected ?: throw IOException("No video track")
            mime = format.getString(MediaFormat.KEY_MIME) ?: throw IOException("Missing video MIME")
            val w = format.getInteger(MediaFormat.KEY_WIDTH)
            val h = format.getInteger(MediaFormat.KEY_HEIGHT)
            if (w <= 0 || h <= 0 || w.toLong()*h > 33_177_600L)
                throw IOException("Frame dimensions exceed diagnostic limit (8K pixels)")
            for (info in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
                if (info.isEncoder) continue
                try {
                    if (info.getCapabilitiesForType(mime).isFormatSupported(format)) candidates.add(info)
                } catch (_: IllegalArgumentException) {}
            }
        } finally { probe.release() }
        candidates.sortBy { rank(it) }
        if (candidates.isEmpty()) throw IOException("No decoder advertises support for $mime")
        val failures = ArrayList<String>()
        val deadline = System.nanoTime() + TIMEOUT_NS
        for (info in candidates) {
            if (cancel.get()) throw CancellationException()
            if (System.nanoTime() >= deadline) break
            try {
                val result = decode(context, uri, track, info, cancel, deadline, sink, seekUs, playing)
                return result.put("fallback_attempts", failures.size).put("prior_failures", JSONArray(failures))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failures.add(info.name + ": " + e.javaClass.simpleName + " " + e.message) }
        }
        throw IOException("No decoder produced readable frames: " + failures.joinToString("; "))
    }

    private fun decode(context: Context, uri: Uri, track: Int, info: MediaCodecInfo, cancel: AtomicBoolean, initialDeadline: Long,
                       sink: Consumer<VideoFrame>?, seekUs: Long, playing: Boolean): JSONObject {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var started = false
        try {
            extractor.setDataSource(context, uri, null)
            extractor.selectTrack(track)
            if (seekUs > 0) extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val format = extractor.getTrackFormat(track)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val c = MediaCodec.createByCodecName(info.name)
            codec = c
            c.configure(format, null, null, 0)
            c.start(); started = true
            var deadline = initialDeadline
            val start = System.nanoTime()
            var first = Long.MIN_VALUE
            var last = Long.MIN_VALUE
            var frames = 0
            var width = 0
            var height = 0
            var checksum = 0
            var inputEos = false
            var outputEos = false
            val bufferInfo = MediaCodec.BufferInfo()
            val limit = if (sink == null) MAX_FRAMES else 1
            while ((playing || frames < limit) && !outputEos && System.nanoTime() < deadline) {
                if (cancel.get()) throw CancellationException()
                if (!inputEos) {
                    val index = c.dequeueInputBuffer(5000)
                    if (index >= 0) {
                        val input = c.getInputBuffer(index) ?: throw IOException("Missing codec input buffer")
                        input.clear()
                        val sampleSize = if (Build.VERSION.SDK_INT >= 28) extractor.sampleSize else -1L
                        if (sampleSize > input.capacity()) throw IOException("Encoded sample exceeds codec buffer")
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            c.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0)
                                throw IOException("Encrypted media not supported")
                            c.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val out = c.dequeueOutputBuffer(bufferInfo, 5000)
                if (out >= 0) {
                    try {
                        outputEos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (bufferInfo.size > 0 && bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val image = c.getOutputImage(out) ?: throw IOException("Decoder did not expose flexible YUV output")
                            image.use {
                                if (image.format != ImageFormat.YUV_420_888) throw IOException("Decoder did not expose flexible YUV output")
                                val crop = image.cropRect
                                width = crop.width(); height = crop.height()
                                val planes = image.planes
                                if (planes.size != 3 || width <= 0 || height <= 0) throw IOException("Invalid decoded image")
                                for (p in 0..2) {
                                    val plane = planes[p]
                                    val bytes = plane.buffer
                                    val shift = if (p == 0) 0 else 1
                                    val x = (crop.left + width/2) shr shift
                                    val y = (crop.top + height/2) shr shift
                                    val offset = bytes.position().toLong() + y.toLong()*plane.rowStride + x.toLong()*plane.pixelStride
                                    if (offset < bytes.position() || offset >= bytes.limit()) throw IOException("Invalid YUV plane stride")
                                    checksum = 31*checksum + (bytes.get(offset.toInt()).toInt() and 255)
                                }
                                val pts = bufferInfo.presentationTimeUs
                                if (sink == null || pts >= seekUs) {
                                    sink?.accept(VideoFrame.copy(image, c.outputFormat, format, pts))
                                    if (playing) deadline = System.nanoTime() + TIMEOUT_NS
                                    if (frames == 0) first = pts
                                    last = pts; frames++
                                }
                            }
                        }
                    } finally { c.releaseOutputBuffer(out, false) }
                }
            }
            if (cancel.get()) throw CancellationException()
            if (frames == 0 || (!outputEos && (playing || frames < limit))) throw IOException("Decode timed out before sample completed")
            return JSONObject().put("decoder",info.name).put("classification",classification(info))
                .put("mime",format.getString(MediaFormat.KEY_MIME)).put("frames",frames).put("width",width).put("height",height)
                .put("first_pts_us",first).put("last_pts_us",last).put("sample_checksum",checksum.toLong() and 0xffffffffL)
                .put("elapsed_ms",(System.nanoTime()-start)/1e6).put("end_of_stream",outputEos)
        } finally {
            if (started) try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }
}
