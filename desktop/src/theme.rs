use eframe::egui::{self, Color32, FontData, FontDefinitions, FontFamily, FontId, Visuals};
use std::sync::{Arc, OnceLock, RwLock};

#[derive(Clone, Copy)]
pub struct Palette {
    pub is_dark: bool,
    pub surface: Color32,
    pub card: Color32,
    pub outline: Color32,
    pub text_primary: Color32,
    pub text_secondary: Color32,
    pub brand: Color32,
    pub on_brand: Color32,
    pub brand_container: Color32,
    pub on_brand_container: Color32,
    pub state_on: Color32,
    pub state_off: Color32,
    pub state_busy: Color32,
    pub active_text: Color32,
    pub power_on_start: Color32,
    pub power_on_end: Color32,
    pub power_off_start: Color32,
    pub power_off_end: Color32,
    pub power_busy_start: Color32,
    pub power_busy_end: Color32,
    pub log_bg: Color32,
    pub log_text: Color32,
    pub switch_off_track: Color32,
}

pub struct ThemeOption {
    pub id: &'static str,
    pub title: &'static str,
    pub description: &'static str,
}

pub const THEMES: &[ThemeOption] = &[
    ThemeOption {
        id: "default",
        title: "Изумруд",
        description: "Стандартная тема приложения — как сейчас",
    },
    ThemeOption {
        id: "midnight",
        title: "Полночь",
        description: "Глубокий индиго и мягкий фиолетовый акцент",
    },
    ThemeOption {
        id: "ocean",
        title: "Океан",
        description: "Тёмно-бирюзовые оттенки и морской бриз",
    },
    ThemeOption {
        id: "ruby",
        title: "Рубин",
        description: "Глубокий бордово-рубиновый стиль с алым свечением",
    },
    ThemeOption {
        id: "amoled",
        title: "AMOLED",
        description: "Чистый чёрный фон для OLED и электро-синий акцент",
    },
    ThemeOption {
        id: "sunset",
        title: "Закат",
        description: "Тёплый персиковый фон и терракотовый акцент",
    },
    ThemeOption {
        id: "lavender",
        title: "Лаванда",
        description: "Светлая сиреневая тема с мягким фиолетовым",
    },
    ThemeOption {
        id: "sky",
        title: "Небо",
        description: "Светлая голубая тема с воздушным оттенком",
    },
    ThemeOption {
        id: "rose",
        title: "Роза",
        description: "Светлая пудрово-розовая тема с ягодным акцентом",
    },
    ThemeOption {
        id: "graphite",
        title: "Графит",
        description: "Тёмный графитовый фон с тёплым золотым акцентом",
    },
    ThemeOption {
        id: "mint",
        title: "Мята",
        description: "Светлая мятная тема со свежим зелёным акцентом",
    },
];

pub fn theme_title(id: &str) -> &'static str {
    crate::i18n::t(
        THEMES
            .iter()
            .find(|t| t.id == id)
            .map(|t| t.title)
            .unwrap_or("Изумруд"),
    )
}

pub fn valid_theme(id: &str) -> bool {
    THEMES.iter().any(|t| t.id == id)
}

fn rgb(hex: u32) -> Color32 {
    Color32::from_rgb(
        ((hex >> 16) & 0xff) as u8,
        ((hex >> 8) & 0xff) as u8,
        (hex & 0xff) as u8,
    )
}

