package studio.veyra.app

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import org.json.JSONArray
import java.io.File
import java.io.IOException

/**
 * First export adapter. Rust validates composition/order and supplies exact source ranges.
 * Media3 owns codec negotiation, decode/effects/encode and MP4 muxing.
 * All Transformer calls happen on the main looper; output remains private until export succeeds.
 */
@UnstableApi
class TimelineExport(context: Context) {
    interface Callback {
        fun progress(percent: Int)
        fun completed(file: File)
        fun failed(message: String)
    }
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var transformer: Transformer? = null
    companion object { private val validationWorker = java.util.concurrent.Executors.newSingleThreadExecutor() }
    private var validating = false
    private fun inspectOutput(file:File,includeAudio:Boolean):String? {
        val probe=MediaExtractor()
        try {
            if(!file.isFile||file.length()==0L)return "Encoder returned an empty output"
            probe.setDataSource(file.absolutePath)
            var video=false
            var audio=false
            for(i in 0 until probe.trackCount){
                val mime=probe.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?:continue
                if(!mime.startsWith("video/")&&!mime.startsWith("audio/"))continue
                probe.selectTrack(i)
                probe.seekTo(0,MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val hasSample=probe.sampleTrackIndex==i&&probe.sampleTime>=0
                probe.unselectTrack(i)
                if(mime.startsWith("video/"))video=video||hasSample
                if(mime.startsWith("audio/"))audio=audio||hasSample
            }
            if(!video)return "Export contains no video samples"
            if(includeAudio&&!audio)return "Audio was requested but no encoded audio samples were found. Export rejected."
            return null
        } finally {probe.release()}
    }
    private var staging: File? = null
    private var callback: Callback? = null
    private val poll = object : Runnable {
        override fun run() {
            val t = transformer ?: return
            val holder = ProgressHolder()
            try {
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE)
                    callback?.progress(holder.progress.coerceIn(0, 100))
            } catch (_: IllegalStateException) {}
            if (transformer === t) handler.postDelayed(this, 300)
        }
    }

    fun start(plan: JSONArray, width: Int, height: Int, includeAudio: Boolean, listener: Callback) {
        check(Looper.myLooper() == Looper.getMainLooper())
        check(transformer == null && !validating) { "An export is already running" }
        callback = listener
        try {
            require(width in 2..3840 && height in 2..3840 &&
                width % 2 == 0 && height % 2 == 0 && width.toLong() * height <= 8_294_400L) {
                "Export requires even dimensions up to 4K UHD pixels (3840 maximum edge)"
            }
            require(plan.length() in 1..1000) { "Empty or invalid timeline" }
            val clips = ArrayList<EditedMediaItem>()
            var expected = 0L
            for (i in 0 until plan.length()) {
                val seg = plan.getJSONObject(i)
                val uri = seg.getString("uri")
                val start = seg.getLong("start_us")
                val end = seg.getLong("end_us")
                val sourceIn = seg.getLong("source_in_us")
                val sourceOut = seg.getLong("source_out_us")
                require(uri.startsWith("content://") && start == expected && end > start &&
                    sourceIn >= 0 && sourceOut > sourceIn) { "Invalid export segment" }
                require(kotlin.math.abs((end - start) - (sourceOut - sourceIn)) <= 1) { "Source duration does not match timeline" }
                expected = end
                val clipping = MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionUs(sourceIn).setEndPositionUs(sourceOut).build()
                val item = MediaItem.Builder().setUri(uri).setClippingConfiguration(clipping).build()
                clips.add(EditedMediaItem.Builder(item)
                    .setRemoveAudio(!includeAudio)
                    .setEffects(Effects(emptyList(), listOf(
                        Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT))))
                    .build())
            }
            val sequence = EditedMediaItemSequence.Builder(clips).build()
            val composition = Composition.Builder(sequence)
                .experimentalSetForceAudioTrack(includeAudio)
                .build()
            val folder = File(app.cacheDir, "exports")
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create export cache")
            val file = File.createTempFile("veyra-", ".mp4", folder)
            staging = file
            if (!file.delete()) throw IOException("Cannot prepare temporary export path")
            val t = Transformer.Builder(app)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (staging !== file) return
                        handler.removeCallbacks(poll)
                        transformer=null
                        validating=true
                        validationWorker.execute {
                            val error=try{inspectOutput(file,includeAudio)}catch(e:Exception){e.message?:"Cannot validate MP4"}
                            handler.post {
                                if(staging===file){
                                    val cb=callback
                                    reset(error!=null)
                                    if(error==null)cb?.completed(file) else cb?.failed(error)
                                }else file.delete()
                            }
                        }
                    }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (staging !== file) return
                        val cb = callback
                        reset(true)
                        cb?.failed(exportException.message ?: "Media export failed")
                    }
                }).build()
            transformer = t
            t.start(composition, file.absolutePath)
            handler.post(poll)
        } catch (e: Exception) {
            val cb = callback
            cancel()
            cb?.failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun reset(delete: Boolean) {
        handler.removeCallbacks(poll)
        if (delete) staging?.delete()
        staging = null; transformer = null; callback = null; validating=false
    }

    fun cancel() {
        check(Looper.myLooper() == Looper.getMainLooper())
        val t = transformer
        val file = staging
        reset(false)
        try { t?.cancel() } finally { file?.delete() }
    }
}
