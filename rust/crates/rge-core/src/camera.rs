use rge_format::model::CameraBounds;

/// 2D orthographic viewport camera in `y_up_right_handed` world coordinates.
#[derive(Debug, Clone, PartialEq)]
pub struct ViewportCamera {
    pub position: [f32; 2],
    pub zoom: f32,
    pub viewport_size: [u32; 2],
    pub bounds: Option<CameraBounds>,
}

impl ViewportCamera {
    pub const MIN_ZOOM: f32 = 0.1;
    pub const MAX_ZOOM: f32 = 20.0;

    pub fn new(position: [f32; 2], zoom: f32, viewport_size: [u32; 2]) -> Self {
        Self {
            position,
            zoom: zoom.clamp(Self::MIN_ZOOM, Self::MAX_ZOOM),
            viewport_size: [viewport_size[0].max(1), viewport_size[1].max(1)],
            bounds: None,
        }
    }

    pub fn set_viewport_size(&mut self, width: u32, height: u32) {
        self.viewport_size = [width.max(1), height.max(1)];
    }

    /// Pans the camera by a delta in screen pixels (dragging right moves the world right, so camera shifts left).
    pub fn pan_screen(&mut self, dx_px: f32, dy_px: f32) {
        if !dx_px.is_finite() || !dy_px.is_finite() {
            return;
        }
        self.position[0] -= dx_px / self.zoom;
        // Screen Y points down; world Y points up.
        self.position[1] += dy_px / self.zoom;
        self.clamp_to_bounds();
    }

    /// Multiplies camera zoom by `factor`, clamped to `[MIN_ZOOM, MAX_ZOOM]`.
    pub fn zoom_by(&mut self, factor: f32) {
        if !factor.is_finite() || factor <= 0.0 {
            return;
        }
        self.zoom = (self.zoom * factor).clamp(Self::MIN_ZOOM, Self::MAX_ZOOM);
    }

    pub fn clamp_to_bounds(&mut self) {
        if let Some(b) = &self.bounds {
            self.position[0] = self.position[0].clamp(b.min[0], b.max[0]);
            self.position[1] = self.position[1].clamp(b.min[1], b.max[1]);
        }
    }

    /// Converts screen pixel coordinates (origin top-left) to world coordinates (`y_up_right_handed`).
    pub fn screen_to_world(&self, screen: [f32; 2]) -> [f32; 2] {
        let half_w = self.viewport_size[0] as f32 * 0.5;
        let half_h = self.viewport_size[1] as f32 * 0.5;
        let wx = self.position[0] + (screen[0] - half_w) / self.zoom;
        let wy = self.position[1] + (half_h - screen[1]) / self.zoom;
        [wx, wy]
    }

    /// Converts world coordinates (`y_up_right_handed`) to screen pixels (origin top-left).
    pub fn world_to_screen(&self, world: [f32; 2]) -> [f32; 2] {
        let half_w = self.viewport_size[0] as f32 * 0.5;
        let half_h = self.viewport_size[1] as f32 * 0.5;
        let sx = half_w + (world[0] - self.position[0]) * self.zoom;
        let sy = half_h - (world[1] - self.position[1]) * self.zoom;
        [sx, sy]
    }

    /// Column-major 4x4 orthographic view-projection matrix for `wgpu` NDC (`x,y in [-1, 1]`, `z in [0, 1]`).
    pub fn view_proj_matrix(&self) -> [[f32; 4]; 4] {
        let half_w = (self.viewport_size[0] as f32 * 0.5) / self.zoom;
        let half_h = (self.viewport_size[1] as f32 * 0.5) / self.zoom;
        let sx = 1.0 / half_w.max(1e-5);
        let sy = 1.0 / half_h.max(1e-5);
        let tx = -self.position[0] * sx;
        let ty = -self.position[1] * sy;

        [
            [sx, 0.0, 0.0, 0.0],
            [0.0, sy, 0.0, 0.0],
            [0.0, 0.0, 1.0, 0.0],
            [tx, ty, 0.0, 1.0],
        ]
    }
}
