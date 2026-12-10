//! `rge-android`: Native JNI entrypoints bridging Android `SurfaceView` / Jetpack Compose
//! to `rge-core` and `rge-renderer` (`wgpu` Vulkan primary, GLES3 fallback).

use jni::objects::{JByteArray, JClass, JObject, JString};
use jni::sys::{jboolean, jfloat, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use rge_core::WorldState;
use rge_format::{ArchiveLimits, RgeArchive};
use rge_renderer::{RendererBackend, WgpuRenderer};
use std::io::Cursor;
use std::sync::Mutex;

#[cfg(target_os = "android")]
mod android_window {
    use core::ffi::c_void;
    use core::ptr::NonNull;
    use jni::sys::jobject;
    use raw_window_handle::{
        AndroidDisplayHandle, AndroidNdkWindowHandle, RawDisplayHandle, RawWindowHandle,
    };

    #[link(name = "android")]
    extern "C" {
        fn ANativeWindow_fromSurface(env: *mut c_void, surface: jobject) -> *mut c_void;
        fn ANativeWindow_release(window: *mut c_void);
    }

    pub struct NativeWindowGuard {
        ptr: NonNull<c_void>,
    }

    // Safety: Access is strictly synchronized under EngineHandle's Mutex.
    unsafe impl Send for NativeWindowGuard {}

    impl NativeWindowGuard {
        /// Acquires a reference-counted `ANativeWindow*` from a Java `android.view.Surface`.
        ///
        /// # Safety
        /// `env_raw` and `surface` must be valid JNI pointers for the current call frame.
        pub unsafe fn from_surface(env_raw: *mut c_void, surface: jobject) -> Option<Self> {
            let raw = ANativeWindow_fromSurface(env_raw, surface);
            NonNull::new(raw).map(|ptr| Self { ptr })
        }

        pub fn raw_handles(&self) -> (RawDisplayHandle, RawWindowHandle) {
            let display = RawDisplayHandle::Android(AndroidDisplayHandle::new());
            let window = RawWindowHandle::AndroidNdk(AndroidNdkWindowHandle::new(self.ptr));
            (display, window)
        }
    }

    impl Drop for NativeWindowGuard {
        fn drop(&mut self) {
            unsafe {
                ANativeWindow_release(self.ptr.as_ptr());
            }
        }
    }
}

/// Thread-safe native engine state owned across the JNI boundary.
pub struct EngineRuntime {
    world: Option<WorldState>,
    renderer: Option<WgpuRenderer>,
    #[cfg(target_os = "android")]
    native_window: Option<android_window::NativeWindowGuard>,
}

impl EngineRuntime {
    pub fn new() -> Self {
        Self {
            world: None,
            renderer: None,
            #[cfg(target_os = "android")]
            native_window: None,
        }
    }

    pub fn load_project_bytes(&mut self, bytes: &[u8]) -> Result<String, String> {
        let len = bytes.len() as u64;
        let project =
            RgeArchive::read_and_validate(Cursor::new(bytes), len, &ArchiveLimits::default())
                .map_err(|e| e.to_string())?;
        let name = project.project.name.clone();
        let world = WorldState::from_project(project).map_err(|e| e.to_string())?;
        self.world = Some(world);
        Ok(name)
    }

    pub fn tick_and_render(&mut self, dt_secs: f32) -> bool {
        let Some(world) = &mut self.world else {
            return false;
        };
        world.step(dt_secs);
        if let Some(renderer) = &mut self.renderer {
            renderer.render_world(world).is_ok()
        } else {
            true
        }
    }

    pub fn pan_camera(&mut self, dx_px: f32, dy_px: f32) {
        if let Some(world) = &mut self.world {
            world.camera.pan_screen(dx_px, dy_px);
        }
    }

    pub fn zoom_camera(&mut self, factor: f32) {
        if let Some(world) = &mut self.world {
            world.camera.zoom_by(factor);
        }
    }

    pub fn reset_camera(&mut self) {
        if let Some(world) = &mut self.world {
            world.reset_camera();
        }
    }

    pub fn set_physics_debug(&mut self, enabled: bool) {
        if let Some(world) = &mut self.world {
            world.show_physics_debug = enabled;
        }
    }

    pub fn set_input_action(&mut self, action: &str, pressed: bool) {
        if let Some(world) = &mut self.world {
            world.input.set_action_pressed(action, pressed);
        }
    }

    pub fn set_pointer_screen(&mut self, screen_x: f32, screen_y: f32) {
        if let Some(world) = &mut self.world {
            let world_pos = world.camera.screen_to_world([screen_x, screen_y]);
            world.input.set_pointer_world_pos(world_pos);
        }
    }

    pub fn script_logs_json(&self) -> String {
        match &self.world {
            Some(world) => serde_json::json!({
                "logs": world.script_logs,
                "errors": world.script_diagnostics(),
            })
            .to_string(),
            None => "{\"logs\":[],\"errors\":[]}".to_string(),
        }
    }

    pub fn backend_name(&self) -> &'static str {
        self.renderer
            .as_ref()
            .map(|r| r.backend().as_str())
            .unwrap_or_else(|| RendererBackend::Headless.as_str())
    }

    pub fn stats_json(&self) -> String {
        match &self.world {
            Some(world) => serde_json::to_string(&world.stats(self.backend_name()))
                .unwrap_or_else(|_| "{}".to_string()),
            None => format!(
                "{{\"backend\":\"{}\",\"loaded\":false}}",
                self.backend_name()
            ),
        }
    }

    /// Synchronous surface teardown barrier: drops `wgpu::Surface` BEFORE releasing `ANativeWindow`.
    pub fn on_surface_destroyed(&mut self) {
        if let Some(renderer) = &mut self.renderer {
            renderer.detach_surface();
        }
        #[cfg(target_os = "android")]
        {
            self.native_window = None;
        }
    }

    pub fn on_surface_changed(&mut self, width: u32, height: u32) {
        if let Some(world) = &mut self.world {
            world.camera.set_viewport_size(width, height);
        }
        if let Some(renderer) = &mut self.renderer {
            renderer.resize(width, height);
        }
    }
}

