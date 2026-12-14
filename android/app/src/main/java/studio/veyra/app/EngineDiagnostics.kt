package studio.veyra.app

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import org.json.JSONArray
import org.json.JSONObject

/** Local diagnostics only; no personal media references or network access. */
object EngineDiagnostics {
    @JvmStatic fun hardware(context: Context): JSONObject {
        val memory = ActivityManager.MemoryInfo()
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        manager.getMemoryInfo(memory)
        return JSONObject().apply {
            put("model", Build.MODEL)
            put("android_api", Build.VERSION.SDK_INT)
            if (Build.VERSION.SDK_INT >= 31) put("soc", Build.SOC_MODEL)
            put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            put("logical_cpus", Runtime.getRuntime().availableProcessors())
            put("ram_mib", memory.totalMem / 1048576)
            put("available_ram_mib", memory.availMem / 1048576)
            put("low_memory", memory.lowMemory)
            put("free_storage_mib", StatFs(context.filesDir.absolutePath).availableBytes / 1048576)
            if (Build.VERSION.SDK_INT >= 29) {
                val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                put("thermal_status", power.currentThermalStatus)
            }
            put("version", context.packageManager.getPackageInfo(context.packageName, 0).versionName)
        }
    }

    @JvmStatic fun gpuSummary(raw: String): JSONObject = JSONObject(raw).apply { remove("pixels") }
}
