package com.afwsamples.testdpc.policy.selfcontrol;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JDK helper for Chromium/Edge extension preset IDs, legacy migration, and smart Store URL /
 * ID parsing. Kept free of Android framework APIs so it is directly testable under Bazel
 * {@code java_test}.
 */
public final class BrowserExtensionHelper {
  public static final String EXT_STORE_URL_EDGE =
      "https://edge.microsoft.com/extensionwebstorebase/v1/crx";
  public static final String EXT_STORE_URL_CHROME =
      "https://clients2.google.com/service/update2/crx";

  // Canonical Edge force-list IDs
  public static final String EXT_ID_COREVETO_EDGE = SelfControlManager.COREVETO_EDGE_EXTENSION_ID;
  public static final String EXT_ID_COREVETO_CHROME = "iaklhmkmdacfefcfnndhpjegcanbjnag";

  public static final String EXT_ID_UBLOCK_EDGE = "odfafepnkmbhccpbejgmiehpchacaeak";
  public static final String EXT_ID_UBLOCK_CHROME = "cjpalhdlnbpafiamejdnhcphjbkeiagm";

  public static final String EXT_ID_UBLOCK_LITE_EDGE = "cimighlppcgcoapaliogpjjdehbnofhn";
  public static final String EXT_ID_UBLOCK_LITE_CHROME = "ddkjiahejlhfcafbddmgiahcphecmpfh";

  public static final String EXT_ID_ADGUARD_EDGE = "pdffkfellgipmhklpdmokmckkkfcopbh";
  public static final String EXT_ID_ADGUARD_CHROME = "bgnkhhnnamicmpeenaelnjfhikgbkllg";
  public static final String LEGACY_BROKEN_ADGUARD_ID = "pdffkfellgipmehijdggdmepdgocfagm";

  // BlockSite and Blocksi are served on Edge via the Chrome Web Store update URL.
  public static final String EXT_ID_BLOCKSITE_CHROME = "eiimnmioipafcokbfikbljfdeojpcgbh";
  public static final String LEGACY_BROKEN_BLOCKSITE_ID = "eiimnmioipafhlfdhaibofhlflcfnmim";

  public static final String EXT_ID_BLOCKSI_CHROME = "celjchjgliegnlalhjegfcaacphgdkij";

  public static final String EXT_ID_PLUCKY_EDGE = "mbiehjpcjnckjbpegnahbjgeddpmeigj";
  public static final String LEGACY_PLUCKY_ID_1 = "nemgienpeebhleeegccbofplfafcbbhl";
  public static final String LEGACY_PLUCKY_ID_2 = "mbiehjpzjnckjbpegnahbjgeddpmeigj";
  public static final String LEGACY_PLUCKY_CHROME_ALIAS = "chnpoommpdaincgmgkdgmgllfppffncf";

  private static final Set<String> CHROME_IGNORED_SLUGS =
      Collections.unmodifiableSet(
          new HashSet<>(Arrays.asList("detail", "webstore", "category", "extensions")));
  private static final Set<String> EDGE_IGNORED_SLUGS =
      Collections.unmodifiableSet(new HashSet<>(Arrays.asList("detail", "addons", "category")));

  private static final class PresetSpec {
    final String displayName;
    final String edgeId;
    final String edgeUpdateUrl;

    PresetSpec(String displayName, String edgeId, String edgeUpdateUrl) {
      this.displayName = displayName;
      this.edgeId = edgeId;
      this.edgeUpdateUrl = edgeUpdateUrl;
    }

    ParsedExtension toParsed() {
      return new ParsedExtension(edgeId, edgeUpdateUrl, displayName, true);
    }
  }

  private static final PresetSpec PRESET_COREVETO =
      new PresetSpec("CoreVeto", EXT_ID_COREVETO_EDGE, EXT_STORE_URL_EDGE);
  private static final PresetSpec PRESET_UBLOCK =
      new PresetSpec("uBlock Origin", EXT_ID_UBLOCK_EDGE, EXT_STORE_URL_EDGE);
  private static final PresetSpec PRESET_UBLOCK_LITE =
      new PresetSpec("uBlock Origin Lite", EXT_ID_UBLOCK_LITE_EDGE, EXT_STORE_URL_EDGE);
  private static final PresetSpec PRESET_ADGUARD =
      new PresetSpec("AdGuard AdBlocker", EXT_ID_ADGUARD_EDGE, EXT_STORE_URL_EDGE);
  private static final PresetSpec PRESET_BLOCKSITE =
      new PresetSpec("BlockSite", EXT_ID_BLOCKSITE_CHROME, EXT_STORE_URL_CHROME);
  private static final PresetSpec PRESET_BLOCKSI =
      new PresetSpec("Blocksi AI Web Filter", EXT_ID_BLOCKSI_CHROME, EXT_STORE_URL_CHROME);
  private static final PresetSpec PRESET_PLUCKY =
      new PresetSpec("Plucky Lite", EXT_ID_PLUCKY_EDGE, EXT_STORE_URL_EDGE);

