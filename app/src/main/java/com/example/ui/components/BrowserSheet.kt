package com.example.ui.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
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
    onForward: () -> Unit = {},
    onRefresh: () -> Unit,
    onOpenExternal: () -> Unit,
    onDockToBackground: () -> Unit = {},
    onHandOverDone: () -> Unit = {},
    onNewTab: () -> Unit = {},
    onSelectTab: (String) -> Unit = {},
    onCloseTab: (String) -> Unit = {},
    onToggleDesktopMode: () -> Unit = {},
    onFindInPage: (String) -> Unit = {},
    onFindNext: (Boolean) -> Unit = {},
    onClearFind: () -> Unit = {},
    onClearSiteData: () -> Unit = {},
    onClosePopup: () -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hostContext = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var addressInput by remember(browserState.url) { mutableStateOf(browserState.url) }
    var attachedWebView by remember { mutableStateOf<WebView?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var findBarVisible by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }

    val fileChooserLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uris = if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val clip = data?.clipData
            when {
                clip != null && clip.itemCount > 0 -> {
                    Array(clip.itemCount) { idx -> clip.getItemAt(idx).uri }
                }
                data?.data != null -> arrayOf(data.data!!)
                else -> null
            }
        } else {
            null
        }
        browserController.completeFileChooser(uris)
    }

    LaunchedEffect(browserState.fileChooserRequestId) {
        if (browserState.fileChooserRequestId > 0L) {
            val intent = browserController.createFileChooserIntent()
            if (intent != null) {
                runCatching { fileChooserLauncher.launch(intent) }
                    .onFailure { browserController.completeFileChooser(null) }
            } else {
                browserController.completeFileChooser(null)
            }
        }
    }

    LaunchedEffect(visible, browserState.activeTabId) {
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
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .widthIn(max = 820.dp)
            .fillMaxWidth()
            .fillMaxHeight(0.72f)
            .background(Ink2.copy(alpha = 0.97f), RoundedCornerShape(20.dp))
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
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onHandOverDone() }
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                                .testTag("browser_handover_done_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "Listo, continua MUR",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Bone,
                                )
                            }
                        }
                    }
                }
            }

            // Multi-tab strip when >= 2 tabs open
            if (browserState.tabs.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    browserState.tabs.forEach { tab ->
                        val active = tab.id == browserState.activeTabId
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) Copper.copy(alpha = 0.24f) else Ink.copy(alpha = 0.55f),
                            border = BorderStroke(
                                1.dp,
                                if (active) CopperHot else Line,
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelectTab(tab.id) }
                                .testTag("browser_tab_${tab.id}"),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(start = 10.dp, end = 2.dp),
                            ) {
                                Text(
                                    text = tab.title.ifBlank { tab.url }.take(20),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) Bone else Muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                IconButton(
                                    onClick = { onCloseTab(tab.id) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("browser_close_tab_${tab.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.browser_close_tab_desc),
                                        tint = Muted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                    IconButton(
                        onClick = onNewTab,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("browser_new_tab_chip"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = stringResource(R.string.browser_new_tab_desc),
                            tint = Aqua,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Header toolbar: Back, Forward, Address Bar, Refresh, More menu, Close
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                IconButton(
                    onClick = onBack,
                    enabled = browserState.canGoBack || browserState.hasPopupWindow,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("browser_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.browser_back_desc),
                        tint = if (browserState.canGoBack || browserState.hasPopupWindow) Bone else Muted.copy(alpha = 0.45f),
                        modifier = Modifier.size(20.dp),
                    )
                }

                IconButton(
                    onClick = onForward,
                    enabled = browserState.canGoForward,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("browser_forward_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = stringResource(R.string.browser_forward_desc),
                        tint = if (browserState.canGoForward) Bone else Muted.copy(alpha = 0.45f),
                        modifier = Modifier.size(20.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Ink.copy(alpha = 0.85f))
                        .padding(horizontal = 10.dp, vertical = 10.dp),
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

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("browser_more_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.browser_menu_desc),
                            tint = Bone,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        modifier = Modifier.background(Ink2),
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_new_tab_desc), color = Bone) },
                            leadingIcon = {
                                Icon(Icons.Filled.Add, contentDescription = null, tint = Aqua)
                            },
                            onClick = {
                                menuExpanded = false
                                onNewTab()
                            },
                            modifier = Modifier.testTag("browser_new_tab_item"),
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (browserState.desktopMode) {
                                        stringResource(R.string.browser_mobile_mode)
                                    } else {
                                        stringResource(R.string.browser_desktop_mode)
                                    },
                                    color = Bone,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (browserState.desktopMode) {
                                        Icons.Filled.PhoneAndroid
                                    } else {
                                        Icons.Filled.DesktopWindows
                                    },
                                    contentDescription = null,
                                    tint = CopperHot,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onToggleDesktopMode()
                            },
                            modifier = Modifier.testTag("browser_desktop_mode_item"),
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_find_in_page), color = Bone) },
                            leadingIcon = {
                                Icon(Icons.Filled.Search, contentDescription = null, tint = Bone)
                            },
                            onClick = {
                                menuExpanded = false
                                findBarVisible = !findBarVisible
                                if (!findBarVisible) {
                                    findQuery = ""
                                    onClearFind()
                                }
                            },
                            modifier = Modifier.testTag("browser_find_item"),
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_copy_url), color = Bone) },
                            leadingIcon = {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, tint = Bone)
                            },
                            onClick = {
                                menuExpanded = false
                                val urlToCopy = browserState.url.ifBlank { addressInput }
                                clipboard.setText(AnnotatedString(urlToCopy))
                                browserController.onToastMessage?.invoke("Enlace copiado.")
                            },
                            modifier = Modifier.testTag("browser_copy_url_item"),
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_share_url), color = Bone) },
                            leadingIcon = {
                                Icon(Icons.Filled.Share, contentDescription = null, tint = Bone)
                            },
                            onClick = {
                                menuExpanded = false
                                val urlToShare = browserState.url.ifBlank { addressInput }
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, browserState.title)
                                    putExtra(Intent.EXTRA_TEXT, urlToShare)
                                }
                                runCatching {
                                    hostContext.startActivity(
                                        Intent.createChooser(sendIntent, browserState.title.ifBlank { urlToShare })
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            },
                            modifier = Modifier.testTag("browser_share_url_item"),
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_dock_background_desc), color = Bone) },
                            leadingIcon = {
                                Icon(Icons.Filled.PictureInPictureAlt, contentDescription = null, tint = Bone)
                            },
                            onClick = {
                                menuExpanded = false
                                onDockToBackground()
                            },
                            modifier = Modifier.testTag("browser_dock_button"),
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_open_external_desc), color = Aqua) },
                            leadingIcon = {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = Aqua)
                            },
                            onClick = {
                                menuExpanded = false
                                onOpenExternal()
                            },
                            modifier = Modifier.testTag("browser_external_button"),
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_clear_cookies), color = CopperHot) },
                            leadingIcon = {
                                Icon(Icons.Filled.DeleteSweep, contentDescription = null, tint = CopperHot)
                            },
                            onClick = {
                                menuExpanded = false
                                onClearSiteData()
                            },
                            modifier = Modifier.testTag("browser_clear_cookies_item"),
                        )
                    }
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

            // Collapsible Find-in-page bar
            if (findBarVisible) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Ink.copy(alpha = 0.72f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Ink2)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (findQuery.isEmpty()) {
                            Text(
                                text = stringResource(R.string.browser_find_placeholder),
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                                maxLines = 1,
                            )
                        }
                        BasicTextField(
                            value = findQuery,
                            onValueChange = { next ->
                                findQuery = next
                                onFindInPage(next)
                            },
                            singleLine = true,
                            textStyle = TextStyle(color = Bone, fontSize = 13.sp),
                            cursorBrush = SolidColor(CopperHot),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { onFindNext(true) }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("browser_find_input"),
                        )
                    }
                    Text(
                        text = if (browserState.findMatchesTotal > 0) {
                            "${browserState.findMatchesCurrent}/${browserState.findMatchesTotal}"
                        } else {
                            "0/0"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                    )
                    IconButton(
                        onClick = { onFindNext(false) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Anterior", tint = Bone)
                    }
                    IconButton(
                        onClick = { onFindNext(true) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Siguiente", tint = Bone)
                    }
                    IconButton(
                        onClick = {
                            findBarVisible = false
                            findQuery = ""
                            onClearFind()
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Cerrar búsqueda", tint = CopperHot)
                    }
                }
            }

            if (browserState.isLoading) {
                LinearProgressIndicator(
                    progress = { (browserState.progress / 100f).coerceIn(0.05f, 1f) },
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

            // Live Interactive WebView container + OAuth Popup Overlay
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

                // OAuth / Multi-window popup (LinkedIn, Google, X, Apple, Microsoft login popups)
                val popWv = if (browserState.hasPopupWindow) browserController.currentPopupWebView() else null
                if (browserState.hasPopupWindow && popWv != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Ink2)
                            .border(1.dp, CopperHot, RoundedCornerShape(16.dp))
                            .testTag("browser_oauth_popup"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Ink)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = browserState.popupTitle.ifBlank {
                                        stringResource(R.string.browser_oauth_popup_title)
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Bone,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (browserState.popupUrl.isNotBlank()) {
                                    Text(
                                        text = browserState.popupUrl,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            IconButton(
                                onClick = onClosePopup,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("browser_popup_close_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.browser_popup_close_desc),
                                    tint = CopperHot,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .background(Color.White),
                        ) {
                            key(popWv) {
                                AndroidView(
                                    factory = { ctx ->
                                        FrameLayout(ctx).also { container ->
                                            browserController.attachPopupToContainer(container, popWv)
                                        }
                                    },
                                    update = { container ->
                                        if (popWv.parent !== container) {
                                            browserController.attachPopupToContainer(container, popWv)
                                        }
                                    },
                                    onRelease = { container ->
                                        browserController.releaseFromContainer(container)
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
