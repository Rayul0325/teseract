//! Whether a point of the world lands where the game shows it, in After Effects and in Blender.
//!
//! Two ways: with the camera of each program written down here from its own documentation, for thousands of
//! random views, and with the programs themselves. Those run when they are on this computer:
//! - `after_effects.js` runs the script in Node.js with a stand-in for After Effects (`node` on `PATH`)
//! - `blender.py` opens the file in Blender without a window (`TESERACT_BLENDER`, or the usual place on a Mac)
//!
//! `TESERACT_CAMERA_FILES` names a folder to write the files to, to check them on another computer.
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::Instant;

use common::*;
use proptest::prelude::*;
use serde_json::Value;
use teseract_camera_export::CameraData;
use teseract_core::*;

fn rows(value: &Value) -> Vec<f64> {
    value.as_array().unwrap().iter().map(|n| n.as_f64().unwrap()).collect()
}

/// A keyframe of the script: frame, position, orientation, zoom.
struct AeKey {
    at: f64,
    position: Vec3,
    orientation: Vec3,
    zoom: f64,
}

/// The keyframes of the script, and what it takes off every place.
fn read_script(script: &str) -> (Vec<AeKey>, Vec3) {
    let mut keys = Vec::new();
    for part in script.split("\nadd(").skip(1) {
        let numbers = rows(&serde_json::from_str(part.split_once(");").unwrap().0).unwrap());
        for row in numbers.as_chunks::<8>().0 {
            let (position, orientation) = ([row[1], row[2], row[3]], [row[4], row[5], row[6]]);
            keys.push(AeKey { at: row[0], position, orientation, zoom: row[7] });
        }
    }
    let origin = ["(X - (", "(Y - (", "(Z - ("]
        .map(|start| script.split_once(start).unwrap().1.split_once(')').unwrap().0.parse().unwrap());
    (keys, origin)
}

fn turn(degrees: f64, a: f64, b: f64) -> (f64, f64) {
    let (sin, cos) = degrees.to_radians().sin_cos();
    (cos * a - sin * b, sin * a + cos * b)
}

/// The picture of After Effects. x goes to the right, y down and z away from the viewer. A layer is turned
/// around z first (clockwise in the picture), then y, then x, and a camera that is not turned looks along z.
/// `Zoom` is the distance in pixels at which things have their own size.
fn ae_pixel(key: &AeKey, size: (u32, u32), point: Vec3) -> Pixel {
    let [x, y, z] = [0, 1, 2].map(|i| point[i] - key.position[i]);
    let [a, b, c] = key.orientation;
    let (y, z) = turn(-a, y, z);
    let (z, x) = turn(-b, z, x);
    let (x, y) = turn(-c, x, y);
    [f64::from(size.0) / 2.0 + x * key.zoom / z, f64::from(size.1) / 2.0 + y * key.zoom / z]
}

/// A place of the world in After Effects with 100 pixels per block.
fn in_ae([x, y, z]: Vec3, origin: Vec3) -> Vec3 {
    [(x - origin[0]) * 100.0, (y - origin[1]) * -100.0, (z - origin[2]) * -100.0]
}

/// A keyframe of the glTF file.
#[derive(Clone)]
struct GltfKey {
    time: f64,
    translation: Vec3,
    rotation: [f64; 4],
    yfov: f64,
}

fn read_glb(file: &[u8]) -> (Value, Vec<GltfKey>) {
    let int = |at: usize| u32::from_le_bytes(file[at..at + 4].try_into().unwrap()) as usize;
    assert_eq!((&file[..4], int(4), int(8)), (b"glTF".as_slice(), 2, file.len()));
    let text = 20..20 + int(12);
    assert_eq!((&file[16..20], text.end % 4), (b"JSON".as_slice(), 0));
    assert_eq!(
        (&file[text.end + 4..text.end + 8], int(text.end)),
        (b"BIN\0".as_slice(), file.len() - text.end - 8)
    );
    let json: Value = serde_json::from_slice(&file[text.clone()]).unwrap();
    let read = |accessor: &Value| -> Vec<f64> {
        let accessor = &json["accessors"][accessor.as_u64().unwrap() as usize];
        let view = &json["bufferViews"][accessor["bufferView"].as_u64().unwrap() as usize];
        let start = text.end + 8 + view["byteOffset"].as_u64().unwrap() as usize;
        let bytes = &file[start..start + view["byteLength"].as_u64().unwrap() as usize];
        bytes.as_chunks().0.iter().map(|b| f64::from(f32::from_le_bytes(*b))).collect()
    };
    let animation = &json["animations"][0];
    let channel = |path: &str| {
        let channels = animation["channels"].as_array().unwrap();
        let channel = channels.iter().find(|c| c["target"]["path"] == path)?;
        Some(&animation["samplers"][channel["sampler"].as_u64().unwrap() as usize])
    };
    let place = channel("translation").unwrap();
    let times = read(&place["input"]);
    let (places, turns) = (read(&place["output"]), read(&channel("rotation").unwrap()["output"]));
    let fixed = json["cameras"][0]["perspective"]["yfov"].as_f64().unwrap();
    let fovs = channel("pointer").map_or_else(|| vec![fixed; times.len()], |fov| read(&fov["output"]));
    let keys = times.iter().enumerate().map(|(i, time)| GltfKey {
        time: *time,
        translation: places[i * 3..i * 3 + 3].try_into().unwrap(),
        rotation: turns[i * 4..i * 4 + 4].try_into().unwrap(),
        yfov: fovs[i],
    });
    let keys = keys.collect();
    (json, keys)
}