pub fn palette_for(id: &str) -> Palette {
    match id {
        "midnight" => Palette {
            is_dark: true,
            surface: rgb(0x080B14),
            card: rgb(0x111827),
            outline: rgb(0x25324A),
            text_primary: rgb(0xF1F5FF),
            text_secondary: rgb(0x94A3C4),
            brand: rgb(0x8B7CFF),
            on_brand: rgb(0x090C16),
            brand_container: rgb(0x1D2442),
            on_brand_container: rgb(0xE4DEFF),
            state_on: rgb(0x5EEAD4),
            state_off: rgb(0xFDA4AF),
            state_busy: rgb(0xFBBF24),
            active_text: rgb(0xB9A7FF),
            power_on_start: rgb(0xA78BFA),
            power_on_end: rgb(0x5B21B6),
            power_off_start: rgb(0xB9557A),
            power_off_end: rgb(0x4A1F3C),
            power_busy_start: rgb(0xF0B95B),
            power_busy_end: rgb(0x8A5A14),
            log_bg: rgb(0x050810),
            log_text: rgb(0xC7D2FE),
            switch_off_track: rgb(0x25324A),
        },
        "ocean" => Palette {
            is_dark: true,
            surface: rgb(0x061820),
            card: rgb(0x0B2631),
            outline: rgb(0x184251),
            text_primary: rgb(0xE6F8FA),
            text_secondary: rgb(0x8FB8C2),
            brand: rgb(0x2DD4BF),
            on_brand: rgb(0x042F2E),
            brand_container: rgb(0x103A44),
            on_brand_container: rgb(0xCFFAFE),
            state_on: rgb(0x34D399),
            state_off: rgb(0xFDA4AF),
            state_busy: rgb(0xFBBF24),
            active_text: rgb(0x67E8F9),
            power_on_start: rgb(0x22D3EE),
            power_on_end: rgb(0x0E7490),
            power_off_start: rgb(0xE8735E),
            power_off_end: rgb(0x8E2A3F),
            power_busy_start: rgb(0xF0B95B),
            power_busy_end: rgb(0x8A5A14),
            log_bg: rgb(0x031015),
            log_text: rgb(0xA7F3D0),
            switch_off_track: rgb(0x184251),
        },
        "ruby" => Palette {
            is_dark: true,
            surface: rgb(0x12080C),
            card: rgb(0x1F0E14),
            outline: rgb(0x3E1E2A),
            text_primary: rgb(0xFDECEF),
            text_secondary: rgb(0xC4A0AA),
            brand: rgb(0xF43F5E),
            on_brand: rgb(0xFFFFFF),
            brand_container: rgb(0x3B121E),
            on_brand_container: rgb(0xFFD7DE),
            state_on: rgb(0x4ADE80),
            state_off: rgb(0xFB7185),
            state_busy: rgb(0xFBBF24),
            active_text: rgb(0xFF8FA3),
            power_on_start: rgb(0xFB5A78),
            power_on_end: rgb(0x9F1239),
            power_off_start: rgb(0x6B3A4A),
            power_off_end: rgb(0x2B121B),
            power_busy_start: rgb(0xF0B95B),
            power_busy_end: rgb(0x8A5A14),
            log_bg: rgb(0x0B0407),
            log_text: rgb(0xFFD2DA),
            switch_off_track: rgb(0x3E1E2A),
        },
        "amoled" => Palette {
            is_dark: true,
            surface: rgb(0x000000),
            card: rgb(0x0A0B0E),
            outline: rgb(0x20232A),
            text_primary: rgb(0xF5F7FA),
            text_secondary: rgb(0x9AA3B2),
            brand: rgb(0x4C9AFF),
            on_brand: rgb(0x041A33),
            brand_container: rgb(0x0D2038),
            on_brand_container: rgb(0xD6E8FF),
            state_on: rgb(0x3DDC97),
            state_off: rgb(0xFF6B7A),
            state_busy: rgb(0xF5C451),
            active_text: rgb(0x6CB4FF),
            power_on_start: rgb(0x4C9AFF),
            power_on_end: rgb(0x0B4FB3),
            power_off_start: rgb(0x8F3345),
            power_off_end: rgb(0x3A1018),
            power_busy_start: rgb(0xD9A63A),
            power_busy_end: rgb(0x6A4B0F),
            log_bg: rgb(0x000000),
            log_text: rgb(0xCFE3FF),
            switch_off_track: rgb(0x20232A),
        },
        "sunset" => Palette {
            is_dark: false,
            surface: rgb(0xFBEFE5),
            card: rgb(0xFFF7F0),
            outline: rgb(0xEFD2C2),
            text_primary: rgb(0x2A1610),
            text_secondary: rgb(0x8B6255),
            brand: rgb(0xE76F51),
            on_brand: rgb(0xFFFFFF),
            brand_container: rgb(0xFFDCCB),
            on_brand_container: rgb(0x4A180D),
            state_on: rgb(0x2A9D8F),
            state_off: rgb(0xC84343),
            state_busy: rgb(0xC98616),
            active_text: rgb(0x9C3F12),
            power_on_start: rgb(0xE99A3A),
            power_on_end: rgb(0xB84A27),
            power_off_start: rgb(0xEE7354),
            power_off_end: rgb(0xA33244),
            power_busy_start: rgb(0xE3A23A),
            power_busy_end: rgb(0x8D5A0A),
            log_bg: rgb(0x24130E),
            log_text: rgb(0xFFD6C9),
            switch_off_track: rgb(0xEFD2C2),
        },
        "lavender" => Palette {
            is_dark: false,
            surface: rgb(0xF1ECFF),
            card: rgb(0xFAF6FF),
            outline: rgb(0xDDD0F5),
            text_primary: rgb(0x211832),
            text_secondary: rgb(0x776890),
            brand: rgb(0x7C5CFF),
            on_brand: rgb(0xFFFFFF),
            brand_container: rgb(0xEBE3FF),
            on_brand_container: rgb(0x2A1B5A),
            state_on: rgb(0x2E9D72),
            state_off: rgb(0xD64B6A),
            state_busy: rgb(0xC98616),
            active_text: rgb(0x6A4CE0),
            power_on_start: rgb(0x9A7CFF),
            power_on_end: rgb(0x5636C9),
            power_off_start: rgb(0xD9648F),
            power_off_end: rgb(0x872653),
            power_busy_start: rgb(0xD08A1F),
            power_busy_end: rgb(0x8E5A0A),
            log_bg: rgb(0x19142D),
            log_text: rgb(0xDDD3FF),
            switch_off_track: rgb(0xDDD0F5),
        },
        "sky" => Palette {
            is_dark: false,
            surface: rgb(0xEAF3FF),
            card: rgb(0xF6FAFF),
            outline: rgb(0xC9DDF7),
            text_primary: rgb(0x12233D),
            text_secondary: rgb(0x56708E),
            brand: rgb(0x2F7FE0),
            on_brand: rgb(0xFFFFFF),
            brand_container: rgb(0xD9E9FF),
            on_brand_container: rgb(0x123A6B),
            state_on: rgb(0x1E8E5A),
            state_off: rgb(0xD14B5A),
            state_busy: rgb(0xC98616),
            active_text: rgb(0x1D6FD6),
            power_on_start: rgb(0x4DB8FF),
            power_on_end: rgb(0x1668C9),
            power_off_start: rgb(0xE37373),
            power_off_end: rgb(0xA32E44),
            power_busy_start: rgb(0xE3A23A),
            power_busy_end: rgb(0x8D5A0A),
            log_bg: rgb(0x0E1B2E),
            log_text: rgb(0xC9DEFF),
            switch_off_track: rgb(0xC9DDF7),
        },
        "rose" => Palette {
            is_dark: false,
            surface: rgb(0xFDEAF0),
            card: rgb(0xFFF5F8),
            outline: rgb(0xF3CBD8),
            text_primary: rgb(0x341822),
            text_secondary: rgb(0x8D5D6E),
            brand: rgb(0xD6457A),
            on_brand: rgb(0xFFFFFF),
            brand_container: rgb(0xFFDCE8),
            on_brand_container: rgb(0x5A1534),
            state_on: rgb(0x238B68),
            state_off: rgb(0xC84B63),
            state_busy: rgb(0xC98616),
            active_text: rgb(0xC23A70),
            power_on_start: rgb(0xFF7FB0),
            power_on_end: rgb(0xB62B6B),
            power_off_start: rgb(0xE26A7F),
            power_off_end: rgb(0x8F2848),
            power_busy_start: rgb(0xE3A23A),
            power_busy_end: rgb(0x8D5A0A),
            log_bg: rgb(0x2A111A),
            log_text: rgb(0xFFD3E0),
            switch_off_track: rgb(0xF3CBD8),
        },
        "graphite" => Palette {
            is_dark: true,
            surface: rgb(0x111214),
            card: rgb(0x1A1C20),
            outline: rgb(0x2E323A),
            text_primary: rgb(0xF3F5F8),
            text_secondary: rgb(0xA0A7B4),
            brand: rgb(0xF2B84B),
            on_brand: rgb(0x1B1407),
            brand_container: rgb(0x3A2C12),
            on_brand_container: rgb(0xFFE3A8),
            state_on: rgb(0x4ADE80),
            state_off: rgb(0xFB7185),
            state_busy: rgb(0xFBBF24),
            active_text: rgb(0xF5C563),
            power_on_start: rgb(0xF2B84B),
            power_on_end: rgb(0xA16207),
            power_off_start: rgb(0xB9557A),
            power_off_end: rgb(0x4A1F3C),
            power_busy_start: rgb(0xF0B95B),
            power_busy_end: rgb(0x8A5A14),
            log_bg: rgb(0x0B0C0E),
            log_text: rgb(0xE5E7EB),
            switch_off_track: rgb(0x2E323A),
        },
        "mint" => Palette {
            is_dark: false,
            surface: rgb(0xEAF8F1),
            card: rgb(0xF6FEF9),
            outline: rgb(0xC4E8D6),
            text_primary: rgb(0x11291F),
            text_secondary: rgb(0x5B7D6D),
            brand: rgb(0x20A67A),
            on_brand: rgb(0xFFFFFF),
            brand_container: rgb(0xD2F3E3),
            on_brand_container: rgb(0x0D3B2A),
            state_on: rgb(0x1F9D6B),
            state_off: rgb(0xD14B5A),
            state_busy: rgb(0xC98616),
            active_text: rgb(0x158A63),
            power_on_start: rgb(0x45C99A),
            power_on_end: rgb(0x12805D),
            power_off_start: rgb(0xE37373),
            power_off_end: rgb(0xA32E44),
            power_busy_start: rgb(0xE3A23A),
            power_busy_end: rgb(0x8D5A0A),
            log_bg: rgb(0x0F2119),
            log_text: rgb(0xC9F2DF),
            switch_off_track: rgb(0xC4E8D6),
        },
        _ => Palette {
            // Изумруд: тёмная палитра, как стандартная тема на телефоне.
            is_dark: true,
            surface: rgb(0x0C120E),
            card: rgb(0x151D18),
            outline: rgb(0x26332B),
            text_primary: rgb(0xE8F1EA),
            text_secondary: rgb(0x9DB0A2),
            brand: rgb(0x5FD39A),
            on_brand: rgb(0x07110C),
            brand_container: rgb(0x123524),
            on_brand_container: rgb(0xD6F5E3),
            state_on: rgb(0x5FD39A),
            state_off: rgb(0xEF6B6B),
            state_busy: rgb(0xF2B84B),
            active_text: rgb(0x5FD39A),
            power_on_start: rgb(0x22A06B),
            power_on_end: rgb(0x0B5E3A),
            power_off_start: rgb(0xD34B46),
            power_off_end: rgb(0x7E1E24),
            power_busy_start: rgb(0xE0A030),
            power_busy_end: rgb(0x9A640B),
            log_bg: rgb(0x080D0A),
            log_text: rgb(0x9FE3BE),
            switch_off_track: rgb(0x26332B),
        },
    }
}

