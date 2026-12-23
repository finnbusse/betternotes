# Data safety

What BetterNotes guarantees about the user's notes, what enforces each guarantee and which test
proves it. Written for version 1.2; keep it true when you change anything that writes to disk.

The rule behind everything here: **a note that was saved once is never lost, damaged or replaced
by something emptier**, whatever happens (crash, update, full storage, damaged file, a new
feature). Where that cannot be guaranteed, this document says so in section 12.

Tests named below live in
`engine/crates/bn-core/src/storage_tests.rs` (Rust),
`app/src/test/java/de/finnbusse/betternotes/core/data/DataSafetyTest.kt`,
`…/core/data/db/DatabaseSafetyTest.kt`, `…/core/engine/PageStoreTest.kt` and
`…/UpgradeTest.kt`; those about backups in `…/feature/settings/`; those of section 14 in
`…/core/data/` and `…/feature/editor/`.

## 1. Where the notes are

| What | Where | Written by | Lost = |
| --- | --- | --- | --- |
| Page content (ink, text, image placement) | `files/docs/<doc>/pages/<page>.bnp` | engine (`storage.rs`) through `PageStore` | the page |
| Previous generation of a page | `…/<page>.bnp.prev` | engine, on every save | nothing (safety net) |
| Damaged page files that were set aside | `…/<page>.bnp.damaged-<unix ms>` | engine | nothing (kept for a repair) |
| A save in progress | `…/<page>.bnp.tmp-<pid>-<n>` | engine | nothing |
| Library: folders, documents, page list, tags, tabs, recordings, search index | `databases/betternotes.db` (Room, WAL) | repositories | the structure of the library |
| Images and imported PDF files | `files/docs/<doc>/assets/` | canvas, PDF importer | the image / PDF background |
| Recordings | `files/docs/<doc>/audio/` | audio | the recording |
| Stickers | `files/stickers/` | chrome | the sticker |
| Deleted pages and recordings | `files/trash/<doc>/<id>/` | `TrashStore` | what was deleted in the last 30 days |
| Earlier states of pages | `files/earlier/<doc>/<page>/` | `EarlierStates` | nothing (copies) |
| Settings and tool state | `files/datastore/settings.preferences_pb` | `SettingsRepository` | a few choices |
| Thumbnails, shared exports | `cache/thumbs/`, `cache/exports/` | re-creatable | nothing |
| Database safety copies | `no_backup/db-safety/` | `DatabaseSafety` | nothing (safety net) |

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

### Saving (`storage::save`)

1. The new content is written to a temporary file next to the page file and synced. Storage
   full: the save fails here and nothing else has happened.
2. The current page file is read and verified. Intact: it is copied to `<page>.bnp.prev`
   (best effort). Not verifiable: it is renamed to `<page>.bnp.damaged-<time>`, and if that
   fails the save fails. Written by a newer format version: the save fails; such a file is
   never replaced.
3. The temporary file is renamed over the page file and the directory is synced.

At every instant the page file is either the complete old or the complete new file.
*Tests:* `a_save_interrupted_at_any_point_leaves_a_complete_page_file`,
`every_save_keeps_the_file_it_replaces`, `a_save_never_overwrites_a_file_it_cannot_verify`,
`a_failed_save_loses_nothing_and_can_be_repeated`.

The previous generation is a copy, not a hard link (Android forbids hard links to apps) and not
a rename (the page file must never be absent). It is the state before the *last save*, so it
protects against a damaged file, not against a mistake the user made minutes ago; that is what
undo and backups are for.

### Opening (`storage::open`) and what the user sees

| On disk | Page opens as | Disk afterwards |
| --- | --- | --- |
| Intact page file, or none at all (page never written) | normal (`PageHealth.OK`) | unchanged |
| Page file damaged or gone, previous generation intact | previous generation, writable (`RESTORED`) | damaged file renamed to `.damaged-<time>`, page file rewritten from the previous generation |
| Page file damaged, no readable previous generation | empty and **read-only** (`DAMAGED`) | unchanged |
| Page file written by a newer version, or intact but with content this version does not understand | empty and **read-only** (`NEWER_VERSION`) | unchanged |
| I/O error while reading | opening fails with an error | unchanged |

