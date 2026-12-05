//! S1mp1e launcher (Rust + wgpu).
//!
//! Environment switches for checking it without screen capture:
//! - `S1MP1E_SHOT=<file.png>` (+ `S1MP1E_PAGE=0..3`): settle the UI, save the launcher's own frame as PNG, exit.
//! - `S1MP1E_FAKE=1`: run the UI on a built-in sample snapshot instead of the core (UI work and screenshots).
//! - `S1MP1E_EXIT_AFTER=<seconds>`: exit by itself (memory measurement runs).
//! - `S1MP1E_BG=<image>`: background image (default: assets/background.jpg next to the executable or the crate).
//! - `S1MP1E_SCRIPT=drag|longpress|tapself|tap2` with `S1MP1E_RECORD=<dir>`: replay the touches the iOS reads used
//!   (same positions and timing as ios26rt's tap script) on the tab bar at a fixed 120 Hz, write every value per frame
//!   to `<dir>/frames.csv` and every `S1MP1E_EVERY`-th frame (default 6) as PNG, cropped to the tab bar, then exit.

#![windows_subsystem = "windows"]

mod core;
mod dev;
mod glass;
mod motion;
mod platform;
mod render;
mod scene;
mod tabbar;
mod ui;

use anyhow::{Context, Result};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Instant;
use ui::icons::IconAtlas;
use winit::application::ApplicationHandler;
use winit::event::{ElementState, MouseButton, MouseScrollDelta, WindowEvent};
use winit::event_loop::{ActiveEventLoop, ControlFlow, EventLoop, EventLoopProxy};
use winit::window::{CursorIcon, ResizeDirection, Window, WindowId};

#[derive(Debug, Clone, Copy)]
enum UserEvent {
    Core,
}

#[derive(Clone, Copy)]
enum Ev {
    Down(f32),
    Move(f32),
    Up,
}

/// Touches in bar-local points, as ios26rt's tap script sends them (taps: down, 80 ms, up; drags: a move every
/// 16 ms, then 16 ms, then up).
struct Script {
    events: Vec<(f32, Ev)>,
    next: usize,
    frame: u32,
    end: f32,
    every: u32,
    dir: PathBuf,
    csv: String,
}

impl Script {
    fn new(name: &str, dir: PathBuf) -> Option<(Script, usize)> {
        let t0 = 0.1;
        let mut ev = Vec::new();
        let (selected, end) = match name {
            "drag" => {
                let (x, x2, n) = (313.05f32, 37.95f32, 93);
                ev.push((t0, Ev::Down(x)));
                for i in 1..=n {
                    ev.push((t0 + 0.016 * i as f32, Ev::Move(x + (x2 - x) * i as f32 / n as f32)));
                }
                ev.push((t0 + 0.016 * (n + 1) as f32, Ev::Up));
                (3, t0 + 0.016 * (n + 1) as f32 + 1.2)
            }
            "longpress" => {
                let (x, n) = (128.34f32, 75);
                ev.push((t0, Ev::Down(x)));
                for i in 1..=n {
                    ev.push((t0 + 0.016 * i as f32, Ev::Move(x)));
                }
                ev.push((t0 + 0.016 * (n + 1) as f32, Ev::Up));
                (0, t0 + 0.016 * (n + 1) as f32 + 1.0)
            }
            "tapself" | "tap2" => {
                let x = if name == "tapself" { 37.95 } else { 222.66 };
                ev.push((t0, Ev::Down(x)));
                ev.push((t0 + 0.08, Ev::Up));
                (usize::from(name != "tapself"), t0 + 1.0)
            }
            _ => return None,
        };
        let every = dev::var("S1MP1E_EVERY").and_then(|s| s.parse().ok()).unwrap_or(6);
        let csv = String::from("t,lens_x,w,h,sx,sy,tx,p,sel_op,btn,big_glow,glow_x,glow_op,glow_s\n");
        Some((Script { events: ev, next: 0, frame: 0, end, every, dir, csv }, selected))
    }
}

struct App {
    window: Option<Arc<Window>>,
    renderer: Option<render::Renderer>,
    background: Option<image::RgbaImage>,
    atlas: IconAtlas,
    ui: ui::Ui,
    core: Option<core::Core>,
    proxy: EventLoopProxy<UserEvent>,
    started: Instant,
    frames: u32,
    shot: Option<PathBuf>,
    exit_after: Option<f32>,
    error: Option<anyhow::Error>,
    last: Option<Instant>,
    ctrl: bool,
    script: Option<Script>,
    /// the window was hidden by "close after launch": exit when the game ends
    exit_when_idle: bool,
    title_dark: Option<bool>,
    /// S1MP1E_SEQ: (dir, frame) — record an open/close of S1MP1E_OPEN at a fixed 120 Hz
    seq: Option<(PathBuf, u32)>,
    /// S1MP1E_GESTURE: where the scripted touch went down (pt)
    gesture_from: Option<[f32; 2]>,
    /// input methods are on (a text field has the focus)
    ime_on: bool,
    /// the last press on the title strip (when, where): a second one soon after at the same place zooms
    title_press: Option<(Instant, [f32; 2])>,
    /// the window edge under the pointer (its resize cursor is showing)
    edge: Option<ResizeDirection>,
    /// since when no frame could be shown in the window (the GPU timing out every time): after UNSHOWN_LIMIT the
    /// software renderer takes over
    unshown_since: Option<Instant>,
    /// lines for the launcher's log until the core runs (which adapter draws, why the software renderer took over)
    notes: Vec<String>,
}

