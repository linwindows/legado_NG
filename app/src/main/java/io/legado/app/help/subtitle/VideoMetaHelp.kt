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

    /** 用类型的直链查询同类型视频（相似推荐）。 */
    suspend fun recommend(source: RssSource, tag: Tag): List<RssArticle> {
        val url = tag.url.ifBlank { throw IllegalStateException("该类型没有直链") }
        return Rss.getArticlesAwait(tag.name, url, source, 1).first
    }

    /** 用类型名走订阅源 searchUrl 搜索（关键词搜索）。 */
    suspend fun search(source: RssSource, keyword: String): List<RssArticle> {
        val searchUrl = source.searchUrl
        if (searchUrl.isNullOrBlank()) throw IllegalStateException("当前源未配置搜索")
        return Rss.getArticlesAwait("搜索", searchUrl, source, 1, keyword.trim()).first
    }
}
