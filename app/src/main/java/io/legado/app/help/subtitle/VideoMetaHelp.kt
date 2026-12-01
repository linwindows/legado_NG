package io.legado.app.help.subtitle

import com.google.gson.JsonParser
import io.legado.app.data.entities.RssArticle
import io.legado.app.data.entities.RssSource
import io.legado.app.model.rss.Rss
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.model.analyzeRule.RuleData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 播放页从当前视频类型标签做相似推荐 / 关键词搜索。 */
object VideoMetaHelp {

    data class Tag(val name: String, val url: String)

    data class Meta(val tags: List<Tag>, val actors: List<Tag>)

    data class Actor(
        val tag: Tag,
        val imageUrl: String,
        val worksCount: String,
    )

    private data class ActorCatalogConfig(
        val url: String,
        val pageKey: String = "page",
        val itemSelector: String,
        val nameSelector: String,
        val linkSelector: String,
        val imageSelector: String = "",
        val countSelector: String = "",
    )

    /** 读取订阅源 ruleContent 存入的类型元数据。 */
    fun parse(raw: String?): Meta {
        if (raw.isNullOrBlank()) return Meta(emptyList(), emptyList())
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
            ?: return Meta(emptyList(), emptyList())
        fun readArray(vararg keys: String): List<Tag> {
            val arr = keys.firstNotNullOfOrNull { root.getAsJsonArray(it) } ?: return emptyList()
            return arr.mapNotNull { el ->
                val obj = runCatching { el.asJsonObject }.getOrNull() ?: return@mapNotNull null
                val name = obj.get("n")?.asString?.trim().orEmpty()
                if (name.isEmpty()) return@mapNotNull null
                Tag(name, obj.get("u")?.asString.orEmpty())
            }
        }
        return Meta(readArray("t", "tags", "genres"), readArray("a", "actors", "performers"))
    }

    /** 是否配置了演员目录入口，用于在播放页显示推荐入口。 */
    fun hasActorCatalog(source: RssSource): Boolean = actorCatalogConfig(source) != null

    /** 演员目录查询结果：目录命中为 [Actor] 列表，否则退化为作品文章。 */
    data class ActorSearch(
        val actors: List<Actor> = emptyList(),
        val articles: List<RssArticle> = emptyList(),
        val error: String? = null,
    )

    /**
     * 按名字查演员。先搜目录（有服务端检索的源直接拿结果），再走源的通用搜索并
     * 从详情页抽演员字段；两个路线都不命中时返回空，由调用方提示。
     */
    suspend fun searchActors(source: RssSource, keyword: String): ActorSearch =
        withContext(Dispatchers.IO) {
            val word = keyword.trim()
            if (word.isEmpty()) return@withContext ActorSearch(error = "请输入演员名")
            // 目录检索：多数站点的目录页支持关键词，这里把 {{key}} 一并替换
            val config = actorCatalogConfig(source)
            if (config != null && config.url.contains("{{key}}", ignoreCase = true)) {
                val pageUrl = config.url
                    .replace("{{${config.pageKey}}}", "1", ignoreCase = true)
                    .replace("{{page}}", "1", ignoreCase = true)
                    .replace("{{key}}", word, ignoreCase = true)
                val url = resolveCatalogUrl(source, pageUrl, 1)
                val request = AnalyzeUrl(
                    url,
                    page = 1,
                    key = word,
                    baseUrl = source.sourceUrl,
                    source = source,
                    ruleData = RuleData(),
                    hasLoginHeader = false,
                )
                val response = runCatching { request.getStrResponseAwait() }.getOrNull()
                val hits = response?.let {
                    parseActors(it.body.orEmpty(), it.url ?: url, config)
                }.orEmpty()
                if (hits.isNotEmpty()) return@withContext ActorSearch(actors = hits)
            }
            // 通用搜索：从作品详情页抽取演员字段
            val articles = runCatching { search(source, word) }.getOrNull().orEmpty()
            if (articles.isEmpty()) return@withContext ActorSearch(error = "没有找到相关演员")
            val found = mutableListOf<Actor>()
            val seen = mutableSetOf<String>()
            articles.take(MAX_SEARCH_ARTICLES).forEach { article ->
                val detail = runCatching { detailTags(source, article.link) }.getOrNull() ?: return@forEach
                detail.actors
                    .filter { tag -> tag.name.contains(word, ignoreCase = true) || word.contains(tag.name, ignoreCase = true) }
                    .filter { seen.add(it.name) }
                    .forEach { tag ->
                        found += Actor(tag, imageUrl = "", worksCount = "来自搜索结果")
                    }
            }
            ActorSearch(actors = found, articles = articles)
        }

