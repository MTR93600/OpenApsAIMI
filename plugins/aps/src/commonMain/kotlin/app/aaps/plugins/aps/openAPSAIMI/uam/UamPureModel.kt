package app.aaps.plugins.aps.openAPSAIMI.uam

/**
 * The shipped UAM model (`modelUAM.tflite`) as a pure function: 18 floats in, 1 float out. No file,
 * no interpreter, no clock.
 *
 * Where the numbers come from: the tables at the end of this file are the constant tensors of
 * `plugins/aps/src/tfliteParity/modelUAM.tflite` (4504 bytes, SHA-256
 * `741c5248fb81a2551ee4c612c9cbf2be97dbf6b434db7b7407a3ba2214235092`), the file the app ships.
 * Each value is the raw float32 word of the tensor buffer, read little-endian. No decimal text was
 * involved. `UamPureModelTest` finds every table again in the bytes of that file.
 *
 * [predict] gives the same float32 bits as TensorFlow Lite 2.4.0 on arm64: for the 67 vectors of
 * `UamTfliteCorpus` (Android `arm64-v8a` library and the iOS build), and for the 8327 lines of
 * `tfliteParity/uam_truth_vectors.txt` (the arm64 iOS simulator build), see `UamTruthVectorsTest`.
 * TensorFlow Lite on x86_64 uses another order and gives other bits; this function follows arm64,
 * which is what a phone ran while the phones used TensorFlow Lite.
 *
 * The operators of the model, in the order of the file:
 * - SUB then MUL: `z[i] = (x[i] - NORM_SUB[i]) * NORM_MUL[i]` (two rounded steps);
 * - FULLY_CONNECTED 18 -> 9 RELU, 9 -> 5 RELU, 5 -> 2 RELU, then 2 -> 1 with no activation;
 * - PRELU with one slope: `y >= 0 ? y : y * alpha`.
 *
 * The order of the float operations inside a layer is the one of the arm64 kernels of TensorFlow
 * Lite. Float addition is not associative, so this order must not change:
 * - layers 1 and 2 (4 or more outputs and 4 or more inputs): the NEON "custom gemv" order, see `dotGemv`;
 * - layers 3 and 4: the Ruy NEON order, see `dotRuy`.
 *
 * Both use a fused multiply-add. Kotlin common code has none for `Float`, so [fusedMultiplyAdd]
 * builds it from `Double` steps. It gives the same bits on the JVM, on Android and on
 * Kotlin/Native. No other line of this file has a `Float` multiply followed by an add, so a
 * compiler that fuses such pairs cannot change a result here.
 *
 * [predict] returns the raw output. The steps around the model (`AimiUamInference`: a non-finite
 * input becomes 0, the output is cut to 4 decimals and is never negative) are in [UamPurePredictor].
 *
 * Inputs far from real life. The model has no upper limit: the answer of [predict] grows with the
 * size of an input, and a finite input far outside real life gives an answer of thousands of units.
 * Such an answer is not believed: `AimiUamInference.doseFromRaw` gives 0 for a raw output above
 * `AimiUamInference.UAM_MAX_PLAUSIBLE_ANSWER_U` (30 U; exactly 30 U is still accepted), the same as
 * for a raw output that is not finite. So the dose is never above 30 U. Why 30: no cap of the loop
 * is above 30 U, and real inputs stay below. This bound is a plausibility check, NOT a safety
 * limit. The safety limits are in the tick: the max SMB and max IOB caps applied after the model.
 *
 * When a sum inside the model goes past the largest float32, the answer of [predict] is not finite
 * (an infinity, then a NaN), and `AimiUamInference.doseFromRaw` gives 0. That needs an input near
 * 1e38 and happens for 5 of the 18 inputs.
 *
 * An input that is infinite or not a number is replaced by 0 before the call. A row where every
 * input is replaced gives the answer of the all-zero row, about 1.24 U, not 0.
 *
 * TensorFlow Lite gave the same large raw answers for large finite inputs. It differed only at the
 * overflow, where it cut the sum to the largest float32.
 *
 * `UamDoseStepsVectorsTest` holds all of this, with the file `src/tfliteParity/uam_dose_steps.txt`
 * that the Rust crate reads too.
 *
 * The tables are private, so no other code can change a weight. [tableCopies] gives copies to the
 * test that finds them in the model file.
 *
 * The Rust crate `rust/aimi-ml/aimi-uam` is the same function with the same tables.
 */