/// A window that has shown no frame for this long (s) is on a GPU that will not draw it.
const UNSHOWN_LIMIT: f32 = 5.0;

/// How close to the window's edge (pt) a press resizes it, and how far a corner reaches along each side.
const EDGE: f32 = 5.0;
const CORNER: f32 = 14.0;
/// Two presses on the title strip within this long, this close, are a double-click (Windows' default 500 ms).
const DOUBLE_CLICK: f32 = 0.5;

fn resize_cursor(d: ResizeDirection) -> CursorIcon {
    match d {
        ResizeDirection::East | ResizeDirection::West => CursorIcon::EwResize,
        ResizeDirection::North | ResizeDirection::South => CursorIcon::NsResize,
        ResizeDirection::NorthWest | ResizeDirection::SouthEast => CursorIcon::NwseResize,
        ResizeDirection::NorthEast | ResizeDirection::SouthWest => CursorIcon::NeswResize,
    }
}

impl App {
    /// The edge (or corner) a press at `pt` would resize: the window has no system frame, so the launcher finds its
    /// own. None while maximized.
    fn resize_edge(&self, window: &Window, pt: [f32; 2]) -> Option<ResizeDirection> {
        if window.is_maximized() || self.script.is_some() {
            return None;
        }
        let [w, h] = self.ui.size;
        let (l, r, t, b) = (pt[0] < EDGE, pt[0] > w - EDGE, pt[1] < EDGE, pt[1] > h - EDGE);
        let (lc, rc, tc, bc) = (pt[0] < CORNER, pt[0] > w - CORNER, pt[1] < CORNER, pt[1] > h - CORNER);
        Some(if (t && lc) || (l && tc) {
            ResizeDirection::NorthWest
        } else if (t && rc) || (r && tc) {
            ResizeDirection::NorthEast
        } else if (b && lc) || (l && bc) {
            ResizeDirection::SouthWest
        } else if (b && rc) || (r && bc) {
            ResizeDirection::SouthEast
        } else if t {
            ResizeDirection::North
        } else if b {
            ResizeDirection::South
        } else if l {
            ResizeDirection::West
        } else if r {
            ResizeDirection::East
        } else {
            return None;
        })
    }

    /// A press on the title strip: the second of a double-click zooms, any other moves the window.
    fn title_press(&mut self, window: &Window, pt: [f32; 2]) {
        let now = Instant::now();
        let double = self
            .title_press
            .is_some_and(|(t, p)| now.duration_since(t).as_secs_f32() < DOUBLE_CLICK && (p[0] - pt[0]).abs() < 4.0 && (p[1] - pt[1]).abs() < 4.0);
        if double {
            self.title_press = None;
            window.set_maximized(!window.is_maximized());
        } else {
            self.title_press = Some((now, pt));
            let _ = window.drag_window();
        }
    }
    fn fail(&mut self, el: &ActiveEventLoop, e: anyhow::Error) {
        self.error = Some(e);
        el.exit();
    }

    /// The renderer cannot draw any more (a GPU error, a driver reset, frames that never come): carry on with one on
    /// Windows' software renderer. Only when that one fails too does the launcher have to close.
    fn fall_back(&mut self, el: &ActiveEventLoop, window: &Arc<Window>, why: anyhow::Error) {
        let was_software = self.renderer.as_ref().is_some_and(|r| r.software());
        // the device and the window's surface go first, so the new one can take the window
        self.renderer = None;
        self.unshown_since = None;
        if was_software {
            return self.fail(el, why);
        }
        self.notes.push(format!("顯示卡無法繼續繪圖，改用 Windows 軟體繪圖：{why:#}"));
        let made = background().and_then(|bg| pollster::block_on(render::Renderer::new(window.clone(), &bg, true)));
        match made {
            Ok(r) => {
                self.notes.push(format!("繪圖（軟體）：{}", r.info()));
                self.renderer = Some(r);
                // the pictures lived in the old device's memory: they are made and asked for again
                self.ui.gpu_reset();
                self.flush_notes();
                window.request_redraw();
            }
            Err(e) => self.fail(el, why.context(format!("改用軟體繪圖也失敗：{e:#}"))),
        }
    }

    /// The log lines kept until the core runs.
    fn flush_notes(&mut self) {
        if let Some(core) = &self.core {
            for n in self.notes.drain(..) {
                core.send(core::Command::Note(n));
            }
        }
    }

    fn to_pt(&self, x: f64, y: f64) -> [f32; 2] {
        let s = self.ui.scale.max(0.5);
        [x as f32 / s, y as f32 / s]
    }

