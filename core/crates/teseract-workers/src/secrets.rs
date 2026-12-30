//! What must never be written down: words that name a secret, and text that looks like one.

/// An option, setting or variable with one of these in its name is about signing in or about who is playing.
const NAMES: &[&str] = &[
    "token",
    "password",
    "passwd",
    "proxypass",
    "secret",
    "credential",
    "session",
    "auth",
    "account",
    "username",
    "uuid",
    "xuid",
    "clientid",
    "client_id",
    "client-id",
    "xbox",
    "msa",
    "usertype",
    "userproperties",
    "profileproperties",
    "proxy",
    "email",
    "login",
    "apikey",
    "api_key",
    "api-key",
    "quickplay",
];

/// Whether a value with this name is a secret or says who is playing. Capital letters do not matter.
pub(crate) fn is_secret_name(name: &str) -> bool {
    let name = name.to_ascii_lowercase();
    NAMES.iter().any(|word| name.contains(word))
}

/// Whether a file or folder of settings may hold a login, such as those of mods that switch accounts.
pub(crate) fn is_secret_file(name: &str) -> bool {
    let name = name.to_ascii_lowercase();
    let whole = ["token", "password", "passwd", "secret", "credential", "session", "account"];
    let first = name.split('.').next().unwrap_or_default();
    whole.iter().any(|word| name.contains(word)) || matches!(first, "ias" | "reauth" | "authme" | "oauth")
}

/// Whether some part of the text looks like a token. `is_path` allows what is usual in names of folders: long
/// hexadecimal numbers and ids.
pub(crate) fn looks_secret(text: &str, is_path: bool) -> bool {
    has_signed_token(text) || runs(text).any(|run| is_random(run) || (!is_path && is_long_hex(run)))
}

/// A signed web token always begins with `{"` in base64.
pub(crate) fn has_signed_token(text: &str) -> bool {
    text.match_indices("eyJ").any(|(at, _)| run_at(text, at).len() >= 16)
}

/// The run of token letters that begins at `at`, which is the start of a letter.
fn run_at(text: &str, at: usize) -> &str {
    let rest = text.get(at..).unwrap_or_default();
    let end = rest.find(|c: char| !is_token_letter(c)).unwrap_or(rest.len());
    rest.get(..end).unwrap_or_default()
}

const fn is_token_letter(c: char) -> bool {
    c.is_ascii_alphanumeric() || matches!(c, '_' | '+' | '=')
}

fn runs(text: &str) -> impl Iterator<Item = &str> {
    text.split(|c| !is_token_letter(c)).filter(|run| run.len() >= 24)
}

fn is_long_hex(run: &str) -> bool {
    run.len() >= 32 && run.bytes().all(|b| b.is_ascii_hexdigit())
}

/// Letters and digits in no order. Words joined by capital letters change their kind of letter now and then,
/// random text nearly every time, and it has digits in several places.
fn is_random(run: &str) -> bool {
    let kind = |b: u8| match b {
        b'0'..=b'9' => 0,
        b'a'..=b'z' => 1,
        b'A'..=b'Z' => 2,
        _ => 3,
    };
    let bytes = run.as_bytes();
    let has = |wanted| bytes.iter().any(|&b| kind(b) == wanted);
    let count = |wanted: fn(u8, u8) -> bool| {
        bytes.windows(2).filter(|pair| matches!(pair, [a, b] if wanted(*a, *b))).count()
    };
    let changes = bytes.windows(2).filter(|pair| matches!(pair, [a, b] if kind(*a) != kind(*b))).count();
    let numbers = count(|a, b| !a.is_ascii_digit() && b.is_ascii_digit());
    run.len() >= 24
        && has(0)
        && has(1)
        && has(2)
        && (changes * 2 >= run.len() || (changes * 5 >= run.len() * 2 && numbers >= 3))
}

const REMOVED: &str = "[removed]";

/// A line of output as it may go into a log. Whole values go rather than parts of them: a log with a hole is
/// better than one with half a token.
pub(crate) fn scrub(line: &str) -> String {
    // The game says who is playing at every start.
    if let Some(at) = line.find("Setting user:") {
        return format!("{}Setting user: {REMOVED}", line.get(..at).unwrap_or_default());
    }
    let mut clean = String::with_capacity(line.len());
    let mut rest = line;
    // Whether the word before said that a secret follows, as in `--accessToken abc` or `token: abc`.
    let mut follows = false;
    while !rest.is_empty() {
        let end = rest.find(char::is_whitespace).unwrap_or(rest.len());
        let (word, after) = rest.split_at(end);
        let gap = after.len() - after.trim_start().len();
        let named = names_a_secret(word);
        if word.is_empty() {
        } else if std::mem::take(&mut follows) {
            clean.push_str(REMOVED);
            // `Authorization: Bearer abc`
            follows = matches!(word.to_ascii_lowercase().as_str(), "bearer" | "basic" | "=" | ":");
        } else if let Some(Named { until, more }) = named {
            clean.push_str(word.get(..until).unwrap_or_default());
            if more {
                follows = true;
            } else {
                clean.push_str(REMOVED);
            }
        } else if word.eq_ignore_ascii_case("bearer") {
            clean.push_str(word);
            follows = true;
        } else if looks_secret(word, word.contains(['/', '\\'])) || is_uuid_like(word) {
            clean.push_str(REMOVED);
        } else {
            clean.push_str(word);
        }
        clean.push_str(after.get(..gap).unwrap_or_default());
        rest = after.get(gap..).unwrap_or_default();
    }
    clean
}