internal object UamPureModel {

    const val INPUTS = 18

    /**
     * The raw model output for [features] (18 finite values, in the order of the engine). The result
     * is not finite when a sum of the model goes past the largest float32. Any other large input
     * gives a very large result: there is no upper limit here. The bound on the dose is in
     * `AimiUamInference.doseFromRaw`, see "Inputs far from real life" in the text of this object.
     */
    fun predict(features: FloatArray): Float {
        require(features.size == INPUTS) { "UAM input is $INPUTS floats, got ${features.size}" }
        val z = FloatArray(INPUTS)
        for (i in 0 until INPUTS) {
            // Two steps: the subtraction is rounded, then the multiplication is rounded.
            val centred = features[i] - NORM_SUB[i]
            z[i] = centred * NORM_MUL[i]
        }
        val h1 = dense(W1, B1, z, outputs = 9, withRelu = true)
        val h2 = dense(W2, B2, h1, outputs = 5, withRelu = true)
        val h3 = dense(W3, B3, h2, outputs = 2, withRelu = true)
        val y = dense(W4, B4, h3, outputs = 1, withRelu = false)[0]
        return if (y >= 0f) y else y * PRELU_ALPHA
    }

    /**
     * `a * b + c` in float32 with ONE rounding (round to nearest, ties to even).
     *
     * - `p = a * b` in `Double` is exact: two 24-bit numbers give at most 48 bits, `Double` holds 53.
     * - `s = p + c` is rounded to `Double`; `err` is the exact error of that sum.
     * - If the sum was not exact and the last bit of `s` is 0, `s` moves one step toward the true
     *   value ("round to odd"). Rounding that to `Float` gives the same result as one rounding of
     *   the true value.
     */
    fun fusedMultiplyAdd(a: Float, b: Float, c: Float): Float {
        val p = a.toDouble() * b.toDouble()
        val cd = c.toDouble()
        val s = p + cd
        if (!s.isFinite()) return s.toFloat()
        val bv = s - p
        val err = (p - (s - bv)) + (cd - bv)
        if (err != 0.0) {
            val bits = s.toRawBits()
            if (bits and 1L == 0L) {
                // The true value is further from zero when `err` and `s` have the same sign.
                val away = (err > 0.0) == (s > 0.0)
                return Double.fromBits(if (away) bits + 1L else bits - 1L).toFloat()
            }
        }
        return s.toFloat()
    }

    /**
     * One output, the TFLite NEON "custom gemv" order. [size] must be 4 or more.
     *
     * 4 lane sums start at 0. For the full groups of 4, value `i` goes to lane `i % 4`. The 1 to 3
     * values left go to the LAST lanes: value `i` goes to lane `i - (size - 4)`. Then
     * `(lane0 + lane1) + (lane2 + lane3)`, then `+ bias`.
     */
    private fun dotGemv(weights: FloatArray, rowStart: Int, inputs: FloatArray, size: Int, bias: Float): Float {
        val left = size % 4
        val full = size - left
        var l0 = 0f
        var l1 = 0f
        var l2 = 0f
        var l3 = 0f
        for (i in 0 until size) {
            val w = weights[rowStart + i]
            val x = inputs[i]
            when (if (i < full) i % 4 else i - full + 4 - left) {
                0 -> l0 = fusedMultiplyAdd(w, x, l0)
                1 -> l1 = fusedMultiplyAdd(w, x, l1)
                2 -> l2 = fusedMultiplyAdd(w, x, l2)
                else -> l3 = fusedMultiplyAdd(w, x, l3)
            }
        }
        val low = l0 + l1
        val high = l2 + l3
        val sum = low + high
        return sum + bias
    }

    /** One output, the Ruy NEON order: one running fused sum for `i` ascending, then `+ bias`. */
    private fun dotRuy(weights: FloatArray, rowStart: Int, inputs: FloatArray, size: Int, bias: Float): Float {
        var acc = 0f
        for (i in 0 until size) {
            acc = fusedMultiplyAdd(weights[rowStart + i], inputs[i], acc)
        }
        return acc + bias
    }

