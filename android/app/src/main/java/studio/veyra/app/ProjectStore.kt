package studio.veyra.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/** Kotlin gateway to the Rust-owned catalog. Project file format and native validation remain unchanged. */
class ProjectStore(context: Context) {
    private val app = context.applicationContext
    private val path = File(app.filesDir,"projects.json").absolutePath
    private external fun nativeFlush(path:String):String
    /** Worker thread only: wait for the revision observed at barrier entry. */
    fun flushBlocking(){checked(nativeFlush(path))}
    private external fun nativeSaveStatus(path:String,flush:Boolean):String
    fun saveStatus(flush:Boolean=false):JSONObject=checked(nativeSaveStatus(path,flush))
    private external fun nativeProjects(path:String,request:String):String
    private external fun nativeTimeline(path:String,id:Long,request:String):String
    private external fun nativeMedia(path:String,id:Long,mode:String,input:String):String
    private external fun nativeBackup(path:String,mode:String,input:String):String
    private external fun nativeLayerPlan(path:String,id:Long,frame:Long):String
    private external fun nativeCompositeExportPlan(path:String,id:Long,width:Int,height:Int,videoOnly:Boolean):String
    companion object {
        private const val BACKUP_LIMIT=16*1024*1024
        private val mediaWorker=Executors.newSingleThreadExecutor()
        private val saveWorker=Executors.newSingleThreadExecutor()
        private val flushQueued=java.util.concurrent.atomic.AtomicBoolean(false)
        private val ui=Handler(Looper.getMainLooper())
        @JvmStatic fun command(action:String,vararg pairs:Any?):JSONObject {
            require(pairs.size%2==0)
            val result=JSONObject().put("action",action)
            for(i in pairs.indices step 2)result.put(pairs[i] as String,pairs[i+1])
            return result
        }
    }
    private fun checked(raw:String):JSONObject {
        val result=JSONObject(raw)
        if(result.has("error"))throw IOException(result.optString("error"))
        return result
    }
    @Throws(Exception::class)
    fun projects(request:JSONObject):JSONObject=checked(nativeProjects(path,request.toString()))
    @Throws(Exception::class)
    fun projects(action:String,id:Long,name:String,w:Int,h:Int,fps:Int):JSONObject=
        projects(command(action,"id",id,"name",name,"width",w,"height",h,"fps",fps))
    @Throws(Exception::class)
    fun timeline(id:Long,request:JSONObject):JSONObject=checked(nativeTimeline(path,id,request.toString()))
    @Throws(Exception::class)
    fun media(id:Long,mode:String,input:String):JSONObject=checked(nativeMedia(path,id,mode,input))
    @Throws(Exception::class)
    fun layerPlan(id:Long,frame:Long):JSONObject=checked(nativeLayerPlan(path,id,frame))
    @Throws(Exception::class)
    fun compositeExportPlan(id:Long,width:Int,height:Int):JSONObject=checked(nativeCompositeExportPlan(path,id,width,height,true))
    /** At most one queued lifecycle barrier; autosave continues independently. */
    fun flushInBackground(){
        saveStatus(true)
        if(!flushQueued.compareAndSet(false,true))return
        saveWorker.execute{
            try{flushBlocking()}catch(_:Exception){/* worker status reports persistence failures */}
            finally{flushQueued.set(false)}
        }
    }
    fun durableAction(work:()->Unit,finished:(Exception?)->Unit){
        saveWorker.execute{
            val error=try{flushBlocking();work();null}catch(e:Exception){e}
            ui.post{finished(error)}
        }
    }
    @Throws(Exception::class)
    fun backup(export:Boolean,uri:Uri):Int {
        val resolver=app.contentResolver
        if(export){
            val result=checked(nativeBackup(path,"export",""))
            val bytes=result.getString("backup").toByteArray(Charsets.UTF_8)
            require(bytes.size<=BACKUP_LIMIT){"Backup exceeds 16 MB"}
            val out=resolver.openOutputStream(uri,"wt")?:throw IOException("Cannot open destination")
            out.use{it.write(bytes);it.flush()}
            return result.getInt("count")
        }
        val bytes=ByteArrayOutputStream()
        val input=resolver.openInputStream(uri)?:throw IOException("Cannot open backup")
        input.use{
            val buffer=ByteArray(8192)
            while(true){val count=it.read(buffer);if(count<0)break
                require(bytes.size()+count<=BACKUP_LIMIT){"Backup exceeds 16 MB"}
                bytes.write(buffer,0,count)
            }
        }
        val count=checked(nativeBackup(path,"import",bytes.toString("UTF-8"))).getInt("count")
        flushBlocking()
        return count
    }
    interface ImportCallback {
        fun completed(added:Int,refreshed:Int,errors:List<String>)
        fun failed(message:String)
    }
    /** Reads metadata on the shared worker; commits alongside UI-thread catalog operations. */
    fun importMedia(id:Long,data:Intent,callback:ImportCallback) {
        if(id==0L)return
        val uris=LinkedHashSet<Uri>()
        data.data?.let{uris.add(it)}
        data.clipData?.let{clips->for(i in 0 until clips.itemCount)clips.getItemAt(i).uri?.let{uris.add(it)}}
        if(uris.size>100){callback.failed("Select up to 100 files at once");return}
        mediaWorker.execute{
            val items=JSONArray();val errors=ArrayList<String>()
            for(uri in uris)try{
                app.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                items.put(MediaProbe.read(app,uri))
            }catch(e:Exception){errors.add("${uri.lastPathSegment}: ${e.javaClass.simpleName}")}
            ui.post{
                try{
                    val added=if(items.length()==0)0 else media(id,"import",items.toString()).optInt("added")
                    callback.completed(added,items.length()-added,errors)
                }catch(e:Exception){callback.failed("Media save failed: "+e.message)}
            }
        }
    }
    fun checkAccessible(uri:String,callback:java.util.function.Consumer<Boolean>){
        mediaWorker.execute{
            val available=try{MediaProbe.accessible(app,uri)}catch(_:Exception){false}
            ui.post{callback.accept(available)}
        }
    }
}
