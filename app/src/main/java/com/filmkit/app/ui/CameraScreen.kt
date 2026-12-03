package com.filmkit.app.ui

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import com.filmkit.app.EngineBridge
import com.filmkit.app.camera.BuiltinOverrides
import com.filmkit.app.camera.BuiltinPresets
import com.filmkit.app.camera.CAMERA_STANDARD_PRESET_ID
import com.filmkit.app.camera.CameraController
import com.filmkit.app.camera.EditorPreset
import com.filmkit.app.camera.EngineScope
import com.filmkit.app.camera.DigitalCameraAssets
import com.filmkit.app.camera.DigitalCameraSettings
import com.filmkit.app.camera.SpektrafilmAssets
import com.filmkit.app.camera.SpektrafilmSettings
import com.filmkit.app.camera.SPEKTRAFILM_VULKAN_PREF
import com.filmkit.app.camera.PresetLutAction
import com.filmkit.app.camera.PresetStore
import com.filmkit.app.camera.RenderClient
import com.filmkit.app.camera.StillRenderClient
import com.filmkit.app.camera.cameraPresetParams
import com.filmkit.app.camera.effectivePresetEvOffset
import com.filmkit.app.camera.PresetOrder
import com.filmkit.app.camera.isPresetLibraryChange
import com.filmkit.app.camera.presetDeletable
import com.filmkit.app.camera.presetEvOffset
import com.filmkit.app.camera.presetFilmicEvOf
import com.filmkit.app.camera.presetLutAction
import com.filmkit.app.camera.presetSlotsText
import com.filmkit.app.camera.resolveCameraPreset
import com.filmkit.app.kv
import com.filmkit.app.lut.LutIO
import com.filmkit.app.lut.LutLibrary
import com.filmkit.app.lut.LutPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.roundToInt
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * M 档专业拍摄界面（方向 C 定稿，v0.5.1）。
 * 顶部快捷设置区：闪光灯 / 实时直方图 / 快门声 / 菜单（构图线与水平仪移入菜单悬浮面板）。
 * 参数模型：EV / AE(Tv+ISO) / WB 独立 A/手动，拖刻度进手动、点 A 线性回自动。
 * 交互反馈：快门触感+黑闪+按钮脉冲、全局按压缩放、捏合变焦、音量键拍照。
 * 规范见 docs/开发计划.md「UI 设计规范」。
 */
