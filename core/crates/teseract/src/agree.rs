//! The question at the terminal before the trash is emptied, and the yes that the core wants to see for it.
//!
//! The key is not enough for what cannot be undone, because every script has it. A person reads what is there and says
//! yes. The yes names exactly what they were shown, and the core removes nothing else.

use std::io::{self, IsTerminal};

use teseract_core::{Error, Language, Text, ToolSpec};
use teseract_store::Held;

use crate::client::Finder;
use crate::http::HELD_PATH;
use crate::out;
use crate::tools::elsewhere;

/// Asks. The number proves the yes to the core. `None` if there is nothing to ask about.
pub(crate) fn ask(finder: &Finder, spec: &ToolSpec, lang: Language) -> Result<Option<String>, Error> {
    // Without a terminal there is nobody to ask, and the answer is no.
    if !(io::stdin().is_terminal() && io::stderr().is_terminal()) {
        return Err(elsewhere(spec.name));
    }
    let answer = finder.with_core(|| finder.find_or_start_ours(), |core| core.post(HELD_PATH, &[], b"{}"))?;
    let held = read_held(answer.status, &answer.body)?;
    if held.ids.is_empty() {
        return Ok(None);
    }
    out::note(question(&held).get(lang));
    let mut answer = String::new();
    io::stdin().read_line(&mut answer).map_err(Error::internal)?;
    if !is_yes(&answer) {
        return Err(Error::invalid(
            Text::new("아무것도 지우지 않았어요.", "Nothing was deleted."),
            Text::new("지우려면 다시 부르고 y로 답해 주세요.", "To delete it, call this again and answer y."),
        ));
    }
    finder.data.write_yes(&held.ids).map(Some)
}

fn read_held(status: u16, body: &[u8]) -> Result<Held, Error> {
    match status {
        200 => serde_json::from_slice(body).map_err(Error::internal),
        // A core from before this question. It would remove everything without looking at the yes.
        404 => Err(Error::Unsupported {
            problem: Text::new(
                "더 오래된 Teseract 코어가 아직 돌고 있어서 여기서는 휴지통을 비울 수 없어요. 아무것도 지우지 않았어요.",
                "An older Teseract core is still running, so the trash cannot be emptied from here. Nothing was deleted.",
            ),
            fix: Text::new(
                "게임 안 편집기의 휴지통에서 비워 주세요. 아니면 게임과 붙어 있는 AI 프로그램을 닫고 3분쯤 뒤에 다시 해 주세요. 그 코어는 쓰는 곳이 없으면 스스로 꺼져요.",
                "Empty it in the editor, under Trash. Or close the game and the AI programs that are connected, and try again after about three minutes: that core ends by itself when nobody needs it.",
            ),
        }),
        _ => Err(Error::internal(format!("the core does not say what is in the trash ({status})"))),
    }
}

fn question(held: &Held) -> Text {
    let recordings = held.recordings;
    let others = (held.ids.len() as u64).saturating_sub(recordings);
    let (ko, en) = match (recordings, others) {
        (0, _) => (format!("장면과 영상 {others}개"), format!("scenes and videos: {others}")),
        (_, 0) => (format!("녹화본 {recordings}개"), format!("recordings: {recordings}")),
        _ => (
            format!("녹화본 {recordings}개, 장면과 영상 {others}개"),
            format!("recordings: {recordings}, scenes and videos: {others}"),
        ),
    };
    let size = size(held.bytes);
    Text::new(
        format!("휴지통에 든 것: {ko} ({size}).\n모두 완전히 지울까요? 되살릴 수 없어요. [y/N]"),
        format!("In the trash: {en} ({size}).\nDelete all of it for good? This cannot be undone. [y/N]"),
    )
}

/// `1.2 GB`, as the systems count it: in steps of a thousand.
fn size(bytes: u64) -> String {
    let (mut value, mut unit) = (bytes as f64, "B");
    for next in ["KB", "MB", "GB", "TB"] {
        if value < 999.95 {
            break;
        }
        (value, unit) = (value / 1000.0, next);
    }
    if unit == "B" { format!("{bytes} B") } else { format!("{value:.1} {unit}") }
}

/// Everything else means no, also an empty line and the end of the input.
fn is_yes(answer: &str) -> bool {
    ["y", "yes", "ㅛ", "네", "예"].contains(&answer.trim().to_lowercase().as_str())
}

#[cfg(test)]
mod tests {
    use teseract_core::{ErrorCode, TrashItemId};

    use super::*;

    #[test]
    fn the_question_says_what_is_there() {
        let held = |items: usize, recordings, bytes| {
            question(&Held { ids: (0..items).map(|_| TrashItemId::random()).collect(), recordings, bytes })
        };
        let both = held(5, 3, 1_234_567_890);
        assert!(both.ko.contains("녹화본 3개, 장면과 영상 2개 (1.2 GB)"), "{}", both.ko);
        assert!(both.en.contains("recordings: 3, scenes and videos: 2 (1.2 GB)"), "{}", both.en);
        assert!(held(1, 1, 999).en.contains("recordings: 1 (999 B)"));
        assert!(held(2, 0, 999_999).ko.contains("장면과 영상 2개 (1.0 MB)"));
        assert!(["y\n", " Yes\r\n", "네\n", "예", "ㅛ\n"].iter().all(|answer| is_yes(answer)));
        assert!(!["", "\n", "n\n", "no", "yy", "아니요"].iter().any(|answer| is_yes(answer)));
    }

    #[test]
    fn an_older_core_is_no_fault_of_ours() {
        // What a core without this path answers.
        let error = read_held(404, br#"{"error":"not_found","message":"","hint":""}"#).unwrap_err();
        assert_eq!(error.code(), ErrorCode::Unsupported);
        let said = error.body(Language::En);
        assert!(said.message.contains("older") && said.hint.contains("editor"), "{said:?}");
        assert_eq!(read_held(500, b"{}").unwrap_err().code(), ErrorCode::Internal);
        assert_eq!(read_held(200, br#"{"ids":[],"recordings":0,"bytes":0}"#).unwrap(), Held::default());
    }
}
