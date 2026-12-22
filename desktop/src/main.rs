#![cfg_attr(
    all(not(debug_assertions), target_os = "windows"),
    windows_subsystem = "windows"
)]

mod app;
mod config;
mod engine;
mod platform;
mod screens;
mod theme;
mod tgws;
mod tunnel;
mod widgets;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    #[cfg(windows)]
    {
        // Double-clicking the exe should immediately ask for administrator
        // rights once, instead of opening the UI and requiring a manual
        // relaunch from the dialog. Headless/diagnostic and explicit opt-out
        // modes stay non-elevated.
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
