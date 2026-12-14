use jni::{JNIEnv, objects::{JClass,JString}, sys::{jstring,jintArray}};
use veyra_core::Project;
// App-private catalog has one process-lifetime owner, including across Activity recreation.
struct CatalogSession {
 path:String,
 session:veyra_core::session::ProjectSession,
 writer:veyra_core::persistence::PersistenceWorker,
}
static CATALOG_SESSION:std::sync::Mutex<Option<CatalogSession>>=std::sync::Mutex::new(None);
impl CatalogSession {
 fn submit(&self) {
  if self.session.dirty(){ self.writer.submit(self.session.snapshot()); }
 }
 fn update_status(&mut self)->std::io::Result<()> {
  veyra_core::persistence::acknowledge_save(&mut self.session,self.writer.status().persisted_revision)
 }
}
fn with_catalog<T>(path:&str,f:impl FnOnce(&mut CatalogSession)->Result<T,Box<dyn std::error::Error>>)->Result<T,Box<dyn std::error::Error>>{
 let mut slot=CATALOG_SESSION.lock().map_err(|_|std::io::Error::other("catalog session poisoned"))?;
 if slot.is_none(){
  let p=std::path::PathBuf::from(path);
  let catalog=veyra_core::persistence::recover(&p)?;
  let session=veyra_core::session::ProjectSession::new(catalog)?;
  let writer=veyra_core::persistence::PersistenceWorker::start(p)?;
  *slot=Some(CatalogSession{path:path.into(),session,writer});
 }
 let owner=slot.as_mut().ok_or("catalog unavailable")?;
 if owner.path!=path{return Err("another catalog is already open".into());}
 owner.update_status()?;
 let result=f(owner);
 // Even if response construction fails after a successful edit, queue the revision.
 owner.submit();
 result
}
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeSaveStatus(mut env:JNIEnv,_this:jni::objects::JObject,path:JString,flush:jni::sys::jboolean)->jstring{
 match std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
  let p=String::from(env.get_string(&path)?);
  // Do not open/read a catalog just because an uninitialized Activity pauses.
  let mut slot=CATALOG_SESSION.lock().map_err(|_|std::io::Error::other("catalog session poisoned"))?;
  let Some(owner)=slot.as_mut() else{return Ok(serde_json::json!({"dirty":false,"revision":0,"persisted_revision":0}));};
  if owner.path!=p{return Err("another catalog is already open".into());}
  owner.update_status()?;
  owner.submit();
  if flush!=0{owner.writer.request_flush();}
  let status=owner.writer.status();
  Ok(serde_json::json!({"dirty":owner.session.dirty(),"revision":owner.session.snapshot().revision(),"persisted_revision":status.persisted_revision,"save_error":status.last_error,"busy":status.busy}))
 })();
 let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};
 env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
 })) {
  Ok(value)=>value,
  Err(_)=>env.new_string("{\"error\":\"Catalog operation panicked; restart required\"}").map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut()),
 }
}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeFlush(mut env:JNIEnv,_this:jni::objects::JObject,path:JString)->jstring{
 match std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
  let p=String::from(env.get_string(&path)?);
  let (barrier,revision)=with_catalog(&p,|owner|Ok((owner.writer.barrier(),owner.session.snapshot().revision())))?;
  // No catalog lock during filesystem wait; subsequent edits may proceed.
  barrier.flush(revision,std::time::Duration::from_secs(5))?;
  Ok(serde_json::json!({"persisted_at_least":revision}))
 })();
 let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};
 env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
 })) {
  Ok(value)=>value,
  Err(_)=>env.new_string("{\"error\":\"Catalog operation panicked; restart required\"}").map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut()),
 }
}
#[path="../../../src/appearance.rs"] mod appearance;
use appearance::{Appearance,Theme,Accent,WORKSPACES};
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_DiagnosticsController_nativeCoreStatus(env: JNIEnv, _this:jni::objects::JObject) -> jstring {
 let project=Project::new("Android smoke test".into());
 env.new_string(if project.validate().is_ok(){"Rust core ready"}else{"Rust core validation failed"}).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}
