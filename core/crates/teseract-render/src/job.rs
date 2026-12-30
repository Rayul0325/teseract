//! One job: what is kept about it, and which changes are allowed.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use teseract_core::{
    Actor, ClientId, DrawnBy, Error, ExportFormat, ExportJob, ExportSettings, ExportState, JobId, Language,
    PauseReason, RecordingId, Scene, SceneId, Text, Timestamp, Words, land_not_recorded_in_video, not_shown,
};
use teseract_link::{Graphics, game_memory_full, graphics_lost};

use crate::ffmpeg::Broke;
use crate::games::BothBodies;
use crate::print::Print;

/// Of the record below.
pub(crate) const VERSION: u32 = 1;

/// Everything about a job that must outlive the core.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub(crate) struct Record {
    pub(crate) format_version: u32,
    pub(crate) id: JobId,
    pub(crate) scene_id: SceneId,
    pub(crate) recording_id: RecordingId,
    /// Of the scene, when the video was asked for.
    pub(crate) name: String,
    pub(crate) requested_by: Actor,
    /// The game in which a person asked for it, or went on with it.
    #[serde(default)]
    pub(crate) asked_in: Option<ClientId>,
    pub(crate) drawn_by: DrawnBy,
    pub(crate) state: ExportState,
    pub(crate) pause_reason: Option<PauseReason>,
    pub(crate) frames_done: u64,
    pub(crate) frames_total: u64,
    pub(crate) error: Option<BothBodies>,
    pub(crate) created_at: Timestamp,
    /// Place in the line: the smallest number is next.
    pub(crate) line: u64,
    /// The bitrate is always filled in.
    pub(crate) settings: ExportSettings,
    /// Scene time of the first frame.
    pub(crate) start: f64,
    pub(crate) default_fov: f64,
    /// The scene as it was, without its history. Not needed any more once the video is there.
    pub(crate) scene: Option<Scene>,
    /// Names in the exports folder, so that they are right after that folder moved. For pictures, the folder comes
    /// first and then the sound.
    pub(crate) outputs: Vec<PathBuf>,
    /// How to know the finished ones again, in the same order.
    #[serde(default)]
    pub(crate) prints: Vec<Print>,
    /// Files may be half written, because a run began and did not end.
    pub(crate) working: bool,
    /// The finished files are about to get their names. If the core dies now, the next one goes on with that.
    #[serde(default)]
    pub(crate) naming: bool,
    /// What broke while making this video.
    #[serde(default)]
    pub(crate) broken: Vec<Broke>,
    /// When a person last let it go on.
    #[serde(default)]
    pub(crate) let_on: Option<Timestamp>,
    /// Names that are being taken for it right now. After a crash, what was made for them belongs to nobody.
    #[serde(default)]
    pub(crate) taking: Option<Taking>,
    /// A run is doing something for this job, more than waiting for a game.
    #[serde(default)]
    pub(crate) at_work: bool,
    /// How often in a row the core died while a run was at work, since someone last wanted this job.
    #[serde(default)]
    pub(crate) deaths: u32,
    /// How the frames that are there were drawn, each way once, the first one first.
    #[serde(default)]
    pub(crate) drawn_with: Vec<Graphics>,
    /// How often a game broke while it went on with this video.
    #[serde(default)]
    pub(crate) broke: u32,
    /// The first picture on which some of the land is missing, because it did not come in time.
    #[serde(default)]
    pub(crate) missing_from: Option<u64>,
    /// The first picture on which the camera looks at land that was not recorded yet.
    #[serde(default)]
    pub(crate) no_land_yet: Option<NoLandYet>,
    /// What a game that drew some of it could not show of the scene, in the words of the link.
    #[serde(default)]
    pub(crate) without: Vec<String>,
    /// Why it is still `queued`, if there is more to say than that others are first.
    #[serde(skip)]
    pub(crate) waits_for: Option<Error>,
}

/// The recording has the land that this frame looks at only from this tick on.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct NoLandYet {
    pub(crate) frame: u64,
    pub(crate) tick: u64,
}

