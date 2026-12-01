package com.hyperboom.ui.overlay

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * 搜索面板（**完全重写版**）。
 *
 * ## 为什么推倒重来
 *
 * 旧实现 1123 行，把「焦点」「输入法」「WebView 生命周期」「触摸拦截」
 * 四件事缠在一起，导致：
 *
 * - 输入框拿到焦点后 3~10ms 就被抢走（日志实测几十次）；
 * - 抢焦点的来源有 `Box.clickable`、WebView 的 `requestFocus`、
 *   父容器的 `descendantFocusability` 三处，改一处就会被另一处覆盖。
 *
 * 新实现的原则：
 *
 * 1. **WebView 永不主动抢焦点** —— 只在用户点击它的区域时才拿；
 * 2. **输入框是窗口里唯一的焦点入口** —— 没有其他可聚焦控件与它竞争；
 * 3. **窗口可聚焦在面板建立时一次做完** —— 不在输入过程中反复切 flags；
 * 4. **键盘只通过 `keyboardController` 弹** —— 不用 IMM + 宿主 View 那套。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SearchPanel(
    state: SearchState,
    onClose: () -> Unit,
    onNeedWindowFocus: () -> Unit = {},
) {
    val translating = state.kind == com.hyperboom.service.SearchEngines.KIND_TRANSLATE
    fun submissionUrl(text: String): String = if (translating) {
        com.hyperboom.service.SearchEngines.buildTranslateUrl(text)
    } else {
        buildSearchUrl(state.url, text)
    }
    var query by remember(state.url) { mutableStateOf(state.query) }
    var url by remember(state.url) { mutableStateOf(state.url) }
    var progress by remember(state.url) { mutableIntStateOf(0) }
    var loading by remember(state.url) { mutableStateOf(true) }
    var canGoBack by remember { mutableStateOf(false) }

    val keyboard = LocalSoftwareKeyboardController.current

    /* 翻译页只预填一次：页面内导航（提交表单后）不能重复注入，否则会把用户改过的内容覆盖掉。 */
    val translateInjected = remember(state.url) { java.util.concurrent.atomic.AtomicBoolean(false) }

    /* WebView 实例只创建一次，不放进 Compose 状态（避免赋值即重组）。 */
    val webHolder = remember { arrayOfNulls<WebView>(1) }

    /*
     * 面板一出现就把窗口切成可聚焦。
     *
     * 浮层平时是 FLAG_NOT_FOCUSABLE（不抢宿主焦点）；输入法 attach 必须可聚焦。
     * 等用户点输入框再切会有一段空档，表现就是「第一次点没反应」。
     * 这里一次做完，之后全程不再碰窗口 flags。
     */
    LaunchedEffect(Unit) {
        runCatching { onNeedWindowFocus() }
    }

    /* 离开时收键盘，避免面板关了键盘还挂着。 */
    DisposableEffect(Unit) {
        onDispose {
            keyboard?.hide()
            webHolder[0]?.destroy()
            webHolder[0] = null
        }
    }

    /*
     * ==================== 小窗尺寸 ====================
     *
     * 重写时误用了 fillMaxSize，把搜索窗撑成了全屏。
     * 现在恢复成和以前一致：
     * - 屏幕宽 78%、高 56%（`SEARCH_PANEL_WIDTH/HEIGHT`）；
     * - 圆角与词块面板一致（`devicePanelCorner()`）；
     * - 居中显示，外层留出空隙能看到下面的选词面板。
     */
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
    Column(
        modifier = Modifier
            .width((config.screenWidthDp * SEARCH_PANEL_WIDTH).dp)
            .height((config.screenHeightDp * SEARCH_PANEL_HEIGHT).dp)
            .clip(RoundedCornerShape(devicePanelCorner()))
            .background(PanelColors.surface),
    ) {
        /* ==================== 顶部：返回 + 输入框 + 关闭 ==================== */
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIconButton(
                text = "‹",
                enabled = canGoBack,
                onClick = {
                    webHolder[0]?.let { if (it.canGoBack()) it.goBack() }
                },
            )
            Spacer(Modifier.width(8.dp))

            /*
             * 输入框容器：只负责画背景和圆角，**不加任何 clickable**。
             *
             * 旧实现给这层加了 clickable，它本身是可聚焦控件，
             * 按下时先抢焦点，把 BasicTextField 踢掉 —— 这是焦点循环的来源之一。
             */
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(PanelColors.divider.copy(alpha = 0.18f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    textStyle = TextStyle(
                        color = PanelColors.primaryText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    cursorBrush = SolidColor(PanelColors.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            val text = if (translating) query else query.trim()
                            if (text.isNotEmpty()) {
                                url = submissionUrl(text)
                                loading = true
                                progress = 0
                            }
                            keyboard?.hide()
                        },
                    ),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                BasicText(
                                    text = if (translating) "输入待翻译文本" else "输入搜索词",
                                    style = TextStyle(
                                        color = PanelColors.primaryText.copy(alpha = 0.45f),
                                        fontSize = 13.sp,
                                    ),
                                )
                            }
                            inner()
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
                /* 提交按钮：点它等于按键盘上的搜索键。 */
                BasicText(
                    text = if (translating) "翻译" else "搜索",
                    style = TextStyle(
                        color = PanelColors.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .noFocusClick {
                            val text = if (translating) query else query.trim()
                            if (text.isNotEmpty()) {
                                url = submissionUrl(text)
                                loading = true
                                progress = 0
                            }
                            keyboard?.hide()
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }

            Spacer(Modifier.width(8.dp))
            RoundIconButton(text = "✕", enabled = true, onClick = onClose)
        }

        /* ==================== 进度条 ==================== */
        /*
         * 进度条：项目没有 material3 依赖，自己画一个。
         * 底轨 + 按进度撑宽的实心条，2dp。
         */
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(PanelColors.divider.copy(alpha = 0.2f)),
        ) {
            if (loading && progress in 1..99) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.coerceIn(0, 100) / 100f)
                        .height(2.dp)
                        .background(PanelColors.accent),
                )
            }
        }

        /* ==================== WebView ==================== */
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            factory = { ctx ->
                WebView(ctx).apply {
                    /*
                     * 关键：**不在这里 requestFocus()**。
                     *
                     * 旧实现 attach 后无条件 requestFocus + requestFocusFromTouch，
                     * 而它一定晚于输入框的焦点请求，于是每次都把输入框踢掉
                     * （日志里 `holder=WebView` 就是它）。
                     *
                     * 现在只在用户真点到网页区域时才由触摸事件给焦点 ——
                     * 那条路径由系统自己完成，不需要我们插手。
                     */
                    isFocusable = true
                    isFocusableInTouchMode = true

                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        builtInZoomControls = false
                        displayZoomControls = false
                        /* 一部分站点按桌面 UA 才给完整搜索结果。 */
                        userAgentString = userAgentString
                    }

                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(v: WebView?, u: String?, favicon: Bitmap?) {
                            loading = true
                            progress = 5
                            canGoBack = v?.canGoBack() == true
                        }

                        override fun onPageFinished(v: WebView?, u: String?) {
                            loading = false
                            progress = 100
                            canGoBack = v?.canGoBack() == true
                            /*
                             * ==================== 翻译页：把选区文字填进去 ====================
                             *
                             * 有道移动版靠一个 POST 表单提交（textarea name=inputtext），
                             * **不会**从 URL 读参数预填 —— 只打开页面的话输入框是空的，
                             * 用户还得自己再打一遍字，那这个入口就白做了。
                             *
                             * 这里在页面加载完成后注入一小段脚本：
                             * 1. 把文字写进 #inputText；
                             * 2. 派发 input/keyup，触发站点自己的联想/翻译逻辑；
                             * 3. 若 700ms 后结果区仍为空，再提交表单兜底。
                             *
                             * 只在**翻译模式**、且每次打开只注入一次；文字用
                             * JSONObject.quote 转义，避免引号/换行把脚本拼坏。
                             */
                            if (translating && v != null && translateInjected.compareAndSet(false, true)) {
                                val literal = org.json.JSONObject.quote(state.query)
                                val script = """
                                    (function(){
                                      var t=document.getElementById('inputText');
                                      if(!t) return 'no-field';
                                      if(!t.value || !t.value.length){ t.value=$literal; }
                                      t.dispatchEvent(new Event('input',{bubbles:true}));
                                      t.dispatchEvent(new Event('keyup',{bubbles:true}));
                                      setTimeout(function(){
                                        try{
                                          var r=document.getElementById('translateResult');
                                          var f=document.forms['translate'];
                                          if(f && (!r || !r.innerText || r.innerText.trim().length===0)) f.submit();
                                        }catch(e){}
                                      },700);
                                      return 'ok';
                                    })()
                                """.trimIndent()
                                v.evaluateJavascript(script) { result ->
                                    com.hyperboom.core.BoomLog.i("Search", "translate prefill -> $result")
                                }
                            }
                        }

                        /*
                         * 加载失败必须留证据。
                         *
                         * 之前这里没有 onReceivedError，失败时 WebView 只自己显示一张
                         * 「无法访问此网站」，应用日志里一条都没有 —— 排查时分不清是
                         * 网络问题、缺 INTERNET 权限，还是站点拒绝。现在按错误码落盘。
                         */
                        override fun onReceivedError(
                            v: WebView?,
                            request: android.webkit.WebResourceRequest?,
                            error: android.webkit.WebResourceError?,
                        ) {
                            if (request?.isForMainFrame != true) return
                            com.hyperboom.core.BoomLog.w(
                                "Search",
                                "webview main frame failed code=${error?.errorCode} " +
                                    "desc=${error?.description} url=${request.url}",
                            )
                        }
                    }

                    webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onProgressChanged(v: WebView?, newProgress: Int) {
                            progress = newProgress
                            if (newProgress >= 100) loading = false
                        }
                    }

                    webHolder[0] = this
                    loadUrl(url)
                }
            },
            update = { wv ->
                /* url 变了才加载，避免每次重组都 reload。 */
                if (wv.url != url) wv.loadUrl(url)
            },
        )
    }
    }
}

