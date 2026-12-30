//! Bytes and first words: sizes, rubbish, later versions, who may talk to whom, login data.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use common::hello;
use proptest::prelude::*;
use serde_json::{Value, json};
use teseract_core::{ClientRole, ErrorCode, Language};
use teseract_link::*;

fn framed(head: &[u8], body: &[u8]) -> Vec<u8> {
    let mut bytes = Vec::new();
    write_frame(&mut bytes, head, body).unwrap();
    bytes
}

#[test]
fn a_message_is_two_sizes_a_head_and_a_body() {
    let bytes = framed(b"{}", &[7, 8, 9]);
    assert_eq!(bytes, [2, 0, 0, 0, 3, 0, 0, 0, b'{', b'}', 7, 8, 9]);
    let mut from = bytes.as_slice();
    assert_eq!(read_frame(&mut from, LIMITS).unwrap(), Some((b"{}".to_vec(), vec![7, 8, 9])));
    assert_eq!(read_frame(&mut from, LIMITS).unwrap(), None);
}

#[test]
fn a_huge_size_is_refused_before_anything_is_read() {
    for (sizes, part) in [([u32::MAX, 0], "head"), ([2, u32::MAX], "body"), ([MAX_HEAD + 1, 0], "head")] {
        let bytes: Vec<u8> = sizes.iter().flat_map(|size| size.to_le_bytes()).collect();
        match read_frame(&mut bytes.as_slice(), LIMITS) {
            Err(LinkError::TooLarge { part: got, .. }) => assert_eq!(got, part),
            other => panic!("{other:?}"),
        }
    }
    // Before the first words the limits are much smaller.
    let bytes = framed(&vec![b' '; 100_000], &[]);
    assert!(matches!(read_frame(&mut bytes.as_slice(), HANDSHAKE_LIMITS), Err(LinkError::TooLarge { .. })));
    let bytes = framed(b"{}", &[0]);
    assert!(matches!(read_frame(&mut bytes.as_slice(), HANDSHAKE_LIMITS), Err(LinkError::TooLarge { .. })));
}

#[test]
fn too_large_a_message_is_not_sent() {
    let body = vec![0; MAX_BODY as usize + 1];
    let mut to = Vec::new();
    assert!(matches!(write_frame(&mut to, b"{}", &body), Err(LinkError::TooLarge { .. })));
    assert!(to.is_empty());
}

proptest! {
    #[test]
    fn any_cut_is_noticed(head in "\\{[a-z]{0,40}\\}", body in prop::collection::vec(any::<u8>(), 0..300), cut in 0_usize..400) {
        let bytes = framed(head.as_bytes(), &body);
        let cut = cut.min(bytes.len());
        let got = read_frame(&mut &bytes[..cut], LIMITS);
        if cut == 0 {
            prop_assert_eq!(got.unwrap(), None);
        } else if cut < bytes.len() {
            prop_assert!(matches!(got, Err(LinkError::Closed)));
        } else {
            prop_assert_eq!(got.unwrap(), Some((head.into_bytes(), body)));
        }
    }

    #[test]
    fn rubbish_never_breaks_a_reader(bytes in prop::collection::vec(any::<u8>(), 0..600)) {
        let mut from = bytes.as_slice();
        while let Ok(Some((head, body))) = read_frame(&mut from, LIMITS) {
            let _ = Decoded::<ToCore>::read(&head);
            let _ = Decoded::<ToGame>::read(&head);
            let _ = decode_summary(&body);
        }
        let _ = decode_summary(&bytes);
        let _ = decode_cameras(&bytes, &[], &[], &LookHead::default());
        let look = vec![teseract_core::TrackKind::Fog, teseract_core::TrackKind::SkyColor];
        let _ = decode_cameras(&bytes, &[], &[], &LookHead { look, falls: None });
    }
}

fn read(head: Value) -> Decoded<ToCore> {
    Decoded::read(head.to_string().as_bytes()).unwrap()
}

