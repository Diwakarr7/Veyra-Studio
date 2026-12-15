package studio.veyra.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** Owns export jobs and private staging files. UI calls run on the main looper. */
class ExportController(private val activity:Activity,private val decoderWorker:ExecutorService,
                       private val stopPreview:Runnable,private val refresh:Runnable) {
    companion object {
        const val PICK=4307
        private val io=Executors.newSingleThreadExecutor()
    }
    private var exporter:TimelineExport?=null
    private var composite:AtomicBoolean?=null
    private var pending:File?=null
    private var copying=false
    private var dialog:AlertDialog?=null
    fun busy():Boolean=exporter!=null||composite!=null||copying
    fun canSave():Boolean=pending!=null&&!copying
    private fun alive()=!activity.isDestroyed&&!activity.isFinishing
    private fun toast(message:String){Toast.makeText(activity,message,Toast.LENGTH_LONG).show()}
    private fun dismiss(){dialog?.dismiss();dialog=null}
    private fun failure(title:String,message:String){
        if(alive())AlertDialog.Builder(activity).setTitle(title).setMessage(message).setPositiveButton("OK",null).show()
    }
    fun restore(state:Bundle?){
        val path=state?.getString("pendingExport")?:return
        try{
            val file=File(path).canonicalFile
            val dir=File(activity.cacheDir,"exports").canonicalFile
            if(file.parentFile==dir&&file.name.startsWith("veyra-")&&file.name.endsWith(".mp4")&&file.isFile&&file.length()>0)pending=file
        }catch(_:IOException){}
    }
    fun saveState(out:Bundle){if(!copying)pending?.let{out.putString("pendingExport",it.absolutePath)}}
    private fun preparing(title:String,message:String){
        dialog=AlertDialog.Builder(activity).setTitle(title).setMessage(message).setNegativeButton("Cancel"){_,_->cancel()}.create()
        dialog?.setCancelable(false);dialog?.show()
    }
    fun cancel(){
        composite?.set(true)
        val e=exporter;exporter=null
        try{e?.cancel()}catch(_:Exception){}
        dismiss()
    }
    fun destroy(changing:Boolean){
        cancel()
        if(!changing&&!copying){pending?.delete();pending=null}
    }
    fun start(plan:JSONArray,width:Int,height:Int,audio:Boolean){
        if(busy())return
        // Keep the old completed file until it is saved; never silently discard it.
        if(pending!=null){toast("Save the previous export first");return}
        stopPreview.run()
        preparing("Rendering timeline","Preparing MP4… Keep Veyra open.")
        val e=TimelineExport(activity);exporter=e
        decoderWorker.execute{
            activity.runOnUiThread{
                if(exporter!==e||!alive())return@runOnUiThread
                e.start(plan,width,height,audio,object:TimelineExport.Callback{
                    override fun progress(percent:Int){if(exporter===e)dialog?.setMessage("Rendering MP4 · $percent%")}
                    override fun completed(file:File){
                        if(exporter!==e||!alive()){file.delete();return}
                        exporter=null;dismiss();pending=file;pick()
                    }
                    override fun failed(message:String){
                        if(exporter!==e||!alive())return
                        exporter=null;dismiss();failure("Export failed",message)
                    }
                })
            }
        }
    }
    fun startComposite(plan:JSONObject){
        if(busy())return
        if(pending!=null){toast("Save the previous export first");return}
        stopPreview.run()
        val token=AtomicBoolean(false);composite=token
        preparing("Rendering composition","Preparing silent MP4… Keep Veyra open.")
        decoderWorker.execute{
            var file:File?=null;var metrics:CompositeExport.Metrics?=null;var error:String?=null;var last=-1
            try{
                if(!token.get()){
                    val rendered=CompositeExport.render(activity.applicationContext,plan,token){percent->
                        if(percent!=last){last=percent;activity.runOnUiThread{if(composite===token)dialog?.setMessage("Rendering composition · $percent%")}}
                    }
                    file=rendered.file;metrics=rendered.metrics
                }
            }catch(_:CancellationException){}
             catch(e:Exception){error=e.message?:e.javaClass.simpleName}
             catch(e:LinkageError){error=e.message?:e.javaClass.simpleName}
            val result=file;val reason=error;val report=metrics?.report()
            activity.runOnUiThread{
                if(composite!==token||!alive()){result?.delete();return@runOnUiThread}
                composite=null;dismiss()
                if(token.get()){result?.delete();return@runOnUiThread}
                if(result!=null){
                    pending=result
                    AlertDialog.Builder(activity).setTitle("Composition rendered")
                        .setMessage(report?:"Export complete")
                        .setNeutralButton("Copy report"){_,_->
                            val clipboard=activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Veyra export metrics",report?:""))
                            pick()
                        }.setPositiveButton("Save MP4"){_,_->pick()}
                        .setOnCancelListener{refresh.run()}.show()
                }else failure("Composition export failed",reason?:"No output")
            }
        }
    }
    fun pick(){
        val file=pending?:return
        if(!file.isFile||copying)return
        val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("video/mp4").putExtra(Intent.EXTRA_TITLE,"Veyra-"+System.currentTimeMillis()+".mp4")
        try{activity.startActivityForResult(intent,PICK)}catch(_:Exception){toast("Cannot open save picker")}
    }
    fun result(code:Int,data:Intent?){
        val uri=data?.data
        if(code==Activity.RESULT_OK&&uri!=null)save(uri)
        else if(pending!=null)toast("Export retained temporarily; use Save last export")
    }
    private fun save(destination:Uri){
        val file=pending
        if(file==null||!file.isFile||copying){toast("No completed export");return}
        copying=true
        val saving=AlertDialog.Builder(activity).setTitle("Saving MP4").setMessage("Copying completed video to selected destination…").setCancelable(false).create()
        saving.show()
        val resolver=activity.applicationContext.contentResolver
        io.execute{
            val error=try{
                file.inputStream().use{input->
                    val output=resolver.openOutputStream(destination,"wt")?:throw IOException("Cannot open destination")
                    output.use{input.copyTo(it,256*1024);it.flush()}
                }
                null
            }catch(e:Exception){e.message?:e.javaClass.simpleName}
            if(error==null)file.delete()
            activity.runOnUiThread{
                copying=false
                if(error==null)pending=null
                if(!alive())return@runOnUiThread
                saving.dismiss()
                if(error==null)toast("MP4 saved successfully")
                else AlertDialog.Builder(activity).setTitle("Save failed")
                    .setMessage(error+"\nThe private rendered file is retained. The selected destination may contain a partial copy.")
                    .setNegativeButton("Close",null).setPositiveButton("Retry"){_,_->pick()}.show()
                refresh.run()
            }
        }
    }
}