    /// Input methods only while a text field has the focus, with the candidate window at the field.
    fn sync_ime(&mut self, window: &Window) {
        let want = self.ui.field.is_some();
        if self.ime_on != want {
            self.ime_on = want;
            window.set_ime_allowed(want);
            if !want {
                self.ui.preedit.clear();
            }
        }
        if want {
            if let Some(r) = self.ui.ime_rect() {
                let s = self.ui.scale as f64;
                window.set_ime_cursor_area(
                    winit::dpi::PhysicalPosition::new(r[0] as f64 * s, r[1] as f64 * s),
                    winit::dpi::PhysicalSize::new(r[2] as f64 * s, r[3] as f64 * s),
                );
            }
        }
    }

    fn flush(&mut self, el: &ActiveEventLoop, window: &Window) {
        let dark = !self.ui.light();
        if self.title_dark != Some(dark) {
            self.title_dark = Some(dark);
            set_title_bar(window, dark);
        }
        for c in self.ui.take_commands() {
            if let Some(core) = &self.core {
                core.send(c);
            }
        }
        for a in self.ui.take_window_actions() {
            match a {
                ui::WindowAction::Minimize => window.set_minimized(true),
                ui::WindowAction::Restore => {
                    window.set_minimized(false);
                    window.focus_window();
                }
                ui::WindowAction::Close => {
                    window.set_visible(false);
                    self.exit_when_idle = true;
                }
                ui::WindowAction::Quit => el.exit(),
                ui::WindowAction::ToggleMaximize => window.set_maximized(!window.is_maximized()),
            }
        }
        if self.exit_when_idle && !matches!(self.ui.snap.game, core::GameState::Running { .. } | core::GameState::Preparing { .. }) {
            el.exit();
        }
    }

    fn redraw_script(&mut self, el: &ActiveEventLoop, window: &Window) {
        let (Some(r), Some(sc)) = (self.renderer.as_mut(), self.script.as_mut()) else { return };
        const DT: f32 = 1.0 / 120.0;
        let t = sc.frame as f32 * DT;
        while sc.next < sc.events.len() && sc.events[sc.next].0 <= t + 1e-4 {
            match sc.events[sc.next].1 {
                Ev::Down(x) => self.ui.tabbar.press(x),
                Ev::Move(x) => self.ui.tabbar.drag(x),
                Ev::Up => {
                    self.ui.tabbar.release();
                }
            }
            sc.next += 1;
        }
        self.ui.advance(DT);
        // the state now belongs to the end of this step
        let t = t + DT;
        let st = self.ui.tabbar.state();
        let (gx, gop, gs) = st.glow.as_ref().map_or((0.0, 0.0, 1.0), |g| (g.centre[0], g.opacity, g.scale));
        let i = st.ios;
        sc.csv.push_str(&format!(
            "{t:.4},{:.3},{:.3},{:.3},{:.5},{:.5},{:.3},{:.4},{:.4},{:.5},{:.4},{gx:.2},{gop:.4},{gs:.4}\n",
            i[0], i[1], i[2], i[3], i[4], i[5], i[6], st.selection_opacity, st.button_scale, st.big_glow
        ));
        if sc.frame.is_multiple_of(sc.every) {
            let scene = self.ui.frame(&mut r.fonts, &mut self.atlas);
            let s = r.scale();
            let o = ui::bar::origin(self.ui.size[0], self.ui.size[1]);
            let crop = [((o[0] - 20.0) * s) as u32, ((o[1] - 40.0) * s) as u32, ((tabbar::SIZE[0] + 40.0) * s) as u32, ((tabbar::SIZE[1] + 60.0) * s) as u32];
            let path = sc.dir.join(format!("f{:04}.png", sc.frame));
            if let Err(e) = r.screenshot(&scene, &self.atlas, &path, Some(crop)) {
                return self.fail(el, e);
            }
        }
        let Some(sc) = self.script.as_mut() else { return };
        sc.frame += 1;
        if t >= sc.end {
            let path = sc.dir.join("frames.csv");
            if let Err(e) = std::fs::write(&path, &sc.csv) {
                return self.fail(el, e.into());
            }
            el.exit();
            return;
        }
        window.request_redraw();
    }
}

