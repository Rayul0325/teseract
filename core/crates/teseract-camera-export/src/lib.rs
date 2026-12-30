//! Teseract camera data: JSON, After Effects, Blender
//!
//! [`CameraData`] asks the one camera calculation for every frame of the video, and turns the answers into
//! files. No game and no other program is needed.
//!
//! - `json`: the numbers of the calculation as they are, in the shape the spec gives.
//! - `ae_jsx`: a script for After Effects CC 2017 (14.0) and later: File > Scripts > Run Script File.
//! - `blender_glb`: a glTF 2.0 file. A moving field of view needs Blender 4.2 or later; older ones keep the
//!   field of view of the first frame. A glTF file cannot tell Blender the frame rate and the size of the
//!   picture. Set both in Blender before opening the file; for a frame rate that is not whole take the next
//!   whole one, 30 for 29.97, and set the right one afterwards. The first frame of the video is frame 0.
//!
//! # Places in the two programs
//!
//! Blender shows a point (x, y, z) of the world at (x, -z, y), 1 block being 1 metre. After Effects shows it
//! at (x, -y, -z) times the pixels per block. Both programs draw with numbers of about seven digits, which is
//! too few far from the middle of the world. So on an axis where the camera goes further out than 2048 blocks,
//! a whole number of blocks near its path is taken off first. The comment of the composition and the custom
//! property `origin` of the Blender camera say how much. The JSON always has the places of the world.
//!
//! # Cuts
//!
//! Both programs draw a straight line from one frame to the next. Where the view jumps, two more keyframes
//! halfway between the frames keep the jump away from both, also with motion blur.

mod after_effects;
mod gltf;
mod json;
mod rotation;

use teseract_core::{CameraExportFormat, Error, Marker, RecordingId, Scene, SceneId, Text, Vec3};
use teseract_timeline::{Frames, SceneCamera, SummarySource};

use rotation::Rotation;

/// More than four hours at 60 frames per second. Keeps a mistyped `out_point` from filling the memory, and the
/// 32-bit times of a glTF file far enough apart for every keyframe to have its own.
const MOST_FRAMES: u64 = 1_000_000;
/// Up to here a 32-bit number is at most 1/16384 block off.
const FAR: f64 = 2048.0;

/// The camera of a scene at every frame of its video, ready to be written as files.
#[derive(Debug, Clone)]
pub struct CameraData {
    scene_id: SceneId,
    recording_id: RecordingId,
    name: String,
    width: u32,
    height: u32,
    fps: f64,
    /// Second of the scene at which the video begins.
    start: f64,
    frames: Vec<Frame>,
    /// By time.
    markers: Vec<MarkerTime>,
}

#[derive(Debug, Clone)]
struct Frame {
    world_tick: f64,
    pos: Vec3,
    yaw: f64,
    pitch: f64,
    roll: f64,
    fov: f64,
}

/// One appearance of a marker.
#[derive(Debug, Clone, serde::Serialize)]
struct MarkerTime {
    /// Seconds from the beginning of the video.
    time: f64,
    label: Option<String>,
}

/// A keyframe for a program that draws straight lines between keyframes.
struct Key {
    /// Counted in frames. Not whole only around a cut.
    at: f64,
    /// The frame it shows.
    frame: usize,
}

