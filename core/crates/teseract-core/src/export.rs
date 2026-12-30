use std::path::PathBuf;

use serde::{Deserialize, Deserializer, Serialize, de};

use crate::names::named_enum;
use crate::{Actor, ClientRole, Error, ErrorBody, JobId, SceneId, Text, Timestamp};

/// Which game draws a video: the user's for the editor, a background one for tools.
pub type DrawnBy = ClientRole;

named_enum! {
    /// The state of an export job.
    pub enum ExportState {
        /// Waiting for a game that can draw it.
        Queued = "queued",
        /// Being made.
        Running = "running",
        /// Stopped for now. See [`PauseReason`].
        Paused = "paused",
        /// Failed. What was made so far is kept.
        Failed = "failed",
        /// Finished.
        Done = "done",
        /// Given up.
        Cancelled = "cancelled",
    }
}

impl ExportState {
    /// Whether a job may go from this state to `next`. Staying the same is not a change.
    pub const fn can_become(self, next: Self) -> bool {
        use ExportState::*;
        matches!(
            (self, next),
            (Queued, Running | Paused | Cancelled)
                | (Running, Paused | Done | Failed | Cancelled)
                | (Paused | Failed, Queued | Cancelled)
        )
    }

    /// A paused job always has a reason, and no other job has one.
    pub const fn fits_pause_reason(self, reason: Option<PauseReason>) -> bool {
        matches!(self, Self::Paused) == reason.is_some()
    }
}

named_enum! {
    /// Why an export job is paused.
    pub enum PauseReason {
        /// A person took the scene back from the AI that asked for the video.
        TakenOver = "taken_over",
        /// Someone paused it.
        Requested = "requested",
    }
}

impl PauseReason {
    /// Whether the job goes on by itself when the person lets go of the scene.
    pub const fn resumes_on_release(self) -> bool {
        matches!(self, Self::TakenOver)
    }
}

named_enum! {
    /// The kind of video file.
    #[derive(Default)]
    pub enum ExportFormat {
        /// MP4 with H.264.
        #[default]
        Mp4H264 = "mp4_h264",
        /// MP4 with H.265.
        Mp4H265 = "mp4_h265",
        /// One PNG picture per frame.
        PngSequence = "png_sequence",
    }
}

named_enum! {
    /// The kind of camera data file.
    pub enum CameraExportFormat {
        /// Plain numbers. Always made along with the others.
        Json = "json",
        /// A script for After Effects.
        AeJsx = "ae_jsx",
        /// A 3D file for Blender.
        BlenderGlb = "blender_glb",
    }
}

/// How a video is made. Fields left out in JSON get their default, and loading refuses what
/// [`ExportSettings::check`] refuses.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct ExportSettings {
    /// Pixels. Even and above 0.
    #[serde(deserialize_with = "read_side")]
    pub width: u32,
    /// Pixels. Even and above 0.
    #[serde(deserialize_with = "read_side")]
    pub height: u32,
    /// Frames per second, above 0.
    #[serde(deserialize_with = "read_fps")]
    pub fps: f64,
    /// The kind of file.
    pub format: ExportFormat,
    /// `None` follows the size and fps, starting from [`crate::Advanced::bitrate_mbps_at_1080p60`].
    #[serde(deserialize_with = "read_bitrate")]
    pub bitrate_mbps: Option<f64>,
    /// Show the whole screen of whoever recorded, while the camera is their eyes.
    pub show_hud: bool,
    /// Show the hand of the player.
    pub show_hand: bool,
    /// Show names above players.
    pub show_nametags: bool,
    /// Show the chat, whether or not `show_hud` is on. So with each of the five below.
    pub show_chat: bool,
    /// Show the bars of bosses.
    pub show_boss_bar: bool,
    /// Show the scoreboard at the side.
    pub show_scoreboard: bool,
    /// Show titles in the middle.
    pub show_titles: bool,
    /// Show the line above the hotbar.
    pub show_action_bar: bool,
    /// Show the hotbar with hearts, food and experience. Only while the camera is the eyes of whoever recorded.
    pub show_hotbar: bool,
    /// Game sound.
    pub audio: bool,
    /// The background music of the game.
    pub game_music: bool,
}

impl Default for ExportSettings {
    fn default() -> Self {
        Self {
            width: 1920,
            height: 1080,
            fps: 60.0,
            format: ExportFormat::Mp4H264,
            bitrate_mbps: None,
            show_hud: false,
            show_hand: false,
            show_nametags: false,
            show_chat: false,
            show_boss_bar: false,
            show_scoreboard: false,
            show_titles: false,
            show_action_bar: false,
            show_hotbar: false,
            audio: true,
            game_music: false,
        }
    }
}

