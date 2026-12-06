package app.aaps.core.ui

/**
 * The look of the whole app, stored in `StringKey.GeneralUiStyle`. Only the look changes, never what a
 * screen does.
 *
 * [GLASS] is the default: see-through cards over a soft colored background. [CLASSIC] is the plain
 * Material look of earlier versions, and must stay exactly as it was.
 */
enum class UiStyle(val stringValue: String) {
    CLASSIC("classic"),
    GLASS("glass")
    ;

    companion object {

        /** A missing or unknown value gives the default, [GLASS]. */
        fun fromString(name: String?): UiStyle = entries.firstOrNull { it.stringValue == name } ?: GLASS
    }
}