- An unreadable page is never an empty page that can be written on: the engine itself ignores
  every change to a read-only page and never saves it, whatever the caller does.
  `PageStore.acquire` throws `PageUnreadableException` unless the caller asks for the read-only
  page (`allowReadOnly = true`), so code that does not know about damage (export, thumbnails,
  indexer) treats it as "could not be opened" instead of exporting or indexing an empty page.
- A damaged file is never deleted and never overwritten. The only way to write on a `DAMAGED`
  page again is the user's explicit decision (`PageStore.resetDamagedPage`); even then the
  files are only renamed to `.damaged-<time>`.
- *Tests:* `a_damaged_page_file_is_set_aside_and_the_previous_generation_takes_over`,
  `a_missing_page_file_is_restored_from_the_previous_generation`,
  `an_unreadable_page_opens_read_only_and_nothing_on_disk_changes`,
  `a_missing_page_file_with_an_unreadable_previous_generation_is_not_an_empty_page`,
  `giving_up_on_a_damaged_page_keeps_its_files`,
  `a_file_of_a_newer_engine_is_read_only_and_never_replaced`;
  `DataSafetyTest.aDamagedPageFileIsReplacedByItsPreviousGenerationAndKept`,
  `…anUnreadablePageIsNeverAnEmptyWritablePageAndItsFileIsNeverOverwritten`,
  `…aPageOfANewerAppVersionIsReadOnlyAndCannotBeStartedOver`.

## 3. Nothing in memory is lost silently

### When pages are written

- `PageStore.SAVE_DEBOUNCE_MS` (1.2 s) after the last change of a page, and at the latest
  `PageStore.SAVE_MAX_WAIT_MS` (5 s) after a change was made, even while the user keeps writing
  without a pause. *Test:* `PageStoreTest.changesThatKeepComingDoNotPutTheSaveOffForEver`.
- At once (`PageStore.flushAll`) when: an activity stops (`MainActivity.onStop`, the editor's
  `ON_STOP`, which also commits a text box that is being edited), the system reports low memory
  or that the app left the screen (`BetterNotesApp.onTrimMemory` / `onLowMemory`), before a
  document is duplicated, moved to the trash, exported, backed up or restored over, and when a
  document is opened in a second window.
- When the last user of a page lets go of it (`PageStore.release`).

`flushAll()` returns `true` only when everything that was in memory is on disk, including pages
that were released a moment earlier. *Test:*
`PageStoreTest.flushAllWaitsForAPageThatWasReleasedAMomentAgo`.

### What a killed process loses (`kill -9`, crash, battery pulled)

Exactly this, and nothing older:

- on each open page, the changes of the last **5 seconds plus the time one save takes** at
  most; after the pen has rested for 1.2 seconds, nothing;
- a stroke that is still being drawn (it reaches the page at pen-up);
- text in a text box that is still open for editing, back to the moment the box was opened
  (the editor hands it to the engine when the box is left or the app goes to the background).

A save that was running when the process died leaves the previous complete page file (and
perhaps a `.tmp-` file, removed by the next save of that page). After power loss the same
holds as far as the device honours `fsync`: file content and the rename are synced.

### When saving fails (storage full, I/O error)

- The page stays dirty in memory; nothing on disk is touched.
- Saving is repeated after 2 s, 5 s, 15 s, 30 s, 60 s and then every 60 s for as long as the
  process lives, also after the editor was closed: a page whose save fails is kept open in the
  engine instead of being closed with unsaved ink. Every `flushAll` tries as well.
- The user is told once per episode (`IntegrityEvent.SaveFailing`, `PageStore.saveFailed`) and
  again when the page is safe (`IntegrityEvent.SaveRecovered`).
- Duplicating a page or document whose latest changes are not on disk is refused (returns
  null) instead of producing a copy that silently misses them.
- *Tests:* `DataSafetyTest.aSaveThatFailsKeepsTheInkInMemoryIsReportedAndSucceedsLater`,
  `PageStoreTest.aFailedSaveIsReportedAndTheUnsavedPageIsNotClosed`,
  `PageStoreTest.aFailedSaveOfAnOpenPageIsRetriedUntilItSucceedsWithoutAnotherChange`.

