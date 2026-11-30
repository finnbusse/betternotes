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
        FlashcardEntity::class,
        ReviewLogEntity::class,
        SearchIndexEntity::class,
        PageIndexStateEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao
    abstract fun documentDao(): DocumentDao
    abstract fun pageDao(): PageDao
    abstract fun tagDao(): TagDao
    abstract fun tabDao(): TabDao
    abstract fun recordingDao(): RecordingDao
    abstract fun flashcardDao(): FlashcardDao
    abstract fun searchDao(): SearchDao

    companion object {
        const val NAME = "betternotes.db"

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, NAME).build()

        fun inMemory(context: Context): AppDatabase =
            Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }
}
