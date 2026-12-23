//! A disk for tests that remembers every step and can show what a power cut leaves after each.
//!
//! What it takes for granted is only what a file system promises: the content of a file that was
//! synced is there, and so are the names (new files, renames, deletions) of a directory that was
//! synced. Of everything since, any part may be missing: written bytes absent, cut off or zero,
//! names as before; not even the order is relied on.

use std::collections::BTreeMap;
use std::ffi::OsString;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use crate::disk::{Appender, Disk};
use crate::page::lock;
use crate::testutil::Rng;

/// One step on the disk. Files are numbered in the order they were created.
#[derive(Clone, Debug)]
enum Step {
    Create { path: PathBuf, file: usize },
    Write { file: usize, at: usize, bytes: Vec<u8> },
    Truncate { file: usize, len: usize },
    SyncFile { file: usize },
    Rename { from: PathBuf, to: PathBuf },
    Remove { path: PathBuf },
    SyncNames,
}

#[derive(Clone, Default)]
struct FileState {
    now: Vec<u8>,
    synced: Vec<u8>,
}

#[derive(Clone, Default)]
struct Contents {
    files: Vec<FileState>,
    names: BTreeMap<PathBuf, usize>,
    synced_names: BTreeMap<PathBuf, usize>,
    /// Changes of names since the last sync: `(path, file)`, `None` when the path went.
    pending: Vec<Vec<(PathBuf, Option<usize>)>>,
}

impl Contents {
    fn apply(&mut self, step: &Step) {
        match step {
            Step::Create { path, file } => {
                assert_eq!(*file, self.files.len());
                self.files.push(FileState::default());
                self.rename_all(vec![(path.clone(), Some(*file))]);
            }
            Step::Write { file, at, bytes } => {
                let now = &mut self.files[*file].now;
                now.resize(now.len().max(at + bytes.len()), 0);
                now[*at..at + bytes.len()].copy_from_slice(bytes);
            }
            Step::Truncate { file, len } => self.files[*file].now.truncate(*len),
            Step::SyncFile { file } => {
                let file = &mut self.files[*file];
                file.synced = file.now.clone();
            }
            Step::Rename { from, to } => {
                let file = self.names[from];
                self.rename_all(vec![(from.clone(), None), (to.clone(), Some(file))]);
            }
            Step::Remove { path } => self.rename_all(vec![(path.clone(), None)]),
            Step::SyncNames => {
                self.synced_names = self.names.clone();
                self.pending.clear();
            }
        }
    }

    fn rename_all(&mut self, change: Vec<(PathBuf, Option<usize>)>) {
        put(&mut self.names, &change);
        self.pending.push(change);
    }
}

fn put(names: &mut BTreeMap<PathBuf, usize>, change: &[(PathBuf, Option<usize>)]) {
    for (path, file) in change {
        match file {
            Some(file) => names.insert(path.clone(), *file),
            None => names.remove(path),
        };
    }
}

/// Runs before a step on the disk; what it may do is up to the test.
type Interrupt = Box<dyn FnMut(&Path) + Send>;

#[derive(Default)]
struct Inner {
    initial: Contents,
    steps: Vec<Step>,
    now: Contents,
    /// Steps that still work; afterwards everything that writes fails (storage full).
    room: Option<usize>,
}

/// See the module documentation. Clones share the disk.
#[derive(Clone, Default)]
pub(crate) struct SimDisk {
    inner: Arc<Mutex<Inner>>,
    interrupt: Arc<Mutex<Option<Interrupt>>>,
}

impl SimDisk {
    pub fn shared(&self) -> Arc<dyn Disk> {
        Arc::new(self.clone())
    }

    /// Steps so far.
    pub fn steps(&self) -> usize {
        lock(&self.inner).steps.len()
    }

    /// Calls `interrupt` with the path before each file that is created.
    pub fn interrupt_with(&self, interrupt: Option<Interrupt>) {
        *lock(&self.interrupt) = interrupt;
    }

    /// The disk is full after `steps` more steps (`None`: there is room again).
    pub fn fail_after(&self, steps: Option<usize>) {
        lock(&self.inner).room = steps;
    }

    pub fn names(&self) -> Vec<String> {
        lock(&self.inner).now.names.keys().filter_map(|p| p.file_name()).map(|n| n.to_string_lossy().into_owned()).collect()
    }

    pub fn put(&self, path: &Path, bytes: &[u8]) {
        self.create(path, bytes).expect("room on the disk");
        self.sync_dir(path);
    }

    fn step(&self, step: Step) -> io::Result<()> {
        let mut inner = lock(&self.inner);
        let frees = matches!(step, Step::Remove { .. } | Step::Truncate { .. } | Step::Rename { .. } | Step::SyncNames);
        if let (Some(room), false) = (inner.room.as_mut(), frees) {
            if *room == 0 {
                return Err(io::Error::from_raw_os_error(28));
            }
            *room -= 1;
        }
        inner.now.apply(&step);
        inner.steps.push(step);
        Ok(())
    }

    /// What is on the disk when the process dies after `steps` steps and the system lives on.
    pub fn after_kill(&self, steps: usize) -> SimDisk {
        let mut contents = self.contents_at(steps);
        for file in &mut contents.files {
            file.synced = file.now.clone();
        }
        SimDisk::with(contents.files, contents.names)
    }

