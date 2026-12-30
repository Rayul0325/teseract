#![allow(unsafe_code)]

use std::io;
use std::mem::MaybeUninit;
use std::process::{Child, Command, Stdio};
use std::ptr;
use std::thread;

use teseract_core::start;

/// What the system says about its language, such as `ko-KR` or `en_US.UTF-8`.
///
/// Programs with windows on a Mac get no `LANG`, and the game is one. So the Mac is asked itself.
pub(crate) fn language() -> Option<String> {
    if cfg!(target_os = "macos")
        && let Some(first) = first_language_of_mac()
    {
        return Some(first);
    }
    ["LC_ALL", "LC_MESSAGES", "LANG"]
        .iter()
        .filter_map(|name| std::env::var(name).ok())
        .find(|value| !value.is_empty())
}

fn first_language_of_mac() -> Option<String> {
    let mut ask = Command::new("/usr/bin/defaults");
    let answer = start::output(ask.args(["read", "-g", "AppleLanguages"])).ok()?;
    first_in_list(&String::from_utf8_lossy(&answer.stdout))
}

/// The first of `(\n    "ko-KR",\n    en\n)`.
fn first_in_list(text: &str) -> Option<String> {
    let mut words =
        text.split(|letter: char| !letter.is_ascii_alphanumeric() && letter != '-' && letter != '_');
    words.find(|word| !word.is_empty()).map(str::to_owned)
}

/// Starts a program that keeps nothing of ours. It calls [`leave_session`] itself as the first thing.
pub(crate) fn start_apart(command: &mut Command) -> io::Result<Child> {
    start::spawn(command.current_dir("/").stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()))
}

/// Begins a session of its own: no terminal, no group that a launcher could end as a whole, no `SIGHUP`.
pub(crate) fn leave_session() {
    // SAFETY: takes nothing and only changes to which session this process belongs. It fails if this process leads a
    // group already; then it is apart anyway.
    unsafe { libc::setsid() };
}

/// Calls `end` once when the system or somebody asks the program to end. Call it before any other thread is
/// started: threads take over which signals they leave to others.
pub(crate) fn watch_for_end(end: impl FnOnce() + Send + 'static) -> io::Result<()> {
    let mut signals = MaybeUninit::<libc::sigset_t>::uninit();
    // SAFETY: `sigemptyset` fills in the whole set before anything reads it, and the pointers are valid for the calls.
    // Blocking these signals in this thread, and so in all threads made later, has them wait for `sigwait` below.
    // `std::process::Command` gives programs that are started an empty mask again.
    let signals = unsafe {
        libc::sigemptyset(signals.as_mut_ptr());
        for signal in [libc::SIGTERM, libc::SIGINT, libc::SIGHUP, libc::SIGQUIT] {
            libc::sigaddset(signals.as_mut_ptr(), signal);
        }
        if libc::pthread_sigmask(libc::SIG_BLOCK, signals.as_ptr(), ptr::null_mut()) != 0 {
            return Err(io::Error::last_os_error());
        }
        signals.assume_init()
    };
    thread::Builder::new().name("signals".to_owned()).spawn(move || {
        let mut which = 0;
        // SAFETY: both pointers are to values that live through the call.
        while unsafe { libc::sigwait(&raw const signals, &raw mut which) } != 0 {}
        end();
    })?;
    Ok(())
}

/// Nobody waits here: the system looks at whether the program is gone.
pub(crate) const fn said_goodbye() {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_first_language_counts() {
        assert_eq!(first_in_list("(\n    \"ko-KR\",\n    \"en-KR\"\n)\n").as_deref(), Some("ko-KR"));
        assert_eq!(first_in_list("(\n    en,\n    ko\n)\n").as_deref(), Some("en"));
        assert_eq!(first_in_list(""), None);
    }
}
