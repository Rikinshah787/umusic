package local.umusic.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The few glyphs the watch app needs, drawn on a 24 x 24 grid. */
object Glyphs {
    val Play = glyph("M7,4 L20,12 L7,20 Z")
    val Pause = glyph("M6,4 H10 V20 H6 Z M14,4 H18 V20 H14 Z")
    val Next = glyph("M5,5 L15,12 L5,19 Z M16,5 H19 V19 H16 Z")
    val Previous = glyph("M19,5 L9,12 L19,19 Z M5,5 H8 V19 H5 Z")
    val Heart = glyph("M12,21 L4,13 A5,5 0 0 1 12,6.5 A5,5 0 0 1 20,13 Z")
    val Output = glyph("M4,9 H8 L13,5 V19 L8,15 H4 Z M16,8 H18 V16 H16 Z M20,5 H22 V19 H20 Z")

    private fun glyph(path: String): ImageVector =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(addPathNodes(path), fill = SolidColor(Color.White))
            .build()
}
