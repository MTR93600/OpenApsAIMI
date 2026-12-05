package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import app.aaps.core.utils.glucosestats.GlucoseAccumulatorState
import app.aaps.plugins.aps.openAPSAIMI.physio.thyroid.ThyroidStatus as ThyroidModuleStatus
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CyclePhase
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CycleTrackingMode
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * One [DayAggregate] as one line of JSON, and back. Built by hand like the rest of AIMI (this module has no
 * kotlinx-serialization compiler plugin).
 *
 * The histogram is stored sparse: most of its cells are 0.
 */
object DayAggregateJson {

    fun encode(day: DayAggregate): String = buildJsonObject {
        put("v", DayAggregate.SCHEMA_VERSION)
        put("date", day.date.toString())
        put("start", day.startMs)
        put("end", day.endMs)
        put("computed", day.computedAtMs)
        put("announcementsComplete", day.announcementsComplete)
        put("mealModes", day.mealModeStarts)
        day.health?.let { h -> put("health", buildJsonObject { h.forEach { (kind, n) -> put(kind.name, n) } }) }
        put("glucose", glucose(day.glucose))
        put("insulin", insulin(day.insulin))
        put("carbs", buildJsonObject {
            put("g", day.carbs.grams)
            put("n", day.carbs.entries)
        })
        put("hypos", buildJsonArray {
            day.episodes.hypos.forEach { h ->
                add(buildJsonObject {
                    put("s", h.startMs); put("e", h.endMs); put("h", h.startHour); put("min", h.minMgdl); put("severe", h.severe)
                    put("rebound", h.reboundPeakMgdl); put("recovery", h.recoveryMinutes); put("seen", h.afterDataMinutes)
                })
            }
        })
        put("hypers", buildJsonArray {
            day.episodes.hypers.forEach { h ->
                add(buildJsonObject { put("s", h.startMs); put("e", h.endMs); put("h", h.startHour); put("max", h.maxMgdl) })
            }
        })
        put("rises", buildJsonArray {
            day.episodes.rises.forEach { r ->
                add(buildJsonObject {
                    put("s", r.startMs); put("e", r.endMs); put("h", r.startHour); put("from", r.startMgdl); put("peak", r.peakMgdl)
                    put("afterHypo", r.afterHypo); put("ann", r.announcement.name); put("delay", r.delayMinutes)
                })
            }
        })
        day.body?.let { put("body", body(it)) }
        if (day.bodyReadFailed) put("bodyFail", true)
        day.hormonal?.let { put("horm", hormonal(it)) }
        if (day.hormonalReadFailed) put("hormFail", true)
    }.toString()

    /**
     * Reads one line. Returns null when the line is not a day of this [DayAggregate.SCHEMA_VERSION] and glucose layout,
     * or is broken: the caller then builds that day again.
     */
    fun decode(line: String): DayAggregate? = runCatching {
        val o = Json.parseToJsonElement(line).jsonObject
        if (o.int("v") != DayAggregate.SCHEMA_VERSION) return null
        val glucose = glucoseOf(o.obj("glucose")) ?: return null
        val c = o.obj("carbs")
        DayAggregate(
            date = LocalDate.parse(o.string("date")),
            startMs = o.long("start"),
            endMs = o.long("end"),
            glucose = glucose,
            insulin = insulinOf(o.obj("insulin")),
            carbs = DayCarbs(grams = c.double("g"), entries = c.int("n")),
            episodes = DayEpisodes(
                hypos = o.array("hypos").map { e ->
                    val h = e.jsonObject
                    HypoEpisode(
                        h.long("s"), h.long("e"), h.int("h"), h.double("min"), h.bool("severe"),
                        h.doubleOrNull("rebound"), h.doubleOrNull("recovery"), h.double("seen")
                    )
                },
                hypers = o.array("hypers").map { e ->
                    val h = e.jsonObject
                    HyperEpisode(h.long("s"), h.long("e"), h.int("h"), h.double("max"))
                },
                rises = o.array("rises").map { e ->
                    val r = e.jsonObject
                    RiseEpisode(
                        r.long("s"), r.long("e"), r.int("h"), r.double("from"), r.double("peak"), r.bool("afterHypo"),
                        RiseEpisode.Announcement.valueOf(r.string("ann")), r.doubleOrNull("delay")
                    )
                }
            ),
            announcementsComplete = o.bool("announcementsComplete"),
            mealModeStarts = o["mealModes"]?.jsonPrimitive?.intOrNull,
            health = o["health"]?.jsonObject?.entries?.associate { (k, v) -> ReportHealthKind.valueOf(k) to v.jsonPrimitive.int },
            computedAtMs = o.long("computed"),
            body = o["body"]?.jsonObject?.let { bodyOf(it) },
            bodyReadFailed = o["bodyFail"]?.jsonPrimitive?.booleanOrNull == true,
            hormonal = o["horm"]?.jsonObject?.let { hormonalOf(it) },
            hormonalReadFailed = o["hormFail"]?.jsonPrimitive?.booleanOrNull == true
        )
    }.getOrNull()

