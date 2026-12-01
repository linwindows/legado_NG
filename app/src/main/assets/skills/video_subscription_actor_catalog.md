---
id: video_subscription_actor_catalog
name: 视频订阅演员目录改造
description: 用于在阅读 Legado NG 中将视频 RSS 订阅改造成通用演员目录与视频推荐格式，尤其适用于导入旧版订阅备份后迁移 MissAV 风格来源。涵盖源规则检查、目录配置、元数据兼容与验收。
version: 3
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

Normalize metadata to `{"tags":[{"n":"...","u":"..."}],"actors":[{"n":"...","u":"..."}]}` and persist under `videoMeta`.

Persistence contract, as implemented in `VideoMetaHelp.parse`:
- The reader loads `source.get("videoMeta")` and falls back to `source.get("maMeta")` when it is blank (`VideoPlayerScreen.kt:79-83`). Both are source variables written through the source's custom-value store, not new database columns.
- `parse` only accepts JSON text. It reads the arrays in this key order: `t`, `tags`, `genres` for tags and `a`, `actors`, `performers` for actors. Each array element must be an object with a non-empty `n` and an optional `u`.
- `parse` does NOT accept a `maMeta` wrapper object around the arrays. When using the legacy key name, store the bare `{"t":[...],"a":[...]}` object under the `maMeta` variable; do not nest it inside another `maMeta` field.
- Nothing writes `videoMeta` automatically. A source that wants similar-type recommendations must populate the variable itself (for example from a `@js:` rule that calls `source.put("videoMeta", json)`), and an actor catalog alone yields no type tags.

## Compatibility Rules

- Keep old source behavior intact when actor catalog configuration is absent; hide the catalog UI for that source.
- Never convert actor directory entries into video articles just to display a catalog.
- Actor search must stay remote. A directory can have 1000+ pages (MissAV: 1437 pages x 24 actors), so filtering loaded names can never find a mid-list actor. Use `{{key}}` in the catalog `url` when the site supports keyword search; otherwise fall back to the source `searchUrl` and extract actors from work detail pages. See "Actor Catalogue Search" below.
- Preserve existing site host selection, cookies, headers, search rules, media extraction, and category URLs.
- For legacy MissAV configs, the app can infer the catalog URL from a `演员目录::` or historical `女优一览::` `sortUrl` entry and use the legacy MissAV selectors.
- For similar MissAV mirrors, validate the actual HTML and paths before reusing selectors; do not assume all mirrors share the same markup.

## Article Rule Pitfalls

These apply to `ruleArticles` / `ruleTitle` / `rulePubDate` / `ruleImage` on video RSS sources; they are what makes a video list look broken.

- `ruleArticles` returning an HTML string per card (for example an `@js:` that slices the grid) scopes every following rule to that card. Prefer that shape, then use short selectors such as `a.text-secondary@text` or `img@data-src` inside it.
- Bare rule text without an `@CSS:` prefix is parsed as an index list first. `span@text` therefore selects child index 1 of the card (still a selector) and silently joins every `span` in that child, while `a.text-secondary@text` also reaches every nested `a` under child index 0. Prefix `@CSS:` whenever the rule is a real selector chain; it also removes the parallelism between bare selectors and index syntax.
- A rule that selects multiple nodes joins their text with newlines. Pair a multi-match selector with a single-target restriction (`:first-child`, an attribute filter, or a `@js:` cleanup) instead of relying on the UI's `maxLines`.
- Site titles often bundle the synopsis into the title anchor, and the site may embed its own line breaks. Normalize whitespace and truncate in `@js:` rather than letting a 900-character title overflow the card.
- A `@js:` tail such as `@text@js:(typeof Clean==="function"?Clean(result):result)` can call a helper from the source's `jsLib`, because `SharedJsScope` evaluates `jsLib` into the shared scope before rules run.
- Verify against the live page HTML before and after the change: count cards, assert one title / one duration / one cover per card, and check no `\n` survives in the title.

## Recommendation Pitfalls

The player-page recommendation list is populated from `videoMeta`, and in practice the app takes `tags[0]` and calls the source's `searchUrl` with it. Two failures follow directly from that, and both look like "recommendation is empty" rather than an error.

