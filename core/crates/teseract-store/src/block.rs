//! A file that only grows, made of blocks. Each block is packed on its own, says what is in it, and carries
//! checksums. So a file that was cut anywhere is good up to its last whole block, and any block can be read
//! without the ones before it. `docs/file-format.md` describes the bytes.

use std::fs::{File, OpenOptions};
use std::io::{self, ErrorKind, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::time::Duration;

use teseract_core::Error;
use zstd::bulk::{Compressor, Decompressor};
use zstd::zstd_safe::{CCtx, CParameter, DCtx, compress_bound};

use crate::bytes::{Reader, put_u32, put_u64};
use crate::files::{self, Access, Fault, failed};
use crate::folder::too_new;

const FILE_MAGIC: &[u8; 8] = b"TESERACT";
const BLOCK_MAGIC: &[u8; 4] = b"TBLK";
const END_MAGIC: &[u8; 4] = b"TEND";
/// Version of the inside of these files.
const VERSION: u32 = 1;
const FILE_HEADER: u64 = 16;
const BLOCK_HEADER: usize = 52;
const TRAILER: usize = 16;
/// In the index: where a block is, and its header.
const INDEX_ENTRY: usize = 8 + BLOCK_HEADER;
/// The largest content of one block: the largest step that the link takes (`teseract_link::MAX_STEP`), and the few bytes
/// around it. A header that asks for more is damaged, or made by somebody who wants to fill the memory.
pub(crate) const MAX_CONTENT: usize = (256 << 20) + 64;
/// The same for many chunks in one block. They are packed together up to half of this.
const MOST_TOGETHER: usize = 8 << 20;
/// The same for ticks of the summary, of which a busy block has a few megabytes, and for an index. Without an index that is
/// too large, the file is gone through from block to block.
const MOST_SUMMARY: usize = 64 << 20;
/// The same for a mark, which is three numbers.
const MOST_MARK: usize = 64;
/// More chunks than any recording has: weeks of them. One that is only counted costs memory too.
pub(crate) const MOST_CHUNKS: u64 = 1 << 22;
/// The most ticks in one block of the summary. None has no tick at all.
pub(crate) const BLOCK_TICKS: usize = 1200;

/// Which kind of file it is.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) enum FileKind {
    Game,
    Jumps,
    Summary,
}

