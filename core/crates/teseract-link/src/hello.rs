//! The first words. Their shape never changes, so that any two versions can at least say why they do not fit.

use std::ops::RangeInclusive;

use serde::{Deserialize, Serialize};
use teseract_core::{
    ClientId, ClientRole, Error, ErrorBody, ErrorCode, LINK_PROTOCOL_VERSION, Language, Text,
};

/// The oldest protocol version this core still speaks.
pub const OLDEST_PROTOCOL: u32 = 1;

/// What a game says first.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename = "hello")]
pub struct Hello {
    /// The oldest protocol version the game speaks.
    pub protocol_min: u32,
    /// The newest one.
    pub protocol_max: u32,
    /// Such as `26.4.1`. The core only compares and shows it.
    pub mc_version: String,
    /// The mod for this Minecraft, such as `fabric-26.4`.
    pub adapter: String,
    /// The version of that mod.
    pub adapter_version: String,
    /// The version of the core inside the mod.
    pub core_version: String,
    /// The user's game, or one the core started.
    pub role: ClientRole,
    /// Stays the same until the game closes, so that the core knows it again after a break.
    /// The user's game makes one up at start. A background game uses the one the core gave it.
    pub client_id: ClientId,
}

/// The core takes the game in.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Welcome {
    /// The version both use from now on: the newest one both know.
    pub protocol: u32,
    /// The version of the running core.
    pub core_version: String,
    /// `core_outdated`, when the core is older than the one in the mod but still has work to do. The link works
    /// as usual. When the work is done the core says goodbye with `replace_core`.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub core_outdated: Option<ErrorBody>,
    /// How long the core keeps a recording open after a break.
    pub reconnect_wait_seconds: u32,
}

/// What a refused game does next.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RefusedAction {
    /// The old core is closing. Start the one from the mod as soon as the lock is free.
    StartYours,
    /// The old core still works. Try again after `retry_after_ms`.
    RetryLater,
    /// The mod is too old. Trying again does not help. Show the text.
    UpdateMod,
}

/// The core does not take the game in.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Refused {
    /// What to do.
    pub action: RefusedAction,
    /// Why, in plain words for the user.
    pub error: ErrorBody,
    /// The version of the running core.
    pub core_version: String,
    /// The oldest protocol version it speaks.
    pub protocol_min: u32,
    /// The newest one.
    pub protocol_max: u32,
    /// Only for [`RefusedAction::RetryLater`].
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub retry_after_ms: Option<u32>,
}

/// The first thing a core says.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ToGameHandshake {
    /// Come in.
    Welcome(Welcome),
    /// Sorry.
    Refused(Refused),
}

/// What the core knows about itself when a game arrives.
#[derive(Debug, Clone)]
pub struct CoreSide {
    /// Its version.
    pub version: String,
    /// The protocol versions it speaks.
    pub protocols: RangeInclusive<u32>,
    /// Whether it has anything to finish: other games, exports, turns.
    pub busy: bool,
    /// The language of the texts.
    pub language: Language,
    /// Passed on in [`Welcome`].
    pub reconnect_wait_seconds: u32,
}

impl CoreSide {
    /// This core, with nothing to do.
    pub fn new(version: impl Into<String>) -> Self {
        Self {
            version: version.into(),
            protocols: OLDEST_PROTOCOL..=LINK_PROTOCOL_VERSION,
            busy: false,
            language: Language::En,
            reconnect_wait_seconds: 60,
        }
    }
}

/// The answer to a [`Hello`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Decision {
    /// Take the game in.
    Welcome(Welcome),
    /// Send it away.
    Refuse(Refused),
    /// Send it away and close the core, so that the newer one in the mod can start.
    GiveWay(Refused),
}

/// Decides what to answer.
///
/// - The mod brings a newer core and this one has nothing to do: make room for it.
/// - It has work: go on with the game if the versions fit, otherwise ask it to come back later.
/// - The versions do not fit because the mod is older: only a newer mod helps.
pub fn decide(core: &CoreSide, hello: &Hello) -> Decision {
    let (oldest, newest) = (*core.protocols.start(), *core.protocols.end());
    let protocol = hello.protocol_max.min(newest);
    let fits = protocol >= hello.protocol_min.max(oldest);
    // A mod that speaks only newer versions is newer, whatever its core is called.
    let outdated = is_older(&core.version, &hello.core_version) || hello.protocol_min > newest;
    let old_core =
        Error::CoreOutdated { running: core.version.clone(), installed: hello.core_version.clone() };
    let refused = |action, error, retry_after_ms| Refused {
        action,
        error,
        core_version: core.version.clone(),
        protocol_min: oldest,
        protocol_max: newest,
        retry_after_ms,
    };

    if outdated && !core.busy {
        let text = Text::new(
            format!(
                "지금 도는 Teseract({})를 새로 깐 것({})으로 바꾸고 있어요.",
                core.version, hello.core_version
            ),
            format!(
                "Replacing the running Teseract ({}) with the installed one ({}).",
                core.version, hello.core_version
            ),
        );
        let wait = Text::new(
            "잠깐만 기다려 주세요. 저절로 다시 붙어요.",
            "Wait a moment. It connects again by itself.",
        );
        let body = ErrorBody {
            error: ErrorCode::CoreOutdated,
            message: text.get(core.language).to_owned(),
            hint: wait.get(core.language).to_owned(),
        };
        return Decision::GiveWay(refused(RefusedAction::StartYours, body, None));
    }
    if fits {
        return Decision::Welcome(Welcome {
            protocol,
            core_version: core.version.clone(),
            core_outdated: outdated.then(|| old_core.body(core.language)),
            reconnect_wait_seconds: core.reconnect_wait_seconds,
        });
    }
    if outdated {
        return Decision::Refuse(refused(
            RefusedAction::RetryLater,
            old_core.body(core.language),
            Some(5_000),
        ));
    }
    let old_mod = Error::Unsupported {
        problem: Text::new(
            format!(
                "이 게임의 Teseract 모드({})가 지금 도는 Teseract({})와 말이 통하지 않을 만큼 옛것이에요.",
                hello.adapter_version, core.version
            ),
            format!(
                "The Teseract mod of this game ({}) is too old for the running Teseract ({}).",
                hello.adapter_version, core.version
            ),
        ),
        fix: Text::new(
            "모드 파일을 새것으로 바꾸고 게임을 다시 켜 주세요.",
            "Replace the mod file with the newest one and restart the game.",
        ),
    };
    Decision::Refuse(refused(RefusedAction::UpdateMod, old_mod.body(core.language), None))
}

/// Whether version `a` comes before `b`. Compares the numbers between the dots; with the same numbers,
/// `1.2.0-beta` comes before `1.2.0`. A version without numbers is never older, so that a strange
/// one cannot make cores replace each other forever.
pub fn is_older(a: &str, b: &str) -> bool {
    fn read(version: &str) -> Option<(Vec<u64>, bool)> {
        let version = version.split('+').next().unwrap_or_default();
        let (numbers, finished) = match version.split_once('-') {
            Some((numbers, _)) => (numbers, false),
            None => (version, true),
        };
        let mut numbers = numbers.split('.').map(|n| n.parse().ok()).collect::<Option<Vec<u64>>>()?;
        while numbers.last() == Some(&0) {
            numbers.pop();
        }
        Some((numbers, finished))
    }
    matches!((read(a), read(b)), (Some(a), Some(b)) if a < b)
}
