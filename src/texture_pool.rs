//! Bounded idle LRU pool with exclusive, synchronous resource use.
//! Accounting estimates payload bytes; it does not measure driver heap allocations.
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub struct TextureKey {pub width:u32,pub height:u32,pub bytes_per_pixel:u32,pub format:u32,pub usage:u32}
impl TextureKey {
 pub fn bytes(self)->Result<u64,&'static str>{if self.width==0||self.height==0||self.bytes_per_pixel==0{return Err("empty texture");}u64::from(self.width).checked_mul(u64::from(self.height)).and_then(|v|v.checked_mul(u64::from(self.bytes_per_pixel))).ok_or("texture size overflow")}
}
#[derive(Clone,Copy,Debug,Default,PartialEq,Eq)]
pub struct Stats {pub hits:u64,pub misses:u64,pub evictions:u64,pub bytes:u64,pub peak:u64,pub count:usize,pub budget:u64}
pub struct Pool<T>{idle:Vec<(TextureKey,u64,T)>,stats:Stats}
impl<T> Pool<T>{
 pub fn new(budget:u64)->Self{Self{idle:vec![],stats:Stats{budget,..Stats::default()}}}
 pub fn stats(&self)->Stats{self.stats}
 fn evict_one(&mut self){if !self.idle.is_empty(){let (_,bytes,_)=self.idle.remove(0);self.stats.bytes-=bytes;self.stats.count-=1;self.stats.evictions+=1;}}
 pub fn trim(&mut self){while !self.idle.is_empty(){self.evict_one();}}
 /// Exclusive lease. Caller must complete all resource use before returning from the closure.
 /// Failed work drops the resource rather than caching it.
 pub fn with_resource<R>(&mut self,key:TextureKey,create:impl FnOnce()->Result<T,String>,work:impl FnOnce(&T)->Result<R,String>)->Result<R,String>{
  let bytes=key.bytes().map_err(str::to_owned)?;
  if bytes>self.stats.budget{return Err("texture exceeds pool budget".into());}
  let resource=if let Some(i)=self.idle.iter().position(|(k,_,_)|*k==key){self.stats.hits+=1;self.idle.remove(i).2}else{
   self.stats.misses+=1;
   while self.stats.bytes>self.stats.budget-bytes{self.evict_one();}
   let resource=create()?;self.stats.bytes+=bytes;self.stats.count+=1;self.stats.peak=self.stats.peak.max(self.stats.bytes);resource
  };
  let result=work(&resource);
  if result.is_ok(){self.idle.push((key,bytes,resource));}else{self.stats.bytes-=bytes;self.stats.count-=1;}
  result
 }
}
