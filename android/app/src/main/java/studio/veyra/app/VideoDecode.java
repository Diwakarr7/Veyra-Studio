package studio.veyra.app;

import android.content.Context;
import android.net.Uri;
import android.media.*;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.os.Build;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** Bounded decode diagnostic: real CPU-readable YUV frames, no playback clock. */
final class VideoDecode {
 static final int MAX_FRAMES=30;
 static final long TIMEOUT_NS=15_000_000_000L;
 private static int rank(MediaCodecInfo info){
  if(Build.VERSION.SDK_INT>=29)return info.isHardwareAccelerated()?0:info.isSoftwareOnly()?2:1;
  String name=info.getName().toLowerCase(java.util.Locale.ROOT);
  return name.startsWith("omx.google.")||name.startsWith("c2.android.")?2:1;
 }
 private static String classification(MediaCodecInfo info){
  if(Build.VERSION.SDK_INT>=29)return info.isHardwareAccelerated()?"Hardware accelerated":info.isSoftwareOnly()?"Software":"Unclassified";
  return rank(info)==2?"Likely software (name heuristic)":"Unknown (Android API <29)";
 }
 static JSONObject run(Context context,Uri uri,AtomicBoolean cancel)throws Exception{return run(context,uri,cancel,null);}
 static JSONObject run(Context context,Uri uri,AtomicBoolean cancel,java.util.function.Consumer<VideoFrame> sink)throws Exception{return run(context,uri,cancel,sink,0,false);}
 static JSONObject stream(Context context,Uri uri,AtomicBoolean cancel,java.util.function.Consumer<VideoFrame> sink,long seekUs,boolean playing)throws Exception{return run(context,uri,cancel,sink,seekUs,playing);}
 private static JSONObject run(Context context,Uri uri,AtomicBoolean cancel,java.util.function.Consumer<VideoFrame> sink,long seekUs,boolean playing)throws Exception{
  MediaExtractor probe=new MediaExtractor();
  ArrayList<MediaCodecInfo> candidates=new ArrayList<>();
  String mime;int track=-1;
  try{
   probe.setDataSource(context,uri,null);MediaFormat format=null;
   for(int i=0;i<probe.getTrackCount();i++){
    MediaFormat f=probe.getTrackFormat(i);String type=f.getString(MediaFormat.KEY_MIME);
    if(type!=null&&type.startsWith("video/")){track=i;format=f;break;}
   }
   if(format==null)throw new java.io.IOException("No video track");
   mime=format.getString(MediaFormat.KEY_MIME);
   int w=format.getInteger(MediaFormat.KEY_WIDTH),h=format.getInteger(MediaFormat.KEY_HEIGHT);
   if(w<=0||h<=0||(long)w*h>33_177_600L)throw new java.io.IOException("Frame dimensions exceed diagnostic limit (8K pixels)");
   for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
    if(info.isEncoder())continue;
    try{
     MediaCodecInfo.CodecCapabilities cap=info.getCapabilitiesForType(mime);
     if(cap.isFormatSupported(format))candidates.add(info);
    }catch(IllegalArgumentException ignored){}
   }
  }finally{probe.release();}
  candidates.sort(Comparator.comparingInt(VideoDecode::rank));
  if(candidates.isEmpty())throw new java.io.IOException("No decoder advertises support for "+mime);
  ArrayList<String> failures=new ArrayList<>();
  long deadline=System.nanoTime()+TIMEOUT_NS;
  for(MediaCodecInfo info:candidates){
   if(cancel.get())throw new java.util.concurrent.CancellationException();
   if(System.nanoTime()>=deadline)break;
   try{
    JSONObject result=decode(context,uri,track,info,cancel,deadline,sink,seekUs,playing);
    result.put("fallback_attempts",failures.size());result.put("prior_failures",new org.json.JSONArray(failures));return result;
   }catch(java.util.concurrent.CancellationException e){throw e;}
   catch(Exception e){failures.add(info.getName()+": "+e.getClass().getSimpleName()+" "+e.getMessage());}
  }
  throw new java.io.IOException("No decoder produced readable frames: "+android.text.TextUtils.join("; ",failures));
 }
 private static JSONObject decode(Context context,Uri uri,int track,MediaCodecInfo info,AtomicBoolean cancel,long deadline,java.util.function.Consumer<VideoFrame> sink,long seekUs,boolean playing)throws Exception{
  MediaExtractor extractor=new MediaExtractor();MediaCodec codec=null;boolean started=false;
  try{
   extractor.setDataSource(context,uri,null);extractor.selectTrack(track);if(seekUs>0)extractor.seekTo(seekUs,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
   MediaFormat format=extractor.getTrackFormat(track);
   format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
   codec=MediaCodec.createByCodecName(info.getName());codec.configure(format,null,null,0);codec.start();started=true;
   long start=System.nanoTime(),first=Long.MIN_VALUE,last=Long.MIN_VALUE;int frames=0,width=0,height=0,checksum=0;boolean inputEos=false,outputEos=false;
   MediaCodec.BufferInfo bufferInfo=new MediaCodec.BufferInfo();
   while((playing||frames<(sink==null?MAX_FRAMES:1))&&!outputEos&&System.nanoTime()<deadline){
    if(cancel.get())throw new java.util.concurrent.CancellationException();
    if(!inputEos){
     int index=codec.dequeueInputBuffer(5000);
     if(index>=0){
      ByteBuffer input=codec.getInputBuffer(index);if(input==null)throw new java.io.IOException("Missing codec input buffer");
      input.clear();long sampleSize=Build.VERSION.SDK_INT>=28?extractor.getSampleSize():-1;
      if(sampleSize>input.capacity())throw new java.io.IOException("Encoded sample exceeds codec buffer");
      int size=extractor.readSampleData(input,0);
      if(size<0){codec.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEos=true;}
      else{
       if((extractor.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0)throw new java.io.IOException("Encrypted media not supported");
       codec.queueInputBuffer(index,0,size,extractor.getSampleTime(),0);extractor.advance();
      }
     }
    }
    int out=codec.dequeueOutputBuffer(bufferInfo,5000);
    if(out>=0){
     try{
      outputEos=(bufferInfo.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
      if(bufferInfo.size>0&&(bufferInfo.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
       try(Image image=codec.getOutputImage(out)){
        if(image==null||image.getFormat()!=ImageFormat.YUV_420_888)throw new java.io.IOException("Decoder did not expose flexible YUV output");
        Rect crop=image.getCropRect();width=crop.width();height=crop.height();
        Image.Plane[] planes=image.getPlanes();if(planes.length!=3||width<=0||height<=0)throw new java.io.IOException("Invalid decoded image");
        // Read bounded samples from all three planes respecting row and pixel strides.
        for(int p=0;p<3;p++){
         Image.Plane plane=planes[p];ByteBuffer bytes=plane.getBuffer();int shift=p==0?0:1;
         int x=(crop.left+(width/2))>>shift,y=(crop.top+(height/2))>>shift;
         long offset=(long)bytes.position()+(long)y*plane.getRowStride()+(long)x*plane.getPixelStride();
         if(offset<bytes.position()||offset>=bytes.limit())throw new java.io.IOException("Invalid YUV plane stride");
         checksum=31*checksum+(bytes.get((int)offset)&255);
        }
        if(sink!=null&&bufferInfo.presentationTimeUs<seekUs)continue;
        if(sink!=null)sink.accept(VideoFrame.copy(image,codec.getOutputFormat(),format,bufferInfo.presentationTimeUs));
        if(playing)deadline=System.nanoTime()+TIMEOUT_NS;
        if(frames==0)first=bufferInfo.presentationTimeUs;
        last=bufferInfo.presentationTimeUs;frames++;
       }
      }
     }finally{codec.releaseOutputBuffer(out,false);}
    }
   }
   if(cancel.get())throw new java.util.concurrent.CancellationException();
   if(frames==0||(!outputEos&&(playing||frames<(sink==null?MAX_FRAMES:1))))throw new java.io.IOException("Decode timed out before sample completed");
   JSONObject result=new JSONObject();result.put("decoder",info.getName());result.put("classification",classification(info));
   result.put("mime",format.getString(MediaFormat.KEY_MIME));result.put("frames",frames);result.put("width",width);result.put("height",height);
   result.put("first_pts_us",first);result.put("last_pts_us",last);result.put("sample_checksum",Integer.toUnsignedLong(checksum));
   result.put("elapsed_ms",(System.nanoTime()-start)/1e6);result.put("end_of_stream",outputEos);return result;
  }finally{
   if(codec!=null){if(started)try{codec.stop();}catch(Exception ignored){}try{codec.release();}catch(Exception ignored){}}
   extractor.release();
  }
 }
}
