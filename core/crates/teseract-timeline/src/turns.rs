//! Whose turn it is to change a scene.
//!
//! The turn itself is `Scene::turn` and is saved with the scene. [`Activity`] sits next to it in memory and
//! remembers when its holder last did something. A turn whose holder has been idle for too long is over: every
//! function here acts on that by itself, whether or not [`expire_turn`] was called in time.

use std::time::Duration;

use teseract_core::{Actor, Advanced, AiName, Error, Timestamp, Turn, TurnHolder, TurnId};

/// How an AI that stops working is noticed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Presence {
    /// `teseract mcp`: the connection ends. Being idle does not matter.
    Connection,
    /// Local HTTP, CLI and API: nothing is called for a while.
    Calls,
}

/// How long the holder of a scene may do nothing before the turn is over.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Idle {
    /// A person who changes nothing.
    pub human: Duration,
    /// An AI that calls nothing. Not used while it has a connection.
    pub ai: Duration,
}

impl From<&Advanced> for Idle {
    fn from(settings: &Advanced) -> Self {
        Self {
            human: Duration::from_secs(settings.human_turn_idle_seconds.into()),
            ai: Duration::from_secs(settings.ai_turn_idle_seconds.into()),
        }
    }
}

/// When the holder of a scene last did something. Kept in memory only.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Activity(Timestamp);

impl Activity {
    /// For a scene that was just made. For one that was saved before, use [`core_started`].
    pub const fn new(now: Timestamp) -> Self {
        Self(now)
    }
}

/// Call this for every saved scene when the core has just started, before anything else touches its turn. (If
/// scenes are read only when needed: the first time each one is read in the life of the core.)
///
/// Connections do not outlive the core, so an AI that had the scene through `teseract mcp` lets go at once.
/// Everyone else keeps the turn and gets the full idle time again.
pub fn core_started(turn: &mut Turn, now: Timestamp) -> Activity {
    if turn.connected {
        *turn = Turn::free(now);
    }
    Activity(now)
}

/// Whether the holder has been idle for too long.
fn is_over(turn: &Turn, activity: &Activity, idle: Idle, now: Timestamp) -> bool {
    let limit = match turn.holder {
        TurnHolder::None => return false,
        TurnHolder::Ai(_) if turn.connected => return false,
        TurnHolder::Human => idle.human,
        TurnHolder::Ai(_) => idle.ai,
    };
    now.since(activity.0) >= limit
}

/// An AI called some tool, even one that only reads. Call this for every scene; it matters only where this AI
/// has the turn. A turn that is already over stays over.
pub fn ai_called(turn: &Turn, activity: &mut Activity, name: &AiName, idle: Idle, now: Timestamp) {
    if matches!(&turn.holder, TurnHolder::Ai(holder) if holder == name) && !is_over(turn, activity, idle, now)
    {
        activity.0 = now;
    }
}

/// What a change of turn means for the videos that AIs asked for on this scene.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ExportCue {
    /// A person took the scene back: pause them with `PauseReason::TakenOver`.
    Pause,
    /// The person let go: go on with those paused for `PauseReason::TakenOver`.
    Resume,
}

/// Proof that someone may change a scene now, and what the history says about it. Only [`begin_edit`] makes it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Stamp {
    by: Actor,
    at: Timestamp,
    turn_id: TurnId,
}

impl Stamp {
    /// Who makes the change.
    pub const fn by(&self) -> &Actor {
        &self.by
    }

    /// When.
    pub const fn at(&self) -> Timestamp {
        self.at
    }

    /// In which turn.
    pub const fn turn_id(&self) -> TurnId {
        self.turn_id
    }
}

