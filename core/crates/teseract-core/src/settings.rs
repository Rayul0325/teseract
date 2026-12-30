use std::num::NonZeroU32;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Deserializer, Serialize, de};

use crate::names::named_enum;
use crate::{Error, LanguageSetting, Text};

named_enum! {
    /// Lines over the picture of the editor that help to compose it. Never in a video.
    #[derive(Default)]
    pub enum CompositionLines {
        /// None.
        #[default]
        None = "none",
        /// Two across and two down.
        Thirds = "thirds",
        /// A cross in the middle.
        Center = "center",
        /// Both.
        Both = "both",
    }
}

named_enum! {
    /// A frame in the picture of the editor that shows what another shape of video would keep. Never in a video.
    #[derive(Default)]
    #[allow(missing_docs)]
    pub enum FrameLines {
        #[default]
        None = "none",
        Wide = "16:9",
        Tall = "9:16",
        Square = "1:1",
        Portrait = "4:5",
        Classic = "4:3",
        Cinema = "2.39:1",
    }
}

/// The settings, as kept in `settings.toml`. Keys left out get their default.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// Start recording on entering a world or server.
    pub auto_record: bool,
    /// Add a marker on moving to another dimension.
    pub marker_on_dimension_change: bool,
    /// How many background games may run at once.
    pub worker_max: NonZeroU32,
    /// Memory for each background game.
    #[serde(deserialize_with = "positive")]
    pub worker_memory_gb: f64,
    /// `None`: inside the Teseract folder.
    #[serde(deserialize_with = "blank_is_none")]
    pub recordings_dir: Option<PathBuf>,
    /// `None`: inside the Teseract folder.
    #[serde(deserialize_with = "blank_is_none")]
    pub exports_dir: Option<PathBuf>,
    /// `None`: find it by itself.
    #[serde(deserialize_with = "blank_is_none")]
    pub ffmpeg_path: Option<PathBuf>,
    /// The language of all texts.
    pub language: LanguageSetting,
    /// Show the short guide at the first start.
    pub show_onboarding: bool,
    /// Lines over the picture of the editor.
    pub composition_lines: CompositionLines,
    /// A frame of another shape in the picture of the editor.
    pub frame_lines: FrameLines,
    /// Numbers that can be changed only in the file.
    pub advanced: Advanced,
}

impl Settings {
    /// The keys `settings_get` and `settings_set` offer.
    pub const KEYS: &'static [&'static str] = &[
        "auto_record",
        "marker_on_dimension_change",
        "worker_max",
        "worker_memory_gb",
        "recordings_dir",
        "exports_dir",
        "ffmpeg_path",
        "language",
        "show_onboarding",
        "composition_lines",
        "frame_lines",
    ];
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            auto_record: false,
            marker_on_dimension_change: true,
            worker_max: NonZeroU32::MIN,
            worker_memory_gb: 4.0,
            recordings_dir: None,
            exports_dir: None,
            ffmpeg_path: None,
            language: LanguageSetting::Auto,
            show_onboarding: true,
            composition_lines: CompositionLines::None,
            frame_lines: FrameLines::None,
            advanced: Advanced::default(),
        }
    }
}

/// The other numbers the spec calls adjustable: the `[advanced]` part of `settings.toml`.
/// Use these instead of a constant of your own.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Advanced {
    /// How often recording data goes to the disk.
    pub record_flush_seconds: u32,
    /// How long a broken recording waits for its game.
    pub reconnect_wait_seconds: u32,
    /// Field of view without a `fov` track, in degrees.
    pub default_fov: f64,
    /// A person who changes nothing for this long lets go of the scene.
    pub human_turn_idle_seconds: u32,
    /// An AI that calls nothing for this long lets go of the scene.
    pub ai_turn_idle_seconds: u32,
    /// Steps kept in the history of a scene.
    pub history_limit: u32,
    /// A background game without work for this long is closed.
    pub worker_idle_seconds: u32,
    /// Width of preview pictures.
    pub preview_width: u32,
    /// Height of preview pictures.
    pub preview_height: u32,
    /// How long a preview waits for its place in the line.
    pub preview_wait_seconds: u32,
    /// Bitrate of a 1080p60 video. Other sizes and rates follow from it.
    pub bitrate_mbps_at_1080p60: f64,
    /// After Effects pixels per block.
    pub ae_pixels_per_block: f64,
    /// What bringing in a recording leaves free on a disk, in MB. Other programs need some too.
    pub import_spare_mb: u32,
    /// The local HTTP port to try first.
    pub http_port: u16,
    /// A core with nothing to do for this long closes itself.
    pub core_idle_seconds: u32,
}

