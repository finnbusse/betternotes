//! A disk for tests that remembers every step and can show what a power cut leaves after each.
//!
//! What it takes for granted is only what a file system promises: the content of a file that was
//! synced is there, and so are the names in a directory that was synced (files and folders in it:
//! new ones, renames, deletions, two names that changed places). Of everything since, any part may
//! be missing: written bytes absent, cut off or zero, names as before; not even the order is relied
//! on. What lies in a folder whose own name is missing is gone with it.

use std::collections::BTreeMap;
use std::ffi::OsString;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use crate::disk::{parent_dir, Appender, Disk};
use crate::page::lock;
use crate::storage::PREVIOUS_SUFFIX;
use crate::testutil::Rng;

/// One step on the disk. Files are numbered in the order they were created.
#[derive(Clone, Debug)]
enum Step {
    MakeDir { path: PathBuf },
    Create { path: PathBuf, file: usize },
    Write { file: usize, at: usize, bytes: Vec<u8> },
    Truncate { file: usize, len: usize },
    SyncFile { file: usize },
    Rename { from: PathBuf, to: PathBuf },
    Exchange { a: PathBuf, b: PathBuf },
    Remove { path: PathBuf },
    SyncNames { dir: PathBuf },
}

/// Shared, because every crash that is looked at has a copy of the disk.
#[derive(Clone, Default)]
struct FileState {
    now: Arc<Vec<u8>>,
    synced: Arc<Vec<u8>>,
}

/// What a name stands for.
#[derive(Clone, Copy, PartialEq)]
enum Entry {
    Folder,
    File(usize),
}

type Names = BTreeMap<PathBuf, Entry>;
/// Names that change together, `None` when one goes.
type Change = Vec<(PathBuf, Option<Entry>)>;

#[derive(Clone, Default)]
struct Contents {
    files: Vec<FileState>,
    names: Names,
    synced_names: Names,
    /// Changes of names that are not synced, oldest first.
    pending: Vec<Change>,
}

impl Contents {
    fn apply(&mut self, step: &Step) {
        match step {
            Step::MakeDir { path } => self.rename_all(vec![(path.clone(), Some(Entry::Folder))]),
            Step::Create { path, file } => {
                assert_eq!(*file, self.files.len());
                self.files.push(FileState::default());
                self.rename_all(vec![(path.clone(), Some(Entry::File(*file)))]);
            }
            Step::Write { file, at, bytes } => {
                let now = Arc::make_mut(&mut self.files[*file].now);
                now.resize(now.len().max(at + bytes.len()), 0);
                now[*at..at + bytes.len()].copy_from_slice(bytes);
            }
            Step::Truncate { file, len } => Arc::make_mut(&mut self.files[*file].now).truncate(*len),
            Step::SyncFile { file } => {
                let file = &mut self.files[*file];
                file.synced = file.now.clone();
            }
            Step::Rename { from, to } => {
                let file = self.names[from];
                self.rename_all(vec![(from.clone(), None), (to.clone(), Some(file))]);
            }
            Step::Exchange { a, b } => {
                let (first, second) = (self.names[a], self.names[b]);
                self.rename_all(vec![(a.clone(), Some(second)), (b.clone(), Some(first))]);
            }
            Step::Remove { path } => self.rename_all(vec![(path.clone(), None)]),
            Step::SyncNames { dir } => {
                let mut open = std::mem::take(&mut self.pending);
                open.retain(|change| {
                    let here = change.iter().all(|(path, _)| parent_dir(path) == *dir);
                    if here {
                        put(&mut self.synced_names, change);
                    }
                    !here
                });
                self.pending = open;
            }
        }
    }

    fn rename_all(&mut self, change: Change) {
        put(&mut self.names, &change);
        self.pending.push(change);
    }
}

fn put(names: &mut Names, change: &Change) {
    for (path, entry) in change {
        match entry {
            Some(entry) => names.insert(path.clone(), *entry),
            None => names.remove(path),
        };
    }
}

