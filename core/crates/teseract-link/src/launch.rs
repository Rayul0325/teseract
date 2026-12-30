//! How a game was started, so that the core can start another one like it. Never with login data.

use std::path::PathBuf;

use serde::{Deserialize, Serialize};

/// How the user's game was started. The mod leaves login data out. Reading one leaves it out once more, so
/// no part of the core ever sees it, even if a mod makes a mistake.
#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(from = "AsSent")]
pub struct LaunchProfile {
    /// The Java program.
    pub java: PathBuf,
    /// Options for Java itself, without the class path.
    pub jvm_args: Vec<String>,
    /// The class path, one entry each.
    pub class_path: Vec<PathBuf>,
    /// The class that starts the game.
    pub main_class: String,
    /// Options for the game.
    pub game_args: Vec<String>,
    /// The user's game folder.
    pub game_dir: PathBuf,
    /// When this game was started, in milliseconds since 1970. Every game tells its profile again after a break, so
    /// the last one that arrives is not always the newest.
    #[serde(default)]
    pub started_at: u64,
    /// How many options with login data were still there and had to be removed. Should be 0.
    #[serde(default)]
    pub login_args_removed: u32,
}

#[derive(Deserialize)]
struct AsSent {
    java: PathBuf,
    jvm_args: Vec<String>,
    class_path: Vec<PathBuf>,
    main_class: String,
    game_args: Vec<String>,
    game_dir: PathBuf,
    #[serde(default)]
    started_at: u64,
    #[serde(default)]
    login_args_removed: u32,
}

impl From<AsSent> for LaunchProfile {
    fn from(sent: AsSent) -> Self {
        let mut secrets = Vec::new();
        let (jvm_args, from_jvm) = without_login(sent.jvm_args, &mut secrets);
        let (game_args, from_game) = without_login(sent.game_args, &mut secrets);
        // Only now all of them are known: one may be repeated anywhere, under any name.
        let (jvm_args, again_jvm) = without_repeated(jvm_args, &secrets);
        let (game_args, again_game) = without_repeated(game_args, &secrets);
        let removed = [from_jvm, from_game, again_jvm, again_game];
        Self {
            java: sent.java,
            jvm_args,
            class_path: sent.class_path,
            main_class: sent.main_class,
            game_args,
            game_dir: sent.game_dir,
            started_at: sent.started_at,
            login_args_removed: removed.into_iter().fold(sent.login_args_removed, u32::saturating_add),
        }
    }
}

/// Options of the game that say who is playing.
const LOGIN_OPTIONS: &[&str] =
    &["username", "uuid", "xuid", "clientid", "usertype", "userproperties", "profileproperties"];
/// Any option with one of these in its name. Minecraft calls the password of a proxy `--proxyPass`.
const SECRET_WORDS: &[&str] =
    &["token", "password", "secret", "credential", "session", "proxyuser", "proxypass"];

/// Removes `--name value`, `--name=value` and `-Dname=value` for every name above. The values go into `secrets`.
fn without_login(args: Vec<String>, secrets: &mut Vec<String>) -> (Vec<String>, u32) {
    let mut kept = Vec::with_capacity(args.len());
    let mut removed = 0;
    let mut args = args.into_iter().peekable();
    while let Some(arg) = args.next() {
        let name = arg.split('=').next().unwrap_or_default().to_ascii_lowercase();
        let is_login = name.strip_prefix("--").is_some_and(|name| LOGIN_OPTIONS.contains(&name))
            || (name.starts_with('-') && SECRET_WORDS.iter().any(|word| name.contains(word)));
        if !is_login {
            kept.push(arg);
            continue;
        }
        removed += 1;
        if let Some((_, value)) = arg.split_once('=') {
            secrets.push(value.to_owned());
        } else if arg.starts_with("--") {
            secrets.extend(args.next_if(|value| !value.starts_with("--")));
        }
    }
    (kept, removed)
}

/// Removes options that repeat one of the secrets, such as `--nick Steve` after `--username Steve`.
fn without_repeated(args: Vec<String>, secrets: &[String]) -> (Vec<String>, u32) {
    let mut kept: Vec<String> = Vec::with_capacity(args.len());
    let mut removed = 0;
    for arg in args {
        let value = match arg.split_once('=') {
            Some((name, value)) if name.starts_with('-') => value,
            _ => &arg,
        };
        if arg.starts_with("--") && !arg.contains('=') || !secrets.iter().any(|secret| repeats(value, secret))
        {
            kept.push(arg);
            continue;
        }
        removed += 1;
        // The value of an option goes together with its name.
        if !arg.starts_with('-')
            && kept.last().is_some_and(|name| name.starts_with("--") && !name.contains('='))
        {
            kept.pop();
        }
    }
    (kept, removed)
}

/// Whether the secret is in the value as a word of its own, or anywhere if it is long. A path is not searched for
/// words: the name of the player may be that of a folder too.
fn repeats(value: &str, secret: &str) -> bool {
    if secret.len() < 3 {
        return false;
    }
    let is_path = value.contains(['/', '\\']);
    let is_letter = |c: char| c.is_alphanumeric() || c == '_';
    let as_word = |at: usize| {
        let before = value.get(..at).and_then(|text| text.chars().next_back());
        let after = value.get(at + secret.len()..).and_then(|text| text.chars().next());
        !before.is_some_and(is_letter) && !after.is_some_and(is_letter)
    };
    value == secret
        || (secret.len() >= 20 && value.contains(secret))
        || (!is_path && value.match_indices(secret).any(|(at, _)| as_word(at)))
}
