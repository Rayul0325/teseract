use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::{Map, Value, json};
use uuid::Uuid;

use crate::names::named_enum;
use crate::{Color, Error, Falls, KeyframeId, Text, TrackId, Vec3, Words};

/// No fog ends farther away than this, in blocks.
const FARTHEST_FOG: f64 = 4096.0;

named_enum! {
    /// What a track controls.
    pub enum TrackKind {
        /// Place and direction of the camera.
        Camera = "camera",
        /// Vertical field of view, in degrees.
        Fov = "fov",
        /// Tilt, in degrees.
        Roll = "roll",
        /// How fast the world runs. 0 stops it.
        Speed = "speed",
        /// Time of day, in ticks.
        TimeOfDay = "time_of_day",
        /// Runs evenly from one recording tick to another.
        Timelapse = "timelapse",
        /// The camera follows an entity.
        TrackEntity = "track_entity",
        /// The camera circles around a point or an entity.
        Orbit = "orbit",
        /// The camera shakes.
        CameraShake = "camera_shake",
        /// How far one can see.
        Fog = "fog",
        /// The color of the fog.
        FogColor = "fog_color",
        /// One color in place of the sky.
        SkyColor = "sky_color",
        /// Rain and thunder in place of the recorded weather.
        Weather = "weather",
        /// How well one sees in the dark.
        NightVision = "night_vision",
    }
}

impl TrackKind {
    /// True if the track works only from its first to its last keyframe.
    /// The others always work: before the first keyframe they hold its value, after the last one too.
    pub const fn is_range(self) -> bool {
        matches!(self, Self::Timelapse | Self::TrackEntity | Self::Orbit | Self::CameraShake)
    }

    /// True if the keyframes are places, so that there is a way from one to the next with a length, and a speed along it.
    pub const fn has_path(self) -> bool {
        matches!(self, Self::Camera | Self::TrackEntity)
    }

    /// True if the track only changes how the world looks. One keyframe of it is a setting for the whole scene, so
    /// its keyframes do not say where the video begins and ends.
    pub const fn is_look(self) -> bool {
        matches!(self, Self::Fog | Self::FogColor | Self::SkyColor | Self::Weather | Self::NightVision)
    }

    /// The least and the largest number that a keyframe of this kind may hold, if there are such.
    pub const fn limits(self) -> Option<(f64, f64)> {
        match self {
            Self::Speed => Some((0.0, f64::INFINITY)),
            Self::Fog => Some((0.0, FARTHEST_FOG)),
            Self::FogColor | Self::SkyColor => Some((0.0, 255.0)),
            Self::Weather | Self::NightVision => Some((0.0, 1.0)),
            _ => None,
        }
    }
}

named_enum! {
    /// How a value moves from one keyframe to the next.
    #[derive(Default)]
    pub enum Interpolation {
        /// Smooth by itself, following the keyframes around it.
        #[default]
        Smooth = "smooth",
        /// Straight.
        Linear = "linear",
        /// A curve shaped by `tangent_in` and `tangent_out`.
        Hermite = "hermite",
        /// Stays until the next keyframe.
        Hold = "hold",
    }
}

named_enum! {
    /// The point of an entity that `track_entity` follows.
    pub enum Anchor {
        /// The height of the eyes.
        Head = "head",
        /// Half its height.
        Body = "body",
        /// The feet.
        Root = "root",
    }
}

/// The value of a keyframe, or a tangent of the same shape (change per second).
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(untagged, deny_unknown_fields)]
#[allow(missing_docs)]
pub enum KeyframeValue {
    /// `fov`, `roll`, `speed`, `time_of_day`, `timelapse` and `night_vision`.
    Number(f64),
    /// `camera`
    Camera { pos: Vec3, yaw: f64, pitch: f64 },
    /// `track_entity`. The three angles say how far the camera is turned away from where it would look without them.
    TrackEntity {
        offset: Vec3,
        #[serde(default, skip_serializing_if = "is_zero")]
        yaw: f64,
        #[serde(default, skip_serializing_if = "is_zero")]
        pitch: f64,
        #[serde(default, skip_serializing_if = "is_zero")]
        roll: f64,
    },
    /// `orbit`
    Orbit { radius: f64, height: f64, degrees_per_second: f64 },
    /// `camera_shake`
    CameraShake { intensity: f64, frequency: f64 },
    /// `fog`, in blocks.
    Fog { start: f64, end: f64 },
    /// `fog_color` and `sky_color`, from 0 to 255.
    Color { red: f64, green: f64, blue: f64 },
    /// `weather`, from 0 to 1.
    Weather { rain: f64, thunder: f64 },
}

