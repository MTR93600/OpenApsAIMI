package app.aaps.database.transactions

import app.aaps.database.entities.PreferenceChange

/**
 * Writes one row of the preference history.
 *
 * The table existed with its entity, its DAO, a purge rule and a Nightscout reader, and nothing in
 * the whole repository ever inserted into it. On one device of 43 days it held 0 rows while
 * versionChanges held 55 and userEntry 8835, so the database was alive and this table alone was
 * never written. That made one question unanswerable: has a setting ever been moved off its
 * default? An audit of 26 settings in December 2026 had to answer "not recorded" for every one of
 * them, which reads like "never changed" and is not the same thing.
 *
 * A row means THE VALUE CHANGED, not "a person changed it". The loop writes preferences too - the
 * TPO session manager is one such writer - so a row can come from the engine. Telling the two apart
 * would need the writer to say who it is, which this does not add.
 */
class PreferenceChangeTransaction(
    private val timestamp: Long,
    private val key: String,
    private val value: String,
) : Transaction<Unit>() {

    override suspend fun run() {
        database.preferenceChangeDao.insert(
            PreferenceChange(timestamp = timestamp, key = key, value = value)
        )
    }
}
