//! The encoders of ffmpeg we use, and how each is asked for the same kind of video.

use std::ffi::OsString;

use teseract_core::{ExportFormat, ExportSettings};

use crate::picture::Layout;
use crate::rate::Rate;

/// What a video is made of. Encoders are tried for exactly this.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub(crate) struct Shape {
    pub(crate) format: ExportFormat,
    pub(crate) width: u32,
    pub(crate) height: u32,
    pub(crate) rate: Rate,
    pub(crate) kilobits: u32,
}

impl Shape {
    /// `bitrate` counts when the settings leave it open.
    pub(crate) fn new(settings: &ExportSettings, bitrate: f64) -> Option<Self> {
        let bitrate = settings.bitrate_mbps.unwrap_or(bitrate);
        Some(Self {
            format: settings.format,
            width: settings.width,
            height: settings.height,
            rate: Rate::new(settings.fps)?,
            kilobits: (bitrate * 1000.0).round().clamp(1.0, 2_000_000.0) as u32,
        })
    }

    pub(crate) const fn layout(&self) -> Layout {
        match self.format {
            ExportFormat::PngSequence => Layout::Rgb,
            ExportFormat::Mp4H264 | ExportFormat::Mp4H265 => Layout::Video,
        }
    }

    pub(crate) const fn picture_bytes(&self) -> usize {
        self.layout().bytes(self.width, self.height)
    }

    /// Frames from one that needs no other to the next: a second. What was made can be kept up to such a frame,
    /// and an editing program jumps to them quickly.
    fn group(&self) -> u32 {
        (self.rate.as_f64().round() as u32).clamp(1, 600)
    }
}

/// The bitrate when none is set, in megabits per second: as many bits for each pixel as at 1080p60, where it is
/// `at_1080p60`.
pub fn bitrate_for(settings: &ExportSettings, at_1080p60: f64) -> f64 {
    let pixels = f64::from(settings.width) * f64::from(settings.height) * settings.fps;
    // Even a tiny video needs some.
    (at_1080p60 * pixels / (1920.0 * 1080.0 * 60.0)).max(0.5)
}

/// One encoder.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Encoder {
    /// Its name in ffmpeg.
    pub(crate) name: &'static str,
    /// How it wants its pixels.
    pixels: &'static str,
    options: &'static [&'static str],
}

/// The part of the graphics card that makes videos.
macro_rules! card {
    ($name:literal, $($option:literal),*) => {
        Encoder { name: $name, pixels: "nv12", options: &["-bf", "0", $($option),*] }
    };
}

const PNG: &[Encoder] = &[Encoder { name: "png", pixels: "rgb24", options: &["-pred", "up"] }];

// `-bf 0`, for all: no frame needs one that is shown later. So frames are decoded in the order they are shown. With
// such frames, a part of one or two frames would be decoded in another rhythm than the next part, and in the
// joined video the times for decoding would be uneven, although every frame is shown at the right time. Programs
// for editing then take it for a video with a changing frame rate. At our bitrates it costs next to nothing.
//
// `open-gop=0` and `-forced-idr`: no frame may need one from the second before. Otherwise a video that was cut
// between two seconds would miss frames.
const X264: Encoder = Encoder {
    name: "libx264",
    pixels: "yuv420p",
    options: &["-bf", "0", "-preset", "veryfast", "-profile:v", "high"],
};
const X265: Encoder = Encoder {
    name: "libx265",
    pixels: "yuv420p",
    options: &["-bf", "0", "-preset", "veryfast", "-x265-params", "bframes=0:open-gop=0:log-level=error"],
};

#[cfg(target_os = "macos")]
const H264: &[Encoder] = &[card!("h264_videotoolbox", "-allow_sw", "0", "-profile:v", "high"), X264];
#[cfg(target_os = "macos")]
const H265: &[Encoder] = &[card!("hevc_videotoolbox", "-allow_sw", "0", "-profile:v", "main"), X265];

// NVENC, 1080p on hard pictures: with H.264, p4 is nearly twice as fast as p5 and looks the same. With H.265 both are
// equally fast, and p5 keeps more of a dark cave.
#[cfg(not(target_os = "macos"))]
const H264: &[Encoder] = &[
    card!("h264_nvenc", "-preset", "p4", "-rc", "vbr", "-forced-idr", "1", "-profile:v", "high"),
    card!("h264_amf", "-quality", "quality", "-profile:v", "high"),
    card!("h264_qsv", "-preset", "medium", "-profile:v", "high"),
    X264,
];
#[cfg(not(target_os = "macos"))]
const H265: &[Encoder] = &[
    card!("hevc_nvenc", "-preset", "p5", "-rc", "vbr", "-forced-idr", "1", "-profile:v", "main"),
    card!("hevc_amf", "-quality", "quality", "-profile:v", "main"),
    card!("hevc_qsv", "-preset", "medium", "-profile:v", "main"),
    X265,
];

/// The encoders for a format, the best first: the graphics card is quick and leaves the processor to the games.
pub(crate) const fn encoders(format: ExportFormat) -> &'static [Encoder] {
    match format {
        ExportFormat::Mp4H264 => H264,
        ExportFormat::Mp4H265 => H265,
        ExportFormat::PngSequence => PNG,
    }
}

const QUIET: &[&str] = &["-hide_banner", "-loglevel", "error", "-nostats"];
const COLORS: &[&str] = &[
    "-color_range",
    "tv",
    "-colorspace",
    "bt709",
    "-color_primaries",
    "bt709",
    "-color_trc",
    "bt709",
    "-chroma_sample_location",
    "left",
];

fn words(list: &[&str]) -> Vec<OsString> {
    list.iter().map(OsString::from).collect()
}

