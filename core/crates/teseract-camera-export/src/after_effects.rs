use std::fmt::Write;

use teseract_core::{Error, Text};

use crate::rotation::Rotation;
use crate::{CameraData, Key};

/// The part of the script that is always the same. The numbers go where `//NUMBERS` stands.
const SCRIPT: &str = include_str!("after_effects.jsx");
/// Keyframes in one call. One list with everything could be too much for the script engine.
const KEYS_PER_CALL: usize = 200;

/// Korean, English
const TOO_OLD: [&str; 2] = [
    "이 스크립트는 애프터이펙트 CC 2017(14.0)부터 돌아가요. 더 새 버전에서 다시 실행해 주세요.",
    "This script needs After Effects CC 2017 (14.0) or later. Please run it again in a newer version.",
];
/// Korean, English. What After Effects says about it follows.
const FAILED: [&str; 2] = [
    "카메라 컴포지션을 만들지 못했어요. 만들다 만 것은 지웠어요.\n\n애프터이펙트의 컴포지션은 길이 3시간, 1초에 99장, 한 변 30000픽셀까지예요. 장면이 그보다 크면 Teseract에서 줄여서 다시 내보내 주세요.\n\n애프터이펙트가 알려 준 까닭: ",
    "The camera composition could not be made. What was begun has been removed.\n\nA composition in After Effects can have up to 3 hours, 99 frames per second and 30000 pixels on a side. If the scene is bigger, make it smaller in Teseract and export it again.\n\nAfter Effects says: ",
];

/// The three numbers of `Orientation`, in degrees.
type Angles = [f64; 3];

impl CameraData {
    /// A script that makes a composition with a 3D camera, for After Effects CC 2017 (14.0) and later.
    ///
    /// Only plain ASCII, so it reads the same whatever encoding the computer expects. Fails with
    /// `invalid_argument` if `pixels_per_block` is not above 0.
    pub fn ae_jsx(&self, pixels_per_block: f64) -> Result<String, Error> {
        if !(pixels_per_block.is_finite() && pixels_per_block > 0.0) {
            return Err(Error::invalid(
                Text::new(
                    format!("1블록을 몇 픽셀로 할지가 맞지 않아요({pixels_per_block})."),
                    format!("The pixels per block do not fit ({pixels_per_block})."),
                ),
                Text::new(
                    "설정 파일의 ae_pixels_per_block에 100처럼 0보다 큰 수를 넣어 주세요.",
                    "Set ae_pixels_per_block in the settings file to a number above 0, like 100.",
                ),
            ));
        }
        let numbers = self.numbers(pixels_per_block).map_err(Error::internal)?;
        Ok(SCRIPT.replacen("//NUMBERS", numbers.trim_end(), 1))
    }

    fn numbers(&self, scale: f64) -> Result<String, std::fmt::Error> {
        let origin = self.origin();
        let rotations = self.rotations();
        let keys = self.keys(&rotations);
        let mut turns: Vec<Angles> = Vec::with_capacity(rotations.len());
        for rotation in &rotations {
            turns.push(orientation(rotation, turns.last().copied().unwrap_or_default()));
        }

        let mut out = String::with_capacity(4096 + keys.len() * 100);
        writeln!(out, "var NAME = {};", quote(&self.name))?;
        writeln!(out, "var WIDTH = {}, HEIGHT = {}, FPS = {};", self.width, self.height, self.fps)?;
        writeln!(out, "var FRAMES = {};", self.frames.len())?;
        let [x, y, z] = origin;
        let about = format!(
            "Teseract: X, Y, Z in Minecraft = [(X - ({x})) * {scale}, (Y - ({y})) * -{scale}, (Z - ({z})) * -{scale}]"
        );
        writeln!(out, "var ABOUT = {};", quote(&about))?;

        for (name, [korean, english]) in [("TOO_OLD", TOO_OLD), ("FAILED", FAILED)] {
            writeln!(out, "var {name} = [{}, {}];", quote(korean), quote(english))?;
        }

        writeln!(out, "// The number of the last keyframe before each cut.")?;
        let cuts =
            keys.windows(2).enumerate().filter(|(_, pair)| pair[0].at.fract() == 0.0 && is_guard(&pair[1]));
        let cuts: Vec<String> = cuts.map(|(before, _)| (before + 1).to_string()).collect();
        writeln!(out, "var CUTS = [{}];", cuts.join(", "))?;

        writeln!(out, "// Frame, text")?;
        writeln!(out, "var MARKERS = [")?;
        let mut at_once: Vec<(f64, String)> = Vec::new();
        for marker in &self.markers {
            // A composition ends with its last frame, and keeps one marker for each moment.
            let frame = tidy((marker.time * self.fps).min(self.frames.len() as f64 - 1.0), 1e6);
            let label = marker.label.as_deref().unwrap_or_default();
            match at_once.last_mut() {
                Some((same, text)) if *same == frame => {
                    if !text.is_empty() && !label.is_empty() {
                        text.push_str(" / ");
                    }
                    text.push_str(label);
                }
                _ => at_once.push((frame, label.to_owned())),
            }
        }
        let lines: Vec<String> =
            at_once.iter().map(|(at, text)| format!("[{at}, {}]", quote(text))).collect();
        writeln!(out, "{}\n];", lines.join(",\n"))?;

        writeln!(out, "// Frame, position x, y, z, orientation x, y, z, zoom")?;
        for part in keys.chunks(KEYS_PER_CALL) {
            writeln!(out, "add([")?;
            for (i, key) in part.iter().enumerate() {
                let frame = &self.frames[key.frame];
                // After Effects: x to the right, y down, z away from the viewer.
                let [x, y, z] = [(0, scale), (1, -scale), (2, -scale)]
                    .map(|(axis, scale): (usize, f64)| tidy((frame.pos[axis] - origin[axis]) * scale, 1e6));
                let [a, b, c] = turns[key.frame].map(in_one_turn);
                let zoom = tidy(f64::from(self.height) / 2.0 / libm::tan(frame.fov.to_radians() / 2.0), 1e6);
                let end = if i + 1 < part.len() { "," } else { "" };
                writeln!(out, "{},{x},{y},{z},{a},{b},{c},{zoom}{end}", key.at)?;
            }
            writeln!(out, "]);")?;
        }
        Ok(out)
    }
}

