pub mod bench;
pub mod runner;
pub mod visual;

pub use bench::{
    build_stress_project, run_project_benchmark, run_stress_benchmark, BenchConfig, BenchReport,
};
pub use runner::{
    run_project_suite, run_test, AssertionOutcome, RunStatus, TestCaseReport, TestRunConfig,
    TestSuiteReport,
};
pub use visual::{
    compare_png_bytes, compare_rgba, generate_diff_heatmap_png, generate_diff_heatmap_rgba,
    VisualDiffMetrics, VisualDiffResult, VisualDiffThreshold,
};

use thiserror::Error;

/// Errors returned by `rge-testkit` execution or perceptual visual diffing.
#[derive(Debug, Error)]
pub enum TestKitError {
    #[error("format error: {0}")]
    Format(#[from] rge_format::FormatError),
    #[error("core error: {0}")]
    Core(#[from] rge_core::CoreError),
    #[error("renderer error: {0}")]
    Renderer(#[from] rge_renderer::RendererError),
    #[error("image dimension mismatch: baseline is {baseline_w}x{baseline_h}, actual is {actual_w}x{actual_h}")]
    DimensionMismatch {
        baseline_w: u32,
        baseline_h: u32,
        actual_w: u32,
        actual_h: u32,
    },
    #[error(
        "invalid RGBA buffer length: expected {expected} bytes for {width}x{height}, got {actual}"
    )]
    InvalidBufferLength {
        width: u32,
        height: u32,
        expected: usize,
        actual: usize,
    },
}
