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
  private static final int[] PRESET_DELAY_MINUTES = {0, 15, 30, 60, 120, 240, 480, 720, 1440, 2880};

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
  private InfoSwitchPreference mBlockUnmanagedBrowsersPreference;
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

    // 3. DNS, Domain & Search Filtering
    PreferenceCategory dnsSearchCategory = new PreferenceCategory(prefContext);
    dnsSearchCategory.setTitle("🌐 DNS, Domain & Search Filtering");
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

    mBuiltinContentFilterPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_builtin_pack_title,
                    R.string.self_control_builtin_pack_info));
    mBuiltinContentFilterPreference.setTitle(R.string.self_control_builtin_pack_title);
    mBuiltinContentFilterPreference.setKey("builtin_content_filter");
    mBuiltinContentFilterPreference.setOnPreferenceClickListener(
        pref -> {
          showBuiltinContentFilterHubDialog();
          return true;
        });
    dnsSearchCategory.addPreference(mBuiltinContentFilterPreference);

    mBrowserBlocklistPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_browser_blocklist_title,
                    R.string.self_control_browser_blocklist_info));
    mBrowserBlocklistPreference.setTitle(R.string.self_control_browser_blocklist_title);
    mBrowserBlocklistPreference.setKey("browser_blocklist");
    mBrowserBlocklistPreference.setOnPreferenceClickListener(
        pref -> {
          showUrlBlocklistDialog();
          return true;
        });
    dnsSearchCategory.addPreference(mBrowserBlocklistPreference);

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

    // 4. Browser & WebView Hardening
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
    mLockDefaultAppsPreference.setTitle("🔒 Lock Default Browser & Link Handlers");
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

    mSmartWebViewPreference =
        createBrowserSwitch(
            prefContext,
            SelfControlManager.getSmartWebViewEnforcementKey(),
            R.string.self_control_smart_webview_title,
            R.string.self_control_smart_webview_summary,
            R.string.self_control_smart_webview_info);
    browserCategory.addPreference(mSmartWebViewPreference);

    mBlockUnmanagedBrowsersPreference =
        new InfoSwitchPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_block_unmanaged_browsers_title,
                    R.string.self_control_block_unmanaged_browsers_info));
    mBlockUnmanagedBrowsersPreference.setTitle(
        R.string.self_control_block_unmanaged_browsers_title);
    mBlockUnmanagedBrowsersPreference.setKey("block_unmanaged_browsers");
    mBlockUnmanagedBrowsersPreference.setSummary(
        R.string.self_control_block_unmanaged_browsers_summary);
    mBlockUnmanagedBrowsersPreference.setOnPreferenceChangeListener(
        (pref, newValue) -> {
          handleBlockUnmanagedBrowsersToggle((Boolean) newValue);
          return false;
        });
    browserCategory.addPreference(mBlockUnmanagedBrowsersPreference);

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
                    R.string.self_control_block_in_app_browsers_title,
                    R.string.self_control_block_in_app_browsers_info));
    mBlockInAppBrowsersPreference.setTitle(R.string.self_control_block_in_app_browsers_title);
    mBlockInAppBrowsersPreference.setKey("block_in_app_browsers");
    mBlockInAppBrowsersPreference.setOnPreferenceClickListener(
        pref -> {
          showInAppWebViewShieldDialog();
          return true;
        });
    browserCategory.addPreference(mBlockInAppBrowsersPreference);

    // 5. Application Controls & Installation
    PreferenceCategory appCategory = new PreferenceCategory(prefContext);
    appCategory.setTitle("📱 Application Controls & Installation");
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
    mProtectedCompanionsPreference.setTitle(R.string.self_control_companion_guardian_title);
    mProtectedCompanionsPreference.setKey("protected_companions");
    mProtectedCompanionsPreference.setOnPreferenceClickListener(
        pref -> {
          showProtectedCompanionsPicker();
          return true;
        });
    appCategory.addPreference(mProtectedCompanionsPreference);

    // 6. On-Screen Content & Accessibility Guard
    PreferenceCategory a11yCategory = new PreferenceCategory(prefContext);
    a11yCategory.setTitle("🔍 On-Screen Content & Accessibility Guard");
    screen.addPreference(a11yCategory);

    mAccessibilityGuardPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_accessibility_status_title,
                    R.string.self_control_accessibility_status_info));
    mAccessibilityGuardPreference.setTitle(R.string.self_control_accessibility_status_title);
    mAccessibilityGuardPreference.setKey("accessibility_guard");
    mAccessibilityGuardPreference.setOnPreferenceClickListener(
        pref -> {
          Activity act = getActivity();
          if (act != null
              && !SelfControlManager.isAccessibilityGuardServiceEnabled(act)
              && SelfControlManager.tryAutoReEnableAccessibilityService(act)) {
            Toast.makeText(
                    act,
                    "Screen Accessibility Guard enabled automatically!",
                    Toast.LENGTH_SHORT)
                .show();
            refreshAllUi();
            return true;
          }
          try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
          } catch (Exception e) {
            Log.w(TAG, "Failed opening accessibility settings activity", e);
          }
          return true;
        });
    a11yCategory.addPreference(mAccessibilityGuardPreference);

    mLockAccessibilityPreference =
        new InfoSwitchPreference(
            prefContext,
            false,
            () -> showWriteSecureSettingsDialog());
    mLockAccessibilityPreference.setTitle(R.string.self_control_lock_accessibility_title);
    mLockAccessibilityPreference.setKey("lock_accessibility");
    mLockAccessibilityPreference.setSummary(R.string.self_control_lock_accessibility_summary);
    mLockAccessibilityPreference.setOnPreferenceChangeListener(
        (pref, newValue) -> {
          handleLockAccessibilityToggle((Boolean) newValue);
          return false;
        });
    a11yCategory.addPreference(mLockAccessibilityPreference);

    mBlockedKeywordsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_keywords_title, R.string.self_control_keywords_info));
    mBlockedKeywordsPreference.setTitle(R.string.self_control_keywords_title);
    mBlockedKeywordsPreference.setKey("blocked_keywords");
    mBlockedKeywordsPreference.setOnPreferenceClickListener(
        pref -> {
          showBlockedKeywordsDialog();
          return true;
        });
    a11yCategory.addPreference(mBlockedKeywordsPreference);

    mKeywordExemptAppsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_keyword_exempt_title,
                    R.string.self_control_keyword_exempt_info));
    mKeywordExemptAppsPreference.setTitle(R.string.self_control_keyword_exempt_title);
    mKeywordExemptAppsPreference.setKey("keyword_exempt_apps");
    mKeywordExemptAppsPreference.setOnPreferenceClickListener(
        pref -> {
          showKeywordExemptAppsPicker();
          return true;
        });
    a11yCategory.addPreference(mKeywordExemptAppsPreference);

    mBlockedEventsLogPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_blocked_logs_title,
                    R.string.self_control_blocked_logs_info));
    mBlockedEventsLogPreference.setTitle("Block Action Feedback & Audit Log");
    mBlockedEventsLogPreference.setKey("blocked_events_log");
    mBlockedEventsLogPreference.setOnPreferenceClickListener(
        pref -> {
          showBlockActionFeedbackAndAuditLogDialog();
          return true;
        });
    a11yCategory.addPreference(mBlockedEventsLogPreference);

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
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_APPS_CONTROL,
            R.string.self_control_disallow_apps_control_title,
            R.string.self_control_disallow_apps_control_summary,
            R.string.self_control_disallow_apps_control_info,
            false);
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

    if (Util.SDK_INT >= VERSION_CODES.Q) {
      mCaptivePortalAssistPreference =
          new InfoPreference(
              prefContext,
              false,
              () ->
                showInfoDialog(
                    R.string.self_control_captive_portal_title,
                    R.string.self_control_captive_portal_info));
      mCaptivePortalAssistPreference.setTitle(R.string.self_control_captive_portal_title);
      mCaptivePortalAssistPreference.setKey("captive_portal_assist");
      mCaptivePortalAssistPreference.setOnPreferenceClickListener(
          pref -> {
            SelfControlManager.startManualCaptivePortalAssist(getActivity());
            refreshAllUi();
            return true;
          });
      armorCategory.addPreference(mCaptivePortalAssistPreference);
    }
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
          ytSummary = "Moderate Restriction";
          break;
        case SelfControlManager.YOUTUBE_RESTRICT_STRICT:
          ytSummary = "Strict Enterprise Restriction";
          break;
        default:
          ytSummary = "Off (Unrestricted)";
          if (!TextUtils.isEmpty(SelfControlManager.getLockedPrivateDnsHost(context))) {
            ytSummary += " — Upstream DNS may enforce";
          }
          break;
      }
      mYouTubeRestrictedPreference.setSummary(ytSummary);
    }
    mBrowserHistoryPreference.setChecked(SelfControlManager.isBrowserHistoryLocked(context));
    if (mBuiltinContentFilterPreference != null) {
      boolean packEnabled = SelfControlManager.isBuiltinAdultPackEnabled(context);
      if (packEnabled) {
        int enabledSubPacks = 0;
        if (SelfControlManager.isPackSubAdultDomainsEnabled(context)) enabledSubPacks++;
        if (SelfControlManager.isPackSubPerformersEnabled(context)) enabledSubPacks++;
        if (SelfControlManager.isPackSubProxiesEnabled(context)) enabledSubPacks++;
        if (SelfControlManager.isPackSubAiNsfwEnabled(context)) enabledSubPacks++;
        if (SelfControlManager.isPackSubAnonViewersEnabled(context)) enabledSubPacks++;
        Set<String> ex = SelfControlManager.getBuiltinPackExceptionsSet(context);
        mBuiltinContentFilterPreference.setSummary(
            "Active (" + enabledSubPacks + "/5 sub-packs active, " + ex.size() + " domain exceptions). Tap to manage.");
      } else {
        mBuiltinContentFilterPreference.setSummary(
            "Disabled. Built-in cloud threat & adult database filter. Tap to configure.");
      }
    }
    if (mSmartWebViewPreference != null) {
      mSmartWebViewPreference.setChecked(
          SelfControlManager.isSmartWebViewEnforcementEnabled(context));
    }
    if (mBlockInAppBrowsersPreference != null) {
      boolean blockInApp = SelfControlManager.isBlockInAppBrowsersEnabled(context);
      Set<String> targeted = SelfControlManager.getBlockedInAppWebViewPackages(context);
      if (!blockInApp) {
        mBlockInAppBrowsersPreference.setSummary(
            "Disabled. Tap to configure runtime in-app browser blocking.");
      } else if (targeted.isEmpty()) {
        mBlockInAppBrowsersPreference.setSummary(
            "Active across all unmanaged apps (Tap to target specific apps)");
      } else {
        mBlockInAppBrowsersPreference.setSummary(
            "Active on " + targeted.size() + " specific apps (Tap to manage)");
      }
    }
    if (mLockDefaultAppsPreference != null) {
      boolean locked = SelfControlManager.isLockDefaultBrowserEnabled(context);
      if (locked) {
        String bPkg = SelfControlManager.getLockedDefaultBrowserPackage(context);
        String bName = SelfControlManager.getAppLabel(context, bPkg);
        boolean exclusive = SelfControlManager.isExclusiveBrowserModeEnabled(context);
        boolean launcherLocked = SelfControlManager.isLockDefaultLauncherEnabled(context);
        StringBuilder sb = new StringBuilder();
        sb.append("Active: ").append(bName);
        if (exclusive) sb.append(" [Exclusive]");
        if (launcherLocked) sb.append(" + Launcher Locked");
        sb.append(". Tap to manage.");
        mLockDefaultAppsPreference.setSummary(sb.toString());
      } else {
        mLockDefaultAppsPreference.setSummary(
            "Disabled. Tap to lock default browser, home launcher, and settings.");
      }
    }
    if (mBlockUnmanagedBrowsersPreference != null) {
      mBlockUnmanagedBrowsersPreference.setChecked(
          SelfControlManager.isBlockUnmanagedBrowsersEnabled(context));
    }
    List<String> blockedUrls = SelfControlManager.getBrowserUrlBlocklist(context);
    mBrowserBlocklistPreference.setSummary(
        blockedUrls.isEmpty()
            ? getString(R.string.self_control_browser_blocklist_empty)
            : TextUtils.join(", ", blockedUrls));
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
      mPrivateDnsPreference.setSummary(
          "System DoT: " + sysLabel + " | Browser DoH: " + browLabel + " (Tap to configure)");
    }
    if (mCaptivePortalAssistPreference != null) {
      String dnsHost = SelfControlManager.getLockedPrivateDnsHost(context);
      boolean isFiltered = !TextUtils.isEmpty(dnsHost)
          && !SelfControlManager.DNS_MODE_LOCKED_AUTOMATIC.equals(dnsHost)
          && !SelfControlManager.DNS_MODE_LOCKED_OFF.equals(dnsHost);
      mCaptivePortalAssistPreference.setEnabled(isFiltered);
      if (SelfControlManager.isCaptivePortalAssistActive(context)) {
        mCaptivePortalAssistPreference.setSummary(
            "Authentication in progress… Re-locks instantly upon sign-in");
      } else {
        mCaptivePortalAssistPreference.setSummary(
            isFiltered
                ? "Temporarily unlocks portal sign-in on Wi-Fi; snaps back immediately once verified"
                : "Requires a specific Private DNS hostname to be locked");
      }
    }

    // Optional Screen & In-App Content Guard
    if (mAccessibilityGuardPreference != null) {
      mAccessibilityGuardPreference.setSummary(
          SelfControlManager.isAccessibilityGuardServiceEnabled(context)
              ? R.string.self_control_accessibility_status_active
              : R.string.self_control_accessibility_status_inactive);
    }
    if (mLockAccessibilityPreference != null) {
      boolean locked = SelfControlManager.isLockAccessibilityInSettingsEnabled(context);
      boolean serviceActive = SelfControlManager.isAccessibilityGuardServiceEnabled(context);
      if (serviceActive
          && !locked
          && !SelfControlManager.hasPendingChange(
              context, SelfControlManager.ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS)) {
        SelfControlManager.setLockAccessibilityInSettingsDirect(context, true);
        locked = true;
      }
      mLockAccessibilityPreference.setChecked(locked);
      boolean hasAutoReEnable = SelfControlManager.hasWriteSecureSettingsPermission(context);
      mLockAccessibilityPreference.setSummary(
          hasAutoReEnable
              ? "Silent Auto-Re-Enable active (WRITE_SECURE_SETTINGS granted) + Multi-Window UI Lock"
              : getString(R.string.self_control_lock_accessibility_summary));
    }
    if (mBlockedKeywordsPreference != null) {
      List<String> kws = SelfControlManager.getBlockedKeywords(context);
      if (kws.isEmpty()) {
        mBlockedKeywordsPreference.setSummary(getString(R.string.self_control_keywords_empty));
      } else {
        int previewCount = Math.min(5, kws.size());
        String preview = TextUtils.join(", ", kws.subList(0, previewCount));
        if (kws.size() > previewCount) {
          preview += "…";
        }
        mBlockedKeywordsPreference.setSummary(
            kws.size() + " blocked keywords active (" + preview + ")");
      }
    }
    if (mKeywordExemptAppsPreference != null) {
      Set<String> exempt = SelfControlManager.getKeywordExemptPackages(context);
      mKeywordExemptAppsPreference.setSummary(
          exempt.isEmpty()
              ? getString(R.string.self_control_keyword_exempt_apps_summary)
              : exempt.size() + " trusted app(s) exempt from keyword scanning");
    }
    if (mProtectedCompanionsPreference != null) {
      Set<String> companions = SelfControlManager.getProtectedCompanionApps(context);
      if (companions.isEmpty()) {
        mProtectedCompanionsPreference.setSummary(
            "No companion blockers armored (Tap to protect AppBlock, StayFree, etc.)");
      } else {
        int missingUsage = 0;
        for (String compPkg : companions) {
          if (!SelfControlManager.hasUsageStatsPermission(context, compPkg)) {
            missingUsage++;
          }
        }
        if (missingUsage > 0) {
          mProtectedCompanionsPreference.setSummary(
              companions.size()
                  + " companion blocker(s) armored ("
                  + missingUsage
                  + " missing Usage Access — tap to review)");
        } else {
          mProtectedCompanionsPreference.setSummary(
              companions.size()
                  + " companion blocker(s) armored against uninstallation, force-stop & tamper");
        }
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

  private void showUrlBlocklistDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final EditText input = new EditText(activity);
    input.setMinLines(3);
    input.setHint("e.g. reddit.com/r/shorts, twitter.com, *.badsite.com");
    input.setText(SelfControlManager.getBrowserUrlBlocklistRaw(activity));

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_browser_blocklist_title)
        .setMessage(
            "Enter domains or URL paths (one per line or comma-separated):\n"
                + "• Root domains: example.com (blocks subdomains too)\n"
                + "• Specific feeds: reddit.com/r/shorts\n"
                + "• Wildcards: *://*.tiktok.com/*\n"
                + "• Comments starting with # or // are ignored.")
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> requestUpdateUrlBlocklist(input.getText().toString()))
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

  private static final String[] UNIFIED_DNS_PRESET_NAMES = {
    "CleanBrowsing Family Filter (Adult + SafeSearch + YouTube Moderate)",
    "CleanBrowsing Adult Filter (Adult Block only — YouTube Unrestricted)",
    "AdGuard Family Protection (Ad & Adult + SafeSearch + YouTube Moderate)",
    "Cloudflare 1.1.1.3 Family (Malware & Adult — YouTube Unrestricted)",
    "Mullvad Family (Privacy + Ad, Malware & Adult Block — YouTube Unrestricted)",
    "Control D Family (Malware, Phishing & Adult Block)",
    "Custom DNS Host & Template…",
    "🔒 Lock Private DNS to Automatic (Opportunistic DoT — Anti-Tamper)",
    "🔒 Lock Private DNS to Off (Disabled — Anti-Tamper)",
    "🔓 Leave Unlocked (Standard Android Default — Full Access)"
  };

  private static final String[] UNIFIED_DNS_DOT_HOSTS = {
    "family-filter-dns.cleanbrowsing.org",
    "adult-filter-dns.cleanbrowsing.org",
    "family.adguard-dns.com",
    "family.cloudflare-dns.com",
    "family.dns.mullvad.net",
    "family.freedns.controld.com",
    "CUSTOM",
    SelfControlManager.DNS_MODE_LOCKED_AUTOMATIC,
    SelfControlManager.DNS_MODE_LOCKED_OFF,
    ""
  };

  private static final String[] UNIFIED_DNS_DOH_TEMPLATES = {
    "https://doh.cleanbrowsing.org/doh/family-filter{?dns}",
    "https://doh.cleanbrowsing.org/doh/adult-filter{?dns}",
    "https://dns.adguard.com/dns-query",
    "https://family.cloudflare-dns.com/dns-query",
    "https://family.dns.mullvad.net/dns-query",
    "https://freedns.controld.com/family",
    "CUSTOM",
    "",
    "",
    ""
  };

  private void showUnifiedDnsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("Unified DNS Filtering (System & Browsers)")
        .setItems(
            UNIFIED_DNS_PRESET_NAMES,
            (dialog, which) -> {
              if (which == 6) {
                showCustomUnifiedDnsPrompt();
              } else {
                showConfirmUnifiedDnsDialog(
                    UNIFIED_DNS_PRESET_NAMES[which],
                    UNIFIED_DNS_DOT_HOSTS[which],
                    UNIFIED_DNS_DOH_TEMPLATES[which],
                    which >= 7 ? "off" : "secure");
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showConfirmUnifiedDnsDialog(
      String presetName, String dotHost, String dohTemplate, String dohMode) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }

    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    layout.setPadding(pad, pad, pad, pad);

    final android.widget.CheckBox systemBox = new android.widget.CheckBox(activity);
    if (SelfControlManager.DNS_MODE_LOCKED_AUTOMATIC.equals(dotHost)) {
      systemBox.setText("Lock Android System Private DNS to Automatic (Opportunistic DoT)\nEnforces DISALLOW_CONFIG_PRIVATE_DNS to prevent changes in Settings");
    } else if (SelfControlManager.DNS_MODE_LOCKED_OFF.equals(dotHost)) {
      systemBox.setText("Lock Android System Private DNS to Off\nEnforces DISALLOW_CONFIG_PRIVATE_DNS to prevent enabling Private DNS");
    } else if (TextUtils.isEmpty(dotHost)) {
      systemBox.setText("Unlock Android System Private DNS\nClears DISALLOW_CONFIG_PRIVATE_DNS so Settings is freely editable");
    } else {
      systemBox.setText("Enforce System Private DNS (DoT)\nHost: " + dotHost);
    }
    systemBox.setChecked(true);
    if (Util.SDK_INT < VERSION_CODES.Q) {
      systemBox.setEnabled(false);
      systemBox.setText(systemBox.getText() + " (Requires Android 10+)");
      systemBox.setChecked(false);
    }
    layout.addView(systemBox);

    final android.widget.CheckBox browserBox = new android.widget.CheckBox(activity);
    browserBox.setText(
        "off".equals(dohMode)
            ? "Turn Off Chromium & Edge DoH Enforcement"
            : "Enforce Chromium & Edge DoH (Port 443)\nTemplate: " + dohTemplate);
    browserBox.setChecked(true);
    layout.addView(browserBox);

    new AlertDialog.Builder(activity)
        .setTitle(presetName)
        .setMessage(
            "Select which DNS layers to enforce:\n\n"
                + "• System DoT: Covers all native apps & WebViews (Port 853)\n"
                + "• Browser DoH: Enforces secure encrypted DNS inside Chrome, Edge, and Brave (Port 443)")
        .setView(layout)
        .setPositiveButton(
            "Apply Selected",
            (dialog, which) -> {
              if (systemBox.isChecked() && Util.SDK_INT >= VERSION_CODES.Q) {
                requestSetPrivateDnsHost(dotHost);
              }
              if (browserBox.isChecked()) {
                requestSetBrowserDoh(dohMode, dohTemplate);
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showCustomUnifiedDnsPrompt() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }

    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    layout.setPadding(pad, pad, pad, pad);

    final EditText dotInput = new EditText(activity);
    dotInput.setHint("System DoT Hostname (e.g. abc.dns.nextdns.io)");
    dotInput.setText(SelfControlManager.getLockedPrivateDnsHost(activity));
    layout.addView(dotInput);

    final EditText dohInput = new EditText(activity);
    dohInput.setHint("Browser DoH URI Template (e.g. https://dns.nextdns.io/abc)");
    dohInput.setText(SelfControlManager.getBrowserDohTemplate(activity));
    layout.addView(dohInput);

    final android.widget.CheckBox systemBox = new android.widget.CheckBox(activity);
    systemBox.setText("Apply to Android System Private DNS (DoT)");
    systemBox.setChecked(true);
    layout.addView(systemBox);

    final android.widget.CheckBox browserBox = new android.widget.CheckBox(activity);
    browserBox.setText("Apply to Chromium & Edge (DoH via Managed Config)");
    browserBox.setChecked(true);
    layout.addView(browserBox);

    new AlertDialog.Builder(activity)
        .setTitle("Custom Unified DNS Setup")
        .setView(layout)
        .setPositiveButton(
            "Apply Selected",
            (dialog, which) -> {
              String host = dotInput.getText().toString().trim();
              String template = dohInput.getText().toString().trim();
              if (systemBox.isChecked() && Util.SDK_INT >= VERSION_CODES.Q) {
                requestSetPrivateDnsHost(host);
              }
              if (browserBox.isChecked()) {
                requestSetBrowserDoh("secure", template);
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
  private static final String EXT_ID_PLUCKY = "nemgienpeebhleeegccbofplfafcbbhl";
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
                    && !line.contains("mbiehjpcjnckjbpegnahbjgeddpmeigj")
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
      "Off (Standard unrestricted YouTube"
          + (dnsEnforced ? " — Note: Upstream DNS may still restrict)" : ")"),
      "Moderate (Filters mature content & flagged videos)",
      "Strict (Highest enterprise restriction mode)"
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

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_browser_youtube_restrict_title)
        .setSingleChoiceItems(
            options,
            selectedIndex,
            (dialog, which) -> {
              dialog.dismiss();
              int chosenMode = modeValues[which];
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
    boolean lockLauncher = SelfControlManager.isLockDefaultLauncherEnabled(activity);
    String launcherPkg = SelfControlManager.getCurrentHomeLauncherPackage(activity);
    String launcherLabel =
        launcherPkg != null ? SelfControlManager.getAppLabel(activity, launcherPkg) : "Current Home";
    boolean lockSettings = SelfControlManager.isLockDefaultAppsSettingsEnabled(activity);

    List<String> installedBrowsers = SelfControlManager.getInstalledBrowsers(activity);

    String[] options = {
      (isLocked ? "☑ " : "☐ ") + "Lock Default Apps & Handlers (Master Enable)",
      "🌐 Designated Browser: " + browserLabel + " (Tap to select)",
      (exclusiveMode ? "☑ " : "☐ ") + "Exclusive Browser Mode (Auto-suspend other browsers)",
      (lockLauncher ? "☑ " : "☐ ") + "Lock Home Launcher (" + launcherLabel + ")",
      (lockSettings ? "☑ " : "☐ ") + "Lock 'Default Apps' in Android Settings"
    };

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_lock_browser_title)
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                handleBrowserPolicyToggle(
                    SelfControlManager.getLockDefaultBrowserKey(),
                    getString(R.string.self_control_lock_browser_title),
                    !isLocked);
              } else if (which == 1) {
                showDefaultBrowserSelectorDialog(installedBrowsers, currentBrowser);
              } else if (which == 2) {
                handleExclusiveBrowserModeToggle(!exclusiveMode);
              } else if (which == 3) {
                handleLockLauncherToggle(!lockLauncher);
              } else if (which == 4) {
                SelfControlManager.setLockDefaultAppsSettingsDirect(activity, !lockSettings);
                Toast.makeText(
                        activity,
                        !lockSettings
                            ? "Default Apps locked in Android Settings"
                            : "Default Apps settings lockout disabled",
                        Toast.LENGTH_SHORT)
                    .show();
                refreshAllUi();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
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

  // --- Google Drive Auto-Sync & Configuration Backup / Restore ---

  private void requestBatteryOptimizationExemption() {
    Activity activity = getActivity();
    if (activity == null || Util.SDK_INT < VERSION_CODES.M) {
      return;
    }
    if (SelfControlManager.isIgnoringBatteryOptimizations(activity)) {
      Toast.makeText(
              activity, R.string.self_control_battery_shield_active, Toast.LENGTH_SHORT)
          .show();
      return;
    }
    try {
      Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
      intent.setData(Uri.parse("package:" + activity.getPackageName()));
      startActivity(intent);
    } catch (Exception e) {
      try {
        startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
      } catch (Exception ignored) {
      }
    }
  }

  // --- Modifiable One-Tap Protection Preset, Shorts/Reels, Keywords & Settings Sections ---

  private void showModifiablePresetDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] items = {
      "CleanBrowsing Family Filter (System DoT + Browser DoH)",
      "Built-in Adult, Web Proxy & Keyword Pack (22,300+ Rules Compressed)",
      "Force SafeSearch, Block 720+ Alt Search Engines & YouTube Strict Mode",
      "Disable Browser Incognito / Private Mode",
      "Smart Android System WebView Filter",
      "Lock Browser History Deletion",
      "Block VPN Bypass (DISALLOW_CONFIG_VPN)"
    };
    boolean[] checked = {
      true,
      true,
      true,
      true,
      true,
      true,
      true
    };

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_preset_title)
        .setMultiChoiceItems(
            items, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
        .setPositiveButton(
            "Apply Selected",
            (dialog, which) -> {
              if (checked[0]) {
                if (Util.SDK_INT >= VERSION_CODES.Q) {
                  requestSetPrivateDnsHost("family-filter-dns.cleanbrowsing.org");
                }
                requestSetBrowserDoh(
                    "secure", "https://doh.cleanbrowsing.org/doh/family-filter{?dns}");
              }
              if (checked[1]) {
                SelfControlManager.setBuiltinAdultPackEnabledDirect(activity, true);
              }
              if (checked[2]) {
                SelfControlManager.setBrowserPolicyBooleanDirect(
                    activity, SelfControlManager.getBrowserSafeSearchKey(), true);
                if (SearchEngineCatalog.getSearchEngineMode(activity)
                    == SearchEngineCatalog.MODE_UNRESTRICTED) {
                  SearchEngineCatalog.setSearchEngineModeDirect(
                      activity, SearchEngineCatalog.MODE_BLOCK_ALTERNATIVES);
                }
              }
              if (checked[3]) {
                SelfControlManager.setBrowserPolicyBooleanDirect(
                    activity, SelfControlManager.getBrowserIncognitoKey(), true);
              }
              if (checked[4]) {
                SelfControlManager.setBrowserPolicyBooleanDirect(
                    activity, SelfControlManager.getSmartWebViewEnforcementKey(), true);
              }
              if (checked[5]) {
                SelfControlManager.setBrowserPolicyBooleanDirect(
                    activity, SelfControlManager.getBrowserLockHistoryKey(), true);
              }
              if (checked[6]) {
                SelfControlManager.applyUserRestrictionWithAutoTime(
                    activity, UserManager.DISALLOW_CONFIG_VPN, true);
              }
              Toast.makeText(
                      activity,
                      "Applied selected protection preset layers!",
                      Toast.LENGTH_SHORT)
                  .show();
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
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

  private void handleTelegramAdultShieldToggle(boolean enable) {
    Context context = getActivity();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_TELEGRAM_SHIELD, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setTelegramAdultShieldEnabledDirect(context, enable);
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_TELEGRAM_SHIELD,
          "",
          String.valueOf(enable),
          getString(R.string.self_control_pending_disable_telegram_shield));
    }
  }

  private void handleTelegramGlobalSearchToggle(boolean enable) {
    Context context = getActivity();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_TELEGRAM_GLOBAL_SEARCH, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setTelegramGlobalSearchBlockedDirect(context, enable);
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_TELEGRAM_GLOBAL_SEARCH,
          "",
          String.valueOf(enable),
          getString(R.string.self_control_pending_disable_telegram_search));
    }
  }

  private void showTelegramWhitelistDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final EditText input = new EditText(activity);
    input.setHint("e.g. CS101 Announcements, @androiddev");
    input.setText(SelfControlManager.getTelegramWhitelistRaw(activity));
    input.setMinLines(3);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_telegram_whitelist_title)
        .setMessage(
            "Enter Telegram channel names or @usernames to allow (comma or newline separated):")
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> requestUpdateTelegramWhitelist(input.getText().toString().trim()))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestUpdateTelegramWhitelist(String newRaw) {
    Context context = getActivity();
    Set<String> oldSet = new HashSet<>(SelfControlManager.getTelegramWhitelist(context));
    Set<String> newSet = new HashSet<>();
    for (String part : newRaw.split("[,\\n\\r]+")) {
      if (!part.trim().isEmpty()) {
        newSet.add(part.trim().toLowerCase(Locale.ROOT));
      }
    }

    // For a whitelist, removing items (newSet is a subset of oldSet) is tightening;
    // adding new items is loosening and requires waiting out the cooldown if delay > 0.
    boolean isTightening = oldSet.containsAll(newSet) && newSet.size() <= oldSet.size();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin = SelfControlManager.getDelayMinutes(context);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setTelegramWhitelistDirect(context, newRaw);
      Toast.makeText(context, "Allowed Telegram channels whitelist updated", Toast.LENGTH_SHORT)
          .show();
    } else {
      SelfControlManager.queuePendingChange(
          context,
          SelfControlManager.ACTION_TYPE_SET_TELEGRAM_WHITELIST,
          SelfControlManager.ACTION_TYPE_SET_TELEGRAM_WHITELIST,
          "",
          newRaw,
          getString(R.string.self_control_pending_telegram_whitelist));
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
  }

  private void handleShortsReelsToggle(boolean enable) {
    Context context = getActivity();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_SHORTS_REELS, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setShortsAndReelsBlockedDirect(context, enable);
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_SHORTS_REELS,
          "",
          String.valueOf(enable),
          getString(R.string.self_control_pending_disable_shorts_reels));
    }
  }

  private void showBlockedKeywordsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String existingRaw = SelfControlManager.getBlockedKeywordsRaw(activity);
    List<String> existingList = SelfControlManager.getBlockedKeywords(activity);
    boolean isHugeList = existingList.size() > 300;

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

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_keywords_title)
        .setMessage(
            isHugeList
                ? "Large list active ("
                    + existingList.size()
                    + " items — indexed in O(1) RAM).\n"
                    + "• Format: One word or multi-word phrase per line\n"
                    + "• Lines starting with # are comments.\n"
                    + "Type below to append, or import a .txt file:"
                : "Enter words, names, or phrases to block on screen (indexed in O(1) RAM):\n"
                    + "• Format: One phrase per line or comma-separated (case-insensitive)\n"
                    + "• Comments starting with # or // are ignored.")
        .setView(input)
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
            "Append .txt File…",
            (dialog, which) -> {
              Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
              intent.addCategory(Intent.CATEGORY_OPENABLE);
              intent.setType("text/*");
              startActivityForResult(intent, REQUEST_CODE_IMPORT_KEYWORDS_FILE);
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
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
      "Private DNS",
      "VPN",
      "Proxy",
      "IP settings"
    };
    Set<String> currentLower = new HashSet<>(SelfControlManager.getBlockedSettingsSections(activity));
    boolean[] checked = new boolean[commonSections.length];
    for (int i = 0; i < commonSections.length; i++) {
      checked[i] = currentLower.contains(commonSections[i].toLowerCase(Locale.ROOT));
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_settings_sections_title)
        .setMultiChoiceItems(
            commonSections,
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
            "Custom Text…",
            (dialog, which) -> showCustomBlockedSettingsSectionsPrompt())
        .setNegativeButton(android.R.string.cancel, null)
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
    int enabledSubPacks = 0;
    if (SelfControlManager.isPackSubAdultDomainsEnabled(activity)) enabledSubPacks++;
    if (SelfControlManager.isPackSubPerformersEnabled(activity)) enabledSubPacks++;
    if (SelfControlManager.isPackSubProxiesEnabled(activity)) enabledSubPacks++;
    if (SelfControlManager.isPackSubAiNsfwEnabled(activity)) enabledSubPacks++;
    if (SelfControlManager.isPackSubAnonViewersEnabled(activity)) enabledSubPacks++;
    Set<String> ex = SelfControlManager.getBuiltinPackExceptionsSet(activity);

    String[] options = {
      (isEnabled ? "☑ " : "☐ ") + "Enable Built-in Content Filter Pack",
      "⚙️ Customize Categories (" + enabledSubPacks + " / 5 active sub-packs)",
      "🛡️ Domain Exceptions (" + ex.size() + " domains whitelisted)"
    };

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_builtin_pack_title)
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                handleBuiltinAdultPackToggle(!isEnabled);
              } else if (which == 1) {
                showCustomizeBuiltinPackDialog();
              } else if (which == 2) {
                showBuiltinPackExceptionsDialog();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showInAppWebViewShieldDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean blockInApp = SelfControlManager.isBlockInAppBrowsersEnabled(activity);
    Set<String> targeted = SelfControlManager.getBlockedInAppWebViewPackages(activity);

    String[] options = {
      (blockInApp ? "☑ " : "☐ ") + "Enable Runtime In-App WebView Exit Shield",
      "📱 Configure Target Apps (" + (targeted.isEmpty() ? "All unmanaged apps" : targeted.size() + " specific apps targeted") + ")"
    };

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_block_in_app_browsers_title)
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                handleBrowserPolicyToggle(
                    SelfControlManager.getBlockInAppBrowsersKey(),
                    getString(R.string.self_control_block_in_app_browsers_title),
                    !blockInApp);
              } else if (which == 1) {
                showBlockedInAppWebViewAppsPicker();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showBlockActionFeedbackAndAuditLogDialog() {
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
    input.setHint("e.g. example.com, specific keyword");
    input.setText(SelfControlManager.getBuiltinPackExceptionsRaw(activity));

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_pack_exceptions_title)
        .setMessage(
            "Enter any domain or keyword from the built-in pack that you want to whitelist/allow (comma-separated). Adding new exceptions requires your cooldown delay:")
        .setView(input)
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
                Toast.makeText(activity, "Built-in pack exceptions updated", Toast.LENGTH_SHORT)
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
        .setTitle(R.string.self_control_keyword_exempt_apps_title)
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
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              boolean isTightening = originalExempt.containsAll(currentExempt);
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES, "");
              String raw = TextUtils.join(",", currentExempt);

              if ((isTightening && instantAllowed) || delayMin == 0) {
                SelfControlManager.setKeywordExemptPackagesDirect(activity, currentExempt);
                Toast.makeText(activity, "Trusted app exemptions updated", Toast.LENGTH_SHORT)
                    .show();
              } else {
                SelfControlManager.queuePendingChange(
                    activity,
                    SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES,
                    SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES,
                    "",
                    raw,
                    getString(R.string.self_control_pending_keyword_exempt));
                Toast.makeText(
                        activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                    .show();
              }
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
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
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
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
    List<String> rawPkgs = getLauncherPackageList(activity);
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
      if (isProt) {
        boolean hasUsage = SelfControlManager.hasUsageStatsPermission(activity, pkg);
        boolean hasA11y = SelfControlManager.isAccessibilityServiceEnabled(activity, pkg);
        boolean hasOverlay = SelfControlManager.hasOverlayPermission(activity, pkg);
        boolean hasBatt = SelfControlManager.isIgnoringBatteryOptimizations(activity, pkg);
        labels[i] =
            label
                + " ["
                + (hasUsage ? "Usage✓" : "Usage✗")
                + " | "
                + (hasA11y ? "A11y✓" : "A11y-")
                + " | "
                + (hasOverlay ? "Overlay✓" : "Overlay-")
                + " | "
                + (hasBatt ? "Batt✓" : "Batt-")
                + "]";
      } else {
        labels[i] = label + " (" + pkg + ")";
      }
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_companion_guardian_title)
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
        .setNeutralButton(
            "⚡ OEM Autostart & Battery",
            (dialog, which) -> {
              try {
                startActivity(SelfControlManager.getOemAutostartIntent(activity));
              } catch (Exception e) {
                Toast.makeText(
                        activity, "Unable to launch OEM manager", Toast.LENGTH_SHORT)
                    .show();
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

              Runnable checkMissingUsageAction =
                  () -> {
                    List<String> missingItems = new ArrayList<>();
                    for (String cp : currentCompanions) {
                      String appLabel = SelfControlManager.getAppLabel(activity, cp);
                      if (!SelfControlManager.hasUsageStatsPermission(activity, cp)) {
                        missingItems.add(appLabel + " (Missing Usage Access)");
                      }
                      if (!SelfControlManager.hasOverlayPermission(activity, cp)) {
                        missingItems.add(appLabel + " (Missing Overlay / Appear on top)");
                      }
                    }
                    if (!missingItems.isEmpty()) {
                      new AlertDialog.Builder(activity)
                          .setTitle("Grant Companion Permissions")
                          .setMessage(
                              "The following companion blocker permissions are not yet enabled in Android Settings:\n\n• "
                                  + TextUtils.join("\n• ", missingItems)
                                  + "\n\nWithout these, blockers cannot detect apps or show block overlays. Once granted, Anti-Tamper will harden Settings to prevent tampering.")
                          .setPositiveButton(
                              "Open Usage Access Settings",
                              (d, w) -> {
                                try {
                                  startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                                } catch (Exception e) {
                                  Toast.makeText(
                                          activity, "Unable to open Settings", Toast.LENGTH_SHORT)
                                      .show();
                                }
                              })
                          .setNegativeButton(android.R.string.ok, null)
                          .show();
                    }
                  };

              if ((!isRelaxing && instantAllowed) || delayMin == 0) {
                SelfControlManager.setProtectedCompanionAppsDirect(activity, currentCompanions);
                Toast.makeText(
                        activity,
                        "Companion blocker protection updated",
                        Toast.LENGTH_SHORT)
                    .show();
                refreshAllUi();
                checkMissingUsageAction.run();
              } else {
                confirmAndQueuePendingChange(
                    SelfControlManager.ACTION_TYPE_SET_PROTECTED_COMPANIONS,
                    "",
                    raw,
                    getString(R.string.self_control_pending_companion_guardian));
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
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
        .setNegativeButton(android.R.string.cancel, null)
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
    } else if (minutes == 15) {
      return "15 minutes (Beginner Calibration)";
    } else if (minutes == 30) {
      return "30 minutes (Standard Cooldown)";
    } else if (minutes == 60) {
      return "1 hour (Daily Sweet Spot - Recommended)";
    } else if (minutes == 120) {
      return "2 hours (Hardcore Focus)";
    } else if (minutes == 240) {
      return "4 hours (Deep Work)";
    } else if (minutes == 480) {
      return "8 hours (Workday Lock)";
    } else if (minutes == 720) {
      return "12 hours (Half Day)";
    } else if (minutes == 1440) {
      return "24 hours (1 day - Sleep On It)";
    } else if (minutes == 2880) {
      return "48 hours (2 days - Maximum Safety Cap)";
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
