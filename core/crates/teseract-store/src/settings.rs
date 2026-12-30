//! `settings.toml`. The user may write in it by hand, so a change touches only its own line, and a broken file
//! is never written over.

use std::path::{Path, PathBuf};

use serde_json::Value as Json;
use teseract_core::{CompositionLines, Error, FrameLines, Settings, Text, check_local};
use toml_edit::{DocumentMut, Item, Table, Value};

use crate::files::{self, Access};
use crate::folder::DataFolder;

/// One line of explanation above each key of a new file.
#[rustfmt::skip]
const NOTES: &[(&str, &str)] = &[
    ("auto_record", "월드나 서버에 들어가면 저절로 녹화 / Record by itself on entering a world or server"),
    ("marker_on_dimension_change", "차원을 옮기면 마커 찍기 / Add a marker on moving to another dimension"),
    ("worker_max", "동시에 켤 뒤쪽 게임 수 / How many background games may run at once"),
    ("worker_memory_gb", "뒤쪽 게임 하나의 메모리(GB) / Memory for each background game, in GB"),
    ("recordings_dir", "녹화본 폴더. 비우면 이 폴더 안 / Folder for recordings. Empty: inside this folder"),
    ("exports_dir", "내보낸 파일 폴더. 비우면 이 폴더 안 / Folder for exports. Empty: inside this folder"),
    ("ffmpeg_path", "ffmpeg 파일. 비우면 저절로 찾기 / The ffmpeg file. Empty: find it by itself"),
    ("language", "auto, ko, en"),
    ("show_onboarding", "다음에 켤 때 짧은 안내 보이기 / Show the short guide at the next start"),
    ("composition_lines", "편집기 그림 위의 구도선: none, thirds, center, both / Lines over the picture of the editor"),
    ("frame_lines", "편집기 그림 위의 화면비 틀: none, 16:9, 9:16, 1:1, 4:5, 4:3, 2.39:1 / A frame over the picture of the editor"),
    ("record_flush_seconds", "녹화 데이터를 디스크에 쓰는 간격(초) / Seconds between writes while recording"),
    ("reconnect_wait_seconds", "끊긴 녹화가 게임을 기다리는 시간(초) / Seconds a broken recording waits for its game"),
    ("default_fov", "fov 트랙이 없을 때의 FOV(화각, 도) / FOV (field of view) without a fov track, in degrees"),
    ("human_turn_idle_seconds", "사람이 쉬면 장면을 놓는 시간(초) / Seconds until an idle person lets go of a scene"),
    ("ai_turn_idle_seconds", "AI가 쉬면 장면을 놓는 시간(초) / Seconds until an idle AI lets go of a scene"),
    ("history_limit", "장면마다 남기는 편집 기록 수 / Steps kept in the history of a scene"),
    ("worker_idle_seconds", "쉬는 뒤쪽 게임을 끄는 시간(초) / Seconds until an idle background game closes"),
    ("preview_width", "미리보기 그림의 너비 / Width of preview pictures"),
    ("preview_height", "미리보기 그림의 높이 / Height of preview pictures"),
    ("preview_wait_seconds", "미리보기가 차례를 기다리는 시간(초) / Seconds a preview waits for its place in the line"),
    ("bitrate_mbps_at_1080p60", "1080p60 영상의 화질(Mbps) / Bitrate of a 1080p60 video, in Mbps"),
    ("ae_pixels_per_block", "애프터이펙트에서 1블록의 픽셀 수 / After Effects pixels per block"),
    ("import_spare_mb", "가져올 때 디스크에 남겨 두는 자리(MB) / Room that bringing in a recording leaves on the disk, in MB"),
    ("http_port", "먼저 써 볼 HTTP 번호 / The local HTTP port to try first"),
    ("core_idle_seconds", "할 일이 없는 Teseract가 꺼지는 시간(초) / Seconds until an idle Teseract closes itself"),
];

