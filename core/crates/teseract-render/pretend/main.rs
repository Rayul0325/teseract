//! Takes the place of ffmpeg in the tests. It understands exactly the two commands this crate gives, and its "video"
//! is a real MP4 whose frames hold the first bytes of each picture. So a test can read back which picture became
//! which frame, on computers without ffmpeg too, and can make it fail in many ways.
//!
//! What it should do wrong stands in the file `pretend.txt` next to the program, one per line:
//!
//! - `no-cards`: only the encoders without a graphics card work
//! - `no-encoder`: nothing works
//! - `card-dies-after N`: like `die-after N`, but only the encoders of a graphics card
//! - `die-after N`: it stops in the middle after N pictures, but not while it is tried out
//! - `hang-after N`: it stops doing anything after N pictures, but not while it is tried out, and leaves a file `hangs`
//!   next to the program
//! - `loses N`: it leaves picture N out and says nothing, but not while it is tried out
//! - `join-fails`: putting the parts together fails
//! - `no-aac`: it cannot encode sound
//! - `large-join-fails`: putting more than 20 frames together fails, so that no trial shows it
//! - `join-loses`: it leaves the last frame out of the finished video and says nothing
//! - `slow N`: N milliseconds for each picture
//! - `first-slow N`: the same, but only the first time that anything is encoded. Then it leaves a file `was-slow` next to
//!   the program
//! - `leaves-one`: it does nothing but start another program, which goes on for a while with the same output
#![allow(clippy::print_stderr)]

use std::io::{self, Read, Write};
use std::process::ExitCode;
use std::time::Duration;

/// The bytes of a picture that are kept.
const KEPT: usize = 400;

fn main() -> ExitCode {
    match work() {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
            eprintln!("pretend: {error}");
            ExitCode::FAILURE
        }
    }
}

struct Plan(String);

impl Plan {
    fn has(&self, name: &str) -> bool {
        self.0.lines().any(|line| line == name)
    }

    fn number(&self, name: &str) -> Option<u64> {
        self.0.lines().find_map(|line| line.strip_prefix(name)?.trim().parse().ok())
    }
}

fn work() -> io::Result<()> {
    let arguments: Vec<String> = std::env::args().skip(1).collect();
    let after = |name: &str| {
        let at = arguments.iter().rposition(|argument| argument == name)?;
        arguments.get(at + 1).cloned()
    };
    if arguments.iter().any(|argument| argument == "stay") {
        std::thread::sleep(Duration::from_secs(20));
        return Ok(());
    }
    let here = std::env::current_exe()?.with_file_name("pretend.txt");
    if std::fs::read_to_string(here).is_ok_and(|plan| plan.contains("leaves-one")) {
        // It keeps the lines of this one.
        std::process::Command::new(std::env::current_exe()?).arg("stay").spawn()?;
        return Ok(());
    }
    if arguments.iter().any(|argument| argument == "-version") {
        return io::stdout().write_all(b"ffmpeg version pretend\n");
    }
    let program = std::env::current_exe()?;
    let plan = Plan(std::fs::read_to_string(program.with_file_name("pretend.txt")).unwrap_or_default());
    let encoder = after("-c:v").unwrap_or_default();
    if arguments.iter().any(|argument| argument == "concat") {
        if plan.has("join-fails") {
            return Err(io::Error::other("told to fail"));
        }
        if plan.has("no-aac") && arguments.iter().any(|argument| argument == "aac") {
            return Err(io::Error::other("Unknown encoder 'aac'"));
        }
        let list = after("-i").filter(|input| input != "pipe:0").or_else(|| {
            let at = arguments.iter().position(|argument| argument == "-i")?;
            arguments.get(at + 1).cloned()
        });
        let sound = arguments.iter().any(|argument| argument == "pipe:0");
        return join(&plan, &list.unwrap_or_default(), sound, arguments.last().map_or("", String::as_str));
    }
    if after("-f").is_some_and(|format| format == "rawvideo") {
        return decode(&after("-i").unwrap_or_default());
    }
    let card = !["libx264", "libx265", "png"].contains(&encoder.as_str());
    if plan.has("no-encoder") || (card && plan.has("no-cards")) {
        return Err(io::Error::other(format!("no {encoder} here")));
    }
    let size = after("-video_size").unwrap_or_default();
    let (width, height) = size.split_once('x').unwrap_or_default();
    let number = |text: &str| text.parse::<usize>().map_err(io::Error::other);
    let pixels = number(width)? * number(height)?;
    let group = after("-g").map_or(Ok(1), |text| number(&text))?;
    let limit = plan.number("die-after ").or_else(|| plan.number("card-dies-after ").filter(|_| card));
    encode(&plan, limit, &format!("{encoder} {size}"), pixels, group)
}

