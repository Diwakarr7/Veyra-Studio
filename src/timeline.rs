//! Non-destructive frame-based timeline commands. Project FPS is the timebase.
use crate::{Clip,Project,Track,projects::Media};
use serde::{Deserialize,Serialize};
const MAX_CLIPS:usize=1000;
const MAX_TRACKS:usize=32;
const HISTORY:usize=32;
type Result<T>=std::result::Result<T,&'static str>;
#[derive(Clone,Debug,Deserialize)]
#[serde(tag="action",rename_all="snake_case")]
pub enum Command{
 Append{track:usize,uri:String},
 AddTrack{name:String},
 Split{id:u64,at:u64},
 Trim{id:u64,source_in:u64,duration:u64},
 Move{id:u64,track:usize,start:u64},
 Reorder{id:u64,index:usize},
 Merge{left:u64,right:u64},
 Remove{id:u64},
 SetStyle{id:u64,style:crate::compositor::Style},
 Undo,Redo,List,
}
#[derive(Clone,Default)]
pub struct TimelineHistory{
 current:Option<Vec<Track>>,undo:Vec<Vec<Track>>,redo:Vec<Vec<Track>>
}
#[derive(Serialize,Debug,PartialEq)]
pub struct Sample<'a>{pub track:usize,pub id:u64,pub uri:&'a str,pub source_frame:u64,pub source_us:u64,pub style:crate::compositor::Style}
fn ratio(value:u64,num:u64,den:u64)->Result<u64>{
 if den==0{return Err("invalid timebase");}
 u64::try_from(u128::from(value)*u128::from(num)/u128::from(den)).map_err(|_|"time overflow")
}
pub fn frame_to_us(p:&Project,frame:u64)->Result<u64>{ratio(frame,1_000_000*u64::from(p.fps_den),u64::from(p.fps_num))}
pub fn duration_frames(p:&Project,ms:u64)->Result<u64>{ratio(ms,u64::from(p.fps_num),1000*u64::from(p.fps_den))}
fn limit_for(p:&Project,media:&[Media],uri:&str)->Result<u64>{
 let m=media.iter().find(|m|m.uri==uri).ok_or("media not in project")?;
 if !m.mime.starts_with("video/")&&!m.mime.starts_with("audio/"){return Err("only timed video/audio supported");}
 duration_frames(p,m.duration_ms.ok_or("media duration unavailable")?)
}
fn validate(p:&Project,media:&[Media])->Result<()>{
 p.validate()?;
 if p.tracks.len()>MAX_TRACKS||p.tracks.iter().map(|t|t.clips.len()).sum::<usize>()>MAX_CLIPS{return Err("timeline capacity exceeded");}
 for c in p.tracks.iter().flat_map(|t|&t.clips){
  if c.source_in.checked_add(c.duration).ok_or("source overflow")?>limit_for(p,media,&c.media)?{return Err("clip exceeds source duration");}
  frame_to_us(p,c.start.checked_add(c.duration).ok_or("timeline overflow")?)?;
 }
 Ok(())
}
fn locate(p:&Project,id:u64)->Result<(usize,usize)>{p.tracks.iter().enumerate().find_map(|(t,tr)|tr.clips.iter().position(|c|c.id==id).map(|i|(t,i))).ok_or("clip not found")}
fn next_id(p:&Project)->Result<u64>{p.tracks.iter().flat_map(|t|&t.clips).map(|c|c.id).max().unwrap_or(0).checked_add(1).ok_or("clip ID exhausted")}
fn end(t:&Track)->Result<u64>{t.clips.iter().try_fold(0,|e,c|Ok(e.max(c.start.checked_add(c.duration).ok_or("timeline overflow")?)))}
pub fn duration(p:&Project)->Result<u64>{p.tracks.iter().try_fold(0,|e,t|Ok(e.max(end(t)?)))}
pub fn samples(p:&Project,at:u64)->Result<Vec<Sample<'_>>>{
 p.validate()?;let mut out=vec![];
 for (track,t) in p.tracks.iter().enumerate(){for c in &t.clips{if at>=c.start&&at-c.start<c.duration{let source_frame=c.source_in.checked_add(at-c.start).ok_or("source overflow")?;out.push(Sample{track,id:c.id,uri:&c.media,source_frame,source_us:frame_to_us(p,source_frame)?,style:c.style});}}}
 Ok(out)
}
fn edit(p:&mut Project,media:&[Media],cmd:Command)->Result<()>{
 match cmd{
 Command::Append{track,uri}=>{let duration=limit_for(p,media,&uri)?;let id=next_id(p)?;let t=p.tracks.get_mut(track).ok_or("track not found")?;let start=end(t)?;t.clips.push(Clip{id,media:uri,start,source_in:0,duration,style:Default::default()});}
 Command::AddTrack{name}=>{let name=name.trim();if name.is_empty()||name.chars().count()>80{return Err("invalid track name");}p.tracks.push(Track{name:name.into(),clips:vec![]});}
 Command::Split{id,at}=>{let n=next_id(p)?;p.split(id,at,n)?;}
 Command::Trim{id,source_in,duration}=>{let (t,i)=locate(p,id)?;let c=&mut p.tracks[t].clips[i];c.source_in=source_in;c.duration=duration;}
 Command::Move{id,track,start}=>{if track>=p.tracks.len(){return Err("track not found");}let(t,i)=locate(p,id)?;let mut c=p.tracks[t].clips.remove(i);c.start=start;p.tracks[track].clips.push(c);}
 Command::Reorder{id,index}=>{let(t,_)=locate(p,id)?;let clips=&mut p.tracks[t].clips;clips.sort_by_key(|c|c.start);if index>=clips.len(){return Err("invalid destination index");}let i=clips.iter().position(|c|c.id==id).ok_or("clip not found")?;let c=clips.remove(i);clips.insert(index,c);let mut start=0u64;for c in clips{c.start=start;start=start.checked_add(c.duration).ok_or("timeline overflow")?;}}
 Command::Merge{left,right}=>{let(t,i)=locate(p,left)?;let(u,j)=locate(p,right)?;if t!=u||i==j{return Err("merge requires distinct clips on same track");}let a=&p.tracks[t].clips[i];let b=&p.tracks[t].clips[j];if a.style!=b.style||a.media!=b.media||a.start.checked_add(a.duration)!=Some(b.start)||a.source_in.checked_add(a.duration)!=Some(b.source_in){return Err("merge requires adjacent contiguous source ranges and equal styles");}let d=a.duration.checked_add(b.duration).ok_or("merge overflow")?;p.tracks[t].clips[i].duration=d;p.tracks[t].clips.remove(j);}
 Command::SetStyle{id,style}=>{style.validate()?;let(t,i)=locate(p,id)?;let clip=&mut p.tracks[t].clips[i];if !media.iter().any(|m|m.uri==clip.media&&m.mime.starts_with("video/")){return Err("transform requires video clip");}clip.style=style;}
 Command::Remove{id}=>{let(t,i)=locate(p,id)?;p.tracks[t].clips.remove(i);}
 _=>return Err("not an editing command"),
 }
 for t in &mut p.tracks{t.clips.sort_by_key(|c|c.start);}
 Ok(())
}
fn push(stack:&mut Vec<Vec<Track>>,tracks:Vec<Track>){if stack.len()>=HISTORY{stack.remove(0);}stack.push(tracks);}
impl TimelineHistory{
 pub fn apply(&mut self,p:&mut Project,media:&[Media],cmd:Command)->Result<()>{
  if self.current.as_ref()!=Some(&p.tracks){self.undo.clear();self.redo.clear();self.current=Some(p.tracks.clone());}
  if matches!(&cmd,Command::List){return Ok(());}
  let mut next=p.clone();
  match cmd{
   Command::Undo=>{next.tracks=self.undo.last().ok_or("nothing to undo")?.clone();validate(&next,media)?;self.undo.pop();push(&mut self.redo,p.tracks.clone());}
   Command::Redo=>{next.tracks=self.redo.last().ok_or("nothing to redo")?.clone();validate(&next,media)?;self.redo.pop();push(&mut self.undo,p.tracks.clone());}
   cmd=>{edit(&mut next,media,cmd)?;validate(&next,media)?;if next.tracks!=p.tracks{push(&mut self.undo,p.tracks.clone());self.redo.clear();}}
  }
  *p=next;self.current=Some(p.tracks.clone());Ok(())
 }
 pub fn can_undo(&self)->bool{!self.undo.is_empty()}
 pub fn can_redo(&self)->bool{!self.redo.is_empty()}
}
#[cfg(test)]mod tests{
 use super::*;
 fn media()->Vec<Media>{vec![Media{uri:"content://video".into(),name:"clip".into(),mime:"video/mp4".into(),size_bytes:None,duration_ms:Some(10_000),width:None,height:None,rotation:None,fps:None,video_codec:None,audio_codec:None,sample_rate:None,channels:None}]}
 fn append()->Command{Command::Append{track:0,uri:"content://video".into()}}
 #[test]fn edits_and_history(){let(mut p,mut h,m)=(Project::new("test".into()),TimelineHistory::default(),media());h.apply(&mut p,&m,append()).unwrap();assert_eq!(duration(&p).unwrap(),300);h.apply(&mut p,&m,Command::Split{id:1,at:120}).unwrap();assert_eq!(samples(&p,120).unwrap()[0].source_frame,120);assert_eq!(samples(&p,299).unwrap()[0].source_us,9_966_666);assert!(samples(&p,300).unwrap().is_empty());h.apply(&mut p,&m,Command::Merge{left:1,right:2}).unwrap();assert_eq!(p.tracks[0].clips.len(),1);h.apply(&mut p,&m,Command::Undo).unwrap();assert_eq!(p.tracks[0].clips.len(),2);h.apply(&mut p,&m,Command::Redo).unwrap();assert_eq!(p.tracks[0].clips.len(),1);}
 #[test]fn rejects_without_mutation(){let(mut p,mut h,m)=(Project::new("test".into()),TimelineHistory::default(),media());h.apply(&mut p,&m,append()).unwrap();let before=p.clone();assert!(h.apply(&mut p,&m,Command::Trim{id:1,source_in:290,duration:20}).is_err());assert_eq!(p,before);h.apply(&mut p,&m,append()).unwrap();let before=p.clone();assert!(h.apply(&mut p,&m,Command::Move{id:2,track:0,start:1}).is_err());assert_eq!(p,before);}
 #[test]fn reorder_move_and_serialize(){let(mut p,mut h,m)=(Project::new("test".into()),TimelineHistory::default(),media());h.apply(&mut p,&m,append()).unwrap();h.apply(&mut p,&m,append()).unwrap();h.apply(&mut p,&m,Command::Reorder{id:2,index:0}).unwrap();assert_eq!(p.tracks[0].clips[0].id,2);h.apply(&mut p,&m,Command::AddTrack{name:"Overlay".into()}).unwrap();h.apply(&mut p,&m,Command::Move{id:1,track:1,start:0}).unwrap();assert_eq!(samples(&p,0).unwrap().len(),2);let loaded:Project=serde_json::from_str(&serde_json::to_string(&p).unwrap()).unwrap();assert_eq!(loaded,p);h.apply(&mut p,&m,Command::Undo).unwrap();h.apply(&mut p,&m,Command::Remove{id:2}).unwrap();assert!(!h.can_redo());}
 #[test]fn fractional_timebase(){let mut p=Project::new("test".into());p.fps_num=30000;p.fps_den=1001;assert_eq!(frame_to_us(&p,30).unwrap(),1_001_000);assert_eq!(duration_frames(&p,1001).unwrap(),30);}
}

