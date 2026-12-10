# RGE Performance Targets

**Baseline Device:** Mid-range ARM64 Android phone (6 GB RAM, Android 10+ / API 29+, verified on physical Android 15 / API 35 hardware).

| Metric | Target | Measurement |
| :--- | :--- | :--- |
| Frame Time (60 FPS Gameplay) | P95 <= 16.6 ms, P99 <= 20.0 ms (200 sprites, 100 physics bodies) | `FrameMetricsAggregator` + Rust stage timers |
| Render CPU Submission | <= 6.0 ms/frame | `rge-renderer` counters |
| Physics Fixed Step (60 Hz) | <= 3.0 ms/step | `rapier2d` step benchmark |
| Rhai Script Execution | <= 2.5 ms/frame | `rge-scripting` per-tick timer |
| Project Load Time (10 MB `.rge`) | <= 500 ms | On-device load benchmark |
| Total App Memory (PSS) | <= 200 MB | `dumpsys meminfo` |
| Release APK Size (`arm64-v8a`) | <= 25 MB | CI release artifact check |
| Edit Mode Idle CPU/GPU | < 2% (dirty-flag on-demand redraw) | Perfetto trace |
