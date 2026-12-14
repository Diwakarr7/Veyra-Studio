package studio.veyra.app

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.graphics.Bitmap
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier

/** Diagnostics and GPU resource maintenance share one serial executor across activities. */
class DiagnosticsController(private val activity: Activity) {
    private external fun nativeCoreStatus(): String
    private external fun nativeGpuSmoke(): String
    private external fun nativeCompositorSmoke(): String
    private external fun nativeGpuTrim()
    private external fun nativeGpuRelease()
    companion object {
        private val worker = Executors.newSingleThreadExecutor()
        private val busy = AtomicBoolean(false)
    }
    fun coreStatus(): String = nativeCoreStatus()
    private fun alive(): Boolean = !activity.isDestroyed && !activity.isFinishing
    fun isBusy(): Boolean = busy.get()
    private fun acquire(): Boolean {
        if (busy.compareAndSet(false,true)) return true
        Toast.makeText(activity,"GPU test already running",Toast.LENGTH_SHORT).show()
        return false
    }
    private fun share(report: String) {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,report)
        activity.startActivity(Intent.createChooser(intent,"Share diagnostics"))
    }
    fun shareDiagnostics(details: String) {
        val report = try { EngineDiagnostics.hardware(activity).toString(2)+"\n\n"+details } catch (_: Exception) { details }
        share(report)
    }
    private fun runDialog(title: String, pending: String, failure: String, shareable: Boolean, task: () -> String) {
        if (!acquire()) return
        val dialog = ProgressDialog(activity).apply { setMessage(pending);setCancelable(false);show() }
        worker.execute {
            val report = try { task() } catch(e: Exception) { "$failure: ${e.message}" }
                catch(e: LinkageError) { "$failure: ${e.message}" } finally { busy.set(false) }
            activity.runOnUiThread {
                if (!alive()) return@runOnUiThread
                dialog.dismiss()
                val result = AlertDialog.Builder(activity).setTitle(title).setMessage(report).setPositiveButton("OK",null)
                if (shareable) result.setNeutralButton("Share") { _,_ -> share(report) }
                result.show()
            }
        }
    }
    fun combined() = runDialog("Engine diagnostics","Running engine and hardware checks…","Diagnostics failed",true) {
        "Core: "+nativeCoreStatus()+"\n\n"+EngineDiagnostics.hardware(activity.applicationContext).toString(2)+
            "\n\nVulkan: "+EngineDiagnostics.gpuSummary(nativeGpuSmoke()).toString(2)
    }
    fun compositor() = runDialog("GPU compositor diagnostic","Checking layer transforms and blending…","Compositor test failed",false) {
        JSONObject(nativeCompositorSmoke()).toString(2)
    }
    fun gpu(target: LinearLayout,status: TextView,height: Int,attached: BooleanSupplier) {
        if (!acquire()) return
        worker.execute {
            val output = try { nativeGpuSmoke() } catch (_: Exception) { "{\"error\":\"Native GPU test failed\"}" }
                catch (_: LinkageError) { "{\"error\":\"Native GPU test failed\"}" } finally { busy.set(false) }
            activity.runOnUiThread {
                if (!alive() || !attached.asBoolean) return@runOnUiThread
                try {
                    val r=JSONObject(output)
                    if(r.has("error")){status.text="GPU test failed: "+r.getString("error");return@runOnUiThread}
                    if(!r.optBoolean("verified")){status.text="GPU output was not verified";return@runOnUiThread}
                    status.text=buildString {
                        append("Vulkan pixel test passed")
                        append("\nGPU: "+r.optString("adapter"))
                        append("\nDriver: "+r.optString("driver"))
                        append("\nDevice type: "+r.optString("device_type"))
                        append("\nMax texture dimension: "+r.optInt("max_texture_dimension"))
                        append("\nContext generation: "+r.optLong("context_generation"))
                        append("\nFrames rendered: "+r.optLong("frames_rendered"))
                        append("\nRender + readback: "+String.format(Locale.ROOT,"%.2f ms",r.optDouble("render_readback_ms")))
                        append("\nPool hits / misses: "+r.optLong("pool_hits")+" / "+r.optLong("pool_misses"))
                        append("\nPool evictions: "+r.optLong("pool_evictions"))
                        append("\nEstimated texture bytes: "+r.optLong("pool_bytes")+" / "+r.optLong("pool_budget"))
                        append("\nPeak texture bytes: "+r.optLong("pool_peak"))
                        append("\nCached textures: "+r.optInt("pool_count"))
                    }
                    val w=r.getInt("width");val h=r.getInt("height")
                    check(w==256&&h==128){"Unexpected preview size"}
                    val a=r.getJSONArray("pixels");check(a.length()==w*h){"Invalid preview"}
                    val pixels=IntArray(w*h){a.getLong(it).toInt()}
                    val bitmap=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
                    val image=ImageView(activity).apply {setImageBitmap(bitmap);adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER}
                    target.addView(image,LinearLayout.LayoutParams(-1,height))
                }catch(e:Exception){status.text="GPU result could not be displayed: "+e.message}
            }
        }
    }
    fun maintain(release: Boolean,notify: Boolean) {
        worker.execute {
            val message = try {
                if(release){nativeGpuRelease();"GPU context released"}else{nativeGpuTrim();"Idle textures released"}
            }catch(e:Exception){"GPU maintenance failed: "+e.message}
             catch(e:LinkageError){"GPU maintenance failed: "+e.message}
            if(notify)activity.runOnUiThread{if(alive())Toast.makeText(activity,message,Toast.LENGTH_SHORT).show()}
        }
    }
}
