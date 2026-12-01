package com.hyperboom.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.R
import com.hyperboom.core.DeviceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Neutral black/white hero and compact license list. This does not change the
 * launcher icon, capture implementation, privacy behavior or app preferences.
 */
@Composable
fun AboutPage(onBack: () -> Unit, onOpen: (Route) -> Unit = {}) {
    val context = LocalContext.current
    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val background = if (dark) Color.Black else Color.White
    val foreground = if (dark) Color.White else Color.Black
    val cardColor = if (dark) Color(0xFF191919) else Color(0xFFF1F1F1)
    val topSpace = rememberStatusBarHeight() + TOPBAR_HEIGHT
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listState = rememberLazyListState()
    val version = remember(context) { DeviceInfo.versionName() }
    val iconFilter = remember(dark) { monochromeIconFilter(dark) }
    Box(Modifier.fillMaxSize().background(background)) {
        PageColumn(listState = listState, topSpace = topSpace, bottomSpace = bottom + 24.dp) {
            item(key = "about-hero") {
                Column(
                    Modifier.fillMaxWidth().padding(top = 80.dp, bottom = 60.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_guide_app),
                        contentDescription = "应用图标",
                        colorFilter = iconFilter,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(112.dp).clip(RoundedCornerShape(28.dp))
                            .border(1.dp, foreground.copy(alpha = 0.12f), RoundedCornerShape(28.dp)),
                    )
                    Spacer(Modifier.height(24.dp))
                    Text("HyperBoom", color = foreground, fontSize = 36.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    Text("v$version", color = foreground.copy(alpha = 0.65f), fontSize = 17.sp)
                }
            }
            item(key = "about-implementation") {
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 20.dp),
                    colors = CardDefaults.defaultColors(color = cardColor, contentColor = foreground)) {
                    BasicComponent {
                        Text("实现", color = foreground, fontWeight = FontWeight.Medium, fontSize = 18.sp)
                        Text("长按取词 · 离线识别", color = foreground.copy(alpha = 0.6f), fontSize = 14.sp)
                    }
                }
            }
            item(key = "about-license-title") {
                Text("开放源代码许可", color = foreground.copy(alpha = 0.6f), fontSize = 15.sp,
                    fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 30.dp, vertical = 10.dp))
            }
            item(key = "about-license-card") {
                Card(Modifier.padding(horizontal = 16.dp), cornerRadius = 24.dp,
                    colors = CardDefaults.defaultColors(color = cardColor, contentColor = foreground)) {
                    for (library in OpenSourceCredits.libraries) {
                        BasicComponent(
                            insideMargin = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
                            onClick = { onOpen(Route.License(library.id)) },
                            endActions = {
                                Icon(MiuixIcons.Demibold.ChevronForward, contentDescription = null,
                                    tint = foreground, modifier = Modifier.size(SETTINGS_ICON_SIZE))
                            },
                        ) {
                            Text(library.name, color = foreground, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                            Text(library.license, color = foreground.copy(alpha = 0.6f), fontSize = 13.sp)
                            Text(library.repository.removePrefix("https://"), color = foreground.copy(alpha = 0.6f), fontSize = 13.sp)
                        }
                    }
                }
            }
        }
        DetailTopBar(title = "关于", onBack = onBack,
            titleAlpha = if (listState.firstVisibleItemIndex > 0) 1f else 0f,
            backgroundColor = background, foregroundColor = foreground, showRestart = false,
            modifier = Modifier.align(Alignment.TopCenter))
    }
}

/** The real app asset, monochrome in this page only. No colored/gradient surface
 * and no fabricated author or project URL from the reference screenshot.
 */
private fun monochromeIconFilter(dark: Boolean): ColorFilter {
    val scale = if (dark) 3f else -3f
    val offset = if (dark) -100f else 355f
    return ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
        0.2126f * scale, 0.7152f * scale, 0.0722f * scale, 0f, offset,
        0.2126f * scale, 0.7152f * scale, 0.0722f * scale, 0f, offset,
        0.2126f * scale, 0.7152f * scale, 0.0722f * scale, 0f, offset,
        0f, 0f, 0f, 1f, 0f,
    )))
}

@Composable
fun OpenSourceLicensePage(libraryId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val library = OpenSourceCredits.find(libraryId)
    val uriHandler = LocalUriHandler.current
    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val background = if (dark) Color.Black else Color.White
    val foreground = if (dark) Color.White else Color.Black
    val listState = rememberLazyListState()
    val topSpace = rememberStatusBarHeight() + TOPBAR_HEIGHT
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var paragraphs by remember(libraryId) { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(libraryId) {
        paragraphs = withContext(Dispatchers.IO) {
            library?.assets.orEmpty().flatMap { asset ->
                runCatching { context.assets.open(asset).bufferedReader().use { it.readText() }.split("\n\n") }
                    .getOrElse { listOf("许可文本暂时不可用") }
            }.filter { it.isNotBlank() }
        }
    }
    Box(Modifier.fillMaxSize().background(background)) {
        PageColumn(title = library?.name ?: "开源许可", listState = listState, topSpace = topSpace, bottomSpace = bottom + 24.dp) {
            library?.let { entry ->
                item {
                    BasicComponent(onClick = { uriHandler.openUri(entry.repository) }) {
                        Text(entry.license, color = foreground, fontSize = 18.sp)
                        Text(entry.repository, color = foreground.copy(alpha = 0.6f), fontSize = 13.sp)
                    }
                }
            }
            items(paragraphs) { paragraph ->
                SelectionContainer {
                    Text(paragraph, color = foreground, fontSize = 13.sp, lineHeight = 19.sp,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
                }
            }
        }
        DetailTopBar(title = library?.name ?: "开源许可", onBack = onBack,
            backgroundColor = background, foregroundColor = foreground, showRestart = false,
            modifier = Modifier.align(Alignment.TopCenter))
    }
}
