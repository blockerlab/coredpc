package com.afwsamples.testdpc.policy.selfcontrol;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.util.Log;
import com.afwsamples.testdpc.common.PackageInstallationUtils;
import java.io.BufferedReader;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Manages checking, downloading, and silently installing updates from GitLab Releases (with
 * fallback compatibility for explicit GitHub repository URLs).
 *
 * <p>Utilizes Device Owner privileges via PackageInstallationUtils to install updates in-place with
 * zero user friction or prompt dialogs.
 */
public class GitHubUpdateManager {
  private static final String TAG = "GitHubUpdateManager";

  public static final String KEY_GITHUB_REPO_SLUG = "self_control_github_repo_slug";
  public static final String KEY_AUTO_CHECK_UPDATES = "self_control_auto_check_updates";
  public static final String KEY_LAST_UPDATE_CHECK_TIME = "self_control_last_update_check_time";
  public static final int NOTIFICATION_ID_UPDATE_AVAILABLE = 10100;
  private static final int MAX_REDIRECTS = 8;
  private static final int MAX_RESPONSE_CHARS = 2 * 1024 * 1024;
  private static final long INSTALL_RESULT_TIMEOUT_SECONDS = 60L;

  private static final Set<String> ALLOWED_HOSTS =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "gitlab.com",
                  "github.com",
                  "api.github.com",
                  "objects.githubusercontent.com",
                  "release-assets.githubusercontent.com",
                  "codeload.github.com",
                  "cdn.gitlab-static.net",
                  "storage.googleapis.com",
                  "s3.amazonaws.com")));

  private static final ExecutorService UPDATE_EXECUTOR =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "CoreDPC-Updater");
            t.setDaemon(true);
            return t;
          });

  private static final AtomicBoolean sUpdateInProgress = new AtomicBoolean(false);
  private static final AtomicBoolean sDownloadInProgress = new AtomicBoolean(false);
  private static final Map<String, String> sApkUrlToSha256Url = new ConcurrentHashMap<>();
  private static final Map<String, Sha256SumsRef> sApkUrlToSha256Sums = new ConcurrentHashMap<>();

  static final String FDROID_MANAGED_UPDATES_ERROR =
      "In-app updates are disabled in the F-Droid / IzzyOnDroid build. Updates are managed by your F-Droid client.";

  static final class Sha256SumsRef {
    final String sha256SumsUrl;
    final String apkFileName;

    Sha256SumsRef(String sha256SumsUrl, String apkFileName) {
      this.sha256SumsUrl = sha256SumsUrl;
      this.apkFileName = apkFileName;
    }
  }

  static final class ReleaseAsset {
    final String name;
    final String url;
    final long sizeBytes;

    ReleaseAsset(String name, String url, long sizeBytes) {
      this.name = name != null ? name : "";
      this.url = url != null ? url : "";
      this.sizeBytes = sizeBytes;
    }
  }

  static final class SelectedAssets {
    final String apkName;
    final String apkUrl;
    final long sizeBytes;
    final String perFileSha256Url;
    final String sha256SumsUrl;

    SelectedAssets(
        String apkName,
        String apkUrl,
        long sizeBytes,
        String perFileSha256Url,
        String sha256SumsUrl) {
      this.apkName = apkName != null ? apkName : "";
      this.apkUrl = apkUrl;
      this.sizeBytes = sizeBytes;
      this.perFileSha256Url = perFileSha256Url;
      this.sha256SumsUrl = sha256SumsUrl;
    }
  }

  private static final Pattern APK_URL_IN_MARKDOWN =
      Pattern.compile(
          "((?:https://[^\\s)\\]\"'<>]+\\.apk[^\\s)\\]\"'<>]*)|(?:/uploads/[^\\s)\\]\"'<>]+\\.apk))",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern SHA256_URL_IN_MARKDOWN =
      Pattern.compile(
          "((?:https://[^\\s)\\]\"'<>]+\\.sha256[^\\s)\\]\"'<>]*)|(?:/uploads/[^\\s)\\]\"'<>]+\\.sha256))",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern SHA256_HEX_PATTERN = Pattern.compile("\\b([0-9a-fA-F]{64})\\b");

  private static volatile Handler sMainHandler;

  private static Handler getMainHandler() {
    if (sMainHandler == null) {
      synchronized (GitHubUpdateManager.class) {
        if (sMainHandler == null) {
          sMainHandler = new Handler(Looper.getMainLooper());
        }
      }
    }
    return sMainHandler;
  }

  private static boolean isEmpty(String s) {
    return s == null || s.isEmpty();
  }

  public static class ReleaseInfo {
    public final String tagName;
    public final String title;
    public final String changelog;
    public final String downloadUrl;
    public final long sizeBytes;
    public final boolean isNewer;
    public final String sha256Url;
    public final String sha256SumsUrl;
    public final String apkFileName;

    public ReleaseInfo(
        String tagName,
        String title,
        String changelog,
        String downloadUrl,
        long sizeBytes,
        boolean isNewer) {
      this(tagName, title, changelog, downloadUrl, sizeBytes, isNewer, null, null, null);
    }

    public ReleaseInfo(
        String tagName,
        String title,
        String changelog,
        String downloadUrl,
        long sizeBytes,
        boolean isNewer,
        String sha256Url) {
      this(tagName, title, changelog, downloadUrl, sizeBytes, isNewer, sha256Url, null, null);
    }

    public ReleaseInfo(
        String tagName,
        String title,
        String changelog,
        String downloadUrl,
        long sizeBytes,
        boolean isNewer,
        String sha256Url,
        String sha256SumsUrl,
        String apkFileName) {
      this.tagName = tagName;
      this.title = title;
      this.changelog = changelog;
      this.downloadUrl = downloadUrl;
      this.sizeBytes = sizeBytes;
      this.isNewer = isNewer;
      this.sha256Url = sha256Url;
      this.sha256SumsUrl = sha256SumsUrl;
      this.apkFileName = apkFileName;
    }
  }

  public interface CheckCallback {
    void onSuccess(ReleaseInfo release);
    void onError(String error);
  }

  public interface DownloadCallback {
    void onProgress(int percent, long downloadedBytes, long totalBytes);
    void onSuccess(File downloadedApk);
    void onError(String error);
  }

  public interface InstallCallback {
    void onSuccess();
    void onError(String error);
  }

  public static final String DEFAULT_REPO_SLUG = "blockerlab/coredpc";
  public static final String GITHUB_MIRROR_REPO_SLUG = "blockerlab/coredpc";

  static final class RepoEndpoint {
    final String slug;
    final String apiUrl;
    final String webBaseUrl;
    final boolean isGitHub;

    RepoEndpoint(String slug, String apiUrl, String webBaseUrl, boolean isGitHub) {
      this.slug = slug;
      this.apiUrl = apiUrl;
      this.webBaseUrl = webBaseUrl;
      this.isGitHub = isGitHub;
    }
  }

  public static String normalizeRepoSlug(String raw) {
    String cleaned = raw != null ? raw.trim() : "";
    if (cleaned.isEmpty()) {
      return DEFAULT_REPO_SLUG;
    }
    cleaned = cleaned.replaceAll("/+$", "");
    if (cleaned.endsWith(".git")) {
      cleaned = cleaned.substring(0, cleaned.length() - 4);
    }
    int dashIdx = cleaned.indexOf("/-/");
    if (dashIdx > 0) {
      cleaned = cleaned.substring(0, dashIdx);
    }
    cleaned = cleaned.replaceAll("^/+|/+$", "");
    if (cleaned.isEmpty()) {
      return DEFAULT_REPO_SLUG;
    }
    // Migrate legacy blockerguy/coredpc slug/URLs cleanly to blockerlab/coredpc.
    String lowerCleaned = cleaned.toLowerCase(Locale.ROOT);
    if (lowerCleaned.equals("blockerguy/coredpc")) {
      return DEFAULT_REPO_SLUG;
    }
    int legacyIdx = lowerCleaned.indexOf("gitlab.com/blockerguy/coredpc");
    if (legacyIdx >= 0) {
      int endIdx = legacyIdx + "gitlab.com/blockerguy/coredpc".length();
      cleaned = cleaned.substring(0, legacyIdx) + "gitlab.com/blockerlab/coredpc" + cleaned.substring(endIdx);
    }
    return cleaned;
  }

  static RepoEndpoint resolveRepoEndpoint(String rawInput) {
    String norm = normalizeRepoSlug(rawInput);
    String lower = norm.toLowerCase(Locale.ROOT);
    if (lower.contains("github.com/")) {
      String ghSlug = norm.substring(lower.indexOf("github.com/") + "github.com/".length());
      ghSlug = ghSlug.replaceAll("^/+|/+$", "");
      if (ghSlug.endsWith("/releases")) {
        ghSlug = ghSlug.substring(0, ghSlug.length() - "/releases".length());
      }
      if (isEmpty(ghSlug)) {
        return resolveRepoEndpoint(DEFAULT_REPO_SLUG);
      }
      return new RepoEndpoint(
          ghSlug,
          "https://api.github.com/repos/" + ghSlug + "/releases/latest",
          "https://github.com/" + ghSlug,
          true);
    }

    String baseHost = "https://gitlab.com";
    String pathSlug = norm;
    if (lower.startsWith("https://") || lower.startsWith("http://")) {
      try {
        URL u = new URL(norm);
        baseHost = "https://" + u.getAuthority();
        pathSlug = u.getPath() != null ? u.getPath().replaceAll("^/+|/+$", "") : "";
      } catch (Exception ignored) {
      }
    } else if (lower.startsWith("gitlab.com/")) {
      pathSlug = norm.substring("gitlab.com/".length()).replaceAll("^/+|/+$", "");
    }
    if (isEmpty(pathSlug)) {
      pathSlug = DEFAULT_REPO_SLUG;
    }
    String encodedSlug;
    try {
      encodedSlug = URLEncoder.encode(pathSlug, "UTF-8");
    } catch (Exception e) {
      encodedSlug = pathSlug.replace("/", "%2F");
    }
    String webBase = baseHost + "/" + pathSlug;
    String apiUrl = baseHost + "/api/v4/projects/" + encodedSlug + "/releases?per_page=5";
    return new RepoEndpoint(pathSlug, apiUrl, webBase, false);
  }

  /**
   * Returns the official GitHub release mirror endpoint when the configured slug points at the
   * default Blocker Lab GitLab repository; returns {@code null} for custom forks/mirrors.
   */
  public static RepoEndpoint resolveFallbackRepoEndpoint(String rawInput) {
    RepoEndpoint primary = resolveRepoEndpoint(rawInput);
    if (!primary.isGitHub && DEFAULT_REPO_SLUG.equalsIgnoreCase(primary.slug)) {
      return new RepoEndpoint(
          GITHUB_MIRROR_REPO_SLUG,
          "https://api.github.com/repos/" + GITHUB_MIRROR_REPO_SLUG + "/releases/latest",
          "https://github.com/" + GITHUB_MIRROR_REPO_SLUG,
          true);
    }
    return null;
  }

  private static String extractHost(String urlStr) {
    if (isEmpty(urlStr)) return null;
    try {
      String host = new URL(urlStr).getHost();
      return isEmpty(host) ? null : host.toLowerCase(Locale.ROOT);
    } catch (Exception ignored) {
      return null;
    }
  }

  public static String getRepoSlug(Context context) {
    String saved = SelfControlManager.getPrefs(context).getString(KEY_GITHUB_REPO_SLUG, "").trim();
    return normalizeRepoSlug(saved);
  }

  public static void setRepoSlugDirect(Context context, String slug) {
    String normalized = normalizeRepoSlug(slug);
    SelfControlManager.getPrefs(context)
        .edit()
        .putString(KEY_GITHUB_REPO_SLUG, normalized)
        .apply();
  }

  public static boolean isAutoCheckEnabled(Context context) {
    return SelfControlManager.getPrefs(context).getBoolean(KEY_AUTO_CHECK_UPDATES, true);
  }

  public static void setAutoCheckEnabledDirect(Context context, boolean enabled) {
    SelfControlManager.getPrefs(context).edit().putBoolean(KEY_AUTO_CHECK_UPDATES, enabled).apply();
  }

  public static String getCurrentVersionName(Context context) {
    try {
      PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
      return info.versionName != null ? info.versionName : "1.0.0";
    } catch (PackageManager.NameNotFoundException e) {
      return "1.0.0";
    }
  }

  public static int getCurrentVersionCode(Context context) {
    try {
      PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
      return info.versionCode;
    } catch (PackageManager.NameNotFoundException e) {
      return 1;
    }
  }

  /** Checks GitLab Releases API (or explicit GitHub URLs) for the latest release. */
  public static void checkForUpdate(Context context, CheckCallback callback) {
    if (context == null || !CoreDpcBuildConfig.isSelfUpdaterEnabled(context)) {
      postError(callback, FDROID_MANAGED_UPDATES_ERROR);
      return;
    }
    checkForReleaseInternal(
        context,
        CoreDpcBuildConfig.getBuildFlavor(context),
        false,
        getCurrentVersionName(context),
        callback);
  }

  /**
   * Legacy Bridge-only helper: fetches the latest {@code com.blockerlab.coredpc} release asset
   * ({@code *-direct.apk} or {@code *-fdroid.apk}) for guided Transfer Ownership migration.
   */
  public static void checkForMigrationRelease(
      Context context, boolean preferFdroidTarget, CheckCallback callback) {
    if (context == null
        || !CoreDpcBuildConfig.isSelfUpdaterEnabled(context)
        || !CoreDpcBuildConfig.isLegacyBridge(context)) {
      postError(callback, "Migration release download is only available on the Legacy Bridge.");
      return;
    }
    checkForReleaseInternal(
        context, CoreDpcBuildConfig.FLAVOR_LEGACY_BRIDGE, preferFdroidTarget, "0.0.0", callback);
  }

  private static void checkForReleaseInternal(
      Context context,
      String flavor,
      boolean preferFdroidForMigration,
      String baselineVersionForComparison,
      CheckCallback callback) {
    String slug = getRepoSlug(context);
    if (isEmpty(slug)) {
      callback.onError("GitLab repository source is not configured.");
      return;
    }
    final Context appContext = context.getApplicationContext();
    final RepoEndpoint primaryEndpoint = resolveRepoEndpoint(slug);
    final RepoEndpoint fallbackEndpoint = resolveFallbackRepoEndpoint(slug);

    UPDATE_EXECUTOR.execute(
        () -> {
          java.util.List<RepoEndpoint> endpoints = new java.util.ArrayList<>();
          endpoints.add(primaryEndpoint);
          if (fallbackEndpoint != null) {
            endpoints.add(fallbackEndpoint);
          }

          String lastError = null;
          for (int i = 0; i < endpoints.size(); i++) {
            RepoEndpoint endpoint = endpoints.get(i);
            String allowedCustomHost = extractHost(endpoint.webBaseUrl);
            HttpURLConnection conn = null;
            try {
              Map<String, String> headers = new java.util.HashMap<>();
              headers.put(
                  "Accept",
                  endpoint.isGitHub ? "application/vnd.github.v3+json" : "application/json");
              conn = openConnectionWithRedirects(endpoint.apiUrl, headers, allowedCustomHost);

              int code = conn.getResponseCode();
              String rateLimitMsg =
                  buildRateLimitErrorIfApplicable(
                      conn, code, endpoint.isGitHub ? "GitHub" : "GitLab");
              if (rateLimitMsg != null) {
                lastError = rateLimitMsg;
                continue;
              }
              if (code == 404 || code == 401 || code == 403) {
                lastError =
                    "Repository '"
                        + endpoint.slug
                        + "' was not accessible (HTTP "
                        + code
                        + "). Make sure the project is Public and has Releases enabled.";
                continue;
              } else if (code != 200) {
                lastError =
                    (endpoint.isGitHub ? "GitHub" : "GitLab")
                        + " API returned HTTP "
                        + code
                        + ": "
                        + conn.getResponseMessage();
                continue;
              }

              String jsonStr = readStreamToString(conn.getInputStream());
              ReleaseInfo info =
                  parseReleaseJsonForFlavor(
                      jsonStr,
                      endpoint.webBaseUrl,
                      baselineVersionForComparison,
                      flavor,
                      preferFdroidForMigration);

              SelfControlManager.getPrefs(appContext)
                  .edit()
                  .putLong(KEY_LAST_UPDATE_CHECK_TIME, System.currentTimeMillis())
                  .apply();

              getMainHandler().post(() -> callback.onSuccess(info));
              return;
            } catch (Exception e) {
              Log.w(TAG, "Update check failed on " + endpoint.apiUrl + ": " + e.getMessage());
              lastError = "Update check failed: " + e.getMessage();
            } finally {
              if (conn != null) {
                conn.disconnect();
              }
            }
          }
          postError(callback, lastError != null ? lastError : "Update check failed.");
        });
  }

  private static String buildRateLimitErrorIfApplicable(
      HttpURLConnection conn, int code, String provider) {
    if (code == 429) {
      String retryAfter = conn.getHeaderField("Retry-After");
      return provider
          + " API rate limit exceeded (HTTP 429)."
          + (!isEmpty(retryAfter) ? " Retry after " + retryAfter + "s." : " Please try again later.");
    }
    if (code == 403 && "0".equals(conn.getHeaderField("X-RateLimit-Remaining"))) {
      return provider
          + " API rate limit exceeded (HTTP 403, X-RateLimit-Remaining: 0). Please try again later.";
    }
    return null;
  }

  static ReleaseInfo parseReleaseJson(String jsonStr, String webBaseUrl, String currentVer)
      throws JSONException, IOException {
    return parseReleaseJsonForFlavor(
        jsonStr, webBaseUrl, currentVer, CoreDpcBuildConfig.FLAVOR_DIRECT, false);
  }

  static ReleaseInfo parseReleaseJsonForFlavor(
      String jsonStr,
      String webBaseUrl,
      String currentVer,
      String flavor,
      boolean preferFdroidForMigration)
      throws JSONException, IOException {
    String trimmed = jsonStr != null ? jsonStr.trim() : "";
    if (trimmed.isEmpty()) {
      throw new IOException("Empty response from release server.");
    }
    if (trimmed.startsWith("[")) {
      JSONArray arr = new JSONArray(trimmed);
      if (arr.length() == 0) {
        throw new IOException("No releases have been published in this repository yet.");
      }
      // Prefer the newest non-draft, non-prerelease release that carries a matching APK link.
      ReleaseInfo firstParsed = null;
      for (int i = 0; i < arr.length(); i++) {
        JSONObject item = arr.optJSONObject(i);
        if (item == null) continue;
        ReleaseInfo parsed =
            parseSingleReleaseObject(
                item, webBaseUrl, currentVer, flavor, preferFdroidForMigration, false);
        if (parsed != null) {
          if (firstParsed == null) {
            firstParsed = parsed;
          }
          if (!isEmpty(parsed.downloadUrl)) {
            return parsed;
          }
        }
      }
      if (firstParsed != null && isEmpty(firstParsed.downloadUrl)) {
        throw new IOException(
            "Latest release ("
                + firstParsed.tagName
                + ") does not contain a matching .apk asset for flavor '"
                + flavor
                + "'.");
      }
      throw new IOException("No valid stable release entries found in repository.");
    }
    return parseSingleReleaseObject(
        new JSONObject(trimmed), webBaseUrl, currentVer, flavor, preferFdroidForMigration, true);
  }

  private static String inferAssetNameFromUrl(String url) {
    if (isEmpty(url)) {
      return "";
    }
    String clean = url;
    int q = clean.indexOf('?');
    if (q >= 0) clean = clean.substring(0, q);
    int h = clean.indexOf('#');
    if (h >= 0) clean = clean.substring(0, h);
    int slash = clean.lastIndexOf('/');
    return slash >= 0 ? clean.substring(slash + 1) : clean;
  }

  private static ReleaseInfo parseSingleReleaseObject(
      JSONObject obj,
      String webBaseUrl,
      String currentVer,
      String flavor,
      boolean preferFdroidForMigration,
      boolean requireApk)
      throws IOException {
    if (obj.optBoolean("draft", false)
        || obj.optBoolean("prerelease", false)
        || obj.optBoolean("upcoming_release", false)) {
      if (requireApk) {
        throw new IOException("Latest release is a draft or pre-release.");
      }
      return null;
    }

    String tagName = obj.optString("tag_name", "").trim();
    String title = obj.optString("name", tagName).trim();
    if (title.isEmpty()) {
      title = tagName;
    }
    String body =
        obj.has("description") ? obj.optString("description", "") : obj.optString("body", "");

    java.util.List<ReleaseAsset> collectedAssets = new java.util.ArrayList<>();

    // 1. GitLab assets.links[]
    JSONObject assetsObj = obj.optJSONObject("assets");
    if (assetsObj != null) {
      JSONArray links = assetsObj.optJSONArray("links");
      if (links != null) {
        for (int i = 0; i < links.length(); i++) {
          JSONObject link = links.optJSONObject(i);
          if (link == null) continue;
          String name = link.optString("name", "").trim();
          String direct = link.optString("direct_asset_url", "").trim();
          String url = !direct.isEmpty() ? direct : link.optString("url", "").trim();
          String resolved = resolveUrl(url, webBaseUrl);
          if (!isEmpty(resolved)) {
            if (isEmpty(name)) {
              name = inferAssetNameFromUrl(resolved);
            }
            collectedAssets.add(new ReleaseAsset(name, resolved, 0L));
          }
        }
      }
    }

    // 2. GitHub assets[]
    JSONArray assets = obj.optJSONArray("assets");
    if (assets != null) {
      for (int i = 0; i < assets.length(); i++) {
        JSONObject asset = assets.optJSONObject(i);
        if (asset == null) continue;
        String name = asset.optString("name", "").trim();
        String resolved = resolveUrl(asset.optString("browser_download_url", null), webBaseUrl);
        if (!isEmpty(resolved)) {
          if (isEmpty(name)) {
            name = inferAssetNameFromUrl(resolved);
          }
          collectedAssets.add(new ReleaseAsset(name, resolved, asset.optLong("size", 0)));
        }
      }
    }

    // 3. Fallback: GitLab Release markdown description /uploads/.../*.apk or direct https APK URL
    if (collectedAssets.isEmpty() && !isEmpty(body)) {
      Matcher m = APK_URL_IN_MARKDOWN.matcher(body);
      while (m.find()) {
        String resolved = resolveUrl(m.group(1), webBaseUrl);
        if (!isEmpty(resolved)) {
          collectedAssets.add(new ReleaseAsset(inferAssetNameFromUrl(resolved), resolved, 0L));
        }
      }
      Matcher shaM = SHA256_URL_IN_MARKDOWN.matcher(body);
      while (shaM.find()) {
        String resolved = resolveUrl(shaM.group(1), webBaseUrl);
        if (!isEmpty(resolved)) {
          collectedAssets.add(new ReleaseAsset(inferAssetNameFromUrl(resolved), resolved, 0L));
        }
      }
    }

    SelectedAssets selected =
        selectAssetsForFlavor(collectedAssets, flavor, preferFdroidForMigration);

    if (requireApk && isEmpty(selected.apkUrl)) {
      throw new IOException(
          "Latest release ("
              + tagName
              + ") does not contain a matching .apk asset for flavor '"
              + flavor
              + "'.");
    }

    if (!isEmpty(selected.apkUrl) && !isEmpty(selected.perFileSha256Url)) {
      if (sApkUrlToSha256Url.size() > 32) {
        sApkUrlToSha256Url.clear();
      }
      sApkUrlToSha256Url.put(selected.apkUrl, selected.perFileSha256Url);
    }
    if (!isEmpty(selected.apkUrl)
        && !isEmpty(selected.sha256SumsUrl)
        && !isEmpty(selected.apkName)) {
      if (sApkUrlToSha256Sums.size() > 32) {
        sApkUrlToSha256Sums.clear();
      }
      sApkUrlToSha256Sums.put(
          selected.apkUrl, new Sha256SumsRef(selected.sha256SumsUrl, selected.apkName));
    }

    boolean newer = isVersionNewer(currentVer, tagName);
    return new ReleaseInfo(
        tagName,
        title,
        body,
        selected.apkUrl,
        selected.sizeBytes,
        newer,
        selected.perFileSha256Url,
        selected.sha256SumsUrl,
        selected.apkName);
  }

  static SelectedAssets selectAssetsForFlavor(
      java.util.List<ReleaseAsset> assets, String flavor, boolean preferFdroidForMigration) {
    if (assets == null || assets.isEmpty()) {
      return new SelectedAssets("", null, 0L, null, null);
    }
    java.util.List<ReleaseAsset> apkAssets = new java.util.ArrayList<>();
    java.util.List<ReleaseAsset> sha256Assets = new java.util.ArrayList<>();
    String sha256SumsUrl = null;

    for (ReleaseAsset asset : assets) {
      if (asset == null || isEmpty(asset.url)) continue;
      String name = !isEmpty(asset.name) ? asset.name : inferAssetNameFromUrl(asset.url);
      String lowerName = name.toLowerCase(Locale.ROOT);
      String lowerUrl = asset.url.toLowerCase(Locale.ROOT);
      if (isApkLink(name, asset.url)) {
        apkAssets.add(new ReleaseAsset(name, asset.url, asset.sizeBytes));
      } else if ("sha256sums.txt".equals(lowerName)
          || lowerUrl.matches(".*/sha256sums\\.txt(\\?.*|#.*)?$")) {
        if (isEmpty(sha256SumsUrl)) {
          sha256SumsUrl = asset.url;
        }
      } else if (isSha256Link(name, asset.url)) {
        sha256Assets.add(new ReleaseAsset(name, asset.url, asset.sizeBytes));
      }
    }

    ReleaseAsset chosenApk = null;
    if (CoreDpcBuildConfig.FLAVOR_LEGACY_BRIDGE.equals(flavor)) {
      // Migration picks the new com.blockerlab.coredpc APK (-direct or -fdroid), never legacy TestDPC-Policy-Release.
      for (ReleaseAsset a : apkAssets) {
        String low = a.name.toLowerCase(Locale.ROOT);
        boolean wantsFdroid = preferFdroidForMigration && low.contains("-fdroid.apk");
        boolean wantsDirect = !preferFdroidForMigration && low.contains("-direct.apk");
        if (wantsFdroid || wantsDirect) {
          chosenApk = a;
          break;
        }
      }
      if (chosenApk == null) {
        for (ReleaseAsset a : apkAssets) {
          String low = a.name.toLowerCase(Locale.ROOT);
          if (low.startsWith("coredpc") && !low.contains("testdpc-policy-release")) {
            chosenApk = a;
            break;
          }
        }
      }
    } else if (CoreDpcBuildConfig.FLAVOR_FDROID.equals(flavor)) {
      for (ReleaseAsset a : apkAssets) {
        if (a.name.toLowerCase(Locale.ROOT).contains("-fdroid.apk")) {
          chosenApk = a;
          break;
        }
      }
    } else {
      // FLAVOR_DIRECT (default): strictly prefer CoreDPC-*-direct.apk, or plain CoreDPC-*.apk when
      // paired with legacy TestDPC-Policy-Release.apk; skip *-fdroid.apk and skip
      // TestDPC-Policy-Release.apk whenever any CoreDPC APK exists, while preserving compatibility
      // with single-APK generic/custom test repos (e.g. TestDPC.apk or TestDPC-Policy-Release.apk).
      for (ReleaseAsset a : apkAssets) {
        if (a.name.toLowerCase(Locale.ROOT).contains("-direct.apk")) {
          chosenApk = a;
          break;
        }
      }
      if (chosenApk == null) {
        boolean hasCoreDpcOrMultiFlavorApk = false;
        for (ReleaseAsset a : apkAssets) {
          String low = a.name.toLowerCase(Locale.ROOT);
          if (low.contains("-fdroid.apk")
              || low.contains("-direct.apk")
              || (low.startsWith("coredpc") && low.endsWith(".apk"))) {
            hasCoreDpcOrMultiFlavorApk = true;
            break;
          }
        }
        for (ReleaseAsset a : apkAssets) {
          String low = a.name.toLowerCase(Locale.ROOT);
          if (low.contains("-fdroid.apk")) {
            continue;
          }
          if (hasCoreDpcOrMultiFlavorApk && "testdpc-policy-release.apk".equals(low)) {
            continue;
          }
          if (chosenApk == null
              || isPreferredReleaseApkName(a.name)
              || isPreferredReleaseApkName(a.url)) {
            chosenApk = a;
          }
        }
      }
    }

    if (chosenApk == null) {
      return new SelectedAssets("", null, 0L, null, sha256SumsUrl);
    }

    // Pair per-file .sha256 only if its name matches <chosenApk>.sha256 (or no SHA256SUMS.txt exists
    // and there is an unnamed/single generic .sha256 that doesn't belong to another APK).
    String matchedPerFileSha256 = null;
    String expectedShaName = (chosenApk.name + ".sha256").toLowerCase(Locale.ROOT);
    for (ReleaseAsset sha : sha256Assets) {
      if (sha.name.toLowerCase(Locale.ROOT).equals(expectedShaName)) {
        matchedPerFileSha256 = sha.url;
        break;
      }
    }
    if (matchedPerFileSha256 == null && isEmpty(sha256SumsUrl) && sha256Assets.size() == 1) {
      String onlyShaName = sha256Assets.get(0).name.toLowerCase(Locale.ROOT);
      boolean belongsToOtherApk = false;
      for (ReleaseAsset other : apkAssets) {
        if (!other.name.equalsIgnoreCase(chosenApk.name)
            && onlyShaName.equals((other.name + ".sha256").toLowerCase(Locale.ROOT))) {
          belongsToOtherApk = true;
          break;
        }
      }
      if (!belongsToOtherApk) {
        matchedPerFileSha256 = sha256Assets.get(0).url;
      }
    }

    return new SelectedAssets(
        chosenApk.name, chosenApk.url, chosenApk.sizeBytes, matchedPerFileSha256, sha256SumsUrl);
  }

  /**
   * Simulates legacy v9.0.17–v9.0.20 asset selection logic for regression testing: picks the LAST
   * matching .apk link in GitLab assets.links[] and FIRST .sha256 link, ignoring SHA256SUMS.txt.
   */
  static SelectedAssets simulateLegacyV9020AssetSelection(
      String gitlabReleaseArrayJson, String webBaseUrl) throws JSONException, IOException {
    JSONArray arr = new JSONArray(gitlabReleaseArrayJson);
    JSONObject obj = arr.getJSONObject(0);
    JSONArray links = obj.getJSONObject("assets").getJSONArray("links");
    String apkDownloadUrl = null;
    String apkName = "";
    String sha256Url = null;
    for (int i = 0; i < links.length(); i++) {
      JSONObject link = links.optJSONObject(i);
      if (link == null) continue;
      String name = link.optString("name", "");
      String direct = link.optString("direct_asset_url", "").trim();
      String url = !direct.isEmpty() ? direct : link.optString("url", "").trim();
      if (isApkLink(name, url)) {
        String resolved = resolveUrl(url, webBaseUrl);
        if (!isEmpty(resolved)
            && (isEmpty(apkDownloadUrl)
                || isPreferredReleaseApkName(name)
                || isPreferredReleaseApkName(resolved))) {
          apkDownloadUrl = resolved;
          apkName = name;
        }
      } else if (isSha256Link(name, url)) {
        String resolved = resolveUrl(url, webBaseUrl);
        if (!isEmpty(resolved) && isEmpty(sha256Url)) {
          sha256Url = resolved;
        }
      }
    }
    return new SelectedAssets(apkName, apkDownloadUrl, 0L, sha256Url, null);
  }

  static Map<String, String> parseSha256SumsMap(String body) {
    Map<String, String> map = new java.util.HashMap<>();
    if (isEmpty(body)) {
      return map;
    }
    String[] lines = body.split("\\r?\\n");
    for (String rawLine : lines) {
      String line = rawLine.trim();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      int spaceIdx = -1;
      for (int i = 0; i < line.length(); i++) {
        if (Character.isWhitespace(line.charAt(i))) {
          spaceIdx = i;
          break;
        }
      }
      if (spaceIdx != 64) {
        continue;
      }
      String hex = line.substring(0, 64).toLowerCase(Locale.ROOT);
      if (!SHA256_HEX_PATTERN.matcher(hex).matches()) {
        continue;
      }
      String rest = line.substring(spaceIdx).trim();
      if (rest.startsWith("*")) {
        rest = rest.substring(1).trim();
      }
      if (!rest.isEmpty()) {
        int slash = rest.lastIndexOf('/');
        String baseName = slash >= 0 ? rest.substring(slash + 1) : rest;
        map.put(baseName.toLowerCase(Locale.ROOT), hex);
      }
    }
    return map;
  }

  private static boolean isApkLink(String name, String url) {
    String lowerName = name != null ? name.toLowerCase(Locale.ROOT) : "";
    String lowerUrl = url != null ? url.toLowerCase(Locale.ROOT) : "";
    return lowerName.endsWith(".apk") || lowerUrl.matches(".*\\.apk(\\?.*|#.*)?$");
  }

  private static boolean isSha256Link(String name, String url) {
    String lowerName = name != null ? name.toLowerCase(Locale.ROOT) : "";
    String lowerUrl = url != null ? url.toLowerCase(Locale.ROOT) : "";
    return lowerName.endsWith(".sha256") || lowerUrl.matches(".*\\.sha256(\\?.*|#.*)?$");
  }

  private static boolean isPreferredReleaseApkName(String value) {
    if (value == null) return false;
    String lower = value.toLowerCase(Locale.ROOT);
    return lower.contains("release") || lower.contains("coredpc") || lower.contains("testdpc");
  }

  private static String resolveUrl(String rawUrl, String webBaseUrl) {
    if (rawUrl == null) return null;
    String trimmed = rawUrl.trim();
    if (trimmed.isEmpty()) return null;
    if (trimmed.toLowerCase(Locale.ROOT).startsWith("https://")) {
      return trimmed;
    }
    if (trimmed.toLowerCase(Locale.ROOT).startsWith("http://")) {
      return null;
    }
    if (trimmed.startsWith("/")
        && !isEmpty(webBaseUrl)
        && webBaseUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
      String base = webBaseUrl.replaceAll("/+$", "");
      return base + trimmed;
    }
    return null;
  }

  /** Downloads the APK file to temporary app cache and reports progress. */
  public static void downloadUpdate(
      Context context, String downloadUrl, DownloadCallback callback) {
    if (context == null || !CoreDpcBuildConfig.isSelfUpdaterEnabled(context)) {
      getMainHandler().post(() -> callback.onError(FDROID_MANAGED_UPDATES_ERROR));
      return;
    }
    Sha256SumsRef sumsRef = sApkUrlToSha256Sums.get(downloadUrl);
    downloadUpdateInternal(
        context,
        downloadUrl,
        sApkUrlToSha256Url.get(downloadUrl),
        sumsRef != null ? sumsRef.sha256SumsUrl : null,
        sumsRef != null ? sumsRef.apkFileName : inferAssetNameFromUrl(downloadUrl),
        callback);
  }

  /** Downloads the APK file to temporary app cache, verifies SHA-256 asset or SHA256SUMS.txt, and reports progress. */
  public static void downloadUpdate(
      Context context, ReleaseInfo release, DownloadCallback callback) {
    if (context == null || !CoreDpcBuildConfig.isSelfUpdaterEnabled(context)) {
      getMainHandler().post(() -> callback.onError(FDROID_MANAGED_UPDATES_ERROR));
      return;
    }
    if (release == null || isEmpty(release.downloadUrl)) {
      getMainHandler().post(() -> callback.onError("Download URL is missing."));
      return;
    }
    String shaUrl = !isEmpty(release.sha256Url) ? release.sha256Url : sApkUrlToSha256Url.get(release.downloadUrl);
    Sha256SumsRef cachedSums = sApkUrlToSha256Sums.get(release.downloadUrl);
    String sumsUrl =
        !isEmpty(release.sha256SumsUrl)
            ? release.sha256SumsUrl
            : (cachedSums != null ? cachedSums.sha256SumsUrl : null);
    String apkFileName =
        !isEmpty(release.apkFileName)
            ? release.apkFileName
            : (cachedSums != null
                ? cachedSums.apkFileName
                : inferAssetNameFromUrl(release.downloadUrl));
    downloadUpdateInternal(context, release.downloadUrl, shaUrl, sumsUrl, apkFileName, callback);
  }

  /** Legacy Bridge-only: downloads {@code com.blockerlab.coredpc} APK verified against SHA256SUMS.txt. */
  public static void downloadUpdateForMigration(
      Context context, ReleaseInfo release, DownloadCallback callback) {
    if (context == null
        || !CoreDpcBuildConfig.isSelfUpdaterEnabled(context)
        || !CoreDpcBuildConfig.isLegacyBridge(context)) {
      getMainHandler()
          .post(() -> callback.onError("Migration download is only allowed on Legacy Bridge."));
      return;
    }
    downloadUpdate(context, release, callback);
  }

  private static void downloadUpdateInternal(
      Context context,
      String downloadUrl,
      String sha256Url,
      String sha256SumsUrl,
      String apkFileName,
      DownloadCallback callback) {
    if (!sDownloadInProgress.compareAndSet(false, true)) {
      getMainHandler().post(() -> callback.onError("An update download is already in progress."));
      return;
    }
    final Context appContext = context.getApplicationContext();
    final RepoEndpoint endpoint = resolveRepoEndpoint(getRepoSlug(appContext));
    final String allowedCustomHost = extractHost(endpoint.webBaseUrl);

    UPDATE_EXECUTOR.execute(
        () -> {
          HttpURLConnection conn = null;
          InputStream in = null;
          FileOutputStream out = null;
          File tempApk = new File(appContext.getCacheDir(), "TestDPC_Update_Pending.apk");
          boolean success = false;
          try {
            if (tempApk.exists()) {
              tempApk.delete();
            }
            conn = openConnectionWithRedirects(downloadUrl, null, allowedCustomHost);
            int code = conn.getResponseCode();
            String rateLimitMsg = buildRateLimitErrorIfApplicable(conn, code, "Release host");
            if (rateLimitMsg != null) {
              throw new IOException(rateLimitMsg);
            }
            if (code != 200) {
              throw new IOException(
                  "HTTP " + code + " downloading APK: " + conn.getResponseMessage());
            }

            long totalBytes = conn.getContentLengthLong();
            in = conn.getInputStream();
            out = new FileOutputStream(tempApk);

            boolean verifyDigest = !isEmpty(sha256Url) || !isEmpty(sha256SumsUrl);
            MessageDigest sha256Digest =
                verifyDigest ? MessageDigest.getInstance("SHA-256") : null;
            byte[] buffer = new byte[32768];
            long downloaded = 0;
            int bytesRead;
            int lastPercent = -1;

            while ((bytesRead = in.read(buffer)) != -1) {
              out.write(buffer, 0, bytesRead);
              if (sha256Digest != null) {
                sha256Digest.update(buffer, 0, bytesRead);
              }
              downloaded += bytesRead;
              if (totalBytes > 0) {
                int percent = (int) ((downloaded * 100) / totalBytes);
                if (percent != lastPercent) {
                  lastPercent = percent;
                  long finalDownloaded = downloaded;
                  getMainHandler()
                      .post(() -> callback.onProgress(percent, finalDownloaded, totalBytes));
                }
              }
            }
            out.flush();
            closeQuietly(out);
            out = null;

            if (sha256Digest != null) {
              String expectedHex = null;
              if (!isEmpty(sha256Url)) {
                expectedHex = fetchExpectedSha256(sha256Url, allowedCustomHost);
              }
              if (isEmpty(expectedHex) && !isEmpty(sha256SumsUrl)) {
                expectedHex =
                    fetchExpectedSha256FromSums(sha256SumsUrl, apkFileName, allowedCustomHost);
              }
              if (isEmpty(expectedHex)) {
                throw new IOException(
                    "Could not resolve expected SHA-256 digest for " + apkFileName + ".");
              }
              String actualHex = bytesToHex(sha256Digest.digest());
              if (!expectedHex.equalsIgnoreCase(actualHex)) {
                throw new IOException(
                    "SHA-256 checksum mismatch for downloaded APK (expected "
                        + expectedHex
                        + ", got "
                        + actualHex
                        + ").");
              }
            }

            success = true;
            getMainHandler().post(() -> callback.onSuccess(tempApk));
          } catch (Exception e) {
            Log.e(TAG, "Download failed", e);
            if (!success && tempApk.exists()) {
              tempApk.delete();
            }
            getMainHandler().post(() -> callback.onError("Download failed: " + e.getMessage()));
          } finally {
            closeQuietly(in);
            closeQuietly(out);
            if (conn != null) {
              conn.disconnect();
            }
            sDownloadInProgress.set(false);
          }
        });
  }

  private static String fetchExpectedSha256FromSums(
      String sha256SumsUrl, String apkFileName, String allowedCustomHost) throws IOException {
    HttpURLConnection conn = null;
    try {
      conn = openConnectionWithRedirects(sha256SumsUrl, null, allowedCustomHost);
      int code = conn.getResponseCode();
      if (code != 200) {
        throw new IOException("HTTP " + code + " fetching SHA256SUMS.txt asset.");
      }
      String body = readStreamToString(conn.getInputStream());
      Map<String, String> sums = parseSha256SumsMap(body);
      String key = apkFileName != null ? apkFileName.toLowerCase(Locale.ROOT) : "";
      String digest = sums.get(key);
      if (isEmpty(digest)) {
        throw new IOException("SHA256SUMS.txt did not contain an entry for '" + apkFileName + "'.");
      }
      return digest;
    } finally {
      if (conn != null) {
        conn.disconnect();
      }
    }
  }

  private static String fetchExpectedSha256(String sha256Url, String allowedCustomHost)
      throws IOException {
    HttpURLConnection conn = null;
    try {
      conn = openConnectionWithRedirects(sha256Url, null, allowedCustomHost);
      int code = conn.getResponseCode();
      if (code != 200) {
        throw new IOException("HTTP " + code + " fetching .sha256 checksum asset.");
      }
      String body = readStreamToString(conn.getInputStream());
      Matcher m = SHA256_HEX_PATTERN.matcher(body);
      if (!m.find()) {
        throw new IOException("Release .sha256 asset did not contain a valid 64-hex SHA-256 digest.");
      }
      return m.group(1).toLowerCase(Locale.ROOT);
    } finally {
      if (conn != null) {
        conn.disconnect();
      }
    }
  }

  /**
   * Installs the downloaded APK silently using Device Owner PackageInstaller Session after
   * verifying package identity, version monotonicity, and signing certificate match.
   */
  public static void installUpdateSilently(
      Context context, File apkFile, InstallCallback callback) {
    if (context == null || !CoreDpcBuildConfig.isSelfUpdaterEnabled(context)) {
      getMainHandler().post(() -> callback.onError(FDROID_MANAGED_UPDATES_ERROR));
      return;
    }
    installVerifiedApkInternal(context, apkFile, context.getPackageName(), false, callback);
  }

  /**
   * Legacy Bridge-only: silently installs {@code com.blockerlab.coredpc} alongside {@code
   * com.afwsamples.testdpc} via Device Owner PackageInstaller after verifying exact signing
   * certificate match with the running Legacy Bridge.
   */
  public static void installNewPackageForMigration(
      Context context, File apkFile, InstallCallback callback) {
    if (context == null
        || !CoreDpcBuildConfig.isSelfUpdaterEnabled(context)
        || !CoreDpcBuildConfig.isLegacyBridge(context)) {
      getMainHandler()
          .post(() -> callback.onError("Cross-package migration install requires Legacy Bridge."));
      return;
    }
    installVerifiedApkInternal(
        context, apkFile, CoreDpcBuildConfig.TARGET_PACKAGE_NAME, true, callback);
  }

  private static void installVerifiedApkInternal(
      Context context,
      File apkFile,
      String expectedTargetPkg,
      boolean crossPackageMigration,
      InstallCallback callback) {
    final Context appContext = context.getApplicationContext();
    UPDATE_EXECUTOR.execute(
        () -> {
          FileInputStream in = null;
          BroadcastReceiver installReceiver = null;
          try {
            verifyDownloadedApk(appContext, apkFile, expectedTargetPkg, crossPackageMigration);

            final CountDownLatch resultLatch = new CountDownLatch(1);
            final AtomicInteger expectedSessionId = new AtomicInteger(-1);
            final AtomicInteger resultStatus = new AtomicInteger(Integer.MIN_VALUE);
            final AtomicReference<String> resultMessage = new AtomicReference<>();

            installReceiver =
                new BroadcastReceiver() {
                  @Override
                  public void onReceive(Context c, Intent intent) {
                    if (!PackageInstallationUtils.ACTION_INSTALL_COMPLETE.equals(
                        intent.getAction())) {
                      return;
                    }
                    int sid = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
                    int expected = expectedSessionId.get();
                    if (expected != -1 && sid != -1 && sid != expected) {
                      return;
                    }
                    int status =
                        intent.getIntExtra(
                            PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                    String statusMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                    resultStatus.set(status);
                    resultMessage.set(statusMsg);
                    resultLatch.countDown();
                  }
                };

            IntentFilter filter = new IntentFilter(PackageInstallationUtils.ACTION_INSTALL_COMPLETE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
              appContext.registerReceiver(installReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
              appContext.registerReceiver(installReceiver, filter);
            }

            in = new FileInputStream(apkFile);
            PackageInstallationUtils.installPackageReturningSessionId(
                appContext, in, expectedTargetPkg, expectedSessionId);

            boolean completed =
                resultLatch.await(INSTALL_RESULT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!completed) {
              getMainHandler()
                  .post(
                      () ->
                          callback.onError(
                              "Timed out waiting for PackageInstaller result after "
                                  + INSTALL_RESULT_TIMEOUT_SECONDS
                                  + "s."));
              return;
            }

            int status = resultStatus.get();
            if (status == PackageInstaller.STATUS_SUCCESS) {
              getMainHandler().post(callback::onSuccess);
            } else {
              String detail = resultMessage.get();
              String errMsg =
                  "PackageInstaller failed (status="
                      + status
                      + ")"
                      + (!isEmpty(detail) ? ": " + detail : ".");
              getMainHandler().post(() -> callback.onError(errMsg));
            }
          } catch (Exception e) {
            Log.e(TAG, "Silent install failed", e);
            getMainHandler()
                .post(() -> callback.onError("Silent install failed: " + e.getMessage()));
          } finally {
            if (installReceiver != null) {
              try {
                appContext.unregisterReceiver(installReceiver);
              } catch (IllegalArgumentException ignored) {
              }
            }
            closeQuietly(in);
            if (apkFile != null && apkFile.exists()) {
              apkFile.delete();
            }
          }
        });
  }

  private static void verifyDownloadedApk(
      Context appContext, File apkFile, String expectedPkg, boolean crossPackageMigration)
      throws IOException {
    if (apkFile == null || !apkFile.isFile() || apkFile.length() == 0) {
      throw new IOException("Downloaded APK file is missing or empty.");
    }
    PackageManager pm = appContext.getPackageManager();
    String currentSelfPkg = appContext.getPackageName();
    int flags =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            ? PackageManager.GET_SIGNING_CERTIFICATES
            : PackageManager.GET_SIGNATURES;

    PackageInfo archiveInfo = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), flags);
    if (archiveInfo == null) {
      throw new IOException("Downloaded file is not a valid Android APK archive.");
    }
    if (!expectedPkg.equals(archiveInfo.packageName)) {
      throw new IOException(
          "APK package name mismatch: expected '"
              + expectedPkg
              + "' but got '"
              + archiveInfo.packageName
              + "'.");
    }

    PackageInfo installedSelfInfo;
    try {
      installedSelfInfo = pm.getPackageInfo(currentSelfPkg, flags);
    } catch (PackageManager.NameNotFoundException e) {
      throw new IOException("Could not query installed package info: " + e.getMessage(), e);
    }

    if (!crossPackageMigration) {
      long downloadedCode = getPackageVersionCode(archiveInfo);
      long installedCode = getPackageVersionCode(installedSelfInfo);
      if (downloadedCode < installedCode) {
        throw new IOException(
            "Downgrade blocked: APK versionCode ("
                + downloadedCode
                + ") is older than installed ("
                + installedCode
                + ").");
      }
    }

    Set<String> installedCerts = extractCertSha256Set(installedSelfInfo);
    Set<String> archiveCerts = extractCertSha256Set(archiveInfo);
    if (installedCerts.isEmpty() || archiveCerts.isEmpty()) {
      throw new IOException("Unable to verify APK signing certificates.");
    }
    if (!installedCerts.equals(archiveCerts)) {
      throw new IOException(
          "Signing certificate mismatch: downloaded APK is not signed with the installed app's key.");
    }
  }

  @SuppressWarnings("deprecation")
  private static long getPackageVersionCode(PackageInfo info) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      return info.getLongVersionCode();
    }
    return info.versionCode;
  }

  @SuppressWarnings("deprecation")
  private static Set<String> extractCertSha256Set(PackageInfo info) throws IOException {
    Signature[] sigs = null;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && info.signingInfo != null) {
      sigs =
          info.signingInfo.hasMultipleSigners()
              ? info.signingInfo.getApkContentsSigners()
              : info.signingInfo.getSigningCertificateHistory();
      if ((sigs == null || sigs.length == 0) && !info.signingInfo.hasMultipleSigners()) {
        sigs = info.signingInfo.getApkContentsSigners();
      }
    }
    if (sigs == null || sigs.length == 0) {
      sigs = info.signatures;
    }
    Set<String> result = new HashSet<>();
    if (sigs == null) {
      return result;
    }
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      for (Signature sig : sigs) {
        if (sig == null) continue;
        byte[] digest = md.digest(sig.toByteArray());
        result.add(bytesToHex(digest));
        md.reset();
      }
      return result;
    } catch (NoSuchAlgorithmException e) {
      throw new IOException("SHA-256 unavailable", e);
    }
  }

  private static String bytesToHex(byte[] bytes) {
    StringBuilder sb = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
    }
    return sb.toString();
  }

  /**
   * Automatically checks GitLab/GitHub Releases every 24 hours in the background when enabled, and
   * silently downloads & installs any newer release via Device Owner PackageInstaller.
   */
  public static void checkAndAutoUpdateIfDue(Context context) {
    if (context == null
        || !CoreDpcBuildConfig.isSelfUpdaterEnabled(context)
        || CoreDpcBuildConfig.isLegacyBridge(context)
        || !isAutoCheckEnabled(context)) {
      return;
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      UserManager um = (UserManager) context.getSystemService(Context.USER_SERVICE);
      if (um != null && !um.isUserUnlocked()) {
        return;
      }
    }
    String slug = getRepoSlug(context);
    if (isEmpty(slug)) {
      return;
    }
    long lastCheck = SelfControlManager.getPrefs(context).getLong(KEY_LAST_UPDATE_CHECK_TIME, 0L);
    long now = System.currentTimeMillis();
    if (now - lastCheck < 24L * 60L * 60L * 1000L) {
      return;
    }
    if (!sUpdateInProgress.compareAndSet(false, true)) {
      return;
    }
    final Context appContext = context.getApplicationContext();
    try {
      checkForUpdate(
          appContext,
          new CheckCallback() {
            @Override
            public void onSuccess(ReleaseInfo release) {
              if (release != null && release.isNewer && !isEmpty(release.downloadUrl)) {
                downloadUpdate(
                    appContext,
                    release,
                    new DownloadCallback() {
                      @Override
                      public void onProgress(int percent, long downloadedBytes, long totalBytes) {}

                      @Override
                      public void onSuccess(File downloadedApk) {
                        installUpdateSilently(
                            appContext,
                            downloadedApk,
                            new InstallCallback() {
                              @Override
                              public void onSuccess() {
                                sUpdateInProgress.set(false);
                                Log.i(
                                    TAG,
                                    "Background silent self-update committed: " + release.tagName);
                              }

                              @Override
                              public void onError(String error) {
                                sUpdateInProgress.set(false);
                                Log.w(
                                    TAG,
                                    "Background silent self-update install failed: " + error);
                              }
                            });
                      }

                      @Override
                      public void onError(String error) {
                        sUpdateInProgress.set(false);
                        Log.w(TAG, "Background silent self-update download failed: " + error);
                      }
                    });
              } else {
                sUpdateInProgress.set(false);
              }
            }

            @Override
            public void onError(String error) {
              sUpdateInProgress.set(false);
              Log.d(TAG, "Background update check skipped/failed: " + error);
            }
          });
    } catch (RuntimeException e) {
      sUpdateInProgress.set(false);
      throw e;
    }
  }

  public static boolean isVersionNewer(String currentVer, String remoteVer) {
    if (isEmpty(currentVer) || isEmpty(remoteVer)) return false;

    String c = stripBuildAndPrefix(currentVer);
    String r = stripBuildAndPrefix(remoteVer);
    if (c.isEmpty() || r.isEmpty()) return false;

    int cDash = c.indexOf('-');
    int rDash = r.indexOf('-');
    String cCore = cDash >= 0 ? c.substring(0, cDash) : c;
    String rCore = rDash >= 0 ? r.substring(0, rDash) : r;
    String cPre = (cDash >= 0 && cDash + 1 < c.length()) ? c.substring(cDash + 1) : null;
    String rPre = (rDash >= 0 && rDash + 1 < r.length()) ? r.substring(rDash + 1) : null;

    String[] cParts = cCore.split("\\.");
    String[] rParts = rCore.split("\\.");
    int len = Math.max(cParts.length, rParts.length);
    for (int i = 0; i < len; i++) {
      int cVal = i < cParts.length ? parseNonNegativeInt(cParts[i]) : 0;
      int rVal = i < rParts.length ? parseNonNegativeInt(rParts[i]) : 0;
      if (rVal > cVal) return true;
      if (rVal < cVal) return false;
    }

    // Core numeric versions are equal; compare SemVer prerelease identifiers.
    if (isEmpty(cPre) && isEmpty(rPre)) return false;
    if (!isEmpty(cPre) && isEmpty(rPre)) return true; // 9.0.20 > 9.0.20-rc1
    if (isEmpty(cPre)) return false; // 9.0.19-beta.1 < 9.0.19

    String[] cPreParts = cPre.split("\\.");
    String[] rPreParts = rPre.split("\\.");
    int preLen = Math.min(cPreParts.length, rPreParts.length);
    for (int i = 0; i < preLen; i++) {
      String cp = cPreParts[i];
      String rp = rPreParts[i];
      boolean cNum = isAsciiDigits(cp);
      boolean rNum = isAsciiDigits(rp);
      if (cNum && rNum) {
        int cmp = Integer.compare(parseNonNegativeInt(rp), parseNonNegativeInt(cp));
        if (cmp != 0) return cmp > 0;
      } else if (cNum != rNum) {
        // SemVer: numeric identifiers have lower precedence than non-numeric identifiers
        return !rNum;
      } else {
        int cmp = rp.compareToIgnoreCase(cp);
        if (cmp != 0) return cmp > 0;
      }
    }
    return rPreParts.length > cPreParts.length;
  }

  private static String stripBuildAndPrefix(String ver) {
    String s = ver.trim().replaceAll("^[vV]", "");
    int plusIdx = s.indexOf('+');
    if (plusIdx >= 0) {
      s = s.substring(0, plusIdx);
    }
    return s.trim();
  }

  private static int parseNonNegativeInt(String s) {
    if (isEmpty(s)) return 0;
    try {
      return Integer.parseInt(s.trim());
    } catch (NumberFormatException ignored) {
      return 0;
    }
  }

  private static boolean isAsciiDigits(String s) {
    if (isEmpty(s)) return false;
    for (int i = 0; i < s.length(); i++) {
      char ch = s.charAt(i);
      if (ch < '0' || ch > '9') return false;
    }
    return true;
  }

  private static void postError(CheckCallback callback, String msg) {
    getMainHandler().post(() -> callback.onError(msg));
  }

  private static boolean isAllowedHost(String host, String allowedCustomHost) {
    if (isEmpty(host)) return false;
    String lower = host.toLowerCase(Locale.ROOT);
    if (ALLOWED_HOSTS.contains(lower)
        || (lower.endsWith(".githubusercontent.com")
            && lower.length() > ".githubusercontent.com".length())) {
      return true;
    }
    return !isEmpty(allowedCustomHost) && lower.equalsIgnoreCase(allowedCustomHost);
  }

  private static boolean isRedirect(int responseCode) {
    return responseCode == HttpURLConnection.HTTP_MOVED_PERM
        || responseCode == HttpURLConnection.HTTP_MOVED_TEMP
        || responseCode == HttpURLConnection.HTTP_SEE_OTHER
        || responseCode == 307
        || responseCode == 308;
  }

  private static HttpURLConnection openConnectionWithRedirects(
      String urlStr, Map<String, String> extraHeaders, String allowedCustomHost)
      throws IOException {
    URL url = new URL(urlStr);
    if (!"https".equalsIgnoreCase(url.getProtocol())) {
      throw new IOException("Only HTTPS URLs are permitted for updates.");
    }
    if (!isAllowedHost(url.getHost(), allowedCustomHost)) {
      throw new IOException("Host '" + url.getHost() + "' is not in the update host allowlist.");
    }
    String initialHost = url.getHost();
    HttpURLConnection conn = openConfiguredConnection(url, extraHeaders);

    int responseCode = conn.getResponseCode();
    int redirects = 0;
    while (isRedirect(responseCode)) {
      if (redirects >= MAX_REDIRECTS) {
        conn.disconnect();
        throw new IOException("Too many HTTP redirects (>" + MAX_REDIRECTS + ").");
      }
      String newUrl = conn.getHeaderField("Location");
      conn.disconnect();
      if (isEmpty(newUrl)) {
        throw new IOException("HTTP redirect (" + responseCode + ") missing Location header.");
      }
      url = new URL(url, newUrl);
      if (!"https".equalsIgnoreCase(url.getProtocol())) {
        throw new IOException("Redirect to insecure HTTP URL blocked.");
      }
      if (!isAllowedHost(url.getHost(), allowedCustomHost)) {
        throw new IOException(
            "Redirect to untrusted host '" + url.getHost() + "' blocked.");
      }
      Map<String, String> headersForHop =
          url.getHost().equalsIgnoreCase(initialHost) ? extraHeaders : null;
      conn = openConfiguredConnection(url, headersForHop);
      responseCode = conn.getResponseCode();
      redirects++;
    }
    return conn;
  }

  private static HttpURLConnection openConfiguredConnection(
      URL url, Map<String, String> extraHeaders) throws IOException {
    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
    conn.setInstanceFollowRedirects(false);
    conn.setRequestProperty("User-Agent", "TestDPC-SelfControl-Updater");
    if (extraHeaders != null) {
      for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
        conn.setRequestProperty(entry.getKey(), entry.getValue());
      }
    }
    conn.setConnectTimeout(15000);
    conn.setReadTimeout(30000);
    return conn;
  }

  private static String readStreamToString(InputStream in) throws IOException {
    try (BufferedReader reader =
        new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
      StringBuilder sb = new StringBuilder();
      char[] buf = new char[8192];
      int total = 0;
      int n;
      while ((n = reader.read(buf)) != -1) {
        total += n;
        if (total > MAX_RESPONSE_CHARS) {
          throw new IOException("Response exceeded 2 MB limit.");
        }
        sb.append(buf, 0, n);
      }
      return sb.toString();
    }
  }

  private static void closeQuietly(Closeable c) {
    if (c != null) {
      try {
        c.close();
      } catch (IOException ignored) {
      }
    }
  }
}
