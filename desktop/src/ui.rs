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
    Home = 3,
    Messages = 4,
    Files = 5,
    Apps = 6,
}

impl Tab {
    fn from_u8(v: u8) -> Self {
        match v {
            0 => Tab::Chat,
            1 => Tab::Pair,
            2 => Tab::Settings,
            4 => Tab::Messages,
            5 => Tab::Files,
            6 => Tab::Apps,
            _ => Tab::Home,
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
            install_fonts(&cc.egui_ctx);
            let theme_id = shared.lock().unwrap().cfg.theme;
            apply_theme(&cc.egui_ctx, theme_id);
            Ok(Box::new(PairUpApp::new(shared, &cc.egui_ctx, start_tab, theme_id)))
        }),
    );
}

/// Loads Nothing fonts (NType/Ndot) if installed locally, otherwise uses crisp Windows UI fonts
/// matching the phone's `FontFamily.Monospace` heading fallback + clean sans body.
fn install_fonts(ctx: &egui::Context) {
    let mut fonts = egui::FontDefinitions::default();
    if let Ok(bytes) = std::fs::read(r"C:\Windows\Fonts\segoeui.ttf") {
        fonts.font_data.insert("segoe_ui".into(), Arc::new(egui::FontData::from_owned(bytes)));
        fonts
            .families
            .entry(FontFamily::Proportional)
            .or_default()
            .insert(0, "segoe_ui".into());
    }
    let heading_paths = [
        r"C:\Windows\Fonts\NType82-Regular.otf",
        r"C:\Windows\Fonts\NType82-Regular.ttf",
        r"C:\Windows\Fonts\consola.ttf",
    ];
    for path in heading_paths {
        if let Ok(bytes) = std::fs::read(path) {
            fonts.font_data.insert("phone_head".into(), Arc::new(egui::FontData::from_owned(bytes)));
            fonts
                .families
                .entry(FontFamily::Monospace)
                .or_default()
                .insert(0, "phone_head".into());
            break;
        }
    }
    ctx.set_fonts(fonts);
}

/// Phone-style heading text (`NType` when present, else `Monospace` just like `Theme.kt`).
fn head_text(s: impl Into<String>, size: f32, color: Color32) -> RichText {
    RichText::new(s)
        .font(egui::FontId::new(size, FontFamily::Monospace))
        .strong()
        .color(color)
}

#[derive(Clone, Copy)]
struct Palette {
    name: &'static str,
    light: bool,
    bg: Color32,
    card: Color32,
    dialog: Color32,
    raised: Color32,
    pressed: Color32,
    line: Color32,
    ink: Color32,
    muted: Color32,
    red: Color32,
    mine: Color32,
    ok: Color32,
    hi: Color32,
    lo: Color32,
    neu_hi: Color32,
    neu_lo: Color32,
}

/// Exact 5 color theme presets matching android/app/src/main/kotlin/com/pairup/app/ui/Theme.kt.
fn palette(theme_id: u8) -> Palette {
    match theme_id {
        1 => Palette {
            name: "Midnight Blue",
            light: false,
            bg: Color32::from_rgb(0x15, 0x19, 0x22),
            card: Color32::from_rgb(0x1A, 0x20, 0x2B),
            dialog: Color32::from_rgb(0x1C, 0x22, 0x2E),
            raised: Color32::from_rgb(0x21, 0x28, 0x36),
            pressed: Color32::from_rgb(0x10, 0x13, 0x1A),
            line: Color32::from_rgb(0x28, 0x30, 0x40),
            ink: Color32::from_rgb(0xF0, 0xF4, 0xFA),
            muted: Color32::from_rgb(0x88, 0x92, 0xA6),
            red: Color32::from_rgb(0x3B, 0x82, 0xF6),
            mine: Color32::from_rgb(0x1E, 0x2C, 0x45),
            ok: Color32::from_rgb(0x22, 0xC5, 0x5E),
            hi: Color32::from_rgba_unmultiplied(255, 255, 255, 16),
            lo: Color32::from_rgba_unmultiplied(0, 0, 0, 80),
            neu_hi: Color32::from_rgb(0x26, 0x2E, 0x3E),
            neu_lo: Color32::from_rgb(0x0A, 0x0D, 0x13),
        },
        2 => Palette {
            name: "Forest Emerald",
            light: false,
            bg: Color32::from_rgb(0x15, 0x1D, 0x1A),
            card: Color32::from_rgb(0x1A, 0x24, 0x20),
            dialog: Color32::from_rgb(0x1C, 0x26, 0x22),
            raised: Color32::from_rgb(0x21, 0x2D, 0x28),
            pressed: Color32::from_rgb(0x10, 0x16, 0x14),
            line: Color32::from_rgb(0x28, 0x36, 0x30),
            ink: Color32::from_rgb(0xF0, 0xF6, 0xF4),
            muted: Color32::from_rgb(0x88, 0x9B, 0x93),
            red: Color32::from_rgb(0x10, 0xB9, 0x81),
            mine: Color32::from_rgb(0x17, 0x33, 0x2A),
            ok: Color32::from_rgb(0x22, 0xC5, 0x5E),
            hi: Color32::from_rgba_unmultiplied(255, 255, 255, 16),
            lo: Color32::from_rgba_unmultiplied(0, 0, 0, 80),
            neu_hi: Color32::from_rgb(0x27, 0x36, 0x30),
            neu_lo: Color32::from_rgb(0x0A, 0x0F, 0x0D),
        },
        3 => Palette {
            name: "Amber Gold",
            light: false,
            bg: Color32::from_rgb(0x1D, 0x1A, 0x16),
            card: Color32::from_rgb(0x23, 0x1F, 0x1A),
            dialog: Color32::from_rgb(0x25, 0x21, 0x1C),
            raised: Color32::from_rgb(0x2B, 0x26, 0x20),
            pressed: Color32::from_rgb(0x16, 0x13, 0x10),
            line: Color32::from_rgb(0x36, 0x30, 0x28),
            ink: Color32::from_rgb(0xF7, 0xF3, 0xEE),
            muted: Color32::from_rgb(0xA1, 0x96, 0x88),
            red: Color32::from_rgb(0xF5, 0x9E, 0x0B),
            mine: Color32::from_rgb(0x38, 0x2A, 0x16),
            ok: Color32::from_rgb(0x22, 0xC5, 0x5E),
            hi: Color32::from_rgba_unmultiplied(255, 255, 255, 16),
            lo: Color32::from_rgba_unmultiplied(0, 0, 0, 80),
            neu_hi: Color32::from_rgb(0x35, 0x2F, 0x27),
            neu_lo: Color32::from_rgb(0x0F, 0x0D, 0x0A),
        },
        4 => Palette {
            name: "Soft Light",
            light: true,
            bg: Color32::from_rgb(0xE3, 0xE6, 0xEC),
            card: Color32::from_rgb(0xE8, 0xEB, 0xF0),
            dialog: Color32::from_rgb(0xEC, 0xEF, 0xF4),
            raised: Color32::from_rgb(0xF1, 0xF3, 0xF7),
            pressed: Color32::from_rgb(0xD5, 0xD9, 0xE1),
            line: Color32::from_rgb(0xC8, 0xCD, 0xD7),
            ink: Color32::from_rgb(0x18, 0x1A, 0x1F),
            muted: Color32::from_rgb(0x64, 0x6B, 0x78),
            red: Color32::from_rgb(0xE5, 0x25, 0x25),
            mine: Color32::from_rgb(0xFD, 0xE8, 0xE8),
            ok: Color32::from_rgb(0x16, 0xA3, 0x4A),
            hi: Color32::from_rgba_unmultiplied(255, 255, 255, 200),
            lo: Color32::from_rgba_unmultiplied(166, 175, 195, 90),
            neu_hi: Color32::from_rgb(0xFF, 0xFF, 0xFF),
            neu_lo: Color32::from_rgb(0xB8, 0xBE, 0xC9),
        },
        _ => Palette {
            name: "Obsidian Red",
            light: false,
            bg: Color32::from_rgb(0x1A, 0x1B, 0x1E),
            card: Color32::from_rgb(0x1F, 0x21, 0x26),
            dialog: Color32::from_rgb(0x21, 0x23, 0x28),
            raised: Color32::from_rgb(0x25, 0x28, 0x2E),
            pressed: Color32::from_rgb(0x14, 0x15, 0x18),
            line: Color32::from_rgb(0x2B, 0x2E, 0x36),
            ink: Color32::from_rgb(0xF2, 0xF3, 0xF5),
            muted: Color32::from_rgb(0x8E, 0x92, 0x99),
            red: Color32::from_rgb(0xFF, 0x2E, 0x2E),
            mine: Color32::from_rgb(0x38, 0x1E, 0x21),
            ok: Color32::from_rgb(0x35, 0xC4, 0x6A),
            hi: Color32::from_rgba_unmultiplied(255, 255, 255, 16),
            lo: Color32::from_rgba_unmultiplied(0, 0, 0, 75),
            neu_hi: Color32::from_rgb(0x2B, 0x2E, 0x36),
            neu_lo: Color32::from_rgb(0x0E, 0x0F, 0x12),
        },
    }
}

fn mix_color(a: Color32, b: Color32, t: f32) -> Color32 {
    let t = t.clamp(0.0, 1.0);
    let lerp = |x: u8, y: u8| ((x as f32) * (1.0 - t) + (y as f32) * t).round() as u8;
    Color32::from_rgba_unmultiplied(lerp(a.r(), b.r()), lerp(a.g(), b.g()), lerp(a.b(), b.b()), 255)
}

fn apply_theme(ctx: &egui::Context, theme_id: u8) {
    let p = palette(theme_id);
    let soft_line = mix_color(p.card, p.line, 0.55);
    let mut visuals = if p.light { egui::Visuals::light() } else { egui::Visuals::dark() };
    visuals.panel_fill = p.bg;
    visuals.window_fill = p.dialog;
    visuals.extreme_bg_color = p.pressed;
    visuals.faint_bg_color = p.card;
    visuals.window_corner_radius = CornerRadius::same(16);
    visuals.menu_corner_radius = CornerRadius::same(12);
    visuals.window_stroke = Stroke::new(1.0_f32, soft_line);
    visuals.slider_trailing_fill = true;
    visuals.selection.bg_fill = p.red;
    visuals.selection.stroke = Stroke::new(1.0_f32, Color32::WHITE);

    visuals.widgets.noninteractive.bg_fill = p.card;
    visuals.widgets.noninteractive.bg_stroke = Stroke::new(1.0_f32, soft_line);
    visuals.widgets.noninteractive.fg_stroke = Stroke::new(1.0_f32, p.ink);
    visuals.widgets.noninteractive.corner_radius = CornerRadius::same(12);

    visuals.widgets.inactive.bg_fill = p.raised;
    visuals.widgets.inactive.weak_bg_fill = p.raised;
    visuals.widgets.inactive.bg_stroke = Stroke::new(1.0_f32, soft_line);
    visuals.widgets.inactive.fg_stroke = Stroke::new(1.0_f32, p.ink);
    visuals.widgets.inactive.corner_radius = CornerRadius::same(10);

    visuals.widgets.hovered.bg_fill = mix_color(p.raised, p.red, 0.14);
    visuals.widgets.hovered.weak_bg_fill = mix_color(p.raised, p.red, 0.14);
    visuals.widgets.hovered.bg_stroke = Stroke::new(1.0_f32, mix_color(p.line, p.red, 0.65));
    visuals.widgets.hovered.fg_stroke = Stroke::new(1.0_f32, p.ink);
    visuals.widgets.hovered.corner_radius = CornerRadius::same(10);
    visuals.widgets.hovered.expansion = 0.5;

    visuals.widgets.active.bg_fill = p.red;
    visuals.widgets.active.weak_bg_fill = p.red;
    visuals.widgets.active.bg_stroke = Stroke::new(1.0_f32, p.red);
    visuals.widgets.active.fg_stroke = Stroke::new(1.0_f32, Color32::WHITE);
    visuals.widgets.active.corner_radius = CornerRadius::same(10);

    ctx.set_visuals(visuals);

    ctx.style_mut(|style| {
        style.spacing.item_spacing = Vec2::new(8.0, 6.0);
        style.spacing.button_padding = Vec2::new(14.0, 7.0);
        style.spacing.interact_size.y = 32.0;
        style.spacing.slider_rail_height = 6.0;
        style.spacing.window_margin = Margin::same(16);
    });
}

struct PairUpApp {
    shared: Arc<Mutex<Shared>>,
    tab: Tab,
    theme: u8,
    draft: String,
    type_draft: String,
    type_open: bool,
    device_popover: bool,
    show_help: bool,
    open_help_topic: Option<&'static str>,
    msg_filter: &'static str,
    msg_search: String,
    app_search: String,
    relay_input: String,
    relay_loaded: bool,
    qr_tex: Option<TextureHandle>,
    logo_tex: Option<TextureHandle>,
    img_cache: std::collections::HashMap<u64, Option<TextureHandle>>,
    lightbox_id: Option<u64>,
    status_toast: String,
    toast_until: Option<std::time::Instant>,
    sound_display_open: bool,
    phone_ringer: u8,
    phone_vol: u8,
    phone_ring_vol: u8,
    phone_notif_vol: u8,
    phone_alarm_vol: u8,
    phone_brightness: u8,
    phone_auto_bright: bool,
    phone_toggles: [bool; 10],
    confirm_wifi_off: bool,
    renaming_device: bool,
    custom_device_name: String,
    media_source_pc: bool,
    media_show_remaining: bool,
    media_expanded: bool,
    media_popout: bool,
    pc_media_state: Arc<Mutex<Option<crate::media::PcMedia>>>,
    pc_media_art_tex: Option<(String, TextureHandle)>,
}

impl PairUpApp {
    fn new(shared: Arc<Mutex<Shared>>, ctx: &egui::Context, start_tab: Tab, theme: u8) -> Self {
        let logo_tex = decode_app_icon().map(|(rgba, w, h)| {
            let img = ColorImage::from_rgba_unmultiplied([w as usize, h as usize], &rgba);
            ctx.load_texture("pairup-logo", img, egui::TextureOptions::LINEAR)
        });
        let pc_media_state = Arc::new(Mutex::new(None));
        let pc_media_art_key = Arc::new(Mutex::new(String::new()));
        {
            let st = pc_media_state.clone();
            let ak = pc_media_art_key.clone();
            let c = ctx.clone();
            std::thread::spawn(move || loop {
                let key_snapshot = ak.lock().unwrap().clone();
                let next = crate::media::pc_media(if key_snapshot.is_empty() {
                    None
                } else {
                    Some(key_snapshot.as_str())
                });
                if let Some(ref pm) = next {
                    let k = format!("{}|{}", pm.title, pm.artist);
                    if pm.art.is_some() {
                        *ak.lock().unwrap() = k;
                    }
                } else {
                    *ak.lock().unwrap() = String::new();
                }
                *st.lock().unwrap() = next;
                c.request_repaint();
                std::thread::sleep(std::time::Duration::from_millis(900));
            });
        }
        Self {
            shared,
            tab: start_tab,
            theme,
            draft: String::new(),
            type_draft: String::new(),
            type_open: false,
            device_popover: false,
            show_help: false,
            open_help_topic: Some("Touchpad"),
            msg_filter: "All",
            msg_search: String::new(),
            app_search: String::new(),
            relay_input: String::new(),
            relay_loaded: false,
            qr_tex: None,
            logo_tex,
            img_cache: std::collections::HashMap::new(),
            lightbox_id: None,
            status_toast: String::new(),
            toast_until: None,
            sound_display_open: false,
            phone_ringer: 1,
            phone_vol: 31,
            phone_ring_vol: 0,
            phone_notif_vol: 0,
            phone_alarm_vol: 85,
            phone_brightness: 47,
            phone_auto_bright: true,
            phone_toggles: [false, false, true, true, false, false, false, false, false, false],
            confirm_wifi_off: false,
            renaming_device: false,
            custom_device_name: String::new(),
            media_source_pc: true,
            media_show_remaining: true,
            media_expanded: false,
            media_popout: false,
            pc_media_state,
            pc_media_art_tex: None,
        }
    }

    fn toast(&mut self, msg: impl Into<String>) {
        self.status_toast = msg.into();
        self.toast_until = Some(std::time::Instant::now() + std::time::Duration::from_secs(3));
    }

