//! Bringing in recordings of other mods, with a pretend hidden game. What a real game makes of them is tested in the mod.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;
#[path = "../../teseract-import/tests/common/mod.rs"]
mod files;

use std::fs;
use std::path::{Path, PathBuf};

use common::*;
use serde_json::{Value, json};

/// A core that knows how to start hidden games, and a file beside its folder.
fn begin(manners: Value, file: &[u8]) -> (Space, PathBuf) {
    let space = Space::new();
    space.manners(manners);
    space.start();
    drop(space.game());
    let path = space.path().join("my trip.zip");
    fs::write(&path, file).unwrap();
    (space, path)
}

fn import(space: &Space, path: &Path) -> String {
    let begun = space.ok("ai", "recording_import", json!({ "path": path }));
    assert_eq!(begun["file_name"], "my trip.zip");
    begun["recording_id"].as_str().unwrap().to_owned()
}

fn wait(space: &Space, id: &str, state: &str) -> Value {
    wait_for(&format!("the import to be {state}"), || {
        let import = space.ok("ai", "import_status", json!({ "recording_id": id }));
        assert!(import["state"] != "failed" || state == "failed", "{import}\n{}", space.log());
        (import["state"] == state).then_some(import)
    })
}

/// What lies in the folder of the recordings, whoever may see it.
fn there(space: &Space) -> Vec<String> {
    let all = fs::read_dir(space.data.join("recordings")).unwrap();
    all.map(|one| one.unwrap().file_name().into_string().unwrap()).collect()
}

/// Files beside those that a core always has.
fn leftovers(space: &Space) -> Vec<String> {
    let all = fs::read_dir(&space.data).unwrap();
    all.map(|one| one.unwrap().file_name().into_string().unwrap())
        .filter(|name| name.starts_with(".tmp-"))
        .collect()
}

#[test]
fn a_recording_of_another_mod_becomes_one_of_ours() {
    let file = files::long(230, 3000);
    let (space, path) = begin(json!({}), &file);
    let id = import(&space, &path);
    let done = wait(&space, &id, "done");
    assert_eq!(
        (&done["progress"], &done["without"], &done["requested_by"]),
        (&json!(1.0), &json!([]), &json!("ai:ai"))
    );
    let info = space.ok("ai", "recording_info", json!({ "recording_id": id }));
    assert_eq!(
        (&info["name"], &info["state"], &info["duration_ticks"]),
        (&json!("long trip"), &json!("finished"), &json!(230))
    );
    let from = &info["imported_from"];
    assert_eq!((&from["format"], &from["file_name"]), (&json!("flashback"), &json!("my trip.zip")));
    assert_eq!(from["sha256"].as_str().unwrap().len(), 64);
    // It names no world, so it was a server.
    assert_eq!(info["world_kind"], "multiplayer");
    let markers: Vec<_> = info["markers"].as_array().unwrap().iter().collect();
    assert_eq!(markers.len(), 2, "{info}");
    assert_eq!(
        (&markers[0]["tick"], &markers[0]["label"], &markers[0]["color"]),
        (&json!(3), &json!("Changed Dimension"), &json!("#aa00aa"))
    );
    assert_eq!((&markers[1]["tick"], markers[1].get("label")), (&json!(200), None));
    // Everything arrived, and the summary can be asked.
    let size = fs::metadata(space.data.join("recordings").join(&id).join("game.tsr")).unwrap().len();
    assert!(size > 0);
    space.ok("ai", "summary_at", json!({ "recording_id": id, "tick": 229 }));
    assert_eq!((there(&space), leftovers(&space)), (vec![id], vec![]));
    // The original is as it was.
    assert_eq!(fs::read(&path).unwrap(), file);
}

#[test]
fn whatever_goes_wrong_leaves_nothing_behind() {
    // Called off in the middle.
    let (space, path) = begin(json!({ "import_ms": 300 }), &files::long(4000, 100));
    let id = import(&space, &path);
    wait_for("some progress", || {
        let import = space.ok("ai", "import_status", json!({ "recording_id": id }));
        import["progress"].as_f64().filter(|progress| *progress > 0.0)
    });
    // Nobody sees it yet.
    assert_eq!(space.ok("ai", "recordings_list", json!({}))["items"], json!([]));
    assert_eq!(there(&space).len(), 1);
    space.ok("ai", "import_cancel", json!({ "recording_id": id }));
    let cancelled = wait(&space, &id, "cancelled");
    // What was still on its way is no failure, and nobody writes a line for each of it.
    assert_eq!(cancelled.get("error"), None, "{cancelled}");
    assert!(!space.log().contains("nobody asked for") && !space.log().contains("failed"), "{}", space.log());
    assert_eq!((there(&space), leftovers(&space)), (vec![], vec![]));
    assert_eq!(space.fails("ai", "recording_info", json!({ "recording_id": id })), "not_found");

    // The game says no, and the game breaks.
    for manners in [json!({ "import_fails": true }), json!({ "import_breaks": true })] {
        let (space, path) = begin(manners, &files::long(4000, 100));
        let id = import(&space, &path);
        let failed = wait(&space, &id, "failed");
        assert!(failed["error"]["message"].as_str().is_some_and(|text| !text.is_empty()), "{failed}");
        assert_eq!((there(&space), leftovers(&space)), (vec![], vec![]), "{failed}");
    }

    // The core dies.
    let (space, path) = begin(json!({ "import_ms": 300 }), &files::long(4000, 100));
    import(&space, &path);
    wait_for("the import to begin", || (!there(&space).is_empty()).then_some(()));
    space.kill();
    assert_eq!(there(&space).len(), 1);
    space.start();
    assert_eq!((there(&space), leftovers(&space)), (vec![], vec![]));
}

