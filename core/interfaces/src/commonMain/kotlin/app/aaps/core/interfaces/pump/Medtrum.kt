package app.aaps.core.interfaces.pump

/**
 * Functionality supported by Medtrum* pumps only
 */
interface Medtrum {

    fun loadEvents(): PumpEnactResult               // events history to build treatments from
    fun setUserOptions(): PumpEnactResult           // set user settings
    fun clearAlarms(): PumpEnactResult              // clear alarms
    fun deactivate(): PumpEnactResult               // deactivate patch
    fun updateTime(): PumpEnactResult               // update time

    /**
     * True when the patch stops itself after three days, which is the `patch_expiration` setting.
     *
     * The status lights ask this because the two cases need different warnings, and only one of
     * them is theirs to give:
     *
     * - **It stops itself.** The pump's own expiry warning already fires, at an hour the user sets
     *   (`pump_expiry_warning_hour`, three days by default). A second warning from the status
     *   lights would say the same thing earlier and for no reason.
     * - **It does not stop itself.** That warning is switched off with the expiry, so nothing warns
     *   at all, and the patch simply runs on. This is the case the status lights are for.
     */
    fun patchStopsOnExpiry(): Boolean
}
