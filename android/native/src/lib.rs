use jni::{JNIEnv, objects::JClass, sys::jstring};
use veyra_core::Project;
#[no_mangle]
pub extern "system" fn Java_studio_veyra_app_MainActivity_nativeCoreStatus(env: JNIEnv, _class: JClass) -> jstring {
    let project = Project::new("Android smoke test".into());
    let status = if project.validate().is_ok() { "Rust core ready" } else { "Rust core validation failed" };
    env.new_string(status).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}
