// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 luoluo1413 (https://github.com/luoluo1413/White-Eternity-Apk)
// See NOTICE at the repository root for attribution requirements.

//! Per-game mobile interaction and viewport scaling profile.
//!
//! Defaults target FVP visual novels with a bottom-right quick system bar (tested on
//! *White Eternity FHD Re:Eternity*) and can be overridden without recompiling by placing
//! a `game_profile.json` file inside the game's root directory.

use std::path::Path;
use std::sync::{OnceLock, RwLock};

use glam::Mat4;
use serde::Deserialize;

/// Parameters controlling enlargement and hit-zone inverse mapping of an in-game system bar.
#[derive(Clone, Copy, Debug, Deserialize)]
#[serde(default)]
pub struct SystemBarProfile {
    pub enabled: bool,
    pub enlarge_scale: f32,
    pub pivot: [f32; 2],
    pub sprite_size_min: f32,
    pub sprite_size_max: f32,
    pub origin_min: [f32; 2],
    /// Virtual-coordinate inclusive box `[x0, y0, x1, y1]` covering the enlarged system bar.
    pub enlarged_zone: [i32; 4],
    /// Drag-out margin outside `enlarged_zone` before cancelling a pending bar tap.
    pub cancel_margin_x: i32,
    pub cancel_margin_y: i32,
    /// Minimum cursor Y nudged when hovering while the auto-hide bar is retracted.
    pub retracted_nudge_y: i32,
}

impl Default for SystemBarProfile {
    fn default() -> Self {
        Self {
            enabled: true,
            enlarge_scale: 1.7,
            pivot: [1920.0, 1080.0],
            sprite_size_min: 28.0,
            sprite_size_max: 34.0,
            origin_min: [1675.0, 995.0],
            enlarged_zone: [1500, 935, 1915, 1075],
            cancel_margin_x: 10,
            cancel_margin_y: 5,
            retracted_nudge_y: 1016,
        }
    }
}

impl SystemBarProfile {
    /// Enlarge bottom-right system-bar sprite quads so tiny desktop icons remain tappable on phones.
    pub fn scale_quad(&self, mut model: Mat4, dst_w: f32, dst_h: f32) -> (Mat4, f32, f32) {
        if !self.enabled || self.enlarge_scale <= 1.01 {
            return (model, dst_w, dst_h);
        }
        let o = model.w_axis;
        if !(self.sprite_size_min..=self.sprite_size_max).contains(&dst_w)
            || !(self.sprite_size_min..=self.sprite_size_max).contains(&dst_h)
            || o.x < self.origin_min[0]
            || o.y < self.origin_min[1]
        {
            return (model, dst_w, dst_h);
        }
        let s = self.enlarge_scale;
        let px = self.pivot[0];
        let py = self.pivot[1];
        model.w_axis.x = px + (o.x - px) * s;
        model.w_axis.y = py + (o.y - py) * s;
        (model, dst_w * s, dst_h * s)
    }

    /// Exact inverse of [`Self::scale_quad`] from rendered virtual coords back to script coords.
    pub fn unscale_pointer(&self, vx: i32, vy: i32) -> (i32, i32) {
        if !self.enabled || self.enlarge_scale <= 1.01 {
            return (vx, vy);
        }
        let s = self.enlarge_scale;
        let px = self.pivot[0];
        let py = self.pivot[1];
        let x = px + (vx as f32 - px) / s;
        let y = py + (vy as f32 - py) / s;
        (x.round() as i32, y.round() as i32)
    }

    /// Returns `true` when `(vx, vy)` falls inside the enlarged system-bar touch zone.
    pub fn in_enlarged_zone(&self, vx: i32, vy: i32) -> bool {
        if !self.enabled {
            return false;
        }
        let [x0, y0, x1, y1] = self.enlarged_zone;
        (x0..=x1).contains(&vx) && (y0..=y1).contains(&vy)
    }

    /// Returns `true` when `(vx, vy)` dragged outside the bar's cancel boundary.
    pub fn left_bar_zone(&self, vx: i32, vy: i32) -> bool {
        let [x0, y0, _, _] = self.enlarged_zone;
        vx < (x0 - self.cancel_margin_x) || vy < (y0 - self.cancel_margin_y)
    }
}

/// Mobile gesture mapping options.
#[derive(Clone, Copy, Debug, Deserialize)]
#[serde(default)]
pub struct GestureProfile {
    pub pinch_to_wheel: bool,
    pub back_sends_right_click_and_esc: bool,
}

impl Default for GestureProfile {
    fn default() -> Self {
        Self {
            pinch_to_wheel: true,
            back_sends_right_click_and_esc: true,
        }
    }
}

/// Optional FVP script prim / global-variable hints used to synchronize mobile taps with
/// script coroutine order and modal screens cleanly without modifying HCB/BCH scripts.
#[derive(Clone, Copy, Debug, Deserialize)]
#[serde(default)]
pub struct ScriptHintsProfile {
    pub sysbar_group_prim: Option<i16>,
    pub sysbar_id_global: Option<u16>,
    pub sysbar_hover_global: Option<u16>,
    pub hide_mode_global: Option<u16>,
    pub sysbar_open_global: Option<u16>,
    pub modal_menu_global: Option<u16>,
    pub backlog_global: Option<u16>,
    pub movie_playing_global: Option<u16>,
}

impl Default for ScriptHintsProfile {
    fn default() -> Self {
        Self {
            sysbar_group_prim: Some(349),
            sysbar_id_global: Some(122),
            sysbar_hover_global: Some(124),
            hide_mode_global: Some(125),
            sysbar_open_global: Some(151),
            modal_menu_global: Some(153),
            backlog_global: Some(208),
            movie_playing_global: Some(298),
        }
    }
}

/// Complete runtime mobile adaptation profile for an FVP title.
#[derive(Clone, Copy, Debug, Default, Deserialize)]
#[serde(default)]
pub struct MobileGameProfile {
    pub system_bar: SystemBarProfile,
    pub gestures: GestureProfile,
    pub script_hints: ScriptHintsProfile,
}

fn store() -> &'static RwLock<MobileGameProfile> {
    static PROFILE: OnceLock<RwLock<MobileGameProfile>> = OnceLock::new();
    PROFILE.get_or_init(|| RwLock::new(MobileGameProfile::default()))
}

/// Load `<game_dir>/game_profile.json` if present; otherwise reset to defaults.
pub fn init_for_game_dir(game_dir: &Path) {
    let mut loaded = MobileGameProfile::default();
    let cfg_path = game_dir.join("game_profile.json");
    if let Ok(raw) = std::fs::read_to_string(&cfg_path) {
        match serde_json::from_str::<MobileGameProfile>(&raw) {
            Ok(parsed) => {
                loaded = parsed;
                log::info!("Loaded mobile game_profile.json from {}", cfg_path.display());
            }
            Err(err) => {
                log::warn!(
                    "Invalid game_profile.json at {}: {err}; using defaults",
                    cfg_path.display()
                );
            }
        }
    }
    if let Ok(mut guard) = store().write() {
        *guard = loaded;
    }
}

/// Return a snapshot of the active [`MobileGameProfile`].
pub fn active_profile() -> MobileGameProfile {
    match store().read() {
        Ok(guard) => *guard,
        Err(poisoned) => *poisoned.into_inner(),
    }
}
