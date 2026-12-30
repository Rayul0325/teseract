use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::Vec3;
use crate::names::named_enum;

named_enum! {
    /// A rough kind of entity.
    pub enum EntityKind {
        /// A player.
        Player = "player",
        /// An animal, a monster and the like.
        Mob = "mob",
        /// Anything else, such as a boat or an item.
        Other = "other",
    }
}

named_enum! {
    /// The weather in the world.
    pub enum Weather {
        /// No rain.
        Clear = "clear",
        /// Rain or snow.
        Rain = "rain",
        /// A thunderstorm.
        Thunder = "thunder",
    }
}

/// One entity at one tick. Angles are in degrees, as in Minecraft.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EntitySnapshot {
    /// The entity.
    pub uuid: Uuid,
    /// Its rough kind.
    pub kind: EntityKind,
    /// Such as `minecraft:zombie`.
    #[serde(rename = "type")]
    pub entity_type: String,
    /// The name people see.
    pub name: String,
    /// The feet.
    pub pos: Vec3,
    /// Direction of the body.
    pub yaw: f64,
    /// Up and down, positive when looking down.
    pub pitch: f64,
    /// Direction of the head.
    pub head_yaw: f64,
    /// Height of the body, in blocks.
    pub height: f64,
    /// Height of the eyes above the feet, in blocks.
    pub eye_height: f64,
}

/// When an entity was around.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct EntitySpan {
    /// The entity.
    pub uuid: Uuid,
    /// Its rough kind.
    pub kind: EntityKind,
    /// Such as `minecraft:zombie`.
    #[serde(rename = "type")]
    pub entity_type: String,
    /// The name people see.
    pub name: String,
    /// The first tick with it.
    pub appeared_tick: u64,
    /// The first tick without it. `null` if it stayed until the end.
    pub vanished_tick: Option<u64>,
}

/// The eyes of the person who recorded.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Recorder {
    /// The player.
    pub uuid: Uuid,
    /// The eyes, not the feet.
    pub eye_pos: Vec3,
    /// Direction, in degrees.
    pub yaw: f64,
    /// Up and down, positive when looking down.
    pub pitch: f64,
}

/// The world at one tick.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorldSummary {
    /// Such as `minecraft:overworld`.
    pub dimension: String,
    /// Time of day in ticks, below [`crate::TICKS_PER_DAY`].
    pub time_of_day: u32,
    /// The weather.
    pub weather: Weather,
}

/// Everything the summary knows about one tick, except block changes.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TickSummary {
    /// Recording tick.
    pub tick: u64,
    /// The person who recorded.
    pub recorder: Recorder,
    /// The world.
    pub world: WorldSummary,
    /// Entities and players around at this tick.
    pub entities: Vec<EntitySnapshot>,
}

/// One block that changed.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BlockChange {
    /// Recording tick.
    pub tick: u64,
    /// The block's place.
    pub pos: [i32; 3],
    /// The block after the change, such as `minecraft:air`.
    pub block: String,
}

/// A change of a block, with what is known around it: the answer of `summary_block_changes`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct KnownChange {
    /// Recording tick.
    pub tick: u64,
    /// Such as `minecraft:overworld`.
    pub dimension: String,
    /// The block's place.
    pub pos: [i32; 3],
    /// The block after the change, such as `minecraft:air`.
    pub block: String,
    /// The block before it. Left out unless it is certain.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub before: Option<String>,
}

/// How near two came to each other.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Nearest {
    /// In blocks, from feet to feet.
    pub distance: f64,
    /// The first tick at which they were so near.
    pub tick: u64,
}

/// An entity with how near it came to somebody.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EntityNear {
    /// The entity.
    #[serde(flatten)]
    pub span: EntitySpan,
    /// `null` if the other one was never there at the same time.
    pub nearest: Option<Nearest>,
}
