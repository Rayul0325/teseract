use crate::names::named_enum;

/// A language the texts are written in.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Language {
    /// Korean
    Ko,
    /// English
    En,
}

named_enum! {
    /// The `language` setting.
    #[derive(Default)]
    pub enum LanguageSetting {
        /// Follow the computer.
        #[default]
        Auto = "auto",
        /// Always Korean.
        Ko = "ko",
        /// Always English.
        En = "en",
    }
}

impl LanguageSetting {
    /// Picks the language. `computer` is what the system reports, such as `ko-KR` or `en_US.UTF-8`.
    /// Anything other than Korean becomes English.
    pub fn resolve(self, computer: Option<&str>) -> Language {
        let korean = || {
            let primary = computer.unwrap_or_default().split(['-', '_', '.']).next().unwrap_or_default();
            primary.eq_ignore_ascii_case("ko")
        };
        match self {
            Self::Ko => Language::Ko,
            Self::Auto if korean() => Language::Ko,
            Self::Auto | Self::En => Language::En,
        }
    }
}

/// A fixed text in both languages.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Words {
    /// Korean
    pub ko: &'static str,
    /// English
    pub en: &'static str,
}

impl Words {
    /// The text in one language.
    pub const fn get(self, lang: Language) -> &'static str {
        match lang {
            Language::Ko => self.ko,
            Language::En => self.en,
        }
    }
}

impl From<Words> for Text {
    fn from(words: Words) -> Self {
        Self::new(words.ko, words.en)
    }
}

/// A text in both languages, made while running.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Text {
    /// Korean
    pub ko: String,
    /// English
    pub en: String,
}

impl Text {
    /// Write whole sentences in plain words that a non-developer understands.
    pub fn new(ko: impl Into<String>, en: impl Into<String>) -> Self {
        Self { ko: ko.into(), en: en.into() }
    }

    /// The text in one language.
    pub fn get(&self, lang: Language) -> &str {
        match lang {
            Language::Ko => &self.ko,
            Language::En => &self.en,
        }
    }
}
