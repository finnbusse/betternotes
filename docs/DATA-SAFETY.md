# Data safety

What BetterNotes guarantees about the user's notes, what enforces each guarantee and which test
proves it. Written for version 1.2; keep it true when you change anything that writes to disk.

The rule behind everything here: **a note that was saved once is never lost, damaged or replaced
by something emptier**, whatever happens (crash, update, full storage, damaged file, a new
feature). Where that cannot be guaranteed, this document says so in section 12.

How it fits together, from the pen outwards:

1. Ink is in the **page log** some milliseconds after the pen is lifted, in the **page file** some
   seconds later, and the file before that one stays as the **previous generation** (sections 2, 3, 14).
2. The **database** knows which page belongs where. When it is lost, the library is **rebuilt** from
   copies of it, from what every notebook says about itself, or from the page files alone (section 15).
3. What the user deletes goes to the **trash**, what he changes leaves **earlier states**, and a restore
   keeps the **library before** it (sections 6, 16, 17).
4. **Copies outside the app** outlive the app and the tablet: `Documents/BetterNotes` without any
   set-up, a folder or a server when the user chooses one (sections 13, 17).
5. The parts know of each other, so that none undoes what another one keeps (section 18).

Tests named below live in
`engine/crates/bn-core/src/storage_tests.rs` (Rust),
`app/src/test/java/de/finnbusse/betternotes/core/data/DataSafetyTest.kt`,
`…/core/data/db/DatabaseSafetyTest.kt`, `…/core/engine/PageStoreTest.kt` and
`…/UpgradeTest.kt`; those about backups in `…/feature/settings/`, those of sections 15 and 18 in
`…/core/data/safety/`, those of section 16 in `…/core/data/` and `…/feature/editor/`; section 14
names its own.

## 1. Where the notes are

`files/`, `databases/`, `no_backup/` and `cache/` are folders of the app that nobody else can read.

| What | Where | Written by | Stays | Lost = |
| --- | --- | --- | --- | --- |
| **The notes** | | | | |
| Page content (ink, text, image placement) | `files/docs/<doc>/pages/<page>.bnp` | engine (`storage.rs`) through `PageStore` | until the page is deleted | the page |
| Page log: what is not in the page file yet (section 14) | `…/<page>.bnp.log` | engine (`journal.rs`) through `PageLogs` | until the page is closed; 256 KB or four times the page | the last seconds of writing |
| Library: folders, documents, page list, tags, tabs, recordings, search index | `databases/betternotes.db` (Room, WAL) | repositories | | what does not fit into the descriptions; it is rebuilt (section 15) |
| Images and imported PDF files | `files/docs/<doc>/assets/` | canvas, PDF importer | with the notebook | the image / PDF background |
| Recordings | `files/docs/<doc>/audio/<id>.aac` (`.m4a` up to 1.1) | audio | until deleted | the recording |
| Stickers | `files/stickers/` | chrome | until deleted | the sticker |
| Own papers | `files/stickers/papers/` | `PaperCollection` | until taken out of the collection | the paper for new pages; notebooks have their own copy |
| Deleted pages and recordings (section 16) | `files/trash/<doc>/<id>/` | `TrashStore` | 30 days, no limit by size | what was deleted in the last 30 days |
| Settings and tool state | `files/datastore/settings.preferences_pb` | `SettingsRepository` | | a few choices |
| **Safety nets inside the app** | | | | losing one costs nothing by itself |
| Previous generation of a page | `…/<page>.bnp.prev` | engine, on every save | one per page | |
| Damaged page files and logs that were set aside | `…/<page>.bnp.damaged-<unix ms>`, `…/<page>.bnp.log.damaged-<unix ms>` | engine | until the page is deleted (kept for a repair) | |
| A save in progress | `…/<page>.bnp.tmp-<pid>-<n>` | engine | until the next save of the page | |
| Earlier states of pages (section 16) | `files/earlier/<doc>/<page>/` | `EarlierStates` | 30 days; 50 states and 30 MB a page, 300 MB and a tenth of the free storage in all | |
| What a document is: title, folder path, tags, trash, page list, recordings (section 15) | `files/docs/<doc>/notebook.json` | `LibraryDescriber` | with the notebook; about 130 bytes a page | |
| Folders and tags | `files/library.json` | `LibraryDescriber` | one file | |
| A notebook that is being copied, or deleted for good (section 4) | `files/docs/.copy-<doc>/`, `files/docs/.going-<doc>/` | `DocumentFiles` | until that is done, at the latest until the next start | |
| Lines that go to another page while room is made (section 14) | `files/docs/.arriving.json` | `ArrivalNotes` | until both pages are saved, or a start has settled it | lines may be there twice if the app ended just then |
| What the user deleted for good | `files/docs/.deleted.json` | `DeletionNotes` | until every copy knows it (section 15) | deleted things may come back |
| What was chosen in the welcome and is not made yet | `no_backup/welcome` | `WelcomeFinish` | until all of it is there; every start tries again | the first notebooks and the signature |
| Copies of the database | `no_backup/db-safety/daily-…`, `update-…`, `v<n>-…` | `DatabaseCopies`, `DatabaseSafety` | 3 daily, 2 of updates, 2 of each of 2 older layouts | |
| Damaged databases | `no_backup/db-safety/damaged-…` | `DatabaseSafety` | the last 2 | |
| What the keeper of the library remembers | `no_backup/db-safety/state.json`, `described.json` | `LibrarySafety`, `LibraryDescriber` | one file each | the day is checked again |
| Storage put aside for a full tablet | `no_backup/db-safety/reserve.bin` | `StorageReserve` | 4 MB, gives way last | |
| How long something has been in the trash | `files/trash/clock.json` | `RetentionClock` | one file | the 30 days begin again |
| Libraries that a restore replaced (section 17) | `files/replaced/<token>/` | `ReplacedLibraries` | 30 days of use; only when 512 MB stay free | the way back |
| A restore in progress (section 4) | `files/restore.journal`, `files/restore-staging/`, `files/*.bak`, `files/*.undone` | `BackupManager` | until the restore is over | |
| **Copies outside the app** | | | | the copy, made again |
| The copy on this tablet (section 17) | shared storage, `Documents/BetterNotes/<date>-<id>/` | `TabletCopy` | two versions of a notebook, for a moment one more under a second name; a tenth of the storage, at most 2 GB, stays free | |
| Backups in a folder the user chose | `BetterNotes-Auto-….zip` | `AutoBackup` | the last 3 | |
| The copy on a server (section 13) | WebDAV folder | `ServerBackup` | two versions of a notebook, others 30 days | |
| What the app knows about these copies | `no_backup/tablet_copy.json`, `server_backup_state.json` | `TabletCopy`, `ServerBackup` | one file each | read from the copy again |
| Which files of the library were read and whole | `no_backup/library_files.json` | `LibraryRecords` | one file; takes over `tablet_copy_files.json` and `server_backup_files.json` of 1.2.1 | every file is read again |
| When every file was read the last time | `no_backup/upkeep.json` | `Upkeep` | one file | every file is read again |
| **Can be made again** | | | | |
| Thumbnails, shared exports | `cache/thumbs/`, `cache/exports/` | | go first when storage runs low | nothing |
| Files another app has just shared | `cache/shared/<share>/` | `IncomingShare` | until they are in a notebook or the sheet is closed; a day at most, pictures that go on a page 30 days | shared again |

## 2. Page files

### Format and integrity

Format version 1, unchanged since 1.0: a 20 byte header (`"BNPG"`, version, reserved, unpacked
length, packed length, CRC-32 of the packed body) followed by an LZ4 block.

- Every bit of a page file is accounted for: magic, version, reserved bytes, both lengths, the
  checksum of the body and the size after unpacking are checked before anything is believed.
  A flipped bit or a cut-off file is detected, never read as a different page.
  *Test:* `every_single_bit_flip_and_every_truncation_is_detected`,
  `a_damaged_length_field_cannot_cause_a_huge_allocation`.
- 1.2 did **not** introduce a new format version. The checksum that makes damage detectable has
  been in the format since 1.0; a new version would have made every page written by 1.2
  unreadable for 1.0 and 1.1 without adding safety. The encoder of 1.2 is byte-identical to the
  one of 1.0/1.1 for the same content. *Test:* `format_versions_are_told_apart`,
  `pages_of_every_released_version_open_healthy_and_are_kept_when_saved`.
- Files written by 1.0 and 1.1 stay readable for ever: the decoder of format 1 is never removed
  or narrowed. `engine/crates/bn-core/testdata/page-1.0.bnp` and `page-1.1.bnp` were written by
  those versions' own engines and must keep opening. *Test:*
  `pages_of_every_released_version_open_healthy_and_are_kept_when_saved`, `UpgradeTest`.
- The encoder never writes a number the decoder refuses. Moving or scaling a selection to where
  there are no numbers (factors of 10^38, no gesture gets there) changes nothing, and should a
  broken number reach a page by any other way, it is stored as an ordinary one, so that it cannot
  cost the rest of the page. *Test:* `a_number_that_is_none_does_not_make_the_page_unreadable`,
  `a_selection_is_never_moved_to_where_there_are_no_numbers`.

### Saving (`storage::save`)

1. The new content is written to a temporary file next to the page file and synced. Storage
   full: the save fails here and nothing else has happened.
2. The current page file is read and verified. Not verifiable: it is renamed to
   `<page>.bnp.damaged-<time>`, and if that fails the save fails. Written by a newer format version:
   the save fails; such a file is never replaced.
3. The temporary file and the page file change places in one step (`renameat2` with
   `RENAME_EXCHANGE`), the replaced file, which has the temporary name now, is renamed to
   `<page>.bnp.prev`, and the directory is synced.

At every instant the page file is either the complete old or the complete new file, and there is a
previous generation. If the save ends between the two renames of step 3 the replaced file still has
the temporary name; `open` finds it there through the page log when the page file is damaged.

The previous generation is the very file that was replaced: it is not written a second time. A hard
link would do the same, but Android forbids those to apps, and moving the page file away first would
leave a moment without one. The C library has `renameat2` from Android 11 on. It is looked up once
(`disk.rs`); the system call is never made without it, because an older Android ends an app that
tries. There, and whenever the exchange reports an error, step 3 is what it was: the current file is
copied to `<page>.bnp.prev` (best effort), the temporary file is renamed over the page file, and the
directory is synced. An error is not taken for a proof that nothing was done; what the temporary
name stands for decides.

The previous generation is the state before the *last save*, so it protects against a damaged file,
not against a mistake the user made minutes ago; that is what undo and backups are for.

*Tests:* `a_save_interrupted_at_any_point_leaves_a_complete_page_file`,
`every_save_keeps_the_file_it_replaces`, `a_save_never_overwrites_a_file_it_cannot_verify`,
`a_failed_save_loses_nothing_and_can_be_repeated`,
`the_replaced_file_becomes_the_previous_generation_without_being_written_again`,
`two_files_change_places_or_nothing_happens`; on the simulated disk of section 14, with an exchange
that works, is missing, fails, or is done and reports an error, and with a previous generation that
cannot get its name: `at_every_cut_of_a_save_the_page_and_a_previous_generation_are_whole` (every
choice of the names a power cut may leave between two operations),
`a_page_file_that_is_damaged_after_a_cut_in_a_save_costs_nothing_the_log_has`.

### Opening (`storage::open`) and what the user sees

| On disk | Page opens as | Disk afterwards |
| --- | --- | --- |
| Intact page file, or none at all (page never written) | normal (`PageHealth.OK`) | unchanged |
| Page file damaged or gone, previous generation intact | previous generation, writable (`RESTORED`) | damaged file renamed to `.damaged-<time>`, page file rewritten from the previous generation |
| Page file damaged or gone, no readable previous generation either, but a page log that has the whole page | what the log has, writable (`RESTORED`) | the damaged file is set aside with the save that follows |
| Page file damaged, no readable previous generation, and no such log | empty and **read-only** (`DAMAGED`) | unchanged |
| Page file written by a newer version, or intact but with content this version does not understand | empty and **read-only** (`NEWER_VERSION`) | unchanged |
| I/O error while reading | opening fails with an error | unchanged |

- An unreadable page is never an empty page that can be written on: the engine itself ignores
  every change to a read-only page and never saves it, whatever the caller does.
  `PageStore.acquire` throws `PageUnreadableException` unless the caller asks for the read-only
  page (`allowReadOnly = true`), so code that does not know about damage (export, thumbnails,
  indexer) treats it as "could not be opened" instead of exporting or indexing an empty page.
- **A log alone can be the page.** The log of a page goes back to the empty page until the page was
  saved for the second time, and one that was started anew begins with all of the page. Only a log
  with a record that describes all of it is used without a page file; one that has nothing but the
  changes to a file nobody can read is left where it is, like the file.
- A damaged file is never deleted and never overwritten. The only way to write on a `DAMAGED`
  page again is the user's explicit decision (`PageStore.resetDamagedPage`); even then the
  files are only renamed to `.damaged-<time>`.
- *Tests:* `a_damaged_page_file_is_set_aside_and_the_previous_generation_takes_over`,
  `a_missing_page_file_is_restored_from_the_previous_generation`,
  `an_unreadable_page_opens_read_only_and_nothing_on_disk_changes`,
  `a_missing_page_file_with_an_unreadable_previous_generation_is_not_an_empty_page`,
  `a_page_saved_only_once_comes_back_from_its_log_when_its_file_is_damaged`,
  `a_page_with_two_unreadable_files_comes_back_from_a_log_that_has_all_of_it`,
  `giving_up_on_a_damaged_page_keeps_its_files`,
  `a_file_of_a_newer_engine_is_read_only_and_never_replaced`;
  `DataSafetyTest.aDamagedPageFileIsReplacedByItsPreviousGenerationAndKept`,
  `…anUnreadablePageIsNeverAnEmptyWritablePageAndItsFileIsNeverOverwritten`,
  `…aPageOfANewerAppVersionIsReadOnlyAndCannotBeStartedOver`.

## 3. Nothing in memory is lost silently

### When pages are written

- `PageStore.SAVE_DEBOUNCE_MS` (1.2 s) after the last change of a page, and at the latest
  `PageStore.SAVE_MAX_WAIT_MS` (5 s) after a change was made, even while the user keeps writing
  without a pause and whatever the log of the page has (section 14). *Tests:*
  `PageStoreTest.changesThatKeepComingDoNotPutTheSaveOffForEver`,
  `PageRhythmTest.noStrokeWaitsMoreThanFiveSecondsForThePageFile`.
- Why not less often, since the log has it: the page file is the second copy of the ink. With 30 s
  between two of them a lesson had 48 saves instead of 214, and one damaged byte in the log cost half
  a minute of writing instead of five seconds, and so did a mistake with the eraser right before the
  process ended, because the log knows what is on the page and not what was on it. *Tests:*
  `PageRhythmTest.aDamagedLogCostsNoMoreThanTheLastFiveSeconds`,
  `…whatWasErasedRightBeforeTheAppWasKilledIsAnEarlierState`.
- At once (`PageStore.flushAll`) when: the app is left (`Upkeep.onAppLeft`, section 18), an activity
  stops (`MainActivity.onStop`, the editor's `ON_STOP`, which also commits a text box that is being
  edited and opens the page for ink that still waits for it), the system reports low memory
  or that the app left the screen (`BetterNotesApp.onTrimMemory` / `onLowMemory`), before a
  document is duplicated, moved to the trash, exported, backed up or restored over.
- When the last user of a page lets go of it (`PageStore.release`).

A notebook that is replaced, closed or changes its place while the pen is on it keeps its controller
until the stroke is finished, with animations and without (`SplitPaper.isWrittenOn`); what was in it
before is saved at once. *Tests:* `SplitPenE2ETest`, `SplitPenWithoutMotionE2ETest`.

Ink written on a page that is still being opened is in the memory only until the page is there. It goes onto it
whoever opens it, also when something pulled there was quicker, and when the app is left or the notebook closed the
page is opened for it. *Tests:* `PenMeanwhileE2ETest.inkThatWaitsForAPageIsWrittenWhenThePullHasOpenedIt`,
`…whoLeavesTheAppHasItOnTheDisk`, `InterruptedInputE2ETest.whatIsWrittenWhileThePageLoadsStaysToo`.

