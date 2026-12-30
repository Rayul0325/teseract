use std::fmt;
use std::str::FromStr;

use serde::{Deserialize, Serialize};

use crate::names::serde_as_text;
use crate::{Error, Text};

/// x (east), y (up), z (south), in blocks.
pub type Vec3 = [f64; 3];

/// What every list tool answers.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ListResult<T> {
    /// This page.
    pub items: Vec<T>,
    /// Pass it as `cursor` to get the next page. `null` on the last page.
    pub next_cursor: Option<String>,
}

/// A color, written as `#rrggbb` in small letters.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct Color(String);

serde_as_text!(Color);

impl Color {
    /// `#rrggbb`
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

/// Used when nobody chose a color.
impl Default for Color {
    fn default() -> Self {
        Self("#e0b040".to_owned())
    }
}

impl fmt::Display for Color {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl FromStr for Color {
    type Err = Error;

    fn from_str(text: &str) -> Result<Self, Error> {
        match text.strip_prefix('#') {
            Some(hex) if hex.len() == 6 && hex.bytes().all(|b| b.is_ascii_hexdigit()) => {
                Ok(Self(text.to_ascii_lowercase()))
            }
            _ => Err(Error::invalid(
                Text::new(format!("색으로 읽을 수 없어요: {text}."), format!("This is not a color: {text}.")),
                Text::new("#ff8800처럼 써 주세요.", "Write it like #ff8800."),
            )),
        }
    }
}
