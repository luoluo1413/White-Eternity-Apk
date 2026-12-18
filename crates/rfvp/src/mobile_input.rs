// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 luoluo1413 (https://github.com/luoluo1413/White-Eternity-Apk)
// See NOTICE at the repository root for attribution requirements.

//! Mobile touch-to-mouse state machine, aspect-ratio-safe viewport coordinate mapper,
//! and lightweight Android logcat diagnostics.

use crate::mobile_profile::{active_profile, MobileGameProfile, ScriptHintsProfile};
use crate::script::global::GLOBAL;
use crate::script::Variant;
use crate::subsystem::resources::input_manager::KeyCode;
use crate::subsystem::world::GameData;

const SYSTEM_BAR_TIMEOUT_MS: u32 = 700;
const SYSTEM_BAR_SLOP_PX: i32 = 20;
const MODAL_MENU_SLOP_PX: i32 = 30;

#[cfg(target_os = "android")]
fn android_log_with_tag(tag: &str, msg: &str) {
    extern "C" {
        fn __android_log_write(
            prio: std::os::raw::c_int,
            tag: *const std::os::raw::c_char,
            text: *const std::os::raw::c_char,
        ) -> std::os::raw::c_int;
    }
    if let (Ok(c_tag), Ok(text)) = (
        std::ffi::CString::new(tag),
        std::ffi::CString::new(msg),
    ) {
        unsafe {
            __android_log_write(4, c_tag.as_ptr(), text.as_ptr());
        }
    }
}

pub fn android_log_bar(msg: &str) {
    #[cfg(target_os = "android")]
    android_log_with_tag("RFVP_BAR", msg);
    #[cfg(not(target_os = "android"))]
    log::info!("RFVP_BAR: {}", msg);
}

pub fn android_log_perf(msg: &str) {
    #[cfg(target_os = "android")]
    android_log_with_tag("RFVP_PERF", msg);
    #[cfg(not(target_os = "android"))]
    log::info!("RFVP_PERF: {}", msg);
}

#[derive(Clone, Copy, Debug, Default)]
struct ScriptSnapshot {
    sysbar_id: i32,
    sysbar_hover: bool,
    hide_mode: bool,
    sysbar_open: bool,
    modal_menu: bool,
    backlog: bool,
    movie_playing: bool,
}

fn read_script_snapshot(hints: &ScriptHintsProfile) -> ScriptSnapshot {
    let Ok(g) = GLOBAL.lock() else {
        return ScriptSnapshot::default();
    };
    let as_i32 = |key: Option<u16>| match key {
        Some(k) => match g.get(k) {
            Some(Variant::Int(v)) => *v,
            _ => 0,
        },
        None => 0,
    };
    let as_bool = |key: Option<u16>| match key {
        Some(k) => matches!(g.get(k), Some(Variant::True)),
        None => false,
    };

    ScriptSnapshot {
        sysbar_id: as_i32(hints.sysbar_id_global),
        sysbar_hover: if hints.sysbar_hover_global.is_some() {
            as_bool(hints.sysbar_hover_global)
        } else {
            true
        },
        hide_mode: as_bool(hints.hide_mode_global),
        sysbar_open: as_bool(hints.sysbar_open_global),
        modal_menu: as_bool(hints.modal_menu_global),
        backlog: as_bool(hints.backlog_global),
        movie_playing: as_i32(hints.movie_playing_global) != 0 || as_bool(hints.movie_playing_global),
    }
}

