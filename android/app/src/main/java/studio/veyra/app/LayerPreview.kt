package studio.veyra.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** Bounded approximate still-frame compositor. Runs on the serialized decode worker. */
object LayerPreview {
    private external fun nativeComposite(w: Int, h: Int, description: String, pixels: IntArray): IntArray?
    private fun checkCancel(cancel: AtomicBoolean) { if (cancel.get()) throw CancellationException() }
    private fun fit(w: Int, h: Int, edge: Int): Pair<Int, Int> {
        require(w > 0 && h > 0) { "Invalid dimensions" }
        val scale = minOf(1.0, edge.toDouble() / maxOf(w, h))
        return maxOf(1, (w * scale).roundToInt()) to maxOf(1, (h * scale).roundToInt())
    }
    @JvmStatic @Throws(Exception::class)
    fun render(context: Context, plan: JSONObject, cancel: AtomicBoolean): Bitmap {
        if (Build.VERSION.SDK_INT < 27) throw IOException("Scaled frame preview requires Android 8.1 or newer")
        val layers = plan.getJSONArray("layers")
        require(layers.length() <= 8) { "Still preview supports up to eight active video layers" }
        val (cw, ch) = fit(plan.getInt("width"), plan.getInt("height"), 960)
        val descriptors = JSONArray()
        val buffers = ArrayList<IntArray>()
        var total = 0
        for (i in 0 until layers.length()) {
            checkCancel(cancel)
            val layer = layers.getJSONObject(i)
            val uri = Uri.parse(layer.getString("uri"))
            require(uri.scheme == "content")
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val (tw, th) = if (rotation == 90 || rotation == 270) fit(h, w, 640) else fit(w, h, 640)
                val bitmap = retriever.getScaledFrameAtTime(layer.getLong("source_us"),
                    MediaMetadataRetriever.OPTION_CLOSEST, tw, th)
                    ?: throw IOException("Unable to read video frame for clip " + layer.getLong("id"))
                try {
                    checkCancel(cancel)
                    require(bitmap.width in 1..640 && bitmap.height in 1..640) { "Decoder exceeded preview bounds" }
                    val readable = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else
                        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: throw IOException("Cannot read decoded frame")
                    try {
                        val pixels = IntArray(readable.width * readable.height)
                        readable.getPixels(pixels, 0, readable.width, 0, 0, readable.width, readable.height)
                        buffers.add(pixels); total = Math.addExact(total, pixels.size)
                        descriptors.put(JSONObject().put("width", readable.width).put("height", readable.height)
                            .put("style", layer.getJSONObject("style")))
                    } finally { if (readable !== bitmap) readable.recycle() }
                } finally { bitmap.recycle() }
            } finally { retriever.release() }
        }
        checkCancel(cancel)
        val combined = IntArray(total)
        var offset = 0
        for (buffer in buffers) { buffer.copyInto(combined, offset); offset += buffer.size }
        buffers.clear()
        val pixels = nativeComposite(cw, ch, descriptors.toString(), combined)
            ?: throw IOException("GPU returned no frame")
        checkCancel(cancel)
        require(pixels.size == cw * ch) { "Invalid GPU readback" }
        return Bitmap.createBitmap(pixels, cw, ch, Bitmap.Config.ARGB_8888)
    }
}
