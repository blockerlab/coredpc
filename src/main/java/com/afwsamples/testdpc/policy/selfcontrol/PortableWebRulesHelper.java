package com.afwsamples.testdpc.policy.selfcontrol;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Pure-JDK encoder/decoder for the canonical cross-platform {@code coreveto-web-rules} v1 JSON
 * format shared between CoreVeto macOS, CoreVeto Windows, and CoreDPC Android.
 * Kept free of Android framework classes so Bazel {@code java_test} tests it directly.
 */
public final class PortableWebRulesHelper {
  public static final String FORMAT_ID = "coreveto-web-rules";
  public static final int SCHEMA_VERSION = 1;

  public static final String DOT_CLEANBROWSING_FAMILY = "family-filter-dns.cleanbrowsing.org";
  public static final String DOH_CLEANBROWSING_FAMILY =
      "https://doh.cleanbrowsing.org/doh/family-filter/";
  public static final String DOT_CLEANBROWSING_ADULT = "adult-filter-dns.cleanbrowsing.org";
  public static final String DOH_CLEANBROWSING_ADULT =
      "https://doh.cleanbrowsing.org/doh/adult-filter/";
  public static final String DOT_CLOUDFLARE_FAMILY = "family.cloudflare-dns.com";
  public static final String DOH_CLOUDFLARE_FAMILY = "https://family.cloudflare-dns.com/dns-query";
  public static final String DOT_ADGUARD_FAMILY = "family.adguard-dns.com";
  public static final String DOH_ADGUARD_FAMILY = "https://family.adguard-dns.com/dns-query";
  public static final String DOT_CONTROLD_FAMILY = "family.freedns.controld.com";
  public static final String DOH_CONTROLD_FAMILY = "https://freedns.controld.com/family";
  public static final String DOT_QUAD9 = "dns.quad9.net";
  public static final String DOH_QUAD9 = "https://dns.quad9.net/dns-query";

  private PortableWebRulesHelper() {}

  public static boolean isPortableWebRulesJson(String rawJson) {
    if (rawJson == null || rawJson.trim().isEmpty()) {
      return false;
    }
    try {
      JSONObject obj = new JSONObject(rawJson);
      return FORMAT_ID.equals(obj.optString("format", ""));
    } catch (JSONException e) {
      return false;
    }
  }

  public static String exportToJson(
      String blockedUrlsRaw,
      String exceptionsRaw,
      String blockedKeywordsRaw,
      boolean allowlistExemptsKeywords,
      boolean safeSearch,
      int youtubeMode,
      String lockedPrivateDnsHost,
      String browserDohMode,
      String browserDohTemplate,
      boolean adultPackEnabled,
      boolean subAdult,
      boolean subProxies,
      boolean subAiNsfw,
      boolean subAnonViewers,
      String exportedAtIso)
      throws JSONException {
    return exportToJson(
        blockedUrlsRaw,
        exceptionsRaw,
        blockedKeywordsRaw,
        allowlistExemptsKeywords,
        safeSearch,
        youtubeMode,
        lockedPrivateDnsHost,
        browserDohMode,
        browserDohTemplate,
        adultPackEnabled,
        subAdult,
        subProxies,
        subAiNsfw,
        subAnonViewers,
        exportedAtIso,
        true,
        "",
        "");
  }

  public static String exportToJson(
      String blockedUrlsRaw,
      String exceptionsRaw,
      String blockedKeywordsRaw,
      boolean allowlistExemptsKeywords,
      boolean safeSearch,
      int youtubeMode,
      String lockedPrivateDnsHost,
      String browserDohMode,
      String browserDohTemplate,
      boolean adultPackEnabled,
      boolean subAdult,
      boolean subProxies,
      boolean subAiNsfw,
      boolean subAnonViewers,
      String exportedAtIso,
      boolean contextBrainEnabled,
      String brainStrictTopicsRaw,
      String brainAllowedContextNotesRaw)
      throws JSONException {
    return exportToJson(
        blockedUrlsRaw,
        exceptionsRaw,
        blockedKeywordsRaw,
        allowlistExemptsKeywords,
        safeSearch,
        youtubeMode,
        lockedPrivateDnsHost,
        browserDohMode,
        browserDohTemplate,
        adultPackEnabled,
        subAdult,
        subProxies,
        subAiNsfw,
        subAnonViewers,
        exportedAtIso,
        contextBrainEnabled,
        brainStrictTopicsRaw,
        brainAllowedContextNotesRaw,
        "");
  }

