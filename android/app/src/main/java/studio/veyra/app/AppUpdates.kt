package studio.veyra.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.function.BooleanSupplier

/** Release checks and signed package updates. Activity owns only UI attachment. */
class AppUpdates(private val activity: Activity) {
    private var busy = false
    private data class Release(val message: String, val url: String? = null, val version: Long = 0)
    private fun version(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    private fun current(): PackageInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
    private fun alive(): Boolean = !activity.isFinishing && !activity.isDestroyed
    fun isBusy(): Boolean = busy

    private fun latest(installed: Long): Release {
        val conn = URL("https://api.github.com/repos/Diwakarr7/Veyra-Studio/releases/latest").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10000; conn.readTimeout = 10000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            val code = conn.responseCode
            if (code == 404) return Release("No published update yet. Installed build: $installed")
            if (code != 200) return Release("Update check unavailable (HTTP $code).")
            val bytes = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    if (bytes.size()+n > 1_048_576) throw IOException("Response too large")
                    bytes.write(buf,0,n)
                }
            }
            val release = JSONObject(bytes.toString("UTF-8"))
            val tag = release.optString("tag_name")
            if (!tag.matches(Regex("build-[0-9]{1,10}"))) throw IOException("Invalid release version")
            val latest = tag.substring(6).toLong()
            if (latest <= installed) return Release("You are up to date. Installed build: $installed")
            val expected = "https://github.com/Diwakarr7/Veyra-Studio/releases/download/$tag/veyra-studio-arm64.apk"
            val assets = release.optJSONArray("assets")
            val found = assets != null && (0 until assets.length()).any { assets.optJSONObject(it)?.optString("browser_download_url") == expected }
            return if (!found) Release("New release found, but no compatible APK asset.")
                else Release("Update available: build $latest (installed $installed). Android checks the APK signature before installation.", expected, latest)
        } finally { conn.disconnect() }
    }

    fun check(status: TextView, attached: BooleanSupplier) {
        if (busy) return
        busy = true
        val installed = try { version(current()) } catch (_: Exception) {
            busy = false; status.text = "Cannot read installed version"; return
        }
        Thread({
            val result = try { latest(installed) } catch (_: Exception) {
                Release("Update check failed. Check your internet connection and try again.")
            }
            activity.runOnUiThread {
                busy = false
                if (!alive() || !attached.asBoolean) return@runOnUiThread
                status.text = result.message
                if (result.url != null) AlertDialog.Builder(activity).setTitle("Update available")
                    .setMessage(result.message+"\n\nDownload and install inside Veyra Studio?")
                    .setNegativeButton("Later",null).setPositiveButton("Update") { _, _ -> download(result.url,result.version) }.show()
                else AlertDialog.Builder(activity).setTitle("Software update").setMessage(result.message).setPositiveButton("OK",null).show()
            }
        }, "veyra-update-check").start()
    }

    private fun download(url: String, version: Long) {
        if (busy) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity).setTitle("Allow app updates")
                .setMessage("Android requires permission to install updates from Veyra Studio. Enable it, return here, then check for updates again.")
                .setNegativeButton("Cancel",null).setPositiveButton("Open settings") { _, _ ->
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.packageName)))
                }.show()
            return
        }
        busy = true
        val progress = ProgressDialog(activity).apply {
            setTitle("Downloading update"); setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max=100; isIndeterminate=true; setCancelable(false); show()
        }
        Thread({
            var file: File? = null
            var conn: HttpURLConnection? = null
            var sessionId = -1
            val pm = activity.packageManager
            val installer = pm.packageInstaller
            val prefs = activity.getSharedPreferences("updates",Context.MODE_PRIVATE)
            try {
                val apk = File.createTempFile("veyra-update-",".apk",activity.cacheDir); file=apk
                val connection = URL(url).openConnection() as HttpURLConnection; conn=connection
                connection.connectTimeout=15000; connection.readTimeout=30000
                val http=connection.responseCode
                if(http!=200)throw IOException("Download HTTP $http")
                val total=connection.contentLengthLong; val limit=512L*1024*1024
                if(total>limit)throw IOException("Update too large")
                var done=0L;var previous=-1
                connection.inputStream.use { input ->
                    apk.outputStream().use { out ->
                        val buf=ByteArray(65536)
                        while(true){
                            val n=input.read(buf);if(n<0)break
                            done+=n;if(done>limit)throw IOException("Update too large")
                            out.write(buf,0,n)
                            if(total>0){
                                val percent=(100*done/total).toInt()
                                if(percent!=previous){previous=percent;activity.runOnUiThread{if(alive()){progress.isIndeterminate=false;progress.progress=percent}}}
                            }
                        }
                        out.fd.sync()
                    }
                }
                if(total>0&&done!=total)throw IOException("Incomplete download")
                val flag=if(Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
                val candidate=pm.getPackageArchiveInfo(apk.absolutePath,flag)?:throw IOException("Unexpected APK package")
                val installed=pm.getPackageInfo(activity.packageName,flag)
                if(candidate.packageName!=activity.packageName)throw IOException("Unexpected APK package")
                val cv=version(candidate);val iv=version(installed)
                if(cv!=version||cv<=iv)throw IOException("Unexpected update version")
                val a=if(Build.VERSION.SDK_INT>=28)candidate.signingInfo?.apkContentsSigners else candidate.signatures
                val b=if(Build.VERSION.SDK_INT>=28)installed.signingInfo?.apkContentsSigners else installed.signatures
                if(a==null||b==null||a.isEmpty()||a.toSet()!=b.toSet())throw IOException("Signing key differs. Existing projects are safe. Do not uninstall.")
                val params=PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(activity.packageName);params.setSize(apk.length())
                sessionId=installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    apk.inputStream().use { input -> session.openWrite("base.apk",0,apk.length()).use { out -> input.copyTo(out,65536);session.fsync(out) } }
                }
                val callback=Intent(activity,UpdateReceiver::class.java).setAction("studio.veyra.app.UPDATE_RESULT")
                val flags=PendingIntent.FLAG_UPDATE_CURRENT or (if(Build.VERSION.SDK_INT>=31)PendingIntent.FLAG_MUTABLE else 0)
                val pending=PendingIntent.getBroadcast(activity,sessionId,callback,flags)
                prefs.edit().putLong("pending_version",version).commit()
                installer.openSession(sessionId).use { it.commit(pending.intentSender) }
                sessionId=-1
                activity.runOnUiThread { busy=false;if(alive()){progress.dismiss();Toast.makeText(activity,"Confirm installation in Android. Reopen Veyra when finished.",Toast.LENGTH_LONG).show()} }
            } catch(e:Exception){
                if(sessionId>=0)try{installer.abandonSession(sessionId)}catch(_:Exception){}
                prefs.edit().remove("pending_version").apply()
                activity.runOnUiThread{busy=false;if(alive()){progress.dismiss();AlertDialog.Builder(activity).setTitle("Update not installed").setMessage(e.message).setPositiveButton("OK",null).show()}}
            }finally{conn?.disconnect();file?.delete()}
        },"veyra-update-download").start()
    }

    fun showUpdatedNotice() {
        val p=activity.getSharedPreferences("updates",Context.MODE_PRIVATE)
        val pending=p.getLong("pending_version",0)
        if(pending==0L)return
        try {
            val code=version(current())
            if(code>=pending){
                p.edit().remove("pending_version").apply()
                AlertDialog.Builder(activity).setTitle("Update installed")
                    .setMessage("Veyra Studio has restarted on build $code. Your local projects are preserved.").setPositiveButton("OK",null).show()
            }
        }catch(_:Exception){}
    }
}
