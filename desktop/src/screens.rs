use crate::app::{
    effective_theme_id, App, LogEntry, LogLevel, Modal, Phase, Screen, Status, TelegramPhase,
    APP_VERSION,
};
use crate::config;
use crate::diagnostics;
use crate::platform;
use crate::theme;
use crate::widgets::{self as w, ButtonKind, HAlign, NavIcon};
use chrono::Local;
use std::time::Instant;
use eframe::egui::{
    self, Align2, Color32, CornerRadius, Id, Margin, Pos2, Rect, ScrollArea, Sense, Stroke,
    StrokeKind, TextEdit, Ui, Vec2,
};

const PAD_SIDE: i8 = 20;

fn phase_color(phase: Phase) -> Color32 {
    match phase {
        Phase::Running => theme::active_text(),
        Phase::Starting | Phase::Stopping => theme::state_busy(),
        Phase::Stopped | Phase::Error => theme::state_off(),
    }
}

fn phase_gradient(phase: Phase) -> (Color32, Color32) {
    match phase {
        Phase::Running => (theme::power_on_start(), theme::power_on_end()),
        Phase::Starting | Phase::Stopping => {
            (theme::power_busy_start(), theme::power_busy_end())
        }
        Phase::Stopped | Phase::Error => {
            (theme::power_off_start(), theme::power_off_end())
        }
    }
}

fn phase_label(phase: Phase) -> &'static str {
    match phase {
        Phase::Stopped => crate::i18n::t("ВЫКЛЮЧЕНО"),
        Phase::Starting => crate::i18n::t("ЗАПУСК…"),
        Phase::Running => crate::i18n::t("РАБОТАЕТ"),
        Phase::Stopping => crate::i18n::t("ОСТАНОВКА…"),
        Phase::Error => crate::i18n::t("ОШИБКА"),
    }
}

fn phase_vpn_value(phase: Phase) -> &'static str {
    match phase {
        Phase::Stopped => crate::i18n::t("Остановлен"),
        Phase::Starting => crate::i18n::t("Запуск…"),
        Phase::Running => crate::i18n::t("Работает"),
        Phase::Stopping => crate::i18n::t("Остановка…"),
        Phase::Error => crate::i18n::t("Ошибка"),
    }
}

fn phase_hint(phase: Phase, status: &Status) -> String {
    if phase == Phase::Error && !status.message.is_empty() {
        return status.message.clone();
    }
    match phase {
        Phase::Stopped => crate::i18n::t("Нажмите, чтобы включить VPN").to_string(),
        Phase::Starting => crate::i18n::t("Проверяем стратегии и создаём туннель…").to_string(),
        Phase::Running => {
            if status.mode_tun {
                crate::i18n::t("VPN активен · трафик идёт через RustRoute").to_string()
            } else {
                crate::i18n::t("SOCKS5-прокси активен · трафик идёт через RustRoute").to_string()
            }
        }
        Phase::Stopping => crate::i18n::t("Закрываем туннель…").to_string(),
        Phase::Error => crate::i18n::t("Не удалось запустить VPN. Подробности в журнале.").to_string(),
    }
}

fn format_uptime(started: Option<Instant>) -> String {
    let Some(started) = started else {
        return "—".to_string();
    };
    let total = started.elapsed().as_secs();
    let hours = total / 3600;
    let minutes = (total % 3600) / 60;
    let seconds = total % 60;
    if hours > 0 {
        format!("{hours}:{minutes:02}:{seconds:02}")
    } else {
        format!("{minutes:02}:{seconds:02}")
    }
}

fn kv_row(ui: &mut Ui, left: &str, right: &str, pad_v: f32) {
    let font = theme::regular(14.0);
    let h = w::line_height(&font) + pad_v * 2.0;
    let width = ui.available_width();
    let (rect, _) = ui.allocate_exact_size(Vec2::new(width, h), Sense::hover());
    w::text_in(ui, rect, left, font, theme::text_secondary(), HAlign::Left);
    w::text_in_clipped(
        ui,
        rect,
        right,
        theme::bold(14.0),
        theme::text_primary(),
        HAlign::Right,
    );
}

fn screen_title(ui: &mut Ui, title: &str, subtitle: Option<&str>, subtitle_size: f32, gap: f32) {
    let width = ui.available_width();
    let title_font = theme::bold(30.0);
    let title_h = w::line_height(&title_font);
    let (rect, _) = ui.allocate_exact_size(Vec2::new(width, title_h), Sense::hover());
    w::text_in(ui, rect, title, title_font, theme::text_primary(), HAlign::Left);
    if let Some(sub) = subtitle {
        ui.add_space(gap);
        w::paragraph(
            ui,
            sub,
            theme::regular(subtitle_size),
            theme::text_secondary(),
        );
    }
}

fn footer(ui: &mut Ui) {
    ui.add_space(20.0);
    let h = w::line_height(&theme::regular(11.0));
    let (rect, _) = ui.allocate_exact_size(Vec2::new(ui.available_width(), h), Sense::hover());
    w::text_in(
        ui,
        rect,
        "RustRoute · hev 2.20.0 · TG WS Proxy",
        theme::regular(11.0),
        theme::text_secondary(),
        HAlign::Center,
    );
}

fn small_text_button(
    ui: &mut Ui,
    rect: Rect,
    id_source: &str,
    text: &str,
    font_size: f32,
    enabled: bool,
) -> bool {
    w::button_in_rect(
        ui,
        rect,
        id_source,
        text,
        ButtonKind::Text,
        font_size,
        16,
        enabled,
        false,
    )
    .clicked()
}

fn inline_text_button_width(ui: &Ui, text: &str, font_size: f32) -> f32 {
    w::text_width(ui, text, theme::medium(font_size)) + 18.0
}

fn wrap_content_button(
    ui: &mut Ui,
    id_source: &str,
    text: &str,
    kind: ButtonKind,
    height: f32,
    radius: u8,
    enabled: bool,
) -> egui::Response {
    let width = w::wrap_button_width(ui, text, 13.0).max(72.0);
    let (rect, _) = ui.allocate_exact_size(Vec2::new(width, height), Sense::hover());
    w::button_in_rect(ui, rect, id_source, text, kind, 13.0, radius, enabled, false)
}


fn diagnostics_text(app: &App, status: &Status) -> String {
    let time = Local::now().format("%H:%M");
    let net = if app.net.online {
        if app.net.dns_ok { crate::i18n::t("интернет: есть · DNS: OK") } else { crate::i18n::t("интернет: есть · DNS: проблема") }
    } else {
        crate::i18n::t("интернет: нет")
    };
    let vpn_phase = phase_label(status.phase);
    let tun = if status.tun_name.is_empty() { "—" } else { &status.tun_name };
    let tg = match app.telegram.phase {
        TelegramPhase::Running => crate::i18n::t("работает"),
        TelegramPhase::Starting => crate::i18n::t("запускается"),
        TelegramPhase::Error => crate::i18n::t("ошибка"),
        TelegramPhase::Stopped => crate::i18n::t("остановлен"),
    };
    let mut text = String::new();
    text.push_str(crate::i18n::t("Проверка ZapretDesyncDPI\n"));
    text.push_str(&crate::trf!("Время: {}\n", "Time: {}\n", "时间：{}\n", Local::now().format("%d.%m.%Y %H:%M")));
    text.push_str(&crate::trf!("Версия: {APP_VERSION}\n\n", "Version: {APP_VERSION}\n\n", "版本：{APP_VERSION}\n\n"));
    text.push_str(crate::i18n::t("СЕТЬ\n"));
    text.push_str(&format!("  {net}\n\n"));
    text.push_str("VPN\n");
    text.push_str(&crate::trf!("  Состояние: {vpn_phase}\n", "  Status: {vpn_phase}\n", "  状态：{vpn_phase}\n"));
    text.push_str(&crate::trf!("  Пресет: {}\n", "  Preset: {}\n", "  预设：{}\n", status.preset));
    text.push_str(&crate::trf!("  Движок: {}\n", "  Engine: {}\n", "  引擎：{}\n", status.engine_label));
    text.push_str(&format!("  TUN: {tun}\n\n"));
    text.push_str("WARP\n");
    if app.settings.warp_enabled && crate::warp::has_config(&app.settings) {
        text.push_str(&crate::trf!("  Состояние: включён ({})\n", "  Status: enabled ({})\n", "  状态：已启用（{}）\n",
            app.settings.warp_endpoint.trim()
        ));
        text.push_str(&crate::trf!("  Статистика: {}\n\n", "  Statistics: {}\n\n", "  统计：{}\n\n", dpi_core::warp::stats()));
    } else if app.settings.warp_enabled {
        text.push_str(crate::i18n::t("  Состояние: включён, но регистрация не завершена\n\n"));
    } else {
        text.push_str(crate::i18n::t("  Состояние: выключен\n\n"));
    }
    text.push_str(crate::i18n::t("TELEGRAM WS-ПРОКСИ\n"));
    text.push_str(&crate::trf!("  Состояние: {tg}\n", "  Status: {tg}\n", "  状态：{tg}\n"));
    text.push_str(&crate::trf!("  Порт: {}\n", "  Port: {}\n", "  端口：{}\n", app.telegram.port));
    text.push_str(&crate::trf!("  Канал: {}\n", "  Channel: {}\n", "  通道：{}\n", app.telegram.channel.clone().unwrap_or_else(|| "—".to_string())));
    if let Some(err) = &app.telegram.error {
        text.push_str(&crate::trf!("  Ошибка: {err}\n", "  Error: {err}\n", "  错误：{err}\n"));
    }
    text.push_str(&crate::trf!("\nОбновлено в {time}", "\nUpdated at {time}", "\n更新于 {time}"));
    text
}

fn highlighted_log_job(line: &str, query: &str) -> egui::text::LayoutJob {
    let mut job = egui::text::LayoutJob::default();
    let q = query.trim().to_lowercase();
    if q.is_empty() {
        job.append(line, 0.0, egui::TextFormat {
            font_id: theme::mono(11.0),
            color: theme::log_text(),
            ..Default::default()
        });
        return job;
    }
    let lower = line.to_lowercase();
    let mut pos = 0usize;
    let mut found = false;
    while let Some(rel) = lower[pos..].find(&q) {
        let idx = pos + rel;
        if idx > pos {
            job.append(&line[pos..idx], 0.0, egui::TextFormat {
                font_id: theme::mono(11.0),
                color: theme::log_text(),
                ..Default::default()
            });
        }
        let end = (idx + q.len()).min(line.len());
        let mut fmt = egui::TextFormat::default();
        fmt.font_id = theme::mono(11.0);
        fmt.color = theme::on_brand_container();
        fmt.background = theme::brand_container();
        job.append(&line[idx..end], 0.0, fmt);
        found = true;
        pos = end;
    }
    if !found {
        job.append(line, 0.0, egui::TextFormat {
            font_id: theme::mono(11.0),
            color: theme::log_text(),
            ..Default::default()
        });
    } else if pos < line.len() {
        job.append(&line[pos..], 0.0, egui::TextFormat {
            font_id: theme::mono(11.0),
            color: theme::log_text(),
            ..Default::default()
        });
    }
    job
}

