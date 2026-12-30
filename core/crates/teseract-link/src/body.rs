//! The bodies with a fixed layout: cameras and the summary. Everything is little-endian.
//!
//! What the game received (packets, start states) is not here: to the core those are plain bytes.

use serde::{Deserialize, Serialize};
use teseract_core::{
    BlockChange, CameraState, CameraWarning, CameraWarningKind, EntityKind, EntitySnapshot, Falls, Fog, Look,
    Recorder, Rgb, SkyWeather, TickSummary, TrackId, TrackKind, Uuid, Vec3, Weather, WorldSummary,
};

use crate::LinkError;

/// Nine 64-bit numbers for each frame: x, y, z, yaw, pitch, roll, fov, world tick, time of day.
pub const CAMERA_FRAME_BYTES: usize = 9 * 8;

/// A warning that holds for some frames in a row.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct WarningSpan {
    /// The first frame, counted from the first one in the body.
    pub from: u32,
    /// The frame after the last one.
    pub to: u32,
    /// The track.
    pub track_id: TrackId,
    /// What is wrong.
    pub kind: CameraWarningKind,
}

/// Some frames in a row in which the camera is the eyes of somebody.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct EyeSpan {
    /// The first frame, counted from the first one in the body.
    pub from: u32,
    /// The frame after the last one.
    pub to: u32,
    /// Whose eyes.
    pub uuid: Uuid,
    /// The camera is in that head but looks somewhere else, so only the head is left out.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub aside: bool,
}

/// What the body has behind the cameras. A track that changes the look works in every frame, so this holds for all of
/// them.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LookHead {
    /// For `look` in the head: the kinds of [`TrackKind::is_look`] that the scene has, always in the order of that type.
    pub look: Vec<TrackKind>,
    /// For `falls` in the head. `None`: as the biome has it, or no weather at all.
    pub falls: Option<Falls>,
}

/// How many numbers a frame has for this kind. 0 for the kinds that move the camera.
const fn numbers_of(kind: TrackKind) -> usize {
    match kind {
        TrackKind::Fog | TrackKind::Weather => 2,
        TrackKind::FogColor | TrackKind::SkyColor => 3,
        TrackKind::NightVision => 1,
        _ => 0,
    }
}

fn numbers(look: &Look, kind: TrackKind) -> Option<Vec<f64>> {
    let color = |color: Option<Rgb>| color.map(|c| vec![c.red, c.green, c.blue]);
    match kind {
        TrackKind::Fog => look.fog.map(|fog| vec![fog.start, fog.end]),
        TrackKind::FogColor => color(look.fog_color),
        TrackKind::SkyColor => color(look.sky_color),
        TrackKind::Weather => look.weather.map(|weather| vec![weather.rain, weather.thunder]),
        TrackKind::NightVision => look.night_vision.map(|strength| vec![strength]),
        _ => None,
    }
}

impl LookHead {
    /// What these cameras, which are all of one scene, say about the look.
    pub fn of(cameras: &[CameraState]) -> Self {
        let has = |kind: &TrackKind| {
            !cameras.is_empty() && cameras.iter().all(|camera| numbers(&camera.look, *kind).is_some())
        };
        let look: Vec<_> = TrackKind::ALL.iter().copied().filter(has).collect();
        let falls = cameras.first().and_then(|camera| camera.look.weather).map(|weather| weather.falls);
        Self { look, falls: falls.filter(|falls| *falls != Falls::ByBiome) }
    }

    /// Bytes for each frame, camera and look together.
    pub fn frame_bytes(&self) -> usize {
        CAMERA_FRAME_BYTES + 8 * self.look.iter().map(|kind| numbers_of(*kind)).sum::<usize>()
    }

    fn read(&self, from: &mut Cursor<'_>) -> Result<Look, LinkError> {
        let mut look = Look::default();
        for kind in &self.look {
            match kind {
                TrackKind::Fog => look.fog = Some(Fog { start: from.f64()?, end: from.f64()? }),
                TrackKind::FogColor => look.fog_color = Some(from.color()?),
                TrackKind::SkyColor => look.sky_color = Some(from.color()?),
                TrackKind::Weather => {
                    let falls = self.falls.unwrap_or_default();
                    look.weather = Some(SkyWeather { rain: from.f64()?, thunder: from.f64()?, falls });
                }
                TrackKind::NightVision => look.night_vision = Some(from.f64()?),
                other => return Err(LinkError::BadMessage(format!("{other} is nothing one sees"))),
            }
        }
        Ok(look)
    }
}

/// For the head of `camera_frames` and `preview_request`: when the camera is whose eyes.
pub fn eye_spans(cameras: &[CameraState]) -> Vec<EyeSpan> {
    let mut spans: Vec<EyeSpan> = Vec::new();
    for (frame, camera) in (0_u32..).zip(cameras) {
        let Some(uuid) = camera.eyes else { continue };
        match spans.last_mut() {
            Some(last) if last.to == frame && last.uuid == uuid && last.aside == camera.aside => {
                last.to = frame + 1;
            }
            _ => spans.push(EyeSpan { from: frame, to: frame + 1, uuid, aside: camera.aside }),
        }
    }
    spans
}