    /** 演员名检索失败时最多抽查多少个搜索结果的作品详情页。 */
    private const val MAX_SEARCH_ARTICLES = 6

    /** 作品详情页解析出的类型/演员标签。 */
    data class DetailTags(val tags: List<Tag>, val actors: List<Tag>) {
        fun toMeta() = Meta(tags, actors)
        val isEmpty get() = tags.isEmpty() && actors.isEmpty()
    }

    /**
     * 从作品详情页解析类型与演员，供推荐页在没有 videoMeta 时补全。
     * 站点差异全部收敛在这里：只读页面的语义结构，不做站点硬编码。
     */
    suspend fun detailTags(source: RssSource, link: String): DetailTags = withContext(Dispatchers.IO) {
        if (link.isBlank()) return@withContext DetailTags(emptyList(), emptyList())
        val body = fetchFollowRefresh(source, link) ?: return@withContext DetailTags(emptyList(), emptyList())
        val document = org.jsoup.Jsoup.parse(body, link)
        // 类型：形如 `类型:` 标签行内的链接（取不到标注行时退回 genres 链接）
        val genreTokens = listOf("类型", "類別", "类别", "标签", "標籤", "分类")
        val tagLinks = document.select("a[href*=genres/]").filterNot { it.attr("href").endsWith("/genres") }
        val tags = tagLinks
            .filter { it.text().isNotBlank() }
            .map { Tag(it.text().trim(), it.absUrl("href").ifBlank { it.attr("href") }) }
            .distinctBy { it.name }
        // 演员：详情页常把演员名放在 actresses 链接里；找不到时用首行的演员字段兜底
        val actorLinks = document.select("a[href*=actresses/]")
            .filterNot { it.attr("href").contains("/ranking") || it.attr("href").contains("/saved/") }
            .filter { it.text().isNotBlank() }
            .map { Tag(it.text().trim(), it.absUrl("href").ifBlank { it.attr("href") }) }
            .distinctBy { it.name }
        val actors = actorLinks.ifEmpty {
            // 少数站点用纯文本演员字段，提取 `演员:` 后的名字（用顿号或逗号分隔）
            val labelRow = document.select("div").firstOrNull { row ->
                val text = row.text()
                genreTokens.any { text.contains("$it:") || text.contains("$it：") } &&
                    !text.contains("actresses")
            }
            emptyList()
        }
        DetailTags(tags, actors)
    }

    /**
     * 拉取页面；若站点返回 `meta http-equiv="refresh"` 跳转壳（HTTP 仍是 200），
     * 继续跟随一次真正的目标页。App 全局不识别 meta refresh，这是长尾站点的常见拦路点。
     */
    private suspend fun fetchFollowRefresh(source: RssSource, url: String, depth: Int = 0): String? {
        if (depth > 2) return null
        val request = AnalyzeUrl(
            url,
            baseUrl = source.sourceUrl,
            source = source,
            ruleData = RuleData(),
            hasLoginHeader = false,
        )
        val response = runCatching { request.getStrResponseAwait() }.getOrNull() ?: return null
        val body = response.body.orEmpty()
        val refreshUrl = metaRefreshTarget(body, response.url ?: url) ?: return body
        return fetchFollowRefresh(source, refreshUrl, depth + 1)
    }

