//! Scenes to export, and the picture of the game worked out from the text of the spec.
#![allow(dead_code, unused_imports, clippy::unwrap_used, clippy::panic)]

/// The made-up recording and the short ways to build scenes, shared with the tests of the calculation.
#[path = "../../../teseract-timeline/tests/common/mod.rs"]
mod timeline;

use serde_json::{Value, json};
use teseract_camera_export::CameraData;
use teseract_core::*;
pub use timeline::*;

pub type Pixel = [f64; 2];

pub fn data(scene: &Scene) -> CameraData {
    CameraData::new(scene, WORLD, &[], FOV).unwrap()
}

pub fn marker(tick: u64, label: Option<&str>) -> Marker {
    Marker { id: MarkerId::random(), tick, label: label.map(str::to_owned), color: Color::default() }
}

/// The JSON of a scene, read back.
pub fn read_json(data: &CameraData) -> Value {
    serde_json::from_slice(&data.json().unwrap()).unwrap()
}

/// What the game shows in one frame, from section 6.5 of the spec.
#[derive(Debug, Clone, Copy)]
pub struct Game {
    pub pos: Vec3,
    right: Vec3,
    up: Vec3,
    ahead: Vec3,
    /// Pixels per unit of slope.
    zoom: f64,
    middle: Pixel,
}

fn dot(a: Vec3, b: Vec3) -> f64 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

fn cross(a: Vec3, b: Vec3) -> Vec3 {
    [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]]
}

/// `x * a + y * b`
fn mix(x: f64, a: Vec3, y: f64, b: Vec3) -> Vec3 {
    [0, 1, 2].map(|i| x * a[i] + y * b[i])
}

impl Game {
    pub fn new(now: &CameraState, width: u32, height: u32) -> Self {
        let (yaw, pitch, roll) = (now.yaw.to_radians(), now.pitch.to_radians(), now.roll.to_radians());
        let ahead = [-yaw.sin() * pitch.cos(), -pitch.sin(), yaw.cos() * pitch.cos()];
        // A quarter turn to the right adds 90 to yaw and stays level.
        let right = [-yaw.cos(), 0.0, -yaw.sin()];
        let up = cross(right, ahead);
        // Clockwise, seen from behind: the top of the camera goes to the right.
        let (up, right) = (mix(roll.cos(), up, roll.sin(), right), mix(roll.cos(), right, -roll.sin(), up));
        let (width, height) = (f64::from(width), f64::from(height));
        let zoom = height / 2.0 / (now.fov.to_radians() / 2.0).tan();
        Self { pos: now.pos, right, up, ahead, zoom, middle: [width / 2.0, height / 2.0] }
    }

    /// Where a point of the world is in the picture, from the top left corner.
    pub fn pixel(&self, point: Vec3) -> Pixel {
        let to = mix(1.0, point, -1.0, self.pos);
        let depth = dot(to, self.ahead);
        [
            self.middle[0] + self.zoom * dot(to, self.right) / depth,
            self.middle[1] - self.zoom * dot(to, self.up) / depth,
        ]
    }

    /// Points of the world all over the picture, near and far.
    pub fn points(&self) -> Vec<Vec3> {
        let mut points = Vec::new();
        for (x, y, depth) in
            [(0.0, 0.0, 5.0), (-0.95, -0.9, 1.5), (0.9, -0.95, 12.0), (0.95, 0.9, 90.0), (-0.9, 0.95, 3.0)]
        {
            let across =
                mix(x * self.middle[0] / self.zoom, self.right, y * self.middle[1] / self.zoom, self.up);
            points.push(mix(1.0, self.pos, depth, mix(1.0, self.ahead, 1.0, across)));
        }
        points
    }
}

pub fn distance(a: Pixel, b: Pixel) -> f64 {
    (a[0] - b[0]).hypot(a[1] - b[1])
}

/// A scene to export.
pub struct Sample {
    pub name: &'static str,
    pub scene: Scene,
    pub markers: Vec<Marker>,
}

type Spot = (f64, (Vec3, f64, f64));

fn sample(name: &'static str, size: (u32, u32, f64), tracks: Vec<Track>) -> Sample {
    let mut scene = scene(tracks);
    (scene.export_settings.width, scene.export_settings.height, scene.export_settings.fps) = size;
    scene.name = format!("장면 \"{name}\"");
    let markers =
        vec![marker(20, Some("점프 \"!\" \\ \u{2028}😀")), marker(20, Some("둘째")), marker(45, None)];
    Sample { name, scene, markers }
}

