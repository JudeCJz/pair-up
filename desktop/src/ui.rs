//! Native PairUp desktop GUI built with `eframe` / `egui`.
//! Matches the PairUp Hub & Android design system (`#000000` / `#141414` / `#E8372C`).

use crate::{chat, config, qr, tray, update, Shared};
use eframe::egui::{
    self, Color32, ColorImage, CornerRadius, FontFamily, Margin, Pos2, Rect, RichText, Stroke,
    TextureHandle, Vec2, ViewportCommand,
};
use std::sync::atomic::{AtomicBool, AtomicU8, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
#[repr(u8)]
pub enum Tab {
    Chat = 0,
    Pair = 1,
    Settings = 2,
}

impl Tab {
    fn from_u8(v: u8) -> Self {
        match v {
            1 => Tab::Pair,
            2 => Tab::Settings,
            _ => Tab::Chat,
        }
    }
}

static EGUI_CTX: OnceLock<egui::Context> = OnceLock::new();
static SHOW_PENDING: AtomicBool = AtomicBool::new(false);
static QUIT_REQUESTED: AtomicBool = AtomicBool::new(false);
static TARGET_TAB: AtomicU8 = AtomicU8::new(0);

/// Shows and focuses the native PairUp window on the given tab (safe to call from any thread).
pub fn show(tab: Tab) {
    TARGET_TAB.store(tab as u8, Ordering::Release);
    SHOW_PENDING.store(true, Ordering::Release);
    unsafe {
        use windows_sys::Win32::UI::WindowsAndMessaging::{
            FindWindowW, IsIconic, PostMessageW, SetForegroundWindow, ShowWindow, SW_RESTORE,
            SW_SHOW, WM_NULL,
        };
        let title: Vec<u16> = "PairUp Hub\0".encode_utf16().collect();
        let hwnd = FindWindowW(std::ptr::null(), title.as_ptr());
        if !hwnd.is_null() {
            if IsIconic(hwnd) != 0 {
                ShowWindow(hwnd, SW_RESTORE);
            } else {
                ShowWindow(hwnd, SW_SHOW);
            }
            SetForegroundWindow(hwnd);
            PostMessageW(hwnd, WM_NULL, 0, 0);
        }
    }
    if let Some(ctx) = EGUI_CTX.get() {
        ctx.send_viewport_cmd(ViewportCommand::Visible(true));
        ctx.send_viewport_cmd(ViewportCommand::Minimized(false));
        ctx.send_viewport_cmd(ViewportCommand::Focus);
        ctx.request_repaint();
    }
}

/// Closes the native window and exits `eframe::run_native` (safe to call from any thread).
pub fn quit() {
    QUIT_REQUESTED.store(true, Ordering::Release);
    if let Some(ctx) = EGUI_CTX.get() {
        ctx.send_viewport_cmd(ViewportCommand::Visible(true));
        ctx.send_viewport_cmd(ViewportCommand::Close);
        ctx.request_repaint();
    }
}

pub fn run(shared: Arc<Mutex<Shared>>, start_visible: bool, start_tab: Tab) {
    let mut viewport = egui::ViewportBuilder::default()
        .with_title("PairUp Hub")
        .with_decorations(false)
        .with_resizable(true)
        .with_inner_size([1020.0, 680.0])
        .with_min_inner_size([680.0, 480.0])
        .with_visible(start_visible);
    if let Some((rgba, width, height)) = decode_app_icon() {
        viewport = viewport.with_icon(Arc::new(egui::IconData { rgba, width, height }));
    }
    let options = eframe::NativeOptions {
        viewport,
        ..Default::default()
    };

    let _ = eframe::run_native(
        "PairUp Hub",
        options,
        Box::new(move |cc| {
            let _ = EGUI_CTX.set(cc.egui_ctx.clone());
            apply_theme(&cc.egui_ctx, true);
            Ok(Box::new(PairUpApp::new(shared, &cc.egui_ctx, start_tab)))
        }),
    );
}

#[derive(Clone, Copy)]
struct Palette {
    bg: Color32,
    card: Color32,
    raised: Color32,
    line: Color32,
    ink: Color32,
    muted: Color32,
    red: Color32,
    mine: Color32,
    ok: Color32,
    hi: Color32,
    lo: Color32,
}

fn palette(dark: bool) -> Palette {
    if dark {
        Palette {
            bg: Color32::from_rgb(0x1A, 0x1B, 0x1E),
            card: Color32::from_rgb(0x25, 0x28, 0x2E),
            raised: Color32::from_rgb(0x2D, 0x31, 0x38),
            line: Color32::from_rgb(0x2B, 0x2E, 0x36),
            ink: Color32::from_rgb(0xF2, 0xF3, 0xF5),
            muted: Color32::from_rgb(0xA0, 0xA4, 0xAB),
            red: Color32::from_rgb(0xFF, 0x2E, 0x2E),
            mine: Color32::from_rgb(0x38, 0x1E, 0x21),
            ok: Color32::from_rgb(0x35, 0xC4, 0x6A),
            hi: Color32::from_rgba_unmultiplied(255, 255, 255, 16),
            lo: Color32::from_rgba_unmultiplied(0, 0, 0, 75),
        }
    } else {
        Palette {
            bg: Color32::from_rgb(0xEE, 0xF0, 0xF4),
            card: Color32::from_rgb(0xF7, 0xF8, 0xFA),
            raised: Color32::from_rgb(0xE4, 0xE6, 0xEB),
            line: Color32::from_rgb(0xD5, 0xD8, 0xE0),
            ink: Color32::from_rgb(0x1A, 0x1B, 0x1E),
            muted: Color32::from_rgb(0x62, 0x66, 0x6F),
            red: Color32::from_rgb(0xE5, 0x28, 0x28),
            mine: Color32::from_rgb(0xFD, 0xE8, 0xE8),
            ok: Color32::from_rgb(0x16, 0xA3, 0x4A),
            hi: Color32::from_rgba_unmultiplied(255, 255, 255, 200),
            lo: Color32::from_rgba_unmultiplied(166, 175, 195, 90),
        }
    }
}

fn apply_theme(ctx: &egui::Context, dark: bool) {
    let p = palette(dark);
    let mut visuals = if dark { egui::Visuals::dark() } else { egui::Visuals::light() };
    visuals.panel_fill = p.bg;
    visuals.window_fill = p.card;
    visuals.extreme_bg_color = p.bg;
    visuals.faint_bg_color = p.card;
    visuals.selection.bg_fill = p.red;
    visuals.selection.stroke = Stroke::new(1.0_f32, Color32::WHITE);
    visuals.widgets.noninteractive.bg_fill = p.card;
    visuals.widgets.noninteractive.bg_stroke = Stroke::new(1.0_f32, p.line);
    visuals.widgets.noninteractive.fg_stroke = Stroke::new(1.0_f32, p.ink);
    visuals.widgets.inactive.bg_fill = p.raised;
    visuals.widgets.inactive.bg_stroke = Stroke::new(1.0_f32, p.line);
    visuals.widgets.inactive.fg_stroke = Stroke::new(1.0_f32, p.ink);
    visuals.widgets.hovered.bg_fill = p.raised;
    visuals.widgets.hovered.bg_stroke = Stroke::new(1.0_f32, p.red);
    visuals.widgets.active.bg_fill = p.red;
    visuals.widgets.active.fg_stroke = Stroke::new(1.0_f32, Color32::WHITE);
    ctx.set_visuals(visuals);
}

struct PairUpApp {
    shared: Arc<Mutex<Shared>>,
    tab: Tab,
    dark: bool,
    draft: String,
    relay_input: String,
    relay_loaded: bool,
    qr_tex: Option<TextureHandle>,
    logo_tex: Option<TextureHandle>,
    img_cache: std::collections::HashMap<u64, Option<TextureHandle>>,
    lightbox_id: Option<u64>,
    status_toast: String,
    toast_until: Option<std::time::Instant>,
}

impl PairUpApp {
    fn new(shared: Arc<Mutex<Shared>>, ctx: &egui::Context, start_tab: Tab) -> Self {
        let logo_tex = decode_app_icon().map(|(rgba, w, h)| {
            let img = ColorImage::from_rgba_unmultiplied([w as usize, h as usize], &rgba);
            ctx.load_texture("pairup-logo", img, egui::TextureOptions::LINEAR)
        });
        Self {
            shared,
            tab: start_tab,
            dark: true,
            draft: String::new(),
            relay_input: String::new(),
            relay_loaded: false,
            qr_tex: None,
            logo_tex,
            img_cache: std::collections::HashMap::new(),
            lightbox_id: None,
            status_toast: String::new(),
            toast_until: None,
        }
    }

    fn toast(&mut self, msg: impl Into<String>) {
        self.status_toast = msg.into();
        self.toast_until = Some(std::time::Instant::now() + std::time::Duration::from_secs(3));
    }

    fn chat_image(&mut self, ctx: &egui::Context, m: &chat::Msg) -> Option<TextureHandle> {
        if let Some(cached) = self.img_cache.get(&m.id) {
            return cached.clone();
        }
        let tex = chat::file_path(m)
            .and_then(|p| std::fs::read(p).ok())
            .and_then(|bytes| image::load_from_memory(&bytes).ok())
            .map(|img| {
                let rgba = img.to_rgba8();
                let (w, h) = rgba.dimensions();
                let color_img = ColorImage::from_rgba_unmultiplied([w as usize, h as usize], rgba.as_raw());
                ctx.load_texture(format!("chat-img-{}", m.id), color_img, egui::TextureOptions::LINEAR)
            });
        self.img_cache.insert(m.id, tex.clone());
        tex
    }

    fn refresh_qr(&mut self, ctx: &egui::Context) {
        let url = qr::new_link(&self.shared);
        if let Some(img) = build_qr_image(&url, 6) {
            self.qr_tex = Some(ctx.load_texture("pairup-qr", img, egui::TextureOptions::NEAREST));
        }
    }
}

impl eframe::App for PairUpApp {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        if QUIT_REQUESTED.load(Ordering::Acquire) {
            ctx.send_viewport_cmd(ViewportCommand::Close);
            return;
        }
        if ctx.input(|i| i.viewport().close_requested()) {
            ctx.send_viewport_cmd(ViewportCommand::CancelClose);
            ctx.send_viewport_cmd(ViewportCommand::Visible(false));
        }
        if SHOW_PENDING.swap(false, Ordering::AcqRel) {
            self.tab = Tab::from_u8(TARGET_TAB.load(Ordering::Acquire));
            if self.tab == Tab::Pair && self.qr_tex.is_none() {
                self.refresh_qr(ctx);
            }
        }

        let dropped: Vec<_> = ctx.input(|i| i.raw.dropped_files.iter().filter_map(|f| f.path.clone()).collect());
        for path in dropped {
            let _ = chat::add_local_file("pc", &chat::pc_name(), &path, "", None);
        }

        let p = palette(self.dark);
        handle_edge_resize(ctx);

        // Antigravity-style custom titlebar
        let is_max = ctx.input(|i| i.viewport().maximized.unwrap_or(false));
        egui::TopBottomPanel::top("custom_titlebar")
            .exact_height(36.0)
            .frame(egui::Frame::NONE.fill(p.card).stroke(Stroke::new(1.0_f32, p.line)))
            .show(ctx, |ui| {
                let rect = ui.max_rect();
                let drag_rect = Rect::from_min_max(rect.min, Pos2::new(rect.right() - 138.0, rect.bottom()));
                let drag_resp = ui.interact(drag_rect, ui.id().with("title_drag"), egui::Sense::click_and_drag());
                if drag_resp.drag_started() {
                    ctx.send_viewport_cmd(ViewportCommand::StartDrag);
                }
                if drag_resp.double_clicked() {
                    ctx.send_viewport_cmd(ViewportCommand::Maximized(!is_max));
                }

                ui.horizontal_centered(|ui| {
                    ui.add_space(12.0);
                    if let Some(tex) = &self.logo_tex {
                        ui.image((tex.id(), Vec2::splat(16.0)));
                        ui.add_space(6.0);
                    }
                    ui.label(RichText::new("PairUp").size(12.5).color(p.muted));

                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        ui.spacing_mut().item_spacing.x = 0.0;
                        if titlebar_btn(ui, p, true, |painter, c, col| {
                            let s = Stroke::new(1.3_f32, col);
                            painter.line_segment([Pos2::new(c.x - 4.5, c.y - 4.5), Pos2::new(c.x + 4.5, c.y + 4.5)], s);
                            painter.line_segment([Pos2::new(c.x + 4.5, c.y - 4.5), Pos2::new(c.x - 4.5, c.y + 4.5)], s);
                        }).clicked() {
                            ctx.send_viewport_cmd(ViewportCommand::Visible(false));
                        }
                        if titlebar_btn(ui, p, false, |painter, c, col| {
                            let s = Stroke::new(1.3_f32, col);
                            if is_max {
                                let back = Rect::from_center_size(Pos2::new(c.x + 1.5, c.y - 1.5), Vec2::splat(7.5));
                                painter.rect_stroke(back, CornerRadius::same(2), s, egui::StrokeKind::Middle);
                                let front = Rect::from_center_size(Pos2::new(c.x - 1.5, c.y + 1.5), Vec2::splat(7.5));
                                painter.rect_filled(front, CornerRadius::same(2), p.card);
                                painter.rect_stroke(front, CornerRadius::same(2), s, egui::StrokeKind::Middle);
                            } else {
                                let r = Rect::from_center_size(c, Vec2::splat(9.0));
                                painter.rect_stroke(r, CornerRadius::same(2), s, egui::StrokeKind::Middle);
                            }
                        }).clicked() {
                            ctx.send_viewport_cmd(ViewportCommand::Maximized(!is_max));
                        }
                        if titlebar_btn(ui, p, false, |painter, c, col| {
                            let s = Stroke::new(1.3_f32, col);
                            painter.line_segment([Pos2::new(c.x - 5.0, c.y), Pos2::new(c.x + 5.0, c.y)], s);
                        }).clicked() {
                            ctx.send_viewport_cmd(ViewportCommand::Minimized(true));
                        }
                    });
                });
            });
        if let Some(until) = self.toast_until {
            if std::time::Instant::now() >= until {
                self.status_toast.clear();
                self.toast_until = None;
            }
        }
        let (connected, pin, devices, cfg_snap, gamepad_ok, qr_paired) = {
            let mut s = self.shared.lock().unwrap();
            if !self.relay_loaded {
                self.relay_input = s.cfg.relay_url.clone();
                self.relay_loaded = true;
            }
            let paired_now = s.qr_paired;
            if paired_now {
                s.qr_paired = false;
            }
            let mut seen_names = std::collections::HashSet::new();
            let mut dedup_devices: Vec<String> = Vec::new();
            for d in s.cfg.devices.iter().rev() {
                if seen_names.insert(config::normalize_device_name(&d.name)) {
                    dedup_devices.push(d.name.clone());
                }
            }
            dedup_devices.reverse();
            (
                s.connected.clone(),
                s.cfg.pin.clone(),
                dedup_devices,
                (
                    s.cfg.files_allowed,
                    s.cfg.power_allowed,
                    s.cfg.mic_allowed,
                    s.cfg.notify_allowed,
                    s.cfg.relay_enabled,
                    s.cfg.relay_id.clone(),
                    s.cfg.auto_update,
                    s.cfg.ai_mode,
                ),
                s.gamepad_ok,
                paired_now,
            )
        };
        if qr_paired {
            self.refresh_qr(ctx);
            self.toast("Phone paired!");
        }

        // Sidebar
        egui::SidePanel::left("sidebar")
            .resizable(false)
            .exact_width(232.0)
            .frame(egui::Frame::NONE.fill(p.card).inner_margin(Margin::symmetric(12, 14)).stroke(Stroke::new(1.0_f32, p.line)))
            .show(ctx, |ui| {
                ui.add_space(4.0);

                for (t, label) in [(Tab::Chat, "Chat & Files"), (Tab::Pair, "Pair Phone"), (Tab::Settings, "Settings & Controls")] {
                    if nav_item(ui, p, t, label, self.tab == t).clicked() {
                        self.tab = t;
                        if t == Tab::Pair && self.qr_tex.is_none() {
                            self.refresh_qr(ctx);
                        }
                    }
                    ui.add_space(4.0);
                }

                ui.with_layout(egui::Layout::bottom_up(egui::Align::LEFT), |ui| {
                    ui.horizontal(|ui| {
                        let (rect, resp) = ui.allocate_exact_size(Vec2::splat(36.0), egui::Sense::click());
                        let fill = if resp.hovered() { p.raised } else { p.bg };
                        draw_neu_rect(ui.painter(), rect, 10.0, fill, p.line, p.hi, p.lo);
                        let icon_col = if resp.hovered() { p.ink } else { p.muted };
                        if self.dark {
                            draw_sun_icon(ui.painter(), rect.center(), icon_col);
                        } else {
                            draw_moon_icon(ui.painter(), rect.center(), icon_col);
                        }
                        let tip = if self.dark { "Switch to light theme" } else { "Switch to dark theme" };
                        if resp.on_hover_text(tip).clicked() {
                            self.dark = !self.dark;
                            apply_theme(ctx, self.dark);
                        }
                    });
                    ui.add_space(8.0);
                    egui::Frame::NONE
                        .fill(p.bg)
                        .stroke(Stroke::new(1.0_f32, p.line))
                        .corner_radius(10.0)
                        .inner_margin(Margin::symmetric(12, 10))
                        .show(ui, |ui| {
                            ui.set_width(ui.available_width());
                            ui.label(RichText::new("CONNECTION").font(egui::FontId::new(10.0, FontFamily::Monospace)).color(p.muted));
                            ui.add_space(2.0);
                            ui.horizontal(|ui| {
                                let (r, _) = ui.allocate_exact_size(Vec2::splat(8.0), egui::Sense::hover());
                                ui.painter().circle_filled(r.center(), 4.0, if connected.is_empty() { p.muted } else { p.ok });
                                let txt = if connected.is_empty() { "Waiting for phone".to_string() } else { connected.join(", ") };
                                ui.label(RichText::new(txt).size(13.0).color(p.ink));
                            });
                        });
                });
            });

        // Main Workspace
        egui::CentralPanel::default()
            .frame(egui::Frame::NONE.fill(p.bg))
            .show(ctx, |ui| {
                // Top Header Bar (54px)
                let title = match self.tab {
                    Tab::Chat => "Chat",
                    Tab::Pair => "Pair Phone",
                    Tab::Settings => "Settings & Controls",
                };
                egui::Frame::NONE
                    .fill(p.bg)
                    .stroke(Stroke::new(1.0_f32, p.line))
                    .inner_margin(Margin::symmetric(20, 14))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.horizontal(|ui| {
                            ui.label(RichText::new(title).strong().size(16.0).color(p.ink));
                        });
                    });

                match self.tab {
                    Tab::Chat => self.draw_chat(ui, ctx, p),
                    Tab::Pair => {
                        egui::Frame::NONE.inner_margin(24.0).show(ui, |ui| self.draw_pair(ui, ctx, p, &pin, &devices));
                    }
                    Tab::Settings => {
                        egui::Frame::NONE.inner_margin(24.0).show(ui, |ui| self.draw_settings(ui, p, cfg_snap, gamepad_ok));
                    }
                }
            });

        // Image Lightbox Overlay
        if let Some(lb_id) = self.lightbox_id {
            if ctx.input(|i| i.key_pressed(egui::Key::Escape)) {
                self.lightbox_id = None;
            } else if let Some(Some(tex)) = self.img_cache.get(&lb_id).cloned() {
                egui::Area::new(egui::Id::new("lightbox_overlay"))
                    .order(egui::Order::Foreground)
                    .fixed_pos(Pos2::ZERO)
                    .show(ctx, |ui| {
                        let screen = ctx.screen_rect();
                        let bg_resp = ui.allocate_rect(screen, egui::Sense::click());
                        ui.painter().rect_filled(screen, CornerRadius::ZERO, Color32::from_black_alpha(230));
                        let sz = tex.size_vec2();
                        let max_sz = screen.size() * 0.88;
                        let scale = (max_sz.x / sz.x).min(max_sz.y / sz.y).min(1.0);
                        let img_rect = Rect::from_center_size(screen.center(), sz * scale);
                        ui.put(img_rect, egui::Image::new((tex.id(), sz * scale)));
                        if bg_resp.clicked() {
                            self.lightbox_id = None;
                        }
                    });
            }
        }

        ctx.request_repaint_after(std::time::Duration::from_millis(500));
    }
}