impl ApplicationHandler<UserEvent> for App {
    fn resumed(&mut self, el: &ActiveEventLoop) {
        if self.window.is_some() {
            return;
        }
        let (sw, sh) = dev::var("S1MP1E_SIZE")
            .and_then(|s| s.split_once('x').and_then(|(a, b)| Some((a.parse::<f64>().ok()?, b.parse::<f64>().ok()?))))
            .unwrap_or((1180.0, 760.0));
        // no system title bar: the launcher draws its own (ui/chrome.rs), as the old one did; hidden until it can be
        // drawn (no blank window while the GPU compiles the shaders)
        let mut attrs = Window::default_attributes()
            .with_title("S1mp1e")
            .with_visible(false)
            .with_decorations(false)
            .with_inner_size(winit::dpi::LogicalSize::new(sw, sh))
            .with_min_inner_size(winit::dpi::LogicalSize::new(760.0, 560.0));
        if let Some(icon) = app_icon() {
            attrs = attrs.with_window_icon(Some(icon));
        }
        #[cfg(windows)]
        {
            // a second start finds this window by its class (platform::single_instance)
            use winit::platform::windows::WindowAttributesExtWindows;
            attrs = attrs.with_class_name(platform::WINDOW_CLASS).with_undecorated_shadow(true);
        }
        let window = match el.create_window(attrs) {
            Ok(w) => Arc::new(w),
            Err(e) => return self.fail(el, e.into()),
        };
        self.ui.system_light = window.theme() == Some(winit::window::Theme::Light);
        set_title_bar(&window, !self.ui.light());
        let Some(bg) = self.background.take() else { return self.fail(el, anyhow::anyhow!("背景圖片沒有載入")) };
        // the GPU first; when it cannot draw the launcher (no DX12 / Vulkan, a driver that cannot compile the
        // shaders, too little memory), Windows' software renderer: slower, but the launcher opens
        let made = match pollster::block_on(render::Renderer::new(window.clone(), &bg, false)) {
            Ok(r) => Ok(r),
            Err(e) => {
                self.notes.push(format!("顯示卡無法繪圖，改用 Windows 軟體繪圖：{e:#}"));
                pollster::block_on(render::Renderer::new(window.clone(), &bg, true)).map_err(|soft| e.context(format!("改用軟體繪圖也失敗：{soft:#}")))
            }
        };
        match made {
            Ok(r) => {
                self.notes.push(format!("繪圖：{}{}", r.info(), if r.software() { "（軟體）" } else { "" }));
                let size = r.size();
                self.ui.scale = r.scale();
                self.ui.size = [size[0] as f32 / r.scale(), size[1] as f32 / r.scale()];
                self.renderer = Some(r);
            }
            Err(e) => return self.fail(el, e),
        }
        window.set_visible(true);
        if self.core.is_none() && !dev::on("S1MP1E_FAKE") && self.script.is_none() && self.shot.is_none() && self.seq.is_none() {
            let proxy = self.proxy.clone();
            match core::Core::start(move || {
                let _ = proxy.send_event(UserEvent::Core);
            }) {
                Ok(c) => self.core = Some(c),
                Err(e) => return self.fail(el, anyhow::Error::new(e).context("無法啟動啟動器核心")),
            }
            self.flush_notes();
        }
        window.request_redraw();
        self.window = Some(window);
    }

    fn user_event(&mut self, _el: &ActiveEventLoop, _event: UserEvent) {
        if let Some(core) = &self.core {
            let events = core.poll();
            if !events.is_empty() {
                self.ui.on_core(events);
            }
        }
        if let Some(w) = &self.window {
            w.request_redraw();
        }
    }

