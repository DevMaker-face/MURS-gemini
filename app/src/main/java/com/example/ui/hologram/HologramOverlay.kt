package com.example.ui.hologram

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Danger
import com.example.ui.theme.Ink
import com.example.ui.theme.Muted
import com.example.ui.theme.StageTeal
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay

private const val PARTICLES = 12

/**
 * La pantalla holográfica de la PC de MUR (Fase holograma): cuando MUR trabaja
 * en su PC (tools pc_* / model_*), el estudio proyecta un panel de luz con lo
 * que está haciendo — como si MUR operara un teclado de luz flotante.
 *
 * Rollback: se apaga con el switch de la ventana PC (config `hologramEnabled`)
 * o el botón Holo del panel; todo el pipeline vive en ui/hologram y las
 * emisiones van en runCatching, así que un fallo aquí nunca toca al agente.
 */
@Composable
fun HologramStage(
    enabled: Boolean,
    animationsEnabled: Boolean = true,
    onOpenPc: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val session by HologramBus.session.collectAsState()
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(enabled, session.active, session.pinned, session.lastEventAt) {
        when {
            !enabled -> visible = false
            session.pinned -> visible = true
            session.active -> {
                visible = true
                delay(HologramSessionLogic.AUTO_HIDE_MS)
                // Si hubo un evento nuevo durante la espera, el efecto se
                // reinicia solo; si no, se oculta.
                visible = HologramSessionLogic.isVisible(
                    HologramBus.session.value,
                    System.currentTimeMillis(),
                    enabled,
                )
            }
            else -> visible = false
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(320)) + scaleIn(tween(380), initialScale = 0.9f) + slideInVertically { -it / 4 },
        exit = fadeOut(tween(450)) + scaleOut(tween(400), targetScale = 0.95f),
        modifier = modifier,
    ) {
        HologramPanel(
            session = session,
            animationsEnabled = animationsEnabled,
            onOpenPc = onOpenPc,
        )
    }
}