- **`searchUrl` must follow the source's dynamic host.** Copying a source often leaves a stale `eval(sourceComment)` or a hard-coded host pointing at a different site's domain. Every other rule may still use the live line and keep working, so only search breaks — and only recommendations go blank. Rewrite `searchUrl` in terms of the source's own base helper (`{{JB_base()}}/search/{{key}}/`) and verify with a real query, not by reading the rule.
- **`videoMeta` tags must be site-searchable.** `<meta name="keywords">` on these sites mixes real tags with theme **category names**. Category names do not appear in titles or actor fields, so `/search/<category-name>/` returns zero results even though the category listing page is full. Verify each candidate word by requesting the search URL and counting parsed items: a tag is usable only if the count is non-zero. Strip the category vocabulary before writing `videoMeta`, and fall back to the first surviving tag so the array is never empty.
- **Write both `videoMeta` and `maMeta`, and include `t`/`a` alongside `tags`/`actors`.** The reader accepts either variable and either key set; emitting all four costs nothing and removes an entire class of "wrote the data but nothing shows" failures.
- **First-entry emptiness is a render-order problem, not a data problem.** `ruleContent` runs when the body is parsed, which happens after the recommendation area renders, so the variable is still empty on the first visit. If the data must exist before that, write it earlier: a side effect inside `ruleImage` (evaluated once per list item) can pre-seed a tag derived from the current list page's category, guarded by an "is it already set" check so it never overwrites real data. Map category slugs to *searchable* tags in that fallback, not to the category's own display name.

## Debugging Pitfalls

- **Native subscription debug does not necessarily fetch the article URL.** Its content stage may request the source's own address, so a rule that looks correct there can still fail in real playback. Do not conclude a content rule works from debug alone.
- **Use `java.log` for field diagnostics.** Logging `baseUrl`, the length of `result`, and whether the extraction regex matched turns "it doesn't work" into a specific cause in one run; read the lines back with the debug-log tool. Remove the logging once stable.
- **A missing media request in the network log does not mean playback failed.** ExoPlayer uses its own stack and bypasses the app's HTTP interceptors, so m3u8 requests never appear there. Judge playback by whether it plays.
- **TLS handshake failures masquerade as rule bugs.** `SSLHandshakeException: connection closed` on every URL means the line is down; the content rule then returns empty and the app reports "no direct link". Recheck connectivity before touching any rule.
- **A comma inside the media URL is usually a red herring.** The `url,{options}` syntax is split on `,{`, so paths containing bare commas are safe. Prefer moving headers into the source's `header` field anyway — it is simpler and removes the doubt.

## Actor Catalogue Search

- **Directory pages and per-actor work pages use different URL shapes.** A directory is `/models/<page>/` while one actor's works are `/models/<slug>/<page>/`. Reusing the directory template for an actor's list silently jumps back to the global directory, which looks like "wrong page number, wrong items". Build `ruleNextPage` from the current path segments instead of a single regex.
- **Pages without pagination elements must return an empty next-page value.** An actor with a single work has no pager at all; returning any URL there sends the reader to an unrelated page.
- **Do not configure `imageSelector` when the site has no actor portraits.** Check the card markup first: a text avatar is a plain `div` with no `img`, no `data-src`, and no inline `style`, so any selector returns empty and the UI shows broken placeholders. Report this as a site data limitation, not a rule defect.

## Validation Checklist

- Confirm source backup exists and compare source name and URL after migration.
- Confirm the catalog URL resolves to the intended actor listing page and pagination changes the page number.
- Confirm parsed entries have non-empty name and direct works URL; verify avatars and work counts when configured.
- Confirm actor search reaches the site (not a local filter): search a name that is not in the first page of the directory and assert a non-empty result. Confirm the search path degrades to work search only when the directory has no keyword endpoint.
- Confirm selecting an actor loads that actor's works and normal category/search behavior still works.
- Confirm after any article rule change that cached articles were purged, because old rows keep the dirty title until the source refetches.
- Run `git diff --check` and the project's debug APK build. Install only when a device is listed by ADB; verify the recommendation page on device.