    fn window_event(&mut self, el: &ActiveEventLoop, _id: WindowId, event: WindowEvent) {
        let Some(window) = self.window.clone() else { return };
        let scripted = self.script.is_some();
        match event {
            WindowEvent::CloseRequested => el.exit(),
            WindowEvent::Resized(size) => {
                let s = window.scale_factor() as f32;
                if let Some(r) = &mut self.renderer {
                    r.resize(size.width, size.height, s);
                }
                self.ui.scale = s;
                self.ui.size = [size.width as f32 / s, size.height as f32 / s];
                window.request_redraw();
            }
            WindowEvent::ScaleFactorChanged { .. } => window.request_redraw(),
            // the title bar's buttons go grey while another window is active
            WindowEvent::Focused(active) => {
                self.ui.window_active = active;
                window.request_redraw();
            }
            WindowEvent::ThemeChanged(theme) => {
                self.ui.system_light = theme == winit::window::Theme::Light;
                set_title_bar(&window, !self.ui.light());
                window.request_redraw();
            }
            WindowEvent::ModifiersChanged(m) => {
                self.ctrl = m.state().control_key();
                self.ui.set_shift(m.state().shift_key());
            }
            WindowEvent::CursorMoved { position, .. } if !scripted => {
                let pt = self.to_pt(position.x, position.y);
                // the resize cursor at the window's edges
                let edge = self.resize_edge(&window, pt);
                if edge != self.edge {
                    self.edge = edge;
                    window.set_cursor(edge.map_or(CursorIcon::Default, resize_cursor));
                }
                self.ui.pointer_move(pt);
                window.request_redraw();
            }
            WindowEvent::CursorLeft { .. } if !scripted => {
                if self.edge.take().is_some() {
                    window.set_cursor(CursorIcon::Default);
                }
                self.ui.pointer_move([-100.0, -100.0]);
                window.request_redraw();
            }
            WindowEvent::MouseInput { state, button: MouseButton::Left, .. } if !scripted => {
                let pt = self.ui_pointer();
                match state {
                    // the edges resize, the empty title strip moves the window, the rest is the UI's
                    ElementState::Pressed => match self.resize_edge(&window, pt) {
                        Some(d) => {
                            let _ = window.drag_resize_window(d);
                        }
                        None if self.ui.title_drag_at(pt) => self.title_press(&window, pt),
                        None => self.ui.pointer_down(pt),
                    },
                    ElementState::Released => self.ui.pointer_up(pt),
                }
                self.flush(el, &window);
                window.request_redraw();
            }
            // right-click on the title strip: the system menu (move, size, minimize, maximize, close)
            WindowEvent::MouseInput { state: ElementState::Pressed, button: MouseButton::Right, .. } if !scripted => {
                let pt = self.ui_pointer();
                if self.ui.title_drag_at(pt) {
                    let s = f64::from(self.ui.scale);
                    window.show_window_menu(winit::dpi::PhysicalPosition::new(f64::from(pt[0]) * s, f64::from(pt[1]) * s));
                }
            }
            WindowEvent::MouseWheel { delta, .. } if !scripted => {
                match delta {
                    MouseScrollDelta::LineDelta(_, y) => self.ui.wheel_lines(y),
                    MouseScrollDelta::PixelDelta(p) => self.ui.wheel(p.y as f32 / self.ui.scale.max(0.5)),
                }
                window.request_redraw();
            }
            WindowEvent::KeyboardInput { event, .. } if !scripted && event.state == ElementState::Pressed => {
                let used = self.ui.key(&event.logical_key, self.ctrl);
                if !used && !self.ctrl && self.ui.preedit.is_empty() {
                    if let Some(t) = event.text.as_ref() {
                        self.ui.text_input(t);
                    }
                }
                self.flush(el, &window);
                self.sync_ime(&window);
                window.request_redraw();
            }
            // input methods (注音, 倉頡, 拼音, …): composing text is shown in the field, committed text typed into it
            WindowEvent::Ime(ime) if !scripted => {
                match ime {
                    winit::event::Ime::Preedit(text, _) => self.ui.preedit = text,
                    winit::event::Ime::Commit(text) => {
                        self.ui.preedit.clear();
                        self.ui.text_input(&text);
                    }
                    winit::event::Ime::Disabled => self.ui.preedit.clear(),
                    winit::event::Ime::Enabled => {}
                }
                self.flush(el, &window);
                window.request_redraw();
            }
            // files dragged over the window: an overlay, then they are installed into the selected version
            WindowEvent::HoveredFile(_) if !scripted => {
                self.ui.drop_hover = true;
                window.request_redraw();
            }
            WindowEvent::HoveredFileCancelled if !scripted => {
                self.ui.drop_hover = false;
                window.request_redraw();
            }
            WindowEvent::DroppedFile(path) if !scripted => {
                self.ui.file_dropped(path);
                window.request_redraw();
            }
            WindowEvent::RedrawRequested => {
                if self.script.is_some() {
                    return self.redraw_script(el, &window);
                }
                if let Some((dir, n)) = self.seq.clone() {
                    let Some(r) = self.renderer.as_mut() else { return };
                    const DT: f32 = 1.0 / 120.0;
                    let t = n as f32 * DT;
                    if n == 12 {
                        if let Some(what) = dev::var("S1MP1E_OPEN") {
                            self.ui.debug_open(&what);
                        }
                    }
                    // S1MP1E_GESTURE=tap|hold|drag:<target>[:dx] — a scripted touch on a settings control from frame 12:
                    // tap = 10 frames down; hold = S1MP1E_HOLD frames; drag = S1MP1E_MOVE frames to dx pt, then up
                    if let Some(g) = dev::var("S1MP1E_GESTURE") {
                        let mut it = g.split(':');
                        let kind = it.next().unwrap_or("");
                        let target = it.next().unwrap_or("perf").to_owned();
                        let dx: f32 = it.next().and_then(|v| v.parse().ok()).unwrap_or(0.0);
                        let hold = dev::var("S1MP1E_HOLD").and_then(|s| s.parse().ok()).unwrap_or(144u32);
                        let mv = dev::var("S1MP1E_MOVE").and_then(|s| s.parse().ok()).unwrap_or(60u32);
                        let up_at = match kind {
                            "tap" => 22,
                            "hold" => 12 + hold,
                            _ => 13 + mv,
                        };
                        if n == 12 {
                            self.ui.debug_open(&format!("down:{target}"));
                            self.gesture_from = self.ui.debug_point(&target);
                        }
                        if let Some(p0) = self.gesture_from {
                            if kind == "drag" && n > 12 && n <= 12 + mv {
                                let f = (n - 12) as f32 / mv as f32;
                                self.ui.pointer_move([p0[0] + dx * f, p0[1]]);
                            }
                            if n == up_at {
                                let x = if kind == "drag" { p0[0] + dx } else { p0[0] };
                                self.ui.pointer_up([x, p0[1]]);
                            }
                        }
                    }
                    // S1MP1E_OPEN=press-version: hold the version capsule S1MP1E_HOLD frames (default 48 = 0.4 s), then let go
                    let hold = dev::var("S1MP1E_HOLD").and_then(|s| s.parse().ok()).unwrap_or(48u32);
                    if n == 12 + hold && dev::var("S1MP1E_OPEN").as_deref() == Some("press-version") {
                        self.ui.debug_open("release-version");
                    }
                    // S1MP1E_THEN=<frame>:<what>[,<frame>:<what>…]: more test hooks later in the run (e.g. 60:wheel:-3)
                    if let Some(then) = dev::var("S1MP1E_THEN") {
                        for (at, what) in then.split(',').filter_map(|s| s.split_once(':')) {
                            if at.trim().parse::<u32>().ok() == Some(n) {
                                self.ui.debug_open(what);
                            }
                        }
                    }
                    if n == 120 {
                        self.ui.close_menu();
                        self.ui.close_sheet();
                    }
                    self.ui.advance(DT);
                    let scene = self.ui.frame(&mut r.fonts, &mut self.atlas);
                    let every = dev::var("S1MP1E_EVERY").and_then(|s| s.parse().ok()).unwrap_or(3u32);
                    // S1MP1E_CROP=x,y,w,h (px) and S1MP1E_FROM / S1MP1E_TO (frames): only that part, only those frames
                    let crop = dev::var("S1MP1E_CROP").and_then(|c| {
                        let v: Vec<u32> = c.split(',').filter_map(|x| x.trim().parse().ok()).collect();
                        (v.len() == 4).then(|| [v[0], v[1], v[2], v[3]])
                    });
                    let from = dev::var("S1MP1E_FROM").and_then(|s| s.parse().ok()).unwrap_or(0u32);
                    let to = dev::var("S1MP1E_TO").and_then(|s| s.parse().ok()).unwrap_or(u32::MAX);
                    if n % every == 0 && n >= from && n <= to {
                        let _ = std::fs::create_dir_all(&dir);
                        if let Err(e) = r.screenshot(&scene, &self.atlas, &dir.join(format!("s{n:04}.png")), crop) {
                            return self.fail(el, e);
                        }
                    }
                    self.seq = Some((dir, n + 1));
                    if t >= 1.8 {
                        el.exit();
                        return;
                    }
                    window.request_redraw();
                    return;
                }
                let now = Instant::now();
                // like UIKit's display link: one frame's time, never a jump after an idle stretch or a stall
                let dt = self.last.map_or(1.0 / 120.0, |l| (now - l).as_secs_f32()).min(1.0 / 30.0);
                self.last = Some(now);
                if self.shot.is_some() {
                    // settle every spring before the screenshot
                    for _ in 0..90 {
                        self.ui.advance(1.0 / 60.0);
                    }
                } else {
                    self.ui.advance(dt);
                }
                let Some(r) = self.renderer.as_mut() else { return };
                let scene = self.ui.frame(&mut r.fonts, &mut self.atlas);
                self.frames += 1;
                if self.frames == 1 && self.shot.is_some() {
                    if let Some(what) = dev::var("S1MP1E_OPEN") {
                        self.ui.debug_open(&what);
                    }
                }
                if let Some(path) = self.shot.clone() {
                    if self.frames >= 4 {
                        if let Err(e) = r.screenshot(&scene, &self.atlas, &path, None) {
                            return self.fail(el, e);
                        }
                        el.exit();
                        return;
                    }
                }
                let shown = r.render(&scene, &self.atlas);
                let software = r.software();
                let minimized = window.is_minimized() == Some(true);
                match shown {
                    Ok(true) => self.unshown_since = None,
                    // a frame the window could not take just now (the GPU still busy, minimised, the surface made
                    // again) is tried again; when none comes for long, this GPU will not draw the window
                    Ok(false) if !minimized => {
                        let since = *self.unshown_since.get_or_insert(now);
                        if !software && since.elapsed().as_secs_f32() > UNSHOWN_LIMIT {
                            return self.fall_back(el, &window, anyhow::anyhow!("{UNSHOWN_LIMIT} 秒都沒有畫面可以顯示"));
                        }
                        window.request_redraw();
                    }
                    Ok(false) => self.unshown_since = None,
                    Err(e) => return self.fall_back(el, &window, e),
                }
                self.flush(el, &window);
                if minimized {
                    // nothing to show until it is restored (Resized asks for a frame then)
                    self.last = None;
                    return;
                }
                let t = self.started.elapsed().as_secs_f32();
                let mut again = self.shot.is_some() || self.ui.animating();
                if let Some(limit) = self.exit_after {
                    if t >= limit {
                        el.exit();
                        return;
                    }
                    again = true;
                }
                if again {
                    window.request_redraw();
                } else {
                    self.last = None;
                }
            }
            _ => {}
        }
    }
}

