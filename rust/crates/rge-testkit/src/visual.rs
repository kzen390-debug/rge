use crate::TestKitError;
use rge_renderer::{decode_png_rgba, encode_png_rgba};
use serde::{Deserialize, Serialize};

/// Perceptual and pixel-level similarity metrics between two RGBA8 frames.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct VisualDiffMetrics {
    pub width: u32,
    pub height: u32,
    /// Root mean squared error across RGB channels in `[0.0, 255.0]`.
    pub rmse: f64,
    /// Peak signal-to-noise ratio in decibels (`99.0` for identical frames).
    pub psnr: f64,
    /// Mean 8x8 windowed luminance Structural Similarity Index in `[-1.0, 1.0]` (`1.0` = identical).
    pub ssim: f64,
    /// Maximum single-channel absolute difference in `0..=255`.
    pub max_channel_diff: u8,
    /// Fraction of pixels where any RGBA channel differs (`0.0..=1.0`).
    pub changed_pixel_ratio: f64,
}

/// Pass/fail thresholds for perceptual visual regression checks.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct VisualDiffThreshold {
    pub min_ssim: f64,
    pub max_rmse: f64,
}

impl Default for VisualDiffThreshold {
    fn default() -> Self {
        Self {
            min_ssim: 0.98,
            max_rmse: 4.0,
        }
    }
}

/// Result of evaluating perceptual metrics against a `VisualDiffThreshold`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct VisualDiffResult {
    pub passed: bool,
    pub metrics: VisualDiffMetrics,
    pub threshold: VisualDiffThreshold,
}

impl VisualDiffThreshold {
    pub fn evaluate(&self, metrics: VisualDiffMetrics) -> VisualDiffResult {
        let passed = metrics.ssim >= self.min_ssim && metrics.rmse <= self.max_rmse;
        VisualDiffResult {
            passed,
            metrics,
            threshold: *self,
        }
    }
}

/// Computes RMSE, PSNR, windowed luminance SSIM, max channel diff, and changed pixel ratio
/// between two RGBA8 framebuffers of identical dimensions.
pub fn compare_rgba(
    width: u32,
    height: u32,
    baseline_rgba: &[u8],
    actual_rgba: &[u8],
) -> Result<VisualDiffMetrics, TestKitError> {
    let pixel_count = (width as usize).saturating_mul(height as usize);
    let expected = pixel_count.saturating_mul(4);
    if baseline_rgba.len() != expected {
        return Err(TestKitError::InvalidBufferLength {
            width,
            height,
            expected,
            actual: baseline_rgba.len(),
        });
    }
    if actual_rgba.len() != expected {
        return Err(TestKitError::InvalidBufferLength {
            width,
            height,
            expected,
            actual: actual_rgba.len(),
        });
    }
    if pixel_count == 0 {
        return Ok(VisualDiffMetrics {
            width,
            height,
            rmse: 0.0,
            psnr: 99.0,
            ssim: 1.0,
            max_channel_diff: 0,
            changed_pixel_ratio: 0.0,
        });
    }

    let mut sq_err_sum = 0.0_f64;
    let mut max_channel_diff = 0u8;
    let mut changed_pixels = 0usize;

    let mut luma_a = Vec::with_capacity(pixel_count);
    let mut luma_b = Vec::with_capacity(pixel_count);

    for (pa, pb) in baseline_rgba
        .chunks_exact(4)
        .zip(actual_rgba.chunks_exact(4))
    {
        let dr = pa[0].abs_diff(pb[0]);
        let dg = pa[1].abs_diff(pb[1]);
        let db = pa[2].abs_diff(pb[2]);
        let da = pa[3].abs_diff(pb[3]);

        let local_max = dr.max(dg).max(db).max(da);
        if local_max > 0 {
            changed_pixels += 1;
            if local_max > max_channel_diff {
                max_channel_diff = local_max;
            }
        }

        sq_err_sum += (dr as f64).powi(2) + (dg as f64).powi(2) + (db as f64).powi(2);

        // Rec. 601 luminance in [0, 255].
        luma_a.push(0.299 * pa[0] as f64 + 0.587 * pa[1] as f64 + 0.114 * pa[2] as f64);
        luma_b.push(0.299 * pb[0] as f64 + 0.587 * pb[1] as f64 + 0.114 * pb[2] as f64);
    }

    let mse = sq_err_sum / (pixel_count as f64 * 3.0);
    let rmse = mse.sqrt();
    let psnr = if mse <= 1e-12 {
        99.0
    } else {
        (10.0 * ((255.0_f64 * 255.0_f64) / mse).log10()).min(99.0)
    };
    let ssim = compute_windowed_ssim(width as usize, height as usize, &luma_a, &luma_b);
    let changed_pixel_ratio = changed_pixels as f64 / pixel_count as f64;

    Ok(VisualDiffMetrics {
        width,
        height,
        rmse,
        psnr,
        ssim,
        max_channel_diff,
        changed_pixel_ratio,
    })
}

