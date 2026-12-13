package studio.veyra.app;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.widget.Toast;
public final class UpdateReceiver extends BroadcastReceiver {
 @Override public void onReceive(Context context,Intent intent){
  if(!"studio.veyra.app.UPDATE_RESULT".equals(intent.getAction()))return;
  int status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
  if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
   Intent confirm=intent.getParcelableExtra(Intent.EXTRA_INTENT);
   if(confirm!=null){confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);try{context.startActivity(confirm);}catch(Exception e){Toast.makeText(context,"Open Android installer to confirm the update.",Toast.LENGTH_LONG).show();}}
  }else if(status==PackageInstaller.STATUS_SUCCESS){
   Intent launch=context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
   if(launch!=null){launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TASK);try{context.startActivity(launch);}catch(Exception ignored){}}
  }else{
   context.getSharedPreferences("updates",Context.MODE_PRIVATE).edit().remove("pending_version").apply();
   Toast.makeText(context,"Update not installed: "+intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),Toast.LENGTH_LONG).show();
  }
 }
}
