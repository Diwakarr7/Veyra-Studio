use serde::{Serialize,Deserialize};
#[derive(Debug,Clone,Copy,PartialEq,Eq,Serialize,Deserialize)]
pub enum Theme { Midnight, Amoled, Light }
#[derive(Debug,Clone,Copy,PartialEq,Eq,Serialize,Deserialize)]
pub enum Accent { Violet, Blue, Teal, Rose }
#[derive(Debug,Clone,PartialEq,Eq,Serialize,Deserialize)]
#[serde(default)]
pub struct Appearance { pub theme:Theme,pub accent:Accent,pub scale:u32,pub compact:bool }
impl Default for Appearance { fn default()->Self{Self{theme:Theme::Midnight,accent:Accent::Violet,scale:100,compact:false}} }
impl Appearance {
 pub fn normalize(&mut self){self.scale=self.scale.clamp(85,130);}
 pub fn palette(&self)->[u32;5] {
 let (bg,panel,fg,muted)=match self.theme {Theme::Midnight=>(0xff14151c,0xff232630,0xfff2f2f7,0xffb0b4c2),Theme::Amoled=>(0xff000000,0xff171717,0xfff2f2f7,0xffb0b0b0),Theme::Light=>(0xfff2f3f7,0xffffffff,0xff20232b,0xff545965)};
 let accent=match self.accent {Accent::Violet=>0xffa78bfa,Accent::Blue=>0xff60a5fa,Accent::Teal=>0xff2dd4bf,Accent::Rose=>0xfffb7185}; [bg,panel,fg,muted,accent]
 }
}
pub const WORKSPACES:[&str;8]=["Projects","Edit","Motion","Color","Audio","FX Library","Render","Settings"];
#[cfg(test)] mod tests {use super::*;#[test]fn defaults_and_bounds(){let mut a=Appearance::default();a.scale=500;a.normalize();assert_eq!(a.scale,130);assert_eq!(a.palette()[0],0xff14151c);}#[test]fn roundtrip(){let a=Appearance{theme:Theme::Light,accent:Accent::Teal,scale:115,compact:true};assert_eq!(serde_json::from_str::<Appearance>(&serde_json::to_string(&a).unwrap()).unwrap(),a);}}