impl FileKind {
    const fn tag(self) -> &'static [u8; 4] {
        match self {
            Self::Game => b"GAME",
            Self::Jumps => b"JUMP",
            Self::Summary => b"SUMM",
        }
    }

    /// How hard to pack. On the made-up hour of `tests/hour.rs`, 9 and 15 instead of 6 and 9 saved only 2% and
    /// took twice as long. Real recordings may differ.
    const fn level(self) -> i32 {
        match self {
            Self::Game | Self::Jumps => 6,
            Self::Summary => 9,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
#[repr(u8)]
pub(crate) enum BlockKind {
    Data = 1,
    /// A state from which the game can start.
    Start = 2,
    /// Copies of all block headers, at the end of a finished file.
    Index = 3,
    /// How far a recording is. Has no records of its own.
    Mark = 4,
    /// A state from which the game can start, packed against another one in the same file: see [`Nearby`].
    Near = 5,
}

impl BlockKind {
    pub(crate) const fn is_start(self) -> bool {
        matches!(self, Self::Start | Self::Near)
    }
}

/// What the header of a block says.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Block {
    pub kind: BlockKind,
    /// The number of its first record, counted through the whole file. For a restart point, the number of the
    /// chunk to go on with.
    pub first: u64,
    /// How many records.
    pub count: u32,
    pub first_tick: u64,
    pub last_tick: u64,
    /// Where its header is. Not written: it follows from the blocks before.
    pub offset: u64,
    content: u32,
    stored: u32,
    checksum: u32,
}

/// A packed block that can be written.
#[derive(Debug)]
pub(crate) struct Packed {
    block: Block,
    bytes: Vec<u8>,
}

impl Packed {
    pub(crate) const fn size(&self) -> usize {
        self.bytes.len()
    }

    #[cfg(test)]
    pub(crate) fn bytes(&self) -> &[u8] {
        &self.bytes
    }
}

impl Block {
    /// Its content before and after it was packed.
    pub(crate) fn sizes(&self) -> (u64, u64) {
        (self.content.into(), self.stored.into())
    }

    pub(crate) const fn new(kind: BlockKind, first: u64, count: u32, ticks: (u64, u64)) -> Self {
        let (first_tick, last_tick) = ticks;
        Self { kind, first, count, first_tick, last_tick, offset: 0, content: 0, stored: 0, checksum: 0 }
    }

    /// The number after its last record.
    pub(crate) const fn end(&self) -> u64 {
        self.first + self.count as u64
    }

    /// Whether the other block can come after this one in a file of this kind.
    fn goes_before(&self, next: &Self, file: FileKind) -> bool {
        file != FileKind::Summary || self.end() <= next.first
    }

    const fn end_offset(&self) -> u64 {
        self.offset + BLOCK_HEADER as u64 + self.stored as u64
    }

    fn write(&self, out: &mut Vec<u8>) {
        let start = out.len();
        out.extend_from_slice(BLOCK_MAGIC);
        out.extend_from_slice(&[self.kind as u8, 0, 0, 0]);
        put_u64(out, self.first);
        put_u32(out, self.count);
        put_u64(out, self.first_tick);
        put_u64(out, self.last_tick);
        put_u32(out, self.content);
        put_u32(out, self.stored);
        put_u32(out, self.checksum);
        let checksum = crc32fast::hash(&out[start..]);
        put_u32(out, checksum);
    }

    /// Whether a recording can have such a block. What a header says is believed before anything is unpacked, and a few
    /// bytes in a file from a stranger could unpack to any size.
    fn is_possible(&self, file: FileKind) -> bool {
        let is_summary = file == FileKind::Summary;
        let end = self.first.checked_add(u64::from(self.count));
        let most = match self.kind {
            BlockKind::Mark => MOST_MARK,
            BlockKind::Index => MOST_SUMMARY,
            BlockKind::Data if is_summary => MOST_SUMMARY,
            BlockKind::Data if self.count > 1 => MOST_TOGETHER,
            BlockKind::Data | BlockKind::Start | BlockKind::Near => MAX_CONTENT,
        };
        let counts = match self.kind {
            BlockKind::Index => true,
            // Its records are its ticks, and there is no other kind of block in it.
            _ if is_summary => {
                self.kind == BlockKind::Data
                    && (1..=BLOCK_TICKS).contains(&(self.count as usize))
                    && self.first_tick == self.first
                    && end.is_some_and(|end| self.last_tick == end - 1)
            }
            BlockKind::Mark | BlockKind::Data => true,
            BlockKind::Start => self.count == 1,
            BlockKind::Near => self.count == 1 && file == FileKind::Jumps,
        };
        self.content as usize <= most
            && counts
            && end.is_some_and(|end| is_summary || self.kind == BlockKind::Index || end <= MOST_CHUNKS)
    }

    fn read(bytes: &[u8], offset: u64, file: FileKind) -> Option<Self> {
        let (body, checksum) = bytes.split_at_checked(BLOCK_HEADER - 4)?;
        let mut from = Reader::new(body);
        let magic = from.take(4)?;
        let kind = match from.take(4)?[0] {
            1 => BlockKind::Data,
            2 => BlockKind::Start,
            3 => BlockKind::Index,
            4 => BlockKind::Mark,
            5 => BlockKind::Near,
            _ => return None,
        };
        let block = Self {
            kind,
            first: from.u64()?,
            count: from.u32()?,
            first_tick: from.u64()?,
            last_tick: from.u64()?,
            offset,
            content: from.u32()?,
            stored: from.u32()?,
            checksum: from.u32()?,
        };
        let good = magic == BLOCK_MAGIC
            && checksum.get(..4)? == crc32fast::hash(body).to_le_bytes()
            && block.is_possible(file);
        good.then_some(block)
    }
}

/// Packs the content of one block. Takes time, but no file.
pub(crate) fn pack(kind: FileKind, block: Block, content: &[u8]) -> io::Result<Packed> {
    files::crash::fault(Fault::Pack)?;
    let stored = Compressor::new(kind.level())?.compress(content)?;
    seal(block, content.len(), &stored)
}

/// Puts the header before what was packed.
fn seal(block: Block, content: usize, stored: &[u8]) -> io::Result<Packed> {
    let size = |length| u32::try_from(length).map_err(|_| io::Error::from(ErrorKind::FileTooLarge));
    let block = Block {
        content: size(content)?,
        stored: size(stored.len())?,
        checksum: crc32fast::hash(stored),
        ..block
    };
    let mut bytes = Vec::with_capacity(BLOCK_HEADER + stored.len());
    block.write(&mut bytes);
    bytes.extend_from_slice(stored);
    Ok(Packed { block, bytes })
}

/// The world changes little from one state to the next, and the land that is new in it came just before as game data. So
/// a state is packed against one of its neighbours and the game data before it.
///
/// The neighbours are linked like the numbers that lose their lowest bit: 13 to 12, 12 to 8, 8 to 0. Half of them then
/// have the one right before them, and none needs more than [`MOST_LINKS`] others to be read. One that is damaged takes
/// those with it that lean on it: at most the others of its [`TOGETHER`], and later ones that were filled in near them.
///
/// The first of a recording gets the number [`FIRST`], and the start state of the recording is its 0. Otherwise a short
/// recording would have the whole world twice. The next 0 stands alone, so that a damaged beginning does not take
/// everything with it.
const TOGETHER: usize = 16;
const FIRST: usize = 8;
const MOST_LINKS: usize = 4;
/// So many ticks before a state count as just before, and so much of the game data in them.
const JUST_BEFORE: u64 = 600;
const MOST_DATA: usize = 16 << 20;
const MOST_DATA_BLOCKS: usize = 64;
/// As far as the packer looks back, and no reader needs more memory. What is larger is packed alone.
const WINDOW_LOG: u32 = 27;

/// Where another block is, and its checksum.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Link {
    offset: u64,
    checksum: u32,
}

impl Link {
    const SIZE: usize = 12;

    const fn to(block: &Block) -> Self {
        Self { offset: block.offset, checksum: block.checksum }
    }

    fn read(from: &mut Reader<'_>) -> Option<Self> {
        Some(Self { offset: from.u64()?, checksum: from.u32()? })
    }

    fn find(self, blocks: &[Block]) -> Option<Block> {
        let index = blocks.binary_search_by_key(&self.offset, |block| block.offset).ok()?;
        Some(blocks[index]).filter(|block| Self::to(block) == self)
    }
}

/// A neighbour is along the way like the state itself, or a start state of the recording.
#[derive(Debug, Clone, Copy, PartialEq)]
enum Neighbour {
    Jump(Link),
    Start(Link),
}