#[allow(clippy::trivially_copy_pass_by_ref)] // serde asks like this
fn is_zero(number: &f64) -> bool {
    *number == 0.0
}

impl KeyframeValue {
    /// Whether a keyframe on a track of this kind may have this value: the right shape, and within its limits.
    pub fn fits(&self, kind: TrackKind) -> bool {
        let Some((least, most)) = kind.limits() else { return self.fits_tangent(kind) };
        let within = |n: f64| least <= n && n <= most;
        self.fits_tangent(kind)
            && match *self {
                Self::Number(n) => within(n),
                Self::Fog { start, end } => within(start) && within(end) && start < end,
                Self::Color { red, green, blue } => within(red) && within(green) && within(blue),
                Self::Weather { rain, thunder } => within(rain) && within(thunder),
                _ => true,
            }
    }

    /// Fails with `invalid_argument` if a value of the right shape is outside of what [`Self::fits`] allows.
    pub fn check_limits(&self, kind: TrackKind) -> Result<(), Error> {
        if self.fits(kind) {
            return Ok(());
        }
        let (problem, fix, plain) = match kind {
            TrackKind::Fog => (
                Text::new(
                    "안개가 시작하는 곳과 끝나는 곳이 맞지 않아요.",
                    "The start and the end of the fog do not fit.",
                ),
                Text::new(
                    "start는 0 이상, end는 start보다 크고 4096 이하인 블록 수로 넣어 주세요.",
                    "Use blocks: start at least 0, end larger than start and at most 4096.",
                ),
                Text::new(
                    "0에서 4096블록 사이로, 끝을 시작보다 멀게 해 주세요.",
                    "Use 0 to 4096 blocks, with the end farther away than the start.",
                ),
            ),
            TrackKind::FogColor | TrackKind::SkyColor => {
                let problem = Text::new("색의 수가 맞지 않아요.", "The numbers of the color do not fit.");
                let fix = Text::new(
                    "red, green, blue에 저마다 0에서 255 사이의 수를 넣어 주세요.",
                    "Set red, green and blue to numbers from 0 to 255.",
                );
                let plain = Text::new(
                    "빨강, 초록, 파랑에 저마다 0에서 255 사이의 수를 넣어 주세요.",
                    "Use numbers from 0 to 255 for red, green and blue.",
                );
                (problem, fix, plain)
            }
            TrackKind::Weather => (
                Text::new(
                    "비나 천둥의 세기가 맞지 않아요.",
                    "The strength of the rain or thunder does not fit.",
                ),
                Text::new(
                    "rain과 thunder에 0(없음)에서 1(가장 셈) 사이의 수를 넣어 주세요.",
                    "Set rain and thunder to numbers from 0 (none) to 1 (strongest).",
                ),
                Text::new(
                    "0(없음)에서 1(가장 셈) 사이의 수를 넣어 주세요.",
                    "Use numbers from 0 (none) to 1 (strongest).",
                ),
            ),
            TrackKind::NightVision => {
                let fix = Text::new(
                    "0(그대로)에서 1(가장 밝게) 사이의 수를 넣어 주세요.",
                    "Use a number from 0 (as dark as it is) to 1 (brightest).",
                );
                let problem = Text::new(
                    "야간 투시의 세기가 맞지 않아요.",
                    "This strength of night vision does not fit.",
                );
                (problem, fix.clone(), fix)
            }
            _ => {
                let problem = Text::new("speed는 0보다 작을 수 없어요.", "speed cannot be below 0.");
                let fix = Text::new(
                    "0이면 멈추고 1이면 원래 속도예요. 0 이상의 수를 넣어 주세요.",
                    "0 stops the world and 1 is normal speed. Use 0 or more.",
                );
                return Err(Error::invalid(problem, fix).for_people(
                    Text::new("속도는 0보다 작을 수 없어요.", "The speed cannot be below 0."),
                    Text::new(
                        "0이면 멈추고 1이면 원래 속도예요.",
                        "0 stops the world and 1 is normal speed.",
                    ),
                ));
            }
        };
        Err(Error::invalid(problem.clone(), fix).for_people(problem, plain))
    }

