use std::io;

use teseract_core::{Error, Text};

/// Why a file cannot be brought in.
#[derive(Debug)]
pub enum Trouble {
    /// It is no recording of a mod that is known here.
    Stranger,
    /// It is one, but its contents make no sense. `what` is for the log and holds nothing from the file.
    Damaged(&'static str),
    /// More than any real recording has.
    TooLarge(&'static str),
    /// It was made with a version of Minecraft that cannot be brought in yet. The version as the file says it.
    Version(String),
    /// The disk.
    Disk(io::Error),
    /// Whoever takes the items wants no more.
    Stopped,
}

impl From<io::Error> for Trouble {
    fn from(error: io::Error) -> Self {
        Self::Disk(error)
    }
}

impl Trouble {
    /// For the log: what is wrong with the file. Nothing from the file is in it.
    pub const fn what(&self) -> Option<&'static str> {
        match self {
            Self::Damaged(what) | Self::TooLarge(what) => Some(what),
            _ => None,
        }
    }

    /// The same in words for whoever wants to bring it in.
    pub fn into_error(self) -> Error {
        match self {
            Self::Stranger => Error::invalid(
                Text::new("플래시백 녹화본이 아니에요.", "This is not a recording of Flashback."),
                Text::new(
                    "마인크래프트 폴더의 flashback/replays에 있는 .zip 파일을 골라 주세요.",
                    "Choose a .zip file from flashback/replays in the Minecraft folder.",
                ),
            ),
            Self::Damaged(_) => Error::import_damaged(),
            Self::TooLarge(_) => Error::invalid(
                Text::new(
                    "진짜 녹화본에 있을 수 없는 크기가 적혀 있어서 열지 않았어요.",
                    "It names a size that no real recording has, so it was not opened.",
                ),
                Text::new(
                    "믿을 수 있는 곳에서 받은 파일인지 확인해 주세요.",
                    "Check that the file comes from somebody you trust.",
                ),
            ),
            Self::Version(version) => Error::Unsupported {
                problem: Text::new(
                    format!("마인크래프트 {version}의 녹화본은 아직 가져올 수 없어요."),
                    format!("Recordings of Minecraft {version} cannot be brought in yet."),
                ),
                fix: Text::new(
                    "지금은 26.4와 26.4.1에서 만든 플래시백 녹화본만 가져올 수 있어요.",
                    "For now only recordings that Flashback made in 26.4 and 26.4.1 can be brought in.",
                ),
            },
            Self::Disk(error) => Error::internal(format!("the file to bring in: {error}")),
            Self::Stopped => Error::internal("not wanted any more"),
        }
    }
}
