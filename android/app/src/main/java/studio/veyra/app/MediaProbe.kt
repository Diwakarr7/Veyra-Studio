package studio.veyra.app

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.IOException

/** Read source metadata without copying or modifying imported media. */
object MediaProbe {
    private fun number(out: JSONObject, key: String, format: MediaFormat, field: String) {
        if (format.containsKey(field)) try {
            val value = format.getInteger(field)
            if (value > 0) out.put(key, value)
        } catch (_: RuntimeException) {}
    }

    @JvmStatic @Throws(Exception::class)
    fun read(context: Context, uri: Uri): JSONObject {
        require(uri.scheme == "content") { "Only document content URIs are supported" }
        val resolver = context.contentResolver
        val out = JSONObject().put("uri", uri.toString())
        var name: String? = "Imported media"
        val mime = resolver.getType(uri)
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    if (!cursor.isNull(0)) name = cursor.getString(0)
                    if (!cursor.isNull(1) && cursor.getLong(1) >= 0) out.put("size_bytes", cursor.getLong(1))
                }
            }
        } catch (_: RuntimeException) {}
        out.put("name", name?.takeIf { it.isNotBlank() } ?: "Imported media")
        if (mime?.startsWith("image/") == true) {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            (resolver.openInputStream(uri) ?: throw IOException("Cannot open image")).use {
                BitmapFactory.decodeStream(it, null, options)
            }
            if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("Unsupported or damaged image")
            return out.put("mime", mime).put("width", options.outWidth).put("height", options.outHeight)
        }

        val extractor = MediaExtractor()
        var video = false
        var audio = false
        var duration = -1L
        try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val codec = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (f.containsKey(MediaFormat.KEY_DURATION)) try {
                    duration = maxOf(duration, f.getLong(MediaFormat.KEY_DURATION))
                } catch (_: RuntimeException) {}
                if (codec.startsWith("video/") && !video) {
                    video = true
                    out.put("video_codec", codec)
                    number(out, "width", f, MediaFormat.KEY_WIDTH)
                    number(out, "height", f, MediaFormat.KEY_HEIGHT)
                    if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) try {
                        val fps = try { f.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble() } catch (_: RuntimeException) { f.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }
                        if (fps.isFinite() && fps > 0) out.put("fps", fps)
                    } catch (_: RuntimeException) {}
                } else if (codec.startsWith("audio/") && !audio) {
                    audio = true
                    out.put("audio_codec", codec)
                    number(out, "sample_rate", f, MediaFormat.KEY_SAMPLE_RATE)
                    number(out, "channels", f, MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
        } finally { extractor.release() }
        if (!video && !audio) throw IOException("No supported audio/video tracks found")
        val kind = if (video) "video/" else "audio/"
        out.put("mime", mime?.takeIf { it.startsWith(kind) } ?: (kind + "unknown"))
        if (duration >= 0) out.put("duration_ms", duration / 1000)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it >= 0 }?.let { out.put("duration_ms", it) }
            if (video) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()?.takeIf { it in intArrayOf(0, 90, 180, 270) }?.let { out.put("rotation", it) }
                if (!out.has("fps")) retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }?.let { out.put("fps", it) }
            }
        } catch (_: Exception) {} finally { try { retriever.release() } catch (_: Exception) {} }
        return out
    }

    @JvmStatic fun accessible(context: Context, raw: String): Boolean =
        try { context.contentResolver.openFileDescriptor(Uri.parse(raw), "r")?.use { true } ?: false } catch (_: Exception) { false }
}
