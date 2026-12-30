use std::io::Write;

use serde::Serialize;
use teseract_core::{CAMERA_FORMAT, Error, Vec3};

use crate::{CameraData, Frame};

#[derive(Serialize)]
struct Line {
    frame: usize,
    time: f64,
    world_tick: f64,
    pos: Vec3,
    yaw: f64,
    pitch: f64,
    roll: f64,
    fov: f64,
}

impl CameraData {
    /// The numbers of the camera calculation, to the last bit. One frame per line.
    pub fn json(&self) -> Result<Vec<u8>, Error> {
        self.write_json().map_err(Error::internal)
    }

    fn write_json(&self) -> std::io::Result<Vec<u8>> {
        let mut out = Vec::with_capacity(512 + self.frames.len() * 200);
        let fps = if self.fps.fract() == 0.0 { format!("{:.0}", self.fps) } else { self.fps.to_string() };
        writeln!(out, "{{")?;
        writeln!(out, r#"  "format": "{CAMERA_FORMAT}","#)?;
        writeln!(out, r#"  "scene_id": "{}", "recording_id": "{}","#, self.scene_id, self.recording_id)?;
        write!(out, r#"  "fps": {fps}, "frame_count": {}, "#, self.frames.len())?;
        writeln!(out, r#""width": {}, "height": {},"#, self.width, self.height)?;
        writeln!(out, r#"  "units": {{ "length": "block", "angle": "degree" }},"#)?;
        writeln!(out, r#"  "coordinate_system": "minecraft","#)?;
        writeln!(out, r#"  "fov_axis": "vertical","#)?;
        writeln!(out, r#"  "scene_start": {},"#, serde_json::to_string(&self.start)?)?;
        write!(out, r#"  "frames": "#)?;
        write_list(&mut out, self.frames.iter().enumerate().map(|(frame, now)| self.line(frame, now)))?;
        write!(out, ",\n  \"markers\": ")?;
        write_list(&mut out, self.markers.iter())?;
        writeln!(out, "\n}}")?;
        Ok(out)
    }

    fn line(&self, frame: usize, now: &Frame) -> Line {
        let Frame { world_tick, pos, yaw, pitch, roll, fov } = *now;
        Line { frame, time: frame as f64 / self.fps, world_tick, pos, yaw, pitch, roll, fov }
    }
}

/// A list with one item per line.
fn write_list(out: &mut Vec<u8>, items: impl Iterator<Item = impl Serialize>) -> std::io::Result<()> {
    write!(out, "[")?;
    let mut any = false;
    for item in items {
        write!(out, "{}    ", if any { ",\n" } else { "\n" })?;
        serde_json::to_writer(&mut *out, &item)?;
        any = true;
    }
    write!(out, "{}", if any { "\n  ]" } else { "]" })
}
