//! Reusable RGBA texture compositing pipeline. No media decode or CPU readback in render().
use veyra_core::compositor::{Style,Blend,MAX_LAYERS,SHADER};
pub struct Layer<'a>{pub view:&'a wgpu::TextureView,pub size:[u32;2],pub style:Style}
pub struct Compositor{normal:wgpu::RenderPipeline,add:wgpu::RenderPipeline,layout:wgpu::BindGroupLayout,sampler:wgpu::Sampler}
impl Compositor{
 pub fn new(device:&wgpu::Device,format:wgpu::TextureFormat)->Self{
  let layout=device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor{label:Some("Compositor layout"),entries:&[
   wgpu::BindGroupLayoutEntry{binding:0,visibility:wgpu::ShaderStages::FRAGMENT,ty:wgpu::BindingType::Texture{sample_type:wgpu::TextureSampleType::Float{filterable:true},view_dimension:wgpu::TextureViewDimension::D2,multisampled:false},count:None},
   wgpu::BindGroupLayoutEntry{binding:1,visibility:wgpu::ShaderStages::FRAGMENT,ty:wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),count:None},
   wgpu::BindGroupLayoutEntry{binding:2,visibility:wgpu::ShaderStages::VERTEX_FRAGMENT,ty:wgpu::BindingType::Buffer{ty:wgpu::BufferBindingType::Uniform,has_dynamic_offset:false,min_binding_size:std::num::NonZeroU64::new(48)},count:None}
  ]});
  let pipeline_layout=device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor{label:Some("Compositor pipeline layout"),bind_group_layouts:&[&layout],push_constant_ranges:&[]});
  let shader=device.create_shader_module(wgpu::ShaderModuleDescriptor{label:Some("Layer transform"),source:wgpu::ShaderSource::Wgsl(SHADER.into())});
  let pipeline=|blend|device.create_render_pipeline(&wgpu::RenderPipelineDescriptor{
   label:Some("Layer compositor"),layout:Some(&pipeline_layout),vertex:wgpu::VertexState{module:&shader,entry_point:"vs",buffers:&[]},
   fragment:Some(wgpu::FragmentState{module:&shader,entry_point:"fs",targets:&[Some(wgpu::ColorTargetState{format,blend:Some(blend),write_mask:wgpu::ColorWrites::ALL})]}),
   primitive:Default::default(),depth_stencil:None,multisample:Default::default(),multiview:None});
  let normal=pipeline(wgpu::BlendState::ALPHA_BLENDING);
  let add=pipeline(wgpu::BlendState{color:wgpu::BlendComponent{src_factor:wgpu::BlendFactor::SrcAlpha,dst_factor:wgpu::BlendFactor::One,operation:wgpu::BlendOperation::Add},alpha:wgpu::BlendState::ALPHA_BLENDING.alpha});
  let sampler=device.create_sampler(&wgpu::SamplerDescriptor{mag_filter:wgpu::FilterMode::Linear,min_filter:wgpu::FilterMode::Linear,..Default::default()});
  Self{normal,add,layout,sampler}
 }
 pub fn render(&self,device:&wgpu::Device,queue:&wgpu::Queue,encoder:&mut wgpu::CommandEncoder,target:&wgpu::TextureView,canvas:[u32;2],layers:&[Layer<'_>])->Result<(),String>{
  if layers.len()>MAX_LAYERS||canvas.contains(&0){return Err("invalid compositor extent or layer count".into());}
  let params=layers.iter().map(|l|l.style.uniforms(canvas,l.size)).collect::<Result<Vec<_>,_>>()?;
  let groups:Vec<_>=layers.iter().zip(params).map(|(l,p)|{
   let buf=device.create_buffer(&wgpu::BufferDescriptor{label:Some("Layer transform uniform"),size:48,usage:wgpu::BufferUsages::UNIFORM|wgpu::BufferUsages::COPY_DST,mapped_at_creation:false});
   let bytes:Vec<u8>=p.iter().flat_map(|v|v.to_ne_bytes()).collect();queue.write_buffer(&buf,0,&bytes);
   let bind=device.create_bind_group(&wgpu::BindGroupDescriptor{label:Some("Layer textures"),layout:&self.layout,entries:&[
    wgpu::BindGroupEntry{binding:0,resource:wgpu::BindingResource::TextureView(l.view)},wgpu::BindGroupEntry{binding:1,resource:wgpu::BindingResource::Sampler(&self.sampler)},wgpu::BindGroupEntry{binding:2,resource:buf.as_entire_binding()}
   ]});(buf,bind)
  }).collect();
  let mut pass=encoder.begin_render_pass(&wgpu::RenderPassDescriptor{label:Some("Ordered layers"),color_attachments:&[Some(wgpu::RenderPassColorAttachment{view:target,resolve_target:None,ops:wgpu::Operations{load:wgpu::LoadOp::Clear(wgpu::Color::BLACK),store:wgpu::StoreOp::Store}})],depth_stencil_attachment:None,timestamp_writes:None,occlusion_query_set:None});
  for (l,(_,bind)) in layers.iter().zip(&groups){pass.set_pipeline(match l.style.blend{Blend::Normal=>&self.normal,Blend::Add=>&self.add});pass.set_bind_group(0,bind,&[]);pass.draw(0..6,0..1);}
  Ok(())
 }
}
/// Synthetic device check: real texture uploads, three ordered GPU draws and pixel readback.
pub fn smoke(device:&wgpu::Device,queue:&wgpu::Queue)->Result<serde_json::Value,String>{
 let (w,h)=(256u32,128u32);let started=std::time::Instant::now();
 device.push_error_scope(wgpu::ErrorFilter::Validation);
 let result=(||->Result<serde_json::Value,String>{
 let renderer=Compositor::new(device,wgpu::TextureFormat::Rgba8Unorm);
 let colors=[[255u8,0,0,255],[0,0,255,255],[0,255,0,255]];
 let textures:Vec<_>=colors.iter().map(|rgba|{
  let t=device.create_texture(&wgpu::TextureDescriptor{label:Some("Test layer"),size:wgpu::Extent3d{width:1,height:1,depth_or_array_layers:1},mip_level_count:1,sample_count:1,dimension:wgpu::TextureDimension::D2,format:wgpu::TextureFormat::Rgba8Unorm,usage:wgpu::TextureUsages::TEXTURE_BINDING|wgpu::TextureUsages::COPY_DST,view_formats:&[]});
  queue.write_texture(wgpu::ImageCopyTexture{texture:&t,mip_level:0,origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},rgba,wgpu::ImageDataLayout{offset:0,bytes_per_row:Some(4),rows_per_image:Some(1)},wgpu::Extent3d{width:1,height:1,depth_or_array_layers:1});t
 }).collect();
 let views:Vec<_>=textures.iter().map(|t|t.create_view(&Default::default())).collect();
 let layers=[Layer{view:&views[0],size:[2,1],style:Style::default()},
  Layer{view:&views[1],size:[2,1],style:Style{scale_x:0.5,scale_y:0.5,opacity:0.5,..Style::default()}},
  Layer{view:&views[2],size:[2,1],style:Style{x:0.75,y:0.5,scale_x:0.25,scale_y:0.25,rotation_deg:90.0,opacity:0.5,blend:Blend::Add,..Style::default()}}];
 let target=device.create_texture(&wgpu::TextureDescriptor{label:Some("Compositor output"),size:wgpu::Extent3d{width:w,height:h,depth_or_array_layers:1},mip_level_count:1,sample_count:1,dimension:wgpu::TextureDimension::D2,format:wgpu::TextureFormat::Rgba8Unorm,usage:wgpu::TextureUsages::RENDER_ATTACHMENT|wgpu::TextureUsages::COPY_SRC,view_formats:&[]});
 let buf=device.create_buffer(&wgpu::BufferDescriptor{label:Some("Compositor test readback"),size:u64::from(w*h*4),usage:wgpu::BufferUsages::COPY_DST|wgpu::BufferUsages::MAP_READ,mapped_at_creation:false});
 let mut encoder=device.create_command_encoder(&Default::default());
 renderer.render(device,queue,&mut encoder,&target.create_view(&Default::default()),[w,h],&layers)?;
 encoder.copy_texture_to_buffer(wgpu::ImageCopyTexture{texture:&target,mip_level:0,origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},wgpu::ImageCopyBuffer{buffer:&buf,layout:wgpu::ImageDataLayout{offset:0,bytes_per_row:Some(w*4),rows_per_image:Some(h)}},wgpu::Extent3d{width:w,height:h,depth_or_array_layers:1});
 queue.submit(Some(encoder.finish()));
 let slice=buf.slice(..);let(tx,rx)=std::sync::mpsc::channel();slice.map_async(wgpu::MapMode::Read,move|r|{let _=tx.send(r);});device.poll(wgpu::Maintain::Wait);
 rx.recv().map_err(|e|e.to_string())?.map_err(|e|e.to_string())?;
 let bytes=slice.get_mapped_range();
 let tests=[(16,16,[255,0,0,255]),(128,64,[128,0,128,255]),(200,64,[255,128,0,255]),(192,40,[255,128,0,255]),(212,64,[255,0,0,255]),(180,64,[128,128,128,255])];
 let samples:Vec<_>=tests.iter().map(|&(x,y,want)|{let i=((y*w+x)*4) as usize;let actual=&bytes[i..i+4];serde_json::json!({"x":x,"y":y,"expected":want,"actual":actual,"pass":actual.iter().zip(want).all(|(a,b)|a.abs_diff(b)<=2)})}).collect();
 let verified=samples.iter().all(|s|s["pass"].as_bool()==Some(true));
 drop(bytes);buf.unmap();
 Ok(serde_json::json!({"verified":verified,"layers":3,"width":w,"height":h,"samples":samples,"render_readback_ms":started.elapsed().as_secs_f64()*1000.0}))
 })();
 if let Some(e)=pollster::block_on(device.pop_error_scope()){return Err(e.to_string());}result
}