impl App {
    pub(crate) fn render_bottom_nav(&mut self, ui: &mut Ui) {
        let rect = ui.max_rect();
        // Мягкая тень над нижней панелью.
        for i in 0..4 {
            let alpha = 12 - i * 3;
            ui.painter().rect_filled(
                Rect::from_min_size(
                    Pos2::new(rect.left(), rect.top() + i as f32),
                    Vec2::new(rect.width(), 1.0),
                ),
                CornerRadius::ZERO,
                Color32::from_black_alpha(alpha as u8),
            );
        }
        let items = [
            (Screen::Home, crate::i18n::t("Главная"), NavIcon::Home),
            (Screen::Telegram, "Telegram", NavIcon::Telegram),
            (Screen::Settings, crate::i18n::t("Настройки"), NavIcon::Settings),
            (Screen::Logs, crate::i18n::t("Логи"), NavIcon::Logs),
        ];
        let cell_w = rect.width() / items.len() as f32;
        let painter = ui.painter().clone();
        for (index, (screen, label, icon)) in items.iter().enumerate() {
            let item_rect = Rect::from_min_size(
                Pos2::new(rect.left() + index as f32 * cell_w, rect.top()),
                Vec2::new(cell_w, rect.height()),
            );
            let id = ui.make_persistent_id(("nav_item", index));
            let response = ui.interact(item_rect, id, Sense::click());
            if response.hovered() {
                ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
            }
            if response.clicked() {
                self.screen = *screen;
                self.log_level_menu_open = false;
            }
            let active = self.screen == *screen;
            let color = if active {
                theme::brand()
            } else {
                theme::text_secondary()
            };
            let icon_center = Pos2::new(item_rect.center().x, item_rect.top() + 27.0);
            if active {
                painter.rect_filled(
                    Rect::from_center_size(icon_center, Vec2::new(64.0, 32.0)),
                    CornerRadius::same(16),
                    theme::brand_container(),
                );
            }
            w::draw_nav_icon(&painter, *icon, icon_center, color, theme::card());
            let label_rect = Rect::from_min_size(
                Pos2::new(item_rect.left(), item_rect.top() + 48.0),
                Vec2::new(cell_w, 24.0),
            );
            w::text_in(
                ui,
                label_rect,
                label,
                theme::medium(12.0),
                color,
                HAlign::Center,
            );
        }
    }

    pub(crate) fn render_home(&mut self, ui: &mut Ui, status: &Status) {
        ScrollArea::vertical()
            .id_salt("home_scroll")
            .auto_shrink([false, false])
            .show(ui, |ui| {
                egui::Frame::new()
                    .inner_margin(Margin {
                        left: PAD_SIDE,
                        right: PAD_SIDE,
                        top: 20,
                        bottom: 28,
                    })
                    .show(ui, |ui| {
                        let width = ui.available_width();

                        // Заголовок и FAQ
                        let h1 = w::line_height(&theme::bold(30.0));
                        let h2 = w::line_height(&theme::regular(14.0));
                        let h3 = w::line_height(&theme::regular(13.0));
                        let header_h = h1 + 2.0 + h2 + 6.0 + h3;
                        let (header_rect, _) = ui.allocate_exact_size(
                            Vec2::new(width, header_h.max(40.0)),
                            Sense::hover(),
                        );
                        let title_rect =
                            Rect::from_min_size(header_rect.min, Vec2::new(width, h1));
                        w::text_in(
                            ui,
                            title_rect,
                            "ZapretDesyncDPI",
                            theme::bold(30.0),
                            theme::text_primary(),
                            HAlign::Left,
                        );
                        let subtitle_rect = Rect::from_min_size(
                            Pos2::new(header_rect.left(), title_rect.bottom() + 2.0),
                            Vec2::new(width, h2),
                        );
                        w::text_in(
                            ui,
                            subtitle_rect,
                            &crate::trf!("Обход DPI на {} · движок RustRoute", "DPI bypass on {} · RustRoute engine", "在 {} 上的 DPI 绕过 · RustRoute 引擎",
                                platform::platform_name()
                            ),
                            theme::regular(14.0),
                            theme::text_secondary(),
                            HAlign::Left,
                        );
                        let version_rect = Rect::from_min_size(
                            Pos2::new(header_rect.left(), subtitle_rect.bottom() + 6.0),
                            Vec2::new(width, h3),
                        );
                        w::text_in(
                            ui,
                            version_rect,
                            &crate::trf!("Версия {APP_VERSION}", "Version {APP_VERSION}", "版本 {APP_VERSION}"),
                            theme::regular(13.0),
                            theme::text_secondary(),
                            HAlign::Left,
                        );
                        let faq_w = inline_text_button_width(ui, "FAQ", 14.0);
                        let faq_rect = Rect::from_min_size(
                            Pos2::new(header_rect.right() - faq_w, header_rect.top() + 2.0),
                            Vec2::new(faq_w, 36.0),
                        );
                        if small_text_button(ui, faq_rect, "btn_faq", "FAQ", 14.0, true) {
                            self.modal = Modal::Faq;
                        }

                        // Баннер конфликта с другим обходом/VPNirth
                        if let Some(conflict) = self.conflict.clone() {
                            ui.add_space(10.0);
                            w::card_bordered(20, 16, theme::state_busy()).show(ui, |ui| {
                                w::section_label(ui, crate::i18n::t("СТОРОННИЙ VPN"));
                                ui.add_space(6.0);
                                w::paragraph(
                                    ui,
                                    &crate::trf!("Обнаружен другой обход DPI: {conflict}. Пока он работает, обход и Telegram-прокси могут не работать. Отключите его и попробуйте снова.", "Another DPI bypass was detected: {conflict}. While it is running, bypass and the Telegram proxy may not work. Disable it and try again.", "检测到另一个 DPI 绕过工具：{conflict}。在其运行期间，绕过和 Telegram 代理可能无法工作。请将其关闭后重试。"
                                    ),
                                    theme::regular(13.0),
                                    theme::text_secondary(),
                                );
                                ui.add_space(10.0);
                                if wrap_content_button(
                                    ui,
                                    "btn_conflict_refresh",
                                    crate::i18n::t("Проверить снова"),
                                    ButtonKind::Tonal,
                                    36.0,
                                    18,
                                    true,
                                )
                                .clicked()
                                {
                                    self.conflict = platform::detect_conflict();
                                    self.log(
                                        LogLevel::Info,
                                        "MainActivity",
                                        crate::i18n::t("Проверка конфликтов окружения обновлена"),
                                    );
                                }
                            });
                        }

                        // Большая круглая кнопка питания.
                        ui.add_space(26.0);
                        let (power_area, _) = ui.allocate_exact_size(
                            Vec2::new(width, 208.0),
                            Sense::hover(),
                        );
                        let center = power_area.center();
                        let circle_rect =
                            Rect::from_center_size(center, Vec2::new(208.0, 208.0));
                        let power_id = ui.make_persistent_id("power_button");
                        let power_response =
                            ui.interact(circle_rect, power_id, Sense::click());
                        if power_response.hovered() {
                            ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
                        }
                        if power_response.clicked() {
                            self.toggle_power();
                        }
                        let color = phase_color(status.phase);
                        let (grad_start, grad_end) = phase_gradient(status.phase);
                        for i in 0..5 {
                            let r = 104.0 + i as f32 * 1.5;
                            ui.painter().circle_filled(
                                center + Vec2::new(0.0, 4.0 + i as f32),
                                r,
                                Color32::from_black_alpha(6),
                            );
                        }
                        ui.painter().circle_filled(
                            center,
                            104.0,
                            theme::alpha(grad_start, 46),
                        );
                        w::draw_gradient_circle(
                            ui.painter(),
                            center,
                            96.0,
                            grad_start,
                            grad_end,
                        );
                        w::draw_power_icon(ui.painter(), center, 78.0, theme::WHITE);

                        ui.add_space(18.0);
                        let label_font = theme::bold(20.0);
                        let (label_rect, _) = ui.allocate_exact_size(
                            Vec2::new(width, w::line_height(&label_font)),
                            Sense::hover(),
                        );
                        w::text_in(
                            ui,
                            label_rect,
                            phase_label(status.phase),
                            label_font,
                            color,
                            HAlign::Center,
                        );
                        ui.add_space(4.0);
                        w::paragraph_centered(
                            ui,
                            &phase_hint(status.phase, status),
                            theme::regular(13.0),
                            theme::text_secondary(),
                        );

                        // Карточка «Состояние».
                        ui.add_space(26.0);
                        w::card_frame(20, 18).show(ui, |ui| {
                            w::section_label(ui, crate::i18n::t("СОСТОЯНИЕ"));
                            kv_row(ui, "VPN", phase_vpn_value(status.phase), 11.0);
                            let tun_value = if status.tun_name.is_empty() {
                                "—"
                            } else {
                                status.tun_name.as_str()
                            };
                            kv_row(ui, crate::i18n::t("TUN-интерфейс"), tun_value, 6.0);
                            let engine_value = if status.engine_label.is_empty() {
                                "—"
                            } else {
                                status.engine_label.as_str()
                            };
                            kv_row(ui, crate::i18n::t("Движок"), engine_value, 6.0);
                            let socks_value = if status.phase == Phase::Running {
                                format!("127.0.0.1:{}", status.port)
                            } else {
                                "—".to_string()
                            };
                            kv_row(ui, "SOCKS5", &socks_value, 6.0);
                            kv_row(ui, crate::i18n::t("Пресет"), &self.preset_display(), 6.0);

                            // Кнопки «Изменить» / «Сбросить» справа.
                            let btn_h = 36.0;
                            let (btn_row, _) = ui.allocate_exact_size(
                                Vec2::new(ui.available_width(), btn_h),
                                Sense::hover(),
                            );
                            let reset_text = crate::i18n::t("Сбросить");
                            let change_text = crate::i18n::t("Изменить");
                            let reset_w = inline_text_button_width(ui, reset_text, 14.0);
                            let change_w = inline_text_button_width(ui, change_text, 14.0);
                            let reset_rect = Rect::from_min_size(
                                Pos2::new(btn_row.right() - reset_w, btn_row.top()),
                                Vec2::new(reset_w, btn_h),
                            );
                            let change_rect = Rect::from_min_size(
                                Pos2::new(reset_rect.left() - change_w, btn_row.top()),
                                Vec2::new(change_w, btn_h),
                            );
                            if small_text_button(
                                ui,
                                change_rect,
                                "btn_preset_change",
                                change_text,
                                14.0,
                                true,
                            ) {
                                self.modal = Modal::PresetPicker;
                            }
                            if small_text_button(
                                ui,
                                reset_rect,
                                "btn_preset_reset",
                                reset_text,
                                14.0,
                                self.settings.preset_manual,
                            ) {
                                self.reset_preset();
                            }

                            kv_row(ui, crate::i18n::t("Ротаций"), "0", 6.0);
                            kv_row(ui, crate::i18n::t("В работе"), &format_uptime(status.started_at), 6.0);
                            kv_row(ui, crate::i18n::t("Трафик"), "—", 6.0);
                        });

                        // Карточка журнала (превью 6 строк).
                        ui.add_space(14.0);
                        w::card_frame(20, 16).show(ui, |ui| {
                            let head_h = 32.0;
                            let (head_rect, _) = ui.allocate_exact_size(
                                Vec2::new(ui.available_width(), head_h),
                                Sense::hover(),
                            );
                            let label_w = 120.0;
                            let label_rect = Rect::from_min_size(
                                head_rect.min,
                                Vec2::new(label_w, head_h),
                            );
                            w::text_in(
                                ui,
                                label_rect,
                                crate::i18n::t("ЖУРНАЛ"),
                                theme::medium(11.0),
                                theme::text_secondary(),
                                HAlign::Left,
                            );
                            let clear_w = inline_text_button_width(ui, crate::i18n::t("Очистить"), 12.0);
                            let export_w = inline_text_button_width(ui, crate::i18n::t("Скачать"), 12.0);
                            let clear_rect = Rect::from_min_size(
                                Pos2::new(head_rect.right() - clear_w, head_rect.top()),
                                Vec2::new(clear_w, head_h),
                            );
                            let export_rect = Rect::from_min_size(
                                Pos2::new(clear_rect.left() - export_w, head_rect.top()),
                                Vec2::new(export_w, head_h),
                            );
                            if small_text_button(
                                ui,
                                export_rect,
                                "btn_home_export_log",
                                crate::i18n::t("Скачать"),
                                12.0,
                                true,
                            ) {
                                self.export_logs();
                            }
                            if small_text_button(
                                ui,
                                clear_rect,
                                "btn_home_clear_log",
                                crate::i18n::t("Очистить"),
                                12.0,
                                true,
                            ) {
                                self.clear_logs_immediate();
                            }
                            ui.add_space(4.0);
                            let inner_width = (ui.available_width() - 20.0).max(40.0);
                            let visible: Vec<String> = status
                                .logs
                                .iter()
                                .rev()
                                .take(6)
                                .collect::<Vec<_>>()
                                .into_iter()
                                .rev()
                                .map(LogEntry::to_display_line)
                                .collect();
                            let text = if visible.is_empty() {
                                crate::i18n::t("Пока нет событий").to_string()
                            } else {
                                visible.join("\n")
                            };
                            let mut job = egui::text::LayoutJob::simple(
                                text,
                                theme::mono(11.0),
                                theme::log_text(),
                                inner_width,
                            );
                            job.wrap.max_rows = 6;
                            job.wrap.overflow_character = Some('…');
                            let galley = ui.fonts(|f| f.layout_job(job));
                            let panel_h = galley.size().y + 20.0;
                            let (panel_rect, _) = ui.allocate_exact_size(
                                Vec2::new(ui.available_width(), panel_h),
                                Sense::hover(),
                            );
                            ui.painter().rect_filled(
                                panel_rect,
                                CornerRadius::same(12),
                                theme::log_bg(),
                            );
                            let inner = panel_rect.shrink(10.0);
                            ui.painter().galley(
                                inner.min,
                                galley,
                                theme::log_text(),
                            );
                        });

                        footer(ui);
                    });
            });
    }