  public static String exportToJson(
      String blockedUrlsRaw,
      String exceptionsRaw,
      String blockedKeywordsRaw,
      boolean allowlistExemptsKeywords,
      boolean safeSearch,
      int youtubeMode,
      String lockedPrivateDnsHost,
      String browserDohMode,
      String browserDohTemplate,
      boolean adultPackEnabled,
      boolean subAdult,
      boolean subProxies,
      boolean subAiNsfw,
      boolean subAnonViewers,
      String exportedAtIso,
      boolean contextBrainEnabled,
      String brainStrictTopicsRaw,
      String brainAllowedContextNotesRaw,
      String cascadeBlockedSitesRaw)
      throws JSONException {
    List<String> cascadeBlockedSites = new ArrayList<>();
    for (String entry : canonicalSplit(cascadeBlockedSitesRaw)) {
      if (!"*".equals(entry)) {
        cascadeBlockedSites.add(entry);
      }
    }
    List<String> unionBlockedSites = new ArrayList<>(canonicalSplit(blockedUrlsRaw));
    unionBlockedSites.addAll(cascadeBlockedSites);
    List<String> blockedSites = canonicalList(unionBlockedSites);
    List<String> allowedSites = new ArrayList<>();
    List<String> ignoredKeywords = new ArrayList<>();
    for (String entry : canonicalSplit(exceptionsRaw)) {
      if (entry.contains(".") || entry.contains("/")) {
        allowedSites.add(entry);
      } else {
        ignoredKeywords.add(entry);
      }
    }
    Collections.sort(allowedSites, String.CASE_INSENSITIVE_ORDER);
    Collections.sort(ignoredKeywords, String.CASE_INSENSITIVE_ORDER);
    List<String> blockedKeywords = canonicalSplit(blockedKeywordsRaw);

    String ytStr;
    if (youtubeMode == SelfControlManager.YOUTUBE_RESTRICT_STRICT) {
      ytStr = "strict";
    } else if (youtubeMode == SelfControlManager.YOUTUBE_RESTRICT_MODERATE) {
      ytStr = "moderate";
    } else {
      ytStr = "unrestricted";
    }

    String[] dnsMapping = mapAndroidDnsToPreset(lockedPrivateDnsHost, browserDohMode, browserDohTemplate);

    JSONObject packs = new JSONObject();
    packs.put("adult", adultPackEnabled && subAdult);
    packs.put("proxies", adultPackEnabled && subProxies);
    packs.put("aiNsfw", adultPackEnabled && subAiNsfw);
    packs.put("anonViewers", adultPackEnabled && subAnonViewers);
    packs.put("socialMedia", false);
    packs.put("videoStreaming", false);
    packs.put("gamingAndChat", false);

    JSONObject root = new JSONObject();
    root.put("format", FORMAT_ID);
    root.put("schemaVersion", SCHEMA_VERSION);
    root.put("exportedAt", exportedAtIso != null ? exportedAtIso : "");
    root.put("sourcePlatform", "android");
    root.put("blockedSites", new JSONArray(blockedSites));
    root.put("cascadeBlockedSites", new JSONArray(cascadeBlockedSites));
    root.put("allowedSites", new JSONArray(allowedSites));
    root.put("blockedKeywords", new JSONArray(blockedKeywords));
    root.put("ignoredKeywords", new JSONArray(ignoredKeywords));
    root.put("allowlistExemptsKeywords", allowlistExemptsKeywords);
    root.put("contextBrainEnabled", contextBrainEnabled);
    root.put(
        "brainStrictTopics",
        new JSONArray(ContextBrain.parseBrainRawToList(brainStrictTopicsRaw, 80, 30)));
    root.put(
        "brainAllowedContextNotes",
        new JSONArray(ContextBrain.parseBrainRawToList(brainAllowedContextNotesRaw, 100, 20)));
    root.put("safeSearch", safeSearch);
    root.put("youtubeMode", ytStr);
    root.put("dnsPreset", dnsMapping[0]);
    if (dnsMapping[1] != null) {
      root.put("customDohUrl", dnsMapping[1]);
    } else {
      root.put("customDohUrl", JSONObject.NULL);
    }
    root.put("categoryPacks", packs);
    return root.toString(2);
  }

