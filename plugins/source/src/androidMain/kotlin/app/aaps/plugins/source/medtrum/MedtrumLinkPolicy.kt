package app.aaps.plugins.source.medtrum

class MedtrumReconnectPolicy(private val maxDirectFailures: Int = DEFAULT_MAX_DIRECT_FAILURES) {

    enum class Route { DIRECT, SCAN }

    companion object {
        const val DEFAULT_MAX_DIRECT_FAILURES = 3
    }

    var route: Route = Route.DIRECT
        private set

    private var directFailures = 0

    fun onConnected() {
        directFailures = 0
        route = Route.DIRECT
    }

    fun onLinkLost(): Route {
        directFailures = 0
        route = Route.DIRECT
        return route
    }

    fun onAttemptFailed(): Route {
        if (route == Route.SCAN) {
            route = Route.DIRECT
            directFailures = 0
            return route
        }
        directFailures++
        if (directFailures >= maxDirectFailures) {
            route = Route.SCAN
            directFailures = 0
        }
        return route
    }
}

class MedtrumAuthSession(storedLegacy: Boolean) {

    var legacy: Boolean = storedLegacy
        private set

    private var switched = false

    fun onRejected(): Boolean {
        if (switched) return false
        switched = true
        legacy = !legacy
        return true
    }
}