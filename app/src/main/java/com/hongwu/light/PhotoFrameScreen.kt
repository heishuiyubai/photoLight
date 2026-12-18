package com.hongwu.light

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.hypot
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoFrameApp(
    incoming: IncomingImages? = null,
    onIncomingConsumed: () -> Unit = {},
    viewModel: PhotoFrameViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()

    // 外部"打开方式/分享"带图进来时，直接走与应用内选图完全相同的流程
    // 一张仍是相框页（与旧版逐次一致），多张才交给九宫格拼图
    // 一次性消费：处理完即清空；旋转重建的重放由 ViewModel 按内容去重，不会覆盖用户已另选的图
    LaunchedEffect(incoming) {
        val event = incoming ?: return@LaunchedEffect
        viewModel.consumeIncoming(event.uris, event.replay)
        onIncomingConsumed()
    }

    // 提示消息（保存成功/失败、图片加载失败），成功消息带格式参数（PNG/JPG）
    uiState.messageResId?.let { resId ->
        LaunchedEffect(resId) {
            val text = if (uiState.messageArgs.isNotEmpty()) {
                context.getString(resId, *uiState.messageArgs.toTypedArray())  // 格式化提示（如"已保存到相册（PNG）"）
            } else {
                context.getString(resId)  // 无参数提示
            }
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
            viewModel.onMessageShown()
        }
    }

    // 分享临时图就绪：拉起系统分享面板。Uri 是 FileProvider 的 content 地址，
    // 必须带一次性读授权，接收方才有权读我们私有缓存里的这张图
    uiState.shareUri?.let { uri ->
        LaunchedEffect(uri) {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = context.contentResolver.getType(uri) ?: "image/*"  // 由扩展名推出 PNG/JPG，接收方按类型过滤
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            // 面板自身也要读授权：系统分享面板会拿 EXTRA_STREAM 渲染图片预览
            val chooser = Intent.createChooser(send, context.getString(R.string.share_chooser_title))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(chooser)
            viewModel.onShareShown()  // 一次性消费，旋转重建不会重复弹面板
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        uri?.let { viewModel.onImagePicked(it) }
    }

    // 启动系统相册选择器
    val launchPicker = {
        pickLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    // 系统文件夹选择器：返回用户授权的目录树 Uri
    val dirPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        uri?.let { viewModel.onSaveDirPicked(it) }  // 选定自定义保存目录
    }

    // 系统字体文件选择器：返回用户选定的字体 Uri
    val fontPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { viewModel.onFontPicked(it) }  // 选定字体后复制并启用
    }

    // 拼图多选图片选择器：一次最多选 COLLAGE_MAX_PHOTOS 张
    val collagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(COLLAGE_MAX_PHOTOS)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) viewModel.onCollageImagesPicked(uris)  // 按空槽位顺序填入
    }

    // 启动系统相册多选
    val launchCollagePicker = {
        collagePickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    // 单张替换选择器：只给当前选中的槽位换图
    val replacePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        uri?.let(viewModel::replaceCollagePhoto)
    }

    // 设置页与拼图页都拦截返回键，返回相框页而不是直接退出应用
    val onFrameScreen = uiState.screen == AppScreen.FRAME  // 当前是否相框页
    val onCollageScreen = uiState.screen == AppScreen.COLLAGE  // 当前是否拼图页
    BackHandler(enabled = !onFrameScreen, onBack = {
        if (onCollageScreen) viewModel.closeCollage() else viewModel.closeSettings()
    })

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            when {
                                onCollageScreen -> R.string.title_collage  // 拼图页标题
                                !onFrameScreen -> R.string.title_settings  // 设置页标题
                                uiState.originalBitmap != null -> R.string.title_preview
                                else -> R.string.title_home
                            }
                        )
                    )
                },
                navigationIcon = {
                    // 设置页与拼图页显示返回按钮
                    if (!onFrameScreen) {
                        IconButton(onClick = {
                            if (onCollageScreen) viewModel.closeCollage() else viewModel.closeSettings()
                        }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back_desc)
                            )
                        }
                    }
                },
                actions = {
                    if (onFrameScreen && uiState.originalBitmap != null && !uiState.isLoading) {
                        // 旋转按钮：点击后顺时针旋转 90°（icons-core 无此图标，用官方 baseline 矢量资源）
                        IconButton(onClick = viewModel::rotate) {
                            Icon(
                                painter = painterResource(R.drawable.ic_rotate_90_cw),
                                contentDescription = stringResource(R.string.action_rotate_desc),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(onClick = launchPicker) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = stringResource(R.string.action_add_photo_desc),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    // 拼图页的加图入口
                    if (onCollageScreen && !uiState.isLoading) {
                        IconButton(onClick = launchCollagePicker) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = stringResource(R.string.collage_add_photos),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    // 拼图入口：已有单图时也能直接开始拼图
                    if (onFrameScreen && uiState.originalBitmap != null) {
                        TextButton(onClick = viewModel::openCollage) {
                            Text(stringResource(R.string.action_collage), fontSize = 14.sp)
                        }
                    }
                    // 设置入口：相框页与拼图页都显示（拼图的水印字号/颜色就取自这里）
                    if (onFrameScreen || onCollageScreen) {
                        IconButton(onClick = viewModel::openSettings) {
                            Icon(
                                imageVector = Icons.Filled.Settings,
                                contentDescription = stringResource(R.string.action_settings_desc),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            // 分享与保存两个入口：分享只写一份临时图交给系统面板，不落相册也不动自定义目录
            val collageReady = onCollageScreen && uiState.collagePhotos.isNotEmpty() && !uiState.isLoading
            val frameReady = onFrameScreen && uiState.originalBitmap != null && !uiState.isLoading
            if (collageReady || frameReady) {
                // 两页条件互斥，按当前页取各自的动作
                val onShare = if (collageReady) viewModel::shareCollage else viewModel::share
                val onSave = if (collageReady) viewModel::saveCollage else viewModel::save
                // 两个按钮本体：分享用次级容器色与主操作「保存」区分；不硬编码白字，浅色/动态色主题下靠默认 contentColor 保证对比度
                val buttons: @Composable () -> Unit = {
                    FloatingActionButton(
                        onClick = onShare,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(stringResource(R.string.action_share), fontSize = 14.sp)
                    }
                    FloatingActionButton(onClick = onSave) {
                        Text(stringResource(R.string.action_save), fontSize = 14.sp)
                    }
                }
                // 排法按页面分：相框页底部风格条横向铺开，横排会压住它，所以竖排（保存在原位、分享叠上方）；
                // 拼图页底部快捷条矮，竖排反而多占一层高度挡住画布，所以沿用横排
                if (frameReady) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) { buttons() }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) { buttons() }
                }
            }
        }
    ) { innerPadding ->
        // 键盘弹出时把内容整体顶到键盘上方：先消费系统栏内边距，再应用 IME 内边距，避免重复留白
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
        ) {
            // 设置页与相框页共用同一个 Scaffold，按当前页面切换内容
            when (uiState.screen) {
                AppScreen.SETTINGS -> SettingsContent(
                    uiState = uiState,
                    viewModel = viewModel,
                    onPickFont = {
                        // 打开系统文件选择器，允许选择 ttf/otf 字体
                        fontPickerLauncher.launch(
                            arrayOf("font/*", "application/x-font-ttf", "application/vnd.ms-opentype", "application/octet-stream")
                        )
                    },
                    onPickDir = { dirPickerLauncher.launch(null) },  // 不预设起始目录
                    modifier = Modifier.fillMaxSize()
                )
                AppScreen.FRAME -> FrameContent(
                    uiState = uiState,
                    launchPicker = launchPicker,
                    openCollage = viewModel::openCollage,
                    viewModel = viewModel,
                    modifier = Modifier.fillMaxSize()
                )
                AppScreen.COLLAGE -> CollageContent(
                    uiState = uiState,
                    viewModel = viewModel,
                    onAddPhotos = launchCollagePicker,
                    onReplacePhoto = { replacePickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    ) },  // 给选中槽位换一张
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

/**
 * 水印样式控件（只放在设置页，拼图页不再单独放入口）：字号倍数滑块 + 墨色色板
 * 这一份是全局状态，设置里调一次，相框成图与拼图预览/导出都跟着变
 */
@Composable
private fun WatermarkStyleControls(
    uiState: FrameUiState,
    viewModel: PhotoFrameViewModel,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        // 字号倍数：拖动中只刷新拼图预览，松手才重渲染相框，避免逐帧全图合成
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.label_watermark_size), fontSize = 14.sp)
            Slider(
                value = uiState.watermarkScale,
                onValueChange = viewModel::onWatermarkScaleChanged,
                onValueChangeFinished = viewModel::onWatermarkScaleChangeFinished,
                valueRange = WATERMARK_SCALE_MIN..WATERMARK_SCALE_MAX,  // 60%-160%
                modifier = Modifier.weight(1f)
            )
            Text("${(uiState.watermarkScale * 100).toInt()}%", fontSize = 12.sp)
        }

        Spacer(modifier = Modifier.height(4.dp))

        // 墨色色板：圆点示色 + 文字标注，"默认"档表示跟随各风格或拼图底板的原有墨色
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            Text(stringResource(R.string.label_watermark_color), fontSize = 14.sp)
            Spacer(modifier = Modifier.width(8.dp))
            WatermarkInk.entries.forEach { ink ->
                FilterChip(
                    selected = ink == uiState.watermarkInk,  // 是否为当前墨色
                    onClick = { viewModel.onWatermarkInkChanged(ink) },
                    label = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    // 默认档没有固定色，只留描边不填色
                                    .background(ink.color?.let { Color(it) } ?: Color.Transparent)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(ink.label, fontSize = 13.sp)
                        }
                    },
                    modifier = Modifier.padding(end = 6.dp)
                )
            }
        }
    }
}

