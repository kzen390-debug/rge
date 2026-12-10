# ADR-004: Headless Deterministic `rge-testkit` Independent of Android UI

- **Status:** Accepted
- **Context:** AI-generated gameplay code must be verified by real simulation execution rather than syntax checks alone, and tests must run identically in CI and on Android.
- **Decision:** Build `rge-testkit` directly on `rge-core`, `rapier2d` (`enhanced-determinism`), and `rge-scripting` in headless fixed-timestep mode, with SSIM/RMSE tolerance for optional visual frame checks.
- **Consequences:** Enables fast, reproducible CI and on-device automated testing; requires maintaining strict determinism across physics and script command ordering.