impl Neighbour {
    /// 0 is none.
    fn read(tag: u8, from: &mut Reader<'_>) -> Option<Option<Self>> {
        Some(match tag {
            0 => None,
            1 => Some(Self::Jump(Link::read(from)?)),
            2 => Some(Self::Start(Link::read(from)?)),
            _ => return None,
        })
    }
}

/// What a state was packed against. It comes before the packed bytes: which kind of neighbour there is, how many blocks of
/// game data, and the link to each.
#[derive(Debug, Clone, Default, PartialEq)]
struct Links {
    neighbour: Option<Neighbour>,
    data: Vec<Link>,
}

impl Links {
    /// Of these, the first two bytes and the neighbour.
    const HEAD: usize = 2 + Link::SIZE;

    fn write(&self, out: &mut Vec<u8>) {
        let (tag, neighbour) = match &self.neighbour {
            None => (0, None),
            Some(Neighbour::Jump(link)) => (1, Some(link)),
            Some(Neighbour::Start(link)) => (2, Some(link)),
        };
        out.extend_from_slice(&[tag, self.data.len() as u8]);
        for link in neighbour.into_iter().chain(&self.data) {
            put_u64(out, link.offset);
            put_u32(out, link.checksum);
        }
    }

    /// The links, and how many bytes they take.
    fn read(bytes: &[u8]) -> Option<(Self, usize)> {
        let mut from = Reader::new(bytes);
        let head = from.take(2)?;
        let (tag, count) = (head[0], usize::from(head[1]));
        let neighbour = Neighbour::read(tag, &mut from)?;
        let data = (0..count).map(|_| Link::read(&mut from)).collect::<Option<Vec<_>>>()?;
        Some((Self { neighbour, data }, 2 + (usize::from(tag != 0) + count) * Link::SIZE))
    }
}

/// What a start state is packed against, see [`Nearby::base_for`].
pub(crate) struct Base {
    links: Links,
    content: Vec<u8>,
}

fn zstd_failed(code: usize) -> io::Error {
    io::Error::other(zstd::zstd_safe::get_error_name(code))
}

/// Packs a start state along the way, against what is like it if there is anything.
pub(crate) fn pack_near(
    kind: FileKind,
    block: Block,
    content: &[u8],
    base: Option<Base>,
) -> io::Result<Packed> {
    let fits = |base: &Base| base.content.len() + content.len() <= 1 << WINDOW_LOG;
    let Some(base) = base.filter(fits) else { return pack(kind, block, content) };
    let window = usize::BITS - (base.content.len() + content.len()).leading_zeros();
    let mut packer = CCtx::create();
    for one in [
        CParameter::CompressionLevel(kind.level()),
        CParameter::WindowLog(window.clamp(10, WINDOW_LOG)),
        CParameter::EnableLongDistanceMatching(true),
    ] {
        packer.set_parameter(one).map_err(zstd_failed)?;
    }
    packer.ref_prefix(&base.content).map_err(zstd_failed)?;
    let mut packed = Vec::with_capacity(compress_bound(content.len()));
    packer.compress2(&mut packed, content).map_err(zstd_failed)?;
    // The game packed it before, and nothing in it looks like anything.
    if packed.len() > content.len() / 10 * 9 {
        return pack(kind, block, content);
    }
    files::crash::fault(Fault::Pack)?;
    let mut stored = Vec::with_capacity(packed.len() + 64);
    base.links.write(&mut stored);
    stored.extend_from_slice(&packed);
    seal(Block { kind: BlockKind::Near, ..block }, content.len(), &stored)
}

/// The start states along the way of a recording, and its game data: what they are packed against.
pub(crate) struct Nearby<'a> {
    pub jumps: (&'a mut Source, &'a [Block]),
    pub game: (&'a mut Source, &'a [Block]),
}

