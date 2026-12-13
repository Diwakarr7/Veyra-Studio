//! Offscreen Vulkan smoke test. No persistent GPU allocations or background render loop.
use std::sync::mpsc;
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
pub fn smoke()->Result<Value,String>{pollster::block_on(run())}
async fn run()->Result<Value,String>{
 let instance=wgpu::Instance::new(wgpu::InstanceDescriptor{backends:wgpu::Backends::VULKAN,..Default::default()});
 let adapter=instance.request_adapter(&wgpu::RequestAdapterOptions{power_preference:wgpu::PowerPreference::HighPerformance,compatible_surface:None,force_fallback_adapter:false}).await.ok_or("No Vulkan adapter found")?;
 let info=adapter.get_info();if info.backend!=wgpu::Backend::Vulkan{return Err("Unexpected GPU backend".into());}
 let limits=adapter.limits();let max_texture=limits.max_texture_dimension_2d;
 let (device,queue)=adapter.request_device(&wgpu::DeviceDescriptor{label:Some("Veyra Vulkan smoke"),required_features:wgpu::Features::empty(),required_limits:wgpu::Limits::downlevel_defaults().using_resolution(limits)},None).await.map_err(|e|e.to_string())?;
 device.push_error_scope(wgpu::ErrorFilter::Validation);
 let texture=device.create_texture(&wgpu::TextureDescriptor{label:Some("Smoke texture"),size:wgpu::Extent3d{width:W,height:H,depth_or_array_layers:1},mip_level_count:1,sample_count:1,dimension:wgpu::TextureDimension::D2,format:wgpu::TextureFormat::Rgba8Unorm,usage:wgpu::TextureUsages::RENDER_ATTACHMENT|wgpu::TextureUsages::COPY_SRC,view_formats:&[]});
 let view=texture.create_view(&Default::default());
 let shader=device.create_shader_module(wgpu::ShaderModuleDescriptor{label:Some("Gradient"),source:wgpu::ShaderSource::Wgsl(SHADER.into())});
 let pipeline=device.create_render_pipeline(&wgpu::RenderPipelineDescriptor{label:Some("Gradient pipeline"),layout:None,vertex:wgpu::VertexState{module:&shader,entry_point:"vs",buffers:&[]},fragment:Some(wgpu::FragmentState{module:&shader,entry_point:"fs",targets:&[Some(wgpu::ColorTargetState{format:wgpu::TextureFormat::Rgba8Unorm,blend:None,write_mask:wgpu::ColorWrites::ALL})]}),primitive:Default::default(),depth_stencil:None,multisample:Default::default(),multiview:None});
 let buffer=device.create_buffer(&wgpu::BufferDescriptor{label:Some("Readback"),size:(W*H*4) as u64,usage:wgpu::BufferUsages::COPY_DST|wgpu::BufferUsages::MAP_READ,mapped_at_creation:false});
 let mut encoder=device.create_command_encoder(&Default::default());
 {let mut pass=encoder.begin_render_pass(&wgpu::RenderPassDescriptor{label:Some("Gradient pass"),color_attachments:&[Some(wgpu::RenderPassColorAttachment{view:&view,resolve_target:None,ops:wgpu::Operations{load:wgpu::LoadOp::Clear(wgpu::Color::BLACK),store:wgpu::StoreOp::Store}})],depth_stencil_attachment:None,timestamp_writes:None,occlusion_query_set:None});pass.set_pipeline(&pipeline);pass.draw(0..3,0..1);}
 encoder.copy_texture_to_buffer(wgpu::ImageCopyTexture{texture:&texture,mip_level:0,origin:wgpu::Origin3d::ZERO,aspect:wgpu::TextureAspect::All},wgpu::ImageCopyBuffer{buffer:&buffer,layout:wgpu::ImageDataLayout{offset:0,bytes_per_row:Some(W*4),rows_per_image:Some(H)}},wgpu::Extent3d{width:W,height:H,depth_or_array_layers:1});
 queue.submit(Some(encoder.finish()));
 let slice=buffer.slice(..);let (tx,rx)=mpsc::channel();slice.map_async(wgpu::MapMode::Read,move|r|{let _=tx.send(r);});device.poll(wgpu::Maintain::Wait);
 if let Some(e)=device.pop_error_scope().await{return Err(e.to_string());}
 rx.recv().map_err(|e|e.to_string())?.map_err(|e|e.to_string())?;
 let bytes=slice.get_mapped_range();let check=|x:u32,y:u32|{let i=((y*W+x)*4)as usize;let expected=[((x as f32+0.5)*255.0/W as f32).round()as u8,((y as f32+0.5)*255.0/H as f32).round()as u8,128,255];bytes[i..i+4].iter().zip(expected).all(|(a,b)|a.abs_diff(b)<=2)};
 if !check(16,16)||!check(230,110)||!check(128,64){return Err("GPU pixel verification failed".into());}
 let pixels:Vec<u32>=bytes.chunks_exact(4).map(|p|u32::from_be_bytes([p[3],p[0],p[1],p[2]])).collect();drop(bytes);buffer.unmap();
 Ok(json!({"adapter":info.name,"backend":"Vulkan","driver":info.driver,"device_type":format!("{:?}",info.device_type),"max_texture_dimension":max_texture,"width":W,"height":H,"pixels":pixels,"verified":true}))
}
