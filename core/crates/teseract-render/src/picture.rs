//! From the pixels of the game to what an encoder takes.
//!
//! The core does this itself and does not leave it to ffmpeg: the colors are then the same with every version of
//! ffmpeg, and less than half as many bytes go to the other program.

/// A picture as the game gives it: red, green, blue and one byte to ignore, row by row.
#[derive(Clone, Copy)]
pub(crate) struct Picture<'a> {
    pub(crate) pixels: &'a [u8],
    pub(crate) width: usize,
    pub(crate) height: usize,
    /// The first row is the lowest one.
    pub(crate) bottom_up: bool,
}

impl<'a> Picture<'a> {
    /// Row `y`, counted from the top.
    fn row(&self, y: usize) -> &'a [u8] {
        let y = if self.bottom_up { self.height - 1 - y } else { y };
        let bytes = self.width * 4;
        self.pixels.get(y * bytes..(y + 1) * bytes).unwrap_or_default()
    }
}

/// What an encoder takes.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub(crate) enum Layout {
    /// For video: brightness for every pixel, then color for every 2 x 2 pixels (NV12), in BT.709 and
    /// the range 16 to 235 that players expect.
    Video,
    /// For PNG: red, green and blue, unchanged.
    Rgb,
}

impl Layout {
    pub(crate) const fn bytes(self, width: u32, height: u32) -> usize {
        let pixels = width as usize * height as usize;
        match self {
            Self::Video => pixels + pixels / 2,
            Self::Rgb => pixels * 3,
        }
    }
}

/// Turns pictures into what an encoder takes. The rows do not need each other, so several threads share a large picture, and
/// the bytes are the same however many there are.
pub(crate) struct Converter {
    /// One for each thread.
    parts: Vec<Rows>,
}

/// So many threads at most. More would not be quicker: by then the game or the encoder is what takes the time.
const THREADS: usize = 4;
/// Fewer pixels than this are not worth another thread.
const EACH: usize = 1 << 18;

impl Default for Converter {
    fn default() -> Self {
        // The game and the encoder want some, too.
        let threads = std::thread::available_parallelism().map_or(1, |all| (all.get() / 2).clamp(1, THREADS));
        Self::with(threads)
    }
}

/// Works on two rows at a time and keeps its memory between pictures.
#[derive(Default)]
struct Rows {
    /// Red and blue of two rows added up, blue in the upper half. One more at each end.
    red_blue: Vec<u32>,
    green: Vec<u32>,
}

/// Fractions are counted in 1/32768. With 15 bits every multiplication fits into the quick ones that all processors
/// have for many numbers at once.
const BITS: u32 = 15;
const HALF: i32 = 1 << (BITS - 1);

const fn part(share: f64, range: f64) -> i32 {
    let value = share * range / 255.0 * (1 << BITS) as f64;
    (if value < 0.0 { value - 0.5 } else { value + 0.5 }) as i32
}

/// How much red, green and blue make up each value: ITU-R BT.709.
const Y: [i32; 3] = [part(0.2126, 219.0), part(0.7152, 219.0), part(0.0722, 219.0)];
const CB: [i32; 3] =
    [part(-0.2126 / 1.8556, 224.0), part(-0.7152 / 1.8556, 224.0), part(0.9278 / 1.8556, 224.0)];
const CR: [i32; 3] =
    [part(0.7874 / 1.5748, 224.0), part(-0.7152 / 1.5748, 224.0), part(-0.0722 / 1.5748, 224.0)];

impl Converter {
    fn with(threads: usize) -> Self {
        Self { parts: (0..threads).map(|_| Rows::default()).collect() }
    }

    /// Writes the picture into `out`, upright.
    pub(crate) fn convert(&mut self, picture: Picture<'_>, layout: Layout, out: &mut Vec<u8>) {
        out.resize(layout.bytes(picture.width as u32, picture.height as u32), 0);
        match layout {
            Layout::Rgb => rgb(picture, out),
            Layout::Video => self.video(picture, out),
        }
    }

    fn video(&mut self, picture: Picture<'_>, out: &mut [u8]) {
        let (width, height) = (picture.width, picture.height);
        let (bright, color) = out.split_at_mut(width * height);
        let threads = (width * height / EACH).clamp(1, self.parts.len().max(1));
        // Rows of color. Each belongs to two of brightness.
        let share = (height / 2).div_ceil(threads).max(1);
        let work = self
            .parts
            .iter_mut()
            .zip(bright.chunks_mut(2 * share * width).zip(color.chunks_mut(share * width)));
        let mut work = work
            .enumerate()
            .map(|(at, (rows, (bright, color)))| move || rows.convert(picture, at * share, bright, color));
        // This thread takes the first part itself.
        let first = work.next();
        std::thread::scope(|scope| {
            for part in work {
                scope.spawn(part);
            }
            if let Some(mut first) = first {
                first();
            }
        });
    }
}