@Composable
fun CameraScreen(
    onOpenSettings: () -> Unit = {},
    /**
     * 胶卷位点击 → 相册页（相册里点缩略图才进编辑器）。
     * **恒可点**：没拍过照时也要能进相册看设备里的照片（用户报的第 6 点）。
     */
    onOpenGallery: () -> Unit = {},
    /**
     * 胶卷位点击（已有成片时）→ 直接打开**这张的大图**（v0.12.34，用户要求）。
     * 没有成片时才退回相册页 —— 见胶卷位的点击分支。
     */
    onOpenLastPhoto: (String) -> Unit = {},
    /** 点「处理中」占位：进查看页显示处理中，完成后原地变图 */
    onOpenPendingPhoto: () -> Unit = {},
    onRegisterVolume: ((() -> Unit)?) -> Unit = {},
    isVisible: () -> Boolean = { true },
) {
    val context = LocalContext.current
    val androidView = LocalView.current
    var hasPerm by rememberSaveable {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> hasPerm = granted }

    LaunchedEffect(Unit) {
        if (!hasPerm) permLauncher.launch(Manifest.permission.CAMERA)
    }

    if (!hasPerm) {
        Column(
            Modifier
                .fillMaxSize()
                .background(FilmTheme.Body)
                .statusBarsPadding()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("胶片预览需要相机权限", color = FilmTheme.Cream)
            Spacer(Modifier.height(12.dp))
            Button(onClick = { permLauncher.launch(Manifest.permission.CAMERA) }) {
                Text("授权")
            }
        }
        return
    }

    val prefs = remember { context.getSharedPreferences("filmkit", 0) }
    // applicationContext（v0.10.85）：CameraController 持有后台保存队列（单线程
    // executor，故意不 shutdown —— 相机页退出后在飞的照片仍要落盘），用 Activity
    // context 会让每次 Activity 重建泄漏一个 Activity。
    val controller = remember { CameraController(context.applicationContext, RenderClient()) }
    var surface by remember { mutableStateOf<Surface?>(null) }
    var resumed by remember { mutableStateOf(true) }
    var lensChips by remember { mutableStateOf(emptyList<Int>()) } // 启用镜头等效焦段（变焦刻度）
    // ── P-2a：预设（拍照 / 查看页「胶片」/ 编辑器「预设」**同一套数据**：PresetStore）──
    // 列表与选中项都用 remember（**非 saveable**）+ prefs 回落，与 photoUri 同款（ADR §5.2 G-1）：
    // prefs 本身就是持久层，Activity/进程重建后重读一次即可拿回同一个选中项，再叠一层 saveable
    // 是多余的（EditorPreset 也不是 Parcelable）。冷启动恢复见下方 LaunchedEffect。
    // ★ P-2c：数据源 = `BuiltinPresets.forCamera`（标准 + 用户预设 + 内置，全部走覆盖层）
    // —— 直接用 `PresetStore.load` 会让内置包在界面上消失（本卡修掉的原始缺陷）；
    // 用 `all` 则「标准」不在覆盖层里 ⇒ 用户对它的修改杀进程就还原（2026-11-13）。
    var presets by remember { mutableStateOf(BuiltinPresets.forCamera(context, prefs)) }
    var selectedPreset by remember {
        mutableStateOf(resolveCameraPreset(prefs.getString("camera_preset_id", null), presets))
    }
    var focalBase by remember { mutableFloatStateOf(24f) } // 当前镜头等效焦距

    /**
     * ★ PS-3：预设详情面板里**尚未保存**的逐项微调（用户 2026-10-11："可直接在拍照界面
     * 查看、修改预设"）。
     *
     * 三条纪律（数据结构与判据见 `CameraPresetPanel.kt` 的 `CameraParamOverrides`）：
     *  ① 带 `presetId` ⇒ **切预设自动失效**（`applyCameraPreset` 里还会显式清一次，双保险）；
     *  ② **拖动中不写这个 state**：每帧写它会把整个 `CameraScreen`（近 3000 行）拖进重组
     *     （v0.10.96 的 LUT 强度滑杆踩过同型坑）⇒ 拖动只调 `previewCameraParams` 直通引擎，
     *     松手（onDragEnd）才由面板提交到这里，一次拖动只重组一次；
     *  ③ **不落盘**：只有「保存到预设 / 另存为新预设 / 新建预设」三条写路径会把它写进
     *     `PresetStore`（用户诉求是"改完能存回预设"，不是"改完自动存"）。
     */
    var paramOverrides by remember { mutableStateOf<CameraParamOverrides?>(null) }

    /**
     * ★ PS-3：**内置预设的用户覆盖表**（id → 被改过的那条内置）。
     *
     * 与 [paramOverrides] 的区别：那是"**还没保存**的临时改动"，这是"**已经保存**进 prefs 的
     * 内置改动"（`BuiltinOverrides`）。UI 用它做两件事：列表行标「已改」、「恢复默认」是否可点。
     * 每次写路径后刷新（[persistPreset] / [restoreBuiltinPreset]）。
     */
    var builtinOverrides by remember { mutableStateOf(BuiltinOverrides.load(prefs)) }

    var selectedControl by rememberSaveable { mutableStateOf<String?>(null) } // AF/EXP/EV/WB
    var quickOpen by rememberSaveable { mutableStateOf(false) } // 一级悬浮窗（画幅+更多设置）
    var lutOpen by rememberSaveable { mutableStateOf(false) } // LUT 二级菜单
    // ★ PS-6b：完整参数编辑页（全屏覆盖层）。入口 = 预设面板的「完整参数 >」（PS-6a 的
    // `onOpenFullEdit` 回调：实参在下方 `CameraPresetTab(...)` 调用点、页面挂在本文件末尾）。
    var fullEditOpen by remember { mutableStateOf(false) }
    // ★ PS-8：**系统返回键分层**（用户 2026-10-12："**一级页面系统返回按钮关闭预设页面，不要直接
    // 退出 app**"）。本页的覆盖层全是**自绘**（没有 Dialog 窗口替我们消费 back）⇒ 不拦就退出 app。
    // 优先级 = 从上层到下层的视觉层次（照 `PhotoViewScreen.kt` 的"面板打开时返回键先关面板"）：
    //   完整参数页（最上）→ 快捷菜单 → LUT / 预设面板（最下）；都没开 ⇒ 不拦（正常退出）。
    // AlertDialog（分类 / 删除 / ⋯ 菜单）由 Dialog 自己的窗口消费 back，不在此列（不打架）。
    // 预设**编辑面板**是面板的子态 ⇒ 由 `CameraPresetTab` 内更晚注册的 BackHandler 先接住。
    BackHandler(enabled = fullEditOpen || quickOpen || lutOpen) {
        when (cameraBackTarget(fullEditOpen, quickOpen, lutOpen)) {
            CameraBackTarget.FULL_EDIT -> fullEditOpen = false
            CameraBackTarget.QUICK_MENU -> quickOpen = false
            CameraBackTarget.LUT_SHEET -> lutOpen = false
            null -> Unit
        }
    }
    var flashMode by rememberSaveable { mutableIntStateOf(0) }
    var histOn by rememberSaveable { mutableStateOf(prefs.getBoolean("histogram", false)) }
    // 实时直方图（M3）：开关开时 ~7fps 从渲染线程取显示域亮度分布（引擎端 256×96
    // 下采样 + 24KB 读回；主线程不阻塞，取值在 IO 线程，采样口径与成片 OETF 一致）
    var hist by remember { mutableStateOf<IntArray?>(null) }
    LaunchedEffect(histOn) {
        if (!histOn) {
            hist = null
            return@LaunchedEffect
        }
        var hlTick = 0
        while (true) {
            val a = withContext(Dispatchers.IO) { controller.pollHistogram() }
            if (a != null) hist = a
            // 高光优先：每 3 拍（~450ms）把 native 算出的最亮簇中心喂给 AE（PC 同款外环）
            if (++hlTick >= 3) {
                hlTick = 0
                controller.pollHighlightPoint()?.let {
                    withContext(Dispatchers.Main) { controller.setHighlightMeterPoint(it[0], it[1]) }
                }
            }
            delay(150)
        }
    }
    var gridOn by rememberSaveable { mutableStateOf(prefs.getBoolean("grid", false)) }
    var aiCompositionOn by rememberSaveable { mutableStateOf(prefs.getBoolean("ai_composition", false)) }
    var levelOn by rememberSaveable { mutableStateOf(prefs.getBoolean("level", false)) }
    // 过曝提示（斑马纹）：拍摄相关开关，按约定放快捷设置（不进设置页）
    var zebraOn by rememberSaveable { mutableStateOf(prefs.getBoolean("zebra", true)) }
    // 测光模式（0=系统 1=点测 2=高光优先）+ AE 锁定（锁定只在本会话有效）
    var meteringMode by rememberSaveable { mutableIntStateOf(prefs.getInt("metering_mode", 0)) }
    var aeLocked by remember { mutableStateOf(false) }
    var downAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { controller.setMeteringMode(meteringMode) }
    // 水平仪显示角（重力方向相对屏幕下方，-180..180 连续，低通平滑后）
    var levelRoll by remember { mutableFloatStateOf(0f) }
    var levelAligned by remember { mutableStateOf(false) } // 模 90° 任一轴水平即对齐（横竖屏均可）
    var soundOn by rememberSaveable { mutableStateOf(prefs.getBoolean("shutter_sound", true)) }

    // M 档（RAW 采集）：开 = 静拍走 RAW_SENSOR 引擎胶片链；与 DNG 底片开关解耦（§0-D6 更新）
    var rawOn by rememberSaveable { mutableStateOf(prefs.getBoolean("raw_mode", false)) }
    // 画幅持久化（prefs capture_aspect）：进出设置页会销毁重建 CameraScreen，
    // 纯内存状态会丢回 4:3（v0.5.21 真机实测）
    var aspect by rememberSaveable {
        mutableStateOf(prefs.getString("capture_aspect", null) ?: "4:3")
    }
    // A/手动状态持久化（重启不丢手动档），初始值读 prefs
    var evAuto by rememberSaveable { mutableStateOf(prefs.getBoolean("ev_auto", true)) }
    var aeAuto by rememberSaveable { mutableStateOf(prefs.getBoolean("ae_auto", true)) }
    var wbAuto by rememberSaveable { mutableStateOf(prefs.getBoolean("wb_auto", true)) }
    var iso by rememberSaveable { mutableIntStateOf(prefs.getInt("iso", 100)) }
    var shutterV by rememberSaveable { mutableFloatStateOf(prefs.getFloat("shutter_v", 0.75f)) }
    var ev by rememberSaveable { mutableStateOf(prefs.getFloat("ev", 0f)) }
    var wbK by rememberSaveable { mutableIntStateOf(prefs.getInt("wb_k", 5000)) }
    var mfOn by rememberSaveable { mutableStateOf(false) } // 手动对焦（会话内）
    var mfDiopter by rememberSaveable { mutableFloatStateOf(0f) }
    var focusMark by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var compositionSubject by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var compositionSubjectView by remember { mutableStateOf<String?>(null) }
    var compositionCancelGeneration by remember { mutableLongStateOf(0L) }
    var focusLocked by remember { mutableStateOf(false) }
    var showLockHint by remember { mutableStateOf(false) }
    var liveIso by remember { mutableIntStateOf(0) }
    var liveNs by remember { mutableLongStateOf(0L) }
    var liveK by remember { mutableIntStateOf(0) }
    var liveFocus by remember { mutableFloatStateOf(0f) }
    var boxW by remember { mutableIntStateOf(1) }
    var boxH by remember { mutableIntStateOf(1) }
    var captureTick by remember { mutableIntStateOf(0) } // 每次快门 +1，驱动黑闪与脉冲
    var zoomEquiv by remember { mutableFloatStateOf(24f) } // 捏合变焦目标（35mm 等效焦段）
    // 焦段条显示内容：focal = 焦段号（15/24/70），mult = 倍率（×0.6/×1.0/×2.9）。
    // 在悬浮菜单里切换；两种信息**不并存**（v0.6.8）
    var focalStrip by rememberSaveable { mutableStateOf(prefs.getString("focal_strip", "focal") ?: "focal") }
    var wheelActive by remember { mutableStateOf(false) } // 长按轮盘变焦进行中
    var zoomGestureActive by remember { mutableStateOf(false) }
    val wheelOn = remember { prefs.getBoolean("wheel_zoom", true) }
    val wheelMinE = (lensChips.minOrNull() ?: 15).toFloat()
    val wheelMaxE = (lensChips.maxOrNull() ?: 70).toFloat() * controller.maxZoom
    fun wheelFracOf(e: Float): Float =
        ((ln(e.coerceAtLeast(1f)) - ln(wheelMinE)) / (ln(wheelMaxE) - ln(wheelMinE))).coerceIn(0f, 1f)
    // 半圆轮盘滚动量程：对数全程对应 1.4 屏宽的横向拖动
    val wheelSpanPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.toPx() * 1.4f }
    var wheelFrac by remember { mutableFloatStateOf(0.5f) } // 轮盘对数位置 0..1
    var lastZoomSent by remember { mutableFloatStateOf(0f) }
    // 拖动与 fling 都只写 wheelFrac（手势 scope 是 restricted suspension，不能调外部 suspend）；
    // 变焦请求经 snapshotFlow 按帧节拍派生（触摸 120Hz → setZoomEquiv 每帧至多一次，
    // 微幅量化防 rebuildRepeating 刷屏）
    LaunchedEffect(wheelMinE, wheelMaxE) {
        snapshotFlow { wheelFrac }.collect { f ->
            if (!wheelActive) return@collect
            val ze = exp(ln(wheelMinE) + f * (ln(wheelMaxE) - ln(wheelMinE)))
            if (Math.abs(ze - lastZoomSent) > ze * 0.002f) {
                lastZoomSent = ze
                zoomEquiv = ze
                controller.setZoomEquiv(ze)
                focalBase = controller.currentLensEquiv()
            }
        }
    }
    // 最近成片（E1-5 / ADR 缺口 G-1）：**初值从 prefs 读回**。controller.lastPhotoUri 虽然
    // 也有 prefs 回落值，但要等下面 400ms 轮询才刷上来 —— 冷启动首帧胶卷位仍是灰的、编辑器
    // 入口点不开。用 remember（非 rememberSaveable）：prefs 本身就是持久层，Activity/进程重建
    // 后重读一次即可拿回同一个值，再叠一层 saveable 是多余的。
    // prefs 里的 URI 可能已失效（照片被删/迁移）：不在这里做存在性校验 —— 校验要么阻塞 UI
    // 线程，要么得回写 prefs 与 controller 的持久化状态打架（本卡不动 controller）。失效时
    // 缩略图加载失败 → 显示占位符，点进编辑器有"图片已失效"失败态，不会崩也不白屏。
    var photoUri by remember {
        mutableStateOf(prefs.getString("last_photo_uri", null)?.let { android.net.Uri.parse(it) })
    }
    val currentCapture = paramOverrides.forPreset(selectedPreset)?.capture ?: selectedPreset.capture
    var spectralDefaults by remember { mutableStateOf(SpektrafilmSettings.read(prefs)) }
    var savedLutStrength by remember { mutableStateOf(prefs.getFloat("lut_strength", 1f)) }
    var digitalDefaults by remember { mutableStateOf(DigitalCameraSettings.read(prefs)) }
    val currentDigital = currentCapture.digital ?: digitalDefaults
    val digitalTitle = remember(currentDigital.id) {
        runCatching { DigitalCameraAssets.catalog(context).firstOrNull { it.id == currentDigital.id }?.name }
            .getOrNull() ?: currentDigital.id
    }
    val currentSpectral = currentCapture.spectral ?: spectralDefaults
    val spektrafilmTitle = remember(currentSpectral.film, currentSpectral.paper) {
        SpektrafilmAssets.catalog(context).firstOrNull {
            it.film == currentSpectral.film && (it.positive || it.paper == currentSpectral.paper)
        }?.title.orEmpty()
    }
    // ★ 2026-11-13：**相册删除要立刻反映到胶卷位**。
    // 相册/大图自 0.13.44 起是覆盖层、相机页常驻不销毁 ⇒ 删掉最后一张时 `dropLastPhotoUri`
    // 虽然清了 prefs，本地 state 仍指着那张已删除的 URI：缩略图退化成占位，点开走
    // `onOpenLastPhoto(失效 uri)` → 大图提示"图片不存在"（旧版靠相机页重建重读 prefs 才没这问题）。
    // 监听 prefs 是唯一跨页通道（相册与相机拿的是同一个 "filmkit" 文件）；置 null 后下面
    // `LaunchedEffect(photoUri)` 的既有回落逻辑会把相册最新一张顶上来（v0.12.36 的行为）。
    DisposableEffect(prefs) {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (isPresetLibraryChange(key)) {
                presets = BuiltinPresets.forCamera(context, prefs)
                builtinOverrides = BuiltinOverrides.load(prefs)
            }
            if (key?.startsWith("spektra_") == true && key != SPEKTRAFILM_VULKAN_PREF) {
                spectralDefaults = SpektrafilmSettings.read(prefs)
                controller.onRawPreviewRecipeChanged()
            } else if (key?.startsWith("digital_") == true) {
                digitalDefaults = DigitalCameraSettings.read(prefs)
                controller.onRawPreviewRecipeChanged()
            } else if (key == "engine_override") {
                controller.onRawPreviewRecipeChanged()
            } else if (key == "lut_strength") {
                savedLutStrength = p.getFloat("lut_strength", 1f)
            }
            if (key == "last_photo_uri") {
                val next = p.getString("last_photo_uri", null)?.let { android.net.Uri.parse(it) }
                if (next != photoUri) photoUri = next
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(l)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(l) }
    }
    var thumb by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    // 胶卷位**真正显示**的那张（v0.12.36）：有最近成片就用它；没有（没拍过 / 刚被删）
    // 就回落到相册里最新的一张 —— 用户要求"不要显示空占位"。
    var thumbUri by remember { mutableStateOf<android.net.Uri?>(null) }
    // v0.12.73：快门按下后立刻给左下角一个"处理中"占位（PC 同款），
    // 占位期间点开只显示提示，成片落盘后才允许看/编辑。
    var shotPending by remember { mutableStateOf(false) }
    var pendingBaseUri by remember { mutableStateOf<android.net.Uri?>(null) }

    // 0.13.34：截屏动画素材 —— 按下快门时**抓当前预览帧**，飞入相册的就是
    // "从取景器取出来的这一张"，而不是上一张成片。PixelCopy 异步（~10~30ms），
    // 由 120ms 白闪盖住；抓失败/超时才回落到上一张成片。
    var flyBitmap by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    val previewSv = remember { java.util.concurrent.atomic.AtomicReference<android.view.SurfaceView?>(null) }

    fun grabPreviewFrame() {
        val sv = previewSv.get()
        if (sv == null || sv.width <= 0 || sv.height <= 0) return
        try {
            val bmp = Bitmap.createBitmap(sv.width, sv.height, Bitmap.Config.ARGB_8888)
            android.view.PixelCopy.request(
                sv, bmp,
                { result ->
                    // 0.13.35：PixelCopy 对 GL SurfaceView 可能抓到全透明/全黑，
                    // 采样中心像素确认真有内容才用作素材（否则回落上一张成片）。
                    val px = if (result == android.view.PixelCopy.SUCCESS) {
                        runCatching { bmp.getPixel(bmp.width / 2, bmp.height / 2) }.getOrDefault(0)
                    } else 0
                    val a = android.graphics.Color.alpha(px)
                    EngineBridge.nativeAppendLog(
                        EngineBridge.LEVEL_INFO, "app", "camera.fly_capture",
                        com.filmkit.app.kv("result" to result, "alpha" to a),
                    )
                    if (result == android.view.PixelCopy.SUCCESS && a > 0) {
                        flyBitmap = bmp.asImageBitmap()
                    }
                },
                android.os.Handler(android.os.Looper.getMainLooper()),
            )
        } catch (_: Throwable) {
            // 抓帧失败：飞入回落到上一张成片（thumb）
        }
    }

    fun showCaptureFeedback() {
        androidView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        captureTick++
        pendingBaseUri = photoUri
        shotPending = true
        flyBitmap = null
        grabPreviewFrame()
    }

    fun doCapture() {
        compositionCancelGeneration++
        showCaptureFeedback()
        controller.capture()
    }

    // ── M4：内置 3D LUT（display 域，引擎接在输出 OETF 之后）──
    // 选中项持久化；解析在 IO 线程（35937 行 ≈ 数十毫秒），纹理随会话重建由 controller 重传。
    var lutId by rememberSaveable { mutableStateOf(prefs.getString("lut_id", null)) }
    var lutPending by remember { mutableStateOf<LutLibrary.Entry?>(null) }
    // LUT 强度（§6 节点 opacity）：**不设 Compose state**（v0.10.96）——强度行抽成
    // 独立 Composable 后拖动只重组它自己；此前强度是 LutSheet 参数，每帧拖动让整个
    // 面板（顶行 + 分类行 + 卡片行）跟着重组，手势丢帧 → 滑杆读数断档（99→103）。
    // 事实源 = prefs，CameraController 每帧回写 FilmParams[34]。
    var lutTab by rememberSaveable { mutableIntStateOf(0) } // 选择页分类：0 = LUT，1 = 预设
    // M4-3 分类：默认品牌来自资产头部，用户可改归属 / 重命名 / 新建分类（存 prefs，不动资产）
    var lutCats by remember { mutableStateOf(LutLibrary.allCategories(context, prefs)) }
    var lutCatOf by remember {
        mutableStateOf(LutLibrary.entries(context).associate { it.id to LutLibrary.categoryOf(prefs, it) })
    }
    var lutCustomCats by remember { mutableStateOf(LutLibrary.customCategories(prefs)) }
    var lutFilter by rememberSaveable { mutableStateOf<String?>(null) } // null = 全部
    // 导入成功后待归类的 LUT（v0.10.96）：弹归类弹窗让用户选/建分类，而不是默认「导入」
    var lutCategorize by remember { mutableStateOf<LutLibrary.Entry?>(null) }
    // 卡片预览图：启动时后台用固定测试图 × 各 LUT 生成一次并缓存（见 LutPreview），
    // 之后开面板只读缓存 —— 一次性生成而非实时渲染，省电
    var lutPreviews by remember { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    // LUT 库版本（v0.10.94）：导入/删除后 ++，随 entries 生成的预览随之重建
    var lutLibVersion by remember { mutableIntStateOf(0) }
    fun refreshLutLib() {
        lutCats = LutLibrary.allCategories(context, prefs)
        lutCatOf = LutLibrary.entries(context).associate { it.id to LutLibrary.categoryOf(prefs, it) }
        lutCustomCats = LutLibrary.customCategories(prefs)
    }
    LaunchedEffect(lutLibVersion) {
        lutPreviews = withContext(Dispatchers.IO) {
            LutLibrary.entries(context).mapNotNull { e ->
                LutLibrary.load(context, e)?.let { lut ->
                    LutPreview.load(context, e.id, lut)?.let { bmp -> e.id to bmp }
                }
            }.toMap()
        }
    }

    // ── 用户 LUT 导入 / 导出（M4 §6.2，SAF）────────────────────────────────
    val scope = rememberCoroutineScope()
    // .cube/.3dl 无注册 MIME，Hald 是 PNG —— 入口放 */*，格式由内容嗅探白名单把关
    val lutImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching { LutLibrary.import(context, uri) }
                }
                res.onSuccess { e ->
                    lutLibVersion++
                    refreshLutLib()
                    lutFilter = null  // 新 LUT 落在「导入」分类，清筛选保证可见
                    lutPending = e    // 导入即选中（走既有加载链）
                    lutCategorize = e // 弹归类弹窗：选/建分类，而不是默默落「导入」
                }.onFailure { t ->
                    android.widget.Toast.makeText(
                        context, "导入失败：${t.message?.filter { it.code >= 32 }?.take(60)}", android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }
    // 导出：lutExportPend 记住「哪个 LUT + 是否 Hald」，CreateDocument 回调里落盘
    var lutExportPend by remember { mutableStateOf<Pair<LutLibrary.Entry, Boolean>?>(null) }
    val lutExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val pend = lutExportPend
        lutExportPend = null
        if (uri != null && pend != null) {
            val (e, hald) = pend
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val lut = LutLibrary.load(context, e)
                            ?: throw IllegalStateException("LUT 解析失败")
                        context.contentResolver.openOutputStream(uri)!!.use { out ->
                            if (hald) LutIO.writeHaldPng(lut, out) else LutIO.writeCube(lut, out)
                        }
                    }
                }
                res.onSuccess {
                    EngineBridge.nativeAppendLog(
                        EngineBridge.LEVEL_INFO, "engine", "lut.export",
                        kv("id" to e.id, "kind" to if (hald) "hald" else "cube"),
                    )
                }.onFailure { t ->
                    android.widget.Toast.makeText(
                        context, "导出失败：${t.message?.filter { it.code >= 32 }?.take(60)}", android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }
    fun exportLut(e: LutLibrary.Entry, hald: Boolean) {
        lutExportPend = e to hald
        lutExportLauncher.launch("${e.label}.${if (hald) "png" else "cube"}")
    }
    LaunchedEffect(Unit) {
        // 启动恢复：按 prefs 的选择重新加载（切镜头/重进相机后引擎纹理已被释放）
        lutId?.let { id -> LutLibrary.byId(context, id)?.let { lutPending = it } }
    }
    LaunchedEffect(lutPending) {
        val e = lutPending ?: return@LaunchedEffect
        val lut = withContext(Dispatchers.IO) { LutLibrary.load(context, e) }
        if (lut == null) {
            lutId = null
            prefs.edit().remove("lut_id").apply()
        } else {
            lutId = e.id
            prefs.edit().putString("lut_id", e.id).apply()
        }
        controller.setLut(lut)
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "settings.lut",
            kv("id" to e.id, "title" to (lut?.title ?: "none"), "ok" to (lut != null)),
        )
        lutPending = null
    }

    /**
     * 回到「无 LUT」（P-2c 抽出的**唯一**实现）：引擎旁路 + prefs 摘选择 + 清掉在飞的加载。
     *
     * 三个触发源在语义上完全同型（用户点「无」/ 删掉当前选中的 LUT / 套用预设时清空），
     * 所以只留这一处实现 —— 三份复制粘贴的下场是其中一份忘了摘 prefs，表现是"重启后 LUT 又回来了"。
     *
     * ⚠ `lutPending = null` 不是可有可无：在飞的 `LaunchedEffect(lutPending)` 会在 IO 解析完成后
     * 重新 `setLut` + 写回 `lut_id` ⇒ 不清它，"清空"会被几百毫秒后回来的旧请求撤销。
     */
    fun clearCameraLut() {
        lutPending = null
        lutId = null
        controller.setLut(null)
        prefs.edit().remove("lut_id").apply()
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "settings.lut",
            kv("id" to "none", "title" to "none", "ok" to true),
        )
    }

    /**
     * 套用预设（P-2a 的核心）：**参数 + LUT + 选中态**三件事，全部复用既有机制。
     *
     * 顺序有讲究：
     *  ① LUT 判定放在最前 —— [PresetLutAction.APPLY] 时**先写 `prefs("lut_strength")` 再
     *     `setFilmParams`**：后者内部的 `applyLutStrengthPref()` 会从 prefs 重读并写 `[34]`
     *     （既有设计）⇒ 顺序反了会被旧值覆盖；[PresetLutAction.clearsCurrentLut] 的动作
     *     同样先清 LUT，再下发参数；
     *  ② LUT 本体走既有 `lutPending` 链路（IO 解析 → `setLut` → 写 `lut_id`），不另开一条。
     *
     * ★ **P-2c 裁决 ①**：选「标准」= 无风格 ⇒ **连 LUT 一起清**。只把参数打回基线会留下
     * "假标准"（画面仍带上一个预设的色彩，UI 上却写着"标准"）。
     * ★ **P-2c 裁决 ②**：预设引用的 LUT 已不在库 ⇒ **清空 + 明确提示**（与编辑器侧
     * `applyPreset` 统一）。⚠ 预设**不含** LUT（`lutId == null`）仍是不动当前 LUT
     *（[PresetLutAction.KEEP]，有意的"缺失 = 保留"语义）—— 别把两者一起改掉。
     *
     * 参数域用 [cameraPresetParams]（标准基线 + 稀疏覆盖）—— 与编辑器侧"以当前参数为底"不同，
     * 理由见该函数的 KDoc。`[28]/[30]/[34]/[35]` 仍由 `setFilmParams` 内部的 prefs 覆盖层
     * 重写：用户在拍照界面调的斑马纹 / 影调开关**不会被预设顶掉**（既有设计）。
     *
     * ★ **U-7：`[0]` 不再被这层丢弃，而是转成"相对偏移"**（方案 B，`preset-DESIGN.md` §9.4）：
     * 预设自带的曝光经 [presetEvOffset] 提出后作为第二个实参传给 `setFilmParams`，最终
     * `[0] = base_ev + 用户 EV + 该偏移` —— 预设的曝光**拍前可见**，用户正在调的曝光补偿
     * **不被冲掉**（他调的是自己的基准）。不含 `[0]` 的预设 / 「标准」⇒ 偏移 0，不残留上一条。
     */
    fun applyCameraPreset(p: EditorPreset) {
        val lutEntry = p.lutId?.let { LutLibrary.byId(context, it) }
        val action = presetLutAction(p) { lutEntry != null }
        // U-7：这一条预设的曝光偏移（缺失 key ⇒ 0.0）—— 下发与日志共用同一个值。
        val evOffset = presetEvOffset(p.slots)
        if (action == PresetLutAction.APPLY) {
            prefs.edit().putFloat("lut_strength", p.lutStrength.toFloat()).apply()
        }
        // 裁决 ①②：清空类动作（MISSING / CLEAR）在参数下发前先把 LUT 摘干净。
        // 判据读枚举属性（[PresetLutAction.clearsCurrentLut]），不在 UI 里重写一遍 —— 单测
        // 断言该属性就等于断言这里的行为。
        if (action.clearsCurrentLut) clearCameraLut()
        controller.setFilmParams(cameraPresetParams(p), evOffset, presetFilmicEvOf(p.slots), p.capture)
        when (action) {
            PresetLutAction.APPLY -> lutEntry?.let { lutPending = it }
            // 裁决 ②：清空 + 明确提示。文案必须说清"当前 LUT 已被清掉"—— 只说"已不在库中"
            // 的话，用户看到画面变了却不知道 LUT 没了（编辑器侧同一口径）。
            PresetLutAction.MISSING -> android.widget.Toast.makeText(
                context,
                "预设「${p.name}」的 LUT 已不在库中 · 已清除当前 LUT",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
            // 裁决 ①：清 LUT 是「标准」这条语义本身，不加提示（用户主动选"无风格"）
            PresetLutAction.CLEAR -> Unit
            PresetLutAction.KEEP -> Unit
        }
        // ★ PS-3：**切预设 = 丢弃上一条的微调**（用户换了一条预设，上一条的临时调整不该跟过来
        // —— 否则画面与列表里选中的那条对不上，一旦保存还会把 A 的调整写进 B）。
        // 数据结构的 presetId 判据（CameraParamOverrides.forPreset）是结构性兜底，这里是显式
        // 清空：清完立刻由下面的 setFilmParams 把画面重设成新预设的配方。
        paramOverrides = null
        selectedPreset = p
        prefs.edit().apply {
            if (p.id == CAMERA_STANDARD_PRESET_ID) remove("camera_preset_id")
            else putString("camera_preset_id", p.id)
        }.apply()
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "camera.preset.apply",
            kv(
                "id" to p.id, "name" to p.name, "slots" to p.slots.size,
                "slotsText" to presetSlotsText(p),
                "evOffset" to evOffset,   // U-7：真机证据 —— 预设曝光偏移（叠加在用户 EV 上）
                // 0.12.90：影调黑白点单独记 —— slotsText 只打前 8 个槽，验收时看不到
                // [37]/[38]；冷启动丢参数那次就是靠这两行日志才定位到的。
                "filmic" to "${p.slots[37]}/${p.slots[38]}",
                "lut" to (p.lutId ?: ""), "lutAction" to action.name,
            ),
        )
    }

    // ── ★ PS-2a：拍照界面的预设**管理**（用户 2026-10-11 方向纠正："预设的配置 / 新增 / 编辑 /
    //    删除**我指的是拍照界面的预设**。这个**不能让用户在相册里面改这些配置**。"）──────────
    //
    // 五条写路径的**共同纪律**（P-2c 踩过的坑 + U-7 的"拍摄态"纪律）：
    //  ① 列表刷新**一律** `mergePresets(PresetStore.xxx(...), BuiltinPresets.load(context))` ——
    //     只赋 `PresetStore` 的返回值会让**内置三条当场从列表里消失**；
    //  ② "当前相机参数" = `cameraPresetParams(selectedPreset)`（拍照界面没有风格参数滑杆 ⇒
    //     参数数组的唯一来源就是当前生效的预设，见该函数的 KDoc）。**用户的 EV 补偿不在其中**
    //     （它活在 `CameraController.exposureEv()` 里），而 `cameraPresetSlots` 还会把 `[0]`
    //     整槽剔除 ⇒ 新建 / 更新都不会把拍摄态写进预设（U-7，`preset-DESIGN.md` §9.4）；
    //  ③ 管理动作**只动 prefs 与列表**：当前画面、相机参数、选中态一位不动 —— 与编辑器侧
    //     `updatePreset` / `deletePreset` 的"改的是预设库，不是当前画面"同一条口径。

    /**
     * ★ PS-3：拖动中的**实时下发**（面板的滑杆每帧调它 —— "拖动即改，取景画面实时生效"）。
     *
     * **只直通引擎，不写任何 Compose state**：写 `paramOverrides` 会把整个 `CameraScreen`
     * 拖进重组（近 3000 行的函数体每帧跑一遍），而拖动只需要引擎收到新参数。松手时面板才把
     * 最终值提交进 `paramOverrides`（一次）。
     *
     * `[0]` 走第二个实参（[effectivePresetEvOffset]）：`setFilmParams` 会把 `p[0]` 整槽覆盖成
     * `base + 用户 EV + 偏移` ⇒ 只写数组的 `[0]` 会被静默丢掉（PS-3 的那个坑，见
     * `cameraPresetParams` 的 KDoc）。
     *
     * ★ PS-5：第三个实参 `removed` **必须传**（同上：数组已把移除的槽打回基线，偏移口径也得
     * 跟上）—— 否则「取消勾选曝光」/「全不选」之后画面曝光仍带着预设偏移 = 点了没反应。
     *
     * 传进来的改动经 [CameraParamOverrides.forPreset] 校验归属（防止别的预设的改动串进来）。
     */
    fun previewCameraParams(o: CameraParamOverrides?) {
        val mine = o.forPreset(selectedPreset)
        val values = mine?.values ?: emptyMap()
        val removed = mine?.removed ?: emptySet()
        controller.setFilmParams(
            cameraPresetParams(selectedPreset, values, removed),
            effectivePresetEvOffset(selectedPreset.slots, values, removed),
            presetFilmicEvOf(selectedPreset.slots, values, removed),
            mine?.capture ?: selectedPreset.capture,
        )
    }

    fun withSavedCapture(p: EditorPreset, overrides: CameraParamOverrides?): EditorPreset {
        val capture = overrides?.capture ?: p.capture
        val slot = cameraPresetParams(p)[ENGINE_SLOT].toInt()
        val effective = effectiveEngineSlotOf(prefs, slot)
        val spectral = if (slot == EngineScope.SPEKTRAFILM_SLOT || effective == EngineScope.SPEKTRAFILM_SLOT) {
            capture.spectralOf(prefs)
        } else capture.spectral
        val digital = if (slot == EngineScope.DIGITAL_SLOT || effective == EngineScope.DIGITAL_SLOT) {
            capture.digitalOf(prefs)
        } else capture.digital
        return p.copy(capture = capture.copy(spectral = spectral, digital = digital))
    }

    fun usesProfileControls(p: EditorPreset): Boolean {
        val slot = cameraPresetParams(p)[ENGINE_SLOT].toInt()
        return EngineScope.usesRawProfile(slot) ||
            EngineScope.usesRawProfile(effectiveEngineSlotOf(prefs, slot))
    }

    /**
     * ★ PS-3：**把一条预设写回库**（所有写路径的唯一出口）。
     *
     * 分流：**用户预设 → `PresetStore`**；**内置预设 → 覆盖层**（[BuiltinOverrides]，用户
     * 2026-10-11："内置预设为什么不让修改？我觉得没有必要，最多限制不能删除就行"）。
     *
     * 覆盖层而不是"把内置写进 PresetStore"的三条理由（详见 `BuiltinPresets.kt` 的 KDoc）：
     * ① 版本升级后未被改过的内置跟着更新；② 改过的保留用户版本；③「恢复默认」= 删覆盖。
     *
     * 保存后由预设库监听器刷新三个界面。
     */
    fun persistPreset(next: EditorPreset) {
        if (presetDeletable(next)) PresetStore.upsert(prefs, next) else BuiltinOverrides.save(prefs, next)
    }

    /**
     * 「+ 新建预设」：用**当前生效配方**（当前预设 + 详情面板里未保存的改动）存成一条新的用户预设。
     *
     * ★ **PS-3 口径**：配方走 [newCameraPresetFrom]（`preset.slots` − 移除 + overrides 稀疏化），
     * 而不是旧的 `cameraPresetSlots(cameraPresetParams(...))` —— 后者会丢掉 `[0]` 曝光偏移
     * （它从"已展开的相机数组"出发，分不清 `[0]` 来源）。新路径的 `[0]` 是**用户在详情面板里
     * 明确调出来的预设偏移**，语义清楚 ⇒ 能存上；用户自己的 EV 补偿 / 机型基准曝光仍进不了
     * 预设（它们活在 `CameraController` 里，本函数看不到）。
     *
     * 名称由面板预填默认名（`defaultPresetName`）⇒ 保存按钮一路可点，不必先想名字（PS-1 的教训）。
     */
    fun saveCameraPreset(name: String, group: String, overrides: CameraParamOverrides?) {
        val now = System.currentTimeMillis()
        val mine = overrides.forPreset(selectedPreset)
        val p = newCameraPresetFrom(
            base = selectedPreset,
            name = name,
            group = group,
            overrides = mine?.values ?: emptyMap(),
            removed = mine?.removed ?: emptySet(),
            lutId = lutId,
            lutStrength = prefs.getFloat("lut_strength", 1f).toDouble(),
            now = now,
            salt = Random.nextInt(),
        )
        val saved = withSavedCapture(p, mine)
        val capture = saved.capture
        persistPreset(saved.copy(
            lutId = if (usesProfileControls(saved)) null else saved.lutId,
            lutStrength = if (usesProfileControls(saved)) 1.0 else saved.lutStrength,
            capture = capture.copy(mfnr = capture.mfnrOf(prefs), hdr = capture.hdrOf(prefs)),
        ))
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "camera.preset.save",
            kv(
                "id" to p.id, "name" to p.name, "group" to p.group,
                "slots" to p.slots.size, "slotsText" to presetSlotsText(p),
                "lut" to (p.lutId ?: ""),
                // PS-3：含 `[0]` ⇒ 用户**明确**在详情面板里调过曝光偏移（可存，见 newCameraPresetFrom）；
                // 不含 ⇒ 该预设不改变曝光。两种都不含拍摄态（用户 EV / 基准曝光）。
                "hasEvSlot" to p.slots.containsKey(CAMERA_PRESET_EV_SLOT),
            ),
        )
    }

    /**
     * ★ PS-3：「**保存到预设**」= 把详情面板里的改动（改值 + 移除项）写进这条预设自己的 slots
     * （含 `[0]` 曝光偏移），id / 名称 / 分组 / 创建时间 / 来源 / LUT **一位不动**。
     *
     * ★ **内置预设同样走这条路径**（用户拍板"内置可以改，只是不能删"）—— [persistPreset] 把它
     * 分流到覆盖层，出厂定义（assets）一个字都不动。
     */
    fun saveCameraPresetSlots(p: EditorPreset, overrides: CameraParamOverrides?) {
        val mine = overrides.forPreset(p)
        val next = p.copy(
            slots = cameraPresetSlotsFor(p, mine?.values ?: emptyMap(), mine?.removed ?: emptySet()),
        )
        val saved = withSavedCapture(next, mine)
        persistPreset(saved)
        // 改的是当前生效那条 ⇒ 顶栏与后续保存都该看到新对象（画面与相机参数不动）
        if (selectedPreset.id == saved.id) {
            selectedPreset = saved
            previewCameraParams(null)
        }
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "camera.preset.save_slots",
            kv(
                "id" to next.id, "builtin" to !presetDeletable(next),
                "slots" to next.slots.size, "slotsText" to presetSlotsText(next),
                "hasEvSlot" to next.slots.containsKey(CAMERA_PRESET_EV_SLOT),
            ),
        )
    }

    /**
     * ★ PS-6b：**完整参数页的「保存」** = 参数写回预设（复用 [saveCameraPresetSlots]，唯一实现）
     * **+ 把当前 LUT 与强度写进这条预设**（`lutId` / `lutStrength` 两字段）。
     *
     * 为什么带上 LUT：完整参数页顶部卡片的第一主角就是 LUT（用户 2026-10-12 的"图 1"形态），
     * 用户在这里选 LUT 的意图必然是"这条预设的 LUT" —— 只存参数不存 LUT 就是"选了存不上"的坑。
     * 口径与 [newCameraPresetFrom] / [updatedCameraPreset] 逐字一致（**没选 LUT ⇒ 强度回落 1.0**），
     * 判据 = [fullEditLutChanged]（相同就不白写一次库）。
     *
     * 内置预设同样可存（用户 2026-10-11 拍板"内置可以改，只禁删"）：分流在 [persistPreset]。
     */
    fun saveCameraFullEdit(p: EditorPreset, overrides: CameraParamOverrides?) {
        val mine = overrides.forPreset(p)
        val edited = withSavedCapture(p.copy(
            slots = cameraPresetSlotsFor(p, mine?.values ?: emptyMap(), mine?.removed ?: emptySet()),
        ), mine)
        val (id, strength) = fullEditLutFields(lutId, savedLutStrength.toDouble())
        val target = if (usesProfileControls(edited)) edited else edited.copy(lutId = id, lutStrength = strength)
        persistPreset(target)
        selectedPreset = target
        previewCameraParams(null)
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "camera.preset.save_full",
            kv(
                "id" to target.id, "name" to target.name, "builtin" to !presetDeletable(target),
                "slots" to target.slots.size, "lut" to (target.lutId ?: ""), "lutStrength" to target.lutStrength,
            ),
        )
    }

    /**
     * 「从当前相机参数更新」：用当前相机参数重写这条预设的**配方**（slots / LUT），
     * id / 名称 / 分组 / 创建时间 / 来源一个都不动。
     *
     * ★ PS-3：`film` 用**当前生效参数**（`cameraPresetParams(selectedPreset, values, removed)`）
     * —— 用户刚在详情面板里拖过的值也是"当前画面"的一部分，整包重写不该把它丢掉。
     * ⚠ 这条路径仍按既有口径**丢弃 `[0]`**（`updatedCameraPreset` → `cameraPresetSlots`：从展开
     * 数组出发分不清来源）。**曝光偏移的保存请用「保存到预设」**（[saveCameraPresetSlots]），
     * 面板上也写了这句差别。
     *
     * 内置同样可走（分流到覆盖层）。
     */
    fun updateCameraPreset(p: EditorPreset, overrides: CameraParamOverrides?) {
        val mine = overrides.forPreset(p)
        val edited = withSavedCapture(updatedCameraPreset(
            p,
            cameraPresetParams(selectedPreset, mine?.values ?: emptyMap(), mine?.removed ?: emptySet()),
            lutId,
            prefs.getFloat("lut_strength", 1f).toDouble(),
        ).copy(capture = currentCapture), null)
        val next = if (usesProfileControls(edited)) {
            edited.copy(lutId = p.lutId, lutStrength = p.lutStrength)
        } else edited
        persistPreset(next)
        if (selectedPreset.id == next.id) {
            selectedPreset = next
            previewCameraParams(null)
        }
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "camera.preset.update",
            kv("id" to next.id, "builtin" to !presetDeletable(next), "slots" to next.slots.size, "lut" to (next.lutId ?: "")),
        )
    }

    /** 「保存名称 / 分组」：只动**元数据**（配方、id、创建时间、来源都不动）。内置同样可改（覆盖层）。 */
    fun renameCameraPreset(p: EditorPreset, name: String, group: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return          // UI 侧置灰，这里是第二道防线
        val next = p.copy(name = trimmed, group = group.trim())
        persistPreset(next)
        // 改的是当前生效那条 ⇒ 顶栏名字跟着变（画面与参数不动）
        if (selectedPreset.id == next.id) selectedPreset = next
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "camera.preset.rename",
            kv("id" to next.id, "builtin" to !presetDeletable(next), "name" to next.name, "group" to next.group),
        )
    }

    /**
     * ★ PS-3：「**恢复默认**」（内置）—— 删掉覆盖层 ⇒ 这条内置回到**出厂定义**（assets 里的
     * 那一条）。这是"改了还能回去"的兜底，也是"内置可改"这条裁决敢放开的依据。
     *
     * 恢复的是**当前生效**的那条 ⇒ 走完整的套用路径（[applyCameraPreset]：参数 + LUT 四态 +
     * 清空未保存改动）—— 否则会出现"界面显示出厂值、画面还是改过的"这种两套真相。
     */
    fun restoreBuiltinPreset(p: EditorPreset) {
        if (presetDeletable(p)) return         // 只有内置有出厂定义
        BuiltinOverrides.clear(prefs, p.id)
        val restored = BuiltinPresets.forCamera(context, prefs).firstOrNull { it.id == p.id } ?: return
        if (selectedPreset.id == restored.id) applyCameraPreset(restored)
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "camera.preset.restore",
            kv("id" to restored.id, "name" to restored.name, "slots" to restored.slots.size),
        )
    }

    /** 「复制」：另存为新的一条（新 id + 「副本」后缀 + 用户来源），配方原样带走。 */
    fun copyCameraPreset(p: EditorPreset) {
        val now = System.currentTimeMillis()
        val copy = copiedCameraPreset(p, now, Random.nextInt())
        persistPreset(copy)
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "camera.preset.copy",
            kv("from" to p.id, "id" to copy.id, "slots" to copy.slots.size),
        )
    }

    /**
     * 「删除」（二次确认在面板里）：**只动 prefs 与列表**，当前画面 / 参数 / 选中态一位不动。
     *
     * ★ **这是内置预设唯一受限的动作**（用户 2026-10-11 拍板）：判据 = [presetDeletable]，
     * UI 侧把内置的这枚按钮置灰（+ 一句实话），这里是第二道防线。
     *
     * 删掉的若是当前选中项：`selectedPreset` 仍指向内存里那个对象（画面与它一致，UI 不会
     * "说一套做一套"），只是它已不在库里 —— 冷启动时 `resolveCameraPreset` 找不到 id 会自动
     * 回退「标准」并清掉 prefs 里的脏 id（既有机制，本卡没改）。
     */
    fun deleteCameraPreset(p: EditorPreset) {
        if (!presetDeletable(p)) return
        PresetStore.delete(prefs, p.id)
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "camera.preset.delete",
            kv("id" to p.id, "name" to p.name, "stillSelected" to (p.id == selectedPreset.id)),
        )
    }

    // 启动即应用选中预设与持久化的手动档（WB 走引擎补偿、AE 走手动曝光）
    LaunchedEffect(Unit) {
        // 冷启动恢复（P-2a）：选中项由 prefs 的 id 定位（resolveCameraPreset 已收敛"标准 /
        // 命中 / 悬空"三种输入）；悬空 id（预设已被删）顺手清掉，下次少一次无用查找。
        val savedPresetId = prefs.getString("camera_preset_id", null)
        if (savedPresetId != null && savedPresetId != selectedPreset.id) {
            prefs.edit().remove("camera_preset_id").apply()
        }
        // 恢复的预设若带 LUT：LUT 本体由下面的 lut_id 链路重传（[LaunchedEffect(Unit)] 启动恢复），
        // 强度已在 prefs("lut_strength") 里 ⇒ 此处只下发参数，不重复动 LUT。
        // U-7：**冷启动偏移的恢复点** —— selectedPreset 由 prefs `camera_preset_id` 反查
        //（[resolveCameraPreset]：悬空 id 回退「标准」），偏移从它的 slots 重算 ⇒ 偏移与预设
        // 同生共死，**不需要第二个 prefs key**（预设被删 ⇒ 回退标准 ⇒ 偏移 0，不残留脏值）。
        controller.setFilmParams(
            cameraPresetParams(selectedPreset),
            presetEvOffset(selectedPreset.slots),
            presetFilmicEvOf(selectedPreset.slots),
            selectedPreset.capture,
        )
        controller.setShutterSound(soundOn)
        if (!evAuto) controller.setEv(ev)
        // 0.12.46：鲁棒测光开关是引擎侧 atomic，冷启动必须补一次（prefs 是唯一真源）。
        if (!aeAuto) {
            controller.setManualExposure(true)
            controller.setIso(iso)
            controller.setExposureNs(10f.pow(5f + 4f * shutterV).roundToLong())
        }
        if (!wbAuto) controller.setWbK(wbK) // 补偿值由轮询按实时估计应用
    }
    DisposableEffect(Unit) {
        onRegisterVolume { doCapture() }
        onDispose { onRegisterVolume(null) }
    }

    DisposableEffect(Unit) {
        onDispose {
            controller.stop()
            // 0.13.21：离开相机页（切相册/编辑器）= 用户不再取景 ⇒ 释放 still 引擎
            // 的 ~2.4GB 中间纹理。不再用空闲定时器（它每 10s 制造一次"冷启动第一张"）。
            StillRenderClient.releaseNow()
        }
    }

    // 水平仪：加速度计重力方向 φ=atan2(gx,-gy)。
    // 对齐 = φ 距 0/90/180/270 任一轴 <0.5°（竖握/横握/倒握均可对齐，模 90° 判定）；
    // 显示角连续 360°，按最短角差做低通平滑防跳变
    DisposableEffect(levelOn) {
        if (!levelOn) return@DisposableEffect onDispose { }
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager
        var smooth = 0f
        fun wrap180(a: Float): Float {
            var x = a
            while (x > 180f) x -= 360f
            while (x < -180f) x += 360f
            return x
        }
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                if (e.sensor.type != android.hardware.Sensor.TYPE_ACCELEROMETER) return
                val g = e.values
                val phi = Math.toDegrees(kotlin.math.atan2(g[0].toDouble(), -g[1].toDouble())).toFloat()
                smooth += wrap180(phi - smooth) * 0.22f // 低通：响应与防抖折中
                levelRoll = smooth
                // 与最近 90° 轴的偏差（phi≡0/90/180/270 时 d=45）
                var d = (phi + 45f) % 90f
                if (d < 0f) d += 90f
                val dev = kotlin.math.abs(d - 45f)
                // 滞回对齐：进入 0.4°、退出 1.2°——阈值附近抖动不会来回闪色
                levelAligned = if (levelAligned) dev < 1.2f else dev < 0.4f
            }

            override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) = Unit
        }
        sm.registerListener(
            listener,
            sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER),
            android.hardware.SensorManager.SENSOR_DELAY_GAME,
        )
        onDispose { sm.unregisterListener(listener) }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> {
                    resumed = false
                    zoomGestureActive = false
                    controller.stop()
                    // 切后台/熄屏：用户不在取景，释放 still 引擎（0.13.21 生命周期驱动）
                    StillRenderClient.releaseNow()
                }
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    resumed = true
                    surface?.let { controller.start(it) }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // 0.13.31：相机页请求 120Hz。X300 屏幕支持 120Hz，但系统默认把窗口限在 60
    // （dumpsys display: frameRateCategoryRate normal=60）—— 窗口 60Hz 时 Compose
    // 动画跟随 vsync，代码再优化也只能 60fps。只在相机页打开，离开恢复默认。
    DisposableEffect(Unit) {
        val act = generateSequence(context as android.content.Context?) {
            (it as? android.content.ContextWrapper)?.baseContext
        }.filterIsInstance<android.app.Activity>().firstOrNull()
        val w = act?.window
        val prevMode = w?.attributes?.preferredDisplayModeId ?: -1
        // 取该屏支持的最高刷新率模式（X300 = modeId 1 / 120Hz）
        val mode = @Suppress("DEPRECATION") w?.windowManager?.defaultDisplay
            ?.supportedModes?.maxByOrNull { it.refreshRate }
        if (w != null && mode != null) {
            runCatching {
                w.attributes = w.attributes.apply { preferredDisplayModeId = mode.modeId }
            }
        }
        onDispose {
            if (w != null && prevMode >= 0) {
                runCatching {
                    w.attributes = w.attributes.apply { preferredDisplayModeId = prevMode }
                }
            }
        }
    }

    // 可选独立线程沿用构图期的延迟预热；Spektrafilm 在首帧预览提交后提前排队。
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        delay(2000)
        if (resumed) controller.warmupStillEngine()
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(400)
            lensChips = controller.lensEquivs()
            focalBase = controller.currentLensEquiv()
            if (!wheelActive && !zoomGestureActive) zoomEquiv = controller.currentZoomEquiv()
            liveIso = controller.liveIso
            liveNs = controller.liveExposureNs
            liveK = controller.liveK
            liveFocus = controller.liveFocusDiopter
            // 手动 WB：补偿 = 目标K / 当前自动估计K（跟随估计移动，目标=估计时为 1）
            if (!wbAuto && liveK > 0) controller.updateWbCompensation(wbK, liveK)
            val newUri = controller.lastPhotoUri
            if (newUri != photoUri) photoUri = newUri
        }
    }

    // 镜头集合变化（设置页启停）时把当前焦段兜底回有效范围。
    // 勿在此重置 zoomEquiv = focalBase：跨镜头连续变焦（轮盘/捏合）中 focalBase 会先变为
    // 新镜头原生焦距，重置会让缩小方向从目标值直接跳回 1x（跳变根因，2026-09-20）
    LaunchedEffect(lensChips) {
        zoomEquiv = zoomEquiv.coerceIn(wheelMinE, wheelMaxE)
    }

    // 快门黑闪 + 快门钮脉冲
    val shutterAlpha = remember { Animatable(0f) }
    val shutterPulse = remember { Animatable(1f) }
    // 抽出一张：从**取景框原位**浮起（1.04× + 白边闪出），再缩到胶卷位。
    // ⚠ 帧率：`flyProgress.value` 只在 graphicsLayer 的 **draw 阶段**读，组合作用域里
    // 只用 flyVisible 控制挂载 —— 动画期间零重组、只重绘该图层，才能跟满 60/120Hz。
    val flyProgress = remember { Animatable(0f) }
    var flyVisible by remember { mutableStateOf(false) }
    // 已落进胶卷位的预览帧：新成片落盘前顶着，避免"图飞进一个转圈的 spinner"
    var flyLanded by remember { mutableStateOf(false) }
    // 抓帧失败才回落到上一张成片
    var flySource by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(captureTick) {
        if (captureTick == 0) return@LaunchedEffect
        // ① 快门黑闪（80ms 快速收）+ 快门钮回弹
        shutterAlpha.snapTo(0.85f)
        launch { shutterAlpha.animateTo(0f, tween(durationMillis = 80, easing = LinearEasing)) }
        shutterPulse.snapTo(0.86f)
        launch { shutterPulse.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 500f)) }
        // ② 等抓帧（PixelCopy 通常 10~30ms），取预览帧作飞入素材
        delay(90)
        val src = flyBitmap ?: thumb
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_INFO, "app", "camera.fly_src",
            com.filmkit.app.kv("pixelOk" to (flyBitmap != null), "thumbOk" to (thumb != null)),
        )
        if (src != null) {
            flySource = src
            flyVisible = true
            flyProgress.snapTo(1f)
            // easeOutCubic：起飞快（抽起来）、落格缓（不砸）
            flyProgress.animateTo(
                0f,
                tween(durationMillis = 520, easing = CubicBezierEasing(0.22f, 0.61f, 0.36f, 1f)),
            )
            flyVisible = false
            flyLanded = true
        } else {
            delay(520)
        }
    }
    // 0.13.30：飞入终点改用**两个控件的真实 root 坐标**（胶卷位 vs 飞入层中心），
    // 不再按屏幕边缘猜。两者都在同一窗口坐标系，差值就是 translation。
    var slotCenter by remember { mutableStateOf<Offset?>(null) }
    var flyCenter by remember { mutableStateOf<Offset?>(null) }
    // 截屏动画的起点 = **整个预览框**（不是中心裁切的一小块）
    var previewCenter by remember { mutableStateOf<Offset?>(null) }
    val density = LocalDensity.current
    // 起点尺寸 = 取景框**真实像素尺寸**（boxW/boxH 由 onSizeChanged 给出，4:3/16:9 自动正确）。
    // 首帧 boxW 还是 1px，只有取景尚未布局时才退回屏幕比例兜底。
    val flySize = if (boxW > 100 && boxH > 100) {
        with(density) { DpSize(boxW.toDp(), boxH.toDp()) }
    } else {
        with(density) {
            val w = LocalConfiguration.current.screenWidthDp.dp * 0.92f
            DpSize(w, w * 1.333f)
        }
    }
    // 终点缩放 = 胶卷位 44dp / 取景框宽（宽度对齐，落格不跳）
    val flyEndScale = with(density) { (44.dp.toPx() / boxW.coerceAtLeast(1)).coerceAtMost(1f) }
    // 兜底：控件尚未布局时（理论上不会）退回屏幕估算
    val flyEndX = with(LocalDensity.current) {
        (56.dp - LocalConfiguration.current.screenWidthDp.dp / 2f).toPx()
    }
    val flyEndY = with(LocalDensity.current) {
        ((LocalConfiguration.current.screenHeightDp - 150).dp -
            LocalConfiguration.current.screenHeightDp.dp / 2f).toPx()
    }

    // 占位结束：**photoUri 相对按下快门时发生变化**（保存完成）即清；20s 兜底防卡死
    LaunchedEffect(shotPending, photoUri) {
        if (!shotPending) return@LaunchedEffect
        if (photoUri != null && photoUri != pendingBaseUri) {
            shotPending = false
        }
    }
    LaunchedEffect(shotPending) {
        if (!shotPending) return@LaunchedEffect
        delay(20_000)
        if (shotPending) {
            shotPending = false
        }
    }

    // 最近成片缩略图（保存完成后 lastPhotoUri 才会更新，此时文件已就绪）
    LaunchedEffect(photoUri) {
        // 新成片已落盘：交还给真实缩略图（飞入的预览帧卸任）
        flyLanded = false
        // 没有最近成片（从没拍过 / 刚在查看页删掉）⇒ 回落到相册最新一张，
        // 而不是显示 ▦ 空占位（v0.12.36 用户要求）。未授权时 queryPhotos 自动
        // 降级为本 App 目录，所以这条回落不会因为权限而失效。
        val target = photoUri ?: withContext(Dispatchers.IO) {
            queryPhotos(context, hasImagePermission(context)).first.firstOrNull()
                ?.let { android.net.Uri.parse(it.uri) }
        }
        thumbUri = target
        if (target == null) {
            thumb = null
            return@LaunchedEffect
        }
        // 失败重试（v0.12.34，用户报"左下角缩略图有概率丢失"）：
        // 一次解码失败就永久空白的原因有两个 —— ① 此前 lastPhotoUri 在写字节**之前**
        // 就发布（已修，见 CameraController.saveJpeg）；② MediaStore 刚插入的条目在
        // 某些 ROM 上会短暂读不到（扫描/权限缓存）。所以这里退避重试 3 次，仍失败才
        // 落占位并**记一条日志**（此前完全静默，没法排查）。
        repeat(3) { attempt ->
            val bmp = withContext(Dispatchers.IO) {
                // E2-18b：平台 loadThumbnail 对 DNG 的 EXIF 方向不可靠（与 E2-18a 相册网格
                // 同款根因），改走统一的 decodeOriented 按方向转正。请求 128px，采样率由
                // sampleSizeFor 算（结果不小于目标，宁多解一点不糊）。
                decodeOriented(context, target, 128, 128)
            }
            if (bmp != null) {
                thumb = bmp.asImageBitmap()
                return@LaunchedEffect
            }
            delay(300L * (attempt + 1))
        }
        EngineBridge.nativeAppendLog(
            EngineBridge.LEVEL_WARN, "app", "camera.thumb_failed",
            kv("uri" to target.toString()),
        )
        // ★ 2026-11-13：**自带自愈**。连续 3 次解不出来 = 这张已经不在了（系统相册删的、
        // 回收站清空、或 App 内删除时监听没派发）。不清的话胶卷位永远是占位、点开永远
        // 提示"图片不存在"。清掉 prefs（与 `dropLastPhotoUri` 同一口径）⇒ 监听把 photoUri
        // 置 null ⇒ 本 effect 重跑并回落到相册最新一张。
        if (target == photoUri) {
            prefs.edit().remove("last_photo_uri").apply()
        }
    }

    fun secText(ns: Long): String =
        if (ns <= 0) "--" else if (ns < 1_000_000_000L) "1/${(1_000_000_000.0 / ns).roundToInt()}"
        else "%.1fS".format(ns / 1_000_000_000.0)

    val shutterNs = 10f.pow(5f + 4f * shutterV).roundToLong()
    val maxIso = controller.isoRangeUpper
    // EV 补偿实际范围/步进来自 characteristics（部分设备不支持负补偿，UI 自适应）
    val (evLo, evHi, evStp) = controller.evInfo()
    // 取景窗口 = 所选画幅（WYSIWYG）。
    // 方向链路现状（v0.6.44，回退了 v0.6.42/43 的"转窗口"方案）：
    //   · **窗口不主动转** —— 横屏垂直空间只有 ~347dp，顶栏+参数+快门吃掉大半，
    //     取景框会缩成 524×393（真机日志 preview.frame dstW/dstH），且窗口转了 STMatrix
    //     不变、预览内容相对屏幕躺倒。PhotonCamera 也不转窗口：它让 GL 渲染器收设备旋转、
    //     UI 另用 Modifier.autoRotate 整体旋转 —— 那是下一步要照抄的做法。
    //   · 取景框比例跟随**窗口**（LocalConfiguration）：竖窗口给 3:4，布局不会被撑坏。
    //   · 成片裁切比例跟随**设备姿态**（见下面的 captureAspectValue）：横拿出横幅，
    //     与窗口方向解耦 —— 这正是"横拍成片被裁成竖屏"的修复。
    //   代价：窗口竖而设备横时，取景框是竖的、预览只能看到画面中央部分（WYSIWYG 暂不成立），
    //   直到 UI 旋转方案落地。
    val portrait = LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_PORTRAIT
    val guideAspect = when (aspect) {
        "16:9" -> if (portrait) 9f / 16f else 16f / 9f
        "XPAN" -> if (portrait) 24f / 65f else 65f / 24f
        else -> if (portrait) 3f / 4f else 4f / 3f
    }
    val currentGuideAspect by rememberUpdatedState(guideAspect)
    // 成片裁切比例：跟随**设备姿态**（orientationStep 0/2=竖、1/3=横），不看窗口
    val posturePortrait = controller.orientationStep % 2 == 0
    val captureAspectValue = when (aspect) {
        "16:9" -> if (posturePortrait) 9f / 16f else 16f / 9f
        "XPAN" -> if (posturePortrait) 24f / 65f else 65f / 24f
        else -> if (posturePortrait) 3f / 4f else 4f / 3f
    }
    LaunchedEffect(captureAspectValue) {
        controller.setCaptureAspect(captureAspectValue)
    }

    val compositionActive = aiCompositionOn && isVisible() && resumed && !quickOpen && !lutOpen && !fullEditOpen &&
        !zoomGestureActive && !wheelActive
    val composition = if (aiCompositionOn) {
        rememberAiComposition(
            active = compositionActive,
            cancelGeneration = compositionCancelGeneration,
            allowed = {
                isVisible() && resumed && !quickOpen && !lutOpen && !fullEditOpen &&
                    !zoomGestureActive && !wheelActive
            },
            cancellationNow = { compositionCancelGeneration },
            view = { previewSv.get() },
            frameKey = {
                controller.compositionFrameKey().let {
                    "$it/$guideAspect/$compositionSubjectView/$compositionSubject"
                }
            },
            frameTime = controller::compositionFrameTimestampMs,
            subject = {
                compositionSubject.takeIf {
                    compositionSubjectView == "${controller.compositionViewGeneration()}/$guideAspect"
                }
            },
            camera = controller::compositionCameraState,
            clampZoom = controller::clampCompositionZoomEquiv,
            zoomTo = { target ->
                controller.setZoomEquiv(target)
                zoomEquiv = controller.currentZoomEquiv()
                focalBase = controller.currentLensEquiv()
            },
            capture = {
                val accepted = controller.tryCompositionCapture()
                if (accepted) showCaptureFeedback()
                accepted
            },
        )
    } else null

    // 底部不留白：只让出状态栏，内容延伸到手势条之下；悬浮窗浮于整机上层（不受取景框约束）
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .background(FilmTheme.Body)
                .statusBarsPadding(),
        ) {
        // ── 顶部快捷设置区：闪光灯 · 直方图 · 快门声 · 菜单 ──
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TopQuickIcon(
                icon = when (flashMode) {
                    2 -> Icons.Filled.FlashOn
                    1 -> Icons.Filled.FlashAuto
                    else -> Icons.Filled.FlashOff
                },
                tint = if (flashMode != 0) FilmTheme.Accent else FilmTheme.CreamDim,
                desc = "闪光灯",
            ) {
                flashMode = (flashMode + 1) % 3
                controller.setFlash(flashMode)
            }
            TopQuickText(
                text = "M",
                tint = if (rawOn) FilmTheme.Accent else FilmTheme.CreamDim,
                desc = "M 档（RAW 采集）",
            ) {
                rawOn = !rawOn
                prefs.edit().putBoolean("raw_mode", rawOn).apply()
                controller.restartSession() // 静拍流 YUV↔RAW 切换须重建会话
                EngineBridge.nativeAppendLog(
                    EngineBridge.LEVEL_INFO, "app", "quick.raw_mode",
                    "{\"on\":$rawOn}",
                )
            }
            TopQuickIcon(
                icon = Icons.Filled.BarChart,
                tint = if (histOn) FilmTheme.Accent else FilmTheme.CreamDim,
                desc = "实时直方图",
            ) {
                histOn = !histOn
                prefs.edit().putBoolean("histogram", histOn).apply()
                EngineBridge.nativeAppendLog(
                    EngineBridge.LEVEL_INFO, "app", "quick.histogram",
                    "{\"on\":$histOn}",
                )
            }
            TopQuickIcon(
                icon = if (soundOn) Icons.Filled.VolumeUp else Icons.Filled.VolumeOff,
                tint = if (soundOn) FilmTheme.Accent else FilmTheme.CreamDim,
                desc = "快门声音",
            ) {
                soundOn = !soundOn
                controller.setShutterSound(soundOn)
                prefs.edit().putBoolean("shutter_sound", soundOn).apply()
                EngineBridge.nativeAppendLog(
                    EngineBridge.LEVEL_INFO, "app", "quick.shutter_sound",
                    "{\"on\":$soundOn}",
                )
            }
            Spacer(Modifier.weight(1f))
            TopQuickIcon(
                icon = Icons.Filled.Menu,
                tint = if (quickOpen) FilmTheme.Accent else FilmTheme.Cream,
                desc = "菜单",
            ) { quickOpen = !quickOpen }
        }

        if (controller.spektrafilmSelected || controller.digitalCameraSelected) {
            Text(
                if (controller.digitalCameraSelected) "数码相机 · $digitalTitle" else "Spektrafilm · $spektrafilmTitle",
                color = FilmTheme.CreamDim,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }
        // ── 取景窗口 = 所选画幅（WYSIWYG），窗口外为机身黑，随屏幕方向适配 ──
        // weight(fill=false)：预览框按画幅内容自适应高度——4:3 不再吃掉多余空间
        // （快门/瓦片跟随上移、底部留白），16:9 需求高过可用空间时被约束不挤压其他 UI
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .aspectRatio(guideAspect)
                    .onSizeChanged { boxW = it.width; boxH = it.height }
                    .onGloballyPositioned { previewCenter = it.boundsInRoot().center },
            ) {
                AndroidView(
                    factory = { c ->
                        SurfaceView(c).apply {
                            // 0.13.34：供 PixelCopy 抓当前预览帧（截屏动画素材）
                            previewSv.set(this)
                            var pinching = false
                            val pinch = ScaleGestureDetector(
                                c,
                                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                                    override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
                                        pinching = true
                                        zoomGestureActive = true
                                        return true
                                    }

                                    override fun onScale(d: ScaleGestureDetector): Boolean {
                                        // 目标为 35mm 等效焦段：跨过其它镜头等效焦距时自动切换物理镜头
                                        val minE = (lensChips.minOrNull() ?: focalBase.roundToInt()).toFloat()
                                        val maxE = (lensChips.maxOrNull() ?: focalBase.roundToInt()) * controller.maxZoom
                                        zoomEquiv = (zoomEquiv * d.scaleFactor).coerceIn(minE, maxE)
                                        controller.setZoomEquiv(zoomEquiv)
                                        return true
                                    }
                                },
                            )
                            // 触屏对焦 + 捏合变焦：SurfaceView 原生触摸（Compose 手势部分机型不送达）。
                            // 必须消费事件（true），否则 ACTION_UP 不会送达本视图，对焦永不触发
                            setOnTouchListener { v, e ->
                                pinch.onTouchEvent(e)
                                when (e.actionMasked) {
                                    MotionEvent.ACTION_DOWN -> {
                                        downAt = SystemClock.uptimeMillis()
                                        compositionCancelGeneration++
                                    }
                                    MotionEvent.ACTION_POINTER_DOWN -> {
                                        pinching = true
                                        zoomGestureActive = true
                                    }
                                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                        val wasPinching = pinching
                                        pinching = false
                                        zoomGestureActive = false
                                        if (e.actionMasked == MotionEvent.ACTION_UP && !wasPinching) {
                                            val nx = (e.x / width).coerceIn(0f, 1f)
                                            val ny = (e.y / height).coerceIn(0f, 1f)
                                            compositionSubject = nx to ny
                                            compositionSubjectView = "${controller.compositionViewGeneration()}/$currentGuideAspect"
                                            // 长按（>450ms）= 对焦 + 曝光一起锁（黄框常驻）；
                                            // 短按 = 对焦并自动解锁（相机标准交互）
                                            if (SystemClock.uptimeMillis() - downAt > 450L) {
                                                controller.focusAt(nx, ny)
                                                focusMark = nx to ny
                                                focusLocked = true
                                                showLockHint = true
                                                if (!aeLocked) {
                                                    aeLocked = true
                                                    controller.setAeLock(true)
                                                }
                                                EngineBridge.nativeAppendLog(
                                                    EngineBridge.LEVEL_INFO, "app", "quick.aef_lock",
                                                    "{\"on\":true,\"by\":\"longpress\"}",
                                                )
                                                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                            } else {
                                                focusLocked = false
                                                if (aeLocked) {
                                                    aeLocked = false
                                                    controller.setAeLock(false)
                                                    EngineBridge.nativeAppendLog(
                                                        EngineBridge.LEVEL_INFO, "app", "quick.ae_lock",
                                                        "{\"on\":false,\"by\":\"tap\"}",
                                                    )
                                                }
                                                controller.focusAt(nx, ny)
                                                focusMark = nx to ny
                                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                            }
                                        }
                                    }
                                }
                                true
                            }
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(h: SurfaceHolder) {
                                    surface = h.surface
                                    if (resumed) controller.start(h.surface)
                                }

                                override fun surfaceChanged(
                                    h: SurfaceHolder, format: Int, width: Int, height: Int,
                                ) {
                                    surface = h.surface
                                    if (resumed) controller.start(h.surface)
                                }

                                override fun surfaceDestroyed(h: SurfaceHolder) {
                                    controller.stop()
                                    surface = null
                                }
                            })
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                if (composition != null && compositionActive) {
                    AiCompositionOverlay(composition.first, Modifier.matchParentSize())
                }

                // 三分构图线：画在**取景框内**（与预览严格同框；此前挂在整屏上会溢出）
                if (gridOn) {
                    Canvas(Modifier.matchParentSize()) {
                        val c = FilmTheme.Cream.copy(alpha = 0.28f)
                        val w = 1.dp.toPx()
                        for (i in 1..2) {
                            drawLine(
                                c,
                                Offset(size.width * i / 3f, 0f),
                                Offset(size.width * i / 3f, size.height),
                                w,
                            )
                            drawLine(
                                c,
                                Offset(0f, size.height * i / 3f),
                                Offset(size.width, size.height * i / 3f),
                                w,
                            )
                        }
                    }
                }

                // 快门黑闪（draw 阶段读，零重组）；底层实时预览始终运行。
                Box(
                    Modifier.matchParentSize().drawBehind {
                        val a = shutterAlpha.value
                        if (a > 0.001f) drawRect(Color.Black, alpha = a)
                    },
                )

                // 抽出一张：与取景框原位重合 → 微微浮起（1.04×）+ 白边闪出 → 缩到胶卷位。
                // 缩放/平移/白边全在 draw 阶段读，动画期间零重组。
                if (flyVisible && flySource != null) {
                    Box(
                        Modifier.matchParentSize()
                            .onGloballyPositioned { flyCenter = it.boundsInRoot().center },
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = flySource!!,
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier
                                .size(flySize)
                                .graphicsLayer {
                                    shape = RoundedCornerShape(10.dp)
                                    clip = true
                                    val t = 1f - flyProgress.value
                                    // 起点略大于取景框 = 被从画面里"抽起来"
                                    val s = 1.04f - (1.04f - flyEndScale) * t
                                    scaleX = s
                                    scaleY = s
                                    val pc = previewCenter
                                    val fc = flyCenter
                                    val sc = slotCenter
                                    if (pc != null && fc != null) {
                                        translationX = (pc.x - fc.x) + ((sc?.x ?: pc.x) - pc.x) * t
                                        translationY = (pc.y - fc.y) + ((sc?.y ?: pc.y) - pc.y) * t
                                    } else {
                                        translationX = flyEndX * t
                                        translationY = flyEndY * t
                                    }
                                }
                                .drawWithContent {
                                    drawContent()
                                    // 白边：起飞瞬间满亮（闪白），落格前 30% 路程淡出
                                    val t = 1f - flyProgress.value
                                    val a = if (t < 0.7f) 1f else ((1f - t) / 0.3f).coerceIn(0f, 1f)
                                    drawRoundRect(
                                        color = Color.White,
                                        cornerRadius = CornerRadius(10.dp.toPx()),
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()),
                                        alpha = a,
                                    )
                                },
                        )
                    }
                }

                // v0.10.82：删除"多帧合成中…"提示（用户要求）。合成已经彻底后台化
                // —— 快门在采集结束（~0.5s）就解锁，用户不需要知道后台还在跑；
                // 常驻一个提示条反而暗示"被阻塞"。
                // capturePhase 仍在 controller 内部维护（拍照各阶段用），只是不再上屏。

                // 圆角机框：窗口即成片范围，机身色环带遮出圆角 + 奶油细线勾边
                Canvas(Modifier.matchParentSize()) {
                    val inset = 5.dp.toPx()
                    val radius = 22.dp.toPx()
                    val frame = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(0f, 0f, size.width, size.height))
                        addRoundRect(
                            RoundRect(
                                Rect(inset, inset, size.width - inset, size.height - inset),
                                CornerRadius(radius, radius),
                            ),
                        )
                    }
                    drawPath(frame, FilmTheme.Body)
                    drawRoundRect(
                        color = FilmTheme.CreamDim.copy(alpha = 0.35f),
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - inset * 2, size.height - inset * 2),
                        cornerRadius = CornerRadius(radius, radius),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()),
                    )
                }

                // 水平仪：中心圆环 + 两侧短刻度为固定参考；长指示线随重力方向
                // 连续旋转（360°，竖握/横握均适用）。对齐 = 强调色，不对齐 = 白色
                if (levelOn) {
                    Canvas(Modifier.matchParentSize()) {
                        val lineColor = if (levelAligned) FilmTheme.Accent else Color.White
                        val refColor = if (levelAligned) FilmTheme.Accent else FilmTheme.CreamDim
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val gap = 34.dp.toPx()   // 刻度距中心
                        val tick = 7.dp.toPx()   // 刻度半长
                        // 左右固定刻度
                        drawLine(refColor, Offset(cx - gap, cy - tick), Offset(cx - gap, cy + tick), 2.dp.toPx())
                        drawLine(refColor, Offset(cx + gap, cy - tick), Offset(cx + gap, cy + tick), 2.dp.toPx())
                        // 中心圆环（对齐时实心点）
                        if (levelAligned) {
                            drawCircle(lineColor, radius = 4.dp.toPx(), center = Offset(cx, cy))
                        } else {
                            drawCircle(
                                refColor,
                                radius = 5.dp.toPx(),
                                center = Offset(cx, cy),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()),
                            )
                        }
                        // 旋转指示线：44% 屏宽、2.5dp 圆头，360° 连续；
                        // 取反：设备右倾（顺时针）时水平线相对屏幕为逆时针
                        val len = size.width * 0.44f
                        rotate(degrees = -levelRoll, pivot = Offset(cx, cy)) {
                            drawLine(
                                lineColor,
                                Offset(cx - len / 2f, cy),
                                Offset(cx + len / 2f, cy),
                                2.5.dp.toPx(),
                                StrokeCap.Round,
                            )
                        }
                    }
                }

                // 实时直方图（M3）：显示域亮度分布（0=黑 左，255=白 右），
                // 峰值开方压缩——大片同色（天空/墙面）的尖峰不会把其余分布压平
                if (histOn) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(start = 14.dp, top = 12.dp)
                            .size(116.dp, 44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(FilmTheme.Panel),
                    ) {
                        val h = hist
                        if (h == null) {
                            Text(
                                "直方图…",
                                color = FilmTheme.CreamDim,
                                fontSize = 9.sp,
                                fontFamily = FilmTheme.Mono,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        } else {
                            Canvas(Modifier.fillMaxSize().padding(3.dp)) {
                                var mx = 1
                                for (v in h) if (v > mx) mx = v
                                val bw = size.width / h.size
                                for (i in h.indices) {
                                    if (h[i] <= 0) continue
                                    val f = sqrt(h[i].toFloat() / mx)
                                    drawRect(
                                        color = FilmTheme.Accent,
                                        topLeft = Offset(i * bw, size.height * (1f - f)),
                                        size = Size(bw + 0.6f, size.height * f),
                                    )
                                }
                            }
                        }
                    }
                }

                // 对焦指示框（按预览比例定位；半径用 dp→px 换算，硬编码像素会让圆心偏离点击点）
                focusMark?.let { (fx, fy) ->
                    LaunchedEffect(fx, fy, focusLocked) {
                        if (!focusLocked) {
                            delay(700)
                            focusMark = null
                        }
                    }
                    Box(
                        Modifier
                            .offset {
                                IntOffset(
                                    (fx * boxW).roundToInt() - 28.dp.roundToPx(),
                                    (fy * boxH).roundToInt() - 28.dp.roundToPx(),
                                )
                            }
                            .size(56.dp)
                            // 锁定 AE/AF = 黄色强调框（相机惯例），普通对焦 = 白框
                            .border(
                                if (focusLocked) 2.dp else 1.5.dp,
                                if (focusLocked) Color(0xFFFFD400) else Color.White,
                                CircleShape,
                            ),
                    )
                }
                // 锁定提示：取景器顶部居中，1 秒后自动消失（黄框常驻表示锁定中）
                if (showLockHint) {
                    LaunchedEffect(Unit) {
                        delay(1000)
                        showLockHint = false
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(top = 12.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Text(
                            "对焦和曝光已锁定",
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .background(Color(0xCC3A3A3A), RoundedCornerShape(6.dp))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }


                // 变焦刻度 + ✦ LUT 入口：透明底叠预览下缘；长按弹轮盘变焦（设置可关）
                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 10.dp, end = 10.dp, bottom = 12.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .then(
                            if (wheelOn) {
                                Modifier.pointerInput(wheelMinE, wheelMaxE, wheelSpanPx) {
                                    // 长按（450ms）进入半圆轮盘，横向拖动沿弧滚动
                                    // （左滑放大/右滑缩小，刻度跟手）；松手按惯性衰减，
                                    // fling 停止后收起轮盘。Initial pass 先于内层横滚消费事件，
                                    // 轮盘滚动时压住焦段条横滚；指针状态自跟踪（跨 Compose 版本稳定）
                                    while (true) {
                                        val flingV = awaitPointerEventScope {
                                            var downId: androidx.compose.ui.input.pointer.PointerId? = null
                                            var lastX = 0f
                                            var lastT = 0L
                                            var downAt = 0L
                                            var vel = 0f
                                            var inWheel = false
                                            while (true) {
                                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                                val c = ev.changes.firstOrNull() ?: continue
                                                if (downId == null) {
                                                    if (c.pressed) {
                                                        downId = c.id
                                                        lastX = c.position.x
                                                        lastT = c.uptimeMillis
                                                        downAt = lastT
                                                        vel = 0f
                                                        inWheel = false
                                                    }
                                                } else if (c.id == downId) {
                                                    if (!c.pressed) {
                                                        downId = null
                                                        if (inWheel) {
                                                            inWheel = false
                                                            break // 返回惯性速度，fling 在 scope 外跑
                                                        }
                                                    } else if (inWheel || c.uptimeMillis - downAt > 450L) {
                                                        if (!inWheel) {
                                                            inWheel = true
                                                            wheelActive = true
                                                            lastZoomSent = 0f
                                                            wheelFrac = wheelFracOf(zoomEquiv)
                                                        }
                                                        c.consume()
                                                        val dx = c.position.x - lastX
                                                        val dt = (c.uptimeMillis - lastT).coerceAtLeast(1L)
                                                        lastX = c.position.x
                                                        lastT = c.uptimeMillis
                                                        wheelFrac = (wheelFrac - dx / wheelSpanPx).coerceIn(0f, 1f)
                                                        val instV = -dx / wheelSpanPx * 1000f / dt // frac/s
                                                        vel = vel * 0.65f + instV * 0.35f
                                                    }
                                                }
                                            }
                                            vel
                                        }
                                        // 惯性滚动：指数衰减（τ≈220ms），到端点即停
                                        if (kotlin.math.abs(flingV) > 0.08f) {
                                            var v = flingV
                                            var lastT = android.os.SystemClock.uptimeMillis()
                                            while (kotlin.math.abs(v) > 0.015f) {
                                                withFrameNanos { }
                                                val now = android.os.SystemClock.uptimeMillis()
                                                val dt = (now - lastT).coerceAtLeast(1L)
                                                lastT = now
                                                val next = wheelFrac + v * dt / 1000f
                                                wheelFrac = next.coerceIn(0f, 1f)
                                                if (next <= 0f || next >= 1f) break
                                                v *= exp(-dt / 220f)
                                            }
                                        }
                                        wheelActive = false
                                    }
                                }
                            } else {
                                Modifier
                            },
                        )
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 可滚动部分（焦段 / 倍率 + 分隔线）：✦ LUT 入口紧随其后、不参与滚动
                    // —— v0.6.7 修复：切长焦后焦段变多会把 ✦ 顶出屏幕
                    Row(
                        Modifier
                            // fill = false：内容窄时按内容宽 —— 整行居中、✦ 紧邻焦段条；
                            // 内容超出可用宽时才占满并内部横滚（v0.6.8）
                            .weight(1f, fill = false)
                            .clip(RoundedCornerShape(16.dp))
                            .horizontalScroll(rememberScrollState(), enabled = !wheelActive),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 焦段条 = 启用镜头原生焦段 + 自定义焦段（≤3 个，设置页维护），总计 ≤6。
                        // 标签按悬浮菜单的「焦段条显示」切换：焦段号 或 倍率；
                        // 不再额外显示当前倍率 chip —— 两种信息不并存（v0.6.8）
                        val baseE = remember(lensChips) { controller.mainEquiv() }
                        val customFocals = remember {
                            prefs.getString("custom_focals", "")?.split(",")?.mapNotNull { it.toIntOrNull() }
                                ?.sorted() ?: emptyList<Int>()
                        }
                        val chips = (lensChips + customFocals).distinct().sorted().take(6)
                        chips.forEach { f ->
                            val isNative = lensChips.contains(f)
                            FilmChip(
                                selected = Math.abs(zoomEquiv - f) < 2f,
                                label = if (focalStrip == "mult") {
                                    "×%.1f".format(f / baseE.coerceAtLeast(1f))
                                } else {
                                    "$f"
                                },
                                transparent = true,
                                fontSize = 10.sp,
                                onClick = {
                                    zoomEquiv = f.toFloat()
                                    if (isNative) controller.setFocal(f) else controller.setZoomEquiv(f.toFloat())
                                },
                            )
                        }
                        Box(
                            Modifier
                                .padding(horizontal = 6.dp)
                                .width(1.dp)
                                .height(16.dp)
                                .background(FilmTheme.ChipBorder),
                        )
                    }
                    Column(
                        Modifier
                            .padding(horizontal = 4.dp)
                            .pressScale(onTap = {
                                if (!lutOpen && (controller.spektrafilmSelected || controller.digitalCameraSelected)) lutTab = 1
                                lutOpen = !lutOpen
                            }),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            "✦",
                            color = if (lutOpen) FilmTheme.Accent else FilmTheme.Cream,
                            fontSize = 17.sp,
                        )
                        // 非默认预设激活时的小圆点提示
                        Box(
                            Modifier
                                .padding(top = 1.dp)
                                .size(3.dp)
                                .alpha(if (selectedPreset.id != CAMERA_STANDARD_PRESET_ID) 1f else 0f)
                                .background(FilmTheme.Accent, CircleShape),
                        )
                    }
                }

                if (composition != null && compositionActive) {
                    AiCompositionControls(composition.first, composition.second,
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp))
                }

                // 半圆变焦轮盘：长按进入，横向拖动沿弧滚动；指针固定弧顶，
                // 刻度 = 原生焦段（带 mm 副标签）+ 数码档，对数映射与拖动一致
            if (wheelActive) {
                ZoomWheel(
                    frac = wheelFrac,
                    equiv = zoomEquiv,
                    minE = wheelMinE,
                    maxE = wheelMaxE,
                    mainE = controller.mainEquiv(),
                    natives = lensChips,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 64.dp),
                )
            }

            // 参数面板：全局单实例，状态驱动显隐（焦段条上方展开）
                androidx.compose.animation.AnimatedVisibility(
                    visible = selectedControl != null,
                    enter = FilmMotion.panelEnter,
                    exit = FilmMotion.panelExit,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 12.dp, end = 12.dp, bottom = 58.dp),
                ) {
                    ControlPanel(
                        ctrl = selectedControl,
                        maxDiopter = controller.maxDiopter,
                        liveFocusD = liveFocus,
                        mfOn = mfOn,
                        mfDiopter = mfDiopter,
                        onMfDrag = { f ->
                            mfOn = true
                            mfDiopter = f * controller.maxDiopter
                            controller.setManualFocus(true)
                            controller.setFocusDiopter(mfDiopter)
                        },
                        onMfAuto = {
                            mfOn = false
                            controller.setManualFocus(false)
                        },
                        evAuto = evAuto,
                        aeAuto = aeAuto,
                        wbAuto = wbAuto,
                        ev = ev,
                        shutterV = shutterV,
                        iso = iso,
                        wbK = wbK,
                        liveNs = liveNs,
                        liveIso = liveIso,
                        liveK = liveK,
                        maxIso = maxIso,
                        evLo = evLo,
                        evHi = evHi,
                        evStp = evStp,
                        onEvDrag = { v ->
                            evAuto = false
                            ev = v
                            controller.setEv(v)
                            prefs.edit().putBoolean("ev_auto", false).putFloat("ev", v).apply()
                        },
                        onEvAuto = {
                            evAuto = true
                            ev = 0f
                            controller.setEv(0f)
                            prefs.edit().putBoolean("ev_auto", true).putFloat("ev", 0f).apply()
                        },
                        onTvDrag = { f ->
                            // AE OFF 会同时锁快门与 ISO：从 A 进入时把另一参数冻结在当前实测值
                            if (aeAuto && liveIso > 0) {
                                iso = liveIso.coerceIn(100, maxIso)
                                prefs.edit().putInt("iso", iso).apply()
                            }
                            aeAuto = false
                            shutterV = f
                            controller.setManualExposure(true)
                            controller.setExposureNs(10f.pow(5f + 4f * f).roundToLong())
                            prefs.edit().putBoolean("ae_auto", false).putFloat("shutter_v", f).apply()
                        },
                        onIsoDrag = { i ->
                            if (aeAuto && liveNs > 0) {
                                val nsF = liveNs.coerceIn(100_000L, 1_000_000_000L).toFloat()
                                shutterV = ((log10(nsF) - 5f) / 4f).coerceIn(0f, 1f)
                                prefs.edit().putFloat("shutter_v", shutterV).apply()
                            }
                            aeAuto = false
                            iso = i
                            controller.setManualExposure(true)
                            controller.setIso(i)
                            prefs.edit().putBoolean("ae_auto", false).putInt("iso", i).apply()
                        },
                        onAeAuto = {
                            aeAuto = true
                            controller.setManualExposure(false)
                            prefs.edit().putBoolean("ae_auto", true).apply()
                        },
                        onWbDrag = { k ->
                            wbAuto = false
                            wbK = k
                            controller.setWbK(k)
                            if (liveK > 0) controller.updateWbCompensation(k, liveK)
                            prefs.edit().putBoolean("wb_auto", false).putInt("wb_k", k).apply()
                        },
                        onWbAuto = {
                            wbAuto = true
                            controller.setAutoWb() // 清引擎补偿，回到 HAL AWB 原样
                            prefs.edit().putBoolean("wb_auto", true).apply()
                        },
                        secText = ::secText,
                    )
                }

                // ── LUT / 预设选择页已移到整机层：底部弹出（见下方 LutSheet）──

                // ── 一级悬浮窗移至整机层（锚定屏幕右上、宽度随屏幕）──
            }
        }

        // ── 控制瓦片：单行紧凑，预览框下方、快门上方（v0.5.26 移出预览框）──
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        ) {
            fun toggle(c: String) {
                androidView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                selectedControl = if (selectedControl == c) null else c
            }
            val expActive = selectedControl == "EXP"
            ControlTile(
                value = if (evAuto) "+0.0" else (if (ev >= 0f) "+" else "") + "%.1f".format(ev),
                label = "EV",
                state = when {
                    selectedControl == "EV" -> TileState.ACTIVE
                    evAuto -> TileState.AUTO
                    else -> TileState.MANUAL
                },
                onTap = { toggle("EV") },
            )
            ControlTile(
                value = if (aeAuto) (if (liveNs > 0) secText(liveNs) else "--") else secText(shutterNs),
                label = "Tv",
                state = when {
                    expActive -> TileState.ACTIVE
                    aeAuto -> TileState.AUTO
                    else -> TileState.MANUAL
                },
                onTap = { toggle("EXP") },
            )
            ControlTile(
                value = if (aeAuto) (if (liveIso > 0) "$liveIso" else "--") else "$iso",
                label = "ISO",
                state = when {
                    expActive -> TileState.ACTIVE
                    aeAuto -> TileState.AUTO
                    else -> TileState.MANUAL
                },
                onTap = { toggle("EXP") },
            )
            ControlTile(
                value = if (mfOn) {
                    fmtDist(mfDiopter)
                } else if (liveFocus > 0.01f) {
                    fmtDist(liveFocus)
                } else {
                    "AUTO"
                },
                label = "AF",
                state = when {
                    selectedControl == "AF" -> TileState.ACTIVE
                    mfOn -> TileState.MANUAL
                    else -> TileState.AUTO
                },
                onTap = { toggle("AF") },
            )
            ControlTile(
                value = if (wbAuto) (if (liveK > 0) "${liveK}K" else "AUTO") else "${wbK}K",
                label = "WB",
                state = when {
                    selectedControl == "WB" -> TileState.ACTIVE
                    wbAuto -> TileState.AUTO
                    else -> TileState.MANUAL
                },
                onTap = { toggle("WB") },
            )
        }

        // ── 底部：胶卷位（最近样张）· 快门 · 预留翻转位 ──
        // navigationBarsPadding + 加大底距：控制瓦片移入预览框后快门整体上移，
        // 单手更好按（v0.5.22/24 反馈）
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(top = 2.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            // 刚飞入的那张先顶着格子（新成片落盘前），避免"图飞进转圈"
            val t = (if (flyLanded) flySource else null) ?: thumb
            Box(
                Modifier
                    .size(44.dp)
                    // 0.13.30：记录胶卷位在 root 坐标系里的真实中心 —— 飞入动画
                    // 的终点用它，而不是按屏幕边缘猜的固定偏移（上一版落点偏了）。
                    .onGloballyPositioned { slotCenter = it.boundsInRoot().center }
                    .clip(RoundedCornerShape(10.dp))
                    .background(FilmTheme.ChipBg)
                    .alpha(if (t == null) 0.5f else 1f)
                    // 胶卷位**恒可点**（用户报的第 6 点）：没拍过照时点它毫无反应的
                    // 老问题已修。v0.12.34 起语义分成两支：有最近成片 ⇒ **直接打开这张
                    // 大图**（用户要求）；没有 ⇒ 进相册页（传统入口）。灰态（alpha 0.5）
                    // 继续表示"还没有成片"。
                    .clickable {
                        if (shotPending) {
                            onOpenPendingPhoto()
                        } else {
                            val u = thumbUri
                            if (u != null) onOpenLastPhoto(u.toString()) else onOpenGallery()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (shotPending && !flyLanded) {
                    // 处理中占位：胶片位立刻有反馈；点开只给提示
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(FilmTheme.ChipBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = FilmTheme.Accent,
                        )
                    }
                } else if (t != null) {
                    Image(
                        bitmap = t,
                        contentDescription = "最近样张",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text("▦", color = FilmTheme.Cream, fontSize = 20.sp)
                }
            }
            Box(
                Modifier
                    .size(72.dp)
                    .graphicsLayer {
                        scaleX = shutterPulse.value
                        scaleY = shutterPulse.value
                    }
                    .pressScale(onTap = { doCapture() }, pressedScale = 0.94f)
                    .clip(CircleShape)
                    .border(4.dp, FilmTheme.Cream, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(FilmTheme.Cream),
                )
            }
            Spacer(Modifier.size(44.dp))
        }
        }

        // ── LUT / 预设选择页：底部弹出（浮于整机上层；点面板外任意处收起）──
        if (lutOpen) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { lutOpen = false } },
            )
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = lutOpen,
            enter = FilmMotion.panelEnter,
            exit = FilmMotion.panelExit,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            LutSheet(
                tab = lutTab,
                onTab = { lutTab = it },
                selectedPreset = selectedPreset,
                // ★ PS-2a：预设 tab = **管理场所**（列表 / 「+ 新建预设」/ 每行「⋯」菜单 / 编辑面板）。
                // 内容整块交给 CameraPresetTab，LutSheet 只让位（宿主不认识预设的数据结构）。
                presetTab = {
                    // ★ PS-6b：「完整参数 >」的落点（PS-6a 在预设面板里把这个回调接到按钮上）。
                    // 两张卡只靠这一个回调对接：它给参数（默认空实现），本页给实现 —— 各自落地都编译得过。
                    CameraPresetTab(
                        presets = presets,
                        selected = selectedPreset,
                        spectralTitle = if (controller.digitalCameraSelected) "数码相机 · $digitalTitle"
                            else spektrafilmTitle.takeIf { controller.spektrafilmSelected },
                        lutId = lutId,
                        lutStrength = prefs.getFloat("lut_strength", 1f),
                        // ★ PS-3：逐项调整（未保存的改动 / 拖动实时下发 / 松手提交 / 移除一项）
                        overrides = paramOverrides,
                        // ★ PS-3：内置覆盖表（列表标「已改」+「恢复默认」可用性）
                        builtinOverrides = builtinOverrides,
                        onPreview = { o -> previewCameraParams(o) },
                        onOverrides = { paramOverrides = it },
                        onApply = { p -> applyCameraPreset(p) },
                        onSave = { n, g, o -> saveCameraPreset(n, g, o) },
                        onUpdate = { p, o -> updateCameraPreset(p, o) },
                        onSaveSlots = { p, o -> saveCameraPresetSlots(p, o) },
                        onRestore = { p -> restoreBuiltinPreset(p) },
                        onRename = { p, n, g -> renameCameraPreset(p, n, g) },
                        onCopy = { p -> copyCameraPreset(p) },
                        onDelete = { p -> deleteCameraPreset(p) },
                        onReorder = { ids -> PresetOrder.save(prefs, ids) },
                        // ★ PS-6b：打开完整参数编辑页（全屏覆盖层，见下方挂载点）
                        onOpenFullEdit = { fullEditOpen = true },
                    )
                },
                lutId = lutId,
                lutStrength = prefs.getFloat("lut_strength", 1f), // 面板打开时的初值（事实源 = prefs）
                previews = lutPreviews,
                cats = lutCats,
                catOf = lutCatOf,
                filter = lutFilter,
                onFilter = { lutFilter = it },
                customCats = lutCustomCats,
                categorize = lutCategorize,
                onCategorizeHandled = { lutCategorize = null },
                onNewCat = { name ->
                    LutLibrary.addCategory(prefs, name)
                    lutCats = LutLibrary.allCategories(context, prefs)
                    lutCustomCats = LutLibrary.customCategories(prefs)
                },
                onRenameCat = { old, new ->
                    if (LutLibrary.renameCategory(prefs, old, new)) {
                        lutCats = LutLibrary.allCategories(context, prefs)
                        lutCatOf = LutLibrary.entries(context).associate { it.id to LutLibrary.categoryOf(prefs, it) }
                        if (lutFilter == old) lutFilter = new
                    }
                },
                onDelCat = { c ->
                    LutLibrary.removeCategory(context, prefs, c)
                    lutCats = LutLibrary.allCategories(context, prefs)
                    lutCustomCats = LutLibrary.customCategories(prefs)
                    lutCatOf = LutLibrary.entries(context).associate { it.id to LutLibrary.categoryOf(prefs, it) }
                    if (lutFilter == c) lutFilter = null
                },
                onMoveCat = { e, c ->
                    LutLibrary.setCategory(prefs, e.id, c)
                    lutCatOf = lutCatOf + (e.id to c)
                    lutCats = LutLibrary.allCategories(context, prefs)
                },
                // 拖动中走 controller.setLutStrength 直通（不碰 prefs）；松手写一次 prefs 持久化
                onStrength = { v -> controller.setLutStrength(v) },
                onStrengthFinished = { vFinal ->
                    prefs.edit().putFloat("lut_strength", vFinal).apply()
                },
                onPickLut = { e ->
                    if (e == null) {
                        // 关闭（A/B 通路）：直接下发，无需解析
                        clearCameraLut()
                    } else {
                        lutPending = e
                    }
                },
                onImport = { lutImportLauncher.launch(arrayOf("*/*")) },
                onExport = { e, hald -> exportLut(e, hald) },
                onDeleteLut = { e ->
                    if (LutLibrary.deleteUser(context, prefs, e.id)) {
                        lutLibVersion++
                        refreshLutLib()
                        // 删除的是当前选中：摘选择 + 引擎旁路（回「无 LUT」）
                        if (lutId == e.id) clearCameraLut()
                    }
                },
                onClose = { lutOpen = false },
            )
        }

        // ── 一级悬浮窗：锚定屏幕右上、宽度随屏幕（浮于整机上层，点任意处收起）──
        if (quickOpen) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { quickOpen = false } },
            )
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = quickOpen,
            enter = FilmMotion.dropEnter,
            exit = FilmMotion.dropExit,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                .fillMaxWidth(),
        ) {
            QuickDropdown(
                aspect = aspect,
                focalStrip = focalStrip,
                onFocalStrip = { m ->
                    focalStrip = m
                    prefs.edit().putString("focal_strip", m).apply()
                    EngineBridge.nativeAppendLog(
                        EngineBridge.LEVEL_INFO, "app", "quick.focal_strip",
                        kv("mode" to m),
                    )
                },
                onAspect = { a ->
                    aspect = a
                    prefs.edit().putString("capture_aspect", a).apply()
                    EngineBridge.nativeAppendLog(
                        EngineBridge.LEVEL_INFO, "app", "quick.aspect",
                        kv("ratio" to a),
                    )
                    // 成片同步居中裁切（setCaptureAspect，与取景窗口一致）
                },
                gridOn = gridOn,
                aiCompositionOn = aiCompositionOn,
                onAiComposition = {
                    aiCompositionOn = !aiCompositionOn
                    prefs.edit().putBoolean("ai_composition", aiCompositionOn).apply()
                    EngineBridge.nativeAppendLog(
                        EngineBridge.LEVEL_INFO, "app", "quick.ai_composition",
                        kv("on" to aiCompositionOn),
                    )
                },
                onGrid = {
                    gridOn = !gridOn
                    prefs.edit().putBoolean("grid", gridOn).apply()
                    EngineBridge.nativeAppendLog(
                        EngineBridge.LEVEL_INFO, "app", "quick.grid",
                        "{\"on\":$gridOn}",
                    )
                },
                levelOn = levelOn,
                onLevel = {
                    levelOn = !levelOn
                    prefs.edit().putBoolean("level", levelOn).apply()
                    EngineBridge.nativeAppendLog(
                        EngineBridge.LEVEL_INFO, "app", "quick.level",
                        "{\"on\":$levelOn}",
                    )
                },
                zebraOn = zebraOn,
                onZebra = {
                    zebraOn = !zebraOn
                    prefs.edit().putBoolean("zebra", zebraOn).apply()
                    EngineBridge.nativeAppendLog(
                        EngineBridge.LEVEL_INFO, "app", "quick.zebra",
                        "{\"on\":$zebraOn}",
                    )
                },
                meteringMode = meteringMode,
                onMetering = { m ->
                    meteringMode = m
                    prefs.edit().putInt("metering_mode", m).apply()
                    controller.setMeteringMode(m)
                    EngineBridge.nativeAppendLog(
                        EngineBridge.LEVEL_INFO, "app", "quick.metering",
                        "{\"mode\":$m}",
                    )
                },
                onMoreSettings = {
                    quickOpen = false
                    onOpenSettings()
                },
            )
        }

        // ── ★ PS-6b：完整参数编辑页（全屏覆盖层，浮于 LUT sheet / 快捷菜单**之上**）──
        // 用**自绘覆盖层**而不是 M3 ModalBottomSheet：后者在真机上返回要按两次才关（项目已有裁决）。
        if (fullEditOpen) {
            CameraPresetFullEdit(
                // 编辑对象 = 当前生效那条（PS-6a 的入口从详情面板进 ⇒ 二者恒相同）
                preset = selectedPreset,
                overrides = paramOverrides,
                lutId = lutId,
                lutStrength = savedLutStrength,
                lutLoading = lutPending != null,
                capture = currentCapture,
                spectralDefaults = spectralDefaults,
                lutCats = lutCats,
                lutCatOf = lutCatOf,
                lutPreviews = lutPreviews,
                onPreview = { o -> previewCameraParams(o) },
                onOverrides = { paramOverrides = it },
                // 选 LUT 走既有两条链路：null = 清空（clearCameraLut），否则 lutPending（IO 解析 → setLut）
                onPickLut = { e -> if (e == null) clearCameraLut() else lutPending = e },
                onStrength = { v -> controller.setLutStrength(v) },
                onStrengthFinished = { v -> prefs.edit().putFloat("lut_strength", v).apply() },
                onSave = { p, o -> saveCameraFullEdit(p, o) },
                onClose = { fullEditOpen = false },
            )
        }
    }
}