  private static final Map<String, PresetSpec> PRESETS_BY_NAME = new HashMap<>();
  private static final Map<String, PresetSpec> PRESETS_BY_ID = new HashMap<>();
  private static final Map<String, PresetSpec> LEGACY_BROKEN_IDS = new HashMap<>();

  static {
    PRESETS_BY_NAME.put("coreveto", PRESET_COREVETO);
    PRESETS_BY_NAME.put("coreveto companion", PRESET_COREVETO);
    PRESETS_BY_NAME.put("ublock origin", PRESET_UBLOCK);
    PRESETS_BY_NAME.put("ublock origin lite", PRESET_UBLOCK_LITE);
    PRESETS_BY_NAME.put("adguard", PRESET_ADGUARD);
    PRESETS_BY_NAME.put("adguard adblocker", PRESET_ADGUARD);
    PRESETS_BY_NAME.put("blocksite", PRESET_BLOCKSITE);
    PRESETS_BY_NAME.put("blocksi", PRESET_BLOCKSI);
    PRESETS_BY_NAME.put("blocksi ai web filter", PRESET_BLOCKSI);
    PRESETS_BY_NAME.put("plucky", PRESET_PLUCKY);
    PRESETS_BY_NAME.put("plucky lite", PRESET_PLUCKY);

    PRESETS_BY_ID.put(EXT_ID_COREVETO_EDGE, PRESET_COREVETO);
    PRESETS_BY_ID.put(EXT_ID_COREVETO_CHROME, PRESET_COREVETO);
    PRESETS_BY_ID.put(EXT_ID_UBLOCK_EDGE, PRESET_UBLOCK);
    PRESETS_BY_ID.put(EXT_ID_UBLOCK_CHROME, PRESET_UBLOCK);
    PRESETS_BY_ID.put(EXT_ID_UBLOCK_LITE_EDGE, PRESET_UBLOCK_LITE);
    PRESETS_BY_ID.put(EXT_ID_UBLOCK_LITE_CHROME, PRESET_UBLOCK_LITE);
    PRESETS_BY_ID.put(EXT_ID_ADGUARD_EDGE, PRESET_ADGUARD);
    PRESETS_BY_ID.put(EXT_ID_ADGUARD_CHROME, PRESET_ADGUARD);
    PRESETS_BY_ID.put(LEGACY_BROKEN_ADGUARD_ID, PRESET_ADGUARD);
    PRESETS_BY_ID.put(EXT_ID_BLOCKSITE_CHROME, PRESET_BLOCKSITE);
    PRESETS_BY_ID.put(LEGACY_BROKEN_BLOCKSITE_ID, PRESET_BLOCKSITE);
    PRESETS_BY_ID.put(EXT_ID_BLOCKSI_CHROME, PRESET_BLOCKSI);
    PRESETS_BY_ID.put(EXT_ID_PLUCKY_EDGE, PRESET_PLUCKY);
    PRESETS_BY_ID.put(LEGACY_PLUCKY_ID_1, PRESET_PLUCKY);
    PRESETS_BY_ID.put(LEGACY_PLUCKY_ID_2, PRESET_PLUCKY);
    PRESETS_BY_ID.put(LEGACY_PLUCKY_CHROME_ALIAS, PRESET_PLUCKY);

    LEGACY_BROKEN_IDS.put(LEGACY_PLUCKY_ID_1, PRESET_PLUCKY);
    LEGACY_BROKEN_IDS.put(LEGACY_PLUCKY_ID_2, PRESET_PLUCKY);
    LEGACY_BROKEN_IDS.put(LEGACY_BROKEN_ADGUARD_ID, PRESET_ADGUARD);
    LEGACY_BROKEN_IDS.put(LEGACY_BROKEN_BLOCKSITE_ID, PRESET_BLOCKSITE);
  }

  public static final class ParsedExtension {
    public final String extensionId;
    public final String updateUrl;
    public final String displayName;
    public final String forceListEntry;
    public final boolean mappedFromPreset;

