//! Windows: UI Automation for password-field detection, SendInput for
//! Ctrl+C / Ctrl+V, Win32 for the foreground window. No special permission
//! is needed, but Windows blocks input into apps running as Administrator
//! unless Keyflow also runs elevated (UIPI).

use super::{AppInfo, PlatformError};
use windows::core::PWSTR;
use windows::Win32::Foundation::{CloseHandle, HWND};
use windows::Win32::System::Com::{
    CoCreateInstance, CoInitializeEx, CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED,
};
use windows::Win32::System::Threading::{
    OpenProcess, QueryFullProcessImageNameW, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION,
};
use windows::Win32::UI::Accessibility::{CUIAutomation, IUIAutomation};
use windows::Win32::UI::Input::KeyboardAndMouse::{
    GetAsyncKeyState, SendInput, INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT, KEYBD_EVENT_FLAGS,
    KEYEVENTF_KEYUP, VIRTUAL_KEY, VK_CONTROL, VK_LWIN, VK_MENU, VK_RWIN, VK_SHIFT,
};
use windows::Win32::UI::WindowsAndMessaging::{
    GetForegroundWindow, GetWindowTextW, GetWindowThreadProcessId, SetForegroundWindow,
};

pub fn accessibility_trusted(_prompt: bool) -> bool {
    true
}

pub fn open_accessibility_settings() {}

pub fn focused_element_is_secure() -> bool {
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let automation: windows::core::Result<IUIAutomation> =
            CoCreateInstance(&CUIAutomation, None, CLSCTX_INPROC_SERVER);
        let Ok(automation) = automation else { return false };
        match automation.GetFocusedElement() {
            Ok(el) => el.CurrentIsPassword().map(|b| b.as_bool()).unwrap_or(false),
            Err(_) => false,
        }
    }
}

pub fn frontmost_app() -> AppInfo {
    let mut info = AppInfo::default();
    unsafe {
        let hwnd = GetForegroundWindow();
        if hwnd.0.is_null() {
            return info;
        }
        info.handle = hwnd.0 as isize as i64;

        let mut buf = [0u16; 512];
        let n = GetWindowTextW(hwnd, &mut buf);
        info.window_title = String::from_utf16_lossy(&buf[..n.max(0) as usize]);

        let mut pid = 0u32;
        GetWindowThreadProcessId(hwnd, Some(&mut pid));
        if let Ok(process) = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid) {
            let mut path = [0u16; 1024];
            let mut len = path.len() as u32;
            if QueryFullProcessImageNameW(process, PROCESS_NAME_WIN32, PWSTR(path.as_mut_ptr()), &mut len).is_ok() {
                let full = String::from_utf16_lossy(&path[..len as usize]);
                let file = full.rsplit(['\\', '/']).next().unwrap_or(&full).to_string();
                info.id = file.to_lowercase();
                info.name = file.trim_end_matches(".exe").trim_end_matches(".EXE").to_string();
            }
            let _ = CloseHandle(process);
        }
    }
    info
}

pub fn modifiers_down() -> bool {
    unsafe {
        [VK_SHIFT, VK_CONTROL, VK_MENU, VK_LWIN, VK_RWIN]
            .iter()
            .any(|vk| (GetAsyncKeyState(vk.0 as i32) as u16 & 0x8000) != 0)
    }
}

fn key(vk: VIRTUAL_KEY, up: bool) -> INPUT {
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: vk,
                wScan: 0,
                dwFlags: if up { KEYEVENTF_KEYUP } else { KEYBD_EVENT_FLAGS(0) },
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

pub fn send_shortcut(k: char) -> Result<(), PlatformError> {
    let vk = VIRTUAL_KEY(k.to_ascii_uppercase() as u16);
    let inputs = [key(VK_CONTROL, false), key(vk, false), key(vk, true), key(VK_CONTROL, true)];
    let sent = unsafe { SendInput(&inputs, std::mem::size_of::<INPUT>() as i32) };
    if sent as usize == inputs.len() {
        Ok(())
    } else {
        Err(PlatformError::Input("SendInput was blocked (is the target app elevated?)".into()))
    }
}

pub fn activate(app: &AppInfo) {
    if app.handle == 0 {
        return;
    }
    unsafe {
        let _ = SetForegroundWindow(HWND(app.handle as isize as *mut std::ffi::c_void));
    }
}
