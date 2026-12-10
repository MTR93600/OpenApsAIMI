// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.add
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.aimi
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.applied
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.goodEvidence
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.refused
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The texts of `model_registry.json` that carry a name from the time the shipped UAM model was a
 * TensorFlow Lite file. The Kotlin names changed, the stored texts must not: a registry written by
 * an older app must still be read, and the app must write the same bytes as before.
 *
 * [OLD_TEXT] was written by the code before the rename (same steps as [backToShadow]).
 */
class StoredNamesTest {

    /** A model that became READY, then went back to SHADOW because it is not better any more. */
    private fun backToShadow(): ModelRegistry {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.recordShadowEvidence(r, "m1", goodEvidence(T0), T0 + 14 * DAY)).registry
        r = applied(RegistryMachine.promoteToReady(r, "m1", T0 + 14 * DAY)).registry
        val worse = goodEvidence(T0, days = 15).copy(modelMaeU = 0.30)
        return applied(RegistryMachine.recordShadowEvidence(r, "m1", worse, T0 + 15 * DAY)).registry
    }

    @Test
    fun a_registry_written_before_the_rename_is_still_read() {
        val read = ModelRegistryJson.decode(OLD_TEXT)
        assertEquals(backToShadow(), read)
        val m = read!!.byId("m1")!!
        assertEquals(0.25, m.shadowEvidence!!.uamModelMaeU)
        assertEquals("back to shadow: NOT_BETTER_THAN_TFLITE", m.decisionDetail)
    }

    @Test
    fun the_registry_is_written_with_the_same_text_as_before_the_rename() {
        assertEquals(OLD_TEXT, ModelRegistryJson.encode(backToShadow()))
        assertEquals(OLD_TEXT, ModelRegistryJson.encode(ModelRegistryJson.decode(OLD_TEXT)!!))
    }

    @Test
    fun a_blocked_promotion_gives_the_same_detail_text_as_before_the_rename() {
        var r = add(aimi(), "m1", T0)
        val weak = goodEvidence(T0, days = 13).copy(predictions = 3_999, modelMaeU = 0.25)
        r = applied(RegistryMachine.recordShadowEvidence(r, "m1", weak, T0 + 13 * DAY)).registry
        val out = refused(RegistryMachine.promoteToReady(r, "m1", T0 + 13 * DAY))
        assertEquals("SHADOW_TOO_SHORT, TOO_FEW_PREDICTIONS, NOT_BETTER_THAN_TFLITE", out.detail)
    }

    @Test
    fun every_promotion_block_keeps_its_stored_text() {
        assertEquals(
            listOf(
                "SHADOW_TOO_SHORT",
                "TOO_FEW_PREDICTIONS",
                "ERROR_NOT_VALID",
                "NOT_BETTER_THAN_TFLITE",
                "NOTHING_TO_LEARN",
                "MAE_RATIO_TOO_HIGH",
                "RMSE_RATIO_TOO_HIGH",
                "HYPO_VETO",
                "HYPO_VETO_INCONCLUSIVE",
                "TOO_SOON_AFTER_LAST_ACTIVATION",
            ),
            PromotionBlock.entries.map { it.storedName },
        )
    }

    private companion object {

        val OLD_TEXT = """
            {
                "registryFormatVersion": 1,
                "hostId": "AIMI",
                "headMode": "VALUE",
                "models": [
                    {
                        "modelId": "m1",
                        "hostId": "AIMI",
                        "headMode": "VALUE",
                        "schemaId": "aimi-uam-v1",
                        "modelVersion": 1,
                        "formatVersion": 1,
                        "trainingRunId": "run-m1",
                        "datasetFingerprint": "sha256:a0dc15a1c1352b8535611f684dec62b023594e0730290101dfd6a08d60fefe92",
                        "artifactFileName": "m1.aimi",
                        "artifactSha256": "sha256:2d476b9d1f4182ab9e09dbb3cba0dc469db94ebcc3f8017acae23a535deb2843",
                        "artifactSizeBytes": 18,
                        "blockMask": 2,
                        "stepsMissingPermille": 60,
                        "parentModelId": null,
                        "state": "SHADOW",
                        "decisionCode": "SHADOW_STARTED",
                        "decisionBy": "AUTO",
                        "decisionDetail": "back to shadow: NOT_BETTER_THAN_TFLITE",
                        "createdAtMs": 1800000000000,
                        "shadowStartedAtMs": 1800000000000,
                        "readyAtMs": null,
                        "activatedAtMs": null,
                        "retiredAtMs": null,
                        "artifactDeletedAtMs": null,
                        "inRing": false,
                        "liveVetoEvents": 0,
                        "author": "MTRDIAB",
                        "firstUserActivationMs": null,
                        "safetyStoppedAtMs": null,
                        "shadowEvidence": {
                            "fromMs": 1800000000000,
                            "toMs": 1801296000000,
                            "predictions": 4000,
                            "modelMaeU": 0.3,
                            "tfliteMaeU": 0.25,
                            "recordedAtMs": 1801296000000,
                            "hypoSetTicks": 12,
                            "vetoEvents": 0,
                            "maxExcessU": 0.01,
                            "worstTickMs": 1800086400000
                        }
                    }
                ]
            }
        """.trimIndent()
    }
}
