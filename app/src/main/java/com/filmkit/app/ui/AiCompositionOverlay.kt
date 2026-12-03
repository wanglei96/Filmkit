package com.filmkit.app.ui

import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filmkit.app.camera.CompositionCameraState
import com.filmkit.app.composition.CompositionGuidance
import com.filmkit.app.composition.CompositionSession
import com.filmkit.app.composition.CompositionStage
import com.filmkit.app.composition.compositionTargetCentered

@Composable
internal fun rememberAiComposition(
    active: Boolean,
    cancelGeneration: Long,
    allowed: () -> Boolean,
    cancellationNow: () -> Long,
    view: () -> SurfaceView?,
    frameKey: () -> String?,
    frameTime: () -> Long,
    subject: () -> Pair<Float, Float>?,
    camera: () -> CompositionCameraState,
    clampZoom: (Float) -> Float,
    zoomTo: (Float) -> Unit,
    capture: () -> Boolean,
): Pair<CompositionGuidance, CompositionSession> {
    val context = LocalContext.current
    val currentView by rememberUpdatedState(view)
    val currentKey by rememberUpdatedState(frameKey)
    val currentTime by rememberUpdatedState(frameTime)
    val currentSubject by rememberUpdatedState(subject)
    val currentAllowed by rememberUpdatedState(allowed)
    val currentCancelGeneration by rememberUpdatedState(cancellationNow)
    val currentCamera by rememberUpdatedState(camera)
    val currentClamp by rememberUpdatedState(clampZoom)
    val currentZoom by rememberUpdatedState(zoomTo)
    val currentCapture by rememberUpdatedState(capture)
    var guidance by remember { mutableStateOf(CompositionGuidance()) }
    val session = remember(context) {
        CompositionSession(context, { currentView() }, { currentKey() }, { currentTime() },
            { currentSubject() }, { currentAllowed() }, { currentCancelGeneration() },
            { currentCamera() }, { currentClamp(it) }, { currentZoom(it) },
            { currentCapture() }) { guidance = it }
    }
    DisposableEffect(session) { onDispose { session.close() } }
    LaunchedEffect(session, active) { session.setActive(active) }
    LaunchedEffect(session, cancelGeneration) { session.cancel() }
    return guidance to session
}

