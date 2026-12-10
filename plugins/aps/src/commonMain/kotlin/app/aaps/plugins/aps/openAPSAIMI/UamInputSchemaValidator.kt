package app.aaps.plugins.aps.openAPSAIMI

internal object UamInputSchemaValidator {

    fun mismatchReason(expectedCount: Int, actualCount: Int): String =
        "⚠ UAM input schema mismatch: expected $expectedCount features, got $actualCount"
}
