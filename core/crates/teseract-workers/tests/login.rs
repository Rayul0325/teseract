//! Login data in realistic launch lines never gets anywhere. The values are made up.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use std::fs;
use std::path::{Path, PathBuf};

use common::*;
use serde_json::json;
use teseract_core::{ClientRole, Error, RecordingId, Timestamp};
use teseract_link::LaunchProfile;
use teseract_workers::*;

fn words(text: &str) -> Vec<String> {
    text.split('|').map(|word| word.trim_matches('\n').trim_start().to_owned()).collect()
}

/// How the three launchers start a game with Fabric, with everything a careless mod might pass on.
fn launchers(user: &User) -> Vec<(&'static str, LaunchProfile)> {
    let game = user.game.to_str().unwrap();
    let base = user.told();
    let official = LaunchProfile {
        jvm_args: words(&format!(
            "-XstartOnFirstThread|-Djava.library.path={game}/bin/0f1e2d3c4b5a69788796a5b4c3d2e1f001234567|\
             -Djna.tmpdir={game}/bin/0f1e2d3c4b5a69788796a5b4c3d2e1f001234567|\
             -Dorg.lwjgl.system.SharedLibraryExtractPath={game}/bin/0f1e2d3c4b5a69788796a5b4c3d2e1f001234567|\
             -Dio.netty.native.workdir={game}/bin/0f1e2d3c4b5a69788796a5b4c3d2e1f001234567|\
             -Dminecraft.launcher.brand=minecraft-launcher|-Dminecraft.launcher.version=3.9.1|\
             -Xdock:name=Minecraft|-Xdock:icon={game}/icon.icns|\
             -DFabricMcEmu= net.minecraft.client.main.Main |-Xmx2G|-XX:+UnlockExperimentalVMOptions|-XX:+UseG1GC|\
             -XX:G1NewSizePercent=20|-XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump|\
             -Dlog4j.configurationFile={game}/assets/log_configs/client-1.21.2.xml|--add-opens=java.base/java.lang=ALL-UNNAMED|\
             --enable-native-access=ALL-UNNAMED"
        )),
        game_args: words(&format!(
            "--username|{NAME}|--version|fabric-loader-0.20.1-26.4.1|--gameDir|{game}|--assetsDir|{game}/assets|\
             --assetIndex|31|--uuid|{PLAYER}|--accessToken|{TOKEN}|--clientId|{CLIENT}|--xuid|{XUID}|\
             --versionType|release|--nick|{NAME}|--quickPlayPath|{game}/quickPlay/java/1766540000.json|\
             --quickPlayMultiplayer|play.example.org:25565"
        )),
        ..base.clone()
    };
    let prism = LaunchProfile {
        jvm_args: words(&format!(
            "-Xms512m|-Xmx6144m|-Duser.language=en|-Dorg.prismlauncher.instance.name=내 모드팩|\
             -Dorg.prismlauncher.window.dimensions=854x480|-Djava.library.path={game}/natives|\
             -Dprism.account={NAME}|-Dprism.sessionId=token:{TOKEN}:{PLAYER}|-Dhttp.proxyUser={NAME}|-Dhttp.proxyPassword=pw-{XUID}|\
             -agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=5005|-Xlog:gc*:file={game}/logs/gc.log"
        )),
        // Options joined by `=`, other capital letters, and the old way without names.
        game_args: words(&format!(
            "{NAME}|token:{TOKEN}:{PLAYER}|--USERNAME={NAME}|--Uuid=5f1c9a3e-7b2d-4c68-90ab-12cd34ef5678|--accesstoken={TOKEN}|\
             --session|token:{TOKEN}:{PLAYER}|--userType|msa|--userProperties|{{\"xuid\":[\"{XUID}\"]}}|\
             --profileProperties={{\"name\":\"{NAME}\"}}|--version|26.4.1|--assetsDir|{game}/assets|--assetIndex|31|\
             --width|854|--height|480|--server|play.example.org|--port|25565|--fullscreen"
        )),
        ..base.clone()
    };
    let modrinth = LaunchProfile {
        jvm_args: words(&format!(
            "-Djava.library.path={game}/natives/fabric-26.4.1-0.20.1|-Dfabric.addMods={game}/extra.jar|-Xmx4096M|\
             -javaagent:{game}/theseus.jar={TOKEN}|-Dmodrinth.process.id=5f1c9a3e-7b2d-4c68-90ab-12cd34ef5678|\
             -Dmodrinth.internal.quickplay.host=play.example.org|-Dmodrinth.odd={TOKEN}|-Dother={PLAYER}|--add-modules|jdk.unsupported"
        )),
        // The same values once more under harmless names.
        game_args: words(&format!(
            "--accessToken|{TOKEN}|--uuid|{PLAYER}|--username|{NAME}|--clientId|{CLIENT}|--xuid|{XUID}|--versionType|release|\
             --launcherExtra|{XUID}|--nick|{NAME}|--odd|{CLIENT}|--fabric.debug.x|yes|--version|26.4.1|--assetsDir|{game}/assets|\
             --assetIndex|31"
        )),
        ..base
    };
    vec![("official", official), ("prism", prism), ("modrinth", modrinth)]
}

