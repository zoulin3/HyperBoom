package com.hyperboom.ui

import com.hyperboom.core.SystemLongPress
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hyperboom.R
import com.hyperboom.service.BoomRunService
import com.hyperboom.service.SearchEngines
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.OverlaySpinnerPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import androidx.compose.foundation.layout.size
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward

/**
 * 炸开设置页。
 *
 * 所有改动都立刻落盘并通知运行中的服务热更新（[BoomRunService.refresh]），
 * 不需要用户重启服务 —— 改完时长马上生效。
 */
@Composable
fun BoomSettingsPage(
    settings: AppSettings,
    title: String,
    listState: androidx.compose.foundation.lazy.LazyListState,
    topSpace: Dp,
    bottomSpace: Dp,
    onOpenOrbTune: () -> Unit = {},
) {
    val context = LocalContext.current

    PageColumn(title = title, listState = listState, topSpace = topSpace, bottomSpace = bottomSpace) {
        /*
         * 识别球参数入口。
         *
         * 这里是**一级入口**，点开是二级页（Route.OrbTune），不是向下展开 ——
         * 参数多（尺寸、外观、手感、压暗、呼吸），展开会把这一页撑得很长，
         * 改一个值要来回滚。右箭头提示这一行会跳页。
         */
        item { SmallTitle(text = "识别球") }
        item {
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                top.yukonga.miuix.kmp.basic.BasicComponent(
                    title = "识别球参数",
                    summary = "外观、动画与手感",
                    onClick = onOpenOrbTune,
                    endActions = {
                        top.yukonga.miuix.kmp.basic.Icon(
                            imageVector = top.yukonga.miuix.kmp.icon.MiuixIcons.Demibold.ChevronForward,
                            contentDescription = null,
                            tint = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.size(SETTINGS_ICON_SIZE),
                        )
                    },
                )
            }
        }

        /*
         * 设置页顶部给一条状态提示。
         * 总开关在「状态」页，但用户在设置页找不到入口时会以为没有开关。
         * 这里点一下直接跳回去，减少迷路。
         */
        if (!settings.masterEnabled) {
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    top.yukonga.miuix.kmp.basic.BasicComponent(
                        title = "长按炸开当前是关闭的",
                        summary = "去「状态」页打开总开关后，这里的设置才会生效",
                    )
                }
            }
        }

        item { SmallTitle(text = stringResource(R.string.section_gesture)) }
        item {
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                /*
                 * ==================== 手势参数（合并后只有 3 项）====================
                 *
                 * 之前这里有 5 个滑块，其中两对是重复的：
                 * - 「长按时长」与「拇指额外停留」都只是在拉长触发时间；
                 * - 「位移容差」与「拇指抖动容差」都只是在限制手指乱动。
                 *
                 * 用户明确反馈"全是重复的功能"，所以合并：
                 * 1. 长按触发时长 —— 唯一的时间判据（原「额外停留」并入此项）
                 * 2. 手指抖动容差 —— 唯一的位移判据（原「位移容差」并入此项）
                 * 3. 按下即炸开关 —— 替代原来的"是否等待拖动"
                 */
                SliderPreference(
                    title = "长按触发时长",
                    summary = "按住多久开始识别",
                    value = settings.longPressMs.toFloat(),
                    valueRange = 300f..3000f,
                    steps = 26,
                    valueText = "${settings.longPressMs} ms",
                    onValueChange = { settings.persistLongPress(it.toInt()) },
                    onValueChangeFinished = { BoomRunService.refresh(context) },
                )
                /*
                 * ==================== 系统长按延迟（与系统菜单共存）====================
                 *
                 * 这是**真正解决冲突**的那一项，而且不需要 hook 任何东西。
                 *
                 * 原理：我们的长按识别是"旁听"触摸，系统自己的长按照常进行。
                 * 把系统的长按延迟调大之后，普通按住（短于该值）不会触发系统菜单，
                 * 用户按得足够久才由我们接管 —— 两者在时间上自然错开。
                 *
                 * 值存在 Settings.Secure.long_press_timeout，
                 * 写入需要 WRITE_SECURE_SETTINGS，本应用靠 root 写。
                 */
                SystemLongPressPreference()
                SliderPreference(
                    title = "手指抖动容差",
                    summary = "按住时允许的移动距离",
                    value = settings.slopPx.toFloat(),
                    valueRange = 10f..120f,
                    steps = 21,
                    valueText = "${settings.slopPx} px",
                    onValueChange = { settings.persistSlop(it.toInt()) },
                    onValueChangeFinished = { BoomRunService.refresh(context) },
                )
                SwitchPreference(
                    title = stringResource(R.string.haptic_feedback),
                    summary = stringResource(R.string.haptic_feedback_summary),
                    checked = settings.haptic,
                    onCheckedChange = {
                        settings.persistHaptic(it)
                        /*
                         * 震动在服务侧读取。不通知服务的话，
                         * 已经常驻的服务仍用启动时读到的快照 ——
                         * 表现为"关掉震动还是会震"。
                         */
                        BoomRunService.refresh(context)
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.expand_on_drag),
                    summary = stringResource(R.string.expand_on_drag_summary),
                    checked = settings.expandOnDrag,
                    onCheckedChange = {
                        settings.persistExpandOnDrag(it)
                        /* 拖动扩选决定"按下就炸"还是"松手才炸"，必须热更新， */
                        /* 否则要等下次重启服务才生效。 */
                        BoomRunService.refresh(context)
                    },
                )
            }
        }

        // The floating-ball option is hidden only. Its preference and controller
        // remain unchanged for future use; do not force its value off/on here.

        item { SmallTitle(text = "搜索引擎") }
        item {
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                OverlaySpinnerPreference(
                    title = "网页搜索",
                    items = SearchEngines.webNames.map { DropdownItem(text = it) },
                    selectedIndex = settings.webSearchEngine,
                    onSelectedIndexChange = { settings.persistWebSearchEngine(it) },
                )
                OverlaySpinnerPreference(
                    title = "词典搜索",
                    items = SearchEngines.dictNames.map { DropdownItem(text = it) },
                    selectedIndex = settings.dictSearchEngine,
                    onSelectedIndexChange = { settings.persistDictSearchEngine(it) },
                )
            }
        }

    }
}