    fn render_personalization_card(&mut self, ui: &mut Ui) {
        let ctx = ui.ctx().clone();
        w::card_frame(18, 16).show(ui, |ui| {
            w::section_label(ui, crate::i18n::t("ПЕРСОНАЛИЗАЦИЯ"));
            ui.add_space(6.0);
            w::paragraph(
                ui,
                crate::i18n::t("Выберите тему оформления. Она сразу применится ко всем экранам."),
                theme::regular(13.0),
                theme::text_secondary(),
            );
            ui.add_space(8.0);
            let selected_id = match self.theme_pick_day {
                Some(true) => self.settings.theme_day.clone(),
                Some(false) => self.settings.theme_night.clone(),
                None => effective_theme_id(&self.settings),
            };
            let mut clicked: Option<String> = None;
            for th in theme::THEMES {
                let selected = th.id == selected_id;
                let w = ui.available_width();
                let text_w = (w - 94.0).max(72.0);
                let title_job = egui::text::LayoutJob::simple(
                    crate::i18n::t(th.title).to_owned(),
                    theme::bold(14.0),
                    theme::text_primary(),
                    text_w,
                );
                let title_galley = ui.fonts(|f| f.layout_job(title_job));
                let desc_job = egui::text::LayoutJob::simple(
                    crate::i18n::t(th.description).to_owned(),
                    theme::regular(11.0),
                    theme::text_secondary(),
                    text_w,
                );
                let desc_galley = ui.fonts(|f| f.layout_job(desc_job));
                let content_h = 8.0 + title_galley.size().y + 2.0 + desc_galley.size().y + 8.0;
                let row_h = content_h.max(58.0);
                let (rect, resp) =
                    ui.allocate_exact_size(Vec2::new(w, row_h), Sense::click());
                ui.painter().rect_filled(
                    rect,
                    CornerRadius::same(12),
                    if resp.hovered() {
                        theme::mix(theme::card(), theme::brand(), 0.06)
                    } else {
                        theme::card()
                    },
                );
                ui.painter().rect_stroke(
                    rect,
                    CornerRadius::same(12),
                    Stroke::new(
                        if selected { 2.0_f32 } else { 1.0_f32 },
                        if selected { theme::brand() } else { theme::outline() },
                    ),
                    StrokeKind::Inside,
                );
                let pal = theme::palette_for(th.id);
                let swatch = Rect::from_min_size(
                    Pos2::new(rect.left() + 10.0, rect.center().y - 18.0),
                    Vec2::splat(36.0),
                );
                ui.painter().rect_filled(swatch, CornerRadius::same(8), pal.surface);
                ui.painter().rect_stroke(
                    swatch,
                    CornerRadius::same(8),
                    Stroke::new(1.0_f32, pal.outline),
                    StrokeKind::Inside,
                );
                ui.painter().circle_filled(
                    Pos2::new(swatch.right() - 9.0, swatch.bottom() - 9.0),
                    6.0,
                    pal.brand,
                );
                let text_x = rect.left() + 56.0;
                let title_y = rect.top() + 8.0;
                let title_h = title_galley.size().y;
                ui.painter().galley(
                    Pos2::new(text_x, title_y),
                    title_galley,
                    theme::text_primary(),
                );
                ui.painter().galley(
                    Pos2::new(text_x, title_y + title_h + 2.0),
                    desc_galley,
                    theme::text_secondary(),
                );
                let cc = Pos2::new(rect.right() - 20.0, rect.center().y);
                ui.painter().circle_stroke(
                    cc,
                    9.0,
                    Stroke::new(
                        2.0_f32,
                        if selected { theme::brand() } else { theme::text_secondary() },
                    ),
                );
                if selected {
                    ui.painter().circle_filled(cc, 4.5, theme::brand());
                }
                if resp.hovered() {
                    ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
                }
                if resp.clicked() {
                    clicked = Some(th.id.to_string());
                }
                ui.add_space(6.0);
            }
            if let Some(id) = clicked {
                if let Some(day) = self.theme_pick_day {
                    if day {
                        self.settings.theme_day = id;
                    } else {
                        self.settings.theme_night = id;
                    }
                    self.theme_pick_day = None;
                    self.save_settings_silent();
                    self.apply_theme_now(&ctx);
                    self.toast(crate::i18n::t("Тема расписания сохранена"));
                } else {
                    self.switch_theme_to(&id, &ctx);
                    self.toast(crate::trf!("Тема: {}", "Theme: {}", "主题：{}", theme::theme_title(&id)));
                }
            }
            ui.add_space(8.0);
            let mut sched = self.settings.theme_schedule;
            if w::switch_row(ui, "sw_theme_schedule", crate::i18n::t("Авто день/ночь"), &mut sched) {
                self.settings.theme_schedule = sched;
                self.theme_pick_day = None;
                self.save_settings_silent();
                self.apply_theme_now(&ctx);
            }
            let day_t = theme::theme_title(&self.settings.theme_day);
            let night_t = theme::theme_title(&self.settings.theme_night);
            let hint = match self.theme_pick_day {
                Some(true) => crate::i18n::t("Нажмите на тему в списке выше — она станет дневной").to_string(),
                Some(false) => crate::i18n::t("Нажмите на тему в списке выше — она станет ночной").to_string(),
                None => crate::trf!("Днём: {day_t} · Ночью: {night_t}", "Day: {day_t} · Night: {night_t}", "日间：{day_t} · 夜间：{night_t}"),
            };
            w::paragraph(ui, &hint, theme::regular(12.0), theme::text_secondary());
            ui.add_space(6.0);
            let row_w = ui.available_width();
            let (row_rect, _) =
                ui.allocate_exact_size(Vec2::new(row_w, 40.0), Sense::hover());
            let half = (row_w - 8.0) * 0.5;
            let left_rect =
                Rect::from_min_size(row_rect.min, Vec2::new(half, row_rect.height()));
            let right_rect = Rect::from_min_size(
                Pos2::new(row_rect.left() + half + 8.0, row_rect.top()),
                Vec2::new(half, row_rect.height()),
            );
            let day_label = if self.theme_pick_day == Some(true) {
                crate::i18n::t("День: выберите тему…").to_string()
            } else {
                crate::trf!("День: {day_t}", "Day: {day_t}", "日间：{day_t}")
            };
            let night_label = if self.theme_pick_day == Some(false) {
                crate::i18n::t("Ночь: выберите тему…").to_string()
            } else {
                crate::trf!("Ночь: {night_t}", "Night: {night_t}", "夜间：{night_t}")
            };
            if w::button_in_rect(
                ui,
                left_rect,
                "btn_theme_day",
                &day_label,
                ButtonKind::Outlined,
                12.0,
                18,
                true,
                false,
            )
            .clicked()
            {
                self.theme_pick_day = if self.theme_pick_day == Some(true) {
                    None
                } else {
                    Some(true)
                };
            }
            if w::button_in_rect(
                ui,
                right_rect,
                "btn_theme_night",
                &night_label,
                ButtonKind::Outlined,
                12.0,
                18,
                true,
                false,
            )
            .clicked()
            {
                self.theme_pick_day = if self.theme_pick_day == Some(false) {
                    None
                } else {
                    Some(false)
                };
            }
        });
    }

