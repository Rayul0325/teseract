use serde::{Deserialize, Serialize};

use crate::names::named_enum;

named_enum! {
    /// What falls from the sky while a `weather` track rains.
    #[derive(Default)]
    pub enum Falls {
        /// Rain, snow or nothing, as the biome has it.
        #[default]
        ByBiome = "by_biome",
        /// Rain everywhere, also in a desert.
        Rain = "rain",
        /// Snow everywhere.
        Snow = "snow",
    }
}

/// How far one can see. In blocks from the camera.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Fog {
    /// Up to here there is no fog.
    pub start: f64,
    /// From here on there is nothing but fog.
    pub end: f64,
}

/// A color as three numbers from 0 to 255. Not rounded, so that a color that changes slowly has no steps.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[allow(missing_docs)]
pub struct Rgb {
    pub red: f64,
    pub green: f64,
    pub blue: f64,
}

/// The weather in the picture, in place of the recorded one.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct SkyWeather {
    /// From 0 to 1.
    pub rain: f64,
    /// From 0 to 1. The game shows it only as far as it rains: `thunder` times `rain`.
    pub thunder: f64,
    /// What falls.
    pub falls: Falls,
}

/// How the world looks at one moment of a scene, besides where the camera is. `None`: as the game draws it.
#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Look {
    /// The `fog` track.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fog: Option<Fog>,
    /// The `fog_color` track. Without it the fog takes `sky_color`, if there is one.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fog_color: Option<Rgb>,
    /// The `sky_color` track: one color in place of the sky with sun, moon, stars and clouds.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sky_color: Option<Rgb>,
    /// The `weather` track.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub weather: Option<SkyWeather>,
    /// The `night_vision` track, from 0 to 1.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub night_vision: Option<f64>,
}

impl Look {
    /// Whether everything looks as the game draws it.
    pub fn is_plain(&self) -> bool {
        *self == Self::default()
    }
}
