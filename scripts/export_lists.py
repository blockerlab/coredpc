#!/usr/bin/env python3
"""Export CoreDPC's curated filter lists into plain-text, app-importable files under lists/."""

import base64
import json
import os
import re

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT_ROOT = os.path.dirname(SCRIPT_DIR)
PACK_PATH = os.path.join(PROJECT_ROOT, "src/main/res/raw/builtin_adult_pack.txt")
SEARCH_CATALOG_PATH = os.path.join(
    PROJECT_ROOT, "src/main/java/com/afwsamples/testdpc/policy/selfcontrol/SearchEngineCatalog.java"
)
MANAGER_PATH = os.path.join(
    PROJECT_ROOT, "src/main/java/com/afwsamples/testdpc/policy/selfcontrol/SelfControlManager.java"
)
BYPASS_CATALOG_PATH = os.path.join(
    PROJECT_ROOT, "src/main/res/raw/known_bypass_catalog.json"
)
OUT_DIR = os.path.join(PROJECT_ROOT, "lists")

_JAVA_TOKEN_RE = re.compile(
    r'("(?:\\.|[^"\\])*")|(/\*.*?\*/)|(//[^\n]*)',
    re.DOTALL,
)


def extract_java_string_array(java_text: str, field_name: str) -> list[str]:
    pattern = re.compile(
        rf"public\s+static\s+final\s+String\[\]\s+{re.escape(field_name)}\s*=\s*(?:new\s+String\[\]\s*)?\{{(.*?)\}};",
        re.DOTALL,
    )
    m = pattern.search(java_text)
    if not m:
        raise RuntimeError(f"Could not locate String[] {field_name}")
    body = m.group(1)
    # Strip // line comments and /* ... */ block comments while preserving string literals
    stripped = _JAVA_TOKEN_RE.sub(
        lambda tok: tok.group(1) if tok.group(1) is not None else " ",
        body,
    )
    return re.findall(r'"([^"]+)"', stripped)


def dedupe_preserve(items: list[str], case_sensitive: bool = False) -> list[str]:
    seen = set()
    out = []
    for item in items:
        s = item.strip()
        if not s:
            continue
        key = s if case_sensitive else s.lower()
        if key not in seen:
            seen.add(key)
            out.append(s)
    return out


def write_list(filename: str, items: list[str], case_sensitive: bool = False) -> int:
    clean = dedupe_preserve(items, case_sensitive=case_sensitive)
    path = os.path.join(OUT_DIR, filename)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        for item in clean:
            f.write(item + "\n")
    return len(clean)