/// The settings in use, and what is wrong with the file.
#[derive(Debug, Clone, PartialEq)]
pub struct LoadedSettings {
    /// Every key that could not be read has its default.
    pub settings: Settings,
    /// One text for each thing to fix in the file. Show them to the user.
    pub problems: Vec<Error>,
}

impl DataFolder {
    /// Reads `settings.toml`. A missing file means the defaults.
    pub fn read_settings(&self) -> Result<LoadedSettings, Error> {
        match self.settings_document()? {
            Ok(document) => Ok(understand(&document)),
            Err(problem) => Ok(LoadedSettings { settings: Settings::default(), problems: vec![problem] }),
        }
    }

    /// The outer error is about the disk, the inner one about the text in the file.
    fn settings_document(&self) -> Result<Result<DocumentMut, Error>, Error> {
        let Some(bytes) = files::read(&self.join("settings.toml"))? else { return Ok(new_document()) };
        let text = match String::from_utf8(bytes) {
            Ok(text) => text,
            Err(error) => {
                let good = String::from_utf8_lossy(&error.as_bytes()[..error.utf8_error().valid_up_to()]);
                return Ok(Err(broken_line(&good, good.len())));
            }
        };
        Ok(text
            .parse::<DocumentMut>()
            .map_err(|error| broken_line(&text, error.span().map_or(text.len(), |span| span.start))))
    }

    /// Fails if the file has a line that cannot be read, so that it cannot be changed either.
    pub(crate) fn check_settings(&self) -> Result<(), Error> {
        self.settings_document()?.map(|_| ())
    }

    /// The folder someone wrote in the file: `Some(None)` for the usual place, `None` if it cannot be read.
    pub(crate) fn folder_wish(&self, key: &str) -> Result<Option<Option<PathBuf>>, Error> {
        let Ok(document) = self.settings_document()? else { return Ok(None) };
        let path = match document.get(key) {
            None => "",
            Some(item) => match item.as_str() {
                Some(path) if path.is_empty() || Path::new(path).is_absolute() => path,
                _ => return Ok(None),
            },
        };
        Ok(Some((!path.is_empty()).then(|| path.into())))
    }

    /// Writes a file with every key if there is none yet.
    pub(crate) fn create_settings(&self) -> Result<(), Error> {
        let path = self.join("settings.toml");
        if path.exists() {
            return Ok(());
        }
        files::replace(&path, new_document()?.to_string().as_bytes(), Access::Normal)
    }

    /// Changes one key and nothing else in the file.
    pub(crate) fn write_setting(&self, key: &str, value: &Json) -> Result<Settings, Error> {
        let mut document = self.settings_document()??;
        let checked = check_setting(key, value)?;
        put(document.as_table_mut(), key, checked);
        files::replace(&self.join("settings.toml"), document.to_string().as_bytes(), Access::Normal)?;
        Ok(understand(&document).settings)
    }
}

/// Fails in plain words if `settings_set` cannot take this key or value.
pub(crate) fn check_setting(key: &str, value: &Json) -> Result<Value, Error> {
    if !Settings::KEYS.contains(&key) {
        let names = Settings::KEYS.join(", ");
        return Err(Error::invalid(
            Text::new(format!("이런 설정은 없어요: {key}."), format!("There is no setting called {key}.")),
            Text::new(
                format!("이 가운데 하나를 골라 주세요: {names}."),
                format!("Use one of these: {names}."),
            ),
        ));
    }
    let wrong = || wrong_value(key);
    let value = to_toml(value).ok_or_else(wrong)?;
    let is_path = matches!(key, "recordings_dir" | "exports_dir" | "ffmpeg_path");
    let is_full = |path: &str| path.is_empty() || Path::new(path).is_absolute();
    if (is_path && !value.as_str().is_some_and(is_full)) || !is_right(&[key], &value) {
        return Err(wrong());
    }
    if is_path && let Some(path) = value.as_str() {
        check_local(Path::new(path))?;
    }
    Ok(value)
}

