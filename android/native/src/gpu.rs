//! Persistent, lazily initialized Vulkan context; serialized offscreen rendering.
use std::sync::{mpsc,Mutex};
use veyra_core::texture_pool::{Pool,TextureKey};
const BUDGET:u64=32*1024*1024;
fn key(w:u32,h:u32)->TextureKey{TextureKey{width:w,height:h,bytes_per_pixel:4,format:1,usage:3}}
fn allocate(device:&wgpu::Device,k:TextureKey)->wgpu::Texture{device.create_texture(&wgpu::TextureDescriptor{label:Some("Pooled RGBA8 target"),size:wgpu::Extent3d{width:k.width,height:k.height,depth_or_array_layers:1},mip_level_count:1,sample_count:1,dimension:wgpu::TextureDimension::D2,format:wgpu::TextureFormat::Rgba8Unorm,usage:wgpu::TextureUsages::RENDER_ATTACHMENT|wgpu::TextureUsages::COPY_SRC,view_formats:&[]})}
use std::sync::atomic::{AtomicU64,Ordering};
static CONTEXT:Mutex<Option<Context>>=Mutex::new(None);
static GENERATION:AtomicU64=AtomicU64::new(0);
struct Context {buffer:wgpu::Buffer,pipeline:wgpu::RenderPipeline,pool:Pool<wgpu::Texture>,queue:wgpu::Queue,device:wgpu::Device,info:wgpu::AdapterInfo,max_texture:u32,generation:u64,frames:u64,_instance:wgpu::Instance}
pub fn release(){let mut guard=CONTEXT.lock().unwrap_or_else(|e|e.into_inner());*guard=None;}
pub fn trim(){let mut guard=CONTEXT.lock().unwrap_or_else(|e|e.into_inner());if let Some(c)=guard.as_mut(){c.pool.trim();}}
pub fn smoke()->Result<Value,String>{let mut guard=CONTEXT.lock().map_err(|_|"GPU context lock poisoned")?;if guard.is_none(){*guard=Some(pollster::block_on(init())?);}let result=pollster::block_on(guard.as_mut().unwrap().render());if result.is_err(){*guard=None;}result}
use serde_json::{json,Value};
const W:u32=256;
const H:u32=128;
const SHADER:&str=r#"
@vertex fn vs(@builtin(vertex_index) i:u32)->@builtin(position) vec4<f32>{
 var p=array<vec2<f32>,3>(vec2<f32>(-1.0,-1.0),vec2<f32>(3.0,-1.0),vec2<f32>(-1.0,3.0));
 return vec4<f32>(p[i],0.0,1.0);
}
@fragment fn fs(@builtin(position) p:vec4<f32>)->@location(0) vec4<f32>{
 return vec4<f32>(p.x/256.0,p.y/128.0,0.5,1.0);
}
"#;
async fn init()->Result<Context,String>{
 let instance=wgpu::Instance::new(wgpu::InstanceDescriptor{backends:wgpu::Backends::VULKAN,..Default::default()});
 let adapter=instance.request_adapter(&wgpu::RequestAdapterOptions{power_preference:wgpu::PowerPreference::HighPerformance,compatible_surface:None,force_fallback_adapter:false}).await.ok_or("No Vulkan adapter found")?;
 let info=adapter.get_info();if info.backend!=wgpu::Backend::Vulkan{return Err("Unexpected GPU backend".into());}
 let limits=adapter.limits();let max_texture=limits.max_texture_dimension_2d;
 let (device,queue)=adapter.request_device(&wgpu::DeviceDescriptor{label:Some("Veyra Vulkan smoke"),required_features:wgpu::Features::empty(),required_limits:wgpu::Limits::downlevel_defaults().using_resolution(limits)},None).await.map_err(|e|e.to_string())?;
 device.push_error_scope(wgpu::ErrorFilter::Validation);
 let shader=device.create_shader_module(wgpu::ShaderModuleDescriptor{label:Some("Gradient"),source:wgpu::ShaderSource::Wgsl(SHADER.into())});
 let pipeline=device.create_render_pipeline(&wgpu::RenderPipelineDescriptor{label:Some("Gradient pipeline"),layout:None,vertex:wgpu::VertexState{module:&shader,entry_point:"vs",buffers:&[]},fragment:Some(wgpu::FragmentState{module:&shader,entry_point:"fs",targets:&[Some(wgpu::ColorTargetState{format:wgpu::TextureFormat::Rgba8Unorm,blend:None,write_mask:wgpu::ColorWrites::ALL})]}),primitive:Default::default(),depth_stencil:None,multisample:Default::default(),multiview:None});
 let buffer=device.create_buffer(&wgpu::BufferDescriptor{label:Some("Readback"),size:(W*H*4) as u64,usage:wgpu::BufferUsages::COPY_DST|wgpu::BufferUsages::MAP_READ,mapped_at_creation:false});
 if let Some(e)=device.pop_error_scope().await{return Err(e.to_string());}
 Ok(Context{buffer,pipeline,pool:Pool::new(BUDGET),queue,device,info,max_texture,generation:GENERATION.fetch_add(1,Ordering::Relaxed)+1,frames:0,_instance:instance})
}
impl Context {
 async fn render(&mut self)->Result<Value,String>{
 let start=std::time::Instant::now();
 let Self{buffer,pipeline,pool,queue,device,..}=self;
 let k=key(W,H);
 let pixels=pool.with_resource(k,||Ok(allocate(device,k)),|texture|pollster::block_on(async {
 let view=texture.create_view(&Default::default());
 device.push_error_scope(wgpu::ErrorFilter::Validation);
 let mut encoder=device.create_command_encoder(&Default::default());
 {let mut pass=encoder.begin_render_pass(&wgpu::RenderPassDescriptor{label:Some("Gradient pass"),color_attachments:&[Some(wgpu::RenderPassColorAttachment{view:&view,resolve_target:None,ops:wgpu::Operations{load:wgpu::LoadOp::Clear(wgpu::Color::BLACK),store:wgpu::StoreOp::Store}})],depth_stencil_attachment:None,timestamp_writes:None,occlusion_query_set:None});pass.set_pipeline(&pipeline);pass.draw(0..3,0..1);}
 encoder.copy_texture_to_buffer(wgpu::ImageCopyTexture{texture:&texture,mip_level:0,origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},wgpu::ImageCopyBuffer{buffer:&buffer,layout:wgpu::ImageDataLayout{offset:0,bytes_per_row:Some(W*4),rows_per_image:Some(H)}},wgpu::Extent3d{width:W,height:H,depth_or_array_layers:1});
 queue.submit(Some(encoder.finish()));
 let slice=buffer.slice(..);let (tx,rx)=mpsc::channel();slice.map_async(wgpu::MapMode::Read,move|r|{let _=tx.send(r);});device.poll(wgpu::Maintain::Wait);
 if let Some(e)=device.pop_error_scope().await{return Err(e.to_string());}
 rx.recv().map_err(|e|e.to_string())?.map_err(|e|e.to_string())?;
 let bytes=slice.get_mapped_range();let check=|x:u32,y:u32|{let i=((y*W+x)*4)as usize;let expected=[((x as f32+0.5)*255.0/W as f32).round()as u8,((y as f32+0.5)*255.0/H as f32).round()as u8,128,255];bytes[i..i+4].iter().zip(expected).all(|(a,b)|a.abs_diff(b)<=2)};
 let verified=check(16,16)&&check(230,110)&&check(128,64);
 let pixels:Vec<u32>=bytes.chunks_exact(4).map(|p|u32::from_be_bytes([p[3],p[0],p[1],p[2]])).collect();drop(bytes);buffer.unmap();
 if !verified{return Err("GPU pixel verification failed".into());}
 Ok(pixels)
 }))?;
 let stats=pool.stats();
 self.frames+=1;
 Ok(json!({"adapter":self.info.name,"backend":"Vulkan","driver":self.info.driver,"device_type":format!("{:?}",self.info.device_type),"max_texture_dimension":self.max_texture,"width":W,"height":H,"pixels":pixels,"verified":true,"context_generation":self.generation,"frames_rendered":self.frames,"render_readback_ms":start.elapsed().as_secs_f64()*1000.0,"pool_hits":stats.hits,"pool_misses":stats.misses,"pool_evictions":stats.evictions,"pool_bytes":stats.bytes,"pool_peak":stats.peak,"pool_count":stats.count,"pool_budget":stats.budget}))
 }
}