`flushAll()` returns `true` only when everything that was in memory is on disk, including pages
that were released a moment earlier. *Test:*
`PageStoreTest.flushAllWaitsForAPageThatWasReleasedAMomentAgo`.

### What a killed process loses (`kill -9`, crash, battery pulled)

Exactly this, and nothing older (section 14 says how):

- a stroke, erase or move that is still being drawn (it reaches the page at pen-up), and one
  finished in the moment before: the few milliseconds until it is in the page log, for a power
  cut until the sync that follows at once is done (0.2 ms on the build machine; well below 200 ms
  on slow flash);
- the text typed in the last second into a text box or page text that is still open;
- of a running recording the last frame, for a power cut the last second.

And what is not on the page any more: ink that was written *and* erased in the last 5 seconds was in the
undo of the editor only, which ends with the process. The page itself is complete.

*Test:* `SchoolDayTest`: over a whole school day nothing the app waits for or does by itself puts off the
forced write of a stroke; its limit is 200 ms after the pen has left the paper, in the virtual time of
the test (how long the storage itself takes only a device can tell). A process that is killed in the
middle of a lesson, 200 ms after its last stroke, has lost none.

While a page log cannot be written (storage full) it is what it was before there were logs: the
changes of the last 5 seconds plus the time one save takes, and the text since the box was opened.

A save that was running when the process died leaves the previous complete page file (and
perhaps a `.tmp-` file, removed by the next save of that page). After power loss the same
holds as far as the device honours `fsync`: file content and the rename are synced.

### When saving fails (storage full, I/O error)

- The page stays dirty in memory; nothing on disk is touched. What can be spared makes room at once
  (section 18, "When storage runs low").
- Saving is repeated after 2 s, 5 s, 15 s, 30 s, 60 s and then every 60 s for as long as the
  process lives, also after the editor was closed: a page whose save fails is kept open in the
  engine instead of being closed with unsaved ink. Every `flushAll` tries as well.
- The user is told what is true: this ink is **not saved yet**, and BetterNotes has to stay open
  (`IntegrityEvent.SaveFailing`, `PageStore.saveFailed`). The notice comes again every minute until
  the page is saved, leaves room for other messages in between, and "Speicher freigeben" leads to the
  storage settings of the tablet. When the page is safe it says so (`IntegrityEvent.SaveRecovered`).
- Duplicating a page or document whose latest changes are not on disk is refused (returns
  null) instead of producing a copy that silently misses them.
- *Tests:* `DataSafetyTest.aSaveThatFailsKeepsTheInkInMemoryIsReportedAndSucceedsLater`,
  `PageStoreTest.aFailedSaveIsReportedAndTheUnsavedPageIsNotClosed`,
  `PageStoreTest.aFailedSaveOfAnOpenPageIsRetriedUntilItSucceedsWithoutAnotherChange`,
  `WayBackTest.inkThatIsNotSavedIsNotCalledSafe`.

What is still lost: if the process dies while saving keeps failing, the unsaved changes of that
episode die with it. The user was told before, and told what to do.

## 4. Database

- Every change that touches more than one row runs in one Room transaction; SQLite in WAL mode
  survives process death and power loss with either all or nothing of a transaction. After a
  commit it is "all": see "Commits and power loss" below.
- **Schema changes** follow `docs/ARCHITECTURE.md`, "Database schema changes": no destructive
  fallback, a tested migration per released version, a golden library of the release before.
  *Tests:* `DatabaseSafetyTest.thereIsNoDestructiveFallbackInTheSources`,
  `…theSchemaOfEveryDatabaseVersionIsExported`, `UpgradeTest`.
- **Before an older schema is opened** the database files are copied to
  `no_backup/db-safety/v<old>-<date>/`; the last two copies of each of the last two versions are
  kept. If the copy cannot be made, the database is not opened (the app fails to start until
  there is space) rather than migrated without it. Starting again and again never pushes out the
  copy from before a migration: the version is read together with the write-ahead log (right
  after a migration the file itself still names the old one), and an upgrade that fails at every
  start only replaces copies of its own starting version. *Tests:*
  `DatabaseSafetyTest.aDatabaseOfAnOlderSchemaIsCopiedBeforeItIsOpened`,
  `…onlyTheLastTwoCopiesAreKept`, `…aDatabaseOfTheCurrentSchemaOrNoDatabaseNeedsNoCopy`,
  `…startsAfterAMigrationNeverPushTheCopyFromBeforeItOut`,
  `…aMigrationThatFailsAtEveryStartKeepsTheCopiesOfTheUpgradeBefore`.
- **A database of a newer schema** (an older app on newer data) is not opened and not touched:
  opening fails. *Test:* `…aDatabaseOfANewerSchemaIsNotOpenedAndStaysUntouched`.
- **A database SQLite cannot read at all.** Android's reaction is to delete the file and start
  empty. Before that happens the file is copied to `no_backup/db-safety/damaged-<date>/` (moved
  there when there is no storage for a copy), and the library is rebuilt in the database that takes
  its place before anybody sees it (section 15). That also works while the app runs: Room keeps one
  connection for good, and `ReopeningHelper` gives it the new database behind it.
  *Tests:* `…aCorruptDatabaseIsCopiedBeforeTheFrameworkReplacesIt`,
  `LibraryRebuildTest.aDatabaseDamagedWhileTheAppRunsIsRebuiltAtOnce`.
- **A database only the app cannot read.** SQLite notices damage in the structure of its file, not a
  part that was overwritten with something of the right form: rows without a name, a kind of paper
  that does not exist, a database Room does not take for its own, an index that lost a row and
  answers as if the notebook had none. Such a library would fail at every start, or show less than it
  has. So everything the library shows first is read before it is shown, and the rest is looked
  through (`LibraryReading.read`; 7 ms for 6,000 pages on the build machine, with the comparison of
  section 15). What proves broken (`LibraryReading.isBroken`: looked at read-only, and never because
  the storage is full or somebody else is busy with it) is kept in `damaged-<date>` and rebuilt like
  any other damage. A database of a later version is never taken for broken. *Tests:*
  `DamagedDatabaseTest` (among them `noPageOfTheDatabaseIsNeededToFindEveryNotebook`: every single
  page of the file overwritten once).
- **A library that is not whole is not shown.** When the database cannot be read and not be replaced
  now either, or was lost and could not be filled again, the library stays closed (`BLOCKED`, below)
  instead of looking empty. The screen says that the notes are on the tablet and offers to try again;
  every start does that too.

### Commits and power loss

Android opens databases so that the write-ahead log is synced only now and then
(`synchronous = NORMAL`): after a power cut the last transactions can be undone, while files
deleted since are gone. A moved or deleted page would come back as a row without its ink. So:

- **Every commit of the library is on disk when it returns** (`PRAGMA synchronous = FULL` on the
  connection that writes, set in `DatabaseSafety.OpenHelperFactory` through
  `CommitDurability.configure`). Chosen over a WAL checkpoint before each deletion because it
  covers every place, also those nobody thinks of (recordings, imports), and because a checkpoint
  can be blocked by any reader. It costs one `fsync` of the log per transaction: about 0.2 ms on
  the build machine; not measured on a tablet, where flash can take some milliseconds.
  Transactions are few and never on the drawing path; saving one page file syncs more than that.
- **Whoever deletes files whose rows are gone asks first** (`CommitDurability.committedToDisk`):
  moving pages and taking a move back, deleting pages, deleting documents (trash, purge, import
  roll-back) and the end of a restore. If the connection does not sync its commits, a checkpoint
  is tried; if that is blocked, the answer is no and **the files stay** (without rows, counted by
  the library check).
- **A commit that failed may still come back.** When the sync at the end of a transaction fails, the
  app is told that nothing happened, but its pages can be in the write-ahead log, and the next start
  finds them there and believes them. So files that were copied for a move, a duplicate or an import
  go only when that is ruled out (`CommitDurability.failedCommitIsGone`: a later commit took its place
  in the log and is on disk); otherwise they stay, together with the note that says where the pages were
  going, and the next start finds whichever is true. *Tests:*
  `MoveArrivalTest.aCommitThatFailedAndComesBackHasItsPages`, `…theSameWhenNothingElseCanBeWritten`.
- **Files are on disk before the rows that need them:** duplicated, moved and restored pages and
  imported PDFs, and a notebook that comes back from the server as a copy, are synced with their
  folders before the transaction (`DurableFiles`). A new folder is synced into the one above it as
  soon as it is made (`DurableFiles.makeDirectory`): a file is lost with a folder that a power cut
  took back.
- **What has begun runs to its end.** Moving pages, taking a move back and putting the pages of a
  PDF into a notebook do not stop when the screen that asked for them is left: a caller that is
  cancelled during the commit does not hear that it worked, and would delete files that have rows.
  Whoever cleans up after a failure asks the database first whether anything refers to the files.
  *Tests:* `PageTransferTest.aCallerThatGoesAwayDuringTheCommitLosesNothing`,
  `…anUndoRunsToItsEndWhenTheEditorIsLeft`,
  `PdfFeatureTest.anInsertThatIsCancelledDuringItsCommitKeepsThePdfOfItsPages`.
- *Tests:* `CommitDurabilityTest` (every commit is synced, also after a restart; a commit that may
  be lost is not called durable; files stay while their deletion could be undone).

### Database and files together

Rows and files cannot change in one atomic step, so every operation is ordered so that an
interruption leaves something harmless:

| Operation | Order | Interrupted in between |
| --- | --- | --- |
| New page / document | row first; the file appears with the first save | a page without a file is an empty page |
| Save | file first, then `modifiedAt`/thumbnail version of the row | content is safe; the thumbnail refreshes with the next save |
| Delete document for good | a note of it (`.deleted.json`), rows (one transaction), and once that is on disk the folder is renamed to `docs/.going-<doc>`, synced and deleted | before the commit: nothing was deleted, the note is dropped; after it: the next start removes the files. There is never half a notebook that looks like one that was lost |
| Delete from the trash for good | a note of each page, their folders renamed to `.going-…`, synced, then deleted | each of them is whole in the trash or gone; once it was said to be deleted, none comes back |
| Delete page / recording | its description in the trash (synced), then the row, then the files are renamed into the trash once that is on disk | `TrashStore.settle` at the next start: with a row it was not deleted, without one the files follow into the trash |
| Put a page / recording back | the files are renamed into the notebook, then the row, then the description goes once that is on disk | the same the other way round (section 16) |
| Duplicate a page | files first, rows afterwards (one transaction) | files without rows whose content is in the library a second time: removed at the next start |
| Duplicate a notebook | everything into `docs/.copy-<doc>`, synced, renamed to its place, then the rows (one transaction) | before the rename: no notebook, the next start removes it; after it: as for a page |
| Lines to a new page (making room), undo and redo of it | a note of what goes where (`.arriving.json`), the row of the new page, the copies in its file, then the page they leave; the note goes when both files are saved | what is still on its old page has not moved: the next start takes the copies away, and the new page if there is nothing else on it (section 14) |
| What is pulled to another page of the notebook, undo and redo of it | the same without the row: the page was there before, and stays when it is empty again | the same; nothing takes the page away |
| What is pulled into another notebook in the other half | the images first (synced), then the copies on the page there, one undo step of that page; the original is not touched | an image file nobody uses |
| Move pages to another notebook | files copied to the target first; one transaction inserts the target rows and deletes the source rows; source files removed once that is on disk | before the commit: pages stay in the source, copied files are removed; after it: the next start removes the source files once the pages have arrived (section 15), unless they hold ink the move could not carry along |
| Paste of images into another notebook | image files copied to the target first (synced), then the elements are pasted | an image file nobody uses |
| PDF import | PDF copied to a temporary file and read; then the document row, the file renamed into `assets/`, the page rows | a document without pages or an unused PDF file; the importer removes its half-made document when it fails while the app runs |
| A page gets an own paper, or is added on one | the PDF is copied into `assets/` of the notebook and synced, then the page rows; without room for it nothing changes | an unused PDF file in the notebook; a notebook that was just being made is noted as deleted until it has its row, so the next start clears its folder away (`OwnPaperPagesTest`) |
| Scan of a worksheet | the scanner's PDF stays in the cache until its pages are in the notebook, or the user was told that they could not be (`PdfInserts`) | the scan has to be made again; nothing else is touched |
| Files shared by another app | copied to the cache at once; once a place was chosen the PDFs are renamed into `assets/` (synced), then the page rows with their texts (one transaction) | before the choice: the sheet comes back with the copies; before the commit: it fetches the PDFs out of the notebook again (`ShareImport.fetchBack`); after it: it finds its pages by the name of their PDF and adds none. Pictures that go on a page stay in the cache with a note of the page (`PictureNote`) until the page that shows them is on disk |
| Restore of a backup | unpack and validate in `files/restore-staging`, journal, swap folders by rename, replace tables in one transaction, take over the settings, put the previous files aside for 30 days (section 17); each step is on disk before the next | `BackupManager.recoverInterruptedRestore` finishes or rolls back at the next start, before the library opens |

**A copy of a damaged page is not worse than the page.** Whoever copies a page file that cannot be read
takes its previous generation along (`copyPageFile`), from which the engine mends the copy as it mends
the page. *Tests:* `WholeDocumentsTest` (a copy and a deletion of a notebook cut short after every single
change on disk).

A restore that is finished at the next start does everything the restore itself would have done:
it repeats renames a power cut took back, brings the settings of the backup, and tells the server
backup and the copy on this tablet that the library was replaced, so notebooks missing from it are not
taken for deleted ones.
Until the new tables are on disk (or the previous files back in place) the journal and the
previous files stay, and another restore is refused. The journal also stays until the notes of the
server backup and of the copy on this tablet about the restore are on disk. While there is a journal
the library may be between two states: whoever backs it up brings the restore to its end first, waiting for others who are
busy with the library (`BackupManager.recoverInterruptedRestore`, `settleRestore`), and backs up
nothing if that fails. That matters because the system may start the process for a waiting
backup before the user opens the app. *Tests:* `InterruptedRestoreTest` (the app is killed after every
single change on disk that a restore, the way back to the library before it, and their recovery at the
next start make: one of the two libraries is whole and the other one can still be had),
`BackupIntegrityTest.aRestoreFinishedAtTheNextStartTellsTheServerBackup`,
`…theRestoreIsNotOverUntilTheServerBackupKnowsOfIt`,
`…renamesAPowerCutTookBackAreRepeatedAtTheNextStart`,
`…thePreviousFilesStayWhileTheRestoredTablesCouldStillBeLost`,
`BackupManagerTest.recoveryIsNotSkippedBecauseSomebodyElseIsBusyWithTheLibrary`,
`AutoBackupTest.aLibraryInTheMiddleOfARestoreIsNotBackedUp`,
`BackupIntegrityTest.aRestoreFinishedAtTheNextStartBringsItsSettings`.

**While files and database may belong to two libraries, nobody opens a page.** It would show one
library and be saved into the other. `AppContainer.libraryState` is not `READY` from the start of
the process until the recovery is over; `LibraryGate` shows nothing of the library until then, and
shortcuts and the start-up work wait (`awaitLibrary`). Pages that were opened all the same (another
window during the swap) are dropped without being saved. If the previous files cannot be put back,
the library stays closed (`BLOCKED`): the screen says that the notes are safe and offers to try
again, and every start tries again as well. *Tests:* `LibraryGateTest`,
`BackupIntegrityTest.aPageOpenedBeforeTheRollBackNeverOverwritesThePreviousOne`,
`…aRestoreThatFailsDropsPagesOpenedDuringTheSwap`.

**A roll-back deletes last.** The restored files are renamed aside, the previous ones renamed back,
each rename is checked, and only when all are in place the others go. Files in there that are newer
than the swap are the user's (versions before 1.2 let them go on after a roll-back that had failed):
they are put into the library, next to a file of the same name as `.damaged-<unix ms>`. Previous
files that an old version left behind are removed at a start, unless a page of the library is only
there. *Tests:* `BackupIntegrityTest.foldersThatAppearDuringTheRollBackDoNotStandInItsWay`,
`…theLibraryStaysClosedUntilARollBackWorkedAndNothingWrittenSinceIsLost`,
`…leftoversOfAnOldRestoreAreRemovedUnlessSomethingInThemIsMissed`.

### Library check at start-up (`LibraryCheck`, `AppContainer.libraryCheck`)