impl PairUpApp {
    fn draw_chat(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, p: Palette) {
        let composer_h = 112.0_f32;
        let list_h = (ui.available_height() - composer_h).max(120.0);
        let col_w = ui.available_width().min(740.0);

        // Centered message list
        egui::Frame::NONE.inner_margin(Margin::symmetric(20, 12)).show(ui, |ui| {
            ui.set_height(list_h - 24.0);
            let msgs = chat::list(0, 200);
            let scroll_h = ui.available_height().max(80.0);
            egui::ScrollArea::vertical()
                .auto_shrink([false, false])
                .min_scrolled_height(scroll_h)
                .max_height(scroll_h)
                .stick_to_bottom(true)
                .show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.vertical_centered(|ui| {
                        ui.allocate_ui_with_layout(Vec2::new(col_w, 0.0), egui::Layout::top_down(egui::Align::LEFT), |ui| {
                            ui.set_width(col_w);
                            if msgs.is_empty() {
                                ui.add_space((scroll_h * 0.40).max(20.0));
                                ui.vertical_centered(|ui| {
                                    ui.label(RichText::new("No messages yet. Write something, or drop a file here.").color(p.muted));
                                });
                            }
                            let mut prev_sender: Option<(String, String)> = None;
                            let total_msgs = msgs.len();
                            for (idx, m) in msgs.into_iter().enumerate() {
                                let mine = m.from == "pc";
                                let sender_key = (m.from.clone(), m.who.clone());
                                let is_first_in_stack = prev_sender.as_ref() != Some(&sender_key);
                                prev_sender = Some(sender_key);
                                if idx > 0 {
                                    ui.add_space(if is_first_in_stack { 10.0 } else { 3.0 });
                                }
                                let row_id = ui.make_persistent_id(("chat_row", m.id));
                                let prev_hover = ui.ctx().data(|d| d.get_temp::<bool>(row_id).unwrap_or(false));
                                let row_resp = ui.with_layout(
                                    if mine { egui::Layout::right_to_left(egui::Align::TOP) } else { egui::Layout::left_to_right(egui::Align::TOP) },
                                    |ui| {
                                        ui.vertical(|ui| {
                                            let align_layout = if mine { egui::Layout::right_to_left(egui::Align::Min) } else { egui::Layout::left_to_right(egui::Align::Min) };
                                            if is_first_in_stack {
                                                ui.with_layout(align_layout, |ui| {
                                                    ui.label(RichText::new(&m.who).size(11.5).color(p.muted));
                                                });
                                                ui.add_space(2.0);
                                            }
                                            let img_tex = if m.kind == "image" { self.chat_image(ctx, &m) } else { None };
                                            let bubble_fill = if mine { p.mine } else { p.card };
                                            let bubble_stroke = if mine { p.red } else { p.line };
                                            egui::Frame::NONE
                                                .fill(bubble_fill)
                                                .stroke(Stroke::new(1.0_f32, bubble_stroke))
                                                .corner_radius(12.0)
                                                .inner_margin(Margin::symmetric(12, 8))
                                                .show(ui, |ui| {
                                                    ui.set_max_width(480.0);
                                                    if let Some(tex) = img_tex {
                                                        let sz = tex.size_vec2();
                                                        let scale = (320.0 / sz.x).min(260.0 / sz.y).min(1.0);
                                                        if ui.add(egui::Image::new((tex.id(), sz * scale)).sense(egui::Sense::click())).clicked() {
                                                            self.lightbox_id = Some(m.id);
                                                        }
                                                    } else if !m.name.is_empty() {
                                                        let lbl = RichText::new(format!("{} ({} KB)", m.name, (m.size / 1024).max(1))).color(p.ink).underline();
                                                        if ui.add(egui::Button::new(lbl).frame(false)).clicked() {
                                                            if let Some(fp) = chat::file_path(&m) {
                                                                open_local_path(&fp);
                                                            }
                                                        }
                                                    }
                                                    if !m.text.is_empty() {
                                                        ui.label(RichText::new(&m.text).color(p.ink));
                                                    }
                                                    ui.add_space(2.0);
                                                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                                        ui.spacing_mut().item_spacing.x = 8.0;
                                                        ui.label(RichText::new(format_time_12h(m.ts)).size(10.5).color(p.muted));
                                                        if prev_hover {
                                                            if ui.add(egui::Button::new(RichText::new("Delete").size(10.5).color(p.red)).frame(false)).clicked() {
                                                                if chat::delete(m.id, |_| true) {
                                                                    self.img_cache.remove(&m.id);
                                                                }
                                                            }
                                                        }
                                                    });
                                                });
                                        });
                                    },
                                ).response;
                                let hovered = row_resp.hovered() || ui.rect_contains_pointer(row_resp.rect);
                                ui.ctx().data_mut(|d| d.insert_temp(row_id, hovered));
                                if idx + 1 == total_msgs {
                                    ui.add_space(4.0);
                                }
                            }
                        });
                    });
                });
        });

        // Centered floating composer card
        let card_w = (ui.available_width() - 40.0).min(740.0).max(260.0);
        ui.vertical_centered(|ui| {
            egui::Frame::NONE
                .fill(p.card)
                .stroke(Stroke::new(1.0_f32, p.line))
                .corner_radius(20.0)
                .inner_margin(Margin::symmetric(16, 12))
                .show(ui, |ui| {
                    ui.set_width(card_w - 32.0);
                    let resp = ui.add_sized(
                        [ui.available_width(), 30.0],
                        egui::TextEdit::singleline(&mut self.draft)
                            .frame(false)
                            .hint_text(RichText::new("Message your phone...").color(p.muted))
                            .vertical_align(egui::Align::Center),
                    );
                    ui.add_space(6.0);
                    ui.horizontal(|ui| {
                        if composer_ghost_btn(ui, p, draw_paperclip_icon, "Send a file").clicked() {
                            let ctx_clone = ctx.clone();
                            std::thread::spawn(move || {
                                for path in tray::pick_files(std::ptr::null_mut()) {
                                    let _ = chat::add_local_file("pc", &chat::pc_name(), &path, "", None);
                                }
                                ctx_clone.request_repaint();
                            });
                        }
                        if !self.status_toast.is_empty() {
                            ui.add_space(8.0);
                            ui.label(RichText::new(&self.status_toast).size(12.0).color(p.muted));
                        }
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            ui.spacing_mut().item_spacing.x = 8.0;
                            let enter = resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter));
                            let send_resp = composer_send_circle(ui, p);
                            if (send_resp.clicked() || enter) && !self.draft.trim().is_empty() {
                                let text = std::mem::take(&mut self.draft);
                                chat::add("pc", &chat::pc_name(), "text", text.trim(), None);
                                resp.request_focus();
                            } else if enter {
                                resp.request_focus();
                            }
                            if composer_ghost_btn(ui, p, draw_mic_icon, "Voice message (use phone or web mic)").clicked() {
                                self.toast("Tip: drop audio files or record from your phone");
                            }
                        });
                    });
                });
        });
        ui.add_space(14.0);
    }

    fn draw_pair(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, p: Palette, pin: &str, devices: &[String]) {
        let col_w = ui.available_width().min(780.0);
        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.vertical_centered(|ui| {
                ui.allocate_ui_with_layout(Vec2::new(col_w, 0.0), egui::Layout::top_down(egui::Align::LEFT), |ui| {
                    ui.set_width(col_w);
                    card_frame(ui, p, |ui| {
                ui.label(RichText::new("SCAN WITH PAIRUP ANDROID").font(egui::FontId::new(10.0, FontFamily::Monospace)).color(p.muted));
                ui.add_space(10.0);
                ui.horizontal(|ui| {
                    egui::Frame::NONE
                        .fill(Color32::from_rgb(0x14, 0x14, 0x14))
                        .stroke(Stroke::new(1.0_f32, p.line))
                        .corner_radius(12.0)
                        .inner_margin(10.0)
                        .show(ui, |ui| {
                            if let Some(tex) = &self.qr_tex {
                                ui.image((tex.id(), Vec2::splat(200.0)));
                            } else if ui.button("Load QR").clicked() {
                                self.refresh_qr(ctx);
                            }
                        });
                    ui.add_space(22.0);
                    ui.vertical(|ui| {
                        ui.label(RichText::new("4-DIGIT PIN").font(egui::FontId::new(10.0, FontFamily::Monospace)).color(p.muted));
                        ui.add_space(4.0);
                        let spaced_pin: String = pin.chars().map(|c| c.to_string()).collect::<Vec<_>>().join(" ");
                        ui.label(RichText::new(spaced_pin).font(egui::FontId::new(28.0, FontFamily::Monospace)).strong().color(p.red));
                        ui.add_space(8.0);
                        let ips = tray::local_ips();
                        ui.label(RichText::new(format!("LAN IPs: {}", if ips.is_empty() { "none".into() } else { ips.join(", ") })).size(12.5).color(p.muted));
                        ui.add_space(14.0);
                        ui.horizontal(|ui| {
                            if action_button(ui, p, true, "Refresh QR").clicked() {
                                self.refresh_qr(ctx);
                            }
                            if action_button(ui, p, false, "New PIN").clicked() {
                                let mut s = self.shared.lock().unwrap();
                                s.cfg.pin = config::new_pin();
                                s.cfg.save();
                            }
                            if action_button(ui, p, false, "Fix Firewall").clicked() {
                                let hwnd = crate::ui_hwnd();
                                if hwnd != 0 {
                                    tray::post_command(hwnd, tray::CMD_FIREWALL);
                                }
                            }
                        });
                    });
                });
            });

            ui.add_space(16.0);
            card_frame(ui, p, |ui| {
                ui.label(RichText::new("PAIRED PHONES").font(egui::FontId::new(10.0, FontFamily::Monospace)).color(p.muted));
                ui.add_space(8.0);
                if devices.is_empty() {
                    ui.label(RichText::new("No paired phones yet.").size(12.5).color(p.muted));
                } else {
                    ui.horizontal_wrapped(|ui| {
                        for name in devices {
                            egui::Frame::NONE
                                .fill(Color32::TRANSPARENT)
                                .stroke(Stroke::new(1.0_f32, p.ok))
                                .corner_radius(CornerRadius::same(255))
                                .inner_margin(Margin::symmetric(10, 4))
                                .show(ui, |ui| {
                                    ui.label(RichText::new(name).size(12.0).color(p.ok));
                                });
                        }
                    });
                }
                ui.add_space(10.0);
                if action_button(ui, p, false, "Forget All Phones").clicked() {
                    let mut s = self.shared.lock().unwrap();
                    s.cfg.devices.clear();
                    s.cfg.save();
                    s.revoke_all = true;
                }
            });
                });
            });
        });
    }

    fn draw_settings(
        &mut self,
        ui: &mut egui::Ui,
        p: Palette,
        (mut files_allowed, mut power_allowed, mut mic_allowed, mut notify_allowed, mut relay_enabled, relay_id, mut auto_update, mut ai_mode): (bool, bool, bool, bool, bool, String, bool, u8),
        gamepad_ok: bool,
    ) {
        let mut autostart = tray::autostart_enabled();
        let col_w = ui.available_width().min(780.0);
        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.vertical_centered(|ui| {
                ui.allocate_ui_with_layout(Vec2::new(col_w, 0.0), egui::Layout::top_down(egui::Align::LEFT), |ui| {
                    ui.set_width(col_w);
                    let mut changed = false;

            card_frame(ui, p, |ui| {
                ui.label(RichText::new("PERMISSIONS").font(egui::FontId::new(10.0, FontFamily::Monospace)).color(p.muted));
                changed |= toggle_row(ui, p, false, "Allow files, commands & terminal", "Let your phone browse files, run commands, and open terminal", &mut files_allowed);
                changed |= toggle_row(ui, p, true, "Allow power controls", "Lock, sleep, screen off, restart, and shut down from phone", &mut power_allowed);
                changed |= toggle_row(ui, p, true, "Allow microphone & speaker", "Use phone as PC mic or PC audio speaker", &mut mic_allowed);
            });

            ui.add_space(16.0);
            card_frame(ui, p, |ui| {
                ui.label(RichText::new("CONNECTIVITY & RELAY").font(egui::FontId::new(10.0, FontFamily::Monospace)).color(p.muted));
                changed |= toggle_row(ui, p, false, "Show phone notifications on PC", "Mirror incoming alerts as tray balloons", &mut notify_allowed);
                let relay_sub = if relay_id.is_empty() {
                    "Connect away from home via your Cloudflare Worker relay".to_string()
                } else {
                    format!("Room ID: {relay_id}")
                };
                changed |= toggle_row(ui, p, true, "Allow internet control (Relay)", &relay_sub, &mut relay_enabled);
                divider(ui, p);
                ui.horizontal(|ui| {
                    let input_w = (ui.available_width() - 130.0).max(160.0);
                    egui::Frame::NONE
                        .fill(p.bg)
                        .stroke(Stroke::new(1.0_f32, p.line))
                        .corner_radius(8.0)
                        .inner_margin(Margin::symmetric(10, 7))
                        .show(ui, |ui| {
                            ui.set_width(input_w - 20.0);
                            ui.add_sized([ui.available_width(), 20.0], egui::TextEdit::singleline(&mut self.relay_input).frame(false).hint_text("wss://your-relay.workers.dev"));
                        });
                    if action_button(ui, p, false, "Save Relay URL").clicked() {
                        let mut s = self.shared.lock().unwrap();
                        s.cfg.relay_url = config::normalize_relay_url(&self.relay_input);
                        if s.cfg.relay_url.is_empty() {
                            s.cfg.relay_enabled = false;
                        }
                        s.cfg.save();
                        drop(s);
                        self.toast("Relay URL saved");
                    }
                });
            });

            ui.add_space(16.0);
            card_frame(ui, p, |ui| {
                ui.label(RichText::new("AI & MCP ACCESS").font(egui::FontId::new(10.0, FontFamily::Monospace)).color(p.muted));
                ui.add_space(4.0);
                ui.horizontal(|ui| {
                    ui.vertical(|ui| {
                        ui.label(RichText::new("AI chat access mode").size(14.0).color(p.ink));
                        ui.label(RichText::new("Controls what AI tools can do over /mcp and --mcp").size(12.0).color(p.muted));
                    });
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        let cur_label = match ai_mode {
                            1 => "Read chat only",
                            2 => "Read and send",
                            _ => "Off",
                        };
                        ui.scope(|ui| {
                            let v = &mut ui.style_mut().visuals;
                            v.widgets.inactive.bg_fill = p.bg;
                            v.widgets.hovered.bg_fill = p.bg;
                            v.widgets.open.bg_fill = p.bg;
                            v.widgets.open.bg_stroke = Stroke::new(1.0_f32, p.red);
                            v.window_fill = p.card;
                            v.window_stroke = Stroke::new(1.0_f32, p.line);
                            v.selection.bg_fill = p.red;
                            v.selection.stroke = Stroke::new(1.0_f32, Color32::WHITE);
                            egui::ComboBox::from_id_salt("ai_mode_combo")
                                .selected_text(RichText::new(cur_label).color(p.ink))
                                .width(150.0)
                                .show_ui(ui, |ui| {
                                    for (m, lbl) in [(0u8, "Off"), (1u8, "Read chat only"), (2u8, "Read and send")] {
                                        let txt = RichText::new(lbl).color(if ai_mode == m { Color32::WHITE } else { p.ink });
                                        changed |= ui.selectable_value(&mut ai_mode, m, txt).changed();
                                    }
                                });
                        });
                    });
                });
                ui.add_space(8.0);
                if action_button(ui, p, false, "Copy Claude MCP Command").clicked() {
                    let exe = std::env::current_exe().map(|x| x.display().to_string()).unwrap_or_else(|_| "PairUp.exe".into());
                    crate::clip::set(&format!("claude mcp add pairup -- \"{exe}\" --mcp"));
                    self.toast("MCP command copied to clipboard");
                }
            });

            ui.add_space(16.0);
            card_frame(ui, p, |ui| {
                ui.label(RichText::new("SYSTEM & SECURITY").font(egui::FontId::new(10.0, FontFamily::Monospace)).color(p.muted));
                if toggle_row(ui, p, false, "Start with Windows", "Launch PairUp automatically on sign-in", &mut autostart) {
                    tray::set_autostart(autostart);
                }
                changed |= toggle_row(ui, p, true, "Update automatically", "Install new GitHub releases while idle", &mut auto_update);
                divider(ui, p);
                let lock_installed = crate::unlock::service_installed();
                let lock_sub = if lock_installed {
                    if crate::unlock::copy_is_current() { "Installed & current" } else { "Installed (update available)" }
                } else {
                    "Not installed"
                };
                ui.horizontal(|ui| {
                    ui.vertical(|ui| {
                        ui.label(RichText::new("Lock screen control service").size(14.0).color(p.ink));
                        ui.label(RichText::new(lock_sub).size(12.0).color(p.muted));
                    });
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if action_button(ui, p, false, "Remove").clicked() {
                            tray::post_command(crate::ui_hwnd(), tray::CMD_LOCKSCREEN_REMOVE);
                        }
                        if action_button(ui, p, false, "Install / Update").clicked() {
                            tray::post_command(crate::ui_hwnd(), tray::CMD_LOCKSCREEN);
                        }
                    });
                });
                divider(ui, p);
                ui.horizontal(|ui| {
                    ui.vertical(|ui| {
                        ui.label(RichText::new("Quick actions").size(14.0).color(p.ink));
                        ui.label(RichText::new(if gamepad_ok { "ViGEmBus gamepad driver ready" } else { "ViGEmBus gamepad driver not detected" }).size(12.0).color(p.muted));
                    });
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if action_button(ui, p, false, "Check Updates").clicked() {
                            update::check_now(self.shared.clone());
                            self.toast("Checking for updates…");
                        }
                        if action_button(ui, p, false, "Received Folder").clicked() {
                            tray::open_received();
                        }
                        if action_button(ui, p, false, "Send File...").clicked() {
                            tray::post_command(crate::ui_hwnd(), tray::CMD_SEND_FILE);
                        }
                    });
                });
                if !self.status_toast.is_empty() {
                    ui.add_space(6.0);
                    ui.label(RichText::new(&self.status_toast).size(12.0).color(p.ok));
                }
            });

            if changed {
                let mut toast_msg = None;
                {
                    let mut s = self.shared.lock().unwrap();
                    s.cfg.files_allowed = files_allowed;
                    s.cfg.power_allowed = power_allowed;
                    s.cfg.mic_allowed = mic_allowed;
                    s.cfg.notify_allowed = notify_allowed;
                    if relay_enabled && s.cfg.relay_url.is_empty() {
                        s.cfg.relay_enabled = false;
                        toast_msg = Some("Enter and save a Relay URL first");
                    } else {
                        s.cfg.relay_enabled = relay_enabled;
                    }
                    s.cfg.auto_update = auto_update;
                    s.cfg.ai_mode = ai_mode;
                    s.cfg.save();
                }
                if let Some(m) = toast_msg {
                    self.toast(m);
                }
                crate::notify_ui(crate::NOTIFY_REFRESH);
            }
                });
            });
        });
    }
}