  /**
   * Validates a {@code coreveto-web-rules} v1 JSON document and converts it into a partial CoreDPC
   * import JSON containing only universal web, keyword, DNS, and category-pack keys. Feeding this
   * partial JSON to {@code SelfControlManager.applyImportedConfigJsonDirect} leaves every
   * Android-specific app lock, schedule, quota, and OS restriction untouched.
   */
  public static String convertPortableWebRulesToCoreDpcImportJson(String portableJson)
      throws JSONException {
    JSONObject src = new JSONObject(portableJson);
    String fmt = src.optString("format", "");
    if (!FORMAT_ID.equals(fmt)) {
      throw new IllegalArgumentException(
          "Expected format '" + FORMAT_ID + "', got '" + fmt + "'.");
    }
    int schemaVer = src.optInt("schemaVersion", 0);
    if (schemaVer != SCHEMA_VERSION) {
      throw new IllegalArgumentException(
          "Unsupported Portable Web Rules schemaVersion " + schemaVer + " (expected 1).");
    }

    String dnsPreset = src.optString("dnsPreset", "none").trim().toLowerCase(Locale.US);
    String customDoh = src.isNull("customDohUrl") ? "" : src.optString("customDohUrl", "").trim();
    if ("custom_doh".equals(dnsPreset) && !isValidHttpsUrl(customDoh)) {
      throw new IllegalArgumentException(
          "customDohUrl must be a valid https:// URL when dnsPreset is 'custom_doh'.");
    }

    JSONObject out = new JSONObject();
    boolean hasCascadeKey =
        src.has("cascadeBlockedSites") || src.has("fleeHosts") || src.has("fleeDomains");
    List<String> cascadeMerged = new ArrayList<>();
    cascadeMerged.addAll(readCanonicalArray(src.optJSONArray("cascadeBlockedSites")));
    cascadeMerged.addAll(readCanonicalArray(src.optJSONArray("fleeHosts")));
    cascadeMerged.addAll(readCanonicalArray(src.optJSONArray("fleeDomains")));
    List<String> cascadeSites = new ArrayList<>();
    Set<String> cascadeLower = new HashSet<>();
    for (String entry : canonicalList(cascadeMerged)) {
      if (!"*".equals(entry)) {
        cascadeSites.add(entry);
        cascadeLower.add(entry.toLowerCase(Locale.ROOT));
      }
    }

    List<String> directSites = new ArrayList<>();
    for (String entry : readCanonicalArray(src.optJSONArray("blockedSites"))) {
      if (!cascadeLower.contains(entry.toLowerCase(Locale.ROOT))) {
        directSites.add(entry);
      }
    }
    out.put("browser_url_blocklist", joinLines(directSites));
    if (hasCascadeKey) {
      out.put("cascade_blocked_sites", joinLines(cascadeSites));
    }

    List<String> mergedExceptions = new ArrayList<>();
    mergedExceptions.addAll(readCanonicalArray(src.optJSONArray("allowedSites")));
    mergedExceptions.addAll(readCanonicalArray(src.optJSONArray("ignoredKeywords")));
    out.put("builtin_pack_exceptions", joinLines(canonicalList(mergedExceptions)));

    out.put("blocked_keywords", joinLines(readCanonicalArray(src.optJSONArray("blockedKeywords"))));
    out.put("allowlist_exempts_keywords", src.optBoolean("allowlistExemptsKeywords", true));
    if (src.has("contextBrainEnabled")) {
      out.put("context_brain_enabled", src.optBoolean("contextBrainEnabled", true));
    }
    if (src.has("brainStrictTopics")) {
      List<String> topics =
          ContextBrain.normalizeBrainList(
              readCanonicalArray(src.optJSONArray("brainStrictTopics")), 80, 30);
      out.put("brain_strict_topics", ContextBrain.joinBrainList(topics));
    }
    if (src.has("brainAllowedContextNotes")) {
      List<String> notes =
          ContextBrain.normalizeBrainList(
              readCanonicalArray(src.optJSONArray("brainAllowedContextNotes")), 100, 20);
      out.put("brain_allowed_context_notes", ContextBrain.joinBrainList(notes));
    }
    out.put("browser_safe_search", src.optBoolean("safeSearch", false));

    String ytMode = src.optString("youtubeMode", "unrestricted").trim().toLowerCase(Locale.US);
    int ytInt = SelfControlManager.YOUTUBE_RESTRICT_OFF;
    if ("strict".equals(ytMode)) {
      ytInt = SelfControlManager.YOUTUBE_RESTRICT_STRICT;
    } else if ("moderate".equals(ytMode)) {
      ytInt = SelfControlManager.YOUTUBE_RESTRICT_MODERATE;
    }
    out.put("youtube_restricted_mode", ytInt);

    JSONObject packs = src.optJSONObject("categoryPacks");
    boolean pAdult = packs != null && packs.optBoolean("adult", false);
    boolean pProxies = packs != null && packs.optBoolean("proxies", false);
    boolean pAi = packs != null && packs.optBoolean("aiNsfw", false);
    boolean pAnon = packs != null && packs.optBoolean("anonViewers", false);
    boolean anyPack = pAdult || pProxies || pAi || pAnon;
    out.put("builtin_adult_pack_enabled", anyPack);
    out.put("pack_sub_adult_domains", pAdult);
    out.put("pack_sub_proxies", pProxies);
    out.put("pack_sub_ai_nsfw", pAi);
    out.put("pack_sub_anon_viewers", pAnon);

    String dotHost = "";
    String dohMode = "off";
    String dohTemplate = "";
    switch (dnsPreset) {
      case "cleanbrowsing_family":
        dotHost = DOT_CLEANBROWSING_FAMILY;
        dohMode = "secure";
        dohTemplate = DOH_CLEANBROWSING_FAMILY;
        break;
      case "cleanbrowsing_adult":
        dotHost = DOT_CLEANBROWSING_ADULT;
        dohMode = "secure";
        dohTemplate = DOH_CLEANBROWSING_ADULT;
        break;
      case "cloudflare_family":
        dotHost = DOT_CLOUDFLARE_FAMILY;
        dohMode = "secure";
        dohTemplate = DOH_CLOUDFLARE_FAMILY;
        break;
      case "adguard_family":
        dotHost = DOT_ADGUARD_FAMILY;
        dohMode = "secure";
        dohTemplate = DOH_ADGUARD_FAMILY;
        break;
      case "controld_family":
        dotHost = DOT_CONTROLD_FAMILY;
        dohMode = "secure";
        dohTemplate = DOH_CONTROLD_FAMILY;
        break;
      case "quad9":
        dotHost = DOT_QUAD9;
        dohMode = "secure";
        dohTemplate = DOH_QUAD9;
        break;
      case "custom_doh":
        dohMode = "secure";
        dohTemplate = customDoh;
        dotHost = extractHost(customDoh);
        break;
      case "none":
      default:
        dotHost = "";
        dohMode = "off";
        dohTemplate = "";
        break;
    }
    out.put("locked_private_dns_host", dotHost);
    out.put("browser_doh_mode", dohMode);
    out.put("browser_doh_template", dohTemplate);
    return out.toString();
  }