    /// Whether this can be a tangent on a track of this kind. Only the shape counts: any slope may be negative.
    pub const fn fits_tangent(&self, kind: TrackKind) -> bool {
        use TrackKind as K;
        match self {
            Self::Number(_) => {
                matches!(kind, K::Fov | K::Roll | K::Speed | K::TimeOfDay | K::Timelapse | K::NightVision)
            }
            Self::Camera { .. } => matches!(kind, K::Camera),
            Self::TrackEntity { .. } => matches!(kind, K::TrackEntity),
            Self::Orbit { .. } => matches!(kind, K::Orbit),
            Self::CameraShake { .. } => matches!(kind, K::CameraShake),
            Self::Fog { .. } => matches!(kind, K::Fog),
            Self::Color { .. } => matches!(kind, K::FogColor | K::SkyColor),
            Self::Weather { .. } => matches!(kind, K::Weather),
        }
    }
}

/// How a keyframe is passed: how far its handles reach, and how fast the camera is there. All four are parts of the
/// stretch they lie in, so that they stay right when keyframes move. `docs/camera-math.md` has the formulas.
#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
pub struct Ease {
    /// How far the handle on arrival reaches back, as a part of the time since the keyframe before. A third if left out.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reach_in: Option<f64>,
    /// How far the handle on departure reaches, as a part of the time until the next keyframe. A third if left out.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reach_out: Option<f64>,
    /// Speed along the path on arrival. 1 is the average speed since the keyframe before. As fast as
    /// it leaves if left out.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub pace_in: Option<f64>,
    /// Speed along the path on departure. 1 is the average speed until the next keyframe. As fast as
    /// it arrives if left out.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub pace_out: Option<f64>,
}

impl Ease {
    /// No handle reaches farther. Beyond 4/3 there is no other handle with which time would still run forward; the rest is for
    /// roundings.
    pub const FARTHEST_REACH: f64 = 1.334;
    /// No pace is higher.
    pub const HIGHEST_PACE: f64 = 1000.0;

    /// What is set here, and for the rest what `other` has.
    pub fn or(self, other: Self) -> Self {
        Self {
            reach_in: self.reach_in.or(other.reach_in),
            reach_out: self.reach_out.or(other.reach_out),
            pace_in: self.pace_in.or(other.pace_in),
            pace_out: self.pace_out.or(other.pace_out),
        }
    }

    /// Fails with `invalid_argument` if a number is out of bounds, or if a track of this kind has no use for it.
    pub fn check(&self, kind: TrackKind) -> Result<(), Error> {
        let reaches = |n: f64| 0.0 < n && n <= Self::FARTHEST_REACH;
        if ![self.reach_in, self.reach_out].into_iter().flatten().all(reaches) {
            return Err(Error::invalid(
                Text::new(
                    "핸들의 길이가 맞지 않아요(reach_in, reach_out).",
                    "The length of a handle does not fit (reach_in, reach_out).",
                ),
                Text::new(
                    "0보다 크고 1 이하인 수를 넣어 주세요. 구간의 얼마만큼인지예요. 기본은 3분의 1이에요.",
                    "Use a number above 0 and up to 1: a part of the stretch. The default is a third.",
                ),
            ));
        }
        let paces = [self.pace_in, self.pace_out];
        if paces.iter().any(Option::is_some) && !kind.has_path() {
            return Err(Error::invalid(
                Text::new(
                    format!("{kind} 트랙에는 길이 없어서 pace_in과 pace_out을 쓸 수 없어요."),
                    format!("A {kind} track has no path, so it cannot have pace_in and pace_out."),
                ),
                Text::new(
                    "interpolation을 hermite로 하고 tangent_in과 tangent_out을 써 주세요. 0이면 천천히 출발하거나 멈춰요.",
                    "Set interpolation to hermite and use tangent_in and tangent_out. 0 starts or stops gently.",
                ),
            ));
        }
        if !paces.into_iter().flatten().all(|n| (0.0..=Self::HIGHEST_PACE).contains(&n)) {
            return Err(Error::invalid(
                Text::new(
                    "속도가 맞지 않아요(pace_in, pace_out).",
                    "The speed at a keyframe does not fit (pace_in, pace_out).",
                ),
                Text::new(
                    "0 이상 1000 이하인 수를 넣어 주세요. 0이면 멈춘 데서 출발하고, 1이면 그 구간의 평균 속도예요.",
                    "Use a number from 0 to 1000. 0 is a standstill, 1 the average speed of the stretch.",
                ),
            ));
        }
        Ok(())
    }
}

