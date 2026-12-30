//! The command line: `teseract <tool> --<argument> <value>`, for people and for scripts.
//!
//! It knows no tool by itself. Names, arguments, texts and whether a person is asked first come from the one table, and the
//! core does the work.

use std::fs;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use base64::Engine;
use base64::engine::general_purpose::STANDARD as BASE64;
use serde_json::{Map, Value, json};
use teseract_core::{Error, ErrorBody, Item, Language, Surface, TOOLS, Text, ToolSpec, Words, tool};
use teseract_store::Emptied;

use crate::args::from_typed;
use crate::client::Finder;
use crate::http::{AS_HEADER, CLI_PATH, YES_HEADER};
use crate::{VERSION, agree, out};

/// Something went wrong while the tool worked, or before.
const FAILED: u8 = 1;
/// The command itself makes no sense.
const USAGE: u8 = 2;

/// What was typed behind the name of a tool.
#[derive(Debug, Default, PartialEq)]
struct Typed {
    given: Map<String, Value>,
    json: bool,
    help: bool,
    /// The name of the caller.
    called: Option<String>,
    out: Option<PathBuf>,
}

/// Calls a tool.
pub(crate) fn call(finder: &Finder, name: &str, rest: &[String], lang: Language) -> ExitCode {
    let Some(spec) = tool(name).filter(|spec| spec.surfaces.contains(&Surface::Cli)) else {
        show_error(&Error::NotFound { what: Item::Tool, id: name.to_owned() }.body(lang), false);
        return ExitCode::from(USAGE);
    };
    let typed = match read(spec, rest) {
        Ok(typed) => typed,
        Err(error) => {
            show_error(&error.body(lang), rest.iter().any(|word| word == "--json"));
            return ExitCode::from(USAGE);
        }
    };
    if typed.help {
        out::line(&help_for(spec, lang));
        return ExitCode::SUCCESS;
    }
    if spec.asks_first
        && let Some(name) = typed.given.keys().next()
    {
        // Nobody should answer a question whose answer is refused afterwards.
        let problem = Text::new(
            format!("{}에는 --{name}을 쓸 수 없어요. 아무것도 하지 않았어요.", spec.name),
            format!("{} does not take --{name}. Nothing was done.", spec.name),
        );
        show_error(&usage(spec, problem).body(lang), typed.json);
        return ExitCode::from(USAGE);
    }
    let yes = match spec.asks_first.then(|| agree::ask(finder, spec, lang)) {
        None => None,
        Some(Ok(Some(number))) => Some(number),
        Some(Ok(None)) => {
            show(&json!(Emptied::default()), typed.json, lang);
            return ExitCode::SUCCESS;
        }
        Some(Err(error)) => {
            show_error(&error.body(lang), typed.json);
            return ExitCode::from(FAILED);
        }
    };
    let asked = ask(finder, spec, &typed, yes.as_deref(), lang);
    if yes.is_some() {
        // The core took it, unless it never came there.
        finder.data.remove_yes();
    }
    match asked {
        Ok(Ok(mut answer)) => {
            if let Err(error) = save_pictures(&mut answer, typed.out.as_deref()) {
                show_error(&error.body(lang), typed.json);
                return ExitCode::from(FAILED);
            }
            show(&answer, typed.json, lang);
            ExitCode::SUCCESS
        }
        Ok(Err(error)) => {
            show_error(&error, typed.json);
            ExitCode::from(FAILED)
        }
        Err(error) => {
            show_error(&error.body(lang), typed.json);
            ExitCode::from(FAILED)
        }
    }
}

fn show(answer: &Value, json: bool, lang: Language) {
    if json {
        out::line(&serde_json::to_string_pretty(answer).unwrap_or_default());
    } else {
        out::line(&readable(answer, lang));
    }
}

