package app.aaps.plugins.source.libre3.crypto

/*
 * Shared P-256 multiply for the first pairing, in pure Kotlin.
 *
 * `libre3P256ScalarMultiply` on Android does this with `BigInteger`. There is no shared big
 * whole number type, so the same multiply has to be written out here if another platform is to
 * answer with the same bytes. The field is the NIST P-256 prime
 * p = 2^256 - 2^224 + 2^192 + 2^96 - 1, and the curve is y^2 = x^3 - 3x + b.
 *
 * A point is kept in Jacobian form (X : Y : Z). That stands for the affine point
 * (X / Z^2, Y / Z^3), and the point at infinity is the one with Z = 0. Doubling and adding
 * then need no division. A single modular inverse, at the end, turns the product back into
 * affine X and Y. Those bytes are the same ones the Android `BigInteger` multiply returns.
 *
 * The scalar is the sensor maker's seventy byte window, low byte first. It is not reduced
 * first: the loop walks every bit that is set, as the Android code does.
 *
 * This multiply is not constant time. The loop branches on the bits of the scalar, and the
 * field arithmetic branches on carries and on comparisons. That is the same shape as the
 * Android `BigInteger` code and as the upstream project. It is accepted for the same reason:
 * the pairing key this leads to is kept in the app's own settings, so someone who could time
 * this loop already has an easier way in.
 */

/**
 * Multiplies the sensor point by the seventy byte scalar window.
 *
 * @param scalarWindowLE at least 70 bytes, low byte first. Only the first 70 are read, and the
 *   value is not reduced before the loop.
 * @param sensorPointXYBE at least 64 bytes, X then Y, high byte first. Only the first 64 are read.
 * @return X then Y. Each coordinate is 32 bytes, low byte first, and then zeros out to 70 bytes.
 * @throws Libre3CryptoException when a window is too short, the point is off the curve, the
 *   scalar is zero, or the product is the point at infinity.
 */
internal object Libre3P256Math {

    fun scalarMultiply(scalarWindowLE: ByteArray, sensorPointXYBE: ByteArray): Libre3P256Window70 {
        if (scalarWindowLE.size < 70) {
            throw Libre3CryptoException("the scalar window must be at least 70 bytes, not ${scalarWindowLE.size}")
        }
        if (sensorPointXYBE.size < 64) {
            throw Libre3CryptoException("the sensor point must be at least 64 bytes, not ${sensorPointXYBE.size}")
        }

        val x = be32ToField(sensorPointXYBE, 0)
        val y = be32ToField(sensorPointXYBE, 32)
        // The same refusal as the Android multiply: a point that is not on the curve stops here.
        if (!sameField(square(y), curveRightHandSide(x))) {
            throw Libre3CryptoException("the sensor point is not on the P-256 curve")
        }

        val topBit = highestSetBit(scalarWindowLE)
        if (topBit < 0) {
            throw Libre3CryptoException("the scalar of the first pairing window is zero")
        }

        val base = JacobianPoint(x, y, ONE)
        var result = INFINITY
        for (bit in topBit downTo 0) {
            result = doublePoint(result)
            if (scalarBit(scalarWindowLE, bit)) {
                result = addPoints(result, base)
            }
        }
        if (result.isInfinity()) {
            throw Libre3CryptoException("the point multiply of the first pairing ended at infinity")
        }

        val affine = toAffine(result)
        return Libre3P256Window70(fieldToLe70(affine.x), fieldToLe70(affine.y))
    }

    /** Jacobian point. Z all zero means the point at infinity. */
    private class JacobianPoint(val x: LongArray, val y: LongArray, val z: LongArray) {

        fun isInfinity(): Boolean = isZero(z)
    }

    private val MASK = 0xFFFFFFFFL
    private val TWO_32 = 0x1_0000_0000L

    // p = 2^256 - 2^224 + 2^192 + 2^96 - 1, low limb first.
    private val P = longArrayOf(
        0xFFFFFFFFL, 0xFFFFFFFFL, 0xFFFFFFFFL, 0x00000000L,
        0x00000000L, 0x00000000L, 0x00000001L, 0xFFFFFFFFL,
    )

