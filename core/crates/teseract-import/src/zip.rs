//! Reads a zip file that a stranger may have made. Entries are found by the names we ask for; the names in the file never
//! become paths. What the list at the end says about sizes is a limit, not a promise.

use std::io::{self, Read, Seek, SeekFrom};

use miniz_oxide::inflate::stream::{InflateState, inflate};
use miniz_oxide::{DataFormat, MZError, MZFlush, MZStatus};

use crate::Trouble;

/// A recording of a day has some hundred.
const MOST_ENTRIES: usize = 4096;
const LONGEST_LIST: u32 = 1 << 20;
/// The best that packing can do is about 1000 to 1, and only for a file that is all the same. Land gets to about 10 to 1.
const MOST_RATIO: u64 = 200;
/// Small files may be packed better than that.
const SMALL: u64 = 16 << 20;
const PIECE: usize = 64 << 10;

const END: &[u8] = b"PK\x05\x06";
const ENTRY: &[u8] = b"PK\x01\x02";
const FILE: &[u8] = b"PK\x03\x04";

#[derive(Debug, Clone)]
pub(crate) struct Entry {
    pub name: String,
    is_packed: bool,
    crc: u32,
    packed: u64,
    /// How large it says it is.
    pub size: u64,
    at: u64,
}

#[derive(Debug)]
pub(crate) struct Zip<T> {
    from: T,
    /// How long the file is.
    pub size: u64,
    pub entries: Vec<Entry>,
}

fn number(bytes: &[u8], at: usize, length: usize) -> Result<u32, Trouble> {
    let part = bytes.get(at..at + length).ok_or(Trouble::Damaged("the list of the zip file"))?;
    Ok(part.iter().rev().fold(0, |all, byte| (all << 8) | u32::from(*byte)))
}

fn read_at(from: &mut (impl Read + Seek), at: u64, length: usize) -> Result<Vec<u8>, Trouble> {
    from.seek(SeekFrom::Start(at))?;
    let mut bytes = vec![0; length];
    match from.read_exact(&mut bytes) {
        Ok(()) => Ok(bytes),
        Err(error) if error.kind() == io::ErrorKind::UnexpectedEof => {
            Err(Trouble::Damaged("the zip file ends too early"))
        }
        Err(error) => Err(error.into()),
    }
}

impl<T: Read + Seek> Zip<T> {
    pub(crate) fn open(mut from: T) -> Result<Self, Trouble> {
        // The end has 22 bytes and a remark of at most 64 KB.
        let size = from.seek(SeekFrom::End(0))?;
        let tail = size.min(22 + 0xffff);
        let end = read_at(&mut from, size - tail, usize::try_from(tail).unwrap_or(0))?;
        let at = end.windows(4).rposition(|four| four == END).ok_or(Trouble::Stranger)?;
        let (count, length, start) =
            (number(&end, at + 10, 2)?, number(&end, at + 12, 4)?, number(&end, at + 16, 4)?);
        if count == 0xffff || start == u32::MAX || count as usize > MOST_ENTRIES || length > LONGEST_LIST {
            return Err(Trouble::TooLarge("the list of the zip file"));
        }
        let list = read_at(&mut from, start.into(), length as usize)?;
        let mut entries = Vec::with_capacity(count as usize);
        let mut at = 0;
        for _ in 0..count {
            if list.get(at..at + 4) != Some(ENTRY) {
                return Err(Trouble::Damaged("the list of the zip file"));
            }
            let field = |place, length| number(&list, at + place, length);
            let (flags, method) = (field(8, 2)?, field(10, 2)?);
            let (name, extra, remark) =
                (field(28, 2)? as usize, field(30, 2)? as usize, field(32, 2)? as usize);
            let bytes =
                list.get(at + 46..at + 46 + name).ok_or(Trouble::Damaged("the list of the zip file"))?;
            let entry = Entry {
                // One with another name is none that we ask for.
                name: String::from_utf8_lossy(bytes).into_owned(),
                is_packed: match method {
                    0 => false,
                    8 => true,
                    _ => return Err(Trouble::Damaged("an entry is packed in an unknown way")),
                },
                crc: field(16, 4)?,
                packed: field(20, 4)?.into(),
                size: field(24, 4)?.into(),
                at: field(42, 4)?.into(),
            };
            if flags & 1 != 0 {
                return Err(Trouble::Damaged("an entry is encrypted"));
            }
            // This says that the true number is somewhere else.
            if [entry.size, entry.packed, entry.at].contains(&u64::from(u32::MAX)) {
                return Err(Trouble::TooLarge("an entry of more than 4 GB"));
            }
            if entry.size > SMALL && entry.size / MOST_RATIO > entry.packed {
                return Err(Trouble::TooLarge("an entry that is packed too well"));
            }
            if entries.iter().any(|other: &Entry| other.name == entry.name) {
                return Err(Trouble::Damaged("two entries have the same name"));
            }
            entries.push(entry);
            at += 46 + name + extra + remark;
        }
        // Entries that share their bytes would unpack to far more than the file could ever hold.
        if entries.iter().map(|entry| entry.packed).sum::<u64>() > size {
            return Err(Trouble::Damaged("entries lie on each other"));
        }
        Ok(Self { from, size, entries })
    }

