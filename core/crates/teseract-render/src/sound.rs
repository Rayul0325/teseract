//! The sound of a video. While frames are drawn it is kept as plain samples in one file, and only when all are there
//! it is made quiet enough and encoded in one go. So there is no joint in it, however often the video was paused.

use std::collections::VecDeque;
use std::fs::File;
use std::io::{self, BufReader, BufWriter, Read, Write};
use std::path::Path;

use teseract_link::{SoundFormat, SoundShape};

/// The sound a game is asked for. Louder than full volume is possible with it, which happens when many sounds come
/// together: [`Limiter`] brings that down without distortion.
pub(crate) const SOUND: SoundShape = SoundShape { rate: 48_000, channels: 2, format: SoundFormat::F32le };
/// Left and right, 4 bytes each.
pub(crate) const SAMPLE_BYTES: u64 = 8;

/// The volume goes down over this many samples before a loud moment: 5 ms.
const AHEAD: usize = 240;
/// How much of the missing volume comes back with each sample. It takes about a tenth of a second.
const BACK: f64 = 1.0 / 4_800.0;
/// Whole numbers, so that adding and taking away again leaves exactly nothing.
const UNIT: f64 = (1_u64 << 40) as f64;

/// Turns loud moments down, and leaves everything else exactly as it is and exactly where it is.
///
/// For each sample there is a largest volume at which it still fits. The volume follows the smallest of these
/// over the next 5 ms, comes back slowly, and is then averaged over 5 ms so that it never jumps.
struct Limiter {
    /// Samples not given out yet.
    waiting: VecDeque<[f32; 2]>,
    /// Smallest volumes ahead: number of the sample, and what is missing to full volume. Only those that can still
    /// matter, the largest first.
    loud: VecDeque<(u64, u64)>,
    /// What was missing at the last [`AHEAD`] + 1 steps, and the sum.
    recent: VecDeque<u64>,
    sum: u64,
    missing: u64,
    taken: u64,
}

impl Limiter {
    fn new() -> Self {
        Self {
            waiting: VecDeque::with_capacity(AHEAD + 1),
            loud: VecDeque::new(),
            recent: std::iter::repeat_n(0, AHEAD + 1).collect(),
            sum: 0,
            missing: 0,
            taken: 0,
        }
    }

    /// Takes the next sample and returns the one from [`AHEAD`] samples ago, once there is one.
    fn push(&mut self, sample: [f32; 2]) -> Option<[f32; 2]> {
        // A broken number would be a loud crack at best.
        let sample = sample.map(|side| if side.is_finite() { side } else { 0.0 });
        let peak = f64::from(sample[0].abs().max(sample[1].abs()));
        let missing = if peak > 1.0 { ((1.0 - 1.0 / peak) * UNIT).ceil() as u64 } else { 0 };
        while self.loud.back().is_some_and(|(_, other)| *other <= missing) {
            self.loud.pop_back();
        }
        self.loud.push_back((self.taken, missing));
        if self.loud.front().is_some_and(|(at, _)| at + (AHEAD as u64) < self.taken) {
            self.loud.pop_front();
        }
        self.taken += 1;

        let back = (self.missing as f64 * (1.0 - BACK)) as u64;
        // A millionth is far below what 24 bits can hold.
        let back = if (back as f64) < UNIT / 1e6 { 0 } else { back };
        self.missing = self.loud.front().map_or(0, |(_, missing)| *missing).max(back);
        self.recent.push_back(self.missing);
        self.sum = self.sum + self.missing - self.recent.pop_front().unwrap_or_default();

        self.waiting.push_back(sample);
        if self.waiting.len() <= AHEAD {
            return None;
        }
        let sample = self.waiting.pop_front()?;
        if self.sum == 0 {
            return Some(sample);
        }
        let volume = 1.0 - self.sum as f64 / (AHEAD + 1) as f64 / UNIT;
        Some(sample.map(|side| (f64::from(side) * volume) as f32))
    }
}

/// Reads the first `samples` of a file of plain samples, brings loud moments down, and gives them to `each`.
fn limited(from: &Path, samples: u64, mut each: impl FnMut([f32; 2]) -> io::Result<()>) -> io::Result<()> {
    let mut file = BufReader::with_capacity(1 << 18, File::open(from)?);
    let mut limiter = Limiter::new();
    for _ in 0..samples {
        let mut bytes = [0; SAMPLE_BYTES as usize];
        file.read_exact(&mut bytes)?;
        let [l0, l1, l2, l3, r0, r1, r2, r3] = bytes;
        let sample = [f32::from_le_bytes([l0, l1, l2, l3]), f32::from_le_bytes([r0, r1, r2, r3])];
        if let Some(sample) = limiter.push(sample) {
            each(sample)?;
        }
    }
    // Silence at the end pushes the last samples out.
    let mut left = samples.min(AHEAD as u64);
    while left > 0 {
        if let Some(sample) = limiter.push([0.0; 2]) {
            each(sample)?;
            left -= 1;
        }
    }
    Ok(())
}

/// Writes the sound for the encoder: plain samples as in the file, but never too loud.
pub(crate) fn write_plain(from: &Path, samples: u64, to: impl Write) -> io::Result<()> {
    let mut to = BufWriter::with_capacity(1 << 16, to);
    limited(from, samples, |[left, right]| {
        to.write_all(&left.to_le_bytes())?;
        to.write_all(&right.to_le_bytes())
    })?;
    to.flush()
}

