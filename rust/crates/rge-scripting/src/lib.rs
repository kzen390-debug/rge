//! `rge-scripting`: Sandboxed Rhai scripting engine enforcing strict resource limits
//! and providing deterministic lifecycle hooks for RGE entities.

pub mod context;

pub use context::{
    ColliderSnapshot, EntitySnapshot, InputSnapshot, ScriptCommand, ScriptContext, ScriptFrameState,
};

use rhai::{Array, Dynamic, Engine, Map, Scope, AST};
use serde::Serialize;
use std::collections::{BTreeMap, BTreeSet};
use thiserror::Error;

/// Resource limits enforced on every Rhai script execution (matching `docs/SCRIPTING_API.md`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SandboxLimits {
    pub max_operations: u64,
    pub max_call_levels: usize,
    pub max_expr_depth: usize,
    pub max_function_expr_depth: usize,
    pub max_string_size: usize,
    pub max_array_size: usize,
    pub max_map_size: usize,
}

impl SandboxLimits {
    /// Strict runtime limits for live Android gameplay.
    pub const fn runtime() -> Self {
        Self {
            max_operations: 25_000,
            max_call_levels: 32,
            max_expr_depth: 32,
            max_function_expr_depth: 16,
            max_string_size: 65_536,
            max_array_size: 1_024,
            max_map_size: 256,
        }
    }

    /// Expanded operation budget for deterministic headless test suites.
    pub const fn headless_test() -> Self {
        Self {
            max_operations: 100_000,
            ..Self::runtime()
        }
    }
}

impl Default for SandboxLimits {
    fn default() -> Self {
        Self::runtime()
    }
}

/// Structured script compilation or runtime diagnostic (never panics the engine).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Error)]
#[error("[{script_path}::{hook}] {message}")]
pub struct ScriptDiagnostic {
    pub entity_id: String,
    pub script_path: String,
    pub hook: String,
    pub line: Option<usize>,
    pub message: String,
}

/// Compiled script artifact cached by path.
struct CompiledScript {
    ast: AST,
    /// Set of `(function_name, arity)` signatures defined in this script.
    defined_hooks: BTreeSet<(String, usize)>,
}

/// Persistent per-(entity, script) execution state.
struct ScriptInstance {
    scope: Scope<'static>,
    props: Map,
    faulted: bool,
}

/// Sandboxed Rhai runtime managing compiled scripts and per-entity lifecycle hooks.
pub struct ScriptEngine {
    engine: Engine,
    limits: SandboxLimits,
    scripts: BTreeMap<String, CompiledScript>,
    instances: BTreeMap<(String, String), ScriptInstance>,
    diagnostics: Vec<ScriptDiagnostic>,
}

impl std::fmt::Debug for ScriptEngine {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ScriptEngine")
            .field("limits", &self.limits)
            .field("compiled_scripts", &self.scripts.len())
            .field("instances", &self.instances.len())
            .field("diagnostics", &self.diagnostics.len())
            .finish()
    }
}

impl ScriptEngine {
    pub fn new(limits: SandboxLimits) -> Self {
        let mut engine = Engine::new();
        engine.set_max_operations(limits.max_operations);
        engine.set_max_call_levels(limits.max_call_levels);
        engine.set_max_expr_depths(limits.max_expr_depth, limits.max_function_expr_depth);
        engine.set_max_string_size(limits.max_string_size);
        engine.set_max_array_size(limits.max_array_size);
        engine.set_max_map_size(limits.max_map_size);
        // Explicitly disable dynamic `eval` in the Rhai sandbox.
        engine.disable_symbol("eval");

        // Suppress direct stdout/stderr writes from scripts; scripts use `ctx.log(...)`.
        engine.on_print(|_| {});
        engine.on_debug(|_, _, _| {});

        ScriptContext::register_api(&mut engine);

        Self {
            engine,
            limits,
            scripts: BTreeMap::new(),
            instances: BTreeMap::new(),
            diagnostics: Vec::new(),
        }
    }

    pub fn limits(&self) -> SandboxLimits {
        self.limits
    }

