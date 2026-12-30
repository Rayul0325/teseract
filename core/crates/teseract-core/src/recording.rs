use serde::{Deserialize, Serialize};

use crate::names::named_enum;
use crate::{Color, MarkerId, RecordingId, Timestamp};

named_enum! {
    /// Where a recording was made.
    pub enum WorldKind {
        /// A world on this computer.
        Singleplayer = "singleplayer",
        /// A server.
        Multiplayer = "multiplayer",
    }
}

named_enum! {
    /// The state of a recording.
    pub enum RecordingState {
        /// Being recorded.
        Recording = "recording",
        /// Paused for a moment.
        Paused = "paused",
        /// Ended normally.
        Finished = "finished",
        /// Saved after a sudden stop. The end may be a little short.
        Recovered = "recovered",
        /// Cancelled, and moved to the trash right away.
        Cancelled = "cancelled",
    }
}

impl RecordingState {
    /// Whether a recording may go from this state to `next`. Staying the same is not a change.
    /// A cancelled recording becomes finished when it is restored from the trash.
    pub const fn can_become(self, next: Self) -> bool {
        use RecordingState::*;
        matches!(
            (self, next),
            (Recording, Paused | Finished | Cancelled | Recovered)
                | (Paused, Recording | Finished | Cancelled | Recovered)
                | (Cancelled, Finished)
        )
    }
}

/// A marked moment of a recording.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Marker {
    /// Its id.
    pub id: MarkerId,
    /// Recording tick.
    pub tick: u64,
    /// A short name, if any.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub label: Option<String>,
    /// Its color.
    pub color: Color,
}

named_enum! {
    /// The mods whose recordings can be brought in.
    pub enum ForeignFormat {
        /// A `.zip` of Flashback.
        Flashback = "flashback",
    }
}

named_enum! {
    /// Something in a recording of another mod that is not in ours.
    pub enum LeftBehind {
        /// Packets that the game could not read.
        Packets = "packets",
        /// Server resource packs that were not in the file.
        ResourcePacks = "resource_packs",
        /// Things that this version does not know, such as those a later version of the mod writes down.
        Unknown = "unknown",
        /// The end of the file, which is damaged. The count is the tick at which it begins.
        End = "end",
    }
}

/// How much of something was left behind.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct NotBrought {
    /// What.
    pub what: LeftBehind,
    /// How many.
    pub count: u64,
}

/// Where a recording comes from that was brought in.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ImportedFrom {
    /// The mod.
    pub format: ForeignFormat,
    /// Its version.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub mod_version: Option<String>,
    /// The version of Minecraft it was made with.
    pub mc_version: String,
    /// The name of the file, without its folder.
    pub file_name: String,
    /// The SHA-256 of the file, in small hex letters.
    pub sha256: String,
    /// When it was brought in.
    pub at: Timestamp,
    /// What could not come along.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub without: Vec<NotBrought>,
}

/// The facts about one recording.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RecordingInfo {
    /// Never changes.
    pub id: RecordingId,
    /// See [`crate::RECORDING_FORMAT_VERSION`].
    pub format_version: u32,
    /// The name people see.
    pub name: String,
    /// When recording began.
    pub created_at: Timestamp,
    /// Length without the paused parts.
    pub duration_ticks: u64,
    /// Such as `26.4.1`. The core only compares and shows it.
    pub mc_version: String,
    /// The mod that recorded it, such as `fabric-26.4`.
    pub adapter: String,
    /// The version of that mod.
    pub adapter_version: String,
    /// World or server.
    pub world_kind: WorldKind,
    /// Only for multiplayer.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub server_address: Option<String>,
    /// The present state.
    pub state: RecordingState,
    /// The markers, by tick.
    pub markers: Vec<Marker>,
    /// Only for one that was brought in from another mod.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub imported_from: Option<ImportedFrom>,
}
