package studio.veyra.app;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CancellationException;

/** Retains the codec on ordinary pause. Actual codec ownership stays on the serial decode worker. */
final class PlaybackSession {
 private static native void nativeResetClock();
 private static native long nativeDelayNs(long pts,long now);
 final AtomicBoolean cancel=new AtomicBoolean(false);
 final String uri;
 private boolean paused=false;
 private long rangeIn=-1,rangeOut,rangeStart,rangeEnd,lastSource=-1;
 static final class RangeEnd extends CancellationException{}
 synchronized void setRange(long in,long out,long start,long end){rangeIn=in;rangeOut=out;rangeStart=start;rangeEnd=end;lastSource=-1;}
 synchronized long lastSource(){return lastSource;}
 private long revision=0;
 private long clockRevision=-1;
 PlaybackSession(String uri){this.uri=uri;}
 synchronized void pause(){paused=true;revision++;notifyAll();}
 synchronized void resume(){paused=false;revision++;notifyAll();}
 synchronized void resetTiming(){revision++;notifyAll();}
 synchronized void close(){cancel.set(true);notifyAll();}
 private void check(){if(cancel.get())throw new CancellationException();}
 private void waitForChange(long ms){
  try{wait(ms);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new CancellationException();}
 }
 /** Blocks producer while paused; one in-flight copied frame, no unbounded UI queue. */
 synchronized void offer(VideoFrame frame,VulkanPreview target,boolean paced){
  final long source=frame.pts;
  if(rangeIn>=0){check();if(source>=rangeOut)throw new RangeEnd();if(source<rangeIn||source<=lastSource)return;long mapped=rangeStart+(source-rangeIn);if(mapped>=rangeEnd)throw new RangeEnd();frame=frame.withPts(mapped);}
  long pendingSince=System.nanoTime();
  while(true){
   check();
   if(paused){waitForChange(100);pendingSince=System.nanoTime();continue;}
   if(clockRevision!=revision){nativeResetClock();clockRevision=revision;pendingSince=System.nanoTime();}
   if(target.failed())throw new IllegalStateException("Preview surface unavailable");
   if(target.pending()){
    if(System.nanoTime()-pendingSince>2_000_000_000L)throw new IllegalStateException("Preview frame presentation timed out");
    waitForChange(2);continue;
   }
   long delay=paced?nativeDelayNs(frame.pts,System.nanoTime()):0;
   if(delay>0){waitForChange(Math.max(1,Math.min(10,delay/1_000_000)));continue;}
   check();target.showFrame(frame);lastSource=source;return;
  }
 }
 synchronized void drain(VulkanPreview target){
  long since=System.nanoTime();
  while(target.pending()&&!target.failed()){
   check();if(paused){waitForChange(100);since=System.nanoTime();continue;}
   if(System.nanoTime()-since>2_000_000_000L)throw new IllegalStateException("Final frame presentation timed out");
   waitForChange(2);
  }
  check();
 }
}