#[derive(Serialize,Debug)]
pub struct PreviewSegment<'a>{pub uri:&'a str,pub start_us:u64,pub end_us:u64,pub source_in_us:u64,pub source_out_us:u64}
/// First vertical slice: contiguous single video track. Reject unsupported compositions instead of silently dropping layers.
pub fn preview_plan<'a>(p:&'a Project,media:&[Media])->Result<Vec<PreviewSegment<'a>>>{
 validate(p,media)?;
 let mut nonempty=p.tracks.iter().filter(|t|!t.clips.is_empty());
 let track=nonempty.next().ok_or("timeline is empty")?;
 if nonempty.next().is_some(){return Err("multilayer playback not implemented yet");}
 let mut clips:Vec<_>=track.clips.iter().collect();clips.sort_by_key(|c|c.start);
 let mut end=0;let mut result=vec![];
 for c in clips{
  if c.start!=end{return Err("timeline gaps require future compositor");}
  if c.style!=crate::compositor::Style::default(){return Err("transformed clips require composited playback/export; use frame preview");}
  if !media.iter().any(|m|m.uri==c.media&&m.mime.starts_with("video/")){return Err("audio timeline playback not implemented yet");}
  end=c.start.checked_add(c.duration).ok_or("timeline overflow")?;
  let source_end=c.source_in.checked_add(c.duration).ok_or("source overflow")?;
  let seg=PreviewSegment{uri:&c.media,start_us:frame_to_us(p,c.start)?,end_us:frame_to_us(p,end)?,source_in_us:frame_to_us(p,c.source_in)?,source_out_us:frame_to_us(p,source_end)?};
  if seg.end_us>i64::MAX as u64||seg.source_out_us>i64::MAX as u64||seg.end_us<=seg.start_us||seg.source_out_us<=seg.source_in_us{return Err("unsupported timestamp range");}
  result.push(seg);
 }
 Ok(result)
}
#[cfg(test)]mod plan_tests{
 use super::*;
 fn media()->Vec<Media>{vec![Media{uri:"content://v".into(),name:"v".into(),mime:"video/mp4".into(),size_bytes:None,duration_ms:Some(10000),width:None,height:None,rotation:None,fps:None,video_codec:None,audio_codec:None,sample_rate:None,channels:None}]}
 #[test]fn trimmed_ranges(){let mut p=Project::new("p".into());let m=media();let mut h=TimelineHistory::default();h.apply(&mut p,&m,Command::Append{track:0,uri:m[0].uri.clone()}).unwrap();h.apply(&mut p,&m,Command::Trim{id:1,source_in:30,duration:60}).unwrap();h.apply(&mut p,&m,Command::Append{track:0,uri:m[0].uri.clone()}).unwrap();let plan=preview_plan(&p,&m).unwrap();assert_eq!(plan[0].source_in_us,1000000);assert_eq!(plan[0].source_out_us,3000000);assert_eq!(plan[1].start_us,2000000);h.apply(&mut p,&m,Command::Move{id:2,track:0,start:61}).unwrap();assert!(preview_plan(&p,&m).is_err());}
}