/**
 * 按压缩放 + 波纹点击（规范：自绘可点元素一律用本修饰符，保证「按下有反应」）。
 * 仅供 @Composable 上下文使用。
 *
 * internal 而非 private：编辑器（E1-4）复用同一套按压反馈 —— 两处各写一份，手感必然走样。
 *
 * [enabled] 是 E2-10（编辑器专业面板）加的可选参数，**默认值 = 现行为**（可点）：
 * 编辑器顶栏的「完成 / 覆盖」在导出中或未就绪时要**真的禁用**（禁用态还带按下缩放 =
 * 用户以为点上了）。禁用时不注册任何手势，也就不可能有按压反馈。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.pressScale(
    pressedScale: Float = 0.92f,
    enabled: Boolean = true,
    onTap: () -> Unit,
    onLongTap: (() -> Unit)? = null,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val s = if (pressed && enabled) pressedScale else 1f
    return this
        .graphicsLayer {
            scaleX = s
            scaleY = s
        }
        .then(
            when {
                !enabled -> Modifier
                onLongTap == null -> Modifier.clickable(
                    interactionSource = interaction,
                    indication = ripple(bounded = false),
                    onClick = onTap,
                )
                else -> Modifier.combinedClickable(
                    interactionSource = interaction,
                    indication = ripple(bounded = false),
                    onClick = onTap,
                    onLongClick = onLongTap,
                )
            },
        )
}

/** 顶部快捷区图标钮：40dp 点击区，强调色=开启态 */
@Composable
private fun TopQuickIcon(icon: ImageVector, tint: Color, desc: String, onTap: () -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .pressScale(onTap = onTap, pressedScale = 0.85f),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = desc, tint = tint, modifier = Modifier.size(21.dp))
    }
}

