package studio.veyra.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import android.widget.TextView
import android.widget.SeekBar
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.LongSupplier
import java.util.function.BooleanSupplier

/** UI-thread transport state; the shared serial worker owns all preview decoders. */
class PlaybackController(private val activity:Activity,private val projectId:LongSupplier,
                         private val editing:BooleanSupplier,private val exporting:BooleanSupplier,
                         private val store:ProjectStore){
    companion object {
        @JvmField val WORKER=Executors.newSingleThreadExecutor()
        private val BUSY=AtomicBoolean(false)
    }
    private val app=activity.applicationContext
    private val ui=Handler(Looper.getMainLooper())
    private var target:VulkanPreview?=null
    private var session:PlaybackSession?=null
    private var cancel:AtomicBoolean?=null
    private var generation=0L
    private var resumed=false
    private var playing=false
    private var timeline:JSONArray?=null
    private var composition:JSONObject?=null
    private var source:String?=null
    private var audio:AudioPreview?=null
    private var volume=1f
    private var muted=false
    private var position=0L
    private var duration=0L
    private var scrubbing=false
    private var scrubPlaying=false
    private var timeView:TextView?=null
    private var seekView:SeekBar?=null
    private var audioView:TextView?=null
    private val ticker=object:Runnable{override fun run(){update();if(playing)ui.postDelayed(this,50)}}
    private fun alive()=!activity.isDestroyed&&!activity.isFinishing
    private fun toast(message:String,long:Boolean=false){if(alive())Toast.makeText(activity,message,if(long)Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()}
    private fun audioEngine():AudioPreview=audio?:AudioPreview(activity).also{it.gain(volume,muted);audio=it}
    fun isMuted()=muted
    fun volumePercent()=(volume*100).toInt()
    fun setMuted(value:Boolean){muted=value;audio?.gain(volume,muted)}
    fun setVolume(percent:Int){volume=percent.coerceIn(0,100)/100f;audio?.gain(volume,muted)}
    fun experimentalNative()=app.getSharedPreferences("decoder_policy",Context.MODE_PRIVATE).getBoolean("native",false)
    fun setExperimentalNative(value:Boolean){stop();app.getSharedPreferences("decoder_policy",Context.MODE_PRIVATE).edit().putBoolean("native",value).apply();toast("Decoder changed. Press Play to restart.")}
    private fun prefs()=app.getSharedPreferences("preview_selection",Context.MODE_PRIVATE)
    fun savedPreview(id:Long):String?=prefs().getString("video."+id,null)
    fun forgetPreview(id:Long){prefs().edit().remove("video."+id).apply()}
    private fun time(us:Long):String{val s=us.coerceAtLeast(0)/1_000_000;return String.format(Locale.ROOT,"%02d:%02d",s/60,s%60)}
    fun attach(preview:VulkanPreview){target=preview}
    fun attachControls(time:TextView,seek:SeekBar,audio:TextView){timeView=time;seekView=seek;audioView=audio;update()}
    fun summary():String?=target?.performanceSummary()
    fun onResume(){resumed=true;target?.resume();restorePreview()}
    fun onPause(){invalidate();resumed=false;target?.pause()}
    fun destroy(){invalidate();resumed=false;target?.dispose();target=null;timeView=null;seekView=null;audioView=null}
    fun resetView(){invalidate();timeline=null;composition=null;timeView=null;seekView=null;audioView=null;position=0;duration=0;target?.dispose();target=null}
    fun setDuration(us:Long){duration=us.coerceAtLeast(0)}
    fun isCurrent(token:Long)=token==generation
    fun newRequest():Long{invalidate();return generation}
    fun registerCancel(value:AtomicBoolean){cancel=value}
    private fun syncAudio(p:Long){
        if(composition!=null||!playing||p<0){audio?.pause();return}
        val plan=timeline
        if(plan!=null){
            for(i in 0 until plan.length()){
                val seg=plan.optJSONObject(i)?:continue
                val start=seg.optLong("start_us");val end=seg.optLong("end_us")
                if(p>=start&&p<end){val input=seg.optLong("source_in_us");val out=seg.optLong("source_out_us");audioEngine().sync(seg.optString("uri"),"timeline:"+i,minOf(out-1,input+p-start),out);return}
            }
            audio?.pause()
        }else source?.let{if(duration>p)audioEngine().sync(it,"source:"+it,p,duration)}
    }
    private fun update(){
        val preview=target?:return
        val seek=seekView?:return
        val p=preview.position()
        if(p>=0)position=p
        syncAudio(p)
        audioView?.text=if(composition!=null)"Composite preview · audio not mixed yet" else audio?.status?:"Audio idle"
        if(!scrubbing){timeView?.text=time(position)+" / "+time(duration)+(if(playing)" · Playing" else " · Paused")
            if(duration>0)seek.progress=(position*1000.0/duration).coerceIn(0.0,1000.0).toInt()}
    }
    fun stop(){
        audio?.stop();source=null
        if(session!=null){session?.close();session=null;generation++}
        if(playing)cancel?.set(true)
        playing=false;target?.setPlaying(false);ui.removeCallbacks(ticker);update()
    }
    fun invalidate(){stop();generation++;cancel?.set(true)}
    fun pause(){audio?.pause();target?.holdPresentation(true);if(playing)session?.pause();playing=false;target?.setPlaying(false);ui.removeCallbacks(ticker);update()}
    private fun resumeSession():Boolean{
        val active=session?:return false
        if(active.cancel.get())return false
        audio?.resumeAlignment();target?.holdPresentation(false);active.resume();playing=true;target?.setPlaying(true);ui.removeCallbacks(ticker);ui.post(ticker);return true
    }
    fun play(){
        if(playing)return
        val c=composition
        val t=timeline
        val seek=if(duration>0&&position>=duration-100000)0 else position
        if(c!=null){if(!resumeSession())startComposite(c,seek,true);return}
        if(t!=null){if(!resumeSession())startTimeline(t,seek,true);return}
        val uri=savedPreview(projectId.asLong)?:run{toast("Select a video first");return}
        if(session?.uri==uri&&resumeSession())return
        startSource(uri,seek,true)
    }
    fun scrubChanged(progress:Int){if(duration>0)timeView?.text=time((duration*(progress/1000.0)).toLong())+" / "+time(duration)+" · Seeking"}
    fun scrubStart(){scrubPlaying=playing;pause();scrubbing=true}
    fun scrubEnd(progress:Int){
        val resume=scrubPlaying;scrubbing=false
        val seek=(duration*(progress/1000.0)).toLong()
        composition?.let{startComposite(it,minOf(seek,(duration-1).coerceAtLeast(0)),resume);return}
        timeline?.let{startTimeline(it,minOf(seek,(duration-1).coerceAtLeast(0)),resume);return}
        val uri=savedPreview(projectId.asLong)?:return
        if(duration>0)startSource(uri,minOf(seek,(duration-100000).coerceAtLeast(0)),resume)
    }
    private fun begin(preview:VulkanPreview,active:PlaybackSession,seek:Long,play:Boolean):Long{
        session?.close();cancel?.set(true)
        val token=++generation
        session=if(play)active else null;cancel=active.cancel;playing=play
        preview.clearFrame();preview.setPlaying(play);position=seek
        ui.removeCallbacks(ticker);if(play)ui.post(ticker)
        return token
    }
    private fun execute(preview:VulkanPreview,active:PlaybackSession,token:Long,name:String,task:()->Unit){
        WORKER.execute{
            if(active.cancel.get())return@execute
            BUSY.set(true)
            try{task()}
            catch(_:CancellationException){}
            catch(e:Exception){report(preview,active,token,name,e)}
            catch(e:LinkageError){report(preview,active,token,name,e)}
            finally{
                active.close();BUSY.set(false)
                ui.post{if(token==generation&&target===preview){session=null;playing=false;audio?.stop();preview.setPlaying(false);ui.removeCallbacks(ticker);update()}}
            }
        }
    }
    private fun report(preview:VulkanPreview,active:PlaybackSession,token:Long,name:String,e:Throwable){
        preview.setDecoderDiagnostic("$name error: "+e.message)
        val shouldReport=!active.cancel.get()
        ui.post{if(token==generation&&alive()&&shouldReport)toast("$name: "+e.message,true)}
    }
    private fun compat(uri:Uri,active:PlaybackSession,preview:VulkanPreview,seek:Long,play:Boolean){
        VideoDecode.stream(app,uri,active.cancel,{frame->active.offer(frame,preview,play)},seek,play)
    }
    private fun nativeOrCompat(uri:Uri,active:PlaybackSession,preview:VulkanPreview,seek:Long,play:Boolean,native:Boolean){
        if(native)NativeVideo.stream(app,uri,active,preview,seek,play)
        else{preview.setBackend("Kotlin MediaCodec compatibility");preview.setDecoderDiagnostic("Compatibility decoder selected");compat(uri,active,preview,seek,play)}
    }
    private fun startSource(uri:String,seek:Long,play:Boolean){
        val preview=target?:return
        if(!resumed||projectId.asLong==0L||exporting.asBoolean)return
        timeline=null;composition=null;audio?.stop();source=uri
        val active=PlaybackSession(uri);val native=experimentalNative()
        val token=begin(preview,active,seek,play)
        if(play&&duration>seek)audioEngine().prepare(uri,"source:"+uri,seek,duration)
        execute(preview,active,token,"Playback"){
            val parsed=Uri.parse(uri)
            try{nativeOrCompat(parsed,active,preview,seek,play,native)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){if(!native)throw e;fallbackSource(parsed,active,preview,seek,play,e)}
            catch(e:UnsatisfiedLinkError){if(!native)throw e;fallbackSource(parsed,active,preview,seek,play,e)}
            active.drain(preview)
        }
    }
    private fun fallbackSource(uri:Uri,active:PlaybackSession,preview:VulkanPreview,seek:Long,play:Boolean,e:Throwable){
        if(active.cancel.get())throw CancellationException()
        preview.setBackend("MediaCodec fallback");preview.setDecoderDiagnostic("MediaCodec fallback — "+e.javaClass.simpleName+": "+e.message)
        active.resetTiming()
        val resume=preview.position()
        compat(uri,active,preview,if(play&&resume>=seek)resume else seek,play)
    }
    fun startComposite(plan:JSONObject,seek:Long,play:Boolean){
        val preview=target?:return
        if(!resumed||exporting.asBoolean)return
        stop();composition=plan;timeline=null;duration=plan.optLong("duration_us")
        val active=PlaybackSession("composition");val token=begin(preview,active,seek,play)
        preview.setBackend("Android MediaCodec + Vulkan layers")
        preview.setDecoderDiagnostic("Experimental live composition · two 1080p sources · silent · bounded decoder lookahead")
        if(!play)update()
        execute(preview,active,token,"Composition"){CompositePlayback.stream(app,plan,seek,play,active,preview)}
    }
    fun startTimeline(plan:JSONArray,seek:Long,play:Boolean){
        val preview=target?:return
        if(!resumed||plan.length()==0||exporting.asBoolean)return
        stop();timeline=plan;composition=null;duration=plan.getJSONObject(plan.length()-1).optLong("end_us")
        val active=PlaybackSession("timeline");val native=experimentalNative();val token=begin(preview,active,seek,play)
        if(play)for(i in 0 until plan.length()){
            val seg=plan.optJSONObject(i)?:continue
            val start=seg.optLong("start_us");val end=seg.optLong("end_us")
            if(seek>=start&&seek<end){val out=seg.optLong("source_out_us");audioEngine().prepare(seg.optString("uri"),"timeline:"+i,minOf(out-1,seg.optLong("source_in_us")+seek-start),out);break}
        }
        execute(preview,active,token,"Timeline"){
            for(i in 0 until plan.length()){
                val seg=plan.getJSONObject(i);val start=seg.getLong("start_us");val end=seg.getLong("end_us")
                val input=seg.getLong("source_in_us");val out=seg.getLong("source_out_us")
                if(seek>=end)continue
                if(active.cancel.get())throw CancellationException()
                val src=minOf(out-1,input+(seek-start).coerceAtLeast(0));val uri=Uri.parse(seg.getString("uri"))
                active.setRange(input,out,start,end)
                try{nativeOrCompat(uri,active,preview,src,play,native)}
                catch(_:PlaybackSession.RangeEnd){}
                catch(e:CancellationException){throw e}
                catch(e:Exception){if(!native)throw e;fallbackSegment(uri,active,preview,src,out,play,e)}
                catch(e:UnsatisfiedLinkError){if(!native)throw e;fallbackSegment(uri,active,preview,src,out,play,e)}
                active.drain(preview);if(!play)break
            }
        }
    }
    private fun fallbackSegment(uri:Uri,active:PlaybackSession,preview:VulkanPreview,src:Long,out:Long,play:Boolean,e:Throwable){
        if(active.cancel.get())throw CancellationException()
        if(preview.failed())throw IllegalStateException("Preview surface unavailable",e)
        preview.setBackend("MediaCodec fallback");preview.setDecoderDiagnostic("Timeline MediaCodec fallback — "+e.message)
        val last=active.lastSource();val seek=maxOf(src,if(last<0)src else last+1)
        if(seek<out)try{compat(uri,active,preview,seek,play)}catch(_:PlaybackSession.RangeEnd){}
    }
    fun clearPreview(){
        timeline=null;composition=null;invalidate();position=0;duration=0
        val id=projectId.asLong;if(id!=0L)forgetPreview(id)
        target?.clearFrame()
    }
    fun restorePreview(){
        val preview=target?:return
        val id=projectId.asLong
        if(timeline!=null||composition!=null||!resumed||id==0L||!editing.asBoolean||preview.hasFrame()||exporting.asBoolean)return
        val uri=savedPreview(id)?:return
        val data=try{store.projects("open",id,"",0,0,0)}catch(e:Exception){toast(e.message?:"Project operation failed",true);return}
        val entries=data.optJSONArray("entries")
        var found=false
        if(entries!=null)for(i in 0 until entries.length()){
            val entry=entries.optJSONObject(i)?:continue
            if(entry.optLong("id")!=id)continue
            val media=entry.optJSONArray("media")
            if(media!=null)for(k in 0 until media.length()){
                val m=media.optJSONObject(k)?:continue
                if(uri==m.optString("uri")&&m.optString("mime").startsWith("video/")){found=true;duration=m.optLong("duration_ms").coerceAtLeast(0)*1000;break}
            };break
        }
        if(!found){forgetPreview(id);return}
        requestPreview(uri,true)
    }
    fun previewVideo(uri:String){stop();timeline=null;composition=null;position=0;requestPreview(uri,false)}
    private fun requestPreview(uri:String,restoring:Boolean){
        val preview=target?:return
        val id=projectId.asLong
        if(id==0L||!resumed||exporting.asBoolean)return
        val token=++generation
        if(!restoring)prefs().edit().putString("video."+id,uri).apply()
        cancel?.set(true);val flag=AtomicBoolean(false);cancel=flag
        preview.holdPresentation(false)
        if(!restoring)toast("Decoding first video frame…")
        WORKER.execute{
            if(flag.get())return@execute
            if(!BUSY.compareAndSet(false,true)){ui.post{if(token==generation)toast("Decoder busy — select video again")};return@execute}
            try{
                if(flag.get())return@execute
                if(!MediaProbe.accessible(app,uri))throw java.io.IOException("Source missing or inaccessible")
                var frame:VideoFrame?=null
                val result=VideoDecode.run(app,Uri.parse(uri),flag){frame=it}
                val decoded=frame
                ui.post{
                    if(alive()&&resumed&&!flag.get()&&token==generation&&target===preview&&projectId.asLong==id&&decoded!=null){
                        preview.showFrame(decoded);position=decoded.pts;update()
                        if(!restoring)toast(result.optString("classification")+" · "+result.optString("decoder"),true)
                    }
                }
            }catch(e:Exception){ui.post{if(alive()&&resumed&&!flag.get()&&token==generation&&target===preview&&projectId.asLong==id){preview.clearFrame();toast("Preview unavailable: "+e.message+" — select media to retry",true)}}}
            finally{BUSY.set(false)}
        }
    }
    fun testDecoder(uri:String,name:String){
        if(session!=null||playing){stop();toast("Playback stopped; tap decoder test again");return}
        if(exporting.asBoolean)return
        if(!BUSY.compareAndSet(false,true)){toast("A decoder test is already running");return}
        val flag=AtomicBoolean(false);cancel?.set(true);cancel=flag
        val progress=AlertDialog.Builder(activity).setTitle("Decoding "+name).setMessage("Testing up to 30 video frames. No source changes.").setNegativeButton("Cancel"){_,_->flag.set(true)}.create()
        progress.setOnCancelListener{flag.set(true)};progress.show()
        WORKER.execute{
            var passed=false
            val message=try{
                val r=VideoDecode.run(app,Uri.parse(uri),flag);passed=true
                r.optString("decoder")+"\n"+r.optString("classification")+"\n"+r.optString("mime")+"\nDecoded frames: "+r.optInt("frames")+"\nOutput: "+r.optInt("width")+" × "+r.optInt("height")+" (YUV 4:2:0)\nFirst / last PTS (µs): "+r.optLong("first_pts_us")+" / "+r.optLong("last_pts_us")+"\nSample checksum: "+r.optLong("sample_checksum")+"\nDecode time: "+String.format(Locale.ROOT,"%.1f ms",r.optDouble("elapsed_ms"))+"\nFallback attempts: "+r.optInt("fallback_attempts")
            }catch(e:Exception){e.message?:e.javaClass.simpleName}finally{BUSY.set(false)}
            ui.post{if(alive()){progress.dismiss();if(!flag.get())AlertDialog.Builder(activity).setTitle(if(passed)"Video decode passed" else "Video decode failed").setMessage(message).setPositiveButton("OK",null).show()}}
        }
    }
}