What is still lost: if the process dies while saving keeps failing, the unsaved changes of that
episode die with it. The user was told before.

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
  empty. Before that happens the file is copied to `no_backup/db-safety/damaged-<date>/`, and
  `IntegrityEvent.DatabaseReplaced` is reported. The page files of all documents stay where
  they are (the library check lists them as folders without a document); restoring a backup
  brings the library back. *Test:* `…aCorruptDatabaseIsCopiedBeforeTheFrameworkReplacesIt`.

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
- **Files are on disk before the rows that need them:** duplicated, moved and restored pages and
  imported PDFs, and a notebook that comes back from the server as a copy, are synced with their
  folders before the transaction (`DurableFiles`).
- *Tests:* `CommitDurabilityTest` (every commit is synced, also after a restart; a commit that may
  be lost is not called durable; files stay while their deletion could be undone).

### Database and files together

Rows and files cannot change in one atomic step, so every operation is ordered so that an
interruption leaves something harmless:

| Operation | Order | Interrupted in between |
| --- | --- | --- |
| New page / document | row first; the file appears with the first save | a page without a file is an empty page |
| Save | file first, then `modifiedAt`/thumbnail version of the row | content is safe; the thumbnail refreshes with the next save |
| Delete document for good | rows first (one transaction), files once that is on disk | files without rows: invisible, kept, counted by the library check |
| Delete page / recording | its description in the trash (synced), then the row, then the files are renamed into the trash once that is on disk | `TrashStore.settle` at the next start: with a row it was not deleted, without one the files follow into the trash |
| Put a page / recording back | the files are renamed into the notebook, then the row, then the description goes once that is on disk | the same the other way round (section 14) |
| Duplicate | files first, rows afterwards (one transaction) | files without rows, as above |
| Move pages to another notebook | files copied to the target first; one transaction inserts the target rows and deletes the source rows; source files removed once that is on disk | before the commit: pages stay in the source, copied files are removed; after it: stale source files without rows, as above |
| Paste of images into another notebook | image files copied to the target first (synced), then the elements are pasted | an image file nobody uses |
| PDF import | PDF copied to a temporary file and read; then the document row, the file renamed into `assets/`, the page rows | a document without pages or an unused PDF file; the importer removes its half-made document when it fails while the app runs |
| Restore of a backup | unpack and validate in `files/restore-staging`, journal, swap folders by rename, replace tables in one transaction, delete the previous files; each step is on disk before the next | `BackupManager.recoverInterruptedRestore` finishes or rolls back at the next start |

A restore that is finished at the next start does everything the restore itself would have done:
it repeats renames a power cut took back, and tells the server backup that the library was
replaced, so notebooks missing from it are not taken for deleted ones. Until the new tables are on
disk (or the previous files back in place) the journal and the previous files stay, and another
restore is refused. The journal also stays until the server backup's note about the restore is on
disk. While there is a journal the library may be between two states: whoever backs it up brings
the restore to its end first, waiting for others who are busy with the library
(`BackupManager.recoverInterruptedRestore`, `settleRestore`), and backs up nothing if that fails.
That matters because the system may start the process for a waiting server backup before the user
opens the app. *Tests:* `BackupIntegrityTest.aRestoreFinishedAtTheNextStartTellsTheServerBackup`,
`…theRestoreIsNotOverUntilTheServerBackupKnowsOfIt`,
`…renamesAPowerCutTookBackAreRepeatedAtTheNextStart`,
`…thePreviousFilesStayWhileTheRestoredTablesCouldStillBeLost`,
`BackupManagerTest.recoveryIsNotSkippedBecauseSomebodyElseIsBusyWithTheLibrary`,
`AutoBackupTest.aLibraryInTheMiddleOfARestoreIsNotBackedUp`.

### Library check at start-up (`LibraryCheck`, `AppContainer.libraryCheck`)

Once per process, in the background, after restore recovery: every page file gets a header and
size test; files changed in the last 14 days (300 at most) are read and verified completely.
It also looks for PDF files and recordings the database refers to and that are gone, for folders
and page files without rows, and for pages without any file although the search index still holds
what was typed or written on them (`missingPages`). **It reports and never repairs or deletes**
(`IntegrityReport`, `IntegrityEvent.LibraryCheck`, `IntegrityEvent.StorageLow` below 50 MB).
*Tests:* `DataSafetyTest.theLibraryCheckReportsWhatIsWrongAndChangesNothing`,
`…aWrittenPageWhoseFileIsGoneIsNotPassedOverSilently`, `…aHealthyLibraryPassesTheCheckSilently`.

