package studio.veyra.app;

import android.content.Context;
import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.graphics.BitmapFactory;
import org.json.JSONObject;

/** Reads metadata only; never copies or modifies source files. */
final class MediaProbe {
 private static void number(JSONObject out,String key,MediaFormat f,String field)throws Exception{
  if(f.containsKey(field)){try{int v=f.getInteger(field);if(v>0)out.put(key,v);}catch(RuntimeException ignored){}}
 }
 static JSONObject read(Context context,Uri uri)throws Exception{
  if(!"content".equals(uri.getScheme()))throw new IllegalArgumentException("Only document content URIs are supported");
  ContentResolver resolver=context.getContentResolver();
  JSONObject out=new JSONObject();out.put("uri",uri.toString());
  String name="Imported media";String mime=resolver.getType(uri);
  try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
   if(c!=null&&c.moveToFirst()){if(!c.isNull(0))name=c.getString(0);if(!c.isNull(1)&&c.getLong(1)>=0)out.put("size_bytes",c.getLong(1));}
  }catch(RuntimeException ignored){}
  out.put("name",name==null||name.trim().isEmpty()?"Imported media":name);
  if(mime!=null&&mime.startsWith("image/")){
   BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
   try(java.io.InputStream in=resolver.openInputStream(uri)){if(in==null)throw new java.io.IOException("Cannot open image");BitmapFactory.decodeStream(in,null,options);}
   if(options.outWidth<=0||options.outHeight<=0)throw new java.io.IOException("Unsupported or damaged image");
   out.put("mime",mime);out.put("width",options.outWidth);out.put("height",options.outHeight);return out;
  }
  MediaExtractor extractor=new MediaExtractor();boolean video=false,audio=false;long duration=-1;
  try{
   extractor.setDataSource(context,uri,null);
   for(int i=0;i<extractor.getTrackCount();i++){
    MediaFormat f=extractor.getTrackFormat(i);String codec=f.getString(MediaFormat.KEY_MIME);if(codec==null)continue;
    if(f.containsKey(MediaFormat.KEY_DURATION)){try{duration=Math.max(duration,f.getLong(MediaFormat.KEY_DURATION));}catch(RuntimeException ignored){}}
    if(codec.startsWith("video/")&&!video){video=true;out.put("video_codec",codec);number(out,"width",f,MediaFormat.KEY_WIDTH);number(out,"height",f,MediaFormat.KEY_HEIGHT);
     if(f.containsKey(MediaFormat.KEY_FRAME_RATE)){try{double fps;try{fps=f.getInteger(MediaFormat.KEY_FRAME_RATE);}catch(RuntimeException ex){fps=f.getFloat(MediaFormat.KEY_FRAME_RATE);}if(Double.isFinite(fps)&&fps>0)out.put("fps",fps);}catch(RuntimeException ignored){}}
    }else if(codec.startsWith("audio/")&&!audio){audio=true;out.put("audio_codec",codec);number(out,"sample_rate",f,MediaFormat.KEY_SAMPLE_RATE);number(out,"channels",f,MediaFormat.KEY_CHANNEL_COUNT);}
   }
  }finally{extractor.release();}
  if(!video&&!audio)throw new java.io.IOException("No supported audio/video tracks found");
  out.put("mime",mime!=null&&mime.startsWith(video?"video/":"audio/")?mime:(video?"video/unknown":"audio/unknown"));
  if(duration>=0)out.put("duration_ms",duration/1000);
  MediaMetadataRetriever retriever=new MediaMetadataRetriever();
  try{
   retriever.setDataSource(context,uri);
   String d=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);if(d!=null&&Long.parseLong(d)>=0)out.put("duration_ms",Long.parseLong(d));
   if(video){String rot=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);if(rot!=null){int v=Integer.parseInt(rot);if(v==0||v==90||v==180||v==270)out.put("rotation",v);}
    if(!out.has("fps")){String rate=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE);if(rate!=null){double f=Double.parseDouble(rate);if(Double.isFinite(f)&&f>0)out.put("fps",f);}}
   }
  }catch(Exception ignored){}finally{try{retriever.release();}catch(Exception ignored){}}
  return out;
 }
 static boolean accessible(Context context,String raw){
  try(android.os.ParcelFileDescriptor fd=context.getContentResolver().openFileDescriptor(Uri.parse(raw),"r")){return fd!=null;}catch(Exception e){return false;}
 }
}