/// The picture of a glTF camera: it looks along its own -z, x to the right and y up.
fn gltf_pixel(key: &GltfKey, size: (u32, u32), point: Vec3) -> Pixel {
    let to = [0, 1, 2].map(|i| point[i] - key.translation[i]);
    let [x, y, z, w] = key.rotation;
    // The columns of the rotation are the axes of the camera in the world.
    let axes = [
        [1.0 - 2.0 * (y * y + z * z), 2.0 * (x * y + z * w), 2.0 * (x * z - y * w)],
        [2.0 * (x * y - z * w), 1.0 - 2.0 * (x * x + z * z), 2.0 * (y * z + x * w)],
        [2.0 * (x * z + y * w), 2.0 * (y * z - x * w), 1.0 - 2.0 * (x * x + y * y)],
    ];
    let [x, y, z] = axes.map(|axis| (0..3).map(|i| axis[i] * to[i]).sum::<f64>());
    let zoom = f64::from(size.1) / 2.0 / (key.yfov / 2.0).tan();
    [f64::from(size.0) / 2.0 + zoom * x / -z, f64::from(size.1) / 2.0 - zoom * y / -z]
}

/// The largest distance in pixels from the picture of the game over all frames: After Effects, glTF.
fn largest_error(scene: &Scene) -> (f64, f64) {
    let settings = &scene.export_settings;
    let size = (settings.width, settings.height);
    let data = data(scene);
    let (script, origin) = read_script(&data.ae_jsx(100.0).unwrap());
    let (json, gltf) = read_glb(&data.blender_glb().unwrap());
    let gltf_origin: Vec3 = rows(&json["nodes"][0]["extras"]["origin"]).try_into().unwrap();
    assert_eq!(gltf_origin, origin);
    let states = states(scene);
    // Only the keyframes on a frame. Those around a cut are for the time between.
    let script: Vec<AeKey> = script.into_iter().filter(|key| key.at.fract() == 0.0).collect();
    // 30 for 29.97. Blender counts in frames.
    let fps = settings.fps.round();
    assert_eq!(json["nodes"][0]["extras"]["open_at_fps"], fps);
    let on_frame = |key: &&GltfKey| ((key.time * fps).round() - key.time * fps).abs() < 0.03;
    let gltf: Vec<&GltfKey> = gltf.iter().filter(on_frame).collect();
    assert_eq!((script.len(), gltf.len()), (states.len(), states.len()));
    let mut largest = (0.0_f64, 0.0_f64);
    for (i, state) in states.iter().enumerate() {
        let game = Game::new(state, size.0, size.1);
        assert_eq!(script[i].at, i as f64);
        assert!((gltf[i].time - i as f64 / fps).abs() <= 1e-4);
        for point in game.points() {
            let pixel = game.pixel(point);
            let near = [0, 1, 2].map(|axis| point[axis] - origin[axis]);
            largest.0 = largest.0.max(distance(pixel, ae_pixel(&script[i], size, in_ae(point, origin))));
            largest.1 = largest.1.max(distance(pixel, gltf_pixel(gltf[i], size, near)));
        }
    }
    largest
}

#[test]
fn points_land_where_the_game_shows_them() {
    for sample in samples() {
        let (ae, gltf) = largest_error(&sample.scene);
        println!("{}: After Effects {ae:.6}, glTF {gltf:.6} pixels", sample.name);
        assert!(ae < 0.01 && gltf < 1.0, "{}: {ae} {gltf}", sample.name);
    }
}

/// Any angle, and often exactly one where a calculation could get stuck.
fn angle(limit: f64) -> impl Strategy<Value = f64> {
    let quarters = (limit / 45.0) as i32;
    prop_oneof![-limit..=limit, (-quarters..=quarters).prop_map(|n| f64::from(n) * 45.0)]
}