impl Encoder {
    /// Whether it needs a graphics card.
    pub(crate) fn is_card(&self) -> bool {
        ![&X264, &X265, &PNG[0]].contains(&self)
    }

    /// Takes plain pictures from the standard input and gives what it makes to the standard output: fragments
    /// of MP4, or one PNG after the other.
    pub(crate) fn arguments(&self, shape: &Shape) -> Vec<OsString> {
        let mut list = words(QUIET);
        let size = format!("{}x{}", shape.width, shape.height);
        let fps = format!("{}/{}", shape.rate.num, shape.rate.den);
        let input = match shape.layout() {
            Layout::Video => "nv12",
            Layout::Rgb => "rgb24",
        };
        list.extend(words(&["-f", "rawvideo", "-pixel_format", input, "-video_size", &size]));
        list.extend(words(&["-framerate", &fps]));
        if shape.layout() == Layout::Video {
            list.extend(words(COLORS));
        }
        list.extend(words(&["-i", "pipe:0", "-an"]));
        list.extend(self.video(shape));
        list.extend(match shape.layout() {
            Layout::Rgb => words(&["-f", "image2pipe", "pipe:1"]),
            Layout::Video => words(&[
                "-movflags",
                "+frag_keyframe+empty_moov+default_base_moof",
                "-video_track_timescale",
                &shape.rate.timescale().to_string(),
                "-flush_packets",
                "1",
                "-f",
                "mp4",
                "pipe:1",
            ]),
        });
        list
    }

    /// Apple's encoder keeps to the bitrate by itself. With a limit for the peaks it makes only half as many pictures in
    /// the same time, does not keep to the limit, and has nothing left for the seconds after a difficult one.
    fn is_slowed_by_a_limit(&self) -> bool {
        self.name.ends_with("_videotoolbox")
    }

    /// The settings of the encoder itself.
    fn video(&self, shape: &Shape) -> Vec<OsString> {
        let mut list = words(&["-c:v", self.name, "-pix_fmt", self.pixels]);
        list.extend(words(self.options));
        if shape.layout() == Layout::Video {
            let rate = |times: f64| format!("{}k", (f64::from(shape.kilobits) * times) as u64);
            list.extend(words(&["-b:v", &rate(1.0)]));
            if !self.is_slowed_by_a_limit() {
                list.extend(words(&["-maxrate", &rate(1.5), "-bufsize", &rate(2.0)]));
            }
            list.extend(words(&["-g", &shape.group().to_string()]));
            list.extend(words(COLORS));
        }
        if shape.format == ExportFormat::Mp4H265 {
            // The name Apple's programs know.
            list.extend(words(&["-tag:v", "hvc1"]));
        }
        list
    }
}

/// Gives the pictures of a part to the standard output, as they went into the encoder.
pub(crate) fn decode_arguments(part: &str) -> Vec<OsString> {
    let mut list = words(QUIET);
    list.extend(words(&["-i", part, "-map", "0:v:0", "-f", "rawvideo", "-pix_fmt", "nv12", "pipe:1"]));
    list
}

/// Joins the parts named in the file `list` into `to` and adds the sound, which comes through the standard input.
/// The pictures are taken as they are.
pub(crate) fn join_arguments(shape: &Shape, list: &str, sound: bool, to: &str) -> Vec<OsString> {
    let mut all = words(QUIET);
    all.extend(words(&["-y", "-f", "concat", "-safe", "0", "-i", list]));
    if sound {
        let rate = crate::sound::SOUND.rate.to_string();
        all.extend(words(&["-f", "f32le", "-ar", &rate, "-ac", "2", "-i", "pipe:0"]));
        all.extend(words(&["-map", "0:v:0", "-map", "1:a:0", "-c:a", "aac", "-b:a", "320k"]));
    } else {
        all.extend(words(&["-map", "0:v:0"]));
    }
    all.extend(words(&["-c:v", "copy"]));
    if shape.format == ExportFormat::Mp4H265 {
        all.extend(words(&["-tag:v", "hvc1"]));
    }
    let timescale = shape.rate.timescale().to_string();
    // The index at the front lets players and browsers begin before the whole file is there.
    all.extend(words(&["-movflags", "+faststart", "-video_track_timescale", &timescale, "-f", "mp4", to]));
    all
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bits_follow_the_size_and_the_rate() {
        let with = |width, height, fps| ExportSettings { width, height, fps, ..ExportSettings::default() };
        assert_eq!(bitrate_for(&with(1920, 1080, 60.0), 40.0), 40.0);
        assert_eq!(bitrate_for(&with(3840, 2160, 60.0), 40.0), 160.0);
        assert_eq!(bitrate_for(&with(1920, 1080, 30.0), 40.0), 20.0);
        assert_eq!(bitrate_for(&with(1920, 1080, 60.0), 20.0), 20.0);
        assert_eq!(bitrate_for(&with(64, 36, 30.0), 40.0), 0.5);
        let chosen = ExportSettings { bitrate_mbps: Some(12.5), ..ExportSettings::default() };
        assert_eq!(Shape::new(&chosen, 40.0).unwrap().kilobits, 12_500);
        assert_eq!(Shape::new(&with(2, 2, 60.0), 40.0).unwrap().kilobits, 40_000);
    }

    #[test]
    fn every_format_can_be_made_without_a_graphics_card() {
        let last = |format| encoders(format).last().map(|encoder| encoder.name);
        assert_eq!(last(ExportFormat::Mp4H264), Some("libx264"));
        assert_eq!(last(ExportFormat::Mp4H265), Some("libx265"));
        assert_eq!(last(ExportFormat::PngSequence), Some("png"));
    }
}