fn titlebar_btn(
    ui: &mut egui::Ui,
    p: Palette,
    is_close: bool,
    draw_icon: impl FnOnce(&egui::Painter, Pos2, Color32),
) -> egui::Response {
    let (rect, resp) = ui.allocate_exact_size(Vec2::new(42.0, 32.0), egui::Sense::click());
    if resp.hovered() {
        let bg = if is_close { p.red } else { p.raised };
        ui.painter().rect_filled(rect.shrink(2.0), CornerRadius::same(8), bg);
    }
    let col = if resp.hovered() && is_close {
        Color32::WHITE
    } else if resp.hovered() {
        p.ink
    } else {
        p.muted
    };
    draw_icon(ui.painter(), rect.center(), col);
    resp
}

fn handle_edge_resize(ctx: &egui::Context) {
    let is_max = ctx.input(|i| i.viewport().maximized.unwrap_or(false));
    if is_max {
        return;
    }
    let rect = ctx.screen_rect();
    let Some(pos) = ctx.input(|i| i.pointer.hover_pos()) else { return };
    let m = 5.0_f32;
    let left = pos.x - rect.left() < m;
    let right = rect.right() - pos.x < m;
    let top = pos.y - rect.top() < m;
    let bottom = rect.bottom() - pos.y < m;
    let dir = match (left, right, top, bottom) {
        (true, _, true, _) => Some(egui::ResizeDirection::NorthWest),
        (_, true, true, _) => Some(egui::ResizeDirection::NorthEast),
        (true, _, _, true) => Some(egui::ResizeDirection::SouthWest),
        (_, true, _, true) => Some(egui::ResizeDirection::SouthEast),
        (true, _, _, _) => Some(egui::ResizeDirection::West),
        (_, true, _, _) => Some(egui::ResizeDirection::East),
        (_, _, true, _) => Some(egui::ResizeDirection::North),
        (_, _, _, true) => Some(egui::ResizeDirection::South),
        _ => None,
    };
    if let Some(d) = dir {
        ctx.set_cursor_icon(match d {
            egui::ResizeDirection::North | egui::ResizeDirection::South => egui::CursorIcon::ResizeVertical,
            egui::ResizeDirection::East | egui::ResizeDirection::West => egui::CursorIcon::ResizeHorizontal,
            egui::ResizeDirection::NorthWest | egui::ResizeDirection::SouthEast => egui::CursorIcon::ResizeNwSe,
            egui::ResizeDirection::NorthEast | egui::ResizeDirection::SouthWest => egui::CursorIcon::ResizeNeSw,
        });
        if ctx.input(|i| i.pointer.primary_pressed()) {
            ctx.send_viewport_cmd(ViewportCommand::BeginResize(d));
        }
    }
}