fn is_guard(key: &Key) -> bool {
    key.at.fract() != 0.0
}

/// Rounded to a fraction of `parts`, without a minus in front of 0.
fn tidy(number: f64, parts: f64) -> f64 {
    let rounded = (number * parts).round() / parts;
    // A number this big has no such fractions, and the multiplication could overflow.
    if rounded.is_finite() { rounded + 0.0 } else { number }
}

/// `Orientation` knows only 0 to 360 degrees and always takes the short way.
fn in_one_turn(angle: f64) -> f64 {
    let angle = tidy(angle.rem_euclid(360.0), 1e9);
    if angle < 360.0 { angle } else { 0.0 }
}

/// The value of `Orientation`: After Effects turns around its z axis first, then y, then x.
///
/// Two sets of angles give the same rotation. The one nearer to `before` is taken, so that the angles move
/// smoothly wherever they can.
fn orientation(rotation: &Rotation, before: Angles) -> Angles {
    // The axes of After Effects are those of Minecraft after half a turn around x.
    let Rotation([x, y, z, w]) = *rotation;
    let (y, z) = (-y, -z);
    let (row0, row1) = (
        [1.0 - 2.0 * (y * y + z * z), 2.0 * (x * y - z * w), 2.0 * (x * z + y * w)],
        [2.0 * (x * y + z * w), 1.0 - 2.0 * (x * x + z * z), 2.0 * (y * z - x * w)],
    );
    let last = 1.0 - 2.0 * (x * x + y * y);
    let degrees = |y: f64, x: f64| libm::atan2(y, x).to_degrees();

    let across = libm::hypot(row1[2], last);
    let turn_y = degrees(row0[2], across);
    if across < 1e-7 {
        // Exactly east or west: x and z turn around the same line, so z can stay as it was.
        let both = degrees(row1[0], row1[1]);
        let turn_z = before[2];
        return [if turn_y > 0.0 { both - turn_z } else { turn_z - both }, turn_y, turn_z];
    }
    let turn_x = degrees(-row1[2], last);
    let turn_z = degrees(-row0[1], row0[0]);
    let one = [turn_x, turn_y, turn_z];
    let other = [turn_x + 180.0, 180.0 - turn_y, turn_z + 180.0];
    let way = |to: &Angles| {
        (0..3).map(|i| (to[i] - before[i] + 180.0).rem_euclid(360.0) - 180.0).map(f64::abs).sum()
    };
    let (way_one, way_other): (f64, f64) = (way(&one), way(&other));
    if way_other < way_one { other } else { one }
}

/// A text of the script, in ASCII.
fn quote(text: &str) -> String {
    let mut out = String::from("\"");
    for unit in text.encode_utf16() {
        match u8::try_from(unit) {
            Ok(b @ (b' '..=b'~')) if !matches!(b, b'"' | b'\\') => out.push(char::from(b)),
            _ => out.push_str(&format!("\\u{unit:04x}")),
        }
    }
    out.push('"');
    out
}
