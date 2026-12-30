use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::{Actor, ExportSettings, RecordingId, SceneId, Thing, Timestamp, Track, Turn, TurnId};

/// One piece of directing made from one recording.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Scene {
    /// Its id. A copy gets a new one.
    pub id: SceneId,
    /// The recording it shows.
    pub recording_id: RecordingId,
    /// The name people see.
    pub name: String,
    /// Who made it.
    pub created_by: Actor,
    /// The recording tick at second 0 of the video.
    #[serde(default)]
    pub start_tick: u64,
    /// Where the video begins, in seconds. Left out: the first keyframe of the enabled tracks, not
    /// counting those of [`crate::TrackKind::is_look`].
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub in_point: Option<f64>,
    /// Where the video ends, in seconds. Left out: the last keyframe of the same tracks.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub out_point: Option<f64>,
    /// From top to bottom. Where two tracks compete, the upper one wins.
    pub tracks: Vec<Track>,
    /// What is shown (`true`) and hidden (`false`) against what is usual. The narrower entry wins. Names above
    /// heads usually follow `show_nametags`, everything else is usually shown.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub visible: BTreeMap<Thing, bool>,
    /// How its video is made.
    pub export_settings: ExportSettings,
    /// Whose turn it is.
    pub turn: Turn,
    /// What was changed, oldest first. A copy starts empty.
    pub history: Vec<HistoryEntry>,
}

/// One step of the history of a scene.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct HistoryEntry {
    /// Who did it.
    pub by: Actor,
    /// When.
    pub at: Timestamp,
    /// In which turn.
    pub turn_id: TurnId,
    /// The name of the tool that did it, such as `keyframe_set`.
    pub action: String,
    /// True for steps that were undone and can be redone. They are always the last ones.
    pub undone: bool,
    /// What undo and redo need. Only `teseract-timeline` makes and reads it; others keep it as it is.
    pub change: Value,
}
