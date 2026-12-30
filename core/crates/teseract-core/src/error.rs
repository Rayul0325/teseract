use std::fmt;

use serde::{Deserialize, Serialize};

use crate::names::named_enum;
use crate::{AiName, Language, Text, Timestamp, Words};

named_enum! {
    /// The fixed error codes.
    pub enum ErrorCode {
        /// The thing asked for does not exist.
        NotFound = "not_found",
        /// An argument is missing, misspelled or out of range.
        InvalidArgument = "invalid_argument",
        /// A person has it open in the editor, or a video of it is not done yet.
        InUse = "in_use",
        /// This version cannot do that.
        Unsupported = "unsupported",
        /// The key is missing or wrong, or the request came from a web page.
        Unauthorized = "unauthorized",
        /// The tool needs the turn of the scene.
        TurnRequired = "turn_required",
        /// Another AI has the turn.
        TurnHeld = "turn_held",
        /// A person took the scene back and still has it.
        TakenOver = "taken_over",
        /// No game of the user is connected.
        NoClient = "no_client",
        /// The game is not in a world or on a server.
        NotInWorld = "not_in_world",
        /// The game cannot do it right now.
        ClientBusy = "client_busy",
        /// The recording belongs to another Minecraft version.
        VersionMismatch = "version_mismatch",
        /// No remembered way to start a background game.
        NoGameProfile = "no_game_profile",
        /// Too little free memory for a background game.
        NotEnoughMemory = "not_enough_memory",
        /// It is being recorded right now.
        RecordingActive = "recording_active",
        /// Nothing is being recorded.
        NotRecording = "not_recording",
        /// ffmpeg was neither found nor downloaded.
        FfmpegUnavailable = "ffmpeg_unavailable",
        /// A video could not be finished.
        ExportFailed = "export_failed",
        /// No room left on the disk.
        DiskFull = "disk_full",
        /// The running core is older than the installed mod and still has work to do.
        CoreOutdated = "core_outdated",
        /// A mistake in Teseract itself.
        Internal = "internal",
    }
}

/// What a tool answers when it fails: always these three fields.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ErrorBody {
    /// The fixed code.
    pub error: ErrorCode,
    /// What happened, in plain words.
    pub message: String,
    /// What to do next, in plain words.
    pub hint: String,
}

impl ErrorBody {
    /// The same without names of tools and arguments in brackets, for whoever reads it in a game.
    #[must_use]
    pub fn for_people(self) -> Self {
        Self { error: self.error, message: without_names(&self.message), hint: without_names(&self.hint) }
    }
}

/// The kind of thing [`Error::NotFound`] could not find.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[allow(missing_docs)]
pub enum Item {
    Recording,
    Marker,
    Scene,
    Track,
    Keyframe,
    Turn,
    ExportJob,
    TrashItem,
    Game,
    Entity,
    Tool,
}

impl Item {
    /// Every kind.
    pub const ALL: &'static [Self] = &[
        Self::Recording,
        Self::Marker,
        Self::Scene,
        Self::Track,
        Self::Keyframe,
        Self::Turn,
        Self::ExportJob,
        Self::TrashItem,
        Self::Game,
        Self::Entity,
        Self::Tool,
    ];

    /// Name in Korean (with its object particle), name in English, and where to look instead.
    const fn words(self) -> (&'static str, &'static str, &'static str) {
        match self {
            Self::Recording => ("녹화본을", "recording", "recordings_list"),
            Self::Marker => ("마커를", "marker", "markers_list"),
            Self::Scene => ("장면을", "scene", "scenes_list"),
            Self::Track => ("트랙을", "track", "scene_get"),
            Self::Keyframe => ("키프레임을", "keyframe", "scene_get"),
            Self::Turn => ("차례를", "turn", "scene_get"),
            Self::ExportJob => ("영상 작업을", "video export", "exports_list"),
            Self::TrashItem => ("휴지통 항목을", "trash item", "trash_list"),
            Self::Game => ("게임을", "game", "status"),
            Self::Entity => ("생물을", "entity", "summary_entities_in_range"),
            Self::Tool => ("도구를", "tool", "teseract --help"),
        }
    }
}

/// Why a game is busy.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BusyReason {
    /// The user's game is showing a replay, so it cannot record.
    WatchingReplay,
    /// Every background game kept working for too long.
    WorkersBusy,
}

