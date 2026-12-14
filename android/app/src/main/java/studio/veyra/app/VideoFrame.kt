package studio.veyra.app

import android.media.Image
import android.media.MediaFormat

/** Bounded 8-bit CPU planes or a Rust-owned frame handle. Java field ABI retained. */
class VideoFrame private constructor(
    @JvmField val w: Int,
    @JvmField val h: Int,
    @JvmField val rotation: Int,
    @JvmField val standard: Int,
    @JvmField val range: Int,
    @JvmField val pts: Long,
    @JvmField val y: ByteArray?,
    @JvmField val u: ByteArray?,
    @JvmField val v: ByteArray?,
    @JvmField val nativeId: Long
) {
    fun withPts(timestamp: Long): VideoFrame =
        VideoFrame(w, h, rotation, standard, range, timestamp, y, u, v, nativeId)

    companion object {
        @JvmStatic fun nativeFrame(m: LongArray): VideoFrame {
            require(m.size == 7 && m[0] > 0) { "Invalid native frame metadata" }
            return VideoFrame(m[1].toInt(), m[2].toInt(), m[3].toInt(), m[4].toInt(), m[5].toInt(), m[6], null, null, null, m[0])
        }

        private fun readInt(a: MediaFormat, b: MediaFormat, key: String, fallback: Int): Int {
            return try {
                when {
                    a.containsKey(key) -> a.getInteger(key)
                    b.containsKey(key) -> b.getInteger(key)
                    else -> fallback
                }
            } catch (_: RuntimeException) { fallback }
        }

        @JvmStatic fun copy(image: Image, output: MediaFormat, source: MediaFormat, pts: Long): VideoFrame {
            val c = image.cropRect
            val w = c.width()
            val h = c.height()
            require(w > 0 && h > 0 && w.toLong() * h <= 8_294_400L && c.left >= 0 && c.top >= 0 && c.left % 2 == 0 && c.top % 2 == 0) {
                "Preview supports up to 4K UHD pixels and even crop origin"
            }
            val transfer = readInt(output, source, MediaFormat.KEY_COLOR_TRANSFER, 0)
            require(transfer != 6 && transfer != 7) { "HDR preview requires future color management" }
            val defaultStandard = if (h >= 720) 1 else 2
            val standard = readInt(output, source, MediaFormat.KEY_COLOR_STANDARD, defaultStandard).let { if (it == 0) defaultStandard else it }
            require(standard in intArrayOf(1, 2, 4, 6)) { "Unsupported color standard" }
            val range = readInt(output, source, MediaFormat.KEY_COLOR_RANGE, 2)
            val rotation = readInt(source, source, MediaFormat.KEY_ROTATION, 0).let { if (it in intArrayOf(0, 90, 180, 270)) it else 0 }
            val p = image.planes
            require(p.size == 3) { "Invalid image plane count" }
            return VideoFrame(w, h, rotation, standard, range, pts,
                pack(p[0], c.left, c.top, w, h),
                pack(p[1], c.left / 2, c.top / 2, (w + 1) / 2, (h + 1) / 2),
                pack(p[2], c.left / 2, c.top / 2, (w + 1) / 2, (h + 1) / 2), 0)
        }

        private fun pack(plane: Image.Plane, x: Int, y: Int, w: Int, h: Int): ByteArray {
            val b = plane.buffer.duplicate()
            val base = b.position()
            val row = plane.rowStride
            val pixel = plane.pixelStride
            require(row > 0 && pixel > 0 && w > 0 && h > 0 && x >= 0 && y >= 0) { "Invalid plane layout" }
            val lastCol = (x.toLong() + w - 1) * pixel
            val end = base.toLong() + (y.toLong() + h - 1) * row + lastCol
            require(lastCol < row && end < b.limit()) { "Invalid plane layout" }
            val dst = ByteArray(Math.multiplyExact(w, h))
            for (i in 0 until h) {
                val start = (base.toLong() + (y.toLong() + i) * row + x.toLong() * pixel).toInt()
                if (pixel == 1) { b.position(start); b.get(dst, i * w, w) }
                else for (k in 0 until w) dst[i * w + k] = b.get(start + k * pixel)
            }
            return dst
        }
    }
}
