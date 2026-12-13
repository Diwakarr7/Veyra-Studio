//! Direct Vulkan presentation to an acquired Android native window.
//! All JNI operations are serialized by the Java preview worker.
use std::{ffi::c_void,ptr::NonNull,sync::Mutex,time::Instant};
use raw_window_handle::{AndroidDisplayHandle,AndroidNdkWindowHandle,RawDisplayHandle,RawWindowHandle};
#[link(name="android")]
extern "C" {
 fn ANativeWindow_fromSurface(env:*mut jni::sys::JNIEnv,surface:jni::sys::jobject)->*mut c_void;
 fn ANativeWindow_release(window:*mut c_void);
}
struct Window(NonNull<c_void>);
// ANativeWindow is ref-counted and may be used by the serialized rendering worker.
unsafe impl Send for Window {}
impl Drop for Window{fn drop(&mut self){unsafe{ANativeWindow_release(self.0.as_ptr())}}}
struct Preview {
 // Drop surface before releasing its native window.
 surface:wgpu::Surface<'static>,
 pipeline:wgpu::RenderPipeline,queue:wgpu::Queue,device:wgpu::Device,
 config:wgpu::SurfaceConfiguration,start:Instant,frames:u64,max_dimension:u32,
 _instance:wgpu::Instance,_window:Window,
}
static PREVIEW:Mutex<Option<Preview>>=Mutex::new(None);
const SHADER:&str=r#"
struct Out { @builtin(position) pos:vec4<f32>, @location(0) uv:vec2<f32> };
@vertex fn vs(@builtin(vertex_index) i:u32)->Out {
 var p=array<vec2<f32>,3>(vec2<f32>(-1.,-1.),vec2<f32>(3.,-1.),vec2<f32>(-1.,3.));
 var o:Out; o.pos=vec4<f32>(p[i],0.,1.); o.uv=p[i]*0.5+0.5; return o;
}
@fragment fn fs(i:Out)->@location(0) vec4<f32>{
 let d=length(i.uv-vec2<f32>(0.5,0.5));
 return vec4<f32>(i.uv.x, i.uv.y, 0.35+0.25*cos(d*35.0),1.0);
}"#;
pub fn close(){*PREVIEW.lock().unwrap_or_else(|e|e.into_inner())=None;}
pub fn open(env:&jni::JNIEnv,surface:&jni::objects::JObject,w:u32,h:u32)->Result<String,String>{
 let mut guard=PREVIEW.lock().map_err(|_|"preview lock poisoned")?;*guard=None;
 let ptr=unsafe{ANativeWindow_fromSurface(env.get_raw(),surface.as_raw())};
 let window=Window(NonNull::new(ptr).ok_or("Android surface unavailable")?);
 let preview=pollster::block_on(Preview::new(window,w,h))?;
 let format=format!("{:?}",preview.config.format);*guard=Some(preview);Ok(format)
}
pub fn frame(w:u32,h:u32)->Result<u64,String>{
 let mut guard=PREVIEW.lock().map_err(|_|"preview lock poisoned")?;
 let p=guard.as_mut().ok_or("preview not initialized")?;
 p.frame(w,h)
}
impl Preview {
 async fn new(window:Window,w:u32,h:u32)->Result<Self,String>{
  if w==0||h==0{return Err("invalid surface size".into());}
  let instance=wgpu::Instance::new(wgpu::InstanceDescriptor{backends:wgpu::Backends::VULKAN,..Default::default()});
  // The acquired window outlives the surface, including all submitted GPU work.
  let surface=unsafe{instance.create_surface_unsafe(wgpu::SurfaceTargetUnsafe::RawHandle{
   raw_display_handle:RawDisplayHandle::Android(AndroidDisplayHandle::new()),
   raw_window_handle:RawWindowHandle::AndroidNdk(AndroidNdkWindowHandle::new(window.0)),
  })}.map_err(|e|e.to_string())?;
  let adapter=instance.request_adapter(&wgpu::RequestAdapterOptions{power_preference:wgpu::PowerPreference::HighPerformance,compatible_surface:Some(&surface),force_fallback_adapter:false}).await.ok_or("No surface-compatible Vulkan adapter")?;
  let limits=adapter.limits();let max_dimension=limits.max_texture_dimension_2d;
  if w>max_dimension||h>max_dimension{return Err("surface exceeds adapter limits".into());}
  let (device,queue)=adapter.request_device(&wgpu::DeviceDescriptor{label:Some("Veyra live preview"),required_features:wgpu::Features::empty(),required_limits:wgpu::Limits::downlevel_defaults().using_resolution(limits)},None).await.map_err(|e|e.to_string())?;
  let mut config=surface.get_default_config(&adapter,w,h).ok_or("No compatible surface configuration")?;
  config.present_mode=wgpu::PresentMode::Fifo;
  config.desired_maximum_frame_latency=2;
  device.push_error_scope(wgpu::ErrorFilter::Validation);
  surface.configure(&device,&config);
  let shader=device.create_shader_module(wgpu::ShaderModuleDescriptor{label:Some("Surface shader"),source:wgpu::ShaderSource::Wgsl(SHADER.into())});
  let pipeline=device.create_render_pipeline(&wgpu::RenderPipelineDescriptor{label:Some("Surface pipeline"),layout:None,vertex:wgpu::VertexState{module:&shader,entry_point:"vs",buffers:&[]},fragment:Some(wgpu::FragmentState{module:&shader,entry_point:"fs",targets:&[Some(wgpu::ColorTargetState{format:config.format,blend:None,write_mask:wgpu::ColorWrites::ALL})]}),primitive:Default::default(),depth_stencil:None,multisample:Default::default(),multiview:None});
  if let Some(e)=device.pop_error_scope().await{return Err(e.to_string());}
  Ok(Self{surface,pipeline,queue,device,config,start:Instant::now(),frames:0,max_dimension,_instance:instance,_window:window})
 }
 fn frame(&mut self,w:u32,h:u32)->Result<u64,String>{
  if w==0||h==0{return Ok(self.frames);}
  if w>self.max_dimension||h>self.max_dimension{return Err("surface exceeds adapter limits".into());}
  if self.config.width!=w||self.config.height!=h{self.config.width=w;self.config.height=h;self.surface.configure(&self.device,&self.config);}
  let output=match self.surface.get_current_texture(){
   Ok(v)=>v,
   Err(wgpu::SurfaceError::Lost|wgpu::SurfaceError::Outdated)=>{self.surface.configure(&self.device,&self.config);return Ok(self.frames);},
   Err(wgpu::SurfaceError::Timeout)=>return Ok(self.frames),
   Err(e)=>return Err(e.to_string()),
  };
  let view=output.texture.create_view(&Default::default());
  let mut encoder=self.device.create_command_encoder(&Default::default());
  let t=self.start.elapsed().as_secs_f64();
  {let mut pass=encoder.begin_render_pass(&wgpu::RenderPassDescriptor{label:Some("Live surface"),color_attachments:&[Some(wgpu::RenderPassColorAttachment{view:&view,resolve_target:None,ops:wgpu::Operations{load:wgpu::LoadOp::Clear(wgpu::Color{r:0.08,g:0.08,b:0.1,a:1.}),store:wgpu::StoreOp::Store}})],depth_stencil_attachment:None,timestamp_writes:None,occlusion_query_set:None});
   pass.set_pipeline(&self.pipeline);
   let scale=(0.72+0.22*(t*1.8).sin())as f32;
   let vw=w as f32*scale;let vh=h as f32*scale;
   pass.set_viewport((w as f32-vw)/2.,(h as f32-vh)/2.,vw,vh,0.,1.);
   pass.draw(0..3,0..1);
  }
  self.queue.submit(Some(encoder.finish()));output.present();self.frames+=1;Ok(self.frames)
 }
}
impl Drop for Preview{fn drop(&mut self){self.device.poll(wgpu::Maintain::Wait);}}
