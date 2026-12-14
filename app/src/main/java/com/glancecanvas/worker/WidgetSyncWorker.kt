package com.glancecanvas.worker

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.glancecanvas.data.BlueprintStore
import com.glancecanvas.engine.BindingResolver
import com.glancecanvas.engine.HtmlWidgetRenderer
import com.glancecanvas.engine.ImageCache
import com.glancecanvas.schema.BlueprintParseResult
import com.glancecanvas.schema.BlueprintParser
import com.glancecanvas.schema.DefaultBlueprints
import com.glancecanvas.schema.WidgetBlueprint
import com.glancecanvas.widget.DynamicCanvasWidget
import java.util.concurrent.TimeUnit

class WidgetSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val widgetId = inputData.getString(KEY_WIDGET_ID)
        return runCatching {
            if (widgetId.isNullOrBlank()) {
                syncAllWidgetsNow(applicationContext)
            } else {
                syncWidgetNow(applicationContext, widgetId)
            }
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }

    companion object {
        const val KEY_WIDGET_ID = "widget_id"

        private fun periodicWorkName(widgetId: String) =
            "glance_canvas_periodic_${WidgetBlueprint.slugify(widgetId)}"

        private fun immediateWorkName(widgetId: String) =
            "glance_canvas_immediate_${WidgetBlueprint.slugify(widgetId)}"

        suspend fun syncWidgetNow(context: Context, widgetId: String) {
            val slug = WidgetBlueprint.slugify(widgetId)
            val rawJson = BlueprintStore.getWidgetJson(context, slug)
            val blueprint = if (rawJson.isNullOrBlank()) {
                DefaultBlueprints.expressiveSample(slug)
            } else {
                when (val parsed = BlueprintParser.parse(rawJson)) {
                    is BlueprintParseResult.Success -> parsed.blueprint
                    is BlueprintParseResult.Error -> {
                        DynamicCanvasWidget.refreshAllInstances(context)
                        return
                    }
                }
            }

            val existingCache = BlueprintStore.getCachedData(context, slug)
            val resolved = BindingResolver.resolveAll(
                context = context,
                dataSources = blueprint.dataSources,
                previousCache = existingCache
            )
            BlueprintStore.saveCachedData(context, slug, resolved)
            if (blueprint.isHtmlWidget) {
                HtmlWidgetRenderer.renderToCache(context, slug, blueprint, resolved)
            } else if (blueprint.root != null) {
                ImageCache.prefetchAll(context, blueprint.root, resolved)
            }
            DynamicCanvasWidget.refreshAllInstances(context)
        }

        suspend fun syncAllWidgetsNow(context: Context) {
            BlueprintStore.ensureSeeded(context)
            val all = BlueprintStore.getAllWidgets(context)
            for ((widgetId, rawJson) in all) {
                val parsed = BlueprintParser.parse(rawJson)
                if (parsed is BlueprintParseResult.Success) {
                    val bp = parsed.blueprint
                    val existingCache = BlueprintStore.getCachedData(context, widgetId)
                    val resolved = BindingResolver.resolveAll(
                        context = context,
                        dataSources = bp.dataSources,
                        previousCache = existingCache
                    )
                    BlueprintStore.saveCachedData(context, widgetId, resolved)
                    if (bp.isHtmlWidget) {
                        HtmlWidgetRenderer.renderToCache(context, widgetId, bp, resolved)
                    } else if (bp.root != null) {
                        ImageCache.prefetchAll(context, bp.root, resolved)
                    }
                }
            }
            DynamicCanvasWidget.refreshAllInstances(context)
        }

        fun schedulePeriodicSync(context: Context, widgetId: String, intervalMinutes: Int) {
            val slug = WidgetBlueprint.slugify(widgetId)
            val workManager = WorkManager.getInstance(context)
            val workName = periodicWorkName(slug)

            if (intervalMinutes < 15) {
                workManager.cancelUniqueWork(workName)
                return
            }

            val input = Data.Builder()
                .putString(KEY_WIDGET_ID, slug)
                .build()

            val request = PeriodicWorkRequestBuilder<WidgetSyncWorker>(
                intervalMinutes.toLong(),
                TimeUnit.MINUTES
            )
                .setInputData(input)
                .build()

            workManager.enqueueUniquePeriodicWork(
                workName,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun cancelPeriodicSync(context: Context, widgetId: String) {
            val slug = WidgetBlueprint.slugify(widgetId)
            WorkManager.getInstance(context).cancelUniqueWork(periodicWorkName(slug))
        }

        fun enqueueImmediateSync(context: Context, widgetId: String) {
            val slug = WidgetBlueprint.slugify(widgetId)
            val input = Data.Builder()
                .putString(KEY_WIDGET_ID, slug)
                .build()

            val request = OneTimeWorkRequestBuilder<WidgetSyncWorker>()
                .setInputData(input)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                immediateWorkName(slug),
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