    /** 解析 meta refresh 目标地址；没有跳转时返回 null。 */
    private fun metaRefreshTarget(body: String, currentUrl: String): String? {
        if (body.length > 4096) return null // 跳转壳都很小，正常页面直接跳过解析
        val doc = runCatching { org.jsoup.Jsoup.parse(body, currentUrl) }.getOrNull() ?: return null
        val meta = doc.selectFirst("meta[http-equiv~=refresh i][content]") ?: return null
        val content = meta.attr("content")
        val target = content.substringAfter("url=", "").trim().trim('\'', '"')
        if (target.isBlank()) return null
        val absolute = io.legado.app.utils.NetworkUtils.getAbsoluteURL(currentUrl, target)
        return absolute.takeIf { it != currentUrl }
    }

    /** 根据订阅源可选的演员目录规则加载演员；未配置目录的源返回空列表。 */
    suspend fun actors(source: RssSource, page: Int = 1): List<Actor> = withContext(Dispatchers.IO) {
        val config = actorCatalogConfig(source) ?: return@withContext emptyList()
        val pageNumber = page.coerceAtLeast(1)
        val pageUrl = config.url
            .replace("{{${config.pageKey}}}", pageNumber.toString(), ignoreCase = true)
            .replace("{{page}}", pageNumber.toString(), ignoreCase = true)
        val url = resolveCatalogUrl(source, pageUrl, pageNumber)
        val request = AnalyzeUrl(
            url,
            page = pageNumber,
            baseUrl = source.sourceUrl,
            source = source,
            ruleData = RuleData(),
            hasLoginHeader = false,
        )
        val response = request.getStrResponseAwait()
        parseActors(response.body.orEmpty(), response.url ?: url, config)
    }

    private fun resolveCatalogUrl(source: RssSource, template: String, page: Int): String {
        var resolved = template
        if (resolved.contains("${'$'}{")) {
            val templateJson = com.google.gson.Gson().toJson(resolved)
            val script = """
                eval(String(source.sourceComment));
                var catalogUrl = $templateJson;
                catalogUrl = catalogUrl.replace(/\$\{([^}]+)\}/g, function(_, expression) {
                    return String(eval(expression));
                });
                catalogUrl;
            """.trimIndent()
            resolved = source.evalJS(script).toString()
        }
        return Regex("\\{\\{([^}]+)\\}\\}").replace(resolved) { match ->
            val expression = match.groupValues[1]
            if (expression.equals("page", ignoreCase = true)) page.toString() else match.value
        }
    }

    private fun actorCatalogConfig(source: RssSource): ActorCatalogConfig? {
        val storedConfig = source.get("videoRecommendConfig")
        val commentConfig = sequenceOf(source.variableComment, source.sourceComment)
            .filterNotNull()
            .flatMap(String::lineSequence)
            .map { it.trim().removePrefix("//").trim() }
            .firstOrNull { it.startsWith("videoRecommendConfig::") }
            ?.substringAfter("::")
        val configJson = runCatching {
            JsonParser.parseString(storedConfig.ifBlank { commentConfig.orEmpty() }).asJsonObject
                .getAsJsonObject("actorCatalog")
        }.getOrNull()
        val configuredUrl = configJson?.get("url")?.asString?.trim().orEmpty()
        if (configuredUrl.isNotBlank() && configJson != null) {
            val itemSelector = configJson.get("itemSelector")?.asString.orEmpty()
            val nameSelector = configJson.get("nameSelector")?.asString.orEmpty()
            val linkSelector = configJson.get("linkSelector")?.asString.orEmpty()
            if (itemSelector.isBlank() || nameSelector.isBlank() || linkSelector.isBlank()) return null
            return ActorCatalogConfig(
                url = configuredUrl,
                pageKey = configJson.get("pageKey")?.asString?.ifBlank { "page" } ?: "page",
                itemSelector = itemSelector,
                nameSelector = nameSelector,
                linkSelector = linkSelector,
                imageSelector = configJson.get("imageSelector")?.asString.orEmpty(),
                countSelector = configJson.get("countSelector")?.asString.orEmpty(),
            )
        }

        // 兼容旧版订阅：从静态分类或分类脚本中提取演员目录入口。
        val legacyUrl = source.sortUrl.orEmpty().lineSequence()
            .map(String::trim)
            .firstNotNullOfOrNull { line ->
                val marker = listOf("演员目录::", "女优一览::", "女優一览::")
                    .firstOrNull(line::contains) ?: return@firstNotNullOfOrNull null
                line.substringAfter(marker).trim().trimEnd('`', '\'', '"')
                    .takeIf(String::isNotBlank)
            }
            ?: return null
        return ActorCatalogConfig(
            url = legacyUrl,
            itemSelector = "li",
            nameSelector = "h1, h2, h3, h4, h5, h6",
            linkSelector = "a[href*=actresses/]",
            imageSelector = "img[src], img[data-src]",
            countSelector = "p",
        )
    }