impl Nearby<'_> {
    /// What the next start state at this tick is packed against. `None` if there is nothing, or it cannot be read. It is
    /// then packed alone, so nothing here is an error.
    pub(crate) fn base_for(&mut self, tick: u64) -> Option<Base> {
        let mut links = Links { neighbour: self.neighbour_for(tick), data: Vec::new() };
        let mut size = 0;
        let is_before = |block: &&Block| block.kind == BlockKind::Data && block.first_tick < tick;
        for block in self.game.1.iter().rev().filter(is_before).take(MOST_DATA_BLOCKS) {
            size += block.content as usize;
            if block.last_tick.saturating_add(JUST_BEFORE) < tick || size > MOST_DATA {
                break;
            }
            links.data.push(Link::to(block));
        }
        links.data.reverse();
        let content = self.content_of(&links, 0).ok()??;
        (!content.is_empty()).then_some(Base { links, content })
    }

    fn neighbour_for(&mut self, tick: u64) -> Option<Neighbour> {
        let (file, blocks) = &mut self.jumps;
        let starts = blocks.iter().filter(|block| block.kind.is_start());
        let links = ((starts.clone().count() + FIRST) % TOGETHER).count_ones() as usize;
        // The nearest one, the one that this has as its neighbour, and so on.
        let mut chain = Vec::new();
        match starts.min_by_key(|block| block.first_tick.abs_diff(tick)) {
            Some(nearest) => {
                let mut last = *nearest;
                chain.push(Neighbour::Jump(Link::to(&last)));
                while last.kind == BlockKind::Near && chain.len() <= MOST_LINKS {
                    let mut head = [0; Links::HEAD];
                    if !file.read_at(last.offset + BLOCK_HEADER as u64, &mut head).ok()? {
                        return None;
                    }
                    let Some(next) = Neighbour::read(head[0], &mut Reader::new(&head[2..]))? else { break };
                    chain.push(next);
                    let Neighbour::Jump(link) = next else { break };
                    last = link.find(blocks)?;
                }
            }
            None => {
                let is_before = |block: &&Block| block.kind == BlockKind::Start && block.first_tick <= tick;
                chain.push(Neighbour::Start(Link::to(self.game.1.iter().rev().find(is_before)?)));
            }
        }
        // The one at the end of the chain needs no other, the one before it needs one, and so on.
        chain.get(chain.len() - links.min(chain.len())).copied().filter(|_| links > 0)
    }

    /// Reads and unpacks a start state along the way. `None` if it is damaged, or something that it was packed against.
    pub(crate) fn read(&mut self, block: &Block) -> io::Result<Option<Vec<u8>>> {
        self.read_after(block, 0)
    }

    /// `links` is how many others were packed against this one, one after the other.
    fn read_after(&mut self, block: &Block, links: usize) -> io::Result<Option<Vec<u8>>> {
        if block.kind != BlockKind::Near {
            return read_content(self.jumps.0, block);
        }
        let Some(stored) = read_stored(self.jumps.0, block)? else { return Ok(None) };
        let Some((found, head)) = Links::read(&stored) else { return Ok(None) };
        let Some(base) = self.content_of(&found, links + 1)? else { return Ok(None) };
        let mut unpacker = DCtx::create();
        unpacker.ref_prefix(&base).map_err(zstd_failed)?;
        let mut content = Vec::with_capacity(block.content as usize);
        // Without this one, a jump begins at one before it.
        let is_good = unpacker.decompress(&mut content, stored.get(head..).unwrap_or_default()).is_ok();
        drop(unpacker);
        Ok(is_good.then_some(content))
    }

    /// The neighbour and the game data, one after the other.
    fn content_of(&mut self, links: &Links, so_far: usize) -> io::Result<Option<Vec<u8>>> {
        let data: Option<Vec<_>> = links.data.iter().map(|link| link.find(self.game.1)).collect();
        let Some(data) = data.filter(|data| data.iter().all(|block| block.kind == BlockKind::Data)) else {
            return Ok(None);
        };
        // A file from a stranger may ask for anything.
        let size: usize = data.iter().map(|block| block.content as usize).sum();
        if size > 1 << WINDOW_LOG || so_far > MOST_LINKS + 1 {
            return Ok(None);
        }
        let mut content = Vec::new();
        if let Some(neighbour) = links.neighbour {
            let (Neighbour::Jump(link) | Neighbour::Start(link)) = neighbour;
            let is_jump = matches!(neighbour, Neighbour::Jump(_));
            let found = link.find(if is_jump { self.jumps.1 } else { self.game.1 });
            let Some(block) = found.filter(|block| block.kind.is_start()) else { return Ok(None) };
            let read =
                if is_jump { self.read_after(&block, so_far)? } else { read_content(self.game.0, &block)? };
            let Some(read) = read else { return Ok(None) };
            content = read;
        }
        content.reserve_exact(size);
        for block in &data {
            let Some(read) = read_content(self.game.0, block)? else { return Ok(None) };
            content.extend_from_slice(&read);
        }
        Ok(Some(content))
    }
}

/// All blocks of a file.
#[derive(Debug, Clone, Default)]
pub(crate) struct Blocks {
    pub list: Vec<Block>,
    /// What the writer added to the index. Only in a finished file.
    pub extra: Option<Vec<u8>>,
    /// Where the last whole block ends.
    end: u64,
}

impl Blocks {
    /// Finds the blocks of a file: from the index if it has one, else by going from header to header.
    pub(crate) fn find(file: &mut Source, kind: FileKind) -> Result<Self, Error> {
        let header = check_header(file, kind)?;
        if let Some(blocks) = Self::from_index(file).map_err(failed(&file.path))? {
            return Ok(blocks);
        }
        let blocks = Self::scan(file).map_err(failed(&file.path))?;
        header.fits(&blocks, &file.path)?;
        if header != Header::Good && blocks.list.is_empty() {
            return Err(damaged(&file.path, "nothing in it can be read"));
        }
        Ok(blocks)
    }

    fn scan(file: &mut Source) -> io::Result<Self> {
        let mut blocks = Self { end: FILE_HEADER, ..Self::default() };
        blocks.find_more(file)?;
        Ok(blocks)
    }

    /// Adds the blocks that were written since. Returns whether there are any.
    ///
    /// Where a header is damaged, this looks for the next one, so that damage in the middle does not hide what
    /// comes after it. What is left at the end then has no whole block in it.
    ///
    /// The ticks of a summary only go forward, whatever happened to the recording. A block that goes back counts as damaged:
    /// otherwise a small file could have the same tick a million times.
    pub(crate) fn find_more(&mut self, file: &mut Source) -> io::Result<bool> {
        let length = file.length()?;
        let before = self.list.len();
        loop {
            let next = match block_at(file, self.end, length)? {
                Some(block) => Some(block),
                None => search(file, self.end + 1, length)?,
            };
            match next {
                Some(block) if block.kind != BlockKind::Index => {
                    self.end = block.end_offset();
                    if self.list.last().is_none_or(|last| last.goes_before(&block, file.kind)) {
                        self.list.push(block);
                    }
                }
                _ => break,
            }
        }
        Ok(self.list.len() > before)
    }