#[test]
fn later_versions_can_add_things() {
    // A field nobody knows yet is skipped.
    assert_eq!(
        read(json!({"type": "cancel", "request": 4, "why": "later"})),
        Decoded::Known(ToCore::Cancel { request: 4 })
    );
    // A kind nobody knows yet is told apart from a broken message.
    assert_eq!(
        read(json!({"type": "hologram", "id": 9})),
        Decoded::Unknown { kind: "hologram".to_owned(), id: Some(9) }
    );
    assert_eq!(read(json!({"type": "hologram"})), Decoded::Unknown { kind: "hologram".to_owned(), id: None });
    let bad = |head| match read(head) {
        Decoded::Bad(BadMessage { kind, id, recording_id, .. }) => (kind, id, recording_id),
        other => panic!("{other:?}"),
    };
    assert_eq!(bad(json!({"type": "tool_call", "id": "four"})), ("tool_call".to_owned(), None, None));
    assert_eq!(bad(json!({"type": "tool_call", "id": 4})), ("tool_call".to_owned(), Some(4), None));
    // A broken step still says which recording it belongs to, if that part can be read.
    let recording = "recording".to_owned();
    let id = Some(uuid().parse().unwrap());
    let step = json!({"type": "recording", "recording_id": uuid(), "seq": 3, "event": "stopped", "tick": 9});
    assert_eq!(bad(step), (recording.clone(), None, id));
    assert_eq!(bad(json!({"type": "recording", "recording_id": 5})), (recording, None, None));
    for head in ["", "[]", "{}", "{\"type\": 3}", "\u{0}"] {
        assert!(matches!(Decoded::<ToCore>::read(head.as_bytes()), Err(LinkError::BadMessage(_))), "{head}");
    }
}

/// `id` always means "answer me". A message about a request of the other side names it in another field, and
/// is never answered: its number would hit an unrelated request.
#[test]
fn only_requests_have_an_id() {
    let no_id = |head: Value| match read(head.clone()) {
        Decoded::Bad(bad) => assert_eq!(bad.id, None, "{head}"),
        other => panic!("{other:?}"),
    };
    for kind in ["restart_point", "preview_picture", "cancel", "game_state", "recording"] {
        no_id(json!({"type": kind, "id": 7}));
    }
    let good = [
        json!({"type": "restart_point", "order": 7, "tick": 600, "more": false}),
        json!({"type": "preview_picture", "order": 7, "index": 0}),
        json!({"type": "cancel", "request": 7}),
    ];
    for head in good {
        let Decoded::Known(message) = read(head.clone()) else { panic!("{head}") };
        assert_eq!(serde_json::to_value(&message).unwrap(), head);
    }
    for kind in ["tool_call", "replay_open", "thumbnails_get"] {
        assert!(matches!(read(json!({"type": kind, "id": 7})), Decoded::Bad(BadMessage { id: Some(7), .. })));
    }
}

fn core(version: &str, protocols: std::ops::RangeInclusive<u32>, busy: bool) -> CoreSide {
    CoreSide { protocols, busy, ..CoreSide::new(version) }
}

fn game(core_version: &str, min: u32, max: u32) -> Hello {
    Hello {
        core_version: core_version.to_owned(),
        protocol_min: min,
        protocol_max: max,
        ..hello(ClientRole::Main)
    }
}

#[test]
fn both_use_the_newest_version_they_know() {
    for (core_speaks, game_speaks, expected) in
        [(1..=1, (1, 1), 1), (1..=3, (1, 2), 2), (1..=2, (1, 5), 2), (2..=4, (1, 3), 3)]
    {
        match decide(&core("0.1.0", core_speaks, true), &game("0.1.0", game_speaks.0, game_speaks.1)) {
            Decision::Welcome(welcome) => {
                assert_eq!(welcome.protocol, expected);
                assert_eq!(welcome.core_outdated, None);
            }
            other => panic!("{other:?}"),
        }
    }
}