impl CameraData {
    /// Asks the camera calculation for every frame. Size, frame rate and range are those of the video.
    ///
    /// `markers` are those of the recording, `default_fov` is `Advanced::default_fov`. Fails with
    /// `invalid_argument` if there is nothing to show, as a video would.
    pub fn new(
        scene: &Scene,
        source: impl SummarySource,
        markers: &[Marker],
        default_fov: f64,
    ) -> Result<Self, Error> {
        let settings = &scene.export_settings;
        settings.check()?;
        let frames = Frames::new(scene, settings.fps)?;
        if frames.count > MOST_FRAMES {
            return Err(Error::invalid(
                Text::new(
                    format!("카메라 데이터로 내보낼 구간이 너무 길어요({}장).", frames.count),
                    format!("The part to export as camera data is too long ({} frames).", frames.count),
                ),
                Text::new(
                    format!(
                        "{MOST_FRAMES}장을 넘지 않게 scene_set_range로 구간을 줄이거나 fps를 낮춰 주세요."
                    ),
                    format!(
                        "Shorten it with scene_set_range or lower the fps, to {MOST_FRAMES} frames at most."
                    ),
                ),
            ));
        }
        let camera = SceneCamera::new(scene, source, default_fov);
        let at = |t| {
            let now = camera.at(t);
            let (pos, yaw, pitch) = (now.pos, now.yaw, now.pitch);
            Frame { world_tick: now.world_tick, pos, yaw, pitch, roll: now.roll, fov: now.fov }
        };
        let all: Vec<Frame> = frames.times().map(at).collect();
        if !all.iter().all(Frame::is_finite) {
            return Err(Error::internal("the camera calculation gave something that is not a number"));
        }
        let mut shown: Vec<MarkerTime> = Vec::new();
        for marker in markers {
            let times = camera.times_of_tick(marker.tick).into_iter().filter(|t| frames.contains(*t));
            shown.extend(times.map(|t| MarkerTime { time: t - frames.start, label: marker.label.clone() }));
        }
        shown.sort_by(|a, b| a.time.total_cmp(&b.time));
        Ok(Self {
            scene_id: scene.id,
            recording_id: scene.recording_id,
            name: scene.name.clone(),
            width: settings.width,
            height: settings.height,
            fps: settings.fps,
            start: frames.start,
            frames: all,
            markers: shown,
        })
    }

    /// The content of one file. `pixels_per_block` is `Advanced::ae_pixels_per_block`, only for After Effects.
    ///
    /// The JSON always goes along with the others; asking for it is up to the caller.
    pub fn file(&self, format: CameraExportFormat, pixels_per_block: f64) -> Result<Vec<u8>, Error> {
        match format {
            CameraExportFormat::Json => self.json(),
            CameraExportFormat::AeJsx => self.ae_jsx(pixels_per_block).map(String::into_bytes),
            CameraExportFormat::BlenderGlb => self.blender_glb(),
        }
    }

    /// How many frames there are. Never 0.
    pub fn frame_count(&self) -> usize {
        self.frames.len()
    }

    /// What is taken off every place for programs with few digits. 0 on an axis unless the camera is far out.
    fn origin(&self) -> Vec3 {
        [0, 1, 2].map(|axis| {
            let places = || self.frames.iter().map(|f| f.pos[axis]);
            let (low, high) = (places().fold(f64::MAX, f64::min), places().fold(f64::MIN, f64::max));
            if low < -FAR || high > FAR { (low + (high - low) / 2.0).round() } else { 0.0 }
        })
    }

    /// One keyframe for every frame, and two more in the middle of each cut.
    fn keys(&self, rotations: &[Rotation]) -> Vec<Key> {
        let mut keys = Vec::with_capacity(self.frames.len());
        for frame in 0..self.frames.len() {
            if let Some(before) = frame.checked_sub(1)
                && is_cut(
                    &self.frames[before],
                    &self.frames[frame],
                    rotations[before].angle_to(&rotations[frame]),
                )
            {
                let middle = frame as f64 - 0.5;
                keys.push(Key { at: middle - 0.0625, frame: before });
                keys.push(Key { at: middle + 0.0625, frame });
            }
            keys.push(Key { at: frame as f64, frame });
        }
        keys
    }

    fn rotations(&self) -> Vec<Rotation> {
        self.frames.iter().map(|f| Rotation::of_camera(f.yaw, f.pitch, f.roll)).collect()
    }
}

/// The ending of the file name, without the dot.
pub const fn extension(format: CameraExportFormat) -> &'static str {
    match format {
        CameraExportFormat::Json => "json",
        CameraExportFormat::AeJsx => "jsx",
        CameraExportFormat::BlenderGlb => "glb",
    }
}

impl Frame {
    fn is_finite(&self) -> bool {
        let Self { world_tick, pos: [x, y, z], yaw, pitch, roll, fov } = self;
        [world_tick, x, y, z, yaw, pitch, roll, fov].into_iter().all(|n| n.is_finite())
    }
}

/// Whether so much changes from one frame to the next that it can only be a jump. A fast movement taken for a
/// jump does no harm: every frame stays right.
fn is_cut(a: &Frame, b: &Frame, turned: f64) -> bool {
    let moved = (0..3).any(|axis| (b.pos[axis] - a.pos[axis]).abs() > 2.0);
    moved || turned > 20.0 || (b.fov - a.fov).abs() > 10.0
}
