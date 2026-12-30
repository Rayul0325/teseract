#![allow(unsafe_code)]

use std::io;
use std::os::windows::process::CommandExt;
use std::process::{Child, Command, Stdio};
use std::ptr;
use std::sync::{Condvar, Mutex, MutexGuard, PoisonError};
use std::thread;
use std::time::Duration;

use teseract_core::start;

use windows_sys::Win32::Foundation::{
    HANDLE_FLAG_INHERIT, HWND, LPARAM, LRESULT, SetHandleInformation, TRUE, WPARAM,
};
use windows_sys::Win32::Globalization::GetUserDefaultUILanguage;
use windows_sys::Win32::System::Console::{
    GetStdHandle, STD_ERROR_HANDLE, STD_INPUT_HANDLE, STD_OUTPUT_HANDLE, SetConsoleCtrlHandler,
};
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::System::Threading::{
    CREATE_BREAKAWAY_FROM_JOB, CREATE_NEW_PROCESS_GROUP, CREATE_NO_WINDOW,
};
use windows_sys::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DefWindowProcW, DispatchMessageW, GetMessageW, MSG, RegisterClassW, WM_ENDSESSION,
    WM_QUERYENDSESSION, WNDCLASSW, WS_OVERLAPPED,
};

/// `LANG_KOREAN`
const KOREAN: u16 = 0x12;
/// Windows ends a program that takes longer than five seconds to say goodbye.
const LONGEST_GOODBYE: Duration = Duration::from_millis(4500);

/// The language Windows shows its own windows in.
pub(crate) fn language() -> Option<String> {
    // SAFETY: takes nothing and returns a number.
    let id = unsafe { GetUserDefaultUILanguage() };
    // The lower ten bits are the language, the others the country.
    Some(if id & 0x3ff == KOREAN { "ko" } else { "en" }.to_owned())
}

/// Starts a program without a window that keeps nothing of ours, and that does not end with us.
///
/// Launchers often put a game into a "job", and Windows ends everything in it with the launcher. So the program leaves
/// the job if the job allows it. If not, it starts all the same.
pub(crate) fn start_apart(command: &mut Command) -> io::Result<Child> {
    keep_streams_to_ourselves();
    command.current_dir(std::env::temp_dir());
    command.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
    // A console that nobody sees, not none at all: otherwise programs started later would each open a window.
    let flags = CREATE_NO_WINDOW | CREATE_NEW_PROCESS_GROUP;
    start::spawn(command.creation_flags(flags | CREATE_BREAKAWAY_FROM_JOB)).or_else(|error| {
        if error.kind() == io::ErrorKind::PermissionDenied {
            start::spawn(command.creation_flags(flags))
        } else {
            Err(error)
        }
    })
}

/// A started program takes over every handle marked for it, also those it is not told about. It would keep the pipe
/// open through which an AI program reads from us, and that one would wait forever for the end.
fn keep_streams_to_ourselves() {
    for stream in [STD_INPUT_HANDLE, STD_OUTPUT_HANDLE, STD_ERROR_HANDLE] {
        // SAFETY: the handles are our own standard streams, or none, which makes the second call fail harmlessly.
        unsafe { SetHandleInformation(GetStdHandle(stream), HANDLE_FLAG_INHERIT, 0) };
    }
}

/// Nothing to do here: [`start_apart`] did it.
pub(crate) const fn leave_session() {}

/// What to call when the end comes, and whether that is done.
static END: Mutex<Option<Box<dyn FnOnce() + Send>>> = Mutex::new(None);
static DONE: Mutex<bool> = Mutex::new(false);
static CHANGED: Condvar = Condvar::new();

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Passes the wish on and waits: when this returns, Windows ends the program.
fn end_and_wait() {
    let end = lock(&END).take();
    if let Some(end) = end {
        end();
    }
    let done = lock(&DONE);
    drop(CHANGED.wait_timeout_while(done, LONGEST_GOODBYE, |done| !*done));
}

/// Calls `end` once when the user signs out, the computer shuts down, or the console is closed.
///
/// A program without a window hears of the first two only through a window. So there is one that is never shown.
pub(crate) fn watch_for_end(end: impl FnOnce() + Send + 'static) -> io::Result<()> {
    *lock(&END) = Some(Box::new(end));
    // SAFETY: the function has the right shape and lives as long as the program.
    if unsafe { SetConsoleCtrlHandler(Some(on_console), TRUE) } == 0 {
        return Err(io::Error::last_os_error());
    }
    thread::Builder::new().name("end-window".to_owned()).spawn(run_window)?;
    Ok(())
}

unsafe extern "system" fn on_console(_: u32) -> i32 {
    end_and_wait();
    TRUE
}

/// The name of the kind of window. `tests/life.rs` looks for it.
const END_WINDOW: &str = "TeseractCore";

fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain([0]).collect()
}

fn run_window() {
    let name = wide(END_WINDOW);
    // SAFETY: `WNDCLASSW` may be all zeros. The texts live until the calls return, and the window function has the
    // right shape. The window belongs to this thread, which passes its messages on until the program ends.
    unsafe {
        let module = GetModuleHandleW(ptr::null());
        let class = WNDCLASSW {
            lpfnWndProc: Some(on_message),
            hInstance: module,
            lpszClassName: name.as_ptr(),
            ..std::mem::zeroed()
        };
        if RegisterClassW(&raw const class) == 0 {
            return;
        }
        // An ordinary window: those that can only get messages are not told about the end of the session.
        let window = CreateWindowExW(
            0,
            name.as_ptr(),
            name.as_ptr(),
            WS_OVERLAPPED,
            0,
            0,
            0,
            0,
            ptr::null_mut(),
            ptr::null_mut(),
            module,
            ptr::null(),
        );
        if window.is_null() {
            return;
        }
        let mut message: MSG = std::mem::zeroed();
        while GetMessageW(&raw mut message, ptr::null_mut(), 0, 0) > 0 {
            DispatchMessageW(&raw const message);
        }
    }
}

unsafe extern "system" fn on_message(window: HWND, message: u32, wide: WPARAM, long: LPARAM) -> LRESULT {
    match message {
        // Yes, the session may end.
        WM_QUERYENDSESSION => 1,
        WM_ENDSESSION if wide != 0 => {
            end_and_wait();
            0
        }
        // SAFETY: passes on exactly what Windows gave.
        _ => unsafe { DefWindowProcW(window, message, wide, long) },
    }
}

/// Says that everything is saved. Windows need not wait any longer.
pub(crate) fn said_goodbye() {
    *lock(&DONE) = true;
    CHANGED.notify_all();
}