/// The ways a description can reach the core: as a careless mod sends it, as our mod sends it, and past the link.
fn ways(told: &LaunchProfile) -> Vec<(&'static str, LaunchProfile)> {
    let through_the_link = |told: &LaunchProfile| -> LaunchProfile {
        serde_json::from_value(serde_json::to_value(told).unwrap()).unwrap()
    };
    vec![
        ("not cleaned", told.clone()),
        ("careless mod", through_the_link(told)),
        ("our mod", through_the_link(&as_our_mod_sends_it(told))),
    ]
}

/// What `LaunchDescription.java` does. It takes the login options with their values away, so nobody can tell any
/// more that a word left somewhere else is the name of the player.
fn as_our_mod_sends_it(told: &LaunchProfile) -> LaunchProfile {
    let login = ["username", "uuid", "xuid", "clientid", "usertype", "userproperties", "profileproperties"];
    let secret = ["token", "password", "secret", "credential", "session", "proxyuser", "proxypass"];
    let without = |args: &[String]| {
        let mut kept = Vec::new();
        let mut args = args.iter().peekable();
        while let Some(arg) = args.next() {
            let name = arg.split('=').next().unwrap().to_lowercase();
            let is_login = name.strip_prefix("--").is_some_and(|name| login.contains(&name))
                || (name.starts_with('-') && secret.iter().any(|word| name.contains(word)));
            if !is_login {
                kept.push(arg.clone());
            } else if arg.starts_with("--") && !arg.contains('=') {
                args.next_if(|value| !value.starts_with("--"));
            }
        }
        kept.retain(|arg| ![TOKEN, PLAYER, XUID, CLIENT].iter().any(|secret| arg.contains(secret)));
        kept
    };
    LaunchProfile {
        jvm_args: without(&told.jvm_args),
        game_args: without(&told.game_args),
        started_at: 1_766_540_000_000,
        ..told.clone()
    }
}

fn check(place: &str, text: &str) {
    for secret in secrets() {
        assert!(!text.contains(secret), "{secret} in {place}");
    }
}

#[test]
fn a_profile_keeps_what_is_needed_and_nothing_about_the_login() {
    let user = User::new(json!({}));
    let game = user.game.to_str().unwrap();
    let all = launchers(&user);
    for (launcher, way, told) in all
        .iter()
        .flat_map(|(launcher, told)| ways(told).into_iter().map(move |(way, told)| (*launcher, way, told)))
    {
        let profile = GameProfile::new("26.4.1", told.clone(), Timestamp::now());
        check(&format!("{launcher}, {way}"), &format!("{profile:?}"));
        check(launcher, &serde_json::to_string(&profile).unwrap());
        assert_eq!((&profile.java, &profile.class_path), (&told.java, &told.class_path));
        assert_eq!((&profile.main_class, &profile.game_dir), (&told.main_class, &told.game_dir));
        let args = profile.game_args.join(" ");
        assert!(args.contains(&format!("--assetsDir {game}/assets --assetIndex 31")), "{args}");
        assert!(args.contains("--version "), "{args}");
        for gone in [
            "--nick",
            "--launcherExtra",
            "--versionType",
            "example.org",
            "fullscreen",
            "gameDir",
            "quickPlay",
            "--width",
        ] {
            assert!(!args.contains(gone), "{gone} in {args}");
        }
        for gone in [
            "-Xm",
            "-XX",
            "-agent",
            "-javaagent",
            "-Xdock",
            "-Xlog",
            "-Dmodrinth",
            "-Dorg.prism",
            "-Dminecraft.launcher",
        ] {
            assert!(
                !profile.jvm_args.iter().any(|arg| arg.starts_with(gone)),
                "{gone}: {:?}",
                profile.jvm_args
            );
        }
        let java = profile.jvm_args.join(" ");
        let needed: &[&str] = match launcher {
            "official" => &[
                "bin/0f1e2d3c4b5a69788796a5b4c3d2e1f001234567",
                "-DFabricMcEmu= net.minecraft.client.main.Main ",
                "--add-opens=java.base/java.lang=ALL-UNNAMED",
                "--enable-native-access=ALL-UNNAMED",
                "log_configs/client-1.21.2.xml",
                "-XstartOnFirstThread",
            ],
            "prism" => &["-Djava.library.path=", "-Duser.language=en"],
            _ => &["-Djava.library.path=", "-Dfabric.addMods=", "--add-modules=jdk.unsupported"],
        };
        for needed in needed {
            assert!(java.contains(needed), "{launcher}: {needed} missing in {java}");
        }
        assert_eq!(args.contains("--fabric.debug.x yes"), launcher == "modrinth");
        // Reading it back cleans it again and changes nothing.
        let again: GameProfile = serde_json::from_value(serde_json::to_value(&profile).unwrap()).unwrap();
        assert_eq!(again, profile);
    }
}

