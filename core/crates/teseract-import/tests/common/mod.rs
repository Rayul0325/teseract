//! Makes recordings in the shape of Flashback's, with contents that mean nothing. Also used by the tests of the crate `teseract`.
#![allow(dead_code, clippy::unwrap_used)]

use std::io::Write;

pub const NAMES: [&str; 6] = [
    "next_tick",
    "game_packet",
    "configuration_packet",
    "level_chunk_cached",
    "move_entities",
    "something_new",
];
pub const TICK: u8 = 0;
pub const PACKET: u8 = 1;
pub const CONFIGURATION: u8 = 2;
pub const LAND: u8 = 3;
pub const PLACES: u8 = 4;

pub fn action(kind: u8, bytes: &[u8]) -> Vec<u8> {
    let mut all = vec![kind];
    all.extend(u32::try_from(bytes.len()).unwrap().to_be_bytes());
    all.extend(bytes);
    all
}

pub fn piece(snapshot: &[Vec<u8>], stream: &[Vec<u8>]) -> Vec<u8> {
    let mut all = vec![0xd7, 0x80, 0xe8, 0x84, u8::try_from(NAMES.len()).unwrap()];
    for name in NAMES {
        let name = format!("flashback:action/{name}");
        all.push(u8::try_from(name.len()).unwrap());
        all.extend(name.as_bytes());
    }
    let snapshot = snapshot.concat();
    all.extend(u32::try_from(snapshot.len()).unwrap().to_be_bytes());
    all.extend(snapshot);
    all.extend(stream.concat());
    all
}

pub fn land(all: &[&[u8]]) -> Vec<u8> {
    all.iter().flat_map(|one| [&u32::try_from(one.len()).unwrap().to_be_bytes()[..], one].concat()).collect()
}

pub struct Entry {
    pub name: String,
    pub bytes: Vec<u8>,
    pub is_packed: bool,
    /// What the list says instead of the truth.
    pub says: Option<u32>,
    pub flags: u16,
}

pub fn entry(name: &str, bytes: Vec<u8>) -> Entry {
    Entry { name: name.to_owned(), bytes, is_packed: true, says: None, flags: 0 }
}

pub fn zip(entries: &[Entry]) -> Vec<u8> {
    let (mut file, mut list) = (Vec::new(), Vec::new());
    for one in entries {
        let packed = if one.is_packed {
            miniz_oxide::deflate::compress_to_vec(&one.bytes, 6)
        } else {
            one.bytes.clone()
        };
        let at = u32::try_from(file.len()).unwrap();
        let mut fields = Vec::new();
        fields.extend(20u16.to_le_bytes());
        fields.extend(one.flags.to_le_bytes());
        fields.extend(if one.is_packed { 8u16 } else { 0 }.to_le_bytes());
        fields.extend([0; 4]);
        fields.extend(crc32fast::hash(&one.bytes).to_le_bytes());
        fields.extend(u32::try_from(packed.len()).unwrap().to_le_bytes());
        fields.extend(one.says.unwrap_or(u32::try_from(one.bytes.len()).unwrap()).to_le_bytes());
        fields.extend(u16::try_from(one.name.len()).unwrap().to_le_bytes());
        fields.extend([0; 2]);
        file.write_all(b"PK\x03\x04").unwrap();
        file.extend(&fields);
        file.extend(one.name.as_bytes());
        file.extend(packed);
        list.extend(b"PK\x01\x02\x14\x00");
        list.extend(&fields);
        list.extend([0; 10]);
        list.extend(at.to_le_bytes());
        list.extend(one.name.as_bytes());
    }
    let at = u32::try_from(file.len()).unwrap();
    let count = u16::try_from(entries.len()).unwrap().to_le_bytes();
    file.extend(&list);
    file.extend(b"PK\x05\x06\0\0\0\0");
    file.extend([count, count].concat());
    file.extend(u32::try_from(list.len()).unwrap().to_le_bytes());
    file.extend(at.to_le_bytes());
    file.extend([0; 2]);
    file
}

pub fn about(protocol: i64, pieces: &str) -> Entry {
    let json = format!(
        r#"{{"uuid":"x","name":"my\u0007 trip","version_string":"26.4.1","world_name":"world","protocol_version":{protocol},
        "total_ticks":3,"modVersions":{{"flashback":"0.50.0"}},"chunks":{{{pieces}}}}}"#
    );
    entry("metadata.json", json.into_bytes())
}

/// A snapshot and two ticks, and then a second piece with one more. The second snapshot counts if `anew`.
pub fn usual(anew: bool) -> Vec<Entry> {
    let first = piece(
        &[
            action(CONFIGURATION, b"names"),
            action(PACKET, b"login"),
            action(LAND, &[0]),
            action(PLACES, b"here"),
        ],
        &[action(PACKET, b"one"), action(TICK, b""), action(5, b"?"), action(LAND, &[1]), action(TICK, b"")],
    );
    let second = piece(&[action(PACKET, b"again")], &[action(PACKET, b"three"), action(TICK, b"")]);
    let pieces = format!(
        r#""c10.flashback":{{"duration":1,"forcePlaySnapshot":{anew}}},"c9.flashback":{{"duration":2,"forcePlaySnapshot":false}}"#
    );
    vec![
        about(779, &pieces),
        entry("level_chunk_caches/0", land(&[b"meadow", b"desert"])),
        entry("c9.flashback", first),
        entry("c10.flashback", second),
    ]
}

/// A recording of so many ticks. Each has one packet of `size` bytes.
pub fn long(ticks: usize, size: usize) -> Vec<u8> {
    let tick = [action(PACKET, &vec![7; size]), action(TICK, b"")].concat();
    let first = piece(&[action(CONFIGURATION, b"names"), action(PACKET, b"login")], &[tick.repeat(ticks)]);
    let about = format!(
        r#"{{"name":"long trip","version_string":"26.4.1","protocol_version":779,"total_ticks":{ticks},"chunks":{{"c0.flashback":{{}}}},
        "markers":{{"200":{{}},"3":{{"colour":-5635926,"description":" Changed\u0007 Dimension"}},"x":{{}},"999999":{{}}}}}}"#
    );
    zip(&[
        entry("metadata.json", about.into_bytes()),
        entry("level_chunk_caches/0", land(&[b"meadow"])),
        Entry { is_packed: false, ..entry("c0.flashback", first) },
    ])
}
