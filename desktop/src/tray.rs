use eframe::egui;
use std::sync::mpsc::{self, Receiver, TryRecvError};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TrayCommand {
    Show,
    Quit,
}

pub struct TrayHandle {
    #[cfg(windows)]
    inner: Option<WinTray>,
    #[cfg(not(windows))]
    _private: (),
}

impl TrayHandle {
    pub fn install(ctx: egui::Context, main_hwnd: isize) -> Option<Self> {
        #[cfg(windows)]
        {
            return WinTray::spawn(ctx, main_hwnd).map(|inner| Self { inner: Some(inner) });
        }
        #[cfg(not(windows))]
        {
            let _ = (ctx, main_hwnd);
            None
        }
    }

    pub fn poll_command(&self) -> Option<TrayCommand> {
        #[cfg(windows)]
        {
            let inner = self.inner.as_ref()?;
            let mut last = None;
            loop {
                match inner.cmd_rx.try_recv() {
                    Ok(cmd) => last = Some(cmd),
                    Err(TryRecvError::Empty) | Err(TryRecvError::Disconnected) => break,
                }
            }
            return last;
        }
        #[cfg(not(windows))]
        {
            None
        }
    }
}

#[cfg(windows)]
struct WinTray {
    hwnd: isize,
    thread: Option<std::thread::JoinHandle<()>>,
    cmd_rx: Receiver<TrayCommand>,
}

#[cfg(windows)]
impl Drop for WinTray {
    fn drop(&mut self) {
        use windows_sys::Win32::UI::WindowsAndMessaging::{PostMessageW, WM_CLOSE};
        if self.hwnd != 0 {
            unsafe {
                PostMessageW(self.hwnd as _, WM_CLOSE, 0, 0);
            }
        }
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

#[cfg(windows)]
impl WinTray {
    fn spawn(ctx: egui::Context, main_hwnd: isize) -> Option<Self> {
        let (cmd_tx, cmd_rx) = mpsc::channel();
        let (ready_tx, ready_rx) = mpsc::channel::<Option<isize>>();
        let thread = std::thread::Builder::new()
            .name("tray-icon".to_string())
            .spawn(move || run_tray_thread(ctx, main_hwnd, cmd_tx, ready_tx))
            .ok()?;
        match ready_rx.recv_timeout(std::time::Duration::from_secs(3)) {
            Ok(Some(hwnd)) => Some(Self {
                hwnd,
                thread: Some(thread),
                cmd_rx,
            }),
            _ => {
                let _ = thread.join();
                None
            }
        }
    }
}

#[cfg(windows)]
struct TrayState {
    ctx: egui::Context,
    main_hwnd: isize,
    cmd_tx: mpsc::Sender<TrayCommand>,
}

#[cfg(windows)]
const WM_TRAY: u32 = windows_sys::Win32::UI::WindowsAndMessaging::WM_APP + 1;
#[cfg(windows)]
const TRAY_OPEN: usize = 1;
#[cfg(windows)]
const TRAY_EXIT: usize = 2;

#[cfg(windows)]
fn run_tray_thread(
    ctx: egui::Context,
    main_hwnd: isize,
    cmd_tx: mpsc::Sender<TrayCommand>,
    ready_tx: mpsc::Sender<Option<isize>>,
) {
    use std::ffi::c_void;
    use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
    use windows_sys::Win32::UI::Shell::{
        Shell_NotifyIconW, NIF_ICON, NIF_MESSAGE, NIF_TIP, NIM_ADD, NIM_DELETE,
        NOTIFYICONDATAW,
    };
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        CreateWindowExW, DispatchMessageW, GetMessageW, LoadImageW, RegisterClassW,
        TranslateMessage, IMAGE_ICON, LR_DEFAULTSIZE, LR_SHARED, MSG, WNDCLASSW,
    };

    const TRAY_ICON_ID: u32 = 1;
    static CLASS_NAME: std::sync::OnceLock<Vec<u16>> = std::sync::OnceLock::new();
    let class_name = CLASS_NAME.get_or_init(|| wide("ZapretDesyncDPITrayWindow"));
    let title = wide("ZapretDesyncDPI");

    let hinst = unsafe { GetModuleHandleW(std::ptr::null()) };
    if hinst.is_null() {
        let _ = ready_tx.send(None);
        return;
    }

    let wc = WNDCLASSW {
        style: 0,
        lpfnWndProc: Some(tray_wndproc),
        cbClsExtra: 0,
        cbWndExtra: 0,
        hInstance: hinst,
        hIcon: std::ptr::null_mut(),
        hCursor: std::ptr::null_mut(),
        hbrBackground: std::ptr::null_mut(),
        lpszMenuName: std::ptr::null(),
        lpszClassName: class_name.as_ptr(),
    };
    unsafe {
        RegisterClassW(&wc);
    }

    let state = Box::new(TrayState {
        ctx,
        main_hwnd,
        cmd_tx,
    });
    let state_ptr = Box::into_raw(state);
    let hwnd = unsafe {
        CreateWindowExW(
            0,
            class_name.as_ptr(),
            title.as_ptr(),
            0,
            0,
            0,
            0,
            0,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            hinst,
            state_ptr as *const c_void,
        )
    };
    if hwnd.is_null() {
        unsafe {
            drop(Box::from_raw(state_ptr));
        }
        let _ = ready_tx.send(None);
        return;
    }

    let icon = unsafe {
        let loaded = LoadImageW(
            hinst,
            1 as *const u16,
            IMAGE_ICON,
            0,
            0,
            LR_DEFAULTSIZE | LR_SHARED,
        );
        if loaded.is_null() {
            LoadImageW(
                hinst,
                32512 as *const u16,
                IMAGE_ICON,
                0,
                0,
                LR_DEFAULTSIZE | LR_SHARED,
            )
        } else {
            loaded
        }
    };

    let mut nid: NOTIFYICONDATAW = unsafe { std::mem::zeroed() };
    nid.cbSize = std::mem::size_of::<NOTIFYICONDATAW>() as u32;
    nid.hWnd = hwnd;
    nid.uID = TRAY_ICON_ID;
    nid.uFlags = NIF_ICON | NIF_MESSAGE | NIF_TIP;
    nid.uCallbackMessage = WM_TRAY;
    nid.hIcon = icon;
    let tip = wide("ZapretDesyncDPI");
    let tip_len = tip.len().saturating_sub(1).min(nid.szTip.len() - 1);
    nid.szTip[..tip_len].copy_from_slice(&tip[..tip_len]);

    let added = unsafe { Shell_NotifyIconW(NIM_ADD, &nid) != 0 };
    if !added {
        unsafe {
            windows_sys::Win32::UI::WindowsAndMessaging::DestroyWindow(hwnd);
            drop(Box::from_raw(state_ptr));
        }
        let _ = ready_tx.send(None);
        return;
    }
    let _ = ready_tx.send(Some(hwnd as isize));

    let mut msg: MSG = unsafe { std::mem::zeroed() };
    loop {
        let result = unsafe { GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) };
        if result <= 0 {
            break;
        }
        unsafe {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }

    unsafe {
        let _ = Shell_NotifyIconW(NIM_DELETE, &nid);
        windows_sys::Win32::UI::WindowsAndMessaging::DestroyWindow(hwnd);
        drop(Box::from_raw(state_ptr));
    }
}

#[cfg(windows)]
unsafe extern "system" fn tray_wndproc(
    hwnd: windows_sys::Win32::Foundation::HWND,
    msg: u32,
    wparam: usize,
    lparam: isize,
) -> isize {
    use windows_sys::Win32::Foundation::POINT;
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        AppendMenuW, CreatePopupMenu, DefWindowProcW, DestroyMenu, DestroyWindow, GetCursorPos,
        PostMessageW, PostQuitMessage, SetForegroundWindow, ShowWindow, TrackPopupMenu,
        CREATESTRUCTW, GWLP_USERDATA, MF_SEPARATOR, MF_STRING, SW_RESTORE, SW_SHOW,
        TPM_NONOTIFY, TPM_RETURNCMD, TPM_RIGHTBUTTON, WM_CLOSE, WM_CONTEXTMENU, WM_DESTROY,
        WM_LBUTTONDBLCLK, WM_LBUTTONUP, WM_NCCREATE, WM_RBUTTONUP,
    };

