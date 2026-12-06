package com.booknext.app.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** BookNext 自有图标，线条语言与底部导航保持一致。 */
object BookNextIcons {
    val AiAssistant: ImageVector by lazy {
        ImageVector.Builder(
            name = "BookNextAiAssistant",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(10.5f, 5.5f)
                curveTo(11.1f, 10.2f, 12.9f, 12f, 17.5f, 13.5f)
                curveTo(12.9f, 15f, 11.1f, 16.8f, 10.5f, 21.5f)
                curveTo(9.9f, 16.8f, 8.1f, 15f, 3.5f, 13.5f)
                curveTo(8.1f, 12f, 9.9f, 10.2f, 10.5f, 5.5f)
                close()
            }
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.5f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19f, 2.5f)
                curveTo(19.3f, 4.7f, 20f, 5.5f, 22.2f, 5.9f)
                curveTo(20f, 6.3f, 19.3f, 7.1f, 19f, 9.3f)
                curveTo(18.7f, 7.1f, 18f, 6.3f, 15.8f, 5.9f)
                curveTo(18f, 5.5f, 18.7f, 4.7f, 19f, 2.5f)
                close()
            }
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.3f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19.2f, 15.8f)
                curveTo(19.35f, 17.2f, 19.8f, 17.65f, 21.2f, 17.8f)
                curveTo(19.8f, 17.95f, 19.35f, 18.4f, 19.2f, 19.8f)
                curveTo(19.05f, 18.4f, 18.6f, 17.95f, 17.2f, 17.8f)
                curveTo(18.6f, 17.65f, 19.05f, 17.2f, 19.2f, 15.8f)
                close()
            }
        }.build()
    }

    val ReadingTools: ImageVector by lazy {
        ImageVector.Builder(
            name = "BookNextReadingTools",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(8.5f, 5.5f)
                lineTo(15.5f, 5.5f)
                curveTo(17.16f, 5.5f, 18.5f, 6.84f, 18.5f, 8.5f)
                lineTo(18.5f, 15.5f)
                curveTo(18.5f, 17.16f, 17.16f, 18.5f, 15.5f, 18.5f)
                lineTo(8.5f, 18.5f)
                curveTo(6.84f, 18.5f, 5.5f, 17.16f, 5.5f, 15.5f)
                lineTo(5.5f, 8.5f)
                curveTo(5.5f, 6.84f, 6.84f, 5.5f, 8.5f, 5.5f)
                close()
                moveTo(9.5f, 2.5f)
                lineTo(9.5f, 5.5f)
                moveTo(14.5f, 2.5f)
                lineTo(14.5f, 5.5f)
                moveTo(9.5f, 18.5f)
                lineTo(9.5f, 21.5f)
                moveTo(14.5f, 18.5f)
                lineTo(14.5f, 21.5f)
                moveTo(2.5f, 9.5f)
                lineTo(5.5f, 9.5f)
                moveTo(2.5f, 14.5f)
                lineTo(5.5f, 14.5f)
                moveTo(18.5f, 9.5f)
                lineTo(21.5f, 9.5f)
                moveTo(18.5f, 14.5f)
                lineTo(21.5f, 14.5f)
            }
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(8.8f, 9.5f)
                lineTo(12f, 12f)
                lineTo(8.8f, 14.5f)
                moveTo(13.6f, 14.6f)
                lineTo(16f, 14.6f)
            }
        }.build()
    }
}