    pub(crate) fn find(&self, name: &str) -> Option<&Entry> {
        self.entries.iter().find(|entry| entry.name == name)
    }

    /// The contents, unpacked while they are read. At the end the checksum has to be right.
    pub(crate) fn read(&mut self, entry: &Entry) -> Result<Unpacked<'_, T>, Trouble> {
        let head = read_at(&mut self.from, entry.at, 30)?;
        if head.get(..4) != Some(FILE) {
            return Err(Trouble::Damaged("an entry of the zip file"));
        }
        let begin = entry.at + 30 + u64::from(number(&head, 26, 2)?) + u64::from(number(&head, 28, 2)?);
        self.from.seek(SeekFrom::Start(begin))?;
        Ok(Unpacked {
            from: &mut self.from,
            left: entry.packed,
            state: entry.is_packed.then(|| InflateState::new_boxed(DataFormat::Raw)),
            input: Vec::new(),
            used: 0,
            crc: crc32fast::Hasher::new(),
            wanted: entry.crc,
            size: entry.size,
            given: 0,
            is_over: false,
        })
    }

    /// The whole contents of a small one.
    pub(crate) fn read_small(&mut self, name: &str, most: u64) -> Result<Option<Vec<u8>>, Trouble> {
        let Some(entry) = self.find(name).cloned() else { return Ok(None) };
        if entry.size > most {
            return Err(Trouble::TooLarge("a description"));
        }
        let mut bytes = Vec::new();
        self.read(&entry)?.read_to_end(&mut bytes).map_err(broken)?;
        Ok(Some(bytes))
    }
}

/// The contents of an entry. Gives an error of the kind `InvalidData` if they are not what the list says.
pub(crate) struct Unpacked<'a, T> {
    from: &'a mut T,
    /// Packed bytes that are still in the file.
    left: u64,
    state: Option<Box<InflateState>>,
    input: Vec<u8>,
    used: usize,
    crc: crc32fast::Hasher,
    wanted: u32,
    size: u64,
    given: u64,
    is_over: bool,
}

/// What a failed read of [`Unpacked`] means.
pub(crate) fn broken(error: io::Error) -> Trouble {
    match error.kind() {
        io::ErrorKind::InvalidData | io::ErrorKind::UnexpectedEof => {
            Trouble::Damaged("the contents of the zip file")
        }
        _ => Trouble::Disk(error),
    }
}

impl<T: Read> Unpacked<'_, T> {
    fn fill(&mut self) -> io::Result<()> {
        if self.used < self.input.len() || self.left == 0 {
            return Ok(());
        }
        let count = usize::try_from(self.left).unwrap_or(PIECE).min(PIECE);
        self.input.resize(count, 0);
        self.from.read_exact(&mut self.input)?;
        self.left -= count as u64;
        self.used = 0;
        Ok(())
    }
}

impl<T: Read> Read for Unpacked<'_, T> {
    fn read(&mut self, to: &mut [u8]) -> io::Result<usize> {
        let bad = || io::Error::from(io::ErrorKind::InvalidData);
        while !self.is_over && !to.is_empty() {
            self.fill()?;
            let input = self.input.get(self.used..).unwrap_or_default();
            let (used, written) = if let Some(state) = &mut self.state {
                let done = inflate(state, input, to, MZFlush::None);
                match done.status {
                    Ok(MZStatus::StreamEnd) => self.is_over = true,
                    Ok(_) if done.bytes_consumed + done.bytes_written > 0 => {}
                    // It wants more, and there is more.
                    Err(MZError::Buf) if self.left > 0 && done.bytes_consumed == input.len() => {}
                    _ => return Err(bad()),
                }
                (done.bytes_consumed, done.bytes_written)
            } else {
                let count = input.len().min(to.len());
                to.get_mut(..count).ok_or_else(bad)?.copy_from_slice(input.get(..count).ok_or_else(bad)?);
                self.is_over = count == input.len() && self.left == 0;
                (count, count)
            };
            self.used += used;
            self.given += written as u64;
            self.crc.update(to.get(..written).ok_or_else(bad)?);
            if self.given > self.size
                || self.is_over && (self.given != self.size || self.crc.clone().finalize() != self.wanted)
            {
                return Err(bad());
            }
            if written > 0 {
                return Ok(written);
            }
        }
        Ok(0)
    }
}