    pub(crate) fn render_settings(&mut self, ui: &mut Ui) {
        ScrollArea::vertical()
            .id_salt("settings_scroll")
            .auto_shrink([false, false])
            .show(ui, |ui| {
                egui::Frame::new()
                    .inner_margin(Margin {
                        left: PAD_SIDE,
                        right: PAD_SIDE,
                        top: 20,
                        bottom: 24,
                    })
                    .show(ui, |ui| {
                        screen_title(ui, crate::i18n::t("Настройки"), Some(crate::i18n::t("Домены и сеть")), 13.0, 0.0);
                        ui.add_space(12.0);
                        let (search_rect, _) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 42.0), Sense::hover());
                        ui.painter().rect_filled(search_rect, CornerRadius::same(4), theme::card());
                        ui.put(search_rect.shrink2(Vec2::new(0.0, 2.0)), TextEdit::singleline(&mut self.settings_search)
                            .frame(false).hint_text(crate::i18n::t("Поиск по настройкам…")).font(theme::regular(13.0))
                            .text_color(theme::text_primary()).hint_text_font(theme::regular(13.0))
                            .margin(Margin::symmetric(10, 8)).desired_width(search_rect.width()));
                        let q = self.settings_search.trim().to_lowercase();
                        let show = |keywords: &str, q: &str| q.is_empty() || keywords.to_lowercase().contains(q);
                        let mut shown_any = false;

                        // Персонализация
                        ui.add_space(16.0);
                        if show(crate::i18n::t("персонализация тема темы день ночь amoled графит мята оформление"), &q) { shown_any = true; self.render_personalization_card(ui); }

                        // Домены
                        ui.add_space(14.0);
if show(crate::i18n::t("домены список whitelist blacklist"), &q) { shown_any = true;
                        w::card_frame(18, 16).show(ui, |ui| {
                            w::section_label(ui, crate::i18n::t("СПИСКИ ДОМЕНОВ"));
                            if w::text_row_button(ui, "btn_domains", crate::i18n::t("Домены"), 44.0, true).clicked() {
                                self.open_domains();
                            }
                            ui.add_space(4.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("Фильтрация по приложениям на Windows, macOS и Linux не используется: обход применяется только к доменам из белого списка. Выбор приложений есть в Android-версии."),
                                theme::regular(12.0),
                                theme::text_secondary(),
                            );
                        });
                        }

                        // Язык
                        ui.add_space(14.0);
if show(crate::i18n::t("язык language русский english"), &q) { shown_any = true;
                        w::card_frame(18, 16).show(ui, |ui| {
                            w::section_label(ui, crate::i18n::t("ЯЗЫК"));
                            ui.add_space(6.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("По умолчанию — язык системы. Можно выбрать принудительно."),
                                theme::regular(13.0),
                                theme::text_secondary(),
                            );
                            ui.add_space(8.0);
                            let mut selected = Some(self.lang_draft.clone());
                            let choices = [
                                ("system", crate::i18n::t("Как в системе")),
                                ("ru", crate::i18n::t("Русский")),
                                ("en", "English"),
                                ("zh", "中文"),
                            ];
                            for (key, label) in choices {
                                w::radio_row(ui, ("lang", key), label, &mut selected, key);
                            }
                            self.lang_draft = selected.unwrap_or_else(|| "system".to_string());
                            ui.add_space(10.0);
                            if wrap_content_button(
                                ui,
                                "btn_lang_save",
                                crate::i18n::t("Сохранить язык"),
                                ButtonKind::Tonal,
                                36.0,
                                18,
                                true,
                            )
                            .clicked()
                            {
                                self.settings.language = self.lang_draft.clone();
                                crate::i18n::set_language(&self.settings.language);
                                self.save_settings_silent();
                                self.log(LogLevel::Info, "Settings", crate::i18n::t("Язык сохранён"));
                                self.toast(crate::i18n::t("Язык сохранён"));
                                ui.ctx().request_repaint();
                            }
                        });
                        }

                        // Сеть
                        ui.add_space(14.0);
if show(crate::i18n::t("сеть vpn tun прокси hev warp cloudflare фолбэк экспериментальный"), &q) { shown_any = true;
                        w::card_frame(18, 16).show(ui, |ui| {
                            w::section_label(ui, crate::i18n::t("СЕТЬ"));
                            ui.add_space(12.0);
                            let mut tun = self.settings.tun_enabled;
                            if w::switch_row(
                                ui,
                                "sw_tun_mode",
                                crate::i18n::t("VPN-режим (TUN через hev-socks5-tunnel)"),
                                &mut tun,
                            ) {
                                self.settings.tun_enabled = tun;
                                self.save_settings_silent();
                                self.log(
                                    LogLevel::Info,
                                    "Settings",
                                    crate::trf!("VPN-режим (TUN): {}", "VPN mode (TUN): {}", "VPN 模式（TUN）：{}",
                                        if tun { crate::i18n::t("включён") } else { crate::i18n::t("выключен") }
                                    ),
                                );
                                self.toast(if tun {
                                    crate::i18n::t("VPN-режим включён. Для TUN нужны права администратора.")
                                } else {
                                    crate::i18n::t("VPN-режим выключен: доступен SOCKS5-прокси 127.0.0.1:1080")
                                });
                            }
                            ui.add_space(4.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("Весь трафик системы через hev-socks5-tunnel. На Windows требуются права администратора, на macOS и Linux — запуск через sudo. Если выключено — поднимается только локальный SOCKS5-прокси на 127.0.0.1."),
                                theme::regular(13.0),
                                theme::text_secondary(),
                            );
                            ui.add_space(14.0);
                            w::section_label(ui, crate::i18n::t("WARP-ФОЛБЭК"));
                            ui.add_space(8.0);
                            let mut warp_on = self.settings.warp_enabled;
                            if w::switch_row(
                                ui,
                                "sw_warp",
                                crate::i18n::t("Экспериментальный WARP-фолбэк (Cloudflare)"),
                                &mut warp_on,
                            ) && !self.warp_registering
                            {
                                self.toggle_warp();
                            }
                            ui.add_space(4.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("Экспериментальная функция, по умолчанию выключена. Если сайт не открывается напрямую и обычный обход DPI не помог, подключение к нему пойдёт через Cloudflare WARP (MASQUE/HTTP/3). Ключи создаются на устройстве, регистрация выполняется напрямую в Cloudflare — без сторонних генераторов и посредников. Работает только для TCP-подключений; при блокировке QUIC/UDP в сети функция может не работать. Приватный ключ не попадает в резервную копию."),
                                theme::regular(12.0),
                                theme::text_secondary(),
                            );
                            ui.add_space(6.0);
                            let warp_status = if self.warp_registering {
                                crate::i18n::t("Регистрируем устройство в Cloudflare…").to_string()
                            } else if !self.settings.warp_enabled {
                                crate::i18n::t("Выключено").to_string()
                            } else if !crate::warp::has_config(&self.settings) {
                                crate::i18n::t("Включено, но регистрация не завершена — выключите и включите снова").to_string()
                            } else {
                                crate::trf!("Включено • ключи созданы на устройстве ({})", "Enabled • keys generated on device ({})", "已启用 • 密钥已在设备上生成（{}）",
                                    self.settings.warp_endpoint.trim()
                                )
                            };
                            w::paragraph(
                                ui,
                                &warp_status,
                                theme::regular(12.0),
                                if self.settings.warp_enabled {
                                    theme::active_text()
                                } else {
                                    theme::text_secondary()
                                },
                            );
                            ui.add_space(8.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("Домены для ручной проверки WARP: трафик к ним идёт строго через WARP. Нажмите кнопку, чтобы открыть список и добавить домены по одному на строку."),
                                theme::regular(11.0),
                                theme::text_secondary(),
                            );
                            ui.add_space(6.0);
                            let warp_domain_count = config::normalize_domains(
                                &self.settings.warp_force_domains,
                            )
                            .len();
                            if wrap_content_button(
                                ui,
                                "btn_warp_domains",
                                &crate::trf!("Домены для WARP ({warp_domain_count})", "WARP domains ({warp_domain_count})", "WARP 域名（{warp_domain_count}）"),
                                ButtonKind::Tonal,
                                36.0,
                                18,
                                true,
                            )
                            .clicked()
                            {
                                self.open_warp_domains();
                            }
                        });
                        }

                        // Автозапуск
                        ui.add_space(14.0);
if show(crate::i18n::t("автозапуск загрузка autostart"), &q) { shown_any = true;
                        w::card_frame(18, 16).show(ui, |ui| {
                            w::section_label(ui, crate::i18n::t("АВТОЗАПУСК"));
                            ui.add_space(6.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("Что включать при входе в систему. По умолчанию ничего — включите только то, что нужно вам."),
                                theme::regular(13.0),
                                theme::text_secondary(),
                            );
                            ui.add_space(12.0);
                            let mut vpn = self.settings.autostart_vpn;
                            if w::switch_row(
                                ui,
                                "sw_autostart_vpn",
                                crate::i18n::t("Обход (VPN) при загрузке"),
                                &mut vpn,
                            ) {
                                self.settings.autostart_vpn = vpn;
                                self.apply_autostart_settings();
                                self.log(
                                    LogLevel::Info,
                                    "Settings",
                                    crate::trf!("Автозапуск VPN: {}", "VPN autostart: {}", "VPN 自动启动：{}",
                                        if vpn { crate::i18n::t("включён") } else { crate::i18n::t("выключен") }
                                    ),
                                );
                            }
                            ui.add_space(6.0);
                            let mut proxy = self.settings.autostart_proxy;
                            if w::switch_row(
                                ui,
                                "sw_autostart_proxy",
                                crate::i18n::t("Telegram-прокси при загрузке"),
                                &mut proxy,
                            ) {
                                self.settings.autostart_proxy = proxy;
                                self.apply_autostart_settings();
                                self.log(
                                    LogLevel::Info,
                                    "Settings",
                                    crate::trf!("Автозапуск прокси: {}", "Proxy autostart: {}", "代理自动启动：{}",
                                        if proxy { crate::i18n::t("включён") } else { crate::i18n::t("выключен") }
                                    ),
                                );
                            }
                        });
                        }

                        // Лимит журнала
                        ui.add_space(14.0);
if show(crate::i18n::t("журнал лимит записи лог log"), &q) { shown_any = true;
                        w::card_frame(18, 16).show(ui, |ui| {
                            w::section_label(ui, crate::i18n::t("ЖУРНАЛ"));
                            ui.add_space(6.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("Сколько последних записей хранить."),
                                theme::regular(13.0),
                                theme::text_secondary(),
                            );
                            ui.add_space(10.0);
                            let limits = [200usize, 500, 1000, 2000];
                            let row_w = ui.available_width();
                            let gap = 6.0;
                            let bw = (row_w - gap * 3.0) / 4.0;
                            let (row_rect, _) = ui.allocate_exact_size(
                                Vec2::new(row_w, 36.0),
                                Sense::hover(),
                            );
                            for (i, limit) in limits.iter().enumerate() {
                                let rect = Rect::from_min_size(
                                    Pos2::new(row_rect.left() + (bw + gap) * i as f32, row_rect.top()),
                                    Vec2::new(bw, row_rect.height()),
                                );
                                let active = self.settings.log_limit == *limit;
                                let kind = if active { ButtonKind::Filled } else { ButtonKind::Outlined };
                                if w::button_in_rect(
                                    ui,
                                    rect,
                                    ("log_limit", *limit),
                                    &limit.to_string(),
                                    kind,
                                    12.0,
                                    18,
                                    true,
                                    false,
                                )
                                .clicked()
                                {
                                    self.settings.log_limit = *limit;
                                    self.worker.set_log_limit(*limit);
                                    self.save_settings_silent();
                                    self.log(LogLevel::Info, "Settings", crate::trf!("Лимит журнала: {limit}", "Log limit: {limit}", "日志上限：{limit}"));
                                }
                            }
                        });
                        }

                        // Резервная копия
                        ui.add_space(14.0);
if show(crate::i18n::t("резервная копия backup экспорт импорт"), &q) { shown_any = true;
                        w::card_frame(18, 16).show(ui, |ui| {
                            w::section_label(ui, crate::i18n::t("РЕЗЕРВНАЯ КОПИЯ"));
                            ui.add_space(6.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("Пресет, свои домены и настройки Telegram — в один файл. Пригодится при переходе на другое устройство."),
                                theme::regular(13.0),
                                theme::text_secondary(),
                            );
                            ui.add_space(10.0);
                            let row_w = ui.available_width();
                            let (row_rect, _) = ui.allocate_exact_size(
                                Vec2::new(row_w, 40.0),
                                Sense::hover(),
                            );
                            let gap = 8.0;
                            let half = (row_w - gap) * 0.5;
                            let left_rect = Rect::from_min_size(
                                row_rect.min,
                                Vec2::new(half, row_rect.height()),
                            );
                            let right_rect = Rect::from_min_size(
                                Pos2::new(left_rect.right() + gap, row_rect.top()),
                                Vec2::new(half, row_rect.height()),
                            );
                            if w::button_in_rect(
                                ui,
                                left_rect,
                                "btn_backup_export",
                                crate::i18n::t("Сохранить в файл"),
                                ButtonKind::Tonal,
                                13.0,
                                20,
                                true,
                                false,
                            )
                            .clicked()
                            {
                                self.export_backup();
                            }
                            if w::button_in_rect(
                                ui,
                                right_rect,
                                "btn_backup_import",
                                crate::i18n::t("Загрузить из файла"),
                                ButtonKind::Outlined,
                                13.0,
                                20,
                                true,
                                false,
                            )
                            .clicked()
                            {
                                self.pick_backup_import();
                            }
                        });
                        }

                        if !q.is_empty() && !shown_any { w::paragraph(ui, crate::i18n::t("Ничего не найдено"), theme::regular(14.0), theme::text_secondary()); }
                        footer(ui);
                    });
            });
    }

    pub(crate) fn render_telegram(&mut self, ui: &mut Ui) {
        ScrollArea::vertical()
            .id_salt("telegram_scroll")
            .auto_shrink([false, false])
            .show(ui, |ui| {
                egui::Frame::new()
                    .inner_margin(Margin {
                        left: PAD_SIDE,
                        right: PAD_SIDE,
                        top: 20,
                        bottom: 24,
                    })
                    .show(ui, |ui| {
                        screen_title(
                            ui,
                            crate::i18n::t("Telegram WS-прокси"),
                            Some(crate::i18n::t("Локальный MTProto → WebSocket. Применяется к Telegram на этом устройстве.")),
                            13.0,
                            2.0,
                        );

                        // Состояние прокси
                        ui.add_space(16.0);
                        w::card_frame(18, 16).show(ui, |ui| {
                            w::section_label(ui, crate::i18n::t("СОСТОЯНИЕ"));
                            ui.add_space(6.0);
                            let (status_text, status_color) = match self.telegram.phase {
                                TelegramPhase::Stopped => {
                                    (crate::i18n::t("Остановлен").to_string(), theme::text_secondary())
                                }
                                TelegramPhase::Starting => {
                                    (crate::i18n::t("Запускается…").to_string(), theme::state_busy())
                                }
                                TelegramPhase::Running => (
                                    crate::trf!("Работает на 127.0.0.1:{}", "Running on 127.0.0.1:{}", "运行于 127.0.0.1：{}", self.telegram.port),
                                    theme::active_text(),
                                ),
                                TelegramPhase::Error => (
                                    crate::trf!("Ошибка: {}", "Error: {}", "错误：{}",
                                        self.telegram.error.as_deref().unwrap_or("unknown")
                                    ),
                                    theme::state_off(),
                                ),
                            };
                            w::paragraph(
                                ui,
                                &status_text,
                                theme::bold(14.0),
                                status_color,
                            );
                            if matches!(
                                self.telegram.phase,
                                TelegramPhase::Running | TelegramPhase::Starting
                            ) && !self.telegram.secret.is_empty()
                            {
                                ui.add_space(4.0);
                                w::paragraph(
                                    ui,
                                    &crate::trf!("Секрет: {}", "Secret: {}", "密钥：{}", self.telegram.secret),
                                    theme::mono(11.0),
                                    theme::text_secondary(),
                                );
                            }
                            if let Some(event) = &self.telegram.last_event {
                                ui.add_space(4.0);
                                w::paragraph(
                                    ui,
                                    event,
                                    theme::regular(12.0),
                                    theme::text_secondary(),
                                );
                            }
                            ui.add_space(8.0);
                            let mut cf = self.settings.tg_cf_enabled;
                            if w::switch_row(
                                ui,
                                "sw_tg_cf",
                                "Cloudflare fallback",
                                &mut cf,
                            ) {
                                self.settings.tg_cf_enabled = cf;
                                self.save_settings_silent();
                                self.log(
                                    LogLevel::Info,
                                    "Telegram",
                                    format!(
                                        "Cloudflare fallback: {}",
                                        if cf { crate::i18n::t("включён") } else { crate::i18n::t("выключен") }
                                    ),
                                );
                                self.toast(crate::i18n::t("Перезапустите прокси, чтобы применить"));
                            }
                            ui.add_space(4.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("Если пинг высокий, выключите fallback и перезапустите прокси. Если Telegram перестанет подключаться — включите обратно."),
                                theme::regular(11.0),
                                theme::text_secondary(),
                            );
                            ui.add_space(12.0);
                            let active = matches!(
                                self.telegram.phase,
                                TelegramPhase::Running | TelegramPhase::Starting
                            );
                            let btn_text = if active { crate::i18n::t("Остановить") } else { crate::i18n::t("Запустить") };
                            if w::filled_button(
                                ui,
                                "btn_tg_start_stop",
                                btn_text,
                                40.0,
                                14,
                                true,
                            )
                            .clicked()
                            {
                                self.telegram_toggle();
                            }
                            let ready = self.telegram.phase == TelegramPhase::Running;
                            let row_w = ui.available_width();
                            let (row_rect, _) = ui.allocate_exact_size(
                                Vec2::new(row_w, 40.0),
                                Sense::hover(),
                            );
                            let half = row_w * 0.5;
                            let left_rect = Rect::from_min_size(
                                row_rect.min,
                                Vec2::new(half, row_rect.height()),
                            );
                            let right_rect = Rect::from_min_size(
                                Pos2::new(row_rect.left() + half, row_rect.top()),
                                Vec2::new(half, row_rect.height()),
                            );
                            if w::button_in_rect(
                                ui,
                                left_rect,
                                "btn_tg_apply",
                                crate::i18n::t("Применить в Telegram"),
                                ButtonKind::Text,
                                12.0,
                                18,
                                ready,
                                false,
                            )
                            .clicked()
                            {
                                if !self.telegram_apply_link() {
                                    if let Some(link) = self.telegram_link() {
                                        ui.ctx().copy_text(link);
                                        self.toast(crate::i18n::t("Ссылка скопирована"));
                                    }
                                }
                            }
                            if w::button_in_rect(
                                ui,
                                right_rect,
                                "btn_tg_copy",
                                crate::i18n::t("Копировать ссылку"),
                                ButtonKind::Text,
                                12.0,
                                18,
                                ready,
                                false,
                            )
                            .clicked()
                            {
                                if let Some(link) = self.telegram_link() {
                                    ui.ctx().copy_text(link);
                                    self.toast(crate::i18n::t("Ссылка скопирована"));
                                    self.log(
                                        LogLevel::Info,
                                        "Telegram",
                                        crate::i18n::t("Ссылка на прокси скопирована"),
                                    );
                                } else {
                                    self.toast(crate::i18n::t("Сначала запустите WS-прокси"));
                                }
                            }
                            ui.add_space(8.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("Нажмите «Применить в Telegram» и подтвердите прокси. Если Telegram не открылся — скопируйте ссылку и добавьте вручную: Настройки → Данные и память → Прокси."),
                                theme::regular(12.0),
                                theme::text_secondary(),
                            );
                        });

                        // Канал
                        ui.add_space(12.0);
                        w::card_frame(18, 16).show(ui, |ui| {
                            w::section_label(ui, crate::i18n::t("КАНАЛ"));
                            ui.add_space(6.0);
                            let channel_text = match &self.telegram.channel {
                                None => crate::i18n::t("Сейчас: канал не выбран").to_string(),
                                Some(ch) => crate::trf!("Сейчас: {ch}", "Current: {ch}", "当前：{ch}"),
                            };
                            w::paragraph(
                                ui,
                                &channel_text,
                                theme::bold(14.0),
                                theme::text_primary(),
                            );
                            ui.add_space(8.0);
                            w::paragraph(
                                ui,
                                crate::i18n::t("Cloudflare fallback работает через HTTPS (TLS 443) с HTTP/2 для медиа. Если TLS недоступен, клиент сам пробует HTTP 80. Ручной выбор канала не нужен."),
                                theme::regular(11.0),
                                theme::text_secondary(),
                            );
                        });

                        footer(ui);
                    });
            });
    }

    pub(crate) fn render_logs(&mut self, ui: &mut Ui, status: &Status) {
        egui::Frame::new()
            .inner_margin(Margin {
                left: 14,
                right: 14,
                top: 12,
                bottom: 12,
            })
            .show(ui, |ui| {
                ui.set_width(ui.available_width());
                let full_w = ui.available_width();

                // Карточка диагностики (живая сводка)
                let net_ok = self.net.online && self.net.dns_ok;
                let status_color = if net_ok { theme::active_text() } else { theme::state_busy() };
                let diag_title = if net_ok { crate::i18n::t("Всё работает") } else { crate::i18n::t("Есть замечания") };
                let now_time = Local::now().format("%H:%M").to_string();
                let tg_label = match self.telegram.phase {
                    TelegramPhase::Running => crate::i18n::t("работает"),
                    TelegramPhase::Starting => crate::i18n::t("запускается"),
                    TelegramPhase::Error => crate::i18n::t("ошибка"),
                    TelegramPhase::Stopped => crate::i18n::t("остановлен"),
                };
                let mut want_strategy = false;
                let mut want_copy = false;
                let mut want_details = false;
                w::card_frame(18, 12).show(ui, |ui| {
                    ui.horizontal(|ui| {
                        let (dot, _) = ui.allocate_exact_size(Vec2::splat(10.0), Sense::hover());
                        ui.painter().circle_filled(dot.center(), 5.0, status_color);
                        ui.label(
                            egui::RichText::new(crate::i18n::t("Проверка и диагностика"))
                                .font(theme::bold(14.0))
                                .color(theme::text_primary()),
                        );
                    });
                    ui.label(
                        egui::RichText::new(crate::trf!("{diag_title} · обновлено в {now_time}", "{diag_title} · updated at {now_time}", "{diag_title} · 更新于 {now_time}"))
                            .font(theme::regular(12.0))
                            .color(status_color),
                    );
                    ui.label(
                        egui::RichText::new(crate::trf!("Сеть: {} · DNS: {} · VPN: {} · Telegram: {tg_label}", "Network: {} · DNS: {} · VPN: {} · Telegram: {tg_label}", "网络：{} · DNS：{} · VPN：{} · Telegram：{tg_label}",
                            if self.net.online { crate::i18n::t("интернет есть") } else { crate::i18n::t("интернета нет") },
                            if self.net.dns_ok { "OK" } else { crate::i18n::t("проблема") },
                            phase_label(status.phase)
                        ))
                        .font(theme::regular(12.0))
                        .color(theme::text_primary()),
                    );
                    ui.add_space(6.0);
                    ui.horizontal(|ui| {
                        let strat_text = if self.strategy_running {
                            crate::i18n::t("Проверяю…")
                        } else {
                            crate::i18n::t("Проверить стратегию")
                        };
                        let enabled = status.phase == Phase::Running
                            && !self.strategy_running
                            && self.strategy_rx.is_none();
                        if ui
                            .add_enabled(enabled, egui::Button::new(strat_text))
                            .clicked()
                        {
                            want_strategy = true;
                        }
                        if ui.button(crate::i18n::t("Копировать")).clicked() {
                            want_copy = true;
                        }
                        if ui.button(crate::i18n::t("Подробнее")).clicked() {
                            want_details = true;
                        }
                    });
                });
                if want_strategy {
                    self.start_strategy_check(status);
                } else if want_copy {
                    let text = diagnostics_text(self, status);
                    ui.ctx().copy_text(text);
                    self.toast(crate::i18n::t("Отчёт скопирован"));
                } else if want_details {
                    let text = diagnostics_text(self, status);
                    self.modal = Modal::TextReport {
                        title: crate::i18n::t("Проверка и диагностика").to_string(),
                        text,
                    };
                }
                ui.add_space(8.0);

                let query = self.log_search.trim().to_lowercase();
                let filtered: Vec<&LogEntry> = status
                    .logs
                    .iter()
                    .filter(|entry| {
                        self.log_filter.is_none_or(|level| entry.level == level)
                            && self
                                .log_tag_filter
                                .as_ref()
                                .is_none_or(|tag| &entry.tag == tag)
                            && (query.is_empty()
                                || entry.tag.to_lowercase().contains(&query)
                                || entry.message.to_lowercase().contains(&query))
                    })
                    .collect();
                let count_text =
                    crate::trf!("Записей: {} из {}", "Entries: {} of {}", "条目：{} / {}", filtered.len(), status.logs.len());

                // Заголовок с кнопкой «Назад».
                let header_h = 48.0;
                let (header_rect, _) = ui.allocate_exact_size(
                    Vec2::new(full_w, header_h),
                    Sense::hover(),
                );
                let back_rect = Rect::from_min_size(
                    header_rect.min,
                    Vec2::new(44.0, header_rect.height()),
                );
                let back_resp = ui.interact(
                    back_rect,
                    ui.make_persistent_id("logs_back"),
                    Sense::click(),
                );
                if back_resp.hovered() {
                    ui.painter().rect_filled(
                        back_rect.shrink2(Vec2::new(2.0, 4.0)),
                        CornerRadius::same(18),
                        theme::alpha(theme::brand(), 18),
                    );
                    ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
                }
                if back_resp.clicked() {
                    self.screen = Screen::Home;
                }
                w::draw_back_icon(
                    ui.painter(),
                    back_rect.center(),
                    theme::brand(),
                );
                let count_w = w::text_width(ui, &count_text, theme::regular(12.0)) + 4.0;
                let count_rect = Rect::from_min_size(
                    Pos2::new(header_rect.right() - count_w, header_rect.top()),
                    Vec2::new(count_w, header_h),
                );
                w::text_in(
                    ui,
                    count_rect,
                    &count_text,
                    theme::regular(12.0),
                    theme::text_secondary(),
                    HAlign::Right,
                );
                let title_rect = Rect::from_min_size(
                    Pos2::new(back_rect.right(), header_rect.top()),
                    Vec2::new((count_rect.left() - back_rect.right()).max(0.0), header_h),
                );
                w::text_in(
                    ui,
                    title_rect,
                    crate::i18n::t("Журнал"),
                    theme::bold(22.0),
                    theme::text_primary(),
                    HAlign::Left,
                );

                // Поиск и выбор уровня.
                let search_h = 44.0;
                let spinner_w = 112.0;
                let gap = 8.0;
                let search_w = (full_w - spinner_w - gap).max(80.0);
                let (search_rect, _) = ui.allocate_exact_size(
                    Vec2::new(full_w, search_h),
                    Sense::hover(),
                );
                let search_field_rect = Rect::from_min_size(
                    search_rect.min,
                    Vec2::new(search_w, search_h),
                );
                let spinner_rect = Rect::from_min_size(
                    Pos2::new(search_rect.right() - spinner_w, search_rect.top()),
                    Vec2::new(spinner_w, search_h),
                );
                ui.painter().rect_filled(
                    search_field_rect,
                    CornerRadius::same(4),
                    theme::card(),
                );
                ui.put(
                    search_field_rect.shrink2(Vec2::new(0.0, 2.0)),
                    TextEdit::singleline(&mut self.log_search)
                        .frame(false)
                        .hint_text(crate::i18n::t("Поиск по журналу…"))
                        .font(theme::regular(13.0))
                        .text_color(theme::text_primary())
                        .hint_text_font(theme::regular(13.0))
                        .margin(Margin::symmetric(8, 8))
                        .desired_width(search_w),
                );
                ui.painter().rect_filled(
                    spinner_rect,
                    CornerRadius::same(4),
                    theme::card(),
                );
                let level_label = match self.log_filter {
                    None => crate::i18n::t("Все уровни"),
                    Some(level) => level.filter_label(),
                };
                let spinner_resp = ui.interact(
                    spinner_rect,
                    ui.make_persistent_id("log_level_spinner"),
                    Sense::click(),
                );
                if spinner_resp.hovered() {
                    ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
                }
                if spinner_resp.clicked() {
                    self.log_level_menu_open = !self.log_level_menu_open;
                }
                let spinner_text_rect = spinner_rect.shrink2(Vec2::new(8.0, 0.0));
                w::text_in(
                    ui,
                    spinner_text_rect,
                    level_label,
                    theme::regular(13.0),
                    theme::text_primary(),
                    HAlign::Left,
                );
                let arrow_center = Pos2::new(
                    spinner_rect.right() - 16.0,
                    spinner_rect.center().y + 0.5,
                );
                ui.painter().add(egui::Shape::convex_polygon(
                    vec![
                        Pos2::new(arrow_center.x - 4.5, arrow_center.y - 2.5),
                        Pos2::new(arrow_center.x + 4.5, arrow_center.y - 2.5),
                        Pos2::new(arrow_center.x, arrow_center.y + 2.8),
                    ],
                    theme::text_secondary(),
                    Stroke::NONE,
                ));
                if self.log_level_menu_open {
                    let ctx = ui.ctx().clone();
                    let popup_pos = Pos2::new(spinner_rect.left(), spinner_rect.bottom() + 2.0);
                    egui::Area::new(Id::new("log_level_popup"))
                        .order(egui::Order::Foreground)
                        .fixed_pos(popup_pos)
                        .show(&ctx, |ui| {
                            egui::Frame::new()
                                .fill(theme::card())
                                .corner_radius(CornerRadius::same(6))
                                .stroke(Stroke::new(1.0_f32, theme::outline()))
                                .inner_margin(Margin::same(4))
                                .show(ui, |ui| {
                                    ui.set_width(spinner_w - 8.0);
                                    let options: [(&str, Option<LogLevel>); 5] = [
                                        (crate::i18n::t("Все уровни"), None),
                                        ("DEBUG", Some(LogLevel::Debug)),
                                        ("INFO", Some(LogLevel::Info)),
                                        ("WARN", Some(LogLevel::Warn)),
                                        ("ERROR", Some(LogLevel::Error)),
                                    ];
                                    for (label, value) in options {
                                        let (rect, resp) = ui.allocate_exact_size(
                                            Vec2::new(spinner_w - 8.0, 32.0),
                                            Sense::click(),
                                        );
                                        if resp.hovered() {
                                            ui.painter().rect_filled(
                                                rect,
                                                CornerRadius::same(4),
                                                theme::alpha(theme::brand(), 18),
                                            );
                                            ui.ctx()
                                                .set_cursor_icon(egui::CursorIcon::PointingHand);
                                        }
                                        let selected = self.log_filter == value;
                                        w::text_in(
                                            ui,
                                            rect.shrink2(Vec2::new(8.0, 0.0)),
                                            label,
                                            if selected {
                                                theme::medium(13.0)
                                            } else {
                                                theme::regular(13.0)
                                            },
                                            if selected {
                                                theme::brand()
                                            } else {
                                                theme::text_primary()
                                            },
                                            HAlign::Left,
                                        );
                                        if resp.clicked() {
                                            self.log_filter = value;
                                            self.log_level_menu_open = false;
                                        }
                                    }
                                });
                        });
                }

                // Фильтр по тегам
                let mut tags: Vec<String> = status
                    .logs
                    .iter()
                    .map(|e| e.tag.clone())
                    .collect();
                tags.sort();
                tags.dedup();
                if let Some(selected) = &self.log_tag_filter {
                    if !tags.contains(selected) {
                        self.log_tag_filter = None;
                    }
                }
                ui.add_space(4.0);
                ScrollArea::horizontal()
                    .id_salt("log_tags_scroll")
                    .max_height(30.0)
                    .show(ui, |ui| {
                        ui.horizontal(|ui| {
                            if ui
                                .selectable_label(self.log_tag_filter.is_none(), crate::i18n::t("Все теги"))
                                .clicked()
                            {
                                self.log_tag_filter = None;
                            }
                            for tag in &tags {
                                let selected = self.log_tag_filter.as_deref() == Some(tag.as_str());
                                if ui.selectable_label(selected, tag).clicked() {
                                    self.log_tag_filter = Some(tag.clone());
                                }
                            }
                        });
                    });

                ui.add_space(6.0);
                let list_h = (ui.available_height() - 46.0).max(120.0);
                let (outer_rect, _) = ui.allocate_exact_size(
                    Vec2::new(full_w, list_h),
                    Sense::hover(),
                );
                ui.painter().rect_filled(
                    outer_rect,
                    CornerRadius::same(0),
                    theme::log_bg(),
                );
                let inner_rect = outer_rect.shrink(8.0);
                ui.scope_builder(
                    egui::UiBuilder::new().max_rect(inner_rect),
                    |ui| {
                        ScrollArea::vertical()
                            .id_salt("logs_full_scroll")
                            .auto_shrink([false, false])
                            .stick_to_bottom(true)
                            .show(ui, |ui| {
                                ui.set_width(inner_rect.width());
                                if filtered.is_empty() {
                                    ui.add_space(4.0);
                                    ui.label(
                                        egui::RichText::new(crate::i18n::t("Нет записей по фильтру"))
                                            .font(theme::regular(12.0))
                                            .color(theme::text_secondary()),
                                    );
                                }
                                for entry in &filtered {
                                    ui.add_space(2.0);
                                    ui.add(
                                        egui::Label::new(highlighted_log_job(
                                            &entry.to_display_line(),
                                            &self.log_search,
                                        ))
                                        .wrap(),
                                    );
                                    ui.add_space(2.0);
                                }
                            });
                    },
                );

                ui.add_space(6.0);
                let btn_row_h = 40.0;
                let (btn_row, _) = ui.allocate_exact_size(
                    Vec2::new(full_w, btn_row_h),
                    Sense::hover(),
                );
                let third = full_w / 3.0;
                let copy_rect = Rect::from_min_size(
                    btn_row.min,
                    Vec2::new(third, btn_row_h),
                );
                let clear_rect = Rect::from_min_size(
                    Pos2::new(btn_row.left() + third, btn_row.top()),
                    Vec2::new(third, btn_row_h),
                );
                let download_rect = Rect::from_min_size(
                    Pos2::new(btn_row.left() + third * 2.0, btn_row.top()),
                    Vec2::new(third, btn_row_h),
                );
                if w::button_in_rect(
                    ui,
                    copy_rect,
                    "btn_logs_copy",
                    crate::i18n::t("Копировать"),
                    ButtonKind::Text,
                    12.0,
                    18,
                    true,
                    false,
                )
                .clicked()
                {
                    if filtered.is_empty() {
                        self.toast(crate::i18n::t("Нет записей по фильтру"));
                    } else {
                        let text = filtered
                            .iter()
                            .map(|e| e.to_display_line())
                            .collect::<Vec<_>>()
                            .join("\n");
                        ui.ctx().copy_text(text);
                        self.toast(crate::i18n::t("Журнал скопирован"));
                    }
                }
                if w::button_in_rect(
                    ui,
                    clear_rect,
                    "btn_logs_clear",
                    crate::i18n::t("Очистить"),
                    ButtonKind::Text,
                    12.0,
                    18,
                    true,
                    false,
                )
                .clicked()
                {
                    self.modal = Modal::ClearLogConfirm;
                }
                if w::button_in_rect(
                    ui,
                    download_rect,
                    "btn_logs_download",
                    crate::i18n::t("Скачать"),
                    ButtonKind::Text,
                    12.0,
                    18,
                    true,
                    false,
                )
                .clicked()
                {
                    self.export_logs();
                }
            });
    }

    pub(crate) fn render_domains(&mut self, ui: &mut Ui) {
        egui::Frame::new()
            .inner_margin(Margin {
                left: 18,
                right: 18,
                top: 12,
                bottom: 16,
            })
            .show(ui, |ui| {
                ui.set_width(ui.available_width());
                let width = ui.available_width();

                // Шапка
                let title_h = w::line_height(&theme::bold(22.0));
                let sub_font = theme::regular(12.0);
                let sub_text = crate::i18n::t("Белый список — обход DPI включён, чёрный — без обхода. Остальные сайты не затрагиваются. По одному домену на строку.");
                let title_w = width - 44.0;
                let sub_h = w::measure_paragraph(ui, sub_text, sub_font.clone(), title_w);
                let header_h = (title_h + 2.0 + sub_h).max(56.0);
                let (header_rect, _) =
                    ui.allocate_exact_size(Vec2::new(width, header_h), Sense::hover());
                let back_rect =
                    Rect::from_min_size(header_rect.min, Vec2::new(44.0, header_rect.height()));
                let back_resp = ui.interact(
                    back_rect,
                    ui.make_persistent_id("domains_back"),
                    Sense::click(),
                );
                if back_resp.hovered() {
                    ui.painter().rect_filled(
                        back_rect.shrink2(Vec2::new(2.0, 4.0)),
                        CornerRadius::same(18),
                        theme::alpha(theme::brand(), 18),
                    );
                    ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
                }
                if back_resp.clicked() {
                    self.save_domains();
                }
                w::draw_back_icon(ui.painter(), back_rect.center(), theme::brand());

                let title_x = back_rect.right();
                let y_offset = ((header_rect.height() - (title_h + 2.0 + sub_h)) * 0.5).max(0.0);
                let title_rect = Rect::from_min_size(
                    Pos2::new(title_x, header_rect.top() + y_offset),
                    Vec2::new(title_w, title_h),
                );
                w::text_in(
                    ui,
                    title_rect,
                    crate::i18n::t("Списки доменов"),
                    theme::bold(22.0),
                    theme::text_primary(),
                    HAlign::Left,
                );
                let sub_rect = Rect::from_min_size(
                    Pos2::new(title_x, title_rect.bottom() + 2.0),
                    Vec2::new(title_w, sub_h),
                );
                let job = egui::text::LayoutJob::simple(
                    sub_text.to_owned(),
                    sub_font,
                    theme::text_secondary(),
                    title_w,
                );
                let galley = ui.fonts(|f| f.layout_job(job));
                ui.painter().galley(sub_rect.min, galley, theme::text_secondary());
                ui.add_space(10.0);

                let hint_wl = crate::i18n::t("Домены, для которых применяется обход. Поддомены включаются автоматически. # — комментарий.");
                let hint_bl = crate::i18n::t("Домены, для которых desync не применяется. Приоритетнее белого списка.");
                let font_title = theme::bold(14.0);
                let font_hint = theme::regular(11.0);
                let h_title = w::line_height(&font_title);
                let h_hint_wl = w::measure_paragraph(ui, hint_wl, font_hint.clone(), width);
                let h_hint_bl = w::measure_paragraph(ui, hint_bl, font_hint.clone(), width);
                let h_count = w::line_height(&theme::regular(11.0));
                let fixed_other = 10.0
                    + h_title
                    + h_hint_wl
                    + 4.0
                    + h_count
                    + 2.0
                    + 8.0
                    + h_title
                    + h_hint_bl
                    + 4.0
                    + h_count
                    + 2.0
                    + 10.0
                    + 40.0;
                let area_h = ((ui.available_height() - fixed_other) * 0.5).max(90.0);

                // Белый список
                w::label_n(ui, crate::i18n::t("Белый список (обход DPI включён)"), font_title.clone(), theme::text_primary(), HAlign::Left);
                w::paragraph(ui, hint_wl, font_hint.clone(), theme::text_secondary());
                ui.add_space(4.0);
                text_area(
                    ui,
                    "wl_edit",
                    &mut self.domains_whitelist,
                    area_h,
                );
                ui.add_space(2.0);
                let white_count = config::count_domains(&self.domains_whitelist);
                w::label_n(
                    ui,
                    &crate::trf!("В белом списке: {white_count}", "Whitelist entries: {white_count}", "白名单条目：{white_count}"),
                    theme::regular(11.0),
                    theme::text_secondary(),
                    HAlign::Left,
                );

                // Чёрный список
                ui.add_space(8.0);
                w::label_n(ui, crate::i18n::t("Чёрный список (без обхода)"), font_title, theme::text_primary(), HAlign::Left);
                w::paragraph(ui, hint_bl, font_hint, theme::text_secondary());
                ui.add_space(4.0);
                text_area(
                    ui,
                    "bl_edit",
                    &mut self.domains_blacklist,
                    area_h,
                );
                ui.add_space(2.0);
                let black_count = config::count_domains(&self.domains_blacklist);
                w::label_n(
                    ui,
                    &crate::trf!("В чёрном списке: {black_count}", "Blacklist entries: {black_count}", "黑名单条目：{black_count}"),
                    theme::regular(11.0),
                    theme::text_secondary(),
                    HAlign::Left,
                );

                ui.add_space(10.0);
                if w::filled_button(ui, "btn_domains_save", crate::i18n::t("Сохранить"), 40.0, 14, true).clicked() {
                    self.save_domains();
                }
            });
    }

    pub(crate) fn render_warp_domains(&mut self, ui: &mut Ui) {
        egui::Frame::new()
            .inner_margin(Margin {
                left: 18,
                right: 18,
                top: 12,
                bottom: 16,
            })
            .show(ui, |ui| {
                ui.set_width(ui.available_width());
                let width = ui.available_width();

                let sub_text = crate::i18n::t("Домены, которые всегда идут через WARP. По одному домену на строку; поддомены включаются автоматически. Если WARP недоступен, соединение не открывается.");
                let sub_font = theme::regular(12.0);
                let sub_h = w::measure_paragraph(ui, sub_text, sub_font.clone(), width);
                let title_h = w::line_height(&theme::bold(22.0));
                let header_h = (title_h + 2.0 + sub_h).max(56.0);
                let (header_rect, _) =
                    ui.allocate_exact_size(Vec2::new(width, header_h), Sense::hover());
                let back_rect =
                    Rect::from_min_size(header_rect.min, Vec2::new(44.0, header_rect.height()));
                let back_resp = ui.interact(
                    back_rect,
                    ui.make_persistent_id("warp_domains_back"),
                    Sense::click(),
                );
                if back_resp.hovered() {
                    ui.painter().rect_filled(
                        back_rect.shrink2(Vec2::new(2.0, 4.0)),
                        CornerRadius::same(18),
                        theme::alpha(theme::brand(), 18),
                    );
                    ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
                }
                if back_resp.clicked() {
                    self.save_warp_domains();
                }
                w::draw_back_icon(ui.painter(), back_rect.center(), theme::brand());

                let title_x = back_rect.right();
                let y_offset = ((header_rect.height() - (title_h + 2.0 + sub_h)) * 0.5).max(0.0);
                let title_rect = Rect::from_min_size(
                    Pos2::new(title_x, header_rect.top() + y_offset),
                    Vec2::new(width - 44.0, title_h),
                );
                w::text_in(
                    ui,
                    title_rect,
                    crate::i18n::t("Домены для WARP"),
                    theme::bold(22.0),
                    theme::text_primary(),
                    HAlign::Left,
                );
                let sub_rect = Rect::from_min_size(
                    Pos2::new(title_x, title_rect.bottom() + 2.0),
                    Vec2::new(width - 44.0, sub_h),
                );
                let job = egui::text::LayoutJob::simple(
                    sub_text.to_owned(),
                    sub_font,
                    theme::text_secondary(),
                    width - 44.0,
                );
                let galley = ui.fonts(|f| f.layout_job(job));
                ui.painter().galley(sub_rect.min, galley, theme::text_secondary());
                ui.add_space(10.0);

                // Поиск по доменам (как на телефоне).
                let (search_rect, _) = ui.allocate_exact_size(
                    Vec2::new(ui.available_width(), 40.0),
                    Sense::hover(),
                );
                ui.painter().rect_filled(search_rect, CornerRadius::same(4), theme::card());
                ui.put(
                    search_rect.shrink2(Vec2::new(0.0, 2.0)),
                    TextEdit::singleline(&mut self.warp_domains_search)
                        .frame(false)
                        .hint_text(crate::i18n::t("Поиск по доменам…"))
                        .font(theme::regular(13.0))
                        .text_color(theme::text_primary())
                        .hint_text_font(theme::regular(13.0))
                        .margin(Margin::symmetric(10, 8))
                        .desired_width(search_rect.width()),
                );
                ui.add_space(8.0);

                let query = self.warp_domains_search.trim().to_lowercase();
                let all_domains = config::normalize_domains(&self.warp_domains_edit);
                let total_count = all_domains.len();
                let area_h = (ui.available_height() - 86.0).max(140.0);
                if query.is_empty() {
                    let mut edit = std::mem::take(&mut self.warp_domains_edit);
                    text_area(ui, "warp_domains_edit", &mut edit, area_h);
                    self.warp_domains_edit = edit;
                } else {
                    let matches: Vec<String> = all_domains
                        .iter()
                        .filter(|domain| domain.contains(&query))
                        .cloned()
                        .collect();
                    let found = matches.len();
                    let mut shown = matches.join("\n");
                    ui.add_enabled_ui(false, |ui| {
                        text_area(ui, "warp_domains_filtered", &mut shown, area_h);
                    });
                    ui.add_space(2.0);
                    w::label_n(
                        ui,
                        &crate::trf!("Найдено: {found} из {total_count}", "Found: {found} of {total_count}", "找到：{found} / {total_count}"),
                        theme::regular(11.0),
                        theme::text_secondary(),
                        HAlign::Left,
                    );
                }
                if query.is_empty() {
                    ui.add_space(2.0);
                    w::label_n(
                        ui,
                        &crate::trf!("Домены для WARP: {total_count}", "WARP domains: {total_count}", "WARP 域名：{total_count}"),
                        theme::regular(11.0),
                        theme::text_secondary(),
                        HAlign::Left,
                    );
                }
                ui.add_space(10.0);
                if w::filled_button(
                    ui,
                    "btn_warp_domains_save",
                    crate::i18n::t("Сохранить домены"),
                    40.0,
                    14,
                    true,
                )
                .clicked()
                {
                    self.save_warp_domains();
                }
            });
    }

    pub(crate) fn render_modals(&mut self, ctx: &egui::Context) {
        let modal = self.modal.clone();
        if matches!(modal, Modal::None) {
            return;
        }
        let screen = ctx.screen_rect();
        let mut close = false;
        egui::Area::new(Id::new("modal_backdrop"))
            .order(egui::Order::Middle)
            .fixed_pos(screen.min)
            .show(ctx, |ui| {
                let (rect, response) =
                    ui.allocate_exact_size(screen.size(), Sense::click());
                ui.painter().rect_filled(
                    rect,
                    0.0,
                    Color32::from_black_alpha(96),
                );
                if response.clicked() {
                    close = true;
                }
            });
        if close {
            self.modal = Modal::None;
            return;
        }

        egui::Area::new(Id::new("modal_dialog"))
            .order(egui::Order::Foreground)
            .anchor(Align2::CENTER_CENTER, [0.0, 0.0])
            .show(ctx, |ui| {
                let dialog_width = match modal {
                    Modal::PresetPicker => 340.0,
                    Modal::Faq => 360.0,
                    Modal::Onboarding => 340.0,
                    Modal::TextReport { .. } => 350.0,
                    _ => 312.314,
                };
                egui::Frame::new()
                    .fill(theme::card())
                    .corner_radius(CornerRadius::same(24))
                    .inner_margin(Margin::same(22))
                    .show(ui, |ui| {
                        ui.set_width(dialog_width);
                        match modal {
                            Modal::PresetPicker => self.modal_preset_picker(ui),
                            Modal::Faq => self.modal_faq(ui),
                            Modal::ClearLogConfirm => self.modal_clear_logs(ui),
                            Modal::AdminNeeded => self.modal_admin_needed(ui),
                            Modal::BackupImportConfirm(path) => {
                                self.modal_import_confirm(ui, &path)
                            }
                            Modal::Onboarding => self.modal_onboarding(ui),
                            Modal::TextReport { ref title, ref text } => {
                                let title = title.clone();
                                let text = text.clone();
                                self.modal_text_report(ui, &title, &text);
                            }
                            Modal::None => {}
                        }
                    });
            });
    }

    fn modal_onboarding(&mut self, ui: &mut Ui) {
        w::label_n(
            ui,
            crate::i18n::t("Быстрый старт"),
            theme::medium(20.0),
            theme::text_primary(),
            HAlign::Left,
        );
        ui.add_space(10.0);
        let admin = if self.is_admin {
            crate::i18n::t("✓ Права администратора уже выданы")
        } else {
            crate::i18n::t("• Права администратора запросятся при запуске VPN (TUN)")
        };
        let autostart = if self.settings.autostart_vpn || self.settings.autostart_proxy {
            crate::i18n::t("✓ Автозапуск настроен")
        } else {
            crate::i18n::t("• При желании включите автозапуск в Настройках")
        };
        let proxy = if self.telegram.phase == TelegramPhase::Running {
            crate::i18n::t("✓ Telegram-прокси работает")
        } else {
            crate::i18n::t("• Telegram-прокси можно включить в разделе Telegram")
        };
        let text = format!("{admin}\n{autostart}\n{proxy}");
        w::paragraph(ui, &text, theme::regular(13.0), theme::text_primary());
        ui.add_space(12.0);
        let (row_rect, _) =
            ui.allocate_exact_size(Vec2::new(ui.available_width(), 40.0), Sense::hover());
        let btn_w = 120.0;
        let later_rect = Rect::from_min_size(
            Pos2::new(row_rect.left(), row_rect.top()),
            Vec2::new(96.0, row_rect.height()),
        );
        let start_rect = Rect::from_min_size(
            Pos2::new(row_rect.right() - btn_w, row_rect.top()),
            Vec2::new(btn_w, row_rect.height()),
        );
        if w::button_in_rect(
            ui,
            later_rect,
            "onb_later",
            crate::i18n::t("Позже"),
            ButtonKind::Text,
            13.0,
            18,
            true,
            false,
        )
        .clicked()
        {
            self.modal = Modal::None;
        }
        if w::button_in_rect(
            ui,
            start_rect,
            "onb_start",
            crate::i18n::t("Включить VPN"),
            ButtonKind::Tonal,
            13.0,
            18,
            true,
            false,
        )
        .clicked()
        {
            self.modal = Modal::None;
            self.start_flow();
        }
    }

    fn modal_text_report(&mut self, ui: &mut Ui, title: &str, text: &str) {
        w::label_n(
            ui,
            title,
            theme::medium(20.0),
            theme::text_primary(),
            HAlign::Left,
        );
        ui.add_space(10.0);
        ScrollArea::vertical()
            .id_salt("text_report_scroll")
            .max_height(430.0)
            .auto_shrink([false, true])
            .show(ui, |ui| {
                w::paragraph(ui, text, theme::regular(13.0), theme::text_primary());
            });
        ui.add_space(12.0);
        let (row_rect, _) =
            ui.allocate_exact_size(Vec2::new(ui.available_width(), 40.0), Sense::hover());
        let copy_rect = Rect::from_min_size(
            Pos2::new(row_rect.left(), row_rect.top()),
            Vec2::new(110.0, row_rect.height()),
        );
        let ok_rect = Rect::from_min_size(
            Pos2::new(row_rect.right() - 90.0, row_rect.top()),
            Vec2::new(90.0, row_rect.height()),
        );
        if small_text_button(ui, copy_rect, "report_copy", crate::i18n::t("Копировать"), 14.0, true) {
            ui.ctx().copy_text(text.to_string());
            self.toast(crate::i18n::t("Отчёт скопирован"));
        }
        if small_text_button(ui, ok_rect, "report_ok", crate::i18n::t("ОК"), 14.0, true) {
            self.modal = Modal::None;
        }
    }

    fn modal_preset_picker(&mut self, ui: &mut Ui) {
        w::label_n(
            ui,
            crate::i18n::t("Пресет обхода"),
            theme::medium(20.0),
            theme::text_primary(),
            HAlign::Left,
        );
        ui.add_space(8.0);
        let width = ui.available_width();
        let items: Vec<(String, &'static str)> = {
            let mut v = vec![(
                crate::i18n::t("Авто (рекомендация автопилота)").to_string(),
                "",
            )];
            for name in config::preset_names() {
                v.push((name.to_string(), name));
            }
            v
        };
        ScrollArea::vertical()
            .id_salt("preset_picker_scroll")
            .max_height(430.0)
            .auto_shrink([false, true])
            .show(ui, |ui| {
                ui.set_width(width);
                for (label, value) in items {
                    let (rect, response) =
                        ui.allocate_exact_size(Vec2::new(width, 46.0), Sense::click());
                    if response.hovered() {
                        ui.painter().rect_filled(
                            rect,
                            CornerRadius::same(8),
                            theme::alpha(theme::brand(), 16),
                        );
                        ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
                    }
                    let is_current = if value.is_empty() {
                        !self.settings.preset_manual
                    } else {
                        self.settings.preset_manual
                            && config::resolve_preset_name(&self.settings.preset) == value
                    };
                    w::text_in(
                        ui,
                        rect.shrink2(Vec2::new(12.0, 0.0)),
                        &label,
                        if is_current {
                            theme::medium(15.0)
                        } else {
                            theme::regular(15.0)
                        },
                        if is_current {
                            theme::brand()
                        } else {
                            theme::text_primary()
                        },
                        HAlign::Left,
                    );
                    if response.clicked() {
                        if value.is_empty() {
                            self.choose_preset("");
                        } else {
                            self.choose_preset(value);
                        }
                    }
                }
            });
    }

    fn modal_faq(&mut self, ui: &mut Ui) {
        w::label_n(
            ui,
            crate::i18n::t("Что это за приложение"),
            theme::medium(20.0),
            theme::text_primary(),
            HAlign::Left,
        );
        ui.add_space(10.0);
        let text = crate::i18n::t("Это не анониматор и не VPN-сервис.\n\n• IP-адрес не меняется: сайты, банки и сервисы видят ваш настоящий адрес и страну.\n• Трафик не идёт через чужие серверы: обход работает прямо на компьютере.\n• Приложение обходит DPI-блокировки провайдера (YouTube, Discord, Telegram и т. п.), но не запреты по IP или геолокации.\n• Обход применяется только к доменам из белого списка: остальные сайты идут без изменений.\n• Telegram-прокси тоже локальный: он переупаковывает трафик в WebSocket и не скрывает IP.\n\nНа Windows, macOS и Linux системный DNS не меняется.\n\nЧего приложение не делает: не меняет страну и IP, не обходит блокировки по IP, не защищает от слежки сайтов и не заменяет полноценный VPN.");
        ScrollArea::vertical()
            .id_salt("faq_scroll")
            .max_height(430.0)
            .auto_shrink([false, true])
            .show(ui, |ui| {
                w::paragraph(ui, text, theme::regular(14.0), theme::text_primary());
            });
        ui.add_space(12.0);
        let (row_rect, _) =
            ui.allocate_exact_size(Vec2::new(ui.available_width(), 40.0), Sense::hover());
        let btn_w = 96.0;
        let close_rect = Rect::from_min_size(
            Pos2::new(row_rect.right() - btn_w, row_rect.top()),
            Vec2::new(btn_w, row_rect.height()),
        );
        if small_text_button(ui, close_rect, "faq_close", crate::i18n::t("Закрыть"), 14.0, true) {
            self.modal = Modal::None;
        }
    }

    fn modal_clear_logs(&mut self, ui: &mut Ui) {
        w::label_n(
            ui,
            crate::i18n::t("Очистить журнал?"),
            theme::medium(20.0),
            theme::text_primary(),
            HAlign::Left,
        );
        ui.add_space(14.0);
        let (row_rect, _) =
            ui.allocate_exact_size(Vec2::new(ui.available_width(), 40.0), Sense::hover());
        let btn_w = 96.0;
        let cancel_rect = Rect::from_min_size(
            Pos2::new(row_rect.right() - btn_w * 2.0 - 4.0, row_rect.top()),
            Vec2::new(btn_w, row_rect.height()),
        );
        let ok_rect = Rect::from_min_size(
            Pos2::new(row_rect.right() - btn_w, row_rect.top()),
            Vec2::new(btn_w, row_rect.height()),
        );
        if small_text_button(ui, cancel_rect, "clear_cancel", crate::i18n::t("Отмена"), 14.0, true) {
            self.modal = Modal::None;
        }
        if small_text_button(ui, ok_rect, "clear_ok", crate::i18n::t("Очистить"), 14.0, true) {
            self.clear_logs_immediate();
            self.modal = Modal::None;
        }
    }

    fn modal_admin_needed(&mut self, ui: &mut Ui) {
        w::label_n(
            ui,
            crate::i18n::t("Нужны права администратора"),
            theme::medium(20.0),
            theme::text_primary(),
            HAlign::Left,
        );
        ui.add_space(8.0);
        #[cfg(target_os = "macos")]
        let admin_text = crate::i18n::t("Для VPN-режима (TUN) на macOS нужны права root. Приложение теперь запускается обычным способом, без запроса пароля. Чтобы включить TUN, закройте приложение и запустите файл «Запуск с TUN (macOS).command» из архива либо выполните в Терминале команду ниже (пароль вводится в Терминале). Без root доступен режим «Только SOCKS5-прокси» на 127.0.0.1:1080.");
        #[cfg(not(target_os = "macos"))]
        let admin_text = crate::i18n::t("VPN-режим (TUN) создаёт сетевой адаптер и меняет маршрут. На Windows запустите приложение от имени администратора; на macOS и Linux — через sudo. Либо включите режим только SOCKS5-прокси.");
        w::paragraph(
            ui,
            admin_text,
            theme::regular(13.0),
            theme::text_secondary(),
        );
        #[cfg(target_os = "macos")]
        {
            ui.add_space(10.0);
            w::paragraph(
                ui,
                crate::i18n::t("Команда для запуска TUN в Терминале:"),
                theme::regular(12.0),
                theme::text_secondary(),
            );
            let command = platform::tun_admin_command();
            w::paragraph(ui, &command, theme::mono(12.0), theme::text_primary());
            ui.add_space(8.0);
            if w::tonal_button(
                ui,
                "admin_copy_tun_command",
                crate::i18n::t("Скопировать команду"),
                38.0,
                19,
                true,
            )
            .clicked()
            {
                ui.ctx().copy_text(command);
                self.toast(crate::i18n::t("Команда скопирована"));
            }
        }
        ui.add_space(12.0);
        #[cfg(windows)]
        {
            if w::filled_button(
                ui,
                "admin_relaunch",
                crate::i18n::t("Перезапустить с правами администратора"),
                40.0,
                14,
                true,
            )
            .clicked()
            {
                self.try_relaunch_elevated();
            }
            ui.add_space(8.0);
        }
        if w::tonal_button(
            ui,
            "admin_proxy_only",
            crate::i18n::t("Запустить только SOCKS5-прокси"),
            38.0,
            19,
            true,
        )
        .clicked()
        {
            self.apply_admin_choice_proxy();
        }
        ui.add_space(4.0);
        let (row_rect, _) =
            ui.allocate_exact_size(Vec2::new(ui.available_width(), 36.0), Sense::hover());
        let btn_w = 90.0;
        let cancel_rect = Rect::from_min_size(
            Pos2::new(row_rect.right() - btn_w, row_rect.top()),
            Vec2::new(btn_w, row_rect.height()),
        );
        if small_text_button(ui, cancel_rect, "admin_cancel", crate::i18n::t("Отмена"), 14.0, true) {
            self.modal = Modal::None;
        }
    }

    fn modal_import_confirm(&mut self, ui: &mut Ui, path: &std::path::Path) {
        w::label_n(
            ui,
            crate::i18n::t("Загрузить из файла"),
            theme::medium(20.0),
            theme::text_primary(),
            HAlign::Left,
        );
        ui.add_space(10.0);
        w::paragraph(
            ui,
            crate::i18n::t("Заменить текущие настройки содержимым файла? Свои домены тоже будут заменены."),
            theme::regular(14.0),
            theme::text_primary(),
        );
        ui.add_space(14.0);
        let (row_rect, _) =
            ui.allocate_exact_size(Vec2::new(ui.available_width(), 40.0), Sense::hover());
        let btn_w = 100.0;
        let cancel_rect = Rect::from_min_size(
            Pos2::new(row_rect.right() - btn_w * 2.0 - 4.0, row_rect.top()),
            Vec2::new(btn_w, row_rect.height()),
        );
        let ok_rect = Rect::from_min_size(
            Pos2::new(row_rect.right() - btn_w, row_rect.top()),
            Vec2::new(btn_w, row_rect.height()),
        );
        if small_text_button(ui, cancel_rect, "import_cancel", crate::i18n::t("Отмена"), 14.0, true) {
            self.modal = Modal::None;
        }
        if small_text_button(ui, ok_rect, "import_ok", crate::i18n::t("Загрузить"), 14.0, true) {
            let path = path.to_path_buf();
            self.import_backup(path);
        }
    }
}

fn text_area(ui: &mut Ui, id_salt: &str, text: &mut String, height: f32) {
    let width = ui.available_width();
    let (outer_rect, _) = ui.allocate_exact_size(Vec2::new(width, height), Sense::hover());
    ui.painter().rect_filled(outer_rect, CornerRadius::same(4), theme::card());
    let inner = outer_rect.shrink(0.0);
    ui.scope_builder(egui::UiBuilder::new().max_rect(inner), |ui| {
        ScrollArea::vertical()
            .id_salt(id_salt)
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.set_width(width);
                ui.add(
                    TextEdit::multiline(text)
                        .frame(false)
                        .desired_width(f32::INFINITY)
                        .font(theme::mono(13.0))
                        .text_color(theme::text_primary())
                        .margin(Margin::same(10))
                        .lock_focus(true),
                );
            });
    });
}
