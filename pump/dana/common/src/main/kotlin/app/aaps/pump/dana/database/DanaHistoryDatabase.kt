package app.aaps.pump.dana.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

const val TABLE_DANA_HISTORY = "danaHistory"

@Database(
    entities = [DanaHistoryRecord::class],
    exportSchema = true,
    version = DanaHistoryDatabase.VERSION
)
abstract class DanaHistoryDatabase : RoomDatabase() {

    abstract fun historyRecordDao(): DanaHistoryRecordDao

    companion object {

        const val VERSION = 1

        fun build(context: Context) =
            Room.databaseBuilder(
                context.applicationContext,
                DanaHistoryDatabase::class.java,
                "dana_database.db"
            )
                // This database has no migration at all, so every OLDER version still has to be
                // recreated - that is what the list holds. What it no longer allows is the other
                // direction: a file written by a NEWER build used to be recreated in silence, so
                // going back to an older build lost the history without a word. Room now refuses
                // to open it, which is visible and undone by reinstalling the newer build.
                .fallbackToDestructiveMigrationFrom(false, *(1 until VERSION).toList().toIntArray())
                .build()
    }
}
