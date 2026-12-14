//! Serialized NDK codec/extractor and CPU-readable AImageReader output.
//! All decoder handles live on the decode worker; frame store is shared with Vulkan.
use std::{ffi::{c_void,c_char,CStr,CString},ptr::null_mut,sync::{Arc,Mutex},collections::VecDeque,time::{Instant,Duration}};
use jni::{JNIEnv,objects::JClass,sys::jlongArray};
type P=*mut c_void;
#[repr(C)] struct Info{offset:i32,size:i32,pts:i64,flags:u32}
#[repr(C)] struct Rect{left:i32,top:i32,right:i32,bottom:i32}
#[link(name="mediandk")]
extern "C"{
 fn AMediaExtractor_new()->P;fn AMediaExtractor_delete(p:P)->i32;
 fn AMediaExtractor_setDataSourceFd(p:P,fd:i32,offset:i64,length:i64)->i32;
 fn AMediaExtractor_getTrackCount(p:P)->usize;fn AMediaExtractor_getTrackFormat(p:P,i:usize)->P;
 fn AMediaExtractor_selectTrack(p:P,i:usize)->i32;fn AMediaExtractor_seekTo(p:P,time:i64,mode:i32)->i32;
 fn AMediaExtractor_readSampleData(p:P,buf:*mut u8,size:usize)->isize;
 fn AMediaExtractor_getSampleTime(p:P)->i64;fn AMediaExtractor_getSampleFlags(p:P)->u32;fn AMediaExtractor_advance(p:P)->bool;
 fn AMediaFormat_delete(p:P)->i32;fn AMediaFormat_getInt32(p:P,key:*const c_char,out:*mut i32)->bool;
 fn AMediaFormat_getString(p:P,key:*const c_char,out:*mut *const c_char)->bool;
 fn AMediaCodec_createCodecByName(name:*const c_char)->P;
 fn AMediaCodec_configure(p:P,f:P,surface:P,crypto:P,flags:u32)->i32;
 fn AMediaCodec_start(p:P)->i32;fn AMediaCodec_stop(p:P)->i32;fn AMediaCodec_delete(p:P)->i32;
 fn AMediaCodec_dequeueInputBuffer(p:P,timeout:i64)->isize;
 fn AMediaCodec_getInputBuffer(p:P,i:usize,size:*mut usize)->*mut u8;
 fn AMediaCodec_queueInputBuffer(p:P,i:usize,offset:usize,size:usize,pts:u64,flags:u32)->i32;
 fn AMediaCodec_dequeueOutputBuffer(p:P,info:*mut Info,timeout:i64)->isize;
 fn AMediaCodec_releaseOutputBuffer(p:P,i:usize,render:bool)->i32;
 fn AMediaCodec_getOutputFormat(p:P)->P;
 fn AImageReader_newWithUsage(w:i32,h:i32,format:i32,usage:u64,max:i32,out:*mut P)->i32;
 fn AMediaFormat_setInt32(p:P,key:*const c_char,value:i32);
 fn AImageReader_delete(p:P);fn AImageReader_getWindow(p:P,out:*mut P)->i32;
 fn AImageReader_acquireNextImage(p:P,out:*mut P)->i32;
 fn AImage_delete(p:P);fn AImage_getFormat(p:P,out:*mut i32)->i32;
 fn AImage_getCropRect(p:P,out:*mut Rect)->i32;
 fn AImage_getNumberOfPlanes(p:P,out:*mut i32)->i32;
 fn AImage_getPlaneData(p:P,i:i32,data:*mut *mut u8,len:*mut i32)->i32;
 fn AImage_getPlaneRowStride(p:P,i:i32,out:*mut i32)->i32;
 fn AImage_getPlanePixelStride(p:P,i:i32,out:*mut i32)->i32;
}
fn ok(stage:&str,n:i32)->Result<(),String>{if n==0{Ok(())}else{Err(format!("{stage}: NDK media status {n}"))}}
unsafe fn val(p:P,k:&[u8],default:i32)->i32{let mut v=default;if !p.is_null(){AMediaFormat_getInt32(p,k.as_ptr().cast(),&mut v);}v}
struct Format(P);impl Drop for Format{fn drop(&mut self){if !self.0.is_null(){unsafe{AMediaFormat_delete(self.0);}}}}
struct Image(P);impl Drop for Image{fn drop(&mut self){if !self.0.is_null(){unsafe{AImage_delete(self.0);}}}}
struct Decoder{ex:P,codec:P,reader:P,started:bool,input_eos:bool,output_eos:bool,seek:i64,rotation:i32,standard:i32,range:i32,transfer:i32,qualcomm:bool}
impl Drop for Decoder{fn drop(&mut self){unsafe{if !self.codec.is_null(){if self.started{AMediaCodec_stop(self.codec);}AMediaCodec_delete(self.codec);}if !self.reader.is_null(){AImageReader_delete(self.reader);}if !self.ex.is_null(){AMediaExtractor_delete(self.ex);}}}}
struct Frame{w:u32,h:u32,rotation:u32,standard:u32,range:u32,pts:i64,planes:[Vec<u8>;3]}
static FRAMES:Mutex<VecDeque<(i64,Arc<Frame>)>>=Mutex::new(VecDeque::new());
static NEXT:std::sync::atomic::AtomicI64=std::sync::atomic::AtomicI64::new(1);
thread_local!{static DECODER:std::cell::RefCell<Option<Decoder>>=const{std::cell::RefCell::new(None)};}
impl Decoder{
 unsafe fn open(fd:i32,offset:i64,length:i64,seek:i64,name:&CStr)->Result<Self,String>{
  let mut d=Self{ex:AMediaExtractor_new(),codec:null_mut(),reader:null_mut(),started:false,input_eos:false,output_eos:false,seek,rotation:0,standard:0,range:2,transfer:0,qualcomm:name.to_bytes().starts_with(b"c2.qti.")||name.to_bytes().starts_with(b"OMX.qcom.")};
  if d.ex.is_null()||offset<0||length<=0{return Err("invalid source".into());}
  ok("extractor source",AMediaExtractor_setDataSourceFd(d.ex,fd,offset,length))?;
  let mut track=None;
  for i in 0..AMediaExtractor_getTrackCount(d.ex){let f=Format(AMediaExtractor_getTrackFormat(d.ex,i));if f.0.is_null(){continue;}let mut mime=std::ptr::null();if AMediaFormat_getString(f.0,b"mime\0".as_ptr().cast(),&mut mime)&&!mime.is_null()&&CStr::from_ptr(mime).to_bytes().starts_with(b"video/"){track=Some((i,f));break;}}
  let (i,f)=track.ok_or("no video track")?;
  let w=val(f.0,b"width\0",0);let h=val(f.0,b"height\0",0);
  if w<=0||h<=0||i64::from(w)*i64::from(h)>8_294_400{return Err("unsupported dimensions".into());}
  d.rotation=val(f.0,b"rotation-degrees\0",0);d.standard=val(f.0,b"color-standard\0",0);d.range=val(f.0,b"color-range\0",2);d.transfer=val(f.0,b"color-transfer\0",0);
  if d.transfer==6||d.transfer==7{return Err("HDR unsupported".into());}
  // Surface decoding may apply rotation itself; use Java fallback for rotated sources.
  if d.rotation!=0{return Err("rotated source uses Java fallback".into());}
  ok("select track",AMediaExtractor_selectTrack(d.ex,i))?;if seek>0{ok("seek",AMediaExtractor_seekTo(d.ex,seek,0))?;}
  // Explicit CPU-read usage for YUV surface output; no protected or PRIVATE buffers.
  ok("reader creation",AImageReader_newWithUsage(w,h,35,3,3,&mut d.reader))?;let mut window=null_mut();ok("reader window",AImageReader_getWindow(d.reader,&mut window))?;
  if window.is_null(){return Err("image reader window unavailable".into());}
  d.codec=AMediaCodec_createCodecByName(name.as_ptr());if d.codec.is_null(){return Err("codec unavailable".into());}
  // Request flexible YUV explicitly instead of relying on the codec default.
  AMediaFormat_setInt32(f.0,b"color-format\0".as_ptr().cast(),0x7f420888);
  ok("codec configure",AMediaCodec_configure(d.codec,f.0,window,null_mut(),0))?;ok("codec start",AMediaCodec_start(d.codec))?;d.started=true;Ok(d)
 }
 unsafe fn image(&self,pts:i64)->Result<Frame,String>{
  let deadline=Instant::now()+Duration::from_millis(500);let mut raw=null_mut();
  loop{let status=AImageReader_acquireNextImage(self.reader,&mut raw);if status==0&&!raw.is_null(){break;}if Instant::now()>=deadline{return Err(format!("image reader timeout {status}"));}std::thread::sleep(Duration::from_millis(2));}
  let img=Image(raw);let mut format=0;let mut count=0;ok("image format",AImage_getFormat(img.0,&mut format))?;ok("image plane count",AImage_getNumberOfPlanes(img.0,&mut count))?;
  if !veyra_core::video_planes::supported_image_format(format,count,self.qualcomm){return Err(format!("unsupported image format {format}, planes {count}"));}
  let mut c=Rect{left:0,top:0,right:0,bottom:0};ok("image crop",AImage_getCropRect(img.0,&mut c))?;
  let w=c.right.checked_sub(c.left).ok_or("crop overflow")?;let h=c.bottom.checked_sub(c.top).ok_or("crop overflow")?;
  if w<=0||h<=0||c.left<0||c.top<0||c.left%2!=0||c.top%2!=0||i64::from(w)*i64::from(h)>8_294_400{return Err("invalid crop".into());}
  // Reclaim only a frame no renderer holds, retaining the newest frames for presentation/reopen.
  let mut planes={let mut q=FRAMES.lock().unwrap_or_else(|e|e.into_inner());if q.len()>=4{let (_,old)=q.pop_front().unwrap();Arc::try_unwrap(old).map(|f|f.planes).unwrap_or_else(|_|[Vec::new(),Vec::new(),Vec::new()])}else{[Vec::new(),Vec::new(),Vec::new()]}};
  let mut rows=[0;3];let mut pixels=[0;3];
  for i in 0..3{let mut ptr=null_mut();let mut len=0;let mut row=0;let mut pixel=0;ok(&format!("plane {i} data (format 0x{format:x})"),AImage_getPlaneData(img.0,i as i32,&mut ptr,&mut len))?;ok("row stride",AImage_getPlaneRowStride(img.0,i as i32,&mut row))?;ok("pixel stride",AImage_getPlanePixelStride(img.0,i as i32,&mut pixel))?;
   if ptr.is_null()||len<=0||row<=0||pixel<=0{return Err(format!("invalid image plane {i}, format 0x{format:x}"));}
   rows[i]=row;pixels[i]=pixel;
   let shift=if i==0{0}else{1};let (pw,ph)=((w+shift)>>shift,(h+shift)>>shift);let x=c.left>>shift;let y=c.top>>shift;
   veyra_core::video_planes::pack_plane_into(std::slice::from_raw_parts(ptr,len as usize),row as usize,pixel as usize,x as usize,y as usize,pw as usize,ph as usize,&mut planes[i]).map_err(|e|format!("plane {i}: {e}; row={row}, pixel={pixel}, len={len}, crop={w}x{h}"))?;
  }
  if !veyra_core::video_planes::valid_yuv_strides(rows,pixels){return Err(format!("unsupported YUV layout 0x{format:x}: rows {rows:?}, pixels {pixels:?}"));}
  let standard=if self.standard==0{if h>=720{1}else{2}}else{self.standard};
  if ![1,2,4,6].contains(&standard)||self.transfer==6||self.transfer==7{return Err("unsupported color metadata".into());}
  Ok(Frame{w:w as u32,h:h as u32,rotation:0,standard:standard as u32,range:self.range as u32,pts,planes})
 }
 unsafe fn next(&mut self)->Result<Option<Frame>,String>{
  if self.output_eos{return Ok(None);}
  let until=Instant::now()+Duration::from_millis(100);
  while Instant::now()<until{
   if !self.input_eos{let i=AMediaCodec_dequeueInputBuffer(self.codec,2000);if i>=0{let mut cap=0;let ptr=AMediaCodec_getInputBuffer(self.codec,i as usize,&mut cap);if ptr.is_null(){return Err("input buffer unavailable".into());}
    let n=AMediaExtractor_readSampleData(self.ex,ptr,cap);
    if n<0{ok("queue input",AMediaCodec_queueInputBuffer(self.codec,i as usize,0,0,0,4))?;self.input_eos=true;}
    else{if n as usize>cap||AMediaExtractor_getSampleFlags(self.ex)&2!=0{return Err("invalid/encrypted sample".into());}let pts=AMediaExtractor_getSampleTime(self.ex);if pts<0{return Err("negative sample timestamp".into());}ok("queue input",AMediaCodec_queueInputBuffer(self.codec,i as usize,0,n as usize,pts as u64,0))?;AMediaExtractor_advance(self.ex);}
   }else if i != -1{return Err(format!("input dequeue {i}"));}}
   let mut info=Info{offset:0,size:0,pts:0,flags:0};let out=AMediaCodec_dequeueOutputBuffer(self.codec,&mut info,2000);
   if out == -2{let f=Format(AMediaCodec_getOutputFormat(self.codec));self.standard=val(f.0,b"color-standard\0",self.standard);self.range=val(f.0,b"color-range\0",self.range);self.transfer=val(f.0,b"color-transfer\0",self.transfer);continue;}
   if out<0{if out != -1&&out != -3{return Err(format!("output dequeue {out}"));}continue;}
   self.output_eos=info.flags&4!=0;
   // Surface outputs may report zero byte size for real frames. Empty EOS is not rendered.
   let render=veyra_core::video_planes::surface_frame(info.size,info.flags,info.pts,self.seek);
   ok("release output",AMediaCodec_releaseOutputBuffer(self.codec,out as usize,render))?;
   if render{return self.image(info.pts).map(Some);}
   if self.output_eos{return Ok(None);}
  }
  Err("retry".into())
 }
}
fn array(env:&JNIEnv,values:&[i64])->jlongArray{match env.new_long_array(values.len() as i32){Ok(a)=>if env.set_long_array_region(&a,0,values).is_ok(){a.into_raw()}else{null_mut()},Err(_)=>null_mut()}}
#[no_mangle]pub extern "system" fn Java_studio_veyra_app_NativeVideo_nativeOpen(mut env:JNIEnv,_:jni::objects::JObject,fd:i32,offset:i64,length:i64,seek:i64,name:jni::objects::JString)->i32{
 std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
  let name=match env.get_string(&name).ok().and_then(|s|CString::new(String::from(s)).ok()){Some(s)=>s,None=>return -1};
  DECODER.with(|d|{*d.borrow_mut()=None;match unsafe{Decoder::open(fd,offset,length,seek,&name)}{Ok(v)=>{*d.borrow_mut()=Some(v);0},Err(e)=>{let _=env.throw_new("java/io/IOException",e);-1}}})
 })).unwrap_or(-1)
}
#[no_mangle]pub extern "system" fn Java_studio_veyra_app_NativeVideo_nativeNext(mut env:JNIEnv,_:jni::objects::JObject)->jlongArray{
 let result=std::panic::catch_unwind(std::panic::AssertUnwindSafe(||DECODER.with(|d|{let mut d=d.borrow_mut();unsafe{d.as_mut().ok_or("decoder closed")?.next()}})));
 match result{Ok(Ok(Some(f)))=>{let id=NEXT.fetch_add(1,std::sync::atomic::Ordering::Relaxed);let meta=[id,f.w as i64,f.h as i64,f.rotation as i64,f.standard as i64,f.range as i64,f.pts];let mut q=FRAMES.lock().unwrap_or_else(|e|e.into_inner());while q.len()>=4{q.pop_front();}q.push_back((id,Arc::new(f)));array(&env,&meta)},Ok(Ok(None))=>array(&env,&[0]),Ok(Err(e)) if e=="retry"=>array(&env,&[-1]),Ok(Err(e))=>{let _=env.throw_new("java/io/IOException",e);null_mut()},Err(_)=>{let _=env.throw_new("java/io/IOException","native decoder panic");null_mut()}}
}
#[no_mangle]pub extern "system" fn Java_studio_veyra_app_NativeVideo_nativeClose(_env:JNIEnv,_:jni::objects::JObject){DECODER.with(|d|*d.borrow_mut()=None);}
#[no_mangle]pub extern "system" fn Java_studio_veyra_app_VulkanPreview_nativeUploadFrame(env:JNIEnv,_:jni::objects::JObject,id:i64)->jni::sys::jstring{
 let result=std::panic::catch_unwind(||{let frame=FRAMES.lock().unwrap_or_else(|e|e.into_inner()).iter().find(|(i,_)|*i==id).map(|(_,f)|Arc::clone(f)).ok_or("native frame expired".to_owned())?;super::surface::upload_ref(frame.w,frame.h,frame.rotation,frame.standard,frame.range,[&frame.planes[0],&frame.planes[1],&frame.planes[2]])});
 let msg=match result{Ok(Ok(()))=>"OK".into(),Ok(Err(e))=>e,Err(_)=>"native frame upload panic".into()};env.new_string(msg).map(|s|s.into_raw()).unwrap_or(null_mut())
}
