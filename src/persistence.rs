//! Single-writer snapshot persistence primitives. Not yet connected to Android.
use crate::{projects::Catalog,session::{ProjectSession,SessionSnapshot}};
use std::{fs,io::{self,Read,Write},path::{Path,PathBuf},time::{Duration,Instant}};

const LIMIT:u64=16*1024*1024;
pub const DEBOUNCE:Duration=Duration::from_millis(450);
pub const MAX_DELAY:Duration=Duration::from_secs(2);
fn invalid(s:&str)->io::Error {io::Error::new(io::ErrorKind::InvalidData,s)}
fn side(path:&Path,suffix:&str)->PathBuf {
    let mut name=path.as_os_str().to_os_string();
    name.push(suffix);PathBuf::from(name)
}
fn sync_parent(path:&Path)->io::Result<()> {
    #[cfg(unix)] {
        let parent=path.parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or(Path::new("."));
        fs::File::open(parent)?.sync_all()?;
    }
    #[cfg(not(unix))] let _=path;
    Ok(())
}
fn atomic(path:&Path,bytes:&[u8])->io::Result<()> {
    let tmp=side(path,".session-tmp");
    // Exclusive writer for this catalog is required. A leftover temporary file
    // is never a recovery source; replace it only within that ownership boundary.
    let result=(|| {
        let mut f=fs::File::create(&tmp)?;
        f.write_all(bytes)?;
        f.sync_all()?;
        drop(f);
        fs::rename(&tmp,path)?;
        sync_parent(path)
    })();
    if result.is_err(){let _=fs::remove_file(&tmp);}
    result
}
fn read_catalog(path:&Path)->io::Result<Catalog> {
    let mut bytes=Vec::new();
    fs::File::open(path)?.take(LIMIT+1).read_to_end(&mut bytes)?;
    if bytes.len() as u64>LIMIT{return Err(invalid("catalog exceeds persistence limit"));}
    let catalog:Catalog=serde_json::from_slice(&bytes).map_err(io::Error::other)?;
    catalog.validate()?;
    Ok(catalog)
}
/// Recover a fully synced journal before loading the main catalog.
/// Never call while the legacy writer or another session writer is active.
pub fn recover(path:&Path)->io::Result<Catalog> {
    let journal=side(path,".recovery");
    match read_catalog(&journal) {
        Ok(catalog)=>{
            let bytes=serde_json::to_vec(&catalog).map_err(io::Error::other)?;
            atomic(path,&bytes)?;
            fs::remove_file(&journal)?;
            sync_parent(path)?;
            Ok(catalog)
        }
        Err(e) if e.kind()==io::ErrorKind::NotFound=>match read_catalog(path){
            Err(e) if e.kind()==io::ErrorKind::NotFound=>Ok(Catalog::default()),
            result=>result,
        },
        Err(e)=>Err(e), // Fail closed: retain damaged journal for recovery.
    }
}

