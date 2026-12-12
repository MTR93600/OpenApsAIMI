// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The texts of `model_registry.json` that carry a name from the time the shipped UAM model was a
 * TensorFlow Lite file. The Kotlin names changed, the stored texts must not.
 *
 * Since spec 7 D7-18 AIMI takes RESIDUAL models. A registry written for VALUE models, like
 * [OLD_TEXT] (with the old names `tfliteMaeU` and `NOT_BETTER_THAN_TFLITE`), is obsolete: it is
 * not read as a model list, it is read as the empty RESIDUAL registry of the host.
 */
class StoredNamesTest {

    @Test
    fun a_value_registry_with_the_old_names_is_read_as_the_empty_residual_registry() {
        assertNull(ModelRegistryJson.decode(OLD_TEXT))
        assertEquals(ModelRegistry.empty(HostModelKind.HOST_AIMI), ModelRegistryJson.decodeObsolete(OLD_TEXT, HostModelKind.HOST_AIMI))
    }

    @Test
    fun every_promotion_block_keeps_its_stored_text() {
        assertEquals(
            listOf(
                "SHADOW_TOO_SHORT",
                "TOO_FEW_PREDICTIONS",
                "ERROR_NOT_VALID",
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