    /// Forgets all blocks but the first `count`. The rest is looked for again the next time.
    pub(crate) fn shorten(&mut self, count: usize) {
        if count < self.list.len() {
            self.list.truncate(count);
            self.end = self.list.last().map_or(FILE_HEADER, Block::end_offset);
        }
    }

    /// Reads the index. `None` if there is none, or if it is damaged.
    fn from_index(file: &mut Source) -> io::Result<Option<Self>> {
        let length = file.length()?;
        let Some(trailer_at) = length.checked_sub(TRAILER as u64).filter(|&at| at >= FILE_HEADER) else {
            return Ok(None);
        };
        let mut trailer = [0; TRAILER];
        if !file.read_at(trailer_at, &mut trailer)? {
            return Ok(None);
        }
        let read_trailer = || {
            let mut from = Reader::new(&trailer);
            let (magic, offset, checksum) = (from.take(4)?, from.u64()?, from.u32()?);
            (magic == END_MAGIC && checksum == crc32fast::hash(&trailer[..12])).then_some(offset)
        };
        let Some(offset) = read_trailer() else { return Ok(None) };
        let index = block_at(file, offset, length)?
            .filter(|block| block.kind == BlockKind::Index && block.end_offset() == trailer_at);
        let Some(index) = index else { return Ok(None) };
        let Some(content) = read_content(file, &index)? else { return Ok(None) };
        let read_headers = || {
            let headers = content.get(..index.count as usize * INDEX_ENTRY)?;
            let read = |entry: &[u8; INDEX_ENTRY]| {
                let (offset, header) = entry.split_at(8);
                Block::read(header, u64::from_le_bytes(offset.try_into().ok()?), file.kind)
            };
            let list = headers.as_chunks::<INDEX_ENTRY>().0.iter().map(read).collect::<Option<Vec<_>>>()?;
            // One after the other, as they were written. Otherwise a small file from a stranger could name one block a million
            // times, and whoever reads them all would have a million of it.
            let mut free = FILE_HEADER;
            let is_in_order = list.iter().all(|block: &Block| {
                let fits = (free..offset).contains(&block.offset);
                free = if fits { block.end_offset() } else { free };
                fits
            });
            let goes_forward = list.is_sorted_by(|a, b| a.goes_before(b, file.kind));
            (is_in_order && goes_forward && free <= offset).then(|| Self {
                list,
                extra: Some(content[headers.len()..].to_vec()),
                end: offset,
            })
        };
        Ok(read_headers())
    }
}

/// A file that is being read. A disk can have places that it can never read again. Readers pass over them like
/// over damage. Whoever is about to change a file gets an error instead.
#[derive(Debug)]
pub(crate) struct Source {
    file: File,
    pub path: PathBuf,
    kind: FileKind,
    skips: bool,
}

impl Source {
    /// Opens a file for reading, passing over what cannot be read.
    pub(crate) fn open(path: PathBuf, kind: FileKind) -> io::Result<Self> {
        Ok(Self { file: files::open(&path)?, path, kind, skips: true })
    }

    fn length(&self) -> io::Result<u64> {
        Ok(self.file.metadata()?.len())
    }

    /// Fills the buffer. False if the file ends before, or if this place cannot be read and is to be skipped.
    fn read_at(&mut self, offset: u64, buffer: &mut [u8]) -> io::Result<bool> {
        let mut tries = 0;
        loop {
            match self.read_once(offset, buffer) {
                Ok(()) => return Ok(true),
                Err(error) if error.kind() == ErrorKind::UnexpectedEof => return Ok(false),
                Err(error) if !self.skips => {
                    // With the place, so that the same one can be told from another one the next time.
                    return Err(io::Error::new(error.kind(), format!("byte {offset}: {error}")));
                }
                Err(_) if tries < 2 => {
                    tries += 1;
                    std::thread::sleep(Duration::from_millis(5));
                }
                // One bad place, or no disk any more? Then nothing else can be read either.
                Err(error) => return if self.reads_elsewhere(offset) { Ok(false) } else { Err(error) },
            }
        }
    }

    fn read_once(&mut self, offset: u64, buffer: &mut [u8]) -> io::Result<()> {
        files::crash::fault(Fault::Read)?;
        files::crash::sector(&self.file, offset, buffer.len())?;
        self.file.seek(SeekFrom::Start(offset))?;
        self.file.read_exact(buffer)
    }

    /// Whether some other place far enough from this one can be read.
    fn reads_elsewhere(&mut self, bad: u64) -> bool {
        let Ok(length) = self.length() else { return false };
        let places = (0..16).map(|part| length / 16 * part);
        places.filter(|place| place.abs_diff(bad) >= STEP.min(length / 16)).any(|place| {
            let mut byte = [0];
            self.read_once(place, &mut byte).is_ok()
        })
    }

    /// A stretch of the file. Where something cannot be read, it goes on in small steps and leaves zeros.
    fn window(&mut self, start: u64, length: usize) -> io::Result<Vec<u8>> {
        let mut window = vec![0; length];
        if !self.read_at(start, &mut window)? {
            window.fill(0);
            // Up to where disks begin a new piece, and then piece by piece.
            let (mut at, mut rest) = (start, window.as_mut_slice());
            while !rest.is_empty() {
                let count = ((STEP - at % STEP) as usize).min(rest.len());
                let (step, after) = rest.split_at_mut(count);
                if !self.read_at(at, step)? {
                    step.fill(0);
                }
                at += count as u64;
                rest = after;
            }
        }
        Ok(window)
    }
}

