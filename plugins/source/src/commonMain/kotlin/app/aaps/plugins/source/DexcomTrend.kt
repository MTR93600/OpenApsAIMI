package app.aaps.plugins.source

import app.aaps.core.data.model.TrendArrow

/**
 * The arrow stored for a Dexcom rate in mg/dL per minute.
 *
 * One step per mg/dL/min, and a double arrow from 3. A missing rate stays [TrendArrow.NONE].
 * G6 and ONE+ / G7 both use this, so the same rate is the same arrow.
 */
fun dexcomTrendArrow(rateMgDlPerMinute: Double?): TrendArrow = when {
    rateMgDlPerMinute == null -> TrendArrow.NONE
    rateMgDlPerMinute >= 3.0 -> TrendArrow.DOUBLE_UP
    rateMgDlPerMinute >= 2.0 -> TrendArrow.SINGLE_UP
    rateMgDlPerMinute >= 1.0 -> TrendArrow.FORTY_FIVE_UP
    rateMgDlPerMinute > -1.0 -> TrendArrow.FLAT
    rateMgDlPerMinute > -2.0 -> TrendArrow.FORTY_FIVE_DOWN
    rateMgDlPerMinute > -3.0 -> TrendArrow.SINGLE_DOWN
    else -> TrendArrow.DOUBLE_DOWN
}
