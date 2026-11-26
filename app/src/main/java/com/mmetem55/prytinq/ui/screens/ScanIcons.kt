package com.mmetem55.prytinq.ui.screens

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The four scanner-frame corners shared by both scan icons. */
private const val FRAME =
    "M3,5v4h2V5h4V3H5C3.9,3,3,3.9,3,5z M19,3h-4v2h4v4h2V5C21,3.9,20.1,3,19,3z " +
        "M21,19v-4h-2v4h-4v2h4C20.1,21,21,20.1,21,19z M3,19c0,1.1,0.9,2,2,2h4v-2H5v-4H3V19z"

private fun icon(name: String, inner: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
    addPath(PathParser().parsePathString(FRAME + " " + inner).toNodes(), fill = SolidColor(Color.Black))
}.build()

/** Scanner frame with text lines inside. */
val ScanDocumentIcon: ImageVector by lazy { icon("ScanDocument", "M7,7h10v2H7z M7,11h10v2H7z M7,15h6v2H7z") }

/** The same scanner frame with a photo (sun and mountains) inside. */
val ScanPhotoIcon: ImageVector by lazy {
    icon("ScanPhoto", "M7,17l3.2,-4.4l2.3,2.9l1.6,-2.1L17,17z M13.9,9.2a1.3,1.3 0 1,0 2.6,0a1.3,1.3 0 1,0 -2.6,0z")
}
