//! Which mods of the user a background game goes without.

use std::collections::HashSet;
use std::ffi::OsString;
use std::fs::{self, File};
use std::io::{Cursor, Read, Seek};
use std::path::Path;

use serde_json::Value;

use crate::jar::Jar;

/// Mods that act in the name of the user towards others, by their id.
///
/// A background game has no login, so everything that needs one is harmless: servers, friends, cosmetics. These here work
/// without it, through Discord on this computer or with a login of their own. With them, the friends of the
/// user would see a game that the user does not play, or a bot would speak twice.
///
/// Only add a mod if that is what it is for. Never add one that changes what the game looks like: the
/// pictures would differ from what the user sees. A mod that others need stays in any case, see [`left_out`].
const LEFT_OUT: &[(&str, &[&str])] = &[
    (
        "shows on Discord what the user plays",
        &[
            "sdrp",
            "simplerpc",
            "simple-rpc",
            "craftpresence",
            "phases-discord-rich-presence",
            "basicdiscordrichpresence",
            "discordrpc",
            "vanillarpc",
            "skyblockrpc",
        ],
    ),
    (
        "joins the chat of a stream with the user's account",
        &[
            "twitchchat",
            "twitchchatbridge",
            "twitchchatreader",
            "ingamestreamchat",
            "take-your-stream-chat",
            "take-your-minestream",
        ],
    ),
    ("passes chat on to Discord", &["discord_chat_mod", "discord-mc-chat", "dcintegration-fabric", "d4f"]),
];

const ABOUT: &str = "fabric.mod.json";
/// Mods in mods in mods. Real ones have two or three levels.
const DEEPEST: u32 = 5;
const LARGEST_ABOUT: u32 = 1 << 20;
const LARGEST_INNER: u32 = 64 << 20;

/// What a jar, with the mods inside it, offers and needs.
#[derive(Default)]
struct Contents {
    offers: HashSet<String>,
    needs: HashSet<String>,
}

/// The names of files in the folder of mods that a background game goes without: those above, unless a mod that
/// stays needs them or something inside them. A mod that cannot be read stays.
pub(crate) fn left_out(mods: &Path) -> HashSet<OsString> {
    let jars: Vec<OsString> =
        fs::read_dir(mods).into_iter().flatten().flatten().map(|entry| entry.file_name()).collect();
    let open = |name: &OsString| Jar::open(File::open(mods.join(name)).ok()?).ok();
    let is_listed = |name: &OsString| {
        let about = open(name).and_then(|mut jar| about(&mut jar));
        about.is_some_and(|about| ids(&about).any(|id| LEFT_OUT.iter().any(|(_, ids)| ids.contains(&id))))
    };
    let mut out: HashSet<OsString> = jars.iter().filter(|name| is_listed(name)).cloned().collect();
    if out.is_empty() {
        return out;
    }
    let contents: Vec<(&OsString, Contents)> = jars
        .iter()
        .map(|name| {
            let mut contents = Contents::default();
            if let Some(mut jar) = open(name) {
                look_into(&mut jar, &mut contents, DEEPEST);
            }
            (name, contents)
        })
        .collect();
    // One that stays may need another one of them, so this goes on until nothing changes.
    loop {
        let staying =
            || contents.iter().filter(|(name, _)| !out.contains(*name)).map(|(_, contents)| contents);
        let there: HashSet<&String> = staying().flat_map(|contents| &contents.offers).collect();
        let missing: HashSet<&String> =
            staying().flat_map(|contents| &contents.needs).filter(|id| !there.contains(id)).collect();
        let needed = contents.iter().find(|(name, contents)| {
            out.contains(*name) && contents.offers.iter().any(|id| missing.contains(id))
        });
        let Some((name, _)) = needed else { return out };
        out.remove(*name);
    }
}

fn about(jar: &mut Jar<impl Read + Seek>) -> Option<Value> {
    let bytes = jar.read(ABOUT, LARGEST_ABOUT).ok()??;
    // Fabric is not strict about line breaks inside of texts.
    let text: String =
        String::from_utf8_lossy(&bytes).chars().map(|c| if c.is_control() { ' ' } else { c }).collect();
    serde_json::from_str(text.trim_start_matches('\u{feff}')).ok()
}

/// The id of the mod and other names it answers to.
fn ids(about: &Value) -> impl Iterator<Item = &str> {
    let others = about["provides"].as_array().into_iter().flatten();
    std::iter::once(&about["id"]).chain(others).filter_map(Value::as_str)
}

