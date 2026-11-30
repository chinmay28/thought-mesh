package io.github.chinmay28.thoughtmesh.phone

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The web client's inline icons (app/AppLayout.tsx and NotesPage.tsx), the
 * same strokes on the same 24-unit box, tinted by whoever draws them.
 */
object TmIcons {
    private fun circle(cx: Float, cy: Float, r: Float) =
        "M${cx - r},${cy}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0"

    private fun icon(name: String, width: Float = 2f, vararg paths: String): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (p in paths) {
            b.addPath(
                pathData = addPathNodes(p),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return b.build()
    }

    val Notes = icon("notes", 2f, "M6 3h9l4 4v14H6z", "M14 3v5h5", "M9 13h7M9 17h5")
    val Folder = icon("folder", 2f, "M3 7a1 1 0 0 1 1-1h5l2 2h8a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1z")
    val Graph = icon(
        "graph", 2f, circle(6f, 6f, 2.5f), circle(18f, 8f, 2.5f), circle(9f, 18f, 2.5f),
        "M8 7.2 15.6 8M7 8.3l1.4 7.3M16 9.8l-5.3 6.5",
    )
    val Today = icon("today", 2f, "M5 5h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z", "M3 10h18M8 3v4M16 3v4")
    val Sync = icon("sync", 2f, "M17.5 19a4.5 4.5 0 0 0 .9-8.9 6 6 0 0 0-11.7-.6A4 4 0 0 0 7 17.5", "M12 12v8", "m8.8 15.2 3.2-3.2 3.2 3.2")
    val Plus = icon("plus", 2.5f, "M12 5v14M5 12h14")
    val Search = icon("search", 2f, circle(11f, 11f, 7f), "m20 20-3.8-3.8")
    val Back = icon("back", 2f, "M19 12H5M11 18l-6-6 6-6")
    val More = icon("more", 2.5f, "M12 5.5v.01M12 12v.01M12 18.5v.01")
    val Close = icon("close", 2f, "M6 6l12 12M18 6 6 18")
}
