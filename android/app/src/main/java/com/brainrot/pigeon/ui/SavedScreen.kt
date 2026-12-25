package com.brainrot.pigeon.ui

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.brainrot.pigeon.AppContainer
import com.brainrot.pigeon.R
import com.brainrot.pigeon.data.AvatarLoader
import com.brainrot.pigeon.data.IngestPhase
import com.brainrot.pigeon.data.IngestState
import com.brainrot.pigeon.data.PublishSchedule
import com.brainrot.pigeon.data.SavedItem
import com.brainrot.pigeon.data.SchedulePlanner
import com.brainrot.pigeon.data.SchedulePolicy
import com.brainrot.pigeon.data.ScheduleSlots
import com.brainrot.pigeon.data.canEditSchedule
import com.brainrot.pigeon.data.canPublishNow
import com.brainrot.pigeon.data.isPublishing
import com.brainrot.pigeon.ui.theme.Accent
import com.brainrot.pigeon.ui.theme.Outline
import com.brainrot.pigeon.ui.theme.TextMuted
import com.brainrot.pigeon.ui.theme.TextPrimary
import com.brainrot.pigeon.ui.util.openExternal
import com.brainrot.pigeon.ui.util.toast
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.Locale

// الشبكة بلا لون: رمادي فقط، والتعتيم والإطار الأبيض هما ما يميّز الحالة.
private val CellTop = Color(0xFF1E1E1E)
private val CellBottom = Color(0xFF101010)
private val DeleteTint = Color(0xFFF0F0F0)
private val ErrorTint = Color(0xFFDFDFDF)

// تدرّج واحد مشترك: كل خانة كانت تبني فراشاتها الخاصة بها في كل تركيب.
private val CellBrush = Brush.linearGradient(listOf(CellTop, CellBottom))

// تعتيم الغلاف في تمريرة رسم واحدة يميل إلى خلفية الثيم الداكن بدل الأبيض:
// نضرب اللون في 0.55 ثم نضيف لون الخلفية الداكنة (0x10) مضروباً في 0.45،
// فلا تظهر طبقة بيضاء شفافة فوق الصورة.
private val CellImageFilter = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            0.55f, 0f, 0f, 0f, 7f,
            0f, 0.55f, 0f, 0f, 7f,
            0f, 0f, 0.55f, 0f, 7f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

// فتح صفحة الحساب بالسحب للأسفل من الشبكة يتطلب سحباً واضحاً يبدأ والشبكة
// في أولها. السحب الخفيف عند أول القائمة وزخم التمرير لا يفتحان الصفحة.
private const val PROFILE_PULL_GUARD_DP = 72f

/**
 * حارس تمرير الشبكة: يمنع تمرير الصفحة للأب (صفحة الحساب فوق الشبكة) من أن
 * يفتحها بالغلط أثناء تصفح الريلز.
 *
 * - السحب يفتح الصفحة فقط إذا بدأت اللمسة والشبكة في أولها.
 * - السحب للأسفل يُستهلك أولاً حتى مسافة [thresholdPx]، فلا تتحرك الصفحة
 *   مع أي لمسة خفيفة عند حافة القائمة.
 * - ما بعد العتبة يمرّ إلى الصفحة كالمعتاد، فيبقى السحب المتعمّد يعمل.
 * - زخم التمرير (fling) المتبقي عند الوصول إلى أول القائمة يُستهلك هنا،
 *   فلا تنقلب الصفحة بسبب سرعة التمرير.
 */
