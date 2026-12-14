//! SDR BT.709 limited-range I420, with 2x2 chroma averaging.
pub fn rgba_to_i420(src:&[u8],w:usize,h:usize,stride:usize)->Result<Vec<u8>, &'static str>{
 if w<2||h<2||w>1920||h>1920||w%2!=0||h%2!=0||w*h>2_073_600||stride<w*4||stride.checked_mul(h).map_or(true,|n|n>src.len()){return Err("invalid RGBA extent");}
 let n=w*h;let mut out=vec![0;n+n/2];
 fn y(r:i32,g:i32,b:i32)->u8{(16+((47*r+157*g+16*b+128)>>8)).clamp(16,235)as u8}
 for row in (0..h).step_by(2){for col in (0..w).step_by(2){
  let(mut r,mut g,mut b)=(0,0,0);
  for dy in 0..2{for dx in 0..2{let off=(row+dy)*stride+(col+dx)*4;let(a,c,d)=(src[off]as i32,src[off+1]as i32,src[off+2]as i32);out[(row+dy)*w+col+dx]=y(a,c,d);r+=a;g+=c;b+=d;}}
  let i=(row/2)*(w/2)+col/2;
  out[n+i]=(128+((-26*r-87*g+113*b+512)>>10)).clamp(16,240)as u8;
  out[n+n/4+i]=(128+((112*r-102*g-10*b+512)>>10)).clamp(16,240)as u8;
 }}
 Ok(out)
}
#[cfg(test)]mod tests{use super::*;#[test]fn black_white_and_padding(){let mut p=vec![0;24];for i in [12,16]{p[i..i+4].copy_from_slice(&[255,255,255,255]);}let y=rgba_to_i420(&p,2,2,12).unwrap();assert_eq!(y,[16,16,235,235,128,128]);assert!(rgba_to_i420(&p,3,2,12).is_err());assert!(rgba_to_i420(&p[..10],2,2,12).is_err());}}
