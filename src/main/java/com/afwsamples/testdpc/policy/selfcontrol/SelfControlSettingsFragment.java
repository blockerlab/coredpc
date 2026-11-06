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
import android.net.Uri;
import android.os.Build.VERSION_CODES;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.UserManager;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.EditText;
import android.widget.LinearLayout;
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
  private static final int REQUEST_CODE_RESTORE_GDRIVE_BACKUP = 9102;
  private static final int REQUEST_CODE_EXPORT_STANDALONE_BACKUP = 9103;

  private static final int[] PRESET_LEASE_MINUTES = {0, 5, 10, 15, 30, 45, 60, 120, 180};
  private static final int[] PRESET_BASELINE_FLOOR_MINUTES = {0, 5, 15, 30, 45, 60, 120, 240};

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

  private InfoPreference mManagementStatusPreference;
  private InfoPreference mUsageAccessPreference;
  private InfoPreference mWriteSecureSettingsPreference;
  private InfoSwitchPreference mInstantTighteningPreference;
  private InfoPreference mLeasePreference;
  private InfoPreference mBaselineFloorPreference;
  private InfoPreference mBaselinePoliciesPreference;
  private InfoPreference mBatteryShieldPreference;

  private InfoPreference mGoogleDriveLinkPreference;
  private InfoPreference mRestoreBackupPreference;

  private InfoPreference mTransferOwnershipPreference;
  private InfoPreference mEmergencyResetPreference;
  private InfoPreference mRemoveDeviceOwnerPreference;
  private InfoPreference mPartnerPasscodePreference;

  private InfoSwitchPreference mDisallowDebuggingPreference;
  private InfoSwitchPreference mDisallowFactoryResetPreference;
  private InfoPreference mFrpPolicyPreference;

  // GitHub Updates & Releases
  private InfoPreference mGithubRepoPreference;
  private SwitchPreference mAutoUpdateCheckPreference;
  private InfoPreference mCheckUpdateNowPreference;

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

    // 1. Management Authority & Permissions
    PreferenceCategory statusCategory = new PreferenceCategory(prefContext);
    statusCategory.setTitle("🔑 Management Authority & Permissions");
    screen.addPreference(statusCategory);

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
    statusCategory.addPreference(mManagementStatusPreference);

    // 2. Ratchet & Minimum Delay for Critical Protections (Main Cooldown Delay lives at the top of Policies)
    PreferenceCategory delayCategory = new PreferenceCategory(prefContext);
    delayCategory.setTitle("⏱️ Ratchet & Minimum Delay Rules");
    screen.addPreference(delayCategory);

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
    delayCategory.addPreference(mInstantTighteningPreference);

    mBaselineFloorPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_baseline_floor_title,
                    R.string.self_control_baseline_floor_info));
    mBaselineFloorPreference.setTitle("🔒 Minimum Delay for Critical Protections");
    mBaselineFloorPreference.setKey("baseline_floor");
    mBaselineFloorPreference.setOnPreferenceClickListener(
        pref -> {
          showCoreRedLineVaultHubDialog();
          return true;
        });
    delayCategory.addPreference(mBaselineFloorPreference);

    // 3. Configuration Backup, Export & Import
    PreferenceCategory backupCategory = new PreferenceCategory(prefContext);
    backupCategory.setTitle("💾 Configuration Backup, Export & Import");
    screen.addPreference(backupCategory);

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
    backupCategory.addPreference(mGoogleDriveLinkPreference);

    // 4. Recovery, Ownership & Admin Controls
    PreferenceCategory adminCategory = new PreferenceCategory(prefContext);
    adminCategory.setTitle("🛡️ Recovery, Ownership & Admin Controls");
    screen.addPreference(adminCategory);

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
    adminCategory.addPreference(mPartnerPasscodePreference);

    mEmergencyResetPreference =
        new InfoPreference(
            prefContext,
            true,
            () ->
                showInfoDialog(
                    R.string.self_control_emergency_reset_title,
                    R.string.self_control_emergency_reset_info));
    mEmergencyResetPreference.setTitle("🔄 Reset All Policies or Unenroll Device Owner");
    mEmergencyResetPreference.setKey("emergency_reset");
    mEmergencyResetPreference.setSummary(
        "Reset all active policies to default (keeping Device Owner), or completely unenroll CoreDPC");
    mEmergencyResetPreference.setOnPreferenceClickListener(
        pref -> {
          showResetOrUnenrollHubDialog();
          return true;
        });
    adminCategory.addPreference(mEmergencyResetPreference);

    if (Util.isDeviceOwner(prefContext) && Util.SDK_INT >= VERSION_CODES.P) {
      mTransferOwnershipPreference =
          new InfoPreference(
              prefContext,
              true,
              () ->
                  showInfoDialog(
                      R.string.self_control_transfer_ownership_title,
                      R.string.self_control_transfer_ownership_info));
      mTransferOwnershipPreference.setTitle(
          "Transfer Device Ownership (Advanced — DPC Apps Only)");
      mTransferOwnershipPreference.setKey("transfer_ownership");
      mTransferOwnershipPreference.setSummary(
          "Migrate Device Owner authority to another dedicated DPC app (system & non-DPC apps are blocked)");
      mTransferOwnershipPreference.setOnPreferenceClickListener(
          pref -> {
            showSafeTransferOwnershipPrompt();
            return true;
          });
      adminCategory.addPreference(mTransferOwnershipPreference);
    }

    // 5. High-Risk Enterprise Restrictions
    PreferenceCategory dangerCategory = new PreferenceCategory(prefContext);
    dangerCategory.setTitle(R.string.self_control_danger_category);
    screen.addPreference(dangerCategory);

    mDisallowDebuggingPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_DEBUGGING_FEATURES,
            R.string.self_control_disallow_debugging_title,
            R.string.self_control_disallow_debugging_summary,
            R.string.self_control_disallow_debugging_info,
            true);
    dangerCategory.addPreference(mDisallowDebuggingPreference);

    mDisallowFactoryResetPreference =
        createRestrictionSwitch(
            prefContext,
            UserManager.DISALLOW_FACTORY_RESET,
            R.string.self_control_disallow_factory_reset_title,
            R.string.self_control_disallow_factory_reset_summary,
            R.string.self_control_disallow_factory_reset_info,
            true);
    dangerCategory.addPreference(mDisallowFactoryResetPreference);

    if (Util.isDeviceOwner(prefContext)) {
      PreferenceCategory frpCategory = new PreferenceCategory(prefContext);
      frpCategory.setTitle(R.string.self_control_frp_category);
      screen.addPreference(frpCategory);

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

            showDangerConfirmationDialog(
                R.string.self_control_frp_policy_info,
                () ->
                    getFragmentManager()
                        .beginTransaction()
                        .addToBackStack(SelfControlSettingsFragment.class.getName())
                        .replace(R.id.container, new FactoryResetProtectionPolicyFragment())
                        .commit());
            return true;
          });
      frpCategory.addPreference(mFrpPolicyPreference);
    }

    // 7. App Updates & Maintenance
    PreferenceCategory updateCategory = new PreferenceCategory(prefContext);
    updateCategory.setTitle("🚀 App Updates & GitHub Maintenance");
    screen.addPreference(updateCategory);

    mGithubRepoPreference =
        new InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    R.string.self_control_github_repo_title,
                    R.string.self_control_github_repo_info));
    mGithubRepoPreference.setTitle("App Updates & GitHub Releases");
    mGithubRepoPreference.setKey("pref_github_repo_slug");
    mGithubRepoPreference.setOnPreferenceClickListener(
        pref -> {
          showGitHubUpdatesHubDialog();
          return true;
        });
    updateCategory.addPreference(mGithubRepoPreference);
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

  private void refreshUi() {
    Context context = getActivity();
    if (context == null) {
      return;
    }

    if (mManagementStatusPreference != null) {
      String authShort;
      if (Util.isDeviceOwner(context)) {
        authShort = "Authority: DO ✅";
      } else if (Util.isProfileOwner(context)) {
        authShort = "Authority: PO ⚠️";
      } else if (mDpm != null && mDpm.isAdminActive(mAdminComponent)) {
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

    if (mInstantTighteningPreference != null) {
      mInstantTighteningPreference.setChecked(
          SelfControlManager.isInstantTighteningAllowed(context));
    }
    if (mBaselineFloorPreference != null) {
      int floorMin = SelfControlManager.getBaselineFloorMinutes(context);
      Set<String> policies = SelfControlManager.getBaselinePolicies(context);
      if (floorMin <= 0 || policies.isEmpty()) {
        mBaselineFloorPreference.setSummary(
            "Off — All policies use your main Cooldown Delay");
      } else {
        mBaselineFloorPreference.setSummary(
            "Enforces at least "
                + formatMinutesLabel(floorMin)
                + " delay on "
                + policies.size()
                + " critical protections (even when main delay is 0m)");
      }
    }
    if (mPartnerPasscodePreference != null) {
      mPartnerPasscodePreference.setSummary(
          SelfControlManager.hasPartnerPasscode(context)
              ? R.string.self_control_passcode_set
              : R.string.self_control_passcode_not_set);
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
      mDisallowFactoryResetPreference.setChecked(
          mUserManager.hasUserRestriction(UserManager.DISALLOW_FACTORY_RESET));
    }
    if (mFrpPolicyPreference != null) {
      boolean supported = true;
      try {
        mDpm.getFactoryResetProtectionPolicy(mAdminComponent);
      } catch (UnsupportedOperationException | SecurityException e) {
        supported = false;
      } catch (Exception ignored) {
      }
      if (!supported) {
        mFrpPolicyPreference.setSummary(
            "⚠️ Hardware Unsupported — Device/emulator lacks Persistent Data Block partition");
      } else {
        mFrpPolicyPreference.setSummary(R.string.self_control_frp_policy_summary);
      }
    }
    if (mGithubRepoPreference != null) {
      String slug = GitHubUpdateManager.getRepoSlug(context);
      boolean autoCheck = GitHubUpdateManager.isAutoCheckEnabled(context);
      String ver =
          "v"
              + GitHubUpdateManager.getCurrentVersionName(context)
              + " ("
              + GitHubUpdateManager.getCurrentVersionCode(context)
              + ")";
      String repoStr = TextUtils.isEmpty(slug) ? "Repo: Not set" : ("Repo: " + slug);
      mGithubRepoPreference.setSummary(
          "Installed: "
              + ver
              + " | "
              + repoStr
              + " | Auto-Check: "
              + (autoCheck ? "On" : "Off"));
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
    Context context = getActivity();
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
    Context context = getActivity();
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin = SelfControlManager.getDelayMinutes(context);

    if (enable) {
      if (instantAllowed || delayMin == 0) {
        SelfControlManager.applyUserRestrictionWithAutoTime(context, restrictionKey, true);
        Toast.makeText(context, displayTitle + " enabled", Toast.LENGTH_SHORT).show();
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
        SelfControlManager.applyUserRestrictionWithAutoTime(context, restrictionKey, false);
        Toast.makeText(context, displayTitle + " disabled", Toast.LENGTH_SHORT).show();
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
                if (SelfControlManager.getDelayMinutes(activity) == 0) {
                  SelfControlManager.setPartnerPasscode(activity, "");
                  refreshUi();
                } else {
                  confirmAndQueuePendingChange(
                      SelfControlManager.ACTION_TYPE_CLEAR_PASSCODE,
                      "",
                      "",
                      getString(R.string.self_control_pending_clear_passcode));
                }
              })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
    }
  }

  private void showLeaseSelectionDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] options = new String[PRESET_LEASE_MINUTES.length];
    for (int i = 0; i < PRESET_LEASE_MINUTES.length; i++) {
      int min = PRESET_LEASE_MINUTES[i];
      options[i] =
          min == 0
              ? getString(R.string.self_control_lease_unlimited)
              : getString(R.string.self_control_lease_minutes_format, min);
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_lease_title)
        .setItems(
            options,
            (dialog, which) -> requestSetLeaseMinutes(PRESET_LEASE_MINUTES[which]))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestSetLeaseMinutes(int newLeaseMin) {
    Context context = getActivity();
    int currentLeaseMin = SelfControlManager.getUnlockLeaseMinutes(context);
    if (newLeaseMin == currentLeaseMin) {
      SelfControlManager.removePendingChange(
          context, SelfControlManager.ACTION_TYPE_SET_LEASE_MINUTES);
      refreshUi();
      return;
    }

    boolean isTightening =
        newLeaseMin > 0 && (currentLeaseMin == 0 || newLeaseMin < currentLeaseMin);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin = SelfControlManager.getDelayMinutes(context);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setUnlockLeaseMinutesDirect(context, newLeaseMin);
    } else {
      String label =
          newLeaseMin == 0
              ? getString(R.string.self_control_lease_unlimited)
              : newLeaseMin + "m";
      SelfControlManager.queuePendingChange(
          context,
          SelfControlManager.ACTION_TYPE_SET_LEASE_MINUTES,
          SelfControlManager.ACTION_TYPE_SET_LEASE_MINUTES,
          "",
          String.valueOf(newLeaseMin),
          getString(R.string.self_control_pending_lease_title, label));
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshUi();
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

    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    root.setPadding(pad, pad / 2, pad, pad / 2);

    android.widget.TextView info = new android.widget.TextView(activity);
    info.setTextSize(13f);
    info.setTextColor(0xFF455A64);
    info.setPadding(0, 0, 0, pad / 2);
    info.setText(
        "ℹ️ How Minimum Delay for Critical Protections Works:\n"
            + "• Suppose you want to keep your main Cooldown Delay short (e.g. 0 or 5 minutes) so you can easily adjust everyday apps or settings, BUT you still want a longer waiting period before you can turn off your core filters (like the 22,300+ Filter, Unified DNS, or SafeSearch).\n"
            + "• Any protection checked below will ALWAYS require waiting out at least this Minimum Delay before it can be turned off — even when your main Cooldown Delay is set to 0 minutes.");
    root.addView(info);

    final AlertDialog[] dlgRef = new AlertDialog[1];

    android.widget.Button floorBtn = new android.widget.Button(activity);
    floorBtn.setAllCaps(false);
    floorBtn.setText("⏱️ Minimum Delay Duration: " + floorLabel + " (Tap to Change)");
    floorBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showBaselineFloorDialog();
        });
    root.addView(floorBtn);

    android.widget.Button polBtn = new android.widget.Button(activity);
    polBtn.setAllCaps(false);
    polBtn.setText(
        "🛡️ Select Critical Protections ("
            + policies.size()
            + " / "
            + BASELINE_POLICY_KEYS.length
            + " selected)…");
    polBtn.setOnClickListener(
        v -> {
          if (dlgRef[0] != null) dlgRef[0].dismiss();
          showBaselinePoliciesDialog();
        });
    root.addView(polBtn);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("🔒 Minimum Delay for Critical Protections")
            .setView(root)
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
    long delayMs =
        Math.min(SelfControlManager.getDelayMillis(activity), TimeUnit.HOURS.toMillis(48));
    String delayDesc =
        delayMs == 0
            ? "Immediate (0m delay)"
            : ("Requires " + SelfControlManager.formatDuration(delayMs) + " cooldown");

    List<String> items = new ArrayList<>();
    items.add(
        "🔄 Reset All Policies to Default (Keep Device Owner Active)\n"
            + "   Clears all blocks & unsuspends all apps without losing ADB setup ("
            + delayDesc
            + ")");
    if (hasAdmin) {
      items.add(
          "🔓 Unenroll & Remove Device Owner Completely\n"
              + "   Resets all policies AND removes CoreDPC's admin authority so you can uninstall ("
              + delayDesc
              + ")");
    }

    new AlertDialog.Builder(activity)
        .setTitle("Reset Policies or Unenroll CoreDPC")
        .setItems(
            items.toArray(new String[0]),
            (dialog, which) -> {
              if (which == 0) {
                queueBreakGlassEmergencyReset();
              } else if (which == 1) {
                requestRemoveDeviceOwner();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showSafeTransferOwnershipPrompt() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("⚠️ Important Warning: Transferring Device Ownership")
        .setMessage(
            "READ CAREFULLY BEFORE PROCEEDING:\n\n"
                + "• Android Device Owner can ONLY be transferred to another dedicated Device Policy Controller (DPC) app that explicitly supports Android Enterprise ownership transfer and provides its own unenroll/remove-admin button.\n\n"
                + "• System apps (like Google Play Services 'com.google.android.gms', Gmail 'com.google.android.gm', Find My Device) and ordinary screen blockers are NOT Device Owner controllers and are automatically filtered out by CoreDPC so you cannot accidentally lock yourself out of your phone.\n\n"
                + "• Only transfer ownership to a verified DPC app that you know has a 'Remove Device Owner' option.")
        .setPositiveButton(
            "Continue to DPC Picker",
            (d, w) ->
                getFragmentManager()
                    .beginTransaction()
                    .addToBackStack(PickTransferComponentFragment.class.getName())
                    .replace(R.id.container, new PickTransferComponentFragment())
                    .commit())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showBaselineFloorDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] options = new String[PRESET_BASELINE_FLOOR_MINUTES.length + 1];
    for (int i = 0; i < PRESET_BASELINE_FLOOR_MINUTES.length; i++) {
      int min = PRESET_BASELINE_FLOOR_MINUTES[i];
      options[i] =
          min == 0
              ? "0 minutes (Off — Use standard delay for all policies)"
              : formatMinutesLabel(min);
    }
    options[PRESET_BASELINE_FLOOR_MINUTES.length] =
        getString(R.string.self_control_delay_custom_option);

    new AlertDialog.Builder(activity)
        .setTitle("Select Minimum Delay Duration")
        .setItems(
            options,
            (dialog, which) -> {
              if (which < PRESET_BASELINE_FLOOR_MINUTES.length) {
                requestSetBaselineFloorMinutes(PRESET_BASELINE_FLOOR_MINUTES[which]);
              } else {
                showCustomBaselineFloorPrompt();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showCustomBaselineFloorPrompt() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final EditText input = new EditText(activity);
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    input.setHint(R.string.self_control_delay_custom_hint);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_baseline_floor_title)
        .setMessage(
            "Recommended baseline safety floor: 15 to 60 minutes.\n"
                + "Maximum permitted: 1,440 minutes (24 hours).\n\n"
                + "Enter baseline delay floor in minutes:")
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              try {
                int minutes = Integer.parseInt(input.getText().toString().trim());
                if (minutes > 1440) {
                  Toast.makeText(
                          activity,
                          "Delay capped at 1,440 minutes (24 hours) for safety",
                          Toast.LENGTH_LONG)
                      .show();
                  minutes = 1440;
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
    Context context = getActivity();
    int currentFloor = SelfControlManager.getBaselineFloorMinutes(context);
    if (newMinutes == currentFloor) {
      SelfControlManager.removePendingChange(
          context, SelfControlManager.ACTION_TYPE_SET_BASELINE_FLOOR);
      refreshUi();
      return;
    }
    boolean isTightening = newMinutes > currentFloor;
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);

    if (isTightening && instantAllowed) {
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
    boolean[] checked = new boolean[BASELINE_POLICY_KEYS.length];
    for (int i = 0; i < BASELINE_POLICY_KEYS.length; i++) {
      checked[i] = currentVault.contains(BASELINE_POLICY_KEYS[i]);
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_baseline_policies_title)
        .setMultiChoiceItems(
            BASELINE_POLICY_LABELS,
            checked,
            (dialog, which, isChecked) -> checked[which] = isChecked)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              Set<String> newVault = new HashSet<>();
              for (int i = 0; i < BASELINE_POLICY_KEYS.length; i++) {
                if (checked[i]) {
                  newVault.add(BASELINE_POLICY_KEYS[i]);
                }
              }
              requestSetBaselinePolicies(newVault);
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestSetBaselinePolicies(Set<String> newVault) {
    Context context = getActivity();
    Set<String> currentVault = SelfControlManager.getBaselinePolicies(context);
    if (currentVault.equals(newVault)) {
      SelfControlManager.removePendingChange(
          context, SelfControlManager.ACTION_TYPE_SET_BASELINE_POLICIES);
      refreshUi();
      return;
    }

    boolean isLoosened = !newVault.containsAll(currentVault);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);

    if (!isLoosened && instantAllowed) {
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
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_BASELINE_POLICIES,
          "",
          jsonArrayStr,
          getString(R.string.self_control_pending_baseline_policies));
    }
  }

  private void queueBreakGlassEmergencyReset() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    long fortyEightHoursMs = TimeUnit.HOURS.toMillis(48);
    long delayMs = Math.min(SelfControlManager.getDelayMillis(activity), fortyEightHoursMs);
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
        "dpm set-device-owner com.afwsamples.testdpc/.DeviceAdminReceiver";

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

  private void showWriteSecureSettingsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean granted = SelfControlManager.hasWriteSecureSettingsPermission(activity);
    final String adbSingleCommand =
        "adb shell pm grant com.afwsamples.testdpc android.permission.WRITE_SECURE_SETTINGS";
    final String adbAllInOneCommand =
        "adb shell \"dpm set-device-owner com.afwsamples.testdpc/.DeviceAdminReceiver && pm grant com.afwsamples.testdpc android.permission.WRITE_SECURE_SETTINGS && appops set com.afwsamples.testdpc GET_USAGE_STATS allow\"";

    StringBuilder sb = new StringBuilder();
    sb.append("⚡ WRITE_SECURE_SETTINGS AUTHORITY:\n\n");
    if (granted) {
      sb.append("• Status: ✅ Granted (Privileged Auto-Recovery Active)\n\n");
      sb.append("• Superpowers Unlocked:\n");
      sb.append(
          "  1. Instant Silent Auto-Re-Enable: If Samsung Device Care, Xiaomi MIUI, or any task"
              + " killer shuts down the Accessibility Guard, TestDPC automatically turns it back"
              + " ON in < 5ms.\n");
      sb.append(
          "  2. Permanent Resilience: Survives reboots and eliminates the need for manual user"
              + " re-enabling.\n\n");
      sb.append("No further action required!");
    } else {
      sb.append("• Status: ⚠️ Not Granted\n\n");
      sb.append("• Why is this needed?\n");
      sb.append(
          "  By default, Android prevents apps (even Device Owners) from silently turning on"
              + " Accessibility Services in the background to protect user privacy.\n\n");
      sb.append("• Option A: Grant Permission Only (if already Device Owner):\n");
      sb.append("  ").append(adbSingleCommand).append("\n\n");
      sb.append("• Option B: All-In-One Provisioning (DO + Secure Settings + Usage Access):\n");
      sb.append("  ").append(adbAllInOneCommand).append("\n\n");
      sb.append("Tap 'Copy Command' below to copy either command to your clipboard.");
    }

    AlertDialog.Builder b =
        new AlertDialog.Builder(activity)
            .setTitle("Secure Settings Authority (ADB)")
            .setMessage(sb.toString())
            .setPositiveButton(android.R.string.ok, null);
    if (!granted) {
      b.setNeutralButton(
          "Copy Command",
          (dialog, which) -> {
            String[] copyOptions = {
              "Copy Single Permission Command",
              "Copy All-In-One Chained Setup (DO + Permissions)"
            };
            new AlertDialog.Builder(activity)
                .setTitle("Select Command to Copy")
                .setItems(
                    copyOptions,
                    (dlg, idx) -> {
                      String toCopy = (idx == 0) ? adbSingleCommand : adbAllInOneCommand;
                      try {
                        android.content.ClipboardManager clipboard =
                            (android.content.ClipboardManager)
                                activity.getSystemService(Context.CLIPBOARD_SERVICE);
                        android.content.ClipData clip =
                            android.content.ClipData.newPlainText("ADB Command", toCopy);
                        if (clipboard != null) {
                          clipboard.setPrimaryClip(clip);
                          Toast.makeText(
                                  activity,
                                  "Copied: " + copyOptions[idx],
                                  Toast.LENGTH_SHORT)
                              .show();
                        }
                      } catch (Exception e) {
                        Toast.makeText(activity, "Failed to copy to clipboard", Toast.LENGTH_SHORT).show();
                      }
                    })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
          });
    }
    b.show();
  }

  private void requestRemoveDeviceOwner() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int delayMin = SelfControlManager.getDelayMinutes(activity);
    String authorityType =
        Util.isDeviceOwner(activity)
            ? "Device Owner"
            : (Util.isProfileOwner(activity) ? "Profile Owner" : "Device Admin");

    if (delayMin == 0) {
      new AlertDialog.Builder(activity)
          .setTitle("Revoke Admin Privileges")
          .setMessage(
              "Are you sure you want to revoke "
                  + authorityType
                  + "? This will reset all self-control policies and unregister TestDPC.")
          .setPositiveButton(
              "Revoke Now",
              (dialog, which) -> {
                SelfControlManager.executeEmergencyBreakGlassReset(activity);
                if (Util.isDeviceOwner(activity)) {
                  mDpm.clearDeviceOwnerApp(activity.getPackageName());
                } else if (Util.isProfileOwner(activity)) {
                  try {
                    mDpm.clearProfileOwner(mAdminComponent);
                  } catch (Exception e) {
                    mDpm.wipeData(0);
                  }
                } else if (mDpm != null && mDpm.isAdminActive(mAdminComponent)) {
                  mDpm.removeActiveAdmin(mAdminComponent);
                }
                Toast.makeText(activity, "Admin privileges revoked", Toast.LENGTH_SHORT).show();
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

  private void startLinkGoogleDriveBackupFlow() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String linkedUri = SelfControlManager.getLinkedGoogleDriveBackupUri(activity);
    boolean isLinked = !TextUtils.isEmpty(linkedUri);
    String linkedName = isLinked ? SelfControlManager.getLinkedBackupDisplayName(activity) : "";
    String defaultDeviceFile = SelfControlManager.getDefaultDeviceBackupFilename();

    if (!isLinked) {
      showBackupFilenamePrompt(defaultDeviceFile, REQUEST_CODE_LINK_GDRIVE_BACKUP);
      return;
    }

    String[] options = {
      "💾 Save / Update Linked Backup Now (" + linkedName + ")",
      "📄 Create New Device-Named Auto-Backup File (" + defaultDeviceFile + ")…",
      "❌ Unlink Current Auto-Backup File"
    };

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_gdrive_link_title)
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                boolean ok = SelfControlManager.writeBackupToUri(activity, Uri.parse(linkedUri));
                Toast.makeText(
                        activity,
                        ok
                            ? "Saved latest configuration to " + linkedName
                            : "Failed writing to backup file. Please create a new backup file.",
                        Toast.LENGTH_SHORT)
                    .show();
              } else if (which == 1) {
                showBackupFilenamePrompt(defaultDeviceFile, REQUEST_CODE_LINK_GDRIVE_BACKUP);
              } else if (which == 2) {
                SelfControlManager.setLinkedGoogleDriveBackupUri(activity, null, false);
                Toast.makeText(activity, "Auto-Backup file unlinked", Toast.LENGTH_SHORT).show();
                refreshUi();
              }
            })
        .setNeutralButton(
            "💡 How Cloud Picker Works",
            (dialog, which) ->
                showInfoDialog(
                    R.string.self_control_gdrive_link_title,
                    R.string.self_control_gdrive_link_info))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showBackupFilenamePrompt(String suggestedName, int requestCode) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final EditText input = new EditText(activity);
    input.setText(suggestedName);
    input.setSelection(suggestedName.length());

    new AlertDialog.Builder(activity)
        .setTitle("Save Configuration Backup")
        .setMessage(
            "⚠️ Online Cloud Warning:\nSaving locally on your phone is not safe if your device is wiped, lost, or broken.\n\n"
                + "💡 How to Save to Google Drive:\n"
                + "In the system file picker that opens next:\n"
                + "1. Tap the top-left menu icon (☰).\n"
                + "2. Tap Google Drive and select your Google account.\n"
                + "3. Tap 'Save'.\n\n"
                + "Enter filename below:")
        .setView(input)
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
              startActivityForResult(intent, requestCode);
            })
        .setNeutralButton(
            "☁️ Upload to Google Drive Directly",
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
              activity, "com.afwsamples.testdpc.fileprovider", file);

      Intent sendIntent = new Intent(Intent.ACTION_SEND);
      sendIntent.setType("application/json");
      sendIntent.putExtra(Intent.EXTRA_STREAM, uri);
      sendIntent.putExtra(Intent.EXTRA_SUBJECT, "CoreDPC Backup: " + fileName);
      sendIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

      Intent driveIntent = new Intent(sendIntent);
      driveIntent.setPackage("com.google.android.apps.docs");
      if (driveIntent.resolveActivity(activity.getPackageManager()) != null) {
        startActivity(driveIntent);
      } else {
        startActivity(
            Intent.createChooser(sendIntent, "Save Configuration Backup to Google Drive / Cloud"));
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed initiating direct Google Drive upload", e);
      Toast.makeText(
              activity, "Could not open Google Drive: " + e.getMessage(), Toast.LENGTH_SHORT)
          .show();
    }
  }

  private void showRestoreBackupOptionsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String defaultDeviceFile = SelfControlManager.getDefaultDeviceBackupFilename();
    String[] options = {
      "☁️ Direct Upload to Google Drive (Account & Folder Picker)…",
      "📂 Import Configuration File (.json from Google Drive / Storage)…",
      "📤 Export / Save File (" + defaultDeviceFile + ")…",
      "📋 Manual JSON Paste / Text Import…",
      "🔍 View / Copy Current JSON Config"
    };

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_restore_title)
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                uploadBackupDirectlyToGoogleDrive();
              } else if (which == 1) {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                startActivityForResult(intent, REQUEST_CODE_RESTORE_GDRIVE_BACKUP);
              } else if (which == 2) {
                showBackupFilenamePrompt(defaultDeviceFile, REQUEST_CODE_EXPORT_STANDALONE_BACKUP);
              } else if (which == 3) {
                showManualJsonPasteDialog();
              } else if (which == 4) {
                showCurrentJsonConfigDialog();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showManualJsonPasteDialog() {
    Activity activity = getActivity();
    final EditText input = new EditText(activity);
    input.setHint("Paste self_control_backup.json content here…");
    input.setTextSize(12);

    new AlertDialog.Builder(activity)
        .setTitle("Paste Configuration JSON")
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> handleRestoredBackupJson(input.getText().toString().trim()))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showCurrentJsonConfigDialog() {
    Activity activity = getActivity();
    final EditText input = new EditText(activity);
    input.setText(SelfControlManager.exportConfigToJson(activity));
    input.setTextSize(11);
    input.setTextIsSelectable(true);

    new AlertDialog.Builder(activity)
        .setTitle("Current Self Control Configuration")
        .setView(input)
        .setPositiveButton(android.R.string.ok, null)
        .show();
  }

  private void handleRestoredBackupJson(String json) {
    Activity activity = getActivity();
    if (activity == null || TextUtils.isEmpty(json)) {
      return;
    }
    int delayMin = SelfControlManager.getDelayMinutes(activity);
    if (delayMin == 0) {
      if (SelfControlManager.applyImportedConfigJsonDirect(activity, json)) {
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
          json,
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
    try {
      activity.getContentResolver().takePersistableUriPermission(uri, takeFlags);
    } catch (SecurityException ignored) {
    }

    if (requestCode == REQUEST_CODE_LINK_GDRIVE_BACKUP) {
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
    } else if (requestCode == REQUEST_CODE_RESTORE_GDRIVE_BACKUP) {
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
              SelfControlManager.queuePendingChange(
                  activity, actionType, targetKey, targetValue, displayTitle);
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
    new AlertDialog.Builder(activity)
        .setTitle(titleRes)
        .setMessage(messageRes)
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
    String authLabel;
    if (Util.isDeviceOwner(activity)) {
      authLabel = "✅ Authority Mode: Device Owner (DO — Full Control)";
    } else if (Util.isProfileOwner(activity)) {
      authLabel = "⚠️ Authority Mode: Profile Owner (Work Profile Only)";
    } else if (mDpm != null && mDpm.isAdminActive(mAdminComponent)) {
      authLabel = "⚠️ Authority Mode: Device Admin (Basic Admin)";
    } else {
      authLabel = "⚠️ Authority Mode: Unmanaged (Tap for ADB setup)";
    }

    boolean hasUsage = SelfControlManager.hasUsageStatsPermission(activity);
    boolean hasSecure = SelfControlManager.hasWriteSecureSettingsPermission(activity);
    boolean hasBattery = SelfControlManager.isIgnoringBatteryOptimizations(activity);

    String[] options = {
      authLabel,
      (hasUsage ? "✅ " : "⚠️ ")
          + "Usage Access Permission ("
          + (hasUsage ? "Granted & Protected" : "Missing — Tap to Grant")
          + ")",
      (hasSecure ? "✅ " : "⚡ ")
          + "Secure Settings ADB Authority ("
          + (hasSecure ? "Granted — Silent Recovery Active" : "Tap for 1-line ADB Command")
          + ")",
      (hasBattery ? "✅ " : "⚠️ ")
          + "Unrestricted Battery Shield ("
          + (hasBattery ? "Exempt from Doze" : "Tap to Exempt from Doze")
          + ")"
    };

    new AlertDialog.Builder(activity)
        .setTitle("System Permissions & Authority Health")
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                showManagementPrivilegesInfoDialog();
              } else if (which == 1) {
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
              } else if (which == 2) {
                showWriteSecureSettingsDialog();
              } else if (which == 3) {
                requestBatteryOptimizationExemption();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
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

    String[] options = {
      "☁️ Direct Upload to Google Drive (Account & Folder Picker)…",
      isLinked
          ? ("💾 Save / Update Linked Auto-Backup Now (" + linkedName + ")")
          : ("🔗 Link Auto-Backup File to Cloud SAF (" + defaultDeviceFile + ")…"),
      "📂 Import Configuration File (.json from Google Drive / Storage)…",
      "📤 Export / Save Standalone Backup File (" + defaultDeviceFile + ")…",
      "📋 Manual JSON Paste / Text Import…",
      "🔍 View / Copy Current JSON Config",
      isLinked
          ? "❌ Unlink Current Auto-Backup File"
          : "💡 Why Device-Named Backups & Cloud Picker Info"
    };

    new AlertDialog.Builder(activity)
        .setTitle("Backup, Export & Import Configuration")
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                uploadBackupDirectlyToGoogleDrive();
              } else if (which == 1) {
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
              } else if (which == 2) {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                startActivityForResult(intent, REQUEST_CODE_RESTORE_GDRIVE_BACKUP);
              } else if (which == 3) {
                showBackupFilenamePrompt(defaultDeviceFile, REQUEST_CODE_EXPORT_STANDALONE_BACKUP);
              } else if (which == 4) {
                showManualJsonPasteDialog();
              } else if (which == 5) {
                showCurrentJsonConfigDialog();
              } else if (which == 6) {
                if (isLinked) {
                  SelfControlManager.setLinkedGoogleDriveBackupUri(activity, null, false);
                  Toast.makeText(activity, "Auto-Backup file unlinked", Toast.LENGTH_SHORT).show();
                  refreshUi();
                } else {
                  showInfoDialog(
                      R.string.self_control_gdrive_link_title,
                      R.string.self_control_gdrive_link_info);
                }
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showGitHubUpdatesHubDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String slug = GitHubUpdateManager.getRepoSlug(activity);
    boolean autoCheck = GitHubUpdateManager.isAutoCheckEnabled(activity);
    String ver =
        "v"
            + GitHubUpdateManager.getCurrentVersionName(activity)
            + " (Build "
            + GitHubUpdateManager.getCurrentVersionCode(activity)
            + ")";

    String[] options = {
      "🚀 Check for Updates Now (Installed: " + ver + ")",
      "🌐 GitHub Repository Source ("
          + (TextUtils.isEmpty(slug) ? "Not configured — Tap to set" : slug)
          + ")",
      (autoCheck ? "☑ " : "☐ ") + "Automatic Background Update Checks"
    };

    new AlertDialog.Builder(activity)
        .setTitle("App Updates & GitHub Releases")
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                checkGithubUpdateNow();
              } else if (which == 1) {
                showConfigureRepoDialog();
              } else if (which == 2) {
                GitHubUpdateManager.setAutoCheckEnabledDirect(activity, !autoCheck);
                Toast.makeText(
                        activity,
                        !autoCheck
                            ? "Automatic update checks enabled"
                            : "Automatic update checks disabled",
                        Toast.LENGTH_SHORT)
                    .show();
                refreshUi();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showConfigureRepoDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) return;
    final EditText input = new EditText(activity);
    input.setHint("e.g. anonymous-org/testdpc-selfcontrol");
    input.setText(GitHubUpdateManager.getRepoSlug(activity));
    new AlertDialog.Builder(activity)
        .setTitle("GitHub Repository Source")
        .setMessage(
            "Enter your anonymous GitHub repository in the format 'owner/repo' (or paste the GitHub repository URL):\n\n"
                + "TestDPC will query the latest releases from this repository and can install updates silently in the background.")
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              String slug = input.getText().toString().trim();
              GitHubUpdateManager.setRepoSlugDirect(activity, slug);
              Toast.makeText(activity, "GitHub repository updated.", Toast.LENGTH_SHORT).show();
              refreshUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void checkGithubUpdateNow() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) return;
    String slug = GitHubUpdateManager.getRepoSlug(activity);
    if (TextUtils.isEmpty(slug)) {
      showConfigureRepoDialog();
      return;
    }

    final android.app.ProgressDialog progress = new android.app.ProgressDialog(activity);
    progress.setMessage("Checking GitHub for latest release…");
    progress.setCancelable(false);
    progress.show();

    GitHubUpdateManager.checkForUpdate(
        activity,
        new GitHubUpdateManager.CheckCallback() {
          @Override
          public void onSuccess(GitHubUpdateManager.ReleaseInfo release) {
            if (activity.isFinishing()) return;
            progress.dismiss();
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
                      "A new production release is available on GitHub!\n\n"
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
                      "You are already running the latest version of TestDPC.\n\n"
                          + "• Installed Version: v"
                          + GitHubUpdateManager.getCurrentVersionName(activity)
                          + "\n"
                          + "• Latest GitHub Release: "
                          + release.tagName)
                  .setPositiveButton(android.R.string.ok, null)
                  .show();
            }
          }

          @Override
          public void onError(String error) {
            if (activity.isFinishing()) return;
            progress.dismiss();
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
    final android.app.ProgressDialog downloadProgress = new android.app.ProgressDialog(activity);
    downloadProgress.setTitle("Downloading Update");
    downloadProgress.setMessage("Connecting to GitHub CDN…");
    downloadProgress.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);
    downloadProgress.setMax(100);
    downloadProgress.setCancelable(false);
    downloadProgress.show();

    GitHubUpdateManager.downloadUpdate(
        activity,
        release.downloadUrl,
        new GitHubUpdateManager.DownloadCallback() {
          @Override
          public void onProgress(int percent, long downloadedBytes, long totalBytes) {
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
            downloadProgress.setMessage("Applying silent update via Device Owner…");
            GitHubUpdateManager.installUpdateSilently(
                activity,
                downloadedApk,
                new GitHubUpdateManager.InstallCallback() {
                  @Override
                  public void onSuccess() {
                    downloadProgress.dismiss();
                    Toast.makeText(
                            activity,
                            "Update committed! The app will reload momentarily.",
                            Toast.LENGTH_LONG)
                        .show();
                  }

                  @Override
                  public void onError(String error) {
                    downloadProgress.dismiss();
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
            downloadProgress.dismiss();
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