    /// Queues a coalesced phone command `[cmd, val]`: newer values for the same `cmd` replace
    /// older unsent ones, matching NectarLink's `HelperCommands`.
    fn send_phone_cmd(&self, cmd: u8, val: u8) {
        let mut s = self.shared.lock().unwrap();
        if let Some(slot) = s.phone_cmds.iter_mut().find(|(c, _)| *c == cmd) {
            slot.1 = val;
        } else {
            s.phone_cmds.push((cmd, val));
        }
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

        let phone_sync = {
            let sh = self.shared.lock().unwrap();
            if sh.phone_cmds.is_empty() {
                sh.phone_info.clone()
            } else {
                None
            }
        };
        if let Some(info) = phone_sync {
            self.phone_toggles[0] = info.dnd;
            self.phone_toggles[1] = info.torch;
            self.phone_toggles[2] = info.wifi;
            self.phone_toggles[3] = info.bt;
            self.phone_toggles[4] = info.location;
            self.phone_toggles[5] = info.hotspot;
            self.phone_ringer = info.ringer;
            self.phone_vol = info.vol_media;
            self.phone_ring_vol = info.vol_ring;
            self.phone_notif_vol = info.vol_notif;
            self.phone_alarm_vol = info.vol_alarm;
            self.phone_brightness = info.brightness;
            self.phone_auto_bright = info.auto_bright;
        }

        let p = palette(self.theme);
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
                    s.cfg.camera_allowed,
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

        // Slim vertical icon + label rail (exact match to reference screenshot)
        let mut device_btn_rect = Rect::NOTHING;
        let has_notes = !self.shared.lock().unwrap().recent_notes.is_empty();
        egui::SidePanel::left("sidebar")
            .resizable(false)
            .exact_width(82.0)
            .frame(egui::Frame::NONE.fill(p.pressed).inner_margin(Margin::symmetric(6, 10)).stroke(Stroke::new(1.0_f32, p.line)))
            .show(ctx, |ui| {
                // Connected device button above Home
                let dev_label = connected.first().cloned().unwrap_or_else(|| "Pair".to_string());
                let short_dev: String = if dev_label.chars().count() > 11 {
                    format!("{}…", dev_label.chars().take(10).collect::<String>())
                } else {
                    dev_label.clone()
                };
                let (d_rect, d_resp) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 68.0), egui::Sense::click());
                device_btn_rect = d_rect;
                let circle_c = Pos2::new(d_rect.center().x, d_rect.top() + 24.0);
                let c_fill = if self.device_popover || d_resp.hovered() { mix_color(p.raised, p.ink, 0.08) } else { p.raised };
                ui.painter().circle_filled(circle_c, 22.0, c_fill);
                draw_phone_icon(ui.painter(), circle_c, p.ink);
                // Top-right green online dot
                let dot_c = Pos2::new(circle_c.x + 15.0, circle_c.y - 15.0);
                ui.painter().circle_filled(dot_c, 5.0, if connected.is_empty() { p.muted } else { Color32::from_rgb(34, 197, 94) });
                ui.painter().text(
                    Pos2::new(d_rect.center().x, d_rect.bottom() - 8.0),
                    egui::Align2::CENTER_CENTER,
                    short_dev,
                    egui::FontId::proportional(10.5),
                    p.muted,
                );
                if d_resp.on_hover_text("Connected device").clicked() {
                    self.device_popover = !self.device_popover;
                }

                ui.add_space(6.0);
                divider(ui, p);
                ui.add_space(6.0);

                for (t, label, badge) in [
                    (Tab::Home, "Home", false),
                    (Tab::Chat, "Chat", false),
                    (Tab::Messages, "Messages", has_notes),
                    (Tab::Files, "Files", false),
                    (Tab::Apps, "Apps", false),
                ] {
                    if nav_item(ui, p, t, label, self.tab == t, badge).clicked() {
                        self.tab = t;
                        self.device_popover = false;
                    }
                    ui.add_space(6.0);
                }

                ui.with_layout(egui::Layout::bottom_up(egui::Align::Center), |ui| {
                    ui.add_space(6.0);
                    if nav_item(ui, p, Tab::Settings, "Settings", self.tab == Tab::Settings, false).clicked() {
                        self.tab = Tab::Settings;
                        self.device_popover = false;
                    }
                });
            });

        // Floating connected device popover anchored beside the top rail icon
        if self.device_popover {
            let pop_pos = Pos2::new(device_btn_rect.right() + 12.0, device_btn_rect.top());
            let mut close_pop = false;
            let area_resp = egui::Area::new(egui::Id::new("device_popover"))
                .order(egui::Order::Foreground)
                .fixed_pos(pop_pos)
                .show(ctx, |ui| {
                    egui::Frame::NONE
                        .fill(p.dialog)
                        .stroke(Stroke::new(1.0_f32, p.line))
                        .corner_radius(16.0)
                        .inner_margin(8.0)
                        .show(ui, |ui| {
                            ui.set_width(248.0);
                            let dev_title = connected.first().cloned().unwrap_or_else(|| "No device connected".to_string());
                            let pinfo = self.shared.lock().unwrap().phone_info.clone();
                            let dev_sub = if let Some(ref pi) = pinfo.as_ref().filter(|x| !x.model.is_empty()) {
                                pi.model.clone()
                            } else if connected.is_empty() {
                                "Tap below to pair".to_string()
                            } else {
                                "Paired device".to_string()
                            };
                            let bat_txt = pinfo
                                .as_ref()
                                .filter(|x| x.battery <= 100)
                                .map(|x| if x.charging { format!("{}%+", x.battery) } else { format!("{}%", x.battery) })
                                .unwrap_or_else(|| "—".to_string());
                            let row_fill = mix_color(p.raised, p.red, 0.14);
                            egui::Frame::NONE
                                .fill(row_fill)
                                .corner_radius(12.0)
                                .inner_margin(Margin::symmetric(12, 10))
                                .show(ui, |ui| {
                                    ui.horizontal(|ui| {
                                        let (ir, _) = ui.allocate_exact_size(Vec2::splat(20.0), egui::Sense::hover());
                                        draw_phone_icon(ui.painter(), ir.center(), p.ink);
                                        ui.add_space(4.0);
                                        ui.vertical(|ui| {
                                            ui.label(RichText::new(dev_title).strong().size(13.0).color(p.ink));
                                            ui.label(RichText::new(dev_sub).size(11.0).color(p.muted));
                                        });
                                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                            let (dr, _) = ui.allocate_exact_size(Vec2::splat(10.0), egui::Sense::hover());
                                            ui.painter().circle_filled(dr.center(), 4.5, if connected.is_empty() { p.muted } else { p.ok });
                                            if !connected.is_empty() {
                                                let (br, _) = ui.allocate_exact_size(Vec2::new(40.0, 18.0), egui::Sense::hover());
                                                ui.painter().rect_stroke(br, CornerRadius::same(4), Stroke::new(1.2_f32, p.ink), egui::StrokeKind::Inside);
                                                ui.painter().text(br.center(), egui::Align2::CENTER_CENTER, &bat_txt, egui::FontId::proportional(9.5), p.ink);
                                            }
                                        });
                                    });
                                });
                            ui.add_space(4.0);
                            let (pr, presp) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 38.0), egui::Sense::click());
                            if presp.hovered() {
                                ui.painter().rect_filled(pr, CornerRadius::same(10), p.raised);
                            }
                            ui.painter().text(Pos2::new(pr.left() + 18.0, pr.center().y), egui::Align2::CENTER_CENTER, "+", egui::FontId::proportional(18.0), p.muted);
                            ui.painter().text(Pos2::new(pr.left() + 36.0, pr.center().y), egui::Align2::LEFT_CENTER, "Pair a new device", egui::FontId::proportional(13.0), p.ink);
                            if presp.clicked() {
                                self.tab = Tab::Pair;
                                if self.qr_tex.is_none() {
                                    self.refresh_qr(ctx);
                                }
                                close_pop = true;
                            }
                        });
                });
            if close_pop || (ctx.input(|i| i.pointer.any_pressed()) && !area_resp.response.contains_pointer() && !device_btn_rect.contains(ctx.input(|i| i.pointer.interact_pos().unwrap_or(Pos2::new(-100.0, -100.0))))) {
                self.device_popover = false;
            }
        }

        // Main Workspace
        egui::CentralPanel::default()
            .frame(egui::Frame::NONE.fill(p.bg))
            .show(ctx, |ui| {
                let title = match self.tab {
                    Tab::Home => "Home",
                    Tab::Chat => "Chat",
                    Tab::Messages => "Messages",
                    Tab::Files => "Files",
                    Tab::Apps => "Apps",
                    Tab::Pair => "Pair Phone",
                    Tab::Settings => "Settings",
                };
                egui::Frame::NONE
                    .fill(p.bg)
                    .stroke(Stroke::new(1.0_f32, p.line))
                    .inner_margin(Margin::symmetric(20, 12))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.horizontal(|ui| {
                            ui.label(head_text(title, 17.0, p.ink));
                            if !self.status_toast.is_empty() {
                                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                    ui.label(RichText::new(&self.status_toast).size(12.0).color(p.ok));
                                });
                            }
                        });
                    });

                match self.tab {
                    Tab::Home => {
                        egui::Frame::NONE.inner_margin(20.0).show(ui, |ui| self.draw_home(ui, ctx, p, &connected));
                    }
                    Tab::Chat => self.draw_chat(ui, ctx, p),
                    Tab::Messages => self.draw_messages(ui, p, &connected),
                    Tab::Files => {
                        egui::Frame::NONE.inner_margin(20.0).show(ui, |ui| self.draw_files(ui, p));
                    }
                    Tab::Apps => {
                        egui::Frame::NONE.inner_margin(20.0).show(ui, |ui| self.draw_apps(ui, p));
                    }
                    Tab::Pair => {
                        egui::Frame::NONE.inner_margin(24.0).show(ui, |ui| self.draw_pair(ui, ctx, p, &pin, &devices));
                    }
                    Tab::Settings => {
                        egui::Frame::NONE.inner_margin(20.0).show(ui, |ui| self.draw_settings(ui, ctx, p, cfg_snap, gamepad_ok));
                    }
                }
            });

        // Help & About "How to use" modal (matching phone HelpDialog)
        if self.media_popout {
            let mut open = self.media_popout;
            let pc_media = self.pc_media_state.lock().unwrap().clone();
            let pmedia = self.shared.lock().unwrap().phone_media.clone();
            let use_pc = self.media_source_pc && (pc_media.as_ref().is_some_and(|m| !m.title.is_empty()) || pmedia.as_ref().is_none_or(|m| m.title.is_empty()));
            let (m_playing, m_title, m_artist, m_pos, m_dur) = if use_pc {
                if let Some(ref pm) = pc_media {
                    (pm.playing, pm.title.as_str(), pm.artist.as_str(), pm.pos_ms, pm.dur_ms)
                } else {
                    (false, "Nothing playing", "", 0, 0)
                }
            } else {
                let playing = pmedia.as_ref().is_some_and(|m| m.playing);
                let title = pmedia.as_ref().map(|m| m.title.as_str()).filter(|s| !s.is_empty()).unwrap_or("Nothing playing");
                let artist = pmedia.as_ref().map(|m| m.artist.as_str()).unwrap_or("");
                (playing, title, artist, 0, 0)
            };
            egui::Window::new("Now playing")
                .open(&mut open)
                .collapsible(false)
                .resizable(false)
                .default_width(320.0)
                .show(ctx, |ui| {
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 12.0;
                        let (ar, _) = ui.allocate_exact_size(Vec2::splat(52.0), egui::Sense::hover());
                        if use_pc {
                            if let Some((_, ref tex)) = self.pc_media_art_tex {
                                ui.painter().image(tex.id(), ar, Rect::from_min_max(Pos2::ZERO, Pos2::new(1.0, 1.0)), Color32::WHITE);
                            } else {
                                ui.painter().rect_filled(ar, CornerRadius::same(10), p.raised);
                            }
                        } else {
                            ui.painter().rect_filled(ar, CornerRadius::same(10), p.raised);
                        }
                        ui.vertical(|ui| {
                            ui.add(egui::Label::new(RichText::new(m_title).strong().size(14.0).color(p.ink)).truncate());
                            if !m_artist.is_empty() {
                                ui.add(egui::Label::new(RichText::new(m_artist).size(12.0).color(p.muted)).truncate());
                            }
                            ui.label(RichText::new(if use_pc { "This PC" } else { "Phone" }).size(11.0).color(p.red));
                        });
                    });
                    ui.add_space(10.0);
                    ui.horizontal(|ui| {
                        let (pr, pr_resp) = ui.allocate_exact_size(Vec2::splat(28.0), egui::Sense::click());
                        draw_media_skip(ui.painter(), pr.center(), true, if pr_resp.hovered() { p.red } else { p.ink });
                        if pr_resp.clicked() {
                            if use_pc {
                                std::thread::spawn(|| crate::media::control(2));
                            } else {
                                self.send_phone_cmd(17, 1);
                            }
                        }
                        let (pp, pp_resp) = ui.allocate_exact_size(Vec2::splat(36.0), egui::Sense::click());
                        ui.painter().circle_filled(pp.center(), 17.0, if pp_resp.hovered() { mix_color(p.raised, p.red, 0.35) } else { p.raised });
                        draw_media_play_pause(ui.painter(), pp.center(), m_playing, p.ink);
                        if pp_resp.clicked() {
                            if use_pc {
                                std::thread::spawn(|| crate::media::control(0));
                            } else {
                                self.send_phone_cmd(15, 1);
                            }
                        }
                        let (nx, nx_resp) = ui.allocate_exact_size(Vec2::splat(28.0), egui::Sense::click());
                        draw_media_skip(ui.painter(), nx.center(), false, if nx_resp.hovered() { p.red } else { p.ink });
                        if nx_resp.clicked() {
                            if use_pc {
                                std::thread::spawn(|| crate::media::control(1));
                            } else {
                                self.send_phone_cmd(16, 1);
                            }
                        }
                        if m_dur > 0 {
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                ui.label(RichText::new(format!("{} / {}", fmt_media_time(m_pos), fmt_media_time(m_dur))).size(11.0).color(p.muted));
                            });
                        }
                    });
                });
            self.media_popout = open;
        }

        if self.show_help {
            if ctx.input(|i| i.key_pressed(egui::Key::Escape)) {
                self.show_help = false;
            } else {
                self.draw_help_modal(ctx, p);
            }
        }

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

    fn draw_home(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, p: Palette, connected: &[String]) {
        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.set_width(ui.available_width());
            let total_w = ui.available_width().min(1180.0);
            let left_w = ((total_w - 16.0) * 0.59).max(320.0);
            let right_w = (total_w - 16.0 - left_w).max(270.0);
            let device_name = connected.first().cloned().unwrap_or_else(|| "No phone connected".to_string());
            let is_connected = !connected.is_empty();

            ui.vertical_centered(|ui| {
                ui.allocate_ui_with_layout(Vec2::new(total_w, 0.0), egui::Layout::top_down(egui::Align::LEFT), |ui| {
                    ui.set_width(total_w);
                    ui.horizontal_top(|ui| {
                        ui.spacing_mut().item_spacing.x = 16.0;

                // LEFT COLUMN: Live Hero Card + 3x2 Working Quick Actions
                ui.allocate_ui_with_layout(Vec2::new(left_w, 0.0), egui::Layout::top_down(egui::Align::LEFT), |ui| {
                    ui.set_width(left_w);

                    // NectarLink-style Hero Card: halo phone mockup | device identity & pills | divider | Media player
                    let (pinfo, pmedia, saved_phone_name, saved_phone_os) = {
                        let mut sh = self.shared.lock().unwrap();
                        if let Some(ref pi) = sh.phone_info {
                            if !pi.os_ver.is_empty() && sh.cfg.phone_os != pi.os_ver {
                                sh.cfg.phone_os = pi.os_ver.clone();
                                sh.cfg.save();
                            }
                        }
                        (sh.phone_info.clone(), sh.phone_media.clone(), sh.cfg.phone_name.clone(), sh.cfg.phone_os.clone())
                    };
                    let display_name = if !saved_phone_name.trim().is_empty() {
                        saved_phone_name.trim().to_string()
                    } else if !self.custom_device_name.trim().is_empty() {
                        self.custom_device_name.trim().to_string()
                    } else {
                        device_name.clone()
                    };
                    let subtitle = pinfo
                        .as_ref()
                        .map(|x| {
                            if !x.os_ver.is_empty() {
                                format!("Android {}", x.os_ver)
                            } else {
                                x.model.clone()
                            }
                        })
                        .filter(|m| !m.is_empty())
                        .unwrap_or_else(|| {
                            if !saved_phone_os.trim().is_empty() {
                                format!("Android {}", saved_phone_os.trim())
                            } else if is_connected {
                                "Android".to_string()
                            } else {
                                "Android".to_string()
                            }
                        });
                    let hero_fill = mix_color(p.card, p.red, if p.light { 0.08 } else { 0.14 });
                    let hero_halo = mix_color(hero_fill, p.ink, if p.light { 0.06 } else { 0.09 });
                    let hero_pill = if p.light { p.pressed } else { mix_color(Color32::BLACK, p.card, 0.45) };
                    let wp1 = pinfo
                        .as_ref()
                        .and_then(|x| x.wall_primary)
                        .map(|c| Color32::from_rgb(c[0], c[1], c[2]))
                        .unwrap_or(p.red);
                    let wp2 = pinfo
                        .as_ref()
                        .and_then(|x| x.wall_secondary)
                        .map(|c| Color32::from_rgb(c[0], c[1], c[2]))
                        .unwrap_or(p.ink);

                    egui::Frame::NONE
                        .fill(hero_fill)
                        .stroke(Stroke::new(1.0_f32, mix_color(p.line, p.red, 0.22)))
                        .corner_radius(24.0)
                        .inner_margin(Margin::symmetric(18, 16))
                        .show(ui, |ui| {
                            ui.set_width(ui.available_width());
                            ui.horizontal(|ui| {
                                ui.spacing_mut().item_spacing.x = 18.0;

                                // 1. Realistic vertical phone mockup inside soft outer halo (click to open Screen Mirror)
                                let (halo_r, halo_resp) = ui.allocate_exact_size(Vec2::new(88.0, 144.0), egui::Sense::click());
                                if halo_resp.on_hover_text("Open screen mirror").clicked() {
                                    self.tab = Tab::Apps;
                                }
                                let pt = ui.painter();
                                pt.rect_filled(halo_r, CornerRadius::same(20), hero_halo);

                                let pf = Rect::from_center_size(halo_r.center(), Vec2::new(68.0, 124.0));
                                pt.rect_filled(pf, CornerRadius::same(13), Color32::from_rgb(20, 22, 32));
                                // Wallpaper color ambient circles clipped strictly inside the phone screen
                                let screen_pt = pt.with_clip_rect(pf.shrink(1.5));
                                screen_pt.circle_filled(Pos2::new(pf.left() + 20.0, pf.top() + 34.0), 24.0, mix_color(wp1, Color32::from_rgb(20, 22, 32), 0.58));
                                screen_pt.circle_filled(Pos2::new(pf.right() - 16.0, pf.bottom() - 28.0), 22.0, mix_color(wp2, Color32::from_rgb(20, 22, 32), 0.65));
                                pt.rect_stroke(pf, CornerRadius::same(13), Stroke::new(1.4_f32, mix_color(p.ink, p.muted, 0.52)), egui::StrokeKind::Inside);

                                // Top status bar: LTE + signal bars, punch-hole camera, Wi-Fi dot
                                let sb_y = pf.top() + 7.5;
                                for b in 0..3 {
                                    let bh = 2.5 + b as f32 * 1.4;
                                    let bx = pf.left() + 8.0 + b as f32 * 2.6;
                                    pt.rect_filled(Rect::from_min_size(Pos2::new(bx, sb_y + 2.5 - bh), Vec2::new(1.8, bh)), CornerRadius::same(1), Color32::from_white_alpha(190));
                                }
                                pt.text(Pos2::new(pf.left() + 17.5, sb_y), egui::Align2::LEFT_CENTER, "LTE", egui::FontId::proportional(5.5), Color32::from_white_alpha(195));
                                pt.circle_filled(Pos2::new(pf.center().x, sb_y), 1.8, Color32::from_black_alpha(210));
                                // Top-right Wi-Fi arcs
                                let wc = Pos2::new(pf.right() - 10.0, sb_y + 2.0);
                                pt.circle_filled(wc, 0.9, Color32::from_white_alpha(200));
                                draw_arc(pt, wc, 2.8, -135.0, -45.0, 5, Stroke::new(1.0_f32, Color32::from_white_alpha(195)));
                                draw_arc(pt, wc, 4.8, -135.0, -45.0, 6, Stroke::new(1.0_f32, Color32::from_white_alpha(180)));

                                // Battery progress ring with real %
                                let pct = pinfo.as_ref().filter(|x| x.battery <= 100).map(|x| x.battery);
                                let charging = pinfo.as_ref().is_some_and(|x| x.charging);
                                let ring_c = Pos2::new(pf.center().x, pf.center().y - 6.0);
                                let ring_rad = 20.0_f32;
                                pt.circle_filled(ring_c, ring_rad, Color32::from_black_alpha(75));
                                pt.circle_stroke(ring_c, ring_rad, Stroke::new(3.2_f32, Color32::from_white_alpha(38)));
                                let frac = pct.map(|v| v as f32 / 100.0).unwrap_or(if is_connected { 1.0 } else { 0.0 });
                                if frac > 0.0 {
                                    let segs = 36;
                                    let end_i = ((segs as f32 * frac).round() as usize).max(2);
                                    let mut pts = Vec::with_capacity(end_i + 1);
                                    for i in 0..=end_i {
                                        let a = -std::f32::consts::FRAC_PI_2 + (i as f32 / segs as f32) * std::f32::consts::TAU;
                                        pts.push(Pos2::new(ring_c.x + a.cos() * ring_rad, ring_c.y + a.sin() * ring_rad));
                                    }
                                    pt.add(egui::Shape::line(pts, Stroke::new(3.2_f32, if is_connected { p.red } else { p.muted })));
                                }
                                if charging {
                                    let bx = ring_c.x;
                                    let by = ring_c.y - 7.5;
                                    let bolt = vec![
                                        Pos2::new(bx + 1.0, by - 4.0),
                                        Pos2::new(bx - 2.6, by + 0.5),
                                        Pos2::new(bx + 0.2, by + 0.5),
                                        Pos2::new(bx - 1.2, by + 4.2),
                                        Pos2::new(bx + 2.8, by - 0.5),
                                        Pos2::new(bx, by - 0.5),
                                        Pos2::new(bx + 1.0, by - 4.0),
                                    ];
                                    pt.add(egui::Shape::line(bolt, Stroke::new(1.2_f32, Color32::WHITE)));
                                }
                                let ring_txt = pct.map(|v| format!("{v}%")).unwrap_or_else(|| if is_connected { "OK".into() } else { "OFF".into() });
                                let txt_y = if charging { ring_c.y + 5.5 } else { ring_c.y };
                                pt.text(Pos2::new(ring_c.x, txt_y), egui::Align2::CENTER_CENTER, &ring_txt, egui::FontId::proportional(10.5), Color32::WHITE);

                                // Charge ETA pill below ring
                                let charge_lbl = match pinfo.as_ref() {
                                    Some(x) if x.charging && x.charge_min > 0 => format!("~{}m to full", x.charge_min),
                                    Some(x) if x.charging => "Charging".to_string(),
                                    _ if is_connected => "Online".to_string(),
                                    _ => "Waiting".to_string(),
                                };
                                let pill_r = Rect::from_center_size(Pos2::new(pf.center().x, pf.center().y + 28.0), Vec2::new(56.0, 15.0));
                                pt.rect_filled(pill_r, CornerRadius::same(8), Color32::from_black_alpha(135));
                                pt.text(pill_r.center(), egui::Align2::CENTER_CENTER, &charge_lbl, egui::FontId::proportional(7.8), Color32::from_white_alpha(230));

                                // Bottom home indicator bar
                                pt.rect_filled(Rect::from_center_size(Pos2::new(pf.center().x, pf.bottom() - 6.0), Vec2::new(24.0, 2.2)), CornerRadius::same(2), Color32::from_white_alpha(140));

                                // 2. Middle section: device identity + persisted inline rename + live route/RTT + Disconnect
                                let mid_w = ((ui.available_width() - 36.0) * 0.44).clamp(180.0, 320.0);
                                ui.allocate_ui_with_layout(Vec2::new(mid_w, 144.0), egui::Layout::left_to_right(egui::Align::Center), |ui| {
                                    ui.vertical(|ui| {
                                        ui.add_space(28.0);
                                        if self.renaming_device {
                                            ui.horizontal(|ui| {
                                                let te = ui.add(
                                                    egui::TextEdit::singleline(&mut self.custom_device_name)
                                                        .desired_width(145.0)
                                                        .hint_text("Device name"),
                                                );
                                                let save_now = (te.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)))
                                                    || action_button(ui, p, true, "Save").clicked();
                                                if save_now {
                                                    let mut sh = self.shared.lock().unwrap();
                                                    sh.cfg.phone_name = self.custom_device_name.trim().to_string();
                                                    sh.cfg.save();
                                                    self.renaming_device = false;
                                                }
                                            });
                                        } else {
                                            ui.horizontal(|ui| {
                                                ui.spacing_mut().item_spacing.x = 6.0;
                                                ui.add(egui::Label::new(RichText::new(&display_name).strong().size(18.0).color(p.ink)).truncate());
                                                let (er, eresp) = ui.allocate_exact_size(Vec2::splat(20.0), egui::Sense::click());
                                                let ec = if eresp.hovered() { p.red } else { p.muted };
                                                draw_pencil_icon(ui.painter(), er.center(), ec);
                                                if eresp.on_hover_text("Rename device").clicked() {
                                                    self.custom_device_name = display_name.clone();
                                                    self.renaming_device = true;
                                                }
                                            });
                                        }
                                        ui.add_space(2.0);
                                        ui.add(egui::Label::new(RichText::new(&subtitle).size(12.5).color(p.muted)).truncate());
                                        ui.add_space(10.0);
                                        ui.horizontal(|ui| {
                                            ui.spacing_mut().item_spacing.x = 8.0;
                                            // Real route + RTT pill
                                            let route_id = pinfo.as_ref().map(|x| x.route).unwrap_or(0);
                                            let conn_txt = if is_connected {
                                                let route_name = match route_id {
                                                    1 => "Direct",
                                                    2 => "Relay",
                                                    _ => "Wi-Fi",
                                                };
                                                let rtt = pinfo.as_ref().map(|x| x.rtt_ms).unwrap_or(0);
                                                if rtt > 0 {
                                                    format!("{route_name} · {rtt} ms")
                                                } else {
                                                    route_name.to_string()
                                                }
                                            } else {
                                                "Unlinked".to_string()
                                            };
                                            let text_w = ui.painter().layout_no_wrap(
                                                conn_txt.clone(),
                                                egui::FontId::proportional(11.5),
                                                p.ink,
                                            ).size().x;
                                            let pill_w = (text_w + 36.0).max(86.0);
                                            let (rr, _) = ui.allocate_exact_size(Vec2::new(pill_w, 28.0), egui::Sense::hover());
                                            ui.painter().rect_filled(rr, CornerRadius::same(14), hero_pill);
                                            let icon_c = Pos2::new(rr.left() + 16.0, rr.center().y);
                                            if !is_connected {
                                                ui.painter().circle_filled(icon_c, 3.5, p.muted);
                                            } else if route_id == 1 {
                                                draw_plug_icon(ui.painter(), icon_c, p.ink);
                                            } else {
                                                draw_wifi_small(ui.painter(), icon_c, p.ink);
                                            }
                                            ui.painter().text(
                                                Pos2::new(rr.left() + 28.0, rr.center().y),
                                                egui::Align2::LEFT_CENTER,
                                                &conn_txt,
                                                egui::FontId::proportional(11.5),
                                                p.ink,
                                            );
                                            // Real Disconnect pill when connected, Pair phone when unlinked
                                            let act_lbl = if is_connected { "Disconnect" } else { "Pair phone" };
                                            let (pr, presp) = ui.allocate_exact_size(Vec2::new(86.0, 28.0), egui::Sense::click());
                                            let pfill = if presp.hovered() { mix_color(hero_pill, p.red, 0.25) } else { hero_pill };
                                            ui.painter().rect_filled(pr, CornerRadius::same(14), pfill);
                                            ui.painter().text(pr.center(), egui::Align2::CENTER_CENTER, act_lbl, egui::FontId::proportional(11.5), p.ink);
                                            if presp.clicked() {
                                                if is_connected {
                                                    self.shared.lock().unwrap().disconnect_req = true;
                                                    self.toast("Disconnecting phone…");
                                                } else {
                                                    self.tab = Tab::Pair;
                                                    if self.qr_tex.is_none() {
                                                        self.refresh_qr(ctx);
                                                    }
                                                }
                                            }
                                        });
                                    });
                                });

                                // 3. Vertical divider
                                let (div_r, _) = ui.allocate_exact_size(Vec2::new(1.0, 108.0), egui::Sense::hover());
                                ui.painter().line_segment(
                                    [Pos2::new(div_r.center().x, div_r.top()), Pos2::new(div_r.center().x, div_r.bottom())],
                                    Stroke::new(1.0_f32, mix_color(p.line, p.ink, 0.14)),
                                );

                                // 4. Right section: NectarLink Media Player (This PC GSMTC <-> Phone MediaSession)
                                let pc_media = self.pc_media_state.lock().unwrap().clone();
                                if let Some(ref pm) = pc_media {
                                    let k = format!("{}|{}", pm.title, pm.artist);
                                    if self.pc_media_art_tex.as_ref().is_none_or(|(tk, _)| tk != &k) {
                                        if let Some(ref bytes) = pm.art {
                                            if let Ok(img) = image::load_from_memory(bytes) {
                                            let mut rgba = img.to_rgba8();
                                                round_rgba_corners(&mut rgba, 0.22);
                                                let ci = ColorImage::from_rgba_unmultiplied(
                                                    [rgba.width() as usize, rgba.height() as usize],
                                                    rgba.as_raw(),
                                                );
                                                let tex = ctx.load_texture(format!("pc-art-{k}"), ci, egui::TextureOptions::LINEAR);
                                                self.pc_media_art_tex = Some((k, tex));
                                            }
                                        } else {
                                            self.pc_media_art_tex = None;
                                        }
                                    }
                                }
                                let has_pc_media = pc_media.as_ref().is_some_and(|m| !m.title.is_empty());
                                let has_phone_media = pmedia.as_ref().is_some_and(|m| !m.title.is_empty());
                                let use_pc = if self.media_source_pc {
                                    has_pc_media || !has_phone_media
                                } else {
                                    !has_phone_media && has_pc_media
                                };
                                let (m_playing, m_title, m_artist, m_app, m_pos, m_dur) = if use_pc {
                                    if let Some(ref pm) = pc_media {
                                        (pm.playing, pm.title.as_str(), pm.artist.as_str(), pm.app.as_str(), pm.pos_ms, pm.dur_ms)
                                    } else {
                                        (false, "", "", "", 0, 0)
                                    }
                                } else {
                                    let pm_playing = pmedia.as_ref().is_some_and(|m| m.playing);
                                    let pm_title = pmedia.as_ref().map(|m| m.title.as_str()).unwrap_or("");
                                    let pm_artist = pmedia.as_ref().map(|m| m.artist.as_str()).unwrap_or("");
                                    (pm_playing, pm_title, pm_artist, "Phone", 0, 0)
                                };

                                ui.allocate_ui_with_layout(Vec2::new(ui.available_width(), 144.0), egui::Layout::left_to_right(egui::Align::Center), |ui| {
                                    if m_title.is_empty() {
                                        // Exact NectarLink empty state: centered music note box + "Media player" / "Nothing playing"
                                        ui.horizontal(|ui| {
                                            ui.spacing_mut().item_spacing.x = 12.0;
                                            let (mr, _) = ui.allocate_exact_size(Vec2::splat(42.0), egui::Sense::hover());
                                            ui.painter().rect_filled(mr, CornerRadius::same(12), hero_halo);
                                            let mc = mr.center();
                                            ui.painter().circle_filled(Pos2::new(mc.x - 3.5, mc.y + 4.5), 3.0, p.ink);
                                            ui.painter().circle_filled(Pos2::new(mc.x + 5.5, mc.y + 2.5), 3.0, p.ink);
                                            ui.painter().line_segment([Pos2::new(mc.x - 1.0, mc.y + 4.5), Pos2::new(mc.x - 1.0, mc.y - 6.0)], Stroke::new(1.6_f32, p.ink));
                                            ui.painter().line_segment([Pos2::new(mc.x + 8.0, mc.y + 2.5), Pos2::new(mc.x + 8.0, mc.y - 8.0)], Stroke::new(1.6_f32, p.ink));
                                            ui.painter().line_segment([Pos2::new(mc.x - 1.0, mc.y - 6.0), Pos2::new(mc.x + 8.0, mc.y - 8.0)], Stroke::new(2.0_f32, p.ink));
                                            ui.vertical(|ui| {
                                                ui.spacing_mut().item_spacing.y = 2.0;
                                                ui.label(RichText::new("Media player").strong().size(13.5).color(p.ink));
                                                ui.label(RichText::new("Nothing playing").size(11.5).color(p.muted));
                                            });
                                        });
                                    } else {
                                        ui.vertical(|ui| {
                                            ui.add_space(10.0);
                                            ui.spacing_mut().item_spacing.y = 9.0;

                                            // Top row: status dots/EQ + compact source pill + app name | 4 right action icons
                                            ui.horizontal(|ui| {
                                                let row_w = ui.available_width();
                                                let right_icons_w = 104.0_f32;
                                                let left_slot_w = (row_w - right_icons_w).max(90.0);
                                                ui.allocate_ui_with_layout(Vec2::new(left_slot_w, 24.0), egui::Layout::left_to_right(egui::Align::Center), |ui| {
                                                    ui.spacing_mut().item_spacing.x = 8.0;
                                                    let (eq_r, _) = ui.allocate_exact_size(Vec2::new(14.0, 14.0), egui::Sense::hover());
                                                    if m_playing {
                                                        draw_eq_bars(ui.painter(), eq_r.center(), p.red, true);
                                                    } else {
                                                        draw_dots_icon(ui.painter(), eq_r.center(), p.ink);
                                                    }

                                                    let src_lbl = if use_pc { "This PC" } else { "Phone" };
                                                    let src_tw = ui.painter().layout_no_wrap(src_lbl.to_string(), egui::FontId::proportional(11.0), p.ink).size().x;
                                                    let (src_r, src_resp) = ui.allocate_exact_size(Vec2::new(src_tw + 28.0, 22.0), egui::Sense::click());
                                                    let src_bg = if src_resp.hovered() { mix_color(hero_pill, p.red, 0.25) } else { hero_pill };
                                                    ui.painter().rect_filled(src_r, CornerRadius::same(11), src_bg);
                                                    let ic_pos = Pos2::new(src_r.left() + 13.0, src_r.center().y);
                                                    if use_pc {
                                                        draw_monitor_small(ui.painter(), ic_pos, p.ink);
                                                    } else {
                                                        draw_phone_small(ui.painter(), ic_pos, p.ink);
                                                    }
                                                    ui.painter().text(
                                                        Pos2::new(src_r.left() + 23.0, src_r.center().y),
                                                        egui::Align2::LEFT_CENTER,
                                                        src_lbl,
                                                        egui::FontId::proportional(11.0),
                                                        p.ink,
                                                    );
                                                    if src_resp.on_hover_text("Switch media source (This PC / Phone)").clicked() {
                                                        self.media_source_pc = !self.media_source_pc;
                                                    }

                                                    if !m_app.is_empty() && use_pc {
                                                        ui.add(egui::Label::new(RichText::new(m_app).size(11.5).color(p.muted)).truncate());
                                                    }
                                                });

                                                // Push 4 action icons to the right
                                                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                                    ui.spacing_mut().item_spacing.x = 4.0;
                                                    let (chev_r, chev_resp) = ui.allocate_exact_size(Vec2::splat(22.0), egui::Sense::click());
                                                    draw_chevron_icon(ui.painter(), chev_r.center(), self.media_expanded, if chev_resp.hovered() { p.red } else { p.muted });
                                                    if chev_resp.on_hover_text("Toggle details").clicked() {
                                                        self.media_expanded = !self.media_expanded;
                                                    }

                                                    let (venn_r, venn_resp) = ui.allocate_exact_size(Vec2::splat(22.0), egui::Sense::click());
                                                    draw_venn_icon(ui.painter(), venn_r.center(), if venn_resp.hovered() { p.red } else { p.muted });
                                                    if venn_resp.on_hover_text("Sound & display").clicked() {
                                                        self.sound_display_open = !self.sound_display_open;
                                                    }

                                                    let (dev_r, dev_resp) = ui.allocate_exact_size(Vec2::splat(22.0), egui::Sense::click());
                                                    draw_phone_small(ui.painter(), dev_r.center(), if !use_pc || dev_resp.hovered() { p.red } else { p.muted });
                                                    if dev_resp.on_hover_text(if use_pc { "Switch to Phone media" } else { "Switch to This PC media" }).clicked() {
                                                        self.media_source_pc = !self.media_source_pc;
                                                    }

                                                    let (pop_r, pop_resp) = ui.allocate_exact_size(Vec2::splat(22.0), egui::Sense::click());
                                                    draw_open_in_new_icon(ui.painter(), pop_r.center(), if self.media_popout || pop_resp.hovered() { p.red } else { p.muted });
                                                    if pop_resp.on_hover_text("Pop out Now playing").clicked() {
                                                        self.media_popout = !self.media_popout;
                                                    }
                                                });
                                            });

                                            // Middle row: album art | title & artist | Prev / Play-Pause / Next
                                            ui.horizontal(|ui| {
                                                ui.spacing_mut().item_spacing.x = 10.0;
                                                let (mr, _) = ui.allocate_exact_size(Vec2::splat(42.0), egui::Sense::hover());
                                                if use_pc {
                                                    if let Some((_, ref tex)) = self.pc_media_art_tex {
                                                        ui.painter().image(
                                                            tex.id(),
                                                            mr,
                                                            Rect::from_min_max(Pos2::ZERO, Pos2::new(1.0, 1.0)),
                                                            Color32::WHITE,
                                                        );
                                                    } else {
                                                        ui.painter().rect_filled(mr, CornerRadius::same(10), hero_halo);
                                                        let mc = mr.center();
                                                        let nc = if m_playing { p.red } else { p.ink };
                                                        ui.painter().circle_filled(Pos2::new(mc.x - 3.5, mc.y + 4.5), 3.0, nc);
                                                        ui.painter().circle_filled(Pos2::new(mc.x + 5.5, mc.y + 2.5), 3.0, nc);
                                                        ui.painter().line_segment([Pos2::new(mc.x - 1.0, mc.y + 4.5), Pos2::new(mc.x - 1.0, mc.y - 6.0)], Stroke::new(1.6_f32, nc));
                                                        ui.painter().line_segment([Pos2::new(mc.x + 8.0, mc.y + 2.5), Pos2::new(mc.x + 8.0, mc.y - 8.0)], Stroke::new(1.6_f32, nc));
                                                        ui.painter().line_segment([Pos2::new(mc.x - 1.0, mc.y - 6.0), Pos2::new(mc.x + 8.0, mc.y - 8.0)], Stroke::new(2.0_f32, nc));
                                                    }
                                                } else {
                                                    ui.painter().rect_filled(mr, CornerRadius::same(10), hero_halo);
                                                    let mc = mr.center();
                                                    let nc = if m_playing { p.red } else { p.ink };
                                                    ui.painter().circle_filled(Pos2::new(mc.x - 3.5, mc.y + 4.5), 3.0, nc);
                                                    ui.painter().circle_filled(Pos2::new(mc.x + 5.5, mc.y + 2.5), 3.0, nc);
                                                    ui.painter().line_segment([Pos2::new(mc.x - 1.0, mc.y + 4.5), Pos2::new(mc.x - 1.0, mc.y - 6.0)], Stroke::new(1.6_f32, nc));
                                                    ui.painter().line_segment([Pos2::new(mc.x + 8.0, mc.y + 2.5), Pos2::new(mc.x + 8.0, mc.y - 8.0)], Stroke::new(1.6_f32, nc));
                                                    ui.painter().line_segment([Pos2::new(mc.x - 1.0, mc.y - 6.0), Pos2::new(mc.x + 8.0, mc.y - 8.0)], Stroke::new(2.0_f32, nc));
                                                }

                                                let text_w = (ui.available_width() - 104.0).max(60.0);
                                                ui.allocate_ui_with_layout(Vec2::new(text_w, 42.0), egui::Layout::top_down(egui::Align::LEFT), |ui| {
                                                    ui.add_space(3.0);
                                                    ui.add(egui::Label::new(RichText::new(m_title).strong().size(13.0).color(p.ink)).truncate());
                                                    let sub_lbl = if !m_artist.is_empty() {
                                                        m_artist
                                                    } else if use_pc {
                                                        "Windows media"
                                                    } else {
                                                        "Phone media"
                                                    };
                                                    ui.add(egui::Label::new(RichText::new(sub_lbl).size(11.5).color(p.muted)).truncate());
                                                });

                                                let (prev_r, prev_resp) = ui.allocate_exact_size(Vec2::splat(26.0), egui::Sense::click());
                                                draw_media_skip(ui.painter(), prev_r.center(), true, if prev_resp.hovered() { p.red } else { p.ink });
                                                if prev_resp.on_hover_text("Previous").clicked() {
                                                    if use_pc {
                                                        std::thread::spawn(|| crate::media::control(2));
                                                    } else {
                                                        self.send_phone_cmd(17, 1);
                                                    }
                                                }

                                                let (pp_r, pp_resp) = ui.allocate_exact_size(Vec2::splat(36.0), egui::Sense::click());
                                                let pp_fill = if pp_resp.hovered() { mix_color(hero_pill, p.red, 0.35) } else { hero_pill };
                                                ui.painter().circle_filled(pp_r.center(), 17.0, pp_fill);
                                                draw_media_play_pause(ui.painter(), pp_r.center(), m_playing, p.ink);
                                                if pp_resp.on_hover_text(if m_playing { "Pause" } else { "Play" }).clicked() {
                                                    if use_pc {
                                                        std::thread::spawn(|| crate::media::control(0));
                                                    } else {
                                                        self.send_phone_cmd(15, 1);
                                                    }
                                                }

                                                let (next_r, next_resp) = ui.allocate_exact_size(Vec2::splat(26.0), egui::Sense::click());
                                                draw_media_skip(ui.painter(), next_r.center(), false, if next_resp.hovered() { p.red } else { p.ink });
                                                if next_resp.on_hover_text("Next").clicked() {
                                                    if use_pc {
                                                        std::thread::spawn(|| crate::media::control(1));
                                                    } else {
                                                        self.send_phone_cmd(16, 1);
                                                    }
                                                }
                                            });

                                            // Bottom progress bar + timestamps (0:23 / -1:46)
                                            let frac = if m_dur > 0 {
                                                (m_pos as f32 / m_dur as f32).clamp(0.0, 1.0)
                                            } else if m_playing {
                                                0.35
                                            } else {
                                                0.0
                                            };
                                            let (bar_r, bar_resp) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 10.0), egui::Sense::click());
                                            let track_r = Rect::from_center_size(bar_r.center(), Vec2::new(bar_r.width(), 3.5));
                                            ui.painter().rect_filled(track_r, CornerRadius::same(2), mix_color(p.line, p.ink, 0.14));
                                            if frac > 0.0 {
                                                let fill_r = Rect::from_min_size(track_r.min, Vec2::new(track_r.width() * frac, 3.5));
                                                ui.painter().rect_filled(fill_r, CornerRadius::same(2), p.red);
                                                if m_dur > 0 {
                                                    ui.painter().circle_filled(Pos2::new(fill_r.right(), fill_r.center().y), 3.2, Color32::WHITE);
                                                    ui.painter().circle_stroke(Pos2::new(fill_r.right(), fill_r.center().y), 3.2, Stroke::new(1.2_f32, p.red));
                                                }
                                            }
                                            if use_pc && m_dur > 0 && bar_resp.clicked() {
                                                if let Some(pos) = bar_resp.interact_pointer_pos() {
                                                    let rel = ((pos.x - track_r.left()) / track_r.width()).clamp(0.0, 1.0);
                                                    let target_ms = (rel as f64 * m_dur as f64) as u64;
                                                    std::thread::spawn(move || crate::media::seek(target_ms));
                                                }
                                            }

                                            if m_dur > 0 {
                                                ui.horizontal(|ui| {
                                                    ui.label(RichText::new(fmt_media_time(m_pos)).size(10.5).color(p.muted));
                                                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                                        let right_txt = if self.media_show_remaining {
                                                            format!("-{}", fmt_media_time(m_dur.saturating_sub(m_pos)))
                                                        } else {
                                                            fmt_media_time(m_dur)
                                                        };
                                                        if ui
                                                            .add(egui::Label::new(RichText::new(right_txt).size(10.5).color(p.muted)).sense(egui::Sense::click()))
                                                            .on_hover_text("Toggle remaining / total time")
                                                            .clicked()
                                                        {
                                                            self.media_show_remaining = !self.media_show_remaining;
                                                        }
                                                    });
                                                });
                                            }

                                            if self.media_expanded {
                                                ui.horizontal(|ui| {
                                                    ui.spacing_mut().item_spacing.x = 8.0;
                                                    let (sp_r, _) = ui.allocate_exact_size(Vec2::splat(16.0), egui::Sense::hover());
                                                    draw_speaker_shape(ui.painter(), sp_r.center(), Stroke::new(1.3_f32, p.muted));
                                                    let mut pc_vol = crate::media::info().volume as f32;
                                                    if ui.add(egui::Slider::new(&mut pc_vol, 0.0..=100.0).show_value(false)).changed() {
                                                        let v = pc_vol.round() as u8;
                                                        std::thread::spawn(move || crate::media::set_volume(v));
                                                    }
                                                    ui.label(RichText::new(format!("{}%", pc_vol.round() as u8)).size(10.5).color(p.muted));
                                                });
                                            }
                                        });
                                    }
                                });
                            });
                        });

                    ui.add_space(16.0);

                    // Quick actions 4x2 grid — dual-action tiles matching NectarLink reference
                    card_frame(ui, p, |ui| {
                        ui.label(head_text("Quick actions", 14.0, p.ink));
                        ui.add_space(12.0);
                        let gap = 10.0;
                        let tile_w = ((ui.available_width() - gap * 3.0) / 4.0).max(88.0);
                        let tile_h = 98.0;
                        let actions: [(&str, Option<&str>, u8, bool); 6] = [
                            ("Mirror screen", None, 0, true),
                            ("Send files", None, 1, true),
                            ("Send clipboard", None, 2, true),
                            ("Find phone", None, 3, true),
                            ("Take photo", None, 4, true),
                            ("Phone as webcam", Some("Phone camera"), 5, true),
                        ];
                        for row in 0..2 {
                            let count = if row == 0 { 4 } else { 2 };
                            ui.horizontal(|ui| {
                                ui.spacing_mut().item_spacing.x = gap;
                                for col in 0..count {
                                    let (title, sub, kind, has_secondary) = actions[row * 4 + col];
                                    let (r, _) = ui.allocate_exact_size(Vec2::new(tile_w, tile_h), egui::Sense::hover());
                                    let sec_r = Rect::from_center_size(Pos2::new(r.right() - 22.0, r.top() + 26.0), Vec2::splat(28.0));
                                    let sec_resp = if has_secondary {
                                        Some(ui.interact(sec_r, ui.id().with(("qa_sec", kind)), egui::Sense::click()))
                                    } else {
                                        None
                                    };
                                    let main_resp = ui.interact(r, ui.id().with(("qa_main", kind)), egui::Sense::click());
                                    let sec_hov = sec_resp.as_ref().is_some_and(|sr| sr.hovered());
                                    let hov = main_resp.hovered() && !sec_hov;

                                    let fill = if hov { mix_color(p.raised, p.red, 0.14) } else { p.raised };
                                    ui.painter().rect_filled(r, CornerRadius::same(18), fill);
                                    if hov {
                                        ui.painter().rect_stroke(r, CornerRadius::same(18), Stroke::new(1.0_f32, mix_color(p.line, p.red, 0.55)), egui::StrokeKind::Inside);
                                    }

                                    // Top-left circular icon badge (36px)
                                    let badge_c = Pos2::new(r.left() + 30.0, r.top() + 30.0);
                                    let badge_fill = if hov { p.red } else { mix_color(p.card, p.ink, 0.08) };
                                    ui.painter().circle_filled(badge_c, 18.0, badge_fill);
                                    let ic_col = if hov { Color32::WHITE } else { p.ink };
                                    draw_action_icon(ui.painter(), badge_c, kind, ic_col);

                                    // Optional top-right secondary icon button
                                    if has_secondary {
                                        if sec_hov {
                                            ui.painter().circle_filled(sec_r.center(), 14.0, mix_color(p.card, p.red, 0.22));
                                        }
                                        let sc = if sec_hov { p.red } else { p.muted };
                                        draw_action_secondary_icon(ui.painter(), sec_r.center(), kind, sc);
                                    }

                                    // Bottom-left label (with optional subtitle like "Phone camera")
                                    let title_y = if sub.is_some() { r.bottom() - 28.0 } else { r.bottom() - 20.0 };
                                    ui.painter().text(
                                        Pos2::new(r.left() + 14.0, title_y),
                                        egui::Align2::LEFT_CENTER,
                                        title,
                                        egui::FontId::proportional(12.2),
                                        p.ink,
                                    );
                                    if let Some(sub_txt) = sub {
                                        ui.painter().text(
                                            Pos2::new(r.left() + 14.0, r.bottom() - 13.0),
                                            egui::Align2::LEFT_CENTER,
                                            sub_txt,
                                            egui::FontId::proportional(10.5),
                                            p.muted,
                                        );
                                    }

                                    if let Some(sr) = sec_resp {
                                        if sr.clicked() {
                                            match kind {
                                                0 => self.tab = Tab::Apps,
                                                1 => tray::open_received(),
                                                2 => self.tab = Tab::Chat,
                                                3 => {
                                                    self.send_phone_cmd(10, 0);
                                                    self.toast("Stopped ringing phone");
                                                }
                                                4 => tray::open_received(),
                                                5 => self.tab = Tab::Settings,
                                                _ => {}
                                            }
                                            continue;
                                        }
                                    }
                                    if main_resp.clicked() && !sec_hov {
                                        match kind {
                                            0 => self.tab = Tab::Apps,
                                            1 => tray::post_command(crate::ui_hwnd(), tray::CMD_SEND_FILE),
                                            2 => {
                                                if let Some(txt) = crate::clip::get().filter(|t| !t.trim().is_empty()) {
                                                    chat::add("pc", &chat::pc_name(), "text", txt.trim(), None);
                                                    self.toast("Clipboard sent to phone chat");
                                                } else {
                                                    self.toast("PC clipboard is empty");
                                                }
                                            }
                                            3 => {
                                                self.send_phone_cmd(10, 1);
                                                self.toast("Ringing phone… (tap top-right icon to stop)");
                                            }
                                            4 => {
                                                let sh = self.shared.clone();
                                                std::thread::spawn(move || {
                                                    if let Ok(png) = crate::camera::capture_png_timeout(std::time::Duration::from_secs(5)) {
                                                        let dir = crate::files::download_dir();
                                                        let _ = std::fs::create_dir_all(&dir);
                                                        let ts = std::time::SystemTime::now()
                                                            .duration_since(std::time::UNIX_EPOCH)
                                                            .map(|d| d.as_secs())
                                                            .unwrap_or(0);
                                                        let path = dir.join(format!("photo_{ts}.png"));
                                                        if std::fs::write(&path, &png).is_ok() {
                                                            let _ = chat::add_local_file("pc", &chat::pc_name(), &path, "", None);
                                                        }
                                                    }
                                                    let _ = sh;
                                                });
                                                self.toast("Capturing photo…");
                                            }
                                            5 => {
                                                self.send_phone_cmd(19, 1);
                                                self.tab = Tab::Apps;
                                                self.toast("Requested Phone as webcam (open More > Webcam on phone if needed)");
                                            }
                                            _ => {}
                                        }
                                    }
                                }
                            });
                            if row == 0 {
                                ui.add_space(gap);
                            }
                        }
                    });
                });

                // RIGHT COLUMN: Real Live 5x2 Controls + Live Quick Note + Chat shortcut
                ui.allocate_ui_with_layout(Vec2::new(right_w, 0.0), egui::Layout::top_down(egui::Align::LEFT), |ui| {
                    ui.set_width(right_w);

                    card_frame(ui, p, |ui| {
                        ui.horizontal(|ui| {
                            ui.label(head_text("Phone controls", 14.0, p.ink));
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                let btn_lbl = if self.sound_display_open { "Less" } else { "Sound and display" };
                                if action_button(ui, p, false, btn_lbl).clicked() {
                                    self.sound_display_open = !self.sound_display_open;
                                }
                            });
                        });
                        ui.add_space(10.0);
                        let gap = 7.0;
                        let tile_w = ((ui.available_width() - gap * 4.0) / 5.0).max(48.0);
                        let controls = [
                            ("DND", 0usize, true),
                            ("Torch", 1usize, true),
                            ("Wi-Fi", 2usize, true),
                            ("BT", 3usize, true),
                            ("Location", 4usize, true),
                            ("Hotspot", 5usize, true),
                            ("Speaker", 6usize, true),
                            ("Video", 7usize, false),
                            ("Phone sound", 8usize, true),
                            ("Mic", 9usize, true),
                        ];
                        for row in 0..2 {
                            ui.horizontal(|ui| {
                                ui.spacing_mut().item_spacing.x = gap;
                                for col in 0..5 {
                                    let (lbl, idx, enabled) = controls[row * 5 + col];
                                    let lit = enabled && self.phone_toggles[idx];
                                    let (r, resp) = ui.allocate_exact_size(Vec2::new(tile_w, 60.0), egui::Sense::click());
                                    let fill = if !enabled {
                                        mix_color(p.card, p.raised, 0.45)
                                    } else if lit {
                                        p.red
                                    } else if resp.hovered() {
                                        mix_color(p.raised, p.red, 0.14)
                                    } else {
                                        p.raised
                                    };
                                    ui.painter().rect_filled(r, CornerRadius::same(14), fill);
                                    let col_fg = if !enabled {
                                        mix_color(p.muted, p.card, 0.35)
                                    } else if lit {
                                        Color32::WHITE
                                    } else {
                                        p.ink
                                    };
                                    draw_control_icon(ui.painter(), Pos2::new(r.center().x, r.top() + 21.0), idx as u8, col_fg);
                                    ui.painter().text(Pos2::new(r.center().x, r.bottom() - 14.0), egui::Align2::CENTER_CENTER, lbl, egui::FontId::proportional(10.0), col_fg);
                                    let resp = if idx == 7 && !enabled {
                                        resp.on_hover_text("Play a video on this PC first")
                                    } else {
                                        resp
                                    };
                                    if resp.clicked() && enabled {
                                        self.phone_toggles[idx] = !self.phone_toggles[idx];
                                        let on = self.phone_toggles[idx];
                                        match idx {
                                            0 => self.send_phone_cmd(1, on as u8), // DND
                                            1 => self.send_phone_cmd(2, on as u8), // Torch
                                            2 | 3 | 4 | 5 => {
                                                let elevated = self.shared.lock().unwrap().phone_info.as_ref().is_some_and(|i| i.elevated);
                                                if elevated {
                                                    if idx == 2 && !on && !self.confirm_wifi_off {
                                                        self.phone_toggles[2] = true;
                                                        self.confirm_wifi_off = true;
                                                        self.toast("Tap Wi-Fi again to turn off (may drop connection)");
                                                    } else {
                                                        if idx == 2 {
                                                            self.confirm_wifi_off = false;
                                                        }
                                                        let cmd = match idx {
                                                            2 => 11,
                                                            3 => 12,
                                                            4 => 13,
                                                            _ => 14,
                                                        };
                                                        self.send_phone_cmd(cmd, on as u8);
                                                    }
                                                } else {
                                                    self.phone_toggles[idx] = !on;
                                                    self.confirm_wifi_off = false;
                                                    self.toast(format!("Start Elevated helper on phone Settings to toggle {lbl}"));
                                                }
                                            }
                                            6 => {
                                                self.send_phone_cmd(18, on as u8);
                                                self.toast(if on { "Speaker streaming requested" } else { "Speaker streaming stopped" });
                                            }
                                            8 => {
                                                std::thread::spawn(move || crate::media::set_muted(on));
                                                self.toast(if on { "PC audio muted for phone sound" } else { "PC audio unmuted" });
                                            }
                                            9 => {
                                                let mut s = self.shared.lock().unwrap();
                                                s.cfg.mic_allowed = on;
                                                s.cfg.save();
                                            }
                                            _ => self.toast(format!("{lbl}: {}", if on { "On" } else { "Off" })),
                                        }
                                    }
                                }
                            });
                            if row == 0 {
                                ui.add_space(gap);
                            }
                        }

                        if self.sound_display_open {
                            ui.add_space(12.0);
                            // 3-way segmented pill: Ring | Vibrate | Silent
                            egui::Frame::NONE
                                .fill(p.pressed)
                                .corner_radius(16.0)
                                .inner_margin(4.0)
                                .show(ui, |ui| {
                                    ui.set_width(ui.available_width());
                                    let seg_w = (ui.available_width() - 8.0) / 3.0;
                                    ui.horizontal(|ui| {
                                        ui.spacing_mut().item_spacing.x = 4.0;
                                        for (m, lbl) in [(0u8, "Ring"), (1u8, "Vibrate"), (2u8, "Silent")] {
                                            let active = self.phone_ringer == m;
                                            let (sr, sresp) = ui.allocate_exact_size(Vec2::new(seg_w, 30.0), egui::Sense::click());
                                            if active {
                                                ui.painter().rect_filled(sr, CornerRadius::same(13), p.card);
                                            }
                                            ui.painter().text(
                                                sr.center(),
                                                egui::Align2::CENTER_CENTER,
                                                lbl,
                                                egui::FontId::proportional(12.5),
                                                if active { p.ink } else { p.muted },
                                            );
                                            if sresp.clicked() {
                                                self.phone_ringer = m;
                                                self.send_phone_cmd(3, m);
                                            }
                                        }
                                    });
                                });

                            ui.add_space(12.0);
                            let ring_mode = self.phone_ringer == 0;
                            let mut pending_cmds: Vec<(u8, u8)> = Vec::new();
                            for (lbl, cmd_id, val, enabled, hint) in [
                                ("Volume", 4u8, &mut self.phone_vol, true, None),
                                ("Ring volume", 5u8, &mut self.phone_ring_vol, true, None),
                                (
                                    "Notification volume",
                                    6u8,
                                    &mut self.phone_notif_vol,
                                    ring_mode,
                                    if ring_mode { None } else { Some("Choose Ring to change this.") },
                                ),
                                ("Alarm volume", 7u8, &mut self.phone_alarm_vol, true, None),
                                ("Brightness", 8u8, &mut self.phone_brightness, true, None),
                            ] {
                                let txt_col = if enabled { p.ink } else { p.muted };
                                ui.horizontal(|ui| {
                                    ui.spacing_mut().item_spacing.x = 7.0;
                                    let (ir, _) = ui.allocate_exact_size(Vec2::splat(16.0), egui::Sense::hover());
                                    draw_slider_icon(ui.painter(), ir.center(), cmd_id, txt_col);
                                    ui.label(RichText::new(lbl).size(12.5).color(txt_col));
                                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                        ui.label(RichText::new(format!("{}%", *val)).size(12.0).color(p.muted));
                                    });
                                });
                                let changed = accent_slider(ui, p, ui.id().with(("pc_sl", cmd_id)), val, enabled);
                                if changed {
                                    pending_cmds.push((cmd_id, *val));
                                }
                                if let Some(h) = hint {
                                    ui.label(RichText::new(h).size(11.0).color(p.muted));
                                }
                                ui.add_space(6.0);
                            }
                            for (cmd_id, v) in pending_cmds {
                                self.send_phone_cmd(cmd_id, v);
                            }

                            ui.add_space(4.0);
                            ui.horizontal(|ui| {
                                ui.label(RichText::new("Automatic brightness").size(13.0).color(p.ink));
                                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                    let before = self.phone_auto_bright;
                                    let _ = pill_switch(ui, p, &mut self.phone_auto_bright);
                                    if self.phone_auto_bright != before {
                                        self.send_phone_cmd(9, self.phone_auto_bright as u8);
                                    }
                                });
                            });
                        }
                    });

                    ui.add_space(16.0);

                    // Type on phone card (matching NectarLink collapsed Start + active Stop / Paste box)
                    card_frame(ui, p, |ui| {
                        let typing_name = {
                            let sh = self.shared.lock().unwrap();
                            if !sh.cfg.phone_name.trim().is_empty() {
                                sh.cfg.phone_name.trim().to_string()
                            } else {
                                device_name.clone()
                            }
                        };
                        ui.horizontal(|ui| {
                            ui.label(RichText::new("Type on phone").strong().size(14.0).color(p.ink));
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                let label = if self.type_open { "Stop" } else { "Start" };
                                let fill = if self.type_open { p.red } else { p.raised };
                                let fg = if self.type_open { Color32::WHITE } else { p.ink };
                                let (br, bresp) = ui.allocate_exact_size(Vec2::new(62.0, 30.0), egui::Sense::click());
                                let bfill = if bresp.hovered() { mix_color(fill, p.ink, 0.12) } else { fill };
                                ui.painter().rect_filled(br, CornerRadius::same(15), bfill);
                                ui.painter().text(br.center(), egui::Align2::CENTER_CENTER, label, egui::FontId::proportional(12.0), fg);
                                if bresp.clicked() {
                                    self.type_open = !self.type_open;
                                    self.type_draft.clear();
                                }
                            });
                        });
                        if self.type_open {
                            let elev_on = self.shared.lock().unwrap().phone_info.as_ref().is_some_and(|i| i.elevated);
                            let stop_esc = ui.input(|i| i.key_pressed(egui::Key::Escape));
                            let do_paste = ui.input(|i| i.modifiers.command && i.key_pressed(egui::Key::V));
                            let allow_keys = !ui.ctx().wants_keyboard_input();
                            let typed: String = if allow_keys {
                                ui.input(|i| {
                                    i.events
                                        .iter()
                                        .filter_map(|ev| match ev {
                                            egui::Event::Text(t) => Some(t.as_str()),
                                            _ => None,
                                        })
                                        .collect()
                                })
                            } else {
                                String::new()
                            };
                            let mut key_codes: Vec<u8> = Vec::new();
                            if allow_keys {
                                ui.input(|i| {
                                    if i.key_pressed(egui::Key::Backspace) {
                                        key_codes.push(67);
                                    }
                                    if i.key_pressed(egui::Key::Enter) {
                                        key_codes.push(66);
                                    }
                                    if i.key_pressed(egui::Key::Tab) {
                                        key_codes.push(61);
                                    }
                                    if i.key_pressed(egui::Key::ArrowUp) {
                                        key_codes.push(19);
                                    }
                                    if i.key_pressed(egui::Key::ArrowDown) {
                                        key_codes.push(20);
                                    }
                                    if i.key_pressed(egui::Key::ArrowLeft) {
                                        key_codes.push(21);
                                    }
                                    if i.key_pressed(egui::Key::ArrowRight) {
                                        key_codes.push(22);
                                    }
                                });
                            }
                            if stop_esc {
                                self.type_open = false;
                                self.type_draft.clear();
                            } else {
                                if !typed.is_empty() {
                                    self.shared.lock().unwrap().phone_type_q.push((0, typed.into_bytes()));
                                }
                                for code in key_codes {
                                    self.shared.lock().unwrap().phone_type_q.push((1, vec![code]));
                                }
                                ui.add_space(6.0);
                                ui.label(RichText::new("Tap a text box on the phone, then type").size(11.5).color(p.muted));
                                ui.add_space(10.0);
                                let mut paste_clicked = false;
                                egui::Frame::NONE
                                    .fill(p.pressed)
                                    .stroke(Stroke::new(1.5_f32, p.red))
                                    .corner_radius(14.0)
                                    .inner_margin(Margin::symmetric(14, 10))
                                    .show(ui, |ui| {
                                        ui.set_width(ui.available_width());
                                        ui.horizontal(|ui| {
                                            ui.vertical(|ui| {
                                                ui.spacing_mut().item_spacing.y = 2.0;
                                                ui.label(RichText::new(format!("Typing on {typing_name}")).strong().size(12.5).color(p.ink));
                                                let hint = if elev_on {
                                                    "Ctrl+V pastes · Esc stops"
                                                } else {
                                                    "Start Elevated helper for live typing · Paste copies to phone"
                                                };
                                                ui.label(RichText::new(hint).size(10.5).color(p.muted));
                                            });
                                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                                let (pr, presp) = ui.allocate_exact_size(Vec2::new(72.0, 28.0), egui::Sense::click());
                                                let pfill = if presp.hovered() { mix_color(p.card, p.red, 0.16) } else { p.pressed };
                                                ui.painter().rect_filled(pr, CornerRadius::same(14), pfill);
                                                ui.painter().rect_stroke(pr, CornerRadius::same(14), Stroke::new(1.0_f32, mix_color(p.line, p.ink, 0.25)), egui::StrokeKind::Inside);
                                                let ic = Pos2::new(pr.left() + 18.0, pr.center().y + 1.0);
                                                ui.painter().rect_stroke(Rect::from_center_size(ic, Vec2::new(8.5, 10.5)), CornerRadius::same(2), Stroke::new(1.2_f32, p.ink), egui::StrokeKind::Inside);
                                                ui.painter().rect_filled(Rect::from_center_size(Pos2::new(ic.x, ic.y - 5.5), Vec2::new(4.5, 2.2)), CornerRadius::same(1), p.ink);
                                                ui.painter().text(Pos2::new(pr.left() + 44.0, pr.center().y), egui::Align2::CENTER_CENTER, "Paste", egui::FontId::proportional(11.5), p.ink);
                                                if presp.clicked() {
                                                    paste_clicked = true;
                                                }
                                            });
                                        });
                                    });
                                if paste_clicked || (do_paste && allow_keys) {
                                    if let Some(txt) = crate::clip::get().filter(|t| !t.trim().is_empty()) {
                                        self.shared.lock().unwrap().phone_type_q.push((2, txt.into_bytes()));
                                        self.toast(if elev_on { "Pasted on phone" } else { "Sent to phone clipboard" });
                                    } else {
                                        self.toast("PC clipboard is empty");
                                    }
                                }
                            }
                        }
                    });

                    ui.add_space(16.0);

                    // Chat shortcut card
                    card_frame(ui, p, |ui| {
                        ui.horizontal(|ui| {
                            ui.label(RichText::new("Chat").strong().size(14.0).color(p.ink));
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                if ui.add(egui::Label::new(RichText::new("Open").size(12.0).color(p.red)).sense(egui::Sense::click())).clicked() {
                                    self.tab = Tab::Chat;
                                }
                            });
                        });
                        ui.add_space(8.0);
                        let chat_name = {
                            let pn = self.shared.lock().unwrap().cfg.phone_name.clone();
                            if !pn.trim().is_empty() { pn } else { device_name.clone() }
                        };
                        let msg = if is_connected { format!("Write a note to {chat_name}") } else { "Open Phone ↔ PC chat".to_string() };
                        ui.horizontal(|ui| {
                            ui.spacing_mut().item_spacing.x = 8.0;
                            let (cr, _) = ui.allocate_exact_size(Vec2::splat(16.0), egui::Sense::hover());
                            draw_chat_note_icon(ui.painter(), cr.center(), p.muted);
                            if ui.add(egui::Label::new(RichText::new(msg).size(12.5).color(p.muted)).sense(egui::Sense::click())).clicked() {
                                self.tab = Tab::Chat;
                            }
                        });
                    });
                });
                    });
                });
            });
        });
    }

    fn draw_messages(&mut self, ui: &mut egui::Ui, p: Palette, connected: &[String]) {
        let notes = self.shared.lock().unwrap().recent_notes.clone();
        ui.horizontal_top(|ui| {
            let total_h = ui.available_height();
            // Left Conversations / Notifications pane
            egui::Frame::NONE
                .fill(p.bg)
                .stroke(Stroke::new(1.0_f32, p.line))
                .inner_margin(14.0)
                .show(ui, |ui| {
                    ui.set_width(310.0);
                    ui.set_min_height((total_h - 28.0).max(200.0));
                    ui.label(RichText::new("Notifications & Chat").strong().size(15.0).color(p.ink));
                    ui.add_space(8.0);
                    ui.add(egui::TextEdit::singleline(&mut self.msg_search).desired_width(f32::INFINITY).hint_text("Search"));
                    ui.add_space(8.0);
                    ui.horizontal_wrapped(|ui| {
                        for f in ["All", "PairUp", "OTP"] {
                            let active = self.msg_filter == f;
                            let btn = egui::Button::new(RichText::new(f).size(11.5).color(if active { Color32::WHITE } else { p.muted }))
                                .fill(if active { p.red } else { p.raised })
                                .corner_radius(12.0);
                            if ui.add(btn).clicked() {
                                self.msg_filter = f;
                            }
                        }
                    });
                    ui.add_space(10.0);
                    egui::ScrollArea::vertical().max_height((total_h - 140.0).max(120.0)).show(ui, |ui| {
                        if self.msg_filter == "All" || self.msg_filter == "PairUp" {
                            let dev = connected.first().cloned().unwrap_or_else(|| "PairUp Chat".to_string());
                            let (rr, rresp) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 54.0), egui::Sense::click());
                            ui.painter().rect(rr, CornerRadius::same(12), if rresp.hovered() { p.raised } else { p.card }, Stroke::new(1.0_f32, p.line), egui::StrokeKind::Inside);
                            ui.painter().text(Pos2::new(rr.left() + 14.0, rr.top() + 18.0), egui::Align2::LEFT_CENTER, &dev, egui::FontId::proportional(13.0), p.ink);
                            ui.painter().text(Pos2::new(rr.left() + 14.0, rr.top() + 36.0), egui::Align2::LEFT_CENTER, "Direct Phone ↔ PC chat", egui::FontId::proportional(11.0), p.muted);
                            if rresp.clicked() {
                                self.tab = Tab::Chat;
                            }
                            ui.add_space(6.0);
                        }
                        let q = self.msg_search.to_lowercase();
                        let mut shown = 0usize;
                        for (title, text) in &notes {
                            let is_otp = title.to_lowercase().contains("otp") || title.to_lowercase().contains("code") || text.to_lowercase().contains("code") || text.to_lowercase().contains("otp");
                            if self.msg_filter == "OTP" && !is_otp { continue; }
                            if self.msg_filter == "PairUp" { continue; }
                            if !q.is_empty() && !title.to_lowercase().contains(&q) && !text.to_lowercase().contains(&q) { continue; }
                            shown += 1;
                            card_frame(ui, p, |ui| {
                                ui.label(RichText::new(title).strong().size(12.5).color(p.ink));
                                ui.label(RichText::new(text).size(11.5).color(p.muted));
                                if is_otp {
                                    ui.add_space(4.0);
                                    if action_button(ui, p, true, "Copy notification").clicked() {
                                        crate::clip::set_secret(text);
                                        self.toast("Copied to clipboard (kept out of history)");
                                    }
                                }
                            });
                            ui.add_space(6.0);
                        }
                        if shown == 0 && self.msg_filter != "PairUp" {
                            ui.add_space(8.0);
                            ui.label(RichText::new("Incoming phone notifications appear here automatically.").size(11.5).color(p.muted));
                        }
                    });
                });

            // Right detail pane
            ui.vertical_centered(|ui| {
                ui.add_space((total_h * 0.30).max(40.0));
                ui.label(RichText::new("Phone notifications & chat").strong().size(16.0).color(p.ink));
                ui.label(RichText::new(format!("{} notification(s) received this session", notes.len())).size(12.5).color(p.muted));
                ui.add_space(10.0);
                if action_button(ui, p, true, "Open Direct Chat").clicked() {
                    self.tab = Tab::Chat;
                }
            });
        });
    }

    fn draw_files(&mut self, ui: &mut egui::Ui, p: Palette) {
        let col_w = ui.available_width().min(820.0);
        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.vertical_centered(|ui| {
                ui.allocate_ui_with_layout(Vec2::new(col_w, 0.0), egui::Layout::top_down(egui::Align::LEFT), |ui| {
                    ui.set_width(col_w);
                    ui.horizontal(|ui| {
                ui.label(RichText::new("Send files to your phone or browse received downloads.").size(13.0).color(p.muted));
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if action_button(ui, p, false, "Received Folder").clicked() {
                        tray::open_received();
                    }
                    if action_button(ui, p, true, "Send File…").clicked() {
                        tray::post_command(crate::ui_hwnd(), tray::CMD_SEND_FILE);
                    }
                });
            });
            ui.add_space(14.0);
            card_frame(ui, p, |ui| {
                ui.vertical_centered(|ui| {
                    ui.add_space(12.0);
                    ui.label(RichText::new("Drop files anywhere on this window to send").strong().size(14.0).color(p.ink));
                    ui.label(RichText::new("Or right-click any file in Explorer → Send to → Pair Up").size(12.0).color(p.muted));
                    ui.add_space(12.0);
                });
            });
            ui.add_space(14.0);

            // Real outbox queue with remove buttons
            let queued: Vec<(usize, String)> = self
                .shared
                .lock()
                .unwrap()
                .outbox
                .iter()
                .enumerate()
                .map(|(i, x)| (i, x.file_name().unwrap_or_default().to_string_lossy().to_string()))
                .collect();
            card_frame(ui, p, |ui| {
                ui.label(RichText::new(format!("Waiting for phone ({})", queued.len())).strong().size(14.0).color(p.ink));
                ui.add_space(6.0);
                if queued.is_empty() {
                    ui.label(RichText::new("No files waiting.").size(12.5).color(p.muted));
                } else {
                    let mut remove_idx = None;
                    for (idx, name) in queued {
                        ui.horizontal(|ui| {
                            ui.label(RichText::new(&name).size(13.0).color(p.ink));
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                if action_button(ui, p, false, "Remove").clicked() {
                                    remove_idx = Some(idx);
                                }
                            });
                        });
                    }
                    if let Some(i) = remove_idx {
                        let mut s = self.shared.lock().unwrap();
                        if i < s.outbox.len() {
                            s.outbox.remove(i);
                        }
                    }
                }
            });

            ui.add_space(14.0);

            // Real recent files from the received Downloads folder
            let dir = crate::files::download_dir();
            let mut entries: Vec<(String, u64, std::time::SystemTime)> = std::fs::read_dir(&dir)
                .into_iter()
                .flatten()
                .flatten()
                .filter_map(|e| {
                    let m = e.metadata().ok()?;
                    if !m.is_file() { return None; }
                    Some((e.file_name().to_string_lossy().to_string(), m.len(), m.modified().ok()?))
                })
                .collect();
            entries.sort_by(|a, b| b.2.cmp(&a.2));
            entries.truncate(12);
            card_frame(ui, p, |ui| {
                ui.label(RichText::new("Recent received files").strong().size(14.0).color(p.ink));
                ui.add_space(6.0);
                if entries.is_empty() {
                    ui.label(RichText::new("Nothing in the received folder yet.").size(12.5).color(p.muted));
                } else {
                    for (name, bytes, _) in entries {
                        let kb = bytes / 1024;
                        let sz = if kb >= 1024 { format!("{:.1} MB", kb as f64 / 1024.0) } else { format!("{kb} KB") };
                        ui.horizontal(|ui| {
                            ui.label(RichText::new(&name).size(13.0).color(p.ink));
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                ui.label(RichText::new(sz).size(11.5).color(p.muted));
                            });
                        });
                    }
                }
            });
                });
            });
        });
    }

    fn draw_apps(&mut self, ui: &mut egui::Ui, p: Palette) {
        let col_w = ui.available_width().min(860.0);
        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.vertical_centered(|ui| {
                ui.allocate_ui_with_layout(Vec2::new(col_w, 0.0), egui::Layout::top_down(egui::Align::LEFT), |ui| {
                    ui.set_width(col_w);
                    ui.horizontal(|ui| {
                        ui.label(RichText::new("Phone apps in their own PC windows").size(13.0).color(p.muted));
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            ui.add(egui::TextEdit::singleline(&mut self.app_search).desired_width(200.0).hint_text("Search apps…"));
                        });
                    });
                    ui.add_space(14.0);
                    card_frame(ui, p, |ui| {
                        ui.vertical_centered(|ui| {
                            ui.add_space(24.0);
                            ui.label(RichText::new("Phone app windows require Wireless Debugging").strong().size(15.0).color(p.ink));
                            ui.add_space(4.0);
                            ui.label(RichText::new("Coming in Phase 3 — PairUp will list phone apps and launch them once the Android shell helper is connected.").size(12.5).color(p.muted));
                            ui.add_space(24.0);
                        });
                    });
                });
            });
        });
    }

    fn draw_help_modal(&mut self, ctx: &egui::Context, p: Palette) {
        const TOPICS: &[(&str, &[&str])] = &[
            ("Touchpad", &[
                "1 finger: move pointer · Tap: left click · 2-finger tap: right click · 3-finger tap: middle click",
                "2 fingers: scroll, flick to glide on, pinch to zoom · Tap, then touch again and move: drag",
                "3 fingers: up = all windows, down = desktop, left or right = switch apps · 4 fingers: switch desktops",
                "Air: hold the pad and move the phone · Power row: lock, screen off, sleep, sign out, restart, shut down",
            ]),
            ("Keyboard", &[
                "Keys tab: full PC QWERTY + quick shortcuts strip",
                "Function keys tab: F1–F12, navigation, media & Windows shortcuts",
                "Ctrl / Alt / Shift / Win: tap = next key, double-tap = hold",
            ]),
            ("Screen", &[
                "Mouse mode: tap = click, 2-finger tap = right click, hold = drag, pinch = zoom, 2 fingers = scroll",
                "Touch mode: direct multi-touch on the PC · Floating dot opens vertical or horizontal controls",
            ]),
            ("Files & More", &[
                "Files tab: browse PC folders, download whole folders, or Explorer Send to → Pair Up",
                "Gamepad (Xbox, up to 4 phones), Mic & voice, Terminal, Slides & laser, Webcam, Notifications, Macros",
            ]),
        ];
        egui::Area::new(egui::Id::new("help_modal"))
            .order(egui::Order::Foreground)
            .fixed_pos(Pos2::ZERO)
            .show(ctx, |ui| {
                let screen = ctx.screen_rect();
                ui.painter().rect_filled(screen, CornerRadius::ZERO, Color32::from_black_alpha(160));
                let card_w = 460.0_f32.min(screen.width() - 32.0);
                let area_r = Rect::from_center_size(screen.center(), Vec2::new(card_w, 420.0));
                ui.allocate_new_ui(egui::UiBuilder::new().max_rect(area_r), |ui| {
                    egui::Frame::NONE
                        .fill(p.dialog)
                        .stroke(Stroke::new(1.0_f32, p.line))
                        .corner_radius(16.0)
                        .inner_margin(20.0)
                        .show(ui, |ui| {
                            ui.set_width(ui.available_width());
                            ui.horizontal(|ui| {
                                ui.label(RichText::new("How to use").strong().size(16.0).color(p.ink));
                                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                    if action_button(ui, p, false, "Done").clicked() {
                                        self.show_help = false;
                                    }
                                });
                            });
                            ui.add_space(10.0);
                            egui::ScrollArea::vertical().max_height(330.0).show(ui, |ui| {
                                for (topic, lines) in TOPICS {
                                    let is_open = self.open_help_topic == Some(topic);
                                    egui::Frame::NONE
                                        .fill(p.raised)
                                        .stroke(Stroke::new(1.0_f32, p.line))
                                        .corner_radius(12.0)
                                        .inner_margin(12.0)
                                        .show(ui, |ui| {
                                            ui.set_width(ui.available_width());
                                            let (hr, hresp) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 22.0), egui::Sense::click());
                                            ui.painter().text(Pos2::new(hr.left(), hr.center().y), egui::Align2::LEFT_CENTER, *topic, egui::FontId::proportional(13.5), p.ink);
                                            ui.painter().text(Pos2::new(hr.right() - 4.0, hr.center().y), egui::Align2::RIGHT_CENTER, if is_open { "⌃" } else { "⌄" }, egui::FontId::proportional(13.0), p.muted);
                                            if hresp.clicked() {
                                                self.open_help_topic = if is_open { None } else { Some(topic) };
                                            }
                                            if is_open {
                                                ui.add_space(6.0);
                                                for l in *lines {
                                                    ui.label(RichText::new(format!("• {l}")).size(12.0).color(p.muted));
                                                }
                                            }
                                        });
                                    ui.add_space(8.0);
                                }
                            });
                        });
                });
            });
    }

    fn draw_settings(
        &mut self,
        ui: &mut egui::Ui,
        ctx: &egui::Context,
        p: Palette,
        (mut files_allowed, mut power_allowed, mut camera_allowed, mut mic_allowed, mut notify_allowed, mut relay_enabled, relay_id, mut auto_update, mut ai_mode): (bool, bool, bool, bool, bool, bool, String, bool, u8),
        gamepad_ok: bool,
    ) {
        let mut autostart = tray::autostart_enabled();
        let (pinfo, saved_phone_name, cur_pin, device_count, first_connected) = {
            let sh = self.shared.lock().unwrap();
            (
                sh.phone_info.clone(),
                sh.cfg.phone_name.clone(),
                sh.cfg.pin.clone(),
                sh.cfg.devices.len(),
                sh.connected.first().cloned(),
            )
        };
        let is_connected = first_connected.is_some();
        let elev_on = pinfo.as_ref().is_some_and(|i| i.elevated);
        let lan_ip = tray::local_ips().into_iter().next().unwrap_or_else(|| "No LAN IP".to_string());
        let col_w = ui.available_width().min(860.0);

        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.vertical_centered(|ui| {
                ui.allocate_ui_with_layout(Vec2::new(col_w, 0.0), egui::Layout::top_down(egui::Align::LEFT), |ui| {
                    ui.set_width(col_w);
                    let mut changed = false;

                    // Small helper for clean section eyebrow labels
                    let sec_label = |ui: &mut egui::Ui, txt: &str| {
                        ui.add_space(14.0);
                        ui.label(RichText::new(txt).size(11.0).strong().color(p.muted));
                        ui.add_space(6.0);
                    };

                    // Small inline status pill helper
                    let status_pill = |ui: &mut egui::Ui, txt: &str, dot: Color32| {
                        egui::Frame::NONE
                            .fill(p.pressed)
                            .stroke(Stroke::new(1.0_f32, p.line))
                            .corner_radius(12.0)
                            .inner_margin(Margin::symmetric(9, 4))
                            .show(ui, |ui| {
                                ui.horizontal(|ui| {
                                    ui.spacing_mut().item_spacing.x = 5.0;
                                    let (dr, _) = ui.allocate_exact_size(Vec2::splat(6.0), egui::Sense::hover());
                                    ui.painter().circle_filled(dr.center(), 3.0, dot);
                                    ui.label(RichText::new(txt).size(11.0).color(p.ink));
                                });
                            });
                    };

                    // 1. DEVICE OVERVIEW HEADER CARD
                    let dev_title = if !saved_phone_name.trim().is_empty() {
                        saved_phone_name.trim().to_string()
                    } else {
                        first_connected.clone().unwrap_or_else(|| "No phone connected".to_string())
                    };
                    let dev_sub = if let Some(pi) = pinfo.as_ref() {
                        let model = if pi.model.is_empty() { "Phone".to_string() } else { pi.model.clone() };
                        if pi.os_ver.is_empty() {
                            model
                        } else {
                            format!("{model} · Android {}", pi.os_ver)
                        }
                    } else {
                        format!("{device_count} paired device(s) · {lan_ip}")
                    };
                    let route_txt = if is_connected {
                        let rn = match pinfo.as_ref().map(|x| x.route).unwrap_or(0) {
                            1 => "Direct",
                            2 => "Relay",
                            _ => "Wi-Fi",
                        };
                        let rtt = pinfo.as_ref().map(|x| x.rtt_ms).unwrap_or(0);
                        if rtt > 0 { format!("{rn} · {rtt} ms") } else { rn.to_string() }
                    } else {
                        "Offline".to_string()
                    };

                    let hero_fill = mix_color(p.card, p.red, if p.light { 0.06 } else { 0.11 });
                    egui::Frame::NONE
                        .fill(hero_fill)
                        .stroke(Stroke::new(1.0_f32, mix_color(p.line, p.red, 0.20)))
                        .corner_radius(18.0)
                        .inner_margin(Margin::symmetric(18, 16))
                        .show(ui, |ui| {
                            ui.set_width(ui.available_width());
                            ui.horizontal(|ui| {
                                let (ir, _) = ui.allocate_exact_size(Vec2::splat(44.0), egui::Sense::hover());
                                ui.painter().circle_filled(ir.center(), 22.0, p.raised);
                                draw_phone_icon(ui.painter(), ir.center(), if is_connected { p.red } else { p.muted });
                                ui.add_space(10.0);
                                ui.vertical(|ui| {
                                    ui.spacing_mut().item_spacing.y = 3.0;
                                    ui.label(head_text(&dev_title, 15.5, p.ink));
                                    ui.label(RichText::new(dev_sub).size(12.0).color(p.muted));
                                });
                                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                    ui.spacing_mut().item_spacing.x = 8.0;
                                    if action_button(ui, p, !is_connected, if is_connected { "Disconnect" } else { "Pair phone" }).clicked() {
                                        if is_connected {
                                            self.shared.lock().unwrap().disconnect_req = true;
                                            self.toast("Disconnecting phone…");
                                        } else {
                                            self.tab = Tab::Pair;
                                            if self.qr_tex.is_none() {
                                                self.refresh_qr(ctx);
                                            }
                                        }
                                    }
                                    if !saved_phone_name.trim().is_empty() && action_button(ui, p, false, "Reset name").clicked() {
                                        {
                                            let mut s = self.shared.lock().unwrap();
                                            s.cfg.phone_name.clear();
                                            s.cfg.save();
                                        }
                                        self.custom_device_name.clear();
                                        self.toast("Phone name reset to default");
                                    }
                                });
                            });
                            ui.add_space(12.0);
                            ui.horizontal_wrapped(|ui| {
                                ui.spacing_mut().item_spacing = Vec2::new(8.0, 6.0);
                                status_pill(ui, &route_txt, if is_connected { p.ok } else { p.muted });
                                status_pill(ui, if elev_on { "Elevated: Running" } else { "Elevated: Off" }, if elev_on { p.ok } else { p.muted });
                                status_pill(ui, if gamepad_ok { "ViGEmBus: Ready" } else { "ViGEmBus: Missing" }, if gamepad_ok { p.ok } else { p.muted });
                                if let Some(pi) = pinfo.as_ref().filter(|x| x.battery <= 100) {
                                    let bt = if pi.charging {
                                        format!("Battery: {}% (Charging)", pi.battery)
                                    } else {
                                        format!("Battery: {}%", pi.battery)
                                    };
                                    status_pill(ui, &bt, if pi.charging || pi.battery > 20 { p.ok } else { p.red });
                                }
                            });
                        });

                    // 2. APPEARANCE (always visible 5 exact phone themes — NO Follow system)
                    sec_label(ui, "APPEARANCE");
                    card_frame(ui, p, |ui| {
                        ui.horizontal(|ui| {
                            ui.vertical(|ui| {
                                ui.spacing_mut().item_spacing.y = 2.0;
                                ui.label(RichText::new("Theme").strong().size(13.5).color(p.ink));
                                ui.label(RichText::new("Exact palettes from the PairUp Android app").size(11.5).color(p.muted));
                            });
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                ui.label(RichText::new(p.name).size(12.0).color(p.red));
                            });
                        });
                        ui.add_space(12.0);
                        let gap = 10.0;
                        let sw_w = ((ui.available_width() - gap * 4.0) / 5.0).max(96.0);
                        ui.horizontal(|ui| {
                            ui.spacing_mut().item_spacing.x = gap;
                            for id in 0u8..=4u8 {
                                let tp = palette(id);
                                let selected = self.theme == id;
                                let (r, resp) = ui.allocate_exact_size(Vec2::new(sw_w, 82.0), egui::Sense::click());
                                let stroke_col = if selected {
                                    tp.red
                                } else if resp.hovered() {
                                    mix_color(tp.line, tp.red, 0.45)
                                } else {
                                    tp.line
                                };
                                ui.painter().rect(
                                    r,
                                    CornerRadius::same(14),
                                    tp.card,
                                    Stroke::new(if selected { 2.0_f32 } else { 1.0_f32 }, stroke_col),
                                    egui::StrokeKind::Inside,
                                );
                                let preview = Rect::from_min_size(Pos2::new(r.left() + 8.0, r.top() + 8.0), Vec2::new(r.width() - 16.0, 40.0));
                                ui.painter().rect_filled(preview, CornerRadius::same(8), tp.bg);
                                ui.painter().circle_filled(Pos2::new(preview.right() - 10.0, preview.top() + 10.0), 4.5, tp.red);
                                ui.painter().rect_filled(Rect::from_min_size(Pos2::new(preview.left() + 8.0, preview.bottom() - 14.0), Vec2::new(preview.width() - 32.0, 7.0)), CornerRadius::same(3), tp.raised);
                                ui.painter().rect_filled(Rect::from_min_size(Pos2::new(preview.right() - 19.0, preview.bottom() - 14.0), Vec2::new(11.0, 7.0)), CornerRadius::same(3), tp.red);
                                ui.painter().text(
                                    Pos2::new(r.left() + 10.0, r.bottom() - 16.0),
                                    egui::Align2::LEFT_CENTER,
                                    tp.name,
                                    egui::FontId::proportional(11.0),
                                    if selected { tp.red } else { tp.ink },
                                );
                                if resp.clicked() && self.theme != id {
                                    self.theme = id;
                                    apply_theme(ctx, id);
                                    let mut s = self.shared.lock().unwrap();
                                    s.cfg.theme = id;
                                    s.cfg.save();
                                }
                            }
                        });
                    });

                    // 3. PERMISSIONS & SECURITY
                    sec_label(ui, "PERMISSIONS & SECURITY");
                    card_frame(ui, p, |ui| {
                        changed |= toggle_row(ui, p, false, "Allow files, commands & terminal", "Let your phone browse files, run commands, and open terminal", &mut files_allowed);
                        changed |= toggle_row(ui, p, true, "Allow power controls", "Lock, sleep, screen off, restart, and shut down from phone", &mut power_allowed);
                        changed |= toggle_row(ui, p, true, "Allow PC camera access", "Let your phone take a photo with this PC's camera", &mut camera_allowed);
                        changed |= toggle_row(ui, p, true, "Allow microphone & speaker", "Use phone as PC mic or PC audio speaker", &mut mic_allowed);
                        divider(ui, p);
                        ui.add_space(6.0);
                        let lock_installed = crate::unlock::service_installed();
                        let lock_sub = if lock_installed {
                            if crate::unlock::copy_is_current() { "Installed & current" } else { "Installed (update available)" }
                        } else {
                            "Unlock PC from your phone on the lock & sign-in screen"
                        };
                        ui.horizontal(|ui| {
                            ui.vertical(|ui| {
                                ui.spacing_mut().item_spacing.y = 2.0;
                                ui.label(RichText::new("Lock, unlock and wake").strong().size(13.5).color(p.ink));
                                ui.label(RichText::new(lock_sub).size(11.5).color(p.muted));
                            });
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                ui.spacing_mut().item_spacing.x = 8.0;
                                if lock_installed && action_button(ui, p, false, "Remove").clicked() {
                                    tray::post_command(crate::ui_hwnd(), tray::CMD_LOCKSCREEN_REMOVE);
                                }
                                if action_button(ui, p, !lock_installed, if lock_installed { "Update" } else { "Install" }).clicked() {
                                    tray::post_command(crate::ui_hwnd(), tray::CMD_LOCKSCREEN);
                                }
                            });
                        });
                    });

                    // 4. SYSTEM & AI AGENTS
                    sec_label(ui, "SYSTEM & AI AGENTS");
                    card_frame(ui, p, |ui| {
                        if toggle_row(ui, p, false, "Start with Windows", "Launch PairUp automatically when you sign in", &mut autostart) {
                            tray::set_autostart(autostart);
                        }
                        changed |= toggle_row(ui, p, true, "Show phone notifications on PC", "Mirror incoming alerts as tray balloons (click OTP to copy)", &mut notify_allowed);
                        divider(ui, p);
                        ui.add_space(6.0);
                        ui.horizontal(|ui| {
                            ui.vertical(|ui| {
                                ui.spacing_mut().item_spacing.y = 2.0;
                                ui.label(RichText::new("AI chat access (MCP)").strong().size(13.5).color(p.ink));
                                ui.label(RichText::new("Let terminal AI assistants read or send chat messages").size(11.5).color(p.muted));
                            });
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                ui.spacing_mut().item_spacing.x = 8.0;
                                if action_button(ui, p, false, "Copy command").clicked() {
                                    let exe = std::env::current_exe().map(|x| x.display().to_string()).unwrap_or_else(|_| "PairUp.exe".into());
                                    crate::clip::set(&format!("claude mcp add pairup -- \"{exe}\" --mcp"));
                                    self.toast("MCP command copied to clipboard");
                                }
                                let cur_label = match ai_mode {
                                    1 => "Read chat only",
                                    2 => "Read and send",
                                    _ => "Off",
                                };
                                egui::ComboBox::from_id_salt("ai_mode_combo")
                                    .selected_text(RichText::new(cur_label).color(p.ink))
                                    .width(142.0)
                                    .show_ui(ui, |ui| {
                                        for (m, lbl) in [(0u8, "Off"), (1u8, "Read chat only"), (2u8, "Read and send")] {
                                            changed |= ui.selectable_value(&mut ai_mode, m, lbl).changed();
                                        }
                                    });
                            });
                        });
                    });

                    // 5. CONNECTION & STORAGE
                    sec_label(ui, "CONNECTION");
                    card_frame(ui, p, |ui| {
                        // LAN IP + PIN row
                        ui.horizontal(|ui| {
                            ui.vertical(|ui| {
                                ui.spacing_mut().item_spacing.y = 2.0;
                                ui.label(RichText::new("Local network & pairing PIN").strong().size(13.5).color(p.ink));
                                let room = if relay_id.is_empty() { "No Room ID".to_string() } else { format!("Room {relay_id}") };
                                ui.label(RichText::new(format!("{lan_ip} · {room} · PIN {cur_pin}")).size(11.5).color(p.muted));
                            });
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                ui.spacing_mut().item_spacing.x = 8.0;
                                if action_button(ui, p, false, "New PIN").clicked() {
                                    {
                                        let mut s = self.shared.lock().unwrap();
                                        s.cfg.pin = config::new_pin();
                                        s.cfg.save();
                                    }
                                    self.toast("Generated new pairing PIN");
                                }
                                if action_button(ui, p, false, "Copy PIN").clicked() {
                                    crate::clip::set_secret(&cur_pin);
                                    self.toast("Pairing PIN copied");
                                }
                                if action_button(ui, p, false, "Copy IP").clicked() {
                                    crate::clip::set(&lan_ip);
                                    self.toast("LAN IP copied");
                                }
                            });
                        });
                        divider(ui, p);
                        changed |= toggle_row(ui, p, false, "Allow internet control (Relay)", "Connect away from home via your Cloudflare Worker relay", &mut relay_enabled);
                        ui.add_space(6.0);
                        ui.horizontal(|ui| {
                            let input_w = (ui.available_width() - 134.0).max(160.0);
                            egui::Frame::NONE
                                .fill(p.pressed)
                                .stroke(Stroke::new(1.0_f32, p.line))
                                .corner_radius(10.0)
                                .inner_margin(Margin::symmetric(12, 8))
                                .show(ui, |ui| {
                                    ui.set_width(input_w - 24.0);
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
                        divider(ui, p);
                        ui.add_space(6.0);
                        ui.horizontal(|ui| {
                            if action_button(ui, p, false, "Received folder").clicked() {
                                tray::open_received();
                            }
                            if action_button(ui, p, false, "Config folder").clicked() {
                                let dir = config::dir();
                                let _ = std::fs::create_dir_all(&dir);
                                let _ = std::process::Command::new("explorer").arg(dir).spawn();
                            }
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                ui.spacing_mut().item_spacing.x = 8.0;
                                if action_button(ui, p, false, "Forget All Phones").clicked() {
                                    {
                                        let mut s = self.shared.lock().unwrap();
                                        s.cfg.devices.clear();
                                        s.cfg.phone_name.clear();
                                        s.cfg.save();
                                        s.revoke_all = true;
                                    }
                                    self.custom_device_name.clear();
                                    self.toast("All paired phones forgotten");
                                }
                                if action_button(ui, p, true, "Pair a new device").clicked() {
                                    self.tab = Tab::Pair;
                                    if self.qr_tex.is_none() {
                                        self.refresh_qr(ctx);
                                    }
                                }
                            });
                        });
                    });

                    // 6. HELP AND ABOUT (ALWAYS VISIBLE, NO dropdown — matches phone SettingsScreen.kt)
                    sec_label(ui, "HELP AND ABOUT");
                    card_frame(ui, p, |ui| {
                        ui.horizontal(|ui| {
                            if ui.add(egui::Label::new(RichText::new("How to use").size(13.5).color(p.ink)).sense(egui::Sense::click())).clicked() {
                                self.show_help = true;
                            }
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                if ui.add(egui::Label::new(RichText::new("Gestures & tips").size(12.0).color(p.red)).sense(egui::Sense::click())).clicked() {
                                    self.show_help = true;
                                }
                            });
                        });
                        divider(ui, p);
                        ui.horizontal(|ui| {
                            ui.label(RichText::new("Version").size(13.5).color(p.muted));
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                ui.label(RichText::new(env!("CARGO_PKG_VERSION")).strong().size(13.0).color(p.ink));
                            });
                        });
                        changed |= toggle_row(ui, p, true, "Look for updates by itself", "Auto-rollback enabled · Hints paired phones", &mut auto_update);
                        divider(ui, p);
                        ui.horizontal(|ui| {
                            if ui.add(egui::Label::new(RichText::new("Check for updates").size(13.5).color(p.ink)).sense(egui::Sense::click())).clicked() {
                                update::check_now(self.shared.clone());
                                self.toast("Checking for updates…");
                            }
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                ui.label(RichText::new("GitHub releases").size(11.5).color(p.muted));
                            });
                        });
                    });
                    ui.add_space(18.0);

                    if changed {
                        let mut toast_msg = None;
                        {
                            let mut s = self.shared.lock().unwrap();
                            s.cfg.files_allowed = files_allowed;
                            s.cfg.power_allowed = power_allowed;
                            s.cfg.camera_allowed = camera_allowed;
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

fn draw_action_icon(painter: &egui::Painter, c: Pos2, kind: u8, col: Color32) {
    let s = Stroke::new(1.55_f32, col);
    match kind {
        0 => { // Mirror screen (Material `devices`: monitor + stand + overlapping phone)
            let monitor = vec![
                Pos2::new(c.x + 1.8, c.y + 2.2),
                Pos2::new(c.x - 6.8, c.y + 2.2),
                Pos2::new(c.x - 6.8, c.y - 5.5),
                Pos2::new(c.x + 5.2, c.y - 5.5),
                Pos2::new(c.x + 5.2, c.y - 1.2),
            ];
            painter.add(egui::Shape::line(monitor, s));
            painter.line_segment([Pos2::new(c.x - 1.2, c.y + 2.2), Pos2::new(c.x - 1.2, c.y + 4.8)], s);
            painter.line_segment([Pos2::new(c.x - 4.0, c.y + 4.8), Pos2::new(c.x + 1.2, c.y + 4.8)], s);
            painter.rect_stroke(
                Rect::from_min_max(Pos2::new(c.x + 1.8, c.y - 1.2), Pos2::new(c.x + 6.8, c.y + 5.8)),
                CornerRadius::same(1),
                s,
                egui::StrokeKind::Middle,
            );
        }
        1 => { // Send files (Material `send`: paper plane)
            let plane = vec![
                Pos2::new(c.x - 6.0, c.y - 1.2),
                Pos2::new(c.x + 6.2, c.y - 4.8),
                Pos2::new(c.x + 1.2, c.y + 5.8),
                Pos2::new(c.x - 1.2, c.y + 0.8),
                Pos2::new(c.x - 6.0, c.y - 1.2),
            ];
            painter.add(egui::Shape::line(plane, s));
            painter.line_segment([Pos2::new(c.x - 1.2, c.y + 0.8), Pos2::new(c.x + 2.8, c.y - 2.0)], s);
        }
        2 => { // Send clipboard (Material `content_paste`: clipboard)
            let board = vec![
                Pos2::new(c.x - 2.4, c.y - 4.2),
                Pos2::new(c.x - 4.8, c.y - 4.2),
                Pos2::new(c.x - 4.8, c.y + 6.2),
                Pos2::new(c.x + 4.8, c.y + 6.2),
                Pos2::new(c.x + 4.8, c.y - 4.2),
                Pos2::new(c.x + 2.4, c.y - 4.2),
            ];
            painter.add(egui::Shape::line(board, s));
            painter.rect_stroke(
                Rect::from_min_max(Pos2::new(c.x - 2.4, c.y - 6.2), Pos2::new(c.x + 2.4, c.y - 3.2)),
                CornerRadius::same(1),
                s,
                egui::StrokeKind::Middle,
            );
        }
        3 => { // Find phone (ringing bell)
            draw_bell_shape(painter, c, s, true);
        }
        4 => { // Take photo (Material `photo_camera`)
            painter.rect_stroke(Rect::from_center_size(Pos2::new(c.x, c.y + 1.0), Vec2::new(13.0, 9.0)), CornerRadius::same(2), s, egui::StrokeKind::Middle);
            painter.line_segment([Pos2::new(c.x - 3.0, c.y - 3.5), Pos2::new(c.x - 2.0, c.y - 5.5)], s);
            painter.line_segment([Pos2::new(c.x - 2.0, c.y - 5.5), Pos2::new(c.x + 2.0, c.y - 5.5)], s);
            painter.line_segment([Pos2::new(c.x + 2.0, c.y - 5.5), Pos2::new(c.x + 3.0, c.y - 3.5)], s);
            painter.circle_stroke(Pos2::new(c.x, c.y + 1.0), 2.5, s);
        }
        _ => { // Phone as webcam (Material `videocam`)
            painter.rect_stroke(Rect::from_center_size(Pos2::new(c.x - 1.8, c.y), Vec2::new(9.5, 8.0)), CornerRadius::same(2), s, egui::StrokeKind::Middle);
            let lens = vec![
                Pos2::new(c.x + 3.2, c.y - 1.2),
                Pos2::new(c.x + 6.8, c.y - 3.5),
                Pos2::new(c.x + 6.8, c.y + 3.5),
                Pos2::new(c.x + 3.2, c.y + 1.2),
            ];
            painter.add(egui::Shape::line(lens, s));
        }
    }
}

fn draw_action_secondary_icon(painter: &egui::Painter, c: Pos2, kind: u8, col: Color32) {
    let s = Stroke::new(1.45_f32, col);
    match kind {
        0 => { // Apps (Material `category`: triangle + square + circle)
            painter.circle_stroke(Pos2::new(c.x + 3.2, c.y + 3.2), 2.3, s);
            painter.rect_stroke(Rect::from_center_size(Pos2::new(c.x - 3.2, c.y + 3.2), Vec2::splat(4.4)), CornerRadius::same(1), s, egui::StrokeKind::Middle);
            let tri = vec![
                Pos2::new(c.x, c.y - 5.4),
                Pos2::new(c.x - 3.2, c.y - 0.6),
                Pos2::new(c.x + 3.2, c.y - 0.6),
                Pos2::new(c.x, c.y - 5.4),
            ];
            painter.add(egui::Shape::line(tri, s));
        }
        1 => { // Folder (Material `folder`: folder with top-left tab)
            let folder = vec![
                Pos2::new(c.x - 6.2, c.y - 4.2),
                Pos2::new(c.x - 1.5, c.y - 4.2),
                Pos2::new(c.x + 0.2, c.y - 2.5),
                Pos2::new(c.x + 6.2, c.y - 2.5),
                Pos2::new(c.x + 6.2, c.y + 4.5),
                Pos2::new(c.x - 6.2, c.y + 4.5),
                Pos2::new(c.x - 6.2, c.y - 4.2),
            ];
            painter.add(egui::Shape::line(folder, s));
        }
        2 => { // Clipboard history (Material `assignment`: clipboard with 3 lines)
            let board = vec![
                Pos2::new(c.x - 2.0, c.y - 4.5),
                Pos2::new(c.x - 4.8, c.y - 4.5),
                Pos2::new(c.x - 4.8, c.y + 5.8),
                Pos2::new(c.x + 4.8, c.y + 5.8),
                Pos2::new(c.x + 4.8, c.y - 4.5),
                Pos2::new(c.x + 2.0, c.y - 4.5),
            ];
            painter.add(egui::Shape::line(board, s));
            painter.rect_stroke(Rect::from_center_size(Pos2::new(c.x, c.y - 4.8), Vec2::new(4.0, 2.2)), CornerRadius::same(1), s, egui::StrokeKind::Middle);
            painter.line_segment([Pos2::new(c.x - 2.6, c.y - 1.2), Pos2::new(c.x + 2.6, c.y - 1.2)], s);
            painter.line_segment([Pos2::new(c.x - 2.6, c.y + 1.1), Pos2::new(c.x + 2.6, c.y + 1.1)], s);
            painter.line_segment([Pos2::new(c.x - 2.6, c.y + 3.4), Pos2::new(c.x + 1.0, c.y + 3.4)], s);
        }
        3 => { // Stop/mute bell (for Find phone)
            draw_bell_shape(painter, c, s, false);
            painter.line_segment([Pos2::new(c.x - 5.5, c.y - 5.5), Pos2::new(c.x + 5.5, c.y + 5.5)], s);
        }
        4 => { // Viewfinder frame (for Take photo)
            let d = 5.0_f32;
            let l = 2.6_f32;
            painter.line_segment([Pos2::new(c.x - d, c.y - d + l), Pos2::new(c.x - d, c.y - d)], s);
            painter.line_segment([Pos2::new(c.x - d, c.y - d), Pos2::new(c.x - d + l, c.y - d)], s);
            painter.line_segment([Pos2::new(c.x + d - l, c.y - d), Pos2::new(c.x + d, c.y - d)], s);
            painter.line_segment([Pos2::new(c.x + d, c.y - d), Pos2::new(c.x + d, c.y - d + l)], s);
            painter.line_segment([Pos2::new(c.x - d, c.y + d - l), Pos2::new(c.x - d, c.y + d)], s);
            painter.line_segment([Pos2::new(c.x - d, c.y + d), Pos2::new(c.x - d + l, c.y + d)], s);
            painter.line_segment([Pos2::new(c.x + d - l, c.y + d), Pos2::new(c.x + d, c.y + d)], s);
            painter.line_segment([Pos2::new(c.x + d, c.y + d), Pos2::new(c.x + d, c.y + d - l)], s);
            painter.circle_stroke(c, 2.0, s);
        }
        _ => { // Flip/switch camera (for Phone as webcam)
            draw_arc(painter, c, 4.8, -160.0, -20.0, 8, s);
            draw_arc(painter, c, 4.8, 20.0, 160.0, 8, s);
            painter.circle_stroke(c, 1.8, s);
        }
    }
}

fn draw_pencil_icon(painter: &egui::Painter, c: Pos2, col: Color32) {
    let s = Stroke::new(1.3_f32, col);
    let body = vec![
        Pos2::new(c.x - 5.0, c.y + 5.0),
        Pos2::new(c.x - 4.4, c.y + 2.0),
        Pos2::new(c.x + 2.6, c.y - 5.0),
        Pos2::new(c.x + 5.0, c.y - 2.6),
        Pos2::new(c.x - 2.0, c.y + 4.4),
        Pos2::new(c.x - 5.0, c.y + 5.0),
    ];
    painter.add(egui::Shape::line(body, s));
    painter.line_segment([Pos2::new(c.x + 1.2, c.y - 3.6), Pos2::new(c.x + 3.6, c.y - 1.2)], s);
}

fn draw_eq_bars(painter: &egui::Painter, c: Pos2, col: Color32, active: bool) {
    let heights = if active { [5.0_f32, 9.5, 7.0] } else { [3.5_f32, 5.5, 4.0] };
    for (i, h) in heights.iter().enumerate() {
        let x = c.x - 4.0 + i as f32 * 4.0;
        let y_bot = c.y + 4.5;
        painter.rect_filled(
            Rect::from_min_max(Pos2::new(x - 1.1, y_bot - h), Pos2::new(x + 1.1, y_bot)),
            CornerRadius::same(1),
            col,
        );
    }
}

fn draw_media_skip(painter: &egui::Painter, c: Pos2, prev: bool, col: Color32) {
    let s = Stroke::new(1.45_f32, col);
    if prev {
        painter.line_segment([Pos2::new(c.x - 4.5, c.y - 5.0), Pos2::new(c.x - 4.5, c.y + 5.0)], s);
        let tri = vec![
            Pos2::new(c.x - 2.5, c.y),
            Pos2::new(c.x + 4.5, c.y - 5.0),
            Pos2::new(c.x + 4.5, c.y + 5.0),
            Pos2::new(c.x - 2.5, c.y),
        ];
        painter.add(egui::Shape::line(tri, s));
    } else {
        let tri = vec![
            Pos2::new(c.x + 2.5, c.y),
            Pos2::new(c.x - 4.5, c.y - 5.0),
            Pos2::new(c.x - 4.5, c.y + 5.0),
            Pos2::new(c.x + 2.5, c.y),
        ];
        painter.add(egui::Shape::line(tri, s));
        painter.line_segment([Pos2::new(c.x + 4.5, c.y - 5.0), Pos2::new(c.x + 4.5, c.y + 5.0)], s);
    }
}

fn draw_media_play_pause(painter: &egui::Painter, c: Pos2, playing: bool, col: Color32) {
    let s = Stroke::new(1.5_f32, col);
    if playing {
        painter.rect_stroke(Rect::from_center_size(Pos2::new(c.x - 3.0, c.y), Vec2::new(3.2, 10.5)), CornerRadius::same(1), s, egui::StrokeKind::Middle);
        painter.rect_stroke(Rect::from_center_size(Pos2::new(c.x + 3.0, c.y), Vec2::new(3.2, 10.5)), CornerRadius::same(1), s, egui::StrokeKind::Middle);
    } else {
        let tri = vec![
            Pos2::new(c.x - 3.2, c.y - 5.2),
            Pos2::new(c.x + 5.2, c.y),
            Pos2::new(c.x - 3.2, c.y + 5.2),
            Pos2::new(c.x - 3.2, c.y - 5.2),
        ];
        painter.add(egui::Shape::line(tri, s));
    }
}

fn round_rgba_corners(rgba: &mut image::RgbaImage, radius_frac: f32) {
    let (w, h) = rgba.dimensions();
    let r = (w.min(h) as f32 * radius_frac).max(1.0);
    for y in 0..h {
        for x in 0..w {
            let fx = x as f32 + 0.5;
            let fy = y as f32 + 0.5;
            let cx = if fx < r {
                Some(r)
            } else if fx > w as f32 - r {
                Some(w as f32 - r)
            } else {
                None
            };
            let cy = if fy < r {
                Some(r)
            } else if fy > h as f32 - r {
                Some(h as f32 - r)
            } else {
                None
            };
            if let (Some(cx), Some(cy)) = (cx, cy) {
                let d = ((fx - cx).powi(2) + (fy - cy).powi(2)).sqrt();
                if d > r + 0.5 {
                    rgba.get_pixel_mut(x, y)[3] = 0;
                } else if d > r - 0.5 {
                    let alpha = ((r + 0.5 - d).clamp(0.0, 1.0) * 255.0) as u8;
                    let p = rgba.get_pixel_mut(x, y);
                    p[3] = p[3].min(alpha);
                }
            }
        }
    }
}

fn fmt_media_time(ms: u64) -> String {
    let total = ms / 1000;
    let m = total / 60;
    let s = total % 60;
    format!("{m}:{s:02}")
}

fn draw_plug_icon(painter: &egui::Painter, c: Pos2, col: Color32) {
    let s = Stroke::new(1.25_f32, col);
    painter.line_segment([Pos2::new(c.x - 2.0, c.y - 5.2), Pos2::new(c.x - 2.0, c.y - 2.5)], s);
    painter.line_segment([Pos2::new(c.x + 2.0, c.y - 5.2), Pos2::new(c.x + 2.0, c.y - 2.5)], s);
    painter.rect_stroke(Rect::from_min_max(Pos2::new(c.x - 3.6, c.y - 2.5), Pos2::new(c.x + 3.6, c.y + 2.0)), CornerRadius::same(1), s, egui::StrokeKind::Middle);
    painter.line_segment([Pos2::new(c.x, c.y + 2.0), Pos2::new(c.x, c.y + 5.2)], s);
}

fn draw_wifi_small(painter: &egui::Painter, c: Pos2, col: Color32) {
    let s = Stroke::new(1.25_f32, col);
    painter.circle_filled(Pos2::new(c.x, c.y + 3.2), 1.0, col);
    draw_arc(painter, Pos2::new(c.x, c.y + 3.2), 3.4, -135.0, -45.0, 5, s);
    draw_arc(painter, Pos2::new(c.x, c.y + 3.2), 5.8, -135.0, -45.0, 6, s);
}

fn draw_dots_icon(painter: &egui::Painter, c: Pos2, col: Color32) {
    for dx in [-3.8_f32, 0.0, 3.8] {
        painter.circle_filled(Pos2::new(c.x + dx, c.y), 1.2, col);
    }
}

fn draw_monitor_small(painter: &egui::Painter, c: Pos2, col: Color32) {
    let s = Stroke::new(1.2_f32, col);
    painter.rect_stroke(Rect::from_center_size(Pos2::new(c.x, c.y - 1.0), Vec2::new(10.0, 7.0)), CornerRadius::same(1), s, egui::StrokeKind::Middle);
    painter.line_segment([Pos2::new(c.x - 2.5, c.y + 4.0), Pos2::new(c.x + 2.5, c.y + 4.0)], s);
}

fn draw_phone_small(painter: &egui::Painter, c: Pos2, col: Color32) {
    let s = Stroke::new(1.2_f32, col);
    painter.rect_stroke(Rect::from_center_size(c, Vec2::new(7.5, 11.5)), CornerRadius::same(1), s, egui::StrokeKind::Middle);
    painter.line_segment([Pos2::new(c.x - 1.5, c.y + 3.8), Pos2::new(c.x + 1.5, c.y + 3.8)], s);
}

fn draw_open_in_new_icon(painter: &egui::Painter, c: Pos2, col: Color32) {
    let s = Stroke::new(1.25_f32, col);
    let box_pts = vec![
        Pos2::new(c.x + 0.5, c.y - 4.5),
        Pos2::new(c.x - 4.5, c.y - 4.5),
        Pos2::new(c.x - 4.5, c.y + 4.5),
        Pos2::new(c.x + 4.5, c.y + 4.5),
        Pos2::new(c.x + 4.5, c.y - 0.5),
    ];
    painter.add(egui::Shape::line(box_pts, s));
    painter.line_segment([Pos2::new(c.x - 0.5, c.y + 0.5), Pos2::new(c.x + 5.0, c.y - 5.0)], s);
    painter.line_segment([Pos2::new(c.x + 2.0, c.y - 5.0), Pos2::new(c.x + 5.0, c.y - 5.0)], s);
    painter.line_segment([Pos2::new(c.x + 5.0, c.y - 5.0), Pos2::new(c.x + 5.0, c.y - 2.0)], s);
}

fn draw_venn_icon(painter: &egui::Painter, c: Pos2, col: Color32) {
    let s = Stroke::new(1.15_f32, col);
    painter.circle_stroke(Pos2::new(c.x, c.y - 2.2), 3.0, s);
    painter.circle_stroke(Pos2::new(c.x - 2.2, c.y + 1.6), 3.0, s);
    painter.circle_stroke(Pos2::new(c.x + 2.2, c.y + 1.6), 3.0, s);
}

fn draw_chevron_icon(painter: &egui::Painter, c: Pos2, up: bool, col: Color32) {
    let s = Stroke::new(1.35_f32, col);
    let dy = if up { 2.0_f32 } else { -2.0_f32 };
    painter.line_segment([Pos2::new(c.x - 4.0, c.y + dy), Pos2::new(c.x, c.y - dy)], s);
    painter.line_segment([Pos2::new(c.x, c.y - dy), Pos2::new(c.x + 4.0, c.y + dy)], s);
}

fn draw_chat_note_icon(painter: &egui::Painter, c: Pos2, col: Color32) {
    let s = Stroke::new(1.25_f32, col);
    let bubble = vec![
        Pos2::new(c.x - 5.5, c.y - 4.5),
        Pos2::new(c.x + 5.5, c.y - 4.5),
        Pos2::new(c.x + 5.5, c.y + 3.0),
        Pos2::new(c.x - 1.5, c.y + 3.0),
        Pos2::new(c.x - 5.0, c.y + 5.5),
        Pos2::new(c.x - 5.5, c.y + 3.0),
        Pos2::new(c.x - 5.5, c.y - 4.5),
    ];
    painter.add(egui::Shape::line(bubble, s));
    painter.line_segment([Pos2::new(c.x - 3.0, c.y - 1.8), Pos2::new(c.x + 3.0, c.y - 1.8)], s);
    painter.line_segment([Pos2::new(c.x - 3.0, c.y + 0.6), Pos2::new(c.x + 1.5, c.y + 0.6)], s);
}

fn draw_arc(painter: &egui::Painter, c: Pos2, r: f32, start_deg: f32, end_deg: f32, segs: usize, s: Stroke) {
    let mut pts = Vec::with_capacity(segs + 1);
    for i in 0..=segs {
        let deg = start_deg + (end_deg - start_deg) * (i as f32 / segs as f32);
        let a = deg.to_radians();
        pts.push(Pos2::new(c.x + a.cos() * r, c.y + a.sin() * r));
    }
    painter.add(egui::Shape::line(pts, s));
}

fn draw_speaker_shape(painter: &egui::Painter, c: Pos2, s: Stroke) {
    let body = vec![
        Pos2::new(c.x - 6.0, c.y - 2.2),
        Pos2::new(c.x - 3.0, c.y - 2.2),
        Pos2::new(c.x + 0.5, c.y - 5.2),
        Pos2::new(c.x + 0.5, c.y + 5.2),
        Pos2::new(c.x - 3.0, c.y + 2.2),
        Pos2::new(c.x - 6.0, c.y + 2.2),
        Pos2::new(c.x - 6.0, c.y - 2.2),
    ];
    painter.add(egui::Shape::line(body, s));
    draw_arc(painter, Pos2::new(c.x + 1.0, c.y), 2.8, -50.0, 50.0, 8, s);
    draw_arc(painter, Pos2::new(c.x + 1.0, c.y), 5.2, -48.0, 48.0, 10, s);
}

fn draw_bell_shape(painter: &egui::Painter, c: Pos2, s: Stroke, vibrating: bool) {
    let mut pts = Vec::new();
    // Dome arc (top)
    for i in 0..=10 {
        let a = (-180.0 + 180.0 * (i as f32 / 10.0)).to_radians();
        pts.push(Pos2::new(c.x + a.cos() * 3.8, c.y - 1.5 + a.sin() * 3.6));
    }
    // Sides flaring out to brim
    pts.push(Pos2::new(c.x + 5.0, c.y + 3.2));
    pts.push(Pos2::new(c.x - 5.0, c.y + 3.2));
    pts.push(Pos2::new(c.x - 3.8, c.y - 1.5));
    painter.add(egui::Shape::line(pts, s));
    // Clapper arc at bottom
    draw_arc(painter, Pos2::new(c.x, c.y + 3.2), 1.6, 15.0, 165.0, 6, s);
    if vibrating {
        draw_arc(painter, Pos2::new(c.x, c.y - 0.5), 6.2, -160.0, -118.0, 6, s);
        draw_arc(painter, Pos2::new(c.x, c.y - 0.5), 6.2, -62.0, -20.0, 6, s);
    }
}

fn accent_slider(ui: &mut egui::Ui, p: Palette, id: egui::Id, val: &mut u8, enabled: bool) -> bool {
    let w = ui.available_width().max(80.0);
    let sense = if enabled { egui::Sense::click_and_drag() } else { egui::Sense::hover() };
    let (rect, resp) = ui.allocate_exact_size(Vec2::new(w, 20.0), sense);
    let resp = ui.interact(rect, id, sense);
    let mut changed = false;
    let pad = 6.0_f32;
    let track_l = rect.left() + pad;
    let track_r = rect.right() - pad;
    let track_w = (track_r - track_l).max(1.0);
    if enabled && (resp.dragged() || resp.clicked()) {
        if let Some(pos) = resp.interact_pointer_pos() {
            let frac = ((pos.x - track_l) / track_w).clamp(0.0, 1.0);
            let next = (frac * 100.0).round() as u8;
            if next != *val {
                *val = next;
                changed = true;
            }
        }
    }
    let frac = (*val as f32 / 100.0).clamp(0.0, 1.0);
    let cy = rect.center().y;
    let thumb_x = track_l + frac * track_w;
    let track_col = if enabled {
        mix_color(p.raised, p.ink, if p.light { 0.14 } else { 0.10 })
    } else {
        mix_color(p.card, p.raised, 0.55)
    };
    let track_rect = Rect::from_min_max(Pos2::new(track_l, cy - 2.5), Pos2::new(track_r, cy + 2.5));
    ui.painter().rect_filled(track_rect, CornerRadius::same(3), track_col);
    if enabled {
        if thumb_x > track_l {
            let fill_rect = Rect::from_min_max(Pos2::new(track_l, cy - 2.5), Pos2::new(thumb_x, cy + 2.5));
            ui.painter().rect_filled(fill_rect, CornerRadius::same(3), p.red);
        }
        let rad = if resp.hovered() || resp.dragged() { 7.0_f32 } else { 6.0_f32 };
        ui.painter().circle_filled(Pos2::new(thumb_x, cy), rad, p.red);
        ui.painter().circle_stroke(Pos2::new(thumb_x, cy), rad, Stroke::new(1.0_f32, Color32::from_white_alpha(90)));
    }
    changed
}

fn draw_slider_icon(painter: &egui::Painter, c: Pos2, cmd_id: u8, col: Color32) {
    let s = Stroke::new(1.4_f32, col);
    match cmd_id {
        4 => draw_speaker_shape(painter, c, s), // Volume
        5 => draw_bell_shape(painter, c, s, true), // Ring volume
        6 => draw_bell_shape(painter, c, s, false), // Notification volume
        7 => { // Alarm clock
            painter.circle_stroke(Pos2::new(c.x, c.y + 0.5), 5.0, s);
            painter.line_segment([Pos2::new(c.x, c.y + 0.5), Pos2::new(c.x, c.y - 2.3)], s);
            painter.line_segment([Pos2::new(c.x, c.y + 0.5), Pos2::new(c.x + 2.2, c.y + 1.8)], s);
            painter.line_segment([Pos2::new(c.x - 5.2, c.y - 3.8), Pos2::new(c.x - 2.8, c.y - 5.5)], s);
            painter.line_segment([Pos2::new(c.x + 5.2, c.y - 3.8), Pos2::new(c.x + 2.8, c.y - 5.5)], s);
            painter.line_segment([Pos2::new(c.x - 3.4, c.y + 5.0), Pos2::new(c.x - 4.8, c.y + 6.4)], s);
            painter.line_segment([Pos2::new(c.x + 3.4, c.y + 5.0), Pos2::new(c.x + 4.8, c.y + 6.4)], s);
        }
        _ => { // Brightness sun
            painter.circle_stroke(c, 2.8, s);
            for k in 0..8 {
                let a = (k as f32 * 45.0).to_radians();
                painter.line_segment(
                    [Pos2::new(c.x + a.cos() * 4.4, c.y + a.sin() * 4.4), Pos2::new(c.x + a.cos() * 6.3, c.y + a.sin() * 6.3)],
                    s,
                );
            }
        }
    }
}

fn draw_control_icon(painter: &egui::Painter, c: Pos2, kind: u8, col: Color32) {
    let s = Stroke::new(1.5_f32, col);
    match kind {
        0 => { // DND true crescent moon outline
            let mut pts = Vec::new();
            // Outer arc from top (-100 deg) counter-clockwise to right (15 deg)
            for i in 0..=18 {
                let a = (-100.0 - 245.0 * (i as f32 / 18.0)).to_radians();
                pts.push(Pos2::new(c.x + a.cos() * 5.8, c.y + a.sin() * 5.8));
            }
            // Inner cutout arc curving back to top
            for i in 0..=12 {
                let a = (68.0 - 150.0 * (i as f32 / 12.0)).to_radians();
                pts.push(Pos2::new(c.x + 2.8 + a.cos() * 4.2, c.y - 2.3 + a.sin() * 4.2));
            }
            if let Some(&first) = pts.first() {
                pts.push(first);
            }
            painter.add(egui::Shape::line(pts, s));
        }
        1 => { // Torch flashlight outline
            let body = vec![
                Pos2::new(c.x - 4.0, c.y - 6.0),
                Pos2::new(c.x + 4.0, c.y - 6.0),
                Pos2::new(c.x + 4.0, c.y - 3.6),
                Pos2::new(c.x + 2.5, c.y - 1.5),
                Pos2::new(c.x + 2.5, c.y + 6.0),
                Pos2::new(c.x - 2.5, c.y + 6.0),
                Pos2::new(c.x - 2.5, c.y - 1.5),
                Pos2::new(c.x - 4.0, c.y - 3.6),
                Pos2::new(c.x - 4.0, c.y - 6.0),
            ];
            painter.add(egui::Shape::line(body, s));
            painter.line_segment([Pos2::new(c.x - 3.8, c.y - 3.5), Pos2::new(c.x + 3.8, c.y - 3.5)], s);
            painter.circle_filled(Pos2::new(c.x, c.y + 1.0), 1.0, col);
        }
        2 => { // Wi-Fi concentric arcs
            let wc = Pos2::new(c.x, c.y + 5.0);
            painter.circle_filled(wc, 1.25, col);
            draw_arc(painter, wc, 3.8, -135.0, -45.0, 10, s);
            draw_arc(painter, wc, 6.8, -135.0, -45.0, 12, s);
            draw_arc(painter, wc, 9.8, -135.0, -45.0, 14, s);
        }
        3 => { // Bluetooth classic rune
            painter.line_segment([Pos2::new(c.x, c.y - 6.2), Pos2::new(c.x, c.y + 6.2)], s);
            painter.line_segment([Pos2::new(c.x, c.y - 6.2), Pos2::new(c.x + 3.8, c.y - 2.7)], s);
            painter.line_segment([Pos2::new(c.x + 3.8, c.y - 2.7), Pos2::new(c.x - 3.5, c.y + 3.0)], s);
            painter.line_segment([Pos2::new(c.x - 3.5, c.y - 3.0), Pos2::new(c.x + 3.8, c.y + 2.7)], s);
            painter.line_segment([Pos2::new(c.x + 3.8, c.y + 2.7), Pos2::new(c.x, c.y + 6.2)], s);
        }
        4 => { // Location teardrop pin
            let mut pts = Vec::new();
            for i in 0..=16 {
                let a = (-215.0 + 250.0 * (i as f32 / 16.0)).to_radians();
                pts.push(Pos2::new(c.x + a.cos() * 4.8, c.y - 1.5 + a.sin() * 4.8));
            }
            pts.push(Pos2::new(c.x, c.y + 6.2));
            if let Some(&first) = pts.first() {
                pts.push(first);
            }
            painter.add(egui::Shape::line(pts, s));
            painter.circle_stroke(Pos2::new(c.x, c.y - 1.5), 1.8, s);
        }
        5 => { // Hotspot globe with curved meridian
            painter.circle_stroke(c, 5.8, s);
            painter.line_segment([Pos2::new(c.x - 5.8, c.y), Pos2::new(c.x + 5.8, c.y)], s);
            let mut l_pts = Vec::new();
            let mut r_pts = Vec::new();
            for i in 0..=12 {
                let a = (-90.0 + 180.0 * (i as f32 / 12.0)).to_radians();
                l_pts.push(Pos2::new(c.x - a.cos() * 2.5, c.y + a.sin() * 5.8));
                r_pts.push(Pos2::new(c.x + a.cos() * 2.5, c.y + a.sin() * 5.8));
            }
            painter.add(egui::Shape::line(l_pts, s));
            painter.add(egui::Shape::line(r_pts, s));
        }
        6 => draw_speaker_shape(painter, c, s),
        7 => { // Video camera outline
            painter.rect_stroke(Rect::from_center_size(Pos2::new(c.x - 2.0, c.y), Vec2::new(8.8, 7.6)), CornerRadius::same(2), s, egui::StrokeKind::Middle);
            let lens = vec![
                Pos2::new(c.x + 2.4, c.y - 1.6),
                Pos2::new(c.x + 6.2, c.y - 3.6),
                Pos2::new(c.x + 6.2, c.y + 3.6),
                Pos2::new(c.x + 2.4, c.y + 1.6),
            ];
            painter.add(egui::Shape::line(lens, s));
        }
        8 => { // Phone sound beamed double eighth note
            painter.circle_stroke(Pos2::new(c.x - 3.5, c.y + 4.0), 2.1, s);
            painter.circle_stroke(Pos2::new(c.x + 4.0, c.y + 2.8), 2.1, s);
            painter.line_segment([Pos2::new(c.x - 1.4, c.y + 4.0), Pos2::new(c.x - 1.4, c.y - 4.8)], s);
            painter.line_segment([Pos2::new(c.x + 6.1, c.y + 2.8), Pos2::new(c.x + 6.1, c.y - 6.0)], s);
            painter.line_segment([Pos2::new(c.x - 1.4, c.y - 4.8), Pos2::new(c.x + 6.1, c.y - 6.0)], Stroke::new(1.8_f32, col));
        }
        _ => { // Mic capsule + U-cradle + stand
            painter.rect_stroke(Rect::from_center_size(Pos2::new(c.x, c.y - 2.2), Vec2::new(4.4, 7.8)), CornerRadius::same(3), s, egui::StrokeKind::Middle);
            draw_arc(painter, Pos2::new(c.x, c.y - 1.0), 4.4, 0.0, 180.0, 12, s);
            painter.line_segment([Pos2::new(c.x, c.y + 3.4), Pos2::new(c.x, c.y + 6.2)], s);
            painter.line_segment([Pos2::new(c.x - 2.8, c.y + 6.2), Pos2::new(c.x + 2.8, c.y + 6.2)], s);
        }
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

fn nav_item(ui: &mut egui::Ui, p: Palette, tab: Tab, label: &str, active: bool, badge: bool) -> egui::Response {
    let (rect, resp) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 58.0), egui::Sense::click());
    let pill = Rect::from_center_size(Pos2::new(rect.center().x, rect.top() + 19.0), Vec2::new(56.0, 34.0));
    if active {
        ui.painter().rect_filled(pill, CornerRadius::same(17), mix_color(p.pressed, p.red, 0.28));
    } else if resp.hovered() {
        ui.painter().rect_filled(pill, CornerRadius::same(17), p.raised);
    }
    let icon_col = if active || resp.hovered() { p.ink } else { p.muted };
    let ic = pill.center();
    let pt = ui.painter();
    match tab {
        Tab::Home => {
            let s = Stroke::new(1.8_f32, icon_col);
            let house = vec![
                Pos2::new(ic.x - 8.0, ic.y - 1.0),
                Pos2::new(ic.x, ic.y - 8.0),
                Pos2::new(ic.x + 8.0, ic.y - 1.0),
                Pos2::new(ic.x + 6.5, ic.y - 1.0),
                Pos2::new(ic.x + 6.5, ic.y + 7.5),
                Pos2::new(ic.x - 6.5, ic.y + 7.5),
                Pos2::new(ic.x - 6.5, ic.y - 1.0),
                Pos2::new(ic.x - 8.0, ic.y - 1.0),
            ];
            pt.add(egui::Shape::line(house, s));
            pt.rect_stroke(Rect::from_center_size(Pos2::new(ic.x, ic.y + 4.0), Vec2::new(4.5, 6.5)), CornerRadius::same(1), Stroke::new(1.4_f32, icon_col), egui::StrokeKind::Middle);
        }
        Tab::Chat => {
            // Double speech bubble outline
            let s = Stroke::new(1.5_f32, icon_col);
            pt.rect_stroke(Rect::from_center_size(Pos2::new(ic.x - 3.0, ic.y - 2.5), Vec2::new(12.0, 9.0)), CornerRadius::same(2), s, egui::StrokeKind::Middle);
            pt.rect_filled(Rect::from_center_size(Pos2::new(ic.x + 3.0, ic.y + 2.5), Vec2::new(11.0, 8.5)), CornerRadius::same(2), if active { mix_color(p.pressed, p.red, 0.28) } else { p.pressed });
            pt.rect_stroke(Rect::from_center_size(Pos2::new(ic.x + 3.0, ic.y + 2.5), Vec2::new(11.0, 8.5)), CornerRadius::same(2), s, egui::StrokeKind::Middle);
        }
        Tab::Messages => {
            // Single speech bubble outline + optional top-right red dot
            let s = Stroke::new(1.6_f32, icon_col);
            let br = Rect::from_center_size(Pos2::new(ic.x, ic.y - 1.0), Vec2::new(15.5, 11.5));
            pt.rect_stroke(br, CornerRadius::same(2), s, egui::StrokeKind::Middle);
            pt.line_segment([Pos2::new(br.left() + 3.5, br.bottom()), Pos2::new(br.left() + 2.0, br.bottom() + 3.5)], s);
            pt.line_segment([Pos2::new(br.left() + 2.0, br.bottom() + 3.5), Pos2::new(br.left() + 7.0, br.bottom())], s);
            if badge {
                pt.circle_filled(Pos2::new(br.right() + 0.5, br.top() + 0.5), 4.2, Color32::from_rgb(239, 68, 68));
            }
        }
        Tab::Files => {
            // Folder outline with top-left tab
            let s = Stroke::new(1.6_f32, icon_col);
            let folder = vec![
                Pos2::new(ic.x - 8.0, ic.y - 5.5),
                Pos2::new(ic.x - 2.0, ic.y - 5.5),
                Pos2::new(ic.x, ic.y - 3.0),
                Pos2::new(ic.x + 8.0, ic.y - 3.0),
                Pos2::new(ic.x + 8.0, ic.y + 6.5),
                Pos2::new(ic.x - 8.0, ic.y + 6.5),
                Pos2::new(ic.x - 8.0, ic.y - 5.5),
            ];
            pt.add(egui::Shape::line(folder, s));
        }
        Tab::Apps => {
            let s = Stroke::new(1.5_f32, icon_col);
            for dx in [-4.5_f32, 4.5] {
                for dy in [-4.5_f32, 4.5] {
                    pt.rect_stroke(Rect::from_center_size(Pos2::new(ic.x + dx, ic.y + dy), Vec2::splat(6.5)), CornerRadius::same(2), s, egui::StrokeKind::Middle);
                }
            }
        }
        Tab::Pair => draw_phone_icon(pt, ic, icon_col),
        Tab::Settings => {
            // Outlined gear/cog icon
            let s = Stroke::new(1.5_f32, icon_col);
            pt.circle_stroke(ic, 5.2, s);
            pt.circle_stroke(ic, 2.4, s);
            for k in 0..8 {
                let a = k as f32 * (std::f32::consts::TAU / 8.0);
                let p0 = Pos2::new(ic.x + a.cos() * 5.6, ic.y + a.sin() * 5.6);
                let p1 = Pos2::new(ic.x + a.cos() * 8.2, ic.y + a.sin() * 8.2);
                pt.line_segment([p0, p1], Stroke::new(2.0_f32, icon_col));
            }
        }
    }
    let text_color = if active || resp.hovered() { p.ink } else { p.muted };
    let lbl = if active { RichText::new(label).strong().size(11.0).color(text_color) } else { RichText::new(label).size(11.0).color(text_color) };
    ui.put(
        Rect::from_center_size(Pos2::new(rect.center().x, rect.bottom() - 9.0), Vec2::new(rect.width(), 16.0)),
        egui::Label::new(lbl).selectable(false),
    );
    resp
}

/// Phone-matched extruded neumorphic card (`neuRaised`): top-left highlight shadow +
/// bottom-right dark shadow + soft top rim, drawn behind the card contents.
fn card_frame(ui: &mut egui::Ui, p: Palette, body: impl FnOnce(&mut egui::Ui)) {
    let shadow_idx = ui.painter().add(egui::Shape::Noop);
    let inner = egui::Frame::NONE
        .fill(p.card)
        .stroke(Stroke::new(1.0_f32, p.line))
        .corner_radius(14.0)
        .inner_margin(18.0)
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            body(ui);
        });
    let r = inner.response.rect;
    let cr = CornerRadius::same(14);
    let tl_alpha = if p.light { 180 } else { 110 };
    let br_alpha = if p.light { 140 } else { 200 };
    let tl = Color32::from_rgba_unmultiplied(p.neu_hi.r(), p.neu_hi.g(), p.neu_hi.b(), tl_alpha);
    let br = Color32::from_rgba_unmultiplied(p.neu_lo.r(), p.neu_lo.g(), p.neu_lo.b(), br_alpha);
    ui.painter().set(
        shadow_idx,
        egui::Shape::Vec(vec![
            egui::epaint::RectShape::filled(r.translate(Vec2::new(-2.0, -2.0)), cr, tl).into(),
            egui::epaint::RectShape::filled(r.translate(Vec2::new(3.0, 3.0)), cr, br).into(),
        ]),
    );
    let top_l = Pos2::new(r.left() + 14.0, r.top() + 1.0);
    let top_r = Pos2::new(r.right() - 14.0, r.top() + 1.0);
    if top_r.x > top_l.x {
        ui.painter().line_segment([top_l, top_r], Stroke::new(1.0_f32, p.hi));
    }
}