    if msg == WM_NCCREATE {
        let create = lparam as *const CREATESTRUCTW;
        if !create.is_null() {
            let params = (*create).lpCreateParams;
            windows_sys::Win32::UI::WindowsAndMessaging::SetWindowLongPtrW(
                hwnd,
                GWLP_USERDATA,
                params as isize,
            );
        }
        return DefWindowProcW(hwnd, msg, wparam, lparam);
    }

    let state_ptr =
        windows_sys::Win32::UI::WindowsAndMessaging::GetWindowLongPtrW(hwnd, GWLP_USERDATA)
            as *const TrayState;
    if state_ptr.is_null() {
        return DefWindowProcW(hwnd, msg, wparam, lparam);
    }
    let state = &*state_ptr;

    let show_main = || {
        if state.main_hwnd != 0 {
            ShowWindow(state.main_hwnd as _, SW_SHOW);
            ShowWindow(state.main_hwnd as _, SW_RESTORE);
            SetForegroundWindow(state.main_hwnd as _);
        }
        let _ = state.cmd_tx.send(TrayCommand::Show);
        state.ctx.request_repaint();
    };

    match msg {
        WM_TRAY => {
            let event = (lparam as u32) & 0xffff;
            if event == WM_LBUTTONUP || event == WM_LBUTTONDBLCLK {
                show_main();
            } else if event == WM_RBUTTONUP || event == WM_CONTEXTMENU {
                let mut pt = POINT { x: 0, y: 0 };
                GetCursorPos(&mut pt);
                let menu = CreatePopupMenu();
                if !menu.is_null() {
                    let open = wide(crate::i18n::t("Открыть"));
                    let exit = wide(crate::i18n::t("Выход"));
                    AppendMenuW(menu, MF_STRING, TRAY_OPEN, open.as_ptr());
                    AppendMenuW(menu, MF_SEPARATOR, 0, std::ptr::null());
                    AppendMenuW(menu, MF_STRING, TRAY_EXIT, exit.as_ptr());
                    SetForegroundWindow(hwnd);
                    let cmd = TrackPopupMenu(
                        menu,
                        TPM_RIGHTBUTTON | TPM_RETURNCMD | TPM_NONOTIFY,
                        pt.x,
                        pt.y,
                        0,
                        hwnd,
                        std::ptr::null(),
                    ) as usize;
                    PostMessageW(hwnd, 0, 0, 0);
                    DestroyMenu(menu);
                    match cmd {
                        TRAY_OPEN => show_main(),
                        TRAY_EXIT => {
                            let _ = state.cmd_tx.send(TrayCommand::Quit);
                            state.ctx.request_repaint();
                        }
                        _ => {}
                    }
                }
            }
            0
        }
        WM_CLOSE => {
            DestroyWindow(hwnd);
            0
        }
        WM_DESTROY => {
            PostQuitMessage(0);
            0
        }
        _ => DefWindowProcW(hwnd, msg, wparam, lparam),
    }
}

#[cfg(windows)]
fn wide(value: &str) -> Vec<u16> {
    value.encode_utf16().chain(std::iter::once(0)).collect()
}
