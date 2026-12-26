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
import android.app.ProgressDialog;
import android.app.admin.DevicePolicyManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build.VERSION_CODES;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import androidx.preference.PreferenceViewHolder;
import androidx.preference.SwitchPreference;
import com.afwsamples.testdpc.DeviceAdminReceiver;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.BaseSearchablePolicyPreferenceFragment;
import com.afwsamples.testdpc.common.Util;
import com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment;
import com.afwsamples.testdpc.policy.selfcontrol.alerts.AccountabilityAlertManager;
import com.afwsamples.testdpc.policy.selfcontrol.alerts.AccountabilityAlertManager.AlertConfig;
import com.afwsamples.testdpc.transferownership.PickTransferComponentFragment;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;

/**
 * Dedicated Administrative & Security Settings fragment for TestDPC Self Control.
 * Centralizes Cooldown Delay, Cloud Backup, Transfer Ownership, Revoke Privileges,
 * Break-Glass Recovery, Battery Optimization, and High-Risk Enterprise Policies.
 */
public class SelfControlSettingsFragment extends BaseSearchablePolicyPreferenceFragment {
  private static final String TAG = "SelfControlSettings";

  public static final String FRAGMENT_TAG = "SelfControlSettingsFragment";

  private static final int REQUEST_CODE_LINK_GDRIVE_BACKUP = 9101;
  private Preference mPendingBannerPreference;

  private static final int REQUEST_CODE_RESTORE_GDRIVE_BACKUP = 9102;
  private static final int REQUEST_CODE_EXPORT_STANDALONE_BACKUP = 9103;
  private static final int REQUEST_CODE_RESTORE_GDRIVE_ALL_FILES_FALLBACK = 9104;

  private static final int[] PRESET_BASELINE_FLOOR_MINUTES = {
    0, 15, 30, 60, 180, 360, 720, 1440, 2880
  };

  private static final String[] BASELINE_POLICY_KEYS = {
    SelfControlManager.BASELINE_POLICY_ADULT_PACK,
    SelfControlManager.BASELINE_POLICY_SAFESEARCH,
    SelfControlManager.BASELINE_POLICY_PRIVATE_DNS,
    SelfControlManager.BASELINE_POLICY_URL_BLOCKLIST,
    SelfControlManager.BASELINE_POLICY_BROWSER_INCOGNITO,
    SelfControlManager.BASELINE_POLICY_YOUTUBE_RESTRICT,
    SelfControlManager.BASELINE_POLICY_UNMANAGED_BROWSERS,
    SelfControlManager.BASELINE_POLICY_LOCK_ACCESSIBILITY,
    SelfControlManager.BASELINE_POLICY_VPN_GUARD,
    SelfControlManager.BASELINE_POLICY_UNKNOWN_SOURCES,
    SelfControlManager.BASELINE_POLICY_DATE_TIME,
    SelfControlManager.BASELINE_POLICY_SAFE_BOOT
  };

  private static final String[] BASELINE_POLICY_LABELS = {
    "Built-in 22,300+ Adult & Threat Filter Pack",
    "Force SafeSearch & Search Engine Access Control",
    "Locked Private DNS (System DoT & Browser DoH)",
    "Website URL Blocklist",
    "Disable Browser Incognito / Private Mode",
    "YouTube Restricted Mode",
    "Auto-Block Unmanaged Browsers",
    "Lock Accessibility Guard in Android Settings",
    "VPN Security & Lockdown Guard",
    "Block External App Installers (Unknown Sources)",
    "Lock System Clock (Auto Time)",
    "Block Safe Mode Boot"
  };

  private DevicePolicyManager mDpm;
  private UserManager mUserManager;
  private ComponentName mAdminComponent;

  private final Handler mUiHandler = new Handler(Looper.getMainLooper());
  private boolean mDeepLinkHandled;
  private ProgressDialog mActiveProgressDialog;

  private InfoPreference mManagementStatusPreference;
  private InfoPreference mCooldownDelayPreference;
  private InfoPreference mUnlockPausePreference;
  private InfoSwitchPreference mInstantTighteningPreference;
  private InfoPreference mBaselineFloorPreference;
  private InfoPreference mToastModePreference;
  private InfoPreference mBlockPageDelayPreference;

  private InfoPreference mGoogleDriveLinkPreference;

  private InfoPreference mEmergencyResetPreference;
  private InfoPreference mPartnerPasscodePreference;
  private InfoPreference mAccountabilityAlertsPreference;

  private PreferenceCategory mAdvancedHardeningCategory;
  private InfoSwitchPreference mDisallowDebuggingPreference;
  private InfoSwitchPreference mDisallowFactoryResetPreference;
  private InfoPreference mFrpPolicyPreference;

  // GitHub Updates & Releases
  private InfoPreference mGithubRepoPreference;

  private static class InfoPreference extends Preference {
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
                    return true;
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