#[test]
fn files_that_cannot_be_brought_in_are_refused_at_once() {
    let (space, path) = begin(json!({}), b"a text");
    let refused = |path: &Path| space.fails("ai", "recording_import", json!({ "path": path }));
    assert_eq!(refused(&path), "invalid_argument");
    assert_eq!(refused(&space.path().join("not there.zip")), "invalid_argument");
    // A folder, and what only a shell would understand.
    assert_eq!(refused(space.path()), "invalid_argument");
    assert_eq!(refused(Path::new("trip.zip")), "invalid_argument");
    let away: &[&str] = if cfg!(windows) {
        &[r"\\server\share\a.zip", r"\\.\pipe\a", r"\\?\UNC\server\share\a.zip"]
    } else {
        &["/net/server/a.zip", "/dev/zero", "/tmp/../net/server/a.zip"]
    };
    for path in away {
        assert_eq!(refused(Path::new(path)), "invalid_argument", "{path}");
    }
    #[cfg(unix)]
    {
        let link = space.path().join("link.zip");
        std::os::unix::fs::symlink("/dev/zero", &link).unwrap();
        assert_eq!(refused(&link), "invalid_argument");
    }
    let other = files::zip(&[files::about(777, r#""c0.flashback":{}"#)]);
    fs::write(&path, other).unwrap();
    assert_eq!(refused(&path), "unsupported");
    assert_eq!(space.ok("ai", "import_status", json!({}))["items"], json!([]));
    assert_eq!(there(&space), Vec::<String>::new());
}

/// The disk of a real computer cannot be filled here, so what has to stay free grows instead.
#[test]
fn a_disk_that_gets_short_ends_it_and_nothing_is_left() {
    let (space, path) = begin(json!({ "import_ms": 300 }), &files::long(4000, 100));
    let id = import(&space, &path);
    wait_for("some progress", || {
        let import = space.ok("ai", "import_status", json!({ "recording_id": id }));
        import["progress"].as_f64().filter(|progress| *progress > 0.0)
    });
    let settings = space.data.join("settings.toml");
    let text = fs::read_to_string(&settings).unwrap();
    fs::write(&settings, text.replace("[advanced]", "[advanced]\nimport_spare_mb = 4000000000")).unwrap();
    let failed = wait(&space, &id, "failed");
    assert_eq!(failed["error"]["error"], "disk_full", "{failed}");
    assert_eq!((there(&space), leftovers(&space)), (vec![], vec![]));
    // The next one is not even begun, and the file is as it was.
    assert_eq!(space.fails("ai", "recording_import", json!({ "path": path })), "disk_full");
    assert_eq!(there(&space), Vec::<String>::new());
    assert_eq!(fs::read(&path).unwrap(), files::long(4000, 100));
}

#[test]
fn damage_that_shows_later_is_not_blamed_on_the_program() {
    let mut pieces = files::usual(false);
    // Good up to its first land, which is not there.
    pieces[2].bytes = files::piece(&[files::action(files::LAND, &[9])], &[files::action(files::TICK, b"")]);
    let (space, path) = begin(json!({}), &files::zip(&pieces));
    let id = import(&space, &path);
    let failed = wait(&space, &id, "failed");
    assert_eq!(failed["error"]["error"], "invalid_argument", "{failed}");
    // What exactly is for the log.
    assert!(space.log().contains("a piece of land is missing"), "{}", space.log());
    assert!(!failed.to_string().contains("a piece of land"), "{failed}");
    assert_eq!((there(&space), leftovers(&space)), (vec![], vec![]));
}

#[test]
fn a_file_that_breaks_off_keeps_what_came_before() {
    let mut pieces = files::usual(false);
    let whole = files::piece(&[], &[files::action(files::TICK, b"").repeat(50)]);
    pieces[3].bytes = [whole, vec![9, 9, 9, 9, 9]].concat();
    let (space, path) = begin(json!({}), &files::zip(&pieces));
    let id = import(&space, &path);
    let done = wait(&space, &id, "done");
    assert_eq!((&done["without"][0]["what"], &done["without"][0]["count"]), (&json!("end"), &json!(52)));
    let info = space.ok("ai", "recording_info", json!({ "recording_id": id }));
    assert_eq!(
        (&info["duration_ticks"], &info["imported_from"]["without"][0]["what"]),
        (&json!(52), &json!("end"))
    );
}