@Composable
private fun HologramPanel(
    session: HologramSession,
    animationsEnabled: Boolean,
    onOpenPc: () -> Unit,
) {
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isResumed = true
                Lifecycle.Event.ON_PAUSE -> isResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var flicker by remember { mutableFloatStateOf(0.95f) }
    var tick by remember { mutableFloatStateOf(0f) }
    var ripple by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(animationsEnabled, isResumed) {
        if (!animationsEnabled || !isResumed) {
            flicker = 0.94f
            ripple = 1f
            return@LaunchedEffect
        }
        while (true) {
            flicker = if (Random.nextInt(18) == 0) {
                0.62f + Random.nextFloat() * 0.14f
            } else {
                0.86f + Random.nextFloat() * 0.14f
            }
            tick += 0.065f
            if (ripple < 1f) ripple = (ripple + 0.11f).coerceAtMost(1f)
            delay(68)
        }
    }
    LaunchedEffect(session.eventCount, animationsEnabled) {
        if (session.eventCount > 0 && animationsEnabled) ripple = 0f
    }

    // Teclado holográfico: se enciende con cada pulsación de MUR.
    val litKeys = remember(session.eventCount) { List(18) { Random.nextInt(3) == 0 } }

    val machineLabel = session.machine.takeIf { it.isNotBlank() && it != "local" } ?: "disco local"
    val scrollState = rememberScrollState()
    LaunchedEffect(session.lines.size) { scrollState.scrollTo(scrollState.maxValue) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.testTag("hologram_stage"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .graphicsLayer {
                    alpha = flicker
                    rotationX = -5f
                    // Efecto espejo: la proyección de la PC de MUR se ve
                    // revertida desde el lado de la persona, como el reflejo
                    // de su pantalla (la lectura nítida vive en la ventana PC).
                    scaleX = -1f
                    cameraDistance = 14 * density.density
                }
                .shadow(26.dp, RoundedCornerShape(18.dp), ambientColor = Aqua, spotColor = Aqua)
                .clip(RoundedCornerShape(18.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Aqua.copy(alpha = 0.12f),
                            Ink.copy(alpha = 0.80f),
                            StageTeal.copy(alpha = 0.16f),
                        ),
                    ),
                )
                .border(1.2.dp, Aqua.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                .clickable(onClick = onOpenPc)
                .testTag("hologram_panel"),
        ) {
            Canvas(Modifier.matchParentSize()) {
                drawHologramDecorations(tick = tick, ripple = ripple)
            }

            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // --- Cabecera ---
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val pulse = rememberInfiniteTransition(label = "holo-pulse")
                    val dotAlpha by pulse.animateFloat(
                        initialValue = 0.35f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
                        label = "dot-alpha",
                    )
                    Canvas(Modifier.size(9.dp)) {
                        drawCircle(Aqua.copy(alpha = dotAlpha), radius = size.minDimension / 2f)
                        drawCircle(
                            Aqua.copy(alpha = dotAlpha * 0.35f),
                            radius = size.minDimension / 2f + 3.dp.toPx(),
                            style = DrawStroke(width = 2.dp.toPx()),
                        )
                    }
                    Text(
                        text = "PC DE MUR",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        color = Aqua,
                        style = TextStyle(shadow = Shadow(color = Aqua, blurRadius = 12f)),
                    )
                    Text(
                        text = "· $machineLabel",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = Muted,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = if (session.active) "TRABAJANDO…" else "EN LÍNEA",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = if (session.active) CopperHot else Muted,
                    )
                }

                // --- Feed de actividad (la "pantalla" de la PC) ---
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 150.dp, max = 220.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(scrollState),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        if (session.lines.isEmpty()) {
                            Text(
                                text = "PC en reposo… pídele a MUR que programue algo.",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = Muted,
                            )
                        }
                        session.lines.forEach { line ->
                            val (color, prefix) = lineStyle(line.kind)
                            Text(
                                text = prefix + line.text,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = color,
                                style = TextStyle(shadow = Shadow(color = color.copy(alpha = 0.75f), blurRadius = 6f)),
                            )
                        }
                    }
                }

                // --- Teclado holográfico ---
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(9.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    repeat(18) { index ->
                        val lit = litKeys.getOrElse(index) { false }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp))
                                .background(if (lit) Aqua.copy(alpha = 0.85f) else Aqua.copy(alpha = 0.16f)),
                        )
                    }
                }

                Text(
                    text = "MUR opera el holograma · tócalo para abrir su ventana PC",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    color = Muted,
                )
            }
        }

        // --- Base de proyección (la luz que sale de la PC de MUR) ---
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .height(24.dp),
        ) {
            drawProjectionBase(tick = tick)
        }
    }
}

/** Colores y prefijos ASCII del feed según el tipo de línea. */
private fun lineStyle(kind: HoloLineKind): Pair<Color, String> = when (kind) {
    HoloLineKind.COMMAND -> Aqua to "> "
    HoloLineKind.OUTPUT -> Bone to "  "
    HoloLineKind.FILE -> CopperHot to "# "
    HoloLineKind.DOC -> CopperHot to "* "
    HoloLineKind.INFO -> Muted to ". "
    HoloLineKind.SUCCESS -> Aqua to "+ "
    HoloLineKind.ERROR -> Danger to "! "
}

