//! How the world looks: fog, colors, weather and light, from the same curves as the camera.

use teseract_core::{
    Falls, Fog, KeyframeValue, Look, Rgb, Scene, SkyWeather, Track, TrackKind, TrackSettings,
};

use crate::clock::number;
use crate::curve::{Curve, Shape};

/// There is always at least this much between where fog begins and where it ends, in blocks.
const THINNEST: f64 = 0.1;

/// The upper one of the tracks of each kind that are on and have a keyframe.
pub(crate) struct LookCurves {
    fog: Option<[Curve; 2]>,
    fog_color: Option<[Curve; 3]>,
    sky_color: Option<[Curve; 3]>,
    weather: Option<([Curve; 2], Falls)>,
    night_vision: Option<Curve>,
}

/// The curve of one named number of a value.
macro_rules! part {
    ($track:ident, $kind:ident, $name:ident) => {
        Curve::new($track, Shape::Plain, |v| match v {
            KeyframeValue::$kind { $name, .. } => Some(*$name),
            _ => None,
        })?
    };
}

impl LookCurves {
    pub(crate) fn new(scene: &Scene) -> Self {
        let on = |kind: TrackKind| scene.tracks.iter().filter(move |t| t.enabled && t.kind() == kind);
        let color = |track: &Track| {
            Some([part!(track, Color, red), part!(track, Color, green), part!(track, Color, blue)])
        };
        Self {
            fog: on(TrackKind::Fog)
                .find_map(|track| Some([part!(track, Fog, start), part!(track, Fog, end)])),
            fog_color: on(TrackKind::FogColor).find_map(color),
            sky_color: on(TrackKind::SkyColor).find_map(color),
            weather: on(TrackKind::Weather).find_map(|track| {
                let TrackSettings::Weather { falls } = track.settings else { return None };
                Some(([part!(track, Weather, rain), part!(track, Weather, thunder)], falls))
            }),
            night_vision: on(TrackKind::NightVision)
                .find_map(|track| Curve::new(track, Shape::Plain, number)),
        }
    }

    /// Curves can swing past what a keyframe may hold. What is seen never does.
    pub(crate) fn at(&self, t: f64) -> Look {
        let color = |curves: &[Curve; 3]| {
            let [red, green, blue] =
                curves.each_ref().map(|curve| within(TrackKind::SkyColor, curve.value(t)));
            Rgb { red, green, blue }
        };
        Look {
            fog: self.fog.as_ref().map(|curves| {
                let [start, end] = curves.each_ref().map(|curve| within(TrackKind::Fog, curve.value(t)));
                let (start, end) = apart(start, end);
                Fog { start, end }
            }),
            fog_color: self.fog_color.as_ref().map(color),
            sky_color: self.sky_color.as_ref().map(color),
            weather: self.weather.as_ref().map(|(curves, falls)| {
                let [rain, thunder] =
                    curves.each_ref().map(|curve| within(TrackKind::Weather, curve.value(t)));
                SkyWeather { rain, thunder, falls: *falls }
            }),
            night_vision: self
                .night_vision
                .as_ref()
                .map(|curve| within(TrackKind::NightVision, curve.value(t))),
        }
    }
}

/// The nearest number that a keyframe of this kind may hold.
pub(crate) fn within(kind: TrackKind, n: f64) -> f64 {
    kind.limits().map_or(n, |(least, most)| n.max(least).min(most))
}

/// Fog that ends behind the place where it begins. Both are within their limits already.
pub(crate) fn apart(start: f64, end: f64) -> (f64, f64) {
    let farthest = TrackKind::Fog.limits().map_or(f64::INFINITY, |(_, most)| most);
    let start = start.min(farthest - THINNEST);
    (start, end.max(start + THINNEST))
}