## 5. Other files

- **Settings.** DataStore writes a new file and renames it. A settings file that cannot be
  parsed is replaced by the defaults instead of failing every read from then on; settings are
  not notes. *Test:* `DatabaseSafetyTest.aSettingsFileThatCannotBeParsedFallsBackToTheDefaults`.
- **Thumbnails** are written to a temporary file and renamed; they are a cache and are rebuilt.
- **Images, stickers, recordings** are written directly by their features (section 12).

## 6. Trash

- Moving a document to the trash changes one column (`trashedAt`) and closes its tab. No file
  and no row is deleted; restoring it sets the column back.
- Deleted pages and recordings lie in the same trash, see section 14.
- **Deletion is final in exactly these cases:** the user chooses "delete for ever" on something in
  the trash, the user empties the trash, and the automatic clean-up of the library screen, which
  removes what has been in the trash for more than 30 days (`LibraryLogic.TRASH_RETENTION_DAYS`)
  each time the library opens. A failed PDF import also removes the half-made document it created
  itself. Section 14 lists what one tap can take away and how it comes back.
- **The 30 days are counted by what the device can prove**, not by its date (`RetentionClock`,
  state in `files/trash/clock.json`): while the tablet is on, its uptime counts, whatever the date
  does; across a restart the difference of the dates counts, but three days at most (or the uptime
  since). A date set to next year empties nothing. Of the time before its first look the clock
  knows nothing: after the update to 1.2, after a restore and without the file, everything in the
  trash has its full 30 days again. The error is always on the side of keeping. *Tests:*
  `RetentionClockTest`, `LibraryViewModelTest.theFirstLookAtTheTrashDeletesNothing`.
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
| Page files | old or new complete file; loss window of section 3 | same, as far as `fsync` holds | save fails, page stays in memory, retried, user told | restored from previous generation or read-only; file kept | format 1 read for ever; `UpgradeTest` | page files of 1.0/1.1 archives open (`UpgradeTest`) |
| Database | transaction all or nothing | same; a commit that returned is on disk | the write fails, the transaction rolls back | copied, then replaced empty; user told | copy before migration; no destructive fallback | tables replaced in one transaction; archives of a newer schema are refused |
| Assets, recordings, stickers | section 12 | section 12 | the feature reports the failure | missing ones are found by the library check | untouched (hashes compared in `UpgradeTest`) | replaced with the archive's files |
| Thumbnails | rebuilt | rebuilt | rebuilt later | rebuilt | rebuilt | cleared and rebuilt |
| Settings | old or new file | same | write fails, old file stays | defaults | unknown fields ignored, missing ones default | replaced with the archive's settings |
| Import | section 4 table | same | importer removes its half-made document | unreadable PDF is refused before anything is created | n/a | n/a |
| Backup export | incomplete archive at the destination, refused by a restore; library untouched | same | export reports failure | the rest is written; the result names the notebook | n/a | n/a |
| Restore | finished or rolled back at next start | same | rolled back, old library stays | damaged or cut-off archive refused before anything is swapped | n/a | replaces the whole library with the archive's state |
| Trash (notebooks) | one-column change, atomic | same | nothing changes | n/a | untouched | as in the archive |
| Trash (pages, recordings) | finished at the next start; the page is in the notebook or in the trash, never in neither | same | the page is not deleted, the user is told | kept with all its files | 1.0 and 1.1 had none | as in the archive; empty for archives before 1.2 |
| Earlier states | a cut-short copy is never taken for a state | same | none is kept, the save itself goes first; old ones make room | not offered; the page itself is untouched | 1.0 and 1.1 had none | stay on the device |

## 8. Updates and old versions

- **Updating to 1.2.** Nothing is converted. 1.2 reads the page files, database (schema 1) and
  settings of 1.0 and 1.1 as they are. `UpgradeTest` (release gate) starts the current app on
  the app data those versions wrote and compares every document, page, element count, text,
  tag, folder, trash entry, tab, recording, search result, setting and file with what the old
  version saw; pages are rendered, written on, saved and read back.
- **What 1.2 adds on disk:** `.prev`, `.damaged-<time>` and `.tmp-` files next to page files,
  and `no_backup/db-safety/`, `files/trash/` and `files/earlier/`. Page files themselves are
  byte-compatible; those in the two folders are ordinary page files, too.