proptest! {
    #![proptest_config(cases(300))]

    #[test]
    fn also_for_any_view(
        views in prop::collection::vec(
            (prop::array::uniform3(-2000.0..2000.0), angle(1080.0), angle(90.0), angle(360.0), 5.0..170.0),
            2..12,
        ),
    ) {
        let list = |pick: &dyn Fn(usize) -> f64| -> Vec<_> { (0..views.len()).map(|i| (i as f64, pick(i))).collect() };
        let spots: Vec<_> = views.iter().enumerate().map(|(i, v)| (i as f64, (v.0, v.1, v.2))).collect();
        let mut scene = scene(vec![
            camera(Interpolation::Linear, &spots),
            numbers(TrackSettings::Roll, Interpolation::Linear, &list(&|i| views[i].3)),
            numbers(TrackSettings::Fov, Interpolation::Linear, &list(&|i| views[i].4)),
        ]);
        // On the views themselves and once in between.
        scene.export_settings.fps = 2.0;
        let (ae, gltf) = largest_error(&scene);
        prop_assert!(ae < 0.01 && gltf < 1.0, "After Effects {}, glTF {}", ae, gltf);
    }
}

#[test]
fn between_frames_it_turns_the_short_way() {
    // Two whole turns, tilted, through every direction.
    let spots = [(0.0, ([0.0; 3], -350.0, 35.0)), (8.0, ([4.0, 0.0, 9.0], 370.0, -35.0))];
    let scene = scene(vec![
        camera(Interpolation::Linear, &spots),
        numbers(TrackSettings::Roll, Interpolation::Linear, &[(0.0, -170.0), (4.0, 0.0), (8.0, 170.0)]),
    ]);
    let data = data(&scene);
    let size = (1920, 1080);
    let (script, _) = read_script(&data.ae_jsx(100.0).unwrap());
    let (_, gltf) = read_glb(&data.blender_glb().unwrap());
    let half = |a: f64, b: f64| (a + b) / 2.0;
    for i in 0..script.len() - 1 {
        let game = Game::new(&look(&scene, half(script[i].at, script[i + 1].at) / 60.0), size.0, size.1);
        let (a, b) = (&script[i], &script[i + 1]);
        let ae = AeKey {
            at: 0.0,
            position: [0, 1, 2].map(|n| half(a.position[n], b.position[n])),
            // Each number the short way around the circle.
            orientation: [0, 1, 2].map(|n| {
                let (from, to) = (a.orientation[n], b.orientation[n]);
                assert!((0.0..360.0).contains(&from));
                from + ((to - from + 180.0).rem_euclid(360.0) - 180.0) / 2.0
            }),
            zoom: half(a.zoom, b.zoom),
        };
        let (a, b) = (&gltf[i], &gltf[i + 1]);
        let turned = [0, 1, 2, 3].map(|n| half(a.rotation[n], b.rotation[n]));
        let length = turned.iter().map(|n| n * n).sum::<f64>().sqrt();
        let blender = GltfKey {
            time: 0.0,
            translation: [0, 1, 2].map(|n| half(a.translation[n], b.translation[n])),
            rotation: turned.map(|n| n / length),
            yfov: a.yfov,
        };
        for point in game.points() {
            let pixel = game.pixel(point);
            let errors = (
                distance(pixel, ae_pixel(&ae, size, in_ae(point, [0.0; 3]))),
                distance(pixel, gltf_pixel(&blender, size, point)),
            );
            assert!(errors.0 < 2.0 && errors.1 < 2.0, "after frame {i}: {errors:?}");
        }
    }
}

#[test]
fn a_cut_stays_between_two_frames() {
    let spots =
        [(0.0, ([0.0; 3], 0.0, 0.0)), (0.5, ([100.0, 0.0, 0.0], 90.0, 0.0)), (1.0, ([0.0; 3], 0.0, 0.0))];
    let scene = scene(vec![camera(Interpolation::Hold, &spots)]);
    let data = data(&scene);
    let script = data.ae_jsx(100.0).unwrap();
    // Keyframe 30 is frame 29, the last one before the cut.
    assert!(script.contains("var CUTS = [30];"), "{script}");
    let (keys, _) = read_script(&script);
    let near: Vec<_> = keys[29..33].iter().map(|key| (key.at, key.position[0])).collect();
    assert_eq!(near, [(29.0, 0.0), (29.4375, 0.0), (29.5625, 10_000.0), (30.0, 10_000.0)]);
    let (_, keys) = read_glb(&data.blender_glb().unwrap());
    assert_eq!(keys.len(), 62);
    assert!(keys.windows(2).all(|pair| pair[0].time < pair[1].time));
}