/// One value at one moment of a track.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Keyframe {
    /// Its id.
    pub id: KeyframeId,
    /// Seconds of the finished video.
    pub t: f64,
    /// Must fit the kind of the track.
    pub value: KeyframeValue,
    /// The way to the next keyframe.
    #[serde(default)]
    pub interpolation: Interpolation,
    /// Slope on arrival. Chosen by itself when left out.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tangent_in: Option<KeyframeValue>,
    /// Slope on departure. Chosen by itself when left out.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tangent_out: Option<KeyframeValue>,
    /// How long the handles are, and how fast the camera is here.
    #[serde(flatten)]
    pub ease: Ease,
}

named_enum! {
    /// A ready-made way to begin and end a move.
    pub enum EaseShape {
        /// Begins gently.
        GentleStart = "gentle_start",
        /// Ends gently.
        GentleStop = "gentle_stop",
        /// Begins and ends gently.
        Gentle = "gentle",
        /// The same speed from one keyframe to the next.
        Even = "even",
        /// Stays, and is there all at once.
        Sudden = "sudden",
        /// Takes back what was chosen: smooth by itself.
        Auto = "auto",
    }
}

/// What an `orbit` track circles around.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum OrbitCenter {
    /// A fixed place: `center`.
    Point(Vec3),
    /// An entity: `target_uuid`.
    Entity(Uuid),
}

/// The kind of a track together with the settings of that kind.
#[derive(Debug, Clone, Copy, PartialEq)]
#[allow(missing_docs)]
pub enum TrackSettings {
    Camera,
    Fov,
    Roll,
    Speed,
    TimeOfDay,
    Timelapse,
    TrackEntity { target_uuid: Uuid, anchor: Anchor, follow_rotation: bool, follow_pitch: bool },
    Orbit { around: OrbitCenter, start_angle: f64 },
    CameraShake { seed: u32 },
    Fog,
    FogColor,
    SkyColor,
    Weather { falls: Falls },
    NightVision,
}

/// The settings given for one track. Tells in plain words which one is wrong and what it may be.
struct Given(Map<String, Value>);

impl Given {
    /// Fails if `settings` is not an object or has a name that is not in `names`.
    fn new(kind: TrackKind, settings: Value, names: &[&str]) -> Result<Self, Error> {
        let list = names.join(", ");
        let fix = || match names {
            [] => Text::new("settings를 빼고 다시 해 주세요.", "Leave out settings and try again."),
            _ => Text::new(
                format!("{kind} 트랙에서 쓸 수 있는 설정은 이것뿐이에요: {list}."),
                format!("A {kind} track has only these settings: {list}."),
            ),
        };
        let given = match settings {
            Value::Null => Map::new(),
            Value::Object(given) => given,
            _ => {
                return Err(Error::invalid(
                    Text::new(
                        format!("{kind} 트랙의 settings가 이름과 값의 짝으로 되어 있지 않아요."),
                        format!("The settings of the {kind} track are not pairs of a name and a value."),
                    ),
                    fix(),
                ));
            }
        };
        match given.keys().find(|name| !names.contains(&name.as_str())) {
            Some(name) => Err(Error::invalid(
                Text::new(
                    format!("{kind} 트랙에는 이런 설정이 없어요: {name}."),
                    format!("A {kind} track has no setting called {name}."),
                ),
                fix(),
            )),
            None => Ok(Self(given)),
        }
    }

    /// Reads one setting that can be left out. `fix` says what it may be.
    fn take<T: DeserializeOwned>(&mut self, name: &str, fix: Words) -> Result<Option<T>, Error> {
        match self.0.remove(name) {
            None | Some(Value::Null) => Ok(None),
            Some(value) => serde_json::from_value(value).map(Some).map_err(|_| {
                Error::invalid(
                    Text::new(
                        format!("{name} 설정의 값이 맞지 않아요."),
                        format!("The value of {name} does not fit."),
                    ),
                    fix.into(),
                )
            }),
        }
    }

    /// Reads one setting that must be there.
    fn need<T: DeserializeOwned>(&mut self, name: &str, fix: Words) -> Result<T, Error> {
        self.take(name, fix)?.ok_or_else(|| {
            Error::invalid(
                Text::new(format!("{name} 설정이 빠졌어요."), format!("The setting {name} is missing.")),
                fix.into(),
            )
        })
    }
}

