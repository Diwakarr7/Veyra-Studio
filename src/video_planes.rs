//! Bounds-checked unpacking of explicitly planar I420 output.
pub const MAX_PIXELS:usize=8_294_400;
pub fn unpack_i420(src:&[u8],stride:usize,slice:usize,w:usize,h:usize,left:usize,top:usize)->Result<[Vec<u8>;3], &'static str>{
    if w==0||h==0||w.checked_mul(h).filter(|&n|n<=MAX_PIXELS).is_none()||stride%2!=0||slice%2!=0||left%2!=0||top%2!=0||left.checked_add(w).filter(|&n|n<=stride).is_none()||top.checked_add(h).filter(|&n|n<=slice).is_none(){return Err("invalid planar geometry");}
    let y_size=stride.checked_mul(slice).ok_or("overflow")?;
    let c_size=y_size/4;
    let end=y_size.checked_add(c_size.checked_mul(2).ok_or("overflow")?).ok_or("overflow")?;
    if src.len()<end{return Err("short planar buffer");}
    let mut out=[Vec::new(),Vec::new(),Vec::new()];
    for (i,(base,row,x,y,pw,ph)) in [(0,stride,left,top,w,h),(y_size,stride/2,left/2,top/2,(w+1)/2,(h+1)/2),(y_size+c_size,stride/2,left/2,top/2,(w+1)/2,(h+1)/2)].into_iter().enumerate(){
        out[i].reserve(pw*ph);
        for line in 0..ph{let start=base+(y+line)*row+x;out[i].extend_from_slice(&src[start..start+pw]);}
    }
    Ok(out)
}
#[cfg(test)]
mod tests{
 use super::*;
 #[test]fn padded_crop(){let b:Vec<u8>=(0..48).collect();let p=unpack_i420(&b,8,4,4,2,2,2).unwrap();assert_eq!(p[0],vec![18,19,20,21,26,27,28,29]);assert_eq!(p[1],vec![37,38]);assert_eq!(p[2],vec![45,46]);}
 #[test]fn rejects_invalid(){assert!(unpack_i420(&[0;5],4,4,4,4,0,0).is_err());assert!(unpack_i420(&[0;24],4,4,4,4,2,0).is_err());assert!(unpack_i420(&[0;24],4,4,2,2,1,0).is_err());assert!(unpack_i420(&[],usize::MAX,4,2,2,0,0).is_err());}
}

/// Copy a cropped plane from explicit pixel/row strides, including interleaved chroma.
pub fn pack_plane(src:&[u8],row:usize,pixel:usize,x:usize,y:usize,w:usize,h:usize)->Result<Vec<u8>, &'static str>{
 let mut out=Vec::new();pack_plane_into(src,row,pixel,x,y,w,h,&mut out)?;Ok(out)
}
/// Reuse caller-owned storage after validating geometry.
pub fn pack_plane_into(src:&[u8],row:usize,pixel:usize,x:usize,y:usize,w:usize,h:usize,out:&mut Vec<u8>)->Result<(), &'static str>{
 if row==0||pixel==0||w==0||h==0||w.checked_mul(h).filter(|&n|n<=MAX_PIXELS).is_none(){return Err("invalid plane geometry");}
 let last_col=x.checked_add(w-1).and_then(|n|n.checked_mul(pixel)).ok_or("overflow")?;
 if last_col>=row{return Err("plane row overflow");}
 let last=y.checked_add(h-1).and_then(|n|n.checked_mul(row)).and_then(|n|n.checked_add(last_col)).ok_or("overflow")?;
 if last>=src.len(){return Err("short plane");}
 out.clear();out.reserve(w*h);
 for i in 0..h{let start=(y+i)*row+x*pixel;if pixel==1{out.extend_from_slice(&src[start..start+w]);}else{for k in 0..w{out.push(src[start+k*pixel]);}}}
 Ok(())
}
#[cfg(test)] mod stride_tests{use super::*;#[test]fn interleaved(){assert_eq!(pack_plane(&[1,9,2,9,0,0,3,9,4,9,0,0],6,2,0,0,2,2).unwrap(),vec![1,2,3,4]);}#[test]fn short_and_overflow(){assert!(pack_plane(&[0;4],4,2,0,0,3,1).is_err());assert!(pack_plane(&[0;4],4,1,0,1,1,1).is_err());assert!(pack_plane(&[],4,1,0,usize::MAX,1,2).is_err());}}

/// Surface mode does not expose a meaningful byte count for ordinary video frames.
pub fn surface_frame(size:i32,flags:u32,pts:i64,seek:i64)->bool{size>=0&&flags&2==0&&!(flags&4!=0&&size==0)&&pts>=seek}
#[cfg(test)]mod surface_tests{use super::*;#[test]fn surface_zero_size(){assert!(surface_frame(0,0,100,0));assert!(!surface_frame(0,4,100,0));assert!(!surface_frame(0,2,100,0));assert!(!surface_frame(0,0,99,100));assert!(surface_frame(10,4,100,0));}}

#[cfg(test)] mod reuse_tests{use super::*;#[test]fn reuse_capacity(){let mut b=Vec::with_capacity(64);let cap=b.capacity();pack_plane_into(&[1,2,3,4],2,1,0,0,2,2,&mut b).unwrap();assert_eq!(b,vec![1,2,3,4]);pack_plane_into(&[9,8],2,1,0,0,2,1,&mut b).unwrap();assert_eq!(b,vec![9,8]);assert_eq!(b.capacity(),cap);assert!(pack_plane_into(&[],2,1,0,0,2,1,&mut b).is_err());assert_eq!(b,vec![9,8]);}}

/// Only accept known linear 8-bit formats with three accessible Y/U/V planes.
/// Vendor format support remains conditional on successful NDK plane access.
pub fn supported_image_format(format:i32,count:i32,qualcomm:bool)->bool{count==3&&(format==35||(qualcomm&&format==0x7fa30c04))}
/// Flexible 4:2:0 must have byte luma and matching chroma layout.
pub fn valid_yuv_strides(rows:[i32;3],pixels:[i32;3])->bool{rows.iter().all(|&n|n>0)&&pixels[0]==1&&[1,2].contains(&pixels[1])&&pixels[1]==pixels[2]&&rows[1]==rows[2]}
#[cfg(test)]mod vendor_tests{use super::*;#[test]fn whitelist(){assert!(supported_image_format(35,3,false));assert!(supported_image_format(0x7fa30c04,3,true));assert!(!supported_image_format(0x7fa30c04,3,false));assert!(!supported_image_format(0x7fa30c06,3,true));assert!(!supported_image_format(0x7fa30c0a,3,true));assert!(!supported_image_format(35,2,true));}#[test]fn layouts(){assert!(valid_yuv_strides([1280,1280,1280],[1,2,2]));assert!(valid_yuv_strides([1280,640,640],[1,1,1]));assert!(!valid_yuv_strides([1280,1280,1280],[1,4,4]));assert!(!valid_yuv_strides([1280,640,641],[1,1,1]));}}