Once per process, in the background, after restore recovery and after lost pages were looked for
(section 15), and as soon as the app is on the screen: a process the system started for a backup has
nobody to tell. Every page file gets a header and size test. Files changed in the last 14 days (300 at
most) are read and verified completely, unless that was done since they were written, since the tablet
was switched on *and* within the last 18 hours: a power cut hits the last writes, what was read before
it may have come out of the memory, and the storage may lose a page at any time later. Whoever reads a
file for a copy or a backup notes the result for everybody (`LibraryRecords`), so a file is read once a day
and not at every start; one that is known to be damaged is looked at each time.
The same check runs after every file was read in the background (section 18, "Reading every file"), and
tells only what it has not told since the start.
It also looks for PDF files and recordings the database refers to and that are gone, for folders
and page files without rows, and for pages without any file although the search index still holds
what was typed or written on them (`missingPages`). **The check reports and never repairs or deletes**
(`IntegrityReport`, `IntegrityEvent.LibraryCheck`, `IntegrityEvent.StorageLow` below 50 MB).
*Tests:* `DataSafetyTest.theLibraryCheckReportsWhatIsWrongAndChangesNothing`,
`…aWrittenPageWhoseFileIsGoneIsNotPassedOverSilently`, `…aHealthyLibraryPassesTheCheckSilently`,
`LibraryVerifierTest.afterTheTabletWasSwitchedOnWhatWasReadBeforeDoesNotCount`,
`…whatTheFlashHasLostSinceItWasReadIsFoundAtTheFirstStartOfTheNextDay`,
`…whatTheFlashHasLostIsFoundAndToldOnce`, `ProcessStartTest.theLibraryIsCheckedOnceTheAppIsOnTheScreen`,
`UpkeepBudgetTest.startingTheAppReadsEveryPageOnceAndNotTenTimes`.

## 5. Other files

- **Settings.** DataStore writes a new file and renames it. A settings file that cannot be
  parsed is replaced by the defaults instead of failing every read from then on; settings are
  not notes. *Test:* `DatabaseSafetyTest.aSettingsFileThatCannotBeParsedFallsBackToTheDefaults`.
- **Thumbnails** are written to a temporary file and renamed; they are a cache and are rebuilt.
- **Images, stickers, recordings:** section 14.
- **The list of earlier GoodNotes imports** (`ImportLedger`) is on disk before the import goes on.
  A document it calls unfinished is deleted at the next import only when it really is (no pages, or
  no PDF); a complete one is kept and noted as done.
  *Test:* `GoodNotesImportTest.aCompleteNotebookIsNeverDeletedAsUnfinished`.

## 6. Trash

- Moving a document to the trash changes one column (`trashedAt`) and closes its tab. No file
  and no row is deleted; restoring it sets the column back.
- Deleted pages and recordings lie in the same trash, see section 16.
- **Deletion is final in exactly these cases:** the user chooses "delete for ever" on something in
  the trash, the user empties the trash, and the automatic clean-up of the library screen, which
  removes what has been in the trash for more than 30 days (`LibraryLogic.TRASH_RETENTION_DAYS`)
  each time the library opens. A failed PDF import also removes the half-made document it created
  itself. Section 16 lists what one tap can take away and how it comes back.
- **The 30 days are counted by what the device can prove**, not by its date (`RetentionClock`,
  state in `files/trash/clock.json`): while the tablet is on, its uptime counts, whatever the date
  does; across a restart the difference of the dates counts, but one day at most (or the uptime
  since). A date set to next year empties nothing. Of the time before its first look the clock
  knows nothing: after the update to 1.2, after a restore and without the file, everything in the
  trash has its full 30 days again. The error is always on the side of keeping. *Tests:*
  `RetentionClockTest`, `TrashClockTest`, `LibraryViewModelTest.theFirstLookAtTheTrashDeletesNothing`,
  `…aWrongDateEmptiesNothingFromTheTrash`.
- **Who deletes for good is told what is left.** When the copy on this tablet still has all notebooks
  that go (complete, read back; `TabletCopy.holds`), the dialog says that a copy stays for 30 more days,
  and the message afterwards has "Zurückholen", which opens that copy. When it does not, nothing is
  promised. Single pages and recordings are never promised. *Test:*
  `WayBackTest.anEmptiedTrashSaysThatThereIsStillACopy`, `TabletCopyTest.itKnowsWhichNotebooksItStillHas`.
- What was deleted for good is noted before it goes, so that rebuilding the library does not bring
  it back (section 15) and the copies outside the app know that it was no loss (section 18).
- `LibraryRepository.deleteTrashedDocuments(ids, trashedBefore)` is the safe way to delete from
  the trash: inside one transaction it deletes only what is in the trash at that moment and was
  put there at or before `trashedBefore`, and it skips documents with a page open anywhere. A
  document restored a moment earlier is kept; one that is being restored at the same time is
  either kept or was already gone, never restored and then deleted. `emptyTrash()` uses it.
  *Test:* `DataSafetyTest.theTrashKeepsEverythingAndDeletingFromItNeverHitsARestoredOrOpenDocument`.
- A deleted page takes its previous generation and set-aside files with it into the trash.
  *Test:* `DataSafetyTest.aPageTheUserDeletesTakesItsOtherGenerationsWithIt`.
- **Pages are only deleted in the notebook they were chosen in.** `PageRepository.deletePages`
  takes the document and leaves ids of any other document alone, so a selection that outlives a
  change of the notebook (tabs, two notebooks side by side) cannot reach into another one. The
  editor passes the document to `updatePaper` and `setBookmarked` for the same reason.
  *Tests:* `PageOwnershipTest`, `SplitAnswersE2ETest`.

## 7. Failure matrix

| | Process death | Power loss | Storage full / I/O error | Damaged file | App update | Older backup restored |
| --- | --- | --- | --- | --- | --- | --- |
| Page files and logs | old or new complete file, the page log has the rest; loss window of section 3 | same, as far as `fsync` holds | save fails, page stays in memory, retried, user told; what can be spared makes room | restored from the previous generation or from a log that has all of it, otherwise read-only; file kept | format 1 read for ever; `UpgradeTest` | page files of 1.0/1.1 archives open (`UpgradeTest`) |
| Database | transaction all or nothing | same; a commit that returned is on disk | the write fails, the transaction rolls back; copies make room | kept, and the library rebuilt from a copy, the descriptions or the page files, also when only the app cannot read it; closed as long as that does not work; user told | copy before every version and every migration; no destructive fallback | tables replaced in one transaction; archives of a newer schema are refused |
| Assets, recordings, stickers | complete or not there; a recording up to its last frame | same; a recording up to its last second | the feature reports the failure; what was recorded stays | missing ones are found by the library check | untouched (hashes compared in `UpgradeTest`) | replaced with the archive's files |
| Thumbnails | rebuilt | rebuilt | rebuilt later | rebuilt | rebuilt | cleared and rebuilt |
| Settings | old or new file | same | write fails, old file stays | defaults | unknown fields ignored, missing ones default | replaced with the archive's settings |
| Import | section 4 table | same | importer removes its half-made document | unreadable PDF is refused before anything is created | n/a | n/a |
| Backup export | incomplete archive at the destination, refused by a restore; library untouched | same | export reports failure | the rest is written; the result names the notebook | n/a | n/a |
| Restore | finished or rolled back at next start; the library stays closed until then | same | rolled back, old library stays | damaged or cut-off archive refused before anything is swapped | n/a | replaces the whole library with the archive's state; the one before is kept for 30 days (section 17) |
| Database missing or emptied | rebuilt at the next start; an interrupted rebuild starts again | same | tried again at the next start | see above | libraries of 1.0 and 1.1 are described after the first start | descriptions are written anew |
| Trash (notebooks) | one-column change, atomic | same | nothing changes | n/a | untouched | as in the archive |
| Trash (pages, recordings) | finished at the next start; the page is in the notebook or in the trash, never in neither | same | the page is not deleted, the user is told | kept with all its files; its description is there twice and made again when both are gone | 1.0 and 1.1 had none | as in the archive; empty for archives before 1.2 |
| Earlier states | a cut-short copy is never taken for a state | same | none is kept, the save itself goes first; old ones make room | not offered; the page itself is untouched | 1.0 and 1.1 had none | stay on the device |
| Library before a restore | renamed, never copied; finished at the next start | same | not kept when 512 MB would not stay free, said before the restore; never goes for lack of storage | files are kept as they are | 1.0 and 1.1 kept none | the one that is replaced is kept in its turn |
| Copy on this tablet | the copy that was there stays whole, the next run finishes | same | what is there stays; older versions give way, never the only copy; user told | found within a week of use, also an archive the storage does not give back, and made again from the library | n/a | what the copy held stays for 30 days |

## 8. Updates and old versions

- **Updating to 1.2.** Nothing is converted. 1.2 reads the page files, database (schema 1) and
  settings of 1.0 and 1.1 as they are. `UpgradeTest` (release gate) starts the current app on
  the app data those versions wrote and compares every document, page, element count, text,
  tag, folder, trash entry, tab, recording, search result, setting and file with what the old
  version saw; pages are rendered, written on, saved and read back.
- **What 1.2 adds on disk:** `.prev`, `.damaged-<time>`, `.tmp-` and `.log` files next to page files,
  `docs/<doc>/notebook.json`, `docs/.deleted.json`, for moments `docs/.arriving.json`, `docs/.copy-<doc>/` and
  `docs/.going-<doc>/`, `library.json`, `files/trash/`, `files/earlier/`, `files/replaced/`,
  `no_backup/db-safety/`, `no_backup/tablet_copy.json`, `library_files.json` and `upkeep.json` there
  and, in the shared storage, `Documents/BetterNotes/`. Page files themselves are byte-compatible, also
  those in the two folders; of all this only `files/trash/` is in a backup archive. New recordings are
  `.aac` files; 1.0 and 1.1 play whatever file the row names.
- **1.0 or 1.1 on data written by 1.2** (a backup of 1.2 restored into an old version, or an
  old APK installed over kept data): they read 1.2's page files normally and ignore the extra
  files. Verified in their sources: a page file they cannot read (unknown brush, higher format
  version) makes `pageOpen` fail, the editor shows "This page could not be opened" and never
  writes it; they do not open unreadable files as empty pages. They know no previous
  generation: a page 1.2 would restore from `.prev` is "could not be opened" for them. A page
  on which the user chose to start over in 1.2 is an ordinary empty page for them too. Old
  versions delete only `<page>.bnp` when a page is deleted; the extra files stay until the
  document is deleted, and 1.2 knows of no deletion when it returns: **such a page comes back** from
  what lies beside it, and a notebook that was deleted there for good can come back empty when the
  library has to be rebuilt from a copy of the database older than that. Too much, never too little.
  They ignore page logs: what an ended 1.2 left only in a log is not visible
  in them, and once they save the page the log no longer names its file, so a later 1.2 sets it
  aside instead of applying it (section 14). `files/trash/` and `files/earlier/` do not exist for
  them: they never look there, their backups leave both out, and a restore of a 1.2 backup unpacks
  `files/trash/…` into its staging folder, takes `docs` and `stickers` from there and deletes the
  rest. The library is whole, the deleted pages in that backup are only offered by 1.2.
- **Own papers (1.5) in earlier versions.** A page on one is a page with a PDF behind it, which every
  version shows. The collection lies in `files/stickers/papers/`: versions 1.0 to 1.4 restore and
  back up everything below `files/stickers/` and list only the `.png` files directly in it, so they
  carry it along unseen. (A folder of its own beside `stickers` they would unpack and delete.)
- **Backup marker.** Because of the data-safety work **no marker has to be raised**:
  `BackupManager.FORMAT` stays 1 and the database schema stays 1. Raise `BackupManager.FORMAT`
  when another change of a release writes page content that older versions cannot read (a new
  brush code, element kind or payload they would refuse), so that older versions refuse the
  archive as "newer version" instead of restoring a library with pages they cannot open. A
  schema change is caught without a marker: archives carry `dbVersion` and older versions
  refuse a higher one.
- **Old archives in new versions.** `BackupManager.validate` refuses an archive whose
  `dbVersion` is lower than the app's. The first schema change therefore has to teach restore
  to migrate old tables; `UpgradeTest.theBackupOfVersion…RestoresTheSameLibrary` fails until
  it does.

## 9. What survives what

| Event | Notes (page files, database, assets, recordings) | Settings, stickers |
| --- | --- | --- |
| App update | kept | kept |
| Uninstall, "keep app data" ticked (Android 10 or newer offers it because of `android:hasFragileUserData="true"`) | kept; back after reinstalling | kept |
| Uninstall without keeping data, or "clear storage" | gone from the app; the copy in `Documents/BetterNotes` stays and brings them back as they were at the last copy (section 17; Android 8 and 9 only when it was switched on), as does any other in-app backup | back from the cloud backup when it is switched on |
| Move to a new device, Android 12 or newer | transferred (`data_extraction_rules.xml`, device transfer: all files and the database) | transferred |
| Move to a new device, Android 11 or older | **not transferred** (the old rules carry what the cloud backup carries); use the in-app backup | transferred |
| Google cloud backup and restore | **not included** (25 MB quota; a database without its files would restore broken documents) | included |
| Factory reset, lost or broken device | **gone**, the copy on the tablet too, unless an in-app backup lies somewhere else (Settings › Backup, automatic backups into a chosen folder) | back from the cloud backup when it is switched on |

The copies of the database, what the app knows about its copies elsewhere, and thumbnails are in no
backup and no transfer (`no_backup/`, `cache/`).
*Test:* `DatabaseSafetyTest.theSystemAsksBeforeItDeletesTheNotesOnUninstall`.

## 10. Telling the user (`AppContainer.integrity`)

The data layer reports `IntegrityEvent`s; the screens show them with `IntegrityNotices`
(`core/ui/components/IntegrityNotices.kt`): the editor the events of its document and low
storage (a damaged page also gets "Start over" and a quiet sentence drawn on the page, and
drawing on it repeats the notice instead of changing anything), the library everything not
about a single page. `integrity.events` is the
live stream, `integrity.pending` holds what was reported and not yet acknowledged (the start-up
check runs before any screen exists). Every event carries `messageRes`, a ready sentence from
`strings_safety.xml` (English and German):

| Event | Meaning |
| --- | --- |
| `PageRestored(docId, pageId)` | the page shows its previous generation; the damaged file was kept |
| `PageDamaged(docId, pageId)` | the page cannot be read; it opens empty and read-only |
| `PageFromNewerVersion(docId, pageId)` | written by a newer app; read-only until the app is updated |
| `SaveFailing(docId, pageId, storageFull)` | saving fails; the ink is only in memory, saving is retried; said again every minute until it is saved, with a way to free storage (`strings_way_back.xml`) |
| `SaveRecovered(docId, pageId)` | that page is on disk now |
| `StorageLow(freeBytes)` | less than 50 MB free |
| `DatabaseReplaced` | the database was unreadable and the library could not be rebuilt; a copy was kept, the next start tries again |
| `LibraryRebuilt(wholeLibrary, withFound)` | the database had lost (some) notebooks; they are back, `withFound`: some as "Found again" |
| `PagesFound(count)` | page files nobody referred to are pages again |
| `PageChangesKept(docId, pageId)` | a page log held something that is not on the page and could not be put there; it was kept |
| `CopyStopped(noSpace)` | the copy on this tablet has stopped or never gets finished: at once when the tablet is full, otherwise after three days; told once, until it works again (`strings_copy.xml`) |
| `LibraryCheck(report)` | the start-up check found damaged pages or missing files |

## 11. Golden libraries (release gate)

`app/src/test/resources/golden/<version>/` holds a small real library (below 500 KB) written by
that version's own code: `databases/`, `files/` (docs, stickers, datastore; since 1.2.1 also
trash, earlier and `library.json`), the backup archive that version exported (`backup.zip`) and
`expected.json`, what that version saw in its own library. The folders for 1.0 (`ffa6a4e`), 1.1
(`65be446`), 1.2 (`16462ad`), 1.2.1 (`32b1aeb`), 1.2.2 (`309f399`), 1.2.3 (`f3afb57`),
1.3.0 (`8cdd2c1`), 1.4.0 (`13e7b99`), 1.4.1 (`02fb2b0`), 1.4.2 (`8a8878c`), 1.5.0 (`7570eed`),
1.5.1 (`26b20ad`) and 1.6.0 (`0f892bb`) were produced by checking out the release in a temporary worktree and running a throw-away
test there that built the library through that version's repositories, engine, PDF importer and `BackupManager`.