/// The body of `camera_frames` and `preview_request`, and what goes into the head with it: the warnings, and what
/// the body has behind the cameras. Without tracks for the look that is nothing.
pub fn encode_cameras(cameras: &[CameraState]) -> (Vec<u8>, Vec<WarningSpan>, LookHead) {
    let head = LookHead::of(cameras);
    let mut body = Vec::with_capacity(cameras.len() * head.frame_bytes());
    let mut spans: Vec<WarningSpan> = Vec::new();
    for (frame, camera) in (0_u32..).zip(cameras) {
        let [x, y, z] = camera.pos;
        let numbers = [
            x,
            y,
            z,
            camera.yaw,
            camera.pitch,
            camera.roll,
            camera.fov,
            camera.world_tick,
            camera.time_of_day,
        ];
        for number in numbers {
            body.extend_from_slice(&number.to_le_bytes());
        }
        for warning in &camera.warnings {
            let same = |span: &&mut WarningSpan| {
                span.to == frame && span.track_id == warning.track_id && span.kind == warning.kind
            };
            match spans.iter_mut().find(same) {
                Some(span) => span.to = frame + 1,
                None => spans.push(WarningSpan {
                    from: frame,
                    to: frame + 1,
                    track_id: warning.track_id,
                    kind: warning.kind,
                }),
            }
        }
    }
    for camera in cameras {
        for number in head.look.iter().filter_map(|kind| numbers(&camera.look, *kind)).flatten() {
            body.extend_from_slice(&number.to_le_bytes());
        }
    }
    (body, spans, head)
}

/// The reverse of [`encode_cameras`] and [`eye_spans`].
pub fn decode_cameras(
    body: &[u8],
    warnings: &[WarningSpan],
    eyes: &[EyeSpan],
    look: &LookHead,
) -> Result<Vec<CameraState>, LinkError> {
    if !body.len().is_multiple_of(look.frame_bytes()) {
        return Err(LinkError::BadMessage("the cameras do not end where they should".to_owned()));
    }
    let mut from = Cursor(body);
    let count = body.len() / look.frame_bytes();
    let mut cameras = Vec::with_capacity(count);
    for frame in 0..count as u32 {
        let whose = eyes.iter().find(|span| (span.from..span.to).contains(&frame));
        cameras.push(CameraState {
            pos: from.vec3()?,
            yaw: from.f64()?,
            pitch: from.f64()?,
            roll: from.f64()?,
            fov: from.f64()?,
            world_tick: from.f64()?,
            time_of_day: from.f64()?,
            look: Look::default(),
            warnings: warnings
                .iter()
                .filter(|span| (span.from..span.to).contains(&frame))
                .map(|span| CameraWarning { track_id: span.track_id, kind: span.kind })
                .collect(),
            eyes: whose.map(|span| span.uuid),
            aside: whose.is_some_and(|span| span.aside),
        });
    }
    for camera in &mut cameras {
        camera.look = look.read(&mut from)?;
    }
    Ok(cameras)
}

/// One row of the summary.
#[derive(Debug, Clone, PartialEq)]
pub enum SummaryRow {
    /// Who was where at one tick.
    Tick(TickSummary),
    /// A block that changed.
    Block(BlockChange),
}

/// The body of a `summary` step: any number of rows, one after the other. Fails only if a text is longer than
/// 65,535 bytes.
pub fn encode_summary(rows: &[SummaryRow]) -> Result<Vec<u8>, LinkError> {
    let mut to = Vec::new();
    for row in rows {
        match row {
            SummaryRow::Tick(tick) => {
                to.push(1);
                to.extend_from_slice(&tick.tick.to_le_bytes());
                to.extend_from_slice(tick.recorder.uuid.as_bytes());
                put_f64(&mut to, &tick.recorder.eye_pos);
                put_f64(&mut to, &[tick.recorder.yaw, tick.recorder.pitch]);
                put_text(&mut to, &tick.world.dimension)?;
                to.extend_from_slice(&tick.world.time_of_day.to_le_bytes());
                to.push(place_of(Weather::ALL, tick.world.weather));
                to.extend_from_slice(&(tick.entities.len() as u32).to_le_bytes());
                for entity in &tick.entities {
                    to.extend_from_slice(entity.uuid.as_bytes());
                    to.push(place_of(EntityKind::ALL, entity.kind));
                    put_text(&mut to, &entity.entity_type)?;
                    put_text(&mut to, &entity.name)?;
                    put_f64(&mut to, &entity.pos);
                    let rest = [entity.yaw, entity.pitch, entity.head_yaw, entity.height, entity.eye_height];
                    put_f64(&mut to, &rest);
                }
            }
            SummaryRow::Block(change) => {
                to.push(2);
                to.extend_from_slice(&change.tick.to_le_bytes());
                for number in change.pos {
                    to.extend_from_slice(&number.to_le_bytes());
                }
                put_text(&mut to, &change.block)?;
            }
        }
    }
    Ok(to)
}