fn parse(env:&mut JNIEnv,input:JString)->Appearance {let mut a=env.get_string(&input).ok().and_then(|s|serde_json::from_str::<Appearance>(&String::from(s)).ok()).unwrap_or_default();a.normalize();a}
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_MainActivity_nativePalette(mut env:JNIEnv,_this:jni::objects::JObject,input:JString)->jintArray{
 let a=parse(&mut env,input);let p=a.palette().map(|x|x as i32);match env.new_int_array(5){Ok(arr)=>{if env.set_int_array_region(&arr,0,&p).is_ok(){arr.into_raw()}else{std::ptr::null_mut()}},Err(_)=>std::ptr::null_mut()}
}
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_MainActivity_nativeSettings(mut env:JNIEnv,_this:jni::objects::JObject,theme:JString,accent:JString,scale:i32,compact:u8)->jstring{
 let t=env.get_string(&theme).map(String::from).unwrap_or_default();let c=env.get_string(&accent).map(String::from).unwrap_or_default();
 let mut a=Appearance{theme:match t.as_str(){"Amoled"=>Theme::Amoled,"Light"=>Theme::Light,_=>Theme::Midnight},accent:match c.as_str(){"Blue"=>Accent::Blue,"Teal"=>Accent::Teal,"Rose"=>Accent::Rose,_=>Accent::Violet},scale:scale.max(0) as u32,compact:compact!=0};a.normalize();
 env.new_string(serde_json::to_string(&a).unwrap_or_default()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_MainActivity_nativeWorkspaces(env:JNIEnv,_this:jni::objects::JObject)->jstring {env.new_string(WORKSPACES.join("|")).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeProjects(mut env:JNIEnv,_this:jni::objects::JObject,path:JString,request:JString)->jstring{
 match std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
 let p=String::from(env.get_string(&path)?);let raw=String::from(env.get_string(&request)?);
 let req:veyra_core::projects::Request=serde_json::from_str(&raw)?;
 with_catalog(&p,|owner|{
  let selected=owner.session.apply_catalog(req)?;
  let snapshot=owner.session.snapshot();
  Ok(serde_json::json!({"entries":snapshot.catalog().entries,"selected":selected}))
 })
 })();
 let response=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};
 env.new_string(response.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
 })) {
  Ok(value)=>value,
  Err(_)=>env.new_string("{\"error\":\"Catalog operation panicked; restart required\"}").map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut()),
 }
}

mod gpu;
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_DiagnosticsController_nativeGpuSmoke(env:JNIEnv,_this:jni::objects::JObject)->jstring{let result=std::panic::catch_unwind(gpu::smoke);let v=match result{Ok(Ok(v))=>v,Ok(Err(e))=>serde_json::json!({"error":e}),Err(_)=>serde_json::json!({"error":"GPU initialization or rendering panicked"})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeBackup(mut env:JNIEnv,_this:jni::objects::JObject,path:JString,mode:JString,input:JString)->jstring{
 match std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
 let p=String::from(env.get_string(&path)?);let mode=String::from(env.get_string(&mode)?);let raw=String::from(env.get_string(&input)?);
 with_catalog(&p,|owner|match mode.as_str(){
 "export"=>{let snapshot=owner.session.snapshot();let c=snapshot.catalog();Ok(serde_json::json!({"backup":c.backup_json()?,"count":c.entries.len()}))},
 "import"=>{let count=owner.session.merge_backup(&raw)?;Ok(serde_json::json!({"count":count}))},
 _=>Err("unknown backup operation".into())
 })
 })();let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
 })) {
  Ok(value)=>value,
  Err(_)=>env.new_string("{\"error\":\"Catalog operation panicked; restart required\"}").map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut()),
 }
}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_DiagnosticsController_nativeGpuRelease(_env:JNIEnv,_this:jni::objects::JObject){gpu::release();}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_DiagnosticsController_nativeGpuTrim(_env:JNIEnv,_this:jni::objects::JObject){gpu::trim();}