fn draw_neu_rect(
    painter: &egui::Painter,
    rect: Rect,
    radius: f32,
    fill: Color32,
    line: Color32,
    hi: Color32,
    lo: Color32,
) {
    let r = CornerRadius::same(radius.round() as u8);
    painter.rect_filled(rect.translate(Vec2::new(1.0, 2.0)), r, lo);
    painter.rect(rect, r, fill, Stroke::new(1.0_f32, line), egui::StrokeKind::Inside);
    let top_l = Pos2::new(rect.left() + radius * 0.6, rect.top() + 1.0);
    let top_r = Pos2::new(rect.right() - radius * 0.6, rect.top() + 1.0);
    if top_r.x > top_l.x {
        painter.line_segment([top_l, top_r], Stroke::new(1.0_f32, hi));
    }
}

fn nav_item(ui: &mut egui::Ui, p: Palette, tab: Tab, label: &str, active: bool) -> egui::Response {
    let (rect, resp) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 40.0), egui::Sense::click());
    if active {
        draw_neu_rect(ui.painter(), rect, 10.0, p.raised, p.line, p.hi, p.lo);
    } else if resp.hovered() {
        ui.painter().rect(rect, CornerRadius::same(10), p.raised, Stroke::NONE, egui::StrokeKind::Inside);
    }
    let icon_center = Pos2::new(rect.left() + 20.0, rect.center().y);
    let icon_col = if active { p.red } else if resp.hovered() { p.ink } else { p.muted };
    match tab {
        Tab::Chat => draw_chat_icon(ui.painter(), icon_center, icon_col),
        Tab::Pair => draw_phone_icon(ui.painter(), icon_center, icon_col),
        Tab::Settings => draw_sliders_icon(ui.painter(), icon_center, icon_col),
    }
    let text_color = if active || resp.hovered() { p.ink } else { p.muted };
    ui.painter().text(
        Pos2::new(rect.left() + 38.0, rect.center().y),
        egui::Align2::LEFT_CENTER,
        label,
        egui::FontId::proportional(14.0),
        text_color,
    );
    resp
}