/// After so many games broke while they went on with a video in the way it began, the rest may look different.
const SAME_LOOK_TRIES: u32 = 2;

/// Names in the exports folder that the store is about to make.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub(crate) struct Taking {
    pub(crate) names: Vec<PathBuf>,
    pub(crate) at: Timestamp,
}

impl Record {
    /// Changes the state, or says why that is not possible. Staying the same is fine and changes nothing.
    pub(crate) fn change(&mut self, next: ExportState, reason: Option<PauseReason>) -> Result<(), Error> {
        if self.state != next && !self.state.can_become(next) {
            return Err(refused(self.state));
        }
        if !next.fits_pause_reason(reason) {
            return Err(Error::internal(format!("{next} with the reason {reason:?}")));
        }
        self.state = next;
        self.pause_reason = reason;
        if next != ExportState::Failed {
            self.error = None;
        }
        self.waits_for = None;
        Ok(())
    }

    pub(crate) fn fail(&mut self, error: &Error) -> Result<(), Error> {
        self.change(ExportState::Failed, None)?;
        self.error = Some(BothBodies { ko: error.body(Language::Ko), en: error.body(Language::En) });
        Ok(())
    }

    pub(crate) fn is_over(&self) -> bool {
        matches!(self.state, ExportState::Done | ExportState::Cancelled)
    }

    pub(crate) fn is_pictures(&self) -> bool {
        self.settings.format == ExportFormat::PngSequence
    }

    /// How the next frames should be drawn, so that they look like those before.
    pub(crate) fn look(&self) -> Option<Graphics> {
        self.drawn_with.first().copied().filter(|_| self.broke < SAME_LOOK_TRIES)
    }

    /// What to know about the video, or why it has not begun.
    fn note(&self, language: Language) -> String {
        let without = not_shown(&self.without, language);
        let later = self
            .no_land_yet
            .map(|gap| land_not_recorded_in_video(&self.minutes(gap.frame), gap.tick, language));
        [self.waiting(language), self.changed_look(language), self.missing_land(language), later, without]
            .into_iter()
            .flatten()
            .collect::<Vec<_>>()
            .join(" ")
    }

    fn waiting(&self, language: Language) -> Option<String> {
        const GOES_ON: Words = Words {
            ko: "자리가 나면 저절로 내보내기 시작해요. 안 쓰는 프로그램을 닫거나, 설정에서 뒤쪽 게임 메모리(worker_memory_gb)를 줄이면 빨라져요.",
            en: "It starts by itself when there is room. It helps to close programs you do not need, or to lower the memory for background games in the settings (worker_memory_gb).",
        };
        Some(format!("{} {}", self.waits_for.as_ref()?.message(language), GOES_ON.get(language)))
    }

    fn missing_land(&self, language: Language) -> Option<String> {
        const MISSING: Words = Words {
            ko: "{at}쯤의 그림에는 땅의 일부가 빠져 있을 수 있어요. 게임이 30초 안에 다 그리지 못했어요. 그 부분이 이상하면 새로 내보내 주세요(export_start).",
            en: "Around {at} some of the land may be missing on the pictures, because the game did not finish it within 30 seconds. If that part looks wrong, make the video again (export_start).",
        };
        Some(MISSING.get(language).replace("{at}", &self.minutes(self.missing_from?)))
    }

    /// Where this frame is in the video, such as `0:01`.
    fn minutes(&self, frame: u64) -> String {
        let seconds = (frame as f64 / self.settings.fps) as u64;
        format!("{}:{:02}", seconds / 60, seconds % 60)
    }

    fn changed_look(&self, language: Language) -> Option<String> {
        const CHANGED: Words = Words {
            ko: "이 영상은 도중에 그래픽 방식이 {first}에서 {then}으로 바뀌어서, 그 앞뒤의 느낌이 조금 다를 수 있어요. 고르게 하려면 새로 내보내 주세요(export_start).",
            en: "The graphics of this video changed from {first} to {then} in the middle, so the parts before and after may look slightly different. Make it again for an even look (export_start).",
        };
        let name = |graphics: &Graphics| match graphics {
            Graphics::Vulkan => "Vulkan",
            Graphics::Opengl => "OpenGL",
        };
        let (first, then) = (self.drawn_with.first()?, self.drawn_with.get(1)?);
        Some(CHANGED.get(language).replace("{first}", name(first)).replace("{then}", name(then)))
    }