static CURRENT: OnceLock<RwLock<Palette>> = OnceLock::new();
static CURRENT_ID: OnceLock<RwLock<String>> = OnceLock::new();

fn current_lock() -> &'static RwLock<Palette> {
    CURRENT.get_or_init(|| RwLock::new(palette_for("default")))
}

fn id_lock() -> &'static RwLock<String> {
    CURRENT_ID.get_or_init(|| RwLock::new("default".to_string()))
}

pub fn current() -> Palette {
    *current_lock().read().unwrap_or_else(|e| e.into_inner())
}

pub fn current_id() -> String {
    id_lock().read().unwrap_or_else(|e| e.into_inner()).clone()
}

pub fn set_theme(id: &str) -> bool {
    if !valid_theme(id) {
        return false;
    }
    if let Ok(mut cur) = current_lock().write() {
        *cur = palette_for(id);
    }
    if let Ok(mut cur_id) = id_lock().write() {
        *cur_id = id.to_string();
    }
    true
}

pub fn surface() -> Color32 { current().surface }
pub fn card() -> Color32 { current().card }
pub fn outline() -> Color32 { current().outline }
pub fn text_primary() -> Color32 { current().text_primary }
pub fn text_secondary() -> Color32 { current().text_secondary }
pub fn brand() -> Color32 { current().brand }
pub fn on_brand() -> Color32 { current().on_brand }
pub fn brand_container() -> Color32 { current().brand_container }
pub fn on_brand_container() -> Color32 { current().on_brand_container }
pub fn state_on() -> Color32 { current().state_on }
pub fn state_off() -> Color32 { current().state_off }
pub fn state_busy() -> Color32 { current().state_busy }
pub fn active_text() -> Color32 { current().active_text }
pub fn power_on_start() -> Color32 { current().power_on_start }
pub fn power_on_end() -> Color32 { current().power_on_end }
pub fn power_off_start() -> Color32 { current().power_off_start }
pub fn power_off_end() -> Color32 { current().power_off_end }
pub fn power_busy_start() -> Color32 { current().power_busy_start }
pub fn power_busy_end() -> Color32 { current().power_busy_end }
pub fn log_bg() -> Color32 { current().log_bg }
pub fn log_text() -> Color32 { current().log_text }
pub fn switch_off_track() -> Color32 { current().switch_off_track }