/// Everything that can go wrong, with the details its text needs.
///
/// Inside the program errors travel as this type. Where an answer leaves the program,
/// [`Error::body`] turns it into text in the chosen language. `Display` is for logs.
#[derive(Debug, Clone, PartialEq)]
#[allow(missing_docs)]
pub enum Error {
    NotFound {
        what: Item,
        id: String,
    },
    /// The recordings or exports live in `folder`, which cannot be reached, such as on a disk that is not
    /// connected. Its code is `not_found`.
    FolderMissing {
        folder: String,
    },
    /// Usually made with [`Error::invalid`].
    InvalidArgument {
        problem: Text,
        fix: Text,
        /// The same for people who use the editor and know no names of tools and arguments. See [`Error::for_people`].
        plain: Option<Box<(Text, Text)>>,
    },
    /// `name` is the recording or scene that is open.
    InUse {
        name: String,
    },
    Unsupported {
        problem: Text,
        fix: Text,
    },
    Unauthorized,
    TurnRequired,
    TurnHeld {
        holder: AiName,
    },
    /// `since` is when the person took the scene back. The text says how long ago that is when it is made;
    /// the exact time is here and in [`crate::Turn::since`].
    TakenOver {
        since: Timestamp,
    },
    NoClient,
    NotInWorld,
    ClientBusy(BusyReason),
    /// `recorded` is the full version of the recording, `needed` the version family that can play it.
    VersionMismatch {
        recorded: String,
        needed: String,
    },
    NoGameProfile,
    NotEnoughMemory {
        needed_gb: f64,
        free_gb: f64,
    },
    /// A background game used up what it may have, `has_gb`. `needs_gb` is what to set. Its code is `not_enough_memory`.
    WorkerMemoryFull {
        has_gb: f64,
        needs_gb: f64,
    },
    /// A background game closed or stopped answering, and so did the one started in its place. `problem` says
    /// what happened, for people. Its code is `internal`; a video says [`Error::ExportFailed`] instead.
    WorkerFailed {
        problem: Text,
    },
    /// `name` is the recording in progress.
    RecordingActive {
        name: String,
    },
    NotRecording,
    FfmpegUnavailable,
    ExportFailed {
        problem: Text,
    },
    /// The same code, but going on would end in the same way. `fix` says what helps instead.
    ExportImpossible {
        problem: Text,
        fix: Text,
    },
    DiskFull {
        folder: String,
    },
    /// `running` is the old core, `installed` the new mod.
    CoreOutdated {
        running: String,
        installed: String,
    },
    /// `detail` goes to the log only, never to the user.
    Internal {
        detail: String,
    },
}

impl Error {
    /// A wrong argument: what is wrong and what to do about it.
    pub fn invalid(problem: Text, fix: Text) -> Self {
        Self::InvalidArgument { problem, fix, plain: None }
    }

    /// A recording of another mod that somebody wants to bring in is broken.
    pub fn import_damaged() -> Self {
        Self::invalid(
            Text::new(
                "이 녹화본은 깨져 있어서 가져올 수 없어요.",
                "This recording is damaged and cannot be brought in.",
            ),
            Text::new(
                "원래 프로그램에서 이 녹화본이 열리는지 확인하고, 원래 파일을 다시 골라 주세요.",
                "Check that the original program can open this recording, and choose the original file again.",
            ),
        )
    }

    /// Other words for [`Error::plain_body`], where the usual ones speak of tools and arguments.
    #[must_use]
    pub fn for_people(self, problem: Text, fix: Text) -> Self {
        match self {
            Self::InvalidArgument { problem: a, fix: b, .. } => {
                Self::InvalidArgument { problem: a, fix: b, plain: Some(Box::new((problem, fix))) }
            }
            other => other,
        }
    }

    /// A mistake in Teseract itself. `detail` is for the log.
    pub fn internal(detail: impl fmt::Display) -> Self {
        Self::Internal { detail: detail.to_string() }
    }

    pub(crate) fn not_one_of(got: &str, names: &[&str]) -> Self {
        let names = names.join(", ");
        Self::invalid(
            Text::new(
                format!("고를 수 없는 값이에요: {got}."),
                format!("This is not one of the choices: {got}."),
            ),
            Text::new(
                format!("이 가운데 하나를 넣어 주세요: {names}."),
                format!("Use one of these: {names}."),
            ),
        )
    }

