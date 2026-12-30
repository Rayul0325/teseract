//! Getting ffmpeg once, when the computer has none that works.
//!
//! The file comes from a fixed address and must have a fixed SHA-256, so it does not matter who or what lies in
//! between. Downloading and unpacking are done by `curl` and `tar`, which Windows 10 and later, macOS and nearly
//! every Linux have. An own HTTPS client would make our program several times larger.

use std::fs::{self, File};
use std::io::{self, Read};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::thread;
use std::time::Duration;

use sha2::{Digest, Sha256};
use teseract_core::Error;

use crate::disk::Room;
use crate::process::{Broken, run_to_end};
use crate::stop::Stop;

/// One build of ffmpeg.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Build {
    /// The version, used in the name of the file we keep.
    pub version: String,
    /// Where the archive is.
    pub url: String,
    /// What it must be, in small letters.
    pub sha256: String,
    /// Its size in bytes.
    pub size: u64,
    /// The program inside of the archive.
    pub program: String,
    /// The size of the program. One of another size is damaged.
    pub program_size: u64,
}

impl Build {
    /// The build for this computer. `None` where we know of none, such as Linux on ARM.
    ///
    /// All four are plain GPL builds with x264 and x265. A Linux build by the maker of the Mac ones exists too, but
    /// it was made with `--enable-nonfree`, so it may not be passed on by anyone, and we do not use it.
    pub fn for_this_computer() -> Option<Self> {
        let (url, sha256, size, program, program_size) = match (std::env::consts::OS, std::env::consts::ARCH)
        {
            ("windows", "x86_64") => (
                "https://github.com/GyanD/codexffmpeg/releases/download/9.1/ffmpeg-9.1-essentials_build.zip",
                "b9bbbb3acece000cbeec994f856649354e52c773807841e78908374b24d658fd",
                119_467_219,
                "ffmpeg-9.1-essentials_build/bin/ffmpeg.exe",
                110_590_976,
            ),
            ("macos", "aarch64") => (
                "https://ffmpeg.martin-riedl.de/download/macos/arm64/1795207104_9.1/ffmpeg.zip",
                "1f66e9a690a7f1c9e60b012379f8869c11818d1797f45b21dbb2f2564ba61ae1",
                28_623_086,
                "ffmpeg",
                66_848_272,
            ),
            ("macos", "x86_64") => (
                "https://ffmpeg.martin-riedl.de/download/macos/amd64/1795212433_9.1/ffmpeg.zip",
                "35b3d82cccc2c1d644d49d15f5e57eb913a08ef68f798042c90eecec62c51f1e",
                34_064_287,
                "ffmpeg",
                95_329_264,
            ),
            // The last build of a month stays there for two years.
            ("linux", "x86_64") => (
                "https://github.com/FFmpeg-Builds/FFmpeg-Builds/releases/download/autobuild-2026-11-30-12-45/ffmpeg-n9.1-7-gb19b76de55-linux64-gpl-9.1.tar.xz",
                "1baa4ab43583a6c9882e7c7e61ed3bf16f8f09254c9a4265d616c30fe1fdf173",
                64_532_092,
                "ffmpeg-n9.1-7-gb19b76de55-linux64-gpl-9.1/bin/ffmpeg",
                179_052_144,
            ),
            _ => return None,
        };
        Some(Self {
            version: "9.1".to_owned(),
            url: url.to_owned(),
            sha256: sha256.to_owned(),
            size,
            program: program.to_owned(),
            program_size,
        })
    }

    /// Where the program is once we have it.
    pub(crate) fn place(&self, bin: &Path) -> PathBuf {
        bin.join(format!("ffmpeg-{}{}", self.version, std::env::consts::EXE_SUFFIX))
    }
}

/// Gets a file from the internet.
pub trait Fetch: Send + Sync {
    /// Writes what is at `url` into the new file `to`. It has `size` bytes; more are not needed. Ends early when
    /// `stop` is asked. The text of an error is for the log.
    fn fetch(&self, url: &str, size: u64, to: &Path, stop: &Stop) -> Result<(), String>;
}

/// Uses the `curl` of the system.
#[derive(Debug, Clone, Copy, Default)]
pub struct Curl;

impl Fetch for Curl {
    fn fetch(&self, url: &str, size: u64, to: &Path, stop: &Stop) -> Result<(), String> {
        let mut command = Command::new(system_program("curl"));
        hide(&mut command);
        let mut arguments: Vec<_> = [
            "--fail",
            "--location",
            "--silent",
            "--show-error",
            "--proto",
            "=https",
            "--proto-redir",
            "=https",
            "--connect-timeout",
            "20",
            "--speed-limit",
            "1000",
            "--speed-time",
            "60",
            "--retry",
            "2",
            "--max-filesize",
            &size.to_string(),
            "--output",
        ]
        .iter()
        .map(Into::into)
        .collect();
        arguments.extend([to.into(), url.into()]);
        run_to_end(command, arguments, None, stop, || true).map_err(|broken| match broken {
            Broken::Encoder(why) | Broken::Lost(why) => why,
            Broken::Dropped => "stopped".to_owned(),
            Broken::Place(error) => error.to_string(),
        })
    }
}