pub fn alpha(c: Color32, a: u8) -> Color32 {
    Color32::from_rgba_unmultiplied(c.r(), c.g(), c.b(), a)
}

pub fn mix(a: Color32, b: Color32, t: f32) -> Color32 {
    let t = t.clamp(0.0, 1.0);
    Color32::from_rgb(
        (a.r() as f32 + (b.r() as f32 - a.r() as f32) * t).round() as u8,
        (a.g() as f32 + (b.g() as f32 - a.g() as f32) * t).round() as u8,
        (a.b() as f32 + (b.b() as f32 - a.b() as f32) * t).round() as u8,
    )
}

pub const WHITE: Color32 = Color32::WHITE;

pub fn medium_family() -> FontFamily {
    FontFamily::Name(Arc::from("zapret_medium"))
}

pub fn bold_family() -> FontFamily {
    FontFamily::Name(Arc::from("zapret_bold"))
}

pub fn regular(px: f32) -> FontId {
    FontId::new(px, FontFamily::Proportional)
}

pub fn medium(px: f32) -> FontId {
    FontId::new(px, medium_family())
}

pub fn bold(px: f32) -> FontId {
    FontId::new(px, bold_family())
}

pub fn mono(px: f32) -> FontId {
    FontId::new(px, FontFamily::Monospace)
}

