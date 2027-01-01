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
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.app.admin.DeviceAdminInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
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
import android.os.PersistableBundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;
import android.widget.Toast;
import androidx.core.app.NotificationCompat;
import com.afwsamples.testdpc.BootReceiver;
import com.afwsamples.testdpc.DeviceAdminReceiver;
import com.afwsamples.testdpc.DeviceAdminService;
import com.afwsamples.testdpc.PolicyManagementActivity;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.NotificationUtil;
import com.afwsamples.testdpc.common.Util;
import com.afwsamples.testdpc.policy.selfcontrol.alerts.AccountabilityAlertManager;
import com.afwsamples.testdpc.policy.selfcontrol.nfc.NfcTagLockManager;
import com.afwsamples.testdpc.policy.selfcontrol.panic.PanicLockManager;
import com.afwsamples.testdpc.policy.selfcontrol.quota.AppQuotaManager;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.IDN;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Manages Andoff/Pluckeye-style self-control policies, including:
 * <ul>
 *   <li>Asymmetric cooldown delays (pending requests stay ready once their cooldown completes)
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
   * Retained for backward API compatibility. Ready pending changes do not auto-expire or
   * auto-relock if the user forgets to open the app after the cooldown finishes.
   */
  public static final long APPLY_WINDOW_MILLIS = TimeUnit.MINUTES.toMillis(60);
  public static final String ACTION_ALARM_RECONCILE =
      "com.afwsamples.testdpc.SELF_CONTROL_ALARM_RECONCILE";

  private static final Object PACK_LOCK = new Object();
  private static final Object BYPASS_LOCK = new Object();
  private static final Object LOG_LOCK = new Object();
  private static final Object PENDING_LOCK = new Object();
  private static final Object LEASES_LOCK = new Object();
  private static final Object GUARDIAN_OPTIONS_LOCK = new Object();
  private static final Object CAPTIVE_PORTAL_LOCK = new Object();

  private static final ExecutorService DNS_EXECUTOR =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "SelfControlDnsExecutor");
            t.setDaemon(true);
            return t;
          });

  private static volatile boolean sPrefsMigrated = false;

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
  private static final String KEY_CASCADE_BLOCKED_SITES = "cascade_blocked_sites";
  private static final String KEY_SMART_WEBVIEW_ENFORCEMENT = "smart_webview_enforcement";
  private static final String KEY_BLOCK_IN_APP_BROWSERS = "block_in_app_browsers";
  private static final String KEY_LOCK_DEFAULT_BROWSER = "lock_default_browser";
  public static final String KEY_LOCKED_DEFAULT_BROWSER_PKG = "locked_default_browser_pkg";
  public static final String KEY_EXCLUSIVE_BROWSER_MODE = "exclusive_browser_mode";
  public static final String KEY_LOCK_DEFAULT_LAUNCHER = "lock_default_launcher";
  public static final String KEY_LOCKED_DEFAULT_LAUNCHER_PKG = "locked_default_launcher_pkg";
  public static final String KEY_LOCK_DEFAULT_APPS_SETTINGS = "lock_default_apps_settings";
  public static final String KEY_EXCLUSIVE_SUSPENDED_BROWSERS = "exclusive_suspended_browsers";
  public static final String KEY_EXCLUSIVE_HIDDEN_BROWSERS = "exclusive_hidden_browsers";
  private static final String KEY_UNMANAGED_CURRENTLY_HIDDEN = "unmanaged_currently_hidden";
  private static final String KEY_EDGE_PLUCKY_ENFORCED = "edge_plucky_enforced";
  public static final String COREVETO_EDGE_EXTENSION_ID = "ojggippnioiklpoieenpbgkndnnmobel";
  public static final String COREVETO_EDGE_FORCELIST_ENTRY =
      COREVETO_EDGE_EXTENSION_ID + ";https://edge.microsoft.com/extensionwebstorebase/v1/crx";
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
  private static final String KEY_CUSTOM_ELEMENT_RULES_JSON = "custom_element_rules_json";
  private static final String KEY_LAST_CAPTURED_ELEMENT_JSON = "last_captured_element_json";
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
  private static final String KEY_ALLOWLIST_EXEMPTS_KEYWORDS = "allowlist_exempts_keywords";
  private static final String KEY_CONTEXT_BRAIN_ENABLED = "context_brain_enabled";
  private static final String KEY_BRAIN_STRICT_TOPICS = "brain_strict_topics";
  private static final String KEY_BRAIN_CONTEXT_NOTES = "brain_allowed_context_notes";
  private static final String KEY_BUILTIN_PACK_DOMAIN_AS_KEYWORDS =
      "builtin_pack_domain_as_keywords";
  private static final String KEY_URL_BLOCKLIST_AS_KEYWORDS = "url_blocklist_as_keywords";
  private static final String KEY_LOCK_ACCESSIBILITY_IN_SETTINGS = "lock_accessibility_in_settings";
  private static final String KEY_LOCK_ACCESSIBILITY_INSTALLED_APPS =
      "lock_accessibility_installed_apps";
  private static final String KEY_MIGRATED_A11Y_INSTALLED_V2 = "migrated_a11y_installed_v2";
  private static final String KEY_A11Y_SAFE_MODE_GUARD = "a11y_safe_mode_guard";
  private static final String KEY_A11Y_FACTORY_RESET_GUARD = "a11y_factory_reset_guard";
  private static final String KEY_LOCK_SPECIAL_ACCESS_SETTINGS = "lock_special_access_settings";
  private static final String KEY_LOCKED_SPECIAL_PERMISSIONS = "locked_special_permissions";

  public static final String SPECIAL_PERM_HUB = "special_perm_hub";
  public static final String SPECIAL_PERM_USAGE_ACCESS = "special_perm_usage_access";
  public static final String SPECIAL_PERM_OVERLAY = "special_perm_overlay";
  public static final String SPECIAL_PERM_DEVICE_ADMIN = "special_perm_device_admin";
  public static final String SPECIAL_PERM_ALARMS = "special_perm_alarms";
  public static final String SPECIAL_PERM_MODIFY_SETTINGS = "special_perm_modify_settings";
  public static final String SPECIAL_PERM_NOTIFICATION_ACCESS = "special_perm_notification_access";
  public static final String SPECIAL_PERM_ALL_FILES_AND_UNKNOWN =
      "special_perm_all_files_and_unknown";

  public static final String[] ALL_SPECIAL_PERMISSION_KEYS = {
    SPECIAL_PERM_HUB,
    SPECIAL_PERM_USAGE_ACCESS,
    SPECIAL_PERM_OVERLAY,
    SPECIAL_PERM_DEVICE_ADMIN,
    SPECIAL_PERM_ALARMS,
    SPECIAL_PERM_MODIFY_SETTINGS,
    SPECIAL_PERM_NOTIFICATION_ACCESS,
    SPECIAL_PERM_ALL_FILES_AND_UNKNOWN
  };
  private static final String KEY_AUTO_APPLY_PENDING_CHANGES = "auto_apply_pending_changes";
  private static final String KEY_KEYWORD_EXEMPT_PACKAGES = "keyword_exempt_packages";
  private static final String KEY_BANKING_A11Y_PAUSE_PACKAGES = "banking_a11y_pause_packages";
  private static final String KEY_BANKING_A11Y_PAUSE_ALL_SERVICES =
      "banking_a11y_pause_all_services";
  private static final String KEY_BANKING_A11Y_PAUSE_SAVED_SERVICES =
      "banking_a11y_pause_saved_services";
  private static final String KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG = "banking_a11y_pause_active_pkg";
  private static final String KEY_BANKING_A11Y_PAUSE_STARTED_MS = "banking_a11y_pause_started_ms";
  private static final String KEY_BANKING_A11Y_PAUSE_UNTIL_MS = "banking_a11y_pause_until_ms";
  private static final String KEY_BANKING_A11Y_PAUSE_GRACE_UNTIL_MS =
      "banking_a11y_pause_grace_until_ms";
  private static final String KEY_BANKING_A11Y_PAUSE_SAW_FG = "banking_a11y_pause_saw_fg";
  private static final String KEY_BANKING_A11Y_PAUSE_LAST_EVENT_MS =
      "banking_a11y_pause_last_event_ms";
  private static final String KEY_BANKING_A11Y_PAUSE_AUTO_RETRY_ELIGIBLE =
      "banking_a11y_pause_auto_retry_eligible";
  private static final String KEY_BANKING_A11Y_PAUSE_AUTO_RETRIED =
      "banking_a11y_pause_auto_retried";
  public static final long BANKING_A11Y_PAUSE_MAX_DURATION_MS = TimeUnit.MINUTES.toMillis(10);
  public static final long BANKING_A11Y_PAUSE_PREEMPTIVE_GRACE_MS = 5_000L;
  public static final long BANKING_A11Y_PAUSE_LAUNCH_GRACE_MS = 5_000L;
  static final long BANKING_A11Y_PAUSE_RECENTS_FLICKER_GRACE_MS = 700L;
  static final long BANKING_A11Y_PAUSE_TRANSIENT_AUTH_MAX_MS = 60_000L;
  static final long BANKING_A11Y_PAUSE_AUTO_RETRY_WINDOW_MS = 3_000L;
  public static final String ACTION_BANKING_SAFE_LAUNCH =
      "com.afwsamples.testdpc.ACTION_BANKING_SAFE_LAUNCH";
  public static final String EXTRA_BANKING_SAFE_LAUNCH_PKG = "banking_safe_launch_pkg";
  private static final String KEY_SAFE_APPS_DOMAIN_ONLY = "safe_apps_domain_only";
  private static final String KEY_SCRUB_EDITABLE_TEXT = "scrub_editable_text";
  private static final String KEY_LOCKOUT_OVERLAY_ENABLED = "lockout_overlay_enabled";
  private static final String KEY_BLOCK_PAGE_BASE_DELAY_SECONDS = "block_page_base_delay_seconds";
  public static final int DEFAULT_BLOCK_PAGE_BASE_DELAY_SECONDS = 3;
  public static final int MIN_BLOCK_PAGE_BASE_DELAY_SECONDS = 1;
  public static final int MAX_BLOCK_PAGE_BASE_DELAY_SECONDS = 120;
  private static final String KEY_BROWSER_SCROLL_SYNC_LOCK = "browser_scroll_sync_lock";
  private static final String KEY_SMART_APP_SHIELD_ENABLED = "smart_app_shield_enabled";
  private static final String KEY_APP_SHIELD_MODE = "app_shield_mode";
  private static final String KEY_DEFAULT_UNCATEGORIZED_TIER = "default_uncategorized_tier";
  private static final String KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES =
      "custom_tier_full_scan_packages";
  private static final String KEY_CUSTOM_TIER_WEB_ONLY_PACKAGES =
      "custom_tier_web_only_packages";
  private static final String KEY_HIGH_RISK_UGC_PACKAGES = "high_risk_ugc_packages";
  private static final String KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES = "blocked_in_app_webview_packages";
  private static final String KEY_NEW_APP_WEBVIEW_GUARD_PACKAGES = "new_app_webview_guard_packages";
  private static final String KEY_APP_INBOX_JSON = "app_inbox_entries_json";
  private static final int APP_INBOX_WEBVIEW_NOTIFICATION_ID = 2049;
  private static final long APP_INBOX_WEBVIEW_NOTIFY_COOLDOWN_MS = 5 * 60 * 1000L;
  private static final java.util.Map<String, Long> sLastAppInboxWebViewNotifyMs =
      new java.util.concurrent.ConcurrentHashMap<>();
  private static final String KEY_SCREEN_BLOCK_TOAST_MODE = "screen_block_toast_mode";
  private static final String KEY_BLOCK_UNMANAGED_BROWSERS = "block_unmanaged_browsers";
  private static final String KEY_ALLOWED_UNMANAGED_BROWSERS = "allowed_unmanaged_browsers";
  private static final String KEY_UNMANAGED_CURRENTLY_SUSPENDED = "unmanaged_currently_suspended";
  private static final String KEY_NAMED_SCHEDULES_JSON = "named_schedules_json";
  public static final String KEY_DAILY_QUOTAS_JSON = "daily_quotas_json";
  public static final String KEY_QUOTA_GROUPS_JSON = "daily_quota_groups_json";
  public static final String KEY_QUOTA_SUSPENDED_TODAY = "quota_suspended_today";
  public static final String KEY_PANIC_LOCK_END_MILLIS = "panic_lock_end_millis";
  public static final String KEY_PANIC_LOCK_PACKAGES = "panic_lock_packages";
  public static final String KEY_PANIC_CURRENTLY_SUSPENDED = "panic_currently_suspended";
  public static final String KEY_PANIC_TILE_DURATION_MINUTES = "panic_tile_duration_minutes";
  public static final String KEY_NFC_REGISTERED_TAGS_JSON = "nfc_registered_tags_json";
  public static final String KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED = "panic_lock_nfc_unlock_enabled";
  public static final String KEY_KIOSK_NFC_UNLOCK_ENABLED = "kiosk_nfc_unlock_enabled";
  public static final String KEY_ACCOUNTABILITY_ALERTS_JSON = "accountability_alerts_config_json";
  public static final String KEY_ACCOUNTABILITY_ALERT_OUTBOX_JSON =
      "accountability_alert_outbox_json";
  public static final String KEY_ACCOUNTABILITY_ALERT_THROTTLE_JSON =
      "accountability_alert_throttle_json";
  private static final String KEY_MANUALLY_SUSPENDED_PACKAGES = "manually_suspended_packages";
  private static final String KEY_ACCESSIBILITY_TAMPER_SUSPENDED = "accessibility_tamper_suspended";
  private static final String KEY_PROTECTED_COMPANION_APPS = "protected_companion_apps";
  private static final String KEY_PROTECTED_GUARD_BOX_ACTION = "protected_guard_box_action";
  private static final String KEY_GUARDIAN_APP_OPTIONS_JSON = "guardian_app_options_json";
  private static final String KEY_BASELINE_FLOOR_MINUTES = "baseline_floor_minutes";
  private static final String KEY_BASELINE_POLICIES = "baseline_policies";
  private static final String KEY_TRANSFER_OWNERSHIP_UNLOCKED_UNTIL =
      "transfer_ownership_unlocked_until";
  public static final long TRANSFER_OWNERSHIP_WINDOW_MILLIS = TimeUnit.MINUTES.toMillis(30);
  private static final String KEY_EFRP_ACCOUNT_LABELS = "efrp_account_labels_json";
  private static final String KEY_EFRP_RECOVERY_KIT_EXPORTED = "efrp_recovery_kit_exported";

  // Cross-package migration (com.afwsamples.testdpc -> com.blockerlab.coredpc)
  private static final String KEY_MIGRATED_TO_NEW_PACKAGE = "coredpc_migrated_to_new_package";
  private static final String KEY_POST_MIGRATION_CHECKLIST_PENDING =
      "coredpc_post_migration_checklist_pending";
  private static final String KEY_MIGRATION_HAD_WRITE_SECURE_SETTINGS =
      "coredpc_migration_had_wss";
  private static final String KEY_MIGRATION_A11Y_GRACE_UNTIL_MS =
      "coredpc_migration_a11y_grace_until_ms";
  private static final String KEY_MIGRATION_NOTIF_SHOWN = "coredpc_legacy_migration_notif_shown";
  public static final int MIGRATION_NOTICE_NOTIFICATION_ID = 10105;
  public static final String BUNDLE_KEY_MIGRATION_GZIP_B64 = "coredpc_migration_v1_gzip_b64";
  public static final String BUNDLE_KEY_MIGRATION_SHA256 = "coredpc_migration_sha256";
  public static final String BUNDLE_KEY_MIGRATION_HAD_WSS = "coredpc_had_write_secure_settings";
  public static final int MIGRATION_MAX_COMPRESSED_BYTES = 180_000;
  public static final long MIGRATION_A11Y_GRACE_MILLIS = TimeUnit.MINUTES.toMillis(10);

  // Privacy-first local progress & onboarding state (100% on-device)
  private static final String KEY_ONBOARDING_COMPLETED = "onboarding_completed";
  private static final String KEY_PROTECTION_START_EPOCH_MS = "protection_start_epoch_ms";
  private static final String KEY_TOTAL_BLOCKS_COUNT = "stats_total_blocks_count";
  private static final String KEY_TODAY_BLOCKS_DAY = "stats_today_blocks_day";
  private static final String KEY_TODAY_BLOCKS_COUNT = "stats_today_blocks_count";
  private static final String KEY_STATS_URL_COUNT = "stats_url_blocks_count";
  private static final String KEY_STATS_KEYWORD_COUNT = "stats_keyword_blocks_count";
  private static final String KEY_STATS_ELEMENT_COUNT = "stats_element_blocks_count";
  private static final String KEY_STATS_APP_COUNT = "stats_app_blocks_count";

  public static final int GUARDIAN_OPT_UNINSTALL = 1;
  public static final int GUARDIAN_OPT_APP_INFO = 2;
  public static final int GUARDIAN_OPT_PERMISSIONS = 4;
  public static final int GUARDIAN_OPT_A11Y_WATCHDOG = 8;
  public static final int GUARDIAN_OPT_ALL =
      GUARDIAN_OPT_UNINSTALL
          | GUARDIAN_OPT_APP_INFO
          | GUARDIAN_OPT_PERMISSIONS
          | GUARDIAN_OPT_A11Y_WATCHDOG;

  public static final int DEFAULT_BASELINE_FLOOR_MINUTES = 0;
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
  public static final int INSTALL_MODE_SMART_BROWSERS_ONLY = 3;

  public static final String ACTION_TYPE_SET_DELAY = "set_delay";
  public static final String ACTION_TYPE_SET_INSTANT_TIGHTENING = "set_instant_tightening";
  public static final String ACTION_TYPE_SET_INSTALL_MODE = "set_install_mode";
  public static final String ACTION_TYPE_ALLOW_INBOX_APP = "allow_inbox_app";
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
  public static final String ACTION_TYPE_SET_CASCADE_BLOCKED_SITES = "set_cascade_blocked_sites";
  public static final String ACTION_TYPE_SET_URL_BLOCKLIST_AS_KEYWORDS =
      "set_url_blocklist_as_keywords";
  public static final String ACTION_TYPE_SET_PRIVATE_DNS = "set_private_dns";
  public static final String ACTION_TYPE_CLEAR_PASSCODE = "clear_passcode";
  public static final String ACTION_TYPE_EMERGENCY_RESET = "emergency_reset";
  public static final String ACTION_TYPE_REMOVE_DEVICE_OWNER = "remove_device_owner";
  public static final String ACTION_TYPE_RESTORE_BACKUP = "restore_backup";
  public static final String ACTION_TYPE_SET_SHORTS_REELS = "set_shorts_reels";
  public static final String ACTION_TYPE_SET_BLOCKED_KEYWORDS = "set_blocked_keywords";
  public static final String ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS =
      "set_blocked_settings_sections";
  public static final String ACTION_TYPE_SET_CUSTOM_ELEMENT_RULES = "set_custom_element_rules";

  public static final String ELEMENT_ACTION_PROACTIVE_SHIELD = "PROACTIVE_SHIELD";
  public static final String ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB = "BLOCK_PAGE_CLEAN_TAB";
  public static final String ELEMENT_ACTION_BLOCK_PAGE_HOME = "BLOCK_PAGE_HOME";
  public static final String ELEMENT_ACTION_EJECT_ON_MATCH = "EJECT_ON_MATCH";
  public static final String ELEMENT_ACTION_REVERT_SWITCH_ON = "REVERT_SWITCH_ON";
  public static final String ELEMENT_ACTION_REVERT_SWITCH_OFF = "REVERT_SWITCH_OFF";
  public static final String ELEMENT_ACTION_SHIELD_AND_REVERT_ON = "SHIELD_AND_REVERT_ON";
  public static final String ELEMENT_ACTION_SHIELD_AND_REVERT_OFF = "SHIELD_AND_REVERT_OFF";
  public static final String EXTRA_OPEN_CUSTOM_ELEMENT_REVIEW =
      "com.afwsamples.testdpc.OPEN_CUSTOM_ELEMENT_REVIEW";
  public static final String ACTION_TYPE_SET_TELEGRAM_SHIELD = "set_telegram_shield";
  public static final String ACTION_TYPE_SET_TELEGRAM_GLOBAL_SEARCH =
      "set_telegram_global_search";
  public static final String ACTION_TYPE_SET_TELEGRAM_WHITELIST = "set_telegram_whitelist";
  public static final String ACTION_TYPE_SET_BUILTIN_ADULT_PACK = "set_builtin_adult_pack";
  public static final String ACTION_TYPE_SET_PACK_SUB_CATEGORIES = "set_pack_sub_categories";
  public static final String ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS =
      "set_builtin_pack_exceptions";
  public static final String ACTION_TYPE_SET_ALLOWLIST_EXEMPTS_KEYWORDS =
      "set_allowlist_exempts_keywords";
  public static final String ACTION_TYPE_SET_CONTEXT_BRAIN_ENABLED = "set_context_brain_enabled";
  public static final String ACTION_TYPE_SET_BRAIN_STRICT_TOPICS = "set_brain_strict_topics";
  public static final String ACTION_TYPE_SET_BRAIN_CONTEXT_NOTES = "set_brain_context_notes";
  public static final String ACTION_TYPE_SET_BUILTIN_DOMAINS_AS_KEYWORDS =
      "set_builtin_domains_as_keywords";
  public static final String ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS =
      "set_lock_accessibility_settings";
  public static final String ACTION_TYPE_SET_LOCK_A11Y_INSTALLED_APPS =
      "set_lock_a11y_installed_apps";
  public static final String ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE =
      "disable_accessibility_service";
  public static final String ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS =
      "set_lock_special_access_settings";
  public static final String ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS =
      "set_locked_special_permissions";
  public static final String ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES =
      "set_keyword_exempt_packages";
  public static final String ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES =
      "set_banking_a11y_pause_packages";
  public static final String ACTION_TYPE_SET_BANKING_A11Y_PAUSE_ALL_SERVICES =
      "set_banking_a11y_pause_all_services";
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
  public static final String ACTION_TYPE_SET_LOCKOUT_OVERLAY = "set_lockout_overlay";
  public static final String ACTION_TYPE_SET_BLOCK_PAGE_DELAY_SECONDS =
      "set_block_page_delay_seconds";
  public static final String ACTION_TYPE_SET_BROWSER_SCROLL_SYNC_LOCK =
      "set_browser_scroll_sync_lock";
  public static final String ACTION_TYPE_SET_SAFE_APPS_DOMAIN_ONLY = "set_safe_apps_domain_only";
  public static final String ACTION_TYPE_SET_SCRUB_EDITABLE_TEXT = "set_scrub_editable_text";
  public static final String ACTION_TYPE_SET_SMART_APP_SHIELD = "set_smart_app_shield";
  public static final String ACTION_TYPE_SET_APP_SHIELD_MODE = "set_app_shield_mode";
  public static final String ACTION_TYPE_SET_DEFAULT_UNCATEGORIZED_TIER =
      "set_default_uncategorized_tier";
  public static final String ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES = "set_custom_tier_packages";
  public static final String ACTION_TYPE_SET_HIGH_RISK_UGC_PACKAGES = "set_high_risk_ugc_packages";
  public static final String ACTION_TYPE_SET_A11Y_SAFE_MODE_GUARD = "set_a11y_safe_mode_guard";
  public static final String ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD =
      "set_a11y_factory_reset_guard";
  public static final String ACTION_TYPE_SET_PROTECTED_GUARD_BOX_ACTION =
      "set_protected_guard_box_action";
  public static final String ACTION_TYPE_TRANSFER_OWNERSHIP = "transfer_ownership";
  public static final String ACTION_TYPE_SET_LOCK_DEFAULT_APPS = "set_lock_default_apps";
  public static final String ACTION_TYPE_SET_GITHUB_UPDATE_CONFIG = "set_github_update_config";
  public static final String ACTION_TYPE_SET_PANIC_LOCK_PACKAGES = "set_panic_lock_packages";
  public static final String ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS = "set_guardian_app_options";
  public static final String ACTION_TYPE_SET_ACCOUNTABILITY_ALERTS = "set_accountability_alerts";
  public static final String ACTION_TYPE_SET_UNLOCK_PAUSE = "set_unlock_pause";

  private static final String KEY_UNLOCK_PAUSE_SECONDS = "unlock_pause_seconds";
  private static final String KEY_UNLOCK_PAUSE_CRITICAL_ONLY = "unlock_pause_critical_only";
  private static final String KEY_COMMITMENT_NOTE = "unlock_commitment_note";
  public static final int DEFAULT_UNLOCK_PAUSE_SECONDS = 0;
  public static final int MIN_UNLOCK_PAUSE_SECONDS = 0;
  public static final int MAX_UNLOCK_PAUSE_SECONDS = 60;
  public static final int UNLOCK_PAUSE_STEP_SECONDS = 5;
  public static final int MAX_COMMITMENT_NOTE_LENGTH = 280;

  private static final String KEY_MONOTONIC_ANCHORS_JSON = "monotonic_anchors_json";

  public static final int AUTHORITY_NONE = 0;
  public static final int AUTHORITY_ADMIN_ONLY = 1;
  public static final int AUTHORITY_WORK_PROFILE_PO = 2;
  public static final int AUTHORITY_PERSONAL_PO = 3;
  public static final int AUTHORITY_DEVICE_OWNER = 4;

  private static volatile List<String> sCachedBuiltinDomains;
  private static volatile Set<String> sCachedBuiltinRootDomains;
  private static volatile Set<String> sCachedBuiltinSubdomains;
  private static volatile List<String> sCachedBuiltinSubstrings;
  private static volatile String sCachedBuiltinKeywordsCsv;
  private static volatile String sLastBuiltinPackConfigSignature;
  private static volatile List<String> sCachedBrowserUrlBlocklist;
  private static volatile List<String> sCachedCascadeBlockedSites;
  private static volatile Set<String> sCachedKeywordExemptPackages;
  private static volatile Set<String> sCachedBankingA11yPausePackages;
  private static volatile Set<String> sCachedBlockedInAppWebViewPackages;

  private static void invalidateHotPrefCaches() {
    sCachedBrowserUrlBlocklist = null;
    sCachedCascadeBlockedSites = null;
    sCachedKeywordExemptPackages = null;
    sCachedBankingA11yPausePackages = null;
    sCachedBlockedInAppWebViewPackages = null;
  }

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
    "net.waterfox.android",
    "com.lemurbrowser.exts",
    "net.quetta.browser",
    "org.ironfoxoss.ironfox",
    "com.heytap.browser",
    "com.coloros.browser",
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
    public final boolean autoApplyWhenReady;

    public PendingChange(
        String id,
        String actionType,
        String targetKey,
        String targetValue,
        String displayTitle,
        long requestedAtMillis,
        long readyAtMillis) {
      this(
          id,
          actionType,
          targetKey,
          targetValue,
          displayTitle,
          requestedAtMillis,
          readyAtMillis,
          false);
    }

    public PendingChange(
        String id,
        String actionType,
        String targetKey,
        String targetValue,
        String displayTitle,
        long requestedAtMillis,
        long readyAtMillis,
        boolean autoApplyWhenReady) {
      this.id = id;
      this.actionType = actionType;
      this.targetKey = targetKey;
      this.targetValue = targetValue;
      this.displayTitle = displayTitle;
      this.requestedAtMillis = requestedAtMillis;
      this.readyAtMillis = readyAtMillis;
      this.autoApplyWhenReady = autoApplyWhenReady;
    }

    public boolean isReady(long nowMillis) {
      return nowMillis >= readyAtMillis;
    }

    public boolean isExpired(long nowMillis) {
      // Never auto-relock / discard a completed cooldown request if the user forgets to open the app
      return false;
    }

    public long getExpiresAtMillis() {
      return Long.MAX_VALUE;
    }

    public long getRemainingMillis(long nowMillis) {
      return Math.max(0L, readyAtMillis - nowMillis);
    }

    public long getRemainingApplyWindowMillis(long nowMillis) {
      return Long.MAX_VALUE;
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
      obj.put("autoApplyWhenReady", autoApplyWhenReady);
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
          obj.getLong("readyAtMillis"),
          obj.optBoolean("autoApplyWhenReady", false));
    }

    @Override
    public int compareTo(PendingChange other) {
      return Long.compare(this.readyAtMillis, other.readyAtMillis);
    }
  }

  public static SharedPreferences getPrefs(Context context) {
    Context appContext = context.getApplicationContext();
    if (appContext == null) {
      appContext = context;
    }
    if (Util.SDK_INT >= VERSION_CODES.N) {
      Context deviceContext = appContext.createDeviceProtectedStorageContext();
      if (!sPrefsMigrated) {
        synchronized (SelfControlManager.class) {
          if (!sPrefsMigrated) {
            UserManager um = appContext.getSystemService(UserManager.class);
            if (um != null && um.isUserUnlocked()) {
              try {
                deviceContext.moveSharedPreferencesFrom(appContext, PREFS_NAME);
                sPrefsMigrated = true;
                invalidateHotPrefCaches();
              } catch (Exception e) {
                Log.d(TAG, "SharedPreferences Direct-Boot migration deferred: " + e.getMessage());
              }
            }
          }
        }
      }
      return deviceContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
    return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }

  private static long safeElapsedRealtime() {
    try {
      return SystemClock.elapsedRealtime();
    } catch (Throwable t) {
      return -1L;
    }
  }

  private static int safeBootCount(Context context) {
    if (context == null || Util.SDK_INT < VERSION_CODES.N) {
      return -1;
    }
    try {
      return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    } catch (Throwable t) {
      return -1;
    }
  }

  private static void recordMonotonicAnchor(
      Context context, String anchorId, long durationMillis) {
    if (context == null || TextUtils.isEmpty(anchorId)) {
      return;
    }
    long elapsed = safeElapsedRealtime();
    if (elapsed < 0L) {
      return;
    }
    int bootCount = safeBootCount(context);
    synchronized (PENDING_LOCK) {
      try {
        SharedPreferences prefs = getPrefs(context);
        JSONObject anchors =
            new JSONObject(prefs.getString(KEY_MONOTONIC_ANCHORS_JSON, "{}"));
        if (durationMillis <= 0L) {
          if (anchors.has(anchorId)) {
            anchors.remove(anchorId);
            prefs.edit().putString(KEY_MONOTONIC_ANCHORS_JSON, anchors.toString()).apply();
          }
          return;
        }
        JSONObject entry = new JSONObject();
        entry.put("elapsed", elapsed);
        entry.put("duration", durationMillis);
        entry.put("boot", bootCount);
        anchors.put(anchorId, entry);
        prefs.edit().putString(KEY_MONOTONIC_ANCHORS_JSON, anchors.toString()).apply();
      } catch (Exception e) {
        Log.d(TAG, "Skipping monotonic anchor update for " + anchorId + ": " + e.getMessage());
      }
    }
  }

  private static void removeMonotonicAnchor(Context context, String anchorId) {
    recordMonotonicAnchor(context, anchorId, 0L);
  }

  private static boolean hasMonotonicDurationElapsed(Context context, String anchorId) {
    if (context == null || TextUtils.isEmpty(anchorId)) {
      return true;
    }
    long elapsedNow = safeElapsedRealtime();
    if (elapsedNow < 0L) {
      return true;
    }
    int bootNow = safeBootCount(context);
    synchronized (PENDING_LOCK) {
      try {
        String raw = getPrefs(context).getString(KEY_MONOTONIC_ANCHORS_JSON, "{}");
        JSONObject anchors = new JSONObject(raw);
        JSONObject entry = anchors.optJSONObject(anchorId);
        if (entry == null) {
          return true;
        }
        int savedBoot = entry.optInt("boot", -1);
        long savedElapsed = entry.optLong("elapsed", -1L);
        long requiredDuration = entry.optLong("duration", 0L);
        if (requiredDuration <= 0L) {
          return true;
        }
        // Only enforce elapsedRealtime check within the same boot session.
        if (savedBoot >= 0 && bootNow >= 0 && savedBoot != bootNow) {
          return true;
        }
        if (savedElapsed >= 0L && elapsedNow >= savedElapsed) {
          return (elapsedNow - savedElapsed) >= requiredDuration;
        }
        return true;
      } catch (Exception e) {
        return true;
      }
    }
  }

  private static void enforceAutoDateTimeLockIfGuarded(Context context) {
    if (context == null || !Util.isDeviceOwner(context)) {
      return;
    }
    if (getDelayMinutes(context) > 0
        || isPanicLockActive(context)
        || isKioskSessionActive(context)) {
      applyUserRestrictionSafe(context, UserManager.DISALLOW_CONFIG_DATE_TIME, true);
    }
  }

  /**
   * Returns true when a Self-Control cooldown delay (> 0 minutes) or an active Baseline Safety
   * Vault is protecting policies, meaning raw enterprise bypass actions on the main TestDPC
   * screens should be blocked and routed through Self Control.
   */
  public static boolean isSelfControlGuardActive(Context context) {
    return isSelfControlGuardActive(
        getDelayMinutes(context),
        getBaselineFloorMinutes(context),
        getBaselinePolicies(context),
        hasAnyActiveSelfControlPolicies(context));
  }

  /** Pure logic helper for {@link #isSelfControlGuardActive(Context)}. */
  public static boolean isSelfControlGuardActive(
      int generalDelayMinutes,
      int baselineFloorMinutes,
      Set<String> baselinePolicies,
      boolean hasActivePolicies) {
    if (generalDelayMinutes > 0) {
      return true;
    }
    return hasActivePolicies
        && baselineFloorMinutes > 0
        && baselinePolicies != null
        && !baselinePolicies.isEmpty();
  }

  /**
   * Computes the resulting Guardian per-app bitmask after preventing removal of any currently
   * active protections while a cooldown delay is active.
   */
  public static int computeGuardedGuardianMask(
      int originalMask, int requestedMask, int effectiveDelayMinutes) {
    if (effectiveDelayMinutes > 0 && (originalMask & ~requestedMask) != 0) {
      return requestedMask | originalMask;
    }
    return requestedMask;
  }

  public static Set<String> guardianMaskToLabelSet(int mask) {
    Set<String> labels = new LinkedHashSet<>();
    if ((mask & GUARDIAN_OPT_UNINSTALL) != 0) {
      labels.add("No-Uninstall");
    }
    if ((mask & GUARDIAN_OPT_APP_INFO) != 0) {
      labels.add("No-ForceStop");
    }
    if ((mask & GUARDIAN_OPT_PERMISSIONS) != 0) {
      labels.add("Lock-Perms");
    }
    if ((mask & GUARDIAN_OPT_A11Y_WATCHDOG) != 0) {
      labels.add("A11y-Watchdog");
    }
    return labels;
  }

  /**
   * Protects the DPC app itself and any Protected Companion Apps (with {@link #GUARDIAN_OPT_APP_INFO})
   * from having their storage cleared, being disabled, or being force-stopped in Android
   * Settings -> Apps via {@link DevicePolicyManager#setUserControlDisabledPackages} (API 30+) and
   * {@link DevicePolicyManager#setUninstallBlocked}.
   */
  private static volatile long sLastSelfPermsLockedElapsedMs = 0L;

  public static void enforceDpcSelfProtection(Context context) {
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    String selfPkg = context.getPackageName();

    try {
      if (!dpm.isUninstallBlocked(admin, selfPkg)) {
        dpm.setUninstallBlocked(admin, selfPkg, true);
      }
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

    long nowElapsed = safeElapsedRealtime();
    if (nowElapsed >= 0L
        && sLastSelfPermsLockedElapsedMs > 0L
        && (nowElapsed - sLastSelfPermsLockedElapsedMs < 300_000L)) {
      return;
    }
    if (nowElapsed >= 0L) {
      sLastSelfPermsLockedElapsedMs = nowElapsed;
    }

    // Auto-grant and permanently lock non-location runtime permissions for CoreDPC itself,
    // and explicitly clear any location permissions so Android never displays a location spy alert.
    try {
      String[] locationPerms = {
        android.Manifest.permission.ACCESS_FINE_LOCATION,
        android.Manifest.permission.ACCESS_COARSE_LOCATION,
        "android.permission.ACCESS_BACKGROUND_LOCATION"
      };
      for (String locPerm : locationPerms) {
        try {
          dpm.setPermissionGrantState(
              admin, selfPkg, locPerm, DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED);
        } catch (Exception ignored) {
        }
      }
      PackageManager pm = context.getPackageManager();
      PackageInfo pi = pm.getPackageInfo(selfPkg, PackageManager.GET_PERMISSIONS);
      if (pi != null && pi.requestedPermissions != null) {
        for (String perm : pi.requestedPermissions) {
          if (perm != null && perm.contains("LOCATION")) {
            continue;
          }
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

  /**
   * Returns true if Android's OS-level {@code setUserControlDisabledPackages} policy is actively
   * locking {@code pkg} (meaning Force stop, Disable, and Clear data are natively disabled).
   */
  public static boolean isOsUserControlDisabledForPackage(Context context, String pkg) {
    if (context == null || TextUtils.isEmpty(pkg) || Util.SDK_INT < VERSION_CODES.R) {
      return false;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return false;
    }
    try {
      DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
      ComponentName admin = DeviceAdminReceiver.getComponentName(context);
      if (dpm == null || admin == null) {
        return false;
      }
      List<String> disabled = dpm.getUserControlDisabledPackages(admin);
      return disabled != null && disabled.contains(pkg);
    } catch (Exception ignored) {
      return false;
    }
  }

  /**
   * Returns true if Android's OS-level {@code setUninstallBlocked} policy is actively blocking
   * uninstall of {@code pkg}.
   */
  public static boolean isOsUninstallBlockedForPackage(Context context, String pkg) {
    if (context == null || TextUtils.isEmpty(pkg)) {
      return false;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return false;
    }
    try {
      DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
      ComponentName admin = DeviceAdminReceiver.getComponentName(context);
      return dpm != null && admin != null && dpm.isUninstallBlocked(admin, pkg);
    } catch (Exception ignored) {
      return false;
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

    // Tamper-defense: when guarded, lock system date/time to network time
    enforceAutoDateTimeLockIfGuarded(context);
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
    enforceAutoDateTimeLockIfGuarded(context);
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
      case ACTION_TYPE_SET_ALLOWLIST_EXEMPTS_KEYWORDS:
      case ACTION_TYPE_SET_CONTEXT_BRAIN_ENABLED:
      case ACTION_TYPE_SET_BRAIN_STRICT_TOPICS:
      case ACTION_TYPE_SET_BRAIN_CONTEXT_NOTES:
      case ACTION_TYPE_SET_BUILTIN_DOMAINS_AS_KEYWORDS:
      case ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES:
      case ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES:
      case ACTION_TYPE_SET_APP_SHIELD_MODE:
      case ACTION_TYPE_SET_BLOCKED_KEYWORDS:
      case ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS:
      case ACTION_TYPE_SET_CUSTOM_ELEMENT_RULES:
      case ACTION_TYPE_SET_HIGH_RISK_UGC_PACKAGES:
      case ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE:
      case ACTION_TYPE_SET_PANIC_LOCK_PACKAGES:
      case ACTION_TYPE_SET_BROWSER_EXTENSIONS:
      case ACTION_TYPE_SET_LOCKOUT_OVERLAY:
      case ACTION_TYPE_SET_BLOCK_PAGE_DELAY_SECONDS:
      case ACTION_TYPE_SET_BROWSER_SCROLL_SYNC_LOCK:
      case ACTION_TYPE_SET_SAFE_APPS_DOMAIN_ONLY:
      case ACTION_TYPE_SET_SCRUB_EDITABLE_TEXT:
      case ACTION_TYPE_SET_SMART_APP_SHIELD:
      case ACTION_TYPE_SET_DEFAULT_UNCATEGORIZED_TIER:
        return BASELINE_POLICY_ADULT_PACK;

      case ACTION_TYPE_SET_BROWSER_POLICY:
        if (KEY_BROWSER_SAFE_SEARCH.equals(targetKey)
            || "ForceGoogleSafeSearch".equals(targetKey)) {
          return BASELINE_POLICY_SAFESEARCH;
        } else if (KEY_BROWSER_DISABLE_INCOGNITO.equals(targetKey)) {
          return BASELINE_POLICY_BROWSER_INCOGNITO;
        } else if (KEY_SMART_WEBVIEW_ENFORCEMENT.equals(targetKey)
            || KEY_BLOCK_IN_APP_BROWSERS.equals(targetKey)
            || KEY_LOCK_DEFAULT_BROWSER.equals(targetKey)
            || KEY_BROWSER_LOCK_HISTORY.equals(targetKey)) {
          return BASELINE_POLICY_ADULT_PACK;
        }
        return null;

      case ACTION_TYPE_SET_URL_BLOCKLIST:
      case ACTION_TYPE_SET_CASCADE_BLOCKED_SITES:
      case ACTION_TYPE_SET_URL_BLOCKLIST_AS_KEYWORDS:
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
      case ACTION_TYPE_SET_LOCK_A11Y_INSTALLED_APPS:
      case ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS:
      case ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS:
      case ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS:
      case ACTION_TYPE_SET_A11Y_SAFE_MODE_GUARD:
      case ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD:
      case ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES:
      case ACTION_TYPE_SET_BANKING_A11Y_PAUSE_ALL_SERVICES:
      case ACTION_TYPE_SET_LOCK_LAUNCHER:
      case ACTION_TYPE_SET_LOCK_DEFAULT_APPS:
        return BASELINE_POLICY_LOCK_ACCESSIBILITY;

      case ACTION_TYPE_SET_INSTALL_MODE:
        return BASELINE_POLICY_UNKNOWN_SOURCES;

      case ACTION_TYPE_SET_YOUTUBE_RESTRICT:
        return BASELINE_POLICY_YOUTUBE_RESTRICT;

      case ACTION_TYPE_SET_SHORTS_REELS:
        return BASELINE_POLICY_SHORTS_REELS;

      case ACTION_TYPE_SET_USER_RESTRICTION:
        if (UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES.equals(targetKey)
            || UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY.equals(targetKey)
            || UserManager.DISALLOW_INSTALL_APPS.equals(targetKey)) {
          return BASELINE_POLICY_UNKNOWN_SOURCES;
        } else if (UserManager.DISALLOW_CONFIG_DATE_TIME.equals(targetKey)) {
          return BASELINE_POLICY_DATE_TIME;
        } else if (UserManager.DISALLOW_SAFE_BOOT.equals(targetKey)) {
          return BASELINE_POLICY_SAFE_BOOT;
        } else if (UserManager.DISALLOW_CONFIG_VPN.equals(targetKey)) {
          return BASELINE_POLICY_VPN_GUARD;
        } else if (UserManager.DISALLOW_CONFIG_PRIVATE_DNS.equals(targetKey)
            || UserManager.DISALLOW_NETWORK_RESET.equals(targetKey)) {
          return BASELINE_POLICY_PRIVATE_DNS;
        } else if ("no_config_default_apps".equals(targetKey)) {
          return BASELINE_POLICY_LOCK_ACCESSIBILITY;
        } else if (UserManager.DISALLOW_FACTORY_RESET.equals(targetKey)
            || UserManager.DISALLOW_DEBUGGING_FEATURES.equals(targetKey)
            || UserManager.DISALLOW_APPS_CONTROL.equals(targetKey)
            || UserManager.DISALLOW_UNINSTALL_APPS.equals(targetKey)
            || UserManager.DISALLOW_ADD_USER.equals(targetKey)
            || UserManager.DISALLOW_USER_SWITCH.equals(targetKey)
            || "no_add_managed_profile".equals(targetKey)
            || "no_add_private_profile".equals(targetKey)) {
          return "baseline_vault_self";
        }
        return null;

      case ACTION_TYPE_SET_TELEGRAM_SHIELD:
      case ACTION_TYPE_SET_TELEGRAM_GLOBAL_SEARCH:
      case ACTION_TYPE_SET_TELEGRAM_WHITELIST:
        return BASELINE_POLICY_TELEGRAM_SHIELD;

      case ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS:
      case ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS:
      case ACTION_TYPE_SET_DEFAULT_BROWSER_PKG:
        return BASELINE_POLICY_UNMANAGED_BROWSERS;

      case ACTION_TYPE_SET_PROTECTED_COMPANIONS:
      case ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS:
      case ACTION_TYPE_SET_PROTECTED_GUARD_BOX_ACTION:
      case ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE:
      case ACTION_TYPE_SET_BASELINE_FLOOR:
      case ACTION_TYPE_SET_BASELINE_POLICIES:
      case ACTION_TYPE_EMERGENCY_RESET:
      case ACTION_TYPE_REMOVE_DEVICE_OWNER:
      case ACTION_TYPE_RESTORE_BACKUP:
      case ACTION_TYPE_TRANSFER_OWNERSHIP:
      case ACTION_TYPE_CLEAR_PASSCODE:
      case ACTION_TYPE_SET_ACCOUNTABILITY_ALERTS:
      case ACTION_TYPE_SET_UNLOCK_PAUSE:
        return "baseline_vault_self";

      default:
        return null;
    }
  }

  private static boolean isGlobalVaultBypassAction(String actionType) {
    return ACTION_TYPE_EMERGENCY_RESET.equals(actionType)
        || ACTION_TYPE_REMOVE_DEVICE_OWNER.equals(actionType)
        || ACTION_TYPE_RESTORE_BACKUP.equals(actionType)
        || ACTION_TYPE_TRANSFER_OWNERSHIP.equals(actionType);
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
    return Math.max(0, Math.min(MAX_DELAY_MINUTES, getDelayMinutes(context)));
  }

  /**
   * Unified single Cooldown Delay calculation. Returns the user's single Cooldown Delay directly
   * (clamped to {@code [0, MAX_DELAY_MINUTES]}) so there is no separate hidden Critical Delay floor.
   */
  public static int getEffectiveDelayMinutesForAction(
      int generalDelayMinutes,
      int baselineFloorMinutes,
      Set<String> baselinePolicies,
      boolean hasActivePolicies,
      String actionType,
      String targetKey) {
    return Math.max(0, Math.min(MAX_DELAY_MINUTES, generalDelayMinutes));
  }

  public static long getEffectiveDelayMillisForAction(Context context, String actionType, String targetKey) {
    return TimeUnit.MINUTES.toMillis(getEffectiveDelayMinutesForAction(context, actionType, targetKey));
  }

  // --- Installation Control Mode (Off / Smart / Hard) ---

  public static int getInstallMode(Context context) {
    return getPrefs(context).getInt(KEY_INSTALL_MODE, INSTALL_MODE_SMART);
  }

  public static int getInstallModeStrictnessRank(int mode) {
    return AppInboxHelper.getInstallModeStrictnessRank(mode);
  }

  public static void setInstallModeDirect(Context context, int mode) {
    int safeMode =
        (mode == INSTALL_MODE_OFF
                || mode == INSTALL_MODE_SMART
                || mode == INSTALL_MODE_HARD
                || mode == INSTALL_MODE_SMART_BROWSERS_ONLY)
            ? mode
            : INSTALL_MODE_SMART;
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    if (dpm != null && (Util.isDeviceOwner(context) || Util.isProfileOwner(context))) {
      try {
        if (safeMode == INSTALL_MODE_HARD) {
          dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS);
        } else {
          dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS);
        }
      } catch (Exception e) {
        Log.w(TAG, "Failed updating DISALLOW_INSTALL_APPS for install mode " + safeMode, e);
      }
    }

    if (safeMode == INSTALL_MODE_SMART || safeMode == INSTALL_MODE_SMART_BROWSERS_ONLY) {
      snapshotCurrentPackagesAsApproved(context);
    }
    if (safeMode == INSTALL_MODE_OFF) {
      SharedPreferences prefs = getPrefs(context);
      String cleanedInbox =
          AppInboxHelper.removeEntriesByStatus(
              prefs.getString(KEY_APP_INBOX_JSON, "[]"), AppInboxHelper.STATUS_IN_APP_BROWSER_BLOCKED);
      prefs
          .edit()
          .remove(KEY_NEW_APP_WEBVIEW_GUARD_PACKAGES)
          .putString(KEY_APP_INBOX_JSON, cleanedInbox)
          .apply();
    }

    getPrefs(context).edit().putInt(KEY_INSTALL_MODE, safeMode).apply();
    removePendingChange(context, ACTION_TYPE_SET_INSTALL_MODE);
  }

  // --- App Inbox & New-App In-App Browser Guard ---

  public static Set<String> getNewAppWebViewGuardPackages(Context context) {
    return new HashSet<>(
        getPrefs(context).getStringSet(KEY_NEW_APP_WEBVIEW_GUARD_PACKAGES, Collections.emptySet()));
  }

  public static boolean isPackageNewAppWebViewGuarded(Context context, String packageName) {
    if (context == null || TextUtils.isEmpty(packageName)) {
      return false;
    }
    return getNewAppWebViewGuardPackages(context).contains(packageName);
  }

  public static void addNewAppWebViewGuardPackage(Context context, String packageName) {
    if (context == null || TextUtils.isEmpty(packageName)) {
      return;
    }
    Set<String> next = getNewAppWebViewGuardPackages(context);
    if (next.add(packageName)) {
      getPrefs(context).edit().putStringSet(KEY_NEW_APP_WEBVIEW_GUARD_PACKAGES, next).apply();
    }
  }

  public static void removeNewAppWebViewGuardPackage(Context context, String packageName) {
    if (context == null || TextUtils.isEmpty(packageName)) {
      return;
    }
    Set<String> next = getNewAppWebViewGuardPackages(context);
    if (next.remove(packageName)) {
      getPrefs(context).edit().putStringSet(KEY_NEW_APP_WEBVIEW_GUARD_PACKAGES, next).apply();
    }
  }

  public static List<AppInboxHelper.InboxEntry> getAppInboxEntries(
      Context context, boolean includeDismissed) {
    if (context == null) {
      return Collections.emptyList();
    }
    String raw = getPrefs(context).getString(KEY_APP_INBOX_JSON, "[]");
    return AppInboxHelper.getVisibleEntries(raw, includeDismissed);
  }

  public static int getUnreviewedAppInboxCount(Context context) {
    if (context == null) {
      return 0;
    }
    return AppInboxHelper.countUnreviewed(getPrefs(context).getString(KEY_APP_INBOX_JSON, "[]"));
  }

  public static int getDismissedAppInboxCount(Context context) {
    if (context == null) {
      return 0;
    }
    int total = AppInboxHelper.parseEntries(getPrefs(context).getString(KEY_APP_INBOX_JSON, "[]")).size();
    return Math.max(0, total - getUnreviewedAppInboxCount(context));
  }

  public static void upsertAppInboxEntry(
      Context context,
      String packageName,
      String status,
      String reason,
      boolean undismissOnEscalation) {
    if (context == null || TextUtils.isEmpty(packageName)) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    String updated =
        AppInboxHelper.upsertEntry(
            prefs.getString(KEY_APP_INBOX_JSON, "[]"),
            packageName,
            getAppLabel(context, packageName),
            status,
            reason,
            System.currentTimeMillis(),
            undismissOnEscalation);
    prefs.edit().putString(KEY_APP_INBOX_JSON, updated).apply();
  }

  public static void setAppInboxDismissed(Context context, String packageName, boolean dismissed) {
    if (context == null || TextUtils.isEmpty(packageName)) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    String updated =
        AppInboxHelper.setDismissed(
            prefs.getString(KEY_APP_INBOX_JSON, "[]"), packageName, dismissed);
    prefs.edit().putString(KEY_APP_INBOX_JSON, updated).apply();
  }

  public static void removeAppInboxEntry(Context context, String packageName) {
    if (context == null || TextUtils.isEmpty(packageName)) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    String updated =
        AppInboxHelper.removeEntry(prefs.getString(KEY_APP_INBOX_JSON, "[]"), packageName);
    prefs.edit().putString(KEY_APP_INBOX_JSON, updated).apply();
  }

  public static void recordAppInboxWebViewBlock(
      Context context, String packageName, String reason) {
    if (context == null || TextUtils.isEmpty(packageName)) {
      return;
    }
    long now = System.currentTimeMillis();
    String label = getAppLabel(context, packageName);
    SharedPreferences prefs = getPrefs(context);
    String updated =
        AppInboxHelper.recordWebViewHit(
            prefs.getString(KEY_APP_INBOX_JSON, "[]"), packageName, label, reason, now);
    prefs.edit().putString(KEY_APP_INBOX_JSON, updated).apply();

    Long lastNotify = sLastAppInboxWebViewNotifyMs.get(packageName);
    if (lastNotify == null || (now - lastNotify) >= APP_INBOX_WEBVIEW_NOTIFY_COOLDOWN_MS) {
      sLastAppInboxWebViewNotifyMs.put(packageName, now);
      notifyAppInboxEvent(
          context,
          APP_INBOX_WEBVIEW_NOTIFICATION_ID,
          "In-app browser blocked in " + label,
          "Native app stays open. Tap to review or allow in CoreDPC App Inbox.");
    }
  }

  public static boolean isStandaloneBrowserApp(Context context, String packageName) {
    if (TextUtils.isEmpty(packageName)) {
      return false;
    }
    if (isBrowserPackage(packageName)) {
      return true;
    }
    if (context == null) {
      return false;
    }
    if (getAllKnownUnmanagedBrowsers(context).contains(packageName)) {
      return true;
    }
    PackageManager pm = context.getPackageManager();
    if (pm == null) {
      return false;
    }
    int flags =
        Util.SDK_INT >= VERSION_CODES.N
            ? (PackageManager.MATCH_ALL | PackageManager.MATCH_UNINSTALLED_PACKAGES)
            : PackageManager.MATCH_DEFAULT_ONLY;
    try {
      Intent appBrowserIntent =
          new Intent(Intent.ACTION_MAIN)
              .addCategory(Intent.CATEGORY_APP_BROWSER)
              .setPackage(packageName);
      List<ResolveInfo> appMatches = pm.queryIntentActivities(appBrowserIntent, flags);
      if (appMatches != null && !appMatches.isEmpty()) {
        return true;
      }
    } catch (Exception ignored) {
    }
    try {
      Intent viewWebIntent =
          new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
              .addCategory(Intent.CATEGORY_BROWSABLE)
              .setPackage(packageName);
      List<ResolveInfo> webMatches = pm.queryIntentActivities(viewWebIntent, flags);
      if (webMatches != null && !webMatches.isEmpty()) {
        return true;
      }
    } catch (Exception ignored) {
    }
    return false;
  }

  @TargetApi(VERSION_CODES.N)
  public static String approveAppInboxPackageDirect(
      Context context, String packageName, boolean fullAccess) {
    if (context == null || TextUtils.isEmpty(packageName)) {
      return null;
    }
    if (!fullAccess) {
      // Allow native app functionality while keeping embedded/Custom-Tab browsers blocked.
      if (Util.SDK_INT >= VERSION_CODES.N
          && (Util.isDeviceOwner(context) || Util.isProfileOwner(context))) {
        DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
        ComponentName admin = DeviceAdminReceiver.getComponentName(context);
        if (dpm != null && admin != null) {
          try {
            if (dpm.isPackageSuspended(admin, packageName)) {
              String unsuspendResult = tryExplicitUnsuspendPackage(context, packageName, 0);
              if (unsuspendResult == null || !unsuspendResult.isEmpty()) {
                return unsuspendResult;
              }
            }
          } catch (Exception e) {
            Log.w(TAG, "Failed unsuspending for native-only inbox approval: " + packageName, e);
            return null;
          }
        }
      }
      removePackageFromApproved(context, packageName);
      addNewAppWebViewGuardPackage(context, packageName);
      upsertAppInboxEntry(
          context,
          packageName,
          AppInboxHelper.STATUS_IN_APP_BROWSER_BLOCKED,
          "Native app allowed; in-app browsers blocked",
          true);
      removePendingChange(context, ACTION_TYPE_ALLOW_INBOX_APP + ":" + packageName);
      return "";
    }

    // Full approval: unsuspend if suspended, clear webview guard, remove from App Inbox, approve.
    if (Util.SDK_INT >= VERSION_CODES.N
        && (Util.isDeviceOwner(context) || Util.isProfileOwner(context))) {
      DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
      ComponentName admin = DeviceAdminReceiver.getComponentName(context);
      if (dpm != null && admin != null) {
        try {
          if (dpm.isPackageSuspended(admin, packageName)) {
            String outcome = tryExplicitUnsuspendPackage(context, packageName, 0);
            if (outcome == null || !outcome.isEmpty()) {
              return outcome;
            }
          }
        } catch (Exception e) {
          Log.w(TAG, "Failed unsuspending during full inbox approval: " + packageName, e);
          return null;
        }
      }
    }
    removeNewAppWebViewGuardPackage(context, packageName);
    removeAppInboxEntry(context, packageName);
    markPackageApproved(context, packageName);
    removePendingChange(context, ACTION_TYPE_ALLOW_INBOX_APP + ":" + packageName);
    return "";
  }

  public static void snapshotCurrentPackagesAsApproved(Context context) {
    if (context == null) {
      return;
    }
    PackageManager pm = context.getPackageManager();
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    boolean canQuerySuspend =
        dpm != null
            && Util.SDK_INT >= VERSION_CODES.N
            && (Util.isDeviceOwner(context) || Util.isProfileOwner(context));
    List<ApplicationInfo> apps = pm.getInstalledApplications(0);
    Set<String> approved = new HashSet<>();
    for (ApplicationInfo info : apps) {
      boolean suspended = false;
      if (canQuerySuspend) {
        try {
          suspended = dpm.isPackageSuspended(admin, info.packageName);
        } catch (Exception e) {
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
  private static final long SELF_INITIATED_PKG_EVENT_TTL_NS = 15_000_000_000L;
  private static final ConcurrentHashMap<String, Long> sSelfInitiatedPkgEvents =
      new ConcurrentHashMap<>();

  public static void markSelfInitiatedPackageChange(String packageName) {
    if (packageName != null && !packageName.isEmpty()) {
      sSelfInitiatedPkgEvents.put(packageName, System.nanoTime());
    }
  }

  public static boolean isSelfInitiatedPackageChangeRecent(String packageName) {
    if (packageName == null || packageName.isEmpty()) {
      return false;
    }
    Long ts = sSelfInitiatedPkgEvents.get(packageName);
    if (ts == null) {
      return false;
    }
    if ((System.nanoTime() - ts) <= SELF_INITIATED_PKG_EVENT_TTL_NS) {
      return true;
    }
    sSelfInitiatedPkgEvents.remove(packageName, ts);
    return false;
  }

  private static boolean isPackageInstalledEvenIfHidden(
      Context context,
      PackageManager pm,
      DevicePolicyManager dpm,
      ComponentName admin,
      String pkg) {
    try {
      pm.getApplicationInfo(pkg, 0);
      return true;
    } catch (PackageManager.NameNotFoundException e) {
      if (Util.SDK_INT >= VERSION_CODES.N
          && dpm != null
          && admin != null
          && (Util.isDeviceOwner(context) || Util.isProfileOwner(context))) {
        try {
          pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES);
          return dpm.isApplicationHidden(admin, pkg);
        } catch (Exception ignored) {
        }
      }
      return false;
    }
  }

  @TargetApi(VERSION_CODES.LOLLIPOP)
  private static boolean setApplicationHiddenIdempotent(
      DevicePolicyManager dpm, ComponentName admin, String pkg, boolean hidden) {
    if (dpm == null || admin == null || TextUtils.isEmpty(pkg)) {
      return false;
    }
    boolean currentlyHidden = false;
    try {
      currentlyHidden = dpm.isApplicationHidden(admin, pkg);
    } catch (Exception ignored) {
    }
    if (currentlyHidden == hidden) {
      return true;
    }
    markSelfInitiatedPackageChange(pkg);
    return dpm.setApplicationHidden(admin, pkg, hidden);
  }

  public static void onNewPackageInstalled(Context context, String packageName) {
    if (Util.SDK_INT < VERSION_CODES.N || TextUtils.isEmpty(packageName)) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    // Never treat unhiding/re-hiding triggered by CoreDPC itself as a fresh app install.
    if (isSelfInitiatedPackageChangeRecent(packageName)) {
      return;
    }
    // Re-apply browser & Smart WebView policies so the new package also receives WebView rules
    applyBrowserAndWebViewPolicies(context);
    reconcileUnmanagedBrowsers(context);
    reconcileExclusiveBrowserMode(context);

    int installMode = getInstallMode(context);
    if (installMode != INSTALL_MODE_SMART && installMode != INSTALL_MODE_SMART_BROWSERS_ONLY) {
      return;
    }
    if (isExemptSystemPackage(context, packageName)) {
      markPackageApproved(context, packageName);
      return;
    }

    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (dpm == null || admin == null) {
      return;
    }
    if (installMode == INSTALL_MODE_SMART_BROWSERS_ONLY) {
      if (isStandaloneBrowserApp(context, packageName)) {
        try {
          String[] failed = dpm.setPackagesSuspended(admin, new String[] {packageName}, true);
          if (failed == null || failed.length == 0) {
            Log.i(TAG, "Smart Browser Guard suspended newly installed browser: " + packageName);
            upsertAppInboxEntry(
                context,
                packageName,
                AppInboxHelper.STATUS_NEW_BROWSER_BLOCKED,
                "Newly installed standalone browser blocked",
                true);
            notifySmartSuspended(context, packageName);
          }
        } catch (Exception e) {
          Log.w(TAG, "Smart Browser Guard failed suspending browser: " + packageName, e);
        }
      } else {
        addNewAppWebViewGuardPackage(context, packageName);
        upsertAppInboxEntry(
            context,
            packageName,
            AppInboxHelper.STATUS_IN_APP_BROWSER_BLOCKED,
            "Native app allowed; in-app browsers blocked",
            true);
        notifyAppInboxEvent(
            context,
            SMART_SUSPEND_NOTIFICATION_ID,
            "New App Added: In-App Browser Guarded",
            getAppLabel(context, packageName)
                + " stays usable natively while embedded/Custom Tab browsers are blocked. Tap to review in App Inbox.");
      }
      return;
    }
    try {
      String[] failed = dpm.setPackagesSuspended(admin, new String[] {packageName}, true);
      if (failed == null || failed.length == 0) {
        Log.i(TAG, "Smart Mode auto-suspended newly installed package: " + packageName);
        upsertAppInboxEntry(
            context,
            packageName,
            AppInboxHelper.STATUS_NEW_APP_SUSPENDED,
            "Newly installed app suspended until approved",
            true);
        notifySmartSuspended(context, packageName);
      }
    } catch (Exception e) {
      Log.w(TAG, "Smart Mode failed suspending newly installed package: " + packageName, e);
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
    if (isMigratedDormantLegacy(context)) {
      return;
    }

    enforceDpcSelfProtection(context);
    enforceAutoDateTimeLockIfGuarded(context);
    reconcileExpiredLeases(context);
    getPendingChanges(context);
    reconcileScheduledWindow(context);
    reconcilePanicLock(context);
    reconcileUnmanagedBrowsers(context);
    reconcileExclusiveBrowserMode(context);
    reconcileDailyQuotas(context);
    reconcileAccessibilityTamperGuard(context);
    reconcilePrivateDns(context);
    AccountabilityAlertManager.flushPendingAlertsAsync(context);
    checkAndNotifyZeroDelay(context);
    ensureManualSuspendedMigrated(context);

    int installMode = getInstallMode(context);
    if (installMode != INSTALL_MODE_SMART && installMode != INSTALL_MODE_SMART_BROWSERS_ONLY) {
      return;
    }

    SharedPreferences prefs = getPrefs(context);
    if (!prefs.contains(KEY_APPROVED_PACKAGES)) {
      snapshotCurrentPackagesAsApproved(context);
      return;
    }

    Set<String> approved = prefs.getStringSet(KEY_APPROVED_PACKAGES, Collections.emptySet());
    Set<String> webViewGuarded = getNewAppWebViewGuardPackages(context);
    PackageManager pm = context.getPackageManager();
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (dpm == null || admin == null) {
      return;
    }

    List<ResolveInfo> launcherApps = getLauncherApps(pm);
    for (ResolveInfo res : launcherApps) {
      if (res.activityInfo == null || TextUtils.isEmpty(res.activityInfo.packageName)) {
        continue;
      }
      String pkg = res.activityInfo.packageName;
      if (approved.contains(pkg) || isExemptSystemPackage(context, pkg)) {
        continue;
      }
      if (installMode == INSTALL_MODE_SMART_BROWSERS_ONLY) {
        if (isStandaloneBrowserApp(context, pkg)) {
          try {
            if (!dpm.isPackageSuspended(admin, pkg)) {
              String[] failed = dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
              if (failed == null || failed.length == 0) {
                Log.i(TAG, "Smart Browser Guard reconciliation suspended browser: " + pkg);
                upsertAppInboxEntry(
                    context,
                    pkg,
                    AppInboxHelper.STATUS_NEW_BROWSER_BLOCKED,
                    "Newly installed standalone browser blocked",
                    true);
                notifySmartSuspended(context, pkg);
              }
            }
          } catch (Exception e) {
            Log.d(TAG, "isPackageSuspended check failed for " + pkg + ": " + e.getMessage());
          }
        } else if (!webViewGuarded.contains(pkg)) {
          addNewAppWebViewGuardPackage(context, pkg);
          upsertAppInboxEntry(
              context,
              pkg,
              AppInboxHelper.STATUS_IN_APP_BROWSER_BLOCKED,
              "Native app allowed; in-app browsers blocked",
              false);
        }
        continue;
      }
      if (webViewGuarded.contains(pkg)) {
        continue;
      }
      try {
        if (!dpm.isPackageSuspended(admin, pkg)) {
          String[] failed = dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
          if (failed == null || failed.length == 0) {
            Log.i(TAG, "Smart Mode reconciliation suspended unapproved package: " + pkg);
            upsertAppInboxEntry(
                context,
                pkg,
                AppInboxHelper.STATUS_NEW_APP_SUSPENDED,
                "Newly installed app suspended until approved",
                true);
            notifySmartSuspended(context, pkg);
          }
        }
      } catch (Exception e) {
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
    if (context == null || TextUtils.isEmpty(packageName)) {
      return;
    }
    if (leaseMinutes <= 0) {
      synchronized (LEASES_LOCK) {
        SharedPreferences prefs = getPrefs(context);
        try {
          JSONObject leases = new JSONObject(prefs.getString(KEY_ACTIVE_LEASES_JSON, "{}"));
          if (leases.has(packageName)) {
            leases.remove(packageName);
            prefs.edit().putString(KEY_ACTIVE_LEASES_JSON, leases.toString()).commit();
          }
        } catch (JSONException e) {
          Log.w(TAG, "Failed reading leases JSON during lease removal for " + packageName, e);
        }
      }
      removeMonotonicAnchor(context, "lease:" + packageName);
      return;
    }
    long durationMillis = TimeUnit.MINUTES.toMillis(leaseMinutes);
    long expiresAt = System.currentTimeMillis() + durationMillis;
    synchronized (LEASES_LOCK) {
      SharedPreferences prefs = getPrefs(context);
      try {
        JSONObject leases = new JSONObject(prefs.getString(KEY_ACTIVE_LEASES_JSON, "{}"));
        leases.put(packageName, expiresAt);
        prefs.edit().putString(KEY_ACTIVE_LEASES_JSON, leases.toString()).commit();
      } catch (JSONException e) {
        Log.e(TAG, "Failed to record app lease", e);
        return;
      }
    }
    recordMonotonicAnchor(context, "lease:" + packageName, durationMillis);
    enforceAutoDateTimeLockIfGuarded(context);
    scheduleNextExactReconcileAlarm(context);
  }

  public static void recordAppLeaseIfConfigured(Context context, String packageName) {
    recordAppLease(context, packageName, getUnlockLeaseMinutes(context));
  }

  /**
   * Returns the name of the first active rule/owner requiring {@code pkg} to stay suspended, or
   * {@code null} if nothing currently requires its suspension.
   */
  static String getFirstSuspensionReason(
      String pkg,
      boolean isManualSuspended,
      boolean isSmartModeUnapproved,
      Set<String> suspendedBySchedule,
      Set<String> suspendedByQuota,
      Set<String> suspendedByPanic,
      Set<String> suspendedByUnmanaged,
      Set<String> suspendedByExclusive,
      Set<String> suspendedByTamper) {
    if (pkg == null) {
      return null;
    }
    if (isManualSuspended) {
      return "Manual Suspension";
    }
    if (isSmartModeUnapproved) {
      return "Smart Install Mode";
    }
    if (suspendedBySchedule != null && suspendedBySchedule.contains(pkg)) {
      return "Active Schedule";
    }
    if (suspendedByQuota != null && suspendedByQuota.contains(pkg)) {
      return "Daily Quota";
    }
    if (suspendedByPanic != null && suspendedByPanic.contains(pkg)) {
      return "Panic Lock";
    }
    if (suspendedByUnmanaged != null && suspendedByUnmanaged.contains(pkg)) {
      return "Unmanaged Browser Lock";
    }
    if (suspendedByExclusive != null && suspendedByExclusive.contains(pkg)) {
      return "Exclusive Browser Mode";
    }
    if (suspendedByTamper != null && suspendedByTamper.contains(pkg)) {
      return "Accessibility Tamper Guard";
    }
    return null;
  }

  static boolean shouldPackageRemainSuspended(
      String pkg,
      boolean isManualSuspended,
      boolean isSmartModeUnapproved,
      Set<String> suspendedBySchedule,
      Set<String> suspendedByQuota,
      Set<String> suspendedByPanic,
      Set<String> suspendedByUnmanaged,
      Set<String> suspendedByExclusive,
      Set<String> suspendedByTamper) {
    return getFirstSuspensionReason(
            pkg,
            isManualSuspended,
            isSmartModeUnapproved,
            suspendedBySchedule,
            suspendedByQuota,
            suspendedByPanic,
            suspendedByUnmanaged,
            suspendedByExclusive,
            suspendedByTamper)
        != null;
  }

  @TargetApi(VERSION_CODES.N)
  private static void ensureManualSuspendedMigrated(Context context) {
    if (Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    if (prefs.contains(KEY_MANUALLY_SUSPENDED_PACKAGES)) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    Set<String> ruleOwned = new HashSet<>();
    ruleOwned.addAll(prefs.getStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, Collections.emptySet()));
    ruleOwned.addAll(prefs.getStringSet(KEY_QUOTA_SUSPENDED_TODAY, Collections.emptySet()));
    ruleOwned.addAll(prefs.getStringSet(KEY_PANIC_CURRENTLY_SUSPENDED, Collections.emptySet()));
    ruleOwned.addAll(prefs.getStringSet(KEY_UNMANAGED_CURRENTLY_SUSPENDED, Collections.emptySet()));
    ruleOwned.addAll(prefs.getStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, Collections.emptySet()));
    ruleOwned.addAll(
        prefs.getStringSet(KEY_ACCESSIBILITY_TAMPER_SUSPENDED, Collections.emptySet()));

    boolean smartMode = getInstallMode(context) == INSTALL_MODE_SMART;
    boolean hasApproved = prefs.contains(KEY_APPROVED_PACKAGES);
    Set<String> approved =
        hasApproved
            ? prefs.getStringSet(KEY_APPROVED_PACKAGES, Collections.emptySet())
            : Collections.emptySet();

    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    PackageManager pm = context.getPackageManager();
    Set<String> manual = new HashSet<>();
    for (android.content.pm.ApplicationInfo info : pm.getInstalledApplications(0)) {
      String pkg = info.packageName;
      if (ruleOwned.contains(pkg) || isExemptSystemPackage(context, pkg)) {
        continue;
      }
      if (smartMode && hasApproved && !approved.contains(pkg)) {
        continue;
      }
      try {
        if (dpm.isPackageSuspended(admin, pkg)) {
          manual.add(pkg);
        }
      } catch (PackageManager.NameNotFoundException | IllegalArgumentException ignored) {
      }
    }
    prefs.edit().putStringSet(KEY_MANUALLY_SUSPENDED_PACKAGES, manual).apply();
  }

  public static void setPackageManuallySuspended(
      Context context, String packageName, boolean suspended) {
    if (TextUtils.isEmpty(packageName)) {
      return;
    }
    ensureManualSuspendedMigrated(context);
    SharedPreferences prefs = getPrefs(context);
    Set<String> manual =
        new HashSet<>(
            prefs.getStringSet(KEY_MANUALLY_SUSPENDED_PACKAGES, Collections.emptySet()));
    if (suspended) {
      manual.add(packageName);
    } else {
      manual.remove(packageName);
    }
    prefs.edit().putStringSet(KEY_MANUALLY_SUSPENDED_PACKAGES, manual).apply();
  }

  /**
   * Returns a human-readable blocking reason if any active rule or manual suspension still requires
   * {@code packageName} to stay suspended, or {@code null} if safe to unsuspend.
   */
  public static String getActiveSuspensionHoldReason(Context context, String packageName) {
    if (TextUtils.isEmpty(packageName)) {
      return null;
    }
    ensureManualSuspendedMigrated(context);
    SharedPreferences prefs = getPrefs(context);
    Set<String> manual =
        prefs.getStringSet(KEY_MANUALLY_SUSPENDED_PACKAGES, Collections.emptySet());
    boolean isManual = manual.contains(packageName);
    boolean isSmartUnapproved =
        getInstallMode(context) == INSTALL_MODE_SMART
            && !isExemptSystemPackage(context, packageName)
            && prefs.contains(KEY_APPROVED_PACKAGES)
            && !prefs.getStringSet(KEY_APPROVED_PACKAGES, Collections.emptySet())
                .contains(packageName);
    return getFirstSuspensionReason(
        packageName,
        isManual,
        isSmartUnapproved,
        prefs.getStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, Collections.emptySet()),
        prefs.getStringSet(KEY_QUOTA_SUSPENDED_TODAY, Collections.emptySet()),
        prefs.getStringSet(KEY_PANIC_CURRENTLY_SUSPENDED, Collections.emptySet()),
        prefs.getStringSet(KEY_UNMANAGED_CURRENTLY_SUSPENDED, Collections.emptySet()),
        prefs.getStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, Collections.emptySet()),
        prefs.getStringSet(KEY_ACCESSIBILITY_TAMPER_SUSPENDED, Collections.emptySet()));
  }

  @TargetApi(VERSION_CODES.N)
  public static void unsuspendPackagesIfUnheld(Context context, Collection<String> packages) {
    if (Util.SDK_INT < VERSION_CODES.N || packages == null || packages.isEmpty()) {
      return;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    for (String pkg : packages) {
      String holdReason = getActiveSuspensionHoldReason(context, pkg);
      if (holdReason != null) {
        Log.i(TAG, "Retaining suspension on " + pkg + " due to active " + holdReason);
        continue;
      }
      try {
        dpm.setPackagesSuspended(admin, new String[] {pkg}, false);
      } catch (Exception e) {
        Log.w(TAG, "Failed unsuspending " + pkg, e);
      }
    }
  }

  /**
   * Explicitly releases manual/Smart-Mode hold on {@code packageName} and unsuspends it unless an
   * active policy rule still locks it. Returns {@code ""} if unsuspended, a non-empty hold reason
   * if still locked by another rule, or {@code null} if {@link DevicePolicyManager} rejected it.
   */
  @TargetApi(VERSION_CODES.N)
  public static String tryExplicitUnsuspendPackage(
      Context context, String packageName, int leaseMinutes) {
    if (context == null || Util.SDK_INT < VERSION_CODES.N || TextUtils.isEmpty(packageName)) {
      return null;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return null;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (dpm == null || admin == null) {
      return null;
    }

    // Check non-manual/non-smart active holds (Schedule, Quota, Panic, Unmanaged, Exclusive, Tamper)
    // BEFORE mutating manual suspension, approved packages, or active lease state.
    SharedPreferences prefs = getPrefs(context);
    String nonManualHoldReason =
        getFirstSuspensionReason(
            packageName,
            false,
            false,
            prefs.getStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, Collections.emptySet()),
            prefs.getStringSet(KEY_QUOTA_SUSPENDED_TODAY, Collections.emptySet()),
            prefs.getStringSet(KEY_PANIC_CURRENTLY_SUSPENDED, Collections.emptySet()),
            prefs.getStringSet(KEY_UNMANAGED_CURRENTLY_SUSPENDED, Collections.emptySet()),
            prefs.getStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, Collections.emptySet()),
            prefs.getStringSet(KEY_ACCESSIBILITY_TAMPER_SUSPENDED, Collections.emptySet()));
    if (nonManualHoldReason != null) {
      Log.i(TAG, "Refusing unsuspend for " + packageName + ", held by " + nonManualHoldReason);
      return nonManualHoldReason;
    }

    try {
      String[] failed = dpm.setPackagesSuspended(admin, new String[] {packageName}, false);
      if (failed == null || failed.length == 0) {
        setPackageManuallySuspended(context, packageName, false);
        markPackageApproved(context, packageName);
        if (leaseMinutes == 0) {
          removeNewAppWebViewGuardPackage(context, packageName);
          removeAppInboxEntry(context, packageName);
        }
        recordAppLease(context, packageName, leaseMinutes);
        return "";
      }
      return null;
    } catch (Exception e) {
      Log.w(TAG, "Failed explicit unsuspend for " + packageName, e);
      return null;
    }
  }

  @TargetApi(VERSION_CODES.N)
  public static void reconcileExpiredLeases(Context context) {
    if (context == null || Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (dpm == null || admin == null) {
      return;
    }
    synchronized (LEASES_LOCK) {
      SharedPreferences prefs = getPrefs(context);
      String raw = prefs.getString(KEY_ACTIVE_LEASES_JSON, "{}");
      try {
        JSONObject leases = new JSONObject(raw);
        if (leases.length() == 0) {
          return;
        }
        long now = System.currentTimeMillis();
        List<String> expiredKeys = new ArrayList<>();

        Iterator<String> keys = leases.keys();
        while (keys.hasNext()) {
          String pkg = keys.next();
          long expiresAt = leases.optLong(pkg, 0L);
          if (now >= expiresAt && hasMonotonicDurationElapsed(context, "lease:" + pkg)) {
            boolean suspendedOrGone = false;
            try {
              String[] failed = dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
              suspendedOrGone = (failed == null || failed.length == 0);
            } catch (Exception e) {
              Log.w(TAG, "Failed re-suspending expired lease package: " + pkg, e);
              try {
                context.getPackageManager().getPackageInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES);
              } catch (PackageManager.NameNotFoundException nnf) {
                suspendedOrGone = true;
              } catch (Exception ignored) {
              }
            }
            if (suspendedOrGone) {
              removePackageFromApproved(context, pkg);
              if (getInstallMode(context) != INSTALL_MODE_SMART) {
                setPackageManuallySuspended(context, pkg, true);
              }
              expiredKeys.add(pkg);
              Log.i(TAG, "Temporary unlock lease expired; re-suspended: " + pkg);
            }
          }
        }
        if (!expiredKeys.isEmpty()) {
          for (String k : expiredKeys) {
            leases.remove(k);
            removeMonotonicAnchor(context, "lease:" + k);
          }
          prefs.edit().putString(KEY_ACTIVE_LEASES_JSON, leases.toString()).commit();
        }
      } catch (JSONException e) {
        Log.e(TAG, "Failed to reconcile expired leases", e);
      }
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
    Set<String> safePackages = packages != null ? new HashSet<>(packages) : Collections.emptySet();
    Set<String> prev = getScheduledPackages(context);
    getPrefs(context).edit().putStringSet(KEY_SCHEDULE_PACKAGES, new HashSet<>(safePackages)).apply();
    removePendingChange(context, ACTION_TYPE_SET_SCHEDULE_PACKAGES);

    // If any packages were removed while suspended by schedule, unsuspend them unless held by another rule
    if (Util.SDK_INT >= VERSION_CODES.N) {
      SharedPreferences prefs = getPrefs(context);
      Set<String> suspendedBySchedule =
          new HashSet<>(
              prefs.getStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, Collections.emptySet()));
      List<String> candidatesToUnsuspend = new ArrayList<>();
      for (String removedPkg : prev) {
        if (!safePackages.contains(removedPkg) && suspendedBySchedule.remove(removedPkg)) {
          candidatesToUnsuspend.add(removedPkg);
        }
      }
      prefs.edit().putStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, suspendedBySchedule).apply();
      unsuspendPackagesIfUnheld(context, candidatesToUnsuspend);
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
    if (context == null || Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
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
    if (dpm == null || admin == null) {
      return;
    }
    Set<String> suspendedBySchedule =
        new HashSet<>(
            prefs.getStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, Collections.emptySet()));

    // Suspend packages in any currently active schedule window first, claim ownership only when suspended
    for (String pkg : activeScheduledPkgs) {
      try {
        if (dpm.isPackageSuspended(admin, pkg)) {
          suspendedBySchedule.add(pkg);
        } else {
          String[] failed = dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
          if (failed == null || failed.length == 0) {
            suspendedBySchedule.add(pkg);
          }
        }
      } catch (Exception e) {
        Log.w(TAG, "Failed suspending scheduled pkg: " + pkg, e);
      }
    }

    // Release packages no longer in any active window, persisting before checking other owners
    Set<String> toUnsuspend = new HashSet<>(suspendedBySchedule);
    toUnsuspend.removeAll(activeScheduledPkgs);
    suspendedBySchedule.removeAll(toUnsuspend);
    prefs.edit().putStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, suspendedBySchedule).apply();
    unsuspendPackagesIfUnheld(context, toUnsuspend);
  }

  // --- Browser & WebView Enterprise Hardening ---

  public static boolean isBrowserIncognitoDisabled(Context context) {
    return getPrefs(context).getBoolean(KEY_BROWSER_DISABLE_INCOGNITO, false);
  }

  static boolean isBrowserSafeSearchForced(SharedPreferences prefs) {
    return prefs != null && prefs.getBoolean(KEY_BROWSER_SAFE_SEARCH, false);
  }

  public static boolean isBrowserSafeSearchForced(Context context) {
    return isBrowserSafeSearchForced(getPrefs(context));
  }

  public static boolean isBrowserHistoryLocked(Context context) {
    return getPrefs(context).getBoolean(KEY_BROWSER_LOCK_HISTORY, false);
  }

  public static String getBrowserUrlBlocklistRaw(Context context) {
    return getPrefs(context).getString(KEY_BROWSER_URL_BLOCKLIST, "");
  }

  public static List<String> getBrowserUrlBlocklist(Context context) {
    List<String> cached = sCachedBrowserUrlBlocklist;
    if (cached != null) {
      return cached;
    }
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
    List<String> immutable = Collections.unmodifiableList(list);
    sCachedBrowserUrlBlocklist = immutable;
    return immutable;
  }

  public static String getCascadeBlockedSitesRaw(Context context) {
    return getPrefs(context).getString(KEY_CASCADE_BLOCKED_SITES, "");
  }

  public static List<String> getCascadeBlockedSites(Context context) {
    List<String> cached = sCachedCascadeBlockedSites;
    if (cached != null) {
      return cached;
    }
    String raw = getCascadeBlockedSitesRaw(context);
    List<String> list = new ArrayList<>();
    if (!TextUtils.isEmpty(raw)) {
      for (String part : raw.split("[,\\n\\r]+")) {
        String trimmed = part.trim();
        // Standalone '*' is Allowlist-Only Web Mode and must stay in direct browser_url_blocklist.
        if (!trimmed.isEmpty() && !"*".equals(trimmed)) {
          list.add(trimmed);
        }
      }
    }
    List<String> immutable = Collections.unmodifiableList(list);
    sCachedCascadeBlockedSites = immutable;
    return immutable;
  }

  static List<String> mergeCustomBlockedUrlLists(
      List<String> directUrls, List<String> cascadeUrls) {
    List<String> merged = new ArrayList<>();
    Set<String> seenLower = new HashSet<>();
    if (cascadeUrls != null) {
      for (String entry : cascadeUrls) {
        if (entry == null) {
          continue;
        }
        String trimmed = entry.trim();
        if (!trimmed.isEmpty() && !"*".equals(trimmed)) {
          if (seenLower.add(trimmed.toLowerCase(Locale.ROOT))) {
            merged.add(trimmed);
          }
        }
      }
    }
    if (directUrls != null) {
      for (String entry : directUrls) {
        if (entry == null) {
          continue;
        }
        String trimmed = entry.trim();
        if (!trimmed.isEmpty()) {
          if (seenLower.add(trimmed.toLowerCase(Locale.ROOT))) {
            merged.add(trimmed);
          }
        }
      }
    }
    return merged;
  }

  public static List<String> getEffectiveCustomBlockedUrls(Context context) {
    return mergeCustomBlockedUrlLists(
        getBrowserUrlBlocklist(context), getCascadeBlockedSites(context));
  }

  static boolean isCascadeBlockedSitesTightening(
      Set<String> currentCascadeLower, Set<String> newCascadeLower) {
    if (currentCascadeLower == null || currentCascadeLower.isEmpty()) {
      return true;
    }
    if (newCascadeLower == null) {
      return false;
    }
    return newCascadeLower.containsAll(currentCascadeLower);
  }

  static boolean isDirectUrlBlocklistTightening(
      Set<String> currentDirectLower, Set<String> newDirectLower, Set<String> newCascadeLower) {
    if (currentDirectLower == null || currentDirectLower.isEmpty()) {
      return true;
    }
    Set<String> union = new HashSet<>();
    if (newDirectLower != null) {
      union.addAll(newDirectLower);
    }
    if (newCascadeLower != null) {
      union.addAll(newCascadeLower);
    }
    return union.containsAll(currentDirectLower);
  }

  public static boolean isSmartWebViewEnforcementEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_SMART_WEBVIEW_ENFORCEMENT, false);
  }

  public static boolean isBlockInAppBrowsersEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_BLOCK_IN_APP_BROWSERS, false);
  }

  static boolean isLockDefaultBrowserEnabled(SharedPreferences prefs) {
    return prefs.getBoolean(KEY_LOCK_DEFAULT_BROWSER, false)
        || prefs.getBoolean(KEY_EXCLUSIVE_BROWSER_MODE, false);
  }

  public static boolean isLockDefaultBrowserEnabled(Context context) {
    return isLockDefaultBrowserEnabled(getPrefs(context));
  }

  public static void setBrowserPolicyBooleanDirect(
      Context context, String policyKey, boolean enabled) {
    SharedPreferences.Editor ed = getPrefs(context).edit().putBoolean(policyKey, enabled);
    if (KEY_LOCK_DEFAULT_BROWSER.equals(policyKey) && !enabled) {
      // Turning off Lock Default Browser cleanly exits Exclusive Browser Mode & unhides browsers.
      ed.putBoolean(KEY_EXCLUSIVE_BROWSER_MODE, false);
    }
    ed.apply();
    removePendingChange(context, ACTION_TYPE_SET_BROWSER_POLICY + ":" + policyKey);
    if (KEY_LOCK_DEFAULT_BROWSER.equals(policyKey)) {
      if (!enabled) {
        removePendingChange(context, ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE);
      }
      updatePersistentDefaultBrowserLock(context, enabled);
    } else {
      applyBrowserAndWebViewPolicies(context);
    }
  }

  public static void setBrowserUrlBlocklistDirect(Context context, String rawList) {
    String clean = rawList != null ? rawList.trim() : "";
    getPrefs(context).edit().putString(KEY_BROWSER_URL_BLOCKLIST, clean).apply();
    sCachedBrowserUrlBlocklist = null;
    removePendingChange(context, ACTION_TYPE_SET_URL_BLOCKLIST);
    applyBrowserAndWebViewPolicies(context);
  }

  public static void setCascadeBlockedSitesDirect(Context context, String rawList) {
    StringBuilder cleanSb = new StringBuilder();
    if (rawList != null) {
      for (String part : rawList.split("[,\\n\\r]+")) {
        String trimmed = part.trim();
        if (!trimmed.isEmpty() && !"*".equals(trimmed)) {
          if (cleanSb.length() > 0) {
            cleanSb.append('\n');
          }
          cleanSb.append(trimmed);
        }
      }
    }
    getPrefs(context).edit().putString(KEY_CASCADE_BLOCKED_SITES, cleanSb.toString()).apply();
    sCachedCascadeBlockedSites = null;
    removePendingChange(context, ACTION_TYPE_SET_CASCADE_BLOCKED_SITES);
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
    if (context == null) {
      return VPN_GUARD_MODE_OFF;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (dpm != null
        && admin != null
        && (Util.isDeviceOwner(context) || Util.isProfileOwner(context))) {
      try {
        String alwaysOn = dpm.getAlwaysOnVpnPackage(admin);
        if (!TextUtils.isEmpty(alwaysOn)) {
          return VPN_GUARD_MODE_ALWAYS_ON;
        }
      } catch (Exception e) {
        Log.d(TAG, "getAlwaysOnVpnPackage call failed: " + e.getMessage());
      }
      try {
        Bundle restrictions = dpm.getUserRestrictions(admin);
        if (restrictions != null && restrictions.getBoolean(UserManager.DISALLOW_CONFIG_VPN, false)) {
          return VPN_GUARD_MODE_BLOCK_ALL;
        }
      } catch (Exception e) {
        Log.d(TAG, "getUserRestrictions call failed for VPN guard: " + e.getMessage());
      }
    }
    return getPrefs(context).getString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_OFF);
  }

  public static String getAlwaysOnVpnPackage(Context context) {
    if (context == null) {
      return null;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (dpm != null
        && admin != null
        && (Util.isDeviceOwner(context) || Util.isProfileOwner(context))) {
      try {
        String alwaysOn = dpm.getAlwaysOnVpnPackage(admin);
        if (!TextUtils.isEmpty(alwaysOn)) {
          return alwaysOn;
        }
      } catch (Exception e) {
        Log.d(TAG, "getAlwaysOnVpnPackage query failed: " + e.getMessage());
      }
    }
    return getPrefs(context).getString(KEY_ALWAYS_ON_VPN_PACKAGE, null);
  }

  public static void setVpnGuardDirect(Context context, String mode, String targetPkg) {
    if (context == null) {
      return;
    }
    if (VPN_GUARD_MODE_ALWAYS_ON.equals(mode) && TextUtils.isEmpty(targetPkg)) {
      Log.w(TAG, "Rejected VPN_GUARD_MODE_ALWAYS_ON with empty targetPkg");
      return;
    }
    removePendingChange(context, ACTION_TYPE_SET_VPN_GUARD);
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    boolean isOwner =
        dpm != null && admin != null && (Util.isDeviceOwner(context) || Util.isProfileOwner(context));
    if (VPN_GUARD_MODE_ALWAYS_ON.equals(mode)) {
      boolean alwaysOnApplied = false;
      if (isOwner) {
        try {
          dpm.setAlwaysOnVpnPackage(admin, targetPkg, /* lockdownEnabled */ true);
          alwaysOnApplied = true;
        } catch (Exception e) {
          Log.e(TAG, "Error setting always on vpn package " + targetPkg, e);
        }
        try {
          dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_VPN);
        } catch (Exception e) {
          Log.e(TAG, "Error adding DISALLOW_CONFIG_VPN", e);
        }
      }
      if (alwaysOnApplied) {
        getPrefs(context)
            .edit()
            .putString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_ALWAYS_ON)
            .putString(KEY_ALWAYS_ON_VPN_PACKAGE, targetPkg)
            .apply();
      } else {
        // Fall back to block-all mode if setAlwaysOnVpnPackage failed so VPN Guard never silently disables.
        getPrefs(context)
            .edit()
            .putString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_BLOCK_ALL)
            .remove(KEY_ALWAYS_ON_VPN_PACKAGE)
            .apply();
      }
    } else if (VPN_GUARD_MODE_BLOCK_ALL.equals(mode)) {
      if (isOwner) {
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
      }
      getPrefs(context)
          .edit()
          .putString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_BLOCK_ALL)
          .remove(KEY_ALWAYS_ON_VPN_PACKAGE)
          .apply();
    } else {
      if (isOwner) {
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
      }
      getPrefs(context)
          .edit()
          .putString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_OFF)
          .remove(KEY_ALWAYS_ON_VPN_PACKAGE)
          .apply();
    }
  }

  public static void requestSetVpnGuard(Context context, String mode, String targetPkg) {
    if (VPN_GUARD_MODE_ALWAYS_ON.equals(mode) && TextUtils.isEmpty(targetPkg)) {
      Log.w(TAG, "Rejected requestSetVpnGuard(ALWAYS_ON) with empty targetPkg");
      return;
    }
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
    String migrated = BrowserExtensionHelper.migrateLegacyExtensionRaw(raw);
    if (!migrated.equals(raw)) {
      getPrefs(context).edit().putString(KEY_CUSTOM_BROWSER_EXTENSIONS, migrated).apply();
    }
    return migrated;
  }

  public static void setCustomBrowserExtensionsDirect(Context context, String raw) {
    getPrefs(context)
        .edit()
        .putString(KEY_CUSTOM_BROWSER_EXTENSIONS, raw != null ? raw.trim() : "")
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_BROWSER_EXTENSIONS);
    applyBrowserAndWebViewPolicies(context);
  }

  /** Normalizes a raw extension list into a lowercase set of trimmed entries for diff checks. */
  public static Set<String> parseExtensionLineSet(String raw) {
    Set<String> set = new HashSet<>();
    if (raw == null) {
      return set;
    }
    for (String part : raw.split("[\n,]")) {
      String trimmed = part.trim().toLowerCase(Locale.US);
      if (!trimmed.isEmpty()) {
        set.add(trimmed);
      }
    }
    return set;
  }

  /**
   * Returns true if {@code newRaw} removes or alters any entry present in {@code currentRaw},
   * preventing cooldown bypasses via length-padding or replacement.
   */
  public static boolean areExtensionListsLoosened(String currentRaw, String newRaw) {
    Set<String> currentSet = parseExtensionLineSet(currentRaw);
    if (currentSet.isEmpty()) {
      return false;
    }
    Set<String> newSet = parseExtensionLineSet(newRaw);
    return !newSet.containsAll(currentSet);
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
    for (String item : enabledServices.split(":")) {
      String trimmed = item.trim();
      if (trimmed.equals(expected) || trimmed.equals(expectedShort)) {
        return true;
      }
    }
    return false;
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
    String clean = rawKeywords != null ? rawKeywords.trim() : "";
    getPrefs(context).edit().putString(KEY_BLOCKED_KEYWORDS, clean).apply();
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
    String clean = rawWhitelist != null ? rawWhitelist.trim() : "";
    getPrefs(context).edit().putString(KEY_TELEGRAM_WHITELIST, clean).apply();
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
    synchronized (PACK_LOCK) {
      sLastBuiltinPackConfigSignature = null;
    }
    removePendingChange(context, ACTION_TYPE_SET_PACK_SUB_CATEGORIES);
    applyBrowserAndWebViewPolicies(context);
  }

  public static String getBuiltinPackExceptionsRaw(Context context) {
    return getPrefs(context).getString(KEY_BUILTIN_PACK_EXCEPTIONS, "");
  }

  public static List<String> getBuiltinPackExceptionsPreservingCase(Context context) {
    String raw = getBuiltinPackExceptionsRaw(context);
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
    String clean = rawExceptions != null ? rawExceptions.trim() : "";
    getPrefs(context).edit().putString(KEY_BUILTIN_PACK_EXCEPTIONS, clean).apply();
    synchronized (PACK_LOCK) {
      sLastBuiltinPackConfigSignature = null;
    }
    removePendingChange(context, ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS);
    applyBrowserAndWebViewPolicies(context);
  }

  public static boolean isAllowlistExemptsKeywordsEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_ALLOWLIST_EXEMPTS_KEYWORDS, false);
  }

  public static void setAllowlistExemptsKeywordsDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_ALLOWLIST_EXEMPTS_KEYWORDS, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_ALLOWLIST_EXEMPTS_KEYWORDS);
  }

  public static boolean isContextBrainEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_CONTEXT_BRAIN_ENABLED, true);
  }

  public static void setContextBrainEnabledDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_CONTEXT_BRAIN_ENABLED, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_CONTEXT_BRAIN_ENABLED);
  }

  public static String getBrainStrictTopicsRaw(Context context) {
    return getPrefs(context).getString(KEY_BRAIN_STRICT_TOPICS, "");
  }

  public static List<String> getBrainStrictTopics(Context context) {
    return ContextBrain.parseBrainRawToList(getBrainStrictTopicsRaw(context), 80, 30);
  }

  public static void setBrainStrictTopicsDirect(Context context, String raw) {
    List<String> clean = ContextBrain.parseBrainRawToList(raw, 80, 30);
    getPrefs(context).edit().putString(KEY_BRAIN_STRICT_TOPICS, ContextBrain.joinBrainList(clean)).apply();
    removePendingChange(context, ACTION_TYPE_SET_BRAIN_STRICT_TOPICS);
  }

  public static String getBrainAllowedContextNotesRaw(Context context) {
    return getPrefs(context).getString(KEY_BRAIN_CONTEXT_NOTES, "");
  }

  public static List<String> getBrainAllowedContextNotes(Context context) {
    return ContextBrain.parseBrainRawToList(getBrainAllowedContextNotesRaw(context), 100, 20);
  }

  public static void setBrainAllowedContextNotesDirect(Context context, String raw) {
    List<String> clean = ContextBrain.parseBrainRawToList(raw, 100, 20);
    getPrefs(context).edit().putString(KEY_BRAIN_CONTEXT_NOTES, ContextBrain.joinBrainList(clean)).apply();
    removePendingChange(context, ACTION_TYPE_SET_BRAIN_CONTEXT_NOTES);
  }

  static boolean shouldSkipKeywordsOnMatchedUrl(
      boolean allowlistExemptsKeywords, String matchedAllowRule, int allowScore, int blockScore) {
    return allowlistExemptsKeywords && matchedAllowRule != null && allowScore >= blockScore;
  }

  public static boolean isBuiltinPackDomainsAsKeywordsEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_BUILTIN_PACK_DOMAIN_AS_KEYWORDS, true);
  }

  public static void setBuiltinPackDomainsAsKeywordsDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_BUILTIN_PACK_DOMAIN_AS_KEYWORDS, enabled).apply();
    synchronized (PACK_LOCK) {
      sLastBuiltinPackConfigSignature = null;
    }
    removePendingChange(context, ACTION_TYPE_SET_BUILTIN_DOMAINS_AS_KEYWORDS);
  }

  public static boolean isUrlBlocklistAsKeywordsEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_URL_BLOCKLIST_AS_KEYWORDS, false);
  }

  public static void setUrlBlocklistAsKeywordsDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_URL_BLOCKLIST_AS_KEYWORDS, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_URL_BLOCKLIST_AS_KEYWORDS);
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
        if (!v.isEmpty()
            && (exceptions == null || !exceptions.contains(v.toLowerCase(Locale.ROOT)))) {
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
        if (!v.isEmpty()
            && (exceptions == null || !exceptions.contains(v.toLowerCase(Locale.ROOT)))) {
          out.add(v);
        }
      }
    }
  }

  private static final Set<String> SYSTEM_BENIGN_KEYWORDS =
      new HashSet<>(
          Arrays.asList(
              "home", "back", "next", "more", "menu", "info", "help", "free", "open", "play",
              "xxx", "xxxx", "xxxxx", "xxxxxx", "cvv", "cvc", "iban", "visa", "mastercard",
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
              // Generic UI / web-tech words that leaked into the pack from subdomain labels
              "sidebar", "avatars", "webdata", "bannerlink", "bannerrotation", "clicktrack",
              "clickheat", "flashservice", "personalfirewall", "characterlibrary", "modelcenter",
              "baseguru", "newtour", "angelsupport", "updatenationwide", "adventuretime", "rateme",
              "nicewow", "netbulb", "overdistracted", "farmingideas", "underground1970",
              "dailybasis", "mixtape", "deviantart", "eonline", "justjared", "keepersecurity",
              "hollywoodlife", "missioncollege", "virginradio", "virginriver", "wickedlocal",
              "foliovision", "skimlinks", "winsite", "whowhere", "cartoonvalley", "bookmarklinks",
              "freeimage", "postimage", "easypic", "funpic", "newsfilter", "qualitypage",
              "famousboard",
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

  private static void ensureBuiltinAdultPackLoaded(Context context) {
    synchronized (PACK_LOCK) {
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
      boolean loadedOk = false;
      JSONObject packJson = null;

      try {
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
          packJson = new JSONObject(jsonStr);
        }

        boolean subAdult = isPackSubAdultDomainsEnabled(context);
        boolean subPerf = isPackSubPerformersEnabled(context);
        boolean subProxy = isPackSubProxiesEnabled(context);
        boolean subAi = isPackSubAiNsfwEnabled(context);
        boolean subViewers = isPackSubAnonViewersEnabled(context);
        boolean domainsAsKeywords = isBuiltinPackDomainsAsKeywordsEnabled(context);

        if (subAdult || subProxy || subAi || subViewers) {
          appendJsonArrayToList(packJson, "domains", domains, exceptions);
        }
        if (subAdult) {
          appendJsonArrayToSet(packJson, "roots", roots, exceptions);
          appendJsonArrayToSet(packJson, "subdomains", subdomains, exceptions);
          if (domainsAsKeywords) {
            appendJsonArrayToList(packJson, "substrings", substrings, exceptions);
          }
        }
        // Always exclude single-word keywords that are merely subdomain labels (e.g. "sidebar" from
        // sidebar.angelfire.com, Tumblr usernames). They are still blocked as URLs, but as on-screen
        // words they only cause false positives in normal apps.
        Set<String> excludedDomainStems = new HashSet<>(1500);
        JSONArray sArr = packJson.optJSONArray("subdomains");
        if (sArr != null) {
          for (int i = 0; i < sArr.length(); i++) {
            String s = sArr.optString(i, "");
            int dot = s.indexOf('.');
            if (dot > 0) {
              excludedDomainStems.add(s.substring(0, dot).toLowerCase(Locale.ROOT));
            }
          }
        }
        if (!domainsAsKeywords) {
          // When Domain-as-Keywords is OFF, exclude single-word domain stems from "keywords"
          // so domains are only blocked when visited as URLs, while keeping performer names & phrases.
          JSONArray rArr = packJson.optJSONArray("roots");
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
              packJson, "keywords", kwBuilder, exceptions, excludedDomainStems);
        }
        if (subProxy) {
          appendJsonArrayToSet(packJson, "proxy_roots", roots, exceptions);
          appendJsonArrayToSet(packJson, "proxy_subs", subdomains, exceptions);
          if (domainsAsKeywords) {
            appendJsonArrayToList(packJson, "proxy_substrings", substrings, exceptions);
          }
          appendJsonArrayToCsv(packJson, "proxy_keywords", kwBuilder, exceptions, null);
        }
        if (subAi) {
          appendJsonArrayToSet(packJson, "ai_roots", roots, exceptions);
          appendJsonArrayToSet(packJson, "ai_subs", subdomains, exceptions);
          if (domainsAsKeywords) {
            appendJsonArrayToList(packJson, "ai_substrings", substrings, exceptions);
          }
          appendJsonArrayToCsv(packJson, "ai_keywords", kwBuilder, exceptions, null);
        }
        if (subViewers) {
          appendJsonArrayToSet(packJson, "viewer_roots", roots, exceptions);
          appendJsonArrayToSet(packJson, "viewer_subs", subdomains, exceptions);
          if (domainsAsKeywords) {
            appendJsonArrayToList(packJson, "viewer_substrings", substrings, exceptions);
          }
        }
        loadedOk = true;
      } catch (Exception e) {
        Log.w(TAG, "Failed to load builtin_adult_pack", e);
      } finally {
        packJson = null;
      }
      sCachedBuiltinDomains = Collections.unmodifiableList(domains);
      sCachedBuiltinRootDomains = Collections.unmodifiableSet(roots);
      sCachedBuiltinSubdomains = Collections.unmodifiableSet(subdomains);
      sCachedBuiltinSubstrings = Collections.unmodifiableList(substrings);
      sCachedBuiltinKeywordsCsv = kwBuilder.toString();
      sLastBuiltinPackConfigSignature = loadedOk ? sig : null;
    }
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
  private static volatile boolean sBypassCatalogLoaded = false;
  private static volatile Set<String> sCachedAllKnownBrowsers;
  private static volatile Set<String> sCachedInAppBrowserActivities;
  private static volatile Set<String> sCachedOemKillerActivities;
  private static volatile Set<String> sCachedAssistantSearchActivities;
  private static volatile Set<String> sCachedInstantAppActivities;
  private static volatile Set<String> sCachedYoutubeSettingsActivities;

  private static void ensureBypassCatalogLoaded(Context context) {
    if (sBypassCatalogLoaded) {
      return;
    }
    synchronized (BYPASS_LOCK) {
      if (sBypassCatalogLoaded) {
        return;
      }
      Set<String> browsers = new HashSet<>(Arrays.asList(KNOWN_UNMANAGED_OR_PROXY_BROWSERS));
      Set<String> inApp = new HashSet<>(200);
      Set<String> oem = new HashSet<>(30);
      Set<String> assistant = new HashSet<>(30);
      Set<String> instant = new HashSet<>(15);
      Set<String> yt = new HashSet<>(10);
      boolean loadedOk = false;
      JSONObject bypassJson = null;

      try {
        try (InputStream is = context.getResources().openRawResource(R.raw.known_bypass_catalog);
            BufferedReader reader =
                new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
          StringBuilder sb = new StringBuilder();
          String line;
          while ((line = reader.readLine()) != null) {
            sb.append(line);
          }
          bypassJson = new JSONObject(sb.toString());
        }
        appendJsonArrayToSet(bypassJson, "unmanaged_browsers", browsers, null);
        appendJsonArrayToSet(bypassJson, "in_app_browser_activities", inApp, null);
        appendJsonArrayToSet(bypassJson, "oem_killer_activities", oem, null);
        appendJsonArrayToSet(bypassJson, "assistant_search_activities", assistant, null);
        appendJsonArrayToSet(bypassJson, "instant_app_activities", instant, null);
        appendJsonArrayToSet(bypassJson, "youtube_settings_activities", yt, null);
        loadedOk = true;
      } catch (Exception e) {
        Log.w(TAG, "Failed to load known_bypass_catalog", e);
      } finally {
        bypassJson = null;
      }
      sCachedAllKnownBrowsers = Collections.unmodifiableSet(browsers);
      sCachedInAppBrowserActivities = Collections.unmodifiableSet(inApp);
      sCachedOemKillerActivities = Collections.unmodifiableSet(oem);
      sCachedAssistantSearchActivities = Collections.unmodifiableSet(assistant);
      sCachedInstantAppActivities = Collections.unmodifiableSet(instant);
      sCachedYoutubeSettingsActivities = Collections.unmodifiableSet(yt);
      sBypassCatalogLoaded = loadedOk;
    }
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

  public static boolean hasLockAccessibilityInSettingsPreference(Context context) {
    return getPrefs(context).contains(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS);
  }

  static boolean shouldAutoEnableLockAccessibilityInSettings(
      SharedPreferences prefs, boolean hasPendingUnlockChange) {
    return !prefs.contains(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS)
        && !prefs.getBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, false)
        && !hasPendingUnlockChange;
  }

  static void applyLockAccessibilityInSettingsPrefs(SharedPreferences prefs, boolean enabled) {
    // Keep 'Settings -> Accessibility -> Installed apps' accessible for other apps (Bitwarden,
    // Tasker, screen readers); CoreDPC's own row/detail screen stays strictly shielded & locked.
    prefs.edit().putBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, enabled).apply();
  }

  public static void setLockAccessibilityInSettingsDirect(Context context, boolean enabled) {
    SharedPreferences prefs = getPrefs(context);
    applyLockAccessibilityInSettingsPrefs(prefs, enabled);
    if (enabled) {
      prefs.edit().putBoolean("accessibility_tamper_armed", true).apply();
    }
    removePendingChange(context, ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS);
    if (enabled) {
      tryAutoReEnableAccessibilityService(context, true);
    }
    reconcileAccessibilityTamperGuard(context);
  }

  static boolean isLockAccessibilityInstalledAppsEnabled(SharedPreferences prefs) {
    if (!prefs.getBoolean(KEY_MIGRATED_A11Y_INSTALLED_V2, false)) {
      // One-time migration: older versions silently auto-enabled Installed Apps submenu lock
      // whenever CoreDPC's Accessibility lock was turned on, locking users out of all 3rd-party
      // accessibility apps. Reset that silent auto-default cleanly unless toggled on explicitly now.
      prefs
          .edit()
          .remove(KEY_LOCK_ACCESSIBILITY_INSTALLED_APPS)
          .putBoolean(KEY_MIGRATED_A11Y_INSTALLED_V2, true)
          .apply();
    }
    return prefs.getBoolean(KEY_LOCK_ACCESSIBILITY_INSTALLED_APPS, false);
  }

  public static boolean isLockAccessibilityInstalledAppsEnabled(Context context) {
    return isLockAccessibilityInstalledAppsEnabled(getPrefs(context));
  }

  public static void setLockAccessibilityInstalledAppsDirect(Context context, boolean enabled) {
    getPrefs(context)
        .edit()
        .putBoolean(KEY_MIGRATED_A11Y_INSTALLED_V2, true)
        .putBoolean(KEY_LOCK_ACCESSIBILITY_INSTALLED_APPS, enabled)
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_LOCK_A11Y_INSTALLED_APPS);
  }

  /**
   * Enables a third-party AccessibilityService directly via Device Owner Secure Settings so the
   * user never needs to unlock or visit Settings -> Accessibility -> Installed apps on Samsung/OEMs.
   */
  public static boolean enableAccessibilityServiceComponent(
      Context context, String flattenedComponent) {
    return setAccessibilityServiceComponentEnabled(context, flattenedComponent, true);
  }

  public static boolean setAccessibilityServiceComponentEnabled(
      Context context, String flattenedComponent, boolean enable) {
    if (TextUtils.isEmpty(flattenedComponent) || !Util.isDeviceOwner(context)) {
      return false;
    }
    try {
      ComponentName targetCn = ComponentName.unflattenFromString(flattenedComponent.trim());
      String targetPkg = targetCn != null ? targetCn.getPackageName() : "";
      if (!enable) {
        // Anti-bypass guard: NEVER allow disabling CoreDPC's own AccessibilityService or a Protected Companion's service
        if (context.getPackageName().equals(targetPkg)
            || getExpandedProtectedCompanionPackages(context).contains(targetPkg)) {
          return false;
        }
      }
      DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
      ComponentName admin = DeviceAdminReceiver.getComponentName(context);
      String current =
          android.provider.Settings.Secure.getString(
              context.getContentResolver(),
              android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
      String flatFull = targetCn != null ? targetCn.flattenToString() : flattenedComponent.trim();
      String flatShort =
          targetCn != null ? targetCn.flattenToShortString() : flattenedComponent.trim();
      Set<String> services = new java.util.LinkedHashSet<>();
      if (!TextUtils.isEmpty(current)) {
        for (String item : current.split(":")) {
          String trimmed = item.trim();
          if (TextUtils.isEmpty(trimmed)) {
            continue;
          }
          if (!enable && (trimmed.equals(flatFull) || trimmed.equals(flatShort))) {
            continue;
          }
          services.add(trimmed);
        }
      }
      if (enable) {
        services.add(flatFull);
      }
      String joined = TextUtils.join(":", services);
      boolean dpmWritten = false;
      if (dpm != null && admin != null) {
        try {
          dpm.setSecureSetting(
              admin, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, joined);
          if (enable || !services.isEmpty()) {
            dpm.setSecureSetting(
                admin, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, "1");
          }
          dpmWritten = true;
        } catch (SecurityException | IllegalArgumentException e) {
          Log.d(
              TAG,
              "dpm.setSecureSetting failed for accessibility service; falling back to Settings.Secure: "
                  + e.getMessage());
        }
      }
      if (!dpmWritten) {
        return writeEnabledAccessibilityServicesSetting(context, joined);
      }
      return true;
    } catch (Exception e) {
      Log.w(TAG, "Failed updating accessibility service component: " + flattenedComponent, e);
      return false;
    }
  }

  private static final String SECURE_ENABLED_NOTIFICATION_LISTENERS =
      "enabled_notification_listeners";

  public static boolean setNotificationListenerComponentEnabled(
      Context context, String flattenedComponent, boolean enable) {
    if (TextUtils.isEmpty(flattenedComponent)) {
      return false;
    }
    try {
      ComponentName targetCn = ComponentName.unflattenFromString(flattenedComponent.trim());
      String targetPkg = targetCn != null ? targetCn.getPackageName() : "";
      if (!enable) {
        if (context.getPackageName().equals(targetPkg)
            || getExpandedProtectedCompanionPackages(context).contains(targetPkg)) {
          return false;
        }
      }
      String current =
          android.provider.Settings.Secure.getString(
              context.getContentResolver(), SECURE_ENABLED_NOTIFICATION_LISTENERS);
      String flatFull = targetCn != null ? targetCn.flattenToString() : flattenedComponent.trim();
      String flatShort =
          targetCn != null ? targetCn.flattenToShortString() : flattenedComponent.trim();
      Set<String> listeners = new java.util.LinkedHashSet<>();
      if (!TextUtils.isEmpty(current)) {
        for (String item : current.split(":")) {
          String trimmed = item.trim();
          if (TextUtils.isEmpty(trimmed)) {
            continue;
          }
          if (!enable && (trimmed.equals(flatFull) || trimmed.equals(flatShort))) {
            continue;
          }
          listeners.add(trimmed);
        }
      }
      if (enable) {
        listeners.add(flatFull);
      }
      String joined = TextUtils.join(":", listeners);
      if (Util.isDeviceOwner(context)) {
        try {
          DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
          ComponentName admin = DeviceAdminReceiver.getComponentName(context);
          dpm.setSecureSetting(admin, SECURE_ENABLED_NOTIFICATION_LISTENERS, joined);
          return true;
        } catch (Exception ignored) {
          // Fall through to Settings.Secure.putString if WRITE_SECURE_SETTINGS is held
        }
      }
      return android.provider.Settings.Secure.putString(
          context.getContentResolver(), SECURE_ENABLED_NOTIFICATION_LISTENERS, joined);
    } catch (Exception e) {
      Log.w(TAG, "Failed updating notification listener component: " + flattenedComponent, e);
      return false;
    }
  }

  private static final class SafePass {
    final String pkg;
    final long expiryElapsedMs;

    SafePass(String pkg, long expiryElapsedMs) {
      this.pkg = pkg;
      this.expiryElapsedMs = expiryElapsedMs;
    }
  }

  private static volatile SafePass sSafeSpecialPermissionPass = null;

  public static void grantTemporarySafeSpecialPermissionPass(Context context, String pkg) {
    if (context == null || TextUtils.isEmpty(pkg)) {
      return;
    }
    if (context.getPackageName().equals(pkg)
        || getExpandedProtectedCompanionPackages(context).contains(pkg)) {
      return;
    }
    long nowElapsed = safeElapsedRealtime();
    if (nowElapsed < 0L) {
      return;
    }
    sSafeSpecialPermissionPass = new SafePass(pkg, nowElapsed + 45_000L);
  }

  public static void clearSafeSpecialPermissionPass() {
    sSafeSpecialPermissionPass = null;
  }

  public static boolean isSafeSpecialPermissionPassActive(Context context) {
    SafePass pass = sSafeSpecialPermissionPass;
    long nowElapsed = safeElapsedRealtime();
    return pass != null
        && !TextUtils.isEmpty(pass.pkg)
        && nowElapsed >= 0L
        && nowElapsed < pass.expiryElapsedMs;
  }

  public static String getSafeSpecialPermissionPassPackage() {
    SafePass pass = sSafeSpecialPermissionPass;
    long nowElapsed = safeElapsedRealtime();
    if (pass == null || nowElapsed < 0L || nowElapsed >= pass.expiryElapsedMs) {
      return null;
    }
    return pass.pkg;
  }

  public static boolean isLockSpecialAccessSettingsEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_LOCK_SPECIAL_ACCESS_SETTINGS, false)
        || hasAnyLockedSpecialPermission(context);
  }

  /**
   * Returns true if {@code updated} retains every item from {@code current} (adding items or no-op
   * is tightening; removing or swapping out any locked item requires waiting out the cooldown).
   */
  static boolean isSetTightening(Set<String> current, Set<String> updated) {
    if (current == null || current.isEmpty()) {
      return true;
    }
    return updated != null && updated.containsAll(current);
  }

  public static void setLockSpecialAccessSettingsDirect(Context context, boolean enabled) {
    SharedPreferences.Editor ed = getPrefs(context).edit();
    ed.putBoolean(KEY_LOCK_SPECIAL_ACCESS_SETTINGS, enabled);
    if (enabled) {
      Set<String> all = new HashSet<>(Arrays.asList(ALL_SPECIAL_PERMISSION_KEYS));
      ed.putStringSet(KEY_LOCKED_SPECIAL_PERMISSIONS, all);
    } else {
      ed.putStringSet(KEY_LOCKED_SPECIAL_PERMISSIONS, Collections.emptySet());
    }
    ed.apply();
    removePendingChange(context, ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS);
    removePendingChange(context, ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS);
  }

  public static Set<String> getLockedSpecialPermissions(Context context) {
    SharedPreferences prefs = getPrefs(context);
    if (prefs.contains(KEY_LOCKED_SPECIAL_PERMISSIONS)) {
      return new HashSet<>(
          prefs.getStringSet(KEY_LOCKED_SPECIAL_PERMISSIONS, Collections.emptySet()));
    }
    if (prefs.getBoolean(KEY_LOCK_SPECIAL_ACCESS_SETTINGS, false)) {
      return new HashSet<>(Arrays.asList(ALL_SPECIAL_PERMISSION_KEYS));
    }
    return Collections.emptySet();
  }

  public static boolean isSpecialPermissionLocked(Context context, String permKey) {
    return getLockedSpecialPermissions(context).contains(permKey);
  }

  public static boolean hasAnyLockedSpecialPermission(Context context) {
    return !getLockedSpecialPermissions(context).isEmpty();
  }

  public static void setLockedSpecialPermissionsDirect(Context context, Set<String> perms) {
    Set<String> copy = perms != null ? new HashSet<>(perms) : Collections.emptySet();
    boolean hubOrAll = copy.contains(SPECIAL_PERM_HUB);
    getPrefs(context)
        .edit()
        .putStringSet(KEY_LOCKED_SPECIAL_PERMISSIONS, copy)
        .putBoolean(KEY_LOCK_SPECIAL_ACCESS_SETTINGS, hubOrAll)
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS);
    removePendingChange(context, ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS);
  }

  // --- Protected Apps (Guardian Mode) ---

  public static Set<String> getProtectedCompanionApps(Context context) {
    Set<String> saved = getPrefs(context).getStringSet(KEY_PROTECTED_COMPANION_APPS, null);
    return saved == null ? new HashSet<>() : new HashSet<>(saved);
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
    synchronized (GUARDIAN_OPTIONS_LOCK) {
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
  }

  public static boolean hasGuardianAppOption(Context context, String pkg, int optionFlag) {
    return (getGuardianAppOptionsMask(context, pkg) & optionFlag) != 0;
  }

  public static void setGuardianAppOptionsMaskDirect(Context context, String pkg, int mask) {
    if (TextUtils.isEmpty(pkg)) {
      return;
    }
    synchronized (GUARDIAN_OPTIONS_LOCK) {
      SharedPreferences prefs = getPrefs(context);
      String raw = prefs.getString(KEY_GUARDIAN_APP_OPTIONS_JSON, "{}");
      try {
        JSONObject obj = new JSONObject(raw);
        obj.put(pkg, mask);
        prefs.edit().putString(KEY_GUARDIAN_APP_OPTIONS_JSON, obj.toString()).commit();
      } catch (JSONException e) {
        Log.w(TAG, "Failed saving guardian app options mask for " + pkg, e);
      }
    }
    if (Util.isDeviceOwner(context) || Util.isProfileOwner(context)) {
      DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
      ComponentName admin = DeviceAdminReceiver.getComponentName(context);
      PackageManager pm = context.getPackageManager();
      armorCompanionPackage(context, dpm, admin, pm, pkg);
      reconcileCompanionGuardian(context);
    }
    removePendingChange(context, ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS + ":" + pkg);
  }

  public static void setProtectedCompanionAppsDirect(Context context, Set<String> packages) {
    Set<String> safePackages = packages != null ? new HashSet<>(packages) : Collections.emptySet();
    Set<String> currentExpanded = getExpandedProtectedCompanionPackages(context);
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    PackageManager pm = context.getPackageManager();

    getPrefs(context).edit().putStringSet(KEY_PROTECTED_COMPANION_APPS, new HashSet<>(safePackages)).apply();
    Set<String> newExpanded = getExpandedProtectedCompanionPackages(context);

    // 1. For packages that were removed: unblock uninstall
    if (dpm != null && admin != null && (Util.isDeviceOwner(context) || Util.isProfileOwner(context))) {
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
    }

    removePendingChange(context, ACTION_TYPE_SET_PROTECTED_COMPANIONS);
    reconcileCompanionGuardian(context);
  }

  /**
   * Default shield style for CoreDPC Anti-Tamper & Guardian Companion App rows/buttons.
   * Defaults to {@link #ELEMENT_ACTION_EJECT_ON_MATCH} (Orange Trap Box with escalating wait)
   * instead of passive Red Boxes that tempt repeated tapping.
   */
  static String normalizeProtectedGuardBoxAction(String raw) {
    return ELEMENT_ACTION_PROACTIVE_SHIELD.equals(raw)
        ? ELEMENT_ACTION_PROACTIVE_SHIELD
        : ELEMENT_ACTION_EJECT_ON_MATCH;
  }

  static String getProtectedGuardBoxAction(SharedPreferences prefs) {
    return normalizeProtectedGuardBoxAction(
        prefs.getString(KEY_PROTECTED_GUARD_BOX_ACTION, ELEMENT_ACTION_EJECT_ON_MATCH));
  }

  public static String getProtectedGuardBoxAction(Context context) {
    return getProtectedGuardBoxAction(getPrefs(context));
  }

  static void setProtectedGuardBoxActionInPrefs(SharedPreferences prefs, String action) {
    prefs
        .edit()
        .putString(KEY_PROTECTED_GUARD_BOX_ACTION, normalizeProtectedGuardBoxAction(action))
        .apply();
  }

  public static void setProtectedGuardBoxActionDirect(Context context, String action) {
    setProtectedGuardBoxActionInPrefs(getPrefs(context), action);
    removePendingChange(context, ACTION_TYPE_SET_PROTECTED_GUARD_BOX_ACTION);
  }

  public static boolean isEdgeCompanionProtected(Context context) {
    return getProtectedCompanionApps(context).contains("com.microsoft.emmx");
  }

  public static void setEdgeCompanionProtectedDirect(Context context, boolean enabled) {
    Set<String> updated = new HashSet<>(getProtectedCompanionApps(context));
    if (enabled) {
      updated.add("com.microsoft.emmx");
    } else {
      updated.remove("com.microsoft.emmx");
    }
    setProtectedCompanionAppsDirect(context, updated);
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

      // 3. Grant non-location runtime permissions requested by companion blocker
      try {
        PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
        if (pi.requestedPermissions != null) {
          for (String perm : pi.requestedPermissions) {
            if (perm != null && perm.contains("LOCATION")) {
              continue;
            }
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

  private static volatile long sLastA11ySettingsWriteElapsedMs = 0L;

  private static boolean isWithinAccessibilityBindingGraceWindow() {
    long nowElapsed = safeElapsedRealtime();
    return nowElapsed >= 0L
        && sLastA11ySettingsWriteElapsedMs > 0L
        && (nowElapsed - sLastA11ySettingsWriteElapsedMs < 3_500L);
  }

  private static boolean writeEnabledAccessibilityServicesSetting(
      Context context, String servicesValue) {
    long nowElapsed = safeElapsedRealtime();
    if (nowElapsed >= 0L) {
      sLastA11ySettingsWriteElapsedMs = nowElapsed;
    }
    boolean hasAnyService = servicesValue != null && !servicesValue.trim().isEmpty();
    boolean directWriteSucceeded = false;
    try {
      Settings.Secure.putString(
          context.getContentResolver(),
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
          servicesValue);
      Settings.Secure.putInt(
          context.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, hasAnyService ? 1 : 0);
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
        dpm.setSecureSetting(
            admin, Settings.Secure.ACCESSIBILITY_ENABLED, hasAnyService ? "1" : "0");
        directWriteSucceeded = true;
      } catch (SecurityException | IllegalArgumentException e) {
        Log.w(TAG, "dpm.setSecureSetting fallback failed for accessibility guard", e);
      }
    }
    return directWriteSucceeded;
  }

  private static Handler sA11yHealHandler;
  private static final AtomicBoolean sIsHealingAccessibility = new AtomicBoolean(false);
  private static volatile long sLastHealAttemptMs = 0L;
  private static volatile long sUnconnectedSinceMs = 0L;
  private static final String KEY_A11Y_HEAL_PENDING_MS = "a11y_heal_pending_ms";
  private static final String KEY_A11Y_UNCONNECTED_SINCE_MS = "a11y_unconnected_since_ms";

  public static boolean isHealingAccessibility() {
    return sIsHealingAccessibility.get();
  }

  /**
   * If a previous two-phase Accessibility heal was interrupted between Phase 1 (strip) and Phase 2
   * (re-enable) due to a process kill or crash, immediately restore the service configuration.
   */
  public static void resumePendingAccessibilityHealIfNeeded(Context context) {
    if (context == null || sIsHealingAccessibility.get()) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    long pendingMs = prefs.getLong(KEY_A11Y_HEAL_PENDING_MS, 0L);
    if (pendingMs > 0L) {
      long age = System.currentTimeMillis() - pendingMs;
      prefs.edit().remove(KEY_A11Y_HEAL_PENDING_MS).commit();
      if (age >= 0L && age < 120_000L) {
        Log.i(TAG, "Resuming interrupted Phase 2 Accessibility Service heal (ageMs=" + age + ")");
        tryAutoReEnableAccessibilityService(context);
      }
    }
  }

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
    if (context == null || sIsHealingAccessibility.get() || isBankingA11yPauseActive(context)) {
      return;
    }
    long nowElapsed = safeElapsedRealtime();
    if (!forceBounceSelf
        && (isWithinAccessibilityBindingGraceWindow()
            || (nowElapsed >= 0L
                && sLastHealAttemptMs > 0L
                && (nowElapsed - sLastHealAttemptMs < 15_000L)))) {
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
            if (trimmed.startsWith(cPkg + "/")) {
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

    if (!sIsHealingAccessibility.compareAndSet(false, true)) {
      return;
    }
    if (nowElapsed >= 0L) {
      sLastHealAttemptMs = nowElapsed;
    }
    getPrefs(appContext)
        .edit()
        .putLong(KEY_A11Y_HEAL_PENDING_MS, System.currentTimeMillis())
        .commit();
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
        if (trimmed.startsWith(sPkg + "/")) {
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
              sIsHealingAccessibility.set(false);
              getPrefs(appContext).edit().remove(KEY_A11Y_HEAL_PENDING_MS).commit();
              tryAutoReEnableAccessibilityService(appContext, selfNeedsHeal);
              Log.i(TAG, "Completed Phase 2 of Accessibility Service self-heal (" + reason + ")");
            } catch (Throwable t) {
              sIsHealingAccessibility.set(false);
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
      sIsHealingAccessibility.set(false);
      getPrefs(appContext).edit().remove(KEY_A11Y_HEAL_PENDING_MS).commit();
      tryAutoReEnableAccessibilityService(appContext, selfNeedsHeal);
    }
  }

  static boolean shouldAutoReEnableSelfAccessibility(
      boolean lockEnabled, boolean forceEnableSelf) {
    return forceEnableSelf || lockEnabled;
  }

  static boolean shouldWriteAccessibilityEnabledFlag(
      boolean hasMissingServices, boolean hasConfiguredServices, int currentA11yEnabled) {
    return hasMissingServices || (hasConfiguredServices && currentA11yEnabled != 1);
  }

  /**
   * Cooldown-gated clean turn-off for CoreDPC's own Accessibility Service: unlocks Settings
   * auto-recovery, clears any pending heal/banking pause state, unbinds the service, and removes it
   * from {@link Settings.Secure#ENABLED_ACCESSIBILITY_SERVICES}.
   */
  public static boolean disableAccessibilityGuardServiceDirect(Context context) {
    if (context == null) {
      return false;
    }
    Context appCtx =
        context.getApplicationContext() != null ? context.getApplicationContext() : context;
    SharedPreferences prefs = getPrefs(appCtx);
    boolean wasBankingPaused = isBankingA11yPauseActive(appCtx);
    applyLockAccessibilityInSettingsPrefs(prefs, false);
    prefs
        .edit()
        .putBoolean("accessibility_tamper_armed", false)
        .remove(KEY_A11Y_HEAL_PENDING_MS)
        .remove(KEY_A11Y_UNCONNECTED_SINCE_MS)
        .remove(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG)
        .remove(KEY_BANKING_A11Y_PAUSE_STARTED_MS)
        .remove(KEY_BANKING_A11Y_PAUSE_UNTIL_MS)
        .remove(KEY_BANKING_A11Y_PAUSE_GRACE_UNTIL_MS)
        .remove(KEY_BANKING_A11Y_PAUSE_SAW_FG)
        .remove(KEY_BANKING_A11Y_PAUSE_LAST_EVENT_MS)
        .remove(KEY_BANKING_A11Y_PAUSE_AUTO_RETRY_ELIGIBLE)
        .remove(KEY_BANKING_A11Y_PAUSE_AUTO_RETRIED)
        .remove(KEY_BANKING_A11Y_PAUSE_SAVED_SERVICES)
        .commit();
    if (wasBankingPaused && Util.SDK_INT >= VERSION_CODES.O) {
      DeviceAdminService.notifyBankingPauseEnded(appCtx);
    }
    removePendingChange(appCtx, ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS);
    removePendingChange(appCtx, ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE);

    boolean selfDisabled = SelfControlAccessibilityService.disableSelfForBankingPause();
    ComponentName cn = new ComponentName(appCtx, SelfControlAccessibilityService.class);
    String existing =
        Settings.Secure.getString(
            appCtx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    String remaining =
        removeComponentFromAccessibilityServicesList(
            existing, cn.flattenToString(), cn.flattenToShortString());
    boolean wrote = writeEnabledAccessibilityServicesSetting(appCtx, remaining);
    reconcileAccessibilityTamperGuard(appCtx);
    return wrote || selfDisabled || !isAccessibilityGuardServiceEnabled(appCtx);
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
    return tryAutoReEnableAccessibilityService(context, false);
  }

  public static boolean tryAutoReEnableAccessibilityService(
      Context context, boolean forceEnableSelf) {
    if (isMigratedDormantLegacy(context) || sIsHealingAccessibility.get() || isBankingA11yPauseActive(context)) {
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
    boolean zombieSelfDetected = false;
    String zombieCompanionPkg = null;

    if (coreDpcMissing) {
      if (shouldAutoReEnableSelfAccessibility(
          isLockAccessibilityInSettingsEnabled(context), forceEnableSelf)) {
        missingServices.add(flatFull);
      }
    } else if (!SelfControlAccessibilityService.isServiceConnected()
        && !isWithinAccessibilityBindingGraceWindow()) {
      // CoreDPC is configured in Settings.Secure, but the binder is dead or unbound (zombie state from process kill)
      Log.i(TAG, "CoreDPC is listed in Settings.Secure but NOT bound! Healing stuck service...");
      zombieSelfDetected = true;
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
              } else if (!isWithinAccessibilityBindingGraceWindow()
                  && !isPackageActuallyBoundInAccessibilityManager(am, cPkg)) {
                Log.w(TAG, "Companion " + cPkg + " is in Settings.Secure but NOT bound! Healing stuck companion service...");
                zombieCompanionPkg = cPkg;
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
                  } else if (!isWithinAccessibilityBindingGraceWindow()
                      && !isPackageActuallyBoundInAccessibilityManager(am, cPkg)) {
                    Log.w(TAG, "Companion " + cPkg + " is in Settings.Secure but NOT bound! Healing stuck companion service...");
                    zombieCompanionPkg = cPkg;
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

    if (shouldWriteAccessibilityEnabledFlag(
        !missingServices.isEmpty(), !currentList.isEmpty(), a11yEnabled)) {
      if (sIsHealingAccessibility.get()) {
        return false;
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
    }

    if (zombieSelfDetected || zombieCompanionPkg != null) {
      String reason =
          zombieSelfDetected ? "zombie-detected-in-re-enable" : ("zombie-companion-" + zombieCompanionPkg);
      healStuckAccessibilityServices(context, false, reason);
      return false;
    }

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
    if (isMigratedDormantLegacy(context) || sIsHealingAccessibility.get()) {
      return;
    }
    if (!getPrefs(context).getString(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG, "").isEmpty()) {
      long startedMs = getPrefs(context).getLong(KEY_BANKING_A11Y_PAUSE_STARTED_MS, 0L);
      if (isBankingA11yPauseActive(context) && (System.currentTimeMillis() - startedMs) < 500L) {
        return;
      }
      checkBankingA11yPauseWatchdog(context);
      if (isBankingA11yPauseActive(context)) {
        return;
      }
    }
    resumePendingAccessibilityHealIfNeeded(context);

    // Always attempt auto-re-enable for CoreDPC and any companion apps guarded by A11Y watchdog!
    tryAutoReEnableAccessibilityService(context);
    if (sIsHealingAccessibility.get()) {
      return;
    }

    SharedPreferences prefs = getPrefs(context);
    final String keyArmed = "accessibility_tamper_armed";
    Set<String> suspendedByTamper =
        new HashSet<>(
            prefs.getStringSet(KEY_ACCESSIBILITY_TAMPER_SUSPENDED, Collections.emptySet()));
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (dpm == null || admin == null) {
      return;
    }

    boolean lockEnabled = isLockAccessibilityInSettingsEnabled(context);
    boolean serviceConfigured = isAccessibilityGuardServiceEnabled(context);
    boolean serviceRunning = isAccessibilityGuardServiceRunning(context);

    if (!lockEnabled) {
      sUnconnectedSinceMs = 0L;
      if (serviceConfigured && !serviceRunning) {
        // Even when lock is OFF, if user had accessibility configured ON but it's stuck in zombie state, auto-heal!
        healStuckAccessibilityServices(context, false, "unlocked-zombie-heal");
      }
      prefs
          .edit()
          .putBoolean(keyArmed, false)
          .remove(KEY_A11Y_UNCONNECTED_SINCE_MS)
          .putStringSet(KEY_ACCESSIBILITY_TAMPER_SUSPENDED, Collections.emptySet())
          .apply();
      unsuspendPackagesIfUnheld(context, suspendedByTamper);
      return;
    }

    // Arm watchdog whenever lockEnabled is active or serviceRunning is observed.
    if (!prefs.getBoolean(keyArmed, false)) {
      prefs.edit().putBoolean(keyArmed, true).apply();
    }

    long now = System.currentTimeMillis();
    long persistedUnconnected = prefs.getLong(KEY_A11Y_UNCONNECTED_SINCE_MS, 0L);

    // If locked and not currently running, try to auto-re-enable or heal it silently right now!
    if (!serviceRunning) {
      if (persistedUnconnected <= 0L || persistedUnconnected > now) {
        persistedUnconnected = now;
        prefs.edit().putLong(KEY_A11Y_UNCONNECTED_SINCE_MS, persistedUnconnected).apply();
      }
      sUnconnectedSinceMs = persistedUnconnected;
      if (serviceConfigured) {
        healStuckAccessibilityServices(context, false, "tamper-guard-zombie-heal");
        if (sIsHealingAccessibility.get()) {
          return;
        }
      } else {
        serviceRunning = tryAutoReEnableAccessibilityService(context);
        if (sIsHealingAccessibility.get()) {
          return;
        }
        serviceConfigured = isAccessibilityGuardServiceEnabled(context);
        serviceRunning = isAccessibilityGuardServiceRunning(context);
      }
    }

    if (serviceRunning) {
      sUnconnectedSinceMs = 0L;
      // Accessibility Service is ON -> arm the watchdog and unsuspend tamper-locked packages if unheld
      Set<String> previouslyTamperSuspended = new HashSet<>(suspendedByTamper);
      suspendedByTamper.clear();
      prefs
          .edit()
          .putBoolean(keyArmed, true)
          .remove(KEY_A11Y_UNCONNECTED_SINCE_MS)
          .remove(KEY_MIGRATION_A11Y_GRACE_UNTIL_MS)
          .putStringSet(KEY_ACCESSIBILITY_TAMPER_SUSPENDED, suspendedByTamper)
          .apply();
      unsuspendPackagesIfUnheld(context, previouslyTamperSuspended);
    } else if (prefs.getBoolean(keyArmed, false)) {
      long migrationGraceUntilMs = prefs.getLong(KEY_MIGRATION_A11Y_GRACE_UNTIL_MS, 0L);
      if (migrationGraceUntilMs > 0L && now < migrationGraceUntilMs) {
        // Post-migration checklist grace window: allow user to re-enable Accessibility without locking apps.
        return;
      }
      long disconnectDurationMs =
          persistedUnconnected > 0L ? Math.max(0L, now - persistedUnconnected) : 0L;
      boolean prolongedZombieCrash = serviceConfigured && disconnectDurationMs >= 20_000L;
      if (!serviceConfigured || prolongedZombieCrash) {
        // Accessibility Service was turned OFF while locked (without WRITE_SECURE_SETTINGS)
        // OR remained crashed/unbound for >= 20s despite self-heal attempts:
        // Immediately suspend browsers & target apps via DevicePolicyManager until recovered!
        Set<String> targets = getPanicLockPackages(context);
        for (String pkg : targets) {
          if (!isExemptSystemPackage(context, pkg)) {
            try {
              if (dpm.isPackageSuspended(admin, pkg)) {
                suspendedByTamper.add(pkg);
              } else {
                String[] failed = dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
                if (failed == null || failed.length == 0) {
                  suspendedByTamper.add(pkg);
                }
              }
            } catch (Exception e) {
              Log.w(TAG, "Failed suspending target pkg during tamper fallback: " + pkg, e);
            }
          }
        }
        prefs.edit().putStringSet(KEY_ACCESSIBILITY_TAMPER_SUSPENDED, suspendedByTamper).apply();
        AccountabilityAlertManager.notifyTamperAttempt(
            context,
            "a11y_tamper_lockout",
            "Accessibility Guard disabled or unbound — tamper lockout engaged");
      }
    }
  }

  public static Set<String> getKeywordExemptPackages(Context context) {
    Set<String> cached = sCachedKeywordExemptPackages;
    if (cached != null) {
      return cached;
    }
    Set<String> immutable =
        Collections.unmodifiableSet(
            new HashSet<>(
                getPrefs(context)
                    .getStringSet(KEY_KEYWORD_EXEMPT_PACKAGES, Collections.emptySet())));
    sCachedKeywordExemptPackages = immutable;
    return immutable;
  }

  public static void setKeywordExemptPackagesDirect(Context context, Set<String> packages) {
    Set<String> safePackages = packages != null ? new HashSet<>(packages) : Collections.emptySet();
    getPrefs(context)
        .edit()
        .putStringSet(KEY_KEYWORD_EXEMPT_PACKAGES, new HashSet<>(safePackages))
        .apply();
    sCachedKeywordExemptPackages = null;
    removePendingChange(context, ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES);
  }

  // --- Seamless Banking / Sensitive Apps Auto-Pause (CoreDPC Accessibility Only) ---

  private static final int USAGE_EVENT_ACTIVITY_RESUMED = 1;
  private static final int USAGE_EVENT_ACTIVITY_STOPPED = 23;

  static String removeComponentFromAccessibilityServicesList(
      String existing, String flatFull, String flatShort) {
    if (existing == null || existing.trim().isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    for (String part : existing.split(":")) {
      String trimmed = part != null ? part.trim() : "";
      if (trimmed.isEmpty()) {
        continue;
      }
      if (trimmed.equals(flatFull) || trimmed.equals(flatShort)) {
        continue;
      }
      if (sb.length() > 0) {
        sb.append(":");
      }
      sb.append(trimmed);
    }
    return sb.toString();
  }

  static String mergeAccessibilityServicesLists(String primaryServices, String extraServices) {
    Set<String> ordered = new LinkedHashSet<>();
    for (String list : new String[] {primaryServices, extraServices}) {
      if (list == null || list.trim().isEmpty()) {
        continue;
      }
      for (String part : list.split(":")) {
        String trimmed = part != null ? part.trim() : "";
        if (!trimmed.isEmpty()) {
          ordered.add(trimmed);
        }
      }
    }
    StringBuilder sb = new StringBuilder();
    for (String entry : ordered) {
      if (sb.length() > 0) {
        sb.append(":");
      }
      sb.append(entry);
    }
    return sb.toString();
  }

  static boolean matchesAppLabelCandidate(String appLabel, String candidate) {
    if (appLabel == null || candidate == null) {
      return false;
    }
    String label = appLabel.trim().toLowerCase(Locale.ROOT);
    String cand = candidate.trim().toLowerCase(Locale.ROOT);
    if (label.isEmpty() || cand.isEmpty()) {
      return false;
    }
    if (cand.equals(label)) {
      return true;
    }
    if (cand.startsWith(label) && cand.length() > label.length()) {
      char next = cand.charAt(label.length());
      return Character.isWhitespace(next)
          || next == ','
          || next == ':'
          || next == '('
          || next == '-'
          || next == '\u2022'
          || next == '\u2013'
          || next == '|'
          || next == '/';
    }
    return false;
  }

  static boolean isBankingA11yPauseForbiddenPackage(
      String pkg, String selfPkg, Set<String> browserPkgs, Set<String> launcherPkgs) {
    if (pkg == null || pkg.trim().isEmpty()) {
      return true;
    }
    if (selfPkg != null && selfPkg.equals(pkg)) {
      return true;
    }
    if ("android".equals(pkg)
        || "com.android.settings".equals(pkg)
        || "com.samsung.android.settings".equals(pkg)
        || "com.miui.securitycenter".equals(pkg)
        || "com.coloros.safecenter".equals(pkg)
        || "com.oplus.safecenter".equals(pkg)
        || "com.iqoo.secure".equals(pkg)
        || "com.huawei.systemmanager".equals(pkg)
        || "com.android.systemui".equals(pkg)
        || "com.android.packageinstaller".equals(pkg)
        || "com.google.android.packageinstaller".equals(pkg)
        || "com.samsung.android.packageinstaller".equals(pkg)
        || "com.android.permissioncontroller".equals(pkg)
        || "com.google.android.permissioncontroller".equals(pkg)
        || "com.android.vending".equals(pkg)
        || "com.sec.android.app.samsungapps".equals(pkg)
        || "com.android.documentsui".equals(pkg)
        || "com.google.android.documentsui".equals(pkg)) {
      return true;
    }
    if (isBrowserPackage(pkg)) {
      return true;
    }
    if (browserPkgs != null && browserPkgs.contains(pkg)) {
      return true;
    }
    return launcherPkgs != null && launcherPkgs.contains(pkg);
  }

  private static volatile Set<String> sCachedLauncherPackages = Collections.emptySet();
  private static volatile long sCachedLauncherPackagesMs = 0L;
  private static volatile Set<String> sCachedInstalledBrowsers = Collections.emptySet();
  private static volatile long sCachedInstalledBrowsersMs = 0L;
  private static final long BANKING_PKG_CACHE_TTL_MS = 30_000L;

  public static Set<String> getInstalledLauncherPackages(Context context) {
    if (context == null) {
      return new HashSet<>();
    }
    long now = System.currentTimeMillis();
    Set<String> cached = sCachedLauncherPackages;
    if (!cached.isEmpty() && (now - sCachedLauncherPackagesMs) < BANKING_PKG_CACHE_TTL_MS) {
      return new HashSet<>(cached);
    }
    Set<String> launchers = new HashSet<>();
    try {
      PackageManager pm = context.getPackageManager();
      Intent homeProbe = new Intent(Intent.ACTION_MAIN);
      homeProbe.addCategory(Intent.CATEGORY_HOME);
      int flags = Util.SDK_INT >= VERSION_CODES.M ? PackageManager.MATCH_ALL : 0;
      List<ResolveInfo> resolved = pm.queryIntentActivities(homeProbe, flags);
      if (resolved != null) {
        for (ResolveInfo res : resolved) {
          if (res != null
              && res.activityInfo != null
              && !TextUtils.isEmpty(res.activityInfo.packageName)) {
            launchers.add(res.activityInfo.packageName);
          }
        }
      }
      ResolveInfo defHome = pm.resolveActivity(homeProbe, PackageManager.MATCH_DEFAULT_ONLY);
      if (defHome != null
          && defHome.activityInfo != null
          && !TextUtils.isEmpty(defHome.activityInfo.packageName)) {
        launchers.add(defHome.activityInfo.packageName);
      }
    } catch (Exception ignored) {
    }
    if (!launchers.isEmpty()) {
      sCachedLauncherPackages = Collections.unmodifiableSet(new HashSet<>(launchers));
      sCachedLauncherPackagesMs = now;
    }
    return launchers;
  }

  private static Set<String> getCachedInstalledBrowsers(Context context) {
    long now = System.currentTimeMillis();
    Set<String> cached = sCachedInstalledBrowsers;
    if (!cached.isEmpty() && (now - sCachedInstalledBrowsersMs) < BANKING_PKG_CACHE_TTL_MS) {
      return cached;
    }
    Set<String> fresh = new HashSet<>(getInstalledBrowsers(context));
    sCachedInstalledBrowsers = Collections.unmodifiableSet(fresh);
    sCachedInstalledBrowsersMs = now;
    return sCachedInstalledBrowsers;
  }

  public static boolean isEligibleForBankingA11yPause(Context context, String pkg) {
    if (context == null || TextUtils.isEmpty(pkg)) {
      return false;
    }
    Set<String> browsers = new HashSet<>(getCachedInstalledBrowsers(context));
    browsers.addAll(getAllKnownUnmanagedBrowsers(context));
    Set<String> launchers = getInstalledLauncherPackages(context);
    return !isBankingA11yPauseForbiddenPackage(
        pkg, context.getPackageName(), browsers, launchers);
  }

  public static Set<String> getBankingA11yPausePackages(Context context) {
    if (context == null) {
      return Collections.emptySet();
    }
    Set<String> cached = sCachedBankingA11yPausePackages;
    if (cached != null) {
      return cached;
    }
    Set<String> immutable =
        Collections.unmodifiableSet(
            new HashSet<>(
                getPrefs(context)
                    .getStringSet(KEY_BANKING_A11Y_PAUSE_PACKAGES, Collections.emptySet())));
    sCachedBankingA11yPausePackages = immutable;
    return immutable;
  }

  public static boolean isBankingA11yPausePackage(Context context, String pkg) {
    if (context == null || TextUtils.isEmpty(pkg)) {
      return false;
    }
    return getBankingA11yPausePackages(context).contains(pkg)
        && isEligibleForBankingA11yPause(context, pkg);
  }

  public static void setBankingA11yPausePackagesDirect(Context context, Set<String> packages) {
    if (context == null) {
      return;
    }
    Set<String> sanitized = new HashSet<>();
    if (packages != null) {
      for (String p : packages) {
        if (!TextUtils.isEmpty(p) && isEligibleForBankingA11yPause(context, p)) {
          sanitized.add(p);
        }
      }
    }
    getPrefs(context)
        .edit()
        .putStringSet(KEY_BANKING_A11Y_PAUSE_PACKAGES, new HashSet<>(sanitized))
        .apply();
    sCachedBankingA11yPausePackages = null;
    removePendingChange(context, ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES);
    if (isBankingA11yPauseActive(context)) {
      String activePkg = getPrefs(context).getString(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG, "");
      if (!sanitized.contains(activePkg)) {
        endBankingA11yPause(context, "Removed from banking list");
      }
    }
  }

  public static boolean isBankingA11yPauseAllServicesEnabled(Context context) {
    if (context == null) {
      return false;
    }
    return getPrefs(context).getBoolean(KEY_BANKING_A11Y_PAUSE_ALL_SERVICES, false);
  }

  public static void setBankingA11yPauseAllServicesEnabledDirect(Context context, boolean enabled) {
    if (context == null) {
      return;
    }
    getPrefs(context).edit().putBoolean(KEY_BANKING_A11Y_PAUSE_ALL_SERVICES, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_BANKING_A11Y_PAUSE_ALL_SERVICES);
  }

  public static List<String> getOtherEnabledAccessibilityServices(Context context) {
    List<String> others = new ArrayList<>();
    if (context == null) {
      return others;
    }
    try {
      ComponentName selfCn = new ComponentName(context, SelfControlAccessibilityService.class);
      String existing =
          Settings.Secure.getString(
              context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
      String withoutSelf =
          removeComponentFromAccessibilityServicesList(
              existing, selfCn.flattenToString(), selfCn.flattenToShortString());
      if (!TextUtils.isEmpty(withoutSelf)) {
        for (String part : withoutSelf.split(":")) {
          String trimmed = part != null ? part.trim() : "";
          if (!trimmed.isEmpty()) {
            others.add(trimmed);
          }
        }
      }
    } catch (Exception ignored) {
    }
    return others;
  }

  static final class BankingWatchdogEvent {
    final int eventType;
    final String packageName;
    final String className;
    final int instanceId;
    final long timestampMs;

    BankingWatchdogEvent(int eventType, String packageName, long timestampMs) {
      this(eventType, packageName, "", 0, timestampMs);
    }

    BankingWatchdogEvent(
        int eventType, String packageName, String className, int instanceId, long timestampMs) {
      this.eventType = eventType;
      this.packageName = packageName;
      this.className = className != null ? className : "";
      this.instanceId = instanceId;
      this.timestampMs = timestampMs;
    }

    String activityKey() {
      if (instanceId != 0) {
        return className + "#" + instanceId;
      }
      return className;
    }
  }

  static final class BankingWatchdogResult {
    final boolean shouldEnd;
    final String endReason;
    final boolean sawForeground;
    final long lastEventMs;

    BankingWatchdogResult(
        boolean shouldEnd, String endReason, boolean sawForeground, long lastEventMs) {
      this.shouldEnd = shouldEnd;
      this.endReason = endReason;
      this.sawForeground = sawForeground;
      this.lastEventMs = lastEventMs;
    }
  }

  static boolean isTransientBankingBiometricPackage(String pkg) {
    if (pkg == null || pkg.trim().isEmpty()) {
      return false;
    }
    String lower = pkg.trim().toLowerCase(Locale.ROOT);
    return "com.samsung.android.biometrics.app.setting".equals(lower)
        || "com.android.biometrics".equals(lower)
        || "com.android.server.biometrics".equals(lower)
        || lower.contains("biometrics");
  }

  static boolean isTransientBankingAuthEvent(String pkg, String className) {
    if (pkg == null || pkg.trim().isEmpty()) {
      return false;
    }
    if (isTransientBankingBiometricPackage(pkg)) {
      return true;
    }
    String lowerPkg = pkg.trim().toLowerCase(Locale.ROOT);
    if ("com.android.systemui".equals(lowerPkg)
        || "com.samsung.android.samsungpass".equals(lowerPkg)
        || "com.samsung.android.authfw".equals(lowerPkg)
        || "com.android.credentialmanager".equals(lowerPkg)
        || "com.google.android.gms.auth.api.credentials".equals(lowerPkg)) {
      return true;
    }
    String lowerCls = className != null ? className.trim().toLowerCase(Locale.ROOT) : "";
    if ("com.android.settings".equals(lowerPkg)) {
      return lowerCls.contains("confirmdevicecredential")
          || lowerCls.contains("confirmlockpassword")
          || lowerCls.contains("confirmlockpattern")
          || lowerCls.contains("confirmlockpin")
          || lowerCls.contains("confirmlock")
          || lowerCls.contains("biometric");
    }
    if ("com.google.android.permissioncontroller".equals(lowerPkg)
        || "com.android.permissioncontroller".equals(lowerPkg)) {
      return lowerCls.contains("grantpermissions");
    }
    return false;
  }

  static boolean isRecentsOrOverviewActivity(String className) {
    if (className == null || className.trim().isEmpty()) {
      return false;
    }
    String lower = className.trim().toLowerCase(Locale.ROOT);
    return lower.contains("recentsactivity")
        || lower.contains("fallbackrecents")
        || lower.contains("overviewactivity")
        || lower.endsWith(".recents")
        || lower.endsWith("$recents");
  }

  static boolean isBankingAutoRetrySafeReturnPackage(
      String pkg, String selfPkg, Set<String> browserPkgs) {
    if (pkg == null || pkg.trim().isEmpty()) {
      return false;
    }
    String trimmed = pkg.trim();
    if (selfPkg != null && selfPkg.equals(trimmed)) {
      return false;
    }
    if ("com.android.settings".equals(trimmed)
        || "com.android.packageinstaller".equals(trimmed)
        || "com.google.android.packageinstaller".equals(trimmed)
        || "com.samsung.android.packageinstaller".equals(trimmed)
        || "com.android.permissioncontroller".equals(trimmed)
        || "com.google.android.permissioncontroller".equals(trimmed)
        || "com.android.vending".equals(trimmed)
        || "com.sec.android.app.samsungapps".equals(trimmed)
        || "com.android.documentsui".equals(trimmed)
        || "com.google.android.documentsui".equals(trimmed)) {
      return false;
    }
    if (isBrowserPackage(trimmed)) {
      return false;
    }
    return browserPkgs == null || !browserPkgs.contains(trimmed);
  }

  static boolean shouldAutoRetryCrashedBankingLaunch(
      boolean retryEligible,
      boolean alreadyRetried,
      boolean sawForeground,
      long startedMs,
      long nowMs,
      String endReason,
      String selfPkg,
      Set<String> browserPkgs) {
    if (!retryEligible || alreadyRetried || !sawForeground) {
      return false;
    }
    if (nowMs < startedMs || (nowMs - startedMs) > BANKING_A11Y_PAUSE_AUTO_RETRY_WINDOW_MS) {
      return false;
    }
    if ("Banking app closed".equals(endReason)) {
      return true;
    }
    final String prefix = "Switched away to ";
    if (endReason != null && endReason.startsWith(prefix)) {
      String switchedPkg = endReason.substring(prefix.length()).trim();
      return isBankingAutoRetrySafeReturnPackage(switchedPkg, selfPkg, browserPkgs);
    }
    return false;
  }

  static boolean hasRecentStartupCrashInEvents(
      String bankingPkg, long startedMs, List<BankingWatchdogEvent> events) {
    if (bankingPkg == null || bankingPkg.trim().isEmpty() || events == null || events.isEmpty()) {
      return false;
    }
    long windowStart = startedMs - 2_500L;
    long windowEnd = startedMs + BANKING_A11Y_PAUSE_AUTO_RETRY_WINDOW_MS;
    long lastBankingResumeMs = 0L;
    boolean crashedAfterLastResume = false;
    for (BankingWatchdogEvent ev : events) {
      if (ev == null || ev.timestampMs < windowStart || ev.timestampMs > windowEnd) {
        continue;
      }
      String pkg = ev.packageName;
      if (pkg == null || pkg.trim().isEmpty()) {
        continue;
      }
      if (bankingPkg.equals(pkg)) {
        if (ev.eventType == USAGE_EVENT_ACTIVITY_RESUMED) {
          lastBankingResumeMs = ev.timestampMs;
          crashedAfterLastResume = false;
        } else if (ev.eventType == USAGE_EVENT_ACTIVITY_STOPPED
            && lastBankingResumeMs > 0L
            && ev.timestampMs >= lastBankingResumeMs) {
          crashedAfterLastResume = true;
        }
      } else if (lastBankingResumeMs > 0L
          && ev.timestampMs >= lastBankingResumeMs
          && ev.eventType == USAGE_EVENT_ACTIVITY_RESUMED) {
        String lowerCls = ev.className != null ? ev.className.toLowerCase(Locale.ROOT) : "";
        if ("com.samsung.android.lool".equals(pkg) || lowerCls.contains("apperrordialog")) {
          crashedAfterLastResume = true;
        }
      }
    }
    return lastBankingResumeMs > 0L && crashedAfterLastResume;
  }

  static BankingWatchdogResult evaluateBankingWatchdogEvents(
      String bankingPkg,
      String selfPkg,
      Set<String> launcherPkgs,
      long startedMs,
      long graceUntilMs,
      long untilMs,
      boolean prevSawForeground,
      long prevLastEventMs,
      long nowMs,
      List<BankingWatchdogEvent> events) {
    if (nowMs >= untilMs) {
      return new BankingWatchdogResult(
          true, "Max banking session timer expired", prevSawForeground, prevLastEventMs);
    }
    // Never let prevSawForeground poison earlier pre-launch launcher events when replaying
    // the full stream from startedMs - 500ms on subsequent watchdog polls.
    boolean hasBankingResumeInStream = false;
    if (events != null && bankingPkg != null) {
      for (BankingWatchdogEvent ev : events) {
        if (ev != null
            && ev.eventType == USAGE_EVENT_ACTIVITY_RESUMED
            && bankingPkg.equals(ev.packageName)
            && ev.timestampMs >= startedMs - 150L) {
          hasBankingResumeInStream = true;
          break;
        }
      }
    }
    boolean sawForeground = !hasBankingResumeInStream && prevSawForeground;
    long lastEventMs = prevLastEventMs;
    long bankingStoppedAtMs = 0L;
    String pendingRecentsPkg = null;
    long pendingRecentsAtMs = 0L;
    Map<String, Integer> activeBankingActivities = new HashMap<>();
    Map<String, Integer> activeTransientAuthActivities = new HashMap<>();
    long transientAuthStartedAtMs = 0L;

    if (events != null) {
      for (BankingWatchdogEvent ev : events) {
        if (ev == null || ev.timestampMs < startedMs - 500L) {
          continue;
        }
        if (ev.timestampMs > lastEventMs) {
          lastEventMs = ev.timestampMs;
        }
        String pkg = ev.packageName;
        if (pkg == null || pkg.trim().isEmpty()) {
          continue;
        }
        if (isTransientBankingAuthEvent(pkg, ev.className)) {
          String authKey = pkg + "/" + ev.activityKey();
          if (ev.eventType == USAGE_EVENT_ACTIVITY_RESUMED && ev.timestampMs >= startedMs) {
            Integer count = activeTransientAuthActivities.get(authKey);
            activeTransientAuthActivities.put(authKey, count != null ? (count + 1) : 1);
            if (transientAuthStartedAtMs == 0L) {
              transientAuthStartedAtMs = ev.timestampMs;
            }
            bankingStoppedAtMs = 0L;
          } else if (ev.eventType == USAGE_EVENT_ACTIVITY_STOPPED) {
            Integer count = activeTransientAuthActivities.get(authKey);
            if (count != null) {
              if (count <= 1) {
                activeTransientAuthActivities.remove(authKey);
              } else {
                activeTransientAuthActivities.put(authKey, count - 1);
              }
            }
            if (activeTransientAuthActivities.isEmpty()) {
              transientAuthStartedAtMs = 0L;
              if (ev.timestampMs >= startedMs && activeBankingActivities.isEmpty()) {
                bankingStoppedAtMs = ev.timestampMs;
              }
            }
          }
          continue;
        }
        if (ev.eventType == USAGE_EVENT_ACTIVITY_RESUMED) {
          if (bankingPkg != null && bankingPkg.equals(pkg)) {
            if (ev.timestampMs >= startedMs - 150L || prevSawForeground) {
              sawForeground = true;
              bankingStoppedAtMs = 0L;
              pendingRecentsPkg = null;
              pendingRecentsAtMs = 0L;
              activeTransientAuthActivities.clear();
              transientAuthStartedAtMs = 0L;
              String actKey = ev.activityKey();
              Integer count = activeBankingActivities.get(actKey);
              activeBankingActivities.put(actKey, count != null ? (count + 1) : 1);
            }
          } else if (!sawForeground
              && ev.timestampMs <= graceUntilMs
              && ((selfPkg != null && selfPkg.equals(pkg))
                  || (launcherPkgs != null && launcherPkgs.contains(pkg)))) {
            // Ignore launcher settle & CoreDPC trampoline handoff during launch grace.
          } else if (selfPkg != null && selfPkg.equals(pkg) && ev.timestampMs <= graceUntilMs) {
            // Ignore brief CoreDPC handoff during direct safe launch.
          } else if (ev.timestampMs >= startedMs) {
            boolean isLauncherRecents =
                launcherPkgs != null
                    && launcherPkgs.contains(pkg)
                    && isRecentsOrOverviewActivity(ev.className);
            if (isLauncherRecents) {
              pendingRecentsPkg = pkg;
              pendingRecentsAtMs = ev.timestampMs;
            } else {
              return new BankingWatchdogResult(
                  true, "Switched away to " + pkg, sawForeground, lastEventMs);
            }
          }
        } else if (ev.eventType == USAGE_EVENT_ACTIVITY_STOPPED
            && bankingPkg != null
            && bankingPkg.equals(pkg)) {
          String actKey = ev.activityKey();
          Integer count = activeBankingActivities.get(actKey);
          if (count != null) {
            if (count <= 1) {
              activeBankingActivities.remove(actKey);
            } else {
              activeBankingActivities.put(actKey, count - 1);
            }
          }
          if (ev.timestampMs >= startedMs
              && activeBankingActivities.isEmpty()
              && activeTransientAuthActivities.isEmpty()) {
            bankingStoppedAtMs = ev.timestampMs;
          }
        }
      }
    }

    if (pendingRecentsPkg != null
        && (nowMs - pendingRecentsAtMs) >= BANKING_A11Y_PAUSE_RECENTS_FLICKER_GRACE_MS) {
      return new BankingWatchdogResult(
          true, "Switched away to " + pendingRecentsPkg, sawForeground, lastEventMs);
    }
    if (!sawForeground && nowMs >= graceUntilMs) {
      return new BankingWatchdogResult(
          true, "Banking app did not enter foreground", false, lastEventMs);
    }
    if (sawForeground
        && activeBankingActivities.isEmpty()
        && transientAuthStartedAtMs > 0L
        && (nowMs - transientAuthStartedAtMs) >= BANKING_A11Y_PAUSE_TRANSIENT_AUTH_MAX_MS) {
      return new BankingWatchdogResult(true, "Banking app closed", true, lastEventMs);
    }
    if (sawForeground && bankingStoppedAtMs > 0L && (nowMs - bankingStoppedAtMs) >= 600L) {
      return new BankingWatchdogResult(true, "Banking app closed", true, lastEventMs);
    }
    return new BankingWatchdogResult(false, "", sawForeground, lastEventMs);
  }

  public static boolean canUseBankingA11yPause(Context context) {
    if (context == null) {
      return false;
    }
    return hasWriteSecureSettingsPermission(context) && hasUsageStatsPermission(context);
  }

  public static boolean isBankingA11yPauseActive(Context context) {
    if (context == null) {
      return false;
    }
    SharedPreferences prefs = getPrefs(context);
    String activePkg = prefs.getString(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG, "");
    if (TextUtils.isEmpty(activePkg)) {
      return false;
    }
    long untilMs = prefs.getLong(KEY_BANKING_A11Y_PAUSE_UNTIL_MS, 0L);
    return System.currentTimeMillis() < untilMs && isBankingA11yPausePackage(context, activePkg);
  }

  public static String getActiveBankingA11yPausePackage(Context context) {
    if (!isBankingA11yPauseActive(context)) {
      return "";
    }
    return getPrefs(context).getString(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG, "");
  }

  public static synchronized boolean startBankingA11yPause(
      Context context, String bankingPkg, boolean preemptive, String reason) {
    if (context == null
        || !isBankingA11yPausePackage(context, bankingPkg)
        || !canUseBankingA11yPause(context)) {
      return false;
    }
    Context appCtx =
        context.getApplicationContext() != null ? context.getApplicationContext() : context;
    if (isBankingA11yPauseActive(appCtx)) {
      String curPkg = getPrefs(appCtx).getString(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG, "");
      if (bankingPkg.equals(curPkg)) {
        return true;
      }
      endBankingA11yPause(appCtx, "Switching banking session");
    }

    long now = System.currentTimeMillis();
    long untilMs = now + BANKING_A11Y_PAUSE_MAX_DURATION_MS;
    long graceMs =
        now
            + (preemptive
                ? BANKING_A11Y_PAUSE_PREEMPTIVE_GRACE_MS
                : BANKING_A11Y_PAUSE_LAUNCH_GRACE_MS);
    boolean initialSawFg = !preemptive && "Window launch".equals(reason);

    boolean pauseAll = isBankingA11yPauseAllServicesEnabled(appCtx);
    ComponentName cn = new ComponentName(appCtx, SelfControlAccessibilityService.class);
    String existing =
        Settings.Secure.getString(
            appCtx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    String remaining =
        pauseAll
            ? ""
            : removeComponentFromAccessibilityServicesList(
                existing, cn.flattenToString(), cn.flattenToShortString());

    boolean autoRetryEligible =
        "Launcher tap".equals(reason) || "Window launch".equals(reason);
    SharedPreferences prefs = getPrefs(appCtx);
    SharedPreferences.Editor editor =
        prefs
            .edit()
            .putString(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG, bankingPkg)
            .putLong(KEY_BANKING_A11Y_PAUSE_STARTED_MS, now)
            .putLong(KEY_BANKING_A11Y_PAUSE_UNTIL_MS, untilMs)
            .putLong(KEY_BANKING_A11Y_PAUSE_GRACE_UNTIL_MS, graceMs)
            .putBoolean(KEY_BANKING_A11Y_PAUSE_SAW_FG, initialSawFg)
            .putLong(KEY_BANKING_A11Y_PAUSE_LAST_EVENT_MS, 0L)
            .putBoolean(KEY_BANKING_A11Y_PAUSE_AUTO_RETRY_ELIGIBLE, autoRetryEligible)
            .putBoolean(KEY_BANKING_A11Y_PAUSE_AUTO_RETRIED, false);
    if (pauseAll && !TextUtils.isEmpty(existing)) {
      editor.putString(KEY_BANKING_A11Y_PAUSE_SAVED_SERVICES, existing);
    } else {
      editor.remove(KEY_BANKING_A11Y_PAUSE_SAVED_SERVICES);
    }
    editor.commit();

    SelfControlAccessibilityService.disableSelfForBankingPause();
    boolean wrote = writeEnabledAccessibilityServicesSetting(appCtx, remaining);
    if (!wrote) {
      prefs
          .edit()
          .remove(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG)
          .remove(KEY_BANKING_A11Y_PAUSE_STARTED_MS)
          .remove(KEY_BANKING_A11Y_PAUSE_UNTIL_MS)
          .remove(KEY_BANKING_A11Y_PAUSE_GRACE_UNTIL_MS)
          .remove(KEY_BANKING_A11Y_PAUSE_SAW_FG)
          .remove(KEY_BANKING_A11Y_PAUSE_LAST_EVENT_MS)
          .remove(KEY_BANKING_A11Y_PAUSE_AUTO_RETRY_ELIGIBLE)
          .remove(KEY_BANKING_A11Y_PAUSE_AUTO_RETRIED)
          .remove(KEY_BANKING_A11Y_PAUSE_SAVED_SERVICES)
          .commit();
      return false;
    }

    Log.i(
        TAG,
        "Started Banking Accessibility Pause for "
            + bankingPkg
            + " ("
            + reason
            + ", pauseAll="
            + pauseAll
            + ", remainingServices='"
            + remaining
            + "')");
    scheduleNextExactReconcileAlarm(appCtx);
    if (Util.SDK_INT >= VERSION_CODES.O) {
      DeviceAdminService.notifyBankingPauseStarted(appCtx);
    }
    return true;
  }

  public static boolean launchBankingAppSafelyAsync(
      final Activity activity, final String pkg, final boolean finishActivityAfterLaunch) {
    if (activity == null || activity.isFinishing() || TextUtils.isEmpty(pkg)) {
      return false;
    }
    if (!isBankingA11yPausePackage(activity, pkg)) {
      Toast.makeText(
              activity,
              getAppLabel(activity, pkg) + " is not in Banking / Sensitive Apps.",
              Toast.LENGTH_SHORT)
          .show();
      return false;
    }
    if (!canUseBankingA11yPause(activity)) {
      Toast.makeText(
              activity,
              "Grant WRITE_SECURE_SETTINGS and Usage Access first to auto-pause Accessibility.",
              Toast.LENGTH_LONG)
          .show();
      return false;
    }
    final Intent launchIntent = activity.getPackageManager().getLaunchIntentForPackage(pkg);
    if (launchIntent == null) {
      Toast.makeText(activity, "Unable to launch " + pkg, Toast.LENGTH_SHORT).show();
      return false;
    }
    if (!startBankingA11yPause(activity, pkg, false, "Direct safe launch")) {
      Toast.makeText(
              activity,
              "Could not pause Accessibility for " + getAppLabel(activity, pkg),
              Toast.LENGTH_SHORT)
          .show();
      return false;
    }
    launchIntent.addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

    final boolean pauseAll = isBankingA11yPauseAllServicesEnabled(activity);
    final Handler handler = new Handler(Looper.getMainLooper());
    final long startWaitElapsed = SystemClock.elapsedRealtime();
    final AtomicBoolean launched = new AtomicBoolean(false);
    final Runnable doLaunch =
        () -> {
          if (!launched.compareAndSet(false, true)) {
            return;
          }
          if (activity.isFinishing()
              || (Util.SDK_INT >= VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed())) {
            return;
          }
          try {
            long launchNow = System.currentTimeMillis();
            SharedPreferences p = getPrefs(activity);
            if (pkg.equals(p.getString(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG, ""))) {
              long newGrace = launchNow + BANKING_A11Y_PAUSE_LAUNCH_GRACE_MS;
              if (newGrace > p.getLong(KEY_BANKING_A11Y_PAUSE_GRACE_UNTIL_MS, 0L)) {
                p.edit().putLong(KEY_BANKING_A11Y_PAUSE_GRACE_UNTIL_MS, newGrace).apply();
              }
            }
            activity.startActivity(launchIntent);
            if (finishActivityAfterLaunch) {
              if (Util.SDK_INT >= VERSION_CODES.LOLLIPOP) {
                activity.finishAndRemoveTask();
              } else {
                activity.finish();
              }
              activity.overridePendingTransition(0, 0);
            }
          } catch (Exception e) {
            endBankingA11yPause(activity, "Launch failed");
            Toast.makeText(
                    activity, "Failed to open app: " + e.getMessage(), Toast.LENGTH_SHORT)
                .show();
            if (finishActivityAfterLaunch) {
              if (Util.SDK_INT >= VERSION_CODES.LOLLIPOP) {
                activity.finishAndRemoveTask();
              } else {
                activity.finish();
              }
              activity.overridePendingTransition(0, 0);
            }
          }
        };
    final Runnable pollUnbind =
        new Runnable() {
          @Override
          public void run() {
            if (launched.get()
                || activity.isFinishing()
                || (Util.SDK_INT >= VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed())) {
              return;
            }
            boolean unbindConfirmed = isBankingA11yUnbindConfirmed(activity, pauseAll);
            long elapsed = SystemClock.elapsedRealtime() - startWaitElapsed;
            if (unbindConfirmed) {
              handler.postDelayed(doLaunch, 120L);
            } else if (elapsed >= 1_200L) {
              doLaunch.run();
            } else {
              handler.postDelayed(this, 20L);
            }
          }
        };
    handler.postDelayed(pollUnbind, 20L);
    return true;
  }

  private static boolean isBankingA11yUnbindConfirmed(Context context, boolean pauseAll) {
    if (SelfControlAccessibilityService.isServiceConnected()) {
      return false;
    }
    try {
      android.view.accessibility.AccessibilityManager am =
          (android.view.accessibility.AccessibilityManager)
              context.getSystemService(Context.ACCESSIBILITY_SERVICE);
      if (am == null) {
        return true;
      }
      List<android.accessibilityservice.AccessibilityServiceInfo> enabled =
          am.getEnabledAccessibilityServiceList(
              android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
      boolean noOtherServices = pauseAll || getOtherEnabledAccessibilityServices(context).isEmpty();
      if (noOtherServices) {
        return (enabled == null || enabled.isEmpty()) && !am.isEnabled();
      }
      if (enabled == null || enabled.isEmpty()) {
        return true;
      }
      String selfPkg = context.getPackageName();
      for (android.accessibilityservice.AccessibilityServiceInfo asi : enabled) {
        if (asi == null) {
          continue;
        }
        ServiceInfo si = asi.getResolveInfo() != null ? asi.getResolveInfo().serviceInfo : null;
        if (si != null && selfPkg.equals(si.packageName)) {
          return false;
        }
        String id = asi.getId();
        if (id != null && id.startsWith(selfPkg + "/")) {
          return false;
        }
      }
      return true;
    } catch (Exception e) {
      return true;
    }
  }

  public static synchronized void endBankingA11yPause(Context context, String reason) {
    if (context == null) {
      return;
    }
    Context appCtx =
        context.getApplicationContext() != null ? context.getApplicationContext() : context;
    SharedPreferences prefs = getPrefs(appCtx);
    String activePkg = prefs.getString(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG, "");
    if (TextUtils.isEmpty(activePkg)) {
      return;
    }
    String savedServices = prefs.getString(KEY_BANKING_A11Y_PAUSE_SAVED_SERVICES, "");
    prefs
        .edit()
        .remove(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG)
        .remove(KEY_BANKING_A11Y_PAUSE_STARTED_MS)
        .remove(KEY_BANKING_A11Y_PAUSE_UNTIL_MS)
        .remove(KEY_BANKING_A11Y_PAUSE_GRACE_UNTIL_MS)
        .remove(KEY_BANKING_A11Y_PAUSE_SAW_FG)
        .remove(KEY_BANKING_A11Y_PAUSE_LAST_EVENT_MS)
        .remove(KEY_BANKING_A11Y_PAUSE_AUTO_RETRY_ELIGIBLE)
        .remove(KEY_BANKING_A11Y_PAUSE_AUTO_RETRIED)
        .remove(KEY_BANKING_A11Y_PAUSE_SAVED_SERVICES)
        .commit();

    Log.i(TAG, "Ended Banking Accessibility Pause for " + activePkg + " (" + reason + ")");
    if (!TextUtils.isEmpty(savedServices)) {
      String current =
          Settings.Secure.getString(
              appCtx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
      ComponentName cn = new ComponentName(appCtx, SelfControlAccessibilityService.class);
      String restored =
          mergeAccessibilityServicesLists(
              mergeAccessibilityServicesLists(current, savedServices), cn.flattenToString());
      writeEnabledAccessibilityServicesSetting(appCtx, restored);
    }
    tryAutoReEnableAccessibilityService(appCtx, true);
    scheduleNextExactReconcileAlarm(appCtx);
    if (Util.SDK_INT >= VERSION_CODES.O) {
      DeviceAdminService.notifyBankingPauseEnded(appCtx);
    }
  }

  public static boolean checkBankingA11yPauseWatchdog(Context context) {
    if (context == null) {
      return false;
    }
    Context appCtx =
        context.getApplicationContext() != null ? context.getApplicationContext() : context;
    SharedPreferences prefs = getPrefs(appCtx);
    String activePkg = prefs.getString(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG, "");
    if (TextUtils.isEmpty(activePkg)) {
      return false;
    }
    if (!isBankingA11yPausePackage(appCtx, activePkg) || !hasUsageStatsPermission(appCtx)) {
      endBankingA11yPause(appCtx, "Missing eligibility or Usage Access");
      return false;
    }
    PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
    if (pm != null && !pm.isInteractive()) {
      endBankingA11yPause(appCtx, "Screen off");
      return false;
    }

    long now = System.currentTimeMillis();
    long startedMs = prefs.getLong(KEY_BANKING_A11Y_PAUSE_STARTED_MS, now);
    long untilMs = prefs.getLong(KEY_BANKING_A11Y_PAUSE_UNTIL_MS, now);
    long graceMs = prefs.getLong(KEY_BANKING_A11Y_PAUSE_GRACE_UNTIL_MS, now);
    boolean prevSawFg = prefs.getBoolean(KEY_BANKING_A11Y_PAUSE_SAW_FG, false);
    long prevLastEventMs = prefs.getLong(KEY_BANKING_A11Y_PAUSE_LAST_EVENT_MS, 0L);

    if (now >= untilMs) {
      endBankingA11yPause(appCtx, "Max banking session timer expired");
      return false;
    }
    if (now < startedMs) {
      // Waiting for a scheduled clean auto-retry launch after Accessibility unbind settles.
      return true;
    }

    List<BankingWatchdogEvent> events = new ArrayList<>();
    try {
      UsageStatsManager usm =
          (UsageStatsManager) appCtx.getSystemService(Context.USAGE_STATS_SERVICE);
      if (usm != null) {
        UsageEvents ue = usm.queryEvents(Math.max(0L, startedMs - 2_500L), now);
        if (ue != null) {
          UsageEvents.Event ev = new UsageEvents.Event();
          while (ue.hasNextEvent()) {
            ue.getNextEvent(ev);
            events.add(
                new BankingWatchdogEvent(
                    ev.getEventType(),
                    ev.getPackageName(),
                    ev.getClassName(),
                    0,
                    ev.getTimeStamp()));
          }
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Error querying UsageEvents in banking pause watchdog", e);
    }

    BankingWatchdogResult res =
        evaluateBankingWatchdogEvents(
            activePkg,
            appCtx.getPackageName(),
            getInstalledLauncherPackages(appCtx),
            startedMs,
            graceMs,
            untilMs,
            prevSawFg,
            prevLastEventMs,
            now,
            events);
    boolean retryEligible = prefs.getBoolean(KEY_BANKING_A11Y_PAUSE_AUTO_RETRY_ELIGIBLE, false);
    boolean alreadyRetried = prefs.getBoolean(KEY_BANKING_A11Y_PAUSE_AUTO_RETRIED, false);
    boolean recentStartupCrash =
        retryEligible
            && !alreadyRetried
            && hasRecentStartupCrashInEvents(activePkg, startedMs, events);
    if (res.shouldEnd) {
      Set<String> browserPkgs = new HashSet<>(getCachedInstalledBrowsers(appCtx));
      browserPkgs.addAll(getAllKnownUnmanagedBrowsers(appCtx));
      if (shouldAutoRetryCrashedBankingLaunch(
              retryEligible,
              alreadyRetried,
              res.sawForeground || recentStartupCrash,
              startedMs,
              now,
              res.endReason,
              appCtx.getPackageName(),
              browserPkgs)
          && scheduleBankingAutoRetryOnce(
              appCtx, activePkg, Math.max(now, res.lastEventMs))) {
        return true;
      }
      endBankingA11yPause(appCtx, res.endReason);
      return false;
    }
    if (recentStartupCrash
        && !res.sawForeground
        && (now - startedMs) >= 400L
        && (now - startedMs) <= BANKING_A11Y_PAUSE_AUTO_RETRY_WINDOW_MS
        && scheduleBankingAutoRetryOnce(appCtx, activePkg, Math.max(now, res.lastEventMs))) {
      return true;
    }
    if (res.sawForeground != prevSawFg || res.lastEventMs != prevLastEventMs) {
      prefs
          .edit()
          .putBoolean(KEY_BANKING_A11Y_PAUSE_SAW_FG, res.sawForeground)
          .putLong(KEY_BANKING_A11Y_PAUSE_LAST_EVENT_MS, res.lastEventMs)
          .apply();
    }
    return true;
  }

  private static synchronized boolean scheduleBankingAutoRetryOnce(
      final Context appCtx, final String activePkg, final long crashLastEventMs) {
    SharedPreferences prefs = getPrefs(appCtx);
    if (!activePkg.equals(prefs.getString(KEY_BANKING_A11Y_PAUSE_ACTIVE_PKG, ""))
        || prefs.getBoolean(KEY_BANKING_A11Y_PAUSE_AUTO_RETRIED, false)) {
      return false;
    }
    final Intent launchIntent = appCtx.getPackageManager().getLaunchIntentForPackage(activePkg);
    if (launchIntent == null) {
      return false;
    }
    launchIntent.addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

    final long now = System.currentTimeMillis();
    final long pendingStartMs = Math.max(now + 1_200L, crashLastEventMs + 250L);
    prefs
        .edit()
        .putBoolean(KEY_BANKING_A11Y_PAUSE_AUTO_RETRIED, true)
        .putLong(KEY_BANKING_A11Y_PAUSE_STARTED_MS, pendingStartMs)
        .putLong(
            KEY_BANKING_A11Y_PAUSE_GRACE_UNTIL_MS,
            pendingStartMs + BANKING_A11Y_PAUSE_LAUNCH_GRACE_MS)
        .putBoolean(KEY_BANKING_A11Y_PAUSE_SAW_FG, false)
        .putLong(KEY_BANKING_A11Y_PAUSE_LAST_EVENT_MS, 0L)
        .commit();

    Log.i(
        TAG,
        "Banking app "
            + activePkg
            + " exited within startup race window; waiting for clean Accessibility unbind to"
            + " auto-retry once");

    final boolean pauseAll = isBankingA11yPauseAllServicesEnabled(appCtx);
    final Handler handler = new Handler(Looper.getMainLooper());
    final long waitStartElapsed = SystemClock.elapsedRealtime();
    final AtomicBoolean launched = new AtomicBoolean(false);
    final Runnable doRetryLaunch =
        () -> {
          if (!launched.compareAndSet(false, true)) {
            return;
          }
          if (!isBankingA11yPauseActive(appCtx)
              || !activePkg.equals(getActiveBankingA11yPausePackage(appCtx))) {
            return;
          }
          PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
          if (pm != null && !pm.isInteractive()) {
            endBankingA11yPause(appCtx, "Screen off before auto-retry");
            return;
          }
          long launchNow = Math.max(System.currentTimeMillis(), crashLastEventMs + 250L);
          getPrefs(appCtx)
              .edit()
              .putLong(KEY_BANKING_A11Y_PAUSE_STARTED_MS, launchNow)
              .putLong(
                  KEY_BANKING_A11Y_PAUSE_GRACE_UNTIL_MS,
                  launchNow + BANKING_A11Y_PAUSE_LAUNCH_GRACE_MS)
              .putBoolean(KEY_BANKING_A11Y_PAUSE_SAW_FG, false)
              .putLong(KEY_BANKING_A11Y_PAUSE_LAST_EVENT_MS, 0L)
              .commit();
          try {
            appCtx.startActivity(launchIntent);
            Log.i(TAG, "Auto-retried Banking app launch cleanly after unbind: " + activePkg);
            if (Util.SDK_INT >= VERSION_CODES.O) {
              DeviceAdminService.notifyBankingPauseStarted(appCtx);
            }
          } catch (Exception e) {
            Log.w(TAG, "Auto-retry banking launch failed for " + activePkg, e);
            endBankingA11yPause(appCtx, "Auto-retry launch failed");
          }
        };
    final Runnable pollUnbind =
        new Runnable() {
          @Override
          public void run() {
            if (launched.get()
                || !isBankingA11yPauseActive(appCtx)
                || !activePkg.equals(getActiveBankingA11yPausePackage(appCtx))) {
              return;
            }
            boolean unbindConfirmed = isBankingA11yUnbindConfirmed(appCtx, pauseAll);
            long elapsed = SystemClock.elapsedRealtime() - waitStartElapsed;
            long minWaitMs = Math.max(120L, (crashLastEventMs + 250L) - System.currentTimeMillis());
            if (unbindConfirmed || elapsed >= 800L) {
              handler.postDelayed(doRetryLaunch, minWaitMs);
            } else {
              handler.postDelayed(this, 20L);
            }
          }
        };
    handler.postDelayed(pollUnbind, 20L);
    return true;
  }

  public static boolean isSafeAppsDomainOnlyEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_SAFE_APPS_DOMAIN_ONLY, true);
  }

  public static void setSafeAppsDomainOnlyEnabledDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_SAFE_APPS_DOMAIN_ONLY, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_SAFE_APPS_DOMAIN_ONLY);
  }

  public static boolean isScrubEditableTextEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_SCRUB_EDITABLE_TEXT, true);
  }

  public static void setScrubEditableTextEnabledDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_SCRUB_EDITABLE_TEXT, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_SCRUB_EDITABLE_TEXT);
  }

  public static boolean isLockoutOverlayEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_LOCKOUT_OVERLAY_ENABLED, true);
  }

  public static void setLockoutOverlayEnabledDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_LOCKOUT_OVERLAY_ENABLED, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_LOCKOUT_OVERLAY);
  }

  // --- Configurable Unlock Pause (0s..60s) & Reminder Note ---

  /** Clamps pause duration to [0..60] seconds and rounds to the nearest 5-second step. */
  public static int normalizeUnlockPauseSeconds(int rawSeconds) {
    int clamped = Math.max(MIN_UNLOCK_PAUSE_SECONDS, Math.min(MAX_UNLOCK_PAUSE_SECONDS, rawSeconds));
    return ((clamped + 2) / UNLOCK_PAUSE_STEP_SECONDS) * UNLOCK_PAUSE_STEP_SECONDS;
  }

  /** Strips control characters, collapses whitespace, trims, and caps at 280 chars. */
  public static String sanitizeCommitmentNote(String raw) {
    if (raw == null) {
      return "";
    }
    StringBuilder sb = new StringBuilder(raw.length());
    boolean prevSpace = false;
    for (int i = 0; i < raw.length(); i++) {
      char c = raw.charAt(i);
      if (c == '\r' || c == '\n' || c == '\t' || c < 0x20 || c == 0x7F || Character.isWhitespace(c)) {
        if (!prevSpace && sb.length() > 0) {
          sb.append(' ');
          prevSpace = true;
        }
      } else {
        sb.append(c);
        prevSpace = false;
      }
    }
    String cleaned = sb.toString().trim();
    if (cleaned.length() > MAX_COMMITMENT_NOTE_LENGTH) {
      cleaned = cleaned.substring(0, MAX_COMMITMENT_NOTE_LENGTH).trim();
    }
    return cleaned;
  }

  public static boolean isUnlockPauseConfigTighter(
      int oldSeconds, boolean oldCriticalOnly, int newSeconds, boolean newCriticalOnly) {
    int oldSec = normalizeUnlockPauseSeconds(oldSeconds);
    int newSec = normalizeUnlockPauseSeconds(newSeconds);
    if (oldSec == 0) {
      return true;
    }
    if (newSec < oldSec) {
      return false;
    }
    if (!oldCriticalOnly && newCriticalOnly) {
      return false;
    }
    return true;
  }

  public static boolean shouldRequireUnlockPause(
      int pauseSeconds, boolean criticalOnly, boolean isActionCritical) {
    int sec = normalizeUnlockPauseSeconds(pauseSeconds);
    return sec > 0 && (!criticalOnly || isActionCritical);
  }

  public static boolean isActionCriticalForUnlockPause(String actionType, String targetKey) {
    if (actionType == null) {
      return false;
    }
    switch (actionType) {
      case ACTION_TYPE_EMERGENCY_RESET:
      case ACTION_TYPE_REMOVE_DEVICE_OWNER:
      case ACTION_TYPE_TRANSFER_OWNERSHIP:
      case ACTION_TYPE_RESTORE_BACKUP:
      case ACTION_TYPE_SET_DELAY:
      case ACTION_TYPE_SET_INSTANT_TIGHTENING:
      case ACTION_TYPE_SET_BASELINE_FLOOR:
      case ACTION_TYPE_SET_BASELINE_POLICIES:
      case ACTION_TYPE_SET_UNLOCK_PAUSE:
      case ACTION_TYPE_CLEAR_PASSCODE:
      case ACTION_TYPE_SET_ACCOUNTABILITY_ALERTS:
      case ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE:
      case ACTION_TYPE_SET_BUILTIN_ADULT_PACK:
      case ACTION_TYPE_SET_PRIVATE_DNS:
      case ACTION_TYPE_SET_BROWSER_DOH:
      case ACTION_TYPE_SET_VPN_GUARD:
      case ACTION_TYPE_SET_USER_RESTRICTION:
      case ACTION_TYPE_SET_INSTALL_MODE:
      case ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS:
      case ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS:
      case ACTION_TYPE_SET_LOCK_A11Y_INSTALLED_APPS:
      case ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS:
      case ACTION_TYPE_SET_A11Y_SAFE_MODE_GUARD:
      case ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD:
      case ACTION_TYPE_SET_PROTECTED_COMPANIONS:
      case ACTION_TYPE_SET_LOCKOUT_OVERLAY:
        return true;
      default:
        return false;
    }
  }

  public static boolean isPendingChangeCriticalForUnlockPause(PendingChange change) {
    return change != null && isActionCriticalForUnlockPause(change.actionType, change.targetKey);
  }

  public static int getUnlockPauseSeconds(Context context) {
    return normalizeUnlockPauseSeconds(
        getPrefs(context).getInt(KEY_UNLOCK_PAUSE_SECONDS, DEFAULT_UNLOCK_PAUSE_SECONDS));
  }

  public static boolean isUnlockPauseCriticalOnly(Context context) {
    return getPrefs(context).getBoolean(KEY_UNLOCK_PAUSE_CRITICAL_ONLY, true);
  }

  public static String getCommitmentNote(Context context) {
    return sanitizeCommitmentNote(getPrefs(context).getString(KEY_COMMITMENT_NOTE, ""));
  }

  public static void setUnlockPauseConfigDirect(
      Context context, int seconds, boolean criticalOnly) {
    getPrefs(context)
        .edit()
        .putInt(KEY_UNLOCK_PAUSE_SECONDS, normalizeUnlockPauseSeconds(seconds))
        .putBoolean(KEY_UNLOCK_PAUSE_CRITICAL_ONLY, criticalOnly)
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_UNLOCK_PAUSE);
  }

  public static void setCommitmentNoteDirect(Context context, String note) {
    getPrefs(context).edit().putString(KEY_COMMITMENT_NOTE, sanitizeCommitmentNote(note)).apply();
  }

  /** Clamps the base Block Page penalty wait time to safe bounds [1s..120s]. */
  public static int clampBlockPageBaseDelaySeconds(int seconds) {
    return Math.max(
        MIN_BLOCK_PAGE_BASE_DELAY_SECONDS,
        Math.min(MAX_BLOCK_PAGE_BASE_DELAY_SECONDS, seconds));
  }

  public static int getBlockPageBaseDelaySeconds(Context context) {
    int stored =
        getPrefs(context)
            .getInt(KEY_BLOCK_PAGE_BASE_DELAY_SECONDS, DEFAULT_BLOCK_PAGE_BASE_DELAY_SECONDS);
    return clampBlockPageBaseDelaySeconds(stored);
  }

  public static void setBlockPageBaseDelaySecondsDirect(Context context, int seconds) {
    getPrefs(context)
        .edit()
        .putInt(KEY_BLOCK_PAGE_BASE_DELAY_SECONDS, clampBlockPageBaseDelaySeconds(seconds))
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_BLOCK_PAGE_DELAY_SECONDS);
  }

  /** Tightening means making the mandatory base wait at least as long as the current value. */
  public static boolean isBlockPageDelayTightening(int oldSeconds, int newSeconds) {
    return clampBlockPageBaseDelaySeconds(newSeconds)
        >= clampBlockPageBaseDelaySeconds(oldSeconds);
  }

  public static boolean isBrowserScrollSyncLockEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_BROWSER_SCROLL_SYNC_LOCK, true);
  }

  public static void setBrowserScrollSyncLockDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_BROWSER_SCROLL_SYNC_LOCK, enabled).apply();
    removePendingChange(context, ACTION_TYPE_SET_BROWSER_SCROLL_SYNC_LOCK);
  }

  public static final Set<String> DEFAULT_HIGH_RISK_UGC_PACKAGES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "org.telegram.messenger",
                  "org.telegram.messenger.web",
                  "org.telegram.plus",
                  "org.thunderdog.challegram",
                  "nekox.messenger",
                  "org.telegram.messenger.beta",
                  "com.discord",
                  "com.aliucord",
                  "com.vendetta",
                  "com.reddit.frontpage",
                  "com.rubenmayayo.reddit",
                  "me.ccrama.redditslide",
                  "org.quantumbadger.redreader",
                  "com.laurencedawson.reddit_sync",
                  "com.andrewshu.android.reddit",
                  "ml.docilealligator.infinityforreddit",
                  "com.twitter.android",
                  "com.twitter.android.lite",
                  "com.instagram.android",
                  "com.instagram.barcelona",
                  "com.instagram.lite",
                  "com.zhiliaoapp.musically",
                  "com.zhiliaoapp.musically.go",
                  "com.ss.android.ugc.trill",
                  "com.snapchat.android",
                  "com.facebook.katana",
                  "com.facebook.lite",
                  "com.tumblr",
                  "com.pinterest",
                  "tv.twitch.android.app",
                  "com.kick.app",
                  "com.google.android.youtube",
                  "app.revanced.android.youtube",
                  "com.vanced.android.youtube",
                  "org.schabi.newpipe",
                  "com.valvesoftware.android.steam.community")));

  public static final int APP_SHIELD_MODE_SMART = 0;
  public static final int APP_SHIELD_MODE_STRICT = 1;
  public static final int APP_SHIELD_MODE_CUSTOM = 2;

  public static final int APP_TIER_FULL_SCAN = 1;
  public static final int APP_TIER_WEB_ONLY = 2;
  public static final int APP_TIER_EXEMPT = 3;

  public static boolean isBrowserPackage(String pkg) {
    if (pkg == null || pkg.isEmpty()) {
      return false;
    }
    for (String managed : BROWSER_AND_WEBVIEW_PACKAGES) {
      if (pkg.equalsIgnoreCase(managed)) {
        return true;
      }
    }
    for (String unmanaged : KNOWN_UNMANAGED_OR_PROXY_BROWSERS) {
      if (pkg.equalsIgnoreCase(unmanaged)) {
        return true;
      }
    }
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

  public static int getAppShieldMode(Context context) {
    return getPrefs(context).getInt(KEY_APP_SHIELD_MODE, APP_SHIELD_MODE_SMART);
  }

  public static void setAppShieldModeDirect(Context context, int mode) {
    getPrefs(context).edit().putInt(KEY_APP_SHIELD_MODE, mode).apply();
    getPrefs(context)
        .edit()
        .putBoolean(KEY_SMART_APP_SHIELD_ENABLED, mode != APP_SHIELD_MODE_STRICT)
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_APP_SHIELD_MODE);
  }

  public static int getDefaultUncategorizedTier(Context context) {
    return getPrefs(context).getInt(KEY_DEFAULT_UNCATEGORIZED_TIER, APP_TIER_WEB_ONLY);
  }

  public static void setDefaultUncategorizedTierDirect(Context context, int tier) {
    getPrefs(context).edit().putInt(KEY_DEFAULT_UNCATEGORIZED_TIER, tier).apply();
    removePendingChange(context, ACTION_TYPE_SET_DEFAULT_UNCATEGORIZED_TIER);
  }

  public static Set<String> getCustomTierFullScanPackages(Context context) {
    Set<String> set = getPrefs(context).getStringSet(KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES, null);
    if (set == null) {
      return new HashSet<>(DEFAULT_HIGH_RISK_UGC_PACKAGES);
    }
    return new HashSet<>(set);
  }

  public static void setCustomTierFullScanPackagesDirect(Context context, Set<String> packages) {
    Set<String> safePackages = packages != null ? new HashSet<>(packages) : Collections.emptySet();
    getPrefs(context)
        .edit()
        .putStringSet(KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES, new HashSet<>(safePackages))
        .apply();
  }

  public static Set<String> getCustomTierWebOnlyPackages(Context context) {
    Set<String> set = getPrefs(context).getStringSet(KEY_CUSTOM_TIER_WEB_ONLY_PACKAGES, null);
    if (set == null) {
      return Collections.emptySet();
    }
    return new HashSet<>(set);
  }

  public static void setCustomTierWebOnlyPackagesDirect(Context context, Set<String> packages) {
    Set<String> safePackages = packages != null ? new HashSet<>(packages) : Collections.emptySet();
    getPrefs(context)
        .edit()
        .putStringSet(KEY_CUSTOM_TIER_WEB_ONLY_PACKAGES, new HashSet<>(safePackages))
        .apply();
  }

  public static void setCustomTierPackagesDirect(
      Context context, Set<String> fullScan, Set<String> webOnly) {
    Set<String> safeFull = fullScan != null ? new HashSet<>(fullScan) : Collections.emptySet();
    Set<String> safeWeb = webOnly != null ? new HashSet<>(webOnly) : Collections.emptySet();
    getPrefs(context)
        .edit()
        .putStringSet(KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES, new HashSet<>(safeFull))
        .putStringSet(KEY_CUSTOM_TIER_WEB_ONLY_PACKAGES, new HashSet<>(safeWeb))
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES);
  }

  public static boolean isPrivateCommunicationApp(String packageName) {
    if (TextUtils.isEmpty(packageName)) {
      return false;
    }
    return packageName.equals("com.whatsapp")
        || packageName.equals("com.whatsapp.w4b")
        || packageName.equals("org.thoughtcrime.securesms")
        || packageName.equals("com.google.android.apps.messaging")
        || packageName.equals("com.samsung.android.messaging")
        || packageName.equals("com.facebook.orca")
        || packageName.equals("com.viber.voip")
        || packageName.equals("ch.protonmail.android")
        || packageName.equals("com.google.android.gm")
        || packageName.equals("com.microsoft.office.outlook")
        || packageName.equals("com.slack")
        || packageName.equals("com.microsoft.teams")
        || packageName.equals("com.skype.raider");
  }

  public static int getAutoDetectedTier(Context context, String packageName) {
    if (TextUtils.isEmpty(packageName)) {
      return APP_TIER_WEB_ONLY;
    }
    if (isBrowserPackage(packageName)) {
      return APP_TIER_FULL_SCAN;
    }
    if (DEFAULT_HIGH_RISK_UGC_PACKAGES.contains(packageName)) {
      return APP_TIER_FULL_SCAN;
    }
    if (isPrivateCommunicationApp(packageName)) {
      return APP_TIER_WEB_ONLY;
    }
    try {
      PackageManager pm = context.getPackageManager();
      ApplicationInfo ai = pm.getApplicationInfo(packageName, 0);
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        int cat = ai.category;
        if (cat == ApplicationInfo.CATEGORY_SOCIAL
            || cat == ApplicationInfo.CATEGORY_NEWS
            || cat == ApplicationInfo.CATEGORY_VIDEO
            || cat == ApplicationInfo.CATEGORY_IMAGE) {
          return APP_TIER_FULL_SCAN;
        }
        if (cat == ApplicationInfo.CATEGORY_PRODUCTIVITY
            || cat == ApplicationInfo.CATEGORY_MAPS
            || cat == ApplicationInfo.CATEGORY_AUDIO
            || cat == ApplicationInfo.CATEGORY_GAME) {
          return APP_TIER_WEB_ONLY;
        }
      }
      if (pm.checkPermission(android.Manifest.permission.INTERNET, packageName)
          != PackageManager.PERMISSION_GRANTED) {
        return APP_TIER_WEB_ONLY;
      }
    } catch (Throwable ignored) {
    }
    return getDefaultUncategorizedTier(context);
  }

  static int resolveEffectiveAppTier(
      String packageName,
      int mode,
      Set<String> exemptPackages,
      Set<String> customWebPackages,
      Set<String> customFullPackages,
      boolean hasCustomFullPref,
      Set<String> highRiskUgcPackages,
      boolean isPrivateCommApp,
      boolean isBrowserApp,
      int autoDetectedTier) {
    if (packageName == null || packageName.isEmpty()) {
      return APP_TIER_WEB_ONLY;
    }
    // Tier 3 (Trusted Exempt): completely skips Accessibility screen & mini-browser scanning
    if (exemptPackages != null && exemptPackages.contains(packageName)) {
      return APP_TIER_EXEMPT;
    }

    // Explicit per-app tier overrides now apply seamlessly across BOTH Smart & Strict modes.
    if (customWebPackages != null && customWebPackages.contains(packageName)) {
      return APP_TIER_WEB_ONLY;
    }
    if (hasCustomFullPref
        && customFullPackages != null
        && customFullPackages.contains(packageName)) {
      return APP_TIER_FULL_SCAN;
    }

    if (mode == APP_SHIELD_MODE_STRICT) {
      return APP_TIER_FULL_SCAN;
    }

    // Smart Mode (including legacy Custom mode migrated onto Smart + per-app overrides):
    if (isPrivateCommApp) {
      return APP_TIER_WEB_ONLY;
    }
    if (isBrowserApp) {
      return APP_TIER_FULL_SCAN;
    }
    if (highRiskUgcPackages != null && highRiskUgcPackages.contains(packageName)) {
      return APP_TIER_FULL_SCAN;
    }
    return autoDetectedTier;
  }

  public static int getEffectiveAppTier(Context context, String packageName) {
    if (TextUtils.isEmpty(packageName)) {
      return APP_TIER_WEB_ONLY;
    }
    SharedPreferences prefs = getPrefs(context);
    int mode = getAppShieldMode(context);
    boolean isPrivateComm = isPrivateCommunicationApp(packageName);
    boolean isBrowser = isBrowserPackage(packageName);
    int autoDetected = getAutoDetectedTier(context, packageName);
    return resolveEffectiveAppTier(
        packageName,
        mode,
        getKeywordExemptPackages(context),
        getCustomTierWebOnlyPackages(context),
        prefs.contains(KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES)
            ? getCustomTierFullScanPackages(context)
            : null,
        prefs.contains(KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES),
        getHighRiskUgcPackages(context),
        isPrivateComm,
        isBrowser,
        autoDetected);
  }

  public static boolean isSmartAppShieldEnabled(Context context) {
    return getAppShieldMode(context) != APP_SHIELD_MODE_STRICT;
  }

  public static void setSmartAppShieldEnabledDirect(Context context, boolean enabled) {
    setAppShieldModeDirect(context, enabled ? APP_SHIELD_MODE_SMART : APP_SHIELD_MODE_STRICT);
  }

  public static Set<String> getHighRiskUgcPackages(Context context) {
    Set<String> set = getPrefs(context).getStringSet(KEY_HIGH_RISK_UGC_PACKAGES, null);
    if (set == null) {
      return new HashSet<>(DEFAULT_HIGH_RISK_UGC_PACKAGES);
    }
    return new HashSet<>(set);
  }

  public static void setHighRiskUgcPackagesDirect(Context context, Set<String> packages) {
    Set<String> safePackages = packages != null ? new HashSet<>(packages) : Collections.emptySet();
    getPrefs(context)
        .edit()
        .putStringSet(KEY_HIGH_RISK_UGC_PACKAGES, new HashSet<>(safePackages))
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_HIGH_RISK_UGC_PACKAGES);
  }

  public static boolean isHighRiskUgcPackage(Context context, String packageName) {
    if (TextUtils.isEmpty(packageName) || isPrivateCommunicationApp(packageName)) {
      return false;
    }
    return getHighRiskUgcPackages(context).contains(packageName);
  }

  public static void resetAppShieldTiersToDefaults(Context context) {
    getPrefs(context)
        .edit()
        .putInt(KEY_APP_SHIELD_MODE, APP_SHIELD_MODE_SMART)
        .putBoolean(KEY_SMART_APP_SHIELD_ENABLED, true)
        .putInt(KEY_DEFAULT_UNCATEGORIZED_TIER, APP_TIER_WEB_ONLY)
        .putStringSet(KEY_HIGH_RISK_UGC_PACKAGES, new HashSet<>(DEFAULT_HIGH_RISK_UGC_PACKAGES))
        .putStringSet(
            KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES, new HashSet<>(DEFAULT_HIGH_RISK_UGC_PACKAGES))
        .putStringSet(KEY_CUSTOM_TIER_WEB_ONLY_PACKAGES, Collections.emptySet())
        .apply();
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
      "com.google.android.apps.tasks",
      // Samsung Notes & Tools
      "com.samsung.android.app.notes",
      "com.samsung.android.app.notes.addons",
      // Xiaomi / MIUI Notes
      "com.miui.notes",
      // OPPO / ColorOS / OnePlus Notes
      "com.coloros.note",
      "com.oppo.quicknote",
      "com.oneplus.note",
      // Huawei / Honor Notes
      "com.huawei.notepad",
      "com.hihonor.notepad",
      // Microsoft Office & To Do
      "com.microsoft.office.officehubrow",
      "com.microsoft.office.word",
      "com.microsoft.office.excel",
      "com.microsoft.office.powerpoint",
      "com.microsoft.office.onenote",
      "com.microsoft.office.outlook",
      "com.microsoft.todos",
      "com.adobe.reader",
      // Notes, Knowledge Base & Study
      "notion.id",
      "md.obsidian",
      "com.evernote",
      "com.ichi2.anki",
      "net.cozic.joplin",
      "com.automattic.simplenote",
      "com.standardnotes",
      "com.ticktick.task",
      "com.todoist",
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
    Set<String> cached = sCachedBlockedInAppWebViewPackages;
    if (cached != null) {
      return cached;
    }
    Set<String> immutable =
        Collections.unmodifiableSet(
            new HashSet<>(
                getPrefs(context)
                    .getStringSet(KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES, Collections.emptySet())));
    sCachedBlockedInAppWebViewPackages = immutable;
    return immutable;
  }

  public static void setBlockedInAppWebViewPackagesDirect(Context context, Set<String> packages) {
    Set<String> safePackages = packages != null ? new HashSet<>(packages) : Collections.emptySet();
    getPrefs(context)
        .edit()
        .putStringSet(KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES, new HashSet<>(safePackages))
        .apply();
    sCachedBlockedInAppWebViewPackages = null;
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

  public static final String STAT_CATEGORY_URL = "url";
  public static final String STAT_CATEGORY_KEYWORD = "keyword";
  public static final String STAT_CATEGORY_ELEMENT = "element";
  public static final String STAT_CATEGORY_APP = "app";

  /** Classifies a block reason string into one of the four local counter buckets. */
  public static String classifyBlockEventCategory(String reason) {
    if (reason == null) {
      return STAT_CATEGORY_APP;
    }
    String lower = reason.toLowerCase(Locale.US);
    if (lower.contains("custom element") || lower.contains("element") || lower.contains("switch") || lower.contains("orange") || lower.contains("trap")) {
      return STAT_CATEGORY_ELEMENT;
    }
    if (lower.contains("domain") || lower.contains("url") || lower.contains("search engine") || lower.contains("safesearch") || lower.contains("incognito")) {
      return STAT_CATEGORY_URL;
    }
    if (lower.contains("keyword") || lower.contains("symbol") || lower.contains("phrase") || lower.contains("shorts") || lower.contains("reels") || lower.contains("telegram")) {
      return STAT_CATEGORY_KEYWORD;
    }
    if (lower.contains("pack") || lower.contains("browser") || lower.contains("webview") || lower.contains("youtube")) {
      return STAT_CATEGORY_URL;
    }
    return STAT_CATEGORY_APP;
  }

  /**
   * Pure helper checking whether at least one content, focus, or anti-tamper policy flag is active.
   */
  public static boolean hasAnyActivePolicyFlags(
      boolean builtinPack,
      boolean customContentOrUrls,
      boolean dnsOrDoh,
      boolean browserRestrictions,
      boolean accessibilityFeatures,
      boolean focusOrSessions,
      boolean hardeningOrRestrictions) {
    return builtinPack
        || customContentOrUrls
        || dnsOrDoh
        || browserRestrictions
        || accessibilityFeatures
        || focusOrSessions
        || hardeningOrRestrictions;
  }

  /**
   * Returns true if the user has configured at least one active protection policy, content filter,
   * browser guard, focus session, or device hardening restriction.
   */
  public static boolean hasAnyActiveSelfControlPolicies(Context context) {
    if (context == null) {
      return false;
    }
    boolean builtinPack = isBuiltinAdultPackEnabled(context);
    boolean customContentOrUrls =
        !getBlockedKeywords(context).isEmpty()
            || !getBrowserUrlBlocklist(context).isEmpty()
            || !getCascadeBlockedSites(context).isEmpty();
    boolean dnsOrDoh =
        !TextUtils.isEmpty(getLockedPrivateDnsHost(context))
            || !"off".equals(getBrowserDohMode(context));
    boolean browserRestrictions =
        SearchEngineCatalog.getSearchEngineMode(context) != SearchEngineCatalog.MODE_UNRESTRICTED
            || isBrowserSafeSearchForced(context)
            || isBrowserIncognitoDisabled(context)
            || isBrowserHistoryLocked(context)
            || getYouTubeRestrictedMode(context) > YOUTUBE_RESTRICT_OFF
            || isSmartWebViewEnforcementEnabled(context)
            || isBlockInAppBrowsersEnabled(context)
            || isBlockUnmanagedBrowsersEnabled(context);
    boolean accessibilityFeatures =
        isShortsAndReelsBlocked(context)
            || isTelegramAdultShieldEnabled(context)
            || isAccessibilitySafeModeGuardEnabled(context)
            || isAccessibilityFactoryResetGuardEnabled(context)
            || isLockAccessibilityInSettingsEnabled(context)
            || !getCustomElementRules(context).isEmpty()
            || !getBlockedSettingsSections(context).isEmpty()
            || !getProtectedCompanionApps(context).isEmpty();
    boolean focusOrSessions =
        !getNamedSchedules(context).isEmpty()
            || !getDailyQuotasMap(context).isEmpty()
            || isPanicLockActive(context)
            || isKioskSessionActive(context);
    boolean hardening = !VPN_GUARD_MODE_OFF.equals(getVpnGuardMode(context));
    if (!hardening) {
      try {
        UserManager um = (UserManager) context.getSystemService(Context.USER_SERVICE);
        if (um != null) {
          Bundle r = um.getUserRestrictions();
          if (r != null) {
            hardening =
                r.getBoolean(UserManager.DISALLOW_CONFIG_DATE_TIME, false)
                    || r.getBoolean(UserManager.DISALLOW_SAFE_BOOT, false)
                    || r.getBoolean(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, false)
                    || r.getBoolean(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, false)
                    || r.getBoolean(UserManager.DISALLOW_APPS_CONTROL, false)
                    || r.getBoolean(UserManager.DISALLOW_CONFIG_VPN, false)
                    || r.getBoolean(UserManager.DISALLOW_CONFIG_DEFAULT_APPS, false)
                    || r.getBoolean(UserManager.DISALLOW_ADD_USER, false)
                    || r.getBoolean(UserManager.DISALLOW_USER_SWITCH, false)
                    || r.getBoolean("no_add_managed_profile", false)
                    || r.getBoolean("no_add_private_profile", false);
          }
        }
      } catch (Exception ignored) {
      }
    }
    boolean active =
        hasAnyActivePolicyFlags(
            builtinPack,
            customContentOrUrls,
            dnsOrDoh,
            browserRestrictions,
            accessibilityFeatures,
            focusOrSessions,
            hardening);
    if (active) {
      ensureProtectionStartRecorded(context);
    }
    return active;
  }

  public static int computeElapsedDays(long startEpochMs, long nowEpochMs) {
    if (startEpochMs <= 0L || nowEpochMs <= startEpochMs) {
      return 0;
    }
    return (int) ((nowEpochMs - startEpochMs) / TimeUnit.DAYS.toMillis(1));
  }

  private static int getCurrentDayInt() {
    Calendar cal = Calendar.getInstance();
    return (cal.get(Calendar.YEAR) * 10000)
        + ((cal.get(Calendar.MONTH) + 1) * 100)
        + cal.get(Calendar.DAY_OF_MONTH);
  }

  public static void ensureProtectionStartRecorded(Context context) {
    if (context == null) {
      return;
    }
    SharedPreferences prefs = getPrefs(context);
    if (prefs.getLong(KEY_PROTECTION_START_EPOCH_MS, 0L) <= 0L) {
      prefs.edit().putLong(KEY_PROTECTION_START_EPOCH_MS, System.currentTimeMillis()).apply();
    }
  }

  public static int getTotalBlockedCount(Context context) {
    return getPrefs(context).getInt(KEY_TOTAL_BLOCKS_COUNT, 0);
  }

  public static int getTodayBlockedCount(Context context) {
    SharedPreferences prefs = getPrefs(context);
    int day = prefs.getInt(KEY_TODAY_BLOCKS_DAY, 0);
    return (day == getCurrentDayInt()) ? prefs.getInt(KEY_TODAY_BLOCKS_COUNT, 0) : 0;
  }

  public static int getCategoryBlockedCount(Context context, String category) {
    SharedPreferences prefs = getPrefs(context);
    if (STAT_CATEGORY_URL.equals(category)) {
      return prefs.getInt(KEY_STATS_URL_COUNT, 0);
    } else if (STAT_CATEGORY_KEYWORD.equals(category)) {
      return prefs.getInt(KEY_STATS_KEYWORD_COUNT, 0);
    } else if (STAT_CATEGORY_ELEMENT.equals(category)) {
      return prefs.getInt(KEY_STATS_ELEMENT_COUNT, 0);
    }
    return prefs.getInt(KEY_STATS_APP_COUNT, 0);
  }

  public static int getCleanDaysStreak(Context context) {
    if (context == null) {
      return 0;
    }
    long startMs = getPrefs(context).getLong(KEY_PROTECTION_START_EPOCH_MS, 0L);
    return computeElapsedDays(startMs, System.currentTimeMillis());
  }

  public static boolean isOnboardingCompleted(Context context) {
    return getPrefs(context).getBoolean(KEY_ONBOARDING_COMPLETED, false);
  }

  public static void setOnboardingCompleted(Context context, boolean completed) {
    getPrefs(context).edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply();
  }

  public static boolean shouldShowGuidedOnboarding(Context context) {
    return context != null
        && !isOnboardingCompleted(context)
        && !hasAnyActiveSelfControlPolicies(context);
  }

  /** Describes a suggested 1-tap exception or exemption derived from a {@link BlockedEvent}. */
  public static final class ExceptionCandidate {
    public static final int ACTION_EXEMPT_APP = 1;
    public static final int ACTION_WHITELIST_TERM = 2;
    public final int actionType;
    public final String value;
    public final String buttonLabel;

    public ExceptionCandidate(int actionType, String value, String buttonLabel) {
      this.actionType = actionType;
      this.value = value;
      this.buttonLabel = buttonLabel;
    }
  }

  /**
   * Extracts a clean domain/keyword whitelist candidate or app-exemption candidate from a blocked
   * event for 1-tap action in the Blocked Events Log.
   */
  public static ExceptionCandidate extractExceptionCandidateFromBlockedEvent(BlockedEvent event) {
    if (event == null) {
      return null;
    }
    String reason = event.reason != null ? event.reason.toLowerCase(Locale.US) : "";
    String detail = event.detail != null ? event.detail.trim() : "";

    // Prefer term whitelist when detail clearly names a domain or keyword
    if (reason.contains("keyword")
        || reason.contains("domain")
        || reason.contains("pack")
        || reason.contains("url")) {
      String clean = detail;
      int parenIdx = clean.indexOf('(');
      if (parenIdx > 0) {
        clean = clean.substring(0, parenIdx).trim();
      }
      clean = clean.trim().toLowerCase(Locale.ROOT);
      if (clean.startsWith("http://")) clean = clean.substring(7);
      if (clean.startsWith("https://")) clean = clean.substring(8);
      int slashIdx = clean.indexOf('/');
      if (slashIdx > 0 && (clean.contains("."))) {
        clean = clean.substring(0, slashIdx);
      }
      clean = clean.trim();
      if (!clean.isEmpty()
          && !"err_blocked_by_administrator".equals(clean)
          && !"blocked-site".equals(clean)
          && clean.length() <= 120
          && !clean.contains(" ")) {
        return new ExceptionCandidate(
            ExceptionCandidate.ACTION_WHITELIST_TERM,
            clean,
            "Allow \"" + clean + "\" in Whitelist");
      }
      if (!clean.isEmpty()
          && !"err_blocked_by_administrator".equals(clean)
          && !"blocked-site".equals(clean)
          && clean.length() <= 64) {
        return new ExceptionCandidate(
            ExceptionCandidate.ACTION_WHITELIST_TERM,
            clean,
            "Whitelist term \"" + clean + "\"");
      }
    }

    if (event.packageName != null && !event.packageName.isEmpty()) {
      return new ExceptionCandidate(
          ExceptionCandidate.ACTION_EXEMPT_APP,
          event.packageName,
          "Exempt app (" + event.packageName + ") from scanner");
    }
    return null;
  }

  public static void logBlockedEvent(
      Context context, String pkg, String reason, String detail) {
    synchronized (LOG_LOCK) {
      try {
        SharedPreferences prefs = getPrefs(context);
        String raw = prefs.getString(KEY_BLOCKED_EVENTS_LOG_JSON, "[]");
        JSONArray arr = new JSONArray(raw);
        long now = System.currentTimeMillis();
        BlockedEvent event = new BlockedEvent(now, pkg, reason, detail);
        JSONArray updated = new JSONArray();
        updated.put(event.toJson());
        int limit = Math.min(arr.length(), MAX_BLOCKED_EVENTS_LOG - 1);
        for (int i = 0; i < limit; i++) {
          updated.put(arr.get(i));
        }
        int today = getCurrentDayInt();
        int prevDay = prefs.getInt(KEY_TODAY_BLOCKS_DAY, 0);
        int todayCount = (prevDay == today) ? prefs.getInt(KEY_TODAY_BLOCKS_COUNT, 0) + 1 : 1;
        int totalCount = prefs.getInt(KEY_TOTAL_BLOCKS_COUNT, 0) + 1;
        String cat = classifyBlockEventCategory(reason);

        SharedPreferences.Editor editor =
            prefs
                .edit()
                .putString(KEY_BLOCKED_EVENTS_LOG_JSON, updated.toString())
                .putInt(KEY_TODAY_BLOCKS_DAY, today)
                .putInt(KEY_TODAY_BLOCKS_COUNT, todayCount)
                .putInt(KEY_TOTAL_BLOCKS_COUNT, totalCount);
        if (prefs.getLong(KEY_PROTECTION_START_EPOCH_MS, 0L) <= 0L) {
          editor.putLong(KEY_PROTECTION_START_EPOCH_MS, now);
        }
        if (STAT_CATEGORY_URL.equals(cat)) {
          editor.putInt(KEY_STATS_URL_COUNT, prefs.getInt(KEY_STATS_URL_COUNT, 0) + 1);
        } else if (STAT_CATEGORY_KEYWORD.equals(cat)) {
          editor.putInt(KEY_STATS_KEYWORD_COUNT, prefs.getInt(KEY_STATS_KEYWORD_COUNT, 0) + 1);
        } else if (STAT_CATEGORY_ELEMENT.equals(cat)) {
          editor.putInt(KEY_STATS_ELEMENT_COUNT, prefs.getInt(KEY_STATS_ELEMENT_COUNT, 0) + 1);
        } else {
          editor.putInt(KEY_STATS_APP_COUNT, prefs.getInt(KEY_STATS_APP_COUNT, 0) + 1);
        }
        editor.apply();
      } catch (Exception e) {
        Log.e(TAG, "Failed to log blocked event", e);
      }
    }
  }

  public static List<BlockedEvent> getBlockedEventsLog(Context context) {
    synchronized (LOG_LOCK) {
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
  }

  public static void clearBlockedEventsLog(Context context) {
    synchronized (LOG_LOCK) {
      getPrefs(context).edit().putString(KEY_BLOCKED_EVENTS_LOG_JSON, "[]").apply();
    }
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
    reconcileExclusiveBrowserMode(context);
  }

  public static Set<String> getAllowedUnmanagedBrowsers(Context context) {
    return new HashSet<>(
        getPrefs(context).getStringSet(KEY_ALLOWED_UNMANAGED_BROWSERS, Collections.emptySet()));
  }

  public static void setAllowedUnmanagedBrowsersDirect(Context context, Set<String> allowedPkgs) {
    Set<String> safeAllowed = allowedPkgs != null ? new HashSet<>(allowedPkgs) : Collections.emptySet();
    getPrefs(context)
        .edit()
        .putStringSet(KEY_ALLOWED_UNMANAGED_BROWSERS, new HashSet<>(safeAllowed))
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS);
    reconcileUnmanagedBrowsers(context);
    reconcileExclusiveBrowserMode(context);
  }

  /**
   * Returns all installed browsers on the device that are NOT in our managed Chromium browser list
   * (combining {@link #KNOWN_UNMANAGED_OR_PROXY_BROWSERS} and dynamic HTTP/HTTPS intent resolvers).
   */
  public static Set<String> getDefaultBrowserPackagesForLockdown(Context context) {
    Set<String> defaults = new HashSet<>(Arrays.asList(BROWSER_AND_WEBVIEW_PACKAGES));
    defaults.remove("com.google.android.webview");
    defaults.remove("com.android.webview");
    defaults.addAll(getInstalledUnmanagedBrowsers(context));
    return defaults;
  }

  public static Set<String> getInstalledUnmanagedBrowsers(Context context) {
    Set<String> managedSet = new HashSet<>(Arrays.asList(BROWSER_AND_WEBVIEW_PACKAGES));
    managedSet.add(context.getPackageName());
    managedSet.add("com.android.htmlviewer");
    managedSet.add("com.google.android.HtmlViewer");
    managedSet.add("com.android.captiveportallogin");
    managedSet.add("com.google.android.captiveportallogin");

    PackageManager pm = context.getPackageManager();
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    Set<String> unmanaged = new HashSet<>();

    // 1. Check known unmanaged / proxy browsers if installed (even if currently hidden by DPC)
    for (String pkg : getAllKnownUnmanagedBrowsers(context)) {
      if (!managedSet.contains(pkg)
          && isPackageInstalledEvenIfHidden(context, pm, dpm, admin, pkg)) {
        unmanaged.add(pkg);
      }
    }

    // 2. Dynamically detect installed apps declaring CATEGORY_APP_BROWSER (avoids catching non-browser
    // document/cast link viewers like PDF readers or casting utilities that handle http:// URLs)
    Intent browserCategoryIntent = new Intent(Intent.ACTION_MAIN);
    browserCategoryIntent.addCategory(Intent.CATEGORY_APP_BROWSER);
    int queryFlags =
        Util.SDK_INT >= VERSION_CODES.N
            ? (PackageManager.MATCH_ALL | PackageManager.MATCH_UNINSTALLED_PACKAGES)
            : PackageManager.MATCH_ALL;
    List<ResolveInfo> resolvers = pm.queryIntentActivities(browserCategoryIntent, queryFlags);
    if (resolvers != null) {
      for (ResolveInfo info : resolvers) {
        if (info.activityInfo != null) {
          String pkg = info.activityInfo.packageName;
          if (!TextUtils.isEmpty(pkg)
              && !managedSet.contains(pkg)
              && !isExemptSystemPackage(context, pkg)
              && isPackageInstalledEvenIfHidden(context, pm, dpm, admin, pkg)) {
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
    if (dpm == null || admin == null) {
      return;
    }
    Set<String> suspendedByUnmanaged =
        new HashSet<>(
            prefs.getStringSet(KEY_UNMANAGED_CURRENTLY_SUSPENDED, Collections.emptySet()));
    Set<String> hiddenByUnmanaged =
        new HashSet<>(prefs.getStringSet(KEY_UNMANAGED_CURRENTLY_HIDDEN, Collections.emptySet()));
    Set<String> exclusiveHidden =
        isExclusiveBrowserModeEnabled(context)
            ? prefs.getStringSet(KEY_EXCLUSIVE_HIDDEN_BROWSERS, Collections.emptySet())
            : Collections.emptySet();

    if (!isBlockUnmanagedBrowsersEnabled(context)) {
      if (!hiddenByUnmanaged.isEmpty()) {
        for (String hPkg : hiddenByUnmanaged) {
          if (exclusiveHidden.contains(hPkg)) {
            continue;
          }
          try {
            setApplicationHiddenIdempotent(dpm, admin, hPkg, false);
          } catch (Exception e) {
            Log.w(TAG, "Failed unhiding unmanaged browser: " + hPkg, e);
          }
        }
        prefs
            .edit()
            .putStringSet(KEY_UNMANAGED_CURRENTLY_HIDDEN, Collections.emptySet())
            .apply();
      }
      if (!suspendedByUnmanaged.isEmpty()) {
        prefs
            .edit()
            .putStringSet(KEY_UNMANAGED_CURRENTLY_SUSPENDED, Collections.emptySet())
            .apply();
        unsuspendPackagesIfUnheld(context, suspendedByUnmanaged);
      }
      return;
    }

    Set<String> allowedExceptions = getAllowedUnmanagedBrowsers(context);
    Set<String> installedUnmanaged = getInstalledUnmanagedBrowsers(context);
    Set<String> shouldBeBlocked = new HashSet<>(installedUnmanaged);
    shouldBeBlocked.removeAll(allowedExceptions);

    // Hide any unmanaged browser not in Allowed Exceptions so link redirects & intent resolvers
    // cannot invoke it; fall back to suspend only if setApplicationHidden is rejected.
    Set<String> nextHidden = new HashSet<>();
    Set<String> nextSuspended = new HashSet<>();
    for (String pkg : shouldBeBlocked) {
      if (isExemptSystemPackage(context, pkg)) {
        continue;
      }
      boolean hid = false;
      try {
        hid = setApplicationHiddenIdempotent(dpm, admin, pkg, true);
      } catch (Exception e) {
        Log.w(TAG, "setApplicationHidden failed for unmanaged browser " + pkg + "; trying suspend", e);
      }
      if (hid) {
        nextHidden.add(pkg);
      } else {
        try {
          if (dpm.isPackageSuspended(admin, pkg)) {
            nextSuspended.add(pkg);
          } else {
            String[] failed = dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
            if (failed == null || failed.length == 0) {
              nextSuspended.add(pkg);
            }
          }
        } catch (Exception e) {
          Log.w(TAG, "Failed suspending unmanaged browser fallback: " + pkg, e);
        }
      }
    }

    for (String prevHidden : hiddenByUnmanaged) {
      if (!nextHidden.contains(prevHidden) && !exclusiveHidden.contains(prevHidden)) {
        try {
          setApplicationHiddenIdempotent(dpm, admin, prevHidden, false);
        } catch (Exception e) {
          Log.w(TAG, "Failed unhiding previously hidden unmanaged browser: " + prevHidden, e);
        }
      }
    }

    List<String> toRelease = new ArrayList<>();
    for (String prevPkg : new HashSet<>(suspendedByUnmanaged)) {
      if (!nextSuspended.contains(prevPkg)) {
        toRelease.add(prevPkg);
      }
    }
    prefs
        .edit()
        .putStringSet(KEY_UNMANAGED_CURRENTLY_HIDDEN, nextHidden)
        .putStringSet(KEY_UNMANAGED_CURRENTLY_SUSPENDED, nextSuspended)
        .apply();
    unsuspendPackagesIfUnheld(context, toRelease);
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
      if (startMin == endMin) {
        return (daysMask & (1 << dowIndex)) != 0;
      } else if (startMin < endMin) {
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

    /**
     * Parses a 24-hour range string {@code HH:MM-HH:MM} (hyphen or en-dash) into
     * {@code {startMinuteOfDay, endMinuteOfDay}}, or {@code null} if invalid.
     */
    public static int[] parseHoursRange(String rawHours) {
      if (rawHours == null) {
        return null;
      }
      String[] parts = rawHours.trim().split("[-–]");
      if (parts.length != 2) {
        return null;
      }
      int start = parseTimeOfDayMinutes(parts[0]);
      int end = parseTimeOfDayMinutes(parts[1]);
      if (start < 0 || end < 0) {
        return null;
      }
      return new int[] {start, end};
    }

    private static int parseTimeOfDayMinutes(String part) {
      if (part == null) {
        return -1;
      }
      String[] hhmm = part.trim().split(":");
      if (hhmm.length != 2) {
        return -1;
      }
      try {
        int h = Integer.parseInt(hhmm[0].trim());
        int m = Integer.parseInt(hhmm[1].trim());
        if (h < 0 || h > 23 || m < 0 || m > 59) {
          return -1;
        }
        return h * 60 + m;
      } catch (NumberFormatException e) {
        return -1;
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
    return AppQuotaManager.getEffectiveDailyQuotasMap(context);
  }

  public static String serializeDailyQuotasMap(Map<String, Integer> map) {
    return AppQuotaManager.serializeLegacyDailyQuotasMap(map);
  }

  public static void setDailyQuotasDirect(Context context, String rawJson) {
    AppQuotaManager.setDailyQuotasDirect(context, rawJson);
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
    return AppQuotaManager.getTodayForegroundMinutes(context, packageName);
  }

  @TargetApi(VERSION_CODES.N)
  public static void reconcileDailyQuotas(Context context) {
    AppQuotaManager.reconcileDailyQuotas(context);
  }

  // --- One-Tap Immediate Device Lockdown ---

  public static long getPanicLockEndMillis(Context context) {
    return PanicLockManager.getPanicLockEndMillis(context);
  }

  public static boolean isPanicLockActive(Context context) {
    return PanicLockManager.isPanicLockActive(context);
  }

  public static Set<String> getPanicLockPackages(Context context) {
    return PanicLockManager.getPanicLockPackages(context);
  }

  public static void setPanicLockPackagesDirect(Context context, Set<String> packages) {
    PanicLockManager.setPanicLockPackagesDirect(context, packages);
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
    return PanicLockManager.autoPopulatePanicLockTargets(context);
  }

  public static int autoPopulateKioskAllowedApps(Context context) {
    Set<String> detected = autoDetectEssentialApps(context);
    setKioskAllowedPackages(context, detected);
    return detected.size();
  }

  @TargetApi(VERSION_CODES.N)
  public static void startPanicLockDirect(Context context, int durationMinutes) {
    PanicLockManager.startPanicLockDirect(context, durationMinutes);
  }

  @TargetApi(VERSION_CODES.N)
  public static void extendPanicLockDirect(Context context, int durationMinutes) {
    PanicLockManager.extendPanicLockDirect(context, durationMinutes);
  }

  @TargetApi(VERSION_CODES.N)
  public static void setPanicLockEndMillisDirect(Context context, long endMillis) {
    PanicLockManager.setPanicLockEndMillisDirect(context, endMillis);
  }

  @TargetApi(VERSION_CODES.N)
  public static void clearPanicLockDirect(Context context) {
    PanicLockManager.clearPanicLockDirect(context);
  }

  @TargetApi(VERSION_CODES.N)
  public static void reconcilePanicLock(Context context) {
    PanicLockManager.reconcilePanicLock(context);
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

  /** Represents a targeted UI button, switch, or menu item block rule across any app. */
  public static final long ELEMENT_PREVIEW_UNLIMITED_MILLIS = Long.MAX_VALUE / 2L;

  public static class CustomElementRule {
    public final String id;
    public final String name;
    public final String targetPackage;
    public final String viewId;
    public final String textMatch;
    public final String rowContextText;
    public final String screenText;
    public final String action;
    public final boolean enabled;
    public final long previewExpiresAtMillis;

    public CustomElementRule(
        String id,
        String name,
        String targetPackage,
        String viewId,
        String textMatch,
        String rowContextText,
        String screenText,
        String action,
        boolean enabled,
        long previewExpiresAtMillis) {
      this.id = (id == null || id.trim().isEmpty())
          ? "rule_" + UUID.randomUUID().toString().substring(0, 8)
          : id.trim();
      String cleanPkg = targetPackage == null ? "" : targetPackage.trim().toLowerCase(Locale.ROOT);
      this.targetPackage = cleanPkg.isEmpty() ? "*" : cleanPkg;
      this.viewId = viewId == null ? "" : viewId.trim().toLowerCase(Locale.ROOT);
      this.textMatch = textMatch == null ? "" : textMatch.trim().toLowerCase(Locale.ROOT);
      this.rowContextText =
          rowContextText == null ? "" : rowContextText.trim().toLowerCase(Locale.ROOT);
      this.screenText = screenText == null ? "" : screenText.trim().toLowerCase(Locale.ROOT);
      this.action = normalizeElementAction(action);
      this.enabled = enabled;
      this.previewExpiresAtMillis = Math.max(0L, previewExpiresAtMillis);
      String fallbackName = !this.rowContextText.isEmpty()
          ? this.rowContextText
          : (!this.textMatch.isEmpty() ? this.textMatch : this.viewId);
      this.name = (name == null || name.trim().isEmpty())
          ? (fallbackName.isEmpty() ? "Custom UI Target" : fallbackName)
          : name.trim();
    }

    public boolean isEffectiveNow(long nowMillis) {
      return enabled && (previewExpiresAtMillis == 0L || nowMillis < previewExpiresAtMillis);
    }

    public boolean isPreviewRule() {
      return previewExpiresAtMillis > 0L;
    }

    public boolean isUnlimitedPreviewRule() {
      return previewExpiresAtMillis >= ELEMENT_PREVIEW_UNLIMITED_MILLIS;
    }

    public boolean isSafeAndValid() {
      if (viewId.isEmpty() && textMatch.isEmpty() && rowContextText.isEmpty()) {
        return false;
      }
      if ("com.afwsamples.testdpc".equals(targetPackage)
          || CoreDpcBuildConfig.TARGET_PACKAGE_NAME.equals(targetPackage)
          || "com.android.incallui".equals(targetPackage)
          || "com.samsung.android.incallui".equals(targetPackage)
          || "com.google.android.dialer".equals(targetPackage)
          || targetPackage.contains("inputmethod")
          || targetPackage.contains("keyboard")
          || targetPackage.contains("launcher")) {
        return false;
      }
      if (textMatch.isEmpty() && rowContextText.isEmpty()) {
        if ("*".equals(targetPackage)
            && (!viewId.contains(":") || viewId.startsWith("android:id/"))) {
          return false;
        }
        String vidShort = viewId;
        int idIdx = viewId.indexOf(":id/");
        if (idIdx >= 0) {
          vidShort = viewId.substring(idIdx + 4);
        }
        if ("switch_widget".equals(vidShort)
            || "checkbox".equals(vidShort)
            || "button1".equals(vidShort)
            || "button2".equals(vidShort)
            || "button3".equals(vidShort)
            || "title".equals(vidShort)
            || "summary".equals(vidShort)
            || "icon".equals(vidShort)
            || "text1".equals(vidShort)
            || "text2".equals(vidShort)
            || "toggle".equals(vidShort)) {
          return false;
        }
      }
      return true;
    }

    public String getMatchSignature() {
      return targetPackage
          + "|"
          + viewId
          + "|"
          + textMatch
          + "|"
          + rowContextText
          + "|"
          + screenText;
    }

    public JSONObject toJson() throws JSONException {
      JSONObject obj = new JSONObject();
      obj.put("id", id);
      obj.put("name", name);
      obj.put("targetPackage", targetPackage);
      obj.put("viewId", viewId);
      obj.put("textMatch", textMatch);
      obj.put("rowContextText", rowContextText);
      obj.put("screenText", screenText);
      obj.put("action", action);
      obj.put("enabled", enabled);
      if (previewExpiresAtMillis > 0L) {
        obj.put("previewExpiresAtMillis", previewExpiresAtMillis);
      }
      return obj;
    }

    public static CustomElementRule fromJson(JSONObject obj) {
      if (obj == null) {
        return null;
      }
      String id = obj.optString("id", "");
      String pkg = firstNonEmpty(
          obj.optString("targetPackage", ""),
          obj.optString("packageName", ""),
          obj.optString("package", ""),
          obj.optString("pkg", ""));
      String vid = firstNonEmpty(
          obj.optString("viewId", ""),
          obj.optString("viewIdResourceName", ""),
          obj.optString("resource-id", ""),
          obj.optString("resourceId", ""),
          obj.optString("id", "").contains(":id/") ? obj.optString("id", "") : "");
      String txt = firstNonEmpty(
          obj.optString("textMatch", ""),
          obj.optString("text", ""),
          obj.optString("label", ""),
          obj.optString("contentDescription", ""),
          obj.optString("content-desc", ""),
          obj.optString("contentDesc", ""));
      String rowTxt = firstNonEmpty(
          obj.optString("rowContextText", ""),
          obj.optString("rowText", ""),
          obj.optString("parentText", ""));
      String scrTxt = firstNonEmpty(
          obj.optString("screenText", ""),
          obj.optString("screenTitle", ""),
          obj.optString("screen", ""));
      String name = firstNonEmpty(obj.optString("name", ""), obj.optString("title", ""), "");
      String act = obj.optString("action", ELEMENT_ACTION_PROACTIVE_SHIELD);
      boolean en = obj.optBoolean("enabled", true);
      long exp = obj.optLong("previewExpiresAtMillis", 0L);
      return new CustomElementRule(id, name, pkg, vid, txt, rowTxt, scrTxt, act, en, exp);
    }

    private static String firstNonEmpty(String... candidates) {
      if (candidates == null) {
        return "";
      }
      for (String c : candidates) {
        if (c != null && !c.trim().isEmpty()) {
          return c.trim();
        }
      }
      return "";
    }
  }

  public static String normalizeElementAction(String action) {
    if (action == null) {
      return ELEMENT_ACTION_PROACTIVE_SHIELD;
    }
    String norm = action.trim().toUpperCase(Locale.ROOT);
    if (ELEMENT_ACTION_BLOCK_PAGE_HOME.equals(norm)
        || "HARD_BLOCK_PAGE".equals(norm)
        || "LOCKOUT_HOME".equals(norm)) {
      return ELEMENT_ACTION_BLOCK_PAGE_HOME;
    }
    if (ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB.equals(norm)
        || "BLOCK_PAGE".equals(norm)
        || "BLOCK_WHOLE_PAGE".equals(norm)
        || "SOFT_BLOCK_PAGE".equals(norm)
        || "CLEAN_TAB".equals(norm)) {
      return ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB;
    }
    if (ELEMENT_ACTION_EJECT_ON_MATCH.equals(norm) || "EJECT".equals(norm)) {
      return ELEMENT_ACTION_EJECT_ON_MATCH;
    }
    if ("HIDE_OVERLAY".equals(norm) || "HIDE".equals(norm)) {
      return ELEMENT_ACTION_PROACTIVE_SHIELD;
    }
    if (ELEMENT_ACTION_SHIELD_AND_REVERT_ON.equals(norm) || "SHIELD_ON".equals(norm)) {
      return ELEMENT_ACTION_SHIELD_AND_REVERT_ON;
    }
    if (ELEMENT_ACTION_SHIELD_AND_REVERT_OFF.equals(norm) || "SHIELD_OFF".equals(norm)) {
      return ELEMENT_ACTION_SHIELD_AND_REVERT_OFF;
    }
    if (ELEMENT_ACTION_REVERT_SWITCH_ON.equals(norm) || "REVERT_ON".equals(norm)) {
      return ELEMENT_ACTION_REVERT_SWITCH_ON;
    }
    if (ELEMENT_ACTION_REVERT_SWITCH_OFF.equals(norm) || "REVERT_OFF".equals(norm)) {
      return ELEMENT_ACTION_REVERT_SWITCH_OFF;
    }
    return ELEMENT_ACTION_PROACTIVE_SHIELD;
  }

  /** Returns {@code true} if the enforcement mode places a visual untappable padlock shield. */
  public static boolean isElementShieldAction(String action) {
    String norm = normalizeElementAction(action);
    return ELEMENT_ACTION_PROACTIVE_SHIELD.equals(norm)
        || ELEMENT_ACTION_SHIELD_AND_REVERT_ON.equals(norm)
        || ELEMENT_ACTION_SHIELD_AND_REVERT_OFF.equals(norm);
  }

  /**
   * Returns {@code true} if matching the element immediately blocks the entire webpage/screen
   * (either via Back + Clean Tab or immediate Home + Fullscreen Block Page).
   */
  public static boolean isElementAutoPageBlockAction(String action) {
    String norm = normalizeElementAction(action);
    return ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB.equals(norm)
        || ELEMENT_ACTION_BLOCK_PAGE_HOME.equals(norm);
  }

  /**
   * Returns {@code Boolean.TRUE} to force a switch ON, {@code Boolean.FALSE} to force it OFF, or
   * {@code null} when the rule does not auto-revert toggle state.
   */
  public static Boolean getElementDesiredSwitchState(String action) {
    String norm = normalizeElementAction(action);
    if (ELEMENT_ACTION_REVERT_SWITCH_ON.equals(norm)
        || ELEMENT_ACTION_SHIELD_AND_REVERT_ON.equals(norm)) {
      return Boolean.TRUE;
    }
    if (ELEMENT_ACTION_REVERT_SWITCH_OFF.equals(norm)
        || ELEMENT_ACTION_SHIELD_AND_REVERT_OFF.equals(norm)) {
      return Boolean.FALSE;
    }
    return null;
  }

  public static boolean isElementActionAtLeastAsStrict(String oldAction, String newAction) {
    String oldNorm = normalizeElementAction(oldAction);
    String newNorm = normalizeElementAction(newAction);
    if (oldNorm.equals(newNorm)) {
      return true;
    }
    if (ELEMENT_ACTION_BLOCK_PAGE_HOME.equals(newNorm)) {
      return ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB.equals(oldNorm)
          || ELEMENT_ACTION_EJECT_ON_MATCH.equals(oldNorm)
          || ELEMENT_ACTION_PROACTIVE_SHIELD.equals(oldNorm);
    }
    if (ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB.equals(newNorm)) {
      return ELEMENT_ACTION_EJECT_ON_MATCH.equals(oldNorm)
          || ELEMENT_ACTION_PROACTIVE_SHIELD.equals(oldNorm);
    }
    if (ELEMENT_ACTION_EJECT_ON_MATCH.equals(newNorm)) {
      return ELEMENT_ACTION_PROACTIVE_SHIELD.equals(oldNorm);
    }
    if (ELEMENT_ACTION_SHIELD_AND_REVERT_ON.equals(newNorm)) {
      return ELEMENT_ACTION_PROACTIVE_SHIELD.equals(oldNorm)
          || ELEMENT_ACTION_REVERT_SWITCH_ON.equals(oldNorm);
    }
    if (ELEMENT_ACTION_SHIELD_AND_REVERT_OFF.equals(newNorm)) {
      return ELEMENT_ACTION_PROACTIVE_SHIELD.equals(oldNorm)
          || ELEMENT_ACTION_REVERT_SWITCH_OFF.equals(oldNorm);
    }
    return false;
  }

  public static String formatElementActionLabel(String action) {
    String norm = normalizeElementAction(action);
    if (ELEMENT_ACTION_BLOCK_PAGE_HOME.equals(norm)) {
      return "Block Whole Page (Go Home + Lockout)";
    }
    if (ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB.equals(norm)) {
      return "Block Whole Page (Close Tab / Back)";
    }
    if (ELEMENT_ACTION_EJECT_ON_MATCH.equals(norm)) {
      return "Orange Trap Box (Recommended — Punish Tap + Increasing Delay)";
    }
    if (ELEMENT_ACTION_SHIELD_AND_REVERT_ON.equals(norm)) {
      return "Lock Box + Switch ON";
    }
    if (ELEMENT_ACTION_SHIELD_AND_REVERT_OFF.equals(norm)) {
      return "Lock Box + Switch OFF";
    }
    if (ELEMENT_ACTION_REVERT_SWITCH_ON.equals(norm)) {
      return "Switch Guard ON (Auto-Revert)";
    }
    if (ELEMENT_ACTION_REVERT_SWITCH_OFF.equals(norm)) {
      return "Switch Guard OFF (Auto-Revert)";
    }
    return "Lock Box (Element Only)";
  }

  /** Returns a concise plain-English explanation of what the enforcement mode does at runtime. */
  public static String formatElementActionSummary(String action) {
    String norm = normalizeElementAction(action);
    if (ELEMENT_ACTION_BLOCK_PAGE_HOME.equals(norm)) {
      return "Auto-blocks the ENTIRE page the moment this element appears: kicks you to Home + shows the full-screen Block Page countdown.";
    }
    if (ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB.equals(norm)) {
      return "Auto-blocks the ENTIRE page the moment this element appears: closes/redirects the tab to about:blank + shows a brief Block Page.";
    }
    if (ELEMENT_ACTION_EJECT_ON_MATCH.equals(norm)) {
      return "Leaves the page open behind an orange trap box — if someone knowingly taps it, triggers the Block Page with an extra escalating wait penalty.";
    }
    if (ELEMENT_ACTION_SHIELD_AND_REVERT_ON.equals(norm)) {
      return "Covers this switch with a red untappable lock box AND automatically flips it back ON if ever turned off.";
    }
    if (ELEMENT_ACTION_SHIELD_AND_REVERT_OFF.equals(norm)) {
      return "Covers this switch with a red untappable lock box AND automatically flips it back OFF if ever turned on.";
    }
    if (ELEMENT_ACTION_REVERT_SWITCH_ON.equals(norm)) {
      return "Invisible switch guard: automatically flips this toggle back ON whenever it is turned off.";
    }
    if (ELEMENT_ACTION_REVERT_SWITCH_OFF.equals(norm)) {
      return "Invisible switch guard: automatically flips this toggle back OFF whenever it is turned on.";
    }
    return "Covers ONLY this button/widget with a red untappable lock box while keeping the rest of the page usable.";
  }

  public static String getCustomElementRulesRaw(Context context) {
    return getPrefs(context).getString(KEY_CUSTOM_ELEMENT_RULES_JSON, "[]");
  }

  public static List<CustomElementRule> getCustomElementRules(Context context) {
    return parseCustomElementRulesJson(getCustomElementRulesRaw(context));
  }

  public static List<CustomElementRule> parseCustomElementRulesJson(String json) {
    List<CustomElementRule> list = new ArrayList<>();
    if (json == null || json.trim().isEmpty()) {
      return list;
    }
    try {
      String trimmed = json.trim();
      if (trimmed.startsWith("[")) {
        JSONArray arr = new JSONArray(trimmed);
        for (int i = 0; i < arr.length(); i++) {
          CustomElementRule r = CustomElementRule.fromJson(arr.optJSONObject(i));
          if (r != null && r.isSafeAndValid()) {
            list.add(r);
          }
        }
      } else if (trimmed.startsWith("{")) {
        CustomElementRule r = CustomElementRule.fromJson(new JSONObject(trimmed));
        if (r != null && r.isSafeAndValid()) {
          list.add(r);
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Error parsing custom element rules JSON", e);
    }
    return list;
  }

  public static String serializeCustomElementRules(List<CustomElementRule> rules) {
    JSONArray arr = new JSONArray();
    if (rules != null) {
      for (CustomElementRule r : rules) {
        if (r != null && r.isSafeAndValid()) {
          try {
            arr.put(r.toJson());
          } catch (JSONException ignored) {
          }
        }
      }
    }
    return arr.toString();
  }

  public static void setCustomElementRulesDirect(Context context, String jsonRules) {
    List<CustomElementRule> parsed = parseCustomElementRulesJson(jsonRules);
    getPrefs(context)
        .edit()
        .putString(KEY_CUSTOM_ELEMENT_RULES_JSON, serializeCustomElementRules(parsed))
        .apply();
    removePendingChange(context, ACTION_TYPE_SET_CUSTOM_ELEMENT_RULES);
  }

  /**
   * Returns {@code true} only if all previously active permanent rules remain active with the same
   * or stricter enforcement, so adding/enabling rules tightens protection while removing/disabling
   * rules requires waiting out the cooldown.
   */
  public static boolean isCustomElementRulesTightening(
      List<CustomElementRule> oldRules, List<CustomElementRule> newRules) {
    if (oldRules == null || oldRules.isEmpty()) {
      return true;
    }
    Map<String, CustomElementRule> newActiveBySig = new HashMap<>();
    if (newRules != null) {
      for (CustomElementRule r : newRules) {
        if (r != null && r.enabled && !r.isPreviewRule()) {
          newActiveBySig.put(r.getMatchSignature(), r);
        }
      }
    }
    for (CustomElementRule oldR : oldRules) {
      if (oldR != null && oldR.enabled && !oldR.isPreviewRule()) {
        CustomElementRule matchedNew = newActiveBySig.get(oldR.getMatchSignature());
        if (matchedNew == null || !isElementActionAtLeastAsStrict(oldR.action, matchedNew.action)) {
          return false;
        }
      }
    }
    return true;
  }

  private static String stripOmniboxStatusSuffix(String rawUrl) {
    if (rawUrl == null) {
      return "";
    }
    String s = rawUrl.trim();
    String lower = s.toLowerCase(Locale.ROOT);
    if (lower.isEmpty()
        || lower.startsWith("about:")
        || lower.startsWith("chrome:")
        || lower.startsWith("edge:")
        || lower.startsWith("file:")
        || lower.startsWith("javascript:")
        || lower.startsWith("data:")) {
      return "";
    }
    // Strip accessibility status suffixes browsers append to the omnibox
    // (e.g. "en.wikipedia.org. Connection is secure" or "example.com, Connection is not secure").
    int spaceIdx = -1;
    for (int i = 0; i < s.length(); i++) {
      if (Character.isWhitespace(s.charAt(i))) {
        spaceIdx = i;
        break;
      }
    }
    if (spaceIdx > 0) {
      String afterSpace = lower.substring(spaceIdx + 1).trim();
      if (afterSpace.startsWith("connection is ")
          || afterSpace.startsWith("not secure")
          || afterSpace.startsWith("site information")
          || afterSpace.startsWith("view site information")
          || afterSpace.startsWith("- ")
          || afterSpace.startsWith("— ")) {
        s = s.substring(0, spaceIdx);
        while (s.endsWith(".") || s.endsWith(",")) {
          s = s.substring(0, s.length() - 1);
        }
      }
    }
    int schemeIdx = s.indexOf("://");
    if (schemeIdx >= 0) {
      String scheme = s.substring(0, schemeIdx).toLowerCase(Locale.ROOT);
      if (!"http".equals(scheme) && !"https".equals(scheme)) {
        return "";
      }
      s = s.substring(schemeIdx + 3);
    }
    return s;
  }

  private static boolean isFourOctetIpv4(String host) {
    String[] parts = host.split("\\.", -1);
    if (parts.length != 4) {
      return false;
    }
    for (String part : parts) {
      if (part.isEmpty() || part.length() > 3) {
        return false;
      }
      try {
        int val = Integer.parseInt(part);
        if (val < 0 || val > 255) {
          return false;
        }
      } catch (NumberFormatException e) {
        return false;
      }
    }
    return true;
  }

  static boolean isValidUrlHost(String host) {
    if (host == null) {
      return false;
    }
    if (host.length() < 3 || host.length() > 120 || !host.contains(".") || host.startsWith(".") || host.endsWith(".")) {
      return false;
    }
    for (int i = 0; i < host.length(); i++) {
      char c = host.charAt(i);
      if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '-')) {
        return false;
      }
    }
    int lastDot = host.lastIndexOf('.');
    String tld = host.substring(lastDot + 1);
    if (tld.length() < 2) {
      return isFourOctetIpv4(host);
    }
    for (int i = 0; i < tld.length(); i++) {
      char c = tld.charAt(i);
      if (c >= 'a' && c <= 'z') {
        return true;
      }
    }
    return isFourOctetIpv4(host);
  }

  private static int hexDigitValue(char c) {
    if (c >= '0' && c <= '9') {
      return c - '0';
    }
    if (c >= 'a' && c <= 'f') {
      return 10 + (c - 'a');
    }
    if (c >= 'A' && c <= 'F') {
      return 10 + (c - 'A');
    }
    return -1;
  }

  private static boolean isUnreservedAsciiByte(int b) {
    return (b >= 'A' && b <= 'Z')
        || (b >= 'a' && b <= 'z')
        || (b >= '0' && b <= '9')
        || b == '-'
        || b == '.'
        || b == '_'
        || b == '~';
  }

  /**
   * Decodes RFC 3986 unreserved {@code %XX} sequences ({@code A-Z}, {@code a-z}, {@code 0-9},
   * {@code -}, {@code .}, {@code _}, {@code ~}) without corrupting encoded delimiters such as
   * {@code %2F}, {@code %3F}, or {@code %20}.
   */
  private static String decodeUnreservedPercent(String input) {
    if (input == null || input.indexOf('%') < 0) {
      return input == null ? "" : input;
    }
    StringBuilder sb = new StringBuilder(input.length());
    for (int i = 0; i < input.length(); i++) {
      char c = input.charAt(i);
      if (c == '%' && i + 2 < input.length()) {
        int hi = hexDigitValue(input.charAt(i + 1));
        int lo = hexDigitValue(input.charAt(i + 2));
        if (hi >= 0 && lo >= 0) {
          int decoded = (hi << 4) | lo;
          if (isUnreservedAsciiByte(decoded)) {
            sb.append((char) decoded);
            i += 2;
            continue;
          }
        }
      }
      sb.append(c);
    }
    return sb.toString();
  }

  private static String stripAuthorityUserinfo(String s) {
    if (s == null || s.isEmpty()) {
      return "";
    }
    int authorityEnd = s.length();
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '/' || c == '?' || c == '#') {
        authorityEnd = i;
        break;
      }
      if (Character.isWhitespace(c)) {
        return null;
      }
    }
    int atIdx = s.lastIndexOf('@', authorityEnd - 1);
    return atIdx >= 0 ? s.substring(atIdx + 1) : s;
  }

  private static String normalizeUrlHost(String rawHost, boolean stripWww) {
    if (rawHost == null || rawHost.isEmpty()) {
      return "";
    }
    String host = decodeUnreservedPercent(rawHost).trim();
    try {
      host = IDN.toASCII(host, IDN.ALLOW_UNASSIGNED);
    } catch (IllegalArgumentException ignored) {
    }
    host = host.toLowerCase(Locale.ROOT);
    if (stripWww && host.startsWith("www.")) {
      host = host.substring(4);
    }
    return host;
  }

  private static String canonicalizeUrlPath(String path) {
    if (path == null || path.isEmpty()) {
      return "";
    }
    List<String> stack = new ArrayList<>();
    int len = path.length();
    int i = 0;
    while (i < len) {
      while (i < len && path.charAt(i) == '/') {
        i++;
      }
      if (i >= len) {
        break;
      }
      int start = i;
      while (i < len && path.charAt(i) != '/') {
        i++;
      }
      String seg = path.substring(start, i);
      if (".".equals(seg)) {
        continue;
      }
      if ("..".equals(seg)) {
        if (!stack.isEmpty()) {
          stack.remove(stack.size() - 1);
        }
        continue;
      }
      stack.add(seg);
    }
    if (stack.isEmpty()) {
      return "/";
    }
    StringBuilder sb = new StringBuilder();
    for (String seg : stack) {
      sb.append('/').append(seg);
    }
    return sb.toString();
  }

  private static String canonicalizeRestPathAndQuery(String rest) {
    if (rest == null || rest.isEmpty()) {
      return "";
    }
    int qIdx = rest.indexOf('?');
    if (qIdx < 0) {
      return canonicalizeUrlPath(rest);
    }
    String pathPart = canonicalizeUrlPath(rest.substring(0, qIdx));
    String queryPart = rest.substring(qIdx);
    return pathPart + queryPart;
  }

  private static String lowercasePathPreservingQuery(String rest) {
    if (rest == null || rest.isEmpty()) {
      return "";
    }
    int qIdx = rest.indexOf('?');
    if (qIdx < 0) {
      return rest.toLowerCase(Locale.ROOT);
    }
    return rest.substring(0, qIdx).toLowerCase(Locale.ROOT) + rest.substring(qIdx);
  }

  private static boolean matchesWildcardGlob(String text, String pattern) {
    int ti = 0;
    int pi = 0;
    int starIdx = -1;
    int matchIdx = 0;
    while (ti < text.length()) {
      if (pi < pattern.length() && pattern.charAt(pi) == text.charAt(ti)) {
        ti++;
        pi++;
      } else if (pi < pattern.length() && pattern.charAt(pi) == '*') {
        starIdx = pi;
        matchIdx = ti;
        pi++;
      } else if (starIdx != -1) {
        pi = starIdx + 1;
        matchIdx++;
        ti = matchIdx;
      } else {
        return false;
      }
    }
    while (pi < pattern.length() && pattern.charAt(pi) == '*') {
      pi++;
    }
    return pi == pattern.length();
  }

  /**
   * Extracts a normalized domain host (e.g. {@code "youtube.com"}) from browser address bar text
   * or URLs, returning {@code ""} when the text is a search phrase, placeholder, or internal page.
   */
  public static String extractDomainHostFromUrlText(String rawUrl) {
    String normalized = extractNormalizedUrlFromOmniboxText(rawUrl);
    if (normalized.isEmpty()) {
      return "";
    }
    int sep = normalized.indexOf('/');
    int q = normalized.indexOf('?');
    if (sep < 0 || (q >= 0 && q < sep)) {
      sep = q;
    }
    return sep >= 0 ? normalized.substring(0, sep) : normalized;
  }

  /**
   * Extracts a normalized {@code host} or {@code host/path?query} from browser address bar text or
   * WebView URLs while preserving path/query casing, returning {@code ""} when not a web URL.
   */
  public static String extractNormalizedUrlFromOmniboxText(String rawUrl) {
    String s = stripOmniboxStatusSuffix(rawUrl);
    if (s.isEmpty()) {
      return "";
    }
    s = stripAuthorityUserinfo(s);
    if (s == null || s.isEmpty()) {
      return "";
    }
    int hostEnd = s.length();
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '/' || c == '?' || c == '#' || c == ':') {
        hostEnd = i;
        break;
      }
      if (Character.isWhitespace(c)) {
        return "";
      }
    }
    String host = normalizeUrlHost(s.substring(0, hostEnd), true);
    if (!isValidUrlHost(host)) {
      return "";
    }
    int restStart = hostEnd;
    if (restStart < s.length() && s.charAt(restStart) == ':') {
      restStart++;
      while (restStart < s.length()) {
        char c = s.charAt(restStart);
        if (c == '/' || c == '?' || c == '#') {
          break;
        }
        if (c < '0' || c > '9') {
          return "";
        }
        restStart++;
      }
    }
    if (restStart >= s.length()) {
      return host;
    }
    String rest = s.substring(restStart);
    int fragIdx = rest.indexOf('#');
    if (fragIdx >= 0) {
      rest = rest.substring(0, fragIdx);
    }
    for (int i = 0; i < rest.length(); i++) {
      if (Character.isWhitespace(rest.charAt(i))) {
        rest = rest.substring(0, i);
        break;
      }
    }
    rest = canonicalizeRestPathAndQuery(decodeUnreservedPercent(rest));
    if (rest.isEmpty() || "/".equals(rest)) {
      return host;
    }
    if (rest.startsWith("/?")) {
      rest = rest.substring(1);
    }
    return host + rest;
  }

  private static String unescapeXmlAttr(String val) {
    if (val == null || val.isEmpty()) {
      return "";
    }
    return val.replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#10;", " ")
        .trim();
  }

  private static String extractXmlAttribute(String tag, String attrName) {
    Pattern p = Pattern.compile("\\b" + Pattern.quote(attrName) + "\\s*=\\s*\"([^\"]*)\"");
    Matcher m = p.matcher(tag);
    if (m.find()) {
      return unescapeXmlAttr(m.group(1));
    }
    Pattern pSingle = Pattern.compile("\\b" + Pattern.quote(attrName) + "\\s*=\\s*'([^']*)'");
    Matcher mSingle = pSingle.matcher(tag);
    if (mSingle.find()) {
      return unescapeXmlAttr(mSingle.group(1));
    }
    return "";
  }

  /**
   * Multi-format importer accepting:
   * <ul>
   *   <li>JSON array/object (CoreDPC export or Accessibility Inspector node JSON)
   *   <li>UIAutomator / Appium XML {@code <node .../>} dumps
   *   <li>Pipe-delimited shorthand lines: {@code package | viewId | text | rowContextText | action}
   * </ul>
   */
  public static List<CustomElementRule> parseImportedCustomRules(String rawInput) {
    List<CustomElementRule> out = new ArrayList<>();
    if (rawInput == null || rawInput.trim().isEmpty()) {
      return out;
    }
    String trimmed = rawInput.trim();
    if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
      return parseCustomElementRulesJson(trimmed);
    }
    if (trimmed.contains("<node ")) {
      Matcher nodeMatcher = Pattern.compile("<node\\b[^>]*>").matcher(trimmed);
      while (nodeMatcher.find()) {
        String tag = nodeMatcher.group();
        String pkg = extractXmlAttribute(tag, "package");
        String vid = extractXmlAttribute(tag, "resource-id");
        String txt = extractXmlAttribute(tag, "text");
        String desc = extractXmlAttribute(tag, "content-desc");
        String cls = extractXmlAttribute(tag, "class");
        String checkable = extractXmlAttribute(tag, "checkable");
        String checked = extractXmlAttribute(tag, "checked");
        String matchTxt = !txt.isEmpty() ? txt : desc;
        if (vid.isEmpty() && matchTxt.isEmpty()) {
          continue;
        }
        String action = ELEMENT_ACTION_PROACTIVE_SHIELD;
        if ("true".equalsIgnoreCase(checkable)
            || cls.contains("Switch")
            || cls.contains("CheckBox")) {
          action = "true".equalsIgnoreCase(checked)
              ? ELEMENT_ACTION_REVERT_SWITCH_ON
              : ELEMENT_ACTION_REVERT_SWITCH_OFF;
        }
        String displayName = !matchTxt.isEmpty() ? matchTxt : vid;
        CustomElementRule r =
            new CustomElementRule("", displayName, pkg, vid, matchTxt, "", "", action, true, 0L);
        if (r.isSafeAndValid()) {
          out.add(r);
        }
      }
      return out;
    }

    // Pipe-delimited lines: package | viewId | text | rowContextText | action
    for (String line : trimmed.split("[\\r\\n]+")) {
      String cleanLine = line.trim();
      if (cleanLine.isEmpty() || cleanLine.startsWith("#") || cleanLine.startsWith("//")) {
        continue;
      }
      String[] parts = cleanLine.split("\\|", -1);
      if (parts.length < 2) {
        continue;
      }
      String pkg = parts[0].trim();
      String vid = parts.length > 1 ? parts[1].trim() : "";
      String txt = parts.length > 2 ? parts[2].trim() : "";
      String rowTxt = parts.length > 3 ? parts[3].trim() : "";
      String act = parts.length > 4 ? parts[4].trim() : ELEMENT_ACTION_PROACTIVE_SHIELD;
      CustomElementRule r =
          new CustomElementRule("", "", pkg, vid, txt, rowTxt, "", act, true, 0L);
      if (r.isSafeAndValid()) {
        out.add(r);
      }
    }
    return out;
  }

  public static List<CustomElementRule> getBuiltInCustomElementPresets() {
    List<CustomElementRule> presets = new ArrayList<>();
    // Anti-Tamper & Special Settings Switches (OEM-safe row anchoring + Shield + Auto-Revert)
    presets.add(
        new CustomElementRule(
            "preset_usb_debugging_switch",
            "[Anti-Tamper] Developer: Lock 'USB debugging' OFF",
            "com.android.settings",
            "",
            "",
            "usb debugging",
            "developer options",
            ELEMENT_ACTION_SHIELD_AND_REVERT_OFF,
            true,
            0L));
    presets.add(
        new CustomElementRule(
            "preset_wireless_debugging_switch",
            "[Anti-Tamper] Developer: Lock 'Wireless debugging' OFF",
            "com.android.settings",
            "",
            "",
            "wireless debugging",
            "developer options",
            ELEMENT_ACTION_SHIELD_AND_REVERT_OFF,
            true,
            0L));
    presets.add(
        new CustomElementRule(
            "preset_oem_unlocking_switch",
            "[Anti-Tamper] Developer: Lock 'OEM unlocking' OFF",
            "com.android.settings",
            "",
            "",
            "oem unlocking",
            "developer options",
            ELEMENT_ACTION_SHIELD_AND_REVERT_OFF,
            true,
            0L));
    presets.add(
        new CustomElementRule(
            "preset_allow_unknown_sources_switch",
            "[Special Access] Sideload: Lock 'Allow from this source' OFF",
            "com.android.settings",
            "",
            "",
            "allow from this source",
            "install unknown apps",
            ELEMENT_ACTION_SHIELD_AND_REVERT_OFF,
            true,
            0L));
    presets.add(
        new CustomElementRule(
            "preset_auto_time_switch",
            "[Anti-Tamper] Date & Time: Lock 'Automatic date and time' ON",
            "com.android.settings",
            "",
            "",
            "automatic date and time",
            "",
            ELEMENT_ACTION_SHIELD_AND_REVERT_ON,
            true,
            0L));
    // App Info Shields (Note: Protected Apps / Guardian Mode already locks CoreDPC & Guardians)
    presets.add(
        new CustomElementRule(
            "preset_force_stop_btn",
            "[App Info (All Apps)] Block 'Force stop' action",
            "com.android.settings",
            "",
            "force stop",
            "",
            "",
            ELEMENT_ACTION_EJECT_ON_MATCH,
            true,
            0L));
    presets.add(
        new CustomElementRule(
            "preset_uninstall_btn",
            "[App Info (All Apps)] Block 'Uninstall' action",
            "com.android.settings",
            "",
            "uninstall",
            "",
            "app info",
            ELEMENT_ACTION_EJECT_ON_MATCH,
            true,
            0L));
    presets.add(
        new CustomElementRule(
            "preset_clear_data_btn",
            "[App Info (All Apps)] Block 'Clear data' action",
            "com.android.settings",
            "",
            "clear data",
            "",
            "",
            ELEMENT_ACTION_EJECT_ON_MATCH,
            true,
            0L));
    presets.add(
        new CustomElementRule(
            "preset_clear_storage_btn",
            "[App Info (All Apps)] Block 'Clear storage' action",
            "com.android.settings",
            "",
            "clear storage",
            "",
            "",
            ELEMENT_ACTION_EJECT_ON_MATCH,
            true,
            0L));
    // Browser & Social Discipline
    presets.add(
        new CustomElementRule(
            "preset_edge_inprivate_tab",
            "[Edge] Block 'New InPrivate tab' menu item",
            "com.microsoft.emmx",
            "",
            "new inprivate tab",
            "",
            "",
            ELEMENT_ACTION_EJECT_ON_MATCH,
            true,
            0L));
    presets.add(
        new CustomElementRule(
            "preset_delete_account_global",
            "[All Apps] Block 'Delete account' action",
            "*",
            "",
            "delete account",
            "",
            "account",
            ELEMENT_ACTION_EJECT_ON_MATCH,
            true,
            0L));
    presets.add(
        new CustomElementRule(
            "preset_deactivate_account_global",
            "[All Apps] Block 'Deactivate account' action",
            "*",
            "",
            "deactivate account",
            "",
            "account",
            ELEMENT_ACTION_EJECT_ON_MATCH,
            true,
            0L));
    return presets;
  }

  public static void setLastCapturedElementJson(Context context, String json) {
    getPrefs(context)
        .edit()
        .putString(KEY_LAST_CAPTURED_ELEMENT_JSON, json != null ? json.trim() : "")
        .apply();
  }

  public static String getLastCapturedElementJson(Context context) {
    return getPrefs(context).getString(KEY_LAST_CAPTURED_ELEMENT_JSON, "");
  }

  public static final int CHROMIUM_URL_BLOCKLIST_MAX = 1000;
  public static final int COREDPC_URL_BLOCKLIST_SAFE_CAP = 950;

  public static final class UrlBlocklistQuotaInfo {
    public final int customCount;
    public final int systemReservedCount;
    public final int adultPackCount;
    public final int totalUsed;
    public final int maxLimit;
    public final int customPrioritySlotsLeft;

    public UrlBlocklistQuotaInfo(
        int customCount,
        int systemReservedCount,
        int adultPackCount,
        int totalUsed,
        int maxLimit,
        int customPrioritySlotsLeft) {
      this.customCount = customCount;
      this.systemReservedCount = systemReservedCount;
      this.adultPackCount = adultPackCount;
      this.totalUsed = totalUsed;
      this.maxLimit = maxLimit;
      this.customPrioritySlotsLeft = customPrioritySlotsLeft;
    }
  }

  public static UrlBlocklistQuotaInfo getUrlBlocklistQuotaInfo(Context context) {
    UrlBlocklistQuotaInfo[] out = new UrlBlocklistQuotaInfo[1];
    buildEffectiveBlockedUrls(context, out);
    return out[0];
  }

  /**
   * Normalizes a domain/URL policy pattern (e.g. {@code "https://www.reddit.com/r/learn/*"} ->
   * {@code "reddit.com/r/learn"}) while preserving path/query casing and rejecting plain keyword
   * exceptions that contain no domain host. Preserves standalone {@code "*"} for Allowlist-Only
   * blocklist rules.
   */
  public static String normalizeUrlPatternForPolicy(String rawEntry) {
    if (rawEntry == null) {
      return "";
    }
    String s = rawEntry.trim();
    if (s.isEmpty()) {
      return "";
    }
    if ("*".equals(s)) {
      return "*";
    }
    int schemeIdx = s.indexOf("://");
    if (schemeIdx >= 0) {
      String scheme = s.substring(0, schemeIdx).toLowerCase(Locale.ROOT);
      if (!"http".equals(scheme) && !"https".equals(scheme)) {
        return "";
      }
      s = s.substring(schemeIdx + 3);
    }
    boolean exactHostOnly = s.startsWith(".");
    if (exactHostOnly) {
      s = s.substring(1);
    } else if (s.startsWith("*.")) {
      s = s.substring(2);
    }
    s = stripAuthorityUserinfo(s);
    if (s == null || s.isEmpty()) {
      return "";
    }
    int hostEnd = s.length();
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '/' || c == '?' || c == '#' || c == ':') {
        hostEnd = i;
        break;
      }
      if (Character.isWhitespace(c)) {
        return "";
      }
    }
    String host = normalizeUrlHost(s.substring(0, hostEnd), !exactHostOnly);
    if (!isValidUrlHost(host)) {
      return "";
    }
    int restStart = hostEnd;
    if (restStart < s.length() && s.charAt(restStart) == ':') {
      restStart++;
      while (restStart < s.length()) {
        char c = s.charAt(restStart);
        if (c == '/' || c == '?' || c == '#') {
          break;
        }
        if (c < '0' || c > '9') {
          return "";
        }
        restStart++;
      }
    }
    String rest = restStart < s.length() ? s.substring(restStart) : "";
    int fragIdx = rest.indexOf('#');
    if (fragIdx >= 0) {
      rest = rest.substring(0, fragIdx);
    }
    for (int i = 0; i < rest.length(); i++) {
      if (Character.isWhitespace(rest.charAt(i))) {
        return "";
      }
    }
    rest = decodeUnreservedPercent(rest);
    if (!rest.contains("?") && rest.endsWith("/*")) {
      rest = rest.substring(0, rest.length() - 2);
    }
    rest = canonicalizeRestPathAndQuery(rest);
    if ("/".equals(rest)) {
      rest = "";
    } else if (rest.startsWith("/?")) {
      rest = rest.substring(1);
    }
    return (exactHostOnly ? "." : "") + host + rest;
  }

  private static boolean hostMatchesPattern(
      String candidateHostLower, String patternHostLower, boolean exactHostOnly) {
    if (exactHostOnly) {
      return candidateHostLower.equals(patternHostLower);
    }
    if (candidateHostLower.equals(patternHostLower)
        || candidateHostLower.endsWith("." + patternHostLower)) {
      return true;
    }
    if (patternHostLower.startsWith("m.")) {
      String desktopPat = patternHostLower.substring(2);
      if (isValidUrlHost(desktopPat)
          && (candidateHostLower.equals(desktopPat)
              || candidateHostLower.endsWith("." + desktopPat))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Matches an active URL (or domain host) against a domain or subpage URL pattern with path/query
   * boundary checking.
   */
  public static boolean matchesUrlPattern(String candidateUrl, String rawOrNormalizedPattern) {
    String cand = extractNormalizedUrlFromOmniboxText(candidateUrl);
    if (cand.isEmpty()) {
      return false;
    }
    String pat = normalizeUrlPatternForPolicy(rawOrNormalizedPattern);
    if (pat.isEmpty()) {
      return false;
    }
    if ("*".equals(pat)) {
      return true;
    }
    boolean exactHostOnly = pat.startsWith(".");
    String patNoDot = exactHostOnly ? pat.substring(1) : pat;

    int candSep = cand.indexOf('/');
    int candQ = cand.indexOf('?');
    if (candSep < 0 || (candQ >= 0 && candQ < candSep)) {
      candSep = candQ;
    }
    String candHostLower =
        (candSep >= 0 ? cand.substring(0, candSep) : cand).toLowerCase(Locale.ROOT);
    String candRest = candSep >= 0 ? cand.substring(candSep) : "";

    int patSep = patNoDot.indexOf('/');
    int patQ = patNoDot.indexOf('?');
    if (patSep < 0 || (patQ >= 0 && patQ < patSep)) {
      patSep = patQ;
    }
    String patHostLower =
        (patSep >= 0 ? patNoDot.substring(0, patSep) : patNoDot).toLowerCase(Locale.ROOT);
    String patRest = patSep >= 0 ? patNoDot.substring(patSep) : "";

    if (!hostMatchesPattern(candHostLower, patHostLower, exactHostOnly)) {
      return false;
    }
    if (patRest.isEmpty()) {
      return true;
    }
    String candRestNorm = lowercasePathPreservingQuery(candRest);
    String patRestNorm = lowercasePathPreservingQuery(patRest);
    if (patRestNorm.contains("*")) {
      return matchesWildcardGlob(candRestNorm, patRestNorm);
    }
    if (!candRestNorm.startsWith(patRestNorm)) {
      return false;
    }
    if (candRestNorm.length() == patRestNorm.length()) {
      return true;
    }
    char nextChar = candRestNorm.charAt(patRestNorm.length());
    if (patRestNorm.contains("?")) {
      return nextChar == '&';
    }
    return nextChar == '/' || nextChar == '?';
  }

  static int getUrlPatternSpecificity(String normalizedPattern) {
    if (normalizedPattern == null || normalizedPattern.isEmpty()) {
      return 0;
    }
    if ("*".equals(normalizedPattern)) {
      return 1;
    }
    return normalizedPattern.startsWith(".")
        ? normalizedPattern.length() - 1
        : normalizedPattern.length();
  }

  public static String findMatchingUrlAllowlistRule(
      String candidateUrl, java.util.Collection<String> exceptionEntries) {
    if (candidateUrl == null
        || candidateUrl.isEmpty()
        || exceptionEntries == null
        || exceptionEntries.isEmpty()) {
      return null;
    }
    String bestRule = null;
    int bestScore = 0;
    for (String entry : exceptionEntries) {
      String normPat = normalizeUrlPatternForPolicy(entry);
      if (normPat.isEmpty() || "*".equals(normPat)) {
        continue;
      }
      if (matchesUrlPattern(candidateUrl, normPat)) {
        int score = getUrlPatternSpecificity(normPat);
        if (score > bestScore) {
          bestScore = score;
          bestRule = normPat;
        }
      }
    }
    return bestRule;
  }

  public static int findLongestBlockedUrlMatchLength(
      String candidateUrl, java.util.Collection<String> blocklistEntries) {
    if (candidateUrl == null
        || candidateUrl.isEmpty()
        || blocklistEntries == null
        || blocklistEntries.isEmpty()) {
      return 0;
    }
    int bestScore = 0;
    for (String entry : blocklistEntries) {
      String normPat = normalizeUrlPatternForPolicy(entry);
      if (normPat.isEmpty()) {
        continue;
      }
      if (matchesUrlPattern(candidateUrl, normPat)) {
        int score = getUrlPatternSpecificity(normPat);
        if (score > bestScore) {
          bestScore = score;
        }
      }
    }
    return bestScore;
  }

  public static boolean hasCustomBlocklistWildcardAll(Context context) {
    for (String entry : getBrowserUrlBlocklist(context)) {
      if ("*".equals(entry != null ? entry.trim() : "")) {
        return true;
      }
    }
    return false;
  }

  static List<String> buildEffectiveAllowedUrlsFromEntries(
      java.util.Collection<String> exceptionEntries) {
    java.util.LinkedHashSet<String> allowed = new java.util.LinkedHashSet<>();
    if (exceptionEntries != null) {
      for (String raw : exceptionEntries) {
        if (allowed.size() >= COREDPC_URL_BLOCKLIST_SAFE_CAP) {
          break;
        }
        String norm = normalizeUrlPatternForPolicy(raw);
        if (norm.isEmpty() || "*".equals(norm)) {
          continue;
        }
        allowed.add(norm);
        // Also emit desktop host when user pasted a mobile m.* URL so links work across views
        if (norm.startsWith("m.") && allowed.size() < COREDPC_URL_BLOCKLIST_SAFE_CAP) {
          String strippedM = norm.substring(2);
          int sep = strippedM.indexOf('/');
          int q = strippedM.indexOf('?');
          if (sep < 0 || (q >= 0 && q < sep)) {
            sep = q;
          }
          String hostPart = (sep >= 0 ? strippedM.substring(0, sep) : strippedM).toLowerCase(Locale.ROOT);
          if (isValidUrlHost(hostPart)) {
            allowed.add(strippedM);
          }
        }
      }
    }
    return new ArrayList<>(allowed);
  }

  public static List<String> buildEffectiveAllowedUrls(Context context) {
    return buildEffectiveAllowedUrlsFromEntries(getBuiltinPackExceptionsPreservingCase(context));
  }

  /**
   * Builds the set of host/stem tokens in an active allowlisted URL rule that Accessibility should
   * suppress while the user remains on that explicitly permitted domain or subpage.
   */
  public static Set<String> buildAllowlistSuppressionTokens(
      String matchedAllowRule, boolean includeBrandStem) {
    Set<String> tokens = new HashSet<>();
    String norm = normalizeUrlPatternForPolicy(matchedAllowRule).toLowerCase(Locale.ROOT);
    if (norm.isEmpty() || "*".equals(norm)) {
      return tokens;
    }
    tokens.add(norm);
    if (norm.startsWith(".")) {
      norm = norm.substring(1);
      tokens.add(norm);
    }
    int sep = norm.indexOf('/');
    int q = norm.indexOf('?');
    if (sep < 0 || (q >= 0 && q < sep)) {
      sep = q;
    }
    String host = sep >= 0 ? norm.substring(0, sep) : norm;
    if (!host.isEmpty()) {
      tokens.add(host);
      tokens.add("www." + host);
      if (host.startsWith("m.")) {
        String desktopHost = host.substring(2);
        if (isValidUrlHost(desktopHost)) {
          tokens.add(desktopHost);
          tokens.add("www." + desktopHost);
          host = desktopHost;
        }
      } else {
        tokens.add("m." + host);
      }
      // Also suppress parent domains (e.g. "wikipedia.org" for "en.wikipedia.org") while on the
      // matched allowlist screen so broader parent-domain blocks do not override specific allows.
      String parentCandidate = host.startsWith("www.") ? host.substring(4) : host;
      while (true) {
        int nextDot = parentCandidate.indexOf('.');
        if (nextDot < 0) {
          break;
        }
        String parent = parentCandidate.substring(nextDot + 1);
        int parentDot = parent.indexOf('.');
        if (parentDot <= 0) {
          break;
        }
        int lastDot = parent.lastIndexOf('.');
        String sld = parent.substring(0, lastDot);
        String tld = parent.substring(lastDot + 1);
        if (!(sld.length() <= 3 && tld.length() == 2 && sld.indexOf('.') < 0)) {
          tokens.add(parent);
        }
        parentCandidate = parent;
      }
      if (includeBrandStem) {
        int dot = host.indexOf('.');
        if (dot > 0) {
          String stem = host.substring(0, dot);
          if (shouldIndexUrlStemAsKeyword(stem)) {
            tokens.add(stem);
          }
        }
      }
    }
    return tokens;
  }

  static String normalizeBlockedUrlEntry(String rawEntry) {
    if (rawEntry == null) {
      return "";
    }
    String clean =
        rawEntry
            .trim()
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
    return clean;
  }

  static List<String> filterBlockedUrlsByExceptions(
      List<String> customList, Set<String> exceptions) {
    if (customList == null || customList.isEmpty() || exceptions == null || exceptions.isEmpty()) {
      return customList != null ? customList : new ArrayList<>();
    }
    Set<String> normalizedExceptions = new HashSet<>();
    for (String ex : exceptions) {
      String normEx = normalizeUrlPatternForPolicy(ex);
      if (!normEx.isEmpty()) {
        normalizedExceptions.add(normEx.toLowerCase(Locale.ROOT));
      }
    }
    List<String> filtered = new ArrayList<>(customList.size());
    for (String entry : customList) {
      if (entry == null) {
        continue;
      }
      String rawLower = entry.trim().toLowerCase(Locale.ROOT);
      String normalizedHost = normalizeBlockedUrlEntry(entry);
      String normalizedPattern = normalizeUrlPatternForPolicy(entry).toLowerCase(Locale.ROOT);
      if (exceptions.contains(rawLower)
          || (!normalizedHost.isEmpty() && exceptions.contains(normalizedHost))
          || (!normalizedPattern.isEmpty() && normalizedExceptions.contains(normalizedPattern))) {
        continue;
      }
      filtered.add(entry);
    }
    return filtered;
  }

  static List<String> buildSharedHostDohBypassBlockPatterns(
      String lockedPrivateDnsHost, String browserDohMode, String browserDohTemplate) {
    String cleanLockedHost = lockedPrivateDnsHost != null ? lockedPrivateDnsHost.trim() : "";
    boolean hasFilteringPrivateDns =
        !cleanLockedHost.isEmpty()
            && !DNS_MODE_LOCKED_OFF.equalsIgnoreCase(cleanLockedHost)
            && !DNS_MODE_LOCKED_AUTOMATIC.equalsIgnoreCase(cleanLockedHost);
    String cleanDohMode = browserDohMode != null ? browserDohMode.trim() : "";
    boolean hasBrowserDoh = !cleanDohMode.isEmpty() && !"off".equalsIgnoreCase(cleanDohMode);
    if (!hasFilteringPrivateDns && !hasBrowserDoh) {
      return Collections.emptyList();
    }

    // Always block the whole shared-host DoH endpoints in browser URLBlocklist even when
    // forceBrowserDoH / secure mode points at CleanBrowsing/NextDNS/ControlD: Chromium's native
    // C++ DNS resolver uses DnsOverHttpsTemplates directly below tab/navigation URLBlocklist,
    // and dashboards live on separate domains (my.cleanbrowsing.org, my.nextdns.io, controld.com).
    return Arrays.asList(
        "cloudflare-dns.com",
        "dns-unfiltered.adguard-dns.com",
        "dns.adguard.com",
        "dns.google",
        "dns.nextdns.io",
        "dns.quad9.net",
        "doh.cleanbrowsing.org",
        "freedns.controld.com");
  }

  private static List<String> buildEffectiveBlockedUrls(
      Context context, UrlBlocklistQuotaInfo[] quotaOut) {
    List<String> customList =
        filterBlockedUrlsByExceptions(
            getEffectiveCustomBlockedUrls(context), getBuiltinPackExceptionsSet(context));
    Set<String> systemFixed = new java.util.LinkedHashSet<>();
    if (isBrowserSafeSearchForced(context)) {
      // Multi-engine SafeSearch enforcement: block SafeSearch-Off URL flags & preference pages
      systemFixed.add("google.com/safesearch*");
      systemFixed.add("www.google.com/safesearch*");
      systemFixed.add("google.com/preferences*");
      systemFixed.add("www.google.com/preferences*");
      systemFixed.add("google.com/*safe=off*");
      systemFixed.add("www.google.com/*safe=off*");
      systemFixed.add("google.com/*safe=images*");
      systemFixed.add("www.google.com/*safe=images*");
      systemFixed.add("duckduckgo.com/?*kp=-2*");
      systemFixed.add("duckduckgo.com/?*kp=-1*");
      systemFixed.add("duckduckgo.com/settings*");
      systemFixed.add("start.duckduckgo.com/?*kp=-2*");
      systemFixed.add("bing.com/*adlt=off*");
      systemFixed.add("bing.com/*adlt=demote*");
      systemFixed.add("www.bing.com/*adlt=off*");
      systemFixed.add("www.bing.com/account/general*");
      systemFixed.add("search.brave.com/*safesearch=off*");
      systemFixed.add("search.yahoo.com/preferences*");
      systemFixed.add("search.yahoo.com/*vm=p*");
      systemFixed.add("ecosia.org/*safesearch=0*");
      systemFixed.add("www.ecosia.org/*safesearch=0*");
      systemFixed.add("qwant.com/*&s=0*");
      systemFixed.add("qwant.com/*?s=0*");
    }
    if (isShortsAndReelsBlocked(context)) {
      systemFixed.add("youtube.com/shorts*");
      systemFixed.add("m.youtube.com/shorts*");
      systemFixed.add("instagram.com/reels*");
      systemFixed.add("facebook.com/reel*");
    }
    if (isTelegramAdultShieldEnabled(context)) {
      systemFixed.add("t.me/joinchat*");
      systemFixed.add("t.me/+*");
      systemFixed.add("telegram.me/joinchat*");
    }
    systemFixed.addAll(
        buildSharedHostDohBypassBlockPatterns(
            getLockedPrivateDnsHost(context),
            getBrowserDohMode(context),
            getBrowserDohTemplate(context)));
    boolean adultPackOn = isBuiltinAdultPackEnabled(context);
    int seUrlBudget =
        Math.min(
            adultPackOn ? 480 : COREDPC_URL_BLOCKLIST_SAFE_CAP,
            Math.max(0, CHROMIUM_URL_BLOCKLIST_MAX - systemFixed.size()));
    List<String> searchEngineBlocked = SearchEngineCatalog.getBlockedDomainsForPolicy(context);
    int seAdded = 0;
    for (String seDomain : searchEngineBlocked) {
      if (seAdded >= seUrlBudget) {
        break;
      }
      systemFixed.add(seDomain);
      seAdded++;
    }
    int systemReservedCount = systemFixed.size();
    int customBudget = Math.max(0, CHROMIUM_URL_BLOCKLIST_MAX - systemReservedCount);
    int customUsed = Math.min(customList.size(), customBudget);
    List<String> blockedUrls = new ArrayList<>(systemReservedCount + customUsed);
    for (int i = 0; i < customUsed; i++) {
      blockedUrls.add(customList.get(i));
    }
    blockedUrls.addAll(systemFixed);
    if (adultPackOn) {
      for (String d : getBuiltinAdultPackDomains(context)) {
        if (blockedUrls.size() >= COREDPC_URL_BLOCKLIST_SAFE_CAP) {
          break; // Stay within Chromium's 1,000-entry URLBlocklist limit
        }
        blockedUrls.add(d);
      }
    }
    int adultPackUsed = Math.max(0, blockedUrls.size() - customUsed - systemReservedCount);
    if (quotaOut != null && quotaOut.length > 0) {
      quotaOut[0] =
          computeUrlBlocklistQuotaInfo(customUsed, systemReservedCount, adultPackUsed);
    }
    return blockedUrls;
  }

  static UrlBlocklistQuotaInfo computeUrlBlocklistQuotaInfo(
      int customCount, int systemReservedCount, int adultPackUsed) {
    int totalUsed =
        Math.min(CHROMIUM_URL_BLOCKLIST_MAX, customCount + systemReservedCount + adultPackUsed);
    int customPrioritySlotsLeft =
        Math.max(0, COREDPC_URL_BLOCKLIST_SAFE_CAP - customCount - systemReservedCount);
    return new UrlBlocklistQuotaInfo(
        customCount,
        systemReservedCount,
        adultPackUsed,
        totalUsed,
        CHROMIUM_URL_BLOCKLIST_MAX,
        customPrioritySlotsLeft);
  }

  public static java.util.LinkedHashSet<String> getEffectiveForcedEdgeExtensions(Context context) {
    java.util.LinkedHashSet<String> forcedExtensions = new java.util.LinkedHashSet<>();
    if (isEdgePluckyEnforced(context)) {
      forcedExtensions.add(
          "mbiehjpcjnckjbpegnahbjgeddpmeigj;https://edge.microsoft.com/extensionwebstorebase/v1/crx");
    }
    forcedExtensions.addAll(getCustomBrowserExtensions(context));
    return forcedExtensions;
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
    if (SearchEngineCatalog.getSearchEngineMode(context)
        == SearchEngineCatalog.MODE_STRICT_ALLOWLIST) {
      SearchEngineCatalog.MajorEngine primaryEngine =
          SearchEngineCatalog.getPrimaryAllowedEngine(context);
      if (primaryEngine != null && !TextUtils.isEmpty(primaryEngine.safeSearchUrlTemplate)) {
        browserRestrictions.putBoolean("DefaultSearchProviderEnabled", true);
        browserRestrictions.putString("DefaultSearchProviderName", primaryEngine.displayName);
        browserRestrictions.putString(
            "DefaultSearchProviderSearchURL", primaryEngine.safeSearchUrlTemplate);
      }
    }
    List<String> blockedUrls = buildEffectiveBlockedUrls(context, null);
    String[] blockedArray = blockedUrls.toArray(new String[0]);
    if (!blockedUrls.isEmpty()) {
      browserRestrictions.putStringArray("URLBlocklist", blockedArray);
      browserRestrictions.putStringArray("URLBlacklist", blockedArray);
    }
    List<String> allowedUrls = buildEffectiveAllowedUrls(context);
    String[] allowedArray = allowedUrls.toArray(new String[0]);
    if (!allowedUrls.isEmpty()) {
      browserRestrictions.putStringArray("URLAllowlist", allowedArray);
      browserRestrictions.putStringArray("URLWhitelist", allowedArray);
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
    // Ensure Chromium browsers (Chrome, MS Edge) expose the full unfiltered DOM accessibility tree
    browserRestrictions.putBoolean("AccessibilityPerformanceFilteringAllowed", false);

    boolean hasBrowserHardening =
        isBrowserIncognitoDisabled(context)
            || isBrowserSafeSearchForced(context)
            || ytMode > 0
            || isBrowserHistoryLocked(context)
            || SearchEngineCatalog.getSearchEngineMode(context)
                == SearchEngineCatalog.MODE_STRICT_ALLOWLIST
            || !blockedUrls.isEmpty()
            || !allowedUrls.isEmpty()
            || (!TextUtils.isEmpty(dohMode) && !"off".equalsIgnoreCase(dohMode))
            || isEdgePluckyEnforced(context)
            || !getCustomBrowserExtensions(context).isEmpty();
    if (hasBrowserHardening) {
      // 2 = DeveloperToolsDisallowed (blocks remote DevTools inspection & DOM/extension tampering)
      browserRestrictions.putInt("DeveloperToolsAvailability", 2);
    }

    for (String pkg : BROWSER_AND_WEBVIEW_PACKAGES) {
      try {
        Bundle pkgRestrictions = new Bundle(browserRestrictions);
        if ("com.microsoft.emmx".equals(pkg)) {
          if (isBrowserIncognitoDisabled(context)) {
            pkgRestrictions.putInt("InPrivateModeAvailability", 1);
          }
          java.util.LinkedHashSet<String> forcedExtensions =
              getEffectiveForcedEdgeExtensions(context);
          if (!forcedExtensions.isEmpty()) {
            pkgRestrictions.putStringArray(
                "ExtensionInstallForcelist", forcedExtensions.toArray(new String[0]));
            String extSettingsJson = buildEdgeExtensionSettingsJson(forcedExtensions);
            if (!TextUtils.isEmpty(extSettingsJson)) {
              pkgRestrictions.putString("ExtensionSettings", extSettingsJson);
            }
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
          if (!allowedUrls.isEmpty()) {
            updated.putStringArray(webViewPrefix + "URLAllowlist", allowedArray);
            updated.putStringArray(webViewPrefix + "URLWhitelist", allowedArray);
          }
        }
        dpm.setApplicationRestrictions(admin, hostPkg, updated);
      } catch (SecurityException | IllegalArgumentException e) {
        Log.d(TAG, "Host package restrictions skipped for " + hostPkg + ": " + e.getMessage());
      }
    }
  }

  static String buildEdgeExtensionSettingsJson(java.util.Collection<String> forcedExtensions) {
    if (forcedExtensions == null || forcedExtensions.isEmpty()) {
      return "";
    }
    try {
      JSONObject root = new JSONObject();
      for (String entry : forcedExtensions) {
        if (entry == null) {
          continue;
        }
        String trimmed = entry.trim();
        if (trimmed.isEmpty()) {
          continue;
        }
        String[] parts = trimmed.split(";", 2);
        String extId = parts[0].trim();
        if (extId.isEmpty()) {
          continue;
        }
        JSONObject cfg = new JSONObject();
        cfg.put("installation_mode", "force_installed");
        if (parts.length > 1 && !parts[1].trim().isEmpty()) {
          cfg.put("update_url", parts[1].trim());
        }
        root.put(extId, cfg);
      }
      return root.length() > 0 ? root.toString() : "";
    } catch (Exception e) {
      return "";
    }
  }

  public static List<String> getInstalledBrowsers(Context context) {
    PackageManager pm = context.getPackageManager();
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    Intent probe = new Intent(Intent.ACTION_MAIN);
    probe.addCategory(Intent.CATEGORY_APP_BROWSER);
    int flags =
        Util.SDK_INT >= VERSION_CODES.N
            ? (PackageManager.MATCH_ALL | PackageManager.MATCH_UNINSTALLED_PACKAGES)
            : PackageManager.MATCH_ALL;
    List<ResolveInfo> handlers = pm.queryIntentActivities(probe, flags);
    Set<String> pkgs = new LinkedHashSet<>();
    for (ResolveInfo res : handlers) {
      if (res.activityInfo != null && !TextUtils.isEmpty(res.activityInfo.packageName)) {
        String pkg = res.activityInfo.packageName;
        if (!context.getPackageName().equals(pkg)
            && !"com.android.htmlviewer".equals(pkg)
            && !"com.google.android.HtmlViewer".equals(pkg)
            && !"com.android.captiveportallogin".equals(pkg)
            && !"com.google.android.captiveportallogin".equals(pkg)
            && isPackageInstalledEvenIfHidden(context, pm, dpm, admin, pkg)) {
          pkgs.add(pkg);
        }
      }
    }
    for (String pkg : BROWSER_AND_WEBVIEW_PACKAGES) {
      if (!"com.google.android.webview".equals(pkg)
          && !"com.android.webview".equals(pkg)
          && isPackageInstalledEvenIfHidden(context, pm, dpm, admin, pkg)) {
        pkgs.add(pkg);
      }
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

  static void applyExclusiveBrowserModePrefs(SharedPreferences prefs, boolean enabled) {
    SharedPreferences.Editor ed = prefs.edit().putBoolean(KEY_EXCLUSIVE_BROWSER_MODE, enabled);
    if (enabled) {
      // Exclusive Browser Mode always requires Lock Default Browser so secondary browsers stay hidden.
      ed.putBoolean(KEY_LOCK_DEFAULT_BROWSER, true);
    }
    ed.apply();
  }

  /**
   * Ensures Exclusive Browser Mode stays converged across upgrades/installs so secondary browsers
   * (e.g. Chrome or newly installed browsers) do not stay unhidden when exclusive mode is ON.
   */
  private static void reconcileExclusiveBrowserMode(Context context) {
    if (context == null || !isExclusiveBrowserModeEnabled(context)) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (dpm == null) {
      return;
    }
    if (!getPrefs(context).getBoolean(KEY_LOCK_DEFAULT_BROWSER, false)) {
      getPrefs(context).edit().putBoolean(KEY_LOCK_DEFAULT_BROWSER, true).apply();
    }
    PackageManager pm = context.getPackageManager();
    String chosenPkg = getLockedDefaultBrowserPackage(context);
    Set<String> suspendedFallback =
        getPrefs(context).getStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, Collections.emptySet());
    Set<String> candidates = new HashSet<>(Arrays.asList(BROWSER_AND_WEBVIEW_PACKAGES));
    candidates.addAll(getInstalledUnmanagedBrowsers(context));
    for (String pkg : candidates) {
      if (TextUtils.isEmpty(pkg)
          || pkg.equals(chosenPkg)
          || "com.google.android.webview".equals(pkg)
          || "com.android.webview".equals(pkg)
          || isExemptSystemPackage(context, pkg)
          || suspendedFallback.contains(pkg)) {
        continue;
      }
      if (!isPackageInstalledEvenIfHidden(context, pm, dpm, admin, pkg)) {
        continue;
      }
      try {
        if (!dpm.isApplicationHidden(admin, pkg)) {
          updatePersistentDefaultApps(context);
          return;
        }
      } catch (SecurityException | IllegalArgumentException ignored) {
      }
    }
  }

  public static void setExclusiveBrowserModeDirect(Context context, boolean enabled) {
    applyExclusiveBrowserModePrefs(getPrefs(context), enabled);
    removePendingChange(context, ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE);
    if (enabled) {
      removePendingChange(context, ACTION_TYPE_SET_BROWSER_POLICY + ":" + KEY_LOCK_DEFAULT_BROWSER);
    }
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

    // 3. Handle Exclusive Browser Mode: first unhide/unsuspend designated browser so intent queries find it
    if ((enableLock || exclusiveBrowser) && !TextUtils.isEmpty(targetBrowserPkg)) {
      try {
        setApplicationHiddenIdempotent(dpm, admin, targetBrowserPkg, false);
      } catch (Exception ignored) {}
    }

    Set<String> hiddenByExclusive =
        new HashSet<>(
            getPrefs(context)
                .getStringSet(KEY_EXCLUSIVE_HIDDEN_BROWSERS, Collections.emptySet()));
    Set<String> suspendedByExclusive =
        new HashSet<>(
            getPrefs(context)
                .getStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, Collections.emptySet()));
    if (!exclusiveBrowser) {
      if (!hiddenByExclusive.isEmpty()) {
        for (String hPkg : hiddenByExclusive) {
          try {
            setApplicationHiddenIdempotent(dpm, admin, hPkg, false);
          } catch (Exception e) {
            Log.w(TAG, "Failed unhiding secondary browser: " + hPkg, e);
          }
        }
        getPrefs(context)
            .edit()
            .putStringSet(KEY_EXCLUSIVE_HIDDEN_BROWSERS, Collections.emptySet())
            .apply();
        hiddenByExclusive.clear();
      }
      if (!suspendedByExclusive.isEmpty()) {
        getPrefs(context).edit().putStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, Collections.emptySet()).apply();
        unsuspendPackagesIfUnheld(context, suspendedByExclusive);
        suspendedByExclusive.clear();
      }
    }

    if (enableLock || exclusiveBrowser) {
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
        Set<String> managedBrowsers = new HashSet<>(Arrays.asList(BROWSER_AND_WEBVIEW_PACKAGES));
        for (ResolveInfo res : handlers) {
          if (res.activityInfo != null
              && managedBrowsers.contains(res.activityInfo.packageName)) {
            chosenBrowser =
                new ComponentName(res.activityInfo.packageName, res.activityInfo.name);
            break;
          }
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

      // 5. Exclusive Browser Mode: HIDE all secondary browsers (eliminates Chrome/Google redirects & pickers);
      // fall back to suspend only if setApplicationHidden fails on a protected WebView provider.
      if (exclusiveBrowser) {
        String chosenPkg =
            chosenBrowser != null ? chosenBrowser.getPackageName() : targetBrowserPkg;
        Set<String> toDisable = new HashSet<>();
        for (String bPkg : BROWSER_AND_WEBVIEW_PACKAGES) {
          if (!bPkg.equals(chosenPkg)
              && !"com.google.android.webview".equals(bPkg)
              && !"com.android.webview".equals(bPkg)
              && !isExemptSystemPackage(context, bPkg)) {
            toDisable.add(bPkg);
          }
        }
        toDisable.addAll(getInstalledUnmanagedBrowsers(context));
        if (!TextUtils.isEmpty(chosenPkg)) {
          toDisable.remove(chosenPkg);
        }

        Set<String> nextHidden = new HashSet<>();
        Set<String> nextSuspended = new HashSet<>();
        for (String pkg : toDisable) {
          try {
            if (!isPackageInstalledEvenIfHidden(context, pm, dpm, admin, pkg)) {
              continue;
            }
            boolean hid = false;
            try {
              hid = setApplicationHiddenIdempotent(dpm, admin, pkg, true);
            } catch (Exception e) {
              Log.w(TAG, "setApplicationHidden failed for " + pkg + "; falling back to suspend", e);
            }
            if (hid) {
              nextHidden.add(pkg);
            } else {
              if (!dpm.isPackageSuspended(admin, pkg)) {
                dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
              }
              nextSuspended.add(pkg);
            }
          } catch (Exception e) {
            Log.w(TAG, "Failed hiding/suspending secondary browser: " + pkg, e);
          }
        }

        for (String prevHidden : hiddenByExclusive) {
          if (!nextHidden.contains(prevHidden)) {
            try {
              setApplicationHiddenIdempotent(dpm, admin, prevHidden, false);
            } catch (Exception e) {
              Log.w(TAG, "Failed unhiding secondary browser: " + prevHidden, e);
            }
          }
        }
        List<String> toRelease = new ArrayList<>();
        for (String prev : new HashSet<>(suspendedByExclusive)) {
          if (!nextSuspended.contains(prev)) {
            toRelease.add(prev);
          }
        }
        getPrefs(context)
            .edit()
            .putStringSet(KEY_EXCLUSIVE_HIDDEN_BROWSERS, nextHidden)
            .putStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, nextSuspended)
            .apply();
        unsuspendPackagesIfUnheld(context, toRelease);
      }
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
        android.os.StrictMode.ThreadPolicy oldPolicy = android.os.StrictMode.getThreadPolicy();
        android.os.StrictMode.setThreadPolicy(
            new android.os.StrictMode.ThreadPolicy.Builder().permitAll().build());
        int res;
        try {
          res = dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, host.trim());
        } finally {
          android.os.StrictMode.setThreadPolicy(oldPolicy);
        }
        if (res != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
          Log.w(TAG, "setGlobalPrivateDnsModeSpecifiedHost returned: " + res);
          return false;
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

  public static final String KEY_RELAUNCH_AFTER_UPDATE_AT = "relaunch_after_update_at";
  private static final long RELAUNCH_AFTER_UPDATE_TTL_MS = 5L * 60L * 1000L;

  public static boolean isRelaunchWindowValid(long markedAtMillis, long nowMillis) {
    return markedAtMillis > 0L
        && nowMillis >= markedAtMillis
        && (nowMillis - markedAtMillis) <= RELAUNCH_AFTER_UPDATE_TTL_MS;
  }

  public static void markPendingRelaunchAfterUpdate(Context context) {
    if (context == null) {
      return;
    }
    getPrefs(context)
        .edit()
        .putLong(KEY_RELAUNCH_AFTER_UPDATE_AT, System.currentTimeMillis())
        .apply();
  }

  public static boolean consumePendingRelaunchAfterUpdate(Context context, long nowMillis) {
    if (context == null) {
      return false;
    }
    long markedAt = getPrefs(context).getLong(KEY_RELAUNCH_AFTER_UPDATE_AT, 0L);
    if (markedAt > 0L) {
      getPrefs(context).edit().remove(KEY_RELAUNCH_AFTER_UPDATE_AT).apply();
    }
    return isRelaunchWindowValid(markedAt, nowMillis);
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
      DNS_EXECUTOR.execute(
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
        DNS_EXECUTOR.execute(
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
    Set<String> copy = packages != null ? new HashSet<>(packages) : new HashSet<>();
    copy.add(context.getPackageName());
    getPrefs(context).edit().putStringSet(KEY_KIOSK_ALLOWED_PACKAGES, copy).apply();
  }

  public static long getKioskEndMillis(Context context) {
    return getPrefs(context).getLong(KEY_KIOSK_END_MILLIS, 0L);
  }

  public static boolean isKioskSessionActive(Context context) {
    return System.currentTimeMillis() < getKioskEndMillis(context);
  }

  private static boolean isExcludedHomePackage(String pkg) {
    if (TextUtils.isEmpty(pkg)) {
      return true;
    }
    String lower = pkg.toLowerCase(Locale.ROOT);
    return "com.android.settings".equals(lower)
        || "android".equals(lower)
        || lower.contains("setupwizard")
        || lower.contains("provision");
  }

  @TargetApi(VERSION_CODES.P)
  public static void startTimedKioskSession(Context context, int durationMinutes) {
    startTimedKioskSession(context, durationMinutes, false);
  }

  @TargetApi(VERSION_CODES.P)
  public static void startTimedKioskSession(
      Context context, int durationMinutes, boolean allowNfcUnlock) {
    if (!Util.isDeviceOwner(context)) {
      return;
    }
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    if (dpm == null) {
      return;
    }
    durationMinutes = Math.max(1, durationMinutes);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    Set<String> allowed = new HashSet<>(getKioskAllowedPackages(context));
    allowed.add(context.getPackageName());

    // CRITICAL: Include ONLY the single resolved/locked default launcher package so the user can
    // navigate to allowed focus apps, never all MATCH_ALL handlers (which includes FallbackHome).
    String homeLauncher = getPrefs(context).getString(KEY_LOCKED_DEFAULT_LAUNCHER_PKG, null);
    if (isExcludedHomePackage(homeLauncher)) {
      homeLauncher = getCurrentHomeLauncherPackage(context);
    }
    if (!isExcludedHomePackage(homeLauncher)) {
      allowed.add(homeLauncher);
    }

    try {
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
    } catch (SecurityException e) {
      Log.w(TAG, "Failed starting timed kiosk session", e);
      return;
    }
    long endMillis = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(durationMinutes);
    getPrefs(context)
        .edit()
        .putLong(KEY_KIOSK_END_MILLIS, endMillis)
        .putBoolean(KEY_KIOSK_NFC_UNLOCK_ENABLED, allowNfcUnlock)
        .apply();
    scheduleNextExactReconcileAlarm(context);
  }

  public static void clearKioskSession(Context context) {
    getPrefs(context)
        .edit()
        .putLong(KEY_KIOSK_END_MILLIS, 0L)
        .putBoolean(KEY_KIOSK_NFC_UNLOCK_ENABLED, false)
        .apply();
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

  public static void setKioskEndMillisDirect(Context context, long endMillis) {
    getPrefs(context).edit().putLong(KEY_KIOSK_END_MILLIS, Math.max(0L, endMillis)).apply();
  }

  /**
   * Computes the earliest allowed end timestamp for ending a Kiosk session early given the
   * configured cooldown delay, ensuring Kiosk cannot end faster than {@code delayMinutes} (or its
   * natural end time if sooner).
   */
  public static long computeKioskEarlyStopEndMillis(
      long nowMillis, long currentEndMillis, int delayMinutes) {
    if (delayMinutes <= 0) {
      return 0L;
    }
    long cooldownEnd = nowMillis + TimeUnit.MINUTES.toMillis(delayMinutes);
    return Math.min(currentEndMillis, cooldownEnd);
  }

  public static boolean isTransferOwnershipWindowActive(Context context) {
    return System.currentTimeMillis()
        < getPrefs(context).getLong(KEY_TRANSFER_OWNERSHIP_UNLOCKED_UNTIL, 0L);
  }

  public static void grantTransferOwnershipWindowDirect(Context context, long durationMillis) {
    long until = System.currentTimeMillis() + Math.max(0L, durationMillis);
    getPrefs(context).edit().putLong(KEY_TRANSFER_OWNERSHIP_UNLOCKED_UNTIL, until).apply();
  }

  public static void clearTransferOwnershipWindow(Context context) {
    getPrefs(context).edit().putLong(KEY_TRANSFER_OWNERSHIP_UNLOCKED_UNTIL, 0L).apply();
  }

  // --- Break-Glass Emergency Recovery & Accountability Partner Passcode ---

  private static final String PBKDF2_SHA256_PREFIX = "pbkdf2_sha256$";
  private static final String PBKDF2_SHA1_PREFIX = "pbkdf2_sha1$";
  private static final String ITER_SHA256_PREFIX = "iter_sha256$";
  private static final int PASSCODE_PBKDF2_ITERATIONS = 65536;
  private static final int PASSCODE_SALT_BYTES = 16;

  public static boolean hasPartnerPasscode(Context context) {
    return !TextUtils.isEmpty(getPrefs(context).getString(KEY_PARTNER_PASSCODE_HASH, ""));
  }

  public static void setPartnerPasscode(Context context, String rawPasscode) {
    String hash = TextUtils.isEmpty(rawPasscode) ? "" : hashPartnerPasscode(rawPasscode.trim());
    getPrefs(context).edit().putString(KEY_PARTNER_PASSCODE_HASH, hash).apply();
    removePendingChange(context, ACTION_TYPE_CLEAR_PASSCODE);
  }

  public static boolean verifyPartnerPasscode(Context context, String inputPasscode) {
    String storedHash = getPrefs(context).getString(KEY_PARTNER_PASSCODE_HASH, "");
    if (TextUtils.isEmpty(storedHash) || TextUtils.isEmpty(inputPasscode)) {
      return false;
    }
    return verifyPartnerPasscodeHash(inputPasscode.trim(), storedHash);
  }

  static String hashPartnerPasscode(String input) {
    byte[] salt = new byte[PASSCODE_SALT_BYTES];
    new SecureRandom().nextBytes(salt);
    String saltHex = toHex(salt);
    byte[] derived = derivePbkdf2("PBKDF2WithHmacSHA256", input, salt, PASSCODE_PBKDF2_ITERATIONS);
    if (derived != null) {
      return PBKDF2_SHA256_PREFIX + PASSCODE_PBKDF2_ITERATIONS + "$" + saltHex + "$" + toHex(derived);
    }
    derived = derivePbkdf2("PBKDF2WithHmacSHA1", input, salt, PASSCODE_PBKDF2_ITERATIONS);
    if (derived != null) {
      return PBKDF2_SHA1_PREFIX + PASSCODE_PBKDF2_ITERATIONS + "$" + saltHex + "$" + toHex(derived);
    }
    byte[] iterHash = deriveIteratedSha256(input, salt, 10000);
    if (iterHash != null) {
      return ITER_SHA256_PREFIX + 10000 + "$" + saltHex + "$" + toHex(iterHash);
    }
    throw new IllegalStateException("No secure hash algorithm available for partner passcode");
  }

  static boolean verifyPartnerPasscodeHash(String input, String storedHash) {
    if (input == null || input.isEmpty() || storedHash == null || storedHash.isEmpty()) {
      return false;
    }
    if (storedHash.startsWith(PBKDF2_SHA256_PREFIX)
        || storedHash.startsWith(PBKDF2_SHA1_PREFIX)
        || storedHash.startsWith(ITER_SHA256_PREFIX)) {
      String[] parts = storedHash.split("\\$");
      if (parts.length != 4) {
        return false;
      }
      int iterations;
      try {
        iterations = Integer.parseInt(parts[1]);
      } catch (NumberFormatException e) {
        return false;
      }
      if (iterations <= 0) {
        return false;
      }
      byte[] salt = fromHex(parts[2]);
      byte[] expected = fromHex(parts[3]);
      if (salt == null || expected == null) {
        return false;
      }
      byte[] actual;
      if (storedHash.startsWith(PBKDF2_SHA256_PREFIX)) {
        actual = derivePbkdf2("PBKDF2WithHmacSHA256", input, salt, iterations);
      } else if (storedHash.startsWith(PBKDF2_SHA1_PREFIX)) {
        actual = derivePbkdf2("PBKDF2WithHmacSHA1", input, salt, iterations);
      } else {
        actual = deriveIteratedSha256(input, salt, iterations);
      }
      return actual != null && MessageDigest.isEqual(actual, expected);
    }
    // Backward-compatible verification for legacy SHA-256 stored hashes
    String legacy = legacySha256(input);
    return legacy != null
        && MessageDigest.isEqual(
            legacy.getBytes(StandardCharsets.UTF_8), storedHash.getBytes(StandardCharsets.UTF_8));
  }

  private static byte[] derivePbkdf2(String algorithm, String input, byte[] salt, int iterations) {
    try {
      SecretKeyFactory skf = SecretKeyFactory.getInstance(algorithm);
      PBEKeySpec spec = new PBEKeySpec(input.toCharArray(), salt, iterations, 256);
      return skf.generateSecret(spec).getEncoded();
    } catch (Exception e) {
      return null;
    }
  }

  private static byte[] deriveIteratedSha256(String input, byte[] salt, int iterations) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update(salt);
      byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
      for (int i = 1; i < iterations; i++) {
        digest.reset();
        digest.update(salt);
        hash = digest.digest(hash);
      }
      return hash;
    } catch (NoSuchAlgorithmException e) {
      return null;
    }
  }

  static String legacySha256(String input) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] bytes =
          digest.digest(("testdpc_selfcontrol_salt:" + input).getBytes(StandardCharsets.UTF_8));
      return toHex(bytes);
    } catch (NoSuchAlgorithmException e) {
      return null;
    }
  }

  private static String toHex(byte[] bytes) {
    StringBuilder sb = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      sb.append(String.format(Locale.ROOT, "%02x", b));
    }
    return sb.toString();
  }

  private static byte[] fromHex(String hex) {
    if (hex == null || (hex.length() % 2) != 0) {
      return null;
    }
    int len = hex.length() / 2;
    byte[] out = new byte[len];
    for (int i = 0; i < len; i++) {
      int hi = Character.digit(hex.charAt(i * 2), 16);
      int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
      if (hi < 0 || lo < 0) {
        return null;
      }
      out[i] = (byte) ((hi << 4) + lo);
    }
    return out;
  }

  public static int getAuthorityMode(Context context) {
    if (Util.isDeviceOwner(context)) {
      return AUTHORITY_DEVICE_OWNER;
    }
    if (Util.isProfileOwner(context)) {
      return Util.isManagedProfile(context) ? AUTHORITY_WORK_PROFILE_PO : AUTHORITY_PERSONAL_PO;
    }
    try {
      DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
      ComponentName admin = DeviceAdminReceiver.getComponentName(context);
      if (dpm != null && dpm.isAdminActive(admin)) {
        return AUTHORITY_ADMIN_ONLY;
      }
    } catch (Exception ignored) {
    }
    return AUTHORITY_NONE;
  }

  public static boolean isDeviceOwnerOnlyRestriction(String restrictionKey) {
    if (restrictionKey == null || restrictionKey.isEmpty()) {
      return false;
    }
    return UserManager.DISALLOW_SAFE_BOOT.equals(restrictionKey)
        || UserManager.DISALLOW_FACTORY_RESET.equals(restrictionKey)
        || UserManager.DISALLOW_CONFIG_DATE_TIME.equals(restrictionKey)
        || UserManager.DISALLOW_ADD_USER.equals(restrictionKey)
        || UserManager.DISALLOW_USER_SWITCH.equals(restrictionKey)
        || "no_add_managed_profile".equals(restrictionKey)
        || "no_add_private_profile".equals(restrictionKey)
        || UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY.equals(restrictionKey)
        || UserManager.DISALLOW_CONFIG_PRIVATE_DNS.equals(restrictionKey)
        || UserManager.DISALLOW_NETWORK_RESET.equals(restrictionKey)
        || UserManager.DISALLOW_CONFIG_TETHERING.equals(restrictionKey);
  }

  public static boolean isAccessibilitySafeModeGuardEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_A11Y_SAFE_MODE_GUARD, false);
  }

  public static void setAccessibilitySafeModeGuardDirect(Context context, boolean enable) {
    getPrefs(context).edit().putBoolean(KEY_A11Y_SAFE_MODE_GUARD, enable).apply();
    removePendingChange(context, ACTION_TYPE_SET_A11Y_SAFE_MODE_GUARD);
  }

  public static boolean isAccessibilityFactoryResetGuardEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_A11Y_FACTORY_RESET_GUARD, false);
  }

  public static void setAccessibilityFactoryResetGuardDirect(Context context, boolean enable) {
    getPrefs(context).edit().putBoolean(KEY_A11Y_FACTORY_RESET_GUARD, enable).apply();
    removePendingChange(context, ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD);
  }

  private static final Set<String> COMMON_FALSE_POSITIVE_WEB_STEMS =
      new HashSet<>(
          Arrays.asList(
              "google",
              "search",
              "images",
              "image",
              "video",
              "videos",
              "email",
              "mail",
              "music",
              "books",
              "store",
              "shop",
              "games",
              "cloud",
              "share",
              "drive",
              "local",
              "login",
              "signin",
              "signup",
              "about",
              "android",
              "apple",
              "phone",
              "mobile",
              "online",
              "support",
              "account",
              "accounts",
              "index",
              "forum",
              "forums",
              "portal",
              "media",
              "status",
              "community",
              "library",
              "canvas",
              "blackboard",
              "student",
              "students",
              "campus",
              "faculty",
              "research",
              "profile",
              "profiles",
              "users",
              "tools",
              "admin",
              "watch",
              "stream",
              "archive",
              "viewer",
              "proxy",
              "blogs",
              "press",
              "space",
              "world",
              "pages",
              "sites",
              "links",
              "forms",
              "files",
              "docs",
              "help",
              "learn",
              "study",
              "school",
              "college",
              "university",
              "server",
              "client",
              "redirect",
              "download",
              "upload"));

  /**
   * Determines whether a domain's host stem (e.g. {@code "pornhub"} from {@code "pornhub.com"})
   * should also be indexed as a bare on-screen keyword. Requires length >= 5 and excludes generic
   * everyday web terms so short/common words like {@code "hub"}, {@code "box"}, {@code "fox"}, or
   * {@code "videos"} stay domain-exact ({@code site.com}) rather than false-triggering in normal UI.
   */
  public static boolean shouldIndexUrlStemAsKeyword(String stem) {
    if (stem == null || stem.isEmpty()) {
      return false;
    }
    String normalized = stem.trim().toLowerCase(Locale.ROOT);
    return normalized.length() >= 5 && !COMMON_FALSE_POSITIVE_WEB_STEMS.contains(normalized);
  }

  public static Map<String, String> getEfrpAccountLabels(Context context) {
    Map<String, String> map = new java.util.LinkedHashMap<>();
    String raw = getPrefs(context).getString(KEY_EFRP_ACCOUNT_LABELS, "{}");
    try {
      JSONObject obj = new JSONObject(raw);
      Iterator<String> keys = obj.keys();
      while (keys.hasNext()) {
        String id = keys.next();
        String label = obj.optString(id, "");
        if (!TextUtils.isEmpty(id) && !TextUtils.isEmpty(label)) {
          map.put(id, label);
        }
      }
    } catch (Exception ignored) {
    }
    return map;
  }

  public static String getEfrpAccountLabel(Context context, String accountId) {
    if (TextUtils.isEmpty(accountId)) {
      return "";
    }
    String label = getEfrpAccountLabels(context).get(accountId);
    return label != null ? label : "";
  }

  public static void setEfrpAccountLabel(Context context, String accountId, String emailLabel) {
    if (TextUtils.isEmpty(accountId)) {
      return;
    }
    Map<String, String> map = getEfrpAccountLabels(context);
    if (TextUtils.isEmpty(emailLabel)) {
      map.remove(accountId);
    } else {
      map.put(accountId, emailLabel.trim());
    }
    JSONObject obj = new JSONObject();
    try {
      for (Map.Entry<String, String> e : map.entrySet()) {
        obj.put(e.getKey(), e.getValue());
      }
    } catch (Exception ignored) {
    }
    getPrefs(context).edit().putString(KEY_EFRP_ACCOUNT_LABELS, obj.toString()).apply();
  }

  public static boolean isEfrpRecoveryKitExported(Context context) {
    return getPrefs(context).getBoolean(KEY_EFRP_RECOVERY_KIT_EXPORTED, false);
  }

  public static void setEfrpRecoveryKitExported(Context context, boolean exported) {
    getPrefs(context).edit().putBoolean(KEY_EFRP_RECOVERY_KIT_EXPORTED, exported).apply();
  }

  public static List<String> getSignedInGoogleEmails(Context context) {
    List<String> emails = new ArrayList<>();
    try {
      android.accounts.AccountManager am = android.accounts.AccountManager.get(context);
      if (am != null) {
        android.accounts.Account[] accounts = am.getAccountsByType("com.google");
        if (accounts != null) {
          for (android.accounts.Account acc : accounts) {
            if (acc != null && !TextUtils.isEmpty(acc.name) && !emails.contains(acc.name)) {
              emails.add(acc.name);
            }
          }
        }
      }
    } catch (Exception e) {
      Log.d(TAG, "Unable to list Google accounts: " + e.getMessage());
    }
    return emails;
  }

  private static void safeClearUserRestriction(
      DevicePolicyManager dpm, ComponentName admin, String key) {
    if (dpm == null || admin == null || TextUtils.isEmpty(key)) {
      return;
    }
    try {
      dpm.clearUserRestriction(admin, key);
    } catch (Exception e) {
      Log.d(TAG, "Skipping clearUserRestriction(" + key + "): " + e.getMessage());
    }
  }

  public static void executeEmergencyBreakGlassReset(Context context) {
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    // 1. Dynamically clear ALL user restrictions owned by this admin (PO/DO safe, never aborts on SecurityException)
    if (dpm != null && Util.SDK_INT >= VERSION_CODES.N) {
      try {
        Bundle activeByAdmin = dpm.getUserRestrictions(admin);
        if (activeByAdmin != null) {
          for (String key : activeByAdmin.keySet()) {
            safeClearUserRestriction(dpm, admin, key);
          }
        }
      } catch (Exception e) {
        Log.w(TAG, "Dynamic getUserRestrictions sweep skipped: " + e.getMessage());
      }
    }

    String[] knownRestrictions = {
      UserManager.DISALLOW_DEBUGGING_FEATURES,
      UserManager.DISALLOW_FACTORY_RESET,
      UserManager.DISALLOW_INSTALL_APPS,
      UserManager.DISALLOW_SAFE_BOOT,
      UserManager.DISALLOW_CONFIG_PRIVATE_DNS,
      UserManager.DISALLOW_CONFIG_DATE_TIME,
      UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
      UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY,
      UserManager.DISALLOW_APPS_CONTROL,
      UserManager.DISALLOW_CONFIG_VPN,
      UserManager.DISALLOW_NETWORK_RESET,
      UserManager.DISALLOW_CONFIG_TETHERING,
      UserManager.DISALLOW_CONFIG_DEFAULT_APPS,
      UserManager.DISALLOW_ADD_USER,
      UserManager.DISALLOW_USER_SWITCH,
      "no_add_managed_profile",
      "no_add_private_profile",
      "no_change_wifi_state",
      "no_config_wifi",
      "no_wifi_direct",
      "no_wifi_tethering"
    };
    for (String rKey : knownRestrictions) {
      safeClearUserRestriction(dpm, admin, rKey);
    }

    // 2. Clear user-control-disabled & uninstall locks (essential BEFORE clearDeviceOwnerApp/clearProfileOwner)
    if (dpm != null && Util.SDK_INT >= VERSION_CODES.R) {
      try {
        dpm.setUserControlDisabledPackages(admin, new ArrayList<>());
      } catch (Exception e) {
        Log.w(TAG, "Failed clearing userControlDisabledPackages", e);
      }
    }
    if (dpm != null) {
      try {
        dpm.setUninstallBlocked(admin, context.getPackageName(), false);
      } catch (Exception e) {
        Log.w(TAG, "Failed clearing self uninstall block", e);
      }
      for (String companion : getExpandedProtectedCompanionPackages(context)) {
        try {
          dpm.setUninstallBlocked(admin, companion, false);
        } catch (Exception ignored) {
        }
      }
    }

    // 3. Reset Private DNS to Opportunistic (DO-only on Android 10+)
    if (dpm != null && Util.SDK_INT >= VERSION_CODES.Q && Util.isDeviceOwner(context)) {
      try {
        dpm.setGlobalPrivateDnsModeOpportunistic(admin);
      } catch (Exception e) {
        Log.w(TAG, "Failed resetting Private DNS to Opportunistic", e);
      }
    }

    // 4. Clear browser, companion, and Google Play/Gemini managed configurations
    Set<String> pkgsToClearAppRestrictions = new HashSet<>(java.util.Arrays.asList(BROWSER_AND_WEBVIEW_PACKAGES));
    pkgsToClearAppRestrictions.addAll(getExpandedProtectedCompanionPackages(context));
    pkgsToClearAppRestrictions.add("com.google.android.gms");
    pkgsToClearAppRestrictions.add("com.google.android.googlequicksearchbox");
    pkgsToClearAppRestrictions.add("com.google.android.apps.bard");
    if (dpm != null) {
      for (String pkg : pkgsToClearAppRestrictions) {
        try {
          dpm.setApplicationRestrictions(admin, pkg, new Bundle());
        } catch (Exception e) {
          Log.d(TAG, "Failed clearing restrictions for " + pkg + ": " + e.getMessage());
        }
      }
    }

    // 4b. Strip injected com.android.browser:* restrictions from launcher & WebView host apps
    PackageManager pm = context.getPackageManager();
    if (dpm != null && pm != null) {
      Set<String> hostTargets = new HashSet<>();
      try {
        for (ResolveInfo res : getLauncherApps(pm)) {
          if (res.activityInfo != null && !TextUtils.isEmpty(res.activityInfo.packageName)) {
            hostTargets.add(res.activityInfo.packageName);
          }
        }
      } catch (Exception ignored) {
      }
      hostTargets.add("com.android.htmlviewer");
      hostTargets.add("com.google.android.HtmlViewer");
      hostTargets.add("com.android.captiveportallogin");
      hostTargets.add("com.google.android.captiveportallogin");
      hostTargets.remove(context.getPackageName());
      final String webViewPrefix = "com.android.browser:";
      for (String hostPkg : hostTargets) {
        try {
          Bundle existing = dpm.getApplicationRestrictions(admin, hostPkg);
          if (existing == null) {
            continue;
          }
          boolean changed = false;
          Bundle updated = new Bundle(existing);
          for (String key : new HashSet<>(updated.keySet())) {
            if (key != null && key.startsWith(webViewPrefix)) {
              updated.remove(key);
              changed = true;
            }
          }
          if (changed) {
            dpm.setApplicationRestrictions(admin, hostPkg, updated);
          }
        } catch (Exception e) {
          Log.d(TAG, "Failed stripping webView restrictions for " + hostPkg + ": " + e.getMessage());
        }
      }
    }

    // 5. Clear persistent preferred activities (browser & launcher lock)
    if (dpm != null) {
      try {
        dpm.clearPackagePersistentPreferredActivities(admin, context.getPackageName());
        for (String pkg : BROWSER_AND_WEBVIEW_PACKAGES) {
          dpm.clearPackagePersistentPreferredActivities(admin, pkg);
        }
        for (String pkg : getInstalledUnmanagedBrowsers(context)) {
          dpm.clearPackagePersistentPreferredActivities(admin, pkg);
        }
        if (pm != null) {
          Intent homeProbe = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
          for (ResolveInfo res : pm.queryIntentActivities(homeProbe, PackageManager.MATCH_ALL)) {
            if (res.activityInfo != null && !TextUtils.isEmpty(res.activityInfo.packageName)) {
              dpm.clearPackagePersistentPreferredActivities(admin, res.activityInfo.packageName);
            }
          }
        }
      } catch (Exception e) {
        Log.w(TAG, "Failed clearing persistent preferred activities", e);
      }
    }

    // 6. Unsuspend, unhide, and release uninstall blocks across ALL installed/hidden apps
    if (dpm != null && pm != null) {
      try {
        List<ApplicationInfo> allApps =
            pm.getInstalledApplications(PackageManager.GET_UNINSTALLED_PACKAGES);
        for (ApplicationInfo ai : allApps) {
          String pkg = ai.packageName;
          if (Util.SDK_INT >= VERSION_CODES.N) {
            try {
              if (dpm.isPackageSuspended(admin, pkg)) {
                dpm.setPackagesSuspended(admin, new String[] {pkg}, false);
              }
            } catch (Exception ignored) {
            }
          }
          try {
            if (dpm.isApplicationHidden(admin, pkg)) {
              setApplicationHiddenIdempotent(dpm, admin, pkg, false);
            }
          } catch (Exception ignored) {
          }
          try {
            if (dpm.isUninstallBlocked(admin, pkg)) {
              dpm.setUninstallBlocked(admin, pkg, false);
            }
          } catch (Exception ignored) {
          }
        }
      } catch (Exception e) {
        Log.w(TAG, "Failed sweeping installed applications during reset", e);
      }
    }

    try {
      setInstallModeDirect(context, INSTALL_MODE_OFF);
    } catch (Exception ignored) {
    }
    if (dpm != null && Util.SDK_INT >= VERSION_CODES.R && Util.isDeviceOwner(context)) {
      try {
        dpm.setFactoryResetProtectionPolicy(admin, null);
      } catch (Exception e) {
        Log.d(TAG, "Skipping clear FactoryResetProtectionPolicy: " + e.getMessage());
      }
    }
    clearKioskSession(context);
    removePendingChange(context, ACTION_TYPE_EMERGENCY_RESET);
    AccountabilityAlertManager.notifyEmergencyResetBeforePrefsClear(context);

    // Reset preferences
    getPrefs(context).edit().clear().apply();
    invalidateHotPrefCaches();
    Log.w(TAG, "Break-Glass Emergency Reset executed: all policies revoked and cleaned.");
  }

  public static boolean applyUserRestrictionSafe(
      Context context, String restrictionKey, boolean enable) {
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    if (dpm == null) {
      return false;
    }
    try {
      if (enable) {
        dpm.addUserRestriction(admin, restrictionKey);
        if (UserManager.DISALLOW_CONFIG_DATE_TIME.equals(restrictionKey)
            && Util.isDeviceOwner(context)) {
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
      if (UserManager.DISALLOW_SAFE_BOOT.equals(restrictionKey)) {
        setAccessibilitySafeModeGuardDirect(context, enable);
      } else if (UserManager.DISALLOW_FACTORY_RESET.equals(restrictionKey)) {
        setAccessibilityFactoryResetGuardDirect(context, enable);
      }
      return true;
    } catch (SecurityException e) {
      Log.w(
          TAG,
          "Restriction "
              + restrictionKey
              + " ("
              + enable
              + ") requires higher privilege (DO vs PO): "
              + e.getMessage());
      return false;
    }
  }

  public static boolean applyUserRestrictionWithAutoTime(
      Context context, String restrictionKey, boolean enable) {
    return applyUserRestrictionSafe(context, restrictionKey, enable);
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
    if (isVerifiedMigrationTargetExempt(
        packageName,
        CoreDpcBuildConfig.TARGET_PACKAGE_NAME,
        isSameDeveloperSignedPackage(context, packageName))) {
      return true;
    }
    if ("com.android.settings".equals(packageName) || "com.android.systemui".equals(packageName)) {
      return true;
    }
    return false;
  }

  public static final int ZERO_DELAY_NOTIFICATION_ID = 10099;
  private static volatile Boolean sLastZeroDelayNotifiedState = null;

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
    boolean shouldShow = delayMin == 0 && hasAnyActiveSelfControlPolicies(context);
    if (Boolean.valueOf(shouldShow).equals(sLastZeroDelayNotifiedState)) {
      return;
    }
    sLastZeroDelayNotifiedState = shouldShow;
    if (shouldShow) {
      Intent intent = new Intent(context, PolicyManagementActivity.class);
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

      String title = "⏱️ Instant Edit Mode (0m Cooldown)";
      String body =
          "Protections are active, and settings can currently be changed immediately with 0m delay. Tap to add a comfort cooldown if desired.";

      Notification notification =
          NotificationUtil.getNotificationBuilder(context)
              .setSmallIcon(R.drawable.ic_launcher)
              .setContentTitle(title)
              .setContentText(body)
              .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
              .setPriority(NotificationCompat.PRIORITY_LOW)
              .setOngoing(false)
              .setAutoCancel(true)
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
    notifyAppInboxEvent(context, SMART_SUSPEND_NOTIFICATION_ID, title, body);
  }

  private static void notifyAppInboxEvent(
      Context context, int notificationId, String title, String body) {
    Intent openIntent = new Intent(context, PolicyManagementActivity.class);
    openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    openIntent.putExtra(
        PolicyManagementActivity.EXTRA_QUICK_ACTION,
        PolicyManagementActivity.QUICK_ACTION_OPEN_APP_INBOX);
    PendingIntent pi =
        PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT
                | (Util.SDK_INT >= VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0));
    Notification notification =
        NotificationUtil.getNotificationBuilder(context)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
            .setDefaults(Notification.DEFAULT_LIGHTS)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build();
    NotificationManager nm =
        (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
    if (nm != null) {
      nm.notify(notificationId, notification);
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

  public static boolean isAutoApplyPendingChangesEnabled(Context context) {
    return getPrefs(context).getBoolean(KEY_AUTO_APPLY_PENDING_CHANGES, false);
  }

  public static void setAutoApplyPendingChangesDirect(Context context, boolean enabled) {
    getPrefs(context).edit().putBoolean(KEY_AUTO_APPLY_PENDING_CHANGES, enabled).apply();
  }

  public static List<PendingChange> getPendingChanges(Context context) {
    SharedPreferences prefs = getPrefs(context);
    String raw = prefs.getString(KEY_PENDING_CHANGES_JSON, "{}");
    List<PendingChange> result = new ArrayList<>();
    List<PendingChange> autoApplyReady = new ArrayList<>();
    long now = System.currentTimeMillis();

    try {
      JSONObject root = new JSONObject(raw);
      Iterator<String> keys = root.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        JSONObject item = root.optJSONObject(key);
        if (item != null) {
          PendingChange change = PendingChange.fromJson(item);
          if (change.autoApplyWhenReady && change.isReady(now)) {
            autoApplyReady.add(change);
          } else {
            result.add(change);
          }
        }
      }
    } catch (JSONException e) {
      Log.e(TAG, "Failed to parse pending changes JSON", e);
    }
    if (!autoApplyReady.isEmpty()) {
      for (PendingChange readyChange : autoApplyReady) {
        if (!applyPendingChange(context, readyChange, false)) {
          result.add(readyChange);
        }
      }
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
    boolean autoApply = isAutoApplyPendingChangesEnabled(context);
    PendingChange change =
        new PendingChange(
            id, actionType, targetKey, targetValue, displayTitle, now, readyAt, autoApply);

    SharedPreferences prefs = getPrefs(context);
    String raw = prefs.getString(KEY_PENDING_CHANGES_JSON, "{}");
    try {
      JSONObject root = new JSONObject(raw);
      root.put(id, change.toJson());
      prefs.edit().putString(KEY_PENDING_CHANGES_JSON, root.toString()).apply();
      AccountabilityAlertManager.notifyCooldownRequested(context, displayTitle, customDelayMillis);
    } catch (JSONException e) {
      Log.e(TAG, "Failed to save pending change", e);
    }
    return change;
  }

  public static void setPendingChangeAutoApply(Context context, String id, boolean autoApply) {
    SharedPreferences prefs = getPrefs(context);
    String raw = prefs.getString(KEY_PENDING_CHANGES_JSON, "{}");
    try {
      JSONObject root = new JSONObject(raw);
      JSONObject item = root.optJSONObject(id);
      if (item != null) {
        item.put("autoApplyWhenReady", autoApply);
        root.put(id, item);
        prefs.edit().putString(KEY_PENDING_CHANGES_JSON, root.toString()).apply();
      }
    } catch (JSONException e) {
      Log.e(TAG, "Failed to update pending change autoApply flag", e);
    }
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

  private static Set<String> parseCsvToSet(String rawCsv) {
    Set<String> result = new HashSet<>();
    if (rawCsv != null && !rawCsv.isEmpty()) {
      for (String part : rawCsv.split(",")) {
        String trimmed = part.trim();
        if (!trimmed.isEmpty()) {
          result.add(trimmed);
        }
      }
    }
    return result;
  }

  static Set<String> parseCsvOrJsonArrayToSet(String rawValue) {
    if (rawValue == null || rawValue.isEmpty()) {
      return new HashSet<>();
    }
    String trimmed = rawValue.trim();
    if (trimmed.startsWith("[")) {
      try {
        return jsonArrayToSet(new JSONArray(trimmed));
      } catch (JSONException ignored) {
      }
    }
    return parseCsvToSet(rawValue);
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

      case ACTION_TYPE_ALLOW_INBOX_APP:
        boolean fullAccess = !"webview_only".equals(change.targetValue);
        String inboxOutcome = approveAppInboxPackageDirect(context, change.targetKey, fullAccess);
        success = (inboxOutcome != null);
        break;

      case ACTION_TYPE_UNSUSPEND_APP:
        if (Util.SDK_INT >= VERSION_CODES.N) {
          int leaseMinutes = getUnlockLeaseMinutes(context);
          if (!TextUtils.isEmpty(change.targetValue)) {
            try {
              leaseMinutes = Integer.parseInt(change.targetValue);
            } catch (NumberFormatException e) {
              Log.w(TAG, "Invalid unlock lease targetValue: " + change.targetValue, e);
            }
          }
          String outcome = tryExplicitUnsuspendPackage(context, change.targetKey, leaseMinutes);
          success = (outcome != null);
        }
        break;

      case ACTION_TYPE_UNHIDE_APP:
        if (setApplicationHiddenIdempotent(dpm, admin, change.targetKey, false)) {
          markPackageApproved(context, change.targetKey);
          success = true;
        }
        break;

      case ACTION_TYPE_SET_USER_RESTRICTION:
        boolean enableRestriction = Boolean.parseBoolean(change.targetValue);
        success = applyUserRestrictionWithAutoTime(context, change.targetKey, enableRestriction);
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
        setScheduledPackagesDirect(context, parseCsvToSet(change.targetValue));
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

      case ACTION_TYPE_SET_CASCADE_BLOCKED_SITES:
        setCascadeBlockedSitesDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_URL_BLOCKLIST_AS_KEYWORDS:
        setUrlBlocklistAsKeywordsDirect(context, Boolean.parseBoolean(change.targetValue));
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

      case ACTION_TYPE_SET_CUSTOM_ELEMENT_RULES:
        setCustomElementRulesDirect(context, change.targetValue);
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

      case ACTION_TYPE_SET_ALLOWLIST_EXEMPTS_KEYWORDS:
        setAllowlistExemptsKeywordsDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_CONTEXT_BRAIN_ENABLED:
        setContextBrainEnabledDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_BRAIN_STRICT_TOPICS:
        setBrainStrictTopicsDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_BRAIN_CONTEXT_NOTES:
        setBrainAllowedContextNotesDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_BUILTIN_DOMAINS_AS_KEYWORDS:
        setBuiltinPackDomainsAsKeywordsDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS:
        setLockAccessibilityInSettingsDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE:
        disableAccessibilityGuardServiceDirect(context);
        success = true;
        break;

      case ACTION_TYPE_SET_LOCK_A11Y_INSTALLED_APPS:
        setLockAccessibilityInstalledAppsDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_PROTECTED_GUARD_BOX_ACTION:
        setProtectedGuardBoxActionDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_LOCKOUT_OVERLAY:
        setLockoutOverlayEnabledDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_BLOCK_PAGE_DELAY_SECONDS:
        try {
          setBlockPageBaseDelaySecondsDirect(
              context, Integer.parseInt(change.targetValue.trim()));
          success = true;
        } catch (NumberFormatException ignored) {
        }
        break;

      case ACTION_TYPE_SET_BROWSER_SCROLL_SYNC_LOCK:
        setBrowserScrollSyncLockDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_SAFE_APPS_DOMAIN_ONLY:
        setSafeAppsDomainOnlyEnabledDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_SCRUB_EDITABLE_TEXT:
        setScrubEditableTextEnabledDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_SMART_APP_SHIELD:
        setSmartAppShieldEnabledDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_APP_SHIELD_MODE:
        try {
          setAppShieldModeDirect(context, Integer.parseInt(change.targetValue));
          success = true;
        } catch (NumberFormatException ignored) {
        }
        break;

      case ACTION_TYPE_SET_DEFAULT_UNCATEGORIZED_TIER:
        try {
          setDefaultUncategorizedTierDirect(context, Integer.parseInt(change.targetValue));
          success = true;
        } catch (NumberFormatException ignored) {
        }
        break;

      case ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES:
        try {
          JSONObject obj = new JSONObject(change.targetValue);
          Set<String> fullScan = jsonArrayToSet(obj.optJSONArray("full_scan"));
          Set<String> webOnly = jsonArrayToSet(obj.optJSONArray("web_only"));
          setCustomTierPackagesDirect(context, fullScan, webOnly);
          success = true;
        } catch (Exception ignored) {
        }
        break;

      case ACTION_TYPE_SET_HIGH_RISK_UGC_PACKAGES:
        setHighRiskUgcPackagesDirect(context, parseCsvToSet(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS:
        setLockSpecialAccessSettingsDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS:
        setLockedSpecialPermissionsDirect(context, parseCsvOrJsonArrayToSet(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES:
        setKeywordExemptPackagesDirect(context, parseCsvToSet(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES:
        setBankingA11yPausePackagesDirect(context, parseCsvToSet(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_BANKING_A11Y_PAUSE_ALL_SERVICES:
        setBankingA11yPauseAllServicesEnabledDirect(
            context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_PANIC_LOCK_PACKAGES:
        setPanicLockPackagesDirect(context, parseCsvToSet(change.targetValue));
        reconcilePanicLock(context);
        success = true;
        break;

      case ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS:
        setBlockedInAppWebViewPackagesDirect(context, parseCsvToSet(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS:
        setBlockUnmanagedBrowsersDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS:
        setAllowedUnmanagedBrowsersDirect(context, parseCsvToSet(change.targetValue));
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
        setProtectedCompanionAppsDirect(context, parseCsvToSet(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS:
        if (!TextUtils.isEmpty(change.targetKey) && !TextUtils.isEmpty(change.targetValue)) {
          try {
            int targetMask = Integer.parseInt(change.targetValue.trim());
            setGuardianAppOptionsMaskDirect(context, change.targetKey, targetMask);
            success = true;
          } catch (NumberFormatException ignored) {
          }
        }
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

      case ACTION_TYPE_SET_A11Y_SAFE_MODE_GUARD:
        setAccessibilitySafeModeGuardDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD:
        setAccessibilityFactoryResetGuardDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_TRANSFER_OWNERSHIP:
        grantTransferOwnershipWindowDirect(context, TRANSFER_OWNERSHIP_WINDOW_MILLIS);
        success = true;
        break;

      case ACTION_TYPE_SET_LOCK_DEFAULT_APPS:
        setLockDefaultAppsSettingsDirect(context, Boolean.parseBoolean(change.targetValue));
        success = true;
        break;

      case ACTION_TYPE_SET_GITHUB_UPDATE_CONFIG:
        if ("auto_check".equals(change.targetKey)) {
          GitHubUpdateManager.setAutoCheckEnabledDirect(
              context, Boolean.parseBoolean(change.targetValue));
          success = true;
        } else if ("repo_slug".equals(change.targetKey)) {
          GitHubUpdateManager.setRepoSlugDirect(context, change.targetValue);
          success = true;
        }
        break;

      case ACTION_TYPE_SET_ACCOUNTABILITY_ALERTS:
        AccountabilityAlertManager.setConfigDirect(context, change.targetValue);
        success = true;
        break;

      case ACTION_TYPE_SET_UNLOCK_PAUSE:
        try {
          JSONObject obj = new JSONObject(change.targetValue);
          int sec = obj.optInt("seconds", DEFAULT_UNLOCK_PAUSE_SECONDS);
          boolean criticalOnly = obj.optBoolean("criticalOnly", true);
          setUnlockPauseConfigDirect(context, sec, criticalOnly);
          success = true;
        } catch (JSONException ignored) {
        }
        break;
    }

    if (success) {
      removePendingChange(context, change.id);
      if (bypassTimerWithPasscode) {
        AccountabilityAlertManager.notifyPasscodeUsed(
            context, "Applied pending change: " + change.displayTitle);
      } else if (!ACTION_TYPE_REMOVE_DEVICE_OWNER.equals(change.actionType)
          && !ACTION_TYPE_EMERGENCY_RESET.equals(change.actionType)) {
        AccountabilityAlertManager.notifyCooldownConfirmed(context, change.displayTitle);
      }
      if (!ACTION_TYPE_REMOVE_DEVICE_OWNER.equals(change.actionType)
          && !ACTION_TYPE_EMERGENCY_RESET.equals(change.actionType)) {
        triggerAutoBackupSync(context);
      }
    }
    return success;
  }

  // --- Pending Change Diff & Detail Formatters ---

  public interface ItemLabelResolver {
    String resolve(String raw);
  }

  private static String resolveLabelSafe(String raw, ItemLabelResolver resolver) {
    if (raw == null) {
      return "";
    }
    if (resolver == null) {
      return raw;
    }
    String resolved = resolver.resolve(raw);
    return (resolved != null && !resolved.trim().isEmpty()) ? resolved : raw;
  }

  private static List<String> computeSortedResolvedList(
      Set<String> items, Set<String> exclude, ItemLabelResolver resolver) {
    List<String> list = new ArrayList<>();
    if (items == null || items.isEmpty()) {
      return list;
    }
    for (String item : items) {
      if (item == null || item.trim().isEmpty()) {
        continue;
      }
      if (exclude != null && exclude.contains(item)) {
        continue;
      }
      list.add(resolveLabelSafe(item, resolver));
    }
    Collections.sort(list, String.CASE_INSENSITIVE_ORDER);
    return list;
  }

  private static String joinPreviewItems(List<String> items, int maxPreview) {
    StringBuilder sb = new StringBuilder();
    int limit = Math.min(items.size(), maxPreview);
    for (int i = 0; i < limit; i++) {
      if (i > 0) {
        sb.append(", ");
      }
      sb.append(items.get(i));
    }
    if (items.size() > limit) {
      sb.append(" (+").append(items.size() - limit).append(" more)");
    }
    return sb.toString();
  }

  static String formatSetDiffInline(
      Set<String> current,
      Set<String> requested,
      ItemLabelResolver resolver,
      String addVerb,
      String removeVerb) {
    Set<String> cur = current != null ? current : Collections.emptySet();
    Set<String> req = requested != null ? requested : Collections.emptySet();
    List<String> added = computeSortedResolvedList(req, cur, resolver);
    List<String> removed = computeSortedResolvedList(cur, req, resolver);
    if (added.isEmpty() && removed.isEmpty()) {
      return "No net change vs. active setting";
    }
    StringBuilder sb = new StringBuilder();
    if (!added.isEmpty()) {
      sb.append(addVerb);
      if (added.size() > 1) {
        sb.append(" ").append(added.size());
      }
      sb.append(": ").append(joinPreviewItems(added, 2));
    }
    if (!removed.isEmpty()) {
      if (sb.length() > 0) {
        sb.append(" • ");
      }
      sb.append(removeVerb);
      if (removed.size() > 1) {
        sb.append(" ").append(removed.size());
      }
      sb.append(": ").append(joinPreviewItems(removed, 2));
    }
    return sb.toString();
  }

  static String formatSetDiffDetailBlock(
      Set<String> current,
      Set<String> requested,
      ItemLabelResolver resolver,
      int maxItemsPerGroup) {
    Set<String> cur = current != null ? current : Collections.emptySet();
    Set<String> req = requested != null ? requested : Collections.emptySet();
    List<String> added = computeSortedResolvedList(req, cur, resolver);
    List<String> removed = computeSortedResolvedList(cur, req, resolver);
    if (added.isEmpty() && removed.isEmpty()) {
      return "No net change vs. active setting (currently " + cur.size() + " item(s))";
    }
    int cap = maxItemsPerGroup > 0 ? maxItemsPerGroup : 15;
    StringBuilder sb = new StringBuilder();
    appendBulletGroup(sb, "+ Adding (" + added.size() + "):", added, cap);
    appendBulletGroup(sb, "- Removing (" + removed.size() + "):", removed, cap);
    return sb.toString().trim();
  }

  private static void appendBulletGroup(
      StringBuilder sb, String header, List<String> items, int cap) {
    if (items.isEmpty()) {
      return;
    }
    if (sb.length() > 0) {
      sb.append("\n\n");
    }
    sb.append(header);
    int limit = Math.min(items.size(), cap);
    for (int i = 0; i < limit; i++) {
      sb.append("\n  • ").append(items.get(i));
    }
    if (items.size() > limit) {
      sb.append("\n  • ... and ").append(items.size() - limit).append(" more");
    }
  }

  static String formatMapDiffDetailBlock(
      Map<String, Integer> current,
      Map<String, Integer> requested,
      ItemLabelResolver resolver,
      String unit) {
    Map<String, Integer> cur = current != null ? current : Collections.emptyMap();
    Map<String, Integer> req = requested != null ? requested : Collections.emptyMap();
    Set<String> allKeys = new TreeSet<>(cur.keySet());
    allKeys.addAll(req.keySet());
    String safeUnit = unit != null ? unit.trim() : "";
    String unitSuffix = safeUnit.isEmpty() ? "" : (" " + safeUnit);

    List<String> added = new ArrayList<>();
    List<String> changed = new ArrayList<>();
    List<String> removed = new ArrayList<>();
    for (String key : allKeys) {
      Integer oldVal = cur.get(key);
      Integer newVal = req.get(key);
      String label = resolveLabelSafe(key, resolver);
      if (oldVal == null && newVal != null) {
        added.add(label + ": " + newVal + unitSuffix);
      } else if (oldVal != null && newVal == null) {
        removed.add(label + " (was " + oldVal + unitSuffix + ")");
      } else if (oldVal != null && !oldVal.equals(newVal)) {
        changed.add(label + ": " + oldVal + unitSuffix + " → " + newVal + unitSuffix);
      }
    }
    Collections.sort(added, String.CASE_INSENSITIVE_ORDER);
    Collections.sort(changed, String.CASE_INSENSITIVE_ORDER);
    Collections.sort(removed, String.CASE_INSENSITIVE_ORDER);
    if (added.isEmpty() && changed.isEmpty() && removed.isEmpty()) {
      return "No net change vs. active setting";
    }
    StringBuilder sb = new StringBuilder();
    appendBulletGroup(sb, "+ Adding (" + added.size() + "):", added, 15);
    appendBulletGroup(sb, "~ Changing (" + changed.size() + "):", changed, 15);
    appendBulletGroup(sb, "- Removing (" + removed.size() + "):", removed, 15);
    return sb.toString().trim();
  }

  static String formatCustomTierDiffDetailBlock(
      Set<String> curFull,
      Set<String> curWeb,
      Set<String> reqFull,
      Set<String> reqWeb,
      ItemLabelResolver resolver) {
    Set<String> cFull = curFull != null ? curFull : Collections.emptySet();
    Set<String> cWeb = curWeb != null ? curWeb : Collections.emptySet();
    Set<String> rFull = reqFull != null ? reqFull : Collections.emptySet();
    Set<String> rWeb = reqWeb != null ? reqWeb : Collections.emptySet();
    Set<String> allPkgs = new TreeSet<>();
    allPkgs.addAll(cFull);
    allPkgs.addAll(cWeb);
    allPkgs.addAll(rFull);
    allPkgs.addAll(rWeb);

    List<String> lines = new ArrayList<>();
    for (String pkg : allPkgs) {
      String before = cWeb.contains(pkg) ? "Links-Only" : (cFull.contains(pkg) ? "Full Scan" : "Auto");
      String after = rWeb.contains(pkg) ? "Links-Only" : (rFull.contains(pkg) ? "Full Scan" : "Auto");
      if (!before.equals(after)) {
        lines.add(resolveLabelSafe(pkg, resolver) + ": " + before + " → " + after);
      }
    }
    Collections.sort(lines, String.CASE_INSENSITIVE_ORDER);
    if (lines.isEmpty()) {
      return "No net change vs. active scan tiers";
    }
    StringBuilder sb = new StringBuilder();
    appendBulletGroup(sb, "App Scan Tier Changes (" + lines.size() + "):", lines, 15);
    return sb.toString().trim();
  }

  static String formatPackSubCategoriesDiff(boolean[] current5, boolean[] requested5) {
    if (current5 == null || requested5 == null || current5.length != 5 || requested5.length != 5) {
      return "";
    }
    String[] names = {
      "Adult Domains", "Adult Performers", "Proxies & VPNs", "AI NSFW", "Anonymous Viewers"
    };
    List<String> changes = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      if (current5[i] != requested5[i]) {
        changes.add(
            names[i]
                + ": "
                + (current5[i] ? "ON" : "OFF")
                + " → "
                + (requested5[i] ? "ON" : "OFF"));
      }
    }
    if (changes.isEmpty()) {
      return "No net change vs. active pack sub-categories";
    }
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < changes.size(); i++) {
      if (i > 0) {
        sb.append("\n");
      }
      sb.append("  • ").append(changes.get(i));
    }
    return sb.toString();
  }

  public static String buildDescriptivePendingTitle(
      String fallbackTitle,
      String prefix,
      Set<String> current,
      Set<String> requested,
      ItemLabelResolver resolver) {
    Set<String> cur = current != null ? current : Collections.emptySet();
    Set<String> req = requested != null ? requested : Collections.emptySet();
    List<String> added = computeSortedResolvedList(req, cur, resolver);
    List<String> removed = computeSortedResolvedList(cur, req, resolver);
    if (added.isEmpty() && removed.isEmpty()) {
      return fallbackTitle;
    }
    if (prefix == null || prefix.trim().isEmpty()) {
      return fallbackTitle;
    }
    if (!added.isEmpty() && !removed.isEmpty()) {
      return prefix.trim()
          + ": +"
          + joinPreviewItems(added, 1)
          + ", -"
          + joinPreviewItems(removed, 1);
    }
    List<String> focus = !added.isEmpty() ? added : removed;
    return prefix.trim() + ": " + joinPreviewItems(focus, 2);
  }

  private static String formatAppLabelWithPackage(Context context, String pkg) {
    if (pkg == null || pkg.trim().isEmpty()) {
      return "";
    }
    if ("*".equals(pkg.trim())) {
      return "All Apps (*)";
    }
    String label = getAppLabel(context, pkg);
    if (label != null && !label.trim().isEmpty() && !pkg.equals(label)) {
      return label + " (" + pkg + ")";
    }
    return pkg;
  }

  private static Set<String> parseLineOrCommaTokenSet(String raw, boolean toLower) {
    Set<String> out = new HashSet<>();
    if (raw == null || raw.trim().isEmpty()) {
      return out;
    }
    for (String part : raw.split("[,\\n\\r]+")) {
      String t = part != null ? part.trim() : "";
      if (t.isEmpty() || t.startsWith("#") || t.startsWith("//")) {
        continue;
      }
      out.add(toLower ? t.toLowerCase(Locale.ROOT) : t);
    }
    return out;
  }

  private static String onOff(boolean enabled) {
    return enabled ? "ON" : "OFF";
  }

  private static String formatClockTimeMinutes(int minOfDay) {
    int safe = ((minOfDay % 1440) + 1440) % 1440;
    return String.format(Locale.US, "%02d:%02d", safe / 60, safe % 60);
  }

  private static String formatInstallModeName(int mode) {
    if (mode == INSTALL_MODE_HARD) return "Hard Lock (Block All Installs)";
    if (mode == INSTALL_MODE_SMART) return "Smart Suspend New Installs";
    return "Off (Unrestricted)";
  }

  private static String formatYouTubeRestrictName(int mode) {
    if (mode == YOUTUBE_RESTRICT_STRICT) return "Strict";
    if (mode == YOUTUBE_RESTRICT_MODERATE) return "Moderate";
    return "Off";
  }

  private static String formatSearchEngineModeName(int mode) {
    if (mode == SearchEngineCatalog.MODE_STRICT_ALLOWLIST) return "Strict Allowlist";
    if (mode == SearchEngineCatalog.MODE_BLOCK_ALTERNATIVES) return "Block Alternative Engines";
    return "Unrestricted";
  }

  private static String formatAppShieldModeName(int mode) {
    if (mode == APP_SHIELD_MODE_STRICT) return "Strict Shield (Scan Everything)";
    return "Smart Shield (Balanced)";
  }

  private static String formatAppTierName(int tier) {
    if (tier == APP_TIER_FULL_SCAN) return "Full Screen Scan";
    if (tier == APP_TIER_EXEMPT) return "Trusted Exempt";
    return "Links & Mini-Browsers Only";
  }

  private static String formatVpnGuardDisplay(String mode, String pkg, Context context) {
    if (VPN_GUARD_MODE_ALWAYS_ON.equals(mode)) {
      String appName =
          (pkg != null && !pkg.isEmpty()) ? formatAppLabelWithPackage(context, pkg) : "None";
      return "Always-On Lockdown (" + appName + ")";
    }
    if (VPN_GUARD_MODE_BLOCK_ALL.equals(mode)) {
      return "Block All VPNs";
    }
    return "Off";
  }

  private static String formatDnsHostDisplay(String host) {
    if (host == null || host.trim().isEmpty()) {
      return "Off / Unlocked";
    }
    if (DNS_MODE_LOCKED_AUTOMATIC.equals(host)) {
      return "Locked Automatic";
    }
    if (DNS_MODE_LOCKED_OFF.equals(host)) {
      return "Locked Off";
    }
    return host.trim();
  }

  private static String formatBaselinePolicyLabel(String key) {
    if (BASELINE_POLICY_ADULT_PACK.equals(key)) return "Built-in Adult & Threat Pack";
    if (BASELINE_POLICY_SAFESEARCH.equals(key)) return "SafeSearch & Search Control";
    if (BASELINE_POLICY_PRIVATE_DNS.equals(key)) return "Locked Private DNS / DoH";
    if (BASELINE_POLICY_URL_BLOCKLIST.equals(key)) return "Website URL Blocklist";
    if (BASELINE_POLICY_BROWSER_INCOGNITO.equals(key)) return "Disable Browser Incognito";
    if (BASELINE_POLICY_YOUTUBE_RESTRICT.equals(key)) return "YouTube Restricted Mode";
    if (BASELINE_POLICY_SHORTS_REELS.equals(key)) return "Shorts & Reels Blocker";
    if (BASELINE_POLICY_UNMANAGED_BROWSERS.equals(key)) return "Auto-Block Unmanaged Browsers";
    if (BASELINE_POLICY_LOCK_ACCESSIBILITY.equals(key)) return "Lock Accessibility Guard";
    if (BASELINE_POLICY_VPN_GUARD.equals(key)) return "VPN Security Guard";
    if (BASELINE_POLICY_UNKNOWN_SOURCES.equals(key)) return "Block Unknown Sources";
    if (BASELINE_POLICY_DATE_TIME.equals(key)) return "Lock System Clock";
    if (BASELINE_POLICY_SAFE_BOOT.equals(key)) return "Block Safe Mode Boot";
    if (BASELINE_POLICY_TELEGRAM_SHIELD.equals(key)) return "Telegram Adult Shield";
    return key != null ? key : "";
  }

  private static String formatSpecialPermissionLabel(String key) {
    if (SPECIAL_PERM_HUB.equals(key)) return "Special App Access Hub";
    if (SPECIAL_PERM_USAGE_ACCESS.equals(key)) return "Usage Data Access";
    if (SPECIAL_PERM_OVERLAY.equals(key)) return "Appear on Top / Overlay";
    if (SPECIAL_PERM_DEVICE_ADMIN.equals(key)) return "Device Admin Apps";
    if (SPECIAL_PERM_ALARMS.equals(key)) return "Alarms & Reminders";
    if (SPECIAL_PERM_MODIFY_SETTINGS.equals(key)) return "Modify System Settings";
    if (SPECIAL_PERM_NOTIFICATION_ACCESS.equals(key)) return "Notification Access";
    if (SPECIAL_PERM_ALL_FILES_AND_UNKNOWN.equals(key)) return "All Files & Unknown Apps";
    return key != null ? key : "";
  }

  private static String formatSearchEngineLabel(String id) {
    if (id == null) {
      return "";
    }
    for (SearchEngineCatalog.MajorEngine engine : SearchEngineCatalog.MAJOR_ENGINES) {
      if (engine.id.equals(id)) {
        return engine.displayName;
      }
    }
    return id;
  }

  private static String formatBrowserPolicyLabel(String key) {
    if (KEY_BROWSER_DISABLE_INCOGNITO.equals(key)) return "Disable Browser Incognito";
    if (KEY_BROWSER_SAFE_SEARCH.equals(key) || "ForceGoogleSafeSearch".equals(key)) {
      return "Force SafeSearch";
    }
    if (KEY_BROWSER_LOCK_HISTORY.equals(key)) return "Lock Browser History";
    if (KEY_SMART_WEBVIEW_ENFORCEMENT.equals(key)) return "Smart WebView Filtering";
    if (KEY_BLOCK_IN_APP_BROWSERS.equals(key)) return "Close All In-App Mini-Browsers";
    if (KEY_LOCK_DEFAULT_BROWSER.equals(key)) return "Lock Default Browser";
    return key != null ? key : "Browser Policy";
  }

  private static String formatCustomRuleSummary(
      Context context, CustomElementRule r, boolean includePkg) {
    String pkgPart =
        includePkg ? formatAppLabelWithPackage(context, r.targetPackage) : getAppLabel(context, r.targetPackage);
    String actionLabel = formatElementActionLabel(r.action);
    String stateSuffix = r.enabled ? "" : " [Disabled]";
    return pkgPart + ": \"" + r.name + "\" (" + actionLabel + ")" + stateSuffix;
  }

  private static Map<String, String> buildCustomRuleDiffMap(
      Context context, List<CustomElementRule> rules, boolean includePkg) {
    Map<String, String> out = new java.util.LinkedHashMap<>();
    if (rules == null) {
      return out;
    }
    for (CustomElementRule r : rules) {
      if (r == null) continue;
      String sig = r.getMatchSignature() + "|" + r.action + "|" + r.enabled;
      out.put(sig, formatCustomRuleSummary(context, r, includePkg));
    }
    return out;
  }

  private static Map<String, String> buildNamedScheduleDiffMap(List<NamedSchedule> schedules) {
    Map<String, String> out = new java.util.LinkedHashMap<>();
    if (schedules == null) {
      return out;
    }
    for (NamedSchedule ns : schedules) {
      if (ns == null) continue;
      String desc =
          ns.name
              + " ("
              + formatClockTimeMinutes(ns.startMin)
              + "–"
              + formatClockTimeMinutes(ns.endMin)
              + ", "
              + ns.packages.size()
              + " apps, "
              + (ns.enabled ? "ON" : "OFF")
              + ")";
      out.put(ns.id + "|" + desc, desc);
    }
    return out;
  }

  private static List<NamedSchedule> parseNamedSchedulesJsonString(String rawJson) {
    List<NamedSchedule> list = new ArrayList<>();
    if (rawJson == null || rawJson.trim().isEmpty()) {
      return list;
    }
    try {
      JSONArray arr = new JSONArray(rawJson);
      for (int i = 0; i < arr.length(); i++) {
        JSONObject obj = arr.optJSONObject(i);
        if (obj != null) {
          list.add(NamedSchedule.fromJson(obj));
        }
      }
    } catch (Exception ignored) {
    }
    return list;
  }

  private static Map<String, Integer> parseDailyQuotasJsonString(String rawJson) {
    Map<String, Integer> map = new HashMap<>();
    if (rawJson == null || rawJson.trim().isEmpty()) {
      return map;
    }
    try {
      JSONObject obj = new JSONObject(rawJson);
      Iterator<String> keys = obj.keys();
      while (keys.hasNext()) {
        String pkg = keys.next();
        int mins = obj.optInt(pkg, 0);
        if (mins > 0) {
          map.put(pkg, mins);
        }
      }
    } catch (Exception ignored) {
    }
    return map;
  }

  private static boolean[] parsePackSubCategoriesArray(String csv) {
    if (csv == null) {
      return null;
    }
    String[] parts = csv.split(",");
    if (parts.length != 5) {
      return null;
    }
    boolean[] out = new boolean[5];
    for (int i = 0; i < 5; i++) {
      out[i] = Boolean.parseBoolean(parts[i].trim());
    }
    return out;
  }

  private static boolean[] getCurrentPackSubCategoriesArray(Context context) {
    return new boolean[] {
      isPackSubAdultDomainsEnabled(context),
      isPackSubPerformersEnabled(context),
      isPackSubProxiesEnabled(context),
      isPackSubAiNsfwEnabled(context),
      isPackSubAnonViewersEnabled(context)
    };
  }

  static String getPendingActionCategoryLabel(PendingChange change) {
    if (change == null || change.actionType == null) {
      return "Policy Change";
    }
    switch (change.actionType) {
      case ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES:
        return "Keyword Scanner Exempt Apps";
      case ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES:
        return "Banking Auto-Pause Accessibility Apps";
      case ACTION_TYPE_SET_BANKING_A11Y_PAUSE_ALL_SERVICES:
        return "Banking Auto-Pause (Other Services)";
      case ACTION_TYPE_SET_PANIC_LOCK_PACKAGES:
        return "Immediate Lockdown Apps";
      case ACTION_TYPE_SET_BLOCKED_KEYWORDS:
        return "Custom Blocked Keywords & Names";
      case ACTION_TYPE_SET_CONTEXT_BRAIN_ENABLED:
        return "Smart Content Shield";
      case ACTION_TYPE_SET_BRAIN_STRICT_TOPICS:
        return "Smart Shield Blocked Topics";
      case ACTION_TYPE_SET_BRAIN_CONTEXT_NOTES:
        return "Safe Context Exceptions";
      case ACTION_TYPE_SET_URL_BLOCKLIST:
        return "Website URL Blocklist";
      case ACTION_TYPE_SET_CASCADE_BLOCKED_SITES:
        return "Cascade-Blocked Websites";
      case ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS:
        return "Allowed Websites & Pack Exceptions";
      case ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS:
        return "Blocked Android Settings Sections";
      case ACTION_TYPE_SET_CUSTOM_ELEMENT_RULES:
        return "Custom Button & Switch Rules";
      case ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES:
        return "Per-App Scan Level Overrides";
      case ACTION_TYPE_SET_HIGH_RISK_UGC_PACKAGES:
        return "High-Risk Social / UGC Apps";
      case ACTION_TYPE_SET_SCHEDULE_PACKAGES:
        return "Scheduled Focus Apps";
      case ACTION_TYPE_SET_NAMED_SCHEDULES:
        return "Named Focus Schedules";
      case ACTION_TYPE_SET_DAILY_QUOTAS:
        return "Daily Screen-Time Quotas";
      case ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS:
        return "Blocked In-App Mini-Browser Apps";
      case ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS:
        return "Allowed Unmanaged Browsers";
      case ACTION_TYPE_SET_PROTECTED_COMPANIONS:
        return "Protected Companion Apps (Guardian)";
      case ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS:
        return "Guardian App Locks";
      case ACTION_TYPE_SET_TELEGRAM_WHITELIST:
        return "Telegram Channel & Bot Whitelist";
      case ACTION_TYPE_SET_BROWSER_EXTENSIONS:
        return "Managed Browser Extensions";
      case ACTION_TYPE_SET_BASELINE_POLICIES:
        return "Critical Protections (Baseline Vault)";
      case ACTION_TYPE_SET_ALLOWED_SEARCH_ENGINES:
        return "Allowed Search Engines";
      case ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS:
        return "Locked Special App Access Categories";
      case ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE:
        return "Disable CoreDPC Accessibility Service";
      case ACTION_TYPE_SET_PACK_SUB_CATEGORIES:
        return "Built-in Pack Sub-Categories";
      case ACTION_TYPE_UNSUSPEND_APP:
        return "Temporary / Permanent App Unsuspend";
      case ACTION_TYPE_UNHIDE_APP:
        return "Unhide Application";
      case ACTION_TYPE_SET_USER_RESTRICTION:
        return "Android System User Restriction";
      case ACTION_TYPE_SET_BROWSER_POLICY:
        return "Browser & WebView Policy";
      case ACTION_TYPE_SET_GITHUB_UPDATE_CONFIG:
        return "App Update Configuration";
      case ACTION_TYPE_SET_ACCOUNTABILITY_ALERTS:
        return "Accountability Partner Alerts";
      default:
        return change.displayTitle != null ? change.displayTitle : change.actionType;
    }
  }

  public static String formatPendingChangeInlineSummary(Context context, PendingChange change) {
    if (context == null || change == null || change.actionType == null) {
      return "";
    }
    try {
      ItemLabelResolver shortAppResolver = pkg -> getAppLabel(context, pkg);
      switch (change.actionType) {
        case ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES:
          return formatSetDiffInline(
              getKeywordExemptPackages(context),
              parseCsvToSet(change.targetValue),
              shortAppResolver,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES:
          return formatSetDiffInline(
              getBankingA11yPausePackages(context),
              parseCsvToSet(change.targetValue),
              shortAppResolver,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_PANIC_LOCK_PACKAGES:
          return formatSetDiffInline(
              getPanicLockPackages(context),
              parseCsvToSet(change.targetValue),
              shortAppResolver,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_SCHEDULE_PACKAGES:
          return formatSetDiffInline(
              getScheduledPackages(context),
              parseCsvToSet(change.targetValue),
              shortAppResolver,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS:
          return formatSetDiffInline(
              getBlockedInAppWebViewPackages(context),
              parseCsvToSet(change.targetValue),
              shortAppResolver,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS:
          return formatSetDiffInline(
              getAllowedUnmanagedBrowsers(context),
              parseCsvToSet(change.targetValue),
              shortAppResolver,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_PROTECTED_COMPANIONS:
          return formatSetDiffInline(
              getProtectedCompanionApps(context),
              parseCsvToSet(change.targetValue),
              shortAppResolver,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS:
          if (!TextUtils.isEmpty(change.targetKey) && !TextUtils.isEmpty(change.targetValue)) {
            try {
              int curMask = getGuardianAppOptionsMask(context, change.targetKey);
              int reqMask = Integer.parseInt(change.targetValue.trim());
              return getAppLabel(context, change.targetKey)
                  + ": "
                  + formatSetDiffInline(
                      guardianMaskToLabelSet(curMask),
                      guardianMaskToLabelSet(reqMask),
                      null,
                      "Enabling",
                      "Disabling");
            } catch (NumberFormatException ignored) {
            }
          }
          return change.displayTitle != null ? change.displayTitle : "";
        case ACTION_TYPE_SET_HIGH_RISK_UGC_PACKAGES:
          return formatSetDiffInline(
              getHighRiskUgcPackages(context),
              parseCsvToSet(change.targetValue),
              shortAppResolver,
              "Adding",
              "Removing");

        case ACTION_TYPE_SET_BLOCKED_KEYWORDS:
          return formatSetDiffInline(
              new HashSet<>(getBlockedKeywords(context)),
              parseLineOrCommaTokenSet(change.targetValue, true),
              null,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_URL_BLOCKLIST: {
          Set<String> curUrls = new HashSet<>();
          for (String u : getBrowserUrlBlocklist(context)) {
            curUrls.add(u.toLowerCase(Locale.ROOT));
          }
          return formatSetDiffInline(
              curUrls,
              parseLineOrCommaTokenSet(change.targetValue, true),
              null,
              "Adding",
              "Removing");
        }
        case ACTION_TYPE_SET_CASCADE_BLOCKED_SITES: {
          Set<String> curCascade = new HashSet<>();
          for (String u : getCascadeBlockedSites(context)) {
            curCascade.add(u.toLowerCase(Locale.ROOT));
          }
          return formatSetDiffInline(
              curCascade,
              parseLineOrCommaTokenSet(change.targetValue, true),
              null,
              "Adding",
              "Removing");
        }
        case ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS:
          return formatSetDiffInline(
              getBuiltinPackExceptionsSet(context),
              parseLineOrCommaTokenSet(change.targetValue, true),
              null,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS:
          return formatSetDiffInline(
              new HashSet<>(getBlockedSettingsSections(context)),
              parseLineOrCommaTokenSet(change.targetValue, true),
              null,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_TELEGRAM_WHITELIST:
          return formatSetDiffInline(
              new HashSet<>(getTelegramWhitelist(context)),
              parseLineOrCommaTokenSet(change.targetValue, true),
              null,
              "Adding",
              "Removing");
        case ACTION_TYPE_SET_BROWSER_EXTENSIONS:
          return formatSetDiffInline(
              parseExtensionLineSet(getCustomBrowserExtensionsRaw(context)),
              parseExtensionLineSet(change.targetValue),
              null,
              "Adding",
              "Removing");

        case ACTION_TYPE_SET_CUSTOM_ELEMENT_RULES: {
          Map<String, String> curMap =
              buildCustomRuleDiffMap(context, getCustomElementRules(context), false);
          Map<String, String> reqMap =
              buildCustomRuleDiffMap(
                  context, parseCustomElementRulesJson(change.targetValue), false);
          return formatSetDiffInline(
              curMap.keySet(),
              reqMap.keySet(),
              k -> reqMap.containsKey(k) ? reqMap.get(k) : curMap.get(k),
              "Adding",
              "Removing");
        }

        case ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES: {
          JSONObject obj = new JSONObject(change.targetValue);
          Set<String> reqFull = jsonArrayToSet(obj.optJSONArray("full_scan"));
          Set<String> reqWeb = jsonArrayToSet(obj.optJSONArray("web_only"));
          Set<String> curFull = getCustomTierFullScanPackages(context);
          Set<String> curWeb = getCustomTierWebOnlyPackages(context);
          Set<String> all = new TreeSet<>();
          all.addAll(curFull);
          all.addAll(curWeb);
          all.addAll(reqFull);
          all.addAll(reqWeb);
          List<String> moved = new ArrayList<>();
          for (String p : all) {
            String b = curWeb.contains(p) ? "Links-Only" : (curFull.contains(p) ? "Full" : "Auto");
            String a = reqWeb.contains(p) ? "Links-Only" : (reqFull.contains(p) ? "Full" : "Auto");
            if (!b.equals(a)) {
              moved.add(getAppLabel(context, p) + " (" + b + " → " + a + ")");
            }
          }
          return moved.isEmpty()
              ? "No net change vs. active tiers"
              : ("Changing " + moved.size() + ": " + joinPreviewItems(moved, 2));
        }

        case ACTION_TYPE_SET_NAMED_SCHEDULES: {
          Map<String, String> curMap = buildNamedScheduleDiffMap(getNamedSchedules(context));
          Map<String, String> reqMap =
              buildNamedScheduleDiffMap(parseNamedSchedulesJsonString(change.targetValue));
          return formatSetDiffInline(
              curMap.keySet(),
              reqMap.keySet(),
              k -> reqMap.containsKey(k) ? reqMap.get(k) : curMap.get(k),
              "Adding/Updating",
              "Removing");
        }

        case ACTION_TYPE_SET_ACCOUNTABILITY_ALERTS:
          return AccountabilityAlertManager.formatConfigDiffSummary(
              AccountabilityAlertManager.getConfig(context),
              AccountabilityAlertManager.AlertConfig.fromJson(change.targetValue));

        case ACTION_TYPE_SET_DAILY_QUOTAS: {
          if (change.targetValue != null && change.targetValue.trim().startsWith("[")) {
            return AppQuotaManager.formatGroupsDiffInline(
                AppQuotaManager.getQuotaGroups(context),
                AppQuotaManager.parseGroupsJson(change.targetValue),
                pkg -> getAppLabel(context, pkg));
          }
          Map<String, Integer> cur = getDailyQuotasMap(context);
          Map<String, Integer> req = parseDailyQuotasJsonString(change.targetValue);
          Set<String> keys = new TreeSet<>(cur.keySet());
          keys.addAll(req.keySet());
          List<String> changes = new ArrayList<>();
          for (String p : keys) {
            Integer o = cur.get(p);
            Integer n = req.get(p);
            if (o == null && n != null) {
              changes.add(getAppLabel(context, p) + " (+" + n + "m)");
            } else if (o != null && n == null) {
              changes.add("Remove " + getAppLabel(context, p));
            } else if (o != null && !o.equals(n)) {
              changes.add(getAppLabel(context, p) + " (" + o + "m → " + n + "m)");
            }
          }
          return changes.isEmpty()
              ? "No net change vs. active quotas"
              : joinPreviewItems(changes, 2);
        }

        case ACTION_TYPE_SET_PACK_SUB_CATEGORIES: {
          boolean[] req5 = parsePackSubCategoriesArray(change.targetValue);
          boolean[] cur5 = getCurrentPackSubCategoriesArray(context);
          if (req5 == null) return "";
          String[] names = {
            "Adult Domains", "Performers", "Proxies", "AI NSFW", "Anon Viewers"
          };
          List<String> diffs = new ArrayList<>();
          for (int i = 0; i < 5; i++) {
            if (cur5[i] != req5[i]) {
              diffs.add(names[i] + " → " + onOff(req5[i]));
            }
          }
          return diffs.isEmpty() ? "No net change" : joinPreviewItems(diffs, 2);
        }

        case ACTION_TYPE_SET_BASELINE_POLICIES:
          return formatSetDiffInline(
              getBaselinePolicies(context),
              parseCsvOrJsonArrayToSet(change.targetValue),
              SelfControlManager::formatBaselinePolicyLabel,
              "Protecting",
              "Unprotecting");
        case ACTION_TYPE_SET_ALLOWED_SEARCH_ENGINES:
          return formatSetDiffInline(
              SearchEngineCatalog.getAllowedMajorEngineIds(context),
              parseCsvToSet(change.targetValue),
              SelfControlManager::formatSearchEngineLabel,
              "Allowing",
              "Blocking");
        case ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS:
          return formatSetDiffInline(
              getLockedSpecialPermissions(context),
              parseCsvOrJsonArrayToSet(change.targetValue),
              SelfControlManager::formatSpecialPermissionLabel,
              "Locking",
              "Unlocking");

        case ACTION_TYPE_UNSUSPEND_APP: {
          int mins = getUnlockLeaseMinutes(context);
          if (change.targetValue != null && !change.targetValue.trim().isEmpty()) {
            try {
              mins = Integer.parseInt(change.targetValue.trim());
            } catch (NumberFormatException ignored) {
            }
          }
          return "App: "
              + getAppLabel(context, change.targetKey)
              + " • Duration: "
              + (mins > 0 ? (mins + " min") : "Permanent");
        }
        case ACTION_TYPE_UNHIDE_APP:
          return "App: " + getAppLabel(context, change.targetKey);
        case ACTION_TYPE_SET_USER_RESTRICTION: {
          UserManager um = context.getSystemService(UserManager.class);
          boolean cur =
              um != null
                  && um.getUserRestrictions() != null
                  && um.getUserRestrictions().getBoolean(change.targetKey, false);
          boolean req = Boolean.parseBoolean(change.targetValue);
          return change.targetKey
              + ": "
              + (cur ? "Restricted" : "Allowed")
              + " → "
              + (req ? "Restricted" : "Allowed");
        }
        case ACTION_TYPE_SET_BROWSER_POLICY: {
          boolean cur = getPrefs(context).getBoolean(change.targetKey, false);
          boolean req = Boolean.parseBoolean(change.targetValue);
          return formatBrowserPolicyLabel(change.targetKey)
              + ": "
              + onOff(cur)
              + " → "
              + onOff(req);
        }
        case ACTION_TYPE_SET_GITHUB_UPDATE_CONFIG:
          if ("auto_check".equals(change.targetKey)) {
            return "Auto-Check: "
                + onOff(GitHubUpdateManager.isAutoCheckEnabled(context))
                + " → "
                + onOff(Boolean.parseBoolean(change.targetValue));
          } else {
            return "Repo: "
                + GitHubUpdateManager.getRepoSlug(context)
                + " → "
                + change.targetValue;
          }

        case ACTION_TYPE_SET_DELAY:
          return getDelayMinutes(context) + " min → " + change.targetValue + " min";
        case ACTION_TYPE_SET_BASELINE_FLOOR:
          return getBaselineFloorMinutes(context) + " min → " + change.targetValue + " min";
        case ACTION_TYPE_SET_LEASE_MINUTES:
          return getUnlockLeaseMinutes(context) + " min → " + change.targetValue + " min";
        case ACTION_TYPE_SET_BLOCK_PAGE_DELAY_SECONDS:
          return getBlockPageBaseDelaySeconds(context) + "s → " + change.targetValue + "s";
        case ACTION_TYPE_SET_UNLOCK_PAUSE: {
          int curSec = getUnlockPauseSeconds(context);
          boolean curCrit = isUnlockPauseCriticalOnly(context);
          String curLabel =
              curSec == 0 ? "0s (Off)" : (curSec + "s (" + (curCrit ? "Critical only" : "All unlocks") + ")");
          try {
            JSONObject obj = new JSONObject(change.targetValue);
            int nextSec = normalizeUnlockPauseSeconds(obj.optInt("seconds", 0));
            boolean nextCrit = obj.optBoolean("criticalOnly", true);
            String nextLabel =
                nextSec == 0
                    ? "0s (Off)"
                    : (nextSec + "s (" + (nextCrit ? "Critical only" : "All unlocks") + ")");
            return curLabel + " → " + nextLabel;
          } catch (JSONException ignored) {
            return curLabel;
          }
        }
        case ACTION_TYPE_SET_INSTALL_MODE:
          return formatInstallModeName(getInstallMode(context))
              + " → "
              + formatInstallModeName(Integer.parseInt(change.targetValue.trim()));
        case ACTION_TYPE_SET_YOUTUBE_RESTRICT:
          return formatYouTubeRestrictName(getYouTubeRestrictedMode(context))
              + " → "
              + formatYouTubeRestrictName(Integer.parseInt(change.targetValue.trim()));
        case ACTION_TYPE_SET_SEARCH_ENGINE_MODE:
          return formatSearchEngineModeName(SearchEngineCatalog.getSearchEngineMode(context))
              + " → "
              + formatSearchEngineModeName(Integer.parseInt(change.targetValue.trim()));
        case ACTION_TYPE_SET_APP_SHIELD_MODE:
          return formatAppShieldModeName(getAppShieldMode(context))
              + " → "
              + formatAppShieldModeName(Integer.parseInt(change.targetValue.trim()));
        case ACTION_TYPE_SET_DEFAULT_UNCATEGORIZED_TIER:
          return formatAppTierName(getDefaultUncategorizedTier(context))
              + " → "
              + formatAppTierName(Integer.parseInt(change.targetValue.trim()));
        case ACTION_TYPE_SET_DEFAULT_BROWSER_PKG:
          return getAppLabel(context, getLockedDefaultBrowserPackage(context))
              + " → "
              + getAppLabel(context, change.targetValue);
        case ACTION_TYPE_SET_PRIVATE_DNS:
          return formatDnsHostDisplay(getLockedPrivateDnsHost(context))
              + " → "
              + formatDnsHostDisplay(change.targetValue);
        case ACTION_TYPE_SET_VPN_GUARD: {
          String curStr =
              formatVpnGuardDisplay(
                  getVpnGuardMode(context), getAlwaysOnVpnPackage(context), context);
          String[] parts = change.targetValue.split(":", 2);
          String reqStr =
              formatVpnGuardDisplay(parts[0], parts.length > 1 ? parts[1] : null, context);
          return curStr + " → " + reqStr;
        }
        case ACTION_TYPE_SET_BROWSER_DOH: {
          String curDoh = getBrowserDohMode(context);
          String reqDoh = change.targetValue;
          try {
            JSONObject obj = new JSONObject(change.targetValue);
            reqDoh =
                obj.optString("mode", "secure")
                    + (obj.optString("template", "").isEmpty()
                        ? ""
                        : (" (" + obj.optString("template", "") + ")"));
          } catch (JSONException ignored) {
          }
          return "Browser DoH: " + curDoh + " → " + reqDoh;
        }
        case ACTION_TYPE_SET_SCHEDULE_HOURS: {
          String curH =
              formatClockTimeMinutes(getScheduleStartMinute(context))
                  + "–"
                  + formatClockTimeMinutes(getScheduleEndMinute(context));
          String[] parts = change.targetValue.split(",");
          String reqH =
              parts.length == 2
                  ? (formatClockTimeMinutes(Integer.parseInt(parts[0].trim()))
                      + "–"
                      + formatClockTimeMinutes(Integer.parseInt(parts[1].trim())))
                  : change.targetValue;
          return curH + " → " + reqH;
        }
        case ACTION_TYPE_SET_PROTECTED_GUARD_BOX_ACTION:
          return formatElementActionLabel(getProtectedGuardBoxAction(context))
              + " → "
              + formatElementActionLabel(change.targetValue);
        case ACTION_TYPE_RESTORE_BACKUP: {
          JSONObject root = new JSONObject(change.targetValue);
          return "Cloud/File Backup (" + root.length() + " settings keys)";
        }
        case ACTION_TYPE_CLEAR_PASSCODE:
          return "Clears Emergency Partner Override Passcode";
        case ACTION_TYPE_EMERGENCY_RESET:
          return "Restores ADB, Safe Boot, Factory Reset & clears blocking policies";
        case ACTION_TYPE_REMOVE_DEVICE_OWNER:
          return "Resets policies & revokes Device/Profile Owner authority";
        case ACTION_TYPE_TRANSFER_OWNERSHIP:
          return "Opens 30-minute window to transfer Device Owner";
        case ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE:
          return "Turns OFF CoreDPC Accessibility Service & Settings auto-recovery";
        default: {
          Boolean curBool = getBooleanCurrentValueForAction(context, change.actionType);
          if (curBool != null) {
            boolean reqBool = Boolean.parseBoolean(change.targetValue);
            return onOff(curBool) + " → " + onOff(reqBool);
          }
          return "";
        }
      }
    } catch (Throwable ignored) {
      return "";
    }
  }

  private static Boolean getBooleanCurrentValueForAction(Context context, String actionType) {
    if (actionType == null) return null;
    switch (actionType) {
      case ACTION_TYPE_SET_INSTANT_TIGHTENING:
        return isInstantTighteningAllowed(context);
      case ACTION_TYPE_SET_SCHEDULE_ENABLED:
        return isScheduleEnabled(context);
      case ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE:
        return isExclusiveBrowserModeEnabled(context);
      case ACTION_TYPE_SET_LOCK_LAUNCHER:
        return isLockDefaultLauncherEnabled(context);
      case ACTION_TYPE_SET_URL_BLOCKLIST_AS_KEYWORDS:
        return isUrlBlocklistAsKeywordsEnabled(context);
      case ACTION_TYPE_SET_SHORTS_REELS:
        return isShortsAndReelsBlocked(context);
      case ACTION_TYPE_SET_TELEGRAM_SHIELD:
        return isTelegramAdultShieldEnabled(context);
      case ACTION_TYPE_SET_TELEGRAM_GLOBAL_SEARCH:
        return isTelegramGlobalSearchBlocked(context);
      case ACTION_TYPE_SET_BUILTIN_ADULT_PACK:
        return isBuiltinAdultPackEnabled(context);
      case ACTION_TYPE_SET_ALLOWLIST_EXEMPTS_KEYWORDS:
        return isAllowlistExemptsKeywordsEnabled(context);
      case ACTION_TYPE_SET_CONTEXT_BRAIN_ENABLED:
        return isContextBrainEnabled(context);
      case ACTION_TYPE_SET_BUILTIN_DOMAINS_AS_KEYWORDS:
        return isBuiltinPackDomainsAsKeywordsEnabled(context);
      case ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS:
        return isLockAccessibilityInSettingsEnabled(context);
      case ACTION_TYPE_SET_BANKING_A11Y_PAUSE_ALL_SERVICES:
        return isBankingA11yPauseAllServicesEnabled(context);
      case ACTION_TYPE_SET_LOCK_A11Y_INSTALLED_APPS:
        return isLockAccessibilityInstalledAppsEnabled(context);
      case ACTION_TYPE_SET_LOCKOUT_OVERLAY:
        return isLockoutOverlayEnabled(context);
      case ACTION_TYPE_SET_BROWSER_SCROLL_SYNC_LOCK:
        return isBrowserScrollSyncLockEnabled(context);
      case ACTION_TYPE_SET_SAFE_APPS_DOMAIN_ONLY:
        return isSafeAppsDomainOnlyEnabled(context);
      case ACTION_TYPE_SET_SCRUB_EDITABLE_TEXT:
        return isScrubEditableTextEnabled(context);
      case ACTION_TYPE_SET_SMART_APP_SHIELD:
        return isSmartAppShieldEnabled(context);
      case ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS:
        return isLockSpecialAccessSettingsEnabled(context);
      case ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS:
        return isBlockUnmanagedBrowsersEnabled(context);
      case ACTION_TYPE_SET_A11Y_SAFE_MODE_GUARD:
        return isAccessibilitySafeModeGuardEnabled(context);
      case ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD:
        return isAccessibilityFactoryResetGuardEnabled(context);
      case ACTION_TYPE_SET_LOCK_DEFAULT_APPS:
        return isLockDefaultAppsSettingsEnabled(context);
      default:
        return null;
    }
  }

  public static String formatPendingChangeDetailReport(Context context, PendingChange change) {
    if (context == null || change == null) {
      return "";
    }
    StringBuilder report = new StringBuilder();
    report.append("📋 Requested Change Details\n");
    report.append("Rule / Setting: ").append(getPendingActionCategoryLabel(change)).append("\n\n");

    String body = "";
    try {
      ItemLabelResolver fullAppResolver = pkg -> formatAppLabelWithPackage(context, pkg);
      switch (change.actionType != null ? change.actionType : "") {
        case ACTION_TYPE_SET_ACCOUNTABILITY_ALERTS:
          body =
              AccountabilityAlertManager.formatConfigDiffSummary(
                  AccountabilityAlertManager.getConfig(context),
                  AccountabilityAlertManager.AlertConfig.fromJson(change.targetValue));
          break;
        case ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES:
          body =
              formatSetDiffDetailBlock(
                  getKeywordExemptPackages(context),
                  parseCsvToSet(change.targetValue),
                  fullAppResolver,
                  15);
          break;
        case ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES:
          body =
              formatSetDiffDetailBlock(
                  getBankingA11yPausePackages(context),
                  parseCsvToSet(change.targetValue),
                  fullAppResolver,
                  15);
          break;
        case ACTION_TYPE_SET_PANIC_LOCK_PACKAGES:
          body =
              formatSetDiffDetailBlock(
                  getPanicLockPackages(context),
                  parseCsvToSet(change.targetValue),
                  fullAppResolver,
                  15);
          break;
        case ACTION_TYPE_SET_SCHEDULE_PACKAGES:
          body =
              formatSetDiffDetailBlock(
                  getScheduledPackages(context),
                  parseCsvToSet(change.targetValue),
                  fullAppResolver,
                  15);
          break;
        case ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS:
          body =
              formatSetDiffDetailBlock(
                  getBlockedInAppWebViewPackages(context),
                  parseCsvToSet(change.targetValue),
                  fullAppResolver,
                  15);
          break;
        case ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS:
          body =
              formatSetDiffDetailBlock(
                  getAllowedUnmanagedBrowsers(context),
                  parseCsvToSet(change.targetValue),
                  fullAppResolver,
                  15);
          break;
        case ACTION_TYPE_SET_PROTECTED_COMPANIONS:
          body =
              formatSetDiffDetailBlock(
                  getProtectedCompanionApps(context),
                  parseCsvToSet(change.targetValue),
                  fullAppResolver,
                  15);
          break;
        case ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS:
          if (!TextUtils.isEmpty(change.targetKey) && !TextUtils.isEmpty(change.targetValue)) {
            try {
              int curMask = getGuardianAppOptionsMask(context, change.targetKey);
              int reqMask = Integer.parseInt(change.targetValue.trim());
              body =
                  "Target app: "
                      + resolveLabelSafe(change.targetKey, fullAppResolver)
                      + "\n\n"
                      + formatSetDiffDetailBlock(
                          guardianMaskToLabelSet(curMask),
                          guardianMaskToLabelSet(reqMask),
                          null,
                          10);
            } catch (NumberFormatException ignored) {
              body = change.displayTitle != null ? change.displayTitle : "";
            }
          } else {
            body = change.displayTitle != null ? change.displayTitle : "";
          }
          break;
        case ACTION_TYPE_SET_HIGH_RISK_UGC_PACKAGES:
          body =
              formatSetDiffDetailBlock(
                  getHighRiskUgcPackages(context),
                  parseCsvToSet(change.targetValue),
                  fullAppResolver,
                  15);
          break;

        case ACTION_TYPE_SET_BLOCKED_KEYWORDS:
          body =
              formatSetDiffDetailBlock(
                  new HashSet<>(getBlockedKeywords(context)),
                  parseLineOrCommaTokenSet(change.targetValue, true),
                  null,
                  15);
          break;
        case ACTION_TYPE_SET_BRAIN_STRICT_TOPICS:
          body =
              formatSetDiffDetailBlock(
                  new HashSet<>(getBrainStrictTopics(context)),
                  new HashSet<>(ContextBrain.parseBrainRawToList(change.targetValue, 80, 30)),
                  null,
                  15);
          break;
        case ACTION_TYPE_SET_BRAIN_CONTEXT_NOTES:
          body =
              formatSetDiffDetailBlock(
                  new HashSet<>(getBrainAllowedContextNotes(context)),
                  new HashSet<>(ContextBrain.parseBrainRawToList(change.targetValue, 100, 20)),
                  null,
                  15);
          break;
        case ACTION_TYPE_SET_URL_BLOCKLIST: {
          Set<String> curUrls = new HashSet<>();
          for (String u : getBrowserUrlBlocklist(context)) {
            curUrls.add(u.toLowerCase(Locale.ROOT));
          }
          body =
              formatSetDiffDetailBlock(
                  curUrls, parseLineOrCommaTokenSet(change.targetValue, true), null, 15);
          break;
        }
        case ACTION_TYPE_SET_CASCADE_BLOCKED_SITES: {
          Set<String> curCascade = new HashSet<>();
          for (String u : getCascadeBlockedSites(context)) {
            curCascade.add(u.toLowerCase(Locale.ROOT));
          }
          body =
              formatSetDiffDetailBlock(
                  curCascade, parseLineOrCommaTokenSet(change.targetValue, true), null, 15);
          break;
        }
        case ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS:
          body =
              formatSetDiffDetailBlock(
                  getBuiltinPackExceptionsSet(context),
                  parseLineOrCommaTokenSet(change.targetValue, true),
                  null,
                  15);
          break;
        case ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS:
          body =
              formatSetDiffDetailBlock(
                  new HashSet<>(getBlockedSettingsSections(context)),
                  parseLineOrCommaTokenSet(change.targetValue, true),
                  null,
                  15);
          break;
        case ACTION_TYPE_SET_TELEGRAM_WHITELIST:
          body =
              formatSetDiffDetailBlock(
                  new HashSet<>(getTelegramWhitelist(context)),
                  parseLineOrCommaTokenSet(change.targetValue, true),
                  null,
                  15);
          break;
        case ACTION_TYPE_SET_BROWSER_EXTENSIONS:
          body =
              formatSetDiffDetailBlock(
                  parseExtensionLineSet(getCustomBrowserExtensionsRaw(context)),
                  parseExtensionLineSet(change.targetValue),
                  null,
                  15);
          break;

        case ACTION_TYPE_SET_CUSTOM_ELEMENT_RULES: {
          Map<String, String> curMap =
              buildCustomRuleDiffMap(context, getCustomElementRules(context), true);
          Map<String, String> reqMap =
              buildCustomRuleDiffMap(
                  context, parseCustomElementRulesJson(change.targetValue), true);
          body =
              formatSetDiffDetailBlock(
                  curMap.keySet(),
                  reqMap.keySet(),
                  k -> reqMap.containsKey(k) ? reqMap.get(k) : curMap.get(k),
                  15);
          break;
        }

        case ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES: {
          JSONObject obj = new JSONObject(change.targetValue);
          body =
              formatCustomTierDiffDetailBlock(
                  getCustomTierFullScanPackages(context),
                  getCustomTierWebOnlyPackages(context),
                  jsonArrayToSet(obj.optJSONArray("full_scan")),
                  jsonArrayToSet(obj.optJSONArray("web_only")),
                  fullAppResolver);
          break;
        }

        case ACTION_TYPE_SET_NAMED_SCHEDULES: {
          Map<String, String> curMap = buildNamedScheduleDiffMap(getNamedSchedules(context));
          Map<String, String> reqMap =
              buildNamedScheduleDiffMap(parseNamedSchedulesJsonString(change.targetValue));
          body =
              formatSetDiffDetailBlock(
                  curMap.keySet(),
                  reqMap.keySet(),
                  k -> reqMap.containsKey(k) ? reqMap.get(k) : curMap.get(k),
                  15);
          break;
        }

        case ACTION_TYPE_SET_DAILY_QUOTAS:
          if (change.targetValue != null && change.targetValue.trim().startsWith("[")) {
            body =
                AppQuotaManager.formatGroupsDiffDetail(
                    AppQuotaManager.getQuotaGroups(context),
                    AppQuotaManager.parseGroupsJson(change.targetValue),
                    pkg -> getAppLabel(context, pkg));
          } else {
            body =
                formatMapDiffDetailBlock(
                    getDailyQuotasMap(context),
                    parseDailyQuotasJsonString(change.targetValue),
                    fullAppResolver,
                    "min/day");
          }
          break;

        case ACTION_TYPE_SET_PACK_SUB_CATEGORIES: {
          boolean[] req5 = parsePackSubCategoriesArray(change.targetValue);
          boolean[] cur5 = getCurrentPackSubCategoriesArray(context);
          body = formatPackSubCategoriesDiff(cur5, req5);
          break;
        }

        case ACTION_TYPE_SET_BASELINE_POLICIES:
          body =
              formatSetDiffDetailBlock(
                  getBaselinePolicies(context),
                  parseCsvOrJsonArrayToSet(change.targetValue),
                  SelfControlManager::formatBaselinePolicyLabel,
                  15);
          break;
        case ACTION_TYPE_SET_ALLOWED_SEARCH_ENGINES:
          body =
              formatSetDiffDetailBlock(
                  SearchEngineCatalog.getAllowedMajorEngineIds(context),
                  parseCsvToSet(change.targetValue),
                  SelfControlManager::formatSearchEngineLabel,
                  15);
          break;
        case ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS:
          body =
              formatSetDiffDetailBlock(
                  getLockedSpecialPermissions(context),
                  parseCsvOrJsonArrayToSet(change.targetValue),
                  SelfControlManager::formatSpecialPermissionLabel,
                  15);
          break;

        case ACTION_TYPE_UNSUSPEND_APP: {
          int mins = getUnlockLeaseMinutes(context);
          if (change.targetValue != null && !change.targetValue.trim().isEmpty()) {
            try {
              mins = Integer.parseInt(change.targetValue.trim());
            } catch (NumberFormatException ignored) {
            }
          }
          body =
              "Target App: "
                  + formatAppLabelWithPackage(context, change.targetKey)
                  + "\nConfigured Duration: "
                  + (mins > 0 ? (mins + " minutes") : "Permanent / Unlimited");
          break;
        }
        case ACTION_TYPE_UNHIDE_APP:
          body = "Target App: " + formatAppLabelWithPackage(context, change.targetKey);
          break;

        default:
          body = formatPendingChangeInlineSummary(context, change);
          break;
      }
    } catch (Throwable ignored) {
      body = "";
    }

    if (body == null || body.trim().isEmpty()) {
      body =
          change.displayTitle != null && !change.displayTitle.trim().isEmpty()
              ? change.displayTitle
              : change.actionType;
    }
    report.append(body.trim()).append("\n\n");

    DateFormat df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
    report
        .append("Requested: ")
        .append(df.format(new Date(change.requestedAtMillis)))
        .append("\nReady at: ")
        .append(df.format(new Date(change.readyAtMillis)))
        .append("\nAuto-Apply: ")
        .append(
            change.autoApplyWhenReady
                ? "Yes (applies automatically when ready)"
                : "No (requires tapping Apply Now)");
    return report.toString();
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
      root.put(
          KEY_NEW_APP_WEBVIEW_GUARD_PACKAGES,
          new JSONArray(getNewAppWebViewGuardPackages(context)));
      root.put(KEY_UNLOCK_LEASE_MINUTES, getUnlockLeaseMinutes(context));
      root.put(KEY_SCHEDULE_ENABLED, isScheduleEnabled(context));
      root.put(KEY_SCHEDULE_START_MINUTE_OF_DAY, getScheduleStartMinute(context));
      root.put(KEY_SCHEDULE_END_MINUTE_OF_DAY, getScheduleEndMinute(context));
      root.put(KEY_SCHEDULE_PACKAGES, new JSONArray(getScheduledPackages(context)));
      root.put(KEY_NAMED_SCHEDULES_JSON, prefs.getString(KEY_NAMED_SCHEDULES_JSON, "[]"));
      root.put(KEY_DAILY_QUOTAS_JSON, prefs.getString(KEY_DAILY_QUOTAS_JSON, "{}"));
      root.put(
          KEY_QUOTA_GROUPS_JSON,
          AppQuotaManager.serializeGroups(AppQuotaManager.getQuotaGroups(context)));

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
      root.put(KEY_CASCADE_BLOCKED_SITES, getCascadeBlockedSitesRaw(context));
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
      root.put(
          KEY_PANIC_TILE_DURATION_MINUTES, PanicLockManager.getQuickTileDurationMinutes(context));
      root.put(
          KEY_NFC_REGISTERED_TAGS_JSON,
          NfcTagLockManager.serializeTags(NfcTagLockManager.getRegisteredTags(context)));
      root.put(
          KEY_ACCOUNTABILITY_ALERTS_JSON,
          AccountabilityAlertManager.getConfig(context).toJson(false));
      root.put(KEY_PROTECTED_COMPANION_APPS, new JSONArray(getProtectedCompanionApps(context)));
      root.put(KEY_PROTECTED_GUARD_BOX_ACTION, getProtectedGuardBoxAction(context));
      root.put(KEY_BLOCK_SHORTS_REELS, isShortsAndReelsBlocked(context));
      root.put(KEY_BLOCKED_KEYWORDS, getBlockedKeywordsRaw(context));
      root.put(KEY_KEYWORD_EXEMPT_PACKAGES, new JSONArray(getKeywordExemptPackages(context)));
      root.put(
          KEY_BANKING_A11Y_PAUSE_PACKAGES, new JSONArray(getBankingA11yPausePackages(context)));
      root.put(
          KEY_BANKING_A11Y_PAUSE_ALL_SERVICES, isBankingA11yPauseAllServicesEnabled(context));
      root.put(KEY_SAFE_APPS_DOMAIN_ONLY, isSafeAppsDomainOnlyEnabled(context));
      root.put(KEY_SCRUB_EDITABLE_TEXT, isScrubEditableTextEnabled(context));
      root.put(KEY_LOCKOUT_OVERLAY_ENABLED, isLockoutOverlayEnabled(context));
      root.put(KEY_BLOCK_PAGE_BASE_DELAY_SECONDS, getBlockPageBaseDelaySeconds(context));
      root.put(KEY_UNLOCK_PAUSE_SECONDS, getUnlockPauseSeconds(context));
      root.put(KEY_UNLOCK_PAUSE_CRITICAL_ONLY, isUnlockPauseCriticalOnly(context));
      root.put(KEY_COMMITMENT_NOTE, getCommitmentNote(context));
      root.put(KEY_BROWSER_SCROLL_SYNC_LOCK, isBrowserScrollSyncLockEnabled(context));
      root.put(KEY_SMART_APP_SHIELD_ENABLED, isSmartAppShieldEnabled(context));
      root.put(KEY_APP_SHIELD_MODE, getAppShieldMode(context));
      root.put(KEY_DEFAULT_UNCATEGORIZED_TIER, getDefaultUncategorizedTier(context));
      root.put(
          KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES,
          new JSONArray(getCustomTierFullScanPackages(context)));
      root.put(
          KEY_CUSTOM_TIER_WEB_ONLY_PACKAGES,
          new JSONArray(getCustomTierWebOnlyPackages(context)));
      root.put(KEY_HIGH_RISK_UGC_PACKAGES, new JSONArray(getHighRiskUgcPackages(context)));
      root.put(KEY_BLOCKED_SETTINGS_SECTIONS, getBlockedSettingsSectionsRaw(context));
      root.put(KEY_CUSTOM_ELEMENT_RULES_JSON, getCustomElementRulesRaw(context));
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
      root.put(KEY_ALLOWLIST_EXEMPTS_KEYWORDS, isAllowlistExemptsKeywordsEnabled(context));
      root.put(KEY_CONTEXT_BRAIN_ENABLED, isContextBrainEnabled(context));
      root.put(KEY_BRAIN_STRICT_TOPICS, getBrainStrictTopicsRaw(context));
      root.put(KEY_BRAIN_CONTEXT_NOTES, getBrainAllowedContextNotesRaw(context));
      root.put(
          KEY_BUILTIN_PACK_DOMAIN_AS_KEYWORDS,
          isBuiltinPackDomainsAsKeywordsEnabled(context));
      root.put(KEY_URL_BLOCKLIST_AS_KEYWORDS, isUrlBlocklistAsKeywordsEnabled(context));
      root.put(
          KEY_LOCK_ACCESSIBILITY_IN_SETTINGS,
          isLockAccessibilityInSettingsEnabled(context));
      root.put(
          KEY_LOCK_ACCESSIBILITY_INSTALLED_APPS,
          isLockAccessibilityInstalledAppsEnabled(context));
      root.put(
          KEY_A11Y_SAFE_MODE_GUARD,
          isAccessibilitySafeModeGuardEnabled(context));
      root.put(
          KEY_A11Y_FACTORY_RESET_GUARD,
          isAccessibilityFactoryResetGuardEnabled(context));
      root.put(
          KEY_LOCK_SPECIAL_ACCESS_SETTINGS,
          isLockSpecialAccessSettingsEnabled(context));
      root.put(
          KEY_LOCKED_SPECIAL_PERMISSIONS,
          new org.json.JSONArray(getLockedSpecialPermissions(context)));
      root.put(
          KEY_AUTO_APPLY_PENDING_CHANGES,
          isAutoApplyPendingChangesEnabled(context));
      root.put(
          KEY_GUARDIAN_APP_OPTIONS_JSON,
          prefs.getString(KEY_GUARDIAN_APP_OPTIONS_JSON, "{}"));
      root.put(KEY_SCREEN_BLOCK_TOAST_MODE, getScreenBlockToastMode(context));
      root.put(KEY_CUSTOM_TOAST_MESSAGE, getCustomToastMessage(context));
      root.put(KEY_EFRP_ACCOUNT_LABELS, prefs.getString(KEY_EFRP_ACCOUNT_LABELS, "{}"));
      root.put(KEY_EFRP_RECOVERY_KIT_EXPORTED, isEfrpRecoveryKitExported(context));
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
      ensureManualSuspendedMigrated(context);
      root.put(
          KEY_MANUALLY_SUSPENDED_PACKAGES,
          new JSONArray(prefs.getStringSet(KEY_MANUALLY_SUSPENDED_PACKAGES, Collections.emptySet())));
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
      if (Util.SDK_INT >= 29) {
        safeRestrictions.put(
            UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY,
            restrictions.getBoolean(
                UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, false));
      }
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
      safeRestrictions.put(
          UserManager.DISALLOW_ADD_USER,
          restrictions.getBoolean(UserManager.DISALLOW_ADD_USER, false));
      if (Util.SDK_INT >= 28) {
        safeRestrictions.put(
            UserManager.DISALLOW_USER_SWITCH,
            restrictions.getBoolean(UserManager.DISALLOW_USER_SWITCH, false));
      }
      if (Util.SDK_INT >= VERSION_CODES.O) {
        safeRestrictions.put(
            "no_add_managed_profile",
            restrictions.getBoolean("no_add_managed_profile", false));
      }
      if (Util.SDK_INT >= 34) {
        safeRestrictions.put(
            UserManager.DISALLOW_CONFIG_DEFAULT_APPS,
            restrictions.getBoolean(UserManager.DISALLOW_CONFIG_DEFAULT_APPS, false));
      }
      if (Util.SDK_INT >= 35) {
        safeRestrictions.put(
            "no_add_private_profile",
            restrictions.getBoolean("no_add_private_profile", false));
      }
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
  public static String exportPortableWebRulesJson(Context context) {
    try {
      java.text.SimpleDateFormat isoFmt =
          new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
      isoFmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
      String iso = isoFmt.format(new java.util.Date());
      return PortableWebRulesHelper.exportToJson(
          getBrowserUrlBlocklistRaw(context),
          getBuiltinPackExceptionsRaw(context),
          getBlockedKeywordsRaw(context),
          isAllowlistExemptsKeywordsEnabled(context),
          isBrowserSafeSearchForced(context),
          getYouTubeRestrictedMode(context),
          getLockedPrivateDnsHost(context),
          getBrowserDohMode(context),
          getBrowserDohTemplate(context),
          isBuiltinAdultPackEnabled(context),
          isPackSubAdultDomainsEnabled(context),
          isPackSubProxiesEnabled(context),
          isPackSubAiNsfwEnabled(context),
          isPackSubAnonViewersEnabled(context),
          iso,
          isContextBrainEnabled(context),
          getBrainStrictTopicsRaw(context),
          getBrainAllowedContextNotesRaw(context),
          getCascadeBlockedSitesRaw(context));
    } catch (Exception e) {
      Log.e(TAG, "Failed exporting portable web rules JSON", e);
      return "{}";
    }
  }

  public static boolean applyImportedConfigJsonDirect(Context context, String rawJson) {
    if (TextUtils.isEmpty(rawJson)) {
      return false;
    }
    try {
      if (PortableWebRulesHelper.isPortableWebRulesJson(rawJson)) {
        rawJson = PortableWebRulesHelper.convertPortableWebRulesToCoreDpcImportJson(rawJson);
      }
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
      if (root.has(KEY_QUOTA_GROUPS_JSON)) {
        String importedGroupsRaw = root.optString(KEY_QUOTA_GROUPS_JSON, "[]");
        List<AppQuotaManager.AppQuotaGroup> importedGroups =
            AppQuotaManager.parseGroupsJson(importedGroupsRaw);
        editor.putString(KEY_QUOTA_GROUPS_JSON, AppQuotaManager.serializeGroups(importedGroups));
        editor.putString(
            KEY_DAILY_QUOTAS_JSON,
            AppQuotaManager.serializeLegacyDailyQuotasMap(
                AppQuotaManager.buildSingleAppMirrorMap(importedGroups)));
      } else if (root.has(KEY_DAILY_QUOTAS_JSON)) {
        editor.putString(KEY_DAILY_QUOTAS_JSON, root.optString(KEY_DAILY_QUOTAS_JSON, "{}"));
        editor.remove(KEY_QUOTA_GROUPS_JSON);
      }

      if (root.has(KEY_BROWSER_DISABLE_INCOGNITO)) {
        editor.putBoolean(
            KEY_BROWSER_DISABLE_INCOGNITO, root.optBoolean(KEY_BROWSER_DISABLE_INCOGNITO, false));
      }
      if (root.has(KEY_BROWSER_SAFE_SEARCH)) {
        editor.putBoolean(
            KEY_BROWSER_SAFE_SEARCH, root.optBoolean(KEY_BROWSER_SAFE_SEARCH, false));
      }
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
      if (root.has(KEY_YOUTUBE_RESTRICTED_MODE)) {
        editor.putInt(
            KEY_YOUTUBE_RESTRICTED_MODE,
            root.optInt(KEY_YOUTUBE_RESTRICTED_MODE, YOUTUBE_RESTRICT_OFF));
      }
      if (root.has(KEY_VPN_GUARD_MODE)) {
        editor.putString(
            KEY_VPN_GUARD_MODE, root.optString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_OFF));
      }
      if (root.has(KEY_ALWAYS_ON_VPN_PACKAGE)) {
        editor.putString(KEY_ALWAYS_ON_VPN_PACKAGE, root.optString(KEY_ALWAYS_ON_VPN_PACKAGE));
      } else if (root.has(KEY_VPN_GUARD_MODE)) {
        editor.remove(KEY_ALWAYS_ON_VPN_PACKAGE);
      }
      if (root.has(KEY_BROWSER_LOCK_HISTORY)) {
        editor.putBoolean(
            KEY_BROWSER_LOCK_HISTORY, root.optBoolean(KEY_BROWSER_LOCK_HISTORY, false));
      }
      if (root.has(KEY_BROWSER_URL_BLOCKLIST)) {
        editor.putString(
            KEY_BROWSER_URL_BLOCKLIST, root.optString(KEY_BROWSER_URL_BLOCKLIST, ""));
      }
      if (root.has(KEY_CASCADE_BLOCKED_SITES)) {
        editor.putString(
            KEY_CASCADE_BLOCKED_SITES, root.optString(KEY_CASCADE_BLOCKED_SITES, ""));
      }
      if (root.has(KEY_SMART_WEBVIEW_ENFORCEMENT)) {
        editor.putBoolean(
            KEY_SMART_WEBVIEW_ENFORCEMENT,
            root.optBoolean(KEY_SMART_WEBVIEW_ENFORCEMENT, false));
      }
      if (root.has(KEY_BLOCK_IN_APP_BROWSERS)) {
        editor.putBoolean(
            KEY_BLOCK_IN_APP_BROWSERS, root.optBoolean(KEY_BLOCK_IN_APP_BROWSERS, false));
      }
      if (root.has(KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES)) {
        editor.putStringSet(
            KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES,
            jsonArrayToSet(root.optJSONArray(KEY_BLOCKED_IN_APP_WEBVIEW_PACKAGES)));
      }
      boolean lockBrowser =
          root.has(KEY_LOCK_DEFAULT_BROWSER)
              ? root.optBoolean(KEY_LOCK_DEFAULT_BROWSER, false)
              : isLockDefaultBrowserEnabled(context);
      if (root.has(KEY_LOCK_DEFAULT_BROWSER)) {
        editor.putBoolean(KEY_LOCK_DEFAULT_BROWSER, lockBrowser);
      }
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
      if (root.has(KEY_EXCLUSIVE_BROWSER_MODE)) {
        editor.putBoolean(
            KEY_EXCLUSIVE_BROWSER_MODE, root.optBoolean(KEY_EXCLUSIVE_BROWSER_MODE, false));
      }
      if (root.has(KEY_LOCK_DEFAULT_LAUNCHER)) {
        editor.putBoolean(
            KEY_LOCK_DEFAULT_LAUNCHER, root.optBoolean(KEY_LOCK_DEFAULT_LAUNCHER, false));
      }
      if (root.has(KEY_LOCK_DEFAULT_APPS_SETTINGS)) {
        editor.putBoolean(
            KEY_LOCK_DEFAULT_APPS_SETTINGS,
            root.optBoolean(KEY_LOCK_DEFAULT_APPS_SETTINGS, true));
      }
      if (root.has(KEY_EDGE_PLUCKY_ENFORCED)) {
        editor.putBoolean(
            KEY_EDGE_PLUCKY_ENFORCED, root.optBoolean(KEY_EDGE_PLUCKY_ENFORCED, false));
      }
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
      if (root.has(KEY_BLOCK_SHORTS_REELS)) {
        editor.putBoolean(KEY_BLOCK_SHORTS_REELS, root.optBoolean(KEY_BLOCK_SHORTS_REELS, false));
      }
      if (root.has(KEY_BLOCKED_KEYWORDS)) {
        editor.putString(KEY_BLOCKED_KEYWORDS, root.optString(KEY_BLOCKED_KEYWORDS, ""));
      }
      if (root.has(KEY_KEYWORD_EXEMPT_PACKAGES)) {
        editor.putStringSet(
            KEY_KEYWORD_EXEMPT_PACKAGES,
            jsonArrayToSet(root.optJSONArray(KEY_KEYWORD_EXEMPT_PACKAGES)));
      }
      if (root.has(KEY_BANKING_A11Y_PAUSE_PACKAGES)) {
        Set<String> importedBanking =
            jsonArrayToSet(root.optJSONArray(KEY_BANKING_A11Y_PAUSE_PACKAGES));
        Set<String> eligibleBanking = new HashSet<>();
        for (String pkg : importedBanking) {
          if (isEligibleForBankingA11yPause(context, pkg)) {
            eligibleBanking.add(pkg);
          }
        }
        editor.putStringSet(KEY_BANKING_A11Y_PAUSE_PACKAGES, eligibleBanking);
      }
      if (root.has(KEY_BANKING_A11Y_PAUSE_ALL_SERVICES)) {
        editor.putBoolean(
            KEY_BANKING_A11Y_PAUSE_ALL_SERVICES,
            root.optBoolean(KEY_BANKING_A11Y_PAUSE_ALL_SERVICES, false));
      }
      if (root.has(KEY_SAFE_APPS_DOMAIN_ONLY)) {
        editor.putBoolean(
            KEY_SAFE_APPS_DOMAIN_ONLY, root.optBoolean(KEY_SAFE_APPS_DOMAIN_ONLY, true));
      }
      if (root.has(KEY_SCRUB_EDITABLE_TEXT)) {
        editor.putBoolean(KEY_SCRUB_EDITABLE_TEXT, root.optBoolean(KEY_SCRUB_EDITABLE_TEXT, true));
      }
      if (root.has(KEY_LOCKOUT_OVERLAY_ENABLED)) {
        editor.putBoolean(
            KEY_LOCKOUT_OVERLAY_ENABLED, root.optBoolean(KEY_LOCKOUT_OVERLAY_ENABLED, true));
      }
      if (root.has(KEY_BLOCK_PAGE_BASE_DELAY_SECONDS)) {
        editor.putInt(
            KEY_BLOCK_PAGE_BASE_DELAY_SECONDS,
            clampBlockPageBaseDelaySeconds(
                root.optInt(
                    KEY_BLOCK_PAGE_BASE_DELAY_SECONDS, DEFAULT_BLOCK_PAGE_BASE_DELAY_SECONDS)));
      }
      if (root.has(KEY_UNLOCK_PAUSE_SECONDS)) {
        editor.putInt(
            KEY_UNLOCK_PAUSE_SECONDS,
            normalizeUnlockPauseSeconds(
                root.optInt(KEY_UNLOCK_PAUSE_SECONDS, DEFAULT_UNLOCK_PAUSE_SECONDS)));
      }
      if (root.has(KEY_UNLOCK_PAUSE_CRITICAL_ONLY)) {
        editor.putBoolean(
            KEY_UNLOCK_PAUSE_CRITICAL_ONLY,
            root.optBoolean(KEY_UNLOCK_PAUSE_CRITICAL_ONLY, true));
      }
      if (root.has(KEY_COMMITMENT_NOTE)) {
        editor.putString(
            KEY_COMMITMENT_NOTE,
            sanitizeCommitmentNote(root.optString(KEY_COMMITMENT_NOTE, "")));
      }
      if (root.has(KEY_BROWSER_SCROLL_SYNC_LOCK)) {
        editor.putBoolean(
            KEY_BROWSER_SCROLL_SYNC_LOCK, root.optBoolean(KEY_BROWSER_SCROLL_SYNC_LOCK, true));
      }
      if (root.has(KEY_SMART_APP_SHIELD_ENABLED)) {
        editor.putBoolean(
            KEY_SMART_APP_SHIELD_ENABLED, root.optBoolean(KEY_SMART_APP_SHIELD_ENABLED, true));
      }
      if (root.has(KEY_APP_SHIELD_MODE)) {
        editor.putInt(KEY_APP_SHIELD_MODE, root.optInt(KEY_APP_SHIELD_MODE, APP_SHIELD_MODE_SMART));
      }
      if (root.has(KEY_DEFAULT_UNCATEGORIZED_TIER)) {
        editor.putInt(
            KEY_DEFAULT_UNCATEGORIZED_TIER,
            root.optInt(KEY_DEFAULT_UNCATEGORIZED_TIER, APP_TIER_WEB_ONLY));
      }
      if (root.has(KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES)) {
        editor.putStringSet(
            KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES,
            jsonArrayToSet(root.optJSONArray(KEY_CUSTOM_TIER_FULL_SCAN_PACKAGES)));
      }
      if (root.has(KEY_CUSTOM_TIER_WEB_ONLY_PACKAGES)) {
        editor.putStringSet(
            KEY_CUSTOM_TIER_WEB_ONLY_PACKAGES,
            jsonArrayToSet(root.optJSONArray(KEY_CUSTOM_TIER_WEB_ONLY_PACKAGES)));
      }
      if (root.has(KEY_HIGH_RISK_UGC_PACKAGES)) {
        editor.putStringSet(
            KEY_HIGH_RISK_UGC_PACKAGES,
            jsonArrayToSet(root.optJSONArray(KEY_HIGH_RISK_UGC_PACKAGES)));
      }
      if (root.has(KEY_BLOCKED_SETTINGS_SECTIONS)) {
        editor.putString(
            KEY_BLOCKED_SETTINGS_SECTIONS, root.optString(KEY_BLOCKED_SETTINGS_SECTIONS, ""));
      }
      if (root.has(KEY_CUSTOM_ELEMENT_RULES_JSON)) {
        editor.putString(
            KEY_CUSTOM_ELEMENT_RULES_JSON,
            root.optString(KEY_CUSTOM_ELEMENT_RULES_JSON, "[]"));
      }
      if (root.has(KEY_TELEGRAM_ADULT_SHIELD)) {
        editor.putBoolean(
            KEY_TELEGRAM_ADULT_SHIELD, root.optBoolean(KEY_TELEGRAM_ADULT_SHIELD, false));
      }
      if (root.has(KEY_TELEGRAM_BLOCK_GLOBAL_SEARCH)) {
        editor.putBoolean(
            KEY_TELEGRAM_BLOCK_GLOBAL_SEARCH,
            root.optBoolean(KEY_TELEGRAM_BLOCK_GLOBAL_SEARCH, false));
      }
      if (root.has(KEY_TELEGRAM_WHITELIST)) {
        editor.putString(KEY_TELEGRAM_WHITELIST, root.optString(KEY_TELEGRAM_WHITELIST, ""));
      }
      if (root.has(KEY_BUILTIN_ADULT_PACK_ENABLED)) {
        editor.putBoolean(
            KEY_BUILTIN_ADULT_PACK_ENABLED,
            root.optBoolean(KEY_BUILTIN_ADULT_PACK_ENABLED, false));
      }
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
      if (root.has(KEY_ALLOWLIST_EXEMPTS_KEYWORDS)) {
        editor.putBoolean(
            KEY_ALLOWLIST_EXEMPTS_KEYWORDS,
            root.optBoolean(KEY_ALLOWLIST_EXEMPTS_KEYWORDS, false));
      }
      if (root.has(KEY_CONTEXT_BRAIN_ENABLED)) {
        editor.putBoolean(
            KEY_CONTEXT_BRAIN_ENABLED,
            root.optBoolean(KEY_CONTEXT_BRAIN_ENABLED, true));
      }
      if (root.has(KEY_BRAIN_STRICT_TOPICS)) {
        List<String> topics =
            ContextBrain.parseBrainRawToList(
                root.optString(KEY_BRAIN_STRICT_TOPICS, ""), 80, 30);
        editor.putString(KEY_BRAIN_STRICT_TOPICS, ContextBrain.joinBrainList(topics));
      }
      if (root.has(KEY_BRAIN_CONTEXT_NOTES)) {
        List<String> notes =
            ContextBrain.parseBrainRawToList(
                root.optString(KEY_BRAIN_CONTEXT_NOTES, ""), 100, 20);
        editor.putString(KEY_BRAIN_CONTEXT_NOTES, ContextBrain.joinBrainList(notes));
      }
      if (root.has(KEY_BUILTIN_PACK_DOMAIN_AS_KEYWORDS)) {
        editor.putBoolean(
            KEY_BUILTIN_PACK_DOMAIN_AS_KEYWORDS,
            root.optBoolean(KEY_BUILTIN_PACK_DOMAIN_AS_KEYWORDS, true));
      }
      if (root.has(KEY_URL_BLOCKLIST_AS_KEYWORDS)) {
        editor.putBoolean(
            KEY_URL_BLOCKLIST_AS_KEYWORDS,
            root.optBoolean(KEY_URL_BLOCKLIST_AS_KEYWORDS, false));
      }
      if (root.has(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS)) {
        editor.putBoolean(
            KEY_LOCK_ACCESSIBILITY_IN_SETTINGS,
            root.optBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, true));
      }
      if (root.has(KEY_LOCK_ACCESSIBILITY_INSTALLED_APPS)) {
        editor.putBoolean(
            KEY_LOCK_ACCESSIBILITY_INSTALLED_APPS,
            root.optBoolean(KEY_LOCK_ACCESSIBILITY_INSTALLED_APPS, false));
        editor.putBoolean(KEY_MIGRATED_A11Y_INSTALLED_V2, true);
      }
      if (root.has(KEY_PROTECTED_GUARD_BOX_ACTION)) {
        editor.putString(
            KEY_PROTECTED_GUARD_BOX_ACTION,
            root.optString(KEY_PROTECTED_GUARD_BOX_ACTION, ELEMENT_ACTION_EJECT_ON_MATCH));
      }
      if (root.has(KEY_A11Y_SAFE_MODE_GUARD)) {
        editor.putBoolean(
            KEY_A11Y_SAFE_MODE_GUARD,
            root.optBoolean(KEY_A11Y_SAFE_MODE_GUARD, false));
      }
      if (root.has(KEY_A11Y_FACTORY_RESET_GUARD)) {
        editor.putBoolean(
            KEY_A11Y_FACTORY_RESET_GUARD,
            root.optBoolean(KEY_A11Y_FACTORY_RESET_GUARD, false));
      }
      if (root.has(KEY_LOCK_SPECIAL_ACCESS_SETTINGS)) {
        editor.putBoolean(
            KEY_LOCK_SPECIAL_ACCESS_SETTINGS,
            root.optBoolean(KEY_LOCK_SPECIAL_ACCESS_SETTINGS, false));
      }
      if (root.has(KEY_LOCKED_SPECIAL_PERMISSIONS)) {
        org.json.JSONArray arr = root.optJSONArray(KEY_LOCKED_SPECIAL_PERMISSIONS);
        Set<String> spSet = new HashSet<>();
        if (arr != null) {
          for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) {
              spSet.add(s);
            }
          }
        }
        editor.putStringSet(KEY_LOCKED_SPECIAL_PERMISSIONS, spSet);
      }
      if (root.has(KEY_AUTO_APPLY_PENDING_CHANGES)) {
        editor.putBoolean(
            KEY_AUTO_APPLY_PENDING_CHANGES,
            root.optBoolean(KEY_AUTO_APPLY_PENDING_CHANGES, false));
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
      if (root.has(KEY_EFRP_ACCOUNT_LABELS)) {
        editor.putString(KEY_EFRP_ACCOUNT_LABELS, root.optString(KEY_EFRP_ACCOUNT_LABELS, "{}"));
      }
      if (root.has(KEY_EFRP_RECOVERY_KIT_EXPORTED)) {
        editor.putBoolean(
            KEY_EFRP_RECOVERY_KIT_EXPORTED, root.optBoolean(KEY_EFRP_RECOVERY_KIT_EXPORTED, false));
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
      if (root.has(KEY_PANIC_TILE_DURATION_MINUTES)) {
        editor.putInt(
            KEY_PANIC_TILE_DURATION_MINUTES,
            PanicLockManager.clampQuickTileDurationMinutes(
                root.optInt(
                    KEY_PANIC_TILE_DURATION_MINUTES,
                    PanicLockManager.DEFAULT_QUICK_TILE_DURATION_MINUTES)));
      }
      if (root.has(KEY_NFC_REGISTERED_TAGS_JSON)) {
        List<NfcTagLockManager.RegisteredNfcTag> importedTags =
            NfcTagLockManager.parseTagsJson(root.optString(KEY_NFC_REGISTERED_TAGS_JSON, "[]"));
        editor.putString(KEY_NFC_REGISTERED_TAGS_JSON, NfcTagLockManager.serializeTags(importedTags));
      }
      if (root.has(KEY_ACCOUNTABILITY_ALERTS_JSON)) {
        AccountabilityAlertManager.AlertConfig currentAlertCfg =
            AccountabilityAlertManager.getConfig(context);
        AccountabilityAlertManager.AlertConfig importedAlertCfg =
            AccountabilityAlertManager.AlertConfig.fromJson(
                root.optString(KEY_ACCOUNTABILITY_ALERTS_JSON, ""));
        String preservedToken =
            importedAlertCfg.bearerToken.isEmpty()
                    && currentAlertCfg.endpointUrl.equals(importedAlertCfg.endpointUrl)
                ? currentAlertCfg.bearerToken
                : importedAlertCfg.bearerToken;
        AccountabilityAlertManager.AlertConfig mergedAlertCfg =
            new AccountabilityAlertManager.AlertConfig(
                importedAlertCfg.enabled,
                importedAlertCfg.endpointUrl,
                preservedToken,
                importedAlertCfg.payloadFormat,
                importedAlertCfg.deviceLabel,
                importedAlertCfg.notifyCooldownRequested,
                importedAlertCfg.notifyCooldownConfirmed,
                importedAlertCfg.notifyPasscodeUsed,
                importedAlertCfg.notifyTamperAttempt);
        editor.putString(KEY_ACCOUNTABILITY_ALERTS_JSON, mergedAlertCfg.toJson(true));
      }
      if (root.has(KEY_PROTECTED_COMPANION_APPS)) {
        editor.putStringSet(
            KEY_PROTECTED_COMPANION_APPS,
            jsonArrayToSet(root.optJSONArray(KEY_PROTECTED_COMPANION_APPS)));
      }
      editor.apply();
      invalidateHotPrefCaches();

      sLastBuiltinPackConfigSignature = null;

      if (Util.isDeviceOwner(context) || Util.isProfileOwner(context)) {
        DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
        ComponentName admin = DeviceAdminReceiver.getComponentName(context);

        if (root.has(KEY_NEW_APP_WEBVIEW_GUARD_PACKAGES)) {
          getPrefs(context)
              .edit()
              .putStringSet(
                  KEY_NEW_APP_WEBVIEW_GUARD_PACKAGES,
                  jsonArrayToSet(root.optJSONArray(KEY_NEW_APP_WEBVIEW_GUARD_PACKAGES)))
              .apply();
        }
        if (root.has(KEY_INSTALL_MODE)) {
          int importedMode = root.optInt(KEY_INSTALL_MODE, INSTALL_MODE_OFF);
          if (importedMode >= 0 && importedMode <= 3) {
            setInstallModeDirect(context, importedMode);
          }
        }
        applyBrowserAndWebViewPolicies(context);
        updatePersistentDefaultBrowserLock(context, lockBrowser);
        setProtectedCompanionAppsDirect(context, getProtectedCompanionApps(context));

        if (Util.SDK_INT >= VERSION_CODES.Q && root.has(KEY_LOCKED_PRIVATE_DNS_HOST)) {
          setLockedPrivateDnsHostDirect(context, root.optString(KEY_LOCKED_PRIVATE_DNS_HOST, ""));
        }

        if (Util.SDK_INT >= VERSION_CODES.N
            && (root.has(KEY_MANUALLY_SUSPENDED_PACKAGES) || root.has("suspended_packages"))) {
          Set<String> toSuspend =
              root.has(KEY_MANUALLY_SUSPENDED_PACKAGES)
                  ? jsonArrayToSet(root.optJSONArray(KEY_MANUALLY_SUSPENDED_PACKAGES))
                  : jsonArrayToSet(root.optJSONArray("suspended_packages"));
          for (String pkg : toSuspend) {
            if (!isExemptSystemPackage(context, pkg)) {
              try {
                dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
                setPackageManuallySuspended(context, pkg, true);
                removePackageFromApproved(context, pkg);
              } catch (Exception e) {
                Log.w(TAG, "Failed restoring suspended package: " + pkg, e);
              }
            }
          }
        }

        if (root.has("hidden_packages")) {
          Set<String> toHide = jsonArrayToSet(root.optJSONArray("hidden_packages"));
          for (String pkg : toHide) {
            if (!isExemptSystemPackage(context, pkg)) {
              try {
                setApplicationHiddenIdempotent(dpm, admin, pkg, true);
                removePackageFromApproved(context, pkg);
              } catch (Exception e) {
                Log.w(TAG, "Failed restoring hidden package: " + pkg, e);
              }
            }
          }
        }

        JSONObject safeRes = root.optJSONObject("safe_restrictions");
        if (safeRes != null) {
          if (safeRes.has(UserManager.DISALLOW_CONFIG_DATE_TIME)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_CONFIG_DATE_TIME,
                safeRes.optBoolean(UserManager.DISALLOW_CONFIG_DATE_TIME, false));
          }
          if (safeRes.has(UserManager.DISALLOW_SAFE_BOOT)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_SAFE_BOOT,
                safeRes.optBoolean(UserManager.DISALLOW_SAFE_BOOT, false));
          }
          if (safeRes.has(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
                safeRes.optBoolean(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, false));
          }
          if (safeRes.has(UserManager.DISALLOW_CONFIG_VPN)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_CONFIG_VPN,
                safeRes.optBoolean(UserManager.DISALLOW_CONFIG_VPN, false));
          }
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
          if (safeRes.has(UserManager.DISALLOW_ADD_USER)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_ADD_USER,
                safeRes.optBoolean(UserManager.DISALLOW_ADD_USER, false));
          }
          if (Util.SDK_INT >= 29 && safeRes.has(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY,
                safeRes.optBoolean(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, false));
          }
          if (Util.SDK_INT >= 28 && safeRes.has(UserManager.DISALLOW_USER_SWITCH)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_USER_SWITCH,
                safeRes.optBoolean(UserManager.DISALLOW_USER_SWITCH, false));
          }
          if (Util.SDK_INT >= VERSION_CODES.O && safeRes.has("no_add_managed_profile")) {
            applyUserRestrictionWithAutoTime(
                context,
                "no_add_managed_profile",
                safeRes.optBoolean("no_add_managed_profile", false));
          }
          if (Util.SDK_INT >= 34 && safeRes.has(UserManager.DISALLOW_CONFIG_DEFAULT_APPS)) {
            applyUserRestrictionWithAutoTime(
                context,
                UserManager.DISALLOW_CONFIG_DEFAULT_APPS,
                safeRes.optBoolean(UserManager.DISALLOW_CONFIG_DEFAULT_APPS, false));
          }
          if (Util.SDK_INT >= 35 && safeRes.has("no_add_private_profile")) {
            applyUserRestrictionWithAutoTime(
                context,
                "no_add_private_profile",
                safeRes.optBoolean("no_add_private_profile", false));
          }
        }

        if (root.has(KEY_VPN_GUARD_MODE) || root.has(KEY_ALWAYS_ON_VPN_PACKAGE)) {
          SharedPreferences restoredPrefs = getPrefs(context);
          setVpnGuardDirect(
              context,
              restoredPrefs.getString(KEY_VPN_GUARD_MODE, VPN_GUARD_MODE_OFF),
              restoredPrefs.getString(KEY_ALWAYS_ON_VPN_PACKAGE, null));
        }

        reconcileScheduledWindow(context);
        reconcileUnmanagedBrowsers(context);
        reconcileExclusiveBrowserMode(context);
        reconcileDailyQuotas(context);
        scheduleNextExactReconcileAlarm(context);
        PanicLockManager.notifyQuickTileStateChanged(context);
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
        if (val != null && !val.isEmpty()) {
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
    if (isPanicLockActive(context)
        || isLockAccessibilityInSettingsEnabled(context)
        || isBankingA11yPauseActive(context)
        || !getBankingA11yPausePackages(context).isEmpty()) {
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

    // 1c. Check Kiosk session expiration
    long kioskEnd = getKioskEndMillis(context);
    if (kioskEnd > now && kioskEnd < earliestWakeupMillis) {
      earliestWakeupMillis = kioskEnd;
    }

    // 1d. Check Banking Accessibility Pause expiration
    long bankingPauseUntil = getPrefs(context).getLong(KEY_BANKING_A11Y_PAUSE_UNTIL_MS, 0L);
    if (bankingPauseUntil > now && bankingPauseUntil < earliestWakeupMillis) {
      earliestWakeupMillis = bankingPauseUntil;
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

    // 3. Midnight (00:00) reset boundary for Daily App & Group Quotas
    if (!AppQuotaManager.getQuotaGroups(context).isEmpty()
        || !getPrefs(context)
            .getStringSet(KEY_QUOTA_SUSPENDED_TODAY, Collections.emptySet())
            .isEmpty()) {
      long nextMidnight = computeNextMinuteOfDayMillis(now, 0);
      if (nextMidnight > now && nextMidnight < earliestWakeupMillis) {
        earliestWakeupMillis = nextMidnight;
      }
    }

    AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    if (am == null) {
      return;
    }
    Intent intent = new Intent(context, BootReceiver.class);
    intent.setPackage(context.getPackageName());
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

  // ==================== Cross-Package Migration & Transfer Ownership ====================

  public static boolean isMigratedToNewPackage(Context context) {
    if (context == null) {
      return false;
    }
    return getPrefs(context).getBoolean(KEY_MIGRATED_TO_NEW_PACKAGE, false);
  }

  public static boolean isMigratedDormantLegacy(Context context) {
    if (context == null) {
      return false;
    }
    return isMigratedToNewPackage(context)
        && CoreDpcBuildConfig.isLegacyBridge(context)
        && !Util.isDeviceOwner(context)
        && !Util.isProfileOwner(context);
  }

  public static boolean isPostMigrationChecklistPending(Context context) {
    if (context == null || CoreDpcBuildConfig.isLegacyBridge(context)) {
      return false;
    }
    if (getPrefs(context).getBoolean(KEY_POST_MIGRATION_CHECKLIST_PENDING, false)) {
      return true;
    }
    return (Util.isDeviceOwner(context) || Util.isProfileOwner(context))
        && isPackageInstalled(context, CoreDpcBuildConfig.LEGACY_PACKAGE_NAME);
  }

  public static void postOneTimeLegacyMigrationNotificationIfNeeded(Context context) {
    if (context == null
        || !CoreDpcBuildConfig.isLegacyBridge(context)
        || isMigratedToNewPackage(context)
        || (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context))) {
      return;
    }
    Context appCtx =
        context.getApplicationContext() != null ? context.getApplicationContext() : context;
    SharedPreferences prefs = getPrefs(appCtx);
    if (prefs.getBoolean(KEY_MIGRATION_NOTIF_SHOWN, false)) {
      return;
    }
    prefs.edit().putBoolean(KEY_MIGRATION_NOTIF_SHOWN, true).apply();

    NotificationManager nm =
        (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
    if (nm == null) {
      return;
    }
    Intent openIntent = new Intent(appCtx, PolicyManagementActivity.class);
    openIntent.setPackage(appCtx.getPackageName());
    openIntent.addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    openIntent.putExtra(
        PolicyManagementActivity.EXTRA_QUICK_ACTION,
        PolicyManagementActivity.QUICK_ACTION_OPEN_MIGRATION);
    PendingIntent pi =
        PendingIntent.getActivity(
            appCtx,
            9949,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                    ? PendingIntent.FLAG_IMMUTABLE
                    : 0));
    String body =
        "CoreDPC moved to com.blockerlab.coredpc for IzzyOnDroid / F-Droid support. Tap to transfer all policies & locks in 1 step (no reset needed).";
    Notification notification =
        NotificationUtil.getNotificationBuilder(appCtx)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Action Needed: Migrate CoreDPC")
            .setContentText(body)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build();
    nm.notify(MIGRATION_NOTICE_NOTIFICATION_ID, notification);
  }

  public static void dismissPostMigrationChecklist(Context context) {
    if (context != null) {
      getPrefs(context).edit().putBoolean(KEY_POST_MIGRATION_CHECKLIST_PENDING, false).apply();
    }
  }

  public static boolean didLegacyHaveWriteSecureSettings(Context context) {
    if (context == null) {
      return false;
    }
    return getPrefs(context).getBoolean(KEY_MIGRATION_HAD_WRITE_SECURE_SETTINGS, false);
  }

  public static boolean isPackageInstalled(Context context, String pkg) {
    if (context == null || TextUtils.isEmpty(pkg)) {
      return false;
    }
    try {
      context.getPackageManager().getPackageInfo(pkg, 0);
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  static boolean isVerifiedMigrationTargetExempt(
      String candidatePkg, String expectedTargetPkg, boolean certMatches) {
    return certMatches
        && expectedTargetPkg != null
        && !expectedTargetPkg.isEmpty()
        && expectedTargetPkg.equals(candidatePkg);
  }

  @SuppressWarnings("deprecation")
  public static boolean isSameDeveloperSignedPackage(Context context, String targetPkg) {
    if (context == null || TextUtils.isEmpty(targetPkg)) {
      return false;
    }
    try {
      PackageManager pm = context.getPackageManager();
      int flags =
          Util.SDK_INT >= VERSION_CODES.P
              ? PackageManager.GET_SIGNING_CERTIFICATES
              : PackageManager.GET_SIGNATURES;
      PackageInfo selfInfo = pm.getPackageInfo(context.getPackageName(), flags);
      PackageInfo targetInfo = pm.getPackageInfo(targetPkg, flags);
      Set<String> selfCerts = extractCertSha256HexSet(selfInfo);
      Set<String> targetCerts = extractCertSha256HexSet(targetInfo);
      return !selfCerts.isEmpty() && selfCerts.equals(targetCerts);
    } catch (Exception e) {
      return false;
    }
  }

  @SuppressWarnings("deprecation")
  private static Set<String> extractCertSha256HexSet(PackageInfo info) {
    Set<String> certs = new HashSet<>();
    if (info == null) {
      return certs;
    }
    Signature[] sigs = null;
    if (Util.SDK_INT >= VERSION_CODES.P && info.signingInfo != null) {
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
    if (sigs == null) {
      return certs;
    }
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      for (Signature s : sigs) {
        if (s == null) continue;
        byte[] digest = md.digest(s.toByteArray());
        certs.add(bytesToHexLower(digest));
        md.reset();
      }
    } catch (NoSuchAlgorithmException ignored) {
    }
    return certs;
  }

  static String replaceAccessibilityComponentInList(
      String existing, String oldFull, String oldShort, String newFull) {
    Set<String> out = new LinkedHashSet<>();
    if (existing != null && !existing.trim().isEmpty()) {
      for (String rawPart : existing.split(":")) {
        String part = rawPart != null ? rawPart.trim() : "";
        if (part.isEmpty()) {
          continue;
        }
        if ((oldFull != null && oldFull.equals(part))
            || (oldShort != null && oldShort.equals(part))) {
          if (newFull != null && !newFull.trim().isEmpty()) {
            out.add(newFull.trim());
          }
        } else {
          out.add(part);
        }
      }
    }
    if (newFull != null && !newFull.trim().isEmpty()) {
      out.add(newFull.trim());
    }
    StringBuilder sb = new StringBuilder();
    for (String item : out) {
      if (sb.length() > 0) {
        sb.append(":");
      }
      sb.append(item);
    }
    return sb.toString();
  }

  static final class EncodedMigrationPayload {
    final String gzipBase64;
    final String sha256Hex;
    final int compressedBytes;
    final boolean tooLarge;

    EncodedMigrationPayload(
        String gzipBase64, String sha256Hex, int compressedBytes, boolean tooLarge) {
      this.gzipBase64 = gzipBase64;
      this.sha256Hex = sha256Hex;
      this.compressedBytes = compressedBytes;
      this.tooLarge = tooLarge;
    }
  }

  static EncodedMigrationPayload encodeMigrationPayload(String rawJson) {
    if (rawJson == null) {
      rawJson = "";
    }
    try {
      byte[] utf8 = rawJson.getBytes(StandardCharsets.UTF_8);
      String sha256 = sha256HexLower(utf8);
      ByteArrayOutputStream baos = new ByteArrayOutputStream();
      try (GZIPOutputStream gzip = new GZIPOutputStream(baos)) {
        gzip.write(utf8);
      }
      byte[] compressed = baos.toByteArray();
      boolean tooLarge = compressed.length > MIGRATION_MAX_COMPRESSED_BYTES;
      String b64 = encodePureBase64(compressed);
      return new EncodedMigrationPayload(b64, sha256, compressed.length, tooLarge);
    } catch (Exception e) {
      return new EncodedMigrationPayload("", "", 0, true);
    }
  }

  static String decodeAndVerifyMigrationPayload(String gzipBase64, String expectedSha256Hex) {
    if (gzipBase64 == null
        || gzipBase64.isEmpty()
        || expectedSha256Hex == null
        || expectedSha256Hex.trim().length() != 64) {
      return null;
    }
    try {
      byte[] compressed = decodePureBase64(gzipBase64);
      if (compressed == null || compressed.length == 0) {
        return null;
      }
      ByteArrayOutputStream baos = new ByteArrayOutputStream();
      try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = gis.read(buf)) != -1) {
          total += n;
          if (total > 2 * 1024 * 1024) {
            return null;
          }
          baos.write(buf, 0, n);
        }
      }
      byte[] utf8 = baos.toByteArray();
      String actualSha = sha256HexLower(utf8);
      if (!expectedSha256Hex.trim().toLowerCase(Locale.ROOT).equals(actualSha)) {
        return null;
      }
      return new String(utf8, StandardCharsets.UTF_8);
    } catch (Exception e) {
      return null;
    }
  }

  private static String sha256HexLower(byte[] bytes) throws NoSuchAlgorithmException {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    return bytesToHexLower(md.digest(bytes));
  }

  private static String bytesToHexLower(byte[] bytes) {
    StringBuilder sb = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
    }
    return sb.toString();
  }

  private static final char[] B64_ALPHABET =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

  private static String encodePureBase64(byte[] data) {
    StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
    for (int i = 0; i < data.length; i += 3) {
      int b0 = data[i] & 0xFF;
      int b1 = (i + 1 < data.length) ? (data[i + 1] & 0xFF) : 0;
      int b2 = (i + 2 < data.length) ? (data[i + 2] & 0xFF) : 0;
      int triplet = (b0 << 16) | (b1 << 8) | b2;
      sb.append(B64_ALPHABET[(triplet >> 18) & 0x3F]);
      sb.append(B64_ALPHABET[(triplet >> 12) & 0x3F]);
      sb.append((i + 1 < data.length) ? B64_ALPHABET[(triplet >> 6) & 0x3F] : '=');
      sb.append((i + 2 < data.length) ? B64_ALPHABET[triplet & 0x3F] : '=');
    }
    return sb.toString();
  }

  private static byte[] decodePureBase64(String b64) {
    String clean = b64.replaceAll("\\s+", "");
    int len = clean.length();
    if (len == 0 || (len % 4) != 0) {
      return null;
    }
    int[] inv = new int[128];
    Arrays.fill(inv, -1);
    for (int i = 0; i < B64_ALPHABET.length; i++) {
      inv[B64_ALPHABET[i]] = i;
    }
    int pad = 0;
    if (clean.charAt(len - 1) == '=') pad++;
    if (clean.charAt(len - 2) == '=') pad++;
    int outLen = (len / 4) * 3 - pad;
    byte[] out = new byte[outLen];
    int outIdx = 0;
    for (int i = 0; i < len; i += 4) {
      int c0 = clean.charAt(i) < 128 ? inv[clean.charAt(i)] : -1;
      int c1 = clean.charAt(i + 1) < 128 ? inv[clean.charAt(i + 1)] : -1;
      int c2 = clean.charAt(i + 2) == '=' ? 0 : (clean.charAt(i + 2) < 128 ? inv[clean.charAt(i + 2)] : -1);
      int c3 = clean.charAt(i + 3) == '=' ? 0 : (clean.charAt(i + 3) < 128 ? inv[clean.charAt(i + 3)] : -1);
      if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) {
        return null;
      }
      int triplet = (c0 << 18) | (c1 << 12) | (c2 << 6) | c3;
      if (outIdx < outLen) out[outIdx++] = (byte) ((triplet >> 16) & 0xFF);
      if (outIdx < outLen) out[outIdx++] = (byte) ((triplet >> 8) & 0xFF);
      if (outIdx < outLen) out[outIdx++] = (byte) (triplet & 0xFF);
    }
    return out;
  }

  public static String buildMigrationPayloadJson(Context context) {
    SharedPreferences prefs = getPrefs(context);
    JSONObject envelope = new JSONObject();
    try {
      envelope.put("migration_version", 1);
      envelope.put("source_package", context.getPackageName());
      envelope.put("exported_at_ms", System.currentTimeMillis());
      envelope.put("config_json", exportConfigToJson(context));

      JSONObject locks = new JSONObject();
      locks.put(KEY_PENDING_CHANGES_JSON, prefs.getString(KEY_PENDING_CHANGES_JSON, "{}"));
      locks.put(KEY_ACTIVE_LEASES_JSON, prefs.getString(KEY_ACTIVE_LEASES_JSON, "{}"));
      locks.put(KEY_PANIC_LOCK_END_MILLIS, prefs.getLong(KEY_PANIC_LOCK_END_MILLIS, 0L));
      locks.put(
          KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED,
          prefs.getBoolean(KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED, false));
      locks.put(
          KEY_PANIC_CURRENTLY_SUSPENDED,
          new JSONArray(prefs.getStringSet(KEY_PANIC_CURRENTLY_SUSPENDED, Collections.emptySet())));
      locks.put(KEY_KIOSK_END_MILLIS, prefs.getLong(KEY_KIOSK_END_MILLIS, 0L));
      locks.put(
          KEY_KIOSK_NFC_UNLOCK_ENABLED,
          prefs.getBoolean(KEY_KIOSK_NFC_UNLOCK_ENABLED, false));
      locks.put(KEY_PARTNER_PASSCODE_HASH, prefs.getString(KEY_PARTNER_PASSCODE_HASH, ""));
      locks.put(KEY_MONOTONIC_ANCHORS_JSON, prefs.getString(KEY_MONOTONIC_ANCHORS_JSON, "{}"));
      locks.put(
          KEY_APPROVED_PACKAGES,
          new JSONArray(prefs.getStringSet(KEY_APPROVED_PACKAGES, Collections.emptySet())));
      locks.put(
          KEY_MANUALLY_SUSPENDED_PACKAGES,
          new JSONArray(
              prefs.getStringSet(KEY_MANUALLY_SUSPENDED_PACKAGES, Collections.emptySet())));
      locks.put(
          KEY_SCHEDULE_CURRENTLY_SUSPENDED,
          new JSONArray(
              prefs.getStringSet(KEY_SCHEDULE_CURRENTLY_SUSPENDED, Collections.emptySet())));
      locks.put(
          KEY_QUOTA_SUSPENDED_TODAY,
          new JSONArray(prefs.getStringSet(KEY_QUOTA_SUSPENDED_TODAY, Collections.emptySet())));
      locks.put(
          KEY_UNMANAGED_CURRENTLY_SUSPENDED,
          new JSONArray(
              prefs.getStringSet(KEY_UNMANAGED_CURRENTLY_SUSPENDED, Collections.emptySet())));
      locks.put(
          KEY_UNMANAGED_CURRENTLY_HIDDEN,
          new JSONArray(
              prefs.getStringSet(KEY_UNMANAGED_CURRENTLY_HIDDEN, Collections.emptySet())));
      locks.put(
          KEY_EXCLUSIVE_SUSPENDED_BROWSERS,
          new JSONArray(
              prefs.getStringSet(KEY_EXCLUSIVE_SUSPENDED_BROWSERS, Collections.emptySet())));
      locks.put(
          KEY_EXCLUSIVE_HIDDEN_BROWSERS,
          new JSONArray(
              prefs.getStringSet(KEY_EXCLUSIVE_HIDDEN_BROWSERS, Collections.emptySet())));
      locks.put(KEY_PROTECTION_START_EPOCH_MS, prefs.getLong(KEY_PROTECTION_START_EPOCH_MS, 0L));
      locks.put(
          KEY_LOCK_ACCESSIBILITY_IN_SETTINGS,
          prefs.getBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, false));
      locks.put("accessibility_tamper_armed", prefs.getBoolean("accessibility_tamper_armed", false));
      envelope.put("active_locks", locks);
    } catch (JSONException e) {
      Log.e(TAG, "Failed building migration payload JSON", e);
    }
    return envelope.toString();
  }

  public static boolean applyMigrationPayloadJson(
      Context context, String rawEnvelopeJson, boolean legacyHadWriteSecureSettings) {
    if (context == null || TextUtils.isEmpty(rawEnvelopeJson)) {
      return false;
    }
    try {
      JSONObject envelope = new JSONObject(rawEnvelopeJson);
      String configJson = envelope.optString("config_json", "");
      if (!TextUtils.isEmpty(configJson)) {
        applyImportedConfigJsonDirect(context, configJson);
      }

      JSONObject locks = envelope.optJSONObject("active_locks");
      SharedPreferences prefs = getPrefs(context);
      SharedPreferences.Editor editor = prefs.edit();
      if (locks != null) {
        if (locks.has(KEY_PENDING_CHANGES_JSON)) {
          editor.putString(
              KEY_PENDING_CHANGES_JSON, locks.optString(KEY_PENDING_CHANGES_JSON, "{}"));
        }
        if (locks.has(KEY_ACTIVE_LEASES_JSON)) {
          editor.putString(KEY_ACTIVE_LEASES_JSON, locks.optString(KEY_ACTIVE_LEASES_JSON, "{}"));
        }
        if (locks.has(KEY_PANIC_LOCK_END_MILLIS)) {
          editor.putLong(
              KEY_PANIC_LOCK_END_MILLIS, locks.optLong(KEY_PANIC_LOCK_END_MILLIS, 0L));
        }
        if (locks.has(KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED)) {
          editor.putBoolean(
              KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED,
              locks.optBoolean(KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED, false));
        }
        if (locks.has(KEY_PANIC_CURRENTLY_SUSPENDED)) {
          editor.putStringSet(
              KEY_PANIC_CURRENTLY_SUSPENDED,
              jsonArrayToSet(locks.optJSONArray(KEY_PANIC_CURRENTLY_SUSPENDED)));
        }
        if (locks.has(KEY_KIOSK_END_MILLIS)) {
          editor.putLong(KEY_KIOSK_END_MILLIS, locks.optLong(KEY_KIOSK_END_MILLIS, 0L));
        }
        if (locks.has(KEY_KIOSK_NFC_UNLOCK_ENABLED)) {
          editor.putBoolean(
              KEY_KIOSK_NFC_UNLOCK_ENABLED,
              locks.optBoolean(KEY_KIOSK_NFC_UNLOCK_ENABLED, false));
        }
        if (locks.has(KEY_PARTNER_PASSCODE_HASH)) {
          editor.putString(
              KEY_PARTNER_PASSCODE_HASH, locks.optString(KEY_PARTNER_PASSCODE_HASH, ""));
        }
        if (locks.has(KEY_MONOTONIC_ANCHORS_JSON)) {
          editor.putString(
              KEY_MONOTONIC_ANCHORS_JSON, locks.optString(KEY_MONOTONIC_ANCHORS_JSON, "{}"));
        }
        if (locks.has(KEY_APPROVED_PACKAGES)) {
          Set<String> approved = jsonArrayToSet(locks.optJSONArray(KEY_APPROVED_PACKAGES));
          approved.add(context.getPackageName());
          editor.putStringSet(KEY_APPROVED_PACKAGES, approved);
        }
        if (locks.has(KEY_MANUALLY_SUSPENDED_PACKAGES)) {
          editor.putStringSet(
              KEY_MANUALLY_SUSPENDED_PACKAGES,
              jsonArrayToSet(locks.optJSONArray(KEY_MANUALLY_SUSPENDED_PACKAGES)));
        }
        if (locks.has(KEY_SCHEDULE_CURRENTLY_SUSPENDED)) {
          editor.putStringSet(
              KEY_SCHEDULE_CURRENTLY_SUSPENDED,
              jsonArrayToSet(locks.optJSONArray(KEY_SCHEDULE_CURRENTLY_SUSPENDED)));
        }
        if (locks.has(KEY_QUOTA_SUSPENDED_TODAY)) {
          editor.putStringSet(
              KEY_QUOTA_SUSPENDED_TODAY,
              jsonArrayToSet(locks.optJSONArray(KEY_QUOTA_SUSPENDED_TODAY)));
        }
        if (locks.has(KEY_UNMANAGED_CURRENTLY_SUSPENDED)) {
          editor.putStringSet(
              KEY_UNMANAGED_CURRENTLY_SUSPENDED,
              jsonArrayToSet(locks.optJSONArray(KEY_UNMANAGED_CURRENTLY_SUSPENDED)));
        }
        if (locks.has(KEY_UNMANAGED_CURRENTLY_HIDDEN)) {
          editor.putStringSet(
              KEY_UNMANAGED_CURRENTLY_HIDDEN,
              jsonArrayToSet(locks.optJSONArray(KEY_UNMANAGED_CURRENTLY_HIDDEN)));
        }
        if (locks.has(KEY_EXCLUSIVE_SUSPENDED_BROWSERS)) {
          editor.putStringSet(
              KEY_EXCLUSIVE_SUSPENDED_BROWSERS,
              jsonArrayToSet(locks.optJSONArray(KEY_EXCLUSIVE_SUSPENDED_BROWSERS)));
        }
        if (locks.has(KEY_EXCLUSIVE_HIDDEN_BROWSERS)) {
          editor.putStringSet(
              KEY_EXCLUSIVE_HIDDEN_BROWSERS,
              jsonArrayToSet(locks.optJSONArray(KEY_EXCLUSIVE_HIDDEN_BROWSERS)));
        }
        if (locks.has(KEY_PROTECTION_START_EPOCH_MS)) {
          editor.putLong(
              KEY_PROTECTION_START_EPOCH_MS, locks.optLong(KEY_PROTECTION_START_EPOCH_MS, 0L));
        }
        if (locks.has(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS)) {
          editor.putBoolean(
              KEY_LOCK_ACCESSIBILITY_IN_SETTINGS,
              locks.optBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, false));
        }
        if (locks.has("accessibility_tamper_armed")) {
          editor.putBoolean(
              "accessibility_tamper_armed", locks.optBoolean("accessibility_tamper_armed", false));
        }
      }

      editor.putBoolean(KEY_POST_MIGRATION_CHECKLIST_PENDING, true);
      editor.putBoolean(KEY_MIGRATION_HAD_WRITE_SECURE_SETTINGS, legacyHadWriteSecureSettings);
      if (!isAccessibilityGuardServiceRunning(context)) {
        editor.putLong(
            KEY_MIGRATION_A11Y_GRACE_UNTIL_MS,
            System.currentTimeMillis() + MIGRATION_A11Y_GRACE_MILLIS);
      } else {
        editor.remove(KEY_MIGRATION_A11Y_GRACE_UNTIL_MS);
      }
      editor.commit();
      return true;
    } catch (Exception e) {
      Log.e(TAG, "Failed applying migration payload JSON", e);
      return false;
    }
  }

  @TargetApi(VERSION_CODES.P)
  public static boolean applyMigrationPayloadBundle(
      Context context, PersistableBundle bundle) {
    if (context == null || bundle == null) {
      return false;
    }
    String gzipB64 = bundle.getString(BUNDLE_KEY_MIGRATION_GZIP_B64, "");
    String sha256 = bundle.getString(BUNDLE_KEY_MIGRATION_SHA256, "");
    boolean legacyHadWss = bundle.getInt(BUNDLE_KEY_MIGRATION_HAD_WSS, 0) == 1;
    String rawEnvelope = decodeAndVerifyMigrationPayload(gzipB64, sha256);
    if (rawEnvelope == null) {
      Log.e(TAG, "Migration PersistableBundle checksum/decompress verification failed.");
      return false;
    }
    return applyMigrationPayloadJson(context, rawEnvelope, legacyHadWss);
  }

  public static final class MigrationTransferResult {
    public final boolean success;
    public final boolean payloadTooLarge;
    public final boolean swappedAccessibility;
    public final String errorMessage;

    MigrationTransferResult(
        boolean success,
        boolean payloadTooLarge,
        boolean swappedAccessibility,
        String errorMessage) {
      this.success = success;
      this.payloadTooLarge = payloadTooLarge;
      this.swappedAccessibility = swappedAccessibility;
      this.errorMessage = errorMessage;
    }
  }

  @TargetApi(VERSION_CODES.P)
  public static MigrationTransferResult executeVerifiedMigrationTransfer(Context context) {
    if (context == null || Util.SDK_INT < VERSION_CODES.P) {
      return new MigrationTransferResult(
          false, false, false, "Ownership transfer requires Android 9 (API 28) or newer.");
    }
    Context appCtx =
        context.getApplicationContext() != null ? context.getApplicationContext() : context;
    if (!Util.isDeviceOwner(appCtx) && !Util.isProfileOwner(appCtx)) {
      return new MigrationTransferResult(
          false, false, false, "Legacy CoreDPC is not currently Device Owner or Profile Owner.");
    }
    String targetPkg = CoreDpcBuildConfig.TARGET_PACKAGE_NAME;
    if (!isPackageInstalled(appCtx, targetPkg)) {
      return new MigrationTransferResult(
          false, false, false, targetPkg + " is not installed yet.");
    }
    if (!isSameDeveloperSignedPackage(appCtx, targetPkg)) {
      return new MigrationTransferResult(
          false,
          false,
          false,
          "Signing certificate mismatch on " + targetPkg + "; aborting transfer for security.");
    }

    ComponentName oldAdmin = DeviceAdminReceiver.getComponentName(appCtx);
    ComponentName newAdmin =
        new ComponentName(targetPkg, DeviceAdminReceiver.class.getName());
    PackageManager pm = appCtx.getPackageManager();
    boolean targetSupportsTransfer = false;
    try {
      Intent q = new Intent(android.app.admin.DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED);
      q.setComponent(newAdmin);
      List<ResolveInfo> matches = pm.queryBroadcastReceivers(q, PackageManager.GET_META_DATA);
      if (matches != null) {
        for (ResolveInfo ri : matches) {
          DeviceAdminInfo info = new DeviceAdminInfo(appCtx, ri);
          if (info.supportsTransferOwnership()) {
            targetSupportsTransfer = true;
            break;
          }
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Error verifying target admin transfer support", e);
    }
    if (!targetSupportsTransfer) {
      return new MigrationTransferResult(
          false, false, false, targetPkg + " receiver does not declare transfer ownership support.");
    }

    String rawEnvelope = buildMigrationPayloadJson(appCtx);
    EncodedMigrationPayload encoded = encodeMigrationPayload(rawEnvelope);
    if (encoded.tooLarge) {
      return new MigrationTransferResult(
          false,
          true,
          false,
          "Policy configuration ("
              + encoded.compressedBytes
              + " bytes compressed) exceeds Binder transfer limit. Export a backup JSON first.");
    }

    PersistableBundle bundle = new PersistableBundle();
    bundle.putString(BUNDLE_KEY_MIGRATION_GZIP_B64, encoded.gzipBase64);
    bundle.putString(BUNDLE_KEY_MIGRATION_SHA256, encoded.sha256Hex);
    boolean hadWss = hasWriteSecureSettingsPermission(appCtx);
    bundle.putInt(BUNDLE_KEY_MIGRATION_HAD_WSS, hadWss ? 1 : 0);

    boolean swappedA11y = false;
    ComponentName oldA11yCn = new ComponentName(appCtx, SelfControlAccessibilityService.class);
    String oldFull = oldA11yCn.flattenToString();
    String oldShort = oldA11yCn.flattenToShortString();
    String newA11yFull = targetPkg + "/" + SelfControlAccessibilityService.class.getName();

    String existingA11y =
        Settings.Secure.getString(
            appCtx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    boolean legacyA11yWasEnabled = isAccessibilityGuardServiceEnabled(appCtx);

    // Disarm legacy guards first so legacy doesn't fight new owner
    SharedPreferences prefs = getPrefs(appCtx);
    boolean prevLockA11y = prefs.getBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, false);
    boolean prevTamperArmed = prefs.getBoolean("accessibility_tamper_armed", false);
    prefs
        .edit()
        .putBoolean(KEY_MIGRATED_TO_NEW_PACKAGE, true)
        .putBoolean("accessibility_tamper_armed", false)
        .putBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, false)
        .remove(KEY_A11Y_HEAL_PENDING_MS)
        .remove(KEY_A11Y_UNCONNECTED_SINCE_MS)
        .commit();

    try {
      AlarmManager am = (AlarmManager) appCtx.getSystemService(Context.ALARM_SERVICE);
      if (am != null) {
        Intent cancelIntent = new Intent(appCtx, BootReceiver.class);
        cancelIntent.setPackage(appCtx.getPackageName());
        cancelIntent.setAction(ACTION_ALARM_RECONCILE);
        PendingIntent pi =
            PendingIntent.getBroadcast(
                appCtx,
                9942,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
      }
    } catch (Exception ignored) {
    }

    if (hadWss && legacyA11yWasEnabled) {
      String swappedList =
          replaceAccessibilityComponentInList(existingA11y, oldFull, oldShort, newA11yFull);
      swappedA11y = writeEnabledAccessibilityServicesSetting(appCtx, swappedList);
    } else if (hadWss && existingA11y != null) {
      String cleaned = removeComponentFromAccessibilityServicesList(existingA11y, oldFull, oldShort);
      writeEnabledAccessibilityServicesSetting(appCtx, cleaned);
    }
    SelfControlAccessibilityService.disableSelfForBankingPause();

    DevicePolicyManager dpm = appCtx.getSystemService(DevicePolicyManager.class);
    if (dpm == null) {
      prefs
          .edit()
          .putBoolean(KEY_MIGRATED_TO_NEW_PACKAGE, false)
          .putBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, prevLockA11y)
          .putBoolean("accessibility_tamper_armed", prevTamperArmed)
          .commit();
      if (swappedA11y && existingA11y != null) {
        writeEnabledAccessibilityServicesSetting(appCtx, existingA11y);
      }
      return new MigrationTransferResult(false, false, false, "DevicePolicyManager unavailable.");
    }
    try {
      dpm.transferOwnership(oldAdmin, newAdmin, bundle);
      return new MigrationTransferResult(true, false, swappedA11y, "");
    } catch (Exception e) {
      Log.e(TAG, "transferOwnership failed", e);
      if (Util.isDeviceOwner(appCtx) || Util.isProfileOwner(appCtx)) {
        prefs
            .edit()
            .putBoolean(KEY_MIGRATED_TO_NEW_PACKAGE, false)
            .putBoolean(KEY_LOCK_ACCESSIBILITY_IN_SETTINGS, prevLockA11y)
            .putBoolean("accessibility_tamper_armed", prevTamperArmed)
            .commit();
        if (swappedA11y && existingA11y != null) {
          writeEnabledAccessibilityServicesSetting(appCtx, existingA11y);
        }
      }
      return new MigrationTransferResult(
          false, false, false, "Transfer failed: " + e.getMessage());
    }
  }
}