    // 2^256 - p = 2^224 - 2^192 - 2^96 + 1. This is what a high half is multiplied by.
    private val R = longArrayOf(
        0x00000001L, 0x00000000L, 0x00000000L, 0xFFFFFFFFL,
        0xFFFFFFFFL, 0xFFFFFFFFL, 0xFFFFFFFEL, 0x00000000L,
    )

    // Curve constant b of y^2 = x^3 - 3x + b.
    private val B = longArrayOf(
        0x27D2604BL, 0x3BCE3C3EL, 0xCC53B0F6L, 0x651D06B0L,
        0x769886BCL, 0xB3EBBD55L, 0xAA3A93E7L, 0x5AC635D8L,
    )

    private val ZERO = LongArray(8)
    private val ONE = longArrayOf(1L, 0L, 0L, 0L, 0L, 0L, 0L, 0L)
    private val INFINITY = JacobianPoint(ONE, ONE, ZERO)

    init {
        // p + (2^256 - p) has to be exactly 2^256. A bad constant would still look like a curve.
        var carry = 0L
        for (i in 0 until 8) {
            val sum = P[i] + R[i] + carry
            if ((sum and MASK) != 0L) error("P-256 prime constant is not p = 2^256 - R")
            carry = sum ushr 32
        }
        if (carry != 1L) error("P-256 prime constant is not p = 2^256 - R")
    }

    private fun curveRightHandSide(x: LongArray): LongArray {
        val x2 = square(x)
        val x3 = mul(x2, x)
        val threeX = add(add(x, x), x)
        return add(sub(x3, threeX), B)
    }

    private fun doublePoint(point: JacobianPoint): JacobianPoint {
        if (point.isInfinity() || isZero(point.y)) return INFINITY
        // Doubling for a = -3: 3*(X - Z^2)*(X + Z^2) replaces 3*X^2 + a*Z^4.
        val delta = square(point.z)
        val gamma = square(point.y)
        val beta = mul(point.x, gamma)
        val alpha = mul(mulSmall(sub(point.x, delta), 3), add(point.x, delta))
        val x3 = sub(square(alpha), mulSmall(beta, 8))
        val z3 = sub(sub(square(add(point.y, point.z)), gamma), delta)
        val y3 = sub(mul(alpha, sub(mulSmall(beta, 4), x3)), mulSmall(square(gamma), 8))
        return JacobianPoint(x3, y3, z3)
    }

    private fun addPoints(left: JacobianPoint, right: JacobianPoint): JacobianPoint {
        if (left.isInfinity()) return right
        if (right.isInfinity()) return left
        val z1z1 = square(left.z)
        val z2z2 = square(right.z)
        val u1 = mul(left.x, z2z2)
        val u2 = mul(right.x, z1z1)
        val s1 = mul(left.y, mul(z2z2, right.z))
        val s2 = mul(right.y, mul(z1z1, left.z))
        val h = sub(u2, u1)
        val r0 = sub(s2, s1)
        // Same X and opposite Y is the point at infinity. Same point is a double.
        if (isZero(h)) {
            return if (isZero(r0)) doublePoint(left) else INFINITY
        }
        val hh = square(h)
        val i = mulSmall(hh, 4)
        val j = mul(h, i)
        val r = mulSmall(r0, 2)
        val v = mul(u1, i)
        val x3 = sub(sub(square(r), j), mulSmall(v, 2))
        val y3 = sub(mul(r, sub(v, x3)), mul(mulSmall(s1, 2), j))
        val zSum = add(left.z, right.z)
        val z3 = mul(sub(sub(square(zSum), z1z1), z2z2), h)
        return JacobianPoint(x3, y3, z3)
    }

    /** One inverse of Z, then X/Z^2 and Y/Z^3. */
    private fun toAffine(point: JacobianPoint): JacobianPoint {
        val inv = invert(point.z)
        val inv2 = square(inv)
        val inv3 = mul(inv2, inv)
        return JacobianPoint(mul(point.x, inv2), mul(point.y, inv3), ONE)
    }

