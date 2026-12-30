//! The JSON: the shape of the spec with the numbers of the calculation, and which moments are in it.
#![allow(clippy::unwrap_used)]

mod common;

use common::*;
use proptest::prelude::*;
use serde_json::Value;
use teseract_camera_export::{CameraData, extension};
use teseract_core::*;
use teseract_timeline::Frames;

fn number(value: &Value) -> f64 {
    value.as_f64().unwrap()
}

/// Every frame must hold exactly what `camera_at` says.
fn same_as_calculation(scene: &Scene) {
    let file = read_json(&data(scene));
    let frames = Frames::new(scene, scene.export_settings.fps).unwrap();
    assert_eq!(file["frame_count"], frames.count);
    assert_eq!(number(&file["scene_start"]).to_bits(), frames.start.to_bits());
    let lines = file["frames"].as_array().unwrap();
    assert_eq!(lines.len() as u64, frames.count);
    for (i, (line, t)) in lines.iter().zip(frames.times()).enumerate() {
        let now = look(scene, t);
        assert_eq!(line["frame"], i);
        assert_eq!(number(&line["time"]).to_bits(), (i as f64 / frames.fps).to_bits());
        let pos = [0, 1, 2].map(|axis: usize| number(&line["pos"][axis]).to_bits());
        assert_eq!(pos, now.pos.map(f64::to_bits), "frame {i}");
        for (name, value) in [
            ("world_tick", now.world_tick),
            ("yaw", now.yaw),
            ("pitch", now.pitch),
            ("roll", now.roll),
            ("fov", now.fov),
        ] {
            assert_eq!(number(&line[name]).to_bits(), value.to_bits(), "{name} of frame {i}");
        }
    }
}

#[test]
fn the_numbers_are_those_of_the_calculation() {
    samples().iter().for_each(|sample| same_as_calculation(&sample.scene));
}

proptest! {
    #![proptest_config(cases(200))]

    #[test]
    fn also_for_any_scene(
        spots in prop::collection::vec((prop::array::uniform3(-3e7..3e7), -4000.0..4000.0, -90.0..90.0), 2..6),
        step in 0.01..2.0,
        fps in prop_oneof![Just(60.0), Just(29.97), 1.0..120.0],
        start in 0.0..50.0,
    ) {
        let list: Vec<_> = spots.iter().enumerate().map(|(i, spot)| (start + i as f64 * step, *spot)).collect();
        let mut scene = scene(vec![camera(Interpolation::Smooth, &list)]);
        scene.export_settings.fps = fps;
        prop_assume!(Frames::new(&scene, fps).is_ok());
        same_as_calculation(&scene);
    }
}

/// From section 13 of the spec.
const EXAMPLE: &str = r#"{
  "format": "teseract.camera.v1",
  "scene_id": "…", "recording_id": "…",
  "fps": 60, "frame_count": 300, "width": 1920, "height": 1080,
  "units": { "length": "block", "angle": "degree" },
  "coordinate_system": "minecraft",
  "fov_axis": "vertical",
  "scene_start": 0.0,
  "frames": [
    { "frame": 0, "time": 0.0, "world_tick": 0.0,
      "pos": [0.0, 64.0, 0.0], "yaw": 0.0, "pitch": 0.0, "roll": 0.0, "fov": 70.0 }
  ],
  "markers": [ { "time": 1.5, "label": "점프" } ]
}"#;

#[test]
fn it_looks_like_the_example_of_the_spec() {
    let spot = ([0.0, 64.0, 0.0], 0.0, 0.0);
    let scene = scene(vec![camera(Interpolation::Linear, &[(0.0, spot), (5.0, spot)])]);
    let data = CameraData::new(&scene, WORLD, &[marker(30, Some("점프"))], FOV).unwrap();
    let text = String::from_utf8(data.json().unwrap()).unwrap();
    // Keep only the first frame, as the example does.
    let first = text.find("},\n    {\"frame\":1,").unwrap();
    let end = text.find("\n  ],\n  \"markers\"").unwrap();
    let text = format!("{}}}{}", &text[..first], &text[end..]);
    let ours = text.replace(&scene.id.to_string(), "…").replace(&scene.recording_id.to_string(), "…");
    let plain = |text: &str| text.split_whitespace().collect::<String>();
    assert_eq!(plain(&ours), plain(EXAMPLE));
}

fn markers(scene: &Scene, markers: &[Marker]) -> Vec<(f64, Option<String>)> {
    let file = read_json(&CameraData::new(scene, WORLD, markers, FOV).unwrap());
    let list = file["markers"].as_array().unwrap();
    list.iter().map(|m| (number(&m["time"]), m["label"].as_str().map(str::to_owned))).collect()
}

#[test]
fn markers_are_on_the_time_of_the_video() {
    let mut scene =
        scene(vec![numbers(TrackSettings::Timelapse, Interpolation::Linear, &[(4.0, 20.0), (6.0, 60.0)])]);
    (scene.in_point, scene.out_point) = (Some(0.5), Some(7.0));
    let named = |label: &str| Some(label.to_owned());
    let list = [
        marker(40, Some("twice")),
        // Before the video begins, and from the timelapse on at its first moment.
        marker(5, Some("before")),
        marker(10, Some("start")),
        marker(20, None),
        marker(70, Some("three times")),
        // The very end is not shown any more.
        marker(80, Some("end")),
        marker(900, Some("never")),
    ];
    assert_eq!(
        markers(&scene, &list),
        [
            (0.0, named("start")),
            (0.5, None),
            (1.5, named("twice")),
            (3.0, named("three times")),
            (3.5, None),
            (4.5, named("twice")),
            (6.0, named("three times")),
        ]
    );
    let file = read_json(&CameraData::new(&scene, WORLD, &list, FOV).unwrap());
    assert_eq!(number(&file["scene_start"]), 0.5);
    assert!(file["markers"][1].as_object().unwrap().contains_key("label"));
}

#[test]
fn a_scene_with_nothing_to_show_is_refused() {
    let refused = |scene: &Scene| CameraData::new(scene, WORLD, &[], FOV).unwrap_err().code();
    let mut one = scene(Vec::new());
    assert_eq!(refused(&one), ErrorCode::InvalidArgument);
    // So long that it would fill the memory.
    (one.in_point, one.out_point) = (Some(0.0), Some(1e9));
    assert_eq!(refused(&one), ErrorCode::InvalidArgument);
    one.out_point = Some(1.0);
    assert_eq!(data(&one).frame_count(), 60);
    one.export_settings.width = 3;
    assert_eq!(refused(&one), ErrorCode::InvalidArgument);
    one.export_settings.width = 4;
    assert_eq!(CameraData::new(&one, WORLD, &[], f64::NAN).unwrap_err().code(), ErrorCode::Internal);
}

#[test]
fn every_kind_of_file() {
    let sample = &samples()[0];
    let data = data(&sample.scene);
    for format in CameraExportFormat::ALL {
        let file = data.file(*format, 100.0).unwrap();
        let (start, ending) = match format {
            CameraExportFormat::Json => ("{\n", "json"),
            CameraExportFormat::AeJsx => ("// Made by Teseract", "jsx"),
            CameraExportFormat::BlenderGlb => ("glTF", "glb"),
        };
        assert!(file.starts_with(start.as_bytes()), "{format}");
        assert_eq!(extension(*format), ending);
    }
}