    public ParsedExtension(
        String extensionId, String updateUrl, String displayName, boolean mappedFromPreset) {
      this.extensionId = extensionId;
      this.updateUrl = updateUrl;
      this.displayName = displayName;
      this.forceListEntry = extensionId + ";" + updateUrl;
      this.mappedFromPreset = mappedFromPreset;
    }
  }

  private BrowserExtensionHelper() {}

  public static boolean isValidChromiumExtensionId(String raw) {
    if (raw == null || raw.length() != 32) {
      return false;
    }
    for (int i = 0; i < 32; i++) {
      char c = raw.charAt(i);
      if (c < 'a' || c > 'p') {
        return false;
      }
    }
    return true;
  }

  /**
   * Rewrites legacy/broken extension IDs (Plucky typos, broken AdGuard/BlockSite IDs, and
   * BlockSite paired with the Edge Store URL) to their canonical Edge force-list entries. Returns
   * {@code raw} unchanged when no migration is needed.
   */
  public static String migrateLegacyExtensionRaw(String raw) {
    if (raw == null || raw.trim().isEmpty()) {
      return raw == null ? "" : raw;
    }
    String lowerRaw = raw.toLowerCase(Locale.US);
    boolean needsCheck =
        lowerRaw.contains(LEGACY_PLUCKY_ID_1)
            || lowerRaw.contains(LEGACY_PLUCKY_ID_2)
            || lowerRaw.contains(LEGACY_BROKEN_ADGUARD_ID)
            || lowerRaw.contains(LEGACY_BROKEN_BLOCKSITE_ID)
            || (lowerRaw.contains(EXT_ID_BLOCKSITE_CHROME)
                && lowerRaw.contains("edge.microsoft.com"));
    if (!needsCheck) {
      return raw;
    }

    LinkedHashSet<String> migrated = new LinkedHashSet<>();
    boolean changed = false;
    for (String part : raw.split("[\n,]")) {
      String trimmed = part.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      String[] split = trimmed.split(";", 2);
      String idLower = split[0].trim().toLowerCase(Locale.US);
      String urlLower = split.length > 1 ? split[1].trim().toLowerCase(Locale.US) : "";

      PresetSpec brokenPreset = LEGACY_BROKEN_IDS.get(idLower);
      if (brokenPreset != null) {
        migrated.add(brokenPreset.edgeId + ";" + brokenPreset.edgeUpdateUrl);
        changed = true;
      } else if (EXT_ID_BLOCKSITE_CHROME.equals(idLower)
          && urlLower.contains("edge.microsoft.com")) {
        migrated.add(PRESET_BLOCKSITE.edgeId + ";" + PRESET_BLOCKSITE.edgeUpdateUrl);
        changed = true;
      } else {
        migrated.add(trimmed);
      }
    }
    if (!changed) {
      return raw;
    }
    return joinLines(migrated);
  }

  /**
   * Parses a preset name, {@code id;update_url} pair, Chrome Web Store URL, Microsoft Edge Add-ons
   * URL, or bare 32-character Chromium extension ID into a canonical Edge force-list entry. Known
   * Chrome Store extensions are automatically mapped to their Edge Add-ons ID when applicable.
   */
  public static ParsedExtension parseForEdge(String rawInput, String fallbackUpdateUrl) {
    if (rawInput == null) {
      return null;
    }
    String trimmed = rawInput.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    String safeFallbackUrl =
        (fallbackUpdateUrl != null && !fallbackUpdateUrl.trim().isEmpty())
            ? fallbackUpdateUrl.trim()
            : EXT_STORE_URL_CHROME;
    String lower = trimmed.toLowerCase(Locale.US);

    // 1. Built-in preset name
    PresetSpec byName = PRESETS_BY_NAME.get(lower);
    if (byName != null) {
      return byName.toParsed();
    }

    boolean isHttpUrl = lower.startsWith("http://") || lower.startsWith("https://");

    // 2. id;update_url pair
    int semiIdx = trimmed.indexOf(';');
    if (semiIdx > 0 && !isHttpUrl) {
      String idLower = trimmed.substring(0, semiIdx).trim().toLowerCase(Locale.US);
      String url = trimmed.substring(semiIdx + 1).trim();
      if (!isValidChromiumExtensionId(idLower)) {
        return null;
      }
      PresetSpec preset = PRESETS_BY_ID.get(idLower);
      if (preset != null) {
        return preset.toParsed();
      }
      if (url.isEmpty()) {
        url = safeFallbackUrl;
      }
      if (url.contains(" ") || url.contains("\n") || url.contains("\r")) {
        return null;
      }
      return new ParsedExtension(idLower, url, null, false);
    }

    // 3. Chrome Web Store or Microsoft Edge Add-ons URL
    if (isHttpUrl) {
      return parseStoreUrl(trimmed);
    }

    // 4. Bare 32-char Chromium extension ID
    if (isValidChromiumExtensionId(lower)) {
      PresetSpec preset = PRESETS_BY_ID.get(lower);
      if (preset != null) {
        return preset.toParsed();
      }
      return new ParsedExtension(lower, safeFallbackUrl, null, false);
    }

    return null;
  }