    /** a^(p-2) mod p, which is 1/a because p is prime. */
    private fun invert(a: LongArray): LongArray {
        // p - 2, low limb first. p ends in 0xFFFFFFFF, so subtracting 2 touches only that limb.
        val exponent = longArrayOf(
            0xFFFFFFFDL, 0xFFFFFFFFL, 0xFFFFFFFFL, 0x00000000L,
            0x00000000L, 0x00000000L, 0x00000001L, 0xFFFFFFFFL,
        )
        var result = ONE
        for (bit in 255 downTo 0) {
            result = square(result)
            if (((exponent[bit ushr 5] ushr (bit and 31)) and 1L) == 1L) {
                result = mul(result, a)
            }
        }
        return result
    }

    private fun square(a: LongArray): LongArray = mul(a, a)

    private fun mulSmall(a: LongArray, times: Int): LongArray {
        var result = ZERO
        repeat(times) { result = add(result, a) }
        return result
    }

    private fun mul(a: LongArray, b: LongArray): LongArray = reduceProduct(product16(a, b))

    private fun add(a: LongArray, b: LongArray): LongArray {
        val out = LongArray(8)
        var carry = 0L
        for (i in 0 until 8) {
            val sum = a[i] + b[i] + carry
            out[i] = sum and MASK
            carry = sum ushr 32
        }
        // A carry means the sum was at least 2^256, so adding R gives a + b - p, already in range.
        if (carry == 1L) {
            var extra = 0L
            for (i in 0 until 8) {
                val sum = out[i] + R[i] + extra
                out[i] = sum and MASK
                extra = sum ushr 32
            }
            if (extra != 0L) error("P-256 addition overflowed past one reduction")
            return out
        }
        if (compare(out, P) >= 0) return subtractRaw(out, P)
        return out
    }

    private fun sub(a: LongArray, b: LongArray): LongArray {
        val out = LongArray(8)
        var borrow = 0L
        for (i in 0 until 8) {
            var diff = a[i] - b[i] - borrow
            if (diff < 0L) {
                diff += TWO_32
                borrow = 1L
            } else {
                borrow = 0L
            }
            out[i] = diff
        }
        // A borrow means a < b, and out = a - b + 2^256, so out - R = a - b + p.
        if (borrow != 0L) return subtractRaw(out, R)
        return out
    }

    /**
     * Folds a 512-bit product down with 2^256 ≡ R (mod p).
     *
     * The high eight limbs are a number `hi`, and the low eight are `lo`. The product is
     * `lo + hi * 2^256`, which is the same as `lo + hi * R` in this field. Repeating that
     * brings the value under 2^256, and one subtraction of p finishes it.
     */
    private fun reduceProduct(product: LongArray): LongArray {
        val acc = LongArray(24)
        for (i in 0 until 16) acc[i] = product[i]
        var rounds = 0
        while (hasHighHalf(acc)) {
            foldHighHalf(acc)
            rounds++
            if (rounds > 24) error("P-256 reduction did not finish")
        }
        val out = LongArray(8)
        for (i in 0 until 8) out[i] = acc[i]
        if (compare(out, P) >= 0) return subtractRaw(out, P)
        return out
    }

    private fun hasHighHalf(acc: LongArray): Boolean {
        for (i in 8 until acc.size) {
            if (acc[i] != 0L) return true
        }
        return false
    }

    private fun foldHighHalf(acc: LongArray) {
        val hi = LongArray(8)
        for (i in 0 until 8) hi[i] = acc[8 + i]
        for (i in 8 until acc.size) acc[i] = 0L
        // hi * R = hi + (hi << 224) - (hi << 192) - (hi << 96), in 32-bit limbs.
        for (i in 0 until 8) {
            acc[i] += hi[i]
            acc[7 + i] += hi[i]
            acc[6 + i] -= hi[i]
            acc[3 + i] -= hi[i]
        }
        var carry = 0L
        for (i in acc.indices) {
            val value = acc[i] + carry
            carry = value shr 32
            var limb = value - (carry shl 32)
            if (limb < 0L) {
                limb += TWO_32
                carry -= 1L
            } else if (limb >= TWO_32) {
                limb -= TWO_32
                carry += 1L
            }
            acc[i] = limb
        }
        if (carry != 0L) error("P-256 reduction carry escaped")
        for (i in 16 until acc.size) {
            if (acc[i] != 0L) error("P-256 reduction grew past 512 bits")
        }
    }

