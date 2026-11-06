package com.afwsamples.testdpc.policy.selfcontrol;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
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
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Manages checking, downloading, and silently installing updates from GitHub Releases.
 * 
 * Utilizes Device Owner privileges via PackageInstallationUtils to install updates in-place
 * with zero user friction or prompt dialogs.
 */
public class GitHubUpdateManager {
  private static final String TAG = "GitHubUpdateManager";

  public static final String KEY_GITHUB_REPO_SLUG = "self_control_github_repo_slug";
  public static final String KEY_AUTO_CHECK_UPDATES = "self_control_auto_check_updates";
  public static final String KEY_LAST_UPDATE_CHECK_TIME = "self_control_last_update_check_time";
  public static final int NOTIFICATION_ID_UPDATE_AVAILABLE = 10100;

  private static final Handler sMainHandler = new Handler(Looper.getMainLooper());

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

  public static final String DEFAULT_REPO_SLUG = "John889/coredpc";

  public static String getRepoSlug(Context context) {
    String saved = SelfControlManager.getPrefs(context).getString(KEY_GITHUB_REPO_SLUG, "").trim();
    return TextUtils.isEmpty(saved) ? DEFAULT_REPO_SLUG : saved;
  }

  public static void setRepoSlugDirect(Context context, String slug) {
    SelfControlManager.getPrefs(context).edit().putString(KEY_GITHUB_REPO_SLUG, slug.trim()).apply();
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

  /**
   * Checks GitHub Releases API for the latest release.
   */
  public static void checkForUpdate(Context context, CheckCallback callback) {
    String slug = getRepoSlug(context);
    if (TextUtils.isEmpty(slug)) {
      callback.onError("GitHub repository source is not configured.");
      return;
    }
    // Clean up slug if user pasted full URL (e.g. https://github.com/owner/repo)
    if (slug.contains("github.com/")) {
      slug = slug.substring(slug.indexOf("github.com/") + 11);
    }
    slug = slug.replaceAll("^/|/$", "");

    final String targetSlug = slug;
    final String currentVer = getCurrentVersionName(context);

    Executors.newSingleThreadExecutor().execute(() -> {
      HttpURLConnection conn = null;
      try {
        String apiUrl = "https://api.github.com/repos/" + targetSlug + "/releases/latest";
        java.util.Map<String, String> headers = new java.util.HashMap<>();
        headers.put("Accept", "application/vnd.github.v3+json");
        conn = openConnectionWithRedirects(apiUrl, headers);

        int code = conn.getResponseCode();
        if (code == 404) {
          postError(callback, "Repository '" + targetSlug + "' not found or has no releases published.");
          return;
        } else if (code != 200) {
          postError(callback, "GitHub API returned HTTP " + code + ": " + conn.getResponseMessage());
          return;
        }

        String jsonStr = readStreamToString(conn.getInputStream());
        JSONObject obj = new JSONObject(jsonStr);
        String tagName = obj.optString("tag_name", "").trim();
        String title = obj.optString("name", tagName);
        String body = obj.optString("body", "");

        String apkDownloadUrl = null;
        long apkSize = 0;
        JSONArray assets = obj.optJSONArray("assets");
        if (assets != null) {
          for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset != null) {
              String name = asset.optString("name", "");
              if (name.toLowerCase().endsWith(".apk")) {
                apkDownloadUrl = asset.optString("browser_download_url", null);
                apkSize = asset.optLong("size", 0);
                if (name.contains("Release") || name.contains("TestDPC")) {
                  break; // Prefer release-named apk
                }
              }
            }
          }
        }

        if (TextUtils.isEmpty(apkDownloadUrl)) {
          postError(callback, "Latest release (" + tagName + ") does not contain an attached .apk asset.");
          return;
        }

        boolean newer = isVersionNewer(currentVer, tagName);
        ReleaseInfo info = new ReleaseInfo(tagName, title, body, apkDownloadUrl, apkSize, newer);

        // Record check timestamp
        SelfControlManager.getPrefs(context).edit().putLong(KEY_LAST_UPDATE_CHECK_TIME, System.currentTimeMillis()).apply();

        sMainHandler.post(() -> callback.onSuccess(info));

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
              sMainHandler.post(() -> callback.onProgress(percent, finalDownloaded, totalBytes));
            }
          }
        }
        out.flush();

        sMainHandler.post(() -> callback.onSuccess(tempApk));
      } catch (Exception e) {
        Log.e(TAG, "Download failed", e);
        sMainHandler.post(() -> callback.onError("Download failed: " + e.getMessage()));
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
          sMainHandler.post(callback::onSuccess);
        } else {
          sMainHandler.post(() -> callback.onError("Failed initiating PackageInstaller session."));
        }
      } catch (Exception e) {
        Log.e(TAG, "Silent install failed", e);
        sMainHandler.post(() -> callback.onError("Silent install failed: " + e.getMessage()));
      } finally {
        closeQuietly(in);
      }
    });
  }

  /**
   * Automatically checks GitHub Releases every 24 hours in the background when enabled, and
   * silently downloads & installs any newer release via Device Owner PackageInstaller.
   */
  public static void checkAndAutoUpdateIfDue(Context context) {
    if (context == null || !isAutoCheckEnabled(context)) {
      return;
    }
    String slug = getRepoSlug(context);
    if (TextUtils.isEmpty(slug)) {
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
            if (release != null && release.isNewer && !TextUtils.isEmpty(release.downloadUrl)) {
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
    if (TextUtils.isEmpty(remoteVer)) return false;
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
    sMainHandler.post(() -> callback.onError(msg));
  }

  private static HttpURLConnection openConnectionWithRedirects(String urlStr) throws IOException {
    return openConnectionWithRedirects(urlStr, null);
  }

  private static HttpURLConnection openConnectionWithRedirects(
      String urlStr, java.util.Map<String, String> extraHeaders) throws IOException {
    URL url = new URL(urlStr);
    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
    conn.setInstanceFollowRedirects(true);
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
      url = new URL(newUrl);
      conn = (HttpURLConnection) url.openConnection();
      conn.setInstanceFollowRedirects(true);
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