    /// Only the last step is missing, for which no game is needed.
    pub(crate) const fn is_drawn(&self) -> bool {
        self.frames_done >= self.frames_total
    }

    pub(crate) fn output_paths(&self, exports: &Path) -> Vec<PathBuf> {
        self.outputs.iter().map(|path| exports.join(path)).collect()
    }

    /// For everyone outside of this crate.
    pub(crate) fn view(&self, exports: &Path, language: impl Fn() -> Language) -> ExportJob {
        let done = self.state == ExportState::Done;
        let progress = self.frames_done as f64 / self.frames_total.max(1) as f64;
        ExportJob {
            id: self.id,
            scene_id: self.scene_id,
            name: self.name.clone(),
            requested_by: self.requested_by.clone(),
            drawn_by: self.drawn_by,
            state: self.state,
            pause_reason: self.pause_reason,
            // After the last frame the file still has to be put together.
            progress: if done { 1.0 } else { progress.min(0.99) },
            frames_done: self.frames_done,
            frames_total: self.frames_total,
            output_paths: if done { self.output_paths(exports) } else { Vec::new() },
            error: self.error.as_ref().map(|both| match language() {
                Language::Ko => both.ko.clone(),
                Language::En => both.en.clone(),
            }),
            created_at: self.created_at,
            // Asked only then: the language is in a file.
            note: (self.waits_for.is_some()
                || self.drawn_with.len() > 1
                || self.missing_from.is_some()
                || self.no_land_yet.is_some()
                || !self.without.is_empty())
            .then(|| self.note(language()))
            .filter(|note| !note.is_empty()),
        }
    }
}

fn refused(state: ExportState) -> Error {
    let (ko, en) = match state {
        ExportState::Done => ("이 영상은 이미 다 내보냈어요.", "This video is already finished."),
        ExportState::Cancelled => ("이 영상 작업은 이미 취소했어요.", "This export was cancelled."),
        ExportState::Failed => (
            "이 영상 작업은 이미 멈춰 있어요. 도중에 실패했어요.",
            "This export already stopped, because it failed.",
        ),
        ExportState::Queued | ExportState::Running | ExportState::Paused => (
            "이 영상 작업은 지금 그렇게 바꿀 수 없어요.",
            "This export cannot be changed like that right now.",
        ),
    };
    let fix = match state {
        ExportState::Failed => Text::new(
            "이어서 내보내거나(export_resume) 취소해 주세요(export_cancel).",
            "Resume it (export_resume) or cancel it (export_cancel).",
        ),
        _ => Text::new("새로 내보내려면 export_start를 써 주세요.", "Use export_start to make a new one."),
    };
    Error::invalid(Text::new(ko, en), fix)
}

fn export_failed(ko: &str, en: &str) -> Error {
    Error::ExportFailed { problem: Text::new(ko, en) }
}

/// The game closed, or was gone before it could be told what to draw. Another one may go on.
pub fn game_gone() -> Error {
    export_failed("영상을 그리던 게임이 꺼졌어요.", "The game that drew it closed.")
}

/// The game is no longer there, for whatever reason. Another one may go on.
pub(crate) fn is_lost(error: &Error) -> bool {
    [game_gone(), graphics_lost(), game_memory_full()].contains(error)
}

pub(crate) fn game_silent() -> Error {
    export_failed(
        "게임이 한참 동안 다음 그림을 보내지 않았어요.",
        "The game sent no picture for a long time.",
    )
}

pub(crate) fn game_stopped() -> Error {
    export_failed("게임이 화면을 그리다가 멈췄어요.", "The game stopped while drawing the pictures.")
}