- **1.0 or 1.1 on data written by 1.2** (a backup of 1.2 restored into an old version, or an
  old APK installed over kept data): they read 1.2's page files normally and ignore the extra
  files. Verified in their sources: a page file they cannot read (unknown brush, higher format
  version) makes `pageOpen` fail, the editor shows "This page could not be opened" and never
  writes it; they do not open unreadable files as empty pages. They know no previous
  generation: a page 1.2 would restore from `.prev` is "could not be opened" for them. A page
  on which the user chose to start over in 1.2 is an ordinary empty page for them too. Old
  versions delete only `<page>.bnp` when a page is deleted; the extra files stay until the
  document is deleted. `files/trash/` and `files/earlier/` do not exist for them: they never look
  there, their backups leave both out, and a restore of a 1.2 backup unpacks `files/trash/…` into
  its staging folder, takes `docs` and `stickers` from there and deletes the rest. The library is
  whole, the deleted pages in that backup are only offered by 1.2.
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
| Uninstall without keeping data, or "clear storage" | **gone**; only an in-app backup brings them back | back from the cloud backup when it is switched on |
| Move to a new device, Android 12 or newer | transferred (`data_extraction_rules.xml`, device transfer: all files and the database) | transferred |
| Move to a new device, Android 11 or older | **not transferred** (the old rules carry what the cloud backup carries); use the in-app backup | transferred |
| Google cloud backup and restore | **not included** (25 MB quota; a database without its files would restore broken documents) | included |
| Factory reset, lost or broken device | **gone** unless an in-app backup lies somewhere else (Settings › Backup, automatic backups into a chosen folder) | back from the cloud backup when it is switched on |

Database safety copies and thumbnails are in no backup and no transfer.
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
| `SaveFailing(docId, pageId, storageFull)` | saving fails; content is kept in memory and retried |
| `SaveRecovered(docId, pageId)` | that page is on disk now |
| `StorageLow(freeBytes)` | less than 50 MB free |
| `DatabaseReplaced` | the database was unreadable; a copy was kept, the library starts empty |
| `LibraryCheck(report)` | the start-up check found damaged pages or missing files |

## 11. Golden libraries (release gate)

`app/src/test/resources/golden/<version>/` holds a small real library (below 500 KB) written by
that version's own code: `databases/`, `files/` (docs, stickers, datastore), the backup archive
that version exported (`backup.zip`) and `expected.json`, what that version saw in its own
library. The folders for 1.0 (`ffa6a4e`) and 1.1 (`65be446`) were produced by checking out the
release in a temporary worktree and running a throw-away test there that built the library
through that version's repositories, engine, PDF importer and `BackupManager`.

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
before the version under development is missing.

## 12. Known gaps

Plain statements of what is not guaranteed today.

- **Both generations damaged.** If a page file and its previous generation are unreadable, the
  page is lost for the app (the files are kept). Only a backup helps.
- **A bit flip in the version field** of a page file makes the file look "newer" instead of
  "damaged"; it is then read-only and not restored from its previous generation
  automatically. Nothing is lost, but the user is told to update.
- **An I/O error while reading** a page file makes opening fail (the editor shows that the page
  could not be opened); it is not treated as damage because it may pass.
- **The previous generation is best effort on full storage:** if the copy fails, the save still
  goes on and `.prev` stays one generation older.
- **Set-aside files are never cleaned up.** `.damaged-<time>` files and folders without a
  document row stay until the document is deleted. They are counted by the library check;
  there is no screen to inspect or remove them.
- **Ink that a move cannot carry along stays behind.** If a page's newest changes cannot be
  saved or copied right after a move was committed (`PageRepository.transferPages`), the moved
  page has the state saved just before the move. The changes are not dropped: the page stays in
  memory and its save is retried into its old file, which is kept under the old page id in the
  source notebook's folder; the user is told (`IntegrityEvent.MovedPageKeptBehind`). That file
  has no row, so the library check counts it as an orphan page file; there is no screen to bring
  it back, and it stays until the source notebook is deleted. *Test:*
  `PageTransferTest.inkThatCannotBeSavedAfterTheMoveIsKeptAndReported`.
- **A page that lost its files without a trace.** A page row without any file is an empty page,
  because nobody wrote on it yet. The library check tells the difference only while the search
  index knows text of that page: not before it was indexed, not for drawings without words, not
  for handwriting without the recognition model. The database has no column that says "this page
  had ink"; adding one would change the schema. The page itself opens empty and can be written on;
  the notice is the one of the library check.