    /** `max(x, 0)` as the NEON `fmax` does it: `-0.0` becomes `+0.0`. A NaN stays a NaN. */
    private fun relu(x: Float): Float = if (x <= 0f) 0f else x

    /** One dense layer. TFLite picks the kernel from the shape: the custom gemv needs 4 rows and 4 columns. */
    private fun dense(weights: FloatArray, bias: FloatArray, inputs: FloatArray, outputs: Int, withRelu: Boolean): FloatArray {
        val size = inputs.size
        val gemv = outputs >= 4 && size >= 4
        val out = FloatArray(outputs)
        for (o in 0 until outputs) {
            val acc = if (gemv) dotGemv(weights, o * size, inputs, size, bias[o]) else dotRuy(weights, o * size, inputs, size, bias[o])
            out[o] = if (withRelu) relu(acc) else acc
        }
        return out
    }

    /**
     * A copy of every table, by its name, in the order of the model file. A change of a copy does
     * not reach the model. For the test that finds the tables in the bytes of `modelUAM.tflite`.
     */
    fun tableCopies(): Map<String, FloatArray> = linkedMapOf(
        "NORM_SUB" to NORM_SUB.copyOf(),
        "NORM_MUL" to NORM_MUL.copyOf(),
        "W1" to W1.copyOf(),
        "B1" to B1.copyOf(),
        "W2" to W2.copyOf(),
        "B2" to B2.copyOf(),
        "W3" to W3.copyOf(),
        "B3" to B3.copyOf(),
        "W4" to W4.copyOf(),
        "B4" to B4.copyOf(),
        "PRELU_ALPHA" to floatArrayOf(PRELU_ALPHA),
    )

    /** Tensor 3 `Const_1`: the value subtracted from each input (the mean). */
    private val NORM_SUB: FloatArray = floatArrayOf(
        Float.fromBits(0x41348e4c), Float.fromBits(0x3e9062e5), Float.fromBits(0x43043035),
        Float.fromBits(0x42b95c17), Float.fromBits(0x402a3094), Float.fromBits(0x3fa9495b),
        Float.fromBits(0x3fa2ee02), Float.fromBits(0x3f8533b0), Float.fromBits(0x3f9c2001),
        Float.fromBits(0x3f9e8760), Float.fromBits(0x3f9e51c7), Float.fromBits(0x3f9e4629),
        Float.fromBits(0x4151d81c), Float.fromBits(0x419fb73b), Float.fromBits(0x41a5a79a),
        Float.fromBits(0x42ef4368), Float.fromBits(0x437bb318), Float.fromBits(0x443e51a3),
    )

    /** Tensor 2: the factor applied after the subtraction (1 / std). */
    private val NORM_MUL: FloatArray = floatArrayOf(
        Float.fromBits(0x3e19301f), Float.fromBits(0x400e3add), Float.fromBits(0x3cbeef29),
        Float.fromBits(0x3d8e3bc6), Float.fromBits(0x3ef9a4df), Float.fromBits(0x3e1f55ac),
        Float.fromBits(0x3e2bd34e), Float.fromBits(0x3e592c7b), Float.fromBits(0x4125eb67),
        Float.fromBits(0x40b08710), Float.fromBits(0x408642b0), Float.fromBits(0x4080f361),
        Float.fromBits(0x3c7963f5), Float.fromBits(0x3c3d49c7), Float.fromBits(0x3c39ba69),
        Float.fromBits(0x3b8cf620), Float.fromBits(0x3b30d739), Float.fromBits(0x3aa77548),
    )