impl TrackSettings {
    /// Reads the `settings` object of a track, filling in the defaults.
    /// Fails with `invalid_argument` if something is missing, unknown or of the wrong type.
    pub fn new(kind: TrackKind, settings: Value) -> Result<Self, Error> {
        const TARGET: Words = Words {
            ko: "target_uuid에는 따라갈 생물이나 플레이어의 uuid를 넣어 주세요. summary_entities_in_range에서 볼 수 있어요.",
            en: "Set target_uuid to the uuid of the entity or player to follow. summary_entities_in_range shows them.",
        };
        const ANCHOR: Words = Words {
            ko: "anchor에는 이 가운데 하나를 넣어 주세요: head, body, root.",
            en: "Set anchor to one of these: head, body, root.",
        };
        const FOLLOW: Words = Words {
            ko: "follow_rotation에는 true(켜기)나 false(끄기)를 넣어 주세요.",
            en: "Set follow_rotation to true (on) or false (off).",
        };
        const NOD: Words = Words {
            ko: "follow_pitch에는 true(켜기)나 false(끄기)를 넣어 주세요.",
            en: "Set follow_pitch to true (on) or false (off).",
        };
        const FALLS: Words = Words {
            ko: "falls에는 이 가운데 하나를 넣어 주세요: by_biome, rain, snow.",
            en: "Set falls to one of these: by_biome, rain, snow.",
        };
        const CENTER: Words = Words {
            ko: "center에 자리 [x, y, z]를 넣거나, target_uuid에 대상을 넣어 주세요. 둘 중 하나만 넣어요.",
            en: "Set center to a place [x, y, z], or target_uuid to an entity. Use only one of the two.",
        };
        const START: Words = Words {
            ko: "start_angle에는 90처럼 각도를 숫자로 넣어 주세요.",
            en: "Set start_angle to an angle in degrees, like 90.",
        };
        const SEED: Words = Words {
            ko: "seed에는 0부터 4294967295까지의 정수를 넣어 주세요. 번호가 같으면 똑같이 흔들려요.",
            en: "Set seed to a whole number from 0 to 4294967295. The same number shakes the same way.",
        };
        let given = |names: &[&str]| Given::new(kind, settings, names);
        let plain = match kind {
            TrackKind::Camera => Self::Camera,
            TrackKind::Fov => Self::Fov,
            TrackKind::Roll => Self::Roll,
            TrackKind::Speed => Self::Speed,
            TrackKind::TimeOfDay => Self::TimeOfDay,
            TrackKind::Timelapse => Self::Timelapse,
            TrackKind::Fog => Self::Fog,
            TrackKind::FogColor => Self::FogColor,
            TrackKind::SkyColor => Self::SkyColor,
            TrackKind::NightVision => Self::NightVision,
            TrackKind::Weather => {
                return Ok(Self::Weather {
                    falls: given(&["falls"])?.take("falls", FALLS)?.unwrap_or_default(),
                });
            }
            TrackKind::TrackEntity => {
                let mut given = given(&["target_uuid", "anchor", "follow_rotation", "follow_pitch"])?;
                return Ok(Self::TrackEntity {
                    target_uuid: given.need("target_uuid", TARGET)?,
                    anchor: given.need("anchor", ANCHOR)?,
                    follow_rotation: given.take("follow_rotation", FOLLOW)?.unwrap_or(true),
                    follow_pitch: given.take("follow_pitch", NOD)?.unwrap_or(true),
                });
            }
            TrackKind::Orbit => {
                let mut given = given(&["center", "target_uuid", "start_angle"])?;
                let around = match (given.take("center", CENTER)?, given.take("target_uuid", TARGET)?) {
                    (Some(center), None) => OrbitCenter::Point(center),
                    (None, Some(target)) => OrbitCenter::Entity(target),
                    (None, None) => {
                        let problem = Text::new(
                            "무엇을 가운데 두고 돌지 빠졌어요(center나 target_uuid).",
                            "What to circle around is missing (center or target_uuid).",
                        );
                        return Err(Error::invalid(problem, CENTER.into()));
                    }
                    (Some(_), Some(_)) => {
                        let problem = Text::new(
                            "center와 target_uuid를 함께 쓸 수 없어요.",
                            "center and target_uuid cannot be used together.",
                        );
                        return Err(Error::invalid(problem, CENTER.into()));
                    }
                };
                let start_angle = given.take("start_angle", START)?.unwrap_or(0.0);
                return Ok(Self::Orbit { around, start_angle });
            }
            TrackKind::CameraShake => {
                return Ok(Self::CameraShake { seed: given(&["seed"])?.need("seed", SEED)? });
            }
        };
        given(&[]).map(|_| plain)
    }

