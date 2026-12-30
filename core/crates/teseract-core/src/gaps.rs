//! What is missing on pictures, in words: land that the recording does not have yet, and what did not come in time.

use crate::{Language, Text};

/// So many moments are named. The rest is only counted.
const NAMED: usize = 8;

/// The moments of pictures.
#[derive(Debug, Clone, Copy)]
pub enum Moments<'a> {
    /// Seconds of a scene, and the first moment after them at which the scene has the land, if there is one.
    Scene(&'a [f64], Option<f64>),
    /// Ticks of the recording, without a scene.
    Ticks(&'a [u64]),
}

impl Moments<'_> {
    /// Such as `at 0, 0.5 and 3 more s`, ready to stand before the words for pictures. `None` if there is none.
    fn told(self) -> Option<Text> {
        match self {
            Self::Scene([], _) | Self::Ticks([]) => None,
            Self::Scene(times, _) => {
                let times = times.iter().map(|t| ((t * 100.0).round() / 100.0).to_string());
                let (ko, en) = row(times.collect());
                Some(Text::new(format!("{ko}초의"), format!("at {en} s")))
            }
            Self::Ticks(ticks) => {
                let (ko, en) = row(ticks.iter().map(ToString::to_string).collect());
                Some(Text::new(format!("{ko}틱의"), format!("at tick {en}")))
            }
        }
    }
}

/// All in a row, in Korean and in English.
fn row(all: Vec<String>) -> (String, String) {
    let named = all.iter().take(NAMED).map(String::as_str).collect::<Vec<_>>().join(", ");
    match all.len().saturating_sub(NAMED) {
        0 => (named.clone(), named),
        more => (format!("{named} 외 {more}곳"), format!("{named} and {more} more")),
    }
}

/// Seconds of the recording, for people who do not count in ticks.
fn seconds(tick: u64) -> String {
    ((tick as f64 / 2.0).round() / 10.0).to_string()
}

/// For pictures of these moments: the recorded player's game did not have all of the land yet that the camera looks at. It
/// is there from `tick` on.
pub fn land_not_recorded(moments: Moments<'_>, tick: u64, language: Language) -> Option<String> {
    let at = moments.told()?;
    // People read these words, too, without the names in brackets.
    let help = match moments {
        Moments::Ticks(_) => {
            Text::new(format!("{tick}틱이나 그 뒤를 봐 주세요."), format!("Look at tick {tick} or later."))
        }
        Moments::Scene(_, later) => {
            let later = later.map(|t| (t * 100.0).ceil() / 100.0);
            let ko = later.map(|t| format!("장면의 {t}초처럼 ")).unwrap_or_default();
            let en = later.map(|t| format!(", such as {t} s of the scene")).unwrap_or_default();
            Text::new(
                format!(
                    "{ko}더 뒤의 순간을 보거나, 장면의 시작(start_tick)을 {tick}틱이나 그 뒤로 옮겨 주세요(scene_set_range)."
                ),
                format!(
                    "Look at a later moment{en}, or move the beginning of the scene (start_tick) to tick {tick} or later (scene_set_range)."
                ),
            )
        }
    };
    let text = Text::new(
        format!(
            "{} 그림에는 땅의 일부가 비어 있어요. 그 순간에는 땅이 아직 다 오지 않아서 녹화본에 없는 것이고, 그리기가 잘못된 것이 아니에요. 그 땅은 녹화한 지 {}초({tick}틱)부터 있어요. {}",
            at.ko,
            seconds(tick),
            help.ko
        ),
        format!(
            "Some of the land is empty on the pictures {}. It had not arrived yet at that moment, so it is not in the recording; the drawing is right. That land is there from {} s of the recording on (tick {tick}). {}",
            at.en,
            seconds(tick),
            help.en
        ),
    );
    Some(text.get(language).to_owned())
}

/// The same for a video that shows it first at `at`, such as `0:01`.
pub fn land_not_recorded_in_video(at: &str, tick: u64, language: Language) -> String {
    let text = Text::new(
        format!(
            "이 영상의 {at}쯤에는 땅의 일부가 비어 있어요. 그 순간에는 땅이 아직 다 오지 않아서 녹화본에 없는 것이고, 그리기가 잘못된 것이 아니에요. 그 땅은 녹화한 지 {}초({tick}틱)부터 있어요. 장면의 시작(start_tick)을 {tick}틱이나 그 뒤로 옮기면 보여요(scene_set_range).",
            seconds(tick)
        ),
        format!(
            "Around {at} of this video some of the land is empty. It had not arrived yet at that moment, so it is not in the recording; the drawing is right. That land is there from {} s of the recording on (tick {tick}). It shows if the beginning of the scene (start_tick) is moved to tick {tick} or later (scene_set_range).",
            seconds(tick)
        ),
    );
    text.get(language).to_owned()
}

/// For pictures of these moments: the game waited for as long as it does, and then went on without something.
pub fn did_not_come(moments: Moments<'_>, language: Language) -> Option<String> {
    let at = moments.told()?;
    let text = Text::new(
        format!(
            "{} 그림에는 땅이나 스킨의 일부가 빠져 있을 수 있어요. 게임이 30초 안에 다 그리지 못했어요. 그 순간을 다시 그려 주세요.",
            at.ko
        ),
        format!(
            "Some land or a skin may be missing on the pictures {}, because the game did not finish them within 30 seconds. Draw those moments again.",
            at.en
        ),
    );
    Some(text.get(language).to_owned())
}
