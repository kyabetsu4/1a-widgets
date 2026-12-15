package com.glancecanvas.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.SizeF
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Timings for one direct push, reported under `GlanceCanvasPerf`. */
data class DirectPushResult(
    val composeMs: Long,
    val ipcUpdateMs: Long,
    val sizes: List<DpSize>
)

/**
 * Interactive tap fast path that bypasses Jetpack Glance's `SessionManager` → `WorkManager`
 * (`SessionWorker`) scheduling.
 *
 * `GlanceAppWidget.update(context, glanceId)` has to start (or wake) a Glance session, which is
 * enqueued as unique work on WorkManager and can sit for 0.5–1.5 s before `provideGlance` runs.
 * Here the same [DynamicCanvasContent] tree is composed in-process with [GlanceRemoteViews] and
 * handed straight to [AppWidgetManager.updateAppWidget] on the calling coroutine.
 *
 * `GlanceAppWidget` / `provideGlance` are still used for system-driven updates (resize, boot,
 * periodic and cloud sync), which also restores the full responsive layout map.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
object DirectWidgetPush {

    private const val TAG = "GlanceCanvasPerf"

    /** A model that was pushed, stamped with a global sequence number. */
    data class PushedModel(val seq: Long, val model: WidgetRenderModel)

    private val pushSeq = AtomicLong(0L)

    /**
     * Last model pushed per appWidgetId. Used to re-push late-arriving images cheaply, and
     * observed by a still-running Glance session so a later resize never redraws a pre-tap tree.
     */
    private val pushed = ConcurrentHashMap<Int, MutableStateFlow<PushedModel?>>()

    private fun flowFor(appWidgetId: Int): MutableStateFlow<PushedModel?> =
        pushed.getOrPut(appWidgetId) { MutableStateFlow(null) }

    /** Sequence number of the newest push so far (any instance). */
    fun currentSeq(): Long = pushSeq.get()

    fun pushedModels(appWidgetId: Int): StateFlow<PushedModel?> = flowFor(appWidgetId)

    /**
     * Direct composition needs Android 12+: on older versions Glance backs `LazyColumn` with a
     * `RemoteViewsService` keyed by the real appWidgetId, which `GlanceRemoteViews` can't provide.
     */
    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun lastPushedModel(appWidgetId: Int): WidgetRenderModel? = pushed[appWidgetId]?.value?.model

    fun forget(appWidgetIds: IntArray) {
        appWidgetIds.forEach { pushed.remove(it) }
    }

    /**
     * Composes [model] for [appWidgetId] and pushes it immediately.
     *
     * Returns `null` (caller should fall back to a Glance update) when direct composition isn't
     * possible: pre-Android 12, an invalid id, an HTML/WebView widget, or a composition error.
     */
    suspend fun push(
        context: Context,
        appWidgetId: Int,
        model: WidgetRenderModel
    ): DirectPushResult? {
        if (!isSupported) return null
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return null
        if (!model.canPushDirectly) return null
        return pushApi31(context.applicationContext, appWidgetId, model)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private suspend fun pushApi31(
        context: Context,
        appWidgetId: Int,
        model: WidgetRenderModel
    ): DirectPushResult? = runCatching {
        val appWidgetManager = AppWidgetManager.getInstance(context)
        val options: Bundle = appWidgetManager.getAppWidgetOptions(appWidgetId) ?: Bundle()
        val sizes = composeSizesFor(options)

        val composeStart = SystemClock.elapsedRealtime()
        // A fresh composer per push: every push is a full `updateAppWidget`, so there is no
        // partial-update layout state worth keeping, and nothing accumulates across taps.
        val composer = GlanceRemoteViews()
        val viewsBySize = LinkedHashMap<DpSize, RemoteViews>()
        for (size in sizes) {
            viewsBySize[size] = composer.compose(
                context = context,
                size = size,
                appWidgetOptions = options
            ) {
                DynamicCanvasContent(model = model, appWidgetId = appWidgetId)
            }.remoteViews
        }
        val remoteViews = if (viewsBySize.size == 1) {
            viewsBySize.values.first()
        } else {
            RemoteViews(viewsBySize.mapKeys { (size, _) -> SizeF(size.width.value, size.height.value) })
        }
        val composeMs = SystemClock.elapsedRealtime() - composeStart

        val ipcStart = SystemClock.elapsedRealtime()
        appWidgetManager.updateAppWidget(appWidgetId, remoteViews)
        val ipcUpdateMs = SystemClock.elapsedRealtime() - ipcStart

        flowFor(appWidgetId).value = PushedModel(pushSeq.incrementAndGet(), model)
        DirectPushResult(composeMs = composeMs, ipcUpdateMs = ipcUpdateMs, sizes = sizes)
    }.onFailure { error ->
        Log.w(TAG, "direct push failed appWidgetId=$appWidgetId, falling back to Glance update", error)
    }.getOrNull()

    /**
     * Resolves which of [DynamicCanvasWidget.RESPONSIVE_SIZES] to compose for this instance.
     *
     * Glance's `SizeMode.Responsive` hands the launcher a `Map<SizeF, RemoteViews>` with every
     * declared size, and the launcher shows the largest declared size that fits the cell. Here
     * only the declared sizes the launcher can actually pick (one per reported orientation size)
     * are composed, keyed exactly as Glance keys them, so `LocalSize` and the JS size bucket
     * match what `provideGlance` renders.
     *
     * Launcher sizes come from `OPTION_APPWIDGET_SIZES` (Android 12+), falling back to the
     * portrait `(MIN_WIDTH, MAX_HEIGHT)` and landscape `(MAX_WIDTH, MIN_HEIGHT)` options. With no
     * size information at all, every declared size is composed (identical to Glance).
     */
    internal fun composeSizesFor(options: Bundle): List<DpSize> {
        val declared = DynamicCanvasWidget.RESPONSIVE_SIZES
        val launcherSizes = launcherSizes(options)
        if (launcherSizes.isEmpty()) return declared
        return launcherSizes.map { pickResponsiveSize(it, declared) }.distinct()
    }

    internal fun launcherSizes(options: Bundle): List<DpSize> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            val reported = options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
            if (!reported.isNullOrEmpty()) {
                return reported
                    .filter { it.width > 0f && it.height > 0f }
                    .map { DpSize(it.width.dp, it.height.dp) }
                    .distinct()
            }
        }
        val minW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        val maxW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
        val maxH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
        if (minW <= 0 || minH <= 0 || maxW <= 0 || maxH <= 0) return emptyList()
        return listOf(
            DpSize(minW.dp, maxH.dp), // portrait
            DpSize(maxW.dp, minH.dp)  // landscape
        ).distinct()
    }

    /** Largest declared size that fits [available]; the smallest declared size if none fits. */
    internal fun pickResponsiveSize(available: DpSize, declared: List<DpSize>): DpSize {
        val tolerance = 0.5f
        val fitting = declared.filter {
            it.width.value <= available.width.value + tolerance &&
                it.height.value <= available.height.value + tolerance
        }
        return fitting.maxByOrNull { it.width.value * it.height.value }
            ?: declared.minBy { it.width.value * it.height.value }
    }
}