/** 槽位显示名随版式变化：三格叫主图/辅图，四宫格按方位称呼，九宫格按行优先序号称呼 */
@Composable
private fun collageSlotLabel(layout: CollageLayout, slot: Int): String = when (layout) {
    CollageLayout.THREE -> stringResource(
        when (slot) {
            0 -> R.string.collage_slot_main
            1 -> R.string.collage_slot_aux1
            else -> R.string.collage_slot_aux2
        }
    )
    CollageLayout.GRID -> stringResource(
        when (slot) {
            0 -> R.string.collage_slot_tl
            1 -> R.string.collage_slot_tr
            2 -> R.string.collage_slot_bl
            else -> R.string.collage_slot_br
        }
    )
    CollageLayout.NINE -> stringResource(R.string.collage_slot_n, slot + 1)  // 第 1 ~ 第 9 格
}

/** 两次轻点算作"双击"的最大间隔（抬起→再按下）：比系统双击阈值略宽，手抖也不至于判成两次独立点击 */
private const val COLLAGE_DOUBLE_TAP_MS = 300L

/** 一次按下算作"轻点"而非拖动的最长按住时间，超过它说明用户是在拖画面而不是点格子 */
private const val COLLAGE_TAP_HOLD_MS = 250L

/** 轻点允许的手指行程上限（按画布短边取比例）：拖动、缩放都会超出，因而不会误判成双击的第一下 */
private const val COLLAGE_TAP_SLOP_RATIO = 0.02f

/**
 * 拼图页内容：固定格子画布（1 主 2 辅 / 四宫格 / 九宫格）+ 槽位切换 + 版式、画幅、底板与图片操作
 * 格子位置只由 collageSlotRect 决定：照片、选中框、命中检测共用同一个矩形，所以不会错位
 */
