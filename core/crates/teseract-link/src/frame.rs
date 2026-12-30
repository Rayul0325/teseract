//! How messages are cut on the wire: two sizes, a JSON head, a part of plain bytes.

use std::io::{ErrorKind, Read, Write};

use crate::LinkError;

/// The first 8 bytes a game sends, once per connection.
pub const PREAMBLE: &[u8; 8] = b"TESERACT";
/// The largest head.
pub const MAX_HEAD: u32 = 16 << 20;
/// The largest body.
pub const MAX_BODY: u32 = 64 << 20;
/// Cut larger things into pieces of about this size, so that short messages get through in between.
pub const PIECE: usize = 1 << 20;

/// The largest sizes a reader accepts.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Limits {
    /// For the JSON head.
    pub head: u32,
    /// For the plain bytes.
    pub body: u32,
}

/// Once both sides know each other.
pub const LIMITS: Limits = Limits { head: MAX_HEAD, body: MAX_BODY };
/// Before that.
pub const HANDSHAKE_LIMITS: Limits = Limits { head: 64 << 10, body: 0 };

/// The JSON head and the plain bytes of one message.
pub type Frame = (Vec<u8>, Vec<u8>);

/// Reads one message. `None` when the other side closed between two messages.
/// Fails with [`LinkError::Closed`] when it closed in the middle of one.
pub fn read_frame(from: &mut impl Read, limits: Limits) -> Result<Option<Frame>, LinkError> {
    let mut sizes = [0; 8];
    let mut have = 0;
    while have < sizes.len() {
        match from.read(&mut sizes[have..]) {
            Ok(0) if have == 0 => return Ok(None),
            Ok(0) => return Err(LinkError::Closed),
            Ok(n) => have += n,
            Err(error) if error.kind() == ErrorKind::Interrupted => {}
            Err(error) => return Err(error.into()),
        }
    }
    let [a, b, c, d, e, f, g, h] = sizes;
    let head = allowed("head", u32::from_le_bytes([a, b, c, d]), limits.head)?;
    let body = allowed("body", u32::from_le_bytes([e, f, g, h]), limits.body)?;
    Ok(Some((exactly(from, head)?, exactly(from, body)?)))
}

fn allowed(part: &'static str, size: u32, limit: u32) -> Result<usize, LinkError> {
    if size > limit {
        return Err(LinkError::TooLarge { part, size: size.into(), limit: limit.into() });
    }
    Ok(size as usize)
}

/// Memory grows with what really arrives, so a wrong size alone costs nothing.
fn exactly(from: &mut impl Read, size: usize) -> Result<Vec<u8>, LinkError> {
    let mut bytes = Vec::with_capacity(size.min(PIECE));
    from.take(size as u64).read_to_end(&mut bytes)?;
    if bytes.len() == size { Ok(bytes) } else { Err(LinkError::Closed) }
}

/// Writes one message.
pub fn write_frame(to: &mut impl Write, head: &[u8], body: &[u8]) -> Result<(), LinkError> {
    let mut start = Vec::with_capacity(8 + head.len() + if body.len() <= PIECE { body.len() } else { 0 });
    start.extend_from_slice(&size("head", head, MAX_HEAD)?.to_le_bytes());
    start.extend_from_slice(&size("body", body, MAX_BODY)?.to_le_bytes());
    start.extend_from_slice(head);
    // One write for a small message is quicker than two.
    if body.len() <= PIECE {
        start.extend_from_slice(body);
        to.write_all(&start)?;
    } else {
        to.write_all(&start)?;
        to.write_all(body)?;
    }
    Ok(())
}

pub(crate) fn size(part: &'static str, bytes: &[u8], limit: u32) -> Result<u32, LinkError> {
    u32::try_from(bytes.len()).ok().filter(|size| *size <= limit).ok_or(LinkError::TooLarge {
        part,
        size: bytes.len() as u64,
        limit: limit.into(),
    })
}
