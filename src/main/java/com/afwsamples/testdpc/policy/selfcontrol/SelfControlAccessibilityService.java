/*
 * Copyright (C) 2026 The Android Open Source Project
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

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * High-performance Accessibility Service capable of matching 50,000+ blocked keywords, actor names,
 * and phrases in O(TextLength) time (~0.05ms per screen) using a pre-compiled in-memory
 * {@link CompiledKeywordIndex} (O(1) HashSet for single words + O(1) first-word HashMap for
 * multi-word names/phrases).
 */
public class SelfControlAccessibilityService extends AccessibilityService {

  private static final String TAG = "SelfCtrlA11y";

  private static final long MIN_BACK_ACTION_INTERVAL_MS = 750L;
  private static final long ESCALATE_TO_HOME_WINDOW_MS = 2200L;
  private static final long SCROLL_SCAN_DEBOUNCE_MS = 140L;
  private static final long CONTENT_CHANGE_DEBOUNCE_MS = 100L;

  private long mLastBackActionMillis = 0L;
  private long mLastScrollScanMillis = 0L;
  private long mLastContentChangeScanMillis = 0L;
  private String mLastBlockedPackage = "";
  private int mConsecutiveBlocksInPackage = 0;
  private String mCurrentActivity = "";
  private String mCurrentPackage = "";
  private String mLastInspectedProtectedCompanionPkg = "";
  private long mLastInspectedProtectedCompanionMs = 0L;

  // Cached compiled indexes so SharedPreferences strings are never re-split on every scroll event
  private static String sCachedUserKeywordsRaw = null;
  private static CompiledKeywordIndex sCachedUserKeywordsIndex = null;

  private static String sCachedUrlBlocklistSig = null;
  private static CompiledKeywordIndex sCachedUrlBlocklistIndex = null;

  private static String sCachedSettingsSectionsRaw = null;
  private static CompiledKeywordIndex sCachedSettingsSectionsIndex = null;

  private static String sCachedTelegramWhitelistRaw = null;
  private static CompiledKeywordIndex sCachedTelegramWhitelistIndex = null;

  private static String sCachedBuiltinPackSig = null;
  private static CompiledKeywordIndex sBuiltinNsfwIndex = null;
  private static CompiledKeywordIndex sTelegramGlobalSearchIndex = null;
  private static CompiledKeywordIndex sAccessibilitySelfLockIndex = null;

  private static String sCachedCompanionAppsSig = null;
  private static Map<String, Set<String>> sCachedCompanionLabelsMap = new HashMap<>();

  private static volatile boolean sIsServiceConnected = false;

  public static boolean isServiceConnected() {
    return sIsServiceConnected;
  }

  private static final String[] YOUTUBE_SHORTS_VIEW_IDS = {
    "com.google.android.youtube:id/reel_recycler",
    "com.google.android.youtube:id/reel_player_page_container",
    "com.google.android.youtube:id/reel_watch_fragment_root"
  };

  private static final String[] INSTAGRAM_REELS_VIEW_IDS = {
    "com.instagram.android:id/clips_viewer_view_pager",
    "com.instagram.android:id/clips_video_container"
  };

  private static final Set<String> TELEGRAM_PACKAGES =
      new HashSet<>(
          Arrays.asList(
              "org.telegram.messenger",
              "org.telegram.messenger.web",
              "org.telegram.messenger.beta",
              "org.telegram.plus",
              "org.thunderdog.challegram",
              "tw.nekomimi.nekogram",
              "app.nicegram",
              "com.iMe.android",
              "uz.unnarsx.cherrygram"));

  private static final Set<String> DEFAULT_PRODUCTIVITY_SAFE_APPS =
      new HashSet<>(
          Arrays.asList(
              // Messaging & Calling
              "com.whatsapp",
              "com.whatsapp.w4b",
              "org.thoughtcrime.securesms", // Signal
              "com.google.android.apps.messaging",
              "com.google.android.dialer",
              "com.android.dialer",
              "com.google.android.contacts",
              "com.android.contacts",
              "com.google.android.apps.tachyon", // Meet
              // Notes & Productivity
              "com.google.android.keep",
              "com.microsoft.office.onenote",
              "notion.id",
              "md.obsidian",
              "com.evernote",
              // Documents & Storage
              "com.google.android.apps.docs",
              "com.google.android.apps.docs.editors.docs",
              "com.google.android.apps.docs.editors.sheets",
              "com.google.android.apps.docs.editors.slides",
              "com.microsoft.office.officehubrow",
              "com.microsoft.office.word",
              "com.microsoft.office.excel",
              "com.microsoft.office.powerpoint",
              "com.adobe.reader",
              // Email
              "com.google.android.gm",
              "com.microsoft.office.outlook",
              "ch.protonmail.android",
              // AI Assistants & Productivity
              "com.google.android.apps.bard", // Google Gemini
              "com.openai.chatgpt",
              "com.anthropic.claude"));

  /**
   * Base64-encoded built-in adult/NSFW word-boundary tokens for the Telegram Adult Shield.
   */
  private static final String BUILTIN_NSFW_TOKENS_B64 =
      "cG9ybixwb3Jubyx4eHgseG54eCx4dmlkZW9zLHBvcm5odWIsbnNmdyxonlyfansLG9ubHlmYW5zLGZhbnNseSxo"
          + "ZW50YWksbnVkZSxudWRlcyxudWRpdHksY2FtZ2lybCxjYW1naXJscyxjaGF0dXJiYXRlLHJlZGdpZnMsYnJhen"
          + "plcnMsZXJvdGljLGFkdWx0dmlkZW8sYWR1bHRjaGFubmVsLDE4KyxleHBsaWNpdCxibG93am9iLGhvb2tlcixl"
          + "c2NvcnQsc2V4dGluZyxzZXh0YW5kLGRlZXBmYWtlLGxlYWtlZG51ZGVz";

  /**
   * Pre-compiled O(1) keyword & multi-word actor/phrase index.
   * Scanning a screen of W words takes O(W) hash lookups regardless of whether the index contains
   * 10 keywords or 100,000 actor names.
   */
  public static final class CompiledKeywordIndex {
    private static final Set<String> MULTI_PART_TLDS =
        new HashSet<>(
            Arrays.asList(
                "co.uk", "org.uk", "me.uk", "com.au", "com.br", "co.jp", "co.kr", "co.nz",
                "co.za", "com.mx", "com.tr", "com.tw", "com.hk", "com.sg", "com.ar", "co.in",
                "co.il"));

    final Set<String> singleWords = new HashSet<>();
    final Map<String, List<String[]>> phrasesByFirstWord = new HashMap<>();
    final List<String> prefixWildcards = new ArrayList<>();
    final List<String> specialSymbols = new ArrayList<>();
    final Set<String> exactBlockedHosts = new HashSet<>();
    final Set<String> explicitBlockedRoots = new HashSet<>();
    final List<String> highYieldSubstrings = new ArrayList<>();
    boolean isEmpty = true;

    private static final Set<String> BENIGN_EXCLUSIONS =
        new HashSet<>(
            Arrays.asList(
                "facebook", "articles", "article", "signup", "signin", "login", "tools", "users",
                "user", "profiles", "profile", "projects", "project", "groups", "group", "styles",
                "style", "previews", "preview", "redirects", "redirect", "recruits", "recruit",
                "ranks", "rank", "rabbits", "rabbit", "queens", "queen", "lyrics", "lyric",
                "lives", "life", "exits", "exit", "creatives", "creative", "clicks", "click",
                "auctions", "auction", "animals", "animal", "shared", "share", "hosted", "host",
                "stats", "stat", "thumbs", "thumb", "women", "woman", "openx", "badoo", "celeb",
                "deeper", "avalon", "best10", "skype", "imgur", "comodo", "fantasti", "fantastic",
                "fastsurf", "fastpic", "fastpics", "faithweb", "list", "nicole",
                "artwork", "bloggers", "mainstream", "tracking", "webmasters",
                "alisa", "angelika", "colette", "jasmin", "leanna", "sonia", "bunnie", "gratuit"));

    public void addDomainPack(
        Set<String> roots, Set<String> exactSubdomains, List<String> substrings) {
      if (roots != null && !roots.isEmpty()) {
        explicitBlockedRoots.addAll(roots);
        exactBlockedHosts.addAll(roots);
        isEmpty = false;
      }
      if (exactSubdomains != null && !exactSubdomains.isEmpty()) {
        exactBlockedHosts.addAll(exactSubdomains);
        isEmpty = false;
      }
      if (substrings != null && !substrings.isEmpty()) {
        highYieldSubstrings.addAll(substrings);
        isEmpty = false;
      }
    }

    public static CompiledKeywordIndex compile(String rawInput) {
      return compile(rawInput, false);
    }

    public static CompiledKeywordIndex compile(String rawInput, boolean filterBenignExclusions) {
      CompiledKeywordIndex idx = new CompiledKeywordIndex();
      if (TextUtils.isEmpty(rawInput)) {
        return idx;
      }
      int len = rawInput.length();
      int start = 0;
      for (int i = 0; i <= len; i++) {
        char c = i < len ? rawInput.charAt(i) : ',';
        if (c == ',' || c == '\n' || c == '\r') {
          if (i > start) {
            idx.addRule(rawInput.substring(start, i), filterBenignExclusions);
          }
          start = i + 1;
        }
      }
      return idx;
    }

    void addRule(String rawRule) {
      addRule(rawRule, false);
    }

    void addRule(String rawRule, boolean filterBenignExclusions) {
      String rule =
          rawRule
              .replace("\u200B", "")
              .replace("\u200C", "")
              .replace("\u200D", "")
              .trim()
              .toLowerCase(Locale.ROOT);
      if (rule.isEmpty()) {
        return;
      }
      isEmpty = false;

      if (rule.equals("\uD83D\uDD1E") || rule.equals("18+")) {
        specialSymbols.add(rule);
        return;
      }

      if (rule.endsWith("*") && rule.length() > 1) {
        prefixWildcards.add(rule.substring(0, rule.length() - 1));
        return;
      }

      if (rule.indexOf('.') > 0 && rule.indexOf(' ') == -1) {
        exactBlockedHosts.add(rule);
      }

      List<String> tokens = tokenizeWords(rule);
      if (tokens.isEmpty()) {
        return;
      }
      if (tokens.size() == 1) {
        String word = tokens.get(0);
        if (filterBenignExclusions && BENIGN_EXCLUSIONS.contains(word)) {
          return;
        }
        singleWords.add(word);
        // Pre-insert simple plural for words >= 4 chars so lookup stays O(1)
        if (word.length() >= 4 && !word.endsWith("s")) {
          singleWords.add(word + "s");
        }
      } else {
        String first = tokens.get(0);
        String[] phraseArr = tokens.toArray(new String[0]);
        List<String[]> bucket = phrasesByFirstWord.get(first);
        if (bucket == null) {
          bucket = new ArrayList<>(2);
          phrasesByFirstWord.put(first, bucket);
        }
        bucket.add(phraseArr);
      }
    }