fn read(spec: &ToolSpec, rest: &[String]) -> Result<Typed, Error> {
    let mut typed = Typed::default();
    let mut values: Vec<(&str, Vec<String>)> = Vec::new();
    let mut words = rest.iter();
    while let Some(word) = words.next() {
        let Some(option) = word.strip_prefix("--") else {
            return Err(usage(
                spec,
                Text::new(format!("무슨 뜻인지 모르겠어요: {word}."), format!("This is not clear: {word}.")),
            ));
        };
        // `--name value` and `--name=value`
        let (name, joined) = match option.split_once('=') {
            Some((name, value)) => (name, Some(value.to_owned())),
            None => (option, None),
        };
        match name {
            "json" if joined.is_none() => typed.json = true,
            "help" if joined.is_none() => typed.help = true,
            _ => {
                let value = joined.or_else(|| words.next().cloned()).ok_or_else(|| {
                    usage(
                        spec,
                        Text::new(
                            format!("--{name} 뒤에 값이 없어요."),
                            format!("There is no value after --{name}."),
                        ),
                    )
                })?;
                // `label` may also be typed as it is in other tools of this kind, with a hyphen.
                let plain = name.replace('-', "_");
                match (spec.args.iter().find(|arg| arg.name == plain), name) {
                    (Some(arg), _) => match values.iter_mut().find(|(name, _)| *name == arg.name) {
                        Some((_, all)) => all.push(value),
                        None => values.push((arg.name, vec![value])),
                    },
                    (None, "as") => typed.called = Some(value),
                    (None, "out") => typed.out = Some(value.into()),
                    // The core says what the tool takes.
                    (None, _) => drop(typed.given.insert(name.to_owned(), value.into())),
                }
            }
        }
    }
    for (name, texts) in values {
        if let Some(arg) = spec.args.iter().find(|arg| arg.name == name) {
            typed.given.insert(name.to_owned(), from_typed(&arg.kind, &texts));
        }
    }
    Ok(typed)
}

fn usage(spec: &ToolSpec, problem: Text) -> Error {
    let name = spec.name;
    Error::invalid(
        problem,
        Text::new(
            format!("teseract {name} --help로 쓰는 법을 볼 수 있어요."),
            format!("See how it is used with teseract {name} --help."),
        ),
    )
}

/// The answer of the core, or its error. The outer error is one of our own.
fn ask(
    finder: &Finder,
    spec: &ToolSpec,
    typed: &Typed,
    yes: Option<&str>,
    lang: Language,
) -> Result<Result<Value, ErrorBody>, Error> {
    let body = Value::Object(typed.given.clone()).to_string();
    let called = typed.called.iter().map(|name| (AS_HEADER, name.as_str()));
    let headers: Vec<_> = called.chain(yes.map(|yes| (YES_HEADER, yes))).collect();
    if let Some(name) = &typed.called {
        // It goes into a line of its own, so it must not have more than one.
        teseract_core::AiName::new(name.as_str())?;
    }
    let path = format!("{CLI_PATH}{}", spec.name);
    let answer = finder
        .with_core(|| finder.find_or_start_ours(), |core| core.post(&path, &headers, body.as_bytes()))?;
    if answer.status == 200 {
        return serde_json::from_slice(&answer.body).map(Ok).map_err(Error::internal);
    }
    let error = serde_json::from_slice::<ErrorBody>(&answer.body);
    Ok(Err(error.unwrap_or_else(|_| Error::internal("an answer that cannot be read").body(lang))))
}

/// Writes the pictures of an answer into files and puts their paths into it. Never writes over a file.
fn save_pictures(answer: &mut Value, folder: Option<&Path>) -> Result<(), Error> {
    let Some(items) = answer.get_mut("items").and_then(Value::as_array_mut) else { return Ok(()) };
    let mut number = 1;
    for item in items {
        let Some(item) = item.as_object_mut() else { continue };
        let Some(png) = item.remove("png") else { continue };
        let png = png.as_str().and_then(|text| BASE64.decode(text).ok());
        let png = png.ok_or_else(|| Error::internal("a picture that cannot be read"))?;
        let folder =
            std::path::absolute(folder.unwrap_or_else(|| Path::new("."))).map_err(Error::internal)?;
        let failed = |error: std::io::Error| {
            let folder = folder.display();
            Error::invalid(
                Text::new(
                    format!("그림을 저장하지 못했어요 ({folder}: {error})."),
                    format!("The pictures could not be saved ({folder}: {error})."),
                ),
                Text::new(
                    "--out에 쓸 수 있는 폴더를 넣어 주세요.",
                    "Choose a folder with --out where files can be made.",
                ),
            )
        };
        fs::create_dir_all(&folder).map_err(failed)?;
        let path = loop {
            let path = folder.join(format!("preview-{number:03}.png"));
            number += 1;
            match fs::File::create_new(&path) {
                Ok(mut file) => {
                    std::io::Write::write_all(&mut file, &png).map_err(failed)?;
                    break path;
                }
                Err(error) if error.kind() == std::io::ErrorKind::AlreadyExists => {}
                Err(error) => return Err(failed(error)),
            }
        };
        item.insert("path".to_owned(), path.display().to_string().into());
    }
    Ok(())
}