@Composable
private fun CollageContent(
    uiState: FrameUiState,
    viewModel: PhotoFrameViewModel,
    onAddPhotos: () -> Unit,
    onReplacePhoto: () -> Unit,
    modifier: Modifier = Modifier
) {
    val photos = uiState.collagePhotos  // 各槽位与位图
    val layout = uiState.collageLayout  // 当前版式（三格 / 四宫格 / 九宫格）
    val ratio = uiState.collageRatio    // 当前画幅比例
    val geometry = uiState.collageGeometry  // 当前版面（留白与圆角），绘制、命中、平移都要共用这一份
    val filled = photos.map { it.slot } // 已放入图片的槽位
    val selectedSlot = uiState.collageSelectedSlot?.takeIf { it in filled }  // 选中槽位（失效当未选中）
    val selectionColor = MaterialTheme.colorScheme.primary.toArgb()  // 选中框颜色
    // 水印是 ViewModel 的派生状态：只在水印相关输入变化时重算（含文本度量），
    // 手势帧只改 zoom/pan，不再逐帧触发全量度量与 Map 重建
    val wm by viewModel.collageWatermark.collectAsState()
    // 配置抽屉的开关：纯界面状态，不进业务状态也不持久化
    var showConfig by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier) {  // 预览尽量占满整屏，低频配置收进底部抽屉
        if (uiState.isLoading) {
            // 解码期间给出提示（不影响继续调整已有槽位）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.collage_importing), fontSize = 13.sp)
            }
        }

        // 版式选择：放在空态与编辑区之外，一张图都没有时也能先挑宫格数
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            Text(stringResource(R.string.label_collage_layout), fontSize = 14.sp)
            Spacer(modifier = Modifier.width(8.dp))
            CollageLayout.entries.forEach { item ->
                FilterChip(
                    selected = item == layout,
                    onClick = { viewModel.onCollageLayoutChanged(item) },
                    label = { Text(item.label, fontSize = 13.sp) },
                    modifier = Modifier.padding(end = 6.dp)
                )
            }
            // 配置入口：按钮文案即当前画幅与底板，点开抽屉改配置、自定义水印和看手势说明
            OutlinedButton(
                onClick = { showConfig = true },
                shape = RoundedCornerShape(50),
                modifier = Modifier.padding(end = 6.dp)
            ) {
                // 小色点示出当前底板颜色：色板档位多到二十档，只写色名不够直观
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color(uiState.collagePlate.color))
                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(
                        R.string.collage_open_config,
                        ratio.label, uiState.collagePlate.label, uiState.collageExportSide.label
                    ),
                    fontSize = 13.sp
                )
            }
        }

        if (photos.isEmpty()) {
            // 空态：引导先选图
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = stringResource(
                        when (layout) {  // 空态引导按版式提示需要几张图
                            CollageLayout.GRID -> R.string.collage_empty_hint_grid
                            CollageLayout.NINE -> R.string.collage_empty_hint_nine
                            else -> R.string.collage_empty_hint
                        }
                    ),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(onClick = onAddPhotos, shape = RoundedCornerShape(50)) {
                    Text(stringResource(R.string.collage_add_photos), fontSize = 16.sp)
                }
            }
        } else {
            // 编辑画布：占满除底部快捷条以外的全部空间，配置已挪进抽屉，这里只留尽量大的预览
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                val ratioF = ratio.wRatio / ratio.hRatio           // 画幅宽高比
                val canvasW = minOf(maxWidth, maxHeight * ratioF)   // 先受高度限制，再受宽度限制
                Box(
                    modifier = Modifier
                        .size(canvasW, canvasW / ratioF)
                        // 预览区不用圆角裁切：导出图是直角，裁角会让预览与保存结果不一致
                        .clip(RectangleShape)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RectangleShape)
                        .pointerInput(filled, layout, wm.band, geometry) {
                            // 一段式手势：按下即选中命中的格子，双指捏合缩放该格画面，拖动自由平移画面
                            // 格子位置固定不动，画面超出格子被剪掉、拖出格子露底板，所以不存在"框与照片错位"这类问题
                            var lastTapSlot: Int? = null   // 上一次"轻点"落在哪一格，用于识别双击；跨手势保留
                            var lastTapUp = 0L             // 那次轻点抬起的时刻（uptimeMillis）
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)   // 首个按下点
                                val viewW = size.width.toFloat()                      // 画布像素宽（与绘制同源）
                                val viewH = size.height.toFloat()                     // 画布像素高
                                val slot = hitTestCollage(down.position.x, down.position.y, viewW, viewH, filled, layout, wm.band, geometry)  // 按在哪一格
                                // 同一格在短时间内被再次按下即双击：交换它和上一格（上一格取 ViewModel 里记录的旧选中位）
                                val doubleTap = slot != null && slot == lastTapSlot &&
                                    SystemClock.uptimeMillis() - lastTapUp <= COLLAGE_DOUBLE_TAP_MS
                                lastTapSlot = null                                     // 无论成不成双击，这次都消费掉"上一轻点"
                                if (doubleTap) viewModel.onCollageSlotDoubleTapped(slot!!) else viewModel.onCollageSlotTapped(slot)
                                var prevDist = 0f                                     // 上一帧双指间距，0 表示还没基准
                                var prevCentroid = down.position                      // 上一帧触点中心
                                var prevCount = 1                                     // 上一帧触点个数
                                var travel = 0f                                       // 本次手势内手指走过的总距离，用来区分轻点与拖动
                                while (true) {
                                    val event = awaitPointerEvent()                   // 等待下一个指针事件
                                    val active = event.changes.filter { it.pressed }   // 仍按着的触点
                                    if (active.isEmpty()) break                        // 全部抬起即手势结束
                                    val centroid = Offset(                            // 当前触点中心
                                        active.sumOf { it.position.x.toDouble() }.toFloat() / active.size,
                                        active.sumOf { it.position.y.toDouble() }.toFloat() / active.size
                                    )
                                    val countChanged = active.size != prevCount        // 起指落指的那一帧基准要重建
                                    if (active.size >= 2) {                            // 双指才产生缩放
                                        val dist = hypot(     // 两指间距
                                            (active[0].position.x - active[1].position.x).toDouble(),
                                            (active[0].position.y - active[1].position.y).toDouble()
                                        ).toFloat()
                                        if (!countChanged && dist > 0f && prevDist > 0f) {
                                            slot?.let { viewModel.zoomCollage(it, dist / prevDist) }  // 相对上一帧的倍数
                                        }
                                        prevDist = dist                                // 记下间距作为下一帧基准
                                    } else {
                                        prevDist = 0f                                  // 回到单指时清掉缩放基准
                                    }
                                    val delta = centroid - prevCentroid                // 触点中心位移即平移量
                                    if (!countChanged) {
                                        travel += delta.getDistance()                  // 累计行程：拖动过就不算轻点
                                        if (delta != Offset.Zero) {                    // 换指帧不产生位移
                                            slot?.let { viewModel.panCollage(it, delta.x / viewW, delta.y / viewH, wm.band) }
                                        }
                                    }
                                    prevCentroid = centroid                            // 更新平移基准
                                    prevCount = active.size                            // 更新触点个数基准
                                    active.forEach { it.consume() }                    // 消费事件，避免与外层滚动抢手势
                                }
                                // 只有"快、轻、没双击掉"的这一次才留作双击的前半，避免拖动/缩放被误判成第一下
                                if (!doubleTap && travel <= minOf(viewW, viewH) * COLLAGE_TAP_SLOP_RATIO &&
                                    SystemClock.uptimeMillis() - down.uptimeMillis <= COLLAGE_TAP_HOLD_MS
                                ) {
                                    lastTapSlot = slot
                                    lastTapUp = SystemClock.uptimeMillis()
                                }
                            }
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawIntoCanvas { composeCanvas ->
                            // 照片矩形、选中框、命中区都在 drawCollage 里由同一份 W/H 推出，必然重合
                            drawCollage(
                                composeCanvas.nativeCanvas,
                                size.width.toInt(), size.height.toInt(),
                                photos, layout, uiState.collagePlate, geometry,
                                selectedSlot, selectionColor,
                                wm
                            )
                        }
                    }
                }
            }

            // 底部快捷条：只留格子选择与图片操作，画幅/底板/自定义水印都进了配置抽屉
            // 底部留出保存按钮的高度（56 + 两侧 16 边距），否则最右侧的删除按钮会被它压住
            Column(modifier = Modifier.padding(bottom = 88.dp)) {

                Spacer(modifier = Modifier.height(4.dp))

                // 槽位切换：点画面也能选中，这一行是给点不准时的备用入口
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                ) {
                    Text(stringResource(R.string.label_collage_slot), fontSize = 14.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    (0 until layout.slotCount).forEach { slot ->
                        FilterChip(
                            selected = slot == selectedSlot,
                            onClick = { viewModel.onCollageSlotTapped(slot) },
                            enabled = slot in filled,  // 空格子不可选
                            label = {
                                Text(
                                    text = collageSlotLabel(layout, slot),
                                    fontSize = 13.sp
                                )
                            },
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                // 图片操作：未选中格子时只有"添加图片"可用
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp)
                ) {
                    TextButton(onClick = onAddPhotos, enabled = filled.size < layout.slotCount) {
                        Text(stringResource(R.string.collage_add_photos), fontSize = 14.sp)
                    }
                    TextButton(onClick = onReplacePhoto, enabled = selectedSlot != null) {
                        Text(stringResource(R.string.collage_replace), fontSize = 14.sp)
                    }
                    // 逐格旋转：每点一次当前格的画面顺时针转 90 度，其他格子不受影响
                    TextButton(
                        onClick = { selectedSlot?.let(viewModel::rotateCollage) },
                        enabled = selectedSlot != null
                    ) {
                        Text(stringResource(R.string.collage_rotate), fontSize = 14.sp)
                    }
                    TextButton(
                        onClick = { selectedSlot?.let(viewModel::onCollageSwapWithMain) },
                        enabled = selectedSlot != null && selectedSlot != 0  // 首格自己不用设为首格
                    ) {
                        // 按钮文案跟着版式走：三格叫"设为主图"，四宫格叫"设为左上"，九宫格叫"设为第 1 格"
                        Text(
                            text = stringResource(R.string.collage_make_slot, collageSlotLabel(layout, 0)),
                            fontSize = 14.sp
                        )
                    }
                    TextButton(
                        onClick = { selectedSlot?.let(viewModel::resetCollageCrop) },
                        enabled = selectedSlot != null
                    ) {
                        Text(stringResource(R.string.collage_reset_crop), fontSize = 14.sp)
                    }
                    TextButton(
                        onClick = { selectedSlot?.let(viewModel::onCollagePhotoRemoved) },
                        enabled = selectedSlot != null
                    ) {
                        Text(stringResource(R.string.action_collage_remove), fontSize = 14.sp)
                    }
                }
            }
        }

        // 配置抽屉挂在 Column 末尾：空态下也能打开改画幅，关掉就回到大图
        if (showConfig) {
            CollageConfigSheet(
                uiState = uiState,
                viewModel = viewModel,
                onDismiss = { showConfig = false }
            )
        }
    }
}