  private static String[] mapAndroidDnsToPreset(
      String lockedPrivateDnsHost, String browserDohMode, String browserDohTemplate) {
    String dot = lockedPrivateDnsHost != null ? lockedPrivateDnsHost.trim().toLowerCase(Locale.US) : "";
    String dohMode = browserDohMode != null ? browserDohMode.trim().toLowerCase(Locale.US) : "off";
    String doh = browserDohTemplate != null ? browserDohTemplate.trim() : "";
    String dohLower = doh.toLowerCase(Locale.US);

    if (dot.contains(DOT_CLEANBROWSING_FAMILY) || dohLower.contains("cleanbrowsing.org/doh/family")) {
      return new String[] {"cleanbrowsing_family", null};
    }
    if (dot.contains(DOT_CLEANBROWSING_ADULT) || dohLower.contains("cleanbrowsing.org/doh/adult")) {
      return new String[] {"cleanbrowsing_adult", null};
    }
    if (dot.contains(DOT_CLOUDFLARE_FAMILY) || dohLower.contains("family.cloudflare-dns.com")) {
      return new String[] {"cloudflare_family", null};
    }
    if (dot.contains(DOT_ADGUARD_FAMILY) || dohLower.contains("family.adguard-dns.com")) {
      return new String[] {"adguard_family", null};
    }
    if (dot.contains(DOT_CONTROLD_FAMILY) || dohLower.contains("freedns.controld.com")) {
      return new String[] {"controld_family", null};
    }
    if (dot.contains(DOT_QUAD9) || dohLower.contains("dns.quad9.net")) {
      return new String[] {"quad9", null};
    }
    if ("secure".equals(dohMode) && isValidHttpsUrl(doh)) {
      return new String[] {"custom_doh", doh};
    }
    return new String[] {"none", null};
  }