    /// What may be on the disk when the power fails after `steps` steps.
    pub fn after_power_cut(&self, steps: usize, rng: &mut Rng) -> SimDisk {
        let contents = self.contents_at(steps);
        let mut names = contents.synced_names;
        // Either the changes up to some moment, or any of them.
        let in_order = rng.unit() < 0.5;
        let until = (rng.unit() * (contents.pending.len() + 1) as f32) as usize;
        for (i, change) in contents.pending.iter().enumerate() {
            if if in_order { i < until } else { rng.unit() < 0.5 } {
                put(&mut names, change);
            }
        }
        let files = contents.files.iter().map(|file| FileState { now: what_is_left(file, rng), synced: Vec::new() }).collect();
        SimDisk::with(files, names)
    }

    fn with(files: Vec<FileState>, names: BTreeMap<PathBuf, usize>) -> SimDisk {
        let files = files.into_iter().map(|file| FileState { synced: file.now.clone(), now: file.now }).collect();
        let contents = Contents { files, synced_names: names.clone(), names, pending: Vec::new() };
        let inner = Inner { initial: contents.clone(), steps: Vec::new(), now: contents, room: None };
        SimDisk { inner: Arc::new(Mutex::new(inner)), interrupt: Arc::default() }
    }

    fn contents_at(&self, steps: usize) -> Contents {
        let inner = lock(&self.inner);
        let mut contents = inner.initial.clone();
        inner.steps[..steps].iter().for_each(|step| contents.apply(step));
        contents
    }
}

/// The bytes of a file after a power cut.
fn what_is_left(file: &FileState, rng: &mut Rng) -> Vec<u8> {
    let same = file.synced.iter().zip(&file.now).take_while(|(a, b)| a == b).count();
    if same == file.now.len() && same == file.synced.len() {
        return file.now.clone();
    }
    let cut = same + (rng.unit() * (file.now.len() - same) as f32) as usize;
    match (rng.unit() * 4.0) as u32 {
        0 => file.synced.clone(),
        1 => file.now.clone(),
        2 => file.now[..cut].to_vec(),
        _ => {
            let mut bytes = file.now.clone();
            bytes[cut..].fill(0);
            bytes
        }
    }
}

impl Disk for SimDisk {
    fn read(&self, path: &Path) -> io::Result<Vec<u8>> {
        let inner = lock(&self.inner);
        let file = inner.now.names.get(path).ok_or(io::ErrorKind::NotFound)?;
        Ok(inner.now.files[*file].now.clone())
    }

    fn create(&self, path: &Path, bytes: &[u8]) -> io::Result<()> {
        // Taken out for the call: what it does may create files as well.
        let interrupt = lock(&self.interrupt).take();
        if let Some(mut call) = interrupt {
            call(path);
            lock(&self.interrupt).get_or_insert(call);
        }
        let file = lock(&self.inner).now.files.len();
        self.step(Step::Create { path: path.to_owned(), file })?;
        self.step(Step::Write { file, at: 0, bytes: bytes.to_vec() })?;
        self.step(Step::SyncFile { file })
    }

    fn append_to(&self, path: &Path, len: u64) -> io::Result<Arc<dyn Appender>> {
        let inner = lock(&self.inner);
        let file = *inner.now.names.get(path).ok_or(io::ErrorKind::NotFound)?;
        assert_eq!(inner.now.files[file].now.len() as u64, len);
        Ok(Arc::new(SimFile { disk: self.clone(), file }))
    }

    fn rename(&self, from: &Path, to: &Path) -> io::Result<()> {
        if !self.exists(from) {
            return Err(io::ErrorKind::NotFound.into());
        }
        self.step(Step::Rename { from: from.to_owned(), to: to.to_owned() })
    }

    fn remove(&self, path: &Path) -> io::Result<()> {
        if !self.exists(path) {
            return Err(io::ErrorKind::NotFound.into());
        }
        self.step(Step::Remove { path: path.to_owned() })
    }

    fn exists(&self, path: &Path) -> bool {
        lock(&self.inner).now.names.contains_key(path)
    }

    fn list(&self, dir: &Path) -> Vec<OsString> {
        let inner = lock(&self.inner);
        inner.now.names.keys().filter(|p| p.parent() == Some(dir)).filter_map(|p| p.file_name()).map(|n| n.to_owned()).collect()
    }

    fn make_dirs(&self, _dir: &Path) -> io::Result<()> {
        Ok(())
    }

    fn sync_dir(&self, _dir: &Path) {
        let _ = self.step(Step::SyncNames);
    }
}

struct SimFile {
    disk: SimDisk,
    file: usize,
}

impl Appender for SimFile {
    fn write_at(&self, at: u64, bytes: &[u8]) -> io::Result<()> {
        let written = self.disk.step(Step::Write { file: self.file, at: at as usize, bytes: bytes.to_vec() });
        if written.is_err() {
            // A full disk takes a part of it.
            let mut inner = lock(&self.disk.inner);
            let step = Step::Write { file: self.file, at: at as usize, bytes: bytes[..bytes.len() / 3].to_vec() };
            inner.now.apply(&step);
            inner.steps.push(step);
        }
        written
    }

    fn truncate(&self, len: u64) -> io::Result<()> {
        self.disk.step(Step::Truncate { file: self.file, len: len as usize })
    }

    fn sync(&self) -> io::Result<()> {
        self.disk.step(Step::SyncFile { file: self.file })
    }
}
