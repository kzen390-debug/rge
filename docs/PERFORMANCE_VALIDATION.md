# RGE v1.0.0 Performance Validation Report & Device Protocol

This report tracks verification against `docs/PERFORMANCE_TARGETS.md` for both automated headless CI benchmarks and physical Android 15 (API 35) arm64-v8a hardware validation.

## 1. Automated Headless Release Benchmark (`rge-cli bench`)

Command:
```bash
cargo run --manifest-path rust/Cargo.toml -p rge-cli --release -- bench --sprites 200 --bodies 100 --ticks 300 --strict
```

| Metric | Target (`docs/PERFORMANCE_TARGETS.md`) | Measured (`release` profile) | Status |
| :--- | :--- | :--- | :--- |
| Stress Scene Load (`201` sprites, `100` physics bodies, `16` Rhai scripts) | `<= 500.0 ms` | `1.43 ms` | **PASS** |
| Simulation Tick Mean (60 Hz fixed step) | `<= 16.6 ms` | `1.262 ms` | **PASS** |
| Simulation Tick P50 | `<= 16.6 ms` | `1.265 ms` | **PASS** |
| Simulation Tick P95 | `<= 16.6 ms` | `1.630 ms` | **PASS** |
| Simulation Tick P99 | `<= 20.0 ms` | `1.712 ms` | **PASS** |
| Simulation Tick Max | `<= 20.0 ms` | `1.951 ms` | **PASS** |
| Cross-Run Determinism (`debug` vs `release` state hash) | Identical SHA-256 | `1628a11d8cfe...` | **PASS** |

## 2. CI Artifact & Binary Gates

- **16 KB ELF Page Alignment (`Android 15+`):** Verified in CI via `readelf -l android/core-bridge/src/main/jniLibs/arm64-v8a/librge_android.so` requiring `LOAD` segment alignment `0x4000`.
- **Release APK Size Budget (`<= 25 MB`):** Enforced automatically in `.github/workflows/release.yml` with R8 minification (`isMinifyEnabled = true`), resource shrinking (`isShrinkResources = true`), and `arm64-v8a` ABI filtering.
- **Starter Games Verification:** All 3 bundled starter archives (`platformer_starter.rge`, `topdown_arena.rge`, `physics_sandbox.rge`) pass `rge-cli validate` and `rge-cli test` on every CI and release run.

## 3. Real-Device Android 15 (API 35) Verification Checklist

Run the following checks on a physical mid-range ARM64 Android device after installing `rge-v1.0.0-arm64-v8a.apk`:

1. **Install & Launch (16 KB Page-Size Verification):**
   ```bash
   adb install -r rge-v1.0.0-arm64-v8a.apk
   adb shell am start -n com.rge.app/.MainActivity
   ```
   Confirm the top HUD reports `Vulkan` (or `GLES` fallback) at 60 FPS with zero JNI or page-alignment errors in `adb logcat -d | grep -iE "rge|linker|16kb"`.
2. **Memory Budget (`<= 200 MB` PSS):**
   ```bash
   adb shell dumpsys meminfo com.rge.app | grep -E "TOTAL PSS|Native Heap|Graphics"
   ```
3. **Frame Timing (`P95 <= 16.6 ms`, `P99 <= 20.0 ms`):**
   ```bash
   adb shell dumpsys gfxinfo com.rge.app reset
   # Play Skybound Runner / Neon Arena / Stack & Smash for 60 seconds
   adb shell dumpsys gfxinfo com.rge.app | grep -E "95th percentile|99th percentile|Janky frames"
   ```
4. **Offline Mode & AI Policy Verification:**
   - Enable Airplane Mode, switch between all 3 starter games in the project menu, edit an entity, press Play/Stop, and export `.rge` via SAF — confirm zero network errors.
   - Re-enable network, open **RGE AI Studio**, and verify paid models remain blocked (`FreeModelPolicy`) and staged diffs require explicit 1-tap approval.
5. **Crash Recovery Verification:**
   - Force-stop the app (`adb shell am force-stop com.rge.app`) after an edit and relaunch; confirm the autosave recovery banner appears and authored changes are intact.