/** 顶部快捷区文字钮（M 档）：40dp 点击区，强调色=开启态 */
@Composable
private fun TopQuickText(text: String, tint: Color, desc: String, onTap: () -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .pressScale(onTap = onTap, pressedScale = 0.85f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = tint,
            fontFamily = FilmTheme.Mono,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clearAndSetSemantics { contentDescription = desc },
        )
    }
}

private enum class TileState { AUTO, MANUAL, ACTIVE }

/** 底部控制瓦片：自动挡实时读数（次级色）、手动设定值（奶油白）、ACTIVE 强调色+下划线 */
@Composable
private fun ControlTile(value: String, label: String, state: TileState, onTap: () -> Unit) {
    val color = when (state) {
        TileState.AUTO -> FilmTheme.CreamDim
        TileState.MANUAL -> FilmTheme.Cream
        TileState.ACTIVE -> FilmTheme.Accent
    }
    Column(
        Modifier
            .width(50.dp)
            .pressScale(onTap = onTap, pressedScale = 0.9f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            value,
            color = color,
            fontSize = 12.sp,
            fontFamily = FilmTheme.Mono,
            maxLines = 1,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            label,
            color = color,
            fontSize = 9.sp,
            fontFamily = FilmTheme.Mono,
        )
        Spacer(Modifier.height(2.dp))
        Box(
            Modifier
                .size(width = 16.dp, height = 2.dp)
                .background(if (state == TileState.ACTIVE) FilmTheme.Accent else Color.Transparent),
        )
    }
}

