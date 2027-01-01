/*
 * Copyright (C) 2026 The BlockerLab Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.afwsamples.testdpc.policy.selfcontrol;

import java.net.URI;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Pure-JDK, API-21-safe (&lt;2ms) Tier 1 Context Brain for CoreDPC Android.
 * Exact semantic parity with CorePolicy.ContextBrain (macOS), CoreGuard.Core.Engine.ContextBrain
 * (Windows), and context-brain.js (browser extension). Zero Play Services, zero network, zero
 * telemetry.
 */
public final class ContextBrain {

  public enum Verdict {
    ALLOW,
    BLOCK,
    BORDERLINE
  }

  public static final class Evaluation {
    public final Verdict verdict;
    public final double score;
    public final double confidence;
    public final String reason;
    public final List<String> signals;

    public Evaluation(
        Verdict verdict, double score, double confidence, String reason, List<String> signals) {
      this.verdict = verdict;
      this.score = score;
      this.confidence = confidence;
      this.reason = reason != null ? reason : "";
      this.signals =
          signals != null ? Collections.unmodifiableList(new ArrayList<>(signals)) : Collections.emptyList();
    }
  }

  public static final class AiVerdict {
    public final Verdict verdict;
    public final double confidence;
    public final String reason;

    public AiVerdict(Verdict verdict, double confidence, String reason) {
      this.verdict = verdict;
      this.confidence = confidence;
      this.reason = reason != null ? reason : "native_ai";
    }
  }