#[test]
fn an_old_core_makes_room_when_it_is_idle() {
    for hello in [game("0.2.0", 1, 1), game("0.2.0", 2, 2)] {
        let Decision::GiveWay(refused) = decide(&core("0.1.0", 1..=1, false), &hello) else { panic!() };
        assert_eq!(refused.action, RefusedAction::StartYours);
        assert_eq!(refused.error.error, ErrorCode::CoreOutdated);
        assert!(refused.error.message.contains("0.1.0") && refused.error.message.contains("0.2.0"));
    }
}

#[test]
fn an_old_core_with_work_stays_until_it_is_done() {
    let Decision::Welcome(welcome) = decide(&core("0.1.0", 1..=1, true), &game("0.2.0", 1, 2)) else {
        panic!()
    };
    assert_eq!(welcome.core_outdated.unwrap().error, ErrorCode::CoreOutdated);

    let Decision::Refuse(refused) = decide(&core("0.1.0", 1..=1, true), &game("0.2.0", 2, 2)) else {
        panic!()
    };
    assert_eq!(refused.action, RefusedAction::RetryLater);
    assert_eq!(refused.error.error, ErrorCode::CoreOutdated);
    assert!(refused.retry_after_ms.is_some());
}

#[test]
fn an_old_mod_hears_what_to_do_in_plain_words() {
    for busy in [false, true] {
        let mut newer = core("0.9.0", 3..=4, busy);
        let Decision::Refuse(refused) = decide(&newer, &game("0.1.0", 1, 2)) else { panic!() };
        assert_eq!(refused.action, RefusedAction::UpdateMod);
        assert_eq!(refused.error.error, ErrorCode::Unsupported);
        assert!(refused.error.hint.contains("mod file"), "{}", refused.error.hint);
        newer.language = Language::Ko;
        let Decision::Refuse(refused) = decide(&newer, &game("0.1.0", 1, 2)) else { panic!() };
        assert!(refused.error.hint.contains("모드 파일"), "{}", refused.error.hint);
    }
}

#[test]
fn a_newer_core_keeps_an_older_mod_it_understands() {
    assert!(matches!(
        decide(&core("0.9.0", 1..=4, false), &game("0.1.0", 1, 1)),
        Decision::Welcome(Welcome { protocol: 1, core_outdated: None, .. })
    ));
}

#[test]
fn versions_are_compared_by_their_numbers() {
    for (a, b) in [
        ("0.1.0", "0.2.0"),
        ("0.9.9", "0.10.0"),
        ("1.0.0-beta", "1.0.0"),
        ("1.2", "1.2.1"),
        ("0.1.0+a", "0.1.1"),
    ] {
        assert!(is_older(a, b), "{a} < {b}");
        assert!(!is_older(b, a), "{b} > {a}");
    }
    for (a, b) in [("1.0", "1.0.0"), ("1.0.0", "1.0.0"), ("odd", "1.0.0"), ("1.0.0", "odd"), ("", "")] {
        assert!(!is_older(a, b) && !is_older(b, a), "{a} = {b}");
    }
}

#[test]
fn login_data_never_gets_past_reading() {
    let sent = json!({
        "java": "/java/bin/java", "class_path": ["/a.jar"], "main_class": "Main", "game_dir": "/games/one",
        "jvm_args": ["-Xmx2G", "-Dlauncher.accessToken=SECRET", "-Dfabric.x=1", "-DsessionId=SECRET"],
        "game_args": [
            "--username", "SECRET", "--version", "26.4.1", "--accessToken", "SECRET", "--uuid=SECRET",
            "--xuid", "SECRET", "--clientId", "SECRET", "--gameDir", "/games/one", "--userType", "--demo",
            "--ACCESSTOKEN", "SECRET"
        ],
    });
    let profile: LaunchProfile = serde_json::from_value(sent).unwrap();
    assert_eq!(profile.jvm_args, ["-Xmx2G", "-Dfabric.x=1"]);
    assert_eq!(profile.game_args, ["--version", "26.4.1", "--gameDir", "/games/one", "--demo"]);
    assert_eq!(profile.login_args_removed, 9);
    assert!(!format!("{profile:?}").contains("SECRET"));
    let again: LaunchProfile = serde_json::from_value(serde_json::to_value(&profile).unwrap()).unwrap();
    assert_eq!(again, profile);
}

