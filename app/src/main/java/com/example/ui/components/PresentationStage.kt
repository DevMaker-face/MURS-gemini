package com.example.ui.components

import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.browser.BrowserState
import com.example.browser.MurBrowserController
import com.example.browser.StudioWorkspaceMode
import com.example.domain.PresentationContent
import com.example.domain.PresentationSourceKind
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Danger
import com.example.ui.theme.DisplaySerifFamily
import com.example.ui.theme.Ink
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PresentationStage(
    presentation: PresentationContent,
    browserState: BrowserState,
    browserController: MurBrowserController,
    isWide: Boolean,
    hasBrowserContent: Boolean,
    hasWorkspaceFiles: Boolean,
    onSwitchSource: (PresentationSourceKind) -> Unit,
    onSelectSlide: (Int) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Plain Box backdrop (no clip/shadowElevation) so AndroidView(WebView) renders crisply
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Ink, StageMid, Ink2),
                ),
            )
            .testTag("presentation_stage"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(
                    start = 12.dp,
                    end = if (isWide) 216.dp else 12.dp,
                    top = 8.dp,
                    bottom = if (isWide) 16.dp else 212.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PresentationHeader(
                presentation = presentation,
                onExit = onExit,
            )

            PresentationSourceBar(
                activeKind = presentation.kind,
                hasBrowserContent = hasBrowserContent,
                hasWorkspaceFiles = hasWorkspaceFiles,
                onSwitchSource = onSwitchSource,
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Ink2, RoundedCornerShape(18.dp))
                    .border(1.dp, Aqua.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                    .padding(2.dp),
            ) {
                when {
                    presentation.isLoading -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(color = Aqua, modifier = Modifier.size(32.dp))
                            Text(
                                text = "Cargando contenido para presentar…",
                                color = Muted,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }

                    presentation.kind == PresentationSourceKind.BROWSER -> {
                        PresentationBrowserPane(
                            presentation = presentation,
                            browserState = browserState,
                            browserController = browserController,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    presentation.kind == PresentationSourceKind.CODE -> {
                        val activeText = presentation.slides.getOrNull(presentation.currentSlideIndex)
                            ?: presentation.body
                        PresentationCodePane(
                            codeText = activeText,
                            title = presentation.filePath.ifBlank { presentation.title },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    else -> {
                        PresentationDocumentPane(
                            presentation = presentation,
                            onSelectSlide = onSelectSlide,
                            onSwitchSource = onSwitchSource,
                            hasBrowserContent = hasBrowserContent,
                            hasWorkspaceFiles = hasWorkspaceFiles,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PresentationHeader(
    presentation: PresentationContent,
    onExit: () -> Unit,
) {
    val badgeText = presentation.kind.badgeLabel
    val displayTitle = presentation.title.ifBlank {
        when (presentation.kind) {
            PresentationSourceKind.BROWSER -> "Navegador en vivo"
            PresentationSourceKind.CODE -> "Código en pantalla"
            PresentationSourceKind.FILE -> presentation.filePath.substringAfterLast('/').ifBlank { "Archivo de PC" }
            PresentationSourceKind.SLIDES -> "Presentación"
            else -> "Contenido en vivo"
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Ink.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
            .border(1.dp, Line, RoundedCornerShape(16.dp))
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(Aqua),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "EN VIVO · PRESENTACIÓN",
                    color = Aqua,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                )
                Box(
                    modifier = Modifier
                        .background(Aqua.copy(alpha = 0.16f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = badgeText,
                        color = Aqua,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            Text(
                text = displayTitle,
                color = Bone,
                fontSize = 15.sp,
                fontFamily = DisplaySerifFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Button(
            onClick = onExit,
            colors = ButtonDefaults.buttonColors(containerColor = Copper, contentColor = Bone),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("exit_presentation_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Salir del modo presentación",
                tint = Bone,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Salir", color = Bone, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun PresentationSourceBar(
    activeKind: PresentationSourceKind,
    hasBrowserContent: Boolean,
    hasWorkspaceFiles: Boolean,
    onSwitchSource: (PresentationSourceKind) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SourceChip(
            label = "Web en vivo",
            icon = Icons.Filled.Language,
            selected = activeKind == PresentationSourceKind.BROWSER,
            accent = if (hasBrowserContent) Aqua else Muted,
            testTag = "presentation_source_browser",
            onClick = { onSwitchSource(PresentationSourceKind.BROWSER) },
        )
        SourceChip(
            label = "Archivo PC",
            icon = Icons.Filled.FolderOpen,
            selected = activeKind == PresentationSourceKind.FILE || activeKind == PresentationSourceKind.CODE,
            accent = if (hasWorkspaceFiles) CopperHot else Muted,
            testTag = "presentation_source_file",
            onClick = { onSwitchSource(PresentationSourceKind.FILE) },
        )
        SourceChip(
            label = "Resumen",
            icon = Icons.Filled.Description,
            selected = activeKind == PresentationSourceKind.DOCUMENT || activeKind == PresentationSourceKind.SLIDES,
            accent = Aqua,
            testTag = "presentation_source_document",
            onClick = { onSwitchSource(PresentationSourceKind.DOCUMENT) },
        )
    }
}

@Composable
private fun SourceChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    accent: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) accent.copy(alpha = 0.20f) else Ink.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, if (selected) accent else Line),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 48.dp)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) accent else Muted,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                color = if (selected) Bone else Muted,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}

@Composable
private fun PresentationBrowserPane(
    presentation: PresentationContent,
    browserState: BrowserState,
    browserController: MurBrowserController,
    modifier: Modifier = Modifier,
) {
    val hostContext = LocalContext.current
    val scope = rememberCoroutineScope()
    var attachedWebView by remember { mutableStateOf<android.webkit.WebView?>(null) }

    LaunchedEffect(browserState.url, presentation.url) {
        attachedWebView = withContext(Dispatchers.Main) {
            browserController.acquireWebView(hostContext)
        }
    }

    val hostLabel = remember(browserState.url, browserState.title, presentation.url) {
        val target = browserState.url.ifBlank { presentation.url }
        val host = runCatching { Uri.parse(target).host.orEmpty() }.getOrDefault("").removePrefix("www.")
        when {
            browserState.title.isNotBlank() && !browserState.title.equals("Navegador", ignoreCase = true) ->
                browserState.title
            host.isNotBlank() -> host
            else -> target.ifBlank { "Navegador en vivo" }
        }
    }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Ink, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { scope.launch { browserController.goBackUser() } },
                enabled = browserState.canGoBack,
                modifier = Modifier.testTag("presentation_browser_back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Atrás",
                    tint = if (browserState.canGoBack) Bone else Muted.copy(alpha = 0.4f),
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(
                onClick = { scope.launch { browserController.reloadUser() } },
                modifier = Modifier.testTag("presentation_browser_reload"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Recargar",
                    tint = Bone,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = hostLabel,
                color = Bone,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp),
            )
            if (browserState.studioMode == StudioWorkspaceMode.VIDEO || browserState.isAdPlaying) {
                IconButton(
                    onClick = { scope.launch { browserController.skipAdsNow() } },
                    modifier = Modifier.testTag("presentation_browser_skip_ad"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Saltar anuncio",
                        tint = CopperHot,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            IconButton(
                onClick = { browserController.openExternal(browserState.url.ifBlank { presentation.url }) },
                modifier = Modifier.testTag("presentation_browser_external"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Abrir fuera",
                    tint = Aqua,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        if (browserState.isLoading) {
            LinearProgressIndicator(
                color = Aqua,
                trackColor = Line,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
            )
        }

        // Plain Box (no Surface/clip/shadowElevation) so WebView renders reliably alongside Filament TextureView
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.White),
        ) {
            val wv = attachedWebView
            if (wv != null) {
                key(wv) {
                    AndroidView(
                        factory = { ctx ->
                            FrameLayout(ctx).also { container ->
                                browserController.attachToContainer(container, wv)
                            }
                        },
                        update = { container ->
                            if (wv.parent !== container) {
                                browserController.attachToContainer(container, wv)
                            }
                        },
                        onRelease = { container ->
                            browserController.releaseFromContainer(container)
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("presentation_browser_webview"),
                    )
                }
            }
        }
    }
}

@Composable
private fun PresentationCodePane(
    codeText: String,
    title: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val cleanedCode = remember(codeText) { stripOuterCodeFence(codeText) }
    val lines = remember(cleanedCode) { cleanedCode.lines() }

    Column(modifier = modifier.background(Ink, RoundedCornerShape(16.dp))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Ink2, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Code,
                contentDescription = null,
                tint = CopperHot,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = title.ifBlank { "Código" },
                color = Bone,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    clipboard.setText(AnnotatedString(cleanedCode))
                    Toast.makeText(context, "Código copiado.", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.testTag("presentation_code_copy_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = "Copiar código",
                    tint = Aqua,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                lines.forEachIndexed { idx, line ->
                    Row {
                        Text(
                            text = (idx + 1).toString().padStart(3, ' '),
                            color = Muted.copy(alpha = 0.55f),
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                        Text(
                            text = line.ifEmpty { " " },
                            color = Bone,
                            fontSize = 12.5.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PresentationDocumentPane(
    presentation: PresentationContent,
    onSelectSlide: (Int) -> Unit,
    onSwitchSource: (PresentationSourceKind) -> Unit,
    hasBrowserContent: Boolean,
    hasWorkspaceFiles: Boolean,
    modifier: Modifier = Modifier,
) {
    val slides = presentation.slides
    val safeIndex = if (slides.isNotEmpty()) presentation.currentSlideIndex.coerceIn(0, slides.lastIndex) else 0
    val activeBody = when {
        slides.isNotEmpty() -> slides[safeIndex]
        presentation.body.isNotBlank() -> presentation.body
        else -> ""
    }

    Column(modifier = modifier.padding(14.dp)) {
        if (!presentation.errorMessage.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .background(Danger.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                    .border(1.dp, Danger.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .padding(10.dp),
            ) {
                Text(
                    text = presentation.errorMessage,
                    color = Bone,
                    fontSize = 12.sp,
                )
            }
        }

        if (presentation.sourceLabel.isNotBlank() || presentation.filePath.isNotBlank() || presentation.embeddedImageCount > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (slides.size > 1) Icons.Filled.Slideshow else Icons.Filled.Description,
                    contentDescription = null,
                    tint = Aqua,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = presentation.filePath.ifBlank { presentation.sourceLabel },
                    color = Muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (presentation.embeddedImageCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Aqua.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, Aqua.copy(alpha = 0.4f)),
                    ) {
                        Text(
                            text = "${if (presentation.verifiedOffline) "✓ Offline" else "Incrustadas"} · ${presentation.embeddedImageCount} img",
                            color = Aqua,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        }

        val activeStructured = presentation.structuredSlides.getOrNull(safeIndex)
        if (activeBody.isBlank() && (activeStructured == null || activeStructured.embeddedImages.isEmpty())) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Filled.Slideshow,
                    contentDescription = null,
                    tint = Aqua.copy(alpha = 0.65f),
                    modifier = Modifier.size(44.dp),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Aún no hay contenido proyectado",
                    color = Bone,
                    fontSize = 16.sp,
                    fontFamily = DisplaySerifFamily,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Pide a MUR que muestre una web, un archivo de tu PC o una explicación en diapositivas.",
                    color = Muted,
                    fontSize = 13.sp,
                )
                Spacer(modifier = Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (hasBrowserContent) {
                        OutlinedButton(
                            onClick = { onSwitchSource(PresentationSourceKind.BROWSER) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Ver Web", color = Aqua)
                        }
                    }
                    if (hasWorkspaceFiles) {
                        OutlinedButton(
                            onClick = { onSwitchSource(PresentationSourceKind.FILE) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Abrir archivo PC", color = CopperHot)
                        }
                    }
                }
            }
        } else {
            val scrollState = rememberScrollState()
            LaunchedEffect(safeIndex, activeBody) {
                scrollState.scrollTo(0)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                activeStructured?.embeddedImages?.forEach { img ->
                    EmbeddedSlideImageCard(
                        localPath = img.localPath,
                        alt = img.alt,
                        origin = img.origin,
                    )
                }
                MarkdownLiteBlock(text = activeBody)
                if (presentation.verificationNote.isNotBlank() && safeIndex == (slides.lastIndex.coerceAtLeast(0))) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Ink,
                        border = BorderStroke(1.dp, Aqua.copy(alpha = 0.28f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = presentation.verificationNote,
                            color = Muted,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }
        }

        if (slides.size > 1) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Ink, RoundedCornerShape(12.dp))
                    .border(1.dp, Line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                OutlinedButton(
                    onClick = { onSelectSlide(safeIndex - 1) },
                    enabled = safeIndex > 0,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("presentation_slide_prev"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.NavigateBefore,
                        contentDescription = "Diapositiva anterior",
                        tint = if (safeIndex > 0) Bone else Muted.copy(alpha = 0.4f),
                        modifier = Modifier.size(18.dp),
                    )
                    Text("Anterior", color = if (safeIndex > 0) Bone else Muted.copy(alpha = 0.4f), fontSize = 12.sp)
                }

                Text(
                    text = "${safeIndex + 1} / ${slides.size}",
                    color = Aqua,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("presentation_slide_indicator"),
                )

                OutlinedButton(
                    onClick = { onSelectSlide(safeIndex + 1) },
                    enabled = safeIndex < slides.lastIndex,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("presentation_slide_next"),
                ) {
                    Text("Siguiente", color = if (safeIndex < slides.lastIndex) Bone else Muted.copy(alpha = 0.4f), fontSize = 12.sp)
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.NavigateNext,
                        contentDescription = "Diapositiva siguiente",
                        tint = if (safeIndex < slides.lastIndex) Bone else Muted.copy(alpha = 0.4f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownLiteBlock(text: String) {
    val lines = remember(text) { text.lines() }
    var inCodeFence = false
    val codeBuffer = mutableListOf<String>()

    @Composable
    fun renderCodeBuffer(code: String) {
        if (code.isBlank()) return
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Ink, RoundedCornerShape(10.dp))
                .border(1.dp, Line, RoundedCornerShape(10.dp))
                .horizontalScroll(rememberScrollState())
                .padding(10.dp),
        ) {
            Text(
                text = code.trimEnd(),
                color = Bone,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }

    lines.forEach { raw ->
        val trimmed = raw.trim()
        if (trimmed.startsWith("```")) {
            if (!inCodeFence) {
                inCodeFence = true
                codeBuffer.clear()
            } else {
                inCodeFence = false
                renderCodeBuffer(codeBuffer.joinToString("\n"))
                codeBuffer.clear()
            }
            return@forEach
        }
        if (inCodeFence) {
            codeBuffer += raw
            return@forEach
        }
        when {
            trimmed.isEmpty() -> Spacer(modifier = Modifier.height(4.dp))
            trimmed.startsWith("### ") -> Text(
                text = parseInlineBold(trimmed.removePrefix("### ").trim()),
                color = Aqua,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp),
            )
            trimmed.startsWith("## ") -> Text(
                text = parseInlineBold(trimmed.removePrefix("## ").trim()),
                color = Bone,
                fontSize = 18.sp,
                fontFamily = DisplaySerifFamily,
                modifier = Modifier.padding(top = 8.dp),
            )
            trimmed.startsWith("# ") -> Text(
                text = parseInlineBold(trimmed.removePrefix("# ").trim()),
                color = Bone,
                fontSize = 22.sp,
                fontFamily = DisplaySerifFamily,
                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
            )
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 7.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(Aqua),
                )
                Text(
                    text = parseInlineBold(trimmed.drop(2).trim()),
                    color = Bone,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    modifier = Modifier.weight(1f),
                )
            }
            Regex("^\\d+\\.\\s+").containsMatchIn(trimmed) -> {
                val num = trimmed.substringBefore(".")
                val body = trimmed.substringAfter(".").trim()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "$num.",
                        color = CopperHot,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = parseInlineBold(body),
                        color = Bone,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            else -> Text(
                text = parseInlineBold(trimmed),
                color = Bone.copy(alpha = 0.94f),
                fontSize = 14.sp,
                lineHeight = 21.sp,
            )
        }
    }
    if (inCodeFence && codeBuffer.isNotEmpty()) {
        renderCodeBuffer(codeBuffer.joinToString("\n"))
    }
}

private fun parseInlineBold(raw: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < raw.length) {
        val start = raw.indexOf("**", i)
        if (start < 0) {
            append(raw.substring(i))
            break
        }
        append(raw.substring(i, start))
        val end = raw.indexOf("**", start + 2)
        if (end < 0) {
            append(raw.substring(start))
            break
        }
        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Bone)) {
            append(raw.substring(start + 2, end))
        }
        i = end + 2
    }
}

private fun stripOuterCodeFence(raw: String): String {
    val lines = raw.trim().lines()
    if (lines.size >= 2 && lines.first().trim().startsWith("```") && lines.last().trim() == "```") {
        return lines.subList(1, lines.lastIndex).joinToString("\n")
    }
    return raw.trim()
}

@Composable
private fun EmbeddedSlideImageCard(
    localPath: String,
    alt: String,
    origin: String,
) {
    var bitmap by remember(localPath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(localPath) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val f = java.io.File(localPath)
                if (!f.isFile) return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.absolutePath, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 768) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeFile(f.absolutePath, opts)?.asImageBitmap()
            }.getOrNull()
        }
    }

    val loaded = bitmap ?: return
    val originLabel = when (origin.lowercase()) {
        "wikimedia" -> "Wikimedia · incrustada"
        "downloaded" -> "Descargada · incrustada"
        "local" -> "Archivo local"
        else -> "Visual generado"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 160.dp, max = 260.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Ink)
            .border(1.dp, Line, RoundedCornerShape(14.dp)),
    ) {
        Image(
            bitmap = loaded,
            contentDescription = alt.ifBlank { "Imagen de la diapositiva" },
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = Ink.copy(alpha = 0.78f),
            border = BorderStroke(1.dp, Aqua.copy(alpha = 0.35f)),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp),
        ) {
            Text(
                text = originLabel,
                color = Bone,
                fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