fn look_into(jar: &mut Jar<impl Read + Seek>, contents: &mut Contents, levels: u32) {
    let Some(about) = about(jar) else { return };
    contents.offers.extend(ids(&about).map(str::to_owned));
    contents.needs.extend(about["depends"].as_object().into_iter().flatten().map(|(id, _)| id.clone()));
    if levels == 0 {
        return;
    }
    for inner in about["jars"].as_array().into_iter().flatten() {
        let bytes = inner["file"].as_str().and_then(|file| jar.read(file, LARGEST_INNER).ok()?);
        if let Some(mut inner) = bytes.and_then(|bytes| Jar::open(Cursor::new(bytes)).ok()) {
            look_into(&mut inner, contents, levels - 1);
        }
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    /// A jar as Java's tools make it, with packed files.
    fn jar(files: &[(&str, Vec<u8>)]) -> Vec<u8> {
        let (mut all, mut list) = (Vec::new(), Vec::new());
        let two = |number: usize| (number as u16).to_le_bytes();
        let four = |number: usize| (number as u32).to_le_bytes();
        for (name, bytes) in files {
            let packed = miniz_oxide::deflate::compress_to_vec(bytes, 6);
            let at = all.len();
            let mut common = Vec::new();
            common.extend([0, 0, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
            common.extend(four(packed.len()));
            common.extend(four(bytes.len()));
            common.extend(two(name.len()));
            all.extend(FILE_START);
            all.extend(&common);
            all.extend(two(3));
            all.extend(name.as_bytes());
            all.extend([7; 3]);
            all.extend(&packed);
            list.extend(ENTRY_START);
            list.extend(&common);
            list.extend([0; 12]);
            list.extend(four(at));
            list.extend(name.as_bytes());
        }
        let start = all.len();
        all.extend(&list);
        all.extend(b"PK\x05\x06\0\0\0\0");
        all.extend([two(files.len()), two(files.len())].concat());
        all.extend([four(list.len()), four(start)].concat());
        all.extend(two(6));
        all.extend(b"remark");
        all
    }
    const FILE_START: &[u8] = b"PK\x03\x04\x14\0";
    const ENTRY_START: &[u8] = b"PK\x01\x02\x14\0\x14\0";

    fn a_mod(id: &str, needs: &[&str], inside: &[Vec<u8>]) -> Vec<u8> {
        let depends: serde_json::Map<String, Value> =
            needs.iter().map(|id| ((*id).to_owned(), "*".into())).collect();
        let jars: Vec<Value> =
            (0..inside.len()).map(|n| json!({"file": format!("META-INF/jars/{n}.jar")})).collect();
        let about = json!({"schemaVersion": 1, "id": id, "depends": depends, "jars": jars});
        let mut files = vec![("a.class", vec![1; 3000]), (ABOUT, about.to_string().into_bytes())];
        let names: Vec<String> = (0..inside.len()).map(|n| format!("META-INF/jars/{n}.jar")).collect();
        files.extend(names.iter().map(String::as_str).zip(inside.iter().cloned()));
        jar(&files)
    }

    fn out(mods: &[(&str, Vec<u8>)]) -> Vec<String> {
        let folder = tempfile::tempdir().unwrap();
        for (name, bytes) in mods {
            fs::write(folder.path().join(name), bytes).unwrap();
        }
        let mut names: Vec<String> =
            left_out(folder.path()).into_iter().map(|name| name.into_string().unwrap()).collect();
        names.sort();
        names
    }

    #[test]
    fn mods_that_speak_for_the_user_stay_behind() {
        let mods = [
            ("whatever name.jar", a_mod("craftpresence", &["unilib"], &[])),
            ("unilib.jar", a_mod("unilib", &[], &[])),
            ("sodium.jar", a_mod("sodium", &["fabricloader"], &[])),
            ("craftpresence-but-not-really.jar", a_mod("shiny", &[], &[])),
            ("broken.jar", b"not a jar".to_vec()),
            ("empty.jar", Vec::new()),
            ("twitch.jar", a_mod("twitchchat", &["craftpresence"], &[])),
        ];
        // The second one needs the first, but goes too.
        assert_eq!(out(&mods), ["twitch.jar", "whatever name.jar"]);
        assert_eq!(out(&mods[1..6]), [""; 0]);
    }

    #[test]
    fn a_mod_that_others_need_stays() {
        let needs_it = a_mod("pack", &["discordrpc"], &[]);
        assert_eq!(out(&[("a.jar", a_mod("discordrpc", &[], &[])), ("b.jar", needs_it.clone())]), [""; 0]);
        // Deep inside, on both sides.
        let library = a_mod("library", &[], &[]);
        let carries = a_mod("sdrp", &["simplerpc"], &[a_mod("middle", &[], std::slice::from_ref(&library))]);
        let wants = a_mod("shaders", &[], &[a_mod("inner", &["library"], &[])]);
        let other = a_mod("simplerpc", &[], &[]);
        let mods = [("a.jar", carries), ("b.jar", wants), ("c.jar", other)];
        assert_eq!(out(&mods), [""; 0]);
        // Somebody else has the library too.
        let mods = [mods.to_vec(), vec![("d.jar", library)]].concat();
        assert_eq!(out(&mods), ["a.jar", "c.jar"]);
    }

    #[test]
    fn damaged_jars_are_no_problem() {
        let whole = a_mod("sdrp", &[], &[a_mod("inner", &[], &[])]);
        for at in 0..whole.len() {
            let mut damaged = whole.clone();
            damaged[at] ^= 0xff;
            damaged.truncate(whole.len() - at % 7);
            let mut contents = Contents::default();
            if let Ok(mut jar) = Jar::open(Cursor::new(damaged)) {
                look_into(&mut jar, &mut contents, DEEPEST);
            }
        }
    }

    #[test]
    fn no_mod_is_named_twice() {
        let all: Vec<&str> = LEFT_OUT.iter().flat_map(|(_, ids)| ids.iter().copied()).collect();
        assert_eq!(all.iter().collect::<HashSet<_>>().len(), all.len());
    }
}
