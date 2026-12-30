//! `endpoint.json`: where the running core listens. For programs, and for the command line and `teseract mcp`.

use serde::{Deserialize, Serialize};
use teseract_core::Timestamp;

use crate::VERSION;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct Endpoint {
    /// `POST <api>/<tool>`
    pub api: String,
    /// The MCP endpoint, for programs that take an address.
    pub mcp: String,
    pub port: u16,
    pub version: String,
    /// The process.
    pub pid: u32,
    pub started_at: Timestamp,
}

impl Endpoint {
    pub(crate) fn new(port: u16, started_at: Timestamp) -> Self {
        let address = format!("http://127.0.0.1:{port}");
        Self {
            api: format!("{address}/v1/tools"),
            mcp: format!("{address}/mcp"),
            port,
            version: VERSION.to_owned(),
            pid: std::process::id(),
            started_at,
        }
    }
}
