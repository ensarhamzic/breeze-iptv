package io.github.ensarhamzic.breeze.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [Playlist::class, Item::class, Category::class, Episode::class], version = 1)
abstract class BreezeDb : RoomDatabase() {
    abstract fun catalogDao(): CatalogDao
}
