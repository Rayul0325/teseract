//! Everything the core and a game say to each other after the first words.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::Value;
use teseract_core::{
    Actor, ClientRole, Color, Error, ErrorBody, ErrorCode, ExportJob, ExportSettings, Falls, ForeignFormat,
    JobId, Language, Marker, NotBrought, RecordingId, RecordingInfo, RecordingState, SceneId, Sight,
    SightLine, Text, Thing, Timestamp, TrackId, TrackKind, Turn, WorkerState, WorldKind,
};

use crate::{EyeSpan, LaunchProfile, LinkError, RingInfo, WarningSpan};

/// Either direction.
pub trait LinkMessage: Serialize + DeserializeOwned + Send {
    /// The `type` names this version knows.
    const TYPES: &'static [&'static str];

    /// The ones that want an answer: exactly those with a field `id`.
    fn is_request(kind: &str) -> bool;

    /// Its `type` name.
    fn kind(&self) -> &'static str;

    /// Splits off the answer to a request.
    fn into_reply(self) -> Result<(u64, Outcome<Value>), Self>
    where
        Self: Sized;

    /// Says that a request cannot be done, because this version does not know it or cannot read it.
    fn cannot(id: u64, known: bool, problem: &str, language: Language) -> Self;
}

/// What came out of a JSON head.
#[derive(Debug, Clone, PartialEq)]
pub enum Decoded<M> {
    /// A message.
    Known(M),
    /// A kind this version does not know: a later version added it. Not an error.
    Unknown {
        /// Its `type`.
        kind: String,
        /// Set if it is a request, which needs an answer.
        id: Option<u64>,
    },
    /// A known kind with wrong contents.
    Bad(BadMessage),
}

/// Something that arrived and cannot be used.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct BadMessage {
    /// Its `type`. Empty if not even that could be read.
    pub kind: String,
    /// Set if it is a request, or an answer.
    pub id: Option<u64>,
    /// The recording it names, if that can be read.
    pub recording_id: Option<RecordingId>,
    /// For the log.
    pub problem: String,
}

impl<M: LinkMessage> Decoded<M> {
    /// Reads a JSON head. Fails only if it is not a JSON object with a `type`.
    pub fn read(head: &[u8]) -> Result<Self, LinkError> {
        #[derive(Deserialize)]
        struct Probe {
            #[serde(rename = "type")]
            kind: String,
            #[serde(default)]
            id: Option<Value>,
            #[serde(default)]
            recording_id: Option<Value>,
        }
        serde_json::from_slice(head).map(Self::Known).or_else(|problem| {
            let probe: Probe =
                serde_json::from_slice(head).map_err(|error| LinkError::BadMessage(error.to_string()))?;
            let (kind, id) = (probe.kind, probe.id.and_then(|id| id.as_u64()));
            Ok(if M::TYPES.contains(&kind.as_str()) {
                // An answer keeps its number, so that whoever waits for it learns that it was unreadable.
                let id = id.filter(|_| M::is_request(&kind) || kind == "reply");
                let recording_id = probe.recording_id.and_then(|id| serde_json::from_value(id).ok());
                Self::Bad(BadMessage { kind, id, recording_id, problem: problem.to_string() })
            } else {
                Self::Unknown { kind, id }
            })
        })
    }
}

/// The two ends of a request: `"result": …` or `"error": …`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Outcome<E> {
    /// It worked.
    Result(Value),
    /// It did not.
    Error(E),
}

/// Why a game could not do something. The core turns it into words, because the texts are there.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct GameFault {
    /// The code.
    pub error: ErrorCode,
    /// More for the log, or the name of the recording for `recording_active`. For `export_failed` there are words for
    /// `no_room` (in the graphics card), `graphics_lost`, `no_memory`, `no_land`, `other_mod` and `recording_closed`,
    /// and for `invalid_argument` for `damaged` (the recording of another mod).
    /// No personal data.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub detail: Option<String>,
}

/// The graphics card of a game stopped, and the game closes. The next game may well go on.
pub fn graphics_lost() -> Error {
    Error::ExportFailed {
        problem: Text::new(
            "그래픽 카드가 멈춰서 게임이 꺼졌어요.",
            "The graphics card stopped responding, and the game closed.",
        ),
    }
}