fn card_frame(ui: &mut egui::Ui, p: Palette, body: impl FnOnce(&mut egui::Ui)) {
    let resp = egui::Frame::NONE
        .fill(p.card)
        .stroke(Stroke::new(1.0_f32, p.line))
        .corner_radius(14.0)
        .inner_margin(18.0)
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            body(ui);
        });
    let r = resp.response.rect;
    let top_l = Pos2::new(r.left() + 10.0, r.top() + 1.0);
    let top_r = Pos2::new(r.right() - 10.0, r.top() + 1.0);
    if top_r.x > top_l.x {
        ui.painter().line_segment([top_l, top_r], Stroke::new(1.0_f32, p.hi));
    }
}

fn divider(ui: &mut egui::Ui, p: Palette) {
    ui.add_space(6.0);
    let (rect, _) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 1.0), egui::Sense::hover());
    ui.painter().rect_filled(rect, CornerRadius::ZERO, p.line);
    ui.add_space(6.0);
}

fn toggle_row(ui: &mut egui::Ui, p: Palette, with_divider: bool, title: &str, subtitle: &str, val: &mut bool) -> bool {
    if with_divider {
        divider(ui, p);
    } else {
        ui.add_space(4.0);
    }
    let mut changed = false;
    ui.horizontal(|ui| {
        let max_text_w = (ui.available_width() - 58.0).max(120.0);
        ui.vertical(|ui| {
            ui.set_max_width(max_text_w);
            ui.label(RichText::new(title).size(14.0).color(p.ink));
            ui.label(RichText::new(subtitle).size(12.0).color(p.muted));
        });
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            if pill_switch(ui, p, val).clicked() {
                changed = true;
            }
        });
    });
    changed
}

