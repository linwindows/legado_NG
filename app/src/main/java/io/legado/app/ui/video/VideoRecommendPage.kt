package io.legado.app.ui.video

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.constant.AppConst
import io.legado.app.data.entities.RssArticle
import io.legado.app.data.entities.RssSource
import io.legado.app.help.config.AppConfig
import io.legado.app.help.subtitle.VideoMetaHelp
import io.legado.app.ui.rss.RssRemoteImage
import kotlinx.coroutines.launch

/** 列表最小高度：条数少时也留出可下滑的区域，否则拉不到底就一直不续页。 */
private val LIST_MIN_HEIGHT = 240.dp

/**
 * 播放页推荐页：类型标签点击搜索，自动展示首个类型的相似推荐，点结果切播。
 * 铺满播放页内容区（非弹窗），顶部带返回按钮。
 *
 * 结果区排在芯片区上方，保证"相似推荐"第一屏就可见；标签/演员/演员目录收在可折叠的芯片区里。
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
    // 演员名检索走远端（目录检索 / 源搜索），不再只过滤已加载的目录。
    var actorHits by remember { mutableStateOf<List<VideoMetaHelp.Actor>>(emptyList()) }
    var actorHitArticles by remember { mutableStateOf<List<RssArticle>>(emptyList()) }
    var searchingActors by remember { mutableStateOf(false) }
    var actorSearchInfo by remember { mutableStateOf<String?>(null) }
    var mode by remember { mutableStateOf("") } // 记录当前是推荐还是搜索，用于标题
    // 源里没有 videoMeta 时，用详情页解析出的类型/演员补全，避免推荐页只剩演员目录。
    var resolvedMeta by remember(meta) { mutableStateOf(meta) }
    // 推荐/搜索的竞态控制：每次发起新请求自增，回调只在序号仍是最新时才落盘，
    // 避免快速切换标签时先发后到的结果覆盖当前视图。
    var requestSeq by remember { mutableStateOf(0) }
    // 推荐结果的分页状态：记录当前标签、已翻到第几页、以及"没有更多"标记。
    var currentTag by remember { mutableStateOf<VideoMetaHelp.Tag?>(null) }
    var currentLabel by remember { mutableStateOf("") }
    var pageIndex by remember { mutableStateOf(1) }
    // 当前结果确实是一次翻页/搜索产生的才显示页码条，避免首屏空列表也出现"第 1 页"。
    var pageMode by remember { mutableStateOf("") } // "" / "tag" / "search"
    var currentKeyword by remember { mutableStateOf("") }
    // 结果列表固定高度、内部滚动：翻页靠列表下拉，而不是整页滚动后去点按钮。
    // 一页只取一次站点请求，追加到列表末尾（pageBlocks 记录每页条数，用于判断还有没有下一页）。
    var pageBlocks by remember { mutableStateOf<Map<Int, List<RssArticle>>>(emptyMap()) }
    var loadingMore by remember { mutableStateOf(false) }
    var hasMorePages by remember { mutableStateOf(true) }
    // 列表内部滚动状态：滑到接近底部就拉下一页。
    val listState = rememberLazyListState()

    // 演员目录单独计数，避免与推荐请求的 loading 相互干扰。
    var actorSeq by remember { mutableStateOf(0) }

    // 图片防盗链只认 UA，显式带上源请求头。用 remember 同步推导，避免首帧
    // 图片在 header 还没就绪时以默认 UA 发请求被 403 后再重试闪一下。
    val imageHeaders by remember(source) {
        mutableStateOf(
            source?.let { src ->
                runCatching { src.getHeaderMap() }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?: mapOf(AppConst.UA_NAME to AppConfig.userAgent)
            }
        )
    }
    // 元数据补全期间"首屏无列表"是正常的：此时显示进度而不是空列表或错误文案。
    var resolvingMeta by remember(currentLink) { mutableStateOf(false) }
    // 标签/演员/目录默认收起：首屏留给推荐结果，避免进页面先被一排 chip 和输入框挤满。
    var chipsExpanded by remember { mutableStateOf(false) }

    fun loadActors(nextPage: Int = 1) {
        val src = source ?: return
        if (loadingActors) return
        val seq = actorSeq + 1
        actorSeq = seq
        scope.launch {
            loadingActors = true
            actorError = null
            try {
                val result = VideoMetaHelp.actors(src, nextPage)
                if (seq != actorSeq) return@launch // 已有更新的请求，丢弃本次结果
                actors = if (nextPage == 1) result else actors + result
                actorPage = nextPage
                if (result.isEmpty() && nextPage == 1) actorError = "演员目录暂无结果"
            } catch (e: Exception) {
                if (seq != actorSeq) return@launch
                actorError = "演员目录加载失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (seq == actorSeq) loadingActors = false
            }
        }
    }

    /** 按名字检索演员：先查目录，再走源搜索并从详情页抽演员字段，最后回落作品结果。 */
    fun searchActors(keyword: String) {
        val src = source ?: return
        val word = keyword.trim()
        if (word.isEmpty()) return
        val seq = actorSeq + 1
        actorSeq = seq
        scope.launch {
            searchingActors = true
            actorError = null
            actorSearchInfo = null
            try {
                val result = VideoMetaHelp.searchActors(src, word)
                if (seq != actorSeq) return@launch
                actorHits = result.actors
                actorHitArticles = result.articles
                actorSearchInfo = when {
                    result.actors.isNotEmpty() -> "找到 ${result.actors.size} 位演员，点击看作品"
                    result.articles.isNotEmpty() -> "没有匹配的演员，下面是作品搜索结果"
                    else -> result.error ?: "没有找到相关演员"
                }
            } catch (e: Exception) {
                if (seq != actorSeq) return@launch
                actorError = "演员检索失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (seq == actorSeq) searchingActors = false
            }
        }
    }

    fun load(tag: VideoMetaHelp.Tag, label: String, page: Int = 1, allowFallback: Boolean = false) {
        val src = source
        if (src == null) {
            error = "当前视频不是订阅源视频"
            return
        }
        if (loading) return
        val seq = requestSeq + 1
        requestSeq = seq
        // 记住当前标签与页码，翻页沿用同一标签，避免结果串到别的分类里。
        if (page == 1) {
            currentTag = tag
            currentLabel = label
            pageIndex = 1
            pageMode = "tag"
            pageBlocks = emptyMap()
            hasMorePages = true
            loadingMore = false
        }
        scope.launch {
            loading = true
            error = null
            if (page == 1) mode = "$label · ${tag.name}"
            try {
                val pageArticles = VideoMetaHelp.relatedPage(src, tag, page)
                if (seq != requestSeq) return@launch
                var result = pageArticles

                if (result.isEmpty()) {
                    // 直链常被站点收回(404)，或演员/类型页只是跳转壳；退一步用标签名搜索。
                    val fallback = if (allowFallback && tag.name.isNotBlank() && !src.searchUrl.isNullOrBlank()) {
                        runCatching { VideoMetaHelp.search(src, tag.name, page) }.getOrNull().orEmpty()
                    } else emptyList()
                    if (seq != requestSeq) return@launch
                    if (fallback.isNotEmpty()) {
                        result = fallback
                        mode = "搜索 · ${tag.name}"
                    } else if (page == 1) {
                        error = "该标签没有可用的列表"
                    } else {
                        error = "第 $page 页没有结果"
                    }
                }
                // 列表下拉到底就追加下一页；第 1 页则替换掉上一轮标签/演员的结果。
                pageBlocks = pageBlocks.toMutableMap().apply { put(page, result) }
                articles = if (page == 1) result else articles + result
                pageIndex = page
                hasMorePages = result.isNotEmpty()
            } catch (e: Exception) {
                if (seq != requestSeq) return@launch
                if (page == 1) articles = emptyList()
                error = "加载失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (seq == requestSeq) {
                    loading = false
                    loadingMore = false
                }
            }
        }
    }

    fun nextRecommend(metaData: VideoMetaHelp.Meta, allowFallback: Boolean = false) {
        if (articles.isNotEmpty() || loading) return
        metaData.tags.firstOrNull()?.let {
            load(it, "相似推荐", allowFallback = allowFallback)
        } ?: metaData.actors.firstOrNull()?.let {
            load(it, "演员作品", allowFallback = allowFallback)
        }
    }

    /**
     * 补全类型/演员元数据。源里通常没有 videoMeta，而 meta 非空也只代表"有标签"，
     * 直链失效或关键词搜索返回空时列表同样会空——所以只要还没拿到列表就尝试补全，
     * 并在补全后兜底发一次推荐请求。
     */
    fun fullfillMeta() {
        val src = source
        val link = currentLink
        if (src == null || link.isNullOrBlank()) {
            if (link.isNullOrBlank() && src != null) {
                error = error ?: "当前播放条目不可用，无法解析标签"
            }
            return
        }
        resolvingMeta = true
        scope.launch {
            try {
                val detail = runCatching { VideoMetaHelp.detailTags(src, link) }.getOrNull()
                if (detail == null) {
                    error = error ?: "解析作品详情失败"
                    return@launch
                }
                if (!detail.isEmpty) resolvedMeta = detail.toMeta()
                nextRecommend(resolvedMeta, allowFallback = true)
                // 详情页里既没有类型也没有演员时，推荐无从谈起，直接说清楚。
                if (articles.isEmpty() && detail.isEmpty) {
                    error = error ?: "详情页没有类型或演员，无法推荐"
                }
            } finally {
                resolvingMeta = false
            }
        }
    }

    fun search(keyword: String, page: Int = 1) {
        val src = source
        if (src == null) {
            error = "当前视频不是订阅源视频"
            return
        }
        if (loading) return
        val seq = requestSeq + 1
        requestSeq = seq
        // 关键词搜索同样支持翻页：记住关键词，让"加载更多"继续搜同一个词。
        if (page == 1) {
            currentTag = null
            currentLabel = ""
            currentKeyword = keyword
            pageIndex = 1
            pageMode = "search"
            pageBlocks = emptyMap()
            hasMorePages = true
            loadingMore = false
        }
        scope.launch {
            loading = true
            error = null
            if (page == 1) mode = "搜索 · $keyword"
            try {
                val result = VideoMetaHelp.search(src, keyword, page)
                if (seq != requestSeq) return@launch
                if (result.isEmpty()) {
                    if (page == 1) error = "没有找到相关视频" else error = "第 $page 页没有结果"
                }
                pageBlocks = pageBlocks.toMutableMap().apply { put(page, result) }
                articles = if (page == 1) result else articles + result
                pageIndex = page
                hasMorePages = result.isNotEmpty()
            } catch (e: Exception) {
                if (seq != requestSeq) return@launch
                if (page == 1) articles = emptyList()
                error = "搜索失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (seq == requestSeq) {
                    loading = false
                    loadingMore = false
                }
            }
        }
    }

    /** 列表拉到底时追加下一页：沿用当前标签或关键词，没有更多就不再发请求。 */
    fun loadMore() {
        if (loading || loadingMore || !hasMorePages) return
        val tag = currentTag
        if (tag != null) {
            loadingMore = true
            load(tag, currentLabel, pageIndex + 1)
        } else if (currentKeyword.isNotBlank()) {
            loadingMore = true
            search(currentKeyword, pageIndex + 1)
        }
    }

    LaunchedEffect(Unit) {
        // meta 为空时 fullfillMeta 会先解析详情页再发请求，这里不必重复触发。
        if (meta.tags.isNotEmpty() || meta.actors.isNotEmpty()) {
            nextRecommend(meta, allowFallback = true)
        }
        loadActors(1)
        fullfillMeta()
    }

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(colors.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        // 页面外层不再整体滚动：标题栏固定，剩余高度全部交给列表内部滑动。
        val listMaxHeight = (maxHeight - 84.dp).coerceAtLeast(LIST_MIN_HEIGHT)
        Column(
            Modifier.fillMaxSize()
                .padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 12.dp)
        ) {
        // 标题栏：返回键 + 标题，结果计数作为副标题挂在标题下方，避免与标题抢行。
        Row(
            Modifier.fillMaxWidth().height(52.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_arrow_back), "返回", tint = colors.content)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (mode.isBlank()) "推荐与标签" else mode,
                    color = colors.content, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (!loading && articles.isNotEmpty()) {
                    Text(
                        "第 $pageIndex 页 · 已载入 ${articles.size} 条 · 点击切播",
                        color = colors.muted, fontSize = 11.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        // 输入为空时展示目录已加载的演员；输入关键词则展示远端检索结果。
        val actorFiltered = remember(actors, actorQuery, actorHits) {
            if (actorQuery.isBlank()) actors else actorHits
        }
        val hasChipSection = resolvedMeta.tags.isNotEmpty() || resolvedMeta.actors.isNotEmpty() ||
            (source != null && VideoMetaHelp.hasActorCatalog(source))

        StatusBanner(error, resolvingMeta && articles.isEmpty(), loading, colors)

        if (articles.isNotEmpty()) {
            // 列表固定高度、内部滑动：页面本身不因条数变长，下拉到底自动续页。
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                    .heightIn(min = LIST_MIN_HEIGHT, max = listMaxHeight),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(articles) { _, item ->
                    ArticleResultCard(item, source?.sourceUrl ?: item.origin, imageHeaders, colors) {
                        onOpen(item)
                        onBack()
                    }
                }
                item {
                    FooterStatus(
                        loadingMore = loadingMore || loading,
                        hasMore = hasMorePages,
                        colors = colors,
                        modifier = Modifier.padding(vertical = 14.dp)
                    )
                }
            }
            // 接近底部就续页：一页 12 条时用户滑 2~3 屏即可拿到下一页。
            LaunchedEffect(listState.canScrollForward, articles.size, pageIndex) {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                if (lastVisible >= articles.size - 2) loadMore()
            }
        } else if (!loading && !resolvingMeta && error == null) {
            EmptyHint("没有可展示的推荐，试试上面的标签或演员。", colors)
        }

        if (hasChipSection) {
            SectionHeader(
                title = "标签与演员",
                hint = if (chipsExpanded) "收起" else "展开",
                colors = colors,
                modifier = Modifier.padding(top = 16.dp),
                onClick = { chipsExpanded = !chipsExpanded }
            )
            if (chipsExpanded) {
                if (resolvedMeta.tags.isNotEmpty()) {
                    SectionLabel("类型标签（点击按类型搜索）", colors)
                    FlowRowSafe(
                        items = resolvedMeta.tags,
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                    ) { tag -> TagChip(tag.name, colors) { search(tag.name) } }
                }
                if (resolvedMeta.actors.isNotEmpty()) {
                    SectionLabel("演员（点击看作品）", colors, top = 14.dp)
                    FlowRowSafe(
                        items = resolvedMeta.actors,
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                    ) { actor -> TagChip(actor.name, colors) { load(actor, "演员作品") } }
                }
                if (source != null && VideoMetaHelp.hasActorCatalog(source)) {
                    SectionLabel("演员目录", colors, top = 16.dp)
                    ActorDirectory(
                        query = actorQuery,
                        onQuery = { v ->
                            actorQuery = v
                            if (v.trim().length >= 2) searchActors(v)
                        },
                        onSearch = { searchActors(actorQuery) },
                        searching = searchingActors,
                        info = actorSearchInfo,
                        actors = actorFiltered,
                        showMore = actorQuery.isBlank(),
                        loadingActors = loadingActors,
                        onMore = { loadActors(actorPage + 1) },
                        hitArticles = actorHitArticles.take(8),
                        sourceUrl = source.sourceUrl,
                        imageHeaders = imageHeaders,
                        colors = colors,
                        onOpenActor = { load(it.tag, "演员作品") },
                        onOpenArticle = { onOpen(it); onBack() }
                    )
                    actorError?.let { Text(it, Modifier.padding(top = 8.dp), color = colors.accent, fontSize = 12.sp) }
                }
                if (resolvedMeta.tags.isEmpty() && resolvedMeta.actors.isEmpty()) {
                    Text("当前视频没有类型/演员信息（源在解析详情时未抓到）", color = colors.muted,
                        fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
    }
}

/** 类型/演员芯片，自动换行（FlowRow），避免一长条横向滚动导致后面的芯片看不见。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowSafe(
    items: List<VideoMetaHelp.Tag>,
    modifier: Modifier = Modifier,
    content: @Composable (VideoMetaHelp.Tag) -> Unit
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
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

/** 分页条按钮：当前页高亮，上一页/下一页不可用时置灰。 */
@Composable
private fun PageStep(
    text: String,
    enabled: Boolean,
    active: Boolean,
    colors: VideoContentColors,
    onClick: () -> Unit,
) {
    Text(
        text,
        modifier = Modifier
            .padding(horizontal = 3.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) colors.accent else colors.cell)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        color = when {
            active -> colors.onAccent
            !enabled -> colors.muted.copy(alpha = 0.5f)
            else -> colors.content
        },
        fontSize = 13.sp,
        maxLines = 1
    )
}

/**
 * 列表卡片：封面按 16:10 比例定高，标题最多两行，时长做成右下角的角标，
 * 而不是标题下面的第二行小字——这样一行信息就能扫完，列表也不再忽高忽低。
 */
@Composable
private fun ArticleResultCard(
    item: RssArticle,
    origin: String,
    headers: Map<String, String>?,
    colors: VideoContentColors,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.cell)
            .clickable(onClick = onClick)
            .padding(7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(114.dp).height(72.dp).clip(RoundedCornerShape(8.dp))) {
            RssRemoteImage(
                imageUrl = item.image,
                sourceOrigin = origin,
                placeholder = R.drawable.image_rss_article,
                contentDescription = item.title,
                modifier = Modifier.fillMaxSize(),
                centerCrop = true,
                headers = headers
            )
            if (!item.pubDate.isNullOrBlank()) {
                Text(
                    item.pubDate.orEmpty(),
                    Modifier.align(Alignment.BottomEnd).padding(4.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    color = Color.White, fontSize = 10.sp, maxLines = 1
                )
            }
        }
        Text(
            item.title,
            Modifier.weight(1f).padding(start = 11.dp),
            color = colors.content, fontSize = 13.sp, lineHeight = 18.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis
        )
    }
}

/** 演员目录：搜索框 + 横向头像条 + 兜底作品列表，收在"标签与演员"折叠区里。 */
@Composable
private fun ActorDirectory(
    query: String,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    searching: Boolean,
    info: String?,
    actors: List<VideoMetaHelp.Actor>,
    showMore: Boolean,
    loadingActors: Boolean,
    onMore: () -> Unit,
    hitArticles: List<RssArticle>,
    sourceUrl: String,
    imageHeaders: Map<String, String>?,
    colors: VideoContentColors,
    onOpenActor: (VideoMetaHelp.Actor) -> Unit,
    onOpenArticle: (RssArticle) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        placeholder = { Text("输入演员姓名，联网检索全部演员", fontSize = 13.sp) },
        trailingIcon = {
            if (searching) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.accent)
            } else if (query.isNotBlank()) {
                Text("检索", color = colors.accent, fontSize = 13.sp,
                    modifier = Modifier.clickable(onClick = onSearch).padding(6.dp))
            }
        },
        textStyle = TextStyle(color = colors.content, fontSize = 14.sp)
    )
    info?.let {
        Text(it, Modifier.padding(top = 8.dp), color = colors.muted, fontSize = 12.sp)
    }
    if (actors.isNotEmpty()) {
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            actors.forEach { actor ->
                Column(
                    Modifier.width(86.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.cell)
                        .clickable { onOpenActor(actor) }
                        .padding(vertical = 9.dp, horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    RssRemoteImage(
                        imageUrl = actor.imageUrl,
                        sourceOrigin = sourceUrl,
                        placeholder = R.drawable.image_rss_article,
                        contentDescription = actor.tag.name,
                        modifier = Modifier.size(58.dp).clip(CircleShape),
                        centerCrop = true,
                        headers = imageHeaders
                    )
                    Text(actor.tag.name, Modifier.padding(top = 7.dp),
                        color = colors.content, fontSize = 11.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    if (actor.worksCount.isNotBlank()) {
                        Text(actor.worksCount, Modifier.padding(top = 2.dp),
                            color = colors.muted, fontSize = 9.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (showMore) {
                Box(
                    Modifier.width(72.dp).height(96.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.cell)
                        .clickable(enabled = !loadingActors, onClick = onMore),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (loadingActors) "加载中…" else "更多",
                        color = colors.accent, fontSize = 12.sp, maxLines = 1
                    )
                }
            }
        }
    } else if (loadingActors) {
        Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.CenterStart) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.accent)
        }
    } else if (query.isNotBlank() && !searching) {
        if (hitArticles.isNotEmpty()) {
            // 演员字段没抽到时，至少让用户能点作品，避免"搜了等于没搜"。
            Text("没有匹配的演员，下面是关键词对应的作品", color = colors.muted,
                fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                hitArticles.forEach { item ->
                    ArticleResultCard(item, sourceUrl, imageHeaders, colors) { onOpenArticle(item) }
                }
            }
        } else {
            Text("没有找到匹配的演员，换个更短的关键词再试。", color = colors.muted,
                fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
        }
    }
}

/** 顶部状态条：补全进度与错误各占一行，失败信息用左色条而不是整行红字。 */
@Composable
private fun StatusBanner(
    error: String?,
    resolving: Boolean,
    loading: Boolean,
    colors: VideoContentColors,
) {
    when {
        resolving -> Box(
            Modifier.fillMaxWidth().padding(top = 8.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.cell)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Text("正在解析当前作品的类型与演员…", color = colors.muted, fontSize = 12.sp)
        }

        loading -> Box(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = colors.accent)
        }

        error != null -> Row(
            Modifier.fillMaxWidth().padding(top = 8.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.cell)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.width(3.dp).height(16.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.accent)
            )
            Text(
                error,
                Modifier.padding(start = 10.dp),
                color = colors.content, fontSize = 12.sp, lineHeight = 17.sp
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String, colors: VideoContentColors, top: Dp = 10.dp) {
    Text(text, Modifier.padding(top = top), color = colors.muted, fontSize = 12.sp)
}

/** 折叠区的标题行，右侧标注展开/收起，替代原来常驻的一整块芯片区。 */
@Composable
private fun SectionHeader(
    title: String,
    hint: String,
    colors: VideoContentColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), color = colors.content, fontSize = 14.sp,
            fontWeight = FontWeight.Medium)
        Text(hint, color = colors.accent, fontSize = 12.sp)
    }
}

@Composable
private fun EmptyHint(text: String, colors: VideoContentColors) {
    Text(text, Modifier.fillMaxWidth().padding(top = 24.dp),
        color = colors.muted, fontSize = 13.sp)
}

/** 列表末尾状态：加载中 / 没有更多，替代原来列表下方的翻页按钮。 */
@Composable
private fun FooterStatus(
    loadingMore: Boolean,
    hasMore: Boolean,
    colors: VideoContentColors,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (loadingMore) {
            CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = colors.accent)
            Text("正在加载下一页…", Modifier.padding(start = 8.dp), color = colors.muted, fontSize = 12.sp)
        } else {
            Text(
                if (hasMore) "下拉到底自动加载下一页" else "没有更多了",
                color = colors.muted, fontSize = 12.sp
            )
        }
    }
}
