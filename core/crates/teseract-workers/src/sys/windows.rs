//! Windows. The only place with `unsafe`.
//!
//! Why it is needed: a game must end with the core, however the core ends. Windows does that for programs in a
//! "job" when the last handle of the job is closed, and closes the handles of a program that is gone. The standard
//! library knows no jobs. Putting a program into one after its start leaves a moment in which the core
//! could die and the game live on, so the program is started right inside the job, which takes a direct call.
//! Free memory and the letters Java understands have no function in the standard library either.
//! Every call below is a plain system call with buffers that outlive it.
#![allow(unsafe_code)]

use std::collections::BTreeMap;
use std::ffi::{OsStr, OsString, c_void};
use std::fs::File;
use std::io::{self, PipeReader, pipe};
use std::os::windows::ffi::OsStrExt;
use std::os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle};
use std::ptr::{null, null_mut};
use std::time::Duration;

use windows_sys::Win32::Foundation::{
    HANDLE, HANDLE_FLAG_INHERIT, INVALID_HANDLE_VALUE, SetHandleInformation, WAIT_OBJECT_0,
};
use windows_sys::Win32::Globalization::{CP_ACP, CP_UTF8, GetACP, WC_NO_BEST_FIT_CHARS, WideCharToMultiByte};
use windows_sys::Win32::System::JobObjects::{
    CreateJobObjectW, JOB_OBJECT_LIMIT_DIE_ON_UNHANDLED_EXCEPTION, JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE,
    JOBOBJECT_BASIC_ACCOUNTING_INFORMATION, JOBOBJECT_EXTENDED_LIMIT_INFORMATION,
    JobObjectBasicAccountingInformation, JobObjectExtendedLimitInformation, QueryInformationJobObject,
    SetInformationJobObject, TerminateJobObject,
};
use windows_sys::Win32::System::SystemInformation::{GlobalMemoryStatusEx, MEMORYSTATUSEX};
use windows_sys::Win32::System::Threading::{
    BELOW_NORMAL_PRIORITY_CLASS, CREATE_NEW_PROCESS_GROUP, CREATE_NO_WINDOW, CREATE_UNICODE_ENVIRONMENT,
    CreateProcessW, DeleteProcThreadAttributeList, EXTENDED_STARTUPINFO_PRESENT, GetExitCodeProcess,
    INFINITE, InitializeProcThreadAttributeList, PROC_THREAD_ATTRIBUTE_HANDLE_LIST,
    PROC_THREAD_ATTRIBUTE_JOB_LIST, PROCESS_INFORMATION, STARTF_USESTDHANDLES, STARTUPINFOEXW,
    UpdateProcThreadAttribute, WaitForSingleObject,
};
use windows_sys::core::BOOL;

use teseract_core::start;

use super::Start;
use crate::plan::Measured;