/// Disks lose at least this much at once. Test recordings are much smaller than real ones.
const STEP: u64 = if cfg!(test) { 16 } else { 512 };

/// How a file begins.
#[derive(Debug, Clone, Copy, PartialEq)]
enum Header {
    Good,
    Damaged,
    /// It names a version this Teseract does not know. Or that number is damaged.
    Newer,
}

impl Header {
    /// Whether the version is really newer is for `info.json` to say, which is checked before anything here is
    /// opened. If the blocks can be read, the number is damaged.
    fn fits(self, blocks: &Blocks, path: &Path) -> Result<(), Error> {
        if self == Self::Newer && blocks.list.is_empty() {
            return Err(too_new(files::name_of(path)));
        }
        Ok(())
    }
}

/// Looks at the beginning of a file. Fails if it is ours but of another kind. A file that is too short is one that
/// was just being made.
fn check_header(file: &mut Source, kind: FileKind) -> Result<Header, Error> {
    if file.length().map_err(failed(&file.path))? < FILE_HEADER {
        return Ok(Header::Good);
    }
    let mut header = [0; FILE_HEADER as usize];
    let result = file.read_at(0, &mut header);
    if !result.map_err(failed(&file.path))? {
        return Ok(Header::Damaged);
    }
    let is = |kind: FileKind| header[..8] == *FILE_MAGIC && header[8..12] == *kind.tag();
    if !is(kind) {
        if [FileKind::Game, FileKind::Jumps, FileKind::Summary].into_iter().any(is) {
            return Err(damaged(&file.path, "it is a file of another kind"));
        }
        return Ok(Header::Damaged);
    }
    let version = u32::from_le_bytes([header[12], header[13], header[14], header[15]]);
    Ok(if version > VERSION { Header::Newer } else { Header::Good })
}

/// The block whose header is at this place, if there is a good header and the whole block is in the file.
fn block_at(file: &mut Source, offset: u64, length: u64) -> io::Result<Option<Block>> {
    if offset.checked_add(BLOCK_HEADER as u64).is_none_or(|end| end > length) {
        return Ok(None);
    }
    let mut header = [0; BLOCK_HEADER];
    if !file.read_at(offset, &mut header)? {
        return Ok(None);
    }
    Ok(Block::read(&header, offset, file.kind).filter(|block| block.end_offset() <= length))
}

/// The next whole block from this place on.
fn search(file: &mut Source, from: u64, length: u64) -> io::Result<Option<Block>> {
    const WINDOW: u64 = 1 << 20;
    let mut start = from;
    while start + BLOCK_HEADER as u64 <= length {
        // Windows overlap, so that a beginning across their border is found too.
        let window = file.window(start, (length - start).min(WINDOW) as usize)?;
        for (at, bytes) in window.windows(BLOCK_MAGIC.len()).enumerate() {
            if bytes == BLOCK_MAGIC
                && let Some(block) = block_at(file, start + at as u64, length)?
            {
                return Ok(Some(block));
            }
        }
        if window.len() < WINDOW as usize {
            break;
        }
        start += WINDOW - BLOCK_MAGIC.len() as u64 + 1;
    }
    Ok(None)
}

/// Reads one block as it was packed. `None` if a single bit of it is wrong, or if the disk can never read it and `file`
/// skips such places.
fn read_stored(file: &mut Source, block: &Block) -> io::Result<Option<Vec<u8>>> {
    let mut stored = vec![0; block.stored as usize];
    if !file.read_at(block.offset + BLOCK_HEADER as u64, &mut stored)? {
        return Ok(None);
    }
    Ok((crc32fast::hash(&stored) == block.checksum).then_some(stored))
}

/// Reads and unpacks one block that needs no other. `None` as for [`read_stored`].
pub(crate) fn read_content(file: &mut Source, block: &Block) -> io::Result<Option<Vec<u8>>> {
    let Some(stored) = read_stored(file, block)? else { return Ok(None) };
    // The bytes are the ones that were written, so what goes wrong now, such as too little memory, is no damage.
    Decompressor::new()?.decompress(&stored, block.content as usize).map(Some)
}

pub(crate) fn damaged(path: &Path, why: &str) -> Error {
    Error::internal(format!("{}: {why}", path.display()))
}

/// A file that was opened to go on writing. Nothing in it has changed yet.
#[derive(Debug)]
pub(crate) struct OpenBlocks {
    kind: FileKind,
    file: Source,
    header_is_good: bool,
    length: u64,
    pub blocks: Blocks,
}

impl OpenBlocks {
    /// Opens a file, or makes it if it is not there or was only just being made. Every place that cannot be read
    /// is an error.
    pub(crate) fn open(path: PathBuf, kind: FileKind) -> Result<Self, Error> {
        let file = match OpenOptions::new().read(true).write(true).open(&path) {
            Ok(file) => file,
            Err(error) if error.kind() == ErrorKind::NotFound => return Self::create(path, kind),
            Err(error) => return Err(failed(&path)(error)),
        };
        if file.metadata().map_err(failed(&path))?.len() < FILE_HEADER {
            // Not even its beginning is whole, so nothing was ever in it.
            drop(file);
            files::remove(&path).map_err(failed(&path))?;
            return Self::create(path, kind);
        }
        Self::take_in(Source { file, path, kind, skips: false }, kind)
    }