fn pill_switch(ui: &mut egui::Ui, p: Palette, on: &mut bool) -> egui::Response {
    let (rect, resp) = ui.allocate_exact_size(Vec2::new(42.0, 24.0), egui::Sense::click());
    if resp.clicked() {
        *on = !*on;
    }
    let track_fill = if *on { p.red } else { p.bg };
    let track_stroke = Stroke::new(1.0_f32, if *on { p.red } else { p.line });
    ui.painter().rect(rect, CornerRadius::same(12), track_fill, track_stroke, egui::StrokeKind::Inside);
    let thumb_x = if *on { rect.right() - 12.0 } else { rect.left() + 12.0 };
    let thumb_c = Pos2::new(thumb_x, rect.center().y);
    ui.painter().circle_filled(thumb_c + Vec2::new(0.0, 1.0), 9.0, p.lo);
    let thumb_color = if *on { Color32::WHITE } else { p.ink };
    ui.painter().circle_filled(thumb_c, 9.0, thumb_color);
    resp
}

fn action_button(ui: &mut egui::Ui, p: Palette, primary: bool, label: &str) -> egui::Response {
    let fill = if primary { p.red } else { p.raised };
    let fg = if primary { Color32::WHITE } else { p.ink };
    let border = if primary { p.red } else { p.line };
    let btn = egui::Button::new(RichText::new(label).size(13.0).color(fg))
        .fill(fill)
        .stroke(Stroke::new(1.0_f32, border))
        .corner_radius(10.0)
        .min_size(Vec2::new(0.0, 36.0));
    ui.add(btn)
}

