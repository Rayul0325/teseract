//! The options file of a background game: the user's own, with a few lines changed.

/// Settings a background game must not take over from the user.
const CHANGED: &[(&str, &str)] = &[
    // Never heard. The sound for videos is taken before it would reach the speakers.
    ("soundCategory_master", "0.0"),
    ("narrator", "0"),
    // Never seen.
    ("fullscreen", "false"),
    ("startedCleanly", "true"),
    // Goes on without anybody looking at it or pressing a key, as fast as the work needs.
    ("pauseOnLostFocus", "false"),
    ("inactivityFpsLimit", "\"minimized\""),
    ("enableVsync", "false"),
    ("maxFps", "260"),
    // Nothing that waits for a click or tells about the network.
    ("onboardAccessibility", "false"),
    ("skipMultiplayerWarning", "true"),
    ("tutorialStep", "none"),
    ("realmsNotifications", "false"),
    ("telemetryOptInExtra", "false"),
];
/// Says where the user played last.
const LEFT_OUT: &[&str] = &["lastServer"];
/// The most the game itself offers. Mods allow far more, which would not fit into the memory.
const FARTHEST_VIEW: u32 = 32;

/// The options for a background game, from those of the user if there are any.
pub(crate) fn adjust(user: Option<&str>) -> String {
    let mut text = String::new();
    let mut add = |key: &str, value: &str| {
        text.push_str(key);
        text.push(':');
        text.push_str(value);
        text.push('\n');
    };
    for line in user.unwrap_or_default().lines() {
        let Some((key, value)) = line.split_once(':') else { continue };
        if LEFT_OUT.contains(&key) || CHANGED.iter().any(|(changed, _)| *changed == key) {
            continue;
        }
        let too_far = matches!(key, "renderDistance" | "simulationDistance")
            && value.trim().parse::<u32>().is_ok_and(|chunks| chunks > FARTHEST_VIEW);
        if too_far {
            add(key, &FARTHEST_VIEW.to_string());
        } else {
            add(key, value);
        }
    }
    for (key, value) in CHANGED {
        add(key, value);
    }
    text
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_what_the_picture_looks_like_and_changes_the_rest() {
        let user = "version:4903\r\nrenderDistance:64\r\nsimulationDistance:12\r\nfov:0.5\r\n\
            resourcePacks:[\"vanilla\",\"file/내 팩.zip\"]\r\nfullscreen:true\r\nsoundCategory_master:1.0\r\n\
            soundCategory_music:0.3\r\nlastServer:play.example.org\r\nkey_key.attack:key.mouse.left\r\nmaxFps:60\r\n";
        let text = adjust(Some(user));
        let lines: Vec<&str> = text.lines().collect();
        for kept in [
            "version:4903",
            "renderDistance:32",
            "simulationDistance:12",
            "fov:0.5",
            "resourcePacks:[\"vanilla\",\"file/내 팩.zip\"]",
            "soundCategory_music:0.3",
            "key_key.attack:key.mouse.left",
            "soundCategory_master:0.0",
            "fullscreen:false",
            "maxFps:260",
        ] {
            assert_eq!(lines.iter().filter(|line| **line == kept).count(), 1, "{kept}");
        }
        assert!(!text.contains("example.org") && !text.contains("fullscreen:true") && !text.contains('\r'));
        assert_eq!(adjust(Some(&text)), text);
    }

    #[test]
    fn works_without_a_file_or_with_a_broken_one() {
        assert_eq!(adjust(None), adjust(Some("nonsense\n\n")));
        assert!(adjust(None).contains("fullscreen:false\n"));
    }
}
