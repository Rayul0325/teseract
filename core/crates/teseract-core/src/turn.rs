use std::fmt;
use std::str::FromStr;

use serde::{Deserialize, Serialize};

use crate::names::{named_enum, serde_as_text};
use crate::{Error, Text, Timestamp, TurnId};

named_enum! {
    /// What a connected game is for. A game keeps its role as long as it is connected.
    pub enum ClientRole {
        /// The game the user started.
        Main = "main",
        /// A background game the core started for AI requests.
        Worker = "worker",
    }
}

named_enum! {
    /// The state of a background game.
    pub enum WorkerState {
        /// Starting up.
        Starting = "starting",
        /// Waiting for work.
        Ready = "ready",
        /// Drawing.
        Busy = "busy",
        /// Closing. After this the game is gone.
        Stopping = "stopping",
    }
}

impl WorkerState {
    /// Whether a background game may go from this state to `next`. Staying the same is not a change.
    pub const fn can_become(self, next: Self) -> bool {
        use WorkerState::*;
        matches!((self, next), (Starting | Busy, Ready) | (Ready, Busy) | (Starting | Ready | Busy, Stopping))
    }
}

/// The name of an AI, a script or a command line, such as `claude-code`. Never empty.
#[derive(Debug, Clone, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct AiName(String);

serde_as_text!(AiName);

impl AiName {
    /// Fails if the name is blank or has line breaks or other control characters.
    pub fn new(name: impl Into<String>) -> Result<Self, Error> {
        let name = name.into();
        if name.trim().is_empty() || name.chars().any(char::is_control) {
            return Err(Error::invalid(
                Text::new(
                    "AI 이름이 비었거나 쓸 수 없는 글자가 있어요.",
                    "The AI name is empty or has characters that cannot be used.",
                ),
                Text::new(
                    "claude-code처럼 한 줄로 된 이름을 넣어 주세요.",
                    "Use a name on one line, like claude-code.",
                ),
            ));
        }
        Ok(Self(name))
    }

    /// The name without `ai:`.
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Display for AiName {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl FromStr for AiName {
    type Err = Error;

    fn from_str(text: &str) -> Result<Self, Error> {
        Self::new(text)
    }
}

/// Someone who does something. Written as `human` or `ai:<name>`.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub enum Actor {
    /// The person at the editor.
    Human,
    /// An AI, a script or a command line.
    Ai(AiName),
}

/// Who has the turn. Written as `none`, `human` or `ai:<name>`.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub enum TurnHolder {
    /// Nobody.
    None,
    /// The person at the editor.
    Human,
    /// An AI, a script or a command line.
    Ai(AiName),
}

serde_as_text!(Actor);
serde_as_text!(TurnHolder);

impl From<Actor> for TurnHolder {
    fn from(actor: Actor) -> Self {
        match actor {
            Actor::Human => Self::Human,
            Actor::Ai(name) => Self::Ai(name),
        }
    }
}

impl fmt::Display for Actor {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Human => f.write_str("human"),
            Self::Ai(name) => write!(f, "ai:{name}"),
        }
    }
}

impl fmt::Display for TurnHolder {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::None => f.write_str("none"),
            Self::Human => f.write_str("human"),
            Self::Ai(name) => write!(f, "ai:{name}"),
        }
    }
}

impl FromStr for Actor {
    type Err = Error;

    fn from_str(text: &str) -> Result<Self, Error> {
        match text.strip_prefix("ai:") {
            Some(name) => AiName::new(name).map(Self::Ai),
            None if text == "human" => Ok(Self::Human),
            None => Err(Error::not_one_of(text, &["human", "ai:<name>"])),
        }
    }
}

impl FromStr for TurnHolder {
    type Err = Error;

    fn from_str(text: &str) -> Result<Self, Error> {
        match text.strip_prefix("ai:") {
            Some(name) => AiName::new(name).map(Self::Ai),
            None if text == "none" => Ok(Self::None),
            None if text == "human" => Ok(Self::Human),
            None => Err(Error::not_one_of(text, &["none", "human", "ai:<name>"])),
        }
    }
}

/// Whose turn it is to change a scene.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Turn {
    /// Groups what was changed during this turn. `null` while nobody has the scene.
    pub turn_id: Option<TurnId>,
    /// Who has it.
    pub holder: TurnHolder,
    /// Since when `holder` has it, or since when it is free.
    pub since: Timestamp,
    /// True while a person keeps a scene they took back from an AI.
    pub taken_back: bool,
    /// True while an AI has it through a live `teseract mcp` connection, so that a core that starts anew can
    /// tell that this connection is gone. Left out in JSON when false.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub connected: bool,
}

impl Turn {
    /// A scene nobody has.
    pub const fn free(since: Timestamp) -> Self {
        Self { turn_id: None, holder: TurnHolder::None, since, taken_back: false, connected: false }
    }

    /// Whether the scene may go from its present holder to `next`.
    ///
    /// Only an AI is ever refused: with `taken_over` while a person keeps a scene they took back, and with
    /// `turn_held` while another AI has it. The present holder may always ask again.
    pub fn check_handover(&self, next: &TurnHolder) -> Result<(), Error> {
        match (&self.holder, next) {
            (TurnHolder::Human, TurnHolder::Ai(_)) if self.taken_back => {
                Err(Error::TakenOver { since: self.since })
            }
            (TurnHolder::Ai(holder), TurnHolder::Ai(next)) if holder != next => {
                Err(Error::TurnHeld { holder: holder.clone() })
            }
            _ => Ok(()),
        }
    }
}