    /** Layer 1 weights, 9 rows of 18 (row = output). */
    private val W1: FloatArray = floatArrayOf(
        Float.fromBits(0xbdec8b2d.toInt()), Float.fromBits(0x3e854118), Float.fromBits(0x3ed94a24),
        Float.fromBits(0xbd93bb4d.toInt()), Float.fromBits(0xbf296bc7.toInt()), Float.fromBits(0x3f113687),
        Float.fromBits(0xbe10eefd.toInt()), Float.fromBits(0x3ec9b37b), Float.fromBits(0x3cb8e0d8),
        Float.fromBits(0x3d22f28f), Float.fromBits(0x3e3a71b5), Float.fromBits(0x3e7f5d52),
        Float.fromBits(0xbe5a538f.toInt()), Float.fromBits(0xbe0e99d8.toInt()), Float.fromBits(0xbea496a3.toInt()),
        Float.fromBits(0x3d927fe7), Float.fromBits(0x3e80d6db), Float.fromBits(0x3e8c8f36),
        Float.fromBits(0x3f14b5f3), Float.fromBits(0xbbeb6c90.toInt()), Float.fromBits(0xbe883470.toInt()),
        Float.fromBits(0xbe13e1d4.toInt()), Float.fromBits(0xbed78b70.toInt()), Float.fromBits(0xbd324a6c.toInt()),
        Float.fromBits(0x3f084210), Float.fromBits(0x3d8d8932), Float.fromBits(0x3e0f56a5),
        Float.fromBits(0xbe98e787.toInt()), Float.fromBits(0x3ed2a8f5), Float.fromBits(0xbda4b70d.toInt()),
        Float.fromBits(0x3e98ed07), Float.fromBits(0x3ec80b33), Float.fromBits(0xbe1d5258.toInt()),
        Float.fromBits(0x3e989b1e), Float.fromBits(0xbdc30f7a.toInt()), Float.fromBits(0xbe85b174.toInt()),
        Float.fromBits(0x3b38774b), Float.fromBits(0x3ef06967), Float.fromBits(0x3c054381),
        Float.fromBits(0x3f25379c), Float.fromBits(0xbef93ba9.toInt()), Float.fromBits(0x3e324f27),
        Float.fromBits(0xbdeaefb6.toInt()), Float.fromBits(0xbdef2b97.toInt()), Float.fromBits(0x3e84e8a6),
        Float.fromBits(0x3e34a5fb), Float.fromBits(0xbbdd450a.toInt()), Float.fromBits(0xbe28eb98.toInt()),
        Float.fromBits(0x3e5c88ef), Float.fromBits(0x3d264fe8), Float.fromBits(0xbdb60389.toInt()),
        Float.fromBits(0x3e444ebb), Float.fromBits(0x3e832c7e), Float.fromBits(0xbebdc8a8.toInt()),
        Float.fromBits(0xbe2ff7ac.toInt()), Float.fromBits(0xbc9140e9.toInt()), Float.fromBits(0x3edee086),
        Float.fromBits(0x3eb189b5), Float.fromBits(0x3ee9f085), Float.fromBits(0x3e20fa57),
        Float.fromBits(0xbe9cbe3d.toInt()), Float.fromBits(0x3b72d16a), Float.fromBits(0xbf7a58fc.toInt()),
        Float.fromBits(0x3eb2f18a), Float.fromBits(0xbe3623bb.toInt()), Float.fromBits(0xbe1fc1ca.toInt()),
        Float.fromBits(0xbf14699e.toInt()), Float.fromBits(0xbee4d03e.toInt()), Float.fromBits(0xbd814ed1.toInt()),
        Float.fromBits(0xbda5390f.toInt()), Float.fromBits(0x3dc6e378), Float.fromBits(0x3e94f7cb),
        Float.fromBits(0x3d574365), Float.fromBits(0xbde558cc.toInt()), Float.fromBits(0x3ed3f52a),
        Float.fromBits(0xbf02b827.toInt()), Float.fromBits(0xbf357b98.toInt()), Float.fromBits(0x3e769ca5),
        Float.fromBits(0x3ef9b614), Float.fromBits(0xbe870c8b.toInt()), Float.fromBits(0xbede48e9.toInt()),
        Float.fromBits(0x3dbb2173), Float.fromBits(0xbe376b76.toInt()), Float.fromBits(0xbeb44b2b.toInt()),
        Float.fromBits(0xbe49b7b7.toInt()), Float.fromBits(0x3c3555f4), Float.fromBits(0x3e0a478a),
        Float.fromBits(0x3e5f0eee), Float.fromBits(0xbec90e86.toInt()), Float.fromBits(0x3e1ef303),
        Float.fromBits(0x3c885ea9), Float.fromBits(0xbe7fb5a6.toInt()), Float.fromBits(0xbef5ef04.toInt()),
        Float.fromBits(0xbdb823c6.toInt()), Float.fromBits(0xbe0fd7f6.toInt()), Float.fromBits(0xbed36860.toInt()),
        Float.fromBits(0xbd622850.toInt()), Float.fromBits(0x3dd70ffe), Float.fromBits(0x3dd02fb4),
        Float.fromBits(0x3ce0768d), Float.fromBits(0xbd141c2f.toInt()), Float.fromBits(0xbe648596.toInt()),
        Float.fromBits(0xbeb0cd10.toInt()), Float.fromBits(0x3e0c12e5), Float.fromBits(0x3d9dd346),
        Float.fromBits(0x3eac0168), Float.fromBits(0xbea21d46.toInt()), Float.fromBits(0x3eaf087b),
        Float.fromBits(0x3ea14ca0), Float.fromBits(0x3de4c12e), Float.fromBits(0xbf81a102.toInt()),
        Float.fromBits(0x3e6852f3), Float.fromBits(0xbf0a72cb.toInt()), Float.fromBits(0xbe43ca5f.toInt()),
        Float.fromBits(0x3e775ba9), Float.fromBits(0xbea2e3c9.toInt()), Float.fromBits(0xbeb86c69.toInt()),
        Float.fromBits(0xbdf17af4.toInt()), Float.fromBits(0x3e4fecb8), Float.fromBits(0x3d66ef31),
        Float.fromBits(0x3ef4dd74), Float.fromBits(0x3e92af32), Float.fromBits(0x3e2fb591),
        Float.fromBits(0xbe77613b.toInt()), Float.fromBits(0x3e001773), Float.fromBits(0xba8b407e.toInt()),
        Float.fromBits(0xbeb759e4.toInt()), Float.fromBits(0xbd99cd3b.toInt()), Float.fromBits(0xbeaa8cb4.toInt()),
        Float.fromBits(0xbe3404e1.toInt()), Float.fromBits(0xbe06c3af.toInt()), Float.fromBits(0x3e0393a7),
        Float.fromBits(0x3f29cda0), Float.fromBits(0xbed57378.toInt()), Float.fromBits(0x3ee24a04),
        Float.fromBits(0x3ed9c542), Float.fromBits(0x3d0bdd50), Float.fromBits(0x3e409762),
        Float.fromBits(0x3dad8b2e), Float.fromBits(0x3da9906a), Float.fromBits(0x3bc835c8),
        Float.fromBits(0x3eeae194), Float.fromBits(0xbe72e42d.toInt()), Float.fromBits(0xbda72c15.toInt()),
        Float.fromBits(0x3f1509f8), Float.fromBits(0xbe869e2d.toInt()), Float.fromBits(0xbc7cd78f.toInt()),
        Float.fromBits(0xbf562f13.toInt()), Float.fromBits(0x3e01c94c), Float.fromBits(0xbd671896.toInt()),
        Float.fromBits(0x3efb4436), Float.fromBits(0x3f0f1582), Float.fromBits(0x3eff4af7),
        Float.fromBits(0xbdd4e437.toInt()), Float.fromBits(0x3e422e35), Float.fromBits(0x3ec36843),
        Float.fromBits(0x3bb85bf3), Float.fromBits(0x3e1cae13), Float.fromBits(0xbdb1b149.toInt()),
        Float.fromBits(0x3cce5d59), Float.fromBits(0xbe53420d.toInt()), Float.fromBits(0x3d1d8103),
    )

