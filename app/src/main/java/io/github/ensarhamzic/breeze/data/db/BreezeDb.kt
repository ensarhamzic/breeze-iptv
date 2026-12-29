package io.github.ensarhamzic.breeze.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        Playlist::class, Item::class, Category::class, Episode::class, Programme::class,
        StagedItem::class, StagedCategory::class, StagedEpisode::class, StagedProgramme::class,
    ],
    version = 4,
    // 2: the staging tables and Playlist.guideUrl.
    // 3: the TV guide.
    // 4: Playlist.triedAt and guideTriedAt.
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4),
    ],
)
abstract class BreezeDb : RoomDatabase() {
    abstract fun catalogDao(): CatalogDao

    abstract fun guideDao(): GuideDao

    abstract fun stagingDao(): StagingDao
}

/** Opens the database so that reading goes on while a refresh writes. */
fun openBreezeDb(context: Context, name: String): BreezeDb =
    Room.databaseBuilder(context, BreezeDb::class.java, name)
        // Otherwise Room picks a mode in which writing blocks reading on phones with little memory.
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .build()
