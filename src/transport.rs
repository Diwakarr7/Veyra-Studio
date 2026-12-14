//! Shared transport model. Caller supplies monotonic nanoseconds; no platform calls.
//! Serialized control writers and coherent reader snapshots; not for RT callbacks.
use std::sync::RwLock;

#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum State { Stopped, Seeking, Priming, Ready, Playing, Paused, Ended, Error }
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum ClockSource { Monotonic, Audio }
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub struct Snapshot {
    pub generation:u64,
    pub state:State,
    pub source:ClockSource,
    pub duration_us:u64,
    position_us:u64,
    anchor_ns:u64,
    audio:Option<AudioAnchor>,
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub struct AudioAnchor {
    pub frame:u64,
    pub timestamp_ns:u64,
    pub origin_frame:u64,
    pub origin_us:u64,
    pub sample_rate:u32,
}
impl AudioAnchor {
    fn position(self,now_ns:u64)->u64 {
        // Signed arithmetic handles timestamps on either side of the sample.
        let elapsed=i128::from(now_ns)-i128::from(self.timestamp_ns);
        let frames=(i128::from(self.frame)-i128::from(self.origin_frame))*1_000_000_000
            +elapsed*i128::from(self.sample_rate);
        let us=i128::from(self.origin_us)+frames/(i128::from(self.sample_rate)*1000);
        us.clamp(0,i128::from(u64::MAX)) as u64
    }
}
impl Snapshot {
    pub fn position_us(self,now_ns:u64)->u64 {
        let pos=if self.state!=State::Playing {self.position_us}
        else if let Some(a)=self.audio {a.position(now_ns)}
        else {self.position_us.saturating_add(now_ns.saturating_sub(self.anchor_ns)/1000)};
        pos.min(self.duration_us)
    }
    pub fn delay_ns(self,pts_us:u64,now_ns:u64)->Option<u64>{
        if self.state!=State::Playing{return None;}
        Some(pts_us.saturating_sub(self.position_us(now_ns)).saturating_mul(1000))
    }
}
type Result<T>=std::result::Result<T,&'static str>;
/// Control and timing worker only. RwLock deliberately provides coherent publication
/// in this first slice. RT-safe atomic publication is a separate integration gate.
pub struct TransportClock { inner:RwLock<Snapshot> }
impl Default for TransportClock {
    fn default()->Self {Self::new()}
}
impl TransportClock {
    pub fn new()->Self {Self{inner:RwLock::new(Snapshot{generation:0,state:State::Stopped,source:ClockSource::Monotonic,duration_us:0,position_us:0,anchor_ns:0,audio:None})}}
    pub fn snapshot(&self)->Result<Snapshot>{self.inner.read().map(|s|*s).map_err(|_|"transport lock poisoned")}
    fn change<T>(&self,f:impl FnOnce(&mut Snapshot)->Result<T>)->Result<T>{
        let mut guard=self.inner.write().map_err(|_|"transport lock poisoned")?;
        let mut next=*guard;let value=f(&mut next)?;*guard=next;Ok(value)
    }
    fn bump(s:&mut Snapshot)->Result<u64>{
        s.generation=s.generation.checked_add(1).ok_or("transport generation exhausted")?;
        s.audio=None;s.source=ClockSource::Monotonic;Ok(s.generation)
    }
    fn check(s:&Snapshot,generation:u64)->Result<()>{
        if s.generation!=generation{return Err("stale transport generation");}Ok(())
    }
    pub fn open(&self,duration_us:u64,now_ns:u64)->Result<u64>{
        if duration_us==0{return Err("empty transport duration");}
        self.change(|s|{let g=Self::bump(s)?;s.duration_us=duration_us;s.position_us=0;s.anchor_ns=now_ns;s.state=State::Paused;Ok(g)})
    }
    pub fn seek(&self,target_us:u64,now_ns:u64)->Result<u64>{
        self.change(|s|{if s.duration_us==0||matches!(s.state,State::Stopped|State::Error){return Err("transport not open");}
            let g=Self::bump(s)?;s.position_us=target_us.min(s.duration_us);s.anchor_ns=now_ns;s.state=State::Seeking;Ok(g)})
    }
    pub fn prime(&self,g:u64)->Result<()>{
        self.change(|s|{Self::check(s,g)?;if s.state!=State::Seeking{return Err("not seeking");}s.state=State::Priming;Ok(())})
    }
    pub fn ready(&self,g:u64)->Result<()>{
        self.change(|s|{Self::check(s,g)?;if s.state!=State::Priming{return Err("not priming");}s.state=State::Ready;Ok(())})
    }
    pub fn play(&self,g:u64,now_ns:u64)->Result<()>{
        self.change(|s|{Self::check(s,g)?;if !matches!(s.state,State::Ready|State::Paused){return Err("not ready to play");}
            if s.position_us>=s.duration_us{return Err("seek before replay");}
            s.anchor_ns=now_ns;s.audio=None;s.source=ClockSource::Monotonic;s.state=State::Playing;Ok(())})
    }
    pub fn pause(&self,g:u64,now_ns:u64)->Result<u64>{
        self.change(|s|{Self::check(s,g)?;if !matches!(s.state,State::Playing|State::Ready){return Err("not playing or ready");}
            s.position_us=s.position_us(now_ns);s.anchor_ns=now_ns;let next=Self::bump(s)?;s.state=State::Paused;Ok(next)})
    }
    /// Timestamp publication from a non-RT worker; reject stale generation and
    /// backwards hardware samples. Caller establishes origin after preroll.
    pub fn audio_anchor(&self,g:u64,a:AudioAnchor,now_ns:u64)->Result<()>{
        if !(8000..=384000).contains(&a.sample_rate)||a.timestamp_ns>now_ns||a.frame<a.origin_frame{return Err("invalid audio timestamp");}
        self.change(|s|{Self::check(s,g)?;if s.state!=State::Playing{return Err("not playing");}
            if let Some(old)=s.audio{
                if a.timestamp_ns<=old.timestamp_ns||a.frame<old.frame||a.sample_rate!=old.sample_rate||a.origin_frame!=old.origin_frame||a.origin_us!=old.origin_us{return Err("stale or changed audio mapping");}
            }
            s.audio=Some(a);s.source=ClockSource::Audio;Ok(())})
    }
    /// Route loss invalidates old audio observations and preserves current time.
    pub fn fallback(&self,g:u64,now_ns:u64)->Result<u64>{
        self.change(|s|{Self::check(s,g)?;if s.state!=State::Playing{return Err("not playing");}
            s.position_us=s.position_us(now_ns);s.anchor_ns=now_ns;Self::bump(s)})
    }
    pub fn tick(&self,g:u64,now_ns:u64)->Result<bool>{
        self.change(|s|{Self::check(s,g)?;if s.state==State::Playing&&s.position_us(now_ns)>=s.duration_us{
            s.position_us=s.duration_us;Self::bump(s)?;s.state=State::Ended;return Ok(true);
        }Ok(false)})
    }
    pub fn stop(&self)->Result<u64>{
        self.change(|s|{let g=Self::bump(s)?;s.position_us=0;s.duration_us=0;s.state=State::Stopped;Ok(g)})
    }
    pub fn fail(&self,g:u64,now_ns:u64)->Result<u64>{
        self.change(|s|{Self::check(s,g)?;s.position_us=s.position_us(now_ns);let next=Self::bump(s)?;s.state=State::Error;Ok(next)})
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]fn seek_pause_resume_and_stale_generation(){
        let c=TransportClock::new();let g=c.open(10_000_000,0).unwrap();
        c.play(g,0).unwrap();assert_eq!(c.snapshot().unwrap().position_us(1_000_000_000),1_000_000);
        let p=c.pause(g,1_000_000_000).unwrap();assert_eq!(c.snapshot().unwrap().position_us(9_000_000_000),1_000_000);
        assert!(c.play(g,0).is_err());c.play(p,9_000_000_000).unwrap();
        let q=c.seek(4_000_000,10_000_000_000).unwrap();assert!(c.ready(q).is_err());
        c.prime(q).unwrap();c.ready(q).unwrap();c.play(q,10_000_000_000).unwrap();
        assert_eq!(c.snapshot().unwrap().position_us(10_500_000_000),4_500_000);
    }
    #[test]fn audio_mapping_and_route_fallback(){
        let c=TransportClock::new();let g=c.open(10_000_000,0).unwrap();c.play(g,0).unwrap();
        let a=AudioAnchor{frame:49000,timestamp_ns:1_000_000_000,origin_frame:1000,origin_us:0,sample_rate:48000};
        c.audio_anchor(g,a,1_000_000_000).unwrap();
        assert_eq!(c.snapshot().unwrap().position_us(1_500_000_000),1_500_000);
        assert!(c.audio_anchor(g,a,1_500_000_000).is_err());
        let next=c.fallback(g,1_500_000_000).unwrap();assert_ne!(next,g);
        assert_eq!(c.snapshot().unwrap().position_us(2_000_000_000),2_000_000);
        assert!(c.audio_anchor(g,a,2_000_000_000).is_err());
    }
    #[test]fn negotiated_rate_and_signed_mapping(){
        let a=AudioAnchor{frame:44100,timestamp_ns:1_000_000_000,origin_frame:0,origin_us:500_000,sample_rate:44100};
        assert_eq!(a.position(500_000_000),1_000_000);assert_eq!(a.position(2_000_000_000),2_500_000);
    }
    #[test]fn end_and_error(){
        let c=TransportClock::new();let g=c.open(1000,0).unwrap();c.play(g,0).unwrap();
        assert!(c.tick(g,2_000_000).unwrap());let s=c.snapshot().unwrap();assert_eq!(s.state,State::Ended);assert_eq!(s.position_us(u64::MAX),1000);
        assert!(c.play(s.generation,0).is_err());let q=c.seek(0,0).unwrap();c.fail(q,0).unwrap();
        assert_eq!(c.snapshot().unwrap().state,State::Error);c.stop().unwrap();
    }
}
