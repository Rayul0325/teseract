//! How to start a game, remembered for each Minecraft version line and free of login data.

use std::collections::BTreeMap;
use std::fmt;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use teseract_core::{Error, Timestamp};
use teseract_link::{Graphics, Hello, LaunchProfile};

use crate::secrets::{has_signed_token, is_id, is_secret_name, looks_secret};

/// The option of the game that says how it draws.
pub(crate) const GRAPHICS: &str = "--graphicsBackend";

/// Minecraft versions that can play each other's recordings, such as `26.4` for `26.4.1`.
#[derive(Debug, Clone, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(transparent)]
pub struct VersionLine(String);

impl VersionLine {
    /// The first two numbers of a version. A version of another shape, such as `26w14a`, is a line of its own.
    pub fn of(mc_version: &str) -> Self {
        let numbers =
            mc_version.split(|c: char| !(c.is_ascii_digit() || c == '.')).next().unwrap_or_default();
        let mut parts = numbers.split('.').filter(|part| !part.is_empty());
        match (parts.next(), parts.next()) {
            (Some(first), Some(second)) => Self(format!("{first}.{second}")),
            _ => Self(mc_version.to_owned()),
        }
    }

    /// Such as `26.4`.
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Display for VersionLine {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

/// How to start a game of one version line. Only [`GameProfile::new`] makes one, and reading one from a file
/// cleans it again, so there is none with login data.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(from = "Saved")]
pub struct GameProfile {
    /// The version the user's game had, such as `26.4.1`.
    pub mc_version: String,
    /// The Java program.
    pub java: PathBuf,
    /// Options for Java that are needed to start. Nothing about memory, debugging or files to write.
    pub jvm_args: Vec<String>,
    /// The class path.
    pub class_path: Vec<PathBuf>,
    /// The class that starts the game.
    pub main_class: String,
    /// Options for the game.
    pub game_args: Vec<String>,
    /// The user's game folder. Only ever read.
    pub game_dir: PathBuf,
    /// When the user's game told it.
    pub told_at: Timestamp,
    /// When the user's game started, in milliseconds since 1970. 0 if it did not say.
    #[serde(default)]
    pub started_at: u64,
    /// A hidden game that drew with OpenGL broke. Until the user's game starts again, they draw with Vulkan: on a Mac,
    /// OpenGL with Sodium and Iris crashes inside Apple's driver when one world replaces another.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub(crate) opengl_broke: bool,
}

#[derive(Deserialize)]
struct Saved {
    mc_version: String,
    java: PathBuf,
    jvm_args: Vec<String>,
    class_path: Vec<PathBuf>,
    main_class: String,
    game_args: Vec<String>,
    game_dir: PathBuf,
    told_at: Timestamp,
    #[serde(default)]
    started_at: u64,
    #[serde(default)]
    opengl_broke: bool,
}

impl From<Saved> for GameProfile {
    fn from(saved: Saved) -> Self {
        let Saved {
            mc_version,
            java,
            jvm_args,
            class_path,
            main_class,
            game_args,
            game_dir,
            told_at,
            started_at,
            opengl_broke,
        } = saved;
        let told = LaunchProfile {
            java,
            jvm_args,
            class_path,
            main_class,
            game_args,
            game_dir,
            started_at,
            login_args_removed: 0,
        };
        Self { opengl_broke, ..Self::new(&mc_version, told, told_at) }
    }
}

impl GameProfile {
    /// Cleans what a game told about its start, whatever the mod did before.
    pub fn new(mc_version: &str, told: LaunchProfile, told_at: Timestamp) -> Self {
        let LaunchProfile { java, jvm_args, class_path, main_class, game_args, game_dir, started_at, .. } =
            told;
        // Secrets that are named somewhere may turn up again elsewhere without a name.
        let known = named_secrets(jvm_args.iter().chain(&game_args));
        let is_known = |arg: &String| known.iter().any(|secret| secret.is_in(arg));
        Self {
            mc_version: mc_version.to_owned(),
            java,
            jvm_args: clean_java_options(jvm_args).into_iter().filter(|arg| !is_known(arg)).collect(),
            class_path: class_path
                .into_iter()
                .filter(|entry| !entry.as_os_str().is_empty() && !has_signed_token(&entry.to_string_lossy()))
                .collect(),
            main_class,
            game_args: clean_game_options(game_args, &is_known),
            game_dir,
            told_at,
            started_at,
            opengl_broke: false,
        }
    }

    /// When the game started, for comparing. A missing time counts as the oldest, and so does one that has not
    /// come yet: the clock was wrong then, and such a profile would never be replaced.
    fn age(&self, now: Timestamp) -> u64 {
        let latest = now.unix_millis().saturating_add(60_000);
        if self.started_at <= latest { self.started_at } else { 0 }
    }

    /// Whether both start the same game in the same way.
    fn is_like(&self, other: &Self) -> bool {
        *self == Self { told_at: self.told_at, opengl_broke: self.opengl_broke, ..other.clone() }
    }

    /// How the user's game draws.
    pub(crate) fn graphics(&self) -> Option<Graphics> {
        match self.game_option(GRAPHICS)?.to_ascii_lowercase().as_str() {
            "vulkan" => Some(Graphics::Vulkan),
            "opengl" => Some(Graphics::Opengl),
            _ => None,
        }
    }

    /// How hidden games draw if nobody wants anything else.
    pub(crate) fn usual_graphics(&self) -> Option<Graphics> {
        if self.opengl_broke { Some(Graphics::Vulkan) } else { self.graphics() }
    }

    /// What is gone since the user last played, if anything. Then the user has to start the game once more.
    pub(crate) fn missing(&self) -> Option<&Path> {
        let gone = |path: &&Path| !path.exists();
        let first = [self.java.as_path(), self.game_dir.as_path()];
        first.into_iter().find(gone).or_else(|| {
            // Relative entries count from the folder the user's game ran in.
            self.class_path.iter().map(PathBuf::as_path).find(|entry| !self.game_dir.join(entry).exists())
        })
    }

    /// The value of `--name value`.
    pub(crate) fn game_option(&self, name: &str) -> Option<&str> {
        let at = self.game_args.iter().position(|arg| arg == name)?;
        self.game_args.get(at + 1).map(String::as_str)
    }
}

/// A value whose option said that it is secret.
struct NamedSecret {
    value: String,
    /// The name of a player may well be part of a folder name, so only the whole value counts.
    whole: bool,
}

impl NamedSecret {
    fn is_in(&self, arg: &str) -> bool {
        let value = arg.split_once('=').map_or(arg, |(_, value)| value);
        value == self.value || (!self.whole && self.value.len() >= 8 && arg.contains(&self.value))
    }
}

fn named_secrets<'a>(args: impl Iterator<Item = &'a String>) -> Vec<NamedSecret> {
    let mut found = Vec::new();
    // The option before, if its value comes next.
    let mut before = None;
    for arg in args {
        let (name, value) = match arg.split_once('=') {
            Some((name, value)) if name.starts_with('-') => (name, value),
            _ if arg.starts_with("--") => {
                before = Some(arg.as_str());
                continue;
            }
            _ => (before.take().unwrap_or_default(), arg.as_str()),
        };
        before = None;
        if is_secret_name(name) && value.len() >= 3 && !value.contains(['/', '\\']) {
            let whole = name.to_ascii_lowercase().ends_with("name");
            found.push(NamedSecret { value: value.to_owned(), whole });
        }
    }
    found
}

/// Options of Java with a value in the next argument. Java itself reports them joined by `=`.
const JAVA_PAIRS: &[&str] = &[
    "--add-opens",
    "--add-exports",
    "--add-reads",
    "--add-modules",
    "--enable-native-access",
    "--patch-module",
    "--limit-modules",
];
/// These have a place of their own, or name one for the user's game.
const JAVA_PAIRS_LEFT_OUT: &[&str] =
    &["-cp", "-classpath", "--class-path", "-p", "--module-path", "-jar", "--source"];

/// Keeps only what a game may need to start:
///
/// - properties (`-D`) without secrets
/// - `--add-opens` and others that open parts of Java
/// - the stack size, and `-XstartOnFirstThread` of the Mac
///
/// Everything else was for the user's own game: the size of its memory and how to tidy it (`-Xmx`, `-XX:…`), names in
/// the Dock, files to write logs to, debuggers that listen on a port, and agents that launchers add.
fn clean_java_options(args: Vec<String>) -> Vec<String> {
    let mut kept = Vec::with_capacity(args.len());
    let mut args = args.into_iter();
    while let Some(arg) = args.next() {
        if JAVA_PAIRS_LEFT_OUT.contains(&arg.as_str()) {
            args.next();
        } else if JAVA_PAIRS.contains(&arg.as_str()) {
            if let Some(value) = args.next() {
                kept.push(format!("{arg}={value}"));
            }
        } else if let Some(property) = arg.strip_prefix("-D") {
            let (name, value) = property.split_once('=').unwrap_or((property, ""));
            // Listens on a port that the user's game has already.
            let listens = name.starts_with("com.sun.management.");
            // Settings of our own mod for that one start.
            let ours = name.starts_with("teseract.");
            // Writes a log where the user's game writes one.
            let logs = name == "fabric.log.file";
            if !is_secret_name(name)
                && !tells_about_the_player(name)
                && !listens
                && !ours
                && !logs
                && !is_secret_value(value)
            {
                kept.push(arg);
            }
        } else if (arg.starts_with("--") && !looks_secret(&arg, true) && !is_secret_name(&arg))
            || arg.starts_with("-Xss")
            || arg == "-XstartOnFirstThread"
        {
            kept.push(arg);
        }
    }
    kept
}

fn is_secret_value(value: &str) -> bool {
    let is_path = value.contains(['/', '\\']);
    (!is_path && is_id(value)) || looks_secret(value, is_path)
}

/// Launchers tell about themselves and the player in properties that no game needs to start.
fn tells_about_the_player(property: &str) -> bool {
    let name = property.to_ascii_lowercase();
    let words = ["launcher", "prism", "multimc", "modrinth", "curseforge", "player", "nick", "gamertag"];
    // `user.language`, `user.home` and the like are Java's own.
    let is_user = !name.starts_with("user.") && name.split(['.', '_', '-']).any(|part| part == "user");
    is_user || words.iter().any(|word| name.contains(word))
}

/// The options of the game that a background game may get. All others stay behind: launchers can put the name
/// of the player under any option, and once its login options are gone nobody can tell that it is one.
const GAME_OPTIONS: &[&str] = &[
    "version",
    "assetsdir",
    "assetindex",
    "resourcepackdir",
    "graphicsbackend",
    "demo",
    "offlinedevelopermode",
];
/// Options of the mod loader.
const LOADER_OPTIONS: &str = "fabric.";

/// Keeps the options above if their values are harmless, as `--name` and `value`.
fn clean_game_options(args: Vec<String>, is_known: &impl Fn(&String) -> bool) -> Vec<String> {
    let mut kept = Vec::with_capacity(args.len());
    let mut args = args.into_iter().peekable();
    while let Some(arg) = args.next() {
        // Words that belong to no option go: very old launchers put the name of the player and the token there.
        let Some(option) = arg.strip_prefix("--") else { continue };
        let (name, value) = match option.split_once('=') {
            Some((name, value)) => (name.to_owned(), Some(value.to_owned())),
            None => (option.to_owned(), args.next_if(|value| !value.starts_with("--"))),
        };
        let lower = name.to_ascii_lowercase();
        let is_allowed = GAME_OPTIONS.contains(&lower.as_str())
            || (lower.starts_with(LOADER_OPTIONS)
                && !is_secret_name(&name)
                && !tells_about_the_player(&name));
        if is_allowed && !value.as_ref().is_some_and(|value| is_secret_value(value) || is_known(value)) {
            kept.push(format!("--{name}"));
            kept.extend(value);
        }
    }
    kept
}

/// The most recent profile of each version line: the file `game-profiles.json`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct GameProfiles {
    /// Goes up when the shape of the file changes.
    format: u32,
    lines: BTreeMap<VersionLine, GameProfile>,
}