impl Rows {
    /// Everything from the row of color `from` on, as far as there is room for it.
    fn convert(&mut self, picture: Picture<'_>, from: usize, bright: &mut [u8], color: &mut [u8]) {
        let width = picture.width;
        for (y, row) in (2 * from..).zip(bright.chunks_exact_mut(width)) {
            for (pixel, out) in picture.row(y).as_chunks::<4>().0.iter().zip(row) {
                *out = brightness(u32::from_le_bytes(*pixel));
            }
        }
        self.red_blue.resize(width + 2, 0);
        self.green.resize(width + 2, 0);
        for (y, row) in (from..).zip(color.chunks_exact_mut(width)) {
            self.add_up(picture.row(2 * y), picture.row(2 * y + 1));
            self.colors(row);
        }
    }

    fn add_up(&mut self, upper: &[u8], lower: &[u8]) {
        let rows = upper.as_chunks::<4>().0.iter().zip(lower.as_chunks::<4>().0);
        let sums = self.red_blue.iter_mut().skip(1).zip(self.green.iter_mut().skip(1));
        for ((a, b), (red_blue, green)) in rows.zip(sums) {
            let (a, b) = (u32::from_le_bytes(*a), u32::from_le_bytes(*b));
            *red_blue = (a & 0x00FF_00FF) + (b & 0x00FF_00FF);
            *green = ((a >> 8) & 0xFF) + ((b >> 8) & 0xFF);
        }
        // The picture goes on at its edge as it ends there.
        for sums in [&mut self.red_blue, &mut self.green] {
            if let [edge, first, ..] = sums.as_mut_slice() {
                *edge = *first;
            }
        }
    }

    /// One row of colors from the sums of two rows. Players take each color to sit on the left one of its two
    /// columns, so that column counts twice and its neighbors once: 8 parts in all.
    fn colors(&self, out: &mut [u8]) {
        let red_blue = self.red_blue.as_chunks::<2>().0.iter().zip(self.red_blue[2..].as_chunks::<2>().0);
        let green = self.green.as_chunks::<2>().0.iter().zip(self.green[2..].as_chunks::<2>().0);
        for ((red_blue, green), out) in red_blue.zip(green).zip(out.as_chunks_mut::<2>().0) {
            let sum = |([before, at], [after, _]): (&[u32; 2], &[u32; 2])| before + 2 * at + after;
            let (red_blue, green) = (sum(red_blue), sum(green) as i32);
            let (red, blue) = ((red_blue & 0xFFFF) as i32, (red_blue >> 16) as i32);
            let value = |c: [i32; 3]| {
                ((red * c[0] + green * c[1] + blue * c[2] + (HALF << 3) + (128 << (BITS + 3))) >> (BITS + 3))
                    as u8
            };
            *out = [value(CB), value(CR)];
        }
    }
}

fn brightness(pixel: u32) -> u8 {
    let [red, green, blue] = [pixel & 0xFF, (pixel >> 8) & 0xFF, (pixel >> 16) & 0xFF].map(|c| c as i32);
    ((red * Y[0] + green * Y[1] + blue * Y[2] + HALF + (16 << BITS)) >> BITS) as u8
}

