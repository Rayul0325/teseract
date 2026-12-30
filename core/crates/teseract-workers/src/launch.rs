//! What a background game is started with. `docs/protocol.md`, section 11, says what the mod expects.

use std::ffi::OsString;
use std::io;
use std::path::{Component, Path, PathBuf};

use teseract_core::ClientId;
use teseract_link::Graphics;

use crate::crash::JAVA_CRASH;
use crate::folder::{ASSETS, ASSETS_FOLDER, MODS_FOLDER, NATIVES, RESOURCE_PACKS};
use crate::profile::{GRAPHICS, GameProfile};
use crate::secrets::is_secret_name;
use crate::sys::encode;

/// Java programs and libraries unpack files into these places. The user's launcher names a folder of its own.
const UNPACK_PLACES: &[&str] =
    &["org.lwjgl.system.SharedLibraryExtractPath", "jna.tmpdir", "io.netty.native.workdir"];
/// Nothing may open a window before our mod is there to prevent it. Fabric would show which mods do not fit and
/// wait for a click. The second one is for mods that open windows of Java; the game itself sets it too, but later.
const NO_WINDOWS: &[&str] = &["-Dfabric.noGui=true", "-Djava.awt.headless=true"];
/// Java on Windows takes the guard pages away from a stack that grows while native code calls back into Java, as the
/// translator of the shaders does. About one start in ten ended by that, without a word (JDK-8394484; Microsoft's Java
/// has the cure since 25.0.5.1, others do not). A stack that is there from the beginning does not grow. The first two let
/// a Java start that does not know the third.
const WHOLE_STACKS: &[&str] =
    &["-XX:+IgnoreUnrecognizedVMOptions", "-XX:+UnlockDiagnosticVMOptions", "-XX:+AlwaysPreTouchStacks"];
/// Folders of the user's game that a background game has too, so that an option can point there.
const OWN_FOLDERS: &[&str] =
    &["mods", "config", "shaderpacks", "resourcepacks", "logs", "crash-reports", NATIVES];
/// Java adds the options in these to every program, in front of ours or, worse, after them.
const JAVA_VARIABLES: &[&str] = &["JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH"];

/// How the folders of a background game are named to it.
struct Places {
    game: String,
    data: String,
    assets: String,
}

