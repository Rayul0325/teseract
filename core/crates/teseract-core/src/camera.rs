use serde::{Deserialize, Serialize};

use crate::names::named_enum;
use crate::{Look, TrackId, Uuid, Vec3};

/// The camera at one moment of a scene: the answer of the one camera calculation.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CameraState {
    /// The eye of the camera.
    pub pos: Vec3,
    /// 0 is south, 90 is west.
    pub yaw: f64,
    /// Positive when looking down.
    pub pitch: f64,
    /// Positive tilts the camera clockwise.
    pub roll: f64,
    /// Vertical field of view, in degrees.
    pub fov: f64,
    /// The recording tick on screen. Can lie between two ticks.
    pub world_tick: f64,
    /// Time of day in ticks.
    pub time_of_day: f64,
    /// Tracks whose target is not there.
    pub warnings: Vec<CameraWarning>,
    /// How the world looks. Left out in JSON if no track says anything about it.
    #[serde(default, skip_serializing_if = "Look::is_plain")]
    pub look: Look,
    /// Whose eyes this camera is, if it is somebody's. Only the game needs it, to draw what these eyes see and
    /// not the head around them; the tools do not show it.
    #[serde(skip)]
    pub eyes: Option<Uuid>,
    /// The camera is inside of that head, but a `track_entity` keyframe turns it away from where the eyes look. Then the
    /// head is still not drawn, but nothing of what only these eyes see is.
    #[serde(skip)]
    pub aside: bool,
}

/// One track that could not follow its target as asked.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct CameraWarning {
    /// The track.
    pub track_id: TrackId,
    /// What is wrong.
    pub kind: CameraWarningKind,
}

named_enum! {
    /// Why a target is not there.
    pub enum CameraWarningKind {
        /// It left. Its last place is used.
        TargetGone = "target_gone",
        /// It has not come yet. Its first place is used.
        TargetNotYet = "target_not_yet",
        /// It is nowhere in the recording. The track does nothing.
        TargetMissing = "target_missing",
    }
}