def main() -> None:
    os.makedirs(OUT_DIR, exist_ok=True)

    with open(PACK_PATH, "r", encoding="utf-8") as f:
        raw_b64 = "".join(line.strip() for line in f)
    pack = json.loads(base64.b64decode(raw_b64).decode("utf-8"))

    with open(SEARCH_CATALOG_PATH, "r", encoding="utf-8") as f:
        search_java = f.read()
    with open(MANAGER_PATH, "r", encoding="utf-8") as f:
        manager_java = f.read()
    with open(BYPASS_CATALOG_PATH, "r", encoding="utf-8") as f:
        bypass_catalog = json.load(f)

    hi_search = extract_java_string_array(search_java, "HIGH_PRIORITY_ALTERNATIVE_DOMAINS")
    root_search = extract_java_string_array(search_java, "ALTERNATIVE_ROOT_DOMAINS")
    browsers = extract_java_string_array(manager_java, "KNOWN_UNMANAGED_OR_PROXY_BROWSERS")
    browsers.extend(bypass_catalog.get("unmanaged_browsers", []))

    counts = {
        "search_engines_high_priority_domains.txt": write_list(
            "search_engines_high_priority_domains.txt", hi_search
        ),
        "search_engines_domains.txt": write_list(
            "search_engines_domains.txt", hi_search + root_search
        ),
        "adult_domains.txt": write_list(
            "adult_domains.txt", pack.get("roots", []) + pack.get("subdomains", [])
        ),
        "adult_keywords.txt": write_list("adult_keywords.txt", pack.get("keywords", [])),
        "adult_url_substrings.txt": write_list(
            "adult_url_substrings.txt", pack.get("substrings", [])
        ),
        "proxy_domains.txt": write_list(
            "proxy_domains.txt", pack.get("proxy_roots", []) + pack.get("proxy_subs", [])
        ),
        "proxy_keywords.txt": write_list("proxy_keywords.txt", pack.get("proxy_keywords", [])),
        "proxy_url_substrings.txt": write_list(
            "proxy_url_substrings.txt", pack.get("proxy_substrings", [])
        ),
        "ai_nsfw_domains.txt": write_list(
            "ai_nsfw_domains.txt", pack.get("ai_roots", []) + pack.get("ai_subs", [])
        ),
        "ai_nsfw_keywords.txt": write_list("ai_nsfw_keywords.txt", pack.get("ai_keywords", [])),
        "ai_nsfw_url_substrings.txt": write_list(
            "ai_nsfw_url_substrings.txt", pack.get("ai_substrings", [])
        ),
        "anon_viewer_domains.txt": write_list(
            "anon_viewer_domains.txt", pack.get("viewer_roots", []) + pack.get("viewer_subs", [])
        ),
        "anon_viewer_url_substrings.txt": write_list(
            "anon_viewer_url_substrings.txt", pack.get("viewer_substrings", [])
        ),
        "unmanaged_proxy_browsers.txt": write_list(
            "unmanaged_proxy_browsers.txt", browsers, case_sensitive=True
        ),
    }

    readme = [
        "# CoreDPC Plain-Text Filter Lists",
        "",
        "Standalone, one-entry-per-line plain-text exports of CoreDPC's curated filter catalogs",
        "for importing into external DNS filters, blockers, routers, or browser extensions.",
        "",
        "Regenerate after editing `builtin_adult_pack.txt`, `known_bypass_catalog.json`, `SelfControlManager.java`, or `SearchEngineCatalog.java`:",
        "```bash",
        "python3 scripts/export_lists.py",
        "```",
        "",
        "| File | Entries | Contents |",
        "| --- | ---: | --- |",
        f"| `search_engines_domains.txt` | {counts['search_engines_domains.txt']} | All alternative, meta, AI & dark-web search engine domains |",
        f"| `search_engines_high_priority_domains.txt` | {counts['search_engines_high_priority_domains.txt']} | High-priority active alternative search engine domains |",
        f"| `adult_domains.txt` | {counts['adult_domains.txt']} | Adult root domains & subdomains |",
        f"| `adult_keywords.txt` | {counts['adult_keywords.txt']} | Adult & performer keywords (cleaned of common everyday name collisions) |",
        f"| `adult_url_substrings.txt` | {counts['adult_url_substrings.txt']} | High-signal adult URL hostname substrings |",
        f"| `proxy_domains.txt` | {counts['proxy_domains.txt']} | Web proxy & unblocker root domains & subdomains |",
        f"| `proxy_keywords.txt` | {counts['proxy_keywords.txt']} | Web proxy & browser VPN bypass keywords |",
        f"| `proxy_url_substrings.txt` | {counts['proxy_url_substrings.txt']} | Web proxy URL hostname substrings |",
        f"| `ai_nsfw_domains.txt` | {counts['ai_nsfw_domains.txt']} | AI NSFW & undress generator domains |",
        f"| `ai_nsfw_keywords.txt` | {counts['ai_nsfw_keywords.txt']} | AI NSFW & undress generator keywords |",
        f"| `ai_nsfw_url_substrings.txt` | {counts['ai_nsfw_url_substrings.txt']} | AI NSFW URL hostname substrings |",
        f"| `anon_viewer_domains.txt` | {counts['anon_viewer_domains.txt']} | Anonymous social viewer domains (Nitter, Urlebird, etc.) |",
        f"| `anon_viewer_url_substrings.txt` | {counts['anon_viewer_url_substrings.txt']} | Anonymous social viewer hostname substrings |",
        f"| `unmanaged_proxy_browsers.txt` | {counts['unmanaged_proxy_browsers.txt']} | Android package IDs of unmanaged/proxy browsers (`SelfControlManager.java` + `known_bypass_catalog.json`) |",
        "",
        "## Raw Import URLs",
        "- **GitLab (`origin`):** `https://gitlab.com/blockerlab/coredpc/-/raw/main/lists/<filename>`",
        "- **GitHub (if mirrored):** `https://raw.githubusercontent.com/<owner>/<repo>/main/lists/<filename>`",
        "",
    ]
    with open(os.path.join(OUT_DIR, "README.md"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(readme))

    for name, count in counts.items():
        print(f"{name}: {count}")


if __name__ == "__main__":
    main()
