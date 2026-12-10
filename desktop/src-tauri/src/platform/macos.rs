//! macOS: Accessibility (AX) API for secure-field detection and window titles,
//! Quartz events for Cmd+C / Cmd+V, NSWorkspace for the frontmost app.
//!
//! Requires the user to grant Keyflow "Accessibility" permission in
//! System Settings > Privacy & Security > Accessibility.

#![allow(non_upper_case_globals, unused_unsafe)]

use super::{AppInfo, PlatformError};
use core_foundation::base::{CFGetTypeID, CFRelease, CFTypeRef, TCFType};
use core_foundation::boolean::CFBoolean;
use core_foundation::dictionary::{CFDictionary, CFDictionaryRef};
use core_foundation::string::{CFString, CFStringGetTypeID, CFStringRef};
use core_graphics::event::{CGEvent, CGEventFlags, CGEventTapLocation, CGKeyCode};
use core_graphics::event_source::{CGEventSource, CGEventSourceStateID};
use objc2_app_kit::{NSApplicationActivationOptions, NSRunningApplication, NSWorkspace};
use std::ffi::c_void;

type AXUIElementRef = *const c_void;

#[link(name = "ApplicationServices", kind = "framework")]
extern "C" {
    fn AXIsProcessTrustedWithOptions(options: CFDictionaryRef) -> bool;
    fn AXUIElementCreateSystemWide() -> AXUIElementRef;
    fn AXUIElementCopyAttributeValue(
        element: AXUIElementRef,
        attribute: CFStringRef,
        value: *mut CFTypeRef,
    ) -> i32;
}

#[link(name = "Carbon", kind = "framework")]
extern "C" {
    /// True while any app has secure keyboard entry on (password fields do this).
    fn IsSecureEventInputEnabled() -> bool;
}

#[link(name = "CoreGraphics", kind = "framework")]
extern "C" {
    fn CGEventSourceFlagsState(state_id: i32) -> u64;
}

const kVK_ANSI_C: CGKeyCode = 0x08;
const kVK_ANSI_V: CGKeyCode = 0x09;
const kVK_ANSI_Z: CGKeyCode = 0x06;
const kCGEventSourceStateHIDSystemState: i32 = 1;
const MODIFIER_MASK: u64 = 0x0002_0000 | 0x0004_0000 | 0x0008_0000 | 0x0010_0000; // shift|ctrl|alt|cmd

/// Copy an AX attribute. Caller owns the returned reference (or gets None).
unsafe fn ax_copy(element: AXUIElementRef, attr: &str) -> Option<CFTypeRef> {
    if element.is_null() {
        return None;
    }
    let name = CFString::new(attr);
    let mut value: CFTypeRef = std::ptr::null();
    let err = AXUIElementCopyAttributeValue(element, name.as_concrete_TypeRef(), &mut value);
    if err == 0 && !value.is_null() {
        Some(value)
    } else {
        None
    }
}

unsafe fn ax_string(element: AXUIElementRef, attr: &str) -> Option<String> {
    let v = ax_copy(element, attr)?;
    if CFGetTypeID(v) == CFStringGetTypeID() {
        let s = CFString::wrap_under_create_rule(v as CFStringRef);
        Some(s.to_string())
    } else {
        CFRelease(v);
        None
    }
}

pub fn accessibility_trusted(prompt: bool) -> bool {
    let key = CFString::from_static_string("AXTrustedCheckOptionPrompt");
    let value = if prompt { CFBoolean::true_value() } else { CFBoolean::false_value() };
    let options = CFDictionary::from_CFType_pairs(&[(key.as_CFType(), value.as_CFType())]);
    unsafe { AXIsProcessTrustedWithOptions(options.as_concrete_TypeRef()) }
}

pub fn open_accessibility_settings() {
    let _ = std::process::Command::new("open")
        .arg("x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility")
        .spawn();
}

pub fn focused_element_is_secure() -> bool {
    unsafe {
        if IsSecureEventInputEnabled() {
            return true;
        }
        let system = AXUIElementCreateSystemWide();
        if system.is_null() {
            return false;
        }
        let mut secure = false;
        if let Some(focused) = ax_copy(system, "AXFocusedUIElement") {
            let role = ax_string(focused, "AXRole").unwrap_or_default();
            let subrole = ax_string(focused, "AXSubrole").unwrap_or_default();
            secure = role == "AXSecureTextField" || subrole == "AXSecureTextField";
            CFRelease(focused);
        }
        CFRelease(system);
        secure
    }
}

fn focused_window_title() -> String {
    unsafe {
        let system = AXUIElementCreateSystemWide();
        if system.is_null() {
            return String::new();
        }
        let mut title = String::new();
        if let Some(app) = ax_copy(system, "AXFocusedApplication") {
            if let Some(win) = ax_copy(app, "AXFocusedWindow") {
                title = ax_string(win, "AXTitle").unwrap_or_default();
                CFRelease(win);
            }
            CFRelease(app);
        }
        CFRelease(system);
        title
    }
}

pub fn frontmost_app() -> AppInfo {
    let mut info = AppInfo::default();
    unsafe {
        let ws = NSWorkspace::sharedWorkspace();
        if let Some(app) = ws.frontmostApplication() {
            info.name = app.localizedName().map(|s| s.to_string()).unwrap_or_default();
            info.id = app.bundleIdentifier().map(|s| s.to_string()).unwrap_or_default();
            info.handle = app.processIdentifier() as i64;
        }
    }
    info.window_title = focused_window_title();
    info
}

pub fn modifiers_down() -> bool {
    unsafe { CGEventSourceFlagsState(kCGEventSourceStateHIDSystemState) & MODIFIER_MASK != 0 }
}

pub fn send_shortcut(key: char) -> Result<(), PlatformError> {
    let code = match key {
        'c' => kVK_ANSI_C,
        'v' => kVK_ANSI_V,
        'z' => kVK_ANSI_Z,
        _ => return Err(PlatformError::Input(format!("unsupported key {key}"))),
    };
    let source = CGEventSource::new(CGEventSourceStateID::HIDSystemState)
        .map_err(|_| PlatformError::Input("CGEventSource".into()))?;
    for down in [true, false] {
        let ev = CGEvent::new_keyboard_event(source.clone(), code, down)
            .map_err(|_| PlatformError::Input("CGEvent".into()))?;
        // Explicit flags: exactly Command, regardless of what is physically held.
        ev.set_flags(CGEventFlags::CGEventFlagCommand);
        ev.post(CGEventTapLocation::HID);
        std::thread::sleep(std::time::Duration::from_millis(8));
    }
    Ok(())
}

pub fn activate(app: &AppInfo) {
    if app.handle <= 0 {
        return;
    }
    unsafe {
        if let Some(running) =
            NSRunningApplication::runningApplicationWithProcessIdentifier(app.handle as i32)
        {
            running.activateWithOptions(NSApplicationActivationOptions::empty());
        }
    }
}