/// A background game ran out of memory. How much it had, only the core knows.
pub fn game_memory_full() -> Error {
    Error::ExportFailed {
        problem: Text::new(
            "뒤쪽 게임의 메모리가 다 차서 꺼졌어요.",
            "The background game ran out of memory and closed.",
        ),
    }
}

impl GameFault {
    /// The error with its words.
    pub fn into_error(self) -> Error {
        let detail = self.detail.unwrap_or_default();
        match self.error {
            ErrorCode::NotInWorld => Error::NotInWorld,
            ErrorCode::NotRecording => Error::NotRecording,
            ErrorCode::NotEnoughMemory => game_memory_full(),
            ErrorCode::ClientBusy => Error::ClientBusy(teseract_core::BusyReason::WatchingReplay),
            ErrorCode::RecordingActive => Error::RecordingActive { name: detail },
            ErrorCode::ExportFailed => match detail.as_str() {
                "graphics_lost" => graphics_lost(),
                "no_memory" => game_memory_full(),
                "no_land" => Error::ExportFailed {
                    problem: Text::new(
                        "게임이 화면에 보일 땅을 계속 찾지 못했어요. 다른 모드 때문일 수 있어요.",
                        "The game kept failing to find the land in view. Another mod may be the reason.",
                    ),
                },
                "recording_closed" => Error::ExportFailed {
                    problem: Text::new(
                        "영상을 그리는 동안 녹화본이 닫혔어요.",
                        "The recording was closed while the video was being drawn.",
                    ),
                },
                // The size belongs to the video, so going on would not help.
                "no_room" => Error::ExportImpossible {
                    problem: Text::new(
                        "이 크기로 그리기에는 그래픽 메모리가 모자라요.",
                        "The graphics card has too little memory for this size.",
                    ),
                    fix: Text::new(
                        "크기를 줄여서 새로 내보내 주세요(export_start).",
                        "Make a new video with a smaller size (export_start).",
                    ),
                },
                "other_mod" => Error::ExportImpossible {
                    problem: Text::new(
                        "다른 모드가 게임을 바꿔 놓아서 영상을 그릴 수 없어요.",
                        "Another mod changes the game in a way that makes drawing videos impossible.",
                    ),
                    fix: Text::new(
                        "최근에 넣은 모드를 하나씩 빼고 게임을 다시 켜 주세요. 어느 부분이 부딪히는지는 게임 로그에 있어요.",
                        "Remove the mods you added last, one by one, and start the game again. The log of the game says which part does not fit.",
                    ),
                },
                _ => Error::ExportFailed {
                    problem: Text::new(
                        "게임이 화면을 그리다가 멈췄어요.",
                        "The game stopped while drawing the pictures.",
                    ),
                },
            },
            // It could take the recording of another mod apart no further.
            ErrorCode::InvalidArgument if detail == "damaged" => Error::import_damaged(),
            code => Error::internal(format!("the game answered {code}: {detail}")),
        }
    }
}

