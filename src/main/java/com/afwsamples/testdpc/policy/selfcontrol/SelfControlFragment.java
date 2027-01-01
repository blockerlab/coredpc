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
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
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
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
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
import com.afwsamples.testdpc.PolicyManagementActivity;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.AppInfoArrayAdapter;
import com.afwsamples.testdpc.common.BaseSearchablePolicyPreferenceFragment;
import com.afwsamples.testdpc.common.Util;
import com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager.CustomElementRule;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager.PendingChange;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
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
  private static final int MAX_IMPORT_FILE_BYTES = 5 * 1024 * 1024;
  private static final String PREF_A11Y_SETTINGS_LOCK_BOOTSTRAPPED =
      "a11y_settings_lock_bootstrapped";

  public static final String FRAGMENT_TAG = "SelfControlFragment";
  private static final String KEY_EMPTY_PENDING_PREF = "empty_pending_pref";
  private static final int[] PRESET_DELAY_MINUTES = {0, 5, 15, 30, 60, 180, 360, 720, 1440, 2880};

  private DevicePolicyManager mDpm;
  private UserManager mUserManager;
  private PackageManager mPm;
  private ComponentName mAdminComponent;

  private PreferenceCategory mDelayCategory;
  private PreferenceCategory mHardeningCategory;
  private InfoPreference mInstallModePreference;
  private InfoPreference mAppInboxPreference;
  private InfoPreference mManageSuspendedAppsPreference;
  private InfoPreference mManageHiddenAppsPreference;

  // Browser & WebView Hardening
  private InfoSwitchPreference mBrowserIncognitoPreference;
  private InfoSwitchPreference mBrowserSafeSearchPreference;
  private InfoPreference mSearchEnginePolicyPreference;
  private InfoPreference mYouTubeRestrictedPreference;
  private InfoSwitchPreference mBrowserHistoryPreference;
  private InfoPreference mBuiltinContentFilterPreference;
  private InfoPreference mLockDefaultAppsPreference;

  // Network, DNS & VPN Security
  private InfoPreference mPrivateDnsPreference;
  private InfoPreference mVpnSecurityPreference;

  // Integrity & Bypass Prevention
  private InfoSwitchPreference mDisallowSetTimePreference;
  private InfoSwitchPreference mDisallowSafeBootPreference;
  private InfoSwitchPreference mDisallowUnknownSourcesPreference;
  private InfoSwitchPreference mDisallowAppsControlPreference;
  private InfoSwitchPreference mDisallowNetworkResetPreference;
  private InfoSwitchPreference mDisallowConfigTetheringPreference;
  private InfoSwitchPreference mDisallowConfigDefaultAppsPreference;
  private InfoSwitchPreference mDisallowAddUserPreference;
  private InfoSwitchPreference mDisallowUserSwitchPreference;
  private InfoSwitchPreference mDisallowAddManagedProfilePreference;
  private InfoSwitchPreference mDisallowAddPrivateProfilePreference;

  private InfoPreference mProtectionPresetPreference;
  private InfoPreference mAccessibilityGuardPreference;
  private InfoPreference mAppShieldPreference;
  private InfoPreference mKeywordExemptAppsPreference;
  private InfoPreference mProtectedCompanionsPreference;
  private InfoPreference mBlockedKeywordsPreference;
  private InfoPreference mBlockedSettingsSectionsPreference;
  private InfoPreference mCustomElementBlockerPreference;

  private final ExecutorService mBgExecutor = Executors.newSingleThreadExecutor();
  private volatile int mCachedSuspendedCount = -1;
  private volatile int mCachedHiddenCount = -1;
  private volatile boolean mAppCountsLoading = false;
  private boolean mDeepLinkHandled = false;

  private final Handler mUiHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTickRunnable =
      new Runnable() {
        @Override
        public void run() {
          if (isHostAlive(getActivity())) {
            mUiHandler.postDelayed(this, 1000L);
          }
        }
      };

  private boolean isHostAlive(Activity activity) {
    return activity != null && isAdded() && !activity.isFinishing() && !activity.isDestroyed();
  }

  public static class InfoPreference extends Preference {
    private final Runnable mInfoClickAction;
    private boolean mUseCardHighlight = false;
    private int mFillLight;
    private int mBorderLight;
    private int mTitleLight;
    private int mFillDark;
    private int mBorderDark;
    private int mTitleDark;
    private Integer mDefaultTitleColor;
    private Integer mDefaultSummaryColor;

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

    void setHighlightColors(
        int fillLight,
        int borderLight,
        int titleLight,
        int fillDark,
        int borderDark,
        int titleDark) {
      mUseCardHighlight = true;
      mFillLight = fillLight;
      mBorderLight = borderLight;
      mTitleLight = titleLight;
      mFillDark = fillDark;
      mBorderDark = borderDark;
      mTitleDark = titleDark;
      notifyChanged();
    }

    void clearHighlightColors() {
      if (mUseCardHighlight) {
        mUseCardHighlight = false;
        notifyChanged();
      }
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
      super.onBindViewHolder(holder);
      Context ctx = holder.itemView.getContext();
      android.widget.TextView titleView = (android.widget.TextView) holder.findViewById(android.R.id.title);
      android.widget.TextView summaryView =
          (android.widget.TextView) holder.findViewById(android.R.id.summary);
      android.widget.ImageView iconView = (android.widget.ImageView) holder.findViewById(android.R.id.icon);
      if (titleView != null && mDefaultTitleColor == null) {
        mDefaultTitleColor = titleView.getCurrentTextColor();
      }
      if (summaryView != null && mDefaultSummaryColor == null) {
        mDefaultSummaryColor = summaryView.getCurrentTextColor();
      }
      if (mUseCardHighlight) {
        boolean dark = SelfControlDialogUi.isDarkTheme(ctx);
        if (!dark && mDefaultTitleColor != null) {
          double titleLum =
              0.299 * android.graphics.Color.red(mDefaultTitleColor)
                  + 0.587 * android.graphics.Color.green(mDefaultTitleColor)
                  + 0.114 * android.graphics.Color.blue(mDefaultTitleColor);
          if (titleLum > 150.0) {
            dark = true;
          }
        }
        float d = ctx.getResources().getDisplayMetrics().density;
        android.graphics.drawable.GradientDrawable bg =
            new android.graphics.drawable.GradientDrawable();
        bg.setColor(dark ? mFillDark : mFillLight);
        bg.setCornerRadius(12f * d);
        bg.setStroke((int) Math.max(1f, 1.5f * d), dark ? mBorderDark : mBorderLight);
        holder.itemView.setBackground(bg);
        int titleColor = dark ? mTitleDark : mTitleLight;
        if (titleView != null) {
          titleView.setTextColor(titleColor);
        }
        if (summaryView != null) {
          summaryView.setTextColor(dark ? 0xFFE2E8F0 : 0xFF334155);
        }
        if (iconView != null) {
          iconView.setColorFilter(titleColor);
        }
      } else {
        holder.itemView.setBackground(null);
        if (titleView != null && mDefaultTitleColor != null) {
          titleView.setTextColor(mDefaultTitleColor);
        }
        if (summaryView != null && mDefaultSummaryColor != null) {
          summaryView.setTextColor(mDefaultSummaryColor);
        }
        if (iconView != null) {
          iconView.clearColorFilter();
        }
      }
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

    // =========================================================================
    // PILLAR 1: ⚡ QUICK SETUP
    // =========================================================================
    mDelayCategory = new PreferenceCategory(prefContext);
    mDelayCategory.setTitle("⚡ Quick Setup");
    screen.addPreference(mDelayCategory);

    mProtectionPresetPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_preset_title, R.string.self_control_preset_info));
    mProtectionPresetPreference.setTitle("⚡ Protection Profiles & Quick Setup");
    mProtectionPresetPreference.setKey("protection_preset");
    mProtectionPresetPreference.setSummary(R.string.self_control_preset_summary);
    mProtectionPresetPreference.setOnPreferenceClickListener(
        pref -> {
          showModifiablePresetDialog();
          return true;
        });
    mDelayCategory.addPreference(mProtectionPresetPreference);

    // =========================================================================
    // PILLAR 2: 🛡️ APP SHIELD & CONTENT FILTERING
    // =========================================================================
    PreferenceCategory contentCategory = new PreferenceCategory(prefContext);
    contentCategory.setTitle("🛡️ Content & Website Filtering");
    screen.addPreference(contentCategory);

    mAppShieldPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "App Shield & Trusted Apps",
                    "Controls how each app on your phone is checked:\n\n"
                        + "• Full Scan: Social media & browsers get full screen keyword/website scanning.\n"
                        + "• Links & Mini-Browsers Only (Default): Notes, Email & Banking stay untouched unless they open links or a mini-browser.\n"
                        + "• Trusted Exempt: Skips 100% of text scanning inside chosen work, PDF, or study apps."));
    mAppShieldPreference.setTitle("📱 App Shield & Trusted Apps");
    mAppShieldPreference.setKey("app_shield_hub");
    mAppShieldPreference.setOnPreferenceClickListener(
        pref -> {
          showAppProtectionTiersHubDialog();
          return true;
        });
    contentCategory.addPreference(mAppShieldPreference);

    mBuiltinContentFilterPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_builtin_pack_title,
                    R.string.self_control_builtin_pack_info));
    mBuiltinContentFilterPreference.setTitle("🛡️ Built-in Adult & Proxy Pack (22,300+ Rules)");
    mBuiltinContentFilterPreference.setKey("builtin_content_filter");
    mBuiltinContentFilterPreference.setOnPreferenceClickListener(
        pref -> {
          showBuiltinContentFilterHubDialog();
          return true;
        });
    contentCategory.addPreference(mBuiltinContentFilterPreference);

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
    contentCategory.addPreference(mBlockedKeywordsPreference);

    mKeywordExemptAppsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "✅ Allowed Websites, Pages & Ignored Words",
                    "One place to allow websites (wikipedia.org), specific sections (reddit.com/r/learnprogramming), exact videos/pages, or fix words blocked by mistake.\n\n"
                        + "Tip: To exempt an entire app (like Docs or Acrobat) from text scanning, use 📱 App Shield & Trusted Apps above."));
    mKeywordExemptAppsPreference.setTitle("✅ Allowed Websites, Pages & Ignored Words");
    mKeywordExemptAppsPreference.setKey("keyword_exempt_apps");
    mKeywordExemptAppsPreference.setOnPreferenceClickListener(
        pref -> {
          showBuiltinPackExceptionsDialog();
          return true;
        });
    contentCategory.addPreference(mKeywordExemptAppsPreference);

    // =========================================================================
    // PILLAR 3: 🔐 SYSTEM SECURITY & ANTI-TAMPER PROTECTION
    // =========================================================================
    PreferenceCategory antiTamperCategory = new PreferenceCategory(prefContext);
    antiTamperCategory.setTitle("🔐 Anti-Tamper & App Guards");
    screen.addPreference(antiTamperCategory);

    mAccessibilityGuardPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_accessibility_status_title,
                    R.string.self_control_accessibility_status_info));
    mAccessibilityGuardPreference.setTitle("🛡️ Accessibility Guard & Screen Lockout");
    mAccessibilityGuardPreference.setKey("accessibility_guard");
    mAccessibilityGuardPreference.setOnPreferenceClickListener(
        pref -> {
          showAccessibilityGuardHubDialog();
          return true;
        });
    antiTamperCategory.addPreference(mAccessibilityGuardPreference);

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
    antiTamperCategory.addPreference(mLockDefaultAppsPreference);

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
    antiTamperCategory.addPreference(mProtectedCompanionsPreference);

    mBlockedSettingsSectionsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Settings Screen Blocker (Accessibility Guard)",
                    "Uses Accessibility to block specific Settings pages when opened—especially OEM/sub-screens that Android DPC has no OS lock for (Dual Apps, Special Access, Battery Optimization, Wi-Fi Proxy, Device Admin).\n\nNote: For kernel-enforced OS locks that work even without Accessibility (like Safe Boot, Network Reset, Hotspot, Multi-User), use OS-Level Device Locks below."));
    mBlockedSettingsSectionsPreference.setTitle("🪟 Settings Screen Blocker (Accessibility Guard)");
    mBlockedSettingsSectionsPreference.setKey("blocked_settings_sections");
    mBlockedSettingsSectionsPreference.setOnPreferenceClickListener(
        pref -> {
          showBlockedSettingsSectionsDialog();
          return true;
        });
    antiTamperCategory.addPreference(mBlockedSettingsSectionsPreference);

    mCustomElementBlockerPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_custom_elements_title,
                    R.string.self_control_custom_elements_info));
    mCustomElementBlockerPreference.setTitle("🔒 Custom Button & Switch Blocker (Any App)");
    mCustomElementBlockerPreference.setKey("custom_element_blocker");
    mCustomElementBlockerPreference.setOnPreferenceClickListener(
        pref -> {
          showCustomElementBlockerHubDialog();
          return true;
        });
    antiTamperCategory.addPreference(mCustomElementBlockerPreference);

    // =========================================================================
    // PILLAR 4: 🌐 NETWORK & WEB POLICIES
    // =========================================================================
    PreferenceCategory networkCategory = new PreferenceCategory(prefContext);
    networkCategory.setTitle("🌐 DNS, Browser & Network");
    networkCategory.setInitialExpandedChildrenCount(4);
    screen.addPreference(networkCategory);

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
    networkCategory.addPreference(mPrivateDnsPreference);

    if (SelfControlManager.isXiaomiDevice()) {
      Preference xiaomiPref = new Preference(prefContext);
      xiaomiPref.setKey("xiaomi_hardening_guide");
      xiaomiPref.setTitle("⚡ Xiaomi / HyperOS Compatibility Guide");
      xiaomiPref.setSummary(
          "Tap for essential instructions to ensure Device Owner & Private DNS persistence on MIUI/HyperOS");
      xiaomiPref.setOnPreferenceClickListener(
          pref -> {
            showXiaomiOptimizationDialog();
            return true;
          });
      networkCategory.addPreference(xiaomiPref);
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
    networkCategory.addPreference(mSearchEnginePolicyPreference);

    mBrowserSafeSearchPreference =
        createBrowserSwitch(
            prefContext,
            SelfControlManager.getBrowserSafeSearchKey(),
            R.string.self_control_browser_safesearch_title,
            R.string.self_control_browser_safesearch_summary,
            R.string.self_control_browser_safesearch_info);
    networkCategory.addPreference(mBrowserSafeSearchPreference);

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
    networkCategory.addPreference(mYouTubeRestrictedPreference);

    mBrowserIncognitoPreference =
        createBrowserSwitch(
            prefContext,
            SelfControlManager.getBrowserIncognitoKey(),
            R.string.self_control_browser_incognito_title,
            R.string.self_control_browser_incognito_summary,
            R.string.self_control_browser_incognito_info);
    networkCategory.addPreference(mBrowserIncognitoPreference);

    mBrowserHistoryPreference =
        createBrowserSwitch(
            prefContext,
            SelfControlManager.getBrowserLockHistoryKey(),
            R.string.self_control_browser_history_title,
            R.string.self_control_browser_history_summary,
            R.string.self_control_browser_history_info);
    networkCategory.addPreference(mBrowserHistoryPreference);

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
    networkCategory.addPreference(mVpnSecurityPreference);

    // =========================================================================
    // PILLAR 5: 📦 APP LIFECYCLE & INSTALLATION
    // =========================================================================
    PreferenceCategory appLifecycleCategory = new PreferenceCategory(prefContext);
    appLifecycleCategory.setTitle("📦 App Lifecycle & Installation");
    screen.addPreference(appLifecycleCategory);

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
    appLifecycleCategory.addPreference(mInstallModePreference);

    mAppInboxPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "App Inbox",
                    "Review newly installed browsers, suspended apps, and apps whose in-app WebViews or Custom Tabs are blocked.\n\n"
                        + "• Allow Full Access: lets the app and its built-in browser run normally.\n"
                        + "• Allow Native App (Block In-App Browser): keeps the native app usable while blocking embedded WebViews and Custom Tabs.\n"
                        + "• Keep Blocked (Dismiss): keeps the block active and clears the Dashboard inbox."));
    mAppInboxPreference.setTitle("📥 App Inbox");
    mAppInboxPreference.setKey("app_inbox");
    mAppInboxPreference.setOnPreferenceClickListener(
        pref -> {
          showAppInboxDialog(getActivity(), this::refreshAllUi);
          return true;
        });
    appLifecycleCategory.addPreference(mAppInboxPreference);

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
    appLifecycleCategory.addPreference(mManageSuspendedAppsPreference);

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
    appLifecycleCategory.addPreference(mManageHiddenAppsPreference);

    // =========================================================================
    // PILLAR 6: ⚙️ OS-LEVEL DEVICE LOCKS (ANDROID DPC — HARDEST TO BYPASS)
    // =========================================================================
    mHardeningCategory = new PreferenceCategory(prefContext);
    mHardeningCategory.setKey("hardening_category");
    mHardeningCategory.setTitle("⚙️ OS-Level Device Locks");
    mHardeningCategory.setInitialExpandedChildrenCount(3);
    screen.addPreference(mHardeningCategory);

    mDisallowSetTimePreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_CONFIG_DATE_TIME,
            R.string.self_control_disallow_set_time_title,
            R.string.self_control_disallow_set_time_summary,
            R.string.self_control_disallow_set_time_info,
            false);
    mHardeningCategory.addPreference(mDisallowSetTimePreference);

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
    mHardeningCategory.addPreference(mDisallowAppsControlPreference);

    mDisallowSafeBootPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_SAFE_BOOT,
            R.string.self_control_disallow_safe_boot_title,
            R.string.self_control_disallow_safe_boot_summary,
            R.string.self_control_disallow_safe_boot_info,
            false);
    mHardeningCategory.addPreference(mDisallowSafeBootPreference);

    mDisallowUnknownSourcesPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
            R.string.self_control_disallow_unknown_sources_title,
            R.string.self_control_disallow_unknown_sources_summary,
            R.string.self_control_disallow_unknown_sources_info,
            false);
    mHardeningCategory.addPreference(mDisallowUnknownSourcesPreference);

    if (Util.SDK_INT >= VERSION_CODES.M) {
      mDisallowNetworkResetPreference =
          createRestrictionSwitch(
              prefContext,
              UserManager.DISALLOW_NETWORK_RESET,
              R.string.self_control_disallow_network_reset_title,
              R.string.self_control_disallow_network_reset_summary,
              R.string.self_control_disallow_network_reset_info,
              false);
      mHardeningCategory.addPreference(mDisallowNetworkResetPreference);
    }

    mDisallowConfigTetheringPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_CONFIG_TETHERING,
            R.string.self_control_disallow_tethering_title,
            R.string.self_control_disallow_tethering_summary,
            R.string.self_control_disallow_tethering_info,
            false);
    mHardeningCategory.addPreference(mDisallowConfigTetheringPreference);

    if (Util.SDK_INT >= 34) {
      mDisallowConfigDefaultAppsPreference =
          new InfoSwitchPreference(
              prefContext,
              false,
              () ->
                  showInfoDialog(
                      "Lock Default Apps in Android Settings (OS DPC)",
                      "Uses Android 14+ OS restriction (DISALLOW_CONFIG_DEFAULT_APPS) so Settings → Default Apps cannot switch away from your protected browser/launcher even if Accessibility is paused."));
      mDisallowConfigDefaultAppsPreference.setKey(UserManager.DISALLOW_CONFIG_DEFAULT_APPS);
      mDisallowConfigDefaultAppsPreference.setTitle("Lock Default Apps in Settings (OS Lock)");
      mDisallowConfigDefaultAppsPreference.setSummary(
          "OS-level lock preventing changing Default Browser, Home, or SMS in Android Settings");
      mDisallowConfigDefaultAppsPreference.setOnPreferenceChangeListener(
          (p, newValue) -> {
            handleUserRestrictionToggle(
                UserManager.DISALLOW_CONFIG_DEFAULT_APPS,
                "Lock Default Apps (OS Lock)",
                (Boolean) newValue);
            return false;
          });
      mHardeningCategory.addPreference(mDisallowConfigDefaultAppsPreference);
    }

    mDisallowAddUserPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_ADD_USER,
            R.string.self_control_disallow_add_user_title,
            R.string.self_control_disallow_add_user_summary,
            R.string.self_control_disallow_add_user_info,
            false);
    mHardeningCategory.addPreference(mDisallowAddUserPreference);

    if (Util.SDK_INT >= 28) {
      mDisallowUserSwitchPreference =
          new InfoSwitchPreference(
              prefContext,
              false,
              () ->
                  showInfoDialog(
                      "Block Switching Users / Guest Account (OS DPC)",
                      "Prevents switching into an existing Guest or secondary user account to bypass CoreDPC filters (Device Owner)."));
      mDisallowUserSwitchPreference.setKey(UserManager.DISALLOW_USER_SWITCH);
      mDisallowUserSwitchPreference.setTitle("Block Switching to Guest / Other Users");
      mDisallowUserSwitchPreference.setSummary(
          "OS Lock (Device Owner) — Stops switching to Guest or secondary profiles");
      mDisallowUserSwitchPreference.setOnPreferenceChangeListener(
          (p, newValue) -> {
            handleUserRestrictionToggle(
                UserManager.DISALLOW_USER_SWITCH,
                "Block User Switching",
                (Boolean) newValue);
            return false;
          });
      mHardeningCategory.addPreference(mDisallowUserSwitchPreference);
    }

    if (Util.SDK_INT >= VERSION_CODES.O) {
      mDisallowAddManagedProfilePreference =
          createRestrictionSwitch(
              prefContext,
              "no_add_managed_profile",
              R.string.self_control_disallow_add_managed_profile_title,
              R.string.self_control_disallow_add_managed_profile_summary,
              R.string.self_control_disallow_add_managed_profile_info,
              false);
      mHardeningCategory.addPreference(mDisallowAddManagedProfilePreference);
    }

    if (Util.SDK_INT >= 35) {
      mDisallowAddPrivateProfilePreference =
          new InfoSwitchPreference(
              prefContext,
              false,
              () ->
                  showInfoDialog(
                      "Block Android 15 Private Space (OS DPC)",
                      "Uses DISALLOW_ADD_PRIVATE_PROFILE to prevent creating a hidden Android 15 Private Space container with unfiltered browsers/apps (Device Owner)."));
      mDisallowAddPrivateProfilePreference.setKey("no_add_private_profile");
      mDisallowAddPrivateProfilePreference.setTitle("Block Creating Private Space (Android 15+)");
      mDisallowAddPrivateProfilePreference.setSummary(
          "OS Lock (Device Owner) — Closes the hidden Private Space bypass on Android 15+");
      mDisallowAddPrivateProfilePreference.setOnPreferenceChangeListener(
          (p, newValue) -> {
            handleUserRestrictionToggle(
                "no_add_private_profile",
                "Block Private Space",
                (Boolean) newValue);
            return false;
          });
      mHardeningCategory.addPreference(mDisallowAddPrivateProfilePreference);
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
          handleUserRestrictionToggle(restrictionKey, getString(titleRes), (Boolean) newValue);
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

  private void showInfoDialog(CharSequence title, CharSequence message) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle(title)
        .setMessage(message)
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
        "adb shell pm grant "
            + activity.getPackageName()
            + " android.permission.WRITE_SECURE_SETTINGS";

    StringBuilder sb = new StringBuilder();
    sb.append("⚡ WRITE_SECURE_SETTINGS AUTHORITY:\n\n");
    if (granted) {
      sb.append("• Status: ✅ Granted (Privileged Auto-Recovery Active)\n\n");
      sb.append("• Protection Status:\n");
      sb.append(
          "  1. Silent Auto-Re-Enable: If Samsung Device Care, Xiaomi MIUI, or any task killer"
              + " stops the Accessibility Guard in the background, CoreDPC restores it in < 5ms.\n");
      sb.append(
          "  2. Multi-Window UI Lock: Blocks accessing the Accessibility settings screen in"
              + " Settings.\n\n");
      sb.append("No further action required!");
    } else {
      sb.append("• Status: ⚠️ Not Granted (UI Lock & Fail-Safe App-Suspend active)\n\n");
      sb.append("• Why grant this?\n");
      sb.append(
          "  Allows CoreDPC to silently restore the Accessibility Guard in < 5ms if an OEM battery cleaner (Samsung/Xiaomi) stops it in the background.\n\n");
      sb.append("• 1-Line Command (Run via Computer ADB or On-Device Wireless Debugging):\n");
      sb.append("  ").append(adbCommand).append("\n\n");
      sb.append("• Tamper-Proof Fail-Safe:\n");
      sb.append("  Even without this permission, if Accessibility is ever stopped, CoreDPC immediately suspends all browsers until it is re-enabled!");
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

  @Override
  public void onResume() {
    super.onResume();
    if (getActivity() != null && getActivity().getActionBar() != null) {
      getActivity().getActionBar().setTitle(R.string.self_control_title);
    }
    SelfControlManager.reconcileSmartInstallPackages(getActivity());
    SelfControlManager.checkAndNotifyZeroDelay(getActivity());
    refreshAllUi();
    handleDeepLinkIfNeeded();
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

    int installMode = SelfControlManager.getInstallMode(context);
    mInstallModePreference.setSummary(getInstallModeSummary(installMode));
    if (mAppInboxPreference != null) {
      int unreviewed = SelfControlManager.getUnreviewedAppInboxCount(context);
      int dismissed = SelfControlManager.getDismissedAppInboxCount(context);
      if (unreviewed == 0 && dismissed == 0) {
        mAppInboxPreference.setSummary("Clean — no new apps waiting for review");
      } else if (dismissed == 0) {
        mAppInboxPreference.setSummary(unreviewed + " app(s) waiting for review");
      } else {
        mAppInboxPreference.setSummary(
            unreviewed + " waiting • " + dismissed + " dismissed (Tap to review)");
      }
    }

    if (mManageSuspendedAppsPreference != null) {
      mManageSuspendedAppsPreference.setSummary(
          mCachedSuspendedCount >= 0
              ? getString(R.string.self_control_manage_suspended_summary, mCachedSuspendedCount)
              : "Calculating suspended apps… (Tap to manage)");
    }
    if (mManageHiddenAppsPreference != null) {
      mManageHiddenAppsPreference.setSummary(
          mCachedHiddenCount >= 0
              ? getString(R.string.self_control_manage_hidden_summary, mCachedHiddenCount)
              : "Calculating hidden apps… (Tap to manage)");
    }
    refreshAppLifecycleCountsAsync(context);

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
          int dnsTier = getDnsFilteringTier(SelfControlManager.getLockedPrivateDnsHost(context));
          if (dnsTier == 5) {
            ytSummary = "Off in Browser — ⚠️ Family DNS still enforces Moderate";
          } else if (dnsTier == 3) {
            ytSummary = "Off (Unrestricted — Custom DNS rules may still apply)";
          } else {
            ytSummary = "Off (Unrestricted)";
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
      if (serviceConfigured
          && !serviceConnected
          && !SelfControlManager.isBankingA11yPauseActive(context)) {
        SelfControlManager.healStuckAccessibilityServices(context, false, "UI-ZombieDetected");
      }
      boolean locked = SelfControlManager.isLockAccessibilityInSettingsEnabled(context);
      SharedPreferences prefs = SelfControlManager.getPrefs(context);
      boolean bootstrapped = prefs.getBoolean(PREF_A11Y_SETTINGS_LOCK_BOOTSTRAPPED, false);
      if (serviceActive
          && !locked
          && !bootstrapped
          && !SelfControlManager.hasLockAccessibilityInSettingsPreference(context)
          && !SelfControlManager.hasPendingChange(
              context, SelfControlManager.ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS)) {
        SelfControlManager.setLockAccessibilityInSettingsDirect(context, true);
        prefs.edit().putBoolean(PREF_A11Y_SETTINGS_LOCK_BOOTSTRAPPED, true).apply();
        locked = true;
      } else if (locked && !bootstrapped) {
        prefs.edit().putBoolean(PREF_A11Y_SETTINGS_LOCK_BOOTSTRAPPED, true).apply();
      }
      boolean hasAutoReEnable = SelfControlManager.hasWriteSecureSettingsPermission(context);
      boolean bankingPaused = SelfControlManager.isBankingA11yPauseActive(context);
      String svcStatus =
          bankingPaused
              ? "Service: ⏸️ Paused for Banking"
              : (serviceActive
                  ? "Service: ✅ Active"
                  : (serviceConfigured ? "Service: 🔄 Re-binding" : "Service: ⚠️ Off"));
      String lockStatus = locked ? "Settings Lock: ✅" : "Settings Lock: Off";
      String autoStatus = hasAutoReEnable ? "Silent Recovery: ✅" : "Silent Recovery: ADB Setup";
      mAccessibilityGuardPreference.setSummary(
          svcStatus + " | " + lockStatus + " | " + autoStatus);
    }
    if (mBlockedKeywordsPreference != null) {
      List<String> kws = SelfControlManager.getBlockedKeywords(context);
      int cascadeCount = SelfControlManager.getCascadeBlockedSites(context).size();
      SelfControlManager.UrlBlocklistQuotaInfo quota =
          SelfControlManager.getUrlBlocklistQuotaInfo(context);
      String urlStr =
          quota.customCount == 0
              ? "Websites: 0"
              : ("Websites: "
                  + quota.customCount
                  + (cascadeCount > 0 ? " (" + cascadeCount + " cascade)" : ""));
      String kwStr =
          kws.isEmpty() ? "Keywords: 0" : ("Keywords: " + kws.size());
      mBlockedKeywordsPreference.setSummary(
          urlStr
              + " • "
              + kwStr
              + " • "
              + quota.customPrioritySlotsLeft
              + " Chromium URL slots left");
    }
    if (mAppShieldPreference != null) {
      int mode = SelfControlManager.getAppShieldMode(context);
      String modeName =
          mode == SelfControlManager.APP_SHIELD_MODE_STRICT
              ? "Strict (Scan Every App)"
              : "Smart Balanced (Recommended)";
      boolean smartWeb = SelfControlManager.isSmartWebViewEnforcementEnabled(context);
      boolean blockAllWeb = SelfControlManager.isBlockInAppBrowsersEnabled(context);
      Set<String> targetedWeb = SelfControlManager.getBlockedInAppWebViewPackages(context);
      Set<String> exempt = SelfControlManager.getKeywordExemptPackages(context);
      String wvStatus =
          blockAllWeb
              ? "Mini-Browsers: Force-Closed Everywhere"
              : (!targetedWeb.isEmpty()
                  ? "Mini-Browsers: Closed in " + targetedWeb.size() + " app(s)"
                  : (smartWeb ? "Mini-Browsers: Scanned & Filtered" : "Mini-Browsers: Off"));
      String appStr =
          exempt.isEmpty()
              ? "Trusted Apps: Default set"
              : ("Trusted Apps: " + exempt.size() + " custom");
      mAppShieldPreference.setSummary(modeName + " • " + wvStatus + " • " + appStr);
    }
    if (mKeywordExemptAppsPreference != null) {
      Set<String> ex = SelfControlManager.getBuiltinPackExceptionsSet(context);
      boolean skipKw = SelfControlManager.isAllowlistExemptsKeywordsEnabled(context);
      String wlStr =
          ex.isEmpty()
              ? "0 allowed sites/words"
              : (ex.size() + " allowed site(s)/word(s)");
      String kwModeStr =
          skipKw
              ? "Keywords on allowed pages: Skipped"
              : "Keywords on allowed pages: Checked";
      mKeywordExemptAppsPreference.setSummary(
          wlStr + " • " + kwModeStr + " (Tap to edit or check 📋 Log)");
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
    if (mBlockedSettingsSectionsPreference != null) {
      List<String> secs = SelfControlManager.getBlockedSettingsSections(context);
      mBlockedSettingsSectionsPreference.setSummary(
          secs.isEmpty()
              ? getString(R.string.self_control_settings_sections_empty)
              : "Locked in Settings: " + TextUtils.join(", ", secs));
    }
    if (mCustomElementBlockerPreference != null) {
      List<CustomElementRule> rules = SelfControlManager.getCustomElementRules(context);
      long nowMs = System.currentTimeMillis();
      int activeCount = 0;
      for (CustomElementRule r : rules) {
        if (r.isEffectiveNow(nowMs)) {
          activeCount++;
        }
      }
      boolean hasCapture = !TextUtils.isEmpty(SelfControlManager.getLastCapturedElementJson(context));
      if (hasCapture) {
        mCustomElementBlockerPreference.setSummary(
            "📌 Captured target ready to review • " + activeCount + " rule(s) active");
      } else if (activeCount == 0) {
        mCustomElementBlockerPreference.setSummary(
            "No custom UI targets locked — Capture taps, import XML/JSON, or use presets");
      } else {
        mCustomElementBlockerPreference.setSummary(
            activeCount + " protected UI target(s) active across apps & Settings");
      }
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
    boolean isDo = Util.isDeviceOwner(context);
    boolean osSafeBootLocked = restrictions.getBoolean(UserManager.DISALLOW_SAFE_BOOT, false);
    boolean a11ySafeModeGuard = SelfControlManager.isAccessibilitySafeModeGuardEnabled(context);
    mDisallowSafeBootPreference.setChecked(isDo ? osSafeBootLocked : a11ySafeModeGuard);
    if (a11ySafeModeGuard && isDo && !osSafeBootLocked) {
      mDisallowSafeBootPreference.setSummary(
          getString(R.string.self_control_disallow_safe_boot_summary)
              + " (Accessibility Safe Mode Guard is active)");
    } else if (a11ySafeModeGuard && !isDo) {
      mDisallowSafeBootPreference.setSummary(
          "Protected via Accessibility Safe Mode Guard (Profile Owner mode)");
    } else {
      mDisallowSafeBootPreference.setSummary(R.string.self_control_disallow_safe_boot_summary);
    }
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
    if (mDisallowConfigDefaultAppsPreference != null) {
      mDisallowConfigDefaultAppsPreference.setChecked(
          restrictions.getBoolean(UserManager.DISALLOW_CONFIG_DEFAULT_APPS, false));
    }
    if (mDisallowAddUserPreference != null) {
      mDisallowAddUserPreference.setChecked(
          restrictions.getBoolean(UserManager.DISALLOW_ADD_USER, false));
    }
    if (mDisallowUserSwitchPreference != null) {
      mDisallowUserSwitchPreference.setChecked(
          restrictions.getBoolean(UserManager.DISALLOW_USER_SWITCH, false));
    }
    if (mDisallowAddManagedProfilePreference != null) {
      mDisallowAddManagedProfilePreference.setChecked(
          restrictions.getBoolean("no_add_managed_profile", false));
    }
    if (mDisallowAddPrivateProfilePreference != null) {
      mDisallowAddPrivateProfilePreference.setChecked(
          restrictions.getBoolean("no_add_private_profile", false));
    }

    if (mHardeningCategory != null) {
      int activeOsLocks = 0;
      for (int i = 0; i < mHardeningCategory.getPreferenceCount(); i++) {
        Preference p = mHardeningCategory.getPreference(i);
        if (p instanceof InfoSwitchPreference && ((InfoSwitchPreference) p).isChecked()) {
          activeOsLocks++;
        }
      }
      mHardeningCategory.setTitle(
          activeOsLocks > 0
              ? "⚙️ OS-Level Device Locks (" + activeOsLocks + " active)"
              : "⚙️ OS-Level Device Locks");
    }

    SelfControlManager.triggerAutoBackupSync(context);

    // Pending changes are surfaced solely on the Home Dashboard (Single Home Rule).
  }

  private void refreshPendingChangesUi() {
    // Removed duplicate Shields pending category; Home Dashboard is the Single Home.
  }

  static void updatePendingBannerPreference(Context context, Preference bannerPref) {
    if (context == null || bannerPref == null) {
      return;
    }
    List<PendingChange> pending = SelfControlManager.getPendingChanges(context);
    if (pending.isEmpty()) {
      bannerPref.setVisible(false);
      return;
    }
    long now = System.currentTimeMillis();
    PendingChange next = pending.get(0);
    for (PendingChange c : pending) {
      if (c.readyAtMillis < next.readyAtMillis) {
        next = c;
      }
    }
    String status =
        next.isReady(now)
            ? "Ready to apply now!"
            : ("Ready in " + SelfControlManager.formatDuration(next.getRemainingMillis(now)));
    String detail = SelfControlManager.formatPendingChangeInlineSummary(context, next);
    String detailPart = !TextUtils.isEmpty(detail) ? (" — " + detail) : "";
    bannerPref.setTitle("⏳ " + pending.size() + " Pending Policy Change(s)");
    bannerPref.setSummary(
        "Earliest: " + next.displayTitle + detailPart + " (" + status + ") — Tap to manage");
    bannerPref.setVisible(true);
  }

  static void showPendingChangesListDialog(Activity activity, Runnable onChanged) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<PendingChange> pending = SelfControlManager.getPendingChanges(activity);
    if (pending.isEmpty()) {
      Toast.makeText(activity, R.string.self_control_no_pending_title, Toast.LENGTH_SHORT).show();
      if (onChanged != null) onChanged.run();
      return;
    }
    long now = System.currentTimeMillis();
    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();
    for (PendingChange c : pending) {
      String state =
          c.isReady(now)
              ? "✅ READY TO APPLY"
              : ("⏳ Wait " + SelfControlManager.formatDuration(c.getRemainingMillis(now)));
      String detail = SelfControlManager.formatPendingChangeInlineSummary(activity, c);
      String subtitle =
          (!TextUtils.isEmpty(detail) ? (detail + "\n") : "")
              + state
              + " — Tap to view details or cancel";
      items.add(
          new SelfControlDialogUi.ActionItem(
              c.displayTitle,
              subtitle,
              false,
              () -> showPendingChangeActionDialog(activity, c, onChanged)));
    }
    SelfControlDialogUi.showSearchableActionListDialog(
        activity,
        activity.getString(R.string.self_control_pending_category),
        "Queued relaxations wait out their cooldown delay before activating. Tap any item to inspect or cancel:",
        false,
        items,
        activity.getString(android.R.string.cancel),
        null,
        null);
  }

  static void showPendingChangeActionDialog(
      Activity activity, PendingChange change, Runnable onChanged) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    long now = System.currentTimeMillis();
    boolean ready = change.isReady(now);
    String detailReport = SelfControlManager.formatPendingChangeDetailReport(activity, change);

    AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(change.displayTitle);
    if (ready) {
      int pauseSec = SelfControlManager.getUnlockPauseSeconds(activity);
      boolean criticalOnly = SelfControlManager.isUnlockPauseCriticalOnly(activity);
      boolean isCritical = SelfControlManager.isPendingChangeCriticalForUnlockPause(change);
      if (SelfControlManager.shouldRequireUnlockPause(pauseSec, criticalOnly, isCritical)) {
        showUnlockPauseConfirmationDialog(activity, change, detailReport, pauseSec, onChanged);
        return;
      }
      String msg = activity.getString(R.string.self_control_dialog_ready_message);
      if (!TextUtils.isEmpty(detailReport)) {
        msg = msg + "\n\n" + detailReport;
      }
      builder.setMessage(msg);
      builder.setPositiveButton(
          R.string.self_control_apply_now_button,
          (dialog, which) -> {
            if (SelfControlManager.applyPendingChange(activity, change, false)) {
              Toast.makeText(
                      activity,
                      activity.getString(R.string.self_control_applied_toast, change.displayTitle),
                      Toast.LENGTH_SHORT)
                  .show();
            } else {
              Toast.makeText(
                      activity, R.string.self_control_apply_failed_toast, Toast.LENGTH_SHORT)
                  .show();
            }
            if (onChanged != null) onChanged.run();
          });
    } else {
      String remaining = SelfControlManager.formatDuration(change.getRemainingMillis(now));
      String msg = activity.getString(R.string.self_control_dialog_waiting_message, remaining);
      if (!TextUtils.isEmpty(detailReport)) {
        msg = msg + "\n\n" + detailReport;
      }
      builder.setMessage(msg);
      if (SelfControlManager.hasPartnerPasscode(activity)) {
        builder.setPositiveButton(
            R.string.self_control_passcode_override_button,
            (dialog, which) -> promptPartnerPasscodeDialog(activity, change, onChanged));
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
              if (onChanged != null) onChanged.run();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private static void showUnlockPauseConfirmationDialog(
      Activity activity,
      PendingChange change,
      String detailReport,
      int pauseSeconds,
      Runnable onChanged) {
    if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    float density = activity.getResources().getDisplayMetrics().density;

    TextView subtitle = new TextView(activity);
    String bodyText = "About to confirm: " + change.displayTitle;
    if (!TextUtils.isEmpty(detailReport)) {
      bodyText = bodyText + "\n\n" + detailReport;
    }
    subtitle.setText(bodyText);
    subtitle.setTextSize(13.5f);
    subtitle.setPadding(0, 0, 0, (int) (10 * density));
    sc.body.addView(subtitle);

    String note = SelfControlManager.getCommitmentNote(activity);
    if (!TextUtils.isEmpty(note)) {
      sc.body.addView(SelfControlDialogUi.createInfoBanner(activity, "Your Reminder Note", note));
    }

    final ProgressBar progressBar =
        new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
    progressBar.setMax(pauseSeconds);
    progressBar.setProgress(0);
    LinearLayout.LayoutParams pbLp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    pbLp.topMargin = (int) (8 * density);
    sc.body.addView(progressBar, pbLp);

    final TextView statusTv = new TextView(activity);
    statusTv.setText("Please wait " + pauseSeconds + "s before confirming…");
    statusTv.setTextSize(12.5f);
    statusTv.setPadding(0, (int) (6 * density), 0, 0);
    sc.body.addView(statusTv);

    final AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("Take a Moment Before Unlocking")
            .setView(sc.scrollView)
            .setPositiveButton(
                "Wait " + pauseSeconds + "s…",
                (dialog, which) -> {
                  if (SelfControlManager.applyPendingChange(activity, change, false)) {
                    Toast.makeText(
                            activity,
                            activity.getString(
                                R.string.self_control_applied_toast, change.displayTitle),
                            Toast.LENGTH_SHORT)
                        .show();
                  } else {
                    Toast.makeText(
                            activity, R.string.self_control_apply_failed_toast, Toast.LENGTH_SHORT)
                        .show();
                  }
                  if (onChanged != null) onChanged.run();
                })
            .setNeutralButton(
                R.string.self_control_cancel_request_button,
                (dialog, which) -> {
                  SelfControlManager.removePendingChange(activity, change.id);
                  Toast.makeText(
                          activity,
                          R.string.self_control_request_cancelled_toast,
                          Toast.LENGTH_SHORT)
                      .show();
                  if (onChanged != null) onChanged.run();
                })
            .setNegativeButton("Keep Protection", null)
            .create();

    final Handler handler = new Handler(Looper.getMainLooper());
    final int[] remaining = {pauseSeconds};
    dlg.setOnDismissListener(d -> handler.removeCallbacksAndMessages(null));
    dlg.show();

    final android.widget.Button positiveBtn = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
    if (positiveBtn != null) {
      positiveBtn.setEnabled(false);
    }

    final Runnable[] tickRef = new Runnable[1];
    tickRef[0] =
        () -> {
          if (activity.isFinishing() || activity.isDestroyed() || !dlg.isShowing()) {
            return;
          }
          remaining[0]--;
          int elapsed = pauseSeconds - Math.max(0, remaining[0]);
          progressBar.setProgress(elapsed);
          android.widget.Button btn = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
          if (remaining[0] > 0) {
            statusTv.setText("Please wait " + remaining[0] + "s before confirming…");
            if (btn != null) {
              btn.setText("Wait " + remaining[0] + "s…");
              btn.setEnabled(false);
            }
            handler.postDelayed(tickRef[0], 1000L);
          } else {
            statusTv.setText("Ready — tap Confirm Change to apply.");
            if (btn != null) {
              btn.setText("Confirm Change");
              btn.setEnabled(true);
            }
          }
        };
    handler.postDelayed(tickRef[0], 1000L);
  }

  private static void promptPartnerPasscodeDialog(
      Activity activity, PendingChange change, Runnable onChanged) {
    if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
      return;
    }
    final EditText input = new EditText(activity);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    input.setHint("Enter Partner Passcode");

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_passcode_override_button)
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              if (activity.isFinishing() || activity.isDestroyed()) {
                return;
              }
              if (SelfControlManager.verifyPartnerPasscode(
                  activity, input.getText().toString())) {
                if (SelfControlManager.applyPendingChange(activity, change, true)) {
                  Toast.makeText(
                          activity,
                          activity.getString(
                              R.string.self_control_applied_toast, change.displayTitle),
                          Toast.LENGTH_SHORT)
                      .show();
                }
                if (onChanged != null) onChanged.run();
              } else {
                Toast.makeText(activity, "Invalid Partner Passcode", Toast.LENGTH_SHORT).show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showPendingChangeDialog(PendingChange change) {
    showPendingChangeActionDialog(getActivity(), change, this::refreshAllUi);
  }

  private static final int POLICY_ACTION_NOOP = 0;
  private static final int POLICY_ACTION_APPLIED = 1;
  private static final int POLICY_ACTION_QUEUED = 2;

  private void confirmAndQueuePendingChange(
      String actionType,
      String targetKey,
      String targetValue,
      String displayTitle) {
    confirmAndQueuePendingChange(actionType, targetKey, targetValue, displayTitle, (Runnable) null);
  }

  private void confirmAndQueuePendingChange(
      String actionType,
      String targetKey,
      String targetValue,
      String displayTitle,
      Runnable onConfirmed) {
    String pendingId = TextUtils.isEmpty(targetKey) ? actionType : (actionType + ":" + targetKey);
    confirmAndQueuePendingChange(
        pendingId, actionType, targetKey, targetValue, displayTitle, onConfirmed);
  }

  private void confirmAndQueuePendingChange(
      String pendingId,
      String actionType,
      String targetKey,
      String targetValue,
      String displayTitle) {
    confirmAndQueuePendingChange(
        pendingId, actionType, targetKey, targetValue, displayTitle, null);
  }

  private void confirmAndQueuePendingChange(
      String pendingId,
      String actionType,
      String targetKey,
      String targetValue,
      String displayTitle,
      Runnable onConfirmed) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(activity, actionType, targetKey);
    new AlertDialog.Builder(activity)
        .setTitle("Queue Policy Change?")
        .setMessage(
            "Are you sure you want to queue this policy change with your "
                + delayMin
                + "-minute cooldown delay?\n\n• "
                + displayTitle)
        .setPositiveButton(
            "Queue Change",
            (d, w) -> {
              if (!isHostAlive(activity)) {
                return;
              }
              SelfControlManager.queuePendingChange(
                  activity, pendingId, actionType, targetKey, targetValue, displayTitle);
              Toast.makeText(
                      activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                  .show();
              refreshAllUi();
              if (onConfirmed != null) {
                onConfirmed.run();
              }
            })
        .setNegativeButton(
            android.R.string.cancel,
            (d, w) -> {
              if (isHostAlive(activity)) {
                refreshAllUi();
              }
            })
        .setOnCancelListener(
            d -> {
              if (isHostAlive(activity)) {
                refreshAllUi();
              }
            })
        .show();
  }

  // --- Installation Control Mode (Off / Smart / Hard) ---

  private void showInstallModeDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }

    final int[] modeValues = {
      SelfControlManager.INSTALL_MODE_OFF,
      SelfControlManager.INSTALL_MODE_SMART_BROWSERS_ONLY,
      SelfControlManager.INSTALL_MODE_SMART,
      SelfControlManager.INSTALL_MODE_HARD
    };
    String[] titles = {
      getString(R.string.self_control_install_mode_off),
      getString(R.string.self_control_install_mode_smart_browsers_only),
      getString(R.string.self_control_install_mode_smart),
      getString(R.string.self_control_install_mode_hard)
    };
    String[] subtitles = {
      "Allows all app installations from Play Store and other stores.",
      "Suspends new standalone browsers. Keeps normal new apps usable while blocking their embedded WebViews & Custom Tabs. Appears in App Inbox.",
      "Suspends every newly installed app until approved in App Inbox — existing apps keep working.",
      "Blocks all new Play Store installs and sideloads completely."
    };
    int currentMode = SelfControlManager.getInstallMode(activity);
    int selectedIndex = 0;
    for (int i = 0; i < modeValues.length; i++) {
      if (modeValues[i] == currentMode) {
        selectedIndex = i;
        break;
      }
    }

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        getString(R.string.self_control_install_mode_title),
        "Control how new apps can be installed onto this device:",
        titles,
        subtitles,
        selectedIndex,
        null,
        null,
        index -> requestSetInstallMode(modeValues[index]));
  }

  private void requestSetInstallMode(int newMode) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    int currentMode = SelfControlManager.getInstallMode(activity);
    if (newMode == currentMode) {
      SelfControlManager.removePendingChange(
          activity, SelfControlManager.ACTION_TYPE_SET_INSTALL_MODE);
      refreshAllUi();
      return;
    }

    boolean isTightening =
        SelfControlManager.getInstallModeStrictnessRank(newMode)
            > SelfControlManager.getInstallModeStrictnessRank(currentMode);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMinutes =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_INSTALL_MODE, "");

    if ((isTightening && instantAllowed) || delayMinutes == 0) {
      SelfControlManager.setInstallModeDirect(activity, newMode);
      Toast.makeText(
              activity,
              getString(
                  R.string.self_control_install_mode_updated_toast, getInstallModeSummary(newMode)),
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      String title =
          getString(
              R.string.self_control_pending_install_mode_title, getInstallModeSummary(newMode));
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_INSTALL_MODE,
          "",
          String.valueOf(newMode),
          title);
    }
  }


  // --- Browser & Android System WebView Hardening ---

  private void handleBrowserPolicyToggle(String policyKey, String policyTitle, boolean enable) {
    applyOrQueueBrowserPolicy(policyKey, policyTitle, enable, true, null, null);
  }

  private void handleBrowserPolicyToggle(
      String policyKey, String policyTitle, boolean enable, Runnable onConfirmed) {
    applyOrQueueBrowserPolicy(policyKey, policyTitle, enable, true, null, onConfirmed);
  }

  private int applyOrQueueBrowserPolicy(
      String policyKey,
      String policyTitle,
      boolean enable,
      boolean confirmWithDialog,
      String customPendingTitle,
      Runnable onConfirmed) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return POLICY_ACTION_NOOP;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BROWSER_POLICY, policyKey);

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBrowserPolicyBooleanDirect(activity, policyKey, enable);
      refreshAllUi();
      if (onConfirmed != null) {
        onConfirmed.run();
      }
      return POLICY_ACTION_APPLIED;
    }
    String title =
        customPendingTitle != null
            ? customPendingTitle
            : (enable
                ? getString(R.string.self_control_pending_enable_restriction, policyTitle)
                : getString(R.string.self_control_pending_disable_restriction, policyTitle));
    if (confirmWithDialog) {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BROWSER_POLICY,
          policyKey,
          String.valueOf(enable),
          title,
          onConfirmed);
    } else {
      String pendingId = SelfControlManager.ACTION_TYPE_SET_BROWSER_POLICY + ":" + policyKey;
      SelfControlManager.queuePendingChange(
          activity,
          pendingId,
          SelfControlManager.ACTION_TYPE_SET_BROWSER_POLICY,
          policyKey,
          String.valueOf(enable),
          title);
      if (onConfirmed != null) {
        onConfirmed.run();
      }
    }
    return POLICY_ACTION_QUEUED;
  }

  private void showSearchEnginePolicyDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int currentMode = SearchEngineCatalog.getSearchEngineMode(activity);
    String[] titles = {
      "🌐 Unrestricted",
      "🛡️ Block Alternative Engines",
      "🔒 Strict Allowlist (Recommended)"
    };
    String[] subtitles = {
      "All web search engines remain accessible.",
      "Blocks 720+ alternative & proxy search engines; major engines (Google, Bing, DDG, etc.) remain allowed with SafeSearch.",
      "Locks search to ONLY the approved engines you choose below; blocks all other 720+ search engines in Chromium & WebViews."
    };

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        getString(R.string.self_control_search_engine_title),
        "Choose how strictly web search engines are controlled across browsers and mini-browsers:",
        titles,
        subtitles,
        currentMode,
        "Select Allowed Engines…",
        this::showAllowedSearchEnginesPicker,
        which -> {
          if (which != currentMode) {
            handleSearchEngineModeChange(which);
          } else if (which == SearchEngineCatalog.MODE_STRICT_ALLOWLIST) {
            showAllowedSearchEnginesPicker();
          }
        });
  }

  private void handleSearchEngineModeChange(int newMode) {
    applyOrQueueSearchEngineMode(newMode, true, true);
  }

  private int applyOrQueueSearchEngineMode(
      int newMode, boolean confirmWithDialog, boolean openPickerIfStrict) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return POLICY_ACTION_NOOP;
    }
    int currentMode = SearchEngineCatalog.getSearchEngineMode(activity);
    if (newMode == currentMode) {
      SelfControlManager.removePendingChange(
          activity, SelfControlManager.ACTION_TYPE_SET_SEARCH_ENGINE_MODE);
      return POLICY_ACTION_NOOP;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_SEARCH_ENGINE_MODE, "");

    // Tightening: higher mode (more restrictive: Unrestricted < Block Alternatives < Strict Allowlist)
    if ((newMode > currentMode && instantAllowed) || delayMin == 0) {
      SearchEngineCatalog.setSearchEngineModeDirect(activity, newMode);
      if (confirmWithDialog) {
        Toast.makeText(
                activity, "Search engine policy updated immediately.", Toast.LENGTH_SHORT)
            .show();
      }
      refreshAllUi();
      if (openPickerIfStrict && newMode == SearchEngineCatalog.MODE_STRICT_ALLOWLIST) {
        showAllowedSearchEnginesPicker();
      }
      return POLICY_ACTION_APPLIED;
    }
    String modeName =
        newMode == SearchEngineCatalog.MODE_UNRESTRICTED
            ? "Unrestricted"
            : (newMode == SearchEngineCatalog.MODE_BLOCK_ALTERNATIVES
                ? "Block Alternative Engines"
                : "Strict Allowlist");
    if (confirmWithDialog) {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_SEARCH_ENGINE_MODE,
          "",
          String.valueOf(newMode),
          "Change Search Engine Mode to " + modeName);
    } else {
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_SEARCH_ENGINE_MODE,
          SelfControlManager.ACTION_TYPE_SET_SEARCH_ENGINE_MODE,
          "",
          String.valueOf(newMode),
          "Change Search Engine Mode to " + modeName);
    }
    return POLICY_ACTION_QUEUED;
  }

  private void showAllowedSearchEnginesPicker() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SearchEngineCatalog.MajorEngine[] engines = SearchEngineCatalog.MAJOR_ENGINES;
    Set<String> currentlyAllowed = SearchEngineCatalog.getAllowedMajorEngineIds(activity);
    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (SearchEngineCatalog.MajorEngine engine : engines) {
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              engine.displayName, engine.domains[0], currentlyAllowed.contains(engine.id)));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        "Approved Search Engines",
        "Check which major search engines remain allowed when Strict Allowlist is active:",
        false,
        entries,
        "Save",
        null,
        null,
        checkedStates -> {
          Set<String> newAllowed = new HashSet<>();
          for (int i = 0; i < engines.length; i++) {
            if (checkedStates[i]) {
              newAllowed.add(engines[i].id);
            }
          }
          handleAllowedSearchEnginesChange(newAllowed);
        });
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
    return SelfControlDialogUi.createSwitchCard(
        activity,
        title,
        subtitle,
        initialChecked,
        (sw, isChecked) -> {
          sw.setChecked(isChecked);
          if (listener != null) {
            listener.onCheckedChanged(sw, isChecked);
          }
        });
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
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "🌐 Cascade Block vs Direct-Only Sites",
            "• Cascade Block (Recommended): Blocks the site itself AND any other page that embeds, loads, or links to it (best for adult & proxy hosts).\n"
                + "• Direct-Only Sites: Blocks visiting that address directly without triggering on links inside other pages.\n"
                + "• Subpage: reddit.com/r/shorts • Exact host: .example.com • Allowlist-Only Web: enter * in Direct-Only."));

    final boolean[] asKeywordsState = {
      SelfControlManager.isUrlBlocklistAsKeywordsEnabled(activity)
    };
    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Also Block Long Site Names (5+ Letters) Everywhere",
            "ON: Distinct site names like 'reddit' or 'onlyfans' are also blocked across apps and searches (short words like 'box' are ignored).\nOFF: Only blocks the website links themselves.",
            asKeywordsState[0],
            (btn, isChecked) -> {
              btn.setChecked(isChecked);
              asKeywordsState[0] = isChecked;
            }));

    TextView cascadeLabel = new TextView(activity);
    cascadeLabel.setText("Cascade Block Sites (Recommended)");
    cascadeLabel.setTextSize(14f);
    cascadeLabel.setTypeface(null, android.graphics.Typeface.BOLD);
    cascadeLabel.setPadding(0, 12, 0, 4);
    sc.body.addView(cascadeLabel);

    final EditText cascadeInput =
        SelfControlDialogUi.createStyledInput(
            activity,
            "e.g. adultcdn.example, proxy.example (blocks site + any page loading/linking to it)",
            SelfControlManager.getCascadeBlockedSitesRaw(activity));
    cascadeInput.setMinLines(3);
    sc.body.addView(cascadeInput);

    TextView directLabel = new TextView(activity);
    directLabel.setText("Direct-Only Blocked Sites");
    directLabel.setTextSize(14f);
    directLabel.setTypeface(null, android.graphics.Typeface.BOLD);
    directLabel.setPadding(0, 12, 0, 4);
    sc.body.addView(directLabel);

    final EditText input =
        SelfControlDialogUi.createStyledInput(
            activity,
            "e.g. reddit.com/r/shorts, twitter.com, or * (block all except whitelist)",
            SelfControlManager.getBrowserUrlBlocklistRaw(activity));
    input.setMinLines(3);
    sc.body.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_browser_blocklist_title)
        .setView(sc.scrollView)
        .setPositiveButton(
            "Save & Apply",
            (dialog, which) -> {
              boolean prevKw = SelfControlManager.isUrlBlocklistAsKeywordsEnabled(activity);
              if (asKeywordsState[0] != prevKw) {
                requestUpdateUrlBlocklistAsKeywords(asKeywordsState[0]);
              }
              requestUpdateCustomWebsiteLists(
                  input.getText().toString(), cascadeInput.getText().toString());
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

  private static String sanitizeWebsiteListRaw(
      String raw, Set<String> lowerOut, boolean moveWildcardToDirect, List<String> wildcardOut) {
    StringBuilder sanitized = new StringBuilder();
    if (raw == null) {
      return "";
    }
    for (String part : raw.split("[,\\n\\r]+")) {
      String trimmed = part.trim();
      if (!trimmed.isEmpty() && !trimmed.startsWith("#") && !trimmed.startsWith("//")) {
        String lowerPart = trimmed.toLowerCase(Locale.ROOT);
        if (lowerPart.startsWith("https://")) {
          trimmed = trimmed.substring(8);
        } else if (lowerPart.startsWith("http://")) {
          trimmed = trimmed.substring(7);
        }
        if (trimmed.endsWith("/") && !trimmed.contains("/*")) {
          trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (!trimmed.isEmpty()) {
          if (moveWildcardToDirect && "*".equals(trimmed)) {
            if (wildcardOut != null) {
              wildcardOut.add("*");
            }
            continue;
          }
          String normLower = trimmed.toLowerCase(Locale.ROOT);
          if (lowerOut.add(normLower)) {
            if (sanitized.length() > 0) {
              sanitized.append("\n");
            }
            sanitized.append(trimmed);
          }
        }
      }
    }
    return sanitized.toString();
  }

  private static Set<String> lowerSetFromList(List<String> list) {
    Set<String> out = new HashSet<>();
    if (list != null) {
      for (String item : list) {
        if (item != null) {
          String lower = item.trim().toLowerCase(Locale.ROOT);
          if (!lower.isEmpty()) {
            out.add(lower);
          }
        }
      }
    }
    return out;
  }

  private void requestUpdateUrlBlocklist(String newRaw) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    requestUpdateCustomWebsiteLists(newRaw, SelfControlManager.getCascadeBlockedSitesRaw(activity));
  }

  private void requestUpdateCascadeBlockedSites(String newCascadeRaw) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    requestUpdateCustomWebsiteLists(
        SelfControlManager.getBrowserUrlBlocklistRaw(activity), newCascadeRaw);
  }

  private void requestUpdateCustomWebsiteLists(String newDirectRaw, String newCascadeRaw) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    Set<String> currentDirectLower =
        lowerSetFromList(SelfControlManager.getBrowserUrlBlocklist(activity));
    Set<String> currentCascadeLower =
        lowerSetFromList(SelfControlManager.getCascadeBlockedSites(activity));

    Set<String> newCascadeLower = new HashSet<>();
    List<String> rescuedWildcards = new ArrayList<>();
    String cleanCascadeRaw =
        sanitizeWebsiteListRaw(newCascadeRaw, newCascadeLower, true, rescuedWildcards);

    String directWithWildcards = newDirectRaw != null ? newDirectRaw : "";
    if (!rescuedWildcards.isEmpty()) {
      directWithWildcards =
          TextUtils.isEmpty(directWithWildcards) ? "*" : (directWithWildcards + "\n*");
    }
    Set<String> parsedDirectLower = new HashSet<>();
    String rawDirectClean =
        sanitizeWebsiteListRaw(directWithWildcards, parsedDirectLower, false, null);

    // Keep Direct-Only and Cascade cleanly partitioned without duplicates.
    Set<String> newDirectLower = new HashSet<>();
    StringBuilder directDedupSb = new StringBuilder();
    if (!TextUtils.isEmpty(rawDirectClean)) {
      for (String entry : rawDirectClean.split("\\n+")) {
        String trimmed = entry.trim();
        if (!trimmed.isEmpty()) {
          String lower = trimmed.toLowerCase(Locale.ROOT);
          if (!newCascadeLower.contains(lower) && newDirectLower.add(lower)) {
            if (directDedupSb.length() > 0) {
              directDedupSb.append("\n");
            }
            directDedupSb.append(trimmed);
          }
        }
      }
    }
    String cleanDirectRaw = directDedupSb.toString();

    boolean directChanged = !newDirectLower.equals(currentDirectLower);
    boolean cascadeChanged = !newCascadeLower.equals(currentCascadeLower);
    if (!directChanged && !cascadeChanged) {
      return;
    }

    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);

    if (cascadeChanged) {
      boolean cascadeTightening =
          SelfControlManager.isCascadeBlockedSitesTightening(currentCascadeLower, newCascadeLower);
      int cascadeDelayMin =
          SelfControlManager.getEffectiveDelayMinutesForAction(
              activity, SelfControlManager.ACTION_TYPE_SET_CASCADE_BLOCKED_SITES, "");
      if ((cascadeTightening && instantAllowed) || cascadeDelayMin == 0) {
        SelfControlManager.setCascadeBlockedSitesDirect(activity, cleanCascadeRaw);
        Toast.makeText(activity, "Cascade-blocked websites updated", Toast.LENGTH_SHORT).show();
      } else {
        String cascadePrefix =
            cascadeTightening
                ? "Cascade-Block Websites"
                : (currentCascadeLower.containsAll(newCascadeLower)
                    ? "Remove Cascade-Blocked Websites"
                    : "Update Cascade-Blocked Websites");
        String pendingTitle =
            SelfControlManager.buildDescriptivePendingTitle(
                getString(R.string.self_control_pending_cascade_blocklist),
                cascadePrefix,
                currentCascadeLower,
                newCascadeLower,
                null);
        confirmAndQueuePendingChange(
            SelfControlManager.ACTION_TYPE_SET_CASCADE_BLOCKED_SITES,
            "",
            cleanCascadeRaw,
            pendingTitle);
      }
    }

    if (directChanged) {
      boolean directTightening =
          SelfControlManager.isDirectUrlBlocklistTightening(
              currentDirectLower, newDirectLower, newCascadeLower);
      int directDelayMin =
          SelfControlManager.getEffectiveDelayMinutesForAction(
              activity, SelfControlManager.ACTION_TYPE_SET_URL_BLOCKLIST, "");
      if ((directTightening && instantAllowed) || directDelayMin == 0) {
        SelfControlManager.setBrowserUrlBlocklistDirect(activity, cleanDirectRaw);
        Toast.makeText(activity, "Browser & WebView URL blocklist updated", Toast.LENGTH_SHORT)
            .show();
      } else {
        String urlPrefix =
            newDirectLower.containsAll(currentDirectLower)
                ? "Block Websites"
                : (currentDirectLower.containsAll(newDirectLower)
                    ? "Unblock Websites"
                    : "Update URL Blocklist");
        String pendingTitle =
            SelfControlManager.buildDescriptivePendingTitle(
                getString(R.string.self_control_pending_url_blocklist),
                urlPrefix,
                currentDirectLower,
                newDirectLower,
                null);
        confirmAndQueuePendingChange(
            SelfControlManager.ACTION_TYPE_SET_URL_BLOCKLIST, "", cleanDirectRaw, pendingTitle);
      }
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
                + "• Enterprise Extension Enforcement (uBlock Origin & custom extensions)\n\n"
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
    "CleanBrowsing Family (Safest & Best — Adult + SafeSearch + YT Moderate)",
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
    "https://family.adguard-dns.com/dns-query",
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

    TextView providerTip = new TextView(activity);
    providerTip.setTextSize(12f);
    providerTip.setTextColor(0xFF37474F);
    providerTip.setPadding(0, (int) (8 * density), 0, 0);
    providerTip.setText(
        "🛡️ CleanBrowsing Family remains the safest & strongest choice overall (blocks adult/proxy sites, enforces OS-wide SafeSearch, and applies Moderate YouTube).\n\n"
            + "💡 Need Unrestricted YouTube (comments / tutorials)? CleanBrowsing Adult is a good tradeoff: it still blocks adult domains while keeping YouTube normal. Pair it with CoreDPC's Keyword & Content Blocker, Force SafeSearch, and Search Engine Access Control to maintain strong search & browser filtering.");
    providerSection.addView(providerTip);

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

    final AlertDialog[] dnsDlgRef = new AlertDialog[1];
    root.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "✈️ Public Wi-Fi / Captive Portal Sign-in Assist…",
            "Learn how DNS filters interact with hotel & airport sign-in portals.",
            false,
            () -> {
              if (dnsDlgRef[0] != null) dnsDlgRef[0].dismiss();
              showCaptivePortalAssistInfoDialog();
            }));

    final AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle("Unified DNS Filtering (DoT & DoH)")
            .setView(scroll)
            .setPositiveButton(
                "Apply DNS Policy",
                (d, w) -> {
                  if (!isHostAlive(activity)) {
                    return;
                  }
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
                    if (pos < 0
                        || pos >= DNS_PROVIDER_DOT_HOSTS.length
                        || pos >= DNS_PROVIDER_DOH_TEMPLATES.length) {
                      Toast.makeText(
                              activity,
                              "Please select a valid DNS provider.",
                              Toast.LENGTH_SHORT)
                          .show();
                      return;
                    }
                    if (pos == 6) {
                      targetDotHost = dotInput.getText().toString().trim();
                      if (TextUtils.isEmpty(targetDotHost)) {
                        Toast.makeText(
                                activity,
                                "Please enter a System DoT hostname for Custom DNS.",
                                Toast.LENGTH_SHORT)
                            .show();
                        return;
                      }
                      targetDohTemplate = dohInput.getText().toString().trim();
                      targetDohMode = TextUtils.isEmpty(targetDohTemplate) ? "off" : "secure";
                    } else {
                      targetDotHost = DNS_PROVIDER_DOT_HOSTS[pos];
                      targetDohTemplate = DNS_PROVIDER_DOH_TEMPLATES[pos];
                      targetDohMode = "secure";
                    }
                  }

                  if (Util.SDK_INT >= VERSION_CODES.Q) {
                    requestSetPrivateDnsHost(
                        targetDotHost,
                        () -> requestSetBrowserDoh(targetDohMode, targetDohTemplate));
                  } else {
                    requestSetBrowserDoh(targetDohMode, targetDohTemplate);
                  }
                })
            .setNegativeButton(android.R.string.cancel, null)
            .create();
    dnsDlgRef[0] = dialog;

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
    applyOrQueueBrowserDoh(mode, template, true);
  }

  private int applyOrQueueBrowserDoh(String mode, String template, boolean showToast) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return POLICY_ACTION_NOOP;
    }
    String normalizedMode = TextUtils.isEmpty(mode) ? "off" : mode;
    String normalizedTemplate = template != null ? template : "";
    String currentMode = SelfControlManager.getBrowserDohMode(activity);
    String currentTemplate = SelfControlManager.getBrowserDohTemplate(activity);
    boolean bothOff =
        "off".equalsIgnoreCase(currentMode) && "off".equalsIgnoreCase(normalizedMode);
    if (bothOff
        || (currentMode.equalsIgnoreCase(normalizedMode)
            && TextUtils.equals(currentTemplate, normalizedTemplate))) {
      SelfControlManager.removePendingChange(
          activity, SelfControlManager.ACTION_TYPE_SET_BROWSER_DOH);
      refreshAllUi();
      return POLICY_ACTION_NOOP;
    }

    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BROWSER_DOH, "");
    boolean wasOff = "off".equalsIgnoreCase(currentMode) || TextUtils.isEmpty(currentTemplate);
    boolean isTightening =
        wasOff
            && !"off".equalsIgnoreCase(normalizedMode)
            && !TextUtils.isEmpty(normalizedTemplate);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBrowserDohDirect(activity, normalizedMode, normalizedTemplate);
      if (showToast) {
        Toast.makeText(activity, "Chromium DNS-over-HTTPS updated", Toast.LENGTH_SHORT).show();
      }
      refreshAllUi();
      return POLICY_ACTION_APPLIED;
    }
    try {
      JSONObject obj = new JSONObject();
      obj.put("mode", normalizedMode);
      obj.put("template", normalizedTemplate);
      String title = "Update / Change Chromium DNS-over-HTTPS";
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_BROWSER_DOH,
          SelfControlManager.ACTION_TYPE_SET_BROWSER_DOH,
          "",
          obj.toString(),
          title);
      if (showToast) {
        Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
            .show();
      }
      refreshAllUi();
      return POLICY_ACTION_QUEUED;
    } catch (JSONException e) {
      Log.w(TAG, "Failed serializing DoH config", e);
      return POLICY_ACTION_NOOP;
    }
  }

  private static final String EXT_ID_COREVETO = BrowserExtensionHelper.EXT_ID_COREVETO_EDGE;
  private static final String EXT_ID_UBLOCK = BrowserExtensionHelper.EXT_ID_UBLOCK_EDGE;
  private static final String EXT_ID_UBLOCK_LITE = BrowserExtensionHelper.EXT_ID_UBLOCK_LITE_EDGE;
  private static final String EXT_ID_PLUCKY = BrowserExtensionHelper.EXT_ID_PLUCKY_EDGE;
  private static final String EXT_ID_BLOCKSI = BrowserExtensionHelper.EXT_ID_BLOCKSI_CHROME;
  private static final String EXT_ID_ADGUARD = BrowserExtensionHelper.EXT_ID_ADGUARD_EDGE;
  private static final String EXT_ID_BLOCKSITE = BrowserExtensionHelper.EXT_ID_BLOCKSITE_CHROME;
  private static final String EXT_STORE_URL_EDGE = BrowserExtensionHelper.EXT_STORE_URL_EDGE;
  private static final String EXT_STORE_URL_CHROME = BrowserExtensionHelper.EXT_STORE_URL_CHROME;

  private void showBrowserExtensionsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] curatedNames = {
      "CoreVeto (Recommended)",
      "uBlock Origin",
      "uBlock Origin Lite",
      "AdGuard AdBlocker",
      "BlockSite",
      "Blocksi AI Web Filter",
      "Plucky Lite (Legacy)"
    };
    String[] curatedSubs = {
      "Official Blocker Lab companion: distraction removal, per-site media rules, element hiding & Keyword Guard",
      "Ultra-fast ad, script & cosmetic distraction blocker",
      "Manifest V3 lightweight ad & distraction blocker",
      "Ad & sensitive content filter",
      "Website & keyword blocker (via Chrome Web Store)",
      "Real-time AI web & YouTube filter (via Chrome Web Store)",
      "Strict image/multimedia accountability filter (Optional)"
    };

    String currentRaw = SelfControlManager.getCustomBrowserExtensionsRaw(activity);
    boolean coreVetoActive = currentRaw.contains(EXT_ID_COREVETO);
    boolean ublockActive = currentRaw.contains(EXT_ID_UBLOCK);
    boolean ublockLiteActive = currentRaw.contains(EXT_ID_UBLOCK_LITE);
    boolean adguardActive = currentRaw.contains(EXT_ID_ADGUARD);
    boolean blocksiteActive = currentRaw.contains(EXT_ID_BLOCKSITE);
    boolean blocksiActive = currentRaw.contains(EXT_ID_BLOCKSI);
    boolean pluckyActive =
        SelfControlManager.isEdgePluckyEnforced(activity)
            || currentRaw.contains(EXT_ID_PLUCKY);

    boolean[] initialChecked = {
      coreVetoActive,
      ublockActive,
      ublockLiteActive,
      adguardActive,
      blocksiteActive,
      blocksiActive,
      pluckyActive
    };
    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (int i = 0; i < curatedNames.length; i++) {
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              curatedNames[i], curatedSubs[i], initialChecked[i]));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        getString(R.string.self_control_browser_extensions_title),
        "Force-install curated extensions into Microsoft Edge (CoreVeto & uBlock Origin / Lite recommended):",
        false,
        entries,
        "Save & Apply",
        "➕ Custom Extensions…",
        this::showCustomExtensionsManagerDialog,
        checked -> {
          if (!isHostAlive(activity)) {
            return;
          }
          List<String> newExts = new ArrayList<>();
          for (String line : SelfControlManager.getCustomBrowserExtensions(activity)) {
            if (!BrowserExtensionHelper.isCuratedExtensionEntry(line)) {
              newExts.add(line);
            }
          }

          if (checked[0]) {
            newExts.add(EXT_ID_COREVETO + ";" + EXT_STORE_URL_EDGE);
          }
          if (checked[1]) {
            newExts.add(EXT_ID_UBLOCK + ";" + EXT_STORE_URL_EDGE);
          }
          if (checked[2]) {
            newExts.add(EXT_ID_UBLOCK_LITE + ";" + EXT_STORE_URL_EDGE);
          }
          if (checked[3]) {
            newExts.add(EXT_ID_ADGUARD + ";" + EXT_STORE_URL_EDGE);
          }
          if (checked[4]) {
            newExts.add(EXT_ID_BLOCKSITE + ";" + EXT_STORE_URL_CHROME);
          }
          if (checked[5]) {
            newExts.add(EXT_ID_BLOCKSI + ";" + EXT_STORE_URL_CHROME);
          }
          boolean wasPlucky = SelfControlManager.isEdgePluckyEnforced(activity);
          if (checked[6]) {
            newExts.add(EXT_ID_PLUCKY + ";" + EXT_STORE_URL_EDGE);
          }

          final String newRaw = TextUtils.join("\n", newExts);
          if (checked[6] != wasPlucky) {
            handleBrowserPolicyToggle(
                SelfControlManager.getEdgePluckyKey(),
                "Force Plucky Lite Extension (Edge)",
                checked[6],
                () -> requestUpdateCustomExtensions(newRaw));
          } else {
            requestUpdateCustomExtensions(newRaw);
          }
        });
  }

  private void showCustomExtensionsManagerDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Custom Forced Extensions (Smart Add)",
            "Paste a Chrome Web Store link, Microsoft Edge Add-ons link, preset name, 32-character ID, or id;url. Known Chrome Store extensions automatically map to their Microsoft Edge Add-ons ID."));

    final AlertDialog[] dlgRef = new AlertDialog[1];
    List<String> currentList = SelfControlManager.getCustomBrowserExtensions(activity);
    if (currentList.isEmpty()) {
      sc.body.addView(
          SelfControlDialogUi.createWarnBanner(
              activity,
              "No Custom Extensions Added",
              "Paste a Store URL, preset name, or Extension ID below and tap '+ Add Extension' to enforce it inside Microsoft Edge."));
    } else {
      for (String entry : currentList) {
        String[] parts = entry.split(";", 2);
        String extId = parts[0].trim();
        String storeUrl = parts.length > 1 ? parts[1].trim() : EXT_STORE_URL_EDGE;
        String storeName =
            storeUrl.contains("clients2.google.com") ? "Chrome Web Store" : "Microsoft Edge Store";
        String label = BrowserExtensionHelper.displayLabelForEntry(entry);
        String rowTitle = label != null ? ("🧩 " + label + " (" + extId + ")") : ("🧩 " + extId);
        sc.body.addView(
            SelfControlDialogUi.createActionCard(
                activity,
                rowTitle,
                "Source: " + storeName + " (" + storeUrl + ") — Tap to remove",
                false,
                () -> {
                  List<String> updated = new ArrayList<>(currentList);
                  updated.remove(entry);
                  if (dlgRef[0] != null) dlgRef[0].dismiss();
                  requestUpdateCustomExtensions(TextUtils.join("\n", updated));
                  if (isHostAlive(activity)
                      && SelfControlManager.getEffectiveDelayMinutesForAction(
                              activity,
                              SelfControlManager.ACTION_TYPE_SET_BROWSER_EXTENSIONS,
                              "")
                          == 0) {
                    showCustomExtensionsManagerDialog();
                  }
                }));
      }
    }

    final EditText idInput =
        SelfControlDialogUi.createStyledInput(
            activity, "Store URL, preset name, or 32-char ID", "");
    idInput.setSingleLine(true);
    sc.body.addView(idInput);

    final EditText urlInput =
        SelfControlDialogUi.createStyledInput(activity, "Store Update URL (fallback)", EXT_STORE_URL_EDGE);
    urlInput.setSingleLine(true);
    sc.body.addView(urlInput);

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "➕ Add Extension to Edge Force-List",
            "Auto-detects Store URLs and known Edge IDs, then pushes policy to Edge.",
            false,
            () -> {
              BrowserExtensionHelper.ParsedExtension parsed =
                  BrowserExtensionHelper.parseForEdge(
                      idInput.getText().toString(), urlInput.getText().toString().trim());
              if (parsed == null) {
                Toast.makeText(
                        activity,
                        "Paste a Chrome/Edge Store URL, valid 32-character Extension ID, or id;url",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              List<String> updated = new ArrayList<>();
              for (String existing : currentList) {
                String existingId = BrowserExtensionHelper.extractExtensionIdLower(existing);
                if (!parsed.extensionId.equals(existingId)) {
                  updated.add(existing);
                }
              }
              updated.add(parsed.forceListEntry);
              if (parsed.mappedFromPreset && parsed.displayName != null) {
                Toast.makeText(
                        activity,
                        "Added " + parsed.displayName + " (auto-mapped for Edge)",
                        Toast.LENGTH_SHORT)
                    .show();
              }
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              requestUpdateCustomExtensions(TextUtils.join("\n", updated));
              showCustomExtensionsManagerDialog();
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "Quick-Fill Store URL: Edge vs Chrome Store",
            "Tap to toggle Update URL between Microsoft Edge Add-ons and Chrome Web Store.",
            false,
            () -> {
              String cur = urlInput.getText().toString().trim();
              boolean isChrome = cur.contains("clients2.google.com");
              urlInput.setText(isChrome ? EXT_STORE_URL_EDGE : EXT_STORE_URL_CHROME);
              Toast.makeText(
                      activity,
                      isChrome ? "Set to Microsoft Edge Store URL" : "Set to Chrome Web Store URL",
                      Toast.LENGTH_SHORT)
                  .show();
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🧩 Custom Forced Edge Extensions")
            .setView(sc.scrollView)
            .setPositiveButton("Done", (d, w) -> showBrowserExtensionsDialog())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void requestUpdateCustomExtensions(String newRaw) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    String currentRaw = SelfControlManager.getCustomBrowserExtensionsRaw(activity);
    if (SelfControlManager.parseExtensionLineSet(currentRaw)
        .equals(SelfControlManager.parseExtensionLineSet(newRaw))) {
      SelfControlManager.removePendingChange(
          activity, SelfControlManager.ACTION_TYPE_SET_BROWSER_EXTENSIONS);
      refreshAllUi();
      return;
    }
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BROWSER_EXTENSIONS, "");
    boolean isLoosening = SelfControlManager.areExtensionListsLoosened(currentRaw, newRaw);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);

    if ((!isLoosening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setCustomBrowserExtensionsDirect(activity, newRaw);
      Toast.makeText(activity, "Edge extensions policy updated", Toast.LENGTH_SHORT).show();
      refreshAllUi();
    } else {
      String title =
          isLoosening
              ? "Update / Remove Enforced Edge Extensions"
              : "Add Enforced Edge Extensions";
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_BROWSER_EXTENSIONS,
          SelfControlManager.ACTION_TYPE_SET_BROWSER_EXTENSIONS,
          "",
          newRaw != null ? newRaw.trim() : "",
          title);
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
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
    applyOrQueuePrivateDnsHost(newHost, true, null);
  }

  @TargetApi(VERSION_CODES.Q)
  private void requestSetPrivateDnsHost(String newHost, Runnable onConfirmed) {
    applyOrQueuePrivateDnsHost(newHost, true, onConfirmed);
  }

  @TargetApi(VERSION_CODES.Q)
  private int applyOrQueuePrivateDnsHost(
      String newHost, boolean confirmWithDialog, Runnable onConfirmed) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return POLICY_ACTION_NOOP;
    }
    String currentHost = SelfControlManager.getLockedPrivateDnsHost(activity);
    if (TextUtils.equals(currentHost, newHost)) {
      SelfControlManager.removePendingChange(
          activity, SelfControlManager.ACTION_TYPE_SET_PRIVATE_DNS);
      refreshAllUi();
      if (onConfirmed != null) {
        onConfirmed.run();
      }
      return POLICY_ACTION_NOOP;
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

    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_PRIVATE_DNS, "");

    if ((isTightening && instantAllowed) || delayMin == 0) {
      if (SelfControlManager.setLockedPrivateDnsHostDirect(activity, newHost)) {
        if (confirmWithDialog) {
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
          Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
        }
      } else if (confirmWithDialog) {
        Toast.makeText(activity, "Could not set Private DNS host", Toast.LENGTH_LONG).show();
      }
      refreshAllUi();
      if (onConfirmed != null) {
        onConfirmed.run();
      }
      return POLICY_ACTION_APPLIED;
    }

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
    String title = getString(R.string.self_control_pending_dns_title, label);
    if (confirmWithDialog) {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_PRIVATE_DNS, "", newHost, title, onConfirmed);
    } else {
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_PRIVATE_DNS,
          SelfControlManager.ACTION_TYPE_SET_PRIVATE_DNS,
          "",
          newHost,
          title);
      if (onConfirmed != null) {
        onConfirmed.run();
      }
    }
    return POLICY_ACTION_QUEUED;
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
                + "🛡️ Note: CoreDPC's Smart Settings Accessibility Shield already actively blocks Xiaomi's Private DNS menu to prevent manual bypass.")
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
    int dnsTier = getDnsFilteringTier(SelfControlManager.getLockedPrivateDnsHost(activity));
    boolean familyDnsEnforcesYt = (dnsTier == 5);
    String offNote = "";
    if (familyDnsEnforcesYt) {
      offNote = "; ⚠️ Current Family DNS still forces Moderate";
    } else if (dnsTier == 3) {
      offNote = "; Note: Custom DNS rules may still apply";
    }
    String[] options = {
      "Off (Standard YouTube — Comments & all videos visible" + offNote + ")",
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
    StringBuilder infoText = new StringBuilder();
    if (familyDnsEnforcesYt) {
      infoText.append(
          "⚠️ DNS Override Notice: Your active Family DNS (CleanBrowsing Family / AdGuard Family) enforces YouTube Moderate at the network level, so setting this to Off alone won't unlock YouTube.\n\n");
    }
    infoText
        .append("ℹ️ What YouTube Restricted Mode Does:\n")
        .append(
            "• Both Moderate and Strict completely hide ALL video comments and live chat across YouTube.\n")
        .append(
            "• Moderate filters 18+ age-restricted and flagged mature videos (may occasionally hide some normal music, news, or gaming videos).\n")
        .append(
            "• Strict is Google's K-12 school filter and is notoriously over-aggressive — it blocks a huge percentage of completely safe coding tutorials, podcasts, tech reviews, and news. Most users should choose Moderate or Off.\n\n")
        .append("🛡️ CleanBrowsing Family vs. Unrestricted YouTube Tradeoff:\n")
        .append(
            "• CleanBrowsing Family remains the safest & strongest DNS filter overall (blocks adult/proxy sites, enforces OS-wide SafeSearch, and locks YouTube to Moderate).\n")
        .append(
            "• If you specifically need unrestricted YouTube, a good tradeoff is switching Unified DNS to CleanBrowsing Adult (adult block only, YouTube normal) and pairing it with CoreDPC's Built-in Keyword & Content Blocker, Force SafeSearch, and Search Engine Access Control.");
    info.setText(infoText.toString());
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
    boolean edgeCompanion = SelfControlManager.isEdgeCompanionProtected(activity);

    List<String> installedBrowsers = SelfControlManager.getInstalledBrowsers(activity);
    boolean edgeInstalled = installedBrowsers.contains("com.microsoft.emmx");

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "One Browser Strategy (Hides Bypass Browsers)",
            "Designate one filtered browser (Edge recommended for uBlock Origin) and hide all other browsers so links & Google app redirects cannot slip into Chrome or unmanaged browsers."));

    final AlertDialog[] dlgRef = new AlertDialog[1];

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🌐 Designated Default Browser: " + browserLabel,
            "Tap to select which browser handles links (" + currentBrowser + ").",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showDefaultBrowserSelectorDialog(installedBrowsers, currentBrowser);
            }));

    String lockBrowserSummary =
        "Forces HTTP/HTTPS links into your designated browser and blocks clearing default handlers."
            + (exclusiveMode
                ? "\n⚠️ Disabling while Exclusive Browser Mode is active will also turn off Exclusive Browser Mode and unhide other browsers."
                : "");
    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Lock Default Browser & Handlers",
            lockBrowserSummary,
            isLocked || exclusiveMode,
            (sw, newVal) -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              String browserKey = SelfControlManager.getLockDefaultBrowserKey();
              String browserTitle = getString(R.string.self_control_lock_browser_title);
              if (!newVal && exclusiveMode) {
                int delayMin =
                    SelfControlManager.getEffectiveDelayMinutesForAction(
                        activity, SelfControlManager.ACTION_TYPE_SET_BROWSER_POLICY, browserKey);
                if (delayMin == 0) {
                  new AlertDialog.Builder(activity)
                      .setTitle("Disable Default Browser Lock?")
                      .setMessage(
                          "Disabling Default Browser Lock will also turn off Exclusive Browser Mode and unhide all other browsers.\n\nProceed?")
                      .setPositiveButton(
                          "Disable Both",
                          (d, w) -> handleBrowserPolicyToggle(browserKey, browserTitle, false))
                      .setNegativeButton(android.R.string.cancel, (d, w) -> refreshAllUi())
                      .setOnCancelListener(d -> refreshAllUi())
                      .show();
                } else {
                  String title =
                      getString(R.string.self_control_pending_disable_restriction, browserTitle)
                          + " (also turns off Exclusive Browser Mode & unhides other browsers)";
                  applyOrQueueBrowserPolicy(browserKey, browserTitle, false, true, title, null);
                }
              } else {
                handleBrowserPolicyToggle(browserKey, browserTitle, newVal);
              }
            }));

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Exclusive Browser Mode (Hide All Other Browsers)",
            "Hides all other browsers (Chrome, Samsung Internet, Opera, etc.) from Launcher & Google app link redirects — only "
                + browserLabel
                + " remains usable.",
            exclusiveMode,
            (sw, newVal) -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleExclusiveBrowserModeToggle(newVal);
            }));

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Auto-Hide Unmanaged & Proxy Browsers",
            "Hides non-Chromium / proxy browsers that ignore Enterprise URLBlocklist & SafeSearch policies (e.g. Firefox, Tor, DuckDuckGo, Opera Mini).",
            unmanagedBlocked,
            (sw, newVal) -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleBlockUnmanagedBrowsersToggle(newVal);
            }));

    if (!exclusiveMode) {
      sc.body.addView(
          SelfControlDialogUi.createActionCard(
              activity,
              "🛡️ Allowed Unmanaged Browser Exceptions (" + allowedEx.size() + " whitelisted)",
              "Exempt specific non-Chromium browsers from hiding (only applies when Exclusive Browser Mode is OFF).",
              false,
              () -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                showAllowedUnmanagedBrowsersDialog();
              }));
    }

    int extCount = SelfControlManager.getEffectiveForcedEdgeExtensions(activity).size();
    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🧩 Enforced Microsoft Edge Extensions (" + extCount + " active)",
            "Force-install uBlock Origin & custom extensions inside Edge.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showBrowserExtensionsDialog();
            }));

    if (edgeInstalled || "com.microsoft.emmx".equals(currentBrowser) || extCount > 0) {
      sc.body.addView(
          SelfControlDialogUi.createSwitchCard(
              activity,
              "🛡️ Protect Edge Clear Data & Uninstall (Guardian Mode)",
              "Locks Clear Data / Storage / Uninstall on Microsoft Edge so enforced extension filters (uBlock Origin) cannot be wiped.",
              edgeCompanion,
              (sw, newVal) ->
                  handleEdgeCompanionToggle(
                      activity, dlgRef, newVal, () -> sw.setChecked(newVal))));
    }

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Lock Home Launcher (" + launcherLabel + ")",
            "Prevents switching to alternative home launchers.",
            lockLauncher,
            (sw, newVal) -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleLockLauncherToggle(newVal);
            }));

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Lock 'Default Apps' Screen in Android Settings",
            "Blocks opening the Default Apps configuration page inside Android Settings.",
            lockSettings,
            (sw, newVal) -> {
              boolean instant = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_LOCK_DEFAULT_APPS, "");
              if ((newVal && (instant || delayMin == 0)) || delayMin == 0) {
                SelfControlManager.setLockDefaultAppsSettingsDirect(activity, newVal);
                sw.setChecked(newVal);
                Toast.makeText(
                        activity,
                        newVal
                            ? "Default Apps locked in Android Settings"
                            : "Default Apps settings lockout disabled",
                        Toast.LENGTH_SHORT)
                    .show();
                refreshAllUi();
              } else {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                confirmAndQueuePendingChange(
                    SelfControlManager.ACTION_TYPE_SET_LOCK_DEFAULT_APPS,
                    "",
                    String.valueOf(newVal),
                    getString(R.string.self_control_pending_lock_default_apps));
              }
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("Default Browser, Launcher & App Locks")
            .setView(sc.scrollView)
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
    String[] titles = new String[installedBrowsers.size()];
    String[] subtitles = new String[installedBrowsers.size()];
    int selectedIndex = 0;
    for (int i = 0; i < installedBrowsers.size(); i++) {
      String pkg = installedBrowsers.get(i);
      String label = SelfControlManager.getAppLabel(activity, pkg);
      if ("com.microsoft.emmx".equals(pkg)) {
        label += " (Supports Extensions)";
      }
      titles[i] = label;
      subtitles[i] = pkg;
      if (pkg.equals(currentPkg)) {
        selectedIndex = i;
      }
    }

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        "Select Default Browser",
        "Choose which browser handles web links when locked:",
        titles,
        subtitles,
        selectedIndex,
        null,
        null,
        which -> {
          if (!isHostAlive(activity)) {
            return;
          }
          String chosenPkg = installedBrowsers.get(which);
          boolean isLocked = SelfControlManager.isLockDefaultBrowserEnabled(activity);
          int delayMin =
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  activity, SelfControlManager.ACTION_TYPE_SET_DEFAULT_BROWSER_PKG, chosenPkg);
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
        });
  }

  private void handleExclusiveBrowserModeToggle(boolean enable) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE, "");
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    if (enable) {
      String currentBrowser = SelfControlManager.getLockedDefaultBrowserPackage(activity);
      String browserLabel = SelfControlManager.getAppLabel(activity, currentBrowser);
      List<String> installedBrowsers = SelfControlManager.getInstalledBrowsers(activity);
      SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
      sc.body.addView(
          SelfControlDialogUi.createWarnBanner(
              activity,
              "Confirm Designated Browser First",
              "Exclusive Browser Mode keeps ONLY ONE browser active and HIDES all other browsers (Chrome, Samsung Internet, Opera, etc.) so Google link redirects cannot slip through.\n\n"
                  + "Currently selected browser: "
                  + browserLabel
                  + " ("
                  + currentBrowser
                  + ")"));
      new AlertDialog.Builder(activity)
          .setTitle("Enable Exclusive Browser Mode")
          .setView(sc.scrollView)
          .setPositiveButton(
              "Activate (" + browserLabel + ")",
              (d, w) -> {
                if (!isHostAlive(activity)) {
                  return;
                }
                int currentDelayMin =
                    SelfControlManager.getEffectiveDelayMinutesForAction(
                        activity, SelfControlManager.ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE, "");
                boolean instant = SelfControlManager.isInstantTighteningAllowed(activity);
                if (instant || currentDelayMin == 0) {
                  SelfControlManager.setExclusiveBrowserModeDirect(activity, true);
                  Toast.makeText(
                          activity,
                          "Exclusive Browser Mode active — all other browsers hidden",
                          Toast.LENGTH_SHORT)
                      .show();
                  refreshAllUi();
                } else {
                  confirmAndQueuePendingChange(
                      SelfControlManager.ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE,
                      "",
                      "true",
                      "Enable Exclusive Browser Mode");
                }
              })
          .setNeutralButton(
              "Choose Default Browser…",
              (d, w) -> showDefaultBrowserSelectorDialog(installedBrowsers, currentBrowser))
          .setNegativeButton(android.R.string.cancel, (d, w) -> refreshAllUi())
          .show();
    } else if (delayMin > 0) {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_EXCLUSIVE_BROWSER_MODE,
          "",
          "false",
          "Disable Exclusive Browser Mode");
    } else {
      SelfControlManager.setExclusiveBrowserModeDirect(activity, false);
      Toast.makeText(activity, "Exclusive Browser Mode off — hidden browsers restored", Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    }
  }

  private void handleLockLauncherToggle(boolean enable) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    boolean instant = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_LOCK_LAUNCHER, "");

    if ((enable && instant) || delayMin == 0) {
      SelfControlManager.setLockDefaultLauncherDirect(activity, enable);
      if (enable) {
        Toast.makeText(activity, "Home Launcher locked persistently", Toast.LENGTH_SHORT).show();
      }
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_LOCK_LAUNCHER,
          "",
          Boolean.toString(enable),
          enable ? "Lock Default Home Launcher" : "Unlock Default Home Launcher");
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

    String[] titles = {
      "Block All Third-Party VPNs (DISALLOW_CONFIG_VPN)",
      "Enforce Always-On VPN with Lockdown (" + alwaysLabel + ")",
      "Unlocked / Off (Allow standard VPN usage)"
    };
    String[] subtitles = {
      "Prevents any third-party VPN app from bypassing DNS or web filtering.",
      "Forces all traffic strictly through one approved Always-On VPN client.",
      "Standard Android VPN behavior — does not restrict VPN slot."
    };

    int selectedIndex = 2;
    if (SelfControlManager.VPN_GUARD_MODE_BLOCK_ALL.equals(currentMode)) {
      selectedIndex = 0;
    } else if (SelfControlManager.VPN_GUARD_MODE_ALWAYS_ON.equals(currentMode)) {
      selectedIndex = 1;
    }

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        getString(R.string.self_control_vpn_guard_title),
        "Protect against DNS-bypassing VPN apps or lock one trusted VPN Always-On:",
        titles,
        subtitles,
        selectedIndex,
        null,
        null,
        which -> {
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
        });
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
    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();
    for (String p : pkgList) {
      items.add(
          new SelfControlDialogUi.ActionItem(
              SelfControlManager.getAppLabel(activity, p),
              p,
              false,
              () -> {
                SelfControlManager.requestSetVpnGuard(
                    activity, SelfControlManager.VPN_GUARD_MODE_ALWAYS_ON, p);
                refreshAllUi();
              }));
    }
    SelfControlDialogUi.showSearchableActionListDialog(
        activity,
        "Select VPN App to Lock Always-On",
        "Choose which VPN service gets exclusive Always-On lockdown:",
        false,
        items,
        getString(android.R.string.cancel),
        null,
        null);
  }

  @TargetApi(VERSION_CODES.N)
  private void suspendPackageImmediate(String packageName) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    String[] failed = mDpm.setPackagesSuspended(mAdminComponent, new String[] {packageName}, true);
    if (failed != null && failed.length == 0) {
      SelfControlManager.setPackageManuallySuspended(activity, packageName, true);
      SelfControlManager.removePackageFromApproved(activity, packageName);
      SelfControlManager.removePendingChange(
          activity, SelfControlManager.ACTION_TYPE_UNSUSPEND_APP + ":" + packageName);
      Toast.makeText(
              activity, getString(R.string.suspend_apps_success, packageName), Toast.LENGTH_SHORT)
          .show();
    } else {
      Toast.makeText(
              activity, getString(R.string.suspend_apps_failure, packageName), Toast.LENGTH_LONG)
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

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        "Select Unsuspend Duration for " + label,
        "Choose how long this app stays unlocked before auto re-suspending:",
        leaseOptions,
        null,
        defaultSelection,
        null,
        null,
        which -> {
          if (which == leaseOptions.length - 1) {
            showCustomUnsuspendDurationDialog(packageName, label);
          } else {
            int chosenMinutes = leaseMinutes[which];
            applyOrQueueUnsuspend(packageName, label, chosenMinutes);
          }
        });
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
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_UNSUSPEND_APP, packageName);
    if (delayMin == 0) {
      if (Util.SDK_INT >= VERSION_CODES.N) {
        String outcome =
            SelfControlManager.tryExplicitUnsuspendPackage(activity, packageName, chosenMinutes);
        if ("".equals(outcome)) {
          String durationDesc =
              chosenMinutes > 0 ? (" for " + chosenMinutes + " minutes") : "";
          Toast.makeText(
                  activity,
                  "Unsuspended " + label + durationDesc,
                  Toast.LENGTH_SHORT)
              .show();
        } else if (outcome != null) {
          Toast.makeText(
                  activity,
                  "Manual suspension cleared for "
                      + label
                      + ", still locked by: "
                      + outcome,
                  Toast.LENGTH_LONG)
              .show();
        } else {
          Toast.makeText(
                  activity,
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
          activity,
          id,
          SelfControlManager.ACTION_TYPE_UNSUSPEND_APP,
          packageName,
          String.valueOf(chosenMinutes),
          title);
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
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
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    SelfControlManager.markSelfInitiatedPackageChange(packageName);
    if (mDpm.setApplicationHidden(mAdminComponent, packageName, true)) {
      SelfControlManager.removePackageFromApproved(activity, packageName);
      SelfControlManager.removePendingChange(
          activity, SelfControlManager.ACTION_TYPE_UNHIDE_APP + ":" + packageName);
      Toast.makeText(
              activity, getString(R.string.hide_apps_success, packageName), Toast.LENGTH_SHORT)
          .show();
    } else {
      Toast.makeText(activity, getString(R.string.hide_apps_failure, packageName), Toast.LENGTH_LONG)
          .show();
    }
    refreshAllUi();
  }

  private void requestUnhidePackage(String packageName) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    String label = SelfControlManager.getAppLabel(activity, packageName);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_UNHIDE_APP, packageName);
    if (delayMin == 0) {
      SelfControlManager.markSelfInitiatedPackageChange(packageName);
      if (mDpm.setApplicationHidden(mAdminComponent, packageName, false)) {
        SelfControlManager.markPackageApproved(activity, packageName);
        Toast.makeText(
                activity, getString(R.string.unhide_apps_success, packageName), Toast.LENGTH_SHORT)
            .show();
      }
    } else {
      String id = SelfControlManager.ACTION_TYPE_UNHIDE_APP + ":" + packageName;
      String title = getString(R.string.self_control_pending_unhide_title, label);
      SelfControlManager.queuePendingChange(
          activity, id, SelfControlManager.ACTION_TYPE_UNHIDE_APP, packageName, "false", title);
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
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
    applyOrQueueUserRestriction(restrictionKey, restrictionTitle, enable, true);
  }

  private int applyOrQueueUserRestriction(
      String restrictionKey,
      String restrictionTitle,
      boolean enable,
      boolean confirmWithDialog) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return POLICY_ACTION_NOOP;
    }
    if (SelfControlManager.isDeviceOwnerOnlyRestriction(restrictionKey)
        && !Util.isDeviceOwner(activity)) {
      if (!enable && UserManager.DISALLOW_SAFE_BOOT.equals(restrictionKey)) {
        handleAccessibilitySafeModeGuardToggle(false);
        return POLICY_ACTION_NOOP;
      }
      if (!enable && UserManager.DISALLOW_FACTORY_RESET.equals(restrictionKey)) {
        handleAccessibilityFactoryResetGuardToggle(false);
        return POLICY_ACTION_NOOP;
      }
      if (enable) {
        refreshAllUi();
        if (confirmWithDialog) {
          showDeviceOwnerRequiredRestrictionDialog(activity, restrictionKey, restrictionTitle);
        }
        return POLICY_ACTION_NOOP;
      }
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMinutes =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION, restrictionKey);
    String pendingId = SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION + ":" + restrictionKey;

    if ((enable && instantAllowed) || delayMinutes == 0) {
      boolean ok =
          SelfControlManager.applyUserRestrictionSafe(activity, restrictionKey, enable);
      SelfControlManager.removePendingChange(activity, pendingId);
      if (!ok && enable && confirmWithDialog) {
        Toast.makeText(
                activity,
                "This OS lock could not be applied under your current authority mode.",
                Toast.LENGTH_LONG)
            .show();
      }
      refreshAllUi();
      return ok ? POLICY_ACTION_APPLIED : POLICY_ACTION_NOOP;
    }
    String actionLabel =
        enable
            ? getString(R.string.self_control_pending_enable_restriction, restrictionTitle)
            : getString(R.string.self_control_pending_disable_restriction, restrictionTitle);
    if (confirmWithDialog) {
      confirmAndQueuePendingChange(
          pendingId,
          SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION,
          restrictionKey,
          String.valueOf(enable),
          actionLabel);
      refreshAllUi();
    } else {
      SelfControlManager.queuePendingChange(
          activity,
          pendingId,
          SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION,
          restrictionKey,
          String.valueOf(enable),
          actionLabel);
    }
    return POLICY_ACTION_QUEUED;
  }

  private void showDeviceOwnerRequiredRestrictionDialog(
      Activity activity, String restrictionKey, String restrictionTitle) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean isSafeBoot = UserManager.DISALLOW_SAFE_BOOT.equals(restrictionKey);
    boolean isFactoryReset = UserManager.DISALLOW_FACTORY_RESET.equals(restrictionKey);
    StringBuilder msg = new StringBuilder();
    msg.append("'")
        .append(restrictionTitle)
        .append("' is an OS-level Device Owner restriction. Because CoreDPC is currently running in Profile Owner / Standard mode, Android blocks apps from enforcing this kernel lock directly.\n\n");
    if (isSafeBoot) {
      msg.append(
          "🛡️ Available Profile Owner Protection:\nYou can enable CoreDPC's Accessibility Safe Mode Reboot Guard to automatically intercept & dismiss the power-menu Safe Mode confirmation dialog, AND lock Reset/Power menus cleanly.");
    } else if (isFactoryReset) {
      msg.append(
          "🔒 Available Profile Owner Protection:\nYou can enable CoreDPC's Accessibility Factory Reset Screen Guard to block Reset / Erase all data pages and dialogs inside Android Settings.");
    } else {
      msg.append(
          "Options:\n• Use '🪟 Settings Screen Blocker' or '🎯 Custom Button & Switch Blocker' to block changing this screen via Accessibility Guard.\n• Or switch to Device Owner authority if your device supports ADB provisioning (Settings → Authority Health).");
    }

    AlertDialog.Builder builder =
        new AlertDialog.Builder(activity)
            .setTitle("Device Owner Required for OS Lock")
            .setMessage(msg.toString())
            .setNegativeButton(android.R.string.ok, null);
    if (isSafeBoot) {
      builder.setPositiveButton(
          "Enable Accessibility Safe Mode Guard",
          (d, w) -> handleAccessibilitySafeModeGuardToggle(true));
    } else if (isFactoryReset) {
      builder.setPositiveButton(
          "Enable Accessibility Reset Guard",
          (d, w) -> handleAccessibilityFactoryResetGuardToggle(true));
    }
    builder.show();
  }

  // --- Modifiable One-Tap Protection Preset, Keywords & Settings Sections ---

  private void showModifiablePresetDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final boolean isDo = Util.isDeviceOwner(activity);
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
    final Bundle restrictions = mUserManager.getUserRestrictions();
    final boolean multiUserLocked =
        restrictions != null
            && (!isDo || restrictions.getBoolean(UserManager.DISALLOW_ADD_USER, false))
            && (Util.SDK_INT < VERSION_CODES.O
                || restrictions.getBoolean("no_add_managed_profile", false));

    boolean anyActive =
        dnsActive
            || packActive
            || safeSearchActive
            || incognitoActive
            || webViewActive
            || historyActive
            || vpnActive
            || multiUserLocked;

    // If none are active yet, pre-check all layers so a new user can enable all in 1 tap;
    // otherwise reflect the real live state of each layer so the user can turn layers ON or OFF.
    final boolean[] desired = {
      anyActive ? dnsActive : true,
      anyActive ? packActive : true,
      anyActive ? safeSearchActive : true,
      anyActive ? incognitoActive : true,
      anyActive ? webViewActive : true,
      anyActive ? historyActive : true,
      anyActive ? vpnActive : true,
      anyActive ? multiUserLocked : true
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
      "Block Third-Party VPN Bypass",
      "Lock Multi-User & Secondary Profiles"
    };
    String[] subtitles = {
      dnsActive ? "Currently Active" : "Currently Off",
      packActive ? "Currently Active" : "Currently Off",
      safeSearchActive ? "Currently Active" : "Currently Off",
      incognitoActive ? "Currently Active" : "Currently Off",
      webViewActive ? "Currently Active" : "Currently Off",
      historyActive ? "Currently Active" : "Currently Off",
      vpnActive ? "Currently Active" : "Currently Off",
      multiUserLocked ? "Currently Active" : "Currently Off"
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
              if (!isHostAlive(activity)) {
                return;
              }
              int appliedCount = 0;
              int queuedCount = 0;

              // 0. DNS
              if (desired[0] && !dnsActive) {
                int dohRes;
                if (isDo && Util.SDK_INT >= VERSION_CODES.Q) {
                  int dnsRes =
                      applyOrQueuePrivateDnsHost(
                          "family-filter-dns.cleanbrowsing.org", false, null);
                  if (dnsRes == POLICY_ACTION_APPLIED) appliedCount++;
                  else if (dnsRes == POLICY_ACTION_QUEUED) queuedCount++;
                }
                dohRes =
                    applyOrQueueBrowserDoh(
                        "secure", "https://doh.cleanbrowsing.org/doh/family-filter{?dns}", false);
                if (dohRes == POLICY_ACTION_APPLIED) appliedCount++;
                else if (dohRes == POLICY_ACTION_QUEUED) queuedCount++;
              } else if (!desired[0] && dnsActive) {
                if (isDo && Util.SDK_INT >= VERSION_CODES.Q) {
                  int dnsRes = applyOrQueuePrivateDnsHost("", false, null);
                  if (dnsRes == POLICY_ACTION_APPLIED) appliedCount++;
                  else if (dnsRes == POLICY_ACTION_QUEUED) queuedCount++;
                }
                int dohRes = applyOrQueueBrowserDoh("off", "", false);
                if (dohRes == POLICY_ACTION_APPLIED) appliedCount++;
                else if (dohRes == POLICY_ACTION_QUEUED) queuedCount++;
              }

              // 1. Built-in Pack
              if (desired[1] != packActive) {
                int packRes = applyOrQueueBuiltinAdultPack(desired[1], false);
                if (packRes == POLICY_ACTION_APPLIED) appliedCount++;
                else if (packRes == POLICY_ACTION_QUEUED) queuedCount++;
              }

              // 2. SafeSearch + Alt Search + YouTube Moderate
              if (desired[2] && !safeSearchActive) {
                if (!SelfControlManager.isBrowserSafeSearchForced(activity)) {
                  int ssRes =
                      applyOrQueueBrowserPolicy(
                          SelfControlManager.getBrowserSafeSearchKey(),
                          getString(R.string.self_control_browser_safesearch_title),
                          true,
                          false,
                          null,
                          null);
                  if (ssRes == POLICY_ACTION_APPLIED) appliedCount++;
                  else if (ssRes == POLICY_ACTION_QUEUED) queuedCount++;
                }
                if (SearchEngineCatalog.getSearchEngineMode(activity)
                    == SearchEngineCatalog.MODE_UNRESTRICTED) {
                  int seRes =
                      applyOrQueueSearchEngineMode(
                          SearchEngineCatalog.MODE_BLOCK_ALTERNATIVES, false, false);
                  if (seRes == POLICY_ACTION_APPLIED) appliedCount++;
                  else if (seRes == POLICY_ACTION_QUEUED) queuedCount++;
                }
                if (SelfControlManager.getYouTubeRestrictedMode(activity)
                    == SelfControlManager.YOUTUBE_RESTRICT_OFF) {
                  SelfControlManager.requestSetYouTubeRestrictedMode(
                      activity, SelfControlManager.YOUTUBE_RESTRICT_MODERATE);
                  if (SelfControlManager.getYouTubeRestrictedMode(activity)
                      == SelfControlManager.YOUTUBE_RESTRICT_MODERATE) {
                    appliedCount++;
                  } else {
                    queuedCount++;
                  }
                }
              } else if (!desired[2] && safeSearchActive) {
                if (SelfControlManager.isBrowserSafeSearchForced(activity)) {
                  int ssRes =
                      applyOrQueueBrowserPolicy(
                          SelfControlManager.getBrowserSafeSearchKey(),
                          getString(R.string.self_control_browser_safesearch_title),
                          false,
                          false,
                          null,
                          null);
                  if (ssRes == POLICY_ACTION_APPLIED) appliedCount++;
                  else if (ssRes == POLICY_ACTION_QUEUED) queuedCount++;
                }
                if (SearchEngineCatalog.getSearchEngineMode(activity)
                    != SearchEngineCatalog.MODE_UNRESTRICTED) {
                  int seRes =
                      applyOrQueueSearchEngineMode(
                          SearchEngineCatalog.MODE_UNRESTRICTED, false, false);
                  if (seRes == POLICY_ACTION_APPLIED) appliedCount++;
                  else if (seRes == POLICY_ACTION_QUEUED) queuedCount++;
                }
                if (SelfControlManager.getYouTubeRestrictedMode(activity)
                    != SelfControlManager.YOUTUBE_RESTRICT_OFF) {
                  SelfControlManager.requestSetYouTubeRestrictedMode(
                      activity, SelfControlManager.YOUTUBE_RESTRICT_OFF);
                  if (SelfControlManager.getYouTubeRestrictedMode(activity)
                      == SelfControlManager.YOUTUBE_RESTRICT_OFF) {
                    appliedCount++;
                  } else {
                    queuedCount++;
                  }
                }
              }

              // 3. Incognito
              if (desired[3] != incognitoActive) {
                int incRes =
                    applyOrQueueBrowserPolicy(
                        SelfControlManager.getBrowserIncognitoKey(),
                        getString(R.string.self_control_browser_incognito_title),
                        desired[3],
                        false,
                        null,
                        null);
                if (incRes == POLICY_ACTION_APPLIED) appliedCount++;
                else if (incRes == POLICY_ACTION_QUEUED) queuedCount++;
              }

              // 4. Smart WebView
              if (desired[4] != webViewActive) {
                int wvRes =
                    applyOrQueueBrowserPolicy(
                        SelfControlManager.getSmartWebViewEnforcementKey(),
                        getString(R.string.self_control_smart_webview_title),
                        desired[4],
                        false,
                        null,
                        null);
                if (wvRes == POLICY_ACTION_APPLIED) appliedCount++;
                else if (wvRes == POLICY_ACTION_QUEUED) queuedCount++;
              }

              // 5. History Lock
              if (desired[5] != historyActive) {
                int histRes =
                    applyOrQueueBrowserPolicy(
                        SelfControlManager.getBrowserLockHistoryKey(),
                        getString(R.string.self_control_browser_history_title),
                        desired[5],
                        false,
                        null,
                        null);
                if (histRes == POLICY_ACTION_APPLIED) appliedCount++;
                else if (histRes == POLICY_ACTION_QUEUED) queuedCount++;
              }

              // 6. VPN Guard
              if (desired[6] && !vpnActive) {
                SelfControlManager.requestSetVpnGuard(
                    activity, SelfControlManager.VPN_GUARD_MODE_BLOCK_ALL, null);
                if (SelfControlManager.VPN_GUARD_MODE_BLOCK_ALL.equals(
                    SelfControlManager.getVpnGuardMode(activity))) {
                  appliedCount++;
                } else {
                  queuedCount++;
                }
              } else if (!desired[6] && vpnActive) {
                SelfControlManager.requestSetVpnGuard(
                    activity, SelfControlManager.VPN_GUARD_MODE_OFF, null);
                if (SelfControlManager.VPN_GUARD_MODE_OFF.equals(
                    SelfControlManager.getVpnGuardMode(activity))) {
                  appliedCount++;
                } else {
                  queuedCount++;
                }
              }

              // 7. Multi-User & Secondary Profile Lock (Device Owner only)
              if (isDo && desired[7] != multiUserLocked) {
                int addUserRes =
                    applyOrQueueUserRestriction(
                        UserManager.DISALLOW_ADD_USER,
                        getString(R.string.self_control_disallow_add_user_title),
                        desired[7],
                        false);
                if (addUserRes == POLICY_ACTION_APPLIED) appliedCount++;
                else if (addUserRes == POLICY_ACTION_QUEUED) queuedCount++;
                if (Util.SDK_INT >= VERSION_CODES.O) {
                  int managedProfRes =
                      applyOrQueueUserRestriction(
                          "no_add_managed_profile",
                          getString(R.string.self_control_disallow_add_managed_profile_title),
                          desired[7],
                          false);
                  if (managedProfRes == POLICY_ACTION_APPLIED) appliedCount++;
                  else if (managedProfRes == POLICY_ACTION_QUEUED) queuedCount++;
                }
              }

              if (appliedCount > 0 && queuedCount == 0) {
                Toast.makeText(activity, "Protection preset updated!", Toast.LENGTH_SHORT).show();
              } else if (queuedCount > 0) {
                Toast.makeText(
                        activity,
                        appliedCount > 0
                            ? "Protection preset changes processed"
                            : getString(R.string.self_control_change_queued_toast),
                        Toast.LENGTH_LONG)
                    .show();
              }
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void handleBuiltinAdultPackToggle(boolean enable) {
    applyOrQueueBuiltinAdultPack(enable, true);
  }

  private int applyOrQueueBuiltinAdultPack(boolean enable, boolean confirmWithDialog) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return POLICY_ACTION_NOOP;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BUILTIN_ADULT_PACK, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBuiltinAdultPackEnabledDirect(activity, enable);
      refreshAllUi();
      return POLICY_ACTION_APPLIED;
    }
    String title =
        enable
            ? "Enable Built-in Adult Keyword & Domain Filter"
            : getString(R.string.self_control_pending_disable_builtin_pack);
    if (confirmWithDialog) {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BUILTIN_ADULT_PACK,
          "",
          String.valueOf(enable),
          title);
    } else {
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_BUILTIN_ADULT_PACK,
          SelfControlManager.ACTION_TYPE_SET_BUILTIN_ADULT_PACK,
          "",
          String.valueOf(enable),
          title);
    }
    return POLICY_ACTION_QUEUED;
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
    boolean bankingPaused = SelfControlManager.isBankingA11yPauseActive(activity);
    if (serviceConfigured && !serviceConnected && !bankingPaused) {
      SelfControlManager.healStuckAccessibilityServices(activity, false, "HubDialog-ZombieDetected");
    }
    boolean locked = SelfControlManager.isLockAccessibilityInSettingsEnabled(activity);
    boolean installedA11yLocked =
        SelfControlManager.isLockAccessibilityInstalledAppsEnabled(activity);
    boolean hasAutoReEnable = SelfControlManager.hasWriteSecureSettingsPermission(activity);

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Accessibility Guard Hub",
            "Powers website/keyword scanning, anti-tamper blocks, and Special App Access locks. Use the Custom UI & Element Blocker row on the Shields tab to lock specific switches per OEM."));

    final AlertDialog[] dlgRef = new AlertDialog[1];

    String svcCardTitle =
        bankingPaused
            ? "⏸️ Screen Accessibility Service (Paused for Banking)"
            : ((serviceActive ? "✅ " : (serviceConfigured ? "🔄 " : "⚠️ "))
                + "Screen Accessibility Service");
    String svcCardSub =
        bankingPaused
            ? ("Temporarily paused for "
                + SelfControlManager.getAppLabel(
                    activity, SelfControlManager.getActiveBankingA11yPausePackage(activity))
                + " — tap to resume now")
            : (serviceActive
                ? "ACTIVE — Tap to inspect in Android Settings"
                : (serviceConfigured
                    ? "RE-BINDING — Tap to heal or toggle"
                    : "OFF — Tap to enable automatically or open Settings"));
    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            svcCardTitle,
            svcCardSub,
            !serviceActive && !serviceConfigured && !bankingPaused,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              if (bankingPaused) {
                SelfControlManager.endBankingA11yPause(activity, "Manual resume from hub");
                Toast.makeText(activity, "Accessibility Guard resumed!", Toast.LENGTH_SHORT).show();
                refreshAllUi();
                return;
              }
              if (!serviceActive
                  && SelfControlManager.tryAutoReEnableAccessibilityService(activity, true)) {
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
            }));

    if (serviceActive || serviceConfigured || bankingPaused) {
      int disableDelayMin =
          SelfControlManager.getEffectiveDelayMinutesForAction(
              activity, SelfControlManager.ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE, "");
      String disableSub =
          disableDelayMin > 0
              ? ("Turns OFF CoreDPC's Accessibility Service & auto-recovery after your "
                  + formatMinutesLabel(disableDelayMin)
                  + " cooldown delay.")
              : "Turns OFF CoreDPC's Accessibility Service & auto-recovery immediately.";
      sc.body.addView(
          SelfControlDialogUi.createActionCard(
              activity,
              "⏹️ Disable CoreDPC Accessibility Service",
              disableSub,
              true,
              () -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                handleDisableAccessibilityServiceRequest();
              }));
    }

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Lock CoreDPC Accessibility Service in Settings",
            "Blocks turning off CoreDPC in Settings and auto-re-enables CoreDPC if disabled. Turn OFF (after cooldown) to disable auto-recovery.",
            locked,
            (sw, newVal) -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleLockAccessibilityToggle(newVal);
            }));

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Lock Entire 'Installed Apps' Accessibility Submenu (Optional)",
            "OFF by default so you can still access Settings → Accessibility → Installed apps for other tools. CoreDPC's own entry stays locked either way.",
            installedA11yLocked,
            (sw, newVal) -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleLockAccessibilityInstalledAppsToggle(newVal);
            }));

    appendSpecialAccessLockControls(
        activity, sc.body, dlgRef, this::showAccessibilityGuardHubDialog);

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🏦 Banking / Sensitive Apps (Auto-Pause A11y)",
            getBankingA11yPauseCardSubtitle(activity),
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showBankingA11yPauseHubDialog();
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            (hasAutoReEnable ? "✅ " : "⚡ ") + "Silent Auto-Re-Enable (ADB)",
            hasAutoReEnable
                ? "WRITE_SECURE_SETTINGS Granted — heals automatically after task kills"
                : "Tap for 1-line ADB setup command",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showWriteSecureSettingsDialog();
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("Accessibility Guard & Anti-Tamper Lock")
            .setView(sc.scrollView)
            .setPositiveButton("Done", null)
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void handleAccessibilitySafeModeGuardToggle(boolean enable) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_A11Y_SAFE_MODE_GUARD, "");
    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setAccessibilitySafeModeGuardDirect(context, enable);
      Toast.makeText(
              context,
              enable
                  ? "Safe Mode Reboot Prompt Guard enabled"
                  : "Safe Mode Reboot Prompt Guard disabled",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_A11Y_SAFE_MODE_GUARD,
          "",
          Boolean.toString(enable),
          (enable ? "Enable" : "Disable") + " Safe Mode Reboot Prompt Guard (Accessibility)");
    }
  }

  private void handleAccessibilityFactoryResetGuardToggle(boolean enable) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD, "");
    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setAccessibilityFactoryResetGuardDirect(context, enable);
      Toast.makeText(
              context,
              enable
                  ? "Factory Reset Screen Guard enabled"
                  : "Factory Reset Screen Guard disabled",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD,
          "",
          Boolean.toString(enable),
          (enable ? "Enable" : "Disable") + " Factory Reset Screen Guard (Accessibility)");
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

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            isHugeList
                ? ("Large Keyword Index Active (" + existingList.size() + " terms)")
                : "On-Screen Keyword & Name Scanner",
            isHugeList
                ? "• Indexed in O(1) RAM.\n• Enter additional phrases below (one per line or comma-separated) to append."
                : "• Blocks entered words, performer names, or phrases across high-risk apps, mini-browsers & searches.\n• Separate multiple entries by comma or newline (# or // lines are comments)."));

    final EditText input =
        SelfControlDialogUi.createStyledInput(
            activity,
            isHugeList
                ? ("Enter extra keywords to append (" + existingList.size() + " active)")
                : "Comma or newline separated words / phrases",
            isHugeList ? "" : existingRaw);
    input.setMinLines(4);
    sc.body.addView(input);

    final AlertDialog[] dlgRef = new AlertDialog[1];
    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "📂 Append Keywords from .txt File",
            "Select a plain text file from storage or Google Drive to append lines.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
              intent.addCategory(Intent.CATEGORY_OPENABLE);
              intent.setType("text/*");
              startActivityForResult(intent, REQUEST_CODE_IMPORT_KEYWORDS_FILE);
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle(R.string.self_control_keywords_title)
            .setView(sc.scrollView)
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
            .setNegativeButton(android.R.string.cancel, null)
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void requestUpdateBlockedKeywords(String newRaw) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    Set<String> oldSet = new HashSet<>(SelfControlManager.getBlockedKeywords(activity));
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
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BLOCKED_KEYWORDS, "");

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBlockedKeywordsDirect(activity, cleanRaw);
      Toast.makeText(activity, "Blocked keywords & names updated", Toast.LENGTH_SHORT).show();
    } else {
      String kwPrefix =
          newSet.containsAll(oldSet)
              ? "Block Keywords"
              : (oldSet.containsAll(newSet) ? "Unblock Keywords" : "Update Blocked Keywords");
      String pendingTitle =
          SelfControlManager.buildDescriptivePendingTitle(
              getString(R.string.self_control_pending_keywords),
              kwPrefix,
              oldSet,
              newSet,
              null);
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BLOCKED_KEYWORDS, "", cleanRaw, pendingTitle);
    }
    refreshAllUi();
  }

  private void showBlockedSettingsSectionsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] commonSections = {
      "Developer options",
      "Reset options",
      "Device admin apps",
      "Install unknown apps",
      "Special app access",
      "Date & time",
      "Private DNS",
      "VPN",
      "Proxy",
      "IP settings",
      "Access point names",
      "Tethering",
      "Hotspot",
      "Default apps",
      "Opening links",
      "Multiple users",
      "Dual apps",
      "Secure folder",
      "Passwords & accounts",
      "Lock screen & biometrics",
      "Manage apps",
      "Language & keyboard",
      "Battery optimization",
      "Data usage",
      "Mobile network",
      "Wi-Fi",
      "Bluetooth"
    };
    String[] subLabels = {
      "System > Developer options (USB/Wireless debugging, OEM unlock)",
      "System > Reset / General Management > Reset all/network/factory menus",
      "Security > Device admin apps (prevents deactivating companion admins)",
      "Special access & App info > Install unknown apps (blocks sideloading APKs)",
      "Apps > Special app access hub (Notification/Usage/Display-over-apps list)",
      "Settings > Date & time (or stronger OS Time Lock in Admin Settings)",
      "Network > Private DNS (sub-dialog protection)",
      "Network > VPN (or stronger VPN Guard above)",
      "Wi-Fi > Advanced > Proxy (or use Smart Element Picker for one-tap control)",
      "Wi-Fi > Advanced > IP settings (or use Smart Element Picker for one-tap control)",
      "Mobile network > APNs (stops carrier proxy/DNS bypasses)",
      "Network > Hotspot & tethering (or OS Lock in Admin Settings)",
      "Wi-Fi hotspot sub-settings",
      "Apps > Default apps (or OS Default Apps Lock above)",
      "Apps > Default apps > Opening links",
      "System > Multiple users / Guest user",
      "Samsung Dual Messenger / Xiaomi Clone Apps / ColorOS App Cloner",
      "Samsung Secure Folder / Xiaomi Second Space / Android Private Space",
      "Accounts, Backup & Autofill (stops adding burner Google accounts)",
      "Security > Screen lock, Fingerprint & Face unlock",
      "Settings > All apps / App info (blocks opening ANY app's info page)",
      "Keyboards & input (stops third-party keyboards with GIF search/mini-browsers)",
      "App battery usage / Unrestricted battery screens",
      "Network > Data usage & Data saver",
      "Connections > Mobile networks & SIM manager",
      "Strict lockdown: Connections > Wi-Fi & saved networks",
      "Strict lockdown: Connections > Bluetooth & paired devices"
    };
    Set<String> currentLower = new HashSet<>(SelfControlManager.getBlockedSettingsSections(activity));
    Set<String> commonKeySet = new HashSet<>();
    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (int i = 0; i < commonSections.length; i++) {
      String key = commonSections[i].toLowerCase(Locale.ROOT);
      commonKeySet.add(key);
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              commonSections[i], subLabels[i], currentLower.contains(key)));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        "🪟 Settings Screen Blocker",
        "Blocks entire Android Settings pages — even when reached via Settings Search or deep links across Samsung/Xiaomi/Pixel aliases (unlike Element Picker, which locks specific buttons).\n(Accessibility, Special Access, & Factory Reset locks live in Accessibility Guard / Admin Settings.)",
        false,
        entries,
        "Save Sections",
        "📖 OEM & Custom Guide…",
        this::showSettingsSectionsOemGuideDialog,
        checkedStates -> {
          Set<String> updated = new HashSet<>();
          for (String existing : currentLower) {
            if (!commonKeySet.contains(existing)) {
              updated.add(existing);
            }
          }
          for (int i = 0; i < commonSections.length; i++) {
            if (checkedStates[i]) {
              updated.add(commonSections[i].toLowerCase(Locale.ROOT));
            }
          }
          requestUpdateBlockedSettingsSections(TextUtils.join(", ", updated));
        });
  }

  private void showSettingsSectionsOemGuideDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Settings Screen Blocker vs Element Picker",
            "• Settings Screen Blocker backs out of an entire page title across Settings Search, shortcuts, and OEM sub-menus.\n"
                + "• Use Custom UI & Element Picker when you only want to lock ONE switch/button inside a page without blocking the whole Settings menu."));
    sc.body.addView(
        SelfControlDialogUi.createWarnBanner(
            activity,
            "📱 Built-in OEM Aliases Covered Automatically",
            "• Pixel / AOSP: Developer options, Reset options, Private DNS, Private Space, Multiple users.\n"
                + "• Samsung OneUI: General management → Reset, Secure Folder, Dual Messenger, Accounts and backup.\n"
                + "• Xiaomi MIUI / HyperOS: Additional settings, Second space, Dual apps, Connection & sharing.\n"
                + "• Security & Bypass Menus: Device admin apps, Install unknown apps, Special app access, APNs, Keyboards.\n\n"
                + "Phone not in English? Add an exact custom screen title below."));
    new AlertDialog.Builder(activity)
        .setTitle("Settings Blocker: OEM & Custom Guide")
        .setView(sc.scrollView)
        .setPositiveButton("Add Custom Section Title…", (d, w) -> showCustomBlockedSettingsSectionsPrompt())
        .setNeutralButton("Back to Checklist", (d, w) -> showBlockedSettingsSectionsDialog())
        .setNegativeButton(android.R.string.ok, null)
        .show();
  }

  private void showCustomBlockedSettingsSectionsPrompt() {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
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
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    Set<String> oldSet = new HashSet<>(SelfControlManager.getBlockedSettingsSections(activity));
    Set<String> newSet = new HashSet<>();
    for (String part : newRaw.split("[,\\n\\r]+")) {
      if (!part.trim().isEmpty()) {
        newSet.add(part.trim().toLowerCase(Locale.ROOT));
      }
    }

    boolean isTightening = newSet.containsAll(oldSet) && newSet.size() >= oldSet.size();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS, "");

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBlockedSettingsSectionsDirect(activity, newRaw);
      Toast.makeText(activity, "Blocked Settings sections updated", Toast.LENGTH_SHORT).show();
    } else {
      String secPrefix =
          newSet.containsAll(oldSet)
              ? "Block Settings Section"
              : (oldSet.containsAll(newSet)
                  ? "Unblock Settings Section"
                  : "Update Settings Sections");
      String pendingTitle =
          SelfControlManager.buildDescriptivePendingTitle(
              getString(R.string.self_control_pending_settings_sections),
              secPrefix,
              oldSet,
              newSet,
              null);
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS,
          SelfControlManager.ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS,
          "",
          newRaw,
          pendingTitle);
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
  }

  public void openLastCapturedElementReviewIfPresent() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String capturedJson = SelfControlManager.getLastCapturedElementJson(activity);
    if (TextUtils.isEmpty(capturedJson)) {
      return;
    }
    List<CustomElementRule> parsedCap = SelfControlManager.parseImportedCustomRules(capturedJson);
    if (!parsedCap.isEmpty()) {
      showAddOrEditCustomElementDialog(parsedCap.get(0), true);
    }
  }

  private void showCustomElementBlockerHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<CustomElementRule> existing = SelfControlManager.getCustomElementRules(activity);
    String capturedJson = SelfControlManager.getLastCapturedElementJson(activity);
    boolean hasCaptured = !TextUtils.isEmpty(capturedJson);

    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();

    if (hasCaptured) {
      List<CustomElementRule> parsedCap = SelfControlManager.parseImportedCustomRules(capturedJson);
      String capLabel = parsedCap.isEmpty() ? "Captured Target" : parsedCap.get(0).name;
      items.add(
          new SelfControlDialogUi.ActionItem(
              "📌 Review & Block Last Captured Target",
              capLabel,
              false,
              () -> {
                if (!parsedCap.isEmpty()) {
                  showAddOrEditCustomElementDialog(parsedCap.get(0), true);
                } else {
                  SelfControlManager.setLastCapturedElementJson(activity, "");
                  showCustomElementBlockerHubDialog();
                }
              }));
    }

    items.add(
        new SelfControlDialogUi.ActionItem(
            "🎯 Smart Interactive Picker",
            "Pick a button to trap it, or pick a unique page title + '🛑 Block Page' to block the whole screen.",
            false,
            () -> {
              if (!SelfControlAccessibilityService.startSmartElementPicker()) {
                Toast.makeText(
                        activity,
                        "Please enable CoreDPC Accessibility Service first to use the interactive picker.",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              Toast.makeText(
                      activity,
                      "Floating picker active! Go to any browser webpage or app, scroll to target, and tap 🎯 Pick Element.",
                      Toast.LENGTH_LONG)
                  .show();
              Intent home = new Intent(Intent.ACTION_MAIN);
              home.addCategory(Intent.CATEGORY_HOME);
              home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
              try {
                startActivity(home);
              } catch (Exception ignored) {
              }
            }));

    items.add(
        new SelfControlDialogUi.ActionItem(
            "📥 Import Targets",
            "Paste UIAutomator XML, JSON, or plain rule text.",
            false,
            this::showImportCustomElementsDialog));

    items.add(
        new SelfControlDialogUi.ActionItem(
            "🛡️ Anti-Tamper & App Quick Presets",
            "1-tap presets for Developer switches, Sideload toggles, App Info, and common buttons.",
            false,
            this::showQuickCustomElementPresetsDialog));

    items.add(
        new SelfControlDialogUi.ActionItem(
            "➕ Add Rule Manually",
            "Create a custom Orange Box, Red Box, or Block Page rule by hand.",
            false,
            () -> showAddOrEditCustomElementDialog(null, false)));

    items.add(
        new SelfControlDialogUi.ActionItem(
            "✏️ Manage Active Rules (" + existing.size() + ")",
            "Edit, pause, convert test rules to permanent, or delete.",
            false,
            this::showManageCustomElementRulesDialog));

    boolean scrollSyncLockOn = SelfControlManager.isBrowserScrollSyncLockEnabled(activity);
    items.add(
        new SelfControlDialogUi.ActionItem(
            "🛡️ Strict Browser Scroll-Sync Lock: " + (scrollSyncLockOn ? "ON" : "OFF"),
            "Stabilizes Red/Orange boxes while scrolling inside browsers.",
            false,
            () -> handleBrowserScrollSyncLockToggle(!scrollSyncLockOn)));

    items.add(
        new SelfControlDialogUi.ActionItem(
            "🧩 Hide Webpage Elements Completely (uBlock Origin / Plucky)",
            "Remove webpage sections cleanly from HTML DOM inside Edge instead of using overlay boxes.",
            false,
            this::showBrowserExtensionsDialog));

    items.add(
        new SelfControlDialogUi.ActionItem(
            "❓ How Elements, Whole Pages & DOM Hiding Work",
            "Compare Orange Box, Red Box, Whole-Page blocking, and uBlock Origin / Plucky DOM hiding.",
            false,
            () -> showElementBlockerGuideDialog(activity)));

    long nowHub = System.currentTimeMillis();
    int activePreviewCount = 0;
    for (CustomElementRule rule : existing) {
      if (rule.isPreviewRule() && rule.isEffectiveNow(nowHub)) {
        activePreviewCount++;
      }
    }
    if (activePreviewCount > 0) {
      items.add(
          new SelfControlDialogUi.ActionItem(
              "⏹️ Stop All Test Rules (" + activePreviewCount + ")",
              "Ends all temporary preview/test rules immediately.",
              true,
              () -> {
                List<CustomElementRule> cleaned = new ArrayList<>();
                for (CustomElementRule rule : existing) {
                  if (!rule.isPreviewRule()) {
                    cleaned.add(rule);
                  }
                }
                requestSaveCustomElementRules(cleaned, "All test preview rules stopped");
              }));
    }

    if (!existing.isEmpty()) {
      items.add(
          new SelfControlDialogUi.ActionItem(
              "📤 Export All Rules to Clipboard (JSON)",
              "Copies all " + existing.size() + " custom UI rule(s) to clipboard.",
              false,
              () -> {
                ClipboardManager cm =
                    (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                  cm.setPrimaryClip(
                      ClipData.newPlainText(
                          "CoreDPC Custom UI Rules",
                          SelfControlManager.serializeCustomElementRules(existing)));
                  Toast.makeText(
                          activity,
                          "Exported " + existing.size() + " rule(s) to clipboard",
                          Toast.LENGTH_SHORT)
                      .show();
                }
              }));
    }

    SelfControlDialogUi.showActionMenuDialog(
        activity,
        "🔒 Custom UI & Webpage Element Blocker",
        null,
        null,
        false,
        items,
        getString(android.R.string.cancel));
  }

  private void showElementBlockerGuideDialog(Activity activity) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int baseSec = SelfControlManager.getBlockPageBaseDelaySeconds(activity);
    String guide =
        "Pick ONLY what you want to happen when an element or switch matches:\n\n"
            + "1. 🟠 Orange Trap Box (Recommended — Punish Tap + Increasing Delay)\n"
            + "• Leaves the page open behind an orange trap box.\n"
            + "• If someone knowingly taps it to test/bypass, immediately ejects to the Block Page with a steeper escalating wait ("
            + Math.max(baseSec * 2, 5)
            + "s → "
            + Math.max(baseSec * 2, 5) * 2
            + "s → "
            + Math.max(baseSec * 2, 5) * 3
            + "s…).\n\n"
            + "2. 🔒 Red Lock Box (Element Only — Rest of Page Usable)\n"
            + "• Places a red untappable shield over JUST that button or compact section.\n\n"
            + "3. 🛑 Block Whole Page (How to Block an Entire Page/Screen)\n"
            + "• You do NOT need to select the full screen container! Empty containers match every screen in an app.\n"
            + "• Instead, pick ONE unique heading, tab label, or button that appears on that page, then tap '🛑 Block Page' (Close Tab / Back or Go Home + Lockout). The whole page will be blocked automatically.\n"
            + "• (For full Android Settings pages, use Settings Screen Blocker. For entire domains/URLs, use Website URL Blocklist.)\n\n"
            + "4. 🧩 Hide Webpage Elements Completely (uBlock Origin / Plucky)\n"
            + "• Accessibility overlay boxes float over elements. To completely HIDE/strip webpage HTML sections cleanly inside your browser, enforce uBlock Origin (Element Picker / My Filters) or Plucky under Browser Hardening → Edge Extensions.\n\n"
            + "5. 🔒+🔄 Switch Guards (Lock ON / OFF)\n"
            + "• For toggle switches: covers the switch and auto-reverts it if flipped.\n\n"
            + "⏱️ Mandatory Escalating Block Page Wait:\n"
            + "• Current base delay is "
            + baseSec
            + "s (customizable from 1s to 120s). Repeat attempts within 45s multiply the wait (1x → 2x → 3x… up to 6x). \"Return to Home\" unlocks only when the timer reaches 0.\n\n"
            + "Tips for reliable matches:\n"
            + "• Keep \"Website Domain\" filled (e.g. en.wikipedia.org) so rules don't trigger on other sites.\n"
            + "• Prefer visible button text or ARIA labels over dynamic HTML IDs like 'mwBg'.";
    new AlertDialog.Builder(activity)
        .setTitle("❓ How Element & Whole-Page Blocking Works")
        .setMessage(guide)
        .setNeutralButton("Edge Extensions…", (d, w) -> showBrowserExtensionsDialog())
        .setPositiveButton("Got It", (d, w) -> showCustomElementBlockerHubDialog())
        .show();
  }

  private void handleBrowserScrollSyncLockToggle(boolean enable) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BROWSER_SCROLL_SYNC_LOCK, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBrowserScrollSyncLockDirect(activity, enable);
      Toast.makeText(
              activity,
              enable
                  ? "Strict browser scroll-sync lock enabled"
                  : "Strict browser scroll-sync lock disabled",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
      showCustomElementBlockerHubDialog();
    } else {
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_BROWSER_SCROLL_SYNC_LOCK,
          SelfControlManager.ACTION_TYPE_SET_BROWSER_SCROLL_SYNC_LOCK,
          "",
          Boolean.toString(enable),
          (enable ? "Enable" : "Disable") + " Strict Browser Scroll-Sync Lock");
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
      refreshAllUi();
    }
  }

  private void showImportCustomElementsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * getResources().getDisplayMetrics().density);
    layout.setPadding(pad, pad / 2, pad, pad / 2);

    TextView hint = new TextView(activity);
    hint.setText(
        "Paste rules or nodes from existing inspectors:\n"
            + "• UIAutomator / Appium XML: <node package=\"...\" resource-id=\"...\" text=\"...\"/>\n"
            + "• JSON (Developer Assistant / Accessibility Inspector / CoreDPC Export)\n"
            + "• Pipe lines: package | viewId | text | rowContext | action");
    hint.setTextSize(12f);
    hint.setPadding(0, 0, 0, pad / 2);
    layout.addView(hint);

    EditText input = new EditText(activity);
    input.setHint("Paste XML, JSON, or pipe-separated lines here...");
    input.setMinLines(5);
    input.setMaxLines(10);
    input.setGravity(Gravity.TOP | Gravity.START);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);

    try {
      ClipboardManager cm =
          (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
      if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
        CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(activity);
        if (clip != null) {
          String clipStr = clip.toString().trim();
          if (clipStr.startsWith("{")
              || clipStr.startsWith("[")
              || clipStr.contains("<node ")
              || clipStr.contains("|")) {
            input.setText(clipStr);
          }
        }
      }
    } catch (Throwable ignored) {
    }
    layout.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle("📥 Import Custom UI Targets")
        .setView(layout)
        .setPositiveButton(
            "Import",
            (d, w) -> {
              String raw = input.getText().toString().trim();
              List<CustomElementRule> imported = SelfControlManager.parseImportedCustomRules(raw);
              if (imported.isEmpty()) {
                Toast.makeText(
                        activity,
                        "No valid safe UI targets found in input.",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              List<CustomElementRule> merged =
                  new ArrayList<>(SelfControlManager.getCustomElementRules(activity));
              Set<String> existingSigs = new HashSet<>();
              for (CustomElementRule r : merged) {
                existingSigs.add(r.getMatchSignature());
              }
              int added = 0;
              for (CustomElementRule cand : imported) {
                if (!existingSigs.contains(cand.getMatchSignature())) {
                  merged.add(cand);
                  existingSigs.add(cand.getMatchSignature());
                  added++;
                }
              }
              if (added == 0) {
                Toast.makeText(activity, "All imported rules already exist.", Toast.LENGTH_SHORT)
                    .show();
                return;
              }
              requestSaveCustomElementRules(
                  merged, "Imported " + added + " UI rule(s) successfully");
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showQuickCustomElementPresetsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<CustomElementRule> presets = SelfControlManager.getBuiltInCustomElementPresets();
    List<CustomElementRule> current = SelfControlManager.getCustomElementRules(activity);
    java.util.Map<String, CustomElementRule> currentBySig = new java.util.HashMap<>();
    java.util.Map<String, CustomElementRule> currentById = new java.util.HashMap<>();
    for (CustomElementRule r : current) {
      currentBySig.put(r.getMatchSignature(), r);
      if (!TextUtils.isEmpty(r.id)) {
        currentById.put(r.id, r);
      }
    }

    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (CustomElementRule p : presets) {
      CustomElementRule match = currentById.get(p.id);
      if (match == null) {
        match = currentBySig.get(p.getMatchSignature());
      }
      boolean isEnabled = match != null && match.enabled;
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              p.name,
              SelfControlManager.formatElementActionLabel(p.action),
              isEnabled));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        "🛡️ Anti-Tamper & App Quick Presets",
        "Check built-in UI element locks to activate instantly:",
        false,
        entries,
        "Save Presets",
        "🔐 Accessibility Guard…",
        this::showAccessibilityGuardHubDialog,
        checked -> {
          List<CustomElementRule> updated = new ArrayList<>();
          Set<String> presetSigs = new HashSet<>();
          Set<String> presetIds = new HashSet<>();
          for (CustomElementRule p : presets) {
            presetSigs.add(p.getMatchSignature());
            presetIds.add(p.id);
          }
          for (CustomElementRule r : current) {
            if (!presetSigs.contains(r.getMatchSignature()) && !presetIds.contains(r.id)) {
              updated.add(r);
            }
          }
          for (int i = 0; i < presets.size(); i++) {
            if (checked[i]) {
              updated.add(presets.get(i));
            }
          }
          requestSaveCustomElementRules(updated, "Quick UI lock presets updated");
        });
  }

  private static EditText addLabeledCustomRuleField(
      Activity activity,
      LinearLayout parent,
      String title,
      String hint,
      String initialValue,
      int topPadPx) {
    TextView lbl = new TextView(activity);
    lbl.setText(title);
    lbl.setTextSize(12.5f);
    lbl.setTypeface(null, android.graphics.Typeface.BOLD);
    lbl.setPadding(0, topPadPx, 0, 2);
    parent.addView(lbl);

    EditText et = new EditText(activity);
    et.setHint(hint);
    if (initialValue != null) {
      et.setText(initialValue);
    }
    parent.addView(et);
    return et;
  }

  private void showAddOrEditCustomElementDialog(
      CustomElementRule existing, boolean fromCaptured) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    ScrollView scroll = new ScrollView(activity);
    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * getResources().getDisplayMetrics().density);
    layout.setPadding(pad, pad / 2, pad, pad / 2);
    scroll.addView(layout);

    EditText nameEt =
        addLabeledCustomRuleField(
            activity,
            layout,
            "Rule Name",
            "e.g. Block Reddit NSFW feed or Lock USB Debugging",
            existing != null ? existing.name : null,
            0);

    int fieldGap = Math.round(pad * 0.45f);
    EditText pkgEt =
        addLabeledCustomRuleField(
            activity,
            layout,
            "Target App / Browser Package",
            "e.g. com.android.chrome, com.android.settings, or * for all",
            existing != null ? existing.targetPackage : null,
            fieldGap);

    EditText viewIdEt =
        addLabeledCustomRuleField(
            activity,
            layout,
            "View ID or Stable HTML ID (optional)",
            "e.g. switch_widget, searchIcon, or com.app:id/btn (avoid random DOM IDs)",
            existing != null ? existing.viewId : null,
            fieldGap);

    EditText textEt =
        addLabeledCustomRuleField(
            activity,
            layout,
            "Button / Element Text or ARIA Label (optional)",
            "e.g. Sign in, Force stop, or Wikipedia",
            existing != null ? existing.textMatch : null,
            fieldGap);

    EditText rowCtxEt =
        addLabeledCustomRuleField(
            activity,
            layout,
            "Enclosing Row Context (optional — best for Settings switches)",
            "e.g. USB debugging (leave blank for standalone webpage elements)",
            existing != null ? existing.rowContextText : null,
            fieldGap);

    EditText screenEt =
        addLabeledCustomRuleField(
            activity,
            layout,
            "Website Domain or Screen Filter (recommended for browsers)",
            "e.g. en.wikipedia.org, youtube.com, or Developer options",
            existing != null ? existing.screenText : null,
            fieldGap);

    TextView actionLbl = new TextView(activity);
    actionLbl.setText("What Happens When Matched (Block Mode):");
    actionLbl.setTextSize(12.5f);
    actionLbl.setTypeface(null, android.graphics.Typeface.BOLD);
    actionLbl.setPadding(0, pad / 2, 0, pad / 6);
    layout.addView(actionLbl);

    List<String> actionValueList = new ArrayList<>();
    List<String> actionNameList = new ArrayList<>();
    actionValueList.add(SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH);
    actionNameList.add("🟠 Orange Trap Box (Recommended — Punish Tap + Delay)");
    actionValueList.add(SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD);
    actionNameList.add("🔒 Red Box (Shield Element Only — Rest of Page Usable)");
    actionValueList.add(SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB);
    actionNameList.add("🛑 Block Whole Page (Close Tab / Back + Block Page)");
    actionValueList.add(SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_HOME);
    actionNameList.add("⛔ Block Whole Page (Go Home + Fullscreen Lockout)");
    actionValueList.add(SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_ON);
    actionNameList.add("🔄 Lock Switch ON (Auto-Revert if Turned Off)");
    actionValueList.add(SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_OFF);
    actionNameList.add("🔄 Lock Switch OFF (Auto-Revert if Turned On)");
    final String[] actionValues = actionValueList.toArray(new String[0]);
    final String[] actionNames = actionNameList.toArray(new String[0]);

    Spinner actionSpinner = new Spinner(activity);
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, actionNames);
    actionSpinner.setAdapter(adapter);

    String normalizedBaseAction =
        existing != null ? existing.action : SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH;
    boolean initialCoverSwitch =
        SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON.equals(normalizedBaseAction)
            || SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_OFF.equals(normalizedBaseAction);
    if (SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON.equals(normalizedBaseAction)) {
      normalizedBaseAction = SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_ON;
    } else if (SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_OFF.equals(
        normalizedBaseAction)) {
      normalizedBaseAction = SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_OFF;
    }

    int initialSelection = 0;
    for (int i = 0; i < actionValues.length; i++) {
      if (actionValues[i].equals(normalizedBaseAction)) {
        initialSelection = i;
        actionSpinner.setSelection(i);
        break;
      }
    }
    layout.addView(actionSpinner);

    CheckBox coverSwitchBoxCb = new CheckBox(activity);
    coverSwitchBoxCb.setText("Also cover switch visually with a Red Shield Box");
    coverSwitchBoxCb.setChecked(initialCoverSwitch);
    boolean showSwitchBoxOption =
        SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_ON.equals(actionValues[initialSelection])
            || SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_OFF.equals(
                actionValues[initialSelection]);
    coverSwitchBoxCb.setVisibility(showSwitchBoxOption ? View.VISIBLE : View.GONE);
    layout.addView(coverSwitchBoxCb);

    TextView actionHelpTv = new TextView(activity);
    actionHelpTv.setTextSize(12f);
    actionHelpTv.setTextColor(0xFF1E40AF);
    actionHelpTv.setPadding(pad / 6, pad / 4, pad / 6, pad / 3);
    actionHelpTv.setText(
        SelfControlManager.formatElementActionSummary(
            resolveSelectedElementAction(
                actionValues[initialSelection], coverSwitchBoxCb.isChecked())));
    layout.addView(actionHelpTv);

    Runnable syncHelp =
        () -> {
          int pos = actionSpinner.getSelectedItemPosition();
          if (pos >= 0 && pos < actionValues.length) {
            String base = actionValues[pos];
            boolean isSwitchMode =
                SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_ON.equals(base)
                    || SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_OFF.equals(base);
            coverSwitchBoxCb.setVisibility(isSwitchMode ? View.VISIBLE : View.GONE);
            actionHelpTv.setText(
                SelfControlManager.formatElementActionSummary(
                    resolveSelectedElementAction(base, coverSwitchBoxCb.isChecked())));
          }
        };
    coverSwitchBoxCb.setOnCheckedChangeListener((b, c) -> syncHelp.run());

    actionSpinner.setOnItemSelectedListener(
        new AdapterView.OnItemSelectedListener() {
          @Override
          public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
            syncHelp.run();
          }

          @Override
          public void onNothingSelected(AdapterView<?> parent) {}
        });

    new AlertDialog.Builder(activity)
        .setTitle(
            fromCaptured
                ? "📌 Review Captured Target"
                : (existing != null ? "✏️ Edit UI Rule" : "➕ Add UI Block Rule"))
        .setView(scroll)
        .setPositiveButton(
            "Save Rule",
            (d, w) ->
                commitSingleCustomRuleEdit(
                    activity,
                    existing,
                    fromCaptured,
                    nameEt,
                    pkgEt,
                    viewIdEt,
                    textEt,
                    rowCtxEt,
                    screenEt,
                    resolveSelectedElementAction(
                        actionValues[actionSpinner.getSelectedItemPosition()],
                        coverSwitchBoxCb.isChecked()),
                    0L))
        .setNeutralButton(
            "🧪 Test Preview...",
            (d, w) -> {
              final String[] labels = {
                "1 Minute",
                "5 Minutes (Recommended)",
                "15 Minutes",
                "1 Hour",
                "♾️ Unlimited (Until Manually Stopped — Test Only)"
              };
              final long[] durations = {
                60_000L,
                5 * 60_000L,
                15 * 60_000L,
                60 * 60_000L,
                SelfControlManager.ELEMENT_PREVIEW_UNLIMITED_MILLIS
              };
              List<SelfControlDialogUi.ActionItem> durItems = new ArrayList<>();
              for (int i = 0; i < labels.length; i++) {
                final long chosenDuration = durations[i];
                durItems.add(
                    new SelfControlDialogUi.ActionItem(
                        labels[i],
                        chosenDuration >= SelfControlManager.ELEMENT_PREVIEW_UNLIMITED_MILLIS
                            ? "Active until you stop it in Custom UI & Element Blocker."
                            : "Auto-expires cleanly so you can test risk-free.",
                        false,
                        () -> {
                          long expiresAt =
                              chosenDuration >= SelfControlManager.ELEMENT_PREVIEW_UNLIMITED_MILLIS
                                  ? SelfControlManager.ELEMENT_PREVIEW_UNLIMITED_MILLIS
                                  : System.currentTimeMillis() + chosenDuration;
                          commitSingleCustomRuleEdit(
                              activity,
                              existing,
                              fromCaptured,
                              nameEt,
                              pkgEt,
                              viewIdEt,
                              textEt,
                              rowCtxEt,
                              screenEt,
                              resolveSelectedElementAction(
                                  actionValues[actionSpinner.getSelectedItemPosition()],
                                  coverSwitchBoxCb.isChecked()),
                              expiresAt);
                        }));
              }
              SelfControlDialogUi.showActionMenuDialog(
                  activity,
                  "🧪 Choose Test Duration",
                  null,
                  null,
                  false,
                  durItems,
                  getString(android.R.string.cancel));
            })
        .setNegativeButton(
            fromCaptured ? "Discard Capture" : "Cancel",
            (d, w) -> {
              if (fromCaptured) {
                SelfControlManager.setLastCapturedElementJson(activity, "");
                refreshAllUi();
              }
            })
        .show();
  }

  private void commitSingleCustomRuleEdit(
      Activity activity,
      CustomElementRule existing,
      boolean fromCaptured,
      EditText nameEt,
      EditText pkgEt,
      EditText viewIdEt,
      EditText textEt,
      EditText rowCtxEt,
      EditText screenEt,
      String action,
      long previewExpiresAtMillis) {
    String id = (existing != null && !fromCaptured) ? existing.id : "";
    CustomElementRule newRule =
        new CustomElementRule(
            id,
            nameEt.getText().toString(),
            pkgEt.getText().toString(),
            viewIdEt.getText().toString(),
            textEt.getText().toString(),
            rowCtxEt.getText().toString(),
            screenEt.getText().toString(),
            action,
            true,
            previewExpiresAtMillis);
    if (!newRule.isSafeAndValid()) {
      Toast.makeText(
              activity,
              "Unsafe or empty rule rejected (needs a View ID/text/row context and cannot target CoreDPC/Dialer/Keyboards).",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    if (fromCaptured) {
      SelfControlManager.setLastCapturedElementJson(activity, "");
    }
    List<CustomElementRule> list =
        new ArrayList<>(SelfControlManager.getCustomElementRules(activity));
    if (existing != null && !fromCaptured) {
      for (int i = 0; i < list.size(); i++) {
        if (list.get(i).id.equals(existing.id)) {
          list.set(i, newRule);
          requestSaveCustomElementRules(
              list,
              previewExpiresAtMillis >= SelfControlManager.ELEMENT_PREVIEW_UNLIMITED_MILLIS
                  ? "♾️ Unlimited test rule active!"
                  : (previewExpiresAtMillis > 0L ? "🧪 Test preview rule updated!" : "Rule updated"));
          return;
        }
      }
    }
    list.add(newRule);
    requestSaveCustomElementRules(
        list,
        previewExpiresAtMillis >= SelfControlManager.ELEMENT_PREVIEW_UNLIMITED_MILLIS
            ? "♾️ Unlimited test rule active (stop anytime in Hub/Manage Rules)!"
            : (previewExpiresAtMillis > 0L
                ? "🧪 Test preview rule active!"
                : "Custom UI block rule saved"));
  }

  private void showManageCustomElementRulesDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<CustomElementRule> rules = SelfControlManager.getCustomElementRules(activity);
    if (rules.isEmpty()) {
      Toast.makeText(activity, "No custom button or switch rules configured yet.", Toast.LENGTH_SHORT)
          .show();
      return;
    }
    long now = System.currentTimeMillis();
    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();
    for (int i = 0; i < rules.size(); i++) {
      final int idx = i;
      final CustomElementRule r = rules.get(i);
      String status;
      if (!r.enabled) {
        status = "Paused";
      } else if (r.isPreviewRule()) {
        if (r.isUnlimitedPreviewRule()) {
          status = "♾️ Unlimited Test (Stop Anytime)";
        } else if (now < r.previewExpiresAtMillis) {
          long secLeft = Math.max(1L, (r.previewExpiresAtMillis - now) / 1000L);
          status =
              secLeft >= 60L
                  ? ("🧪 Test (" + ((secLeft + 59L) / 60L) + "m left)")
                  : ("🧪 Test (" + secLeft + "s left)");
        } else {
          status = "Test Expired";
        }
      } else {
        status = "🔒 Permanent";
      }
      String icon;
      if (!r.isEffectiveNow(now)) {
        icon = "⚪ ";
      } else if (SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_HOME.equals(r.action)) {
        icon = "⛔ ";
      } else if (SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB.equals(r.action)) {
        icon = "🛑 ";
      } else {
        icon = "🔒 ";
      }
      String scopeTxt =
          r.screenText.isEmpty() ? r.targetPackage : (r.targetPackage + " @ " + r.screenText);
      items.add(
          new SelfControlDialogUi.ActionItem(
              icon + r.name,
              scopeTxt
                  + " • "
                  + SelfControlManager.formatElementActionLabel(r.action)
                  + " ["
                  + status
                  + "]",
              false,
              () -> {
                List<SelfControlDialogUi.ActionItem> subItems = new ArrayList<>();
                subItems.add(
                    new SelfControlDialogUi.ActionItem(
                        r.enabled ? "Pause / Disable Rule" : "Enable Rule",
                        r.enabled ? "Temporarily deactivate this rule." : "Reactivate this rule.",
                        false,
                        () -> {
                          List<CustomElementRule> updated = new ArrayList<>(rules);
                          updated.set(
                              idx,
                              new CustomElementRule(
                                  r.id,
                                  r.name,
                                  r.targetPackage,
                                  r.viewId,
                                  r.textMatch,
                                  r.rowContextText,
                                  r.screenText,
                                  r.action,
                                  !r.enabled,
                                  r.previewExpiresAtMillis));
                          requestSaveCustomElementRules(
                              updated, r.enabled ? "Rule disabled" : "Rule enabled");
                        }));
                subItems.add(
                    new SelfControlDialogUi.ActionItem(
                        "✏️ Edit Rule",
                        "Modify package, view ID, text match, or blocking mode.",
                        false,
                        () -> showAddOrEditCustomElementDialog(r, false)));
                if (r.isPreviewRule()) {
                  subItems.add(
                      new SelfControlDialogUi.ActionItem(
                          "🔒 Lock Permanently",
                          "Converts temporary test rule into a cooldown-protected permanent rule.",
                          false,
                          () -> {
                            List<CustomElementRule> updated = new ArrayList<>(rules);
                            updated.set(
                                idx,
                                new CustomElementRule(
                                    r.id,
                                    r.name,
                                    r.targetPackage,
                                    r.viewId,
                                    r.textMatch,
                                    r.rowContextText,
                                    r.screenText,
                                    r.action,
                                    true,
                                    0L));
                            requestSaveCustomElementRules(updated, "Rule locked permanently!");
                          }));
                }
                subItems.add(
                    new SelfControlDialogUi.ActionItem(
                        r.isPreviewRule() ? "⏹️ Stop / Delete Test Rule" : "🗑️ Delete Rule",
                        "Remove this rule completely.",
                        true,
                        () -> {
                          List<CustomElementRule> updated = new ArrayList<>(rules);
                          updated.remove(idx);
                          requestSaveCustomElementRules(updated, "Rule removed");
                        }));
                SelfControlDialogUi.showActionMenuDialog(
                    activity,
                    r.name,
                    null,
                    null,
                    false,
                    subItems,
                    getString(android.R.string.cancel));
              }));
    }
    SelfControlDialogUi.showSearchableActionListDialog(
        activity,
        "✏️ Manage Custom UI Rules",
        "Tap any rule to edit, toggle, lock permanently, or delete:",
        false,
        items,
        getString(android.R.string.cancel),
        null,
        null);
  }

  private void requestSaveCustomElementRules(
      List<CustomElementRule> newRules, String toastSuccess) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    List<CustomElementRule> oldRules = SelfControlManager.getCustomElementRules(activity);
    String newJson = SelfControlManager.serializeCustomElementRules(newRules);
    boolean isTightening = SelfControlManager.isCustomElementRulesTightening(oldRules, newRules);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_CUSTOM_ELEMENT_RULES, "");

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setCustomElementRulesDirect(activity, newJson);
      Toast.makeText(activity, toastSuccess, Toast.LENGTH_SHORT).show();
    } else {
      Set<String> oldRuleNames = new HashSet<>();
      for (CustomElementRule r : oldRules) {
        oldRuleNames.add(SelfControlManager.getAppLabel(activity, r.targetPackage) + " (" + r.name + ")");
      }
      Set<String> newRuleNames = new HashSet<>();
      for (CustomElementRule r : newRules) {
        newRuleNames.add(SelfControlManager.getAppLabel(activity, r.targetPackage) + " (" + r.name + ")");
      }
      String pendingTitle =
          SelfControlManager.buildDescriptivePendingTitle(
              getString(R.string.self_control_pending_custom_elements),
              newRuleNames.containsAll(oldRuleNames)
                  ? "Update Element Rule"
                  : "Modify/Remove Element Rule",
              oldRuleNames,
              newRuleNames,
              null);
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_CUSTOM_ELEMENT_RULES,
          SelfControlManager.ACTION_TYPE_SET_CUSTOM_ELEMENT_RULES,
          "",
          newJson,
          pendingTitle);
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
  }

  private void handleBlockUnmanagedBrowsersToggle(boolean enable) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBlockUnmanagedBrowsersDirect(activity, enable);
      Toast.makeText(
              activity,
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
    Set<String> originalAllowed =
        new HashSet<>(SelfControlManager.getAllowedUnmanagedBrowsers(activity));

    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (String pkg : allPkgs) {
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              SelfControlManager.getAppLabel(activity, pkg), pkg, originalAllowed.contains(pkg)));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        getString(R.string.self_control_allowed_browsers_title),
        "Checked apps remain usable without triggering the unmanaged browser block:",
        true,
        entries,
        "Save Exceptions",
        null,
        null,
        checkedStates -> {
          Set<String> newAllowed = new HashSet<>();
          for (int i = 0; i < allPkgs.size(); i++) {
            if (checkedStates[i]) {
              newAllowed.add(allPkgs.get(i));
            }
          }
          boolean isTightening = originalAllowed.containsAll(newAllowed);
          boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
          int delayMin =
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  activity, SelfControlManager.ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS, "");
          String raw = TextUtils.join(",", newAllowed);

          if ((isTightening && instantAllowed) || delayMin == 0) {
            SelfControlManager.setAllowedUnmanagedBrowsersDirect(activity, newAllowed);
            Toast.makeText(activity, "Allowed browser exceptions updated", Toast.LENGTH_SHORT)
                .show();
          } else {
            String pendingTitle =
                SelfControlManager.buildDescriptivePendingTitle(
                    getString(R.string.self_control_pending_allowed_browsers),
                    "Allow Browser Exception",
                    originalAllowed,
                    newAllowed,
                    pkg -> SelfControlManager.getAppLabel(activity, pkg));
            SelfControlManager.queuePendingChange(
                activity,
                SelfControlManager.ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS,
                SelfControlManager.ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS,
                "",
                raw,
                pendingTitle);
            Toast.makeText(
                    activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                .show();
          }
          refreshAllUi();
        });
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
    int allowlistCount = SelfControlManager.getBuiltinPackExceptionsSet(activity).size();

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "22,300+ Built-in Adult & Proxy Shield",
            "Blocks adult sites, performer names, explicit search phrases, proxies, AI-NSFW tools, and anonymous viewers automatically.\n\nTo allow a specific website/page or fix a word blocked by mistake ("
                + allowlistCount
                + " saved), use '✅ Allowed Websites, Pages & Ignored Words' on the main screen."));

    final AlertDialog[] dlgRef = new AlertDialog[1];

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Enable 22,300+ Adult Keyword & Domain Filter",
            "Master switch for the built-in adult & threat filter pack.",
            isEnabled,
            (sw, newVal) -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleBuiltinAdultPackToggle(newVal);
            }));

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Block Built-in Domains as On-Screen Keywords Too",
            "ON: Domain stems block both when visited AND when typed/searched on screen.\nOFF: Domains block only as URLs; explicit phrases still block as keywords.",
            domainsAsKeywords,
            (sw, newVal) -> {
              if (!newVal
                  && SelfControlManager.getEffectiveDelayMinutesForAction(
                          activity,
                          SelfControlManager.ACTION_TYPE_SET_BUILTIN_DOMAINS_AS_KEYWORDS,
                          "")
                      > 0) {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
              }
              handleBuiltinDomainsAsKeywordsToggle(newVal);
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "⚙️ Customize Filter Categories (" + enabledSubPacks + " / 5 active)",
            "Toggle Adult Domains, Performer Names, Proxies, AI-NSFW, or Anonymous Viewers.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showCustomizeBuiltinPackDialog();
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🛡️ Built-in Keyword & Domain Filter")
            .setView(sc.scrollView)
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
    List<String> kws = SelfControlManager.getBlockedKeywords(activity);
    int cascadeCount = SelfControlManager.getCascadeBlockedSites(activity).size();
    boolean urlAsKw = SelfControlManager.isUrlBlocklistAsKeywordsEnabled(activity);
    SelfControlManager.UrlBlocklistQuotaInfo quota =
        SelfControlManager.getUrlBlocklistQuotaInfo(activity);

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);

    String quotaTitle =
        "📊 Chromium & WebView Slots: " + quota.totalUsed + " / " + quota.maxLimit + " used";
    String quotaMsg =
        "• Priority Slots Left for Your Custom Sites: "
            + quota.customPrioritySlotsLeft
            + " (safe cap "
            + SelfControlManager.COREDPC_URL_BLOCKLIST_SAFE_CAP
            + " / "
            + quota.maxLimit
            + " max)\n"
            + "• Used Breakdown: "
            + quota.customCount
            + " custom sites • "
            + quota.systemReservedCount
            + " DoH/safe-search rules • "
            + quota.adultPackCount
            + " top Adult Pack domains\n"
            + "• Your custom sites ALWAYS get priority first; Adult Pack fills remaining Chromium slots & enforces 100% via Accessibility.";
    sc.body.addView(
        quota.customPrioritySlotsLeft <= 50
            ? SelfControlDialogUi.createWarnBanner(activity, quotaTitle, quotaMsg)
            : SelfControlDialogUi.createInfoBanner(activity, quotaTitle, quotaMsg));

    TextView addLabel = new TextView(activity);
    addLabel.setText("Easy Add (Auto-Routed)");
    addLabel.setTextSize(14f);
    addLabel.setTypeface(null, android.graphics.Typeface.BOLD);
    addLabel.setPadding(0, 8, 0, 8);
    sc.body.addView(addLabel);

    final EditText easyInput =
        SelfControlDialogUi.createStyledInput(
            activity,
            "e.g. onlyfans.com, reddit.com/r/shorts, *, unwanted phrase (comma/newline)",
            "");
    easyInput.setMinLines(2);
    sc.body.addView(easyInput);

    final boolean[] cascadeOnAdd = {true};
    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Cascade Block — Block Host Pages Too (Recommended)",
            "Also blocks any website that embeds, loads, or links to added domains (best for adult & proxy hosts). Turn OFF to block direct visits only.",
            cascadeOnAdd[0],
            (btn, isChecked) -> {
              btn.setChecked(isChecked);
              cascadeOnAdd[0] = isChecked;
            }));

    final AlertDialog[] dlgRef = new AlertDialog[1];

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "➕ Add & Auto-Route Now",
            "Entries with '.' (domains/URLs/subpages) go to Website Blocklist (Cascade if ON); '*' goes to Direct-Only Allowlist-Only Web; plain words go to On-Screen Keywords.",
            true,
            () -> {
              String raw = easyInput.getText().toString().trim();
              if (raw.isEmpty()) {
                Toast.makeText(
                        activity, "Type at least one domain or keyword first.", Toast.LENGTH_SHORT)
                    .show();
                return;
              }
              List<String> newDirectUrls = new ArrayList<>();
              List<String> newCascadeUrls = new ArrayList<>();
              List<String> newKws = new ArrayList<>();
              for (String part : raw.split("[,\\n\\r]+")) {
                String trimmed = part.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
                  continue;
                }
                if (trimmed.startsWith("https://")) {
                  trimmed = trimmed.substring(8);
                } else if (trimmed.startsWith("http://")) {
                  trimmed = trimmed.substring(7);
                }
                if (trimmed.endsWith("/") && !trimmed.contains("/*")) {
                  trimmed = trimmed.substring(0, trimmed.length() - 1);
                }
                if ("*".equals(trimmed)) {
                  newDirectUrls.add(trimmed);
                } else if (!trimmed.contains(" ") && trimmed.contains(".")) {
                  if (cascadeOnAdd[0]) {
                    newCascadeUrls.add(trimmed);
                  } else {
                    newDirectUrls.add(trimmed);
                  }
                } else {
                  newKws.add(trimmed.toLowerCase(Locale.ROOT));
                }
              }
              if (!newDirectUrls.isEmpty() || !newCascadeUrls.isEmpty()) {
                String existingDirect = SelfControlManager.getBrowserUrlBlocklistRaw(activity);
                String combinedDirect =
                    newDirectUrls.isEmpty()
                        ? existingDirect
                        : (TextUtils.isEmpty(existingDirect)
                            ? TextUtils.join("\n", newDirectUrls)
                            : (existingDirect + "\n" + TextUtils.join("\n", newDirectUrls)));
                String existingCascade = SelfControlManager.getCascadeBlockedSitesRaw(activity);
                String combinedCascade =
                    newCascadeUrls.isEmpty()
                        ? existingCascade
                        : (TextUtils.isEmpty(existingCascade)
                            ? TextUtils.join("\n", newCascadeUrls)
                            : (existingCascade + "\n" + TextUtils.join("\n", newCascadeUrls)));
                requestUpdateCustomWebsiteLists(combinedDirect, combinedCascade);
              }
              if (!newKws.isEmpty()) {
                String existingKws = SelfControlManager.getBlockedKeywordsRaw(activity);
                String combinedKws =
                    TextUtils.isEmpty(existingKws)
                        ? TextUtils.join("\n", newKws)
                        : (existingKws + "\n" + TextUtils.join("\n", newKws));
                requestUpdateBlockedKeywords(combinedKws);
              }
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              refreshAllUi();
              showCustomWebsitesAndKeywordsHubDialog();
            }));

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Also Block Custom Site Brand Stems on Screen",
            "Screens 5+ letter site names (e.g. 'reddit' from reddit.com) across apps and searches in addition to Chromium URLBlocklist.",
            urlAsKw,
            (sw, newVal) -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              requestUpdateUrlBlocklistAsKeywords(newVal);
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🌐 Edit / Import Website URL List ("
                + quota.customCount
                + " saved"
                + (cascadeCount > 0 ? ", " + cascadeCount + " cascade" : "")
                + ")",
            "View, edit, remove, or import .txt domains enforced in Chromium, WebViews & screen URL bars.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showUrlBlocklistDialog();
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🔤 Edit / Import Keyword & Phrase List (" + kws.size() + " saved)",
            "View, edit, remove, or import .txt words blocked across searches, social feeds & inputs.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showBlockedKeywordsDialog();
            }));

    boolean brainOn = SelfControlManager.isContextBrainEnabled(activity);
    int strictCount = SelfControlManager.getBrainStrictTopics(activity).size();
    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "Smart Content Shield (" + (brainOn ? "On" : "Off") + " · " + strictCount + " blocked topics)",
            "Blocks explicit/obfuscated content contextually and reduces medical/work false positives on-device.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showContextBrainDialog();
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🚫 Custom Blocked Websites & Keywords")
            .setView(sc.scrollView)
            .setPositiveButton("Done", (d, w) -> refreshAllUi())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showContextBrainDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean brainEnabled = SelfControlManager.isContextBrainEnabled(activity);
    String strictRaw = SelfControlManager.getBrainStrictTopicsRaw(activity);
    String notesRaw = SelfControlManager.getBrainAllowedContextNotesRaw(activity);

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Smart Content Shield (On-Device, All Android Versions)",
            "Runs locally on every Android phone (Android 5.0+ through Android 16, including F-Droid & GrapheneOS). Hard-blocked keywords, searches, and typed input can never be overridden."));

    final AlertDialog[] dlgRef = new AlertDialog[1];
    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Enable Smart Content Shield",
            "Disabling waits out your cooldown delay.",
            brainEnabled,
            (sw, newVal) -> {
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_CONTEXT_BRAIN_ENABLED, "");
              if ((newVal && instantAllowed) || delayMin == 0) {
                SelfControlManager.setContextBrainEnabledDirect(activity, newVal);
                Toast.makeText(
                        activity,
                        newVal ? "Smart Content Shield enabled" : "Smart Content Shield disabled",
                        Toast.LENGTH_SHORT)
                    .show();
              } else {
                confirmAndQueuePendingChange(
                    SelfControlManager.ACTION_TYPE_SET_CONTEXT_BRAIN_ENABLED,
                    "",
                    String.valueOf(newVal),
                    newVal ? "Enable Smart Content Shield" : "Disable Smart Content Shield");
              }
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              refreshAllUi();
            }));

    TextView strictLabel = new TextView(activity);
    strictLabel.setText("Extra Blocked Topics (instant to add, cooldown to remove)");
    strictLabel.setTextSize(13f);
    strictLabel.setTypeface(null, android.graphics.Typeface.BOLD);
    strictLabel.setPadding(0, 12, 0, 4);
    sc.body.addView(strictLabel);

    final EditText strictInput =
        SelfControlDialogUi.createStyledInput(
            activity, "e.g. gambling, dating, ecchi (comma/newline)", strictRaw);
    strictInput.setMinLines(2);
    sc.body.addView(strictInput);

    TextView notesLabel = new TextView(activity);
    notesLabel.setText("Safe Context Exceptions (cooldown to add)");
    notesLabel.setTextSize(13f);
    notesLabel.setTypeface(null, android.graphics.Typeface.BOLD);
    notesLabel.setPadding(0, 12, 0, 4);
    sc.body.addView(notesLabel);

    final EditText notesInput =
        SelfControlDialogUi.createStyledInput(
            activity, "e.g. medical oncology papers (comma/newline)", notesRaw);
    notesInput.setMinLines(2);
    sc.body.addView(notesInput);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("Smart Content Shield")
            .setView(sc.scrollView)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(
                "Save",
                (d, w) -> {
                  List<String> oldStrict = SelfControlManager.getBrainStrictTopics(activity);
                  List<String> newStrict =
                      ContextBrain.parseBrainRawToList(strictInput.getText().toString(), 80, 30);
                  String newStrictJoined = ContextBrain.joinBrainList(newStrict);
                  Set<String> oldStrictSet = new HashSet<>(oldStrict);
                  Set<String> newStrictSet = new HashSet<>(newStrict);
                  if (!oldStrictSet.equals(newStrictSet)) {
                    boolean isTight = newStrictSet.containsAll(oldStrictSet);
                    int delayMin =
                        SelfControlManager.getEffectiveDelayMinutesForAction(
                            activity, SelfControlManager.ACTION_TYPE_SET_BRAIN_STRICT_TOPICS, "");
                    if ((isTight && SelfControlManager.isInstantTighteningAllowed(activity))
                        || delayMin == 0) {
                      SelfControlManager.setBrainStrictTopicsDirect(activity, newStrictJoined);
                    } else {
                      confirmAndQueuePendingChange(
                          SelfControlManager.ACTION_TYPE_SET_BRAIN_STRICT_TOPICS,
                          "",
                          newStrictJoined,
                          "Update Smart Shield Blocked Topics");
                    }
                  }

                  List<String> oldNotes = SelfControlManager.getBrainAllowedContextNotes(activity);
                  List<String> newNotes =
                      ContextBrain.parseBrainRawToList(notesInput.getText().toString(), 100, 20);
                  String newNotesJoined = ContextBrain.joinBrainList(newNotes);
                  Set<String> oldNotesSet = new HashSet<>(oldNotes);
                  Set<String> newNotesSet = new HashSet<>(newNotes);
                  if (!oldNotesSet.equals(newNotesSet)) {
                    boolean isTight = oldNotesSet.containsAll(newNotesSet);
                    int delayMin =
                        SelfControlManager.getEffectiveDelayMinutesForAction(
                            activity, SelfControlManager.ACTION_TYPE_SET_BRAIN_CONTEXT_NOTES, "");
                    if ((isTight && SelfControlManager.isInstantTighteningAllowed(activity))
                        || delayMin == 0) {
                      SelfControlManager.setBrainAllowedContextNotesDirect(activity, newNotesJoined);
                    } else {
                      confirmAndQueuePendingChange(
                          SelfControlManager.ACTION_TYPE_SET_BRAIN_CONTEXT_NOTES,
                          "",
                          newNotesJoined,
                          "Add Safe Context Exceptions");
                    }
                  }
                  refreshAllUi();
                })
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showAppProtectionTiersHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    Set<String> exemptApps = SelfControlManager.getKeywordExemptPackages(activity);
    Set<String> customFull = SelfControlManager.getCustomTierFullScanPackages(activity);
    Set<String> customWeb = SelfControlManager.getCustomTierWebOnlyPackages(activity);
    boolean smartInject = SelfControlManager.isSmartWebViewEnforcementEnabled(activity);
    boolean blockAllInApp = SelfControlManager.isBlockInAppBrowsersEnabled(activity);
    Set<String> targetedWeb = SelfControlManager.getBlockedInAppWebViewPackages(activity);
    int overrideCount = exemptApps.size() + customFull.size() + customWeb.size();

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "How App Shield Modes & Per-App Tiers Work",
            "• Smart Shield (Recommended): Full-scans browsers & social/chat apps; everyday apps check links & mini-browsers only.\n"
                + "• Strict Shield: Full-scans every app device-wide except your Trusted Exempt list.\n"
                + "• Trusted Exempt Tier: Skips 100% of Accessibility screen & in-app WebView scanning for chosen safe apps (Chromium/WebView URLBlocklist for Adult Pack & custom URLs still runs at the OS layer when Smart WebView Enforcement is active)."));

    final AlertDialog[] dlgRef = new AlertDialog[1];

    int currentMode = SelfControlManager.getAppShieldMode(activity);
    boolean isStrict = (currentMode == SelfControlManager.APP_SHIELD_MODE_STRICT);
    String modeLabel =
        isStrict ? "🔒 Strict Shield (Scan Everything)" : "🛡️ Smart Shield (Recommended)";

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🛡️ Protection Mode & Per-App Tiers",
            modeLabel
                + " • "
                + overrideCount
                + " per-app override(s) — tap to switch Smart/Strict or assign apps to Full Scan, Links-Only, or Trusted Exempt.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showAppShieldModeDialog(activity);
            }));

    String webSummary =
        blockAllInApp
            ? "Severe: Close ALL"
            : (!targetedWeb.isEmpty()
                ? (targetedWeb.size() + " apps closed + Filter others")
                : (smartInject ? "Filter Inside (Recommended)" : "Off"));
    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🌐 In-App Mini-Browser Rules (" + webSummary + ")",
            "Choose whether embedded app mini-browsers are filtered inside or force-closed per app.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showInAppWebViewShieldDialog();
            }));

    int uncatTier = SelfControlManager.getDefaultUncategorizedTier(activity);
    String uncatLabel =
        uncatTier == SelfControlManager.APP_TIER_FULL_SCAN
            ? "🔴 Full Screen Scan"
            : "🟡 Links & Mini-Browsers Only";
    String uncatSummary =
        isStrict
            ? "Smart Shield setting only — currently overridden by Strict Shield (Strict already Full-Scans every non-exempt app). Tap to configure fallback for Smart Shield."
            : ("Smart Shield Only: Applies when Android doesn't tag a newly installed app (currently: "
                + uncatLabel
                + ").");
    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "⚙️ Default for New / Uncategorized Apps" + (isStrict ? " (Smart Mode Only)" : ""),
            uncatSummary,
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showDefaultUncategorizedTierDialog(activity);
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "📱 Trusted Apps Exempt from Text Scanner ("
                + (exemptApps.isEmpty() ? "Default safe apps" : (exemptApps.size() + " custom"))
                + ")",
            "Turn off blocked-word scanning completely inside trusted note, PDF, email, or work apps (Docs, Acrobat, Gmail, Termux).",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showKeywordExemptAppsPicker();
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("📱 App Shield & Trusted Apps")
            .setView(sc.scrollView)
            .setPositiveButton("Done", (d, w) -> refreshAllUi())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showWhitelistAndExceptionsHubDialog() {
    showBuiltinPackExceptionsDialog();
  }

  private void showInAppWebViewShieldDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean smartInject = SelfControlManager.isSmartWebViewEnforcementEnabled(activity);
    boolean blockInApp = SelfControlManager.isBlockInAppBrowsersEnabled(activity);
    Set<String> targeted = SelfControlManager.getBlockedInAppWebViewPackages(activity);

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Embedded Mini-Browsers (WebViews)",
            "Many apps open web links inside an internal mini-browser instead of Chrome or Edge. Pick the right protection level:"));

    final AlertDialog[] dlgRef = new AlertDialog[1];

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "1. Filter Embedded Mini-Browsers Safely (Recommended)",
            "Keeps logins/OAuth working while enforcing your URL Blocklist, SafeSearch & keyword shields inside mini-browsers.",
            smartInject,
            (sw, newVal) -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleBrowserPolicyToggle(
                  SelfControlManager.getSmartWebViewEnforcementKey(),
                  getString(R.string.self_control_smart_webview_title),
                  newVal);
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "⭐ 2. Force-Close Mini-Browsers in Specific Apps",
            (targeted.isEmpty()
                    ? "None selected yet — recommended balanced way to force social/chat links out to your filtered main browser."
                    : (targeted.size() + " app(s) active — tap to add or remove apps.")),
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showBlockedInAppWebViewAppsPicker();
            }));

    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "⚠️ 3. Severe: Force-Close ALL Mini-Browsers Globally",
            "Only for severe bypass struggles: immediately backs out of EVERY in-app mini-browser across all apps (may break app logins).",
            blockInApp,
            (sw, newVal) -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleBrowserPolicyToggle(
                  SelfControlManager.getBlockInAppBrowsersKey(),
                  getString(R.string.self_control_block_in_app_browsers_title),
                  newVal);
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🌐 In-App Mini-Browser Rules (WebViews)")
            .setView(sc.scrollView)
            .setPositiveButton("Done", (d, w) -> refreshAllUi())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  public void showBlockActionFeedbackAndAuditLogDialog() {
    showBlockedEventsLogDialog();
  }

  private void showBlockPageDelayConfigDialog() {
    showBlockPageDelayConfigDialog(getActivity(), this::refreshAllUi);
  }

  static void showBlockPageDelayConfigDialog(Activity activity, Runnable onChanged) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final int currentSec = SelfControlManager.getBlockPageBaseDelaySeconds(activity);
    final int[] presetValues = {1, 2, 3, 5, 10, 15, 30};
    String[] titles = new String[presetValues.length + 1];
    String[] subtitles = new String[presetValues.length + 1];
    int selectedIdx = presetValues.length;
    for (int i = 0; i < presetValues.length; i++) {
      int sec = presetValues[i];
      int trapFirst = Math.max(sec * 2, 5);
      if (sec == currentSec) {
        selectedIdx = i;
      }
      titles[i] =
          sec
              + "s Base Wait"
              + (sec == SelfControlManager.DEFAULT_BLOCK_PAGE_BASE_DELAY_SECONDS ? " (Default)" : "");
      subtitles[i] =
          "Standard: "
              + sec
              + "s / "
              + (sec * 2)
              + "s / "
              + (sec * 3)
              + "s…  |  🟠 Trap: "
              + trapFirst
              + "s / "
              + (trapFirst * 2)
              + "s…";
    }
    titles[presetValues.length] = "✏️ Custom Seconds (1–120s)";
    subtitles[presetValues.length] = "Current: " + currentSec + "s — enter any duration 1 to 120s.";

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        "⏱️ Mandatory Block Page Wait",
        "Controls how long you must pause before tapping 'Go Back Safely' on full-screen Block Pages:",
        titles,
        subtitles,
        selectedIdx,
        null,
        null,
        which -> {
          if (which < presetValues.length) {
            applyOrQueueBlockPageDelaySeconds(activity, presetValues[which], onChanged);
          } else {
            showCustomBlockPageDelayInputDialog(activity, currentSec, onChanged);
          }
        });
  }

  private static void showCustomBlockPageDelayInputDialog(
      Activity activity, int currentSec, Runnable onChanged) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    EditText input = new EditText(activity);
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    input.setText(String.valueOf(currentSec));
    input.setSelection(input.getText().length());
    input.setHint("Seconds between 1 and 120");
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    LinearLayout wrap = new LinearLayout(activity);
    wrap.setOrientation(LinearLayout.VERTICAL);
    wrap.setPadding(pad, pad / 2, pad, pad / 4);
    TextView msg = new TextView(activity);
    msg.setText(
        "Enter base wait in seconds (1–120s). Repeat attempts multiply this wait automatically, and Orange Trap Boxes start at max(2x, 5s). Reducing the delay waits for your Self-Control cooldown.");
    msg.setTextSize(12.5f);
    msg.setPadding(0, 0, 0, pad / 3);
    wrap.addView(msg);
    wrap.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle("Custom Block Page Wait (Seconds)")
        .setView(wrap)
        .setPositiveButton(
            "Save",
            (d, w) -> {
              String raw = input.getText().toString().trim();
              try {
                int parsed = Integer.parseInt(raw);
                applyOrQueueBlockPageDelaySeconds(activity, parsed, onChanged);
              } catch (NumberFormatException e) {
                Toast.makeText(activity, "Enter a valid number (1–120).", Toast.LENGTH_SHORT).show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private static void applyOrQueueBlockPageDelaySeconds(
      Activity activity, int requestedSec, Runnable onChanged) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int currentSec = SelfControlManager.getBlockPageBaseDelaySeconds(activity);
    int targetSec = SelfControlManager.clampBlockPageBaseDelaySeconds(requestedSec);
    if (targetSec == currentSec) {
      Toast.makeText(
              activity, "Block Page wait is already " + targetSec + "s.", Toast.LENGTH_SHORT)
          .show();
      return;
    }
    boolean tightening = SelfControlManager.isBlockPageDelayTightening(currentSec, targetSec);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BLOCK_PAGE_DELAY_SECONDS, "");

    if ((tightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBlockPageBaseDelaySecondsDirect(activity, targetSec);
      Toast.makeText(
              activity,
              "Block Page mandatory wait set to " + targetSec + "s base (escalating).",
              Toast.LENGTH_SHORT)
          .show();
      if (onChanged != null) onChanged.run();
    } else {
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_BLOCK_PAGE_DELAY_SECONDS,
          SelfControlManager.ACTION_TYPE_SET_BLOCK_PAGE_DELAY_SECONDS,
          "",
          Integer.toString(targetSec),
          "Set Block Page Mandatory Wait to " + targetSec + "s");
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
      if (onChanged != null) onChanged.run();
    }
  }

  private void showCustomizeBuiltinPackDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final String[] titles = {
      "Adult Websites & Domain Stems",
      "Performer Names & Explicit Phrases",
      "Web Proxies, Mirrors & Cloud Browsers",
      "AI-NSFW, Deepfake & Undress Generators",
      "Anonymous Social Viewers"
    };
    final String[] subs = {
      "~8,900 explicit websites & domains",
      "~9,700 explicit terms & performer names",
      "~6,700 web proxies & circumvention mirrors",
      "AI nudify & deepfake tools",
      "Imginn, Sotwe, TwStalker, Nitter, etc."
    };
    final boolean[] originalChecked = {
      SelfControlManager.isPackSubAdultDomainsEnabled(activity),
      SelfControlManager.isPackSubPerformersEnabled(activity),
      SelfControlManager.isPackSubProxiesEnabled(activity),
      SelfControlManager.isPackSubAiNsfwEnabled(activity),
      SelfControlManager.isPackSubAnonViewersEnabled(activity)
    };
    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (int i = 0; i < titles.length; i++) {
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(titles[i], subs[i], originalChecked[i]));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        getString(R.string.self_control_customize_pack_title),
        "Choose which built-in protection packs stay enforced:",
        false,
        entries,
        "Save Categories",
        null,
        null,
        checked -> {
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
        });
  }

  private void showBuiltinPackExceptionsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "How This Whitelist Works",
            "Type anything you want to keep allowed (separated by commas or new lines):\n"
                + "• Whole website:  wikipedia.org\n"
                + "• One section of a site:  reddit.com/r/learnprogramming  (opens even if reddit.com is blocked)\n"
                + "• One exact video or page:  youtube.com/watch?v=...\n"
                + "• Word blocked by mistake:  chicken breast, ualberta.ca  (unblocks false alarms)\n\n"
                + "💡 Block everything except this list: Put  *  in Blocked Websites, then list only the sites you want here."));

    final boolean[] skipKeywordsState = {
      SelfControlManager.isAllowlistExemptsKeywordsEnabled(activity)
    };
    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "Skip Blocked-Word Checks on Allowed Pages",
            "ON: Allowed websites and pages won't be scanned for blocked words (warning: bad searches on allowed Google/Reddit would also be skipped).\nOFF: Allowed websites stay open, but blocked words on the page still trigger unless added below.",
            skipKeywordsState[0],
            (btn, isChecked) -> {
              btn.setChecked(isChecked);
              skipKeywordsState[0] = isChecked;
            }));

    final EditText input =
        SelfControlDialogUi.createStyledInput(
            activity,
            "e.g. wikipedia.org, reddit.com/r/learnprogramming, youtube.com/watch?v=..., ualberta.ca",
            SelfControlManager.getBuiltinPackExceptionsRaw(activity));
    input.setMinLines(4);
    sc.body.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle("✅ Allowed Websites, Pages & Ignored Words")
        .setView(sc.scrollView)
        .setNeutralButton(
            "📋 Check Log",
            (dialog, which) -> showBlockedEventsLogDialog())
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              boolean prevSkipKw = SelfControlManager.isAllowlistExemptsKeywordsEnabled(activity);
              boolean wantSkipKw = skipKeywordsState[0];
              if (wantSkipKw != prevSkipKw) {
                requestUpdateAllowlistExemptsKeywords(wantSkipKw);
              }
              String oldRaw = SelfControlManager.getBuiltinPackExceptionsRaw(activity).trim();
              String newRaw = input.getText().toString().trim();
              Set<String> oldSet = SelfControlManager.getBuiltinPackExceptionsSet(activity);
              Set<String> newSet = new HashSet<>();
              for (String part : newRaw.split("[,\\n\\r]+")) {
                if (!part.trim().isEmpty()) {
                  newSet.add(part.trim().toLowerCase(Locale.ROOT));
                }
              }
              if (!newRaw.equals(oldRaw) || !oldSet.equals(newSet)) {
                // Tightening = removing exceptions (oldSet contains all of newSet)
                boolean isTightening = oldSet.containsAll(newSet);
                boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
                int delayMin =
                    SelfControlManager.getEffectiveDelayMinutesForAction(
                        activity, SelfControlManager.ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS, "");

                if ((isTightening && instantAllowed) || delayMin == 0) {
                  SelfControlManager.setBuiltinPackExceptionsDirect(activity, newRaw);
                  Toast.makeText(activity, "Whitelist updated", Toast.LENGTH_SHORT).show();
                } else {
                  String pendingTitle =
                      SelfControlManager.buildDescriptivePendingTitle(
                          getString(R.string.self_control_pending_pack_exceptions),
                          "Allow in Whitelist",
                          oldSet,
                          newSet,
                          null);
                  SelfControlManager.queuePendingChange(
                      activity,
                      SelfControlManager.ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS,
                      SelfControlManager.ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS,
                      "",
                      newRaw,
                      pendingTitle);
                  Toast.makeText(
                          activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                      .show();
                }
              }
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void handleLockAccessibilityToggle(boolean enable) {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setLockAccessibilityInSettingsDirect(activity, enable);
      SelfControlManager.getPrefs(activity)
          .edit()
          .putBoolean(PREF_A11Y_SETTINGS_LOCK_BOOTSTRAPPED, true)
          .apply();
      Toast.makeText(
              activity,
              enable
                  ? "CoreDPC Accessibility service entry locked in Settings"
                  : "CoreDPC Accessibility lock disabled",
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

  private void handleDisableAccessibilityServiceRequest() {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE, "");
    if (delayMin == 0) {
      new AlertDialog.Builder(activity)
          .setTitle("Disable CoreDPC Accessibility Service?")
          .setMessage(
              "This turns off CoreDPC's Accessibility Service and stops auto-recovery until you turn it back on. Screen keyword filtering and Settings anti-tamper shields will pause while disabled.")
          .setPositiveButton(
              "Disable",
              (d, w) -> {
                if (!isHostAlive(activity)) {
                  return;
                }
                boolean ok = SelfControlManager.disableAccessibilityGuardServiceDirect(activity);
                if (ok) {
                  Toast.makeText(
                          activity,
                          "CoreDPC Accessibility Service disabled",
                          Toast.LENGTH_SHORT)
                      .show();
                } else {
                  Toast.makeText(
                          activity,
                          "Settings lock unlocked — disable CoreDPC in Android Accessibility Settings",
                          Toast.LENGTH_LONG)
                      .show();
                  try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                  } catch (Exception e) {
                    Log.w(TAG, "Failed opening accessibility settings activity", e);
                  }
                }
                refreshAllUi();
              })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE,
          "",
          "true",
          "Disable CoreDPC Accessibility Service & Auto-Recovery");
    }
  }

  private void handleLockAccessibilityInstalledAppsToggle(boolean enable) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_LOCK_A11Y_INSTALLED_APPS, "");

    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setLockAccessibilityInstalledAppsDirect(context, enable);
      Toast.makeText(
              context,
              enable
                  ? "'Installed Apps' Accessibility submenu locked in Settings"
                  : "'Installed Apps' Accessibility submenu unlocked",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_LOCK_A11Y_INSTALLED_APPS,
          "",
          Boolean.toString(enable),
          (enable ? "Lock" : "Unlock") + " Entire 'Installed Apps' Accessibility Submenu");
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
                  ? "All Special App Access screens locked in Android Settings"
                  : "Special App Access screen locks disabled",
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

  private void appendSpecialAccessLockControls(
      Activity activity, LinearLayout root, AlertDialog[] dlgRef, Runnable onReturnToHub) {
    Set<String> lockedSpecial = SelfControlManager.getLockedSpecialPermissions(activity);
    int total = SelfControlManager.ALL_SPECIAL_PERMISSION_KEYS.length;
    boolean specialLocked = !lockedSpecial.isEmpty();
    String statusDesc =
        specialLocked
            ? ("Active: "
                + lockedSpecial.size()
                + "/"
                + total
                + " categories locked — tap to Lock All, Unlock All, pick categories, or read OEM Element Picker tips.")
            : "Off — tap to lock Usage Access, Overlay, Device Admin & other Special Access screens across OEMs, or learn OEM Element Picker per-app targeting.";
    root.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🔒 Special App Access Locks (" + lockedSpecial.size() + "/" + total + ")",
            statusDesc,
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showGranularSpecialPermissionsDialog(onReturnToHub);
            }));
  }

  private void showGranularSpecialPermissionsDialog(Runnable onReturnToHub) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] keys = SelfControlManager.ALL_SPECIAL_PERMISSION_KEYS;
    String[] labels = {
      "Special App Access Main Hub",
      "Usage Data Access",
      "Appear on Top / Display Over Other Apps",
      "Device Admin Apps",
      "Alarms & Reminders",
      "Modify System Settings",
      "Notification Access",
      "All Files Access & Install Unknown Apps"
    };
    String[] subs = {
      "Blocks the top-level Special App Access menu.",
      "Protects Screen Time & App Shield stats permission.",
      "Prevents revoking overlay banners & block pages.",
      "Blocks deactivating Device Admin screens.",
      "Keeps scheduled wake/timer permissions intact.",
      "Blocks revoking system setting modification access.",
      "Protects notification listener permissions.",
      "Locks All Files & Unknown Sources Special Access screens."
    };
    Set<String> current = new HashSet<>(SelfControlManager.getLockedSpecialPermissions(activity));
    final Set<String> working = new HashSet<>(current);

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    final AlertDialog[] dlgRef = new AlertDialog[1];

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "ℹ️ OEM Element Picker vs Category Lock Guide",
            "How to lock just ONE app toggle (Samsung One UI / Xiaomi HyperOS / Pixel) vs blocking an entire Special Access screen.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showSpecialAccessLockInfoDialog(() -> showGranularSpecialPermissionsDialog(onReturnToHub));
            }));

    boolean allLocked = working.size() >= keys.length;
    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            allLocked ? "🔓 Quick Action: Unlock All Special Access Screens" : "🔒 Quick Action: Lock All 8 Special Access Screens",
            allLocked
                ? "Unlocks all categories at once (subject to cooldown delay)."
                : "Immediately locks all Special App Access menus & lists across Android Settings.",
            !allLocked,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              handleLockSpecialAccessToggle(!allLocked, onReturnToHub);
            }));

    for (int i = 0; i < keys.length; i++) {
      final String k = keys[i];
      sc.body.addView(
          SelfControlDialogUi.createSwitchCard(
              activity,
              labels[i],
              subs[i],
              working.contains(k),
              (sw, checked) -> {
                sw.setChecked(checked);
                if (checked) {
                  working.add(k);
                } else {
                  working.remove(k);
                }
              }));
    }

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🔒 Special App Access Locks")
            .setView(sc.scrollView)
            .setPositiveButton(
                "Save",
                (d, w) -> {
                  if (working.equals(current)) {
                    SelfControlManager.removePendingChange(
                        activity, SelfControlManager.ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS);
                    if (onReturnToHub != null) onReturnToHub.run();
                    return;
                  }
                  boolean isTightening = SelfControlManager.isSetTightening(current, working);
                  boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
                  int delayMin =
                      SelfControlManager.getEffectiveDelayMinutesForAction(
                          activity,
                          SelfControlManager.ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS,
                          "");
                  if ((isTightening && instantAllowed) || delayMin == 0) {
                    SelfControlManager.setLockedSpecialPermissionsDirect(activity, working);
                    Toast.makeText(
                            activity,
                            "Locked special permissions updated ("
                                + working.size()
                                + "/"
                                + keys.length
                                + ")",
                            Toast.LENGTH_SHORT)
                        .show();
                    refreshAllUi();
                    if (onReturnToHub != null) onReturnToHub.run();
                  } else {
                    String csvStr = TextUtils.join(",", working);
                    confirmAndQueuePendingChange(
                        SelfControlManager.ACTION_TYPE_SET_LOCKED_SPECIAL_PERMISSIONS,
                        "",
                        csvStr,
                        "Update Locked Special App Access Categories ("
                            + working.size()
                            + "/"
                            + keys.length
                            + ")");
                  }
                })
            .setNegativeButton(
                "Back",
                (d, w) -> {
                  if (onReturnToHub != null) onReturnToHub.run();
                })
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showSpecialAccessLockInfoDialog(Runnable onBack) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String infoText =
        "🔒 CATEGORY LOCKS vs 🎯 PER-APP OEM ELEMENT PICKER\n\n"
            + "• Why Special Access screens need care:\n"
            + "On Samsung One UI, Xiaomi HyperOS, and Stock Pixel, Special App Access screens (Usage Data Access, Appear on Top, Notification Access, Device Admin, Alarms, Modify System Settings) place switches directly on the app list.\n\n"
            + "• Option A — Quick Category Lock (Here):\n"
            + "Leave the whole list open OR lock specific categories here so Settings auto-ejects whenever you enter Usage Access, Overlay, Device Admin, etc. Note: Turn OFF temporarily when installing a brand-new app that needs Overlay/Usage permissions.\n\n"
            + "• Option B — Precision Single-Row OEM Element Picker:\n"
            + "Want Usage Access or Appear on Top usable for other apps while ONLY locking CoreDPC / your Companion App's switch?\n"
            + "1. Keep all categories OFF here except what you want.\n"
            + "2. Open Shields → Custom UI & Webpage Element Blocker → Capture Floating Element Picker.\n"
            + "3. Walk into Settings → Special App Access → e.g. Usage data access, tap Target UI, and tap specifically on CoreDPC's row/switch! CoreDPC extracts that row's OEM view-id/bounds and guards ONLY that row (recommended for Pixel & Samsung One UI 6+/7+).\n"
            + "• Note on Xiaomi HyperOS / Older MIUI: MIUI often nests dynamic RecyclerView rows without unique IDs per app, so locking the specific category here is much stronger on HyperOS.";
    new AlertDialog.Builder(activity)
        .setTitle("ℹ️ Special Access & OEM Picker Guide")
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
    Set<String> originalExempt =
        new HashSet<>(SelfControlManager.getKeywordExemptPackages(activity));

    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (String pkg : allPkgs) {
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              SelfControlManager.getAppLabel(activity, pkg), pkg, originalExempt.contains(pkg)));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        "📱 Trusted Apps Exempt from Text Scanner",
        "Checked apps completely skip keyword & link scanning (great for Docs, PDF viewers, notes, or coding tools). Banking & IPN apps (like InstaPay) check whether Accessibility is enabled system-wide — for those, use 'Banking / Sensitive Apps (Auto-Pause A11y)' instead.",
        true,
        entries,
        "Save Exempt Apps",
        "✨ Auto-Add Study Apps",
        () -> {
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
          Set<String> merged = new HashSet<>(originalExempt);
          merged.addAll(recommended);
          confirmBrowserExemptionIfNeeded(
              activity,
              originalExempt,
              merged,
              () -> saveOrQueueKeywordExemptApps(activity, originalExempt, merged));
        },
        checked -> {
          Set<String> currentExempt = new HashSet<>();
          for (int i = 0; i < allPkgs.size(); i++) {
            if (checked[i]) {
              currentExempt.add(allPkgs.get(i));
            }
          }
          confirmBrowserExemptionIfNeeded(
              activity,
              originalExempt,
              currentExempt,
              () -> saveOrQueueKeywordExemptApps(activity, originalExempt, currentExempt));
        });
  }

  private void confirmBrowserExemptionIfNeeded(
      Activity activity, Set<String> origExempt, Set<String> newExempt, Runnable proceed) {
    if (!isHostAlive(activity)) {
      return;
    }
    List<String> newlyExemptedBrowsers = new ArrayList<>();
    if (newExempt != null) {
      for (String pkg : newExempt) {
        if (SelfControlManager.isBrowserPackage(pkg)
            && (origExempt == null || !origExempt.contains(pkg))) {
          newlyExemptedBrowsers.add(SelfControlManager.getAppLabel(activity, pkg));
        }
      }
    }
    if (newlyExemptedBrowsers.isEmpty()) {
      proceed.run();
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("⚠️ Exempting Web Browser")
        .setMessage(
            "You are placing web browser(s) into Tier 3 (Trusted Exempt):\n• "
                + TextUtils.join("\n• ", newlyExemptedBrowsers)
                + "\n\nThis disables Accessibility URL, keyword, SafeSearch, Shorts, and Element scanning inside those browser(s). Only Private DNS and Chromium Managed Policies will remain active.\n\nYour cooldown rules still apply. Continue anyway?")
        .setPositiveButton("Exempt Anyway", (d, w) -> proceed.run())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void saveOrQueueKeywordExemptApps(
      Activity activity, Set<String> originalExempt, Set<String> currentExempt) {
    saveOrQueueKeywordExemptApps(activity, originalExempt, currentExempt, true);
  }

  private int saveOrQueueKeywordExemptApps(
      Activity activity,
      Set<String> originalExempt,
      Set<String> currentExempt,
      boolean showFeedbackToast) {
    if (!isHostAlive(activity)) {
      return POLICY_ACTION_NOOP;
    }
    Set<String> sanitizedExempt =
        currentExempt != null ? new HashSet<>(currentExempt) : new HashSet<>();
    if (originalExempt != null && originalExempt.equals(sanitizedExempt)) {
      SelfControlManager.removePendingChange(
          activity, SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES);
      refreshAllUi();
      return POLICY_ACTION_NOOP;
    }
    boolean isTightening =
        originalExempt != null && originalExempt.containsAll(sanitizedExempt);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES, "");
    String raw = TextUtils.join(",", sanitizedExempt);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setKeywordExemptPackagesDirect(activity, sanitizedExempt);
      if (showFeedbackToast) {
        Toast.makeText(
                activity,
                "Safe app exemptions updated (" + sanitizedExempt.size() + " apps)",
                Toast.LENGTH_SHORT)
            .show();
      }
      refreshAllUi();
      return POLICY_ACTION_APPLIED;
    }
    String pendingTitle =
        SelfControlManager.buildDescriptivePendingTitle(
            getString(R.string.self_control_pending_keyword_exempt),
            "Exempt from Keyword Scanner",
            originalExempt,
            sanitizedExempt,
            pkg -> SelfControlManager.getAppLabel(activity, pkg));
    SelfControlManager.queuePendingChange(
        activity,
        SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES,
        SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES,
        "",
        raw,
        pendingTitle);
    if (showFeedbackToast) {
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
    return POLICY_ACTION_QUEUED;
  }

  private String getBankingA11yPauseCardSubtitle(Activity activity) {
    Set<String> pkgs = SelfControlManager.getBankingA11yPausePackages(activity);
    if (SelfControlManager.isBankingA11yPauseActive(activity)) {
      String activePkg = SelfControlManager.getActiveBankingA11yPausePackage(activity);
      return "⏸️ Currently paused for "
          + SelfControlManager.getAppLabel(activity, activePkg)
          + " — tap to manage or resume";
    }
    StringBuilder sb = new StringBuilder();
    sb.append(
        pkgs.isEmpty()
            ? "None selected (use for InstaPay & banking/IPN apps)"
            : (pkgs.size() + " app(s) configured"));
    if (!SelfControlManager.canUseBankingA11yPause(activity)) {
      sb.append(" • Needs permissions");
    }
    return sb.toString();
  }

  private String formatOtherA11yServiceNames(Activity activity, List<String> components) {
    if (components == null || components.isEmpty()) {
      return "";
    }
    List<String> names = new ArrayList<>();
    for (String comp : components) {
      if (TextUtils.isEmpty(comp)) {
        continue;
      }
      int slashIdx = comp.indexOf('/');
      String pkg = slashIdx > 0 ? comp.substring(0, slashIdx).trim() : comp.trim();
      String label = SelfControlManager.getAppLabel(activity, pkg);
      if (!names.contains(label)) {
        names.add(label);
      }
    }
    return TextUtils.join(", ", names);
  }

  private void showBankingA11yPauseHubDialog() {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    Set<String> approved = SelfControlManager.getBankingA11yPausePackages(activity);
    boolean hasWriteSecure = SelfControlManager.hasWriteSecureSettingsPermission(activity);
    boolean hasUsageStats = SelfControlManager.hasUsageStatsPermission(activity);
    boolean activePause = SelfControlManager.isBankingA11yPauseActive(activity);
    boolean pauseAll = SelfControlManager.isBankingA11yPauseAllServicesEnabled(activity);
    List<String> otherServices = SelfControlManager.getOtherEnabledAccessibilityServices(activity);
    String otherNames = formatOtherA11yServiceNames(activity, otherServices);

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Seamless Banking / Sensitive Apps Mode",
            "Banking & IPN apps (like InstaPay) check Accessibility on startup and block or crash if an active service is detected.\n\n"
                + "• Approved apps pause CoreDPC's Accessibility Service and restore it automatically on exit, screen off, or after 10 min max.\n"
                + "• For strict apps that crash before a home-screen tap finishes unbinding, pin a 📌 Safe Shortcut to your Home screen — it unbinds Accessibility BEFORE launching the app.\n"
                + "• You can also toggle pausing other enabled services (such as Alarmy) below if needed."));

    if (!hasWriteSecure || !hasUsageStats) {
      StringBuilder missing = new StringBuilder();
      if (!hasWriteSecure) {
        missing.append("• WRITE_SECURE_SETTINGS (grant via 1-line ADB setup in Accessibility Guard)\n");
      }
      if (!hasUsageStats) {
        missing.append("• Usage Access (grant in Settings → Special app access → Usage access)\n");
      }
      sc.body.addView(
          SelfControlDialogUi.createWarnBanner(
              activity,
              "⚠️ Missing Required Permission(s)",
              "Auto-pause & auto-resume require both permissions:\n" + missing.toString().trim()));
    }

    final AlertDialog[] dlgRef = new AlertDialog[1];

    if (activePause) {
      String activePkg = SelfControlManager.getActiveBankingA11yPausePackage(activity);
      sc.body.addView(
          SelfControlDialogUi.createActionCard(
              activity,
              "🛡️ Resume Accessibility Guard Now",
              "Currently paused for " + SelfControlManager.getAppLabel(activity, activePkg),
              true,
              () -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                SelfControlManager.endBankingA11yPause(activity, "Manual resume");
                Toast.makeText(activity, "Accessibility Guard resumed!", Toast.LENGTH_SHORT).show();
                refreshAllUi();
              }));
    }

    String pauseAllSub =
        pauseAll
            ? ("ON — pauses CoreDPC and all other accessibility services while in a banking app, then restores them on exit."
                + (otherNames.isEmpty() ? "" : "\nCurrently enabled: " + otherNames))
            : ("OFF (Default) — pauses ONLY CoreDPC's Accessibility Service; turn ON if an app still rejects other enabled services."
                + (otherNames.isEmpty()
                    ? ""
                    : "\nDetected other enabled: " + otherNames));
    sc.body.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            "🔇 Also Pause Other Accessibility Services",
            pauseAllSub,
            pauseAll,
            (sw, isChecked) -> {
              boolean isTightening = !isChecked;
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity,
                      SelfControlManager.ACTION_TYPE_SET_BANKING_A11Y_PAUSE_ALL_SERVICES,
                      "");
              if ((isTightening && instantAllowed) || delayMin == 0) {
                SelfControlManager.setBankingA11yPauseAllServicesEnabledDirect(activity, isChecked);
                sw.setChecked(isChecked);
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                showBankingA11yPauseHubDialog();
              } else {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                confirmAndQueuePendingChange(
                    SelfControlManager.ACTION_TYPE_SET_BANKING_A11Y_PAUSE_ALL_SERVICES,
                    "",
                    Boolean.toString(isChecked),
                    isChecked
                        ? "Allow Banking Auto-Pause to Pause Other Accessibility Services"
                        : "Stop Banking Auto-Pause from Pausing Other Accessibility Services");
              }
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "✏️ Select Banking / Sensitive Apps (" + approved.size() + ")",
            "Choose banking or IPN apps allowed to temporarily pause CoreDPC's Accessibility Guard while in use.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showBankingA11yPauseAppsPicker();
            }));

    boolean canPinShortcuts = false;
    if (Build.VERSION.SDK_INT >= VERSION_CODES.O) {
      ShortcutManager sm = activity.getSystemService(ShortcutManager.class);
      canPinShortcuts = sm != null && sm.isRequestPinShortcutSupported();
    }

    List<String> sortedApproved = new ArrayList<>(approved);
    Collections.sort(
        sortedApproved,
        (a, b) ->
            SelfControlManager.getAppLabel(activity, a)
                .compareToIgnoreCase(SelfControlManager.getAppLabel(activity, b)));
    for (String pkg : sortedApproved) {
      String label = SelfControlManager.getAppLabel(activity, pkg);
      sc.body.addView(
          SelfControlDialogUi.createActionCard(
              activity,
              "🚀 Launch " + label + " (Pause Accessibility First)",
              "Pauses Accessibility & confirms unbind before opening " + pkg + " (auto-resumes on exit).",
              false,
              () -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                launchBankingAppWithPrePause(activity, pkg);
              }));
      if (canPinShortcuts) {
        sc.body.addView(
            SelfControlDialogUi.createActionCard(
                activity,
                "📌 Pin " + label + " (Safe) to Home Screen",
                "Adds a 1-tap Home shortcut that unbinds Accessibility first so "
                    + label
                    + " never crashes on launch.",
                false,
                () -> pinBankingSafeLaunchShortcut(activity, pkg)));
      }
    }

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🏦 Banking / Sensitive Apps (Auto-Pause A11y)")
            .setView(sc.scrollView)
            .setPositiveButton("Done", (d, w) -> refreshAllUi())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showBankingA11yPauseAppsPicker() {
    Activity activity = getActivity();
    if (!isHostAlive(activity)) {
      return;
    }
    Set<String> original = new HashSet<>(SelfControlManager.getBankingA11yPausePackages(activity));
    Set<String> candidateSet = new java.util.LinkedHashSet<>();
    for (String pkg : getLauncherPackageList(activity)) {
      if (SelfControlManager.isEligibleForBankingA11yPause(activity, pkg)
          || original.contains(pkg)) {
        candidateSet.add(pkg);
      }
    }
    List<String> allPkgs = new ArrayList<>(candidateSet);
    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (String pkg : allPkgs) {
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              SelfControlManager.getAppLabel(activity, pkg), pkg, original.contains(pkg)));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        "🏦 Select Banking / Sensitive Apps",
        "Approved apps automatically pause ONLY CoreDPC's Accessibility Service while open and restore it the instant you exit. Browsers, Settings & launchers are excluded.",
        true,
        entries,
        "Save Banking Apps",
        null,
        null,
        checked -> {
          Set<String> updated = new HashSet<>();
          for (int i = 0; i < allPkgs.size(); i++) {
            if (checked[i]) {
              updated.add(allPkgs.get(i));
            }
          }
          saveOrQueueBankingA11yPauseApps(activity, original, updated);
        });
  }

  private void saveOrQueueBankingA11yPauseApps(
      Activity activity, Set<String> original, Set<String> updated) {
    if (!isHostAlive(activity)) {
      return;
    }
    Set<String> sanitized = new HashSet<>();
    if (updated != null) {
      for (String p : updated) {
        if (SelfControlManager.isEligibleForBankingA11yPause(activity, p)) {
          sanitized.add(p);
        }
      }
    }
    if (original.equals(sanitized)) {
      SelfControlManager.removePendingChange(
          activity, SelfControlManager.ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES);
      refreshAllUi();
      return;
    }
    boolean isTightening = original.containsAll(sanitized);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES, "");
    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBankingA11yPausePackagesDirect(activity, sanitized);
      Toast.makeText(
              activity,
              "Banking auto-pause apps updated (" + sanitized.size() + " apps)",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
      return;
    }
    String raw = TextUtils.join(",", sanitized);
    String pendingTitle =
        SelfControlManager.buildDescriptivePendingTitle(
            "Allow Banking Auto-Pause Accessibility",
            "Allow Banking Auto-Pause",
            original,
            sanitized,
            pkg -> SelfControlManager.getAppLabel(activity, pkg));
    confirmAndQueuePendingChange(
        SelfControlManager.ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES,
        "",
        raw,
        pendingTitle);
  }

  private void launchBankingAppWithPrePause(Activity activity, String pkg) {
    if (!isHostAlive(activity) || TextUtils.isEmpty(pkg)) {
      return;
    }
    SelfControlManager.launchBankingAppSafelyAsync(activity, pkg, false);
  }

  private static Bitmap drawableToBitmap(Drawable drawable, int maxSizePx) {
    if (drawable == null) {
      return null;
    }
    if (drawable instanceof BitmapDrawable) {
      Bitmap bmp = ((BitmapDrawable) drawable).getBitmap();
      if (bmp != null) {
        return bmp;
      }
    }
    int width = drawable.getIntrinsicWidth();
    int height = drawable.getIntrinsicHeight();
    if (width <= 0 || height <= 0) {
      width = maxSizePx;
      height = maxSizePx;
    } else if (width > maxSizePx || height > maxSizePx) {
      float scale = Math.min((float) maxSizePx / width, (float) maxSizePx / height);
      width = Math.max(1, Math.round(width * scale));
      height = Math.max(1, Math.round(height * scale));
    }
    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(bitmap);
    drawable.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
    drawable.draw(canvas);
    return bitmap;
  }

  private void pinBankingSafeLaunchShortcut(Activity activity, String pkg) {
    if (!isHostAlive(activity) || TextUtils.isEmpty(pkg)) {
      return;
    }
    if (Build.VERSION.SDK_INT < VERSION_CODES.O) {
      Toast.makeText(activity, "Pinned shortcuts require Android 8.0+", Toast.LENGTH_SHORT).show();
      return;
    }
    ShortcutManager sm = activity.getSystemService(ShortcutManager.class);
    if (sm == null || !sm.isRequestPinShortcutSupported()) {
      Toast.makeText(
              activity,
              "Your launcher does not support pinned shortcuts — use 🚀 Launch here instead.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    String label = SelfControlManager.getAppLabel(activity, pkg);
    Intent shortcutIntent = new Intent(activity, PolicyManagementActivity.class);
    shortcutIntent.setAction(SelfControlManager.ACTION_BANKING_SAFE_LAUNCH);
    shortcutIntent.putExtra(SelfControlManager.EXTRA_BANKING_SAFE_LAUNCH_PKG, pkg);
    shortcutIntent.addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_NEW_DOCUMENT
            | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            | Intent.FLAG_ACTIVITY_NO_ANIMATION);

    Icon icon = null;
    try {
      Drawable appIcon = activity.getPackageManager().getApplicationIcon(pkg);
      Bitmap bmp = drawableToBitmap(appIcon, 192);
      if (bmp != null) {
        icon = Icon.createWithBitmap(bmp);
      }
    } catch (Exception ignored) {
    }
    if (icon == null) {
      try {
        Drawable selfIcon =
            activity.getPackageManager().getApplicationIcon(activity.getPackageName());
        Bitmap bmp = drawableToBitmap(selfIcon, 192);
        if (bmp != null) {
          icon = Icon.createWithBitmap(bmp);
        }
      } catch (Exception ignored) {
      }
    }

    ShortcutInfo.Builder builder =
        new ShortcutInfo.Builder(activity, "banking_safe_" + pkg)
            .setShortLabel(label + " (Safe)")
            .setLongLabel("Safe Launch " + label)
            .setIntent(shortcutIntent);
    if (icon != null) {
      builder.setIcon(icon);
    }

    boolean requested = sm.requestPinShortcut(builder.build(), null);
    if (requested) {
      Toast.makeText(
              activity,
              "Confirm on Home screen to pin '" + label + " (Safe)'.",
              Toast.LENGTH_LONG)
          .show();
    } else {
      Toast.makeText(
              activity,
              "Could not request pinned shortcut from current launcher.",
              Toast.LENGTH_SHORT)
          .show();
    }
  }

  private void showAppShieldModeDialog(Activity activity) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int curMode = SelfControlManager.getAppShieldMode(activity);
    boolean isStrict = (curMode == SelfControlManager.APP_SHIELD_MODE_STRICT);

    Set<String> customFull = SelfControlManager.getCustomTierFullScanPackages(activity);
    Set<String> customWeb = SelfControlManager.getCustomTierWebOnlyPackages(activity);
    Set<String> exempt = SelfControlManager.getKeywordExemptPackages(activity);
    int overrideCount = customFull.size() + customWeb.size() + exempt.size();

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Choose Shield Mode + Per-App Tiers",
            "Pick Smart Balanced or Strict All-App Scan below. Your per-app tier overrides (Full Scan / Links-Only / Trusted Exempt) always take priority inside whichever mode you choose."));

    final AlertDialog[] dlgRef = new AlertDialog[1];

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            (!isStrict ? "✅ " : "") + "🛡️ Smart Shield (Recommended)",
            "Browsers & high-risk social apps get Full Scan; everyday apps (Notes, Email, Banking) check links & mini-browsers safely with zero false-positives.",
            !isStrict,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              saveOrQueueAppShieldMode(activity, SelfControlManager.APP_SHIELD_MODE_SMART);
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            (isStrict ? "✅ " : "") + "🔒 Strict Shield (Scan Everything)",
            "Every app device-wide gets full keyword, adult-term, and link scanning (except apps explicitly added to your Trusted Exempt tier below).",
            isStrict,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              saveOrQueueAppShieldMode(activity, SelfControlManager.APP_SHIELD_MODE_STRICT);
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "📱 Customize Scan Level Per App (" + overrideCount + " overrides)",
            "Add or move any app into 🔴 Full Scan ("
                + customFull.size()
                + "), 🟡 Links-Only ("
                + customWeb.size()
                + "), or 🟢 Trusted Exempt ("
                + exempt.size()
                + " — skips Screen & WebView text scanner).",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showManageAppTiersDialog(activity);
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🛡️ Select App Shield Protection Mode")
            .setView(sc.scrollView)
            .setNegativeButton("Back", (d, w) -> showAppProtectionTiersHubDialog())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void saveOrQueueAppShieldMode(Activity activity, int newMode) {
    int curMode = SelfControlManager.getAppShieldMode(activity);
    if (curMode == newMode) {
      showAppProtectionTiersHubDialog();
      return;
    }
    boolean isTightening = (newMode == SelfControlManager.APP_SHIELD_MODE_STRICT);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_APP_SHIELD_MODE, "");

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setAppShieldModeDirect(activity, newMode);
      String modeName =
          newMode == SelfControlManager.APP_SHIELD_MODE_STRICT
              ? "Strict Shield (Scan Everything)"
              : "Smart Shield (Recommended)";
      Toast.makeText(activity, "App Shield Mode: " + modeName, Toast.LENGTH_SHORT).show();
      refreshAllUi();
      showAppProtectionTiersHubDialog();
    } else {
      String modeName =
          newMode == SelfControlManager.APP_SHIELD_MODE_STRICT
              ? "Strict Shield"
              : "Smart Shield";
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_APP_SHIELD_MODE,
          SelfControlManager.ACTION_TYPE_SET_APP_SHIELD_MODE,
          String.valueOf(curMode),
          String.valueOf(newMode),
          "App Shield Mode: " + modeName);
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
      refreshAllUi();
    }
  }

  private void showDefaultUncategorizedTierDialog(Activity activity) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int curTier = SelfControlManager.getDefaultUncategorizedTier(activity);
    String[] titles = {
      "🟡 Links & Mini-Browsers Only (Safe for Normal Text — Recommended)",
      "🔴 Full Screen Scan"
    };
    String[] subtitles = {
      "In Smart Shield, newly installed/uncategorized apps never block ordinary notes/chat words, while still filtering embedded mini-browsers & links.",
      "In Smart Shield, newly installed/uncategorized apps get full keyword + WebView scanning."
    };
    int checked = (curTier == SelfControlManager.APP_TIER_FULL_SCAN) ? 1 : 0;

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        "⚙️ Default for New / Uncategorized Apps",
        "Applies ONLY in Smart Shield when Android doesn't tag a newly installed app's category (Strict Shield already scans every non-exempt app):",
        titles,
        subtitles,
        checked,
        null,
        null,
        which -> {
          int targetTier =
              which == 1
                  ? SelfControlManager.APP_TIER_FULL_SCAN
                  : SelfControlManager.APP_TIER_WEB_ONLY;
          saveOrQueueDefaultUncategorizedTier(activity, targetTier);
        });
  }

  private void saveOrQueueDefaultUncategorizedTier(Activity activity, int newTier) {
    int curTier = SelfControlManager.getDefaultUncategorizedTier(activity);
    if (curTier == newTier) {
      return;
    }
    boolean isTightening = (newTier == SelfControlManager.APP_TIER_FULL_SCAN);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_DEFAULT_UNCATEGORIZED_TIER, "");

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setDefaultUncategorizedTierDirect(activity, newTier);
      Toast.makeText(
              activity,
              newTier == SelfControlManager.APP_TIER_FULL_SCAN
                  ? "Uncategorized apps default: Full Scan"
                  : "Uncategorized apps default: Web-Only Shield",
              Toast.LENGTH_SHORT)
          .show();
    } else {
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_DEFAULT_UNCATEGORIZED_TIER,
          SelfControlManager.ACTION_TYPE_SET_DEFAULT_UNCATEGORIZED_TIER,
          String.valueOf(curTier),
          String.valueOf(newTier),
          "Uncategorized Apps Default: "
              + (newTier == SelfControlManager.APP_TIER_FULL_SCAN
                  ? "Full Scan"
                  : "Web-Only Shield"));
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
  }

  private void showManageAppTiersDialog(Activity activity) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<String> pkgs = getLauncherPackageList(activity);
    Set<String> customFull = SelfControlManager.getCustomTierFullScanPackages(activity);
    Set<String> customWeb = SelfControlManager.getCustomTierWebOnlyPackages(activity);
    Set<String> exempt = SelfControlManager.getKeywordExemptPackages(activity);
    for (String pkg : customFull) {
      if (!pkgs.contains(pkg)) pkgs.add(pkg);
    }
    for (String pkg : customWeb) {
      if (!pkgs.contains(pkg)) pkgs.add(pkg);
    }
    for (String pkg : exempt) {
      if (!pkgs.contains(pkg)) pkgs.add(pkg);
    }
    Collections.sort(
        pkgs,
        (a, b) -> {
          String la = SelfControlManager.getAppLabel(activity, a);
          String lb = SelfControlManager.getAppLabel(activity, b);
          return la.compareToIgnoreCase(lb);
        });

    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();
    items.add(
        new SelfControlDialogUi.ActionItem(
            "➕ Batch Add Apps → 🔴 Full Screen Scan Tier",
            "Quickly assign multiple apps to scan all text + embedded WebViews.",
            true,
            () -> showBatchAddAppsToTierDialog(activity, SelfControlManager.APP_TIER_FULL_SCAN)));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "➕ Batch Add Apps → 🟡 Links & Mini-Browsers Only Tier",
            "Quickly assign apps to ignore normal text while filtering embedded links/WebViews.",
            true,
            () -> showBatchAddAppsToTierDialog(activity, SelfControlManager.APP_TIER_WEB_ONLY)));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "➕ Batch Add Apps → 🟢 Trusted Exempt Tier",
            "Skips 100% of Accessibility screen & in-app mini-browser/WebView text scanning.",
            true,
            () -> showBatchAddAppsToTierDialog(activity, SelfControlManager.APP_TIER_EXEMPT)));

    for (String pkg : pkgs) {
      String label = SelfControlManager.getAppLabel(activity, pkg);
      int tier = SelfControlManager.getEffectiveAppTier(activity, pkg);
      String tierBadge =
          tier == SelfControlManager.APP_TIER_FULL_SCAN
              ? "🔴 Full Scan"
              : tier == SelfControlManager.APP_TIER_EXEMPT
                  ? "🟢 Trusted Exempt"
                  : "🟡 Links & Mini-Browsers Only";
      items.add(
          new SelfControlDialogUi.ActionItem(
              label,
              tierBadge + " • " + pkg,
              false,
              () ->
                  showSingleAppTierChooser(
                      activity, pkg, () -> showManageAppTiersDialog(activity))));
    }

    SelfControlDialogUi.showSearchableActionListDialog(
        activity,
        "📱 Customize Scan Level Per App",
        "Batch-add apps to any tier at the top, or tap an individual app below:",
        true,
        items,
        "Done",
        "✨ Reset Defaults",
        () -> {
          if (!isHostAlive(activity)) {
            return;
          }
          Set<String> origFull = SelfControlManager.getCustomTierFullScanPackages(activity);
          Set<String> origWeb = SelfControlManager.getCustomTierWebOnlyPackages(activity);
          Set<String> origExempt = SelfControlManager.getKeywordExemptPackages(activity);
          Set<String> origUgc = SelfControlManager.getHighRiskUgcPackages(activity);
          saveOrQueueAppTierChanges(
              activity,
              "Reset App Shield Tiers to Smart Defaults",
              origFull,
              new HashSet<>(SelfControlManager.DEFAULT_HIGH_RISK_UGC_PACKAGES),
              origWeb,
              Collections.emptySet(),
              origExempt,
              origExempt,
              origUgc,
              new HashSet<>(SelfControlManager.DEFAULT_HIGH_RISK_UGC_PACKAGES),
              "App tiers reset to smart defaults");
          showManageAppTiersDialog(activity);
        });
  }

  private static boolean isWebOnlyChangeTightening(
      Set<String> origWeb, Set<String> origExempt, Set<String> newWeb) {
    for (String pkg : newWeb) {
      boolean wasWeb = origWeb != null && origWeb.contains(pkg);
      boolean wasExempt = origExempt != null && origExempt.contains(pkg);
      if (!wasWeb && !wasExempt) {
        return false;
      }
    }
    return true;
  }

  private void saveOrQueueAppTierChanges(
      Activity activity,
      String pendingTitle,
      Set<String> origFull,
      Set<String> newFull,
      Set<String> origWeb,
      Set<String> newWeb,
      Set<String> origExempt,
      Set<String> newExempt,
      Set<String> origUgc,
      Set<String> newUgc,
      String appliedToast) {
    if (!isHostAlive(activity)) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int appliedCount = 0;
    int queuedCount = 0;

    if (!newExempt.equals(origExempt)) {
      int exemptRes = saveOrQueueKeywordExemptApps(activity, origExempt, newExempt, false);
      if (exemptRes == POLICY_ACTION_APPLIED) appliedCount++;
      else if (exemptRes == POLICY_ACTION_QUEUED) queuedCount++;
    }

    boolean customChanged = !newFull.equals(origFull) || !newWeb.equals(origWeb);
    if (customChanged) {
      boolean customTightening =
          newFull.containsAll(origFull) && isWebOnlyChangeTightening(origWeb, origExempt, newWeb);
      int customDelay =
          SelfControlManager.getEffectiveDelayMinutesForAction(
              activity, SelfControlManager.ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES, "");
      if ((customTightening && instantAllowed) || customDelay == 0) {
        SelfControlManager.setCustomTierPackagesDirect(activity, newFull, newWeb);
        appliedCount++;
      } else {
        try {
          JSONObject obj = new JSONObject();
          obj.put("full_scan", new JSONArray(newFull));
          obj.put("web_only", new JSONArray(newWeb));
          SelfControlManager.queuePendingChange(
              activity,
              SelfControlManager.ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES,
              SelfControlManager.ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES,
              "",
              obj.toString(),
              pendingTitle);
          queuedCount++;
        } catch (JSONException e) {
          Log.w(TAG, "Failed serializing custom tier packages", e);
        }
      }
    }

    boolean ugcChanged = !newUgc.equals(origUgc);
    if (ugcChanged) {
      boolean ugcTightening = newUgc.containsAll(origUgc);
      int ugcDelay =
          SelfControlManager.getEffectiveDelayMinutesForAction(
              activity, SelfControlManager.ACTION_TYPE_SET_HIGH_RISK_UGC_PACKAGES, "");
      if ((ugcTightening && instantAllowed) || ugcDelay == 0) {
        SelfControlManager.setHighRiskUgcPackagesDirect(activity, newUgc);
        appliedCount++;
      } else {
        SelfControlManager.queuePendingChange(
            activity,
            SelfControlManager.ACTION_TYPE_SET_HIGH_RISK_UGC_PACKAGES,
            SelfControlManager.ACTION_TYPE_SET_HIGH_RISK_UGC_PACKAGES,
            "",
            TextUtils.join(",", newUgc),
            pendingTitle + " (UGC list)");
        queuedCount++;
      }
    }

    if (queuedCount > 0) {
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    } else if (appliedCount > 0 && !TextUtils.isEmpty(appliedToast)) {
      Toast.makeText(activity, appliedToast, Toast.LENGTH_SHORT).show();
    }
    refreshAllUi();
  }

  private void showBatchAddAppsToTierDialog(Activity activity, int targetTier) {
    if (!isHostAlive(activity)) {
      return;
    }
    List<String> pkgs = getLauncherPackageList(activity);
    Collections.sort(
        pkgs,
        (a, b) ->
            SelfControlManager.getAppLabel(activity, a)
                .compareToIgnoreCase(SelfControlManager.getAppLabel(activity, b)));

    String tierTitle =
        targetTier == SelfControlManager.APP_TIER_FULL_SCAN
            ? "🔴 Full Screen Scan Tier"
            : targetTier == SelfControlManager.APP_TIER_EXEMPT
                ? "🟢 Trusted Exempt Tier"
                : "🟡 Links & Mini-Browsers Only Tier";

    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (String pkg : pkgs) {
      int cur = SelfControlManager.getEffectiveAppTier(activity, pkg);
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              SelfControlManager.getAppLabel(activity, pkg),
              pkg,
              cur == targetTier));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        "Assign to " + tierTitle,
        targetTier == SelfControlManager.APP_TIER_EXEMPT
            ? "Checked apps skip 100% of Accessibility screen & in-app WebView text scanning."
            : "Check every app that should use " + tierTitle + ":",
        true,
        entries,
        "Apply Tier",
        "Back",
        () -> showManageAppTiersDialog(activity),
        checked -> {
          if (!isHostAlive(activity)) {
            return;
          }
          Set<String> origFull = SelfControlManager.getCustomTierFullScanPackages(activity);
          Set<String> origWeb = SelfControlManager.getCustomTierWebOnlyPackages(activity);
          Set<String> origExempt = SelfControlManager.getKeywordExemptPackages(activity);
          Set<String> origUgc = SelfControlManager.getHighRiskUgcPackages(activity);

          Set<String> customFull = new HashSet<>(origFull);
          Set<String> customWeb = new HashSet<>(origWeb);
          Set<String> exempt = new HashSet<>(origExempt);
          Set<String> ugc = new HashSet<>(origUgc);

          for (int i = 0; i < pkgs.size(); i++) {
            String pkg = pkgs.get(i);
            boolean inThisTier = checked[i];
            if (inThisTier) {
              if (targetTier == SelfControlManager.APP_TIER_FULL_SCAN) {
                customFull.add(pkg);
                customWeb.remove(pkg);
                exempt.remove(pkg);
                ugc.add(pkg);
              } else if (targetTier == SelfControlManager.APP_TIER_WEB_ONLY) {
                customFull.remove(pkg);
                customWeb.add(pkg);
                exempt.remove(pkg);
                ugc.remove(pkg);
              } else {
                customFull.remove(pkg);
                customWeb.remove(pkg);
                exempt.add(pkg);
                ugc.remove(pkg);
              }
            } else {
              if (targetTier == SelfControlManager.APP_TIER_FULL_SCAN) {
                customFull.remove(pkg);
                ugc.remove(pkg);
              } else if (targetTier == SelfControlManager.APP_TIER_WEB_ONLY) {
                customWeb.remove(pkg);
              } else {
                exempt.remove(pkg);
              }
            }
          }

          confirmBrowserExemptionIfNeeded(
              activity,
              origExempt,
              exempt,
              () -> {
                saveOrQueueAppTierChanges(
                    activity,
                    "Update " + tierTitle,
                    origFull,
                    customFull,
                    origWeb,
                    customWeb,
                    origExempt,
                    exempt,
                    origUgc,
                    ugc,
                    "Updated " + tierTitle);
                showManageAppTiersDialog(activity);
              });
        });
  }

  private void showSingleAppTierChooser(Activity activity, String pkg, Runnable onDone) {
    if (!isHostAlive(activity)) {
      return;
    }
    String label = SelfControlManager.getAppLabel(activity, pkg);
    int currentTier = SelfControlManager.getEffectiveAppTier(activity, pkg);
    int autoTier = SelfControlManager.getAutoDetectedTier(activity, pkg);

    String[] titles = {
      "🔴 Tier 1: Full Screen Scan",
      "🟡 Tier 2: Links & Mini-Browsers Only (Safe for Normal Text)",
      "🟢 Tier 3: Trusted Exempt (Skips Screen & WebView Scanner)",
      "✨ Auto-Detect ("
          + (autoTier == SelfControlManager.APP_TIER_FULL_SCAN
              ? "🔴 Full Scan"
              : "🟡 Links & Mini-Browsers Only")
          + ")"
    };
    String[] subtitles = {
      "Scans all screen text + embedded mini-browsers + links (best for Social/Chat/Browsers).",
      "Ignores ordinary native text (notes, chats, books), filters embedded WebViews & links.",
      "Skips 100% of Accessibility screen & in-app mini-browser/WebView text scanning for this app.",
      "Restores smart default classification for " + label + "."
    };

    int checked =
        currentTier == SelfControlManager.APP_TIER_FULL_SCAN
            ? 0
            : currentTier == SelfControlManager.APP_TIER_WEB_ONLY
                ? 1
                : 2;

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        "Set Scan Level: " + label,
        "Package: " + pkg,
        titles,
        subtitles,
        checked,
        null,
        null,
        which -> {
          if (!isHostAlive(activity)) {
            return;
          }
          Set<String> origFull = SelfControlManager.getCustomTierFullScanPackages(activity);
          Set<String> origWeb = SelfControlManager.getCustomTierWebOnlyPackages(activity);
          Set<String> origExempt = SelfControlManager.getKeywordExemptPackages(activity);
          Set<String> origUgc = SelfControlManager.getHighRiskUgcPackages(activity);

          Set<String> customFull = new HashSet<>(origFull);
          Set<String> customWeb = new HashSet<>(origWeb);
          Set<String> exempt = new HashSet<>(origExempt);
          Set<String> ugc = new HashSet<>(origUgc);

          if (which == 0) {
            customFull.add(pkg);
            customWeb.remove(pkg);
            exempt.remove(pkg);
            ugc.add(pkg);
          } else if (which == 1) {
            customFull.remove(pkg);
            customWeb.add(pkg);
            exempt.remove(pkg);
            ugc.remove(pkg);
          } else if (which == 2) {
            customFull.remove(pkg);
            customWeb.remove(pkg);
            exempt.add(pkg);
            ugc.remove(pkg);
          } else if (which == 3) {
            customFull.remove(pkg);
            customWeb.remove(pkg);
            exempt.remove(pkg);
            if (SelfControlManager.DEFAULT_HIGH_RISK_UGC_PACKAGES.contains(pkg)) {
              ugc.add(pkg);
            } else {
              ugc.remove(pkg);
            }
          }

          confirmBrowserExemptionIfNeeded(
              activity,
              origExempt,
              exempt,
              () -> {
                saveOrQueueAppTierChanges(
                    activity,
                    "Set Scan Level: " + label,
                    origFull,
                    customFull,
                    origWeb,
                    customWeb,
                    origExempt,
                    exempt,
                    origUgc,
                    ugc,
                    label + " updated");
                if (onDone != null) {
                  onDone.run();
                }
              });
        });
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

    Set<String> originalBlocked =
        new HashSet<>(SelfControlManager.getBlockedInAppWebViewPackages(activity));
    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (String pkg : allPkgs) {
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              SelfControlManager.getAppLabel(activity, pkg),
              pkg,
              originalBlocked.contains(pkg)));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        getString(R.string.self_control_blocked_in_app_webview_apps_title),
        "Checked apps will force-close embedded mini-browsers and push links to your filtered main browser:",
        true,
        entries,
        "Save Selected",
        getString(R.string.self_control_blocked_in_app_webview_apps_clear_all),
        () -> {
          int delayMin =
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  activity, SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS, "");
          if (originalBlocked.isEmpty()) {
            return;
          }
          if (delayMin == 0) {
            SelfControlManager.setBlockedInAppWebViewPackagesDirect(
                activity, Collections.emptySet());
            Toast.makeText(
                    activity,
                    "Targeted app list cleared (other WebViews still filtered)",
                    Toast.LENGTH_SHORT)
                .show();
          } else {
            String pendingTitle =
                SelfControlManager.buildDescriptivePendingTitle(
                    getString(R.string.self_control_pending_blocked_in_app_webviews),
                    "Stop Blocking In-App WebViews",
                    originalBlocked,
                    Collections.emptySet(),
                    pkg -> SelfControlManager.getAppLabel(activity, pkg));
            SelfControlManager.queuePendingChange(
                activity,
                SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS,
                SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS,
                "",
                "",
                pendingTitle);
            Toast.makeText(
                    activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                .show();
          }
          refreshAllUi();
        },
        checked -> {
          Set<String> currentBlocked = new HashSet<>();
          for (int i = 0; i < allPkgs.size(); i++) {
            if (checked[i]) {
              currentBlocked.add(allPkgs.get(i));
            }
          }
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
            String pendingTitle =
                SelfControlManager.buildDescriptivePendingTitle(
                    getString(R.string.self_control_pending_blocked_in_app_webviews),
                    currentBlocked.containsAll(originalBlocked)
                        ? "Block In-App WebViews"
                        : "Allow In-App WebViews",
                    originalBlocked,
                    currentBlocked,
                    pkg -> SelfControlManager.getAppLabel(activity, pkg));
            SelfControlManager.queuePendingChange(
                activity,
                SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS,
                SelfControlManager.ACTION_TYPE_SET_BLOCKED_IN_APP_WEBVIEWS,
                "",
                raw,
                pendingTitle);
            Toast.makeText(
                    activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                .show();
          }
          refreshAllUi();
        });
  }

  private void handleEdgeCompanionToggle(
      Activity activity, AlertDialog[] dlgRef, boolean enable, Runnable onAfterInstant) {
    if (!isHostAlive(activity)) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_PROTECTED_COMPANIONS, "");
    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setEdgeCompanionProtectedDirect(activity, enable);
      Toast.makeText(
              activity,
              enable
                  ? "Edge added to Protected Guardian Apps (Clear Data & Uninstall locked)"
                  : "Edge removed from Protected Guardian Apps",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
      if (onAfterInstant != null) {
        onAfterInstant.run();
      }
    } else {
      if (dlgRef != null && dlgRef[0] != null) dlgRef[0].dismiss();
      Set<String> updated =
          new HashSet<>(SelfControlManager.getProtectedCompanionApps(activity));
      if (enable) {
        updated.add("com.microsoft.emmx");
      } else {
        updated.remove("com.microsoft.emmx");
      }
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_PROTECTED_COMPANIONS,
          "",
          TextUtils.join(",", updated),
          enable
              ? "Add Edge to Protected Companion Apps"
              : "Remove Edge from Protected Companion Apps");
    }
  }

  private void showProtectedGuardBoxStyleDialog(Activity activity) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String curAction = SelfControlManager.getProtectedGuardBoxAction(activity);
    boolean isRed = SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD.equals(curAction);
    String[] titles = {
      "🟠 Orange Trap Box (Recommended — Eject + Escalating Timer)",
      "🟥 Red Shield Box (Passive Visual Cover Only)"
    };
    String[] subtitles = {
      "Places an Orange Trap overlay over CoreDPC Anti-Tamper & Protected Companion Force Stop / Uninstall / Clear Data buttons — tapping triggers a full Block Page with an escalating cooldown timer.",
      "Draws a solid passive Red Shield over the buttons without triggering the escalating trap block page."
    };
    int checked = isRed ? 1 : 0;

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        "🟠 Guardian & CoreDPC Visual Shield Style",
        "Choose how visual boxes behave over CoreDPC Anti-Tamper & Protected App action buttons:",
        titles,
        subtitles,
        checked,
        null,
        null,
        which -> {
          String targetAction =
              which == 1
                  ? SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD
                  : SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH;
          if (targetAction.equals(curAction)) {
            showProtectedCompanionsPicker();
            return;
          }
          boolean isTightening =
              SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH.equals(targetAction);
          boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
          int delayMin =
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  activity, SelfControlManager.ACTION_TYPE_SET_PROTECTED_GUARD_BOX_ACTION, "");
          if ((isTightening && instantAllowed) || delayMin == 0) {
            SelfControlManager.setProtectedGuardBoxActionDirect(activity, targetAction);
            Toast.makeText(
                    activity,
                    isTightening
                        ? "Guardian & CoreDPC Anti-Tamper set to Orange Trap Box"
                        : "Guardian & CoreDPC Anti-Tamper set to Passive Red Shield Box",
                    Toast.LENGTH_SHORT)
                .show();
            refreshAllUi();
            showProtectedCompanionsPicker();
          } else {
            confirmAndQueuePendingChange(
                SelfControlManager.ACTION_TYPE_SET_PROTECTED_GUARD_BOX_ACTION,
                "",
                targetAction,
                "Switch Guardian & Anti-Tamper Shield Style to Passive Red Shield");
          }
        });
  }

  private void showProtectedCompanionsPicker() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    Set<String> currentCompanions =
        new HashSet<>(SelfControlManager.getProtectedCompanionApps(activity));
    boolean edgeInstalled =
        SelfControlManager.getInstalledBrowsers(activity).contains("com.microsoft.emmx");
    boolean edgeCompanion = SelfControlManager.isEdgeCompanionProtected(activity);
    String boxAction = SelfControlManager.getProtectedGuardBoxAction(activity);
    boolean isPassiveRed =
        SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD.equals(boxAction);

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Guardian Mode for Critical Apps",
            "Protects selected apps from uninstall, force-stop, clear data, or permission revocation while keeping Android Settings → Apps usable for normal apps."));

    final AlertDialog[] dlgRef = new AlertDialog[1];

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            (isPassiveRed ? "🟥 " : "🟠 ")
                + "Guardian & CoreDPC Shield Style: "
                + (isPassiveRed ? "Passive Red Shield" : "Orange Trap Box (Recommended)"),
            isPassiveRed
                ? "Using passive red shields. Tap to upgrade to Orange Trap Box (blocks + escalating wait timer on tap)."
                : "Default active: Tapping Force Stop / Uninstall / Clear Data shields triggers an escalating wait timer.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showProtectedGuardBoxStyleDialog(activity);
            }));

    if (edgeInstalled) {
      sc.body.addView(
          SelfControlDialogUi.createSwitchCard(
              activity,
              "🛡️ Protect Microsoft Edge Clear Data & Uninstall",
              "Locks Clear Data / Storage / Uninstall on Edge so forced extensions (uBlock Origin) cannot be wiped.",
              edgeCompanion,
              (sw, newVal) ->
                  handleEdgeCompanionToggle(
                      activity,
                      dlgRef,
                      newVal,
                      () -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        showProtectedCompanionsPicker();
                      })));
    }

    if (currentCompanions.isEmpty()) {
      sc.body.addView(
          SelfControlDialogUi.createWarnBanner(
              activity,
              "No Apps Protected Yet",
              "Tap 'Add or Remove Protected Apps' below to choose companion accountability or study apps."));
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

        sc.body.addView(
            SelfControlDialogUi.createActionCard(
                activity,
                "🛡️ " + label,
                summary + " — tap to customize locks",
                false,
                () -> {
                  if (dlgRef[0] != null) dlgRef[0].dismiss();
                  showPerAppGuardianOptionsDialog(pkg);
                }));
      }
    }

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "➕ Add or Remove Protected Apps",
            "Pick which installed apps get Guardian protection.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showAddRemoveProtectedAppsDialog();
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🎯 Lock Extra Buttons / Switches in Apps",
            "Open Custom UI & Webpage Element Blocker to lock in-app buttons.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showCustomElementBlockerHubDialog();
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🛡️ Protected Apps (Guardian Mode)")
            .setView(sc.scrollView)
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

    int effectiveDelay =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS, pkg);
    if (effectiveDelay > 0) {
      root.addView(
          SelfControlDialogUi.createInfoBanner(
              activity,
              "Cooldown Protected (" + formatMinutesLabel(effectiveDelay) + ")",
              "Turning OFF any active lock below will queue a "
                  + formatMinutesLabel(effectiveDelay)
                  + " cooldown timer when you tap Save."));
    }
    String guardianPendingId =
        SelfControlManager.ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS + ":" + pkg;
    for (SelfControlManager.PendingChange pc : SelfControlManager.getPendingChanges(activity)) {
      if (guardianPendingId.equals(pc.id)) {
        long nowMs = System.currentTimeMillis();
        String statusText =
            pc.isReady(nowMs)
                ? "A queued lock change for " + label + " is READY to apply on the Dashboard."
                : ("A queued lock change for "
                    + label
                    + " waits "
                    + SelfControlManager.formatDuration(pc.getRemainingMillis(nowMs))
                    + " before applying.");
        root.addView(
            SelfControlDialogUi.createWarnBanner(activity, "Pending Change Active", statusText));
        break;
      }
    }

    int customRuleCount = 0;
    for (CustomElementRule rule : SelfControlManager.getCustomElementRules(activity)) {
      if (pkg.equals(rule.targetPackage)) {
        customRuleCount++;
      }
    }

    TextView basicHeader = new TextView(activity);
    basicHeader.setText("Basic OS & Screen Policies");
    basicHeader.setTextSize(13f);
    basicHeader.setTypeface(null, android.graphics.Typeface.BOLD);
    basicHeader.setTextColor(0xFF1E293B);
    basicHeader.setPadding(0, 0, 0, pad / 4);
    root.addView(basicHeader);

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
            "Blocks disabling this app's Accessibility Service on its detail page (while leaving Settings → Apps list usable) and auto-re-enables it if WRITE_SECURE_SETTINGS is granted.",
            (mask[0] & SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG) != 0,
            newVal -> {
              if (newVal) mask[0] |= SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG;
              else mask[0] &= ~SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG;
            }));

    TextView enforceMoreTv = new TextView(activity);
    enforceMoreTv.setText(
        "Want to lock specific buttons or switches inside "
            + label
            + " or Settings without blocking whole screens? ("
            + customRuleCount
            + " custom rules targeting this app)");
    enforceMoreTv.setTextSize(12f);
    enforceMoreTv.setTextColor(0xFF475569);
    enforceMoreTv.setPadding(0, pad / 2, 0, pad / 4);
    root.addView(enforceMoreTv);

    final AlertDialog[] perAppDlgRef = new AlertDialog[1];
    root.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🎯 Enforce More via Button & Switch Blocker",
            "Pick specific UI buttons or switches inside " + label + " or Settings to shield with Orange Trap Box.",
            false,
            () -> {
              if (perAppDlgRef[0] != null) perAppDlgRef[0].dismiss();
              if (applyPerAppGuardianMaskGuarded(activity, pkg, originalMask, mask[0])) {
                showCustomElementBlockerHubDialog();
              }
            }));

    root.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🗑️ Remove " + label + " from Protected Apps",
            "Removes Guardian locks on this app (or queues removal under your cooldown delay).",
            true,
            () -> {
              if (perAppDlgRef[0] != null) perAppDlgRef[0].dismiss();
              Set<String> originalCompanions =
                  new HashSet<>(SelfControlManager.getProtectedCompanionApps(activity));
              Set<String> updatedCompanions = new HashSet<>(originalCompanions);
              updatedCompanions.remove(pkg);
              saveOrQueueProtectedCompanionApps(
                  activity, originalCompanions, updatedCompanions);
            }));

    scroll.addView(root);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🛡️ Protections for " + label)
            .setView(scroll)
            .setPositiveButton(
                "Save",
                (d, w) -> {
                  if (applyPerAppGuardianMaskGuarded(activity, pkg, originalMask, mask[0])) {
                    refreshAllUi();
                    showProtectedCompanionsPicker();
                  }
                })
            .setNegativeButton(
                "Back",
                (d, w) -> showProtectedCompanionsPicker())
            .create();
    perAppDlgRef[0] = dlg;
    dlg.show();
  }

  private boolean applyPerAppGuardianMaskGuarded(
      Activity activity, String pkg, int originalMask, int requestedMask) {
    String pendingId =
        SelfControlManager.ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS + ":" + pkg;
    if (requestedMask == originalMask) {
      SelfControlManager.removePendingChange(activity, pendingId);
      return true;
    }
    String label = SelfControlManager.getAppLabel(activity, pkg);
    boolean isRelaxing = (originalMask & ~requestedMask) != 0;
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS, pkg);

    if ((!isRelaxing && instantAllowed) || delayMin == 0) {
      SelfControlManager.setGuardianAppOptionsMaskDirect(activity, pkg, requestedMask);
      Toast.makeText(activity, "Updated protections for " + label, Toast.LENGTH_SHORT).show();
      return true;
    }

    if (instantAllowed) {
      int immediateMask =
          SelfControlManager.computeGuardedGuardianMask(originalMask, requestedMask, delayMin);
      if (immediateMask != originalMask) {
        SelfControlManager.setGuardianAppOptionsMaskDirect(activity, pkg, immediateMask);
      }
    }

    String pendingTitle =
        SelfControlManager.buildDescriptivePendingTitle(
            "Disable Guardian Locks for " + label,
            "Disable Guardian Lock (" + label + ")",
            SelfControlManager.guardianMaskToLabelSet(originalMask),
            SelfControlManager.guardianMaskToLabelSet(requestedMask),
            null);
    confirmAndQueuePendingChange(
        pendingId,
        SelfControlManager.ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS,
        pkg,
        String.valueOf(requestedMask),
        pendingTitle);
    return false;
  }

  private void saveOrQueueProtectedCompanionApps(
      Activity activity, Set<String> originalCompanions, Set<String> updatedCompanions) {
    if (!isHostAlive(activity)) {
      return;
    }
    Set<String> sanitized =
        updatedCompanions != null ? new HashSet<>(updatedCompanions) : new HashSet<>();
    if (sanitized.equals(originalCompanions)) {
      SelfControlManager.removePendingChange(
          activity, SelfControlManager.ACTION_TYPE_SET_PROTECTED_COMPANIONS);
      refreshAllUi();
      showProtectedCompanionsPicker();
      return;
    }
    boolean isRelaxing = !sanitized.containsAll(originalCompanions);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_PROTECTED_COMPANIONS, "");
    String raw = TextUtils.join(",", sanitized);

    if ((!isRelaxing && instantAllowed) || delayMin == 0) {
      SelfControlManager.setProtectedCompanionAppsDirect(activity, sanitized);
      Toast.makeText(
              activity,
              "Protected apps updated (" + sanitized.size() + " apps)",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
      showProtectedCompanionsPicker();
    } else {
      String pendingTitle =
          SelfControlManager.buildDescriptivePendingTitle(
              getString(R.string.self_control_pending_companion_guardian),
              "Unprotect Companion App",
              originalCompanions,
              sanitized,
              pkg -> SelfControlManager.getAppLabel(activity, pkg));
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_PROTECTED_COMPANIONS,
          "",
          raw,
          pendingTitle);
    }
  }

  private void showAddRemoveProtectedAppsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    Set<String> originalCompanions =
        new HashSet<>(SelfControlManager.getProtectedCompanionApps(activity));
    String myPkg = activity.getPackageName();

    List<String> sortedOriginals = new ArrayList<>();
    for (String pkg : originalCompanions) {
      if (!TextUtils.isEmpty(pkg) && !pkg.equals(myPkg)) {
        sortedOriginals.add(pkg);
      }
    }
    Collections.sort(
        sortedOriginals,
        (a, b) ->
            SelfControlManager.getAppLabel(activity, a)
                .compareToIgnoreCase(SelfControlManager.getAppLabel(activity, b)));

    Set<String> allPkgSet = new java.util.LinkedHashSet<>(sortedOriginals);
    for (String pkg : getSafeSystemAndLauncherPackageList(activity)) {
      if (!pkg.equals(myPkg)) {
        allPkgSet.add(pkg);
      }
    }
    List<String> allPkgs = new ArrayList<>(allPkgSet);

    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (String pkg : allPkgs) {
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              SelfControlManager.getAppLabel(activity, pkg),
              pkg,
              originalCompanions.contains(pkg)));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        "Select Protected Apps (Guardian Mode)",
        "Checked apps are protected against uninstall, force-stop, or permission changes:",
        true,
        entries,
        "Save Apps",
        "Back",
        this::showProtectedCompanionsPicker,
        checked -> {
          Set<String> currentCompanions = new HashSet<>();
          for (int i = 0; i < allPkgs.size(); i++) {
            if (checked[i]) {
              currentCompanions.add(allPkgs.get(i));
            }
          }
          saveOrQueueProtectedCompanionApps(activity, originalCompanions, currentCompanions);
        });
  }

  private void showToastModeDialog() {
    showToastModeDialog(getActivity(), this::refreshAllUi);
  }

  static void showToastModeDialog(Activity activity, Runnable onChanged) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] titles = {
      "Standard (Default)",
      "Custom Reminder Message…",
      "Diagnostic Masked (e.g. [re***])",
      "Discreet ('Restricted by Device Policy')",
      "Silent (No Bottom Popup)"
    };
    String[] subtitles = {
      "Shows a brief 'Restricted by Device Policy' bottom popup on 1st-hit app exits & cleared text.",
      "Shows your own personal reminder message.",
      "Briefly flashes the masked rule so you can spot and allowlist false positives.",
      "Generic privacy-safe policy notice.",
      "Navigates back without any bottom popup (full Block Pages still appear when triggered)."
    };
    int currentMode = SelfControlManager.getScreenBlockToastMode(activity);

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        activity.getString(R.string.self_control_toast_mode_title),
        "Controls the brief bottom popup shown for silent 1st-hit back-outs, cleared typed searches, and Settings ejects:",
        titles,
        subtitles,
        currentMode,
        null,
        null,
        which -> {
          if (which == SelfControlManager.TOAST_MODE_CUSTOM) {
            showCustomToastMessagePrompt(activity, onChanged);
          } else {
            SelfControlManager.setScreenBlockToastMode(activity, which);
            if (onChanged != null) onChanged.run();
          }
        });
  }

  private static void showCustomToastMessagePrompt(Activity activity, Runnable onChanged) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Custom Bottom Popup Message",
            "Shown briefly at the bottom when a distraction or search term is cleared:"));
    final EditText input =
        SelfControlDialogUi.createStyledInput(
            activity,
            activity.getString(R.string.self_control_toast_mode_custom_hint),
            SelfControlManager.getCustomToastMessage(activity));
    sc.body.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_toast_mode_custom_prompt)
        .setView(sc.scrollView)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              String msg = input.getText().toString().trim();
              SelfControlManager.setCustomToastMessage(activity, msg);
              SelfControlManager.setScreenBlockToastMode(
                  activity, SelfControlManager.TOAST_MODE_CUSTOM);
              Toast.makeText(activity, "Custom popup message saved", Toast.LENGTH_SHORT).show();
              if (onChanged != null) onChanged.run();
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
    float density = getResources().getDisplayMetrics().density;
    int pad = (int) (14 * density);
    int cardGap = (int) (8 * density);

    ScrollView scrollView = new ScrollView(activity);
    LinearLayout listLayout = new LinearLayout(activity);
    listLayout.setOrientation(LinearLayout.VERTICAL);
    listLayout.setPadding(pad, pad / 2, pad, pad);

    TextView hint = new TextView(activity);
    hint.setText("💡 Tap any event below to inspect why it matched or request a 1-tap Whitelist / App Exemption.");
    hint.setTextSize(12.5f);
    hint.setTextColor(0xFF455A64);
    hint.setPadding(0, 0, 0, cardGap);
    listLayout.addView(hint);

    final AlertDialog[] logDialogRef = new AlertDialog[1];

    for (SelfControlManager.BlockedEvent ev : logs) {
      String appName = ev.packageName;
      try {
        ApplicationInfo ai = pm.getApplicationInfo(ev.packageName, 0);
        CharSequence label = pm.getApplicationLabel(ai);
        if (!TextUtils.isEmpty(label)) {
          appName = label.toString();
        }
      } catch (Exception ignored) {
      }

      LinearLayout card = new LinearLayout(activity);
      card.setOrientation(LinearLayout.VERTICAL);
      card.setPadding(pad, (int) (10 * density), pad, (int) (10 * density));
      android.graphics.drawable.GradientDrawable bg =
          new android.graphics.drawable.GradientDrawable();
      bg.setColor(0xFFF8FAFC);
      bg.setCornerRadius(10 * density);
      bg.setStroke((int) Math.max(1, density), 0xFFE2E8F0);
      card.setBackground(bg);

      LinearLayout.LayoutParams lp =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      lp.bottomMargin = cardGap;
      card.setLayoutParams(lp);

      TextView headerTv = new TextView(activity);
      headerTv.setText(sdf.format(new Date(ev.timestamp)) + "  •  " + appName);
      headerTv.setTextSize(12f);
      headerTv.setTextColor(0xFF64748B);
      card.addView(headerTv);

      TextView reasonTv = new TextView(activity);
      reasonTv.setText(ev.reason);
      reasonTv.setTextSize(14f);
      reasonTv.setTypeface(null, android.graphics.Typeface.BOLD);
      reasonTv.setTextColor(0xFF0F172A);
      card.addView(reasonTv);

      if (!TextUtils.isEmpty(ev.detail)) {
        TextView detailTv = new TextView(activity);
        detailTv.setText("Trigger: " + ev.detail);
        detailTv.setTextSize(12.5f);
        detailTv.setTextColor(0xFF334155);
        card.addView(detailTv);
      }

      SelfControlManager.ExceptionCandidate candidate =
          SelfControlManager.extractExceptionCandidateFromBlockedEvent(ev);
      if (candidate != null) {
        TextView actionCue = new TextView(activity);
        actionCue.setText("Tap to request: " + candidate.buttonLabel);
        actionCue.setTextSize(11.5f);
        actionCue.setTextColor(0xFF1D4ED8);
        actionCue.setPadding(0, (int) (4 * density), 0, 0);
        card.addView(actionCue);
      }

      card.setOnClickListener(
          v -> {
            if (logDialogRef[0] != null) logDialogRef[0].dismiss();
            openEventDetailAndQuickExceptionDialog(activity, ev);
          });
      listLayout.addView(card);
    }

    scrollView.addView(listLayout);

    logDialogRef[0] =
        new AlertDialog.Builder(activity)
            .setTitle(R.string.self_control_blocked_logs_title)
            .setView(scrollView)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(
                "✅ Allowed Sites & Words…",
                (dialog, which) -> showBuiltinPackExceptionsDialog())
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
    if (!isHostAlive(activity) || resultCode != Activity.RESULT_OK || data == null) {
      return;
    }
    Uri uri = data.getData();
    if (uri == null) {
      return;
    }

    if (requestCode != REQUEST_CODE_IMPORT_KEYWORDS_FILE
        && requestCode != REQUEST_CODE_IMPORT_URLS_FILE) {
      return;
    }

    try {
      activity
          .getContentResolver()
          .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
    } catch (SecurityException e) {
      Log.w(TAG, "Failed taking persistable URI permission for " + uri, e);
    }

    final Context appCtx = activity.getApplicationContext();
    mBgExecutor.execute(
        () -> {
          final String[] errMsg = {null};
          final String importedText = readTextFromUriCapped(appCtx, uri, MAX_IMPORT_FILE_BYTES, errMsg);
          mUiHandler.post(
              () -> {
                Activity host = getActivity();
                if (!isHostAlive(host)) {
                  return;
                }
                if (errMsg[0] != null) {
                  Toast.makeText(host, errMsg[0], Toast.LENGTH_LONG).show();
                  return;
                }
                if (TextUtils.isEmpty(importedText)) {
                  return;
                }
                if (requestCode == REQUEST_CODE_IMPORT_KEYWORDS_FILE) {
                  String existing = SelfControlManager.getBlockedKeywordsRaw(host);
                  String combined =
                      TextUtils.isEmpty(existing) ? importedText : (existing + "\n" + importedText);
                  requestUpdateBlockedKeywords(combined);
                } else if (requestCode == REQUEST_CODE_IMPORT_URLS_FILE) {
                  new AlertDialog.Builder(host)
                      .setTitle("Import Websites from .txt")
                      .setMessage(
                          "Choose how imported domains should be enforced:\n\n"
                              + "• Cascade Block (Recommended): Blocks each domain directly AND any page that embeds, loads, or links to it.\n"
                              + "• Direct-Only: Only blocks navigating to those addresses directly.")
                      .setPositiveButton(
                          "Cascade Block (Recommended)",
                          (dialog, which) -> {
                            String existing = SelfControlManager.getCascadeBlockedSitesRaw(host);
                            String combined =
                                TextUtils.isEmpty(existing)
                                    ? importedText
                                    : (existing + "\n" + importedText);
                            requestUpdateCascadeBlockedSites(combined);
                          })
                      .setNeutralButton(
                          "Direct-Only",
                          (dialog, which) -> {
                            String existing = SelfControlManager.getBrowserUrlBlocklistRaw(host);
                            String combined =
                                TextUtils.isEmpty(existing)
                                    ? importedText
                                    : (existing + "\n" + importedText);
                            requestUpdateUrlBlocklist(combined);
                          })
                      .setNegativeButton(android.R.string.cancel, null)
                      .show();
                }
              });
        });
  }

  private static String readTextFromUriCapped(
      Context context, Uri uri, int maxBytes, String[] errOut) {
    try (InputStream is = context.getContentResolver().openInputStream(uri)) {
      if (is == null) {
        return null;
      }
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[8192];
      int total = 0;
      int n;
      while ((n = is.read(buf)) != -1) {
        total += n;
        if (total > maxBytes) {
          if (errOut != null) {
            errOut[0] = "Import failed: selected file exceeds the 5 MB limit.";
          }
          return null;
        }
        out.write(buf, 0, n);
      }
      return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    } catch (IOException | SecurityException e) {
      Log.w(TAG, "Failed reading import file from URI: " + uri, e);
      if (errOut != null) {
        errOut[0] = "Could not read selected file.";
      }
      return null;
    }
  }

  static void showDelaySelectionDialog(Activity activity, Runnable onChanged) {
    if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
      return;
    }
    int currentMinutes = SelfControlManager.getDelayMinutes(activity);
    int selectedIdx = PRESET_DELAY_MINUTES.length;
    String[] titles = new String[PRESET_DELAY_MINUTES.length + 1];
    String[] subtitles = new String[PRESET_DELAY_MINUTES.length + 1];
    for (int i = 0; i < PRESET_DELAY_MINUTES.length; i++) {
      int min = PRESET_DELAY_MINUTES[i];
      if (min == currentMinutes) {
        selectedIdx = i;
      }
      titles[i] = formatDelayOptionLabel(activity, min);
      subtitles[i] =
          min == 0
              ? "Testing mode — changes apply immediately without cooldown."
              : ("Weakening shields waits "
                  + formatMinutesLabel(activity, min)
                  + " before applying.");
    }
    titles[PRESET_DELAY_MINUTES.length] =
        activity.getString(R.string.self_control_delay_custom_option);
    subtitles[PRESET_DELAY_MINUTES.length] =
        "Current: "
            + formatMinutesLabel(activity, currentMinutes)
            + " — set any duration up to 48 hours.";

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        activity.getString(R.string.self_control_delay_title),
        "Tightening protection applies right away; loosening protection waits out this cooldown:",
        titles,
        subtitles,
        selectedIdx,
        "💡 Delay Guide",
        () -> showDelayRecommendationsGuideDialog(activity, onChanged),
        which -> {
          if (which < PRESET_DELAY_MINUTES.length) {
            requestSetDelayMinutes(activity, PRESET_DELAY_MINUTES[which], onChanged);
          } else {
            showCustomDelayPrompt(activity, onChanged);
          }
        });
  }

  private static void showDelayRecommendationsGuideDialog(
      Activity activity, Runnable onChanged) {
    if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "How Cooldown Delay Works",
            "• Tightening protection takes effect immediately.\n"
                + "• Loosening protection waits out the cooldown timer; once ready, confirm it whenever you're ready (or cancel to keep protection)."));
    sc.body.addView(
        SelfControlDialogUi.createWarnBanner(
            activity,
            "Recommended Progression",
            "• Setup / Testing (0m–5m): Tune your rules until confident.\n"
                + "• Everyday Sweet Spot (1h–6h): Stops impulses while allowing thoughtful adjustments.\n"
                + "• Two-Tier Lock: Use Settings → Minimum Delay for Critical Protections to guard core filters even if everyday delay is short."));
    new AlertDialog.Builder(activity)
        .setTitle("💡 Cooldown Delay Guide")
        .setView(sc.scrollView)
        .setPositiveButton("Choose Delay…", (d, w) -> showDelaySelectionDialog(activity, onChanged))
        .setNegativeButton(android.R.string.ok, null)
        .show();
  }

  private static void showCustomDelayPrompt(Activity activity, Runnable onChanged) {
    if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Custom Cooldown Duration",
            "• Recommended sweet spot: 30–60 minutes\n"
                + "• Strong focus: 2–24 hours (120–1,440 min)\n"
                + "• Safety cap: 2,880 minutes (48 hours)"));
    final EditText input =
        SelfControlDialogUi.createStyledInput(
            activity, activity.getString(R.string.self_control_delay_custom_hint), "");
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    sc.body.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_delay_title)
        .setView(sc.scrollView)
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
                  requestSetDelayMinutes(activity, minutes, onChanged);
                }
              } catch (NumberFormatException ignored) {
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private static void requestSetDelayMinutes(
      Activity activity, int newMinutes, Runnable onChanged) {
    if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
      return;
    }
    int currentMinutes = SelfControlManager.getDelayMinutes(activity);
    boolean isTightening = newMinutes > currentMinutes;
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);

    if ((isTightening && instantAllowed) || currentMinutes == 0) {
      SelfControlManager.setDelayMinutesDirect(activity, newMinutes);
      Toast.makeText(
              activity,
              activity.getString(
                  R.string.self_control_delay_updated_toast,
                  formatMinutesLabel(activity, newMinutes)),
              Toast.LENGTH_SHORT)
          .show();
      if (onChanged != null) {
        onChanged.run();
      }
    } else {
      String title =
          activity.getString(
              R.string.self_control_pending_set_delay_title,
              formatMinutesLabel(activity, newMinutes));
      int delayMin =
          SelfControlManager.getEffectiveDelayMinutesForAction(
              activity, SelfControlManager.ACTION_TYPE_SET_DELAY, "");
      new AlertDialog.Builder(activity)
          .setTitle("Queue Policy Change?")
          .setMessage(
              "Are you sure you want to queue this policy change with your "
                  + delayMin
                  + "-minute cooldown delay?\n\n• "
                  + title)
          .setPositiveButton(
              "Queue Change",
              (d, w) -> {
                if (activity.isFinishing() || activity.isDestroyed()) {
                  return;
                }
                SelfControlManager.queuePendingChange(
                    activity,
                    SelfControlManager.ACTION_TYPE_SET_DELAY,
                    SelfControlManager.ACTION_TYPE_SET_DELAY,
                    "",
                    String.valueOf(newMinutes),
                    title);
                Toast.makeText(
                        activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                    .show();
                if (onChanged != null) {
                  onChanged.run();
                }
              })
          .setNegativeButton(
              android.R.string.cancel,
              (d, w) -> {
                if (onChanged != null) {
                  onChanged.run();
                }
              })
          .show();
    }
  }

  private static String formatDelayOptionLabel(Context context, int minutes) {
    if (minutes == 0) {
      return context.getString(R.string.self_control_delay_zero);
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
      return formatMinutesLabel(context, minutes);
    }
  }

  private String formatMinutesLabel(int minutes) {
    Context context = getActivity();
    if (context == null) {
      return minutes + " minutes";
    }
    return formatMinutesLabel(context, minutes);
  }

  private static String formatMinutesLabel(Context context, int minutes) {
    if (minutes == 0) {
      return context.getString(R.string.self_control_delay_zero);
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
      case SelfControlManager.INSTALL_MODE_SMART_BROWSERS_ONLY:
        return getString(R.string.self_control_install_mode_smart_browsers_only);
      case SelfControlManager.INSTALL_MODE_SMART:
        return getString(R.string.self_control_install_mode_smart);
      case SelfControlManager.INSTALL_MODE_HARD:
        return getString(R.string.self_control_install_mode_hard);
      case SelfControlManager.INSTALL_MODE_OFF:
      default:
        return getString(R.string.self_control_install_mode_off);
    }
  }

  public static void showAppInboxDialog(Activity activity, Runnable onChanged) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    showAppInboxDialogInternal(activity, false, onChanged);
  }

  private static void showAppInboxDialogInternal(
      Activity activity, boolean includeDismissed, Runnable onChanged) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<AppInboxHelper.InboxEntry> entries =
        SelfControlManager.getAppInboxEntries(activity, includeDismissed);
    int dismissedCount = SelfControlManager.getDismissedAppInboxCount(activity);

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Review Newly Installed Apps",
            "Allow trusted apps, keep native apps open while blocking only their in-app browser, or click Keep Blocked to dismiss from the Dashboard inbox."));

    final AlertDialog[] dlgRef = new AlertDialog[1];
    if (entries.isEmpty()) {
      TextView empty = new TextView(activity);
      empty.setText(
          includeDismissed
              ? "App Inbox is completely empty."
              : "No unreviewed apps in App Inbox.");
      float density = activity.getResources().getDisplayMetrics().density;
      empty.setPadding(0, (int) (12 * density), 0, (int) (12 * density));
      sc.body.addView(empty);
    } else {
      for (AppInboxHelper.InboxEntry entry : entries) {
        String badge;
        if (AppInboxHelper.STATUS_NEW_BROWSER_BLOCKED.equals(entry.status)) {
          badge = "🌐 New Browser Blocked";
        } else if (AppInboxHelper.STATUS_NEW_APP_SUSPENDED.equals(entry.status)) {
          badge = "🚫 Suspended New App";
        } else {
          badge = "🛡️ In-App Browser Blocked (native app allowed)";
        }
        String subtitle = badge + "\n" + entry.packageName;
        if (entry.blockedHits > 0) {
          subtitle += " • " + entry.blockedHits + " block(s)";
        }
        if (entry.dismissed) {
          subtitle += " • Dismissed";
        }
        sc.body.addView(
            SelfControlDialogUi.createActionCard(
                activity,
                entry.appLabel,
                subtitle,
                false,
                () -> {
                  if (dlgRef[0] != null) dlgRef[0].dismiss();
                  showAppInboxEntryActions(activity, entry, includeDismissed, onChanged);
                }));
      }
    }

    AlertDialog.Builder builder =
        new AlertDialog.Builder(activity)
            .setTitle("📥 App Inbox")
            .setView(sc.scrollView)
            .setPositiveButton("Close", null);
    if (dismissedCount > 0 || includeDismissed) {
      builder.setNeutralButton(
          includeDismissed ? "Hide Dismissed" : ("Show Dismissed (" + dismissedCount + ")"),
          (d, w) -> showAppInboxDialogInternal(activity, !includeDismissed, onChanged));
    }
    AlertDialog dlg = builder.create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private static void showAppInboxEntryActions(
      Activity activity,
      AppInboxHelper.InboxEntry entry,
      boolean includeDismissed,
      Runnable onChanged) {
    boolean isSuspendedStatus =
        AppInboxHelper.STATUS_NEW_APP_SUSPENDED.equals(entry.status)
            || AppInboxHelper.STATUS_NEW_BROWSER_BLOCKED.equals(entry.status);
    boolean isStandaloneBrowser =
        AppInboxHelper.STATUS_NEW_BROWSER_BLOCKED.equals(entry.status)
            || SelfControlManager.isStandaloneBrowserApp(activity, entry.packageName);

    List<String> options = new ArrayList<>();
    List<Runnable> handlers = new ArrayList<>();

    int delayMinutes =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_ALLOW_INBOX_APP, entry.packageName);

    options.add(
        delayMinutes == 0
            ? "✅ Allow Full Access (Instant)"
            : ("✅ Allow Full Access (Wait " + delayMinutes + "m)"));
    handlers.add(
        () -> applyOrQueueInboxApproval(activity, entry, true, delayMinutes, onChanged));

    if (isSuspendedStatus && !isStandaloneBrowser) {
      options.add(
          delayMinutes == 0
              ? "🛡️ Allow Native App (Block In-App Browser Only)"
              : ("🛡️ Allow Native App Only (Wait " + delayMinutes + "m)"));
      handlers.add(
          () -> applyOrQueueInboxApproval(activity, entry, false, delayMinutes, onChanged));
    }

    if (entry.dismissed) {
      options.add("↩️ Restore to App Inbox");
      handlers.add(
          () -> {
            SelfControlManager.setAppInboxDismissed(activity, entry.packageName, false);
            if (onChanged != null) onChanged.run();
            showAppInboxDialogInternal(activity, includeDismissed, onChanged);
          });
    } else {
      options.add("Keep Blocked (Dismiss from Inbox)");
      handlers.add(
          () -> {
            SelfControlManager.setAppInboxDismissed(activity, entry.packageName, true);
            Toast.makeText(
                    activity,
                    entry.appLabel + " stays protected and was cleared from the inbox",
                    Toast.LENGTH_SHORT)
                .show();
            if (onChanged != null) onChanged.run();
            showAppInboxDialogInternal(activity, includeDismissed, onChanged);
          });
    }

    new AlertDialog.Builder(activity)
        .setTitle(entry.appLabel)
        .setItems(
            options.toArray(new String[0]),
            (d, which) -> {
              if (which >= 0 && which < handlers.size()) {
                handlers.get(which).run();
              }
            })
        .setNegativeButton(
            "Back",
            (d, w) -> showAppInboxDialogInternal(activity, includeDismissed, onChanged))
        .show();
  }

  private static void applyOrQueueInboxApproval(
      Activity activity,
      AppInboxHelper.InboxEntry entry,
      boolean fullAccess,
      int delayMinutes,
      Runnable onChanged) {
    if (delayMinutes == 0) {
      String outcome =
          SelfControlManager.approveAppInboxPackageDirect(activity, entry.packageName, fullAccess);
      if (outcome == null) {
        Toast.makeText(
                activity, "Could not update " + entry.appLabel, Toast.LENGTH_SHORT)
            .show();
      } else if (!outcome.isEmpty()) {
        Toast.makeText(
                activity,
                entry.appLabel + " is still held by: " + outcome,
                Toast.LENGTH_LONG)
            .show();
      } else {
        Toast.makeText(
                activity,
                fullAccess
                    ? (entry.appLabel + " allowed fully")
                    : (entry.appLabel + " allowed natively (in-app browsers stay blocked)"),
                Toast.LENGTH_SHORT)
            .show();
      }
      if (onChanged != null) onChanged.run();
      return;
    }

    String title =
        fullAccess
            ? ("Allow full access to " + entry.appLabel)
            : ("Allow native app (block in-app browser) for " + entry.appLabel);
    String value = fullAccess ? "full" : "webview_only";
    SelfControlManager.queuePendingChange(
        activity,
        SelfControlManager.ACTION_TYPE_ALLOW_INBOX_APP,
        entry.packageName,
        value,
        title);
    Toast.makeText(
            activity,
            "Queued: " + title + " (ready in " + delayMinutes + "m)",
            Toast.LENGTH_SHORT)
        .show();
    if (onChanged != null) onChanged.run();
  }

  private void refreshAppLifecycleCountsAsync(Context context) {
    if (mAppCountsLoading || context == null) {
      return;
    }
    mAppCountsLoading = true;
    final Context appCtx = context.getApplicationContext();
    mBgExecutor.execute(
        () -> {
          int suspended = 0;
          int hidden = 0;
          try {
            PackageManager pm = appCtx.getPackageManager();
            DevicePolicyManager dpm = appCtx.getSystemService(DevicePolicyManager.class);
            ComponentName admin = DeviceAdminReceiver.getComponentName(appCtx);
            List<ApplicationInfo> apps =
                pm.getInstalledApplications(PackageManager.GET_UNINSTALLED_PACKAGES);
            for (ApplicationInfo info : apps) {
              if (Util.SDK_INT >= VERSION_CODES.N && dpm != null && admin != null) {
                try {
                  if (dpm.isPackageSuspended(admin, info.packageName)) {
                    suspended++;
                  }
                } catch (Exception ignored) {
                }
              }
              if (dpm != null && admin != null) {
                try {
                  if (dpm.isApplicationHidden(admin, info.packageName)) {
                    hidden++;
                  }
                } catch (Exception ignored) {
                }
              }
            }
          } catch (Exception e) {
            Log.w(TAG, "Failed async query of suspended/hidden app counts", e);
          }
          final int finalSuspended = suspended;
          final int finalHidden = hidden;
          mCachedSuspendedCount = finalSuspended;
          mCachedHiddenCount = finalHidden;
          mAppCountsLoading = false;
          mUiHandler.post(
              () -> {
                if (!isAdded() || getActivity() == null) {
                  return;
                }
                if (mManageSuspendedAppsPreference != null) {
                  mManageSuspendedAppsPreference.setSummary(
                      getString(
                          R.string.self_control_manage_suspended_summary, finalSuspended));
                }
                if (mManageHiddenAppsPreference != null) {
                  mManageHiddenAppsPreference.setSummary(
                      getString(R.string.self_control_manage_hidden_summary, finalHidden));
                }
              });
        });
  }

  private static String resolveSelectedElementAction(String baseAction, boolean coverSwitchWithBox) {
    if (!coverSwitchWithBox) {
      return baseAction;
    }
    if (SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_ON.equals(baseAction)) {
      return SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON;
    }
    if (SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_OFF.equals(baseAction)) {
      return SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_OFF;
    }
    return baseAction;
  }

  private void handleShortsAndReelsToggle(boolean enable) {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_SHORTS_REELS, "");
    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setShortsAndReelsBlockedDirect(activity, enable);
      Toast.makeText(
              activity,
              enable ? "Shorts & Reels Blocker enabled" : "Shorts & Reels Blocker disabled",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_SHORTS_REELS,
          "",
          String.valueOf(enable),
          (enable ? "Enable" : "Disable") + " YouTube Shorts & Instagram Reels Blocker");
    }
  }

  private void requestUpdateUrlBlocklistAsKeywords(boolean enable) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_URL_BLOCKLIST_AS_KEYWORDS, "");
    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setUrlBlocklistAsKeywordsDirect(context, enable);
    } else {
      SelfControlManager.queuePendingChange(
          context,
          SelfControlManager.ACTION_TYPE_SET_URL_BLOCKLIST_AS_KEYWORDS,
          SelfControlManager.ACTION_TYPE_SET_URL_BLOCKLIST_AS_KEYWORDS,
          "",
          String.valueOf(enable),
          (enable ? "Enable" : "Disable") + " Blocking Custom Domains as On-Screen Keywords");
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
  }

  private void requestUpdateAllowlistExemptsKeywords(boolean enable) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    // Tightening = disabling exemption so blocked-word checks apply again
    boolean isTightening = !enable;
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_ALLOWLIST_EXEMPTS_KEYWORDS, "");
    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setAllowlistExemptsKeywordsDirect(context, enable);
      Toast.makeText(
              context,
              enable
                  ? "Allowed pages now skip blocked-word checks"
                  : "Allowed pages now check blocked words again",
              Toast.LENGTH_SHORT)
          .show();
    } else {
      SelfControlManager.queuePendingChange(
          context,
          SelfControlManager.ACTION_TYPE_SET_ALLOWLIST_EXEMPTS_KEYWORDS,
          SelfControlManager.ACTION_TYPE_SET_ALLOWLIST_EXEMPTS_KEYWORDS,
          "",
          String.valueOf(enable),
          (enable ? "Skip" : "Require") + " Blocked-Word Checks on Allowed Pages");
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
  }

  private void handleBuiltinDomainsAsKeywordsToggle(boolean enable) {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_BUILTIN_DOMAINS_AS_KEYWORDS, "");
    if ((enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setBuiltinPackDomainsAsKeywordsDirect(activity, enable);
      Toast.makeText(
              activity,
              enable
                  ? "Built-in Domains blocked both as URLs and on-screen keywords"
                  : "Switched Built-in Domains to URL-Only mode",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BUILTIN_DOMAINS_AS_KEYWORDS,
          "",
          String.valueOf(enable),
          (enable ? "Enable" : "Disable")
              + " Blocking Built-in Domains as On-Screen Keywords");
    }
  }

  private void handleSafeAppsDomainOnlyToggle(boolean enable) {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_SAFE_APPS_DOMAIN_ONLY, "");
    // Disabling domain-only tightens screen scanning on safe apps (instant if allowed);
    // Enabling domain-only loosens plain-text scanning in safe apps (cooldown-gated).
    if ((!enable && instantAllowed) || delayMin == 0) {
      SelfControlManager.setSafeAppsDomainOnlyEnabledDirect(activity, enable);
      Toast.makeText(
              activity,
              enable
                  ? "Safe Apps Domain-Only Shield enabled"
                  : "Safe Apps Domain-Only Shield disabled",
              Toast.LENGTH_SHORT)
          .show();
      refreshAllUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_SAFE_APPS_DOMAIN_ONLY,
          "",
          String.valueOf(enable),
          (enable ? "Enable" : "Disable") + " Safe Apps Domain-Only Shield");
    }
  }

  private void openEventDetailAndQuickExceptionDialog(
      Activity activity, SelfControlManager.BlockedEvent ev) {
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SimpleDateFormat sdf = new SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault());
    StringBuilder msg = new StringBuilder();
    msg.append("Time: ").append(sdf.format(new Date(ev.timestamp))).append("\n");
    msg.append("App: ").append(SelfControlManager.getAppLabel(activity, ev.packageName))
        .append(" (").append(ev.packageName).append(")\n");
    msg.append("Rule Triggered: ").append(ev.reason).append("\n");
    if (!TextUtils.isEmpty(ev.detail)) {
      msg.append("Matched Content: ").append(ev.detail).append("\n");
    }
    final SelfControlManager.ExceptionCandidate candidate =
        SelfControlManager.extractExceptionCandidateFromBlockedEvent(ev);
    if (candidate != null) {
      msg.append("\nIf this was a false positive, you can request:\n• ")
          .append(candidate.buttonLabel);
    }

    AlertDialog.Builder b =
        new AlertDialog.Builder(activity)
            .setTitle("Why Was This Blocked?")
            .setMessage(msg.toString())
            .setPositiveButton("Back to Log", (d, w) -> showBlockedEventsLogDialog())
            .setNegativeButton("Close", null);
    if (candidate != null) {
      b.setNeutralButton(
          candidate.actionType == SelfControlManager.ExceptionCandidate.ACTION_WHITELIST_TERM
              ? "✅ Request Whitelist"
              : "📱 Request Exempt App",
          (d, w) -> applyOrQueueExceptionCandidate(activity, candidate));
    }
    b.show();
  }

  private void applyOrQueueExceptionCandidate(
      Activity activity, SelfControlManager.ExceptionCandidate candidate) {
    if (!isHostAlive(activity)) {
      return;
    }
    if (candidate.actionType == SelfControlManager.ExceptionCandidate.ACTION_WHITELIST_TERM) {
      Set<String> oldSet = SelfControlManager.getBuiltinPackExceptionsSet(activity);
      if (oldSet.contains(candidate.value.toLowerCase(Locale.ROOT))) {
        Toast.makeText(activity, "\"" + candidate.value + "\" is already whitelisted.", Toast.LENGTH_SHORT).show();
        return;
      }
      String currentRaw = SelfControlManager.getBuiltinPackExceptionsRaw(activity);
      String newRaw = TextUtils.isEmpty(currentRaw) ? candidate.value : (currentRaw + "\n" + candidate.value);
      int delayMin =
          SelfControlManager.getEffectiveDelayMinutesForAction(
              activity, SelfControlManager.ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS, "");
      if (delayMin == 0) {
        SelfControlManager.setBuiltinPackExceptionsDirect(activity, newRaw);
        Toast.makeText(activity, "Added \"" + candidate.value + "\" to Whitelist", Toast.LENGTH_SHORT).show();
      } else {
        confirmAndQueuePendingChange(
            SelfControlManager.ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS,
            "",
            newRaw,
            candidate.buttonLabel);
      }
    } else if (candidate.actionType == SelfControlManager.ExceptionCandidate.ACTION_EXEMPT_APP) {
      Set<String> currentExempt = new HashSet<>(SelfControlManager.getKeywordExemptPackages(activity));
      Set<String> updated = new HashSet<>(currentExempt);
      if (updated.contains(candidate.value)) {
        Toast.makeText(activity, candidate.value + " is already exempt.", Toast.LENGTH_SHORT).show();
        return;
      }
      updated.add(candidate.value);
      confirmBrowserExemptionIfNeeded(
          activity,
          currentExempt,
          updated,
          () -> {
            int delayMin =
                SelfControlManager.getEffectiveDelayMinutesForAction(
                    activity, SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES, "");
            if (delayMin == 0) {
              SelfControlManager.setKeywordExemptPackagesDirect(activity, updated);
              Toast.makeText(activity, "Exempted " + candidate.value, Toast.LENGTH_SHORT).show();
            } else {
              confirmAndQueuePendingChange(
                  SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES,
                  "",
                  TextUtils.join(",", updated),
                  candidate.buttonLabel);
            }
            refreshAllUi();
          });
      return;
    }
    refreshAllUi();
  }

  private void handleDeepLinkIfNeeded() {
    if (mDeepLinkHandled) {
      return;
    }
    Bundle args = getArguments();
    if (args == null) {
      return;
    }
    String key = args.getString(BaseSearchablePolicyPreferenceFragment.EXTRA_PREFERENCE_KEY);
    if (TextUtils.isEmpty(key)) {
      return;
    }
    mDeepLinkHandled = true;
    mUiHandler.post(
        () -> {
          Activity activity = getActivity();
          if (!isHostAlive(activity)) {
            return;
          }
          if ("blocked_events_log".equals(key)) {
            showBlockActionFeedbackAndAuditLogDialog();
          } else if ("toast_mode".equals(key)) {
            showToastModeDialog();
          } else if ("block_page_delay".equals(key)) {
            showBlockPageDelayConfigDialog();
          } else if ("browser_extensions".equals(key)) {
            showBrowserExtensionsDialog();
          } else if ("browser_blocklist".equals(key)) {
            showUrlBlocklistDialog();
          } else if ("onboarding_wizard".equals(key)) {
            SelfControlOnboardingDialog.show(activity, this::refreshAllUi);
          } else if ("whitelist_center".equals(key)) {
            showWhitelistAndExceptionsHubDialog();
          } else if ("app_shield_hub".equals(key) || "block_in_app_browsers".equals(key)) {
            showAppProtectionTiersHubDialog();
          } else if ("orange_trap_box".equals(key) || "element_block_page_delay".equals(key)) {
            showCustomElementBlockerHubDialog();
          }
        });
  }

  public void openCustomElementPickerFromUi() {
    if (!SelfControlAccessibilityService.startSmartElementPicker()) {
      Activity activity = getActivity();
      if (activity != null) {
        Toast.makeText(
                activity,
                "Please enable CoreDPC Accessibility Service first to use the Element Picker.",
                Toast.LENGTH_LONG)
            .show();
      }
      return;
    }
    Intent home = new Intent(Intent.ACTION_MAIN);
    home.addCategory(Intent.CATEGORY_HOME);
    home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    try {
      startActivity(home);
    } catch (Exception ignored) {
    }
  }

  public void openModifiablePresets() {
    showModifiablePresetDialog();
  }

  public void openWhitelistCenter() {
    showWhitelistAndExceptionsHubDialog();
  }

  public void openBlockedAuditLog() {
    showBlockedEventsLogDialog();
  }

  public void openDelayedChangesList() {
    showPendingChangesListDialog(getActivity(), this::refreshAllUi);
  }

  @Override
  public void onDestroy() {
    super.onDestroy();
    mUiHandler.removeCallbacksAndMessages(null);
    mBgExecutor.shutdownNow();
  }
}