#[test]
fn the_glb_says_what_the_video_is_like() {
    let sample = &samples()[0];
    let data = CameraData::new(&sample.scene, WORLD, &sample.markers, FOV).unwrap();
    let (json, _) = read_glb(&data.blender_glb().unwrap());
    let extras = &json["nodes"][0]["extras"];
    assert_eq!((&extras["fps"], &extras["frame_count"]), (&60.0.into(), &480.into()));
    assert_eq!(extras["markers"], {
        let mut markers = read_json(&data)["markers"].clone();
        markers
            .as_array_mut()
            .unwrap()
            .iter_mut()
            .filter(|m| m["label"].is_null())
            .for_each(|m| m["label"] = "".into());
        markers
    });
    assert_eq!(json["extensionsUsed"], serde_json::json!(["KHR_animation_pointer"]));
    assert_eq!(json["cameras"][0]["perspective"]["aspectRatio"], 1920.0 / 1080.0);
    // Programs that do not know the extension must still open the file, and a still lens does not need it.
    assert!(json.get("extensionsRequired").is_none());
    let (json, _) = read_glb(&common::data(&samples()[1].scene).blender_glb().unwrap());
    assert!(json.get("extensionsUsed").is_none());
}

#[test]
fn a_scale_that_is_not_above_zero_is_refused() {
    let mut scene = scene(Vec::new());
    (scene.in_point, scene.out_point) = (Some(0.0), Some(1.0));
    for scale in [0.0, -1.0, f64::NAN, f64::INFINITY] {
        assert_eq!(data(&scene).ae_jsx(scale).unwrap_err().code(), ErrorCode::InvalidArgument);
    }
}

#[test]
fn the_longest_video_keeps_its_keyframes_apart() {
    let list: Vec<_> =
        (0..=10).map(|i| (f64::from(i) * 1666.0, ([f64::from(i % 2) * 9.0, 0.0, 0.0], 0.0, 0.0))).collect();
    let scene = scene(vec![camera(Interpolation::Hold, &list)]);
    let (_, keys) = read_glb(&data(&scene).blender_glb().unwrap());
    assert_eq!(keys.len(), 999_600 + 2 * 9);
    assert!(keys.windows(2).all(|pair| pair[0].time < pair[1].time));
}

/// Writes the files of every sample and what the game shows.
fn write_samples(folder: &Path) -> Vec<PathBuf> {
    let samples = samples().into_iter().map(|sample| {
        let data = CameraData::new(&sample.scene, WORLD, &sample.markers, FOV).unwrap();
        let path = folder.join(sample.name);
        std::fs::create_dir_all(&path).unwrap();
        for (format, name) in CameraExportFormat::ALL.iter().zip(["camera.json", "camera.jsx", "camera.glb"])
        {
            let start = Instant::now();
            let file = data.file(*format, 100.0).unwrap();
            println!("{} {name}: {} bytes in {:?}", sample.name, file.len(), start.elapsed());
            std::fs::write(path.join(name), file).unwrap();
        }
        std::fs::write(path.join("expected.json"), expected(&sample.scene).to_string()).unwrap();
        path
    });
    samples.collect()
}

/// Runs one of the checks beside this file on every sample.
fn run(program: &Path, before: &[&str], script: &str, between: &[&str]) {
    let folder = tempfile::tempdir().unwrap();
    let samples = write_samples(folder.path());
    let script = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests").join(script);
    let answer = Command::new(program).args(before).arg(script).args(between).args(samples).output().unwrap();
    let text =
        String::from_utf8_lossy(&answer.stdout).into_owned() + &String::from_utf8_lossy(&answer.stderr);
    println!("{text}");
    assert!(answer.status.success() && text.contains("everything is right"), "{text}");
}

fn starts(program: &Path) -> bool {
    Command::new(program).arg("--version").output().is_ok_and(|answer| answer.status.success())
}

#[test]
fn the_script_runs_in_a_stand_in_for_after_effects() {
    if !starts(Path::new("node")) {
        println!("SKIPPED: no Node.js on this computer, the script for After Effects was not run");
        return;
    }
    run(Path::new("node"), &[], "after_effects.js", &[]);
}

#[test]
fn blender_opens_the_file() {
    let usual = "/Applications/Blender.app/Contents/MacOS/Blender".into();
    let blender: PathBuf = std::env::var_os("TESERACT_BLENDER").map_or(usual, Into::into);
    if !starts(&blender) {
        println!("SKIPPED: no Blender on this computer, the file for it was not opened");
        return;
    }
    run(
        &blender,
        &["--background", "--factory-startup", "--python-exit-code", "1", "--python"],
        "blender.py",
        &["--"],
    );
}

#[test]
fn files_for_a_check_on_another_computer() {
    if let Some(folder) = std::env::var_os("TESERACT_CAMERA_FILES") {
        write_samples(Path::new(&folder));
    }
}