impl App {
    /// The last CursorMoved position (winit sends one before every click inside the window).
    fn ui_pointer(&self) -> [f32; 2] {
        self.ui.pointer()
    }
}

/// The title bar follows the UI's appearance (DWMWA_USE_IMMERSIVE_DARK_MODE).
fn set_title_bar(window: &Window, dark: bool) {
    use winit::raw_window_handle::{HasWindowHandle, RawWindowHandle};
    if let Ok(h) = window.window_handle() {
        if let RawWindowHandle::Win32(w) = h.as_raw() {
            platform::title_bar_dark(w.hwnd.get(), dark);
        }
    }
}

/// The background picture: built into the executable (it cannot go missing), or S1MP1E_BG in a devtools build.
fn background() -> Result<image::RgbaImage> {
    if let Some(p) = dev::var("S1MP1E_BG") {
        return Ok(image::open(&p).with_context(|| format!("open {p}"))?.to_rgba8());
    }
    Ok(image::load_from_memory(include_bytes!("../assets/background.jpg")).context("背景圖片損毀")?.to_rgba8())
}

/// Write a crash report (redacted) next to the launcher's logs; the newest five are kept. Returns where it went.
fn write_crash_log(text: &str) -> Option<PathBuf> {
    let dir = core::paths::DataDir::system().logs();
    std::fs::create_dir_all(&dir).ok()?;
    let path = dir.join(format!("crash-{}.txt", core::util::now_secs()));
    std::fs::write(&path, core::redact::redact(text)).ok()?;
    let mut old: Vec<PathBuf> = std::fs::read_dir(&dir)
        .ok()?
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.file_name().is_some_and(|n| n.to_string_lossy().starts_with("crash-")))
        .collect();
    old.sort();
    for p in old.iter().rev().skip(5) {
        let _ = std::fs::remove_file(p);
    }
    Some(path)
}

