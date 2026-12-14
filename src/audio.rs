//! Bounded, allocation-free PCM mixing primitives. Platform adapters handle decode/output.
pub const MAX_CHANNELS:usize=8;
pub const MAX_SOURCES:usize=32;
#[derive(Clone,Copy)]
pub struct Input<'a>{pub pcm:&'a [f32],pub gain:f32}
/// Inputs and output share a sample rate, channel layout and frame count.
/// Mix in f64, then saturate once at the output; no hidden normalization.
pub fn mix(inputs:&[Input<'_>],channels:usize,out:&mut [f32])->Result<(), &'static str>{
 if channels==0||channels>MAX_CHANNELS||out.len()%channels!=0||inputs.len()>MAX_SOURCES{return Err("invalid mix shape");}
 if inputs.iter().any(|s|s.pcm.len()!=out.len()||!s.gain.is_finite()||s.gain<0.0||s.gain>16.0||s.pcm.iter().any(|v|!v.is_finite())){return Err("invalid PCM input");}
 for (i,dst) in out.iter_mut().enumerate(){let sum=inputs.iter().map(|s|f64::from(s.pcm[i])*f64::from(s.gain)).sum::<f64>();*dst=sum.clamp(-1.0,1.0) as f32;}
 Ok(())
}
pub fn timestamp_to_sample(us:u64,rate:u32)->Result<u64,&'static str>{
 if !(8000..=384000).contains(&rate){return Err("invalid sample rate");}
 u64::try_from(u128::from(us)*u128::from(rate)/1_000_000).map_err(|_|"sample position overflow")
}
/// Apply a linear gain ramp to avoid abrupt block-boundary changes.
pub fn gain_ramp(pcm:&mut [f32],channels:usize,from:f32,to:f32)->Result<(), &'static str>{
 if channels==0||channels>MAX_CHANNELS||pcm.len()%channels!=0||![from,to].iter().all(|v|v.is_finite()&&*v>=0.0&&*v<=16.0)||pcm.iter().any(|v|!v.is_finite()){return Err("invalid gain ramp");}
 let frames=pcm.len()/channels;
 for (i,frame) in pcm.chunks_exact_mut(channels).enumerate(){let a=if frames<=1{1.0}else{i as f64/(frames-1) as f64};let g=f64::from(from)+(f64::from(to)-f64::from(from))*a;for s in frame{*s=(f64::from(*s)*g).clamp(-1.0,1.0) as f32;}}
 Ok(())
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn mix_saturates_once(){let a=[0.8,-0.8,0.5,-0.5];let b=[0.8,-0.8,0.5,-0.5];let c=[-0.8,0.8,0.0,0.0];let mut o=[0.0;4];mix(&[Input{pcm:&a,gain:1.0},Input{pcm:&b,gain:1.0},Input{pcm:&c,gain:1.0}],2,&mut o).unwrap();assert_eq!(o,[0.8,-0.8,1.0,-1.0]);mix(&[],2,&mut o).unwrap();assert_eq!(o,[0.0;4]);}
 #[test]fn mute_and_shape(){let a=[0.5,-0.5];let mut o=[0.0;2];mix(&[Input{pcm:&a,gain:0.0}],2,&mut o).unwrap();assert_eq!(o,[0.0;2]);assert!(mix(&[Input{pcm:&a,gain:f32::NAN}],2,&mut o).is_err());assert!(mix(&[],0,&mut o).is_err());}
 #[test]fn timestamps(){assert_eq!(timestamp_to_sample(1_001_000,48_000).unwrap(),48_048);assert!(timestamp_to_sample(1,0).is_err());}
 #[test]fn ramp(){let mut a=[1.0;6];gain_ramp(&mut a,2,0.0,1.0).unwrap();assert_eq!(a,[0.0,0.0,0.5,0.5,1.0,1.0]);}
}