private class GridPullGuard(
    private val gridState: LazyGridState,
    private val thresholdPx: Float,
) : NestedScrollConnection {
    private var armed = false
    private var pulled = 0f

    /** بداية لمسة جديدة: نتحقق هل الشبكة في أولها تماماً. */
    fun onTouchStart() {
        armed = gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0
        pulled = 0f
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        // السحب للأعلى (تصفح لأسفل) لا يخصّ فتح صفحة الحساب.
        if (source == NestedScrollSource.UserInput && available.y < 0f) pulled = 0f
        return Offset.Zero
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (available.y <= 0f) return Offset.Zero
        // متبقٍّ للأسفل: الشبكة في أولها ولا تستطيع استهلاكه.
        if (!armed) return Offset(0f, available.y)
        pulled += available.y
        if (pulled <= thresholdPx) return Offset(0f, available.y)
        val overflow = pulled - thresholdPx
        pulled = thresholdPx
        return Offset(0f, available.y - overflow)
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        available
}

// نصف قطر الريل: 9:16 مثل تبويب الريلز في إنستغرام.
private const val REEL_ASPECT = 9f / 16f
private const val GRID_COLUMNS = 3

// أكبر بعد مطلوب لغلاف الخانة بالبكسل: تُفكّ الصورة على مقاسها تقريباً
// بدل فكّ صورة إنستغرام الكاملة ثم تصغيرها على الشاشة.
private const val THUMB_TARGET_PX = 360

// أول ثلاثة ريلز في القريد (الأقرب نشراً): عدّادهم وحالتهم يتحدّثان لحظياً
// من ساعة الخادم كل ثانية.
private const val LIVE_REELS = 3

// مدة اللمعة القصيرة على الريل القادم من المشاركة.
private const val HIGHLIGHT_MS = 1_800L

// السحب التلقائي: إذا وصل الريل المحمول إلى هذا الشريط من الحافة تحرّكت
// الشبكة تحته بسرعة تكبر كلما غاص في الشريط، فتصل يد المالك لأي خانة.
private const val DRAG_SCROLL_EDGE_DP = 88f
private const val DRAG_SCROLL_SPEED_DP = 1200f
// أقصى تعمّق في شريط الحافة يُحتسب في السرعة (نسبة من عرض الشريط).
// السحب أبعد من ذلك لا يزيدها أكثر. القوة = الجذر التربيعي للنسبة، فتتسارع
// السرعة مع كل دفعة إضافية للأعلى أو للأسفل.
private const val DRAG_SCROLL_MAX_PUSH = 1.8f

/**
 * صفحة الريلز: شريط أيقونة الشبكة مثل إنستغرام ثم خانات ريلز قائمة (9:16)
 * بصور غلاف حقيقية من إنستغرام.
 *
 * - الضغط القصير يفتح الريل، وزر الثلاث نقاط داخل الخانة يفتح الإعدادات.
 * - الضغط المطوّل ثم السحب ينقل الريل بين الخانات، والمواعيد تتبادل معه:
 *   الريل الذي ترفعه فوق ريل أبعد يأخذ موعده الأقرب، والعكس.
 *
 * وسط كل خانة تاريخ نشرها بالتفصيل فوق غلاف باهت، والخانة التي تُنشر أو
 * تُحذف تعرض علامتها بأنيميشن ثم تختفي.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReelsRoute(
    container: AppContainer,
    focusReel: String? = null,
    onFocusConsumed: () -> Unit = {},
) {
    val viewModel: SavedViewModel = viewModel(
        factory = viewModelFactory {
            initializer { SavedViewModel(container.saved) }
        },
    )
    val items by viewModel.items.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val deleteError by viewModel.deleteError.collectAsStateWithLifecycle()
    val scheduleError by viewModel.scheduleError.collectAsStateWithLifecycle()
    val exits by viewModel.exits.collectAsStateWithLifecycle()
    val images = remember { container.reelImages }
    val context = LocalContext.current

    // ساعة الخادم تُقرأ داخل سطر العدّاد وحده: إعادة الرسم كل ثانية تبقى محصورة
    // في نص صغير بدل الشبكة كلها، فتبقى التمرير والقائمة سلسة.
    val clock = viewModel.serverNow
    val publishing by viewModel.publishingIds.collectAsStateWithLifecycle()

    // الخانة التي فُتحت لها القائمة السفلية، والريل الذي يُعدَّل موعده.
    var sheetFor by remember { mutableStateOf<SavedItem?>(null) }
    var editingFor by remember { mutableStateOf<SavedItem?>(null) }
    // الريل القادم من المشاركة: نلمّع عليه لمحة قصيرة بعد النزول إليه.
    var highlightId by remember { mutableStateOf<String?>(null) }
    // رابط فيديو Cloudflare المعروض كلمحة داخل التطبيق.
    var previewLink by remember { mutableStateOf<String?>(null) }

    // تعتيم واحد يحسبه القريد مرة واحدة وترثه الخانات، بدل أن يملك كل خانة
    // أنيميشن تعتيم خاصاً بها يعمل وهو في حالته الطبيعية بلا سبب.
    val sheetDim by animateFloatAsState(
        targetValue = if (sheetFor != null) 0.30f else 1f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "grid-dim",
    )

    // سحب الريل: الترتيب المحلي تحت الإصبع، وإزاحته عن خانته الأولى.
    val gridState = rememberLazyGridState()
    var drag by remember { mutableStateOf<ReelDrag?>(null) }
    // بعد الإفلات قد يصل نقرة عالقة من نفس الإصبع: نتجاهلها لبرهة.
    var lastDragEnd by remember { mutableLongStateOf(0L) }
    val reorderGap = with(LocalDensity.current) { 2.dp.toPx() }

    // أثناء السحب نعرض ترتيب الإصبع نفسه، وبعد الإفلات يعود ترتيب الخادم.
    val shown = drag?.order ?: items
    // الخانات القابلة للسحب: المجدولة وليست في طريق النشر الآن.
    val reorderableRange = remember(shown) { shown.reorderableRange() }

    // الخانات الظاهرة على الشاشة وحدها تُحمَّل: عند خروج الخانة يُلغى تحميلها.
    // في الذاكرة نُبقي صفاً واحداً فوق الشاشة وتحتها حتى لا يُعاد فكّ الغلاف عند
    // رجوع قصير، وما أبعد من ذلك يُحذف فوراً. الملف المحفوظ على القرص لا يُمس.
    val latestShown = rememberUpdatedState(shown)
    LaunchedEffect(gridState) {
        snapshotFlow {
            val info = gridState.layoutInfo.visibleItemsInfo
            (info.firstOrNull()?.index ?: 0) to (info.lastOrNull()?.index ?: -1)
        }
            .distinctUntilChanged()
            .collect { (first, last) ->
                if (last < 0) return@collect
                val list = latestShown.value
                val from = maxOf(0, first - GRID_COLUMNS)
                val to = minOf(list.lastIndex, last + GRID_COLUMNS)
                val keep = HashSet<String>(maxOf(0, to - from + 1))
                for (index in from..to) {
                    val url = list.getOrNull(index)?.thumbnail
                    if (!url.isNullOrBlank()) keep.add(url)
                }
                images.retainOnly(keep, THUMB_TARGET_PX)
            }
    }

    // حارس الدرج: آخر لحظة خلت فيها الشبكة من التمرير. نقرة الإعدادات
    // تُتجاهل أثناء التمرير وبعده مباشرة، فلا يفتح الدرج بالغلط والإصبع يمرّر.
    var scrollIdleAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.isScrollInProgress }.collect { moving ->
            if (!moving) scrollIdleAt = SystemClock.uptimeMillis()
        }
    }

    // السحب التلقائي: بينما الريل معلّق تحت الإصبع، إذا غزا شريط الحافة تحرّكت
    // الشبكة تحته بسرعة تكبر كلما غاص في الشريط، فنصل لأي خانة بلا رفع الإصبع.
    // المسافة التي تحرّكتها الشبكة تُضاف إلى إزاحة الريل: هكذا يبقى ملتصقاً
    // بالإصبع ويُحسب موقعه الجديد في القريد بنفس لحظته.
    val dragNow = rememberUpdatedState(drag)
    val rangeNow = rememberUpdatedState(reorderableRange)
    val edgePx = with(LocalDensity.current) { DRAG_SCROLL_EDGE_DP.dp.toPx() }
    val scrollSpeed = with(LocalDensity.current) { DRAG_SCROLL_SPEED_DP.dp.toPx() }
    val dragId = drag?.id
    LaunchedEffect(dragId, edgePx, scrollSpeed) {
        if (dragId == null) return@LaunchedEffect
        var previous = 0L
        while (true) {
            val frame = withFrameNanos { it }
            val elapsed = if (previous == 0L) 0f else (frame - previous) / 1_000_000_000f
            previous = frame
            val current = dragNow.value
            if (current == null || current.id != dragId) return@LaunchedEffect
            if (elapsed <= 0f) continue

            val layout = gridState.layoutInfo
            val info = layout.visibleItemsInfo.firstOrNull { it.key == dragId } ?: continue
            // موضع الريل المرسوم على الشاشة = خانته في القريد + إزاحته.
            val top = info.offset.y + current.offset.y
            val bottom = top + info.size.height

            val pushDown = bottom - (layout.viewportEndOffset - edgePx)
            val pushUp = (layout.viewportStartOffset + edgePx) - top
            val overshoot = when {
                pushDown > 0f -> pushDown
                pushUp > 0f -> -pushUp
                else -> 0f
            }
            if (overshoot == 0f) continue

            // تبدأ السرعة خفيفة عند أول شريط الحافة وتزيد كلما سحب المالك
            // الريل أبعد للأعلى أو للأسفل، حتى فوق حافة الشاشة نفسها.
            val push = (overshoot / edgePx).coerceIn(
                -DRAG_SCROLL_MAX_PUSH,
                DRAG_SCROLL_MAX_PUSH,
            )
            val strength = push * sqrt(abs(push))
            val consumed = gridState.scrollBy(
                (scrollSpeed * strength * elapsed.coerceAtMost(1f / 30f)),
            )
            if (consumed != 0f) {
                drag = current.moved(
                    delta = Offset(0f, consumed),
                    gap = reorderGap,
                    range = rangeNow.value,
                ).copy(dragged = true)
            }
        }
    }

    // نقرأ العنصر من القائمة الحيّة: لو نُشر أو اختفى أثناء فتح القائمة تُغلق.
    val sheetItem = sheetFor?.let { target -> items.firstOrNull { it.id == target.id } }
    val editItem = editingFor?.let { target -> items.firstOrNull { it.id == target.id } }

    // نراقب المعرّف لا الكائن: كل لقطة من الخادم تصنع نسخة جديدة، فلا نُعيد
    // تشغيل الأثر (وإغلاق النافذة) بلا سبب.
    LaunchedEffect(sheetFor?.id, sheetItem?.id) {
        if (sheetFor != null && sheetItem == null) sheetFor = null
    }
    LaunchedEffect(editingFor?.id, editItem?.id) {
        if (editingFor != null && editItem == null) editingFor = null
    }

    // الريل القادم من المشاركة: ننتظر ظهوره في الشبكة، ننزل به إلى وسطها،
    // ثم نسلّط عليه لمعة بيضاء قصيرة تدلّك على مكانه.
    LaunchedEffect(focusReel) {
        val id = focusReel ?: return@LaunchedEffect
        val index = withTimeoutOrNull(10_000L) {
            snapshotFlow { items.indexOfFirst { it.id == id } }.first { it >= 0 }
        }
        if (index == null) {
            onFocusConsumed()
            return@LaunchedEffect
        }
        withFrameNanos { }
        val info = gridState.layoutInfo
        val viewport = info.viewportEndOffset - info.viewportStartOffset
        val cellHeight = info.visibleItemsInfo.firstOrNull()?.size?.height ?: 0
        val offset = if (cellHeight in 1 until viewport) -(viewport - cellHeight) / 2 else 0
        gridState.animateScrollToItem(index = index, scrollOffset = offset)
        highlightId = id
        onFocusConsumed()
    }
    LaunchedEffect(highlightId) {
        val id = highlightId ?: return@LaunchedEffect
        delay(HIGHLIGHT_MS + 150L)
        if (highlightId == id) highlightId = null
    }

    // سبب فشل التحميل يظهر كرسالة بدل البقاء على 0% أو علامة تعجّب صامتة.
    LaunchedEffect(downloads) {
        val failure = downloads.entries.firstOrNull { it.value.error != null }
            ?: return@LaunchedEffect
        toast(context, failure.value.error ?: "the download failed")
        viewModel.dismissDownload(failure.key)
    }

    // سبب فشل الحذف من الخادم (مثلاً: الريل يُنشر الآن).
    LaunchedEffect(deleteError) {
        val message = deleteError ?: return@LaunchedEffect
        toast(context, message)
        viewModel.dismissDeleteError()
    }

    LaunchedEffect(scheduleError) {
        val message = scheduleError ?: return@LaunchedEffect
        toast(context, message)
        viewModel.dismissScheduleError()
    }

    val pullGuardThreshold = with(LocalDensity.current) { PROFILE_PULL_GUARD_DP.dp.toPx() }
    val pullGuard = remember(gridState, pullGuardThreshold) {
        GridPullGuard(gridState, pullGuardThreshold)
    }

    // نفس معاينة "View reel": تُفتح من زر الخانة أو من قائمة الإعدادات.
    val openPreview: (SavedItem) -> Unit = { target ->
        val link = viewModel.previewUrl(target)
        if (link == null || !target.isArchived()) {
            toast(context, context.getString(R.string.reel_preview_unavailable))
        } else {
            sheetFor = null
            previewLink = link
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        ReelsHeader()
        HorizontalDivider(color = Outline, thickness = 1.dp)

        // الانتقال بين "شارك أول ريل" والشبكة يصير بتلاشي ناعم بدل قفزة.
        Box(
            Modifier
                .weight(1f)
                .navigationBarsPadding()
                // نراقب بداية اللمسة فقط: لا نستهلك أي حدث لمس آخر.
                .pointerInput(pullGuard) {
                    awaitEachGesture {
                        awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        pullGuard.onTouchStart()
                    }
                }
                .nestedScroll(pullGuard),
        ) {
        Crossfade(
            targetState = items.isEmpty(),
            modifier = Modifier.fillMaxSize(),
            animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
            label = "reels-content",
        ) { empty ->
            if (empty) {
                EmptyReels(Modifier.fillMaxSize())
            } else {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(GRID_COLUMNS),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(1.dp),
                    horizontalArrangement = Arrangement.spacedBy(1.dp),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    itemsIndexed(
                        items = shown,
                        key = { _, item -> item.id },
                        contentType = { _, _ -> "reel" },
                    ) { index, item ->
                        ReelCell(
                            // بلا أنيميشن موضع لكل خانة: إنستغرام يقفز الشبكة فوراً
                            // عند الحذف، والأنيميشن لكل خانة عبء إضافي على التمرير.
                            modifier = Modifier,
                            item = item,
                            clock = clock,
                            liveClock = index < LIVE_REELS,
                            // بقية الشبكة تبهت والخانة المفتوحة إعداداتها تبرز.
                            dimAlpha = if (sheetItem != null && sheetItem?.id != item.id) {
                                sheetDim
                            } else {
                                1f
                            },
                            focused = sheetItem?.id == item.id,
                            highlighted = highlightId == item.id,
                            images = images,
                            download = downloads[item.id],
                            exit = exits[item.id],
                            // الخانة المسحوبة مخفية وتُرسم نسختها فوق الشبكة، فهي
                            // لا تحتاج شيئاً من إزاحة الإصبع: قراءة الإزاحة هنا كانت
                            // تُعيد تركيب كل الخانات في كل إطار من إطارات السحب.
                            dragging = dragId == item.id,
                            hidden = dragId == item.id,
                            onDragStart = { cell ->
                                drag = ReelDrag(item.id, shown, Offset.Zero, cell)
                            },
                            onDrag = { delta ->
                                drag?.let { current ->
                                    drag = current.moved(delta, reorderGap, reorderableRange)
                                        .copy(dragged = true)
                                }
                            },
                            onDragEnd = {
                                lastDragEnd = System.currentTimeMillis()
                                val finished = drag
                                drag = null
                                if (finished != null) {
                                    if (finished.dragged) {
                                        viewModel.reorder(finished.order.map { reel -> reel.id })
                                    } else {
                                        // ضغطة مطوّلة بلا سحب: تُفتح القائمة نفسها.
                                        val idle = SystemClock.uptimeMillis() - scrollIdleAt
                                        if (!gridState.isScrollInProgress && idle >= 250L) {
                                            sheetFor = item
                                        }
                                    }
                                }
                            },
                            onDragCancel = { drag = null },
                            onClick = {
                                if (System.currentTimeMillis() - lastDragEnd > 300L) {
                                    // ضغطة على الريل في القريد: عرض الفيديو من قاعدة البيانات.
                                    openPreview(item)
                                }
                            },
                            onOpenSettings = {
                                val idle = SystemClock.uptimeMillis() - scrollIdleAt
                                if (!gridState.isScrollInProgress && idle >= 250L) {
                                    sheetFor = item
                                }
                            },
                            onRefresh = { viewModel.refresh(item) },
                            onOpenExternal = { openReel(context, item) },
                        )
                    }
                }
            }
        }

            // الريل المسحوب فوق كل الخانات: طبقة خارج الشبكة، لأن zIndex داخل
            // LazyVerticalGrid لا يتجاوز صفّه.
            DragPreview(
                drag = drag,
                grid = gridState,
                shown = shown,
                clock = clock,
                images = images,
                downloads = downloads,
            )
        }
    }

    // قائمة إنستغرام السفلية: تنزيل، تغيير تاريخ الجدولة، حذف.
    sheetItem?.let { target ->
        ReelSheet(
            item = target,
            number = items.indexOfFirst { it.id == target.id } + 1,
            download = downloads[target.id],
            publishing = target.id in publishing,
            onDismiss = { sheetFor = null },
            onPreview = { openPreview(target) },
            onDownload = {
                sheetFor = null
                viewModel.download(target)
            },
            onPublishNow = { viewModel.publishNow(target) },
            onRefresh = {
                sheetFor = null
                viewModel.refresh(target)
            },
            onReschedule = {
                sheetFor = null
                editingFor = target
            },
            onDelete = {
                sheetFor = null
                viewModel.delete(target)
            },
        )
    }

    editItem?.let { target ->
        ScheduleEditDialog(
            initialAt = target.schedule?.at?.takeIf { it > System.currentTimeMillis() }
                ?: ScheduleSlots.at(
                    SchedulePlanner.defaultManualDate(
                        ScheduleSlots.PUBLISH_HOUR,
                        ScheduleSlots.PUBLISH_MINUTE,
                    ),
                    ScheduleSlots.PUBLISH_HOUR,
                    ScheduleSlots.PUBLISH_MINUTE,
                ),
            onDismiss = { editingFor = null },
            onConfirm = { at ->
                editingFor = null
                viewModel.reschedule(target, at)
            },
        )
    }

    previewLink?.let { link ->
        ReelPreviewDialog(url = link, onDismiss = { previewLink = null })
    }
}

/**
 * قائمة إعدادات الريل: بطاقة سفلية مدمجة بنفس هوية التطبيق (رمادي داكن ونص
 * أبيض وأيقونات رفيعة)، في كتلتين: إجراءات الريل ثم الحذف وحده.
 * تُفتح من زر الثلاث نقاط داخل الخانة وتُغلق بالخلفية أو بالسحب للأسفل.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReelSheet(
    item: SavedItem,
    number: Int,
    download: DownloadUi?,
    publishing: Boolean,
    onDismiss: () -> Unit,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onPublishNow: () -> Unit,
    onRefresh: () -> Unit,
    onReschedule: () -> Unit,
    onDelete: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmingDelete by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val downloadPercent = download?.percent ?: 0
    val scheduled = item.schedule

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        dragHandle = { SheetHandle() },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
        ) {
            // رأس مختصر: رقم الريل وموعده فقط.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Box(
                    modifier = Modifier
                        .height(24.dp)
                        .clip(RoundedCornerShape(50))
                        .background(scheme.surfaceContainerHighest)
                        .padding(horizontal = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "#$number",
                        color = Accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.reel_number, number),
                        color = scheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    item.schedule?.at?.takeIf { it > 0L }?.let { at ->
                        Text(
                            text = ScheduleSlots.formatShort(at),
                            color = scheme.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                    }
                }
            }

            SheetGroup {
                // معاينة الفيديو المخزّن في Cloudflare داخل التطبيق كلمحة قصيرة.
                SheetRow(
                    label = stringResource(R.string.reel_view),
                    tint = Accent,
                    onClick = onPreview,
                ) {
                    ReelGlyph(color = Accent, modifier = Modifier.size(16.dp))
                }

                if (SchedulePolicy.canScheduleUrl(item.url)) {
                    SheetDivider()
                    SheetRow(
                        label = if (download?.running == true) {
                            stringResource(R.string.reel_downloading, downloadPercent)
                        } else {
                            stringResource(R.string.reel_download)
                        },
                        tint = scheme.onSurface,
                        onClick = onDownload,
                    ) {
                        DownloadGlyph(color = scheme.onSurface, modifier = Modifier.size(16.dp))
                    }
                }

                // النشر الآن: يلغي العدّاد ويبدأ نفس سلسلة النشر على الخادم فوراً.
                if (scheduled != null && scheduled.canPublishNow) {
                    SheetDivider()
                    SheetRow(
                        label = if (publishing) {
                            stringResource(R.string.reel_publish_now_running)
                        } else {
                            stringResource(R.string.reel_publish_now)
                        },
                        tint = if (publishing) scheme.onSurfaceVariant else Accent,
                        onClick = { if (!publishing) onPublishNow() },
                    ) {
                        PublishNowGlyph(
                            color = if (publishing) scheme.onSurfaceVariant else Accent,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }

                // تحديث فوري: يقرأ Firebase والخادم من جديد لكل معلومات هذا الريل.
                if (scheduled != null) {
                    SheetDivider()
                    SheetRow(
                        label = stringResource(R.string.reel_refresh),
                        tint = scheme.onSurface,
                        onClick = onRefresh,
                    ) {
                        RefreshGlyph(color = scheme.onSurface, modifier = Modifier.size(16.dp))
                    }
                }

                if (SchedulePolicy.canSchedule(item) &&
                    (scheduled == null || scheduled.canEditSchedule)
                ) {
                    SheetDivider()
                    SheetRow(
                        label = if (scheduled == null) {
                            stringResource(R.string.reel_schedule)
                        } else {
                            stringResource(R.string.schedule_change)
                        },
                        tint = scheme.onSurface,
                        onClick = onReschedule,
                    ) {
                        CalendarGlyph(color = scheme.onSurface, modifier = Modifier.size(16.dp))
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // الحذف لا رجعة فيه: ضغطة أولى تسأل، والثانية تحذف.
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = scheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SheetRow(
                    label = if (confirmingDelete) {
                        stringResource(R.string.reel_delete_confirm)
                    } else {
                        stringResource(R.string.reel_delete)
                    },
                    tint = DeleteTint,
                    onClick = {
                        if (confirmingDelete) onDelete() else confirmingDelete = true
                    },
                ) {
                    TrashGlyph(color = DeleteTint, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SheetHandle() {
    Box(
        modifier = Modifier
            .padding(top = 9.dp, bottom = 5.dp)
            .width(34.dp)
            .height(4.dp)
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.outline),
    )
}

/** كتلة إجراءات واحدة بحواف دائرية تجعل القائمة مدمجة ومتراصّة. */
@Composable
private fun SheetGroup(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column { content() }
    }
}