    /// The fixed code.
    pub fn code(&self) -> ErrorCode {
        match self {
            Self::NotFound { .. } | Self::FolderMissing { .. } => ErrorCode::NotFound,
            Self::InvalidArgument { .. } => ErrorCode::InvalidArgument,
            Self::InUse { .. } => ErrorCode::InUse,
            Self::Unsupported { .. } => ErrorCode::Unsupported,
            Self::Unauthorized => ErrorCode::Unauthorized,
            Self::TurnRequired => ErrorCode::TurnRequired,
            Self::TurnHeld { .. } => ErrorCode::TurnHeld,
            Self::TakenOver { .. } => ErrorCode::TakenOver,
            Self::NoClient => ErrorCode::NoClient,
            Self::NotInWorld => ErrorCode::NotInWorld,
            Self::ClientBusy(_) => ErrorCode::ClientBusy,
            Self::VersionMismatch { .. } => ErrorCode::VersionMismatch,
            Self::NoGameProfile => ErrorCode::NoGameProfile,
            Self::NotEnoughMemory { .. } | Self::WorkerMemoryFull { .. } => ErrorCode::NotEnoughMemory,
            Self::RecordingActive { .. } => ErrorCode::RecordingActive,
            Self::NotRecording => ErrorCode::NotRecording,
            Self::FfmpegUnavailable => ErrorCode::FfmpegUnavailable,
            Self::ExportFailed { .. } | Self::ExportImpossible { .. } => ErrorCode::ExportFailed,
            Self::DiskFull { .. } => ErrorCode::DiskFull,
            Self::CoreOutdated { .. } => ErrorCode::CoreOutdated,
            Self::WorkerFailed { .. } | Self::Internal { .. } => ErrorCode::Internal,
        }
    }

    /// What happened, in plain words.
    pub fn message(&self, lang: Language) -> String {
        self.texts(lang).0
    }

    /// What to do next, in plain words.
    pub fn hint(&self, lang: Language) -> String {
        self.texts(lang).1
    }

    /// The answer that leaves the program.
    pub fn body(&self, lang: Language) -> ErrorBody {
        let (message, hint) = self.texts(lang);
        ErrorBody { error: self.code(), message, hint }
    }

    /// The answer for somebody at the editor: without names of tools and arguments, and without ids.
    pub fn plain_body(&self, lang: Language) -> ErrorBody {
        let (message, hint) = match self {
            Self::InvalidArgument { plain: Some(plain), .. } => {
                (plain.0.get(lang).to_owned(), plain.1.get(lang).to_owned())
            }
            Self::NotFound { what, .. } => {
                let (ko, en, _) = what.words();
                match lang {
                    Language::Ko => (
                        format!("{ko} 찾지 못했어요."),
                        "그사이에 지워졌을 수 있어요. 목록에서 다시 골라 주세요.".to_owned(),
                    ),
                    Language::En => (
                        format!("This {en} is not there any more."),
                        "It may have been deleted. Pick again from the list.".to_owned(),
                    ),
                }
            }
            _ => self.texts(lang),
        };
        ErrorBody { error: self.code(), message: without_names(&message), hint: without_names(&hint) }
    }

    /// The message and the hint.
    fn texts(&self, lang: Language) -> (String, String) {
        match lang {
            Language::Ko => self.korean(),
            Language::En => self.english(),
        }
    }