/** 小圆形图标按钮（返回 / 关闭），不抢焦点。 */
@Composable
private fun RoundIconButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .noFocusClick(enabled, onClick),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                color = PanelColors.primaryText.copy(alpha = if (enabled) 0.9f else 0.3f),
                fontSize = 16.sp,
            ),
        )
    }
}

/**
 * 「点击但不抢焦点」的修饰符。
 *
 * Compose 的 `clickable` 自带 focusable 语义，会在按下时申请焦点。
 * 在浮层里这会把输入框的焦点抢走（旧代码的循环就是这么来的）。
 *
 * 这里用 `pointerInput` 只处理点击，**完全不涉及焦点**。
 */
private fun Modifier.noFocusClick(onClick: () -> Unit): Modifier =
    this.then(
        Modifier.androidxPointerTap { onClick() },
    )

private fun Modifier.noFocusClick(enabled: Boolean, onClick: () -> Unit): Modifier =
    if (enabled) noFocusClick(onClick) else this

/**
 * 只处理「点击」的 pointerInput 封装。
 *
 * 用 `detectTapGestures` 而不是 `clickable`：后者会申请焦点、
 * 会走语义树的 focusable，正是我们要避开的东西。
 */
private fun Modifier.androidxPointerTap(onClick: () -> Unit): Modifier =
    this.pointerInput(onClick) {
        detectTapGestures(onTap = { onClick() })
    }

