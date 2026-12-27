package app.aaps.pump.equil.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

const val TABLE_EQUIL_HISTORY_PUMP = "equilHistoryPump"
const val TABLE_EQUIL_HISTORY_RECORD = "equilHistoryRecord"

@Database(
    entities = [EquilHistoryPump::class, EquilHistoryRecord::class],
    exportSchema = true,
    version = EquilHistoryDatabase.VERSION
)
@TypeConverters(Converters::class)
abstract class EquilHistoryDatabase : RoomDatabase() {

    abstract fun historyRecordDao(): EquilHistoryRecordDao
    abstract fun historyPumpDao(): EquilHistoryPumpDao

    companion object {

        const val VERSION = 11
        fun build(context: Context) =
            Room.databaseBuilder(context.applicationContext, EquilHistoryDatabase::class.java, "equil_database.db")
                // This database has no migration at all, so every OLDER version still has to be
                // recreated - that is what the list holds. What it no longer allows is the other
                // direction: a file written by a NEWER build used to be recreated in silence, so
                // going back to an older build lost the history without a word. Room now refuses
                // to open it, which is visible and undone by reinstalling the newer build.
                .fallbackToDestructiveMigrationFrom(false, *(1 until VERSION).toList().toIntArray())
                .build()
    }
}
