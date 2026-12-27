package app.aaps.pump.insight.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

const val DATABASE_INSIGHT_BOLUS_IDS = "insightBolusIDs"
const val DATABASE_INSIGHT_PUMP_IDS = "insightPumpIDs"
const val DATABASE_INSIGHT_HISTORY_OFFSETS = "insightHistoryOffsets"

@Database(
    entities = [InsightBolusID::class, InsightHistoryOffset::class, InsightPumpID::class],
    exportSchema = true,
    version = InsightDatabase.VERSION
)
@TypeConverters(Converters::class)
abstract class InsightDatabase : RoomDatabase() {

    abstract fun insightDatabaseDao(): InsightDatabaseDao

    companion object {

        const val VERSION = 2

        fun build(context: Context) =
            Room.databaseBuilder(
                context.applicationContext,
                InsightDatabase::class.java,
                "insight_database.db"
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