/**
 * 拼图配置抽屉：画幅比例、底板颜色、自定义水印与手势说明
 * 这些是低频项，收进抽屉后主视图只剩预览大图与格子操作，图才能放到最大
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)  // ModalBottomSheet 与 FlowRow 在当前版本仍是实验性 API
@Composable
private fun CollageConfigSheet(
    uiState: FrameUiState,
    viewModel: PhotoFrameViewModel,
    onDismiss: () -> Unit
) {
    // 默认停在半展开，往上拖还能占满整屏；改配置时预览仍露在上半屏
    val sheetState = rememberModalBottomSheetState()
    // 底板色板的展开态：折叠只留一行色块，展开才给全部档位和 HSV 滑杆
    var plateExpanded by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()  // 抽屉里也能输自定义水印，键盘弹出时把内容顶起来
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            // 抽屉标题
            Text(
                text = stringResource(R.string.title_collage_config),
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(12.dp))

            // 画幅比例选择
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                Text(stringResource(R.string.label_collage_ratio), fontSize = 14.sp)
                Spacer(modifier = Modifier.width(8.dp))
                CollageRatio.entries.forEach { item ->
                    FilterChip(
                        selected = item == uiState.collageRatio,
                        onClick = { viewModel.onCollageRatioChanged(item) },
                        label = { Text(item.label, fontSize = 13.sp) },
                        modifier = Modifier.padding(end = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 导出分辨率档位：只决定保存那张画布的长边，预览不受影响
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                Text(stringResource(R.string.label_collage_export_side), fontSize = 14.sp)
                Spacer(modifier = Modifier.width(8.dp))
                CollageExportSide.entries.forEach { item ->
                    FilterChip(
                        selected = item == uiState.collageExportSide,
                        onClick = { viewModel.onCollageExportSideChanged(item) },
                        label = { Text(item.label, fontSize = 13.sp) },
                        modifier = Modifier.padding(end = 6.dp)
                    )
                }
            }
            Text(stringResource(R.string.collage_export_side_hint), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Spacer(modifier = Modifier.height(8.dp))

            // 底板调色板：默认折叠成一行色块，展开才铺满全部档位与自定义取色
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.label_collage_plate), fontSize = 14.sp)
                Spacer(modifier = Modifier.width(8.dp))
                // 当前底色圆点：折叠看不到全部色块时，也能知道现在用的是哪一档
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Color(uiState.collagePlate.color))
                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(uiState.collagePlate.label, fontSize = 13.sp)
                Spacer(modifier = Modifier.weight(1f))
                TextButton(onClick = { plateExpanded = !plateExpanded }) {
                    Text(
                        text = stringResource(
                            if (plateExpanded) R.string.collage_plate_collapse else R.string.collage_plate_expand
                        ),
                        fontSize = 13.sp
                    )
                }
            }

            // 色块区：按抽屉实际宽度算一行排得下几个，折叠时正好只占这一行
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val swatch = 30.dp                                  // 单个色块边长
                val gap = 10.dp                                     // 色块之间的间隔
                val perRow = (((maxWidth + gap) / (swatch + gap))).toInt().coerceAtLeast(4)  // 一行可容纳的档数
                val visible = if (plateExpanded) {
                    COLLAGE_PLATE_PALETTE                            // 展开：全部档位
                } else {
                    COLLAGE_PLATE_PALETTE.take(perRow)               // 折叠：只留第一行
                }
                FlowRow(
                    maxItemsInEachRow = if (plateExpanded) Int.MAX_VALUE else perRow,
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap)
                ) {
                    visible.forEach { item ->
                        PlateSwatch(
                            color = item.color,
                            selected = item == uiState.collagePlate,
                            label = item.label,
                            onClick = { viewModel.onCollagePlateChanged(item) }
                        )
                    }
                }
            }

            if (plateExpanded) {
                Spacer(modifier = Modifier.height(8.dp))
                // 自定义取色：拖动期间以本地 HSV 为真值，不再从量化后的颜色逐帧反推——
                // 反推在饱和/明度为 0 时会丢色相（滑杆拖了没反应），还有精度往返抖动
                var hsv by rememberSaveable { mutableStateOf(collageColorToHsv(uiState.collagePlate.color)) }
                // 外部改色（点色板档位）时同步一次本地 HSV；拖动引起的改色与本地合成一致，不会触发回写
                LaunchedEffect(uiState.collagePlate.color) {
                    if (collagePlateColor(hsv[0], hsv[1], hsv[2]) != uiState.collagePlate.color) {
                        hsv = collageColorToHsv(uiState.collagePlate.color)
                    }
                }
                PlateColorSlider(
                    labelRes = R.string.label_collage_hue,
                    value = hsv[0],
                    valueRange = 0f..360f,
                    valueText = "${hsv[0].roundToInt()}°",
                    onValueChange = {
                        hsv = floatArrayOf(it, hsv[1], hsv[2])
                        viewModel.onCollagePlateColorChanged(collagePlateColor(it, hsv[1], hsv[2]))
                    }
                )
                PlateColorSlider(
                    labelRes = R.string.label_collage_sat,
                    value = hsv[1],
                    valueRange = 0f..1f,
                    valueText = "${(hsv[1] * 100).roundToInt()}%",
                    onValueChange = {
                        hsv = floatArrayOf(hsv[0], it, hsv[2])
                        viewModel.onCollagePlateColorChanged(collagePlateColor(hsv[0], it, hsv[2]))
                    }
                )
                PlateColorSlider(
                    labelRes = R.string.label_collage_value,
                    value = hsv[2],
                    valueRange = 0f..1f,
                    valueText = "${(hsv[2] * 100).roundToInt()}%",
                    onValueChange = {
                        hsv = floatArrayOf(hsv[0], hsv[1], it)
                        viewModel.onCollagePlateColorChanged(collagePlateColor(hsv[0], hsv[1], it))
                    }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 边距：一格滑杆同时管画幅留白与格间缝（两者按固定比例联动），拖到 0 就是照片互相贴死
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.label_collage_margin), fontSize = 14.sp)
                Spacer(modifier = Modifier.width(8.dp))
                Slider(
                    value = uiState.collageGeometry.margin,
                    onValueChange = viewModel::onCollageMarginChanged,
                    valueRange = 0f..COLLAGE_MARGIN_MAX,  // 0%~12% 画幅
                    steps = (COLLAGE_MARGIN_MAX * 100).toInt(),  // 每档 1%，和右侧的整数百分比对齐
                    modifier = Modifier.weight(1f)
                )
                Text("${(uiState.collageGeometry.margin * 100).roundToInt()}%", fontSize = 12.sp)
            }

            // 圆角：半径按格子短边取比例，所有格子共用同一个值，0 即回到直角
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.label_collage_corner), fontSize = 14.sp)
                Spacer(modifier = Modifier.width(8.dp))
                Slider(
                    value = uiState.collageGeometry.corner,
                    onValueChange = viewModel::onCollageCornerChanged,
                    valueRange = COLLAGE_CORNER_MIN..COLLAGE_CORNER_MAX,  // 0~50%（正方形格子即整圆）
                    steps = 25,  // 每档 2%，小圆角也调得动
                    modifier = Modifier.weight(1f)
                )
                Text("${(uiState.collageGeometry.corner * 100).roundToInt()}%", fontSize = 12.sp)
            }

            // 一句话说明两者的作用范围，免得用户以为边距只改外圈或圆角能单格设置
            Text(
                text = stringResource(R.string.collage_geometry_hint),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))

            // 整体水印锚点：底部信息栏或画幅四角，与单图水印各自独立
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                Text(stringResource(R.string.label_collage_mark_pos), fontSize = 14.sp)
                Spacer(modifier = Modifier.width(8.dp))
                COLLAGE_MARK_POSITIONS.forEach { pos ->
                    FilterChip(
                        selected = pos == uiState.collageMarkPosition,
                        onClick = { viewModel.onCollageMarkPositionChanged(pos) },
                        label = { Text(pos.label, fontSize = 13.sp) },
                        modifier = Modifier.padding(end = 6.dp)
                    )
                }
            }
            Text(
                text = stringResource(R.string.collage_mark_pos_hint),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))

            // 单图水印总开关：关掉即每格都不印自己的水印，只留整体层
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.label_collage_photo_mark), fontSize = 14.sp)
                Spacer(modifier = Modifier.weight(1f))
                Switch(
                    checked = uiState.collagePhotoMarkEnabled,
                    onCheckedChange = viewModel::onCollagePhotoMarkEnabledChanged
                )
            }

            if (uiState.collagePhotoMarkEnabled) {
                // 单图位置：所有格子统一贴同一角，逐格选角在此场景没必要
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    Text(stringResource(R.string.label_collage_photo_mark_pos), fontSize = 14.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    COLLAGE_PHOTO_MARK_POSITIONS.forEach { pos ->
                        FilterChip(
                            selected = pos == uiState.collagePhotoMarkPosition,
                            onClick = { viewModel.onCollagePhotoMarkPositionChanged(pos) },
                            label = { Text(pos.label, fontSize = 13.sp) },
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                }

                // 单图字号：只缩放这一层的行字号，与设置页的整体倍数互不影响
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.label_collage_photo_mark_scale), fontSize = 14.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Slider(
                        value = uiState.collagePhotoMarkScale,
                        onValueChange = viewModel::onCollagePhotoMarkScaleChanged,
                        valueRange = WATERMARK_SCALE_MIN..WATERMARK_SCALE_MAX,
                        steps = ((WATERMARK_SCALE_MAX - WATERMARK_SCALE_MIN) * 20).toInt(),  // 每档 5%
                        modifier = Modifier.weight(1f)
                    )
                    Text("${(uiState.collagePhotoMarkScale * 100).roundToInt()}%", fontSize = 12.sp)
                }

                // 单图墨色：默认档即白字垫柔和投影，照片亮暗不可控时最稳
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    Text(stringResource(R.string.label_collage_photo_mark_ink), fontSize = 14.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    WatermarkInk.entries.forEach { ink ->
                        FilterChip(
                            selected = ink == uiState.collagePhotoMarkInk,
                            onClick = { viewModel.onCollagePhotoMarkInkChanged(ink) },
                            label = { Text(ink.label, fontSize = 13.sp) },
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                }

                // 逐格覆写：只改当前选中的那一格，输入框留空即这格不印
                val slot = uiState.collageSelectedSlot
                val photo = slot?.let { s -> uiState.collagePhotos.firstOrNull { it.slot == s } }
                if (slot != null && photo != null) {
                    OutlinedTextField(
                        value = photo.markText.orEmpty(),
                        onValueChange = { viewModel.onCollagePhotoMarkTextChanged(slot, it) },
                        label = { Text(stringResource(R.string.collage_photo_mark_input, slot + 1)) },
                        placeholder = { Text(stringResource(R.string.collage_photo_mark_placeholder), fontSize = 13.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.collage_photo_mark_hint),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { viewModel.onCollagePhotoMarkTextReset(slot) }) {
                            Text(stringResource(R.string.collage_photo_mark_auto), fontSize = 13.sp)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 自定义水印输入：与相框页共用同一条设置，只喂给整体水印层；留空则按主图 EXIF 生成水印行
            OutlinedTextField(
                value = uiState.customWatermark,
                onValueChange = viewModel::onWatermarkChanged,
                label = { Text(stringResource(R.string.watermark_input_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(8.dp))

            // 手势说明 + 水印字号颜色的去处（拼图页不再单独放，避免和设置页两处不一致）
            Text(
                text = stringResource(R.string.collage_hint),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.collage_config_watermark_note),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 底板色板里的一个色块：圆点示色，选中档描一圈主题色
 * 只用圆点不用文字，二十档颜色才能换行排满一小块区域
 * @param color 该档底板色（ARGB）
 * @param selected 是否为当前底板
 * @param label 档位名，只用于无障碍朗读
 */
