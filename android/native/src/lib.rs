use jni::{JNIEnv, objects::{JClass,JString}, sys::{jstring,jintArray}};
use veyra_core::Project;
static CATALOG_LOCK:std::sync::Mutex<()>=std::sync::Mutex::new(());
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
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
 let _guard=CATALOG_LOCK.lock().unwrap_or_else(|e|e.into_inner());
 let p=String::from(env.get_string(&path)?);let raw=String::from(env.get_string(&request)?);
 let req:veyra_core::projects::Request=serde_json::from_str(&raw)?;
 let write=req.action!="list"&&req.action!="open";let path=std::path::Path::new(&p);
 let mut catalog=veyra_core::projects::Catalog::load(path)?;let selected=catalog.apply(req)?;
 if write{catalog.save(path)?;}
 Ok(serde_json::json!({"entries":catalog.entries,"selected":selected}))
 })();
 let response=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};
 env.new_string(response.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}

mod gpu;
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_DiagnosticsController_nativeGpuSmoke(env:JNIEnv,_this:jni::objects::JObject)->jstring{let result=std::panic::catch_unwind(gpu::smoke);let v=match result{Ok(Ok(v))=>v,Ok(Err(e))=>serde_json::json!({"error":e}),Err(_)=>serde_json::json!({"error":"GPU initialization or rendering panicked"})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeBackup(mut env:JNIEnv,_this:jni::objects::JObject,path:JString,mode:JString,input:JString)->jstring{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
 let _guard=CATALOG_LOCK.lock().unwrap_or_else(|e|e.into_inner());
 let p=String::from(env.get_string(&path)?);let mode=String::from(env.get_string(&mode)?);let raw=String::from(env.get_string(&input)?);
 let path=std::path::Path::new(&p);let mut c=veyra_core::projects::Catalog::load(path)?;
 match mode.as_str(){"export"=>Ok(serde_json::json!({"backup":c.backup_json()?,"count":c.entries.len()})),"import"=>{let count=c.merge_backup(&raw)?;c.save(path)?;Ok(serde_json::json!({"count":count}))},_=>Err("unknown backup operation".into())}
 })();let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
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
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
  let _guard=CATALOG_LOCK.lock().unwrap_or_else(|e|e.into_inner());
 let p=String::from(env.get_string(&path)?);let mode=String::from(env.get_string(&mode)?);let raw=String::from(env.get_string(&input)?);
  let path=std::path::Path::new(&p);let mut c=veyra_core::projects::Catalog::load(path)?;
  let id=u64::try_from(id)?;
  let added=match mode.as_str(){"import"=>c.import_media(id,serde_json::from_str(&raw)?)?,"remove"=>{c.remove_media(id,&raw)?;0},_=>return Err("unknown media operation".into())};
  c.save(path)?;Ok(serde_json::json!({"added":added}))
 })();let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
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

// One active timeline history; saved edits survive process restart, history is session-local.
static TIMELINE_HISTORY:std::sync::Mutex<Option<(String,u64,veyra_core::timeline::TimelineHistory)>>=std::sync::Mutex::new(None);
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeTimeline(mut env:JNIEnv,_this:jni::objects::JObject,path:JString,id:i64,input:JString)->jstring{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
  let _guard=CATALOG_LOCK.lock().unwrap_or_else(|e|e.into_inner());
  let p=String::from(env.get_string(&path)?);let raw=String::from(env.get_string(&input)?);let id=u64::try_from(id)?;
  let cmd:veyra_core::timeline::Command=serde_json::from_str(&raw)?;let write=!matches!(&cmd,veyra_core::timeline::Command::List);
  let path=std::path::Path::new(&p);let mut c=veyra_core::projects::Catalog::load(path)?;
  let mut slot=TIMELINE_HISTORY.lock().unwrap_or_else(|e|e.into_inner());
  let mut history=slot.as_ref().filter(|(key,project,_)|key==&p&&*project==id).map(|(_,_,h)|h.clone()).unwrap_or_default();
  let e=c.entries.iter_mut().find(|e|e.id==id&&!e.deleted).ok_or("active project not found")?;
  history.apply(&mut e.project,&e.media,cmd)?;
  let (plan,preview_error)=match veyra_core::timeline::preview_plan(&e.project,&e.media){Ok(p)=>(serde_json::to_value(p)?,None),Err(e)=>(serde_json::Value::Null,Some(e))};
  let (live,live_error)=match veyra_core::timeline::live_plan(&e.project,&e.media){Ok(p)=>(serde_json::to_value(p)?,None),Err(e)=>(serde_json::Value::Null,Some(e))};
  let result=serde_json::json!({"project":e.project,"duration_frames":veyra_core::timeline::duration(&e.project)?,"can_undo":history.can_undo(),"can_redo":history.can_redo(),"preview_plan":plan,"preview_error":preview_error,"live_plan":live,"live_error":live_error});
  if write{c.save(path)?;}
  *slot=Some((p,id,history));Ok(result)
 })();let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}

mod compositor;
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_DiagnosticsController_nativeCompositorSmoke(env:JNIEnv,_this:jni::objects::JObject)->jstring{let result=std::panic::catch_unwind(gpu::compositor_smoke);let v=match result{Ok(Ok(v))=>v,Ok(Err(e))=>serde_json::json!({"error":e}),Err(_)=>serde_json::json!({"error":"Compositor rendering panicked"})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())}

#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_ProjectStore_nativeLayerPlan(mut env:JNIEnv,_this:jni::objects::JObject,path:JString,id:i64,frame:i64)->jstring{
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
  let _guard=CATALOG_LOCK.lock().unwrap_or_else(|e|e.into_inner());
  let path=String::from(env.get_string(&path)?);let id=u64::try_from(id)?;let frame=u64::try_from(frame)?;
  let c=veyra_core::projects::Catalog::load(std::path::Path::new(&path))?;
  let e=c.entries.iter().find(|e|e.id==id&&!e.deleted).ok_or("active project not found")?;
  Ok(serde_json::to_value(veyra_core::timeline::layer_plan(&e.project,&e.media,frame)?)?)
 })();
 let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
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
 let run=(||->Result<serde_json::Value,Box<dyn std::error::Error>>{
  let _guard=CATALOG_LOCK.lock().unwrap_or_else(|e|e.into_inner());
  let path=String::from(env.get_string(&path)?);let id=u64::try_from(id)?;
  let c=veyra_core::projects::Catalog::load(std::path::Path::new(&path))?;
  let e=c.entries.iter().find(|e|e.id==id&&!e.deleted).ok_or("active project not found")?;
  Ok(serde_json::to_value(veyra_core::timeline::composite_export_plan(&e.project,&e.media,u32::try_from(width)?,u32::try_from(height)?,video_only!=0)?)?)
 })();
 let v=match run{Ok(v)=>v,Err(e)=>serde_json::json!({"error":e.to_string()})};
 env.new_string(v.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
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
