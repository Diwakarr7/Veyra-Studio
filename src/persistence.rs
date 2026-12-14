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


/// Worker status is bounded and polled by the session owner. Errors are retained
/// until a successful save; no disk I/O happens under the queue mutex.
#[derive(Clone,Debug,Default)]
pub struct SaveStatus {
    pub persisted_revision:u64,
    pub last_error:Option<String>,
    pub busy:bool,
}
use std::sync::{Arc,Mutex,Condvar};
use std::thread::{self,JoinHandle};

#[derive(Default)]
struct WorkerState {
    queue:PendingSave,
    status:SaveStatus,
    flush:bool,
    stop:bool,
}
type Shared=Arc<(Mutex<WorkerState>,Condvar)>;

/// One worker per path. Caller must exclusively own the catalog and must not
/// mix snapshots from separate sessions. Explicit flush waits are for non-UI threads.
#[derive(Clone)]
pub struct SaveBarrier { shared:Shared }
impl SaveBarrier {
    pub fn flush(&self,revision:u64,timeout:Duration)->io::Result<()> {
        wait_for_revision(&self.shared,revision,timeout)
    }
}
fn wait_for_revision(shared:&Shared,revision:u64,timeout:Duration)->io::Result<()> {
    let (lock,cv)=&**shared;
    let mut s=lock.lock().unwrap();
    let start=Instant::now();
    if s.status.persisted_revision>=revision{return Ok(());}
    if s.queue.highest.map_or(true,|r|r<revision){return Err(invalid("revision not submitted"));}
    s.flush=true;cv.notify_all();
    loop {
        if s.status.persisted_revision>=revision{return Ok(());}
        if s.stop{return Err(io::Error::new(io::ErrorKind::BrokenPipe,"worker stopped"));}
        let remaining=timeout.saturating_sub(start.elapsed());
        if remaining.is_zero(){return Err(io::Error::new(io::ErrorKind::TimedOut,s.status.last_error.clone().unwrap_or_else(||"save timed out".into())));}
        let (next,_)=cv.wait_timeout(s,remaining).unwrap();s=next;
    }
}
pub struct PersistenceWorker {
    shared:Shared,
    thread:Option<JoinHandle<()>>,
}
impl PersistenceWorker {
    pub fn start(path:PathBuf)->io::Result<Self> {
        let shared:Shared=Arc::new((Mutex::new(WorkerState::default()),Condvar::new()));
        let state=Arc::clone(&shared);
        let thread=thread::Builder::new().name("veyra-persistence".into()).spawn(move||{
            let mut writer=SnapshotWriter::new(path);
            let (lock,cv)=&*state;
            loop {
                let snapshot={
                    let mut s=lock.lock().unwrap();
                    loop {
                        if s.stop {return;}
                        let force=s.flush;
                        if let Some(snapshot)=s.queue.take(Instant::now(),force){
                            s.flush=false;s.status.busy=true;break snapshot;
                        }
                        s.flush=false;
                        let (next,_)=cv.wait_timeout(s,Duration::from_millis(50)).unwrap();
                        s=next;
                    }
                };
                let result=writer.save(&snapshot);
                let mut s=lock.lock().unwrap();
                s.status.busy=false;
                match result {
                    Ok(revision)=>{s.status.persisted_revision=revision;s.status.last_error=None;}
                    Err(e)=>{s.status.last_error=Some(e.to_string());s.queue.retry(snapshot,Instant::now());s.flush=false;}
                }
                cv.notify_all();
            }
        })?;
        Ok(Self{shared,thread:Some(thread)})
    }
    pub fn submit(&self,snapshot:SessionSnapshot)->bool {
        let (lock,cv)=&*self.shared;
        let mut s=lock.lock().unwrap();
        if s.stop{return false;}
        let accepted=s.queue.submit(snapshot,Instant::now());
        if accepted{cv.notify_all();}
        accepted
    }
    pub fn status(&self)->SaveStatus {self.shared.0.lock().unwrap().status.clone()}
    pub fn request_flush(&self){
        let (lock,cv)=&*self.shared;
        let mut s=lock.lock().unwrap();s.flush=true;cv.notify_all();
    }
    /// Wait for at least the requested revision, without holding any session lock.
    /// Timeout is not cancellation; the worker can finish later.
    pub fn barrier(&self)->SaveBarrier {SaveBarrier{shared:Arc::clone(&self.shared)}}
    pub fn flush(&self,revision:u64,timeout:Duration)->io::Result<()> {
        self.barrier().flush(revision,timeout)
    }
    /// Must be called off UI thread; an in-flight filesystem call may block.
    /// Explicitly flush before shutdown. Drop is not a durability guarantee.
    pub fn shutdown(mut self)->io::Result<()> {
        self.stop_and_join()
    }
    fn stop_and_join(&mut self)->io::Result<()> {
        {let (lock,cv)=&*self.shared;let mut s=lock.lock().unwrap();s.stop=true;cv.notify_all();}
        if let Some(thread)=self.thread.take(){thread.join().map_err(|_|io::Error::other("persistence worker panicked"))?;}
        Ok(())
    }
}
impl Drop for PersistenceWorker {
    fn drop(&mut self){let _=self.stop_and_join();}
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
    #[test]fn worker_flushes_latest_and_acknowledges(){
        let dir=Dir::new();let path=dir.path();
        let mut s=ProjectSession::new(Catalog::default()).unwrap();
        let w=PersistenceWorker::start(path.clone()).unwrap();
        add(&mut s,"first");assert!(w.submit(s.snapshot()));
        add(&mut s,"second");assert!(w.submit(s.snapshot()));
        let barrier=w.barrier();
        std::thread::spawn(move||barrier.flush(2,Duration::from_secs(5))).join().unwrap().unwrap();
        acknowledge_save(&mut s,w.status().persisted_revision).unwrap();
        assert!(!s.dirty());assert!(w.flush(3,Duration::from_secs(1)).is_err());
        w.shutdown().unwrap();
        assert_eq!(recover(&path).unwrap().entries.len(),2);
    }
    #[test]fn worker_reports_failure_and_recovers(){
        let dir=Dir::new();let parent=dir.0.join("missing");let path=parent.join("catalog.json");
        let mut s=ProjectSession::new(Catalog::default()).unwrap();
        let w=PersistenceWorker::start(path.clone()).unwrap();
        add(&mut s,"first");w.submit(s.snapshot());
        assert!(w.flush(1,Duration::from_millis(600)).is_err());
        assert!(w.status().last_error.is_some());
        fs::create_dir(&parent).unwrap();
        w.flush(1,Duration::from_secs(5)).unwrap();
        assert!(w.status().last_error.is_none());
        w.shutdown().unwrap();
        assert_eq!(recover(&path).unwrap().entries.len(),1);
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