/// Owned by one serialized worker per catalog path and session lifetime.
/// The worker must not hold the ProjectSession mutex during save.
pub struct SnapshotWriter {
    path:PathBuf,
    last_saved:Option<u64>,
}
impl SnapshotWriter {
    pub fn new(path:PathBuf)->Self {Self{path,last_saved:None}}
    pub fn save(&mut self,snapshot:&SessionSnapshot)->io::Result<u64> {
        let revision=snapshot.revision();
        if self.last_saved.is_some_and(|old|revision<=old){
            return Err(invalid("stale or duplicate snapshot"));
        }
        snapshot.catalog().validate()?;
        let bytes=serde_json::to_vec(snapshot.catalog()).map_err(io::Error::other)?;
        if bytes.len() as u64>LIMIT{return Err(invalid("catalog exceeds persistence limit"));}
        let journal=side(&self.path,".recovery");
        atomic(&journal,&bytes)?;
        atomic(&self.path,&bytes)?;
        fs::remove_file(&journal)?;
        sync_parent(&self.path)?;
        self.last_saved=Some(revision);
        Ok(revision)
    }
}
/// Coalesces pending immutable snapshots in constant queue space.
/// A maximum delay prevents continuous editing from starving saves.
#[derive(Default)]
pub struct PendingSave {
    pending:Option<SessionSnapshot>,
    first:Option<Instant>,
    latest:Option<Instant>,
    highest:Option<u64>,
}
impl PendingSave {
    pub fn submit(&mut self,snapshot:SessionSnapshot,now:Instant)->bool {
        if self.highest.is_some_and(|r|snapshot.revision()<=r){return false;}
        self.highest=Some(snapshot.revision());
        if self.pending.is_none(){self.first=Some(now);}
        self.latest=Some(now);
        self.pending=Some(snapshot);
        true
    }
    pub fn due(&self,now:Instant)->bool {
        self.first.is_some_and(|t|now.saturating_duration_since(t)>=MAX_DELAY)
        ||self.latest.is_some_and(|t|now.saturating_duration_since(t)>=DEBOUNCE)
    }
    pub fn take(&mut self,now:Instant,flush:bool)->Option<SessionSnapshot> {
        if !flush&&!self.due(now){return None;}
        self.first=None;self.latest=None;self.pending.take()
    }
    /// Retry a failed in-flight write unless a newer snapshot is pending.
    pub fn retry(&mut self,snapshot:SessionSnapshot,now:Instant) {
        if self.highest!=Some(snapshot.revision())||self.pending.is_some(){return;}
        self.first=Some(now);self.latest=Some(now);self.pending=Some(snapshot);
    }
}
/// Only the owner of the current session may apply its writer's acknowledgement.
pub fn acknowledge_save(session:&mut ProjectSession,revision:u64)->io::Result<()> {
    session.acknowledge(revision)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::projects::Request;
    use std::sync::atomic::{AtomicU64,Ordering};
    static NEXT:AtomicU64=AtomicU64::new(0);
    struct Dir(PathBuf);
    impl Dir {
        fn new()->Self {
            let path=std::env::temp_dir().join(format!("veyra-persist-{}-{}",std::process::id(),NEXT.fetch_add(1,Ordering::Relaxed)));
            fs::create_dir(&path).unwrap();Self(path)
        }
        fn path(&self)->PathBuf{self.0.join("catalog.json")}
    }
    impl Drop for Dir{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
    fn add(s:&mut ProjectSession,name:&str){
        s.apply_catalog(Request{action:"create".into(),id:0,name:name.into(),width:1920,height:1080,fps:30}).unwrap();
    }
    #[test]fn save_ack_and_stale_rejection(){
        let dir=Dir::new();let path=dir.path();
        let mut s=ProjectSession::new(Catalog::default()).unwrap();
        add(&mut s,"first");let old=s.snapshot();
        add(&mut s,"second");let new=s.snapshot();
        let mut w=SnapshotWriter::new(path.clone());
        acknowledge_save(&mut s,w.save(&old).unwrap()).unwrap();
        assert!(s.dirty());
        acknowledge_save(&mut s,w.save(&new).unwrap()).unwrap();
        assert!(!s.dirty());assert!(w.save(&old).is_err());
        assert_eq!(recover(&path).unwrap().entries.len(),2);
        assert!(acknowledge_save(&mut s,99).is_err());
    }
    #[test]fn recover_after_journal_before_catalog(){
        let dir=Dir::new();let path=dir.path();
        let mut s=ProjectSession::new(Catalog::default()).unwrap();
        add(&mut s,"first");let mut w=SnapshotWriter::new(path.clone());w.save(&s.snapshot()).unwrap();
        add(&mut s,"second");
        atomic(&side(&path,".recovery"),&serde_json::to_vec(s.snapshot().catalog()).unwrap()).unwrap();
        assert_eq!(recover(&path).unwrap().entries.len(),2);
        assert!(!side(&path,".recovery").exists());
        assert_eq!(recover(&path).unwrap().entries.len(),2);
    }
    #[test]fn corrupt_journal_retained(){
        let dir=Dir::new();let path=dir.path();
        fs::write(side(&path,".recovery"),b"bad").unwrap();
        assert!(recover(&path).is_err());assert!(side(&path,".recovery").exists());
    }
    #[test]fn debounce_flush_retry_and_max_delay(){
        let mut s=ProjectSession::new(Catalog::default()).unwrap();
        let mut q=PendingSave::default();let now=Instant::now();
        add(&mut s,"first");q.submit(s.snapshot(),now);
        assert!(q.take(now,false).is_none());
        for i in 1..=5 {add(&mut s,"next");q.submit(s.snapshot(),now+Duration::from_millis(i*400));}
        let latest=q.take(now+MAX_DELAY,false).unwrap();
        assert_eq!(latest.revision(),6);
        q.retry(latest.clone(),now+MAX_DELAY);
        assert!(q.take(now+MAX_DELAY,false).is_none());
        assert_eq!(q.take(now+MAX_DELAY,true).unwrap().revision(),6);
        assert!(!q.submit(latest,now+MAX_DELAY));
    }
}