/// Takes the scene: `turn_take` for an AI, the take-back button for the person.
///
/// An AI gets a free scene and one a person is working on. It is refused with `taken_over` while the person
/// keeps a scene they took back, and with `turn_held` while another AI has it. A person always gets it.
/// Whoever already has it keeps the same turn. `new_turn` is the id if a new turn begins, `presence` matters
/// only for an AI: once its connection has the turn, the turn ends with that connection, also if a command
/// under the same name takes it again. If it fails, nothing has changed.
pub fn take_turn(
    turn: &mut Turn,
    activity: &mut Activity,
    who: &Actor,
    presence: Presence,
    new_turn: TurnId,
    idle: Idle,
    now: Timestamp,
) -> Result<Option<ExportCue>, Error> {
    let mut taken = turn.clone();
    // If the person who took it back has left, the videos go on, whoever comes next.
    let resume = expire_turn(&mut taken, activity, idle, now);
    let next = TurnHolder::from(who.clone());
    taken.check_handover(&next)?;
    let mut pause = None;
    if taken.holder != next || taken.turn_id.is_none() {
        let taken_back = next == TurnHolder::Human && matches!(taken.holder, TurnHolder::Ai(_));
        pause = taken_back.then_some(ExportCue::Pause);
        taken = Turn { turn_id: Some(new_turn), holder: next, since: now, taken_back, connected: false };
    }
    taken.connected |= matches!(who, Actor::Ai(_)) && presence == Presence::Connection;
    *turn = taken;
    activity.0 = now;
    Ok(pause.or(resume))
}

/// Asks to change the scene now. Every tool that needs the turn goes through here first.
///
/// A person gets the turn by this alone, also from an AI, and the change goes through. An AI must have taken
/// the turn before: otherwise `taken_over` while a person keeps a scene they took back, else `turn_required`.
/// If it fails, nothing has changed.
pub fn begin_edit(
    turn: &mut Turn,
    activity: &mut Activity,
    who: &Actor,
    new_turn: TurnId,
    idle: Idle,
    now: Timestamp,
) -> Result<(Stamp, Option<ExportCue>), Error> {
    let cue = match who {
        Actor::Human => take_turn(turn, activity, who, Presence::Calls, new_turn, idle, now)?,
        Actor::Ai(_) => {
            check_export(turn, activity, who, idle, now)?;
            if turn.holder != who.clone().into() || is_over(turn, activity, idle, now) {
                return Err(Error::TurnRequired);
            }
            activity.0 = now;
            None
        }
    };
    let turn_id = turn.turn_id.ok_or(Error::TurnRequired)?;
    Ok((Stamp { by: who.clone(), at: now, turn_id }, cue))
}

/// Lets go of the scene. Does nothing if `who` does not have it.
///
/// For an AI: `turn_release`, or its connection ended. For the person: the hand-over button, closing the scene
/// or going to another one.
pub fn release_turn(turn: &mut Turn, who: &Actor, now: Timestamp) -> Option<ExportCue> {
    if turn.holder != who.clone().into() {
        return None;
    }
    let was_taken_back = turn.taken_back;
    *turn = Turn::free(now);
    was_taken_back.then_some(ExportCue::Resume)
}

/// Lets go of the scene if its holder has been idle for too long. Call it now and then, so that the editor
/// shows a free scene and the videos go on.
pub fn expire_turn(turn: &mut Turn, activity: &Activity, idle: Idle, now: Timestamp) -> Option<ExportCue> {
    if !is_over(turn, activity, idle, now) {
        return None;
    }
    let was_taken_back = turn.taken_back;
    *turn = Turn::free(now);
    was_taken_back.then_some(ExportCue::Resume)
}

/// Whether `who` may start or resume a video of this scene. An AI may not while a person keeps the scene they
/// took back (`taken_over`). No turn is needed.
pub fn check_export(
    turn: &Turn,
    activity: &Activity,
    who: &Actor,
    idle: Idle,
    now: Timestamp,
) -> Result<(), Error> {
    match who {
        Actor::Ai(_) if turn.taken_back && !is_over(turn, activity, idle, now) => {
            Err(Error::TakenOver { since: turn.since })
        }
        _ => Ok(()),
    }
}

/// The name for a new MCP session: what its program calls itself, or that with `-2`, `-3` and so on if the
/// name is in use. `in_use` should know the names of all live sessions and of the AIs that have a scene.
/// A program without a usable name is `mcp`. CLI and API names are used as given instead.
pub fn unique_name(program: &str, in_use: impl Fn(&AiName) -> bool) -> Result<AiName, Error> {
    let clean: String = program.chars().filter(|c| !c.is_control()).collect();
    let clean = clean.trim();
    let base = if clean.is_empty() { "mcp" } else { clean };
    let mut name = AiName::new(base)?;
    let mut number = 1_u32;
    while in_use(&name) {
        number += 1;
        name = AiName::new(format!("{base}-{number}"))?;
    }
    Ok(name)
}