    /** The body block. A value that is not known is left out, so it reads back as null, never as 0. */
    private fun body(b: DayBody): JsonObject = buildJsonObject {
        put("hours", buildJsonArray {
            b.hours.forEach { h ->
                add(buildJsonObject {
                    put("s", h.startMs); put("e", h.endMs); put("h", h.localHour)
                    h.steps?.let { put("st", it) }
                    h.meanHeartRate?.let { put("hr", it) }
                    put("gm", h.glucoseMinutes); put("hm", h.highMinutes)
                    if (h.contextMinutes.isNotEmpty()) put("cx", contexts(h.contextMinutes))
                })
            }
        })
        b.restingHeartRate?.let { put("rhr", it) }
        b.hrvMs?.let { put("hrv", it) }
        b.hrvMetric?.let { put("hrvM", it.name) }
        b.night?.let { n -> put("night", buildJsonObject { put("s", n.startMs); put("e", n.endMs); put("m", n.minutesAsleep) }) }
        b.contextMinutes?.let { put("cx", contexts(it)) }
    }

    private fun bodyOf(o: JsonObject): DayBody = DayBody(
        hours = o.array("hours").map { e ->
            val h = e.jsonObject
            DayBodyHour(
                startMs = h.long("s"), endMs = h.long("e"), localHour = h.int("h"),
                steps = h["st"]?.jsonPrimitive?.intOrNull, meanHeartRate = h.doubleOrNull("hr"),
                glucoseMinutes = h.double("gm"), highMinutes = h.double("hm"),
                contextMinutes = h["cx"]?.jsonObject?.let { contextsOf(it) } ?: emptyMap()
            )
        },
        restingHeartRate = o.doubleOrNull("rhr"),
        hrvMs = o.doubleOrNull("hrv"),
        hrvMetric = o["hrvM"]?.jsonPrimitive?.content?.let { ReportHrvMetric.valueOf(it) },
        night = o["night"]?.jsonObject?.let { n -> ReportNight(n.long("s"), n.long("e"), n.int("m")) },
        contextMinutes = o["cx"]?.jsonObject?.let { contextsOf(it) }
    )

    /** The cycle and conditions block. A value that is not known is left out, so it reads back as null. */
    private fun hormonal(h: DayHormonal): JsonObject = buildJsonObject {
        put("slots", h.tickSlots)
        put("ticks", h.ticks)
        put("ph", counts(h.phaseTicks))
        h.maxCycleDay?.let { put("cd", it) }
        h.trackingMode?.let { put("mode", it.name) }
        h.isfMultMedian?.let { put("isf", it) }
        h.basalMultMedian?.let { put("basal", it) }
        h.smbMultMedian?.let { put("smb", it) }
        put("multN", h.multTicks)
        put("adjN", h.adjustedTicks)
        put("inf", counts(h.inflammationTicks))
        put("thy", counts(h.thyroidTicks))
    }

    /**
     * A name that is no longer a value of its enum is dropped, not a failure: the event stream keeps a day only 31 days,
     * so a whole day thrown away for one renamed value could not be read again.
     */
    private fun hormonalOf(o: JsonObject): DayHormonal = DayHormonal(
        tickSlots = o.int("slots"),
        ticks = o.int("ticks"),
        phaseTicks = countsOf(o.obj("ph")) { name -> CyclePhase.entries.firstOrNull { it.name == name } },
        maxCycleDay = o["cd"]?.jsonPrimitive?.intOrNull,
        trackingMode = o["mode"]?.jsonPrimitive?.content?.let { name -> CycleTrackingMode.entries.firstOrNull { it.name == name } },
        isfMultMedian = o.doubleOrNull("isf"),
        basalMultMedian = o.doubleOrNull("basal"),
        smbMultMedian = o.doubleOrNull("smb"),
        multTicks = o.int("multN"),
        adjustedTicks = o.int("adjN"),
        inflammationTicks = countsOf(o.obj("inf")) { name -> VerneuilStatus.entries.firstOrNull { it.name == name } },
        thyroidTicks = countsOf(o.obj("thy")) { name -> ThyroidModuleStatus.entries.firstOrNull { it.name == name } }
    )

    private fun <T : Enum<T>> counts(counts: Map<T, Int>): JsonObject = buildJsonObject { counts.forEach { (k, n) -> put(k.name, n) } }

    private fun <T : Any> countsOf(o: JsonObject, key: (String) -> T?): Map<T, Int> =
        o.entries.mapNotNull { (k, v) -> key(k)?.let { it to v.jsonPrimitive.int } }.toMap()