/// Whether the settings can be read with this one value in them.
fn is_right(key: &[&str], value: &Value) -> bool {
    let mut item = Item::Value(value.clone());
    for name in key.iter().rev() {
        let mut table = Table::new();
        table.insert(name, item);
        item = Item::Table(table);
    }
    item.into_table()
        .is_ok_and(|table| toml_edit::de::from_document::<Settings>(DocumentMut::from(table)).is_ok())
}

/// Takes every key that can be read, one by one, so that one mistake does not throw away the rest.
fn understand(document: &DocumentMut) -> LoadedSettings {
    let mut good = document.clone();
    let mut problems = Vec::new();
    let mut sift = |table: &mut Table, inside: &[&str]| {
        let keys: Vec<String> = table.iter().map(|(key, _)| key.to_owned()).collect();
        for key in keys {
            let is_group = inside.is_empty() && key == "advanced";
            let known = NOTES.iter().any(|(name, _)| *name == key)
                && Settings::KEYS.contains(&key.as_str()) == inside.is_empty();
            let place = [inside, &[key.as_str()]].concat();
            let problem = match table.get(&key).and_then(Item::as_value) {
                _ if is_group => continue,
                _ if !known => unknown_key(&key),
                Some(value) if is_right(&place, value) => continue,
                _ => wrong_value(&key),
            };
            table.remove(&key);
            problems.push(problem);
        }
    };
    sift(good.as_table_mut(), &[]);
    match good.get_mut("advanced") {
        Some(Item::Table(advanced)) => sift(advanced, &["advanced"]),
        Some(_) => {
            good.remove("advanced");
            problems.push(wrong_value("advanced"));
        }
        None => {}
    }
    let settings = toml_edit::de::from_document(good).unwrap_or_default();
    LoadedSettings { settings, problems }
}

/// Every key with its default.
fn new_document() -> Result<DocumentMut, Error> {
    let defaults = serde_json::to_value(Settings::default()).map_err(Error::internal)?;
    let mut document = DocumentMut::new();
    let fill = |table: &mut Table, values: &Json| {
        for (name, note) in NOTES {
            if let Some(value) = values.get(name).and_then(to_toml) {
                put(table, name, value);
                if let Some(mut key) = table.key_mut(name) {
                    key.leaf_decor_mut().set_prefix(format!("# {note}\n"));
                }
            }
        }
    };
    fill(document.as_table_mut(), &defaults);
    let mut advanced = Table::new();
    advanced.decor_mut().set_prefix("\n# 숫자 조정 / Numbers to tune\n");
    fill(&mut advanced, &defaults["advanced"]);
    document.insert("advanced", Item::Table(advanced));
    Ok(document)
}

/// Sets a value and keeps the comment behind the old one.
fn put(table: &mut Table, key: &str, mut value: Value) {
    match table.get_mut(key).and_then(Item::as_value_mut) {
        Some(old) => {
            *value.decor_mut() = old.decor().clone();
            *old = value;
        }
        None => {
            table.insert(key, Item::Value(value));
        }
    }
}

/// A single JSON value as TOML. TOML has no null, so there an empty text means "not set".
fn to_toml(value: &Json) -> Option<Value> {
    match value {
        Json::Null => Some("".into()),
        Json::Bool(on) => Some((*on).into()),
        Json::String(text) => Some(text.as_str().into()),
        Json::Number(number) => number.as_i64().map(Value::from).or_else(|| number.as_f64().map(Value::from)),
        Json::Array(_) | Json::Object(_) => None,
    }
}

fn broken_line(text: &str, at: usize) -> Error {
    let line = text.bytes().take(at).filter(|&byte| byte == b'\n').count() + 1;
    Error::invalid(
        Text::new(
            format!("설정 파일(settings.toml)의 {line}번째 줄을 읽을 수 없어요. 지금은 기본 설정을 써요."),
            format!(
                "Line {line} of the settings file (settings.toml) cannot be read. The defaults are used for now."
            ),
        ),
        Text::new(
            "그 줄을 고쳐 주세요. 적어 둔 내용은 그대로 있어요. 파일을 지우면 기본값으로 새로 만들어요.",
            "Fix that line. Everything you wrote is still there. If you delete the file, a new one is made with the defaults.",
        ),
    )
}

