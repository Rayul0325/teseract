//! Preview pictures, videos, and camera data for other programs.

use std::fs;
use std::sync::Arc;

use serde_json::{Value, json};
use teseract_camera_export::{CameraData, extension};
use teseract_core::{
    Actor, CameraExportFormat, CameraState, ClientRole, Error, ExportJob, ExportStartItem, ExportState,
    JobId, Moments, SceneId, Surface, Text, Words, did_not_come, land_not_recorded, not_shown,
};
use teseract_link::{Library, ToGame};
use teseract_render::Asker;
use teseract_timeline::{Frames, SceneCamera};

use super::{Answer, Caller, Handler, PAGE, Picture, all, page};
use crate::args::Args;
use crate::drawing::{Drawn, Gaps, Look};
use crate::routing::{Wish, game_for};
use crate::service::Core;

pub(super) const TOOLS: &[(&str, Handler)] = &[
    ("preview_frames", preview_frames),
    ("export_start", start),
    ("export_status", status),
    ("export_pause", pause),
    ("export_resume", resume),
    ("export_cancel", cancel),
    ("exports_list", list),
    ("export_delete", delete),
    ("camera_export", camera_export),
];

/// Pictures in one question. All of them are in the memory at once, and an AI has to look at them.
pub(super) const MOST_PICTURES: usize = 32;
/// The longest side of a preview picture.
const LONGEST_SIDE: u32 = 4096;

pub(super) fn check_moments(count: usize, most: usize) -> Result<(), Error> {
    if count <= most {
        return Ok(());
    }
    Err(Error::invalid(
        Text::new(
            format!("한 번에 볼 수 있는 것은 {most}개까지인데 {count}개예요."),
            format!("That is {count} moments, and one question can have at most {most}."),
        ),
        Text::new("나누어서 여러 번 불러 주세요.", "Split them into several calls."),
    ))
}

pub(super) fn check_size(look: &Look) -> Result<(), Error> {
    if look.width <= LONGEST_SIDE && look.height <= LONGEST_SIDE {
        return Ok(());
    }
    Err(Error::invalid(
        Text::new("미리보기 그림이 너무 커요.", "The preview pictures are too large."),
        Text::new(
            format!("너비와 높이를 {LONGEST_SIDE} 이하로 해 주세요."),
            format!("Set width and height to at most {LONGEST_SIDE}."),
        ),
    ))
}

/// Puts what is known of every picture into the answer, and what is missing on them in words. `facts` has one object for each.
pub(super) fn with_pictures(
    facts: Vec<Value>,
    look: &Look,
    drawn: Drawn,
    missing: Option<String>,
    core: &Core,
) -> Result<Answer, Error> {
    let size = json!({ "width": look.width, "height": look.height });
    let items = facts.into_iter().zip(&drawn.gaps).map(|(mut item, gaps)| {
        if let (Value::Object(fields), Value::Object(size)) = (&mut item, &size) {
            fields.extend(size.clone());
            if gaps.incomplete {
                fields.insert("incomplete".to_owned(), true.into());
            }
        }
        item
    });
    let mut answer = all(&items.collect::<Vec<_>>())?;
    let notes = [missing, not_shown(&drawn.without, core.language())];
    let note = notes.into_iter().flatten().collect::<Vec<_>>().join(" ");
    if let Value::Object(fields) = &mut answer.value
        && !note.is_empty()
    {
        fields.insert("note".to_owned(), note.into());
    }
    let pictures = drawn.pictures.into_iter().enumerate().map(|(at, png)| Picture { at, png }).collect();
    Ok(Answer { pictures, ..answer })
}

fn preview_frames(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let id: SceneId = args.get("scene_id")?;
    let times: Vec<f64> = args.get("t")?;
    check_moments(times.len(), MOST_PICTURES)?;
    let (scene, _) = core.scenes.get(id)?;
    let advanced = core.settings().advanced;
    let usual = Look {
        width: advanced.preview_width,
        height: advanced.preview_height,
        settings: scene.export_settings,
        visible: Arc::new(scene.visible.clone()),
    };
    let look = Look {
        width: args.find("width")?.unwrap_or(usual.width),
        height: args.find("height")?.unwrap_or(usual.height),
        ..usual.clone()
    };
    check_size(&look)?;
    let camera = SceneCamera::new(&scene, core.summary(scene.recording_id)?, advanced.default_fov);
    let cameras: Vec<CameraState> = times.iter().map(|t| camera.at(*t)).collect();
    // The editor shows the last picture small. If this one is large, a small one is drawn as well.
    let is_large = look.width > usual.width || look.height > usual.height;
    let small = (is_large && matches!(caller.who, Actor::Ai(_))).then_some(&usual);
    let drawn = core.draw_pictures(&caller.who, scene.recording_id, &cameras, &look, small, &*caller.gone)?;
    if let Actor::Ai(_) = &caller.who
        && let Some(png) = drawn.small.as_ref().or(drawn.pictures.last())
    {
        core.keep_thumbnail(id, &caller.who, png);
    }
    core.wants_restart_points(scene.recording_id);
    let note = missing(|t| camera.at(t).world_tick, &times, &drawn.gaps, core);
    let shown =
        times.iter().zip(&cameras).map(|(t, camera)| json!({ "t": t, "world_tick": camera.world_tick }));
    with_pictures(shown.collect(), &look, drawn, note, core)
}