  private static boolean isValidHttpsUrl(String raw) {
    if (raw == null || raw.trim().isEmpty()) {
      return false;
    }
    try {
      URI uri = new URI(raw.trim());
      return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && !uri.getHost().isEmpty();
    } catch (Exception e) {
      return false;
    }
  }

  private static String extractHost(String rawUrl) {
    try {
      String host = new URI(rawUrl.trim()).getHost();
      return host != null ? host : "";
    } catch (Exception e) {
      return "";
    }
  }

  private static List<String> canonicalSplit(String raw) {
    if (raw == null || raw.trim().isEmpty()) {
      return Collections.emptyList();
    }
    List<String> items = new ArrayList<>();
    for (String part : raw.split("[,\\n\\r]+")) {
      String trimmed = part.trim();
      if (!trimmed.isEmpty()) {
        items.add(trimmed);
      }
    }
    return canonicalList(items);
  }

  private static List<String> readCanonicalArray(JSONArray arr) {
    if (arr == null) {
      return Collections.emptyList();
    }
    List<String> items = new ArrayList<>();
    for (int i = 0; i < arr.length(); i++) {
      String val = arr.optString(i, "").trim();
      if (!val.isEmpty()) {
        items.add(val);
      }
    }
    return canonicalList(items);
  }

  private static List<String> canonicalList(List<String> items) {
    Set<String> seen = new HashSet<>();
    List<String> out = new ArrayList<>();
    for (String raw : items) {
      if (raw == null) {
        continue;
      }
      String trimmed = raw.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      if (seen.add(trimmed.toLowerCase(Locale.ROOT))) {
        out.add(trimmed);
      }
    }
    Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
    return out;
  }

  private static String joinLines(List<String> items) {
    StringBuilder sb = new StringBuilder();
    for (String item : items) {
      if (sb.length() > 0) {
        sb.append('\n');
      }
      sb.append(item);
    }
    return sb.toString();
  }
}
