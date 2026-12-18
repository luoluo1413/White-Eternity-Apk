use crate::subsystem::world::GameData;
#[cfg(feature = "no_std")]
use alloc::{
    boxed::Box,
    format,
    string::{String, ToString},
    vec,
    vec::Vec,
};
use winit::event::{MouseButton, WindowEvent};

use super::resources::input_manager::KeyCode;

/// Update the engine input state from a winit [`WindowEvent`].
///
/// Winit reports cursor positions in *physical pixels* of the window. The original
/// engine, however, uses the game's virtual resolution (the script/game coordinate
/// space) for cursor hit-tests and input syscalls.
///
/// Because we present the virtual render target into the window using an
/// aspect-ratio-preserving scale + letterboxing (see `App::render_frame` present
/// pass), we must apply the inverse transform here so that `cursor_x/cursor_y`
/// match the coordinate space expected by `PrimHit` and all input syscalls.
pub fn update_input_events(
    window_event: &WindowEvent,
    data: &mut GameData,
    surface_size: (u32, u32),
    virtual_size: (u32, u32),
) {
    match window_event {
        WindowEvent::KeyboardInput { event, .. } => {
            match event.state {
                winit::event::ElementState::Pressed => {
                    data.inputs_manager
                        .notify_keydown(event.logical_key.clone(), event.repeat);
                }
                winit::event::ElementState::Released => {
                    data.inputs_manager.notify_keyup(event.logical_key.clone());
                }
            }
            // Keep InputGetState/InputGetDown/InputGetUp usable even when the VM is
            // advanced by an input signal (i.e. before the next frame boundary).
        }
        WindowEvent::MouseInput { state, button, .. } => match state {
            winit::event::ElementState::Pressed => {
                if *button == MouseButton::Left {
                    data.inputs_manager.notify_mouse_down(KeyCode::MouseLeft);
                } else if *button == MouseButton::Right {
                    data.inputs_manager.notify_mouse_down(KeyCode::MouseRight);
                }
            }
            winit::event::ElementState::Released => {
                if *button == MouseButton::Left {
                    data.inputs_manager.notify_mouse_up(KeyCode::MouseLeft);
                } else if *button == MouseButton::Right {
                    data.inputs_manager.notify_mouse_up(KeyCode::MouseRight);
                }
            }
        },
        WindowEvent::MouseWheel { delta, .. } => match delta {
            winit::event::MouseScrollDelta::LineDelta(_, y) => {
                data.inputs_manager.notify_mouse_wheel(*y as i32);
            }
            winit::event::MouseScrollDelta::PixelDelta(_) => {}
        },
        WindowEvent::CursorMoved { position, .. } => {
            // Map from window physical pixels -> virtual game pixels using the presented
            // content rectangle. WindowMode does not assign a special host presentation path
            // to internal render_flag==3 in this port.

            let (sw_u, sh_u) = surface_size;
            let (vw_u, vh_u) = virtual_size;

            let sw = sw_u.max(1) as f64;
            let sh = sh_u.max(1) as f64;
            let vw = vw_u.max(1) as f64;
            let vh = vh_u.max(1) as f64;

            let px = position.x;
            let py = position.y;

            // Keep-aspect letterbox.
            let scale = (sw / vw).min(sh / vh);
            let dst_w = vw * scale;
            let dst_h = vh * scale;
            let off_x = (sw - dst_w) * 0.5;
            let off_y = (sh - dst_h) * 0.5;

            let in_content =
                px >= off_x && px < (off_x + dst_w) && py >= off_y && py < (off_y + dst_h);

            // Convert to virtual coordinates (clamped to the virtual bounds when inside).
            let mut vx = ((px - off_x) / scale) as i32;
            let mut vy = ((py - off_y) / scale) as i32;
            if in_content {
                let max_x = (vw as i32).saturating_sub(1);
                let max_y = (vh as i32).saturating_sub(1);
                vx = vx.clamp(0, max_x);
                vy = vy.clamp(0, max_y);
            }

            // The in-game system bar is drawn enlarged about the bottom-right corner (see
            // `rendering::gpu_prim::scale_system_bar_quad`), so map a pointer that sits on the
            // enlarged icons back onto the bar's original layout.
            let (vx, vy) = {
                const SCALE: f32 = 1.7;
                const PIVOT_X: f32 = 1920.0;
                const PIVOT_Y: f32 = 1080.0;
                if vx >= 1380 && vy >= 860 {
                    let nx = PIVOT_X + (vx as f32 - PIVOT_X) / SCALE;
                    let ny = PIVOT_Y + (vy as f32 - PIVOT_Y) / SCALE;
                    (nx.round() as i32, ny.round() as i32)
                } else {
                    (vx, vy)
                }
            };
            {
                use std::io::Write;
                if let Ok(mut f) = std::fs::OpenOptions::new()
                    .create(true)
                    .append(true)
                    .open("/sdcard/rfvp_touch.txt")
                {
                    let _ = writeln!(f, "vx={} vy={}", vx, vy);
                }
            }
            data.inputs_manager.notify_mouse_move(vx, vy);
            // Treat the cursor as "in screen" only when it is inside the presented
            // virtual content area (exclude letterboxed regions).
            data.inputs_manager.set_mouse_in(in_content);
        }
        WindowEvent::CursorEntered { .. } => {
            data.inputs_manager.set_mouse_in(true);
        }
        WindowEvent::CursorLeft { .. } => {
            data.inputs_manager.set_mouse_in(false);
        }
        WindowEvent::Focused(focused) => {
            // Original engine flushes input states on WM_ACTIVATEAPP.
            // Without this, we can keep stale pressed bits when focus transitions happen
            // (including the initial activation), which leads to unintended auto-click/skip.
            data.inputs_manager.set_flash();
            if *focused {
                // Eat the activation click (common on some platforms / backends).
                data.inputs_manager.suppress_next_mouse_click();

                // IMPORTANT: do not leave cursor_in stuck at false after a focus regain.
                // Some platforms do not emit CursorMoved/Entered on focus transitions.
                // The original engine's hit-testing logic keeps working as long as the
                // cursor is still inside the client area.
                data.inputs_manager.set_mouse_in(true);
            }
        }
        _ => {}
    };
}
