//! The few file operations page files and page logs are written with.
//!
//! Everything [`crate::storage`] and [`crate::journal`] do to the disk goes through [`Disk`], so
//! that tests can put a simulated disk under them which records every step and rebuilds what a
//! power cut may leave after each of them (`sim_disk.rs`).

use std::ffi::OsString;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::Arc;

/// Where page files live. All paths are files or directories of one page directory.
pub(crate) trait Disk: Send + Sync {
    /// The whole file; [`io::ErrorKind::NotFound`] when there is none.
    fn read(&self, path: &Path) -> io::Result<Vec<u8>>;

    /// Writes a new file and forces its content to the disk. The name is only certain after
    /// [`Disk::sync_dir`].
    fn create(&self, path: &Path, bytes: &[u8]) -> io::Result<()>;

    /// Opens an existing file of `len` bytes to write behind them.
    fn append_to(&self, path: &Path, len: u64) -> io::Result<Arc<dyn Appender>>;

    /// Renames `from` over `to`.
    fn rename(&self, from: &Path, to: &Path) -> io::Result<()>;

    fn remove(&self, path: &Path) -> io::Result<()>;

    fn exists(&self, path: &Path) -> bool;

    /// Names of everything in `dir`; empty when it cannot be read.
    fn list(&self, dir: &Path) -> Vec<OsString>;

    /// Creates `dir` with everything above it.
    fn make_dirs(&self, dir: &Path) -> io::Result<()>;

    /// Forces the names in `dir` (new files, renames, deletions) to the disk, where the platform
    /// allows it.
    fn sync_dir(&self, dir: &Path);
}

/// A file that only grows.
pub(crate) trait Appender: Send + Sync {
    /// Writes `bytes` at `at`, the end of what counts. On failure part of them may be there.
    fn write_at(&self, at: u64, bytes: &[u8]) -> io::Result<()>;

    /// Cuts the file off at `len` (takes a failed [`Appender::write_at`] back).
    fn truncate(&self, len: u64) -> io::Result<()>;

    /// Forces everything written so far to the disk.
    fn sync(&self) -> io::Result<()>;
}

/// The file system of the device.
pub(crate) struct RealDisk;

impl RealDisk {
    pub(crate) fn shared() -> Arc<dyn Disk> {
        Arc::new(RealDisk)
    }
}

impl Disk for RealDisk {
    fn read(&self, path: &Path) -> io::Result<Vec<u8>> {
        let mut bytes = Vec::new();
        File::open(path)?.read_to_end(&mut bytes)?;
        Ok(bytes)
    }

    fn create(&self, path: &Path, bytes: &[u8]) -> io::Result<()> {
        let mut file = File::create(path)?;
        file.write_all(bytes)?;
        file.sync_all()
    }

    fn append_to(&self, path: &Path, len: u64) -> io::Result<Arc<dyn Appender>> {
        let file = OpenOptions::new().read(true).write(true).open(path)?;
        if file.metadata()?.len() != len {
            return Err(io::Error::other("the file changed its length"));
        }
        Ok(Arc::new(file))
    }

    fn rename(&self, from: &Path, to: &Path) -> io::Result<()> {
        fs::rename(from, to)
    }

    fn remove(&self, path: &Path) -> io::Result<()> {
        fs::remove_file(path)
    }

    fn exists(&self, path: &Path) -> bool {
        path.symlink_metadata().is_ok()
    }

    fn list(&self, dir: &Path) -> Vec<OsString> {
        fs::read_dir(dir).map(|entries| entries.flatten().map(|entry| entry.file_name()).collect()).unwrap_or_default()
    }

    fn make_dirs(&self, dir: &Path) -> io::Result<()> {
        fs::create_dir_all(dir)
    }

    fn sync_dir(&self, dir: &Path) {
        if let Ok(dir) = File::open(dir) {
            let _ = dir.sync_all();
        }
    }
}

impl Appender for File {
    fn write_at(&self, at: u64, bytes: &[u8]) -> io::Result<()> {
        let mut file = self;
        file.seek(SeekFrom::Start(at))?;
        file.write_all(bytes)
    }

    fn truncate(&self, len: u64) -> io::Result<()> {
        self.set_len(len)
    }

    fn sync(&self) -> io::Result<()> {
        self.sync_data()
    }
}

/// The directory of `path`.
pub(crate) fn parent_dir(path: &Path) -> PathBuf {
    path.parent().filter(|p| !p.as_os_str().is_empty()).map(Path::to_owned).unwrap_or_else(|| PathBuf::from("."))
}