/// Decodes two PNG buffers and computes perceptual visual diff metrics.
pub fn compare_png_bytes(
    baseline_png: &[u8],
    actual_png: &[u8],
) -> Result<VisualDiffMetrics, TestKitError> {
    let (bw, bh, brgba) = decode_png_rgba(baseline_png)?;
    let (aw, ah, argba) = decode_png_rgba(actual_png)?;
    if bw != aw || bh != ah {
        return Err(TestKitError::DimensionMismatch {
            baseline_w: bw,
            baseline_h: bh,
            actual_w: aw,
            actual_h: ah,
        });
    }
    compare_rgba(bw, bh, &brgba, &argba)
}

/// Generates an RGBA8 visual diff heatmap: unchanged pixels are rendered as dimmed grayscale,
/// while differing pixels are highlighted in magenta/red proportional to channel delta.
pub fn generate_diff_heatmap_rgba(
    width: u32,
    height: u32,
    baseline_rgba: &[u8],
    actual_rgba: &[u8],
) -> Result<Vec<u8>, TestKitError> {
    let expected = (width as usize)
        .saturating_mul(height as usize)
        .saturating_mul(4);
    if baseline_rgba.len() != expected {
        return Err(TestKitError::InvalidBufferLength {
            width,
            height,
            expected,
            actual: baseline_rgba.len(),
        });
    }
    if actual_rgba.len() != expected {
        return Err(TestKitError::InvalidBufferLength {
            width,
            height,
            expected,
            actual: actual_rgba.len(),
        });
    }

    let mut out = Vec::with_capacity(expected);
    for (pa, pb) in baseline_rgba
        .chunks_exact(4)
        .zip(actual_rgba.chunks_exact(4))
    {
        let diff = pa[0]
            .abs_diff(pb[0])
            .max(pa[1].abs_diff(pb[1]))
            .max(pa[2].abs_diff(pb[2]))
            .max(pa[3].abs_diff(pb[3]));

        if diff == 0 {
            let gray = ((0.299 * pa[0] as f32 + 0.587 * pa[1] as f32 + 0.114 * pa[2] as f32) * 0.35)
                .round() as u8;
            out.extend_from_slice(&[gray, gray, gray, 255]);
        } else {
            // Boost small differences so subtle regressions remain visible to reviewers.
            let intensity = diff.saturating_mul(4).max(96);
            out.extend_from_slice(&[255, 255u8.saturating_sub(intensity), 180, 255]);
        }
    }
    Ok(out)
}

/// Decodes two PNGs and encodes a visual diff heatmap PNG.
pub fn generate_diff_heatmap_png(
    baseline_png: &[u8],
    actual_png: &[u8],
) -> Result<Vec<u8>, TestKitError> {
    let (bw, bh, brgba) = decode_png_rgba(baseline_png)?;
    let (aw, ah, argba) = decode_png_rgba(actual_png)?;
    if bw != aw || bh != ah {
        return Err(TestKitError::DimensionMismatch {
            baseline_w: bw,
            baseline_h: bh,
            actual_w: aw,
            actual_h: ah,
        });
    }
    let heatmap = generate_diff_heatmap_rgba(bw, bh, &brgba, &argba)?;
    Ok(encode_png_rgba(bw, bh, &heatmap)?)
}

fn compute_windowed_ssim(width: usize, height: usize, luma_a: &[f64], luma_b: &[f64]) -> f64 {
    const WIN: usize = 8;
    // Standard SSIM stability constants for 8-bit luminance [0, 255].
    const C1: f64 = (0.01 * 255.0) * (0.01 * 255.0);
    const C2: f64 = (0.03 * 255.0) * (0.03 * 255.0);

    let mut ssim_sum = 0.0_f64;
    let mut blocks = 0usize;

    let mut y = 0usize;
    while y < height {
        let bh = (height - y).min(WIN);
        let mut x = 0usize;
        while x < width {
            let bw = (width - x).min(WIN);
            let n = (bw * bh) as f64;

            let mut sum_a = 0.0_f64;
            let mut sum_b = 0.0_f64;
            for dy in 0..bh {
                let row = (y + dy) * width + x;
                for dx in 0..bw {
                    sum_a += luma_a[row + dx];
                    sum_b += luma_b[row + dx];
                }
            }
            let mean_a = sum_a / n;
            let mean_b = sum_b / n;

            let mut var_a = 0.0_f64;
            let mut var_b = 0.0_f64;
            let mut cov_ab = 0.0_f64;
            for dy in 0..bh {
                let row = (y + dy) * width + x;
                for dx in 0..bw {
                    let da = luma_a[row + dx] - mean_a;
                    let db = luma_b[row + dx] - mean_b;
                    var_a += da * da;
                    var_b += db * db;
                    cov_ab += da * db;
                }
            }
            var_a /= n;
            var_b /= n;
            cov_ab /= n;

            let num = (2.0 * mean_a * mean_b + C1) * (2.0 * cov_ab + C2);
            let den = (mean_a * mean_a + mean_b * mean_b + C1) * (var_a + var_b + C2);
            ssim_sum += if den.abs() < 1e-12 { 1.0 } else { num / den };
            blocks += 1;

            x += WIN;
        }
        y += WIN;
    }

    if blocks == 0 {
        1.0
    } else {
        (ssim_sum / blocks as f64).clamp(-1.0, 1.0)
    }
}
