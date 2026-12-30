use std::fmt;
use std::str::FromStr;

use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::{Error, Text};

macro_rules! ids {
    ($($(#[$meta:meta])* $name:ident,)+) => {$(
        $(#[$meta])*
        #[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize, Deserialize)]
        #[serde(transparent)]
        pub struct $name(pub Uuid);

        impl $name {
            /// A new id that no one else has.
            pub fn random() -> Self {
                Self(Uuid::new_v4())
            }
        }

        impl fmt::Display for $name {
            fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                self.0.fmt(f)
            }
        }

        impl FromStr for $name {
            type Err = Error;

            fn from_str(text: &str) -> Result<Self, Error> {
                text.parse().map(Self).map_err(|_| {
                    Error::invalid(
                        Text::new(format!("아이디 모양이 아니에요: {text}."), format!("This is not an id: {text}.")),
                        Text::new(
                            "목록에서 본 아이디를 그대로 넣어 주세요.",
                            "Copy the id exactly as a list shows it.",
                        ),
                    )
                })
            }
        }
    )+};
}

ids! {
    /// One recording. Never changes.
    RecordingId,
    /// One scene, which is also one place to work.
    SceneId,
    /// One track of a scene.
    TrackId,
    /// One keyframe of a track.
    KeyframeId,
    /// One marker of a recording.
    MarkerId,
    /// One export job.
    JobId,
    /// One connected game.
    ClientId,
    /// One turn: from taking a scene to letting it go.
    TurnId,
    /// One item in the trash.
    TrashItemId,
}