@Composable
private fun PlateSwatch(color: Int, selected: Boolean, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(Color(color))
            .border(
                width = if (selected) 2.dp else 1.dp,      // 选中档加粗描边
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant,
                shape = CircleShape
            )
            .clickable(onClickLabel = label, onClick = onClick)
    )
}

/**
 * 自定义底板色的一条滑杆：色相、饱和度、明度共用同一行布局
 * @param labelRes 通道名的字符串资源
 * @param value 该通道当前值
 * @param valueRange 该通道的取值范围（色相 0~360 度，另两档 0~1）
 * @param valueText 右侧显示的数值文本
 */
@Composable
private fun PlateColorSlider(
    labelRes: Int,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: String,
    onValueChange: (Float) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(labelRes), fontSize = 14.sp)
        Spacer(modifier = Modifier.width(8.dp))
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.weight(1f)
        )
        Text(valueText, fontSize = 12.sp)
    }
}

/** 相框页内容：预览区 + 风格预览条 + 控制面板 */
@Composable
private fun FrameContent(
    uiState: FrameUiState,
    launchPicker: () -> Unit,
    openCollage: () -> Unit,
    viewModel: PhotoFrameViewModel,
    modifier: Modifier = Modifier
) {
    // 平滑缩放动画：只有相框页需要，放在这里，设置页/拼图页不再空转
    val animatedScale by animateFloatAsState(
        targetValue = uiState.mainScale,
        animationSpec = tween(durationMillis = 200),
        label = "scaleAnimation"
    )
    Column(modifier = modifier) {
        // 图片预览区域
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            val frame = uiState.frameBitmap
            when {
                // 状态 1: 正在处理/合成图片
                uiState.isLoading -> {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(modifier = Modifier.size(48.dp))
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = stringResource(R.string.frame_generating),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                // 状态 2: 合成完毕，显示图片
                frame != null -> {
                    // remember 包装：避免每次重组都新建 ImageBitmap 包装对象，破坏 Image 的跳过比较
                    val frameImage = remember(frame) { frame.asImageBitmap() }
                    Image(
                        bitmap = frameImage,
                        contentDescription = stringResource(R.string.frame_preview_desc),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                            .graphicsLayer {
                                // 仅背景模糊风格用整图缩放做拖动过渡；白框与暗色的边框和水印需固定，缩放整图会让位置漂移
                                if (uiState.style == FrameStyle.GRADIENT) {
                                    scaleX = animatedScale / uiState.renderedScale
                                    scaleY = animatedScale / uiState.renderedScale
                                } else {
                                    // graphicsLayer 属性跨 block 调用持久保留：离开 GRADIENT 必须显式复位，
                                    // 否则残留的缩放比会让预览永久小于导出成图
                                    scaleX = 1f
                                    scaleY = 1f
                                }
                            },
                        contentScale = ContentScale.Fit
                    )
                }
                // 状态 3: 未选择图片，显示空状态页
                else -> EmptyState(onSelectClick = launchPicker, onCollageClick = openCollage)
            }
        }

        // 风格预览条：横向滑动对比各风格的小尺寸成图，点击切换当前风格
        if (uiState.styleThumbs.isNotEmpty()) {
            // 缩略图行的横向滚动状态
            val styleScroll = rememberScrollState()
            Text(
                text = stringResource(R.string.label_frame_style),
                fontSize = 14.sp,
                modifier = Modifier.padding(start = 16.dp, top = 4.dp)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(styleScroll)
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FrameStyle.entries.forEach { style ->
                    val selected = uiState.style == style  // 是否为当前选中风格
                    val thumb = uiState.styleThumbs.firstOrNull { it.style == style }  // 该风格的缩略图
                    val cardShape = RoundedCornerShape(8.dp)  // 卡片圆角形状
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(112.dp)
                            .clip(cardShape)
                            .border(
                                width = if (selected) 2.dp else 1.dp,  // 选中项加粗描边
                                color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant,
                                shape = cardShape
                            )
                            .clickable { viewModel.onStyleChanged(style) }  // 点击切换风格
                    ) {
                        if (thumb != null && !thumb.bitmap.isRecycled) {
                            val thumbImage = remember(thumb.bitmap) { thumb.bitmap.asImageBitmap() }
                            // 白底承载缩略图，避免白色展框缩略图与主题背景融为一体
                            Image(
                                bitmap = thumbImage,
                                contentDescription = style.label,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(84.dp)
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentScale = ContentScale.Fit
                            )
                        } else {
                            // 缩略图未就绪时占位，避免预览条高度跳动
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(84.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }
                        Text(
                            text = style.label,
                            fontSize = 12.sp,
                            color = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                }
            }
        }

        // 控制面板：透明度滑块 + 水印输入
        if (uiState.originalBitmap != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                // 背景透明度滑块
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.label_bg_alpha), fontSize = 14.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Slider(
                        value = uiState.bgAlpha,
                        onValueChange = viewModel::onBgAlphaChanged,
                        onValueChangeFinished = viewModel::onBgAlphaChangeFinished,
                        valueRange = 0f..255f,  // 范围 0-255
                        enabled = uiState.style == FrameStyle.GRADIENT,  // 展框风格为纯白底，透明度不生效
                        modifier = Modifier.weight(1f)
                    )
                    Text("${uiState.bgAlpha.toInt()}", fontSize = 12.sp)
                }

                // 主体图大小滑块
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.label_image_size), fontSize = 14.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Slider(
                        value = uiState.mainScale,
                        onValueChange = viewModel::onMainScaleChanged,
                        onValueChangeFinished = viewModel::onMainScaleChangeFinished,
                        valueRange = 0.5f..1.0f,  // 范围 50%-100%
                        enabled = uiState.style != FrameStyle.OVERLAY,  // 无框风格照片铺满画面，主体图大小不生效
                        modifier = Modifier.weight(1f)
                    )
                    Text("${(uiState.mainScale * 100).toInt()}%", fontSize = 12.sp)
                }

                Spacer(modifier = Modifier.height(8.dp))

                // 水印输入框（防抖 500ms，停止输入后才重新渲染）
                OutlinedTextField(
                    value = uiState.customWatermark,
                    onValueChange = viewModel::onWatermarkChanged,
                    label = { Text(stringResource(R.string.watermark_input_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(8.dp))

                // 导出格式选择行：PNG（无损）/ JPG（压缩，体积小）+ 原图分辨率开关（窄屏可横向滚动）
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.label_export_format), fontSize = 14.sp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState())
                    ) {
                        Spacer(modifier = Modifier.width(8.dp))
                        ExportFormat.entries.forEach { format ->
                            val selected = uiState.exportFormat == format  // 是否为当前选中格式
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.onExportFormatChanged(format) },  // 切换导出格式
                                label = { Text(format.label, fontSize = 13.sp) },
                                modifier = Modifier.padding(end = 8.dp)
                            )
                        }
                        // 原图分辨率导出：开启后保存时按原图（上限 4096）重新合成，不受预览 2048 限制
                        FilterChip(
                            selected = uiState.exportFullRes,
                            onClick = { viewModel.onExportFullResChanged(!uiState.exportFullRes) },
                            label = { Text(stringResource(R.string.label_export_full_res), fontSize = 13.sp) }
                        )
                    }
                }
            }
        }
    }
}

