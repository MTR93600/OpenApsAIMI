package app.aaps.plugins.source

/**
 * Builds one object the first time something asks, and never before.
 *
 * The iPhone host uses this for `Libre3IosPlatform`. That class opens a `CBCentralManager` in its
 * constructor, which is what asks iOS for Bluetooth. The dependency graph must not be the thing
 * that asks. Call [getOrCreate] from the plugin start path only.
 */
class Libre3LazyPlatform<T>(private val factory: () -> T) {

    private var value: T? = null

    /** True after [getOrCreate] has run. Reading this does not build anything. */
    val isBuilt: Boolean get() = value != null

    /** The object from [factory], created on the first call and reused after that. */
    fun getOrCreate(): T = value ?: factory().also { value = it }
}
