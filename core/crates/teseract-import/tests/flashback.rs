//! Every file in here is made by this code. None holds a part of Flashback or Minecraft.

#![allow(clippy::unwrap_used)]

mod common;

use std::io::Cursor;

use common::*;
use proptest::prelude::*;
use teseract_import::{Flashback, Item, Taken, Trouble};

/// What comes out, one word for each thing.
fn read(file: Vec<u8>) -> Result<(Vec<String>, Taken), Trouble> {
    let mut all = Vec::new();
    let text = |bytes: &[u8]| String::from_utf8_lossy(bytes).into_owned();
    let taken = Flashback::open(Cursor::new(file))?.read(
        tempfile::tempfile().unwrap(),
        || true,
        |item| {
            all.push(match item {
                Item::Begins { is_first } => format!("begins {is_first}"),
                Item::Begun => "begun".to_owned(),
                Item::Configuration(bytes) => format!("c {}", text(bytes)),
                Item::Packet(bytes) => format!("p {}", text(bytes)),
                Item::Action(name, bytes) => format!("{} {}", name.rsplit('/').next().unwrap(), text(bytes)),
                Item::Tick => "tick".to_owned(),
            });
            true
        },
    )?;
    Ok((all, taken))
}

fn words(file: &[Entry]) -> (Vec<String>, Taken) {
    read(zip(file)).unwrap()
}

#[test]
fn everything_comes_in_order() {
    let (all, taken) = words(&usual(false));
    assert_eq!(
        all,
        [
            "begins true",
            "c names",
            "p login",
            "p meadow",
            "move_entities here",
            "begun",
            "p one",
            "tick",
            "something_new ?",
            "p desert",
            "tick",
            // The state of the second piece is what the first one led to.
            "p three",
            "tick"
        ]
    );
    assert_eq!(taken, Taken { ticks: 3, damaged: None });
}

#[test]
fn after_a_cut_the_state_is_a_new_one() {
    let (all, _) = words(&usual(true));
    assert_eq!(
        all.get(11..),
        Some(&["begins false", "p again", "begun", "p three", "tick"].map(str::to_owned)[..])
    );
}

/// So it is after a pause.
#[test]
fn a_state_in_the_middle_of_the_ticks_is_a_new_one_too() {
    let mut file = usual(false);
    let state = [action(CONFIGURATION, b"names"), action(CONFIGURATION, b"more"), action(PACKET, b"login")];
    file[3].bytes =
        piece(&[], &[state.concat(), action(TICK, b""), action(PACKET, b"four"), action(TICK, b"")]);
    let (all, taken) = words(&file);
    let after = ["begins false", "c names", "c more", "p login", "begun", "tick", "p four", "tick"];
    assert_eq!((all.get(11..), taken.ticks), (Some(&after.map(str::to_owned)[..]), 4));
}

#[test]
fn it_says_what_it_is() {
    let file = Flashback::open(Cursor::new(zip(&usual(false)))).unwrap();
    let about = file.about();
    assert_eq!(about.name.as_deref(), Some("my trip"));
    assert_eq!((about.mc_version.as_str(), about.mod_version.as_deref()), ("26.4.1", Some("0.50.0")));
    assert_eq!((about.ticks, about.land_bytes, about.markers.len()), (3, 20, 0));
    let file = Flashback::open(Cursor::new(long(10, 1))).unwrap();
    let marks: Vec<_> =
        file.about().markers.iter().map(|one| (one.tick, one.label.as_deref(), one.color)).collect();
    // One without a tick is none.
    assert_eq!(
        marks,
        [(3, Some("Changed Dimension"), Some(0x00aa_00aa)), (200, None, None), (999_999, None, None)]
    );
}

#[test]
fn it_says_how_wide_the_land_is_before_it_is_read() {
    let mut file = usual(false);
    let place = action(LAND, &[0]);
    file[2].bytes = piece(&[place.repeat(30)], &[place, action(TICK, b"")]);
    let mut file = Flashback::open(Cursor::new(zip(&file))).unwrap();
    // The land after the snapshot does not count.
    assert_eq!(file.view_bytes(|| true).unwrap(), 30 * 45056);
    let ticks = file.read(tempfile::tempfile().unwrap(), || true, |_| true).unwrap().ticks;
    assert_eq!(ticks, 2);
}

/// Many names for the same bytes would let a small file fill the disk.
#[test]
fn a_small_file_cannot_fill_the_disk() {
    let mut file = usual(false);
    file.extend((1..40).map(|number| entry(&format!("level_chunk_caches/{number}"), land(&[&[0; 4000]]))));
    let good = zip(&file);
    assert!(Flashback::open(Cursor::new(good.clone())).is_ok());
    // All of them point at one that is larger than each of theirs.
    let large = zip(&[entry("level_chunk_caches/1", vec![0; 200_000])]);
    let size = u32::from_le_bytes(large[18..22].try_into().unwrap());
    let mut shared = good.clone();
    let mut from = 0;
    while let Some(at) =
        shared.get(from..).and_then(|rest| rest.windows(4).position(|four| four == b"PK\x01\x02"))
    {
        let at = from + at;
        shared[at + 20..at + 24].copy_from_slice(&(size.max(1000)).to_le_bytes());
        from = at + 46;
    }
    assert!(matches!(
        Flashback::open(Cursor::new(shared)),
        Err(Trouble::Damaged("entries lie on each other"))
    ));
    // Each is within its limit, and all together are not.
    let mut many = usual(false);
    many.extend((1..30).map(|number| Entry {
        says: Some(16 << 20),
        ..entry(&format!("level_chunk_caches/{number}"), vec![0; 100])
    }));
    assert!(matches!(Flashback::open(Cursor::new(zip(&many))), Err(Trouble::TooLarge("the land"))));
}

