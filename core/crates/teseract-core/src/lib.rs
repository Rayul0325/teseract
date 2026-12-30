//! Teseract shared vocabulary: ids, states, errors and the tool table.
//!
//! Every other crate speaks in these types. They hold data and say what is allowed; reading files,
//! moving cameras and talking to games happens elsewhere. The names here are a fixed contract with the
//! mod, the AI tools and the files on disk, so the tests compare them with lists copied from the spec.
//!
//! - ids: [`RecordingId`], [`SceneId`], ...
//! - states and allowed changes: [`RecordingState`], [`ExportState`], [`WorkerState`], [`Turn`]
//! - errors: [`Error`] inside the program, [`ErrorBody`] for the outside, in either [`Language`]
//! - tools: [`TOOLS`], [`tool`], [`Handlers`]
//! - data: [`RecordingInfo`], [`TickSummary`], [`Scene`], [`ExportJob`], [`Settings`], ...

mod names;

mod basics;
mod camera;
mod error;
mod export;
mod gaps;
mod ids;
mod language;
mod look;
pub mod order;
mod recording;
mod scene;
mod settings;
mod sight;
pub mod start;
mod summary;
mod thing;
mod time;
mod tool;
mod tool_table;
mod track;
mod turn;
mod without;

pub use basics::{Color, ListResult, Vec3};
pub use camera::{CameraState, CameraWarning, CameraWarningKind};
pub use error::{BusyReason, Error, ErrorBody, ErrorCode, Item, without_names};
pub use export::{
    CameraExportFormat, DrawnBy, ExportFormat, ExportJob, ExportSettings, ExportStartItem, ExportState,
    PauseReason,
};
pub use gaps::{Moments, did_not_come, land_not_recorded, land_not_recorded_in_video};
pub use ids::{ClientId, JobId, KeyframeId, MarkerId, RecordingId, SceneId, TrackId, TrashItemId, TurnId};
pub use language::{Language, LanguageSetting, Text, Words};
pub use look::{Falls, Fog, Look, Rgb, SkyWeather};
pub use recording::{
    ForeignFormat, ImportedFrom, LeftBehind, Marker, NotBrought, RecordingInfo, RecordingState, WorldKind,
};
pub use scene::{HistoryEntry, Scene};
pub use settings::{Advanced, CompositionLines, FrameLines, Settings, check_local};
pub use sight::{InTheWay, Obstacle, Sight, SightLine};
pub use summary::{
    BlockChange, EntityKind, EntityNear, EntitySnapshot, EntitySpan, KnownChange, Nearest, Recorder,
    TickSummary, Weather, WorldSummary,
};
pub use thing::Thing;
pub use time::Timestamp;
pub use tool::{Arg, ArgType, Handlers, Surface, ToolGroup, ToolLevel, ToolSpec, editor_tool, tool};
pub use tool_table::{EDITOR_TOOLS, SCOUT_CHECK, SCOUT_VIEW, TOOLS, TRACK_PUT};
pub use track::{
    Anchor, Ease, EaseShape, Interpolation, Keyframe, KeyframeValue, OrbitCenter, Track, TrackKind,
    TrackSettings,
};
pub use turn::{Actor, AiName, ClientRole, Turn, TurnHolder, WorkerState};
/// Re-exported so other crates use the same version. Players and entities are named by a plain `Uuid`.
pub use uuid::Uuid;
pub use without::not_shown;

/// Version of the recording folder format, stored as `format_version` in [`RecordingInfo`].
pub const RECORDING_FORMAT_VERSION: u32 = 1;
/// Version of the messages between the core and the mod, compared in the first greeting.
pub const LINK_PROTOCOL_VERSION: u32 = 1;
/// The `format` field of exported camera data.
pub const CAMERA_FORMAT: &str = "teseract.camera.v1";
/// Recording time is counted in ticks.
pub const TICKS_PER_SECOND: u32 = 20;
/// One day in the game.
pub const TICKS_PER_DAY: u32 = 24_000;
