//! Who asks. MCP programs say what they are called; two with the same name at once get different ones, so that two
//! windows of Claude Code are never taken for one.

use std::collections::HashMap;
use std::time::{Duration, Instant};

use teseract_core::order::{Held, Ordered, Rank};
use teseract_core::{AiName, Error, Uuid};
use teseract_timeline::unique_name;

/// One `teseract mcp`, or one session of an older MCP client over HTTP.
pub(crate) type Session = Uuid;

/// The names in use.
pub(crate) struct Names {
    inner: Ordered<Inner>,
}

impl Default for Names {
    fn default() -> Self {
        Self { inner: Ordered::new(Rank::Names, Inner::default()) }
    }
}

#[derive(Default)]
struct Inner {
    /// The names of each session, by what the program calls itself. Usually one. The connection says when they end.
    connected: HashMap<Session, HashMap<String, AiName>>,
    /// Sessions over HTTP, whose end nobody tells, and when they were last heard of.
    quiet: HashMap<Session, (AiName, Instant)>,
    /// Programs that talk over HTTP without a session, as MCP has it since 2026. All with one name count as one.
    loose: HashMap<String, (AiName, Instant)>,
}

impl Inner {
    fn has(&self, name: &AiName) -> bool {
        self.connected.values().flat_map(HashMap::values).any(|other| other == name)
            || self.quiet.values().chain(self.loose.values()).any(|(other, _)| other == name)
    }
}

impl Names {
    fn inner(&self) -> Held<'_, Inner> {
        self.inner.lock()
    }

    /// A `teseract mcp` is there.
    pub(crate) fn connect(&self, session: Session) {
        self.inner().connected.insert(session, HashMap::new());
    }

    /// The name of a program behind a `teseract mcp`. `before` is the one it had with an earlier core, `holds` says
    /// whether a scene is in the hands of somebody with this name.
    pub(crate) fn of_connection(
        &self,
        session: Session,
        program: &str,
        before: Option<&AiName>,
        holds: impl Fn(&AiName) -> bool,
    ) -> Result<AiName, Error> {
        let mut inner = self.inner();
        if let Some(known) = inner.connected.get(&session).and_then(|names| names.get(program)) {
            return Ok(known.clone());
        }
        let taken = |name: &AiName| inner.has(name) || holds(name);
        let name = match before {
            Some(before) if !taken(before) => before.clone(),
            _ => unique_name(program, taken)?,
        };
        inner.connected.entry(session).or_default().insert(program.to_owned(), name.clone());
        Ok(name)
    }

    /// The connection ended. Gives the names it had.
    pub(crate) fn disconnect(&self, session: Session) -> Vec<AiName> {
        self.inner().connected.remove(&session).map(|names| names.into_values().collect()).unwrap_or_default()
    }

    /// How many `teseract mcp` are there.
    pub(crate) fn connections(&self) -> usize {
        self.inner().connected.len()
    }

    /// An older MCP client begins a session over HTTP.
    pub(crate) fn begin_quiet(
        &self,
        program: &str,
        holds: impl Fn(&AiName) -> bool,
    ) -> Result<(Session, AiName), Error> {
        let mut inner = self.inner();
        let name = unique_name(program, |name| inner.has(name) || holds(name))?;
        let session = Session::new_v4();
        inner.quiet.insert(session, (name.clone(), Instant::now()));
        Ok((session, name))
    }

    /// The name of such a session, which counts as heard of. `None` if it ended.
    pub(crate) fn of_quiet(&self, session: Session) -> Option<AiName> {
        let mut inner = self.inner();
        let (name, last) = inner.quiet.get_mut(&session)?;
        *last = Instant::now();
        Some(name.clone())
    }

    /// The client says that it is done. Gives its name.
    pub(crate) fn end_quiet(&self, session: Session) -> Option<AiName> {
        self.inner().quiet.remove(&session).map(|(name, _)| name)
    }

    /// The name of a program over HTTP without a session. Nothing but what the program is called says who asks, so all its
    /// windows are one. But it never gets the name of somebody who has a scene: after a new start of the core nobody can
    /// tell whether it was this program that took it.
    pub(crate) fn of_loose(&self, program: &str, holds: impl Fn(&AiName) -> bool) -> Result<AiName, Error> {
        let mut inner = self.inner();
        if let Some((name, last)) = inner.loose.get_mut(program) {
            *last = Instant::now();
            return Ok(name.clone());
        }
        let name = unique_name(program, |name| inner.has(name) || holds(name))?;
        inner.loose.insert(program.to_owned(), (name.clone(), Instant::now()));
        Ok(name)
    }

    /// Forgets programs over HTTP that were not heard of for this long.
    pub(crate) fn tidy(&self, idle: Duration) {
        let mut inner = self.inner();
        inner.quiet.retain(|_, (_, last)| last.elapsed() < idle);
        inner.loose.retain(|_, (_, last)| last.elapsed() < idle);
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn everybody_has_a_name_of_their_own() {
        let names = Names::default();
        let nobody = |_: &AiName| false;
        let (one, two) = (Session::new_v4(), Session::new_v4());
        names.connect(one);
        names.connect(two);
        let ask = |session| names.of_connection(session, "claude-code", None, nobody).unwrap().to_string();
        assert_eq!(ask(one), "claude-code");
        assert_eq!(ask(two), "claude-code-2");
        assert_eq!(ask(one), "claude-code", "it stays the same");
        // Over HTTP.
        assert_eq!(names.of_loose("claude-code", nobody).unwrap().to_string(), "claude-code-3");
        assert_eq!(names.of_loose("claude-code", nobody).unwrap().to_string(), "claude-code-3");
        let (session, name) = names.begin_quiet("claude-code", nobody).unwrap();
        assert_eq!(name.to_string(), "claude-code-4");
        assert_eq!(names.of_quiet(session), Some(name.clone()));
        assert_eq!(names.end_quiet(session), Some(name));
        assert_eq!(names.of_quiet(session), None);
        // The first leaves, the next one gets its name.
        assert_eq!(names.disconnect(one), ["claude-code".parse().unwrap()]);
        assert_eq!(names.connections(), 1);
        let three = Session::new_v4();
        assert_eq!(ask(three), "claude-code");
    }

    #[test]
    fn a_name_that_has_a_scene_is_taken_and_an_old_name_comes_back() {
        let names = Names::default();
        let holds = |name: &AiName| name.as_str() == "codex";
        let (one, two) = (Session::new_v4(), Session::new_v4());
        assert_eq!(names.of_connection(one, "codex", None, holds).unwrap().as_str(), "codex-2");
        let before: AiName = "codex-7".parse().unwrap();
        assert_eq!(names.of_connection(two, "codex", Some(&before), holds).unwrap(), before);
        let three = Session::new_v4();
        assert_eq!(names.of_connection(three, "codex", Some(&before), holds).unwrap().as_str(), "codex-3");
        // Over HTTP without a session nobody can say who had it before.
        assert_eq!(names.of_loose("codex", holds).unwrap().as_str(), "codex-4");
        names.of_loose("x", holds).unwrap();
        names.tidy(Duration::ZERO);
        assert!(names.inner().loose.is_empty());
    }

    #[test]
    fn a_program_without_a_usable_name() {
        let names = Names::default();
        assert_eq!(names.of_loose("  ", |_| false).unwrap().as_str(), "mcp");
    }
}
