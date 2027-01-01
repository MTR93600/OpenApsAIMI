package app.aaps.plugins.source.libre3.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** A thin round sensor seen from above: one flat disc with a small hole in the middle, no rim. Drawn for AAPS, not a logo. */
val IcPluginLibre3: ImageVector by lazy {
    ImageVector.Builder(
        name = "IcPluginLibre3",
        defaultWidth = 48.dp,
        defaultHeight = 48.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
            // Disc: r = 9.6, with a hole of r = 1.6
            moveTo(2.4f, 12f)
            arcToRelative(9.6f, 9.6f, 0f, true, true, 19.2f, 0f)
            arcToRelative(9.6f, 9.6f, 0f, true, true, -19.2f, 0f)
            close()
            moveTo(10.4f, 12f)
            arcToRelative(1.6f, 1.6f, 0f, true, true, 3.2f, 0f)
            arcToRelative(1.6f, 1.6f, 0f, true, true, -3.2f, 0f)
            close()
        }
    }.build()
}
