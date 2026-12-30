//! The arguments of a tool call, checked against the one table before any code sees them. So a missing, misspelled or
//! wrong argument gets the same answer on every way in.

use serde::Deserialize;
use serde::de::DeserializeOwned;
use serde_json::{Map, Value};
use teseract_core::{Arg, ArgType, Ease, Error, KeyframeValue, TRACK_PUT, Text, ToolSpec, TrackId, Uuid};
use teseract_timeline::KeyframeEdit;

/// The largest whole number that JSON keeps exactly everywhere.
const LARGEST_WHOLE: i64 = (1 << 53) - 1;

/// Checked arguments. Everything required is there and has the right type.
#[derive(Debug, Clone, Default, PartialEq)]
pub(crate) struct Args(Map<String, Value>);

impl Args {
    /// Checks what was given for this tool. `null` for everything means nothing was given.
    pub(crate) fn check(tool: &ToolSpec, given: Value) -> Result<Self, Error> {
        let given = match given {
            Value::Object(given) => given,
            Value::Null => Map::new(),
            _ => {
                return Err(Error::invalid(
                    Text::new(
                        "인자가 이름과 값의 짝으로 되어 있지 않아요.",
                        "The arguments are not pairs of a name and a value.",
                    ),
                    Text::new(
                        "{\"scene_id\": \"…\"}처럼 JSON 객체로 보내 주세요.",
                        "Send a JSON object, like {\"scene_id\": \"…\"}.",
                    ),
                ));
            }
        };
        check_all(tool.args, given).map(Self)
    }

    /// An argument that is required.
    pub(crate) fn get<T: DeserializeOwned>(&self, name: &str) -> Result<T, Error> {
        let value = self.0.get(name).ok_or_else(|| missing(name))?;
        T::deserialize(value).map_err(|_| wrong(name, &Text::new("알맞은 값", "a value that fits")))
    }

    /// One that can be left out. `null` counts as left out.
    pub(crate) fn find<T: DeserializeOwned>(&self, name: &str) -> Result<Option<T>, Error> {
        match self.0.get(name) {
            None | Some(Value::Null) => Ok(None),
            Some(_) => self.get(name).map(Some),
        }
    }

    /// One that can be left out (`None`) or be `null` (`Some(None)`).
    pub(crate) fn find_or_null<T: DeserializeOwned>(&self, name: &str) -> Result<Option<Option<T>>, Error> {
        match self.0.get(name) {
            None => Ok(None),
            Some(Value::Null) => Ok(Some(None)),
            Some(_) => self.get(name).map(|value| Some(Some(value))),
        }
    }

    /// Text that has a shape of its own, such as a color, with the error of that type.
    pub(crate) fn find_parsed<T: std::str::FromStr<Err = Error>>(
        &self,
        name: &str,
    ) -> Result<Option<T>, Error> {
        self.find::<String>(name)?.map(|text| text.parse()).transpose()
    }

    /// The value as it came, `null` if it was left out.
    pub(crate) fn raw(&self, name: &str) -> Value {
        self.0.get(name).cloned().unwrap_or_default()
    }

    /// The keyframe of `keyframe_set`.
    pub(crate) fn keyframe(&self) -> Result<KeyframeEdit, Error> {
        read_keyframe(&self.0)
    }

    /// The keyframes of `keyframes_set_bulk`. `one` is the tool that takes a single one, with the same fields.
    pub(crate) fn keyframes(&self, one: &ToolSpec) -> Result<Vec<KeyframeEdit>, Error> {
        let fields: Vec<Arg> = one.args.iter().filter(|arg| arg.name != "scene_id").copied().collect();
        let list: Vec<Value> = self.get("keyframes")?;
        let read = |(at, item): (usize, Value)| {
            let Value::Object(item) = item else {
                return Err(wrong(
                    "keyframes",
                    &Text::new("키프레임 객체의 목록", "a list of keyframe objects"),
                ));
            };
            check_all(&fields, item).and_then(|item| read_keyframe(&item)).map_err(|error| in_item(at, error))
        };
        list.into_iter().enumerate().map(read).collect()
    }
}

