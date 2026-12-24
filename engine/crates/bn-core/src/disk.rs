//! The few file operations page files and page logs are written with.
//!
//! Everything [`crate::storage`] and [`crate::journal`] do to the disk goes through [`Disk`], so
//! that tests can put a simulated disk under them which records every step and rebuilds what a
//! power cut may leave after each of them (`sim_disk.rs`).

use std::ffi::{c_char, c_int, c_uint, c_void, CString, OsString};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::{FileExt, MetadataExt};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, OnceLock};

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

    /// Lets two files change places in one step: at every moment both names are there, and each
    /// stands for one of the two files. [`io::ErrorKind::Unsupported`] when the platform cannot.
    fn exchange(&self, a: &Path, b: &Path) -> io::Result<()>;

    fn remove(&self, path: &Path) -> io::Result<()>;

    fn exists(&self, path: &Path) -> bool;

    /// Names of everything in `dir`; empty when it cannot be read.
    fn list(&self, dir: &Path) -> Vec<OsString>;

    /// Creates the folder `dir` in one that is there.
    fn make_dir(&self, dir: &Path) -> io::Result<()>;

    /// Creates `dir` with everything above it that is missing. The name of each new folder is on
    /// the disk before anything is put into it: a file is lost with a folder that a power cut took
    /// back.
    fn make_dirs(&self, dir: &Path) -> io::Result<()> {
        if self.exists(dir) {
            return Ok(());
        }
        let parent = parent_dir(dir);
        self.make_dirs(&parent)?;
        match self.make_dir(dir) {
            // Somebody else was faster.
            Err(e) if e.kind() != io::ErrorKind::AlreadyExists => return Err(e),
            _ => self.sync_dir(&parent),
        }
        Ok(())
    }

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

    /// True while `path` is a name of this file. Whoever deleted or replaced it takes along what is
    /// written to it from then on.
    fn is_at(&self, path: &Path) -> bool;
}

/// `RENAME_EXCHANGE` of the C library, which has a different type on each platform.
const EXCHANGE: c_uint = 2;

type RenameAt2 = unsafe extern "C" fn(c_int, *const c_char, c_int, *const c_char, c_uint) -> c_int;

/// `renameat2` of the C library, looked up once: Android has it from version 11 on. The system call
/// behind it is never made without it; an older Android ends an app that tries.
fn renameat2() -> Option<RenameAt2> {
    static FOUND: OnceLock<Option<RenameAt2>> = OnceLock::new();
    *FOUND.get_or_init(|| {
        // SAFETY: the name ends with a zero byte; looking a symbol up has no other effect.
        let symbol = unsafe { libc::dlsym(libc::RTLD_DEFAULT, c"renameat2".as_ptr()) };
        // SAFETY: a symbol of that name in the C library is this function.
        (!symbol.is_null()).then(|| unsafe { std::mem::transmute::<*mut c_void, RenameAt2>(symbol) })
    })
}

/// What the page files and their logs have cost the storage since the process started. Three
/// additions beside system calls that take a thousand times as long, so nobody has to switch it on.
struct Written {
    bytes: AtomicU64,
    syncs: AtomicU64,
    renames: AtomicU64,
}

static WRITTEN: Written = Written { bytes: AtomicU64::new(0), syncs: AtomicU64::new(0), renames: AtomicU64::new(0) };

fn count(what: &AtomicU64, n: usize) {
    what.fetch_add(n as u64, Ordering::Relaxed);
}

/// Bytes written, forced writes, and names changed since the process started.
pub fn disk_counters() -> [u64; 3] {
    [&WRITTEN.bytes, &WRITTEN.syncs, &WRITTEN.renames].map(|what| what.load(Ordering::Relaxed))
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
        count(&WRITTEN.bytes, bytes.len());
        count(&WRITTEN.syncs, 1);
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
        count(&WRITTEN.renames, 1);
        fs::rename(from, to)
    }

    fn exchange(&self, a: &Path, b: &Path) -> io::Result<()> {
        let Some(renameat2) = renameat2() else {
            return Err(io::ErrorKind::Unsupported.into());
        };
        let name = |path: &Path| CString::new(path.as_os_str().as_bytes());
        let (a, b) = (name(a)?, name(b)?);
        count(&WRITTEN.renames, 1);
        // SAFETY: the function has this signature wherever it exists, and both names are strings
        // that end with a zero byte and outlive the call.
        let result = unsafe { renameat2(libc::AT_FDCWD, a.as_ptr(), libc::AT_FDCWD, b.as_ptr(), EXCHANGE) };
        if result == 0 {
            Ok(())
        } else {
            Err(io::Error::last_os_error())
        }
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

    fn make_dir(&self, dir: &Path) -> io::Result<()> {
        fs::create_dir(dir)
    }

    fn sync_dir(&self, dir: &Path) {
        if let Ok(dir) = File::open(dir) {
            count(&WRITTEN.syncs, 1);
            let _ = dir.sync_all();
        }
    }
}

impl Appender for File {
    fn write_at(&self, at: u64, bytes: &[u8]) -> io::Result<()> {
        count(&WRITTEN.bytes, bytes.len());
        self.write_all_at(bytes, at)
    }

    fn truncate(&self, len: u64) -> io::Result<()> {
        self.set_len(len)
    }

    fn sync(&self) -> io::Result<()> {
        count(&WRITTEN.syncs, 1);
        self.sync_data()
    }

    fn is_at(&self, path: &Path) -> bool {
        match (self.metadata(), fs::metadata(path)) {
            (Ok(file), Ok(there)) => (file.dev(), file.ino()) == (there.dev(), there.ino()),
            _ => false,
        }
    }
}

/// The directory of `path`.
pub(crate) fn parent_dir(path: &Path) -> PathBuf {
    path.parent().filter(|p| !p.as_os_str().is_empty()).map(Path::to_owned).unwrap_or_else(|| PathBuf::from("."))
}