/// The reverse of [`encode_summary`].
pub fn decode_summary(body: &[u8]) -> Result<Vec<SummaryRow>, LinkError> {
    let mut from = Cursor(body);
    let mut rows = Vec::new();
    while !from.0.is_empty() {
        rows.push(match from.u8()? {
            1 => {
                let tick = from.u64()?;
                let recorder = Recorder {
                    uuid: from.uuid()?,
                    eye_pos: from.vec3()?,
                    yaw: from.f64()?,
                    pitch: from.f64()?,
                };
                let world = WorldSummary {
                    dimension: from.text()?,
                    time_of_day: from.u32()?,
                    weather: from.one_of(Weather::ALL)?,
                };
                let count = from.u32()?;
                // No room is set aside for `count`: a wrong one just runs into the end of the body.
                let mut entities = Vec::new();
                for _ in 0..count {
                    entities.push(EntitySnapshot {
                        uuid: from.uuid()?,
                        kind: from.one_of(EntityKind::ALL)?,
                        entity_type: from.text()?,
                        name: from.text()?,
                        pos: from.vec3()?,
                        yaw: from.f64()?,
                        pitch: from.f64()?,
                        head_yaw: from.f64()?,
                        height: from.f64()?,
                        eye_height: from.f64()?,
                    });
                }
                SummaryRow::Tick(TickSummary { tick, recorder, world, entities })
            }
            2 => SummaryRow::Block(BlockChange {
                tick: from.u64()?,
                pos: [from.i32()?, from.i32()?, from.i32()?],
                block: from.text()?,
            }),
            other => return Err(LinkError::BadMessage(format!("no summary row is called {other}"))),
        });
    }
    Ok(rows)
}

fn put_f64(to: &mut Vec<u8>, numbers: &[f64]) {
    for number in numbers {
        to.extend_from_slice(&number.to_le_bytes());
    }
}

/// Two bytes for the length, then UTF-8.
fn put_text(to: &mut Vec<u8>, text: &str) -> Result<(), LinkError> {
    let len = u16::try_from(text.len())
        .map_err(|_| LinkError::BadMessage(format!("a text of {} bytes is too long", text.len())))?;
    to.extend_from_slice(&len.to_le_bytes());
    to.extend_from_slice(text.as_bytes());
    Ok(())
}

/// Names with a fixed list travel as their place in the list of the spec, from 0. The lists are short.
fn place_of<T: PartialEq>(all: &[T], one: T) -> u8 {
    all.iter().position(|other| *other == one).unwrap_or_default() as u8
}

struct Cursor<'a>(&'a [u8]);

impl Cursor<'_> {
    fn take<const N: usize>(&mut self) -> Result<[u8; N], LinkError> {
        let (bytes, rest) = self.0.split_first_chunk().ok_or_else(cut_short)?;
        self.0 = rest;
        Ok(*bytes)
    }

    fn u8(&mut self) -> Result<u8, LinkError> {
        self.take().map(u8::from_le_bytes)
    }

    fn u32(&mut self) -> Result<u32, LinkError> {
        self.take().map(u32::from_le_bytes)
    }

    fn i32(&mut self) -> Result<i32, LinkError> {
        self.take().map(i32::from_le_bytes)
    }

    fn u64(&mut self) -> Result<u64, LinkError> {
        self.take().map(u64::from_le_bytes)
    }

    fn f64(&mut self) -> Result<f64, LinkError> {
        let number = self.take().map(f64::from_le_bytes)?;
        if number.is_finite() {
            Ok(number)
        } else {
            Err(LinkError::BadMessage("a number is not a number".to_owned()))
        }
    }

    fn vec3(&mut self) -> Result<Vec3, LinkError> {
        Ok([self.f64()?, self.f64()?, self.f64()?])
    }

    fn color(&mut self) -> Result<Rgb, LinkError> {
        Ok(Rgb { red: self.f64()?, green: self.f64()?, blue: self.f64()? })
    }

    fn uuid(&mut self) -> Result<Uuid, LinkError> {
        self.take().map(Uuid::from_bytes)
    }

    fn one_of<T: Copy>(&mut self, all: &[T]) -> Result<T, LinkError> {
        let place = self.u8()?;
        all.get(usize::from(place))
            .copied()
            .ok_or_else(|| LinkError::BadMessage(format!("{place} is not in the list")))
    }

    fn text(&mut self) -> Result<String, LinkError> {
        let len = usize::from(self.take().map(u16::from_le_bytes)?);
        let (text, rest) = self.0.split_at_checked(len).ok_or_else(cut_short)?;
        self.0 = rest;
        String::from_utf8(text.to_vec()).map_err(|_| LinkError::BadMessage("a text is not UTF-8".to_owned()))
    }
}

fn cut_short() -> LinkError {
    LinkError::BadMessage("the body ends too early".to_owned())
}
