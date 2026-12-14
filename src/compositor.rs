//! Layer planning and aspect-correct 2D geometry shared by compositor backends.
use crate::{Project,timeline};
use serde::{Deserialize,Serialize};
pub const MAX_LAYERS:usize=32;
pub const SHADER:&str=include_str!("compositor.wgsl");
pub const LIVE_SHADER:&str=include_str!("live_layers.wgsl");
#[derive(Clone,Copy,Debug,PartialEq,Serialize,Deserialize)]
#[serde(rename_all="snake_case")]
pub enum Blend{Normal,Add}
#[derive(Clone,Copy,Debug,PartialEq,Serialize,Deserialize)]
pub struct Style{pub x:f32,pub y:f32,pub scale_x:f32,pub scale_y:f32,pub rotation_deg:f32,pub opacity:f32,pub blend:Blend}
impl Default for Style{fn default()->Self{Self{x:0.5,y:0.5,scale_x:1.0,scale_y:1.0,rotation_deg:0.0,opacity:1.0,blend:Blend::Normal}}}
impl Style{
 pub fn validate(&self)->Result<(), &'static str>{
  if ![self.x,self.y,self.scale_x,self.scale_y,self.rotation_deg,self.opacity].iter().all(|v|v.is_finite())
   ||self.x.abs()>8.0||self.y.abs()>8.0||!(0.001..=16.0).contains(&self.scale_x)||!(0.001..=16.0).contains(&self.scale_y)
   ||self.rotation_deg.abs()>36000.0||!(0.0..=1.0).contains(&self.opacity){return Err("invalid layer style");}Ok(())
 }
 /// Map local corners [-1,1] to clip coordinates. Rotation is clockwise in screen space.
 /// Geometry is calculated in pixels before normalization to preserve aspect ratio.
 pub fn uniforms(&self,canvas:[u32;2],source:[u32;2])->Result<[f32;12], &'static str>{
  self.validate()?;
  if canvas.contains(&0)||source.contains(&0)||canvas.iter().chain(source.iter()).any(|&v|v>16384){return Err("invalid layer dimensions");}
  let (cw,ch)=(canvas[0] as f32,canvas[1] as f32);
  let (sw,sh)=(source[0] as f32,source[1] as f32);
  let fit=(cw/sw).min(ch/sh);let hw=sw*fit*self.scale_x*0.5;let hh=sh*fit*self.scale_y*0.5;
  let (sin,cos)=self.rotation_deg.to_radians().sin_cos();
  Ok([2.0*cos*hw/cw,-2.0*sin*hh/cw,2.0*self.x-1.0,0.0,
     -2.0*sin*hw/ch,-2.0*cos*hh/ch,1.0-2.0*self.y,0.0,self.opacity,0.0,0.0,0.0])
 }
}
/// Tracks are ordered bottom to top; later tracks composite over earlier ones.
pub fn active_layers(p:&Project,frame:u64)->Result<Vec<timeline::Sample<'_>>, &'static str>{
 let samples=timeline::samples(p,frame)?;
 if samples.len()>MAX_LAYERS{return Err("too many active layers");}Ok(samples)
}
/// Straight alpha input over an opaque RGB destination, in the render target's color space.
pub fn blend_opaque(dst:[f32;3],src:[f32;4],opacity:f32,mode:Blend)->Result<[f32;3], &'static str>{
 if !dst.iter().chain(src.iter()).chain(std::iter::once(&opacity)).all(|v|v.is_finite()&&(0.0..=1.0).contains(v)){return Err("invalid color");}
 let a=src[3]*opacity;
 Ok(std::array::from_fn(|i|match mode{Blend::Normal=>src[i]*a+dst[i]*(1.0-a),Blend::Add=>(src[i]*a+dst[i]).min(1.0)}))
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn fit_and_rotate(){let s=Style::default();let u=s.uniforms([200,100],[100,100]).unwrap();assert_eq!(u[0],0.5);assert_eq!(u[5],-1.0);let u=Style{rotation_deg:90.0,..s}.uniforms([200,100],[100,100]).unwrap();assert!(u[0].abs()<0.00001);assert!((u[1]+0.5).abs()<0.00001);assert!((u[4]+1.0).abs()<0.00001);}
 #[test]fn alpha_and_add(){assert_eq!(blend_opaque([1.0,0.0,0.0],[0.0,0.0,1.0,1.0],0.5,Blend::Normal).unwrap(),[0.5,0.0,0.5]);assert_eq!(blend_opaque([1.0,0.0,0.0],[0.0,0.0,1.0,1.0],0.5,Blend::Add).unwrap(),[1.0,0.0,0.5]);}
 #[test]fn invalid(){assert!(Style{opacity:f32::NAN,..Style::default()}.validate().is_err());assert!(Style::default().uniforms([0,10],[10,10]).is_err());}
 #[test]fn order(){let mut p=Project::new("layers".into());p.tracks[0].clips.push(crate::Clip{id:1,media:"content://a".into(),start:0,source_in:0,duration:30,style:Style::default()});p.tracks.push(crate::Track{name:"top".into(),clips:vec![crate::Clip{id:2,media:"content://b".into(),start:5,source_in:10,duration:10,style:Style::default()}]});let a=active_layers(&p,6).unwrap();assert_eq!(a.iter().map(|s|s.id).collect::<Vec<_>>(),[1,2]);assert_eq!(a[1].source_frame,11);assert_eq!(active_layers(&p,15).unwrap().len(),1);}
 #[test]fn wgsl_validation(){for shader in [SHADER,LIVE_SHADER]{let module=naga::front::wgsl::parse_str(shader).expect("valid WGSL");naga::valid::Validator::new(naga::valid::ValidationFlags::all(),naga::valid::Capabilities::empty()).validate(&module).expect("valid shader");}}
}