    /// Opens a file only for reading. `None` if there is nothing in it yet. With `skips`, places that cannot be
    /// read are passed over.
    pub(crate) fn look(path: PathBuf, kind: FileKind, skips: bool) -> Result<Option<Self>, Error> {
        let file = match files::open(&path) {
            Ok(file) => file,
            Err(error) if error.kind() == ErrorKind::NotFound => return Ok(None),
            Err(error) => return Err(failed(&path)(error)),
        };
        if file.metadata().map_err(failed(&path))?.len() < FILE_HEADER {
            return Ok(None);
        }
        Self::take_in(Source { file, path, kind, skips }, kind).map(Some)
    }

    /// An index is not looked at: it goes when the file grows.
    fn take_in(mut file: Source, kind: FileKind) -> Result<Self, Error> {
        let header = check_header(&mut file, kind)?;
        let blocks = Blocks::scan(&mut file).map_err(failed(&file.path))?;
        header.fits(&blocks, &file.path)?;
        let length = file.length().map_err(failed(&file.path))?;
        Ok(Self { kind, file, header_is_good: header == Header::Good, length, blocks })
    }

    fn create(path: PathBuf, kind: FileKind) -> Result<Self, Error> {
        let write = || {
            let mut file = files::create_new(&path, Access::Normal)?;
            files::write_all(&mut file, &file_header(kind))?;
            files::sync(&file)?;
            Ok(file)
        };
        let file = write().map_err(failed(&path))?;
        let blocks = Blocks { end: FILE_HEADER, ..Blocks::default() };
        let file = Source { file, path, kind, skips: false };
        Ok(Self { kind, file, header_is_good: true, length: FILE_HEADER, blocks })
    }

    /// Reads the block with this number. `None` if it is damaged.
    pub(crate) fn read(&mut self, index: usize) -> Result<Option<Vec<u8>>, Error> {
        let Some(block) = self.blocks.list.get(index) else { return Ok(None) };
        read_content(&mut self.file, block).map_err(failed(&self.file.path))
    }

    /// Whether the bytes of the block with this number are good. Quicker than reading it.
    pub(crate) fn is_whole(&mut self, index: usize) -> Result<bool, Error> {
        let Some(block) = self.blocks.list.get(index) else { return Ok(false) };
        let stored = read_stored(&mut self.file, block).map_err(failed(&self.file.path))?;
        Ok(stored.is_some())
    }

    /// Begins an empty file and keeps the old one beside it, as `old-` and its name. An older one that lies there
    /// already is replaced.
    pub(crate) fn set_aside(path: PathBuf, kind: FileKind) -> Result<Self, Error> {
        let beside = path.with_file_name(format!("old-{}", files::name_of(&path)));
        match files::rename(&path, &beside) {
            Err(error) if error.kind() != ErrorKind::NotFound => Err(failed(&path)(error)),
            _ => Self::create(path, kind),
        }
    }

    /// Whether nothing in it looks like ours.
    pub(crate) const fn is_foreign(&self) -> bool {
        !self.header_is_good && self.blocks.list.is_empty()
    }

    /// The error for a file that [is foreign](Self::is_foreign).
    pub(crate) fn unreadable(&self) -> Error {
        damaged(&self.file.path, "nothing in it can be read")
    }

    /// Goes on writing after the first `count` blocks. What lies behind them is cut off: only for blocks that
    /// will come again. If `reached` is false, something that was promised is missing behind them: then bytes
    /// that cannot be read stay as they are, and new blocks come after them.
    pub(crate) fn go_on(mut self, count: usize, reached: bool) -> Result<BlockWriter, Error> {
        let first_cut = self.blocks.list.get(count).map(|block| block.offset);
        self.blocks.list.truncate(count);
        let end = self.blocks.list.last().map_or(FILE_HEADER, Block::end_offset);
        self.blocks.end = if reached { end } else { first_cut.unwrap_or(self.length) };
        if self.blocks.end < self.length {
            self.file.file.set_len(self.blocks.end).map_err(failed(&self.file.path))?;
        }
        self.into_writer()
    }

    /// Writes only behind everything that is there, and counts the first `count` blocks. A foreign file is left
    /// alone altogether.
    pub(crate) fn only_add(mut self, count: usize) -> Result<BlockWriter, Error> {
        self.blocks.list.truncate(count);
        self.blocks.end = self.length;
        self.into_writer()
    }

    fn into_writer(self) -> Result<BlockWriter, Error> {
        let is_ours = !self.is_foreign();
        let Source { mut file, path, .. } = self.file;
        if is_ours && !self.header_is_good {
            let start = file.seek(SeekFrom::Start(0));
            let header = file_header(self.kind);
            start.and_then(|_| files::write_all(&mut file, &header)).map_err(failed(&path))?;
        }
        Ok(BlockWriter { path, kind: self.kind, file, blocks: self.blocks, is_ours })
    }
}

fn file_header(kind: FileKind) -> Vec<u8> {
    let mut header = Vec::with_capacity(FILE_HEADER as usize);
    header.extend_from_slice(FILE_MAGIC);
    header.extend_from_slice(kind.tag());
    put_u32(&mut header, VERSION);
    header
}

/// Adds blocks to a file.
#[derive(Debug)]
pub(crate) struct BlockWriter {
    path: PathBuf,
    kind: FileKind,
    file: File,
    blocks: Blocks,
    /// If not, nothing is written to it.
    is_ours: bool,
}

