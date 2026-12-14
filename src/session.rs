//! In-memory catalog ownership. No disk I/O or JNI in this slice.
use crate::{projects::{Catalog,Request,Media},timeline::{Command,TimelineHistory}};
use std::{collections::BTreeMap,io,sync::Arc};

fn invalid(s:&str)->io::Error { io::Error::new(io::ErrorKind::InvalidData,s) }

#[derive(Clone)]
pub struct SessionSnapshot {
    catalog: Arc<Catalog>,
    revision: u64,
    playback_generation: u64,
}
impl SessionSnapshot {
    pub fn catalog(&self)->&Catalog { &self.catalog }
    pub fn revision(&self)->u64 { self.revision }
    pub fn playback_generation(&self)->u64 { self.playback_generation }
}

/// Single logical writer; caller serializes access. Snapshot readers need no session lock.
/// Revisions are session-local, not persisted in the existing catalog schema.
pub struct ProjectSession {
    catalog: Arc<Catalog>,
    history: BTreeMap<u64,TimelineHistory>,
    revision: u64,
    persisted_revision: u64,
    playback_generation: u64,
}
impl ProjectSession {
    pub fn new(catalog:Catalog)->io::Result<Self> {
        catalog.validate()?;
        Ok(Self{catalog:Arc::new(catalog),history:BTreeMap::new(),revision:0,persisted_revision:0,playback_generation:0})
    }
    pub fn snapshot(&self)->SessionSnapshot {
        SessionSnapshot{catalog:Arc::clone(&self.catalog),revision:self.revision,playback_generation:self.playback_generation}
    }
    pub fn persisted_revision(&self)->u64 { self.persisted_revision }
    /// Acknowledge only a completed save from this session's writer.
    pub(crate) fn acknowledge(&mut self, revision:u64)->io::Result<()> {
        if revision>self.revision { return Err(invalid("future persistence revision")); }
        self.persisted_revision=self.persisted_revision.max(revision);
        Ok(())
    }
    pub fn dirty(&self)->bool { self.revision!=self.persisted_revision }
    pub fn can_undo(&self,id:u64)->bool { self.history.get(&id).is_some_and(TimelineHistory::can_undo) }
    pub fn can_redo(&self,id:u64)->bool { self.history.get(&id).is_some_and(TimelineHistory::can_redo) }