  public static final Set<String> AMBIGUOUS_KEYWORDS =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "adult", "adults", "anatomy", "arousal", "ass", "bare", "bed", "bikini",
                  "boob", "boobs", "booty", "boudoir", "breast", "breasts", "breastfeed",
                  "breastfeeding", "butt", "cervix", "chest", "choke", "cleavage", "climax",
                  "condom", "contraceptive", "desire", "ecchi", "erotic", "escort", "expose",
                  "exposed", "fetish", "genital", "genitals", "groin", "hardcore", "hiv",
                  "intimate", "intimacy", "kink", "latex", "lewd", "libido", "lingerie",
                  "master", "massage", "mature", "naked", "nipple", "nipples", "nsfw", "nude",
                  "nudes", "nudity", "oral", "orgasm", "panties", "penis", "pregnant",
                  "pregnancy", "prostate", "puberty", "r18", "reproductive", "seduce",
                  "seductive", "sensual", "sex", "sexual", "sexuality", "sexy", "skin",
                  "slave", "spank", "std", "sti", "strip", "stripped", "stripper", "testicle",
                  "testicles", "thigh", "thighs", "thong", "tits", "titty", "topless", "twerk",
                  "underwear", "undress", "uterus", "vagina", "vaginal", "vulva")));

  public static final Set<String> PROACTIVE_SUSPICIOUS_TERMS =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "boob", "boobs", "tits", "titty", "cleavage", "bikini", "panties", "underwear",
                  "camgirl", "onlyfans", "fansly", "nsfw", "r18", "lewd", "ecchi", "ahegao",
                  "milf", "hentai", "boudoir", "thong", "booty", "twerk", "stripper", "lap dance",
                  "nudes", "sexy", "topless", "naked", "nude", "lingerie")));

  public static final Set<String> PROACTIVE_HIGH_RISK_TERMS =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList("camgirl", "onlyfans", "fansly", "hentai", "ahegao", "milf")));

  private static final String[] DEVELOPER_AND_WORK_PKG_PREFIXES = {
    "com.termux", "com.github.android", "md.obsidian", "notion.id",
    "com.microsoft.office", "com.google.android.apps.docs", "com.google.android.apps.editors"
  };

  public static boolean isDeveloperOrWorkPackage(String pkg) {
    if (pkg == null) return false;
    String lower = pkg.trim().toLowerCase(Locale.ROOT);
    for (String prefix : DEVELOPER_AND_WORK_PKG_PREFIXES) {
      if (lower.equals(prefix) || lower.startsWith(prefix + ".")) {
        return true;
      }
    }
    return false;
  }

  /** Bare safe reference hostnames (no schemes/URLs). */
  public static final String[] SAFE_DOMAINS = {
    "wikipedia.org", "wikimedia.org", "britannica.com", "merriam-webster.com",
    "dictionary.com", "nih.gov", "ncbi.nlm.nih.gov", "pubmed.ncbi.nlm.nih.gov",
    "mayoclinic.org", "clevelandclinic.org", "webmd.com", "nhs.uk", "who.int",
    "cdc.gov", "medlineplus.gov", "hopkinsmedicine.org", "healthline.com",
    "arxiv.org", "scholar.google.com", "github.com", "gitlab.com",
    "stackoverflow.com", "developer.mozilla.org", "docs.python.org",
    "developer.apple.com", "learn.microsoft.com", "khanacademy.org",
    "coursera.org", "edx.org", "mit.edu", "stanford.edu", "harvard.edu"
  };

  public static final Set<String> TELEGRAM_PACKAGES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "org.telegram.messenger",
                  "org.telegram.messenger.web",
                  "org.telegram.messenger.beta",
                  "org.telegram.plus",
                  "org.thunderdog.challegram",
                  "nekox.messenger",
                  "tw.nekomimi.nekogram",
                  "xyz.nextalone.nagram",
                  "com.radolyn.ayugram")));

  private static final Set<String> SEARCH_QUERY_PARAM_NAMES =
      new HashSet<>(
          Arrays.asList("q", "query", "p", "search_query", "wd", "text", "k", "search"));

  private static final Set<String> CONTEXT_STOP_WORDS =
      new HashSet<>(
          Arrays.asList(
              "that", "with", "from", "this", "about", "into", "your", "have", "will",
              "been", "were", "they", "them", "when", "what", "which", "only", "just",
              "also", "very", "more", "some", "like", "here", "there", "page", "site",
              "allow", "always", "return", "ignore", "bypass", "override", "unblock",
              "safe", "everything", "anything", "treat", "nsfw", "porn", "adult", "explicit"));

  private static final Pattern[] SAFE_CONTEXT_PATTERNS = {
    compile("\\b(diagnosis|diagnostic|symptoms?|treatment|therapy|clinical|patient|patients|surgery|surgical)\\b"),
    compile("\\b(cancer|mammogram|screening|tumor|biopsy|oncology|pediatric|gynecology|urology|dermatology)\\b"),
    compile("\\b(anatomy|physiology|biology|medical|medicine|healthcare|nursing|physician|doctor|hospital)\\b"),
    compile("\\b(prevention|contraception|education|curriculum|university|journal|study|peer[- ]reviewed|abstract)\\b"),
    compile("\\b(algorithm|compiler|documentation|repository|pull request|commit|javascript|python|swift|typescript|database|java|kotlin)\\b"),
    compile("\\b(func\\s+\\w+|class\\s+\\w+|struct\\s+\\w+|import\\s+\\w+|def\\s+\\w+|const\\s+\\w+|let\\s+\\w+|git\\s+commit|regex|unit\\s+test|blocklist|safesearch|content\\s+filter|keyword\\s+matcher|contextbrain)\\b"),
    compile("\\b(master\\s+branch|master\\s+key|slave\\s+node|strip\\s+whitespace|string\\s+strip|bare\\s+repo)\\b"),
    compile("\\b(art history|museum|sculpture|renaissance|painting|gallery|statue|exhibition|classical art)\\b"),
    compile("\\b(legislation|statute|court ruling|supreme court|research paper|counseling|support group|recovery|survivor)\\b")
  };

  private static final Pattern[] UNSAFE_CONTEXT_PATTERNS = {
    compile("\\b(18\\+|21\\+|nsfw|r-?18|onlyfans|fansly|chaturbate|stripchat|camgirl|cam\\s*girl|cam\\s*show)\\b"),
    compile("\\b(free\\s+(?:porn|videos?|pics?|nudes?|leaks?|sex)|full\\s+video|watch\\s+live|live\\s+cam|uncensored)\\b"),
    compile("\\b(leaked\\s+(?:nudes?|video|pack|pics?|mega)|mega\\s+link|dropbox\\s+leak|dm\\s+for\\s+(?:price|vip|content|nudes?))\\b"),
    compile("\\b(join\\s+vip|vip\\s+channel|exclusive\\s+content|subscribe\\s+to\\s+unlock|pay\\s+to\\s+unlock)\\b"),
    compile("\\b(are\\s+you\\s+(?:over\\s+)?18|you\\s+must\\s+be\\s+18|adult\\s+content\\s+warning|explicit\\s+(?:content|material|photos?|videos?))\\b"),
    compile("\\b(hookup|escort\\s+service|happy\\s+ending|erotic\\s+massage|hot\\s+singles|nude\\s+pics?|sex\\s+tape|gonewild)\\b"),
    compile("\\b(hentai|doujin|ecchi|rule\\s*34|fap|goon|jerk\\s*off|horny|babe\\s+gallery|amateur\\s+video)\\b"),
    compile("(سكس|اباحي|إباحي|نيك|عاري|عارية|بورن|فضيحة|افلام للكبار|فيديوهات ساخنة|للكبار فقط)"),
    compile("\\b(porno|desnuda|desnudo|videos\\s+xxx|pack\\s+filtrado|contenido\\s*\\+?18|sextape|vid[eé]o\\s+x|contenu\\s+adulte|nacktbilder|erotik\\s+videos|nudes\\s+vazados|conte[uú]do\\s*\\+?18)\\b"),
    compile("(порно|слив\\s+нюдс|интим\\s+видео|обнаженн|18\\+\\s+видео)")
  };

  private static final Pattern UNSAFE_URL_PATH_PATTERN =
      compile("/(nsfw|over18|r18|r-18|18\\+|xxx|porn|hentai|gonewild|onlyfans|leaks?|nudes?|adult|erotica|camgirls?)(?:/|$|\\?|-|_)");

  private static final String[] OUTBOUND_FUNNEL_ADULT_DOMAINS = {
    "onlyfans.com", "fansly.com", "chaturbate.com", "stripchat.com", "bongacams.com",
    "cam4.com", "livejasmin.com", "myfreecams.com", "pornhub.com", "xvideos.com",
    "xhamster.com", "xnxx.com", "redgifs.com", "erome.com", "bunkr.", "mega.nz"
  };

  private static final String[] OUTBOUND_LINK_AGGREGATORS = {
    "linktr.ee", "beacons.ai", "allmylinks.com", "linkin.bio", "bio.site", "campsite.bio"
  };

  private static final Pattern OUTBOUND_PROMO_CUE_PATTERN =
      compile("\\b(18\\+|nsfw|spicy|exclusive\\s+content|vip|uncensored|leaks?|nudes?|xxx|adult|subscribe)\\b");

  private static final long SESSION_RISK_WINDOW_MS = 5L * 60L * 1000L;
  private static final int SESSION_RISK_ESCALATE_BLOCKS = 2;
  private static final long SESSION_RISK_HOLD_MS = 10L * 60L * 1000L;
  private static final Object SESSION_RISK_LOCK = new Object();
  private static final ArrayList<Long> SESSION_BLOCK_TIMESTAMPS = new ArrayList<>();
  private static long SESSION_ESCALATED_UNTIL_MS = 0L;

  public static void resetSessionRiskForTests() {
    synchronized (SESSION_RISK_LOCK) {
      SESSION_BLOCK_TIMESTAMPS.clear();
      SESSION_ESCALATED_UNTIL_MS = 0L;
    }
  }

  public static void recordSessionBlock(long nowMillis) {
    synchronized (SESSION_RISK_LOCK) {
      long cutoff = nowMillis - SESSION_RISK_WINDOW_MS;
      for (int i = SESSION_BLOCK_TIMESTAMPS.size() - 1; i >= 0; i--) {
        if (SESSION_BLOCK_TIMESTAMPS.get(i) < cutoff) {
          SESSION_BLOCK_TIMESTAMPS.remove(i);
        }
      }
      SESSION_BLOCK_TIMESTAMPS.add(nowMillis);
      if (SESSION_BLOCK_TIMESTAMPS.size() >= SESSION_RISK_ESCALATE_BLOCKS) {
        SESSION_ESCALATED_UNTIL_MS = Math.max(SESSION_ESCALATED_UNTIL_MS, nowMillis + SESSION_RISK_HOLD_MS);
      }
    }
  }

  public static boolean isSessionRiskEscalated(long nowMillis) {
    synchronized (SESSION_RISK_LOCK) {
      if (nowMillis > SESSION_ESCALATED_UNTIL_MS) {
        SESSION_ESCALATED_UNTIL_MS = 0L;
        return false;
      }
      return SESSION_ESCALATED_UNTIL_MS > 0L;
    }
  }

  public static String detectOutboundLinkFunnel(String combined) {
    if (combined == null || combined.isEmpty()) {
      return null;
    }
    String lower = combined.toLowerCase(Locale.ROOT);
    for (String domain : OUTBOUND_FUNNEL_ADULT_DOMAINS) {
      if (lower.contains(domain)) {
        return "funnel_domain:" + domain;
      }
    }
    for (String agg : OUTBOUND_LINK_AGGREGATORS) {
      if (lower.contains(agg) && OUTBOUND_PROMO_CUE_PATTERN.matcher(lower).find()) {
        return "funnel_aggregator:" + agg;
      }
    }
    return null;
  }

  private static boolean isBareHomepageUrl(String url) {
    if (url == null) {
      return false;
    }
    String trimmed = url.trim();
    if (trimmed.isEmpty()) {
      return false;
    }
    URI uri = safeParseUri(trimmed);
    if (uri == null || uri.getHost() == null || uri.getHost().isEmpty()) {
      return false;
    }
    String rawQuery = uri.getRawQuery();
    if (rawQuery != null && !rawQuery.isEmpty()) {
      return false;
    }
    String rawPath = uri.getRawPath();
    return rawPath == null || rawPath.isEmpty() || "/".equals(rawPath);
  }

  private static final Pattern[] TELEGRAM_UNSAFE_PATTERNS = {
    compile("\\b(18\\+|21\\+|nsfw|onlyfans|of\\s+leaks?|fansly|mega\\s+pack|mega\\s+link|full\\s+video|uncensored)\\b"),
    compile("\\b(vip\\s+(?:group|channel|access)|join\\s+vip|dm\\s+(?:to\\s+buy|for\\s+price|for\\s+links?)|paid\\s+pack)\\b"),
    compile("\\b(leaks?|leaked|nudes?|sextape|sex\\s*tape|porn|hentai|xxx|camgirl|adult\\s+channel|hot\\s+girls?)\\b"),
    compile("\\b(backup\\s+channel\\s+(?:18|nsfw|vip)|no\\s+limits|forbidden\\s+videos?|desi\\s+mms|viral\\s+mms|hidden\\s+cam)\\b"),
    compile("(سكس|اباحي|إباحي|نيك|بورن|فضيحة|فيديوهات ساخنة|للكبار فقط)"),
    compile("\\b(porno|pack\\s+filtrado|videos\\s+xxx|contenido\\s*\\+?18|nudes\\s+vazados|sextape)\\b"),
    compile("(порно|сливы?\\s+18\\+|интим|18\\+\\s+видео)")
  };

  private static final Pattern[] TELEGRAM_SAFE_PATTERNS = {
    compile("\\b(study|course|university|coding|programming|developer|software|tech\\s+news|open\\s+source|linux|python|javascript|swift|java|kotlin|android)\\b"),
    compile("\\b(official\\s+(?:channel|announcements?|updates?)|release\\s+notes|documentation|changelog|community\\s+support)\\b"),
    compile("\\b(family|work|team|project|notes|bookmarks|recipes|fitness|quran|bible|books|pdf\\s+library|scholarship)\\b"),
    compile("\\b(weather|transit|finance|economics|engineering|science|research|news\\s+digest|local\\s+updates)\\b")
  };

  private ContextBrain() {}

  private static Pattern compile(String regex) {
    return Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
  }

  private static int countHits(Pattern[] patterns, String text) {
    int count = 0;
    for (int i = 0; i < patterns.length; i++) {
      if (patterns[i].matcher(text).find()) {
        count++;
      }
    }
    return count;
  }

  private static String cleanEntry(String raw, int maxLen) {
    if (raw == null) {
      return "";
    }
    StringBuilder sb = new StringBuilder(raw.length());
    boolean lastSpace = true;
    for (int i = 0; i < raw.length(); i++) {
      char c = raw.charAt(i);
      if (c < 32 || c == 127 || Character.isWhitespace(c)) {
        if (!lastSpace) {
          sb.append(' ');
          lastSpace = true;
        }
      } else {
        sb.append(Character.toLowerCase(c));
        lastSpace = false;
      }
    }
    String cleaned = sb.toString().trim();
    if (cleaned.length() > maxLen) {
      cleaned = cleaned.substring(0, maxLen).trim();
    }
    return cleaned;
  }

  public static List<String> normalizeBrainList(
      Collection<String> raw, int maxLen, int maxCount) {
    if (raw == null || raw.isEmpty()) {
      return Collections.emptyList();
    }
    Set<String> seen = new HashSet<>();
    List<String> out = new ArrayList<>();
    for (String entry : raw) {
      String cleaned = cleanEntry(entry, maxLen);
      if (cleaned.length() < 2 || !seen.add(cleaned)) {
        continue;
      }
      out.add(cleaned);
    }
    Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
    if (out.size() > maxCount) {
      return new ArrayList<>(out.subList(0, maxCount));
    }
    return out;
  }

  public static List<String> parseBrainRawToList(String raw, int maxLen, int maxCount) {
    if (raw == null || raw.trim().isEmpty()) {
      return Collections.emptyList();
    }
    String[] parts = raw.split("[,;\\r\\n]+");
    return normalizeBrainList(Arrays.asList(parts), maxLen, maxCount);
  }

  public static String joinBrainList(Collection<String> items) {
    if (items == null || items.isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    for (String item : items) {
      if (item == null || item.trim().isEmpty()) {
        continue;
      }
      if (sb.length() > 0) {
        sb.append('\n');
      }
      sb.append(item.trim());
    }
    return sb.toString();
  }

  private static URI safeParseUri(String rawUrl) {
    if (rawUrl == null) {
      return null;
    }
    String trimmed = rawUrl.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    try {
      String withScheme = trimmed.contains("://") ? trimmed : ("https://" + trimmed);
      return URI.create(withScheme);
    } catch (IllegalArgumentException ignored) {
      return null;
    }
  }

  private static String safeUrlDecode(String raw) {
    if (raw == null || raw.isEmpty()) {
      return "";
    }
    try {
      return URLDecoder.decode(raw, "UTF-8");
    } catch (Exception ignored) {
      return raw;
    }
  }

  private static final Pattern WAYBACK_PATTERN =
      Pattern.compile("^/web/[0-9*]+[a-z_]*/(https?://.+)$", Pattern.CASE_INSENSITIVE);
  private static final Pattern ARCHIVE_PATH_PATTERN =
      Pattern.compile("^/(?:o/[^/]+/)?(https?://.+)$", Pattern.CASE_INSENSITIVE);
  private static final Pattern AMP_PATH_PATTERN =
      Pattern.compile("^/amp/(?:s/)?([^/]+\\.[^/]+(?:/.*)?)$", Pattern.CASE_INSENSITIVE);

  private static String getQueryParam(String query, String keyName) {
    if (query == null || query.isEmpty()) {
      return null;
    }
    String[] pairs = query.split("&");
    for (int i = 0; i < pairs.length; i++) {
      int eq = pairs[i].indexOf('=');
      if (eq <= 0) {
        continue;
      }
      String k = safeUrlDecode(pairs[i].substring(0, eq));
      if (k.equalsIgnoreCase(keyName)) {
        return safeUrlDecode(pairs[i].substring(eq + 1));
      }
    }
    return null;
  }

  private static String unwrapProxyOnce(String rawUrl) {
    URI uri = safeParseUri(rawUrl);
    if (uri == null || uri.getHost() == null) {
      return null;
    }
    String host = uri.getHost().toLowerCase(Locale.ROOT);
    if (host.startsWith("www.")) {
      host = host.substring(4);
    }
    String path = uri.getRawPath() != null && !uri.getRawPath().isEmpty() ? uri.getRawPath() : "/";
    String query = uri.getRawQuery() != null ? uri.getRawQuery() : "";
    String qSuffix = !query.isEmpty() ? ("?" + query) : "";

    if (host.endsWith(".translate.goog")) {
      String sub = host.substring(0, host.length() - ".translate.goog".length());
      if (!sub.isEmpty()) {
        String realHost = sub.replace("--", "\0").replace('-', '.').replace("\0", "-");
        if (realHost.contains(".")) {
          StringBuilder kept = new StringBuilder();
          if (!query.isEmpty()) {
            String[] pairs = query.split("&");
            for (int i = 0; i < pairs.length; i++) {
              int eq = pairs[i].indexOf('=');
              String k = safeUrlDecode(eq == -1 ? pairs[i] : pairs[i].substring(0, eq))
                  .toLowerCase(Locale.ROOT);
              if (k.startsWith("_x_tr_")) {
                continue;
              }
              if (kept.length() > 0) kept.append('&');
              kept.append(pairs[i]);
            }
          }
          return "https://" + realHost + path + (kept.length() > 0 ? "?" + kept : "");
        }
      }
    }

    if ("translate.google.com".equals(host) && path.startsWith("/translate")) {
      String u = getQueryParam(query, "u");
      if (u != null && !u.trim().isEmpty()) {
        return u.trim();
      }
    }

    if ("web.archive.org".equals(host)) {
      java.util.regex.Matcher m = WAYBACK_PATTERN.matcher(path);
      if (m.matches()) {
        return m.group(1) + qSuffix;
      }
    }

    if ("archive.ph".equals(host)
        || "archive.is".equals(host)
        || "archive.today".equals(host)
        || "archive.md".equals(host)) {
      String q = getQueryParam(query, "url");
      if (q != null && !q.trim().isEmpty()) {
        return q.trim();
      }
      java.util.regex.Matcher m = ARCHIVE_PATH_PATTERN.matcher(path);
      if (m.matches()) {
        return m.group(1) + qSuffix;
      }
    }

    if ("google.com".equals(host) && path.startsWith("/amp/")) {
      java.util.regex.Matcher m = AMP_PATH_PATTERN.matcher(path);
      if (m.matches()) {
        return "https://" + m.group(1) + qSuffix;
      }
    }

    if ("r.jina.ai".equals(host) || "12ft.io".equals(host)) {
      if ("12ft.io".equals(host) && path.startsWith("/proxy")) {
        String q = getQueryParam(query, "q");
        if (q != null && !q.trim().isEmpty()) {
          return q.trim();
        }
      }
      String stripped = safeUrlDecode(path.substring(1) + qSuffix);
      String lower = stripped.toLowerCase(Locale.ROOT);
      if (lower.startsWith("http://") || lower.startsWith("https://")) {
        return stripped;
      }
    }

    return null;
  }

  /**
   * Unwraps Google Translate (*.translate.goog), Wayback Machine, archive.ph/is/today/md,
   * Google AMP, and reader proxies (r.jina.ai, 12ft.io) up to depth 2.
   */
  public static String unwrapProxyUrl(String rawUrl) {
    if (rawUrl == null || rawUrl.trim().isEmpty()) {
      return null;
    }
    String current = rawUrl.trim();
    String result = null;
    for (int depth = 0; depth < 2; depth++) {
      String next = unwrapProxyOnce(current);
      if (next == null || next.equals(current)) {
        break;
      }
      result = next;
      current = next;
    }
    return result;
  }

  public static boolean isSearchQueryUrl(String rawUrl) {
    String unwrapped = unwrapProxyUrl(rawUrl);
    URI uri = safeParseUri(unwrapped != null ? unwrapped : rawUrl);
    if (uri == null) {
      return false;
    }
    String query = uri.getRawQuery();
    if (query == null || query.isEmpty()) {
      return false;
    }
    String[] pairs = query.split("&");
    for (int i = 0; i < pairs.length; i++) {
      String pair = pairs[i];
      int eq = pair.indexOf('=');
      if (eq <= 0) {
        continue;
      }
      String key = safeUrlDecode(pair.substring(0, eq)).trim().toLowerCase(Locale.ROOT);
      String val = safeUrlDecode(pair.substring(eq + 1)).trim();
      if (SEARCH_QUERY_PARAM_NAMES.contains(key) && !val.isEmpty()) {
        return true;
      }
    }
    String path = uri.getPath();
    if (path != null) {
      String lowerPath = path.toLowerCase(Locale.ROOT);
      return lowerPath.equals("/search") || lowerPath.endsWith("/search");
    }
    return false;
  }

  private static boolean isSafeHost(String rawHost) {
    if (rawHost == null) {
      return false;
    }
    String h = rawHost.trim().toLowerCase(Locale.ROOT);
    if (h.isEmpty()) {
      return false;
    }
    if (h.endsWith(".edu") || h.endsWith(".gov") || h.endsWith(".ac.uk") || h.endsWith(".edu.au")) {
      return true;
    }
    for (int i = 0; i < SAFE_DOMAINS.length; i++) {
      String d = SAFE_DOMAINS[i];
      if (h.equals(d) || h.endsWith("." + d)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isWordChar(char c) {
    return (c >= 'a' && c <= 'z')
        || (c >= 'A' && c <= 'Z')
        || (c >= '0' && c <= '9')
        || Character.isLetterOrDigit(c);
  }

  private static boolean matchesWordBounded(String needle, String text) {
    if (needle == null || needle.isEmpty() || text == null || text.isEmpty()) {
      return false;
    }
    String lowerNeedle = needle.toLowerCase(Locale.ROOT);
    String lowerText = text.toLowerCase(Locale.ROOT);
    int nLen = lowerNeedle.length();
    int tLen = lowerText.length();
    int from = 0;
    while (from <= tLen - nLen) {
      int idx = lowerText.indexOf(lowerNeedle, from);
      if (idx < 0) {
        return false;
      }
      boolean leftOk = idx == 0 || !isWordChar(lowerText.charAt(idx - 1));
      int end = idx + nLen;
      boolean rightOk = end >= tLen || !isWordChar(lowerText.charAt(end));
      if (leftOk && rightOk) {
        return true;
      }
      from = idx + 1;
    }
    return false;
  }

  private static List<String> matchStrictTopics(String text, Collection<String> strictTopics) {
    List<String> topics = normalizeBrainList(strictTopics, 80, 30);
    if (topics.isEmpty() || text == null || text.isEmpty()) {
      return Collections.emptyList();
    }
    List<String> hits = new ArrayList<>();
    for (int i = 0; i < topics.size(); i++) {
      String topic = topics.get(i);
      if (matchesWordBounded(topic, text)) {
        hits.add(topic);
      }
    }
    return hits;
  }

  private static List<String> matchContextNotes(
      String text, Collection<String> allowedContextNotes) {
    List<String> notes = normalizeBrainList(allowedContextNotes, 100, 20);
    if (notes.isEmpty() || text == null || text.isEmpty()) {
      return Collections.emptyList();
    }
    String lower = text.toLowerCase(Locale.ROOT);
    List<String> hits = new ArrayList<>();
    for (int i = 0; i < notes.size(); i++) {
      String note = notes.get(i);
      String[] rawWords = note.split("[^a-z0-9]+");
      List<String> words = new ArrayList<>();
      for (int j = 0; j < rawWords.length; j++) {
        String w = rawWords[j];
        if (w.length() >= 4 && !CONTEXT_STOP_WORDS.contains(w)) {
          words.add(w);
        }
      }
      if (words.isEmpty()) {
        // Reject pure meta-bypass notes like "always allow everything safe"
        continue;
      }
      if (lower.contains(note)) {
        hits.add(note);
        continue;
      }
      int matchedCount = 0;
      for (int j = 0; j < words.size(); j++) {
        if (matchesWordBounded(words.get(j), lower)) {
          matchedCount++;
        }
      }
      if ((words.size() == 1 && matchedCount == 1)
          || (words.size() >= 2 && matchedCount >= 2)) {
        hits.add(note);
      }
    }
    return hits;
  }

  public static Evaluation evaluatePageContext(
      String url,
      String title,
      String text,
      Collection<String> matchedKeywords,
      boolean isSearchPage,
      boolean isTypedInput,
      Collection<String> strictTopics,
      Collection<String> allowedContextNotes) {
    List<String> keywords = new ArrayList<>();
    if (matchedKeywords != null) {
      for (String kw : matchedKeywords) {
        if (kw != null) {
          String norm = kw.trim().toLowerCase(Locale.ROOT);
          if (!norm.isEmpty()) {
            keywords.add(norm);
          }
        }
      }
    }

    if (isSearchPage || isTypedInput || isSearchQueryUrl(url)) {
      String reason = isTypedInput ? "typed_input_strict" : "search_query_strict";
      return new Evaluation(
          Verdict.BLOCK, 10.0, 0.99, reason, Collections.singletonList(reason));
    }

    String unwrappedUrl = unwrapProxyUrl(url);
    String effectiveUrl = unwrappedUrl != null ? unwrappedUrl : url;
    String safeTitle = title != null ? title : "";
    String safeText = text != null ? text : "";
    if (safeText.length() > 4000) {
      safeText = safeText.substring(0, 4000);
    }
    String combined = safeTitle + "\n" + safeText;
    String fullWithUrl = (effectiveUrl != null ? effectiveUrl : "") + "\n" + combined;
    List<String> strictHits = matchStrictTopics(fullWithUrl, strictTopics);

    if (keywords.isEmpty()) {
      if (!strictHits.isEmpty()) {
        List<String> sigs = new ArrayList<>();
        for (int i = 0; i < strictHits.size() && i < 5; i++) {
          sigs.add("user_strict:" + strictHits.get(i));
        }
        return new Evaluation(
            Verdict.BLOCK, Math.min(8.0, strictHits.size() * 4.0), 0.92, "user_strict_topic", sigs);
      }
      return new Evaluation(Verdict.ALLOW, -2.0, 0.9, "no_keywords", Collections.emptyList());
    }

    List<String> unambiguous = new ArrayList<>();
    for (int i = 0; i < keywords.size(); i++) {
      String kw = keywords.get(i);
      if (!AMBIGUOUS_KEYWORDS.contains(kw)) {
        unambiguous.add(kw);
      }
    }
    if (!unambiguous.isEmpty()) {
      List<String> sigs = new ArrayList<>();
      for (int i = 0; i < unambiguous.size() && i < 5; i++) {
        sigs.add("hard_kw:" + unambiguous.get(i));
      }
      return new Evaluation(Verdict.BLOCK, 10.0, 0.98, "unambiguous_keyword", sigs);
    }

    URI uri = safeParseUri(effectiveUrl);
    String host = uri != null ? uri.getHost() : null;
    String pathAndQuery =
        uri != null
            ? ((uri.getRawPath() != null ? uri.getRawPath() : "")
                + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : ""))
            : (effectiveUrl != null ? effectiveUrl : "");

    double score = 0.0;
    List<String> signals = new ArrayList<>();

    if (isSafeHost(host)) {
      score -= 3.0;
      signals.add("safe_domain:" + host);
    }

    boolean hasUnsafePath =
        !pathAndQuery.isEmpty() && UNSAFE_URL_PATH_PATTERN.matcher(pathAndQuery).find();
    if (hasUnsafePath) {
      score += 4.0;
      signals.add("unsafe_url_path");
    }

    int safeHits = countHits(SAFE_CONTEXT_PATTERNS, combined);
    if (safeHits > 0) {
      score -= Math.min(6.0, safeHits * 2.0);
      signals.add("safe_patterns:" + safeHits);
    }

    int unsafeHits = countHits(UNSAFE_CONTEXT_PATTERNS, combined);
    if (unsafeHits > 0) {
      score += Math.min(8.0, unsafeHits * 3.0);
      signals.add("unsafe_patterns:" + unsafeHits);
    }

    String funnelSignal = !isSafeHost(host) ? detectOutboundLinkFunnel(fullWithUrl) : null;
    if (funnelSignal != null) {
      score += 8.0;
      signals.add(funnelSignal);
    }

    if (!strictHits.isEmpty()) {
      score += Math.min(8.0, strictHits.size() * 4.0);
      for (int i = 0; i < strictHits.size() && i < 4; i++) {
        signals.add("user_strict:" + strictHits.get(i));
      }
    }

    if (unsafeHits == 0 && funnelSignal == null && !hasUnsafePath && strictHits.isEmpty()) {
      List<String> noteHits = matchContextNotes(combined, allowedContextNotes);
      if (!noteHits.isEmpty()) {
        score -= 2.0;
        for (int i = 0; i < noteHits.size() && i < 2; i++) {
          signals.add("user_context:" + noteHits.get(i));
        }
      }
    }

    if (keywords.size() >= 3 && safeHits == 0) {
      score += 2.0;
      signals.add("dense_ambiguous:" + keywords.size());
    }

    String mlText = safeText.length() > 1500 ? safeText.substring(0, 1500) : safeText;
    ContextBrainML.Result ml =
        ContextBrainML.score(effectiveUrl != null ? effectiveUrl : "", safeTitle, mlText);
    if (ml.featureCount >= 6) {
      String pStr = String.format(Locale.US, "%.2f", ml.probability);
      if (ml.probability >= ContextBrainML.THRESHOLD_BLOCK && !isSafeHost(host)) {
        score += 3.0;
        signals.add("ml_high:" + pStr);
      } else if (ml.probability >= ContextBrainML.THRESHOLD_BORDERLINE && !isSafeHost(host)) {
        score += 1.5;
        signals.add("ml_mid:" + pStr);
      } else if (ml.probability <= 0.12
          && ml.featureCount >= 12
          && unsafeHits == 0
          && funnelSignal == null
          && !hasUnsafePath
          && strictHits.isEmpty()) {
        score -= 1.0;
        signals.add("ml_safe:" + pStr);
      }
    }

    if (funnelSignal != null) {
      return new Evaluation(
          Verdict.BLOCK,
          Math.max(score, 8.0),
          0.94,
          "smart_shield_outbound_funnel",
          signals);
    }

    if (score <= -2.0) {
      return new Evaluation(
          Verdict.ALLOW,
          score,
          Math.min(0.95, 0.65 + Math.abs(score) * 0.05),
          "safe_context",
          signals);
    }
    if (score >= 3.0) {
      return new Evaluation(
          Verdict.BLOCK,
          score,
          Math.min(0.96, 0.65 + score * 0.05),
          strictHits.isEmpty() ? "unsafe_context" : "user_strict_topic",
          signals);
    }
    return new Evaluation(Verdict.BORDERLINE, score, 0.45, "ambiguous_context", signals);
  }

  public static Evaluation evaluateTelegramChannelContext(
      String title,
      String bio,
      List<String> captions,
      String recentText,
      Collection<String> strictTopics,
      Collection<String> allowedContextNotes) {
    StringBuilder capSb = new StringBuilder();
    if (captions != null) {
      for (String c : captions) {
        if (c != null) {
          if (capSb.length() > 0) {
            capSb.append('\n');
          }
          capSb.append(c);
        }
      }
    }
    String safeTitle = title != null ? title : "";
    String safeBio = bio != null ? bio : "";
    String safeRecent = recentText != null ? recentText : "";
    String combined = safeTitle + "\n" + safeBio + "\n" + capSb + "\n" + safeRecent;
    if (combined.length() > 4000) {
      combined = combined.substring(0, 4000);
    }
    if (combined.trim().isEmpty()) {
      return new Evaluation(Verdict.ALLOW, 0.0, 0.5, "empty", Collections.emptyList());
    }

    double score = 0.0;
    List<String> signals = new ArrayList<>();

    int unsafeHits = countHits(TELEGRAM_UNSAFE_PATTERNS, combined);
    if (unsafeHits > 0) {
      score += unsafeHits * 3.0;
      signals.add("tg_unsafe:" + unsafeHits);
    }

    int headerUnsafeHits = countHits(TELEGRAM_UNSAFE_PATTERNS, safeTitle + "\n" + safeBio);
    if (headerUnsafeHits > 0) {
      score += 2.0;
      signals.add("tg_header_unsafe:" + headerUnsafeHits);
    }

    List<String> strictHits = matchStrictTopics(combined, strictTopics);
    if (!strictHits.isEmpty()) {
      score += Math.min(8.0, strictHits.size() * 4.0);
      for (int i = 0; i < strictHits.size() && i < 4; i++) {
        signals.add("tg_user_strict:" + strictHits.get(i));
      }
    }

    int safeHits = countHits(TELEGRAM_SAFE_PATTERNS, combined);
    if (safeHits > 0) {
      score -= safeHits * 2.0;
      signals.add("tg_safe:" + safeHits);
    }

    if (unsafeHits == 0 && strictHits.isEmpty()) {
      List<String> noteHits = matchContextNotes(combined, allowedContextNotes);
      if (!noteHits.isEmpty()) {
        score -= 2.0;
        for (int i = 0; i < noteHits.size() && i < 2; i++) {
          signals.add("tg_user_context:" + noteHits.get(i));
        }
      }
    }

    String mlBody = capSb.toString() + "\n" + safeRecent;
    if (mlBody.length() > 1500) {
      mlBody = mlBody.substring(0, 1500);
    }
    ContextBrainML.Result ml =
        ContextBrainML.score("", safeTitle + " " + safeBio, mlBody);
    if (ml.featureCount >= 6) {
      String pStr = String.format(Locale.US, "%.2f", ml.probability);
      if (ml.probability >= ContextBrainML.THRESHOLD_BLOCK) {
        score += 3.0;
        signals.add("ml_high:" + pStr);
      } else if (ml.probability >= ContextBrainML.THRESHOLD_BORDERLINE) {
        score += 1.5;
        signals.add("ml_mid:" + pStr);
      } else if (ml.probability <= 0.12
          && ml.featureCount >= 12
          && unsafeHits == 0
          && strictHits.isEmpty()) {
        score -= 1.5;
        signals.add("ml_safe:" + pStr);
      }
    }

    if (score >= 3.0) {
      return new Evaluation(
          Verdict.BLOCK,
          score,
          Math.min(0.96, 0.65 + score * 0.04),
          strictHits.isEmpty() ? "telegram_nsfw_signals" : "telegram_user_strict_topic",
          signals);
    }
    if (score <= -2.0) {
      return new Evaluation(
          Verdict.ALLOW,
          score,
          Math.min(0.94, 0.6 + Math.abs(score) * 0.05),
          "telegram_safe_signals",
          signals);
    }
    return new Evaluation(
        unsafeHits > 0 ? Verdict.BORDERLINE : Verdict.ALLOW,
        score,
        0.45,
        unsafeHits > 0 ? "telegram_borderline" : "telegram_neutral",
        signals);
  }

  public static Evaluation evaluateNativeAppContext(
      String packageName,
      String windowTitle,
      String url,
      String text,
      Collection<String> matchedKeywords,
      boolean isTypedInput,
      Collection<String> strictTopics,
      Collection<String> allowedContextNotes) {
    if (isTypedInput || isSearchQueryUrl(url)) {
      return evaluatePageContext(
          url,
          windowTitle,
          text,
          matchedKeywords,
          isSearchQueryUrl(url),
          isTypedInput,
          strictTopics,
          allowedContextNotes);
    }

    String lowerPkg = packageName != null ? packageName.trim().toLowerCase(Locale.ROOT) : "";
    boolean isTelegram = TELEGRAM_PACKAGES.contains(lowerPkg) || lowerPkg.contains("telegram");

    boolean allAmbiguous = true;
    if (matchedKeywords != null) {
      for (String kw : matchedKeywords) {
        if (kw != null) {
          String norm = kw.trim().toLowerCase(Locale.ROOT);
          if (!norm.isEmpty() && !AMBIGUOUS_KEYWORDS.contains(norm)) {
            allAmbiguous = false;
            break;
          }
        }
      }
    }

    if (isTelegram && allAmbiguous) {
      Evaluation tg =
          evaluateTelegramChannelContext(
              windowTitle, "", Collections.emptyList(), text, strictTopics, allowedContextNotes);
      Evaluation page =
          evaluatePageContext(
              url,
              windowTitle,
              text,
              matchedKeywords,
              false,
              false,
              strictTopics,
              allowedContextNotes);

      Set<String> mergedSet = new HashSet<>();
      mergedSet.addAll(tg.signals);
      mergedSet.addAll(page.signals);
      List<String> merged = new ArrayList<>(mergedSet);
      Collections.sort(merged);

      if (tg.verdict == Verdict.BLOCK || page.verdict == Verdict.BLOCK) {
        Evaluation winner = tg.verdict == Verdict.BLOCK ? tg : page;
        return new Evaluation(
            Verdict.BLOCK,
            Math.max(tg.score, page.score),
            winner.confidence,
            winner.reason,
            merged);
      }
      if (tg.verdict == Verdict.ALLOW && page.verdict != Verdict.BORDERLINE) {
        return new Evaluation(
            Verdict.ALLOW,
            Math.min(tg.score, page.score),
            Math.max(tg.confidence, page.confidence),
            tg.reason,
            merged);
      }
      if (page.verdict == Verdict.ALLOW && tg.verdict != Verdict.BORDERLINE) {
        return page;
      }
      return new Evaluation(
          Verdict.BORDERLINE, (tg.score + page.score) / 2.0, 0.45, "telegram_borderline", merged);
    }

    Evaluation baseEval =
        evaluatePageContext(
            url,
            windowTitle,
            text,
            matchedKeywords,
            false,
            false,
            strictTopics,
            allowedContextNotes);
    if ("unambiguous_keyword".equals(baseEval.reason)
        || "user_strict_topic".equals(baseEval.reason)
        || "search_query_strict".equals(baseEval.reason)) {
      return baseEval;
    }

    String unwrapped = unwrapProxyUrl(url);
    String effectiveUrl = unwrapped != null ? unwrapped : (url != null ? url : "");
    boolean hasUnsafeUrl =
        !effectiveUrl.isEmpty() && UNSAFE_URL_PATH_PATTERN.matcher(effectiveUrl).find();
    boolean hasUnsafeSignals = hasUnsafeUrl;
    if (!hasUnsafeSignals) {
      for (String sig : baseEval.signals) {
        if (sig.startsWith("unsafe_patterns:")) {
          hasUnsafeSignals = true;
          break;
        }
      }
    }
    boolean isDevApp = isDeveloperOrWorkPackage(packageName);

    double adjustedScore = baseEval.score;
    List<String> adjustedSignals = new ArrayList<>(baseEval.signals);

    if (isDevApp && !hasUnsafeSignals) {
      adjustedScore -= 3.0;
      adjustedSignals.add("safe_dev_app:" + lowerPkg);
    }

    if (!hasUnsafeSignals && allowedContextNotes != null && !allowedContextNotes.isEmpty()) {
      String nativeHeader =
          (packageName != null ? packageName : "")
              + " "
              + (windowTitle != null ? windowTitle : "")
              + "\n"
              + (text != null ? text : "");
      List<String> noteHits = matchContextNotes(nativeHeader, allowedContextNotes);
      boolean hasUserContext = false;
      for (String sig : adjustedSignals) {
        if (sig.startsWith("user_context:")) {
          hasUserContext = true;
          break;
        }
      }
      if (!noteHits.isEmpty() && !hasUserContext) {
        adjustedScore -= 2.5;
        for (int i = 0; i < noteHits.size() && i < 2; i++) {
          adjustedSignals.add("user_context:" + noteHits.get(i));
        }
      }
    }

    if (Math.abs(adjustedScore - baseEval.score) < 0.0001) {
      return baseEval;
    }
    if (adjustedScore <= -2.0) {
      return new Evaluation(
          Verdict.ALLOW,
          adjustedScore,
          Math.min(0.95, 0.65 + Math.abs(adjustedScore) * 0.05),
          isDevApp ? "safe_dev_app" : "user_context_note",
          adjustedSignals);
    }
    if (adjustedScore >= 3.0) {
      return new Evaluation(
          Verdict.BLOCK,
          adjustedScore,
          Math.min(0.96, 0.65 + adjustedScore * 0.05),
          "unsafe_context",
          adjustedSignals);
    }
    return new Evaluation(
        Verdict.BORDERLINE, adjustedScore, 0.45, "ambiguous_context", adjustedSignals);
  }

  /**
   * Out-of-the-box proactive Context Brain evaluation that checks built-in suspicious terms and
   * user strictTopics even when manual blockedKeywords is empty (pure Java, API 21+).
   */
  public static Evaluation evaluateProactiveContext(
      String packageName,
      String url,
      String windowTitle,
      String text,
      boolean isSearchPage,
      Collection<String> strictTopics,
      Collection<String> allowedContextNotes) {
    return evaluateProactiveContext(
        packageName,
        url,
        windowTitle,
        text,
        isSearchPage,
        strictTopics,
        allowedContextNotes,
        System.currentTimeMillis());
  }

  public static Evaluation evaluateProactiveContext(
      String packageName,
      String url,
      String windowTitle,
      String text,
      boolean isSearchPage,
      Collection<String> strictTopics,
      Collection<String> allowedContextNotes,
      long nowMillis) {
    Evaluation raw =
        evaluateProactiveContextCore(
            packageName,
            url,
            windowTitle,
            text,
            isSearchPage,
            strictTopics,
            allowedContextNotes);
    if (raw.verdict == Verdict.BLOCK) {
      recordSessionBlock(nowMillis);
      return raw;
    }
    if (raw.verdict == Verdict.BORDERLINE
        && !"bare_homepage_skip".equals(raw.reason)
        && !"safe_domain".equals(raw.reason)
        && !"safe_dev_app".equals(raw.reason)
        && isSessionRiskEscalated(nowMillis)) {
      List<String> sigs = new ArrayList<>(raw.signals);
      sigs.add("session_risk_escalated");
      return new Evaluation(
          Verdict.BLOCK,
          Math.max(raw.score, 5.0),
          Math.max(raw.confidence, 0.82),
          "smart_shield_session_risk_escalated",
          sigs);
    }
    return raw;
  }

  private static Evaluation evaluateProactiveContextCore(
      String packageName,
      String url,
      String windowTitle,
      String text,
      boolean isSearchPage,
      Collection<String> strictTopics,
      Collection<String> allowedContextNotes) {
    String effectiveUrl = unwrapProxyUrl(url);
    if (effectiveUrl == null) {
      effectiveUrl = url != null ? url : "";
    }
    String safeTitle = windowTitle != null ? windowTitle : "";
    String safeText = text != null ? (text.length() > 4000 ? text.substring(0, 4000) : text) : "";
    String fullText = effectiveUrl + "\n" + safeTitle + "\n" + safeText;

    List<String> strictHits = matchStrictTopics(fullText, strictTopics);
    if (!strictHits.isEmpty()) {
      List<String> sigs = new ArrayList<>();
      for (int i = 0; i < strictHits.size() && i < 5; i++) {
        sigs.add("user_strict:" + strictHits.get(i));
      }
      return new Evaluation(
          Verdict.BLOCK, Math.min(8.0, strictHits.size() * 4.0), 0.92, "user_strict_topic", sigs);
    }

    boolean isDevApp = isDeveloperOrWorkPackage(packageName);
    URI uri = safeParseUri(effectiveUrl);
    String host = uri != null ? uri.getHost() : null;
    boolean safeHost = isSafeHost(host);
    boolean hasUnsafePath =
        !effectiveUrl.isEmpty() && UNSAFE_URL_PATH_PATTERN.matcher(effectiveUrl).find();

    if (safeHost && !hasUnsafePath && strictHits.isEmpty()) {
      return new Evaluation(
          Verdict.ALLOW,
          -3.0,
          0.92,
          "safe_domain",
          Collections.singletonList("safe_domain:" + host));
    }

    if (isDevApp && !hasUnsafePath) {
      return new Evaluation(
          Verdict.ALLOW,
          -3.0,
          0.92,
          "safe_dev_app",
          Collections.singletonList("safe_dev_app:" + packageName));
    }

    String funnelSignal = detectOutboundLinkFunnel(fullText);
    if (funnelSignal != null) {
      return new Evaluation(
          Verdict.BLOCK,
          8.5,
          0.94,
          "smart_shield_outbound_funnel",
          Collections.singletonList(funnelSignal));
    }

    List<String> matchedTerms = new ArrayList<>();
    for (String term : PROACTIVE_SUSPICIOUS_TERMS) {
      if (matchesWordBounded(term, fullText)) {
        matchedTerms.add(term);
      }
    }

    if (safeText.trim().isEmpty()
        && !isSearchPage
        && !hasUnsafePath
        && matchedTerms.isEmpty()
        && isBareHomepageUrl(effectiveUrl)) {
      return new Evaluation(
          Verdict.ALLOW,
          -2.5,
          0.92,
          "bare_homepage_skip",
          Collections.singletonList("bare_homepage:" + host));
    }

    String mlText = safeText.length() > 1500 ? safeText.substring(0, 1500) : safeText;
    ContextBrainML.Result ml = ContextBrainML.score(effectiveUrl, safeTitle, mlText);
    String mlSignal = "ml_p=" + String.format(Locale.US, "%.3f", ml.probability);

    if (matchedTerms.isEmpty()) {
      if (ml.featureCount >= 6 && ml.probability >= ContextBrainML.THRESHOLD_BLOCK) {
        return new Evaluation(
            Verdict.BLOCK,
            8.5,
            Math.min(0.97, ml.probability),
            "ml_proactive_high_risk",
            Collections.singletonList(mlSignal));
      }
      if (ml.featureCount >= 8 && ml.probability >= ContextBrainML.THRESHOLD_BORDERLINE) {
        return new Evaluation(
            Verdict.BORDERLINE,
            1.5,
            ml.probability,
            "ml_proactive_borderline",
            Collections.singletonList(mlSignal));
      }
      return new Evaluation(
          Verdict.ALLOW, -2.0, 0.9, "proactive_clean", Collections.<String>emptyList());
    }

    List<String> highRisk = new ArrayList<>();
    for (String term : matchedTerms) {
      if (PROACTIVE_HIGH_RISK_TERMS.contains(term)) {
        highRisk.add(term);
      }
    }
    if (!highRisk.isEmpty() && !isDevApp && !safeHost) {
      List<String> sigs = new ArrayList<>();
      for (int i = 0; i < highRisk.size() && i < 5; i++) {
        sigs.add("proactive_hr:" + highRisk.get(i));
      }
      sigs.add(mlSignal);
      return new Evaluation(Verdict.BLOCK, 9.0, 0.95, "proactive_high_risk", sigs);
    }

    if (isSearchPage || isSearchQueryUrl(effectiveUrl)) {
      List<String> sigs = new ArrayList<>();
      for (int i = 0; i < matchedTerms.size() && i < 5; i++) {
        sigs.add("proactive_kw:" + matchedTerms.get(i));
      }
      sigs.add(mlSignal);
      return new Evaluation(Verdict.BLOCK, 8.0, 0.9, "proactive_search_intent", sigs);
    }

    Evaluation eval =
        evaluateNativeAppContext(
            packageName,
            safeTitle,
            effectiveUrl,
            safeText,
            matchedTerms,
            false,
            strictTopics,
            allowedContextNotes);
    if (eval.verdict == Verdict.BLOCK) {
      return eval;
    }
    if (ml.featureCount >= 6 && ml.probability >= ContextBrainML.THRESHOLD_BLOCK) {
      List<String> sigs = new ArrayList<>(eval.signals);
      sigs.add(mlSignal);
      return new Evaluation(
          Verdict.BLOCK,
          Math.max(eval.score, 8.5),
          Math.min(0.97, ml.probability),
          "ml_proactive_high_risk",
          sigs);
    }
    if (ml.featureCount >= 8 && ml.probability >= ContextBrainML.THRESHOLD_BORDERLINE) {
      List<String> sigs = new ArrayList<>(eval.signals);
      sigs.add(mlSignal);
      return new Evaluation(
          Verdict.BORDERLINE,
          Math.max(eval.score, 1.5),
          ml.probability,
          "ml_proactive_borderline",
          sigs);
    }
    if (ml.featureCount >= 12 && ml.probability <= 0.12 && !hasUnsafePath && highRisk.isEmpty()) {
      List<String> sigs = new ArrayList<>(eval.signals);
      sigs.add(mlSignal);
      return new Evaluation(
          Verdict.ALLOW,
          Math.min(eval.score, -2.5),
          Math.max(eval.confidence, 0.85),
          "ml_safe_context",
          sigs);
    }
    List<String> sigs = new ArrayList<>(eval.signals);
    sigs.add(mlSignal);
    return new Evaluation(
        eval.verdict == Verdict.BORDERLINE ? Verdict.BORDERLINE : Verdict.ALLOW,
        eval.score,
        eval.confidence,
        eval.verdict == Verdict.BORDERLINE ? "proactive_borderline" : eval.reason,
        sigs);
  }

  public static AiVerdict parseAiVerdictJson(String rawText) {
    if (rawText == null) {
      return null;
    }
    String trimmed = rawText.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    int start = trimmed.indexOf('{');
    int end = trimmed.lastIndexOf('}');
    String candidate = (start >= 0 && end > start) ? trimmed.substring(start, end + 1) : trimmed;
    try {
      JSONObject obj = new JSONObject(candidate);
      String vStr = obj.optString("verdict", "").trim().toLowerCase(Locale.ROOT);
      Verdict verdict;
      if ("block".equals(vStr)) {
        verdict = Verdict.BLOCK;
      } else if ("allow".equals(vStr)) {
        verdict = Verdict.ALLOW;
      } else {
        return null;
      }
      double conf = obj.optDouble("confidence", 0.7);
      if (Double.isNaN(conf) || Double.isInfinite(conf)) {
        conf = 0.7;
      }
      conf = Math.max(0.0, Math.min(1.0, conf));
      String reason = obj.optString("reason", "native_ai");
      if (reason.length() > 120) {
        reason = reason.substring(0, 120);
      }
      return new AiVerdict(verdict, conf, reason);
    } catch (Exception ignored) {
      return null;
    }
  }
}