    fn korean(&self) -> (String, String) {
        let both = |message: &str, hint: &str| (message.to_owned(), hint.to_owned());
        match self {
            Self::NotFound { what, id } => {
                let (item, _, look) = what.words();
                (format!("{item} 찾지 못했어요 ({id})."), format!("지금 있는 것을 확인하고({look}) 다시 골라 주세요."))
            }
            Self::FolderMissing { folder } => (
                format!("저장 폴더를 찾지 못했어요 ({folder})."),
                "그 폴더가 있는 디스크를 연결한 뒤 다시 해 주세요.".to_owned(),
            ),
            Self::InvalidArgument { problem, fix, .. } | Self::Unsupported { problem, fix } => {
                both(&problem.ko, &fix.ko)
            }
            Self::InUse { name } => (
                format!("사람이 편집기에 열어 두었거나 영상으로 내보내고 있어서 지울 수 없어요 ({name})."),
                "사람이 편집기에서 닫고, 맡긴 영상이 다 되거나 취소된 뒤에 다시 지워 주세요. 멈췄거나 실패한 영상도 사람이 취소해야 해요.".to_owned(),
            ),
            Self::Unauthorized => both(
                "이 요청은 받을 수 없어요. 열쇠가 없거나 틀렸거나, 웹페이지에서 온 요청이에요.",
                "웹페이지가 아닌 프로그램에서, Teseract 폴더의 key 파일에 든 값을 X-Teseract-Key 머리글에 넣어 다시 보내 주세요.",
            ),
            Self::TurnRequired => both(
                "이 장면을 고치려면 먼저 차례를 가져가야 해요.",
                "차례를 가져간 뒤(turn_take) 다시 해 주세요.",
            ),
            Self::TurnHeld { holder } => (
                format!("다른 AI({holder})가 이 장면을 고치는 중이에요."),
                "그 AI가 끝낼 때까지 기다리거나, 장면을 복사해서(scene_copy) 복사본에서 작업해 주세요.".to_owned(),
            ),
            Self::TakenOver { since } => (
                format!("사람이 {} 이 장면을 되찾아 갔어요.", ago(*since, Language::Ko)),
                "사람이 장면을 놓을 때까지 기다리거나, 장면을 복사해서(scene_copy) 복사본에서 작업해 주세요."
                    .to_owned(),
            ),
            Self::NoClient => both(
                "Teseract가 깔린 마크가 켜져 있지 않아요.",
                "마크를 Teseract와 함께 켠 뒤 다시 해 주세요.",
            ),
            Self::NotInWorld => both(
                "아직 월드나 서버에 들어가 있지 않아요.",
                "월드나 서버에 들어간 뒤 다시 녹화를 시작해 주세요.",
            ),
            Self::ClientBusy(BusyReason::WatchingReplay) => both(
                "게임에서 다시보기를 보는 중이라 녹화할 수 없어요.",
                "다시보기를 닫고 월드나 서버에 들어간 뒤 다시 해 주세요.",
            ),
            Self::ClientBusy(BusyReason::WorkersBusy) => both(
                "그림을 그릴 뒤쪽 게임이 모두 다른 일을 하고 있어요.",
                "잠시 뒤 다시 하거나, 설정에서 뒤쪽 게임 수(worker_max)를 늘려 주세요.",
            ),
            Self::VersionMismatch { recorded, needed } => (
                format!("이 녹화본은 {recorded}에서 찍었어요."),
                format!("다시 틀려면 {needed}용 Teseract가 필요해요."),
            ),
            Self::NoGameProfile => both(
                "뒤쪽 게임을 켜는 방법을 아직 몰라요.",
                "마크를 Teseract와 함께 한 번 켜 주세요.",
            ),
            Self::NotEnoughMemory { needed_gb, free_gb } => (
                format!("뒤쪽 게임을 켤 메모리가 모자라요. {needed_gb:.1}GB가 필요한데 {free_gb:.1}GB가 남았어요."),
                "안 쓰는 프로그램을 닫거나, 설정에서 뒤쪽 게임 메모리(worker_memory_gb)를 줄인 뒤 다시 해 주세요."
                    .to_owned(),
            ),
            Self::WorkerMemoryFull { has_gb, needs_gb } => (
                format!("뒤쪽 게임의 메모리가 이 녹화본을 그리기에 모자라요. 지금 설정은 {has_gb}GB예요."),
                format!("설정에서 뒤쪽 게임 메모리(worker_memory_gb)를 {needs_gb}로 바꾼 뒤 다시 해 주세요."),
            ),
            Self::WorkerFailed { problem } => (
                format!("뒤쪽 게임이 일을 끝내지 못했어요. {}", problem.ko),
                "잠시 뒤 다시 해 보고, 또 그러면 마크를 Teseract와 함께 한 번 켠 뒤 다시 해 주세요.".to_owned(),
            ),
            Self::RecordingActive { name } => (
                format!("아직 녹화하는 중이에요 ({name})."),
                "녹화를 끝낸 뒤(recording_stop) 다시 해 주세요.".to_owned(),
            ),
            Self::NotRecording => both(
                "지금은 녹화하고 있지 않아요.",
                "녹화를 시작한 뒤(recording_start) 다시 해 주세요.",
            ),
            Self::FfmpegUnavailable => both(
                "영상 파일을 만드는 프로그램(ffmpeg)을 찾지도 내려받지도 못했어요.",
                "인터넷 연결을 확인하고 다시 내보내거나, 컴퓨터에 있는 ffmpeg 파일을 설정(ffmpeg_path)에서 골라 주세요.",
            ),
            Self::ExportFailed { problem } => (
                format!("영상을 끝까지 내보내지 못했어요. {}", problem.ko),
                "이어서 내보내기(export_resume)를 하면 이미 내보낸 부분은 살리고 나머지만 내보내요.".to_owned(),
            ),
            Self::ExportImpossible { problem, fix } => {
                (format!("영상을 내보내지 못했어요. {}", problem.ko), fix.ko.clone())
            }
            Self::DiskFull { folder } => (
                format!("디스크에 남은 자리가 없어요 ({folder})."),
                "안 쓰는 파일을 지우거나, 설정에서 저장 폴더를 다른 디스크로 옮긴 뒤 다시 해 주세요.".to_owned(),
            ),
            Self::CoreOutdated { running, installed } => (
                format!(
                    "지금 도는 Teseract({running})가 새로 깐 것({installed})보다 옛것이에요. 하던 일이 남아 있어 아직 바꾸지 못했어요."
                ),
                "하던 일이 끝나면 저절로 새것으로 바뀌어요. 그 뒤에 다시 해 주세요.".to_owned(),
            ),
            Self::Internal { .. } => both(
                "Teseract 안에서 문제가 생겼어요.",
                "다시 해 보고, 또 그러면 게임을 껐다 켜 주세요.",
            ),
        }
    }