    /** Layer 1 bias, 9 values. */
    private val B1: FloatArray = floatArrayOf(
        Float.fromBits(0x3db6558a), Float.fromBits(0xbe5469e8.toInt()), Float.fromBits(0x3ed6db41),
        Float.fromBits(0xbd4822e6.toInt()), Float.fromBits(0x3e69de37), Float.fromBits(0x3edd1f9c),
        Float.fromBits(0x3e736958), Float.fromBits(0xbe21a514.toInt()), Float.fromBits(0x3df93342),
    )

    /** Layer 2 weights, 5 rows of 9. */
    private val W2: FloatArray = floatArrayOf(
        Float.fromBits(0x3e2ca5ac), Float.fromBits(0x3f155217), Float.fromBits(0xbd7598c6.toInt()),
        Float.fromBits(0x3ef91db5), Float.fromBits(0x3f0fab0e), Float.fromBits(0xbf43bf21.toInt()),
        Float.fromBits(0xbeec1915.toInt()), Float.fromBits(0x3db5e80e), Float.fromBits(0x3dc4e8d8),
        Float.fromBits(0xbe3b8be1.toInt()), Float.fromBits(0x3f01907f), Float.fromBits(0xbf5017a5.toInt()),
        Float.fromBits(0x3f10408e), Float.fromBits(0x3ef126c2), Float.fromBits(0xbf392665.toInt()),
        Float.fromBits(0xbf1731f7.toInt()), Float.fromBits(0x3f034cea), Float.fromBits(0x3e5dd878),
        Float.fromBits(0xbf028be5.toInt()), Float.fromBits(0xbf0029ba.toInt()), Float.fromBits(0x3f0a6b51),
        Float.fromBits(0x3de7f7de), Float.fromBits(0xbf10cde7.toInt()), Float.fromBits(0x3e82c04f),
        Float.fromBits(0x3e839d0a), Float.fromBits(0xbf1b0c19.toInt()), Float.fromBits(0x3f0a5e31),
        Float.fromBits(0xbf30722f.toInt()), Float.fromBits(0xbd799420.toInt()), Float.fromBits(0xbd9399d1.toInt()),
        Float.fromBits(0x3e16c7f3), Float.fromBits(0x3ebd8325), Float.fromBits(0x3ee344a7),
        Float.fromBits(0xbeebb8f2.toInt()), Float.fromBits(0x3d9371d7), Float.fromBits(0x3e918fe8),
        Float.fromBits(0x3e4ac41a), Float.fromBits(0x3f37b22b), Float.fromBits(0xbf0ab49a.toInt()),
        Float.fromBits(0xbe9276e5.toInt()), Float.fromBits(0x3d4f90e8), Float.fromBits(0xbf2d9d07.toInt()),
        Float.fromBits(0xbf5c3907.toInt()), Float.fromBits(0xbded59df.toInt()), Float.fromBits(0x3f211a85),
    )

