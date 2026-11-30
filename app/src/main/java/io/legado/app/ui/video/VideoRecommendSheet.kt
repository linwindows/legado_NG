package io.legado.app.ui.video

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.data.entities.RssArticle
import io.legado.app.data.entities.RssSource
import io.legado.app.help.subtitle.VideoMetaHelp
import io.legado.app.ui.design.components.compose.NgDrawerDragHandle
import io.legado.app.ui.design.components.compose.NgDrawerDragHandleVariant
import kotlinx.coroutines.launch

/**
 * 播放页类型面板：类型标签点击搜索，自动展示首个类型的相似推荐，点结果切播。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoRecommendSheet(
    meta: VideoMetaHelp.Meta,
    source: RssSource?,
    onOpen: (RssArticle) -> Unit,
    onDone: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = videoContentColors()
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var articles by remember { mutableStateOf<List<RssArticle>>(emptyList()) }
    var mode by remember { mutableStateOf("") } // 记录当前是推荐还是搜索，用于标题

    fun load(tag: VideoMetaHelp.Tag) {
        val src = source
        if (src == null) {
            error = "当前视频不是订阅源视频"
            return
        }
        scope.launch {
            loading = true
            error = null
            mode = "相似推荐 · ${tag.name}"
            try {
                articles = VideoMetaHelp.recommend(src, tag)
                if (articles.isEmpty()) error = "没有找到同类型视频"
            } catch (e: Exception) {
                articles = emptyList()
                error = "推荐失败：${e.message}"
            } finally {
                loading = false
            }
        }
    }

    fun search(keyword: String) {
        val src = source
        if (src == null) {
            error = "当前视频不是订阅源视频"
            return
        }
        scope.launch {
            loading = true
            error = null
            mode = "搜索 · $keyword"
            try {
                articles = VideoMetaHelp.search(src, keyword)
                if (articles.isEmpty()) error = "没有找到相关视频"
            } catch (e: Exception) {
                articles = emptyList()
                error = "搜索失败：${e.message}"
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        meta.tags.firstOrNull()?.let { load(it) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 480.dp,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        containerColor = colors.surface,
        contentColor = colors.content,
        tonalElevation = 0.dp,
        contentWindowInsets = { WindowInsets.safeDrawing },
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, bottom = 16.dp)) {
            NgDrawerDragHandle(Modifier.padding(top = 8.dp), variant = NgDrawerDragHandleVariant.COMPACT)
            Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.CenterStart) {
                Text(if (mode.isBlank()) "推荐与标签" else mode,
                    color = colors.content, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            }
            if (meta.tags.isNotEmpty()) {
                Text("类型标签（点击搜索）", color = colors.muted, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp))
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 简单换行芯片
                    FlowRowSafe(meta.tags) { tag -> TagChip(tag.name, colors) { search(tag.name) } }
                }
            } else {
                Text("当前视频没有类型标签（源在解析详情时未抓到）", color = colors.muted,
                    fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
            error?.let {
                Text(it, Modifier.padding(top = 10.dp), color = colors.accent, fontSize = 13.sp, lineHeight = 18.sp)
            }
            if (loading) {
                Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = colors.accent)
                }
            }
            if (!loading && articles.isNotEmpty()) {
                Text("${articles.size} 条，点击切播", Modifier.padding(top = 12.dp),
                    color = colors.muted, fontSize = 12.sp)
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    articles.forEach { item ->
                        Column(Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.cell)
                            .clickable { onOpen(item); onDone("已切换视频") }
                            .padding(horizontal = 12.dp, vertical = 10.dp)) {
                            Text(item.title, color = colors.content, fontSize = 13.sp, lineHeight = 18.sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (!item.pubDate.isNullOrBlank()) {
                                Text(item.pubDate.orEmpty(), Modifier.padding(top = 4.dp),
                                    color = colors.muted, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 横向排列的类型芯片（数量少，单行即可）。 */
@Composable
private fun FlowRowSafe(items: List<VideoMetaHelp.Tag>, content: @Composable (VideoMetaHelp.Tag) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { content(it) }
    }
}

@Composable
private fun TagChip(text: String, colors: VideoContentColors, onClick: () -> Unit) {
    Text(text, modifier = Modifier.clip(RoundedCornerShape(14.dp))
        .background(colors.cell).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        color = colors.accent, fontSize = 12.sp, maxLines = 1)
}
