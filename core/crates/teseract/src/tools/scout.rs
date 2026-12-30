//! Looking around in a recording without a scene: pictures from anywhere, and what is in the way of a look.

use std::collections::BTreeMap;
use std::sync::Arc;

use serde_json::{Value, json};
use teseract_core::{
    CameraState, Error, ExportSettings, InTheWay, Language, Moments, RecordingId, SCOUT_CHECK, SCOUT_VIEW,
    Sight, SightLine, Text, Uuid, Vec3, did_not_come, land_not_recorded,
};
use teseract_timeline::turn_towards;

use super::videos::{MOST_PICTURES, check_moments, check_size, with_pictures};
use super::{Answer, Caller, Handler, all, check_tick};
use crate::args::{Args, in_check, in_view};
use crate::drawing::{Gaps, Look};
use crate::service::Core;
use crate::summaries::Summary;

pub(super) const TOOLS: &[(&str, Handler)] = &[("scout_frames", scout_frames), ("scout_sight", scout_sight)];

/// Questions about sight in one call.
const MOST_CHECKS: usize = 200;
/// The game goes to every tick, which takes as long as for a picture.
const MOST_TICKS: usize = 32;
/// Blocks between the two ends of a look. No land is seen so far away.
const FARTHEST: f64 = 1024.0;
/// Where a world ends, and a little more.
const EDGE: f64 = 30_000_512.0;
const WIDEST: f64 = 170.0;

// Pictures

fn scout_frames(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let recording: RecordingId = args.get("recording_id")?;
    let views = args.entries("views", SCOUT_VIEW, in_view)?;
    check_moments(views.len(), MOST_PICTURES)?;
    let advanced = core.settings().advanced;
    let look = Look {
        width: args.find("width")?.unwrap_or(advanced.preview_width),
        height: args.find("height")?.unwrap_or(advanced.preview_height),
        settings: ExportSettings::default(),
        visible: Arc::default(),
    };
    check_size(&look)?;
    let summary = core.summary(recording)?;
    let read = |(at, view): (usize, &Args)| {
        camera(view, &summary, advanced.default_fov).map_err(|error| in_view(at, error))
    };
    let views: Vec<(u64, CameraState)> = views.iter().enumerate().map(read).collect::<Result<_, _>>()?;
    let cameras: Vec<CameraState> = views.iter().map(|(_, camera)| camera.clone()).collect();
    let drawn = core.draw_pictures(&caller.who, recording, &cameras, &look, None, &*caller.gone)?;
    core.wants_restart_points(recording);
    let ticks: Vec<u64> = views.iter().map(|(tick, _)| *tick).collect();
    let note = missing(&ticks, &drawn.gaps, core.language());
    let facts = views.iter().map(|(tick, camera)| {
        let CameraState { pos, yaw, pitch, fov, .. } = camera;
        json!({ "tick": tick, "pos": pos, "yaw": yaw, "pitch": pitch, "fov": fov })
    });
    with_pictures(facts.collect(), &look, drawn, note, core)
}

