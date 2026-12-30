//! Reads real recordings, which are not in the repository: they hold parts of Minecraft. `TESERACT_FLASHBACK` is a folder with some that we
//! made ourselves. Run with `--ignored --nocapture`.

#![allow(clippy::unwrap_used, clippy::print_stdout)]

use std::collections::BTreeMap;
use std::fs::File;
use std::time::Instant;

use teseract_import::{Flashback, Item};

#[test]
#[ignore = "needs recordings of our own that are not in the repository"]
fn real_recordings_can_be_read() {
    let folder = std::env::var("TESERACT_FLASHBACK").unwrap();
    for one in std::fs::read_dir(folder).unwrap() {
        let path = one.unwrap().path();
        if path.extension().is_none_or(|kind| kind != "zip") {
            continue;
        }
        let begun = Instant::now();
        let name = path.file_name().unwrap().to_string_lossy().into_owned();
        let file = match Flashback::open(File::open(&path).unwrap()) {
            Ok(file) => file,
            Err(trouble) => {
                println!("{name}: {trouble:?}");
                continue;
            }
        };
        let about = file.about().clone();
        let mut kinds: BTreeMap<String, (u64, usize)> = BTreeMap::new();
        let mut ticks = 0;
        let mut snapshots = Vec::new();
        let taken = file
            .read(
                tempfile::tempfile().unwrap(),
                || true,
                |item| {
                    let (kind, bytes) = match item {
                        Item::Begins { is_first } => {
                            snapshots.push((ticks, is_first));
                            return true;
                        }
                        Item::Begun => return true,
                        Item::Tick => {
                            ticks += 1;
                            return true;
                        }
                        Item::Configuration(bytes) => ("configuration", bytes),
                        Item::Packet(bytes) => ("packet", bytes),
                        Item::Action(name, bytes) => (name, bytes),
                    };
                    let count = kinds.entry(kind.to_owned()).or_default();
                    count.0 += 1;
                    count.1 += bytes.len();
                    true
                },
            )
            .unwrap();
        println!(
            "{name}: {about:?}\n  {taken:?}, snapshots {snapshots:?}, {:?}\n  {kinds:?}",
            begun.elapsed()
        );
        assert_eq!((taken.ticks, taken.damaged), (about.ticks, None));
    }
}