impl Args {
    /// The keyframes of a track that is not there yet, so they do not say which one they belong to.
    pub(crate) fn keyframes_of(&self, track: TrackId, one: &ToolSpec) -> Result<Vec<KeyframeEdit>, Error> {
        let mut with = self.clone();
        if let Some(Value::Array(all)) = with.0.get_mut("keyframes") {
            for keyframe in all.iter_mut().filter_map(Value::as_object_mut) {
                keyframe.insert("track_id".to_owned(), track.to_string().into());
            }
        }
        with.keyframes(one)
    }
}

impl Args {
    /// The objects in a list, each checked against `fields`. `name_it` says which of them is wrong.
    pub(crate) fn entries(
        &self,
        name: &str,
        fields: &[Arg],
        name_it: fn(usize, Error) -> Error,
    ) -> Result<Vec<Self>, Error> {
        let list: Vec<Value> = self.get(name)?;
        let read = |(at, item): (usize, Value)| {
            let Value::Object(item) = item else {
                return Err(wrong(name, &Text::new("객체의 목록", "a list of objects")));
            };
            check_all(fields, item).map(Self).map_err(|error| name_it(at, error))
        };
        list.into_iter().enumerate().map(read).collect()
    }

    /// The entries of `tracks_put`.
    pub(crate) fn tracks(&self) -> Result<Vec<Self>, Error> {
        let list: Vec<Value> = self.get("tracks")?;
        let read = |(at, item): (usize, Value)| {
            let Value::Object(item) = item else {
                return Err(wrong("tracks", &Text::new("트랙 객체의 목록", "a list of track objects")));
            };
            check_all(TRACK_PUT, item).map(Self).map_err(|error| in_track(at, error))
        };
        list.into_iter().enumerate().map(read).collect()
    }
}

/// Says which of many is wrong.
fn in_item(at: usize, error: Error) -> Error {
    numbered("번째 키프레임", "Keyframe", at, error)
}

pub(crate) fn in_view(at: usize, error: Error) -> Error {
    numbered("번째 그림", "View", at, error)
}

pub(crate) fn in_check(at: usize, error: Error) -> Error {
    numbered("번째 확인", "Check", at, error)
}

pub(crate) fn in_track(at: usize, error: Error) -> Error {
    numbered("번째 트랙", "Track", at, error)
}

fn numbered(ko: &str, en: &str, at: usize, error: Error) -> Error {
    match error {
        Error::InvalidArgument { problem, fix, plain } => {
            let at = at + 1;
            let problem =
                Text::new(format!("{at}{ko}: {}", problem.ko), format!("{en} {at}: {}", problem.en));
            Error::InvalidArgument { problem, fix, plain }
        }
        other => other,
    }
}

fn read_keyframe(given: &Map<String, Value>) -> Result<KeyframeEdit, Error> {
    let args = Args(given.clone());
    let value = |name: &str| -> Result<Option<KeyframeValue>, Error> {
        let Some(value) = given.get(name).filter(|value| !value.is_null()) else { return Ok(None) };
        KeyframeValue::deserialize(value).map(Some).map_err(|_| {
            Error::invalid(
                Text::new(
                    format!("{name}의 모양이 어느 트랙에도 맞지 않아요."),
                    format!("The shape of {name} fits no track."),
                ),
                Text::new(
                    "camera는 {pos: [x, y, z], yaw, pitch}, track_entity는 {offset: [x, y, z]}에 yaw, pitch, roll을 더할 수 있고, orbit은 {radius, height, degrees_per_second}, camera_shake는 {intensity, frequency}, fog는 {start, end}, fog_color와 sky_color는 {red, green, blue}, weather는 {rain, thunder}, 나머지는 수 하나예요.",
                    "camera takes {pos: [x, y, z], yaw, pitch}, track_entity {offset: [x, y, z]} and maybe yaw, pitch, roll, orbit {radius, height, degrees_per_second}, camera_shake {intensity, frequency}, fog {start, end}, fog_color and sky_color {red, green, blue}, weather {rain, thunder}, and the others one number.",
                ),
            )
        })
    };
    Ok(KeyframeEdit {
        track_id: args.get("track_id")?,
        keyframe_id: args.find("keyframe_id")?,
        t: args.get("t")?,
        value: value("value")?.ok_or_else(|| missing("value"))?,
        interpolation: args.find("interpolation")?,
        tangent_in: value("tangent_in")?,
        tangent_out: value("tangent_out")?,
        ease: Ease {
            reach_in: args.find("reach_in")?,
            reach_out: args.find("reach_out")?,
            pace_in: args.find("pace_in")?,
            pace_out: args.find("pace_out")?,
        },
    })
}

