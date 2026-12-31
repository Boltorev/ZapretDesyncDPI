use std::sync::atomic::{AtomicU8, Ordering};

use crate::i18n_data;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Lang {
    Ru = 0,
    En = 1,
    Zh = 2,
}

static CURRENT: AtomicU8 = AtomicU8::new(Lang::Ru as u8);

pub fn current() -> Lang {
    match CURRENT.load(Ordering::Relaxed) {
        1 => Lang::En,
        2 => Lang::Zh,
        _ => Lang::Ru,
    }
}

pub fn current_code() -> &'static str {
    match current() {
        Lang::Ru => "ru",
        Lang::En => "en",
        Lang::Zh => "zh",
    }
}

#[cfg(windows)]
fn system_lang() -> Lang {
    #[link(name = "kernel32")]
    extern "system" {
        fn GetUserDefaultUILanguage() -> u16;
    }
    let lang_id = unsafe { GetUserDefaultUILanguage() } & 0x03ff;
    match lang_id {
        0x04 => Lang::Zh,
        0x19 => Lang::Ru,
        _ => Lang::En,
    }
}

#[cfg(not(windows))]
fn system_lang() -> Lang {
    let raw = std::env::var("LC_ALL")
        .or_else(|_| std::env::var("LC_MESSAGES"))
        .or_else(|_| std::env::var("LANG"))
        .unwrap_or_default()
        .to_ascii_lowercase();
    if raw.starts_with("zh") {
        Lang::Zh
    } else if raw.starts_with("ru") {
        Lang::Ru
    } else {
        Lang::En
    }
}

pub fn resolve(setting: &str) -> Lang {
    match setting {
        "ru" => Lang::Ru,
        "en" => Lang::En,
        "zh" => Lang::Zh,
        _ => system_lang(),
    }
}

pub fn set_language(setting: &str) {
    CURRENT.store(resolve(setting) as u8, Ordering::Relaxed);
}

pub fn t(ru: &'static str) -> &'static str {
    match current() {
        Lang::Ru => ru,
        Lang::En => i18n_data::en(ru).unwrap_or(ru),
        Lang::Zh => i18n_data::zh(ru).unwrap_or(ru),
    }
}

/// Format a translated template. Every language arm keeps the same placeholders.
#[macro_export]
macro_rules! trf {
    ($ru:literal, $en:literal, $zh:literal $(, $($args:tt)*)?) => {{
        match $crate::i18n::current() {
            $crate::i18n::Lang::Ru => format!($ru $(, $($args)*)?),
            $crate::i18n::Lang::En => format!($en $(, $($args)*)?),
            $crate::i18n::Lang::Zh => format!($zh $(, $($args)*)?),
        }
    }};
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn translations_switch() {
        set_language("ru");
        assert_eq!(t("Настройки"), "Настройки");
        set_language("en");
        assert_eq!(t("Настройки"), "Settings");
        assert_eq!(t("ВЫКЛЮЧЕНО"), "OFF");
        set_language("zh");
        assert_eq!(t("Настройки"), "设置");
        assert_eq!(t("ВЫКЛЮЧЕНО"), "已关闭");
        set_language("ru");
    }
}