    private fun contexts(minutes: Map<ReportContextKind, Int>): JsonObject = buildJsonObject { minutes.forEach { (kind, n) -> put(kind.name, n) } }

    private fun contextsOf(o: JsonObject): Map<ReportContextKind, Int> = o.entries.associate { (k, v) -> ReportContextKind.valueOf(k) to v.jsonPrimitive.int }

    private fun glucose(g: GlucoseAccumulatorState): JsonObject = buildJsonObject {
        put("layout", g.layoutVersion)
        put("bands", numbers(g.bandMinutes))
        val cells = g.histogram.indices.filter { g.histogram[it] != 0.0 }
        put("histI", buildJsonArray { cells.forEach { add(JsonPrimitive(it)) } })
        put("histV", buildJsonArray { cells.forEach { add(JsonPrimitive(g.histogram[it])) } })
        put("histSize", g.histogram.size)
        put("lbgi", numbers(g.lbgiSum))
        put("hbgi", numbers(g.hbgiSum))
        put("sum", g.weightedSum)
        put("sum2", g.weightedSquareSum)
        put("n", g.readingCount)
    }

    private fun glucoseOf(o: JsonObject): GlucoseAccumulatorState? {
        if (o.int("layout") != GlucoseAccumulator.LAYOUT_VERSION) return null
        val histogram = DoubleArray(o.int("histSize"))
        val index = o.array("histI")
        val value = o.array("histV")
        if (index.size != value.size) return null
        index.indices.forEach { histogram[index[it].jsonPrimitive.int] = value[it].jsonPrimitive.double }
        val state = GlucoseAccumulatorState(
            layoutVersion = o.int("layout"),
            bandMinutes = doublesOf(o.array("bands")),
            histogram = histogram,
            lbgiSum = doublesOf(o.array("lbgi")),
            hbgiSum = doublesOf(o.array("hbgi")),
            weightedSum = o.double("sum"),
            weightedSquareSum = o.double("sum2"),
            readingCount = o.int("n")
        )
        // Fails on another layout of the arrays, so a broken line is built again instead of read wrong.
        GlucoseAccumulator.restore(state)
        return state
    }

    private fun insulin(i: DayInsulin): JsonObject = buildJsonObject {
        put("smb", i.smbUnits); put("smbN", i.smbCount)
        put("series", i.smbSeriesUnits); put("seriesN", i.smbSeriesCount)
        put("user", i.userBolusUnits); put("userN", i.userBolusCount)
        put("prebolus", i.prebolusUnits); put("prebolusN", i.prebolusCount)
        put("basalInsulin", i.basalInsulinUnits); put("extended", i.extendedBolusUnits)
        put("basal", i.basalDeliveredUnits); put("profile", i.basalProfileUnits); put("basalMin", i.basalMinutes)
        put("zeroMin", i.zeroBasalMinutes); put("highMin", i.highTempMinutes)
    }

    private fun insulinOf(o: JsonObject) = DayInsulin(
        smbUnits = o.double("smb"), smbCount = o.int("smbN"),
        smbSeriesUnits = o.double("series"), smbSeriesCount = o.int("seriesN"),
        userBolusUnits = o.double("user"), userBolusCount = o.int("userN"),
        prebolusUnits = o.doubleOrNull("prebolus"), prebolusCount = o["prebolusN"]?.jsonPrimitive?.intOrNull,
        basalInsulinUnits = o.double("basalInsulin"), extendedBolusUnits = o.double("extended"),
        basalDeliveredUnits = o.double("basal"), basalProfileUnits = o.double("profile"), basalMinutes = o.double("basalMin"),
        zeroBasalMinutes = o.double("zeroMin"), highTempMinutes = o.double("highMin")
    )

    private fun numbers(values: DoubleArray): JsonArray = buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }
    private fun doublesOf(array: JsonArray): DoubleArray = DoubleArray(array.size) { array[it].jsonPrimitive.double }

    private fun JsonObject.field(key: String): JsonElement = this[key] ?: throw IllegalArgumentException("missing $key")
    private fun JsonObject.obj(key: String): JsonObject = field(key).jsonObject
    private fun JsonObject.array(key: String): JsonArray = field(key).jsonArray
    private fun JsonObject.int(key: String): Int = field(key).jsonPrimitive.int
    private fun JsonObject.long(key: String): Long = field(key).jsonPrimitive.long
    private fun JsonObject.double(key: String): Double = field(key).jsonPrimitive.double
    private fun JsonObject.doubleOrNull(key: String): Double? = this[key]?.jsonPrimitive?.doubleOrNull
    private fun JsonObject.bool(key: String): Boolean = field(key).jsonPrimitive.boolean
    private fun JsonObject.string(key: String): String = field(key).jsonPrimitive.content
}