fn names_of(args: &[Arg]) -> String {
    args.iter().map(|arg| arg.name).collect::<Vec<_>>().join(", ")
}

fn check_all(args: &[Arg], given: Map<String, Value>) -> Result<Map<String, Value>, Error> {
    if let Some(name) = given.keys().find(|name| !args.iter().any(|arg| arg.name == name.as_str())) {
        let fix = if args.is_empty() {
            Text::new("인자 없이 불러 주세요.", "Call it without arguments.")
        } else {
            let names = names_of(args);
            Text::new(
                format!("쓸 수 있는 인자는 이것뿐이에요: {names}."),
                format!("It takes only these: {names}."),
            )
        };
        return Err(Error::invalid(
            Text::new(format!("이런 인자는 없어요: {name}."), format!("There is no argument called {name}.")),
            fix,
        ));
    }
    let mut checked = Map::new();
    let mut given = given;
    for arg in args {
        match given.remove(arg.name) {
            None if arg.required => return Err(missing(arg.name)),
            None => {}
            // Some programs send `null` for everything that they leave out.
            Some(Value::Null) if !arg.required && !takes_null(&arg.kind) => {}
            Some(value) => {
                let value = fit(&arg.kind, value).ok_or_else(|| wrong(arg.name, &wanted(&arg.kind)))?;
                checked.insert(arg.name.to_owned(), value);
            }
        }
    }
    Ok(checked)
}

const fn takes_null(kind: &ArgType) -> bool {
    matches!(kind, ArgType::OrNull(_) | ArgType::Json(_))
}

fn missing(name: &str) -> Error {
    Error::invalid(
        Text::new(
            format!("꼭 필요한 인자가 빠졌어요: {name}."),
            format!("A required argument is missing: {name}."),
        ),
        Text::new(format!("{name}도 함께 보내 주세요."), format!("Send {name} as well.")),
    )
}

fn wrong(name: &str, wanted: &Text) -> Error {
    Error::invalid(
        Text::new(format!("{name}의 값이 맞지 않아요."), format!("The value of {name} does not fit.")),
        Text::new(format!("{name}: {}.", wanted.ko), format!("{name} takes {}.", wanted.en)),
    )
}

/// What an argument wants, in words that go behind its name.
fn wanted(kind: &ArgType) -> Text {
    match kind {
        ArgType::Id => Text::new("목록에서 본 아이디 그대로", "an id exactly as a list shows it"),
        ArgType::Text => Text::new("글자", "text"),
        ArgType::Integer(least) => {
            Text::new(format!("{least} 이상의 정수"), format!("a whole number of at least {least}"))
        }
        ArgType::Number(least) => {
            Text::new(format!("{least} 이상의 수"), format!("a number of at least {least}"))
        }
        ArgType::Flag => Text::new("true(켜기)나 false(끄기)", "true (on) or false (off)"),
        ArgType::OneOf(names) => {
            let names = names.join(", ");
            Text::new(format!("이 가운데 하나: {names}"), format!("one of these: {names}"))
        }
        ArgType::List(item) => {
            let item = wanted(item);
            Text::new(
                format!("하나 이상이 든 목록. 하나하나는 {}", item.ko),
                format!("a list with at least one entry, each {}", item.en),
            )
        }
        ArgType::OrNull(kind) => {
            let kind = wanted(kind);
            Text::new(format!("{}, 또는 null", kind.ko), format!("{}, or null", kind.en))
        }
        ArgType::Json(_) => Text::new("도구 설명에 있는 모양", "the shape in the description of the tool"),
    }
}