#[derive(serde::Deserialize)]
pub struct PixelLayer{pub width:u32,pub height:u32,pub style:Style}
/// Bounded still-preview adapter. The real-time pipeline does not use this CPU readback path.
pub fn render_pixels(device:&wgpu::Device,queue:&wgpu::Queue,canvas:[u32;2],descs:&[PixelLayer],argb:&[i32])->Result<Vec<i32>,String>{
 let [w,h]=canvas;
 if w==0||h==0||w>960||h>960||descs.len()>8{return Err("still preview capacity exceeded".into());}
 let mut count=0usize;
 for d in descs{
  if d.width==0||d.height==0||d.width>640||d.height>640{return Err("invalid decoded layer size".into());}
  d.style.validate()?;count=count.checked_add((d.width*d.height) as usize).ok_or("pixel count overflow")?;
 }
 if count!=argb.len()||count>8*640*640{return Err("invalid pixel payload".into());}
 device.push_error_scope(wgpu::ErrorFilter::Validation);
 let result=(||->Result<Vec<i32>,String>{
  let renderer=Compositor::new(device,wgpu::TextureFormat::Rgba8Unorm);
  let mut offset=0;let mut textures=Vec::with_capacity(descs.len());
  for d in descs{
   let len=(d.width*d.height) as usize;
   let bytes:Vec<u8>=argb[offset..offset+len].iter().flat_map(|v|{let [a,r,g,b]=v.to_be_bytes();[r,g,b,a]}).collect();offset+=len;
   let extent=wgpu::Extent3d{width:d.width,height:d.height,depth_or_array_layers:1};
   let texture=device.create_texture(&wgpu::TextureDescriptor{label:Some("Decoded media layer"),size:extent,mip_level_count:1,sample_count:1,dimension:wgpu::TextureDimension::D2,format:wgpu::TextureFormat::Rgba8Unorm,usage:wgpu::TextureUsages::TEXTURE_BINDING|wgpu::TextureUsages::COPY_DST,view_formats:&[]});
   queue.write_texture(wgpu::ImageCopyTexture{texture:&texture,mip_level:0,origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},&bytes,wgpu::ImageDataLayout{offset:0,bytes_per_row:Some(d.width*4),rows_per_image:Some(d.height)},extent);textures.push(texture);
  }
  let views:Vec<_>=textures.iter().map(|t|t.create_view(&Default::default())).collect();
  let layers:Vec<_>=descs.iter().zip(&views).map(|(d,view)|Layer{view,size:[d.width,d.height],style:d.style}).collect();
  let target=device.create_texture(&wgpu::TextureDescriptor{label:Some("Still composite"),size:wgpu::Extent3d{width:w,height:h,depth_or_array_layers:1},mip_level_count:1,sample_count:1,dimension:wgpu::TextureDimension::D2,format:wgpu::TextureFormat::Rgba8Unorm,usage:wgpu::TextureUsages::RENDER_ATTACHMENT|wgpu::TextureUsages::COPY_SRC,view_formats:&[]});
  let row=(w*4+255)&!255;
  let buf=device.create_buffer(&wgpu::BufferDescriptor{label:Some("Bounded preview readback"),size:u64::from(row*h),usage:wgpu::BufferUsages::COPY_DST|wgpu::BufferUsages::MAP_READ,mapped_at_creation:false});
  let mut encoder=device.create_command_encoder(&Default::default());
  renderer.render(device,queue,&mut encoder,&target.create_view(&Default::default()),canvas,&layers)?;
  encoder.copy_texture_to_buffer(wgpu::ImageCopyTexture{texture:&target,mip_level:0,origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},wgpu::ImageCopyBuffer{buffer:&buf,layout:wgpu::ImageDataLayout{offset:0,bytes_per_row:Some(row),rows_per_image:Some(h)}},wgpu::Extent3d{width:w,height:h,depth_or_array_layers:1});
  queue.submit(Some(encoder.finish()));
  let slice=buf.slice(..);let(tx,rx)=std::sync::mpsc::channel();slice.map_async(wgpu::MapMode::Read,move|r|{let _=tx.send(r);});device.poll(wgpu::Maintain::Wait);
  rx.recv().map_err(|e|e.to_string())?.map_err(|e|e.to_string())?;
  let bytes=slice.get_mapped_range();let mut result=Vec::with_capacity((w*h)as usize);
  for line in bytes.chunks_exact(row as usize){for p in line[..(w*4)as usize].chunks_exact(4){result.push(i32::from_be_bytes([p[3],p[0],p[1],p[2]]));}}
  drop(bytes);buf.unmap();Ok(result)
 })();
 if let Some(e)=pollster::block_on(device.pop_error_scope()){return Err(e.to_string());}result
}
