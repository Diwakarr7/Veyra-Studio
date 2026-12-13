//! Single-writer local project catalog. Original media is never removed.
use crate::Project;
use serde::{Deserialize,Serialize};
use std::{fs,io::{self,Write},path::Path};
#[derive(Clone,Debug,Serialize,Deserialize)]
pub struct Entry {pub id:u64,pub project:Project,pub favorite:bool,pub archived:bool,pub deleted:bool}
#[derive(Clone,Debug,Serialize,Deserialize)]
pub struct Catalog {pub version:u32,pub next_id:u64,pub entries:Vec<Entry>}
impl Default for Catalog {fn default()->Self{Self{version:1,next_id:1,entries:vec![]}}}
#[derive(Deserialize)]
pub struct Request {pub action:String,#[serde(default)]pub id:u64,#[serde(default)]pub name:String,#[serde(default)]pub width:u32,#[serde(default)]pub height:u32,#[serde(default)]pub fps:u32}
fn invalid(s:&str)->io::Error{io::Error::new(io::ErrorKind::InvalidData,s)}
impl Catalog {
 pub fn load(path:&Path)->io::Result<Self>{match fs::read(path){Ok(b)=>{let c:Self=serde_json::from_slice(&b).map_err(io::Error::other)?;c.validate()?;Ok(c)},Err(e) if e.kind()==io::ErrorKind::NotFound=>Ok(Self::default()),Err(e)=>Err(e)}}
 pub fn validate(&self)->io::Result<()> {let mut ids=std::collections::BTreeSet::new();if self.version!=1||self.next_id==0{return Err(invalid("invalid catalog version"));}for e in &self.entries{if e.id==0||e.id>=self.next_id||!ids.insert(e.id){return Err(invalid("invalid project ID"));}e.project.validate().map_err(invalid)?;}Ok(())}
 pub fn save(&self,path:&Path)->io::Result<()> {self.validate()?;let bytes=serde_json::to_vec(self).map_err(io::Error::other)?;let tmp=path.with_extension("tmp");let mut f=fs::File::create(&tmp)?;f.write_all(&bytes)?;f.sync_all()?;drop(f);fs::rename(&tmp,path)?;#[cfg(unix)] if let Some(parent)=path.parent(){fs::File::open(parent)?.sync_all()?;}Ok(())}
 pub fn backup_json(&self)->io::Result<String>{self.validate()?;serde_json::to_string_pretty(self).map_err(io::Error::other)}
 pub fn merge_backup(&mut self,raw:&str)->io::Result<usize>{
  if raw.len()>16*1024*1024{return Err(invalid("backup too large"));}
  let incoming:Self=serde_json::from_str(raw).map_err(io::Error::other)?;incoming.validate()?;
  let mut next=self.clone();let count=incoming.entries.len();
  for mut e in incoming.entries{e.id=next.allocate()?;next.entries.push(e);}
  next.validate()?;*self=next;Ok(count)
 }
 fn allocate(&mut self)->io::Result<u64>{let id=self.next_id;self.next_id=id.checked_add(1).ok_or_else(||invalid("ID exhausted"))?;Ok(id)}
 pub fn apply(&mut self,r:Request)->io::Result<Option<u64>>{
 let mut next=self.clone();let result=next.change(r)?;next.validate()?;*self=next;Ok(result)
 }
 fn change(&mut self,r:Request)->io::Result<Option<u64>>{
 let name=r.name.trim();match r.action.as_str(){
 "list"=>Ok(None),
 "create"=>{if name.is_empty()||name.chars().count()>120||r.width==0||r.height==0||r.width>7680||r.height>7680||r.fps==0||r.fps>120{return Err(invalid("invalid name or composition settings"));}let id=self.allocate()?;let mut p=Project::new(name.into());p.width=r.width;p.height=r.height;p.fps_num=r.fps;self.entries.push(Entry{id,project:p,favorite:false,archived:false,deleted:false});Ok(Some(id))},
 action=>{let i=self.entries.iter().position(|e|e.id==r.id).ok_or_else(||invalid("project not found"))?;
 if self.entries[i].deleted&&action!="restore"{return Err(invalid("restore deleted project first"));}
 match action{
 "open"=>Ok(Some(r.id)),
 "settings"=>{if r.width==0||r.height==0||r.width>7680||r.height>7680||r.fps==0||r.fps>120{return Err(invalid("invalid composition settings"));}let p=&mut self.entries[i].project;if (p.fps_num!=r.fps||p.fps_den!=1)&&p.tracks.iter().any(|t|!t.clips.is_empty()){return Err(invalid("frame rate changes on populated timelines require retiming"));}p.width=r.width;p.height=r.height;p.fps_num=r.fps;p.fps_den=1;Ok(Some(r.id))},
 "duplicate"=>{let mut e=self.entries[i].clone();e.id=self.allocate()?;e.project.name=format!("{} copy",e.project.name);e.favorite=false;e.archived=false;let id=e.id;self.entries.push(e);Ok(Some(id))},
 "rename"=>{if name.is_empty()||name.chars().count()>120{return Err(invalid("invalid project name"));}self.entries[i].project.name=name.into();Ok(Some(r.id))},
 "favorite"=>{self.entries[i].favorite=!self.entries[i].favorite;Ok(Some(r.id))},
 "archive"=>{self.entries[i].archived=!self.entries[i].archived;Ok(Some(r.id))},
 "delete"=>{self.entries[i].deleted=true;Ok(Some(r.id))},
 "restore"=>{self.entries[i].deleted=false;Ok(Some(r.id))},
 _=>Err(invalid("unknown action"))
 }}}
 }
}
