//! `rge-android`: Native JNI entrypoints bridging Android `SurfaceView` / Jetpack Compose
//! to `rge-core`, `rge-core::editor`, and `rge-renderer` (`wgpu` Vulkan primary, GLES3 fallback).

use jni::objects::{JByteArray, JClass, JObject, JString};
use jni::sys::{jboolean, jbyteArray, jfloat, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use rge_core::{EditorSession, EntityPatch, WorldState};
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
    editor: EditorSession,
    renderer: Option<WgpuRenderer>,
    #[cfg(target_os = "android")]
    native_window: Option<android_window::NativeWindowGuard>,
}

impl EngineRuntime {
    pub fn new() -> Self {
        Self {
            world: None,
            editor: EditorSession::new(),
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
        let mut world = WorldState::from_project(project).map_err(|e| e.to_string())?;
        self.editor.reset_for_loaded_project(&mut world);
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

    pub fn set_play_mode(&mut self, playing: bool) -> bool {
        let Some(world) = &mut self.world else {
            return false;
        };
        if playing {
            self.editor.enter_play_mode(world)
        } else {
            self.editor.exit_play_mode(world)
        }
    }

    pub fn pick_entity_at_screen(&mut self, screen_x: f32, screen_y: f32) -> String {
        let Some(world) = &mut self.world else {
            return String::new();
        };
        self.editor
            .pick_entity_at_screen(world, screen_x, screen_y)
            .unwrap_or_default()
    }

    pub fn select_entity(&mut self, entity_id: &str) {
        if let Some(world) = &mut self.world {
            let target = if entity_id.is_empty() {
                None
            } else {
                Some(entity_id.to_string())
            };
            self.editor.select_entity(world, target);
        }
    }

    pub fn drag_selected_entity(&mut self, dx_px: f32, dy_px: f32) -> bool {
        let Some(world) = &mut self.world else {
            return false;
        };
        self.editor.drag_selected_screen(world, dx_px, dy_px)
    }

    pub fn commit_entity_drag(&mut self) {
        self.editor.commit_drag();
    }

    pub fn set_grid_snap(&mut self, grid_px: f32) {
        if grid_px.is_finite() && grid_px >= 0.0 {
            self.editor.grid_snap_px = grid_px;
        }
    }

    pub fn create_entity(
        &mut self,
        name: &str,
        world_x: f32,
        world_y: f32,
        sprite_asset: &str,
    ) -> String {
        let Some(world) = &mut self.world else {
            return String::new();
        };
        let asset_opt = if sprite_asset.is_empty() {
            None
        } else {
            Some(sprite_asset)
        };
        self.editor
            .create_entity(world, name, [world_x, world_y], asset_opt)
            .unwrap_or_default()
    }

    pub fn duplicate_entity(&mut self, entity_id: &str) -> String {
        let Some(world) = &mut self.world else {
            return String::new();
        };
        self.editor
            .duplicate_entity(world, entity_id)
            .unwrap_or_default()
    }

    pub fn delete_entity(&mut self, entity_id: &str) -> bool {
        let Some(world) = &mut self.world else {
            return false;
        };
        self.editor.delete_entity(world, entity_id)
    }

    pub fn update_entity_json(&mut self, entity_id: &str, patch_json: &str) -> Result<(), String> {
        let Some(world) = &mut self.world else {
            return Err("no project loaded".to_string());
        };
        let patch: EntityPatch =
            serde_json::from_str(patch_json).map_err(|e| format!("invalid patch JSON: {e}"))?;
        self.editor.update_entity(world, entity_id, patch)
    }

    pub fn undo(&mut self) -> bool {
        let Some(world) = &mut self.world else {
            return false;
        };
        self.editor.undo(world)
    }

    pub fn redo(&mut self) -> bool {
        let Some(world) = &mut self.world else {
            return false;
        };
        self.editor.redo(world)
    }

    pub fn editor_state_json(&self) -> String {
        match &self.world {
            Some(world) => self.editor.state_summary_json(world),
            None => "{}".to_string(),
        }
    }

    pub fn entity_detail_json(&self, entity_id: &str) -> String {
        match &self.world {
            Some(world) => self.editor.entity_detail_json(world, entity_id),
            None => "null".to_string(),
        }
    }

    pub fn project_assets_json(&self) -> String {
        match &self.world {
            Some(world) => self.editor.assets_summary_json(world),
            None => "{\"assets\":[],\"scripts\":[],\"scenes\":[]}".to_string(),
        }
    }

    pub fn import_asset_bytes(&mut self, path: &str, bytes: Vec<u8>) -> Result<String, String> {
        let Some(world) = &mut self.world else {
            return Err("no project loaded".to_string());
        };
        self.editor.import_asset_bytes(world, path, bytes)
    }

    pub fn remove_asset(&mut self, path: &str) -> Result<(), String> {
        let Some(world) = &mut self.world else {
            return Err("no project loaded".to_string());
        };
        self.editor.remove_asset(world, path)
    }

    pub fn asset_bytes(&self, path: &str) -> Option<Vec<u8>> {
        let world = self.world.as_ref()?;
        self.editor.asset_bytes(world, path).map(|b| b.to_vec())
    }

    pub fn update_script_source(
        &mut self,
        path: &str,
        source: String,
    ) -> Result<Vec<String>, String> {
        let Some(world) = &mut self.world else {
            return Err("no project loaded".to_string());
        };
        self.editor.update_script_source(world, path, source)
    }

    pub fn export_project_bytes(&mut self) -> Result<Vec<u8>, String> {
        let Some(world) = &mut self.world else {
            return Err("no project loaded".to_string());
        };
        self.editor.export_project_bytes(world)
    }

    /// Runs all (or filtered) deterministic `.rgetest.json` tests in the loaded project via `rge-testkit`
    /// without mutating the active editor/gameplay `WorldState`.
    pub fn run_project_tests_json(&self, filter: &str) -> String {
        let Some(world) = self.world.as_ref() else {
            return r#"{"status":"error","total":0,"passed":0,"failed":0,"errored":1,"duration_ms":0,"results":[],"error":"no project loaded"}"#.to_string();
        };
        let filter_opt = if filter.is_empty() {
            None
        } else {
            Some(filter)
        };
        let report = rge_testkit::run_project_suite(
            &world.project,
            filter_opt,
            &rge_testkit::TestRunConfig::default(),
        );
        serde_json::to_string(&report).unwrap_or_else(|_| "{}".to_string())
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
    let Ok(mut guard) = engine.runtime.lock() else {
        return default;
    };
    // Never allow a Rust panic to unwind across the `extern "system"` JNI FFI boundary (UB).
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| f(&mut guard))).unwrap_or(default)
}

fn to_jstring(env: &JNIEnv<'_>, text: String) -> jstring {
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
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
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // Safety: Reclaims ownership of the pointer created by `nativeCreateEngine`.
        let boxed = unsafe { Box::from_raw(handle as *mut EngineHandle) };
        if let Ok(mut rt) = boxed.runtime.lock() {
            rt.on_surface_destroyed();
        };
    }));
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
            return to_jstring(
                &env,
                serde_json::json!({ "ok": false, "error": err.to_string() }).to_string(),
            );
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

    to_jstring(&env, json)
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
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeSetPlayMode(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    playing: jboolean,
) -> jboolean {
    let ok = with_handle(handle, false, |rt| rt.set_play_mode(playing != JNI_FALSE));
    if ok {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativePickEntityAtScreen(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    screen_x: jfloat,
    screen_y: jfloat,
) -> jstring {
    let picked = with_handle(handle, String::new(), |rt| {
        rt.pick_entity_at_screen(screen_x, screen_y)
    });
    to_jstring(&env, picked)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeSelectEntity(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    entity_id: JString<'_>,
) {
    let id: String = env
        .get_string(&entity_id)
        .map(Into::into)
        .unwrap_or_default();
    with_handle(handle, (), |rt| rt.select_entity(&id));
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeDragSelectedEntity(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    dx_px: jfloat,
    dy_px: jfloat,
) -> jboolean {
    let moved = with_handle(handle, false, |rt| rt.drag_selected_entity(dx_px, dy_px));
    if moved {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeCommitEntityDrag(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    with_handle(handle, (), |rt| rt.commit_entity_drag());
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeSetGridSnap(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    grid_px: jfloat,
) {
    with_handle(handle, (), |rt| rt.set_grid_snap(grid_px));
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeCreateEntity(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    name: JString<'_>,
    world_x: jfloat,
    world_y: jfloat,
    sprite_asset: JString<'_>,
) -> jstring {
    let entity_name: String = env.get_string(&name).map(Into::into).unwrap_or_default();
    let asset_path: String = env
        .get_string(&sprite_asset)
        .map(Into::into)
        .unwrap_or_default();
    let created = with_handle(handle, String::new(), |rt| {
        rt.create_entity(&entity_name, world_x, world_y, &asset_path)
    });
    to_jstring(&env, created)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeDuplicateEntity(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    entity_id: JString<'_>,
) -> jstring {
    let id: String = env
        .get_string(&entity_id)
        .map(Into::into)
        .unwrap_or_default();
    let created = with_handle(handle, String::new(), |rt| rt.duplicate_entity(&id));
    to_jstring(&env, created)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeDeleteEntity(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    entity_id: JString<'_>,
) -> jboolean {
    let id: String = env
        .get_string(&entity_id)
        .map(Into::into)
        .unwrap_or_default();
    let ok = with_handle(handle, false, |rt| rt.delete_entity(&id));
    if ok {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeUpdateEntityJson(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    entity_id: JString<'_>,
    patch_json: JString<'_>,
) -> jstring {
    let id: String = env
        .get_string(&entity_id)
        .map(Into::into)
        .unwrap_or_default();
    let patch: String = env
        .get_string(&patch_json)
        .map(Into::into)
        .unwrap_or_default();
    let resp = with_handle(
        handle,
        "{\"ok\":false,\"error\":\"invalid handle\"}".to_string(),
        |rt| match rt.update_entity_json(&id, &patch) {
            Ok(()) => "{\"ok\":true}".to_string(),
            Err(err) => serde_json::json!({ "ok": false, "error": err }).to_string(),
        },
    );
    to_jstring(&env, resp)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeUndo(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jboolean {
    if with_handle(handle, false, |rt| rt.undo()) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeRedo(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jboolean {
    if with_handle(handle, false, |rt| rt.redo()) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeGetEditorStateJson(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jstring {
    let json = with_handle(handle, "{}".to_string(), |rt| rt.editor_state_json());
    to_jstring(&env, json)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeGetEntityDetailJson(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    entity_id: JString<'_>,
) -> jstring {
    let id: String = env
        .get_string(&entity_id)
        .map(Into::into)
        .unwrap_or_default();
    let json = with_handle(handle, "null".to_string(), |rt| rt.entity_detail_json(&id));
    to_jstring(&env, json)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeGetProjectAssetsJson(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jstring {
    let json = with_handle(
        handle,
        "{\"assets\":[],\"scripts\":[],\"scenes\":[]}".to_string(),
        |rt| rt.project_assets_json(),
    );
    to_jstring(&env, json)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeImportAssetBytes(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    path: JString<'_>,
    bytes: JByteArray<'_>,
) -> jstring {
    let asset_path: String = env.get_string(&path).map(Into::into).unwrap_or_default();
    let payload = match env.convert_byte_array(bytes) {
        Ok(b) => b,
        Err(err) => {
            return to_jstring(
                &env,
                serde_json::json!({ "ok": false, "error": err.to_string() }).to_string(),
            );
        }
    };
    let resp = with_handle(
        handle,
        "{\"ok\":false,\"error\":\"invalid handle\"}".to_string(),
        |rt| match rt.import_asset_bytes(&asset_path, payload) {
            Ok(saved_path) => serde_json::json!({ "ok": true, "path": saved_path }).to_string(),
            Err(err) => serde_json::json!({ "ok": false, "error": err }).to_string(),
        },
    );
    to_jstring(&env, resp)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeRemoveAsset(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    path: JString<'_>,
) -> jstring {
    let asset_path: String = env.get_string(&path).map(Into::into).unwrap_or_default();
    let resp = with_handle(
        handle,
        "{\"ok\":false,\"error\":\"invalid handle\"}".to_string(),
        |rt| match rt.remove_asset(&asset_path) {
            Ok(()) => serde_json::json!({ "ok": true, "path": asset_path }).to_string(),
            Err(err) => serde_json::json!({ "ok": false, "error": err }).to_string(),
        },
    );
    to_jstring(&env, resp)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeGetAssetBytes(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    path: JString<'_>,
) -> jbyteArray {
    let asset_path: String = env.get_string(&path).map(Into::into).unwrap_or_default();
    let bytes = with_handle(handle, None, |rt| rt.asset_bytes(&asset_path));
    match bytes {
        Some(data) => env
            .byte_array_from_slice(&data)
            .map(|arr| arr.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeUpdateScriptSource(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    path: JString<'_>,
    source: JString<'_>,
) -> jstring {
    let script_path: String = env.get_string(&path).map(Into::into).unwrap_or_default();
    let script_src: String = env.get_string(&source).map(Into::into).unwrap_or_default();
    let resp = with_handle(
        handle,
        "{\"ok\":false,\"error\":\"invalid handle\"}".to_string(),
        |rt| match rt.update_script_source(&script_path, script_src) {
            Ok(errors) => {
                serde_json::json!({ "ok": errors.is_empty(), "errors": errors }).to_string()
            }
            Err(err) => serde_json::json!({ "ok": false, "error": err }).to_string(),
        },
    );
    to_jstring(&env, resp)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeExportProjectBytes(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jbyteArray {
    let bytes = with_handle(handle, Err("invalid handle".to_string()), |rt| {
        rt.export_project_bytes()
    });
    match bytes {
        Ok(data) => env
            .byte_array_from_slice(&data)
            .map(|arr| arr.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        Err(_) => std::ptr::null_mut(),
    }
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
    to_jstring(&env, json)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeRunProjectTestsJson(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    filter: JString<'_>,
) -> jstring {
    let filter_str: String = env
        .get_string(&filter)
        .map(|s| s.into())
        .unwrap_or_default();
    let fallback = r#"{"status":"error","total":0,"passed":0,"failed":0,"errored":1,"duration_ms":0,"results":[]}"#.to_string();
    let json = with_handle(handle, fallback, |rt| {
        rt.run_project_tests_json(&filter_str)
    });
    to_jstring(&env, json)
}

#[no_mangle]
pub extern "system" fn Java_com_rge_bridge_RgeNativeBridge_nativeGetStatsJson(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) -> jstring {
    let json = with_handle(handle, "{}".to_string(), |rt| rt.stats_json());
    to_jstring(&env, json)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    #[test]
    fn engine_runtime_loads_edits_plays_exports_and_tears_down_cleanly() {
        let fixture = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("../../../fixtures/valid/minimal.rge")
            .canonicalize()
            .unwrap();
        let bytes = std::fs::read(fixture).unwrap();

        let mut rt = EngineRuntime::new();
        let name = rt.load_project_bytes(&bytes).expect("minimal.rge loads");
        assert_eq!(name, "Starter Platformer");

        // Starts in Edit mode with first entity selected.
        let state: serde_json::Value = serde_json::from_str(&rt.editor_state_json()).unwrap();
        assert_eq!(state["play_mode"], false);
        assert_eq!(state["selected_entity_id"], "ent_player");

        // Create and update an entity, then undo/redo.
        let new_id = rt.create_entity("Gem", 200.0, 150.0, "");
        assert!(!new_id.is_empty());
        rt.update_entity_json(&new_id, r#"{"rotation_deg":30.0,"name":"Gold Gem"}"#)
            .expect("patch should apply");
        let detail: serde_json::Value =
            serde_json::from_str(&rt.entity_detail_json(&new_id)).unwrap();
        assert_eq!(detail["name"], "Gold Gem");
        assert!(rt.undo());
        assert!(rt.redo());

        // Enter Play mode, tick physics + scripts, then Stop to restore authored state.
        assert!(rt.set_play_mode(true));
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
        assert_eq!(stats["physics_body_count"], 1);
        assert_eq!(stats["script_count"], 1);
        assert_eq!(stats["script_error_count"], 0);
        assert_eq!(stats["show_physics_debug"], true);
        assert_eq!(stats["backend"], "Headless");

        let logs: serde_json::Value = serde_json::from_str(&rt.script_logs_json()).unwrap();
        assert_eq!(logs["errors"].as_array().unwrap().len(), 0);

        // Export project bytes while stopping Play mode and verify round-trip reload.
        assert!(rt.set_play_mode(false));
        let exported = rt.export_project_bytes().expect("export bytes");
        let mut rt2 = EngineRuntime::new();
        assert_eq!(
            rt2.load_project_bytes(&exported).unwrap(),
            "Starter Platformer"
        );

        // Import, read bytes, and remove an asset cleanly.
        let sample_png = vec![137u8, 80, 78, 71, 13, 10, 26, 10];
        let saved = rt
            .import_asset_bytes("assets/sprites/test_badge.png", sample_png.clone())
            .expect("import should succeed");
        assert_eq!(saved, "assets/sprites/test_badge.png");
        assert_eq!(
            rt.asset_bytes("assets/sprites/test_badge.png"),
            Some(sample_png)
        );
        rt.remove_asset("assets/sprites/test_badge.png")
            .expect("remove should succeed");
        assert!(rt.asset_bytes("assets/sprites/test_badge.png").is_none());

        // Run embedded deterministic tests via rge-testkit JNI path without mutating world state.
        let test_report: serde_json::Value =
            serde_json::from_str(&rt.run_project_tests_json("")).unwrap();
        assert_eq!(test_report["total"], 1);
        assert_eq!(test_report["results"][0]["test_id"], "smoke_jump");

        rt.on_surface_destroyed();
    }

    #[test]
    fn jni_handle_catches_panic_without_unwinding_and_rejects_null_handle() {
        // Null handle returns default without dereferencing.
        assert_eq!(with_handle(0, -1, |_| 42), -1);

        let boxed = Box::new(EngineHandle {
            runtime: Mutex::new(EngineRuntime::new()),
        });
        let handle = Box::into_raw(boxed) as jlong;

        // Panic inside callback must be caught at the JNI boundary and return the fallback value.
        let result = with_handle(handle, "safe_fallback".to_string(), |_| {
            panic!("simulated unexpected native panic");
        });
        assert_eq!(result, "safe_fallback");

        // Clean up handle safely even after a poisoned mutex.
        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let reclaimed = unsafe { Box::from_raw(handle as *mut EngineHandle) };
            drop(reclaimed);
        }));
    }
}
