use serde_json::{Value, json};
use teseract_core::Error;

use crate::rotation::Rotation;
use crate::{CameraData, Frame};

/// The game's own near plane, in blocks.
const NEAR: f64 = 0.05;
/// Further than the game shows. Without it Blender takes a number so big that near things flicker.
const FAR: f64 = 10_000.0;
const FLOAT: u32 = 5126;

/// The numbers of the animation, one block of them after the other.
#[derive(Default)]
struct Numbers {
    bytes: Vec<u8>,
    views: Vec<Value>,
    accessors: Vec<Value>,
}

impl Numbers {
    /// Adds rows of numbers and gives back the number of their accessor.
    fn add<const N: usize>(&mut self, kind: &str, rows: impl Iterator<Item = [f32; N]>) -> usize {
        let start = self.bytes.len();
        let mut count = 0;
        for row in rows {
            self.bytes.extend(row.into_iter().flat_map(f32::to_le_bytes));
            count += 1;
        }
        self.views.push(json!({
            "buffer": 0, "byteOffset": start, "byteLength": self.bytes.len() - start,
        }));
        self.accessors.push(json!({
            "bufferView": self.views.len() - 1, "componentType": FLOAT, "count": count, "type": kind,
        }));
        self.accessors.len() - 1
    }
}

impl CameraData {
    /// A binary glTF 2.0 file with one moving camera. See the start of this crate for what Blender makes of it.
    ///
    /// With a frame rate that is not whole, such as 29.97, the times in it are those of 30: opened in Blender at
    /// 30 and then switched to 29.97, every frame is where it belongs.
    ///
    /// The camera carries `fps`, `open_at_fps`, `frame_count`, `width`, `height`, `scene_start`, `origin` and `markers` as
    /// extras, which Blender shows as custom properties.
    pub fn blender_glb(&self) -> Result<Vec<u8>, Error> {
        let origin = self.origin();
        let mut rotations = self.rotations();
        for i in 1..rotations.len() {
            rotations[i] = rotations[i].near(&rotations[i - 1]);
        }
        let keys = self.keys(&rotations);
        // Blender keeps keyframes in frames, not seconds, and every version so far (looked at up to 5.4) works
        // those out wrongly when the frame rate is not whole. So the times are for the next whole rate.
        let whole_fps = self.fps.round().max(1.0);
        let times: Vec<f32> = keys.iter().map(|key| (key.at / whole_fps) as f32).collect();

        let mut numbers = Numbers::default();
        let time = numbers.add("SCALAR", times.iter().map(|t| [*t]));
        numbers.accessors[time]["min"] = json!([times.first()]);
        numbers.accessors[time]["max"] = json!([times.last()]);
        let frames = || keys.iter().map(|key| &self.frames[key.frame]);
        let near = |f: &Frame| [0, 1, 2].map(|axis: usize| (f.pos[axis] - origin[axis]) as f32);
        let place = numbers.add("VEC3", frames().map(near));
        let turn = numbers.add("VEC4", keys.iter().map(|key| rotations[key.frame].0.map(|n| n as f32)));

        let mut samplers = vec![sampler(time, place), sampler(time, turn)];
        let mut channels = vec![
            json!({ "sampler": 0, "target": { "node": 0, "path": "translation" } }),
            json!({ "sampler": 1, "target": { "node": 0, "path": "rotation" } }),
        ];
        let first = &self.frames[0];
        let zooms = self.frames.iter().any(|f| f.fov != first.fov);
        if zooms {
            let fov = numbers.add("SCALAR", frames().map(|f| [f.fov.to_radians() as f32]));
            samplers.push(sampler(time, fov));
            let pointer = json!({ "pointer": "/cameras/0/perspective/yfov" });
            let target = json!({ "path": "pointer", "extensions": { "KHR_animation_pointer": pointer } });
            channels.push(json!({ "sampler": 2, "target": target }));
        }

        let Rotation(start_turn) = rotations[0];
        let mut file = json!({
            "asset": { "version": "2.0", "generator": "Teseract" },
            "scene": 0,
            "scenes": [{ "name": self.name, "nodes": [0] }],
            "nodes": [{
                "name": "Teseract Camera",
                "camera": 0,
                "translation": near(first),
                "rotation": start_turn,
                "extras": {
                    "fps": self.fps,
                    "open_at_fps": whole_fps,
                    "frame_count": self.frames.len(),
                    "width": self.width,
                    "height": self.height,
                    "scene_start": self.start,
                    "origin": origin,
                    "markers": self.markers.iter().map(|m| {
                        json!({ "time": m.time, "label": m.label.as_deref().unwrap_or_default() })
                    }).collect::<Vec<_>>(),
                },
            }],
            "cameras": [{
                "name": "Teseract Camera",
                "type": "perspective",
                "perspective": {
                    "aspectRatio": f64::from(self.width) / f64::from(self.height),
                    "yfov": first.fov.to_radians(),
                    "znear": NEAR,
                    "zfar": FAR,
                },
            }],
            "animations": [{ "name": self.name, "samplers": samplers, "channels": channels }],
            "buffers": [{ "byteLength": numbers.bytes.len() }],
            "bufferViews": numbers.views,
            "accessors": numbers.accessors,
        });
        if zooms {
            file["extensionsUsed"] = json!(["KHR_animation_pointer"]);
        }
        pack(&file, &numbers.bytes)
    }
}

fn sampler(input: usize, output: usize) -> Value {
    json!({ "input": input, "output": output, "interpolation": "LINEAR" })
}

/// The header, the JSON filled up with spaces to a multiple of four, and the numbers.
fn pack(file: &Value, numbers: &[u8]) -> Result<Vec<u8>, Error> {
    let mut text = serde_json::to_vec(file).map_err(Error::internal)?;
    text.resize(text.len().next_multiple_of(4), b' ');
    let whole = 12 + 8 + text.len() + 8 + numbers.len();
    let size = |bytes: usize| u32::try_from(bytes).map(u32::to_le_bytes).map_err(Error::internal);
    let mut out = Vec::with_capacity(whole);
    out.extend(b"glTF");
    out.extend(2_u32.to_le_bytes());
    out.extend(size(whole)?);
    for (kind, part) in [(b"JSON", text.as_slice()), (b"BIN\0", numbers)] {
        out.extend(size(part.len())?);
        out.extend(kind);
        out.extend(part);
    }
    Ok(out)
}