/// How far ahead in the scene, and how finely, a moment is looked for at which the land is there.
const LOOK_AHEAD: f64 = 60.0;
const STEP: f64 = 0.05;

/// What is missing on these pictures, in words.
fn missing(tick_at: impl Fn(f64) -> f64, times: &[f64], gaps: &[Gaps], core: &Core) -> Option<String> {
    let those = |lacks: fn(&Gaps) -> bool| -> Vec<f64> {
        times.iter().zip(gaps).filter(|(_, gaps)| lacks(gaps)).map(|(t, _)| *t).collect()
    };
    let (late, empty) = (those(|gaps| gaps.incomplete), those(|gaps| gaps.land_from.is_some()));
    if late.is_empty() && empty.is_empty() {
        return None;
    }
    let language = core.language();
    let land = gaps.iter().filter_map(|gaps| gaps.land_from).max().and_then(|tick| {
        let last = empty.iter().copied().fold(0.0, f64::max);
        let steps = (LOOK_AHEAD / STEP) as u32;
        let mut ahead = (1..=steps).map(|step| last + f64::from(step) * STEP);
        let later = ahead.find(|t| tick_at(*t) >= tick as f64);
        land_not_recorded(Moments::Scene(&empty, later), tick, language)
    });
    Some(
        [land, did_not_come(Moments::Scene(&late, None), language)]
            .into_iter()
            .flatten()
            .collect::<Vec<_>>()
            .join(" "),
    )
}

impl Core {
    /// Keeps the last picture an AI got of a scene, and shows it to the user.
    fn keep_thumbnail(&self, scene: SceneId, by: &Actor, png: &[u8]) {
        if let Err(error) = self.store.save_thumbnail(scene, png) {
            self.log.line(format!("a thumbnail was not saved: {error}"));
        }
        let at = Some(teseract_core::Timestamp::now());
        self.players.tell(&ToGame::Thumbnail { scene_id: scene, by: Some(by.clone()), at }, png);
    }
}

// Videos

fn asker(caller: &Caller) -> Asker {
    Asker { who: caller.who.clone(), game: caller.game }
}

fn start(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let scenes: Vec<SceneId> = args.get("scene_ids")?;
    let rules = core.rules();
    let refused = std::cell::RefCell::new(std::collections::HashMap::new());
    let load = |id| {
        let find = || {
            let scene = (*core.scenes.check_export(id, &caller.who, rules)?).clone();
            if caller.way == Surface::Editor {
                scene.export_settings.check()?;
                Frames::new(&scene, scene.export_settings.fps)?;
            }
            Ok(scene)
        };
        find().inspect_err(|error: &Error| drop(refused.borrow_mut().insert(id, error.clone())))
    };
    let exports = core.videos()?;
    let mut items = exports.start(asker(caller), &scenes, &args.raw("settings"), load);
    if caller.way == Surface::Editor {
        // Some errors have other words for people.
        for item in &mut items {
            if let ExportStartItem::Refused { scene_id, error } = item
                && let Some(why) = refused.borrow().get(scene_id)
            {
                *error = why.plain_body(core.language_for(caller.game));
            }
        }
    }
    for item in &mut items {
        // A scene may have been deleted while its video was being accepted. Then the deletion did not see the video.
        if let ExportStartItem::Started { scene_id, job_id } = *item
            && let Err(error @ Error::NotFound { .. }) = core.scenes.get(scene_id)
        {
            // It may be cancelled already.
            let _ = exports.cancel(job_id);
            *item = ExportStartItem::Refused { scene_id, error: error.body(core.language()) };
        }
    }
    all(&items)
}

/// The language of the words in a video for whoever asks: for the editor that of its game.
fn words_for(core: &Core, caller: &Caller) -> Option<teseract_core::Language> {
    (caller.way == Surface::Editor).then(|| core.language_for(caller.game))
}

fn status(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let exports = core.videos()?;
    if let Some(id) = args.find::<JobId>("job_id")? {
        return Answer::of(exports.job_in(id, words_for(core, caller))?);
    }
    let mut jobs = exports.jobs_in(words_for(core, caller));
    jobs.retain(|job| !matches!(job.state, ExportState::Done | ExportState::Cancelled));
    let hidden = jobs.len().saturating_sub(PAGE);
    jobs.truncate(PAGE);
    let mut answer = all(&jobs)?;
    if hidden > 0
        && let Value::Object(fields) = &mut answer.value
    {
        // `exports_list` has pages and shows them all.
        fields.insert("not_shown".to_owned(), hidden.into());
    }
    Ok(answer)
}

