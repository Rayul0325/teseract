//! Just enough of MP4 to know which frames a file really has.
//!
//! While a video is made, ffmpeg gives it out in fragments: first a head (`ftyp`, `moov`) that says how it was
//! encoded, then again and again a `moof` with a list of frames and an `mdat` with their data. Each fragment
//! begins with a frame that needs no other one. So a file that ends after any whole fragment is good.

use std::fs::File;
use std::io::{self, ErrorKind, Read, Seek, SeekFrom};
use std::path::Path;

/// A `moof` lists one second of video. Anything larger is not one.
const LARGEST_LIST: u64 = 64 << 20;
/// One fragment, and also the index of a finished video.
const LARGEST_PIECE: u64 = 1 << 30;

/// The size of a box with its head, the size of the head, and the kind.
type BoxHead = (u64, u64, [u8; 4]);

/// `None` if more bytes are needed, an error if this is no box.
fn box_head(bytes: &[u8]) -> Option<Result<BoxHead, ()>> {
    let small = u32::from_be_bytes(*bytes.first_chunk()?);
    let kind = *bytes.get(4..)?.first_chunk()?;
    let (size, head) = match small {
        1 => (u64::from_be_bytes(*bytes.get(8..)?.first_chunk()?), 16),
        small => (u64::from(small), 8),
    };
    Some(if size < head { Err(()) } else { Ok((size, head, kind)) })
}

/// The boxes inside of a box: kind and content. Ends at the first one that makes no sense.
fn boxes(mut bytes: &[u8]) -> impl Iterator<Item = ([u8; 4], &[u8])> {
    std::iter::from_fn(move || {
        let (size, head, kind) = box_head(bytes)?.ok()?;
        let whole = bytes.get(..usize::try_from(size).ok()?)?;
        bytes = &bytes[whole.len()..];
        Some((kind, &whole[head as usize..]))
    })
}

/// Follows a path of boxes, always into the first one of a kind.
fn inside<'a>(bytes: &'a [u8], path: &[&[u8; 4]]) -> Option<&'a [u8]> {
    path.iter().try_fold(bytes, |bytes, kind| boxes(bytes).find(|(k, _)| k == *kind).map(|(_, c)| c))
}

fn number(bytes: &[u8], at: usize) -> Option<u32> {
    bytes.get(at..)?.first_chunk().map(|bytes| u32::from_be_bytes(*bytes))
}

/// How many frames the content of a `moof` lists.
fn frames_in(moof: &[u8]) -> u64 {
    boxes(moof)
        .filter(|(kind, _)| kind == b"traf")
        .flat_map(|(_, traf)| boxes(traf))
        .filter(|(kind, _)| kind == b"trun")
        .filter_map(|(_, trun)| number(trun, 4))
        .map(u64::from)
        .sum()
}

/// A part of what ffmpeg gives out.
#[derive(Debug, PartialEq, Eq)]
pub(crate) enum Piece {
    /// How the video is encoded. Comes once, first.
    Head(Vec<u8>),
    /// Whole frames.
    Fragment { bytes: Vec<u8>, frames: u64 },
}

/// Cuts a stream into its pieces.
#[derive(Default)]
pub(crate) struct Pieces {
    waiting: Vec<u8>,
    head: Vec<u8>,
    list: Vec<u8>,
    headed: bool,
}

