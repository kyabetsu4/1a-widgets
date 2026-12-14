package com.glancecanvas.ui

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.glancecanvas.data.BlueprintStore
import com.glancecanvas.schema.BlueprintParseResult
import com.glancecanvas.schema.BlueprintParser
import com.glancecanvas.schema.WidgetBlueprint
import com.glancecanvas.widget.DynamicCanvasWidget
import com.glancecanvas.worker.WidgetSyncWorker
import kotlinx.coroutines.launch

/**
 * Launched automatically by Android when placing or reconfiguring a GlanceCanvas widget.
 */
class WidgetConfigActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        setResult(RESULT_CANCELED)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        enableEdgeToEdge()
        setContent {
            GlanceCanvasTheme {
                val scope = rememberCoroutineScope()
                val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
                val rawWidgetsMap by BlueprintStore.allWidgetsFlow(this)
                    .collectAsState(initial = emptyMap())

                LaunchedEffect(Unit) {
                    BlueprintStore.ensureSeeded(this@WidgetConfigActivity)
                }

                val choices = remember(rawWidgetsMap) {
                    rawWidgetsMap.entries.map { (id, json) ->
                        val parsed = BlueprintParser.parse(json)
                        val bp: WidgetBlueprint? = (parsed as? BlueprintParseResult.Success)?.blueprint
                        Triple(id, bp?.name ?: id, bp)
                    }.sortedBy { it.second.lowercase() }
                }

                Scaffold(
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(scrollBehavior.nestedScrollConnection),
                    containerColor = MaterialTheme.colorScheme.surface,
                    topBar = {
                        LargeTopAppBar(
                            title = { Text("Choose a widget") },
                            colors = TopAppBarDefaults.largeTopAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                            ),
                            scrollBehavior = scrollBehavior
                        )
                    }
                ) { innerPadding ->
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(choices, key = { it.first }) { (widgetId, widgetName, blueprint) ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch {
                                            DynamicCanvasWidget.bindAndUpdate(
                                                this@WidgetConfigActivity,
                                                appWidgetId,
                                                widgetId
                                            )
                                            WidgetSyncWorker.syncWidgetNow(
                                                this@WidgetConfigActivity,
                                                widgetId
                                            )
                                            val resultIntent = Intent().putExtra(
                                                AppWidgetManager.EXTRA_APPWIDGET_ID,
                                                appWidgetId
                                            )
                                            setResult(RESULT_OK, resultIntent)
                                            finish()
                                        }
                                    },
                                shape = RoundedCornerShape(28.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = widgetName,
                                        modifier = Modifier.padding(start = 4.dp),
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    if (blueprint != null) {
                                        WidgetPreviewBox(
                                            blueprint = blueprint,
                                            useCacheId = widgetId,
                                            interactive = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
