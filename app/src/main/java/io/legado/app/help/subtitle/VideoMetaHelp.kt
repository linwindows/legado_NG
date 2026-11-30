package io.legado.app.help.subtitle

import com.google.gson.JsonParser
import io.legado.app.data.entities.RssArticle
import io.legado.app.data.entities.RssSource
import io.legado.app.model.rss.Rss

/** 播放页从当前视频类型标签做相似推荐 / 关键词搜索。 */
object VideoMetaHelp {

    data class Tag(val name: String, val url: String)

    data class Meta(val tags: List<Tag>, val actors: List<Tag>)

    /** 读取订阅源 ruleContent 存入的类型元数据。 */
    fun parse(raw: String?): Meta {
        if (raw.isNullOrBlank()) return Meta(emptyList(), emptyList())
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
            ?: return Meta(emptyList(), emptyList())
        fun readArray(key: String): List<Tag> {
            val arr = root.getAsJsonArray(key) ?: return emptyList()
            return arr.mapNotNull { el ->
                val obj = runCatching { el.asJsonObject }.getOrNull() ?: return@mapNotNull null
                val name = obj.get("n")?.asString?.trim().orEmpty()
                if (name.isEmpty()) return@mapNotNull null
                Tag(name, obj.get("u")?.asString.orEmpty())
            }
        }
        return Meta(readArray("t"), readArray("a"))
    }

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