/// Scenes with everything that is hard on the way to another program.
pub fn samples() -> Vec<Sample> {
    use Interpolation::{Hold, Linear, Smooth};
    let one = |settings, way, list: &[(f64, f64)]| numbers(settings, way, list);
    let spots: [Spot; 4] = [
        (0.0, ([0.0, 64.0, 0.0], 350.0, 0.0)),
        (2.0, ([10.0, 70.0, 5.0], 10.0, 60.0)),
        (3.0, ([14.0, 66.0, -20.0], 100.0, -70.0)),
        (8.0, ([-40.0, 80.0, 30.0], -160.0, 20.0)),
    ];
    let shake = track(
        TrackSettings::CameraShake { seed: 7 },
        keys(Linear, &[(0.5, 3.0), (7.0, 1.0)], |i| KeyframeValue::CameraShake {
            intensity: i,
            frequency: 2.0,
        }),
    );
    let everything = vec![
        // The view jumps where these begin and end.
        follow(ALWAYS, true, [0.5, 2.0, -4.0], 3.5, 4.5),
        orbit(OrbitCenter::Point([100.0, 70.0, -50.0]), 5.0, 6.0),
        camera(Smooth, &spots),
        one(TrackSettings::Fov, Smooth, &[(0.0, 70.0), (2.0, 10.0), (4.0, 110.0), (6.0, 170.0), (8.0, 30.0)]),
        one(TrackSettings::Roll, Linear, &[(0.0, 170.0), (2.0, -170.0), (8.0, 40.0)]),
        one(TrackSettings::Timelapse, Linear, &[(4.0, 10.0), (6.0, 60.0)]),
        shake,
    ];
    let up_and_down: [Spot; 6] = [
        (0.0, ([5.0, 90.0, 5.0], 0.0, 90.0)),
        (1.0, ([5.0, 90.0, 5.0], 270.0, 90.0)),
        (2.0, ([5.0, 70.0, 5.0], 270.0, -90.0)),
        (3.0, ([6.0, 70.0, 9.0], 45.0, -90.0)),
        (4.0, ([6.0, 70.0, 9.0], 180.0, 0.0)),
        (5.0, ([6.0, 70.0, 9.0], 0.0, 89.9)),
    ];
    // Orientation in After Effects has its weak spot exactly there.
    let east_and_west: [Spot; 6] = [
        (0.0, ([0.0, 64.0, 0.0], 60.0, 0.0)),
        (1.0, ([0.0, 64.0, 0.0], 90.0, 0.0)),
        (2.0, ([0.0, 64.0, 0.0], 90.0, 0.0)),
        (3.0, ([0.0, 64.0, 9.0], 270.0, 0.0)),
        (4.0, ([0.0, 64.0, 9.0], 270.0, 1e-6)),
        (5.0, ([0.0, 64.0, 9.0], 100.0, 0.5)),
    ];
    let far: [Spot; 2] = [
        (1.0, ([1_000_000.3, 64.0, -29_999_000.7], 30.0, 10.0)),
        (4.0, ([1_000_050.1, 80.0, -29_999_080.2], 200.0, 40.0)),
    ];
    let long: [Spot; 5] = [
        (0.0, ([0.0, 64.0, 0.0], 0.0, 0.0)),
        (546.0, ([900.0, 90.0, 500.0], 3000.0, 30.0)),
        // Cuts late in a long video, where the times of a glTF file are least exact.
        (546.5, ([-900.0, 64.0, 0.0], 3160.0, -30.0)),
        (547.01, ([800.0, 64.0, 0.0], 3000.0, 30.0)),
        (600.0, ([0.0, 64.0, 0.0], 0.0, 0.0)),
    ];
    vec![
        sample("everything", (1920, 1080, 60.0), everything),
        sample(
            "up-and-down",
            (1280, 720, 24.0),
            vec![
                camera(Linear, &up_and_down),
                one(TrackSettings::Roll, Linear, &[(0.0, 0.0), (3.0, 90.0), (5.0, 0.0)]),
            ],
        ),
        sample(
            "east-and-west",
            (1080, 1920, 30.0),
            vec![camera(Linear, &east_and_west), one(TrackSettings::Fov, Hold, &[(0.0, 50.0), (2.5, 90.0)])],
        ),
        sample("far", (3840, 2160, 25.0), vec![camera(Smooth, &far)]),
        sample(
            "eyes",
            (1920, 1080, 29.97),
            vec![one(TrackSettings::Speed, Linear, &[(0.0, 1.0), (4.0, 0.2)])],
        ),
        sample(
            "long",
            (1920, 1080, 60.0),
            vec![camera(Hold, &long), one(TrackSettings::Fov, Linear, &[(0.0, 80.0), (600.0, 40.0)])],
        ),
    ]
}

/// The camera of the shared calculation at every frame.
pub fn states(scene: &Scene) -> Vec<CameraState> {
    let frames = teseract_timeline::Frames::new(scene, scene.export_settings.fps).unwrap();
    let camera = teseract_timeline::SceneCamera::new(scene, WORLD, FOV);
    frames.times().map(|t| camera.at(t)).collect()
}

/// Points of the world with their place in the picture of the game, for a program to compare with.
pub fn expected(scene: &Scene) -> Value {
    let settings = &scene.export_settings;
    let states = states(scene);
    let step = if states.len() > 600 { 97 } else { 1 };
    let last = states.len() - 1;
    let wanted = |i: usize| i.is_multiple_of(step) || i == last || is_near_jump(&states, i);
    let frames: Vec<Value> = (0..states.len())
        .filter(|i| wanted(*i))
        .map(|i| {
            let game = Game::new(&states[i], settings.width, settings.height);
            let points = game.points();
            let pixels: Vec<Pixel> = points.iter().map(|p| game.pixel(*p)).collect();
            json!({ "frame": i, "points": points, "pixels": pixels })
        })
        .collect();
    json!({
        "name": scene.name, "fps": settings.fps, "width": settings.width, "height": settings.height,
        "frame_count": states.len(), "frames": frames,
    })
}

fn is_near_jump(states: &[CameraState], i: usize) -> bool {
    let far = |a: &CameraState, b: &CameraState| (0..3).any(|axis| (a.pos[axis] - b.pos[axis]).abs() > 5.0);
    let from = i.saturating_sub(2);
    states[from..(i + 3).min(states.len())].windows(2).any(|pair| far(&pair[0], &pair[1]))
}