/** 搜索小窗占屏幕的比例：宽 78%、高 56%（与旧版一致）。 */
private const val SEARCH_PANEL_WIDTH = 0.78f
private const val SEARCH_PANEL_HEIGHT = 0.56f

/**
 * 按原 url 反推搜索引擎，换成新关键词重新拼地址。
 *
 * 面板里只有原始 url，没有「第几个引擎」；按 host 反推即可，
 * 反推不到就退回必应。
 */
private fun buildSearchUrl(original: String, query: String): String {
    val q = runCatching { java.net.URLEncoder.encode(query, "UTF-8") }.getOrDefault(query)
    return when {
        original.contains("youdao") -> "https://m.youdao.com/dict?q=$q"
        original.contains("iciba") -> "https://www.iciba.com/$q"
        original.contains("dict.cn") -> "https://m.dict.cn/$q"
        original.contains("bing.com/dict") -> "https://cn.bing.com/dict/?q=$q"
        original.contains("zh.wikipedia.org") ->
            "https://zh.wikipedia.org/wiki/Special:Search?search=$q"
        original.contains("wapbaike") -> "https://wapbaike.baidu.com/search/word?word=$q"
        original.contains("bing.com") -> "https://www.bing.com/search?q=$q"
        original.contains("google.") -> "https://www.google.com/search?q=$q"
        original.contains("duckduckgo") -> "https://duckduckgo.com/?q=$q"
        original.contains("baidu.com") -> "https://www.baidu.com/s?wd=$q"
        else -> "https://www.bing.com/search?q=$q"
    }
}