    private fun parseActors(html: String, baseUrl: String, config: ActorCatalogConfig): List<Actor> {
        val document = org.jsoup.Jsoup.parse(html, baseUrl)
        val seen = mutableSetOf<String>()
        return document.select(config.itemSelector).mapNotNull { item ->
            val nameElement = item.selectFirst(config.nameSelector) ?: return@mapNotNull null
            val linkElement = item.selectFirst(config.linkSelector) ?: return@mapNotNull null
            val name = nameElement.text().trim()
            val href = linkElement.absUrl("href").ifBlank { linkElement.attr("href") }
            if (name.isBlank() || href.isBlank() || href.contains("/ranking") || href.contains("/saved/") || !seen.add(href)) {
                return@mapNotNull null
            }
            val imageElement = config.imageSelector.takeIf(String::isNotBlank)?.let(item::selectFirst)
            val image = imageElement?.let { element ->
                element.absUrl("data-src").ifBlank { element.absUrl("src") }
                    .ifBlank { element.attr("data-src").ifBlank { element.attr("src") } }
            }.orEmpty()
            val worksCount = config.countSelector.takeIf(String::isNotBlank)
                ?.let(item::selectFirst)?.text()?.trim().orEmpty()
            Actor(
                tag = Tag(name, io.legado.app.utils.NetworkUtils.getAbsoluteURL(baseUrl, href)),
                imageUrl = image.takeIf(String::isNotBlank)
                    ?.let { io.legado.app.utils.NetworkUtils.getAbsoluteURL(baseUrl, it) }.orEmpty(),
                worksCount = worksCount,
            )
        }
    }

    private fun String.stripHtml(): String = replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ")
    private fun String.decodeHtml(): String = replace("&amp;", "&").replace("&quot;", "\\\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")

    /** 用类型的直链查询同类型视频（相似推荐）。page 从 1 开始，越大翻页越深。 */
    suspend fun recommend(source: RssSource, tag: Tag, page: Int = 1): List<RssArticle> {
        val url = tag.url.ifBlank { throw IllegalStateException("该类型没有直链") }
        return Rss.getArticlesAwait(tag.name, url, source, page).first
    }

    /**
     * 按标签取相关视频。演员标签优先走关键词搜索：演员页地址常是 200 的 meta refresh
     * 跳转壳，直链解析会得到 0 条；搜索接口稳定返回作品列表。
     *
     * 注意：分页必须整段沿用同一条路线。若第 1 页走搜索、后续页回落直链，两批数据
     * 会混在一起，所以这里由调用方用 [relatedPage] 固定路线。
     */
    suspend fun related(source: RssSource, tag: Tag): List<RssArticle> = relatedPage(source, tag, 1)

    /** 带分页的相关视频。搜索与直链共用同一条取数路线，保证翻页结果连续。 */
    suspend fun relatedPage(source: RssSource, tag: Tag, page: Int): List<RssArticle> {
        if (!source.searchUrl.isNullOrBlank() && tag.name.isNotBlank()) {
            val searched = runCatching { search(source, tag.name, page) }.getOrNull()
            if (!searched.isNullOrEmpty()) return searched
        }
        return recommend(source, tag, page)
    }

    /** 用类型名走订阅源 searchUrl 搜索（关键词搜索）。 */
    suspend fun search(source: RssSource, keyword: String, page: Int = 1): List<RssArticle> {
        val searchUrl = source.searchUrl
        if (searchUrl.isNullOrBlank()) throw IllegalStateException("当前源未配置搜索")
        return Rss.getArticlesAwait("搜索", searchUrl, source, page, keyword.trim()).first
    }
}
