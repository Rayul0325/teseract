use std::fmt;
use std::str::FromStr;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use crate::names::serde_as_text;
use crate::{Error, Text};

const DAY_MS: u64 = 86_400_000;
/// 9999-12-31T23:59:59.999Z, the last moment with a four-digit year.
const LAST_MS: u64 = 253_402_300_799_999;

/// A moment in real time, in milliseconds. Written as `2026-12-24T01:02:03.004Z`, always UTC.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct Timestamp(u64);

serde_as_text!(Timestamp);

impl Timestamp {
    /// The present moment.
    pub fn now() -> Self {
        SystemTime::now().into()
    }

    /// Milliseconds since 1970.
    pub const fn unix_millis(self) -> u64 {
        self.0
    }

    /// How long ago `earlier` was. Zero if it is not earlier, for example after a clock change.
    pub const fn since(self, earlier: Self) -> Duration {
        Duration::from_millis(self.0.saturating_sub(earlier.0))
    }
}

/// Moments outside the years 1970 to 9999 become the nearest one inside.
impl From<SystemTime> for Timestamp {
    fn from(time: SystemTime) -> Self {
        let millis = time.duration_since(UNIX_EPOCH).unwrap_or_default().as_millis();
        Self(u64::try_from(millis).unwrap_or(LAST_MS).min(LAST_MS))
    }
}

impl fmt::Display for Timestamp {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let (year, month, day) = date_of(self.0 / DAY_MS);
        let ms = self.0 % DAY_MS;
        let (hour, minute, second) = (ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60);
        write!(f, "{year:04}-{month:02}-{day:02}T{hour:02}:{minute:02}:{second:02}.{:03}Z", ms % 1000)
    }
}

impl FromStr for Timestamp {
    type Err = Error;

    fn from_str(text: &str) -> Result<Self, Error> {
        parse(text).map(Self).ok_or_else(|| {
            Error::invalid(
                Text::new(
                    format!("시각으로 읽을 수 없어요: {text}."),
                    format!("This is not a time: {text}."),
                ),
                Text::new(
                    "2026-12-24T01:02:03Z처럼 세계 표준시로 써 주세요.",
                    "Write it in UTC, like 2026-12-24T01:02:03Z.",
                ),
            )
        })
    }
}

/// Reads `YYYY-MM-DDTHH:MM:SS`, any number of decimals (cut to milliseconds), and `Z`.
fn parse(text: &str) -> Option<u64> {
    let (whole, decimals) = match text.strip_suffix('Z')?.split_once('.') {
        Some((whole, decimals)) if !decimals.is_empty() => (whole, decimals),
        Some(_) => return None,
        None => (text.strip_suffix('Z')?, "0"),
    };
    let number = |s: &str| if s.bytes().all(|b| b.is_ascii_digit()) { s.parse::<u64>().ok() } else { None };
    if whole.len() != 19 || !decimals.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let part = |from: usize, to: usize| number(whole.get(from..to)?);
    for (at, mark) in [(4, "-"), (7, "-"), (10, "T"), (13, ":"), (16, ":")] {
        if whole.get(at..at + 1)? != mark {
            return None;
        }
    }
    let date = (part(0, 4)?, part(5, 7)?, part(8, 10)?);
    let (hour, minute, second) = (part(11, 13)?, part(14, 16)?, part(17, 19)?);
    if date.0 < 1970 || !(1..=12).contains(&date.1) || !(1..=31).contains(&date.2) {
        return None;
    }
    let day = day_of(date);
    if date_of(day) != date || hour > 23 || minute > 59 || second > 59 {
        return None;
    }
    let millis = number(&format!("{decimals:0<3}")[..3])?;
    Some(day * DAY_MS + (hour * 3600 + minute * 60 + second) * 1000 + millis)
}

// The two functions below count days with years that begin in March, so that the leap day comes last.
// 719_468 is the number of days from 0000-03-01 to 1970-01-01, and 146_097 the days in 400 years.

/// Year, month and day of a day counted from 1970-01-01.
const fn date_of(day: u64) -> (u64, u64, u64) {
    let day = day + 719_468;
    let (era, day) = (day / 146_097, day % 146_097);
    let year = (day - day / 1_460 + day / 36_524 - day / 146_096) / 365;
    let day = day - (365 * year + year / 4 - year / 100);
    let month = (5 * day + 2) / 153;
    let date = day - (153 * month + 2) / 5 + 1;
    let (month, next) = if month < 10 { (month + 3, 0) } else { (month - 9, 1) };
    (era * 400 + year + next, month, date)
}

/// The reverse of [`date_of`], for years from 1970.
const fn day_of((year, month, date): (u64, u64, u64)) -> u64 {
    let (year, month) = if month > 2 { (year, month - 3) } else { (year - 1, month + 9) };
    let (era, year) = (year / 400, year % 400);
    era * 146_097 + year * 365 + year / 4 - year / 100 + (153 * month + 2) / 5 + date - 1 - 719_468
}
