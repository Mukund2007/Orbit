package com.ecosync.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object EcoSyncIcons {
    val MacLaptop: ImageVector by lazy {
        ImageVector.Builder(
            name = "MacLaptop",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6.5f)
                curveTo(4f, 5.4f, 4.9f, 4.5f, 6f, 4.5f)
                horizontalLineTo(18f)
                curveTo(19.1f, 4.5f, 20f, 5.4f, 20f, 6.5f)
                verticalLineTo(15.5f)
                horizontalLineTo(4f)
                close()
                moveTo(2f, 18.5f)
                horizontalLineTo(22f)
            }
        }.build()
    }

    val Clipboard: ImageVector by lazy {
        ImageVector.Builder(
            name = "Clipboard",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 4.5f)
                horizontalLineTo(15f)
                verticalLineTo(6.5f)
                curveTo(15f, 7.05f, 14.55f, 7.5f, 14f, 7.5f)
                horizontalLineTo(10f)
                curveTo(9.45f, 7.5f, 9f, 7.05f, 9f, 6.5f)
                close()
                moveTo(9f, 5.5f)
                horizontalLineTo(7f)
                curveTo(5.9f, 5.5f, 5f, 6.4f, 5f, 7.5f)
                verticalLineTo(18.5f)
                curveTo(5f, 19.6f, 5.9f, 20.5f, 7f, 20.5f)
                horizontalLineTo(17f)
                curveTo(18.1f, 20.5f, 19f, 19.6f, 19f, 18.5f)
                verticalLineTo(7.5f)
                curveTo(19f, 6.4f, 18.1f, 5.5f, 17f, 5.5f)
                horizontalLineTo(15f)
            }
        }.build()
    }

    val Wallpaper: ImageVector by lazy {
        ImageVector.Builder(
            name = "Wallpaper",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6f)
                curveTo(4f, 4.9f, 4.9f, 4f, 6f, 4f)
                horizontalLineTo(18f)
                curveTo(19.1f, 4f, 20f, 4.9f, 20f, 6f)
                verticalLineTo(18f)
                curveTo(20f, 19.1f, 19.1f, 20f, 18f, 20f)
                horizontalLineTo(6f)
                curveTo(4.9f, 20f, 4f, 19.1f, 4f, 18f)
                close()
                moveTo(5f, 16f)
                lineTo(9.5f, 11.5f)
                lineTo(13.5f, 15.5f)
                lineTo(16f, 13f)
                lineTo(19f, 16f)
            }
        }.build()
    }

    val VolumeUp: ImageVector by lazy {
        ImageVector.Builder(
            name = "VolumeUp",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(11f, 5f)
                lineTo(6f, 9f)
                horizontalLineTo(3f)
                verticalLineTo(15f)
                horizontalLineTo(6f)
                lineTo(11f, 19f)
                close()
                moveTo(15.5f, 8.8f)
                curveTo(16.7f, 10.1f, 16.7f, 13.9f, 15.5f, 15.2f)
                moveTo(18.5f, 6.2f)
                curveTo(20.8f, 9f, 20.8f, 15f, 18.5f, 17.8f)
            }
        }.build()
    }

    val VolumeOff: ImageVector by lazy {
        ImageVector.Builder(
            name = "VolumeOff",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(11f, 5f)
                lineTo(6f, 9f)
                horizontalLineTo(3f)
                verticalLineTo(15f)
                horizontalLineTo(6f)
                lineTo(11f, 19f)
                close()
                moveTo(16f, 9.5f)
                lineTo(20.5f, 14.5f)
                moveTo(20.5f, 9.5f)
                lineTo(16f, 14.5f)
            }
        }.build()
    }

    val Brightness: ImageVector by lazy {
        ImageVector.Builder(
            name = "Brightness",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 8f)
                curveTo(14.21f, 8f, 16f, 9.79f, 16f, 12f)
                curveTo(16f, 14.21f, 14.21f, 16f, 12f, 16f)
                curveTo(9.79f, 16f, 8f, 14.21f, 8f, 12f)
                curveTo(8f, 9.79f, 9.79f, 8f, 12f, 8f)
                close()
                moveTo(12f, 3f)
                verticalLineTo(5f)
                moveTo(12f, 19f)
                verticalLineTo(21f)
                moveTo(3f, 12f)
                horizontalLineTo(5f)
                moveTo(19f, 12f)
                horizontalLineTo(21f)
                moveTo(5.6f, 5.6f)
                lineTo(7.1f, 7.1f)
                moveTo(16.9f, 16.9f)
                lineTo(18.4f, 18.4f)
                moveTo(18.4f, 5.6f)
                lineTo(16.9f, 7.1f)
                moveTo(7.1f, 16.9f)
                lineTo(5.6f, 18.4f)
            }
        }.build()
    }

    val Bolt: ImageVector by lazy {
        ImageVector.Builder(
            name = "Bolt",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
            ) {
                moveTo(13f, 2f)
                lineTo(5f, 13.5f)
                horizontalLineTo(11.5f)
                lineTo(10.5f, 22f)
                lineTo(19f, 10f)
                horizontalLineTo(12.5f)
                close()
            }
        }.build()
    }

    val Battery: ImageVector by lazy {
        ImageVector.Builder(
            name = "Battery",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 8.5f)
                curveTo(4f, 7.67f, 4.67f, 7f, 5.5f, 7f)
                horizontalLineTo(16.5f)
                curveTo(17.33f, 7f, 18f, 7.67f, 18f, 8.5f)
                verticalLineTo(15.5f)
                curveTo(18f, 16.33f, 17.33f, 17f, 16.5f, 17f)
                horizontalLineTo(5.5f)
                curveTo(4.67f, 17f, 4f, 16.33f, 4f, 15.5f)
                close()
                moveTo(20f, 10.5f)
                verticalLineTo(13.5f)
            }
        }.build()
    }
}
