//! Error type of the engine.

use std::fmt;
use std::path::PathBuf;

/// Everything that can go wrong inside the engine.
#[derive(Debug)]
pub enum EngineError {
    /// A handle that was never issued or has already been released.
    InvalidHandle {
        /// What the handle was supposed to refer to (`"page"`, `"stroke"`, `"erase"`).
        kind: &'static str,
        /// The offending handle value.
        handle: u64,
    },
    /// A caller-side programming error: short array, unknown enum value, non-finite number.
    InvalidArgument(String),
    /// Reading or writing a page file failed.
    Io {
        /// File the operation was about.
        path: PathBuf,
        /// Underlying I/O error.
        source: std::io::Error,
    },
    /// The page file is damaged or truncated.
    Corrupt(String),
    /// The page file was written by a newer engine.
    UnsupportedVersion(u16),
    /// The page is read-only because its file could not be read (damaged, or from a newer
    /// engine); nothing may be drawn on it.
    ReadOnly,
}

/// Result alias used throughout the engine.
pub type Result<T> = std::result::Result<T, EngineError>;

impl EngineError {
    /// Shorthand for [`EngineError::InvalidArgument`].
    pub fn arg(message: impl Into<String>) -> Self {
        EngineError::InvalidArgument(message.into())
    }

    /// Shorthand for [`EngineError::Corrupt`].
    pub fn corrupt(message: impl Into<String>) -> Self {
        EngineError::Corrupt(message.into())
    }
}

impl fmt::Display for EngineError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            EngineError::InvalidHandle { kind, handle } => write!(f, "invalid {kind} handle {handle}"),
            EngineError::InvalidArgument(message) => write!(f, "invalid argument: {message}"),
            EngineError::Io { path, source } => write!(f, "I/O error on {}: {source}", path.display()),
            EngineError::Corrupt(message) => write!(f, "corrupt page file: {message}"),
            EngineError::UnsupportedVersion(version) => write!(f, "unsupported page file version {version}"),
            EngineError::ReadOnly => write!(f, "the page is read-only: its file could not be read"),
        }
    }
}

impl std::error::Error for EngineError {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            EngineError::Io { source, .. } => Some(source),
            _ => None,
        }
    }
}