    /// The kind these settings belong to.
    pub const fn kind(&self) -> TrackKind {
        match self {
            Self::Camera => TrackKind::Camera,
            Self::Fov => TrackKind::Fov,
            Self::Roll => TrackKind::Roll,
            Self::Speed => TrackKind::Speed,
            Self::TimeOfDay => TrackKind::TimeOfDay,
            Self::Timelapse => TrackKind::Timelapse,
            Self::TrackEntity { .. } => TrackKind::TrackEntity,
            Self::Orbit { .. } => TrackKind::Orbit,
            Self::CameraShake { .. } => TrackKind::CameraShake,
            Self::Fog => TrackKind::Fog,
            Self::FogColor => TrackKind::FogColor,
            Self::SkyColor => TrackKind::SkyColor,
            Self::Weather { .. } => TrackKind::Weather,
            Self::NightVision => TrackKind::NightVision,
        }
    }

    /// The `settings` object, with every default written out. Empty for kinds without settings. Only
    /// `follow_pitch` is left out while it is on: it came later, and scenes from before stay as they are.
    pub fn to_json(&self) -> Value {
        match self {
            Self::TrackEntity { target_uuid, anchor, follow_rotation, follow_pitch } => {
                let mut settings =
                    json!({"target_uuid": target_uuid, "anchor": anchor, "follow_rotation": follow_rotation});
                if !follow_pitch {
                    settings["follow_pitch"] = false.into();
                }
                settings
            }
            Self::Weather { falls } => json!({"falls": falls}),
            Self::Orbit { around: OrbitCenter::Point(center), start_angle } => {
                json!({"center": center, "start_angle": start_angle})
            }
            Self::Orbit { around: OrbitCenter::Entity(target_uuid), start_angle } => {
                json!({"target_uuid": target_uuid, "start_angle": start_angle})
            }
            Self::CameraShake { seed } => json!({"seed": seed}),
            _ => json!({}),
        }
    }
}

/// One track of a scene. In JSON, `kind` and `settings` are two fields.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(try_from = "RawTrack", into = "RawTrack")]
pub struct Track {
    /// Its id.
    pub id: TrackId,
    /// The name people see.
    pub name: String,
    /// Its color.
    pub color: Color,
    /// A track that is off does nothing.
    pub enabled: bool,
    /// Its kind and the settings of that kind.
    pub settings: TrackSettings,
    /// By time. Never two at the same time.
    pub keyframes: Vec<Keyframe>,
}

impl Track {
    /// What the track controls.
    pub const fn kind(&self) -> TrackKind {
        self.settings.kind()
    }
}

#[derive(Serialize, Deserialize)]
struct RawTrack {
    id: TrackId,
    kind: TrackKind,
    name: String,
    color: Color,
    enabled: bool,
    #[serde(default)]
    settings: Value,
    keyframes: Vec<Keyframe>,
}

impl From<Track> for RawTrack {
    fn from(track: Track) -> Self {
        let (kind, settings) = (track.kind(), track.settings.to_json());
        let Track { id, name, color, enabled, keyframes, .. } = track;
        Self { id, kind, name, color, enabled, settings, keyframes }
    }
}

impl TryFrom<RawTrack> for Track {
    type Error = Error;

    fn try_from(raw: RawTrack) -> Result<Self, Error> {
        let RawTrack { id, kind, name, color, enabled, settings, keyframes } = raw;
        let shape = |value: &KeyframeValue| value.fits_tangent(kind);
        let shapes_fit = |k: &Keyframe| {
            shape(&k.value) && k.tangent_in.iter().all(shape) && k.tangent_out.iter().all(shape)
        };
        if !keyframes.iter().all(shapes_fit) {
            return Err(Error::invalid(
                Text::new(
                    format!("{kind} 트랙에 맞지 않는 키프레임 값이 있어요."),
                    format!("A keyframe value does not fit a {kind} track."),
                ),
                Text::new(
                    "트랙 종류에 맞는 값을 넣어 주세요.",
                    "Use values of the shape this kind of track needs.",
                ),
            ));
        }
        keyframes.iter().try_for_each(|k| k.value.check_limits(kind).and_then(|()| k.ease.check(kind)))?;
        Ok(Self { id, name, color, enabled, settings: TrackSettings::new(kind, settings)?, keyframes })
    }
}
