package com.afwsamples.testdpc.policy.selfcontrol;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import androidx.core.app.NotificationCompat;
import com.afwsamples.testdpc.PolicyManagementActivity;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.NotificationUtil;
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
import java.util.Locale;
import java.util.concurrent.Executors;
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
  private static final Pattern APK_URL_IN_MARKDOWN =
      Pattern.compile(
          "((?:https://[^\\s)\\]\"'<>]+\\.apk[^\\s)\\]\"'<>]*)|(?:/uploads/[^\\s)\\]\"'<>]+\\.apk))",
          Pattern.CASE_INSENSITIVE);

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

    public ReleaseInfo(
        String tagName,
        String title,
        String changelog,
        String downloadUrl,
        long sizeBytes,
        boolean isNewer) {
      this.tagName = tagName;
      this.title = title;
      this.changelog = changelog;
      this.downloadUrl = downloadUrl;
      this.sizeBytes = sizeBytes;
      this.isNewer = isNewer;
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

  public static final String DEFAULT_REPO_SLUG = "blockerguy/coredpc";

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
    final RepoEndpoint endpoint = resolveRepoEndpoint(slug);
    final String currentVer = getCurrentVersionName(context);

    Executors.newSingleThreadExecutor()
        .execute(
            () -> {
              HttpURLConnection conn = null;
              try {
                java.util.Map<String, String> headers = new java.util.HashMap<>();
                headers.put(
                    "Accept",
                    endpoint.isGitHub ? "application/vnd.github.v3+json" : "application/json");
                conn = openConnectionWithRedirects(endpoint.apiUrl, headers);

                int code = conn.getResponseCode();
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
                ReleaseInfo info =
                    parseReleaseJson(jsonStr, endpoint.webBaseUrl, currentVer);

                // Record check timestamp
                SelfControlManager.getPrefs(context)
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

  static ReleaseInfo parseReleaseJson(
      String jsonStr, String webBaseUrl, String currentVer)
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
      // Prefer the newest release that carries an APK link; fallback to newest [0] for error clarity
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
      throw new IOException("No valid release entries found in repository.");
    }
    return parseSingleReleaseObject(new JSONObject(trimmed), webBaseUrl, currentVer, true);
  }

  private static ReleaseInfo parseSingleReleaseObject(
      JSONObject obj, String webBaseUrl, String currentVer, boolean requireApk)
      throws IOException {
    String tagName = obj.optString("tag_name", "").trim();
    String title = obj.optString("name", tagName).trim();
    if (title.isEmpty()) {
      title = tagName;
    }
    String body =
        obj.has("description") ? obj.optString("description", "") : obj.optString("body", "");

    String apkDownloadUrl = null;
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
              apkDownloadUrl = resolved;
              if (isPreferredReleaseApkName(name) || isPreferredReleaseApkName(resolved)) {
                break;
              }
            }
          }
        }
      }
    }

    // 2. GitHub assets[]
    if (isEmpty(apkDownloadUrl)) {
      JSONArray assets = obj.optJSONArray("assets");
      if (assets != null) {
        for (int i = 0; i < assets.length(); i++) {
          JSONObject asset = assets.optJSONObject(i);
          if (asset != null) {
            String name = asset.optString("name", "");
            if (name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
              String resolved = resolveUrl(asset.optString("browser_download_url", null), webBaseUrl);
              if (!isEmpty(resolved)) {
                apkDownloadUrl = resolved;
                apkSize = asset.optLong("size", 0);
                if (isPreferredReleaseApkName(name)) {
                  break;
                }
              }
            }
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

    if (requireApk && isEmpty(apkDownloadUrl)) {
      throw new IOException(
          "Latest release (" + tagName + ") does not contain an attached .apk asset.");
    }

    boolean newer = isVersionNewer(currentVer, tagName);
    return new ReleaseInfo(tagName, title, body, apkDownloadUrl, apkSize, newer);
  }

  private static boolean isApkLink(String name, String url) {
    String lowerName = name != null ? name.toLowerCase(Locale.ROOT) : "";
    String lowerUrl = url != null ? url.toLowerCase(Locale.ROOT) : "";
    return lowerName.endsWith(".apk") || lowerUrl.matches(".*\\.apk(\\?.*|#.*)?$");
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
    if (trimmed.startsWith("/") && !isEmpty(webBaseUrl)
        && webBaseUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
      String base = webBaseUrl.replaceAll("/+$", "");
      return base + trimmed;
    }
    return null;
  }

  /**
   * Downloads the APK file to temporary app cache and reports progress.
   */
  public static void downloadUpdate(Context context, String downloadUrl, DownloadCallback callback) {
    Executors.newSingleThreadExecutor().execute(() -> {
      HttpURLConnection conn = null;
      InputStream in = null;
      FileOutputStream out = null;
      File tempApk = new File(context.getCacheDir(), "TestDPC_Update_Pending.apk");
      try {
        if (tempApk.exists()) {
          tempApk.delete();
        }
        conn = openConnectionWithRedirects(downloadUrl);
        int code = conn.getResponseCode();
        if (code != 200) {
          throw new IOException("HTTP " + code + " downloading APK: " + conn.getResponseMessage());
        }

        long totalBytes = conn.getContentLengthLong();
        in = conn.getInputStream();
        out = new FileOutputStream(tempApk);

        byte[] buffer = new byte[32768];
        long downloaded = 0;
        int bytesRead;
        int lastPercent = -1;

        while ((bytesRead = in.read(buffer)) != -1) {
          out.write(buffer, 0, bytesRead);
          downloaded += bytesRead;
          if (totalBytes > 0) {
            int percent = (int) ((downloaded * 100) / totalBytes);
            if (percent != lastPercent) {
              lastPercent = percent;
              long finalDownloaded = downloaded;
              getMainHandler().post(() -> callback.onProgress(percent, finalDownloaded, totalBytes));
            }
          }
        }
        out.flush();

        getMainHandler().post(() -> callback.onSuccess(tempApk));
      } catch (Exception e) {
        Log.e(TAG, "Download failed", e);
        getMainHandler().post(() -> callback.onError("Download failed: " + e.getMessage()));
      } finally {
        closeQuietly(in);
        closeQuietly(out);
        if (conn != null) {
          conn.disconnect();
        }
      }
    });
  }

  /**
   * Installs the downloaded APK silently using Device Owner PackageInstaller Session.
   */
  public static void installUpdateSilently(Context context, File apkFile, InstallCallback callback) {
    Executors.newSingleThreadExecutor().execute(() -> {
      FileInputStream in = null;
      try {
        in = new FileInputStream(apkFile);
        boolean started =
            PackageInstallationUtils.installPackage(context, in, context.getPackageName());
        if (started) {
          getMainHandler().post(callback::onSuccess);
        } else {
          getMainHandler().post(() -> callback.onError("Failed initiating PackageInstaller session."));
        }
      } catch (Exception e) {
        Log.e(TAG, "Silent install failed", e);
        getMainHandler().post(() -> callback.onError("Silent install failed: " + e.getMessage()));
      } finally {
        closeQuietly(in);
      }
    });
  }

  /**
   * Automatically checks GitLab/GitHub Releases every 24 hours in the background when enabled, and
   * silently downloads & installs any newer release via Device Owner PackageInstaller.
   */
  public static void checkAndAutoUpdateIfDue(Context context) {
    if (context == null || !isAutoCheckEnabled(context)) {
      return;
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
    final Context appContext = context.getApplicationContext();
    checkForUpdate(
        appContext,
        new CheckCallback() {
          @Override
          public void onSuccess(ReleaseInfo release) {
            if (release != null && release.isNewer && !isEmpty(release.downloadUrl)) {
              downloadUpdate(
                  appContext,
                  release.downloadUrl,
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
                              Log.i(TAG, "Background silent self-update committed: " + release.tagName);
                            }

                            @Override
                            public void onError(String error) {
                              Log.w(TAG, "Background silent self-update install failed: " + error);
                            }
                          });
                    }

                    @Override
                    public void onError(String error) {
                      Log.w(TAG, "Background silent self-update download failed: " + error);
                    }
                  });
            }
          }

          @Override
          public void onError(String error) {
            Log.d(TAG, "Background update check skipped/failed: " + error);
          }
        });
  }

  public static boolean isVersionNewer(String currentVer, String remoteVer) {
    if (isEmpty(remoteVer)) return false;
    String c = currentVer.trim().replaceAll("^[vV]", "");
    String r = remoteVer.trim().replaceAll("^[vV]", "");
    String[] cParts = c.split("[.-]");
    String[] rParts = r.split("[.-]");
    int len = Math.max(cParts.length, rParts.length);
    for (int i = 0; i < len; i++) {
      int cVal = 0;
      int rVal = 0;
      if (i < cParts.length) {
        try {
          cVal = Integer.parseInt(cParts[i]);
        } catch (NumberFormatException ignored) {
        }
      }
      if (i < rParts.length) {
        try {
          rVal = Integer.parseInt(rParts[i]);
        } catch (NumberFormatException ignored) {
        }
      }
      if (rVal > cVal) return true;
      if (rVal < cVal) return false;
    }
    return false;
  }

  private static void postError(CheckCallback callback, String msg) {
    getMainHandler().post(() -> callback.onError(msg));
  }

  private static HttpURLConnection openConnectionWithRedirects(String urlStr) throws IOException {
    return openConnectionWithRedirects(urlStr, null);
  }

  private static HttpURLConnection openConnectionWithRedirects(
      String urlStr, java.util.Map<String, String> extraHeaders) throws IOException {
    URL url = new URL(urlStr);
    if (!"https".equalsIgnoreCase(url.getProtocol())) {
      throw new IOException("Only HTTPS URLs are permitted for updates.");
    }
    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
    conn.setInstanceFollowRedirects(false);
    conn.setRequestProperty("User-Agent", "TestDPC-SelfControl-Updater");
    if (extraHeaders != null) {
      for (java.util.Map.Entry<String, String> entry : extraHeaders.entrySet()) {
        conn.setRequestProperty(entry.getKey(), entry.getValue());
      }
    }
    conn.setConnectTimeout(15000);
    conn.setReadTimeout(30000);

    int responseCode = conn.getResponseCode();
    int redirects = 0;
    while ((responseCode == HttpURLConnection.HTTP_MOVED_PERM
            || responseCode == HttpURLConnection.HTTP_MOVED_TEMP
            || responseCode == HttpURLConnection.HTTP_SEE_OTHER
            || responseCode == 307
            || responseCode == 308)
        && redirects < 8) {
      String newUrl = conn.getHeaderField("Location");
      conn.disconnect();
      if (newUrl == null) break;
      url = new URL(url, newUrl);
      if (!"https".equalsIgnoreCase(url.getProtocol())) {
        throw new IOException("Redirect to insecure HTTP URL blocked.");
      }
      conn = (HttpURLConnection) url.openConnection();
      conn.setInstanceFollowRedirects(false);
      conn.setRequestProperty("User-Agent", "TestDPC-SelfControl-Updater");
      if (extraHeaders != null) {
        for (java.util.Map.Entry<String, String> entry : extraHeaders.entrySet()) {
          conn.setRequestProperty(entry.getKey(), entry.getValue());
        }
      }
      conn.setConnectTimeout(15000);
      conn.setReadTimeout(30000);
      responseCode = conn.getResponseCode();
      redirects++;
    }
    return conn;
  }

  private static String readStreamToString(InputStream in) throws IOException {
    try (BufferedReader reader =
        new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
      StringBuilder sb = new StringBuilder();
      String line;
      while ((line = reader.readLine()) != null) {
        sb.append(line).append('\n');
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