/// Convert physical surface pixel coordinates `(px, py)` into aspect-preserving virtual
/// coordinates `(vx, vy, in_content)`. Uses the exact inverse of the renderer's present
/// transform so touch mapping matches visuals on any screen aspect ratio.
pub fn surface_to_virtual(
    px: f64,
    py: f64,
    surface_size: (u32, u32),
    virtual_size: (u32, u32),
) -> (i32, i32, bool) {
    let sw = surface_size.0.max(1) as f64;
    let sh = surface_size.1.max(1) as f64;
    let vw = virtual_size.0.max(1) as f64;
    let vh = virtual_size.1.max(1) as f64;

    let scale = (sw / vw).min(sh / vh);
    let dst_w = vw * scale;
    let dst_h = vh * scale;
    let off_x = (sw - dst_w) * 0.5;
    let off_y = (sh - dst_h) * 0.5;

    let in_content = px >= off_x && px < (off_x + dst_w) && py >= off_y && py < (off_y + dst_h);
    let mut vx = ((px - off_x) / scale) as i32;
    let mut vy = ((py - off_y) / scale) as i32;
    if in_content {
        vx = vx.clamp(0, (vw as i32).saturating_sub(1));
        vy = vy.clamp(0, (vh as i32).saturating_sub(1));
    }
    (vx, vy, in_content)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum PendingMode {
    Idle,
    SystemBar,
    ModalMenu,
    RightClickRelease,
}

/// Stateful per-frame touch-to-mouse adapter handling cross-frame script hover synchronization,
/// drag-cancel tracking, modal menu cursor wakeup, pinch-to-wheel zoom, and back-button pulses.
#[derive(Clone, Copy, Debug)]
pub struct MobileTouchState {
    mode: PendingMode,
    wait_frames: u8,
    wait_ms: u32,
    down_pending: bool,
    release_left_next_frame: bool,
    target_x: i32,
    target_y: i32,
    last_touch_phase: i32,
}

impl Default for MobileTouchState {
    fn default() -> Self {
        Self::new()
    }
}

impl MobileTouchState {
    pub fn new() -> Self {
        Self {
            mode: PendingMode::Idle,
            wait_frames: 0,
            wait_ms: 0,
            down_pending: false,
            release_left_next_frame: false,
            target_x: 0,
            target_y: 0,
            last_touch_phase: -1,
        }
    }

    /// Returns `true` when hidden-textbox CG viewing mode is active and no modal overlay is open.
    pub fn is_hide_mode(&self) -> bool {
        let profile = active_profile();
        let snap = read_script_snapshot(&profile.script_hints);
        snap.hide_mode && !snap.modal_menu && !snap.backlog
    }

    /// Returns `true` while a cutscene movie (OP/ED) is actively playing.
    pub fn is_cutscene_movie(&self, gd: &GameData) -> bool {
        if !gd.video_manager.is_playing() {
            return false;
        }
        let profile = active_profile();
        if profile.script_hints.movie_playing_global.is_some() {
            read_script_snapshot(&profile.script_hints).movie_playing
        } else {
            true
        }
    }

    fn cancel_pending(&mut self) {
        self.down_pending = false;
        self.wait_frames = 0;
        self.wait_ms = 0;
        if self.mode != PendingMode::RightClickRelease {
            self.mode = PendingMode::Idle;
        }
    }

    fn release_stale_left(&mut self, gd: &mut GameData) {
        if self.release_left_next_frame {
            gd.inputs_manager.notify_mouse_up(KeyCode::MouseLeft);
            self.release_left_next_frame = false;
        }
    }

    /// Advance queued hover/click pulses by one host frame before VM execution.
    pub fn step(&mut self, dt_ms: u32, gd: &mut GameData) {
        if self.mode == PendingMode::RightClickRelease {
            if self.wait_frames > 1 {
                self.wait_frames -= 1;
                return;
            }
            self.wait_frames = 0;
            gd.inputs_manager.notify_mouse_up(KeyCode::MouseRight);
            gd.inputs_manager.notify_keycode_up(KeyCode::Esc);
            self.mode = PendingMode::Idle;
            android_log_bar("RIGHT_RELEASE");
            return;
        }

        if self.release_left_next_frame {
            gd.inputs_manager
                .notify_mouse_move(self.target_x, self.target_y);
            gd.inputs_manager.set_mouse_in(true);
            gd.inputs_manager.notify_mouse_up(KeyCode::MouseLeft);
            self.release_left_next_frame = false;
            android_log_bar(&format!("RELEASE v=({},{})", self.target_x, self.target_y));
            return;
        }

        if self.wait_frames == 0 {
            return;
        }

        match self.mode {
            PendingMode::ModalMenu => {
                gd.inputs_manager
                    .notify_mouse_move(self.target_x, self.target_y);
                gd.inputs_manager.set_mouse_in(true);
                if self.wait_frames > 1 {
                    self.wait_frames -= 1;
                } else {
                    gd.inputs_manager.notify_mouse_down(KeyCode::MouseLeft);
                    self.release_left_next_frame = true;
                    self.wait_frames = 0;
                    self.wait_ms = 0;
                    self.mode = PendingMode::Idle;
                    android_log_bar(&format!("MODAL_FIRE v=({},{})", self.target_x, self.target_y));
                }
            }
            PendingMode::SystemBar => {
                let profile = active_profile();
                self.wait_ms = self.wait_ms.saturating_add(dt_ms.max(1));
                let snap = read_script_snapshot(&profile.script_hints);

                let (group_moving, group_y) = match profile.script_hints.sysbar_group_prim {
                    Some(gid) if gid >= 0 => (
                        gd.motion_manager.test_move_motion(gid as u32),
                        gd.motion_manager
                            .prim_manager()
                            .get_prim_immutable(gid)
                            .get_y(),
                    ),
                    _ => (false, 0),
                };

                let hover_y = if !snap.sysbar_open && group_y > 0 && !group_moving {
                    self.target_y.max(profile.system_bar.retracted_nudge_y)
                } else {
                    self.target_y
                };
                gd.inputs_manager.notify_mouse_move(self.target_x, hover_y);
                gd.inputs_manager.set_mouse_in(true);

                if self.wait_frames > 1 {
                    self.wait_frames -= 1;
                } else {
                    let id_ok = profile.script_hints.sysbar_id_global.is_none() || snap.sysbar_id >= 1;
                    let ready = !group_moving && snap.sysbar_hover && id_ok;
                    if ready {
                        gd.inputs_manager
                            .notify_mouse_move(self.target_x, self.target_y);
                        gd.inputs_manager.notify_mouse_down(KeyCode::MouseLeft);
                        self.release_left_next_frame = true;
                        self.wait_frames = 0;
                        self.mode = PendingMode::Idle;
                        let waited = self.wait_ms;
                        self.wait_ms = 0;
                        android_log_bar(&format!(
                            "FIRE_DOWN u=({},{}) wait={}ms id={} hover={} open={}",
                            self.target_x,
                            self.target_y,
                            waited,
                            snap.sysbar_id,
                            snap.sysbar_hover,
                            snap.sysbar_open
                        ));
                    } else if self.wait_ms >= SYSTEM_BAR_TIMEOUT_MS {
                        let waited = self.wait_ms;
                        self.wait_frames = 0;
                        self.wait_ms = 0;
                        self.down_pending = false;
                        self.mode = PendingMode::Idle;
                        android_log_bar(&format!(
                            "TIMEOUT u=({},{}) wait={}ms moving={} snap={:?}",
                            self.target_x, self.target_y, waited, group_moving, snap
                        ));
                    }
                }
            }
            PendingMode::Idle | PendingMode::RightClickRelease => {}
        }
    }

    /// Process a single touch, back-button (`phase = 4`), or pinch-zoom (`phase = 5 | 6`) event.
    pub fn handle_touch(
        &mut self,
        phase: i32,
        px: f64,
        py: f64,
        surface_size: (u32, u32),
        virtual_size: (u32, u32),
        gd: &mut GameData,
    ) {
        let profile = active_profile();
        let (vx, vy, in_content) = surface_to_virtual(px, py, surface_size, virtual_size);

        // Phase 4: Android Back key or dedicated "← 返回" button -> MouseRight + Esc pulse.
        if phase == 4 {
            if !profile.gestures.back_sends_right_click_and_esc {
                return;
            }
            self.down_pending = false;
            self.wait_frames = 2;
            self.wait_ms = 0;
            self.release_stale_left(gd);
            gd.inputs_manager.notify_mouse_down(KeyCode::MouseRight);
            gd.inputs_manager.notify_keycode_down(KeyCode::Esc, false);
            self.mode = PendingMode::RightClickRelease;
            let snap = read_script_snapshot(&profile.script_hints);
            android_log_bar(&format!("BACK_PULSE snap={:?}", snap));
            log_tap_diag_if_abnormal(gd);
            return;
        }

        // Phases 5/6: Two-finger pinch zoom -> mouse wheel while in hidden-textbox CG viewing mode.
        if phase == 5 || phase == 6 {
            if !profile.gestures.pinch_to_wheel {
                return;
            }
            let snap = read_script_snapshot(&profile.script_hints);
            if snap.hide_mode && !snap.modal_menu && !snap.backlog {
                gd.inputs_manager.notify_mouse_move(vx, vy);
                gd.inputs_manager.set_mouse_in(in_content);
                gd.inputs_manager
                    .notify_mouse_wheel(if phase == 5 { 1 } else { -1 });
                android_log_bar(&format!(
                    "HIDE_ZOOM dir={} v=({},{})",
                    if phase == 5 { 1 } else { -1 },
                    vx,
                    vy
                ));
            }
            return;
        }

        // Drop duplicate down/up edges from the Java view layer.
        if phase == self.last_touch_phase && (phase == 0 || phase == 2) {
            return;
        }
        self.last_touch_phase = phase;

        if self.down_pending && !self.handle_active_pending(phase, vx, vy, &profile) {
            return;
        }

        let snap = read_script_snapshot(&profile.script_hints);

        // Hidden-textbox CG viewing mode: cursor movement only (enables 1-finger pan without
        // sending MouseLeft clicks that would force 2.0x zoom).
        if snap.hide_mode && !snap.modal_menu && !snap.backlog {
            gd.inputs_manager.notify_mouse_move(vx, vy);
            gd.inputs_manager.set_mouse_in(in_content);
            return;
        }

        if phase == 0 {
            log_tap_diag_if_abnormal(gd);
            if snap.modal_menu {
                self.release_stale_left(gd);
                let cur_x = gd.inputs_manager.get_cursor_x();
                let cur_y = gd.inputs_manager.get_cursor_y();
                let init_x = if cur_x == vx && cur_y == vy { vx ^ 1 } else { vx };
                self.target_x = vx;
                self.target_y = vy;
                self.wait_frames = 2;
                self.wait_ms = 0;
                self.mode = PendingMode::ModalMenu;
                self.down_pending = true;
                gd.inputs_manager.notify_mouse_move(init_x, vy);
                gd.inputs_manager.set_mouse_in(in_content);
                android_log_bar(&format!("MODAL_TAP raw=({},{}) cur=({},{})", vx, vy, cur_x, cur_y));
                return;
            }

            let bar_drawn = match profile.script_hints.sysbar_group_prim {
                Some(gid) => gd
                    .motion_manager
                    .prim_manager()
                    .get_prim_immutable(gid)
                    .get_draw_flag(),
                None => false,
            };
            let bar_active = profile.system_bar.enabled
                && bar_drawn
                && !snap.modal_menu
                && !snap.backlog
                && !snap.hide_mode;

            if bar_active && profile.system_bar.in_enlarged_zone(vx, vy) {
                let (ux, uy) = profile.system_bar.unscale_pointer(vx, vy);
                let group_moving = profile
                    .script_hints
                    .sysbar_group_prim
                    .filter(|&gid| gid >= 0)
                    .map_or(false, |gid| gd.motion_manager.test_move_motion(gid as u32));
                android_log_bar(&format!(
                    "TAP raw=({},{}) u=({},{}) m={} snap={:?}",
                    vx, vy, ux, uy, group_moving as u8, snap
                ));

                self.release_stale_left(gd);
                self.target_x = ux;
                self.target_y = uy;
                self.wait_frames = 2;
                self.wait_ms = 0;
                self.mode = PendingMode::SystemBar;
                self.down_pending = true;
                let init_y = if !snap.sysbar_open && !group_moving {
                    uy.max(profile.system_bar.retracted_nudge_y)
                } else {
                    uy
                };
                gd.inputs_manager.notify_mouse_move(ux, init_y);
                gd.inputs_manager.set_mouse_in(in_content);
                return;
            }
        }

        // Default immediate touch path for normal dialogue advancement and title screens.
        gd.inputs_manager.notify_mouse_move(vx, vy);
        gd.inputs_manager.set_mouse_in(in_content);
        match phase {
            0 => gd.inputs_manager.notify_mouse_down(KeyCode::MouseLeft),
            2 | 3 => gd.inputs_manager.notify_mouse_up(KeyCode::MouseLeft),
            _ => {}
        }
    }

    /// Returns `true` when `phase == 0` should fall through to start a fresh tap.
    fn handle_active_pending(
        &mut self,
        phase: i32,
        vx: i32,
        vy: i32,
        profile: &MobileGameProfile,
    ) -> bool {
        match phase {
            1 => {
                match self.mode {
                    PendingMode::SystemBar => {
                        let (ux, uy) = profile.system_bar.unscale_pointer(vx, vy);
                        let dx = (ux - self.target_x).abs();
                        let dy = (uy - self.target_y).abs();
                        if dx > SYSTEM_BAR_SLOP_PX
                            || dy > SYSTEM_BAR_SLOP_PX
                            || profile.system_bar.left_bar_zone(vx, vy)
                        {
                            self.cancel_pending();
                            android_log_bar(&format!(
                                "CANCEL_MOVE raw=({},{}) u=({},{}) from=({},{})",
                                vx, vy, ux, uy, self.target_x, self.target_y
                            ));
                        }
                    }
                    PendingMode::ModalMenu => {
                        let dx = (vx - self.target_x).abs();
                        let dy = (vy - self.target_y).abs();
                        if dx > MODAL_MENU_SLOP_PX || dy > MODAL_MENU_SLOP_PX {
                            self.cancel_pending();
                            android_log_bar(&format!(
                                "MODAL_CANCEL_MOVE raw=({},{}) from=({},{})",
                                vx, vy, self.target_x, self.target_y
                            ));
                        }
                    }
                    PendingMode::Idle | PendingMode::RightClickRelease => {}
                }
                false
            }
            2 => {
                self.down_pending = false;
                false
            }
            3 => {
                self.cancel_pending();
                android_log_bar("CANCEL_EVENT");
                false
            }
            0 => {
                self.cancel_pending();
                true
            }
            _ => false,
        }
    }
}

fn log_tap_diag_if_abnormal(gd: &GameData) {
    let dis = gd.motion_manager.get_dissolve_type();
    let dis2 = gd.motion_manager.get_dissolve2_mode();
    let mov = gd.video_manager.is_playing();
    if dis == crate::subsystem::resources::motion_manager::DissolveType::Static || dis2 != 0 || mov
    {
        let dis_a = gd.motion_manager.get_dissolve_alpha();
        let cid = gd.motion_manager.get_dissolve_color_id();
        let dis2_a = gd.motion_manager.get_dissolve2_alpha();
        let root = gd.motion_manager.prim_manager().get_custom_root_prim_id();
        let (g17, g24, g162, g298, g303) = match GLOBAL.lock() {
            Ok(g) => (
                g.get(17).cloned(),
                g.get(24).cloned(),
                g.get(162).cloned(),
                g.get(298).cloned(),
                g.get(303).cloned(),
            ),
            Err(_) => (None, None, None, None, None),
        };
        android_log_bar(&format!(
            "TAP_DIAG dis={:?}/{:.2} cid={} dis2={}/{:.2} mov={} root={} g17={:?} g24={:?} g162={:?} g298={:?} g303={:?}",
            dis, dis_a, cid, dis2, dis2_a, mov, root, g17, g24, g162, g298, g303
        ));
    }
}