mod surface;
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_VulkanPreview_nativeOpen(env:JNIEnv,_this:jni::objects::JObject,window:jni::objects::JObject,w:i32,h:i32)->jstring{
 let result=std::panic::catch_unwind(std::panic::AssertUnwindSafe(||surface::open(&env,&window,w.max(0)as u32,h.max(0)as u32)));
 let message=match result{Ok(Ok(v))=>format!("OK: Vulkan {}",v),Ok(Err(e))=>e,Err(_)=>"Vulkan surface initialization panicked".into()};
 env.new_string(message).map(|v|v.into_raw()).unwrap_or(std::ptr::null_mut())
}
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_VulkanPreview_nativeFrame(_env:JNIEnv,_this:jni::objects::JObject,w:i32,h:i32)->i64{
 match std::panic::catch_unwind(||surface::frame(w.max(0)as u32,h.max(0)as u32)){Ok(Ok(v))=>v as i64,_=>-1}
}
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_VulkanPreview_nativeClose(_env:JNIEnv,_this:jni::objects::JObject){let _=std::panic::catch_unwind(surface::close);}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeMedia(mut env:JNIEnv,_this:jni::objects::JObject,path:JString,id:i64,mode:JString,input:JString)->jstring{
 match std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
 let p=String::from(env.get_string(&path)?);let mode=String::from(env.get_string(&mode)?);let raw=String::from(env.get_string(&input)?);
 let id=u64::try_from(id)?;
 with_catalog(&p,|owner|{
 let added=match mode.as_str(){"import"=>owner.session.import_media(id,serde_json::from_str(&raw)?)?,"remove"=>{owner.session.remove_media(id,&raw)?;0},_=>return Err("unknown media operation".into())};
 Ok(serde_json::json!({"added":added}))
 })
 })();let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
 })) {
  Ok(value)=>value,
  Err(_)=>env.new_string("{\"error\":\"Catalog operation panicked; restart required\"}").map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut()),
 }
}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_VulkanPreview_nativeUpload(env:JNIEnv,_this:jni::objects::JObject,w:i32,h:i32,rotation:i32,standard:i32,range:i32,y:jni::objects::JByteArray,u:jni::objects::JByteArray,v:jni::objects::JByteArray)->jstring{
 let result=std::panic::catch_unwind(std::panic::AssertUnwindSafe(||->Result<(),String>{
  if w<=0||h<=0||i64::from(w)*i64::from(h)>8_294_400{return Err("invalid frame size".into());}
  let planes=[env.convert_byte_array(&y).map_err(|e|e.to_string())?,env.convert_byte_array(&u).map_err(|e|e.to_string())?,env.convert_byte_array(&v).map_err(|e|e.to_string())?];
  surface::upload(w as u32,h as u32,rotation as u32,standard as u32,range as u32,planes)
 }));
 let message=match result{Ok(Ok(()))=>"OK".into(),Ok(Err(e))=>e,Err(_)=>"Video upload panicked".into()};env.new_string(message).map(|v|v.into_raw()).unwrap_or(std::ptr::null_mut())
}
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_VulkanPreview_nativeClear(_env:JNIEnv,_this:jni::objects::JObject){surface::clear_video();}

// Clock is scoped to the single serialized Android decode worker, not the UI thread.
thread_local! { static PLAYBACK_CLOCK: std::cell::RefCell<veyra_core::playback::PlaybackClock> = Default::default(); }
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_PlaybackSession_nativeResetClock(_env:JNIEnv,_class:jni::objects::JObject){
 PLAYBACK_CLOCK.with(|c|c.borrow_mut().reset());
}
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_PlaybackSession_nativeDelayNs(_env:JNIEnv,_class:jni::objects::JObject,pts:i64,now:i64)->i64{
 PLAYBACK_CLOCK.with(|c|c.borrow_mut().delay_ns(pts,now))
}

mod native_video;

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeTimeline(mut env:JNIEnv,_this:jni::objects::JObject,path:JString,id:i64,input:JString)->jstring{
 match std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
  let p=String::from(env.get_string(&path)?);let raw=String::from(env.get_string(&input)?);let id=u64::try_from(id)?;
  let cmd:veyra_core::timeline::Command=serde_json::from_str(&raw)?;
  with_catalog(&p,|owner|{
  owner.session.apply_timeline(id,cmd)?;
  let snapshot=owner.session.snapshot();
  let e=snapshot.catalog().entries.iter().find(|e|e.id==id&&!e.deleted).ok_or("active project not found")?;
  let (plan,preview_error)=match veyra_core::timeline::preview_plan(&e.project,&e.media){Ok(p)=>(serde_json::to_value(p)?,None),Err(e)=>(serde_json::Value::Null,Some(e))};
  let (live,live_error)=match veyra_core::timeline::live_plan(&e.project,&e.media){Ok(p)=>(serde_json::to_value(p)?,None),Err(e)=>(serde_json::Value::Null,Some(e))};
  let result=serde_json::json!({"project":e.project,"duration_frames":veyra_core::timeline::duration(&e.project)?,"can_undo":owner.session.can_undo(id),"can_redo":owner.session.can_redo(id),"preview_plan":plan,"preview_error":preview_error,"live_plan":live,"live_error":live_error});
  Ok(result)
  })
 })();let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
 })) {
  Ok(value)=>value,
  Err(_)=>env.new_string("{\"error\":\"Catalog operation panicked; restart required\"}").map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut()),
 }
}

