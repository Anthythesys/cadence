package com.cadence.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Icons used across the Cadence UI without adding material-icons-extended:
 * the play arrow comes from the core set, the pause glyph is a tiny local vector.
 */
object CadenceIcons {
    val PlayArrow: ImageVector = Icons.Default.PlayArrow

    /** Two vertical bars in a 24x24 viewport, tinted by the caller. */
    val Pause: ImageVector = ImageVector.Builder(
        name = "Pause",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(
            fill = SolidColor(Color.Black),
            fillAlpha = 1f,
            stroke = null,
            strokeAlpha = 1f,
            strokeLineWidth = 0f,
            strokeLineCap = StrokeCap.Butt,
            strokeLineJoin = StrokeJoin.Miter,
            strokeLineMiter = 4f,
            pathFillType = PathFillType.NonZero
        ) {
            moveTo(6f, 5f)
            lineTo(9f, 5f)
            lineTo(9f, 19f)
            lineTo(6f, 19f)
            close()
            moveTo(15f, 5f)
            lineTo(18f, 5f)
            lineTo(18f, 19f)
            lineTo(15f, 19f)
            close()
        }
    }.build()
}
