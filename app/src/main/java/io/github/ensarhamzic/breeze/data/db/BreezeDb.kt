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
        Favorite::class, HiddenCategory::class, Watch::class,
    ],
    version = 7,
    // 2: the staging tables and Playlist.guideUrl.
    // 3: the TV guide.
    // 4: Playlist.triedAt and guideTriedAt.
    // 5: favorites, hidden categories and what was watched; indexes for the lists.
    // 6: length and picture of episodes, the series in their key, and Watch.inContinue.
    // 7: catch-up: Item.archiveDays and archiveUrl, and Playlist.serverZone.
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7),
    ],
)
abstract class BreezeDb : RoomDatabase() {
    abstract fun catalogDao(): CatalogDao

    abstract fun libraryDao(): LibraryDao

    abstract fun guideDao(): GuideDao

    abstract fun stagingDao(): StagingDao
}

/** Opens the database so that reading goes on while a refresh writes. */
fun openBreezeDb(context: Context, name: String): BreezeDb =
    Room.databaseBuilder(context, BreezeDb::class.java, name)
        // Otherwise Room picks a mode in which writing blocks reading on phones with little memory.
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .build()