#[test]
fn login_data_repeated_under_another_name_goes_too() {
    let sent = json!({
        "java": "/home/Steve/java", "class_path": ["/home/Steve/a.jar"], "main_class": "Main", "game_dir": "/home/Steve",
        "jvm_args": ["-Dtitle=Playing as Steve!", "-Downer=Steve", "-Dnatives=/home/Steve/natives", "-Dx=SteveLike",
            "-Dy=a-0123456789abcdef0123456789abcdef-b", "-Dfile.encoding=UTF-8"],
        "game_args": ["--username", "Steve", "--nick", "Steve", "--assetsDir", "/home/Steve/assets", "--other=Steve",
            "--uuid", "0123456789abcdef0123456789abcdef", "--demo", "--xuid", "7", "--level", "7"],
        "started_at": 1_766_540_000_000_u64,
    });
    let profile: LaunchProfile = serde_json::from_value(sent).unwrap();
    assert_eq!(profile.jvm_args, ["-Dnatives=/home/Steve/natives", "-Dx=SteveLike", "-Dfile.encoding=UTF-8"]);
    assert_eq!(profile.game_args, ["--assetsDir", "/home/Steve/assets", "--demo", "--level", "7"]);
    assert_eq!((profile.started_at, profile.login_args_removed), (1_766_540_000_000, 8));
}

/// Spec 10: whatever an AI asks for is drawn by a background game.
#[test]
fn an_ai_never_makes_the_users_game_draw_or_open_something() {
    let head = |more: Value| {
        let mut head = json!({"id": 1, "recording_id": uuid(), "job_id": uuid(), "ticks": [600], "count": 1,
        "width": 640, "height": 360, "show_hud": false, "show_hand": false, "show_nametags": false,
        "order": {
            "job_id": uuid(), "recording_id": uuid(), "settings": {}, "start": 0.0, "first_frame": 0,
            "frames_total": 1, "sound": null,
            "ring": {"path": "/x", "generation": 1, "width": 2, "height": 2, "slots": 1, "first_slot": 0,
                "slot_step": 0, "pixels_at": 0, "file_size": 0}
        }});
        head.as_object_mut().unwrap().extend(more.as_object().unwrap().clone());
        match Decoded::<ToGame>::read(head.to_string().as_bytes()) {
            Ok(Decoded::Known(message)) => message,
            other => panic!("{other:?}"),
        }
    };
    let (main, worker) = (ClientRole::Main, ClientRole::Worker);
    for kind in ["open_recording", "close_recording", "export_begin", "export_resume"] {
        let by = |who: &str| head(json!({"type": kind, "by": who}));
        assert!(by("human").fits_role(main), "{kind}");
        assert!(!by("ai:claude-code").fits_role(main), "{kind}");
        assert!(by("ai:claude-code").fits_role(worker) && by("human").fits_role(worker), "{kind}");
        // It cannot be left out by mistake.
        let without = json!({"type": kind, "id": 1, "recording_id": uuid(), "job_id": uuid()});
        assert!(matches!(Decoded::<ToGame>::read(without.to_string().as_bytes()), Ok(Decoded::Bad(_))));
    }
    for kind in ["preview_request", "make_restart_points", "import_begin", "worker_stop"] {
        let message = head(json!({"type": kind, "format": "flashback", "name": "a"}));
        assert!(!message.fits_role(main) && message.fits_role(worker), "{kind}");
    }
    let record = head(json!({"type": "recording_control", "action": "start", "by": "ai:claude-code"}));
    assert!(record.fits_role(main) && !record.fits_role(worker));
    let call = ToCore::ToolCall { id: 1, tool: "status".to_owned(), args: Value::Null };
    assert!(call.fits_role(main) && !call.fits_role(worker));
    let keep = ToCore::KeepRestartPoint { id: 1, recording_id: uuid().parse().unwrap(), tick: 600 };
    assert!(keep.fits_role(main) && !keep.fits_role(worker));
}

fn uuid() -> &'static str {
    "00000000-0000-4000-8000-000000000001"
}