/// Tell the player the launcher has to close (a devtools run only logs, so automated runs never block on a dialog).
fn tell_fatal(what: &str, log: Option<&std::path::Path>) {
    if cfg!(feature = "devtools") {
        return;
    }
    let mut text = format!("S1mp1e 遇到無法繼續的錯誤，需要關閉。\n\n{}", core::redact::redact(what));
    if let Some(p) = log {
        text.push_str(&format!("\n\n詳細記錄：{}", p.display()));
    }
    platform::fatal(&text);
}

/// Every panic is written to a crash log. One on the UI or core thread also tells the player and ends the launcher
/// (nothing can work after it); one in a background task only fails that task (the engine recovers, `spawn_or`).
fn install_panic_hook() {
    std::panic::set_hook(Box::new(|info| {
        let name = std::thread::current().name().unwrap_or("?").to_string();
        let msg = info.payload_as_str().unwrap_or("panic").to_string();
        let at = info.location().map(|l| format!("{}:{}", l.file(), l.line())).unwrap_or_default();
        let log = write_crash_log(&format!("S1mp1e {} panicked on thread {name}\n{msg}\nat {at}\n", env!("CARGO_PKG_VERSION")));
        if matches!(name.as_str(), "main" | "core" | "core-commands") {
            tell_fatal(&msg, log.as_deref());
            std::process::exit(1);
        }
    }));
}

/// The S1mp1e app icon for the title bar and task bar.
fn app_icon() -> Option<winit::window::Icon> {
    let img = image::load_from_memory(include_bytes!("../assets/icon.png")).ok()?.to_rgba8();
    let (w, h) = img.dimensions();
    winit::window::Icon::from_rgba(img.into_raw(), w, h).ok()
}

