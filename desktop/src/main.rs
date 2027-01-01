#![cfg_attr(
    all(not(debug_assertions), target_os = "windows"),
    windows_subsystem = "windows"
)]

mod app;
mod config;
mod diagnostics;
mod engine;
mod i18n;
mod i18n_data;
mod platform;
mod screens;
mod theme;
mod tgws;
mod tray;
mod tunnel;
mod warp;
mod widgets;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    #[cfg(windows)]
    {
        // Double-clicking the exe should immediately ask for administrator
        // rights once (UAC on Windows), instead of opening the UI and requiring
        // a manual relaunch from the dialog. On macOS the GUI is always started
        // as the normal user: running the Aqua app as root from an elevated
        // shell/AppleScript is unreliable and can exit silently. TUN on macOS
        // is launched explicitly from Terminal via the --elevated-start helper
        // (.command in the release archive).
        let skip_elevate = args
            .iter()
            .any(|a| a == "--headless" || a == "--no-elevate");
        if !skip_elevate && !platform::is_elevated() {
            let forwarded: Vec<&str> = args.iter().map(String::as_str).collect();
            if platform::relaunch_elevated(&forwarded).is_ok() {
                return;
            }
        }
    }
    if args.iter().any(|arg| arg == "--headless") {
        if let Err(error) = app::run_headless(&args) {
            eprintln!("Ошибка: {error}");
            std::process::exit(1);
        }
    } else if let Err(error) = app::run_gui() {
        eprintln!("Ошибка окна: {error}");
        std::process::exit(1);
    }
}