mod compositor;
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_DiagnosticsController_nativeCompositorSmoke(env:JNIEnv,_this:jni::objects::JObject)->jstring{let result=std::panic::catch_unwind(gpu::compositor_smoke);let v=match result{Ok(Ok(v))=>v,Ok(Err(e))=>serde_json::json!({"error":e}),Err(_)=>serde_json::json!({"error":"Compositor rendering panicked"})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeLayerPlan(mut env:JNIEnv,_this:jni::objects::JObject,path:JString,id:i64,frame:i64)->jstring{
 match std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
  let path=String::from(env.get_string(&path)?);let id=u64::try_from(id)?;let frame=u64::try_from(frame)?;
  let snapshot=with_catalog(&path,|owner|Ok(owner.session.snapshot()))?;
  let e=snapshot.catalog().entries.iter().find(|e|e.id==id&&!e.deleted).ok_or("active project not found")?;
  Ok(serde_json::to_value(veyra_core::timeline::layer_plan(&e.project,&e.media,frame)?)?)
 })();
 let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
 })) {
  Ok(value)=>value,
  Err(_)=>env.new_string("{\"error\":\"Catalog operation panicked; restart required\"}").map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut()),
 }
}
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_LayerPreview_nativeComposite(mut env:JNIEnv,_this:jni::objects::JObject,w:i32,h:i32,description:JString,pixels:jni::objects::JIntArray)->jintArray{
 let result=std::panic::catch_unwind(std::panic::AssertUnwindSafe(||->Result<Vec<i32>,String>{
  if !(1..=960).contains(&w)||!(1..=960).contains(&h){return Err("invalid canvas".into());}
  let raw=String::from(env.get_string(&description).map_err(|e|e.to_string())?);
  if raw.len()>16384{return Err("layer description too large".into());}
  let layers:Vec<compositor::PixelLayer>=serde_json::from_str(&raw).map_err(|e|e.to_string())?;
  let n=env.get_array_length(&pixels).map_err(|e|e.to_string())?;
  if !(0..=8*640*640).contains(&n){return Err("pixel payload too large".into());}
  let mut values=vec![0;n as usize];env.get_int_array_region(&pixels,0,&mut values).map_err(|e|e.to_string())?;
  gpu::composite_pixels([w as u32,h as u32],&layers,&values)
 }));
 match result{
  Ok(Ok(p))=>match env.new_int_array(p.len() as i32){Ok(a)=>{if env.set_int_array_region(&a,0,&p).is_ok(){a.into_raw()}else{std::ptr::null_mut()}},Err(_)=>std::ptr::null_mut()},
  error=>{let message=match error{Ok(Err(e))=>e,_=>"GPU compositor panicked".into()};let _=env.throw_new("java/lang/IllegalStateException",message);std::ptr::null_mut()}
 }
}