    fn english(&self) -> (String, String) {
        let both = |message: &str, hint: &str| (message.to_owned(), hint.to_owned());
        match self {
            Self::NotFound { what, id } => {
                let (_, item, look) = what.words();
                (
                    format!("Could not find this {item} ({id})."),
                    format!("Check what exists now ({look}) and pick again."),
                )
            }
            Self::FolderMissing { folder } => (
                format!("Could not find the storage folder ({folder})."),
                "Connect the disk that has this folder and try again.".to_owned(),
            ),
            Self::InvalidArgument { problem, fix, .. } | Self::Unsupported { problem, fix } => {
                both(&problem.en, &fix.en)
            }
            Self::InUse { name } => (
                format!("A person has it open in the editor or is making a video of it, so it cannot be deleted ({name})."),
                "Try again after the person has closed it in the editor and their videos of it are done or cancelled. Paused and failed videos count too: the person has to cancel them.".to_owned(),
            ),
            Self::Unauthorized => both(
                "This request was refused. The key is missing or wrong, or the request came from a web page.",
                "Send it from a program, not a web page, with the value of the key file in the Teseract folder in the X-Teseract-Key header.",
            ),
            Self::TurnRequired => both(
                "You need the turn before you can change this scene.",
                "Take the turn (turn_take) and try again.",
            ),
            Self::TurnHeld { holder } => (
                format!("Another AI ({holder}) is working on this scene."),
                "Wait until it is done, or copy the scene (scene_copy) and work on the copy.".to_owned(),
            ),
            Self::TakenOver { since } => (
                format!("A person took this scene back {}.", ago(*since, Language::En)),
                "Wait until the person lets go of the scene, or copy it (scene_copy) and work on the copy."
                    .to_owned(),
            ),
            Self::NoClient => both(
                "Minecraft with Teseract is not running.",
                "Start Minecraft with Teseract and try again.",
            ),
            Self::NotInWorld => both(
                "The game is not in a world or on a server yet.",
                "Enter a world or a server, then start recording again.",
            ),
            Self::ClientBusy(BusyReason::WatchingReplay) => both(
                "The game is showing a replay, so it cannot record.",
                "Close the replay, enter a world or a server, and try again.",
            ),
            Self::ClientBusy(BusyReason::WorkersBusy) => both(
                "Every background game that draws pictures is busy.",
                "Try again in a moment, or allow more background games in the settings (worker_max).",
            ),
            Self::VersionMismatch { recorded, needed } => (
                format!("This recording was made in {recorded}."),
                format!("To play it again you need Teseract for {needed}."),
            ),
            Self::NoGameProfile => both(
                "Teseract does not know yet how to start a background game.",
                "Start Minecraft with Teseract once.",
            ),
            Self::NotEnoughMemory { needed_gb, free_gb } => (
                format!(
                    "Not enough memory for a background game. It needs {needed_gb:.1} GB and {free_gb:.1} GB is free."
                ),
                "Close programs you do not need, or lower the memory for background games in the settings (worker_memory_gb), then try again."
                    .to_owned(),
            ),
            Self::WorkerMemoryFull { has_gb, needs_gb } => (
                format!("The memory for background games is too small to draw this recording. It is set to {has_gb} GB."),
                format!(
                    "Change the memory for background games in the settings (worker_memory_gb) to {needs_gb}, then try again."
                ),
            ),
            Self::WorkerFailed { problem } => (
                format!("A background game could not finish the work. {}", problem.en),
                "Try again in a moment. If it happens again, start Minecraft once with Teseract and try again."
                    .to_owned(),
            ),
            Self::RecordingActive { name } => (
                format!("It is still being recorded ({name})."),
                "Stop the recording (recording_stop) and try again.".to_owned(),
            ),
            Self::NotRecording => both(
                "Nothing is being recorded right now.",
                "Start a recording (recording_start) and try again.",
            ),
            Self::FfmpegUnavailable => both(
                "The program that makes video files (ffmpeg) could not be found or downloaded.",
                "Check the internet connection and export again, or choose an ffmpeg file on this computer in the settings (ffmpeg_path).",
            ),
            Self::ExportFailed { problem } => (
                format!("The video could not be finished. {}", problem.en),
                "Resume the export (export_resume) to keep what is done and make only the rest.".to_owned(),
            ),
            Self::ExportImpossible { problem, fix } => {
                (format!("The video could not be made. {}", problem.en), fix.en.clone())
            }
            Self::DiskFull { folder } => (
                format!("There is no room left on the disk ({folder})."),
                "Delete files you do not need, or move the folder to another disk in the settings, then try again."
                    .to_owned(),
            ),
            Self::CoreOutdated { running, installed } => (
                format!(
                    "The running Teseract ({running}) is older than the installed one ({installed}). It still has work to finish, so it was not replaced yet."
                ),
                "It is replaced by itself when the work is done. Try again after that.".to_owned(),
            ),
            Self::Internal { .. } => both(
                "Something went wrong inside Teseract.",
                "Try again. If it happens again, restart the game.",
            ),
        }
    }
}