/// With `--json` an error is an answer like any other. Otherwise it is for the person at the terminal.
fn show_error(error: &ErrorBody, json: bool) {
    if json {
        out::line(&serde_json::to_string_pretty(error).unwrap_or_default());
    } else {
        out::note(&format!("{}\n{}\n[{}]", error.message, error.hint, error.error));
    }
}

// Answers for people

/// An answer as indented lines: `name: value`, and a dash before each entry of a list.
fn readable(value: &Value, lang: Language) -> String {
    const NOTHING: Words = Words { ko: "없음", en: "nothing" };
    // The usual shape of a list. The page mark matters only if there is another page.
    if let Some(items) = value.get("items").and_then(Value::as_array) {
        let mut text = if items.is_empty() { NOTHING.get(lang).to_owned() } else { String::new() };
        write_list(&mut text, items, 0);
        for (name, value) in value.as_object().into_iter().flatten() {
            if name != "items" && !value.is_null() && *value != Value::Array(Vec::new()) {
                write_field(&mut text, name, value, 0);
            }
        }
        return text.trim_matches('\n').to_owned();
    }
    let mut text = String::new();
    match value {
        Value::Object(fields) => {
            fields.iter().for_each(|(name, value)| write_field(&mut text, name, value, 0))
        }
        other => text = plain(other),
    }
    text.trim_matches('\n').to_owned()
}

fn plain(value: &Value) -> String {
    match value {
        Value::String(text) => text.clone(),
        Value::Null => "-".to_owned(),
        other => other.to_string(),
    }
}

/// Values without parts, and short lists of them such as a position, fit on one line.
fn is_short(value: &Value) -> bool {
    match value {
        Value::Array(items) => {
            items.len() <= 4 && items.iter().all(|item| !item.is_object() && !item.is_array())
        }
        Value::Object(fields) => fields.is_empty(),
        _ => true,
    }
}

fn short(value: &Value) -> String {
    match value {
        Value::Array(items) if items.is_empty() => "-".to_owned(),
        Value::Array(items) => items.iter().map(plain).collect::<Vec<_>>().join(", "),
        Value::Object(_) => "-".to_owned(),
        other => plain(other),
    }
}

fn write_field(text: &mut String, name: &str, value: &Value, depth: usize) {
    let indent = "  ".repeat(depth);
    if is_short(value) {
        *text += &format!("{indent}{name}: {}\n", short(value));
        return;
    }
    *text += &format!("{indent}{name}:\n");
    match value {
        Value::Array(items) => write_list(text, items, depth + 1),
        Value::Object(fields) => {
            fields.iter().for_each(|(name, value)| write_field(text, name, value, depth + 1));
        }
        _ => {}
    }
}

fn write_list(text: &mut String, items: &[Value], depth: usize) {
    let indent = "  ".repeat(depth);
    for item in items {
        let mut inner = String::new();
        match item {
            Value::Object(fields) => {
                fields.iter().for_each(|(name, value)| write_field(&mut inner, name, value, depth + 1));
            }
            other => inner = format!("{indent}  {}\n", short(other)),
        }
        // The dash takes the place of the last indentation of the first line.
        *text += &format!("{indent}- {}", inner.get(indent.len() + 2..).unwrap_or_default());
    }
}

// Help