#[test]
fn nothing_is_unpacked_when_nobody_wants_it() {
    let file = Flashback::open(Cursor::new(zip(&usual(false)))).unwrap();
    let result = file.read(tempfile::tempfile().unwrap(), || false, |_| true);
    assert!(matches!(result, Err(Trouble::Stopped)));
}

#[test]
fn unpacked_entries_can_be_read_too() {
    let mut file = usual(false);
    file.iter_mut().for_each(|one| one.is_packed = false);
    assert_eq!(words(&file).1.ticks, 3);
}

#[test]
fn what_came_before_the_damage_is_kept() {
    let mut file = usual(false);
    // The second piece asks for land that is not there.
    file[3].bytes =
        piece(&[], &[action(PACKET, b"three"), action(TICK, b""), action(LAND, &[7]), action(TICK, b"")]);
    let (_, taken) = words(&file);
    assert_eq!(taken, Taken { ticks: 3, damaged: Some("a piece of land is missing") });
    file[3].bytes.truncate(150);
    assert_eq!(words(&file).1.ticks, 2);
}

#[test]
fn other_files_are_refused_in_words() {
    let mut other = usual(false);
    other[0] = about(777, r#""c9.flashback":{}"#);
    assert!(matches!(read(zip(&other)), Err(Trouble::Version(version)) if version == "26.4.1"));
    for file in [Vec::new(), b"a text".to_vec(), zip(&[]), zip(&[entry("metaData.json", b"{}".to_vec())])] {
        assert!(matches!(read(file), Err(Trouble::Stranger | Trouble::Damaged(_))));
    }
    assert_eq!(Trouble::Stranger.into_error().code(), teseract_core::ErrorCode::InvalidArgument);
}

#[test]
fn lies_about_sizes_are_noticed() {
    let refused = |change: &dyn Fn(&mut Vec<Entry>)| {
        let mut file = usual(false);
        change(&mut file);
        read(zip(&file)).unwrap_err()
    };
    // A bomb that says how large it is, and one that does not.
    let bomb = || entry("c9.flashback", vec![0; 64 << 20]);
    assert!(matches!(refused(&|file| file[2] = bomb()), Trouble::TooLarge(_)));
    assert!(matches!(refused(&|file| file[2] = Entry { says: Some(1000), ..bomb() }), Trouble::Damaged(_)));
    assert!(matches!(refused(&|file| file[2].says = Some(1 << 20)), Trouble::Damaged(_)));
    assert!(matches!(refused(&|file| file[2].says = Some(u32::MAX)), Trouble::TooLarge(_)));
    assert!(matches!(refused(&|file| file[2].flags = 1), Trouble::Damaged(_)));
    assert!(matches!(refused(&|file| file.push(entry("c9.flashback", vec![]))), Trouble::Damaged(_)));
    assert!(matches!(refused(&|file| file[2].name = "../c9.flashback".to_owned()), Trouble::Damaged(_)));
    // An action that says it has 2 GB.
    let huge = [piece(&[], &[]), vec![PACKET, 0x7f, 0xff, 0xff, 0xff]].concat();
    assert!(matches!(refused(&|file| file[2].bytes = huge.clone()), Trouble::Damaged(_)));
}

#[test]
fn it_stops_when_nobody_wants_it() {
    let file = Flashback::open(Cursor::new(zip(&usual(false)))).unwrap();
    let mut left = 3;
    let result = file.read(
        tempfile::tempfile().unwrap(),
        || true,
        |_| {
            left -= 1;
            left > 0
        },
    );
    assert!(matches!(result, Err(Trouble::Stopped)));
}

proptest! {
    #[test]
    fn no_damage_breaks_the_reader(changes in prop::collection::vec((any::<prop::sample::Index>(), any::<u8>()), 1..8), end in any::<prop::sample::Index>(), cuts in any::<bool>(), packed in any::<bool>()) {
        let mut file = usual(true);
        file.iter_mut().for_each(|one| one.is_packed = packed);
        let mut bytes = zip(&file);
        for (place, value) in changes {
            let at = place.index(bytes.len());
            bytes[at] = value;
        }
        if cuts {
            bytes.truncate(end.index(bytes.len()));
        }
        let _ = read(bytes);
    }

    /// The same behind the checksums, where a file that was made on purpose is.
    #[test]
    fn no_piece_breaks_the_reader(changes in prop::collection::vec((any::<prop::sample::Index>(), any::<u8>()), 1..8), which in 1usize..4) {
        let mut file = usual(true);
        for (place, value) in changes {
            let at = place.index(file[which].bytes.len());
            file[which].bytes[at] = value;
        }
        let _ = read(zip(&file));
    }
}