- **An unreadable database starts the app with an empty library.** The pages are still on disk
  and a copy of the database is kept, but there is no built-in way to rebuild the library from
  them; the user needs a backup.
- **Image, sticker and recording files are written in place** by their features, without a
  temporary file and sync. Power loss right after inserting an image can leave an empty image
  file while the page refers to it. A recording that is running when the process dies may
  leave an audio file without an entry.
- **Text in a text box that is being edited** is only as safe as the editor makes it (section 3).
- **Deleted for ever is for ever.** "Delete for ever", "empty trash" and the end of the 30 days
  delete the files. Only a backup helps then.
- **What earlier states do not hold.** A state is what a save replaced: ink of the last seconds
  before a page is cleared was never in a file on its own and is only in the undo of the editor. A
  page that is rewritten for hours has a state every 20 minutes, not every change. With less than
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
- **The trash of notebooks that are gone for good** is in the file and folder backups, not in the
  server backup, which keeps one archive per notebook.
- **Restoring a backup replaces the whole library**, trash included. What was newer than the
  archive is gone once the restore has finished; no copy of the replaced library is kept. (Earlier
  states of pages that are in both libraries stay.)
- **The backup archive** (folder and server backup, `BackupFiles`) leaves out `.tmp-` and
  `.part` leftovers and set-aside `.damaged-` files, and carries `.prev` only for a page whose
  file is not readable. A file the storage does not give back stops neither the file export nor the
  automatic folder backup: the previous generation of the page is taken if it is good, otherwise
  an empty page file goes in, which a restore shows as a damaged page and not as an empty one;
  other files are left out. The result dialog and the rows in Settings name the notebooks, and the
  newest automatic backup that lacks nothing is kept beyond the usual three. The server backup
  treats such files the same way (section 13). When a save is failing, the file export still
  writes the last saved state of that page and says so in its result dialog; the server backup
  uploads the last saved state, names the document in its status line and tries again. The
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
  merged: this device's are current, the others stay on the server for 30 days without being
  offered. Its notebooks come back at the top level.
- **Silent damage in an unchanged notebook** is noticed by the server backup within a day of
  use, not in the same sync. The server's copy is not affected.

## 13. Server backup