impl Places {
    /// The whole paths, as from any launcher: mods count on that. Flashback ends the game at its first picture if Fabric
    /// has only `.` for its folder. But Java on Windows loses letters that the language of Windows does not have, and
    /// the user's name may have some. Then they are named as seen from the folder of the game, where it is started.
    fn of(folder: &Path) -> Self {
        let whole = |path: &Path| {
            let text = path.to_str().filter(|text| path.is_absolute() && !text.starts_with(r"\\?\"))?;
            encode(text).is_ok().then(|| text.to_owned())
        };
        let all = || {
            let workers = folder.parent()?;
            Some(Self {
                game: whole(folder)?,
                data: whole(workers.parent()?)?,
                assets: whole(&workers.join(ASSETS))?,
            })
        };
        all().unwrap_or_else(|| Self {
            game: ".".to_owned(),
            data: "../..".to_owned(),
            assets: format!("../{ASSETS}"),
        })
    }
}

/// All arguments after the Java program, one each. The game runs in `folder`, which is `workers/<number>` inside the
/// Teseract folder. `graphics` is set if it should not draw like the user's game.
pub(crate) fn arguments(
    profile: &GameProfile,
    folder: &Path,
    heap_mb: u64,
    id: ClientId,
    graphics: Option<Graphics>,
) -> Vec<String> {
    let places = Places::of(folder);
    let mut args = vec![
        format!("-Xmx{heap_mb}m"),
        "-Xms128m".to_owned(),
        "-XX:+UseG1GC".to_owned(),
        // Gives memory back while there is nothing to do.
        "-XX:G1PeriodicGCInterval=30000".to_owned(),
        // A crash of Java itself is described in the folder of the game.
        format!("-XX:ErrorFile={JAVA_CRASH}"),
        "-Dstdout.encoding=UTF-8".to_owned(),
        "-Dstderr.encoding=UTF-8".to_owned(),
    ];
    if cfg!(windows) {
        args.extend(WHOLE_STACKS.iter().map(|option| (*option).to_owned()));
    }
    let property = |arg: &str| arg.strip_prefix("-D")?.split_once('=').map(|(name, _)| name.to_owned());
    for arg in &profile.jvm_args {
        let ours = property(arg).is_some_and(|name| UNPACK_PLACES.contains(&name.as_str()));
        if !ours && !arg.starts_with(MODS_FOLDER) {
            args.push(own_folder(arg, &profile.game_dir));
        }
    }
    args.extend(UNPACK_PLACES.iter().map(|name| format!("-D{name}={NATIVES}")));
    // This makes it a background game, and the `client_id` for its `hello`. The core accepts no other.
    args.extend([format!("-Dteseract.worker={id}"), format!("-Dteseract.data={}", places.data)]);
    // Java on a Mac does not report this option, and no window library works without it.
    let first_thread = "-XstartOnFirstThread";
    if cfg!(target_os = "macos") && !args.iter().any(|arg| arg == first_thread) {
        args.push(first_thread.to_owned());
    }
    let entries: Vec<String> = profile
        .class_path
        .iter()
        .map(|entry| profile.game_dir.join(entry).to_string_lossy().into_owned())
        .collect();
    args.extend(NO_WINDOWS.iter().map(|option| (*option).to_owned()));
    args.extend(["-cp".to_owned(), entries.join(if cfg!(windows) { ";" } else { ":" })]);
    args.push(profile.main_class.clone());

    let mut game = profile.game_args.iter();
    while let Some(arg) = game.next() {
        if arg == RESOURCE_PACKS || arg == ASSETS_FOLDER || (arg == GRAPHICS && graphics.is_some()) {
            game.next();
        } else {
            args.push(arg.clone());
        }
    }
    args.extend(
        // The game insists on a token but starts with any word. In this mode it does not call Mojang's servers.
        ["--gameDir", &places.game, "--assetsDir", &places.assets, "--accessToken", "none"]
            .into_iter()
            .map(str::to_owned),
    );
    if let Some(graphics) = graphics {
        let name = match graphics {
            Graphics::Vulkan => "VULKAN",
            Graphics::Opengl => "OPENGL",
        };
        args.extend([GRAPHICS, name].map(str::to_owned));
    }
    if !profile.game_args.iter().any(|arg| arg == "--version") {
        // The game insists on it. It is gone if it was the same as the name of the player.
        args.extend(["--version".to_owned(), profile.mc_version.clone()]);
    }
    if !profile.game_args.iter().any(|arg| arg == "--offlineDeveloperMode") {
        args.push("--offlineDeveloperMode".to_owned());
    }
    args
}

/// The Java program for a background game. Windows has a second one, `javaw`, which shows what goes wrong at the start in
/// a window. The usual one prints it, and gets no window here either.
pub(crate) fn program(profile: &GameProfile) -> PathBuf {
    let java = &profile.java;
    let is_silent = java.file_name().is_some_and(|name| name.eq_ignore_ascii_case("javaw.exe"));
    let usual = java.with_file_name("java.exe");
    if is_silent && usual.exists() { usual } else { java.clone() }
}

/// Whether Fabric says in this line of output that it does not start, because a mod is missing or has the wrong
/// version. These words are the same in every language.
pub(crate) fn says_mods_do_not_fit(line: &str) -> bool {
    line.contains("Incompatible mods found!") || line.contains("Mod resolution failed")
}

/// Whether Java says in this line of output that it has no memory left.
pub(crate) fn says_memory_is_full(line: &str) -> bool {
    line.contains("java.lang.OutOfMemoryError")
}

/// Changes `-Dname=<game folder>/logs/x` into `-Dname=logs/x`, for the folders the game has itself.
fn own_folder(arg: &str, game_dir: &Path) -> String {
    let Some((name, value)) = arg.strip_prefix("-D").and_then(|property| property.split_once('=')) else {
        return arg.to_owned();
    };
    let Ok(below) = Path::new(value).strip_prefix(game_dir) else { return arg.to_owned() };
    let parts: Vec<String> = below
        .components()
        .map(|part| match part {
            Component::Normal(part) => part.to_string_lossy().into_owned(),
            _ => "..".to_owned(),
        })
        .collect();
    let is_own = parts.first().is_some_and(|first| OWN_FOLDERS.contains(&first.as_str()));
    if is_own && !parts.iter().any(|part| part == "..") {
        format!("-D{name}={}", parts.join("/"))
    } else {
        arg.to_owned()
    }
}

/// The contents of a file for `java @file`: one argument on each line, in quotes. This way there is no limit
/// for the length of the class path, which would not fit into a command of Windows.
///
/// Java looks at single bytes. In Japanese and Chinese Windows the second byte of a letter can be the same as
/// `\`, so this looks at bytes too.
pub(crate) fn argument_file(args: &[String]) -> io::Result<Vec<u8>> {
    let mut text = Vec::new();
    for arg in args {
        text.push(b'"');
        for byte in encode(arg)? {
            match byte {
                b'\\' | b'"' => text.extend([b'\\', byte]),
                b'\n' => text.extend(b"\\n"),
                b'\r' => text.extend(b"\\r"),
                b'\t' => text.extend(b"\\t"),
                0xc => text.extend(b"\\f"),
                _ => text.push(byte),
            }
        }
        text.extend(b"\"\n");
    }
    Ok(text)
}

/// Variables of the core that the game must not get: options for every Java, and anything secret a launcher may
/// have put there.
pub(crate) fn unwanted_variables(all: impl Iterator<Item = OsString>) -> Vec<OsString> {
    all.filter(|name| {
        let text = name.to_string_lossy();
        // Such as `DBUS_SESSION_BUS_ADDRESS` and `XAUTHORITY`, without which there is no window on Linux.
        let desktop = ["DBUS_", "XDG_", "XAUTH", "SESSION_MANAGER", "DESKTOP_", "SSH_AUTH_SOCK"];
        let is_proxy = text.to_ascii_lowercase().ends_with("_proxy");
        // Windows itself: the name of the user and similar.
        let is_system = matches!(text.to_ascii_uppercase().as_str(), "USERNAME" | "SESSIONNAME");
        JAVA_VARIABLES.iter().any(|java| text.eq_ignore_ascii_case(java))
            || (is_secret_name(&text)
                && !is_proxy
                && !is_system
                && !desktop.iter().any(|start| text.starts_with(start)))
    })
    .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use teseract_core::Timestamp;
    use teseract_link::LaunchProfile;

    fn profile(told: LaunchProfile) -> GameProfile {
        GameProfile::new("26.4.1", told, Timestamp::now())
    }

    #[test]
    fn the_background_game_gets_its_own_places() {
        let home =
            if cfg!(windows) { r"C:\Users\하늘 김\.minecraft" } else { "/Users/하늘 김/.minecraft" };
        let home = Path::new(home);
        let inside = |name: &str| home.join(name).to_string_lossy().into_owned();
        let args = arguments(
            &profile(LaunchProfile {
                java: "java".into(),
                jvm_args: vec![
                    "-Xmx8G".into(),
                    format!("-Djna.tmpdir={}", inside("bin/x")),
                    format!("-Dfabric.modsFolder={}", inside("other mods")),
                    format!("-Dsome.log={}", inside("logs")),
                    format!("-Dlog4j.configurationFile={}", inside("assets")),
                    "-DFabricMcEmu= net.minecraft.client.main.Main ".into(),
                ],
                class_path: vec![home.join("libraries/a b.jar"), "relative.jar".into()],
                main_class: "Knot".into(),
                game_args: [
                    "--gameDir",
                    "x",
                    "--assetsDir",
                    "y",
                    "--assetIndex",
                    "31",
                    "--resourcePackDir",
                    "z",
                ]
                .map(str::to_owned)
                .into(),
                game_dir: home.into(),
                started_at: 0,
                login_args_removed: 0,
            }),
            Path::new("."),
            1024,
            ClientId::random(),
            None,
        );
        let has = |wanted: &str| args.iter().filter(|arg| *arg == wanted).count() == 1;
        assert!(has("-Xmx1024m") && !args.iter().any(|arg| arg.contains("8G")));
        assert!(has("-Djna.tmpdir=natives") && has("-Dsome.log=logs"));
        assert!(has(&format!("-Dlog4j.configurationFile={}", inside("assets"))));
        assert!(has("-DFabricMcEmu= net.minecraft.client.main.Main "));
        assert!(!args.iter().any(|arg| arg.contains("other mods") || arg == "x" || arg == "y" || arg == "z"));
        let sign = if cfg!(windows) { ";" } else { ":" };
        assert!(has(&[inside("libraries/a b.jar"), inside("relative.jar")].join(sign)));
        let at = args.iter().position(|arg| arg == "Knot").unwrap();
        assert_eq!(
            args[at + 1..],
            [
                "--assetIndex",
                "31",
                "--gameDir",
                ".",
                "--assetsDir",
                "../assets",
                "--accessToken",
                "none",
                "--version",
                "26.4.1",
                "--offlineDeveloperMode"
            ]
        );
        assert_eq!(args.iter().any(|arg| arg == "-XstartOnFirstThread"), cfg!(target_os = "macos"));
        assert!(WHOLE_STACKS.iter().all(|option| has(option) == cfg!(windows)));
    }

    #[test]
    fn its_folders_have_whole_names_if_java_can_read_them() {
        let start = if cfg!(windows) { r"C:\Users\kim" } else { "/Users/하늘 김" };
        let folder = Path::new(start).join("workers").join("3");
        let places = Places::of(&folder);
        assert_eq!((places.data.as_str(), Path::new(&places.game)), (start, folder.as_path()));
        assert_eq!(Path::new(&places.assets), Path::new(start).join("workers").join(ASSETS));
        for odd in [Path::new("workers/3"), Path::new(r"\\?\C:\a\workers\3")] {
            assert_eq!(Places::of(odd).game, ".");
        }
        // No language of Windows has all of these letters, except the one that is all of Unicode.
        let odd = Path::new(r"C:\Users\하늘 ก ש\workers\3");
        if cfg!(windows) && encode(odd.to_str().unwrap()).is_err() {
            let places = Places::of(odd);
            assert_eq!(
                (places.game.as_str(), places.data.as_str(), places.assets.as_str()),
                (".", "../..", "../assets")
            );
        }
    }

    #[test]
    fn nothing_opens_a_window_at_the_start() {
        let space = tempfile::tempdir().unwrap();
        let java = |name: &str| space.path().join(name);
        let told = LaunchProfile {
            java: java("JavaW.exe"),
            jvm_args: vec!["-Dfabric.noGui=false".into(), "-Dfabric.log.file=/x.log".into()],
            game_dir: space.path().into(),
            ..LaunchProfile::default()
        };
        let profile = profile(told);
        std::fs::write(java("JavaW.exe"), "").unwrap();
        assert_eq!(program(&profile), java("JavaW.exe"));
        std::fs::write(java("java.exe"), "").unwrap();
        assert_eq!(program(&profile), java("java.exe"));
        // Of two options with one name the last counts.
        let args = arguments(&profile, Path::new("."), 1024, ClientId::random(), None);
        let last = args.iter().rfind(|arg| arg.starts_with("-Dfabric.noGui")).unwrap();
        assert_eq!(last, "-Dfabric.noGui=true");
        assert!(args.iter().any(|arg| arg == "-Djava.awt.headless=true"));
        assert!(!args.iter().any(|arg| arg.contains("x.log")));
        // The version was the same as the name of the player, so it is gone.
        let at = args.iter().position(|arg| arg == "--version").unwrap();
        assert_eq!(args[at + 1], "26.4.1");
    }

    #[test]
    fn the_argument_file_protects_odd_letters() {
        let args = [r#"C:\new folder\a"b"#, "# not a remark", "two\nlines", ""].map(str::to_owned);
        assert_eq!(
            argument_file(&args).unwrap(),
            b"\"C:\\\\new folder\\\\a\\\"b\"\n\"# not a remark\"\n\"two\\nlines\"\n\"\"\n"
        );
    }

    #[test]
    fn variables_with_java_options_or_secrets_stay_behind() {
        let names = [
            "PATH",
            "_JAVA_OPTIONS",
            "Classpath",
            "LAUNCHER_ACCESS_TOKEN",
            "DBUS_SESSION_BUS_ADDRESS",
            "USERNAME",
            "https_proxy",
            "INST_NAME",
        ];
        assert_eq!(
            unwanted_variables(names.into_iter().map(Into::into)),
            ["_JAVA_OPTIONS", "Classpath", "LAUNCHER_ACCESS_TOKEN"]
        );
    }
}
