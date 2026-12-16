package app.aaps.plugins.source

/**
 * When the iPhone plugin asks the sensor again after the link dies.
 *
 * The driver has its own ladder of retries. This is the net for the case where that ladder stops.
 * Only a link that died on its own is asked again. A session that somebody ended (the plugin was
 * switched off, the person disconnected) is not.
 *
 * The wait is the same five minutes as `Libre3NativePlugin`'s reconnect watchdog.
 */
internal object Libre3LostLinkWatch {

    /**
     * How long a session may stay down before the plugin asks for a connection itself.
     *
     * Long enough that the driver's own ladder has had its chance, short enough that the person
     * is not left without glucose for a quarter of an hour.
     */
    const val WAIT_MS: Long = 5L * 60L * 1000L

    /** What the plugin should do with the running wait. */
    enum class Order {
        /** Start the wait, replacing one that is already running. */
        ARM,

        /** Drop the wait. Do not ask again. */
        CANCEL,
    }

    /**
     * @param up the session is up.
     * @param linkLost the session went down because the link died. Ignored when [up] is true.
     */
    fun onSession(up: Boolean, linkLost: Boolean): Order =
        if (!up && linkLost) Order.ARM else Order.CANCEL

    /**
     * After the wait, ask again only when the session is still down and a sensor is stored.
     *
     * The driver often brings the session back by itself during the wait. Asking then would open
     * a second session.
     */
    fun shouldAskAgain(sessionUp: Boolean, hasStoredSensor: Boolean): Boolean =
        !sessionUp && hasStoredSensor
}