pub fn install(ctx: &egui::Context) {
    let mut fonts = FontDefinitions::default();
    fonts.font_data.insert(
        "roboto_regular".to_owned(),
        FontData::from_static(include_bytes!("../assets/fonts/Roboto-Regular.ttf")).into(),
    );
    fonts.font_data.insert(
        "roboto_medium".to_owned(),
        FontData::from_static(include_bytes!("../assets/fonts/Roboto-Medium.ttf")).into(),
    );
    fonts.font_data.insert(
        "roboto_bold".to_owned(),
        FontData::from_static(include_bytes!("../assets/fonts/Roboto-Bold.ttf")).into(),
    );
    fonts.font_data.insert(
        "roboto_mono".to_owned(),
        FontData::from_static(include_bytes!("../assets/fonts/RobotoMono-Regular.ttf")).into(),
    );

    let mut fallbacks: Vec<String> = Vec::new();
    #[cfg(target_os = "windows")]
    let system_fonts: &[(&str, &[&str])] = &[
        ("fallback_symbols", &[r"C:\Windows\Fonts\seguisym.ttf"]),
        (
            "fallback_cjk",
            &[
                r"C:\Windows\Fonts\msyh.ttc",
                r"C:\Windows\Fonts\simhei.ttf",
            ],
        ),
    ];
    #[cfg(target_os = "macos")]
    let system_fonts: &[(&str, &[&str])] = &[
        (
            "fallback_symbols",
            &[
                "/System/Library/Fonts/Apple Symbols.ttf",
                "/System/Library/Fonts/Supplemental/Arial Unicode.ttf",
            ],
        ),
        (
            "fallback_cjk",
            &[
                "/System/Library/Fonts/PingFang.ttc",
                "/System/Library/Fonts/STHeiti Light.ttc",
            ],
        ),
    ];
    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    let system_fonts: &[(&str, &[&str])] = &[];
    for (name, paths) in system_fonts {
        for path in *paths {
            if let Ok(bytes) = std::fs::read(path) {
                fonts
                    .font_data
                    .insert((*name).to_owned(), FontData::from_owned(bytes).into());
                fallbacks.push((*name).to_owned());
                break;
            }
        }
    }

    let default_prop = fonts
        .families
        .get(&FontFamily::Proportional)
        .cloned()
        .unwrap_or_default();
    let default_mono = fonts
        .families
        .get(&FontFamily::Monospace)
        .cloned()
        .unwrap_or_default();

    let mut prop = vec!["roboto_regular".to_owned()];
    prop.extend(default_prop.iter().cloned());
    prop.extend(fallbacks.iter().cloned());
    fonts.families.insert(FontFamily::Proportional, prop.clone());

    let mut med = vec!["roboto_medium".to_owned()];
    med.extend(prop.iter().skip(1).cloned());
    fonts.families.insert(medium_family(), med);

    let mut bold_list = vec!["roboto_bold".to_owned()];
    bold_list.extend(prop.iter().skip(1).cloned());
    fonts.families.insert(bold_family(), bold_list);

    let mut mono = vec!["roboto_mono".to_owned()];
    mono.extend(default_mono);
    mono.extend(fallbacks);
    fonts.families.insert(FontFamily::Monospace, mono);

    ctx.set_fonts(fonts);
    apply_visuals(ctx);

    let mut style = (*ctx.style()).clone();
    style.spacing.item_spacing = egui::vec2(0.0, 0.0);
    style.spacing.button_padding = egui::vec2(8.0, 4.0);
    style.spacing.scroll.bar_width = 4.0;
    style.spacing.scroll.floating = false;
    style.interaction.selectable_labels = false;
    ctx.set_style(style);
}

pub fn apply_visuals(ctx: &egui::Context) {
    let p = current();
    let mut visuals = if p.is_dark { Visuals::dark() } else { Visuals::light() };
    visuals.panel_fill = p.surface;
    visuals.window_fill = p.card;
    visuals.extreme_bg_color = p.card;
    visuals.faint_bg_color = p.surface;
    visuals.override_text_color = Some(p.text_primary);
    visuals.hyperlink_color = p.brand;
    visuals.selection.bg_fill = p.brand;
    visuals.selection.stroke = egui::Stroke::new(1.0_f32, p.on_brand);
    visuals.widgets.noninteractive.bg_fill = p.card;
    visuals.widgets.inactive.bg_fill = p.surface;
    visuals.widgets.inactive.fg_stroke = egui::Stroke::new(1.0_f32, p.text_primary);
    visuals.widgets.hovered.bg_fill = p.brand_container;
    visuals.widgets.hovered.fg_stroke = egui::Stroke::new(1.0_f32, p.text_primary);
    visuals.widgets.active.bg_fill = p.brand_container;
    visuals.widgets.active.fg_stroke = egui::Stroke::new(1.0_f32, p.text_primary);
    ctx.set_visuals(visuals);
}