/// Windows has its own `curl` and `tar` in a fixed place. Others of the same name, such as the `tar` of Git, cannot
/// read a zip file.
fn system_program(name: &str) -> PathBuf {
    if cfg!(windows)
        && let Some(root) = std::env::var_os("SystemRoot")
    {
        return Path::new(&root).join("System32").join(format!("{name}.exe"));
    }
    let usual = Path::new("/usr/bin").join(name);
    if usual.exists() { usual } else { name.into() }
}

/// No window, and an own place for what it says.
fn hide(command: &mut Command) {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        command.creation_flags(0x0800_0000);
    }
    use std::process::Stdio;
    command.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::piped());
}

/// Why there is no program afterwards.
#[derive(Debug)]
pub(crate) enum NotFetched {
    /// Has its own text, such as a full disk.
    Error(Error),
    /// Everything else means `ffmpeg_unavailable`. The text is for the log.
    Unavailable(String),
    Stopped,
}

/// Names of what is not finished yet. Only one download runs at a time, so any that are there are left over.
const TEMP: &str = ".tmp-";

/// Downloads, checks and unpacks a build into `bin`. `tell` hears how many bytes are there.
///
/// The program appears under its name only when it is whole and checked: before that, everything has another
/// name.
pub(crate) fn install(
    build: &Build,
    fetch: &dyn Fetch,
    room: &Room,
    stop: &Stop,
    tell: &(dyn Fn(u64, u64) + Sync),
) -> Result<PathBuf, NotFetched> {
    let bin = &room.folder;
    let failed = |error: io::Error| NotFetched::Error(crate::disk::failed(bin)(error));
    fs::create_dir_all(bin).map_err(failed)?;
    clear(bin);
    room.check(build.size + build.program_size).map_err(NotFetched::Error)?;
    let folder = bin.join(format!("{TEMP}ffmpeg"));
    fs::create_dir(&folder).map_err(failed)?;
    let result = install_in(&folder, build, fetch, stop, tell);
    let result = result.and_then(|program| {
        let place = build.place(bin);
        // An old one that is there did not work.
        let _ = fs::remove_file(&place);
        fs::rename(&program, &place).map_err(failed)?;
        Ok(place)
    });
    let _ = fs::remove_dir_all(&folder);
    // Something that fails because the disk is full may give any reason.
    match result {
        Err(NotFetched::Unavailable(_)) if room.check(0).is_err() => Err(NotFetched::Error(room.full())),
        other => other,
    }
}

fn clear(bin: &Path) {
    for entry in fs::read_dir(bin).into_iter().flatten().flatten() {
        if entry.file_name().to_string_lossy().starts_with(TEMP) {
            let _ = fs::remove_dir_all(entry.path());
        }
    }
}

fn install_in(
    folder: &Path,
    build: &Build,
    fetch: &dyn Fetch,
    stop: &Stop,
    tell: &(dyn Fn(u64, u64) + Sync),
) -> Result<PathBuf, NotFetched> {
    let archive = folder.join("archive");
    let fetched = thread::scope(|scope| {
        let work = scope.spawn(|| fetch.fetch(&build.url, build.size, &archive, stop));
        while !work.is_finished() {
            tell(fs::metadata(&archive).map_or(0, |data| data.len()).min(build.size), build.size);
            thread::park_timeout(Duration::from_millis(200));
        }
        work.join().unwrap_or_else(|_| Err("the download stopped".to_owned()))
    });
    if stop.asked() {
        return Err(NotFetched::Stopped);
    }
    let unavailable = |why: String| NotFetched::Unavailable(why);
    fetched.map_err(|why| unavailable(format!("{}: {why}", build.url)))?;
    let sum = sha256(&archive).map_err(|error| unavailable(error.to_string()))?;
    if sum != build.sha256 {
        return Err(unavailable(format!("{} has the SHA-256 {sum} instead of {}", build.url, build.sha256)));
    }
    tell(build.size, build.size);

    let mut unpack = Command::new(system_program("tar"));
    hide(&mut unpack);
    unpack.current_dir(folder);
    let arguments = ["-xf", "archive", &build.program].map(Into::into).to_vec();
    match run_to_end(unpack, arguments, None, stop, || true) {
        Ok(()) => {}
        Err(Broken::Dropped) => return Err(NotFetched::Stopped),
        Err(Broken::Encoder(why) | Broken::Lost(why)) => {
            return Err(unavailable(format!("unpacking failed: {why}")));
        }
        Err(Broken::Place(error)) => return Err(NotFetched::Error(error)),
    }
    let program = folder.join(&build.program);
    let ready = || {
        #[cfg(unix)]
        fs::set_permissions(&program, std::os::unix::fs::PermissionsExt::from_mode(0o755))?;
        File::options().write(true).open(&program)?.sync_all()
    };
    ready().map_err(|error| unavailable(format!("unpacking failed: {error}")))?;
    Ok(program)
}

fn sha256(path: &Path) -> io::Result<String> {
    let (mut file, mut hash, mut buffer) = (File::open(path)?, Sha256::new(), vec![0; 1 << 18]);
    loop {
        let read = file.read(&mut buffer)?;
        if read == 0 {
            return Ok(hash.finalize().iter().map(|byte| format!("{byte:02x}")).collect());
        }
        hash.update(&buffer[..read]);
    }
}