/** Decoración del panel: scanlines, banda de barrido, partículas, corchetes y onda de toque. */
private fun DrawScope.drawHologramDecorations(tick: Float, ripple: Float) {
    // Scanlines horizontales que derivan lentamente.
    val spacing = 7.dp.toPx()
    var y = (tick * 10f) % spacing
    while (y < size.height) {
        drawLine(Aqua.copy(alpha = 0.05f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        y += spacing
    }

    // Banda de barrido que baja por la pantalla.
    val bandHeight = 44.dp.toPx()
    val bandY = ((tick * 34f) % (size.height + bandHeight)) - bandHeight
    drawRect(
        brush = Brush.verticalGradient(
            0f to Color.Transparent,
            0.5f to Aqua.copy(alpha = 0.07f),
            1f to Color.Transparent,
        ),
        topLeft = Offset(0f, bandY),
        size = Size(size.width, bandHeight),
    )

    // Partículas de luz flotando hacia arriba.
    for (i in 0 until PARTICLES) {
        val seed = i * 0.618033f + 0.13f
        val px = ((seed + tick * (0.015f + (i % 3) * 0.008f)) % 1f) * size.width
        val py = size.height - (((seed * 7f + tick * (0.045f + (i % 4) * 0.015f)) % 1f) * size.height)
        val alpha = 0.12f + 0.3f * (0.5f + 0.5f * sin(tick * 2f + seed * 10f))
        drawCircle(Aqua.copy(alpha = alpha), radius = 1.4.dp.toPx(), center = Offset(px, py))
    }

    // Corchetes de esquina estilo HUD.
    val arm = 18.dp.toPx()
    val inset = 6.dp.toPx()
    val bracket = Aqua.copy(alpha = 0.9f)
    val stroke = 2.dp.toPx()
    drawLine(bracket, Offset(inset, inset), Offset(inset + arm, inset), stroke)
    drawLine(bracket, Offset(inset, inset), Offset(inset, inset + arm), stroke)
    drawLine(bracket, Offset(size.width - inset, inset), Offset(size.width - inset - arm, inset), stroke)
    drawLine(bracket, Offset(size.width - inset, inset), Offset(size.width - inset, inset + arm), stroke)
    drawLine(bracket, Offset(inset, size.height - inset), Offset(inset + arm, size.height - inset), stroke)
    drawLine(bracket, Offset(inset, size.height - inset), Offset(inset, size.height - inset - arm), stroke)
    drawLine(bracket, Offset(size.width - inset, size.height - inset), Offset(size.width - inset - arm, size.height - inset), stroke)
    drawLine(bracket, Offset(size.width - inset, size.height - inset), Offset(size.width - inset, size.height - inset - arm), stroke)

    // Onda de toque: MUR (o la persona) toca el holograma.
    if (ripple < 1f) {
        drawCircle(
            color = Aqua.copy(alpha = (1f - ripple) * 0.5f),
            radius = size.minDimension * 0.7f * ripple,
            center = Offset(size.width * 0.72f, size.height * 0.45f),
            style = DrawStroke(width = 2.dp.toPx()),
        )
    }
}

/** Cono de luz + rejilla en perspectiva bajo el panel: la proyección. */
private fun DrawScope.drawProjectionBase(tick: Float) {
    val cx = size.width / 2f
    drawRect(
        brush = Brush.verticalGradient(
            0f to Aqua.copy(alpha = 0.14f),
            1f to Color.Transparent,
        ),
        topLeft = Offset(cx - size.width * 0.3f, 0f),
        size = Size(size.width * 0.6f, size.height),
    )
    val pulse = 0.75f + 0.25f * (0.5f + 0.5f * sin(tick * 1.5f))
    drawOval(
        brush = Brush.radialGradient(
            colors = listOf(Aqua.copy(alpha = 0.45f * pulse), Color.Transparent),
            center = Offset(cx, size.height * 0.6f),
            radius = size.width * 0.28f,
        ),
        topLeft = Offset(cx - size.width * 0.34f, size.height * 0.1f),
        size = Size(size.width * 0.68f, size.height),
    )
    val grid = Aqua.copy(alpha = 0.16f)
    val steps = 7
    for (i in 0..steps) {
        val x = size.width * (i.toFloat() / steps)
        drawLine(grid, Offset(cx, size.height * 0.5f), Offset(x, size.height), strokeWidth = 1f)
    }
    drawLine(grid, Offset(0f, size.height * 0.8f), Offset(size.width, size.height * 0.8f), strokeWidth = 1f)
}