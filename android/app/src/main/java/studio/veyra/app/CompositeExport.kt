package studio.veyra.app
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaExtractor
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** Offline timestamped video-only export. */
object CompositeExport {
    private external fun nativeRender(cw:Int,ch:Int,w:Int,h:Int,description:String,planes:Array<ByteArray>):ByteArray?
    private external fun nativeClose()
    data class Metrics(val frames:Long,val elapsedNs:Long,val scheduleNs:Long,val renderNs:Long,val encoderNs:Long,val finalizeNs:Long){
        fun report():String {
            val sec=elapsedNs/1e9
            fun ms(ns:Long)=String.format(java.util.Locale.ROOT,"%.2f",ns/1e6/frames.coerceAtLeast(1))
            return String.format(java.util.Locale.ROOT,"Frames: %d · %.1f s · %.2f fps",frames,sec,frames/sec.coerceAtLeast(0.000001))+
                "\nDecode/schedule: "+ms(scheduleNs)+" ms/frame"+
                "\nGPU render/readback/conversion: "+ms(renderNs)+" ms/frame"+
                "\nEncoder input/drain: "+ms(encoderNs)+" ms/frame"+
                "\nFinalize: "+String.format(java.util.Locale.ROOT,"%.2f s",finalizeNs/1e9)
        }
    }
    data class Result(val file:File,val metrics:Metrics)
    @JvmStatic @Throws(Exception::class)
    fun render(context:Context,plan:JSONObject,cancel:AtomicBoolean,progress:java.util.function.IntConsumer):Result {
        val startNs=System.nanoTime()
        val composition=plan.getJSONObject("composition")
        val w=plan.getInt("output_width");val h=plan.getInt("output_height")
        val count=plan.getLong("frame_count");val duration=plan.getLong("duration_us")
        require(!plan.getBoolean("audio_included")&&w in 2..1920&&h in 2..1920&&w%2==0&&h%2==0&&w.toLong()*h<=2_073_600L&&count>0&&duration>0)
        val fps=composition.getDouble("fps_num")/composition.getDouble("fps_den")
        val fmt=MediaFormat.createVideoFormat("video/avc",w,h)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE,kotlin.math.ceil(fps).toInt())
        fmt.setInteger(MediaFormat.KEY_BIT_RATE,(w.toLong()*h*fps*0.12).toInt().coerceIn(500_000,20_000_000))
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        fmt.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT709)
        fmt.setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED)
        fmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        val name=MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(fmt)
            ?: throw IOException("No AVC encoder advertises flexible YUV input")
        val folder=File(context.cacheDir,"exports")
        if(!folder.isDirectory&&!folder.mkdirs())throw IOException("Cannot create export cache")
        val file=File.createTempFile("veyra-composite-",".mp4",folder)
        var codec:MediaCodec?=null;var muxer:MediaMuxer?=null;var started=false;var muxStarted=false;var success=false
        try {
            val c=MediaCodec.createByCodecName(name);codec=c;c.configure(fmt,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);c.start();started=true
            val m=MediaMuxer(file.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);muxer=m
            val info=MediaCodec.BufferInfo();var track=-1;var outputEnd=false;var written=0L;var lastPts=-1L;var submitted=0L
            fun checkCancel(){if(cancel.get())throw CancellationException()}
            fun drain(wait:Long){
                repeat(128){
                    checkCancel()
                    val i=c.dequeueOutputBuffer(info,wait)
                    if(i==MediaCodec.INFO_TRY_AGAIN_LATER)return
                    if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                        check(!muxStarted){"Encoder changed format twice"};track=m.addTrack(c.outputFormat);m.start();muxStarted=true
                    } else if(i>=0){
                        try{
                            if(info.size>0&&info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                                check(muxStarted&&info.presentationTimeUs>lastPts){"Non-monotonic encoded PTS"}
                                val b=c.getOutputBuffer(i)?:throw IOException("Missing encoded buffer")
                                b.position(info.offset);b.limit(info.offset+info.size);m.writeSampleData(track,b,info)
                                lastPts=info.presentationTimeUs;written++
                            }
                            if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0){outputEnd=true;return}
                        }finally{c.releaseOutputBuffer(i,false)}
                    }
                }
            }
            fun queue(bytes:ByteArray?,pts:Long){
                val deadline=System.nanoTime()+10_000_000_000L
                while(System.nanoTime()<deadline){
                    checkCancel();drain(0)
                    val i=c.dequeueInputBuffer(2000)
                    if(i<0)continue
                    if(bytes==null)c.queueInputBuffer(i,0,0,pts,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    else{
                        require(bytes.size==w*h*3/2)
                        val image=c.getInputImage(i)?:throw IOException("Encoder did not expose flexible YUV input image")
                        // Write actual encoder plane layout, including semiplanar/interleaved strides.
                        val crop=image.cropRect;require(crop.left==0&&crop.top==0&&crop.width()==w&&crop.height()==h&&image.planes.size==3){"Unsupported encoder crop"}
                        for(p in 0..2){
                            val plane=image.planes[p];val dst=plane.buffer.duplicate();val base=dst.position()
                            val pw=if(p==0)w else w/2;val ph=if(p==0)h else h/2
                            val offset=if(p==0)0 else w*h+(p-1)*w*h/4
                            val row=plane.rowStride;val pixel=plane.pixelStride
                            require(row>0&&pixel>0&&base.toLong()+(ph-1L)*row+(pw-1L)*pixel<dst.limit()){"Invalid encoder plane layout"}
                            for(y in 0 until ph){if(pixel==1){dst.position(base+y*row);dst.put(bytes,offset+y*pw,pw)}else for(x in 0 until pw)dst.put(base+y*row+x*pixel,bytes[offset+y*pw+x])}
                        }
                        // MediaCodec owns the Image; queueing invalidates it.
                        c.queueInputBuffer(i,0,bytes.size,pts,0)
                    }
                    return
                }
                throw IOException("Encoder input timed out")
            }
            var renderNs=0L;var encoderNs=0L;var scheduleNs=0L
            var lastFrameEnd=System.nanoTime()
            CompositePlayback.frames(context,composition,0,cancel,{checkCancel()}){frame->
                val renderStart=System.nanoTime()
                scheduleNs+=renderStart-lastFrameEnd
                val pixels=nativeRender(frame.width,frame.height,w,h,frame.description,frame.planes)?:throw IOException("GPU export frame missing")
                val encodeStart=System.nanoTime();renderNs+=encodeStart-renderStart
                queue(pixels,frame.pts);encoderNs+=System.nanoTime()-encodeStart
                submitted++;progress.accept((submitted*95/count).toInt().coerceIn(0,95))
                lastFrameEnd=System.nanoTime();true
            }
            val finalizeStart=System.nanoTime()
            scheduleNs+=finalizeStart-lastFrameEnd
            check(submitted==count){"Incomplete frame schedule"}
            queue(null,duration)
            val deadline=System.nanoTime()+15_000_000_000L
            while(!outputEnd&&System.nanoTime()<deadline){checkCancel();drain(5000)}
            check(outputEnd&&muxStarted&&written==submitted){"Encoder did not emit every frame"}
            m.stop();muxStarted=false;m.release();muxer=null
            checkCancel()
            val probe=MediaExtractor()
            try{probe.setDataSource(file.absolutePath);check(probe.trackCount==1&&probe.getTrackFormat(0).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true&&file.length()>0){"Invalid staged MP4"}}finally{probe.release()}
            val endNs=System.nanoTime()
            val metrics=Metrics(submitted,endNs-startNs,scheduleNs,renderNs,encoderNs,endNs-finalizeStart)
            progress.accept(100);success=true;return Result(file,metrics)
        }finally{
            try{if(started)codec?.stop()}catch(_:Exception){}
            try{codec?.release()}catch(_:Exception){}
            try{if(muxStarted)muxer?.stop()}catch(_:Exception){}
            try{muxer?.release()}catch(_:Exception){}
            try{nativeClose()}finally{if(!success)file.delete()}
        }
    }
}
