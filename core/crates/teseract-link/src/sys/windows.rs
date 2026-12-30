//! Windows: a named pipe and a mapped file. The only place with `unsafe`.
//!
//! Why it is needed: the standard library can neither make a pipe, nor limit who may open it, nor
//! read and write one at the same time, and mapping a file is a promise about other programs that Rust cannot
//! check. Every call below is a plain system call with buffers that outlive it.
//!
//! Reading and writing at the same time: Windows lets only one call at a time through a handle opened in
//! the simple way, so a waiting read would hold up every write. All handles here are opened
//! "overlapped": each call gets its own event and may overlap with others.
#![allow(unsafe_code)]

use std::ffi::c_void;
use std::fs::{self, File, OpenOptions};
use std::io;
use std::os::windows::fs::OpenOptionsExt;
use std::os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle};
use std::path::Path;
use std::ptr::{null, null_mut};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use teseract_core::Uuid;
use windows_sys::Win32::Foundation::{
    ERROR_BROKEN_PIPE, ERROR_IO_PENDING, ERROR_NO_DATA, ERROR_PIPE_BUSY, ERROR_PIPE_CONNECTED, HANDLE,
    INVALID_HANDLE_VALUE, LocalFree, WAIT_OBJECT_0,
};
use windows_sys::Win32::Security::Authorization::{
    ConvertSidToStringSidW, ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1,
};
use windows_sys::Win32::Security::{
    GetTokenInformation, PSECURITY_DESCRIPTOR, SECURITY_ATTRIBUTES, TOKEN_QUERY, TOKEN_USER, TokenUser,
};
use windows_sys::Win32::Storage::FileSystem::{
    FILE_FLAG_FIRST_PIPE_INSTANCE, FILE_FLAG_OVERLAPPED, PIPE_ACCESS_DUPLEX, ReadFile,
    SECURITY_IDENTIFICATION, WriteFile,
};
use windows_sys::Win32::System::IO::{CancelIoEx, GetOverlappedResult, OVERLAPPED};
use windows_sys::Win32::System::Memory::{
    CreateFileMappingW, FILE_MAP_READ, FILE_MAP_WRITE, MEMORY_MAPPED_VIEW_ADDRESS, MapViewOfFile,
    PAGE_READWRITE, UnmapViewOfFile,
};
use windows_sys::Win32::System::Pipes::{
    ConnectNamedPipe, CreateNamedPipeW, PIPE_READMODE_BYTE, PIPE_REJECT_REMOTE_CLIENTS, PIPE_TYPE_BYTE,
    PIPE_UNLIMITED_INSTANCES, PIPE_WAIT,
};
use windows_sys::Win32::System::Threading::{
    CreateEventW, GetCurrentProcess, INFINITE, OpenProcessToken, SetEvent, WaitForMultipleObjects,
};
use windows_sys::core::BOOL;

use crate::{LinkError, lock};

/// What Windows keeps for each direction of a pipe.
const PIPE_BUFFER: u32 = 256 << 10;

/// The folder is inside the user's own folder, and Windows passes its rights on.
pub(crate) fn make_private(dir: &Path, _probe: Option<&File>) -> io::Result<()> {
    fs::create_dir_all(dir)
}

fn check(ok: BOOL) -> io::Result<()> {
    if ok == 0 { Err(io::Error::last_os_error()) } else { Ok(()) }
}

fn code(error: &io::Error) -> u32 {
    error.raw_os_error().unwrap_or_default().cast_unsigned()
}

fn raw(handle: &OwnedHandle) -> HANDLE {
    handle.as_raw_handle()
}

/// Takes over a handle a system call just returned.
fn own(handle: HANDLE) -> io::Result<OwnedHandle> {
    if handle.is_null() || handle == INVALID_HANDLE_VALUE {
        return Err(io::Error::last_os_error());
    }
    // SAFETY: it is open, and nobody else has it.
    Ok(unsafe { OwnedHandle::from_raw_handle(handle) })
}

/// A flag that threads can wait for. Stays set.
fn new_event() -> io::Result<OwnedHandle> {
    // SAFETY: no pointers are passed.
    own(unsafe { CreateEventW(null(), 1, 0, null()) })
}

fn set_event(event: &OwnedHandle) {
    // SAFETY: the event is open. It cannot fail for an event of our own.
    unsafe { SetEvent(raw(event)) };
}