/// How the bytes of a file that were not synced come out of a power cut.
#[derive(Clone, Copy, Debug)]
pub(crate) enum Torn {
    /// The first so many of them are there.
    After(usize),
    /// All of them have their place, but only the first so many are not zero.
    ZeroAfter(usize),
    /// All of them have their place, but the first so many are zero.
    ZeroBefore(usize),
}

/// Bytes and forced writes, see [`SimDisk::work`].
#[derive(Clone, Copy, Debug, Default)]
pub(crate) struct Work {
    pub page_bytes: usize,
    pub page_syncs: usize,
    pub log_bytes: usize,
    pub log_writes: usize,
    pub log_syncs: usize,
    pub name_syncs: usize,
}

/// What becomes of an exchange of two files.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub(crate) enum Exchange {
    #[default]
    Works,
    /// The platform does not know it.
    Missing,
    /// Reports an error and does nothing.
    Fails,
    /// Is done and reports an error all the same.
    Lies,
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
    exchange: Exchange,
    /// So many files do not get the name of a previous generation.
    refused: usize,
}

impl Inner {
    fn file(&self, path: &Path) -> io::Result<usize> {
        match self.now.names.get(path) {
            Some(Entry::File(file)) => Ok(*file),
            Some(Entry::Folder) => Err(io::Error::other("a folder")),
            None => Err(io::ErrorKind::NotFound.into()),
        }
    }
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

    /// How exchanging two files turns out from now on, and how many files are refused the name of a
    /// previous generation.
    pub fn trouble(&self, exchange: Exchange, refused: usize) {
        let mut inner = lock(&self.inner);
        (inner.exchange, inner.refused) = (exchange, refused);
    }

    /// The names of all files.
    pub fn names(&self) -> Vec<String> {
        let inner = lock(&self.inner);
        let files = inner.now.names.iter().filter(|(_, entry)| **entry != Entry::Folder).map(|(path, _)| path);
        files.filter_map(|p| p.file_name()).map(|n| n.to_string_lossy().into_owned()).collect()
    }

    /// What was written and forced since the beginning.
    pub fn work(&self) -> Work {
        let inner = lock(&self.inner);
        let mut work = Work::default();
        // The files there were at the beginning come first.
        let mut logs = vec![false; inner.initial.files.len()];
        for (path, entry) in &inner.initial.names {
            if let Entry::File(file) = entry {
                logs[*file] = path.to_string_lossy().contains(".log");
            }
        }
        for step in &inner.steps {
            match step {
                Step::Create { path, .. } => logs.push(path.to_string_lossy().contains(".log")),
                Step::Write { file, bytes, .. } if logs[*file] => {
                    work.log_bytes += bytes.len();
                    work.log_writes += 1;
                }
                Step::Write { bytes, .. } => work.page_bytes += bytes.len(),
                Step::SyncFile { file } if logs[*file] => work.log_syncs += 1,
                Step::SyncFile { .. } => work.page_syncs += 1,
                Step::SyncNames { .. } => work.name_syncs += 1,
                _ => {}
            }
        }
        work
    }

    pub fn put(&self, path: &Path, bytes: &[u8]) {
        self.make_dirs(&parent_dir(path)).expect("room on the disk");
        self.create(path, bytes).expect("room on the disk");
        self.sync_dir(&parent_dir(path));
    }