pub fn compositor_smoke()->Result<Value,String>{let mut guard=CONTEXT.lock().map_err(|_|"GPU context lock poisoned")?;if guard.is_none(){*guard=Some(pollster::block_on(init())?);}let c=guard.as_ref().unwrap();super::compositor::smoke(&c.device,&c.queue)}

pub fn composite_pixels(canvas:[u32;2],layers:&[super::compositor::PixelLayer],pixels:&[i32])->Result<Vec<i32>,String>{
 let mut guard=CONTEXT.lock().map_err(|_|"GPU context lock poisoned")?;
 if guard.is_none(){*guard=Some(pollster::block_on(init())?);}
 let c=guard.as_ref().ok_or("GPU context unavailable")?;
 super::compositor::render_pixels(&c.device,&c.queue,canvas,layers,pixels)
}

struct ExportTarget{renderer:super::live_layers::Renderer,texture:wgpu::Texture,buffer:wgpu::Buffer,width:u32,height:u32,row:u32,generation:u64}
thread_local!{static EXPORT_TARGET:std::cell::RefCell<Option<ExportTarget>>=const{std::cell::RefCell::new(None)};}
pub fn export_close(){EXPORT_TARGET.with(|s|*s.borrow_mut()=None);}
pub fn export_frame(canvas:[u32;2],output:[u32;2],inputs:&[super::live_layers::Input])->Result<Vec<u8>,String>{
 let [w,h]=output;
 if w<2||h<2||w>1920||h>1920||w%2!=0||h%2!=0||w*h>2_073_600{return Err("invalid export extent".into());}
 let mut guard=CONTEXT.lock().map_err(|_|"GPU context lock poisoned")?;
 if guard.is_none(){*guard=Some(pollster::block_on(init())?);}
 let c=guard.as_ref().ok_or("GPU unavailable")?;
 let device=&c.device;let queue=&c.queue;
 device.push_error_scope(wgpu::ErrorFilter::Validation);
 let result=EXPORT_TARGET.with(|slot|->Result<Vec<u8>,String>{
  let mut slot=slot.borrow_mut();
  if slot.as_ref().map_or(true,|s|s.width!=w||s.height!=h||s.generation!=c.generation){
   let row=(w*4+255)&!255;
   let texture=device.create_texture(&wgpu::TextureDescriptor{label:Some("Offline composition"),size:wgpu::Extent3d{width:w,height:h,depth_or_array_layers:1},mip_level_count:1,sample_count:1,dimension:wgpu::TextureDimension::D2,format:wgpu::TextureFormat::Rgba8Unorm,usage:wgpu::TextureUsages::RENDER_ATTACHMENT|wgpu::TextureUsages::COPY_SRC,view_formats:&[]});
   let buffer=device.create_buffer(&wgpu::BufferDescriptor{label:Some("Offline readback"),size:u64::from(row*h),usage:wgpu::BufferUsages::COPY_DST|wgpu::BufferUsages::MAP_READ,mapped_at_creation:false});
   *slot=Some(ExportTarget{renderer:super::live_layers::Renderer::new(device,wgpu::TextureFormat::Rgba8Unorm),texture,buffer,width:w,height:h,row,generation:c.generation});
  }
  let target=slot.as_mut().ok_or("export target unavailable")?;
  target.renderer.update(device,queue,canvas,inputs)?;
  let view=target.texture.create_view(&Default::default());
  let mut encoder=device.create_command_encoder(&Default::default());
  {let mut pass=encoder.begin_render_pass(&wgpu::RenderPassDescriptor{label:Some("Offline composite"),color_attachments:&[Some(wgpu::RenderPassColorAttachment{view:&view,resolve_target:None,ops:wgpu::Operations{load:wgpu::LoadOp::Clear(wgpu::Color::BLACK),store:wgpu::StoreOp::Store}})],depth_stencil_attachment:None,timestamp_writes:None,occlusion_query_set:None});target.renderer.draw(&mut pass,w,h);}
  encoder.copy_texture_to_buffer(wgpu::ImageCopyTexture{texture:&target.texture,mip_level:0,origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},wgpu::ImageCopyBuffer{buffer:&target.buffer,layout:wgpu::ImageDataLayout{offset:0,bytes_per_row:Some(target.row),rows_per_image:Some(h)}},wgpu::Extent3d{width:w,height:h,depth_or_array_layers:1});
  queue.submit(Some(encoder.finish()));
  let slice=target.buffer.slice(..);let(tx,rx)=std::sync::mpsc::channel();slice.map_async(wgpu::MapMode::Read,move|r|{let _=tx.send(r);});device.poll(wgpu::Maintain::Wait);
  rx.recv().map_err(|e|e.to_string())?.map_err(|e|e.to_string())?;
  let bytes=slice.get_mapped_range();
  let result=veyra_core::export_pixels::rgba_to_i420(&bytes,w as usize,h as usize,target.row as usize).map_err(str::to_owned);
  drop(bytes);target.buffer.unmap();result
 });
 if let Some(e)=pollster::block_on(device.pop_error_scope()){export_close();return Err(e.to_string());}result
}
