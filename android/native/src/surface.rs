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
 layers:Option<super::live_layers::Renderer>,video:Option<Video>,video_pipeline:wgpu::RenderPipeline,video_layout:wgpu::BindGroupLayout,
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
  let video_shader=device.create_shader_module(wgpu::ShaderModuleDescriptor{label:Some("YUV shader"),source:wgpu::ShaderSource::Wgsl(VIDEO_SHADER.into())});
  let video_pipeline=device.create_render_pipeline(&wgpu::RenderPipelineDescriptor{label:Some("YUV preview"),layout:None,vertex:wgpu::VertexState{module:&video_shader,entry_point:"vs",buffers:&[]},fragment:Some(wgpu::FragmentState{module:&video_shader,entry_point:"fs",targets:&[Some(wgpu::ColorTargetState{format:config.format,blend:None,write_mask:wgpu::ColorWrites::ALL})]}),primitive:Default::default(),depth_stencil:None,multisample:Default::default(),multiview:None});
  let video_layout=video_pipeline.get_bind_group_layout(0);
  if let Some(e)=device.pop_error_scope().await{return Err(e.to_string());}
  Ok(Self{surface,layers:None,video:None,video_pipeline,video_layout,pipeline,queue,device,config,start:Instant::now(),frames:0,max_dimension,_instance:instance,_window:window})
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
  {let mut pass=encoder.begin_render_pass(&wgpu::RenderPassDescriptor{label:Some("Live surface"),color_attachments:&[Some(wgpu::RenderPassColorAttachment{view:&view,resolve_target:None,ops:wgpu::Operations{load:wgpu::LoadOp::Clear(if self.layers.is_some(){wgpu::Color::BLACK}else{wgpu::Color{r:0.08,g:0.08,b:0.1,a:1.}}),store:wgpu::StoreOp::Store}})],depth_stencil_attachment:None,timestamp_writes:None,occlusion_query_set:None});
   if let Some(layers)=&self.layers{layers.draw(&mut pass,w,h);}else if let Some(video)=&self.video{
    pass.set_pipeline(&self.video_pipeline);pass.set_bind_group(0,&video.bind,&[]);
    let aspect=if video.rotation==90||video.rotation==270{video.h as f32/video.w as f32}else{video.w as f32/video.h as f32};
    let vw=(h as f32*aspect).min(w as f32);let vh=vw/aspect;
    pass.set_viewport((w as f32-vw)/2.,(h as f32-vh)/2.,vw,vh,0.,1.);pass.draw(0..3,0..1);
   }else{
   pass.set_pipeline(&self.pipeline);
   let scale=(0.72+0.22*(t*1.8).sin())as f32;
   let vw=w as f32*scale;let vh=h as f32*scale;
   pass.set_viewport((w as f32-vw)/2.,(h as f32-vh)/2.,vw,vh,0.,1.);
   pass.draw(0..3,0..1);
   }
  }
  self.queue.submit(Some(encoder.finish()));output.present();self.frames+=1;Ok(self.frames)
 }
}
impl Drop for Preview{fn drop(&mut self){self.device.poll(wgpu::Maintain::Wait);}}