#[derive(Serialize)]
pub struct LayerPlan<'a>{pub width:u32,pub height:u32,pub frame:u64,pub layers:Vec<Sample<'a>>}
/// A still-frame plan excludes audio, preserves track order, and refuses unknown media.
pub fn layer_plan<'a>(p:&'a Project,media:&[Media],frame:u64)->Result<LayerPlan<'a>>{
 validate(p,media)?;
 if frame>=duration(p)?{return Err("frame outside timeline");}
 let layers=crate::compositor::active_layers(p,frame)?.into_iter().filter(|s|media.iter().any(|m|m.uri==s.uri&&m.mime.starts_with("video/"))).collect();
 Ok(LayerPlan{width:p.width,height:p.height,frame,layers})
}
#[cfg(test)]mod style_tests{
 use super::*;
 #[test]fn styles_persist_split_undo_and_guard_legacy_export(){
  let mut p=Project::new("style".into());let m=vec![Media{uri:"content://v".into(),name:"v".into(),mime:"video/mp4".into(),size_bytes:None,duration_ms:Some(10000),width:None,height:None,rotation:None,fps:None,video_codec:None,audio_codec:None,sample_rate:None,channels:None}];
  let mut h=TimelineHistory::default();h.apply(&mut p,&m,Command::Append{track:0,uri:m[0].uri.clone()}).unwrap();
  let style=crate::compositor::Style{x:0.8,opacity:0.5,..Default::default()};
  h.apply(&mut p,&m,Command::SetStyle{id:1,style}).unwrap();
  assert!(preview_plan(&p,&m).is_err());assert_eq!(layer_plan(&p,&m,5).unwrap().layers[0].style,style);
  h.apply(&mut p,&m,Command::Split{id:1,at:100}).unwrap();assert_eq!(p.tracks[0].clips[1].style,style);
  h.apply(&mut p,&m,Command::Undo).unwrap();h.apply(&mut p,&m,Command::Undo).unwrap();assert!(preview_plan(&p,&m).is_ok());
  h.apply(&mut p,&m,Command::Redo).unwrap();assert_eq!(p.tracks[0].clips[0].style,style);
  let mut raw=serde_json::to_value(&p).unwrap();raw["tracks"][0]["clips"][0].as_object_mut().unwrap().remove("style");
  let old:Project=serde_json::from_value(raw).unwrap();assert_eq!(old.tracks[0].clips[0].style,Default::default());
 }
}