/** 参数面板（单实例）：AF（MF 屈光度）/ EXP（SEC+ISO，共用 AE 组）/ EV / WB，统一 ParamRow 风格 */
@Composable
private fun ControlPanel(
    ctrl: String?,
    maxDiopter: Float,
    liveFocusD: Float,
    evLo: Float,
    evHi: Float,
    evStp: Float,
    mfOn: Boolean,
    mfDiopter: Float,
    onMfDrag: (Float) -> Unit,
    onMfAuto: () -> Unit,
    evAuto: Boolean,
    aeAuto: Boolean,
    wbAuto: Boolean,
    ev: Float,
    shutterV: Float,
    iso: Int,
    wbK: Int,
    liveNs: Long,
    liveIso: Int,
    liveK: Int,
    maxIso: Int,
    onEvDrag: (Float) -> Unit,
    onEvAuto: () -> Unit,
    onTvDrag: (Float) -> Unit,
    onIsoDrag: (Int) -> Unit,
    onAeAuto: () -> Unit,
    onWbDrag: (Int) -> Unit,
    onWbAuto: () -> Unit,
    secText: (Long) -> String,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(FilmTheme.Panel)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        when (ctrl) {
            "AF" -> {
                // 手动对焦：屈光度滑杆，刻度为对焦距离（HAL 上报 0 时控制器用 10D 试值）；
                // A=连续自动对焦，滑杆停在实测对焦距离（此前误显示 ∞ = 屈光度 0）
                val maxD = maxDiopter
                val d = if (mfOn) mfDiopter else liveFocusD.coerceAtLeast(0f)
                ParamRow(
                    label = "MF",
                    auto = !mfOn,
                    onAuto = onMfAuto,
                    value = if (mfOn || liveFocusD > 0.01f) fmtDist(d) else "AUTO",
                    fraction = (d / maxD).coerceIn(0f, 1f),
                    ticks = ticksDiopter(maxD),
                    onFraction = onMfDrag,
                )
            }
            "EXP" -> {
                // A 时滑杆停在实测值并跟随测光；拖动即进手动
                val curNs = if (aeAuto) {
                    if (liveNs > 0) liveNs else 10_000_000L
                } else {
                    10f.pow(5f + 4f * shutterV).roundToLong()
                }.coerceIn(100_000L, 1_000_000_000L)
                val tvF = ((log10(curNs.toFloat()) - 5f) / 4f).coerceIn(0f, 1f)
                ParamRow(
                    label = "SEC",
                    auto = aeAuto,
                    onAuto = onAeAuto,
                    value = secText(curNs),
                    fraction = tvF,
                    ticks = ticksTv,
                    onFraction = onTvDrag,
                )
                Spacer(Modifier.height(2.dp))
                val curIso = if (aeAuto) liveIso.coerceIn(100, maxIso) else iso
                val lnMax = ln(maxIso / 100f)
                val isoF = if (lnMax > 0f && curIso >= 100) (ln(curIso / 100f) / lnMax).coerceIn(0f, 1f) else 0f
                ParamRow(
                    label = "ISO",
                    auto = aeAuto,
                    onAuto = onAeAuto,
                    value = "$curIso",
                    fraction = isoF,
                    ticks = ticksIso(maxIso),
                    // 刻度比例 → ISO 值（对数反演），此前误把比例直接取整导致 ISO 无法拖动
                    onFraction = { f ->
                        val v = if (lnMax > 0f) {
                            (100f * exp(f * lnMax)).roundToInt().coerceIn(100, maxIso)
                        } else {
                            100
                        }
                        onIsoDrag(v)
                    },
                )
            }
            "EV" -> {
                // 范围/步进取自 HAL 实际能力（此前写死 ±4，部分设备负补偿无效）
                val span = (evHi - evLo).coerceAtLeast(0.5f)
                val f = ((ev - evLo) / span).coerceIn(0f, 1f)
                ParamRow(
                    label = "EV",
                    auto = evAuto,
                    onAuto = onEvAuto,
                    value = (if (ev >= 0f) "+" else "") + "%.1f".format(ev),
                    fraction = f,
                    ticks = evTicks(evLo, evHi),
                    onFraction = { fr ->
                        val raw = evLo + fr * span
                        onEvDrag((raw / evStp).roundToInt() * evStp)
                    },
                )
            }
            "WB" -> {
                val curK = if (wbAuto) (if (liveK > 0) liveK else 5000) else wbK
                val f = ((curK - 2500f) / 5000f).coerceIn(0f, 1f)
                ParamRow(
                    label = "WB",
                    auto = wbAuto,
                    onAuto = onWbAuto,
                    value = "${curK}K",
                    fraction = f,
                    ticks = ticksWb,
                    // 刻度比例 → K 值（此前误把比例直接取整导致 WB 无法拖动）
                    onFraction = { f -> onWbDrag((2500f + 5000f * f).roundToInt()) },
                )
            }
        }
    }
}