      View switchView = holder.findViewById(android.R.id.switch_widget);
      if (switchView != null) {
        switchView.setClickable(false);
        switchView.setFocusable(false);
      }
    }
  }

  @Override
  public boolean isAvailable(Context context) {
    return true;
  }

  @Override
  public void onCreate(Bundle savedInstanceState) {
    Context context = getActivity();
    mDpm = context.getSystemService(DevicePolicyManager.class);
    mUserManager = context.getSystemService(UserManager.class);
    mAdminComponent = DeviceAdminReceiver.getComponentName(context);
    super.onCreate(savedInstanceState);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    Context prefContext = getPreferenceManager().getContext();
    PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(prefContext);
    setPreferenceScreen(screen);

    mPendingBannerPreference = new Preference(prefContext);
    mPendingBannerPreference.setKey("pending_banner");
    mPendingBannerPreference.setIcon(android.R.drawable.ic_popup_reminder);
    mPendingBannerPreference.setVisible(false);
    mPendingBannerPreference.setOnPreferenceClickListener(
        p -> {
          SelfControlFragment.showPendingChangesListDialog(getActivity(), this::refreshUi);
          return true;
        });
    screen.addPreference(mPendingBannerPreference);

    // 1. Authority, Backups & Updates
    PreferenceCategory setupBackupCategory = new PreferenceCategory(prefContext);
    setupBackupCategory.setKey("settings_setup_backup_category");
    setupBackupCategory.setTitle("🛡️ Authority, Backups & Updates");
    screen.addPreference(setupBackupCategory);

    mManagementStatusPreference =
        new InfoPreference(
            prefContext,
            false,
            () -> showManagementPrivilegesInfoDialog());
    mManagementStatusPreference.setTitle("System Permissions & Authority Health");
    mManagementStatusPreference.setKey("management_mode_status");
    mManagementStatusPreference.setOnPreferenceClickListener(
        pref -> {
          showSystemPermissionsHubDialog();
          return true;
        });
    setupBackupCategory.addPreference(mManagementStatusPreference);

    mGoogleDriveLinkPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_gdrive_link_title,
                    R.string.self_control_gdrive_link_info));
    mGoogleDriveLinkPreference.setTitle("Backup, Export & Import Configuration");
    mGoogleDriveLinkPreference.setKey("google_drive_link");
    mGoogleDriveLinkPreference.setOnPreferenceClickListener(
        pref -> {
          showUnifiedBackupHubDialog();
          return true;
        });
    setupBackupCategory.addPreference(mGoogleDriveLinkPreference);

    mGithubRepoPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_github_repo_title,
                    R.string.self_control_github_repo_info));
    mGithubRepoPreference.setTitle("App Updates & GitLab Releases");
    mGithubRepoPreference.setKey("pref_github_repo_slug");
    mGithubRepoPreference.setOnPreferenceClickListener(
        pref -> {
          showGitHubUpdatesHubDialog();
          return true;
        });
    setupBackupCategory.addPreference(mGithubRepoPreference);

    // 2. Cooldown & Unlock Protection (Single unified Cooldown Delay — no separate Critical Delay)
    PreferenceCategory delayFeedbackCategory = new PreferenceCategory(prefContext);
    delayFeedbackCategory.setKey("settings_delay_feedback_category");
    delayFeedbackCategory.setTitle("⏱️ Cooldown & Unlock Protection");
    delayFeedbackCategory.setInitialExpandedChildrenCount(3);
    screen.addPreference(delayFeedbackCategory);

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
          SelfControlFragment.showDelaySelectionDialog(getActivity(), this::refreshUi);
          return true;
        });
    delayFeedbackCategory.addPreference(mCooldownDelayPreference);

    mUnlockPausePreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Unlock Pause & Reminder Note",
                    "Shows an optional personal reminder note and adds a short 0s–60s pause before confirming ready unlocks.\n\n"
                        + "Recommended scope skips the pause for accidental website, keyword, or app false positives while still pausing before disabling core shields or uninstalling."));
    mUnlockPausePreference.setTitle("⏸️ Unlock Pause & Reminder Note");
    mUnlockPausePreference.setKey("unlock_pause");
    mUnlockPausePreference.setOnPreferenceClickListener(
        pref -> {
          showUnlockPauseConfigDialog();
          return true;
        });
    delayFeedbackCategory.addPreference(mUnlockPausePreference);

    mInstantTighteningPreference =
        new InfoSwitchPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_instant_tightening_title,
                    R.string.self_control_instant_tightening_info));
    mInstantTighteningPreference.setTitle(R.string.self_control_instant_tightening_title);
    mInstantTighteningPreference.setKey("instant_tightening");
    mInstantTighteningPreference.setSummary(R.string.self_control_instant_tightening_summary);
    mInstantTighteningPreference.setOnPreferenceChangeListener(
        (pref, newValue) -> {
          handleInstantTighteningToggle((Boolean) newValue);
          return false;
        });
    delayFeedbackCategory.addPreference(mInstantTighteningPreference);

    mToastModePreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_toast_mode_title,
                    R.string.self_control_toast_mode_summary));
    mToastModePreference.setTitle(R.string.self_control_toast_mode_title);
    mToastModePreference.setKey("toast_mode");
    mToastModePreference.setOnPreferenceClickListener(
        pref -> {
          SelfControlFragment.showToastModeDialog(getActivity(), this::refreshUi);
          return true;
        });
    delayFeedbackCategory.addPreference(mToastModePreference);

    mBlockPageDelayPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "⏱️ Mandatory Block Page Delay",
                    "Sets the escalating mandatory wait before dismissing full-screen block pages and accidental/deliberate Orange Trap Box taps. Increasing wait is instant when tightening; decreasing respects your Self-Control cooldown."));
    mBlockPageDelayPreference.setTitle("⏱️ Mandatory Block Page Wait Delay");
    mBlockPageDelayPreference.setKey("block_page_delay");
    mBlockPageDelayPreference.setOnPreferenceClickListener(
        pref -> {
          SelfControlFragment.showBlockPageDelayConfigDialog(getActivity(), this::refreshUi);
          return true;
        });
    delayFeedbackCategory.addPreference(mBlockPageDelayPreference);

    // 3. Recovery & Ownership
    PreferenceCategory recoveryCategory = new PreferenceCategory(prefContext);
    recoveryCategory.setKey("settings_recovery_category");
    recoveryCategory.setTitle("🔑 Recovery & Ownership");
    screen.addPreference(recoveryCategory);

    mPartnerPasscodePreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_passcode_title, R.string.self_control_passcode_info));
    mPartnerPasscodePreference.setTitle(R.string.self_control_passcode_title);
    mPartnerPasscodePreference.setKey("partner_passcode");
    mPartnerPasscodePreference.setOnPreferenceClickListener(
        pref -> {
          showPartnerPasscodeDialog();
          return true;
        });
    recoveryCategory.addPreference(mPartnerPasscodePreference);

    mAccountabilityAlertsPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_alerts_title, R.string.self_control_alerts_info));
    mAccountabilityAlertsPreference.setTitle(R.string.self_control_alerts_title);
    mAccountabilityAlertsPreference.setKey("accountability_alerts");
    mAccountabilityAlertsPreference.setOnPreferenceClickListener(
        pref -> {
          showAccountabilityAlertsDialog();
          return true;
        });
    recoveryCategory.addPreference(mAccountabilityAlertsPreference);

    mEmergencyResetPreference =
        new InfoPreference(
            prefContext,
            true,
            () ->
                showInfoDialog(
                    R.string.self_control_emergency_reset_title,
                    R.string.self_control_emergency_reset_info));
    mEmergencyResetPreference.setTitle("🔄 Reset Policies, Unenroll or Transfer Ownership");
    mEmergencyResetPreference.setKey("emergency_reset");
    mEmergencyResetPreference.setSummary(
        "Reset all policies, unenroll CoreDPC, or transfer ownership to another DPC");
    mEmergencyResetPreference.setOnPreferenceClickListener(
        pref -> {
          showResetOrUnenrollHubDialog();
          return true;
        });
    recoveryCategory.addPreference(mEmergencyResetPreference);

    // 4. Advanced Hardening & Danger Zone (collapsed by default)
    mAdvancedHardeningCategory = new PreferenceCategory(prefContext);
    mAdvancedHardeningCategory.setKey("settings_advanced_hardening_category");
    mAdvancedHardeningCategory.setTitle("🔒 Advanced Hardening & Danger Zone");
    mAdvancedHardeningCategory.setInitialExpandedChildrenCount(0);
    screen.addPreference(mAdvancedHardeningCategory);

    mDisallowDebuggingPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_DEBUGGING_FEATURES,
            R.string.self_control_disallow_debugging_title,
            R.string.self_control_disallow_debugging_summary,
            R.string.self_control_disallow_debugging_info,
            true);
    mAdvancedHardeningCategory.addPreference(mDisallowDebuggingPreference);

    mDisallowFactoryResetPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_FACTORY_RESET,
            R.string.self_control_disallow_factory_reset_title,
            R.string.self_control_disallow_factory_reset_summary,
            R.string.self_control_disallow_factory_reset_info,
            true);
    mAdvancedHardeningCategory.addPreference(mDisallowFactoryResetPreference);

    if (Util.isDeviceOwner(prefContext)) {
      mFrpPolicyPreference =
          new InfoPreference(
              prefContext,
              true,
              () ->
                  showInfoDialog(
                      R.string.self_control_frp_policy_title,
                      R.string.self_control_frp_policy_info));
      mFrpPolicyPreference.setTitle(R.string.self_control_frp_policy_title);
      mFrpPolicyPreference.setKey("frp_policy");
      mFrpPolicyPreference.setSummary(R.string.self_control_frp_policy_summary);
      mFrpPolicyPreference.setOnPreferenceClickListener(
          pref -> {
            try {
              mDpm.getFactoryResetProtectionPolicy(mAdminComponent);
            } catch (UnsupportedOperationException | SecurityException e) {
              Activity activity = getActivity();
              if (activity != null && !activity.isFinishing()) {
                new AlertDialog.Builder(activity)
                    .setTitle("FRP Not Supported on This Device")
                    .setIcon(android.R.drawable.ic_dialog_alert)
                    .setMessage(
                        "Enterprise Factory Reset Protection requires hardware Persistent Data Block support (OEM FRP partition).\n\n"
                            + "This device or emulator does not support this service, so FRP cannot be enabled.\n\n("
                            + e.getMessage()
                            + ")")
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
              }
              return true;
            } catch (Exception ignored) {
            }

            showEnterpriseFrpPreWarningDialog(
                () -> {
                  Activity act = getActivity();
                  if (!isAdded()
                      || act == null
                      || act.isFinishing()
                      || getFragmentManager() == null) {
                    return;
                  }
                  getFragmentManager()
                      .beginTransaction()
                      .addToBackStack(SelfControlSettingsFragment.class.getName())
                      .replace(R.id.container, new FactoryResetProtectionPolicyFragment())
                      .commit();
                });
            return true;
          });
      mAdvancedHardeningCategory.addPreference(mFrpPolicyPreference);
    }
  }

  @Override
  public void onResume() {
    super.onResume();
    Activity activity = getActivity();
    if (activity != null && activity.getActionBar() != null) {
      activity.getActionBar().setTitle(R.string.self_control_admin_settings_title);
    }
    if (activity != null) {
      activity.invalidateOptionsMenu();
      SelfControlManager.checkAndNotifyZeroDelay(activity);
    }
    refreshUi();
    handleDeepLinkIfNeeded();
  }

  @Override
  public void onPause() {
    super.onPause();
    mUiHandler.removeCallbacksAndMessages(null);
  }

  @Override
  public void onStop() {
    super.onStop();
    Activity activity = getActivity();
    if (activity != null) {
      activity.invalidateOptionsMenu();
      SelfControlManager.checkAndNotifyZeroDelay(activity);
    }
  }

  @Override
  public void onDestroyView() {
    mUiHandler.removeCallbacksAndMessages(null);
    dismissActiveProgressDialog();
    super.onDestroyView();
  }

  @Override
  public void onDetach() {
    dismissActiveProgressDialog();
    super.onDetach();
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
          if (!isAdded() || activity == null || activity.isFinishing()) {
            return;
          }
          if ("baseline_policies".equals(key)) {
            showBaselinePoliciesDialog();
          }
        });
  }

  private boolean isFragmentUiAlive(Activity activity) {
    return isAdded()
        && activity != null
        && !activity.isFinishing()
        && !activity.isDestroyed();
  }

  private void dismissActiveProgressDialog() {
    if (mActiveProgressDialog != null) {
      try {
        if (mActiveProgressDialog.isShowing()) {
          mActiveProgressDialog.dismiss();
        }
      } catch (Exception ignored) {
      }
      mActiveProgressDialog = null;
    }
  }

  private void refreshUi() {
    Context context = getActivity();
    if (context == null) {
      return;
    }

    SelfControlFragment.updatePendingBannerPreference(context, mPendingBannerPreference);

    if (mManagementStatusPreference != null) {
      String authShort;
      int authMode = SelfControlManager.getAuthorityMode(context);
      if (authMode == SelfControlManager.AUTHORITY_DEVICE_OWNER) {
        authShort = "Authority: DO ✅";
      } else if (authMode == SelfControlManager.AUTHORITY_PERSONAL_PO) {
        authShort = "Authority: Personal PO ⚠️";
      } else if (authMode == SelfControlManager.AUTHORITY_WORK_PROFILE_PO) {
        authShort = "Authority: Work Profile ⚠️";
      } else if (authMode == SelfControlManager.AUTHORITY_ADMIN_ONLY) {
        authShort = "Authority: DA ⚠️";
      } else {
        authShort = "Authority: None ⚠️";
      }
      boolean hasUsage = SelfControlManager.hasUsageStatsPermission(context);
      boolean hasSecure = SelfControlManager.hasWriteSecureSettingsPermission(context);
      boolean hasBattery = SelfControlManager.isIgnoringBatteryOptimizations(context);
      mManagementStatusPreference.setSummary(
          authShort
              + " | Usage: " + (hasUsage ? "✅" : "⚠️")
              + " | ADB Recovery: " + (hasSecure ? "✅" : "⚠️")
              + " | Battery: " + (hasBattery ? "✅" : "⚠️"));
    }

    if (mCooldownDelayPreference != null) {
      int delayMin = SelfControlManager.getDelayMinutes(context);
      if (delayMin == 0) {
        mCooldownDelayPreference.setSummary(
            "0 minutes (Testing Mode — changes apply instantly)");
      } else {
        mCooldownDelayPreference.setSummary(
            formatMinutesLabel(delayMin) + " — weakening shields waits out this cooldown");
      }
    }
    if (mUnlockPausePreference != null) {
      int pauseSec = SelfControlManager.getUnlockPauseSeconds(context);
      boolean critOnly = SelfControlManager.isUnlockPauseCriticalOnly(context);
      boolean hasNote = !TextUtils.isEmpty(SelfControlManager.getCommitmentNote(context));
      String summary;
      if (pauseSec <= 0) {
        summary = "Off (0s) — Instant confirm after cooldown";
      } else {
        summary =
            pauseSec + "s • " + (critOnly ? "Core Shields & Uninstall only" : "All pending unlocks");
      }
      if (hasNote) {
        summary += " • Note set";
      }
      mUnlockPausePreference.setSummary(summary);
    }
    if (mInstantTighteningPreference != null) {
      mInstantTighteningPreference.setChecked(
          SelfControlManager.isInstantTighteningAllowed(context));
    }
    if (mToastModePreference != null) {
      int toastMode = SelfControlManager.getScreenBlockToastMode(context);
      String modeLabel = "Standard ('Restricted by Device Policy')";
      if (toastMode == SelfControlManager.TOAST_MODE_CUSTOM) modeLabel = "Custom Message";
      else if (toastMode == SelfControlManager.TOAST_MODE_DIAGNOSTIC) {
        modeLabel = "Diagnostic Masked";
      } else if (toastMode == SelfControlManager.TOAST_MODE_DISCREET) modeLabel = "Discreet";
      else if (toastMode == SelfControlManager.TOAST_MODE_SILENT) modeLabel = "Silent (No Popup)";
      mToastModePreference.setSummary("Current: " + modeLabel);
    }
    if (mBlockPageDelayPreference != null) {
      int baseSec = SelfControlManager.getBlockPageBaseDelaySeconds(context);
      mBlockPageDelayPreference.setSummary(
          "Current: " + baseSec + "s base wait (escalating on repeat/trap taps)");
    }
    if (mPartnerPasscodePreference != null) {
      mPartnerPasscodePreference.setSummary(
          SelfControlManager.hasPartnerPasscode(context)
              ? R.string.self_control_passcode_set
              : R.string.self_control_passcode_not_set);
    }
    if (mAccountabilityAlertsPreference != null) {
      AlertConfig alertCfg = AccountabilityAlertManager.getConfig(context);
      if (!alertCfg.enabled) {
        mAccountabilityAlertsPreference.setSummary(R.string.self_control_alerts_summary_off);
      } else {
        int queued = AccountabilityAlertManager.getPendingOutboxCount(context);
        String fmt =
            AccountabilityAlertManager.FORMAT_JSON_WEBHOOK.equals(alertCfg.payloadFormat)
                ? "JSON"
                : "ntfy";
        String summary =
            "Active (" + fmt + " • " + alertCfg.countEnabledTriggers() + " triggers"
                + (queued > 0 ? " • " + queued + " queued" : "")
                + ")";
        mAccountabilityAlertsPreference.setSummary(summary);
      }
    }
    if (mGoogleDriveLinkPreference != null) {
      String linkedUri = SelfControlManager.getLinkedGoogleDriveBackupUri(context);
      if (TextUtils.isEmpty(linkedUri)) {
        mGoogleDriveLinkPreference.setSummary(
            "Auto-Backup: Not linked — Tap to link file, import, or export JSON");
      } else {
        String fileName = SelfControlManager.getLinkedBackupDisplayName(context);
        mGoogleDriveLinkPreference.setSummary(
            "Auto-Backup Active ("
                + fileName
                + ") — Tap to save, import, or export");
      }
    }
    if (mDisallowDebuggingPreference != null) {
      mDisallowDebuggingPreference.setChecked(
          mUserManager.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES));
    }
    if (mDisallowFactoryResetPreference != null) {
      boolean osResetBlocked = mUserManager.hasUserRestriction(UserManager.DISALLOW_FACTORY_RESET);
      boolean a11yResetBlocked = SelfControlManager.isAccessibilityFactoryResetGuardEnabled(context);
      mDisallowFactoryResetPreference.setChecked(osResetBlocked || a11yResetBlocked);
      if (Util.isDeviceOwner(context)) {
        mDisallowFactoryResetPreference.setSummary(R.string.self_control_disallow_factory_reset_summary);
      } else {
        mDisallowFactoryResetPreference.setSummary(
            a11yResetBlocked
                ? "✅ Protected via Accessibility Factory Reset Screen Guard (Profile Owner fallback)"
                : "Profile Owner Mode — Enable to block Settings Reset / Erase all data via Accessibility");
      }
    }
    if (mFrpPolicyPreference != null) {
      boolean supported = true;
      android.app.admin.FactoryResetProtectionPolicy activeFrp = null;
      try {
        activeFrp = mDpm.getFactoryResetProtectionPolicy(mAdminComponent);
      } catch (UnsupportedOperationException | SecurityException e) {
        supported = false;
      } catch (Exception ignored) {
      }
      if (!supported) {
        mFrpPolicyPreference.setSummary(
            "⚠️ Hardware Unsupported — Device/emulator lacks Persistent Data Block partition");
      } else if (activeFrp != null && Util.SDK_INT >= VERSION_CODES.R) {
        List<String> accIds = activeFrp.getFactoryResetProtectionAccounts();
        boolean isArmed = activeFrp.isFactoryResetProtectionEnabled();
        if (isArmed) {
          List<String> labels = new ArrayList<>();
          for (String id : accIds) {
            String lbl = SelfControlManager.getEfrpAccountLabel(context, id);
            labels.add(TextUtils.isEmpty(lbl) ? ("ID:" + id.substring(0, Math.min(6, id.length())) + "…") : lbl);
          }
          String lblStr = labels.isEmpty() ? "No accounts" : TextUtils.join(", ", labels);
          mFrpPolicyPreference.setSummary(
              "🔴 REAL LOCK ARMED (" + lblStr + ") — Disable or export Recovery Sheet before long storage!");
        } else if (!accIds.isEmpty()) {
          mFrpPolicyPreference.setSummary(
              "⚪ Configured (" + accIds.size() + " account ID(s)) — Currently Disabled (Safe)");
        } else {
          mFrpPolicyPreference.setSummary(R.string.self_control_frp_policy_summary);
        }
      } else {
        mFrpPolicyPreference.setSummary(R.string.self_control_frp_policy_summary);
      }
    }
    if (mAdvancedHardeningCategory != null) {
      int activeCount = 0;
      if (mDisallowDebuggingPreference != null && mDisallowDebuggingPreference.isChecked()) {
        activeCount++;
      }
      if (mDisallowFactoryResetPreference != null && mDisallowFactoryResetPreference.isChecked()) {
        activeCount++;
      }
      mAdvancedHardeningCategory.setTitle(
          activeCount > 0
              ? "🔒 Advanced Hardening & Danger Zone (" + activeCount + " active)"
              : "🔒 Advanced Hardening & Danger Zone");
    }
    if (mGithubRepoPreference != null) {
      String ver =
          "v"
              + GitHubUpdateManager.getCurrentVersionName(context)
              + " ("
              + GitHubUpdateManager.getCurrentVersionCode(context)
              + ")";
      if (!CoreDpcBuildConfig.isSelfUpdaterEnabled(context)) {
        mGithubRepoPreference.setSummary(
            "Installed: " + ver + " | Updates managed by F-Droid / IzzyOnDroid");
      } else {
        String slug = GitHubUpdateManager.getRepoSlug(context);
        boolean autoCheck = GitHubUpdateManager.isAutoCheckEnabled(context);
        String repoStr = TextUtils.isEmpty(slug) ? "Repo: Not set" : ("Repo: " + slug);
        mGithubRepoPreference.setSummary(
            "Installed: "
                + ver
                + " | "
                + repoStr
                + " | Auto-Check: "
                + (autoCheck ? "On" : "Off"));
      }
    }

    SelfControlManager.checkAndNotifyZeroDelay(context);
    SelfControlManager.triggerAutoBackupSync(context);
  }

  private InfoSwitchPreference createRestrictionSwitch(
      Context prefContext,
      String restrictionKey,
      int titleRes,
      int summaryRes,
      int infoRes,
      boolean isDanger) {
    InfoSwitchPreference pref =
        new InfoSwitchPreference(prefContext, isDanger, () -> showInfoDialog(titleRes, infoRes));
    pref.setKey(restrictionKey);
    pref.setTitle(titleRes);
    pref.setSummary(summaryRes);
    pref.setOnPreferenceChangeListener(
        (p, newValue) -> {
          boolean enable = (Boolean) newValue;
          if (enable && isDanger) {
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

  private void handleInstantTighteningToggle(boolean enable) {
    Activity context = getActivity();
    if (!isAdded() || context == null || context.isFinishing()) {
      return;
    }
    if (enable) {
      SelfControlManager.setInstantTighteningAllowedDirect(context, true);
      Toast.makeText(context, R.string.self_control_instant_tightening_title, Toast.LENGTH_SHORT)
          .show();
      refreshUi();
    } else {
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_INSTANT_TIGHTENING,
          "",
          "false",
          getString(R.string.self_control_pending_disable_instant_tightening));
    }
  }

  private void handleUserRestrictionToggle(
      String restrictionKey, String displayTitle, boolean enable) {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    if (enable
        && SelfControlManager.isDeviceOwnerOnlyRestriction(restrictionKey)
        && !Util.isDeviceOwner(activity)) {
      refreshUi();
      if (UserManager.DISALLOW_FACTORY_RESET.equals(restrictionKey)) {
        new AlertDialog.Builder(activity)
            .setTitle("Profile Owner: Enable Accessibility Reset Guard?")
            .setMessage(
                "OS-level 'Block Factory Reset' (DISALLOW_FACTORY_RESET) requires Device Owner authority and is blocked by Android in Profile Owner / Standard mode.\n\n"
                    + "🔒 Profile Owner Fallback:\nCoreDPC's Accessibility Factory Reset Screen Guard automatically intercepts Settings → Reset / Erase all data pages and dialogs.")
            .setPositiveButton(
                "Enable Accessibility Reset Guard",
                (d, w) -> {
                  if (SelfControlManager.isInstantTighteningAllowed(activity)
                      || SelfControlManager.getEffectiveDelayMinutesForAction(
                              activity,
                              SelfControlManager.ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD,
                              "")
                          == 0) {
                    SelfControlManager.setAccessibilityFactoryResetGuardDirect(activity, true);
                    Toast.makeText(
                            activity,
                            "Factory Reset Screen Guard enabled",
                            Toast.LENGTH_SHORT)
                        .show();
                  } else {
                    confirmAndQueuePendingChange(
                        SelfControlManager.ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD,
                        "",
                        "true",
                        "Enable Factory Reset Screen Guard (Accessibility)");
                  }
                  refreshUi();
                })
            .setNegativeButton(android.R.string.ok, null)
            .show();
      } else {
        Toast.makeText(
                activity,
                displayTitle + " requires Device Owner authority.",
                Toast.LENGTH_LONG)
            .show();
      }
      return;
    }
    if (!enable
        && UserManager.DISALLOW_FACTORY_RESET.equals(restrictionKey)
        && !Util.isDeviceOwner(activity)
        && SelfControlManager.isAccessibilityFactoryResetGuardEnabled(activity)) {
      int a11yDelayMin =
          SelfControlManager.getEffectiveDelayMinutesForAction(
              activity, SelfControlManager.ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD, "");
      if (a11yDelayMin == 0) {
        SelfControlManager.setAccessibilityFactoryResetGuardDirect(activity, false);
        Toast.makeText(activity, "Factory Reset Screen Guard disabled", Toast.LENGTH_SHORT).show();
        refreshUi();
      } else {
        confirmAndQueuePendingChange(
            SelfControlManager.ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD,
            "",
            "false",
            "Disable Factory Reset Screen Guard (Accessibility)");
      }
      return;
    }
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION, restrictionKey);

    if (enable) {
      if (instantAllowed || delayMin == 0) {
        SelfControlManager.applyUserRestrictionWithAutoTime(activity, restrictionKey, true);
        Toast.makeText(activity, displayTitle + " enabled", Toast.LENGTH_SHORT).show();
        refreshUi();
      } else {
        confirmAndQueuePendingChange(
            SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION,
            restrictionKey,
            "true",
            getString(R.string.self_control_pending_enable_restriction, displayTitle));
      }
    } else {
      if (delayMin == 0) {
        SelfControlManager.applyUserRestrictionWithAutoTime(activity, restrictionKey, false);
        Toast.makeText(activity, displayTitle + " disabled", Toast.LENGTH_SHORT).show();
        refreshUi();
      } else {
        confirmAndQueuePendingChange(
            SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION,
            restrictionKey,
            "false",
            getString(R.string.self_control_pending_disable_restriction, displayTitle));
      }
    }
  }

  private void showUnlockPauseConfigDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final int currentSec = SelfControlManager.getUnlockPauseSeconds(activity);
    final boolean currentCritOnly = SelfControlManager.isUnlockPauseCriticalOnly(activity);
    final String currentNote = SelfControlManager.getCommitmentNote(activity);

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    float density = activity.getResources().getDisplayMetrics().density;

    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Short Pause & Reminder Before Unlocking",
            "Adds an optional 0s–60s pause when confirming ready unlocks and shows your reminder note on the confirmation screen."));

    final TextView durationLabel = new TextView(activity);
    durationLabel.setTextSize(15f);
    durationLabel.setPadding(0, (int) (10 * density), 0, (int) (4 * density));
    durationLabel.setText(
        "Unlock Pause Duration: " + (currentSec == 0 ? "Off (0s)" : (currentSec + "s")));
    sc.body.addView(durationLabel);

    final SeekBar seekBar = new SeekBar(activity);
    seekBar.setMax(SelfControlManager.MAX_UNLOCK_PAUSE_SECONDS / SelfControlManager.UNLOCK_PAUSE_STEP_SECONDS);
    seekBar.setProgress(currentSec / SelfControlManager.UNLOCK_PAUSE_STEP_SECONDS);
    seekBar.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          @Override
          public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
            int sec = progress * SelfControlManager.UNLOCK_PAUSE_STEP_SECONDS;
            durationLabel.setText("Unlock Pause Duration: " + (sec == 0 ? "Off (0s)" : (sec + "s")));
          }

          @Override
          public void onStartTrackingTouch(SeekBar bar) {}

          @Override
          public void onStopTrackingTouch(SeekBar bar) {}
        });
    sc.body.addView(seekBar);

    TextView scopeHeading = new TextView(activity);
    scopeHeading.setText("Unlock Pause Scope");
    scopeHeading.setPadding(0, (int) (12 * density), 0, (int) (4 * density));
    sc.body.addView(scopeHeading);

    final RadioGroup scopeGroup = new RadioGroup(activity);
    final RadioButton rbCritical = new RadioButton(activity);
    rbCritical.setId(View.generateViewId());
    rbCritical.setText("Core Shields & Uninstall Only (Recommended)");
    final RadioButton rbAll = new RadioButton(activity);
    rbAll.setId(View.generateViewId());
    rbAll.setText("All Pending Unlocks");
    scopeGroup.addView(rbCritical);
    scopeGroup.addView(rbAll);
    scopeGroup.check(currentCritOnly ? rbCritical.getId() : rbAll.getId());
    sc.body.addView(scopeGroup);

    TextView scopeHint = new TextView(activity);
    scopeHint.setTextSize(12f);
    scopeHint.setPadding(0, (int) (2 * density), 0, (int) (10 * density));
    scopeHint.setText(
        "Recommended: skips the pause on accidental website, keyword, or app false positives while still pausing before disabling core shields or uninstalling.");
    sc.body.addView(scopeHint);

    TextView noteLabel = new TextView(activity);
    noteLabel.setText("Optional Reminder Note (saved locally):");
    sc.body.addView(noteLabel);

    final EditText noteInput =
        SelfControlDialogUi.createStyledInput(
            activity, "Why I locked this (shown before unlocking)", currentNote);
    noteInput.setSingleLine(false);
    noteInput.setMaxLines(3);
    sc.body.addView(noteInput);

    new AlertDialog.Builder(activity)
        .setTitle("⏸️ Unlock Pause & Reminder Note")
        .setView(sc.scrollView)
        .setPositiveButton(
            "Save",
            (dialog, which) -> {
              int newSec = seekBar.getProgress() * SelfControlManager.UNLOCK_PAUSE_STEP_SECONDS;
              boolean newCritOnly = (scopeGroup.getCheckedRadioButtonId() == rbCritical.getId());
              SelfControlManager.setCommitmentNoteDirect(activity, noteInput.getText().toString());

              if (newSec == currentSec && newCritOnly == currentCritOnly) {
                Toast.makeText(activity, "Reminder note saved", Toast.LENGTH_SHORT).show();
                refreshUi();
                return;
              }
              boolean isTighter =
                  SelfControlManager.isUnlockPauseConfigTighter(
                      currentSec, currentCritOnly, newSec, newCritOnly);
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_UNLOCK_PAUSE, "");
              if ((isTighter && instantAllowed) || delayMin == 0) {
                SelfControlManager.setUnlockPauseConfigDirect(activity, newSec, newCritOnly);
                Toast.makeText(activity, "Unlock pause settings updated", Toast.LENGTH_SHORT)
                    .show();
                refreshUi();
              } else {
                try {
                  org.json.JSONObject payload = new org.json.JSONObject();
                  payload.put("seconds", newSec);
                  payload.put("criticalOnly", newCritOnly);
                  String label =
                      newSec == 0
                          ? "Disable Unlock Pause"
                          : ("Set Unlock Pause to "
                              + newSec
                              + "s ("
                              + (newCritOnly ? "Core shields only" : "All unlocks")
                              + ")");
                  confirmAndQueuePendingChange(
                      SelfControlManager.ACTION_TYPE_SET_UNLOCK_PAUSE,
                      "",
                      payload.toString(),
                      label);
                } catch (Exception e) {
                  Toast.makeText(activity, "Failed to queue unlock pause change", Toast.LENGTH_SHORT)
                      .show();
                }
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showAccountabilityAlertsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final AlertConfig current = AccountabilityAlertManager.getConfig(activity);
    float density = activity.getResources().getDisplayMetrics().density;
    int pad = (int) (16 * density);

    ScrollView scroll = new ScrollView(activity);
    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    layout.setPadding(pad, pad, pad, pad);
    scroll.addView(layout);

    layout.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Zero Browsing History Sent",
            "Sends instant push alerts to your phone or a trusted partner via ntfy, Discord, or Slack on cooldown, override, or tamper events. Zero websites or browsing history are ever sent."));

    final Switch enableSwitch = new Switch(activity);
    enableSwitch.setText("Enable Alert Notifications");
    enableSwitch.setChecked(current.enabled);
    enableSwitch.setPadding(0, (int) (8 * density), 0, (int) (4 * density));
    layout.addView(enableSwitch);

    TextView urlLabel = new TextView(activity);
    urlLabel.setText("HTTPS Endpoint URL (ntfy.sh, Discord, or Slack):");
    urlLabel.setPadding(0, (int) (8 * density), 0, 0);
    layout.addView(urlLabel);

    final EditText urlInput = new EditText(activity);
    urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    urlInput.setHint("https://ntfy.sh/your-private-topic");
    urlInput.setText(current.endpointUrl);
    layout.addView(urlInput);

    LinearLayout ntfyRow = new LinearLayout(activity);
    ntfyRow.setOrientation(LinearLayout.HORIZONTAL);

    Button genBtn = new Button(activity);
    genBtn.setAllCaps(false);
    genBtn.setText("⚡ Generate Private ntfy Topic");
    LinearLayout.LayoutParams genLp =
        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    ntfyRow.addView(genBtn, genLp);

    final Button copyTopicBtn = new Button(activity);
    copyTopicBtn.setAllCaps(false);
    copyTopicBtn.setText("📋 Copy Topic");
    String initialTopic = AccountabilityAlertManager.extractNtfyTopic(current.endpointUrl);
    copyTopicBtn.setVisibility(initialTopic != null ? View.VISIBLE : View.GONE);
    ntfyRow.addView(copyTopicBtn);
    layout.addView(ntfyRow);

    // Collapsible 30-second setup guide
    final TextView guideHeader = new TextView(activity);
    guideHeader.setText("▸ ❓ How to set up alerts (30 seconds)");
    guideHeader.setPadding(0, (int) (10 * density), 0, (int) (4 * density));
    guideHeader.setTextColor(0xFF2563EB);
    layout.addView(guideHeader);

    final TextView guideBody = new TextView(activity);
    guideBody.setVisibility(View.GONE);
    guideBody.setTextSize(12.5f);
    guideBody.setPadding(
        (int) (10 * density), (int) (6 * density), (int) (10 * density), (int) (8 * density));
    guideBody.setText(
        "ntfy.sh (Easiest):\n"
            + "1. Tap 'Generate Private ntfy Topic' above and tap Save.\n"
            + "2. Install the free ntfy app (Android/iOS) — no account needed.\n"
            + "3. Tap '+' in ntfy → paste the copied topic → tap 'Send Test Alert'.\n\n"
            + "Discord:\n"
            + "Server Settings → Integrations → Webhooks → New Webhook → Copy Webhook URL → paste above.\n\n"
            + "Slack:\n"
            + "Incoming Webhooks → Add to channel → Copy Webhook URL → paste above.");
    layout.addView(guideBody);
    guideHeader.setOnClickListener(
        v -> {
          boolean show = guideBody.getVisibility() != View.VISIBLE;
          guideBody.setVisibility(show ? View.VISIBLE : View.GONE);
          guideHeader.setText(
              (show ? "▾ " : "▸ ") + "❓ How to set up alerts (30 seconds)");
        });

    final CheckBox cbRequested = new CheckBox(activity);
    cbRequested.setText("Notify when a Cooldown unlock is requested");
    cbRequested.setChecked(current.notifyCooldownRequested);
    layout.addView(cbRequested);

    final CheckBox cbConfirmed = new CheckBox(activity);
    cbConfirmed.setText("Notify when a Cooldown change is applied");
    cbConfirmed.setChecked(current.notifyCooldownConfirmed);
    layout.addView(cbConfirmed);

    final CheckBox cbPasscode = new CheckBox(activity);
    cbPasscode.setText("Notify when Emergency Override Passcode is used");
    cbPasscode.setChecked(current.notifyPasscodeUsed);
    layout.addView(cbPasscode);

    final CheckBox cbTamper = new CheckBox(activity);
    cbTamper.setText("Notify on tamper attempts (throttled 5m)");
    cbTamper.setChecked(current.notifyTamperAttempt);
    layout.addView(cbTamper);

    // Collapsible Advanced section (Format, Bearer Token, Device Name)
    final boolean expandAdvByDefault =
        AccountabilityAlertManager.FORMAT_JSON_WEBHOOK.equals(current.payloadFormat)
            || !TextUtils.isEmpty(current.bearerToken);
    final TextView advHeader = new TextView(activity);
    advHeader.setPadding(0, (int) (10 * density), 0, (int) (4 * density));
    advHeader.setTextColor(0xFF2563EB);
    advHeader.setText(
        (expandAdvByDefault ? "▾ " : "▸ ") + "⚙️ Advanced (Format, Auth Token, Device Name)");
    layout.addView(advHeader);

    final LinearLayout advContainer = new LinearLayout(activity);
    advContainer.setOrientation(LinearLayout.VERTICAL);
    advContainer.setVisibility(expandAdvByDefault ? View.VISIBLE : View.GONE);

    final String[] formatLabels = {
      "ntfy.sh / Self-Hosted ntfy (Recommended)",
      "JSON Webhook (Discord / Slack / Custom)"
    };
    final Spinner formatSpinner = new Spinner(activity);
    formatSpinner.setAdapter(
        new ArrayAdapter<>(
            activity, android.R.layout.simple_spinner_dropdown_item, formatLabels));
    formatSpinner.setSelection(
        AccountabilityAlertManager.FORMAT_JSON_WEBHOOK.equals(current.payloadFormat) ? 1 : 0);
    advContainer.addView(formatSpinner);

    final EditText tokenInput = new EditText(activity);
    tokenInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    tokenInput.setHint("Optional Bearer Token (self-hosted ntfy / auth)");
    tokenInput.setText(current.bearerToken);
    advContainer.addView(tokenInput);

    final EditText deviceInput = new EditText(activity);
    deviceInput.setInputType(InputType.TYPE_CLASS_TEXT);
    deviceInput.setHint("Device Label (e.g. Pixel 9)");
    deviceInput.setText(
        current.deviceLabel.equals("CoreDPC Device")
            ? AccountabilityAlertManager.getDefaultDeviceLabel()
            : current.deviceLabel);
    advContainer.addView(deviceInput);
    layout.addView(advContainer);

    advHeader.setOnClickListener(
        v -> {
          boolean show = advContainer.getVisibility() != View.VISIBLE;
          advContainer.setVisibility(show ? View.VISIBLE : View.GONE);
          advHeader.setText(
              (show ? "▾ " : "▸ ") + "⚙️ Advanced (Format, Auth Token, Device Name)");
        });

    genBtn.setOnClickListener(
        v -> {
          String generated = AccountabilityAlertManager.generatePrivateNtfyUrl();
          String topic = AccountabilityAlertManager.extractNtfyTopic(generated);
          urlInput.setText(generated);
          enableSwitch.setChecked(true);
          formatSpinner.setSelection(0);
          copyTopicBtn.setVisibility(topic != null ? View.VISIBLE : View.GONE);
          try {
            ClipboardManager cm =
                (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && topic != null) {
              cm.setPrimaryClip(ClipData.newPlainText("CoreDPC ntfy topic", topic));
            }
          } catch (Exception ignored) {
          }
          Toast.makeText(
                  activity,
                  "Topic copied! Paste into the ntfy app, then tap Save.",
                  Toast.LENGTH_LONG)
              .show();
        });

    copyTopicBtn.setOnClickListener(
        v -> {
          String topic = AccountabilityAlertManager.extractNtfyTopic(urlInput.getText().toString());
          if (topic == null) {
            return;
          }
          try {
            ClipboardManager cm =
                (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
              cm.setPrimaryClip(ClipData.newPlainText("CoreDPC ntfy topic", topic));
            }
          } catch (Exception ignored) {
          }
          Toast.makeText(activity, "Copied topic: " + topic, Toast.LENGTH_SHORT).show();
        });

    urlInput.addTextChangedListener(
        new TextWatcher() {
          @Override
          public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

          @Override
          public void onTextChanged(CharSequence s, int start, int before, int count) {}

          @Override
          public void afterTextChanged(Editable s) {
            String val = s == null ? "" : s.toString();
            String topic = AccountabilityAlertManager.extractNtfyTopic(val);
            copyTopicBtn.setVisibility(topic != null ? View.VISIBLE : View.GONE);
            String inferred = AccountabilityAlertManager.inferPayloadFormatForUrl(val);
            if (AccountabilityAlertManager.FORMAT_NTFY.equals(inferred)) {
              formatSpinner.setSelection(0);
            } else if (AccountabilityAlertManager.FORMAT_JSON_WEBHOOK.equals(inferred)) {
              formatSpinner.setSelection(1);
            }
          }
        });

    Button testBtn = new Button(activity);
    testBtn.setAllCaps(false);
    testBtn.setText("Send Test Alert");
    testBtn.setOnClickListener(
        v -> {
          AlertConfig draft =
              new AlertConfig(
                  true,
                  urlInput.getText().toString(),
                  tokenInput.getText().toString(),
                  formatSpinner.getSelectedItemPosition() == 1
                      ? AccountabilityAlertManager.FORMAT_JSON_WEBHOOK
                      : AccountabilityAlertManager.FORMAT_NTFY,
                  deviceInput.getText().toString(),
                  cbRequested.isChecked(),
                  cbConfirmed.isChecked(),
                  cbPasscode.isChecked(),
                  cbTamper.isChecked());
          Toast.makeText(activity, "Sending test alert…", Toast.LENGTH_SHORT).show();
          AccountabilityAlertManager.sendTestAlertAsync(
              activity,
              draft,
              (ok, detail) ->
                  Toast.makeText(
                          activity,
                          (ok ? "✅ " : "⚠️ ") + detail,
                          Toast.LENGTH_LONG)
                      .show());
        });
    layout.addView(testBtn);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_alerts_title)
        .setView(scroll)
        .setPositiveButton(
            "Save",
            (dialog, which) -> {
              boolean enabled = enableSwitch.isChecked();
              String url = urlInput.getText().toString().trim();
              if (enabled && !AccountabilityAlertManager.isValidHttpsEndpointUrl(url)) {
                Toast.makeText(
                        activity,
                        "Enter a valid https:// endpoint URL before enabling alerts",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              AlertConfig updated =
                  new AlertConfig(
                      enabled,
                      url,
                      tokenInput.getText().toString(),
                      formatSpinner.getSelectedItemPosition() == 1
                          ? AccountabilityAlertManager.FORMAT_JSON_WEBHOOK
                          : AccountabilityAlertManager.FORMAT_NTFY,
                      deviceInput.getText().toString(),
                      cbRequested.isChecked(),
                      cbConfirmed.isChecked(),
                      cbPasscode.isChecked(),
                      cbTamper.isChecked());
              boolean isTighter =
                  AccountabilityAlertManager.isConfigUpdateStrictlyTighter(current, updated);
              boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(activity);
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity, SelfControlManager.ACTION_TYPE_SET_ACCOUNTABILITY_ALERTS, "");
              String serialized = updated.toJson(true);
              if ((isTighter && instantAllowed) || delayMin == 0) {
                AccountabilityAlertManager.setConfigDirect(activity, serialized);
                Toast.makeText(activity, "Alert notifications updated", Toast.LENGTH_SHORT)
                    .show();
                refreshUi();
              } else {
                String diff =
                    AccountabilityAlertManager.formatConfigDiffSummary(current, updated);
                String pendingTitle =
                    getString(R.string.self_control_pending_alerts) + ": " + diff;
                confirmAndQueuePendingChange(
                    SelfControlManager.ACTION_TYPE_SET_ACCOUNTABILITY_ALERTS,
                    "",
                    serialized,
                    pendingTitle);
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showPartnerPasscodeDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }

    if (!SelfControlManager.hasPartnerPasscode(activity)) {
      final EditText input = new EditText(activity);
      input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
      input.setHint("Enter Emergency Override Passcode");

      new AlertDialog.Builder(activity)
          .setTitle(R.string.self_control_passcode_title)
          .setMessage(
              "💡 Why Cooldown Delay is Better:\n"
                  + "• Time-based Cooldown Delay is the primary, most reliable way to use CoreDPC — you don't need any password at all.\n"
                  + "• This passcode is strictly an OPTIONAL backup to override the timer in an emergency.\n\n"
                  + "🛡️ How to Store a Backup Passcode Safely (Never Memorize It!):\n"
                  + "1. Time-Delayed Lockbox: Generate a random passcode and store it in lockbox.pluckeye.net (a free time-delayed lockbox).\n"
                  + "2. Trusted Person: Or ask a trusted family member/friend to type a secret code below.\n\n"
                  + "(Only an irreversible SHA-256 hash is stored on your device.)")
          .setView(input)
          .setPositiveButton(
              "Save Backup Passcode",
              (dialog, which) -> {
                String code = input.getText().toString().trim();
                if (!code.isEmpty()) {
                  SelfControlManager.setPartnerPasscode(activity, code);
                  Toast.makeText(activity, "Emergency Override Passcode set", Toast.LENGTH_SHORT)
                      .show();
                  refreshUi();
                }
              })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
    } else {
      new AlertDialog.Builder(activity)
          .setTitle(R.string.self_control_passcode_title)
          .setMessage(
              "An Emergency Override Passcode is currently active (as an optional backup to your Cooldown Delay).\n\n"
                  + "Would you like to queue removing it?")
          .setPositiveButton(
              "Queue Removal (Delayed)",
              (dialog, which) -> {
                int delayMin =
                    SelfControlManager.getEffectiveDelayMinutesForAction(
                        activity, SelfControlManager.ACTION_TYPE_CLEAR_PASSCODE, "");
                if (delayMin == 0) {
                  SelfControlManager.setPartnerPasscode(activity, "");
                  refreshUi();
                } else {
                  confirmAndQueuePendingChangeWithDelay(
                      SelfControlManager.ACTION_TYPE_CLEAR_PASSCODE,
                      "",
                      "",
                      getString(R.string.self_control_pending_clear_passcode),
                      delayMin);
                }
              })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
    }
  }

  private void showEnterpriseFrpPreWarningDialog(Runnable onContinue) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createDangerBanner(
            activity,
            "🚨 REAL ENTERPRISE HARDWARE LOCKOUT — NOT A FAKE WARNING",
            "Enterprise Factory Reset Protection (FRP) locks this phone's Persistent Data Block at the motherboard/bootloader hardware layer.\n\n"
                + "• After any wipe or factory reset, your Screen Lock PIN is IGNORED.\n"
                + "• Android Setup Wizard will permanently demand sign-in with an authorized Google Account.\n"
                + "• Android does NOT verify your 21-digit Account ID — a single wrong digit can brick recovery."));

    List<String> signedInEmails = SelfControlManager.getSignedInGoogleEmails(activity);
    StringBuilder deviceAccountsMsg = new StringBuilder();
    if (signedInEmails.isEmpty()) {
      deviceAccountsMsg.append(
          "⚠️ No Google accounts detected on this device yet.\nSign in to your recovery Google account in Android Settings before enabling EFRP.");
    } else {
      deviceAccountsMsg.append("Signed-in Google accounts detected on this device:\n");
      for (String email : signedInEmails) {
        deviceAccountsMsg.append("• ").append(email).append("\n");
      }
      deviceAccountsMsg.append(
          "\nOnly enable EFRP after generating & saving your Off-Device Emergency Recovery Sheet (email + 21-digit ID + optional Screen Lock PIN) in a safe place off this phone.");
    }
    sc.body.addView(
        SelfControlDialogUi.createWarnBanner(
            activity, "🔐 Off-Device Recovery Safety Check", deviceAccountsMsg.toString().trim()));

    CheckBox ackBox = new CheckBox(activity);
    ackBox.setText(
        "I understand this is a REAL Enterprise hardware lockout (not a fake warning), and I will save my Google Account ID & Email off-device.");
    ackBox.setTextColor(SelfControlDialogUi.textPrimary(activity));
    ackBox.setTextSize(13.5f);
    ackBox.setPadding(
        SelfControlDialogUi.dp(activity, 4),
        SelfControlDialogUi.dp(activity, 8),
        SelfControlDialogUi.dp(activity, 4),
        SelfControlDialogUi.dp(activity, 8));
    sc.body.addView(ackBox);

    AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle("Hardware FRP Safety Warning")
            .setView(sc.scrollView)
            .setPositiveButton("Continue to FRP Setup", (d, w) -> onContinue.run())
            .setNegativeButton(android.R.string.cancel, null)
            .create();
    dialog.setOnShowListener(
        d -> {
          android.widget.Button pos = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
          pos.setEnabled(false);
          ackBox.setOnCheckedChangeListener((btn, checked) -> pos.setEnabled(checked));
        });
    dialog.show();
  }

  private void showCoreRedLineVaultHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int floorMin = SelfControlManager.getBaselineFloorMinutes(activity);
    Set<String> policies = SelfControlManager.getBaselinePolicies(activity);
    String floorLabel =
        floorMin <= 0 ? "Off (0 minutes)" : formatMinutesLabel(floorMin);

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "ℹ️ How Minimum Delay for Critical Protections Works",
            "• Keep your everyday Cooldown Delay short (e.g., 0 or 5 minutes) for everyday tweaks while enforcing a longer minimum wait before core protections (22,300+ Filter, Private DNS, SafeSearch, Safe Mode) can be disabled.\n"
                + "• Any protection selected below ALWAYS waits at least this Minimum Delay."));

    final AlertDialog[] dlgRef = new AlertDialog[1];
    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "⏱️ Minimum Delay Duration: " + floorLabel,
            "Tap to pick a preset or custom minute floor (up to 48 hours).",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showBaselineFloorDialog();
            }));

    sc.body.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "🛡️ Select Critical Protections ("
                + policies.size()
                + " / "
                + BASELINE_POLICY_KEYS.length
                + " selected)",
            "Choose which core shields require this extended cooldown.",
            false,
            () -> {
              if (dlgRef[0] != null) dlgRef[0].dismiss();
              showBaselinePoliciesDialog();
            }));

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🔒 Minimum Delay for Critical Protections")
            .setView(sc.scrollView)
            .setPositiveButton("Done", (d, w) -> refreshUi())
            .create();
    dlgRef[0] = dlg;
    dlg.show();
  }

  private void showResetOrUnenrollHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean hasAdmin =
        Util.isDeviceOwner(activity)
            || Util.isProfileOwner(activity)
            || (mDpm != null && mDpm.isAdminActive(mAdminComponent));
    boolean canTransfer =
        Util.isDeviceOwner(activity) && Util.SDK_INT >= VERSION_CODES.P;
    long resetDelayMs =
        Math.min(
            SelfControlManager.getEffectiveDelayMillisForAction(
                activity, SelfControlManager.ACTION_TYPE_EMERGENCY_RESET, ""),
            TimeUnit.HOURS.toMillis(48));
    String resetDelayDesc =
        resetDelayMs == 0
            ? "Immediate (0m delay)"
            : ("Requires " + SelfControlManager.formatDuration(resetDelayMs) + " cooldown");
    long removeDelayMs =
        Math.min(
            SelfControlManager.getEffectiveDelayMillisForAction(
                activity, SelfControlManager.ACTION_TYPE_REMOVE_DEVICE_OWNER, ""),
            TimeUnit.HOURS.toMillis(48));
    String removeDelayDesc =
        removeDelayMs == 0
            ? "Immediate (0m delay)"
            : ("Requires " + SelfControlManager.formatDuration(removeDelayMs) + " cooldown");

    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();
    items.add(
        new SelfControlDialogUi.ActionItem(
            "🔄 Reset All Policies to Default",
            "Clears all blocks & unsuspends all apps while keeping Device Owner active ("
                + resetDelayDesc
                + ").",
            false,
            this::queueBreakGlassEmergencyReset));
    if (hasAdmin) {
      items.add(
          new SelfControlDialogUi.ActionItem(
              "🔓 Unenroll & Remove Device Owner Completely",
              "Resets all policies AND removes CoreDPC's admin authority so you can uninstall ("
                  + removeDelayDesc
                  + ").",
              true,
              this::requestRemoveDeviceOwner));
    }
    if (canTransfer) {
      items.add(
          new SelfControlDialogUi.ActionItem(
              "🛡️ Advanced: Transfer Device Ownership (DPC Apps Only)",
              "Hand Device Owner control to another dedicated Device Policy Controller app.",
              false,
              this::showSafeTransferOwnershipPrompt));
    }

    SelfControlDialogUi.showActionMenuDialog(
        activity,
        "Reset Policies, Unenroll, or Transfer",
        "⚠️ Authority & Reset Actions",
        "Unenrollment and full policy resets obey your cooldown delay timer unless Break-Glass is currently 0 minutes.",
        true,
        items,
        getString(android.R.string.cancel));
  }

  private void showSafeTransferOwnershipPrompt() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_TRANSFER_OWNERSHIP, "");
    if (delayMin > 0 && !SelfControlManager.isTransferOwnershipWindowActive(activity)) {
      long now = System.currentTimeMillis();
      for (SelfControlManager.PendingChange pending :
          SelfControlManager.getPendingChanges(activity)) {
        if (SelfControlManager.ACTION_TYPE_TRANSFER_OWNERSHIP.equals(pending.actionType)) {
          if (pending.isReady(now)) {
            SelfControlManager.applyPendingChange(activity, pending, false);
          } else {
            Toast.makeText(
                    activity,
                    "Device Ownership transfer is already queued ("
                        + SelfControlManager.formatDuration(pending.getRemainingMillis(now))
                        + " remaining).",
                    Toast.LENGTH_LONG)
                .show();
            return;
          }
          break;
        }
      }
      if (!SelfControlManager.isTransferOwnershipWindowActive(activity)) {
        new AlertDialog.Builder(activity)
            .setTitle("Transfer Device Ownership")
            .setMessage(
                "Queueing Device Ownership transfer requires waiting out your "
                    + formatMinutesLabel(delayMin)
                    + " cooldown delay before opening the DPC picker.\n\nProceed?")
            .setPositiveButton(
                "Queue Unlock (" + formatMinutesLabel(delayMin) + ")",
                (d, w) -> {
                  SelfControlManager.queuePendingChange(
                      activity,
                      SelfControlManager.ACTION_TYPE_TRANSFER_OWNERSHIP,
                      SelfControlManager.ACTION_TYPE_TRANSFER_OWNERSHIP,
                      "",
                      "true",
                      getString(R.string.self_control_pending_transfer_ownership));
                  Toast.makeText(
                          activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                      .show();
                  refreshUi();
                })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
        return;
      }
    }

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createWarnBanner(
            activity,
            "⚠️ Read Carefully Before Transferring Device Ownership",
            "• Android Device Owner can ONLY be transferred to another dedicated Device Policy Controller (DPC) app that explicitly supports ownership transfer and provides its own unenroll button.\n\n"
                + "• System packages and ordinary apps are automatically filtered out by CoreDPC so you cannot accidentally lock yourself out.\n\n"
                + "• Only transfer ownership to a verified DPC app with a known 'Remove Device Owner' option."));
    new AlertDialog.Builder(activity)
        .setTitle("Transfer Device Ownership")
        .setView(sc.scrollView)
        .setPositiveButton(
            "Continue to DPC Picker",
            (d, w) -> {
              Activity act = getActivity();
              if (!isAdded()
                  || act == null
                  || act.isFinishing()
                  || getFragmentManager() == null) {
                return;
              }
              SelfControlManager.clearTransferOwnershipWindow(act);
              getFragmentManager()
                  .beginTransaction()
                  .addToBackStack(PickTransferComponentFragment.class.getName())
                  .replace(R.id.container, new PickTransferComponentFragment())
                  .commit();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showBaselineFloorDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int currentFloor = SelfControlManager.getBaselineFloorMinutes(activity);
    int selectedIdx = -1;
    int total = PRESET_BASELINE_FLOOR_MINUTES.length + 1;
    String[] titles = new String[total];
    String[] subtitles = new String[total];
    for (int i = 0; i < PRESET_BASELINE_FLOOR_MINUTES.length; i++) {
      int min = PRESET_BASELINE_FLOOR_MINUTES[i];
      if (min == currentFloor) {
        selectedIdx = i;
      }
      titles[i] = min == 0 ? "0 minutes (Off)" : formatMinutesLabel(min);
      subtitles[i] =
          min == 0
              ? "Use standard cooldown delay for all policies."
              : ("Wait at least " + formatMinutesLabel(min) + " before disabling critical shields.");
    }
    titles[PRESET_BASELINE_FLOOR_MINUTES.length] =
        getString(R.string.self_control_delay_custom_option);
    subtitles[PRESET_BASELINE_FLOOR_MINUTES.length] = "Enter any minute value (0 to 2,880 minutes).";
    if (selectedIdx < 0) {
      selectedIdx = PRESET_BASELINE_FLOOR_MINUTES.length;
    }

    SelfControlDialogUi.showSingleChoiceDialog(
        activity,
        "Select Minimum Delay Duration",
        "Choose how long core protections stay protected against sudden removal:",
        titles,
        subtitles,
        selectedIdx,
        null,
        null,
        which -> {
          if (which < PRESET_BASELINE_FLOOR_MINUTES.length) {
            requestSetBaselineFloorMinutes(PRESET_BASELINE_FLOOR_MINUTES[which]);
          } else {
            showCustomBaselineFloorPrompt();
          }
        });
  }

  private void showCustomBaselineFloorPrompt() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Custom Critical Cooldown Floor",
            "Optional longer minimum delay for core filtering rules (Private DNS, Content Filter, SafeSearch, etc.), capped at 2,880 minutes (48 hours)."));
    final EditText input =
        SelfControlDialogUi.createStyledInput(
            activity, getString(R.string.self_control_delay_custom_hint), "");
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    sc.body.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_baseline_floor_title)
        .setView(sc.scrollView)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              try {
                int minutes = Integer.parseInt(input.getText().toString().trim());
                if (minutes > 2880) {
                  Toast.makeText(
                          activity,
                          "Delay capped at 2,880 minutes (48 hours) for safety",
                          Toast.LENGTH_LONG)
                      .show();
                  minutes = 2880;
                }
                if (minutes >= 0) {
                  requestSetBaselineFloorMinutes(minutes);
                }
              } catch (NumberFormatException ignored) {
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestSetBaselineFloorMinutes(int newMinutes) {
    Activity context = getActivity();
    if (!isAdded() || context == null || context.isFinishing()) {
      return;
    }
    int currentFloor = SelfControlManager.getBaselineFloorMinutes(context);
    if (newMinutes == currentFloor) {
      SelfControlManager.removePendingChange(
          context, SelfControlManager.ACTION_TYPE_SET_BASELINE_FLOOR);
      refreshUi();
      return;
    }
    boolean isTightening = newMinutes > currentFloor;
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int effectiveDelay =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_BASELINE_FLOOR, "");

    if ((isTightening && instantAllowed) || effectiveDelay == 0) {
      SelfControlManager.setBaselineFloorMinutesDirect(context, newMinutes);
      Toast.makeText(
              context,
              getString(R.string.self_control_baseline_floor_updated_toast, newMinutes),
              Toast.LENGTH_SHORT)
          .show();
      refreshUi();
    } else {
      String title = getString(R.string.self_control_pending_baseline_floor, newMinutes);
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BASELINE_FLOOR,
          "",
          String.valueOf(newMinutes),
          title);
    }
  }

  private void showBaselinePoliciesDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    Set<String> currentVault = SelfControlManager.getBaselinePolicies(activity);
    List<SelfControlDialogUi.ChecklistEntry> entries = new ArrayList<>();
    for (int i = 0; i < BASELINE_POLICY_KEYS.length; i++) {
      entries.add(
          new SelfControlDialogUi.ChecklistEntry(
              BASELINE_POLICY_LABELS[i],
              "Key: " + BASELINE_POLICY_KEYS[i],
              currentVault.contains(BASELINE_POLICY_KEYS[i])));
    }

    SelfControlDialogUi.showChecklistDialog(
        activity,
        getString(R.string.self_control_baseline_policies_title),
        "Checked shields ALWAYS obey the Minimum Delay Floor even if your main cooldown is shorter:",
        false,
        entries,
        "Save Selection",
        null,
        null,
        checkedStates -> {
          Set<String> newVault = new HashSet<>();
          for (int i = 0; i < BASELINE_POLICY_KEYS.length; i++) {
            if (checkedStates[i]) {
              newVault.add(BASELINE_POLICY_KEYS[i]);
            }
          }
          requestSetBaselinePolicies(newVault);
        });
  }

  private void requestSetBaselinePolicies(Set<String> newVault) {
    Activity context = getActivity();
    if (!isAdded() || context == null || context.isFinishing()) {
      return;
    }
    Set<String> currentVault = SelfControlManager.getBaselinePolicies(context);
    if (currentVault.equals(newVault)) {
      SelfControlManager.removePendingChange(
          context, SelfControlManager.ACTION_TYPE_SET_BASELINE_POLICIES);
      refreshUi();
      return;
    }

    boolean isTightening = newVault.containsAll(currentVault);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int effectiveDelay =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_BASELINE_POLICIES, "");

    if ((isTightening && instantAllowed) || effectiveDelay == 0) {
      SelfControlManager.setBaselinePoliciesDirect(context, newVault);
      Toast.makeText(
              context,
              getString(
                  R.string.self_control_baseline_policies_updated_toast, newVault.size()),
              Toast.LENGTH_SHORT)
          .show();
      refreshUi();
    } else {
      String jsonArrayStr = new JSONArray(newVault).toString();
      String pendingTitle =
          SelfControlManager.buildDescriptivePendingTitle(
              getString(R.string.self_control_pending_baseline_policies),
              "Unprotect Critical Policy",
              currentVault,
              newVault,
              key -> {
                for (int i = 0; i < BASELINE_POLICY_KEYS.length; i++) {
                  if (BASELINE_POLICY_KEYS[i].equals(key)) {
                    return BASELINE_POLICY_LABELS[i];
                  }
                }
                return key;
              });
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BASELINE_POLICIES,
          "",
          jsonArrayStr,
          pendingTitle);
    }
  }

  private void queueBreakGlassEmergencyReset() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    long fortyEightHoursMs = TimeUnit.HOURS.toMillis(48);
    long delayMs =
        Math.min(
            SelfControlManager.getEffectiveDelayMillisForAction(
                activity, SelfControlManager.ACTION_TYPE_EMERGENCY_RESET, ""),
            fortyEightHoursMs);
    if (delayMs == 0) {
      new AlertDialog.Builder(activity)
          .setTitle(R.string.self_control_emergency_reset_title)
          .setMessage(
              "Are you sure you want to execute Break-Glass Emergency Reset? This will immediately unsuspend all applications, clear installation restrictions, and restore default policies.")
          .setPositiveButton(
              "Reset Now",
              (dialog, which) -> {
                SelfControlManager.executeEmergencyBreakGlassReset(activity);
                try {
                  activity.stopLockTask();
                } catch (IllegalStateException ignored) {
                }
                Toast.makeText(
                        activity, "Break-Glass Emergency Reset executed", Toast.LENGTH_SHORT)
                    .show();
                refreshUi();
              })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
    } else {
      new AlertDialog.Builder(activity)
          .setTitle(R.string.self_control_emergency_reset_title)
          .setMessage(
              "Queueing this will start a "
                  + SelfControlManager.formatDuration(delayMs)
                  + " countdown before policies can be reset.\n\nOnce queued, the countdown will appear in Pending Changes at the top of the main screen, where you can tap to view or cancel the request at any time.\n\nProceed?")
          .setPositiveButton(
              "Queue Reset",
              (dialog, which) -> {
                SelfControlManager.queuePendingChangeWithCustomDelay(
                    activity,
                    SelfControlManager.ACTION_TYPE_EMERGENCY_RESET,
                    SelfControlManager.ACTION_TYPE_EMERGENCY_RESET,
                    "",
                    "",
                    getString(R.string.self_control_pending_emergency_reset),
                    delayMs);
                Toast.makeText(
                        activity,
                        "Emergency reset queued. See Pending Changes on the main dashboard.",
                        Toast.LENGTH_LONG)
                    .show();
                refreshUi();
              })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
    }
  }

  private void showManagementPrivilegesInfoDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean isDO = Util.isDeviceOwner(activity);
    boolean isPO = Util.isProfileOwner(activity);
    boolean isDA = mDpm != null && mDpm.isAdminActive(mAdminComponent);

    StringBuilder sb = new StringBuilder();
    sb.append("📋 ACTIVE AUTHORITY:\n");
    if (isDO) {
      sb.append("• Mode: Device Owner (DO)\n• Scope: Entire Device & All Profiles\n\n");
    } else if (isPO) {
      sb.append("• Mode: Profile Owner (PO)\n• Scope: Work Profile Container Only\n\n");
    } else if (isDA) {
      sb.append("• Mode: Device Admin (DA)\n• Scope: Legacy Admin Only\n\n");
    } else {
      sb.append("• Mode: Unmanaged (No enterprise admin)\n\n");
    }

    sb.append("🔒 CAPABILITIES BREAKDOWN:\n\n");
    sb.append("1. Android System Private DNS (DoT):\n");
    sb.append(isDO ? "   ✅ Supported (Global Port 853)\n" : "   ❌ DO Only (PO cannot set system-wide DNS)\n");
    sb.append("\n2. Chromium & Edge Policies (DoH, URLBlocklist, Extensions):\n");
    sb.append((isDO || isPO) ? "   ✅ Supported (via Android Enterprise App Restrictions)\n" : "   ❌ Requires DO or PO\n");
    sb.append("\n3. App Suspension & Hiding:\n");
    sb.append(isDO ? "   ✅ Supported device-wide\n" : (isPO ? "   ⚠️ Supported inside Work Profile only\n" : "   ❌ Requires DO or PO\n"));
    sb.append("\n4. Global Kiosk Task Lockdown:\n");
    sb.append(isDO ? "   ✅ Supported\n" : "   ❌ Requires DO\n");
    sb.append("\n5. Accessibility Screen Guard:\n");
    sb.append("   " + (SelfControlManager.isAccessibilityGuardServiceEnabled(activity) ? "✅ Active & Protecting" : "⚠️ Disabled in Android Settings"));

    final String adbDoCommand =
        "dpm set-device-owner "
            + com.afwsamples.testdpc.DeviceAdminReceiver.getComponentName(activity)
                .flattenToShortString();

    if (!isDO) {
      sb.append("\n\n⚠️ Full hardware bypass protection (Safe Boot block, App Suspension, Anti-Tamper Clock Lock, Tamper-proof Uninstall) requires Device Owner.\n\n");
      sb.append("To elevate via PC (on a fresh device with no accounts):\n");
      sb.append("adb shell ").append(adbDoCommand);
    }

    AlertDialog.Builder b =
        new AlertDialog.Builder(activity)
            .setTitle("Management Authority & Privileges")
            .setMessage(sb.toString())
            .setPositiveButton(android.R.string.ok, null);
    if (!isDO) {
      b.setNeutralButton(
          "Copy ADB DO Command",
          (dialog, which) -> {
            try {
              android.content.ClipboardManager clipboard =
                  (android.content.ClipboardManager)
                      activity.getSystemService(Context.CLIPBOARD_SERVICE);
              android.content.ClipData clip =
                  android.content.ClipData.newPlainText("ADB DO Command", "adb shell " + adbDoCommand);
              if (clipboard != null) {
                clipboard.setPrimaryClip(clip);
                Toast.makeText(activity, "ADB DO command copied to clipboard!", Toast.LENGTH_SHORT).show();
              }
            } catch (Exception e) {
              Toast.makeText(activity, "Failed to copy to clipboard", Toast.LENGTH_SHORT).show();
            }
          });
    }
    b.show();
  }

  private void showUsageAccessInfoDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean granted = SelfControlManager.hasUsageStatsPermission(activity);
    StringBuilder sb = new StringBuilder();
    sb.append("📊 USAGE ACCESS AUTHORITY:\n\n");
    if (granted) {
      sb.append("• Status: ✅ Granted & Enforced\n\n");
      sb.append("• Purpose:\n");
      sb.append("  1. Daily App Quotas: Tracks daily app screen time to enforce daily usage limits.\n");
      sb.append("  2. Focus Sessions: Powers ⚡ Auto-Detect to automatically identify high-distraction apps based on your real usage.\n\n");
      sb.append("• Tamper Protection:\n");
      sb.append("  When Anti-Tamper is active, Android Settings is hardened so Usage Access cannot be revoked or tampered with.");
    } else {
      sb.append("• Status: ⚠️ Not Granted\n\n");
      sb.append("• Usage Access is required for:\n");
      sb.append("  1. Daily App Quotas: Cannot monitor app screen time without this permission.\n");
      sb.append("  2. Focus Session Auto-Detect: Cannot calculate real distraction usage without this permission.\n\n");
      sb.append("Tap 'Grant in Settings' to open Android Special App Access.");
    }

    AlertDialog.Builder b =
        new AlertDialog.Builder(activity)
            .setTitle("Usage Access Authority")
            .setMessage(sb.toString())
            .setPositiveButton(android.R.string.ok, null);
    if (!granted) {
      b.setNeutralButton(
          "Grant in Settings",
          (dialog, which) -> {
            try {
              startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } catch (Exception e) {
              Toast.makeText(activity, "Unable to open Settings", Toast.LENGTH_SHORT).show();
            }
          });
    }
    b.show();
  }

  private void copyAdbCommandToClipboard(Activity activity, String label, String command) {
    try {
      android.content.ClipboardManager clipboard =
          (android.content.ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
      android.content.ClipData clip = android.content.ClipData.newPlainText("ADB Command", command);
      if (clipboard != null) {
        clipboard.setPrimaryClip(clip);
        Toast.makeText(activity, "Copied: " + label, Toast.LENGTH_SHORT).show();
      }
    } catch (Exception e) {
      Toast.makeText(activity, "Failed to copy to clipboard", Toast.LENGTH_SHORT).show();
    }
  }

  private void showWriteSecureSettingsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean granted = SelfControlManager.hasWriteSecureSettingsPermission(activity);
    final String selfPkg = activity.getPackageName();
    final String receiverFlat =
        com.afwsamples.testdpc.DeviceAdminReceiver.getComponentName(activity)
            .flattenToShortString();
    final String adbSingleCommand =
        "adb shell pm grant " + selfPkg + " android.permission.WRITE_SECURE_SETTINGS";
    final String adbAllInOneCommand =
        "adb shell \"dpm set-device-owner "
            + receiverFlat
            + " && pm grant "
            + selfPkg
            + " android.permission.WRITE_SECURE_SETTINGS && appops set "
            + selfPkg
            + " GET_USAGE_STATS allow\"";

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    if (granted) {
      sc.body.addView(
          SelfControlDialogUi.createBannerCard(
              activity,
              SelfControlDialogUi.BANNER_OK_BG,
              SelfControlDialogUi.BANNER_OK_BORDER,
              SelfControlDialogUi.BANNER_OK_TITLE,
              "✅ WRITE_SECURE_SETTINGS Granted",
              "Privileged Auto-Recovery is active.\n\n"
                  + "• Instant Silent Auto-Re-Enable: If Samsung Device Care, Xiaomi MIUI, or any task killer stops Accessibility Guard, CoreDPC restores it silently.\n"
                  + "• Survives reboots cleanly without manual toggling."));
    } else {
      sc.body.addView(
          SelfControlDialogUi.createWarnBanner(
              activity,
              "⚠️ WRITE_SECURE_SETTINGS Not Granted",
              "By default Android prevents apps (even Device Owners) from silently re-enabling Accessibility Services after system task-killers shut them down.\n\n"
                  + "Tap either command card below to copy the ADB command:"));
      sc.body.addView(
          SelfControlDialogUi.createActionCard(
              activity,
              "📋 Copy Single Permission Command (Existing DO)",
              adbSingleCommand,
              false,
              () ->
                  copyAdbCommandToClipboard(
                      activity, "Single Permission Command", adbSingleCommand)));
      sc.body.addView(
          SelfControlDialogUi.createActionCard(
              activity,
              "📋 Copy All-In-One Provisioning Command",
              adbAllInOneCommand,
              false,
              () ->
                  copyAdbCommandToClipboard(
                      activity, "All-In-One Provisioning Command", adbAllInOneCommand)));
    }

    new AlertDialog.Builder(activity)
        .setTitle("Secure Settings Authority (ADB)")
        .setView(sc.scrollView)
        .setPositiveButton(android.R.string.ok, null)
        .show();
  }

  private void requestRemoveDeviceOwner() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_REMOVE_DEVICE_OWNER, "");
    int authMode = SelfControlManager.getAuthorityMode(activity);
    boolean isWorkProfile = (authMode == SelfControlManager.AUTHORITY_WORK_PROFILE_PO);
    String authorityType =
        (authMode == SelfControlManager.AUTHORITY_DEVICE_OWNER)
            ? "Device Owner"
            : (isWorkProfile
                ? "Work Profile Owner"
                : (authMode == SelfControlManager.AUTHORITY_PERSONAL_PO
                    ? "Personal Profile Owner"
                    : "Device Admin"));

    if (delayMin == 0) {
      StringBuilder warnMsg = new StringBuilder();
      warnMsg
          .append("Are you sure you want to revoke ")
          .append(authorityType)
          .append("? This will clear all CoreDPC restrictions, app locks, and unregister CoreDPC.");
      if (isWorkProfile) {
        warnMsg.append("\n\n⚠️ Note: On a Work Profile, revoking destroys the Work Profile container.");
      } else if (authMode == SelfControlManager.AUTHORITY_PERSONAL_PO) {
        warnMsg.append(
            "\n\nℹ️ Note for Google / Gemini: CoreDPC clears every policy cleanly before revoking. If Google or Gemini still shows cached profile restrictions afterward, clear Google/Gemini app cache or reboot once.");
      }
      new AlertDialog.Builder(activity)
          .setTitle("Revoke Admin Privileges")
          .setMessage(warnMsg.toString())
          .setPositiveButton(
              "Revoke Now",
              (dialog, which) -> {
                SelfControlManager.executeEmergencyBreakGlassReset(activity);
                boolean revokedCleanly = false;
                if (Util.isDeviceOwner(activity)) {
                  try {
                    mDpm.clearDeviceOwnerApp(activity.getPackageName());
                    revokedCleanly = true;
                  } catch (Exception e) {
                    Toast.makeText(
                            activity,
                            "Failed clearing Device Owner: " + e.getMessage(),
                            Toast.LENGTH_LONG)
                        .show();
                  }
                } else if (Util.isProfileOwner(activity)) {
                  try {
                    mDpm.clearProfileOwner(mAdminComponent);
                    revokedCleanly = true;
                  } catch (Exception e) {
                    if (Util.isManagedProfile(activity)) {
                      mDpm.wipeData(0);
                      revokedCleanly = true;
                    } else {
                      Toast.makeText(
                              activity,
                              "clearProfileOwner blocked by OS ("
                                  + e.getMessage()
                                  + "). Policies were cleared safely without wiping personal data.",
                              Toast.LENGTH_LONG)
                          .show();
                    }
                  }
                } else if (mDpm != null && mDpm.isAdminActive(mAdminComponent)) {
                  mDpm.removeActiveAdmin(mAdminComponent);
                  revokedCleanly = true;
                }
                if (revokedCleanly) {
                  String doneMsg =
                      (authMode == SelfControlManager.AUTHORITY_PERSONAL_PO)
                          ? "Profile Owner & all policies cleared. Reboot/clear Google cache if Gemini cached old state."
                          : "Admin privileges revoked";
                  Toast.makeText(activity, doneMsg, Toast.LENGTH_LONG).show();
                }
                refreshUi();
              })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
    } else {
      new AlertDialog.Builder(activity)
          .setTitle("Revoke Admin Privileges")
          .setMessage(
              "Queueing this will start your "
                  + formatMinutesLabel(delayMin)
                  + " cooldown delay. You can cancel this request at any time in Pending Changes on the main dashboard.\n\nProceed?")
          .setPositiveButton(
              "Queue Revocation",
              (dialog, which) -> {
                SelfControlManager.queuePendingChange(
                    activity,
                    SelfControlManager.ACTION_TYPE_REMOVE_DEVICE_OWNER,
                    SelfControlManager.ACTION_TYPE_REMOVE_DEVICE_OWNER,
                    "",
                    "",
                    "Revoke " + authorityType + " & Reset Policies");
                Toast.makeText(
                        activity,
                        "Revocation queued. See Pending Changes on the main dashboard.",
                        Toast.LENGTH_LONG)
                    .show();
                refreshUi();
              })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
    }
  }

  private void showBackupFilenamePrompt(String suggestedName, int requestCode) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createWarnBanner(
            activity,
            "☁️ How Auto-Backup Sync File Works",
            "Saving locally only protects settings while your phone is healthy. Storing this linked file in Google Drive keeps it safe even if wiped or lost.\n\n"
                + "In the system file picker next:\n"
                + "1. Tap the top-left menu (☰) and select Google Drive.\n"
                + "2. Pick a folder and tap 'Save'.\n"
                + "CoreDPC will keep that file synced whenever rules change."));
    final EditText input =
        SelfControlDialogUi.createStyledInput(activity, "Backup filename (.json)", suggestedName);
    input.setSelection(suggestedName.length());
    sc.body.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle("Save Configuration Backup")
        .setView(sc.scrollView)
        .setPositiveButton(
            "Choose Save Location…",
            (dialog, which) -> {
              String fileName = input.getText().toString().trim();
              if (TextUtils.isEmpty(fileName)) {
                fileName = suggestedName;
              }
              if (!fileName.toLowerCase().endsWith(".json")) {
                fileName += ".json";
              }
              Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
              intent.addCategory(Intent.CATEGORY_OPENABLE);
              intent.setType("application/json");
              intent.putExtra(Intent.EXTRA_TITLE, fileName);
              intent.addFlags(
                  Intent.FLAG_GRANT_READ_URI_PERMISSION
                      | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                      | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
              try {
                startActivityForResult(intent, requestCode);
              } catch (ActivityNotFoundException e) {
                Toast.makeText(
                        activity,
                        "No system file picker app is available on this device.",
                        Toast.LENGTH_LONG)
                    .show();
              }
            })
        .setNeutralButton(
            "☁️ One-Time Drive Upload Instead",
            (dialog, which) -> uploadBackupDirectlyToGoogleDrive())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void uploadBackupDirectlyToGoogleDrive() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    try {
      String json = SelfControlManager.exportConfigToJson(activity);
      String fileName = SelfControlManager.getDefaultDeviceBackupFilename();
      java.io.File cacheDir = new java.io.File(activity.getCacheDir(), "backups");
      if (!cacheDir.exists()) {
        cacheDir.mkdirs();
      }
      java.io.File file = new java.io.File(cacheDir, fileName);
      try (java.io.FileOutputStream fos = new java.io.FileOutputStream(file)) {
        fos.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        fos.flush();
      }
      Uri uri =
          androidx.core.content.FileProvider.getUriForFile(
              activity, activity.getPackageName() + ".fileprovider", file);

      Intent sendIntent = new Intent(Intent.ACTION_SEND);
      sendIntent.setType("application/json");
      sendIntent.putExtra(Intent.EXTRA_STREAM, uri);
      sendIntent.putExtra(Intent.EXTRA_SUBJECT, "CoreDPC Backup Snapshot: " + fileName);
      sendIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

      Intent driveIntent = new Intent(sendIntent);
      driveIntent.setPackage("com.google.android.apps.docs");
      if (driveIntent.resolveActivity(activity.getPackageManager()) != null) {
        startActivity(driveIntent);
      } else {
        startActivity(
            Intent.createChooser(sendIntent, "Upload One-Time Backup Snapshot to Cloud"));
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed initiating direct Google Drive upload", e);
      Toast.makeText(
              activity, "Could not open Google Drive: " + e.getMessage(), Toast.LENGTH_SHORT)
          .show();
    }
  }

  private void launchJsonBackupOpenDocument(boolean allFilesFallback) {
    Activity activity = getActivity();
    if (!isAdded() || activity == null || activity.isFinishing()) {
      return;
    }
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    try {
      if (allFilesFallback) {
        intent.setType("*/*");
        startActivityForResult(intent, REQUEST_CODE_RESTORE_GDRIVE_ALL_FILES_FALLBACK);
      } else {
        intent.setType("application/json");
        intent.putExtra(
            Intent.EXTRA_MIME_TYPES,
            new String[] {"application/json", "text/json", "text/plain"});
        startActivityForResult(intent, REQUEST_CODE_RESTORE_GDRIVE_BACKUP);
      }
    } catch (ActivityNotFoundException e) {
      Toast.makeText(
              activity,
              "No system file picker app is available on this device.",
              Toast.LENGTH_LONG)
          .show();
    }
  }

  private void showManualJsonPasteDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Paste Configuration JSON",
            "Paste the contents of a CoreDPC .json backup file below to restore all rules & lists."));
    final EditText input =
        SelfControlDialogUi.createStyledInput(
            activity, "Paste self_control_backup.json content here…", "");
    input.setTextSize(12);
    input.setMinLines(4);
    sc.body.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle("Paste Configuration JSON")
        .setView(sc.scrollView)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> handleRestoredBackupJson(input.getText().toString().trim()))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showPortableWebRulesExportDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String json = SelfControlManager.exportPortableWebRulesJson(activity);
    TextView tv = new TextView(activity);
    tv.setText(json);
    tv.setTextIsSelectable(true);
    tv.setTypeface(android.graphics.Typeface.MONOSPACE);
    tv.setTextSize(11f);
    int pad = (int) (14 * activity.getResources().getDisplayMetrics().density);
    tv.setPadding(pad, pad, pad, pad);
    ScrollView sv = new ScrollView(activity);
    sv.addView(tv);
    new AlertDialog.Builder(activity)
        .setTitle("🌐 Portable Web Rules (Mac / Windows)")
        .setView(sv)
        .setPositiveButton(
            "Copy JSON",
            (d, w) -> {
              ClipboardManager cm =
                  (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
              if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("CoreVeto Portable Web Rules", json));
                Toast.makeText(
                        activity,
                        "Copied Portable Web Rules JSON — paste into Import on Mac or Windows.",
                        Toast.LENGTH_LONG)
                    .show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showCurrentJsonConfigDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    String jsonText = SelfControlManager.exportConfigToJson(activity);
    final EditText input = SelfControlDialogUi.createStyledInput(activity, "", jsonText);
    input.setTextSize(11);
    input.setTextIsSelectable(true);
    sc.body.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle("Current Self Control Configuration")
        .setView(sc.scrollView)
        .setNeutralButton(
            "Copy All",
            (d, w) -> copyAdbCommandToClipboard(activity, "Configuration JSON", jsonText))
        .setPositiveButton(android.R.string.ok, null)
        .show();
  }

  private void handleRestoredBackupJson(String json) {
    Activity activity = getActivity();
    if (activity == null || TextUtils.isEmpty(json)) {
      return;
    }
    String trimmed = json.trim();
    if (!trimmed.startsWith("{")) {
      Toast.makeText(
              activity,
              "Selected file does not look like a valid CoreDPC JSON backup.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity, SelfControlManager.ACTION_TYPE_RESTORE_BACKUP, "");
    if (delayMin == 0) {
      if (SelfControlManager.applyImportedConfigJsonDirect(activity, trimmed)) {
        Toast.makeText(activity, "Configuration restored successfully", Toast.LENGTH_SHORT).show();
      } else {
        Toast.makeText(activity, "Invalid configuration format", Toast.LENGTH_SHORT).show();
      }
    } else {
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_RESTORE_BACKUP,
          SelfControlManager.ACTION_TYPE_RESTORE_BACKUP,
          "",
          trimmed,
          getString(R.string.self_control_pending_restore_backup));
      Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshUi();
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
    boolean persistableGranted = true;
    try {
      activity.getContentResolver().takePersistableUriPermission(uri, takeFlags);
    } catch (SecurityException e) {
      persistableGranted = false;
      Log.w(TAG, "Persistable URI permission not granted for " + uri, e);
    }

    if (requestCode == REQUEST_CODE_LINK_GDRIVE_BACKUP) {
      if (!persistableGranted) {
        new AlertDialog.Builder(activity)
            .setTitle("Persistent Permission Required")
            .setMessage(
                "The selected storage provider did not grant persistent background write permission.\n\nAuto-Backup was NOT linked because background sync would fail after reboot. Please select a location in Google Drive or local Documents storage.")
            .setPositiveButton(android.R.string.ok, null)
            .show();
        return;
      }
      SelfControlManager.setLinkedGoogleDriveBackupUri(activity, uri, true);
      String name = SelfControlManager.getLinkedBackupDisplayName(activity);
      Toast.makeText(
              activity, "Auto-Backup linked & saved to " + name + "!", Toast.LENGTH_SHORT)
          .show();
      refreshUi();
    } else if (requestCode == REQUEST_CODE_EXPORT_STANDALONE_BACKUP) {
      boolean ok = SelfControlManager.writeBackupToUri(activity, uri);
      Toast.makeText(
              activity,
              ok ? "Configuration exported successfully!" : "Failed to export configuration.",
              Toast.LENGTH_SHORT)
          .show();
    } else if (requestCode == REQUEST_CODE_RESTORE_GDRIVE_BACKUP
        || requestCode == REQUEST_CODE_RESTORE_GDRIVE_ALL_FILES_FALLBACK) {
      String json = SelfControlManager.readBackupFromUri(activity, uri);
      handleRestoredBackupJson(json);
    }
  }

  private void requestBatteryOptimizationExemption() {
    Activity activity = getActivity();
    if (activity == null || Util.SDK_INT < VERSION_CODES.M) {
      return;
    }
    if (SelfControlManager.isIgnoringBatteryOptimizations(activity)) {
      Toast.makeText(
              activity, "Already exempt from Doze & Battery Optimization", Toast.LENGTH_SHORT)
          .show();
      return;
    }
    try {
      Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
      intent.setData(Uri.parse("package:" + activity.getPackageName()));
      startActivity(intent);
    } catch (Exception e) {
      try {
        Intent fallback = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        startActivity(fallback);
      } catch (Exception ignored) {
      }
    }
  }

  private void confirmAndQueuePendingChange(
      String actionType, String targetKey, String targetValue, String displayTitle) {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(activity, actionType, targetKey);
    confirmAndQueuePendingChangeWithDelay(
        actionType, targetKey, targetValue, displayTitle, delayMin);
  }

  private void confirmAndQueuePendingChangeWithDelay(
      String actionType,
      String targetKey,
      String targetValue,
      String displayTitle,
      int delayMin) {
    Activity activity = getActivity();
    if (!isAdded() || activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("Queue Policy Change?")
        .setMessage(
            "Are you sure you want to queue this change with your "
                + delayMin
                + "-minute cooldown delay?\n\n• "
                + displayTitle)
        .setPositiveButton(
            "Queue Change",
            (dialog, which) -> {
              long effectiveMs = TimeUnit.MINUTES.toMillis(delayMin);
              long defaultMs =
                  SelfControlManager.getEffectiveDelayMillisForAction(
                      activity, actionType, targetKey);
              if (effectiveMs > defaultMs) {
                String id =
                    TextUtils.isEmpty(targetKey) ? actionType : (actionType + ":" + targetKey);
                SelfControlManager.queuePendingChangeWithCustomDelay(
                    activity, id, actionType, targetKey, targetValue, displayTitle, effectiveMs);
              } else {
                SelfControlManager.queuePendingChange(
                    activity, actionType, targetKey, targetValue, displayTitle);
              }
              Toast.makeText(activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                  .show();
              refreshUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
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

  private void showInfoDialog(int titleRes, int messageRes) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    showInfoDialog(activity.getString(titleRes), activity.getString(messageRes));
  }

  private void showInfoDialog(String title, String message) {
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

  private void showSystemPermissionsHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int authMode = SelfControlManager.getAuthorityMode(activity);
    String authLabel;
    String authSub;
    boolean authDanger = false;
    if (authMode == SelfControlManager.AUTHORITY_DEVICE_OWNER) {
      authLabel = "✅ Authority Mode: Device Owner (DO)";
      authSub = "Full OS-level enforcement active.";
    } else if (authMode == SelfControlManager.AUTHORITY_PERSONAL_PO) {
      authLabel = "⚠️ Authority Mode: Personal Profile Owner";
      authSub = "Most shields active; tap for OS difference & upgrade guide.";
    } else if (authMode == SelfControlManager.AUTHORITY_WORK_PROFILE_PO) {
      authLabel = "⚠️ Authority Mode: Work Profile Only";
      authSub = "Does NOT filter personal apps! Tap for full Device Owner ADB setup.";
      authDanger = true;
    } else if (authMode == SelfControlManager.AUTHORITY_ADMIN_ONLY) {
      authLabel = "⚠️ Authority Mode: Basic Device Admin";
      authSub = "Limited protections; tap for ADB Device Owner guide.";
      authDanger = true;
    } else {
      authLabel = "⚠️ Authority Mode: Unmanaged";
      authSub = "Tap for ADB Device Owner setup instructions.";
      authDanger = true;
    }

    boolean hasUsage = SelfControlManager.hasUsageStatsPermission(activity);
    boolean hasSecure = SelfControlManager.hasWriteSecureSettingsPermission(activity);
    boolean hasBattery = SelfControlManager.isIgnoringBatteryOptimizations(activity);

    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();
    items.add(
        new SelfControlDialogUi.ActionItem(
            authLabel, authSub, authDanger, this::showManagementPrivilegesInfoDialog));
    items.add(
        new SelfControlDialogUi.ActionItem(
            (hasUsage ? "✅ " : "⚠️ ") + "Usage Access Permission",
            hasUsage ? "Granted & Protected — tap for details" : "Missing — tap to open Settings",
            !hasUsage,
            () -> {
              if (!hasUsage) {
                try {
                  startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                } catch (Exception e) {
                  Toast.makeText(
                          activity,
                          "Unable to open Usage Access Settings",
                          Toast.LENGTH_SHORT)
                      .show();
                }
              } else {
                showUsageAccessInfoDialog();
              }
            }));
    items.add(
        new SelfControlDialogUi.ActionItem(
            (hasSecure ? "✅ " : "⚡ ") + "Secure Settings ADB Authority",
            hasSecure
                ? "Granted — silent Accessibility auto-recovery active"
                : "Not granted — tap for 1-line copyable ADB command",
            false,
            this::showWriteSecureSettingsDialog));
    items.add(
        new SelfControlDialogUi.ActionItem(
            (hasBattery ? "✅ " : "⚠️ ") + "Unrestricted Battery Shield",
            hasBattery ? "Exempt from Android Doze throttling" : "Tap to exempt from Doze",
            !hasBattery,
            this::requestBatteryOptimizationExemption));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "🔋 OEM Autostart & Background Manager",
            "Open manufacturer battery manager so guardians aren't killed in background.",
            false,
            () -> {
              try {
                startActivity(SelfControlManager.getOemAutostartIntent(activity));
              } catch (Exception e) {
                Toast.makeText(
                        activity,
                        "Could not open OEM battery settings directly",
                        Toast.LENGTH_SHORT)
                    .show();
              }
            }));

    SelfControlDialogUi.showActionMenuDialog(
        activity,
        "System Permissions & Authority Health",
        "🛡️ Guardian Health Overview",
        "Ensure CoreDPC has authority and exemption from battery killers so protections never drop.",
        false,
        items,
        "Close");
  }

  private void showUnifiedBackupHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String linkedUri = SelfControlManager.getLinkedGoogleDriveBackupUri(activity);
    boolean isLinked = !TextUtils.isEmpty(linkedUri);
    String linkedName = isLinked ? SelfControlManager.getLinkedBackupDisplayName(activity) : "";
    String defaultDeviceFile = SelfControlManager.getDefaultDeviceBackupFilename();

    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();
    items.add(
        new SelfControlDialogUi.ActionItem(
            isLinked
                ? ("🔄 Save Linked Auto-Backup Now (" + linkedName + ")")
                : ("🔗 Create & Link Continuous Auto-Backup File (" + defaultDeviceFile + ")"),
            isLinked
                ? "Overwrites your continuous sync file right now (automatically updates on changes)."
                : "Recommended: Pick a Drive/Cloud folder via SAF so CoreDPC keeps one file synced automatically.",
            false,
            () -> {
              if (isLinked) {
                boolean ok = SelfControlManager.writeBackupToUri(activity, Uri.parse(linkedUri));
                Toast.makeText(
                        activity,
                        ok
                            ? "Saved latest configuration to " + linkedName
                            : "Failed writing to backup file. Please create a new backup file.",
                        Toast.LENGTH_SHORT)
                    .show();
              } else {
                showBackupFilenamePrompt(defaultDeviceFile, REQUEST_CODE_LINK_GDRIVE_BACKUP);
              }
            }));
    if (isLinked) {
      items.add(
          new SelfControlDialogUi.ActionItem(
              "📄 Link a Different Auto-Backup File",
              "Replace " + linkedName + " with a new file location.",
              false,
              () ->
                  showBackupFilenamePrompt(defaultDeviceFile, REQUEST_CODE_LINK_GDRIVE_BACKUP)));
    }
    items.add(
        new SelfControlDialogUi.ActionItem(
            "☁️ Upload One-Time Snapshot to Google Drive",
            "Sends a static snapshot via Google Drive Share. Note: NOT auto-updated when rules change later.",
            false,
            this::uploadBackupDirectlyToGoogleDrive));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "📂 Import Configuration (.json Filter)",
            "Opens file picker filtered to .json / text config files in Drive & Storage.",
            false,
            () -> launchJsonBackupOpenDocument(false)));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "🗂️ Import Any File (Fallback Picker)",
            "Use if Google Drive hides an older backup .json under a generic MIME type.",
            false,
            () -> launchJsonBackupOpenDocument(true)));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "📤 Export Standalone Snapshot (" + defaultDeviceFile + ")",
            "Save a separate snapshot without changing your continuous Auto-Backup link.",
            false,
            () -> showBackupFilenamePrompt(defaultDeviceFile, REQUEST_CODE_EXPORT_STANDALONE_BACKUP)));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "📋 Paste JSON Text Manually",
            "Restore by pasting exported JSON text directly.",
            false,
            this::showManualJsonPasteDialog));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "🔍 View / Copy Current JSON Config",
            "Inspect or copy your current rules JSON (excludes optional off-device PIN sheets).",
            false,
            this::showCurrentJsonConfigDialog));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "🌐 Export Portable Web Rules (Mac / Windows JSON)",
            "Copy universal web rules, keywords, category packs, SafeSearch, YouTube mode & DNS preset for CoreVeto on Mac or Windows.",
            false,
            this::showPortableWebRulesExportDialog));
    if (isLinked) {
      items.add(
          new SelfControlDialogUi.ActionItem(
              "❌ Unlink Current Auto-Backup File",
              "Stops automatic overwriting of " + linkedName + ".",
              true,
              () -> {
                String warnDetail =
                    "Stop automatic configuration syncing to \""
                        + linkedName
                        + "\"?\n\nThe existing file in Drive/Storage will remain intact, but future policy changes will no longer sync automatically.";
                if (SelfControlManager.getDelayMinutes(activity) > 0) {
                  warnDetail +=
                      "\n\n⚠️ Note: You have an active cooldown delay. Without Auto-Backup, future changes won't be saved automatically off-device.";
                }
                new AlertDialog.Builder(activity)
                    .setTitle("Unlink Auto-Backup File?")
                    .setMessage(warnDetail)
                    .setPositiveButton(
                        "Unlink",
                        (d, w) -> {
                          SelfControlManager.setLinkedGoogleDriveBackupUri(activity, null, false);
                          Toast.makeText(
                                  activity, "Auto-Backup file unlinked", Toast.LENGTH_SHORT)
                              .show();
                          refreshUi();
                        })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
              }));
    }

    SelfControlDialogUi.showActionMenuDialog(
        activity,
        "Backup, Export & Import",
        "Auto-Sync Link vs One-Time Upload",
        "• Auto-Backup Link continuously updates one cloud/storage file whenever rules change.\n"
            + "• One-Time Drive Upload shares a static copy and is NOT linked for future updates.\n"
            + "• Note: Optional Screen Lock PINs from the EFRP sheet are never saved to backups.",
        false,
        items,
        getString(android.R.string.cancel));
  }

  private void showGitHubUpdatesHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String ver =
        "v"
            + GitHubUpdateManager.getCurrentVersionName(activity)
            + " (Build "
            + GitHubUpdateManager.getCurrentVersionCode(activity)
            + ")";
    if (!CoreDpcBuildConfig.isSelfUpdaterEnabled(activity)) {
      new AlertDialog.Builder(activity)
          .setTitle("App Updates (F-Droid / IzzyOnDroid)")
          .setMessage(
              "Installed: "
                  + ver
                  + "\nFlavor: F-Droid / IzzyOnDroid\n\n"
                  + "In-app self-updating is disabled in this build so updates remain managed "
                  + "exclusively by your F-Droid client (e.g., IzzyOnDroid / Droid-ify / Neo Store).")
          .setPositiveButton(android.R.string.ok, null)
          .show();
      return;
    }
    String slug = GitHubUpdateManager.getRepoSlug(activity);
    boolean autoCheck = GitHubUpdateManager.isAutoCheckEnabled(activity);

    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();
    items.add(
        new SelfControlDialogUi.ActionItem(
            "🚀 Check for Updates Now",
            "Installed: " + ver,
            false,
            this::checkGithubUpdateNow));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "🌐 GitLab Repository Source",
            TextUtils.isEmpty(slug) ? "Not configured — tap to set owner/repo" : slug,
            false,
            this::showConfigureRepoDialog));
    items.add(
        new SelfControlDialogUi.ActionItem(
            (autoCheck ? "✅ " : "☐ ") + "Automatic Background Update Checks",
            autoCheck ? "Enabled — tap to pause" : "Disabled — tap to enable",
            false,
            () -> {
              boolean nextAutoCheck = !autoCheck;
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity,
                      SelfControlManager.ACTION_TYPE_SET_GITHUB_UPDATE_CONFIG,
                      "auto_check");
              boolean instant = SelfControlManager.isInstantTighteningAllowed(activity);
              if (!nextAutoCheck && delayMin > 0) {
                confirmAndQueuePendingChangeWithDelay(
                    SelfControlManager.ACTION_TYPE_SET_GITHUB_UPDATE_CONFIG,
                    "auto_check",
                    "false",
                    getString(R.string.self_control_pending_github_update_config),
                    delayMin);
                return;
              }
              if (nextAutoCheck && !instant && delayMin > 0) {
                confirmAndQueuePendingChangeWithDelay(
                    SelfControlManager.ACTION_TYPE_SET_GITHUB_UPDATE_CONFIG,
                    "auto_check",
                    "true",
                    getString(R.string.self_control_pending_github_update_config),
                    delayMin);
                return;
              }
              GitHubUpdateManager.setAutoCheckEnabledDirect(activity, nextAutoCheck);
              Toast.makeText(
                      activity,
                      nextAutoCheck
                          ? "Automatic update checks enabled"
                          : "Automatic update checks disabled",
                      Toast.LENGTH_SHORT)
                  .show();
              refreshUi();
            }));

    SelfControlDialogUi.showActionMenuDialog(
        activity,
        "App Updates & GitLab Releases",
        null,
        null,
        false,
        items,
        "Close");
  }

  private void showConfigureRepoDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) return;
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "GitLab Repository Source",
            "Enter your GitLab repository in 'owner/repo' format (or paste its URL). CoreDPC checks GitLab Releases for silent DPC updates."));
    final EditText input =
        SelfControlDialogUi.createStyledInput(
            activity,
            "e.g. blockerlab/coredpc",
            GitHubUpdateManager.getRepoSlug(activity));
    sc.body.addView(input);

    new AlertDialog.Builder(activity)
        .setTitle("GitLab Repository Source")
        .setView(sc.scrollView)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              String rawSlug = input.getText().toString().trim();
              String normalized = GitHubUpdateManager.normalizeRepoSlug(rawSlug);
              String currentSlug = GitHubUpdateManager.getRepoSlug(activity);
              if (normalized.equals(currentSlug)) {
                return;
              }
              int delayMin =
                  SelfControlManager.getEffectiveDelayMinutesForAction(
                      activity,
                      SelfControlManager.ACTION_TYPE_SET_GITHUB_UPDATE_CONFIG,
                      "repo_slug");
              if (delayMin > 0) {
                confirmAndQueuePendingChangeWithDelay(
                    SelfControlManager.ACTION_TYPE_SET_GITHUB_UPDATE_CONFIG,
                    "repo_slug",
                    normalized,
                    getString(R.string.self_control_pending_github_update_config),
                    delayMin);
                return;
              }
              GitHubUpdateManager.setRepoSlugDirect(activity, normalized);
              Toast.makeText(activity, "Repository updated.", Toast.LENGTH_SHORT).show();
              refreshUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void checkGithubUpdateNow() {
    Activity activity = getActivity();
    if (!isFragmentUiAlive(activity)) return;
    String slug = GitHubUpdateManager.getRepoSlug(activity);
    if (TextUtils.isEmpty(slug)) {
      showConfigureRepoDialog();
      return;
    }

    dismissActiveProgressDialog();
    final ProgressDialog progress = new ProgressDialog(activity);
    progress.setMessage("Checking GitLab for latest release…");
    progress.setCancelable(false);
    mActiveProgressDialog = progress;
    progress.show();

    GitHubUpdateManager.checkForUpdate(
        activity,
        new GitHubUpdateManager.CheckCallback() {
          @Override
          public void onSuccess(GitHubUpdateManager.ReleaseInfo release) {
            if (!isFragmentUiAlive(activity)) return;
            dismissActiveProgressDialog();
            if (release.isNewer) {
              String sizeMb =
                  release.sizeBytes > 0
                      ? String.format(
                          java.util.Locale.ROOT, " • %.1f MB", release.sizeBytes / (1024.0 * 1024.0))
                      : "";
              new AlertDialog.Builder(activity)
                  .setTitle("🚀 Update Available: " + release.tagName)
                  .setIcon(android.R.drawable.ic_dialog_info)
                  .setMessage(
                      "A new production release is available on GitLab!\n\n"
                          + "• Version: " + release.tagName + sizeMb + "\n"
                          + "• Title: " + release.title + "\n\n"
                          + "Release Notes:\n"
                          + (TextUtils.isEmpty(release.changelog) ? "No changelog provided." : release.changelog)
                          + "\n\nWould you like to download and install this update silently now?")
                  .setPositiveButton(
                      "Download & Install",
                      (dialog, which) -> {
                        startUpdateDownloadAndInstall(activity, release);
                      })
                  .setNegativeButton("Later", null)
                  .show();
            } else {
              new AlertDialog.Builder(activity)
                  .setTitle("Up to Date")
                  .setIcon(android.R.drawable.ic_dialog_info)
                  .setMessage(
                      "You are already running the latest version of CoreDPC.\n\n"
                          + "• Installed Version: v"
                          + GitHubUpdateManager.getCurrentVersionName(activity)
                          + "\n"
                          + "• Latest Release: "
                          + release.tagName)
                  .setPositiveButton(android.R.string.ok, null)
                  .show();
            }
          }

          @Override
          public void onError(String error) {
            if (!isFragmentUiAlive(activity)) return;
            dismissActiveProgressDialog();
            new AlertDialog.Builder(activity)
                .setTitle("Update Check Failed")
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setMessage("Could not check for updates:\n\n" + error)
                .setPositiveButton(android.R.string.ok, null)
                .show();
          }
        });
  }

  private void startUpdateDownloadAndInstall(
      Activity activity, GitHubUpdateManager.ReleaseInfo release) {
    if (!isFragmentUiAlive(activity)) return;
    dismissActiveProgressDialog();
    final ProgressDialog downloadProgress = new ProgressDialog(activity);
    downloadProgress.setTitle("Downloading Update");
    downloadProgress.setMessage("Connecting to release server…");
    downloadProgress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
    downloadProgress.setMax(100);
    downloadProgress.setCancelable(false);
    mActiveProgressDialog = downloadProgress;
    downloadProgress.show();

    GitHubUpdateManager.downloadUpdate(
        activity,
        release.downloadUrl,
        new GitHubUpdateManager.DownloadCallback() {
          @Override
          public void onProgress(int percent, long downloadedBytes, long totalBytes) {
            if (!isFragmentUiAlive(activity)) return;
            downloadProgress.setProgress(percent);
            String mbText =
                String.format(
                    java.util.Locale.ROOT,
                    "%.1f MB / %.1f MB (%d%%)",
                    downloadedBytes / (1024.0 * 1024.0),
                    totalBytes / (1024.0 * 1024.0),
                    percent);
            downloadProgress.setMessage(mbText);
          }

          @Override
          public void onSuccess(java.io.File downloadedApk) {
            if (!isFragmentUiAlive(activity)) return;
            downloadProgress.setMessage("Applying silent update via Device Owner…");
            GitHubUpdateManager.installUpdateSilently(
                activity,
                downloadedApk,
                new GitHubUpdateManager.InstallCallback() {
                  @Override
                  public void onSuccess() {
                    if (!isFragmentUiAlive(activity)) return;
                    dismissActiveProgressDialog();
                    Toast.makeText(
                            activity,
                            "Update committed! The app will reload momentarily.",
                            Toast.LENGTH_LONG)
                        .show();
                  }

                  @Override
                  public void onError(String error) {
                    if (!isFragmentUiAlive(activity)) return;
                    dismissActiveProgressDialog();
                    new AlertDialog.Builder(activity)
                        .setTitle("Silent Install Failed")
                        .setIcon(android.R.drawable.ic_dialog_alert)
                        .setMessage(
                            "The update downloaded successfully, but the system could not apply it:\n\n"
                                + error
                                + "\n\nEnsure the new APK is signed with the same release key.")
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
                  }
                });
          }

          @Override
          public void onError(String error) {
            if (!isFragmentUiAlive(activity)) return;
            dismissActiveProgressDialog();
            new AlertDialog.Builder(activity)
                .setTitle("Download Failed")
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setMessage("Failed downloading update:\n\n" + error)
                .setPositiveButton(android.R.string.ok, null)
                .show();
          }
        });
  }
}