fn camera(view: &Args, summary: &Summary, default_fov: f64) -> Result<(u64, CameraState), Error> {
    let tick: u64 = view.get("tick")?;
    check_tick(tick, summary.duration_ticks())?;
    let pos: Vec3 = view.get("pos")?;
    check_place(pos)?;
    let turn = (view.find::<f64>("yaw")?, view.find::<f64>("pitch")?);
    let (yaw, pitch) = match (view.find::<Vec3>("look_at")?, turn) {
        (Some(place), (None, None)) => {
            check_place(place)?;
            turn_towards(pos, place).ok_or_else(|| {
                Error::invalid(
                    Text::new("pos와 look_at이 같은 자리예요.", "pos and look_at are the same place."),
                    Text::new(
                        "다른 자리를 보게 하거나 yaw와 pitch를 주세요.",
                        "Look at another place, or give yaw and pitch.",
                    ),
                )
            })?
        }
        (None, (Some(yaw), Some(pitch))) => (yaw, pitch),
        _ => {
            return Err(Error::invalid(
                Text::new("어디를 볼지 알 수 없어요.", "It is not clear where to look."),
                Text::new(
                    "look_at 하나를 주거나, yaw와 pitch를 함께 주세요. 셋을 다 주지는 않아요.",
                    "Give look_at alone, or yaw and pitch together, but not all three.",
                ),
            ));
        }
    };
    let fov = view.find::<f64>("fov")?.unwrap_or(default_fov);
    if fov > WIDEST {
        return Err(Error::invalid(
            Text::new("FOV(화각)가 너무 넓어요.", "The FOV (field of view) is too wide."),
            Text::new(format!("fov를 {WIDEST} 이하로 해 주세요."), format!("Set fov to at most {WIDEST}.")),
        ));
    }
    let camera = CameraState {
        pos,
        yaw,
        pitch,
        roll: 0.0,
        fov,
        world_tick: tick as f64,
        time_of_day: summary.time_of_day(tick)?.map_or(0.0, f64::from),
        warnings: Vec::new(),
        look: teseract_core::Look::default(),
        eyes: None,
        aside: false,
    };
    Ok((tick, camera))
}

fn check_place(place: Vec3) -> Result<(), Error> {
    if place.iter().all(|value| value.abs() <= EDGE) {
        return Ok(());
    }
    Err(Error::invalid(
        Text::new("그 자리는 세상 밖이에요.", "That place is outside of the world."),
        Text::new(
            "summary_at에서 본 자리의 둘레를 골라 주세요.",
            "Choose a place around those that summary_at shows.",
        ),
    ))
}

/// What is missing on these pictures, in words.
fn missing(ticks: &[u64], gaps: &[Gaps], language: Language) -> Option<String> {
    let those = |lacks: fn(&Gaps) -> bool| -> Vec<u64> {
        let mut those: Vec<u64> =
            ticks.iter().zip(gaps).filter(|(_, gaps)| lacks(gaps)).map(|(tick, _)| *tick).collect();
        those.sort_unstable();
        those.dedup();
        those
    };
    let (late, empty) = (those(|gaps| gaps.incomplete), those(|gaps| gaps.land_from.is_some()));
    let from = gaps.iter().filter_map(|gaps| gaps.land_from).max();
    let land = from.and_then(|tick| land_not_recorded(Moments::Ticks(&empty), tick, language));
    let notes: Vec<_> = land.into_iter().chain(did_not_come(Moments::Ticks(&late), language)).collect();
    (!notes.is_empty()).then(|| notes.join(" "))
}

// Sight

fn scout_sight(core: &Core, caller: &Caller, args: &Args) -> Result<Answer, Error> {
    let recording: RecordingId = args.get("recording_id")?;
    let checks = args.entries("checks", SCOUT_CHECK, in_check)?;
    check_moments(checks.len(), MOST_CHECKS)?;
    let summary = core.summary(recording)?;
    let read = |(at, check): (usize, &Args)| line(check, &summary).map_err(|error| in_check(at, error));
    let lines: Vec<(u64, SightLine)> = checks.iter().enumerate().map(read).collect::<Result<_, _>>()?;
    let mut by_tick: BTreeMap<u64, Vec<usize>> = BTreeMap::new();
    for (index, (tick, _)) in lines.iter().enumerate() {
        by_tick.entry(*tick).or_default().push(index);
    }
    if by_tick.len() > MOST_TICKS {
        let count = by_tick.len();
        return Err(Error::invalid(
            Text::new(
                format!("한 번에 볼 수 있는 틱은 {MOST_TICKS}개까지인데 {count}개예요."),
                format!("That is {count} different ticks, and one call can have at most {MOST_TICKS}."),
            ),
            Text::new(
                "틱을 줄이거나 나누어서 여러 번 불러 주세요. 한 틱에서 여러 자리를 보는 것은 괜찮아요.",
                "Use fewer ticks, or split them into several calls. Many places at one tick are fine.",
            ),
        ));
    }
    let asked = by_tick
        .iter()
        .map(|(tick, of)| (*tick, of.iter().map(|index| lines[*index].1.clone()).collect()))
        .collect::<Vec<_>>();
    let seen = core.ask_sight(&caller.who, recording, &asked, &*caller.gone)?;
    core.wants_restart_points(recording);
    let mut items = vec![Value::Null; lines.len()];
    for (index, sight) in by_tick.values().flatten().zip(seen) {
        let (tick, line) = &lines[*index];
        items[*index] = told(*tick, line, &sight);
    }
    all(&items)
}