/** 一行参数：A 片 + 标签 + 自适应刻度滑条 + 值（统一 EV 行风格） */
@Composable
private fun ParamRow(
    label: String,
    auto: Boolean,
    onAuto: () -> Unit,
    value: String,
    fraction: Float,
    ticks: List<Pair<Float, String>>,
    onFraction: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        AChip(active = auto, onTap = onAuto)
        Spacer(Modifier.width(8.dp))
        Text(
            label,
            color = FilmTheme.Accent,
            fontSize = 11.sp,
            fontFamily = FilmTheme.Mono,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(32.dp),
        )
        TickSlider(fraction, ticks, onFraction, Modifier.weight(1f))
        Text(
            value,
            color = FilmTheme.Cream,
            fontSize = 11.sp,
            fontFamily = FilmTheme.Mono,
            textAlign = TextAlign.End,
            modifier = Modifier.width(52.dp),
        )
    }
}

/** A(自动)片：激活=强调色底深字；手动态描边灰，点按回自动 */
@Composable
private fun AChip(active: Boolean, onTap: () -> Unit) {
    Box(
        Modifier
            .size(30.dp)
            .pressScale(onTap = onTap, pressedScale = 0.85f)
            .clip(CircleShape)
            .background(if (active) FilmTheme.Accent else Color.Transparent)
            .border(1.dp, if (active) FilmTheme.Accent else FilmTheme.ChipBorder, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "A",
            color = if (active) FilmTheme.OnAccent else FilmTheme.CreamDim,
            fontSize = 13.sp,
            fontFamily = FilmTheme.Mono,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * 刻度滑条：活动轨/刻度线用强调色，刻度标签随参数传入（自适应刻度）。
 * 非拖动变化（点 A 回自动、测光实时移动）经 260ms 线性过渡，拖动即时跟手。
 */
@Composable
private fun TickSlider(
    fraction: Float,
    ticks: List<Pair<Float, String>>,
    onFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    var dragging by remember { mutableStateOf(false) }
    val animF by animateFloatAsState(
        targetValue = fraction,
        animationSpec = if (dragging) snap() else tween(durationMillis = 260, easing = LinearEasing),
        label = "tickFraction",
    )
    Canvas(
        modifier
            .height(46.dp)
            .pointerInput(Unit) {
                detectTapGestures { off ->
                    onFraction((off.x / size.width).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, _ ->
                    change.consume()
                    onFraction((change.position.x / size.width).coerceIn(0f, 1f))
                }
            },
    ) {
        val w = size.width
        val trackY = size.height * 0.32f
        val stroke = 3.dp.toPx()
        drawLine(FilmTheme.ChipBorder, Offset(0f, trackY), Offset(w, trackY), stroke, StrokeCap.Round)
        if (animF > 0f) {
            drawLine(
                FilmTheme.Accent,
                Offset(0f, trackY),
                Offset(animF * w, trackY),
                stroke,
                StrokeCap.Round,
            )
        }
        ticks.forEach { (f, label) ->
            drawLine(
                FilmTheme.Accent.copy(alpha = 0.7f),
                Offset(f * w, trackY - 5.dp.toPx()),
                Offset(f * w, trackY + 5.dp.toPx()),
                1.5.dp.toPx(),
            )
            val tr = measurer.measure(
                label,
                TextStyle(fontSize = 9.sp, color = FilmTheme.CreamDim, fontFamily = FilmTheme.Mono),
            )
            val x = (f * w - tr.size.width / 2f).coerceIn(0f, w - tr.size.width)
            drawText(tr, topLeft = Offset(x, trackY + 6.dp.toPx()))
        }
        drawRoundRect(
            FilmTheme.Cream,
            topLeft = Offset(animF * w - 3.dp.toPx(), trackY - 10.dp.toPx()),
            size = Size(6.dp.toPx(), 20.dp.toPx()),
            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
        )
    }
}

/** EV 刻度：范围随 HAL 实际能力（5 个等分点） */
private fun evTicks(lo: Float, hi: Float): List<Pair<Float, String>> =
    listOf(0f, 0.25f, 0.5f, 0.75f, 1f).map { f ->
        val v = lo + f * (hi - lo)
        f to ((if (v >= 0f) "+" else "") + "%.1f".format(v))
    }

private val ticksTv = listOf(
    0.25f to "1/1000",
    0.4f to "1/250",
    0.555f to "1/60",
    0.706f to "1/15",
    0.85f to "1/4",
    1f to "1S",
)

private val ticksWb = listOf(0.1f to "3000K", 0.5f to "5000K", 0.9f to "7000K")

/** 屈光度 → 对焦距离显示（∞ / 米 / 厘米） */
private fun fmtDist(diopter: Float): String =
    if (diopter <= 0.01f) "∞"
    else {
        val cm = 100f / diopter
        if (cm >= 100f) "%.1fm".format(cm / 100f) else "%.0fcm".format(cm)
    }

private fun ticksDiopter(maxD: Float): List<Pair<Float, String>> =
    listOf(0f, 0.25f, 0.5f, 0.75f, 1f).map { f -> f to fmtDist(f * maxD) }

/** ISO 刻度：对数（相机 ISO 感光度按档位），端点对齐实际量程 */
private fun ticksIso(maxIso: Int): List<Pair<Float, String>> {
    val stops = listOf(100, 200, 400, 800, 1600, 3200, 6400, 12800).filter { it <= maxIso }
        .toMutableList()
    if (stops.isEmpty()) return listOf(0f to "100", 1f to "$maxIso")
    if (stops.last() != maxIso) stops.add(maxIso)
    val lnMax = ln(maxIso / 100f)
    if (lnMax <= 0f) return listOf(0f to "100", 1f to "$maxIso")
    return stops.map { v -> (ln(v / 100f) / lnMax).coerceIn(0f, 1f) to "$v" }
}

/**
 * LUT / 预设选择页（M4）：底部弹出，参考专业相机 App 的「分类 pill + 横向卡片」布局。
 * 面板外点击关闭由整机层的拦截层负责；这里只管内容与交互。
 * 选中项**不自动收起**面板 —— 便于连续切换、当场比较风格。
 *
 * P-2a：「预设」tab 的数据源 = [BuiltinPresets.forCamera]（用户预设在前 + 内置三条在后；与查看页
 * 「胶片」/ 编辑器「预设」**同一套**，P-2c 起三处都走这一个入口）。选中态按 **id** 判定
 * （不是索引 —— 列表会被用户在编辑器里增删，索引不稳定）。
 *
 * ★ **PS-2a（用户方向纠正）**：「预设」tab 的内容**整块**由 [presetTab] 提供 ——
 * 预设的**管理**（新增 / 编辑 / 删除 / 看配置）归拍照界面，实现全在 `CameraPresetPanel.kt`。
 * 本函数只负责"哪个 tab 显示什么"，不认识预设的数据结构（宿主与功能解耦：
 * LUT tab 的筛选 / 导入 / 强度一个字没动）。
 */
/**
 * ★ PS-8：**系统返回键该关哪一层**（纯函数 —— UI 与单测读同一份判据，优先级不会两处漂移）。
 *
 * 顺序 = 视觉层次（**最上层先关**）：完整参数页 → 快捷菜单 → LUT / 预设面板。
 * 都没开 ⇒ `null` ⇒ **不拦返回**（面板没开时返回键仍是"退出 app"，一位不改）。
 */
internal enum class CameraBackTarget { FULL_EDIT, QUICK_MENU, LUT_SHEET }

/** [CameraBackTarget] 的判据（唯一实现：`CameraScreen` 的 `BackHandler` 与单测都读它）。 */
internal fun cameraBackTarget(
    fullEditOpen: Boolean,
    quickOpen: Boolean,
    lutOpen: Boolean,
): CameraBackTarget? = when {
    fullEditOpen -> CameraBackTarget.FULL_EDIT
    quickOpen -> CameraBackTarget.QUICK_MENU
    lutOpen -> CameraBackTarget.LUT_SHEET
    else -> null
}

@Composable
private fun LutSheet(
    tab: Int,
    onTab: (Int) -> Unit,
    selectedPreset: EditorPreset,
    /** ★ PS-2a：「预设」tab 的全部内容（`CameraPresetTab(...)` 的调用点） */
    presetTab: @Composable () -> Unit,
    lutId: String?,
    lutStrength: Float,
    previews: Map<String, Bitmap>,
    cats: List<String>,
    catOf: Map<String, String>,
    filter: String?,
    onFilter: (String?) -> Unit,
    customCats: List<String>,
    onNewCat: (String) -> Unit,
    onDelCat: (String) -> Unit,
    onMoveCat: (LutLibrary.Entry, String) -> Unit,
    onRenameCat: (String, String) -> Unit,
    onStrength: (Float) -> Unit,
    onStrengthFinished: (Float) -> Unit,
    onPickLut: (LutLibrary.Entry?) -> Unit,
    onImport: () -> Unit,
    onExport: (LutLibrary.Entry, Boolean) -> Unit,
    onDeleteLut: (LutLibrary.Entry) -> Unit,
    categorize: LutLibrary.Entry?,
    onCategorizeHandled: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var catNewOpen by remember { mutableStateOf(false) }
    var catNewTarget by remember { mutableStateOf<LutLibrary.Entry?>(null) } // 新建分类后归入的 LUT
    var catMove by remember { mutableStateOf<LutLibrary.Entry?>(null) }
    var catDel by remember { mutableStateOf<String?>(null) } // 待确认删除的分类名
    var catEdit by remember { mutableStateOf<String?>(null) } // 待重命名的自定义分类
    var lutDel by remember { mutableStateOf<LutLibrary.Entry?>(null) } // 待确认删除的用户 LUT
    // 导入成功 → 自动弹归类弹窗（父层置 categorize，处理完回执清掉）
    LaunchedEffect(categorize) {
        categorize?.let { catMove = it; onCategorizeHandled() }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
            // ★ PS-7：**不透明底**（用户 2026-10-12 真机截图："面板背景半透明 ⇒ 取景界面的拍摄
            // 参数行透过来"，`1/60 1539 29cm 290`、`EV Tv ISO AF WB` 与预设内容混叠）。
            // 面板只占下半屏，上方取景区不受影响 ⇒「实时效果」仍看得见画面。
            .background(FilmTheme.PanelSolid)
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
    ) {
        // 顶行：当前选中名（左）+ 收起（右）
        // ★ PS-9：**预设 tab 不再重复预设名** —— 用户 2026-10-12 真机截图指出"顶部一个
        // 「徕卡一瞬」，详情里又一个「徕卡一瞬」"（标题重复）。预设名由一级页那一行
        // **18sp 衬线半粗**承担（信息层次的第一段），这里只留页签身份；
        // LUT tab 保持原样（它的名字没有第二个落点，去掉就没人说了）。
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (tab == 0) {
                    LutLibrary.byId(context, lutId)?.label ?: "无 LUT"
                } else {
                    "预设"
                },
                color = FilmTheme.Cream,
                fontSize = 20.sp,
                fontFamily = FilmTheme.Serif,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Text(
                "收起",
                color = FilmTheme.CreamDim,
                fontSize = 12.sp,
                fontFamily = FilmTheme.Mono,
                modifier = Modifier
                    .pressScale(onTap = onClose)
                    .padding(6.dp),
            )
        }
        // 分类
        // ★ PS-9：标题行与 tab 行之间 8dp → 12dp（用户截图里这一处也挤在一起；只动间距，不加装饰）
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 12.dp),
        ) {
            SheetPill("LUT", selected = tab == 0) { onTab(0) }
            SheetPill("预设", selected = tab == 1) { onTab(1) }
        }
        // 分类筛选（M4-3）：默认品牌；长按卡片改归属，＋ 新建分类
        if (tab == 0) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                item { SheetPill("全部", selected = filter == null) { onFilter(null) } }
                items(cats) { c ->
                    // 长按自定义分类弹「重命名 / 删除」（内置品牌分类不可改，长按无动作）
                    val edit: (() -> Unit)? = if (c in customCats) ({ catEdit = c }) else null
                    SheetPill(c, selected = filter == c, onTap = { onFilter(c) }, onLongTap = edit)
                }
                item { SheetPill("＋", selected = false) { catNewOpen = true } }
                // 用户 LUT 导入（M4 §6.2）：SAF 选 .cube / Hald PNG，内容嗅探把关
                item { SheetPill("导入", selected = false) { onImport() } }
            }
        }
        // 强度（仅 LUT 分类且已选中时）：拖到 0 = 旁路，用于在风格与噪声之间权衡。
        // [StrengthRow] 内部持有拖动 state —— 拖动每帧只重组这一行，不再拖动整个面板
        //（v0.10.96 修"读数断档 99→103"：此前强度是 LutSheet 参数，每帧全面板重组，
        // 手势丢帧使 onValueChange 采样断档）。
        if (tab == 0 && lutId != null) {
            StrengthRow(
                initial = lutStrength,
                onCommit = onStrength,
                onFinished = onStrengthFinished,
            )
        }
        // 横向卡片
        if (tab == 0) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(top = 10.dp),
            ) {
                item {
                    LutCard(label = "无", selected = lutId == null, preview = null) { onPickLut(null) }
                }
                items(LutLibrary.entries(context).filter { filter == null || catOf[it.id] == filter }) { e ->
                    LutCard(
                        label = e.label,
                        selected = lutId == e.id,
                        preview = previews[e.id],
                        onLongTap = { catMove = e },
                    ) { onPickLut(e) }
                }
            }
        } else {
            // ★ PS-2a：预设 tab = **管理场所**（列表 / 「+ 新建预设」/ 每行「⋯」菜单 / 编辑面板），
            // 全部实现在 `CameraPresetPanel.kt` 的 [CameraPresetTab]。本函数不认识预设的数据结构。
            presetTab()
        }
    }
    if (catNewOpen) {
        var name by remember { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { catNewOpen = false },
            shape = RoundedCornerShape(18.dp),
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        if (name.isNotBlank()) {
                            onNewCat(name)
                            // 「新建分类并归入」（导入归类弹窗入口）：建完直接把目标 LUT 归进去
                            catNewTarget?.let { onMoveCat(it, name.trim()) }
                        }
                        catNewTarget = null
                        catNewOpen = false
                    },
                ) { Text("新建", color = FilmTheme.Accent, fontFamily = FilmTheme.Mono) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { catNewOpen = false }) {
                    Text("取消", color = FilmTheme.CreamDim, fontFamily = FilmTheme.Mono)
                }
            },
            title = { Text("新建分类", color = FilmTheme.Cream, fontFamily = FilmTheme.Serif) },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    placeholder = { Text("分类名", color = FilmTheme.CreamDim, fontFamily = FilmTheme.Serif) },
                    colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                        focusedTextColor = FilmTheme.Cream,
                        unfocusedTextColor = FilmTheme.Cream,
                        cursorColor = FilmTheme.Accent,
                        focusedBorderColor = FilmTheme.Accent,
                        unfocusedBorderColor = FilmTheme.ChipBorder,
                        focusedContainerColor = FilmTheme.ChipBg,
                        unfocusedContainerColor = FilmTheme.ChipBg,
                    ),
                )
            },
        )
    }
    catMove?.let { e ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { catMove = null },
            shape = RoundedCornerShape(18.dp),
            confirmButton = {},
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { catMove = null }) {
                    Text("取消", color = FilmTheme.CreamDim, fontFamily = FilmTheme.Mono)
                }
            },
            title = { Text("「${e.label}」归入分类", color = FilmTheme.Cream, fontFamily = FilmTheme.Serif) },
            text = {
                Column {
                    cats.forEach { c ->
                        val cur = catOf[e.id] == c
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (cur) "$c  ✓" else c,
                                color = if (cur) FilmTheme.Accent else FilmTheme.Cream,
                                fontSize = 15.sp,
                                fontFamily = FilmTheme.Serif,
                                modifier = Modifier
                                    .weight(1f)
                                    .pressScale(onTap = { onMoveCat(e, c); catMove = null })
                                    .padding(vertical = 10.dp),
                            )
                            // 只有用户新建的分类可删；资产内置的品牌分类不允许删
                            if (c in customCats) {
                                Text(
                                    "删除",
                                    color = FilmTheme.CreamDim,
                                    fontSize = 12.sp,
                                    fontFamily = FilmTheme.Mono,
                                    modifier = Modifier
                                        .pressScale(onTap = { catDel = c })
                                        .padding(8.dp),
                                )
                            }
                        }
                    }
                    // 新建分类并直接归入（导入归类的第 4 个选项，也是任意卡片的快捷建类）
                    Text(
                        "＋ 新建分类并归入",
                        color = FilmTheme.CreamDim,
                        fontSize = 14.sp,
                        fontFamily = FilmTheme.Mono,
                        modifier = Modifier
                            .pressScale(onTap = { catNewTarget = e; catNewOpen = true; catMove = null })
                            .padding(vertical = 10.dp),
                    )
                    // 用户 LUT（M4 §6.2）：导出 .cube / 导出 Hald PNG / 删除 ——
                    // 内置资产不可删（只读交付），也不需要导出（用户拿得到原版 .cube）
                    if (e.user) {
                        Text(
                            "导出 .cube",
                            color = FilmTheme.Cream,
                            fontSize = 15.sp,
                            fontFamily = FilmTheme.Serif,
                            modifier = Modifier
                                .pressScale(onTap = { onExport(e, false); catMove = null })
                                .padding(vertical = 10.dp),
                        )
                        Text(
                            "导出 Hald PNG",
                            color = FilmTheme.Cream,
                            fontSize = 15.sp,
                            fontFamily = FilmTheme.Serif,
                            modifier = Modifier
                                .pressScale(onTap = { onExport(e, true); catMove = null })
                                .padding(vertical = 10.dp),
                        )
                        Text(
                            "删除此 LUT",
                            color = FilmTheme.Accent,
                            fontSize = 15.sp,
                            fontFamily = FilmTheme.Serif,
                            modifier = Modifier
                                .pressScale(onTap = { lutDel = e; catMove = null })
                                .padding(vertical = 10.dp),
                        )
                    }
                }
            },
        )
    }
    // 删除用户 LUT 二次确认：不可逆（存档文件一并删除，选中它的会话回「无 LUT」）
    lutDel?.let { e ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { lutDel = null },
            shape = RoundedCornerShape(18.dp),
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = { onDeleteLut(e); lutDel = null },
                ) { Text("删除", color = FilmTheme.Accent, fontFamily = FilmTheme.Mono) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { lutDel = null }) {
                    Text("取消", color = FilmTheme.CreamDim, fontFamily = FilmTheme.Mono)
                }
            },
            title = { Text("删除 LUT", color = FilmTheme.Cream, fontFamily = FilmTheme.Serif) },
            text = {
                Text(
                    "「${e.label}」将从库中删除（含导入的原文件），正在使用它会回到「无 LUT」。",
                    color = FilmTheme.CreamDim,
                    fontSize = 14.sp,
                    fontFamily = FilmTheme.Serif,
                )
            },
        )
    }
    // 自定义分类重命名（v0.10.96）：长按分类弹此窗，顺带保留删除入口；内置品牌分类不可改
    catEdit?.let { c ->
        var newName by remember(c) { mutableStateOf(c) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { catEdit = null },
            shape = RoundedCornerShape(18.dp),
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = { onRenameCat(c, newName); catEdit = null },
                ) { Text("重命名", color = FilmTheme.Accent, fontFamily = FilmTheme.Mono) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { catEdit = null }) {
                    Text("取消", color = FilmTheme.CreamDim, fontFamily = FilmTheme.Mono)
                }
            },
            title = { Text("分类「$c」", color = FilmTheme.Cream, fontFamily = FilmTheme.Serif) },
            text = {
                Column {
                    androidx.compose.material3.OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        label = { Text("分类名", color = FilmTheme.CreamDim, fontFamily = FilmTheme.Serif) },
                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedTextColor = FilmTheme.Cream,
                            unfocusedTextColor = FilmTheme.Cream,
                            cursorColor = FilmTheme.Accent,
                            focusedBorderColor = FilmTheme.Accent,
                            unfocusedBorderColor = FilmTheme.ChipBorder,
                            focusedContainerColor = FilmTheme.ChipBg,
                            unfocusedContainerColor = FilmTheme.ChipBg,
                        ),
                    )
                    Text(
                        "删除此分类",
                        color = FilmTheme.Accent,
                        fontSize = 14.sp,
                        fontFamily = FilmTheme.Mono,
                        modifier = Modifier
                            .pressScale(onTap = { catDel = c; catEdit = null })
                            .padding(top = 12.dp),
                    )
                }
            },
        )
    }
    // 删除分类二次确认：不可逆的动作必须确认（LUT 归属会回默认，但分类本身消失）
    catDel?.let { c ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { catDel = null },
            shape = RoundedCornerShape(18.dp),
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = { onDelCat(c); catDel = null },
                ) { Text("删除", color = FilmTheme.Accent, fontFamily = FilmTheme.Mono) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { catDel = null }) {
                    Text("取消", color = FilmTheme.CreamDim, fontFamily = FilmTheme.Mono)
                }
            },
            title = { Text("删除分类", color = FilmTheme.Cream, fontFamily = FilmTheme.Serif) },
            text = {
                Text(
                    "「$c」将被删除，归入它的 LUT 会回到默认分类（LUT 本身不受影响）。",
                    color = FilmTheme.CreamDim,
                    fontSize = 14.sp,
                    fontFamily = FilmTheme.Serif,
                )
            },
        )
    }
}