/// Writes a WAV file with 16 bits for each sample, which every program opens. `go_on` is asked now and then.
pub(crate) fn write_wav(
    from: &Path,
    samples: u64,
    to: &Path,
    mut go_on: impl FnMut() -> io::Result<()>,
) -> io::Result<()> {
    const FRAME: u32 = 4;
    let mut file = BufWriter::with_capacity(1 << 18, File::create(to)?);
    // The format has 32 bits for the size: over six hours of sound. Programs read a longer file to its end.
    let size = u32::try_from(samples * u64::from(FRAME)).unwrap_or(u32::MAX - 36);
    file.write_all(b"RIFF")?;
    file.write_all(&(size + 36).to_le_bytes())?;
    file.write_all(b"WAVEfmt ")?;
    file.write_all(&16_u32.to_le_bytes())?;
    file.write_all(&1_u16.to_le_bytes())?;
    file.write_all(&2_u16.to_le_bytes())?;
    file.write_all(&SOUND.rate.to_le_bytes())?;
    file.write_all(&(SOUND.rate * FRAME).to_le_bytes())?;
    file.write_all(&4_u16.to_le_bytes())?;
    file.write_all(&16_u16.to_le_bytes())?;
    file.write_all(b"data")?;
    file.write_all(&size.to_le_bytes())?;
    let mut count = 0_u32;
    limited(from, samples, |sample| {
        count = count.wrapping_add(1);
        if count.is_multiple_of(1 << 16) {
            go_on()?;
        }
        for side in sample {
            let value = (f64::from(side) * 32_768.0).round().clamp(-32_768.0, 32_767.0) as i16;
            file.write_all(&value.to_le_bytes())?;
        }
        Ok(())
    })?;
    file.into_inner().map_err(io::IntoInnerError::into_error)?.sync_all()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn through(samples: &[[f32; 2]]) -> Vec<[f32; 2]> {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("sound");
        let bytes: Vec<u8> = samples.iter().flatten().flat_map(|side| side.to_le_bytes()).collect();
        std::fs::write(&path, bytes).unwrap();
        let mut out = Vec::new();
        limited(&path, samples.len() as u64, |sample| {
            out.push(sample);
            Ok(())
        })
        .unwrap();
        out
    }

    fn tone(at: usize, volume: f32) -> f32 {
        (at as f32 * 0.0576).sin() * volume
    }

    #[test]
    fn sound_that_fits_is_not_touched() {
        for length in [0, 1, 239, 240, 241, 5_000] {
            let samples: Vec<_> = (0..length).map(|i| [tone(i, 1.0), -tone(i, 0.3)]).collect();
            assert_eq!(through(&samples), samples);
        }
    }

    #[test]
    fn loud_moments_fit_without_a_jump_and_the_rest_comes_back() {
        let volume = |i: usize| if (20_000..21_000).contains(&i) { 3.0 } else { 0.5 };
        let samples: Vec<_> = (0..90_000).map(|i| [tone(i, volume(i)), tone(i, 0.25)]).collect();
        let out = through(&samples);
        assert_eq!(out.len(), samples.len());
        assert!(out.iter().flatten().all(|side| side.abs() <= 1.0));
        // Everything before is the same, and long after it is again.
        assert_eq!(out[..19_000], samples[..19_000]);
        assert_eq!(out[89_000..], samples[89_000..]);
        // The quiet side shows the volume: it never changes by more than a little from one sample to the next.
        let volumes: Vec<f32> = (0..samples.len())
            .filter(|i| samples[*i][1].abs() > 0.1)
            .map(|i| out[i][1] / samples[i][1])
            .collect();
        assert!(volumes.windows(2).all(|pair| (pair[0] - pair[1]).abs() < 0.05));
        assert!(volumes.iter().any(|volume| *volume < 0.4));
    }

    #[test]
    fn broken_numbers_become_silence() {
        assert_eq!(through(&[[f32::NAN, 0.5], [f32::INFINITY, 0.5]]), [[0.0, 0.5], [0.0, 0.5]]);
    }

    #[test]
    fn a_wav_file_has_every_sample() {
        let dir = tempfile::tempdir().unwrap();
        let (raw, wav) = (dir.path().join("raw"), dir.path().join("a.wav"));
        let values = [0_i16, 1, -1, 32_767, -32_768, 12_345];
        let bytes: Vec<u8> = values.iter().flat_map(|v| (f32::from(*v) / 32_768.0).to_le_bytes()).collect();
        std::fs::write(&raw, bytes).unwrap();
        write_wav(&raw, 3, &wav, || Ok(())).unwrap();
        let file = std::fs::read(&wav).unwrap();
        assert_eq!(file.len(), 44 + 12);
        assert_eq!(&file[..4], b"RIFF");
        assert_eq!(u32::from_le_bytes(*file[4..].first_chunk().unwrap()) as usize, file.len() - 8);
        let read: Vec<i16> =
            file[44..].as_chunks::<2>().0.iter().map(|bytes| i16::from_le_bytes(*bytes)).collect();
        assert_eq!(read, values);
    }
}
