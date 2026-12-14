package studio.veyra.app;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.media.*;
import java.io.IOException;
import java.util.concurrent.CancellationException;

/** SAF permission and hardware codec discovery only; native owns decode and pixels. */
final class NativeVideo {
 private static native int nativeOpen(int fd,long offset,long length,long seek,String codec)throws IOException;
 private static native long[] nativeNext()throws IOException;
 private static native void nativeClose();
 static String hardwareCodec(Context context,Uri uri)throws Exception{
  MediaExtractor ex=new MediaExtractor();
  try{ex.setDataSource(context,uri,null);for(int i=0;i<ex.getTrackCount();i++){
   MediaFormat f=ex.getTrackFormat(i);String mime=f.getString(MediaFormat.KEY_MIME);if(mime==null||!mime.startsWith("video/"))continue;
   if(android.os.Build.VERSION.SDK_INT<29)throw new IOException("Hardware classification requires API 29");
   for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
    if(info.isEncoder()||!info.isHardwareAccelerated())continue;
    try{if(info.getCapabilitiesForType(mime).isFormatSupported(f))return info.getName();}catch(IllegalArgumentException ignored){}
   }break;
  }}finally{ex.release();}throw new IOException("No advertised hardware decoder");
 }
 static void stream(Context context,Uri uri,PlaybackSession session,VulkanPreview target,long seek,boolean play)throws Exception{
  String codec=hardwareCodec(context,uri);
  target.setDecoderDiagnostic("Trying native codec: "+codec);
  try(AssetFileDescriptor afd=context.getContentResolver().openAssetFileDescriptor(uri,"r")){
   if(afd==null||afd.getLength()<=0)throw new IOException("Native decoder requires a bounded file descriptor");
   try{
    if(nativeOpen(afd.getParcelFileDescriptor().getFd(),afd.getStartOffset(),afd.getLength(),seek,codec)!=0)throw new IOException("Native decoder open failed");
    long deadline=System.nanoTime()+15_000_000_000L;boolean seen=false;
    while(!session.cancel.get()){
     long[] m=nativeNext();if(m==null||m.length==0)throw new IOException("Native frame unavailable");
     if(m[0]==0){if(!seen)throw new IOException("No native frame");return;}
     if(m[0]<0){if(System.nanoTime()>deadline)throw new IOException("Native decode timed out");continue;}
     if(m.length!=7)throw new IOException("Invalid native metadata");
     target.setBackend("Rust NDK · "+codec);
     if(!seen)target.setDecoderDiagnostic("Native decoder active: "+codec);
     session.offer(VideoFrame.nativeFrame(m),target,play);seen=true;deadline=System.nanoTime()+15_000_000_000L;
     if(!play)return;
    }
    throw new CancellationException();
   }catch(CancellationException e){throw e;}catch(Exception e){throw new IOException(codec+" · "+e.getMessage(),e);}finally{nativeClose();}
  }
 }
}