fn unknown_key(key: &str) -> Error {
    Error::invalid(
        Text::new(
            format!("설정 파일에 모르는 이름이 있어요: {key}. 이 줄은 쓰지 않아요."),
            format!("The settings file has an unknown name: {key}. This line is not used."),
        ),
        Text::new(
            "이름을 잘못 쓰지 않았는지, 숫자 조정 항목이면 [advanced] 아래에 있는지 봐 주세요.",
            "Check the spelling, and that numbers to tune are below [advanced].",
        ),
    )
}

fn wrong_value(key: &str) -> Error {
    let one_of = |names: &[&str]| {
        let names = names.join(", ");
        Text::new(format!("{names} 가운데 하나를 넣어 주세요."), format!("Use one of these: {names}."))
    };
    let choice = match key {
        "composition_lines" => Some(one_of(CompositionLines::NAMES)),
        "frame_lines" => Some(one_of(FrameLines::NAMES)),
        _ => None,
    };
    if let Some(fix) = choice {
        return Error::invalid(
            Text::new(format!("{key} 설정의 값이 맞지 않아요."), format!("The value of {key} does not fit.")),
            fix.clone(),
        )
        .for_people(
            Text::new("이 설정에는 쓸 수 없는 값이에요.", "This setting cannot have that value."),
            fix,
        );
    }
    let (ko, en) = match key {
        "auto_record" | "marker_on_dimension_change" | "show_onboarding" => {
            ("true(켜기)나 false(끄기)를 넣어 주세요.", "Use true (on) or false (off).")
        }
        "worker_max" => ("1 이상의 정수를 넣어 주세요.", "Use a whole number, 1 or more."),
        "worker_memory_gb" => ("4처럼 0보다 큰 수를 넣어 주세요.", "Use a number above 0, like 4."),
        "recordings_dir" | "exports_dir" => (
            "폴더의 전체 경로를 따옴표 안에 넣거나, 비워 주세요. 비우면 Teseract 폴더 안에 둬요.",
            "Use the full path of a folder, or leave it empty to keep the files in the Teseract folder.",
        ),
        "ffmpeg_path" => (
            "ffmpeg 파일의 전체 경로를 따옴표 안에 넣거나, 비워 주세요. 비우면 저절로 찾아요.",
            "Use the full path of the ffmpeg file, or leave it empty to find it by itself.",
        ),
        "language" => ("auto, ko, en 가운데 하나를 넣어 주세요.", "Use auto, ko or en."),
        "advanced" => {
            ("[advanced] 아래에 한 줄에 하나씩 적어 주세요.", "Write one setting per line below [advanced].")
        }
        _ => ("0 이상의 수를 넣어 주세요.", "Use a number, 0 or more."),
    };
    Error::invalid(
        Text::new(format!("{key} 설정의 값이 맞지 않아요."), format!("The value of {key} does not fit.")),
        Text::new(ko, en),
    )
    .for_people(
        Text::new("이 설정에는 쓸 수 없는 값이에요.", "This setting cannot have that value."),
        {
            let (ko, en) = match key {
                "worker_max" => ("1 이상의 정수를 넣어 주세요.", "Use a whole number, 1 or more."),
                "recordings_dir" | "exports_dir" => (
                    "있는 폴더를 고르거나, 폴더의 전체 주소를 넣어 주세요.",
                    "Choose a folder, or write its full path.",
                ),
                "ffmpeg_path" => (
                    "ffmpeg 파일을 고르거나, 그 파일의 전체 주소를 넣어 주세요.",
                    "Choose the ffmpeg file, or write its full path.",
                ),
                _ => ("4처럼 0보다 큰 수를 넣어 주세요.", "Use a number above 0, like 4."),
            };
            Text::new(ko, en)
        },
    )
}