    private fun product16(a: LongArray, b: LongArray): LongArray {
        val acc = LongArray(18)
        for (i in 0 until 8) {
            val ai = a[i]
            if (ai == 0L) continue
            for (j in 0 until 8) {
                val bj = b[j]
                if (bj == 0L) continue
                addMul32(acc, i + j, ai, bj)
            }
        }
        if (acc[16] != 0L || acc[17] != 0L) error("P-256 product does not fit in 512 bits")
        return acc.copyOf(16)
    }

    /** Adds the 64-bit product of two 32-bit limbs into [acc] at [index]. */
    private fun addMul32(acc: LongArray, index: Int, a: Long, b: Long) {
        val a0 = a and 0xFFFFL
        val a1 = a ushr 16
        val b0 = b and 0xFFFFL
        val b1 = b ushr 16
        val low = a0 * b0
        val mid = a0 * b1 + a1 * b0
        val high = a1 * b1
        val mixed = low + ((mid and 0xFFFFL) shl 16)
        val low32 = mixed and MASK
        val carry = (mid ushr 16) + high + (mixed ushr 32)
        addAt(acc, index, low32)
        addAt(acc, index + 1, carry)
    }

    private fun addAt(acc: LongArray, index: Int, value: Long) {
        var rest = value
        var i = index
        while (rest != 0L) {
            if (i >= acc.size) error("P-256 product accumulator overflowed")
            val sum = acc[i] + (rest and MASK)
            acc[i] = sum and MASK
            rest = (rest ushr 32) + (sum ushr 32)
            i++
        }
    }

    private fun subtractRaw(a: LongArray, b: LongArray): LongArray {
        val out = LongArray(8)
        var borrow = 0L
        for (i in 0 until 8) {
            var diff = a[i] - b[i] - borrow
            if (diff < 0L) {
                diff += TWO_32
                borrow = 1L
            } else {
                borrow = 0L
            }
            out[i] = diff
        }
        if (borrow != 0L) error("P-256 raw subtraction went negative")
        return out
    }

    private fun compare(a: LongArray, b: LongArray): Int {
        for (i in 7 downTo 0) {
            if (a[i] != b[i]) return if (a[i] > b[i]) 1 else -1
        }
        return 0
    }

    private fun sameField(a: LongArray, b: LongArray): Boolean = compare(a, b) == 0

    private fun isZero(a: LongArray): Boolean {
        for (limb in a) {
            if (limb != 0L) return false
        }
        return true
    }

    /** Thirty two high-byte-first bytes, reduced mod p when the integer is not already. */
    private fun be32ToField(bytes: ByteArray, offset: Int): LongArray {
        val limb = LongArray(8)
        for (i in 0 until 32) {
            val bitPos = (31 - i) * 8
            val index = bitPos ushr 5
            val shift = bitPos and 31
            limb[index] = limb[index] or ((bytes[offset + i].toLong() and 0xFFL) shl shift)
        }
        if (compare(limb, P) >= 0) return subtractRaw(limb, P)
        return limb
    }

    /** Thirty two low-byte-first bytes, then zeros out to the seventy byte window. */
    private fun fieldToLe70(limb: LongArray): ByteArray {
        val out = ByteArray(70)
        for (i in 0 until 32) {
            val bitPos = i * 8
            val index = bitPos ushr 5
            val shift = bitPos and 31
            out[i] = ((limb[index] ushr shift) and 0xFFL).toByte()
        }
        return out
    }

    /** The index of the highest set bit in the first 70 bytes, or -1 when every bit is clear. */
    private fun highestSetBit(window: ByteArray): Int {
        for (i in 69 downTo 0) {
            val value = window[i].toInt() and 0xFF
            if (value != 0) {
                var bit = 7
                while (((value ushr bit) and 1) == 0) bit--
                return i * 8 + bit
            }
        }
        return -1
    }

    private fun scalarBit(window: ByteArray, bit: Int): Boolean {
        val value = window[bit ushr 3].toInt() and 0xFF
        return ((value ushr (bit and 7)) and 1) == 1
    }
}