impl BlockWriter {
    pub(crate) fn blocks(&self) -> &[Block] {
        &self.blocks.list
    }

    /// The same file for reading. Whoever writes looks for the end first, so it does no harm that both move the same
    /// place.
    pub(crate) fn source(&self) -> io::Result<Source> {
        Ok(Source { file: self.file.try_clone()?, path: self.path.clone(), kind: self.kind, skips: false })
    }

    /// Adds one block. If this fails, the file is as before and the same block can be tried again.
    pub(crate) fn add(&mut self, packed: &Packed) -> Result<(), Error> {
        self.write(&packed.bytes)?;
        let block = Block { offset: self.blocks.end, ..packed.block };
        self.blocks.end = block.end_offset();
        self.blocks.list.push(block);
        Ok(())
    }

    /// Takes back the last blocks because the disk may not have them. They must be added again.
    pub(crate) fn take_back(&mut self, count: usize) {
        let keep = self.blocks.list.len().saturating_sub(count);
        if let Some(first) = self.blocks.list.get(keep) {
            self.blocks.end = first.offset;
            self.blocks.list.truncate(keep);
            // If this fails, the same place is written over all the same.
            let _ = self.file.set_len(self.blocks.end);
        }
    }

    fn write(&mut self, bytes: &[u8]) -> Result<(), Error> {
        let end = self.blocks.end;
        let written = self
            .file
            .seek(SeekFrom::Start(end))
            .and_then(|_| files::write_all(&mut self.file, bytes))
            .map_err(failed(&self.path));
        if written.is_err() {
            let _ = self.file.set_len(end);
        }
        written
    }

    /// Waits until everything added is really on the disk.
    pub(crate) fn sync(&self) -> Result<(), Error> {
        files::sync(&self.file).map_err(failed(&self.path))
    }

    /// Writes the index, which makes opening quick. The file is complete without it.
    pub(crate) fn finish(mut self, extra: &[u8]) -> Result<(), Error> {
        if !self.is_ours {
            return Ok(());
        }
        let mut content = Vec::with_capacity(self.blocks.list.len() * INDEX_ENTRY + extra.len());
        for block in &self.blocks.list {
            put_u64(&mut content, block.offset);
            block.write(&mut content);
        }
        content.extend_from_slice(extra);
        let count = self.blocks.list.len() as u32;
        let index = Block::new(BlockKind::Index, 0, count, (0, 0));
        let mut bytes = pack(self.kind, index, &content).map_err(failed(&self.path))?.bytes;
        let start = bytes.len();
        bytes.extend_from_slice(END_MAGIC);
        put_u64(&mut bytes, self.blocks.end);
        let checksum = crc32fast::hash(&bytes[start..]);
        put_u32(&mut bytes, checksum);
        self.write(&bytes)?;
        self.sync()
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    /// Whether a header with this content and this many records counts, in a file of this kind.
    fn counts(file: FileKind, kind: BlockKind, first: u64, count: u32, content: usize) -> bool {
        let last = (first + u64::from(count)).saturating_sub(1);
        let block = Block { content: content as u32, ..Block::new(kind, first, count, (first, last)) };
        is_believed(file, block)
    }

    fn is_believed(file: FileKind, block: Block) -> bool {
        let mut bytes = Vec::new();
        block.write(&mut bytes);
        Block::read(&bytes, 0, file).is_some()
    }

    #[test]
    fn a_header_that_no_recording_has_is_not_believed() {
        use BlockKind::*;
        use FileKind::*;
        const MB: usize = 1 << 20;
        for (file, kind, count, most) in [
            // One step of the link, whatever is in it.
            (Game, Start, 1, 256 * MB + 26),
            (Jumps, Start, 1, 256 * MB + 26),
            (Game, Data, 1, 256 * MB + 26),
            (Game, Data, 2, 8 * MB),
            (Game, Mark, 0, 30),
            (Summary, Data, BLOCK_TICKS as u32, 64 * MB),
            (Summary, Index, 9, 64 * MB),
        ] {
            assert!(counts(file, kind, 0, count, most), "{file:?} {kind:?}");
            assert!(!counts(file, kind, 0, count, most + 100), "{file:?} {kind:?}");
        }
        assert!(!counts(Game, Start, 0, 2, 9));
        assert!(!counts(Summary, Data, 0, BLOCK_TICKS as u32 + 1, 9));
        // Counting alone fills the memory too. A summary may go on for as long as it likes.
        assert!(counts(Game, Data, MOST_CHUNKS - 9, 9, 9));
        assert!(!counts(Game, Data, MOST_CHUNKS - 9, 10, 9));
        assert!(!counts(Jumps, Start, MOST_CHUNKS, 1, 9));
        assert!(counts(Summary, Data, 1 << 40, 9, 9));
        // Whoever reads a summary goes from tick to tick of a block, so their number has to be true.
        assert!(!counts(Summary, Data, 5, 0, 9));
        for kind in [Mark, Start, Near] {
            assert!(!counts(Summary, kind, 5, 1, 9), "{kind:?}");
        }
        for ticks in [(5, 14), (5, 12), (4, 13), (5, u64::MAX)] {
            assert!(!is_believed(Summary, Block::new(Data, 5, 9, ticks)), "{ticks:?}");
        }
        assert!(is_believed(Summary, Block::new(Data, 5, 9, (5, 13))));
    }
}
