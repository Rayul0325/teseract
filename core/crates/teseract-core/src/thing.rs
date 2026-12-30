use std::fmt;
use std::str::FromStr;

use uuid::Uuid;

use crate::names::serde_as_text;
use crate::{Error, Text};

/// Something of the world that a scene can show or hide: a key of [`crate::Scene::visible`].
///
/// Where two of them speak of the same thing the narrower one wins: a single one over its kind over all of them.
#[derive(Debug, Clone, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum Thing {
    /// `blocks`: all of them.
    Blocks,
    /// `entities`: everything that moves and is no player, from cows to arrows.
    Entities,
    /// `players`
    Players,
    /// `particles`
    Particles,
    /// `beacon_beams`: the light above beacons, not the blocks.
    BeaconBeams,
    /// `block:<id>`: one kind of block.
    Block(String),
    /// `entity:<id>`: one kind of creature or thing.
    Entity(String),
    /// `particle:<id>`: one kind of particle.
    Particle(String),
    /// `<uuid>`: a single creature or player.
    One(Uuid),
    /// `nametag:<uuid>`: the name above a single one.
    Nametag(Uuid),
}

impl Thing {
    /// The creature or player that is meant, if it is a single one.
    pub const fn uuid(&self) -> Option<Uuid> {
        match self {
            Self::One(uuid) | Self::Nametag(uuid) => Some(*uuid),
            _ => None,
        }
    }
}

impl fmt::Display for Thing {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Blocks => f.write_str("blocks"),
            Self::Entities => f.write_str("entities"),
            Self::Players => f.write_str("players"),
            Self::Particles => f.write_str("particles"),
            Self::BeaconBeams => f.write_str("beacon_beams"),
            Self::Block(id) => write!(f, "block:{id}"),
            Self::Entity(id) => write!(f, "entity:{id}"),
            Self::Particle(id) => write!(f, "particle:{id}"),
            Self::One(uuid) => uuid.fmt(f),
            Self::Nametag(uuid) => write!(f, "nametag:{uuid}"),
        }
    }
}

/// Whether it is written like a name of the game. Which names exist is known only to the game.
fn is_id(id: &str) -> bool {
    let plain = |c: char| c.is_ascii_lowercase() || c.is_ascii_digit() || matches!(c, '_' | '.' | '-');
    id.split_once(':').is_some_and(|(space, path)| {
        !space.is_empty()
            && !path.is_empty()
            && space.chars().all(plain)
            && path.chars().all(|c| plain(c) || c == '/')
    })
}

impl FromStr for Thing {
    type Err = Error;

    fn from_str(text: &str) -> Result<Self, Error> {
        let problem = || {
            Text::new(
                format!("보이거나 숨길 수 있는 것의 이름이 아니에요: {text}."),
                format!("This names nothing that can be shown or hidden: {text}."),
            )
        };
        let one = |uuid: &str| uuid.parse::<Uuid>().ok();
        let thing = match text.split_once(':') {
            None => match text {
                "blocks" => Some(Self::Blocks),
                "entities" => Some(Self::Entities),
                "players" => Some(Self::Players),
                "particles" => Some(Self::Particles),
                "beacon_beams" => Some(Self::BeaconBeams),
                _ => one(text).map(Self::One),
            },
            Some(("entity", "minecraft:player")) => {
                return Err(Error::invalid(
                    problem(),
                    Text::new(
                        "플레이어 모두는 players, 한 명은 그 uuid로 적어 주세요.",
                        "Write players for all players, or the uuid of a single one.",
                    ),
                ));
            }
            Some(("nametag", uuid)) => one(uuid).map(Self::Nametag),
            Some((kind @ ("block" | "entity" | "particle"), id)) if is_id(id) => Some(match kind {
                "block" => Self::Block(id.to_owned()),
                "entity" => Self::Entity(id.to_owned()),
                _ => Self::Particle(id.to_owned()),
            }),
            Some(_) => None,
        };
        thing.ok_or_else(|| {
            Error::invalid(
                problem(),
                Text::new(
                    "blocks, entities, players, particles, beacon_beams, block:minecraft:oak_leaves, entity:minecraft:zombie, particle:minecraft:smoke, 생물이나 플레이어의 uuid, nametag:<uuid>처럼 적어 주세요.",
                    "Write it like one of these: blocks, entities, players, particles, beacon_beams, block:minecraft:oak_leaves, entity:minecraft:zombie, particle:minecraft:smoke, the uuid of an entity or player, nametag:<uuid>.",
                ),
            )
        })
    }
}

serde_as_text!(Thing);