@Composable
private fun SheetDivider() {
    HorizontalDivider(
        color = Outline,
        thickness = 1.dp,
        modifier = Modifier.padding(start = 50.dp),
    )
}

@Composable
private fun SheetRow(
    label: String,
    tint: Color,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            modifier = Modifier
                .size(27.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(Color.White.copy(alpha = 0.055f)),
            contentAlignment = Alignment.Center,
        ) { icon() }
        Text(
            text = label,
            color = tint,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private class PreviewVideoHolder {
    var view: VideoView? = null
}

/** مدة بشكل د:ثا مثل 0:23 (أرقام لاتينية دائماً). */
private fun previewClock(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1_000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}

/**
 * عرض الريل داخل التطبيق: يشغّل الفيديو المخزّن في Cloudflare من بدايته حتى
 * نهايته، ثم يعيده من البداية في حلقة، والمربع نفسه لا يغلق باللمس. اللمس في
 * أي مكان فاضي حوله يغلق العرض ويوقف الصوت والتشغيل.
 */
@Composable
private fun ReelPreviewDialog(url: String, onDismiss: () -> Unit) {
    var prepared by remember(url) { mutableStateOf(false) }
    var failed by remember(url) { mutableStateOf(false) }
    val holder = remember(url) { PreviewVideoHolder() }
    // طول الفيديو وموضع التشغيل الحالي: البار والعدّاد يُحسبان منهما.
    var durationMs by remember(url) { mutableLongStateOf(0L) }
    var positionMs by remember(url) { mutableLongStateOf(0L) }

    // نقرأ موضع التشغيل باستمرار ما دام الفيديو شغّالاً، فيتقدم البار وعدّاد
    // الوقت المتبقي، ويعود للصفر لما يعيد الفيديو نفسه من البداية.
    LaunchedEffect(prepared, url) {
        while (prepared) {
            val view = holder.view ?: break
            val total = view.duration
            if (total > 0) durationMs = total.toLong()
            val current = view.currentPosition
            if (current >= 0) positionMs = current.toLong().coerceAtMost(total.coerceAtLeast(0).toLong())
            delay(100L)
        }
    }

    DisposableEffect(url) {
        onDispose {
            runCatching { holder.view?.stopPlayback() }
            holder.view = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.82f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .width(214.dp)
                        .aspectRatio(REEL_ASPECT)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.Black)
                        .border(
                            1.dp,
                            Color.White.copy(alpha = 0.14f),
                            RoundedCornerShape(18.dp),
                        )
                        // الضغط على الفيديو نفسه لا يغلق العرض: يستهلك اللمسة
                        // وحدها حتى لا تصل إلى الخلفية.
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    AndroidView(
                        factory = { ctx ->
                            VideoView(ctx).also { view ->
                                holder.view = view
                                view.setVideoURI(Uri.parse(url))
                                view.setOnPreparedListener { media ->
                                    prepared = true
                                    media.isLooping = false
                                    // الصوت يعمل مثل أي مشغّل فيديو.
                                    media.setVolume(1f, 1f)
                                    if (media.duration > 0) durationMs = media.duration.toLong()
                                    positionMs = 0L
                                    view.start()
                                }
                                // عند النهاية يعود للبداية فوراً ويعيد التشغيل.
                                view.setOnCompletionListener { completed ->
                                    runCatching {
                                        completed.seekTo(0)
                                        completed.start()
                                        positionMs = 0L
                                    }
                                }
                                view.setOnErrorListener { _, _, _ ->
                                    failed = true
                                    true
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )

                    if (!prepared && !failed) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = Accent,
                            strokeWidth = 2.dp,
                        )
                    }
                    if (failed) {
                        Text(
                            text = stringResource(R.string.reel_preview_failed),
                            color = TextPrimary,
                            style = MaterialTheme.typography.labelMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                // بار التقدم تحت الفيديو: طول الفيديو والوقت المتبقي لنهايته.
                val total = durationMs.coerceAtLeast(0L)
                val fraction = if (total > 0L) {
                    (positionMs.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val left = (total - positionMs).coerceAtLeast(0L)
                Column(Modifier.width(214.dp)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.18f)),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(fraction)
                                .fillMaxHeight()
                                .background(Accent),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(
                                R.string.reel_preview_duration,
                                previewClock(total),
                            ),
                            color = Color.White.copy(alpha = 0.74f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(
                            text = stringResource(
                                R.string.reel_preview_remaining,
                                previewClock(left),
                            ),
                            color = Color.White.copy(alpha = 0.74f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.reel_preview_hint),
                    color = Color.White.copy(alpha = 0.62f),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun ReelsHeader() {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }

    val scale by animateFloatAsState(
        targetValue = if (shown) 1f else 0.8f,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "header-scale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(durationMillis = 300),
        label = "header-alpha",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer(scaleX = scale, scaleY = scale, alpha = alpha),
        ) {
            GridGlyph(color = TextPrimary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(7.dp))
            Box(
                Modifier
                    .width(54.dp)
                    .height(1.dp)
                    .background(TextPrimary),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReelCell(
    modifier: Modifier = Modifier,
    item: SavedItem,
    clock: StateFlow<Long>,
    // أول ثلاث خانات: عدّادها وحالتها يُقرآن لحظياً كل ثانية من ساعة الخادم.
    liveClock: Boolean = false,
    // شفافية الخانة جاهزة من القريد: لا أنيميشن تعتيم داخل كل خانة.
    dimAlpha: Float,
    // الخانة المفتوحة إعداداتها تبرز، والريل القادم من المشاركة يلمع.
    focused: Boolean,
    highlighted: Boolean = false,
    images: AvatarLoader,
    download: DownloadUi?,
    exit: ReelExitKind?,
    dragging: Boolean,
    // الخانة الأصلية للريل المسحوب: تبقى في مكانها وتستقبل الإصبع لكن بلا رسم.
    hidden: Boolean = false,
    // نسخة العرض في الطبقة العليا لا تتفاعل مع اللمس.
    interactive: Boolean = true,
    onDragStart: (IntSize) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onClick: () -> Unit,
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit,
    // زر صغير في زاوية الخانة: يفتح الفيديو في منصته (انستا/تيكتوك).
    onOpenExternal: () -> Unit = {},
) {
    // الغلاف يُقرأ أولاً من الكاش بشكل متزامن، فالخانة التي تعود إلى الشاشة
    // بعد تمرير ترسم صورتها في أول إطار بدل أن تعيد تنزيلها من الشبكة.
    val cached = remember(item.thumbnail) { images.peek(item.thumbnail, THUMB_TARGET_PX) }
    val thumbnail by produceState<ImageBitmap?>(initialValue = cached, item.thumbnail) {
        if (value == null) {
            val url = item.thumbnail?.takeIf { it.isNotBlank() }
            if (url != null) {
                value = images.load(url, targetSize = THUMB_TARGET_PX)
                // فشل عابر (شبكة أو رابط موقع منتهي): محاولة ثانية بدل خانة بلا غلاف.
                if (value == null) {
                    delay(1_500L)
                    value = images.load(url, targetSize = THUMB_TARGET_PX)
                }
            }
        }
    }

    val bitmap = thumbnail
    val busy = download?.running == true

    // ظهور الغلاف بتلاشي بدل ما يقفز الصورة دفعة واحدة. لكن الخانة التي جاء
    // غلافها من الكاش — وهي الحالة الغالبة أثناء التمرير — ترسمه في أول إطار
    // بلا أنيميشن أصلاً، فلا نُشغّل أنيميشن لكل خانة تدخل الشاشة.
    val thumbAlpha = if (cached == null) {
        animateFloatAsState(
            targetValue = if (bitmap != null) 1f else 0f,
            animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing),
            label = "thumb-alpha",
        )
    } else {
        null
    }
    // شريط التحميل يتحرّك بنعومة، والخانة التي لا تحمّل شيئاً لا تملك أنيميشن.
    val downloadFraction: Float = if (busy) {
        animateFloatAsState(
            targetValue = ((download?.percent ?: 0).coerceIn(0, 100)) / 100f,
            animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
            label = "download-fraction",
        ).value
    } else {
        0f
    }

    // خروج الريل بعد النشر/التنظيف: نخفت المحتوى، نظهر علامة الصح، ثم نختفي.
    // ثلاث حالة أنيميشن تُركَّب فقط في الخانة التي تخرج فعلاً.
    val exiting = exit == ReelExitKind.Published || exit == ReelExitKind.CleanupDone
    val exitContentAlpha = if (exiting) remember { Animatable(1f) } else null
    val exitCellAlpha = if (exiting) remember { Animatable(1f) } else null
    val exitCellScale = if (exiting) remember { Animatable(1f) } else null
    if (exiting && exitContentAlpha != null && exitCellAlpha != null && exitCellScale != null) {
        LaunchedEffect(exit) {
            delay(420) // نترك علامة الصح تظهر بوضوح أولاً
            launch { exitContentAlpha.animateTo(0f, tween(360, easing = FastOutSlowInEasing)) }
            delay(if (exit == ReelExitKind.CleanupDone) 1200 else 900)
            launch { exitCellAlpha.animateTo(0f, tween(460, easing = FastOutSlowInEasing)) }
            exitCellScale.animateTo(0.92f, tween(460, easing = FastOutSlowInEasing))
        }
    }

    val haptics = LocalHapticFeedback.current
    // الريل القادم من المشاركة: لمعة بيضاء قصيرة ونبضة حجم تشير إليه.
    val highlight = if (highlighted) remember(item.id) { Animatable(0f) } else null
    if (highlight != null) {
        LaunchedEffect(Unit) {
            highlight.animateTo(1f, tween(HIGHLIGHT_MS.toInt(), easing = LinearEasing))
        }
    }
    // طبقة الرسم تُضاف فقط عند وجود ما يستحقّها: خانة ساكنة في شبكة من 40 خانة
    // لا تحتاج طبقة خاصة. والقيم المتحرّكة تُقرأ داخل lambda الرسم لا في
    // التركيب، فلا يُعاد تركيب الخانة في كل إطار أثناء السحب أو الخروج.
    val needsLayer = hidden || exiting || dragging || dimAlpha != 1f || highlighted

    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(REEL_ASPECT)
            .clip(RoundedCornerShape(6.dp))
            .background(CellBrush)
            .then(
                if (needsLayer) {
                    Modifier.graphicsLayer {
                        alpha = if (hidden) 0f else dimAlpha * (exitCellAlpha?.value ?: 1f)
                        val pulse = highlight?.let { anim ->
                            val p = anim.value
                            1f + 0.07f * (1f - p) * sin(p * 6.2831855f)
                        } ?: 1f
                        val scale = (if (dragging) 1.06f else 1f) *
                            (exitCellScale?.value ?: 1f) * pulse
                        scaleX = scale
                        scaleY = scale
                    }
                } else {
                    Modifier
                },
            )
            .then(
                if (focused || dragging) {
                    Modifier.border(1.dp, Accent, RoundedCornerShape(6.dp))
                } else {
                    Modifier
                },
            )
            .then(
                if (highlight != null) {
                    Modifier.drawWithContent {
                        drawContent()
                        val flash = (1f - highlight.value).coerceIn(0f, 1f)
                        if (flash > 0f) {
                            drawRect(Color.White.copy(alpha = 0.18f * flash * flash))
                            val stroke = 2.5.dp.toPx()
                            val inset = stroke / 2f
                            drawRoundRect(
                                color = Accent.copy(alpha = flash),
                                topLeft = Offset(inset, inset),
                                size = Size(size.width - stroke, size.height - stroke),
                                cornerRadius = CornerRadius(6.dp.toPx()),
                                style = Stroke(width = stroke),
                            )
                        }
                    }
                } else {
                    Modifier
                },
            )
            // الضغط المطوّل بداية السحب: الحركة بعده تنقل الريل بين الخانات.
            .pointerInput(item.id, item.schedule?.at, item.schedule?.state, exit, interactive, item.ingest) {
                if (exit != null || item.ingest != null || !interactive || !item.canReorder()) {
                    return@pointerInput
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDragStart(size)
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        onDrag(amount)
                    },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragCancel() },
                )
            }
            // ريل ما زال يُضاف وقائمة الخطوات الثلاثة معروضة: ضغطتان متتاليتان
            // على الغلاف تجدّدان حالته فوراً في كل مرة.
            .pointerInput(item.id, item.ingest != null, interactive) {
                if (item.ingest == null || !interactive) return@pointerInput
                detectTapGestures(onDoubleTap = { onRefresh() })
            }
            .clickable(
                enabled = exit == null && item.ingest == null && interactive,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    // القراءة داخل الرسم لا في التركيب: الخانة الخارجة تخفت 60 إطاراً
                    // وإعادة تركيب محتواها كل إطار عمل ثقيل بلا فائدة.
                    if (exitContentAlpha != null) {
                        Modifier.graphicsLayer { alpha = exitContentAlpha.value }
                    } else {
                        Modifier
                    },
                ),
        ) {
            if (item.ingest == null) {
                if (bitmap != null) {
                    // الغلاف خلفية باهتة معتّمة بفلتر لون واحد: طبقة رسم واحدة
                    // لكل خانة بدل صورة نصف شفافة وفوقها مربع أسود.
                    Image(
                        bitmap = bitmap,
                        contentDescription = reelLabel(item),
                        contentScale = ContentScale.Crop,
                        colorFilter = CellImageFilter,
                        modifier = if (thumbAlpha != null) {
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = thumbAlpha.value }
                        } else {
                            Modifier.fillMaxSize()
                        },
                    )
                } else {
                    ReelGlyph(
                        color = TextMuted.copy(alpha = 0.7f),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(26.dp),
                    )
                }
            }

        // زر الإعدادات: ثلاث نقاط داخل الخانة، بدل الضغط المطوّل الذي صار للسحب.
        if (exit == null && item.ingest == null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(
                        onClickLabel = stringResource(R.string.reel_settings),
                        onClick = onOpenSettings,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                DotsGlyph(color = Color.White, modifier = Modifier.size(15.dp))
            }
        }

        // علامة التسجيل وحالة التحميل في الزاوية المقابلة، بلا رقم ولا كود.
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (item.ingest == null) {
            if (item.registered) {
                Box(
                    modifier = Modifier
                        .size(21.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.5f))
                        .clickable(
                            onClickLabel = stringResource(R.string.reel_view),
                            onClick = onOpenExternal,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    ReelGlyph(color = Color.White, modifier = Modifier.size(12.dp))
                }
            }

            if (download?.done == true) {
                Box(
                    modifier = Modifier
                        .size(19.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    DownloadGlyph(color = Color.White, modifier = Modifier.size(11.dp))
                }
            }

            if (download?.error != null) {
                Box(
                    modifier = Modifier
                        .size(19.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "!", color = ErrorTint, fontSize = 11.sp)
                }
            }
            }
        }

        // تاريخ النشر في منتصف الخانة: الغلاف خلفية باهتة والنص هو البطل.
        // أثناء إضافة المشاركة نُخفي المحتوى العادي كي لا يتداخل مع قائمة الخطوات.
        if (item.ingest == null) {
            val schedule = item.schedule
            val scheduledAt = schedule?.at?.takeIf { it > 0L }
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (schedule != null && scheduledAt != null) {
                    val dateText = remember(scheduledAt) {
                        ScheduleSlots.formatDate(ScheduleSlots.dateOf(scheduledAt))
                    }
                    val timeText = remember(scheduledAt) {
                        val time = ScheduleSlots.timeOf(scheduledAt)
                        ScheduleSlots.formatTime(time.hour, time.minute)
                    }
                    Text(
                        text = dateText,
                        color = Color.White,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                    Text(
                        text = timeText,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                    ScheduleStateLine(
                        schedule = schedule,
                        scheduledAt = scheduledAt,
                        clock = clock,
                        liveClock = liveClock,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.reel_no_date),
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // نزيل التحميل من الخادم إلى الجهاز: النسبة فوق البطاقة.
        if (item.ingest == null && busy) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.66f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 10.dp),
                ) {
                    Text(
                        text = "${download?.percent ?: 0}%",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.26f)),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(downloadFraction)
                                .fillMaxHeight()
                                .background(Accent),
                        )
                    }
                }
            }
        }
        }

        // علامة النشر أو الحذف: تظهر بأنيميشن ثم تختفي الخانة نفسها.
        if (exit != null) {
            ReelExitOverlay(kind = exit)
        }

        // إضافة عبر المشاركة: الخانة نفسها تتحوّل إلى قائمة خطوات حيّة،
        // ثم تعود خانة ريل عادية بعد علامة نجاح أو فشل قصيرة.
        item.ingest?.let { ingest ->
            IngestOverlay(
                ingest = ingest,
                item = item,
            )
        }
    }
}

/**
 * حالة النشر الحية داخل الخانة. تقرأ حالة Firebase/الخادم وتعرضها كما هي،
 * بما في ذلك التنظيف بعد النشر، قبل أن تختفي الخانة بعد تأكيد التنظيف.
 */
@Composable
private fun ScheduleStateLine(
    schedule: PublishSchedule,
    scheduledAt: Long,
    clock: StateFlow<Long>,
    liveClock: Boolean = false,
) {
    // الخانات المنشورة لا تحتاج الساعة إطلاقاً. أول ثلاث خانات تسحب الساعة
    // كل ثانية دائماً، والبقية بخطوة مناسبة لنصّها حتى لا تُعاد تركيب كل
    // الخانات المعروضة كل ثانية أثناء التمرير.
    val needsClock = liveClock || schedule.state != ScheduleSlots.STATE_PUBLISHED
    val now by produceState(
        initialValue = if (needsClock) clock.value else 0L,
        schedule.state,
        schedule.at,
        clock,
        liveClock,
    ) {
        if (!needsClock) return@produceState
        while (true) {
            val t = clock.value
            value = t
            val remaining = schedule.at - t
            val live = schedule.state != ScheduleSlots.STATE_SCHEDULED
            delay(
                when {
                    liveClock -> 1_000L
                    live -> 2_000L
                    remaining in 1..3_600_000L -> 1_000L
                    remaining > 3_600_000L -> 30_000L
                    else -> 5_000L
                },
            )
        }
    }
    val stageText = schedule.liveStageText(now)
    val cleanupText = schedule.cleanupStatusText(now)
    val detail = buildList {
        if (schedule.manualPublish && schedule.isPublishingOrPublished()) {
            add(stringResource(R.string.reel_live_source_manual))
        }
        if (schedule.attempts > 1) add(stringResource(R.string.reel_live_attempt, schedule.attempts))
        cleanupText?.let { add(it) }
    }.joinToString(" · ")

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (schedule.isPublishingOrPublished() || schedule.isActiveLiveState(now)) {
            Text(
                text = stringResource(R.string.reel_live_title),
                color = Accent.copy(alpha = 0.95f),
                fontSize = 7.sp,
                lineHeight = 8.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
        Text(
            text = stageText,
            color = Color.White.copy(alpha = 0.94f),
            fontSize = 8.sp,
            lineHeight = 10.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (detail.isNotBlank()) {
            Text(
                text = detail,
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 7.sp,
                lineHeight = 9.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PublishSchedule.liveStageText(now: Long): String = when {
    // الحالات الخاصة أولاً: publishedAt يكون موجوداً أيضاً أثناء verifying
    // وcleaning وunverified، فلا يجوز أن يخفي حالتها الحقيقية.
    state == ScheduleSlots.STATE_FAILED -> stringResource(R.string.reel_live_stage_failed)
    state == ScheduleSlots.STATE_UNVERIFIED -> stringResource(R.string.reel_live_stage_unverified)
    state == ScheduleSlots.STATE_CLEANING -> stringResource(R.string.reel_live_stage_cleaning)
    state == ScheduleSlots.STATE_VERIFYING -> stringResource(R.string.reel_live_stage_verifying)
    state == ScheduleSlots.STATE_PUBLISHING -> stringResource(R.string.reel_live_stage_publishing)
    // نشر فعلي على إنستغرام أو اكتماله: يبقى هذا النص حتى لو كان الموعد في
    // المستقبل (نشر يدوي).
    state == ScheduleSlots.STATE_PUBLISHED || publishedAt > 0L ->
        stringResource(R.string.reel_live_stage_published)
    // ما دام الموعد لم يحن بعد، اعرض العدّاد حتى آخر ثانية، بغضّ النظر عن
    // حالة التحضير (prepared/preparing/creating)، كي لا يختفي العدّاد قبل
    // وقت النشر.
    at > 0L && at > now -> stringResource(
        R.string.reel_countdown,
        ScheduleSlots.formatCountdown(at - now),
    )
    state == ScheduleSlots.STATE_PREPARED -> stringResource(R.string.reel_live_stage_prepared)
    state == ScheduleSlots.STATE_PREPARING -> stringResource(R.string.reel_live_stage_preparing)
    state == ScheduleSlots.STATE_CREATING -> stringResource(R.string.reel_live_stage_creating)
    else -> stringResource(R.string.reel_live_stage_scheduled)
}

@Composable
private fun PublishSchedule.cleanupStatusText(now: Long): String? {
    val cleanupErr = cleanupError?.takeIf { it.isNotBlank() }
    // أي خطأ تنظيف يظهر فوراً حتى أثناء cleaning، وإلا بقي المالك يرى
    // "جارٍ التنظيف" بينما الخادم عالق على خطأ حقيقي.
    if (cleanupErr != null) {
        return stringResource(R.string.reel_live_cleanup_error, cleanupErr)
    }
    return when {
        state == ScheduleSlots.STATE_CLEANING && cleanupAt > now ->
            stringResource(R.string.reel_live_cleanup_pending)
        state == ScheduleSlots.STATE_CLEANING && cleanupR2Deleted && cleanupRecordsPresent ->
            stringResource(R.string.reel_live_cleanup_checking)
        state == ScheduleSlots.STATE_CLEANING ->
            stringResource(R.string.reel_live_cleanup_running)
        state == ScheduleSlots.STATE_PUBLISHED && !cleanupRecordsPresent && cleanupR2Deleted ->
            stringResource(R.string.reel_live_cleanup_done)
        else -> null
    }
}

private fun PublishSchedule.isPublishingOrPublished(): Boolean =
    isPublishing || state == ScheduleSlots.STATE_PUBLISHED || publishedAt > 0L

private fun PublishSchedule.isActiveLiveState(now: Long): Boolean =
    isPublishingOrPublished() ||
        state == ScheduleSlots.STATE_FAILED ||
        state == ScheduleSlots.STATE_UNVERIFIED ||
        (at > 0L && at <= now)

/** مثلث تشغيل صغير: "انشر الآن". */
@Composable
private fun PublishNowGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val triangle = Path().apply {
            moveTo(w * 0.24f, h * 0.16f)
            lineTo(w * 0.86f, h * 0.50f)
            lineTo(w * 0.24f, h * 0.84f)
            close()
        }
        drawPath(triangle, color)
    }
}

/** إضافة عبر المشاركة: تأثير تحميل على الخانة نفسها + قائمة خطوات حيّة. */
@Composable
private fun IngestOverlay(
    ingest: IngestState,
    item: SavedItem,
    modifier: Modifier = Modifier,
) {
    // نُبقي الحالتين كـState ونقرأهما داخل طور الرسم فقط: الحركة تُحدّث الرسم
    // ولا تُعيد تركيب الخانة ولا حساب تخطيطها في كل إطار.
    val transition = rememberInfiniteTransition(label = "ingest")
    val pulse = transition.animateFloat(
        initialValue = 0.18f,
        targetValue = 0.42f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "ingest-pulse",
    )
    val sweep = transition.animateFloat(
        initialValue = -0.6f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(1700, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "ingest-sweep",
    )

    val result = ingest.phase != IngestPhase.LOADING
    val success = ingest.phase == IngestPhase.SUCCESS
    val scrim = if (result) 0.72f else 0.62f

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = scrim)),
    ) {
        if (!result) {
            // تأثير على الخانة نفسها: وهج متحرّك يغطي الخلية، بلا رمز تحميل.
            Box(
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        // الفراشاة تُبنى وقت الرسم لا وقت التركيب، فلا تُلغى
                        // الذاكرة ولا يُسجَّل إعادة التركيب مع كل إطار.
                        val alpha = pulse.value
                        val at = sweep.value
                        drawRect(
                            brush = Brush.linearGradient(
                                colorStops = arrayOf(
                                    (at - 0.35f).coerceIn(0f, 1f) to Color.White.copy(alpha = 0f),
                                    at.coerceIn(0f, 1f) to Color.White.copy(alpha = alpha),
                                    (at + 0.35f).coerceIn(0f, 1f) to Color.White.copy(alpha = 0f),
                                ),
                            ),
                        )
                    },
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (result) {
                IngestResultMark(success = success)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(
                        if (success) R.string.ingest_done else R.string.ingest_failed,
                    ),
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(
                    text = stringResource(R.string.ingest_title),
                    color = Color.White.copy(alpha = 0.94f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Column(
                    horizontalAlignment = Alignment.Start,
                    modifier = Modifier.wrapContentWidth(),
                ) {
                    IngestStepRow(
                        label = stringResource(R.string.ingest_step_reel),
                        done = item.registered,
                        active = !item.registered,
                    )
                    Spacer(Modifier.height(6.dp))
                    IngestStepRow(
                        label = stringResource(R.string.ingest_step_schedule),
                        done = item.scheduleSynced,
                        active = item.registered && !item.scheduleSynced,
                    )
                    Spacer(Modifier.height(6.dp))
                    val cloudDone = item.isArchived()
                    val cloudLabel = if (!cloudDone && item.archiveProgress > 0) {
                        stringResource(R.string.ingest_step_cloud_progress, item.archiveProgress.coerceIn(0, 100))
                    } else {
                        stringResource(R.string.ingest_step_cloud)
                    }
                    IngestStepRow(
                        label = cloudLabel,
                        done = cloudDone,
                        active = item.registered && !cloudDone,
                    )
                }
            }
        }
    }
}

@Composable
private fun IngestStepRow(label: String, done: Boolean, active: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .border(
                    width = 1.dp,
                    color = when {
                        done -> Accent
                        active -> Color.White.copy(alpha = 0.85f)
                        else -> Color.White.copy(alpha = 0.28f)
                    },
                    shape = CircleShape,
                )
                .background(if (done) Accent else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            if (done) {
                CheckGlyph(progress = 1f, color = Color.White, modifier = Modifier.size(8.dp))
            } else if (active) {
                Box(
                    Modifier
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.85f)),
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            color = when {
                done -> Color.White.copy(alpha = 0.95f)
                active -> Color.White.copy(alpha = 0.88f)
                else -> Color.White.copy(alpha = 0.45f)
            },
            fontSize = 8.sp,
            lineHeight = 10.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** علامة خروج الخانة: تأكيد تنظيف، نشر، أو حذف. */
@Composable
private fun ReelExitOverlay(kind: ReelExitKind, modifier: Modifier = Modifier) {
    val positive = kind == ReelExitKind.Published || kind == ReelExitKind.CleanupDone
    val tint = if (positive) Accent else DeleteTint
    val scrim = remember { Animatable(0f) }
    val scale = remember { Animatable(0.72f) }
    val reveal = remember { Animatable(0f) }

    LaunchedEffect(kind) {
        launch { scrim.animateTo(1f, tween(180, easing = FastOutSlowInEasing)) }
        launch {
            scale.animateTo(1.04f, tween(240, easing = FastOutSlowInEasing))
            scale.animateTo(1f, tween(160, easing = FastOutSlowInEasing))
        }
        launch {
            reveal.animateTo(
                targetValue = 1f,
                animationSpec = tween(if (positive) 420 else 360, delayMillis = 60, easing = FastOutSlowInEasing),
            )
        }
        if (kind == ReelExitKind.Deleted) {
            delay(860)
            scrim.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f * scrim.value)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer(alpha = scrim.value, scaleX = scale.value, scaleY = scale.value),
        ) {
            Box(
                modifier = Modifier.size(38.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (positive) {
                    CheckGlyph(
                        progress = reveal.value,
                        color = tint,
                        modifier = Modifier.size(30.dp),
                    )
                } else {
                    DeleteGlyph(
                        progress = reveal.value,
                        color = tint,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(
                    when (kind) {
                        ReelExitKind.Published -> R.string.schedule_published
                        ReelExitKind.CleanupDone -> R.string.reel_live_cleanup_done
                        ReelExitKind.Deleted -> R.string.reel_deleted
                    },
                ),
                color = Color.White.copy(alpha = scrim.value),
                fontSize = 8.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** نتيجة انتهاء التشيكليست داخل الخانة: علامة واضحة ومتحركة. */
@Composable
private fun IngestResultMark(success: Boolean, modifier: Modifier = Modifier) {
    val scale = remember { Animatable(0.72f) }
    val reveal = remember { Animatable(0f) }
    val tint = if (success) Accent else DeleteTint

    LaunchedEffect(success) {
        launch {
            scale.animateTo(1.05f, tween(220, easing = FastOutSlowInEasing))
            scale.animateTo(1f, tween(140, easing = FastOutSlowInEasing))
        }
        reveal.animateTo(1f, tween(if (success) 420 else 340, easing = FastOutSlowInEasing))
    }

    Box(
        modifier = modifier
            .size(34.dp)
            .graphicsLayer(scaleX = scale.value, scaleY = scale.value),
        contentAlignment = Alignment.Center,
    ) {
        if (success) {
            CheckGlyph(progress = reveal.value, color = tint, modifier = Modifier.size(28.dp))
        } else {
            DeleteGlyph(progress = reveal.value, color = tint, modifier = Modifier.size(26.dp))
        }
    }
}

/** صح يُرسم تدريجياً بخط واضح. */
@Composable
private fun CheckGlyph(progress: Float, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = (w * 0.13f).coerceAtLeast(2f)
        val start = Offset(w * 0.16f, h * 0.54f)
        val corner = Offset(w * 0.40f, h * 0.76f)
        val end = Offset(w * 0.84f, h * 0.28f)

        val first = (progress / 0.45f).coerceIn(0f, 1f)
        val second = ((progress - 0.45f) / 0.55f).coerceIn(0f, 1f)

        drawLine(
            color = color,
            start = start,
            end = Offset(
                start.x + (corner.x - start.x) * first,
                start.y + (corner.y - start.y) * first,
            ),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        if (second > 0f) {
            drawLine(
                color = color,
                start = corner,
                end = Offset(
                    corner.x + (end.x - corner.x) * second,
                    corner.y + (end.y - corner.y) * second,
                ),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/** علامة حذف/X متحركة وواضحة. */
@Composable
private fun DeleteGlyph(progress: Float, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val stroke = (s * 0.13f).coerceAtLeast(2f)
        val pad = s * 0.22f
        val first = (progress / 0.5f).coerceIn(0f, 1f)
        val second = ((progress - 0.5f) / 0.5f).coerceIn(0f, 1f)

        val a1 = Offset(pad, pad)
        val a2 = Offset(s - pad, s - pad)
        drawLine(
            color = color,
            start = a1,
            end = Offset(a1.x + (a2.x - a1.x) * first, a1.y + (a2.y - a1.y) * first),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        if (second > 0f) {
            val b1 = Offset(s - pad, pad)
            val b2 = Offset(pad, s - pad)
            drawLine(
                color = color,
                start = b1,
                end = Offset(b1.x + (b2.x - b1.x) * second, b1.y + (b2.y - b1.y) * second),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/** سلة مهملات مرسومة بنفس أسلوب بقية الأيقونات، بلا مكتبة إضافية. */
@Composable
fun TrashGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val stroke = s * 0.11f

        // الغطاء والمقبض.
        drawLine(
            color = color,
            start = Offset(s * 0.14f, s * 0.28f),
            end = Offset(s * 0.86f, s * 0.28f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(s * 0.40f, s * 0.28f),
            end = Offset(s * 0.40f, s * 0.14f),
            strokeWidth = stroke * 0.85f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(s * 0.40f, s * 0.14f),
            end = Offset(s * 0.60f, s * 0.14f),
            strokeWidth = stroke * 0.85f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(s * 0.60f, s * 0.14f),
            end = Offset(s * 0.60f, s * 0.28f),
            strokeWidth = stroke * 0.85f,
            cap = StrokeCap.Round,
        )

        // جسم السلة.
        val body = Path().apply {
            moveTo(s * 0.24f, s * 0.36f)
            lineTo(s * 0.30f, s * 0.86f)
            lineTo(s * 0.70f, s * 0.86f)
            lineTo(s * 0.76f, s * 0.36f)
        }
        drawPath(
            body,
            color = color,
            style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        drawLine(
            color = color,
            start = Offset(s * 0.42f, s * 0.46f),
            end = Offset(s * 0.44f, s * 0.74f),
            strokeWidth = stroke * 0.7f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(s * 0.58f, s * 0.46f),
            end = Offset(s * 0.56f, s * 0.74f),
            strokeWidth = stroke * 0.7f,
            cap = StrokeCap.Round,
        )
    }
}

/** تقويم بسيط لصف "تغيير تاريخ الجدولة". */
@Composable
internal fun CalendarGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val stroke = s * 0.09f

        drawRoundRect(
            color = color,
            topLeft = Offset(s * 0.12f, s * 0.20f),
            size = Size(s * 0.76f, s * 0.68f),
            cornerRadius = CornerRadius(s * 0.14f),
            style = Stroke(stroke),
        )
        drawLine(
            color = color,
            start = Offset(s * 0.12f, s * 0.40f),
            end = Offset(s * 0.88f, s * 0.40f),
            strokeWidth = stroke,
        )
        drawLine(
            color = color,
            start = Offset(s * 0.34f, s * 0.10f),
            end = Offset(s * 0.34f, s * 0.28f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(s * 0.66f, s * 0.10f),
            end = Offset(s * 0.66f, s * 0.28f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/** سهم دائري: صف "تحديث" في قائمة الريل. */
@Composable
private fun RefreshGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val stroke = s * 0.11f
        val inset = s * 0.16f
        val radius = s * 0.34f
        val centre = s * 0.5f

        drawArc(
            color = color,
            startAngle = -50f,
            sweepAngle = 280f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(s - inset * 2, s - inset * 2),
            style = Stroke(stroke, cap = StrokeCap.Round),
        )

        // رأس السهم عند نهاية القوس أعلى اليسار (زاوية 230 درجة).
        val end = Offset(
            centre + radius * -0.643f,
            centre + radius * -0.766f,
        )
        val leg = s * 0.22f
        drawLine(
            color = color,
            start = end,
            end = Offset(end.x - leg * 0.996f, end.y + leg * 0.087f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = end,
            end = Offset(end.x - leg * 0.258f, end.y + leg * 0.967f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/** ثلاث نقاط رأسية: زر إعدادات الريل داخل الخانة. */
@Composable
private fun DotsGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val radius = size.minDimension * 0.11f
        val centreX = size.width / 2f
        drawCircle(color, radius = radius, center = Offset(centreX, size.height * 0.18f))
        drawCircle(color, radius = radius, center = Offset(centreX, size.height * 0.50f))
        drawCircle(color, radius = radius, center = Offset(centreX, size.height * 0.82f))
    }
}

@Composable
private fun EmptyReels(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 34.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ReelGlyph(color = TextMuted, modifier = Modifier.size(34.dp))
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.reels_empty_title),
            color = TextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = stringResource(R.string.reels_empty_body),
            color = TextMuted,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
        )
    }
}

/** أيقونة شبكة ٣×٣ مرسومة، حتى لا نحتاج مكتبة أيقونات إضافية. */
@Composable
private fun GridGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val cell = size.minDimension / 3f
        val gap = cell * 0.16f

        for (row in 0..2) {
            for (column in 0..2) {
                drawRect(
                    color = color,
                    topLeft = Offset(column * cell + gap / 2f, row * cell + gap / 2f),
                    size = Size(cell - gap, cell - gap),
                )
            }
        }
    }
}

/** أيقونة ريل: مستطيل بزوايا دائرية بداخله مثلث تشغيل. */
@Composable
fun ReelGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val side = size.minDimension
        val stroke = side * 0.08f

        drawRoundRect(
            color = color,
            cornerRadius = CornerRadius(side * 0.24f),
            style = Stroke(stroke),
        )

        val play = Path().apply {
            moveTo(side * 0.38f, side * 0.30f)
            lineTo(side * 0.72f, side * 0.50f)
            lineTo(side * 0.38f, side * 0.70f)
            close()
        }

        drawPath(play, color)
    }
}

/** سهم نزول فوق خط: أيقونة تحميل مرسومة بدون مكتبات. */
@Composable
fun DownloadGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.13f

        drawLine(
            color = color,
            start = Offset(w * 0.5f, h * 0.08f),
            end = Offset(w * 0.5f, h * 0.62f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )

        val arrow = Path().apply {
            moveTo(w * 0.24f, h * 0.42f)
            lineTo(w * 0.5f, h * 0.70f)
            lineTo(w * 0.76f, h * 0.42f)
        }
        drawPath(
            arrow,
            color = color,
            style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        drawLine(
            color = color,
            start = Offset(w * 0.14f, h * 0.92f),
            end = Offset(w * 0.86f, h * 0.92f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/**
 * الرسم العلوي للريل المسحوب: LazyVerticalGrid يلفّ كل صف داخل Row، وzIndex
 * لا يعمل إلا بين أشقّاء النقطة نفسها، فتبقى الخانة تحت الصفوف التالية مهما
 * رفعنا قيمته. هنا نعرض نسخة مطابقة فوق الشبكة كلها، والخانة الأصلية تبقى
 * شفافة وتستقبل الإصبع فوراً بلا قطع للسحب.
 */
@Composable
private fun DragPreview(
    drag: ReelDrag?,
    grid: LazyGridState,
    shown: List<SavedItem>,
    clock: StateFlow<Long>,
    images: AvatarLoader,
    downloads: Map<String, DownloadUi>,
) {
    val current = drag ?: return
    val target = shown.firstOrNull { it.id == current.id } ?: return
    // موقع الخانة في الشبكة يتبع تغيّر الترتيب، والإزاحة تحفظها تحت الإصبع.
    val info = grid.layoutInfo.visibleItemsInfo
        .firstOrNull { item -> item.key == current.id } ?: return
    val width = with(LocalDensity.current) { info.size.width.toDp() }

    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    info.offset.x + current.offset.x.roundToInt(),
                    info.offset.y + current.offset.y.roundToInt(),
                )
            }
            .width(width),
    ) {
        ReelCell(
            item = target,
            clock = clock,
            dimAlpha = 1f,
            focused = false,
            images = images,
            download = downloads[target.id],
            exit = null,
            dragging = true,
            interactive = false,
            onDragStart = {},
            onDrag = {},
            onDragEnd = {},
            onDragCancel = {},
            onClick = {},
            onOpenSettings = {},
            onRefresh = {},
            onOpenExternal = {},
        )
    }
}

/** حالة السحب: ترتيب الشبكة تحت الإصبع وإزاحة الريل عن خانته الأصلية. */
private data class ReelDrag(
    val id: String,
    val order: List<SavedItem>,
    val offset: Offset,
    val cell: IntSize,
    // هل تحرّكت الخانة فعلاً؟ الضغطة المطوّلة بلا حركة تفتح القائمة.
    val dragged: Boolean = false,
)

/** موضع خانة [index] داخل الشبكة (إزاحتها عن الخانة الأولى). */
private fun slotOf(index: Int, stepX: Float, stepY: Float): Offset =
    Offset((index % GRID_COLUMNS) * stepX, (index / GRID_COLUMNS) * stepY)

/**
 * ينقل الريل إلى الخانة التي صار الإصبع فوقها، ثم يعادل الإزاحة بمقدار فرق
 * الخانتين حتى يبقى الريل تحت الإصبع بالضبط بعد تغيير مكانه.
 */
private fun ReelDrag.moved(delta: Offset, gap: Float, range: IntRange): ReelDrag {
    val shifted = offset + delta
    if (range.isEmpty() || cell.width <= 0 || cell.height <= 0) return copy(offset = shifted)

    val stepX = cell.width + gap
    val stepY = cell.height + gap
    val current = order.indexOfFirst { it.id == id }
    if (current < 0) return copy(offset = shifted)

    val centre = slotOf(current, stepX, stepY) +
        shifted +
        Offset(cell.width / 2f, cell.height / 2f)
    val column = floor(centre.x / stepX).toInt().coerceIn(0, GRID_COLUMNS - 1)
    val row = floor(centre.y / stepY).toInt().coerceAtLeast(0)
    val target = (row * GRID_COLUMNS + column).coerceIn(range.first, range.last)
    if (target == current) return copy(offset = shifted)

    val shift = slotOf(target, stepX, stepY) - slotOf(current, stepX, stepY)
    val next = order.toMutableList()
    next.add(target, next.removeAt(current))
    return copy(order = next, offset = shifted - shift)
}

/** الخانات القابلة للسحب: مجدولة وليست في طريق النشر، وهي متجاورة في الترتيب. */
private fun List<SavedItem>.reorderableRange(): IntRange {
    val indices = indices.filter { this[it].canReorder() }
    return if (indices.size < 2) IntRange.EMPTY else indices.first()..indices.last()
}

private fun reelLabel(item: SavedItem): String {
    val code = item.url
        ?.trimEnd('/')
        ?.substringAfterLast('/')
        ?.takeIf { it.isNotBlank() }

    return code ?: item.title?.takeIf { it.isNotBlank() } ?: item.platform
}

private fun openReel(context: Context, item: SavedItem) {
    val url = item.url
    if (url == null) {
        toast(context, context.getString(R.string.saved_no_content))
        return
    }
    if (!openExternal(context, url)) {
        toast(context, context.getString(R.string.saved_no_app))
    }
}
