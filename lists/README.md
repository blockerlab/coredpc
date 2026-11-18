# CoreDPC Plain-Text Filter Lists

Standalone, one-entry-per-line plain-text exports of CoreDPC's curated filter catalogs
for importing into external DNS filters, blockers, routers, or browser extensions.

Regenerate after editing `builtin_adult_pack.txt` or `SearchEngineCatalog.java`:
```bash
python3 scripts/export_lists.py
```

| File | Entries | Contents |
| --- | ---: | --- |
| `search_engines_domains.txt` | 733 | All alternative, meta, AI & dark-web search engine domains |
| `search_engines_high_priority_domains.txt` | 97 | High-priority active alternative search engine domains |
| `adult_domains.txt` | 5084 | Adult root domains & subdomains |
| `adult_keywords.txt` | 6370 | Adult & performer keywords (cleaned of common everyday name collisions) |
| `adult_url_substrings.txt` | 90 | High-signal adult URL hostname substrings |
| `proxy_domains.txt` | 3619 | Web proxy & unblocker root domains & subdomains |
| `proxy_keywords.txt` | 33 | Web proxy & browser VPN bypass keywords |
| `proxy_url_substrings.txt` | 26 | Web proxy URL hostname substrings |
| `ai_nsfw_domains.txt` | 20 | AI NSFW & undress generator domains |
| `ai_nsfw_keywords.txt` | 8 | AI NSFW & undress generator keywords |
| `ai_nsfw_url_substrings.txt` | 16 | AI NSFW URL hostname substrings |
| `anon_viewer_domains.txt` | 5 | Anonymous social viewer domains (Nitter, Urlebird, etc.) |
| `anon_viewer_url_substrings.txt` | 5 | Anonymous social viewer hostname substrings |
| `unmanaged_proxy_browsers.txt` | 31 | Android package IDs of unmanaged/proxy browsers |

## Raw Import URLs
- **GitLab (`origin`):** `https://gitlab.com/blockerguy/coredpc/-/raw/main/lists/<filename>`
- **GitHub (if mirrored):** `https://raw.githubusercontent.com/<owner>/<repo>/main/lists/<filename>`