fn told(tick: u64, line: &SightLine, sight: &Sight) -> Value {
    let mut item = json!({ "tick": tick, "from": line.from, "inside": sight.inside });
    let (Value::Object(fields), Some(to)) = (&mut item, line.to) else { return item };
    let is_free = sight.obstacle.is_none() && sight.no_land_at.is_none();
    let found = |one: &Option<InTheWay>| json!(one);
    fields.insert("to".to_owned(), json!(to));
    fields.insert("distance".to_owned(), json!(distance(line.from, to)));
    fields.insert("clear".to_owned(), is_free.into());
    fields.insert("obstacle".to_owned(), found(&sight.obstacle));
    fields.insert("first_solid".to_owned(), found(&sight.first_solid));
    if let Some(place) = sight.no_land_at {
        // Behind it nobody knows, so that `clear` is false without an obstacle.
        fields.insert("no_land_at".to_owned(), json!(place));
    }
    item
}

fn distance(from: Vec3, to: Vec3) -> f64 {
    let square: f64 = from.iter().zip(to).map(|(a, b)| (a - b) * (a - b)).sum();
    square.sqrt()
}

fn line(check: &Args, summary: &Summary) -> Result<(u64, SightLine), Error> {
    let tick: u64 = check.get("tick")?;
    check_tick(tick, summary.duration_ticks())?;
    let from: Vec3 = check.get("from")?;
    check_place(from)?;
    let to = match (check.find::<Vec3>("to")?, check.find::<Uuid>("to_uuid")?) {
        (Some(_), Some(_)) => {
            return Err(Error::invalid(
                Text::new("to와 to_uuid가 함께 있어요.", "Both to and to_uuid are there."),
                Text::new("둘 가운데 하나만 주세요.", "Give only one of them."),
            ));
        }
        (Some(to), None) => Some(to),
        (None, Some(uuid)) => Some(eyes(summary, uuid, tick)?),
        (None, None) => None,
    };
    if let Some(to) = to {
        check_place(to)?;
        if distance(from, to) > FARTHEST {
            return Err(Error::invalid(
                Text::new("두 자리가 너무 멀어요.", "The two places are too far apart."),
                Text::new(
                    format!("{FARTHEST}블록보다 가까운 두 자리를 골라 주세요."),
                    format!("Choose places within {FARTHEST} blocks of each other."),
                ),
            ));
        }
    }
    Ok((tick, SightLine { from, to }))
}

/// The eyes of an entity. The one who recorded has eyes of their own in the summary, also when dead.
fn eyes(summary: &Summary, uuid: Uuid, tick: u64) -> Result<Vec3, Error> {
    if let Some(recorder) = summary.recorder(tick)?.filter(|recorder| recorder.uuid == uuid) {
        return Ok(recorder.eye_pos);
    }
    if let Some(entity) = summary.entity(uuid, tick)? {
        let [x, y, z] = entity.pos;
        return Ok([x, y + entity.eye_height, z]);
    }
    if summary.entity_spans(uuid).is_empty() {
        return Err(super::recordings::missing(teseract_core::Item::Entity, uuid));
    }
    Err(Error::invalid(
        Text::new(
            format!("그 틱({tick})에는 그 생물이 녹화본에 없어요."),
            format!("That entity is not in the recording at this tick ({tick})."),
        ),
        Text::new(
            "summary_entities_in_range로 언제 있었는지 보고 그 안의 틱을 골라 주세요.",
            "See with summary_entities_in_range when it was there, and choose a tick within.",
        ),
    ))
}