    /**
     * Matches any single word, multi-word actor name/phrase, or prefix wildcard in O(TextWords)
     * time.
     */
    public String match(String rawText) {
      if (isEmpty || TextUtils.isEmpty(rawText)) {
        return null;
      }
      String cleaned =
          rawText
              .replace("\u200B", "")
              .replace("\u200C", "")
              .replace("\u200D", "")
              .toLowerCase(Locale.ROOT);

      // 1. Check special symbols (e.g. 🔞 or 18+)
      for (int s = 0; s < specialSymbols.size(); s++) {
        String sym = specialSymbols.get(s);
        if ("\uD83D\uDD1E".equals(sym)) {
          if (cleaned.contains(sym)) {
            return sym;
          }
        } else {
          int pos = cleaned.indexOf(sym);
          if (pos != -1 && (pos == 0 || !Character.isLetterOrDigit(cleaned.charAt(pos - 1)))) {
            return sym;
          }
        }
      }

      // 1b. O(1) Exact Subdomain & Root Domain lookup when text contains a dot (URL bars, links)
      if ((!exactBlockedHosts.isEmpty() || !explicitBlockedRoots.isEmpty())
          && cleaned.indexOf('.') != -1) {
        String matchedHost = matchHostCandidates(cleaned);
        if (matchedHost != null) {
          return matchedHost;
        }
      }

      // 2. Tokenize text once into word tokens and perform O(1) HashSet / HashMap lookups
      List<String> words = tokenizeWords(cleaned);
      int wordCount = words.size();
      for (int i = 0; i < wordCount; i++) {
        String w = words.get(i);

        // O(1) single-word lookup
        if (singleWords.contains(w)) {
          return w;
        }

        // O(1) first-word lookup for multi-word actor names & phrases
        List<String[]> candidatePhrases = phrasesByFirstWord.get(w);
        if (candidatePhrases != null) {
          for (int p = 0; p < candidatePhrases.size(); p++) {
            String[] phrase = candidatePhrases.get(p);
            if (i + phrase.length <= wordCount) {
              boolean allMatch = true;
              for (int k = 1; k < phrase.length; k++) {
                String screenWord = words.get(i + k);
                String targetWord = phrase[k];
                if (!screenWord.equals(targetWord)
                    && !(targetWord.length() >= 4 && screenWord.equals(targetWord + "s"))) {
                  allMatch = false;
                  break;
                }
              }
              if (allMatch) {
                return TextUtils.join(" ", phrase);
              }
            }
          }
        }

        // Check explicit prefix* rules if any exist
        for (int p = 0; p < prefixWildcards.size(); p++) {
          String prefix = prefixWildcards.get(p);
          if (w.startsWith(prefix)) {
            return prefix + "*";
          }
        }

        // Check zero-false-positive high-yield substrings inside compound words
        if (!highYieldSubstrings.isEmpty() && w.length() >= 4) {
          for (int s = 0; s < highYieldSubstrings.size(); s++) {
            String sub = highYieldSubstrings.get(s);
            if (w.contains(sub)) {
              return sub;
            }
          }
        }
      }
      return null;
    }

    private static List<String> tokenizeWords(String lowerText) {
      List<String> tokens = new ArrayList<>();
      int len = lowerText.length();
      int tokenStart = -1;
      for (int i = 0; i < len; i++) {
        char c = lowerText.charAt(i);
        if (Character.isLetterOrDigit(c)) {
          if (tokenStart == -1) {
            tokenStart = i;
          }
        } else if (tokenStart != -1) {
          tokens.add(lowerText.substring(tokenStart, i));
          tokenStart = -1;
        }
      }
      if (tokenStart != -1) {
        tokens.add(lowerText.substring(tokenStart));
      }
      return tokens;
    }

    private String matchHostCandidates(String lowerText) {
      int len = lowerText.length();
      int start = -1;
      boolean hasDot = false;
      for (int i = 0; i <= len; i++) {
        char c = i < len ? lowerText.charAt(i) : ' ';
        if (Character.isLetterOrDigit(c) || c == '-' || c == '.') {
          if (start == -1) {
            start = i;
            hasDot = false;
          }
          if (c == '.') {
            hasDot = true;
          }
        } else if (start != -1) {
          if (hasDot && (i - start) >= 4) {
            String hit = checkSingleHostCandidate(lowerText.substring(start, i));
            if (hit != null) {
              return hit;
            }
          }
          start = -1;
          hasDot = false;
        }
      }
      return null;
    }

    private String checkSingleHostCandidate(String candidate) {
      int s = 0;
      int e = candidate.length();
      while (s < e && (candidate.charAt(s) == '.' || candidate.charAt(s) == '-')) {
        s++;
      }
      while (e > s && (candidate.charAt(e - 1) == '.' || candidate.charAt(e - 1) == '-')) {
        e--;
      }
      if (e - s < 4) {
        return null;
      }
      String host = candidate.substring(s, e);
      if (host.indexOf('.') == -1) {
        return null;
      }
      // 1. Exact hostname/subdomain match (blocks specific subdomains like xyz.tumblr.com without
      // blocking tumblr.com!)
      if (exactBlockedHosts.contains(host)) {
        return host;
      }
      String cleanHost = host.startsWith("www.") ? host.substring(4) : host;
      if (exactBlockedHosts.contains(cleanHost)) {
        return cleanHost;
      }
      // 2. Explicit adult & proxy root-domain match (blocks any *.blockedroot.com)
      if (!explicitBlockedRoots.isEmpty()) {
        String root = extractRootDomain(cleanHost);
        if (explicitBlockedRoots.contains(root)) {
          return root;
        }
      }
      // 3. High-yield hostname substring match (blocks any adult or web-proxy hostname)
      if (!highYieldSubstrings.isEmpty()) {
        for (int i = 0; i < highYieldSubstrings.size(); i++) {
          String sub = highYieldSubstrings.get(i);
          if (cleanHost.contains(sub)) {
            return sub;
          }
        }
      }
      return null;
    }

    private static String extractRootDomain(String host) {
      int lastDot = host.lastIndexOf('.');
      if (lastDot <= 0) {
        return host;
      }
      int secondLastDot = host.lastIndexOf('.', lastDot - 1);
      if (secondLastDot <= 0) {
        return host;
      }
      String lastTwo = host.substring(secondLastDot + 1);
      if (MULTI_PART_TLDS.contains(lastTwo)) {
        int thirdLastDot = host.lastIndexOf('.', secondLastDot - 1);
        return thirdLastDot <= 0 ? host : host.substring(thirdLastDot + 1);
      }
      return lastTwo;
    }
  }

  private CompiledKeywordIndex getBuiltinNsfwIndex() {
    String sig = SelfControlManager.getBuiltinPackConfigSignature(this);
    if (sBuiltinNsfwIndex == null || !TextUtils.equals(sig, sCachedBuiltinPackSig)) {
      try {
        String packCsv = SelfControlManager.getBuiltinAdultPackKeywordsCsv(this);
        String fallbackCsv =
            new String(
                Base64.decode(BUILTIN_NSFW_TOKENS_B64, Base64.DEFAULT), StandardCharsets.UTF_8);
        CompiledKeywordIndex idx =
            CompiledKeywordIndex.compile(
                packCsv + "," + fallbackCsv + ",\uD83D\uDD1E,18+,nsfw,onlyfans",
                /* filterBenignExclusions= */ true);
        idx.addDomainPack(
            SelfControlManager.getBuiltinAdultPackRootDomains(this),
            SelfControlManager.getBuiltinAdultPackSubdomains(this),
            SelfControlManager.getBuiltinAdultPackSubstrings(this));
        sBuiltinNsfwIndex = idx;
        sCachedBuiltinPackSig = sig;
      } catch (Exception e) {
        sBuiltinNsfwIndex = CompiledKeywordIndex.compile("\uD83D\uDD1E,18+,nsfw");
      }
    }
    return sBuiltinNsfwIndex;
  }

  private static CompiledKeywordIndex getAccessibilitySelfLockIndex() {
    if (sAccessibilitySelfLockIndex == null) {
      sAccessibilitySelfLockIndex =
          CompiledKeywordIndex.compile(
              "use coredpc service,turn off coredpc service,stop coredpc service,"
                  + "use coredpc,turn off coredpc,stop coredpc,"
                  + "use core dpc,turn off core dpc,stop core dpc,"
                  + "use blockerdpc guard,turn off blockerdpc guard,stop blockerdpc guard,"
                  + "use blockerdpc,turn off blockerdpc,stop blockerdpc,"
                  + "use blocker dpc,turn off blocker dpc,stop blocker dpc,"
                  + "use aegis policy guard,turn off aegis policy guard,stop aegis policy guard,"
                  + "use aegis guard,turn off aegis guard,stop aegis guard,"
                  + "use testdpc policy guard,turn off testdpc policy guard,stop testdpc policy guard,"
                  + "use testdpc screen guard,turn off testdpc screen guard,stop testdpc screen guard,"
                  + "use system policy screen guard,turn off system policy screen guard,stop system policy screen guard");
    }
    return sAccessibilitySelfLockIndex;
  }

  private static CompiledKeywordIndex getTelegramGlobalSearchIndex() {
    if (sTelegramGlobalSearchIndex == null) {
      sTelegramGlobalSearchIndex =
          CompiledKeywordIndex.compile("global search,global results,channels and bots");
    }
    return sTelegramGlobalSearchIndex;
  }

  private CompiledKeywordIndex getUserKeywordsIndex() {
    String raw =
        SelfControlManager.getBlockedKeywordsRaw(this)
            + "||"
            + SelfControlManager.getBuiltinPackExceptionsRaw(this);
    if (!TextUtils.equals(raw, sCachedUserKeywordsRaw) || sCachedUserKeywordsIndex == null) {
      sCachedUserKeywordsRaw = raw;
      Set<String> exceptions = SelfControlManager.getBuiltinPackExceptionsSet(this);
      CompiledKeywordIndex idx = new CompiledKeywordIndex();
      for (String kw : SelfControlManager.getBlockedKeywords(this)) {
        if (!exceptions.contains(kw)) {
          idx.addRule(kw);
        }
      }
      sCachedUserKeywordsIndex = idx;
    }
    return sCachedUserKeywordsIndex;
  }

  private CompiledKeywordIndex getUrlBlocklistIndex() {
    String rawUrls = SelfControlManager.getBrowserUrlBlocklistRaw(this);
    boolean asKeywords = SelfControlManager.isUrlBlocklistAsKeywordsEnabled(this);
    String excRaw = SelfControlManager.getBuiltinPackExceptionsRaw(this);
    String sig = rawUrls + "||" + asKeywords + "||" + excRaw;
    if (!TextUtils.equals(sig, sCachedUrlBlocklistSig) || sCachedUrlBlocklistIndex == null) {
      sCachedUrlBlocklistSig = sig;
      CompiledKeywordIndex idx = new CompiledKeywordIndex();
      List<String> urls = SelfControlManager.getBrowserUrlBlocklist(this);
      if (!urls.isEmpty()) {
        Set<String> exceptions = SelfControlManager.getBuiltinPackExceptionsSet(this);
        Set<String> roots = new HashSet<>();
        Set<String> subs = new HashSet<>();
        for (String u : urls) {
          String clean =
              u.trim()
                  .toLowerCase(Locale.ROOT)
                  .replace("https://", "")
                  .replace("http://", "")
                  .replace("*.", "");
          int slash = clean.indexOf('/');
          if (slash > 0) {
            clean = clean.substring(0, slash);
          }
          if (clean.endsWith("*")) {
            clean = clean.substring(0, clean.length() - 1);
          }
          if (clean.isEmpty() || exceptions.contains(clean)) {
            continue;
          }
          if (clean.contains(".")) {
            roots.add(clean);
            subs.add(clean);
            if (asKeywords) {
              String hostNoWww = clean.startsWith("www.") ? clean.substring(4) : clean;
              int dot = hostNoWww.indexOf('.');
              if (dot >= 3) {
                String stem = hostNoWww.substring(0, dot);
                if (!exceptions.contains(stem)) {
                  idx.addRule(stem);
                }
              }
            }
          } else {
            idx.addRule(clean);
          }
        }
        idx.addDomainPack(roots, subs, null);
        // Also detect Chromium's ERR_BLOCKED_BY_ADMINISTRATOR page so browser URL blocks are logged
        idx.addRule("err_blocked_by_administrator");
      }
      sCachedUrlBlocklistIndex = idx;
    }
    return sCachedUrlBlocklistIndex;
  }