The library of 1.2.1 is one whose app was killed in the middle of writing: a page of it has its last
strokes only in its page log. It also has a page and a recording in the trash, a page with two
earlier states and recordings as `.aac`. `backup.zip` and `expected.json` are from the next start of
1.2.1, which had finished that page. `UpgradeTest` asks the current app for all of it; of the backup
it does not ask the earlier states, which are not in there by design (section 16). The library of
1.2.2 has the same content and, in `no_backup/widgets.json`, what was chosen for four widgets; 1.2.3
wrote the same again. 1.3.0 also has the notebook "Funktionen": two graphs with sliders, one of them pulled
after it was finished. They have to be graphs with sliders again, with the same values. 1.4.0 to 1.4.2 wrote the same again.
1.5.0 also has the notebook "Geometrie" with three figures, one of them with a corner that was pulled, and
a PDF kept as paper, with the notebook "Auf eigenem Papier" on it and as the paper of new notebooks. 1.5.1 wrote the same again, and so did
1.6.0, whose settings also have the point "Debugging".

Before the first change after a release:

1. Check out the release in a temporary worktree (`git worktree add <dir> <tag or commit>`).
2. Copy `docs/golden/GoldenGenTest.kt` (the generator that wrote the existing folders, kept
   outside the source sets so it is never compiled here) to
   `app/src/test/java/de/finnbusse/betternotes/` of that worktree, extend it with content the
   release added, and run `scripts/gw :app:testDebugUnitTest --tests '*GoldenGenTest*'` there.
   It builds the library with that release's own code and writes `app/build/golden/`.
3. Copy `app/build/golden/` to `app/src/test/resources/golden/<version>/` here, add the version
   to `UpgradeTest.TESTED_VERSIONS` and give it its two test methods.
4. Remove the worktree (`git worktree remove --force <dir>`). Never regenerate or edit an
   existing folder: it is the record of what that version really wrote.

`UpgradeTest.everyReleasedVersionHasAGoldenLibrary` fails when the folder of the release
before the version under development is missing (1.3 needs 1.2; that a patch release has one is
only checked once it is in `TESTED_VERSIONS`).

## 12. Known gaps

Plain statements of what is not guaranteed today.

- **Both generations damaged.** If a page file and its previous generation are unreadable, and no
  log has the whole page (section 2), the page is lost for the app; the files are kept. An earlier
  state of the page, the copy on this tablet or a backup helps then.
- **A bit flip in the version field** of a page file makes the file look "newer" instead of
  "damaged"; it is then read-only and not restored from its previous generation
  automatically. Nothing is lost, but the user is told to update.
- **An I/O error while reading** a page file makes opening fail (the editor shows that the page
  could not be opened); it is not treated as damage because it may pass.
- **The previous generation is best effort before Android 11**, where it is a copy: if that fails
  (full storage), the save still goes on and `.prev` stays one generation older. The log goes on
  naming the generation that is there.
- **Set-aside files are never cleaned up.** `.damaged-<time>` files, of pages and of logs, stay until
  their page or document is deleted. They are counted by the library check; there is no screen to
  inspect or remove them.
- **Ink that a move cannot carry along comes later.** If a page's newest changes cannot be
  saved or copied right after a move was committed (`PageRepository.transferPages`), the moved
  page has the state saved just before the move. The changes are not dropped: the page stays in
  memory and its save is retried into its old file, which is kept under the old page id in the
  source notebook's folder; the user is told (`IntegrityEvent.MovedPageKeptBehind`). Only the next
  start of the app makes it a page again, right behind the moved one (section 15), and the user has
  to put the two together. *Tests:*
  `PageTransferTest.inkThatCannotBeSavedAfterTheMoveIsKeptAndReported`,
  `LostAndFoundTest.inkAMoveHadToLeaveBehindComesBackRightAfterThePage`.
- **A database that is damaged before anything describes it.** A library of 1.0 or 1.1 has no
  descriptions until 1.2 has run for some seconds, and of a database that cannot be read no copy is
  made before the first start either. If it is damaged at that very moment, every notebook comes back
  with its pages in the order they were written in, but as "Found again": names, folders, tags and
  the order of the pages are gone.
- **What a rebuilt library may lack.** What was changed in the last moments before the database was
  lost and not described yet (a title, the order of pages, a tag; a notebook made in these seconds
  comes back as "Found again" with its ink): 5 seconds normally, 60 while writing without a pause,
  nothing after the app was left. The search index of handwriting and typed text that no copy holds
  is made again when the pages are indexed. A blank notebook without a description comes back only
  from a copy of the database. A notebook whose only page was moved away or deleted at that moment
  has a blank page. Of a page that was copied in these seconds the copy may be missing, never both.
- **A page that lost its files seconds after it was first written on**, before its notebook was
  described with it (5 seconds, 60 while writing without a pause), still counts as an empty page.
- **When the storage of the app folder itself is gone** (deleted folder, "clear storage", broken
  flash), copies and descriptions are gone with it. They protect against a lost database, not
  against a lost tablet; that is what the copy on this tablet (section 17) and backups are for.
- **On a tablet without a single free byte** the app opens the library for reading when it was
  stopped the usual way; after a clean shutdown of the database SQLite needs about 32 KB, which the
  storage that was put aside provides once. If that was used up as well, the app cannot open the
  library until something is deleted elsewhere. Nothing is lost by that.
- **What the storage loses by itself** out of a page file that was read before is told by the first start
  18 hours after that reading (section 4), not by the very next one. Until then no copy gives up its good
  version for it: whatever goes into an archive is read for it (section 13), and opening the page finds
  the damage at once.
- **What is not finished is not safe yet:** the lists in section 3 and at the end of section 14.
- **What only the database knows.** Open tabs, the search index and where a notebook was last looked at
  are in its copies (one a day), not in the descriptions. After a loss they are as old as the last
  copy; no note depends on them.
- **Deleted for ever is for ever.** "Delete for ever", "empty trash" and the end of the 30 days
  delete the files. Only a backup helps then.
- **What earlier states do not hold.** A state is what a save replaced. What was written and erased
  before a save is put into a file for that, but not a word or less of it (section 16): that is only
  in the undo of the editor. A page that is rewritten for hours has a state every 20 minutes, not every change. With less than
  50 MB free no new state is kept, and the oldest ones go first when storage gets low. Images of a
  state are those in its notebook: after a restore of an older backup a state may show a gap where
  an image was added since.
- **Page text that was removed page by page.** Pages the running text had added go into the trash
  as they are at that moment, without the text; it is in their earlier states, which come back
  with the page. Two steps, not one.
- **A folder is gone when it is deleted.** Its notebooks lie in the trash and come back at the top
  level when their folder does not exist any more; sub-folders have to be made again.
- **A second window that still shows a page** at the moment it is deleted: a line finished there
  in the instant between the last save and the page leaving that window is only kept if the
  deletion is taken back while the window is open.
- **Deleted pages of notebooks that are gone for good** are in the file and folder backups, not in the
  server backup and not in the copy on this tablet: both keep one archive per notebook, which goes 30
  days after the notebook.
- **A restore on a tablet without room.** The library a restore replaces is kept for 30 days
  (section 17), unless less than 512 MB would stay free: then the user is told before he confirms,
  and what was newer than the backup is gone once the restore has finished.
- **The copy on this tablet is on this tablet.** It does not help when the tablet is lost, broken or
  reset, when the storage itself fails, or when somebody deletes `Documents/BetterNotes`. It is as
  old as the last run: normally minutes to an hour, at most a day of use while the app is left now
  and then; what was written since is not in it. Whoever can open files on the tablet can read it.
- **A notebook with recordings is copied as a whole.** A stroke in it writes its archive anew and
  reads it back, hundreds of megabytes after a school year with sound. Pauses keep that rare
  (section 17), so its copy is some hours older than that of other notebooks when the tablet is never
  on the charger. Whoever is always back before such a run is done gets it at night on the charger,
  or is told after three days.
- **A full tablet** gets no complete copy (the user is told, section 17), and a library that takes more
  than half of the storage never does. The notebooks used last are copied first. When storage runs low
  the ways back get shorter: earlier states and older versions go, the oldest first (section 18).
- **A notebook that is lost here without a trace** (its folder and its row, by a fault of the storage or
  of this app) is asked about by the copies elsewhere, and stays in them until the user answers. If he
  confirms that it was deleted although it was not, its 30 days begin.
- **Copies of earlier installations** that belong to nobody stay in `Documents/BetterNotes` until the
  user deletes them with a file manager; Android lets the app delete only files it still owns.
- **The backup archive** (`BackupFiles`: file, folder and server backup, the copy on this tablet)
  leaves out the page logs, earlier states and what the app writes down for itself, as well as `.tmp-` and
  `.part` leftovers and set-aside `.damaged-` files, and carries `.prev` only for a page whose
  file is not readable. A file the storage does not give back stops neither the file export nor the
  automatic folder backup: the previous generation of the page is taken if it is good, otherwise
  an empty page file goes in, which a restore shows as a damaged page and not as an empty one;
  other files are left out. The result dialog and the rows in Settings name the notebooks, and the
  newest automatic backup that lacks nothing is kept beyond the usual three. The server backup and
  the copy on this tablet treat such files the same way (section 13). When a save is failing, the
  file export still writes the last saved state of that page and says so in its result dialog; the
  server backup uploads the last saved state, names the document in its status line and tries again. The
  automatic folder backup writes the last saved state without a notice (the failing save itself
  is reported).
- **Cut-off archives.** A restore, from a file or from the server, accepts an archive only if the
  record at the end of the ZIP is there and counts as many entries as were read; a backup file
  also has to hold as many files as `BackupManifest.files` says (archives before 1.2 do not
  say). It does not notice a backup that was complete but made from a library that already
  lacked something.
- **The search index of old libraries** is compared right after opening; the content indexer
  is not run by `UpgradeTest`.
- **PDF backgrounds** cannot be rendered in unit tests (no platform PDF renderer), so
  `UpgradeTest` proves that the PDF file is unchanged and that pages draw their own content,
  not that the background appears.
- **Backups of a page that lost its files without a trace** (see above): they cannot tell it from
  a page nobody wrote on. The folder backup counts as whole, and the server backup uploads the
  notebook without the page; the archive before stays as the previous version, but only until the
  next upload.
- **Folders and tags of another device** that backed up into the same server folder are not
  merged: this device's are current, the others stay on the server for 30 days. A full restore takes
  the folders of its notebooks from there and their tags from the notebooks' own archives; after the
  30 days the notebooks come back at the top level. Folders without notebooks do not come back.
- **An archive that somebody deleted or damaged on the server** costs that version. The next sync
  of a device that has the notebook uploads it again only when it notices: it does when the archive
  is gone, not when its content was changed there without changing its size. Until that sync has
  written the index, a restore from the server goes by the size it names and may still refuse the new
  archive; the version before takes its place.
- **Silent damage in an unchanged notebook** is noticed by the server backup within a day of
  use, not in the same sync. The server's copy is not affected.

## 13. Server backup

`ServerBackup` keeps every notebook as an archive of its own in a WebDAV folder. `index.json`,
written last, names every archive and is the one thing that decides what survives: the clean-up
deletes only archives an index named (or this device uploaded) that the new index no longer
names, and unfinished uploads of this app. Foreign files are never touched. What a sync makes of
the index it found is a set of pure functions (`ServerMerge`).

- **Update or conflict.** The device remembers per notebook which archive its own copy descends
  from (`SyncState.base`: last written or restored there). Uploading over exactly that archive is
  an update, and the archive before stays as the *previous* version until the next upload. Over
  any other archive it is a conflict: the server's version, the one before it and this device's
  version go to the *kept* versions, and the newer one (`modifiedAt`) is current, the one a full
  restore brings. When this device's version lost and the user writes on, it wins from then on,
  even if the other device's clock is ahead. Only writing does that: a favourite, a tag or another
  folder on an older copy does not make it the current one.
- **Kept versions** stay for 30 days of the server's clock (its `Date` header), whatever is
  uploaded meanwhile; without a server time nothing expires. The restore sheet offers them all.
  The index remembers when it was written by both clocks. When they did not go on alike since then
  (two days of tolerance), one of them is or was wrong, and every retention time starts anew.
- **Damaged pages.** A page that cannot be read and has no intact previous generation does not
  hold its notebook back: it is archived as it is (as an empty file when it cannot be read at
  all, so that it is never mistaken for an empty page), and the archive that still holds the good
  page is kept until the notebook is whole again; only then do its 30 days start. Any other file
  of the library that cannot be read, or whose bytes changed although its size and time did not,
  counts the same, stickers included. A good version that only an interrupted sync brought to the
  server, named by no index yet, is kept as well. The status line names the notebook.
- **Deleted pages and recordings** are part of the archive of their notebook (section 16).
- **Missing notebooks.** A notebook that is gone here is marked deleted only when the server's
  entry is exactly the version this device had, and stays restorable for 30 days. Notebooks the user
  deleted for good (the library noted it, section 15) and those that were in the trash need no
  question. Any other one does, even a single one: it may have been lost. And so do many at once
  whatever was noted: all, more than half of what this device had, or ten. Until the user answers they
  stay as they are, with the folders and tags they were in, and everything else is backed up.
- **A full server.** What does not fit waits, smaller archives are still tried, and the index says
  what is there. First, and once per sync, versions and deleted notebooks whose 30 days are over
  make room; nothing else is ever deleted for that.