/// `teseract --help`
pub(crate) fn help(lang: Language) -> String {
    const BEFORE: Words = Words {
        ko: "\
쓰는 법: teseract <도구> --<인자> <값> …

마인크래프트를 녹화하고, 다시 보며 카메라를 짜고, 영상으로 내보낸다.
먼저 해 볼 것: teseract status

함께 쓰는 것
  --json          결과를 JSON으로 낸다
  --as <이름>     차례를 가질 때 쓸 이름. 기본은 cli
  --out <폴더>    그림을 저장할 폴더. 기본은 지금 폴더
  --data <폴더>   다른 Teseract 폴더를 쓴다
  --help          쓰는 법. 도구 이름 뒤에 붙이면 그 도구의 인자가 나온다
  --version       판

다른 명령
  mcp             AI 프로그램이 표준입출력으로 붙는 MCP 서버. 클로드 코드에서는:
                  claude mcp add teseract -- \"{program}\" mcp
  core            코어를 켠다. 필요할 때 저절로 켜지므로 직접 켤 일은 거의 없다

도구",
        en: "\
Usage: teseract <tool> --<argument> <value> …

Records Minecraft, directs a camera through the recording, and makes videos of it.
Try this first: teseract status

With every tool
  --json          print the result as JSON
  --as <name>     the name to have while it is your turn. cli by default
  --out <folder>  where to save pictures. The present folder by default
  --data <folder> use another Teseract folder
  --help          how to use it. Behind the name of a tool: its arguments
  --version       the version

Other commands
  mcp             an MCP server on the standard streams, for AI programs. In Claude Code:
                  claude mcp add teseract -- \"{program}\" mcp
  core            starts the core. It starts by itself when needed, so you rarely need this

Tools",
    };
    // With its whole path, because hardly anybody has it where the terminal finds it by its name.
    let program =
        std::env::current_exe().map_or_else(|_| "teseract".to_owned(), |path| path.display().to_string());
    let mut text = BEFORE.get(lang).replace("{program}", &program);
    let mut group = None;
    for spec in TOOLS.iter().filter(|spec| spec.surfaces.contains(&Surface::Cli)) {
        if group.replace(spec.group).is_some_and(|before| before != spec.group) {
            text.push('\n');
        }
        text += &format!("\n  {:<28}{}", spec.name, first_sentence(spec.description.get(lang)));
    }
    text
}

fn first_sentence(text: &str) -> &str {
    text.find(". ").and_then(|end| text.get(..=end)).unwrap_or(text)
}

/// `teseract <tool> --help`
fn help_for(spec: &ToolSpec, lang: Language) -> String {
    const USE: Words = Words { ko: "쓰는 법", en: "Usage" };
    const TURN: Words = Words {
        ko: "장면의 차례가 있어야 한다. 먼저: teseract turn_take --scene_id <장면>",
        en: "Needs the turn of the scene. First: teseract turn_take --scene_id <scene>",
    };
    const OPTIONAL: Words = Words { ko: "(없어도 됨) ", en: "(optional) " };
    let mut line = format!("{}: teseract {}", USE.get(lang), spec.name);
    for arg in spec.args {
        line +=
            &if arg.required { format!(" --{} <…>", arg.name) } else { format!(" [--{} <…>]", arg.name) };
    }
    let mut text = format!("{line}\n\n{}", spec.description.get(lang));
    if spec.needs_turn {
        text += &format!("\n{}", TURN.get(lang));
    }
    if !spec.args.is_empty() {
        text.push('\n');
    }
    for arg in spec.args {
        let optional = if arg.required { "" } else { OPTIONAL.get(lang) };
        text += &format!("\n  --{:<18}{optional}{}", arg.name, arg.description.get(lang));
        if let Some(shape) = shape(&arg.kind, lang) {
            text += &format!("\n  {:<20}{shape}", "");
        }
    }
    text
}