/// How long before now, such as `3분 전에` or `3 minutes ago`.
fn ago(time: Timestamp, lang: Language) -> String {
    let minutes = Timestamp::now().since(time).as_secs() / 60;
    let (count, ko, en) = match minutes {
        0 => return Words { ko: "방금", en: "just now" }.get(lang).to_owned(),
        1..60 => (minutes, "분", "minute"),
        60..1440 => (minutes / 60, "시간", "hour"),
        _ => (minutes / 1440, "일", "day"),
    };
    match lang {
        Language::Ko => format!("{count}{ko} 전에"),
        Language::En => format!("{count} {en}{} ago", if count == 1 { "" } else { "s" }),
    }
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}: {}", self.code(), self.message(Language::En))?;
        match self {
            Self::Internal { detail } => write!(f, " ({detail})"),
            _ => Ok(()),
        }
    }
}

impl std::error::Error for Error {}

/// Leaves out names of tools and arguments that stand in brackets, such as `(turn_take)`.
pub fn without_names(text: &str) -> String {
    let is_name = |inside: &str| {
        inside.contains('_')
            && inside.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '_')
    };
    let mut plain = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(start) = rest.find('(') {
        let (before, from) = rest.split_at(start);
        plain.push_str(before);
        match from.find(')') {
            Some(end) if is_name(&from[1..end]) => {
                plain.truncate(plain.trim_end().len());
                rest = &from[end + 1..];
            }
            _ => {
                plain.push('(');
                rest = &from[1..];
            }
        }
    }
    plain + rest
}