impl Pieces {
    /// Adds what came. Fails if this is no MP4.
    pub(crate) fn push(
        &mut self,
        bytes: &[u8],
        mut each: impl FnMut(Piece) -> io::Result<()>,
    ) -> io::Result<()> {
        let bad = || io::Error::new(ErrorKind::InvalidData, "ffmpeg wrote something that is not MP4");
        self.waiting.extend_from_slice(bytes);
        let mut used = 0;
        while let Some(head) = box_head(&self.waiting[used..]) {
            let (size, _, kind) = head.map_err(|()| bad())?;
            if size > LARGEST_PIECE {
                return Err(bad());
            }
            let Some(whole) = self.waiting.get(used..used + size as usize) else { break };
            used += whole.len();
            match &kind {
                b"ftyp" if !self.headed => self.head = whole.to_vec(),
                b"moov" if !self.headed => {
                    self.head.extend_from_slice(whole);
                    self.headed = true;
                    each(Piece::Head(std::mem::take(&mut self.head)))?;
                }
                b"moof" if self.headed => self.list = whole.to_vec(),
                b"mdat" if !self.list.is_empty() => {
                    let mut bytes = std::mem::take(&mut self.list);
                    let frames = boxes(&bytes).next().map_or(0, |(_, moof)| frames_in(moof));
                    bytes.extend_from_slice(whole);
                    each(Piece::Fragment { bytes, frames })?;
                }
                // The index at the end is only for jumping around in this file.
                _ => {}
            }
        }
        self.waiting.drain(..used);
        Ok(())
    }
}

/// What a file of fragments holds.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub(crate) struct Fragments {
    /// How the video is encoded. Files with the same can be joined as they are.
    pub(crate) encoding: Vec<u8>,
    /// Where each whole fragment ends, and how many frames it has.
    pub(crate) ends: Vec<(u64, u64)>,
}

/// Looks through a file, reading only the lists. Whatever comes after the last whole fragment is left out.
pub(crate) fn fragments_of(path: &Path) -> io::Result<Fragments> {
    let mut file = File::open(path)?;
    let length = file.metadata()?.len();
    let mut found = Fragments::default();
    let (mut at, mut frames, mut headed) = (0, None, false);
    while let Some((size, head, kind)) = box_at(&mut file, at, length)? {
        match &kind {
            b"moov" => {
                let moov = content(&mut file, at + head, size - head)?;
                found.encoding = encoding_of(&moov).unwrap_or_default().to_vec();
                headed = !found.encoding.is_empty();
            }
            b"moof" => frames = Some(frames_in(&content(&mut file, at + head, size - head)?)),
            b"mdat" => {
                if let (Some(frames), true) = (frames.take(), headed) {
                    found.ends.push((at + size, frames));
                }
            }
            _ => {}
        }
        at += size;
    }
    Ok(found)
}

/// The box at this place, if all of it is there.
fn box_at(file: &mut File, at: u64, length: u64) -> io::Result<Option<BoxHead>> {
    file.seek(SeekFrom::Start(at))?;
    let mut head = Vec::with_capacity(16);
    file.take(16).read_to_end(&mut head)?;
    let found = box_head(&head).and_then(Result::ok);
    Ok(found.filter(|(size, _, _)| at.checked_add(*size).is_some_and(|end| end <= length)))
}

fn content(file: &mut File, at: u64, size: u64) -> io::Result<Vec<u8>> {
    if size > LARGEST_LIST {
        return Err(io::Error::new(ErrorKind::InvalidData, "a list in the video is too large"));
    }
    file.seek(SeekFrom::Start(at))?;
    let mut bytes = vec![0; size as usize];
    file.read_exact(&mut bytes)?;
    Ok(bytes)
}

/// The description of the first track: kind of video, size, and the settings of the encoder.
fn encoding_of(moov: &[u8]) -> Option<&[u8]> {
    inside(moov, &[b"trak", b"mdia", b"minf", b"stbl", b"stsd"])
}

