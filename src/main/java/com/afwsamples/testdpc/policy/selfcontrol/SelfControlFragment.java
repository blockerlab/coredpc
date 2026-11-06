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
import android.app.AlertDialog;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build.VERSION_CODES;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.provider.Settings;
import android.telecom.TelecomManager;
import android.text.Editable;
import android.text.Html;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Date;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import androidx.preference.PreferenceViewHolder;
import androidx.preference.SwitchPreference;
import com.afwsamples.testdpc.DeviceAdminReceiver;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.AppInfoArrayAdapter;
import com.afwsamples.testdpc.common.BaseSearchablePolicyPreferenceFragment;
import com.afwsamples.testdpc.common.Util;
import com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager.PendingChange;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Dedicated Self Control dashboard fragment providing Pluckeye/Andoff-style asymmetric delays,
 * explicit "Apply" button after cooldown, Smart Installation Mode, Temporary Auto-Relock Leases,
 * Scheduled Focus Windows, Browser & Android System WebView Hardening, Locked Private DNS, Timed
 * Deep-Focus Kiosk Sessions, and Break-Glass Emergency Recovery.
 */
public class SelfControlFragment extends BaseSearchablePolicyPreferenceFragment {

  private static final String TAG = "SelfControlFragment";

  private static final int REQUEST_CODE_IMPORT_KEYWORDS_FILE = 9103;
  private static final int REQUEST_CODE_IMPORT_URLS_FILE = 9104;

  public static final String FRAGMENT_TAG = "SelfControlFragment";
  private static final String KEY_EMPTY_PENDING_PREF = "empty_pending_pref";
  private static final int[] PRESET_DELAY_MINUTES = {0, 5, 15, 30, 60, 180, 360, 720, 1440, 2880};

  private DevicePolicyManager mDpm;
  private UserManager mUserManager;
  private PackageManager mPm;
  private ComponentName mAdminComponent;

  private PreferenceCategory mDelayCategory;
  private PreferenceCategory mPendingCategory;
  private InfoPreference mCooldownDelayPreference;
  private InfoPreference mInstallModePreference;
  private InfoPreference mManageSuspendedAppsPreference;
  private InfoPreference mManageHiddenAppsPreference;

  // Browser & WebView Hardening
  private InfoSwitchPreference mBrowserIncognitoPreference;
  private InfoSwitchPreference mBrowserSafeSearchPreference;
  private InfoPreference mSearchEnginePolicyPreference;
  private InfoPreference mYouTubeRestrictedPreference;
  private InfoSwitchPreference mBrowserHistoryPreference;
  private InfoPreference mBrowserBlocklistPreference;
  private InfoPreference mBuiltinContentFilterPreference;
  private InfoPreference mLockDefaultAppsPreference;
  private InfoPreference mBrowserExtensionsPreference;
  private InfoSwitchPreference mSmartWebViewPreference;
  private InfoPreference mBlockInAppBrowsersPreference;

  // Network, DNS & VPN Security
  private InfoPreference mPrivateDnsPreference;
  private InfoPreference mCaptivePortalAssistPreference;
  private InfoPreference mVpnSecurityPreference;

  // Integrity & Bypass Prevention
  private InfoSwitchPreference mDisallowSetTimePreference;
  private InfoSwitchPreference mDisallowSafeBootPreference;
  private InfoSwitchPreference mDisallowUnknownSourcesPreference;
  private InfoSwitchPreference mDisallowAppsControlPreference;
  private InfoSwitchPreference mDisallowNetworkResetPreference;
  private InfoSwitchPreference mDisallowConfigTetheringPreference;

  private InfoPreference mProtectionPresetPreference;
  private InfoPreference mAccessibilityGuardPreference;
  private InfoSwitchPreference mLockAccessibilityPreference;
  private InfoPreference mKeywordExemptAppsPreference;
  private InfoPreference mProtectedCompanionsPreference;
  private InfoPreference mBlockedEventsLogPreference;
  private InfoPreference mBlockUnmanagedBrowsersPreference;
  private InfoPreference mBlockedKeywordsPreference;
  private InfoPreference mBlockedSettingsSectionsPreference;

  private final Handler mUiHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTickRunnable =
      new Runnable() {
        @Override
        public void run() {
          if (isAdded() && getActivity() != null) {
            refreshPendingChangesUi();
            mUiHandler.postDelayed(this, 1000L);
          }
        }
      };

  public static class InfoPreference extends Preference {
    private final Runnable mInfoClickAction;