fn encode(plan: &Plan, dies: Option<u64>, encoder: &str, pixels: usize, group: usize) -> io::Result<()> {
    let png = encoder.starts_with("png");
    let mut picture = vec![0; if png { pixels * 3 } else { pixels * 3 / 2 }];
    let (mut from, mut to) = (io::stdin().lock(), io::stdout().lock());
    let was_slow = std::env::current_exe()?.with_file_name("was-slow");
    let first_slow = plan.number("first-slow ").filter(|_| !was_slow.exists());
    let mut waiting: Vec<Vec<u8>> = Vec::new();
    let mut count = 0;
    if !png {
        to.write_all(&[make(b"ftyp", &[b"iso5"]), make(b"moov", &[&track(b"vide", encoder, &[])])].concat())?;
        to.flush()?;
    }
    while whole(&mut from, &mut picture)? {
        // The trial has 8 pictures; what goes wrong goes wrong later.
        if dies.is_some_and(|limit| count >= limit.max(8)) {
            return Err(io::Error::other("told to die"));
        }
        while plan.number("hang-after ").is_some_and(|limit| count >= limit.max(8)) {
            std::fs::write(std::env::current_exe()?.with_file_name("hangs"), "")?;
            std::thread::sleep(Duration::from_secs(1));
        }
        if let Some(time) = plan.number("slow ").or(first_slow) {
            std::thread::sleep(Duration::from_millis(time));
        }
        count += 1;
        if plan.number("loses ").is_some_and(|which| count > 8 && count == which.max(9)) {
            continue;
        }
        let kept = picture[..picture.len().min(KEPT)].to_vec();
        if png {
            to.write_all(b"\x89PNG\r\n\x1a\n")?;
            to.write_all(&chunk(b"IDAT", &kept))?;
            to.write_all(&chunk(b"IEND", &[]))?;
            to.flush()?;
            continue;
        }
        waiting.push(kept);
        if waiting.len() == group {
            fragment(&mut to, &mut waiting)?;
        }
    }
    if first_slow.is_some() {
        std::fs::write(&was_slow, "")?;
    }
    if !waiting.is_empty() {
        fragment(&mut to, &mut waiting)?;
    }
    if !png {
        to.write_all(&make(b"mfra", &[&[0; 20]]))?;
    }
    to.flush()
}

/// Fills the picture, or says that nothing more comes.
fn whole(from: &mut impl Read, picture: &mut [u8]) -> io::Result<bool> {
    let mut filled = 0;
    while filled < picture.len() {
        match from.read(&mut picture[filled..])? {
            0 if filled == 0 => return Ok(false),
            0 => return Err(io::Error::other("half a picture")),
            read => filled += read,
        }
    }
    Ok(true)
}

fn fragment(to: &mut impl Write, frames: &mut Vec<Vec<u8>>) -> io::Result<()> {
    let sizes: Vec<u8> = frames.iter().flat_map(|frame| (frame.len() as u32).to_be_bytes()).collect();
    let list = make(b"trun", &[&[0, 0, 2, 0], &(frames.len() as u32).to_be_bytes(), &sizes]);
    let list =
        make(b"moof", &[&make(b"mfhd", &[&[0; 8]]), &make(b"traf", &[&make(b"tfhd", &[&[0; 8]]), &list])]);
    to.write_all(&list)?;
    to.write_all(&make(b"mdat", &[&frames.concat()]))?;
    frames.clear();
    to.flush()
}

fn make(kind: &[u8; 4], content: &[&[u8]]) -> Vec<u8> {
    let content = content.concat();
    [&(content.len() as u32 + 8).to_be_bytes()[..], kind, &content].concat()
}

