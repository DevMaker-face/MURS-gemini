package com.example.ui.components

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.browser.BrowserState
import com.example.browser.MurBrowserController
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Ink
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.LineStrong
import com.example.ui.theme.Muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserSheet(
    visible: Boolean,
    browserState: BrowserState,
    browserController: MurBrowserController,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenExternal: () -> Unit,
    onDockToBackground: () -> Unit = {},
    onHandOverDone: () -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hostContext = LocalContext.current
    var addressInput by remember(browserState.url) { mutableStateOf(browserState.url) }
    var attachedWebView by remember { mutableStateOf<WebView?>(null) }

    LaunchedEffect(visible) {
        if (visible) {
            attachedWebView = withContext(Dispatchers.Main) {
                browserController.acquireWebView(hostContext)
            }
        }
    }

    if (!visible) return

    // Plain Box (no Surface/shadowElevation/AnimatedVisibility) so AndroidView(WebView) never blacks out
    Box(
        modifier = modifier
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .fillMaxHeight(0.56f)
            .background(Ink2.copy(alpha = 0.96f), RoundedCornerShape(20.dp))
            .border(1.dp, LineStrong, RoundedCornerShape(20.dp))
            .padding(2.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
                // Hand_over: la persona tiene el control (login, CAPTCHA, pago).
                if (browserState.handOverReason.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Copper.copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, Copper),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                            .testTag("browser_handover_banner"),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "TU TURNO",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CopperHot,
                                )
                                Text(
                                    text = browserState.handOverReason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Bone,
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Ink.copy(alpha = 0.6f),
                                border = BorderStroke(1.dp, Line),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { onHandOverDone() }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                                    .testTag("browser_handover_done_button"),
                            ) {
                                Text(
                                    text = "Listo, continua MUR",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Bone,
                                )
                            }
                        }
                    }
                }

                // Header toolbar: Back, Address Bar, Refresh, External, Close
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = onBack,
                        enabled = browserState.canGoBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("browser_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.browser_back_desc),
                            tint = if (browserState.canGoBack) Bone else Muted.copy(alpha = 0.45f),
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Ink.copy(alpha = 0.85f))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (addressInput.isEmpty()) {
                            Text(
                                text = stringResource(R.string.browser_address_placeholder),
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = addressInput,
                            onValueChange = { addressInput = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Bone, fontSize = 13.sp),
                            cursorBrush = SolidColor(CopperHot),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { onNavigate(addressInput) }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("browser_address_input"),
                        )
                    }

                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("browser_refresh_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.browser_refresh_desc),
                            tint = Bone,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    IconButton(
                        onClick = onOpenExternal,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("browser_external_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.browser_open_external_desc),
                            tint = Aqua,
                            modifier = Modifier.size(19.dp),
                        )
                    }

                    IconButton(
                        onClick = onDockToBackground,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("browser_dock_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PictureInPictureAlt,
                            contentDescription = stringResource(R.string.browser_dock_background_desc),
                            tint = Bone,
                            modifier = Modifier.size(19.dp),
                        )
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("browser_close_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.browser_close_desc),
                            tint = CopperHot,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                if (browserState.isLoading) {
                    LinearProgressIndicator(
                        color = CopperHot,
                        trackColor = Line,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                    )
                }

                // Google Grounding Search Suggestions + Clickable Source Chips
                val hasGrounding = !browserState.searchEntryPointHtml.isNullOrBlank() ||
                    browserState.searchSources.isNotEmpty()
                if (hasGrounding) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Ink.copy(alpha = 0.55f))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val suggestionsHtml = browserState.searchEntryPointHtml
                        if (!suggestionsHtml.isNullOrBlank()) {
                            AndroidView(
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        setBackgroundColor(AndroidColor.TRANSPARENT)
                                        settings.javaScriptEnabled = false
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                view: WebView?,
                                                request: WebResourceRequest?,
                                            ): Boolean {
                                                val uri = request?.url ?: return false
                                                onNavigate(uri.toString())
                                                return true
                                            }
                                        }
                                    }
                                },
                                update = { view ->
                                    view.loadDataWithBaseURL(
                                        "https://www.google.com",
                                        suggestionsHtml,
                                        "text/html",
                                        "UTF-8",
                                        null,
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 38.dp, max = 56.dp),
                            )
                        }
                        if (browserState.searchSources.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.browser_sources_title),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                )
                                browserState.searchSources.take(6).forEach { src ->
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = Copper.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, Copper.copy(alpha = 0.4f)),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clickable { onNavigate(src.uri) },
                                    ) {
                                        Text(
                                            text = src.title.take(28),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Bone,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Live Interactive WebView container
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
                                    .testTag("browser_webview"),
                            )
                        }
                    }
                }
            }
        }
}