impl Default for EngineRuntime {
    fn default() -> Self {
        Self::new()
    }
}

struct EngineHandle {
    runtime: Mutex<EngineRuntime>,
}

fn with_handle<F, R>(handle: jlong, default: R, f: F) -> R
where
    F: FnOnce(&mut EngineRuntime) -> R,
{
    if handle == 0 {
        return default;
    }
    let ptr = handle as *const EngineHandle;
    // Safety: `handle` was created by `Box::into_raw` in `nativeCreateEngine`.
    let engine = unsafe { &*ptr };
    match engine.runtime.lock() {
        Ok(mut guard) => f(&mut guard),
        Err(_) => default,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeCreateEngine(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jlong {
    let boxed = Box::new(EngineHandle {
        runtime: Mutex::new(EngineRuntime::new()),
    });
    Box::into_raw(boxed) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeDestroyEngine(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    // Safety: Reclaims ownership of the pointer created by `nativeCreateEngine`.
    let boxed = unsafe { Box::from_raw(handle as *mut EngineHandle) };
    if let Ok(mut rt) = boxed.runtime.lock() {
        rt.on_surface_destroyed();
    };
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeLoadProjectBytes(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    rge_bytes: JByteArray<'_>,
) -> jstring {
    let payload = match env.convert_byte_array(rge_bytes) {
        Ok(bytes) => bytes,
        Err(err) => {
            let msg = format!("{{\"ok\":false,\"error\":\"{err}\"}}");
            return env
                .new_string(msg)
                .map(|s| s.into_raw())
                .unwrap_or(std::ptr::null_mut());
        }
    };

    let json = with_handle(
        handle,
        "{\"ok\":false,\"error\":\"invalid engine handle\"}".to_string(),
        |rt| match rt.load_project_bytes(&payload) {
            Ok(name) => serde_json::json!({ "ok": true, "project_name": name }).to_string(),
            Err(err) => serde_json::json!({ "ok": false, "error": err }).to_string(),
        },
    );

    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeOnSurfaceCreated(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    surface: JObject<'_>,
    width: jint,
    height: jint,
) -> jboolean {
    let w = width.max(1) as u32;
    let h = height.max(1) as u32;

    #[cfg(target_os = "android")]
    {
        let ok = with_handle(handle, false, |rt| {
            rt.on_surface_destroyed();
            let guard = unsafe {
                android_window::NativeWindowGuard::from_surface(
                    env.get_raw().cast(),
                    surface.as_raw(),
                )
            };
            let Some(window_guard) = guard else {
                return false;
            };
            let (display_h, window_h) = window_guard.raw_handles();

            if let Some(world) = &mut rt.world {
                world.camera.set_viewport_size(w, h);
            }

            let attached = if let Some(renderer) = &mut rt.renderer {
                unsafe { renderer.reattach_surface(display_h, window_h, w, h) }.is_ok()
            } else {
                match unsafe { WgpuRenderer::new_with_raw_window(display_h, window_h, w, h) } {
                    Ok(renderer) => {
                        rt.renderer = Some(renderer);
                        true
                    }
                    Err(_) => false,
                }
            };

            if attached {
                rt.native_window = Some(window_guard);
            }
            attached
        });
        if ok {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }

    #[cfg(not(target_os = "android"))]
    {
        let _ = (env, surface);
        with_handle(handle, (), |rt| rt.on_surface_changed(w, h));
        JNI_TRUE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeOnSurfaceChanged(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    width: jint,
    height: jint,
) {
    let w = width.max(1) as u32;
    let h = height.max(1) as u32;
    with_handle(handle, (), |rt| rt.on_surface_changed(w, h));
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeOnSurfaceDestroyed(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    with_handle(handle, (), |rt| rt.on_surface_destroyed());
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeTickAndRender(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    dt_seconds: jfloat,
) -> jboolean {
    let ok = with_handle(handle, false, |rt| rt.tick_and_render(dt_seconds));
    if ok {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativePanCamera(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    dx_px: jfloat,
    dy_px: jfloat,
) {
    with_handle(handle, (), |rt| rt.pan_camera(dx_px, dy_px));
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeZoomCamera(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    factor: jfloat,
) {
    with_handle(handle, (), |rt| rt.zoom_camera(factor));
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeResetCamera(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    with_handle(handle, (), |rt| rt.reset_camera());
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeSetPhysicsDebug(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    enabled: jboolean,
) {
    with_handle(handle, (), |rt| rt.set_physics_debug(enabled != JNI_FALSE));
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeSetInputAction(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    action: JString<'_>,
    pressed: jboolean,
) {
    let Ok(action_str) = env.get_string(&action) else {
        return;
    };
    let name: String = action_str.into();
    with_handle(handle, (), |rt| {
        rt.set_input_action(&name, pressed != JNI_FALSE);
    });
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeSetPointerScreen(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    screen_x: jfloat,
    screen_y: jfloat,
) {
    with_handle(handle, (), |rt| rt.set_pointer_screen(screen_x, screen_y));
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeGetScriptLogsJson(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jstring {
    let json = with_handle(handle, "{\"logs\":[],\"errors\":[]}".to_string(), |rt| {
        rt.script_logs_json()
    });
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeGetStatsJson(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jstring {
    let json = with_handle(handle, "{}".to_string(), |rt| rt.stats_json());
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    #[test]
    fn engine_runtime_loads_ticks_inputs_and_tears_down_cleanly() {
        let fixture = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("../../../fixtures/valid/minimal.rge")
            .canonicalize()
            .unwrap();
        let bytes = std::fs::read(fixture).unwrap();

        let mut rt = EngineRuntime::new();
        let name = rt.load_project_bytes(&bytes).expect("minimal.rge loads");
        assert_eq!(name, "Starter Platformer");

        rt.set_physics_debug(true);
        rt.set_input_action("jump", true);
        rt.set_pointer_screen(640.0, 360.0);
        assert!(rt.tick_and_render(0.0167));
        rt.set_input_action("jump", false);
        rt.pan_camera(20.0, -10.0);
        rt.zoom_camera(1.5);
        rt.on_surface_changed(1920, 1080);

        let stats: serde_json::Value = serde_json::from_str(&rt.stats_json()).unwrap();
        assert_eq!(stats["project_name"], "Starter Platformer");
        assert_eq!(stats["active_sprite_count"], 1);
        assert_eq!(stats["physics_body_count"], 1);
        assert_eq!(stats["script_count"], 1);
        assert_eq!(stats["script_error_count"], 0);
        assert_eq!(stats["show_physics_debug"], true);
        assert_eq!(stats["backend"], "Headless");

        let logs: serde_json::Value = serde_json::from_str(&rt.script_logs_json()).unwrap();
        assert_eq!(logs["errors"].as_array().unwrap().len(), 0);

        rt.on_surface_destroyed();
    }
}
