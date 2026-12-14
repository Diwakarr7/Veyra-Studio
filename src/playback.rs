//! Platform-independent monotonic playback clock. All time values are caller-provided.
#[derive(Default, Debug)]
pub struct PlaybackClock { anchor: Option<(i64,i64)> }
impl PlaybackClock {
    pub fn reset(&mut self) { self.anchor=None; }
    /// Nanoseconds until a frame is due. Anchor the first frame after start/resume.
    pub fn delay_ns(&mut self, pts_us:i64, now_ns:i64)->i64 {
        let (pts,now)=*self.anchor.get_or_insert((pts_us,now_ns));
        let delta=pts_us.saturating_sub(pts).max(0).saturating_mul(1000);
        now.saturating_add(delta).saturating_sub(now_ns).max(0)
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn timestamps_and_late_frames(){
        let mut c=PlaybackClock::default();
        assert_eq!(c.delay_ns(1_000_000,100),0);
        assert_eq!(c.delay_ns(1_040_000,10_000_100),30_000_000);
        assert_eq!(c.delay_ns(1_040_000,50_000_100),0);
    }
    #[test] fn resume_reanchors(){
        let mut c=PlaybackClock::default();
        c.delay_ns(0,10);
        c.reset();
        assert_eq!(c.delay_ns(500_000,9_000_000_000),0);
        assert_eq!(c.delay_ns(533_000,9_000_000_000),33_000_000);
    }
    #[test] fn backwards_and_overflow_are_safe(){
        let mut c=PlaybackClock::default();c.delay_ns(100,1000);
        assert_eq!(c.delay_ns(50,1000),0);
        assert!(c.delay_ns(i64::MAX,1000)>=0);
    }
}
