package studio.veyra.app

import android.content.Context
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaCodecList
import android.os.Build
import java.io.IOException
import java.util.concurrent.CancellationException

/** Android permission and hardware codec discovery; Rust owns native decode and pixels. */
object NativeVideo {
    private external fun nativeOpen(fd: Int, offset: Long, length: Long, seek: Long, codec: String): Int
    private external fun nativeNext(): LongArray?
    private external fun nativeClose()

    @JvmStatic @Throws(Exception::class)
    fun hardwareCodec(context: Context, uri: Uri): String {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            for (i in 0 until ex.trackCount) {
                val format = ex.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/")) continue
                if (Build.VERSION.SDK_INT < 29) throw IOException("Hardware classification requires API 29")
                for (info in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
                    if (info.isEncoder || !info.isHardwareAccelerated) continue
                    try { if (info.getCapabilitiesForType(mime).isFormatSupported(format)) return info.name }
                    catch (_: IllegalArgumentException) {}
                }
                break
            }
        } finally { ex.release() }
        throw IOException("No advertised hardware decoder")
    }

    @JvmStatic @Throws(Exception::class)
    fun stream(context: Context, uri: Uri, session: PlaybackSession, target: VulkanPreview, seek: Long, play: Boolean) {
        val codec = hardwareCodec(context, uri)
        target.setDecoderDiagnostic("Trying native codec: " + codec)
        val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw IOException("Native decoder requires a bounded file descriptor")
        afd.use {
            val length = it.length
            if (length <= 0) throw IOException("Native decoder requires a bounded file descriptor")
            try {
                if (nativeOpen(it.parcelFileDescriptor.fd, it.startOffset, length, seek, codec) != 0)
                    throw IOException("Native decoder open failed")
                var deadline = System.nanoTime() + 15_000_000_000L
                var seen = false
                while (!session.cancel.get()) {
                    val m = nativeNext() ?: throw IOException("Native frame unavailable")
                    if (m.isEmpty()) throw IOException("Native frame unavailable")
                    if (m[0] == 0L) {
                        if (!seen) throw IOException("No native frame")
                        return
                    }
                    if (m[0] < 0) {
                        if (System.nanoTime() > deadline) throw IOException("Native decode timed out")
                        continue
                    }
                    if (m.size != 7) throw IOException("Invalid native metadata")
                    target.setBackend("Rust NDK · " + codec)
                    if (!seen) target.setDecoderDiagnostic("Native decoder active: " + codec)
                    session.offer(VideoFrame.nativeFrame(m), target, play)
                    seen = true
                    deadline = System.nanoTime() + 15_000_000_000L
                    if (!play) return
                }
                throw CancellationException()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw IOException(codec + " · " + e.message, e) }
            finally { nativeClose() }
        }
    }
}