macro_rules! names {
    ($($(#[$meta:meta])* pub enum $name:ident { $($(#[$vmeta:meta])* $variant:ident,)+ })+) => {$(
        $(#[$meta])*
        #[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
        #[serde(rename_all = "snake_case")]
        pub enum $name { $($(#[$vmeta])* $variant,)+ }
    )+};
}

names! {
    /// Where the player is.
    pub enum Place {
        /// No world is open.
        Menu,
        /// A world on this computer.
        World,
        /// A server.
        Server,
        /// A recording is being played.
        Replay,
    }

    /// What a tool may ask of a recording in progress.
    pub enum RecordAction {
        /// Begin.
        Start,
        /// Stop for a moment.
        Pause,
        /// Go on.
        Resume,
        /// End it and keep it.
        Stop,
        /// End it and throw it away.
        Cancel,
        /// Mark this moment.
        Marker,
    }

    /// Why one side ends the link.
    pub enum GoodbyeReason {
        /// The program closes. A game that says this does not come back.
        Closing,
        /// The core makes room for the newer one in the mod: start it when the lock is free.
        ReplaceCore,
        /// The other side sent something it must never send.
        BadPeer,
    }

    /// Where an export is, as the game sees it.
    pub enum ExportGameState {
        /// Drawing.
        Running,
        /// Stopped after `next_frame - 1`.
        Paused,
        /// The last frame was sent.
        Done,
        /// Cannot go on.
        Failed,
        /// Stopped for good because the core asked.
        Cancelled,
    }

    /// One sample of sound. Little-endian, left before right.
    pub enum SoundFormat {
        /// 16-bit whole numbers.
        S16le,
        /// 32-bit floating point, 1.0 is full volume. Louder is allowed; the core brings it down.
        F32le,
    }

    /// How a game draws.
    pub enum Graphics {
        /// Without any window in a background game.
        Vulkan,
        /// With a window that is never shown in a background game.
        Opengl,
    }

    /// A list the editor may be showing.
    pub enum Library {
        /// Names, markers, new and deleted recordings.
        Recordings,
        /// New, renamed and deleted scenes.
        Scenes,
        /// The trash.
        Trash,
        /// The settings.
        Settings,
    }
}

/// The scene a camera belongs to.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CameraSource {
    /// A scene as it is now. Changes are sent again.
    SceneId(SceneId),
    /// The scene of an export, as it was when the video was asked for. Never changes.
    JobId(JobId),
}

/// The sound of an export.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct SoundShape {
    /// Samples per second, for each side.
    pub rate: u32,
    /// 2: left and right.
    pub channels: u32,
    /// One sample.
    pub format: SoundFormat,
}

/// Everything a game needs to know to draw one video.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ExportOrder {
    /// The job.
    pub job_id: JobId,
    /// What to play.
    pub recording_id: RecordingId,
    /// Size, frame rate, what to show, sound.
    pub settings: ExportSettings,
    /// `Scene::visible`. Left out if the scene says nothing.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub visible: BTreeMap<Thing, bool>,
    /// Scene time of frame 0, in seconds. Frame `i` is at `start + i / fps`.
    pub start: f64,
    /// The first frame to draw. Above 0 when a video goes on.
    pub first_frame: u64,
    /// The frames of the whole video. The last one is `frames_total - 1`.
    pub frames_total: u64,
    /// Where the pictures go.
    pub ring: RingInfo,
    /// The sound that comes with every frame. `null`: none.
    pub sound: Option<SoundShape>,
}

/// The answer to `preview_request`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct PreviewDone {
    /// What this game cannot show of the scene, see [`teseract_core::not_shown`].
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub without: Vec<String>,
}

/// The answer to `sight_request`.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct SightDone {
    /// One for each line.
    pub seen: Vec<Sight>,
}

/// The facts a game needs before it can play a recording.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ReplayInfo {
    /// The recording.
    pub info: RecordingInfo,
    /// Every tick from which playing can start, smallest first.
    pub start_ticks: Vec<u64>,
    /// The server resource packs it used, by their SHA-256.
    pub packs: Vec<String>,
}

/// What a piece of a stream holds.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "item", rename_all = "snake_case")]
#[allow(missing_docs)]
pub enum StreamItem {
    /// The whole state of the world before `tick` runs.
    StartState { tick: u64 },
    /// What the game received in these ticks, the last one included.
    Packets { from_tick: u64, to_tick: u64 },
    /// What the player did in these ticks.
    OwnActions { from_tick: u64, to_tick: u64 },
    /// A resource pack from this byte on.
    Pack { offset: u64 },
    /// Things of a recording of another mod in the order in which they belong into the game, see [`crate::ForeignItems`].
    Import {},
}

/// The answer to `import_begin`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Imported {
    /// What could not come along.
    #[serde(default)]
    pub without: Vec<NotBrought>,
}