    /** Layer 2 bias, 5 values. */
    private val B2: FloatArray = floatArrayOf(
        Float.fromBits(0xbd5c4dac.toInt()), Float.fromBits(0xbb5bf3e9.toInt()), Float.fromBits(0x3e5d5ed2),
        Float.fromBits(0x3e1fd94e), Float.fromBits(0x3b126d51),
    )

    /** Layer 3 weights, 2 rows of 5. */
    private val W3: FloatArray = floatArrayOf(
        Float.fromBits(0x3f5f54f8), Float.fromBits(0x3f10d56e), Float.fromBits(0xbfa8d587.toInt()),
        Float.fromBits(0xbdc47e8f.toInt()), Float.fromBits(0x3f2099bd), Float.fromBits(0x3f452c40),
        Float.fromBits(0xbe884838.toInt()), Float.fromBits(0x3b9cc5c9), Float.fromBits(0xbf3d7ce8.toInt()),
        Float.fromBits(0x3e166dde),
    )

    /** Layer 3 bias, 2 values. */
    private val B3: FloatArray = floatArrayOf(
        Float.fromBits(0xbd8fbf82.toInt()), Float.fromBits(0xbe56974e.toInt()),
    )

    /** Layer 4 weights, 1 row of 2. */
    private val W4: FloatArray = floatArrayOf(
        Float.fromBits(0xbf48e17b.toInt()), Float.fromBits(0x3f47b14d),
    )

    /** Layer 4 bias, 1 value. */
    private val B4: FloatArray = floatArrayOf(
        Float.fromBits(0xb819970a.toInt()),
    )

    /** The PRELU slope for a negative value (one shared value). */
    private val PRELU_ALPHA: Float = Float.fromBits(0xbe80197a.toInt())
}
