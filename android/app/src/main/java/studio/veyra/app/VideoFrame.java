package studio.veyra.app;
import android.media.Image;
import android.media.MediaFormat;
import android.graphics.Rect;
import java.nio.ByteBuffer;
/** One tightly packed, bounded 8-bit planar frame. */
final class VideoFrame {
 final int w,h,rotation,standard,range;final long pts;final byte[] y,u,v;final long nativeId;
 private VideoFrame(int w,int h,int rotation,int standard,int range,long pts,byte[] y,byte[] u,byte[] v){this.w=w;this.h=h;this.rotation=rotation;this.standard=standard;this.range=range;this.pts=pts;this.y=y;this.u=u;this.v=v;this.nativeId=0;}
 static VideoFrame nativeFrame(long[] m){return new VideoFrame(m);}
 private VideoFrame(long[] m){nativeId=m[0];w=(int)m[1];h=(int)m[2];rotation=(int)m[3];standard=(int)m[4];range=(int)m[5];pts=m[6];y=null;u=null;v=null;}
 VideoFrame withPts(long timestamp){return nativeId==0?new VideoFrame(w,h,rotation,standard,range,timestamp,y,u,v):nativeFrame(new long[]{nativeId,w,h,rotation,standard,range,timestamp});}
 private static int get(MediaFormat a,MediaFormat b,String key,int fallback){try{if(a.containsKey(key))return a.getInteger(key);if(b.containsKey(key))return b.getInteger(key);}catch(RuntimeException ignored){}return fallback;}
 static VideoFrame copy(Image image,MediaFormat output,MediaFormat source,long pts){
  Rect c=image.getCropRect();int w=c.width(),h=c.height();
  if(w<=0||h<=0||(long)w*h>8_294_400L||(c.left&1)!=0||(c.top&1)!=0)throw new IllegalArgumentException("Preview supports up to 4K UHD pixels and even crop origin");
  int transfer=get(output,source,MediaFormat.KEY_COLOR_TRANSFER,0);
  if(transfer==6||transfer==7)throw new IllegalArgumentException("HDR preview requires future color management");
  int standard=get(output,source,MediaFormat.KEY_COLOR_STANDARD,h>=720?1:2);
  if(standard==0)standard=h>=720?1:2;
  if(standard!=1&&standard!=2&&standard!=4&&standard!=6)throw new IllegalArgumentException("Unsupported color standard");
  int range=get(output,source,MediaFormat.KEY_COLOR_RANGE,2);
  int rot=get(source,source,MediaFormat.KEY_ROTATION,0);if(rot!=0&&rot!=90&&rot!=180&&rot!=270)rot=0;
  Image.Plane[] p=image.getPlanes();
  return new VideoFrame(w,h,rot,standard,range,pts,pack(p[0],c.left,c.top,w,h),pack(p[1],c.left/2,c.top/2,(w+1)/2,(h+1)/2),pack(p[2],c.left/2,c.top/2,(w+1)/2,(h+1)/2));
 }
 private static byte[] pack(Image.Plane plane,int x,int y,int w,int h){
  ByteBuffer b=plane.getBuffer().duplicate();int base=b.position(),row=plane.getRowStride(),pixel=plane.getPixelStride();
  long end=(long)base+(long)(y+h-1)*row+(long)(x+w-1)*pixel;
  if(row<=0||pixel<=0||end>=b.limit())throw new IllegalArgumentException("Invalid plane layout");
  byte[] dst=new byte[Math.multiplyExact(w,h)];
  for(int i=0;i<h;i++){int start=base+(y+i)*row+x*pixel;if(pixel==1){b.position(start);b.get(dst,i*w,w);}else for(int k=0;k<w;k++)dst[i*w+k]=b.get(start+k*pixel);}
  return dst;
 }
}