/**
 * 系统长按延迟控件。
 *
 * ## 为什么单独做组件
 * 它的值不在本应用 SharedPreferences 里，而在 `Settings.Secure`，
 * 且每次修改都要 root 写入 + 回读校验，与普通滑块的生命周期不同。
 *
 * ## 交互
 * - 拖动即写入（带 300ms 防抖，避免拖动过程中疯狂调 su）；
 * - 单独一个"恢复默认"按钮，方便随时还原；
 * - 顶部显示**当前实际生效值**（读自系统），而不是滑块状态 ——
 *   万一写入被 ROM 拒绝，用户能立刻看出来。
 */
@Composable
private fun SystemLongPressPreference() {
    val context = LocalContext.current

    /*
     * ==================== 三个状态各自的分工 ====================
     *
     * 之前拖动不跟手，根因是**滑块的 value 绑错了变量**：
     * - 滑块 value 绑的是 `current`（从系统读回的真实值）；
     * - 拖动时改的是 `pending`；
     * - `current` 要等 300ms 防抖 + root 写入 + 回读后才更新。
     *
     * 于是拖动过程中滑块显示值一直不动，看起来就是"不跟手"。
     *
     * 现在拆成三层：
     * - [slider]：**手指即时位置**，滑块直接绑它 → 拖动绝对跟手；
     * - [applied]：系统里**真实生效**的值，只有写入成功才更新；
     * - [status]：写入失败的提示。
     *
     * 用户看到滑块跟着手指走；落定后才去写系统，
     * 写成功就把 applied 同步过来，写失败就回退滑块并提示。
     */
    var slider by remember { mutableFloatStateOf(SystemLongPress.read(context).toFloat()) }
    var applied by remember { mutableIntStateOf(SystemLongPress.read(context)) }
    var status by remember { mutableStateOf<String?>(null) }

    /* 挂载时对齐一次真实值（用户可能在系统设置里改过）。 */
    LaunchedEffect(Unit) {
        val real = SystemLongPress.read(context)
        applied = real
        slider = real.toFloat()
    }

    /*
     * 防抖写入。
     *
     * key 用 slider：拖动过程中它一直在变，LaunchedEffect 会被反复取消重启，
     * 于是**只有手指停下 300ms 后**才真正执行一次 su 命令 ——
     * 既保证跟手，又不会在拖动中疯狂调用 root。
     */
    LaunchedEffect(slider) {
        val target = slider.toInt()
        /* 和已生效值相同就不必再写。 */
        if (target == applied) return@LaunchedEffect
        kotlinx.coroutines.delay(300)
        val ok = withContext(Dispatchers.IO) { SystemLongPress.write(target) }
        if (ok) {
            applied = SystemLongPress.read(context)
            status = null
        } else {
            /*
             * 写入失败：把滑块拉回真实值，让用户一眼看出没生效，
             * 而不是让它停在"以为成功了"的位置。
             */
            slider = SystemLongPress.read(context).toFloat()
            status = "写入失败（需要 root 权限）"
        }
    }

    SliderPreference(
        title = "系统长按延迟",
        summary = "调大可避免系统菜单抢先弹出",
        /* 绑定 slider：手指拖到哪，滑块就在哪。 */
        value = slider,
        valueRange = SystemLongPress.RANGE.first.toFloat()..SystemLongPress.RANGE.last.toFloat(),
        steps = 27,
        valueText = "${slider.toInt()} ms",
        onValueChange = { slider = it },
        onValueChangeFinished = { },
    )
    status?.let {
        Text(
            text = it,
            color = androidx.compose.ui.graphics.Color(0xFFD9534F),
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        Text(
            text = "恢复默认（${SystemLongPress.DEFAULT_MS} ms）",
            color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.primary,
            fontSize = 12.sp,
            modifier = Modifier.clickable {
                /* 只改 slider，写入交给上面那个防抖 effect 统一处理。 */
                slider = SystemLongPress.DEFAULT_MS.toFloat()
            },
        )
    }
}