pub const LIVE_LAYER_LIMIT:usize=2;
#[derive(Serialize)]
pub struct LiveClip<'a>{pub id:u64,pub track:usize,pub uri:&'a str,pub start:u64,pub duration:u64,pub source_in:u64,pub style:crate::compositor::Style}
#[derive(Serialize)]
pub struct LivePlan<'a>{pub width:u32,pub height:u32,pub fps_num:u32,pub fps_den:u32,pub duration_frames:u64,pub duration_us:u64,pub clips:Vec<LiveClip<'a>>}
/// Immutable plan for a bounded, silent, two-decoder preview. Gaps render black.
pub fn live_plan<'a>(p:&'a Project,media:&[Media])->Result<LivePlan<'a>>{
 validate(p,media)?;
 if p.width>7680||p.height>7680||u64::from(p.fps_num)>60*u64::from(p.fps_den)||p.fps_num<p.fps_den{return Err("live composition supports 1–60 FPS and up to 7680 pixel canvas");}
 let frames=duration(p)?;let us=frame_to_us(p,frames)?;
 if us==0||us>86_400_000_000{return Err("live composition duration must be within 24 hours");}
 let mut clips=vec![];let mut events=vec![];
 for (track,tr) in p.tracks.iter().enumerate(){for c in &tr.clips{
  let m=media.iter().find(|m|m.uri==c.media).ok_or("missing media")?;
  if m.mime.starts_with("audio/"){continue;}
  if !m.mime.starts_with("video/"){return Err("live composition supports video layers only");}
  if let (Some(w),Some(h))=(m.width,m.height){if w>1920||h>1920||u64::from(w)*u64::from(h)>2_073_600{return Err("live composition currently supports up to 1080p per source");}}
  let end=c.start.checked_add(c.duration).ok_or("clip end overflow")?;
  if frame_to_us(p,c.source_in+c.duration)?>i64::MAX as u64{return Err("source timestamp exceeds signed range");}
  events.push((c.start,1i32));events.push((end,-1i32));
  clips.push(LiveClip{id:c.id,track,uri:&c.media,start:c.start,duration:c.duration,source_in:c.source_in,style:c.style});
 }}
 if clips.is_empty(){return Err("no video layers");}
 events.sort_unstable();let mut active=0i32;
 for (_,delta) in events{active+=delta;if active>LIVE_LAYER_LIMIT as i32{return Err("live composition currently supports two overlapping video layers");}}
 clips.sort_by_key(|c|(c.track,c.start));
 Ok(LivePlan{width:p.width,height:p.height,fps_num:p.fps_num,fps_den:p.fps_den,duration_frames:frames,duration_us:us,clips})
}
#[cfg(test)]mod live_tests{
 use super::*;
 #[test]fn two_layers_and_gaps(){
  let mut p=Project::new("live".into());let m=vec![Media{uri:"content://v".into(),name:"v".into(),mime:"video/mp4".into(),size_bytes:None,duration_ms:Some(10000),width:Some(1920),height:Some(1080),rotation:None,fps:None,video_codec:None,audio_codec:None,sample_rate:None,channels:None}];
  let mut h=TimelineHistory::default();h.apply(&mut p,&m,Command::Append{track:0,uri:m[0].uri.clone()}).unwrap();h.apply(&mut p,&m,Command::Move{id:1,track:0,start:20}).unwrap();
  h.apply(&mut p,&m,Command::AddTrack{name:"overlay".into()}).unwrap();h.apply(&mut p,&m,Command::Append{track:1,uri:m[0].uri.clone()}).unwrap();
  let plan=live_plan(&p,&m).unwrap();assert_eq!(plan.clips.len(),2);assert_eq!(plan.clips[0].start,20);assert_eq!(plan.duration_frames,320);
  h.apply(&mut p,&m,Command::AddTrack{name:"third".into()}).unwrap();h.apply(&mut p,&m,Command::Append{track:2,uri:m[0].uri.clone()}).unwrap();assert!(live_plan(&p,&m).is_err());
 }
}