impl Default for Advanced {
    fn default() -> Self {
        Self {
            record_flush_seconds: 5,
            reconnect_wait_seconds: 60,
            default_fov: 70.0,
            human_turn_idle_seconds: 600,
            ai_turn_idle_seconds: 600,
            history_limit: 500,
            worker_idle_seconds: 300,
            preview_width: 640,
            preview_height: 360,
            preview_wait_seconds: 30,
            bitrate_mbps_at_1080p60: 40.0,
            ae_pixels_per_block: 100.0,
            import_spare_mb: 2048,
            http_port: 47825,
            core_idle_seconds: 120,
        }
    }
}

fn positive<'de, D: Deserializer<'de>>(deserializer: D) -> Result<f64, D::Error> {
    let number = f64::deserialize(deserializer)?;
    if number.is_finite() && number > 0.0 { Ok(number) } else { Err(de::Error::custom("must be above 0")) }
}

fn blank_is_none<'de, D: Deserializer<'de>>(deserializer: D) -> Result<Option<PathBuf>, D::Error> {
    let path = Option::<PathBuf>::deserialize(deserializer)?;
    Ok(path.filter(|path| !path.as_os_str().is_empty()))
}

/// The path without the steps back that are written in it.
fn without_dots(path: &Path) -> PathBuf {
    let mut plain = PathBuf::new();
    for part in path.components() {
        if part == std::path::Component::ParentDir {
            plain.pop();
        } else {
            plain.push(part);
        }
    }
    plain
}

/// Fails if this path is written so that it leads to another computer or to a device. To look there is already too much:
/// Windows signs in at whatever computer a path names, and a program from there would run here.
///
/// A network drive that the user connected is not noticed, because its path looks like any other.
pub fn check_local(path: &Path) -> Result<(), Error> {
    use std::path::{Component, Prefix};
    let is_away = match path.components().next() {
        Some(Component::Prefix(prefix)) => {
            !matches!(prefix.kind(), Prefix::Disk(_) | Prefix::VerbatimDisk(_))
        }
        // Here some systems connect to whatever computer is named next.
        _ => cfg!(unix) && ["/net", "/Network"].iter().any(|place| without_dots(path).starts_with(place)),
    };
    if !is_away {
        return Ok(());
    }
    let place = path.display();
    Err(Error::invalid(
        Text::new(
            format!("이 컴퓨터의 디스크에 있는 것만 쓸 수 있어요 ({place})."),
            format!("Only what is on a disk of this computer can be used ({place})."),
        ),
        Text::new(
            "네트워크 주소가 아니라 이 컴퓨터의 디스크에 있는 것을 골라 주세요.",
            "Choose something on a disk of this computer, not a network address.",
        ),
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_paths_on_this_computer() {
        let (good, bad): (&[&str], &[&str]) = if cfg!(windows) {
            (
                &[r"C:\a\ffmpeg.exe", r"\\?\C:\a", r"D:\영상", r"C:\a\..\b", ""],
                &[r"\\a\b", r"\\?\UNC\a\b", "//a/b", r"\\.\pipe\a", r"\\?\Volume{1}\a", r"\\a\b\..\c"],
            )
        } else {
            (
                &["/opt/bin/ffmpeg", "/network", "/tmp/net/a", "/net/../tmp/a", "/tmp/../tmp/net", ""],
                &[
                    "/net/a/b",
                    "/tmp/../net/a/b",
                    "/../net/a",
                    "/a/b/../../net/a",
                    "/a/./../net",
                    "/Network/a",
                ],
            )
        };
        for path in good {
            assert_eq!(check_local(Path::new(path)), Ok(()), "{path}");
        }
        for path in bad {
            assert!(check_local(Path::new(path)).is_err(), "{path}");
        }
    }
}
