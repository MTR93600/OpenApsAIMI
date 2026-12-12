// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import kotlin.test.assertIs

/** Synthetic models and evidence for the registry tests. No real data. */
internal object RegistryFixtures {

    const val T0 = 1_800_000_000_000L
    const val DAY = 24L * 60L * 60L * 1000L

    /** The synthetic bytes of model [id]: different per id. */
    fun bytesOf(id: String): ByteArray = "synthetic-model-$id".encodeToByteArray()

    /** A RESIDUAL challenger of the AIMI host (spec 7 D7-18): schema `aimi-uam-v1`, block fields 0. */
    fun aimiChallenger(
        id: String,
        run: String = "run-$id",
        blockMask: Int = 0,
        permille: Int = 0,
        schemaId: String = AimiUamFeatureSchemaV1.SCHEMA_ID,
        headMode: HeadMode = HeadMode.RESIDUAL,
    ): NewChallenger {
        val bytes = bytesOf(id)
        return NewChallenger(
            modelId = id,
            schemaId = schemaId,
            headMode = headMode,
            modelVersion = 1,
            formatVersion = 1,
            trainingRunId = run,
            datasetFingerprint = Sha256.fingerprint("corpus-$run".encodeToByteArray()),
            artifactSha256 = Sha256.fingerprint(bytes),
            artifactSizeBytes = bytes.size.toLong(),
            blockMask = blockMask,
            stepsMissingPermille = permille,
        )
    }

    fun residualChallenger(id: String): NewChallenger =
        aimiChallenger(id, schemaId = SmbFeatureSchemaV1.SCHEMA_ID)

    fun aimi(): ModelRegistry = ModelRegistry.empty(HostModelKind.HOST_AIMI)!!

    fun smb(): ModelRegistry = ModelRegistry.empty(HostModelKind.HOST_OPENAPS_SMB)!!

    /** Evidence that passes [ResidualPromotionRule] for a shadow that started at [shadowStart]. */
    fun goodEvidence(shadowStart: Long, days: Int = 14): ResidualShadowEvidence = ResidualShadowEvidence(
        fromMs = shadowStart,
        toMs = shadowStart + days * DAY,
        predictions = 4_000,
        modelMaeU = 0.20,
        constantMaeU = 0.25,
        modelRmseU = 0.24,
        constantRmseU = 0.30,
        hypo = HypoVetoSummary(hypoSetTicks = 12, vetoEvents = 0, maxExcessU = 0.01, worstTickMs = shadowStart + DAY),
        recordedAtMs = shadowStart + days * DAY,
    )

    fun applied(outcome: RegistryOutcome): RegistryOutcome.Applied = assertIs<RegistryOutcome.Applied>(outcome)

    fun refused(outcome: RegistryOutcome): RegistryOutcome.Refused = assertIs<RegistryOutcome.Refused>(outcome)

    fun add(r: ModelRegistry, id: String, now: Long): ModelRegistry =
        applied(RegistryMachine.addChallenger(r, aimiChallenger(id), now)).registry

    /** Adds [id], gives it good evidence, promotes it, activates it. Returns the registry at [start] + 14 days. */
    fun activate(r: ModelRegistry, id: String, start: Long): ModelRegistry {
        var reg = add(r, id, start)
        val end = start + 14 * DAY
        reg = applied(RegistryMachine.recordResidualShadowEvidence(reg, id, goodEvidence(start), end)).registry
        reg = applied(RegistryMachine.promoteToReady(reg, id, end)).registry
        val bytes = bytesOf(id)
        return applied(RegistryMachine.activateByUser(reg, id, Sha256.fingerprint(bytes), bytes.size.toLong(), end)).registry
    }
}

/** A [ModelFileStore] in memory, for tests. It can be told to fail writes, reads or folder lists. */
internal class InMemoryModelFileStore : ModelFileStore {

    val files = mutableMapOf<String, ByteArray>()
    var failWrites = false
    var failReads = false
    var failList = false

    override fun read(path: String): StoreRead<ByteArray> {
        if (failReads) return StoreRead.Failed("read failed")
        val bytes = files[path] ?: return StoreRead.Missing
        return StoreRead.Found(bytes.copyOf())
    }

    override fun writeAtomically(path: String, bytes: ByteArray): Boolean {
        if (failWrites || path.contains("..") || path.startsWith("/")) return false
        files[path] = bytes.copyOf()
        return true
    }

    override fun list(dir: String): StoreRead<List<String>> {
        if (failList) return StoreRead.Failed("list failed")
        val inDir = files.keys.filter { it.startsWith("$dir/") }
        if (inDir.isEmpty()) return StoreRead.Missing
        return StoreRead.Found(inDir.map { it.removePrefix("$dir/") }.filter { !it.contains('/') })
    }

    override fun delete(path: String): Boolean {
        files.remove(path)
        return true
    }
}