fn rgb(picture: Picture<'_>, out: &mut [u8]) {
    for (y, row) in out.chunks_exact_mut(picture.width * 3).enumerate() {
        for (pixel, out) in picture.row(y).as_chunks::<4>().0.iter().zip(row.as_chunks_mut::<3>().0) {
            *out = [pixel[0], pixel[1], pixel[2]];
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn converted(pixels: &[u8], width: usize, height: usize, bottom_up: bool, layout: Layout) -> Vec<u8> {
        let mut out = Vec::new();
        Converter::default().convert(Picture { pixels, width, height, bottom_up }, layout, &mut out);
        out
    }

    /// What the standard says, worked out in the plain way.
    fn exact(rgb: [f64; 3]) -> [f64; 3] {
        let [r, g, b] = rgb.map(|c| c / 255.0);
        let y = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        [16.0 + 219.0 * y, 128.0 + 224.0 * (b - y) / 1.8556, 128.0 + 224.0 * (r - y) / 1.5748]
    }

    #[test]
    fn colors_follow_bt709() {
        let mut worst = 0.0_f64;
        for red in (0..=255).step_by(15) {
            for green in (0..=255).step_by(15) {
                for blue in (0..=255).step_by(15) {
                    let pixels = [red, green, blue, 77].repeat(4);
                    let out = converted(&pixels, 2, 2, false, Layout::Video);
                    let want = exact([red, green, blue].map(f64::from));
                    for (got, want) in [(out[0], want[0]), (out[4], want[1]), (out[5], want[2])] {
                        worst = worst.max((f64::from(got) - want).abs());
                    }
                }
            }
        }
        assert!(worst < 0.51, "{worst}");
    }

    #[test]
    fn known_colors() {
        for (rgb, yuv) in [
            ([0, 0, 0], [16, 128, 128]),
            ([255, 255, 255], [235, 128, 128]),
            ([255, 0, 0], [63, 102, 240]),
            ([0, 255, 0], [173, 42, 26]),
            ([0, 0, 255], [32, 240, 118]),
        ] {
            let pixels = [rgb[0], rgb[1], rgb[2], 0].repeat(16);
            let out = converted(&pixels, 4, 4, true, Layout::Video);
            assert_eq!((out[0], out[16], out[17]), (yuv[0], yuv[1], yuv[2]), "{rgb:?}");
        }
    }

    /// Against the plain way with its neighbors, on a picture with sharp edges everywhere.
    #[test]
    fn colors_sit_where_players_expect_them() {
        let (width, height) = (38, 6);
        let mut value = 7_u32;
        let mut next = || {
            value = value.wrapping_mul(1_103_515_245).wrapping_add(12_345);
            (value >> 16) as u8
        };
        let pixels: Vec<u8> = (0..width * height * 4).map(|_| next()).collect();
        let out = converted(&pixels, width, height, false, Layout::Video);
        for y in 0..height / 2 {
            for x in 0..width / 2 {
                let mut mean = [0.0; 3];
                for (column, weight) in [((2 * x).saturating_sub(1), 1.0), (2 * x, 2.0), (2 * x + 1, 1.0)] {
                    for row in [2 * y, 2 * y + 1] {
                        for (c, mean) in mean.iter_mut().enumerate() {
                            *mean += f64::from(pixels[(row * width + column) * 4 + c]) * weight / 8.0;
                        }
                    }
                }
                let [_, blue, red] = exact(mean);
                let at = width * height + y * width + 2 * x;
                assert!((f64::from(out[at]) - blue).abs() < 0.52, "{x},{y}");
                assert!((f64::from(out[at + 1]) - red).abs() < 0.52, "{x},{y}");
            }
        }
    }

    #[test]
    fn several_threads_make_the_same_bytes() {
        for (width, height) in [(1920, 1080), (1366, 770), (1080, 1920), (3840, 2), (64, 36)] {
            let pixels: Vec<u8> = (0..width * height * 4)
                .map(|at| (at as u32).wrapping_mul(2_654_435_761).to_le_bytes()[3])
                .collect();
            let picture = Picture { pixels: &pixels, width, height, bottom_up: true };
            let made = |threads| {
                let mut out = Vec::new();
                Converter::with(threads).convert(picture, Layout::Video, &mut out);
                out
            };
            let one = made(1);
            for threads in 2..=5 {
                assert!(made(threads) == one, "{width}x{height} with {threads}");
            }
        }
    }

    /// `cargo test --release -p teseract-render --lib -- --ignored --nocapture time`
    #[test]
    #[ignore = "a measurement"]
    #[allow(clippy::print_stdout)]
    fn time_conversion() {
        let pixels: Vec<u8> =
            (0..1920 * 1080 * 4_u32).map(|at| (at.wrapping_mul(2_654_435_761) >> 24) as u8).collect();
        let picture = Picture { pixels: &pixels, width: 1920, height: 1080, bottom_up: true };
        for layout in [Layout::Video, Layout::Rgb] {
            let (mut converter, mut out) = (Converter::default(), Vec::new());
            converter.convert(picture, layout, &mut out);
            let begun = std::time::Instant::now();
            for _ in 0..200 {
                converter.convert(std::hint::black_box(picture), layout, &mut out);
            }
            println!("{layout:?}: {:.2} ms for 1920x1080", begun.elapsed().as_secs_f64() * 5.0);
        }
    }

    #[test]
    fn pictures_come_out_upright() {
        // Two rows of black above two rows of white, as a graphics card gives it: the lowest row first.
        let row = |c: u8| [c, c, c, 9].repeat(2);
        let pixels = [row(255), row(255), row(0), row(0)].concat();
        let out = converted(&pixels, 2, 4, true, Layout::Video);
        assert_eq!(out[..8], [16, 16, 16, 16, 235, 235, 235, 235]);
        let out = converted(&pixels, 2, 4, true, Layout::Rgb);
        assert_eq!((&out[..12], &out[12..]), (&[0; 12][..], &[255; 12][..]));
        let out = converted(&pixels, 2, 4, false, Layout::Rgb);
        assert_eq!((&out[..12], &out[12..]), (&[255; 12][..], &[0; 12][..]));
    }
}
