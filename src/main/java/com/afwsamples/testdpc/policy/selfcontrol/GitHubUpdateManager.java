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

    public ReleaseInfo(
        String tagName,
        String title,
        String changelog,
        String downloadUrl,
        long sizeBytes,
        boolean isNewer) {
      this(tagName, title, changelog, downloadUrl, sizeBytes, isNewer, null);
    }

    public ReleaseInfo(
        String tagName,
        String title,
        String changelog,
        String downloadUrl,
        long sizeBytes,
        boolean isNewer,
        String sha256Url) {
      this.tagName = tagName;
      this.title = title;
      this.changelog = changelog;
      this.downloadUrl = downloadUrl;
      this.sizeBytes = sizeBytes;
      this.isNewer = isNewer;
      this.sha256Url = sha256Url;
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
    String slug = getRepoSlug(context);
    if (isEmpty(slug)) {
      callback.onError("GitLab repository source is not configured.");
      return;
    }
    final Context appContext = context.getApplicationContext();
    final RepoEndpoint endpoint = resolveRepoEndpoint(slug);
    final String allowedCustomHost = extractHost(endpoint.webBaseUrl);
    final String currentVer = getCurrentVersionName(appContext);

    UPDATE_EXECUTOR.execute(
        () -> {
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
              postError(callback, rateLimitMsg);
              return;
            }
            if (code == 404 || code == 401 || code == 403) {
              postError(
                  callback,
                  "Repository '"
                      + endpoint.slug
                      + "' was not accessible (HTTP "
                      + code
                      + "). Make sure the project is Public and has Releases enabled.");
              return;
            } else if (code != 200) {
              postError(
                  callback,
                  (endpoint.isGitHub ? "GitHub" : "GitLab")
                      + " API returned HTTP "
                      + code
                      + ": "
                      + conn.getResponseMessage());
              return;
            }

            String jsonStr = readStreamToString(conn.getInputStream());
            ReleaseInfo info = parseReleaseJson(jsonStr, endpoint.webBaseUrl, currentVer);

            // Record check timestamp
            SelfControlManager.getPrefs(appContext)
                .edit()
                .putLong(KEY_LAST_UPDATE_CHECK_TIME, System.currentTimeMillis())
                .apply();

            getMainHandler().post(() -> callback.onSuccess(info));

          } catch (Exception e) {
            Log.e(TAG, "Update check failed", e);
            postError(callback, "Update check failed: " + e.getMessage());
          } finally {
            if (conn != null) {
              conn.disconnect();
            }
          }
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
    String trimmed = jsonStr != null ? jsonStr.trim() : "";
    if (trimmed.isEmpty()) {
      throw new IOException("Empty response from release server.");
    }
    if (trimmed.startsWith("[")) {
      JSONArray arr = new JSONArray(trimmed);
      if (arr.length() == 0) {
        throw new IOException("No releases have been published in this repository yet.");
      }
      // Prefer the newest non-draft, non-prerelease release that carries an APK link.
      ReleaseInfo firstParsed = null;
      for (int i = 0; i < arr.length(); i++) {
        JSONObject item = arr.optJSONObject(i);
        if (item == null) continue;
        ReleaseInfo parsed = parseSingleReleaseObject(item, webBaseUrl, currentVer, false);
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
            "Latest release (" + firstParsed.tagName + ") does not contain an attached .apk asset.");
      }
      throw new IOException("No valid stable release entries found in repository.");
    }
    return parseSingleReleaseObject(new JSONObject(trimmed), webBaseUrl, currentVer, true);
  }

  private static ReleaseInfo parseSingleReleaseObject(
      JSONObject obj, String webBaseUrl, String currentVer, boolean requireApk)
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

    String apkDownloadUrl = null;
    String sha256Url = null;
    long apkSize = 0;

    // 1. GitLab assets.links[]
    JSONObject assetsObj = obj.optJSONObject("assets");
    if (assetsObj != null) {
      JSONArray links = assetsObj.optJSONArray("links");
      if (links != null) {
        for (int i = 0; i < links.length(); i++) {
          JSONObject link = links.optJSONObject(i);
          if (link == null) continue;
          String name = link.optString("name", "");
          String direct = link.optString("direct_asset_url", "").trim();
          String url = !direct.isEmpty() ? direct : link.optString("url", "").trim();
          if (isApkLink(name, url)) {
            String resolved = resolveUrl(url, webBaseUrl);
            if (!isEmpty(resolved)) {
              if (isEmpty(apkDownloadUrl)
                  || isPreferredReleaseApkName(name)
                  || isPreferredReleaseApkName(resolved)) {
                apkDownloadUrl = resolved;
              }
            }
          } else if (isSha256Link(name, url)) {
            String resolved = resolveUrl(url, webBaseUrl);
            if (!isEmpty(resolved) && isEmpty(sha256Url)) {
              sha256Url = resolved;
            }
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
        String name = asset.optString("name", "");
        String lowerName = name.toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".apk")) {
          String resolved = resolveUrl(asset.optString("browser_download_url", null), webBaseUrl);
          if (!isEmpty(resolved)) {
            if (isEmpty(apkDownloadUrl) || isPreferredReleaseApkName(name)) {
              apkDownloadUrl = resolved;
              apkSize = asset.optLong("size", 0);
            }
          }
        } else if (lowerName.endsWith(".sha256")) {
          String resolved = resolveUrl(asset.optString("browser_download_url", null), webBaseUrl);
          if (!isEmpty(resolved) && isEmpty(sha256Url)) {
            sha256Url = resolved;
          }
        }
      }
    }

    // 3. Fallback: GitLab Release markdown description /uploads/.../*.apk or direct https APK URL
    if (isEmpty(apkDownloadUrl) && !isEmpty(body)) {
      Matcher m = APK_URL_IN_MARKDOWN.matcher(body);
      while (m.find()) {
        String match = m.group(1);
        String resolved = resolveUrl(match, webBaseUrl);
        if (!isEmpty(resolved)) {
          apkDownloadUrl = resolved;
          if (isPreferredReleaseApkName(resolved)) {
            break;
          }
        }
      }
    }
    if (isEmpty(sha256Url) && !isEmpty(body)) {
      Matcher m = SHA256_URL_IN_MARKDOWN.matcher(body);
      if (m.find()) {
        String resolved = resolveUrl(m.group(1), webBaseUrl);
        if (!isEmpty(resolved)) {
          sha256Url = resolved;
        }
      }
    }

    if (requireApk && isEmpty(apkDownloadUrl)) {
      throw new IOException(
          "Latest release (" + tagName + ") does not contain an attached .apk asset.");
    }

    if (!isEmpty(apkDownloadUrl) && !isEmpty(sha256Url)) {
      if (sApkUrlToSha256Url.size() > 32) {
        sApkUrlToSha256Url.clear();
      }
      sApkUrlToSha256Url.put(apkDownloadUrl, sha256Url);
    }

    boolean newer = isVersionNewer(currentVer, tagName);
    return new ReleaseInfo(tagName, title, body, apkDownloadUrl, apkSize, newer, sha256Url);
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
    downloadUpdate(context, downloadUrl, sApkUrlToSha256Url.get(downloadUrl), callback);
  }

  /** Downloads the APK file to temporary app cache, verifies optional SHA-256 asset, and reports progress. */
  public static void downloadUpdate(
      Context context, ReleaseInfo release, DownloadCallback callback) {
    if (release == null || isEmpty(release.downloadUrl)) {
      getMainHandler().post(() -> callback.onError("Download URL is missing."));
      return;
    }
    String shaUrl = !isEmpty(release.sha256Url) ? release.sha256Url : sApkUrlToSha256Url.get(release.downloadUrl);
    downloadUpdate(context, release.downloadUrl, shaUrl, callback);
  }

  private static void downloadUpdate(
      Context context, String downloadUrl, String sha256Url, DownloadCallback callback) {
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

            MessageDigest sha256Digest =
                !isEmpty(sha256Url) ? MessageDigest.getInstance("SHA-256") : null;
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
              String expectedHex = fetchExpectedSha256(sha256Url, allowedCustomHost);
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
    final Context appContext = context.getApplicationContext();
    UPDATE_EXECUTOR.execute(
        () -> {
          FileInputStream in = null;
          BroadcastReceiver installReceiver = null;
          try {
            verifyDownloadedApk(appContext, apkFile);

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
                appContext, in, appContext.getPackageName(), expectedSessionId);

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

  private static void verifyDownloadedApk(Context appContext, File apkFile) throws IOException {
    if (apkFile == null || !apkFile.isFile() || apkFile.length() == 0) {
      throw new IOException("Downloaded APK file is missing or empty.");
    }
    PackageManager pm = appContext.getPackageManager();
    String expectedPkg = appContext.getPackageName();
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

    PackageInfo installedInfo;
    try {
      installedInfo = pm.getPackageInfo(expectedPkg, flags);
    } catch (PackageManager.NameNotFoundException e) {
      throw new IOException("Could not query installed package info: " + e.getMessage(), e);
    }

    long downloadedCode = getPackageVersionCode(archiveInfo);
    long installedCode = getPackageVersionCode(installedInfo);
    if (downloadedCode < installedCode) {
      throw new IOException(
          "Downgrade blocked: APK versionCode ("
              + downloadedCode
              + ") is older than installed ("
              + installedCode
              + ").");
    }

    Set<String> installedCerts = extractCertSha256Set(installedInfo);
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
    if (context == null || !isAutoCheckEnabled(context)) {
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
