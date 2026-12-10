use rge_scripting::{SandboxLimits, ScriptContext, ScriptEngine, ScriptFrameState};
use std::collections::BTreeMap;

fn empty_ctx() -> ScriptContext {
    ScriptContext::new(ScriptFrameState::default())
}

#[test]
fn terminates_infinite_loop_at_operation_cap_without_hanging() {
    let mut engine = ScriptEngine::new(SandboxLimits::runtime());
    let mut scripts = BTreeMap::new();
    scripts.insert(
        "scripts/infinite.rhai".to_string(),
        r#"
            fn on_update(ctx, entity, props, dt) {
                let i = 0;
                while true {
                    i += 1;
                }
            }
        "#
        .to_string(),
    );
    engine.load_scripts(&scripts);
    engine.ensure_instance("ent_bad", "scripts/infinite.rhai", &BTreeMap::new());
    engine.call_on_update("ent_bad", "scripts/infinite.rhai", empty_ctx(), 1.0 / 60.0);

    assert!(
        !engine.diagnostics().is_empty(),
        "infinite loop must produce a sandbox diagnostic"
    );
    let msg = &engine.diagnostics()[0].message.to_ascii_lowercase();
    assert!(
        msg.contains("too many operations"),
        "expected operation-limit diagnostic, got: {msg}"
    );
}

#[test]
fn blocks_deep_recursion_stack_overflow() {
    let mut engine = ScriptEngine::new(SandboxLimits::runtime());
    let mut scripts = BTreeMap::new();
    scripts.insert(
        "scripts/recurse.rhai".to_string(),
        r#"
            fn bomb(n) { bomb(n + 1) }
            fn on_start(ctx, entity, props) {
                bomb(0);
            }
        "#
        .to_string(),
    );
    engine.load_scripts(&scripts);
    engine.ensure_instance("ent_rec", "scripts/recurse.rhai", &BTreeMap::new());
    engine.call_on_start("ent_rec", "scripts/recurse.rhai", empty_ctx());

    assert!(
        !engine.diagnostics().is_empty(),
        "deep recursion must be stopped by call-level cap"
    );
}

#[test]
fn blocks_memory_exhaustion_via_string_array_and_map_caps() {
    let cases = [
        (
            "scripts/big_str.rhai",
            r#"
                fn on_start(ctx, entity, props) {
                    let s = "aaaaaaaaaaaaaaaa";
                    for i in 0..20 { s = s + s; }
                }
            "#,
        ),
        (
            "scripts/big_arr.rhai",
            r#"
                fn on_start(ctx, entity, props) {
                    let a = [];
                    for i in 0..5000 { a.push(i); }
                }
            "#,
        ),
        (
            "scripts/big_map.rhai",
            r#"
                fn on_start(ctx, entity, props) {
                    let m = #{};
                    for i in 0..400 { m["k_" + i.to_string()] = i; }
                    let m2 = m + #{ extra: 1 };
                }
            "#,
        ),
    ];

    for (path, code) in cases {
        let mut engine = ScriptEngine::new(SandboxLimits::runtime());
        let mut scripts = BTreeMap::new();
        scripts.insert(path.to_string(), code.to_string());
        engine.load_scripts(&scripts);
        engine.ensure_instance("ent_mem", path, &BTreeMap::new());
        engine.call_on_start("ent_mem", path, empty_ctx());
        assert!(
            !engine.diagnostics().is_empty(),
            "memory exhaustion case {path} must fail sandbox limits"
        );
    }
}

#[test]
fn blocks_os_filesystem_network_and_eval_escape_attempts() {
    let escape_attempts = [
        r#"fn on_start(ctx, e, p) { eval("1 + 1"); }"#,
        r#"fn on_start(ctx, e, p) { open_file("/etc/passwd"); }"#,
        r#"fn on_start(ctx, e, p) { exec("id"); }"#,
        r#"fn on_start(ctx, e, p) { http_get("http://169.254.169.254/latest/meta-data/"); }"#,
    ];

    for (idx, code) in escape_attempts.iter().enumerate() {
        let path = format!("scripts/escape_{idx}.rhai");
        let mut engine = ScriptEngine::new(SandboxLimits::runtime());
        let mut scripts = BTreeMap::new();
        scripts.insert(path.clone(), (*code).to_string());
        engine.load_scripts(&scripts);
        engine.ensure_instance("ent_esc", &path, &BTreeMap::new());
        engine.call_on_start("ent_esc", &path, empty_ctx());
        assert!(
            !engine.diagnostics().is_empty(),
            "escape attempt #{idx} must fail in sandbox"
        );
    }
}

#[test]
fn quarantines_faulted_entity_without_blocking_healthy_entities() {
    let mut engine = ScriptEngine::new(SandboxLimits::runtime());
    let mut scripts = BTreeMap::new();
    scripts.insert(
        "scripts/malicious.rhai".to_string(),
        r#"fn on_update(ctx, e, p, dt) { while true {} }"#.to_string(),
    );
    scripts.insert(
        "scripts/healthy.rhai".to_string(),
        r#"fn on_update(ctx, e, p, dt) { ctx.log("healthy_tick"); }"#.to_string(),
    );
    engine.load_scripts(&scripts);
    engine.ensure_instance("ent_bad", "scripts/malicious.rhai", &BTreeMap::new());
    engine.ensure_instance("ent_good", "scripts/healthy.rhai", &BTreeMap::new());

    let ctx = empty_ctx();
    engine.call_on_update("ent_bad", "scripts/malicious.rhai", ctx.clone(), 1.0 / 60.0);
    // Healthy entity still executes cleanly in the same frame.
    engine.call_on_update("ent_good", "scripts/healthy.rhai", ctx.clone(), 1.0 / 60.0);

    assert_eq!(engine.diagnostics().len(), 1);
    let state = ctx.into_state();
    assert!(
        state.logs.iter().any(|l| l.contains("healthy_tick")),
        "healthy entity log must succeed even after sibling fault; logs={:?}",
        state.logs
    );
}