    pub fn compiled_script_count(&self) -> usize {
        self.scripts.len()
    }

    pub fn diagnostics(&self) -> &[ScriptDiagnostic] {
        &self.diagnostics
    }

    pub fn clear_diagnostics(&mut self) {
        self.diagnostics.clear();
    }

    /// Validates Rhai syntax against the sandbox engine without mutating state.
    pub fn validate_source(&self, script_path: &str, source: &str) -> Result<(), ScriptDiagnostic> {
        self.engine
            .compile(source)
            .map(|_| ())
            .map_err(|err| ScriptDiagnostic {
                entity_id: String::new(),
                script_path: script_path.to_string(),
                hook: "compile".to_string(),
                line: err.position().line(),
                message: err.to_string(),
            })
    }

    /// Compiles and caches all scripts from a `.rge` project map (`path -> source`).
    pub fn load_scripts(&mut self, sources: &BTreeMap<String, String>) {
        self.scripts.clear();
        self.instances.clear();
        for (path, src) in sources {
            match self.engine.compile(src) {
                Ok(ast) => {
                    let defined_hooks: BTreeSet<(String, usize)> = ast
                        .iter_functions()
                        .map(|f| (f.name.to_string(), f.params.len()))
                        .collect();
                    self.scripts
                        .insert(path.clone(), CompiledScript { ast, defined_hooks });
                }
                Err(err) => {
                    self.diagnostics.push(ScriptDiagnostic {
                        entity_id: String::new(),
                        script_path: path.clone(),
                        hook: "compile".to_string(),
                        line: err.position().line(),
                        message: err.to_string(),
                    });
                }
            }
        }
    }

    /// Ensures a per-(entity, script) instance exists with its JSON properties converted to a Rhai `Map`.
    pub fn ensure_instance(
        &mut self,
        entity_id: &str,
        script_path: &str,
        properties: &BTreeMap<String, serde_json::Value>,
    ) {
        let key = (entity_id.to_string(), script_path.to_string());
        if self.instances.contains_key(&key) {
            return;
        }
        let mut props = Map::new();
        for (k, v) in properties {
            props.insert(k.clone().into(), json_to_dynamic(v));
        }

        let mut scope = Scope::new();
        // Run top-level statements once so module-level `let` variables are initialized.
        if let Some(compiled) = self.scripts.get(script_path) {
            if let Err(err) = self.engine.run_ast_with_scope(&mut scope, &compiled.ast) {
                self.diagnostics.push(ScriptDiagnostic {
                    entity_id: entity_id.to_string(),
                    script_path: script_path.to_string(),
                    hook: "init".to_string(),
                    line: err.position().line(),
                    message: err.to_string(),
                });
                self.instances.insert(
                    key,
                    ScriptInstance {
                        scope,
                        props,
                        faulted: true,
                    },
                );
                return;
            }
        }

        self.instances.insert(
            key,
            ScriptInstance {
                scope,
                props,
                faulted: false,
            },
        );
    }

    fn has_hook(&self, script_path: &str, hook: &str, arity: usize) -> bool {
        self.scripts
            .get(script_path)
            .is_some_and(|s| s.defined_hooks.contains(&(hook.to_string(), arity)))
    }

    pub fn call_on_start(&mut self, entity_id: &str, script_path: &str, ctx: ScriptContext) {
        if self.has_hook(script_path, "on_start", 3) {
            self.invoke_hook(entity_id, script_path, "on_start", 3, |props| {
                (ctx, entity_id.to_string(), props)
            });
        } else if self.has_hook(script_path, "on_start", 0) {
            self.invoke_hook(entity_id, script_path, "on_start", 0, |_| ());
        }
    }

    pub fn call_on_update(
        &mut self,
        entity_id: &str,
        script_path: &str,
        ctx: ScriptContext,
        dt: f32,
    ) {
        if self.has_hook(script_path, "on_update", 4) {
            self.invoke_hook(entity_id, script_path, "on_update", 4, |props| {
                (ctx, entity_id.to_string(), props, dt as f64)
            });
        } else if self.has_hook(script_path, "on_update", 1) {
            self.invoke_hook(entity_id, script_path, "on_update", 1, |_| (dt as f64,));
        }
    }