fn composer_ghost_btn(
    ui: &mut egui::Ui,
    p: Palette,
    draw_icon: fn(&egui::Painter, Pos2, Color32),
    tooltip: &str,
) -> egui::Response {
    let (rect, resp) = ui.allocate_exact_size(Vec2::splat(32.0_f32), egui::Sense::click());
    if resp.hovered() {
        ui.painter().circle_filled(rect.center(), 16.0, p.raised);
    }
    draw_icon(ui.painter(), rect.center(), if resp.hovered() { p.ink } else { p.muted });
    resp.on_hover_text(tooltip)
}

fn composer_send_circle(ui: &mut egui::Ui, p: Palette) -> egui::Response {
    let (rect, resp) = ui.allocate_exact_size(Vec2::splat(34.0_f32), egui::Sense::click());
    let fill = if resp.hovered() { p.red } else { p.red };
    ui.painter().circle_filled(rect.center(), 17.0, fill);
    draw_send_icon(ui.painter(), rect.center(), Color32::WHITE);
    resp.on_hover_text("Send")
}

fn draw_paperclip_icon(painter: &egui::Painter, c: Pos2, color: Color32) {
    let s = Stroke::new(1.7_f32, color);
    let sc = 20.0_f32 / 24.0_f32;
    let pt = |x: f32, y: f32| Pos2::new(c.x + (x - 12.0) * sc, c.y + (y - 12.0) * sc);
    let mut pts = Vec::new();
    let push_arc = |pts: &mut Vec<Pos2>, cx: f32, cy: f32, r: f32, a0: f32, a1: f32, steps: usize| {
        for i in 0..=steps {
            let t = i as f32 / steps as f32;
            let a = a0 + (a1 - a0) * t;
            pts.push(pt(cx + r * a.cos(), cy + r * a.sin()));
        }
    };
    let pi = std::f32::consts::PI;
    // Outer loop: (21.44, 11.05) -> (12.25, 20.24) -> bottom-left arc r=6 -> (3.76, 11.75) -> (12.33, 3.18)
    pts.push(pt(21.44, 11.05));
    push_arc(&mut pts, 8.005, 16.0, 6.0, 0.25 * pi, 1.25 * pi, 14);
    // Top-right arc r=4: from (12.33, 3.18) around (15.16, 6.01) to (18.0, 8.84)
    push_arc(&mut pts, 15.165, 6.01, 4.0, -0.75 * pi, 0.25 * pi, 12);
    // Inner bottom-left arc r=2: from (9.41, 17.41) around (8.0, 16.0) to (6.58, 14.58)
    push_arc(&mut pts, 8.0, 16.0, 2.0, 0.25 * pi, 1.25 * pi, 10);
    pts.push(pt(15.07, 6.10));
    painter.add(egui::epaint::PathShape::line(pts, s));
}

fn draw_mic_icon(painter: &egui::Painter, c: Pos2, color: Color32) {
    let s = Stroke::new(1.7_f32, color);
    let sc = 20.0_f32 / 24.0_f32;
    let pt = |x: f32, y: f32| Pos2::new(c.x + (x - 12.0) * sc, c.y + (y - 12.0) * sc);

    let capsule = Rect::from_min_max(pt(9.0, 2.0), pt(15.0, 14.0));
    painter.rect_stroke(capsule, CornerRadius::same(4), s, egui::StrokeKind::Middle);

    // Smooth U-shaped cradle: M19 10v1a7 7 0 0 1-14 0v-1
    let mut arc = vec![pt(19.0, 10.0)];
    let steps = 18;
    for i in 0..=steps {
        let a = (i as f32 / steps as f32) * std::f32::consts::PI; // 0 .. PI (right -> bottom -> left)
        arc.push(pt(12.0 + 7.0 * a.cos(), 11.0 + 7.0 * a.sin()));
    }
    arc.push(pt(5.0, 10.0));
    painter.add(egui::epaint::PathShape::line(arc, s));

    // Stem: M12 18v4
    painter.line_segment([pt(12.0, 18.0), pt(12.0, 22.0)], s);
}

fn draw_send_icon(painter: &egui::Painter, c: Pos2, color: Color32) {
    let s = Stroke::new(1.8_f32, color);
    let tip = Pos2::new(c.x + 7.0, c.y - 7.0);
    let left = Pos2::new(c.x - 7.0, c.y - 1.0);
    let mid = Pos2::new(c.x - 1.0, c.y + 1.0);
    let bottom = Pos2::new(c.x + 1.0, c.y + 7.0);
    painter.line_segment([tip, left], s);
    painter.line_segment([left, mid], s);
    painter.line_segment([mid, bottom], s);
    painter.line_segment([bottom, tip], s);
    painter.line_segment([tip, mid], s);
}

/// Lucide `sun` icon (24x24 viewBox scaled to 18px).
fn draw_sun_icon(painter: &egui::Painter, c: Pos2, color: Color32) {
    let s = Stroke::new(1.7_f32, color);
    let sc = 18.0_f32 / 24.0_f32;
    let pt = |x: f32, y: f32| Pos2::new(c.x + (x - 12.0) * sc, c.y + (y - 12.0) * sc);
    painter.circle_stroke(c, 4.0 * sc, s);
    for (x1, y1, x2, y2) in [
        (12.0, 2.0, 12.0, 4.0),
        (12.0, 20.0, 12.0, 22.0),
        (4.93, 4.93, 6.34, 6.34),
        (17.66, 17.66, 19.07, 19.07),
        (2.0, 12.0, 4.0, 12.0),
        (20.0, 12.0, 22.0, 12.0),
        (6.34, 17.66, 4.93, 19.07),
        (19.07, 4.93, 17.66, 6.34),
    ] {
        painter.line_segment([pt(x1, y1), pt(x2, y2)], s);
    }
}

