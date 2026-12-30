use teseract_core::{Error, Scene, Text, Track};

/// Which moments of a scene the video shows, one per frame. The camera data uses the same ones.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Frames {
    /// Where the video begins, in seconds of the scene.
    pub start: f64,
    /// Where it ends.
    pub end: f64,
    /// Frames per second.
    pub fps: f64,
    /// How many frames there are. Never 0.
    pub count: u64,
}

impl Frames {
    /// From `in_point` to `out_point`. A side that is not set follows the first or the last keyframe of the
    /// enabled tracks, not counting those of [`teseract_core::TrackKind::is_look`]. Fails with `invalid_argument` if that leaves nothing to show.
    pub fn new(scene: &Scene, fps: f64) -> Result<Self, Error> {
        if !(fps.is_finite() && fps > 0.0) {
            return Err(Error::invalid(
                Text::new("1초에 몇 장(fps)인지가 맞지 않아요.", "The frames per second (fps) do not fit."),
                Text::new(
                    "fps에는 60처럼 0보다 큰 수를 넣어 주세요.",
                    "Set fps to a number above 0, like 60.",
                ),
            )
            .for_people(
                Text::new("1초에 몇 장인지가 맞지 않아요.", "The frames per second do not fit."),
                Text::new(
                    "영상 설정에서 60처럼 0보다 큰 수를 넣어 주세요.",
                    "Use a number above 0, like 60, in the settings of the video.",
                ),
            ));
        }
        let counts = |t: &&Track| t.enabled && !t.kind().is_look();
        let times = || scene.tracks.iter().filter(counts).flat_map(|t| &t.keyframes).map(|k| k.t);
        let start = scene.in_point.or_else(|| times().reduce(f64::min));
        let end = scene.out_point.or_else(|| times().reduce(f64::max));
        let (start, end) = match (start, end) {
            (Some(start), Some(end)) if start < end => (start, end),
            _ => return Err(nothing_to_show(scene)),
        };
        let count = ((end - start) * fps).round() as u64;
        if count == 0 {
            return Err(Error::invalid(
                Text::new(
                    "영상으로 내보낼 구간이 한 프레임보다도 짧아요.",
                    "The part to export is shorter than one frame.",
                ),
                Text::new(
                    "scene_set_range로 in_point와 out_point 사이를 더 벌려 주세요.",
                    "Move in_point and out_point further apart with scene_set_range.",
                ),
            )
            .for_people(
                Text::new(
                    "영상으로 내보낼 구간이 한 프레임보다도 짧아요.",
                    "The part to export is shorter than one frame.",
                ),
                Text::new(
                    "영상의 시작과 끝을 더 벌리거나, 키프레임 사이를 더 띄워 주세요.",
                    "Move the start and the end of the video further apart, or put more time between the keyframes.",
                ),
            ));
        }
        Ok(Self { start, end, fps, count })
    }

    /// The moment of the scene that frame `i` shows, counted from 0.
    pub fn time(&self, i: u64) -> f64 {
        self.start + i as f64 / self.fps
    }

    /// The moments of all frames, in order.
    pub fn times(self) -> impl Iterator<Item = f64> {
        (0..self.count).map(move |i| self.time(i))
    }

    /// Whether this moment of the scene is in the video. The end itself is not: the last frame comes before it.
    pub fn contains(&self, t: f64) -> bool {
        self.start <= t && t < self.end
    }
}

fn nothing_to_show(scene: &Scene) -> Error {
    let problem = Text::new("영상으로 내보낼 구간의 길이가 0이에요.", "The part to export has no length.");
    let fix = match (scene.in_point, scene.out_point) {
        (None, None) => Text::new(
            "scene_set_range로 in_point(시작)와 out_point(끝)를 정하거나, 켜진 트랙에 시각이 다른 키프레임을 두 개 이상 넣어 주세요.",
            "Set in_point (start) and out_point (end) with scene_set_range, or put two or more keyframes at different moments on tracks that are on.",
        ),
        (Some(start), None) => Text::new(
            format!("scene_set_range로 out_point(끝)를 {start}초보다 뒤로 정해 주세요."),
            format!("Set out_point (end) later than {start} seconds with scene_set_range."),
        ),
        (None, Some(end)) => Text::new(
            format!("scene_set_range로 in_point(시작)를 {end}초보다 앞으로 정해 주세요."),
            format!("Set in_point (start) earlier than {end} seconds with scene_set_range."),
        ),
        (Some(_), Some(_)) => Text::new(
            "scene_set_range로 out_point(끝)를 in_point(시작)보다 뒤로 정해 주세요.",
            "Set out_point (end) later than in_point (start) with scene_set_range.",
        ),
    };
    let plain = Text::new(
        "시각이 다른 곳에 키프레임을 하나 더 놓거나, 영상의 시작과 끝을 정해 주세요.",
        "Put one more keyframe at another moment, or set the start and the end of the video.",
    );
    Error::invalid(problem.clone(), fix).for_people(problem, plain)
}
