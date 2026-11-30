package io.legado.app.ui.video

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.constant.AppConst
import io.legado.app.data.entities.RssArticle
import io.legado.app.data.entities.RssSource
import io.legado.app.help.config.AppConfig
import io.legado.app.help.subtitle.VideoMetaHelp
import io.legado.app.ui.rss.RssRemoteImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 播放页推荐整页：类型标签点击搜索，自动展示首个类型的相似推荐，点结果切播。
 * 占满播放页内容区（非弹窗），顶部带返回按钮。
 */
@Composable
internal fun VideoRecommendPage(
    meta: VideoMetaHelp.Meta,
    source: RssSource?,
    currentLink: String? = null,
    onOpen: (RssArticle) -> Unit,
    onBack: () -> Unit,
) {
    val colors = videoContentColors()
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var articles by remember { mutableStateOf<List<RssArticle>>(emptyList()) }
    var actors by remember { mutableStateOf<List<VideoMetaHelp.Actor>>(emptyList()) }
    var loadingActors by remember { mutableStateOf(false) }
    var actorError by remember { mutableStateOf<String?>(null) }
    var actorPage by remember { mutableStateOf(0) }
    var actorQuery by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("") } // 记录当前是推荐还是搜索，用于标题
    // 源里没有 videoMeta 时，用详情页解析出的类型/演员补全，避免推荐页只剩演员目录。
    var resolvedMeta by remember(meta) { mutableStateOf(meta) }

    // 图片防盗链只认 UA，显式带上源请求头，避免 sourceOrigin 未命中源时回落默认 UA 被拒。
    var imageHeaders by remember(source) { mutableStateOf<Map<String, String>?>(null) }
    LaunchedEffect(source) {
        imageHeaders = source?.let { src ->
            withContext(Dispatchers.IO) {
                runCatching { src.getHeaderMap() }.getOrNull()
            }
        }
        if (imageHeaders == null && source != null) {
            imageHeaders = mapOf(AppConst.UA_NAME to AppConfig.userAgent)
        }
    }

    fun loadActors(nextPage: Int = 1) {
        val src = source ?: return
        if (loadingActors) return
        scope.launch {
            loadingActors = true
            actorError = null
            try {
                val result = VideoMetaHelp.actors(src, nextPage)
                actors = if (nextPage == 1) result else actors + result
                actorPage = nextPage
                if (result.isEmpty() && nextPage == 1) actorError = "演员目录暂无结果"
            } catch (e: Exception) {
                actorError = "演员目录加载失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                loadingActors = false
            }
        }
    }

    fun load(tag: VideoMetaHelp.Tag, label: String) {
        val src = source
        if (src == null) {
            error = "当前视频不是订阅源视频"
            return
        }
        scope.launch {
            loading = true
            error = null
            mode = "$label · ${tag.name}"
            try {
                // 演员优先走关键词搜索：演员页常返回 200 的 meta refresh 跳转壳，直链解析会得到 0 条。
                articles = VideoMetaHelp.related(src, tag)
                if (articles.isEmpty()) error = "没有找到相关视频"
            } catch (e: Exception) {
                articles = emptyList()
                error = "加载失败：${e.message}"
            } finally {
                loading = false
            }
        }
    }

    fun nextRecommend(metaData: VideoMetaHelp.Meta) {
        if (articles.isNotEmpty() || loading) return
        metaData.tags.firstOrNull()?.let { load(it, "相似推荐") }
            ?: metaData.actors.firstOrNull()?.let { load(it, "演员作品") }
    }

    fun fullfillMeta() {
        val src = source
        val link = currentLink
        if (src == null || link.isNullOrBlank()) return
        if (meta.tags.isNotEmpty() || meta.actors.isNotEmpty()) return
        scope.launch {
            val detail = runCatching { VideoMetaHelp.detailTags(src, link) }.getOrNull()
                ?: return@launch
            if (!detail.isEmpty) resolvedMeta = detail.toMeta()
            nextRecommend(resolvedMeta)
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
        (if (meta.tags.isNotEmpty() || meta.actors.isNotEmpty()) meta else null)?.let {
            meta.tags.firstOrNull()?.let { load(it, "相似推荐") }
                ?: meta.actors.firstOrNull()?.let { load(it, "演员作品") }
        }
        loadActors(1)
        fullfillMeta()
    }

    Column(
        Modifier.fillMaxSize()
            .background(colors.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 20.dp)
    ) {
        Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_arrow_back), "返回", tint = colors.content)
            }
            Text(
                if (mode.isBlank()) "推荐与标签" else mode,
                color = colors.content, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (resolvedMeta.tags.isNotEmpty()) {
            Text("类型标签（点击搜索）", color = colors.muted, fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp))
            FlowRowSafe(
                items = resolvedMeta.tags,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) { tag -> TagChip(tag.name, colors) { search(tag.name) } }
        }
        if (resolvedMeta.actors.isNotEmpty()) {
            Text("演员（点击看作品）", color = colors.muted, fontSize = 12.sp,
                modifier = Modifier.padding(top = 12.dp))
            FlowRowSafe(
                items = resolvedMeta.actors,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) { actor -> TagChip(actor.name, colors) { load(actor, "演员作品") } }
        }
        if (resolvedMeta.tags.isEmpty() && resolvedMeta.actors.isEmpty()) {
            Text("当前视频没有类型/演员信息（源在解析详情时未抓到）", color = colors.muted,
                fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        if (source != null && VideoMetaHelp.hasActorCatalog(source)) {
            Text("演员目录（搜索演员，点击卡片查询作品）", color = colors.muted, fontSize = 12.sp,
                modifier = Modifier.padding(top = 14.dp))
            val filteredActors = remember(actors, actorQuery) {
                if (actorQuery.isBlank()) actors
                else actors.filter { it.tag.name.contains(actorQuery.trim(), ignoreCase = true) }
            }
            OutlinedTextField(
                value = actorQuery,
                onValueChange = { actorQuery = it },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                placeholder = { Text("搜索已加载的演员姓名", fontSize = 13.sp) },
                textStyle = androidx.compose.ui.text.TextStyle(color = colors.content, fontSize = 14.sp)
            )
            if (filteredActors.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    filteredActors.forEach { actor ->
                        Column(
                            Modifier.width(92.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.cell)
                                .clickable { load(actor.tag, "演员作品") }
                                .padding(7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            RssRemoteImage(
                                imageUrl = actor.imageUrl,
                                sourceOrigin = source?.sourceUrl,
                                placeholder = R.drawable.image_rss_article,
                                contentDescription = actor.tag.name,
                                modifier = Modifier.size(64.dp).clip(RoundedCornerShape(32.dp)),
                                centerCrop = true,
                                headers = imageHeaders
                            )
                            Text(actor.tag.name, Modifier.padding(top = 5.dp),
                                color = colors.content, fontSize = 11.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            if (actor.worksCount.isNotBlank()) {
                                Text(actor.worksCount, color = colors.muted, fontSize = 9.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Text(
                        if (loadingActors) "加载中…" else "更多演员",
                        modifier = Modifier.width(78.dp).height(100.dp)
                            .clip(RoundedCornerShape(10.dp)).background(colors.cell)
                            .clickable(enabled = !loadingActors) { loadActors(actorPage + 1) }
                            .wrapContentHeight(Alignment.CenterVertically)
                            .padding(horizontal = 8.dp),
                        color = colors.accent, fontSize = 12.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else if (loadingActors) {
                Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.CenterStart) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.accent)
                }
            } else if (actorQuery.isNotBlank()) {
                Text("当前目录中没有匹配的演员，可横向滑动并加载更多后继续搜索。", color = colors.muted,
                    fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }
        actorError?.let {
            Text(it, Modifier.padding(top = 6.dp), color = colors.accent, fontSize = 12.sp)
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
                    Row(Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.cell)
                        .clickable { onOpen(item); onBack() }
                        .padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RssRemoteImage(
                            imageUrl = item.image,
                            // 推荐结果是分类页/搜索页产物，origin 未必是源 key，直接传源更稳
                            sourceOrigin = source?.sourceUrl ?: item.origin,
                            placeholder = R.drawable.image_rss_article,
                            contentDescription = item.title,
                            modifier = Modifier.width(116.dp).height(76.dp)
                                .clip(RoundedCornerShape(7.dp)),
                            centerCrop = true,
                            headers = imageHeaders
                        )
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(item.title, color = colors.content, fontSize = 13.sp, lineHeight = 18.sp,
                                maxLines = 3, overflow = TextOverflow.Ellipsis)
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
private fun FlowRowSafe(
    items: List<VideoMetaHelp.Tag>,
    modifier: Modifier = Modifier,
    content: @Composable (VideoMetaHelp.Tag) -> Unit
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items.forEach { content(it) }
    }
}

@Composable
private fun TagChip(text: String, colors: VideoContentColors, onClick: () -> Unit) {
    Text(text, modifier = Modifier.clip(RoundedCornerShape(14.dp))
        .background(colors.cell).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        color = colors.accent, fontSize = 12.sp, maxLines = 1)
}