@Composable
internal fun AiCompositionOverlay(guidance: CompositionGuidance, modifier: Modifier = Modifier) {
    Box(modifier) {
        Canvas(Modifier.fillMaxSize().clipToBounds()) { drawCompositionGuidance(guidance) }
        Text(
            guidance.message,
            color = if (guidance.aligned) Color(0xff99dfb1) else FilmTheme.Cream,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.TopCenter).padding(10.dp)
                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

/** Overlaid near the preview bottom, above the focal-length strip. */
@Composable
internal fun AiCompositionControls(
    guidance: CompositionGuidance,
    session: CompositionSession,
    modifier: Modifier = Modifier,
) {
    val running = guidance.stage in setOf(CompositionStage.LOCKING, CompositionStage.ALIGNING,
        CompositionStage.ZOOMING, CompositionStage.SETTLING, CompositionStage.COUNTDOWN)
    if (!guidance.canStart && !running) return
    val displayedProposalId = guidance.proposalId
    Row(
        modifier.background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
            .padding(horizontal = 8.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (guidance.canStart) {
            Button(
                onClick = { session.startGuidedCapture(displayedProposalId) },
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = FilmTheme.Cream, contentColor = Color.Black),
            ) { Text("使用此构图 · 自动拍摄", fontSize = 15.sp) }
        } else if (running) {
            if (guidance.zoomEquiv > 0f) {
                Text("${guidance.zoomEquiv.toInt()}mm", color = FilmTheme.CreamDim, fontSize = 12.sp)
                Spacer(Modifier.width(12.dp))
            }
            Button(
                onClick = { session.cancel("已取消自动拍摄") },
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = FilmTheme.ChipBorder, contentColor = FilmTheme.Cream),
            ) { Text("取消自动拍摄", fontSize = 15.sp) }
        }
    }
}

/** The target's three quarters and the fixed quarter join at the capture tolerance. */
internal fun DrawScope.drawCompositionGuidance(guidance: CompositionGuidance) {
    val points = guidance.corners.map { Offset(it.first * size.width, it.second * size.height) }
    val tracking = guidance.stage in setOf(CompositionStage.ALIGNING, CompositionStage.ZOOMING,
        CompositionStage.SETTLING, CompositionStage.COUNTDOWN, CompositionStage.CAPTURED)
    val center = Offset(size.width / 2f, size.height / 2f)
    val aligned = tracking && guidance.aligned
    val green = Color(0xff99dfb1)
    val targetColor = if (aligned) green else FilmTheme.Cream
    val fixedColor = if (aligned) green else Color(0xffffcf70)
    val wholeView = guidance.corners.size == 4 &&
        guidance.corners[0] == (0f to 0f) && guidance.corners[1] == (1f to 0f) &&
        guidance.corners[2] == (1f to 1f) && guidance.corners[3] == (0f to 1f)
    if (points.size == 4 && (tracking || !wholeView)) {
        val polygon = Path().apply {
            moveTo(points[0].x, points[0].y)
            points.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        val mask = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
            addPath(polygon)
        }
        drawPath(mask, Color.Black.copy(alpha = 0.28f))
        drawPath(polygon, Color.Black.copy(alpha = 0.65f), style = Stroke(4.dp.toPx()))
        drawPath(polygon, targetColor, style = Stroke(1.5.dp.toPx()))
    }
    // Suggestions are still being compared. Only a locked scene starts alignment.
    if (!tracking) return
    val target = if (points.size == 4) {
        Offset(points.sumOf { it.x.toDouble() }.toFloat() / 4f,
            points.sumOf { it.y.toDouble() }.toFloat() / 4f)
    } else null

    val radius = 28.dp.toPx()
    val diameter = Size(radius * 2f, radius * 2f)
    if (!aligned && target != null && !compositionTargetCentered(target.x / size.width, target.y / size.height)) {
        val direction = target - center
        val unit = direction / direction.getDistance()
        val normal = Offset(-unit.y, unit.x)
        val start = center + unit * 42.dp.toPx()
        val end = center + unit * 80.dp.toPx()
        val arrow = Path().apply {
            moveTo(end.x, end.y)
            val left = end - unit * 13.dp.toPx() + normal * 9.dp.toPx()
            val right = end - unit * 13.dp.toPx() - normal * 9.dp.toPx()
            lineTo(left.x, left.y)
            lineTo(right.x, right.y)
            close()
        }
        drawLine(Color.Black.copy(alpha = 0.85f), start, end, 9.dp.toPx(), StrokeCap.Round)
        drawPath(arrow, Color.Black.copy(alpha = 0.85f), style = Stroke(4.dp.toPx()))
        drawLine(fixedColor, start, end, 4.dp.toPx(), StrokeCap.Round)
        drawPath(arrow, fixedColor)
    }
    // A full faint housing and center dot make the fixed screen anchor identifiable.
    drawCircle(Color.Black.copy(alpha = 0.5f), radius, center, style = Stroke(9.dp.toPx()))
    drawCircle(FilmTheme.Cream.copy(alpha = 0.35f), radius, center, style = Stroke(1.dp.toPx()))
    drawCircle(fixedColor, 2.dp.toPx(), center)
    if (aligned) {
        drawCircle(Color.Black.copy(alpha = 0.6f), radius, center, style = Stroke(9.dp.toPx()))
        drawCircle(green.copy(alpha = 0.22f), radius, center)
        drawCircle(green, radius, center, style = Stroke(5.dp.toPx()))
    } else {
        // The moving 270-degree sector leaves its top-right quarter for the fixed marker.
        val sectors = buildList {
            target?.let { add(Triple(it, 0f to 270f, targetColor)) }
            add(Triple(center, 270f to 90f, fixedColor))
        }
        for ((position, angles, color) in sectors) {
            val topLeft = position - Offset(radius, radius)
            drawArc(Color.Black.copy(alpha = 0.6f), angles.first, angles.second, true,
                topLeft, diameter, style = Stroke(9.dp.toPx()))
            drawArc(color.copy(alpha = 0.22f), angles.first, angles.second, true, topLeft, diameter)
            drawArc(color, angles.first, angles.second, false,
                topLeft, diameter, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
        }
    }
    if (guidance.progress > 0f) {
        val progressRadius = 38.dp.toPx()
        drawArc(green, -90f, 360f * guidance.progress, false,
            topLeft = center - Offset(progressRadius, progressRadius),
            size = Size(progressRadius * 2f, progressRadius * 2f),
            style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
    }
}