impl ExportSettings {
    /// Fails with `invalid_argument` unless the sides are even and above 0, and the frame rate and
    /// bitrate are above 0. Use it for settings put together in code.
    pub fn check(&self) -> Result<(), Error> {
        for (name, side) in [("width", self.width), ("height", self.height)] {
            if !is_side(side) {
                return Err(Error::invalid(
                    Text::new(
                        format!("영상 크기로 쓸 수 없는 값이에요({name}: {side})."),
                        format!("The video cannot have this size ({name}: {side})."),
                    ),
                    Text::new(
                        format!("{name}에는 1920처럼 0보다 큰 짝수를 넣어 주세요."),
                        format!("Set {name} to an even number above 0, like 1920."),
                    ),
                )
                .for_people(
                    Text::new(
                        format!("영상 크기로 쓸 수 없는 값이에요: {side}."),
                        format!("The video cannot have this size: {side}."),
                    ),
                    Text::new(
                        "1920처럼 0보다 큰 짝수를 넣어 주세요.",
                        "Use an even number above 0, like 1920.",
                    ),
                ));
            }
        }
        if !is_above_zero(self.fps) {
            return Err(Error::invalid(
                Text::new("1초에 몇 장(fps)인지가 맞지 않아요.", "The frames per second (fps) do not fit."),
                Text::new(
                    "fps에는 60처럼 0보다 큰 수를 넣어 주세요.",
                    "Set fps to a number above 0, like 60.",
                ),
            )
            .for_people(
                Text::new("1초에 몇 장인지가 맞지 않아요.", "The frames per second do not fit."),
                Text::new("60처럼 0보다 큰 수를 넣어 주세요.", "Use a number above 0, like 60."),
            ));
        }
        if !self.bitrate_mbps.is_none_or(is_above_zero) {
            return Err(Error::invalid(
                Text::new("화질(bitrate_mbps) 값이 맞지 않아요.", "The bitrate (bitrate_mbps) does not fit."),
                Text::new(
                    "bitrate_mbps에는 40처럼 0보다 큰 수를 넣거나, 비워서 저절로 정하게 해 주세요.",
                    "Set bitrate_mbps to a number above 0, like 40, or leave it empty to choose it automatically.",
                ),
            )
            .for_people(
                Text::new("화질 값이 맞지 않아요.", "The bitrate does not fit."),
                Text::new(
                    "40처럼 0보다 큰 수를 넣거나, 저절로 정하게 해 주세요.",
                    "Use a number above 0, like 40, or let it be chosen automatically.",
                ),
            ));
        }
        Ok(())
    }
}

const fn is_side(pixels: u32) -> bool {
    pixels > 0 && pixels.is_multiple_of(2)
}

fn is_above_zero(number: f64) -> bool {
    number.is_finite() && number > 0.0
}

fn read_side<'de, D: Deserializer<'de>>(deserializer: D) -> Result<u32, D::Error> {
    let side = u32::deserialize(deserializer)?;
    if is_side(side) { Ok(side) } else { Err(de::Error::custom("must be even and above 0")) }
}

fn read_fps<'de, D: Deserializer<'de>>(deserializer: D) -> Result<f64, D::Error> {
    let fps = f64::deserialize(deserializer)?;
    if is_above_zero(fps) { Ok(fps) } else { Err(de::Error::custom("must be above 0")) }
}

fn read_bitrate<'de, D: Deserializer<'de>>(deserializer: D) -> Result<Option<f64>, D::Error> {
    let bitrate = Option::<f64>::deserialize(deserializer)?;
    if bitrate.is_none_or(is_above_zero) { Ok(bitrate) } else { Err(de::Error::custom("must be above 0")) }
}

/// One video being made.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportJob {
    /// Its id.
    pub id: JobId,
    /// The scene, as it was when the video was asked for.
    pub scene_id: SceneId,
    /// The name of the scene when the video was asked for.
    pub name: String,
    /// Who asked for it.
    pub requested_by: Actor,
    /// Which game draws it.
    pub drawn_by: DrawnBy,
    /// The present state.
    pub state: ExportState,
    /// Set only while paused.
    pub pause_reason: Option<PauseReason>,
    /// From 0 to 1.
    pub progress: f64,
    /// Frames made so far.
    pub frames_done: u64,
    /// Frames of the whole video.
    pub frames_total: u64,
    /// The files made.
    pub output_paths: Vec<PathBuf>,
    /// Why it failed.
    pub error: Option<ErrorBody>,
    /// When it was asked for.
    pub created_at: Timestamp,
    /// Something to know about the video that is no error, such as that its look changes in the middle, or that it
    /// still waits because there is not enough memory.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
}

/// What `export_start` answers for each scene.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(untagged)]
#[allow(missing_docs)]
pub enum ExportStartItem {
    /// The job was accepted.
    Started { scene_id: SceneId, job_id: JobId },
    /// This scene was refused. The others go on.
    Refused { scene_id: SceneId, error: ErrorBody },
}