fn check(ok: BOOL) -> io::Result<()> {
    if ok == 0 { Err(io::Error::last_os_error()) } else { Ok(()) }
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

/// Ends with 0, as Windows wants it. Fails if there is a 0 inside.
fn wide(text: &OsStr) -> io::Result<Vec<u16>> {
    let mut wide: Vec<u16> = text.encode_wide().collect();
    if wide.contains(&0) {
        return Err(io::ErrorKind::InvalidInput.into());
    }
    wide.push(0);
    Ok(wide)
}

/// A job that ends its programs when its handle is closed. The handle is not passed on to any program, so only
/// the core has it.
fn new_job() -> io::Result<OwnedHandle> {
    // SAFETY: no pointers are passed.
    let job = own(unsafe { CreateJobObjectW(null(), null()) })?;
    let mut limits = JOBOBJECT_EXTENDED_LIMIT_INFORMATION::default();
    // The second one: a crash shows no message of Windows on the screen.
    limits.BasicLimitInformation.LimitFlags =
        JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_DIE_ON_UNHANDLED_EXCEPTION;
    // SAFETY: the open job, and a structure of the kind and size that is named.
    check(unsafe {
        SetInformationJobObject(
            raw(&job),
            JobObjectExtendedLimitInformation,
            (&raw const limits).cast(),
            size_of_val(&limits) as u32,
        )
    })?;
    Ok(job)
}

/// The list of extra wishes for a new program.
struct Wishes {
    /// 8-byte steps keep it aligned.
    list: Vec<u64>,
}

impl Wishes {
    fn new(count: u32) -> io::Result<Self> {
        let mut size = 0;
        // SAFETY: asks only for the size. It always "fails", as documented.
        unsafe { InitializeProcThreadAttributeList(null_mut(), count, 0, &raw mut size) };
        let mut list = vec![0_u64; size.div_ceil(8).max(1)];
        // SAFETY: `list` has at least `size` bytes.
        check(unsafe {
            InitializeProcThreadAttributeList(list.as_mut_ptr().cast(), count, 0, &raw mut size)
        })?;
        Ok(Self { list })
    }

    /// `handles` must stay where it is until the program was started.
    fn add(&mut self, kind: u32, handles: &[HANDLE]) -> io::Result<()> {
        // SAFETY: the list was made for enough entries, and the size is that of `handles`.
        check(unsafe {
            UpdateProcThreadAttribute(
                self.list.as_mut_ptr().cast(),
                0,
                kind as usize,
                handles.as_ptr().cast(),
                size_of_val(handles),
                null_mut(),
                null(),
            )
        })
    }
}

impl Drop for Wishes {
    fn drop(&mut self) {
        // SAFETY: made by `new`, and freed once.
        unsafe { DeleteProcThreadAttributeList(self.list.as_mut_ptr().cast()) };
    }
}

/// `NAME=value`, each ending with 0, in order, and one more 0.
fn environment(start: &Start<'_>) -> io::Result<Vec<u16>> {
    // Windows sees no difference between `Path` and `PATH`.
    let same = |name: &OsStr| name.to_string_lossy().to_uppercase();
    let mut all: BTreeMap<String, (OsString, OsString)> =
        std::env::vars_os().map(|(name, value)| (same(&name), (name, value))).collect();
    for name in &start.unset {
        all.remove(&same(name));
    }
    let mut block = Vec::new();
    for (name, value) in all.values() {
        let mut entry = name.clone();
        entry.push("=");
        entry.push(value);
        block.extend(wide(&entry)?);
    }
    block.push(0);
    Ok(block)
}

/// A running game.
pub(crate) struct Process {
    job: OwnedHandle,
    process: OwnedHandle,
}

impl Process {
    /// Starts it without any window, and gives what it prints.
    pub(crate) fn start(start: &Start<'_>) -> io::Result<(Self, PipeReader)> {
        let job = new_job()?;
        // Until the ends for the game are closed again: other programs that start would get them too, and the log of this
        // game would stay open as long as they live.
        let _turn = start::turn();
        let (output, print) = pipe()?;
        let print = OwnedHandle::from(print);
        let nothing = OwnedHandle::from(File::open("NUL")?);
        for handle in [&print, &nothing] {
            // SAFETY: an open handle of our own.
            check(unsafe { SetHandleInformation(raw(handle), HANDLE_FLAG_INHERIT, HANDLE_FLAG_INHERIT) })?;
        }
        let (jobs, passed_on) = ([raw(&job)], [raw(&nothing), raw(&print)]);
        let mut wishes = Wishes::new(2)?;
        wishes.add(PROC_THREAD_ATTRIBUTE_JOB_LIST, &jobs)?;
        wishes.add(PROC_THREAD_ATTRIBUTE_HANDLE_LIST, &passed_on)?;
        let mut info = STARTUPINFOEXW::default();
        info.StartupInfo.cb = size_of::<STARTUPINFOEXW>() as u32;
        info.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
        info.StartupInfo.hStdInput = raw(&nothing);
        info.StartupInfo.hStdOutput = raw(&print);
        info.StartupInfo.hStdError = raw(&print);
        info.lpAttributeList = wishes.list.as_mut_ptr().cast();

        let program = wide(start.program.as_os_str())?;
        // No file name on Windows has quotes in it.
        let mut command = OsString::from("\"");
        command.push(start.program);
        command.push("\" ");
        command.push(start.argument);
        let mut command = wide(&command)?;
        let folder = wide(start.folder.as_os_str())?;
        let environment = environment(start)?;
        let mut made = PROCESS_INFORMATION::default();
        // SAFETY: all texts end with 0 and, like the lists, live until the call is over. `command` may be changed
        // by the call. `info` has the size it says, and the flag for its longer form is set.
        check(unsafe {
            CreateProcessW(
                program.as_ptr(),
                command.as_mut_ptr(),
                null(),
                null(),
                1,
                CREATE_NO_WINDOW
                    | CREATE_NEW_PROCESS_GROUP
                    | CREATE_UNICODE_ENVIRONMENT
                    | EXTENDED_STARTUPINFO_PRESENT
                    // The user's own game and other programs go first.
                    | BELOW_NORMAL_PRIORITY_CLASS,
                environment.as_ptr().cast::<c_void>(),
                folder.as_ptr(),
                (&raw const info).cast(),
                &raw mut made,
            )
        })?;
        let _thread = own(made.hThread)?;
        Ok((Self { job, process: own(made.hProcess)? }, output))
    }

    /// Ends it at once, with everything it started.
    pub(crate) fn kill(&self) {
        // SAFETY: an open job of our own. If nothing runs in it, nothing happens.
        unsafe { TerminateJobObject(raw(&self.job), 1) };
    }

    /// How many programs of the job still run.
    fn programs(&self) -> u32 {
        let mut numbers = JOBOBJECT_BASIC_ACCOUNTING_INFORMATION::default();
        // SAFETY: the open job, and a structure of the kind and size that is named.
        let known = check(unsafe {
            QueryInformationJobObject(
                raw(&self.job),
                JobObjectBasicAccountingInformation,
                (&raw mut numbers).cast(),
                size_of_val(&numbers) as u32,
                null_mut(),
            )
        });
        if known.is_ok() { numbers.ActiveProcesses } else { 0 }
    }

    /// Waits until it has ended with everything it started, and gives its exit code.
    pub(crate) fn wait(&self) -> Option<i32> {
        // SAFETY: an open process.
        let why = unsafe { WaitForSingleObject(raw(&self.process), INFINITE) };
        let mut code = 0;
        // SAFETY: an open process, and room for the answer.
        let known = why == WAIT_OBJECT_0
            && check(unsafe { GetExitCodeProcess(raw(&self.process), &raw mut code) }).is_ok();
        // Whatever the game started and left behind. That takes a moment, in which it still has files open.
        self.kill();
        for _ in 0..200 {
            if self.programs() == 0 {
                break;
            }
            std::thread::sleep(Duration::from_millis(10));
        }
        known.then_some(code.cast_signed())
    }
}

/// Whether a program with this exit code broke by itself. Not if it ended in peace, and not if somebody ended it: the task
/// manager and the core leave a 1, Ctrl+C and the end of the session numbers of their own. Java ends with 1 too when it
/// crashes, but then it leaves a report.
pub(crate) const fn is_crash(code: i32) -> bool {
    const ENDED: i32 = 1;
    const CONTROL_C: i32 = 0xC000_013A_u32.cast_signed();
    const END_OF_SESSION: i32 = 0x4001_0004;
    !matches!(code, 0 | ENDED | CONTROL_C | END_OF_SESSION)
}

/// The program `java` reads its options in the letters of the language Windows is set to. Fails if one is not among
/// them. The user's own game could not have been started with such a path either.
pub(crate) fn encode(text: &str) -> io::Result<Vec<u8>> {
    // SAFETY: no pointers are passed.
    if text.is_ascii() || unsafe { GetACP() } == CP_UTF8 {
        return Ok(text.as_bytes().to_vec());
    }
    let from: Vec<u16> = text.encode_utf16().collect();
    let length = i32::try_from(from.len()).map_err(io::Error::other)?;
    // No letter takes more than two bytes in these.
    let mut bytes = vec![0_u8; from.len() * 2];
    let room = i32::try_from(bytes.len()).map_err(io::Error::other)?;
    let mut lost = 0;
    // SAFETY: both lengths are those of the buffers, and `lost` has room for the answer.
    let used = unsafe {
        WideCharToMultiByte(
            CP_ACP,
            WC_NO_BEST_FIT_CHARS,
            from.as_ptr(),
            length,
            bytes.as_mut_ptr(),
            room,
            null(),
            &raw mut lost,
        )
    };
    if used <= 0 {
        return Err(io::Error::last_os_error());
    }
    if lost != 0 {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "a letter that Java on this Windows cannot read",
        ));
    }
    bytes.truncate(usize::try_from(used).map_err(io::Error::other)?);
    Ok(bytes)
}

/// Memory a new program can have without pushing others to the disk.
pub(crate) fn memory() -> Option<Measured> {
    let mut status = MEMORYSTATUSEX { dwLength: size_of::<MEMORYSTATUSEX>() as u32, ..Default::default() };
    // SAFETY: a structure with its size filled in.
    check(unsafe { GlobalMemoryStatusEx(&raw mut status) }).ok()?;
    // What can still be promised to programs counts too: without room in the page file Windows refuses it.
    Some(Measured { free: status.ullAvailPhys.min(status.ullAvailPageFile), all: status.ullTotalPhys })
}