    pub fn call_on_fixed_update(
        &mut self,
        entity_id: &str,
        script_path: &str,
        ctx: ScriptContext,
        fixed_dt: f32,
    ) {
        if self.has_hook(script_path, "on_fixed_update", 4) {
            self.invoke_hook(entity_id, script_path, "on_fixed_update", 4, |props| {
                (ctx, entity_id.to_string(), props, fixed_dt as f64)
            });
        } else if self.has_hook(script_path, "on_fixed_update", 1) {
            self.invoke_hook(entity_id, script_path, "on_fixed_update", 1, |_| {
                (fixed_dt as f64,)
            });
        }
    }

    pub fn call_collision_hook(
        &mut self,
        hook: &str,
        entity_id: &str,
        script_path: &str,
        ctx: ScriptContext,
        other_id: &str,
        other_tags: &[String],
    ) {
        if !self.has_hook(script_path, hook, 5) {
            return;
        }
        let tags_arr: Array = other_tags.iter().cloned().map(Dynamic::from).collect();
        self.invoke_hook(entity_id, script_path, hook, 5, |props| {
            (
                ctx,
                entity_id.to_string(),
                props,
                other_id.to_string(),
                tags_arr,
            )
        });
    }

    pub fn call_on_destroy(&mut self, entity_id: &str, script_path: &str, ctx: ScriptContext) {
        if self.has_hook(script_path, "on_destroy", 3) {
            self.invoke_hook(entity_id, script_path, "on_destroy", 3, |props| {
                (ctx, entity_id.to_string(), props)
            });
        } else if self.has_hook(script_path, "on_destroy", 0) {
            self.invoke_hook(entity_id, script_path, "on_destroy", 0, |_| ());
        }
    }

    fn invoke_hook<Args, F>(
        &mut self,
        entity_id: &str,
        script_path: &str,
        hook: &str,
        arity: usize,
        build_args: F,
    ) where
        Args: rhai::FuncArgs,
        F: FnOnce(Map) -> Args,
    {
        let Some(compiled) = self.scripts.get(script_path) else {
            return;
        };
        if !compiled.defined_hooks.contains(&(hook.to_string(), arity)) {
            return;
        }
        let key = (entity_id.to_string(), script_path.to_string());
        let Some(instance) = self.instances.get_mut(&key) else {
            return;
        };
        if instance.faulted {
            return;
        }

        let args = build_args(instance.props.clone());
        match self
            .engine
            .call_fn::<Dynamic>(&mut instance.scope, &compiled.ast, hook, args)
        {
            Ok(ret) => {
                // If a hook returns an updated props Map, persist it for subsequent ticks.
                if let Some(updated_map) = ret.try_cast::<Map>() {
                    instance.props = updated_map;
                }
            }
            Err(err) => {
                instance.faulted = true;
                self.diagnostics.push(ScriptDiagnostic {
                    entity_id: entity_id.to_string(),
                    script_path: script_path.to_string(),
                    hook: hook.to_string(),
                    line: err.position().line(),
                    message: err.to_string(),
                });
            }
        }
    }
}

fn json_to_dynamic(val: &serde_json::Value) -> Dynamic {
    match val {
        serde_json::Value::Null => Dynamic::UNIT,
        serde_json::Value::Bool(b) => Dynamic::from(*b),
        serde_json::Value::Number(n) => {
            if let Some(i) = n.as_i64() {
                Dynamic::from(i)
            } else if let Some(f) = n.as_f64() {
                Dynamic::from(f)
            } else {
                Dynamic::UNIT
            }
        }
        serde_json::Value::String(s) => Dynamic::from(s.clone()),
        serde_json::Value::Array(arr) => {
            let items: Array = arr.iter().map(json_to_dynamic).collect();
            Dynamic::from(items)
        }
        serde_json::Value::Object(obj) => {
            let mut m = Map::new();
            for (k, v) in obj {
                m.insert(k.clone().into(), json_to_dynamic(v));
            }
            Dynamic::from(m)
        }
    }
}
