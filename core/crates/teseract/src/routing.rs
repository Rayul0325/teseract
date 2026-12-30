//! Which game somebody's wish goes to. **This is the only place that decides it.**
//!
//! The user's own game does what its user asks, and nothing else, with one exception: recording. Everything an AI, a
//! script or the command line wants drawn goes to a background game, so the user is never disturbed (spec 10).
//!
//! [`teseract_link::Game::send`] refuses the same things once more before anything is sent.

use teseract_core::{Actor, ClientRole};

/// What somebody wants from a game.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Wish {
    /// Start, pause, resume, stop or cancel a recording, or mark a moment of it.
    Record,
    /// Draw a video.
    DrawVideo,
    /// Draw single pictures.
    DrawPictures,
    /// Pause what a game of the user draws, throw away a video that a person asked for, or close what is open in the editor.
    Interrupt,
}

/// The kind of game that does it. `None`: nobody does, because only the user may ask for it.
pub(crate) const fn game_for(who: &Actor, wish: Wish) -> Option<ClientRole> {
    match (wish, who) {
        (Wish::Record, _) => Some(ClientRole::Main),
        // The editor shows its pictures itself. If it asks for some all the same, it should not have to stop for them.
        (Wish::DrawPictures, _) => Some(ClientRole::Worker),
        (Wish::DrawVideo | Wish::Interrupt, Actor::Human) => Some(ClientRole::Main),
        (Wish::DrawVideo, Actor::Ai(_)) => Some(ClientRole::Worker),
        (Wish::Interrupt, Actor::Ai(_)) => None,
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn an_ai_reaches_the_users_game_only_for_recording() {
        let ai: Actor = "ai:claude-code".parse().unwrap();
        for wish in [Wish::Record, Wish::DrawVideo, Wish::DrawPictures, Wish::Interrupt] {
            let reaches = game_for(&ai, wish) == Some(ClientRole::Main);
            assert_eq!(reaches, wish == Wish::Record, "{wish:?}");
        }
        assert_eq!(game_for(&Actor::Human, Wish::DrawVideo), Some(ClientRole::Main));
        assert_eq!(game_for(&Actor::Human, Wish::Interrupt), Some(ClientRole::Main));
    }
}
