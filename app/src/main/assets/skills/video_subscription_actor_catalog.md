---
id: video_subscription_actor_catalog
name: 视频订阅演员目录改造
description: 用于在阅读 Legado NG 中将视频 RSS 订阅改造成通用演员目录与视频推荐格式，尤其适用于导入旧版订阅备份后迁移 MissAV 风格来源。涵盖源规则检查、目录配置、元数据兼容与验收。
version: 1
---

# 视频订阅演员目录改造

## Purpose

Migrate video RSS sources to the shared recommendation metadata and actor catalog format used by Legado NG. Preserve source-specific request, domain, and media rules while exposing actor catalogs through a consistent app UI.

## Workflow

1. Identify the exact source records by `sourceName` and `sourceUrl`; do not infer that similarly named sources share the same rule set. Back up the complete source records before editing.
2. Inspect `sortUrl`, `searchUrl`, `ruleArticles`, `ruleTitle`, `ruleLink`, `ruleImage`, `ruleContent`, `header`, `sourceComment`, and any `jsLib`. Determine how the site host is resolved, whether page URLs need pagination, and whether an actor listing is already transformed inside the article parser.
3. Configure the source with the shared schema below. Keep site-specific behavior in the source; keep app UI and parsing based on the normalized `Actor` and `Meta` models.
4. Verify the app build and the source JSON/DB record, then install and validate on a connected device when available. Report any blocked device step separately from successful local validation.

## Shared Configuration

Store a JSON object in the source's persisted `videoRecommendConfig` custom value. For legacy sources, place `videoRecommendConfig::<JSON>` in `variableComment`, a non-executable field. The app reads the persisted value first, then `variableComment`, and finally a `//videoRecommendConfig::<JSON>` comment line in `sourceComment` for compatibility. Validate that `url`, `itemSelector`, `nameSelector`, and `linkSelector` are non-empty and that the source JSON remains valid.

```json
{
  "version": 1,
  "actorCatalog": {
    "url": "https://example.test/actors?page={{page}}",
    "pageKey": "page",
    "itemSelector": "li.actor",
    "nameSelector": ".actor-name",
    "linkSelector": "a.actor-link",
    "imageSelector": "img",
    "countSelector": ".works-count"
  }
}
```

`url`, `itemSelector`, `nameSelector`, and `linkSelector` are required. `pageKey` defaults to `page`; image and count selectors are optional. Use CSS selectors supported by Jsoup. Prefer absolute URLs when the source already uses a dynamic or changing host. The page placeholder is replaced with the requested page number.

Normalize metadata to `{"tags":[{"n":"...","u":"..."}],"actors":[{"n":"...","u":"..."}]}` and persist under `videoMeta`. The reader also accepts `genres` / `performers`, and legacy `maMeta` arrays `t` / `a` for backward compatibility.

## Compatibility Rules

- Keep old source behavior intact when actor catalog configuration is absent; hide the catalog UI for that source.
- Never convert actor directory entries into video articles just to display a catalog.
- Keep actor search local to loaded actor names. Clicking an actor card loads works through that actor's direct URL.
- Preserve existing site host selection, cookies, headers, search rules, media extraction, and category URLs.
- For legacy MissAV configs, the app can infer the catalog URL from a `演员目录::` or historical `女优一览::` `sortUrl` entry and use the legacy MissAV selectors.
- For similar MissAV mirrors, validate the actual HTML and paths before reusing selectors; do not assume all mirrors share the same markup.

## Validation Checklist

- Confirm source backup exists and compare source name and URL after migration.
- Confirm the catalog URL resolves to the intended actor listing page and pagination changes the page number.
- Confirm parsed entries have non-empty name and direct works URL; verify avatars and work counts when configured.
- Confirm actor search filters names only and does not invoke site work search.
- Confirm selecting an actor loads that actor's works and normal category/search behavior still works.
- Run `git diff --check` and the project's debug APK build. Install only when a device is listed by ADB; verify the recommendation page on device.