struct Video{w:u32,h:u32,rotation:u32,bind:wgpu::BindGroup,_planes:[wgpu::Texture;3],_params:wgpu::Buffer}
const VIDEO_SHADER:&str=r#"
struct Out { @builtin(position) pos:vec4<f32>, @location(0) uv:vec2<f32> };
@vertex fn vs(@builtin(vertex_index) i:u32)->Out {
 var p=array<vec2<f32>,3>(vec2<f32>(-1.,-1.),vec2<f32>(3.,-1.),vec2<f32>(-1.,3.));
 var o:Out; o.pos=vec4<f32>(p[i],0.,1.); o.uv=vec2<f32>(p[i].x*0.5+0.5,0.5-p[i].y*0.5); return o;
}
@group(0) @binding(0) var yt:texture_2d<f32>;
@group(0) @binding(1) var ut:texture_2d<f32>;
@group(0) @binding(2) var vt:texture_2d<f32>;
@group(0) @binding(3) var smp:sampler;
@group(0) @binding(4) var<uniform> params:vec4<u32>;
@fragment fn fs(i:Out)->@location(0) vec4<f32>{
 var uv=i.uv;
 switch params.x {case 90u:{uv=vec2<f32>(i.uv.y,1.0-i.uv.x);}case 180u:{uv=1.0-i.uv;}case 270u:{uv=vec2<f32>(1.0-i.uv.y,i.uv.x);}default:{}}
 var y=textureSample(yt,smp,uv).r;
 var u=textureSample(ut,smp,uv).r-128.0/255.0;
 var v=textureSample(vt,smp,uv).r-128.0/255.0;
 if params.z!=1u {y=(y-16.0/255.0)*255.0/219.0;u=u*255.0/224.0;v=v*255.0/224.0;}
 var kr=0.2126;var kb=0.0722;
 if params.y==2u||params.y==4u{kr=0.299;kb=0.114;}else if params.y==6u{kr=0.2627;kb=0.0593;}
 let kg=1.0-kr-kb;
 var rgb=clamp(vec3<f32>(y+2.0*(1.0-kr)*v,y-2.0*kb*(1.0-kb)/kg*u-2.0*kr*(1.0-kr)/kg*v,y+2.0*(1.0-kb)*u),vec3<f32>(0.0),vec3<f32>(1.0));
 if params.w==1u{rgb=select(rgb/12.92,pow((rgb+0.055)/1.055,vec3<f32>(2.4)),rgb>vec3<f32>(0.04045));}
 return vec4<f32>(rgb,1.0);
}"#;
pub fn clear_video(){if let Some(p)=PREVIEW.lock().unwrap_or_else(|e|e.into_inner()).as_mut(){p.video=None;p.layers=None;}}
pub fn upload(w:u32,h:u32,rotation:u32,standard:u32,range:u32,planes:[Vec<u8>;3])->Result<(),String>{upload_ref(w,h,rotation,standard,range,[&planes[0],&planes[1],&planes[2]])}
pub fn upload_ref(w:u32,h:u32,rotation:u32,standard:u32,range:u32,planes:[&[u8];3])->Result<(),String>{
 let mut guard=PREVIEW.lock().map_err(|_|"preview lock poisoned")?;
 let p=guard.as_mut().ok_or("preview not initialized")?;
 p.layers=None;
 if w==0||h==0||w>p.max_dimension||h>p.max_dimension||u64::from(w)*u64::from(h)>8_294_400{return Err("invalid video dimensions".into());}
 let sizes=[(w,h),((w+1)/2,(h+1)/2),((w+1)/2,(h+1)/2)];
 for (i,(a,b)) in sizes.iter().copied().enumerate(){if planes[i].len()!=a as usize*b as usize{return Err("invalid plane length".into());}}
 if let Some(video)=p.video.as_mut(){if video.w==w&&video.h==h{
  p.device.push_error_scope(wgpu::ErrorFilter::Validation);
  for (i,(a,b)) in sizes.iter().copied().enumerate(){p.queue.write_texture(wgpu::ImageCopyTexture{texture:&video._planes[i],mip_level:0,origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},&planes[i],wgpu::ImageDataLayout{offset:0,bytes_per_row:Some(a),rows_per_image:Some(b)},wgpu::Extent3d{width:a,height:b,depth_or_array_layers:1});}
  let bytes:Vec<u8>=[rotation,standard,range,p.config.format.is_srgb() as u32].iter().flat_map(|v|v.to_ne_bytes()).collect();p.queue.write_buffer(&video._params,0,&bytes);video.rotation=rotation;
  if let Some(e)=pollster::block_on(p.device.pop_error_scope()){return Err(e.to_string());}return Ok(());
 }}
 p.device.push_error_scope(wgpu::ErrorFilter::Validation);
 let textures=std::array::from_fn(|i|{let (a,b)=sizes[i];let t=p.device.create_texture(&wgpu::TextureDescriptor{label:Some("Video YUV plane"),size:wgpu::Extent3d{width:a,height:b,depth_or_array_layers:1},mip_level_count:1,sample_count:1,dimension:wgpu::TextureDimension::D2,format:wgpu::TextureFormat::R8Unorm,usage:wgpu::TextureUsages::TEXTURE_BINDING|wgpu::TextureUsages::COPY_DST,view_formats:&[]});
 p.queue.write_texture(wgpu::ImageCopyTexture{texture:&t,mip_level:0,origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},&planes[i],wgpu::ImageDataLayout{offset:0,bytes_per_row:Some(a),rows_per_image:Some(b)},wgpu::Extent3d{width:a,height:b,depth_or_array_layers:1});t});
 let views:Vec<_>=textures.iter().map(|t|t.create_view(&Default::default())).collect();
 let sampler=p.device.create_sampler(&wgpu::SamplerDescriptor{mag_filter:wgpu::FilterMode::Linear,min_filter:wgpu::FilterMode::Linear,..Default::default()});
 let params=p.device.create_buffer(&wgpu::BufferDescriptor{label:Some("Video color params"),size:16,usage:wgpu::BufferUsages::UNIFORM|wgpu::BufferUsages::COPY_DST,mapped_at_creation:false});
 let bytes:Vec<u8>=[rotation,standard,range,p.config.format.is_srgb() as u32].iter().flat_map(|v|v.to_ne_bytes()).collect();p.queue.write_buffer(&params,0,&bytes);
 let bind=p.device.create_bind_group(&wgpu::BindGroupDescriptor{label:Some("Video planes"),layout:&p.video_layout,entries:&[
 wgpu::BindGroupEntry{binding:0,resource:wgpu::BindingResource::TextureView(&views[0])},wgpu::BindGroupEntry{binding:1,resource:wgpu::BindingResource::TextureView(&views[1])},wgpu::BindGroupEntry{binding:2,resource:wgpu::BindingResource::TextureView(&views[2])},wgpu::BindGroupEntry{binding:3,resource:wgpu::BindingResource::Sampler(&sampler)},wgpu::BindGroupEntry{binding:4,resource:params.as_entire_binding()}]});
 if let Some(e)=pollster::block_on(p.device.pop_error_scope()){return Err(e.to_string());}
 p.video=Some(Video{w,h,rotation,bind,_planes:textures,_params:params});Ok(())
}

pub fn upload_layers(canvas:[u32;2],inputs:&[super::live_layers::Input])->Result<(),String>{
 let mut guard=PREVIEW.lock().map_err(|_|"preview lock poisoned")?;
 let p=guard.as_mut().ok_or("preview not initialized")?;
 p.device.push_error_scope(wgpu::ErrorFilter::Validation);
 let result=(||->Result<(),String>{
  if p.layers.is_none(){p.layers=Some(super::live_layers::Renderer::new(&p.device,p.config.format));}
  p.layers.as_mut().ok_or("layer renderer unavailable")?.update(&p.device,&p.queue,canvas,inputs)
 })();
 if let Some(e)=pollster::block_on(p.device.pop_error_scope()){p.layers=None;return Err(e.to_string());}
 if result.is_err(){p.layers=None;}else{p.video=None;}
 result
}