/// A track with the sizes of its frames.
fn track(kind: &[u8; 4], encoder: &str, sizes: &[u32]) -> Vec<u8> {
    let list: Vec<u8> = sizes.iter().flat_map(|size| size.to_be_bytes()).collect();
    let sizes = make(b"stsz", &[&[0; 8], &(sizes.len() as u32).to_be_bytes(), &list]);
    let table = make(b"stbl", &[&make(b"stsd", &[encoder.as_bytes()]), &sizes]);
    let media = [make(b"hdlr", &[&[0; 8], kind, &[0; 12]]), make(b"minf", &[&table])].concat();
    make(b"trak", &[&make(b"mdia", &[&media])])
}

fn chunk(name: &[u8; 4], content: &[u8]) -> Vec<u8> {
    let named = [name, content].concat();
    [&(content.len() as u32).to_be_bytes()[..], &named, &crc32fast::hash(&named).to_be_bytes()].concat()
}

/// Gives back the pictures of a part, as far as they were kept.
fn decode(part: &str) -> io::Result<()> {
    let (mut frames, mut sizes, mut bytes) = (Vec::new(), Vec::new(), 0);
    walk(&std::fs::read(part)?, &mut |kind, content| match kind {
        b"stsd" => {
            let text = String::from_utf8_lossy(content).into_owned();
            let size = text.split(' ').nth(1).and_then(|size| size.split_once('x')).unwrap_or_default();
            bytes = size.0.parse::<usize>().unwrap_or(0) * size.1.parse::<usize>().unwrap_or(0) * 3 / 2;
        }
        b"trun" => {
            let listed = content[8..].as_chunks::<4>().0;
            sizes.extend(listed.iter().map(|size| u32::from_be_bytes(*size) as usize));
        }
        b"mdat" => {
            let mut at = 0;
            for size in sizes.drain(..) {
                frames.push(content[at..at + size].to_vec());
                at += size;
            }
        }
        _ => {}
    });
    let mut to = io::stdout().lock();
    for mut frame in frames {
        frame.resize(bytes, 0);
        to.write_all(&frame)?;
    }
    to.flush()
}

/// The finished file: an index, all frames, all sound.
fn join(plan: &Plan, list: &str, sound: bool, to: &str) -> io::Result<()> {
    let (mut frames, mut encoder) = (Vec::new(), String::new());
    for line in std::fs::read_to_string(list)?.lines() {
        if let Some(name) = line.strip_prefix("file ") {
            let file = std::fs::read(name)?;
            let mut sizes: Vec<u32> = Vec::new();
            walk(&file, &mut |kind, content| match kind {
                b"stsd" => {
                    let found = String::from_utf8_lossy(content).into_owned();
                    if !encoder.is_empty() && encoder != found {
                        eprintln!("the parts do not fit together");
                        frames.clear();
                    }
                    encoder = found;
                }
                b"trun" => {
                    let listed = content[8..].as_chunks::<4>().0;
                    sizes.extend(listed.iter().map(|size| u32::from_be_bytes(*size)));
                }
                b"mdat" => {
                    let mut at = 0;
                    for size in sizes.drain(..) {
                        frames.push(content[at..at + size as usize].to_vec());
                        at += size as usize;
                    }
                }
                _ => {}
            });
        }
    }
    if plan.has("join-loses") {
        frames.pop();
    }
    if plan.has("large-join-fails") && frames.len() > 20 {
        return Err(io::Error::other("told to fail"));
    }
    let mut heard = Vec::new();
    if sound {
        io::stdin().lock().read_to_end(&mut heard)?;
    }
    let sizes: Vec<u32> = frames.iter().map(|frame| frame.len() as u32).collect();
    let mut index = track(b"vide", &encoder, &sizes);
    if sound {
        index.extend(track(b"soun", "aac", &[heard.len() as u32]));
    }
    std::fs::write(to, [make(b"moov", &[&index]), make(b"mdat", &[&frames.concat(), &heard])].concat())
}

fn walk(mut bytes: &[u8], each: &mut impl FnMut(&[u8; 4], &[u8])) {
    while let Some((head, _)) = bytes.split_first_chunk::<8>() {
        let [a, b, c, d, kind @ ..] = *head;
        let size = u32::from_be_bytes([a, b, c, d]) as usize;
        let content = &bytes[8..size];
        if [b"moov", b"trak", b"mdia", b"minf", b"stbl", b"moof", b"traf"].contains(&&kind) {
            walk(content, each);
        } else {
            each(&kind, content);
        }
        bytes = &bytes[size..];
    }
}