/**
 * 相对拖动滑杆（v0.10.98）：替换 M3 Slider —— 后者**按下即 snap 到手指位置**，
 * 用户在拇指附近"按住继续微调"时，指腹落点偏向目标方向几 dp，值直接跳 +3~5%
 *（真机日志实锤：state 收到 1.051，即用户报的"99 下一个值直接跳 103"）。
 * 相对模式 = 按下不改值、拖动按增量累加（专业相机 App 的标准交互），从机制上
 * 根除按下跳变；跨手势仍按最新值定位（rememberUpdatedState 回流）。
 * 视觉与原 M3 Slider 一致：ChipBorder 轨道 + Accent 已作用段 + Cream thumb。
 *
 * E2-10（编辑器专业面板）：private → internal，并加了四个**带默认值**的可选参数
 * （[rowHeight] / [ticks] / [midFraction] / [barThumb]）—— 默认值就是上面这段现行为，
 * 所以拍摄页与其余调用点**一个字符都不用改**，观感与手感零变化。编辑器用它们拿到
 * "满宽 + 密集刻度 + 中点标记 + 竖条拇指"的调色台形态（ADR-14 三条关键修正的落点）。
 */
@Composable
internal fun RelativeSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
    range: ClosedFloatingPointRange<Float> = 0f..1.5f,
    /** 行高（触摸热区）：拍摄页 32dp；编辑器 44dp（研究 §3.3.1 的滑杆行规格） */
    rowHeight: Dp = 32.dp,
    /** 密集刻度：等距细竖线（11dp 间距 / 1dp 宽 / 6dp 高，PC `manual_knob_dash_*` 的密度感） */
    ticks: Boolean = false,
    /**
     * 基准值（"不变点"）在滑杆上的位置（0..1）：非空时画中点标记，且已作用段**从基准画到拇指**
     * （不是从最左端 —— 曝光/对比度的"不变点"两侧是增减两个方向）。null = 现行为（从最左）。
     * 位置由纯函数 `pivotFraction` 算好传进来，本组件不认识 range 与基准值的关系。
     */
    midFraction: Float? = null,
    /** 拇指形态：false = 20dp 圆点（现行为）；true = 3dp × 20dp 竖条（调色台语言） */
    barThumb: Boolean = false,
) {
    val span = range.endInclusive - range.start
    val fraction = ((value - range.start) / span).coerceIn(0f, 1f)
    var widthPx by remember { mutableStateOf(1f) }
    val currentValue by rememberUpdatedState(value)
    val onChange by rememberUpdatedState(onValueChange)
    val onEnd by rememberUpdatedState(onDragEnd)
    val density = LocalDensity.current
    val thumbPx = with(density) { (if (barThumb) 3.dp else 20.dp).toPx() }
    Box(
        modifier
            .height(rowHeight)
            .onSizeChanged { widthPx = it.width.toFloat() }
            .pointerInput(range) {
                // v0.10.98b：手写 awaitPointerEvent 循环 —— drag() 原语的事件过滤
                // 语义不可控（真机 0.10.98a 实测拖不动），每个 move 自己读自己消费，
                // delta 用 IgnoreConsumed 变体（即便有别的 handler 抢消费也不丢位移）
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()  // 按下不改值 —— 相对模式的核心
                    var v = currentValue  // 手势内局部累加（不依赖重组回流）
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || change.changedToUpIgnoreConsumed()) break
                        val delta = change.positionChangeIgnoreConsumed().x
                        if (delta != 0f) {
                            v = (v + delta / widthPx * span)
                                .coerceIn(range.start, range.endInclusive)
                            onChange(v)
                        }
                        change.consume()
                    }
                    onEnd()
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        // 轨道层：密集刻度（可选）+ 全宽 inactive 轨道 + 已作用段（可选从基准起）
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(if (ticks || midFraction != null) 20.dp else 4.dp),
        ) {
            val cy = size.height / 2f
            val th = 4.dp.toPx()
            if (ticks) {
                val gap = 11.dp.toPx()
                val lw = 1.dp.toPx()
                val lh = 6.dp.toPx()
                val tickColor = FilmTheme.CreamDim.copy(alpha = 0.22f)
                var x = lw / 2f
                while (x < size.width) {
                    drawLine(tickColor, Offset(x, cy - lh / 2f), Offset(x, cy + lh / 2f), lw)
                    x += gap
                }
            }
            val r = CornerRadius(th / 2f)
            drawRoundRect(
                color = FilmTheme.ChipBorder,
                topLeft = Offset(0f, cy - th / 2f),
                size = Size(size.width, th),
                cornerRadius = r,
            )
            val from = midFraction?.coerceIn(0f, 1f) ?: 0f
            val a = minOf(from, fraction)
            val b = maxOf(from, fraction)
            if ((b - a) * size.width > 0.5f) {
                drawRoundRect(
                    color = FilmTheme.Accent,
                    topLeft = Offset(a * size.width, cy - th / 2f),
                    size = Size((b - a) * size.width, th),
                    cornerRadius = r,
                )
            }
            // 中点标记（E2-10）：2dp × 12dp —— 比刻度线长，一眼看到"不变点"
            midFraction?.coerceIn(0f, 1f)?.let { f ->
                val mw = 2.dp.toPx()
                val mh = 12.dp.toPx()
                drawLine(
                    FilmTheme.CreamDim,
                    Offset(f * size.width, cy - mh / 2f),
                    Offset(f * size.width, cy + mh / 2f),
                    mw,
                )
            }
        }
        // thumb：随 fraction 平移（offset lambda 用 px，留 inset 防出界）
        if (barThumb) {
            Box(
                Modifier
                    .offset { IntOffset(((widthPx - thumbPx) * fraction).roundToInt(), 0) }
                    .size(width = 3.dp, height = 20.dp)
                    .background(FilmTheme.Cream, RoundedCornerShape(1.5.dp)),
            )
        } else {
            Box(
                Modifier
                    .offset { IntOffset(((widthPx - thumbPx) * fraction).roundToInt(), 0) }
                    .size(20.dp)
                    .background(FilmTheme.Cream, CircleShape),
            )
        }
    }
}