- **A lost index.** When `index.json` is missing or unreadable although the folder holds archives
  of this app (or this device wrote an index there), nothing is changed and the user is told. On
  request the index is made again from the archives: each one tells in its first kilobytes which
  notebook it holds; the newest version is current, all others are kept for 30 days. An
  unreadable index file is set aside, not overwritten. Restoring works without an index too.
  Archives nobody names (another device's unfinished sync) are taken into the index as well, and
  the restore list shows them before that.
- **A restore meanwhile** (`SyncState.libraryGeneration`): a sync that was planned from the old
  library writes no index and is tried again, and does not note its uploads as this device's own
  (it would delete them, and they hold what the restore took away). A restore that was cut short
  is finished or taken back before a sync looks at the library (section 4).
- **A library that had to be rebuilt** (section 15) is backed up like any other, and the version from
  before stays for 30 days beside it, of every notebook that was rebuilt and of the folders and tags
  (`onNotebooksRebuilt`). While it could not be rebuilt completely, nothing is synced.
- **Bringing notebooks back.** Every archive is checked for being complete (section 12) before
  anything of it reaches the library, the whole library or a single notebook as a copy. An archive
  that is missing or damaged costs a full restore only that version: the one before it takes its
  place, and the dialog at the end names notebooks that came back older or not at all. When one of
  those is in the library that would be replaced, nothing is replaced: this may be its last copy.
- **When.** After the app was left, when the library changed (`UpkeepRules`, section 18): at once, also
  with a low battery, because a tablet that is about to be switched off or carried out of the network
  has nothing by then that is nowhere else. It waits for the network the user allows and for nothing
  more. On battery there are five minutes between two backups (who looks at something else for a moment).
  While the user looks for a backup to restore none is made, and what is queued stays queued.
  *Tests:* `UpkeepSafetyTest.everyLessonIsOnTheServerTenMinutesAfterIt`,
  `…theServerGetsTheLastLessonWithALowBattery`, `…lookingForABackupTakesNoneOfTheQueuedOnesAway`,
  `…weeksAtRandomLoseNothing`, `UpkeepWorkTest.aDayWithoutANetworkIsMadeUpForInOneGo`.
- **What waits longer, and what does not wait for it.** Each of these holds on battery only; the charger
  and "Back up now" end them all, and so does the user who changes something about the server.
  - *A large notebook* rests after it was sent, a minute for every two megabytes and an hour at most,
    because it is sent as a whole. The backup leaves it behind, brings everything else, and comes
    back by itself when the notebook has rested.
  - *A notebook without room* is not sent again for an hour, nor is anything as large, unless it
    has become smaller. All others go as ever.
  - *A password the server does not take*, and an archive it forbids to write, are tried again after an
    hour: nobody but the user can change that, and some servers lock out whoever goes on asking.
  - *A server that does not answer* is asked again after a minute, two, four and so on. What the network
    says that the tablet is in (nobody knows the name, a page of its own, another certificate) is
    forgotten: the next time the app is left it is tried again, and that may be at home.

  *Tests:* `UpkeepSafetyTest.aSmallNotebookDoesNotWaitForWhatALargeOneCosts`,
  `…aNotebookWithoutRoomOnTheServerKeepsNoOtherFromGoingThere`,
  `…whatTheNetworkOfTheSchoolSaysAboutTheServerIsForgottenAtHome`,
  `UpkeepRulesTest.theLargerANotebookTheLongerItRestsButNeverLongerThanAnHour`,
  `UpkeepBudgetTest.aServerThatIsFullIsAskedOnceAnHour`, `…aHeavyNotebookIsNotSentWithEveryLine`,
  `UpkeepWorkTest.theChargerEndsTheWaitForTheServer`, `…backUpNowWaitsForNothing`,
  `…aServerThatIsDownIsAskedAgainWithoutAnHourBetween`.
- **The same archives as in the copy on this tablet** (section 17). An archive is named after what is in
  it; the server gets the one that is there, and only what is not there is made. On its way it is
  compared with the checksum the copy noted when it read it back: one that is damaged, cut off or cannot
  be read never gets its name on the server, is made anew from the library, and the copy looks at its
  own again. *Tests:* `SharedArchivesTest`.
- **Reading.** `LibraryScan` remembers hash and check of every file by size and time for a day, for the
  server backup, the copy on this tablet and the library check together (`LibraryRecords`).
  An unchanged notebook is not read at all; after one stroke a sync reads the page that changed
  and, for the archive, the files of that notebook. Once a day every file is read and verified
  again, because failing flash changes neither size nor time. Whatever goes into an archive is
  compared with what was seen, so damage in a changed notebook is found at once. Rows of the
  search index do not count as a change: they are made from the pages, usually after the notebook
  was closed, and travel with the next real change. The text of a PDF does count, and the document
  is marked as changed once the import has read it: nothing makes that text again, and a sync may
  have run between the pages and their text.

*Tests:* `ServerMergeTest` (the rules, and random turns of two devices with wrong clocks),
`ServerBackupSafetyTest` and `ServerBackupLossTest` (each point above against a WebDAV server),
`ServerBackupTest` (a sync cut short at any request).

## 14. While the user is still writing

A page file is written a moment after the pen rests, text reached the page when its box was left, a
recording was finished when it was stopped. All of that is a promise about the future, and a tablet
whose battery is empty does not keep it. So everything the user makes is on the disk while it is
being made.

*Tests:* `engine/crates/bn-core/src/journal_tests.rs`, `…/feature_log_tests.rs` (every kind of change
of a page), `…/core/engine/PageLogTest.kt`, `…/feature/editor/canvas/TypedTextSafetyTest.kt`,
`…/canvas/ImageSafetyTest.kt`, `…/feature/audio/RecordingSafetyTest.kt`,
`…/feature/settings/ServerBackupLogTest.kt`.

### The page log (`<page>.bnp.log`)

Every finished stroke, erase, move, colour change, deletion, undo and redo is appended to the log of
its page as the difference to the state before (`PageStore.markChanged` → `PageLogs` →
`NativeEngine.pageLog`). When that call returns, it survives the end of the process; with the sync
that follows, a power cut. The page file is written as before and stays the only thing the app
needs: a page without a log, or with one that is of no use, opens as it always did.

- **Never in the way of the pen.** The log is written on an I/O thread after the pen is lifted,
  nothing happens per input event. There is one sync at a time; whatever is finished during it is
  written at once and shares the next one, so a slow disk gets fewer syncs, not a queue of them.
- **The log names the page file it continues**, by length and checksum. Before the page file is
  replaced, a synced record in the log names the new one as well. So the old file, the new file and
  the previous generation (after damage) all lead to the newest state, and the log is **never applied
  to any other file**: not to one an older version of the app wrote, not to one from a backup.
- **It is enough on its own.** The page file is up to 5 seconds older than the page (section 3), and
  older while it cannot be saved; the log is all there is of that time. That is checked on five kinds of
  pages (a new one, one that was saved once, one with a previous generation, one that opened with the
  log of an ended process, a large one whose log starts again at its limit): after a kill and after a
  power cut at every operation and between every two bytes, everything promised is there
  (`what_the_page_file_does_not_have_comes_back_from_the_log_at_every_byte`: 17,135 kills and
  60,009 power cuts in every run, 161,929 and 575,268 with `BN_TEST_LOG_SEEDS=60`). What remains
  is a flash that loses or damages what it had confirmed: that costs the 5 seconds the page file does
  not have.
- **It notices when it was taken away.** A page that is deleted and brought back while a second window
  has it open goes on with a new log, which has all of the page when its file is gone as well.
  *Test:* `a_log_that_was_taken_away_is_started_again`.
- **A log is deleted or replaced only when the page file has everything**, is synced and so is its
  folder: the names in it may come from a process that was killed before they were on the disk. For
  the same reason the folder is synced before a page gets its first log
  (`a_log_never_names_a_page_file_that_a_power_cut_takes_back`). A log
  that holds something the page does not have and that cannot be applied is renamed to
  `<page>.bnp.log.damaged-<time>` and reported (`IntegrityEvent.PageChangesKept`, "Letzte Änderungen
  aufbewahrt").
- **Reading believes nothing:** checksums over every record, its number and the salt of its log. The
  replay ends at the first record that does not verify; before it nothing is affected.
- **Bounded:** 256 KB, or four times the page file if that is more. Then it is started anew with the
  state of now (temporary file, sync, rename). It goes when the page is closed with everything saved,
  or at the next start; while a page stays open it stays within its limit. A kept `.log.damaged-` file
  stays until its page or document is deleted, like the other set-aside files.
- **If it cannot be written** (storage full, I/O error) the app behaves as it did without it: the
  change is in memory, the save is retried and the user is told when that fails.

- **What it cannot tell apart.** A page file that another program or an old version of the app set back,
  byte for byte, to one the log names looks like the disk after a power cut in the middle of a save.
  The later ink is put on it again then. Nothing is lost by that, only this one change is undone.

*Tests:* a simulated disk that knows what was synced: every step of random work (strokes, erasing,
undo, saves, restarts of the log, drafts, full storage) is a power cut and an end of the process
once, and everything confirmed must be there
(`whatever_was_confirmed_survives_a_power_cut_or_the_end_of_the_process_at_every_step`, 69,828
crashes, in 55,534 of them the log was needed; 1,069,512 with 900 seeds instead of 60); a real process that writes and is killed with
`SIGKILL` 300 times, every third time without ever saving the page file
(`a_killed_process_leaves_every_finished_stroke`);
`PageRhythmTest.whatOnlyTheLogHasIsBackWhenTheAppWasKilled`;
`a_log_is_never_applied_to_a_page_file_it_does_not_name`,
`damage_to_a_log_never_harms_the_page_and_never_deletes_anything`,
`a_damaged_page_file_loses_nothing_while_the_log_is_there`,
`a_full_disk_never_costs_anything_that_was_safe`, `a_log_stays_small_and_goes_with_the_page`,
`PageLogTest.theStoreWorksAsBeforeWhenNoLogCanBeWritten`.

**Why a log and not simply more saves.** Measured on the build machine (`what_saving_costs`; a
tablet's flash is slower, the relations stay). A save writes the whole page; these times are from when
it wrote it twice, because the previous generation was a copy, as it still is before Android 11:

| Page | File | Encoding | One save (median / worst) | One stroke in the log |
| --- | --- | --- | --- | --- |
| 20 strokes | 10 KB | 0.2 ms | 4.7 / 7.4 ms | 390 to 570 bytes, 0.01 to 0.07 ms, with sync 0.12 to 0.17 ms |
| 300 strokes | 91 KB | 0.9 ms | 4.0 / 10.1 ms | same |
| 5,000 strokes | 1.4 MB | 12.4 ms | 11.8 / 13.0 ms | same |

What a lesson of 45 minutes costs, counted on the simulated disk for the same 2,165 strokes on two
pages (`a_lesson_costs_few_bytes_and_one_forced_write_for_each_stroke`):

| Previous generation | Saves | Page files | Their syncs | Log | Its appends, each synced |
| --- | --- | --- | --- | --- | --- |
| copied (before Android 11) | 214 | 83.1 MB | 426 | 0.91 MB | 2,379 |
| exchanged | 214 | 41.9 MB | 214 | 0.91 MB | 2,379 |

The log gets one append and one sync for every finished stroke, and one for every save: the line that
names the new page file has to be on the disk before that file takes its place. A save also syncs
the folder once.

**Whoever touches page files** treats the log like this:

| Place | What happens |
| --- | --- |
| Opening a page (`storage::open`) | the log is applied, the page is saved right after, and the log goes when the page is closed |
| Start of the app, `flushAll` for the first time in a process (`PageStore.settleLogs`) | every page of the library an ended process left a log for is opened and saved, so the files, thumbnails and the search are complete before anybody copies them |
| Duplicate, move, trash, export, folder backup, server backup, copy on this tablet, restore | call `flushAll` first; `hasUnsavedChanges` refuses the copy when a page could not be saved |
| Backup, server backup, copy on this tablet, while a text is open or lines move | read through a `LibraryMoment`: the page from `PageStore.openTexts`, or as it was before the lines went, instead of its file |
| Archives (`BackupFiles`) | never contain a log, a set-aside log or a temporary file |
| Moving pages to another notebook, deleting pages or documents | `DocumentFiles.pageFiles` / `deletePageFiles` include the logs, a delayed write cannot bring a deleted page's log back |
| Deleted pages (`TrashStore`) | what the log has is saved first, so the trash holds a complete page file and no log |
| Going back to an earlier state (`pageTakeOver`) | is one entry in the log like a stroke, so it holds when the app ends right after |
| Rebuilding the library | a page that has nothing but a log is a page; its ink is on it when it is opened |
| Lost pages (`LostAndFound`) | a log beside a page without a row is applied before the page is compared with anything |
| Restore of a backup | replaces the folders with their logs, after everything was saved into the page files; a log that turned up beside a restored page would not name it |
| Library check | a log is no finding; set-aside logs are counted with the damaged files |
| Start over on a damaged page | its log is kept with its files |

*Tests:* `PageLogTest` (`savingALogNobodyOpenedHappensBeforeAnyoneCopiesPageFiles`,
`aMovedPageTakesEverythingAlongAndLeavesNoLog`, `aDeletedPageStaysDeletedWhileItsLogIsBeingWritten`,
`aBackupHasWhatOnlyTheLogHadAndNeverTheLogItself`,
`theLibraryCheckIsCalmAboutLogsAndCountsThoseThatWereKept`,
`logsAreLeftAloneWhileTheLibraryIsNotReadyAndWhenNobodyKnowsThePage`),
`ServerBackupLogTest.theServerGetsWhatOnlyTheLogHadAndNeverTheLog`, `TabletCopyPartsTest`,
`PartsMeetTest`.

### A slider that is being pulled

While a finger pulls the slider of a graph the page does not change: its ink stays on the page, is only left
out of the picture, and is what a save, an export, a backup and the log have. The new value is one
change when the finger lets go, in the log like any other. Whatever ends the pull otherwise
(undo, Back, the pen, a second finger, the app going away, a change of the window or of the page elsewhere)
leaves the page byte for byte as it was; undo and redo of a new value lead to exactly the content
before and after it. A process that ends meanwhile loses the pull and nothing else. A letter that a finger writes across a knob
is a letter with all its points, also when the hand comes down on the glass meanwhile. *Tests:* `KnobEndsTest`, `KnobInkTest`,
`KnobPullTouchTest`.

### A graph that is being typed

Until "Fertig" nothing of a graph is on its page: a save, an export, a backup and the log do not know of it. What
was typed is not lost for that. The state of the app that the system keeps has the graph as text
(`GraphShelf`, `KeptGraph`): lines, cursor, values and places of the sliders, axes, colours, page, and how much work was
in it. When the system has ended the
app, the notebook opens with the keyboard as it was, without a word. When somebody goes to
another tab, closes its half, reads, or cancels, the graph goes, and if there was more on it than one types again without
thinking (many signs, or many steps), a snackbar offers it where one is then ("Graph verworfen", for a finished one that was open again "Änderung
verworfen", and "Rückgängig"); that opens its notebook again if need be, and ends reading. Each graph has an offer of its own: a second one
that is thrown away takes nothing from the first, and each notebook that was left keeps its graph. "Rückgängig" while another graph is
open puts that one away as "Fertig" or a new tab would, so it is ink or offered in its turn. A graph whose page is
deleted comes back with the page; when another one is open then, or one reads, it is offered. An offer stands for its
time: when its notebook is left meanwhile it goes along, to the next tab, and from the library to when that notebook is opened again. For one
that nobody has thrown away that can be next week. One that was thrown away is offered again for a minute, so long can it have been a mistake,
and an app that was ended does not remind of it. When something
else has to be said just then (pages that were shared) an offer comes again after that. One that nobody takes in its time is gone. An app that is ended by force or crashes loses it, like an open
selection. "Fertig" is one change and one step of undo, in the log like any other. When the page does not take it, the
keyboard stays with all that is in it. *Tests:* `WiredProcessDeathE2ETest`, `WiredTabsE2ETest`, `WiredGoneGraphE2ETest`, `GraphShelfTest`, `GraphStepsTest`.

### A graph that is open again

A finished graph that is opened stays ink on its page until "Fertig": whatever saves, exports or copies the page
meanwhile has the graph as it was, in the log, on the server and in the PDF. "Fertig" replaces it in one change,
which one undo takes back completely, with everything that had been rubbed out of it. "Abbrechen", and "Fertig" without
a change, write nothing at all: not a byte of the page file is different and redo stays. What the open graph is goes the
way of one that is being typed, so a process that ends meanwhile brings it back open, on the page as it was; when its ink is no longer
there (another device, a restore) the graph is not opened, and nothing is lost but what was not yet put back. When the engine
does not take the change, the graph stays open and says so. *Tests:* `GraphAgainTest`, `WiredAgainE2ETest`, `GraphInkTest`, `PdfSliderTest`,
`WiredProcessDeathE2ETest` (the process ends while a graph is open, and while a knob is held).

**Older versions** know nothing of graphs and sliders and need not: they are strokes. A page with them looks the same in
version 1.2.3, can be written on and moved there, and is a graph with sliders again afterwards (`GraphOlderAppTest`, with files
the engine of 1.2.3 has written; `docs/golden/graph` says how to make them again).

**Two tablets** bring pages together as whole files: a slider is never there without its graph, and of two values that were
set while neither knew of the other both are kept, one in the notebook and one as its earlier version on the server
(`GraphOnTwoDevicesTest`).

### Text that is being typed

An open text box or page text goes into the log as a *draft* 0.7 seconds after a key at the latest
(`TextEditor.draftSoon`, `NativeEngine.pageDraft`). A draft changes nothing on the page and is no undo
step; leaving the box puts the text on the page as before and the draft is gone. If the app ends
while the box is open, the text is on the page when it is opened again. An empty box nobody typed
into leaves nothing. When an open box is moved to another page, cut or deleted with a selection, the
text being typed goes along, and undo brings the box back with it. Whatever is done to a page as a
whole – moved, deleted, an earlier state, and taking any of these back – first puts such text on it
(`SharedPages.finishTyping`), because it goes by the page file, which has no drafts.

A backup, the copy on this tablet and the server have such a text as it is just then, and the box stays
open. They take the page files after `flushAll`, and for a page with a draft a file the engine writes for
them, the page with the draft in its box (`PageStore.openTexts`, `Page::save_open_text`), into the folder
the copy is made in. The page, its file and its log know nothing of it. A box that was just emptied is in
the copy with what it had. When such a file cannot be written the page file goes, and when lines moved
before it was, the page as it was before they did (`FilesBefore.Session.take`). *Tests:*
`TypedTextSafetyTest`, `OpenTextInCopiesTest`, `a_copy_of_a_page_has_the_text_that_is_being_typed`,
`text_being_typed_comes_back_but_is_neither_saved_nor_an_undo_step`,
`open_text_goes_along_when_its_box_moves_to_another_page`,
`a_box_that_went_while_it_was_open_comes_back_for_good`.

**Lines that move between pages.** Page text flows: typing on page 1 pushes lines to page 2. Two page
files cannot change at one moment, so a page that gives lines away is written (log and file) as it
was before until the page that got them has them on the disk (`PageStore.moveContent`,
`Page::move_begin`). At every moment a line is on one of the two or on both, never on neither; after
a crash in these milliseconds text may be there twice. A page that text has left is deleted only after
that. **Undo and redo of a move are moves**: they run in a `moveContent` of their own, with the page
that gets the content back in front. This holds for ink that goes to another page as well (making room,
a selection pulled there). *Tests:* `what_moves_between_pages_is_on_one_of_them_at_every_step`,
`what_is_cut_from_one_page_and_put_on_another_is_never_on_none` (`feature_log_tests.rs`, with undo and redo),
`TypedTextSafetyTest.noWordIsMissingWhileLinesMoveBetweenPages` (the disk after every single write of
typing, deleting, undo and redo across pages).

**Ink that makes room is never there twice.** Before the first of its copies can be on the disk,
`RoomCommit` notes which elements of which page go to which other one and what was there before
(`ArrivalNotes`, `docs/.arriving.json`), and drops the note when both page files are saved. A start that
finds one looks at both pages (`HalfwayLines`): as long as an element is still on the page it comes from,
it has not moved, and what has come to the other page with the same writing time is its copy (an element
keeps that time wherever it goes). The page it comes from is saved first, then the copies go, and
the new page with them unless there is something else on it. If one of the pages cannot be read, or the
other cannot be saved, nothing is taken away and the note waits for the next start. A note that stayed
because one of the two could not be written goes as soon as all is saved again
(`RoomCommit.settle`, when the app goes to the background or the notebook is closed). *Tests:*
`WiredProcessDeathE2ETest.whileANewPageIsMadeNoPageAndNoLineIsEverThereTwice` (the app started on the
disk after every single write of making room, undo and redo),
`…whenOnlyOneOfTheTwoPagesCouldBeWrittenNothingIsLostOrThereTwice`, `HalfwayLinesTest`.

**What is pulled to another page goes the same way.** `RoomCommit` moves it (`SelectionTravel`,
`MakeRoom.carry`): note, copies, the page that gets them saved, then the page they leave, then the note
goes. The page was there before, so nobody takes it away, also when it is empty again (`Note.stays`). 1.3 does not know
of such pages and would delete an empty one for good, so their notes have a key of their own in the file (`staying`), which
it does not read: whoever goes back to it in that moment has the ink twice. *Test:*
`HalfwayLinesTest.theVersionBeforeIsToldNothingOfAPageThatStays`. Until the page it
leaves has changed, the picture in the hand lies where the ink will be and neither page shows it; when
one of the pages cannot be written it flies back to where it still is, and the message is that of making
room. There is one note for each page: as long as the last one of a page cannot go, because one of the two pages is not on the
disk, nothing else comes to it. A page that is damaged, read only or not there takes nothing. Graph and sliders go as they are, with what
is remembered in their ink. Into another notebook goes a copy, and what is copied stays where it is; when
one of its images cannot be brought there, no copy comes. *Tests:* `RoomCommitTest.whatIsPulledIsAlwaysOnOneOfThePagesWhenTheAppEnds`
(the app started on the disk after every single write), `…noWriteLeavesThemOnNeitherPage`,
`…whateverCannotBeWrittenLeavesBothPagesAsTheyWere`, `…theNoteOfWhatCameBeforeIsNotLost`, `SelectionToPageE2ETest`,
`SelectionStepsE2ETest` (pulls, undo and redo at random), `SplitSelectionE2ETest`, `GraphToPageTest`.

**A page made for lines goes with them only while nobody uses it.** Undo takes the page away again, and
so does a full disk. Until its row is gone somebody may write there: the pen is quicker than a slow
disk, and a second window shows the page at once. So it stays when the pen is on it
(`SharedPages.isWrittenOn`) or anything was written since the lines left it, and a stroke that comes in
the very moment of the deletion brings it back (`RoomRows.remove`). From the moment it goes the pen
writes nothing there, as on a page nobody sees yet (`MakeRoom.isClosed`). *Tests:*
`WiredUndoE2ETest.whatIsWrittenOnTheNewPageWhileItGoesStays`, `…thePageDoesNotGoFromUnderThePen`,
`…thePenDoesNotWriteOnAPageThatIsStillComing`, `RoomCommitTest.aNewPageThatIsWrittenOnWhileItGoesStays`,
`…whatIsWrittenOnANewPageThatIsNotToBeStays`.

**Undo meets the steps in the order the pages have them.** All windows of a notebook share one list of
steps (`History`), and the engine has one for each page. Lines are recorded only when they are on the
disk; what another window wrote on the new page before that is put behind them (`History.order`), or undo would
take the wrong one. When the lines are taken away again below such a stroke, the engine needs a step of its
own for that, and undo of the stroke goes past it (`History.cleared`): else it would bring the lines
back a second time. Undo and redo wait while lines are on their way, whichever window they are pressed in
(`SharedPages.movesLines`). The same holds for a graph that becomes ink while the pen erases: each of them is a step
in both lists, so undo never takes back one more than was meant (`EraserBesideGraphTest`). Of each page the engine keeps a
hundred steps, lines that went away among them, and the notebook counts no more than those. *Tests:* `WiredUndoE2ETest.theOtherHalfWritesOnTheNewPageBeforeTheLinesAreThere`,
`…theOtherHalfWritesOnANewPageThatFindsNoRoomOnTheDisk`,
`…undoInTheOtherHalfMeansTheLinesThatAreJustGoing`, `HistoryTest`.

**Undo finds the lines wherever their page has gone.** The new page can be closed with its half of a split
view, deleted, put back, or moved to another notebook and back before somebody presses undo. The step
keeps the name of that page and which elements went there, and only the undo of the engine is lost with
it. So when the page is not at hand, undo and redo look for it first (`RoomCommit.find`): in this notebook,
under the name it got when it was moved (`PageRepository.movedTo`), or in the trash. Still here, it is opened
and gives the lines back. In the trash, the lines come back to where they were and are taken out of
the deleted page as well (`TrashStore.leaveOut`), so that putting it back brings only the rest. In another
notebook they stay, and undo says so instead of writing them a second time. What was pulled to a page that has gone since
cannot come there again: redo leaves it where it is and says so. The engine stands in front of that step then, so what lies
beyond it on the page is forgotten; what lies on this side can still be undone and redone (`History.blocked`). *Tests:*
`SelectionStepsE2ETest.whatWasWrittenSinceStaysWhenThePageHasGoneElsewhere`, `…redoWithoutThePageThatIsDeleted`,
`WiredUndoE2ETest.undoFindsTheNewPageThatNobodyHasOpen`,
`…undoTakesTheLinesFromAPageThatWasDeletedAndPutBack`, `…aPageThatIsPutBackAfterUndoDoesNotBringTheLinesAgain`,
`…whatElseWasOnThePageComesBackWithoutTheLines`, `…linesInAnotherNotebookStayThere`,
`…undoFindsThePageThatWentToAnotherNotebookAndCameBack`, `…aStrokeOnThePageThatWasPutBackIsUndoneBeforeTheLines`.

**A backup that is being written has what moves meanwhile.** It copies one page file after the other
while the app is used, and that takes minutes: lines that go to another page, or come back from there,
would be missing in it when one of the two files was read before and the other after. The archive of
one notebook (sections 13 and 17) is made in a moment, but typing on a full page can move lines
just then. So whoever makes a copy announces itself (`LibraryMoment`, `FilesBefore`): a backup for
all of it, the server and the copy on this tablet for each archive and for the comparison with what is there
already. As long as it runs everything that moves content first
saves both pages as they were and puts copies of their files aside: `PageStore.moveContent`, and
the trash before it takes lines out of a deleted page. The copy reads those instead, or the page with
the text that is being typed, also when it only looks for what has changed (`LibraryScan`). The list of
files and the tables are read anew when something moved meanwhile. Copies that were put aside when the system
ended the app go with the next one. *Tests:*
`WiredUndoE2ETest.aBackupHasTheLinesThatGoToANewPageWhileItIsWritten`,
`…aBackupHasTheLinesThatComeBackWhileItIsWritten`, `MovingLinesInCopiesTest` (server and tablet: a line moves at
every single file that is read, up and down, with and without an open text), `FilesBeforeTest`.

### Recordings

- **The file is a recording at every moment.** AAC frames with a header each (ADTS, `.aac`) instead
  of MPEG-4, which gets its index only when the recorder is stopped and cannot be played without. It
  is synced every second.
- **The row is there from the beginning,** without a duration and hidden until the recording is
  complete. When nobody stopped it, `LeftoverRecordings` counts the frames at the next start of the
  app and completes the row; a file whose row could not be written gets one.
- **Sound is never deleted because something else failed.** If the row cannot be written it is tried
  again for some minutes and at the next start. Only a file without a single byte goes, or what a
  recorder that failed left if it is smaller than one frame and holds none.
- Recordings of 1.0 and 1.1 (`.m4a`) stay as they are and play as before. Backups, copies of a
  notebook and exports take the file as it is; one that was still running then is completed at the
  next start of the library that has it.
- *Tests:* `RecordingSafetyTest`, `AudioCoreTest`.

### Images, stickers, scans

`ImageImport` and `UserStickers.save` write to a temporary file (`.part`, never in a backup), sync it
and rename it (`DurableFiles`), before the page may refer to it. An image the system could not write
completely is an error the user is told about, not half an image. Images pasted into another notebook
and PDF files were handled like this already (section 4). *Tests:* `ImageSafetyTest`,
`DataSafetyTest`.

An own paper is in the collection once its PDF and then its note are on disk; without a note it is
offered under a general name. Taking it out moves both into `.removed`, which no backup looks into,
until the undo is over or the app starts again. The cloud backup of the system leaves the papers out:
above its quota it would not even keep the settings. *Tests:* `PaperCollectionTest`.

### What can still be lost

- What section 3 lists: the stroke under the pen, the last fraction of a second of ink before a power
  cut, up to a second of typing, up to a second of a recording.
- **Undo and redo across a deleted page.** When undoing a session of page text has to bring back a page
  that was deleted for it, the lines of that page are in memory only until it exists again, usually
  some milliseconds.
- **A backup that runs while somebody types** has what was typed until 0.7 seconds before; the next one
  has the rest. The text itself is safe in the log all the time.
- **Storage full:** the log cannot grow, so the older loss window applies until there is space, also
  for lines of page text that move between pages just then. The user is told as soon as a save fails.
- **Hardware that says "written" too early.** Everything here trusts `fsync`.
- Playing and seeking in `.aac` recordings is Android's work (`MediaPlayer`); the length and the
  frames are tested here, the player itself only on a device.

## 15. The library can be rebuilt

The page files hold everything that was written, but only the database knew which notebook they
belong to. Since 1.2 the library stands on three legs: the database, copies of the database, and a
description every notebook carries with it. Any one of them is enough. `app/LibrarySafety.kt` puts
the parts in `core/data/safety/` in their order.

### What is written

- **Descriptions** (`LibraryDescriber`). `docs/<doc>/notebook.json` tells the title, type, cover,
  folder path with names, tags, favourite, trash and times of the document, every page (id, size,
  paper, template, PDF and its page, bookmark, whether something is on it and how large its file
  was) and every recording; `library.json` all folders and tags, also empty ones. They are always
  written from the database, by this one class, and **never read while everything is in order**.
  A change is described once the database has been quiet for 5 seconds (60 seconds at most), and
  everything that is left when the app leaves the screen. A save of ink alone changes only sizes and
  times; those wait for 5 minutes or until the app is left, so that writing causes no file here with
  every save. Libraries of 1.0 and 1.1 get their descriptions in the background after the first
  start, one after the other with pauses.
- **Copies of the healthy database** (`DatabaseCopies`), made by SQLite itself in
  `no_backup/db-safety`: `daily-<date>` once per day of use, the last three are kept;
  `update-<date>` before a new version of the app opens the database, the last two are kept. A copy
  counts only after `PRAGMA integrity_check` has read it completely, and an older one goes only
  after that. An empty library is not copied and pushes nothing out.
- **Notes of deletions** (`DeletionNotes`, `docs/.deleted.json`), see "Deleted stays deleted".

Every file ends with a checksum and is replaced as a whole (`SafetyFile`, `DurableFiles`): one that
is damaged, cut off or of a newer version counts as missing. The files name the library they belong
to; after a restore the library has a new name, and copies of the one before are not used for it.
Descriptions and copies are numbered, so that the newer one is found also when the date of the
tablet went backwards. *Tests:* `LibraryDescriberTest`, `DatabaseCopiesTest`,
`LibraryRebuildTest.copiesOfALibraryThatWasReplacedAreNotUsed`, `…aDescriptionIsReadOnlyWhole`.

### When the copies are made

`LibrarySafety.upkeep()` checks and copies the database: a plain function that does one bounded
piece of work, starts nothing itself and costs nothing when the day is done. `Upkeep` calls it when
the app was left and before every other heavy work (section 18), and the start calls it once when
there is no copy at all. A database that opens
but fails the check is replaced at the next start like an unreadable one; the damaged file is kept
in `damaged-<date>`. It stays in use as long as it lists a document that is not described yet. Damage
the check of SQLite does not know as such but the library trips over is found at the start (section 4),
and a copy the library could not read either is not kept as one.
*Test:* `LibraryRebuildTest.aDatabaseThatOpensButFailsTheCheckIsReplacedAtTheNextStart`.

### What is rebuilt, and when

At every start, before the library is shown and after an interrupted restore was brought to its
end, the folders in `docs` are compared with the documents in the database (`LibraryRebuild`). A
folder that holds something, has no row and is not noted as deleted comes back:

1. from its description or from the newest intact copy, whichever is newer; the other one adds
   pages it still has files of, and the copy adds what descriptions do not hold (tabs, search
   index, view, blank notebooks);
2. when neither knows it, its bare files become a notebook "Found again" with the pages in the
   order they were written in, PDF pages and recordings included.

When the whole database was lost, all folders and tags come back as well. Everything is added in one
transaction: an interruption leaves nothing half done and the next start does it again. Rows that
exist are not changed, and no page file is touched. The folder of a duplicate without a row is what
an interruption left, as long as the library's own database says so; when that was lost, the duplicate
may have been finished and comes back as a notebook of its own. The user sees the library as it was
and one notice (`IntegrityEvent.LibraryRebuilt`), which is repeated at the next start if it was not shown.
*Tests:* `LibraryRebuildTest`, `OlderLibraryTest` (the libraries 1.0 and 1.1 wrote, with the
database and all copies gone, and with nothing left but page files).

### Lost and found pages (`LostAndFound`)

In the background after every start, before the library check:

- **A page file without a row that has something in it** is a page again: at the place its notebook's
  description remembers, else at the end. A second page of a whiteboard becomes a whiteboard "Found
  again". `IntegrityEvent.PagesFound` tells the user.
- **A page that was moved is looked for where it went**, in the notebook or in its trash. What it left
  behind goes only when it has arrived and can be read there. If it did not (the storage lost or
  damaged the copy), the page gets the content of the file it left behind, and what nobody could read
  in its place is kept beside it. If the page can be read but may be an older state, both stay.
- **Ink a move could not carry along** comes back as a page right behind the moved one. The old file
  is only taken for superfluous when it is what was carried along (its size and checksum were noted
  with the move) or its content is on the moved page.
- **A notebook without any page** gets a blank one, so that it can be opened: its last page was moved
  or deleted when the database was lost, and nothing knew of the blank page in its place yet.
- **What an interrupted duplicate left** goes only when every byte of it is in the library a second
  time, in a document that is not in the trash.

*Tests:* `LostAndFoundTest`, `MoveArrivalTest`,
`LibraryRebuildTest.aNotebookWhoseOnlyPageWasMovedAwayStillHasAPage`,
`…aDuplicateThatWasJustMadeSurvivesTheLossOfTheDatabase`.

### A page that lost its files

A page without a file is normally one nobody wrote on. When the description (or the search index)
says that something was on it, it is not: an empty file is put in the place of the lost one, which
the engine takes for a damaged page. So the page opens read-only with the notice of a damaged page
and "Start over", never as an empty healthy one, and the state lasts. Asked before such a page is
opened (`PageStore`) and once a day for all pages. *Tests:*
`LostAndFoundTest.aPageThatLostItsFileIsADamagedPageAndNoEmptyOne`,
`…aLostFileIsNoticedAtTheStartAndNotForgottenByTheDescription`.

### Deleted stays deleted

Before rows and files go, the deletion is noted on disk. Without that note a document or page whose
row is missing comes back: **the app rather brings back too much than too little.** A note that a row
contradicts (the deletion failed or was undone by a power cut) is dropped. Notes go once every copy
of the database is newer than them, no file is left, and neither the server nor the copy on this
tablet still has the notebook: those tell by the note that it was not lost (section 13).

What lies in the trash is not noted, since it can come back: the trash itself says that it was deleted
(`TrashIndex`). Pages and recordings are noted when they leave the trash for good, blank pages at once.
*Tests:* `DeletionTest`,
`LibraryDescriberTest.aDescriptionNeverBringsADeletedNotebookBack`.

### Starting without storage left

- The app never fails to start because a safety copy could not be made, except when a migration is
  due (section 4). The schema version is read from the write-ahead log without needing storage
  (`WriteAheadLog`). *Tests:* `DatabaseCopiesTest.theLibraryOpensAlthoughNoCopyCanBeMade`,
  `…onlyAMigrationWaitsForItsCopy`.
- SQLite needs some kilobytes to open a database that was closed properly, and any storage at all to
  change it. With less than 8 MB free the parts give way before the database is opened (section 18,
  "When storage runs low"), at the very end 4 MB that were put aside for this moment
  (`StorageReserve`). *Test:* `DatabaseCopiesTest.aFullTabletMakesRoomAndTouchesNoNote`.
- When 100 MB would not stay free, no copy is made and only the newest stays
  (`…withLittleStorageNoCopyIsMadeAndOnlyTheNewestStays`). Copies and descriptions count as used
  storage in the settings.

### What it costs

`LibrarySafetyScaleTest`, 300 notebooks with 6,000 pages and a database of 7 MB, on the build
machine (a tablet is some times slower):

| | Time |
| --- | --- |
| Start: reading the library, looking for damage, comparing it with its files | 7 ms |
| Background: lost pages; one look for changes | 25 ms; 11 ms |
| Once a day, when the app is left: check and copy of the database | 60 ms |
| Once per version of the app, before the library is shown: a copy | the same |
| Once: describing all notebooks for the first time | 0.8 s, spread over 8 s |
| Rebuilding the whole library | 2.8 s |

The copies of that library take 7 MB each at most, its descriptions 0.8 MB. No page file is read for
any of it (the test asks the file system).

## 16. What can be taken back

Nobody notices at once that the wrong page is gone. So a mistake can be taken back right away with
one tap, and later without knowing how.

### Deleted pages and recordings

`TrashStore`. A page that is deleted leaves the database and lies in a folder of its own, with all
the engine keeps for it, unchanged:

```
files/trash/<doc>/<page>/about.json     its row, its neighbours, its notebook as it was
files/trash/<doc>/<page>/search.json    its search index, and the same description once more
files/trash/<doc>/<page>/<page>.bnp…    the page file, .prev, .damaged-…
files/trash/<doc>/<recording>/<name>    a recording
files/trash/<doc>/assets/<name>         images and PDFs of these, once the notebook itself is gone
files/trash/clock.json                  RetentionClock (section 6)
```

- **The description is there twice**, each with a checksum (`TrashFolder`), and one that is missing or
  damaged is written again from the other at the next start. When both are gone, a new one is made from
  the page file or the recording: it shows in the trash and comes back with its ink, at the end of its
  notebook. What only the description knew is gone then: its place, the bookmark, and the PDF behind a
  page. *Tests:* `TrashFolderTest`.
- **A folder in the trash that holds nothing says nothing.** A deletion that was cut short before it
  began leaves a description without a page. It is not taken for a deletion, so the page is not kept
  from coming back if its notebook has to be rebuilt later.
- **The row decides.** `search.json` and `about.json` are on the disk first, then the row goes in one
  transaction, and when that is on the disk the files are renamed, never copied. At every instant a
  page is in its notebook or in the trash; `TrashStore.settle` finishes at the next start what was
  cut short, in the direction the row says. *Tests:*
  `DeletedPagesTest.aDeletionCutShortNeverLosesThePage`, `…aRestoreCutShortNeverLosesThePage`,
  `…aDeletionTheStorageLostBringsTheInkBack`.
- **What cannot be put back is not deleted.** If the newest ink or the description cannot be
  written (storage full), the page stays and the user is told. *Test:*
  `…aPageThatCannotBeDescribedStays`.
- **Emptied stays emptied.** All folders that go are renamed to `.going-…`, that is synced, and only then
  anything is deleted. After a power cut each of them is whole in the trash or gone, and none comes
  back once the user was told that they are. *Test:*
  `TrashFolderTest.whatWasDeletedForGoodIsGoneBeforeAnythingOfItIs`.
- **"Rückgängig" right after deleting** and "Wiederherstellen" in the trash are the same function:
  page file, PDF background, bookmark, recordings that began on it, search index and earlier
  states are as they were, the page is behind the neighbour it had. If the notebook lies in the
  trash it comes out with the page; if it is gone for good it is made again under its name, with
  the images the page needs. A page of the same id that is there already (an older backup was
  restored) is not replaced: both stay. *Tests:* `…undoBringsEverythingBackExactlyWhereItWas`,
  `…aPageFindsItsPlaceAmongTheOnesThatAreLeft`, `…aPageTakesItsNotebookOutOfTheTrash`,
  `…aPageOutlivesItsNotebookWithItsImages`, `…anOlderCopyOfThePageInTheNotebookIsNotReplaced`,
  `TakenBackScreenTest`.
- The same path is taken by pages that page text gives back and by copies that are taken back.
  Only a page with nothing on it, no PDF, no damaged file and no earlier state is deleted without
  a trace; the snackbar brings it back all the same. What that is, is asked once more after the last
  save: ink that a second window finishes in this moment is in the trash with its page. *Test:*
  `…aPageThatWasEmptyAMomentAgoGoesWithItsInk`.
- **How long, how much.** 30 days like notebooks, by the same clock (section 6). There is no limit by
  size and none by low storage: this is the only copy. The space counts in Settings › Storage.
- **Who else deletes.** Nobody deletes single images or PDFs of a notebook: they go with the
  notebook (`TrashStore.detach` first takes along what the trash needs). Whoever adds a clean-up
  of unused images has to ask `TrashStore` and `EarlierStates.assetsOf` first. *Test:*
  `PageHistoryTest.aPictureStaysForAsLongAsAStateShowsIt`.

### Earlier states of a page

`EarlierStates`, copies of page files in `files/earlier/<doc>/<page>/<kept>-<saved>.bnp`. In the
menu of a page: "Frühere Stände", only when there are some.

- **When.** After a save, off the main thread, the file that save replaced is copied when it had
  stood for 10 minutes (the page as it was before this session), when somebody has been writing
  for 20 minutes since the last state, or when much is gone: at least a quarter of the page, at
  once or stroke by stroke. The save comes first; a state that cannot be kept never makes a save
  fail. Cost on the build machine, for a page with 1,200 strokes: 0.07 ms per save (median) next
  to 4.7 ms for the save itself; 1 ms when a state is kept, 14 ms at worst. Nothing runs between
  saves.
- **What was never in a file.** The page file may be 5 seconds behind while somebody writes
  without a pause (section 3). When ink goes from the page that no page file has had, and it is more
  than about a word, the next save first writes the page as it was before (`pageSaveErased`) and then
  as it is, so the state is there to be kept. The log has to have the page as it is before that, and
  leads to it from the first file, so the app may end between the two; without a log only the page as
  it is gets written. The page before the first of it went is not forgotten, however often something is
  taken back and repeated until then. *Tests:*
  `what_is_erased_before_it_was_saved_is_the_previous_generation`,
  `the_page_as_it_is_now_is_on_the_disk_before_an_erased_one_is_written`,
  `the_page_before_everything_went_is_not_forgotten_for_what_goes_later`,
  `PageRhythmTest.whatIsClearedRightAfterItWasWrittenIsAnEarlierState`,
  `…whatWasErasedIsNotForgottenForUndoAndRedo`.
- **The fullest state comes first.** When a page is emptied bit by bit, what counts is the page as it was
  before the first bit went: it is kept as a draft until much is gone, survives a pause, and is kept
  before the state that the save at hand replaces. *Tests:*
  `EarlierStatesTest.whatIsErasedInGrowingPiecesIsKeptAsItWasBeforeTheFirst`,
  `…whatIsErasedBeforeAndAfterAPauseIsKeptAsItWasBefore`,
  `…whatIsErasedAcrossAPauseIsStillCountedFromTheFirst`.
- **What stays.** Everything of the last day, then for 30 days the last state of each day, and the
  fullest one of the day when that has clearly more on it. At most 50 states and 30 MB a page and
  300 MB in all, and never more than a tenth of the free storage; the oldest go first. Age is
  counted by the date and by `RetentionClock`, whichever is less. `EarlierStates.tidy` thins once
  after the start of the app.
- **Never the only copy.** States of a page go only while the page's own file is there and passes
  the full check, in the notebook or in the trash. States of pages nobody has any more run out by
  age. *Tests:* `EarlierStatesTest` (`…theOnlyGoodCopyNeverGoes`, `…theLimitsHold`,
  `…theyMakeRoomWhenStorageIsLow`, `…aWrongDateDeletesNothing`,
  `…littleStorageOrAFailureNeverTouchesTheSave`).
- **Going back** (`PageHistory.restore`) checks the state completely, keeps the present page as a
  state first, and then puts the content into the open page as one step that undo takes back, in
  every window. Without room for the present page nothing happens. For a damaged page the
  unreadable file is set aside, as by "start over". *Tests:* `PageHistoryTest`,
  `EarlierStatesScreenTest`.
- States go along when a page moves into another notebook and with a page into the trash. A copy
  of a page or a notebook starts without any.

### In backups

- **Deleted pages and recordings: yes.** The file and folder backup hold `files/trash/` (without
  the clock); the server backup and the copy on this tablet put what was deleted from a notebook into
  its archive. A restore
  exchanges the trash together with the notebooks, in the same journal, and puts it back when it
  fails. A file in the trash that cannot be read does not make a backup "incomplete".
- **What is just being deleted for good: no.** A notebook whose row is gone and whose deletion is noted
  is left out of the archive although its files are still there; whoever restored it would get it
  back as lost and found. Nor are the folders `.copy-…` and `.going-…` in it.
- **Earlier states: no.** They can be 300 MB that change with every lesson. They stay on the
  device, also through a restore: a page that is in both libraries keeps its states, so what was
  written after the backup can still be found.
- *Tests:* `BackupOfDeletedPagesTest`, `TabletCopyPartsTest`.

### What one tap can take away

Every place in the app where a tap or a gesture removes something the user made. "Asks" means a
dialog that says in plain words what will be gone.

| Tap or gesture | At once | Later |
| --- | --- | --- |
| Delete pages (panel, overview) | asks; "Rückgängig" | trash, 30 days |
| Erase, delete or cut a selection, clear by erasing | undo of the editor | earlier states |
| Scribble ink out with the pen | undo of the editor: once, and it is back under the scribble; the first time also "Rückgängig" | earlier states |
| Pull a selection to another page or into the other half | undo of the editor, one step for both pages; of a copy in the notebook that got it | pull it back |
| Undo, then write on (redo is gone) | | earlier states, if much is gone |
| Remove page text | undo of the editor | earlier states; pages it gives back also in the trash |
| Paper of a page or of all pages, also its size | "Rückgängig"; ink outside a smaller page stays in the file | choose the old paper again |
| Go back to an earlier state | "Rückgängig", undo of the editor | the state before is an earlier state |
| Copy or move pages | "Rückgängig"; copies go into the trash | move them back |
| "Rückgängig" after pages were shared into a notebook | pages written on since stay, and it says so | the others in the trash, 30 days |
| "Neu beginnen" on a damaged page | the unreadable file is kept as `.damaged-…` | earlier states |
| Delete a recording | asks; "Rückgängig" | trash, 30 days |
| Delete an own sticker | "Rückgängig"; the file goes when that has disappeared or the sheet is closed | pages that show it have their own copy |
| Delete a notebook | "Rückgängig" | trash, 30 days |
| Move a notebook or folder, by dragging or with the sheet | "Rückgängig" | move it back |
| Delete a folder | asks | its notebooks are in the trash; sub-folders are gone |
| Delete a tag | asks, with the number of notebooks | gone (the notebooks are not touched) |
| Delete for ever, empty the trash | asks, and says when the copy on this tablet still has the notebooks; then "Zurückholen" | whole notebooks 30 days in the copy on this tablet, if it has them; otherwise a backup |
| Restore a backup | asks | the library before is kept for 30 days, "Back to the state before" (section 17) |
| Delete the library kept from before a restore | asks | gone |
| Remove a server, switch a backup off | what is on the server or in the folder stays | set it up again |
| Confirm that notebooks missing here were deleted (server backup, copy on this tablet) | the sentence above the button says how many and what it means | 30 days on the server and in the copy |
| Remove the handwriting model | | loaded again; no notes in it |
| Cancel an import | only the document this import was making | import again |

**Scribbling out** is the only gesture that takes ink away without an eraser in the hand, so it is
held to more. The engine has to be sure of the stroke and of what lies below it (`bn-core/src/scratch.rs`), and in doubt
both stay. It takes strokes only, never images, text, or what the app has drawn itself: graphs, axes, crosses and
sliders stay whole. It does nothing on a page that is damaged or in read mode, with a graph open on the page, for a
stroke that a set square or a printed line has led, or for one the hand has not finished: when the system takes the pen
away or calls the stroke a mistake, it stays as ink. On a worksheet the lines around a field are printed. They are looked
for in a picture of the page, and where there is none nothing goes. The scribble comes first, as ink and as a step of its
own; the second step takes it with what is below it. Both reach the disk in this order and like every other change, so an app
that ends between the two has the word and the scribble. Over much
ink, or where the print has to be drawn first, it is decided beside the main thread and the ink stays until then. While ink
is on its way to another page (section 14) it is in the page it came from and seen on the other one: a scribble is decided
about when that is done, so it takes what one has seen under it and nothing else. The switch is in the options of
the eraser. *Tests:* `scratch/tests.rs` (`what_looks_most_like_a_scratch_stays`, `handwriting_never_erases`,
`two_undo_steps_lead_back_over_the_scratch_as_ink`, `a_plan_takes_what_is_still_there`), `scratch/plot_tests.rs`,
`scratch/sketches.rs` (`…shading_what_is_printed_leaves_the_ink_in_it`),
`PenGesturesE2ETest` (`…itIsOnTheDiskWithoutAnythingElseHappening`, `…itStaysInkWhereItIsNotMeant`,
`…whatWasTakenBackMeanwhileStays`, `…aScribbleTheSystemTakesAwayDeletesNothing`), `PenGesturesOnPrintE2ETest`, `PenGesturesTakenBackE2ETest`
(`…everythingInEveryOrderComesBack`), `PenMeanwhileE2ETest` (`…scribbledOutWhereItWasBeforeItIsOnTheDisk`,
`…scribbledOutWhereItLandsBeforeItIsOnTheDisk`), `WiredGesturesE2ETest`.

**Circling and holding** takes away only the line that has just been drawn, and selects what is in it. The
line was the last thing done, so undo brings it back as ink and closes the selection, before anything older is
taken back. From the next change on it is gone. *Tests:* `PenGesturesTakenBackE2ETest`
(`…theFrameThatHasSelectedSomethingComesBackWithUndo`, `…whateverIsDoneAfterwardsEndsIt`).

## 17. A copy on this tablet, and the library before a restore

### The copy in `Documents/BetterNotes` (`TabletCopy`)

Without any set-up the app keeps a complete copy of the library in the tablet's shared storage. It
outlives "clear storage" and an uninstall. Android 10 and newer need no permission for it (files
are written through `MediaStore`); on Android 8 and 9 it starts when the user switches it on and
allows it (`WRITE_EXTERNAL_STORAGE`, `maxSdkVersion` 28), otherwise the settings point to the backup
into a folder. Nothing in it leaves the tablet, and nothing about the server account is in it.

- **Layout.** Each installation writes into a folder of its own, laid out like the one on a server
  (section 13): an archive per notebook, one for the library part, `index.json` written last, and
  a text file in German and English that explains the folder. Two installations never mix, and the
  copy of an earlier one is never written to.
- **New before old.** An archive is built in the app's cache, written under a new name, read back
  and compared with its SHA-256; only then the index names it. The version before stays (two of every
  notebook), further ones go only after the new index is in place. The index is exchanged through a
  second file, so there is a readable one at every moment. A kill or a power cut at any point leaves
  the copy that was there; the next run goes on from what is finished. When the very same archive is
  there already but damaged, the new one is written beside it under a second name
  (built from the checksum of the archive instead of that of its content) and read back first, and only
  then takes its place: the storage may have had a bad moment, and the old file be the good one.
- **What never goes into it.** An empty library is not copied, nor one that could not be rebuilt.
  Notebooks that are gone without a note of their deletion, and many at once (more than half, or ten),
  are asked about as with the server (section 13); until then they stay. What was rebuilt never pushes
  out the version from before. A deleted notebook
  and the versions a restore pushed out stay for 30 days of use (`UsageClock`: a day counts when the
  app is used, a clock that jumps adds two days at most). A damaged page counts as in section 13: the
  archive that still has it is kept.
- **What the clean-up may delete:** archives that an index of this very installation named or that
  this installation noted before writing them, and nothing else. A folder the app cannot see
  completely any more is left as it is, and a new one begins.
- **When.** After the app has left the screen (`UpkeepRules`, section 18), never while it is on the
  screen or records: a run ends as soon as the user is back. It starts at once when the last complete
  copy is a day old, on the charger 3 minutes after a change, on battery at the earliest an hour after
  the last one (four after one that wrote more than 100 MB, on the charger one), and not with a low
  battery. When a backup to the server is due and the copy would be within a quarter of an hour, the copy
  goes first, so that its archives serve both; not after one that wrote more than 100 MB, nor when the last
  backup to the server failed. If it lacks something then, it is tried again in its own time a minute
  later (`UpkeepSafetyTest.aCopyThatLacksSomethingIsMadeWholeAsSoonAsWithoutAServer`). No charger is
  needed for any of it: a tablet that never sees one has its copy on every day it is used
  (`UpkeepWorkTest.aTabletThatNeverSeesAChargerHasItsCopyOnEveryDayItIsUsed`). Reading handwriting for
  the search is not a change. While one notebook has no room no copy is complete; then the pause counts
  from the last run that wrote the others (`UpkeepBudgetTest.aTabletWithoutRoomForOneNotebook…`).
- **Runs that are cut short.** The unit is the archive of a notebook, and one that is cut short is
  written from its start the next time. So the pause counts from a cut run as well when it had written
  more than 8 MB for nothing; otherwise every short look at something else would cost hundreds of
  megabytes. After two such runs in a row one also waits for the charger. When a copy has not come to
  its end for three days of use, the user is told once. A run that began with a backup to the server and
  was stopped because the network was gone does not count: the copy needs none and is made in its own
  time (`UpkeepSafetyTest.theCopyOnTheTabletDoesNotWaitForTheNetworkThatIsGone`).
- **What a notebook with recordings costs.** Its archive holds the sound, so after any change it is
  written completely, once in the app's cache and once in the copy, and read back. The pauses above
  limit that: above 100 MB at most every four hours on battery and every hour on the charger.
- **Checked once a week of use.** Every archive is read completely and compared with its checksum;
  one that is damaged is made again from the library at once. The same goes for one that is in the
  folder and cannot be read twice in a row while the folder itself answers; a storage that is not there
  says nothing about its files. On battery a run reads about 200 MB for
  this, the rest waits for the charger. "Checked" in the settings means: every current archive was
  compared within the last two weeks.
- **Room.** A tenth of the storage, at most 2 GB, stays free. When it gets tight (section 18), versions
  that are not current go first, the oldest first, then nothing: the only copy of a notebook is never deleted
  to make room. The settings say how many notebooks are copied, and the library says it once.
- **Way back.** The empty library and Settings › Data › "Copy on this tablet" show what is there: the
  copy of this installation, those of earlier ones the app can still see (after "clear storage" on
  some Android versions), and otherwise the system's folder picker, which opens at the folder. Then
  it is the list and the restore of section 13, everything or single notebooks next to the others,
  with every archive checked before anything reaches the library: read to its end, with the checksums in
  it. Its size in the index says nothing, since an archive made again from the same notebook can be some
  bytes longer, and the app may have ended before the index knew
  (`TabletCopySafetyTest.anArchiveThatWasMadeAgainIsNotRefusedForItsSize`). Reading works without an
  index and without the bookkeeping. A copied folder can be brought back on another tablet in the same way.

*Tests:* `TabletCopyTest`, `TabletCopySafetyTest` (killed at every change to the storage, full at
every write, foreign and orphaned files, a folder that is gone, an archive that cannot be read),
`TabletCopyUpkeepTest` (when it runs, what it reads, what a cut run costs, when it speaks up),
`SharedArchivesTest` (what the server gets of it),
`TabletCopyViewModelTest` (the ways back),
`MediaStoreFolderTest` (against a content provider that behaves like the system's).

### The library before a restore (`ReplacedLibraries`)

A restore from a file, a folder, the server or the copy on this tablet keeps the library it replaces
for 30 days of use, in `files/replaced/<token>/`: the folders as they were (renamed, not copied), an
archive with the tables and settings, and `replaced.json`, written last. The token is the one in
the restore journal (section 4). The tables are written down and synced before the restore changes
anything; if that fails, nothing is replaced. The files are moved there once the new library is
certain to be on disk, where they were deleted before. A restore that is taken back leaves nothing
there; one that was cut short after its commit is finished with the replaced library in its place.

"Back to the state before", below "Restore backup" in the settings, brings it back in the same way
as a backup: it is copied first (so it needs its size in free storage), and the library that is
there then is kept in its turn. These libraries count in "Storage", go after 30 days of use or when
the user deletes them, and never by themselves when storage is low, since they may be the only copy
of something. Whether there is room to keep the library (512 MB must stay free after the
restore) is said before the user confirms.

A restore from the server or from a copy can be cancelled while it is being put together; then the
library stays as it is. That ends in the moment the library is about to be replaced, also when this
still has to wait for a reader (`RestoreSteps`): up to 1.3 "Cancel" stayed there for that long, the
list came back, and the library was replaced nevertheless.

*Tests:* `ReplacedLibraryTest`, `TabletCopyViewModelTest.afterRestoringAFileTheSettingsLeadBackToTheStateBefore`,
`whileTheLibraryIsReplacedThereIsNoCancelling` and `whatIsReportedAfterCancellingDoesNotTakeTheListAway`
(in `TabletCopyViewModelTest` and `ServerBackupViewModelTest`).

## 18. How the parts meet

Each part above keeps the notes safe against one kind of accident. This section is about two of them
at once: none may take for a loss what another one did on purpose, or for superfluous what another
one needs.

### Who tells whom

| Question | Answered by |
| --- | --- |
| A page file, folder or recording has no row. Lost or deleted? | `DeletionNotes` (deleted for good, or moved and where to) and `TrashIndex` (in the trash, with its files). Whoever brings something back asks both: `LibraryRebuild`, `LostAndFound`, `LostPages`, `LeftoverRecordings`. In doubt it comes back |
| A notebook is not in the library any more. May a copy elsewhere forget it? | `DeletionNotes`. Not noted: the server backup and the copy on this tablet ask the user |
| The library was rebuilt. Is it the newest state? | Perhaps not: `LibraryRebuild` announces what it brings back, and both copies keep the version before |
| Is the library complete right now? | `LibrarySafety.isComplete`, `BackupManager.recoverInterruptedRestore`. If not, nobody copies it |
| Whose library is this? | after a restore `DeletionNotes` gives it a new name; copies of the database, descriptions and notes of the one before are not used for it, both copies elsewhere begin a new generation, and open pages and logs are dropped |
| May an earlier state go? | only while its page can be read, in the notebook or in the trash |
| Is an image still used? | `TrashStore` and `EarlierStates.assetsOf` are asked before the folder of a notebook goes |

- **Rebuilding does not empty the trash and does not undo it.** Whatever the library is rebuilt from, a
  deleted page or recording stays deleted and can still be put back; what left the trash for good
  does not come back with an old copy of the database.
- **A page that is open stays one page.** The windows that show it share it. When it is deleted
  they stop saving, when it comes back they go on with it, and an earlier state shows in all of them
  and is taken back in all of them; nothing they had in memory is written over it.
- **A restore exchanges everything that belongs together** (notebooks, trash, stickers, tables, logs)
  and leaves alone what does not: earlier states stay for the pages both libraries have, and the
  library before goes aside with its trash and with the ink that was only in a log.

*Tests:* `PartsMeetTest`, `InterruptedRestoreTest`, `StorageOrderTest` in `…/core/data/safety/`,
`LostLibraryCopiesTest`, `TabletCopyPartsTest` in `…/feature/settings/`, `…/app/UpkeepTest`.

### Everything in any order

`RandomUseTest` in `…/core/data/safety/` uses the app the way nobody would write down: 40 random runs
(always the same ones) of 40 actions each. It writes, makes, copies, moves, sorts, deletes and puts back
pages and notebooks, empties the trash, makes a backup and restores it, leaves the app and starts it
again; the database is lost or damaged in between. Almost every second action is cut short by a kill or
a power cut at one of its changes on disk, a power cut also takes back a random part of the names that
were not synced. Every text on a page is a number that exists once, so after each start it is known what
has to be where: what was confirmed is there, in the notebook or in the trash; what was cut short
happened completely or not at all for every page; what was deleted for good is gone; everything else
is as it was. After the loss of a database nobody had described yet, the order and the names may
differ, not the pages. It takes about half a minute. Faults that were put in on purpose showed what it
finds: a finished copy whose name is not synced, a trash emptied without a sync, a deletion that was cut
short and is not brought to its end. Two rarer ones (a duplicate made just before the database is lost,
a notebook left without a page) have tests of their own in `LibraryRebuildTest`.

What it does not try: a power cut here takes back names, not the content of files or commits, since the
app syncs those before it relies on them; damaged page files; the pen, which has its own random tests in
the engine (section 14); the copy on this tablet and the server (sections 13 and 17).

The pen, the eraser, graphs, sliders, making room and selections have `LongDaysTest` in `…/feature/editor/graph/`:
40 steps at random in one and two windows on one notebook, on a new one and on the libraries of 1.0 and 1.2.3, taken back
and brought back step by step against what was there, with the app closed or ended in between. `MeanwhileTest`
beside it has one half in the middle of something (a held slider, an open graph, lines that go to a new
page, a text) while something happens to its page: deleted, moved, given another paper, written on in the other
half. What was on the page is there afterwards, once, in the app, after its end and in a backup, a text that is still
open included.

### When the app starts

`BetterNotesApp` and `LibrarySafety`: finish or take back an interrupted restore; copy the database
before a new version of the app opens it; read it, and replace it when it is broken; rebuild what it
misses; show the library, or keep it closed when that did not work. Then, in the
background and one after the other (`settleLeftovers`, `afterStart`): what is left of copies and
deletions of notebooks that were cut short goes; what the logs have goes into the
page files, lines that were between two pages are on one of them again (`HalfwayLines`), interrupted
deletions are finished (`TrashStore.settle`), recordings nobody stopped are completed, lost pages are looked for, the descriptions begin to follow the database, and, once the app is
on the screen, the library check looks at the result. Each step relies on
the one before: a log is on its page before anybody compares files, and what belongs into the trash is
there before anybody looks for lost pages.

### One thing after the other

After the app was left there is a lot to do and little time: the system may stop the process, and the
battery is the user's. `app/Upkeep.kt` is the one owner of this time.

1. **At once:** pages that are only in memory are saved, the library is described. From here on
   nothing can be lost by the end of the process. Nothing decides about this, and nothing puts it off.
2. **Queued with the system** (WorkManager), before anything that takes a while: whatever is to be done
   later, see below.
3. **Directly after it:** the widgets on the home screen, which only read what is saved and described
   by now, the copy of the database, once a day of use, and the age of the libraries kept from before a
   restore.

The rest is a list of six jobs. `UpkeepRules.next(state, power, network, now)` is a pure function that says
which one is done now, and `Upkeep.carryOut` does one after the other until it says none:

| | Job | On the charger | On battery, at the latest |
| --- | --- | --- | --- |
| 1 | check and copy of the database | the day it is used | the same |
| 2 | copy on this tablet, with the weekly check of its archives | 3 minutes after a change | a day after the last (normally an hour) |
| 3 | backup to a server | at once | five minutes after the last, a large notebook an hour after it was sent |
| 4 | backup into a folder | 18 hours after the last | a day after the last |
| 5 | handwriting from earlier that nobody has read yet | at once | not; a search reads what it needs |
| 6 | reading every file | 18 hours after the last time | a week after the last time |

The system starts it four ways, each queued once: `upkeep-due` when something can wait no longer and the
battery is not low, `upkeep-charging` on the charger, `server-backup` when there is a network, and
`folder-backup` when the last backup into the folder is a day old. The last two do not wait for a better
battery: what they do takes the library off a tablet that may be switched off next. There is no
timer: when nothing changed, nothing is queued. "On the charger" does not mean "and not in use", because a
tablet that is read on every evening would never have its turn. Work that version 1.2.1 or an earlier one
queued is still understood (`EarlierWorkers.kt`; `proguard-rules.pro` keeps the names), and makes room for
work with these times when the app is left first. So does an attempt that waits for a clock that was put
back since.

- **One at a time** (`Upkeep.inTurn`): the copy of the database, the copy on the tablet, the backup into
  a folder, the making of archives for a server, the handwriting from earlier and the reading of every
  file never run at the same time, whoever started them. Uploading is outside of it, since a slow net
  must not hold up the rest.
- **The user comes first.** Everything but the backup to a server stops when the app is on the screen
  again and is queued anew when it is left; a backup into a folder goes on when the last one is more than
  a day and a half old, or a tablet that is never left alone for long would never have one. Nothing but
  these two starts while the app is open or a lesson is recorded. What does go on while the app is open
  packs, hashes and verifies nothing until the pen has rested for two seconds (`Upkeep.letThePenGoFirst`, asked
  before every 64 KB); it lets go of the library meanwhile, so that what is being written is described
  as ever.
- **Stopped at any moment**, by the user, the system or the end of the process, a job goes on from there: a
  notebook that is in the copy, on the server or read stays so. The next process first brings a restore
  that was cut short to its end (section 4), then looks at the library and goes on.
- **Reading every file** (`LibraryVerifier`): one notebook after the other, only what nobody has read
  for 8 hours (on battery a week), so that the copies of the next day read nothing but what changed. The
  library check follows and tells what was found.

*Tests:* `UpkeepRulesTest` (what, when and in which order), `UpkeepWorkTest` (days of a tablet; stopped
at every single step), `UpkeepSafetyTest` (no saving makes a copy older than it says here; a clock that was
wrong once), `SchoolDayTest.a_day` (the whole app from half past seven to half past seven: in
the morning the server and the copy have everything), `PenFirstTest`, `UpkeepQueueTest`,
`UpkeepBudgetTest`, `LibraryVerifierTest`, `UpkeepTest`.

### When storage runs low

The parts give way in one order (`StorageOrder`), and after every step it is asked whether there is
enough, so nothing goes that would not have had to:

1. pictures of pages, and shared exports older than an hour;
2. earlier states, the oldest first, never those of a page that cannot be read;
3. older copies of the database; the newest stays;
4. the 4 MB that were put aside, only when the library cannot be opened or ink cannot be saved;
5. older versions in the copy on this tablet, the oldest first; the current one of a notebook stays.

This happens before the database is opened with less than 8 MB free, when a page cannot be saved
(until 100 MB are free), and once a day before the database is copied. **Never in this list:** page
files, their logs and previous generations, the trash, a library kept from before a restore, the
newest copy of anything. Each of them can be the only copy there is; when nothing else is left, the
user is told that the tablet is full. *Tests:* `StorageOrderTest`,
`DatabaseCopiesTest.aFullTabletMakesRoomAndTouchesNoNote`, `TabletCopySafetyTest`.
