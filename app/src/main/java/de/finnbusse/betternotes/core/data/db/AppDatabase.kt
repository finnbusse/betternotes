package de.finnbusse.betternotes.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        FolderEntity::class,
        DocumentEntity::class,
        PageEntity::class,
        TagEntity::class,
        DocumentTagCrossRef::class,
        OpenTabEntity::class,
        RecordingEntity::class,
        SearchIndexEntity::class,
        PageIndexStateEntity::class,
    ],
    version = AppDatabase.VERSION,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao
    abstract fun documentDao(): DocumentDao
    abstract fun pageDao(): PageDao
    abstract fun tagDao(): TagDao
    abstract fun tabDao(): TabDao
    abstract fun recordingDao(): RecordingDao
    abstract fun searchDao(): SearchDao
    abstract fun safetyDao(): SafetyDao

    companion object {
        const val NAME = "betternotes.db"

        /**
         * Schema version. Raising it needs a tested `Migration` for every released version and a
         * golden library of the release before (`docs/ARCHITECTURE.md`, "Database schema changes").
         */
        const val VERSION = 1

        /**
         * Opens the library database. There is deliberately no destructive fallback: a database
         * this version cannot migrate (a newer one) makes opening fail and stays untouched.
         *
         * Before a database of an older schema is opened it is copied ([DatabaseSafety]); a
         * database SQLite finds corrupt is copied before it is replaced; [beforeReplaced] and
         * [onDamaged] are told.
         *
         * @throws java.io.IOException when the copy before an upgrade could not be made.
         */
        fun create(context: Context, beforeReplaced: () -> Unit = {}, onDamaged: (copy: java.io.File?) -> Unit = {}): AppDatabase {
            DatabaseSafety.copyBeforeUpgrade(context, NAME, VERSION)
            return Room.databaseBuilder(context, AppDatabase::class.java, NAME)
                .openHelperFactory(DatabaseSafety.OpenHelperFactory(onDamaged, beforeReplaced = beforeReplaced))
                .build()
        }

        fun inMemory(context: Context): AppDatabase =
            Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }
}