    InfoPreference(Context context, boolean isDangerAlert, Runnable infoClickAction) {
      super(context);
      mInfoClickAction = infoClickAction;
      if (isDangerAlert) {
        setIcon(android.R.drawable.ic_dialog_alert);
      }
      if (infoClickAction != null) {
        setWidgetLayoutResource(R.layout.pref_widget_info);
      }
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
      super.onBindViewHolder(holder);
      View widgetInfo = holder.findViewById(R.id.widget_info_icon);
      if (widgetInfo != null && mInfoClickAction != null) {
        widgetInfo.setOnClickListener(v -> mInfoClickAction.run());
      }
      if (mInfoClickAction != null) {
        holder.itemView.setOnLongClickListener(
            v -> {
              mInfoClickAction.run();
              return true;
            });
      }

      // Guard against drag-scroll triggers on trackpads, mice, and emulators
      final int touchSlop =
          ViewConfiguration.get(holder.itemView.getContext()).getScaledTouchSlop();
      holder.itemView.setOnTouchListener(
          new View.OnTouchListener() {
            private float downX;
            private float downY;
            private boolean isDragged;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
              switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                  downX = event.getRawX();
                  downY = event.getRawY();
                  isDragged = false;
                  break;
                case MotionEvent.ACTION_MOVE:
                  if (Math.hypot(event.getRawX() - downX, event.getRawY() - downY) > touchSlop) {
                    isDragged = true;
                  }
                  break;
                case MotionEvent.ACTION_UP:
                  if (isDragged) {
                    return true; // Discard click because the gesture was a drag/scroll
                  }
                  break;
              }
              return false;
            }
          });
    }
  }

  private static class InfoSwitchPreference extends SwitchPreference {
    private final Runnable mInfoClickAction;

    InfoSwitchPreference(Context context, boolean isDangerAlert, Runnable infoClickAction) {
      super(context);
      mInfoClickAction = infoClickAction;
      if (isDangerAlert) {
        setIcon(android.R.drawable.ic_dialog_alert);
      }
      if (infoClickAction != null) {
        setWidgetLayoutResource(R.layout.pref_widget_switch_info);
      }
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
      super.onBindViewHolder(holder);
      View widgetInfo = holder.findViewById(R.id.widget_info_icon);
      if (widgetInfo != null && mInfoClickAction != null) {
        widgetInfo.setOnClickListener(v -> mInfoClickAction.run());
      }
      if (mInfoClickAction != null) {
        holder.itemView.setOnLongClickListener(
            v -> {
              mInfoClickAction.run();
              return true;
            });
      }

      // Decouple row click from the switch widget so that scrolling across rows
      // on touchscreens, trackpads, or emulators does not accidentally flip switches.
      holder.itemView.setOnClickListener(null);
      holder.itemView.setClickable(false);

      View switchView = holder.findViewById(android.R.id.switch_widget);
      if (switchView != null) {
        switchView.setClickable(true);
        switchView.setFocusable(true);
      }
    }
  }

  @Override
  public void onCreate(Bundle savedInstanceState) {
    Context context = getActivity();
    mDpm = context.getSystemService(DevicePolicyManager.class);
    mUserManager = context.getSystemService(UserManager.class);
    mPm = context.getPackageManager();
    mAdminComponent = DeviceAdminReceiver.getComponentName(context);
    super.onCreate(savedInstanceState);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    Context prefContext = getPreferenceManager().getContext();
    PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(prefContext);
    setPreferenceScreen(screen);

    // 1. Cooldown Delay Shield (Master Governor)
    mDelayCategory = new PreferenceCategory(prefContext);
    mDelayCategory.setTitle("⏱️ Cooldown Delay Shield");
    screen.addPreference(mDelayCategory);

    mCooldownDelayPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_delay_title, R.string.self_control_delay_info));
    mCooldownDelayPreference.setTitle(R.string.self_control_delay_title);
    mCooldownDelayPreference.setKey("cooldown_delay_card");
    mCooldownDelayPreference.setOnPreferenceClickListener(
        pref -> {
          showDelaySelectionDialog();
          return true;
        });
    mDelayCategory.addPreference(mCooldownDelayPreference);

    // 2. Pending Changes Category & Quick Setup
    mPendingCategory = new PreferenceCategory(prefContext);
    mPendingCategory.setKey("pending_category");
    mPendingCategory.setTitle(R.string.self_control_pending_category);
    screen.addPreference(mPendingCategory);

    PreferenceCategory quickSetupCategory = new PreferenceCategory(prefContext);
    quickSetupCategory.setTitle("⚡ Quick Setup");
    screen.addPreference(quickSetupCategory);

    mProtectionPresetPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_preset_title, R.string.self_control_preset_info));
    mProtectionPresetPreference.setTitle(R.string.self_control_preset_title);
    mProtectionPresetPreference.setKey("protection_preset");
    mProtectionPresetPreference.setSummary(R.string.self_control_preset_summary);
    mProtectionPresetPreference.setOnPreferenceClickListener(
        pref -> {
          showModifiablePresetDialog();
          return true;
        });
    quickSetupCategory.addPreference(mProtectionPresetPreference);

    // 3. DNS & Search Engine Filtering
    PreferenceCategory dnsSearchCategory = new PreferenceCategory(prefContext);
    dnsSearchCategory.setTitle("🌐 DNS & Search Engine Filtering");
    screen.addPreference(dnsSearchCategory);

    mPrivateDnsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_dns_title, R.string.self_control_dns_info));
    mPrivateDnsPreference.setTitle("Unified DNS Filtering (DoT & Browser DoH)");
    mPrivateDnsPreference.setKey("private_dns");
    mPrivateDnsPreference.setOnPreferenceClickListener(
        pref -> {
          showUnifiedDnsDialog();
          return true;
        });
    dnsSearchCategory.addPreference(mPrivateDnsPreference);

    if (SelfControlManager.isXiaomiDevice()) {
      Preference xiaomiPref = new Preference(prefContext);
      xiaomiPref.setKey("xiaomi_hardening_guide");
      xiaomiPref.setTitle("⚡ Xiaomi / HyperOS Compatibility Guide");
      xiaomiPref.setSummary("Tap for essential instructions to ensure Device Owner & Private DNS persistence on MIUI/HyperOS");
      xiaomiPref.setOnPreferenceClickListener(
          pref -> {
            showXiaomiOptimizationDialog();
            return true;
          });
      dnsSearchCategory.addPreference(xiaomiPref);
    }

    mSearchEnginePolicyPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_search_engine_title,
                    R.string.self_control_search_engine_info));
    mSearchEnginePolicyPreference.setTitle(R.string.self_control_search_engine_title);
    mSearchEnginePolicyPreference.setKey("search_engine_policy");
    mSearchEnginePolicyPreference.setOnPreferenceClickListener(
        pref -> {
          showSearchEnginePolicyDialog();
          return true;
        });
    dnsSearchCategory.addPreference(mSearchEnginePolicyPreference);

    mBrowserSafeSearchPreference =
        createBrowserSwitch(
            prefContext,
            SelfControlManager.getBrowserSafeSearchKey(),
            R.string.self_control_browser_safesearch_title,
            R.string.self_control_browser_safesearch_summary,
            R.string.self_control_browser_safesearch_info);
    dnsSearchCategory.addPreference(mBrowserSafeSearchPreference);

    mYouTubeRestrictedPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_browser_youtube_restrict_title,
                    R.string.self_control_browser_youtube_restrict_info));
    mYouTubeRestrictedPreference.setTitle(R.string.self_control_browser_youtube_restrict_title);
    mYouTubeRestrictedPreference.setKey("browser_youtube_restrict");
    mYouTubeRestrictedPreference.setOnPreferenceClickListener(
        pref -> {
          showYouTubeRestrictedModeDialog();
          return true;
        });
    dnsSearchCategory.addPreference(mYouTubeRestrictedPreference);

    // 4. Keyword, Domain & Content Scanner (Accessibility Guard)
    PreferenceCategory a11yCategory = new PreferenceCategory(prefContext);
    a11yCategory.setTitle("🔍 Keyword, Domain & Content Scanner");
    screen.addPreference(a11yCategory);

    mAccessibilityGuardPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_accessibility_status_title,
                    R.string.self_control_accessibility_status_info));
    mAccessibilityGuardPreference.setTitle("🛡️ Accessibility Guard & Anti-Tamper Lock");
    mAccessibilityGuardPreference.setKey("accessibility_guard");
    mAccessibilityGuardPreference.setOnPreferenceClickListener(
        pref -> {
          showAccessibilityGuardHubDialog();
          return true;
        });
    a11yCategory.addPreference(mAccessibilityGuardPreference);

    mBuiltinContentFilterPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_builtin_pack_title,
                    R.string.self_control_builtin_pack_info));
    mBuiltinContentFilterPreference.setTitle("🛡️ Built-in Keyword & Domain Filter (22,300+ Rules)");
    mBuiltinContentFilterPreference.setKey("builtin_content_filter");
    mBuiltinContentFilterPreference.setOnPreferenceClickListener(
        pref -> {
          showBuiltinContentFilterHubDialog();
          return true;
        });
    a11yCategory.addPreference(mBuiltinContentFilterPreference);

    mBlockedKeywordsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_keywords_title, R.string.self_control_keywords_info));
    mBlockedKeywordsPreference.setTitle("🚫 Custom Blocked Websites & On-Screen Keywords");
    mBlockedKeywordsPreference.setKey("blocked_keywords");
    mBlockedKeywordsPreference.setOnPreferenceClickListener(
        pref -> {
          showCustomWebsitesAndKeywordsHubDialog();
          return true;
        });
    a11yCategory.addPreference(mBlockedKeywordsPreference);

    mKeywordExemptAppsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_keyword_exempt_apps_title,
                    R.string.self_control_keyword_exempt_apps_info));
    mKeywordExemptAppsPreference.setTitle("✅ Whitelist & Safe App Exemptions");
    mKeywordExemptAppsPreference.setKey("keyword_exempt_apps");
    mKeywordExemptAppsPreference.setOnPreferenceClickListener(
        pref -> {
          showWhitelistAndSafeAppsHubDialog();
          return true;
        });
    a11yCategory.addPreference(mKeywordExemptAppsPreference);

    // 5. Browser & WebView Hardening
    PreferenceCategory browserCategory = new PreferenceCategory(prefContext);
    browserCategory.setTitle("🧭 Browser & WebView Hardening");
    screen.addPreference(browserCategory);

    mLockDefaultAppsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_lock_browser_title,
                    R.string.self_control_lock_browser_info));
    mLockDefaultAppsPreference.setTitle("🔒 Default Browser, Launcher & App Locks");
    mLockDefaultAppsPreference.setKey("lock_default_apps");
    mLockDefaultAppsPreference.setOnPreferenceClickListener(
        pref -> {
          showLockDefaultAppsDialog();
          return true;
        });
    browserCategory.addPreference(mLockDefaultAppsPreference);

    mBrowserIncognitoPreference =
        createBrowserSwitch(
            prefContext,
            SelfControlManager.getBrowserIncognitoKey(),
            R.string.self_control_browser_incognito_title,
            R.string.self_control_browser_incognito_summary,
            R.string.self_control_browser_incognito_info);
    browserCategory.addPreference(mBrowserIncognitoPreference);

    mBrowserHistoryPreference =
        createBrowserSwitch(
            prefContext,
            SelfControlManager.getBrowserLockHistoryKey(),
            R.string.self_control_browser_history_title,
            R.string.self_control_browser_history_summary,
            R.string.self_control_browser_history_info);
    browserCategory.addPreference(mBrowserHistoryPreference);

    mBrowserExtensionsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_browser_extensions_title,
                    R.string.self_control_browser_extensions_info));
    mBrowserExtensionsPreference.setTitle(R.string.self_control_browser_extensions_title);
    mBrowserExtensionsPreference.setKey("browser_extensions");
    mBrowserExtensionsPreference.setOnPreferenceClickListener(
        pref -> {
          showBrowserExtensionsDialog();
          return true;
        });
    browserCategory.addPreference(mBrowserExtensionsPreference);

    mBlockInAppBrowsersPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_smart_webview_title,
                    R.string.self_control_smart_webview_info));
    mBlockInAppBrowsersPreference.setTitle("🛡️ In-App Mini-Browser (WebView) Protection");
    mBlockInAppBrowsersPreference.setKey("block_in_app_browsers");
    mBlockInAppBrowsersPreference.setOnPreferenceClickListener(
        pref -> {
          showInAppWebViewShieldDialog();
          return true;
        });
    browserCategory.addPreference(mBlockInAppBrowsersPreference);

    // 6. Application Controls & Protected Apps
    PreferenceCategory appCategory = new PreferenceCategory(prefContext);
    appCategory.setTitle("📱 Application Controls & Protected Apps");
    screen.addPreference(appCategory);

    mInstallModePreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_install_mode_title,
                    R.string.self_control_install_mode_info));
    mInstallModePreference.setTitle(R.string.self_control_install_mode_title);
    mInstallModePreference.setKey("install_mode");
    mInstallModePreference.setOnPreferenceClickListener(
        pref -> {
          showInstallModeDialog();
          return true;
        });
    appCategory.addPreference(mInstallModePreference);

    mManageSuspendedAppsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_manage_suspended_title,
                    R.string.self_control_manage_suspended_info));
    mManageSuspendedAppsPreference.setTitle(R.string.self_control_manage_suspended_title);
    mManageSuspendedAppsPreference.setKey("manage_suspended_apps");
    mManageSuspendedAppsPreference.setOnPreferenceClickListener(
        pref -> {
          showManageSuspendedAppsDialog();
          return true;
        });
    appCategory.addPreference(mManageSuspendedAppsPreference);

    mManageHiddenAppsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_manage_hidden_title,
                    R.string.self_control_manage_hidden_info));
    mManageHiddenAppsPreference.setTitle(R.string.self_control_manage_hidden_title);
    mManageHiddenAppsPreference.setKey("manage_hidden_apps");
    mManageHiddenAppsPreference.setOnPreferenceClickListener(
        pref -> {
          showManageHiddenAppsDialog();
          return true;
        });
    appCategory.addPreference(mManageHiddenAppsPreference);

    mProtectedCompanionsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_companion_guardian_title,
                    R.string.self_control_companion_guardian_info));
    mProtectedCompanionsPreference.setTitle("🛡️ Protected Apps (Guardian Mode)");
    mProtectedCompanionsPreference.setKey("protected_companions");
    mProtectedCompanionsPreference.setOnPreferenceClickListener(
        pref -> {
          showProtectedCompanionsPicker();
          return true;
        });
    appCategory.addPreference(mProtectedCompanionsPreference);

    // 7. System & Network Anti-Tamper Armor
    PreferenceCategory armorCategory = new PreferenceCategory(prefContext);
    armorCategory.setTitle("🔒 System & Network Anti-Tamper Armor");
    screen.addPreference(armorCategory);

    mVpnSecurityPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_vpn_guard_title,
                    R.string.self_control_vpn_guard_info));
    mVpnSecurityPreference.setTitle(R.string.self_control_vpn_guard_title);
    mVpnSecurityPreference.setKey("vpn_security_guard");
    mVpnSecurityPreference.setOnPreferenceClickListener(
        pref -> {
          showVpnGuardDialog();
          return true;
        });
    armorCategory.addPreference(mVpnSecurityPreference);

    mDisallowSetTimePreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_CONFIG_DATE_TIME,
            R.string.self_control_disallow_set_time_title,
            R.string.self_control_disallow_set_time_summary,
            R.string.self_control_disallow_set_time_info,
            false);
    armorCategory.addPreference(mDisallowSetTimePreference);

    mDisallowAppsControlPreference =
        new InfoSwitchPreference(
            prefContext,
            false,
            () -> showAppsControlVsGuardianInfoDialog());
    mDisallowAppsControlPreference.setKey(UserManager.DISALLOW_APPS_CONTROL);
    mDisallowAppsControlPreference.setTitle("Disable App Control (All Apps OS-Wide)");
    mDisallowAppsControlPreference.setSummary(
        "Disables 'Force Stop' & 'Clear Storage' for ALL apps in Settings. For specific apps only, use 'Protected Apps (Guardian Mode)' above.");
    mDisallowAppsControlPreference.setOnPreferenceChangeListener(
        (p, newValue) -> {
          handleUserRestrictionToggle(
              UserManager.DISALLOW_APPS_CONTROL,
              "Disable App Control (All Apps)",
              (Boolean) newValue);
          return false;
        });
    armorCategory.addPreference(mDisallowAppsControlPreference);

    mDisallowSafeBootPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_SAFE_BOOT,
            R.string.self_control_disallow_safe_boot_title,
            R.string.self_control_disallow_safe_boot_summary,
            R.string.self_control_disallow_safe_boot_info,
            false);
    armorCategory.addPreference(mDisallowSafeBootPreference);

    mDisallowUnknownSourcesPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
            R.string.self_control_disallow_unknown_sources_title,
            R.string.self_control_disallow_unknown_sources_summary,
            R.string.self_control_disallow_unknown_sources_info,
            false);
    armorCategory.addPreference(mDisallowUnknownSourcesPreference);

    mBlockedSettingsSectionsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_settings_sections_title,
                    R.string.self_control_settings_sections_info));
    mBlockedSettingsSectionsPreference.setTitle(R.string.self_control_settings_sections_title);
    mBlockedSettingsSectionsPreference.setKey("blocked_settings_sections");
    mBlockedSettingsSectionsPreference.setOnPreferenceClickListener(
        pref -> {
          showBlockedSettingsSectionsDialog();
          return true;
        });
    armorCategory.addPreference(mBlockedSettingsSectionsPreference);

    if (Util.SDK_INT >= VERSION_CODES.M) {
      mDisallowNetworkResetPreference =
          createRestrictionSwitch(
              prefContext,
              UserManager.DISALLOW_NETWORK_RESET,
              R.string.self_control_disallow_network_reset_title,
              R.string.self_control_disallow_network_reset_summary,
              R.string.self_control_disallow_network_reset_info,
              false);
      armorCategory.addPreference(mDisallowNetworkResetPreference);
    }

    mDisallowConfigTetheringPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_CONFIG_TETHERING,
            R.string.self_control_disallow_tethering_title,
            R.string.self_control_disallow_tethering_summary,
            R.string.self_control_disallow_tethering_info,
            false);
    armorCategory.addPreference(mDisallowConfigTetheringPreference);
  }

  private InfoSwitchPreference createBrowserSwitch(
      Context prefContext, String policyKey, int titleRes, int summaryRes, int infoRes) {
    InfoSwitchPreference pref =
        new InfoSwitchPreference(prefContext, false, () -> showInfoDialog(titleRes, infoRes));
    pref.setKey(policyKey);
    pref.setTitle(titleRes);
    pref.setSummary(summaryRes);
    pref.setOnPreferenceChangeListener(
        (p, newValue) -> {
          handleBrowserPolicyToggle(policyKey, getString(titleRes), (Boolean) newValue);
          return false;
        });
    return pref;
  }

  private InfoSwitchPreference createRestrictionSwitch(
      Context prefContext,
      String restrictionKey,
      int titleRes,
      int summaryRes,
      int infoRes,
      boolean isHighLockoutDanger) {
    InfoSwitchPreference pref =
        new InfoSwitchPreference(
            prefContext, isHighLockoutDanger, () -> showInfoDialog(titleRes, infoRes));
    pref.setKey(restrictionKey);
    pref.setTitle(titleRes);
    pref.setSummary(summaryRes);
    pref.setOnPreferenceChangeListener(
        (p, newValue) -> {
          boolean enable = (Boolean) newValue;
          if (enable && isHighLockoutDanger) {
            showDangerConfirmationDialog(
                infoRes,
                () -> handleUserRestrictionToggle(restrictionKey, getString(titleRes), true));
          } else {
            handleUserRestrictionToggle(restrictionKey, getString(titleRes), enable);
          }
          return false;
        });
    return pref;
  }

  private void showInfoDialog(int titleRes, int messageRes) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle(titleRes)
        .setMessage(messageRes)
        .setPositiveButton(R.string.self_control_info_dialog_close, null)
        .show();
  }

  private void showWriteSecureSettingsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean granted = SelfControlManager.hasWriteSecureSettingsPermission(activity);
    final String adbCommand =
        "adb shell pm grant com.afwsamples.testdpc android.permission.WRITE_SECURE_SETTINGS";

    StringBuilder sb = new StringBuilder();
    sb.append("⚡ WRITE_SECURE_SETTINGS AUTHORITY:\n\n");
    if (granted) {
      sb.append("• Status: ✅ Granted (Privileged Auto-Recovery Active)\n\n");
      sb.append("• Protection Status:\n");
      sb.append(
          "  1. Silent Auto-Re-Enable: If Samsung Device Care, Xiaomi MIUI, or any task killer"
              + " stops the Accessibility Guard in the background, TestDPC restores it in < 5ms.\n");
      sb.append(
          "  2. Multi-Window UI Lock: Blocks accessing the Accessibility settings screen in"
              + " Settings.\n\n");
      sb.append("No further action required!");
    } else {
      sb.append("• Status: ⚠️ Not Granted (UI Lock & Fail-Safe App-Suspend active)\n\n");
      sb.append("• Why grant this?\n");
      sb.append(
          "  Allows TestDPC to silently restore the Accessibility Guard in < 5ms if an OEM battery cleaner (Samsung/Xiaomi) stops it in the background.\n\n");
      sb.append("• 1-Line Command (Run via Computer ADB or On-Device Wireless Debugging):\n");
      sb.append("  ").append(adbCommand).append("\n\n");
      sb.append("• Tamper-Proof Fail-Safe:\n");
      sb.append("  Even without this permission, if Accessibility is ever stopped, TestDPC immediately suspends all browsers until it is re-enabled!");
    }

    AlertDialog.Builder b =
        new AlertDialog.Builder(activity)
            .setTitle(R.string.self_control_lock_accessibility_title)
            .setMessage(sb.toString())
            .setPositiveButton("GOT IT", null);
    if (!granted) {
      b.setNeutralButton(
          "Copy Command",
          (dialog, which) -> {
            try {
              android.content.ClipboardManager clipboard =
                  (android.content.ClipboardManager)
                      activity.getSystemService(Context.CLIPBOARD_SERVICE);
              if (clipboard != null) {
                clipboard.setPrimaryClip(
                    android.content.ClipData.newPlainText("ADB Command", adbCommand));
                Toast.makeText(activity, "Copied ADB command to clipboard", Toast.LENGTH_SHORT).show();
              }
            } catch (Exception e) {
              Log.e(TAG, "Failed copying to clipboard", e);
            }
          });
    }
    b.show();
  }

  private void showDangerConfirmationDialog(int warningMessageRes, Runnable onConfirm) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_danger_confirm_title)
        .setIcon(android.R.drawable.ic_dialog_alert)
        .setMessage(warningMessageRes)
        .setPositiveButton(
            R.string.self_control_danger_confirm_enable_button,
            (dialog, which) -> onConfirm.run())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  @Override
  public void onResume() {
    super.onResume();
    if (getActivity() != null && getActivity().getActionBar() != null) {
      getActivity().getActionBar().setTitle(R.string.self_control_title);
    }
    SelfControlManager.reconcileSmartInstallPackages(getActivity());
    SelfControlManager.checkAndNotifyZeroDelay(getActivity());
    refreshAllUi();
    mUiHandler.removeCallbacks(mTickRunnable);
    mUiHandler.post(mTickRunnable);
  }

  @Override
  public void onPause() {
    super.onPause();
    mUiHandler.removeCallbacks(mTickRunnable);
  }

  @Override
  public boolean isAvailable(Context context) {
    return true;
  }

  private void refreshAllUi() {
    Context context = getActivity();
    if (context == null) {
      return;
    }

    if (mCooldownDelayPreference != null) {
      int delayMin = SelfControlManager.getDelayMinutes(context);
      if (delayMin == 0) {
        if (mDelayCategory != null) {
          mDelayCategory.setTitle("⚠️ CRITICAL SECURITY WARNING");
        }
        mCooldownDelayPreference.setTitle("🚨 NO COOLDOWN DELAY (0m Active)");
        mCooldownDelayPreference.setSummary(
            "UNPROTECTED: Protection policies can be disabled immediately with zero friction! Tap here to configure a cooldown delay (e.g. 1 hour, 24 hours).");
        mCooldownDelayPreference.setIcon(android.R.drawable.ic_dialog_alert);
      } else {
        if (mDelayCategory != null) {
          mDelayCategory.setTitle("🛡️ Self-Control Protection Status");
        }
        mCooldownDelayPreference.setTitle("🛡️ Cooldown Delay: " + formatMinutesLabel(delayMin) + " (Active)");
        int floorMin = SelfControlManager.getBaselineFloorMinutes(context);
        String floorText = floorMin > 0 ? (" • Floor: " + formatMinutesLabel(floorMin)) : "";
        mCooldownDelayPreference.setSummary(
            "ENFORCED: Any reduction in protection strictly requires waiting out "
                + formatMinutesLabel(delayMin)
                + floorText
                + ". Tap to adjust.");
        mCooldownDelayPreference.setIcon(android.R.drawable.ic_lock_lock);
      }
    }

    int installMode = SelfControlManager.getInstallMode(context);
    mInstallModePreference.setSummary(getInstallModeSummary(installMode));

    int suspendedCount = 0;
    int hiddenCount = 0;
    try {
      List<ApplicationInfo> apps =
          mPm.getInstalledApplications(PackageManager.GET_UNINSTALLED_PACKAGES);
      for (ApplicationInfo info : apps) {
        if (isPackageSuspendedSafe(info.packageName)) {
          suspendedCount++;
        }
        if (mDpm.isApplicationHidden(mAdminComponent, info.packageName)) {
          hiddenCount++;
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed querying package suspended/hidden counts", e);
    }
    if (mManageSuspendedAppsPreference != null) {
      mManageSuspendedAppsPreference.setSummary(
          getString(R.string.self_control_manage_suspended_summary, suspendedCount));
    }
    if (mManageHiddenAppsPreference != null) {
      mManageHiddenAppsPreference.setSummary(
          getString(R.string.self_control_manage_hidden_summary, hiddenCount));
    }

    // Browser & WebView
    mBrowserIncognitoPreference.setChecked(SelfControlManager.isBrowserIncognitoDisabled(context));
    mBrowserSafeSearchPreference.setChecked(SelfControlManager.isBrowserSafeSearchForced(context));
    if (mSearchEnginePolicyPreference != null) {
      mSearchEnginePolicyPreference.setSummary(SearchEngineCatalog.getModeSummary(context));
    }
    if (mYouTubeRestrictedPreference != null) {
      int ytMode = SelfControlManager.getYouTubeRestrictedMode(context);
      String ytSummary;
      switch (ytMode) {
        case SelfControlManager.YOUTUBE_RESTRICT_MODERATE:
          ytSummary = "Moderate (Hides all comments & filters 18+ mature videos)";
          break;
        case SelfControlManager.YOUTUBE_RESTRICT_STRICT:
          ytSummary = "Strict (⚠️ Aggressive — Hides comments & blocks many normal videos)";
          break;
        default:
          ytSummary = "Off (Unrestricted)";
          if (!TextUtils.isEmpty(SelfControlManager.getLockedPrivateDnsHost(context))) {
            ytSummary += " — Note: Upstream DNS may still restrict";
          }
          break;
      }
      mYouTubeRestrictedPreference.setSummary(ytSummary);
    }
    mBrowserHistoryPreference.setChecked(SelfControlManager.isBrowserHistoryLocked(context));
    if (mBuiltinContentFilterPreference != null) {
      boolean packEnabled = SelfControlManager.isBuiltinAdultPackEnabled(context);
      boolean domainAsKw = SelfControlManager.isBuiltinPackDomainsAsKeywordsEnabled(context);
      if (packEnabled) {
        int enabledSubPacks = 0;
        if (SelfControlManager.isPackSubAdultDomainsEnabled(context)) enabledSubPacks++;
        if (SelfControlManager.isPackSubPerformersEnabled(context)) enabledSubPacks++;
        if (SelfControlManager.isPackSubProxiesEnabled(context)) enabledSubPacks++;
        if (SelfControlManager.isPackSubAiNsfwEnabled(context)) enabledSubPacks++;
        if (SelfControlManager.isPackSubAnonViewersEnabled(context)) enabledSubPacks++;
        Set<String> ex = SelfControlManager.getBuiltinPackExceptionsSet(context);
        String scopeStr = domainAsKw ? "URLs + On-Screen Keywords" : "URL Visits Only";
        mBuiltinContentFilterPreference.setSummary(
            "✅ Enabled ("
                + scopeStr
                + " • "
                + enabledSubPacks
                + "/5 categories • "
                + ex.size()
                + " exceptions)");
      } else {
        mBuiltinContentFilterPreference.setSummary(
            "Off — 22,300+ adult keywords, performer names, proxies & domains. Tap to configure.");
      }
    }
    if (mBlockInAppBrowsersPreference != null) {
      boolean smartInject = SelfControlManager.isSmartWebViewEnforcementEnabled(context);
      boolean blockInApp = SelfControlManager.isBlockInAppBrowsersEnabled(context);
      Set<String> targeted = SelfControlManager.getBlockedInAppWebViewPackages(context);
      String injectStr =
          smartInject ? "Filter In-App Browsers: ✅ ON" : "Filter In-App Browsers: Off";
      String strictStr;
      if (!blockInApp) {
        strictStr = "Close Mini-Browsers: Off";
      } else if (targeted.isEmpty()) {
        strictStr = "Close Mini-Browsers: All Apps";
      } else {
        strictStr = "Close Mini-Browsers: " + targeted.size() + " App(s)";
      }
      mBlockInAppBrowsersPreference.setSummary(
          injectStr + " | " + strictStr + " (Tap to configure)");
    }
    if (mLockDefaultAppsPreference != null) {
      boolean locked = SelfControlManager.isLockDefaultBrowserEnabled(context);
      boolean unmanagedBlocked = SelfControlManager.isBlockUnmanagedBrowsersEnabled(context);
      Set<String> allowedEx = SelfControlManager.getAllowedUnmanagedBrowsers(context);
      StringBuilder sb = new StringBuilder();
      if (locked) {
        String bPkg = SelfControlManager.getLockedDefaultBrowserPackage(context);
        String bName = SelfControlManager.getAppLabel(context, bPkg);
        boolean exclusive = SelfControlManager.isExclusiveBrowserModeEnabled(context);
        boolean launcherLocked = SelfControlManager.isLockDefaultLauncherEnabled(context);
        sb.append("Browser: ").append(bName);
        if (exclusive) sb.append(" [Exclusive]");
        if (launcherLocked) sb.append(" • Launcher Locked");
      } else {
        sb.append("Default Browser Unlocked");
      }
      if (unmanagedBlocked) {
        sb.append(" • Unmanaged Blocked");
        if (!allowedEx.isEmpty()) {
          sb.append(" (").append(allowedEx.size()).append(" exception(s))");
        }
      }
      mLockDefaultAppsPreference.setSummary(sb.toString());
    }
    List<String> blockedUrls = SelfControlManager.getBrowserUrlBlocklist(context);
    if (mBrowserBlocklistPreference != null) {
      mBrowserBlocklistPreference.setSummary(
          blockedUrls.isEmpty()
              ? getString(R.string.self_control_browser_blocklist_empty)
              : TextUtils.join(", ", blockedUrls));
    }
    if (mBrowserExtensionsPreference != null) {
      List<String> customExts = SelfControlManager.getCustomBrowserExtensions(context);
      boolean plucky = SelfControlManager.isEdgePluckyEnforced(context);
      int count = customExts.size() + (plucky ? 1 : 0);
      mBrowserExtensionsPreference.setSummary(
          count == 0
              ? "None configured (Tap to select uBlock, Plucky, Blocksi, AdGuard, BlockSite)"
              : (count + " extension(s) enforced in Edge (Tap to edit)"));
    }

    // Private DNS
    if (mPrivateDnsPreference != null) {
      String dnsHost = SelfControlManager.getLockedPrivateDnsHost(context);
      String dohMode = SelfControlManager.getBrowserDohMode(context);
      String sysLabel;
      if (SelfControlManager.DNS_MODE_LOCKED_AUTOMATIC.equals(dnsHost)) {
        sysLabel = "Locked to Automatic";
      } else if (SelfControlManager.DNS_MODE_LOCKED_OFF.equals(dnsHost)) {
        sysLabel = "Locked to Off";
      } else if (TextUtils.isEmpty(dnsHost)) {
        sysLabel = "Unlocked";
      } else {
        sysLabel = dnsHost;
      }
      String browLabel = "off".equalsIgnoreCase(dohMode) ? "Off" : dohMode;
      String portalLabel =
          SelfControlManager.isCaptivePortalAssistActive(context)
              ? " | ✈️ Portal Sign-in Active"
              : "";
      mPrivateDnsPreference.setSummary(
          "System DoT: " + sysLabel + " | Browser DoH: " + browLabel + portalLabel + " (Tap to configure)");
    }

    // Optional Screen & In-App Content Guard
    if (mAccessibilityGuardPreference != null) {
      boolean serviceConfigured = SelfControlManager.isAccessibilityGuardServiceEnabled(context);
      boolean serviceConnected =
          com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService
              .isServiceConnected();
      boolean serviceActive = serviceConfigured && serviceConnected;
      if (serviceConfigured && !serviceConnected) {
        SelfControlManager.healStuckAccessibilityServices(context, false, "UI-ZombieDetected");
      }
      boolean locked = SelfControlManager.isLockAccessibilityInSettingsEnabled(context);
      if (serviceActive
          && !locked
          && !SelfControlManager.hasPendingChange(
              context, SelfControlManager.ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS)) {
        SelfControlManager.setLockAccessibilityInSettingsDirect(context, true);
        locked = true;
      }
      boolean hasAutoReEnable = SelfControlManager.hasWriteSecureSettingsPermission(context);
      String svcStatus =
          serviceActive
              ? "Service: ✅ Active"
              : (serviceConfigured ? "Service: 🔄 Re-binding" : "Service: ⚠️ Off");
      String lockStatus = locked ? "Settings Lock: ✅" : "Settings Lock: Off";
      String autoStatus = hasAutoReEnable ? "Silent Recovery: ✅" : "Silent Recovery: ADB Setup";
      mAccessibilityGuardPreference.setSummary(
          svcStatus + " | " + lockStatus + " | " + autoStatus);
    }
    if (mBlockedKeywordsPreference != null) {
      List<String> kws = SelfControlManager.getBlockedKeywords(context);
      List<String> urls = SelfControlManager.getBrowserUrlBlocklist(context);
      String urlStr =
          urls.isEmpty() ? "Websites: 0 blocked" : ("Websites: " + urls.size() + " blocked");
      String kwStr =
          kws.isEmpty() ? "Keywords: 0 blocked" : ("Keywords: " + kws.size() + " blocked");
      mBlockedKeywordsPreference.setSummary(
          urlStr + " • " + kwStr + " (Tap to add or edit)");
    }
    if (mKeywordExemptAppsPreference != null) {
      Set<String> ex = SelfControlManager.getBuiltinPackExceptionsSet(context);
      Set<String> exempt = SelfControlManager.getKeywordExemptPackages(context);
      String wlStr =
          ex.isEmpty()
              ? "Whitelist: 0 domains/words"
              : ("Whitelist: " + ex.size() + " domain/word exception(s)");
      String appStr =
          exempt.isEmpty()
              ? "Safe Apps: Default set"
              : ("Safe Apps: " + exempt.size() + " custom exempt");
      mKeywordExemptAppsPreference.setSummary(
          wlStr + " • " + appStr + " (Tap to manage or check 📋 Log)");
    }
    if (mProtectedCompanionsPreference != null) {
      Set<String> companions = SelfControlManager.getProtectedCompanionApps(context);
      if (companions.isEmpty()) {
        mProtectedCompanionsPreference.setSummary(
            "No apps protected yet (Tap to select apps & choose per-app protections: Uninstall, Force Stop, Permissions, Accessibility)");
      } else {
        mProtectedCompanionsPreference.setSummary(
            companions.size()
                + " app(s) protected in Guardian Mode — Tap to configure per-app protections or add apps");
      }
    }
    if (mBlockedEventsLogPreference != null) {
      List<SelfControlManager.BlockedEvent> logs =
          SelfControlManager.getBlockedEventsLog(context);
      int toastMode = SelfControlManager.getScreenBlockToastMode(context);
      String modeStr = "Standard";
      if (toastMode == SelfControlManager.TOAST_MODE_CUSTOM) modeStr = "Custom";
      else if (toastMode == SelfControlManager.TOAST_MODE_DIAGNOSTIC) modeStr = "Diagnostic Masked";
      else if (toastMode == SelfControlManager.TOAST_MODE_DISCREET) modeStr = "Discreet";
      else if (toastMode == SelfControlManager.TOAST_MODE_SILENT) modeStr = "Silent";
      mBlockedEventsLogPreference.setSummary(
          "Feedback: " + modeStr + " | " + logs.size() + " events logged. Tap to view or configure.");
    }
    if (mBlockedSettingsSectionsPreference != null) {
      List<String> secs = SelfControlManager.getBlockedSettingsSections(context);
      mBlockedSettingsSectionsPreference.setSummary(
          secs.isEmpty()
              ? getString(R.string.self_control_settings_sections_empty)
              : "Locked in Settings: " + TextUtils.join(", ", secs));
    }

    // Restrictions
    Bundle restrictions = mUserManager.getUserRestrictions();
    if (mVpnSecurityPreference != null) {
      String vpnMode = SelfControlManager.getVpnGuardMode(context);
      if (SelfControlManager.VPN_GUARD_MODE_ALWAYS_ON.equals(vpnMode)) {
        String alwaysPkg = SelfControlManager.getAlwaysOnVpnPackage(context);
        String label =
            (alwaysPkg != null)
                ? SelfControlManager.getAppLabel(context, alwaysPkg)
                : "Always-On";
        mVpnSecurityPreference.setSummary("Enforcing Always-On VPN with Lockdown (" + label + ")");
      } else if (SelfControlManager.VPN_GUARD_MODE_BLOCK_ALL.equals(vpnMode)) {
        mVpnSecurityPreference.setSummary("Block All Third-Party VPNs (DISALLOW_CONFIG_VPN)");
      } else {
        mVpnSecurityPreference.setSummary("Unlocked / Off (Standard VPN allowed)");
      }
    }
    mDisallowSetTimePreference.setChecked(
        restrictions.getBoolean(UserManager.DISALLOW_CONFIG_DATE_TIME, false));
    mDisallowSafeBootPreference.setChecked(
        restrictions.getBoolean(UserManager.DISALLOW_SAFE_BOOT, false));
    mDisallowUnknownSourcesPreference.setChecked(
        restrictions.getBoolean(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, false));
    if (mDisallowAppsControlPreference != null) {
      mDisallowAppsControlPreference.setChecked(
          restrictions.getBoolean(UserManager.DISALLOW_APPS_CONTROL, false));
    }
    if (mDisallowNetworkResetPreference != null) {
      mDisallowNetworkResetPreference.setChecked(
          restrictions.getBoolean(UserManager.DISALLOW_NETWORK_RESET, false));
    }
    if (mDisallowConfigTetheringPreference != null) {
      mDisallowConfigTetheringPreference.setChecked(
          restrictions.getBoolean(UserManager.DISALLOW_CONFIG_TETHERING, false));
    }

    SelfControlManager.triggerAutoBackupSync(context);

    refreshPendingChangesUi();
  }

  private void refreshPendingChangesUi() {
    Context context = getActivity();
    if (context == null || mPendingCategory == null) {
      return;
    }

    List<PendingChange> pendingList = SelfControlManager.getPendingChanges(context);
    long now = System.currentTimeMillis();
    Context prefContext = getPreferenceManager().getContext();

    if (pendingList.isEmpty()) {
      if (mPendingCategory.getPreferenceCount() != 1
          || !KEY_EMPTY_PENDING_PREF.equals(mPendingCategory.getPreference(0).getKey())) {
        mPendingCategory.removeAll();
        Preference emptyPref = new Preference(prefContext);
        emptyPref.setKey(KEY_EMPTY_PENDING_PREF);
        emptyPref.setTitle(R.string.self_control_no_pending_title);
        emptyPref.setSummary(R.string.self_control_no_pending_summary);
        emptyPref.setSelectable(false);
        mPendingCategory.addPreference(emptyPref);
      }
      return;
    }

    // Match existing preferences in-place to completely prevent view destroying / flickering
    java.util.Map<String, Preference> existingMap = new java.util.HashMap<>();
    for (int i = 0; i < mPendingCategory.getPreferenceCount(); i++) {
      Preference p = mPendingCategory.getPreference(i);
      if (p.getKey() != null) {
        existingMap.put(p.getKey(), p);
      }
    }

    Set<String> newKeys = new HashSet<>();
    for (PendingChange change : pendingList) {
      String key = "pending:" + change.id;
      newKeys.add(key);

      String summary;
      if (change.isReady(now)) {
        String expiresIn =
            SelfControlManager.formatDuration(change.getRemainingApplyWindowMillis(now));
        summary = getString(R.string.self_control_pending_ready_expiring_summary, expiresIn);
      } else {
        String remaining = SelfControlManager.formatDuration(change.getRemainingMillis(now));
        summary = getString(R.string.self_control_pending_waiting_summary, remaining);
      }

      Preference itemPref = existingMap.get(key);
      if (itemPref != null) {
        // In-place summary update — no flickering!
        if (!TextUtils.equals(itemPref.getTitle(), change.displayTitle)) {
          itemPref.setTitle(change.displayTitle);
        }
        if (!TextUtils.equals(itemPref.getSummary(), summary)) {
          itemPref.setSummary(summary);
        }
        itemPref.setOnPreferenceClickListener(
            p -> {
              showPendingChangeDialog(change);
              return true;
            });
      } else {
        // New item added
        Preference newPref = new Preference(prefContext);
        newPref.setKey(key);
        newPref.setTitle(change.displayTitle);
        newPref.setSummary(summary);
        newPref.setOnPreferenceClickListener(
            p -> {
              showPendingChangeDialog(change);
              return true;
            });
        mPendingCategory.addPreference(newPref);
      }
    }

    // Remove expired, cancelled, or placeholder items
    List<Preference> toRemove = new ArrayList<>();
    for (int i = 0; i < mPendingCategory.getPreferenceCount(); i++) {
      Preference p = mPendingCategory.getPreference(i);
      if (p.getKey() == null || !newKeys.contains(p.getKey())) {
        toRemove.add(p);
      }
    }
    for (Preference p : toRemove) {
      mPendingCategory.removePreference(p);
    }
  }

  private void showPendingChangeDialog(PendingChange change) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    long now = System.currentTimeMillis();
    boolean ready = change.isReady(now);

    AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(change.displayTitle);
    if (ready) {
      if (SelfControlManager.ACTION_TYPE_UNSUSPEND_APP.equals(change.actionType)) {
        int leaseMin = 0;
        try {
          leaseMin = Integer.parseInt(change.targetValue);
        } catch (Exception ignored) {
        }
        String leaseDesc =
            leaseMin > 0 ? (leaseMin + " minutes") : "Permanent / Unlimited";
        builder.setMessage(
            "This unsuspend request is ready to apply!\n\nTarget App: "
                + SelfControlManager.getAppLabel(activity, change.targetKey)
                + "\nConfigured Duration: "
                + leaseDesc
                + "\n\nTap 'Apply Now' to unsuspend the app.");
      } else {
        builder.setMessage(R.string.self_control_dialog_ready_message);
      }
      builder.setPositiveButton(
          R.string.self_control_apply_now_button,
          (dialog, which) -> {
            if (SelfControlManager.applyPendingChange(activity, change, false)) {
              Toast.makeText(
                      activity,
                      getString(R.string.self_control_applied_toast, change.displayTitle),
                      Toast.LENGTH_SHORT)
                  .show();
            } else {
              Toast.makeText(
                      activity, R.string.self_control_apply_failed_toast, Toast.LENGTH_SHORT)
                  .show();
            }
            refreshAllUi();
          });
    } else {
      String remaining = SelfControlManager.formatDuration(change.getRemainingMillis(now));
      String leaseInfo = "";
      if (SelfControlManager.ACTION_TYPE_UNSUSPEND_APP.equals(change.actionType)) {
        int leaseMin = 0;
        try {
          leaseMin = Integer.parseInt(change.targetValue);
        } catch (Exception ignored) {
        }
        leaseInfo =
            "\n\nConfigured Duration: "
                + (leaseMin > 0 ? (leaseMin + " minutes") : "Permanent / Unlimited");
      }
      builder.setMessage(
          getString(R.string.self_control_dialog_waiting_message, remaining) + leaseInfo);
      if (SelfControlManager.hasPartnerPasscode(activity)) {
        builder.setPositiveButton(
            R.string.self_control_passcode_override_button,
            (dialog, which) -> promptPartnerPasscodeToApply(change));
      }
    }

    builder
        .setNeutralButton(
            R.string.self_control_cancel_request_button,
            (dialog, which) -> {
              SelfControlManager.removePendingChange(activity, change.id);
              Toast.makeText(
                      activity, R.string.self_control_request_cancelled_toast, Toast.LENGTH_SHORT)
                  .show();
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void promptPartnerPasscodeToApply(PendingChange change) {
    Activity activity = getActivity();
    final EditText input = new EditText(activity);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    input.setHint("Enter Partner Passcode");

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_passcode_override_button)
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              if (SelfControlManager.verifyPartnerPasscode(
                  activity, input.getText().toString())) {
                if (SelfControlManager.applyPendingChange(activity, change, true)) {
                  Toast.makeText(
                          activity,
                          getString(R.string.self_control_applied_toast, change.displayTitle),
                          Toast.LENGTH_SHORT)
                      .show();
                }
                refreshAllUi();
              } else {
                Toast.makeText(activity, "Invalid Partner Passcode", Toast.LENGTH_SHORT).show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void confirmAndQueuePendingChange(
      String actionType,
      String targetKey,
      String targetValue,
      String displayTitle) {
    String pendingId = TextUtils.isEmpty(targetKey) ? actionType : (actionType + ":" + targetKey);
    confirmAndQueuePendingChange(pendingId, actionType, targetKey, targetValue, displayTitle);
  }

  private void confirmAndQueuePendingChange(
      String pendingId,
      String actionType,
      String targetKey,
      String targetValue,
      String displayTitle) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(context, actionType, targetKey);
    new AlertDialog.Builder(context)
        .setTitle("Queue Policy Change?")
        .setMessage(
            "Are you sure you want to queue this policy change with your "
                + delayMin
                + "-minute cooldown delay?\n\n• "
                + displayTitle)
        .setPositiveButton(
            "Queue Change",
            (d, w) -> {
              SelfControlManager.queuePendingChange(
                  context, pendingId, actionType, targetKey, targetValue, displayTitle);
              Toast.makeText(
                      context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                  .show();
              refreshAllUi();
            })
        .setNegativeButton(
            android.R.string.cancel,
            (d, w) -> {
              refreshAllUi();
            })
        .setOnCancelListener(
            d -> {
              refreshAllUi();
            })
        .show();
  }

  // --- Installation Control Mode (Off / Smart / Hard) ---

  private void showInstallModeDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }

    String[] modes = {
      getString(R.string.self_control_install_mode_off),
      getString(R.string.self_control_install_mode_smart),
      getString(R.string.self_control_install_mode_hard)
    };
    int currentMode = SelfControlManager.getInstallMode(activity);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_install_mode_title)
        .setSingleChoiceItems(
            modes,
            currentMode,
            (dialog, which) -> {
              dialog.dismiss();
              requestSetInstallMode(which);
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestSetInstallMode(int newMode) {
    Context context = getActivity();
    int currentMode = SelfControlManager.getInstallMode(context);
    if (newMode == currentMode) {
      SelfControlManager.removePendingChange(
          context, SelfControlManager.ACTION_TYPE_SET_INSTALL_MODE);
      refreshAllUi();
      return;
    }

    boolean isTightening = newMode > currentMode;
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMinutes = SelfControlManager.getDelayMinutes(context);

    if ((isTightening && instantAllowed) || delayMinutes == 0) {
      SelfControlManager.setInstallModeDirect(context, newMode);
      Toast.makeText(
              context,
              getString(
                  R.string.self_control_install_mode_updated_toast, getInstallModeSummary(newMode)),
              Toast.LENGTH_SHORT)
          .show();
    } else {
      String title =
          getString(
              R.string.self_control_pending_install_mode_title, getInstallModeSummary(newMode));
      SelfControlManager.queuePendingChange(
          context,
          SelfControlManager.ACTION_TYPE_SET_INSTALL_MODE,
          SelfControlManager.ACTION_TYPE_SET_INSTALL_MODE,
          "",
          String.valueOf(newMode),
          title);
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
  }


  // --- Browser & Android System WebView Hardening ---

  private void handleBrowserPolicyToggle(String policyKey, String policyTitle, boolean enable) {
    Context context = getActivity();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_BROWSER_POLICY, policyKey);
    String pendingId = SelfControlManager.ACTION_TYPE_SET_BROWSER_POLICY + ":" + policyKey;

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBrowserPolicyBooleanDirect(context, policyKey, enable);
      refreshAllUi();
    } else {
      String title =
          enable
              ? getString(R.string.self_control_pending_enable_restriction, policyTitle)
              : getString(R.string.self_control_pending_disable_restriction, policyTitle);
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BROWSER_POLICY,
          policyKey,
          String.valueOf(enable),
          title);
    }
  }

  private void showSearchEnginePolicyDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int currentMode = SearchEngineCatalog.getSearchEngineMode(activity);
    String[] modes =
        new String[] {
          "🌐 Unrestricted (All search engines accessible)",
          "🛡️ Block Alternative Engines (Blocks 720+ obscure/proxy search engines; major engines allowed)",
          "🔒 Strict Allowlist (Only selected search engines allowed; all others blocked)"
        };

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_search_engine_title)
        .setSingleChoiceItems(
            modes,
            currentMode,
            (dialog, which) -> {
              dialog.dismiss();
              if (which != currentMode) {
                handleSearchEngineModeChange(which);
              } else if (which == SearchEngineCatalog.MODE_STRICT_ALLOWLIST) {
                showAllowedSearchEnginesPicker();
              }
            })
        .setNeutralButton(
            "Select Allowed Engines",
            (dialog, which) -> {
              showAllowedSearchEnginesPicker();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void handleSearchEngineModeChange(int newMode) {
    Activity activity = getActivity();
    if (activity == null) return;
    int currentMode = SearchEngineCatalog.getSearchEngineMode(activity);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_SEARCH_ENGINE_MODE, "");

    // Tightening: higher mode (more restrictive: Unrestricted < Block Alternatives < Strict Allowlist)
    if ((newMode > currentMode && instantAllowed) || delayMin == 0) {
      SearchEngineCatalog.setSearchEngineModeDirect(activity, newMode);
      Toast.makeText(
              activity, "Search engine policy updated immediately.", Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
      if (newMode == SearchEngineCatalog.MODE_STRICT_ALLOWLIST) {
        showAllowedSearchEnginesPicker();
      }
    } else {
      String modeName =
          newMode == SearchEngineCatalog.MODE_UNRESTRICTED
              ? "Unrestricted"
              : (newMode == SearchEngineCatalog.MODE_BLOCK_ALTERNATIVES
                  ? "Block Alternative Engines"
                  : "Strict Allowlist");
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_SEARCH_ENGINE_MODE,
          "",
          String.valueOf(newMode),
          "Change Search Engine Mode to " + modeName);
    }
  }

  private void showAllowedSearchEnginesPicker() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SearchEngineCatalog.MajorEngine[] engines = SearchEngineCatalog.MAJOR_ENGINES;
    String[] names = new String[engines.length];
    boolean[] checked = new boolean[engines.length];
    Set<String> currentlyAllowed = SearchEngineCatalog.getAllowedMajorEngineIds(activity);

    for (int i = 0; i < engines.length; i++) {
      names[i] = engines[i].displayName + " (" + engines[i].domains[0] + ")";
      checked[i] = currentlyAllowed.contains(engines[i].id);
    }

    new AlertDialog.Builder(activity)
        .setTitle("Approved Search Engines")
        .setMultiChoiceItems(
            names,
            checked,
            (dialog, which, isChecked) -> {
              checked[which] = isChecked;
            })
        .setPositiveButton(
            "Save",
            (dialog, which) -> {
              Set<String> newAllowed = new HashSet<>();
              for (int i = 0; i < engines.length; i++) {
                if (checked[i]) {
                  newAllowed.add(engines[i].id);
                }
              }
              handleAllowedSearchEnginesChange(newAllowed);
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void handleAllowedSearchEnginesChange(Set<String> newAllowed) {
    Activity activity = getActivity();
    if (activity == null) return;
    Set<String> currentlyAllowed = SearchEngineCatalog.getAllowedMajorEngineIds(activity);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_ALLOWED_SEARCH_ENGINES, "");

    // Tightening: only removing engines (newAllowed is subset of currentlyAllowed)
    boolean isTightening = currentlyAllowed.containsAll(newAllowed);
    if ((isTightening && instantAllowed) || delayMin == 0) {
      SearchEngineCatalog.setAllowedMajorEngineIdsDirect(activity, newAllowed);
      Toast.makeText(
              activity, "Allowed search engines updated immediately.", Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_ALLOWED_SEARCH_ENGINES,
          "",
          TextUtils.join(",", newAllowed),
          "Update Allowed Search Engines (" + newAllowed.size() + " engines allowed)");
    }
  }

  private interface DialogSwitchListener {
    void onChanged(boolean isChecked);
  }

  private LinearLayout createDialogSwitchRow(
      Activity activity,
      String title,
      String subtitle,
      boolean initialChecked,
      DialogSwitchListener listener) {
    return createDialogSwitchRow(
        activity,
        title,
        subtitle,
        initialChecked,
        listener != null
            ? (android.widget.CompoundButton.OnCheckedChangeListener)
                (btn, isChecked) -> listener.onChanged(isChecked)
            : null);
  }

  private LinearLayout createDialogSwitchRow(
      Activity activity,
      String title,
      String subtitle,
      boolean initialChecked,
      android.widget.CompoundButton.OnCheckedChangeListener listener) {
    float density = activity.getResources().getDisplayMetrics().density;
    LinearLayout row = new LinearLayout(activity);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    int padH = (int) (14 * density);
    int padV = (int) (10 * density);
    row.setPadding(padH, padV, padH, padV);
    row.setBackgroundColor(0xFFF5F8FA);
    LinearLayout.LayoutParams rowParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    rowParams.bottomMargin = (int) (8 * density);
    row.setLayoutParams(rowParams);

    LinearLayout textCol = new LinearLayout(activity);
    textCol.setOrientation(LinearLayout.VERTICAL);
    LinearLayout.LayoutParams textColParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    textColParams.rightMargin = (int) (10 * density);
    textCol.setLayoutParams(textColParams);

    TextView titleView = new TextView(activity);
    titleView.setText(title);
    titleView.setTextSize(15f);
    titleView.setTextColor(0xFF1A237E);
    titleView.setTypeface(null, android.graphics.Typeface.BOLD);
    textCol.addView(titleView);

    if (!TextUtils.isEmpty(subtitle)) {
      TextView subView = new TextView(activity);
      subView.setText(subtitle);
      subView.setTextSize(12.5f);
      subView.setTextColor(0xFF455A64);
      textCol.addView(subView);
    }

    final android.widget.Switch sw = new android.widget.Switch(activity);
    sw.setChecked(initialChecked);
    sw.setTextOn("ON");
    sw.setTextOff("OFF");
    sw.setShowText(false);
    if (listener != null) {
      sw.setOnCheckedChangeListener(listener);
    }
    row.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));

    row.addView(textCol);
    row.addView(sw);
    row.setTag(sw);
    return row;
  }

  private void showAppsControlVsGuardianInfoDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("Global vs Per-App Control Lock")
        .setMessage(
            "• Global Switch (Disable App Control):\n"
                + "Uses Android's OS-wide DISALLOW_APPS_CONTROL restriction, which greys out 'Force Stop' and 'Clear Storage / Clear Data' for ALL apps on your phone.\n\n"
                + "• Per-App Switch (Protected Apps — Guardian Mode):\n"
                + "If you only want to block 'Force Stop', 'Clear Storage', or 'Uninstall' for SPECIFIC apps (such as companion blockers, study tools, or browsers) while leaving normal apps untouched, use 'Protected Apps (Guardian Mode)' instead!")
        .setPositiveButton(android.R.string.ok, null)
        .setNeutralButton(
            "Open Protected Apps (Guardian Mode)",
            (d, w) -> showProtectedCompanionsPicker())
        .show();
  }

  private void showUrlBlocklistDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    float density = activity.getResources().getDisplayMetrics().density;
    int pad = (int) (16 * density);

    ScrollView scroll = new ScrollView(activity);
    LinearLayout container = new LinearLayout(activity);
    container.setOrientation(LinearLayout.VERTICAL);
    container.setPadding(pad, pad / 2, pad, 0);
    scroll.addView(container);

    TextView infoText = new TextView(activity);
    infoText.setText(
        "Enter domains or URL paths to block (one per line or comma-separated):\n"
            + "• Root domains: example.com (blocks subdomains too)\n"
            + "• Specific paths: reddit.com/r/shorts\n"
            + "• Audit Logging: Blocked visits are automatically recorded in CoreDPC's Blocked Events Audit Log.");
    infoText.setTextSize(13f);
    infoText.setTextColor(0xFF37474F);
    container.addView(infoText);

    final boolean[] asKeywordsState = {
      SelfControlManager.isUrlBlocklistAsKeywordsEnabled(activity)
    };
    LinearLayout kwSwitchRow =
        createDialogSwitchRow(
            activity,
            "Also Block Domain Names as On-Screen Keywords",
            "When ON: adding 'reddit.com' also blocks the word 'reddit' on screen across apps.\nWhen OFF: only blocks when visited as a URL/domain in browsers & apps.",
            asKeywordsState[0],
            (btn, isChecked) -> asKeywordsState[0] = isChecked);
    LinearLayout.LayoutParams kwParams =
        (LinearLayout.LayoutParams) kwSwitchRow.getLayoutParams();
    kwParams.topMargin = (int) (10 * density);
    container.addView(kwSwitchRow);

    final EditText input = new EditText(activity);
    input.setMinLines(4);
    input.setHint("e.g. reddit.com/r/shorts, twitter.com, *.badsite.com");
    input.setText(SelfControlManager.getBrowserUrlBlocklistRaw(activity));
    container.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_browser_blocklist_title)
        .setView(scroll)
        .setPositiveButton(
            "Save & Apply",
            (dialog, which) -> {
              boolean prevKw = SelfControlManager.isUrlBlocklistAsKeywordsEnabled(activity);
              if (asKeywordsState[0] != prevKw) {
                SelfControlManager.setUrlBlocklistAsKeywordsDirect(activity, asKeywordsState[0]);
              }
              requestUpdateUrlBlocklist(input.getText().toString());
            })
        .setNeutralButton(
            "Append .txt File…",
            (dialog, which) -> {
              Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
              intent.addCategory(Intent.CATEGORY_OPENABLE);
              intent.setType("text/*");
              startActivityForResult(intent, REQUEST_CODE_IMPORT_URLS_FILE);
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestUpdateUrlBlocklist(String newRaw) {
    Context context = getActivity();
    List<String> currentList = SelfControlManager.getBrowserUrlBlocklist(context);
    Set<String> newSet = new HashSet<>();
    StringBuilder sanitized = new StringBuilder();
    for (String part : newRaw.split("[,\\n\\r]+")) {
      String trimmed = part.trim();
      if (!trimmed.isEmpty() && !trimmed.startsWith("#") && !trimmed.startsWith("//")) {
        // Strip http:// or https:// if entered
        if (trimmed.startsWith("https://")) {
          trimmed = trimmed.substring(8);
        } else if (trimmed.startsWith("http://")) {
          trimmed = trimmed.substring(7);
        }
        // Strip trailing slash on simple hostnames
        if (trimmed.endsWith("/") && !trimmed.contains("/*")) {
          trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (!trimmed.isEmpty()) {
          newSet.add(trimmed);
          if (sanitized.length() > 0) {
            sanitized.append("\n");
          }
          sanitized.append(trimmed);
        }
      }
    }
    String cleanRaw = sanitized.toString();
    boolean isTightening = newSet.containsAll(currentList);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin = SelfControlManager.getDelayMinutes(context);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBrowserUrlBlocklistDirect(context, cleanRaw);
      Toast.makeText(context, "Browser & WebView URL blocklist updated", Toast.LENGTH_SHORT)
          .show();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_URL_BLOCKLIST,
          "",
          cleanRaw,
          getString(R.string.self_control_pending_url_blocklist));
    }
    refreshAllUi();
  }

  private void showBrowserHelpDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("Supported Browsers & Engine Hardening")
        .setMessage(
            "🛡️ Supported Managed Browsers & Features:\n\n"
                + "1. Microsoft Edge (com.microsoft.emmx) [RECOMMENDED]\n"
                + "• Full Enterprise URLBlocklist & URLBlacklist\n"
                + "• Disable Incognito / InPrivate & Lock Browsing History\n"
                + "• Google SafeSearch & Strict YouTube Restrictions\n"
                + "• Chromium DNS-over-HTTPS (DoH)\n"
                + "• Enterprise Extension Enforcement (Plucky Lite & custom extensions)\n\n"
                + "2. Google Chrome (com.android.chrome, Beta, Dev, Canary)\n"
                + "• Full Enterprise URLBlocklist, SafeSearch, Incognito Lock, DoH\n"
                + "• Note: Chrome for Android does not support browser extensions\n\n"
                + "3. Brave Browser & Cromite\n"
                + "• URLBlocklist & SafeSearch\n\n"
                + "4. Android System WebView\n"
                + "• Injected into all apps hosting WebViews via 'com.android.browser:' prefixes\n\n"
                + "💡 Note on Other Browsers:\n"
                + "Non-Chromium browsers (Firefox, DuckDuckGo) or browsers with built-in VPN/proxy bypasses (Opera Mini, Tor, Aloha) ignore Android managed configurations. Enable 'Auto-Block Unmanaged & Proxy Browsers' to suspend them automatically.")
        .setPositiveButton(android.R.string.ok, null)
        .show();
  }

  private static final String[] DNS_PROVIDER_DROPDOWN_NAMES = {
    "CleanBrowsing Family (Adult + SafeSearch + YouTube Moderate)",
    "CleanBrowsing Adult (Adult Block only — YouTube Normal)",
    "AdGuard Family (Ads + Adult + SafeSearch + YouTube Moderate)",
    "Cloudflare 1.1.1.3 Family (Malware & Adult — YouTube Normal)",
    "Mullvad Family (Privacy + Ad, Malware & Adult Block)",
    "Control D Family (Malware, Phishing & Adult Block)",
    "Custom DNS Host & DoH URL…"
  };

  private static final String[] DNS_PROVIDER_DOT_HOSTS = {
    "family-filter-dns.cleanbrowsing.org",
    "adult-filter-dns.cleanbrowsing.org",
    "family.adguard-dns.com",
    "family.cloudflare-dns.com",
    "family.dns.mullvad.net",
    "family.freedns.controld.com",
    "CUSTOM"
  };

  private static final String[] DNS_PROVIDER_DOH_TEMPLATES = {
    "https://doh.cleanbrowsing.org/doh/family-filter{?dns}",
    "https://doh.cleanbrowsing.org/doh/adult-filter{?dns}",
    "https://dns.adguard.com/dns-query",
    "https://family.cloudflare-dns.com/dns-query",
    "https://family.dns.mullvad.net/dns-query",
    "https://freedns.controld.com/family",
    "CUSTOM"
  };

  private void showUnifiedDnsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    float density = activity.getResources().getDisplayMetrics().density;
    int pad = (int) (16 * density);

    ScrollView scroll = new ScrollView(activity);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(pad, pad / 2, pad, pad / 2);
    scroll.addView(root);

    String currentHost = SelfControlManager.getLockedPrivateDnsHost(activity);
    String currentDohTemplate = SelfControlManager.getBrowserDohTemplate(activity);

    TextView modeTitle = new TextView(activity);
    modeTitle.setText("1. Select DNS Security Mode:");
    modeTitle.setTypeface(null, android.graphics.Typeface.BOLD);
    modeTitle.setTextColor(0xFF1A237E);
    modeTitle.setTextSize(14f);
    root.addView(modeTitle);

    final RadioGroup modeGroup = new RadioGroup(activity);
    modeGroup.setOrientation(RadioGroup.VERTICAL);

    final RadioButton rbUnlocked = new RadioButton(activity);
    rbUnlocked.setText("🔓 Leave Unlocked (Standard Android Default)");
    rbUnlocked.setId(View.generateViewId());
    modeGroup.addView(rbUnlocked);

    final RadioButton rbLockOff = new RadioButton(activity);
    rbLockOff.setText("🔒 Lock Private DNS to Off (Disabled — Anti-Tamper)");
    rbLockOff.setId(View.generateViewId());
    modeGroup.addView(rbLockOff);

    final RadioButton rbLockAuto = new RadioButton(activity);
    rbLockAuto.setText("🔒 Lock Private DNS to Automatic (Opportunistic DoT)");
    rbLockAuto.setId(View.generateViewId());
    modeGroup.addView(rbLockAuto);

    final RadioButton rbProvider = new RadioButton(activity);
    rbProvider.setText("🛡️ Lock to Filtering DNS Provider (Choose below):");
    rbProvider.setId(View.generateViewId());
    modeGroup.addView(rbProvider);

    root.addView(modeGroup);

    // Provider Dropdown Container (Chrome-style Spinner)
    final LinearLayout providerSection = new LinearLayout(activity);
    providerSection.setOrientation(LinearLayout.VERTICAL);
    providerSection.setPadding(
        (int) (12 * density), (int) (8 * density), (int) (12 * density), (int) (8 * density));
    providerSection.setBackgroundColor(0xFFF0F4F8);
    LinearLayout.LayoutParams provParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    provParams.topMargin = (int) (6 * density);
    provParams.bottomMargin = (int) (10 * density);
    providerSection.setLayoutParams(provParams);

    TextView spinnerLabel = new TextView(activity);
    spinnerLabel.setText("DNS Provider (Dropdown):");
    spinnerLabel.setTextSize(12.5f);
    spinnerLabel.setTypeface(null, android.graphics.Typeface.BOLD);
    spinnerLabel.setTextColor(0xFF37474F);
    providerSection.addView(spinnerLabel);

    final Spinner providerSpinner = new Spinner(activity);
    ArrayAdapter<String> spinnerAdapter =
        new ArrayAdapter<>(
            activity, android.R.layout.simple_spinner_item, DNS_PROVIDER_DROPDOWN_NAMES);
    spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    providerSpinner.setAdapter(spinnerAdapter);
    providerSection.addView(providerSpinner);

    // Custom DNS inputs (shown when "Custom DNS Host & DoH URL…" is selected in the dropdown)
    final LinearLayout customInputsContainer = new LinearLayout(activity);
    customInputsContainer.setOrientation(LinearLayout.VERTICAL);
    customInputsContainer.setPadding(0, (int) (8 * density), 0, 0);

    final EditText dotInput = new EditText(activity);
    dotInput.setHint("System DoT Hostname (e.g. abc.dns.nextdns.io)");
    customInputsContainer.addView(dotInput);

    final EditText dohInput = new EditText(activity);
    dohInput.setHint("Browser DoH URL (e.g. https://dns.nextdns.io/abc)");
    customInputsContainer.addView(dohInput);

    providerSection.addView(customInputsContainer);
    root.addView(providerSection);

    // Determine initial radio & dropdown selection
    int matchedProviderIdx = 0;
    if (TextUtils.isEmpty(currentHost)) {
      rbUnlocked.setChecked(true);
    } else if (SelfControlManager.DNS_MODE_LOCKED_OFF.equals(currentHost)) {
      rbLockOff.setChecked(true);
    } else if (SelfControlManager.DNS_MODE_LOCKED_AUTOMATIC.equals(currentHost)) {
      rbLockAuto.setChecked(true);
    } else {
      rbProvider.setChecked(true);
      matchedProviderIdx = 6; // default to Custom if not in preset list
      for (int i = 0; i < 6; i++) {
        if (DNS_PROVIDER_DOT_HOSTS[i].equalsIgnoreCase(currentHost)) {
          matchedProviderIdx = i;
          break;
        }
      }
      if (matchedProviderIdx == 6) {
        dotInput.setText(currentHost);
        dohInput.setText(currentDohTemplate);
      }
    }
    providerSpinner.setSelection(matchedProviderIdx);
    customInputsContainer.setVisibility(matchedProviderIdx == 6 ? View.VISIBLE : View.GONE);
    providerSection.setVisibility(rbProvider.isChecked() ? View.VISIBLE : View.GONE);

    modeGroup.setOnCheckedChangeListener(
        (group, checkedId) -> {
          providerSection.setVisibility(
              checkedId == rbProvider.getId() ? View.VISIBLE : View.GONE);
        });

    providerSpinner.setOnItemSelectedListener(
        new android.widget.AdapterView.OnItemSelectedListener() {
          @Override
          public void onItemSelected(
              android.widget.AdapterView<?> parent, View view, int position, long id) {
            customInputsContainer.setVisibility(position == 6 ? View.VISIBLE : View.GONE);
          }

          @Override
          public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });

    // 2. Unified Synchronization Info
    TextView syncInfo = new TextView(activity);
    syncInfo.setText(
        "🔒 Unified Enforcement: Applying a DNS policy automatically synchronizes both Android System Private DNS (DoT across all apps) and Browser Secure DNS (DoH in Chrome, Edge, Brave & WebViews) together.");
    syncInfo.setTextSize(12.5f);
    syncInfo.setTextColor(0xFF455A64);
    root.addView(syncInfo);

    // 3. Separate Public Wi-Fi / Captive Portal Assist Section
    View divider = new View(activity);
    divider.setBackgroundColor(0xFFCFD8DC);
    LinearLayout.LayoutParams divParams =
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (1 * density));
    divParams.topMargin = (int) (12 * density);
    divParams.bottomMargin = (int) (10 * density);
    root.addView(divider, divParams);

    android.widget.Button portalBtn = new android.widget.Button(activity);
    portalBtn.setText("✈️ Public Wi-Fi / Captive Portal Sign-in Assist…");
    portalBtn.setAllCaps(false);
    root.addView(portalBtn);

    final AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle("Unified DNS Filtering (DoT & DoH)")
            .setView(scroll)
            .setPositiveButton(
                "Apply DNS Policy",
                (d, w) -> {
                  String targetDotHost;
                  String targetDohMode;
                  String targetDohTemplate;

                  int checkedId = modeGroup.getCheckedRadioButtonId();
                  if (checkedId == rbUnlocked.getId()) {
                    targetDotHost = "";
                    targetDohMode = "off";
                    targetDohTemplate = "";
                  } else if (checkedId == rbLockOff.getId()) {
                    targetDotHost = SelfControlManager.DNS_MODE_LOCKED_OFF;
                    targetDohMode = "off";
                    targetDohTemplate = "";
                  } else if (checkedId == rbLockAuto.getId()) {
                    targetDotHost = SelfControlManager.DNS_MODE_LOCKED_AUTOMATIC;
                    targetDohMode = "off";
                    targetDohTemplate = "";
                  } else {
                    int pos = providerSpinner.getSelectedItemPosition();
                    if (pos == 6) {
                      targetDotHost = dotInput.getText().toString().trim();
                      targetDohTemplate = dohInput.getText().toString().trim();
                      targetDohMode = TextUtils.isEmpty(targetDohTemplate) ? "off" : "secure";
                    } else {
                      targetDotHost = DNS_PROVIDER_DOT_HOSTS[pos];
                      targetDohTemplate = DNS_PROVIDER_DOH_TEMPLATES[pos];
                      targetDohMode = "secure";
                    }
                  }

                  if (Util.SDK_INT >= VERSION_CODES.Q) {
                    requestSetPrivateDnsHost(targetDotHost);
                  }
                  requestSetBrowserDoh(targetDohMode, targetDohTemplate);
                })
            .setNegativeButton(android.R.string.cancel, null)
            .create();

    portalBtn.setOnClickListener(
        v -> {
          dialog.dismiss();
          showCaptivePortalAssistInfoDialog();
        });

    dialog.show();
  }

  private void showCaptivePortalAssistInfoDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("✈️ Public Wi-Fi / Captive Portal Assist")
        .setMessage(
            "What this does:\n"
                + "When you connect to a hotel, airport, café, or campus Wi-Fi that requires a web login screen ('Captive Portal'), strict Private DNS can prevent the login page from opening.\n\n"
                + "🛡️ Why this CANNOT be used as a bypass:\n"
                + "1. Hardware Portal Verification: CoreDPC checks Android's ConnectivityManager before activating. If you are on mobile data or your Wi-Fi ALREADY has working internet access (NET_CAPABILITY_VALIDATED), Captive Portal Assist refuses to activate!\n"
                + "2. Instant Snap-Back: The millisecond you finish signing into the Wi-Fi portal and internet becomes active, CoreDPC immediately re-locks your Filtering DNS host.\n"
                + "3. Failsafe Timeout: If you abandon the login page without signing in, it automatically re-locks after 3 minutes.")
        .setPositiveButton(
            "Verify Wi-Fi & Open Portal Login",
            (d, w) -> {
              if (Util.SDK_INT >= VERSION_CODES.Q) {
                SelfControlManager.startManualCaptivePortalAssist(activity);
                refreshAllUi();
              } else {
                Toast.makeText(activity, "Requires Android 10+", Toast.LENGTH_SHORT).show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestSetBrowserDoh(String mode, String template) {
    Context context = getActivity();
    int delayMin = SelfControlManager.getDelayMinutes(context);
    String currentMode = SelfControlManager.getBrowserDohMode(context);
    String currentTemplate = SelfControlManager.getBrowserDohTemplate(context);
    boolean wasOff = "off".equalsIgnoreCase(currentMode) || TextUtils.isEmpty(currentTemplate);
    boolean isTightening = wasOff && !"off".equalsIgnoreCase(mode) && !TextUtils.isEmpty(template);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBrowserDohDirect(context, mode, template);
      Toast.makeText(context, "Chromium DNS-over-HTTPS updated", Toast.LENGTH_SHORT).show();
      refreshAllUi();
    } else {
      try {
        JSONObject obj = new JSONObject();
        obj.put("mode", mode);
        obj.put("template", template);
        String title = "Update / Change Chromium DNS-over-HTTPS";
        SelfControlManager.queuePendingChange(
            context,
            SelfControlManager.ACTION_TYPE_SET_BROWSER_DOH,
            SelfControlManager.ACTION_TYPE_SET_BROWSER_DOH,
            "",
            obj.toString(),
            title);
        Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
            .show();
        refreshAllUi();
      } catch (JSONException e) {
        Log.w(TAG, "Failed serializing DoH config", e);
      }
    }
  }

  private static final String EXT_ID_UBLOCK = "odfafepnkmbhccpbejgmiehpchacaeak";
  private static final String EXT_ID_PLUCKY = "mbiehjpcjnckjbpegnahbjgeddpmeigj";
  private static final String EXT_ID_BLOCKSI = "celjchjgliegnlalhjegfcaacphgdkij";
  private static final String EXT_ID_ADGUARD = "pdffkfellgipmehijdggdmepdgocfagm";
  private static final String EXT_ID_BLOCKSITE = "eiimnmioipafhlfdhaibofhlflcfnmim";
  private static final String EXT_STORE_URL_EDGE =
      "https://edge.microsoft.com/extensionwebstorebase/v1/crx";
  private static final String EXT_STORE_URL_CHROME =
      "https://clients2.google.com/service/update2/crx";

  private void showBrowserExtensionsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] curatedNames = {
      "uBlock Origin (Ultra-Fast Content & Script Blocker)",
      "Plucky Lite (Strict Content & Image Accountability)",
      "Blocksi AI Web Filter (Real-Time AI Web & YouTube Filter)",
      "AdGuard AdBlocker (Ad & Sensitive Content Filter)",
      "BlockSite (Website & Keyword Blocker)"
    };

    String currentRaw = SelfControlManager.getCustomBrowserExtensionsRaw(activity);
    boolean pluckyActive =
        SelfControlManager.isEdgePluckyEnforced(activity)
            || currentRaw.contains(EXT_ID_PLUCKY)
            || currentRaw.contains("mbiehjpcjnckjbpegnahbjgeddpmeigj");
    boolean ublockActive = currentRaw.contains(EXT_ID_UBLOCK);
    boolean blocksiActive = currentRaw.contains(EXT_ID_BLOCKSI);
    boolean adguardActive = currentRaw.contains(EXT_ID_ADGUARD);
    boolean blocksiteActive = currentRaw.contains(EXT_ID_BLOCKSITE);

    boolean[] checked = {
      ublockActive,
      pluckyActive,
      blocksiActive,
      adguardActive,
      blocksiteActive
    };

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_browser_extensions_title)
        .setMultiChoiceItems(
            curatedNames,
            checked,
            (dialog, which, isChecked) -> checked[which] = isChecked)
        .setPositiveButton(
            "Save & Apply",
            (dialog, which) -> {
              List<String> newExts = new ArrayList<>();
              for (String line : SelfControlManager.getCustomBrowserExtensions(activity)) {
                if (!line.contains(EXT_ID_UBLOCK)
                    && !line.contains(EXT_ID_PLUCKY)
                    && !line.contains("nemgienpeebhleeegccbofplfafcbbhl")
                    && !line.contains("mbiehjpzjnckjbpegnahbjgeddpmeigj")
                    && !line.contains(EXT_ID_BLOCKSI)
                    && !line.contains(EXT_ID_ADGUARD)
                    && !line.contains(EXT_ID_BLOCKSITE)) {
                  newExts.add(line);
                }
              }

              if (checked[0]) {
                newExts.add(EXT_ID_UBLOCK + ";" + EXT_STORE_URL_EDGE);
              }
              if (checked[1]) {
                newExts.add(EXT_ID_PLUCKY + ";" + EXT_STORE_URL_EDGE);
                SelfControlManager.setBrowserPolicyBooleanDirect(
                    activity, SelfControlManager.getEdgePluckyKey(), true);
              } else {
                SelfControlManager.setBrowserPolicyBooleanDirect(
                    activity, SelfControlManager.getEdgePluckyKey(), false);
              }
              if (checked[2]) {
                newExts.add(EXT_ID_BLOCKSI + ";" + EXT_STORE_URL_CHROME);
              }
              if (checked[3]) {
                newExts.add(EXT_ID_ADGUARD + ";" + EXT_STORE_URL_EDGE);
              }
              if (checked[4]) {
                newExts.add(EXT_ID_BLOCKSITE + ";" + EXT_STORE_URL_EDGE);
              }

              String newRaw = TextUtils.join("\n", newExts);
              requestUpdateCustomExtensions(newRaw);
            })
        .setNeutralButton("Custom Raw List…", (dialog, which) -> showCustomExtensionsRawPrompt())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showCustomExtensionsRawPrompt() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final EditText input = new EditText(activity);
    input.setMinLines(3);
    input.setHint("<Extension_ID>;https://edge.microsoft.com/extensionwebstorebase/v1/crx");
    input.setText(SelfControlManager.getCustomBrowserExtensionsRaw(activity));

    new AlertDialog.Builder(activity)
        .setTitle("Custom Forced Edge Extensions")
        .setMessage(
            "Enter extension IDs to silently install into Microsoft Edge (one per line):\nFormat: <Extension_ID>;<Update_URL>")
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> requestUpdateCustomExtensions(input.getText().toString()))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestUpdateCustomExtensions(String newRaw) {
    Context context = getActivity();
    int delayMin = SelfControlManager.getDelayMinutes(context);
    String currentRaw = SelfControlManager.getCustomBrowserExtensionsRaw(context);
    boolean isRemoving =
        !TextUtils.isEmpty(currentRaw) && (newRaw == null || newRaw.length() < currentRaw.length());

    if (delayMin == 0 || !isRemoving) {
      SelfControlManager.setCustomBrowserExtensionsDirect(context, newRaw);
      Toast.makeText(context, "Edge extensions policy updated", Toast.LENGTH_SHORT).show();
      refreshAllUi();
    } else {
      String title = "Update / Remove Enforced Edge Extensions";
      SelfControlManager.queuePendingChange(
          context,
          SelfControlManager.ACTION_TYPE_SET_BROWSER_EXTENSIONS,
          SelfControlManager.ACTION_TYPE_SET_BROWSER_EXTENSIONS,
          "",
          newRaw != null ? newRaw.trim() : "",
          title);
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
      refreshAllUi();
    }
  }

  // DNS Security & Content-Filtering Hierarchy:
  // Tier 5: Strict Family (Adult + SafeSearch + YouTube Restricted)
  // Tier 4: Standard Adult/Family (Adult Filtered, YouTube Unrestricted)
  // Tier 3: Custom DNS (Unverified: User-supplied host, may or may not filter adult content)
  // Tier 2: Locked to Automatic (Opportunistic DoT encryption, no content filter)
  // Tier 1: Locked to Off (Unencrypted DNS, no content filter)
  // Tier 0: Unlocked (Standard Android Settings)
  public static int getDnsFilteringTier(String host) {
    if (TextUtils.isEmpty(host)) {
      return 0;
    }
    if (SelfControlManager.DNS_MODE_LOCKED_OFF.equals(host)) {
      return 1;
    }
    if (SelfControlManager.DNS_MODE_LOCKED_AUTOMATIC.equals(host)) {
      return 2;
    }
    if ("family-filter-dns.cleanbrowsing.org".equalsIgnoreCase(host)
        || "family.adguard-dns.com".equalsIgnoreCase(host)) {
      return 5;
    }
    if ("adult-filter-dns.cleanbrowsing.org".equalsIgnoreCase(host)
        || "family.cloudflare-dns.com".equalsIgnoreCase(host)
        || "family.dns.mullvad.net".equalsIgnoreCase(host)
        || "family.freedns.controld.com".equalsIgnoreCase(host)) {
      return 4;
    }
    // Any other custom or unverified resolver (e.g. dns.google, custom NextDNS profile, etc.)
    return 3;
  }

  // --- Locked Private DNS ---

  @TargetApi(VERSION_CODES.Q)
  private void requestSetPrivateDnsHost(String newHost) {
    Context context = getActivity();
    String currentHost = SelfControlManager.getLockedPrivateDnsHost(context);
    if (TextUtils.equals(currentHost, newHost)) {
      SelfControlManager.removePendingChange(
          context, SelfControlManager.ACTION_TYPE_SET_PRIVATE_DNS);
      refreshAllUi();
      return;
    }

    // Anti-Circumvention Rule:
    // Different DNS resolvers enforce different blocklists and filtering categories.
    // Hopping between DNS servers can be exploited to access content blocked by one resolver
    // but allowed by another. Therefore, changing from ANY currently locked DNS server to
    // ANY other server strictly requires waiting out the Cooldown Delay.
    //
    // The ONLY instant tightening permitted is initial activation of a verified
    // content-filtering resolver when Private DNS was previously completely unlocked ("").
    boolean wasUnlocked = TextUtils.isEmpty(currentHost);
    boolean isTargetVerifiedFilter =
        "family-filter-dns.cleanbrowsing.org".equalsIgnoreCase(newHost)
            || "family.adguard-dns.com".equalsIgnoreCase(newHost)
            || "adult-filter-dns.cleanbrowsing.org".equalsIgnoreCase(newHost)
            || "family.cloudflare-dns.com".equalsIgnoreCase(newHost)
            || "family.dns.mullvad.net".equalsIgnoreCase(newHost)
            || "family.freedns.controld.com".equalsIgnoreCase(newHost);

    boolean isTightening = wasUnlocked && isTargetVerifiedFilter;

    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_PRIVATE_DNS, "");

    if ((isTightening && instantAllowed) || delayMin == 0) {
      if (SelfControlManager.setLockedPrivateDnsHostDirect(context, newHost)) {
        String msg;
        if (SelfControlManager.DNS_MODE_LOCKED_AUTOMATIC.equals(newHost)) {
          msg = "Private DNS locked to Automatic (Opportunistic DoT)";
        } else if (SelfControlManager.DNS_MODE_LOCKED_OFF.equals(newHost)) {
          msg = "Private DNS locked to Off";
        } else if (TextUtils.isEmpty(newHost)) {
          msg = "Private DNS unlocked";
        } else {
          msg = "Locked Private DNS to " + newHost;
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show();
      } else {
        Toast.makeText(context, "Could not set Private DNS host", Toast.LENGTH_LONG).show();
      }
    } else {
      String label;
      if (SelfControlManager.DNS_MODE_LOCKED_AUTOMATIC.equals(newHost)) {
        label = "Lock to Automatic (Opportunistic DoT)";
      } else if (SelfControlManager.DNS_MODE_LOCKED_OFF.equals(newHost)) {
        label = "Lock to Off";
      } else if (TextUtils.isEmpty(newHost)) {
        label = getString(R.string.self_control_dns_unlocked);
      } else {
        label = newHost;
      }
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_PRIVATE_DNS,
          "",
          newHost,
          getString(R.string.self_control_pending_dns_title, label));
    }
    refreshAllUi();
  }

  private void showXiaomiOptimizationDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("Xiaomi / HyperOS Compatibility Guide")
        .setMessage(
            "Xiaomi devices running MIUI or HyperOS include a proprietary feature called 'System Optimization' (or 'MIUI Optimization').\n\n"
                + "Why this matters:\n"
                + "• When active, Xiaomi's optimization daemon aggressively terminates background security services and can interfere with Device Owner Private DNS persistence.\n"
                + "• Xiaomi's native Settings app also bypasses standard Android restriction checks.\n\n"
                + "Recommended Setup:\n"
                + "1. Tap 'Open Developer Options' below.\n"
                + "2. Scroll to the very bottom to find 'Turn on system optimization' (or 'MIUI optimization').\n"
                + "3. Switch it OFF.\n\n"
                + "💡 Tip: If the toggle is hidden on MIUI 14 or HyperOS, scroll to the 'Autofill' section in Developer Options and tap 'Reset to default values' 5 times repeatedly to reveal the optimization toggle.\n\n"
                + "🛡️ Note: TestDPC's Smart Settings Accessibility Shield already actively blocks Xiaomi's Private DNS menu to prevent manual bypass.")
        .setPositiveButton(
            "Open Developer Options",
            (dialog, which) -> SelfControlManager.openDeveloperOptions(activity))
        .setNeutralButton(
            "Attempt Auto-Disable",
            (dialog, which) -> {
              boolean ok = SelfControlManager.tryDisableMiuiOptimization(activity);
              Toast.makeText(
                      activity,
                      ok
                          ? "Optimization setting updated. Please also check Developer Options to confirm."
                          : "Xiaomi blocked programmatic change. Please turn it off in Developer Options.",
                      Toast.LENGTH_LONG)
                  .show();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }



  // --- App Suspend / Unsuspend & Hide / Unhide ---

  private static final Set<String> KNOWN_OEM_CRITICAL_PACKAGES =
      new HashSet<>(
          Arrays.asList(
              // Core AOSP & Google Framework
              "android",
              "com.android.systemui",
              "com.android.keyguard",
              "com.android.settings",
              "com.google.android.gms",
              "com.google.android.gsf",
              "com.google.android.permissioncontroller",
              "com.android.permissioncontroller",
              "com.google.android.packageinstaller",
              "com.android.packageinstaller",
              "com.android.phone",
              "com.android.server.telecom",
              "com.android.providers.telephony",
              "com.google.android.dialer",
              "com.google.android.apps.nexuslauncher",
              "com.google.android.inputmethod.latin",
              "com.android.documentsui",
              "com.google.android.documentsui",
              "com.android.emergency",
              "com.google.android.emergency",
              // System WebView, Captive Portal & Core Network Stack
              "com.google.android.webview",
              "com.android.webview",
              "com.android.captiveportallogin",
              "com.google.android.captiveportallogin",
              "com.android.networkstack",
              "com.google.android.networkstack",
              "com.android.networkstack.tethering",
              "com.google.android.networkstack.tethering",
              "com.google.android.ext.services",
              "com.google.android.ext.shared",
              "com.android.ext.services",
              "com.android.ext.shared",
              "com.google.android.modulemetadata",
              "com.android.modulemetadata",
              "com.android.nfc",
              "com.android.bluetooth",
              "com.android.shell",
              "com.android.externalstorage",
              "com.android.statementservice",
              "com.android.defcontainer",
              "com.android.inputdevices",
              "com.android.location.fused",
              "com.android.se",
              "com.android.ons",
              "com.android.pacprocessor",
              "com.android.proxyhandler",
              "com.android.vpndialogs",
              "com.android.certinstaller",
              "com.android.keychain",
              "com.android.mtp",
              "com.android.mms.service",
              "com.android.stk",
              // Samsung OneUI
              "com.sec.android.app.launcher",
              "com.samsung.android.settings",
              "com.samsung.android.dialer",
              "com.samsung.android.incallui",
              "com.samsung.android.honeyboard",
              "com.samsung.android.biometrics.service",
              "com.sec.android.provider.badge",
              "com.sec.android.app.safetyassurance",
              // Xiaomi / Redmi / Poco (MIUI / HyperOS)
              "com.miui.home",
              "com.mi.android.globallauncher",
              "com.miui.securitycenter",
              // Oppo / OnePlus / Realme (ColorOS / OxygenOS / RealmeUI)
              "com.oppo.launcher",
              "com.coloros.launcher",
              "com.oplus.launcher",
              "com.coloros.safecenter",
              "com.oplus.safecenter",
              "com.coloros.settings",
              // Huawei / Honor (EMUI / MagicOS)
              "com.huawei.android.launcher",
              "com.hihonor.android.launcher",
              "com.huawei.systemmanager",
              // Vivo / iQOO (FuntouchOS / OriginOS)
              "com.vivo.launcher",
              "com.bbk.launcher2",
              "com.iqoo.secure",
              // Motorola & Transsion (Tecno/Infinix)
              "com.motorola.launcher3",
              "com.transsion.hilauncher",
              "com.transsion.xlauncher",
              // Popular Keyboard
              "com.touchtype.swiftkey"));

  public static boolean isCriticalSystemPackage(Context context, String pkg) {
    if (TextUtils.isEmpty(pkg) || context.getPackageName().equals(pkg)) {
      return true;
    }
    if (KNOWN_OEM_CRITICAL_PACKAGES.contains(pkg)) {
      return true;
    }
    // Block core OS providers, resource overlays (RROs), and hardware/SoC services
    String lowerPkg = pkg.toLowerCase(Locale.ROOT);
    if (lowerPkg.startsWith("com.android.providers.")
        || lowerPkg.startsWith("com.google.android.providers.")
        || lowerPkg.startsWith("com.android.internal.")
        || lowerPkg.startsWith("com.android.server.")
        || lowerPkg.contains(".auto_generated_rro_")
        || lowerPkg.endsWith(".rro")
        || lowerPkg.contains(".overlay")
        || lowerPkg.startsWith("com.qualcomm.")
        || lowerPkg.startsWith("org.codeaurora.")
        || lowerPkg.startsWith("com.mediatek.")
        || lowerPkg.startsWith("com.samsung.android.knox")) {
      return true;
    }
    // Protect armored companion blockers
    Set<String> companions = SelfControlManager.getProtectedCompanionApps(context);
    if (companions.contains(pkg)) {
      return true;
    }
    // Dynamic Resolution: Current Default Home / Launcher
    Intent homeIntent = new Intent(Intent.ACTION_MAIN);
    homeIntent.addCategory(Intent.CATEGORY_HOME);
    ResolveInfo homeResolve =
        context.getPackageManager().resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY);
    if (homeResolve != null && homeResolve.activityInfo != null) {
      if (pkg.equals(homeResolve.activityInfo.packageName)) {
        return true;
      }
    }
    // Dynamic Resolution: Default Dialer / Phone for emergency calling
    if (Util.SDK_INT >= VERSION_CODES.M) {
      TelecomManager tm = context.getSystemService(TelecomManager.class);
      if (tm != null && pkg.equals(tm.getDefaultDialerPackage())) {
        return true;
      }
    }
    // Dynamic Resolution: Installed Active Keyboards (IMEs)
    InputMethodManager imm = context.getSystemService(InputMethodManager.class);
    if (imm != null) {
      List<InputMethodInfo> imes = imm.getEnabledInputMethodList();
      for (InputMethodInfo imi : imes) {
        if (pkg.equals(imi.getPackageName())) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean isSystemPackage(String pkg) {
    try {
      ApplicationInfo info =
          mPm.getApplicationInfo(pkg, PackageManager.GET_UNINSTALLED_PACKAGES);
      return (info.flags
              & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
          != 0;
    } catch (PackageManager.NameNotFoundException e) {
      return false;
    }
  }

  private boolean hasAnyDeclaredActivity(String pkg) {
    try {
      PackageInfo pkgInfo =
          mPm.getPackageInfo(
              pkg, PackageManager.GET_ACTIVITIES | PackageManager.GET_UNINSTALLED_PACKAGES);
      return pkgInfo != null && pkgInfo.activities != null && pkgInfo.activities.length > 0;
    } catch (Exception e) {
      return false;
    }
  }

  private List<String> getLauncherPackageList(Context context) {
    List<String> packages = new ArrayList<>();
    Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
    mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
    List<ResolveInfo> resolvers = mPm.queryIntentActivities(mainIntent, 0);
    Collections.sort(resolvers, new ResolveInfo.DisplayNameComparator(mPm));
    for (ResolveInfo res : resolvers) {
      String pkg = res.activityInfo.packageName;
      if (!packages.contains(pkg) && !isCriticalSystemPackage(context, pkg)) {
        packages.add(pkg);
      }
    }
    return packages;
  }

  private List<String> getSafeSystemAndLauncherPackageList(Context context) {
    Set<String> included = new HashSet<>(getLauncherPackageList(context));
    List<ApplicationInfo> allApps = mPm.getInstalledApplications(0);
    for (ApplicationInfo info : allApps) {
      String pkg = info.packageName;
      if (included.contains(pkg) || isCriticalSystemPackage(context, pkg)) {
        continue;
      }
      boolean isSys =
          (info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
              != 0;
      if (!isSys || hasAnyDeclaredActivity(pkg)) {
        included.add(pkg);
      }
    }
    List<String> sorted = new ArrayList<>(included);
    Collections.sort(
        sorted,
        (a, b) -> {
          String labelA = SelfControlManager.getAppLabel(context, a);
          String labelB = SelfControlManager.getAppLabel(context, b);
          return labelA.compareToIgnoreCase(labelB);
        });
    return sorted;
  }

  private interface OnAppPickedListener {
    void onAppPicked(String packageName);
  }

  private interface AppStatusPredicate {
    boolean isStatusActive(String packageName);
  }

  private void showUnifiedAppPickerDialog(
      String title,
      String headerExplanation,
      final List<String> defaultPackages,
      final List<String> expandedSystemPackages,
      boolean showSystemToggle,
      final AppStatusPredicate statusPredicate,
      final String activeStatusBadgeHtml,
      final OnAppPickedListener listener) {
    final Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (defaultPackages.isEmpty()
        && (expandedSystemPackages == null || expandedSystemPackages.isEmpty())) {
      Toast.makeText(activity, "No applications available to manage.", Toast.LENGTH_SHORT).show();
      return;
    }

    final List<String> displayedPackages = new ArrayList<>(defaultPackages);
    final AppInfoArrayAdapter adapter =
        new AppInfoArrayAdapter(activity, R.id.pkg_name, displayedPackages, true) {
          @Override
          public View getView(int position, View convertView, ViewGroup parent) {
            View view = super.getView(position, convertView, parent);
            TextView pkgNameTextView = view.findViewById(R.id.pkg_name);
            String pkg = getItem(position);
            if (pkgNameTextView != null && pkg != null) {
              pkgNameTextView.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
              String label = SelfControlManager.getAppLabel(activity, pkg);
              boolean isSys = isSystemPackage(pkg);
              String sysBadge =
                  isSys ? " <font color='#E65100'><b>[System]</b></font>" : "";
              boolean isActiveStatus = statusPredicate != null && statusPredicate.isStatusActive(pkg);
              String statusPrefix = isActiveStatus ? activeStatusBadgeHtml : "";

              String html =
                  statusPrefix
                      + "<b>"
                      + Html.escapeHtml(label)
                      + "</b>"
                      + sysBadge
                      + "<br/><small><font color='#757575'>"
                      + Html.escapeHtml(pkg)
                      + "</font></small>";
              if (Util.SDK_INT >= VERSION_CODES.N) {
                pkgNameTextView.setText(Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY));
              } else {
                pkgNameTextView.setText(Html.fromHtml(html));
              }
            }
            return view;
          }
        };

    LinearLayout rootLayout = new LinearLayout(activity);
    rootLayout.setOrientation(LinearLayout.VERTICAL);
    rootLayout.setPadding(36, 20, 36, 0);

    if (!TextUtils.isEmpty(headerExplanation)) {
      TextView headerView = new TextView(activity);
      headerView.setText(headerExplanation);
      headerView.setTextSize(13f);
      headerView.setTextColor(0xFF37474F);
      headerView.setBackgroundColor(0xFFF0F4F8);
      int p = (int) (12 * activity.getResources().getDisplayMetrics().density);
      headerView.setPadding(p, p, p, p);
      LinearLayout.LayoutParams headerParams =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      headerParams.bottomMargin = (int) (10 * activity.getResources().getDisplayMetrics().density);
      rootLayout.addView(headerView, headerParams);
    }

    final EditText searchInput = new EditText(activity);
    searchInput.setHint("Search by app name or package…");
    searchInput.setSingleLine(true);
    rootLayout.addView(searchInput);

    final CheckBox includeSystemCheck = new CheckBox(activity);
    if (showSystemToggle && expandedSystemPackages != null) {
      includeSystemCheck.setText("Include Safe System Apps (Protected Anti-Brick Filter)");
      includeSystemCheck.setPadding(8, 12, 8, 12);
      rootLayout.addView(includeSystemCheck);
    }

    final ListView listView = new ListView(activity);
    listView.setAdapter(adapter);
    listView.setDividerHeight(1);
    LinearLayout.LayoutParams listParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    listParams.topMargin = 8;
    rootLayout.addView(listView, listParams);

    final Runnable refreshFilter =
        () -> {
          String query =
              searchInput.getText() != null
                  ? searchInput.getText().toString().trim().toLowerCase(Locale.ROOT)
                  : "";
          List<String> source =
              (showSystemToggle && includeSystemCheck.isChecked() && expandedSystemPackages != null)
                  ? expandedSystemPackages
                  : defaultPackages;
          displayedPackages.clear();
          for (String pkg : source) {
            if (query.isEmpty()) {
              displayedPackages.add(pkg);
            } else {
              String label =
                  SelfControlManager.getAppLabel(activity, pkg).toLowerCase(Locale.ROOT);
              if (label.contains(query) || pkg.toLowerCase(Locale.ROOT).contains(query)) {
                displayedPackages.add(pkg);
              }
            }
          }
          adapter.notifyDataSetChanged();
        };

    searchInput.addTextChangedListener(
        new TextWatcher() {
          @Override
          public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

          @Override
          public void onTextChanged(CharSequence s, int start, int before, int count) {
            refreshFilter.run();
          }

          @Override
          public void afterTextChanged(Editable s) {}
        });

    if (showSystemToggle && expandedSystemPackages != null) {
      includeSystemCheck.setOnCheckedChangeListener((buttonView, isChecked) -> refreshFilter.run());
    }

    final AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(rootLayout)
            .setNegativeButton(android.R.string.cancel, null)
            .create();

    listView.setOnItemClickListener(
        (parent, view, position, id) -> {
          if (position >= 0 && position < displayedPackages.size()) {
            String chosenPkg = displayedPackages.get(position);
            dialog.dismiss();
            listener.onAppPicked(chosenPkg);
          }
        });

    dialog.show();
  }

  @TargetApi(VERSION_CODES.N)
  private void showManageSuspendedAppsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing() || Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    List<String> defaultPackages = new ArrayList<>();
    final Set<String> suspendedSet = new HashSet<>();
    List<ApplicationInfo> allApps =
        mPm.getInstalledApplications(PackageManager.GET_UNINSTALLED_PACKAGES);
    for (ApplicationInfo info : allApps) {
      if (isPackageSuspendedSafe(info.packageName)) {
        suspendedSet.add(info.packageName);
      }
    }
    for (String pkg : getLauncherPackageList(activity)) {
      defaultPackages.add(pkg);
    }
    for (String pkg : suspendedSet) {
      if (!defaultPackages.contains(pkg) && !isCriticalSystemPackage(activity, pkg)) {
        defaultPackages.add(pkg);
      }
    }
    List<String> expandedPackages = new ArrayList<>(getSafeSystemAndLauncherPackageList(activity));
    for (String pkg : suspendedSet) {
      if (!expandedPackages.contains(pkg) && !isCriticalSystemPackage(activity, pkg)) {
        expandedPackages.add(pkg);
      }
    }

    Comparator<String> comp =
        (a, b) -> {
          boolean aSusp = suspendedSet.contains(a);
          boolean bSusp = suspendedSet.contains(b);
          if (aSusp != bSusp) {
            return aSusp ? -1 : 1;
          }
          String labelA = SelfControlManager.getAppLabel(activity, a);
          String labelB = SelfControlManager.getAppLabel(activity, b);
          return labelA.compareToIgnoreCase(labelB);
        };
    Collections.sort(defaultPackages, comp);
    Collections.sort(expandedPackages, comp);

    showUnifiedAppPickerDialog(
        getString(R.string.self_control_manage_suspended_title),
        "Tap a 🛑 [SUSPENDED] app to request an unsuspend with duration/lease picker and delay timer, or tap an active app to suspend it immediately.",
        defaultPackages,
        expandedPackages,
        true,
        pkg -> isPackageSuspendedSafe(pkg),
        "🛑 <font color='#D32F2F'><b>[SUSPENDED]</b></font> ",
        pkg -> {
          if (isPackageSuspendedSafe(pkg)) {
            requestUnsuspendPackage(pkg);
          } else {
            suspendPackageImmediate(pkg);
          }
        });
  }

  private void showYouTubeRestrictedModeDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int currentMode = SelfControlManager.getYouTubeRestrictedMode(activity);
    boolean dnsEnforced = !TextUtils.isEmpty(SelfControlManager.getLockedPrivateDnsHost(activity));
    String[] options = {
      "Off (Standard YouTube — Comments & all videos visible"
          + (dnsEnforced ? "; Note: Family DNS may still force Restricted Mode)" : ")"),
      "Moderate (Recommended — Hides ALL video comments & filters 18+ mature content)",
      "Strict (⚠️ Very Aggressive — Often Unusable: Hides comments & blocks many normal tutorials, gaming & news videos)"
    };
    int[] modeValues = {
      SelfControlManager.YOUTUBE_RESTRICT_OFF,
      SelfControlManager.YOUTUBE_RESTRICT_MODERATE,
      SelfControlManager.YOUTUBE_RESTRICT_STRICT
    };
    int selectedIndex = 0;
    for (int i = 0; i < modeValues.length; i++) {
      if (modeValues[i] == currentMode) {
        selectedIndex = i;
        break;
      }
    }

    LinearLayout headerBox = new LinearLayout(activity);
    headerBox.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    headerBox.setPadding(pad, pad / 2, pad, 0);
    TextView info = new TextView(activity);
    info.setTextSize(13f);
    info.setTextColor(0xFF455A64);
    info.setText(
        "ℹ️ What YouTube Restricted Mode Does:\n"
            + "• Both Moderate and Strict completely hide ALL video comments and live chat across YouTube.\n"
            + "• Moderate filters 18+ age-restricted and flagged mature videos (may occasionally hide some normal music, news, or gaming videos).\n"
            + "• Strict is Google's K-12 school filter and is notoriously over-aggressive — it blocks a huge percentage of completely safe coding tutorials, podcasts, tech reviews, and news. Most users should choose Moderate or Off.");
    headerBox.addView(info);

    final int[] chosenIdx = {selectedIndex};
    RadioGroup rg = new RadioGroup(activity);
    rg.setOrientation(RadioGroup.VERTICAL);
    rg.setPadding(0, pad / 2, 0, 0);
    for (int i = 0; i < options.length; i++) {
      final int idx = i;
      RadioButton rb = new RadioButton(activity);
      rb.setText(options[i]);
      rb.setTextSize(14f);
      rb.setPadding(12, 16, 12, 16);
      rb.setId(View.generateViewId());
      rg.addView(rb);
      if (i == selectedIndex) {
        rb.setChecked(true);
      }
      rb.setOnClickListener(v -> chosenIdx[0] = idx);
    }
    headerBox.addView(rg);

    android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
    scroll.addView(headerBox);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_browser_youtube_restrict_title)
        .setView(scroll)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              int chosenMode = modeValues[chosenIdx[0]];
              SelfControlManager.requestSetYouTubeRestrictedMode(activity, chosenMode);
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showLockDefaultAppsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean isLocked = SelfControlManager.isLockDefaultBrowserEnabled(activity);
    String currentBrowser = SelfControlManager.getLockedDefaultBrowserPackage(activity);
    String browserLabel = SelfControlManager.getAppLabel(activity, currentBrowser);
    boolean exclusiveMode = SelfControlManager.isExclusiveBrowserModeEnabled(activity);
    boolean unmanagedBlocked = SelfControlManager.isBlockUnmanagedBrowsersEnabled(activity);
    Set<String> allowedEx = SelfControlManager.getAllowedUnmanagedBrowsers(activity);
    boolean lockLauncher = SelfControlManager.isLockDefaultLauncherEnabled(activity);
    String launcherPkg = SelfControlManager.getCurrentHomeLauncherPackage(activity);
    String launcherLabel =
        launcherPkg != null ? SelfControlManager.getAppLabel(activity, launcherPkg) : "Current Home";
    boolean lockSettings = SelfControlManager.isLockDefaultAppsSettingsEnabled(activity);

    List<String> installedBrowsers = SelfControlManager.getInstalledBrowsers(activity);

    android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    root.setPadding(pad, pad / 2, pad, pad / 2);

    final AlertDialog[] dlgRef = new AlertDialog[1];

    root.addView(
        createDialogSwitchRow(
            activity,
            "Lock Default Browser & Handlers",
            "Forces HTTP/HTTPS links to open in your designated browser and blocks clearing default handlers.",
            isLocked,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleBrowserPolicyToggle(
                  SelfControlManager.getLockDefaultBrowserKey(),
                  getString(R.string.self_control_lock_browser_title),
                  newVal);
            }));

    android.widget.Button selectBrowserBtn = new android.widget.Button(activity);
    selectBrowserBtn.setAllCaps(false);
    selectBrowserBtn.setText("🌐 Designated Browser: " + browserLabel + " (Tap to Change)");
    selectBrowserBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showDefaultBrowserSelectorDialog(installedBrowsers, currentBrowser);
        });
    root.addView(selectBrowserBtn);

    root.addView(
        createDialogSwitchRow(
            activity,
            "Exclusive Browser Mode",
            "Automatically suspends all other web browsers except your designated default browser.",
            exclusiveMode,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleExclusiveBrowserModeToggle(newVal);
            }));

    root.addView(
        createDialogSwitchRow(
            activity,
            "Auto-Block Unmanaged & Proxy Browsers",
            "Automatically suspends browsers that ignore Android enterprise URL/SafeSearch policies (e.g. Tor, Opera Mini, DuckDuckGo).",
            unmanagedBlocked,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleBlockUnmanagedBrowsersToggle(newVal);
            }));

    android.widget.Button allowedBrowsersBtn = new android.widget.Button(activity);
    allowedBrowsersBtn.setAllCaps(false);
    allowedBrowsersBtn.setText(
        "🛡️ Allowed Unmanaged Browser Exceptions (" + allowedEx.size() + " whitelisted)…");
    allowedBrowsersBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showAllowedUnmanagedBrowsersDialog();
        });
    root.addView(allowedBrowsersBtn);

    root.addView(
        createDialogSwitchRow(
            activity,
            "Lock Home Launcher (" + launcherLabel + ")",
            "Prevents switching to alternative home launchers.",
            lockLauncher,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleLockLauncherToggle(newVal);
            }));

    root.addView(
        createDialogSwitchRow(
            activity,
            "Lock 'Default Apps' Screen in Android Settings",
            "Blocks opening the Default Apps configuration page inside Android Settings.",
            lockSettings,
            newVal -> {
              SelfControlManager.setLockDefaultAppsSettingsDirect(activity, newVal);
              Toast.makeText(
                      activity,
                      newVal
                          ? "Default Apps locked in Android Settings"
                          : "Default Apps settings lockout disabled",
                      Toast.LENGTH_SHORT)
                  .show();
              refreshAllUi();
            }));

    scroll.addView(root);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("Default Browser, Launcher & App Locks")
            .setView(scroll)
            .setPositiveButton("Done", (d, w) -> refreshAllUi())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showDefaultBrowserSelectorDialog(List<String> installedBrowsers, String currentPkg) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (installedBrowsers.isEmpty()) {
      Toast.makeText(activity, "No web browsers detected", Toast.LENGTH_SHORT).show();
      return;
    }
    String[] items = new String[installedBrowsers.size()];
    int selectedIndex = 0;
    for (int i = 0; i < installedBrowsers.size(); i++) {
      String pkg = installedBrowsers.get(i);
      String label = SelfControlManager.getAppLabel(activity, pkg);
      if ("com.microsoft.emmx".equals(pkg)) {
        label += " (Supports Extensions)";
      }
      items[i] = label + "\n" + pkg;
      if (pkg.equals(currentPkg)) {
        selectedIndex = i;
      }
    }

    new AlertDialog.Builder(activity)
        .setTitle("Select Default Browser")
        .setSingleChoiceItems(
            items,
            selectedIndex,
            (dialog, which) -> {
              dialog.dismiss();
              String chosenPkg = installedBrowsers.get(which);
              boolean isLocked = SelfControlManager.isLockDefaultBrowserEnabled(activity);
              int delayMin = SelfControlManager.getDelayMinutes(activity);
              if (isLocked && delayMin > 0 && !chosenPkg.equals(currentPkg)) {
                String chosenLabel = SelfControlManager.getAppLabel(activity, chosenPkg);
                confirmAndQueuePendingChange(
                    SelfControlManager.ACTION_TYPE_SET_DEFAULT_BROWSER_PKG,
                    chosenPkg,
                    chosenPkg,
                    "Switch Default Browser to " + chosenLabel);
              } else {
                SelfControlManager.setLockedDefaultBrowserPackageDirect(activity, chosenPkg);
                Toast.makeText(
                        activity,
                        "Default browser set to: " + SelfControlManager.getAppLabel(activity, chosenPkg),
                        Toast.LENGTH_SHORT)
                    .show();
                refreshAllUi();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void handleExclusiveBrowserModeToggle(boolean enable) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean instant = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin = SelfControlManager.getDelayMinutes(activity);

    if (enable && (instant || delayMin == 0)) {
      SelfControlManager.setExclusiveBrowserModeDirect(activity, true);
      Toast.makeText(activity, "Exclusive Browser Mode activated", Toast.LENGTH_SHORT).show();
      refreshAllUi();
    } else if (!enable && delayMin > 0) {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE,
          "",
          "false",
          "Disable Exclusive Browser Mode");
    } else {
      SelfControlManager.setExclusiveBrowserModeDirect(activity, enable);
      refreshAllUi();
    }
  }

  private void handleLockLauncherToggle(boolean enable) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean instant = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin = SelfControlManager.getDelayMinutes(activity);

    if (enable && (instant || delayMin == 0)) {
      SelfControlManager.setLockDefaultLauncherDirect(activity, true);
      Toast.makeText(activity, "Home Launcher locked persistently", Toast.LENGTH_SHORT).show();
      refreshAllUi();
    } else if (!enable && delayMin > 0) {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_LOCK_LAUNCHER,
          "",
          "false",
          "Unlock Default Home Launcher");
    } else {
      SelfControlManager.setLockDefaultLauncherDirect(activity, enable);
      refreshAllUi();
    }
  }

  private void showVpnGuardDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String currentMode = SelfControlManager.getVpnGuardMode(activity);
    String currentPkg = SelfControlManager.getAlwaysOnVpnPackage(activity);
    String alwaysLabel =
        (currentPkg != null) ? SelfControlManager.getAppLabel(activity, currentPkg) : "Select App";

    String[] options = {
      "Block All Third-Party VPNs (DISALLOW_CONFIG_VPN)",
      "Enforce Always-On VPN with Lockdown (" + alwaysLabel + ")",
      "Unlocked / Off (Allow standard VPN usage)"
    };

    int selectedIndex = 2;
    if (SelfControlManager.VPN_GUARD_MODE_BLOCK_ALL.equals(currentMode)) {
      selectedIndex = 0;
    } else if (SelfControlManager.VPN_GUARD_MODE_ALWAYS_ON.equals(currentMode)) {
      selectedIndex = 1;
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_vpn_guard_title)
        .setSingleChoiceItems(
            options,
            selectedIndex,
            (dialog, which) -> {
              dialog.dismiss();
              if (which == 0) {
                SelfControlManager.requestSetVpnGuard(
                    activity, SelfControlManager.VPN_GUARD_MODE_BLOCK_ALL, null);
                refreshAllUi();
              } else if (which == 1) {
                showPickAlwaysOnVpnAppDialog();
              } else {
                SelfControlManager.requestSetVpnGuard(
                    activity, SelfControlManager.VPN_GUARD_MODE_OFF, null);
                refreshAllUi();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showPickAlwaysOnVpnAppDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    PackageManager pm = activity.getPackageManager();
    Intent vpnIntent = new Intent("android.net.VpnService");
    List<ResolveInfo> services = pm.queryIntentServices(vpnIntent, 0);
    Set<String> vpnPkgs = new HashSet<>();
    for (ResolveInfo ri : services) {
      if (ri.serviceInfo != null) {
        vpnPkgs.add(ri.serviceInfo.packageName);
      }
    }
    if (vpnPkgs.isEmpty()) {
      new AlertDialog.Builder(activity)
          .setTitle("No VPN Apps Installed")
          .setMessage(
              "To enforce an Always-On VPN with Lockdown, please install a supported VPN app (e.g. WireGuard, Tailscale, NextDNS, OpenVPN) first.")
          .setPositiveButton(android.R.string.ok, null)
          .show();
      return;
    }
    List<String> pkgList = new ArrayList<>(vpnPkgs);
    String[] items = new String[pkgList.size()];
    for (int i = 0; i < pkgList.size(); i++) {
      String p = pkgList.get(i);
      items[i] = SelfControlManager.getAppLabel(activity, p) + " (" + p + ")";
    }
    new AlertDialog.Builder(activity)
        .setTitle("Select VPN App to Lock Always-On")
        .setItems(
            items,
            (dialog, which) -> {
              String chosenPkg = pkgList.get(which);
              SelfControlManager.requestSetVpnGuard(
                  activity, SelfControlManager.VPN_GUARD_MODE_ALWAYS_ON, chosenPkg);
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  @TargetApi(VERSION_CODES.N)
  private void suspendPackageImmediate(String packageName) {
    Context context = getActivity();
    String[] failed = mDpm.setPackagesSuspended(mAdminComponent, new String[] {packageName}, true);
    if (failed != null && failed.length == 0) {
      SelfControlManager.removePackageFromApproved(context, packageName);
      SelfControlManager.removePendingChange(
          context, SelfControlManager.ACTION_TYPE_UNSUSPEND_APP + ":" + packageName);
      Toast.makeText(
              context, getString(R.string.suspend_apps_success, packageName), Toast.LENGTH_SHORT)
          .show();
    } else {
      Toast.makeText(
              context, getString(R.string.suspend_apps_failure, packageName), Toast.LENGTH_LONG)
          .show();
    }
    refreshAllUi();
  }

  private void requestUnsuspendPackage(String packageName) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String label = SelfControlManager.getAppLabel(activity, packageName);
    int defaultLease = SelfControlManager.getUnlockLeaseMinutes(activity);

    String[] leaseOptions = {
      "15 Minutes",
      "30 Minutes",
      "1 Hour",
      "2 Hours",
      "4 Hours",
      "Permanent (Unlimited)",
      getString(R.string.self_control_unsuspend_custom_duration)
    };
    int[] leaseMinutes = {15, 30, 60, 120, 240, 0, -1};

    int defaultSelection = 5;
    for (int i = 0; i < leaseMinutes.length - 1; i++) {
      if (leaseMinutes[i] == defaultLease && defaultLease > 0) {
        defaultSelection = i;
        break;
      }
    }

    new AlertDialog.Builder(activity)
        .setTitle("Select Unsuspend Duration for " + label)
        .setSingleChoiceItems(
            leaseOptions,
            defaultSelection,
            (dialog, which) -> {
              dialog.dismiss();
              if (which == leaseOptions.length - 1) {
                showCustomUnsuspendDurationDialog(packageName, label);
              } else {
                int chosenMinutes = leaseMinutes[which];
                applyOrQueueUnsuspend(packageName, label, chosenMinutes);
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showCustomUnsuspendDurationDialog(String packageName, String label) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    layout.setPadding(60, 20, 60, 20);

    final EditText input = new EditText(activity);
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    input.setHint("Enter amount (e.g. 45)");
    layout.addView(input);

    final RadioGroup unitGroup = new RadioGroup(activity);
    unitGroup.setOrientation(RadioGroup.HORIZONTAL);
    RadioButton rbMinutes = new RadioButton(activity);
    rbMinutes.setText("Minutes");
    rbMinutes.setId(View.generateViewId());
    RadioButton rbHours = new RadioButton(activity);
    rbHours.setText("Hours");
    rbHours.setId(View.generateViewId());
    unitGroup.addView(rbMinutes);
    unitGroup.addView(rbHours);
    rbMinutes.setChecked(true);
    layout.addView(unitGroup);

    new AlertDialog.Builder(activity)
        .setTitle("Custom Unsuspend Duration")
        .setMessage(
            "Specify how long " + label + " should remain unsuspended before auto-relocking:")
        .setView(layout)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              String raw = input.getText().toString().trim();
              if (TextUtils.isEmpty(raw)) {
                return;
              }
              try {
                int val = Integer.parseInt(raw);
                if (val <= 0) {
                  Toast.makeText(
                          activity, "Duration must be greater than zero.", Toast.LENGTH_SHORT)
                      .show();
                  return;
                }
                int totalMinutes = rbHours.isChecked() ? (val * 60) : val;
                applyOrQueueUnsuspend(packageName, label, totalMinutes);
              } catch (NumberFormatException e) {
                Toast.makeText(activity, "Invalid number entered.", Toast.LENGTH_SHORT).show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void applyOrQueueUnsuspend(String packageName, String label, int chosenMinutes) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    int delayMin = SelfControlManager.getDelayMinutes(context);
    if (delayMin == 0) {
      if (Util.SDK_INT >= VERSION_CODES.N) {
        String[] failed =
            mDpm.setPackagesSuspended(mAdminComponent, new String[] {packageName}, false);
        if (failed != null && failed.length == 0) {
          SelfControlManager.markPackageApproved(context, packageName);
          SelfControlManager.recordAppLease(context, packageName, chosenMinutes);
          String durationDesc =
              chosenMinutes > 0 ? (" for " + chosenMinutes + " minutes") : "";
          Toast.makeText(
                  context,
                  "Unsuspended " + label + durationDesc,
                  Toast.LENGTH_SHORT)
              .show();
        } else {
          Toast.makeText(
                  context,
                  getString(R.string.unsuspend_apps_failure, packageName),
                  Toast.LENGTH_SHORT)
              .show();
        }
      }
    } else {
      String id = SelfControlManager.ACTION_TYPE_UNSUSPEND_APP + ":" + packageName;
      String durationDesc =
          chosenMinutes > 0 ? (" (" + chosenMinutes + "m lease)") : " (Permanent)";
      String title = getString(R.string.self_control_pending_unsuspend_title, label + durationDesc);
      SelfControlManager.queuePendingChange(
          context,
          id,
          SelfControlManager.ACTION_TYPE_UNSUSPEND_APP,
          packageName,
          String.valueOf(chosenMinutes),
          title);
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
  }

  private void showManageHiddenAppsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<String> defaultPackages = new ArrayList<>();
    final Set<String> hiddenSet = new HashSet<>();
    List<ApplicationInfo> allApps =
        mPm.getInstalledApplications(PackageManager.GET_UNINSTALLED_PACKAGES);
    for (ApplicationInfo info : allApps) {
      if (mDpm.isApplicationHidden(mAdminComponent, info.packageName)) {
        hiddenSet.add(info.packageName);
      }
    }
    for (String pkg : getLauncherPackageList(activity)) {
      defaultPackages.add(pkg);
    }
    for (String pkg : hiddenSet) {
      if (!defaultPackages.contains(pkg) && !isCriticalSystemPackage(activity, pkg)) {
        defaultPackages.add(pkg);
      }
    }
    List<String> expandedPackages = new ArrayList<>(getSafeSystemAndLauncherPackageList(activity));
    for (String pkg : hiddenSet) {
      if (!expandedPackages.contains(pkg) && !isCriticalSystemPackage(activity, pkg)) {
        expandedPackages.add(pkg);
      }
    }

    Comparator<String> comp =
        (a, b) -> {
          boolean aHid = hiddenSet.contains(a);
          boolean bHid = hiddenSet.contains(b);
          if (aHid != bHid) {
            return aHid ? -1 : 1;
          }
          String labelA = SelfControlManager.getAppLabel(activity, a);
          String labelB = SelfControlManager.getAppLabel(activity, b);
          return labelA.compareToIgnoreCase(labelB);
        };
    Collections.sort(defaultPackages, comp);
    Collections.sort(expandedPackages, comp);

    showUnifiedAppPickerDialog(
        getString(R.string.self_control_manage_hidden_title),
        "Hiding completely unmounts an app from the launcher and app drawer without deleting user data. Unhiding requires waiting out your cooldown delay.\n\n⚠️ CAUTION: Hiding pre-installed system apps is risky and can break dependent services. Suspending is strongly recommended instead for system packages.",
        defaultPackages,
        expandedPackages,
        true,
        pkg -> mDpm.isApplicationHidden(mAdminComponent, pkg),
        "👻 <font color='#7B1FA2'><b>[HIDDEN]</b></font> ",
        pkg -> {
          if (mDpm.isApplicationHidden(mAdminComponent, pkg)) {
            requestUnhidePackage(pkg);
          } else {
            if (isSystemPackage(pkg)) {
              promptHideSystemAppSafetyGuard(pkg);
            } else {
              hidePackageImmediate(pkg);
            }
          }
        });
  }

  private void promptHideSystemAppSafetyGuard(String packageName) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String label = SelfControlManager.getAppLabel(activity, packageName);
    AlertDialog.Builder builder =
        new AlertDialog.Builder(activity)
            .setTitle("Warning: Hiding System App")
            .setMessage(
                label
                    + " ("
                    + packageName
                    + ") is a pre-installed system package.\n\n"
                    + "• Hiding a system app completely unmounts it from Android (like uninstalling), which may break other apps or features that rely on its background services.\n\n"
                    + "• Suspending is strongly recommended for system apps: it locks the app's UI so you cannot open it, while keeping background system components safe.")
            .setNeutralButton("Hide Anyway", (dialog, which) -> hidePackageImmediate(packageName))
            .setNegativeButton(android.R.string.cancel, null);
    if (Util.SDK_INT >= VERSION_CODES.N) {
      builder.setPositiveButton(
          "Suspend Instead (Recommended)",
          (dialog, which) -> suspendPackageImmediate(packageName));
    }
    builder.show();
  }

  private void hidePackageImmediate(String packageName) {
    Context context = getActivity();
    if (mDpm.setApplicationHidden(mAdminComponent, packageName, true)) {
      SelfControlManager.removePackageFromApproved(context, packageName);
      SelfControlManager.removePendingChange(
          context, SelfControlManager.ACTION_TYPE_UNHIDE_APP + ":" + packageName);
      Toast.makeText(
              context, getString(R.string.hide_apps_success, packageName), Toast.LENGTH_SHORT)
          .show();
    } else {
      Toast.makeText(context, getString(R.string.hide_apps_failure, packageName), Toast.LENGTH_LONG)
          .show();
    }
    refreshAllUi();
  }

  private void requestUnhidePackage(String packageName) {
    Context context = getActivity();
    String label = SelfControlManager.getAppLabel(context, packageName);
    if (SelfControlManager.getDelayMinutes(context) == 0) {
      if (mDpm.setApplicationHidden(mAdminComponent, packageName, false)) {
        SelfControlManager.markPackageApproved(context, packageName);
        Toast.makeText(
                context, getString(R.string.unhide_apps_success, packageName), Toast.LENGTH_SHORT)
            .show();
      }
    } else {
      String id = SelfControlManager.ACTION_TYPE_UNHIDE_APP + ":" + packageName;
      String title = getString(R.string.self_control_pending_unhide_title, label);
      SelfControlManager.queuePendingChange(
          context, id, SelfControlManager.ACTION_TYPE_UNHIDE_APP, packageName, "false", title);
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
  }

  @TargetApi(VERSION_CODES.N)
  private boolean isPackageSuspendedSafe(String packageName) {
    try {
      return mDpm.isPackageSuspended(mAdminComponent, packageName);
    } catch (PackageManager.NameNotFoundException | IllegalArgumentException e) {
      return false;
    }
  }

  // --- Anti-Circumvention & High-Risk User Restrictions ---

  private void handleUserRestrictionToggle(
      String restrictionKey, String restrictionTitle, boolean enable) {
    Context context = getActivity();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMinutes =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION, restrictionKey);
    String pendingId = SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION + ":" + restrictionKey;

    if ((enable && instantAllowed) || delayMinutes == 0) {
      SelfControlManager.applyUserRestrictionWithAutoTime(context, restrictionKey, enable);
      SelfControlManager.removePendingChange(context, pendingId);
      refreshAllUi();
    } else {
      String actionLabel =
          enable
              ? getString(R.string.self_control_pending_enable_restriction, restrictionTitle)
              : getString(R.string.self_control_pending_disable_restriction, restrictionTitle);
      confirmAndQueuePendingChange(
          pendingId,
          SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION,
          restrictionKey,
          String.valueOf(enable),
          actionLabel);
    }
    refreshAllUi();
  }

  // --- Modifiable One-Tap Protection Preset, Keywords & Settings Sections ---

  private void showModifiablePresetDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final boolean dnsActive =
        !TextUtils.isEmpty(SelfControlManager.getLockedPrivateDnsHost(activity));
    final boolean packActive = SelfControlManager.isBuiltinAdultPackEnabled(activity);
    final boolean safeSearchActive =
        SelfControlManager.isBrowserSafeSearchForced(activity)
            && SearchEngineCatalog.getSearchEngineMode(activity)
                != SearchEngineCatalog.MODE_UNRESTRICTED;
    final boolean incognitoActive = SelfControlManager.isBrowserIncognitoDisabled(activity);
    final boolean webViewActive = SelfControlManager.isSmartWebViewEnforcementEnabled(activity);
    final boolean historyActive = SelfControlManager.isBrowserHistoryLocked(activity);
    final boolean vpnActive =
        SelfControlManager.VPN_GUARD_MODE_BLOCK_ALL.equals(
            SelfControlManager.getVpnGuardMode(activity));

    boolean anyActive =
        dnsActive
            || packActive
            || safeSearchActive
            || incognitoActive
            || webViewActive
            || historyActive
            || vpnActive;

    // If none are active yet, pre-check all 7 so a new user can enable all in 1 tap;
    // otherwise reflect the real live state of each layer so the user can turn layers ON or OFF.
    final boolean[] desired = {
      anyActive ? dnsActive : true,
      anyActive ? packActive : true,
      anyActive ? safeSearchActive : true,
      anyActive ? incognitoActive : true,
      anyActive ? webViewActive : true,
      anyActive ? historyActive : true,
      anyActive ? vpnActive : true
    };

    android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    root.setPadding(pad, pad / 2, pad, pad / 2);

    TextView info = new TextView(activity);
    info.setTextSize(13f);
    info.setTextColor(0xFF455A64);
    info.setPadding(0, 0, 0, pad / 2);
    info.setText(
        "ℹ️ How One-Tap Protection Preset Works:\n"
            + "• Turning a switch ON enables that protection immediately.\n"
            + "• Turning an active switch OFF queues disabling that protection (subject to your cooldown delay) — or you can adjust each policy individually in its own section below.");
    root.addView(info);

    String[] titles = {
      "CleanBrowsing Family Filter (System DoT + Browser DoH)",
      "Built-in Adult Keyword & Domain Filter (22,300+ Rules)",
      "Force SafeSearch, Block 720+ Alt Search Engines & YouTube Moderate",
      "Disable Browser Incognito / Private Mode",
      "Filter In-App Mini-Browsers (Keep Mini-Browsers Working)",
      "Prevent Deleting Browser History",
      "Block Third-Party VPN Bypass"
    };
    String[] subtitles = {
      dnsActive ? "Currently Active" : "Currently Off",
      packActive ? "Currently Active" : "Currently Off",
      safeSearchActive ? "Currently Active" : "Currently Off",
      incognitoActive ? "Currently Active" : "Currently Off",
      webViewActive ? "Currently Active" : "Currently Off",
      historyActive ? "Currently Active" : "Currently Off",
      vpnActive ? "Currently Active" : "Currently Off"
    };

    for (int i = 0; i < titles.length; i++) {
      final int idx = i;
      root.addView(
          createDialogSwitchRow(
              activity,
              titles[i],
              subtitles[i],
              desired[i],
              newVal -> desired[idx] = newVal));
    }

    scroll.addView(root);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_preset_title)
        .setView(scroll)
        .setPositiveButton(
            "Apply Changes",
            (dialog, which) -> {
              // 0. DNS
              if (desired[0] && !dnsActive) {
                if (Util.SDK_INT >= VERSION_CODES.Q) {
                  requestSetPrivateDnsHost("family-filter-dns.cleanbrowsing.org");
                }
                requestSetBrowserDoh(
                    "secure", "https://doh.cleanbrowsing.org/doh/family-filter{?dns}");
              } else if (!desired[0] && dnsActive) {
                if (Util.SDK_INT >= VERSION_CODES.Q) {
                  requestSetPrivateDnsHost("");
                }
                requestSetBrowserDoh("", "");
              }
              // 1. Built-in Pack
              if (desired[1] != packActive) {
                handleBuiltinAdultPackToggle(desired[1]);
              }
              // 2. SafeSearch + Alt Search + YouTube Moderate
              if (desired[2] && !safeSearchActive) {
                SelfControlManager.setBrowserPolicyBooleanDirect(
                    activity, SelfControlManager.getBrowserSafeSearchKey(), true);
                if (SearchEngineCatalog.getSearchEngineMode(activity)
                    == SearchEngineCatalog.MODE_UNRESTRICTED) {
                  SearchEngineCatalog.setSearchEngineModeDirect(
                      activity, SearchEngineCatalog.MODE_BLOCK_ALTERNATIVES);
                }
                if (SelfControlManager.getYouTubeRestrictedMode(activity)
                    == SelfControlManager.YOUTUBE_RESTRICT_OFF) {
                  SelfControlManager.requestSetYouTubeRestrictedMode(
                      activity, SelfControlManager.YOUTUBE_RESTRICT_MODERATE);
                }
              } else if (!desired[2] && safeSearchActive) {
                handleBrowserPolicyToggle(
                    SelfControlManager.getBrowserSafeSearchKey(),
                    getString(R.string.self_control_browser_safesearch_title),
                    false);
              }
              // 3. Incognito
              if (desired[3] != incognitoActive) {
                handleBrowserPolicyToggle(
                    SelfControlManager.getBrowserIncognitoKey(),
                    getString(R.string.self_control_browser_incognito_title),
                    desired[3]);
              }
              // 4. Smart WebView
              if (desired[4] != webViewActive) {
                handleBrowserPolicyToggle(
                    SelfControlManager.getSmartWebViewEnforcementKey(),
                    getString(R.string.self_control_smart_webview_title),
                    desired[4]);
              }
              // 5. History Lock
              if (desired[5] != historyActive) {
                handleBrowserPolicyToggle(
                    SelfControlManager.getBrowserLockHistoryKey(),
                    getString(R.string.self_control_browser_history_title),
                    desired[5]);
              }
              // 6. VPN Guard
              if (desired[6] && !vpnActive) {
                SelfControlManager.requestSetVpnGuard(
                    activity, SelfControlManager.VPN_GUARD_MODE_BLOCK_ALL, null);
              } else if (!desired[6] && vpnActive) {
                SelfControlManager.requestSetVpnGuard(
                    activity, SelfControlManager.VPN_GUARD_MODE_OFF, null);
              }
              Toast.makeText(
                      activity,
                      "Protection preset updated!",
                      Toast.LENGTH_SHORT)
                  .show();
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showBlockUnmanagedBrowsersHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean isEnabled = SelfControlManager.isBlockUnmanagedBrowsersEnabled(activity);
    Set<String> allowedEx = SelfControlManager.getAllowedUnmanagedBrowsers(activity);

    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    root.setPadding(pad, pad / 2, pad, pad / 2);

    final AlertDialog[] dlgRef = new AlertDialog[1];

    root.addView(
        createDialogSwitchRow(
            activity,
            "Auto-Block Unmanaged & Proxy Browsers",
            "Suspends browsers that do not respect Android enterprise URL/SafeSearch policies.",
            isEnabled,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleBlockUnmanagedBrowsersToggle(newVal);
            }));

    android.widget.Button exBtn = new android.widget.Button(activity);
    exBtn.setAllCaps(false);
    exBtn.setText("🌐 Allowed Browser Exceptions (" + allowedEx.size() + " whitelisted)…");
    exBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showAllowedUnmanagedBrowsersDialog();
        });
    root.addView(exBtn);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle(R.string.self_control_block_unmanaged_browsers_title)
            .setView(root)
            .setPositiveButton("Done", null)
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void handleBuiltinAdultPackToggle(boolean enable) {
    Context context = getActivity();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_BUILTIN_ADULT_PACK, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBuiltinAdultPackEnabledDirect(context, enable);
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BUILTIN_ADULT_PACK,
          "",
          String.valueOf(enable),
          getString(R.string.self_control_pending_disable_builtin_pack));
    }
  }

  private void showAccessibilityGuardHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean serviceConfigured = SelfControlManager.isAccessibilityGuardServiceEnabled(activity);
    boolean serviceConnected =
        com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService
            .isServiceConnected();
    boolean serviceActive = serviceConfigured && serviceConnected;
    if (serviceConfigured && !serviceConnected) {
      SelfControlManager.healStuckAccessibilityServices(activity, false, "HubDialog-ZombieDetected");
    }
    boolean locked = SelfControlManager.isLockAccessibilityInSettingsEnabled(activity);
    boolean hasAutoReEnable = SelfControlManager.hasWriteSecureSettingsPermission(activity);

    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    root.setPadding(pad, pad / 2, pad, pad / 2);

    final AlertDialog[] dlgRef = new AlertDialog[1];

    android.widget.Button serviceBtn = new android.widget.Button(activity);
    serviceBtn.setAllCaps(false);
    serviceBtn.setText(
        (serviceActive ? "✅ " : (serviceConfigured ? "🔄 " : "⚠️ "))
            + "Screen Accessibility Service: "
            + (serviceActive
                ? "ACTIVE (Tap to open Settings)"
                : (serviceConfigured ? "RE-BINDING (Tap to toggle)" : "OFF (Tap to Enable)")));
    serviceBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          if (!serviceActive
              && SelfControlManager.tryAutoReEnableAccessibilityService(activity)) {
            Toast.makeText(
                    activity,
                    "Screen Accessibility Guard enabled automatically!",
                    Toast.LENGTH_SHORT)
                .show();
            refreshAllUi();
            return;
          }
          try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
          } catch (Exception e) {
            Log.w(TAG, "Failed opening accessibility settings activity", e);
          }
        });
    root.addView(serviceBtn);

    root.addView(
        createDialogSwitchRow(
            activity,
            "Lock Accessibility Service in Android Settings",
            "Prevents opening CoreDPC's Accessibility toggle page inside Android Settings to turn it off.",
            locked,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleLockAccessibilityToggle(newVal);
            }));

    boolean specialLocked = SelfControlManager.isLockSpecialAccessSettingsEnabled(activity);
    root.addView(
        createDialogSwitchRow(
            activity,
            "Lock Special App Access Screens in Settings",
            "Blocks opening Special App Access toggle lists (Usage Access, Appear on Top, Notification Access, Alarms, Modify System Settings, Device Admin). Grant needed permissions first before enabling.",
            specialLocked,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleLockSpecialAccessToggle(newVal, this::showAccessibilityGuardHubDialog);
            }));

    android.widget.Button specialInfoBtn = new android.widget.Button(activity);
    specialInfoBtn.setAllCaps(false);
    specialInfoBtn.setText("ℹ️ About Special App Access Lock (Usage Access, Overlay, etc.)");
    specialInfoBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showSpecialAccessLockInfoDialog(this::showAccessibilityGuardHubDialog);
        });
    root.addView(specialInfoBtn);

    android.widget.Button adbBtn = new android.widget.Button(activity);
    adbBtn.setAllCaps(false);
    adbBtn.setText(
        (hasAutoReEnable ? "✅ " : "⚡ ")
            + "Silent Auto-Re-Enable ("
            + (hasAutoReEnable ? "WRITE_SECURE_SETTINGS Granted" : "Tap for 1-line ADB command")
            + ")");
    adbBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showWriteSecureSettingsDialog();
        });
    root.addView(adbBtn);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("Accessibility Guard & Anti-Tamper Lock")
            .setView(root)
            .setPositiveButton("Done", null)
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showBlockedKeywordsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String existingRaw = SelfControlManager.getBlockedKeywordsRaw(activity);
    List<String> existingList = SelfControlManager.getBlockedKeywords(activity);
    Set<String> exempt = SelfControlManager.getKeywordExemptPackages(activity);
    boolean isHugeList = existingList.size() > 300;

    LinearLayout container = new LinearLayout(activity);
    container.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
    container.setPadding(pad, 0, pad, 0);

    final EditText input = new EditText(activity);
    input.setMinLines(3);
    if (isHugeList) {
      input.setHint(
          "Enter additional keywords/names to append (current list has "
              + existingList.size()
              + " items)");
    } else {
      input.setHint("Comma or newline separated words / actor names");
      input.setText(existingRaw);
    }
    container.addView(input);

    android.widget.Button importBtn = new android.widget.Button(activity);
    importBtn.setText("📂 Append Keywords from .txt File…");
    container.addView(importBtn);

    final AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle(R.string.self_control_keywords_title)
            .setMessage(
                isHugeList
                    ? "Large list active ("
                        + existingList.size()
                        + " items — indexed in O(1) RAM).\n"
                        + "• Format: One word or multi-word phrase per line\n"
                        + "• Lines starting with # are comments."
                    : "Enter words, names, or phrases to block on screen (indexed in O(1) RAM):\n"
                        + "• Format: One phrase per line or comma-separated (case-insensitive)\n"
                        + "• Comments starting with # or // are ignored.")
            .setView(container)
            .setPositiveButton(
                isHugeList ? "Append" : getString(android.R.string.ok),
                (dialog, which) -> {
                  String typed = input.getText().toString().trim();
                  if (isHugeList) {
                    if (!typed.isEmpty()) {
                      requestUpdateBlockedKeywords(existingRaw + "\n" + typed);
                    }
                  } else {
                    requestUpdateBlockedKeywords(typed);
                  }
                })
            .setNeutralButton(
                "Exempt Apps (" + exempt.size() + ")…",
                (dialog, which) -> showKeywordExemptAppsPicker())
            .setNegativeButton(android.R.string.cancel, null)
            .create();

    importBtn.setOnClickListener(
        v -> {
          dlg.dismiss();
          Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
          intent.addCategory(Intent.CATEGORY_OPENABLE);
          intent.setType("text/*");
          startActivityForResult(intent, REQUEST_CODE_IMPORT_KEYWORDS_FILE);
        });

    dlg.show();
  }

  private void requestUpdateBlockedKeywords(String newRaw) {
    Context context = getActivity();
    Set<String> oldSet = new HashSet<>(SelfControlManager.getBlockedKeywords(context));
    Set<String> newSet = new HashSet<>();
    StringBuilder sanitized = new StringBuilder();
    for (String part : newRaw.split("[,\\n\\r]+")) {
      String trimmed = part.trim().toLowerCase(Locale.ROOT);
      if (!trimmed.isEmpty() && !trimmed.startsWith("#") && !trimmed.startsWith("//")) {
        newSet.add(trimmed);
        if (sanitized.length() > 0) {
          sanitized.append("\n");
        }
        sanitized.append(trimmed);
      }
    }
    String cleanRaw = sanitized.toString();
    boolean isTightening = newSet.containsAll(oldSet) && newSet.size() >= oldSet.size();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin = SelfControlManager.getDelayMinutes(context);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBlockedKeywordsDirect(context, cleanRaw);
      Toast.makeText(context, "Blocked keywords & names updated", Toast.LENGTH_SHORT).show();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BLOCKED_KEYWORDS,
          "",
          cleanRaw,
          getString(R.string.self_control_pending_keywords));
    }
    refreshAllUi();
  }

  private void showBlockedSettingsSectionsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] commonSections = {
      "Device admin apps",
      "Accessibility",
      "Developer options",
      "Reset options",
      "Factory reset",
      "Date & time",
      "Private DNS",
      "VPN",
      "Proxy",
      "IP settings",
      "Tethering",
      "Hotspot",
      "Default apps",
      "Opening links",
      "Usage access",
      "Special app access",
      "Install unknown apps",
      "Multiple users",
      "Dual apps",
      "Battery optimization"
    };
    String[] displayLabels = {
      "Device admin apps (Security > Device admin apps)",
      "Accessibility (Settings > Accessibility)",
      "Developer options (System > Developer options)",
      "Reset options (System > Reset options)",
      "Factory reset (Erase all data / Factory reset)",
      "Date & time (System > Date & time)",
      "Private DNS (Network > Private DNS)",
      "VPN (Network > VPN)",
      "Proxy (Wi-Fi sub-setting > Proxy)",
      "IP settings (Wi-Fi sub-setting > IP settings)",
      "Tethering (Network > Hotspot & tethering)",
      "Hotspot (Wi-Fi hotspot sub-setting)",
      "Default apps (Apps > Default apps)",
      "Opening links (Apps > Default apps > Opening links)",
      "Usage access (Special app access > Usage access)",
      "Special app access (Apps > Special app access)",
      "Install unknown apps (Special app access > Install unknown apps)",
      "Multiple users (System > Multiple users)",
      "Dual apps (Xiaomi/Samsung Dual Messenger / Clone Apps)",
      "Battery optimization (App battery usage / Unrestricted)"
    };
    Set<String> currentLower = new HashSet<>(SelfControlManager.getBlockedSettingsSections(activity));
    boolean[] checked = new boolean[commonSections.length];
    for (int i = 0; i < commonSections.length; i++) {
      checked[i] = currentLower.contains(commonSections[i].toLowerCase(Locale.ROOT));
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_settings_sections_title)
        .setMultiChoiceItems(
            displayLabels,
            checked,
            (dialog, which, isChecked) -> {
              String key = commonSections[which].toLowerCase(Locale.ROOT);
              if (isChecked) {
                currentLower.add(key);
              } else {
                currentLower.remove(key);
              }
            })
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) ->
                requestUpdateBlockedSettingsSections(TextUtils.join(", ", currentLower)))
        .setNeutralButton(
            "📖 OEM & Custom Guide…",
            (dialog, which) -> showSettingsSectionsOemGuideDialog())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showSettingsSectionsOemGuideDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("Settings Section Blocker: OEM & Sub-Settings Guide")
        .setMessage(
            "How This Works:\n"
                + "• CoreDPC's Accessibility Guard inspects the active screen inside the Android Settings app (and sub-dialogs) and immediately navigates back if a blocked section title is opened.\n\n"
                + "Hardware Policy vs Screen Title Matching:\n"
                + "• Wherever possible, ALWAYS enable the hardware Device Owner restrictions in 'System & Hardware Restrictions' above (e.g., Block Factory Reset, Block Safe Mode, Block Developer Options, Block Network Reset, Block Tethering). Hardware policies work at the Android OS kernel level across ALL OEMs and languages.\n"
                + "• Use this section blocker for sub-settings that Android does not expose a hardware restriction for (such as 'Private DNS' on Android 9, 'Proxy', 'IP settings', 'Special app access', or 'Dual apps').\n\n"
                + "OEM-Specific Names:\n"
                + "• Google Pixel / Motorola / Stock AOSP: Standard names above match 100%.\n"
                + "• Samsung OneUI: Uses 'General management' -> 'Reset', 'Dual Messenger', 'Device admin apps'.\n"
                + "• Xiaomi MIUI / HyperOS: Uses 'Additional settings' -> 'Developer options', 'Dual apps', 'Second space', 'Connection & sharing'.\n"
                + "• OnePlus / Oppo ColorOS / Realme: Uses 'App cloner', 'System settings', 'Users & accounts'.\n"
                + "• Non-English Phone Language: Tap 'Custom Text…' below to add the exact title in your phone's display language.")
        .setPositiveButton("Add Custom Section Title…", (d, w) -> showCustomBlockedSettingsSectionsPrompt())
        .setNeutralButton("Back to Checklist", (d, w) -> showBlockedSettingsSectionsDialog())
        .setNegativeButton(android.R.string.ok, null)
        .show();
  }

  private void showCustomBlockedSettingsSectionsPrompt() {
    Activity activity = getActivity();
    final EditText input = new EditText(activity);
    input.setHint("e.g. Device admin apps, Developer options");
    input.setText(SelfControlManager.getBlockedSettingsSectionsRaw(activity));
    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_settings_sections_title)
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) ->
                requestUpdateBlockedSettingsSections(input.getText().toString().trim()))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestUpdateBlockedSettingsSections(String newRaw) {
    Context context = getActivity();
    Set<String> oldSet = new HashSet<>(SelfControlManager.getBlockedSettingsSections(context));
    Set<String> newSet = new HashSet<>();
    for (String part : newRaw.split("[,\\n\\r]+")) {
      if (!part.trim().isEmpty()) {
        newSet.add(part.trim().toLowerCase(Locale.ROOT));
      }
    }

    boolean isTightening = newSet.containsAll(oldSet) && newSet.size() >= oldSet.size();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin = SelfControlManager.getDelayMinutes(context);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBlockedSettingsSectionsDirect(context, newRaw);
      Toast.makeText(context, "Blocked Settings sections updated", Toast.LENGTH_SHORT).show();
    } else {
      SelfControlManager.queuePendingChange(
          context,
          SelfControlManager.ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS,
          SelfControlManager.ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS,
          "",
          newRaw,
          getString(R.string.self_control_pending_settings_sections));
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
  }

  private void handleBlockUnmanagedBrowsersToggle(boolean enable) {
    Context context = getActivity();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBlockUnmanagedBrowsersDirect(context, enable);
      Toast.makeText(
              context,
              enable
                  ? "Unmanaged browsers auto-suspended"
                  : "Unmanaged browsers unblocked",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS,
          "",
          Boolean.toString(enable),
          getString(
              R.string.self_control_pending_unmanaged_browsers,
              enable ? "Enable" : "Disable"));
    }
  }

  private void showAllowedUnmanagedBrowsersDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    Set<String> allPkgsSet = new java.util.LinkedHashSet<>();
    allPkgsSet.addAll(SelfControlManager.getInstalledUnmanagedBrowsers(activity));
    allPkgsSet.addAll(getLauncherPackageList(activity));
    List<String> allPkgs = new ArrayList<>(allPkgsSet);
    Set<String> currentAllowed =
        new HashSet<>(SelfControlManager.getAllowedUnmanagedBrowsers(activity));
    Set<String> originalAllowed = new HashSet<>(currentAllowed);

    String[] labels = new String[allPkgs.size()];
    boolean[] checked = new boolean[allPkgs.size()];
    for (int i = 0; i < allPkgs.size(); i++) {
      String pkg = allPkgs.get(i);
      labels[i] = SelfControlManager.getAppLabel(activity, pkg) + " (" + pkg + ")";
      checked[i] = currentAllowed.contains(pkg);
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_allowed_browsers_title)
        .setMultiChoiceItems(
            labels,
            checked,
            (dialog, which, isChecked) -> {
              if (isChecked) {
                currentAllowed.add(allPkgs.get(which));
              } else {
                currentAllowed.remove(allPkgs.get(which));
              }
            })
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              // Tightening = removing browsers from allowed exceptions (fewer exceptions)
              boolean isTightening = originalAllowed.containsAll(currentAllowed);
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS, "");
              String raw = TextUtils.join(",", currentAllowed);

              if ((isTightening && instantAllowed) || delayMin == 0) {
                SelfControlManager.setAllowedUnmanagedBrowsersDirect(activity, currentAllowed);
                Toast.makeText(activity, "Allowed browser exceptions updated", Toast.LENGTH_SHORT)
                    .show();
              } else {
                SelfControlManager.queuePendingChange(
                    activity,
                    SelfControlManager.ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS,
                    SelfControlManager.ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS,
                    "",
                    raw,
                    getString(R.string.self_control_pending_allowed_browsers));
                Toast.makeText(
                        activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                    .show();
              }
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showBuiltinContentFilterHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean isEnabled = SelfControlManager.isBuiltinAdultPackEnabled(activity);
    boolean domainsAsKeywords = SelfControlManager.isBuiltinPackDomainsAsKeywordsEnabled(activity);
    int enabledSubPacks = 0;
    if (SelfControlManager.isPackSubAdultDomainsEnabled(activity)) enabledSubPacks++;
    if (SelfControlManager.isPackSubPerformersEnabled(activity)) enabledSubPacks++;
    if (SelfControlManager.isPackSubProxiesEnabled(activity)) enabledSubPacks++;
    if (SelfControlManager.isPackSubAiNsfwEnabled(activity)) enabledSubPacks++;
    if (SelfControlManager.isPackSubAnonViewersEnabled(activity)) enabledSubPacks++;
    Set<String> ex = SelfControlManager.getBuiltinPackExceptionsSet(activity);
    List<String> customUrls = SelfControlManager.getBrowserUrlBlocklist(activity);

    android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    root.setPadding(pad, pad / 2, pad, pad / 2);

    TextView desc = new TextView(activity);
    desc.setTextSize(13f);
    desc.setTextColor(0xFF455A64);
    desc.setPadding(0, 0, 0, pad / 2);
    desc.setText(
        "Combines 22,300+ built-in adult domains, performer names, explicit search phrases, web proxies, AI-NSFW tools, and anonymous viewers into a single high-speed filter.");
    root.addView(desc);

    final AlertDialog[] dlgRef = new AlertDialog[1];

    root.addView(
        createDialogSwitchRow(
            activity,
            "Enable 22,300+ Adult Keyword & Domain Filter",
            "Master switch for the built-in adult & threat filter pack.",
            isEnabled,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleBuiltinAdultPackToggle(newVal);
            }));

    root.addView(
        createDialogSwitchRow(
            activity,
            "Block Built-in Domains as On-Screen Keywords Too",
            "ON: Domain stems are blocked both when visited in browsers AND when typed/searched on screen across apps.\nOFF: Domains are only blocked when visited as URLs; performer & search phrases remain blocked as keywords.",
            domainsAsKeywords,
            newVal -> {
              if (!newVal && SelfControlManager.getDelayMinutes(activity) > 0) {
                Toast.makeText(
                        activity,
                        "Switching to URL-Only mode (domains will still be blocked when visited).",
                        Toast.LENGTH_SHORT)
                    .show();
              }
              SelfControlManager.setBuiltinPackDomainsAsKeywordsDirect(activity, newVal);
              refreshAllUi();
            }));

    android.widget.Button catBtn = new android.widget.Button(activity);
    catBtn.setAllCaps(false);
    catBtn.setText("⚙️ Customize Filter Categories (" + enabledSubPacks + " / 5 active)…");
    catBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showCustomizeBuiltinPackDialog();
        });
    root.addView(catBtn);

    android.widget.Button urlBtn = new android.widget.Button(activity);
    urlBtn.setAllCaps(false);
    urlBtn.setText("🚫 Custom Website URL Blocklist (" + customUrls.size() + " custom domains)…");
    urlBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showUrlBlocklistDialog();
        });
    root.addView(urlBtn);

    android.widget.Button exBtn = new android.widget.Button(activity);
    exBtn.setAllCaps(false);
    exBtn.setText("✅ Allowed Exceptions / Global Whitelist (" + ex.size() + " items)…");
    exBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showBuiltinPackExceptionsDialog();
        });
    root.addView(exBtn);

    android.widget.Button safeAppsBtn = new android.widget.Button(activity);
    safeAppsBtn.setAllCaps(false);
    safeAppsBtn.setText(
        "🛡️ Exempt Safe / Study Apps from Screen Scanner ("
            + SelfControlManager.getKeywordExemptPackages(activity).size()
            + " apps)…");
    safeAppsBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showKeywordExemptAppsPicker();
        });
    root.addView(safeAppsBtn);

    scroll.addView(root);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🛡️ Built-in Keyword & Domain Filter")
            .setView(scroll)
            .setPositiveButton("Done", (d, w) -> refreshAllUi())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showCustomWebsitesAndKeywordsHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<String> urls = SelfControlManager.getBrowserUrlBlocklist(activity);
    List<String> kws = SelfControlManager.getBlockedKeywords(activity);
    boolean urlAsKw = SelfControlManager.isUrlBlocklistAsKeywordsEnabled(activity);

    String[] items = {
      "🌐 Custom Website URL Blocklist ("
          + urls.size()
          + " blocked • "
          + (urlAsKw ? "URLs + Keywords" : "URLs Only")
          + ")…",
      "🔤 Custom On-Screen Blocked Keywords & Phrases (" + kws.size() + " blocked)…",
      "✅ Manage Whitelist & Safe App Exemptions…",
      "📋 View Blocked Events Audit Log…"
    };

    new AlertDialog.Builder(activity)
        .setTitle("🚫 Custom Blocked Websites & Keywords")
        .setItems(
            items,
            (d, which) -> {
              if (which == 0) {
                showUrlBlocklistDialog();
              } else if (which == 1) {
                showBlockedKeywordsDialog();
              } else if (which == 2) {
                showWhitelistAndSafeAppsHubDialog();
              } else if (which == 3) {
                showBlockedEventsLogDialog();
              }
            })
        .setPositiveButton("Done", null)
        .show();
  }

  private void showWhitelistAndSafeAppsHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    Set<String> ex = SelfControlManager.getBuiltinPackExceptionsSet(activity);
    Set<String> exemptApps = SelfControlManager.getKeywordExemptPackages(activity);
    List<SelfControlManager.BlockedEvent> logs = SelfControlManager.getBlockedEventsLog(activity);

    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    root.setPadding(pad, pad / 2, pad, pad / 2);

    TextView tip = new TextView(activity);
    tip.setTextSize(13f);
    tip.setTextColor(0xFF37474F);
    tip.setPadding(0, 0, 0, pad / 2);
    tip.setText(
        "💡 How to Troubleshoot a False Positive:\n"
            + "1. Tap '📋 View Blocked Events Audit Log' below (or the 📋 Log button in the top bar) to see the exact domain or keyword that triggered the block.\n"
            + "2. Add that domain/word to 'Allowed Domain & Keyword Whitelist', or exempt a trusted study/productivity app from the screen scanner.");
    root.addView(tip);

    final AlertDialog[] dlgRef = new AlertDialog[1];

    android.widget.Button wlBtn = new android.widget.Button(activity);
    wlBtn.setAllCaps(false);
    wlBtn.setText("✅ Allowed Domain & Keyword Whitelist (" + ex.size() + " whitelisted)…");
    wlBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showBuiltinPackExceptionsDialog();
        });
    root.addView(wlBtn);

    android.widget.Button appBtn = new android.widget.Button(activity);
    appBtn.setAllCaps(false);
    appBtn.setText(
        "📱 Exempt Safe / Study Apps from Screen Scanner ("
            + (exemptApps.isEmpty() ? "Default safe set" : exemptApps.size() + " custom apps")
            + ")…");
    appBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showKeywordExemptAppsPicker();
        });
    root.addView(appBtn);

    android.widget.Button logBtn = new android.widget.Button(activity);
    logBtn.setAllCaps(false);
    logBtn.setText("📋 View Blocked Events Audit Log (" + logs.size() + " events)…");
    logBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showBlockedEventsLogDialog();
        });
    root.addView(logBtn);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("✅ Whitelist & Safe App Exemptions")
            .setView(root)
            .setPositiveButton("Done", (d, w) -> refreshAllUi())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showInAppWebViewShieldDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean smartInject = SelfControlManager.isSmartWebViewEnforcementEnabled(activity);
    boolean blockInApp = SelfControlManager.isBlockInAppBrowsersEnabled(activity);
    Set<String> targeted = SelfControlManager.getBlockedInAppWebViewPackages(activity);

    android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    root.setPadding(pad, pad / 2, pad, pad / 2);

    TextView desc = new TextView(activity);
    desc.setTextSize(13f);
    desc.setTextColor(0xFF455A64);
    desc.setPadding(0, 0, 0, pad / 2);
    desc.setText(
        "Many apps (like Gmail, Telegram, X, or Reddit) open web links inside their own built-in mini-browser (WebView) instead of your main browser. Choose how CoreDPC should handle them:");
    root.addView(desc);

    final AlertDialog[] dlgRef = new AlertDialog[1];

    root.addView(
        createDialogSwitchRow(
            activity,
            "1. Filter In-App Mini-Browsers (Recommended)",
            "Keeps in-app mini-browsers working normally, while automatically enforcing your Website URL Blocklist, SafeSearch, and YouTube Restricted Mode inside them.",
            smartInject,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleBrowserPolicyToggle(
                  SelfControlManager.getSmartWebViewEnforcementKey(),
                  getString(R.string.self_control_smart_webview_title),
                  newVal);
            }));

    root.addView(
        createDialogSwitchRow(
            activity,
            "2. Close In-App Mini-Browsers Completely",
            "Whenever an app tries to open an embedded mini-browser window, CoreDPC immediately backs out of it so you can only browse in your main browser.",
            blockInApp,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleBrowserPolicyToggle(
                  SelfControlManager.getBlockInAppBrowsersKey(),
                  getString(R.string.self_control_block_in_app_browsers_title),
                  newVal);
            }));

    android.widget.Button targetBtn = new android.widget.Button(activity);
    targetBtn.setAllCaps(false);
    targetBtn.setText(
        "📱 Choose Which Apps Close Mini-Browsers ("
            + (targeted.isEmpty()
                ? "Currently: All Unmanaged Apps"
                : "Currently: " + targeted.size() + " Selected Apps")
            + ")…");
    targetBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showBlockedInAppWebViewAppsPicker();
        });
    root.addView(targetBtn);

    scroll.addView(root);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("In-App Mini-Browser Protection (WebViews)")
            .setView(scroll)
            .setPositiveButton("Done", (d, w) -> refreshAllUi())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  public void showBlockActionFeedbackAndAuditLogDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<SelfControlManager.BlockedEvent> logs = SelfControlManager.getBlockedEventsLog(activity);
    int toastMode = SelfControlManager.getScreenBlockToastMode(activity);
    String modeLabel = "Standard";
    if (toastMode == SelfControlManager.TOAST_MODE_CUSTOM) modeLabel = "Custom";
    else if (toastMode == SelfControlManager.TOAST_MODE_DIAGNOSTIC) modeLabel = "Diagnostic Masked";
    else if (toastMode == SelfControlManager.TOAST_MODE_DISCREET) modeLabel = "Discreet";
    else if (toastMode == SelfControlManager.TOAST_MODE_SILENT) modeLabel = "Silent";

    String[] options = {
      "📋 View Recent Blocked Events Audit Log (" + logs.size() + " recorded)",
      "🔔 Action Feedback Mode (Currently: " + modeLabel + ")"
    };

    new AlertDialog.Builder(activity)
        .setTitle("Block Action Feedback & Audit Log")
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                showBlockedEventsLogDialog();
              } else {
                showToastModeDialog();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showCustomizeBuiltinPackDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final String[] titles = {
      "Adult Websites & High-Yield Domain Stems (~8,900 sites)",
      "Performer Names & Explicit Search Phrases (~9,700 terms)",
      "Web Proxies, Mirrors & Cloud Browsers (~6,700 proxies)",
      "AI-NSFW, Deepfake & Undress Generators",
      "Anonymous Social Viewers (Imginn, Sotwe, TwStalker, Nitter…)"
    };
    final boolean[] originalChecked = {
      SelfControlManager.isPackSubAdultDomainsEnabled(activity),
      SelfControlManager.isPackSubPerformersEnabled(activity),
      SelfControlManager.isPackSubProxiesEnabled(activity),
      SelfControlManager.isPackSubAiNsfwEnabled(activity),
      SelfControlManager.isPackSubAnonViewersEnabled(activity)
    };
    final boolean[] checked = originalChecked.clone();

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_customize_pack_title)
        .setMultiChoiceItems(
            titles,
            checked,
            (dialog, which, isChecked) -> checked[which] = isChecked)
        .setPositiveButton(
            android.R.string.ok,
            (d, w) -> {
              boolean anyLoosened = false;
              for (int i = 0; i < 5; i++) {
                if (originalChecked[i] && !checked[i]) {
                  anyLoosened = true;
                  break;
                }
              }
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_PACK_SUB_CATEGORIES, "");

              if ((!anyLoosened && instantAllowed) || delayMin == 0) {
                SelfControlManager.setPackSubCategoriesDirect(
                    activity, checked[0], checked[1], checked[2], checked[3], checked[4]);
                Toast.makeText(activity, "Built-in pack categories updated", Toast.LENGTH_SHORT)
                    .show();
              } else {
                String csv =
                    checked[0]
                        + ","
                        + checked[1]
                        + ","
                        + checked[2]
                        + ","
                        + checked[3]
                        + ","
                        + checked[4];
                SelfControlManager.queuePendingChange(
                    activity,
                    SelfControlManager.ACTION_TYPE_SET_PACK_SUB_CATEGORIES,
                    SelfControlManager.ACTION_TYPE_SET_PACK_SUB_CATEGORIES,
                    "",
                    csv,
                    getString(R.string.self_control_pending_pack_categories));
                Toast.makeText(
                        activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                    .show();
              }
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showBuiltinPackExceptionsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final EditText input = new EditText(activity);
    input.setHint("e.g. example.com, medical term, false-positive word");
    input.setText(SelfControlManager.getBuiltinPackExceptionsRaw(activity));

    new AlertDialog.Builder(activity)
        .setTitle("✅ Allowed Domain & Keyword Whitelist")
        .setMessage(
            "How the Whitelist Works:\n"
                + "• Any domain or keyword entered here is whitelisted across BOTH the Built-in 22,300+ Filter Pack AND the On-Screen Keyword / URL Scanner (preventing false positives).\n"
                + "• 💡 Tip: Not sure which exact word or domain triggered a block? Tap '📋 Check Log' below (or '📋 Log' in the top bar) to see the exact trigger!\n"
                + "• Note: External DNS-level blocks (like CleanBrowsing) are controlled by the DNS server itself.\n"
                + "• Adding new exceptions requires waiting out your cooldown delay:")
        .setView(input)
        .setNeutralButton(
            "📋 Check Log",
            (dialog, which) -> showBlockedEventsLogDialog())
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              String newRaw = input.getText().toString().trim();
              Set<String> oldSet = SelfControlManager.getBuiltinPackExceptionsSet(activity);
              Set<String> newSet = new HashSet<>();
              for (String part : newRaw.split("[,\\n\\r]+")) {
                if (!part.trim().isEmpty()) {
                  newSet.add(part.trim().toLowerCase(Locale.ROOT));
                }
              }
              // Tightening = removing exceptions (oldSet contains all of newSet)
              boolean isTightening = oldSet.containsAll(newSet);
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS, "");

              if ((isTightening && instantAllowed) || delayMin == 0) {
                SelfControlManager.setBuiltinPackExceptionsDirect(activity, newRaw);
                Toast.makeText(activity, "Allowed exceptions updated", Toast.LENGTH_SHORT)
                    .show();
              } else {
                SelfControlManager.queuePendingChange(
                    activity,
                    SelfControlManager.ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS,
                    SelfControlManager.ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS,
                    "",
                    newRaw,
                    getString(R.string.self_control_pending_pack_exceptions));
                Toast.makeText(
                        activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                    .show();
              }
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void handleLockAccessibilityToggle(boolean enable) {
    Context context = getActivity();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setLockAccessibilityInSettingsDirect(context, enable);
      Toast.makeText(
              context,
              enable
                  ? "Accessibility Guard locked in Android Settings"
                  : "Accessibility Guard unlocked in Settings",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS,
          "",
          Boolean.toString(enable),
          getString(
              R.string.self_control_pending_lock_accessibility,
              enable ? "Enable" : "Disable"));
    }
  }

  private void handleLockSpecialAccessToggle(boolean enable, Runnable onComplete) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setLockSpecialAccessSettingsDirect(activity, enable);
      Toast.makeText(
              activity,
              enable
                  ? "Special App Access screens locked in Android Settings"
                  : "Special App Access screens unlocked in Settings",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
      if (onComplete != null) {
        onComplete.run();
      }
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_LOCK_SPECIAL_ACCESS_SETTINGS,
          "",
          Boolean.toString(enable),
          (enable ? "Enable" : "Disable") + " Special App Access Settings Lock");
    }
  }

  private void showSpecialAccessLockInfoDialog(Runnable onBack) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String infoText =
        "🔒 WHY LOCK SPECIAL APP ACCESS SCREENS?\n\n"
            + "• On many OEMs (such as Samsung One UI and Xiaomi HyperOS), Android's 'Special app access' screens—including Usage Data Access, Appear on Top (Display over other apps), Notification Access, Alarms & Reminders, All Files Access, Modify System Settings, and Device Admin Apps—display toggle switches directly on a flat list of apps without opening a per-app detail page.\n\n"
            + "• When this option is ON, CoreDPC immediately blocks opening the Special App Access menu and those toggle lists in Android Settings, preventing anyone from flipping off Usage Access or Overlay permissions for CoreDPC or your Protected Companion Apps.\n\n"
            + "💡 SETUP TIP:\n"
            + "1. First, grant Usage Access, Appear on Top, or Notification Access to CoreDPC and any companion apps you want to use.\n"
            + "2. Then turn ON 'Lock Special App Access Screens in Settings'.\n"
            + "3. Turning this option OFF later will require waiting out your Cooldown Delay.";
    new AlertDialog.Builder(activity)
        .setTitle("ℹ️ Special App Access Lock")
        .setMessage(infoText)
        .setPositiveButton(
            android.R.string.ok,
            (d, w) -> {
              if (onBack != null) {
                onBack.run();
              }
            })
        .show();
  }

  private void showKeywordExemptAppsPicker() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<String> allPkgs = getLauncherPackageList(activity);
    Set<String> currentExempt =
        new HashSet<>(SelfControlManager.getKeywordExemptPackages(activity));
    Set<String> originalExempt = new HashSet<>(currentExempt);

    String[] labels = new String[allPkgs.size()];
    boolean[] checked = new boolean[allPkgs.size()];
    for (int i = 0; i < allPkgs.size(); i++) {
      String pkg = allPkgs.get(i);
      labels[i] = SelfControlManager.getAppLabel(activity, pkg) + " (" + pkg + ")";
      checked[i] = currentExempt.contains(pkg);
    }

    new AlertDialog.Builder(activity)
        .setTitle("✅ Exempt Safe / Study Apps from Screen Scanner")
        .setMultiChoiceItems(
            labels,
            checked,
            (dialog, which, isChecked) -> {
              if (isChecked) {
                currentExempt.add(allPkgs.get(which));
              } else {
                currentExempt.remove(allPkgs.get(which));
              }
            })
        .setNeutralButton(
            "✨ Auto-Add Safe Study Apps",
            (dialog, which) -> {
              Set<String> recommended =
                  SelfControlManager.getRecommendedSafeProductivityApps(activity);
              if (recommended.isEmpty()) {
                Toast.makeText(
                        activity,
                        "No additional productivity/study apps (Docs, Drive, Keep, Notion, etc.) detected on device.",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              currentExempt.addAll(recommended);
              saveOrQueueKeywordExemptApps(activity, originalExempt, currentExempt);
            })
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) ->
                saveOrQueueKeywordExemptApps(activity, originalExempt, currentExempt))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void saveOrQueueKeywordExemptApps(
      Activity activity, Set<String> originalExempt, Set<String> currentExempt) {
    boolean isTightening = originalExempt.containsAll(currentExempt);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES, "");
    String raw = TextUtils.join(",", currentExempt);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setKeywordExemptPackagesDirect(activity, currentExempt);
      Toast.makeText(
              activity,
              "Safe app exemptions updated (" + currentExempt.size() + " apps)",
              Toast.LENGTH_SHORT)
          .show();
    } else {
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES,
          SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES,
          "",
          raw,
          getString(R.string.self_control_pending_keyword_exempt));
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
  }

  private void showBlockedInAppWebViewAppsPicker() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<String> rawPkgs = getLauncherPackageList(activity);
    List<String> allPkgs = new ArrayList<>();
    String myPkg = activity.getPackageName();
    for (String pkg : rawPkgs) {
      if (!pkg.equals(myPkg) && !SelfControlManager.isExemptSystemPackage(activity, pkg)) {
        allPkgs.add(pkg);
      }
    }

    Set<String> currentBlocked =
        new HashSet<>(SelfControlManager.getBlockedInAppWebViewPackages(activity));
    Set<String> originalBlocked = new HashSet<>(currentBlocked);

    String[] labels = new String[allPkgs.size()];
    boolean[] checked = new boolean[allPkgs.size()];
    for (int i = 0; i < allPkgs.size(); i++) {
      String pkg = allPkgs.get(i);
      labels[i] = SelfControlManager.getAppLabel(activity, pkg) + " (" + pkg + ")";
      checked[i] = currentBlocked.contains(pkg);
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_blocked_in_app_webview_apps_title)
        .setMultiChoiceItems(
            labels,
            checked,
            (dialog, which, isChecked) -> {
              if (isChecked) {
                currentBlocked.add(allPkgs.get(which));
              } else {
                currentBlocked.remove(allPkgs.get(which));
              }
            })
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              // Tightening = adding more apps to be blocked. Loosening = removing apps.
              boolean isTightening = currentBlocked.containsAll(originalBlocked);
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS, "");
              String raw = TextUtils.join(",", currentBlocked);

              if ((isTightening && instantAllowed) || delayMin == 0) {
                SelfControlManager.setBlockedInAppWebViewPackagesDirect(activity, currentBlocked);
                Toast.makeText(activity, "Targeted app list updated", Toast.LENGTH_SHORT).show();
              } else {
                SelfControlManager.queuePendingChange(
                    activity,
                    SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS,
                    SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS,
                    "",
                    raw,
                    getString(R.string.self_control_pending_blocked_in_app_webviews));
                Toast.makeText(
                        activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                    .show();
              }
              refreshAllUi();
            })
        .setNeutralButton(
            R.string.self_control_blocked_in_app_webview_apps_clear_all,
            (dialog, which) -> {
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS, "");
              if (originalBlocked.isEmpty()) {
                return;
              }
              if (delayMin == 0) {
                SelfControlManager.setBlockedInAppWebViewPackagesDirect(
                    activity, Collections.emptySet());
                Toast.makeText(activity, "Targeted app list cleared (all apps protected)", Toast.LENGTH_SHORT).show();
              } else {
                SelfControlManager.queuePendingChange(
                    activity,
                    SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS,
                    SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS,
                    "",
                    "",
                    getString(R.string.self_control_pending_blocked_in_app_webviews));
                Toast.makeText(
                        activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                    .show();
              }
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showProtectedCompanionsPicker() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    Set<String> currentCompanions =
        new HashSet<>(SelfControlManager.getProtectedCompanionApps(activity));

    android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    root.setPadding(pad, pad / 2, pad, pad / 2);

    TextView desc = new TextView(activity);
    desc.setTextSize(13f);
    desc.setTextColor(0xFF455A64);
    desc.setPadding(0, 0, 0, pad / 2);
    desc.setText(
        "Protect specific apps (like companion blockers, accountability apps, or tools you never want tampered with). Tap any protected app below to choose which exact protections apply to it:");
    root.addView(desc);

    final AlertDialog[] dlgRef = new AlertDialog[1];

    if (currentCompanions.isEmpty()) {
      TextView emptyTv = new TextView(activity);
      emptyTv.setText("No apps are currently protected in Guardian Mode.\nTap '➕ Add or Remove Protected Apps…' below to select apps.");
      emptyTv.setTextSize(14f);
      emptyTv.setPadding(0, 12, 0, 20);
      root.addView(emptyTv);
    } else {
      List<String> sorted = new ArrayList<>(currentCompanions);
      Collections.sort(
          sorted,
          (a, b) ->
              SelfControlManager.getAppLabel(activity, a)
                  .compareToIgnoreCase(SelfControlManager.getAppLabel(activity, b)));
      for (String pkg : sorted) {
        String label = SelfControlManager.getAppLabel(activity, pkg);
        int mask = SelfControlManager.getGuardianAppOptionsMask(activity, pkg);
        List<String> activeProt = new ArrayList<>();
        if ((mask & SelfControlManager.GUARDIAN_OPT_UNINSTALL) != 0) activeProt.add("No-Uninstall");
        if ((mask & SelfControlManager.GUARDIAN_OPT_APP_INFO) != 0) activeProt.add("No-ForceStop");
        if ((mask & SelfControlManager.GUARDIAN_OPT_PERMISSIONS) != 0) activeProt.add("Lock-Perms");
        if ((mask & SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG) != 0) activeProt.add("A11y-Watchdog");
        String summary =
            activeProt.isEmpty() ? "No protections checked" : TextUtils.join(" • ", activeProt);

        android.widget.Button appBtn = new android.widget.Button(activity);
        appBtn.setAllCaps(false);
        appBtn.setText("🛡️ " + label + "\n(" + summary + " — Tap to Customize)");
        appBtn.setOnClickListener(
            v -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showPerAppGuardianOptionsDialog(pkg);
            });
        root.addView(appBtn);
      }
    }

    android.widget.Button addRemoveBtn = new android.widget.Button(activity);
    addRemoveBtn.setAllCaps(false);
    addRemoveBtn.setText("➕ Add or Remove Protected Apps…");
    addRemoveBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showAddRemoveProtectedAppsDialog();
        });
    root.addView(addRemoveBtn);

    boolean specialLocked = SelfControlManager.isLockSpecialAccessSettingsEnabled(activity);
    root.addView(
        createDialogSwitchRow(
            activity,
            "🔒 Lock Special App Access Screens in Settings",
            "Blocks flat-list Special Access toggle screens (Usage Access, Appear on Top, Notification Access, Alarms, Modify System Settings) across all OEMs. Grant needed permissions first before enabling.",
            specialLocked,
            newVal -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleLockSpecialAccessToggle(newVal, this::showProtectedCompanionsPicker);
            }));

    android.widget.Button specialInfoBtn = new android.widget.Button(activity);
    specialInfoBtn.setAllCaps(false);
    specialInfoBtn.setText("ℹ️ Info: How Special App Access Lock Works");
    specialInfoBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showSpecialAccessLockInfoDialog(this::showProtectedCompanionsPicker);
        });
    root.addView(specialInfoBtn);

    android.widget.Button oemBtn = new android.widget.Button(activity);
    oemBtn.setAllCaps(false);
    oemBtn.setText("⚡ Open OEM Autostart & Battery Manager");
    oemBtn.setOnClickListener(
        v -> {
          try {
            startActivity(SelfControlManager.getOemAutostartIntent(activity));
          } catch (Exception e) {
            Toast.makeText(activity, "Unable to launch OEM manager", Toast.LENGTH_SHORT).show();
          }
        });
    root.addView(oemBtn);

    scroll.addView(root);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🛡️ Protected Apps (Guardian Mode)")
            .setView(scroll)
            .setPositiveButton("Done", (d, w) -> refreshAllUi())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showPerAppGuardianOptionsDialog(String pkg) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String label = SelfControlManager.getAppLabel(activity, pkg);
    final int originalMask = SelfControlManager.getGuardianAppOptionsMask(activity, pkg);
    final int[] mask = {originalMask};

    android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    root.setPadding(pad, pad / 2, pad, pad / 2);

    root.addView(
        createDialogSwitchRow(
            activity,
            "1. Block Uninstall (OS Hardware Lock)",
            "Uses DevicePolicyManager.setUninstallBlocked so the app cannot be uninstalled from the launcher, Play Store, or Settings.",
            (mask[0] & SelfControlManager.GUARDIAN_OPT_UNINSTALL) != 0,
            newVal -> {
              if (newVal) mask[0] |= SelfControlManager.GUARDIAN_OPT_UNINSTALL;
              else mask[0] &= ~SelfControlManager.GUARDIAN_OPT_UNINSTALL;
            }));

    root.addView(
        createDialogSwitchRow(
            activity,
            "2. Block Force Stop, Disable & Clear Storage (OS + UI Lock)",
            "Uses Android's OS-level setUserControlDisabledPackages (API 30+) to grey out Force Stop, Disable, and Clear Data/Storage buttons on all OEMs, and blocks opening App Info.",
            (mask[0] & SelfControlManager.GUARDIAN_OPT_APP_INFO) != 0,
            newVal -> {
              if (newVal) mask[0] |= SelfControlManager.GUARDIAN_OPT_APP_INFO;
              else mask[0] &= ~SelfControlManager.GUARDIAN_OPT_APP_INFO;
            }));

    root.addView(
        createDialogSwitchRow(
            activity,
            "3. Lock Special Permissions & Battery Optimization",
            "Auto-grants runtime permissions and blocks revoking Usage Access, Display Over Other Apps, or Battery Unrestricted mode.",
            (mask[0] & SelfControlManager.GUARDIAN_OPT_PERMISSIONS) != 0,
            newVal -> {
              if (newVal) mask[0] |= SelfControlManager.GUARDIAN_OPT_PERMISSIONS;
              else mask[0] &= ~SelfControlManager.GUARDIAN_OPT_PERMISSIONS;
            }));

    root.addView(
        createDialogSwitchRow(
            activity,
            "4. Accessibility Service Watchdog",
            "Blocks disabling this app's Accessibility Service in Settings (and auto-re-enables it if WRITE_SECURE_SETTINGS is granted).",
            (mask[0] & SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG) != 0,
            newVal -> {
              if (newVal) mask[0] |= SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG;
              else mask[0] &= ~SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG;
            }));

    scroll.addView(root);

    new AlertDialog.Builder(activity)
        .setTitle("🛡️ Protections for " + label)
        .setView(scroll)
        .setPositiveButton(
            "Save",
            (d, w) -> {
              boolean anyRemoved = (originalMask & ~mask[0]) != 0;
              int delayMin = SelfControlManager.getDelayMinutes(activity);
              if (anyRemoved && delayMin > 0) {
                Toast.makeText(
                        activity,
                        "Note: Unchecking active protections while a delay is active is blocked to prevent bypass. To remove an app from Guardian Mode, use 'Add or Remove Protected Apps' (subject to cooldown delay).",
                        Toast.LENGTH_LONG)
                    .show();
                mask[0] |= originalMask;
              }
              SelfControlManager.setGuardianAppOptionsMaskDirect(activity, pkg, mask[0]);
              Toast.makeText(
                      activity,
                      "Updated protections for " + label,
                      Toast.LENGTH_SHORT)
                  .show();
              refreshAllUi();
              showProtectedCompanionsPicker();
            })
        .setNegativeButton(
            "Back",
            (d, w) -> showProtectedCompanionsPicker())
        .show();
  }

  private void showAddRemoveProtectedAppsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<String> rawPkgs = getSafeSystemAndLauncherPackageList(activity);
    List<String> allPkgs = new ArrayList<>();
    String myPkg = activity.getPackageName();
    for (String pkg : rawPkgs) {
      if (!pkg.equals(myPkg)) {
        allPkgs.add(pkg);
      }
    }

    Set<String> currentCompanions =
        new HashSet<>(SelfControlManager.getProtectedCompanionApps(activity));
    Set<String> originalCompanions = new HashSet<>(currentCompanions);

    String[] labels = new String[allPkgs.size()];
    boolean[] checked = new boolean[allPkgs.size()];
    for (int i = 0; i < allPkgs.size(); i++) {
      String pkg = allPkgs.get(i);
      String label = SelfControlManager.getAppLabel(activity, pkg);
      boolean isProt = currentCompanions.contains(pkg);
      checked[i] = isProt;
      labels[i] = label + " (" + pkg + ")";
    }

    new AlertDialog.Builder(activity)
        .setTitle("Select Protected Apps (Guardian Mode)")
        .setMultiChoiceItems(
            labels,
            checked,
            (dialog, which, isChecked) -> {
              if (isChecked) {
                currentCompanions.add(allPkgs.get(which));
              } else {
                currentCompanions.remove(allPkgs.get(which));
              }
            })
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              boolean isRelaxing = !currentCompanions.containsAll(originalCompanions);
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_PROTECTED_COMPANIONS, "");
              String raw = TextUtils.join(",", currentCompanions);

              if ((!isRelaxing && instantAllowed) || delayMin == 0) {
                SelfControlManager.setProtectedCompanionAppsDirect(activity, currentCompanions);
                Toast.makeText(
                        activity,
                        "Protected apps updated (" + currentCompanions.size() + " apps)",
                        Toast.LENGTH_SHORT)
                    .show();
                refreshAllUi();
                showProtectedCompanionsPicker();
              } else {
                confirmAndQueuePendingChange(
                    SelfControlManager.ACTION_TYPE_SET_PROTECTED_COMPANIONS,
                    "",
                    raw,
                    getString(R.string.self_control_pending_companion_guardian));
              }
            })
        .setNegativeButton(
            android.R.string.cancel,
            (d, w) -> showProtectedCompanionsPicker())
        .show();
  }

  private void showToastModeDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] options = {
      "Standard — Shows 'Restricted by Device Policy' (Default)",
      "Custom Message… — Set your own popup reminder text",
      "Diagnostic Masked — Shows 'Blocked keyword [ab***]'",
      "Discreet — Shows 'Restricted by Device Policy'",
      "Silent — Navigates away silently with no popup"
    };
    int currentMode = SelfControlManager.getScreenBlockToastMode(activity);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_toast_mode_title)
        .setSingleChoiceItems(
            options,
            currentMode,
            (dialog, which) -> {
              if (which == SelfControlManager.TOAST_MODE_CUSTOM) {
                dialog.dismiss();
                showCustomToastMessagePrompt();
              } else {
                SelfControlManager.setScreenBlockToastMode(activity, which);
                dialog.dismiss();
                refreshAllUi();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showCustomToastMessagePrompt() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final EditText input = new EditText(activity);
    input.setHint(R.string.self_control_toast_mode_custom_hint);
    input.setText(SelfControlManager.getCustomToastMessage(activity));
    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_toast_mode_custom_prompt)
        .setMessage("Enter the reminder text shown when a distraction is blocked:")
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              String msg = input.getText().toString().trim();
              SelfControlManager.setCustomToastMessage(activity, msg);
              SelfControlManager.setScreenBlockToastMode(
                  activity, SelfControlManager.TOAST_MODE_CUSTOM);
              Toast.makeText(activity, "Custom popup message saved", Toast.LENGTH_SHORT).show();
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showBlockedEventsLogDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<SelfControlManager.BlockedEvent> logs =
        SelfControlManager.getBlockedEventsLog(activity);
    if (logs.isEmpty()) {
      new AlertDialog.Builder(activity)
          .setTitle(R.string.self_control_blocked_logs_title)
          .setMessage(R.string.self_control_blocked_logs_empty)
          .setPositiveButton(android.R.string.ok, null)
          .show();
      return;
    }

    SimpleDateFormat sdf = new SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault());
    PackageManager pm = activity.getPackageManager();
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < logs.size(); i++) {
      SelfControlManager.BlockedEvent ev = logs.get(i);
      String appName = ev.packageName;
      try {
        ApplicationInfo ai = pm.getApplicationInfo(ev.packageName, 0);
        CharSequence label = pm.getApplicationLabel(ai);
        if (!TextUtils.isEmpty(label)) {
          appName = label.toString() + " (" + ev.packageName + ")";
        }
      } catch (Exception ignored) {
      }
      sb.append("• ").append(sdf.format(new Date(ev.timestamp))).append("\n")
          .append("   App: ").append(appName).append("\n")
          .append("   Action: ").append(ev.reason).append("\n");
      if (!TextUtils.isEmpty(ev.detail)) {
        sb.append("   Trigger: ").append(ev.detail).append("\n");
      }
      if (i < logs.size() - 1) {
        sb.append("\n");
      }
    }

    ScrollView scrollView = new ScrollView(activity);
    TextView textView = new TextView(activity);
    textView.setText(sb.toString());
    int pad = (int) (16 * getResources().getDisplayMetrics().density);
    textView.setPadding(pad, pad, pad, pad);
    textView.setTextIsSelectable(true);
    scrollView.addView(textView);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_blocked_logs_title)
        .setView(scrollView)
        .setPositiveButton(android.R.string.ok, null)
        .setNegativeButton(
            "✅ Whitelist / Exempt…",
            (dialog, which) -> showWhitelistAndSafeAppsHubDialog())
        .setNeutralButton(
            "Clear Logs",
            (dialog, which) -> {
              SelfControlManager.clearBlockedEventsLog(activity);
              Toast.makeText(activity, "Activity logs cleared", Toast.LENGTH_SHORT).show();
              refreshAllUi();
            })
        .show();
  }

  @Override
  public void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    Activity activity = getActivity();
    if (activity == null || resultCode != Activity.RESULT_OK || data == null) {
      return;
    }
    Uri uri = data.getData();
    if (uri == null) {
      return;
    }

    int takeFlags =
        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    try {
      activity.getContentResolver().takePersistableUriPermission(uri, takeFlags);
    } catch (SecurityException e) {
      Log.w(TAG, "Failed taking persistable URI permission for " + uri, e);
    }

    if (requestCode == REQUEST_CODE_IMPORT_KEYWORDS_FILE) {
      String importedText = SelfControlManager.readBackupFromUri(activity, uri);
      if (!TextUtils.isEmpty(importedText)) {
        String existing = SelfControlManager.getBlockedKeywordsRaw(activity);
        String combined =
            TextUtils.isEmpty(existing) ? importedText : (existing + "\n" + importedText);
        SelfControlManager.setBlockedKeywordsDirect(activity, combined);
        Toast.makeText(
                activity,
                "Imported & indexed keywords ("
                    + SelfControlManager.getBlockedKeywords(activity).size()
                    + " total)!",
                Toast.LENGTH_LONG)
            .show();
        refreshAllUi();
      }
    } else if (requestCode == REQUEST_CODE_IMPORT_URLS_FILE) {
      String importedText = SelfControlManager.readBackupFromUri(activity, uri);
      if (!TextUtils.isEmpty(importedText)) {
        String existing = SelfControlManager.getBrowserUrlBlocklistRaw(activity);
        String combined =
            TextUtils.isEmpty(existing) ? importedText : (existing + "\n" + importedText);
        requestUpdateUrlBlocklist(combined);
      }
    }
  }

  private void showDelaySelectionDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }

    String[] options = new String[PRESET_DELAY_MINUTES.length + 1];
    for (int i = 0; i < PRESET_DELAY_MINUTES.length; i++) {
      options[i] = formatDelayOptionLabel(PRESET_DELAY_MINUTES[i]);
    }
    options[PRESET_DELAY_MINUTES.length] = getString(R.string.self_control_delay_custom_option);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_delay_title)
        .setItems(
            options,
            (dialog, which) -> {
              if (which < PRESET_DELAY_MINUTES.length) {
                requestSetDelayMinutes(PRESET_DELAY_MINUTES[which]);
              } else {
                showCustomDelayPrompt();
              }
            })
        .setNeutralButton(
            "💡 Delay Guide & Recommendations",
            (dialog, which) -> showDelayRecommendationsGuideDialog())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showDelayRecommendationsGuideDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("💡 Cooldown Delay Guide & Recommendations")
        .setMessage(
            "How Cooldown Delay Works:\n"
                + "• Tightening protection (adding blocks or increasing delay) takes effect immediately.\n"
                + "• Loosening protection (turning off a filter or reducing delay) starts a countdown timer. Once the countdown finishes, you have a 30-minute confirmation window to tap 'Apply Now' before the request automatically expires.\n\n"
                + "Recommended Delay Progression:\n"
                + "• Day 1 (Setup & Testing — 0m or 5m): Keep the delay at 0 or 5 minutes while you test your DNS, websites, and app rules so you can fix any mistake right away.\n"
                + "• Week 1 (Initial Buffer — 15m to 30m): Long enough for a sudden urge or impulse to pass, while still allowing same-day adjustments.\n"
                + "• Everyday Sweet Spot (1 hour to 6 hours): Strong protection against impulsive changes without locking you out overnight.\n"
                + "• Maximum Protection (12h to 48h): Forces you to sleep on any decision before weakening your setup.\n\n"
                + "🔒 Pro Tip — Two-Tier Delay:\n"
                + "In Settings -> 'Minimum Delay for Critical Protections', you can set a longer minimum delay (e.g. 6h or 24h) specifically for your Adult Filter, DNS, and SafeSearch while keeping your main delay short (e.g. 5m or 15m) for normal apps!")
        .setPositiveButton(
            "Choose Delay…",
            (d, w) -> showDelaySelectionDialog())
        .setNegativeButton(android.R.string.ok, null)
        .show();
  }

  private void showCustomDelayPrompt() {
    Activity activity = getActivity();
    final EditText input = new EditText(activity);
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    input.setHint(R.string.self_control_delay_custom_hint);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_delay_title)
        .setMessage(
            "Recommended starting point: 15 to 30 minutes.\n"
                + "Recommended daily sweet spot: 30 to 60 minutes.\n"
                + "Hardcore focus: 2 to 4 hours (120–240 min).\n"
                + "Behavioral benchmark: 24 hours (1,440 min).\n"
                + "Maximum safety cap: 2,880 minutes (48 hours).\n\n"
                + "Enter cooldown duration in minutes:")
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              try {
                int minutes = Integer.parseInt(input.getText().toString().trim());
                if (minutes > SelfControlManager.MAX_DELAY_MINUTES) {
                  Toast.makeText(
                          activity,
                          "Delay capped at 2,880 minutes (48 hours) for safety",
                          Toast.LENGTH_LONG)
                      .show();
                  minutes = SelfControlManager.MAX_DELAY_MINUTES;
                }
                if (minutes >= 0) {
                  requestSetDelayMinutes(minutes);
                }
              } catch (NumberFormatException ignored) {
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestSetDelayMinutes(int newMinutes) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    int currentMinutes = SelfControlManager.getDelayMinutes(context);
    boolean isTightening = newMinutes > currentMinutes;
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);

    if ((isTightening && instantAllowed) || currentMinutes == 0) {
      SelfControlManager.setDelayMinutesDirect(context, newMinutes);
      Toast.makeText(
              context,
              getString(R.string.self_control_delay_updated_toast, formatMinutesLabel(newMinutes)),
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      String title =
          getString(R.string.self_control_pending_set_delay_title, formatMinutesLabel(newMinutes));
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_DELAY,
          "",
          String.valueOf(newMinutes),
          title);
    }
  }

  private String formatDelayOptionLabel(int minutes) {
    if (minutes == 0) {
      return getString(R.string.self_control_delay_zero);
    } else if (minutes == 5) {
      return "5 minutes (Quick friction against accidental taps)";
    } else if (minutes == 15) {
      return "15 minutes (Short urge cooling-off buffer)";
    } else if (minutes == 30) {
      return "30 minutes (Standard impulse buffer)";
    } else if (minutes == 60) {
      return "1 hour (Recommended everyday balance)";
    } else if (minutes == 180) {
      return "3 hours (Extended cooling-off wait)";
    } else if (minutes == 360) {
      return "6 hours (Strong multi-hour buffer)";
    } else if (minutes == 720) {
      return "12 hours (Overnight / Next-day wait)";
    } else if (minutes == 1440) {
      return "24 hours (1 Day — Sleep on it before changing)";
    } else if (minutes == 2880) {
      return "48 hours (2 Days — Maximum safety cap)";
    } else {
      return formatMinutesLabel(minutes);
    }
  }

  private String formatMinutesLabel(int minutes) {
    if (minutes == 0) {
      return getString(R.string.self_control_delay_zero);
    } else if (minutes % 1440 == 0) {
      int days = minutes / 1440;
      return days == 1 ? "24 hours (1 day)" : (days * 24) + " hours (" + days + " days)";
    } else if (minutes % 60 == 0) {
      int hours = minutes / 60;
      return hours == 1 ? "1 hour" : hours + " hours";
    } else {
      return minutes == 1 ? "1 minute" : minutes + " minutes";
    }
  }

  private String getInstallModeSummary(int mode) {
    switch (mode) {
      case SelfControlManager.INSTALL_MODE_SMART:
        return getString(R.string.self_control_install_mode_smart);
      case SelfControlManager.INSTALL_MODE_HARD:
        return getString(R.string.self_control_install_mode_hard);
      case SelfControlManager.INSTALL_MODE_OFF:
      default:
        return getString(R.string.self_control_install_mode_off);
    }
  }
}
