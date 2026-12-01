package io.legado.app.ui.video

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import kotlinx.coroutines.launch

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
    // 滚动到底部附近才触发翻页，避免进页面就连续加载十几页。
    val scrollState = rememberScrollState()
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
        }
        scope.launch {
            loading = true
            error = null
            if (page == 1) mode = "$label · ${tag.name}"
            try {
                val result = VideoMetaHelp.relatedPage(src, tag, page)
                if (seq != requestSeq) return@launch
                // 翻页是"换一页"而不是"加载更多"：直接替换列表，避免旧页结果堆在下面。
                articles = result
                pageIndex = page
                if (result.isEmpty()) {
                    // 直链常被站点收回(404)，或演员/类型页只是跳转壳；退一步用标签名搜索。
                    val fallback = if (allowFallback && tag.name.isNotBlank() && !src.searchUrl.isNullOrBlank()) {
                        runCatching { VideoMetaHelp.search(src, tag.name, page) }.getOrNull().orEmpty()
                    } else emptyList()
                    if (seq != requestSeq) return@launch
                    if (fallback.isNotEmpty()) {
                        articles = fallback
                        mode = "搜索 · ${tag.name}"
                    } else if (page == 1) {
                        error = "该标签没有可用的列表"
                    } else {
                        error = "第 $page 页没有结果"
                    }
                }
            } catch (e: Exception) {
                if (seq != requestSeq) return@launch
                if (page == 1) articles = emptyList()
                error = "加载失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (seq == requestSeq) loading = false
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
        }
        scope.launch {
            loading = true
            error = null
            if (page == 1) mode = "搜索 · $keyword"
            try {
                val result = VideoMetaHelp.search(src, keyword, page)
                if (seq != requestSeq) return@launch
                articles = result
                pageIndex = page
                if (result.isEmpty()) {
                    if (page == 1) error = "没有找到相关视频" else error = "第 $page 页没有结果"
                }
            } catch (e: Exception) {
                if (seq != requestSeq) return@launch
                if (page == 1) articles = emptyList()
                error = "搜索失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (seq == requestSeq) loading = false
            }
        }
    }

    /**
     * 跳到指定页：沿用当前标签或关键词，避免分页结果串到别的分类里。
     * 页码是"换页"语义，结果直接替换；滚回顶部让用户看到第一屏。
     */
    fun jumpTo(target: Int) {
        if (loading) return
        val page = target.coerceAtLeast(1)
        if (page == pageIndex) return
        val tag = currentTag
        if (tag != null) {
            load(tag, currentLabel, page)
        } else if (currentKeyword.isNotBlank()) {
            search(currentKeyword, page)
        } else return
        scope.launch { scrollState.scrollTo(0) }
    }

    LaunchedEffect(Unit) {
        // meta 为空时 fullfillMeta 会先解析详情页再发请求，这里不必重复触发。
        if (meta.tags.isNotEmpty() || meta.actors.isNotEmpty()) {
            nextRecommend(meta, allowFallback = true)
        }
        loadActors(1)
        fullfillMeta()
    }

    Column(
        Modifier.fillMaxSize()
            .background(colors.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(scrollState)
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
        // 输入为空时展示目录已加载的演员；输入关键词则展示远端检索结果。
        val actorFiltered = remember(actors, actorQuery, actorHits) {
            if (actorQuery.isBlank()) actors else actorHits
        }
        val hasChipSection = resolvedMeta.tags.isNotEmpty() || resolvedMeta.actors.isNotEmpty() ||
            (source != null && VideoMetaHelp.hasActorCatalog(source))
        // 结果区直接在芯片区上方，保证"相似推荐"第一屏可见；芯片/演员目录是可折叠的次要信息。
        error?.let {
            Text(it, Modifier.padding(top = 6.dp), color = colors.accent, fontSize = 13.sp, lineHeight = 18.sp)
        }
        if (resolvingMeta && articles.isEmpty()) {
            Text("正在解析当前作品的类型与演员…", Modifier.padding(top = 10.dp),
                color = colors.muted, fontSize = 12.sp)
        }
        if (loading) {
            Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = colors.accent)
            }
        }
        // 分页条放在列表上方：换页后结果替换，页码始终在第一屏可见。
        if (pageMode.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                PageStep(
                    text = "上一页",
                    enabled = pageIndex > 1 && !loading,
                    active = false,
                    colors = colors
                ) { jumpTo(pageIndex - 1) }
                // 页码窗口：始终显示当前页附近最多 5 个页码，避免页码过多撑爆宽度。
                val first = (pageIndex - 2).coerceAtLeast(1)
                val last = maxOf(first + 4, pageIndex + 2)
                for (p in first..last) {
                    PageStep(
                        text = p.toString(),
                        enabled = !loading,
                        active = p == pageIndex,
                        colors = colors
                    ) { if (p != pageIndex) jumpTo(p) }
                }
                PageStep(
                    text = "下一页",
                    enabled = !loading && articles.isNotEmpty(),
                    active = false,
                    colors = colors
                ) { jumpTo(pageIndex + 1) }
            }
        }
        if (!loading && articles.isNotEmpty()) {
            Text("第 $pageIndex 页 · ${articles.size} 条，点击切播", Modifier.padding(top = 10.dp),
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
        if (hasChipSection) {
            if (resolvedMeta.tags.isNotEmpty()) {
                    Text("类型标签（点击搜索）", color = colors.muted, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 8.dp))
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
                if (source != null && VideoMetaHelp.hasActorCatalog(source)) {
                    Text("演员目录（搜索演员，点击卡片查询作品）", color = colors.muted, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 14.dp))
                    OutlinedTextField(
                        value = actorQuery,
                        onValueChange = {
                            actorQuery = it
                            if (it.trim().length >= 2) searchActors(it)
                        },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        placeholder = { Text("输入演员姓名，联网检索全部演员", fontSize = 13.sp) },
                        trailingIcon = {
                            if (searchingActors) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.accent)
                            } else if (actorQuery.isNotBlank()) {
                                Text("检索", color = colors.accent, fontSize = 13.sp,
                                    modifier = Modifier.clickable { searchActors(actorQuery) }.padding(6.dp))
                            }
                        },
                        textStyle = androidx.compose.ui.text.TextStyle(color = colors.content, fontSize = 14.sp)
                    )
                    actorSearchInfo?.let {
                        Text(it, Modifier.padding(top = 6.dp), color = colors.muted, fontSize = 12.sp)
                    }
                    if (actorFiltered.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            actorFiltered.forEach { actor ->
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
                                        sourceOrigin = source.sourceUrl,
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
                            if (actorQuery.isBlank()) Text(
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
                    } else if (actorQuery.isNotBlank() && !searchingActors) {
                        if (actorHitArticles.isNotEmpty()) {
                            // 演员字段没抽到时，至少让用户能点作品，避免"搜了等于没搜"。
                            Text("没有匹配的演员，下面是关键词对应的作品", color = colors.muted,
                                fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                actorHitArticles.take(8).forEach { item ->
                                    Row(Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.cell)
                                        .clickable { onOpen(item); onBack() }
                                        .padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        RssRemoteImage(
                                            imageUrl = item.image,
                                            sourceOrigin = source?.sourceUrl ?: item.origin,
                                            placeholder = R.drawable.image_rss_article,
                                            contentDescription = item.title,
                                            modifier = Modifier.width(84.dp).height(56.dp)
                                                .clip(RoundedCornerShape(7.dp)),
                                            centerCrop = true,
                                            headers = imageHeaders
                                        )
                                        Text(item.title, Modifier.weight(1f).padding(start = 10.dp),
                                            color = colors.content, fontSize = 13.sp, lineHeight = 18.sp,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        } else {
                            Text("没有找到匹配的演员，换个更短的关键词再试。", color = colors.muted,
                                fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
                actorError?.let {
                    Text(it, Modifier.padding(top = 6.dp), color = colors.accent, fontSize = 12.sp)
                }
                if (resolvedMeta.tags.isEmpty() && resolvedMeta.actors.isEmpty()) {
                    Text("当前视频没有类型/演员信息（源在解析详情时未抓到）", color = colors.muted,
                        fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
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