/// What to type for an argument whose shape is not clear from its description.
fn shape(kind: &teseract_core::ArgType, lang: Language) -> Option<String> {
    use teseract_core::ArgType as K;
    const MANY: Words = Words { ko: "여러 개는 1,2,3처럼", en: "Several like 1,2,3" };
    match kind {
        K::OneOf(names) => Some(names.join(" | ")),
        K::List(item) => match &**item {
            K::OneOf(names) => Some(format!("{} ({})", names.join(" | "), MANY.get(lang))),
            K::Json(_) => shape(item, lang),
            _ => Some(MANY.get(lang).to_owned()),
        },
        K::Json(schema) => {
            let schema = schema(lang);
            let object = |schema: &Value| -> Option<String> {
                let names: Vec<_> = schema.get("properties")?.as_object()?.keys().cloned().collect();
                Some(format!("JSON {{{}}}", names.join(", ")))
            };
            match schema.get("anyOf").and_then(Value::as_array) {
                Some(shapes) => {
                    let mut all: Vec<_> = shapes.iter().filter_map(object).collect();
                    all.push(Words { ko: "수 하나", en: "one number" }.get(lang).to_owned());
                    Some(all.join(" | "))
                }
                None => object(&schema),
            }
        }
        _ => None,
    }
}

pub(crate) fn version() -> String {
    format!("teseract {VERSION}")
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    fn typed(name: &str, words: &[&str]) -> Result<Typed, Error> {
        read(tool(name).unwrap(), &words.iter().map(|word| (*word).to_owned()).collect::<Vec<_>>())
    }

    #[test]
    fn options_and_arguments() {
        let all = typed(
            "preview_frames",
            &[
                "--scene_id",
                "a",
                "--t",
                "1",
                "--t=2,3",
                "--json",
                "--as",
                "하늘봇",
                "--out",
                "그림",
                "--width",
                "64",
            ],
        );
        let all = all.unwrap();
        assert_eq!(Value::Object(all.given), json!({"scene_id": "a", "t": [1, 2, 3], "width": 64}));
        assert!(all.json && !all.help);
        assert_eq!(all.called.as_deref(), Some("하늘봇"));
        assert_eq!(all.out, Some("그림".into()));
        assert_eq!(
            Value::Object(typed("camera_at", &["--scene-id", "a"]).unwrap().given),
            json!({"scene_id": "a"})
        );
        assert_eq!(Value::Object(typed("status", &["--oops", "1"]).unwrap().given), json!({"oops": "1"}));
        assert!(typed("status", &["oops"]).is_err());
        assert!(typed("scene_get", &["--scene_id"]).is_err());
        assert_eq!(typed("scene_set_range", &["--in_point", "-1"]).unwrap().given["in_point"], -1);
    }

    #[test]
    fn every_tool_has_help_in_both_languages() {
        for lang in [Language::Ko, Language::En] {
            let all = help(lang);
            for spec in TOOLS {
                assert!(all.contains(spec.name));
                let text = help_for(spec, lang);
                assert!(spec.args.iter().all(|arg| text.contains(&format!("--{}", arg.name))), "{text}");
            }
        }
    }

    #[test]
    fn answers_for_people() {
        let answer = json!({"items": [
            {"id": "a", "pos": [1.0, 2.0, 3.5], "turn": {"holder": "none", "since": null}},
            {"id": "b", "tracks": [{"kind": "fov"}, {"kind": "roll"}]},
        ], "next_cursor": null});
        assert_eq!(
            readable(&answer, Language::En),
            "- id: a\n  pos: 1.0, 2.0, 3.5\n  turn:\n    holder: none\n    since: -\n\
             - id: b\n  tracks:\n    - kind: fov\n    - kind: roll"
        );
        assert_eq!(readable(&json!({"items": [], "next_cursor": null}), Language::Ko), "없음");
        assert_eq!(readable(&json!({"a": true, "b": {}}), Language::Ko), "a: true\nb: -");
    }

    #[test]
    fn pictures_become_files_and_nothing_is_written_over() {
        let folder = tempfile::tempdir().unwrap();
        let answer = || json!({"items": [{"t": 1, "png": BASE64.encode("one")}, {"t": 2, "png": BASE64.encode("two")}]});
        for round in 0..2 {
            let mut answer = answer();
            save_pictures(&mut answer, Some(&folder.path().join("new"))).unwrap();
            let path = answer["items"][1]["path"].as_str().unwrap();
            assert!(path.ends_with(&format!("preview-{:03}.png", round * 2 + 2)), "{path}");
            assert_eq!(fs::read(path).unwrap(), b"two");
            assert!(answer["items"][0].get("png").is_none());
        }
    }
}