(What is in the trash of a notebook is part of the notebook's archive, see section 14.)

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
  even if the other device's clock is ahead.
- **Kept versions** stay for 30 days of the server's clock (its `Date` header), whatever is
  uploaded meanwhile; without a server time nothing expires. The restore sheet offers them all.
- **Damaged pages.** A page that cannot be read and has no intact previous generation does not
  hold its notebook back: it is archived as it is (as an empty file when it cannot be read at
  all, so that it is never mistaken for an empty page), and the archive that still holds the good
  page is kept until the notebook is whole again; only then do its 30 days start. Any other file
  of the library that cannot be read, or whose bytes changed although its size and time did not,
  counts the same. The status line names the notebook.
- **Missing notebooks.** A notebook that is gone here is marked deleted only when the server's
  entry is exactly the version this device had, and stays restorable for 30 days. Notebooks that
  were in the trash need no question; many others at once (more than half, or ten) do. Until the
  user answers they stay as they are, and everything else is backed up.
- **A lost index.** When `index.json` is missing or unreadable although the folder holds archives
  of this app (or this device wrote an index there), nothing is changed and the user is told. On
  request the index is made again from the archives: each one tells in its first kilobytes which
  notebook it holds; the newest version is current, all others are kept for 30 days. An
  unreadable index file is set aside, not overwritten. Restoring works without an index too.
  Archives nobody names (another device's unfinished sync) are taken into the index as well.
- **A restore meanwhile** (`SyncState.libraryGeneration`): a sync that was planned from the old
  library writes no index and is tried again. A restore that was cut short is finished or taken
  back before a sync looks at the library (section 4).
- **Bringing notebooks back.** Every archive is checked for being complete (section 12) before
  anything of it reaches the library, the whole library or a single notebook as a copy.
- **Reading.** `LibraryScan` remembers hash and check of every file by size and time for a day.
  An unchanged notebook is not read at all; after one stroke a sync reads the page that changed
  and, for the archive, the files of that notebook. Once a day every file is read and verified
  again, because failing flash changes neither size nor time. Whatever goes into an archive is
  compared with what was seen, so damage in a changed notebook is found at once.

*Tests:* `ServerMergeTest` (the rules, and random turns of two devices with wrong clocks),
`ServerBackupSafetyTest` (each point above against a WebDAV server), `ServerBackupTest` (a sync cut
short at any request).

## 14. What can be taken back

Nobody notices at once that the wrong page is gone. So a mistake can be taken back right away with
one tap, and later without knowing how.

### Deleted pages and recordings

`TrashStore`. A page that is deleted leaves the database and lies in a folder of its own, with all
the engine keeps for it, unchanged:

```
files/trash/<doc>/<page>/about.json     its row, its neighbours, its notebook as it was
files/trash/<doc>/<page>/search.json    its search index
files/trash/<doc>/<page>/<page>.bnp…    the page file, .prev, .damaged-…
files/trash/<doc>/<recording>/<name>    a recording
files/trash/<doc>/assets/<name>         images and PDFs of these, once the notebook itself is gone
files/trash/clock.json                  RetentionClock (section 6)
```

- **The row decides.** `about.json` is on the disk first, then the row goes in one transaction,
  and when that is on the disk the files are renamed, never copied. At every instant a page is in
  its notebook or in the trash; `TrashStore.settle` finishes at the next start what was cut short,
  in the direction the row says. *Tests:* `DeletedPagesTest.aDeletionCutShortNeverLosesThePage`,
  `…aRestoreCutShortNeverLosesThePage`, `…aDeletionTheStorageLostBringsTheInkBack`.
- **What cannot be put back is not deleted.** If the newest ink or the description cannot be
  written (storage full), the page stays and the user is told. *Test:*
  `…aPageThatCannotBeDescribedStays`.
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
  a trace; the snackbar brings it back all the same.
- **How long, how much.** 30 days like notebooks. There is no limit by size and none by low
  storage: this is the only copy. The space counts in Settings › Storage.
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
  the clock), the server backup puts what was deleted from a notebook into its archive. A restore
  exchanges the trash together with the notebooks, in the same journal, and puts it back when it
  fails. A file in the trash that cannot be read does not make a backup "incomplete".
- **Earlier states: no.** They can be 300 MB that change with every lesson. They stay on the
  device, also through a restore: a page that is in both libraries keeps its states, so what was
  written after the backup can still be found.
- *Tests:* `BackupOfDeletedPagesTest`.

### What one tap can take away

Every place in the app where a tap or a gesture removes something the user made. "Asks" means a
dialog that says in plain words what will be gone.

| Tap or gesture | At once | Later |
| --- | --- | --- |
| Delete pages (panel, overview) | asks; "Rückgängig" | trash, 30 days |
| Erase, delete or cut a selection, clear by erasing | undo of the editor | earlier states |
| Undo, then write on (redo is gone) | | earlier states, if a save lay in between and much is gone |
| Remove page text | undo of the editor | earlier states; pages it gives back also in the trash |
| Paper of a page or of all pages, also its size | "Rückgängig"; ink outside a smaller page stays in the file | choose the old paper again |
| Go back to an earlier state | "Rückgängig", undo of the editor | the state before is an earlier state |
| Copy or move pages | "Rückgängig"; copies go into the trash | move them back |
| "Neu beginnen" on a damaged page | the unreadable file is kept as `.damaged-…` | earlier states |
| Delete a recording | asks; "Rückgängig" | trash, 30 days |
| Delete an own sticker | "Rückgängig"; the file goes when that has disappeared or the sheet is closed | pages that show it have their own copy |
| Delete a notebook | "Rückgängig" | trash, 30 days |
| Delete a folder | asks | its notebooks are in the trash; sub-folders are gone |
| Delete a tag | asks, with the number of notebooks | gone (the notebooks are not touched) |
| Delete for ever, empty the trash | asks | gone; a backup |
| Restore a backup | asks | the library before is gone, except earlier states |
| Remove a server, switch a backup off | what is on the server or in the folder stays | set it up again |
| Confirm that notebooks missing here were deleted (server backup) | the sentence above the button says how many and what it means | 30 days on the server |
| Remove the handwriting model | | loaded again; no notes in it |
| Cancel an import | only the document this import was making | import again |