    fn step(&self, step: Step) -> io::Result<()> {
        let mut inner = lock(&self.inner);
        let frees = matches!(step, Step::Remove { .. } | Step::Truncate { .. } | Step::Rename { .. } | Step::Exchange { .. } | Step::SyncNames { .. });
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

    /// What the next process finds when this one dies after `steps` steps and the system lives on.
    /// What was not synced is there, and a power cut can still take it away.
    pub fn after_kill(&self, steps: usize) -> SimDisk {
        SimDisk::with(self.contents_at(steps))
    }

    /// The same when the last of the `steps` steps wrote only so many of its bytes.
    pub fn after_kill_within(&self, steps: usize) -> impl Fn(usize) -> SimDisk {
        let before = self.contents_at(steps - 1);
        let last = lock(&self.inner).steps[steps - 1].clone();
        move |written| {
            let Step::Write { file, at, bytes } = &last else { panic!("{last:?} writes nothing") };
            let mut contents = before.clone();
            contents.apply(&Step::Write { file: *file, at: *at, bytes: bytes[..written].to_vec() });
            SimDisk::with(contents)
        }
    }

    /// How many files were created after the first `steps` steps.
    pub fn files_created_since(&self, steps: usize) -> usize {
        lock(&self.inner).steps[steps..].iter().filter(|step| matches!(step, Step::Create { .. })).count()
    }

    /// How many bytes the last of the `steps` steps wrote.
    pub fn written_by(&self, steps: usize) -> usize {
        match steps.checked_sub(1).map(|last| lock(&self.inner).steps[last].clone()) {
            Some(Step::Write { bytes, .. }) => bytes.len(),
            _ => 0,
        }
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
        SimDisk::left(names, contents.files.iter().map(|file| what_is_left(file, rng)))
    }

    /// Everything a power cut after `steps` steps may leave of the names, while the content of every
    /// file arrived: each choice of the changes that were not synced.
    pub fn after_power_cuts(&self, steps: usize) -> Vec<SimDisk> {
        let contents = self.contents_at(steps);
        let choices = 1usize << contents.pending.len();
        let choose = |choice: usize| {
            let mut names = contents.synced_names.clone();
            let arrived = contents.pending.iter().enumerate().filter(|(i, _)| choice >> i & 1 == 1);
            arrived.for_each(|(_, change)| put(&mut names, change));
            SimDisk::left(names, contents.files.iter().map(|file| file.now.clone()))
        };
        (0..choices).map(choose).collect()
    }

    /// How many bytes of the file `path` were written but not synced after `steps` steps.
    pub fn unsynced(&self, steps: usize, path: &Path) -> usize {
        let contents = self.contents_at(steps);
        let Some(Entry::File(file)) = contents.synced_names.get(path) else { return 0 };
        contents.files[*file].now.len() - contents.files[*file].synced.len()
    }

    /// What a power cut after `steps` steps leaves when nothing arrived but what was synced, and as
    /// much of the rest of the file `path` as asked for.
    pub fn after_power_cut_within(&self, steps: usize, path: &Path) -> impl Fn(Torn) -> SimDisk {
        let contents = self.contents_at(steps);
        let Some(Entry::File(here)) = contents.synced_names.get(path).copied() else { panic!("{path:?} is not on the disk") };
        move |torn| {
            let file = &contents.files[here];
            let from = file.synced.len();
            assert_eq!(file.now[..from], file.synced[..], "only appended to");
            let mut bytes = file.now.to_vec();
            match torn {
                Torn::After(n) => bytes.truncate(from + n),
                Torn::ZeroAfter(n) => bytes[from + n..].fill(0),
                Torn::ZeroBefore(n) => bytes[from..from + n].fill(0),
            }
            let mut files: Vec<Arc<Vec<u8>>> = contents.files.iter().map(|file| file.synced.clone()).collect();
            files[here] = Arc::new(bytes);
            SimDisk::left(contents.synced_names.clone(), files.into_iter())
        }
    }

    fn left(mut names: Names, files: impl Iterator<Item = Arc<Vec<u8>>>) -> SimDisk {
        // In the order of the paths a folder comes before what is in it.
        for path in names.keys().cloned().collect::<Vec<PathBuf>>() {
            let dir = parent_dir(&path);
            if dir != Path::new("/") && names.get(&dir) != Some(&Entry::Folder) {
                names.remove(&path);
            }
        }
        let files = files.map(|bytes| FileState { synced: bytes.clone(), now: bytes }).collect();
        SimDisk::with(Contents { files, synced_names: names.clone(), names, pending: Vec::new() })
    }

    fn with(contents: Contents) -> SimDisk {
        let inner = Inner { initial: contents.clone(), now: contents, ..Inner::default() };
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
fn what_is_left(file: &FileState, rng: &mut Rng) -> Arc<Vec<u8>> {
    if Arc::ptr_eq(&file.synced, &file.now) || file.synced == file.now {
        return file.now.clone();
    }
    let same = file.synced.iter().zip(file.now.iter()).take_while(|(a, b)| a == b).count();
    let cut = same + (rng.unit() * (file.now.len() - same) as f32) as usize;
    match (rng.unit() * 4.0) as u32 {
        0 => file.synced.clone(),
        1 => file.now.clone(),
        2 => Arc::new(file.now[..cut].to_vec()),
        _ => {
            let mut bytes = file.now.to_vec();
            bytes[cut..].fill(0);
            Arc::new(bytes)
        }
    }
}

impl Disk for SimDisk {
    fn read(&self, path: &Path) -> io::Result<Vec<u8>> {
        let inner = lock(&self.inner);
        let file = inner.file(path)?;
        Ok(inner.now.files[file].now.to_vec())
    }

    fn create(&self, path: &Path, bytes: &[u8]) -> io::Result<()> {
        // Taken out for the call: what it does may create files as well.
        let interrupt = lock(&self.interrupt).take();
        if let Some(mut call) = interrupt {
            call(path);
            lock(&self.interrupt).get_or_insert(call);
        }
        assert!(self.exists(&parent_dir(path)), "no folder for {path:?}");
        let file = lock(&self.inner).now.files.len();
        self.step(Step::Create { path: path.to_owned(), file })?;
        self.step(Step::Write { file, at: 0, bytes: bytes.to_vec() })?;
        self.step(Step::SyncFile { file })
    }

    fn append_to(&self, path: &Path, len: u64) -> io::Result<Arc<dyn Appender>> {
        let inner = lock(&self.inner);
        let file = inner.file(path)?;
        assert_eq!(inner.now.files[file].now.len() as u64, len);
        Ok(Arc::new(SimFile { disk: self.clone(), file }))
    }

    fn rename(&self, from: &Path, to: &Path) -> io::Result<()> {
        if !self.exists(from) {
            return Err(io::ErrorKind::NotFound.into());
        }
        if to.to_string_lossy().ends_with(PREVIOUS_SUFFIX) {
            let mut inner = lock(&self.inner);
            if inner.refused > 0 {
                inner.refused -= 1;
                return Err(io::Error::from_raw_os_error(5));
            }
        }
        self.step(Step::Rename { from: from.to_owned(), to: to.to_owned() })
    }

    fn exchange(&self, a: &Path, b: &Path) -> io::Result<()> {
        if !self.exists(a) || !self.exists(b) {
            return Err(io::ErrorKind::NotFound.into());
        }
        let turns_out = lock(&self.inner).exchange;
        if matches!(turns_out, Exchange::Works | Exchange::Lies) {
            self.step(Step::Exchange { a: a.to_owned(), b: b.to_owned() })?;
        }
        match turns_out {
            Exchange::Works => Ok(()),
            Exchange::Missing => Err(io::ErrorKind::Unsupported.into()),
            Exchange::Fails | Exchange::Lies => Err(io::Error::from_raw_os_error(5)),
        }
    }

    fn remove(&self, path: &Path) -> io::Result<()> {
        if !self.exists(path) {
            return Err(io::ErrorKind::NotFound.into());
        }
        self.step(Step::Remove { path: path.to_owned() })
    }

    fn exists(&self, path: &Path) -> bool {
        path == Path::new("/") || lock(&self.inner).now.names.contains_key(path)
    }

    fn list(&self, dir: &Path) -> Vec<OsString> {
        let inner = lock(&self.inner);
        inner.now.names.keys().filter(|p| p.parent() == Some(dir)).filter_map(|p| p.file_name()).map(|n| n.to_owned()).collect()
    }

    fn make_dir(&self, dir: &Path) -> io::Result<()> {
        self.step(Step::MakeDir { path: dir.to_owned() })
    }

    fn sync_dir(&self, dir: &Path) {
        let _ = self.step(Step::SyncNames { dir: dir.to_owned() });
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

    fn is_at(&self, path: &Path) -> bool {
        lock(&self.disk.inner).file(path).is_ok_and(|file| file == self.file)
    }
}