pub(crate) fn game_wrong() -> Error {
    export_failed(
        "게임이 보낸 그림이나 소리가 맞지 않았어요.",
        "The game sent pictures or sound that do not fit.",
    )
}

pub(crate) fn encoder_broke() -> Error {
    export_failed(
        "영상 파일을 만드는 프로그램(ffmpeg)이 도중에 멈췄어요.",
        "The program that makes video files (ffmpeg) stopped in the middle.",
    )
}

pub(crate) fn core_closed() -> Error {
    export_failed(
        "영상을 내보내는 동안 Teseract가 꺼졌어요.",
        "Teseract closed while the video was being made.",
    )
}

#[cfg(test)]
pub(crate) mod tests {
    use teseract_core::Turn;

    use super::*;

    pub(crate) fn record(state: ExportState) -> Record {
        let scene_id = SceneId::random();
        let now = Timestamp::now();
        let scene = Scene {
            id: scene_id,
            recording_id: RecordingId::random(),
            name: "shot".to_owned(),
            created_by: Actor::Human,
            start_tick: 0,
            in_point: Some(0.1),
            out_point: Some(2.0),
            tracks: Vec::new(),
            visible: std::collections::BTreeMap::new(),
            export_settings: ExportSettings::default(),
            turn: Turn::free(now),
            history: Vec::new(),
        };
        Record {
            format_version: VERSION,
            id: JobId::random(),
            scene_id,
            recording_id: scene.recording_id,
            name: scene.name.clone(),
            requested_by: Actor::Human,
            asked_in: None,
            drawn_by: DrawnBy::Main,
            state,
            pause_reason: (state == ExportState::Paused).then_some(PauseReason::Requested),
            frames_done: 3,
            frames_total: 9,
            error: None,
            created_at: now,
            line: 0,
            settings: scene.export_settings,
            start: 0.1,
            default_fov: 70.0,
            scene: Some(scene),
            outputs: vec!["shot.mp4".into()],
            prints: Vec::new(),
            working: false,
            naming: false,
            broken: Vec::new(),
            let_on: None,
            taking: None,
            at_work: false,
            deaths: 0,
            drawn_with: Vec::new(),
            broke: 0,
            missing_from: None,
            no_land_yet: None,
            without: Vec::new(),
            waits_for: None,
        }
    }

    /// The table of the spec, written out once more.
    #[test]
    fn only_the_changes_of_the_spec_are_allowed() {
        use ExportState::*;
        let allowed = |from| match from {
            Queued => vec![Running, Paused, Cancelled],
            Running => vec![Paused, Done, Failed, Cancelled],
            Paused | Failed => vec![Queued, Cancelled],
            Done | Cancelled => vec![],
        };
        for from in [Queued, Running, Paused, Failed, Done, Cancelled] {
            for to in [Queued, Running, Paused, Failed, Done, Cancelled] {
                let mut job = record(from);
                let before = job.clone();
                let reason = (to == Paused).then_some(PauseReason::TakenOver);
                let result = job.change(to, reason);
                assert_eq!(result.is_ok(), from == to || allowed(from).contains(&to), "{from} -> {to}");
                if result.is_ok() {
                    assert_eq!((job.state, job.pause_reason), (to, reason));
                } else {
                    assert_eq!(job, before);
                }
            }
            assert!(record(from).change(Paused, None).is_err());
            assert!(record(from).change(Queued, Some(PauseReason::Requested)).is_err());
        }
    }

    #[test]
    fn a_record_reads_back_exactly() {
        let mut job = record(ExportState::Running);
        job.fail(&game_gone()).unwrap();
        let text = serde_json::to_string(&job).unwrap();
        assert_eq!(serde_json::from_str::<Record>(&text).unwrap(), job);
        let view = job.view(Path::new("/x"), || Language::Ko);
        assert_eq!(
            view.error.unwrap().message,
            "영상을 끝까지 내보내지 못했어요. 영상을 그리던 게임이 꺼졌어요."
        );
        assert_eq!((view.progress, view.output_paths.len()), (3.0 / 9.0, 0));
    }
}