/// One step of a recording in progress. They are numbered, and the core gets each exactly once.
///
/// `more` cuts large bodies: the next step continues the same body, and only the last one has `more: false`.
/// Nothing may come in between. If something does, the body was never finished and is thrown away as a whole.
///
/// `packets` and `own_actions` are the units of playing: nobody can begin in the middle of one. Cut both at the
/// same ticks and send both before the next ones, or there is no place for a restart point.
///
/// `by` is who asked for it.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "event", rename_all = "snake_case")]
#[allow(missing_docs)]
pub enum RecordingEvent {
    /// Always number 0.
    Started {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        name: Option<String>,
        world_kind: WorldKind,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        server_address: Option<String>,
        at: Timestamp,
        by: Actor,
    },
    /// Body: the whole state of the world before `tick` runs. After the start and after every pause.
    StartState {
        tick: u64,
        more: bool,
    },
    /// Body: the same for a tick in the middle, to jump to. It may come some seconds after the packets of its tick, and
    /// nothing is lost without it. `packets` and `own_actions` are cut at this tick.
    RestartPoint {
        tick: u64,
        more: bool,
    },
    /// Body: what the game received in these ticks, the last one included.
    Packets {
        from_tick: u64,
        to_tick: u64,
        more: bool,
    },
    /// Body: what the player did in these ticks.
    OwnActions {
        from_tick: u64,
        to_tick: u64,
        more: bool,
    },
    /// Body: whole rows of [`crate::encode_summary`].
    Summary {
        from_tick: u64,
        to_tick: u64,
    },
    /// The world uses this server resource pack from now on. The file itself travels apart, see `pack_offer`.
    ResourcePack {
        tick: u64,
        sha256: String,
        size: u64,
    },
    Marker {
        marker: Marker,
        by: Actor,
    },
    Paused {
        tick: u64,
        by: Actor,
    },
    Resumed {
        tick: u64,
        by: Actor,
    },
    /// The last step. `complete` is false if the game had to give up, for example because the core was away
    /// for too long: the recording then ends as `recovered`.
    Stopped {
        tick: u64,
        by: Actor,
        complete: bool,
    },
    /// The last step.
    Cancelled {
        tick: u64,
        by: Actor,
    },
}

impl RecordingEvent {
    /// For steps with a body that may be cut: whether more of it follows.
    pub const fn more(&self) -> bool {
        matches!(
            self,
            Self::StartState { more: true, .. }
                | Self::RestartPoint { more: true, .. }
                | Self::Packets { more: true, .. }
                | Self::OwnActions { more: true, .. }
        )
    }

    /// The same step with another `more`. Steps that cannot be cut stay as they are.
    #[must_use]
    pub fn with_more(mut self, value: bool) -> Self {
        if let Self::StartState { more, .. }
        | Self::RestartPoint { more, .. }
        | Self::Packets { more, .. }
        | Self::OwnActions { more, .. } = &mut self
        {
            *more = value;
        }
        self
    }

    /// Whether the body of this kind of step may be cut into pieces.
    pub const fn can_be_cut(&self) -> bool {
        matches!(
            self,
            Self::StartState { .. }
                | Self::RestartPoint { .. }
                | Self::Packets { .. }
                | Self::OwnActions { .. }
        )
    }

    /// Whether nothing can follow it.
    pub const fn is_last(&self) -> bool {
        matches!(self, Self::Stopped { .. } | Self::Cancelled { .. })
    }

    /// The state after this step, if it changes.
    pub const fn new_state(&self) -> Option<RecordingState> {
        match self {
            Self::Started { .. } | Self::Resumed { .. } => Some(RecordingState::Recording),
            Self::Paused { .. } => Some(RecordingState::Paused),
            Self::Stopped { complete: true, .. } => Some(RecordingState::Finished),
            Self::Stopped { complete: false, .. } => Some(RecordingState::Recovered),
            Self::Cancelled { .. } => Some(RecordingState::Cancelled),
            _ => None,
        }
    }
}

