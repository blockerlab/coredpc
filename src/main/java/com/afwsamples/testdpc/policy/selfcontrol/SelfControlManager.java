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

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.app.backup.BackupManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.Build.VERSION_CODES;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.StrictMode;
import android.os.UserManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;
import android.widget.Toast;
import androidx.core.app.NotificationCompat;
import com.afwsamples.testdpc.BootReceiver;
import com.afwsamples.testdpc.DeviceAdminReceiver;
import com.afwsamples.testdpc.PolicyManagementActivity;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.NotificationUtil;
import com.afwsamples.testdpc.common.Util;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Manages Andoff/Pluckeye-style self-control policies, including:
 * <ul>
 *   <li>Asymmetric cooldown delays with an Apply Window expiration (prevents stockpiling unlocks)
 *   <li>Self-protection against "Clear Data / Force Stop" in Settings via
 *       {@link DevicePolicyManager#setUserControlDisabledPackages}
 *   <li>Direct-Boot-safe Device Encrypted storage
 *   <li>Smart Installation Mode & Hard Installation Mode
 *   <li>Temporary App Unlock Leases ("Unlock for X Minutes" auto-relock)
 *   <li>Scheduled Focus / Bedtime Windows (with delayed app removal & hours modification)
 *   <li>Browser & Smart WebView Enterprise Hardening ({@code com.android.browser:*} host injection)
 *   <li>Locked Private DNS (System-wide content filtering across all apps & WebViews)
 *   <li>Timed Deep-Focus Kiosk Sessions
 *   <li>Break-Glass Emergency Recovery, Delayed Remove Device Owner, & Partner Passcode
 * </ul>
 */
public class SelfControlManager {
  private static final String TAG = "SelfControlManager";
  private static final String PREFS_NAME = "self_control_prefs";

  /**
   * Once a pending change finishes its cooldown timer, the user has 60 minutes to tap "Apply Now"
   * before the request automatically expires (preventing pre-baking unlocks days in advance).
   */
  public static final long APPLY_WINDOW_MILLIS = TimeUnit.MINUTES.toMillis(60);
  public static final String ACTION_ALARM_RECONCILE =
      "com.afwsamples.testdpc.SELF_CONTROL_ALARM_RECONCILE";

  private static final String KEY_DELAY_MINUTES = "delay_minutes";
  private static final String KEY_ALLOW_INSTANT_TIGHTENING = "allow_instant_tightening";
  private static final String KEY_INSTALL_MODE = "install_mode";
  private static final String KEY_APPROVED_PACKAGES = "smart_mode_approved_packages";
  private static final String KEY_PENDING_CHANGES_JSON = "pending_changes_json";

  // Lease & Schedule keys
  private static final String KEY_UNLOCK_LEASE_MINUTES = "unlock_lease_minutes";
  private static final String KEY_ACTIVE_LEASES_JSON = "active_leases_json";
  private static final String KEY_SCHEDULE_ENABLED = "schedule_enabled";
  private static final String KEY_SCHEDULE_START_MINUTE_OF_DAY = "schedule_start_min";
  private static final String KEY_SCHEDULE_END_MINUTE_OF_DAY = "schedule_end_min";
  private static final String KEY_SCHEDULE_PACKAGES = "schedule_packages";
  private static final String KEY_SCHEDULE_CURRENTLY_SUSPENDED = "schedule_currently_suspended";

  // Browser & WebView keys
  private static final String KEY_BROWSER_DISABLE_INCOGNITO = "browser_disable_incognito";
  private static final String KEY_BROWSER_SAFE_SEARCH = "browser_safe_search";
  private static final String KEY_YOUTUBE_RESTRICTED_MODE = "youtube_restricted_mode";
  private static final String KEY_BROWSER_LOCK_HISTORY = "browser_lock_history";
  private static final String KEY_BROWSER_URL_BLOCKLIST = "browser_url_blocklist";
  private static final String KEY_SMART_WEBVIEW_ENFORCEMENT = "smart_webview_enforcement";
  private static final String KEY_BLOCK_IN_APP_BROWSERS = "block_in_app_browsers";
  private static final String KEY_LOCK_DEFAULT_BROWSER = "lock_default_browser";
  public static final String KEY_LOCKED_DEFAULT_BROWSER_PKG = "locked_default_browser_pkg";
  public static final String KEY_EXCLUSIVE_BROWSER_MODE = "exclusive_browser_mode";
  public static final String KEY_LOCK_DEFAULT_LAUNCHER = "lock_default_launcher";
  public static final String KEY_LOCKED_DEFAULT_LAUNCHER_PKG = "locked_default_launcher_pkg";
  public static final String KEY_LOCK_DEFAULT_APPS_SETTINGS = "lock_default_apps_settings";
  public static final String KEY_EXCLUSIVE_SUSPENDED_BROWSERS = "exclusive_suspended_browsers";
  private static final String KEY_EDGE_PLUCKY_ENFORCED = "edge_plucky_enforced";
  private static final String KEY_BROWSER_DOH_MODE = "browser_doh_mode";
  private static final String KEY_BROWSER_DOH_TEMPLATE = "browser_doh_template";
  private static final String KEY_CUSTOM_BROWSER_EXTENSIONS = "custom_browser_extensions";

  // VPN Guard keys
  private static final String KEY_VPN_GUARD_MODE = "vpn_guard_mode";
  private static final String KEY_ALWAYS_ON_VPN_PACKAGE = "always_on_vpn_package";

  // Private DNS key
  private static final String KEY_LOCKED_PRIVATE_DNS_HOST = "locked_private_dns_host";

  // Deep-Focus Kiosk keys
  private static final String KEY_KIOSK_ALLOWED_PACKAGES = "kiosk_allowed_packages";
  private static final String KEY_KIOSK_END_MILLIS = "kiosk_end_millis";

  // Break-Glass / Partner Passcode
  private static final String KEY_PARTNER_PASSCODE_HASH = "partner_passcode_hash";

  // Google Drive & Cloud Backup keys
  private static final String KEY_GDRIVE_BACKUP_URI = "gdrive_backup_uri";
  private static final String KEY_CLOUD_RESTORED_PENDING_JSON = "cloud_restored_pending_json";

  // Content, Keyword, Shorts/Reels, Telegram & Settings Section Guard keys
  private static final String KEY_BLOCK_SHORTS_REELS = "block_shorts_reels";
  private static final String KEY_BLOCKED_KEYWORDS = "blocked_keywords";
  private static final String KEY_BLOCKED_SETTINGS_SECTIONS = "blocked_settings_sections";
  private static final String KEY_TELEGRAM_ADULT_SHIELD = "telegram_adult_shield";
  private static final String KEY_TELEGRAM_BLOCK_GLOBAL_SEARCH = "telegram_block_global_search";
  private static final String KEY_TELEGRAM_WHITELIST = "telegram_whitelist";
  private static final String KEY_BUILTIN_ADULT_PACK_ENABLED = "builtin_adult_pack_enabled";
  private static final String KEY_PACK_SUB_ADULT_DOMAINS = "pack_sub_adult_domains";
  private static final String KEY_PACK_SUB_PERFORMERS = "pack_sub_performers";
  private static final String KEY_PACK_SUB_PROXIES = "pack_sub_proxies";
  private static final String KEY_PACK_SUB_AI_NSFW = "pack_sub_ai_nsfw";
  private static final String KEY_PACK_SUB_ANON_VIEWERS = "pack_sub_anon_viewers";
  private static final String KEY_BUILTIN_PACK_EXCEPTIONS = "builtin_pack_exceptions";
  private static final String KEY_BUILTIN_PACK_DOMAIN_AS_KEYWORDS =
      "builtin_pack_domain_as_keywords";
  private static final String KEY_URL_BLOCKLIST_AS_KEYWORDS = "url_blocklist_as_keywords";
  private static final String KEY_LOCK_ACCESSIBILITY_IN_SETTINGS = "lock_accessibility_in_settings";
  private static final String KEY_LOCK_SPECIAL_ACCESS_SETTINGS = "lock_special_access_settings";
  private static final String KEY_KEYWORD_EXEMPT_PACKAGES = "keyword_exempt_packages";
  private static final String KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES = "blocked_in_app_webview_packages";
  private static final String KEY_SCREEN_BLOCK_TOAST_MODE = "screen_block_toast_mode";
  private static final String KEY_BLOCK_UNMANAGED_BROWSERS = "block_unmanaged_browsers";
  private static final String KEY_ALLOWED_UNMANAGED_BROWSERS = "allowed_unmanaged_browsers";
  private static final String KEY_UNMANAGED_CURRENTLY_SUSPENDED = "unmanaged_currently_suspended";
  private static final String KEY_NAMED_SCHEDULES_JSON = "named_schedules_json";
  private static final String KEY_DAILY_QUOTAS_JSON = "daily_quotas_json";
  private static final String KEY_QUOTA_SUSPENDED_TODAY = "quota_suspended_today";
  private static final String KEY_PANIC_LOCK_END_MILLIS = "panic_lock_end_millis";
  private static final String KEY_PANIC_LOCK_PACKAGES = "panic_lock_packages";
  private static final String KEY_PANIC_CURRENTLY_SUSPENDED = "panic_currently_suspended";
  private static final String KEY_PROTECTED_COMPANION_APPS = "protected_companion_apps";
  private static final String KEY_GUARDIAN_APP_OPTIONS_JSON = "guardian_app_options_json";
  private static final String KEY_BASELINE_FLOOR_MINUTES = "baseline_floor_minutes";
  private static final String KEY_BASELINE_POLICIES = "baseline_policies";

  public static final int GUARDIAN_OPT_UNINSTALL = 1;
  public static final int GUARDIAN_OPT_APP_INFO = 2;
  public static final int GUARDIAN_OPT_PERMISSIONS = 4;
  public static final int GUARDIAN_OPT_A11Y_WATCHDOG = 8;
  public static final int GUARDIAN_OPT_ALL =
      GUARDIAN_OPT_UNINSTALL
          | GUARDIAN_OPT_APP_INFO
          | GUARDIAN_OPT_PERMISSIONS
          | GUARDIAN_OPT_A11Y_WATCHDOG;

  public static final int DEFAULT_BASELINE_FLOOR_MINUTES = 15;
  public static final int MAX_DELAY_MINUTES = 2880; // 48 hours maximum safety cap

  public static final String BASELINE_POLICY_ADULT_PACK = "baseline_adult_pack";
  public static final String BASELINE_POLICY_SAFESEARCH = "baseline_safesearch";
  public static final String BASELINE_POLICY_PRIVATE_DNS = "baseline_private_dns";
  public static final String BASELINE_POLICY_LOCK_ACCESSIBILITY = "baseline_lock_accessibility";
  public static final String BASELINE_POLICY_YOUTUBE_RESTRICT = "baseline_youtube_restrict";
  public static final String BASELINE_POLICY_SHORTS_REELS = "baseline_shorts_reels";
  public static final String BASELINE_POLICY_UNKNOWN_SOURCES = "baseline_unknown_sources";
  public static final String BASELINE_POLICY_TELEGRAM_SHIELD = "baseline_telegram_shield";
  public static final String BASELINE_POLICY_DATE_TIME = "baseline_date_time";
  public static final String BASELINE_POLICY_SAFE_BOOT = "baseline_safe_boot";
  public static final String BASELINE_POLICY_UNMANAGED_BROWSERS = "baseline_unmanaged_browsers";
  public static final String BASELINE_POLICY_URL_BLOCKLIST = "baseline_url_blocklist";
  public static final String BASELINE_POLICY_BROWSER_INCOGNITO = "baseline_browser_incognito";
  public static final String BASELINE_POLICY_VPN_GUARD = "baseline_vpn_guard";

  public static final int TOAST_MODE_CHECK_LOGS = 0;
  public static final int TOAST_MODE_CUSTOM = 1;
  public static final int TOAST_MODE_DIAGNOSTIC = 2;
  public static final int TOAST_MODE_DISCREET = 3;
  public static final int TOAST_MODE_SILENT = 4;

  public static final int INSTALL_MODE_OFF = 0;
  public static final int INSTALL_MODE_SMART = 1;
  public static final int INSTALL_MODE_HARD = 2;

  public static final String ACTION_TYPE_SET_DELAY = "set_delay";
  public static final String ACTION_TYPE_SET_INSTANT_TIGHTENING = "set_instant_tightening";
  public static final String ACTION_TYPE_SET_INSTALL_MODE = "set_install_mode";
  public static final String ACTION_TYPE_UNSUSPEND_APP = "unsuspend_app";
  public static final String ACTION_TYPE_UNHIDE_APP = "unhide_app";
  public static final String ACTION_TYPE_SET_USER_RESTRICTION = "set_user_restriction";
  public static final String ACTION_TYPE_SET_LEASE_MINUTES = "set_lease_minutes";
  public static final String ACTION_TYPE_SET_SCHEDULE_ENABLED = "set_schedule_enabled";
  public static final String ACTION_TYPE_SET_SCHEDULE_HOURS = "set_schedule_hours";
  public static final String ACTION_TYPE_SET_SCHEDULE_PACKAGES = "set_schedule_packages";
  public static final String ACTION_TYPE_SET_BROWSER_POLICY = "set_browser_policy";
  public static final String ACTION_TYPE_SET_DEFAULT_BROWSER_PKG = "set_default_browser_pkg";
  public static final String ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE = "set_exclusive_browser_mode";
  public static final String ACTION_TYPE_SET_LOCK_LAUNCHER = "set_lock_launcher";
  public static final String ACTION_TYPE_SET_YOUTUBE_RESTRICT = "set_youtube_restrict";
  public static final String ACTION_TYPE_SET_VPN_GUARD = "set_vpn_guard";
  public static final String ACTION_TYPE_SET_BROWSER_DOH = "set_browser_doh";
  public static final String ACTION_TYPE_SET_BROWSER_EXTENSIONS = "set_browser_extensions";
  public static final String ACTION_TYPE_SET_URL_BLOCKLIST = "set_url_blocklist";
  public static final String ACTION_TYPE_SET_PRIVATE_DNS = "set_private_dns";
  public static final String ACTION_TYPE_CLEAR_PASSCODE = "clear_passcode";
  public static final String ACTION_TYPE_EMERGENCY_RESET = "emergency_reset";
  public static final String ACTION_TYPE_REMOVE_DEVICE_OWNER = "remove_device_owner";
  public static final String ACTION_TYPE_RESTORE_BACKUP = "restore_backup";
  public static final String ACTION_TYPE_SET_SHORTS_REELS = "set_shorts_reels";
  public static final String ACTION_TYPE_SET_BLOCKED_KEYWORDS = "set_blocked_keywords";
  public static final String ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS =
      "set_blocked_settings_sections";
  public static final String ACTION_TYPE_SET_TELEGRAM_SHIELD = "set_telegram_shield";
  public static final String ACTION_TYPE_SET_TELEGRAM_GLOBAL_SEARCH =
      "set_telegram_global_search";
  public static final String ACTION_TYPE_SET_TELEGRAM_WHITELIST = "set_telegram_whitelist";
  public static final String ACTION_TYPE_SET_BUILTIN_ADULT_PACK = "set_builtin_adult_pack";
  public static final String ACTION_TYPE_SET_PACK_SUB_CATEGORIES = "set_pack_sub_categories";
  public static final String ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS =
      "set_builtin_pack_exceptions";
  public static final String ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS =
      "set_lock_accessibility_settings";
  public static final String ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS =
      "set_lock_special_access_settings";
  public static final String ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES =
      "set_keyword_exempt_packages";
  public static final String ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS =
      "set_blocked_in_app_webviews";
  public static final String ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS =
      "set_block_unmanaged_browsers";
  public static final String ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS =
      "set_allowed_unmanaged_browsers";
  public static final String ACTION_TYPE_SET_NAMED_SCHEDULES = "set_named_schedules";
  public static final String ACTION_TYPE_SET_DAILY_QUOTAS = "set_daily_quotas";
  public static final String ACTION_TYPE_SET_PROTECTED_COMPANIONS = "set_protected_companions";
  public static final String ACTION_TYPE_SET_BASELINE_FLOOR = "set_baseline_floor";
  public static final String ACTION_TYPE_SET_BASELINE_POLICIES = "set_baseline_policies";
  public static final String ACTION_TYPE_SET_SEARCH_ENGINE_MODE = "set_search_engine_mode";
  public static final String ACTION_TYPE_SET_ALLOWED_SEARCH_ENGINES = "set_allowed_search_engines";

  private static JSONObject sCachedPackJson;
  private static List<String> sCachedBuiltinDomains;
  private static Set<String> sCachedBuiltinRootDomains;
  private static Set<String> sCachedBuiltinSubdomains;
  private static List<String> sCachedBuiltinSubstrings;
  private static String sCachedBuiltinKeywordsCsv;
  private static String sLastBuiltinPackConfigSignature;

  private static final int SMART_SUSPEND_NOTIFICATION_ID = 34858;

  /** Known Chromium browsers and Android WebView providers that accept managed restrictions. */
  public static final String[] BROWSER_AND_WEBVIEW_PACKAGES = {
    "com.android.chrome",
    "com.chrome.beta",
    "com.chrome.dev",
    "com.chrome.canary",
    "com.brave.browser",
    "com.microsoft.emmx",
    "org.cromite.cromite",
    "com.sec.android.app.sbrowser",
    "com.google.android.webview",
    "com.android.webview",
    "com.google.android.apps.chrome"
  };

  /**
   * Known browsers that do NOT support Chromium enterprise URLBlocklist / ForceGoogleSafeSearch or
   * include built-in proxy/Tor/VPN bypass tunnels. Users can still explicitly allow any of these in
   * "Allowed Unmanaged Browsers" if they wish.
   */
  public static final String[] KNOWN_UNMANAGED_OR_PROXY_BROWSERS = {
    "org.mozilla.firefox",
    "org.mozilla.fenix",
    "org.mozilla.firefox_beta",
    "org.mozilla.focus",
    "org.mozilla.klar",
    "io.github.forkmaintainers.iceraven",
    "us.spotco.fennec_dos",
    "com.waterfox.waterfox",
    "org.torproject.torbrowser",
    "org.torproject.torbrowser_alpha",
    "com.opera.browser",
    "com.opera.mini.native",
    "com.opera.mini.native.beta",
    "com.opera.touch",
    "com.opera.gx",
    "com.vivaldi.browser",
    "com.duckduckgo.mobile.android",
    "com.UCMobile.intl",
    "com.ucmobile.intl",
    "com.yandex.browser",
    "com.kiwibrowser.browser",
    "com.puffin.browser",
    "com.cloudmosa.puffinFree",
    "com.alohamobile.browser",
    "com.alohamobile.browser.lite",
    "com.cake.browser",
    "com.stoutner.privacybrowser.standard",
    "mark.via.gp",
    "acr.browser.lightning",
    "acr.browser.barebones",
    "com.mi.globalbrowser",
    "com.android.browser"
  };

  public static class PendingChange implements Comparable<PendingChange> {
    public final String id;
    public final String actionType;
    public final String targetKey;
    public final String targetValue;
    public final String displayTitle;
    public final long requestedAtMillis;
    public final long readyAtMillis;

    public PendingChange(
        String id,
        String actionType,
        String targetKey,
        String targetValue,
        String displayTitle,
        long requestedAtMillis,
        long readyAtMillis) {
      this.id = id;
      this.actionType = actionType;
      this.targetKey = targetKey;
      this.targetValue = targetValue;
      this.displayTitle = displayTitle;
      this.requestedAtMillis = requestedAtMillis;
      this.readyAtMillis = readyAtMillis;
    }

    public boolean isReady(long nowMillis) {
      return nowMillis >= readyAtMillis && !isExpired(nowMillis);
    }

    public boolean isExpired(long nowMillis) {
      return nowMillis > getExpiresAtMillis();
    }

    public long getExpiresAtMillis() {
      return readyAtMillis + APPLY_WINDOW_MILLIS;
    }

    public long getRemainingMillis(long nowMillis) {
      return Math.max(0L, readyAtMillis - nowMillis);
    }

    public long getRemainingApplyWindowMillis(long nowMillis) {
      return Math.max(0L, getExpiresAtMillis() - nowMillis);
    }

    public JSONObject toJson() throws JSONException {
      JSONObject obj = new JSONObject();
      obj.put("id", id);
      obj.put("actionType", actionType);
      obj.put("targetKey", targetKey);
      obj.put("targetValue", targetValue);
      obj.put("displayTitle", displayTitle);
      obj.put("requestedAtMillis", requestedAtMillis);
      obj.put("readyAtMillis", readyAtMillis);
      return obj;
    }

    public static PendingChange fromJson(JSONObject obj) throws JSONException {
      return new PendingChange(
          obj.getString("id"),
          obj.getString("actionType"),
          obj.optString("targetKey", ""),
          obj.optString("targetValue", ""),
          obj.getString("displayTitle"),
          obj.getLong("requestedAtMillis"),
          obj.getLong("readyAtMillis"));
    }

    @Override
    public int compareTo(PendingChange other) {
      return Long.compare(this.readyAtMillis, other.readyAtMillis);
    }
  }

  static SharedPreferences getPrefs(Context context) {
    Context appContext = context.getApplicationContext();
    if (Util.SDK_INT >= VERSION_CODES.N) {
      Context deviceContext = appContext.createDeviceProtectedStorageContext();
      deviceContext.moveSharedPreferencesFrom(appContext, PREFS_NAME);
      return deviceContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
    return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }

  /**
   * Returns true when a Self-Control cooldown delay (> 0 minutes) is active, meaning raw enterprise
   * bypass actions on the main TestDPC screens should be blocked and routed through Self Control.
   */
  public static boolean isSelfControlGuardActive(Context context) {
    return getDelayMinutes(context) > 0;
  }

  /**
   * Protects the DPC app itself and any Protected Companion Apps (with {@link #GUARDIAN_OPT_APP_INFO})
   * from having their storage cleared, being disabled, or being force-stopped in Android
   * Settings -> Apps via {@link DevicePolicyManager#setUserControlDisabledPackages} (API 30+) and
   * {@link DevicePolicyManager#setUninstallBlocked}.
   */
  public static void enforceDpcSelfProtection(Context context) {
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    String selfPkg = context.getPackageName();

    try {
      dpm.setUninstallBlocked(admin, selfPkg, true);
      if (Util.SDK_INT >= VERSION_CODES.R) {
        Set<String> desiredProtected = new LinkedHashSet<>();
        desiredProtected.add(selfPkg);
        Set<String> companions = getExpandedProtectedCompanionPackages(context);
        for (String compPkg : companions) {
          if (!TextUtils.isEmpty(compPkg)
              && hasGuardianAppOption(context, compPkg, GUARDIAN_OPT_APP_INFO)) {
            desiredProtected.add(compPkg);
          }
        }
        List<String> currentProtected = dpm.getUserControlDisabledPackages(admin);
        if (currentProtected == null
            || currentProtected.size() != desiredProtected.size()
            || !currentProtected.containsAll(desiredProtected)) {
          dpm.setUserControlDisabledPackages(admin, new ArrayList<>(desiredProtected));
        }
      }
    } catch (SecurityException | IllegalArgumentException e) {
      Log.w(TAG, "Could not enforce DPC and companion user-control protection", e);
    }

    // Auto-grant and permanently lock all declared runtime permissions for CoreDPC itself
    // so the user cannot revoke them in Android Settings -> Apps -> Permissions
    try {
      PackageManager pm = context.getPackageManager();
      PackageInfo pi = pm.getPackageInfo(selfPkg, PackageManager.GET_PERMISSIONS);
      if (pi != null && pi.requestedPermissions != null) {
        for (String perm : pi.requestedPermissions) {
          try {
            dpm.setPermissionGrantState(
                admin,
                selfPkg,
                perm,
                DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED);
          } catch (Exception ignored) {
            // Non-runtime permissions are safely skipped
          }
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed locking declared permissions for DPC self: " + selfPkg, e);
    }

    // Armor CoreDPC AppOps (Usage Stats, System Alert Window, Exact Alarms, Restricted Settings)
    try {
      PackageManager pm = context.getPackageManager();
      AppOpsManager appOps = context.getSystemService(AppOpsManager.class);
      ApplicationInfo ai = pm.getApplicationInfo(selfPkg, 0);
      int uid = ai.uid;
      java.lang.reflect.Method setModeMethod =
          AppOpsManager.class.getMethod(
              "setMode", int.class, int.class, String.class, int.class);
      // OP_GET_USAGE_STATS = 43
      setModeMethod.invoke(appOps, 43, uid, selfPkg, AppOpsManager.MODE_ALLOWED);
      // OP_SYSTEM_ALERT_WINDOW = 24
      setModeMethod.invoke(appOps, 24, uid, selfPkg, AppOpsManager.MODE_ALLOWED);
      if (Util.SDK_INT >= VERSION_CODES.S) {
        // OP_SCHEDULE_EXACT_ALARM = 107
        setModeMethod.invoke(appOps, 107, uid, selfPkg, AppOpsManager.MODE_ALLOWED);
      }
      if (Util.SDK_INT >= VERSION_CODES.TIRAMISU) {
        // OP_ACCESS_RESTRICTED_SETTINGS = 119
        setModeMethod.invoke(appOps, 119, uid, selfPkg, AppOpsManager.MODE_ALLOWED);
      }
    } catch (Exception e) {
      Log.d(TAG, "AppOps reflection not supported for self: " + e.getMessage());
    }
  }

  // --- Cooldown Delay & Tightening ---

  public static int getDelayMinutes(Context context) {
    return getPrefs(context).getInt(KEY_DELAY_MINUTES, 0);
  }

  public static long getDelayMillis(Context context) {
    return TimeUnit.MINUTES.toMillis(getDelayMinutes(context));
  }

  public static void setDelayMinutesDirect(Context context, int minutes) {
    int clamped = Math.max(0, Math.min(minutes, MAX_DELAY_MINUTES));
    getPrefs(context).edit().putInt(KEY_DELAY_MINUTES, clamped).apply();
    removePendingChange(context, ACTION_TYPE_SET_DELAY);

    // Tamper-defense: when cooldown delay > 0, lock system date/time to network time
    if (Util.isDeviceOwner(context)) {
      if (clamped > 0) {
        applyUserRestrictionWithAutoTime(context, UserManager.DISALLOW_CONFIG_DATE_TIME, true);
      }
    }
    checkAndNotifyZeroDelay(context);
  }

  public static boolean isInstantTighteningAllowed(Context context) {
    return getPrefs(context).getBoolean(KEY_ALLOW_INSTANT_TIGHTENING, true);
  }

  public static void setInstantTighteningAllowedDirect(Context context, boolean allowed) {
    getPrefs(context).edit().putBoolean(KEY_ALLOW_INSTANT_TIGHTENING, allowed).apply();
    removePendingChange(context, ACTION_TYPE_SET_INSTANT_TIGHTENING);
  }

  // --- Baseline Safety Vault ---

  public static int getBaselineFloorMinutes(Context context) {
    return Math.max(0, getPrefs(context).getInt(KEY_BASELINE_FLOOR_MINUTES, DEFAULT_BASELINE_FLOOR_MINUTES));
  }

  public static long getBaselineFloorMillis(Context context) {
    return TimeUnit.MINUTES.toMillis(getBaselineFloorMinutes(context));
  }

  public static void setBaselineFloorMinutesDirect(Context context, int minutes) {
    int clamped = Math.max(0, Math.min(minutes, MAX_DELAY_MINUTES));
    getPrefs(context).edit().putInt(KEY_BASELINE_FLOOR_MINUTES, clamped).apply();
    removePendingChange(context, ACTION_TYPE_SET_BASELINE_FLOOR);
  }

  public static Set<String> getDefaultBaselinePolicies() {
    Set<String> defaults = new HashSet<>();
    defaults.add(BASELINE_POLICY_ADULT_PACK);
    defaults.add(BASELINE_POLICY_SAFESEARCH);
    defaults.add(BASELINE_POLICY_PRIVATE_DNS);
    defaults.add(BASELINE_POLICY_LOCK_ACCESSIBILITY);
    defaults.add(BASELINE_POLICY_DATE_TIME);
    defaults.add(BASELINE_POLICY_SAFE_BOOT);
    defaults.add(BASELINE_POLICY_UNMANAGED_BROWSERS);
    return defaults;
  }

  public static Set<String> getBaselinePolicies(Context context) {
    Set<String> set = getPrefs(context).getStringSet(KEY_BASELINE_POLICIES, null);
    if (set == null) {
      return getDefaultBaselinePolicies();
    }
    return new HashSet<>(set);
  }

  public static void setBaselinePoliciesDirect(Context context, Set<String> policies) {
    Set<String> safeSet = policies != null ? new HashSet<>(policies) : getDefaultBaselinePolicies();
    getPrefs(context).edit().putStringSet(KEY_BASELINE_POLICIES, safeSet).apply();
    removePendingChange(context, ACTION_TYPE_SET_BASELINE_POLICIES);
  }

  public static boolean isPolicyInBaselineVault(Context context, String policyKey) {
    if (TextUtils.isEmpty(policyKey)) {
      return false;
    }
    return getBaselinePolicies(context).contains(policyKey);
  }

  public static String getBaselinePolicyKeyForAction(String actionType, String targetKey) {
    if (actionType == null) {
      return null;
    }
    switch (actionType) {
      case ACTION_TYPE_SET_BUILTIN_ADULT_PACK:
      case ACTION_TYPE_SET_PACK_SUB_CATEGORIES:
      case ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS:
        return BASELINE_POLICY_ADULT_PACK;

      case ACTION_TYPE_SET_BROWSER_POLICY:
        if (KEY_BROWSER_SAFE_SEARCH.equals(targetKey)
            || "ForceGoogleSafeSearch".equals(targetKey)) {
          return BASELINE_POLICY_SAFESEARCH;
        } else if (KEY_BROWSER_DISABLE_INCOGNITO.equals(targetKey)) {
          return BASELINE_POLICY_BROWSER_INCOGNITO;
        }
        return null;

      case ACTION_TYPE_SET_URL_BLOCKLIST:
        return BASELINE_POLICY_URL_BLOCKLIST;

      case ACTION_TYPE_SET_VPN_GUARD:
        return BASELINE_POLICY_VPN_GUARD;

      case ACTION_TYPE_SET_SEARCH_ENGINE_MODE:
      case ACTION_TYPE_SET_ALLOWED_SEARCH_ENGINES:
        return BASELINE_POLICY_SAFESEARCH;

      case ACTION_TYPE_SET_PRIVATE_DNS:
      case ACTION_TYPE_SET_BROWSER_DOH:
        return BASELINE_POLICY_PRIVATE_DNS;

      case ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS:
        return BASELINE_POLICY_LOCK_ACCESSIBILITY;

      case ACTION_TYPE_SET_YOUTUBE_RESTRICT:
        return BASELINE_POLICY_YOUTUBE_RESTRICT;

      case ACTION_TYPE_SET_SHORTS_REELS:
        return BASELINE_POLICY_SHORTS_REELS;

      case ACTION_TYPE_SET_USER_RESTRICTION:
        if (UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES.equals(targetKey)) {
          return BASELINE_POLICY_UNKNOWN_SOURCES;
        } else if (UserManager.DISALLOW_CONFIG_DATE_TIME.equals(targetKey)) {
          return BASELINE_POLICY_DATE_TIME;
        } else if (UserManager.DISALLOW_SAFE_BOOT.equals(targetKey)) {
          return BASELINE_POLICY_SAFE_BOOT;
        } else if (UserManager.DISALLOW_CONFIG_VPN.equals(targetKey)) {
          return BASELINE_POLICY_VPN_GUARD;
        }
        return null;

      case ACTION_TYPE_SET_TELEGRAM_SHIELD:
      case ACTION_TYPE_SET_TELEGRAM_GLOBAL_SEARCH:
      case ACTION_TYPE_SET_TELEGRAM_WHITELIST:
        return BASELINE_POLICY_TELEGRAM_SHIELD;

      case ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS:
      case ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS:
        return BASELINE_POLICY_UNMANAGED_BROWSERS;

      case ACTION_TYPE_SET_BASELINE_FLOOR:
      case ACTION_TYPE_SET_BASELINE_POLICIES:
        return "baseline_vault_self";

      default:
        return null;
    }
  }

  public static boolean isActionInBaselineVault(Context context, String actionType, String targetKey) {
    String policyKey = getBaselinePolicyKeyForAction(actionType, targetKey);
    if (policyKey == null) {
      return false;
    }
    if ("baseline_vault_self".equals(policyKey)) {
      return true;
    }
    return isPolicyInBaselineVault(context, policyKey);
  }

  public static int getEffectiveDelayMinutesForAction(Context context, String actionType, String targetKey) {
    int generalDelay = getDelayMinutes(context);
    if (isActionInBaselineVault(context, actionType, targetKey)) {
      int baselineFloor = getBaselineFloorMinutes(context);
      return Math.max(generalDelay, baselineFloor);
    }
    return generalDelay;
  }

  public static long getEffectiveDelayMillisForAction(Context context, String actionType, String targetKey) {
    return TimeUnit.MINUTES.toMillis(getEffectiveDelayMinutesForAction(context, actionType, targetKey));
  }

  // --- Installation Control Mode (Off / Smart / Hard) ---

  public static int getInstallMode(Context context) {
    return getPrefs(context).getInt(KEY_INSTALL_MODE, INSTALL_MODE_SMART);
  }

  public static void setInstallModeDirect(Context context, int mode) {
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    if (mode == INSTALL_MODE_HARD) {
      dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS);
    } else {
      dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS);
    }

    if (mode == INSTALL_MODE_SMART) {
      snapshotCurrentPackagesAsApproved(context);
    }

    getPrefs(context).edit().putInt(KEY_INSTALL_MODE, mode).apply();
    removePendingChange(context, ACTION_TYPE_SET_INSTALL_MODE);
  }

  public static void snapshotCurrentPackagesAsApproved(Context context) {
    PackageManager pm = context.getPackageManager();
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    List<ApplicationInfo> apps = pm.getInstalledApplications(0);
    Set<String> approved = new HashSet<>();
    for (ApplicationInfo info : apps) {
      boolean suspended = false;
      if (Util.SDK_INT >= VERSION_CODES.N) {
        try {
          suspended = dpm.isPackageSuspended(admin, info.packageName);
        } catch (PackageManager.NameNotFoundException | IllegalArgumentException e) {
          Log.d(TAG, "isPackageSuspended check skipped for " + info.packageName + ": " + e.getMessage());
        }
      }
      if (!suspended) {
        approved.add(info.packageName);
      }
    }
    getPrefs(context).edit().putStringSet(KEY_APPROVED_PACKAGES, approved).apply();
  }

  public static void markPackageApproved(Context context, String packageName) {
    SharedPreferences prefs = getPrefs(context);
    Set<String> current = prefs.getStringSet(KEY_APPROVED_PACKAGES, new HashSet<>());
    Set<String> updated = new HashSet<>(current);
    updated.add(packageName);
    prefs.edit().putStringSet(KEY_APPROVED_PACKAGES, updated).apply();
  }

  public static void removePackageFromApproved(Context context, String packageName) {
    SharedPreferences prefs = getPrefs(context);
    Set<String> current = prefs.getStringSet(KEY_APPROVED_PACKAGES, new HashSet<>());
    if (current.contains(packageName)) {
      Set<String> updated = new HashSet<>(current);
      updated.remove(packageName);
      prefs.edit().putStringSet(KEY_APPROVED_PACKAGES, updated).apply();
    }
  }

  @TargetApi(VERSION_CODES.N)
  public static void onNewPackageInstalled(Context context, String packageName) {
    if (Util.SDK_INT < VERSION_CODES.N || TextUtils.isEmpty(packageName)) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    // Re-apply browser & Smart WebView policies so the new package also receives WebView rules
    applyBrowserAndWebViewPolicies(context);
    reconcileUnmanagedBrowsers(context);

    if (getInstallMode(context) != INSTALL_MODE_SMART) {
      return;
    }
    if (isExemptSystemPackage(context, packageName)) {
      markPackageApproved(context, packageName);
      return;
    }

    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    String[] failed = dpm.setPackagesSuspended(admin, new String[] {packageName}, true);
    if (failed != null && failed.length == 0) {
      Log.i(TAG, "Smart Mode auto-suspended newly installed package: " + packageName);
      notifySmartSuspended(context, packageName);
    }
  }

  /**
   * Master reconciliation pass run on service startup, periodic heartbeat, device boot, and UI
   * launch. Enforces DPC self-protection, Smart Mode package suspension, expires temporary app
   * unlock leases, and enforces scheduled focus/bedtime windows.
   */
  @TargetApi(VERSION_CODES.N)
  public static void reconcileSmartInstallPackages(Context context) {
    if (Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }

    enforceDpcSelfProtection(context);
    if (Util.isDeviceOwner(context) && getDelayMinutes(context) > 0) {
      applyUserRestrictionWithAutoTime(context, UserManager.DISALLOW_CONFIG_DATE_TIME, true);
    }
    reconcileExpiredLeases(context);
    reconcileScheduledWindow(context);
    reconcilePanicLock(context);
    reconcileUnmanagedBrowsers(context);
    reconcileDailyQuotas(context);
    reconcileAccessibilityTamperGuard(context);
    reconcilePrivateDns(context);
    checkAndNotifyZeroDelay(context);

    if (getInstallMode(context) != INSTALL_MODE_SMART) {
      return;
    }

    SharedPreferences prefs = getPrefs(context);
    if (!prefs.contains(KEY_APPROVED_PACKAGES)) {
      snapshotCurrentPackagesAsApproved(context);
      return;
    }

    Set<String> approved = prefs.getStringSet(KEY_APPROVED_PACKAGES, Collections.emptySet());
    PackageManager pm = context.getPackageManager();
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    List<ResolveInfo> launcherApps = getLauncherApps(pm);
    for (ResolveInfo res : launcherApps) {
      String pkg = res.activityInfo.packageName;
      if (approved.contains(pkg) || isExemptSystemPackage(context, pkg)) {
        continue;
      }
      try {
        if (!dpm.isPackageSuspended(admin, pkg)) {
          String[] failed = dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
          if (failed != null && failed.length == 0) {
            Log.i(TAG, "Smart Mode reconciliation suspended unapproved package: " + pkg);
            notifySmartSuspended(context, pkg);
          }
        }
      } catch (PackageManager.NameNotFoundException | IllegalArgumentException e) {
        Log.d(TAG, "isPackageSuspended check failed for " + pkg + ": " + e.getMessage());
      }
    }
  }

  // --- Temporary Unlock Leases ("Unlock for X Minutes" Auto-Relock) ---

  public static int getUnlockLeaseMinutes(Context context) {
    return getPrefs(context).getInt(KEY_UNLOCK_LEASE_MINUTES, 0);
  }

  public static void setUnlockLeaseMinutesDirect(Context context, int minutes) {
    getPrefs(context).edit().putInt(KEY_UNLOCK_LEASE_MINUTES, Math.max(0, minutes)).apply();
    removePendingChange(context, ACTION_TYPE_SET_LEASE_MINUTES);
  }

  public static void recordAppLease(Context context, String packageName, int leaseMinutes) {
    if (leaseMinutes <= 0) {
      SharedPreferences prefs = getPrefs(context);
      try {
        JSONObject leases = new JSONObject(prefs.getString(KEY_ACTIVE_LEASES_JSON, "{}"));
        if (leases.has(packageName)) {
          leases.remove(packageName);
          prefs.edit().putString(KEY_ACTIVE_LEASES_JSON, leases.toString()).apply();
        }
      } catch (JSONException e) {
        Log.w(TAG, "Failed reading leases JSON during lease removal for " + packageName, e);
      }
      return;
    }
    long expiresAt = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(leaseMinutes);
    SharedPreferences prefs = getPrefs(context);
    try {
      JSONObject leases = new JSONObject(prefs.getString(KEY_ACTIVE_LEASES_JSON, "{}"));
      leases.put(packageName, expiresAt);
      prefs.edit().putString(KEY_ACTIVE_LEASES_JSON, leases.toString()).apply();
      scheduleNextExactReconcileAlarm(context);
    } catch (JSONException e) {
      Log.e(TAG, "Failed to record app lease", e);
    }
  }

  public static void recordAppLeaseIfConfigured(Context context, String packageName) {
    recordAppLease(context, packageName, getUnlockLeaseMinutes(context));
  }

  @TargetApi(VERSION_CODES.N)
  public static void reconcileExpiredLeases(Context context) {
    SharedPreferences prefs = getPrefs(context);
    String raw = prefs.getString(KEY_ACTIVE_LEASES_JSON, "{}");
    try {
      JSONObject leases = new JSONObject(raw);
      if (leases.length() == 0) {
        return;
      }
      long now = System.currentTimeMillis();
      DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
      ComponentName admin = DeviceAdminReceiver.getComponentName(context);
      List<String> expiredKeys = new ArrayList<>();

      Iterator<String> keys = leases.keys();
      while (keys.hasNext()) {
        String pkg = keys.next();
        long expiresAt = leases.optLong(pkg, 0L);
        if (now >= expiresAt) {
          dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
          removePackageFromApproved(context, pkg);
          expiredKeys.add(pkg);
          Log.i(TAG, "Temporary unlock lease expired; re-suspended: " + pkg);
        }
      }
      if (!expiredKeys.isEmpty()) {
        for (String k : expiredKeys) {
          leases.remove(k);
        }
        prefs.edit().putString(KEY_ACTIVE_LEASES_JSON, leases.toString()).apply();
      }
    } catch (JSONException e) {
      Log.e(TAG, "Failed to reconcile expired leases", e);
    }
  }

  // --- Scheduled Focus / Bedtime Windows ---

  public static boolean isScheduleEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_SCHEDULE_ENABLED, false);
  }

  public static void setScheduleEnabledDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_SCHEDULE_ENABLED, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_SCHEDULE_ENABLED);
    reconcileScheduledWindow(context);
    scheduleNextExactReconcileAlarm(context);
  }

  public static int getScheduleStartMinute(Context context) {
    return getPrefs(context).getInt(KEY_SCHEDULE_START_MINUTE_OF_DAY, 22 * 60);
  }

  public static int getScheduleEndMinute(Context context) {
    return getPrefs(context).getInt(KEY_SCHEDULE_END_MINUTE_OF_DAY, 7 * 60);
  }

  public static void setScheduleWindowMinutesDirect(Context context, int startMin, int endMin) {
    getPrefs(context)
        .edit()
        .putInt(KEY_SCHEDULE_START_MINUTE_OF_DAY, startMin)
        .putInt(KEY_SCHEDULE_END_MINUTE_OF_DAY, endMin)
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_SCHEDULE_HOURS);
    reconcileScheduledWindow(context);
    scheduleNextExactReconcileAlarm(context);
  }

  public static Set<String> getScheduledPackages(Context context) {
    return new HashSet<>(
        getPrefs(context).getStringSet(KEY_SCHEDULE_PACKAGES, Collections.emptySet()));
  }

  public static void setScheduledPackagesDirect(Context context, Set<String> packages) {
    Set<String> prev = getScheduledPackages(context);
    getPrefs(context).edit().putStringSet(KEY_SCHEDULE_PACKAGES, new HashSet<>(packages)).apply();
    removePendingChange(context, ACTION_TYPE_SET_SCHEDULE_PACKAGES);

    // If any packages were removed while suspended by schedule, unsuspend them
    if (Util.SDK_INT >= VERSION_CODES.N) {
      SharedPreferences prefs = getPrefs(context);
      Set<String> suspendedBySchedule =
          new HashSet<>(
              prefs.getStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, Collections.emptySet()));
      DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
      ComponentName admin = DeviceAdminReceiver.getComponentName(context);
      for (String removedPkg : prev) {
        if (!packages.contains(removedPkg) && suspendedBySchedule.contains(removedPkg)) {
          dpm.setPackagesSuspended(admin, new String[] {removedPkg}, false);
          suspendedBySchedule.remove(removedPkg);
        }
      }
      prefs.edit().putStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, suspendedBySchedule).apply();
    }
    reconcileScheduledWindow(context);
  }

  public static boolean isCurrentlyInScheduledWindow(Context context) {
    if (!isScheduleEnabled(context)) {
      return false;
    }
    Calendar cal = Calendar.getInstance();
    int currentMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
    int startMin = getScheduleStartMinute(context);
    int endMin = getScheduleEndMinute(context);

    if (startMin == endMin) {
      return true;
    } else if (startMin < endMin) {
      return currentMin >= startMin && currentMin < endMin;
    } else {
      return currentMin >= startMin || currentMin < endMin;
    }
  }

  @TargetApi(VERSION_CODES.N)
  public static void reconcileScheduledWindow(Context context) {
    if (Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    Set<String> activeScheduledPkgs = new HashSet<>();
    if (isCurrentlyInScheduledWindow(context)) {
      activeScheduledPkgs.addAll(getScheduledPackages(context));
    }
    for (NamedSchedule ns : getNamedSchedules(context)) {
      if (ns.enabled && ns.isCurrentlyActiveNow()) {
        activeScheduledPkgs.addAll(ns.packages);
      }
    }

    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    Set<String> suspendedBySchedule =
        new HashSet<>(
            prefs.getStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, Collections.emptySet()));

    // Unsuspend any package that was previously suspended by schedule but is no longer in an active window
    Set<String> toUnsuspend = new HashSet<>(suspendedBySchedule);
    toUnsuspend.removeAll(activeScheduledPkgs);
    for (String pkg : toUnsuspend) {
      dpm.setPackagesSuspended(admin, new String[] {pkg}, false);
      suspendedBySchedule.remove(pkg);
    }

    // Suspend packages in any currently active schedule window
    for (String pkg : activeScheduledPkgs) {
      try {
        if (!dpm.isPackageSuspended(admin, pkg)) {
          dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
          suspendedBySchedule.add(pkg);
        }
      } catch (PackageManager.NameNotFoundException | IllegalArgumentException e) {
        Log.w(TAG, "Failed suspending scheduled pkg: " + pkg, e);
      }
    }
    prefs.edit().putStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, suspendedBySchedule).apply();
  }

  // --- Browser & WebView Enterprise Hardening ---

  public static boolean isBrowserIncognitoDisabled(Context context) {
    return getPrefs(context).getBoolean(KEY_BROWSER_DISABLE_INCOGNITO, false);
  }

  public static boolean isBrowserSafeSearchForced(Context context) {
    return getPrefs(context).getBoolean(KEY_BROWSER_SAFE_SEARCH, false);
  }

  public static boolean isBrowserHistoryLocked(Context context) {
    return getPrefs(context).getBoolean(KEY_BROWSER_LOCK_HISTORY, false);
  }

  public static String getBrowserUrlBlocklistRaw(Context context) {
    return getPrefs(context).getString(KEY_BROWSER_URL_BLOCKLIST, "");
  }

  public static List<String> getBrowserUrlBlocklist(Context context) {
    String raw = getBrowserUrlBlocklistRaw(context);
    List<String> list = new ArrayList<>();
    if (!TextUtils.isEmpty(raw)) {
      for (String part : raw.split("[,\\n\\r]+")) {
        String trimmed = part.trim();
        if (!trimmed.isEmpty()) {
          list.add(trimmed);
        }
      }
    }
    return list;
  }

  public static boolean isSmartWebViewEnforcementEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_SMART_WEBVIEW_ENFORCEMENT, false);
  }

  public static boolean isBlockInAppBrowsersEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_BLOCK_IN_APP_BROWSERS, false);
  }

  public static boolean isLockDefaultBrowserEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_LOCK_DEFAULT_BROWSER, false);
  }

  public static void setBrowserPolicyBooleanDirect(
      Context context, String policyKey, boolean enabled) {
    getPrefs(context).edit().putBoolean(policyKey, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_BROWSER_POLICY + ":" + policyKey);
    if (KEY_LOCK_DEFAULT_BROWSER.equals(policyKey)) {
      updatePersistentDefaultBrowserLock(context, enabled);
    } else {
      applyBrowserAndWebViewPolicies(context);
    }
  }

  public static void setBrowserUrlBlocklistDirect(Context context, String rawList) {
    getPrefs(context).edit().putString(KEY_BROWSER_URL_BLOCKLIST, rawList.trim()).apply();
    removePendingChange(context, ACTION_TYPE_SET_URL_BLOCKLIST);
    applyBrowserAndWebViewPolicies(context);
  }

  public static String getBrowserIncognitoKey() {
    return KEY_BROWSER_DISABLE_INCOGNITO;
  }

  public static String getBrowserSafeSearchKey() {
    return KEY_BROWSER_SAFE_SEARCH;
  }

  public static final int YOUTUBE_RESTRICT_OFF = 0;
  public static final int YOUTUBE_RESTRICT_MODERATE = 1;
  public static final int YOUTUBE_RESTRICT_STRICT = 2;

  public static int getYouTubeRestrictedMode(Context context) {
    return getPrefs(context).getInt(KEY_YOUTUBE_RESTRICTED_MODE, YOUTUBE_RESTRICT_OFF);
  }

  public static void setYouTubeRestrictedModeDirect(Context context, int mode) {
    getPrefs(context).edit().putInt(KEY_YOUTUBE_RESTRICTED_MODE, mode).apply();
    removePendingChange(context, ACTION_TYPE_SET_YOUTUBE_RESTRICT);
    applyBrowserAndWebViewPolicies(context);
  }

  public static void requestSetYouTubeRestrictedMode(Context context, int newMode) {
    int currentMode = getYouTubeRestrictedMode(context);
    if (newMode == currentMode) {
      return;
    }
    boolean tightening = (newMode > currentMode);
    if (tightening && isInstantTighteningAllowed(context)) {
      setYouTubeRestrictedModeDirect(context, newMode);
      return;
    }
    long delayMinutes = getEffectiveDelayMinutesForAction(context, ACTION_TYPE_SET_YOUTUBE_RESTRICT, "");
    if (delayMinutes == 0) {
      setYouTubeRestrictedModeDirect(context, newMode);
      return;
    }
    String label;
    switch (newMode) {
      case YOUTUBE_RESTRICT_MODERATE:
        label = "Moderate";
        break;
      case YOUTUBE_RESTRICT_STRICT:
        label = "Strict";
        break;
      default:
        label = "Off";
        break;
    }
    String desc = context.getString(R.string.self_control_pending_youtube_restrict, label);
    queuePendingChange(
        context, ACTION_TYPE_SET_YOUTUBE_RESTRICT, "", String.valueOf(newMode), desc);
  }

  // --- VPN Security & Lockdown Guard ---
  public static final String VPN_GUARD_MODE_OFF = "off";
  public static final String VPN_GUARD_MODE_BLOCK_ALL = "block_all";
  public static final String VPN_GUARD_MODE_ALWAYS_ON = "always_on";

  public static String getVpnGuardMode(Context context) {
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    try {
      String alwaysOn = dpm.getAlwaysOnVpnPackage(admin);
      if (!TextUtils.isEmpty(alwaysOn)) {
        return VPN_GUARD_MODE_ALWAYS_ON;
      }
    } catch (Exception e) {
      Log.d(TAG, "getAlwaysOnVpnPackage call failed: " + e.getMessage());
    }
    Bundle restrictions = dpm.getUserRestrictions(admin);
    if (restrictions.getBoolean(UserManager.DISALLOW_CONFIG_VPN, false)) {
      return VPN_GUARD_MODE_BLOCK_ALL;
    }
    return getPrefs(context).getString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_OFF);
  }

  public static String getAlwaysOnVpnPackage(Context context) {
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    try {
      String alwaysOn = dpm.getAlwaysOnVpnPackage(admin);
      if (!TextUtils.isEmpty(alwaysOn)) {
        return alwaysOn;
      }
    } catch (Exception e) {
      Log.d(TAG, "getAlwaysOnVpnPackage query failed: " + e.getMessage());
    }
    return getPrefs(context).getString(KEY_ALWAYS_ON_VPN_PACKAGE, null);
  }

  public static void setVpnGuardDirect(Context context, String mode, String targetPkg) {
    removePendingChange(context, ACTION_TYPE_SET_VPN_GUARD);
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (VPN_GUARD_MODE_ALWAYS_ON.equals(mode) && !TextUtils.isEmpty(targetPkg)) {
      try {
        dpm.setAlwaysOnVpnPackage(admin, targetPkg, /* lockdownEnabled */ true);
      } catch (Exception e) {
        Log.e(TAG, "Error setting always on vpn package " + targetPkg, e);
      }
      try {
        dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_VPN);
      } catch (Exception e) {
        Log.e(TAG, "Error adding DISALLOW_CONFIG_VPN", e);
      }
      getPrefs(context)
          .edit()
          .putString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_ALWAYS_ON)
          .putString(KEY_ALWAYS_ON_VPN_PACKAGE, targetPkg)
          .apply();
    } else if (VPN_GUARD_MODE_BLOCK_ALL.equals(mode)) {
      try {
        dpm.setAlwaysOnVpnPackage(admin, null, false);
      } catch (Exception e) {
        Log.w(TAG, "Could not clear always-on VPN package", e);
      }
      try {
        dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_VPN);
      } catch (Exception e) {
        Log.e(TAG, "Error adding DISALLOW_CONFIG_VPN", e);
      }
      getPrefs(context)
          .edit()
          .putString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_BLOCK_ALL)
          .remove(KEY_ALWAYS_ON_VPN_PACKAGE)
          .apply();
    } else {
      try {
        dpm.setAlwaysOnVpnPackage(admin, null, false);
      } catch (Exception e) {
        Log.w(TAG, "Could not clear always-on VPN package", e);
      }
      try {
        dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_VPN);
      } catch (Exception e) {
        Log.e(TAG, "Error clearing DISALLOW_CONFIG_VPN", e);
      }
      getPrefs(context)
          .edit()
          .putString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_OFF)
          .remove(KEY_ALWAYS_ON_VPN_PACKAGE)
          .apply();
    }
  }

  public static void requestSetVpnGuard(Context context, String mode, String targetPkg) {
    String currentMode = getVpnGuardMode(context);
    String currentPkg = getAlwaysOnVpnPackage(context);
    if (TextUtils.equals(currentMode, mode) && TextUtils.equals(currentPkg, targetPkg)) {
      return;
    }
    boolean isCurrentRelaxed = VPN_GUARD_MODE_OFF.equals(currentMode);
    boolean isNewTight =
        VPN_GUARD_MODE_BLOCK_ALL.equals(mode) || VPN_GUARD_MODE_ALWAYS_ON.equals(mode);
    boolean tightening = isCurrentRelaxed && isNewTight;

    if (tightening && isInstantTighteningAllowed(context)) {
      setVpnGuardDirect(context, mode, targetPkg);
      return;
    }
    long delayMinutes = getEffectiveDelayMinutesForAction(context, ACTION_TYPE_SET_VPN_GUARD, "");
    if (delayMinutes == 0) {
      setVpnGuardDirect(context, mode, targetPkg);
      return;
    }
    String payload = mode + (targetPkg != null ? (":" + targetPkg) : "");
    String desc;
    if (VPN_GUARD_MODE_ALWAYS_ON.equals(mode)) {
      String appLabel = getAppLabel(context, targetPkg);
      desc = "Enforce Always-On VPN with Lockdown (" + appLabel + ")";
    } else if (VPN_GUARD_MODE_BLOCK_ALL.equals(mode)) {
      desc = "Block All Third-Party VPNs (DISALLOW_CONFIG_VPN)";
    } else {
      desc = "Unlock VPN Configuration (Turn Off VPN Guard)";
    }
    queuePendingChange(context, ACTION_TYPE_SET_VPN_GUARD, "", payload, desc);
  }

  public static String getBrowserLockHistoryKey() {
    return KEY_BROWSER_LOCK_HISTORY;
  }

  public static String getSmartWebViewEnforcementKey() {
    return KEY_SMART_WEBVIEW_ENFORCEMENT;
  }

  public static String getBlockInAppBrowsersKey() {
    return KEY_BLOCK_IN_APP_BROWSERS;
  }

  public static boolean isEdgePluckyEnforced(Context context) {
    return getPrefs(context).getBoolean(KEY_EDGE_PLUCKY_ENFORCED, false);
  }

  public static String getEdgePluckyKey() {
    return KEY_EDGE_PLUCKY_ENFORCED;
  }

  public static String getLockDefaultBrowserKey() {
    return KEY_LOCK_DEFAULT_BROWSER;
  }

  public static String getBrowserDohMode(Context context) {
    return getPrefs(context).getString(KEY_BROWSER_DOH_MODE, "off");
  }

  public static String getBrowserDohTemplate(Context context) {
    return getPrefs(context)
        .getString(KEY_BROWSER_DOH_TEMPLATE, "https://family.cloudflare-dns.com/dns-query");
  }

  public static void setBrowserDohDirect(Context context, String mode, String template) {
    getPrefs(context)
        .edit()
        .putString(KEY_BROWSER_DOH_MODE, mode != null ? mode : "secure")
        .putString(KEY_BROWSER_DOH_TEMPLATE, template != null ? template : "")
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_BROWSER_DOH);
    applyBrowserAndWebViewPolicies(context);
  }

  public static List<String> getCustomBrowserExtensions(Context context) {
    String raw = getCustomBrowserExtensionsRaw(context);
    if (TextUtils.isEmpty(raw)) {
      return Collections.emptyList();
    }
    List<String> list = new ArrayList<>();
    for (String item : raw.split("[\n,]")) {
      String trimmed = item.trim();
      if (!trimmed.isEmpty()) {
        list.add(trimmed);
      }
    }
    return list;
  }

  public static String getCustomBrowserExtensionsRaw(Context context) {
    String raw = getPrefs(context).getString(KEY_CUSTOM_BROWSER_EXTENSIONS, "");
    if (raw.contains("nemgienpeebhleeegccbofplfafcbbhl")
        || raw.contains("mbiehjpzjnckjbpegnahbjgeddpmeigj")) {
      raw =
          raw.replace("nemgienpeebhleeegccbofplfafcbbhl", "mbiehjpcjnckjbpegnahbjgeddpmeigj")
              .replace("mbiehjpzjnckjbpegnahbjgeddpmeigj", "mbiehjpcjnckjbpegnahbjgeddpmeigj");
      getPrefs(context).edit().putString(KEY_CUSTOM_BROWSER_EXTENSIONS, raw).apply();
    }
    return raw;
  }

  public static void setCustomBrowserExtensionsDirect(Context context, String raw) {
    getPrefs(context)
        .edit()
        .putString(KEY_CUSTOM_BROWSER_EXTENSIONS, raw != null ? raw.trim() : "")
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_BROWSER_EXTENSIONS);
    applyBrowserAndWebViewPolicies(context);
  }

  // --- Optional Shorts/Reels, Keyword & Settings Section Guard ---

  public static boolean isAccessibilityGuardServiceEnabled(Context context) {
    String enabledServices =
        Settings.Secure.getString(
            context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    if (TextUtils.isEmpty(enabledServices)) {
      return false;
    }
    String expected =
        new ComponentName(context, SelfControlAccessibilityService.class).flattenToString();
    String expectedShort =
        new ComponentName(context, SelfControlAccessibilityService.class).flattenToShortString();
    return enabledServices.contains(expected) || enabledServices.contains(expectedShort);
  }

  /**
   * Returns true only when CoreDPC's Accessibility Service is both configured ON in Android Settings
   * and actively bound and running in memory.
   */
  public static boolean isAccessibilityGuardServiceRunning(Context context) {
    return isAccessibilityGuardServiceEnabled(context)
        && SelfControlAccessibilityService.isServiceConnected();
  }

  public static boolean isShortsAndReelsBlocked(Context context) {
    return getPrefs(context).getBoolean(KEY_BLOCK_SHORTS_REELS, false);
  }

  public static void setShortsAndReelsBlockedDirect(Context context, boolean blocked) {
    getPrefs(context).edit().putBoolean(KEY_BLOCK_SHORTS_REELS, blocked).apply();
    removePendingChange(context, ACTION_TYPE_SET_SHORTS_REELS);
    applyBrowserAndWebViewPolicies(context);
  }

  public static String getBlockedKeywordsRaw(Context context) {
    return getPrefs(context).getString(KEY_BLOCKED_KEYWORDS, "");
  }

  public static List<String> getBlockedKeywords(Context context) {
    String raw = getBlockedKeywordsRaw(context);
    List<String> list = new ArrayList<>();
    if (!TextUtils.isEmpty(raw)) {
      for (String part : raw.split("[,\\n\\r]+")) {
        String trimmed = part.trim().toLowerCase();
        if (!trimmed.isEmpty()) {
          list.add(trimmed);
        }
      }
    }
    return list;
  }

  public static void setBlockedKeywordsDirect(Context context, String rawKeywords) {
    getPrefs(context).edit().putString(KEY_BLOCKED_KEYWORDS, rawKeywords.trim()).apply();
    removePendingChange(context, ACTION_TYPE_SET_BLOCKED_KEYWORDS);
  }

  public static boolean isTelegramAdultShieldEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_TELEGRAM_ADULT_SHIELD, false);
  }

  public static void setTelegramAdultShieldEnabledDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_TELEGRAM_ADULT_SHIELD, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_TELEGRAM_SHIELD);
    applyBrowserAndWebViewPolicies(context);
  }

  public static boolean isTelegramGlobalSearchBlocked(Context context) {
    return getPrefs(context).getBoolean(KEY_TELEGRAM_BLOCK_GLOBAL_SEARCH, false);
  }

  public static void setTelegramGlobalSearchBlockedDirect(Context context, boolean blocked) {
    getPrefs(context).edit().putBoolean(KEY_TELEGRAM_BLOCK_GLOBAL_SEARCH, blocked).apply();
    removePendingChange(context, ACTION_TYPE_SET_TELEGRAM_GLOBAL_SEARCH);
  }

  public static String getTelegramWhitelistRaw(Context context) {
    return getPrefs(context).getString(KEY_TELEGRAM_WHITELIST, "");
  }

  public static List<String> getTelegramWhitelist(Context context) {
    String raw = getTelegramWhitelistRaw(context);
    List<String> list = new ArrayList<>();
    if (!TextUtils.isEmpty(raw)) {
      for (String part : raw.split("[,\\n\\r]+")) {
        String trimmed = part.trim().toLowerCase();
        if (!trimmed.isEmpty()) {
          list.add(trimmed);
        }
      }
    }
    return list;
  }

  public static void setTelegramWhitelistDirect(Context context, String rawWhitelist) {
    getPrefs(context).edit().putString(KEY_TELEGRAM_WHITELIST, rawWhitelist.trim()).apply();
    removePendingChange(context, ACTION_TYPE_SET_TELEGRAM_WHITELIST);
  }

  public static boolean isBuiltinAdultPackEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_BUILTIN_ADULT_PACK_ENABLED, false);
  }

  public static void setBuiltinAdultPackEnabledDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_BUILTIN_ADULT_PACK_ENABLED, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_BUILTIN_ADULT_PACK);
    applyBrowserAndWebViewPolicies(context);
  }

  public static boolean isPackSubAdultDomainsEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_PACK_SUB_ADULT_DOMAINS, true);
  }

  public static boolean isPackSubPerformersEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_PACK_SUB_PERFORMERS, true);
  }

  public static boolean isPackSubProxiesEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_PACK_SUB_PROXIES, true);
  }

  public static boolean isPackSubAiNsfwEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_PACK_SUB_AI_NSFW, true);
  }

  public static boolean isPackSubAnonViewersEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_PACK_SUB_ANON_VIEWERS, true);
  }

  public static void setPackSubCategoriesDirect(
      Context context,
      boolean adultDomains,
      boolean performers,
      boolean proxies,
      boolean aiNsfw,
      boolean anonViewers) {
    getPrefs(context)
        .edit()
        .putBoolean(KEY_PACK_SUB_ADULT_DOMAINS, adultDomains)
        .putBoolean(KEY_PACK_SUB_PERFORMERS, performers)
        .putBoolean(KEY_PACK_SUB_PROXIES, proxies)
        .putBoolean(KEY_PACK_SUB_AI_NSFW, aiNsfw)
        .putBoolean(KEY_PACK_SUB_ANON_VIEWERS, anonViewers)
        .apply();
    sLastBuiltinPackConfigSignature = null;
    removePendingChange(context, ACTION_TYPE_SET_PACK_SUB_CATEGORIES);
    applyBrowserAndWebViewPolicies(context);
  }

  public static String getBuiltinPackExceptionsRaw(Context context) {
    return getPrefs(context).getString(KEY_BUILTIN_PACK_EXCEPTIONS, "");
  }

  public static Set<String> getBuiltinPackExceptionsSet(Context context) {
    String raw = getBuiltinPackExceptionsRaw(context);
    Set<String> set = new HashSet<>();
    if (!TextUtils.isEmpty(raw)) {
      for (String part : raw.split("[,\\n\\r]+")) {
        String trimmed = part.trim().toLowerCase(Locale.ROOT);
        if (!trimmed.isEmpty()) {
          set.add(trimmed);
        }
      }
    }
    return set;
  }

  public static void setBuiltinPackExceptionsDirect(Context context, String rawExceptions) {
    getPrefs(context).edit().putString(KEY_BUILTIN_PACK_EXCEPTIONS, rawExceptions.trim()).apply();
    sLastBuiltinPackConfigSignature = null;
    removePendingChange(context, ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS);
    applyBrowserAndWebViewPolicies(context);
  }

  public static boolean isBuiltinPackDomainsAsKeywordsEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_BUILTIN_PACK_DOMAIN_AS_KEYWORDS, true);
  }

  public static void setBuiltinPackDomainsAsKeywordsDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_BUILTIN_PACK_DOMAIN_AS_KEYWORDS, enabled).apply();
    sLastBuiltinPackConfigSignature = null;
  }

  public static boolean isUrlBlocklistAsKeywordsEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_URL_BLOCKLIST_AS_KEYWORDS, false);
  }

  public static void setUrlBlocklistAsKeywordsDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_URL_BLOCKLIST_AS_KEYWORDS, enabled).apply();
  }

  public static String getBuiltinPackConfigSignature(Context context) {
    return isPackSubAdultDomainsEnabled(context)
        + ":"
        + isPackSubPerformersEnabled(context)
        + ":"
        + isPackSubProxiesEnabled(context)
        + ":"
        + isPackSubAiNsfwEnabled(context)
        + ":"
        + isPackSubAnonViewersEnabled(context)
        + ":"
        + isBuiltinPackDomainsAsKeywordsEnabled(context)
        + ":"
        + getBuiltinPackExceptionsRaw(context);
  }

  private static void appendJsonArrayToSet(JSONObject obj, String key, Set<String> out, Set<String> exceptions) {
    JSONArray arr = obj.optJSONArray(key);
    if (arr != null) {
      for (int i = 0; i < arr.length(); i++) {
        String v = arr.optString(i, "");
        if (!v.isEmpty() && (exceptions == null || !exceptions.contains(v))) {
          out.add(v);
        }
      }
    }
  }

  private static void appendJsonArrayToList(JSONObject obj, String key, List<String> out, Set<String> exceptions) {
    JSONArray arr = obj.optJSONArray(key);
    if (arr != null) {
      for (int i = 0; i < arr.length(); i++) {
        String v = arr.optString(i, "");
        if (!v.isEmpty() && (exceptions == null || !exceptions.contains(v))) {
          out.add(v);
        }
      }
    }
  }

  private static final Set<String> SYSTEM_BENIGN_KEYWORDS =
      new HashSet<>(
          Arrays.asList(
              "home", "back", "next", "more", "menu", "info", "help", "free", "open", "play",
              "view", "page", "site", "main", "work", "time", "chat", "news", "mail", "file",
              "save", "edit", "copy", "link", "send", "call", "text", "read", "find", "book",
              "note", "apps", "data", "wifi", "sync", "dark", "lock", "safe", "test", "core",
              "search", "settings", "account", "support", "start", "phone", "delay", "move",
              "hide", "power", "private", "now", "net", "land", "men", "adult", "alt", "angel",
              "aurora", "bedroom", "bun", "crypt", "dim", "din", "dispute", "east", "express",
              "firefly", "freedom", "gauge", "herein", "homestead", "lender", "literally",
              "mandatory", "maxim", "moral", "mysterious", "nifty", "onion", "orca", "pan",
              "passion", "pawn", "plush", "pluto", "polaris", "priced", "prior", "proxy", "pub",
              "radical", "recipe", "restrict", "ribbon", "google", "youtube", "android", "chrome",
              "facebook", "articles", "article", "signup", "signin", "login", "tools", "users",
              "user", "profiles", "profile", "projects", "project", "groups", "group", "styles",
              "style", "previews", "preview", "redirects", "redirect", "recruits", "recruit",
              "ranks", "rank", "rabbits", "rabbit", "queens", "queen", "lyrics", "lyric",
              "lives", "life", "exits", "exit", "creatives", "creative", "clicks", "click",
              "auctions", "auction", "animals", "animal", "shared", "share", "hosted", "host",
              "stats", "stat", "thumbs", "thumb", "women", "woman", "openx", "badoo", "celeb",
              "deeper", "avalon", "best10", "skype", "imgur", "comodo", "fantasti", "fantastic",
              "fastsurf", "fastpic", "fastpics", "faithweb", "list"));

  public static boolean isBenignSystemKeyword(String word) {
    if (word == null) {
      return true;
    }
    return SYSTEM_BENIGN_KEYWORDS.contains(word.trim().toLowerCase(Locale.ROOT));
  }

  private static void appendJsonArrayToCsv(
      JSONObject obj,
      String key,
      StringBuilder sb,
      Set<String> exceptions,
      Set<String> excludedDomainStems) {
    JSONArray arr = obj.optJSONArray(key);
    if (arr != null) {
      for (int i = 0; i < arr.length(); i++) {
        String k = arr.optString(i, "").trim().toLowerCase(Locale.ROOT);
        if (!k.isEmpty()
            && !exceptions.contains(k)
            && !SYSTEM_BENIGN_KEYWORDS.contains(k)
            && (excludedDomainStems == null || !excludedDomainStems.contains(k))) {
          if (sb.length() > 0) {
            sb.append(',');
          }
          sb.append(k);
        }
      }
    }
  }

  private static synchronized void ensureBuiltinAdultPackLoaded(Context context) {
    String sig = getBuiltinPackConfigSignature(context);
    if (sCachedBuiltinDomains != null
        && sCachedBuiltinRootDomains != null
        && sCachedBuiltinSubdomains != null
        && sCachedBuiltinSubstrings != null
        && sCachedBuiltinKeywordsCsv != null
        && TextUtils.equals(sig, sLastBuiltinPackConfigSignature)) {
      return;
    }
    List<String> domains = new ArrayList<>();
    Set<String> roots = new HashSet<>(8000);
    Set<String> subdomains = new HashSet<>(2000);
    List<String> substrings = new ArrayList<>(150);
    StringBuilder kwBuilder = new StringBuilder();
    Set<String> exceptions = getBuiltinPackExceptionsSet(context);

    try {
      if (sCachedPackJson == null) {
        try (InputStream is =
                context.getResources().openRawResource(R.raw.builtin_adult_pack);
            BufferedReader reader =
                new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
          StringBuilder b64 = new StringBuilder();
          String line;
          while ((line = reader.readLine()) != null) {
            b64.append(line.trim());
          }
          String jsonStr =
              new String(Base64.decode(b64.toString(), Base64.DEFAULT), StandardCharsets.UTF_8);
          sCachedPackJson = new JSONObject(jsonStr);
        }
      }

      boolean subAdult = isPackSubAdultDomainsEnabled(context);
      boolean subPerf = isPackSubPerformersEnabled(context);
      boolean subProxy = isPackSubProxiesEnabled(context);
      boolean subAi = isPackSubAiNsfwEnabled(context);
      boolean subViewers = isPackSubAnonViewersEnabled(context);
      boolean domainsAsKeywords = isBuiltinPackDomainsAsKeywordsEnabled(context);

      if (subAdult || subProxy || subAi || subViewers) {
        appendJsonArrayToList(sCachedPackJson, "domains", domains, exceptions);
      }
      if (subAdult) {
        appendJsonArrayToSet(sCachedPackJson, "roots", roots, exceptions);
        appendJsonArrayToSet(sCachedPackJson, "subdomains", subdomains, exceptions);
        if (domainsAsKeywords) {
          appendJsonArrayToList(sCachedPackJson, "substrings", substrings, exceptions);
        }
      }
      Set<String> excludedDomainStems = null;
      if (!domainsAsKeywords) {
        // When Domain-as-Keywords is OFF, exclude single-word domain stems from "keywords"
        // so domains are only blocked when visited as URLs, while keeping performer names & phrases.
        excludedDomainStems = new HashSet<>(4500);
        JSONArray rArr = sCachedPackJson.optJSONArray("roots");
        if (rArr != null) {
          for (int i = 0; i < rArr.length(); i++) {
            String r = rArr.optString(i, "");
            int dot = r.indexOf('.');
            if (dot > 0) {
              excludedDomainStems.add(r.substring(0, dot).toLowerCase(Locale.ROOT));
            }
          }
        }
      }
      if (subPerf) {
        appendJsonArrayToCsv(
            sCachedPackJson, "keywords", kwBuilder, exceptions, excludedDomainStems);
      }
      if (subProxy) {
        appendJsonArrayToSet(sCachedPackJson, "proxy_roots", roots, exceptions);
        appendJsonArrayToSet(sCachedPackJson, "proxy_subs", subdomains, exceptions);
        if (domainsAsKeywords) {
          appendJsonArrayToList(sCachedPackJson, "proxy_substrings", substrings, exceptions);
        }
        appendJsonArrayToCsv(sCachedPackJson, "proxy_keywords", kwBuilder, exceptions, null);
      }
      if (subAi) {
        appendJsonArrayToSet(sCachedPackJson, "ai_roots", roots, exceptions);
        appendJsonArrayToSet(sCachedPackJson, "ai_subs", subdomains, exceptions);
        if (domainsAsKeywords) {
          appendJsonArrayToList(sCachedPackJson, "ai_substrings", substrings, exceptions);
        }
        appendJsonArrayToCsv(sCachedPackJson, "ai_keywords", kwBuilder, exceptions, null);
      }
      if (subViewers) {
        appendJsonArrayToSet(sCachedPackJson, "viewer_roots", roots, exceptions);
        appendJsonArrayToSet(sCachedPackJson, "viewer_subs", subdomains, exceptions);
        if (domainsAsKeywords) {
          appendJsonArrayToList(sCachedPackJson, "viewer_substrings", substrings, exceptions);
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed to load builtin_adult_pack", e);
    }
    sCachedBuiltinDomains = Collections.unmodifiableList(domains);
    sCachedBuiltinRootDomains = Collections.unmodifiableSet(roots);
    sCachedBuiltinSubdomains = Collections.unmodifiableSet(subdomains);
    sCachedBuiltinSubstrings = Collections.unmodifiableList(substrings);
    sCachedBuiltinKeywordsCsv = kwBuilder.toString();
    sLastBuiltinPackConfigSignature = sig;
  }

  public static List<String> getBuiltinAdultPackDomains(Context context) {
    ensureBuiltinAdultPackLoaded(context);
    return sCachedBuiltinDomains;
  }

  public static Set<String> getBuiltinAdultPackRootDomains(Context context) {
    ensureBuiltinAdultPackLoaded(context);
    return sCachedBuiltinRootDomains;
  }

  public static Set<String> getBuiltinAdultPackSubdomains(Context context) {
    ensureBuiltinAdultPackLoaded(context);
    return sCachedBuiltinSubdomains;
  }

  public static List<String> getBuiltinAdultPackSubstrings(Context context) {
    ensureBuiltinAdultPackLoaded(context);
    return sCachedBuiltinSubstrings;
  }

  public static String getBuiltinAdultPackKeywordsCsv(Context context) {
    ensureBuiltinAdultPackLoaded(context);
    return sCachedBuiltinKeywordsCsv;
  }

  // --- Known Bypass Catalog (Browsers, In-App WebViews, OEM Killers, Assistant, Instant Apps) ---
  private static JSONObject sCachedBypassCatalogJson;
  private static Set<String> sCachedAllKnownBrowsers;
  private static Set<String> sCachedInAppBrowserActivities;
  private static Set<String> sCachedOemKillerActivities;
  private static Set<String> sCachedAssistantSearchActivities;
  private static Set<String> sCachedInstantAppActivities;
  private static Set<String> sCachedYoutubeSettingsActivities;

  private static synchronized void ensureBypassCatalogLoaded(Context context) {
    if (sCachedBypassCatalogJson != null) {
      return;
    }
    Set<String> browsers = new HashSet<>(Arrays.asList(KNOWN_UNMANAGED_OR_PROXY_BROWSERS));
    Set<String> inApp = new HashSet<>(200);
    Set<String> oem = new HashSet<>(30);
    Set<String> assistant = new HashSet<>(30);
    Set<String> instant = new HashSet<>(15);
    Set<String> yt = new HashSet<>(10);

    try {
      try (InputStream is = context.getResources().openRawResource(R.raw.known_bypass_catalog);
          BufferedReader reader =
              new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
          sb.append(line);
        }
        sCachedBypassCatalogJson = new JSONObject(sb.toString());
      }
      appendJsonArrayToSet(sCachedBypassCatalogJson, "unmanaged_browsers", browsers, null);
      appendJsonArrayToSet(sCachedBypassCatalogJson, "in_app_browser_activities", inApp, null);
      appendJsonArrayToSet(sCachedBypassCatalogJson, "oem_killer_activities", oem, null);
      appendJsonArrayToSet(sCachedBypassCatalogJson, "assistant_search_activities", assistant, null);
      appendJsonArrayToSet(sCachedBypassCatalogJson, "instant_app_activities", instant, null);
      appendJsonArrayToSet(sCachedBypassCatalogJson, "youtube_settings_activities", yt, null);
    } catch (Exception e) {
      Log.w(TAG, "Failed to load known_bypass_catalog", e);
    }
    sCachedAllKnownBrowsers = Collections.unmodifiableSet(browsers);
    sCachedInAppBrowserActivities = Collections.unmodifiableSet(inApp);
    sCachedOemKillerActivities = Collections.unmodifiableSet(oem);
    sCachedAssistantSearchActivities = Collections.unmodifiableSet(assistant);
    sCachedInstantAppActivities = Collections.unmodifiableSet(instant);
    sCachedYoutubeSettingsActivities = Collections.unmodifiableSet(yt);
  }

  public static Set<String> getAllKnownUnmanagedBrowsers(Context context) {
    ensureBypassCatalogLoaded(context);
    return sCachedAllKnownBrowsers;
  }

  public static Set<String> getInAppBrowserActivities(Context context) {
    ensureBypassCatalogLoaded(context);
    return sCachedInAppBrowserActivities;
  }

  public static Set<String> getOemKillerActivities(Context context) {
    ensureBypassCatalogLoaded(context);
    return sCachedOemKillerActivities;
  }

  public static Set<String> getAssistantSearchActivities(Context context) {
    ensureBypassCatalogLoaded(context);
    return sCachedAssistantSearchActivities;
  }

  public static Set<String> getInstantAppActivities(Context context) {
    ensureBypassCatalogLoaded(context);
    return sCachedInstantAppActivities;
  }

  public static Set<String> getYoutubeSettingsActivities(Context context) {
    ensureBypassCatalogLoaded(context);
    return sCachedYoutubeSettingsActivities;
  }

  // --- Accessibility Settings Lock, Keyword Exempt Apps & Toast Mode ---

  public static boolean isLockAccessibilityInSettingsEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, false);
  }

  public static void setLockAccessibilityInSettingsDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS);
    if (enabled) {
      tryAutoReEnableAccessibilityService(context);
    }
    reconcileAccessibilityTamperGuard(context);
  }

  public static boolean isLockSpecialAccessSettingsEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_LOCK_SPECIAL_ACCESS_SETTINGS, false);
  }

  public static void setLockSpecialAccessSettingsDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_LOCK_SPECIAL_ACCESS_SETTINGS, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS);
  }

  // --- Protected Apps (Guardian Mode) ---

  public static Set<String> getProtectedCompanionApps(Context context) {
    return getPrefs(context).getStringSet(KEY_PROTECTED_COMPANION_APPS, Collections.emptySet());
  }

  /**
   * Returns {@link #getProtectedCompanionApps(Context)} expanded with any multi-package sibling
   * components (for example, Samsung's {@code com.samsung.android.mdx} "Link to Windows Service"
   * and Microsoft's {@code com.microsoft.appmanager} "Link to Windows" which owns the
   * AccessibilityService), ensuring that selecting either package protects both.
   */
  public static Set<String> getExpandedProtectedCompanionPackages(Context context) {
    Set<String> raw = getProtectedCompanionApps(context);
    if (raw == null || raw.isEmpty()) {
      return Collections.emptySet();
    }
    Set<String> expanded = new LinkedHashSet<>(raw);
    if (raw.contains("com.samsung.android.mdx")
        || raw.contains("com.microsoft.appmanager")
        || raw.contains("com.samsung.android.mdx.kit")) {
      expanded.add("com.samsung.android.mdx");
      expanded.add("com.microsoft.appmanager");
      expanded.add("com.samsung.android.mdx.kit");
    }
    return expanded;
  }

  private static String resolvePrimaryConfiguredCompanionPkg(Context context, String pkg) {
    Set<String> raw = getProtectedCompanionApps(context);
    if (raw.contains(pkg)) {
      return pkg;
    }
    if ("com.microsoft.appmanager".equals(pkg)
        || "com.samsung.android.mdx".equals(pkg)
        || "com.samsung.android.mdx.kit".equals(pkg)) {
      if (raw.contains("com.samsung.android.mdx")) {
        return "com.samsung.android.mdx";
      }
      if (raw.contains("com.microsoft.appmanager")) {
        return "com.microsoft.appmanager";
      }
      if (raw.contains("com.samsung.android.mdx.kit")) {
        return "com.samsung.android.mdx.kit";
      }
    }
    return pkg;
  }

  public static int getGuardianAppOptionsMask(Context context, String pkg) {
    if (TextUtils.isEmpty(pkg)) {
      return GUARDIAN_OPT_ALL;
    }
    String primaryPkg = resolvePrimaryConfiguredCompanionPkg(context, pkg);
    String raw = getPrefs(context).getString(KEY_GUARDIAN_APP_OPTIONS_JSON, "{}");
    try {
      JSONObject obj = new JSONObject(raw);
      if (obj.has(pkg)) {
        return obj.optInt(pkg, GUARDIAN_OPT_ALL);
      }
      return obj.optInt(primaryPkg, GUARDIAN_OPT_ALL);
    } catch (JSONException e) {
      return GUARDIAN_OPT_ALL;
    }
  }

  public static boolean hasGuardianAppOption(Context context, String pkg, int optionFlag) {
    return (getGuardianAppOptionsMask(context, pkg) & optionFlag) != 0;
  }

  public static void setGuardianAppOptionsMaskDirect(Context context, String pkg, int mask) {
    if (TextUtils.isEmpty(pkg)) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    String raw = prefs.getString(KEY_GUARDIAN_APP_OPTIONS_JSON, "{}");
    try {
      JSONObject obj = new JSONObject(raw);
      obj.put(pkg, mask);
      prefs.edit().putString(KEY_GUARDIAN_APP_OPTIONS_JSON, obj.toString()).apply();
    } catch (JSONException e) {
      Log.w(TAG, "Failed saving guardian app options mask for " + pkg, e);
    }
    if (Util.isDeviceOwner(context) || Util.isProfileOwner(context)) {
      DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
      ComponentName admin = DeviceAdminReceiver.getComponentName(context);
      PackageManager pm = context.getPackageManager();
      armorCompanionPackage(context, dpm, admin, pm, pkg);
      reconcileCompanionGuardian(context);
    }
  }

  public static void setProtectedCompanionAppsDirect(Context context, Set<String> packages) {
    Set<String> currentExpanded = getExpandedProtectedCompanionPackages(context);
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    PackageManager pm = context.getPackageManager();

    getPrefs(context).edit().putStringSet(KEY_PROTECTED_COMPANION_APPS, new HashSet<>(packages)).apply();
    Set<String> newExpanded = getExpandedProtectedCompanionPackages(context);

    // 1. For packages that were removed: unblock uninstall
    for (String pkg : currentExpanded) {
      if (!newExpanded.contains(pkg)) {
        try {
          dpm.setUninstallBlocked(admin, pkg, false);
        } catch (Exception e) {
          Log.w(TAG, "Failed to unblock uninstall for companion: " + pkg, e);
        }
      }
    }

    // 2. For newly added / active packages: armor them!
    for (String pkg : newExpanded) {
      armorCompanionPackage(context, dpm, admin, pm, pkg);
    }

    removePendingChange(context, ACTION_TYPE_SET_PROTECTED_COMPANIONS);
    reconcileCompanionGuardian(context);
  }

  public static void armorCompanionPackage(
      Context context, DevicePolicyManager dpm, ComponentName admin, PackageManager pm, String pkg) {
    try {
      int mask = getGuardianAppOptionsMask(context, pkg);
      // 1. Block uninstallation OS-wide (if enabled for this app)
      dpm.setUninstallBlocked(admin, pkg, (mask & GUARDIAN_OPT_UNINSTALL) != 0);

      if ((mask & GUARDIAN_OPT_PERMISSIONS) == 0) {
        return;
      }

      // 2. Grant POST_NOTIFICATIONS (API 33+) so foreground service is never killed
      if (Util.SDK_INT >= VERSION_CODES.TIRAMISU) {
        try {
          dpm.setPermissionGrantState(
              admin,
              pkg,
              android.Manifest.permission.POST_NOTIFICATIONS,
              DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED);
        } catch (Exception e) {
          Log.w(TAG, "Failed granting POST_NOTIFICATIONS to " + pkg, e);
        }
      }

      // 3. Grant all declared runtime permissions requested by companion blocker
      try {
        PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
        if (pi.requestedPermissions != null) {
          for (String perm : pi.requestedPermissions) {
            try {
              dpm.setPermissionGrantState(
                  admin,
                  pkg,
                  perm,
                  DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED);
            } catch (Exception ignored) {
              // Non-runtime or restricted permissions are skipped
            }
          }
        }
      } catch (Exception e) {
        Log.w(TAG, "Failed granting declared permissions to companion " + pkg, e);
      }

      // 4. AppOps: Best-effort attempt to grant Usage Stats (43) & System Alert Window / Overlay (24)
      try {
        AppOpsManager appOps = context.getSystemService(AppOpsManager.class);
        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
        int uid = ai.uid;
        java.lang.reflect.Method setModeMethod =
            AppOpsManager.class.getMethod(
                "setMode", int.class, int.class, String.class, int.class);
        // OP_GET_USAGE_STATS = 43
        setModeMethod.invoke(appOps, 43, uid, pkg, AppOpsManager.MODE_ALLOWED);
        // OP_SYSTEM_ALERT_WINDOW = 24
        setModeMethod.invoke(appOps, 24, uid, pkg, AppOpsManager.MODE_ALLOWED);
        // OP_SCHEDULE_EXACT_ALARM = 107 (API 31+)
        if (Util.SDK_INT >= VERSION_CODES.S) {
          setModeMethod.invoke(appOps, 107, uid, pkg, AppOpsManager.MODE_ALLOWED);
        }
        // OP_ACCESS_RESTRICTED_SETTINGS = 119 (API 33+)
        if (Util.SDK_INT >= VERSION_CODES.TIRAMISU) {
          setModeMethod.invoke(appOps, 119, uid, pkg, AppOpsManager.MODE_ALLOWED);
        }
      } catch (Exception e) {
        Log.d(TAG, "AppOps reflection not supported on this OEM build for " + pkg + ": " + e.getMessage());
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed to armor companion package: " + pkg, e);
    }
  }

  /**
   * Called when any package is updated. An update of a protected companion app resets its
   * runtime permissions / AppOps and can leave its AccessibilityService unbound, so re-arm it
   * (grants, uninstall block, user-control lock) and re-enable its accessibility service after the
   * package replacement has settled.
   */
  public static void onProtectedPackageUpdated(Context context, String pkg) {
    if (TextUtils.isEmpty(pkg) || context.getPackageName().equals(pkg)) {
      return;
    }
    if (!getExpandedProtectedCompanionPackages(context).contains(pkg)) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    final Context app = context.getApplicationContext();
    Runnable rearm =
        () -> {
          try {
            DevicePolicyManager dpm = app.getSystemService(DevicePolicyManager.class);
            ComponentName admin = DeviceAdminReceiver.getComponentName(app);
            armorCompanionPackage(app, dpm, admin, app.getPackageManager(), pkg);
            reconcileCompanionGuardian(app);
          } catch (Throwable t) {
            Log.w(TAG, "Re-arm after update failed for " + pkg, t);
          }
        };
    rearm.run();
    Handler h = getA11yHealHandler();
    if (h != null) {
      // Second pass once the updated app has fully started.
      h.postDelayed(rearm, 3000L);
    }
  }

  public static void reconcileCompanionGuardian(Context context) {
    enforceDpcSelfProtection(context);
    Set<String> protectedApps = getExpandedProtectedCompanionPackages(context);
    if (protectedApps.isEmpty()) {
      return;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    // Re-verify uninstall block and auto-enable accessibility services
    for (String pkg : protectedApps) {
      try {
        boolean blockUninstall = hasGuardianAppOption(context, pkg, GUARDIAN_OPT_UNINSTALL);
        dpm.setUninstallBlocked(admin, pkg, blockUninstall);
      } catch (Exception e) {
        Log.w(TAG, "Could not verify uninstall block for " + pkg, e);
      }
    }
    tryAutoReEnableAccessibilityService(context);
  }

  /**
   * Returns true if {@code android.permission.WRITE_SECURE_SETTINGS} has been granted (e.g., via
   * {@code adb shell pm grant com.afwsamples.testdpc android.permission.WRITE_SECURE_SETTINGS}),
   * allowing TestDPC to silently and automatically flip the Accessibility Service back ON in < 5ms
   * if it is ever disabled.
   */
  public static boolean hasWriteSecureSettingsPermission(Context context) {
    if (Util.SDK_INT < VERSION_CODES.M) {
      return true;
    }
    return context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        == PackageManager.PERMISSION_GRANTED;
  }

  private static boolean isPackageActuallyBoundInAccessibilityManager(
      android.view.accessibility.AccessibilityManager am, String pkg) {
    if (am == null || TextUtils.isEmpty(pkg)) {
      return true;
    }
    try {
      List<android.accessibilityservice.AccessibilityServiceInfo> enabledList =
          am.getEnabledAccessibilityServiceList(
              android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
      if (enabledList == null) {
        return true;
      }
      for (android.accessibilityservice.AccessibilityServiceInfo asi : enabledList) {
        ServiceInfo si = asi.getResolveInfo() != null ? asi.getResolveInfo().serviceInfo : null;
        if (si != null && pkg.equals(si.packageName)) {
          return true;
        }
        String id = asi.getId();
        if (id != null && id.startsWith(pkg + "/")) {
          return true;
        }
      }
      return false;
    } catch (Exception e) {
      return true;
    }
  }

  private static boolean writeEnabledAccessibilityServicesSetting(
      Context context, String servicesValue) {
    boolean directWriteSucceeded = false;
    try {
      Settings.Secure.putString(
          context.getContentResolver(),
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
          servicesValue);
      Settings.Secure.putInt(
          context.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
      directWriteSucceeded = true;
    } catch (SecurityException e) {
      Log.d(TAG, "Direct Settings.Secure write permission not available: " + e.getMessage());
    }

    if (!directWriteSucceeded && (Util.isDeviceOwner(context) || Util.isProfileOwner(context))) {
      try {
        DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
        ComponentName admin = DeviceAdminReceiver.getComponentName(context);
        dpm.setPermittedAccessibilityServices(admin, null);
        dpm.setSecureSetting(admin, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, servicesValue);
        dpm.setSecureSetting(admin, Settings.Secure.ACCESSIBILITY_ENABLED, "1");
        directWriteSucceeded = true;
      } catch (SecurityException | IllegalArgumentException e) {
        Log.w(TAG, "dpm.setSecureSetting fallback failed for accessibility guard", e);
      }
    }
    return directWriteSucceeded;
  }

  private static Handler sA11yHealHandler;
  private static volatile boolean sIsHealingAccessibility = false;
  private static volatile long sLastHealAttemptMs = 0L;

  private static synchronized Handler getA11yHealHandler() {
    if (sA11yHealHandler == null) {
      try {
        Looper mainLooper = Looper.getMainLooper();
        if (mainLooper != null) {
          sA11yHealHandler = new Handler(mainLooper);
        }
      } catch (Throwable t) {
        Log.w(TAG, "Could not initialize sA11yHealHandler", t);
      }
    }
    return sA11yHealHandler;
  }

  /**
   * Permanently fixes Android's post-update "App is not working properly, turn it off above" state
   * by performing an asynchronous two-phase unbind-and-rebind bounce with a 400ms settle window
   * so {@code AccessibilityManagerService} completely clears the dead binder state before re-binding.
   */
  public static void healStuckAccessibilityServices(
      Context context, boolean forceBounceSelf, String reason) {
    if (context == null || sIsHealingAccessibility) {
      return;
    }
    long now = System.currentTimeMillis();
    if (!forceBounceSelf && (now - sLastHealAttemptMs < 15_000L)) {
      return;
    }
    final Context appContext = context.getApplicationContext();
    ComponentName cn = new ComponentName(appContext, SelfControlAccessibilityService.class);
    final String flatFull = cn.flattenToString();
    final String flatShort = cn.flattenToShortString();

    String existing =
        Settings.Secure.getString(
            appContext.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    if (existing == null) {
      existing = "";
    }

    // Inspect whether any protected companion accessibility service is in a zombie/stuck unbound state
    android.view.accessibility.AccessibilityManager am =
        (android.view.accessibility.AccessibilityManager)
            appContext.getSystemService(Context.ACCESSIBILITY_SERVICE);
    Set<String> companionPkgs = getExpandedProtectedCompanionPackages(appContext);
    Set<String> stuckCompanionPkgs = new LinkedHashSet<>();
    if (!companionPkgs.isEmpty() && am != null) {
      for (String cPkg : companionPkgs) {
        if (hasGuardianAppOption(appContext, cPkg, GUARDIAN_OPT_A11Y_WATCHDOG)) {
          boolean inSettings = false;
          for (String item : existing.split(":")) {
            String trimmed = item.trim();
            if (trimmed.startsWith(cPkg + "/") || trimmed.contains(cPkg)) {
              inSettings = true;
              break;
            }
          }
          if (inSettings && !isPackageActuallyBoundInAccessibilityManager(am, cPkg)) {
            stuckCompanionPkgs.add(cPkg);
            Log.w(TAG, "Detected stuck/zombie companion accessibility service for: " + cPkg);
          }
        }
      }
    }

    boolean selfNeedsHeal =
        forceBounceSelf
            || (!SelfControlAccessibilityService.isServiceConnected()
                && (isLockAccessibilityInSettingsEnabled(appContext)
                    || isAccessibilityGuardServiceEnabled(appContext)));

    if (!selfNeedsHeal && stuckCompanionPkgs.isEmpty()) {
      return;
    }

    sIsHealingAccessibility = true;
    sLastHealAttemptMs = now;
    Log.i(
        TAG,
        "Starting asynchronous Accessibility Service self-heal ("
            + reason
            + ", force="
            + forceBounceSelf
            + ", stuckCompanions="
            + stuckCompanionPkgs
            + ")");

    // Phase 1 (T = 0ms): Remove stuck services from ENABLED_ACCESSIBILITY_SERVICES
    // so Android's AccessibilityManagerService tears down stale/malfunctioning connections.
    Set<String> listCleaned = new LinkedHashSet<>();
    for (String item : existing.split(":")) {
      String trimmed = item.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      if (selfNeedsHeal && (trimmed.equals(flatFull) || trimmed.equals(flatShort))) {
        continue;
      }
      boolean dropCompanion = false;
      for (String sPkg : stuckCompanionPkgs) {
        if (trimmed.startsWith(sPkg + "/") || trimmed.contains(sPkg)) {
          dropCompanion = true;
          break;
        }
      }
      if (!dropCompanion) {
        listCleaned.add(trimmed);
      }
    }
    writeEnabledAccessibilityServicesSetting(appContext, TextUtils.join(":", listCleaned));

    // Phase 2 (T = 400ms): Re-add SelfControlAccessibilityService and all guarded companion services
    Handler healHandler = getA11yHealHandler();
    if (healHandler != null) {
      healHandler.postDelayed(
          () -> {
            try {
              sIsHealingAccessibility = false;
              tryAutoReEnableAccessibilityService(appContext);
              Log.i(TAG, "Completed Phase 2 of Accessibility Service self-heal (" + reason + ")");
            } catch (Throwable t) {
              sIsHealingAccessibility = false;
              Log.w(TAG, "Error in Phase 2 of Accessibility Service self-heal", t);
            }
          },
          400L);

      // Phase 3 (T = 2200ms): Post-update verification — if package replacement was still settling at
      // 400ms and the service is still not connected, perform one final clean bounce.
      if (forceBounceSelf) {
        healHandler.postDelayed(
            () -> {
              if (!SelfControlAccessibilityService.isServiceConnected()) {
                Log.i(
                    TAG,
                    "Post-update verification at 2200ms: service still not connected, running follow-up bounce");
                healStuckAccessibilityServices(appContext, false, reason + "-followup");
              }
            },
            2200L);
      }
    } else {
      sIsHealingAccessibility = false;
      tryAutoReEnableAccessibilityService(appContext);
    }
  }

  /**
   * Attempts to silently re-enable {@link SelfControlAccessibilityService} and any protected
   * companion accessibility services with {@link #GUARDIAN_OPT_A11Y_WATCHDOG} in the background via:
   * 1. {@link Settings.Secure#putString} (when {@code WRITE_SECURE_SETTINGS} is granted), and
   * 2. {@link DevicePolicyManager#setSecureSetting} (on AOSP builds that permit it).
   *
   * <p>Note: This method is intentionally purely additive and idempotent so that calling it from
   * {@code ContentObserver.onChange()} never triggers a recursive write/bounce loop.
   *
   * @return {@code true} if the Accessibility Service is now enabled.
   */
  public static boolean tryAutoReEnableAccessibilityService(Context context) {
    if (sIsHealingAccessibility) {
      return false;
    }
    ComponentName cn = new ComponentName(context, SelfControlAccessibilityService.class);
    String flatFull = cn.flattenToString();
    String flatShort = cn.flattenToShortString();
    String existing =
        Settings.Secure.getString(
            context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    if (existing == null) {
      existing = "";
    }

    Set<String> currentList = new LinkedHashSet<>();
    for (String item : existing.split(":")) {
      String trimmed = item.trim();
      if (!trimmed.isEmpty()) {
        currentList.add(trimmed);
      }
    }

    boolean coreDpcMissing = !currentList.contains(flatFull) && !currentList.contains(flatShort);
    Set<String> missingServices = new LinkedHashSet<>();

    if (coreDpcMissing) {
      missingServices.add(flatFull);
    } else if (!SelfControlAccessibilityService.isServiceConnected()) {
      // CoreDPC is configured in Settings.Secure, but the binder is dead or unbound (zombie state from process kill)
      Log.i(TAG, "CoreDPC is listed in Settings.Secure but NOT bound! Healing stuck service...");
      healStuckAccessibilityServices(context, false, "zombie-detected-in-re-enable");
    }

    Set<String> companionPkgs = getExpandedProtectedCompanionPackages(context);
    if (!companionPkgs.isEmpty()) {
      PackageManager pm = context.getPackageManager();
      android.view.accessibility.AccessibilityManager am =
          (android.view.accessibility.AccessibilityManager)
              context.getSystemService(Context.ACCESSIBILITY_SERVICE);
      List<android.accessibilityservice.AccessibilityServiceInfo> installedServices = null;
      if (am != null) {
        try {
          installedServices = am.getInstalledAccessibilityServiceList();
        } catch (Exception e) {
          Log.d(TAG, "Error getting installed accessibility services from AM: " + e.getMessage());
        }
      }

      for (String cPkg : companionPkgs) {
        if (!hasGuardianAppOption(context, cPkg, GUARDIAN_OPT_A11Y_WATCHDOG)) {
          continue;
        }
        boolean foundFromAm = false;
        if (installedServices != null) {
          for (android.accessibilityservice.AccessibilityServiceInfo asi : installedServices) {
            ServiceInfo si =
                asi.getResolveInfo() != null ? asi.getResolveInfo().serviceInfo : null;
            if (si != null && cPkg.equals(si.packageName) && !TextUtils.isEmpty(si.name)) {
              foundFromAm = true;
              ComponentName compCn = new ComponentName(si.packageName, si.name);
              String fullComp = compCn.flattenToString();
              String shortComp = compCn.flattenToShortString();
              if (!currentList.contains(fullComp) && !currentList.contains(shortComp)) {
                missingServices.add(fullComp);
              } else if (!isPackageActuallyBoundInAccessibilityManager(am, cPkg)) {
                Log.w(TAG, "Companion " + cPkg + " is in Settings.Secure but NOT bound! Healing stuck companion service...");
                healStuckAccessibilityServices(context, false, "zombie-companion-" + cPkg);
              }
            }
          }
        }

        if (!foundFromAm) {
          try {
            PackageInfo pi = pm.getPackageInfo(cPkg, PackageManager.GET_SERVICES);
            if (pi != null && pi.services != null) {
              for (ServiceInfo si : pi.services) {
                if ("android.permission.BIND_ACCESSIBILITY_SERVICE".equals(si.permission)
                    && !TextUtils.isEmpty(si.name)) {
                  ComponentName compCn = new ComponentName(cPkg, si.name);
                  String fullComp = compCn.flattenToString();
                  String shortComp = compCn.flattenToShortString();
                  if (!currentList.contains(fullComp) && !currentList.contains(shortComp)) {
                    missingServices.add(fullComp);
                  } else if (!isPackageActuallyBoundInAccessibilityManager(am, cPkg)) {
                    Log.w(TAG, "Companion " + cPkg + " is in Settings.Secure but NOT bound! Healing stuck companion service...");
                    healStuckAccessibilityServices(context, false, "zombie-companion-" + cPkg);
                  }
                }
              }
            }
          } catch (Exception e) {
            Log.d(TAG, "Failed reading companion accessibility services for " + cPkg + ": " + e.getMessage());
          }
        }
      }
    }

    int a11yEnabled =
        Settings.Secure.getInt(
            context.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);

    if (missingServices.isEmpty() && a11yEnabled == 1) {
      return true;
    }

    if (!missingServices.isEmpty()) {
      Log.i(
          TAG,
          "tryAutoReEnableAccessibilityService: Re-enabling missing services in < 2ms: "
              + missingServices);
      currentList.addAll(missingServices);
    }
    String updated = TextUtils.join(":", currentList);
    writeEnabledAccessibilityServicesSetting(context, updated);

    return isAccessibilityGuardServiceEnabled(context);
  }

  /**
   * Hardware-grade Device Owner tamper fallback + Silent Auto-Re-Enable:
   * If "Lock Accessibility Guard in Android Settings" is ON and the user/OS somehow disables
   * Accessibility:
   * 1. First, {@link #tryAutoReEnableAccessibilityService(Context)} immediately attempts to flip the
   *    Accessibility toggle right back ON in < 5ms (succeeds silently if {@code WRITE_SECURE_SETTINGS}
   *    was granted via ADB).
   * 2. Second, if the service is still off (because {@code WRITE_SECURE_SETTINGS} wasn't granted),
   *    TestDPC immediately suspends all browsers and Panic-Lock target apps via
   *    {@link DevicePolicyManager} until the user turns the Accessibility Guard back ON.
   */
  @TargetApi(VERSION_CODES.N)
  public static void reconcileAccessibilityTamperGuard(Context context) {
    if (Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    if (sIsHealingAccessibility) {
      return;
    }

    // Always attempt auto-re-enable for CoreDPC and any companion apps guarded by A11Y watchdog!
    tryAutoReEnableAccessibilityService(context);

    SharedPreferences prefs = getPrefs(context);
    final String keyArmed = "accessibility_tamper_armed";
    final String keySuspended = "accessibility_tamper_suspended";
    Set<String> suspendedByTamper =
        new HashSet<>(prefs.getStringSet(keySuspended, Collections.emptySet()));
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    boolean lockEnabled = isLockAccessibilityInSettingsEnabled(context);
    boolean serviceConfigured = isAccessibilityGuardServiceEnabled(context);
    boolean serviceRunning = isAccessibilityGuardServiceRunning(context);

    if (!lockEnabled) {
      if (serviceConfigured && !serviceRunning) {
        // Even when lock is OFF, if user had accessibility configured ON but it's stuck in zombie state, auto-heal!
        healStuckAccessibilityServices(context, false, "unlocked-zombie-heal");
      }
      if (!suspendedByTamper.isEmpty()) {
        for (String pkg : suspendedByTamper) {
          dpm.setPackagesSuspended(admin, new String[] {pkg}, false);
        }
      }
      prefs
          .edit()
          .putBoolean(keyArmed, false)
          .putStringSet(keySuspended, Collections.emptySet())
          .apply();
      return;
    }

    // If locked and not currently running, try to auto-re-enable it silently right now!
    if (!serviceRunning) {
      if (serviceConfigured) {
        healStuckAccessibilityServices(context, false, "tamper-guard-zombie-heal");
      } else {
        serviceRunning = tryAutoReEnableAccessibilityService(context);
      }
    }

    if (serviceRunning) {
      // Accessibility Service is ON -> arm the watchdog and unsuspend any tamper-locked packages
      if (!suspendedByTamper.isEmpty()) {
        for (String pkg : suspendedByTamper) {
          dpm.setPackagesSuspended(admin, new String[] {pkg}, false);
        }
        suspendedByTamper.clear();
      }
      prefs.edit().putBoolean(keyArmed, true).putStringSet(keySuspended, suspendedByTamper).apply();
    } else if (prefs.getBoolean(keyArmed, false) && !serviceConfigured) {
      // Accessibility Service was turned OFF while locked and WRITE_SECURE_SETTINGS wasn't granted:
      // Immediately suspend browsers & target apps via DevicePolicyManager until re-enabled!
      Set<String> targets = getPanicLockPackages(context);
      for (String pkg : targets) {
        if (!isExemptSystemPackage(context, pkg)) {
          try {
            if (!dpm.isPackageSuspended(admin, pkg)) {
              dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
              suspendedByTamper.add(pkg);
            }
          } catch (Exception e) {
            Log.w(TAG, "Failed suspending target pkg during tamper fallback: " + pkg, e);
          }
        }
      }
      prefs.edit().putStringSet(keySuspended, suspendedByTamper).apply();
    }
  }

  public static Set<String> getKeywordExemptPackages(Context context) {
    return new HashSet<>(
        getPrefs(context).getStringSet(KEY_KEYWORD_EXEMPT_PACKAGES, Collections.emptySet()));
  }

  public static void setKeywordExemptPackagesDirect(Context context, Set<String> packages) {
    getPrefs(context)
        .edit()
        .putStringSet(KEY_KEYWORD_EXEMPT_PACKAGES, new HashSet<>(packages))
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES);
  }

  public static Set<String> getRecommendedSafeProductivityApps(Context context) {
    String[] knownSafeApps = {
      "com.google.android.apps.docs",
      "com.google.android.apps.docs.editors.docs",
      "com.google.android.apps.docs.editors.sheets",
      "com.google.android.apps.docs.editors.slides",
      "com.google.android.keep",
      "com.google.android.gm",
      "com.google.android.calendar",
      "com.google.android.calculator",
      "com.google.android.contacts",
      "com.google.android.dialer",
      "com.google.android.apps.messaging",
      "com.google.android.apps.tachyon",
      "com.google.android.apps.nbu.files",
      "com.microsoft.office.officehubrow",
      "com.microsoft.office.word",
      "com.microsoft.office.excel",
      "com.microsoft.office.powerpoint",
      "com.microsoft.office.onenote",
      "com.microsoft.office.outlook",
      "com.adobe.reader",
      "notion.id",
      "md.obsidian",
      "com.evernote",
      "com.ichi2.anki",
      "ch.protonmail.android",
      "org.thoughtcrime.securesms",
      "com.whatsapp",
      "com.whatsapp.w4b"
    };
    Set<String> result = new HashSet<>(autoDetectEssentialApps(context));
    result.remove(context.getPackageName());
    PackageManager pm = context.getPackageManager();
    for (String pkg : knownSafeApps) {
      try {
        pm.getApplicationInfo(pkg, 0);
        result.add(pkg);
      } catch (PackageManager.NameNotFoundException ignored) {
      }
    }
    return result;
  }

  public static Set<String> getBlockedInAppWebViewPackages(Context context) {
    return new HashSet<>(
        getPrefs(context).getStringSet(KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES, Collections.emptySet()));
  }

  public static void setBlockedInAppWebViewPackagesDirect(Context context, Set<String> packages) {
    getPrefs(context)
        .edit()
        .putStringSet(KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES, new HashSet<>(packages))
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS);
  }

  public static class BlockedEvent {
    public final long timestamp;
    public final String packageName;
    public final String reason;
    public final String detail;

    public BlockedEvent(long timestamp, String packageName, String reason, String detail) {
      this.timestamp = timestamp;
      this.packageName = packageName != null ? packageName : "";
      this.reason = reason != null ? reason : "";
      this.detail = detail != null ? detail : "";
    }

    public JSONObject toJson() throws JSONException {
      JSONObject o = new JSONObject();
      o.put("time", timestamp);
      o.put("pkg", packageName);
      o.put("reason", reason);
      o.put("detail", detail);
      return o;
    }

    public static BlockedEvent fromJson(JSONObject o) {
      return new BlockedEvent(
          o.optLong("time", System.currentTimeMillis()),
          o.optString("pkg", ""),
          o.optString("reason", ""),
          o.optString("detail", ""));
    }
  }

  private static final String KEY_BLOCKED_EVENTS_LOG_JSON = "blocked_events_log_json";
  private static final int MAX_BLOCKED_EVENTS_LOG = 150;

  public static synchronized void logBlockedEvent(
      Context context, String pkg, String reason, String detail) {
    try {
      SharedPreferences prefs = getPrefs(context);
      String raw = prefs.getString(KEY_BLOCKED_EVENTS_LOG_JSON, "[]");
      JSONArray arr = new JSONArray(raw);
      BlockedEvent event = new BlockedEvent(System.currentTimeMillis(), pkg, reason, detail);
      JSONArray updated = new JSONArray();
      updated.put(event.toJson());
      int limit = Math.min(arr.length(), MAX_BLOCKED_EVENTS_LOG - 1);
      for (int i = 0; i < limit; i++) {
        updated.put(arr.get(i));
      }
      prefs.edit().putString(KEY_BLOCKED_EVENTS_LOG_JSON, updated.toString()).apply();
    } catch (Exception e) {
      Log.e(TAG, "Failed to log blocked event", e);
    }
  }

  public static synchronized List<BlockedEvent> getBlockedEventsLog(Context context) {
    List<BlockedEvent> list = new ArrayList<>();
    try {
      String raw = getPrefs(context).getString(KEY_BLOCKED_EVENTS_LOG_JSON, "[]");
      JSONArray arr = new JSONArray(raw);
      for (int i = 0; i < arr.length(); i++) {
        list.add(BlockedEvent.fromJson(arr.getJSONObject(i)));
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed reading blocked events log JSON", e);
    }
    return list;
  }

  public static synchronized void clearBlockedEventsLog(Context context) {
    getPrefs(context).edit().putString(KEY_BLOCKED_EVENTS_LOG_JSON, "[]").apply();
  }

  private static final String KEY_CUSTOM_TOAST_MESSAGE = "custom_toast_message";

  public static String getCustomToastMessage(Context context) {
    return getPrefs(context).getString(KEY_CUSTOM_TOAST_MESSAGE, "Restricted by Device Policy");
  }

  public static void setCustomToastMessage(Context context, String message) {
    getPrefs(context)
        .edit()
        .putString(KEY_CUSTOM_TOAST_MESSAGE, message != null ? message.trim() : "")
        .apply();
  }

  public static int getScreenBlockToastMode(Context context) {
    return getPrefs(context).getInt(KEY_SCREEN_BLOCK_TOAST_MODE, TOAST_MODE_CHECK_LOGS);
  }

  public static void setScreenBlockToastMode(Context context, int mode) {
    getPrefs(context).edit().putInt(KEY_SCREEN_BLOCK_TOAST_MODE, mode).apply();
  }

  // --- Auto-Block Unmanaged / Built-in-VPN Browsers + Customizable Allowed Exceptions ---

  public static boolean isBlockUnmanagedBrowsersEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_BLOCK_UNMANAGED_BROWSERS, false);
  }

  public static void setBlockUnmanagedBrowsersDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_BLOCK_UNMANAGED_BROWSERS, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS);
    reconcileUnmanagedBrowsers(context);
  }

  public static Set<String> getAllowedUnmanagedBrowsers(Context context) {
    return new HashSet<>(
        getPrefs(context).getStringSet(KEY_ALLOWED_UNMANAGED_BROWSERS, Collections.emptySet()));
  }

  public static void setAllowedUnmanagedBrowsersDirect(Context context, Set<String> allowedPkgs) {
    getPrefs(context)
        .edit()
        .putStringSet(KEY_ALLOWED_UNMANAGED_BROWSERS, new HashSet<>(allowedPkgs))
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS);
    reconcileUnmanagedBrowsers(context);
  }

  /**
   * Returns all installed browsers on the device that are NOT in our managed Chromium browser list
   * (combining {@link #KNOWN_UNMANAGED_OR_PROXY_BROWSERS} and dynamic HTTP/HTTPS intent resolvers).
   */
  public static Set<String> getInstalledUnmanagedBrowsers(Context context) {
    Set<String> managedSet = new HashSet<>(Arrays.asList(BROWSER_AND_WEBVIEW_PACKAGES));
    managedSet.add(context.getPackageName());
    managedSet.add("com.android.htmlviewer");
    managedSet.add("com.google.android.HtmlViewer");
    managedSet.add("com.android.captiveportallogin");
    managedSet.add("com.google.android.captiveportallogin");

    PackageManager pm = context.getPackageManager();
    Set<String> unmanaged = new HashSet<>();

    // 1. Check known unmanaged / proxy browsers if installed (including 1,267+ curated catalog browsers)
    for (String pkg : getAllKnownUnmanagedBrowsers(context)) {
      if (!managedSet.contains(pkg)) {
        try {
          pm.getApplicationInfo(pkg, 0);
          unmanaged.add(pkg);
        } catch (PackageManager.NameNotFoundException ignored) {
        }
      }
    }

    // 2. Dynamically detect any installed app resolving http:// browser intents
    Intent browseIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com"));
    browseIntent.addCategory(Intent.CATEGORY_BROWSABLE);
    List<ResolveInfo> resolvers =
        pm.queryIntentActivities(browseIntent, PackageManager.MATCH_ALL);
    if (resolvers != null) {
      for (ResolveInfo info : resolvers) {
        if (info.activityInfo != null) {
          String pkg = info.activityInfo.packageName;
          if (!TextUtils.isEmpty(pkg)
              && !managedSet.contains(pkg)
              && !isExemptSystemPackage(context, pkg)) {
            unmanaged.add(pkg);
          }
        }
      }
    }
    return unmanaged;
  }

  @TargetApi(VERSION_CODES.N)
  public static void reconcileUnmanagedBrowsers(Context context) {
    if (Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    Set<String> suspendedByUnmanaged =
        new HashSet<>(
            prefs.getStringSet(KEY_UNMANAGED_CURRENTLY_SUSPENDED, Collections.emptySet()));

    if (!isBlockUnmanagedBrowsersEnabled(context)) {
      if (!suspendedByUnmanaged.isEmpty()) {
        for (String pkg : suspendedByUnmanaged) {
          dpm.setPackagesSuspended(admin, new String[] {pkg}, false);
        }
        prefs
            .edit()
            .putStringSet(KEY_UNMANAGED_CURRENTLY_SUSPENDED, Collections.emptySet())
            .apply();
      }
      return;
    }

    Set<String> allowedExceptions = getAllowedUnmanagedBrowsers(context);
    Set<String> installedUnmanaged = getInstalledUnmanagedBrowsers(context);
    Set<String> shouldBeSuspended = new HashSet<>(installedUnmanaged);
    shouldBeSuspended.removeAll(allowedExceptions);

    // Unsuspend any browser that the user added to Allowed Exceptions
    for (String prevPkg : new HashSet<>(suspendedByUnmanaged)) {
      if (!shouldBeSuspended.contains(prevPkg)) {
        dpm.setPackagesSuspended(admin, new String[] {prevPkg}, false);
        suspendedByUnmanaged.remove(prevPkg);
      }
    }

    // Suspend any unmanaged browser not in Allowed Exceptions
    for (String pkg : shouldBeSuspended) {
      try {
        if (!dpm.isPackageSuspended(admin, pkg)) {
          dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
        }
        suspendedByUnmanaged.add(pkg);
      } catch (Exception e) {
        Log.w(TAG, "Failed suspending unmanaged browser: " + pkg, e);
      }
    }
    prefs.edit().putStringSet(KEY_UNMANAGED_CURRENTLY_SUSPENDED, suspendedByUnmanaged).apply();
  }

  // --- Multiple Named Schedules (with Day-of-Week Support) ---

  public static class NamedSchedule {
    public final String id;
    public final String name;
    public final int startMin;
    public final int endMin;
    public final int daysMask; // Bitmask: Sun=1<<0, Mon=1<<1, ..., Sat=1<<6 (127 = every day)
    public final Set<String> packages;
    public final boolean enabled;

    public NamedSchedule(
        String id,
        String name,
        int startMin,
        int endMin,
        int daysMask,
        Set<String> packages,
        boolean enabled) {
      this.id = id;
      this.name = name;
      this.startMin = startMin;
      this.endMin = endMin;
      this.daysMask = daysMask;
      this.packages = new HashSet<>(packages);
      this.enabled = enabled;
    }

    public boolean isCurrentlyActiveNow() {
      if (!enabled || packages.isEmpty() || daysMask == 0) {
        return false;
      }
      Calendar cal = Calendar.getInstance();
      int dowIndex = cal.get(Calendar.DAY_OF_WEEK) - 1; // 0=Sun .. 6=Sat
      int currentMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
      if (startMin <= endMin) {
        boolean dayMatches = (daysMask & (1 << dowIndex)) != 0;
        return dayMatches && currentMin >= startMin && currentMin < endMin;
      } else {
        // Overnight window (e.g. 23:00 to 07:00)
        if (currentMin >= startMin) {
          return (daysMask & (1 << dowIndex)) != 0;
        } else if (currentMin < endMin) {
          int prevDowIndex = (dowIndex + 6) % 7;
          return (daysMask & (1 << prevDowIndex)) != 0;
        }
        return false;
      }
    }

    public JSONObject toJson() throws JSONException {
      JSONObject obj = new JSONObject();
      obj.put("id", id);
      obj.put("name", name);
      obj.put("startMin", startMin);
      obj.put("endMin", endMin);
      obj.put("daysMask", daysMask);
      obj.put("packages", new JSONArray(packages));
      obj.put("enabled", enabled);
      return obj;
    }

    public static NamedSchedule fromJson(JSONObject obj) {
      return new NamedSchedule(
          obj.optString("id", String.valueOf(System.currentTimeMillis())),
          obj.optString("name", "Focus Schedule"),
          obj.optInt("startMin", 9 * 60),
          obj.optInt("endMin", 17 * 60),
          obj.optInt("daysMask", 127),
          jsonArrayToSet(obj.optJSONArray("packages")),
          obj.optBoolean("enabled", true));
    }
  }

  public static List<NamedSchedule> getNamedSchedules(Context context) {
    String raw = getPrefs(context).getString(KEY_NAMED_SCHEDULES_JSON, null);
    List<NamedSchedule> list = new ArrayList<>();
    if (raw == null) {
      // First-time initialization: automatically pre-seed default Nightly Bedtime Routine
      boolean legacyEnabled = isScheduleEnabled(context);
      int legacyStart = getScheduleStartMinute(context);
      int legacyEnd = getScheduleEndMinute(context);
      Set<String> targetPkgs = getScheduledPackages(context);
      if (targetPkgs.isEmpty()) {
        targetPkgs = getPanicLockPackages(context);
      }
      NamedSchedule bedtime =
          new NamedSchedule(
              "routine_bedtime",
              "🌙 Nightly Bedtime Routine",
              legacyStart,
              legacyEnd,
              127, // All 7 days
              targetPkgs,
              legacyEnabled);
      list.add(bedtime);
      getPrefs(context)
          .edit()
          .putString(KEY_NAMED_SCHEDULES_JSON, serializeNamedSchedules(list))
          .apply();
      return list;
    }
    try {
      JSONArray arr = new JSONArray(raw);
      for (int i = 0; i < arr.length(); i++) {
        JSONObject item = arr.optJSONObject(i);
        if (item != null) {
          list.add(NamedSchedule.fromJson(item));
        }
      }
    } catch (JSONException e) {
      Log.w(TAG, "Failed parsing named schedules JSON", e);
    }
    return list;
  }

  public static String serializeNamedSchedules(List<NamedSchedule> schedules) {
    JSONArray arr = new JSONArray();
    for (NamedSchedule ns : schedules) {
      try {
        arr.put(ns.toJson());
      } catch (JSONException e) {
        Log.w(TAG, "Failed serializing named schedule: " + ns.name, e);
      }
    }
    return arr.toString();
  }

  public static void setNamedSchedulesDirect(Context context, String rawJson) {
    getPrefs(context).edit().putString(KEY_NAMED_SCHEDULES_JSON, rawJson).apply();
    removePendingChange(context, ACTION_TYPE_SET_NAMED_SCHEDULES);
    reconcileScheduledWindow(context);
    scheduleNextExactReconcileAlarm(context);
  }

  // --- Daily Screen-Time Quotas ("Max X Minutes/Day" Auto-Suspend) ---

  public static Map<String, Integer> getDailyQuotasMap(Context context) {
    String raw = getPrefs(context).getString(KEY_DAILY_QUOTAS_JSON, "{}");
    Map<String, Integer> map = new HashMap<>();
    try {
      JSONObject obj = new JSONObject(raw);
      Iterator<String> keys = obj.keys();
      while (keys.hasNext()) {
        String pkg = keys.next();
        int mins = obj.optInt(pkg, 0);
        if (mins > 0) {
          map.put(pkg, mins);
        }
      }
    } catch (JSONException e) {
      Log.w(TAG, "Failed parsing daily quotas JSON", e);
    }
    return map;
  }

  public static String serializeDailyQuotasMap(Map<String, Integer> map) {
    JSONObject obj = new JSONObject();
    for (Map.Entry<String, Integer> e : map.entrySet()) {
      if (e.getValue() != null && e.getValue() > 0) {
        try {
          obj.put(e.getKey(), e.getValue());
        } catch (JSONException err) {
          Log.w(TAG, "Failed serializing daily quota for " + e.getKey(), err);
        }
      }
    }
    return obj.toString();
  }

  public static void setDailyQuotasDirect(Context context, String rawJson) {
    getPrefs(context).edit().putString(KEY_DAILY_QUOTAS_JSON, rawJson).apply();
    removePendingChange(context, ACTION_TYPE_SET_DAILY_QUOTAS);
    reconcileDailyQuotas(context);
  }

  public static boolean hasUsageStatsPermission(Context context) {
    AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
    if (appOps == null) {
      return false;
    }
    int mode =
        appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            android.os.Process.myUid(),
            context.getPackageName());
    return mode == AppOpsManager.MODE_ALLOWED;
  }

  public static boolean hasUsageStatsPermission(Context context, String packageName) {
    if (TextUtils.isEmpty(packageName)) {
      return false;
    }
    if (context.getPackageName().equals(packageName)) {
      return hasUsageStatsPermission(context);
    }
    try {
      PackageManager pm = context.getPackageManager();
      ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
      AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
      if (appOps == null) {
        return false;
      }
      int mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, ai.uid, packageName);
      return mode == AppOpsManager.MODE_ALLOWED;
    } catch (Exception e) {
      return false;
    }
  }

  private static final Map<String, Long> sLastUsageStatsGrantAttemptMs =
      new java.util.concurrent.ConcurrentHashMap<>();
  private static final Set<String> sUnsupportedUsageStatsSetModePkgs =
      Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

  public static void reconcileUsageStatsGuard(Context context, String packageName) {
    if (TextUtils.isEmpty(packageName)) {
      return;
    }
    boolean isTarget = context.getPackageName().equals(packageName);
    if (!isTarget) {
      Set<String> companions = getExpandedProtectedCompanionPackages(context);
      if (companions.contains(packageName)
          && hasGuardianAppOption(context, packageName, GUARDIAN_OPT_PERMISSIONS)) {
        isTarget = true;
      }
    }
    if (isTarget) {
      ensureUsageStatsAllowed(context, packageName);
    }
  }

  public static void ensureUsageStatsAllowed(Context context, String packageName) {
    if (TextUtils.isEmpty(packageName) || sUnsupportedUsageStatsSetModePkgs.contains(packageName)) {
      return;
    }
    long now = System.currentTimeMillis();
    Long lastAttempt = sLastUsageStatsGrantAttemptMs.get(packageName);
    if (lastAttempt != null && (now - lastAttempt) < 10_000L) {
      return;
    }
    try {
      PackageManager pm = context.getPackageManager();
      ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
      AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
      if (appOps == null) {
        return;
      }
      int mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, ai.uid, packageName);
      if (mode != AppOpsManager.MODE_ALLOWED) {
        sLastUsageStatsGrantAttemptMs.put(packageName, now);
        Log.i(TAG, "Usage access revoked for " + packageName + ", attempting silent re-grant");
        try {
          java.lang.reflect.Method setModeMethod =
              AppOpsManager.class.getMethod(
                  "setMode", int.class, int.class, String.class, int.class);
          setModeMethod.invoke(appOps, 43, ai.uid, packageName, AppOpsManager.MODE_ALLOWED);
          int newMode =
              appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, ai.uid, packageName);
          if (newMode != AppOpsManager.MODE_ALLOWED) {
            sUnsupportedUsageStatsSetModePkgs.add(packageName);
            Log.i(
                TAG,
                "AppOps setMode did not change mode for "
                    + packageName
                    + " (OEM/permission restriction); disabling background AppOps retry loop");
          }
        } catch (Exception e) {
          sUnsupportedUsageStatsSetModePkgs.add(packageName);
          Log.d(
              TAG,
              "AppOps setMode reflection not permitted for "
                  + packageName
                  + ": "
                  + e.getMessage());
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Error checking/re-granting usage stats for " + packageName + ": " + e.getMessage());
    }
  }

  public static boolean isAccessibilityServiceEnabled(Context context, String packageName) {
    if (TextUtils.isEmpty(packageName)) {
      return false;
    }
    try {
      String enabledServices =
          Settings.Secure.getString(
              context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
      if (TextUtils.isEmpty(enabledServices)) {
        return false;
      }
      return enabledServices.contains(packageName);
    } catch (Exception e) {
      return false;
    }
  }

  public static boolean hasOverlayPermission(Context context, String packageName) {
    if (Util.SDK_INT < VERSION_CODES.M || TextUtils.isEmpty(packageName)) {
      return true;
    }
    if (context.getPackageName().equals(packageName)) {
      return Settings.canDrawOverlays(context);
    }
    try {
      PackageManager pm = context.getPackageManager();
      ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
      AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
      if (appOps == null) {
        return false;
      }
      int mode =
          appOps.checkOpNoThrow(
              AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, ai.uid, packageName);
      return mode == AppOpsManager.MODE_ALLOWED;
    } catch (Exception e) {
      return false;
    }
  }

  public static long getTodayForegroundMinutes(Context context, String packageName) {
    UsageStatsManager usm =
        (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
    if (usm == null) {
      return 0L;
    }
    Calendar cal = Calendar.getInstance();
    cal.set(Calendar.HOUR_OF_DAY, 0);
    cal.set(Calendar.MINUTE, 0);
    cal.set(Calendar.SECOND, 0);
    cal.set(Calendar.MILLISECOND, 0);
    long startOfDay = cal.getTimeInMillis();
    long now = System.currentTimeMillis();
    Map<String, UsageStats> stats = usm.queryAndAggregateUsageStats(startOfDay, now);
    if (stats == null) {
      return 0L;
    }
    UsageStats us = stats.get(packageName);
    if (us == null) {
      return 0L;
    }
    return TimeUnit.MILLISECONDS.toMinutes(us.getTotalTimeInForeground());
  }

  @TargetApi(VERSION_CODES.N)
  public static void reconcileDailyQuotas(Context context) {
    if (Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    Map<String, Integer> quotas = getDailyQuotasMap(context);
    Set<String> suspendedByQuota =
        new HashSet<>(prefs.getStringSet(KEY_QUOTA_SUSPENDED_TODAY, Collections.emptySet()));
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    if (quotas.isEmpty()) {
      if (!suspendedByQuota.isEmpty()) {
        for (String pkg : suspendedByQuota) {
          dpm.setPackagesSuspended(admin, new String[] {pkg}, false);
        }
        prefs.edit().putStringSet(KEY_QUOTA_SUSPENDED_TODAY, Collections.emptySet()).apply();
      }
      return;
    }

    if (!hasUsageStatsPermission(context)) {
      Log.w(
          TAG,
          "Daily Quotas active but Usage Access permission is missing! "
              + "Retaining suspensions to prevent quota bypass.");
      return;
    }

    for (String prevPkg : new HashSet<>(suspendedByQuota)) {
      Integer limitMin = quotas.get(prevPkg);
      if (limitMin == null || getTodayForegroundMinutes(context, prevPkg) < limitMin) {
        dpm.setPackagesSuspended(admin, new String[] {prevPkg}, false);
        suspendedByQuota.remove(prevPkg);
      }
    }

    for (Map.Entry<String, Integer> entry : quotas.entrySet()) {
      String pkg = entry.getKey();
      int limitMin = entry.getValue();
      long usedMin = getTodayForegroundMinutes(context, pkg);
      if (usedMin >= limitMin) {
        try {
          if (!dpm.isPackageSuspended(admin, pkg)) {
            dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
          }
          suspendedByQuota.add(pkg);
        } catch (Exception e) {
          Log.w(TAG, "Failed suspending quota-exceeded package: " + pkg, e);
        }
      }
    }
    prefs.edit().putStringSet(KEY_QUOTA_SUSPENDED_TODAY, suspendedByQuota).apply();
  }

  // --- One-Tap Immediate Device Lockdown ---

  public static long getPanicLockEndMillis(Context context) {
    return getPrefs(context).getLong(KEY_PANIC_LOCK_END_MILLIS, 0L);
  }

  public static boolean isPanicLockActive(Context context) {
    return getPanicLockEndMillis(context) > System.currentTimeMillis();
  }

  public static Set<String> getPanicLockPackages(Context context) {
    Set<String> saved =
        getPrefs(context).getStringSet(KEY_PANIC_LOCK_PACKAGES, Collections.emptySet());
    if (!saved.isEmpty()) {
      return new HashSet<>(saved);
    }
    // Default Panic Lock targets: all installed browsers + common social/video apps
    Set<String> defaults = new HashSet<>(Arrays.asList(BROWSER_AND_WEBVIEW_PACKAGES));
    defaults.remove("com.google.android.webview");
    defaults.remove("com.android.webview");
    defaults.addAll(getInstalledUnmanagedBrowsers(context));
    defaults.add("com.google.android.youtube");
    defaults.add("com.instagram.android");
    defaults.add("com.zhiliaoapp.musically");
    defaults.add("com.ss.android.ugc.trill");
    defaults.add("com.twitter.android");
    defaults.add("com.reddit.frontpage");
    defaults.add("org.telegram.messenger");
    defaults.add("org.telegram.messenger.web");
    return defaults;
  }

  public static void setPanicLockPackagesDirect(Context context, Set<String> packages) {
    getPrefs(context).edit().putStringSet(KEY_PANIC_LOCK_PACKAGES, new HashSet<>(packages)).apply();
  }

  /**
   * Intelligently scans installed applications and auto-detects distraction apps,
   * games, social networks, video streaming, news feeds, and all browsers.
   */
  public static Set<String> autoDetectDistractionApps(Context context) {
    PackageManager pm = context.getPackageManager();
    Set<String> distractionPkgs = new HashSet<>();
    Set<String> allKnownBrowsers = getAllKnownUnmanagedBrowsers(context);

    // Common top distraction apps device-wide
    Set<String> topDistractionSignatures =
        new HashSet<>(
            Arrays.asList(
                "com.google.android.youtube",
                "com.google.android.apps.youtube.music",
                "com.google.android.apps.youtube.kids",
                "com.zhiliaoapp.musically",
                "com.ss.android.ugc.trill",
                "com.instagram.android",
                "com.facebook.katana",
                "com.facebook.lite",
                "com.facebook.orca",
                "com.twitter.android",
                "com.reddit.frontpage",
                "com.snapchat.android",
                "com.netflix.mediaclient",
                "tv.twitch.android.app",
                "com.discord",
                "com.pinterest",
                "com.tumblr",
                "org.telegram.messenger",
                "org.thunderdog.challegram",
                "com.valvesoftware.android.steam.community",
                "com.amazon.avod.thirdpartyclient",
                "com.disney.disneyplus",
                "com.hulu.plus",
                "com.crunchyroll.crunchyroll"));

    List<ApplicationInfo> installedApps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
    for (ApplicationInfo app : installedApps) {
      if (app == null || TextUtils.isEmpty(app.packageName)) {
        continue;
      }
      String pkg = app.packageName;

      // Never include TestDPC itself or exempt system packages
      if (context.getPackageName().equals(pkg) || isExemptSystemPackage(context, pkg)) {
        continue;
      }

      // 1. Browsers (all 1,267 catalog browsers + Chrome/Edge)
      if (allKnownBrowsers.contains(pkg) || Arrays.asList(BROWSER_AND_WEBVIEW_PACKAGES).contains(pkg)) {
        distractionPkgs.add(pkg);
        continue;
      }

      // 2. Known top distraction apps
      if (topDistractionSignatures.contains(pkg)) {
        distractionPkgs.add(pkg);
        continue;
      }

      // 3. Android OS App Categories (API 26+)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        int category = app.category;
        if (category == ApplicationInfo.CATEGORY_GAME
            || category == ApplicationInfo.CATEGORY_SOCIAL
            || category == ApplicationInfo.CATEGORY_VIDEO
            || category == ApplicationInfo.CATEGORY_NEWS) {
          distractionPkgs.add(pkg);
          continue;
        }
      }

      // 4. Legacy game flag
      if ((app.flags & ApplicationInfo.FLAG_IS_GAME) != 0) {
        distractionPkgs.add(pkg);
      }
    }
    return distractionPkgs;
  }

  /**
   * Intelligently scans installed applications and auto-detects essential productivity tools
   * (Phone Dialer, SMS, Clock/Alarm, Calculator, Calendar, Camera, Maps).
   */
  public static Set<String> autoDetectEssentialApps(Context context) {
    PackageManager pm = context.getPackageManager();
    Set<String> essentialPkgs = new HashSet<>();
    essentialPkgs.add(context.getPackageName());

    // 1. Default Phone Dialer
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        android.telecom.TelecomManager tm =
            (android.telecom.TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
        if (tm != null) {
          String dialer = tm.getDefaultDialerPackage();
          if (!TextUtils.isEmpty(dialer)) {
            essentialPkgs.add(dialer);
          }
        }
      }
    } catch (Exception ignored) {
    }
    try {
      Intent dialIntent = new Intent(Intent.ACTION_DIAL);
      ResolveInfo res = pm.resolveActivity(dialIntent, PackageManager.MATCH_DEFAULT_ONLY);
      if (res != null && res.activityInfo != null && !TextUtils.isEmpty(res.activityInfo.packageName)) {
        essentialPkgs.add(res.activityInfo.packageName);
      }
    } catch (Exception ignored) {
    }

    // 2. Default SMS
    try {
      String sms = android.provider.Telephony.Sms.getDefaultSmsPackage(context);
      if (!TextUtils.isEmpty(sms)) {
        essentialPkgs.add(sms);
      }
    } catch (Exception ignored) {
    }
    try {
      Intent smsIntent = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"));
      ResolveInfo res = pm.resolveActivity(smsIntent, PackageManager.MATCH_DEFAULT_ONLY);
      if (res != null && res.activityInfo != null && !TextUtils.isEmpty(res.activityInfo.packageName)) {
        essentialPkgs.add(res.activityInfo.packageName);
      }
    } catch (Exception ignored) {
    }

    // 3. Clock / Alarm
    try {
      Intent clockIntent = new Intent(android.provider.AlarmClock.ACTION_SET_ALARM);
      ResolveInfo res = pm.resolveActivity(clockIntent, PackageManager.MATCH_DEFAULT_ONLY);
      if (res != null && res.activityInfo != null && !TextUtils.isEmpty(res.activityInfo.packageName)) {
        essentialPkgs.add(res.activityInfo.packageName);
      }
    } catch (Exception ignored) {
    }

    // 4. Calculator
    String[] knownCalculators = {
      "com.google.android.calculator",
      "com.sec.android.app.popupcalculator",
      "com.android.calculator2",
      "com.miui.calculator"
    };
    for (String calc : knownCalculators) {
      try {
        pm.getApplicationInfo(calc, 0);
        essentialPkgs.add(calc);
        break;
      } catch (PackageManager.NameNotFoundException ignored) {
      }
    }

    // 5. Calendar
    String[] knownCalendars = {
      "com.google.android.calendar",
      "com.samsung.android.calendar",
      "com.android.calendar"
    };
    for (String cal : knownCalendars) {
      try {
        pm.getApplicationInfo(cal, 0);
        essentialPkgs.add(cal);
        break;
      } catch (PackageManager.NameNotFoundException ignored) {
      }
    }

    // 6. Camera
    try {
      Intent camIntent = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
      ResolveInfo res = pm.resolveActivity(camIntent, PackageManager.MATCH_DEFAULT_ONLY);
      if (res != null && res.activityInfo != null && !TextUtils.isEmpty(res.activityInfo.packageName)) {
        essentialPkgs.add(res.activityInfo.packageName);
      }
    } catch (Exception ignored) {
    }

    // 7. Maps
    String[] knownMaps = {
      "com.google.android.apps.maps",
      "com.waze"
    };
    for (String map : knownMaps) {
      try {
        pm.getApplicationInfo(map, 0);
        essentialPkgs.add(map);
        break;
      } catch (PackageManager.NameNotFoundException ignored) {
      }
    }

    return essentialPkgs;
  }

  public static int autoPopulatePanicLockTargets(Context context) {
    Set<String> detected = autoDetectDistractionApps(context);
    setPanicLockPackagesDirect(context, detected);
    return detected.size();
  }

  public static int autoPopulateKioskAllowedApps(Context context) {
    Set<String> detected = autoDetectEssentialApps(context);
    setKioskAllowedPackages(context, detected);
    return detected.size();
  }

  @TargetApi(VERSION_CODES.N)
  public static void startPanicLockDirect(Context context, int durationMinutes) {
    long endMillis =
        System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(Math.max(1, durationMinutes));
    getPrefs(context).edit().putLong(KEY_PANIC_LOCK_END_MILLIS, endMillis).apply();
    reconcilePanicLock(context);
    scheduleNextExactReconcileAlarm(context);
  }

  @TargetApi(VERSION_CODES.N)
  public static void extendPanicLockDirect(Context context, int durationMinutes) {
    long currentEnd = Math.max(System.currentTimeMillis(), getPanicLockEndMillis(context));
    long newEnd = currentEnd + TimeUnit.MINUTES.toMillis(Math.max(1, durationMinutes));
    getPrefs(context).edit().putLong(KEY_PANIC_LOCK_END_MILLIS, newEnd).apply();
    reconcilePanicLock(context);
    scheduleNextExactReconcileAlarm(context);
  }

  @TargetApi(VERSION_CODES.N)
  public static void setPanicLockEndMillisDirect(Context context, long endMillis) {
    getPrefs(context).edit().putLong(KEY_PANIC_LOCK_END_MILLIS, Math.max(0L, endMillis)).apply();
    reconcilePanicLock(context);
    scheduleNextExactReconcileAlarm(context);
  }

  @TargetApi(VERSION_CODES.N)
  public static void clearPanicLockDirect(Context context) {
    getPrefs(context).edit().putLong(KEY_PANIC_LOCK_END_MILLIS, 0L).apply();
    reconcilePanicLock(context);
  }

  @TargetApi(VERSION_CODES.N)
  public static void reconcilePanicLock(Context context) {
    if (Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    Set<String> suspendedByPanic =
        new HashSet<>(prefs.getStringSet(KEY_PANIC_CURRENTLY_SUSPENDED, Collections.emptySet()));

    if (isPanicLockActive(context)) {
      for (String pkg : getPanicLockPackages(context)) {
        if (isExemptSystemPackage(context, pkg)) {
          continue;
        }
        try {
          if (!dpm.isPackageSuspended(admin, pkg)) {
            dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
          }
          suspendedByPanic.add(pkg);
        } catch (Exception e) {
          Log.w(TAG, "Failed suspending panic target pkg: " + pkg, e);
        }
      }
      prefs.edit().putStringSet(KEY_PANIC_CURRENTLY_SUSPENDED, suspendedByPanic).apply();
    } else if (!suspendedByPanic.isEmpty()) {
      for (String pkg : suspendedByPanic) {
        dpm.setPackagesSuspended(admin, new String[] {pkg}, false);
      }
      prefs
          .edit()
          .putStringSet(KEY_PANIC_CURRENTLY_SUSPENDED, Collections.emptySet())
          .putLong(KEY_PANIC_LOCK_END_MILLIS, 0L)
          .apply();
    }
  }

  public static String getBlockedSettingsSectionsRaw(Context context) {
    return getPrefs(context).getString(KEY_BLOCKED_SETTINGS_SECTIONS, "");
  }

  public static List<String> getBlockedSettingsSections(Context context) {
    String raw = getBlockedSettingsSectionsRaw(context);
    List<String> list = new ArrayList<>();
    if (!TextUtils.isEmpty(raw)) {
      for (String part : raw.split("[,\\n\\r]+")) {
        String trimmed = part.trim().toLowerCase();
        if (!trimmed.isEmpty()) {
          list.add(trimmed);
        }
      }
    }
    return list;
  }

  public static void setBlockedSettingsSectionsDirect(Context context, String rawSections) {
    getPrefs(context).edit().putString(KEY_BLOCKED_SETTINGS_SECTIONS, rawSections.trim()).apply();
    removePendingChange(context, ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS);
  }

  public static void applyBrowserAndWebViewPolicies(Context context) {
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    Bundle browserRestrictions = new Bundle();
    if (isBrowserIncognitoDisabled(context)) {
      browserRestrictions.putInt("IncognitoModeAvailability", 1);
    }
    if (isBrowserSafeSearchForced(context)) {
      browserRestrictions.putBoolean("ForceGoogleSafeSearch", true);
    }
    int ytMode = getYouTubeRestrictedMode(context);
    if (ytMode > 0) {
      browserRestrictions.putInt("ForceYouTubeRestrict", ytMode);
    }
    if (isBrowserHistoryLocked(context)) {
      browserRestrictions.putBoolean("AllowDeletingBrowserHistory", false);
    }
    List<String> blockedUrls = new ArrayList<>(getBrowserUrlBlocklist(context));
    if (isBrowserSafeSearchForced(context)) {
      // Multi-engine SafeSearch enforcement: block SafeSearch-Off URL flags & preference pages
      blockedUrls.add("google.com/safesearch*");
      blockedUrls.add("www.google.com/safesearch*");
      blockedUrls.add("google.com/preferences*");
      blockedUrls.add("www.google.com/preferences*");
      blockedUrls.add("duckduckgo.com/?*kp=-2*");
      blockedUrls.add("duckduckgo.com/?*kp=-1*");
      blockedUrls.add("duckduckgo.com/settings*");
      blockedUrls.add("start.duckduckgo.com/?*kp=-2*");
      blockedUrls.add("bing.com/*adlt=off*");
      blockedUrls.add("bing.com/*adlt=demote*");
      blockedUrls.add("www.bing.com/*adlt=off*");
      blockedUrls.add("www.bing.com/account/general*");
      blockedUrls.add("search.brave.com/*safesearch=off*");
      blockedUrls.add("search.yahoo.com/preferences*");
      blockedUrls.add("search.yahoo.com/*vm=p*");
      blockedUrls.add("ecosia.org/*safesearch=0*");
      blockedUrls.add("www.ecosia.org/*safesearch=0*");
      blockedUrls.add("qwant.com/*&s=0*");
    }
    if (isShortsAndReelsBlocked(context)) {
      blockedUrls.add("youtube.com/shorts*");
      blockedUrls.add("m.youtube.com/shorts*");
      blockedUrls.add("instagram.com/reels*");
      blockedUrls.add("facebook.com/reel*");
    }
    if (isTelegramAdultShieldEnabled(context)) {
      blockedUrls.add("t.me/joinchat*");
      blockedUrls.add("t.me/+*");
      blockedUrls.add("telegram.me/joinchat*");
    }
    List<String> searchEngineBlocked = SearchEngineCatalog.getBlockedDomainsForPolicy(context);
    for (String seDomain : searchEngineBlocked) {
      if (blockedUrls.size() >= 950) {
        break;
      }
      blockedUrls.add(seDomain);
    }
    if (isBuiltinAdultPackEnabled(context)) {
      for (String d : getBuiltinAdultPackDomains(context)) {
        if (blockedUrls.size() >= 950) {
          break; // Stay within Chromium's 1,000-entry URLBlocklist limit
        }
        blockedUrls.add(d);
      }
    }
    String[] blockedArray = blockedUrls.toArray(new String[0]);
    if (!blockedUrls.isEmpty()) {
      browserRestrictions.putStringArray("URLBlocklist", blockedArray);
      browserRestrictions.putStringArray("URLBlacklist", blockedArray);
    }

    String dohMode = getBrowserDohMode(context);
    String dohTemplate = getBrowserDohTemplate(context);
    if (!TextUtils.isEmpty(dohMode) && !"off".equalsIgnoreCase(dohMode)) {
      browserRestrictions.putString("DnsOverHttpsMode", dohMode);
      if (!TextUtils.isEmpty(dohTemplate)) {
        browserRestrictions.putString("DnsOverHttpsTemplates", dohTemplate);
      }
    } else {
      browserRestrictions.putString("DnsOverHttpsMode", "off");
    }
    // Prevent ERR_QUIC_PROTOCOL_ERROR on emulators and restrictive firewalls by falling back to standard TLS
    browserRestrictions.putBoolean("QuicAllowed", false);

    for (String pkg : BROWSER_AND_WEBVIEW_PACKAGES) {
      try {
        Bundle pkgRestrictions = new Bundle(browserRestrictions);
        if ("com.microsoft.emmx".equals(pkg)) {
          java.util.LinkedHashSet<String> forcedExtensions = new java.util.LinkedHashSet<>();
          if (isEdgePluckyEnforced(context)) {
            forcedExtensions.add(
                "mbiehjpcjnckjbpegnahbjgeddpmeigj;https://edge.microsoft.com/extensionwebstorebase/v1/crx");
          }
          forcedExtensions.addAll(getCustomBrowserExtensions(context));
          if (!forcedExtensions.isEmpty()) {
            pkgRestrictions.putStringArray(
                "ExtensionInstallForcelist", forcedExtensions.toArray(new String[0]));
          }
        }
        dpm.setApplicationRestrictions(admin, pkg, pkgRestrictions);
      } catch (SecurityException | IllegalArgumentException e) {
        Log.w(TAG, "Could not set browser restrictions for " + pkg, e);
      }
    }

    boolean smartWebView = isSmartWebViewEnforcementEnabled(context);
    PackageManager pm = context.getPackageManager();
    Set<String> hostTargets = new HashSet<>();
    for (ResolveInfo res : getLauncherApps(pm)) {
      hostTargets.add(res.activityInfo.packageName);
    }
    hostTargets.add("com.android.htmlviewer");
    hostTargets.add("com.google.android.HtmlViewer");
    hostTargets.add("com.android.captiveportallogin");
    hostTargets.add("com.google.android.captiveportallogin");
    for (String browserPkg : BROWSER_AND_WEBVIEW_PACKAGES) {
      hostTargets.remove(browserPkg);
    }
    hostTargets.remove(context.getPackageName());

    final String webViewPrefix = "com.android.browser:";
    for (String hostPkg : hostTargets) {
      try {
        Bundle existing = dpm.getApplicationRestrictions(admin, hostPkg);
        Bundle updated = existing != null ? new Bundle(existing) : new Bundle();
        for (String key : new HashSet<>(updated.keySet())) {
          if (key != null && key.startsWith(webViewPrefix)) {
            updated.remove(key);
          }
        }
        if (smartWebView) {
          if (isBrowserSafeSearchForced(context)) {
            updated.putBoolean(webViewPrefix + "ForceGoogleSafeSearch", true);
          }
          ytMode = getYouTubeRestrictedMode(context);
          if (ytMode > 0) {
            updated.putInt(webViewPrefix + "ForceYouTubeRestrict", ytMode);
          }
          if (!blockedUrls.isEmpty()) {
            updated.putStringArray(webViewPrefix + "URLBlocklist", blockedArray);
            updated.putStringArray(webViewPrefix + "URLBlacklist", blockedArray);
          }
        }
        dpm.setApplicationRestrictions(admin, hostPkg, updated);
      } catch (SecurityException | IllegalArgumentException e) {
        Log.d(TAG, "Host package restrictions skipped for " + hostPkg + ": " + e.getMessage());
      }
    }
  }

  public static List<String> getInstalledBrowsers(Context context) {
    PackageManager pm = context.getPackageManager();
    Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.example.com"));
    probe.addCategory(Intent.CATEGORY_BROWSABLE);
    List<ResolveInfo> handlers = pm.queryIntentActivities(probe, PackageManager.MATCH_ALL);
    Set<String> pkgs = new LinkedHashSet<>();
    for (ResolveInfo res : handlers) {
      if (res.activityInfo != null && !TextUtils.isEmpty(res.activityInfo.packageName)) {
        String pkg = res.activityInfo.packageName;
        if (!context.getPackageName().equals(pkg)
            && !"com.android.htmlviewer".equals(pkg)
            && !"com.google.android.HtmlViewer".equals(pkg)
            && !"com.android.captiveportallogin".equals(pkg)
            && !"com.google.android.captiveportallogin".equals(pkg)) {
          pkgs.add(pkg);
        }
      }
    }
    for (String pkg : BROWSER_AND_WEBVIEW_PACKAGES) {
      try {
        if (!"com.google.android.webview".equals(pkg) && !"com.android.webview".equals(pkg)) {
          pm.getPackageInfo(pkg, 0);
          pkgs.add(pkg);
        }
      } catch (PackageManager.NameNotFoundException ignored) {}
    }
    return new ArrayList<>(pkgs);
  }

  public static String getCurrentHomeLauncherPackage(Context context) {
    PackageManager pm = context.getPackageManager();
    Intent homeProbe = new Intent(Intent.ACTION_MAIN);
    homeProbe.addCategory(Intent.CATEGORY_HOME);
    ResolveInfo res = pm.resolveActivity(homeProbe, PackageManager.MATCH_DEFAULT_ONLY);
    if (res != null && res.activityInfo != null) {
      return res.activityInfo.packageName;
    }
    List<ResolveInfo> all = pm.queryIntentActivities(homeProbe, PackageManager.MATCH_ALL);
    if (!all.isEmpty() && all.get(0).activityInfo != null) {
      return all.get(0).activityInfo.packageName;
    }
    return null;
  }

  public static String getLockedDefaultBrowserPackage(Context context) {
    String saved = getPrefs(context).getString(KEY_LOCKED_DEFAULT_BROWSER_PKG, null);
    if (!TextUtils.isEmpty(saved)) {
      return saved;
    }
    PackageManager pm = context.getPackageManager();
    try {
      pm.getPackageInfo("com.microsoft.emmx", 0);
      return "com.microsoft.emmx";
    } catch (PackageManager.NameNotFoundException ignored) {}

    try {
      pm.getPackageInfo("com.android.chrome", 0);
      return "com.android.chrome";
    } catch (PackageManager.NameNotFoundException ignored) {}

    List<String> installed = getInstalledBrowsers(context);
    return !installed.isEmpty() ? installed.get(0) : "com.android.chrome";
  }

  public static void setLockedDefaultBrowserPackageDirect(Context context, String pkg) {
    getPrefs(context).edit().putString(KEY_LOCKED_DEFAULT_BROWSER_PKG, pkg).apply();
    removePendingChange(context, ACTION_TYPE_SET_DEFAULT_BROWSER_PKG);
    updatePersistentDefaultApps(context);
  }

  public static boolean isExclusiveBrowserModeEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_EXCLUSIVE_BROWSER_MODE, false);
  }

  public static void setExclusiveBrowserModeDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_EXCLUSIVE_BROWSER_MODE, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE);
    updatePersistentDefaultApps(context);
  }

  public static boolean isLockDefaultLauncherEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_LOCK_DEFAULT_LAUNCHER, false);
  }

  public static void setLockDefaultLauncherDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_LOCK_DEFAULT_LAUNCHER, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_LOCK_LAUNCHER);
    updatePersistentDefaultApps(context);
  }

  public static boolean isLockDefaultAppsSettingsEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_LOCK_DEFAULT_APPS_SETTINGS, true);
  }

  public static void setLockDefaultAppsSettingsDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_LOCK_DEFAULT_APPS_SETTINGS, enabled).apply();
  }

  public static boolean updatePersistentDefaultBrowserLock(Context context, boolean enableLock) {
    return updatePersistentDefaultApps(context);
  }

  public static boolean updatePersistentDefaultApps(Context context) {
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return false;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    PackageManager pm = context.getPackageManager();

    boolean enableLock = isLockDefaultBrowserEnabled(context);
    String targetBrowserPkg = getLockedDefaultBrowserPackage(context);
    boolean exclusiveBrowser = isExclusiveBrowserModeEnabled(context);
    boolean lockLauncher = isLockDefaultLauncherEnabled(context);

    // 1. Clear persistent browser activities
    for (String pkg : BROWSER_AND_WEBVIEW_PACKAGES) {
      try {
        dpm.clearPackagePersistentPreferredActivities(admin, pkg);
      } catch (SecurityException | IllegalArgumentException ignored) {}
    }
    for (String pkg : getInstalledUnmanagedBrowsers(context)) {
      try {
        dpm.clearPackagePersistentPreferredActivities(admin, pkg);
      } catch (SecurityException | IllegalArgumentException ignored) {}
    }

    // 2. Clear launcher activities if unlocked or changing
    Intent homeProbe = new Intent(Intent.ACTION_MAIN);
    homeProbe.addCategory(Intent.CATEGORY_HOME);
    List<ResolveInfo> homeHandlers = pm.queryIntentActivities(homeProbe, PackageManager.MATCH_ALL);
    for (ResolveInfo res : homeHandlers) {
      if (res.activityInfo != null) {
        try {
          dpm.clearPackagePersistentPreferredActivities(admin, res.activityInfo.packageName);
        } catch (SecurityException | IllegalArgumentException ignored) {}
      }
    }

    // 3. Handle Exclusive Browser Mode Unsuspend if lock is off or exclusive mode is off
    Set<String> suspendedByExclusive =
        new HashSet<>(getPrefs(context).getStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, Collections.emptySet()));
    if (!enableLock || !exclusiveBrowser) {
      if (!suspendedByExclusive.isEmpty()) {
        for (String pkg : suspendedByExclusive) {
          try {
            dpm.setPackagesSuspended(admin, new String[] {pkg}, false);
          } catch (Exception e) {
            Log.w(TAG, "Failed unsuspending exclusive browser: " + pkg, e);
          }
        }
        getPrefs(context).edit().putStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, Collections.emptySet()).apply();
      }
    }

    if (!enableLock) {
      return true;
    }

    // 4. Register Persistent Preferred Browser
    Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.example.com"));
    probe.addCategory(Intent.CATEGORY_BROWSABLE);
    if (!TextUtils.isEmpty(targetBrowserPkg)) {
      probe.setPackage(targetBrowserPkg);
    }
    List<ResolveInfo> handlers = pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY);
    if (handlers.isEmpty()) {
      handlers = pm.queryIntentActivities(probe, PackageManager.MATCH_ALL);
    }
    ComponentName chosenBrowser = null;
    if (!handlers.isEmpty() && handlers.get(0).activityInfo != null) {
      chosenBrowser = new ComponentName(handlers.get(0).activityInfo.packageName, handlers.get(0).activityInfo.name);
    } else {
      probe.setPackage(null);
      handlers = pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY);
      if (!handlers.isEmpty() && handlers.get(0).activityInfo != null) {
        chosenBrowser = new ComponentName(handlers.get(0).activityInfo.packageName, handlers.get(0).activityInfo.name);
      }
    }

    if (chosenBrowser != null) {
      IntentFilter webFilter = new IntentFilter(Intent.ACTION_VIEW);
      webFilter.addCategory(Intent.CATEGORY_DEFAULT);
      webFilter.addCategory(Intent.CATEGORY_BROWSABLE);
      webFilter.addDataScheme("http");
      webFilter.addDataScheme("https");
      dpm.addPersistentPreferredActivity(admin, webFilter, chosenBrowser);
      Log.i(TAG, "Locked persistent default browser to: " + chosenBrowser.flattenToShortString());
    }

    // 5. Exclusive Browser Mode: Suspend all other browsers
    if (exclusiveBrowser && chosenBrowser != null) {
      String chosenPkg = chosenBrowser.getPackageName();
      Set<String> toSuspend = new HashSet<>();
      for (String bPkg : BROWSER_AND_WEBVIEW_PACKAGES) {
        if (!bPkg.equals(chosenPkg) && !"com.google.android.webview".equals(bPkg) && !"com.android.webview".equals(bPkg) && !isExemptSystemPackage(context, bPkg)) {
          toSuspend.add(bPkg);
        }
      }
      toSuspend.addAll(getInstalledUnmanagedBrowsers(context));
      toSuspend.remove(chosenPkg);

      Set<String> newlySuspended = new HashSet<>(suspendedByExclusive);
      for (String pkg : toSuspend) {
        try {
          pm.getPackageInfo(pkg, 0);
          if (!dpm.isPackageSuspended(admin, pkg)) {
            dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
            newlySuspended.add(pkg);
          }
        } catch (PackageManager.NameNotFoundException ignored) {
        } catch (Exception e) {
          Log.w(TAG, "Failed suspending secondary browser: " + pkg, e);
        }
      }
      getPrefs(context).edit().putStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, newlySuspended).apply();
    }

    // 6. Lock Home Launcher
    if (lockLauncher) {
      String chosenHomePkg = getPrefs(context).getString(KEY_LOCKED_DEFAULT_LAUNCHER_PKG, null);
      if (TextUtils.isEmpty(chosenHomePkg)) {
        chosenHomePkg = getCurrentHomeLauncherPackage(context);
      }
      if (!TextUtils.isEmpty(chosenHomePkg)) {
        Intent targetHomeProbe = new Intent(Intent.ACTION_MAIN);
        targetHomeProbe.addCategory(Intent.CATEGORY_HOME);
        targetHomeProbe.setPackage(chosenHomePkg);
        List<ResolveInfo> targetHomeHandlers = pm.queryIntentActivities(targetHomeProbe, PackageManager.MATCH_ALL);
        if (!targetHomeHandlers.isEmpty() && targetHomeHandlers.get(0).activityInfo != null) {
          ComponentName chosenHome =
              new ComponentName(chosenHomePkg, targetHomeHandlers.get(0).activityInfo.name);
          dpm.addPersistentPreferredActivity(admin, Util.getHomeIntentFilter(), chosenHome);
          getPrefs(context).edit().putString(KEY_LOCKED_DEFAULT_LAUNCHER_PKG, chosenHomePkg).apply();
          Log.i(TAG, "Locked persistent home launcher to: " + chosenHome.flattenToShortString());
        }
      }
    }

    return true;
  }

  // --- Locked Private DNS (System-Wide Network Content Filtering) ---

  public static final String DNS_MODE_LOCKED_AUTOMATIC = "LOCKED_AUTOMATIC";
  public static final String DNS_MODE_LOCKED_OFF = "LOCKED_OFF";

  // --- OEM Hardening (Xiaomi / MIUI / HyperOS) ---

  public static boolean isXiaomiDevice() {
    String mfg = Build.MANUFACTURER != null ? Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT) : "";
    String brand = Build.BRAND != null ? Build.BRAND.toLowerCase(java.util.Locale.ROOT) : "";
    if (mfg.contains("xiaomi") || brand.contains("xiaomi")
        || brand.contains("redmi") || brand.contains("poco")) {
      return true;
    }
    try {
      String miui = com.afwsamples.testdpc.common.ReflectionUtil.getSystemProperty("ro.miui.ui.version.name");
      if (!TextUtils.isEmpty(miui)) return true;
    } catch (Exception ignored) {}
    try {
      String hyper = com.afwsamples.testdpc.common.ReflectionUtil.getSystemProperty("ro.mi.os.version.name");
      if (!TextUtils.isEmpty(hyper)) return true;
    } catch (Exception ignored) {}
    return false;
  }

  public static boolean tryDisableMiuiOptimization(Context context) {
    if (!isXiaomiDevice()) {
      return false;
    }
    boolean success = false;
    try {
      Settings.Secure.putInt(context.getContentResolver(), "miui_optimization", 0);
      success = true;
    } catch (Exception ignored) {}
    try {
      Settings.Global.putInt(context.getContentResolver(), "miui_optimization", 0);
      success = true;
    } catch (Exception ignored) {}
    return success;
  }

  public static void openDeveloperOptions(Context context) {
    try {
      Intent intent = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      context.startActivity(intent);
    } catch (Exception e) {
      Log.w(TAG, "Could not open developer settings directly", e);
      try {
        Intent fallback = new Intent(Settings.ACTION_SETTINGS);
        fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(fallback);
      } catch (Exception ignored) {}
    }
  }

  public static String getLockedPrivateDnsHost(Context context) {
    return getPrefs(context).getString(KEY_LOCKED_PRIVATE_DNS_HOST, "");
  }

  @TargetApi(VERSION_CODES.Q)
  public static boolean setLockedPrivateDnsHostDirect(Context context, String host) {
    if (Util.SDK_INT < VERSION_CODES.Q || !Util.isDeviceOwner(context)) {
      return false;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    try {
      if (TextUtils.isEmpty(host)) {
        dpm.setGlobalPrivateDnsModeOpportunistic(admin);
        dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS);
        getPrefs(context).edit().putString(KEY_LOCKED_PRIVATE_DNS_HOST, "").apply();
      } else if (DNS_MODE_LOCKED_AUTOMATIC.equals(host)) {
        dpm.setGlobalPrivateDnsModeOpportunistic(admin);
        dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS);
        getPrefs(context).edit().putString(KEY_LOCKED_PRIVATE_DNS_HOST, DNS_MODE_LOCKED_AUTOMATIC).apply();
      } else if (DNS_MODE_LOCKED_OFF.equals(host)) {
        try {
          android.provider.Settings.Global.putString(context.getContentResolver(), "private_dns_mode", "off");
        } catch (Exception e) {
          Log.w(TAG, "Failed setting private_dns_mode global setting to off", e);
        }
        dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS);
        getPrefs(context).edit().putString(KEY_LOCKED_PRIVATE_DNS_HOST, DNS_MODE_LOCKED_OFF).apply();
      } else {
        StrictMode.ThreadPolicy oldPolicy = StrictMode.getThreadPolicy();
        StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder().permitAll().build());
        int res;
        try {
          res = dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, host.trim());
        } finally {
          StrictMode.setThreadPolicy(oldPolicy);
        }
        if (res != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
          Log.w(TAG, "setGlobalPrivateDnsModeSpecifiedHost returned: " + res);
        }
        dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS);
        getPrefs(context).edit().putString(KEY_LOCKED_PRIVATE_DNS_HOST, host.trim()).apply();
      }
      removePendingChange(context, ACTION_TYPE_SET_PRIVATE_DNS);
      return true;
    } catch (Exception e) {
      Log.e(TAG, "Failed to set Private DNS host", e);
      return false;
    }
  }

  // --- Event-Driven Captive Portal Sign-in Assist ---

  public static final String KEY_CAPTIVE_PORTAL_ASSIST_ACTIVE = "captive_portal_assist_active";
  private static final long CAPTIVE_PORTAL_FAILSAFE_MS = 180_000L; // 3 minutes failsafe
  private static Handler sCaptivePortalHandler;
  private static Runnable sCaptivePortalFailsafeRunnable;

  public static boolean isCaptivePortalAssistActive(Context context) {
    return getPrefs(context).getBoolean(KEY_CAPTIVE_PORTAL_ASSIST_ACTIVE, false);
  }

  @TargetApi(VERSION_CODES.Q)
  public static synchronized boolean startCaptivePortalAssist(Context context, String reason) {
    if (Util.SDK_INT < VERSION_CODES.Q || !Util.isDeviceOwner(context)) {
      return false;
    }
    String lockedHost = getLockedPrivateDnsHost(context);
    if (TextUtils.isEmpty(lockedHost)) {
      return false;
    }
    ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
    if (cm == null) {
      return false;
    }
    Network activeNetwork = cm.getActiveNetwork();
    NetworkCapabilities caps =
        activeNetwork != null ? cm.getNetworkCapabilities(activeNetwork) : null;
    if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
      Log.w(TAG, "Captive portal assist rejected: active network is not Wi-Fi");
      return false;
    }
    // Anti-abuse check: if Wi-Fi already has validated internet, assist is not permitted
    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
      Log.w(TAG, "Captive portal assist rejected: Wi-Fi already has validated internet");
      return false;
    }

    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    try {
      dpm.setGlobalPrivateDnsModeOpportunistic(admin);
      getPrefs(context).edit().putBoolean(KEY_CAPTIVE_PORTAL_ASSIST_ACTIVE, true).apply();
      Log.i(
          TAG,
          "Captive Portal Assist started (" + reason + "): Dropped Private DNS to Opportunistic");

      // Force network stack to re-evaluate the captive portal
      try {
        cm.reportNetworkConnectivity(activeNetwork, false);
      } catch (Exception e) {
        Log.d(TAG, "reportNetworkConnectivity re-evaluation failed: " + e.getMessage());
      }

      // Schedule strict failsafe timer (3 minutes max) in case user abandons the screen
      if (sCaptivePortalHandler == null) {
        sCaptivePortalHandler = new Handler(Looper.getMainLooper());
      }
      if (sCaptivePortalFailsafeRunnable != null) {
        sCaptivePortalHandler.removeCallbacks(sCaptivePortalFailsafeRunnable);
      }
      sCaptivePortalFailsafeRunnable =
          () -> finishCaptivePortalAssist(context, "3-minute failsafe timeout");
      sCaptivePortalHandler.postDelayed(sCaptivePortalFailsafeRunnable, CAPTIVE_PORTAL_FAILSAFE_MS);
      return true;
    } catch (Exception e) {
      Log.e(TAG, "Failed to engage captive portal assist", e);
      return false;
    }
  }

  @TargetApi(VERSION_CODES.Q)
  public static synchronized void finishCaptivePortalAssist(Context context, String reason) {
    if (sCaptivePortalHandler != null && sCaptivePortalFailsafeRunnable != null) {
      sCaptivePortalHandler.removeCallbacks(sCaptivePortalFailsafeRunnable);
      sCaptivePortalFailsafeRunnable = null;
    }
    if (!isCaptivePortalAssistActive(context)) {
      return;
    }
    getPrefs(context).edit().putBoolean(KEY_CAPTIVE_PORTAL_ASSIST_ACTIVE, false).apply();

    String lockedHost = getLockedPrivateDnsHost(context);
    if (!TextUtils.isEmpty(lockedHost)
        && Util.isDeviceOwner(context)
        && Util.SDK_INT >= VERSION_CODES.Q) {
      final Context appCtx = context.getApplicationContext();
      final String hostToLock = lockedHost.trim();
      java.util.concurrent.Executors.newSingleThreadExecutor()
          .execute(
              () -> {
                DevicePolicyManager dpm = appCtx.getSystemService(DevicePolicyManager.class);
                ComponentName admin = DeviceAdminReceiver.getComponentName(appCtx);
                try {
                  if (DNS_MODE_LOCKED_AUTOMATIC.equals(hostToLock)) {
                    dpm.setGlobalPrivateDnsModeOpportunistic(admin);
                  } else if (DNS_MODE_LOCKED_OFF.equals(hostToLock)) {
                    try {
                      android.provider.Settings.Global.putString(
                          appCtx.getContentResolver(), "private_dns_mode", "off");
                    } catch (Exception ignored) {
                    }
                  } else {
                    dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, hostToLock);
                  }
                  dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS);
                  Log.i(
                      TAG,
                      "Captive Portal Assist finished ("
                          + reason
                          + "): Private DNS re-locked to "
                          + hostToLock);
                } catch (Exception e) {
                  Log.e(TAG, "Failed to re-lock Private DNS after assist", e);
                }
              });
    }
  }

  @TargetApi(VERSION_CODES.Q)
  public static void reconcilePrivateDns(Context context) {
    if (Util.SDK_INT < VERSION_CODES.Q || !Util.isDeviceOwner(context)) {
      return;
    }
    String lockedHost = getLockedPrivateDnsHost(context);
    if (TextUtils.isEmpty(lockedHost)) {
      return;
    }
    if (isCaptivePortalAssistActive(context)) {
      return;
    }
    final Context appCtx = context.getApplicationContext();
    final String targetHost = lockedHost.trim();
    DevicePolicyManager dpm = appCtx.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(appCtx);
    try {
      dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS);
      String currentMode =
          android.provider.Settings.Global.getString(
              appCtx.getContentResolver(), "private_dns_mode");
      String currentSpec =
          android.provider.Settings.Global.getString(
              appCtx.getContentResolver(), "private_dns_specifier");

      if (DNS_MODE_LOCKED_AUTOMATIC.equals(targetHost)) {
        if (!"opportunistic".equals(currentMode)) {
          dpm.setGlobalPrivateDnsModeOpportunistic(admin);
        }
      } else if (DNS_MODE_LOCKED_OFF.equals(targetHost)) {
        if (!"off".equals(currentMode)) {
          try {
            android.provider.Settings.Global.putString(
                appCtx.getContentResolver(), "private_dns_mode", "off");
          } catch (Exception ignored) {
          }
        }
      } else {
        // Fast 0ms check: if already set to hostname + targetHost, skip network DNS resolution!
        if ("hostname".equals(currentMode) && targetHost.equalsIgnoreCase(currentSpec)) {
          return;
        }
        // Run setGlobalPrivateDnsModeSpecifiedHost on a background thread so InetAddress lookup
        // never blocks the Main UI Thread or triggers ANR when network is slow/switching.
        java.util.concurrent.Executors.newSingleThreadExecutor()
            .execute(
                () -> {
                  try {
                    dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, targetHost);
                    dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS);
                    Log.i(TAG, "Reconciled Private DNS to locked host: " + targetHost);
                  } catch (Exception e) {
                    Log.e(TAG, "Failed to reconcile Private DNS in background", e);
                  }
                });
      }
    } catch (Exception e) {
      Log.e(TAG, "Failed to reconcile Private DNS", e);
    }
  }

  @TargetApi(VERSION_CODES.Q)
  public static void onWifiNetworkCapabilitiesChanged(
      Context context, Network network, NetworkCapabilities capabilities) {
    if (Util.SDK_INT < VERSION_CODES.Q || !Util.isDeviceOwner(context)) {
      return;
    }
    String lockedHost = getLockedPrivateDnsHost(context);
    if (TextUtils.isEmpty(lockedHost)) {
      return;
    }

    boolean isPortal =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL);
    boolean isValidated =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);

    if (isValidated) {
      // Network validation confirmed! Immediately snap Private DNS back to strict mode!
      if (isCaptivePortalAssistActive(context)) {
        finishCaptivePortalAssist(context, "NET_CAPABILITY_VALIDATED fired");
      }
    } else if (isPortal) {
      // Captive portal detected by OS
      if (!isCaptivePortalAssistActive(context)) {
        startCaptivePortalAssist(context, "OS detected NET_CAPABILITY_CAPTIVE_PORTAL");
      }
    }
  }

  @TargetApi(VERSION_CODES.Q)
  public static void onWifiNetworkLost(Context context, Network network) {
    if (isCaptivePortalAssistActive(context)) {
      finishCaptivePortalAssist(context, "Wi-Fi disconnected");
    }
  }

  public static void startManualCaptivePortalAssist(Activity activity) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (Util.SDK_INT < VERSION_CODES.Q || !Util.isDeviceOwner(activity)) {
      Toast.makeText(
              activity,
              "Private DNS management requires Device Owner on Android 10+.",
              Toast.LENGTH_SHORT)
          .show();
      return;
    }
    String lockedHost = getLockedPrivateDnsHost(activity);
    if (TextUtils.isEmpty(lockedHost)) {
      Toast.makeText(
              activity, "Private DNS is not locked to a strict filter host.", Toast.LENGTH_SHORT)
          .show();
      return;
    }
    ConnectivityManager cm = activity.getSystemService(ConnectivityManager.class);
    Network activeNetwork = cm != null ? cm.getActiveNetwork() : null;
    NetworkCapabilities caps =
        activeNetwork != null ? cm.getNetworkCapabilities(activeNetwork) : null;
    if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
      Toast.makeText(
              activity,
              "You must be connected to a Wi-Fi network to use Captive Portal Assist.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
      Toast.makeText(
              activity,
              "This Wi-Fi network already has verified internet access.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }

    boolean started = startCaptivePortalAssist(activity, "User tapped Captive Portal Assist");
    if (started) {
      Intent portalIntent =
          new Intent(
              Intent.ACTION_VIEW, Uri.parse("http://connectivitycheck.gstatic.com/generate_204"));
      portalIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      try {
        activity.startActivity(portalIntent);
      } catch (Exception e) {
        Log.w(TAG, "Failed launching captive portal assist activity", e);
      }
      Toast.makeText(
              activity,
              "Captive Portal Assist active: Complete portal sign-in. Private DNS will re-lock the"
                  + " instant connection is verified.",
              Toast.LENGTH_LONG)
          .show();
    } else {
      Toast.makeText(activity, "Could not start Captive Portal Assist.", Toast.LENGTH_SHORT).show();
    }
  }

  // --- Timed Deep-Focus Kiosk Sessions ---

  public static Set<String> getKioskAllowedPackages(Context context) {
    Set<String> saved =
        new HashSet<>(
            getPrefs(context).getStringSet(KEY_KIOSK_ALLOWED_PACKAGES, Collections.emptySet()));
    saved.add(context.getPackageName());
    return saved;
  }

  public static void setKioskAllowedPackages(Context context, Set<String> packages) {
    Set<String> copy = new HashSet<>(packages);
    copy.add(context.getPackageName());
    getPrefs(context).edit().putStringSet(KEY_KIOSK_ALLOWED_PACKAGES, copy).apply();
  }

  public static long getKioskEndMillis(Context context) {
    return getPrefs(context).getLong(KEY_KIOSK_END_MILLIS, 0L);
  }

  public static boolean isKioskSessionActive(Context context) {
    return System.currentTimeMillis() < getKioskEndMillis(context);
  }

  @TargetApi(VERSION_CODES.P)
  public static void startTimedKioskSession(Context context, int durationMinutes) {
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    Set<String> allowed = new HashSet<>(getKioskAllowedPackages(context));
    allowed.add(context.getPackageName());

    // CRITICAL: Include the Home Launcher package so the user can navigate to allowed focus apps
    String currentHome = getCurrentHomeLauncherPackage(context);
    if (!TextUtils.isEmpty(currentHome)) {
      allowed.add(currentHome);
    }
    try {
      PackageManager pm = context.getPackageManager();
      Intent homeProbe = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
      List<ResolveInfo> allHomes = pm.queryIntentActivities(homeProbe, PackageManager.MATCH_ALL);
      for (ResolveInfo ri : allHomes) {
        if (ri.activityInfo != null && !TextUtils.isEmpty(ri.activityInfo.packageName)) {
          allowed.add(ri.activityInfo.packageName);
        }
      }
    } catch (Exception ignored) {}

    dpm.setLockTaskPackages(admin, allowed.toArray(new String[0]));
    if (Util.SDK_INT >= VERSION_CODES.P) {
      dpm.setLockTaskFeatures(
          admin,
          DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO
              | DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD
              | DevicePolicyManager.LOCK_TASK_FEATURE_HOME
              | DevicePolicyManager.LOCK_TASK_FEATURE_OVERVIEW
              | DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS);
    }
    long endMillis = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(durationMinutes);
    getPrefs(context).edit().putLong(KEY_KIOSK_END_MILLIS, endMillis).apply();
  }

  public static void clearKioskSession(Context context) {
    getPrefs(context).edit().putLong(KEY_KIOSK_END_MILLIS, 0L).apply();
    if (Util.isDeviceOwner(context)) {
      DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
      ComponentName admin = DeviceAdminReceiver.getComponentName(context);
      try {
        dpm.setLockTaskPackages(admin, new String[0]);
        if (Util.SDK_INT >= VERSION_CODES.P) {
          dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE);
        }
      } catch (Exception ignored) {}
    }
  }

  public static void extendKioskSession(Context context, int extraMinutes) {
    long currentEnd = getKioskEndMillis(context);
    long base = Math.max(System.currentTimeMillis(), currentEnd);
    long endMillis = base + TimeUnit.MINUTES.toMillis(extraMinutes);
    getPrefs(context).edit().putLong(KEY_KIOSK_END_MILLIS, endMillis).apply();
  }

  // --- Break-Glass Emergency Recovery & Accountability Partner Passcode ---

  public static boolean hasPartnerPasscode(Context context) {
    return !TextUtils.isEmpty(getPrefs(context).getString(KEY_PARTNER_PASSCODE_HASH, ""));
  }

  public static void setPartnerPasscode(Context context, String rawPasscode) {
    String hash = TextUtils.isEmpty(rawPasscode) ? "" : sha256(rawPasscode.trim());
    getPrefs(context).edit().putString(KEY_PARTNER_PASSCODE_HASH, hash).apply();
    removePendingChange(context, ACTION_TYPE_CLEAR_PASSCODE);
  }

  public static boolean verifyPartnerPasscode(Context context, String inputPasscode) {
    String storedHash = getPrefs(context).getString(KEY_PARTNER_PASSCODE_HASH, "");
    if (TextUtils.isEmpty(storedHash) || TextUtils.isEmpty(inputPasscode)) {
      return false;
    }
    return storedHash.equals(sha256(inputPasscode.trim()));
  }

  private static String sha256(String input) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] bytes =
          digest.digest(("testdpc_selfcontrol_salt:" + input).getBytes(StandardCharsets.UTF_8));
      StringBuilder sb = new StringBuilder();
      for (byte b : bytes) {
        sb.append(String.format("%02x", b));
      }
      return sb.toString();
    } catch (NoSuchAlgorithmException e) {
      return String.valueOf(input.hashCode());
    }
  }

  public static void executeEmergencyBreakGlassReset(Context context) {
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    // Clear all enterprise user restrictions
    dpm.clearUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES);
    dpm.clearUserRestriction(admin, UserManager.DISALLOW_FACTORY_RESET);
    dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS);
    dpm.clearUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT);
    dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS);
    dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_DATE_TIME);
    dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES);
    dpm.clearUserRestriction(admin, UserManager.DISALLOW_APPS_CONTROL);
    dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_VPN);
    if (Util.SDK_INT >= VERSION_CODES.M) {
      dpm.clearUserRestriction(admin, UserManager.DISALLOW_NETWORK_RESET);
    }
    dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_TETHERING);
    dpm.clearUserRestriction(admin, "no_change_wifi_state");
    dpm.clearUserRestriction(admin, "no_config_wifi");
    dpm.clearUserRestriction(admin, "no_wifi_direct");
    dpm.clearUserRestriction(admin, "no_wifi_tethering");

    // Reset Private DNS to Opportunistic
    if (Util.SDK_INT >= VERSION_CODES.Q) {
      try {
        dpm.setGlobalPrivateDnsModeOpportunistic(admin);
      } catch (Exception e) {
        Log.w(TAG, "Failed resetting Private DNS to Opportunistic", e);
      }
    }

    // Clear browser managed configurations
    for (String pkg : BROWSER_AND_WEBVIEW_PACKAGES) {
      try {
        dpm.setApplicationRestrictions(admin, pkg, new Bundle());
      } catch (Exception e) {
        Log.w(TAG, "Failed clearing restrictions for " + pkg, e);
      }
    }

    // Clear persistent preferred activities (browser lock)
    try {
      dpm.clearPackagePersistentPreferredActivities(admin, context.getPackageName());
      for (String pkg : BROWSER_AND_WEBVIEW_PACKAGES) {
        dpm.clearPackagePersistentPreferredActivities(admin, pkg);
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed clearing persistent preferred activities", e);
    }

    // Unsuspend any packages that were suspended by Smart Mode, Tamper Watchdog, or Panic Lock
    if (Util.SDK_INT >= VERSION_CODES.N) {
      PackageManager pm = context.getPackageManager();
      for (ResolveInfo res : getLauncherApps(pm)) {
        try {
          if (dpm.isPackageSuspended(admin, res.activityInfo.packageName)) {
            dpm.setPackagesSuspended(admin, new String[] {res.activityInfo.packageName}, false);
          }
        } catch (Exception e) {
          Log.w(TAG, "Failed unsuspending " + res.activityInfo.packageName, e);
        }
      }
    }

    setInstallModeDirect(context, INSTALL_MODE_OFF);
    clearKioskSession(context);
    removePendingChange(context, ACTION_TYPE_EMERGENCY_RESET);

    // Reset preferences
    getPrefs(context).edit().clear().apply();
    Log.w(TAG, "Break-Glass Emergency Reset executed: all policies revoked and cleaned.");
  }

  public static void applyUserRestrictionWithAutoTime(
      Context context, String restrictionKey, boolean enable) {
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (enable) {
      dpm.addUserRestriction(admin, restrictionKey);
      if (UserManager.DISALLOW_CONFIG_DATE_TIME.equals(restrictionKey) && Util.isDeviceOwner(context)) {
        try {
          if (Util.SDK_INT >= VERSION_CODES.R) {
            dpm.setAutoTimeEnabled(admin, true);
          } else {
            dpm.setAutoTimeRequired(admin, true);
          }
        } catch (SecurityException e) {
          Log.w(TAG, "Failed setting auto time policy for DISALLOW_CONFIG_DATE_TIME", e);
        }
      }
    } else {
      dpm.clearUserRestriction(admin, restrictionKey);
    }
  }

  public static List<ResolveInfo> getLauncherApps(PackageManager pm) {
    Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
    mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
    return pm.queryIntentActivities(mainIntent, 0);
  }

  public static List<String> getLauncherPackageList(Context context) {
    PackageManager pm = context.getPackageManager();
    List<String> packages = new ArrayList<>();
    List<ResolveInfo> resolvers = getLauncherApps(pm);
    Collections.sort(resolvers, new ResolveInfo.DisplayNameComparator(pm));
    for (ResolveInfo res : resolvers) {
      if (res.activityInfo != null) {
        String pkg = res.activityInfo.packageName;
        if (!packages.contains(pkg) && !isExemptSystemPackage(context, pkg)) {
          packages.add(pkg);
        }
      }
    }
    return packages;
  }

  public static boolean isExemptSystemPackage(Context context, String packageName) {
    if (context.getPackageName().equals(packageName)) {
      return true;
    }
    if ("com.android.settings".equals(packageName) || "com.android.systemui".equals(packageName)) {
      return true;
    }
    return false;
  }

  public static final int ZERO_DELAY_NOTIFICATION_ID = 10099;

  public static void checkAndNotifyZeroDelay(Context context) {
    if (context == null) {
      return;
    }
    NotificationManager nm =
        (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
    if (nm == null) {
      return;
    }
    int delayMin = getDelayMinutes(context);
    if (delayMin == 0) {
      Intent intent = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
      if (intent == null) {
        intent = new Intent(context, PolicyManagementActivity.class);
      }
      intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
      PendingIntent pi =
          PendingIntent.getActivity(
              context,
              0,
              intent,
              PendingIntent.FLAG_UPDATE_CURRENT
                  | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                      ? PendingIntent.FLAG_IMMUTABLE
                      : 0));

      String title = "⚠️ Cooldown Delay is 0m (Unprotected)";
      String body =
          "Your device protection has no cooldown delay. All policies can be disabled immediately without waiting. Tap to set an effective cooldown delay.";

      Notification notification =
          NotificationUtil.getNotificationBuilder(context)
              .setSmallIcon(R.drawable.ic_launcher)
              .setContentTitle(title)
              .setContentText(body)
              .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
              .setPriority(NotificationCompat.PRIORITY_HIGH)
              .setOngoing(true)
              .setOnlyAlertOnce(true)
              .setContentIntent(pi)
              .build();
      nm.notify(ZERO_DELAY_NOTIFICATION_ID, notification);
    } else {
      nm.cancel(ZERO_DELAY_NOTIFICATION_ID);
    }
  }

  private static void notifySmartSuspended(Context context, String packageName) {
    String label = getAppLabel(context, packageName);
    String title = context.getString(R.string.self_control_smart_suspended_title);
    String body = context.getString(R.string.self_control_smart_suspended_body, label, packageName);
    Notification notification =
        NotificationUtil.getNotificationBuilder(context)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
            .setDefaults(Notification.DEFAULT_LIGHTS)
            .setOnlyAlertOnce(true)
            .build();
    NotificationManager nm =
        (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
    if (nm != null) {
      nm.notify(SMART_SUSPEND_NOTIFICATION_ID, notification);
    }
  }

  public static String getAppLabel(Context context, String packageName) {
    PackageManager pm = context.getPackageManager();
    try {
      ApplicationInfo info =
          pm.getApplicationInfo(packageName, PackageManager.GET_UNINSTALLED_PACKAGES);
      CharSequence label = pm.getApplicationLabel(info);
      if (!TextUtils.isEmpty(label)) {
        return label.toString();
      }
    } catch (PackageManager.NameNotFoundException ignored) {
    }
    return packageName;
  }

  private static void addNormalizedLabelVariants(Set<String> out, String rawLabel) {
    if (TextUtils.isEmpty(rawLabel)) {
      return;
    }
    String lower = rawLabel.trim().toLowerCase(Locale.ROOT);
    if (lower.length() < 3) {
      return;
    }
    out.add(lower);

    // Strip common suffixes like " service" or " accessibility" (e.g. "link to windows service" -> "link to windows")
    String[] suffixes = {" service", " accessibility", " blocker", " app"};
    for (String suffix : suffixes) {
      if (lower.endsWith(suffix)) {
        String stripped = lower.substring(0, lower.length() - suffix.length()).trim();
        if (stripped.length() >= 4 && !isBenignSystemKeyword(stripped)) {
          out.add(stripped);
        }
      }
    }

    // Extract primary brand prefix before separators like " - ", " – ", ": ", " ("
    String[] separators = {" - ", " – ", ": ", " ("};
    for (String sep : separators) {
      int idx = lower.indexOf(sep);
      if (idx >= 4) {
        String prefix = lower.substring(0, idx).trim();
        if (prefix.length() >= 4 && !isBenignSystemKeyword(prefix)) {
          out.add(prefix);
        }
      }
    }
  }

  public static Set<String> getCompanionLabels(Context context, String packageName) {
    Set<String> labels = new HashSet<>();
    if (TextUtils.isEmpty(packageName)) {
      return labels;
    }
    Set<String> targetPkgs = new LinkedHashSet<>();
    targetPkgs.add(packageName);
    if ("com.samsung.android.mdx".equals(packageName)
        || "com.microsoft.appmanager".equals(packageName)
        || "com.samsung.android.mdx.kit".equals(packageName)) {
      targetPkgs.add("com.samsung.android.mdx");
      targetPkgs.add("com.microsoft.appmanager");
      targetPkgs.add("com.samsung.android.mdx.kit");
    }

    PackageManager pm = context.getPackageManager();
    for (String pkg : targetPkgs) {
      try {
        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
        CharSequence appLabel = pm.getApplicationLabel(ai);
        if (appLabel != null && appLabel.length() > 0) {
          addNormalizedLabelVariants(labels, appLabel.toString());
        }
        if (ai.nonLocalizedLabel != null && ai.nonLocalizedLabel.length() > 0) {
          addNormalizedLabelVariants(labels, ai.nonLocalizedLabel.toString());
        }
        // Extract multi-locale labels across device locales and locales bundled in the APK
        if (ai.labelRes != 0) {
          try {
            android.content.res.Resources res = pm.getResourcesForApplication(pkg);
            if (res != null) {
              Set<Locale> targetLocales = new LinkedHashSet<>();
              targetLocales.add(Locale.getDefault());
              targetLocales.add(Locale.ENGLISH);
              if (Util.SDK_INT >= VERSION_CODES.N) {
                android.os.LocaleList locList = android.os.LocaleList.getDefault();
                for (int i = 0; i < locList.size(); i++) {
                  targetLocales.add(locList.get(i));
                }
              }
              String[] appLocales = res.getAssets().getLocales();
              if (appLocales != null) {
                for (String al : appLocales) {
                  if (!TextUtils.isEmpty(al)) {
                    try {
                      targetLocales.add(Locale.forLanguageTag(al.replace('_', '-')));
                    } catch (Exception ignored) {
                    }
                  }
                }
              }

              android.content.res.Configuration conf =
                  new android.content.res.Configuration(res.getConfiguration());
              android.util.DisplayMetrics metrics = res.getDisplayMetrics();
              for (Locale loc : targetLocales) {
                try {
                  conf.setLocale(loc);
                  android.content.res.Resources locRes =
                      new android.content.res.Resources(res.getAssets(), metrics, conf);
                  CharSequence l = locRes.getString(ai.labelRes);
                  if (l != null && l.length() > 0) {
                    addNormalizedLabelVariants(labels, l.toString());
                  }
                } catch (Exception ignored) {
                }
              }
            }
          } catch (Exception ignored) {
          }
        }
      } catch (Exception ignored) {
      }
    }
    try {
      android.view.accessibility.AccessibilityManager am =
          (android.view.accessibility.AccessibilityManager)
              context.getSystemService(Context.ACCESSIBILITY_SERVICE);
      if (am != null) {
        List<android.accessibilityservice.AccessibilityServiceInfo> list =
            am.getInstalledAccessibilityServiceList();
        if (list != null) {
          for (android.accessibilityservice.AccessibilityServiceInfo asi : list) {
            ServiceInfo si =
                asi.getResolveInfo() != null ? asi.getResolveInfo().serviceInfo : null;
            if (si != null && targetPkgs.contains(si.packageName)) {
              CharSequence sLabel = asi.getResolveInfo().loadLabel(pm);
              if (sLabel != null && sLabel.length() > 0) {
                addNormalizedLabelVariants(labels, sLabel.toString());
              }
              CharSequence serviceDirectLabel = si.loadLabel(pm);
              if (serviceDirectLabel != null && serviceDirectLabel.length() > 0) {
                addNormalizedLabelVariants(labels, serviceDirectLabel.toString());
              }
              if (si.labelRes != 0) {
                try {
                  android.content.res.Resources sRes = pm.getResourcesForApplication(si.packageName);
                  if (sRes != null) {
                    android.content.res.Configuration sConf =
                        new android.content.res.Configuration(sRes.getConfiguration());
                    android.util.DisplayMetrics sMetrics = sRes.getDisplayMetrics();
                    Set<Locale> a11yLocales = new LinkedHashSet<>();
                    a11yLocales.add(Locale.getDefault());
                    a11yLocales.add(Locale.ENGLISH);
                    if (Util.SDK_INT >= VERSION_CODES.N) {
                      android.os.LocaleList a11yList = android.os.LocaleList.getDefault();
                      for (int i = 0; i < a11yList.size(); i++) {
                        a11yLocales.add(a11yList.get(i));
                      }
                    }
                    String[] aLocales = sRes.getAssets().getLocales();
                    if (aLocales != null) {
                      for (String al : aLocales) {
                        if (!TextUtils.isEmpty(al)) {
                          try {
                            a11yLocales.add(Locale.forLanguageTag(al.replace('_', '-')));
                          } catch (Exception ignored) {
                          }
                        }
                      }
                    }
                    for (Locale loc : a11yLocales) {
                      try {
                        sConf.setLocale(loc);
                        android.content.res.Resources locRes =
                            new android.content.res.Resources(sRes.getAssets(), sMetrics, sConf);
                        CharSequence sl = locRes.getString(si.labelRes);
                        if (sl != null && sl.length() > 0) {
                          addNormalizedLabelVariants(labels, sl.toString());
                        }
                      } catch (Exception ignored) {
                      }
                    }
                  }
                } catch (Exception ignored) {
                }
              }
              if (!TextUtils.isEmpty(si.name)) {
                String simpleName =
                    si.name.contains(".")
                        ? si.name.substring(si.name.lastIndexOf('.') + 1)
                        : si.name;
                labels.add(simpleName.toLowerCase(Locale.ROOT));
              }
            }
          }
        }
      }
    } catch (Exception ignored) {
    }
    return labels;
  }

  // --- Pending Changes Queue (with automatic Apply Window expiration) ---

  public static List<PendingChange> getPendingChanges(Context context) {
    SharedPreferences prefs = getPrefs(context);
    String raw = prefs.getString(KEY_PENDING_CHANGES_JSON, "{}");
    List<PendingChange> result = new ArrayList<>();
    List<String> expiredIds = new ArrayList<>();
    long now = System.currentTimeMillis();

    try {
      JSONObject root = new JSONObject(raw);
      Iterator<String> keys = root.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        JSONObject item = root.optJSONObject(key);
        if (item != null) {
          PendingChange change = PendingChange.fromJson(item);
          if (change.isExpired(now)) {
            expiredIds.add(key);
          } else {
            result.add(change);
          }
        }
      }
      if (!expiredIds.isEmpty()) {
        for (String expiredId : expiredIds) {
          root.remove(expiredId);
        }
        prefs.edit().putString(KEY_PENDING_CHANGES_JSON, root.toString()).apply();
      }
    } catch (JSONException e) {
      Log.e(TAG, "Failed to parse pending changes JSON", e);
    }
    Collections.sort(result);
    return result;
  }

  public static boolean hasPendingChange(Context context, String actionType) {
    if (context == null || TextUtils.isEmpty(actionType)) {
      return false;
    }
    List<PendingChange> changes = getPendingChanges(context);
    for (PendingChange change : changes) {
      if (actionType.equals(change.actionType)) {
        return true;
      }
    }
    return false;
  }

  public static PendingChange queuePendingChange(
      Context context,
      String actionType,
      String targetKey,
      String targetValue,
      String displayTitle) {
    String id = TextUtils.isEmpty(targetKey) ? actionType : (actionType + ":" + targetKey);
    return queuePendingChange(context, id, actionType, targetKey, targetValue, displayTitle);
  }

  public static PendingChange queuePendingChange(
      Context context,
      String id,
      String actionType,
      String targetKey,
      String targetValue,
      String displayTitle) {
    long delayMillis = getEffectiveDelayMillisForAction(context, actionType, targetKey);
    return queuePendingChangeWithCustomDelay(
        context, id, actionType, targetKey, targetValue, displayTitle, delayMillis);
  }

  public static PendingChange queuePendingChangeWithCustomDelay(
      Context context,
      String id,
      String actionType,
      String targetKey,
      String targetValue,
      String displayTitle,
      long customDelayMillis) {
    long now = System.currentTimeMillis();
    long readyAt = now + customDelayMillis;
    PendingChange change =
        new PendingChange(id, actionType, targetKey, targetValue, displayTitle, now, readyAt);

    SharedPreferences prefs = getPrefs(context);
    String raw = prefs.getString(KEY_PENDING_CHANGES_JSON, "{}");
    try {
      JSONObject root = new JSONObject(raw);
      root.put(id, change.toJson());
      prefs.edit().putString(KEY_PENDING_CHANGES_JSON, root.toString()).apply();
    } catch (JSONException e) {
      Log.e(TAG, "Failed to save pending change", e);
    }
    return change;
  }

  public static void removePendingChange(Context context, String id) {
    SharedPreferences prefs = getPrefs(context);
    String raw = prefs.getString(KEY_PENDING_CHANGES_JSON, "{}");
    try {
      JSONObject root = new JSONObject(raw);
      if (root.has(id)) {
        root.remove(id);
        prefs.edit().putString(KEY_PENDING_CHANGES_JSON, root.toString()).apply();
      }
    } catch (JSONException e) {
      Log.e(TAG, "Failed to remove pending change", e);
    }
  }

  public static boolean applyPendingChange(
      Context context, PendingChange change, boolean bypassTimerWithPasscode) {
    long now = System.currentTimeMillis();
    if (!bypassTimerWithPasscode && !change.isReady(now)) {
      return false;
    }

    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    boolean success = false;

    switch (change.actionType) {
      case ACTION_TYPE_SET_DELAY:
        try {
          int minutes = Integer.parseInt(change.targetValue);
          setDelayMinutesDirect(context, minutes);
          success = true;
        } catch (NumberFormatException e) {
          Log.w(TAG, "Invalid delay minutes targetValue: " + change.targetValue, e);
        }
        break;

      case ACTION_TYPE_SET_INSTANT_TIGHTENING:
        boolean allowed = Boolean.parseBoolean(change.targetValue);
        setInstantTighteningAllowedDirect(context, allowed);
        success = true;
        break;

      case ACTION_TYPE_SET_INSTALL_MODE:
        try {
          int mode = Integer.parseInt(change.targetValue);
          setInstallModeDirect(context, mode);
          success = true;
        } catch (NumberFormatException e) {
          Log.w(TAG, "Invalid install mode targetValue: " + change.targetValue, e);
        }
        break;

      case ACTION_TYPE_UNSUSPEND_APP:
        if (Util.SDK_INT >= VERSION_CODES.N) {
          String[] failed =
              dpm.setPackagesSuspended(admin, new String[] {change.targetKey}, false);
          if (failed != null && failed.length == 0) {
            markPackageApproved(context, change.targetKey);
            int leaseMinutes = getUnlockLeaseMinutes(context);
            if (!TextUtils.isEmpty(change.targetValue)) {
              try {
                leaseMinutes = Integer.parseInt(change.targetValue);
              } catch (NumberFormatException e) {
                Log.w(TAG, "Invalid unlock lease targetValue: " + change.targetValue, e);
              }
            }
            recordAppLease(context, change.targetKey, leaseMinutes);
            success = true;
          }
        }
        break;

      case ACTION_TYPE_UNHIDE_APP:
        if (dpm.setApplicationHidden(admin, change.targetKey, false)) {
          markPackageApproved(context, change.targetKey);
          success = true;
        }
        break;

      case ACTION_TYPE_SET_USER_RESTRICTION:
        boolean enableRestriction = Boolean.parseBoolean(change.targetValue);
        applyUserRestrictionWithAutoTime(context, change.targetKey, enableRestriction);
        success = true;
        break;

      case ACTION_TYPE_SET_LEASE_MINUTES:
        try {
          int leaseMin = Integer.parseInt(change.targetValue);
          setUnlockLeaseMinutesDirect(context, leaseMin);
          success = true;
        } catch (NumberFormatException e) {
          Log.w(TAG, "Invalid lease minutes targetValue: " + change.targetValue, e);
        }
        break;

      case ACTION_TYPE_SET_SCHEDULE_ENABLED:
        setScheduleEnabledDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_SCHEDULE_HOURS:
        try {
          String[] parts = change.targetValue.split(",");
          int startM = Integer.parseInt(parts[0]);
          int endM = Integer.parseInt(parts[1]);
          setScheduleWindowMinutesDirect(context, startM, endM);
          success = true;
        } catch (Exception e) {
          Log.w(TAG, "Invalid schedule window hours targetValue: " + change.targetValue, e);
        }
        break;

      case ACTION_TYPE_SET_SCHEDULE_PACKAGES:
        Set<String> newSet = new HashSet<>();
        if (!TextUtils.isEmpty(change.targetValue)) {
          newSet.addAll(Arrays.asList(change.targetValue.split(",")));
        }
        setScheduledPackagesDirect(context, newSet);
        success = true;
        break;

      case ACTION_TYPE_SET_BROWSER_POLICY:
        setBrowserPolicyBooleanDirect(
            context, change.targetKey, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_DEFAULT_BROWSER_PKG:
        setLockedDefaultBrowserPackageDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE:
        setExclusiveBrowserModeDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_LOCK_LAUNCHER:
        setLockDefaultLauncherDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_YOUTUBE_RESTRICT:
        try {
          int ytMode = Integer.parseInt(change.targetValue);
          setYouTubeRestrictedModeDirect(context, ytMode);
          success = true;
        } catch (Exception e) {
          Log.e(TAG, "Failed applying pending youtube restrict: " + change.targetValue, e);
        }
        break;

      case ACTION_TYPE_SET_VPN_GUARD:
        try {
          String[] parts = change.targetValue.split(":", 2);
          String vpnMode = parts[0];
          String vpnPkg = parts.length > 1 ? parts[1] : null;
          setVpnGuardDirect(context, vpnMode, vpnPkg);
          success = true;
        } catch (Exception e) {
          Log.e(TAG, "Failed applying pending vpn guard: " + change.targetValue, e);
        }
        break;

      case ACTION_TYPE_SET_BROWSER_DOH:
        try {
          JSONObject obj = new JSONObject(change.targetValue);
          setBrowserDohDirect(
              context, obj.optString("mode", "secure"), obj.optString("template", ""));
          success = true;
        } catch (JSONException e) {
          setBrowserDohDirect(context, "secure", change.targetValue);
          success = true;
        }
        break;

      case ACTION_TYPE_SET_BROWSER_EXTENSIONS:
        setCustomBrowserExtensionsDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_URL_BLOCKLIST:
        setBrowserUrlBlocklistDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_PRIVATE_DNS:
        if (Util.SDK_INT >= VERSION_CODES.Q) {
          success = setLockedPrivateDnsHostDirect(context, change.targetValue);
        }
        break;

      case ACTION_TYPE_CLEAR_PASSCODE:
        setPartnerPasscode(context, "");
        success = true;
        break;

      case ACTION_TYPE_EMERGENCY_RESET:
        executeEmergencyBreakGlassReset(context);
        success = true;
        break;

      case ACTION_TYPE_REMOVE_DEVICE_OWNER:
        executeEmergencyBreakGlassReset(context);
        if (Util.isDeviceOwner(context)) {
          dpm.clearDeviceOwnerApp(context.getPackageName());
          success = true;
        } else if (Util.isProfileOwner(context)) {
          try {
            dpm.clearProfileOwner(admin);
            success = true;
          } catch (Exception e) {
            Log.w(TAG, "clearProfileOwner failed, wiping profile", e);
            dpm.wipeData(0);
            success = true;
          }
        } else if (dpm.isAdminActive(admin)) {
          dpm.removeActiveAdmin(admin);
          success = true;
        }
        break;

      case ACTION_TYPE_RESTORE_BACKUP:
        success = applyImportedConfigJsonDirect(context, change.targetValue);
        break;

      case ACTION_TYPE_SET_SHORTS_REELS:
        setShortsAndReelsBlockedDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_BLOCKED_KEYWORDS:
        setBlockedKeywordsDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS:
        setBlockedSettingsSectionsDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_TELEGRAM_SHIELD:
        setTelegramAdultShieldEnabledDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_TELEGRAM_GLOBAL_SEARCH:
        setTelegramGlobalSearchBlockedDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_TELEGRAM_WHITELIST:
        setTelegramWhitelistDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_BUILTIN_ADULT_PACK:
        setBuiltinAdultPackEnabledDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_PACK_SUB_CATEGORIES:
        try {
          String[] parts = change.targetValue.split(",");
          if (parts.length == 5) {
            setPackSubCategoriesDirect(
                context,
                Boolean.parseBoolean(parts[0]),
                Boolean.parseBoolean(parts[1]),
                Boolean.parseBoolean(parts[2]),
                Boolean.parseBoolean(parts[3]),
                Boolean.parseBoolean(parts[4]));
            success = true;
          }
        } catch (Exception e) {
          Log.w(TAG, "Invalid browser hardening targetValue: " + change.targetValue, e);
        }
        break;

      case ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS:
        setBuiltinPackExceptionsDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS:
        setLockAccessibilityInSettingsDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS:
        setLockSpecialAccessSettingsDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES:
        Set<String> exemptSet = new HashSet<>();
        if (!TextUtils.isEmpty(change.targetValue)) {
          exemptSet.addAll(Arrays.asList(change.targetValue.split(",")));
        }
        setKeywordExemptPackagesDirect(context, exemptSet);
        success = true;
        break;

      case ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS:
        Set<String> blockedWebViewSet = new HashSet<>();
        if (!TextUtils.isEmpty(change.targetValue)) {
          blockedWebViewSet.addAll(Arrays.asList(change.targetValue.split(",")));
        }
        setBlockedInAppWebViewPackagesDirect(context, blockedWebViewSet);
        success = true;
        break;

      case ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS:
        setBlockUnmanagedBrowsersDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS:
        Set<String> allowedBrowsers = new HashSet<>();
        if (!TextUtils.isEmpty(change.targetValue)) {
          allowedBrowsers.addAll(Arrays.asList(change.targetValue.split(",")));
        }
        setAllowedUnmanagedBrowsersDirect(context, allowedBrowsers);
        success = true;
        break;

      case ACTION_TYPE_SET_NAMED_SCHEDULES:
        setNamedSchedulesDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_DAILY_QUOTAS:
        setDailyQuotasDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_PROTECTED_COMPANIONS:
        Set<String> compSet = new HashSet<>();
        if (!TextUtils.isEmpty(change.targetValue)) {
          compSet.addAll(Arrays.asList(change.targetValue.split(",")));
        }
        setProtectedCompanionAppsDirect(context, compSet);
        success = true;
        break;

      case ACTION_TYPE_SET_BASELINE_FLOOR:
        try {
          int floorMin = Integer.parseInt(change.targetValue);
          setBaselineFloorMinutesDirect(context, floorMin);
          success = true;
        } catch (NumberFormatException e) {
          Log.w(TAG, "Invalid baseline floor targetValue: " + change.targetValue, e);
        }
        break;

      case ACTION_TYPE_SET_BASELINE_POLICIES:
        try {
          JSONArray array = new JSONArray(change.targetValue);
          Set<String> set = new HashSet<>();
          for (int i = 0; i < array.length(); i++) {
            set.add(array.getString(i));
          }
          setBaselinePoliciesDirect(context, set);
          success = true;
        } catch (JSONException e) {
          Log.w(TAG, "Invalid baseline policies targetValue: " + change.targetValue, e);
        }
        break;

      case ACTION_TYPE_SET_SEARCH_ENGINE_MODE:
        try {
          int seMode = Integer.parseInt(change.targetValue);
          SearchEngineCatalog.setSearchEngineModeDirect(context, seMode);
          success = true;
        } catch (NumberFormatException e) {
          Log.w(TAG, "Invalid search engine mode targetValue: " + change.targetValue, e);
        }
        break;

      case ACTION_TYPE_SET_ALLOWED_SEARCH_ENGINES:
        Set<String> allowedEngines = new HashSet<>();
        if (!TextUtils.isEmpty(change.targetValue)) {
          for (String s : change.targetValue.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) {
              allowedEngines.add(t);
            }
          }
        }
        SearchEngineCatalog.setAllowedMajorEngineIdsDirect(context, allowedEngines);
        success = true;
        break;
    }

    if (success) {
      removePendingChange(context, change.id);
      triggerAutoBackupSync(context);
    }
    return success;
  }

  // --- Google Drive Auto-Sync & Configuration Backup / Restore ---

  private static final java.util.concurrent.ExecutorService sBackupSyncExecutor =
      java.util.concurrent.Executors.newSingleThreadExecutor();
  private static volatile String sLastSyncedJson = null;

  public static String getDefaultDeviceBackupFilename() {
    String rawName = (Build.MANUFACTURER + "_" + Build.MODEL).trim();
    String clean = rawName.replaceAll("[^a-zA-Z0-9_-]", "_").replaceAll("_+", "_");
    if (TextUtils.isEmpty(clean)) {
      clean = "Device";
    }
    return "self_control_" + clean + ".json";
  }

  public static String getLinkedGoogleDriveBackupUri(Context context) {
    return getPrefs(context).getString(KEY_GDRIVE_BACKUP_URI, "");
  }

  public static String getLinkedBackupDisplayName(Context context) {
    String uriStr = getLinkedGoogleDriveBackupUri(context);
    if (TextUtils.isEmpty(uriStr)) {
      return "";
    }
    try {
      Uri uri = Uri.parse(uriStr);
      try (android.database.Cursor cursor =
          context
              .getContentResolver()
              .query(
                  uri,
                  new String[] {android.provider.OpenableColumns.DISPLAY_NAME},
                  null,
                  null,
                  null)) {
        if (cursor != null && cursor.moveToFirst()) {
          String displayName = cursor.getString(0);
          if (!TextUtils.isEmpty(displayName)) {
            return displayName;
          }
        }
      } catch (Exception ignored) {
      }
      String lastSeg = uri.getLastPathSegment();
      if (!TextUtils.isEmpty(lastSeg)) {
        return lastSeg;
      }
    } catch (Exception ignored) {
    }
    return "self_control_backup.json";
  }

  public static void setLinkedGoogleDriveBackupUri(Context context, Uri uri) {
    setLinkedGoogleDriveBackupUri(context, uri, true);
  }

  public static void setLinkedGoogleDriveBackupUri(
      Context context, Uri uri, boolean writeImmediately) {
    String uriStr = uri != null ? uri.toString() : "";
    getPrefs(context).edit().putString(KEY_GDRIVE_BACKUP_URI, uriStr).apply();
    sLastSyncedJson = null;
    if (uri != null && writeImmediately) {
      final Context appContext = context.getApplicationContext();
      sBackupSyncExecutor.execute(() -> writeBackupToUri(appContext, uri));
    }
  }

  public static void saveCloudRestoredSnapshotPending(Context context, String json) {
    getPrefs(context).edit().putString(KEY_CLOUD_RESTORED_PENDING_JSON, json).apply();
  }

  /**
   * Automatically notifies Android's Google Account Backup service AND writes the latest config
   * JSON to the linked Google Drive backup document (if linked) asynchronously on a background
   * thread with change deduplication.
   */
  public static void triggerAutoBackupSync(Context context) {
    if (context == null) {
      return;
    }
    final Context appContext = context.getApplicationContext();
    sBackupSyncExecutor.execute(
        () -> {
          try {
            BackupManager.dataChanged(appContext.getPackageName());
          } catch (Exception e) {
            Log.d(TAG, "BackupManager notification not supported or failed: " + e.getMessage());
          }
          String uriStr = getLinkedGoogleDriveBackupUri(appContext);
          if (!TextUtils.isEmpty(uriStr)) {
            String json = exportConfigToJson(appContext);
            if (!json.equals(sLastSyncedJson)) {
              if (writeJsonStringToUri(appContext, Uri.parse(uriStr), json)) {
                sLastSyncedJson = json;
              }
            }
          }
        });
  }

  public static boolean writeBackupToUri(Context context, Uri uri) {
    String json = exportConfigToJson(context);
    boolean ok = writeJsonStringToUri(context, uri, json);
    if (ok) {
      sLastSyncedJson = json;
    }
    return ok;
  }

  private static boolean writeJsonStringToUri(Context context, Uri uri, String json) {
    try (OutputStream os = context.getContentResolver().openOutputStream(uri, "wt")) {
      if (os == null) {
        return false;
      }
      os.write(json.getBytes(StandardCharsets.UTF_8));
      os.flush();
      return true;
    } catch (IOException | SecurityException e) {
      Log.w(TAG, "Failed to write backup to URI: " + uri, e);
      return false;
    }
  }

  public static String readBackupFromUri(Context context, Uri uri) {
    try (InputStream is = context.getContentResolver().openInputStream(uri);
        BufferedReader reader =
            is != null
                ? new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))
                : null) {
      if (reader == null) {
        return null;
      }
      StringBuilder sb = new StringBuilder();
      String line;
      while ((line = reader.readLine()) != null) {
        sb.append(line).append('\n');
      }
      return sb.toString().trim();
    } catch (IOException | SecurityException e) {
      Log.w(TAG, "Failed to read backup from URI: " + uri, e);
      return null;
    }
  }

  public static String exportConfigToJson(Context context) {
    SharedPreferences prefs = getPrefs(context);
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    UserManager um = context.getSystemService(UserManager.class);
    PackageManager pm = context.getPackageManager();
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    JSONObject root = new JSONObject();
    try {
      root.put("version", 2);
      root.put("device_name", (Build.MANUFACTURER + " " + Build.MODEL).trim());
      root.put(KEY_DELAY_MINUTES, getDelayMinutes(context));
      root.put(KEY_ALLOW_INSTANT_TIGHTENING, isInstantTighteningAllowed(context));
      root.put(KEY_BASELINE_FLOOR_MINUTES, getBaselineFloorMinutes(context));
      root.put(KEY_BASELINE_POLICIES, new JSONArray(getBaselinePolicies(context)));
      root.put(KEY_INSTALL_MODE, getInstallMode(context));
      root.put(KEY_UNLOCK_LEASE_MINUTES, getUnlockLeaseMinutes(context));
      root.put(KEY_SCHEDULE_ENABLED, isScheduleEnabled(context));
      root.put(KEY_SCHEDULE_START_MINUTE_OF_DAY, getScheduleStartMinute(context));
      root.put(KEY_SCHEDULE_END_MINUTE_OF_DAY, getScheduleEndMinute(context));
      root.put(KEY_SCHEDULE_PACKAGES, new JSONArray(getScheduledPackages(context)));
      root.put(KEY_NAMED_SCHEDULES_JSON, prefs.getString(KEY_NAMED_SCHEDULES_JSON, "[]"));
      root.put(KEY_DAILY_QUOTAS_JSON, prefs.getString(KEY_DAILY_QUOTAS_JSON, "{}"));

      root.put(KEY_BROWSER_DISABLE_INCOGNITO, isBrowserIncognitoDisabled(context));
      root.put(KEY_BROWSER_SAFE_SEARCH, isBrowserSafeSearchForced(context));
      root.put(
          SearchEngineCatalog.KEY_SEARCH_ENGINE_MODE,
          SearchEngineCatalog.getSearchEngineMode(context));
      root.put(
          SearchEngineCatalog.KEY_ALLOWED_MAJOR_ENGINES,
          new JSONArray(SearchEngineCatalog.getAllowedMajorEngineIds(context)));
      root.put(KEY_YOUTUBE_RESTRICTED_MODE, getYouTubeRestrictedMode(context));
      root.put(KEY_VPN_GUARD_MODE, getVpnGuardMode(context));
      if (getAlwaysOnVpnPackage(context) != null) {
        root.put(KEY_ALWAYS_ON_VPN_PACKAGE, getAlwaysOnVpnPackage(context));
      }
      root.put(KEY_BROWSER_LOCK_HISTORY, isBrowserHistoryLocked(context));
      root.put(KEY_BROWSER_URL_BLOCKLIST, getBrowserUrlBlocklistRaw(context));
      root.put(KEY_SMART_WEBVIEW_ENFORCEMENT, isSmartWebViewEnforcementEnabled(context));
      root.put(KEY_BLOCK_IN_APP_BROWSERS, isBlockInAppBrowsersEnabled(context));
      root.put(
          KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES,
          new JSONArray(getBlockedInAppWebViewPackages(context)));
      root.put(KEY_LOCK_DEFAULT_BROWSER, isLockDefaultBrowserEnabled(context));
      root.put(KEY_LOCKED_DEFAULT_BROWSER_PKG, getLockedDefaultBrowserPackage(context));
      root.put(KEY_EXCLUSIVE_BROWSER_MODE, isExclusiveBrowserModeEnabled(context));
      root.put(KEY_LOCK_DEFAULT_LAUNCHER, isLockDefaultLauncherEnabled(context));
      root.put(KEY_LOCK_DEFAULT_APPS_SETTINGS, isLockDefaultAppsSettingsEnabled(context));
      root.put(KEY_EDGE_PLUCKY_ENFORCED, isEdgePluckyEnforced(context));
      root.put(
          KEY_CUSTOM_BROWSER_EXTENSIONS,
          prefs.getString(KEY_CUSTOM_BROWSER_EXTENSIONS, ""));
      root.put(KEY_BROWSER_DOH_MODE, getBrowserDohMode(context));
      root.put(KEY_BROWSER_DOH_TEMPLATE, getBrowserDohTemplate(context));
      root.put(KEY_LOCKED_PRIVATE_DNS_HOST, getLockedPrivateDnsHost(context));
      root.put(KEY_BLOCK_UNMANAGED_BROWSERS, isBlockUnmanagedBrowsersEnabled(context));
      root.put(
          KEY_ALLOWED_UNMANAGED_BROWSERS,
          new JSONArray(getAllowedUnmanagedBrowsers(context)));
      root.put(KEY_KIOSK_ALLOWED_PACKAGES, new JSONArray(getKioskAllowedPackages(context)));
      root.put(KEY_PANIC_LOCK_PACKAGES, new JSONArray(getPanicLockPackages(context)));
      root.put(KEY_PROTECTED_COMPANION_APPS, new JSONArray(getProtectedCompanionApps(context)));
      root.put(KEY_BLOCK_SHORTS_REELS, isShortsAndReelsBlocked(context));
      root.put(KEY_BLOCKED_KEYWORDS, getBlockedKeywordsRaw(context));
      root.put(KEY_KEYWORD_EXEMPT_PACKAGES, new JSONArray(getKeywordExemptPackages(context)));
      root.put(KEY_BLOCKED_SETTINGS_SECTIONS, getBlockedSettingsSectionsRaw(context));
      root.put(KEY_TELEGRAM_ADULT_SHIELD, isTelegramAdultShieldEnabled(context));
      root.put(KEY_TELEGRAM_BLOCK_GLOBAL_SEARCH, isTelegramGlobalSearchBlocked(context));
      root.put(KEY_TELEGRAM_WHITELIST, getTelegramWhitelistRaw(context));
      root.put(KEY_BUILTIN_ADULT_PACK_ENABLED, isBuiltinAdultPackEnabled(context));
      root.put(KEY_PACK_SUB_ADULT_DOMAINS, isPackSubAdultDomainsEnabled(context));
      root.put(KEY_PACK_SUB_PERFORMERS, isPackSubPerformersEnabled(context));
      root.put(KEY_PACK_SUB_PROXIES, isPackSubProxiesEnabled(context));
      root.put(KEY_PACK_SUB_AI_NSFW, isPackSubAiNsfwEnabled(context));
      root.put(KEY_PACK_SUB_ANON_VIEWERS, isPackSubAnonViewersEnabled(context));
      root.put(KEY_BUILTIN_PACK_EXCEPTIONS, getBuiltinPackExceptionsRaw(context));
      root.put(
          KEY_LOCK_ACCESSIBILITY_IN_SETTINGS,
          isLockAccessibilityInSettingsEnabled(context));
      root.put(
          KEY_LOCK_SPECIAL_ACCESS_SETTINGS,
          isLockSpecialAccessSettingsEnabled(context));
      root.put(
          KEY_GUARDIAN_APP_OPTIONS_JSON,
          prefs.getString(KEY_GUARDIAN_APP_OPTIONS_JSON, "{}"));
      root.put(KEY_SCREEN_BLOCK_TOAST_MODE, getScreenBlockToastMode(context));
      root.put(KEY_CUSTOM_TOAST_MESSAGE, getCustomToastMessage(context));
      root.put(
          GitHubUpdateManager.KEY_GITHUB_REPO_SLUG,
          GitHubUpdateManager.getRepoSlug(context));
      root.put(
          GitHubUpdateManager.KEY_AUTO_CHECK_UPDATES,
          GitHubUpdateManager.isAutoCheckEnabled(context));

      // Export currently suspended and hidden packages
      JSONArray suspendedArr = new JSONArray();
      JSONArray hiddenArr = new JSONArray();
      if (Util.isDeviceOwner(context) || Util.isProfileOwner(context)) {
        List<ApplicationInfo> allApps =
            pm.getInstalledApplications(PackageManager.GET_UNINSTALLED_PACKAGES);
        for (ApplicationInfo info : allApps) {
          String pkg = info.packageName;
          if (context.getPackageName().equals(pkg)) {
            continue;
          }
          if (Util.SDK_INT >= VERSION_CODES.N) {
            try {
              if (dpm.isPackageSuspended(admin, pkg)) {
                suspendedArr.put(pkg);
              }
            } catch (Exception e) {
              Log.d(TAG, "Failed querying package suspension state for " + pkg + ": " + e.getMessage());
            }
          }
          try {
            if (dpm.isApplicationHidden(admin, pkg)) {
              hiddenArr.put(pkg);
            }
          } catch (Exception e) {
            Log.d(TAG, "Failed querying package hidden state for " + pkg + ": " + e.getMessage());
          }
        }
      }
      root.put("suspended_packages", suspendedArr);
      root.put("hidden_packages", hiddenArr);

      // Export safe integrity restrictions (excludes ADB & Factory Reset to prevent restore bricks)
      Bundle restrictions = um.getUserRestrictions();
      JSONObject safeRestrictions = new JSONObject();
      safeRestrictions.put(
          UserManager.DISALLOW_CONFIG_DATE_TIME,
          restrictions.getBoolean(UserManager.DISALLOW_CONFIG_DATE_TIME, false));
      safeRestrictions.put(
          UserManager.DISALLOW_SAFE_BOOT,
          restrictions.getBoolean(UserManager.DISALLOW_SAFE_BOOT, false));
      safeRestrictions.put(
          UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
          restrictions.getBoolean(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, false));
      safeRestrictions.put(
          UserManager.DISALLOW_CONFIG_VPN,
          restrictions.getBoolean(UserManager.DISALLOW_CONFIG_VPN, false));
      safeRestrictions.put(
          UserManager.DISALLOW_APPS_CONTROL,
          restrictions.getBoolean(UserManager.DISALLOW_APPS_CONTROL, false));
      if (Util.SDK_INT >= VERSION_CODES.M) {
        safeRestrictions.put(
            UserManager.DISALLOW_NETWORK_RESET,
            restrictions.getBoolean(UserManager.DISALLOW_NETWORK_RESET, false));
      }
      safeRestrictions.put(
          UserManager.DISALLOW_CONFIG_TETHERING,
          restrictions.getBoolean(UserManager.DISALLOW_CONFIG_TETHERING, false));
      root.put("safe_restrictions", safeRestrictions);

      return root.toString(2);
    } catch (JSONException e) {
      Log.e(TAG, "Failed to export config to JSON", e);
      return "{}";
    }
  }

  /**
   * Restores a full configuration JSON directly. Called immediately when {@code delay == 0} (fresh
   * setup) or when the user taps Apply Now after waiting out the cooldown delay for a pending
   * restore. Never auto-enables ADB lock or Factory Reset lock.
   */
  public static boolean applyImportedConfigJsonDirect(Context context, String rawJson) {
    if (TextUtils.isEmpty(rawJson)) {
      return false;
    }
    try {
      JSONObject root = new JSONObject(rawJson);
      SharedPreferences.Editor editor = getPrefs(context).edit();

      if (root.has(KEY_DELAY_MINUTES)) {
        editor.putInt(KEY_DELAY_MINUTES, Math.max(0, root.optInt(KEY_DELAY_MINUTES, 15)));
      }
      if (root.has(KEY_ALLOW_INSTANT_TIGHTENING)) {
        editor.putBoolean(
            KEY_ALLOW_INSTANT_TIGHTENING, root.optBoolean(KEY_ALLOW_INSTANT_TIGHTENING, true));
      }
      if (root.has(KEY_BASELINE_FLOOR_MINUTES)) {
        editor.putInt(
            KEY_BASELINE_FLOOR_MINUTES,
            Math.max(0, root.optInt(KEY_BASELINE_FLOOR_MINUTES, DEFAULT_BASELINE_FLOOR_MINUTES)));
      }
      if (root.has(KEY_BASELINE_POLICIES)) {
        editor.putStringSet(
            KEY_BASELINE_POLICIES, jsonArrayToSet(root.optJSONArray(KEY_BASELINE_POLICIES)));
      }
      if (root.has(KEY_UNLOCK_LEASE_MINUTES)) {
        editor.putInt(
            KEY_UNLOCK_LEASE_MINUTES, Math.max(0, root.optInt(KEY_UNLOCK_LEASE_MINUTES, 0)));
      }
      if (root.has(KEY_SCHEDULE_ENABLED)) {
        editor.putBoolean(KEY_SCHEDULE_ENABLED, root.optBoolean(KEY_SCHEDULE_ENABLED, false));
      }
      if (root.has(KEY_SCHEDULE_START_MINUTE_OF_DAY)) {
        editor.putInt(
            KEY_SCHEDULE_START_MINUTE_OF_DAY,
            root.optInt(KEY_SCHEDULE_START_MINUTE_OF_DAY, 22 * 60));
      }
      if (root.has(KEY_SCHEDULE_END_MINUTE_OF_DAY)) {
        editor.putInt(
            KEY_SCHEDULE_END_MINUTE_OF_DAY, root.optInt(KEY_SCHEDULE_END_MINUTE_OF_DAY, 7 * 60));
      }
      if (root.has(KEY_SCHEDULE_PACKAGES)) {
        editor.putStringSet(
            KEY_SCHEDULE_PACKAGES, jsonArrayToSet(root.optJSONArray(KEY_SCHEDULE_PACKAGES)));
      }
      if (root.has(KEY_NAMED_SCHEDULES_JSON)) {
        editor.putString(KEY_NAMED_SCHEDULES_JSON, root.optString(KEY_NAMED_SCHEDULES_JSON, "[]"));
      }
      if (root.has(KEY_DAILY_QUOTAS_JSON)) {
        editor.putString(KEY_DAILY_QUOTAS_JSON, root.optString(KEY_DAILY_QUOTAS_JSON, "{}"));
      }

      editor.putBoolean(
          KEY_BROWSER_DISABLE_INCOGNITO, root.optBoolean(KEY_BROWSER_DISABLE_INCOGNITO, false));
      editor.putBoolean(KEY_BROWSER_SAFE_SEARCH, root.optBoolean(KEY_BROWSER_SAFE_SEARCH, false));
      if (root.has(SearchEngineCatalog.KEY_SEARCH_ENGINE_MODE)) {
        editor.putInt(
            SearchEngineCatalog.KEY_SEARCH_ENGINE_MODE,
            root.optInt(
                SearchEngineCatalog.KEY_SEARCH_ENGINE_MODE,
                SearchEngineCatalog.MODE_UNRESTRICTED));
      }
      if (root.has(SearchEngineCatalog.KEY_ALLOWED_MAJOR_ENGINES)) {
        editor.putStringSet(
            SearchEngineCatalog.KEY_ALLOWED_MAJOR_ENGINES,
            jsonArrayToSet(root.optJSONArray(SearchEngineCatalog.KEY_ALLOWED_MAJOR_ENGINES)));
      }
      editor.putInt(
          KEY_YOUTUBE_RESTRICTED_MODE,
          root.optInt(KEY_YOUTUBE_RESTRICTED_MODE, YOUTUBE_RESTRICT_OFF));
      editor.putString(
          KEY_VPN_GUARD_MODE,
          root.optString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_OFF));
      if (root.has(KEY_ALWAYS_ON_VPN_PACKAGE)) {
        editor.putString(KEY_ALWAYS_ON_VPN_PACKAGE, root.optString(KEY_ALWAYS_ON_VPN_PACKAGE));
      } else {
        editor.remove(KEY_ALWAYS_ON_VPN_PACKAGE);
      }
      editor.putBoolean(
          KEY_BROWSER_LOCK_HISTORY, root.optBoolean(KEY_BROWSER_LOCK_HISTORY, false));
      editor.putString(KEY_BROWSER_URL_BLOCKLIST, root.optString(KEY_BROWSER_URL_BLOCKLIST, ""));
      editor.putBoolean(
          KEY_SMART_WEBVIEW_ENFORCEMENT, root.optBoolean(KEY_SMART_WEBVIEW_ENFORCEMENT, false));
      editor.putBoolean(
          KEY_BLOCK_IN_APP_BROWSERS, root.optBoolean(KEY_BLOCK_IN_APP_BROWSERS, false));
      if (root.has(KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES)) {
        editor.putStringSet(
            KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES,
            jsonArrayToSet(root.optJSONArray(KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES)));
      }
      boolean lockBrowser = root.optBoolean(KEY_LOCK_DEFAULT_BROWSER, false);
      editor.putBoolean(KEY_LOCK_DEFAULT_BROWSER, lockBrowser);
      if (root.has(KEY_LOCKED_DEFAULT_BROWSER_PKG)) {
        String importedBrowserPkg = root.optString(KEY_LOCKED_DEFAULT_BROWSER_PKG, "");
        boolean isInstalled = false;
        if (!TextUtils.isEmpty(importedBrowserPkg)) {
          try {
            context.getPackageManager().getPackageInfo(importedBrowserPkg, 0);
            isInstalled = true;
          } catch (PackageManager.NameNotFoundException ignored) {
          }
        }
        if (isInstalled) {
          editor.putString(KEY_LOCKED_DEFAULT_BROWSER_PKG, importedBrowserPkg);
        } else {
          editor.remove(KEY_LOCKED_DEFAULT_BROWSER_PKG);
        }
      }
      editor.putBoolean(
          KEY_EXCLUSIVE_BROWSER_MODE, root.optBoolean(KEY_EXCLUSIVE_BROWSER_MODE, false));
      editor.putBoolean(
          KEY_LOCK_DEFAULT_LAUNCHER, root.optBoolean(KEY_LOCK_DEFAULT_LAUNCHER, false));
      editor.putBoolean(
          KEY_LOCK_DEFAULT_APPS_SETTINGS, root.optBoolean(KEY_LOCK_DEFAULT_APPS_SETTINGS, true));
      editor.putBoolean(
          KEY_EDGE_PLUCKY_ENFORCED, root.optBoolean(KEY_EDGE_PLUCKY_ENFORCED, false));
      if (root.has(KEY_CUSTOM_BROWSER_EXTENSIONS)) {
        editor.putString(
            KEY_CUSTOM_BROWSER_EXTENSIONS, root.optString(KEY_CUSTOM_BROWSER_EXTENSIONS, ""));
      }
      if (root.has(KEY_BROWSER_DOH_MODE)) {
        editor.putString(KEY_BROWSER_DOH_MODE, root.optString(KEY_BROWSER_DOH_MODE, "off"));
      }
      if (root.has(KEY_BROWSER_DOH_TEMPLATE)) {
        editor.putString(KEY_BROWSER_DOH_TEMPLATE, root.optString(KEY_BROWSER_DOH_TEMPLATE, ""));
      }
      if (root.has(KEY_BLOCK_UNMANAGED_BROWSERS)) {
        editor.putBoolean(
            KEY_BLOCK_UNMANAGED_BROWSERS, root.optBoolean(KEY_BLOCK_UNMANAGED_BROWSERS, false));
      }
      if (root.has(KEY_ALLOWED_UNMANAGED_BROWSERS)) {
        editor.putStringSet(
            KEY_ALLOWED_UNMANAGED_BROWSERS,
            jsonArrayToSet(root.optJSONArray(KEY_ALLOWED_UNMANAGED_BROWSERS)));
      }
      editor.putBoolean(KEY_BLOCK_SHORTS_REELS, root.optBoolean(KEY_BLOCK_SHORTS_REELS, false));
      editor.putString(KEY_BLOCKED_KEYWORDS, root.optString(KEY_BLOCKED_KEYWORDS, ""));
      if (root.has(KEY_KEYWORD_EXEMPT_PACKAGES)) {
        editor.putStringSet(
            KEY_KEYWORD_EXEMPT_PACKAGES,
            jsonArrayToSet(root.optJSONArray(KEY_KEYWORD_EXEMPT_PACKAGES)));
      }
      editor.putString(
          KEY_BLOCKED_SETTINGS_SECTIONS, root.optString(KEY_BLOCKED_SETTINGS_SECTIONS, ""));
      editor.putBoolean(
          KEY_TELEGRAM_ADULT_SHIELD, root.optBoolean(KEY_TELEGRAM_ADULT_SHIELD, false));
      editor.putBoolean(
          KEY_TELEGRAM_BLOCK_GLOBAL_SEARCH,
          root.optBoolean(KEY_TELEGRAM_BLOCK_GLOBAL_SEARCH, false));
      editor.putString(KEY_TELEGRAM_WHITELIST, root.optString(KEY_TELEGRAM_WHITELIST, ""));
      editor.putBoolean(
          KEY_BUILTIN_ADULT_PACK_ENABLED,
          root.optBoolean(KEY_BUILTIN_ADULT_PACK_ENABLED, false));
      if (root.has(KEY_PACK_SUB_ADULT_DOMAINS)) {
        editor.putBoolean(
            KEY_PACK_SUB_ADULT_DOMAINS, root.optBoolean(KEY_PACK_SUB_ADULT_DOMAINS, true));
      }
      if (root.has(KEY_PACK_SUB_PERFORMERS)) {
        editor.putBoolean(
            KEY_PACK_SUB_PERFORMERS, root.optBoolean(KEY_PACK_SUB_PERFORMERS, true));
      }
      if (root.has(KEY_PACK_SUB_PROXIES)) {
        editor.putBoolean(
            KEY_PACK_SUB_PROXIES, root.optBoolean(KEY_PACK_SUB_PROXIES, true));
      }
      if (root.has(KEY_PACK_SUB_AI_NSFW)) {
        editor.putBoolean(
            KEY_PACK_SUB_AI_NSFW, root.optBoolean(KEY_PACK_SUB_AI_NSFW, true));
      }
      if (root.has(KEY_PACK_SUB_ANON_VIEWERS)) {
        editor.putBoolean(
            KEY_PACK_SUB_ANON_VIEWERS, root.optBoolean(KEY_PACK_SUB_ANON_VIEWERS, true));
      }
      if (root.has(KEY_BUILTIN_PACK_EXCEPTIONS)) {
        editor.putString(
            KEY_BUILTIN_PACK_EXCEPTIONS, root.optString(KEY_BUILTIN_PACK_EXCEPTIONS, ""));
      }
      if (root.has(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS)) {
        editor.putBoolean(
            KEY_LOCK_ACCESSIBILITY_IN_SETTINGS,
            root.optBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, true));
      }
      if (root.has(KEY_LOCK_SPECIAL_ACCESS_SETTINGS)) {
        editor.putBoolean(
            KEY_LOCK_SPECIAL_ACCESS_SETTINGS,
            root.optBoolean(KEY_LOCK_SPECIAL_ACCESS_SETTINGS, false));
      }
      if (root.has(KEY_GUARDIAN_APP_OPTIONS_JSON)) {
        editor.putString(
            KEY_GUARDIAN_APP_OPTIONS_JSON,
            root.optString(KEY_GUARDIAN_APP_OPTIONS_JSON, "{}"));
      }
      if (root.has(KEY_SCREEN_BLOCK_TOAST_MODE)) {
        editor.putInt(
            KEY_SCREEN_BLOCK_TOAST_MODE,
            root.optInt(KEY_SCREEN_BLOCK_TOAST_MODE, TOAST_MODE_CHECK_LOGS));
      }
      if (root.has(KEY_CUSTOM_TOAST_MESSAGE)) {
        editor.putString(
            KEY_CUSTOM_TOAST_MESSAGE,
            root.optString(KEY_CUSTOM_TOAST_MESSAGE, "Restricted by Device Policy"));
      }
      if (root.has(GitHubUpdateManager.KEY_GITHUB_REPO_SLUG)) {
        editor.putString(
            GitHubUpdateManager.KEY_GITHUB_REPO_SLUG,
            root.optString(GitHubUpdateManager.KEY_GITHUB_REPO_SLUG, ""));
      }
      if (root.has(GitHubUpdateManager.KEY_AUTO_CHECK_UPDATES)) {
        editor.putBoolean(
            GitHubUpdateManager.KEY_AUTO_CHECK_UPDATES,
            root.optBoolean(GitHubUpdateManager.KEY_AUTO_CHECK_UPDATES, true));
      }

      if (root.has(KEY_KIOSK_ALLOWED_PACKAGES)) {
        Set<String> kioskSet = jsonArrayToSet(root.optJSONArray(KEY_KIOSK_ALLOWED_PACKAGES));
        kioskSet.add(context.getPackageName());
        editor.putStringSet(KEY_KIOSK_ALLOWED_PACKAGES, kioskSet);
      }
      if (root.has(KEY_PANIC_LOCK_PACKAGES)) {
        editor.putStringSet(
            KEY_PANIC_LOCK_PACKAGES, jsonArrayToSet(root.optJSONArray(KEY_PANIC_LOCK_PACKAGES)));
      }
      if (root.has(KEY_PROTECTED_COMPANION_APPS)) {
        editor.putStringSet(
            KEY_PROTECTED_COMPANION_APPS,
            jsonArrayToSet(root.optJSONArray(KEY_PROTECTED_COMPANION_APPS)));
      }
      editor.apply();

      sLastBuiltinPackConfigSignature = null;

      if (Util.isDeviceOwner(context) || Util.isProfileOwner(context)) {
        DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
        ComponentName admin = DeviceAdminReceiver.getComponentName(context);

        setInstallModeDirect(context, root.optInt(KEY_INSTALL_MODE, INSTALL_MODE_OFF));
        applyBrowserAndWebViewPolicies(context);
        updatePersistentDefaultBrowserLock(context, lockBrowser);
        setProtectedCompanionAppsDirect(context, getProtectedCompanionApps(context));

        if (Util.SDK_INT >= VERSION_CODES.Q && root.has(KEY_LOCKED_PRIVATE_DNS_HOST)) {
          setLockedPrivateDnsHostDirect(context, root.optString(KEY_LOCKED_PRIVATE_DNS_HOST, ""));
        }

        if (Util.SDK_INT >= VERSION_CODES.N && root.has("suspended_packages")) {
          Set<String> toSuspend = jsonArrayToSet(root.optJSONArray("suspended_packages"));
          for (String pkg : toSuspend) {
            if (!isExemptSystemPackage(context, pkg)) {
              dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
              removePackageFromApproved(context, pkg);
            }
          }
        }

        if (root.has("hidden_packages")) {
          Set<String> toHide = jsonArrayToSet(root.optJSONArray("hidden_packages"));
          for (String pkg : toHide) {
            if (!isExemptSystemPackage(context, pkg)) {
              dpm.setApplicationHidden(admin, pkg, true);
              removePackageFromApproved(context, pkg);
            }
          }
        }

        JSONObject safeRes = root.optJSONObject("safe_restrictions");
        if (safeRes != null) {
          applyUserRestrictionWithAutoTime(
              context,
              UserManager.DISALLOW_CONFIG_DATE_TIME,
              safeRes.optBoolean(UserManager.DISALLOW_CONFIG_DATE_TIME, false));
          applyUserRestrictionWithAutoTime(
              context,
              UserManager.DISALLOW_SAFE_BOOT,
              safeRes.optBoolean(UserManager.DISALLOW_SAFE_BOOT, false));
          applyUserRestrictionWithAutoTime(
              context,
              UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
              safeRes.optBoolean(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, false));
          applyUserRestrictionWithAutoTime(
              context,
              UserManager.DISALLOW_CONFIG_VPN,
              safeRes.optBoolean(UserManager.DISALLOW_CONFIG_VPN, false));
          if (safeRes.has(UserManager.DISALLOW_APPS_CONTROL)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_APPS_CONTROL,
                safeRes.optBoolean(UserManager.DISALLOW_APPS_CONTROL, false));
          }
          if (Util.SDK_INT >= VERSION_CODES.M && safeRes.has(UserManager.DISALLOW_NETWORK_RESET)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_NETWORK_RESET,
                safeRes.optBoolean(UserManager.DISALLOW_NETWORK_RESET, false));
          }
          if (safeRes.has(UserManager.DISALLOW_CONFIG_TETHERING)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_CONFIG_TETHERING,
                safeRes.optBoolean(UserManager.DISALLOW_CONFIG_TETHERING, false));
          }
        }

        reconcileScheduledWindow(context);
        reconcileUnmanagedBrowsers(context);
        reconcileDailyQuotas(context);
      }

      checkAndNotifyZeroDelay(context);
      removePendingChange(context, ACTION_TYPE_RESTORE_BACKUP);
      return true;
    } catch (JSONException e) {
      Log.e(TAG, "Invalid backup JSON", e);
      return false;
    }
  }

  private static Set<String> jsonArrayToSet(JSONArray arr) {
    Set<String> set = new HashSet<>();
    if (arr != null) {
      for (int i = 0; i < arr.length(); i++) {
        String val = arr.optString(i, "");
        if (!TextUtils.isEmpty(val)) {
          set.add(val);
        }
      }
    }
    return set;
  }

  // --- Battery Optimization & Doze / Ultra Power Saving Hardening ---

  public static boolean isIgnoringBatteryOptimizations(Context context) {
    if (Util.SDK_INT < VERSION_CODES.M) {
      return true;
    }
    PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
    return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
  }

  public static boolean isIgnoringBatteryOptimizations(Context context, String packageName) {
    if (Util.SDK_INT < VERSION_CODES.M || TextUtils.isEmpty(packageName)) {
      return true;
    }
    PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
    return pm != null && pm.isIgnoringBatteryOptimizations(packageName);
  }

  public static Intent getOemAutostartIntent(Context context) {
    String manufacturer = android.os.Build.MANUFACTURER.toLowerCase(Locale.ROOT);
    Intent intent = new Intent();
    try {
      if (manufacturer.contains("xiaomi")
          || manufacturer.contains("redmi")
          || manufacturer.contains("poco")) {
        intent.setComponent(
            new ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"));
      } else if (manufacturer.contains("samsung")) {
        intent.setComponent(
            new ComponentName(
                "com.samsung.android.lool",
                "com.samsung.android.sm.ui.battery.BatteryActivity"));
      } else if (manufacturer.contains("oppo")
          || manufacturer.contains("realme")
          || manufacturer.contains("oneplus")) {
        intent.setComponent(
            new ComponentName(
                "com.coloros.safecenter",
                "com.coloros.safecenter.permission.startup.StartupAppListActivity"));
      } else if (manufacturer.contains("huawei") || manufacturer.contains("honor")) {
        intent.setComponent(
            new ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.appcontrol.activity.StartupAppControl"));
      } else if (manufacturer.contains("vivo") || manufacturer.contains("iqoo")) {
        intent.setComponent(
            new ComponentName(
                "com.iqoo.secure",
                "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"));
      } else if (manufacturer.contains("asus")) {
        intent.setComponent(
            new ComponentName(
                "com.asus.mobilemanager",
                "com.asus.mobilemanager.autostart.AutoStartActivity"));
      }
      if (intent.getComponent() != null
          && context
                  .getPackageManager()
                  .resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
              != null) {
        return intent;
      }
    } catch (Exception ignored) {
    }
    if (Util.SDK_INT >= VERSION_CODES.M) {
      return new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
    }
    return new Intent(Settings.ACTION_SETTINGS);
  }

  public static boolean needsActiveBackgroundGuard(Context context) {
    if (getInstallMode(context) == INSTALL_MODE_SMART) {
      return true;
    }
    if (isScheduleEnabled(context) && !getScheduledPackages(context).isEmpty()) {
      return true;
    }
    if (!getNamedSchedules(context).isEmpty() || !getDailyQuotasMap(context).isEmpty()) {
      return true;
    }
    if (isPanicLockActive(context) || isLockAccessibilityInSettingsEnabled(context)) {
      return true;
    }
    String rawLeases = getPrefs(context).getString(KEY_ACTIVE_LEASES_JSON, "{}");
    return !"{}".equals(rawLeases) && !TextUtils.isEmpty(rawLeases);
  }

  /**
   * Schedules an exact {@link AlarmManager#setExactAndAllowWhileIdle} wakeup for the earliest
   * upcoming App Unlock Lease expiration or Scheduled Focus Window boundary so Doze and OEM Ultra
   * Power Saving modes wake up the reconciliation receiver on time. Does not alter or extend any
   * cooldown delay timestamps.
   */
  public static void scheduleNextExactReconcileAlarm(Context context) {
    if (Util.SDK_INT < VERSION_CODES.M) {
      return;
    }
    long now = System.currentTimeMillis();
    long earliestWakeupMillis = Long.MAX_VALUE;

    // 1. Check earliest active App Unlock Lease expiration
    String rawLeases = getPrefs(context).getString(KEY_ACTIVE_LEASES_JSON, "{}");
    try {
      JSONObject leases = new JSONObject(rawLeases);
      Iterator<String> keys = leases.keys();
      while (keys.hasNext()) {
        long exp = leases.optLong(keys.next(), 0L);
        if (exp > now && exp < earliestWakeupMillis) {
          earliestWakeupMillis = exp;
        }
      }
    } catch (JSONException e) {
      Log.w(TAG, "Failed parsing leases for reconcile alarm calculation", e);
    }

    // 1b. Check Panic Lock expiration
    long panicEnd = getPanicLockEndMillis(context);
    if (panicEnd > now && panicEnd < earliestWakeupMillis) {
      earliestWakeupMillis = panicEnd;
    }

    // 2. Check next Scheduled Focus Window start or end boundary
    if (isScheduleEnabled(context) && !getScheduledPackages(context).isEmpty()) {
      long nextBoundary = computeNextScheduleBoundaryMillis(context, now);
      if (nextBoundary > now && nextBoundary < earliestWakeupMillis) {
        earliestWakeupMillis = nextBoundary;
      }
    }
    for (NamedSchedule ns : getNamedSchedules(context)) {
      if (ns.enabled && !ns.packages.isEmpty()) {
        long nsStart = computeNextMinuteOfDayMillis(now, ns.startMin);
        long nsEnd = computeNextMinuteOfDayMillis(now, ns.endMin);
        long nsMin = Math.min(nsStart, nsEnd);
        if (nsMin > now && nsMin < earliestWakeupMillis) {
          earliestWakeupMillis = nsMin;
        }
      }
    }

    AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    if (am == null) {
      return;
    }
    Intent intent = new Intent(context, BootReceiver.class);
    intent.setAction(ACTION_ALARM_RECONCILE);
    int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    PendingIntent pi = PendingIntent.getBroadcast(context, 9942, intent, flags);

    if (earliestWakeupMillis == Long.MAX_VALUE) {
      am.cancel(pi);
      return;
    }

    try {
      am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, earliestWakeupMillis, pi);
    } catch (SecurityException e) {
      am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, earliestWakeupMillis, pi);
    }
  }

  private static long computeNextScheduleBoundaryMillis(Context context, long nowMillis) {
    int startMin = getScheduleStartMinute(context);
    int endMin = getScheduleEndMinute(context);
    long nextStart = computeNextMinuteOfDayMillis(nowMillis, startMin);
    long nextEnd = computeNextMinuteOfDayMillis(nowMillis, endMin);
    return Math.min(nextStart, nextEnd);
  }

  private static long computeNextMinuteOfDayMillis(long nowMillis, int minuteOfDay) {
    Calendar cal = Calendar.getInstance();
    cal.setTimeInMillis(nowMillis);
    cal.set(Calendar.HOUR_OF_DAY, minuteOfDay / 60);
    cal.set(Calendar.MINUTE, minuteOfDay % 60);
    cal.set(Calendar.SECOND, 0);
    cal.set(Calendar.MILLISECOND, 0);
    if (cal.getTimeInMillis() <= nowMillis) {
      cal.add(Calendar.DAY_OF_YEAR, 1);
    }
    return cal.getTimeInMillis();
  }

  public static String formatDuration(long millis) {
    if (millis <= 0) {
      return "0s";
    }
    long totalSeconds = (millis + 999) / 1000;
    long days = totalSeconds / 86400;
    long hours = (totalSeconds % 86400) / 3600;
    long minutes = (totalSeconds % 3600) / 60;
    long seconds = totalSeconds % 60;

    StringBuilder sb = new StringBuilder();
    if (days > 0) {
      sb.append(days).append("d ");
    }
    if (hours > 0 || days > 0) {
      sb.append(hours).append("h ");
    }
    if (minutes > 0 || hours > 0 || days > 0) {
      sb.append(minutes).append("m ");
    }
    sb.append(seconds).append("s");
    return sb.toString().trim();
  }
}
