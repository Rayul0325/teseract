//! Files that only the user the core runs as can read: `key` and `game-profiles.json`. Also which file a path
//! leads to, because the standard library cannot tell on Windows, and `unsafe` code belongs here.

use std::fs::File;
use std::io;
use std::path::Path;

/// Makes a new file with mode 0600.
#[cfg(unix)]
pub(crate) fn create_new(path: &Path) -> io::Result<File> {
    use std::os::unix::fs::OpenOptionsExt;
    std::fs::OpenOptions::new().read(true).write(true).create_new(true).mode(0o600).open(path)
}

/// Makes a new file whose access list has one entry: this user.
#[cfg(windows)]
pub(crate) fn create_new(path: &Path) -> io::Result<File> {
    windows::create_new(path)
}

/// The disk of an open file and its number there. Two paths with the same answer lead to the same file.
#[cfg(unix)]
pub(crate) fn identity(file: &File) -> io::Result<(u64, u64)> {
    use std::os::unix::fs::MetadataExt;
    let data = file.metadata()?;
    Ok((data.dev(), data.ino()))
}

#[cfg(windows)]
pub(crate) fn identity(file: &File) -> io::Result<(u64, u64)> {
    windows::identity(file)
}

/// The only `unsafe` code of this crate. The standard library cannot give a file an access list, and giving it
/// one after it was made would leave a moment in which others can open it. So the file is made with a direct
/// call to Windows that takes the list along.
#[cfg(windows)]
#[allow(unsafe_code)]
mod windows {
    use std::ffi::c_void;
    use std::fs::File;
    use std::io;
    use std::os::windows::ffi::OsStrExt;
    use std::os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle};
    use std::path::Path;
    use std::ptr::null_mut;

    use windows_sys::Win32::Foundation::{GENERIC_READ, GENERIC_WRITE, INVALID_HANDLE_VALUE, LocalFree};
    use windows_sys::Win32::Security::Authorization::{
        ConvertSidToStringSidW, ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1,
    };
    use windows_sys::Win32::Security::{
        GetTokenInformation, SECURITY_ATTRIBUTES, TOKEN_QUERY, TOKEN_USER, TokenUser,
    };
    use windows_sys::Win32::Storage::FileSystem::{
        BY_HANDLE_FILE_INFORMATION, CREATE_NEW, CreateFileW, FILE_ATTRIBUTE_NORMAL, FILE_SHARE_DELETE,
        FILE_SHARE_READ, FILE_SHARE_WRITE, GetFileInformationByHandle,
    };
    use windows_sys::Win32::System::Threading::{GetCurrentProcess, OpenProcessToken};

    /// Memory that Windows gave us and wants back through `LocalFree`.
    struct Local(*mut c_void);

    impl Drop for Local {
        fn drop(&mut self) {
            // SAFETY: the pointer came from a Windows call that documents LocalFree, and is freed only here.
            unsafe { LocalFree(self.0) };
        }
    }

    const fn check(result: i32) -> Result<(), ()> {
        if result == 0 { Err(()) } else { Ok(()) }
    }

    pub(super) fn create_new(path: &Path) -> io::Result<File> {
        let last = |()| io::Error::last_os_error();
        // D:P = an access list that takes nothing from the folder. FA = everything, for this user.
        let list: Vec<u16> =
            format!("D:P(A;;FA;;;{})", user_id()?).encode_utf16().chain(std::iter::once(0)).collect();
        let mut descriptor = null_mut();
        // SAFETY: `list` ends with a zero and outlives the call; `descriptor` is a valid place for the result.
        check(unsafe {
            ConvertStringSecurityDescriptorToSecurityDescriptorW(
                list.as_ptr(),
                SDDL_REVISION_1,
                &mut descriptor,
                null_mut(),
            )
        })
        .map_err(last)?;
        let descriptor = Local(descriptor);
        let attributes = SECURITY_ATTRIBUTES {
            nLength: size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: descriptor.0,
            bInheritHandle: 0,
        };
        let path: Vec<u16> = path.as_os_str().encode_wide().chain(std::iter::once(0)).collect();
        // SAFETY: `path` ends with a zero; `attributes` and the descriptor in it live until after the call.
        let handle = unsafe {
            CreateFileW(
                path.as_ptr(),
                GENERIC_READ | GENERIC_WRITE,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                &attributes,
                CREATE_NEW,
                FILE_ATTRIBUTE_NORMAL,
                null_mut(),
            )
        };
        if handle == INVALID_HANDLE_VALUE {
            return Err(io::Error::last_os_error());
        }
        // SAFETY: the handle was just opened, is valid, and nobody else owns it.
        Ok(File::from(unsafe { OwnedHandle::from_raw_handle(handle) }))
    }

    pub(super) fn identity(file: &File) -> io::Result<(u64, u64)> {
        let mut data = BY_HANDLE_FILE_INFORMATION::default();
        // SAFETY: the handle is open as long as `file`; `data` is a valid place for the result.
        check(unsafe { GetFileInformationByHandle(file.as_raw_handle(), &mut data) })
            .map_err(|()| io::Error::last_os_error())?;
        let number = u64::from(data.nFileIndexHigh) << 32 | u64::from(data.nFileIndexLow);
        Ok((u64::from(data.dwVolumeSerialNumber), number))
    }

    /// The id of the user this program runs as, such as `S-1-5-21-...`.
    fn user_id() -> io::Result<String> {
        let last = |()| io::Error::last_os_error();
        let mut token = null_mut();
        // SAFETY: GetCurrentProcess always works; `token` is a valid place for the result.
        check(unsafe { OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) }).map_err(last)?;
        // SAFETY: the handle was just opened, is valid, and nobody else owns it. Closed at the end.
        let _token = unsafe { OwnedHandle::from_raw_handle(token) };
        // More than a user entry can take (its id is at most 68 bytes), and aligned for it.
        let mut buffer = [0u64; 32];
        let mut length = 0;
        // SAFETY: the buffer is as large as we say.
        check(unsafe {
            GetTokenInformation(
                token,
                TokenUser,
                buffer.as_mut_ptr().cast(),
                size_of_val(&buffer) as u32,
                &mut length,
            )
        })
        .map_err(last)?;
        // SAFETY: the call above filled the buffer with a TOKEN_USER whose id points into the same buffer.
        let id = unsafe { (*buffer.as_ptr().cast::<TOKEN_USER>()).User.Sid };
        let mut text = null_mut();
        // SAFETY: `id` is valid as long as the buffer; `text` is a valid place for the result.
        check(unsafe { ConvertSidToStringSidW(id, &mut text) }).map_err(last)?;
        let _free = Local(text.cast());
        // SAFETY: Windows returned text that ends with a zero.
        let units: Vec<u16> =
            (0..).map(|at| unsafe { *text.add(at) }).take_while(|&unit| unit != 0).collect();
        String::from_utf16(&units).map_err(io::Error::other)
    }
}
