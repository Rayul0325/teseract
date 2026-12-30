//! Teseract pure rules: where the camera is, how a scene is changed and undone, whose turn it is.
//!
//! Nothing here touches files, the network, the clock or the game. Moments and new ids come in as arguments.
//!
//! - camera and time: [`camera_at`] for one moment, [`SceneCamera`] for many. `docs/camera-math.md` has the
//!   conventions with an example worked by hand for each kind of track.
//! - how the world looks at that moment, from fog to weather: [`teseract_core::Look`] in the same answer
//! - what the video covers: [`Frames`]
//! - changing a scene: [`begin_edit`] checks the turn, [`SceneEditor`] makes the change and keeps the history
//! - whose turn it is: [`take_turn`], [`release_turn`], [`expire_turn`], [`core_started`],
//!   [`unique_name`]

mod angle;
mod camera;
mod cancel;
mod clock;
mod curve;
mod ease;
mod edit;
mod frames;
mod graph;
mod history;
mod look;
mod pace;
mod shake;
mod source;
mod split;
mod steady;
mod turns;

pub use angle::turn_towards;
pub use camera::{MissingTarget, SceneCamera, camera_at};
pub use cancel::{CancelledTurn, ai_turn};
pub use edit::{
    KeyframeEdit, NewTrack, RangeEdit, SceneEditor, Stays, TrackEdit, TrackPut, patch_export_settings,
    read_visible, track_graph, with_keyframes,
};
pub use frames::Frames;
pub use graph::{Graph, GraphPoint, GraphSide, GraphStretch, GraphUnit};
pub use history::{ScenePart, Touch, Touched, made_by_ai, touched};
pub use source::SummarySource;
pub use turns::{
    Activity, ExportCue, Idle, Presence, Stamp, ai_called, begin_edit, check_export, core_started,
    expire_turn, release_turn, take_turn, unique_name,
};

/// Two keyframes of a track closer than this, in seconds, are at the same moment, so that `0.1 + 0.2` and
/// `0.3` name one keyframe.
pub const SAME_MOMENT: f64 = 1e-6;

/// No time and no value may be larger than this. Keeps every calculation finite.
pub const LARGEST_NUMBER: f64 = 1e9;