macro_rules! messages {
    ($(#[$meta:meta])* pub enum $name:ident, fault $fault:ty { $(
        $(#[$vmeta:meta])* $variant:ident = $text:literal { $($(#[$fmeta:meta])* $field:ident: $type:ty,)* }
    )+ }) => {
        $(#[$meta])*
        #[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
        #[serde(tag = "type")]
        #[allow(missing_docs)]
        pub enum $name {
            $($(#[$vmeta])* #[serde(rename = $text)] $variant { $($(#[$fmeta])* $field: $type,)* },)+
            /// The answer to a request of the other side. Can have a body, if the request says so.
            #[serde(rename = "reply")]
            Reply { id: u64, #[serde(flatten)] outcome: Outcome<$fault> },
        }

        impl LinkMessage for $name {
            const TYPES: &'static [&'static str] = &[$($text,)+ "reply"];

            fn is_request(kind: &str) -> bool {
                const FIELDS: &[(&str, &[&str])] = &[$(($text, &[$(stringify!($field)),*])),+];
                FIELDS.iter().any(|(name, fields)| *name == kind && fields.contains(&"id"))
            }

            fn kind(&self) -> &'static str {
                match self { $(Self::$variant { .. } => $text,)+ Self::Reply { .. } => "reply" }
            }

            fn into_reply(self) -> Result<(u64, Outcome<Value>), Self> {
                match self {
                    Self::Reply { id, outcome: Outcome::Result(value) } => Ok((id, Outcome::Result(value))),
                    Self::Reply { id, outcome: Outcome::Error(error) } => {
                        // These plain structs always become JSON.
                        Ok((id, Outcome::Error(serde_json::to_value(error).unwrap_or_default())))
                    }
                    other => Err(other),
                }
            }

            fn cannot(id: u64, known: bool, problem: &str, language: Language) -> Self {
                Self::Reply { id, outcome: Outcome::Error(<$fault>::cannot(known, problem, language)) }
            }
        }
    };
}

trait Cannot {
    fn cannot(known: bool, problem: &str, language: Language) -> Self;
}

impl Cannot for GameFault {
    fn cannot(known: bool, problem: &str, _language: Language) -> Self {
        let error = if known { ErrorCode::Internal } else { ErrorCode::Unsupported };
        Self { error, detail: Some(problem.to_owned()) }
    }
}

impl Cannot for ErrorBody {
    fn cannot(known: bool, problem: &str, language: Language) -> Self {
        let error = if known {
            Error::internal(problem)
        } else {
            Error::Unsupported {
                problem: Text::new(
                    "지금 도는 Teseract가 모르는 일이에요.",
                    "The running Teseract does not know this.",
                ),
                fix: Text::new(
                    "게임과 Teseract를 모두 껐다 켜 주세요.",
                    "Close the game and Teseract, then start them again.",
                ),
            }
        };
        error.body(language)
    }
}

messages! {
    /// What a game says to the core. An `id` always marks a request; the core answers with [`ToGame::Reply`].
    pub enum ToCore, fault GameFault {
        /// The last message before the game closes the link on purpose. Everything else must be done by then: see
        /// [`crate::LEAVE_WAIT`].
        Goodbye = "goodbye" { reason: GoodbyeReason, }
        /// Where the player is and what is open. After the welcome, on every change, and at most every
        /// 5 seconds while the player does something. `used_ms_ago` is the time since the last key or click.
        GameState = "game_state" {
            place: Place,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            open_recording: Option<RecordingId>,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            open_scene: Option<SceneId>,
            used_ms_ago: u64,
            /// The language that the player chose in the game, such as `ko_kr`. What the core tells this game is in it.
            #[serde(default, skip_serializing_if = "Option::is_none")]
            language: Option<String>,
        }
        /// Only from a background game, on every change. `graphics` is how it really draws, as soon as it knows. That can
        /// be `vulkan` although the user's game uses OpenGL, where OpenGL does not work without a screen.
        WorkerState = "worker_state" {
            state: WorkerState,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            graphics: Option<Graphics>,
        }
        /// Only from the user's game, once after the welcome.
        LaunchProfile = "launch_profile" { profile: LaunchProfile, }
        /// The editor uses a tool. Same names, arguments and results as everywhere else.
        ToolCall = "tool_call" { id: u64, tool: String, args: Value, }
        /// The request of this side with the `id` `request` is no longer needed. It still gets its answer.
        Cancel = "cancel" { request: u64, }

        /// One numbered step of a recording in progress.
        Recording = "recording" { recording_id: RecordingId, seq: u64, #[serde(flatten)] event: RecordingEvent, }
        /// After a break: the game still has this recording. The core answers with `recording_ack`, which says where
        /// to go on, or with `recording_ended`.
        RecordingContinue = "recording_continue" { recording_id: RecordingId, }
        /// The game has this resource pack. The core answers with `pack_next`.
        PackOffer = "pack_offer" { sha256: String, size: u64, }
        /// Body: a piece of a pack, only after a `pack_next` that asks for it.
        PackPart = "pack_part" { sha256: String, offset: u64, }

        /// Asks for the thumbnails of all scenes of a recording. Each one there is comes as `thumbnail`, then the
        /// answer `{count}`.
        ThumbnailsGet = "thumbnails_get" { id: u64, recording_id: RecordingId, }

        /// Asks for the facts about a recording. The result is a [`ReplayInfo`].
        ReplayOpen = "replay_open" { id: u64, recording_id: RecordingId, }
        /// Sends the recording from the best start before `tick` on, as the stream `stream`. See `stream_data`.
        ReplayRead = "replay_read" { stream: u64, recording_id: RecordingId, tick: u64, credit: u64, }
        /// Sends the recording of another mod that `import_begin` named, as the stream `stream`. It can be read once.
        ImportRead = "import_read" { stream: u64, recording_id: RecordingId, credit: u64, }
        /// Sends a resource pack as the stream `stream`.
        PackRead = "pack_read" { stream: u64, sha256: String, credit: u64, }
        /// The game used up this many bytes, so the core may send as many more.
        StreamCredit = "stream_credit" { stream: u64, bytes: u64, }
        /// Nothing more of this stream, please. Pieces already on their way still arrive.
        StreamClose = "stream_close" { stream: u64, }
        /// The user's game came by this tick while it played the recording, and has the state before it. That follows as
        /// `restart_point` with this `id` as its `order`. The answer comes when it is saved, or if it is not wanted.
        KeepRestartPoint = "keep_restart_point" { id: u64, recording_id: RecordingId, tick: u64, }
        /// Body: the whole state before `tick`, which must be one of the ticks of the `make_restart_points` or the
        /// `keep_restart_point` whose `id` is `order`. The core refuses any other. In pieces, all of one tick in a row. After
        /// the last tick of a `make_restart_points` comes the `reply`.
        RestartPoint = "restart_point" { order: u64, tick: u64, more: bool, }

        /// Asks for the camera of the frames `start + i / fps` for `i` below `count`. The core sends
        /// `camera_frames`, and again whenever the scene changes. The same `watch` with a higher `range` moves it;
        /// every answer names the `range` it belongs to.
        CameraWatch = "camera_watch" {
            watch: u64,
            range: u64,
            of: CameraSource,
            start: f64,
            fps: f64,
            count: u32,
            /// The cameras are worked out as if the scene had no other tracks than these. For somebody who wants to
            /// see one track alone; the scene and its videos know nothing of it.
            #[serde(default, skip_serializing_if = "Option::is_none")]
            only: Option<Vec<TrackId>>,
            /// Keyframes that somebody is dragging, as `keyframes_set_bulk` takes them. The cameras are worked out as
            /// if they were there already; the scene and its videos know nothing of it.
            #[serde(default, skip_serializing_if = "Option::is_none")]
            draft: Option<Vec<Value>>,
        }
        /// Ends it.
        CameraUnwatch = "camera_unwatch" { watch: u64, }

        /// Body: picture `index` of the `preview_request` whose `id` is `order`, as PNG. After the last one comes the `reply`.
        PreviewPicture = "preview_picture" {
            order: u64,
            index: u32,
            /// Something that belongs on the picture did not come in time, such as a piece of land.
            #[serde(default, skip_serializing_if = "std::ops::Not::not")]
            incomplete: bool,
            /// Some of the land that this camera looks at is not in the recording at this moment, because it had not arrived
            /// yet. It is there from this tick on.
            #[serde(default, skip_serializing_if = "Option::is_none")]
            land_from: Option<u64>,
        }
        /// Frame `frame` lies in `slot` of the shared file. Body: the sound of this frame.
        /// `bottom_up` says that the first row in the file is the lowest one of the picture.
        ExportFrame = "export_frame" {
            job_id: JobId,
            generation: u64,
            slot: u32,
            frame: u64,
            bottom_up: bool,
            /// Something that belongs on the picture did not come in time, such as a piece of land.
            #[serde(default, skip_serializing_if = "std::ops::Not::not")]
            incomplete: bool,
            /// Some of the land that this camera looks at is not in the recording at this moment, because it had not arrived
            /// yet. It is there from this tick on.
            #[serde(default, skip_serializing_if = "Option::is_none")]
            land_from: Option<u64>,
        }
        /// An export changed. `generation` is that of the `ring` in its order, so that a late word about an earlier
        /// order of the same job is not taken for one about the present order. `next_frame` is the first frame that
        /// was not sent.
        ExportState = "export_state" {
            job_id: JobId,
            generation: u64,
            state: ExportGameState,
            next_frame: u64,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            error: Option<GameFault>,
            /// With `running` and `done`: what this game cannot show of the scene, see [`teseract_core::not_shown`].
            #[serde(default, skip_serializing_if = "Vec::is_empty")]
            without: Vec<String>,
        }
    }
}

messages! {
    /// What the core says to a game. An `id` always marks a request; the game answers with [`ToCore::Reply`].
    pub enum ToGame, fault ErrorBody {
        /// The last message before the core closes the link on purpose.
        Goodbye = "goodbye" { reason: GoodbyeReason, }
        /// The request of this side with the `id` `request` is no longer needed. It still gets its answer.
        Cancel = "cancel" { request: u64, }

        /// Someone used a recording tool. The game does it at once, sends the matching `recording` step, and
        /// answers with `{recording_id, tick}`, for a marker also `marker_id`.
        RecordingControl = "recording_control" {
            id: u64,
            action: RecordAction,
            by: Actor,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            name: Option<String>,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            label: Option<String>,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            color: Option<Color>,
        }
        /// Every step below `next` is safely on the disk, so the game may forget it. With `resend` the game sends
        /// everything from `next` on again. `next` is never in the middle of a body that was cut into pieces.
        RecordingAck = "recording_ack" { recording_id: RecordingId, next: u64, resend: bool, }
        /// The core closed this recording, for example because the break was too long or a step was unusable. Nothing
        /// more can be added: stop recording and tell the player.
        RecordingEnded = "recording_ended" { recording_id: RecordingId, state: RecordingState, }
        /// This recording cannot be written at the moment, for example because the disk is full. It waits in memory
        /// and is tried again. Without `problem`, it can be written again. Tell the player.
        RecordingProblem = "recording_problem" {
            recording_id: RecordingId,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            problem: Option<ErrorBody>,
        }
        /// Send the piece of this pack that starts at `offset`. `done`: the core has all of it.
        PackNext = "pack_next" { sha256: String, offset: u64, done: bool, }

        /// Open this recording and stop at its beginning. `by` is who caused it, here and below: the user's game
        /// only ever gets it from the user.
        OpenRecording = "open_recording" { id: u64, recording_id: RecordingId, by: Actor, }
        /// Close whatever recording is open.
        CloseRecording = "close_recording" { id: u64, by: Actor, }
        /// Play this finished recording and send a `restart_point` for each of these ticks, smallest first. The
        /// core chooses them, see [`crate::RestartTicks`]. Only a background game gets it.
        MakeRestartPoints = "make_restart_points" { id: u64, recording_id: RecordingId, ticks: Vec<u64>, }
        /// Make a recording out of one of another mod. Ask for it with `import_read`, and send it as `recording` steps with this
        /// `recording_id`, from `started` to `stopped`. Then comes the answer, see [`Imported`]. Only a background game gets it.
        ImportBegin = "import_begin" { id: u64, recording_id: RecordingId, format: ForeignFormat, name: String, }
        /// Body: a piece of the stream. `more`: the next piece continues the same item.
        StreamData = "stream_data" { stream: u64, #[serde(flatten)] item: StreamItem, more: bool, }
        /// The stream is over: all was sent, or `error`.
        StreamEnd = "stream_end" {
            stream: u64,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            error: Option<ErrorBody>,
        }

        /// Body: `count` cameras from frame `first` on, see [`crate::encode_cameras`]. `revision` grows with every
        /// change of the scene. An answer with an older `range` or a smaller `revision` than the last is out of
        /// date.
        CameraFrames = "camera_frames" {
            watch: u64,
            range: u64,
            revision: u64,
            first: u32,
            count: u32,
            #[serde(default, skip_serializing_if = "Vec::is_empty")]
            warnings: Vec<WarningSpan>,
            #[serde(default, skip_serializing_if = "Vec::is_empty")]
            eyes: Vec<EyeSpan>,
            /// What the body has behind the cameras, see [`crate::LookHead`].
            #[serde(default, skip_serializing_if = "Vec::is_empty")]
            look: Vec<TrackKind>,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            falls: Option<Falls>,
        }
        /// This watch is over, for example because the scene was deleted.
        CameraEnd = "camera_end" { watch: u64, range: u64, error: ErrorBody, }

        /// Draw one picture for each camera. Body: `count` cameras. The game sends them as `preview_picture`, and answers
        /// with a [`PreviewDone`].
        PreviewRequest = "preview_request" {
            id: u64,
            recording_id: RecordingId,
            count: u32,
            width: u32,
            height: u32,
            show_hud: bool,
            show_hand: bool,
            show_nametags: bool,
            #[serde(default, skip_serializing_if = "std::ops::Not::not")]
            show_chat: bool,
            #[serde(default, skip_serializing_if = "std::ops::Not::not")]
            show_boss_bar: bool,
            #[serde(default, skip_serializing_if = "std::ops::Not::not")]
            show_scoreboard: bool,
            #[serde(default, skip_serializing_if = "std::ops::Not::not")]
            show_titles: bool,
            #[serde(default, skip_serializing_if = "std::ops::Not::not")]
            show_action_bar: bool,
            #[serde(default, skip_serializing_if = "std::ops::Not::not")]
            show_hotbar: bool,
            /// `Scene::visible`.
            #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
            visible: BTreeMap<Thing, bool>,
            #[serde(default, skip_serializing_if = "Vec::is_empty")]
            eyes: Vec<EyeSpan>,
            #[serde(default, skip_serializing_if = "Vec::is_empty")]
            look: Vec<TrackKind>,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            falls: Option<Falls>,
        }
        /// Go to this tick and say what the lines meet, in the same order: the result is a [`SightDone`]. No picture is
        /// taken. Only to a background game.
        SightRequest = "sight_request" { id: u64, recording_id: RecordingId, tick: u64, lines: Vec<SightLine>, }
        /// Get ready to draw this video, answer, and start.
        ExportBegin = "export_begin" { id: u64, by: Actor, order: ExportOrder, }
        /// The core has copied the picture. The slot may be used again.
        ExportSlotFree = "export_slot_free" { job_id: JobId, generation: u64, slot: u32, }
        /// Stop after the present frame but keep everything ready.
        ExportPause = "export_pause" { job_id: JobId, }
        /// Go on.
        ExportResume = "export_resume" { job_id: JobId, by: Actor, }
        /// Stop drawing and let go of the recording and the picture file. Only this drawing ends. The job may go on
        /// later with a new `export_begin`, here or in another game. The game always says `cancelled`, also if it was
        /// still opening the recording or has nothing to stop.
        ExportCancel = "export_cancel" { job_id: JobId, }

        /// Only to a background game: close.
        WorkerStop = "worker_stop" {}

        /// The turn of a scene changed.
        TurnChanged = "turn_changed" { scene_id: SceneId, turn: Turn, }
        /// The contents of a scene changed.
        SceneChanged = "scene_changed" {
            scene_id: SceneId,
            recording_id: RecordingId,
            revision: u64,
            by: Actor,
        }
        /// An export moved on or changed its state.
        ExportChanged = "export_changed" { job: ExportJob, }
        /// Someone other than the player did this to the recording of this game. Shown as a small note.
        RecordingNotice = "recording_notice" { action: RecordAction, by: Actor, }
        /// Body: PNG. The last preview an AI got of this scene, small, for the list of scenes. Comes whenever there
        /// is a new one, and after `thumbnails_get`. `at` is when it was made. Both are left out if the core does not
        /// know them any more; `by` is after `thumbnails_get`.
        Thumbnail = "thumbnail" {
            scene_id: SceneId,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            by: Option<Actor>,
            #[serde(default, skip_serializing_if = "Option::is_none")]
            at: Option<Timestamp>,
        }
        /// A list changed. Ask for it again if it is on the screen.
        LibraryChanged = "library_changed" { what: Library, }
    }
}

impl ToCore {
    /// Whether a game of this role may say it. The user's game is not a worker, and a worker does not edit. It sends steps of a
    /// recording only for one that it brings in, which the core checks.
    pub const fn fits_role(&self, role: ClientRole) -> bool {
        match role {
            ClientRole::Main => !matches!(self, Self::WorkerState { .. } | Self::ImportRead { .. }),
            ClientRole::Worker => !matches!(
                self,
                Self::LaunchProfile { .. }
                    | Self::KeepRestartPoint { .. }
                    | Self::RecordingContinue { .. }
                    | Self::ToolCall { .. }
            ),
        }
    }
}

impl ToGame {
    /// Whether it may go to a game of this role. This is where the user's game is kept free (spec 10): it draws and
    /// opens things only when the user asked for it. Recording is the one thing others may ask of it.
    pub fn fits_role(&self, role: ClientRole) -> bool {
        match role {
            ClientRole::Main => match self {
                Self::PreviewRequest { .. }
                | Self::SightRequest { .. }
                | Self::MakeRestartPoints { .. }
                | Self::ImportBegin { .. }
                | Self::WorkerStop {} => false,
                Self::OpenRecording { by, .. }
                | Self::CloseRecording { by, .. }
                | Self::ExportBegin { by, .. }
                | Self::ExportResume { by, .. } => *by == Actor::Human,
                _ => true,
            },
            ClientRole::Worker => {
                !matches!(self, Self::RecordingControl { .. } | Self::RecordingNotice { .. })
            }
        }
    }
}