  private CompiledKeywordIndex getSettingsSectionsIndex() {
    String raw = SelfControlManager.getBlockedSettingsSectionsRaw(this);
    if (!TextUtils.equals(raw, sCachedSettingsSectionsRaw) || sCachedSettingsSectionsIndex == null) {
      sCachedSettingsSectionsRaw = raw;
      sCachedSettingsSectionsIndex = CompiledKeywordIndex.compile(raw);
    }
    return sCachedSettingsSectionsIndex;
  }

  private CompiledKeywordIndex getTelegramWhitelistIndex() {
    String raw = SelfControlManager.getTelegramWhitelistRaw(this);
    if (!TextUtils.equals(raw, sCachedTelegramWhitelistRaw)
        || sCachedTelegramWhitelistIndex == null) {
      sCachedTelegramWhitelistRaw = raw;
      sCachedTelegramWhitelistIndex = CompiledKeywordIndex.compile(raw);
    }
    return sCachedTelegramWhitelistIndex;
  }

  private Map<String, Set<String>> getCompanionLabelsCached(Set<String> companions) {
    if (companions == null || companions.isEmpty()) {
      return java.util.Collections.emptyMap();
    }
    String sig = TextUtils.join(",", companions) + "|" + Locale.getDefault().toLanguageTag();
    if (!TextUtils.equals(sig, sCachedCompanionAppsSig) || sCachedCompanionLabelsMap == null) {
      Map<String, Set<String>> map = new HashMap<>();
      for (String pkg : companions) {
        Set<String> labels = SelfControlManager.getCompanionLabels(this, pkg);
        String appLabel = SelfControlManager.getAppLabel(this, pkg).toLowerCase(Locale.ROOT);
        if (appLabel.length() >= 3) {
          labels.add(appLabel);
        }
        labels.add(pkg.toLowerCase(Locale.ROOT));
        if (getPackageName().equals(pkg)) {
          labels.add("coredpc");
          labels.add("core dpc");
          labels.add("testdpc");
          labels.add("test dpc");
          labels.add("coredpc service");
        }
        if ("com.microsoft.appmanager".equals(pkg)) {
          labels.add("link to windows");
          labels.add("com.samsung.android.mdx");
        }
        map.put(pkg, labels);
      }
      sCachedCompanionLabelsMap = map;
      sCachedCompanionAppsSig = sig;
    }
    return sCachedCompanionLabelsMap;
  }

  @Override
  protected void onServiceConnected() {
    super.onServiceConnected();
    sIsServiceConnected = true;
    Log.i(TAG, "SelfControlAccessibilityService connected!");
    try {
      SelfControlManager.checkAndNotifyZeroDelay(this);
      // Auto-enable enforcing accessibility if not explicitly relaxing with a cooldown
      if (!SelfControlManager.isLockAccessibilityInSettingsEnabled(this)
          && !SelfControlManager.hasPendingChange(
              this, SelfControlManager.ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS)) {
        SelfControlManager.setLockAccessibilityInSettingsDirect(this, true);
        Log.i(TAG, "Auto-enabled Lock Accessibility in Settings upon service connection");
      }
    } catch (Throwable t) {
      Log.w(TAG, "Error in onServiceConnected", t);
    }
  }

  @Override
  public boolean onUnbind(Intent intent) {
    sIsServiceConnected = false;
    Log.w(TAG, "SelfControlAccessibilityService unbound!");
    return super.onUnbind(intent);
  }

  @Override
  public void onDestroy() {
    sIsServiceConnected = false;
    super.onDestroy();
  }

  @Override
  public void onAccessibilityEvent(AccessibilityEvent event) {
    if (event == null) {
      return;
    }
    try {
      handleAccessibilityEventInternal(event);
    } catch (Throwable t) {
      Log.w(TAG, "Recovered from unexpected exception in onAccessibilityEvent", t);
    }
  }

  private long mLastMultiWindowScanMillis = 0L;

  private void handleAccessibilityEventInternal(AccessibilityEvent event) {
    String eventPkg = event.getPackageName() != null ? event.getPackageName().toString() : "";
    int eventType = event.getEventType();

    // Instant typing guard: clear blocked words/domains from search & URL fields before submit.
    if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
      try {
        handleBlockedTyping(event, eventPkg);
      } catch (Throwable t) {
        Log.w(TAG, "Typing guard failed", t);
      }
      return;
    }

