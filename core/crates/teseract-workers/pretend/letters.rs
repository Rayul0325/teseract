//! How Java reads the file it is started with. Also for the stand-in of the crate `teseract`.

/// Java on Windows reads the letters of the language Windows is set to.
#[cfg(windows)]
#[expect(unsafe_code, reason = "only Windows itself knows the letters of its language")]
pub(crate) fn decode(bytes: &[u8]) -> String {
    use windows_sys::Win32::Globalization::{CP_ACP, MultiByteToWideChar};
    let length = i32::try_from(bytes.len()).unwrap_or(0);
    // No byte becomes more than one unit.
    let mut text = vec![0_u16; bytes.len()];
    // SAFETY: both lengths are those of the buffers.
    let used = unsafe { MultiByteToWideChar(CP_ACP, 0, bytes.as_ptr(), length, text.as_mut_ptr(), length) };
    String::from_utf16_lossy(&text[..usize::try_from(used).unwrap_or(0)])
}

#[cfg(not(windows))]
pub(crate) fn decode(bytes: &[u8]) -> String {
    String::from_utf8_lossy(bytes).into_owned()
}