enum Done {
    Bytes(usize),
    Stopped,
    TimedOut,
}

/// Starts one overlapped call and waits until it is done, `stop` is set, or the time is up.
fn overlapped(
    handle: &OwnedHandle,
    stop: &OwnedHandle,
    time: Option<Duration>,
    start: impl FnOnce(HANDLE, *mut OVERLAPPED) -> BOOL,
) -> io::Result<Done> {
    let event = new_event()?;
    // `Default` of these plain system types is all zeros.
    let mut state = OVERLAPPED { hEvent: raw(&event), ..Default::default() };
    if start(raw(handle), &raw mut state) == 0 {
        let error = io::Error::last_os_error();
        if code(&error) != ERROR_IO_PENDING {
            return Err(error);
        }
    }
    let both = [raw(&event), raw(stop)];
    let millis = time.map_or(INFINITE, |time| {
        u32::try_from(time.as_millis()).unwrap_or(INFINITE - 1).clamp(1, INFINITE - 1)
    });
    // SAFETY: two open handles.
    let why = unsafe { WaitForMultipleObjects(2, both.as_ptr(), 0, millis) };
    if why != WAIT_OBJECT_0 {
        // SAFETY: `state` belongs to a call on this handle. If it is already done, nothing happens.
        unsafe { CancelIoEx(raw(handle), &raw const state) };
    }
    let mut bytes = 0;
    // SAFETY: `state` is the one of the call above. Waiting to the very end (the last argument) means that the
    // system no longer uses `state` or the caller's buffer when this function returns.
    let result = check(unsafe { GetOverlappedResult(raw(handle), &raw const state, &raw mut bytes, 1) });
    match result {
        Ok(()) => Ok(Done::Bytes(bytes as usize)),
        Err(_) if why == WAIT_OBJECT_0 + 1 => Ok(Done::Stopped),
        Err(_) if why != WAIT_OBJECT_0 => Ok(Done::TimedOut),
        Err(error) => Err(error),
    }
}

/// Lets in this user and nobody else.
struct OnlyMe(PSECURITY_DESCRIPTOR);

// SAFETY: a block of memory that nobody changes until it is freed in `drop`.
unsafe impl Send for OnlyMe {}
// SAFETY: as above.
unsafe impl Sync for OnlyMe {}

impl OnlyMe {
    fn new() -> io::Result<Self> {
        let mut token = null_mut();
        // SAFETY: the handle of the running program always works, and `token` has room for the answer.
        check(unsafe { OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &raw mut token) })?;
        let token = own(token)?;
        // A TOKEN_USER followed by the id it points to. 8-byte steps keep it aligned.
        let mut user = [0_u64; 32];
        let mut used = 0;
        // SAFETY: the size given is the size of `user`.
        check(unsafe {
            GetTokenInformation(
                raw(&token),
                TokenUser,
                user.as_mut_ptr().cast(),
                size_of_val(&user) as u32,
                &raw mut used,
            )
        })?;
        let mut text = null_mut();
        // SAFETY: the call above filled `user` with a TOKEN_USER, whose id points into `user` too.
        check(unsafe {
            ConvertSidToStringSidW((*user.as_ptr().cast::<TOKEN_USER>()).User.Sid, &raw mut text)
        })?;
        // SAFETY: a text that ends with 0, made by the call above, and freed once.
        let id = unsafe {
            let len = (0..).take_while(|&i| *text.add(i) != 0).count();
            let id = String::from_utf16_lossy(std::slice::from_raw_parts(text, len));
            LocalFree(text.cast());
            id
        };
        // P: take nothing over from elsewhere. One entry: everything (GA) is allowed (A) for this user.
        let rule = wide(&format!("D:P(A;;GA;;;{id})"));
        let mut descriptor = null_mut();
        // SAFETY: `rule` ends with 0 and `descriptor` has room for the answer.
        check(unsafe {
            ConvertStringSecurityDescriptorToSecurityDescriptorW(
                rule.as_ptr(),
                SDDL_REVISION_1,
                &raw mut descriptor,
                null_mut(),
            )
        })?;
        Ok(Self(descriptor))
    }
}

impl Drop for OnlyMe {
    fn drop(&mut self) {
        // SAFETY: made by the system for us to free, once.
        unsafe { LocalFree(self.0) };
    }
}

fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain([0]).collect()
}

pub(crate) struct Listener {
    name: String,
    only_me: OnlyMe,
    /// The end the next game will get. There is always one, so a game never finds nothing.
    waiting: Mutex<OwnedHandle>,
    stop: OwnedHandle,
}

impl Listener {
    pub(crate) fn bind(_dir: &Path) -> io::Result<Self> {
        // A new name each time: nobody can take it first and pretend to be the core.
        let name = format!(r"\\.\pipe\teseract-{}", Uuid::new_v4().simple());
        let only_me = OnlyMe::new()?;
        let waiting = Mutex::new(Self::end(&name, &only_me, true)?);
        Ok(Self { name, only_me, waiting, stop: new_event()? })
    }

    pub(crate) fn address(&self) -> String {
        self.name.clone()
    }

    pub(crate) fn clear_leftover(_address: &str) {}

    /// A pipe has no file that could go or be replaced.
    pub(crate) const fn is_in_place(&self) -> bool {
        true
    }

    fn end(name: &str, only_me: &OnlyMe, first: bool) -> io::Result<OwnedHandle> {
        let name = wide(name);
        let rights = SECURITY_ATTRIBUTES {
            nLength: size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: only_me.0,
            bInheritHandle: 0,
        };
        // SAFETY: `name` ends with 0, and `rights` and what it points to live until the call is over.
        own(unsafe {
            CreateNamedPipeW(
                name.as_ptr(),
                PIPE_ACCESS_DUPLEX
                    | FILE_FLAG_OVERLAPPED
                    | if first { FILE_FLAG_FIRST_PIPE_INSTANCE } else { 0 },
                PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS,
                PIPE_UNLIMITED_INSTANCES,
                PIPE_BUFFER,
                PIPE_BUFFER,
                0,
                &raw const rights,
            )
        })
    }

    pub(crate) fn accept(&self) -> Result<Stream, LinkError> {
        let mut waiting = lock(&self.waiting);
        let came = overlapped(&waiting, &self.stop, None, |pipe, state| {
            // SAFETY: an open pipe, and a state that `overlapped` keeps until the call is over.
            unsafe { ConnectNamedPipe(pipe, state) }
        });
        match came {
            Ok(Done::Bytes(_)) => {}
            Ok(Done::Stopped | Done::TimedOut) => return Err(LinkError::Closed),
            // The second one: it came, wrote something, and is gone already. What it wrote can still be read.
            Err(error) if matches!(code(&error), ERROR_PIPE_CONNECTED | ERROR_NO_DATA) => {}
            Err(error) => return Err(error.into()),
        }
        let next = Self::end(&self.name, &self.only_me, false)?;
        Ok(Stream::new(std::mem::replace(&mut *waiting, next))?)
    }

    pub(crate) fn stop(&self) {
        set_event(&self.stop);
    }
}

pub(crate) struct Stream {
    /// Empty once closed. A call that is still running keeps the handle open until it ends.
    pipe: Mutex<Option<Arc<OwnedHandle>>>,
    stop: OwnedHandle,
    time: Mutex<Option<Duration>>,
}

impl Stream {
    fn new(pipe: OwnedHandle) -> io::Result<Self> {
        Ok(Self { pipe: Mutex::new(Some(Arc::new(pipe))), stop: new_event()?, time: Mutex::new(None) })
    }

