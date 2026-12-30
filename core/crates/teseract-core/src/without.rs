//! What a game could not show of a scene, in words.

use crate::{Language, Text, Thing, TrackKind, Words};

/// So many are named. The rest is only counted.
const NAMED: usize = 8;

/// The words for one name out of a `without` list, and whether it is a kind that this version of the game may not have.
/// `None` for a name that nothing in a scene has: it came from another version, and nobody could do anything with it.
fn words(name: &str) -> Option<(Text, bool)> {
    const NAMES: &[(&str, Words)] = &[
        ("fog", Words { ko: "안개", en: "fog" }),
        ("fog_color", Words { ko: "안개 색(fog_color)", en: "fog color (fog_color)" }),
        ("sky_color", Words { ko: "하늘 색(sky_color)", en: "sky color (sky_color)" }),
        ("weather", Words { ko: "날씨", en: "weather" }),
        ("night_vision", Words { ko: "야간 투시(night_vision)", en: "night vision (night_vision)" }),
        ("show_chat", Words { ko: "채팅(show_chat)", en: "chat (show_chat)" }),
        ("show_boss_bar", Words { ko: "보스 막대(show_boss_bar)", en: "boss bars (show_boss_bar)" }),
        ("show_scoreboard", Words { ko: "점수판(show_scoreboard)", en: "scoreboard (show_scoreboard)" }),
        ("show_titles", Words { ko: "가운데 큰 글(show_titles)", en: "titles (show_titles)" }),
        (
            "show_action_bar",
            Words {
                ko: "아이템 칸 위 한 줄 글(show_action_bar)",
                en: "the line above the hotbar (show_action_bar)",
            },
        ),
        ("show_hotbar", Words { ko: "아이템 칸(show_hotbar)", en: "hotbar (show_hotbar)" }),
    ];
    if let Some((_, words)) = NAMES.iter().find(|(known, _)| *known == name) {
        return Some(((*words).into(), false));
    }
    let hiding =
        |ko: &str, en: &str| Text::new(format!("{ko} 숨기거나 보이기"), format!("hiding or showing {en}"));
    Some(match name.parse::<Thing>().ok()? {
        Thing::Blocks => (hiding("블록", "blocks"), false),
        Thing::Entities => (hiding("생물", "creatures"), false),
        Thing::Players => (hiding("플레이어", "players"), false),
        Thing::Particles => (hiding("입자", "particles"), false),
        Thing::BeaconBeams => (hiding("신호기 빛", "beacon beams"), false),
        Thing::Block(id) | Thing::Entity(id) | Thing::Particle(id) => (hiding(&id, &id), true),
        Thing::One(uuid) => {
            let uuid = uuid.to_string();
            (hiding(&uuid, &uuid), false)
        }
        Thing::Nametag(uuid) => {
            (hiding(&format!("{uuid}의 이름표"), &format!("the name above {uuid}")), false)
        }
    })
}

/// What to know about pictures on which a game could not show these parts of the scene: names of tracks, of `visible` or
/// of export settings, as the game sends them. `None` if there is nothing to say.
pub fn not_shown(without: &[String], language: Language) -> Option<String> {
    const TOLD: Words = Words {
        ko: "이 그림에는 장면이 정한 것 가운데 반영되지 않은 것이 있을 수 있어요: ",
        en: "Some of what the scene says may be missing on the pictures: ",
    };
    const PACK: Words = Words {
        ko: " 셰이더 팩은 하늘과 안개를 스스로 그려요. 팩을 끄면 보일 수 있어요.",
        en: " A shader pack draws sky and fog itself. They may show with the pack off.",
    };
    const KIND: Words = Words {
        ko: " 이름이 이 마크 버전에 있는지 확인해 주세요.",
        en: " Check that this version of Minecraft has these names.",
    };
    const OTHER: Words = Words {
        ko: " 다른 모드가 게임의 같은 곳을 바꿔도 그럴 수 있어요.",
        en: " Another mod that changes the same places in the game can be the reason, too.",
    };
    let known: Vec<_> = without.iter().filter_map(|name| Some((name, words(name)?))).collect();
    if known.is_empty() {
        return None;
    }
    let named: Vec<&str> = known.iter().take(NAMED).map(|(_, (text, _))| text.get(language)).collect();
    let more = known.len() - named.len();
    let mut all = TOLD.get(language).to_owned() + &named.join(", ");
    if more > 0 {
        all += &match language {
            Language::Ko => format!(" 외 {more}개"),
            Language::En => format!(" and {more} more"),
        };
    }
    all.push('.');
    let is_look = |name: &str| name.parse::<TrackKind>().is_ok_and(TrackKind::is_look);
    if known.iter().any(|(name, _)| is_look(name)) {
        all += PACK.get(language);
    }
    if known.iter().any(|(_, (_, is_kind))| *is_kind) {
        all += KIND.get(language);
    }
    Some(all + OTHER.get(language))
}