/// A sample snapshot for UI work without the core (S1MP1E_FAKE / screenshots).
fn fake_snapshot() -> core::Snapshot {
    use core::*;
    let mut s = Snapshot::default();
    // exactly the versions S1mp1e has a glass mod for (the core's table), a few of them installed
    for v in core::versions::SUPPORTED {
        let installed = matches!(v.mc, "26.3" | "26.2" | "1.21.1" | "1.8.9");
        s.versions.push(VersionInfo { id: v.mc.into(), loader: v.loader, installed, glass: true });
    }
    s.accounts = vec![
        AccountInfo { id: "a".into(), name: "Steve".into(), kind: AccountKind::Microsoft, active: true, needs_login: false },
        AccountInfo { id: "offline:Alex".into(), name: "Alex".into(), kind: AccountKind::Offline, active: false, needs_login: false },
    ];
    let day = 86_400;
    let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
    s.mods = vec![
        ModInfo {
            file: "glass-26.3.jar".into(),
            name: "液態玻璃".into(),
            version: "26.3".into(),
            source: ModSource::Glass,
            origin: ModOrigin::Launcher,
            enabled: true,
            required: true,
            loads: true,
            size: 3_400_000,
            added: now - 2 * day,
            ..Default::default()
        },
        ModInfo {
            file: "fabric-api-0.168.0.jar".into(),
            name: "Fabric API".into(),
            version: "0.168.0".into(),
            source: ModSource::Recommended,
            origin: ModOrigin::Launcher,
            enabled: true,
            required: true,
            loads: true,
            project: Some("P7dR8mSH".into()),
            update: Some("0.169.1".into()),
            size: 2_100_000,
            added: now - 9 * day,
            ..Default::default()
        },
        ModInfo {
            file: "sodium-0.9.3.jar".into(),
            name: "Sodium".into(),
            version: "0.9.3".into(),
            source: ModSource::Recommended,
            origin: ModOrigin::Launcher,
            enabled: true,
            loads: true,
            project: Some("AANobbMI".into()),
            locked: Some("液態玻璃只支援 0.9.3".into()),
            rollback: Some("0.9.2".into()),
            size: 1_200_000,
            added: now - 9 * day,
            ..Default::default()
        },
        ModInfo {
            file: "lithium-0.26.4.jar.disabled".into(),
            name: "Lithium".into(),
            version: "0.26.4".into(),
            source: ModSource::Recommended,
            origin: ModOrigin::Launcher,
            enabled: false,
            note: Some("已停用".into()),
            size: 800_000,
            added: now - 9 * day,
            ..Default::default()
        },
        ModInfo {
            file: "xaeros-minimap.jar".into(),
            name: "Xaero's Minimap".into(),
            version: "25.2.10".into(),
            origin: ModOrigin::Modrinth,
            enabled: true,
            loads: true,
            project: Some("1bokaNcj".into()),
            update: Some("25.3.0".into()),
            size: 1_900_000,
            added: now - 3600,
            ..Default::default()
        },
        ModInfo {
            file: "my-hud.jar".into(),
            name: "my-hud".into(),
            version: "1.0".into(),
            origin: ModOrigin::Manual,
            enabled: true,
            loads: true,
            note: Some("「my-hud」需要「cloth-config」，但沒有安裝".into()),
            problems: vec!["「my-hud」需要「cloth-config」，但沒有安裝".into()],
            size: 64_000,
            added: now - 40 * day,
            ..Default::default()
        },
    ];
    s.max_memory_mb = 31 * 1024;
    s.play_time.insert("26.3".into(), 12 * 3600 + 5 * 60);
    s.game_dir = PathBuf::from(r"C:\Users\Player\AppData\Roaming\.minecraft");
    s
}

fn main() {
    install_panic_hook();
    if let Err(e) = run() {
        let what = format!("{e:#}");
        let log = write_crash_log(&format!("S1mp1e {} could not run\n{what}\n", env!("CARGO_PKG_VERSION")));
        tell_fatal(&what, log.as_deref());
        std::process::exit(1);
    }
}

fn run() -> Result<()> {
    let shot = dev::var("S1MP1E_SHOT").map(PathBuf::from);
    let mut script = None;
    let mut selected = dev::var("S1MP1E_PAGE").and_then(|s| s.parse().ok()).unwrap_or(0usize).min(4);
    if let (Some(name), Some(dir)) = (dev::var("S1MP1E_SCRIPT"), dev::var("S1MP1E_RECORD")) {
        let dir = PathBuf::from(dir);
        std::fs::create_dir_all(&dir).with_context(|| format!("create {}", dir.display()))?;
        let (s, sel) = Script::new(&name, dir).with_context(|| format!("unknown script {name}"))?;
        selected = sel;
        script = Some(s);
    }
    // under Redirection Guard (started by an installer): start again through Explorer, so the game does not inherit it
    if shot.is_none() && script.is_none() && platform::relaunched_outside_redirection_guard() {
        return Ok(());
    }
    // one launcher at a time (test runs, S1MP1E_MULTI=1, may start next to a real one)
    let seq = dev::on("S1MP1E_SEQ");
    let _instance = if shot.is_none() && script.is_none() && !seq && !dev::on("S1MP1E_MULTI") {
        match platform::single_instance() {
            Some(i) => Some(i),
            None => return Ok(()),
        }
    } else {
        None
    };
    let background = background()?;
    let event_loop = EventLoop::<UserEvent>::with_user_event().build()?;
    event_loop.set_control_flow(ControlFlow::Wait);
    let mut ui = ui::Ui::new(selected);
    if dev::on("S1MP1E_FAKE") || shot.is_some() || script.is_some() || seq {
        ui.snap = fake_snapshot();
        // test hooks for the appearance
        if dev::on("S1MP1E_LIGHT") {
            ui.snap.settings.appearance = core::Appearance::Light;
        } else if dev::on("S1MP1E_DARK") {
            ui.snap.settings.appearance = core::Appearance::Dark;
        }
    }
    let mut app = App {
        window: None,
        renderer: None,
        background: Some(background),
        atlas: IconAtlas::new(),
        ui,
        core: None,
        proxy: event_loop.create_proxy(),
        started: Instant::now(),
        frames: 0,
        shot,
        exit_after: dev::var("S1MP1E_EXIT_AFTER").and_then(|s| s.parse().ok()),
        error: None,
        last: None,
        ctrl: false,
        script,
        exit_when_idle: false,
        ime_on: false,
        title_dark: None,
        seq: dev::var("S1MP1E_SEQ").map(|d| (PathBuf::from(d), 0)),
        gesture_from: None,
        title_press: None,
        edge: None,
        unshown_since: None,
        notes: Vec::new(),
    };
    event_loop.run_app(&mut app)?;
    if let Some(e) = app.error {
        return Err(e);
    }
    Ok(())
}