/**
 * 设置页：按分区拆分为水印（含日期文案与统一风格）、字体、保存位置三个子组件。
 * 参数收敛为 uiState + viewModel + 两个文件目录选择回调（启动器只在顶层可持有），
 * 新增设置项时只需改动对应分区子组件，不再牵动一长串参数签名
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsContent(
    uiState: FrameUiState,
    viewModel: PhotoFrameViewModel,
    onPickFont: () -> Unit,
    onPickDir: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())  // 内容较多时允许滚动
            .padding(16.dp)
    ) {
        WatermarkSettingsSection(uiState = uiState, viewModel = viewModel)

        Spacer(modifier = Modifier.height(16.dp))
        HorizontalDivider()  // 分区之间的分隔线
        Spacer(modifier = Modifier.height(20.dp))

        // ===== 字体分区 =====
        Text(
            text = stringResource(R.string.settings_font_title),
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(stringResource(R.string.label_current_font), fontSize = 14.sp)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = uiState.customFontName ?: stringResource(R.string.font_default),  // 未导入时显示系统默认
            fontSize = 16.sp,
            style = MaterialTheme.typography.bodyLarge
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.settings_font_hint),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onPickFont) {
                Text(stringResource(R.string.action_import_font))
            }
            if (uiState.customFontName != null) {
                Spacer(modifier = Modifier.width(12.dp))
                TextButton(onClick = viewModel::onResetFont) {
                    Text(stringResource(R.string.action_reset_font))
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
        HorizontalDivider()
        Spacer(modifier = Modifier.height(20.dp))

        SaveLocationSettingsSection(
            uiState = uiState,
            viewModel = viewModel,
            onPickDir = onPickDir
        )
    }
}

/**
 * 设置页·水印分区：拍摄时间开关、日期文案（三套配置 + 字体格式 + 实时预览）、统一文字风格。
 * 数据与回调都直接取自 uiState / viewModel，不再逐项透传参数
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WatermarkSettingsSection(uiState: FrameUiState, viewModel: PhotoFrameViewModel) {
    // 日期选择弹窗开关
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    // 当前选中的日期文案配置：下方所有编辑项都作用于它
    val captionPreset = uiState.captionPresets[uiState.captionPresetIndex]
    // 起始日期展示文本：未设置时显示占位提示
    val startDateLabel = captionPreset.start
        ?.let { LocalDate.ofEpochDay(it).format(DateTimeFormatter.ISO_LOCAL_DATE) }
        ?: stringResource(R.string.day_count_start_unset)

    // ===== 水印分区 =====
    Text(
        text = stringResource(R.string.settings_watermark_title),
        style = MaterialTheme.typography.titleMedium
    )
    Spacer(modifier = Modifier.height(12.dp))

    // 展示拍摄时间开关：开启后用拍摄时间替换拍摄参数
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        // 左侧标题与说明
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_show_shot_time),
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_show_shot_time_hint),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // 右侧开关
        Switch(
            checked = uiState.showShotTime,
            onCheckedChange = viewModel::onShowShotTimeChanged
        )
    }

    Spacer(modifier = Modifier.height(16.dp))

    // 水印字号与墨色：全局唯一入口，拼图页直接沿用这里的设置
    WatermarkStyleControls(uiState = uiState, viewModel = viewModel)
    Spacer(modifier = Modifier.height(4.dp))
    // 说明：避免用户在拼图页找不到颜色入口
    Text(
        text = stringResource(R.string.settings_watermark_style_hint),
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Spacer(modifier = Modifier.height(16.dp))
    HorizontalDivider()  // 水印分区内部细分隔线
    Spacer(modifier = Modifier.height(16.dp))

    // 日期文案开关：开启后用"拍摄时间 − 起始时间"的天数生成文案，并占用参数行
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        // 左侧标题与说明
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_day_count),
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_day_count_hint),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // 右侧开关
        Switch(
            checked = uiState.dayCountEnabled,
            onCheckedChange = viewModel::onDayCountEnabledChanged
        )
    }

    Spacer(modifier = Modifier.height(12.dp))

    // 配置选择：三套日期文案各自独立，点击切换后立即应用到成图
    Text(
        text = stringResource(R.string.label_caption_preset),
        fontSize = 14.sp
    )
    Spacer(modifier = Modifier.height(8.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.horizontalScroll(rememberScrollState())  // 别名较长时可横向滑动
    ) {
        repeat(uiState.captionPresets.size) { i ->
            FilterChip(
                selected = i == uiState.captionPresetIndex,  // 是否为当前生效配置
                onClick = { viewModel.onCaptionPresetSelected(i) },  // 切换配置
                label = {
                    // 有别名时优先显示别名，未命名时回退为"配置 N"
                    Text(
                        uiState.captionPresets[i].name.trim().ifBlank {
                            stringResource(R.string.caption_preset_name, i + 1)
                        },
                        fontSize = 13.sp
                    )
                },
                enabled = uiState.dayCountEnabled,  // 日期文案未启用时不可切换
                modifier = Modifier.padding(end = 8.dp)
            )
        }
    }

    Spacer(modifier = Modifier.height(4.dp))

    // 配置别名：显示在切换按钮上，便于区分不同用途
    OutlinedTextField(
        value = captionPreset.name,
        onValueChange = viewModel::onCaptionPresetNameChanged,
        label = { Text(stringResource(R.string.label_caption_preset_name)) },
        supportingText = { Text(stringResource(R.string.settings_caption_preset_name_hint), fontSize = 12.sp) },
        singleLine = true,
        enabled = uiState.dayCountEnabled,  // 未启用日期文案时不可编辑
        modifier = Modifier.fillMaxWidth()
    )

    Spacer(modifier = Modifier.height(8.dp))

    // 起始日期：点击打开系统日期选择器
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = stringResource(R.string.label_day_count_start),
            fontSize = 14.sp,
            modifier = Modifier.weight(1f)
        )
        TextButton(
            onClick = { showDatePicker = true },
            enabled = uiState.dayCountEnabled  // 未启用时不可选
        ) {
            Text(startDateLabel, fontSize = 15.sp)
        }
    }

    // 文案模板输入：{0} 会被替换为天数
    OutlinedTextField(
        value = captionPreset.text,
        onValueChange = viewModel::onDayCountTextChanged,
        label = { Text(stringResource(R.string.label_day_count_text)) },
        supportingText = { Text(stringResource(R.string.settings_day_count_text_hint), fontSize = 12.sp) },
        singleLine = true,
        enabled = uiState.dayCountEnabled,  // 未启用时不可编辑
        modifier = Modifier.fillMaxWidth()
    )

    // 年月日格式开关：开启后 {0} 替换为 X年X个月X天，按需省略高位单位
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        // 左侧标题与说明
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.label_caption_ymd),
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_caption_ymd_hint),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // 右侧开关：仅对当前配置生效
        Switch(
            checked = captionPreset.yearMonthDay,
            onCheckedChange = viewModel::onCaptionYmdChanged,
            enabled = uiState.dayCountEnabled  // 未启用日期文案时不可切换
        )
    }

    // 当前文案实时预览：开关/模板/起始时间变化后可直接确认最终文本
    if (uiState.dayCountEnabled) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = uiState.captionPreview
                ?.let { stringResource(R.string.label_caption_preview, it) }  // 已有文案时展示结果
                ?: stringResource(R.string.caption_preview_unavailable),  // 无法生成时说明原因
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    Spacer(modifier = Modifier.height(12.dp))

    // 字体格式：斜体 / 加粗
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = stringResource(R.string.label_caption_style),
            fontSize = 14.sp,
            modifier = Modifier.weight(1f)
        )
        FilterChip(
            selected = captionPreset.italic,
            onClick = { viewModel.onCaptionItalicChanged(!captionPreset.italic) },  // 切换斜体
            label = { Text(stringResource(R.string.label_italic), fontSize = 13.sp) },
            enabled = uiState.dayCountEnabled,
            modifier = Modifier.padding(end = 8.dp)
        )
        FilterChip(
            selected = captionPreset.bold,
            onClick = { viewModel.onCaptionBoldChanged(!captionPreset.bold) },  // 切换加粗
            label = { Text(stringResource(R.string.label_bold), fontSize = 13.sp) },
            enabled = uiState.dayCountEnabled
        )
    }

    // 字号：相对风格默认字号的倍数
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(R.string.label_caption_size), fontSize = 14.sp)
        Spacer(modifier = Modifier.width(8.dp))
        Slider(
            value = captionPreset.sizeScale,
            onValueChange = viewModel::onCaptionSizeChanged,  // 拖动实时更新百分比
            onValueChangeFinished = viewModel::onCaptionSizeChangeFinished,  // 松手后重新渲染
            valueRange = 0.5f..1.5f,  // 50% - 150%
            enabled = uiState.dayCountEnabled,
            modifier = Modifier.weight(1f)
        )
        Text("${(captionPreset.sizeScale * 100).toInt()}%", fontSize = 12.sp)
    }

    Spacer(modifier = Modifier.height(16.dp))
    HorizontalDivider()  // 日期文案与统一风格之间的分隔线
    Spacer(modifier = Modifier.height(16.dp))

    // 统一水印文字风格：开启后各水印行使用相同的字体格式、字间距与透明度
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        // 左侧标题与说明
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_unify_style),
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_unify_style_hint),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // 右侧开关
        Switch(
            checked = uiState.unifyStyleEnabled,
            onCheckedChange = viewModel::onUnifyStyleEnabledChanged
        )
    }

    Spacer(modifier = Modifier.height(8.dp))

    // 生效的相框风格：可多选，未勾选的风格保持原有主次排版
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = stringResource(R.string.label_unify_apply),
            fontSize = 14.sp
        )
        Spacer(modifier = Modifier.width(8.dp))
        FrameStyle.entries.forEach { style ->
            val selected = style in uiState.unifyStyles  // 该风格是否已勾选
            FilterChip(
                selected = selected,
                onClick = { viewModel.onUnifyStyleToggled(style, !selected) },  // 切换该风格
                label = { Text(style.label, fontSize = 13.sp) },
                enabled = uiState.unifyStyleEnabled,
                modifier = Modifier.padding(end = 8.dp)
            )
        }
    }

    // 日期选择弹窗
    if (showDatePicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = captionPreset.start?.times(86_400_000L)  // epochDay 转毫秒，未设置时为空
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    // 选中的毫秒为 UTC 零点，整除得到 epochDay
                    pickerState.selectedDateMillis?.let { viewModel.onDayCountStartChanged(it / 86_400_000L) }
                    showDatePicker = false
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        ) {
            DatePicker(state = pickerState)
        }
    }
}

/** 设置页·保存位置分区：自定义目录展示 / 选择 / 恢复默认 + 导出文件名前缀 */
@Composable
private fun SaveLocationSettingsSection(
    uiState: FrameUiState,
    viewModel: PhotoFrameViewModel,
    onPickDir: () -> Unit
) {
    Text(
        text = stringResource(R.string.settings_save_location_title),
        style = MaterialTheme.typography.titleMedium
    )
    Spacer(modifier = Modifier.height(16.dp))

    // 当前保存位置
    Text(stringResource(R.string.label_save_location), fontSize = 14.sp)
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = if (uiState.saveTreeUri == null) stringResource(R.string.save_location_default) else uiState.saveDirLabel,
        fontSize = 16.sp,
        style = MaterialTheme.typography.bodyLarge
    )

    // 授权被系统撤销时提示重新选择
    if (uiState.saveTreeUri != null && !uiState.saveDirGranted) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.save_location_revoked),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.error
        )
    }

    Spacer(modifier = Modifier.height(16.dp))

    // 操作按钮：选择目录 / 恢复默认
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = onPickDir) {
            Text(stringResource(R.string.action_pick_dir))
        }
        if (uiState.saveTreeUri != null) {
            Spacer(modifier = Modifier.width(12.dp))
            TextButton(onClick = viewModel::onResetSaveDir) {
                Text(stringResource(R.string.action_reset_dir))
            }
        }
    }

    Spacer(modifier = Modifier.height(20.dp))

    // 行为说明：自定义目录与相册索引的关系
    Text(
        text = stringResource(R.string.save_location_hint),
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Spacer(modifier = Modifier.height(20.dp))
    HorizontalDivider()  // 保存位置与文件名前缀之间的分隔
    Spacer(modifier = Modifier.height(16.dp))

    // 导出文件名前缀：留空即用默认前缀，非法字符在拼文件名时才过滤
    OutlinedTextField(
        value = uiState.fileNamePrefix,
        onValueChange = viewModel::onFileNamePrefixChanged,
        label = { Text(stringResource(R.string.file_prefix_label)) },
        placeholder = { Text(DEFAULT_FILE_PREFIX) },  // 留空时实际生效的默认前缀，直接复用常量避免文案与代码漂移
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(6.dp))
    // 直接展示净化后的前缀，用户能立刻看出输入是否被系统接受
    Text(
        text = stringResource(R.string.file_prefix_sample, sanitizeFilePrefix(uiState.fileNamePrefix)),
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(6.dp))
    Text(
        text = stringResource(R.string.file_prefix_hint),
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
fun EmptyState(onSelectClick: () -> Unit, onCollageClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = stringResource(R.string.empty_state_title),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.headlineMedium
        )

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onSelectClick,
            shape = RoundedCornerShape(50),
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            Text(stringResource(R.string.select_image), fontSize = 18.sp)
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 拼图入口：多张图自由摆放
        OutlinedButton(
            onClick = onCollageClick,
            shape = RoundedCornerShape(50),
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            Text(stringResource(R.string.action_collage), fontSize = 18.sp)
        }
    }
}
