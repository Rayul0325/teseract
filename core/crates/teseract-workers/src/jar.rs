//! Reads single small files out of a jar, which is a zip file. Only what mods need: no huge or encrypted files.

use std::io::{self, Read, Seek, SeekFrom};

/// A list longer than this is not that of a mod.
const LONGEST_LIST: u32 = 32 << 20;
const END: &[u8] = b"PK\x05\x06";
const ENTRY: &[u8] = b"PK\x01\x02";
const FILE: &[u8] = b"PK\x03\x04";

/// An open jar.
pub(crate) struct Jar<T> {
    from: T,
    /// The list of files at the end of the jar.
    list: Vec<u8>,
}

struct Entry {
    packed: bool,
    size: u32,
    full_size: u32,
    at: u32,
}

fn bad() -> io::Error {
    io::ErrorKind::InvalidData.into()
}

fn number(bytes: &[u8], at: usize, length: usize) -> io::Result<u32> {
    let part = bytes.get(at..at + length).ok_or_else(bad)?;
    Ok(part.iter().rev().fold(0, |all, byte| (all << 8) | u32::from(*byte)))
}

fn read_at(from: &mut (impl Read + Seek), at: u64, length: u32) -> io::Result<Vec<u8>> {
    from.seek(SeekFrom::Start(at))?;
    let mut bytes = Vec::new();
    from.take(length.into()).read_to_end(&mut bytes)?;
    if bytes.len() == length as usize { Ok(bytes) } else { Err(bad()) }
}

impl<T: Read + Seek> Jar<T> {
    pub(crate) fn open(mut from: T) -> io::Result<Self> {
        // The end has 22 bytes and a remark of at most 64 KB.
        let size = from.seek(SeekFrom::End(0))?;
        let tail = u32::try_from(size.min(22 + 0xffff)).map_err(io::Error::other)?;
        let end = read_at(&mut from, size - u64::from(tail), tail)?;
        let at = end.windows(4).rposition(|four| four == END).ok_or_else(bad)?;
        let (length, start) = (number(&end, at + 12, 4)?, number(&end, at + 16, 4)?);
        if length > LONGEST_LIST {
            return Err(bad());
        }
        let list = read_at(&mut from, start.into(), length)?;
        Ok(Self { from, list })
    }

    fn find(&self, wanted: &str) -> io::Result<Option<Entry>> {
        let list = &self.list;
        let mut at = 0;
        while list.get(at..at + 4) == Some(ENTRY) {
            let lengths = [28, 30, 32].map(|place| number(list, at + place, 2).map(|length| length as usize));
            let [name, extra, remark] = lengths;
            let name = name?;
            if list.get(at + 46..at + 46 + name) == Some(wanted.as_bytes()) {
                let packed = match number(list, at + 10, 2)? {
                    0 => false,
                    8 => true,
                    _ => return Err(bad()),
                };
                return Ok(Some(Entry {
                    packed,
                    size: number(list, at + 20, 4)?,
                    full_size: number(list, at + 24, 4)?,
                    at: number(list, at + 42, 4)?,
                }));
            }
            at += 46 + name + extra? + remark?;
        }
        Ok(None)
    }

    /// The contents of a file of at most `most` bytes. `None` if the jar has no such file.
    pub(crate) fn read(&mut self, name: &str, most: u32) -> io::Result<Option<Vec<u8>>> {
        let Some(entry) = self.find(name)? else { return Ok(None) };
        if entry.full_size > most || entry.size > most {
            return Err(bad());
        }
        let head = read_at(&mut self.from, entry.at.into(), 30)?;
        if head.get(..4) != Some(FILE) {
            return Err(bad());
        }
        let begin = u64::from(entry.at) + 30 + u64::from(number(&head, 26, 2)? + number(&head, 28, 2)?);
        let bytes = read_at(&mut self.from, begin, entry.size)?;
        if !entry.packed {
            return Ok(Some(bytes));
        }
        miniz_oxide::inflate::decompress_to_vec_with_limit(&bytes, entry.full_size as usize)
            .map(Some)
            .map_err(|_| bad())
    }
}
