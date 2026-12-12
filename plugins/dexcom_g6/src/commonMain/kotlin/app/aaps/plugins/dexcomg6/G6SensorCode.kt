package app.aaps.plugins.dexcomg6

/**
 * The 4-digit code printed on a G6 or Dexcom ONE applicator.
 *
 * Each known code is one of a pair that shares two calibration parameters.
 * Those parameters are sent with the session-start packet.
 * A code-less start sends no parameters. The firmware rejects a start that sends zeros.
 */
class G6SensorCode private constructor(
    val code: String,
    val parameter1: Int,
    val parameter2: Int,
) {

    val carriesParameters: Boolean get() = parameter1 != 0

    override fun equals(other: Any?): Boolean {
        if (other !is G6SensorCode) return false
        return code == other.code && parameter1 == other.parameter1 && parameter2 == other.parameter2
    }

    override fun hashCode(): Int = code.hashCode()

    companion object {
        val NONE: G6SensorCode = G6SensorCode("0000", 0, 0)

        private val parameters = HashMap<String, Pair<Int, Int>>()

        init {
            fun pair(codes: Array<String>, parameter1: Int, parameter2: Int) {
                for (code in codes) parameters[code] = parameter1 to parameter2
            }
            pair(arrayOf("5915", "9759"), 3100, 3600)
            pair(arrayOf("5917", "9357"), 3000, 3500)
            pair(arrayOf("5931", "9137"), 2900, 3400)
            pair(arrayOf("5937", "7197"), 2800, 3300)
            pair(arrayOf("5951", "9517"), 3100, 3500)
            pair(arrayOf("5955", "9179"), 3000, 3400)
            pair(arrayOf("7171", "7539"), 2700, 3300)
            pair(arrayOf("9117", "7135"), 2700, 3200)
            pair(arrayOf("9159", "5397"), 2600, 3200)
            pair(arrayOf("9311", "5391"), 2600, 3100)
            pair(arrayOf("9371", "5375"), 2500, 3100)
            pair(arrayOf("9515", "5795"), 2500, 3000)
            pair(arrayOf("9551", "5317"), 2400, 3000)
            pair(arrayOf("9577", "5177"), 2400, 2900)
            pair(arrayOf("9713", "5171"), 2300, 2900)
        }

        /**
         * A known factory code, or [NONE] for null and "0000".
         * Null for a code that is not a factory code.
         */
        fun parse(code: String?): G6SensorCode? {
            if (code == null || code == NONE.code) return NONE
            val pair = parameters[code] ?: return null
            return G6SensorCode(code, pair.first, pair.second)
        }
    }
}