    // Pre-emptive click guard for non-Settings apps (search results, links, suggestions).
    if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && !isSettingsPackage(eventPkg)) {
      try {
        if (handleBlockedClick(event, eventPkg)) {
          return;
        }
      } catch (Throwable t) {
        Log.w(TAG, "Click guard failed", t);
      }
    }

    // Pre-emptive click ejection: the moment the user taps a protected app's row in Settings
    // (Accessibility list, Apps list...), eject BEFORE the detail page is even created.
    if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && isSettingsPackage(eventPkg)) {
      try {
        if (handlePreemptiveProtectedClick(event, eventPkg)) {
          return;
        }
      } catch (Throwable t) {
        Log.w(TAG, "Preemptive click check failed", t);
      }
    }

    // Fast path: obtain activeRoot once and reuse across bypass shield + window inspection (eliminating double IPC)
    AccessibilityNodeInfo activeRoot = getRootInActiveWindow();
    AccessibilityNodeInfo eventSource = event.getSource();
    if (activeRoot == null) {
      activeRoot = eventSource;
      eventSource = null;
    }

    try {
      // 0. Instant Activity Bypass Shield (In-App Browsers, OEM Task Killers, Assistant bypasses)
      if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
        CharSequence clsSeq = event.getClassName();
        if (clsSeq != null) {
          String eventCls = clsSeq.toString();
          mCurrentActivity = eventCls;
          mCurrentPackage = eventPkg;
          if (checkActivityBypassShield(eventPkg, eventCls, activeRoot)) {
            return;
          }
        }
      }

      boolean isSettingsEvent = isSettingsPackage(eventPkg);

      // Debounce high-frequency content changes and scroll events ONLY for non-Settings apps.
      // Settings lock and window transitions always trigger with 0ms lag.
      if (!isSettingsEvent) {
        long now = System.currentTimeMillis();
        if (eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
          if (now - mLastScrollScanMillis < SCROLL_SCAN_DEBOUNCE_MS) {
            return;
          }
          mLastScrollScanMillis = now;
        } else if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
          if (now - mLastContentChangeScanMillis < CONTENT_CHANGE_DEBOUNCE_MS) {
            return;
          }
          mLastContentChangeScanMillis = now;
        }
      }

      if (activeRoot != null) {
        String activePkg =
            activeRoot.getPackageName() != null
                ? activeRoot.getPackageName().toString()
                : eventPkg;
        if (inspectWindowRoot(activeRoot, activePkg)) {
          return;
        }
      }
      if (eventSource != null) {
        String srcPkg =
            eventSource.getPackageName() != null
                ? eventSource.getPackageName().toString()
                : eventPkg;
        if (inspectWindowRoot(eventSource, srcPkg)) {
          return;
        }
      }
    } finally {
      if (activeRoot != null) {
        try {
          activeRoot.recycle();
        } catch (Exception ignored) {
        }
      }
      if (eventSource != null) {
        try {
          eventSource.recycle();
        } catch (Exception ignored) {
        }
      }
    }

    // Secondary path: Multi-Window / Split-Screen / Samsung Pop-up View Defense
    // Throttle getWindows() IPC on content-change storms so the main looper stays at < 0.5ms latency.
    long now = System.currentTimeMillis();
    if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        || eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        || (now - mLastMultiWindowScanMillis >= 300L)) {
      mLastMultiWindowScanMillis = now;
      try {
        List<AccessibilityWindowInfo> windows = getWindows();
        if (windows != null && windows.size() > 1) {
          for (int i = 0; i < windows.size(); i++) {
            AccessibilityWindowInfo win = windows.get(i);
            if (win == null || win.isActive()) {
              continue;
            }
            AccessibilityNodeInfo winRoot = win.getRoot();
            if (winRoot != null) {
              try {
                String winPkg =
                    winRoot.getPackageName() != null
                        ? winRoot.getPackageName().toString()
                        : eventPkg;
                if (inspectWindowRoot(winRoot, winPkg)) {
                  return;
                }
              } finally {
                try {
                  winRoot.recycle();
                } catch (Exception ignored) {
                }
              }
            }
          }
        }
      } catch (Exception e) {
        Log.w(TAG, "Error inspecting accessibility window hierarchy", e);
      }
    }
  }

  private boolean isSettingsPackage(String pkg) {
    if (TextUtils.isEmpty(pkg)) {
      return false;
    }
    return "com.android.settings".equals(pkg)
        || pkg.contains(".settings")
        || pkg.endsWith(".settings")
        || pkg.contains("permissioncontroller")
        || "com.google.android.permissioncontroller".equals(pkg)
        || "com.android.permissioncontroller".equals(pkg)
        || "com.samsung.android.permissioncontroller".equals(pkg)
        || "com.android.packageinstaller".equals(pkg)
        || "com.google.android.packageinstaller".equals(pkg)
        || "com.samsung.accessibility".equals(pkg)
        || "com.android.settings.intelligence".equals(pkg)
        || (pkg.contains("accessibility") && !getPackageName().equals(pkg))
        || "com.miui.securitycenter".equals(pkg)
        || "com.miui.securityadd".equals(pkg)
        || "com.miui.permcenter".equals(pkg)
        || "com.miui.cleanmaster".equals(pkg)
        || "com.samsung.android.sm".equals(pkg)
        || "com.samsung.android.lool".equals(pkg)
        || "com.samsung.android.sm_cn".equals(pkg)
        || "com.coloros.safecenter".equals(pkg)
        || "com.coloros.securitypermission".equals(pkg)
        || "com.oplus.battery".equals(pkg)
        || "com.oplus.safecenter".equals(pkg)
        || "com.nearme.safecenter".equals(pkg)
        || "com.huawei.systemmanager".equals(pkg)
        || "com.iqoo.secure".equals(pkg)
        || "com.vivo.permissionmanager".equals(pkg)
        || "com.transsion.phonemaster".equals(pkg)
        || "com.asus.mobilemanager".equals(pkg);
  }

  /**
   * Inspects a single window's root node and returns {@code true} if a block action was triggered.
   */
  private boolean inspectWindowRoot(AccessibilityNodeInfo root, String pkg) {
    if (root == null || TextUtils.isEmpty(pkg)) {
      return false;
    }

    // Never interfere with TestDPC itself, SystemUI/lockscreen, or input method keyboards
    if (getPackageName().equals(pkg)
        || "com.android.systemui".equals(pkg)
        || pkg.contains("inputmethod")
        || pkg.contains("keyboard")
        || pkg.contains("launcher")) {
      return false;
    }

    // 1. Check Android Settings Section Guard & Anti-Tamper Hardening (0ms cooldown, multi-window hardened)
    if (isSettingsPackage(pkg) || "android".equals(pkg)) {
      boolean lockA11ySelf = SelfControlManager.isLockAccessibilityInSettingsEnabled(this);
      boolean lockSpecialAccess = SelfControlManager.isLockSpecialAccessSettingsEnabled(this);
      Set<String> companions = SelfControlManager.getExpandedProtectedCompanionPackages(this);

      // CoreDPC self-protection against App Info & Permissions tampering in Settings is always active
      if (true) {
        SettingsScreenInfo settingsInfo = collectSettingsScreenInfo(root, pkg);
        if (settingsInfo.isSearchScreen) {
          // Allow searching and browsing search results within Android Settings freely
          return false;
        }
        String visibleScreen = settingsInfo.visibleScreen;

        boolean isDetailsActivity =
            mCurrentActivity != null
                && (mCurrentActivity.contains("AccessibilityDetails")
                    || mCurrentActivity.contains("SecAccessibilityDetails")
                    || mCurrentActivity.contains("SecUseServiceToggle")
                    || mCurrentActivity.contains("InstalledServiceToggle")
                    || mCurrentActivity.contains("A11yService")
                    || mCurrentActivity.contains("ToggleAccessibility")
                    || mCurrentActivity.contains("InstalledServiceDetails"));

        // Detail markers: shortcut, disclaimers, On/Off toggle, confirmation words.
        // These NEVER appear on the main Installed Apps list, guaranteeing 0ms ejection on the detail screen!
        boolean isA11yToggleDetailScreen =
            settingsInfo.hasSwitch
                || isDetailsActivity
                || (!settingsInfo.hasInstalledA11yHeaderTitle
                    && !TextUtils.isEmpty(settingsInfo.toolbarTitle)
                    && !settingsInfo.toolbarTitle.equals("settings")
                    && !settingsInfo.toolbarTitle.equals("accessibility"))
                || visibleScreen.contains("shortcut")
                || visibleScreen.contains("full control")
                || visibleScreen.contains("view and control")
                || visibleScreen.contains("perform actions")
                || visibleScreen.contains("turn off")
                || visibleScreen.contains("stop")
                || visibleScreen.contains("use service")
                || visibleScreen.contains("use coredpc")
                || visibleScreen.contains("allow coredpc")
                || (visibleScreen.contains("allow") && visibleScreen.contains("control"));

        if (lockA11ySelf) {
          // A. Accessibility Guard Self-Lock (Samsung One UI, Xiaomi HyperOS, Pixel & AOSP hardened)
          boolean isCoreDpcMentioned =
              visibleScreen.contains("coredpc")
                  || visibleScreen.contains("core dpc")
                  || visibleScreen.contains("blockerdpc")
                  || visibleScreen.contains("blocker dpc")
                  || visibleScreen.contains("aegis guard")
                  || visibleScreen.contains("aegis policy")
                  || visibleScreen.contains("testdpc")
                  || visibleScreen.contains("test dpc");

          boolean isCoreDpcDetail =
              (!settingsInfo.hasInstalledA11yHeaderTitle
                  && (settingsInfo.toolbarTitle.contains("coredpc")
                      || settingsInfo.toolbarTitle.contains("core dpc")
                      || settingsInfo.toolbarTitle.contains("blockerdpc")
                      || settingsInfo.toolbarTitle.contains("aegis")
                      || settingsInfo.toolbarTitle.contains("testdpc")))
                  || (isCoreDpcMentioned && isA11yToggleDetailScreen && !settingsInfo.hasInstalledA11yHeaderTitle);

          String selfHit =
              findCompiledMatchInTree(root, getAccessibilitySelfLockIndex(), false, 0);
          if (selfHit != null || isCoreDpcDetail) {
            Log.i(
                TAG,
                "Instant 0ms ejection triggered for CoreDPC accessibility detail screen (hasSwitch="
                    + settingsInfo.hasSwitch
                    + ", isDetails="
                    + isDetailsActivity
                    + ", toolbarTitle="
                    + settingsInfo.toolbarTitle
                    + ", hit="
                    + selfHit
                    + ")");
            triggerHardenedSettingsLockout(
                root,
                "Accessibility Guard locked in Settings",
                selfHit != null ? selfHit : "coredpc_a11y_detail_lock");
            return true;
          }

          // B1. TestDPC Usage Access Protection (prevent revoking Usage Access)
          if (SelfControlManager.hasUsageStatsPermission(this)) {
            boolean isUsageScreen =
                visibleScreen.contains("usage access")
                    || visibleScreen.contains("usage data")
                    || visibleScreen.contains("permit usage")
                    || visibleScreen.contains("allow usage")
                    || visibleScreen.contains("track what other apps")
                    || visibleScreen.contains("allows an app to track");
            boolean isTestDpc =
                visibleScreen.contains("coredpc")
                    || visibleScreen.contains("core dpc")
                    || visibleScreen.contains("blockerdpc")
                    || visibleScreen.contains("blocker dpc")
                    || visibleScreen.contains("aegis guard")
                    || visibleScreen.contains("aegis policy")
                    || visibleScreen.contains("testdpc")
                    || visibleScreen.contains("testdpc policy");
            boolean isUsageDetail =
                settingsInfo.hasSwitch
                    || visibleScreen.contains("permit")
                    || visibleScreen.contains("allow")
                    || visibleScreen.contains("tracking");
            if (isUsageScreen && isTestDpc && isUsageDetail) {
              triggerHardenedSettingsLockout(
                  root, "Usage Access locked to prevent tamper", "testdpc_usage_access");
              return true;
            }
          }
        }

        // B1.4. Optional Special App Access & Installed Apps Accessibility Submenu Lock
        // (Blocks flat toggle lists on Samsung, Xiaomi, Pixel + the "Installed apps" Accessibility submenu)
        if (lockSpecialAccess) {
          boolean isSpecialAccessHub =
              (visibleScreen.contains("special app access") || visibleScreen.contains("special access"))
                  && (visibleScreen.contains("display over other apps")
                      || visibleScreen.contains("appear on top")
                      || visibleScreen.contains("usage access")
                      || visibleScreen.contains("usage data access")
                      || visibleScreen.contains("modify system settings")
                      || visibleScreen.contains("change system settings")
                      || visibleScreen.contains("all files access")
                      || visibleScreen.contains("notification access")
                      || visibleScreen.contains("device & app notifications"));
          boolean isSpecialAccessToggleScreen =
              (visibleScreen.contains("usage access")
                      || visibleScreen.contains("usage data access")
                      || visibleScreen.contains("display over other apps")
                      || visibleScreen.contains("appear on top")
                      || visibleScreen.contains("modify system settings")
                      || visibleScreen.contains("change system settings")
                      || visibleScreen.contains("notification access")
                      || visibleScreen.contains("device & app notifications")
                      || visibleScreen.contains("alarms & reminders")
                      || visibleScreen.contains("all files access")
                      || visibleScreen.contains("device admin apps")
                      || visibleScreen.contains("device administrators"))
                  && (settingsInfo.hasSwitch
                      || visibleScreen.contains("allow")
                      || visibleScreen.contains("permit")
                      || visibleScreen.contains("not allowed")
                      || visibleScreen.contains("deactivate"));
          // Also lock the "Installed apps" / "Downloaded apps" / "Installed services" Accessibility
          // submenu on Samsung, Xiaomi, and AOSP while leaving the main Accessibility menu accessible!
          boolean isMainAccessibilityMenu =
              visibleScreen.contains("vision enhancements")
                  || visibleScreen.contains("visibility enhancements")
                  || visibleScreen.contains("hearing enhancements")
                  || visibleScreen.contains("interaction and dexterity")
                  || visibleScreen.contains("display size and text")
                  || visibleScreen.contains("color and motion")
                  || visibleScreen.contains("advanced settings")
                  || visibleScreen.contains("recommended for you")
                  || visibleScreen.contains("about accessibility");

          boolean hasInstalledA11yHeader =
              visibleScreen.contains("installed apps")
                  || visibleScreen.contains("downloaded apps")
                  || visibleScreen.contains("installed services")
                  || visibleScreen.contains("downloaded services");

          boolean isInstalledA11ySubmenu =
              settingsInfo.hasInstalledA11yHeaderTitle
                  || (!isMainAccessibilityMenu
                      && hasInstalledA11yHeader
                      && (visibleScreen.contains("accessibility")
                          || visibleScreen.contains("service")
                          || visibleScreen.contains("installed")
                          || visibleScreen.contains("downloaded")
                          || visibleScreen.contains("coredpc")
                          || visibleScreen.contains("core dpc")
                          || visibleScreen.contains("testdpc")
                          || (mCurrentActivity != null
                              && mCurrentActivity.toLowerCase(Locale.ROOT).contains("accessibility"))));
          if (isSpecialAccessHub || isSpecialAccessToggleScreen || isInstalledA11ySubmenu) {
            triggerHardenedSettingsLockout(
                root,
                isInstalledA11ySubmenu
                    ? "Installed Apps Accessibility submenu locked by policy"
                    : "Special App Access locked by policy",
                isInstalledA11ySubmenu ? "installed_a11y_submenu_lock" : "special_access_lock");
            return true;
          }
        }

        // B1.5. Default Apps & Links Anti-Tamper Guard
        if (SelfControlManager.isLockDefaultBrowserEnabled(this)
            && SelfControlManager.isLockDefaultAppsSettingsEnabled(this)) {
          boolean isDefaultAppsScreen =
              (visibleScreen.contains("default apps")
                  || visibleScreen.contains("default app")
                  || visibleScreen.contains("default applications"))
              && (visibleScreen.contains("browser app")
                  || visibleScreen.contains("home app")
                  || visibleScreen.contains("opening links")
                  || visibleScreen.contains("choose default apps")
                  || visibleScreen.contains("digital assistant app"));
          if (isDefaultAppsScreen) {
            triggerHardenedSettingsLockout(
                root, "Default Apps settings locked to prevent tamper", "default_apps_lock");
            return true;
          }
        }

        // B1.6. Private DNS Anti-Tamper Guard (Hardens OEM Settings such as Xiaomi/MIUI that ignore DISALLOW_CONFIG_PRIVATE_DNS)
        String lockedDns = SelfControlManager.getLockedPrivateDnsHost(this);
        if (!TextUtils.isEmpty(lockedDns)) {
          boolean isPrivateDnsScreen =
              visibleScreen.contains("private dns")
                  || visibleScreen.contains("private_dns")
                  || (visibleScreen.contains("dns")
                      && (visibleScreen.contains("hostname")
                          || visibleScreen.contains("provider")
                          || visibleScreen.contains("opportunistic")));
          if (isPrivateDnsScreen) {
            triggerHardenedSettingsLockout(
                root, "Private DNS settings locked to prevent tamper", "private_dns_lock");
            return true;
          }
        }

        // B1.7. Network Reset Anti-Tamper Guard (Hardens OEM Settings such as Xiaomi/HyperOS when DISALLOW_NETWORK_RESET is active)
        android.os.UserManager um = getSystemService(android.os.UserManager.class);
        if (um != null && um.hasUserRestriction(android.os.UserManager.DISALLOW_NETWORK_RESET)) {
          boolean isNetworkResetScreen =
              visibleScreen.contains("reset wi-fi, mobile")
                  || visibleScreen.contains("reset network settings")
                  || (visibleScreen.contains("reset all network settings")
                      && visibleScreen.contains("bluetooth"));
          if (isNetworkResetScreen) {
            triggerHardenedSettingsLockout(
                root, "Network Settings Reset locked by policy", "network_reset_lock");
            return true;
          }
        }

        // Storage Sub-Screen Guard (Catches App Info -> Storage subscreen where the companion app label is omitted)
        if (!TextUtils.isEmpty(mLastInspectedProtectedCompanionPkg)
            && (System.currentTimeMillis() - mLastInspectedProtectedCompanionMs < 5000L)) {
          boolean isStorageScreen =
              (visibleScreen.contains("clear data") || visibleScreen.contains("clear storage"))
                  && visibleScreen.contains("clear cache");
          if (isStorageScreen) {
            triggerHardenedSettingsLockout(
                root, "Protected App Storage locked", mLastInspectedProtectedCompanionPkg);
            return true;
          }
        }

        // B2. Protected Apps (Guardian Mode: universal per-app App Info, Permissions, and Accessibility lock)
        // CoreDPC itself is always self-protected against App Info (Force stop, Clear data/cache) and Permissions revocation!
        Set<String> allProtectedTargets = new java.util.LinkedHashSet<>(companions);
        allProtectedTargets.add(getPackageName());

        Map<String, Set<String>> cachedLabelsMap = getCompanionLabelsCached(allProtectedTargets);
        boolean isPermissionControllerPkg = pkg.contains("permissioncontroller");

        for (String compPkg : allProtectedTargets) {
          Set<String> companionLabels = cachedLabelsMap.get(compPkg);
          boolean matchesCompanion = false;
          String matchedLabel = compPkg;
          if (companionLabels != null) {
            for (String cLabel : companionLabels) {
              if (cLabel.length() >= 3
                  && (visibleScreen.contains(cLabel)
                      || settingsInfo.toolbarTitle.contains(cLabel))) {
                matchesCompanion = true;
                matchedLabel = cLabel;
                break;
              }
            }
          }
          if (!matchesCompanion) {
            continue;
          }

          boolean isSelf = getPackageName().equals(compPkg);
          boolean lockAppInfo =
              isSelf
                  || SelfControlManager.hasGuardianAppOption(
                      this, compPkg, SelfControlManager.GUARDIAN_OPT_APP_INFO);
          boolean lockPerms =
              isSelf
                  || SelfControlManager.hasGuardianAppOption(
                      this, compPkg, SelfControlManager.GUARDIAN_OPT_PERMISSIONS);
          boolean lockA11y =
              !isSelf
                  && SelfControlManager.hasGuardianAppOption(
                      this, compPkg, SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG);

            // 1. App Info & Storage Screen (Force stop, Disable, Clear storage, Clear data, Clear cache)
            boolean isInstalledAppDetails =
                mCurrentActivity != null
                    && (mCurrentActivity.contains("InstalledAppDetails")
                        || mCurrentActivity.contains("AppInfoDashboard")
                        || mCurrentActivity.contains("InstalledAppDetailsTop"));

            boolean isAppInfoOrStorage =
                isInstalledAppDetails
                    || visibleScreen.contains("force stop")
                    || visibleScreen.contains("clear storage")
                    || visibleScreen.contains("clear data")
                    || visibleScreen.contains("clear cache")
                    || visibleScreen.contains("uninstall updates")
                    || visibleScreen.contains("storage usage")
                    || ((visibleScreen.contains("app info") || visibleScreen.contains("app details"))
                        && (visibleScreen.contains("uninstall")
                            || visibleScreen.contains("disable")
                            || visibleScreen.contains("turn off")
                            || visibleScreen.contains("permissions")
                            || visibleScreen.contains("storage")
                            || visibleScreen.contains("battery")));
            if (lockAppInfo && isAppInfoOrStorage) {
              mLastInspectedProtectedCompanionPkg = compPkg;
              mLastInspectedProtectedCompanionMs = System.currentTimeMillis();
              triggerHardenedSettingsLockout(
                  root, "Protected App settings locked: " + matchedLabel, compPkg);
              return true;
            }

            // 2. Permissions, Usage Access, Overlay, Battery & Special Access Screens
            boolean isPermissionScreen =
                isPermissionControllerPkg
                    || visibleScreen.contains("app permissions")
                    || (visibleScreen.contains("permissions")
                        && (visibleScreen.contains("allowed")
                            || visibleScreen.contains("not allowed")
                            || visibleScreen.contains("don't allow")
                            || visibleScreen.contains("remove permissions")));
            boolean isUsageScreen =
                visibleScreen.contains("usage access")
                    || visibleScreen.contains("usage data")
                    || visibleScreen.contains("permit usage")
                    || visibleScreen.contains("allow usage")
                    || visibleScreen.contains("track what other apps")
                    || visibleScreen.contains("allows an app to track");
            boolean isOverlayScreen =
                visibleScreen.contains("display over other apps")
                    || visibleScreen.contains("appear on top")
                    || visibleScreen.contains("draw over other apps");
            boolean isBatteryScreen =
                (visibleScreen.contains("battery") || visibleScreen.contains("power"))
                    && (visibleScreen.contains("unrestricted")
                        || visibleScreen.contains("optimized")
                        || visibleScreen.contains("restricted")
                        || visibleScreen.contains("optimize battery")
                        || visibleScreen.contains("allow background")
                        || visibleScreen.contains("background usage")
                        || visibleScreen.contains("put app to sleep")
                        || visibleScreen.contains("auto-launch"));
            boolean isOtherSpecialAccess =
                visibleScreen.contains("modify system settings")
                    || visibleScreen.contains("change system settings")
                    || visibleScreen.contains("alarms & reminders")
                    || visibleScreen.contains("all files access")
                    || visibleScreen.contains("notification access")
                    || visibleScreen.contains("device & app notifications");

            if (lockPerms
                && (isPermissionScreen
                    || isUsageScreen
                    || isOverlayScreen
                    || isBatteryScreen
                    || isOtherSpecialAccess)) {
              triggerHardenedSettingsLockout(
                  root, "Protected App permissions locked: " + matchedLabel, compPkg);
              return true;
            }

            // 3. Accessibility Detail Screen (hardened across Samsung, Xiaomi & AOSP)
            boolean isCompanionA11yDetail =
                !settingsInfo.hasInstalledA11yHeaderTitle
                    && ((!TextUtils.isEmpty(settingsInfo.toolbarTitle)
                            && (settingsInfo.toolbarTitle.contains(matchedLabel)
                                || settingsInfo.toolbarTitle.contains(compPkg)))
                        || isA11yToggleDetailScreen);

            if (lockA11y && isCompanionA11yDetail) {
              Log.i(
                  TAG,
                  "Instant 0ms ejection triggered for protected companion accessibility detail screen: "
                      + matchedLabel
                      + " (pkg="
                      + compPkg
                      + ", toolbarTitle="
                      + settingsInfo.toolbarTitle
                      + ", hasSwitch="
                      + settingsInfo.hasSwitch
                      + ", isDetails="
                      + isDetailsActivity
                      + ")");
              triggerHardenedSettingsLockout(
                  root, "Protected App Accessibility locked: " + matchedLabel, compPkg);
              return true;
            }
          }
        }
      if (isSettingsPackage(pkg)) {
        CompiledKeywordIndex secIdx = getSettingsSectionsIndex();
        if (!secIdx.isEmpty) {
          String matchedSection = findCompiledMatchInTree(root, secIdx, false, 0);
          if (matchedSection != null) {
            triggerHardenedSettingsLockout(root, "Settings section locked", matchedSection);
            return true;
          }
        }
        return false;
      }
    }

    // 2. Check In-App YouTube Shorts & Instagram Reels Blocker (Optional, OFF by default)
    if (SelfControlManager.isShortsAndReelsBlocked(this)) {
      if ("com.google.android.youtube".equals(pkg) && hasAnyViewId(root, YOUTUBE_SHORTS_VIEW_IDS)) {
        triggerSmartExit(pkg, "YouTube Shorts restricted", "shorts");
        return true;
      }
      if ("com.instagram.android".equals(pkg) && hasAnyViewId(root, INSTAGRAM_REELS_VIEW_IDS)) {
        triggerSmartExit(pkg, "Instagram Reels restricted", "reels");
        return true;
      }
    }

    // 3. Check Telegram Adult & NSFW Shield (Optional, OFF by default)
    boolean isTelegram = isTelegramPackage(pkg);
    boolean isWhitelistedTelegramChannel = false;
    if (isTelegram) {
      CompiledKeywordIndex whitelistIdx = getTelegramWhitelistIndex();
      isWhitelistedTelegramChannel =
          !whitelistIdx.isEmpty && findCompiledMatchInTree(root, whitelistIdx, false, 0) != null;
    }

    if (isTelegram
        && !isWhitelistedTelegramChannel
        && SelfControlManager.isTelegramAdultShieldEnabled(this)) {
      if (SelfControlManager.isTelegramGlobalSearchBlocked(this)) {
        String gsHit = findCompiledMatchInTree(root, getTelegramGlobalSearchIndex(), true, 0);
        if (gsHit != null) {
          triggerSmartExit(pkg, "Telegram Public/Global Channel Search blocked", gsHit);
          return true;
        }
      }
      String nsfwHit = findCompiledMatchInTree(root, getBuiltinNsfwIndex(), true, 0);
      if (nsfwHit != null) {
        triggerSmartExit(pkg, "Telegram Adult & NSFW Shield triggered", nsfwHit);
        return true;
      }
    }

    // Targeted Surface Scanning:
    // Check if generic runtime WebView blocking is enabled for non-browser apps
    if (SelfControlManager.isBlockInAppBrowsersEnabled(this) && !isExcludedFromWebViewBlock(pkg)) {
      Set<String> targetedPkgs = SelfControlManager.getBlockedInAppWebViewPackages(this);
      // If targeted list is empty, it acts as a global shield; otherwise it restricts only targeted apps.
      boolean isTargeted = targetedPkgs.isEmpty() || targetedPkgs.contains(pkg);
      if (isTargeted
          && !DEFAULT_PRODUCTIVITY_SAFE_APPS.contains(pkg)
          && !SelfControlManager.getKeywordExemptPackages(this).contains(pkg)
          && !isGeminiUi(root, pkg)) {
        AccessibilityNodeInfo webNode = findEmbeddedWebViewNode(root, 0);
        if (webNode != null) {
          if (webNode != root) {
            webNode.recycle();
          }
          triggerSmartExit(pkg, "In-app browser restricted", "in_app_webview");
          return true;
        }
      }
    }

    // Trusted productivity, note-taking, AI assistants, and communication apps are exempt by default
    // UNLESS they inflate an embedded in-app browser (WebView / GeckoView).
    boolean isTrustedApp =
        DEFAULT_PRODUCTIVITY_SAFE_APPS.contains(pkg)
            || isGeminiUi(root, pkg)
            || SelfControlManager.getKeywordExemptPackages(this).contains(pkg);
    AccessibilityNodeInfo scanRoot = root;
    if (isTrustedApp) {
      AccessibilityNodeInfo webNode = findEmbeddedWebViewNode(root, 0);
      if (webNode == null) {
        // Native chat, note, or document text: do not scan
        return false;
      }
      scanRoot = webNode;
    }

    try {
      // 4. Check Built-in Adult, Proxy & Keyword Pack Device-Wide
      if (SelfControlManager.isBuiltinAdultPackEnabled(this)
          && !(isTelegram && isWhitelistedTelegramChannel)) {
        String builtinHit = findCompiledMatchInTree(scanRoot, getBuiltinNsfwIndex(), true, 0);
        if (builtinHit != null) {
          triggerSmartExit(pkg, "Built-in Keyword/Domain Shield triggered", builtinHit, true);
          return true;
        }
      }

      // 5. Check User-Configured On-Screen Keyword & Actor Name Blocker (O(1) HashSet/HashMap)
      CompiledKeywordIndex kwIdx = getUserKeywordsIndex();
      if (!kwIdx.isEmpty) {
        String matchedKeyword = findCompiledMatchInTree(scanRoot, kwIdx, true, 0);
        if (matchedKeyword != null) {
          triggerSmartExit(pkg, "Blocked keyword detected on screen", matchedKeyword);
          return true;
        }
      }

      // 5b. Check Custom Website URL Blocklist (logs browser blocks & optional on-screen keywords)
      CompiledKeywordIndex urlIdx = getUrlBlocklistIndex();
      if (!urlIdx.isEmpty) {
        String matchedUrl = findCompiledMatchInTree(scanRoot, urlIdx, true, 0);
        if (matchedUrl != null) {
          triggerSmartExit(pkg, "Website URL Blocklist triggered", matchedUrl, true);
          return true;
        }
      }

      // 6. Check Search Engine Domain Restrictions
      if (SearchEngineCatalog.getSearchEngineMode(this) != SearchEngineCatalog.MODE_UNRESTRICTED) {
        String seHit = findBlockedSearchEngineInTree(scanRoot, 0);
        if (seHit != null) {
          triggerSmartExit(pkg, "Search Engine restriction triggered", seHit);
          return true;
        }
      }

      // 7. Passive Audit Logging for Browser Policy & DNS Web Filter Blocks
      if (isBrowserPackage(pkg)) {
        checkAndLogBrowserOrDnsErrorPage(pkg, scanRoot);
      }
    } finally {
      if (scanRoot != root && scanRoot != null) {
        scanRoot.recycle();
      }
    }
    return false;
  }

  /**
   * Checks incoming window activities against known bypass vectors from the curated bypass catalog
   * (159 in-app browser activities, 16 OEM task killers, 15 assistant search portals, and YouTube settings).
   */
  private boolean checkActivityBypassShield(String pkg, String cls, AccessibilityNodeInfo root) {
    if (TextUtils.isEmpty(pkg) || TextUtils.isEmpty(cls)) {
      return false;
    }
    // Never block TestDPC itself, SystemUI, or keyboards
    if (getPackageName().equals(pkg)
        || "com.android.systemui".equals(pkg)
        || pkg.contains("inputmethod")
        || pkg.contains("keyboard")
        || pkg.contains("launcher")) {
      return false;
    }

    String fullComponent = pkg + "/" + cls;

    // 1. OEM Task Killer / Battery Saver Screen Protection (guards Accessibility Guard from being killed)
    if (SelfControlManager.isLockAccessibilityInSettingsEnabled(this)) {
      Set<String> oemKillers = SelfControlManager.getOemKillerActivities(this);
      if (oemKillers.contains(fullComponent) || oemKillers.contains(cls)) {
        triggerHardenedSettingsLockout(root, "OEM Task Killer locked to protect Accessibility Guard", cls);
        return true;
      }
    }

    // 2. In-App Browser & Embedded WebView Interception
    if (SelfControlManager.isSmartWebViewEnforcementEnabled(this)) {
      if (!SelfControlManager.getKeywordExemptPackages(this).contains(pkg)
          && !DEFAULT_PRODUCTIVITY_SAFE_APPS.contains(pkg)
          && !isGeminiUi(root, pkg)) {
        // 2. In-App Browser & Embedded WebView Interception
        Set<String> inAppActivities = SelfControlManager.getInAppBrowserActivities(this);
        if (inAppActivities.contains(fullComponent) || (!cls.equals(pkg) && inAppActivities.contains(cls))) {
          triggerSmartExit(pkg, "In-app browser restricted", "in_app_browser");
          return true;
        }

        // 3. AI / Voice Assistant Web Search Bypass
        Set<String> assistantActivities = SelfControlManager.getAssistantSearchActivities(this);
        if (assistantActivities.contains(fullComponent) || (!cls.equals(pkg) && assistantActivities.contains(cls))) {
          triggerSmartExit(pkg, "Assistant web search restricted", "assistant_search");
          return true;
        }

        // 4. Instant Apps Ephemeral Browser Bypass
        Set<String> instantActivities = SelfControlManager.getInstantAppActivities(this);
        if (instantActivities.contains(fullComponent) || (!cls.equals(pkg) && instantActivities.contains(cls))) {
          triggerSmartExit(pkg, "Instant app restricted", "instant_app");
          return true;
        }
      }
    }

    // 5. YouTube Settings Restriction Bypass Protection
    if (SelfControlManager.getYouTubeRestrictedMode(this) > SelfControlManager.YOUTUBE_RESTRICT_OFF) {
      Set<String> ytSettings = SelfControlManager.getYoutubeSettingsActivities(this);
      if (ytSettings.contains(fullComponent) || ytSettings.contains(cls)) {
        triggerSmartExit(pkg, "YouTube settings locked to preserve Restricted Mode", "youtube_settings");
        return true;
      }
    }

    return false;
  }

  /**
   * Hardened zero-cooldown lockout for Android Settings & Accessibility Self-Lock.
   * Defeats:
   * 1. Fast fingers / rapid tapping (0ms cooldown + programmatic Cancel button click on confirmation dialogs).
   * 2. Slowed animations in Developer Options (wipes the Settings task stack via Intent instead of waiting for Back animation).
   * 3. Split-Screen & Samsung Pop-up View floating windows (replaces the Settings activity inside the floating/split window itself).
   */
  private Handler mLockoutHandler = null;

  private Handler getLockoutHandler() {
    if (mLockoutHandler == null) {
      mLockoutHandler = new Handler(Looper.getMainLooper());
    }
    return mLockoutHandler;
  }

  private static void appendNodeTexts(AccessibilityNodeInfo node, StringBuilder sb, int depth) {
    if (node == null || depth > 4 || sb.length() > 600) {
      return;
    }
    CharSequence t = node.getText();
    if (t != null) {
      sb.append(t).append(' ');
    }
    CharSequence d = node.getContentDescription();
    if (d != null) {
      sb.append(d).append(' ');
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        appendNodeTexts(c, sb, depth + 1);
      }
    }
  }

  /** Ejects instantly when a protected app's row is tapped inside Settings. */
  private boolean handlePreemptiveProtectedClick(AccessibilityEvent event, String settingsPkg) {
    StringBuilder sb = new StringBuilder();
    if (event.getText() != null) {
      for (CharSequence cs : event.getText()) {
        if (cs != null) {
          sb.append(cs).append(' ');
        }
      }
    }
    AccessibilityNodeInfo src = event.getSource();
    if (src != null) {
      appendNodeTexts(src, sb, 0);
      AccessibilityNodeInfo parent = src.getParent();
      if (parent != null && sb.length() < 2) {
        appendNodeTexts(parent, sb, 2);
      }
    }
    String clicked = sb.toString().toLowerCase(Locale.ROOT).trim();
    if (clicked.isEmpty()) {
      return false;
    }

    Set<String> targets = new java.util.LinkedHashSet<>(
        SelfControlManager.getExpandedProtectedCompanionPackages(this));
    targets.add(getPackageName());
    Map<String, Set<String>> labelsMap = getCompanionLabelsCached(targets);
    for (String compPkg : targets) {
      boolean isSelf = getPackageName().equals(compPkg);
      boolean locked =
          isSelf
              || SelfControlManager.hasGuardianAppOption(
                  this, compPkg, SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG)
              || SelfControlManager.hasGuardianAppOption(
                  this, compPkg, SelfControlManager.GUARDIAN_OPT_APP_INFO);
      if (!locked) {
        continue;
      }
      if (isSelf && !SelfControlManager.isLockAccessibilityInSettingsEnabled(this)) {
        // Accessibility self-lock toggle governs only the a11y rows; App Info is always locked.
      }
      Set<String> labels = labelsMap.get(compPkg);
      if (labels == null) {
        continue;
      }
      for (String label : labels) {
        // Exact-ish match on the tapped row to avoid ejecting on unrelated rows.
        if (label.length() >= 3 && (clicked.equals(label) || clicked.startsWith(label + " "))) {
          // Never intercept Settings search results.
          if (mCurrentActivity != null && mCurrentActivity.contains("Search")) {
            return false;
          }
          Log.i(TAG, "Preemptive click ejection for protected row: " + label);
          mLastInspectedProtectedCompanionPkg = compPkg;
          mLastInspectedProtectedCompanionMs = System.currentTimeMillis();
          triggerHardenedSettingsLockout(null, "Protected App locked: " + label, compPkg);
          return true;
        }
      }
    }
    return false;
  }

  private void triggerHardenedSettingsLockout(
      AccessibilityNodeInfo root, String reasonToast, String matchedRule) {
    // 1. If a "Stop / Turn off Accessibility?" dialog is open, programmatically click its Cancel button immediately
    clickCancelButtonIfPresent(root);

    // 2. Immediately bring Home launcher to front with 0ms lag
    performGlobalAction(GLOBAL_ACTION_HOME);
    try {
      Intent homeIntent = new Intent(Intent.ACTION_MAIN);
      homeIntent.addCategory(Intent.CATEGORY_HOME);
      homeIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      startActivity(homeIntent);
    } catch (Exception e) {
      Log.w(TAG, "Failed launching home intent", e);
    }

    // 3. Post background Settings reset and process termination to avoid Binder IPC deadlock during window transitions
    try {
      getLockoutHandler().postDelayed(() -> {
        try {
          Intent resetSettingsIntent = new Intent(android.provider.Settings.ACTION_SETTINGS);
          resetSettingsIntent.addFlags(
              Intent.FLAG_ACTIVITY_NEW_TASK
                  | Intent.FLAG_ACTIVITY_CLEAR_TASK
                  | Intent.FLAG_ACTIVITY_CLEAR_TOP
                  | Intent.FLAG_ACTIVITY_NO_ANIMATION);
          startActivity(resetSettingsIntent);
        } catch (Exception ignored) {
        }
        try {
          ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
          if (am != null) {
            am.killBackgroundProcesses("com.android.settings");
          }
        } catch (Exception ignored) {
        }
      }, 250L);
    } catch (Throwable t) {
      Log.w(TAG, "Failed scheduling background settings purge", t);
    }

    long now = System.currentTimeMillis();
    if (now - mLastBackActionMillis >= 800L) {
      mLastBackActionMillis = now;
      SelfControlManager.logBlockedEvent(
          this, "com.android.settings", reasonToast, matchedRule);
      showBlockToast(reasonToast, matchedRule);
    }
  }

  private void clickCancelButtonIfPresent(AccessibilityNodeInfo root) {
    if (root == null) {
      return;
    }
    try {
      // Standard Android AlertDialog negative ("Cancel" / "Keep on") button ID
      List<AccessibilityNodeInfo> cancelBtns =
          root.findAccessibilityNodeInfosByViewId("android:id/button2");
      if (cancelBtns != null) {
        for (AccessibilityNodeInfo btn : cancelBtns) {
          if (btn != null) {
            if (btn.isClickable()) {
              btn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            btn.recycle();
          }
        }
      }
      // Also look for button text "Cancel" or "Keep on" in case OEM altered button IDs
      List<AccessibilityNodeInfo> byText = root.findAccessibilityNodeInfosByText("Keep on");
      if (byText != null) {
        for (AccessibilityNodeInfo node : byText) {
          if (node != null) {
            if (node.isClickable()) {
              node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            node.recycle();
          }
        }
      }
      List<AccessibilityNodeInfo> byCancel = root.findAccessibilityNodeInfosByText("Cancel");
      if (byCancel != null) {
        for (AccessibilityNodeInfo node : byCancel) {
          if (node != null) {
            if (node.isClickable()) {
              node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            node.recycle();
          }
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Error inspecting accessibility window hierarchy", e);
    }
  }

  private boolean isGeminiUi(AccessibilityNodeInfo root, String pkg) {
    if ("com.google.android.apps.bard".equals(pkg)) {
      return true;
    }
    if ("com.google.android.googlequicksearchbox".equals(pkg)) {
      if (mCurrentActivity != null && mCurrentActivity.contains("robin")) {
        return true;
      }
      if (root != null) {
        List<AccessibilityNodeInfo> nodes =
            root.findAccessibilityNodeInfosByViewId(
                "com.google.android.googlequicksearchbox:id/assistant_robin_main_activity");
        if (nodes != null && !nodes.isEmpty()) {
          for (AccessibilityNodeInfo n : nodes) {
            n.recycle();
          }
          return true;
        }
        nodes =
            root.findAccessibilityNodeInfosByViewId(
                "com.google.android.googlequicksearchbox:id/assistant_robin_side_nav_host_content_container");
        if (nodes != null && !nodes.isEmpty()) {
          for (AccessibilityNodeInfo n : nodes) {
            n.recycle();
          }
          return true;
        }
      }
    }
    return false;
  }

  private boolean isTelegramPackage(String pkg) {
    if (TELEGRAM_PACKAGES.contains(pkg)) {
      return true;
    }
    String lower = pkg.toLowerCase(Locale.ROOT);
    return lower.contains("telegram")
        || lower.contains("challegram")
        || lower.contains("nekogram")
        || lower.contains("nicegram");
  }

  private boolean hasAnyViewId(AccessibilityNodeInfo root, String[] viewIds) {
    for (String id : viewIds) {
      List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
      if (nodes != null && !nodes.isEmpty()) {
        for (AccessibilityNodeInfo n : nodes) {
          boolean visible = n.isVisibleToUser();
          n.recycle();
          if (visible) {
            return true;
          }
        }
      }
    }
    return false;
  }

  private static class SettingsScreenInfo {
    final String visibleScreen;
    final boolean hasSwitch;
    final boolean isSearchScreen;
    final boolean hasInstalledA11yHeaderTitle;
    final String toolbarTitle;

    SettingsScreenInfo(
        String visibleScreen,
        boolean hasSwitch,
        boolean isSearchScreen,
        boolean hasInstalledA11yHeaderTitle,
        String toolbarTitle) {
      this.visibleScreen = visibleScreen;
      this.hasSwitch = hasSwitch;
      this.isSearchScreen = isSearchScreen;
      this.hasInstalledA11yHeaderTitle = hasInstalledA11yHeaderTitle;
      this.toolbarTitle = toolbarTitle != null ? toolbarTitle : "";
    }
  }

  private boolean isSettingsSearchEnvironment(String pkg, String currentActivity) {
    if (pkg != null
        && (pkg.contains("settings.intelligence")
            || "com.android.settings.intelligence".equals(pkg)
            || "com.google.android.settings.intelligence".equals(pkg)
            || "com.samsung.android.settings.intelligence".equals(pkg))) {
      return true;
    }
    if (currentActivity != null) {
      String lowerAct = currentActivity.toLowerCase(Locale.ROOT);
      if (lowerAct.contains("searchactivity")
          || lowerAct.contains("settingssearch")
          || lowerAct.contains("dynamicsearch")
          || lowerAct.contains("searchresults")
          || lowerAct.contains("intelligence")) {
        return true;
      }
    }
    return false;
  }

  private SettingsScreenInfo collectSettingsScreenInfo(AccessibilityNodeInfo root, String pkg) {
    StringBuilder sb = new StringBuilder(512);
    boolean[] hasSwitch = new boolean[1];
    boolean[] isSearch = new boolean[1];
    boolean[] hasInstalledA11yTitle = new boolean[1];
    String[] toolbarTitle = new String[1];
    if (isSettingsSearchEnvironment(pkg, mCurrentActivity)) {
      isSearch[0] = true;
    }
    collectSettingsTree(root, sb, hasSwitch, isSearch, hasInstalledA11yTitle, toolbarTitle, false, 0);
    return new SettingsScreenInfo(
        sb.toString().toLowerCase(Locale.ROOT),
        hasSwitch[0],
        isSearch[0],
        hasInstalledA11yTitle[0],
        toolbarTitle[0] != null ? toolbarTitle[0].toLowerCase(Locale.ROOT) : "");
  }

  private void collectSettingsTree(
      AccessibilityNodeInfo node,
      StringBuilder sb,
      boolean[] hasSwitch,
      boolean[] isSearch,
      boolean[] hasInstalledA11yTitle,
      String[] toolbarTitle,
      boolean inToolbar,
      int depth) {
    if (node == null || depth > 25) {
      return;
    }
    CharSequence text = node.getText();
    if (!TextUtils.isEmpty(text)) {
      sb.append(text).append(' ');
    }
    CharSequence desc = node.getContentDescription();
    if (!TextUtils.isEmpty(desc)) {
      sb.append(desc).append(' ');
    }
    CharSequence cls = node.getClassName();
    String clsStr = cls != null ? cls.toString() : "";
    CharSequence vid = node.getViewIdResourceName();
    String vidStr = vid != null ? vid.toString().toLowerCase(Locale.ROOT) : "";

    boolean isToolbar = inToolbar
        || vidStr.contains("action_bar")
        || vidStr.contains("toolbar")
        || vidStr.contains("app_bar")
        || vidStr.contains("collapsing")
        || clsStr.contains("Toolbar")
        || clsStr.contains("ActionBar");

    if (toolbarTitle[0] == null && isToolbar) {
      if (clsStr.endsWith("TextView") && !TextUtils.isEmpty(text)) {
        String t = text.toString().trim();
        if (!t.isEmpty()) {
          toolbarTitle[0] = t;
          String tLower = t.toLowerCase(Locale.ROOT);
          if (tLower.equals("installed apps")
              || tLower.equals("downloaded apps")
              || tLower.equals("installed services")
              || tLower.equals("downloaded services")) {
            hasInstalledA11yTitle[0] = true;
          }
        }
      }
    }

    if (!hasInstalledA11yTitle[0]) {
      if (vidStr.contains("action_bar")
          || vidStr.contains("title")
          || vidStr.contains("toolbar")
          || vidStr.contains("collapsing")) {
        String t = text != null ? text.toString().toLowerCase(Locale.ROOT).trim() : "";
        String d = desc != null ? desc.toString().toLowerCase(Locale.ROOT).trim() : "";
        if (t.equals("installed apps")
            || t.equals("downloaded apps")
            || t.equals("installed services")
            || t.equals("downloaded services")
            || d.equals("installed apps")
            || d.equals("downloaded apps")) {
          hasInstalledA11yTitle[0] = true;
        }
      }
    }
    if (!isSearch[0]) {
      if (vidStr.contains("search_src_text")
          || vidStr.contains("search_edit_text")
          || vidStr.contains("open_search_view_edit_text")
          || vidStr.contains("search_view")
          || vidStr.contains("search_plate")
          || clsStr.contains("SearchView")
          || (node.isEditable()
              && (vidStr.contains("search")
                  || (node.getHintText() != null
                      && node.getHintText().toString().toLowerCase(Locale.ROOT).contains("search"))))) {
        isSearch[0] = true;
      }
    }
    if (!hasSwitch[0]) {
      if (node.isCheckable()) {
        hasSwitch[0] = true;
      }
      if (cls != null) {
        if (clsStr.contains("Switch")
            || clsStr.equals("android.widget.CompoundButton")
            || clsStr.endsWith(".SeslSwitchBar")
            || clsStr.endsWith(".MainSwitchBar")
            || clsStr.contains("SecMainSwitchBar")
            || clsStr.contains("SettingsMainSwitchBar")) {
          hasSwitch[0] = true;
        }
      }
      if (!hasSwitch[0]) {
        if (vidStr.contains("switch") || vidStr.contains("toggle") || vidStr.contains("check")) {
          hasSwitch[0] = true;
        }
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        collectSettingsTree(child, sb, hasSwitch, isSearch, hasInstalledA11yTitle, toolbarTitle, isToolbar, depth + 1);
        child.recycle();
      }
    }
  }

  private void collectVisibleTextInTree(AccessibilityNodeInfo node, StringBuilder sb, int depth) {
    if (node == null || depth > 25) {
      return;
    }
    CharSequence text = node.getText();
    if (!TextUtils.isEmpty(text)) {
      sb.append(text).append(' ');
    }
    CharSequence desc = node.getContentDescription();
    if (!TextUtils.isEmpty(desc)) {
      sb.append(desc).append(' ');
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        collectVisibleTextInTree(child, sb, depth + 1);
        child.recycle();
      }
    }
  }

  private String findCompiledMatchInTree(
      AccessibilityNodeInfo node,
      CompiledKeywordIndex index,
      boolean clearEditableOnMatch,
      int depth) {
    if (node == null || depth > 20) {
      return null;
    }
    if (node.isVisibleToUser()) {
      CharSequence text = node.getText();
      if (!TextUtils.isEmpty(text)) {
        String matched = index.match(text.toString());
        if (matched != null) {
          if (clearEditableOnMatch && node.isEditable()) {
            clearEditableNodeText(node);
          }
          return matched;
        }
      }
      CharSequence desc = node.getContentDescription();
      if (!TextUtils.isEmpty(desc)) {
        String matched = index.match(desc.toString());
        if (matched != null) {
          return matched;
        }
      }
    }

    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        String found = findCompiledMatchInTree(child, index, clearEditableOnMatch, depth + 1);
        child.recycle();
        if (found != null) {
          return found;
        }
      }
    }
    return null;
  }

  private String findBlockedSearchEngineInTree(AccessibilityNodeInfo node, int depth) {
    if (node == null || depth > 15) {
      return null;
    }
    if (node.isVisibleToUser()) {
      CharSequence text = node.getText();
      if (!TextUtils.isEmpty(text)) {
        String str = text.toString().trim();
        if (str.contains(".") && SearchEngineCatalog.isSearchEngineDomainBlocked(this, str)) {
          if (node.isEditable()) {
            clearEditableNodeText(node);
          }
          return str;
        }
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        String found = findBlockedSearchEngineInTree(child, depth + 1);
        child.recycle();
        if (found != null) {
          return found;
        }
      }
    }
    return null;
  }

  private long mLastBrowserErrorLogMillis = 0L;
  private String mLastBrowserErrorLogKey = "";

  private void checkAndLogBrowserOrDnsErrorPage(String pkg, AccessibilityNodeInfo root) {
    if (root == null) {
      return;
    }
    StringBuilder sb = new StringBuilder();
    collectVisibleTextInTree(root, sb, 0);
    String lower = sb.toString().toLowerCase(Locale.ROOT);
    String blockType = null;
    if (lower.contains("err_blocked_by_administrator")
        || lower.contains("blocked by your administrator")) {
      blockType = "Browser URL Blocklist";
    } else if (lower.contains("dns_probe_finished_nxdomain")
        || lower.contains("err_name_not_resolved")
        || lower.contains("dns_probe_possible")) {
      blockType = "DNS / Web Filter Block";
    }
    if (blockType == null) {
      return;
    }
    // Extract the first domain-like token from the visible text to include in the Audit Log
    String detectedHost = "blocked-site";
    for (String tok : lower.split("[\\s/\"'<>(),]+")) {
      if (tok.length() >= 4
          && tok.contains(".")
          && !tok.startsWith(".")
          && !tok.endsWith(".")
          && !tok.contains("err_")
          && !tok.contains("dns_")) {
        detectedHost = tok;
        break;
      }
    }
    long now = System.currentTimeMillis();
    String key = pkg + ":" + blockType + ":" + detectedHost;
    if (key.equals(mLastBrowserErrorLogKey) && (now - mLastBrowserErrorLogMillis) < 10000L) {
      return;
    }
    mLastBrowserErrorLogKey = key;
    mLastBrowserErrorLogMillis = now;
    SelfControlManager.logBlockedEvent(this, pkg, blockType, detectedHost);
  }

  private void clearEditableNodeText(AccessibilityNodeInfo editableNode) {
    try {
      Bundle args = new Bundle();
      args.putCharSequence(
          AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "");
      editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    } catch (Exception e) {
      Log.w(TAG, "Failed clearing editable node text", e);
    }
  }

  private boolean isBrowserPackage(String pkg) {
    if (pkg == null) {
      return false;
    }
    // Check known managed browsers and webview providers
    for (String managed : SelfControlManager.BROWSER_AND_WEBVIEW_PACKAGES) {
      if (pkg.equalsIgnoreCase(managed)) {
        return true;
      }
    }
    // Check known unmanaged browsers list
    for (String unmanaged : SelfControlManager.KNOWN_UNMANAGED_OR_PROXY_BROWSERS) {
      if (pkg.equalsIgnoreCase(unmanaged)) {
        return true;
      }
    }
    // Check curated catalog of unmanaged browsers
    if (SelfControlManager.getAllKnownUnmanagedBrowsers(this).contains(pkg)) {
      return true;
    }
    // Prefix / pattern matches for known browser vendors
    return pkg.startsWith("com.android.chrome")
        || pkg.startsWith("com.chrome.")
        || pkg.startsWith("org.mozilla.")
        || pkg.startsWith("com.opera.")
        || pkg.startsWith("com.brave.")
        || pkg.startsWith("com.microsoft.emmx")
        || pkg.startsWith("com.duckduckgo.")
        || pkg.equals("org.cromite.cromite")
        || pkg.equals("com.sec.android.app.sbrowser")
        || pkg.equals("com.yandex.browser");
  }

  private boolean isExcludedFromWebViewBlock(String pkg) {
    if (pkg == null) {
      return true;
    }
    // Always exclude browsers and web engines (Edge, Chrome, Brave, etc.)
    if (isBrowserPackage(pkg)) {
      return true;
    }
    // Exclude system UI, keyboards, dialers, SMS, and setup
    if ("com.android.systemui".equals(pkg)
        || "android".equals(pkg)
        || "com.android.settings".equals(pkg)
        || pkg.endsWith(".settings")
        || pkg.contains("inputmethod")
        || pkg.contains("keyboard")
        || pkg.contains("launcher")
        || pkg.contains("dialer")
        || pkg.contains("captiveportallogin")
        || "com.google.android.gms".equals(pkg)
        || "com.android.vending".equals(pkg)
        || "com.afwsamples.testdpc".equals(pkg)) {
      return true;
    }
    return false;
  }

  private AccessibilityNodeInfo findEmbeddedWebViewNode(AccessibilityNodeInfo node, int depth) {
    if (node == null || depth > 10) {
      return null;
    }
    CharSequence cls = node.getClassName();
    if (cls != null) {
      String cStr = cls.toString();
      if (cStr.contains("WebView") || cStr.contains("GeckoView")) {
        return node;
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        AccessibilityNodeInfo found = findEmbeddedWebViewNode(child, depth + 1);
        if (found != null) {
          if (found != child) {
            child.recycle();
          }
          return found;
        }
        child.recycle();
      }
    }
    return null;
  }

  private boolean isScanExemptPackage(String pkg) {
    return TextUtils.isEmpty(pkg)
        || getPackageName().equals(pkg)
        || "com.android.systemui".equals(pkg)
        || pkg.contains("inputmethod")
        || pkg.contains("keyboard")
        || pkg.contains("launcher")
        || isSettingsPackage(pkg)
        || isTelegramPackage(pkg)
        || DEFAULT_PRODUCTIVITY_SAFE_APPS.contains(pkg)
        || SelfControlManager.getKeywordExemptPackages(this).contains(pkg);
  }

  /** Returns {rule, kind} for the first blocked match in text (kind: domain|keyword|search), or null. */
  private String[] matchBlockedText(String text) {
    if (TextUtils.isEmpty(text)) {
      return null;
    }
    if (SelfControlManager.isBuiltinAdultPackEnabled(this)) {
      String hit = getBuiltinNsfwIndex().match(text);
      if (hit != null) {
        return new String[] {hit, "domain"};
      }
    }
    CompiledKeywordIndex urlIdx = getUrlBlocklistIndex();
    if (!urlIdx.isEmpty) {
      String hit = urlIdx.match(text);
      if (hit != null) {
        return new String[] {hit, "domain"};
      }
    }
    CompiledKeywordIndex kwIdx = getUserKeywordsIndex();
    if (!kwIdx.isEmpty) {
      String hit = kwIdx.match(text);
      if (hit != null) {
        return new String[] {hit, "keyword"};
      }
    }
    if (SearchEngineCatalog.getSearchEngineMode(this) != SearchEngineCatalog.MODE_UNRESTRICTED) {
      String t = text.trim();
      if (t.contains(".") && SearchEngineCatalog.isSearchEngineDomainBlocked(this, t)) {
        return new String[] {t, "search"};
      }
    }
    return null;
  }

  private long mLastTypingBlockMillis = 0L;

  private void handleBlockedTyping(AccessibilityEvent event, String pkg) {
    if (event.isPassword() || isScanExemptPackage(pkg)) {
      return;
    }
    StringBuilder sb = new StringBuilder();
    if (event.getText() != null) {
      for (CharSequence cs : event.getText()) {
        if (cs != null) {
          sb.append(cs).append(' ');
        }
      }
    }
    if (sb.length() < 3) {
      return;
    }
    String[] hit = matchBlockedText(sb.toString());
    if (hit == null) {
      return;
    }
    AccessibilityNodeInfo src = event.getSource();
    if (src != null) {
      if (src.isEditable()) {
        clearEditableNodeText(src);
      }
      src.recycle();
    }
    long now = System.currentTimeMillis();
    if (now - mLastTypingBlockMillis > 1500L) {
      mLastTypingBlockMillis = now;
      SelfControlManager.logBlockedEvent(this, pkg, "Blocked text typed", hit[0]);
      showBlockToast("Blocked text cleared", hit[0]);
    }
  }

  /** Ejects before a blocked result/link finishes loading when its row text is tapped. */
  private boolean handleBlockedClick(AccessibilityEvent event, String pkg) {
    if (isScanExemptPackage(pkg)) {
      return false;
    }
    StringBuilder sb = new StringBuilder();
    if (event.getText() != null) {
      for (CharSequence cs : event.getText()) {
        if (cs != null) {
          sb.append(cs).append(' ');
        }
      }
    }
    AccessibilityNodeInfo src = event.getSource();
    if (src != null) {
      appendNodeTexts(src, sb, 0);
      AccessibilityNodeInfo p = src.getParent();
      for (int i = 0; i < 3 && p != null; i++) {
        CharSequence t = p.getText();
        if (t != null) {
          sb.append(t).append(' ');
        }
        CharSequence d = p.getContentDescription();
        if (d != null) {
          sb.append(d).append(' ');
        }
        p = p.getParent();
      }
    }
    String[] hit = matchBlockedText(sb.toString());
    if (hit == null) {
      return false;
    }
    Log.i(TAG, "Preemptive click block (" + hit[1] + "): " + hit[0]);
    triggerSmartExit(pkg, "Blocked content tapped", hit[0], true);
    return true;
  }

  private void triggerSmartExit(String pkg, String reasonToast, String matchedRule) {
    triggerSmartExit(pkg, reasonToast, matchedRule, false);
  }

  private void triggerSmartExit(
      String pkg, String reasonToast, String matchedRule, boolean forceHome) {
    long now = System.currentTimeMillis();
    if (now - mLastBackActionMillis < MIN_BACK_ACTION_INTERVAL_MS) {
      return;
    }
    if (pkg.equals(mLastBlockedPackage) && (now - mLastBackActionMillis) < ESCALATE_TO_HOME_WINDOW_MS) {
      mConsecutiveBlocksInPackage++;
    } else {
      mLastBlockedPackage = pkg;
      mConsecutiveBlocksInPackage = 1;
    }
    mLastBackActionMillis = now;

    if (isBrowserPackage(pkg)) {
      // Browser Tab Sanitation: replace dirty URL with about:blank to break infinite restore loops
      try {
        Intent cleanTab = new Intent(Intent.ACTION_VIEW, Uri.parse("about:blank"));
        cleanTab.setPackage(pkg);
        cleanTab.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(cleanTab);
      } catch (Exception e) {
        Log.w(TAG, "Failed launching clean tab in " + pkg, e);
      }
      performGlobalAction(GLOBAL_ACTION_HOME);
    } else if (forceHome) {
      performGlobalAction(GLOBAL_ACTION_HOME);
      mConsecutiveBlocksInPackage = 0;
    } else if (mConsecutiveBlocksInPackage >= 2) {
      performGlobalAction(GLOBAL_ACTION_BACK);
      performGlobalAction(GLOBAL_ACTION_HOME);
      mConsecutiveBlocksInPackage = 0;
    } else {
      performGlobalAction(GLOBAL_ACTION_BACK);
    }

    SelfControlManager.logBlockedEvent(this, pkg, reasonToast, matchedRule);
    showBlockToast(reasonToast, matchedRule);
  }

  private void showBlockToast(String reasonToast, String matchedRule) {
    int toastMode = SelfControlManager.getScreenBlockToastMode(this);
    if (toastMode == SelfControlManager.TOAST_MODE_SILENT) {
      return;
    } else if (toastMode == SelfControlManager.TOAST_MODE_CHECK_LOGS) {
      Toast.makeText(getApplicationContext(), "Restricted by Device Policy", Toast.LENGTH_SHORT).show();
    } else if (toastMode == SelfControlManager.TOAST_MODE_CUSTOM) {
      String custom = SelfControlManager.getCustomToastMessage(this);
      String msg = TextUtils.isEmpty(custom) ? "Restricted by Device Policy" : custom;
      Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    } else if (toastMode == SelfControlManager.TOAST_MODE_DISCREET) {
      Toast.makeText(getApplicationContext(), "Restricted by Device Policy", Toast.LENGTH_SHORT).show();
    } else {
      String masked = maskRule(matchedRule);
      String msg = TextUtils.isEmpty(masked) ? reasonToast : (reasonToast + " [" + masked + "]");
      Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }
  }

  private static String maskRule(String rule) {
    if (TextUtils.isEmpty(rule)) {
      return "";
    }
    if (rule.length() <= 2) {
      return rule;
    }
    return rule.substring(0, 2) + "***";
  }

  @Override
  public void onInterrupt() {}
}