/**
 * LUT 强度行（v0.10.96 抽出）：拖动 state 留在本 Composable 内部，拖动每帧只重组
 * 这一行。[initial] 只在面板打开时读一次 prefs。
 *
 * v0.10.97：拖动中不写 SharedPrefs（onCommit 走 controller.setLutStrength 直通
 * 引擎），prefs 只在拖动结束写一次；拖动回调带节流诊断日志。
 * v0.10.98：滑杆换 RelativeSlider —— 日志实锤 state 收到 1.051（用户停在 99 附近
 * 重新按住拇指微调时被 M3 的按下 snap 跳走），相对拖动从机制上根除该跳变。
 * （v0.10.99b 验收通过后移除拖动诊断日志。）
 *
 * [label] / [range] 是 E2-1（编辑器暗角滑杆）加的可选参数，**默认值就是拍摄页现行为**
 *（"强度" / 0..1.5 = 显示 0..150%），所以拍摄页调用点一个字符都不用改。编辑器复用同一行
 * 组件而不是另写一套 —— 两套滑杆的相对拖动手感（无按下跳变）必然走样。
 * 注意 [range] 只是量程：显示值恒为 `v * 100%`，v = 1.0 即 "100%"。
 *
 * [format] 是 E2-7（局部调整「角度」滑杆）加的可选读数格式化，**默认值就是百分比**
 *（拍摄页与其余全部调用点一个字符都不用改）。角度用百分比没有意义（"方向 50%"读不出
 * 是横还是竖），所以那一行传 `v -> "90°"`。量程与槽位换算仍由调用方的纯函数负责。
 */
@Composable
internal fun StrengthRow(
    initial: Float,
    onCommit: (Float) -> Unit,
    onFinished: (Float) -> Unit,
    label: String = "强度",
    range: ClosedFloatingPointRange<Float> = 0f..1.5f,
    format: (Float) -> String = { v -> "${(v * 100).roundToInt()}%" },
) {
    var v by remember { mutableFloatStateOf(initial) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 6.dp),
    ) {
        Text(
            label,
            color = FilmTheme.CreamDim,
            fontSize = 11.sp,
            fontFamily = FilmTheme.Mono,
        )
        RelativeSlider(
            value = v,
            onValueChange = { nv ->
                v = nv
                onCommit(nv)
            },
            onDragEnd = { onFinished(v) },
            range = range,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
        )
        Text(
            format(v),
            color = FilmTheme.Accent,
            fontSize = 12.sp,
            fontFamily = FilmTheme.Mono,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * 分类 pill（LUT / 预设）：选中 = 琥珀描边 + 琥珀字。
 * v0.11.4（E2-7）：private → internal —— 编辑器「局部」组的模式选择（关/径向/线性）复用
 * 同一形态，不另写一套（两个页面的 pill 观感必须一致）。
 */
@Composable
internal fun SheetPill(
    label: String,
    selected: Boolean,
    onLongTap: (() -> Unit)? = null,
    onTap: () -> Unit,
) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .border(
                if (selected) 1.5.dp else 1.dp,
                if (selected) FilmTheme.Accent else FilmTheme.ChipBorder,
                RoundedCornerShape(50),
            )
            .pressScale(onTap = onTap, onLongTap = onLongTap)
            .padding(horizontal = 16.dp, vertical = 7.dp),
    ) {
        Text(
            label,
            color = if (selected) FilmTheme.Accent else FilmTheme.Cream,
            fontSize = 13.sp,
            fontFamily = FilmTheme.Mono,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

/**
 * 选择卡片：LUT 显示「固定测试图 × 该 LUT」的预览图（一次性生成并缓存，见 LutPreview）；
 * 无图时显示名称。
 *
 * internal 而非 private：编辑器（E1-4）复用同一张卡片 —— 选中态/尺寸两处各写一份必然不一致。
 *
 * @param sub 名称下的第二行小字（P-2a 的预设卡片用它显示「分组 · LUT」，见
 *   `CameraPresetApply.kt` 的 `presetSubtitle`；★ PS-2a 起拍照界面的预设列表改用整行布局，
 *   本参数只剩 LUT 卡片在用）。
 *   `null` = 不占一行（LUT 卡片与没有分组/LUT 的预设卡片因此保持原有高度）。
 *   宽度钉在卡片宽度（76dp）并省略号截断 —— 否则长分组名会把卡片撑宽、与相邻卡片不齐。
 */
@Composable
internal fun LutCard(
    label: String,
    selected: Boolean,
    preview: Bitmap?,
    sub: String? = null,
    onLongTap: (() -> Unit)? = null,
    onTap: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(76.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(FilmTheme.Body)
                .border(
                    if (selected) 2.dp else 1.dp,
                    if (selected) FilmTheme.Accent else FilmTheme.ChipBorder,
                    RoundedCornerShape(14.dp),
                )
                .pressScale(onTap = onTap, onLongTap = onLongTap),
        ) {
            if (preview != null) {
                Image(
                    bitmap = preview.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(label, color = FilmTheme.CreamDim, fontSize = 13.sp, fontFamily = FilmTheme.Serif)
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            label,
            color = if (selected) FilmTheme.Accent else FilmTheme.Cream,
            fontSize = 11.sp,
            fontFamily = FilmTheme.Serif,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
        if (sub != null) {
            Text(
                sub,
                color = FilmTheme.CreamDim,
                fontSize = 9.sp,
                fontFamily = FilmTheme.Mono,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(76.dp),
            )
        }
    }
}

/** 一级悬浮窗（菜单）：宽度随屏幕；画幅选项（后续在此区继续加拍摄功能入口）+ 更多设置 */
@Composable
private fun QuickDropdown(
    aspect: String,
    focalStrip: String,
    onFocalStrip: (String) -> Unit,
    onAspect: (String) -> Unit,
    gridOn: Boolean,
    aiCompositionOn: Boolean,
    onAiComposition: () -> Unit,
    onGrid: () -> Unit,
    levelOn: Boolean,
    onLevel: () -> Unit,
    zebraOn: Boolean,
    onZebra: () -> Unit,
    meteringMode: Int,
    onMetering: (Int) -> Unit,
    onMoreSettings: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(FilmTheme.Panel)
            .padding(vertical = 10.dp),
    ) {
        // 3 列开关格（v0.6.8）：原来单列一行一个开关，宽度利用率太低
        Column(Modifier.padding(horizontal = 12.dp)) {
            QuickSectionLabel("画幅")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("4:3", "16:9", "XPAN").forEach { a ->
                    QuickTile(a, on = aspect == a) { onAspect(a) }
                }
            }
            Spacer(Modifier.height(12.dp))
            QuickSectionLabel("构图辅助")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QuickTile("AI 构图", on = aiCompositionOn, onTap = onAiComposition)
                QuickTile("三分线", on = gridOn, onTap = onGrid)
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QuickTile("水平仪", on = levelOn, onTap = onLevel)
                QuickTile("斑马纹", on = zebraOn, onTap = onZebra)
            }
            Spacer(Modifier.height(12.dp))
            QuickSectionLabel("测光")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QuickTile("系统", on = meteringMode == 0) { onMetering(0) }
                QuickTile("点测", on = meteringMode == 1) { onMetering(1) }
                QuickTile("高光", on = meteringMode == 2) { onMetering(2) }
            }
            Spacer(Modifier.height(12.dp))
            QuickSectionLabel("焦段条显示")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QuickTile("焦段", on = focalStrip != "mult", onTap = { onFocalStrip("focal") })
                QuickTile("倍率", on = focalStrip == "mult", onTap = { onFocalStrip("mult") })
                Spacer(Modifier.weight(1f)) // 占位，与上面两行保持同宽
            }
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = FilmTheme.ChipBorder)
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { onMoreSettings() }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("更多设置", color = FilmTheme.Cream, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text("›", color = FilmTheme.CreamDim, fontSize = 16.sp)
        }
    }
}

/** 悬浮菜单的分区小标题 */
@Composable
private fun QuickSectionLabel(text: String) {
    Text(
        text,
        color = FilmTheme.Accent,
        fontSize = 11.sp,
        fontFamily = FilmTheme.Mono,
        fontWeight = FontWeight.SemiBold,
    )
    Spacer(Modifier.height(6.dp))
}

/** 悬浮菜单的 3 列开关格：底色表达状态（琥珀 = 开 / 选中） */
@Composable
private fun RowScope.QuickTile(label: String, on: Boolean, onTap: () -> Unit) {
    Box(
        Modifier
            .weight(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(if (on) FilmTheme.Accent else FilmTheme.ChipBg)
            .pressScale(onTap = onTap)
            .padding(vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (on) FilmTheme.OnAccent else FilmTheme.Cream,
            fontSize = 12.sp,
            fontFamily = FilmTheme.Mono,
            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

/**
 * 子页顶栏：左上返回 + 标题（设置 / 日志 / 能力 Spike / 镜头配置 / 系统颜色 共用）。
 * [onMenu] 非空时在最左侧再加一个菜单图标（编辑器页用它进相册，用户报的第 5 点）；
 * 默认 null ⇒ 其余子页的布局与点击区一字未变。
 */
@Composable
fun SubPageTopBar(title: String, onBack: () -> Unit, onMenu: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onMenu != null) {
            Box(
                Modifier
                    .size(44.dp)
                    .clickable { onMenu() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Menu,
                    contentDescription = "相册",
                    tint = FilmTheme.Cream,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Box(
            Modifier
                .size(44.dp)
                .clickable { onBack() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "返回",
                tint = FilmTheme.Cream,
                modifier = Modifier.size(22.dp),
            )
        }
        Text(
            title,
            color = FilmTheme.Cream,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * 胶片风选择片：选中强调色底深字；未选中炭黑（transparent 时全透明、仅奶油字），
 * 透明态用于叠加预览的变焦刻度行。
 */
@Composable
private fun FilmChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    serif: Boolean = false,
    transparent: Boolean = false,
    fontSize: TextUnit = 12.sp,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                label,
                fontSize = fontSize,
                fontFamily = if (serif) FilmTheme.Serif else FilmTheme.Mono,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = if (transparent) Color.Transparent else FilmTheme.ChipBg,
            labelColor = FilmTheme.Cream,
            selectedContainerColor = FilmTheme.Accent,
            selectedLabelColor = FilmTheme.OnAccent,
        ),
    )
}
