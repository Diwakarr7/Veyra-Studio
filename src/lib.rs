use serde::{Deserialize, Serialize};
use std::{collections::{BTreeMap,BTreeSet}, fs, io::{self,Write}, path::Path};

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Clip { pub id: u64, pub media: String, pub start: u64, pub source_in: u64, pub duration: u64, #[serde(default)] pub style: compositor::Style }
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Track { pub name: String, pub clips: Vec<Clip> }
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Project { pub version: u32, pub name: String, pub width: u32, pub height: u32, pub fps_num: u32, pub fps_den: u32, pub tracks: Vec<Track> }
impl Project {
    pub fn new(name: String) -> Self { Self { version:1,name,width:1920,height:1080,fps_num:30,fps_den:1,tracks:vec![Track{name:"Video 1".into(),clips:vec![]}] } }
    pub fn validate(&self) -> Result<(), &'static str> {
        if self.version != 1 || self.name.trim().is_empty() || self.width == 0 || self.height == 0 || self.fps_num == 0 || self.fps_den == 0 { return Err("invalid project settings"); }
        let mut ids=BTreeSet::new();
        for t in &self.tracks { let mut spans=Vec::new(); for c in &t.clips {
            if !ids.insert(c.id) || c.media.is_empty() || c.duration==0 || c.source_in.checked_add(c.duration).is_none() {return Err("invalid clip");}
            c.style.validate()?;
            spans.push((c.start,c.start.checked_add(c.duration).ok_or("timeline overflow")?));
        } spans.sort_unstable(); if spans.windows(2).any(|w|w[0].1>w[1].0){return Err("overlapping clips on track");} }
        Ok(())
    }
    pub fn split(&mut self, id:u64, at:u64, new_id:u64) -> Result<(), &'static str> {
        self.validate()?; if self.tracks.iter().flat_map(|t| &t.clips).any(|c|c.id==new_id){return Err("duplicate id");}
        for t in &mut self.tracks { if let Some(i)=t.clips.iter().position(|c|c.id==id){ let c=&mut t.clips[i]; if at<=c.start || at>=c.start+c.duration{return Err("split outside clip");} let offset=at-c.start; let right=Clip{id:new_id,media:c.media.clone(),start:at,source_in:c.source_in+offset,duration:c.duration-offset,style:c.style}; c.duration=offset; t.clips.insert(i+1,right); return Ok(()); }} Err("clip not found")
    }
    pub fn save(&self,path:&Path)->io::Result<()> { self.validate().map_err(|e|io::Error::new(io::ErrorKind::InvalidData,e))?; let bytes=serde_json::to_vec_pretty(self).map_err(io::Error::other)?; let tmp=path.with_extension("veyra.tmp"); let mut file=fs::OpenOptions::new().write(true).create_new(true).open(&tmp)?; let result=(||{file.write_all(&bytes)?;file.sync_all()?;drop(file);fs::rename(&tmp,path)?; Ok(())})(); if result.is_err(){let _=fs::remove_file(&tmp);} result }
    pub fn load(path:&Path)->io::Result<Self>{let p:Self=serde_json::from_slice(&fs::read(path)?).map_err(io::Error::other)?;p.validate().map_err(|e|io::Error::new(io::ErrorKind::InvalidData,e))?;Ok(p)}
}

pub struct History { pub current: Project, undo: Vec<Project>, redo: Vec<Project>, limit: usize }
impl History {
    pub fn new(current:Project,limit:usize)->Self{Self{current,undo:vec![],redo:vec![],limit}}
    pub fn edit(&mut self,f:impl FnOnce(&mut Project)->Result<(), &'static str>)->Result<(), &'static str>{let mut next=self.current.clone();f(&mut next)?;next.validate()?;let old=std::mem::replace(&mut self.current,next);self.undo.push(old);if self.undo.len()>self.limit{self.undo.remove(0);}self.redo.clear();Ok(())}
    pub fn undo(&mut self)->bool{if let Some(p)=self.undo.pop(){self.redo.push(std::mem::replace(&mut self.current,p));true}else{false}}
    pub fn redo(&mut self)->bool{if let Some(p)=self.redo.pop(){self.undo.push(std::mem::replace(&mut self.current,p));true}else{false}}
}

/// Render graph planning only: dependencies precede their consumers.
#[derive(Default)]
pub struct RenderGraph { pub inputs: BTreeMap<u64,Vec<u64>> }
impl RenderGraph {
    pub fn plan(&self,output:u64)->Result<Vec<u64>, &'static str>{fn visit(g:&RenderGraph,n:u64,active:&mut BTreeSet<u64>,done:&mut BTreeSet<u64>,out:&mut Vec<u64>)->Result<(), &'static str>{if done.contains(&n){return Ok(());}if !active.insert(n){return Err("render graph cycle");}for &d in g.inputs.get(&n).ok_or("missing node")?{visit(g,d,active,done,out)?;}active.remove(&n);done.insert(n);out.push(n);Ok(())}let mut out=vec![];visit(self,output,&mut BTreeSet::new(),&mut BTreeSet::new(),&mut out)?;Ok(out)}
}

pub mod projects;

pub mod texture_pool;

pub mod playback;

pub mod video_planes;

pub mod timeline;

pub mod audio;

pub mod compositor;

pub mod export_pixels;

pub mod session;

pub mod persistence;

pub mod transport;