fn list(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    page(&core.videos()?.jobs_in(words_for(core, caller)), |job| job.id.to_string(), args)
}

fn pause(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let exports = core.videos()?;
    let job = exports.job(args.get("job_id")?)?;
    // One that a background game draws can go on at any time, also if it is a person's.
    check_interrupt(&caller.who, is_persons(&job) && job.drawn_by == ClientRole::Main)?;
    Answer::of(exports.pause(job.id)?)
}

fn cancel(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let exports = core.videos()?;
    let job = exports.job(args.get("job_id")?)?;
    check_interrupt(&caller.who, is_persons(&job))?;
    Answer::of(exports.cancel(job.id)?)
}

/// Whether a person asked for this video and it is not done yet. Then only a person throws it away: what is made of it so
/// far does not come back from the trash. A finished one does, like any other file.
pub(super) fn is_persons(job: &ExportJob) -> bool {
    job.requested_by == Actor::Human && !matches!(job.state, ExportState::Done | ExportState::Cancelled)
}

fn check_interrupt(who: &Actor, is_persons: bool) -> Result<(), Error> {
    if !is_persons || game_for(who, Wish::Interrupt).is_some() {
        return Ok(());
    }
    Err(Error::Unsupported {
        problem: Text::new(
            "사람이 편집기에서 맡긴 영상이라 다른 쪽이 멈추거나 지울 수 없어요.",
            "A person asked for this video in the editor, so nobody else can stop it or throw it away.",
        ),
        fix: Text::new(
            "사람이 편집기에서 하게 하거나, 다 내보낼 때까지 기다려 주세요.",
            "Wait until it is done, or ask the person to do it in the editor.",
        ),
    })
}

fn resume(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let exports = core.videos()?;
    let id = args.get("job_id")?;
    let scene = exports.job(id)?.scene_id;
    match core.scenes.check_export(scene, &caller.who, core.rules()) {
        // The video shows the scene as it was, so it can go on without it.
        Ok(_) | Err(Error::NotFound { .. }) => {}
        Err(error) => return Err(error),
    }
    Answer::of(exports.resume(id, asker(caller))?)
}

fn delete(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let exports = core.videos()?;
    let id: JobId = args.get("job_id")?;
    check_interrupt(&caller.who, is_persons(&exports.job(id)?))?;
    let deleted = exports.delete(id)?;
    core.tell_library(Library::Trash);
    let mut answer = Answer::of(json!({ "job_id": id, "item": deleted.item, "kept": deleted.kept }))?;
    if !deleted.kept.is_empty()
        && let Value::Object(fields) = &mut answer.value
    {
        const KEPT: Words = Words {
            ko: "kept에 있는 파일은 내보낸 뒤에 바뀌었거나 다른 것이라 지우지 않았어요. 필요 없으면 직접 지워 주세요.",
            en: "The files in kept were changed after the export or are something else, so they were not deleted. Delete them yourself if you do not need them.",
        };
        fields.insert("note".to_owned(), KEPT.get(core.language()).into());
    }
    Ok(answer)
}

// Camera data

fn camera_export(core: &Core, _: &Caller, args: &Args) -> Result<Answer, Error> {
    let (scene, _) = core.scenes.get(args.get("scene_id")?)?;
    let wanted: Vec<CameraExportFormat> = args.get("formats")?;
    // The JSON is always there, and each kind only once.
    let formats: Vec<_> = CameraExportFormat::ALL
        .iter()
        .copied()
        .filter(|format| *format == CameraExportFormat::Json || wanted.contains(format))
        .collect();
    let markers = core.store.recording(scene.recording_id)?.markers;
    let advanced = core.settings().advanced;
    let summary = core.summary(scene.recording_id)?;
    let data = CameraData::new(&scene, summary, &markers, advanced.default_fov)?;
    let endings: Vec<_> = formats.iter().map(|format| extension(*format)).collect();
    let files = core.store.new_export_files(&scene.name, &endings)?;
    let write = || {
        for (format, path) in formats.iter().zip(files.paths()) {
            let content = data.file(*format, advanced.ae_pixels_per_block)?;
            fs::write(path, content).map_err(|error| match error.kind() {
                std::io::ErrorKind::StorageFull | std::io::ErrorKind::QuotaExceeded => {
                    let folder = path.parent().unwrap_or(path);
                    Error::DiskFull { folder: folder.display().to_string() }
                }
                _ => Error::internal(format!("{}: {error}", path.display())),
            })?;
        }
        Ok(())
    };
    if let Err(error) = write() {
        let _ = files.discard(&[]);
        return Err(error);
    }
    let made: Vec<_> = formats
        .iter()
        .zip(files.paths())
        .map(|(format, path)| json!({ "format": format, "path": path }))
        .collect();
    Answer::of(json!({
        "scene_id": scene.id,
        "files": made,
        "frame_count": data.frame_count(),
        "fps": scene.export_settings.fps,
    }))
}
