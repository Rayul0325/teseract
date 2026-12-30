use serde::{Deserialize, Serialize};

use crate::Vec3;
use crate::names::named_enum;

named_enum! {
    /// How much a block hides of what is behind it. The game sorts them.
    pub enum Obstacle {
        /// Nothing is seen through it: stone, a door, a fence where the line meets it.
        Solid = "solid",
        /// Leaves.
        Leaves = "leaves",
        /// Grass, flowers, crops, vines.
        Plant = "plant",
        /// Glass, ice and other blocks one sees through.
        Glass = "glass",
        /// Water or lava.
        Fluid = "fluid",
        /// Something thin that nobody bumps into: a torch, a rail, a sign, a cobweb.
        Thin = "thin",
    }
}

/// One question about sight.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SightLine {
    /// Where the camera is.
    pub from: Vec3,
    /// What it wants to see. Without it, only `from` is looked at.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub to: Option<Vec3>,
}

/// A block that a line of sight meets.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct InTheWay {
    /// Such as `minecraft:oak_leaves`.
    pub block: String,
    /// How much it hides.
    pub kind: Obstacle,
    /// The place of the block.
    pub pos: [i32; 3],
    /// Blocks from the camera to where the line meets it.
    pub distance: f64,
}

/// What a game says to a [`SightLine`].
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Sight {
    /// The block in which `from` is.
    pub inside: Option<InTheWay>,
    /// The first thing between the two places.
    pub obstacle: Option<InTheWay>,
    /// The first of them that is [`Obstacle::Solid`].
    pub first_solid: Option<InTheWay>,
    /// The first place on the line where the recording has no land at this tick. Nobody knows what is there.
    pub no_land_at: Option<[i32; 3]>,
}