fn divider(ui: &mut egui::Ui, p: Palette) {
    ui.add_space(6.0);
    let (rect, _) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 1.0), egui::Sense::hover());
    ui.painter().rect_filled(rect, CornerRadius::ZERO, mix_color(p.bg, p.line, 0.65));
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
    let border = if primary { p.red } else { mix_color(p.raised, p.line, 0.7) };
    let btn = egui::Button::new(RichText::new(label).size(12.5).strong().color(fg))
        .fill(fill)
        .stroke(Stroke::new(1.0_f32, border))
        .corner_radius(17.0)
        .min_size(Vec2::new(0.0, 34.0));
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

/// Lucide `smartphone` icon (24x24 viewBox scaled to 17px).
fn draw_phone_icon(painter: &egui::Painter, c: Pos2, color: Color32) {
    let s = Stroke::new(1.7_f32, color);
    let sc = 17.0_f32 / 24.0_f32;
    let pt = |x: f32, y: f32| Pos2::new(c.x + (x - 12.0) * sc, c.y + (y - 12.0) * sc);
    let body = Rect::from_min_max(pt(6.0, 2.0), pt(18.0, 22.0));
    painter.rect_stroke(body, CornerRadius::same(3), s, egui::StrokeKind::Middle);
    painter.line_segment([pt(11.0, 18.0), pt(13.0, 18.0)], s);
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