/// The value in its usual form, or `None` if it does not fit. The code behind the tools looks into [`ArgType::Json`].
fn fit(kind: &ArgType, value: Value) -> Option<Value> {
    match kind {
        ArgType::Id => value.as_str()?.parse::<Uuid>().ok().map(|id| id.to_string().into()),
        ArgType::Text => value.is_string().then_some(value),
        ArgType::Integer(least) => {
            let whole = value.as_i64().or_else(|| {
                // 3.0 is a whole number too. The bounds below keep the conversion exact.
                let number = value.as_f64().filter(|number| number.fract() == 0.0)?;
                (number.abs() <= LARGEST_WHOLE as f64).then_some(number as i64)
            })?;
            (*least..=LARGEST_WHOLE).contains(&whole).then(|| whole.into())
        }
        ArgType::Number(least) => value.as_f64().is_some_and(|number| number >= *least).then_some(value),
        ArgType::Flag => value.is_boolean().then_some(value),
        ArgType::OneOf(names) => value.as_str().is_some_and(|text| names.contains(&text)).then_some(value),
        ArgType::List(item) => match value {
            Value::Array(list) if !list.is_empty() => {
                list.into_iter().map(|value| fit(item, value)).collect::<Option<Vec<_>>>().map(Value::Array)
            }
            _ => None,
        },
        ArgType::OrNull(_) if value.is_null() => Some(value),
        ArgType::OrNull(kind) => fit(kind, value),
        ArgType::Json(_) => Some(value),
    }
}