/// How many pieces a track of a finished video has: frames for `vide`, packets for `soun`. 0 if there is no such track.
pub(crate) fn count_of(path: &Path, wanted: &[u8; 4]) -> io::Result<u64> {
    let mut file = File::open(path)?;
    let length = file.metadata()?.len();
    let mut at = 0;
    while let Some((size, head, kind)) = box_at(&mut file, at, length)? {
        if &kind == b"moov" {
            let moov = content(&mut file, at + head, size - head)?;
            let track = boxes(&moov).filter(|(kind, _)| kind == b"trak").find(|(_, trak)| {
                inside(trak, &[b"mdia", b"hdlr"]).and_then(|hdlr| hdlr.get(8..12)) == Some(&wanted[..])
            });
            let sizes = track.and_then(|(_, trak)| inside(trak, &[b"mdia", b"minf", b"stbl", b"stsz"]));
            return Ok(sizes.and_then(|sizes| number(sizes, 8)).map_or(0, u64::from));
        }
        at += size;
    }
    Ok(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make(kind: &[u8; 4], content: &[u8]) -> Vec<u8> {
        [&(content.len() as u32 + 8).to_be_bytes()[..], kind, content].concat()
    }

    fn moof(frames: &[u32]) -> Vec<u8> {
        let truns: Vec<u8> =
            frames.iter().flat_map(|n| make(b"trun", &[&[0; 4][..], &n.to_be_bytes()].concat())).collect();
        make(b"moof", &[make(b"mfhd", &[0; 8]), make(b"traf", &truns)].concat())
    }

    fn moov() -> Vec<u8> {
        let nested = [b"stbl", b"minf", b"mdia", b"trak", b"moov"];
        nested.iter().fold(make(b"stsd", b"how"), |content, kind| make(kind, &content))
    }

    fn stream() -> Vec<u8> {
        let mut large = 1_u32.to_be_bytes().to_vec();
        large.extend_from_slice(b"mdat");
        large.extend_from_slice(&21_u64.to_be_bytes());
        large.extend_from_slice(b"third");
        [
            make(b"ftyp", b"iso5"),
            moov(),
            moof(&[30]),
            make(b"mdat", b"first"),
            moof(&[7, 1]),
            make(b"mdat", b"second"),
            moof(&[2]),
            large,
            make(b"mfra", &[0; 9]),
        ]
        .concat()
    }

    #[test]
    fn a_stream_is_cut_into_whole_pieces_however_it_arrives() {
        for step in [1, 3, 64, 10_000] {
            let (mut pieces, mut found) = (Pieces::default(), Vec::new());
            for bytes in stream().chunks(step) {
                pieces
                    .push(bytes, |piece| {
                        found.push(piece);
                        Ok(())
                    })
                    .unwrap();
            }
            let frames: Vec<_> = found
                .iter()
                .map(|piece| match piece {
                    Piece::Head(head) => (0, head.len()),
                    Piece::Fragment { frames, bytes } => (*frames, bytes.len()),
                })
                .collect();
            let sizes = |moof: &[u32], mdat: usize| moof_size(moof) + mdat;
            assert_eq!(
                frames,
                [
                    (0, 12 + moov().len()),
                    (30, sizes(&[30], 13)),
                    (8, sizes(&[7, 1], 14)),
                    (2, sizes(&[2], 21))
                ]
            );
        }
    }

    fn moof_size(frames: &[u32]) -> usize {
        moof(frames).len()
    }

    #[test]
    fn rubbish_is_refused() {
        let mut pieces = Pieces::default();
        assert!(pieces.push(b"\0\0\0\x03free", |_| Ok(())).is_err());
        assert!(Pieces::default().push(b"Error: this is no video at all", |_| Ok(())).is_err());
    }

    #[test]
    fn a_file_cut_anywhere_keeps_its_whole_fragments() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("a.mp4");
        let whole = stream();
        std::fs::write(&path, &whole).unwrap();
        let all = fragments_of(&path).unwrap();
        assert_eq!(all.encoding, b"how");
        assert_eq!(all.ends.iter().map(|(_, frames)| *frames).collect::<Vec<_>>(), [30, 8, 2]);
        for length in 0..whole.len() {
            std::fs::write(&path, &whole[..length]).unwrap();
            let found = fragments_of(&path).unwrap();
            let expected: Vec<_> =
                all.ends.iter().copied().filter(|(end, _)| *end <= length as u64).collect();
            assert_eq!(found.ends, expected, "{length}");
        }
    }
}