    pub(crate) fn connect(address: &str) -> io::Result<Self> {
        let until = Instant::now() + Duration::from_secs(2);
        loop {
            let opened = OpenOptions::new()
                .read(true)
                .write(true)
                .custom_flags(FILE_FLAG_OVERLAPPED)
                // The other end may learn who we are, but not act in our name.
                .security_qos_flags(SECURITY_IDENTIFICATION)
                .open(address);
            match opened {
                Ok(file) => return Self::new(file.into()),
                // The core is just making the next end.
                Err(error) if code(&error) == ERROR_PIPE_BUSY && Instant::now() < until => {
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => return Err(error),
            }
        }
    }

    fn call(&self, start: impl FnOnce(HANDLE, *mut OVERLAPPED) -> BOOL) -> io::Result<usize> {
        let pipe = lock(&self.pipe).clone().ok_or(io::ErrorKind::BrokenPipe)?;
        let time = *lock(&self.time);
        match overlapped(&pipe, &self.stop, time, start)? {
            Done::Bytes(bytes) => Ok(bytes),
            Done::Stopped => Err(io::ErrorKind::BrokenPipe.into()),
            Done::TimedOut => Err(io::ErrorKind::TimedOut.into()),
        }
    }

    pub(crate) fn read(&self, into: &mut [u8]) -> io::Result<usize> {
        let size = u32::try_from(into.len()).unwrap_or(u32::MAX);
        // SAFETY: `into` has `size` bytes, and `overlapped` returns only when the system is done with it.
        match self.call(|pipe, state| unsafe { ReadFile(pipe, into.as_mut_ptr(), size, null_mut(), state) }) {
            Err(error) if code(&error) == ERROR_BROKEN_PIPE => Ok(0),
            other => other,
        }
    }

    pub(crate) fn write(&self, from: &[u8]) -> io::Result<usize> {
        let size = u32::try_from(from.len()).unwrap_or(u32::MAX);
        // SAFETY: as in `read`.
        match self.call(|pipe, state| unsafe { WriteFile(pipe, from.as_ptr(), size, null_mut(), state) }) {
            Err(error) if code(&error) == ERROR_NO_DATA => Err(io::ErrorKind::BrokenPipe.into()),
            other => other,
        }
    }

    pub(crate) fn set_timeout(&self, time: Option<Duration>) -> io::Result<()> {
        *lock(&self.time) = time;
        Ok(())
    }

    pub(crate) fn close(&self) {
        set_event(&self.stop);
        lock(&self.pipe).take();
    }
}

/// The picture file, mapped into memory on both sides. Windows does not promise that reading the file sees what
/// the other side changed in its mapping. It does promise that two mappings see the same, and
/// that a mapped file can be neither cut short nor deleted.
pub(crate) struct SharedFile {
    start: MEMORY_MAPPED_VIEW_ADDRESS,
    len: u64,
    _file: File,
}

// SAFETY: the mapping stays until `drop`. Two programs share these bytes in any case; whose turn it is
// follows from the messages (a slot belongs to one side at a time).
unsafe impl Send for SharedFile {}
// SAFETY: as above.
unsafe impl Sync for SharedFile {}

impl SharedFile {
    pub(crate) fn new(file: File, len: u64) -> io::Result<Self> {
        if file.metadata()?.len() < len {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        let size = usize::try_from(len).map_err(io::Error::other)?;
        // SAFETY: an open file, no name, the size of the file itself.
        let mapping =
            own(unsafe { CreateFileMappingW(file.as_raw_handle(), null(), PAGE_READWRITE, 0, 0, null()) })?;
        // SAFETY: an open mapping of at least `size` bytes. The view keeps the mapping alive by itself.
        let start = unsafe { MapViewOfFile(raw(&mapping), FILE_MAP_READ | FILE_MAP_WRITE, 0, 0, size) };
        if start.Value.is_null() {
            return Err(io::Error::last_os_error());
        }
        Ok(Self { start, len, _file: file })
    }

    /// The place `at`, if `len` bytes fit after it.
    fn place(&self, at: u64, len: usize) -> io::Result<*mut c_void> {
        if at.checked_add(len as u64).is_none_or(|end| end > self.len) {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        // SAFETY: inside the view, as just checked.
        Ok(unsafe { self.start.Value.byte_add(at as usize) })
    }

    pub(crate) fn read(&self, at: u64, into: &mut [u8]) -> io::Result<()> {
        let from = self.place(at, into.len())?;
        // SAFETY: `place` checked the range, and `into` is our own memory. If the other program breaks the
        // rules and writes meanwhile, the picture is mixed, nothing else: they are plain bytes.
        unsafe { std::ptr::copy_nonoverlapping(from.cast_const().cast(), into.as_mut_ptr(), into.len()) };
        Ok(())
    }

    pub(crate) fn write(&self, at: u64, from: &[u8]) -> io::Result<()> {
        let to = self.place(at, from.len())?;
        // SAFETY: as in `read`.
        unsafe { std::ptr::copy_nonoverlapping(from.as_ptr(), to.cast(), from.len()) };
        Ok(())
    }
}

impl Drop for SharedFile {
    fn drop(&mut self) {
        // SAFETY: the view was mapped in `new` and is unmapped once.
        unsafe { UnmapViewOfFile(self.start) };
    }
}
