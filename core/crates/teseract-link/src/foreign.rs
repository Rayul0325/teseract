/// Writes the body of a [`crate::StreamItem::Import`]: things of a recording of another mod, one after the other. Each is a kind (1
/// byte), a length (4 bytes) and so many bytes. Every body holds whole things.
#[derive(Debug, Default)]
pub struct ForeignItems(Vec<u8>);

/// The kinds.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum ForeignKind {
    /// A whole new state begins. One byte: 1 if it is the first one of the recording, 0 if it comes after a cut.
    Begins = 1,
    /// The state is complete.
    Begun = 2,
    /// A packet of the configuration phase, with its number.
    Configuration = 3,
    /// A packet of the game, with its number.
    Packet = 4,
    /// Something the other mod writes down in its own way: its name, a 0, and the rest.
    Action = 5,
    /// A tick ends.
    Tick = 6,
    /// The file is damaged from here on. The last one.
    Damaged = 7,
}

impl ForeignItems {
    /// Adds one thing, which may come in parts.
    pub fn add(&mut self, kind: ForeignKind, parts: &[&[u8]]) {
        let length = parts.iter().map(|part| part.len()).sum::<usize>();
        self.0.push(kind as u8);
        self.0.extend(u32::try_from(length).unwrap_or(u32::MAX).to_le_bytes());
        parts.iter().for_each(|part| self.0.extend_from_slice(part));
    }

    /// So many bytes are in it.
    pub fn len(&self) -> usize {
        self.0.len()
    }

    /// Whether nothing is in it.
    pub fn is_empty(&self) -> bool {
        self.0.is_empty()
    }

    /// The body. It is empty afterwards.
    pub fn take(&mut self) -> Vec<u8> {
        std::mem::take(&mut self.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_body_is_kinds_lengths_and_bytes() {
        let mut items = ForeignItems::default();
        items.add(ForeignKind::Action, &[b"name", &[0], &[7, 8]]);
        items.add(ForeignKind::Tick, &[]);
        assert_eq!(items.take(), [&[5, 7, 0, 0, 0][..], b"name", &[0, 7, 8], &[6, 0, 0, 0, 0]].concat());
        assert!(items.is_empty());
    }
}