/// Reads what was typed on a command line for this argument. Something that does not fit stays text, so that the check
/// of the core names the mistake.
pub(crate) fn from_typed(kind: &ArgType, typed: &[String]) -> Value {
    let json = |text: &str| serde_json::from_str::<Value>(text).ok();
    let one = |text: &str| -> Value {
        match kind {
            ArgType::Id | ArgType::Text | ArgType::OneOf(_) => text.into(),
            ArgType::Integer(_) | ArgType::Number(_) => {
                json(text).filter(Value::is_number).unwrap_or_else(|| text.into())
            }
            ArgType::Flag => match text {
                "true" | "on" | "yes" => true.into(),
                "false" | "off" | "no" => false.into(),
                _ => text.into(),
            },
            ArgType::OrNull(_) if text == "null" => Value::Null,
            ArgType::OrNull(kind) => from_typed(kind, &[text.to_owned()]),
            // Such as `--value ko`, where writing quotation marks would be a nuisance.
            ArgType::Json(_) => json(text).unwrap_or_else(|| text.into()),
            ArgType::List(_) => text.into(),
        }
    };
    let ArgType::List(item) = kind else {
        return typed.last().map_or(Value::Null, |text| one(text));
    };
    // `--t 1 --t 2`, `--t 1,2` and `--t "[1, 2]"` are the same.
    let mut list = Vec::new();
    for text in typed {
        match json(text) {
            Some(Value::Array(more)) => list.extend(more),
            _ if matches!(**item, ArgType::Json(_)) => {
                list.push(from_typed(item, std::slice::from_ref(text)))
            }
            _ => list.extend(text.split(',').map(|part| from_typed(item, &[part.trim().to_owned()]))),
        }
    }
    Value::Array(list)
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use serde_json::json;
    use teseract_core::{ErrorCode, Language, TOOLS, tool};

    use super::*;

    const ID: &str = "0b7f8a52-5a9e-4c0e-8f5e-3f1f0a8f6a11";

    fn check(name: &str, given: Value) -> Result<Args, Error> {
        Args::check(tool(name).unwrap(), given)
    }

    #[test]
    fn every_tool_refuses_what_it_does_not_know_and_what_is_missing() {
        for tool in TOOLS {
            let unknown = Args::check(tool, json!({"no_such_thing": 1})).unwrap_err();
            assert_eq!(unknown.code(), ErrorCode::InvalidArgument, "{}", tool.name);
            assert!(unknown.message(Language::En).contains("no_such_thing"));
            let nothing = Args::check(tool, Value::Null);
            assert_eq!(nothing.is_err(), tool.args.iter().any(|arg| arg.required), "{}", tool.name);
        }
        assert!(check("status", json!([1])).is_err());
    }

    #[test]
    fn values_are_checked_and_put_into_their_usual_form() {
        let args = check("summary_at", json!({"recording_id": ID.to_uppercase(), "tick": 3.0})).unwrap();
        assert_eq!(args, Args(json!({"recording_id": ID, "tick": 3}).as_object().unwrap().clone()));
        for tick in [json!(-1), json!(1.5), json!("3"), json!(1e300), json!(null), json!(u64::MAX)] {
            assert!(check("summary_at", json!({"recording_id": ID, "tick": tick})).is_err(), "{tick}");
        }
        assert!(check("summary_at", json!({"recording_id": "nonsense", "tick": 1})).is_err());
        assert!(check("camera_at", json!({"scene_id": ID, "t": []})).is_err());
        assert!(check("camera_at", json!({"scene_id": ID, "t": 1})).is_err());
        assert!(check("camera_at", json!({"scene_id": ID, "t": [0, 1.5]})).is_ok());
        assert!(check("track_add", json!({"scene_id": ID, "kind": "zoom"})).is_err());
        // `null` for something optional means that it is left out, except where it says something.
        let args = check("scene_set_range", json!({"scene_id": ID, "start_tick": null, "in_point": null}));
        let args = args.unwrap();
        assert_eq!(args.find::<u64>("start_tick").unwrap(), None);
        assert_eq!(args.find_or_null::<f64>("in_point").unwrap(), Some(None));
        assert_eq!(args.find_or_null::<f64>("out_point").unwrap(), None);
    }

    #[test]
    fn keyframes_have_the_same_rules_alone_and_in_a_list() {
        let one = json!({"track_id": ID, "t": 1, "value": {"pos": [1, 2, 3], "yaw": 0, "pitch": 0}});
        let mut alone = one.clone();
        alone["scene_id"] = ID.into();
        let single = check("keyframe_set", alone).unwrap().keyframe().unwrap();
        let bulk = |list: Value| {
            check("keyframes_set_bulk", json!({"scene_id": ID, "keyframes": list}))
                .and_then(|args| args.keyframes(tool("keyframe_set").unwrap()))
        };
        assert_eq!(bulk(json!([one, one])).unwrap(), [single.clone(), single]);
        for (name, value) in
            [("t", json!(-1)), ("value", json!({"pos": [1]})), ("oops", json!(1)), ("tangent_in", json!("x"))]
        {
            let mut bad = one.clone();
            bad[name] = value;
            let error = bulk(json!([one, bad])).unwrap_err();
            assert_eq!(error.code(), ErrorCode::InvalidArgument);
            assert!(error.message(Language::En).starts_with("Keyframe 2: "), "{error}");
        }
        assert!(bulk(json!([1])).is_err());
    }

    #[test]
    fn what_is_typed_becomes_what_the_tool_wants() {
        let typed = |tool_name: &str, name: &str, texts: &[&str]| {
            let arg = tool(tool_name).unwrap().args.iter().find(|arg| arg.name == name).unwrap();
            from_typed(&arg.kind, &texts.iter().map(|text| (*text).to_owned()).collect::<Vec<_>>())
        };
        for texts in [&["1", "2.5"][..], &["1,2.5"], &["[1, 2.5]"], &["1, 2.5"]] {
            assert_eq!(typed("camera_at", "t", texts), json!([1, 2.5]));
        }
        assert_eq!(typed("export_start", "scene_ids", &[ID]), json!([ID]));
        assert_eq!(typed("settings_set", "value", &["ko"]), json!("ko"));
        assert_eq!(typed("settings_set", "value", &["2"]), json!(2));
        assert_eq!(typed("settings_set", "value", &["C:\\영상"]), json!("C:\\영상"));
        assert_eq!(typed("scene_set_range", "in_point", &["null"]), Value::Null);
        assert_eq!(typed("scene_set_range", "in_point", &["2"]), json!(2));
        assert_eq!(typed("track_update", "enabled", &["off"]), json!(false));
        assert_eq!(typed("track_update", "order", &["first"]), json!("first"));
        assert_eq!(typed("scene_rename", "name", &["12"]), json!("12"));
        let keyframe = format!(r#"{{"track_id": "{ID}", "t": 0, "value": 70}}"#);
        assert_eq!(typed("keyframes_set_bulk", "keyframes", &[&keyframe])[0]["value"], 70);
    }
}