#[test]
fn a_file_with_login_data_from_elsewhere_is_cleaned_on_reading() {
    let user = User::new(json!({}));
    let (_, told) = launchers(&user).remove(2);
    let mut saved = serde_json::to_value(GameProfile::new("26.4.1", told.clone(), Timestamp::now())).unwrap();
    saved["game_args"] = json!(told.game_args);
    saved["jvm_args"] = json!(told.jvm_args);
    let read: GameProfile = serde_json::from_value(saved).unwrap();
    check("the profile", &format!("{read:?}"));
}

/// Looks into every file below the folder, also for the UTF-16 of Windows.
fn search(folder: &Path, found: &mut Vec<(PathBuf, &'static str)>) -> usize {
    let mut files = 0;
    for entry in fs::read_dir(folder).unwrap() {
        let path = entry.unwrap().path();
        if path.is_dir() {
            files += search(&path, found);
            continue;
        }
        files += 1;
        let Ok(bytes) = fs::read(&path) else { continue };
        for secret in secrets() {
            let wide: Vec<u8> = secret.encode_utf16().flat_map(u16::to_le_bytes).collect();
            let has = |wanted: &[u8]| bytes.windows(wanted.len()).any(|part| part == wanted);
            if has(secret.as_bytes()) || has(&wide) || path.to_string_lossy().contains(secret) {
                found.push((path.clone(), secret));
            }
        }
    }
    files
}

#[test]
fn no_file_no_log_and_no_error_has_login_data() {
    // The game even prints it, as some mods do.
    let says = format!(
        "Setting user: {NAME}\nSession ID is token:{TOKEN}:{PLAYER}\n--accessToken {TOKEN} --uuid {PLAYER}\nxuid={XUID} clientId: {CLIENT}\n\
         joined as 5f1c9a3e-7b2d-4c68-90ab-12cd34ef5678 with {TOKEN}\nthe end"
    );
    let user = User::new(json!({"says": says, "do": ["good", "good", "good", "crash at start"]}));
    let core = Core::start(&user.data(), limits());
    for (n, (launcher, told)) in launchers(&user).into_iter().enumerate() {
        // The mod sends it on its way through the link.
        let told = serde_json::from_value(serde_json::to_value(as_our_mod_sends_it(&told)).unwrap()).unwrap();
        let told = LaunchProfile { started_at: 1_766_540_000_000 + n as u64, ..told };
        core.workers.remember(&hello(ClientRole::Main, "26.4.1"), told).unwrap();
        core.preview("a", RecordingId::random()).unwrap_or_else(|error| panic!("{launcher}: {error:?}"));
        let report = user.reports()[n].to_string();
        check(launcher, &report);
        let log = user.data().join("workers/1.log");
        let whole = || fs::read_to_string(&log).ok().filter(|log| log.contains("the end"));
        let log = wait_for("the log", whole);
        assert!(log.contains("[removed]"), "{log}");
    }
    // Errors neither.
    let (_, mut told) = launchers(&user).remove(0);
    told.started_at = 1_766_550_000_000;
    core.workers.remember(&hello(ClientRole::Main, "26.4.1"), told).unwrap();
    let error = core.preview("a", RecordingId::random()).unwrap_err();
    check("the error", &format!("{error:?} {}", error.message(teseract_core::Language::Ko)));
    check("the view", &serde_json::to_string(&core.workers.view(teseract_core::Language::Ko)).unwrap());
    core.stop();

    let mut found = Vec::new();
    let files = search(&user.data(), &mut found);
    assert!(files > 15, "{files}");
    assert_eq!(found, []);
    // The search works.
    write(&user.data().join("workers/x"), &format!("a{TOKEN}"));
    search(&user.data(), &mut found);
    assert_eq!(found.len(), 1);
}

#[test]
fn the_most_recent_game_of_each_version_line_is_remembered() {
    let user = User::new(json!({}));
    let core = Core::start(&user.data(), limits());
    assert_eq!(core.workers.check("26.4.1"), Err(Error::NoGameProfile));
    let remember = |version: &str, more: &str| {
        let mut told = user.told();
        told.jvm_args.push(more.to_owned());
        core.workers.remember(&hello(ClientRole::Main, version), told).unwrap();
    };
    remember("26.4.1", "-Dn=1");
    remember("27.1", "-Dn=2");
    remember("26.4.2", "-Dn=3");
    // What a background game says about itself does not count.
    let mut told = user.told();
    told.jvm_args.push("-Dn=4".to_owned());
    core.workers.remember(&hello(ClientRole::Worker, "26.4.1"), told.clone()).unwrap();
    told.game_dir = std::path::absolute(user.data().join("workers/1")).unwrap();
    core.workers.remember(&hello(ClientRole::Main, "26.4.1"), told).unwrap();
    core.stop();

    // Another core knows them too.
    let core = Core::start(&user.data(), limits());
    for version in ["26.4.1", "26.4", "26.4.9", "27.1.3"] {
        assert_eq!(core.workers.check(version), Ok(()), "{version}");
    }
    let mismatch = Error::VersionMismatch { recorded: "26.3.1".to_owned(), needed: "26.3".to_owned() };
    assert_eq!(core.workers.check("26.3.1"), Err(mismatch));
    let saved: GameProfiles = core.store.game_profiles().unwrap().unwrap();
    let (old, new) =
        (saved.get(&VersionLine::of("26.4")).unwrap(), saved.get(&VersionLine::of("27.1")).unwrap());
    assert!(old.jvm_args.contains(&"-Dn=3".to_owned()) && new.jvm_args.contains(&"-Dn=2".to_owned()));
    assert_eq!(old.mc_version, "26.4.2");

    // The user removed the game, or the launcher took its Java away.
    fs::rename(user.game.join("libraries/c.jar"), user.game.join("libraries/d.jar")).unwrap();
    assert_eq!(core.workers.check("26.4.1"), Err(Error::NoGameProfile));
    core.stop();

    // A broken file is no reason not to start.
    fs::write(user.data().join("game-profiles.json"), "{\"format\":9").unwrap();
    let core = Core::start(&user.data(), limits());
    assert_eq!(core.workers.check("26.4.1"), Err(Error::NoGameProfile));
    core.workers.remember(&hello(ClientRole::Main, "26.4.1"), user.told()).unwrap();
    core.stop();
}

#[test]
fn the_game_that_started_last_counts_whoever_speaks_last() {
    let user = User::new(json!({}));
    let mine = |started_at: u64, n: u32| {
        let mut told = user.told();
        told.started_at = started_at;
        told.jvm_args.push(format!("-Dn={n}"));
        told
    };
    let kept = |core: &Core| {
        let saved: GameProfiles = core.store.game_profiles().unwrap().unwrap();
        let args = saved.get(&VersionLine::of("26.4")).unwrap().jvm_args.clone();
        args.into_iter().find(|arg| arg.starts_with("-Dn=")).unwrap()
    };
    let hello = hello(ClientRole::Main, "26.4.1");
    let (early, late, future) = (1_766_540_000_000, 1_766_550_000_000, u64::MAX);
    let mut core = Core::start(&user.data(), limits());
    for (told, wanted) in [
        (mine(0, 1), "-Dn=1"),
        // Without times the last one counts.
        (mine(0, 2), "-Dn=2"),
        (mine(late, 3), "-Dn=3"),
        (mine(early, 4), "-Dn=3"),
        (mine(0, 5), "-Dn=3"),
        // A clock that was wrong is not believed.
        (mine(future, 6), "-Dn=3"),
        (mine(late, 7), "-Dn=7"),
    ] {
        core.workers.remember(&hello, told).unwrap();
        assert_eq!(kept(&core), wanted);
        // The core starts anew, and everybody tells again.
        core.stop();
        core = Core::start(&user.data(), limits());
        assert_eq!(kept(&core), wanted);
    }
    // The same game connects again: its background game stays.
    let game = core.preview("a", RecordingId::random()).unwrap();
    core.workers.remember(&hello, mine(late, 7)).unwrap();
    assert_eq!(core.preview("a", RecordingId::random()), Ok(game));
    // The installation that started last is gone from the disk.
    let other = user.space.path().join("other");
    fs::create_dir_all(&other).unwrap();
    core.workers.remember(&hello, LaunchProfile { game_dir: other.clone(), ..mine(late + 1, 8) }).unwrap();
    fs::remove_dir_all(&other).unwrap();
    core.workers.remember(&hello, mine(early, 9)).unwrap();
    assert_eq!(kept(&core), "-Dn=9");
    core.stop();
}

#[test]
fn versions_belong_to_lines() {
    for (version, line) in [
        ("26.4.1", "26.4"),
        ("26.4", "26.4"),
        ("26.4-snapshot-3", "26.4"),
        ("26.4.1-rc-1", "26.4"),
        ("26w14a", "26w14a"),
        ("", ""),
    ] {
        assert_eq!(VersionLine::of(version).as_str(), line, "{version}");
    }
}