mod live_layers;
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_VulkanPreview_nativeUploadComposite(mut env:JNIEnv,_this:jni::objects::JObject,w:i32,h:i32,description:JString,planes:jni::objects::JObjectArray)->jstring{
 let result=std::panic::catch_unwind(std::panic::AssertUnwindSafe(||->Result<(),String>{
  if !(1..=7680).contains(&w)||!(1..=7680).contains(&h){return Err("invalid canvas".into());}
  let raw=String::from(env.get_string(&description).map_err(|e|e.to_string())?);
  if raw.len()>8192{return Err("layer metadata too large".into());}
  let desc:Vec<live_layers::Descriptor>=serde_json::from_str(&raw).map_err(|e|e.to_string())?;
  if desc.len()>veyra_core::timeline::LIVE_LAYER_LIMIT||env.get_array_length(&planes).map_err(|e|e.to_string())?!=3*desc.len()as i32{return Err("invalid layer count".into());}
  let mut inputs=vec![];
  for (i,d) in desc.into_iter().enumerate(){
   let mut data=[Vec::new(),Vec::new(),Vec::new()];
   for (k,dst) in data.iter_mut().enumerate(){
    let obj=env.get_object_array_element(&planes,(i*3+k)as i32).map_err(|e|e.to_string())?;
    let arr=jni::objects::JByteArray::from(obj);
    if arr.is_null()||env.get_array_length(&arr).map_err(|e|e.to_string())?>2_073_600{return Err("invalid plane size".into());}
    *dst=env.convert_byte_array(&arr).map_err(|e|e.to_string())?;
    env.delete_local_ref(arr).map_err(|e|e.to_string())?;
   }
   let input=live_layers::Input{desc:d,planes:data};input.validate()?;inputs.push(input);
  }
  surface::upload_layers([w as u32,h as u32],&inputs)
 }));
 let message=match result{Ok(Ok(()))=>"OK".into(),Ok(Err(e))=>e,Err(_)=>"Live composition upload panicked".into()};
 env.new_string(message).map(|v|v.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeCompositeExportPlan(mut env:JNIEnv,_this:jni::objects::JObject,path:JString,id:i64,width:i32,height:i32,video_only:jni::sys::jboolean)->jstring{
 match std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
  let path=String::from(env.get_string(&path)?);let id=u64::try_from(id)?;
  let snapshot=with_catalog(&path,|owner|Ok(owner.session.snapshot()))?;
  let e=snapshot.catalog().entries.iter().find(|e|e.id==id&&!e.deleted).ok_or("active project not found")?;
  Ok(serde_json::to_value(veyra_core::timeline::composite_export_plan(&e.project,&e.media,u32::try_from(width)?,u32::try_from(height)?,video_only!=0)?)?)
 })();
 let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};
 env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
 })) {
  Ok(value)=>value,
  Err(_)=>env.new_string("{\"error\":\"Catalog operation panicked; restart required\"}").map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut()),
 }
}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_CompositeExport_nativeRender(mut env:JNIEnv,_this:jni::objects::JObject,cw:i32,ch:i32,w:i32,h:i32,description:JString,planes:jni::objects::JObjectArray)->jni::sys::jbyteArray{
 let result=std::panic::catch_unwind(std::panic::AssertUnwindSafe(||->Result<Vec<u8>,String>{
 if !(1..=7680).contains(&cw)||!(1..=7680).contains(&ch)||!(2..=1920).contains(&w)||!(2..=1920).contains(&h){return Err("invalid export dimensions".into());}
  let raw=String::from(env.get_string(&description).map_err(|e|e.to_string())?);
  if raw.len()>8192{return Err("layer metadata too large".into());}
  let desc:Vec<live_layers::Descriptor>=serde_json::from_str(&raw).map_err(|e|e.to_string())?;
  if desc.len()>veyra_core::timeline::LIVE_LAYER_LIMIT||env.get_array_length(&planes).map_err(|e|e.to_string())?!=3*desc.len()as i32{return Err("invalid layer count".into());}
  let mut inputs=vec![];
  for (i,d) in desc.into_iter().enumerate(){
   let mut data=[Vec::new(),Vec::new(),Vec::new()];
   for (k,dst) in data.iter_mut().enumerate(){
    let obj=env.get_object_array_element(&planes,(i*3+k)as i32).map_err(|e|e.to_string())?;
    let arr=jni::objects::JByteArray::from(obj);
    if arr.is_null()||env.get_array_length(&arr).map_err(|e|e.to_string())?>2_073_600{return Err("invalid plane size".into());}
    *dst=env.convert_byte_array(&arr).map_err(|e|e.to_string())?;
    env.delete_local_ref(arr).map_err(|e|e.to_string())?;
   }
   let input=live_layers::Input{desc:d,planes:data};input.validate()?;inputs.push(input);
  }

 gpu::export_frame([cw as u32,ch as u32],[w as u32,h as u32],&inputs)
 }));
 match result{Ok(Ok(bytes))=>env.byte_array_from_slice(&bytes).map(|a|a.into_raw()).unwrap_or(std::ptr::null_mut()),other=>{let msg=match other{Ok(Err(e))=>e,_=>"Export renderer panicked".into()};let _=env.throw_new("java/io/IOException",msg);std::ptr::null_mut()}}
}
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_CompositeExport_nativeClose(_env:JNIEnv,_this:jni::objects::JObject){gpu::export_close();}