/// Offline video-only export plan, using the same ordered layer semantics as live preview.
/// Audio is deliberately not silently dropped: the caller must explicitly request video-only.
#[derive(Serialize)]
pub struct CompositeExportPlan<'a>{
 pub composition:LivePlan<'a>,pub output_width:u32,pub output_height:u32,
 pub frame_count:u64,pub duration_us:u64,pub audio_included:bool,
}
pub fn composite_export_plan<'a>(p:&'a Project,media:&[Media],width:u32,height:u32,video_only:bool)->Result<CompositeExportPlan<'a>>{
 if !video_only{return Err("composite audio export is not implemented");}
 if !(2..=1920).contains(&width)||!(2..=1920).contains(&height)||width%2!=0||height%2!=0||u64::from(width)*u64::from(height)>2_073_600{return Err("composite export requires even dimensions up to 1080p pixels");}
 // The initial encoder slice is deliberately bounded; longer exports need resource benchmarks.
 let composition=live_plan(p,media)?;
 if composition.duration_us>600_000_000{return Err("initial composite export supports up to 10 minutes");}
 Ok(CompositeExportPlan{frame_count:composition.duration_frames,duration_us:composition.duration_us,composition,output_width:width,output_height:height,audio_included:false})
}
#[cfg(test)]mod composite_export_tests{
 use super::*;
 #[test]fn export_preserves_gaps_and_transforms(){
  let mut p=Project::new("export".into());
  let m=vec![Media{uri:"content://v".into(),name:"v".into(),mime:"video/mp4".into(),size_bytes:None,duration_ms:Some(10000),width:Some(1280),height:Some(720),rotation:None,fps:None,video_codec:None,audio_codec:None,sample_rate:None,channels:None}];
  let mut h=TimelineHistory::default();
  h.apply(&mut p,&m,Command::Append{track:0,uri:m[0].uri.clone()}).unwrap();
  h.apply(&mut p,&m,Command::Move{id:1,track:0,start:30}).unwrap();
  let style=crate::compositor::Style{opacity:0.5,scale_x:0.4,scale_y:0.4,..Default::default()};
  h.apply(&mut p,&m,Command::SetStyle{id:1,style}).unwrap();
  let plan=composite_export_plan(&p,&m,1280,720,true).unwrap();
  assert_eq!(plan.frame_count,330);assert_eq!(plan.duration_us,11_000_000);assert_eq!(plan.composition.clips[0].start,30);assert_eq!(plan.composition.clips[0].style,style);
  assert!(composite_export_plan(&p,&m,1280,720,false).is_err());
  assert!(composite_export_plan(&p,&m,1279,720,true).is_err());
 }
}