impl Default for GameProfiles {
    fn default() -> Self {
        Self { format: Self::FORMAT, lines: BTreeMap::new() }
    }
}

impl GameProfiles {
    const FORMAT: u32 = 1;

    /// Reads what [`serde_json`] gave. Anything unreadable counts as empty: the next start of the user's
    /// game fills it again.
    pub(crate) fn read(value: serde_json::Value) -> Self {
        serde_json::from_value(value)
            .ok()
            .filter(|profiles: &Self| profiles.format == Self::FORMAT)
            .unwrap_or_default()
    }

    /// Takes in what a game of the user told. Of several games of one line, the one that started last counts: after a
    /// restart of the core all of them tell it again, in any order. Gives the line if something changed.
    pub fn remember(&mut self, hello: &Hello, told: LaunchProfile) -> Option<VersionLine> {
        let line = VersionLine::of(&hello.mc_version);
        let now = Timestamp::now();
        let mut new = GameProfile::new(&hello.mc_version, told, now);
        if let Some(old) = self.lines.get(&line) {
            let is_older = new.age(now) < old.age(now) && old.missing().is_none();
            let is_same = new.age(now) > 0 && new.is_like(old);
            if is_older || is_same {
                return None;
            }
            // Still the same start of the game, although it tells something else now.
            new.opengl_broke = old.opengl_broke && new.age(now) > 0 && new.started_at == old.started_at;
        }
        self.lines.insert(line.clone(), new);
        Some(line)
    }

    /// Hidden games of this line draw with Vulkan from now on. False if they do already.
    pub(crate) fn give_up_opengl(&mut self, line: &VersionLine) -> bool {
        self.lines.get_mut(line).is_some_and(|profile| !std::mem::replace(&mut profile.opengl_broke, true))
    }

    /// The profile of a line.
    pub fn get(&self, line: &VersionLine) -> Option<&GameProfile> {
        self.lines.get(line)
    }

    /// Which line can play a recording of this version. Lines whose game is gone from the disk do not count.
    ///
    /// - `no_game_profile`: the user has not started any game with Teseract yet, or not since it was updated
    /// - `version_mismatch`: only games of other versions
    pub fn line_for(&self, mc_version: &str) -> Result<VersionLine, Error> {
        let line = VersionLine::of(mc_version);
        match self.lines.get(&line) {
            Some(profile) if profile.missing().is_none() => Ok(line),
            None if self.lines.values().any(|profile| profile.missing().is_none()) => {
                Err(Error::VersionMismatch { recorded: mc_version.to_owned(), needed: line.0 })
            }
            _ => Err(Error::NoGameProfile),
        }
    }
}