    fn commit(&mut self,next:Catalog,affects_playback:bool)->io::Result<()> {
        next.validate()?;
        if *self.catalog==next { return Ok(()); }
        let revision=self.revision.checked_add(1).ok_or_else(||invalid("revision exhausted"))?;
        let generation=if affects_playback {self.playback_generation.checked_add(1).ok_or_else(||invalid("generation exhausted"))?}else{self.playback_generation};
        self.catalog=Arc::new(next);
        self.revision=revision;
        self.playback_generation=generation;
        Ok(())
    }
    pub fn apply_catalog(&mut self,request:Request)->io::Result<Option<u64>> {
        let mut next=(*self.catalog).clone();
        let id=request.id;
        let invalidate_history=matches!(request.action.as_str(),"settings"|"delete"|"restore");
        let affects=matches!(request.action.as_str(),"settings"|"delete"|"restore");
        let result=next.apply(request)?;
        let before=self.revision;
        self.commit(next,affects)?;
        if invalidate_history && self.revision!=before { self.history.remove(&id); }
        Ok(result)
    }
    pub fn import_media(&mut self,id:u64,items:Vec<Media>)->io::Result<usize> {
        let mut next=(*self.catalog).clone();
        let count=next.import_media(id,items)?;
        let before=self.revision;
        self.commit(next,true)?;
        if self.revision!=before { self.history.remove(&id); }
        Ok(count)
    }
    pub fn remove_media(&mut self,id:u64,uri:&str)->io::Result<()> {
        let mut next=(*self.catalog).clone();
        next.remove_media(id,uri)?;
        let before=self.revision;
        self.commit(next,true)?;
        if self.revision!=before { self.history.remove(&id); }
        Ok(())
    }
    pub fn merge_backup(&mut self,raw:&str)->io::Result<usize> {
        let mut next=(*self.catalog).clone();
        let count=next.merge_backup(raw)?;
        self.commit(next,false)?;
        Ok(count)
    }
    pub fn apply_timeline(&mut self,id:u64,cmd:Command)->io::Result<()> {
        let mut next=(*self.catalog).clone();
        let entry=next.entries.iter_mut().find(|e|e.id==id&&!e.deleted).ok_or_else(||invalid("active project not found"))?;
        if matches!(&cmd,Command::List) { return Ok(()); }
        let mut history=self.history.get(&id).cloned().unwrap_or_default();
        history.apply(&mut entry.project,&entry.media,cmd).map_err(invalid)?;
        self.commit(next,true)?;
        self.history.insert(id,history);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn request(action:&str,id:u64,name:&str)->Request {
        Request{action:action.into(),id,name:name.into(),width:1920,height:1080,fps:30}
    }
    fn media()->Media {
        Media{uri:"content://v".into(),name:"v".into(),mime:"video/mp4".into(),size_bytes:None,duration_ms:Some(10000),width:None,height:None,rotation:None,fps:None,video_codec:None,audio_codec:None,sample_rate:None,channels:None}
    }
    fn session()->ProjectSession {
        let mut s=ProjectSession::new(Catalog::default()).unwrap();
        s.apply_catalog(request("create",0,"test")).unwrap();
        s.import_media(1,vec![media()]).unwrap();
        s
    }
    #[test] fn snapshots_and_history() {
        let mut s=session();
        let old=s.snapshot();
        s.apply_timeline(1,Command::Append{track:0,uri:media().uri}).unwrap();
        let edited=s.snapshot();
        assert_eq!(old.catalog().entries[0].project.tracks[0].clips.len(),0);
        assert_eq!(edited.catalog().entries[0].project.tracks[0].clips.len(),1);
        assert_eq!(edited.revision(),old.revision()+1);
        assert_eq!(edited.playback_generation(),old.playback_generation()+1);
        assert!(s.can_undo(1));
        s.apply_timeline(1,Command::Undo).unwrap();
        assert!(s.can_redo(1));
        s.apply_timeline(1,Command::Redo).unwrap();
        assert_eq!(s.snapshot().catalog(),edited.catalog());
        assert!(s.dirty());
        assert_eq!(s.persisted_revision(),0);
    }
    #[test] fn invalid_and_noop_are_transactional() {
        let mut s=session();
        let before=s.snapshot();
        assert!(s.apply_timeline(1,Command::Remove{id:999}).is_err());
        s.apply_timeline(1,Command::List).unwrap();
        s.apply_catalog(request("rename",1,"test")).unwrap();
        assert_eq!(s.snapshot().revision(),before.revision());
        assert_eq!(s.snapshot().playback_generation(),before.playback_generation());
        assert!(!s.can_undo(1));
        s.apply_catalog(request("rename",1,"new")).unwrap();
        assert_eq!(s.snapshot().revision(),before.revision()+1);
        assert_eq!(s.snapshot().playback_generation(),before.playback_generation());
    }
    #[test] fn catalog_changes_and_schema() {
        let mut s=session();
        s.apply_catalog(request("create",0,"second")).unwrap();
        s.apply_timeline(1,Command::Append{track:0,uri:media().uri}).unwrap();
        s.apply_catalog(request("rename",2,"renamed")).unwrap();
        s.apply_timeline(1,Command::Undo).unwrap();
        let snapshot=s.snapshot();
        assert_eq!(snapshot.catalog().entries[1].project.name,"renamed");
        let encoded=snapshot.catalog().backup_json().unwrap();
        let decoded:Catalog=serde_json::from_str(&encoded).unwrap();
        assert_eq!(&decoded,snapshot.catalog());
    }
}
