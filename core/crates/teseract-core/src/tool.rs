use std::collections::BTreeMap;

use serde_json::{Map, Value, json};

use crate::names::named_enum;
use crate::{EDITOR_TOOLS, Error, Language, TOOLS, Words};

named_enum! {
    /// What a tool may do. Used for connections from outside in a later version.
    pub enum ToolLevel {
        /// Only reads.
        View = "view",
        /// Changes something.
        Full = "full",
    }
}

named_enum! {
    /// A way to reach a tool.
    pub enum Surface {
        /// AI programs.
        Mcp = "mcp",
        /// The command line.
        Cli = "cli",
        /// Local HTTP.
        Api = "api",
        /// The editor in the game.
        Editor = "editor",
    }
}

named_enum! {
    /// The groups of the tool table, in its order.
    #[allow(missing_docs)]
    pub enum ToolGroup {
        Status = "status",
        /// Controls of the recording in progress.
        Recording = "recording",
        /// Saved recordings.
        Recordings = "recordings",
        Summary = "summary",
        Scenes = "scenes",
        Turn = "turn",
        Tracks = "tracks",
        Keyframes = "keyframes",
        Undo = "undo",
        Camera = "camera",
        Preview = "preview",
        Export = "export",
        CameraExport = "camera_export",
        Trash = "trash",
        Settings = "settings",
    }
}

/// One tool: its fixed contract, without the code that does the work. See [`Handlers`].
#[derive(Debug, Clone, Copy)]
pub struct ToolSpec {
    /// The fixed name, the same everywhere.
    pub name: &'static str,
    /// Where it stands in the table.
    pub group: ToolGroup,
    /// Reads or changes.
    pub level: ToolLevel,
    /// Where it is offered. Refuse it everywhere else.
    pub surfaces: &'static [Surface],
    /// Whether the caller must have the turn of the scene in `scene_id`.
    pub needs_turn: bool,
    /// Whether it takes away or replaces something that `undo` does not bring back.
    pub destructive: bool,
    /// Whether it can reach beyond the files and games of Teseract, such as to the internet or to another program.
    pub open_world: bool,
    /// Whether the command asks the person at the terminal first, and the core wants to see their yes.
    pub asks_first: bool,
    /// What it does.
    pub description: Words,
    /// What it takes.
    pub args: &'static [Arg],
}

/// One argument of a tool.
#[derive(Debug, Clone, Copy)]
pub struct Arg {
    /// The fixed name.
    pub name: &'static str,
    /// Whether it must be given.
    pub required: bool,
    /// What it holds.
    pub kind: ArgType,
    /// What it means.
    pub description: Words,
}

/// What an argument holds.
#[derive(Debug, Clone, Copy)]
pub enum ArgType {
    /// A UUID.
    Id,
    /// Any text.
    Text,
    /// A whole number, at least this big.
    Integer(i64),
    /// A number, at least this big.
    Number(f64),
    /// True or false.
    Flag,
    /// One of these words.
    OneOf(&'static [&'static str]),
    /// One or more of these.
    List(&'static ArgType),
    /// This, or `null` to clear it.
    OrNull(&'static ArgType),
    /// Anything with a JSON Schema of its own.
    Json(fn(Language) -> Value),
}

impl ArgType {
    /// The JSON Schema of this type.
    pub fn schema(&self, lang: Language) -> Value {
        match self {
            Self::Id => json!({"type": "string", "format": "uuid"}),
            Self::Text => json!({"type": "string"}),
            Self::Integer(least) => json!({"type": "integer", "minimum": least}),
            Self::Number(least) => json!({"type": "number", "minimum": least}),
            Self::Flag => json!({"type": "boolean"}),
            Self::OneOf(names) => json!({"type": "string", "enum": names}),
            Self::List(item) => json!({"type": "array", "items": item.schema(lang), "minItems": 1}),
            Self::OrNull(kind) => json!({"anyOf": [kind.schema(lang), {"type": "null"}]}),
            Self::Json(schema) => schema(lang),
        }
    }
}

impl ToolSpec {
    /// The JSON Schema of the arguments, with descriptions in one language.
    pub fn input_schema(&self, lang: Language) -> Value {
        object_schema(self.args, lang)
    }
}

/// The schema of an object with exactly these fields.
pub(crate) fn object_schema(args: &[Arg], lang: Language) -> Value {
    let mut properties = Map::new();
    for arg in args {
        let mut schema = arg.kind.schema(lang);
        if let Value::Object(fields) = &mut schema {
            fields.insert("description".to_owned(), arg.description.get(lang).into());
        }
        properties.insert(arg.name.to_owned(), schema);
    }
    let required: Vec<_> = args.iter().filter(|arg| arg.required).map(|arg| arg.name).collect();
    json!({
        "type": "object",
        "properties": properties,
        "required": required,
        "additionalProperties": false
    })
}

/// Finds a tool by name.
pub fn tool(name: &str) -> Option<&'static ToolSpec> {
    TOOLS.iter().find(|tool| tool.name == name)
}

/// Finds a tool by name for somebody at the editor, which has a few more: [`EDITOR_TOOLS`].
pub fn editor_tool(name: &str) -> Option<&'static ToolSpec> {
    tool(name).or_else(|| EDITOR_TOOLS.iter().find(|tool| tool.name == name))
}

/// The code behind the tools, attached by name. `H` is whatever the program uses as a handler.
#[derive(Debug, Clone)]
pub struct Handlers<H> {
    by_name: BTreeMap<&'static str, H>,
}

impl<H> Default for Handlers<H> {
    fn default() -> Self {
        Self::new()
    }
}

impl<H> Handlers<H> {
    /// No handlers yet.
    pub const fn new() -> Self {
        Self { by_name: BTreeMap::new() }
    }

    /// Attaches a handler. Fails if there is no such tool, or if it already has a handler.
    pub fn register(&mut self, name: &str, handler: H) -> Result<(), Error> {
        let tool = editor_tool(name).ok_or_else(|| Error::internal(format!("no tool is called {name}")))?;
        if self.by_name.contains_key(tool.name) {
            return Err(Error::internal(format!("{name} already has a handler")));
        }
        self.by_name.insert(tool.name, handler);
        Ok(())
    }

    /// The handler of a tool.
    pub fn get(&self, name: &str) -> Option<&H> {
        self.by_name.get(name)
    }

    /// Tools without a handler. The program tests that this is empty.
    pub fn missing(&self) -> Vec<&'static str> {
        TOOLS
            .iter()
            .chain(EDITOR_TOOLS)
            .map(|tool| tool.name)
            .filter(|name| !self.by_name.contains_key(name))
            .collect()
    }
}