  public static boolean isCuratedExtensionEntry(String entry) {
    String idLower = extractExtensionIdLower(entry);
    return idLower != null && PRESETS_BY_ID.containsKey(idLower);
  }

  public static String displayLabelForEntry(String entry) {
    String idLower = extractExtensionIdLower(entry);
    if (idLower == null) {
      return null;
    }
    PresetSpec preset = PRESETS_BY_ID.get(idLower);
    return preset != null ? preset.displayName : null;
  }

  public static String extractExtensionIdLower(String entry) {
    if (entry == null) {
      return null;
    }
    String trimmed = entry.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    int semi = trimmed.indexOf(';');
    String id = (semi >= 0 ? trimmed.substring(0, semi) : trimmed).trim().toLowerCase(Locale.US);
    return id.isEmpty() ? null : id;
  }

  private static ParsedExtension parseStoreUrl(String urlString) {
    URI uri;
    try {
      uri = new URI(urlString);
    } catch (Exception e) {
      return null;
    }
    String host = uri.getHost();
    if (host == null) {
      return null;
    }
    String hostLower = host.toLowerCase(Locale.US);
    String storeUpdateUrl;
    Set<String> ignoredSlugs;
    if ("chromewebstore.google.com".equals(hostLower) || "chrome.google.com".equals(hostLower)) {
      storeUpdateUrl = EXT_STORE_URL_CHROME;
      ignoredSlugs = CHROME_IGNORED_SLUGS;
    } else if ("microsoftedge.microsoft.com".equals(hostLower)) {
      storeUpdateUrl = EXT_STORE_URL_EDGE;
      ignoredSlugs = EDGE_IGNORED_SLUGS;
    } else {
      return null;
    }

    String rawPath = uri.getRawPath();
    if (rawPath == null || rawPath.isEmpty()) {
      return null;
    }
    String[] rawSegments = rawPath.split("/");
    int idIdx = -1;
    String foundId = null;
    for (int i = rawSegments.length - 1; i >= 0; i--) {
      String seg = rawSegments[i];
      if (seg == null || seg.isEmpty()) {
        continue;
      }
      String candidate = seg.toLowerCase(Locale.US);
      if (isValidChromiumExtensionId(candidate)) {
        idIdx = i;
        foundId = candidate;
        break;
      }
    }
    if (foundId == null) {
      return null;
    }

    PresetSpec preset = PRESETS_BY_ID.get(foundId);
    if (preset != null) {
      return preset.toParsed();
    }

    String displayName = null;
    for (int i = idIdx - 1; i >= 0; i--) {
      String seg = rawSegments[i];
      if (seg == null || seg.isEmpty()) {
        continue;
      }
      String segLower = seg.toLowerCase(Locale.US);
      if (ignoredSlugs.contains(segLower)) {
        continue;
      }
      displayName = formatSlugAsTitle(seg);
      break;
    }
    return new ParsedExtension(foundId, storeUpdateUrl, displayName, false);
  }

  private static String formatSlugAsTitle(String rawSlug) {
    String decoded;
    try {
      decoded = URLDecoder.decode(rawSlug, StandardCharsets.UTF_8.name());
    } catch (Exception e) {
      decoded = rawSlug;
    }
    String cleaned = decoded.replace('-', ' ').replace('_', ' ').trim();
    if (cleaned.isEmpty()) {
      return null;
    }
    StringBuilder sb = new StringBuilder(cleaned.length());
    boolean capitalizeNext = true;
    for (int i = 0; i < cleaned.length(); i++) {
      char c = cleaned.charAt(i);
      if (Character.isWhitespace(c)) {
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') {
          sb.append(' ');
        }
        capitalizeNext = true;
      } else if (capitalizeNext) {
        sb.append(Character.toUpperCase(c));
        capitalizeNext = false;
      } else {
        sb.append(Character.toLowerCase(c));
      }
    }
    return sb.toString().trim();
  }

  private static String joinLines(Iterable<String> lines) {
    StringBuilder sb = new StringBuilder();
    for (String line : lines) {
      if (sb.length() > 0) {
        sb.append('\n');
      }
      sb.append(line);
    }
    return sb.toString();
  }
}
