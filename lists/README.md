# CoreDPC Plain-Text Filter Lists

Standalone, one-entry-per-line plain-text exports of CoreDPC's curated filter catalogs
for importing into external DNS filters, blockers, routers, or browser extensions.

Regenerate after editing `builtin_adult_pack.txt`, `known_bypass_catalog.json`, `SelfControlManager.java`, or `SearchEngineCatalog.java`:
```bash
python3 scripts/export_lists.py
```

| File | Entries | Contents |
| --- | ---: | --- |
| `search_engines_domains.txt` | 695 | All alternative, meta, AI & dark-web search engine domains |
| `search_engines_high_priority_domains.txt` | 89 | High-priority active alternative search engine domains |
| `adult_domains.txt` | 5181 | Adult root domains & subdomains |
| `adult_keywords.txt` | 6352 | Adult & performer keywords (cleaned of common everyday name collisions) |
| `adult_url_substrings.txt` | 92 | High-signal adult URL hostname substrings |
| `proxy_domains.txt` | 3640 | Web proxy & unblocker root domains & subdomains |
| `proxy_keywords.txt` | 32 | Web proxy & browser VPN bypass keywords |
| `proxy_url_substrings.txt` | 26 | Web proxy URL hostname substrings |
| `ai_nsfw_domains.txt` | 66 | AI NSFW & undress generator domains |
| `ai_nsfw_keywords.txt` | 8 | AI NSFW & undress generator keywords |
| `ai_nsfw_url_substrings.txt` | 16 | AI NSFW URL hostname substrings |
| `anon_viewer_domains.txt` | 27 | Anonymous social viewer domains (Nitter, Urlebird, etc.) |
| `anon_viewer_url_substrings.txt` | 5 | Anonymous social viewer hostname substrings |
| `unmanaged_proxy_browsers.txt` | 1279 | Android package IDs of unmanaged/proxy browsers (`SelfControlManager.java` + `known_bypass_catalog.json`) |

## Raw Import URLs
- **GitLab (`origin`):** `https://gitlab.com/blockerlab/coredpc/-/raw/main/lists/<filename>`
- **GitHub (if mirrored):** `https://raw.githubusercontent.com/<owner>/<repo>/main/lists/<filename>`
