package com.glancecanvas.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.glancecanvas.data.BlueprintStore
import com.glancecanvas.engine.ImageCache
import com.glancecanvas.schema.BlueprintJson
import com.glancecanvas.schema.BlueprintParseResult
import com.glancecanvas.schema.BlueprintParser
import com.glancecanvas.schema.DefaultBlueprints
import com.glancecanvas.schema.GeminiSystemPrompt
import com.glancecanvas.schema.WidgetBlueprint
import com.glancecanvas.sync.FirebaseBlueprintSync
import com.glancecanvas.widget.DynamicCanvasWidget
import com.glancecanvas.worker.WidgetSyncWorker
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (handleIncomingPushIntent(intent)) {
            return
        }

        enableEdgeToEdge()
        setContent {
            GlanceCanvasTheme {
                WidgetRepoScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingPushIntent(intent)
    }

    /**
     * Headless ingestion via Android Share Sheet (ACTION_SEND) or deep link
     * (glancecanvas://push?json=...). Saves into the unlimited repo, syncs to Firebase,
     * refreshes home-screen widgets, shows a Toast, and finishes cleanly.
     */
    private fun handleIncomingPushIntent(intent: Intent?): Boolean {
        if (intent == null) return false

        val incomingPayload: String? = when (intent.action) {
            Intent.ACTION_SEND -> {
                val extraText = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!extraText.isNullOrBlank()) {
                    extraText
                } else {
                    @Suppress("DEPRECATION")
                    val streamUri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                    streamUri?.let { readTextFromUri(it) }
                }
            }

            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return false
                when (uri.scheme) {
                    "glancecanvas" -> if (uri.host == "push") uri.getQueryParameter("json") else return false
                    "content", "file" -> readTextFromUri(uri)
                    else -> return false
                }
            }

            else -> return false
        }

        if (incomingPayload.isNullOrBlank()) {
            Toast.makeText(this, "1a-widgets: Empty widget payload", Toast.LENGTH_LONG).show()
            finish()
            return true
        }

        lifecycleScope.launch {
            when (val result = BlueprintParser.parse(incomingPayload)) {
                is BlueprintParseResult.Success -> {
                    val normalized = result.blueprint.normalized()
                    val canonicalJson = BlueprintJson.encodeToString(
                        WidgetBlueprint.serializer(),
                        normalized
                    )
                    BlueprintStore.saveWidgetJson(applicationContext, normalized.id, canonicalJson)
                    FirebaseBlueprintSync.pushWidget(applicationContext, normalized.id, canonicalJson)
                    WidgetSyncWorker.schedulePeriodicSync(
                        applicationContext,
                        normalized.id,
                        normalized.refreshIntervalMinutes
                    )
                    WidgetSyncWorker.syncWidgetNow(applicationContext, normalized.id)
                    Toast.makeText(
                        applicationContext,
                        "Saved \"${normalized.name}\"",
                        Toast.LENGTH_SHORT
                    ).show()
                }

                is BlueprintParseResult.Error -> {
                    Toast.makeText(
                        applicationContext,
                        "Invalid widget: ${result.message.take(120)}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            finish()
        }

        return true
    }

    private fun readTextFromUri(uri: Uri): String? {
        return runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
    }
}

private data class WidgetRepoItem(
    val id: String,
    val name: String,
    val refreshMinutes: Int,
    val blueprint: WidgetBlueprint?,
    val rawJson: String,
    val parseError: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WidgetRepoScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbarHostState = remember { SnackbarHostState() }

    val rawWidgetsMap by BlueprintStore.allWidgetsFlow(context).collectAsState(initial = emptyMap())
    var editingWidgetId by remember { mutableStateOf<String?>(null) }
    var editingJson by remember { mutableStateOf<String?>(null) }
    var editorError by remember { mutableStateOf<String?>(null) }
    var pendingDeleteItem by remember { mutableStateOf<WidgetRepoItem?>(null) }
    var showClearAllConfirm by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showQuickGuideSheet by remember { mutableStateOf(false) }
    var showQuickStartBanner by remember { mutableStateOf(true) }
    var isRefreshing by remember { mutableStateOf(false) }
    var previewVersion by remember { mutableIntStateOf(0) }

    var firebaseDbUrl by remember { mutableStateOf("") }
    var firebaseAuthToken by remember { mutableStateOf("") }
    var savedFirebaseDbUrl by remember { mutableStateOf("") }
    var fcmToken by remember { mutableStateOf<String?>(null) }
    val firebaseReady = remember { FirebaseBlueprintSync.isFirebaseInitialized(context) }

    fun showMessage(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    fun copyChatbotPrompt() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText("1a-widgets Chatbot Prompt", GeminiSystemPrompt.TEXT)
        )
        showMessage("Copied! Paste into ChatGPT, Claude, or Gemini")
    }

    fun pinWidgetToHomeScreen(widgetId: String, displayName: String, sizeBucket: String) {
        val requested = DynamicCanvasWidget.requestPinToHomeScreen(
            context = context,
            widgetId = widgetId,
            widgetName = displayName,
            sizeBucket = sizeBucket
        )
        if (!requested) {
            showMessage("Long-press home screen → Widgets → 1a-widgets to add \"$displayName\"")
        }
    }

    fun deleteWidgetById(widgetId: String, displayName: String) {
        scope.launch {
            BlueprintStore.deleteWidget(context, widgetId)
            ImageCache.deleteRenderedWidgetBitmap(context, widgetId)
            WidgetSyncWorker.cancelPeriodicSync(context, widgetId)
            FirebaseBlueprintSync.deleteWidget(context, widgetId)
            WidgetSyncWorker.syncAllWidgetsNow(context)
            previewVersion++
            showMessage("Deleted \"$displayName\"")
        }
    }

    fun syncFromCloudAndRefresh() {
        if (isRefreshing) return
        isRefreshing = true
        scope.launch {
            val pulled = FirebaseBlueprintSync.pullAllWidgets(context)
            WidgetSyncWorker.syncAllWidgetsNow(context)
            previewVersion++
            isRefreshing = false
            showMessage(if (pulled > 0) "Synced $pulled widgets" else "All widgets up to date")
        }
    }

    LaunchedEffect(Unit) {
        BlueprintStore.ensureSeeded(context)
        val loadedUrl = BlueprintStore.getFirebaseDbUrl(context)
        val loadedAuth = BlueprintStore.getFirebaseAuthToken(context)
        firebaseDbUrl = loadedUrl
        savedFirebaseDbUrl = loadedUrl
        firebaseAuthToken = loadedAuth
        fcmToken = FirebaseBlueprintSync.fetchFcmToken(context)
        WidgetSyncWorker.syncAllWidgetsNow(context)
        previewVersion++
    }

    // Live foreground sync with /glancecanvas/widgets in Firebase Realtime Database
    DisposableEffect(savedFirebaseDbUrl) {
        val observer = FirebaseBlueprintSync.observeLibraryForeground(
            context = context,
            dbUrl = savedFirebaseDbUrl
        ) { remoteWidgets ->
            scope.launch {
                var changed = false
                for ((key, json) in remoteWidgets) {
                    val parsed = BlueprintParser.parse(json)
                    if (parsed is BlueprintParseResult.Success) {
                        val normalized = parsed.blueprint.copy(
                            id = parsed.blueprint.id.ifBlank { key }
                        ).normalized()
                        val canonical = BlueprintJson.encodeToString(
                            WidgetBlueprint.serializer(),
                            normalized
                        )
                        if (rawWidgetsMap[normalized.id] != canonical) {
                            BlueprintStore.saveWidgetJson(context, normalized.id, canonical)
                            WidgetSyncWorker.schedulePeriodicSync(
                                context,
                                normalized.id,
                                normalized.refreshIntervalMinutes
                            )
                            changed = true
                        }
                    }
                }
                if (changed) {
                    WidgetSyncWorker.syncAllWidgetsNow(context)
                    previewVersion++
                    showMessage("Synced new widgets from cloud")
                }
            }
        }
        onDispose { observer.close() }
    }

    val repoItems = remember(rawWidgetsMap) {
        rawWidgetsMap.entries
            .map { (id, rawJson) ->
                when (val parsed = BlueprintParser.parse(rawJson)) {
                    is BlueprintParseResult.Success -> WidgetRepoItem(
                        id = id,
                        name = parsed.blueprint.name,
                        refreshMinutes = parsed.blueprint.refreshIntervalMinutes,
                        blueprint = parsed.blueprint,
                        rawJson = rawJson
                    )

                    is BlueprintParseResult.Error -> WidgetRepoItem(
                        id = id,
                        name = id,
                        refreshMinutes = 0,
                        blueprint = null,
                        rawJson = rawJson,
                        parseError = parsed.message
                    )
                }
            }
            .sortedBy { it.name.lowercase() }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            LargeTopAppBar(
                title = {
                    Column {
                        Text(
                            text = "1a-widgets",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showQuickGuideSheet = true }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                            contentDescription = "Quick guide"
                        )
                    }
                    IconButton(
                        onClick = { syncFromCloudAndRefresh() },
                        enabled = !isRefreshing
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = "Sync widgets"
                        )
                    }
                    IconButton(onClick = { showSettingsSheet = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Settings"
                        )
                    }
                },
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                scrollBehavior = scrollBehavior
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    editorError = null
                    editingWidgetId = null
                    editingJson = ""
                },
                shape = RoundedCornerShape(20.dp),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null
                    )
                },
                text = {
                    Text(
                        text = "New widget",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            )
        }
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { syncFromCloudAndRefresh() },
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = 104.dp
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (showQuickStartBanner) {
                    item(key = "_quick_start_banner") {
                        QuickStartBanner(
                            onCopyPrompt = { copyChatbotPrompt() },
                            onOpenGuide = { showQuickGuideSheet = true },
                            onDismiss = { showQuickStartBanner = false }
                        )
                    }
                }

                if (repoItems.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${repoItems.size} ${if (repoItems.size == 1) "widget" else "widgets"}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (savedFirebaseDbUrl.isNotBlank()) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = if (savedFirebaseDbUrl.isNotBlank()) {
                                            Icons.Rounded.CloudDone
                                        } else {
                                            Icons.Rounded.CloudOff
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = if (savedFirebaseDbUrl.isNotBlank()) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                    Text(
                                        text = if (savedFirebaseDbUrl.isNotBlank()) "Cloud linked" else "Local",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (savedFirebaseDbUrl.isNotBlank()) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                items(repoItems, key = { it.id }) { item ->
                    WidgetGalleryCard(
                        item = item,
                        previewVersion = previewVersion,
                        onAddToHomeScreen = { sizeBucket ->
                            pinWidgetToHomeScreen(item.id, item.name, sizeBucket)
                        },
                        onRefresh = {
                            scope.launch {
                                WidgetSyncWorker.syncWidgetNow(context, item.id)
                                previewVersion++
                                showMessage("Refreshed \"${item.name}\"")
                            }
                        },
                        onEdit = {
                            editorError = null
                            editingWidgetId = item.id
                            editingJson = item.blueprint?.script ?: item.rawJson
                        },
                        onRequestDelete = { pendingDeleteItem = item }
                    )
                }

                if (repoItems.isEmpty()) {
                    item {
                        EmptyRepoState(
                            onAddClick = {
                                editorError = null
                                editingWidgetId = null
                                editingJson = ""
                            },
                            onGuideClick = { showQuickGuideSheet = true }
                        )
                    }
                }
            }
        }
    }

    // Delete single widget confirmation dialog
    pendingDeleteItem?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingDeleteItem = null },
            icon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
            title = { Text("Delete \"${item.name}\"?") },
            text = {
                Text("This removes the widget from your phone and cloud repo. Any home-screen copy will fall back to another widget.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        deleteWidgetById(item.id, item.name)
                        pendingDeleteItem = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteItem = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Clear all confirmation dialog
    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            icon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
            title = { Text("Clear all widgets?") },
            text = { Text("This deletes every widget from your phone and Firebase repo.") },
            confirmButton = {
                Button(
                    onClick = {
                        showClearAllConfirm = false
                        showSettingsSheet = false
                        scope.launch {
                            val ids = rawWidgetsMap.keys.toList()
                            BlueprintStore.clearAllWidgets(context)
                            ids.forEach { id ->
                                ImageCache.deleteRenderedWidgetBitmap(context, id)
                                WidgetSyncWorker.cancelPeriodicSync(context, id)
                                FirebaseBlueprintSync.deleteWidget(context, id)
                            }
                            WidgetSyncWorker.syncAllWidgetsNow(context)
                            previewVersion++
                            showMessage("Cleared all widgets")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Clear all")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Add / Edit Widget Modal Bottom Sheet
    if (editingJson != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var livePreviewBlueprint by remember { mutableStateOf<WidgetBlueprint?>(null) }
        val filePickerLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                val loaded = runCatching {
                    context.contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                }.getOrNull()
                if (!loaded.isNullOrBlank()) {
                    editingJson = loaded
                    editorError = null
                } else {
                    editorError = "Could not read selected file"
                }
            }
        }

        LaunchedEffect(editingJson) {
            val raw = editingJson.orEmpty()
            if (raw.isBlank()) {
                livePreviewBlueprint = null
                return@LaunchedEffect
            }
            delay(350L)
            livePreviewBlueprint = when (val parsed = BlueprintParser.parse(raw)) {
                is BlueprintParseResult.Success -> parsed.blueprint
                is BlueprintParseResult.Error -> null
            }
        }

        ModalBottomSheet(
            onDismissRequest = {
                editingJson = null
                editingWidgetId = null
            },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (editingWidgetId == null) "New widget" else "Edit widget",
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = {
                                filePickerLauncher.launch(
                                    arrayOf(
                                        "text/javascript",
                                        "application/javascript",
                                        "application/json",
                                        "text/plain",
                                        "*/*"
                                    )
                                )
                            },
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.UploadFile,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Import")
                        }
                        OutlinedButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                                if (!clipText.isNullOrBlank()) {
                                    editingJson = clipText
                                    editorError = null
                                } else {
                                    editingJson = DefaultBlueprints.expressiveSample().script
                                        ?: DefaultBlueprints.expressiveSampleJson()
                                }
                            },
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.ContentPaste,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Paste")
                        }
                    }
                }

                if (livePreviewBlueprint != null) {
                    WidgetPreviewBox(
                        blueprint = livePreviewBlueprint!!,
                        useCacheId = null
                    )
                }

                if (editorError != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Text(
                            text = editorError.orEmpty(),
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }

                OutlinedTextField(
                    value = editingJson.orEmpty(),
                    onValueChange = {
                        editingJson = it
                        editorError = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp),
                    shape = RoundedCornerShape(20.dp),
                    placeholder = { Text("Paste .js widget script or JSON...") },
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface
                    )
                )

                Button(
                    onClick = {
                        val candidate = editingJson.orEmpty()
                        scope.launch {
                            when (val parsed = BlueprintParser.parse(candidate)) {
                                is BlueprintParseResult.Success -> {
                                    val normalized = parsed.blueprint.normalized()
                                    val canonical = BlueprintJson.encodeToString(
                                        WidgetBlueprint.serializer(),
                                        normalized
                                    )
                                    BlueprintStore.saveWidgetJson(context, normalized.id, canonical)
                                    FirebaseBlueprintSync.pushWidget(context, normalized.id, canonical)
                                    WidgetSyncWorker.schedulePeriodicSync(
                                        context,
                                        normalized.id,
                                        normalized.refreshIntervalMinutes
                                    )
                                    WidgetSyncWorker.syncWidgetNow(context, normalized.id)
                                    previewVersion++
                                    showMessage("Saved \"${normalized.name}\"")
                                    editingJson = null
                                    editingWidgetId = null
                                }

                                is BlueprintParseResult.Error -> {
                                    editorError = parsed.message
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = "Save widget",
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // Settings Bottom Sheet
    if (showSettingsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineSmall
                )

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Cloud sync",
                            style = MaterialTheme.typography.titleMedium
                        )
                        OutlinedTextField(
                            value = firebaseDbUrl,
                            onValueChange = { firebaseDbUrl = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            label = { Text("Firebase Realtime DB URL") },
                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        )
                        OutlinedTextField(
                            value = firebaseAuthToken,
                            onValueChange = { firebaseAuthToken = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            label = { Text("Auth token (optional)") },
                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    val trimmedUrl = firebaseDbUrl.trim().trimEnd('/')
                                    BlueprintStore.saveFirebaseDbUrl(context, trimmedUrl)
                                    BlueprintStore.saveFirebaseAuthToken(context, firebaseAuthToken.trim())
                                    savedFirebaseDbUrl = trimmedUrl
                                    val pulled = FirebaseBlueprintSync.pullAllWidgets(context)
                                    previewVersion++
                                    showSettingsSheet = false
                                    showMessage(
                                        if (pulled > 0) "Synced $pulled widgets" else "Saved cloud settings"
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Text("Save & sync")
                        }
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "FCM token",
                                style = MaterialTheme.typography.titleSmall
                            )
                            if (!fcmToken.isNullOrBlank()) {
                                IconButton(
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(
                                            ClipData.newPlainText("1a-widgets FCM Token", fcmToken)
                                        )
                                        showMessage("Copied FCM token")
                                    }
                                ) {
                                    Icon(
                                        Icons.Rounded.ContentCopy,
                                        contentDescription = "Copy FCM token",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = when {
                                !fcmToken.isNullOrBlank() -> fcmToken.orEmpty()
                                !firebaseReady -> "Add google-services.json for background FCM wake-up"
                                else -> "Fetching token..."
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = if (!fcmToken.isNullOrBlank()) FontFamily.Monospace else GoogleSansFontFamily
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            copyChatbotPrompt()
                            showSettingsSheet = false
                        },
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Icon(
                            Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copy prompt")
                    }

                    TextButton(onClick = { showClearAllConfirm = true }) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Clear all",
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // Chatbot Quick Guide Bottom Sheet (no MCP required)
    if (showQuickGuideSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showQuickGuideSheet = false },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(10.dp)
                                .size(22.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Column {
                        Text(
                            text = "Quick guide",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Text(
                            text = "Make widgets with any chatbot — no MCP needed",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                GuideStepCard(
                    stepNumber = "1",
                    title = "Copy the widget prompt",
                    body = "Paste this prompt into ChatGPT, Claude, Gemini, or any AI chatbot, then describe the widget you want (e.g. \"Make a Pomodoro timer\" or \"Make a daily habit tracker\").",
                    action = {
                        Button(
                            onClick = { copyChatbotPrompt() },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Copy chatbot prompt")
                        }
                    }
                )

                GuideStepCard(
                    stepNumber = "2",
                    title = "Paste the reply into 1a-widgets",
                    body = "Copy the JavaScript code block your chatbot outputs, tap + New widget, hit Paste, check the live preview, and tap Save widget. You can also use Android's Share sheet to send code straight here.",
                    action = {
                        FilledTonalButton(
                            onClick = {
                                showQuickGuideSheet = false
                                editorError = null
                                editingWidgetId = null
                                editingJson = ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Icon(
                                Icons.Rounded.ContentPaste,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Open paste editor")
                        }
                    }
                )

                GuideStepCard(
                    stepNumber = "3",
                    title = "Place it on your home screen",
                    body = "Tap the Add to home screen icon on any widget card, or long-press your home screen → Widgets → 1a-widgets. Resize between 2×2, 4×2, and 4×4 anytime."
                )

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun WidgetGalleryCard(
    item: WidgetRepoItem,
    previewVersion: Int,
    onAddToHomeScreen: (String) -> Unit,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onRequestDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var selectedPreset by remember(item.id) { mutableStateOf(PreviewSizePreset.SMALL) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (item.parseError != null) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 4.dp)
                ) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = when {
                        item.parseError != null -> "Invalid blueprint"
                        item.refreshMinutes >= 15 -> "Updates every ${item.refreshMinutes}m"
                        else -> "Interactive • Tap to update"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.blueprint != null) {
                        IconButton(onClick = { onAddToHomeScreen(selectedPreset.bucket) }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.AddToHomeScreen,
                                contentDescription = "Add to home screen",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "Widget options",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            if (item.blueprint != null) {
                                DropdownMenuItem(
                                    text = { Text("Add to home screen (${selectedPreset.label})") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.AddToHomeScreen, contentDescription = null) },
                                    onClick = {
                                        menuExpanded = false
                                        onAddToHomeScreen(selectedPreset.bucket)
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Refresh") },
                                leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onRefresh()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Edit code") },
                                leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onEdit()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Delete",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onRequestDelete()
                                }
                            )
                        }
                    }
                }
            }

            if (item.blueprint != null) {
                WidgetPreviewBox(
                    blueprint = item.blueprint,
                    refreshKey = previewVersion,
                    useCacheId = item.id,
                    onSizePresetChanged = { selectedPreset = it }
                )
            }
        }
    }
}

@Composable
private fun QuickStartBanner(
    onCopyPrompt: () -> Unit,
    onOpenGuide: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = "Make widgets with any chatbot",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Dismiss tip",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
            Text(
                text = "No MCP setup needed — copy our prompt into ChatGPT, Claude, or Gemini, then paste the code back here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onCopyPrompt,
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Icon(
                        Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy prompt", style = MaterialTheme.typography.labelLarge)
                }
                TextButton(
                    onClick = onOpenGuide,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = "Quick guide",
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun GuideStepCard(
    stepNumber: String,
    title: String,
    body: String,
    action: (@Composable () -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primary
                ) {
                    Text(
                        text = stepNumber,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (action != null) {
                action()
            }
        }
    }
}

@Composable
private fun EmptyRepoState(
    onAddClick: () -> Unit,
    onGuideClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 32.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Icon(
                    imageVector = Icons.Rounded.Widgets,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(16.dp)
                        .size(32.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Text(
                text = "No widgets yet",
                style = MaterialTheme.typography.headlineSmall
            )
            Text(
                text = "Copy the prompt into ChatGPT, Claude, or Gemini, then paste the code here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onGuideClick,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.HelpOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Quick guide")
                }
                Button(
                    onClick = onAddClick,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add widget")
                }
            }
        }
    }
}
