//! What only shows with a real second disk that is small. Not run by default. On a Mac:
//!
//! ```text
//! hdiutil create -size 40m -fs APFS -volname TeseractTest small.dmg && hdiutil attach small.dmg
//! TESERACT_SMALL_DISK=/Volumes/TeseractTest cargo test -p teseract-store --test other_disk -- --ignored
//! hdiutil detach /Volumes/TeseractTest
//! ```
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use std::fs;

use common::*;
use teseract_core::*;
use teseract_store::*;

#[test]
#[ignore = "needs a small disk"]
fn moving_deleting_and_a_full_disk() {
    let disk = std::path::PathBuf::from(std::env::var("TESERACT_SMALL_DISK").unwrap());
    let place = disk.join("recordings");
    let space = Space::new();
    let store = space.open();
    let ids = [recording(&store, "a", 50, 3).id, recording(&store, "b", 50, 3).id];
    let mine = scene(ids[0], "s");
    store.create_scene(&mine).unwrap();
    let export = store.new_export_folder("shot").unwrap();
    fs::write(export.paths()[0].join("0.png"), "png").unwrap();
    let shot = store.trash_export("shot", export.paths()).unwrap();
    drop(export);

    // In the trash of the first disk, with its place on the second.
    let item = store.trash_recording(ids[0]).unwrap();
    store.move_part(Part::Recordings, Some(&place), |_, _| ()).unwrap();
    store.restore(item.id).unwrap();
    assert!(place.join(ids[0].to_string()).exists());
    assert_eq!(store.scene(mine.id).unwrap(), mine);
    assert_eq!(all_chunks(&store.read_game(ids[0]).unwrap()), expected_chunks(50));
    store.move_part(Part::Exports, Some(&disk.join("exports")), |_, _| ()).unwrap();
    let back = store.restore(shot.id).unwrap().files;
    assert_eq!(fs::read(back[0].join("0.png")).unwrap(), b"png");
    assert!(store.trash().unwrap().items.is_empty());

    // A full disk: the data waits, and is written when there is room again.
    let mut writer = store.create_recording(new_recording("c")).unwrap();
    add(&writer, &start_state(0));
    let filler = disk.join("filler");
    let mut size = 32 << 20;
    let mut fill = Vec::new();
    while size > 4096 {
        fill.resize(fill.len() + size, 7u8);
        if fs::write(&filler, &fill).is_err() {
            fill.truncate(fill.len() - size);
            size /= 2;
        }
    }
    let _ = fs::write(&filler, &fill);
    let big = |now| Chunk { tick: now, to_tick: now, kind: ChunkKind::Packet, data: noise(now, 1 << 20) };
    (1..9).for_each(|now| add(&writer, &big(now)));
    assert_eq!(code(writer.flush()), ErrorCode::DiskFull);
    assert_eq!(code(writer.finish()), ErrorCode::DiskFull);
    assert_eq!(writer.problem().unwrap().code(), ErrorCode::DiskFull);
    assert!(writer.saved().chunks < 9);
    let error = store.move_part(Part::Recordings, None, |_, _| ());
    assert_eq!(code(error), ErrorCode::RecordingActive);
    add(&writer, &big(9));
    fs::remove_file(&filler).unwrap();
    let info = writer.finish().unwrap();
    assert_eq!(info.state, RecordingState::Finished);
    let wanted: Vec<_> = std::iter::once(start_state(0)).chain((1..10).map(big)).collect();
    assert!(all_chunks(&store.read_game(info.id).unwrap()) == wanted);

    // A move that does not fit leaves everything where it was.
    store.move_part(Part::Recordings, None, |_, _| ()).unwrap();
    for _ in 0..4 {
        let mut writer = store.create_recording(new_recording("big")).unwrap();
        add(&writer, &start_state(0));
        (1..12).for_each(|now| add(&writer, &big(now)));
        writer.finish().unwrap();
    }
    let before = content(&store.place(Part::Recordings));
    let error = store.move_part(Part::Recordings, Some(&place), |_, _| ());
    assert_eq!(code(error), ErrorCode::DiskFull);
    assert!(!place.exists());
    assert!(content(&store.place(Part::Recordings)) == before);
    store.move_part(Part::Exports, None, |_, _| ()).unwrap();
}
