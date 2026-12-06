package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.plugins.aps.openAPSAIMI.report.ReportRecords

/**
 * What a shell of the AIMI engine does for the effects of a tick. Every shell uses this one class
 * (the plugin of the phone, the engine of the plugin API, the simulator, the replay rig), so a kind
 * of effect is applied the same way everywhere. `DetermineBasalaimiSMB2.shellEffectHandlers` makes it.
 *
 * @param reportRecord takes a record of the report journal (`ReportRecords.STREAMS`): the records
 * of the tick, and the count this shell makes when it cannot write a row of the cycle log. Null drops
 * these records: a simulated tick never ran on the pump, so its lines do not belong in the report.
 */
internal class AimiShellEffectHandlers(
    private val reportRecord: ((AimiTickEffect.Record) -> Unit)?,
    private val records: AimiTickRecordWriter,
    private val requests: AimiTickRequestRunner,
    private val notifier: AimiTickNotifier,
) : AimiTickEffectHandlers {

    override fun notify(effect: AimiTickEffect.Notify) = notifier.notify(effect)

    override fun dismiss(effect: AimiTickEffect.Dismiss) = notifier.dismiss(effect)

    override fun record(effect: AimiTickEffect.Record) {
        if (effect.stream in ReportRecords.STREAMS) {
            reportRecord?.invoke(effect)
        } else if (!records.write(effect.stream, effect.payload, reportRecord)) {
            throw UnsupportedOperationException("no writer takes the stream ${effect.stream}")
        }
    }

    override fun request(effect: AimiTickEffect.Request) {
        if (!requests.run(effect.name, effect.payload)) throw UnsupportedOperationException("nothing does the request ${effect.name}")
    }
}