struct Named {
    /// Where the name with its `=` or `:` ends.
    until: usize,
    /// The value is the next word.
    more: bool,
}

/// `token=abc`, `"token":"abc"`, `--accessToken`, `token:`.
fn names_a_secret(word: &str) -> Option<Named> {
    let mut from = 0;
    while let Some(at) = word.get(from..)?.find(['=', ':']) {
        let until = from + at + 1;
        if is_secret_name(word.get(from..until)?) {
            return Some(Named { until, more: until == word.len() });
        }
        from = until;
    }
    (word.starts_with('-') && is_secret_name(word)).then_some(Named { until: word.len(), more: true })
}

/// The id of a player, or anything else shaped like one.
fn is_uuid_like(word: &str) -> bool {
    let inner = word.trim_matches(|c: char| !c.is_ascii_alphanumeric());
    inner.len() == 36
        && inner.bytes().enumerate().all(|(at, b)| match at {
            8 | 13 | 18 | 23 => b == b'-',
            _ => b.is_ascii_hexdigit(),
        })
}

/// Whether a bare value is an id like that of a player.
pub(crate) fn is_id(value: &str) -> bool {
    is_uuid_like(value) || is_long_hex(value)
}

#[cfg(test)]
mod tests {
    use super::*;

    const TOKEN: &str = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJtYWRlLXVwIn0.c2lnbmF0dXJl";

    #[test]
    fn finds_what_looks_like_a_token() {
        for text in [
            TOKEN,
            "x9Kd03LmQz7Rt5Vb1Nc8Wp4Ys6Hj2Gf",
            "XBL3.0 x=123;q8Rk2LmZx7Tt5Vb1Nc8Wp4Ys6Hj2Gf",
            "0123456789abcdef0123456789abcdef",
        ] {
            assert!(looks_secret(text, false), "{text}");
        }
        for text in [
            "fabric-loader-0.20.1-26.4.1",
            "net.fabricmc.loader.impl.launch.knot.KnotClient",
            "SomeVeryLongPackNameWithManyWords2026",
            "ClientModLoaderBootstrapHelper24",
            "31",
            "",
            "한글이 든 아주 긴 이름의 모드팩과 셰이더",
        ] {
            assert!(!looks_secret(text, false), "{text}");
        }
        let natives =
            "/Users/a/Library/Application Support/minecraft/bin/0123456789abcdef0123456789abcdef01234567";
        assert!(!looks_secret(natives, true));
        assert!(looks_secret(&format!("/tmp/{TOKEN}/x"), true));
    }

    #[test]
    fn a_log_line_loses_its_secrets_and_nothing_else() {
        for (line, clean) in [
            ("[main/INFO] Loading 52 mods:", "[main/INFO] Loading 52 mods:"),
            ("  - sodium 0.9.4+mc26.4.1", "  - sodium 0.9.4+mc26.4.1"),
            (
                "[Render thread/INFO]: Setting user: Steve_123",
                "[Render thread/INFO]: Setting user: [removed]",
            ),
            ("args --accessToken abc --version 26.4.1", "args --accessToken [removed] --version 26.4.1"),
            ("--accessToken=abc next", "--accessToken=[removed] next"),
            ("token: abc", "token: [removed]"),
            ("Authorization: Bearer abc", "Authorization: [removed] [removed]"),
            ("{\"sessionId\":\"abc\"}", "{\"sessionId\":[removed]"),
            ("id 069a79f4-44e9-4726-a5be-fca90e38aaf5 joined", "id [removed] joined"),
            ("한글 줄도\t그대로  둔다", "한글 줄도\t그대로  둔다"),
            ("", ""),
        ] {
            assert_eq!(scrub(line), clean);
        }
        assert_eq!(scrub(&format!("got {TOKEN}!")), "got [removed]");
    }

    #[test]
    fn settings_of_account_switchers_are_known() {
        for name in ["accounts.json", "ias.json", "ReAuth.toml", "discord_token.txt", "authme.json"] {
            assert!(is_secret_file(name), "{name}");
        }
        for name in ["iris.properties", "sodium-options.json", "bias.json", "authors-pack.json"] {
            assert!(!is_secret_file(name), "{name}");
        }
    }
}