/// Lucide `moon` icon (24x24 viewBox scaled to 18px).
fn draw_moon_icon(painter: &egui::Painter, c: Pos2, color: Color32) {
    let s = Stroke::new(1.7_f32, color);
    let sc = 18.0_f32 / 24.0_f32;
    let pt = |x: f32, y: f32| Pos2::new(c.x + (x - 12.0) * sc, c.y + (y - 12.0) * sc);
    let pi = std::f32::consts::PI;
    let mut pts = Vec::new();
    // Outer crescent arc: from top (12, 3) counter-clockwise to right (21, 12)
    for i in 0..=20 {
        let a = -0.5 * pi - (i as f32 / 20.0) * 1.5 * pi;
        pts.push(pt(12.0 + 8.5 * a.cos(), 12.0 + 8.5 * a.sin()));
    }
    // Inner cutout arc back to (12, 3)
    for i in 0..=14 {
        let a = 0.5 * pi - (i as f32 / 14.0) * 0.5 * pi;
        pts.push(pt(15.5 + 5.8 * a.cos(), 8.5 + 5.8 * a.sin()));
    }
    pts.push(pts[0]);
    painter.add(egui::epaint::PathShape::line(pts, s));
}

/// Lucide `message-square` icon (24x24 viewBox scaled to 17px).
fn draw_chat_icon(painter: &egui::Painter, c: Pos2, color: Color32) {
    let s = Stroke::new(1.7_f32, color);
    let sc = 17.0_f32 / 24.0_f32;
    let pt = |x: f32, y: f32| Pos2::new(c.x + (x - 12.0) * sc, c.y + (y - 12.0) * sc);
    let pts = vec![
        pt(21.0, 15.0),
        pt(19.0, 17.0),
        pt(7.0, 17.0),
        pt(3.0, 21.0),
        pt(3.0, 5.0),
        pt(5.0, 3.0),
        pt(19.0, 3.0),
        pt(21.0, 5.0),
        pt(21.0, 15.0),
    ];
    painter.add(egui::epaint::PathShape::line(pts, s));
}

/// Lucide `smartphone` icon (24x24 viewBox scaled to 17px).
fn draw_phone_icon(painter: &egui::Painter, c: Pos2, color: Color32) {
    let s = Stroke::new(1.7_f32, color);
    let sc = 17.0_f32 / 24.0_f32;
    let pt = |x: f32, y: f32| Pos2::new(c.x + (x - 12.0) * sc, c.y + (y - 12.0) * sc);
    let body = Rect::from_min_max(pt(6.0, 2.0), pt(18.0, 22.0));
    painter.rect_stroke(body, CornerRadius::same(3), s, egui::StrokeKind::Middle);
    painter.line_segment([pt(11.0, 18.0), pt(13.0, 18.0)], s);
}

/// Lucide `sliders-horizontal` icon (24x24 viewBox scaled to 17px).
fn draw_sliders_icon(painter: &egui::Painter, c: Pos2, color: Color32) {
    let s = Stroke::new(1.7_f32, color);
    let sc = 17.0_f32 / 24.0_f32;
    let pt = |x: f32, y: f32| Pos2::new(c.x + (x - 12.0) * sc, c.y + (y - 12.0) * sc);
    for (y, kx) in [(5.0, 9.0), (12.0, 15.0), (19.0, 8.0)] {
        painter.line_segment([pt(3.0, y), pt(kx - 2.0, y)], s);
        painter.line_segment([pt(kx + 2.0, y), pt(21.0, y)], s);
        painter.circle_stroke(pt(kx, y), 2.0 * sc, s);
    }
}

fn open_local_path(path: &std::path::Path) {
    let verb: Vec<u16> = "open\0".encode_utf16().collect();
    let target: Vec<u16> = path.as_os_str().to_string_lossy().encode_utf16().chain(std::iter::once(0)).collect();
    unsafe {
        windows_sys::Win32::UI::Shell::ShellExecuteW(
            std::ptr::null_mut(),
            verb.as_ptr(),
            target.as_ptr(),
            std::ptr::null(),
            std::ptr::null(),
            windows_sys::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL,
        );
    }
}

fn format_time_12h(ts_ms: u64) -> String {
    use windows_sys::Win32::Foundation::{FILETIME, SYSTEMTIME};
    #[link(name = "kernel32")]
    extern "system" {
        fn FileTimeToLocalFileTime(lpFileTime: *const FILETIME, lpLocalFileTime: *mut FILETIME) -> i32;
        fn FileTimeToSystemTime(lpFileTime: *const FILETIME, lpSystemTime: *mut SYSTEMTIME) -> i32;
    }
    unsafe {
        // Unix epoch (1970-01-01) in 100ns intervals since 1601-01-01
        let ticks = (ts_ms * 10_000).saturating_add(116_444_736_000_000_000);
        let ft = FILETIME {
            dwLowDateTime: (ticks & 0xFFFF_FFFF) as u32,
            dwHighDateTime: (ticks >> 32) as u32,
        };
        let mut local_ft = FILETIME { dwLowDateTime: 0, dwHighDateTime: 0 };
        let mut st = SYSTEMTIME { wYear: 0, wMonth: 0, wDayOfWeek: 0, wDay: 0, wHour: 0, wMinute: 0, wSecond: 0, wMilliseconds: 0 };
        if FileTimeToLocalFileTime(&ft, &mut local_ft) != 0 && FileTimeToSystemTime(&local_ft, &mut st) != 0 {
            let (h12, ampm) = match st.wHour {
                0 => (12, "AM"),
                1..=11 => (st.wHour, "AM"),
                12 => (12, "PM"),
                _ => (st.wHour - 12, "PM"),
            };
            return format!("{h12:02}:{:02} {ampm}", st.wMinute);
        }
    }
    let secs = (ts_ms / 1000) % 86400;
    let h24 = (secs / 3600) as u32;
    let m = ((secs % 3600) / 60) as u32;
    let (h12, ampm) = match h24 {
        0 => (12, "AM"),
        1..=11 => (h24, "AM"),
        12 => (12, "PM"),
        _ => (h24 - 12, "PM"),
    };
    format!("{h12:02}:{m:02} {ampm}")
}

fn decode_app_icon() -> Option<(Vec<u8>, u32, u32)> {
    const ICON_PNG: &[u8] = include_bytes!("../assets/icon.png");
    let mut decoder = png::Decoder::new(std::io::Cursor::new(ICON_PNG));
    decoder.set_transformations(png::Transformations::EXPAND | png::Transformations::ALPHA);
    let mut reader = decoder.read_info().ok()?;
    let mut buf = vec![0u8; reader.output_buffer_size()?];
    let info = reader.next_frame(&mut buf).ok()?;
    buf.truncate(info.buffer_size());
    Some((buf, info.width, info.height))
}

pub fn build_qr_image(url: &str, scale: usize) -> Option<ColorImage> {
    let qr = qrcode::QrCode::new(url.as_bytes()).ok()?;
    let w = qr.width();
    let pad = 2usize;
    let total = (w + pad * 2) * scale;
    let mut pixels = vec![Color32::from_rgb(0x14, 0x14, 0x14); total * total];
    let colors = qr.to_colors();
    for y in 0..w {
        for x in 0..w {
            if colors[y * w + x] == qrcode::Color::Dark {
                for dy in 0..scale {
                    for dx in 0..scale {
                        let px = (x + pad) * scale + dx;
                        let py = (y + pad) * scale + dy;
                        pixels[py * total + px] = Color32::from_rgb(0xF2, 0xF2, 0xF2);
                    }
                }
            }
        }
    }
    Some(ColorImage {
        size: [total, total],
        pixels,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_qr_color_image() {
        let img = build_qr_image("pairup://pair?h=192.168.1.2&n=PC&c=TEST", 4).unwrap();
        assert!(img.size[0] > 40);
        assert_eq!(img.size[0], img.size[1]);
        assert_eq!(img.pixels.len(), img.size[0] * img.size[1]);
    }
}
