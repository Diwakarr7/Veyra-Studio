package studio.veyra.app;
import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.StatFs;
import org.json.JSONObject;

/** Local, shareable diagnostics. No media names, URI, device identifiers or network requests. */
final class EngineDiagnostics {
 static JSONObject hardware(Context c)throws Exception{
  JSONObject j=new JSONObject();
  j.put("model",Build.MODEL);j.put("android_api",Build.VERSION.SDK_INT);
  if(Build.VERSION.SDK_INT>=31)j.put("soc",Build.SOC_MODEL);
  j.put("abis",new org.json.JSONArray(java.util.Arrays.asList(Build.SUPPORTED_ABIS)));
  j.put("logical_cpus",Runtime.getRuntime().availableProcessors());
  ActivityManager am=(ActivityManager)c.getSystemService(Context.ACTIVITY_SERVICE);
  ActivityManager.MemoryInfo m=new ActivityManager.MemoryInfo();am.getMemoryInfo(m);
  j.put("ram_mib",m.totalMem/1048576);j.put("available_ram_mib",m.availMem/1048576);
  j.put("low_memory",m.lowMemory);
  j.put("free_storage_mib",new StatFs(c.getFilesDir().getAbsolutePath()).getAvailableBytes()/1048576);
  if(Build.VERSION.SDK_INT>=29){android.os.PowerManager pm=(android.os.PowerManager)c.getSystemService(Context.POWER_SERVICE);j.put("thermal_status",pm.getCurrentThermalStatus());}
  android.content.pm.PackageInfo pkg=c.getPackageManager().getPackageInfo(c.getPackageName(),0);
  j.put("version",pkg.versionName);return j;
 }
 static JSONObject gpuSummary(String raw)throws Exception{
  JSONObject j=new JSONObject(raw);j.remove("pixels");return j;
 }
}
