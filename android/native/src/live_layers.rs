//! Bounded persistent YUV layer textures. Compose directly into the preview surface.
use veyra_core::compositor::{Style,Blend,LIVE_SHADER};
#[derive(serde::Deserialize)]
pub struct Descriptor{pub width:u32,pub height:u32,pub rotation:u32,pub standard:u32,pub range:u32,pub style:Style}
pub struct Input{pub desc:Descriptor,pub planes:[Vec<u8>;3]}
impl Input{
 pub fn validate(&self)->Result<(),String>{
  let d=&self.desc;
  if d.width==0||d.height==0||d.width>1920||d.height>1920||u64::from(d.width)*u64::from(d.height)>2_073_600||![0,90,180,270].contains(&d.rotation)||![1,2,4,6].contains(&d.standard)||![0,1,2].contains(&d.range){return Err("unsupported live layer format".into());}
  d.style.validate()?;
  for (i,(w,h)) in sizes(d).into_iter().enumerate(){if self.planes[i].len()!=(w*h)as usize{return Err("invalid live layer plane".into());}}Ok(())
 }
}
fn sizes(d:&Descriptor)->[(u32,u32);3]{[(d.width,d.height),((d.width+1)/2,(d.height+1)/2),((d.width+1)/2,(d.height+1)/2)]}
struct Slot{size:[u32;2],planes:[wgpu::Texture;3],color:wgpu::Buffer,transform:wgpu::Buffer,bind:wgpu::BindGroup,blend:Blend}
pub struct Renderer{layout:wgpu::BindGroupLayout,sampler:wgpu::Sampler,normal:wgpu::RenderPipeline,add:wgpu::RenderPipeline,slots:Vec<Slot>,canvas:[u32;2],active:usize,srgb:bool}
impl Renderer{
 pub fn new(device:&wgpu::Device,format:wgpu::TextureFormat)->Self{
  let tex=|binding|wgpu::BindGroupLayoutEntry{binding,visibility:wgpu::ShaderStages::FRAGMENT,ty:wgpu::BindingType::Texture{sample_type:wgpu::TextureSampleType::Float{filterable:true},view_dimension:wgpu::TextureViewDimension::D2,multisampled:false},count:None};
  let uniform=|binding,visibility,size|wgpu::BindGroupLayoutEntry{binding,visibility,ty:wgpu::BindingType::Buffer{ty:wgpu::BufferBindingType::Uniform,has_dynamic_offset:false,min_binding_size:std::num::NonZeroU64::new(size)},count:None};
  let layout=device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor{label:Some("Live YUV layers"),entries:&[tex(0),tex(1),tex(2),wgpu::BindGroupLayoutEntry{binding:3,visibility:wgpu::ShaderStages::FRAGMENT,ty:wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),count:None},uniform(4,wgpu::ShaderStages::FRAGMENT,16),uniform(5,wgpu::ShaderStages::VERTEX_FRAGMENT,48)]});
  let pl=device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor{label:Some("Live layers pipeline"),bind_group_layouts:&[&layout],push_constant_ranges:&[]});
  let shader=device.create_shader_module(wgpu::ShaderModuleDescriptor{label:Some("Live layer YUV shader"),source:wgpu::ShaderSource::Wgsl(LIVE_SHADER.into())});
  let make=|blend|device.create_render_pipeline(&wgpu::RenderPipelineDescriptor{label:Some("Live composition"),layout:Some(&pl),vertex:wgpu::VertexState{module:&shader,entry_point:"vs",buffers:&[]},fragment:Some(wgpu::FragmentState{module:&shader,entry_point:"fs",targets:&[Some(wgpu::ColorTargetState{format,blend:Some(blend),write_mask:wgpu::ColorWrites::ALL})]}),primitive:Default::default(),depth_stencil:None,multisample:Default::default(),multiview:None});
  let normal=make(wgpu::BlendState::ALPHA_BLENDING);
  let add=make(wgpu::BlendState{color:wgpu::BlendComponent{src_factor:wgpu::BlendFactor::SrcAlpha,dst_factor:wgpu::BlendFactor::One,operation:wgpu::BlendOperation::Add},alpha:wgpu::BlendState::ALPHA_BLENDING.alpha});
  let sampler=device.create_sampler(&wgpu::SamplerDescriptor{mag_filter:wgpu::FilterMode::Linear,min_filter:wgpu::FilterMode::Linear,..Default::default()});
  Self{layout,sampler,normal,add,slots:vec![],canvas:[1,1],active:0,srgb:format.is_srgb()}
 }
 fn slot(&self,device:&wgpu::Device,d:&Descriptor)->Slot{
  let sizes=sizes(d);
  let planes=std::array::from_fn(|i|{let(w,h)=sizes[i];device.create_texture(&wgpu::TextureDescriptor{label:Some("Reusable live YUV plane"),size:wgpu::Extent3d{width:w,height:h,depth_or_array_layers:1},mip_level_count:1,sample_count:1,dimension:wgpu::TextureDimension::D2,format:wgpu::TextureFormat::R8Unorm,usage:wgpu::TextureUsages::TEXTURE_BINDING|wgpu::TextureUsages::COPY_DST,view_formats:&[]})});
  let views:Vec<_>=planes.iter().map(|t|t.create_view(&Default::default())).collect();
  let buf=|size|device.create_buffer(&wgpu::BufferDescriptor{label:Some("Live layer uniform"),size,usage:wgpu::BufferUsages::UNIFORM|wgpu::BufferUsages::COPY_DST,mapped_at_creation:false});
  let color=buf(16);let transform=buf(48);
  let bind=device.create_bind_group(&wgpu::BindGroupDescriptor{label:Some("Live layer bind"),layout:&self.layout,entries:&[
   wgpu::BindGroupEntry{binding:0,resource:wgpu::BindingResource::TextureView(&views[0])},wgpu::BindGroupEntry{binding:1,resource:wgpu::BindingResource::TextureView(&views[1])},wgpu::BindGroupEntry{binding:2,resource:wgpu::BindingResource::TextureView(&views[2])},wgpu::BindGroupEntry{binding:3,resource:wgpu::BindingResource::Sampler(&self.sampler)},wgpu::BindGroupEntry{binding:4,resource:color.as_entire_binding()},wgpu::BindGroupEntry{binding:5,resource:transform.as_entire_binding()}]});
  Slot{size:[d.width,d.height],planes,color,transform,bind,blend:d.style.blend}
 }
 pub fn update(&mut self,device:&wgpu::Device,queue:&wgpu::Queue,canvas:[u32;2],inputs:&[Input])->Result<(),String>{
  if canvas.contains(&0)||canvas.iter().any(|&n|n>7680)||inputs.len()>veyra_core::timeline::LIVE_LAYER_LIMIT{return Err("invalid live canvas/layer count".into());}
  let mut transforms=Vec::with_capacity(inputs.len());
  for i in inputs{ i.validate()?;let d=&i.desc;let size=if d.rotation==90||d.rotation==270{[d.height,d.width]}else{[d.width,d.height]};transforms.push(d.style.uniforms(canvas,size)?);}
  for (idx,(input,transform)) in inputs.iter().zip(transforms).enumerate(){
   let d=&input.desc;
   if idx>=self.slots.len(){let slot=self.slot(device,d);self.slots.push(slot);}
   else if self.slots[idx].size!=[d.width,d.height]{let slot=self.slot(device,d);self.slots[idx]=slot;}
   let slot=&mut self.slots[idx];slot.blend=d.style.blend;
   for (i,(w,h)) in sizes(d).into_iter().enumerate(){queue.write_texture(wgpu::ImageCopyTexture{texture:&slot.planes[i],mip_level:0,origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},&input.planes[i],wgpu::ImageDataLayout{offset:0,bytes_per_row:Some(w),rows_per_image:Some(h)},wgpu::Extent3d{width:w,height:h,depth_or_array_layers:1});}
   let color:Vec<u8>=[d.rotation,d.standard,d.range,self.srgb as u32].iter().flat_map(|v|v.to_ne_bytes()).collect();
   let matrix:Vec<u8>=transform.iter().flat_map(|v|v.to_ne_bytes()).collect();
   queue.write_buffer(&slot.color,0,&color);queue.write_buffer(&slot.transform,0,&matrix);
  }
  self.canvas=canvas;self.active=inputs.len();Ok(())
 }
 pub fn draw<'a>(&'a self,pass:&mut wgpu::RenderPass<'a>,w:u32,h:u32){
  let aspect=self.canvas[0]as f32/self.canvas[1]as f32;
  let vw=(h as f32*aspect).min(w as f32);let vh=(vw/aspect).min(h as f32);
  pass.set_viewport(((w as f32-vw)/2.).max(0.),((h as f32-vh)/2.).max(0.),vw,vh,0.,1.);
  for slot in self.slots.iter().take(self.active){pass.set_pipeline(match slot.blend{Blend::Normal=>&self.normal,Blend::Add=>&self.add});pass.set_bind_group(0,&slot.bind,&[]);pass.draw(0..6,0..1);}
 }
}
