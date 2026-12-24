/*
 * Copyright (C) 2015 The Android Open Source Project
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

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.Toast;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.BaseSearchablePolicyPreferenceFragment;
import com.afwsamples.testdpc.common.Util;
import com.afwsamples.testdpc.policy.selfcontrol.alerts.AccountabilityAlertManager;
import com.afwsamples.testdpc.policy.selfcontrol.nfc.NfcTagLockManager;
import com.afwsamples.testdpc.policy.selfcontrol.nfc.NfcTagLockManager.RegisteredNfcTag;
import com.afwsamples.testdpc.policy.selfcontrol.nfc.NfcTagScannerDialog;
import com.afwsamples.testdpc.policy.selfcontrol.panic.PanicLockManager;
import com.afwsamples.testdpc.policy.selfcontrol.quota.AppQuotaManager;
import com.afwsamples.testdpc.policy.selfcontrol.quota.AppQuotaManager.AppQuotaGroup;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Dedicated Focus Sessions &amp; Live Interventions cockpit.
 * Consolidates Immediate Device Lockdown and Timed Deep-Focus Kiosk Sessions
 * into a single high-impact dashboard with smart auto-detection of distraction vs. essential apps.
 */
public class SelfControlFocusFragment extends BaseSearchablePolicyPreferenceFragment {

  public static final String FRAGMENT_TAG = "SelfControlFocusFragment";

  private static final int[] PRESET_KIOSK_MINUTES = {15, 30, 60, 120, 240};

  private final Handler mUiHandler = new Handler(Looper.getMainLooper());
  private final Runnable mCountdownRunnable =
      new Runnable() {
        @Override
        public void run() {
          if (isAdded() && getActivity() != null) {
            refreshCountdownTimers();
            mUiHandler.postDelayed(this, 1000L);
          }
        }
      };

  private PreferenceCategory mPanicCategory;
  private SelfControlFragment.InfoPreference mPanicSessionPref;
  private SelfControlFragment.InfoPreference mConfigPanicAppsPref;

  private PreferenceCategory mKioskCategory;
  private SelfControlFragment.InfoPreference mKioskSessionPref;
  private SelfControlFragment.InfoPreference mConfigKioskAppsPref;

  private Preference mPendingBannerPreference;
  private SelfControlFragment.InfoPreference mNamedSchedulesPreference;
  private SelfControlFragment.InfoPreference mDailyQuotasPreference;

  @Override
  public boolean isAvailable(Context context) {
    return true;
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
          SelfControlFragment.showPendingChangesListDialog(getActivity(), this::refreshAllUi);
          return true;
        });
    screen.addPreference(mPendingBannerPreference);

    // 1. Timed App Blocklist Session (Block Selected Distractions)
    mPanicCategory = new PreferenceCategory(prefContext);
    mPanicCategory.setKey("panic_category");
    mPanicCategory.setTitle("🚫 Timed App Blocklist (Panic Lock)");
    screen.addPreference(mPanicCategory);

    mPanicSessionPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Timed App Blocklist Session vs. Kiosk Mode",
                    "• Timed App Blocklist Session (Blocklist Mode): Keeps your regular home screen, notifications, and phone working normally, while temporarily suspending the specific distraction apps you select (social media, games, browsers).\n\n"
                        + "• Strict Kiosk Pinning Mode (Allowlist Mode below): Locks the entire screen into a minimal window where ONLY the 3–5 essential tools you whitelist can open, and blocks the notification shade.\n\n"
                        + "Most users prefer Timed App Blocklist for everyday study/work blocks, and Strict Kiosk Mode for exam prep or sleep lockdown."));
    mPanicSessionPref.setKey("panic_session_pref");
    mPanicSessionPref.setIcon(android.R.drawable.ic_lock_power_off);
    mPanicSessionPref.setOnPreferenceClickListener(
        pref -> {
          showPanicLockDialog();
          return true;
        });
    mPanicCategory.addPreference(mPanicSessionPref);

    mConfigPanicAppsPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Distraction Apps to Block (Blocklist)",
                    "Choose which distraction applications and browsers are suspended during a Timed App Blocklist Session.\n\nAll other apps on your phone will continue working normally."));
    mConfigPanicAppsPref.setKey("config_panic_apps_pref");
    mConfigPanicAppsPref.setTitle("Choose Distraction Apps to Block (Blocklist)");
    mConfigPanicAppsPref.setOnPreferenceClickListener(
        pref -> {
          showPanicAppsConfigDialog();
          return true;
        });
    mPanicCategory.addPreference(mConfigPanicAppsPref);

    // 2. Strict Kiosk Pinning Mode (Allow ONLY Selected Apps)
    mKioskCategory = new PreferenceCategory(prefContext);
    mKioskCategory.setKey("kiosk_category");
    mKioskCategory.setTitle("🔒 Strict Kiosk Mode (Allowlist)");
    screen.addPreference(mKioskCategory);

    mKioskSessionPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Strict Kiosk Pinning Mode (Allowlist Mode)",
                    "Uses Android Enterprise Lock-Task hardware pinning:\n\n"
                        + "• Pins the device into a dedicated minimal screen where ONLY the specific essential apps you whitelist below can open.\n"
                        + "• Blocks pulling down the notification shade, status bar, and switching to any other app.\n"
                        + "• Exiting early requires your Accountability Partner Passcode or waiting out the timer."));
    mKioskSessionPref.setKey("kiosk_session_pref");
    mKioskSessionPref.setIcon(android.R.drawable.ic_lock_idle_lock);
    mKioskSessionPref.setOnPreferenceClickListener(
        pref -> {
          handleKioskSessionClick();
          return true;
        });
    mKioskCategory.addPreference(mKioskSessionPref);

    mConfigKioskAppsPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Essential Apps Allowed in Kiosk Mode (Allowlist)",
                    "Select the ONLY apps permitted to open during Strict Kiosk Pinning Mode (e.g., Phone dialer, Calculator, Notes, Clock).\n\nEvery other app on the phone will be unreachable until the Kiosk timer ends."));
    mConfigKioskAppsPref.setKey("config_kiosk_apps_pref");
    mConfigKioskAppsPref.setTitle("Choose ONLY Apps Allowed in Kiosk (Allowlist)");
    mConfigKioskAppsPref.setOnPreferenceClickListener(
        pref -> {
          showKioskAppsConfigDialog();
          return true;
        });
    mKioskCategory.addPreference(mConfigKioskAppsPref);

    // 3. Automated Focus Schedules (Time-of-Day Windows)
    PreferenceCategory schedulesCategory = new PreferenceCategory(prefContext);
    schedulesCategory.setKey("schedules_only_category");
    schedulesCategory.setTitle("📅 Recurring Focus Schedules");
    screen.addPreference(schedulesCategory);

    mNamedSchedulesPreference =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    getString(R.string.self_control_named_schedules_title),
                    getString(R.string.self_control_named_schedules_info)));
    mNamedSchedulesPreference.setTitle("Recurring Time Windows (Bedtime, Work, Study Hours)");
    mNamedSchedulesPreference.setKey("named_schedules");
    mNamedSchedulesPreference.setOnPreferenceClickListener(
        pref -> {
          showNamedSchedulesManagerDialog();
          return true;
        });
    schedulesCategory.addPreference(mNamedSchedulesPreference);

    // 4. Daily Screen-Time Quotas (Max Minutes/Day)
    PreferenceCategory quotasCategory = new PreferenceCategory(prefContext);
    quotasCategory.setKey("quotas_only_category");
    quotasCategory.setTitle("⏳ Daily App & Group Quotas");
    screen.addPreference(quotasCategory);

    mDailyQuotasPreference =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    getString(R.string.self_control_daily_quotas_title),
                    getString(R.string.self_control_daily_quotas_info)));
    mDailyQuotasPreference.setTitle("Daily App & Group Quotas (Auto-Suspend Until Midnight)");
    mDailyQuotasPreference.setKey("daily_quotas");
    mDailyQuotasPreference.setOnPreferenceClickListener(
        pref -> {
          showDailyQuotasManagerDialog();
          return true;
        });
    quotasCategory.addPreference(mDailyQuotasPreference);

    refreshAllUi();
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

  @Override
  public void onResume() {
    super.onResume();
    refreshAllUi();
    mUiHandler.post(mCountdownRunnable);
  }

  @Override
  public void onPause() {
    super.onPause();
    mUiHandler.removeCallbacks(mCountdownRunnable);
  }

  private void refreshAllUi() {
    Context context = getActivity();
    if (context == null) {
      return;
    }

    refreshCountdownTimers();

    // Target counts
    Set<String> panicTargets = SelfControlManager.getPanicLockPackages(context);
    mConfigPanicAppsPref.setSummary(
        panicTargets.size()
            + " distraction apps on Blocklist (suspended during session; all other apps work).");

    Set<String> kioskTargets = SelfControlManager.getKioskAllowedPackages(context);
    mConfigKioskAppsPref.setSummary(
        kioskTargets.size()
            + " essential apps on Allowlist (ONLY these apps can open during Kiosk pinning).");

    if (mNamedSchedulesPreference != null) {
      List<SelfControlManager.NamedSchedule> namedSchedules =
          SelfControlManager.getNamedSchedules(context);
      int activeCount = 0;
      for (SelfControlManager.NamedSchedule ns : namedSchedules) {
        if (ns.isCurrentlyActiveNow()) {
          activeCount++;
        }
      }
      if (namedSchedules.isEmpty()) {
        mNamedSchedulesPreference.setSummary(R.string.self_control_named_schedules_summary);
      } else {
        mNamedSchedulesPreference.setSummary(
            namedSchedules.size()
                + " routine(s) configured"
                + (activeCount > 0 ? " (" + activeCount + " active right now!)" : ""));
      }
    }

    if (mDailyQuotasPreference != null) {
      List<AppQuotaGroup> groups = AppQuotaManager.getQuotaGroups(context);
      if (groups.isEmpty()) {
        mDailyQuotasPreference.setSummary(R.string.self_control_daily_quotas_summary);
      } else {
        Set<String> coveredApps = new HashSet<>();
        for (AppQuotaGroup g : groups) {
          coveredApps.addAll(g.packages);
        }
        String countText =
            groups.size() == 1 && coveredApps.size() == 1
                ? "1 app quota limit configured"
                : groups.size()
                    + " quota group(s) covering "
                    + coveredApps.size()
                    + " app(s)";
        boolean hasUsage = SelfControlManager.hasUsageStatsPermission(context);
        if (!hasUsage) {
          mDailyQuotasPreference.setSummary(
              "⚠️ " + countText + " — Usage Access MISSING (Tap to grant)");
        } else {
          mDailyQuotasPreference.setSummary(countText);
        }
      }
    }

    SelfControlManager.triggerAutoBackupSync(context);
  }

  private void refreshCountdownTimers() {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    long now = System.currentTimeMillis();
    SelfControlFragment.updatePendingBannerPreference(context, mPendingBannerPreference);

    // 1. Panic Lock Status
    long panicEnd = SelfControlManager.getPanicLockEndMillis(context);
    if (panicEnd > now) {
      String remaining = SelfControlManager.formatDuration(panicEnd - now);
      mPanicSessionPref.setTitle("🚫 Timed App Blocklist ACTIVE (" + remaining + " left)");
      mPanicSessionPref.setSummary(
          "Selected distraction apps are suspended. Tap to extend session or request early unlock.");
    } else {
      mPanicSessionPref.setTitle("Start Timed App Blocklist Session…");
      mPanicSessionPref.setSummary(
          "Blocklist Mode: Suspends your selected distraction apps while keeping the rest of your phone working normally.");
    }

    // 2. Kiosk Status
    long kioskEnd = SelfControlManager.getKioskEndMillis(context);
    if (kioskEnd > now) {
      String remaining = SelfControlManager.formatDuration(kioskEnd - now);
      mKioskSessionPref.setTitle("🔒 Strict Kiosk Pinning ACTIVE (" + remaining + " left)");
      mKioskSessionPref.setSummary("Allowlist Kiosk active. Tap to extend or exit early.");
    } else {
      mKioskSessionPref.setTitle("Start Strict Kiosk Pinning Session…");
      mKioskSessionPref.setSummary(
          "Allowlist Mode: Pins the screen so ONLY your whitelisted essential tools can open (blocks notification shade & other apps).");
      Activity activity = getActivity();
      if (activity != null) {
        try {
          android.app.ActivityManager am =
              (android.app.ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
          if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M
              && am != null
              && am.getLockTaskModeState() != android.app.ActivityManager.LOCK_TASK_MODE_NONE) {
            activity.stopLockTask();
            SelfControlManager.clearKioskSession(activity);
          }
        } catch (Exception ignored) {}
      }
    }
  }

  private void handleKioskSessionClick() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (SelfControlManager.isKioskSessionActive(activity)) {
      long remaining = SelfControlManager.getKioskEndMillis(activity) - System.currentTimeMillis();
      String remainingStr = SelfControlManager.formatDuration(remaining);
      List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();

      if (NfcTagLockManager.isKioskNfcUnlockAllowed(activity)
          && !NfcTagLockManager.getRegisteredTags(activity).isEmpty()) {
        items.add(
            new SelfControlDialogUi.ActionItem(
                "🏷️ Tap Physical NFC Tag to Exit Kiosk",
                "Scan your registered physical tag to end Kiosk immediately",
                () ->
                    NfcTagScannerDialog.show(
                        activity,
                        getString(R.string.self_control_nfc_lock_title),
                        getString(R.string.self_control_nfc_tap_prompt),
                        uidSha256 -> {
                          RegisteredNfcTag matched =
                              NfcTagLockManager.tryUnlockKioskWithTag(activity, uidSha256);
                          if (matched != null) {
                            try {
                              activity.stopLockTask();
                            } catch (Exception ignored) {
                            }
                            Toast.makeText(
                                    activity,
                                    "Kiosk unlocked with " + matched.label,
                                    Toast.LENGTH_SHORT)
                                .show();
                            refreshAllUi();
                          } else {
                            Toast.makeText(
                                    activity,
                                    "NFC tag not recognized for this lock",
                                    Toast.LENGTH_LONG)
                                .show();
                          }
                        })));
      }

      items.add(
          new SelfControlDialogUi.ActionItem(
              "Extend Session… (Add More Time)",
              "Add more focus time to the active Kiosk session",
              this::showExtendKioskDialog));
      items.add(
          new SelfControlDialogUi.ActionItem(
              "Exit Deep-Focus Kiosk Early…",
              "Requires Partner Passcode or Cooldown Delay",
              true,
              this::tryStopKioskSession));

      SelfControlDialogUi.showActionMenuDialog(
          activity,
          "Deep-Focus Kiosk ACTIVE (" + remainingStr + " left)",
          "Hardware Lock-Task Kiosk Mode Active",
          "Only permitted essential tools can run until the timer ends.",
          false,
          items,
          "Keep Pinned");
    } else {
      showStartKioskSessionDialog();
    }
  }

  private void showExtendKioskDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    String[] options = {
      "Add 15 minutes",
      "Add 30 minutes",
      "Add 1 hour",
      "Add 2 hours"
    };
    int[] extraMin = {15, 30, 60, 120};
    new AlertDialog.Builder(activity)
        .setTitle("Extend Deep-Focus Kiosk")
        .setItems(
            options,
            (dialog, which) -> {
              SelfControlManager.extendKioskSession(activity, extraMin[which]);
              Toast.makeText(
                      activity,
                      "Kiosk extended by " + options[which],
                      Toast.LENGTH_SHORT)
                  .show();
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void runAutoDetectDistractions() {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    int count;
    if (SelfControlManager.isPanicLockActive(activity)) {
      Set<String> merged = new HashSet<>(SelfControlManager.getPanicLockPackages(activity));
      merged.addAll(SelfControlManager.autoDetectDistractionApps(activity));
      SelfControlManager.setPanicLockPackagesDirect(activity, merged);
      SelfControlManager.reconcilePanicLock(activity);
      count = merged.size();
    } else {
      count = SelfControlManager.autoPopulatePanicLockTargets(activity);
    }
    Toast.makeText(
            activity,
            "⚡ Auto-detected and configured " + count + " distraction apps & browsers!",
            Toast.LENGTH_LONG)
        .show();
    refreshAllUi();
  }

  private void runAutoDetectEssentials() {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    if (SelfControlManager.isKioskSessionActive(activity)) {
      Toast.makeText(
              activity,
              "Allowed Kiosk apps are locked while a Deep-Focus Kiosk session is active.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    int count = SelfControlManager.autoPopulateKioskAllowedApps(activity);
    Toast.makeText(
            activity,
            "⚡ Auto-detected and configured " + count + " essential productivity tools!",
            Toast.LENGTH_LONG)
        .show();
    refreshAllUi();
  }

  // --- Panic Lock Dialogs ---

  private void showPanicLockDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    long now = System.currentTimeMillis();
    long panicEnd = SelfControlManager.getPanicLockEndMillis(activity);
    boolean isActive = panicEnd > now;

    if (isActive) {
      long remainingMillis = panicEnd - now;
      String remaining = SelfControlManager.formatDuration(remainingMillis);
      List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();

      if (NfcTagLockManager.isPanicNfcUnlockAllowed(activity)
          && !NfcTagLockManager.getRegisteredTags(activity).isEmpty()) {
        items.add(
            new SelfControlDialogUi.ActionItem(
                "🏷️ Tap Physical NFC Tag to Unlock",
                "Scan your registered physical tag to unlock immediately",
                () ->
                    NfcTagScannerDialog.show(
                        activity,
                        getString(R.string.self_control_nfc_lock_title),
                        getString(R.string.self_control_nfc_tap_prompt),
                        uidSha256 -> {
                          RegisteredNfcTag matched =
                              NfcTagLockManager.tryUnlockPanicWithTag(activity, uidSha256);
                          if (matched != null) {
                            Toast.makeText(
                                    activity,
                                    "Lockdown unlocked with " + matched.label,
                                    Toast.LENGTH_SHORT)
                                .show();
                            refreshAllUi();
                          } else {
                            Toast.makeText(
                                    activity,
                                    "NFC tag not recognized for this lock",
                                    Toast.LENGTH_LONG)
                                .show();
                          }
                        })));
      }

      items.add(
          new SelfControlDialogUi.ActionItem(
              "Extend Session… (Add More Time)",
              "Add more lockdown time immediately",
              () -> showPanicDurationPicker(true)));
      items.add(
          new SelfControlDialogUi.ActionItem(
              "Request Early Unlock (with Cooldown Delay)…",
              "Shorten remaining time down to your cooldown delay",
              () -> promptEarlyUnlockWithDelay(remainingMillis)));

      if (SelfControlManager.hasPartnerPasscode(activity)) {
        items.add(
            new SelfControlDialogUi.ActionItem(
                "Use Emergency Override Passcode",
                "Enter your Accountability Partner Passcode to unlock now",
                true,
                this::promptPartnerPasscodeToStopPanic));
      }

      SelfControlDialogUi.showActionMenuDialog(
          activity,
          "Active Lockdown Session (" + remaining + " remaining)",
          "Immediate Device Lockdown Active",
          "Target distraction apps and browsers are currently suspended.",
          false,
          items,
          "Keep Locked");
      return;
    }

    showPanicDurationPicker(false);
  }

  private void showPanicDurationPicker(boolean isExtending) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int[] durationsMin = {15, 30, 60, 120, 240, 480, 1440};
    List<String> labelList = new ArrayList<>();
    labelList.add("15 minutes (Express Session)");
    labelList.add("30 minutes");
    labelList.add("1 hour");
    labelList.add("2 hours");
    labelList.add("4 hours");
    labelList.add("8 hours");
    labelList.add("24 hours (Full Day Lockdown)");
    labelList.add("Custom Duration (Minutes, Hours, or Days)…");
    final boolean showNfcOption =
        !isExtending
            && (NfcTagLockManager.isNfcSupported(activity)
                || !NfcTagLockManager.getRegisteredTags(activity).isEmpty());
    if (showNfcOption) {
      labelList.add("🏷️ Physical NFC Tag Lock…");
    }
    String[] labels = labelList.toArray(new String[0]);

    AlertDialog.Builder builder =
        new AlertDialog.Builder(activity)
            .setTitle(
                isExtending
                    ? "Extend Lockdown Session"
                    : getString(R.string.self_control_panic_lock_title))
            .setItems(
                labels,
                (dialog, which) -> {
                  if (showNfcOption && which == labels.length - 1) {
                    showNfcLockMenuDialog();
                  } else if (which == durationsMin.length) {
                    showCustomPanicLockPrompt(isExtending);
                  } else {
                    int mins = durationsMin[which];
                    applyPanicLockDuration(mins, labels[which], isExtending);
                  }
                })
            .setNegativeButton(android.R.string.cancel, null);
    if (!isExtending) {
      int tileMins = PanicLockManager.getQuickTileDurationMinutes(activity);
      builder.setNeutralButton(
          "Quick Tile: " + PanicLockManager.formatCompactMinutes(tileMins),
          (dialog, which) -> showQuickTileDurationPicker());
    }
    builder.show();
  }

  private void showQuickTileDurationPicker() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    int[] tilePresets = {15, 30, 60, 120, 240, 480};
    int currentMins = PanicLockManager.getQuickTileDurationMinutes(activity);
    String[] tileLabels = new String[tilePresets.length];
    int checkedIdx = 2; // default 1h
    for (int i = 0; i < tilePresets.length; i++) {
      tileLabels[i] = PanicLockManager.formatCompactMinutes(tilePresets[i]);
      if (tilePresets[i] == currentMins) {
        checkedIdx = i;
      }
    }
    new AlertDialog.Builder(activity)
        .setTitle("Panic Lock Quick Tile Duration")
        .setSingleChoiceItems(
            tileLabels,
            checkedIdx,
            (dialog, which) -> {
              int chosen = tilePresets[which];
              PanicLockManager.setQuickTileDurationMinutes(activity, chosen);
              Toast.makeText(
                      activity,
                      "Quick Tile will lock for "
                          + PanicLockManager.formatCompactMinutes(chosen),
                      Toast.LENGTH_SHORT)
                  .show();
              dialog.dismiss();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void applyPanicLockDuration(int mins, String label, boolean isExtending) {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    if (isExtending) {
      SelfControlManager.extendPanicLockDirect(activity, mins);
      Toast.makeText(
              activity,
              "Lockdown session extended by " + label + "!",
              Toast.LENGTH_LONG)
          .show();
    } else {
      SelfControlManager.startPanicLockDirect(activity, mins);
      Toast.makeText(
              activity,
              "Immediate Lockdown activated for " + label + "!",
              Toast.LENGTH_LONG)
          .show();
    }
    refreshAllUi();
  }

  private void showCustomPanicLockPrompt(boolean isExtending) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    layout.setPadding(pad, pad, pad, pad);

    final EditText input = new EditText(activity);
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    input.setHint("Enter amount (e.g. 45, 90, or 3)");
    layout.addView(input);

    String[] units = {"Minutes", "Hours", "Days"};
    final Spinner unitSpinner = new Spinner(activity);
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, units);
    unitSpinner.setAdapter(adapter);
    layout.addView(unitSpinner);

    new AlertDialog.Builder(activity)
        .setTitle(isExtending ? "Extend by Custom Duration" : "Custom Lockdown Duration")
        .setMessage(
            "Enter how long to immediately suspend target distraction apps.\nThis cannot be canceled early without waiting out the cooldown timer or entering your Accountability Partner Passcode.")
        .setView(layout)
        .setPositiveButton(
            isExtending ? "Extend Session" : "Start Lockdown",
            (dialog, which) -> {
              String valStr = input.getText().toString().trim();
              if (TextUtils.isEmpty(valStr)) {
                return;
              }
              try {
                int val = Integer.parseInt(valStr);
                if (val <= 0) {
                  return;
                }
                int unitPos = unitSpinner.getSelectedItemPosition();
                int totalMinutes;
                if (unitPos == 1) {
                  totalMinutes = val * 60; // Hours
                } else if (unitPos == 2) {
                  totalMinutes = val * 1440; // Days
                } else {
                  totalMinutes = val; // Minutes
                }
                String formatted =
                    SelfControlManager.formatDuration(
                        TimeUnit.MINUTES.toMillis(totalMinutes));
                applyPanicLockDuration(totalMinutes, formatted, isExtending);
              } catch (NumberFormatException ignored) {
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void promptEarlyUnlockWithDelay(long remainingMillis) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    long delayToApply =
        PanicLockManager.computeEarlyUnlockDelayMillis(
            SelfControlManager.getDelayMillis(activity),
            SelfControlManager.getBaselineFloorMillis(activity));
    String delayFormatted = SelfControlManager.formatDuration(delayToApply);
    String remainingFormatted = SelfControlManager.formatDuration(remainingMillis);

    if (delayToApply >= remainingMillis) {
      new AlertDialog.Builder(activity)
          .setTitle("Cooldown Delay Exceeds Remaining Time")
          .setMessage(
              "Your cooling-off delay is "
                  + delayFormatted
                  + ", but only "
                  + remainingFormatted
                  + " remains in this lockdown session.\n\n"
                  + "The lockdown session will already end on its own in "
                  + remainingFormatted
                  + ", which is faster than waiting out the cooldown delay!")
          .setPositiveButton("OK (Wait Out Session)", null)
          .show();
      return;
    }

    long timeSaved = remainingMillis - delayToApply;
    String timeSavedFormatted = SelfControlManager.formatDuration(timeSaved);
    String unlockAt =
        android.text.format.DateFormat.getTimeFormat(activity)
            .format(new Date(System.currentTimeMillis() + delayToApply));

    new AlertDialog.Builder(activity)
        .setTitle("Request Early Unlock (with Cooldown)")
        .setMessage(
            "Target distraction apps are currently locked for another "
                + remainingFormatted
                + ".\n\n"
                + "By starting your "
                + delayFormatted
                + " cooling-off delay, the lockdown session will end early at "
                + unlockAt
                + " (saving "
                + timeSavedFormatted
                + ").\n\n"
                + "Apps will remain strictly suspended until the "
                + delayFormatted
                + " cooldown delay elapses to ensure security policies remain strictly enforced.")
        .setPositiveButton(
            "Start " + delayFormatted + " Cooldown",
            (dialog, which) -> {
              long newEnd = System.currentTimeMillis() + delayToApply;
              SelfControlManager.setPanicLockEndMillisDirect(activity, newEnd);
              Toast.makeText(
                      activity,
                      "Early unlock scheduled in " + delayFormatted + " (" + unlockAt + ")!",
                      Toast.LENGTH_LONG)
                  .show();
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void promptPartnerPasscodeToStopPanic() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final EditText input = new EditText(activity);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    input.setHint("Enter Emergency Override Passcode");

    new AlertDialog.Builder(activity)
        .setTitle("End Lockdown Early")
        .setMessage("Enter your Emergency Override Passcode to lift the active lockdown session:")
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              if (SelfControlManager.verifyPartnerPasscode(activity, input.getText().toString())) {
                SelfControlManager.clearPanicLockDirect(activity);
                AccountabilityAlertManager.notifyPasscodeUsed(activity, "Stopped Panic Lock early");
                Toast.makeText(activity, "Lockdown session ended early", Toast.LENGTH_SHORT).show();
                refreshAllUi();
              } else {
                Toast.makeText(activity, "Invalid Emergency Passcode", Toast.LENGTH_SHORT).show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showPanicAppsConfigDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    Set<String> current = SelfControlManager.getPanicLockPackages(activity);
    String[] options = {
      "⚡ Auto-Detect Distraction Apps (Recommended)\n   Scans for games, social media, video, and catalog browsers",
      "Manual Checklist Selection… (" + current.size() + " apps currently designated)"
    };
    new AlertDialog.Builder(activity)
        .setTitle("Lockdown Target Apps")
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                runAutoDetectDistractions();
              } else {
                showPanicAppsPickerDialog();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showPanicAppsPickerDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final boolean panicActive = SelfControlManager.isPanicLockActive(activity);
    final Set<String> originalLocked =
        new HashSet<>(SelfControlManager.getPanicLockPackages(activity));
    List<String> allPkgs = SelfControlManager.getLauncherPackageList(activity);
    Set<String> current = new HashSet<>(originalLocked);
    String[] labels = new String[allPkgs.size()];
    boolean[] checked = new boolean[allPkgs.size()];
    for (int i = 0; i < allPkgs.size(); i++) {
      String pkg = allPkgs.get(i);
      labels[i] = SelfControlManager.getAppLabel(activity, pkg) + " (" + pkg + ")";
      checked[i] = current.contains(pkg);
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_panic_apps_title)
        .setMultiChoiceItems(
            labels,
            checked,
            (dialog, which, isChecked) -> {
              String pkg = allPkgs.get(which);
              if (isChecked) {
                current.add(pkg);
              } else if (panicActive && originalLocked.contains(pkg)) {
                checked[which] = true;
                if (dialog instanceof AlertDialog) {
                  ((AlertDialog) dialog).getListView().setItemChecked(which, true);
                }
                Toast.makeText(
                        activity,
                        "Already-locked apps cannot be removed while a lockdown session is active.",
                        Toast.LENGTH_SHORT)
                    .show();
              } else {
                current.remove(pkg);
              }
            })
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              if (panicActive) {
                current.addAll(originalLocked);
              }
              SelfControlManager.setPanicLockPackagesDirect(activity, current);
              if (panicActive) {
                SelfControlManager.reconcilePanicLock(activity);
              }
              Toast.makeText(
                      activity,
                      "Saved " + current.size() + " apps for Immediate Lockdown",
                      Toast.LENGTH_SHORT)
                  .show();
              refreshAllUi();
            })
        .setNeutralButton(
            "⚡ Auto-Detect Distractions",
            (dialog, which) -> {
              Set<String> autoDistractions =
                  new HashSet<>(SelfControlManager.autoDetectDistractionApps(activity));
              if (panicActive) {
                autoDistractions.addAll(originalLocked);
              }
              SelfControlManager.setPanicLockPackagesDirect(activity, autoDistractions);
              if (panicActive) {
                SelfControlManager.reconcilePanicLock(activity);
              }
              Toast.makeText(
                      activity,
                      "Auto-detected and saved "
                          + autoDistractions.size()
                          + " distraction apps & browsers!",
                      Toast.LENGTH_LONG)
                  .show();
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  // --- Kiosk Mode Dialogs ---

  private void showKioskAppsConfigDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (SelfControlManager.isKioskSessionActive(activity)) {
      Toast.makeText(
              activity,
              "Allowed Kiosk apps are locked while a Deep-Focus Kiosk session is active.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    Set<String> current = SelfControlManager.getKioskAllowedPackages(activity);
    String[] options = {
      "⚡ Auto-Detect Essential Tools (Recommended)\n   Includes Phone dialer, SMS, Clock/Alarm, Calculator, Camera, and Maps",
      "Manual Checklist Selection… (" + current.size() + " tools currently permitted)"
    };
    new AlertDialog.Builder(activity)
        .setTitle("Allowed Essential Apps")
        .setItems(
            options,
            (dialog, which) -> {
              if (which == 0) {
                runAutoDetectEssentials();
              } else {
                showKioskAllowedAppsDialog();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showKioskAllowedAppsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (SelfControlManager.isKioskSessionActive(activity)) {
      Toast.makeText(
              activity,
              "Allowed Kiosk apps are locked while a Deep-Focus Kiosk session is active.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    List<String> allPkgs = SelfControlManager.getLauncherPackageList(activity);
    Set<String> allowed = SelfControlManager.getKioskAllowedPackages(activity);
    String[] labels = new String[allPkgs.size()];
    boolean[] checked = new boolean[allPkgs.size()];
    for (int i = 0; i < allPkgs.size(); i++) {
      String pkg = allPkgs.get(i);
      labels[i] = SelfControlManager.getAppLabel(activity, pkg) + " (" + pkg + ")";
      checked[i] = allowed.contains(pkg);
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_kiosk_apps_title)
        .setMultiChoiceItems(
            labels,
            checked,
            (dialog, which, isChecked) -> {
              if (isChecked) {
                allowed.add(allPkgs.get(which));
              } else {
                allowed.remove(allPkgs.get(which));
              }
            })
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              if (SelfControlManager.isKioskSessionActive(activity)) {
                Toast.makeText(
                        activity,
                        "Allowed Kiosk apps are locked while a Deep-Focus Kiosk session is active.",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              SelfControlManager.setKioskAllowedPackages(activity, allowed);
              Toast.makeText(
                      activity,
                      "Saved " + allowed.size() + " allowed Deep-Focus apps",
                      Toast.LENGTH_SHORT)
                  .show();
              refreshAllUi();
            })
        .setNeutralButton(
            "⚡ Auto-Detect Essentials",
            (dialog, which) -> {
              if (SelfControlManager.isKioskSessionActive(activity)) {
                Toast.makeText(
                        activity,
                        "Allowed Kiosk apps are locked while a Deep-Focus Kiosk session is active.",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              Set<String> autoEssentials = SelfControlManager.autoDetectEssentialApps(activity);
              SelfControlManager.setKioskAllowedPackages(activity, autoEssentials);
              Toast.makeText(
                      activity,
                      "Auto-detected and saved " + autoEssentials.size() + " essential tools!",
                      Toast.LENGTH_LONG)
                  .show();
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showStartKioskSessionDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (!Util.isDeviceOwner(activity)) {
      Toast.makeText(
              activity,
              "Strict Kiosk Mode requires Device Owner authority (not supported in Profile Owner or Unmanaged mode).",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    List<String> optList = new ArrayList<>();
    optList.add("15 minutes");
    optList.add("30 minutes");
    optList.add("1 hour");
    optList.add("2 hours");
    optList.add("4 hours");
    final boolean hasNfcTags = !NfcTagLockManager.getRegisteredTags(activity).isEmpty();
    if (hasNfcTags) {
      optList.add("🏷️ Start Kiosk with NFC Tag Exit (4h cap)");
    }
    String[] options = optList.toArray(new String[0]);

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_kiosk_start_title)
        .setItems(
            options,
            (dialog, which) -> {
              if (!Util.isDeviceOwner(activity)) {
                Toast.makeText(
                        activity,
                        "Strict Kiosk Mode requires Device Owner authority.",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              boolean allowNfcExit = hasNfcTags && which == PRESET_KIOSK_MINUTES.length;
              int durationMin = allowNfcExit ? 240 : PRESET_KIOSK_MINUTES[which];
              try {
                SelfControlManager.startTimedKioskSession(activity, durationMin, allowNfcExit);
                activity.startLockTask();
              } catch (SecurityException | IllegalStateException e) {
                SelfControlManager.clearKioskSession(activity);
                Toast.makeText(
                        activity,
                        "Unable to start Kiosk Mode (requires Device Owner Lock-Task permission).",
                        Toast.LENGTH_LONG)
                    .show();
                refreshAllUi();
                return;
              }
              try {
                Intent goHome = new Intent(Intent.ACTION_MAIN);
                goHome.addCategory(Intent.CATEGORY_HOME);
                goHome.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(goHome);
              } catch (Exception ignored) {}
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showNfcLockMenuDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<RegisteredNfcTag> tags = NfcTagLockManager.getRegisteredTags(activity);
    if (tags.isEmpty()) {
      new AlertDialog.Builder(activity)
          .setTitle(R.string.self_control_nfc_lock_title)
          .setMessage(
              "Register any NFC sticker, keycard, or tag (kept on your fridge, desk, or car). "
                  + "Only its SHA-256 hash is stored locally.\n\n"
                  + "Emergency backup: Cooldown Delay or Partner Passcode can still unlock if you lose the tag.")
          .setPositiveButton(
              "Scan & Register Tag",
              (dialog, which) -> promptRegisterNfcTag(true))
          .setNegativeButton(android.R.string.cancel, null)
          .show();
      return;
    }
    String[] items = {
      "🔒 Lock Until Tag Tap (24h cap)",
      "🔒 Lock Until Tag Tap (4h cap)",
      "🏷️ Manage Registered Tags (" + tags.size() + ")"
    };
    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_nfc_lock_title)
        .setItems(
            items,
            (dialog, which) -> {
              if (which == 0) {
                NfcTagLockManager.startNfcPanicLock(activity, 1440);
                Toast.makeText(
                        activity,
                        "Locked! Tap your registered NFC tag to unlock (24h cap).",
                        Toast.LENGTH_LONG)
                    .show();
                refreshAllUi();
              } else if (which == 1) {
                NfcTagLockManager.startNfcPanicLock(activity, 240);
                Toast.makeText(
                        activity,
                        "Locked! Tap your registered NFC tag to unlock (4h cap).",
                        Toast.LENGTH_LONG)
                    .show();
                refreshAllUi();
              } else {
                showManageNfcTagsDialog();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void promptRegisterNfcTag(boolean offerImmediateLock) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (!NfcTagLockManager.canModifyTagsNow(activity)) {
      Toast.makeText(
              activity,
              "Cannot modify NFC tags while an NFC-locked session is active.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    NfcTagScannerDialog.show(
        activity,
        "Register Physical NFC Tag",
        getString(R.string.self_control_nfc_tap_prompt),
        uidSha256 -> {
          final EditText labelInput = new EditText(activity);
          labelInput.setInputType(InputType.TYPE_CLASS_TEXT);
          labelInput.setHint("e.g. Fridge Sticker, Desk Card");
          labelInput.setText("Fridge Sticker");
          new AlertDialog.Builder(activity)
              .setTitle("Name This NFC Tag")
              .setView(labelInput)
              .setPositiveButton(
                  "Save Tag",
                  (d, w) -> {
                    if (!NfcTagLockManager.canModifyTagsNow(activity)) {
                      return;
                    }
                    String lbl = labelInput.getText().toString().trim();
                    List<RegisteredNfcTag> updated =
                        NfcTagLockManager.addOrUpdateTag(
                            NfcTagLockManager.getRegisteredTags(activity),
                            lbl,
                            uidSha256,
                            System.currentTimeMillis());
                    NfcTagLockManager.saveRegisteredTags(activity, updated);
                    Toast.makeText(activity, "NFC tag saved", Toast.LENGTH_SHORT).show();
                    if (offerImmediateLock) {
                      showNfcLockMenuDialog();
                    }
                  })
              .setNegativeButton(android.R.string.cancel, null)
              .show();
        });
  }

  private void showManageNfcTagsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (!NfcTagLockManager.canModifyTagsNow(activity)) {
      Toast.makeText(
              activity,
              "Cannot modify NFC tags while an NFC-locked session is active.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    List<RegisteredNfcTag> tags = NfcTagLockManager.getRegisteredTags(activity);
    String[] items = new String[tags.size() + 1];
    for (int i = 0; i < tags.size(); i++) {
      RegisteredNfcTag t = tags.get(i);
      items[i] = "🏷️ " + t.label + " (Tap to remove)";
    }
    items[tags.size()] = "+ Register Another NFC Tag…";
    new AlertDialog.Builder(activity)
        .setTitle("Registered NFC Tags")
        .setItems(
            items,
            (dialog, which) -> {
              if (!NfcTagLockManager.canModifyTagsNow(activity)) {
                Toast.makeText(
                        activity,
                        "Cannot modify NFC tags while an NFC-locked session is active.",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              if (which == tags.size()) {
                promptRegisterNfcTag(false);
              } else {
                List<RegisteredNfcTag> updated =
                    NfcTagLockManager.removeTagById(tags, tags.get(which).id);
                NfcTagLockManager.saveRegisteredTags(activity, updated);
                Toast.makeText(activity, "NFC tag removed", Toast.LENGTH_SHORT).show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void tryStopKioskSession() {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    if (SelfControlManager.isKioskSessionActive(activity)) {
      long now = System.currentTimeMillis();
      long endMillis = SelfControlManager.getKioskEndMillis(activity);
      long remaining = endMillis - now;
      if (SelfControlManager.hasPartnerPasscode(activity)) {
        final EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint("Partner Passcode");
        new AlertDialog.Builder(activity)
            .setTitle("Exit Deep-Focus Session Early")
            .setMessage("Deep-Focus session is active (" + SelfControlManager.formatDuration(remaining) + " remaining).\nEnter Partner Passcode to exit:")
            .setView(input)
            .setPositiveButton(
                android.R.string.ok,
                (dialog, which) -> {
                  if (SelfControlManager.verifyPartnerPasscode(activity, input.getText().toString())) {
                    SelfControlManager.clearKioskSession(activity);
                    AccountabilityAlertManager.notifyPasscodeUsed(
                        activity, "Exited Kiosk session early");
                    try {
                      activity.stopLockTask();
                    } catch (Exception ignored) {
                    }
                    Toast.makeText(activity, "Deep-Focus session ended", Toast.LENGTH_SHORT).show();
                    refreshAllUi();
                  } else {
                    Toast.makeText(activity, "Invalid Partner Passcode", Toast.LENGTH_SHORT).show();
                  }
                })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
      } else {
        int delayMin =
            Math.max(
                SelfControlManager.getDelayMinutes(activity),
                SelfControlManager.getBaselineFloorMinutes(activity));
        long delayMillis = TimeUnit.MINUTES.toMillis(delayMin);
        if (delayMin > 0 && remaining > delayMillis) {
          long newEnd =
              SelfControlManager.computeKioskEarlyStopEndMillis(now, endMillis, delayMin);
          String delayFormatted = SelfControlManager.formatDuration(delayMillis);
          new AlertDialog.Builder(activity)
              .setTitle("End Deep-Focus Session Early")
              .setMessage(
                  "Deep-Focus session is active ("
                      + SelfControlManager.formatDuration(remaining)
                      + " remaining).\n\n"
                      + "Starting your "
                      + delayFormatted
                      + " cooldown delay will end the session early after "
                      + delayFormatted
                      + " instead of immediately.")
              .setPositiveButton(
                  "Start " + delayFormatted + " Cooldown",
                  (dialog, which) -> {
                    SelfControlManager.setKioskEndMillisDirect(activity, newEnd);
                    Toast.makeText(
                            activity,
                            "Deep-Focus session will end in " + delayFormatted,
                            Toast.LENGTH_LONG)
                        .show();
                    refreshAllUi();
                  })
              .setNegativeButton(android.R.string.cancel, null)
              .show();
        } else if (delayMin > 0) {
          String delayFormatted = SelfControlManager.formatDuration(delayMillis);
          String remainingFormatted = SelfControlManager.formatDuration(remaining);
          new AlertDialog.Builder(activity)
              .setTitle("Cooldown Delay Exceeds Remaining Time")
              .setMessage(
                  "Early Kiosk exit requires a "
                      + delayFormatted
                      + " cooldown delay, and only "
                      + remainingFormatted
                      + " remains in this session.\n\n"
                      + "The Deep-Focus session will end on its own in "
                      + remainingFormatted
                      + ", which is faster than waiting out the early-stop cooldown.")
              .setPositiveButton("OK (Wait Out Session)", null)
              .show();
        } else {
          new AlertDialog.Builder(activity)
              .setTitle("End Deep-Focus Session")
              .setMessage(
                  "Deep-Focus session is active ("
                      + SelfControlManager.formatDuration(remaining)
                      + " remaining).\n\nAre you sure you want to exit Deep-Focus mode?")
              .setPositiveButton(
                  "End Session",
                  (dialog, which) -> {
                    SelfControlManager.clearKioskSession(activity);
                    try {
                      activity.stopLockTask();
                    } catch (Exception ignored) {
                    }
                    Toast.makeText(activity, "Deep-Focus session ended", Toast.LENGTH_SHORT).show();
                    refreshAllUi();
                  })
              .setNegativeButton(android.R.string.cancel, null)
              .show();
        }
      }
    } else {
      SelfControlManager.clearKioskSession(activity);
      try {
        activity.stopLockTask();
      } catch (Exception ignored) {
      }
      Toast.makeText(activity, "Kiosk session cleared", Toast.LENGTH_SHORT).show();
      refreshAllUi();
    }
  }

  // --- Scheduled Routines, Daily Quotas & Leases ---

  private void showNamedSchedulesManagerDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<SelfControlManager.NamedSchedule> schedules =
        new ArrayList<>(SelfControlManager.getNamedSchedules(activity));
    String[] items = new String[schedules.size() + 1];
    String[] dayLabels = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
    for (int i = 0; i < schedules.size(); i++) {
      SelfControlManager.NamedSchedule ns = schedules.get(i);
      StringBuilder daysStr = new StringBuilder();
      for (int d = 0; d < 7; d++) {
        if ((ns.daysMask & (1 << d)) != 0) {
          if (daysStr.length() > 0) daysStr.append(",");
          daysStr.append(dayLabels[d]);
        }
      }
      items[i] =
          String.format(
              Locale.US,
              "%s%s (%02d:%02d–%02d:%02d, %s, %d apps)",
              ns.enabled ? "🟢 " : "⚪ ",
              ns.name,
              ns.startMin / 60,
              ns.startMin % 60,
              ns.endMin / 60,
              ns.endMin % 60,
              daysStr.toString(),
              ns.packages.size());
    }
    items[schedules.size()] = "+ Add New Schedule Profile (Work, Study, Sleep, Weekend…)";

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_named_schedules_title)
        .setItems(
            items,
            (dialog, which) -> {
              if (which == schedules.size()) {
                showCreateNamedScheduleDialog(schedules);
              } else {
                final int index = which;
                SelfControlManager.NamedSchedule target = schedules.get(index);
                String[] actions = {
                  target.enabled ? "⏸️ Disable Schedule" : "▶️ Enable Schedule",
                  "🎯 Edit Target Apps (" + target.packages.size() + " apps)",
                  "🗑️ Remove Schedule Profile"
                };
                new AlertDialog.Builder(activity)
                    .setTitle(target.name)
                    .setItems(
                        actions,
                        (d2, actionIdx) -> {
                          if (actionIdx == 0) {
                            boolean newEnabled = !target.enabled;
                            SelfControlManager.NamedSchedule updated =
                                new SelfControlManager.NamedSchedule(
                                    target.id,
                                    target.name,
                                    target.startMin,
                                    target.endMin,
                                    target.daysMask,
                                    target.packages,
                                    newEnabled);
                            schedules.set(index, updated);
                            requestUpdateNamedSchedules(schedules, newEnabled);
                          } else if (actionIdx == 1) {
                            showEditNamedScheduleAppsDialog(schedules, index);
                          } else if (actionIdx == 2) {
                            new AlertDialog.Builder(activity)
                                .setTitle("Remove " + target.name)
                                .setMessage("Are you sure you want to remove this schedule profile?")
                                .setPositiveButton(
                                    "Remove Profile",
                                    (d3, w3) -> {
                                      schedules.remove(index);
                                      requestUpdateNamedSchedules(schedules, false);
                                    })
                                .setNegativeButton(android.R.string.cancel, null)
                                .show();
                          }
                        })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showEditNamedScheduleAppsDialog(
      List<SelfControlManager.NamedSchedule> schedules, int index) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlManager.NamedSchedule target = schedules.get(index);
    List<String> allPkgs = SelfControlManager.getLauncherPackageList(activity);
    Set<String> chosen = new HashSet<>(target.packages);
    String[] labels = new String[allPkgs.size()];
    boolean[] checked = new boolean[allPkgs.size()];
    for (int i = 0; i < allPkgs.size(); i++) {
      String pkg = allPkgs.get(i);
      labels[i] = SelfControlManager.getAppLabel(activity, pkg) + " (" + pkg + ")";
      checked[i] = chosen.contains(pkg);
    }

    new AlertDialog.Builder(activity)
        .setTitle("Edit Apps: " + target.name)
        .setMultiChoiceItems(
            labels,
            checked,
            (dialog, which, isChecked) -> {
              if (isChecked) {
                chosen.add(allPkgs.get(which));
              } else {
                chosen.remove(allPkgs.get(which));
              }
            })
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> applyNamedSchedulePackageUpdate(schedules, index, chosen))
        .setNeutralButton(
            "⚡ Auto-Detect Distractions",
            (dialog, which) -> {
              Set<String> autoDistractions = SelfControlManager.autoDetectDistractionApps(activity);
              applyNamedSchedulePackageUpdate(schedules, index, autoDistractions);
              Toast.makeText(
                      activity,
                      "Target apps updated to " + autoDistractions.size() + " detected distractions",
                      Toast.LENGTH_SHORT)
                  .show();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void applyNamedSchedulePackageUpdate(
      List<SelfControlManager.NamedSchedule> schedules, int index, Set<String> newPackages) {
    SelfControlManager.NamedSchedule target = schedules.get(index);
    boolean isTightening = SelfControlManager.isSetTightening(target.packages, newPackages);
    schedules.set(
        index,
        new SelfControlManager.NamedSchedule(
            target.id,
            target.name,
            target.startMin,
            target.endMin,
            target.daysMask,
            newPackages,
            target.enabled));
    requestUpdateNamedSchedules(schedules, isTightening);
  }

  private void showCreateNamedScheduleDialog(
      List<SelfControlManager.NamedSchedule> existingSchedules) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
    layout.setPadding(pad, pad, pad, pad);

    final EditText nameInput = new EditText(activity);
    nameInput.setHint("Profile Name (e.g. Deep Work, Bedtime)");
    layout.addView(nameInput);

    final EditText hoursInput = new EditText(activity);
    hoursInput.setHint("Hours in 24h HH:MM-HH:MM (e.g. 09:00-17:00 or 22:30-06:30)");
    hoursInput.setText("22:30-06:30");
    layout.addView(hoursInput);

    final String[] presetDays = {
      "Every Day (Sun–Sat)",
      "Weekdays Only (Mon–Fri)",
      "Weekends Only (Sat–Sun)",
      "Fri + Sat Nights"
    };
    final int[] presetMasks = {0x7F, 0x3E, 0x41, 0x60};
    final int[] selectedMaskIdx = {0};

    new AlertDialog.Builder(activity)
        .setTitle("Step 1/2: Name & Hours")
        .setView(layout)
        .setSingleChoiceItems(
            presetDays,
            0,
            (d, which) -> selectedMaskIdx[0] = which)
        .setPositiveButton(
            "Next: Pick Apps",
            (dialog, which) -> {
              String name = nameInput.getText().toString().trim();
              if (name.isEmpty()) name = "Custom Schedule";
              String rawHours = hoursInput.getText().toString().trim();
              int[] range = SelfControlManager.NamedSchedule.parseHoursRange(rawHours);
              if (range == null) {
                Toast.makeText(
                        activity,
                        "Invalid time range. Use 24h HH:MM-HH:MM (e.g. 09:00-17:00).",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              showNamedScheduleAppPicker(
                  existingSchedules, name, range[0], range[1], presetMasks[selectedMaskIdx[0]]);
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showNamedScheduleAppPicker(
      List<SelfControlManager.NamedSchedule> existingSchedules,
      String name,
      int startM,
      int endM,
      int daysMask) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<String> allPkgs = SelfControlManager.getLauncherPackageList(activity);
    Set<String> chosen = new HashSet<>();
    String[] labels = new String[allPkgs.size()];
    boolean[] checked = new boolean[allPkgs.size()];
    for (int i = 0; i < allPkgs.size(); i++) {
      String pkg = allPkgs.get(i);
      labels[i] = SelfControlManager.getAppLabel(activity, pkg) + " (" + pkg + ")";
    }

    new AlertDialog.Builder(activity)
        .setTitle("Step 2/2: Apps for " + name)
        .setMultiChoiceItems(
            labels,
            checked,
            (dialog, which, isChecked) -> {
              if (isChecked) {
                chosen.add(allPkgs.get(which));
              } else {
                chosen.remove(allPkgs.get(which));
              }
            })
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              SelfControlManager.NamedSchedule ns =
                  new SelfControlManager.NamedSchedule(
                      String.valueOf(System.currentTimeMillis()),
                      name,
                      startM,
                      endM,
                      daysMask,
                      chosen,
                      true);
              existingSchedules.add(ns);
              requestUpdateNamedSchedules(existingSchedules, true);
            })
        .setNeutralButton(
            "⚡ Auto-Detect Distractions",
            (dialog, which) -> {
              Set<String> autoDistractions = SelfControlManager.autoDetectDistractionApps(activity);
              SelfControlManager.NamedSchedule ns =
                  new SelfControlManager.NamedSchedule(
                      String.valueOf(System.currentTimeMillis()),
                      name,
                      startM,
                      endM,
                      daysMask,
                      autoDistractions,
                      true);
              existingSchedules.add(ns);
              requestUpdateNamedSchedules(existingSchedules, true);
              Toast.makeText(
                      activity,
                      "Schedule created with " + autoDistractions.size() + " detected distractions",
                      Toast.LENGTH_SHORT)
                  .show();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestUpdateNamedSchedules(
      List<SelfControlManager.NamedSchedule> updated, boolean isTightening) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    String json = SelfControlManager.serializeNamedSchedules(updated);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_NAMED_SCHEDULES, "");

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setNamedSchedulesDirect(context, json);
      Toast.makeText(context, "Schedule profiles updated", Toast.LENGTH_SHORT).show();
      refreshAllUi();
    } else {
      List<SelfControlManager.NamedSchedule> curSchedules =
          SelfControlManager.getNamedSchedules(context);
      Set<String> curDescs = new HashSet<>();
      for (SelfControlManager.NamedSchedule ns : curSchedules) {
        curDescs.add(ns.name);
      }
      Set<String> newDescs = new HashSet<>();
      for (SelfControlManager.NamedSchedule ns : updated) {
        newDescs.add(ns.name);
      }
      String pendingTitle =
          SelfControlManager.buildDescriptivePendingTitle(
              getString(R.string.self_control_pending_named_schedules),
              newDescs.containsAll(curDescs)
                  ? "Update Schedule"
                  : "Modify/Remove Schedule",
              curDescs,
              newDescs,
              null);
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_NAMED_SCHEDULES, "", json, pendingTitle);
    }
  }

  private void showDailyQuotasManagerDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (!SelfControlManager.hasUsageStatsPermission(activity)) {
      new AlertDialog.Builder(activity)
          .setTitle("Grant Usage Access Permission")
          .setMessage(
              "To track how many minutes an app has been used today and automatically suspend it when its daily quota is reached, please enable Usage Access for CoreDPC.")
          .setPositiveButton(
              "Open Usage Access Settings",
              (dialog, which) -> {
                try {
                  startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                } catch (Exception e) {
                  Toast.makeText(activity, "Could not open Usage Access settings", Toast.LENGTH_SHORT)
                      .show();
                }
              })
          .setNeutralButton(
              "Configure Quotas Anyway",
              (dialog, which) -> showDailyQuotasListDialog())
          .setNegativeButton(android.R.string.cancel, null)
          .show();
      return;
    }
    showDailyQuotasListDialog();
  }

  private void showDailyQuotasListDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<AppQuotaGroup> groups = new ArrayList<>(AppQuotaManager.getQuotaGroups(activity));
    Map<String, Long> usageByPkg =
        SelfControlManager.hasUsageStatsPermission(activity)
            ? AppQuotaManager.queryTodayForegroundMillisByPackage(activity)
            : Collections.emptyMap();
    AppQuotaManager.LabelResolver labelResolver = pkg -> SelfControlManager.getAppLabel(activity, pkg);

    String[] items = new String[groups.size() + 1];
    for (int i = 0; i < groups.size(); i++) {
      AppQuotaGroup g = groups.get(i);
      long usedMin =
          AppQuotaManager.millisToWholeMinutes(
              AppQuotaManager.computeGroupUsedMillis(g, usageByPkg));
      String appSuffix = g.packages.size() > 1 ? " (" + g.packages.size() + " apps)" : "";
      String lockSuffix = usedMin >= g.limitMinutes ? " 🔒" : "";
      items[i] =
          g.getDisplayName(labelResolver)
              + appSuffix
              + " — "
              + usedMin
              + " / "
              + g.limitMinutes
              + " min today"
              + lockSuffix;
    }
    items[groups.size()] = "+ Add Daily App or Group Quota…";

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_daily_quotas_title)
        .setItems(
            items,
            (dialog, which) -> {
              if (which == groups.size()) {
                showQuotaGroupEditorDialog(groups, null);
              } else {
                AppQuotaGroup selected = groups.get(which);
                showQuotaGroupActionDialog(groups, selected);
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showQuotaGroupActionDialog(
      List<AppQuotaGroup> existingGroups, AppQuotaGroup selected) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    AppQuotaManager.LabelResolver labelResolver = pkg -> SelfControlManager.getAppLabel(activity, pkg);
    StringBuilder appsSummary = new StringBuilder();
    for (String pkg : selected.packages) {
      if (appsSummary.length() > 0) {
        appsSummary.append(", ");
      }
      appsSummary.append(labelResolver.resolve(pkg));
    }
    new AlertDialog.Builder(activity)
        .setTitle(selected.getDisplayName(labelResolver) + " (" + selected.limitMinutes + "m/day)")
        .setMessage("Included apps: " + appsSummary)
        .setPositiveButton(
            "Edit…",
            (dialog, which) -> showQuotaGroupEditorDialog(existingGroups, selected))
        .setNeutralButton(
            "Remove Quota",
            (dialog, which) -> {
              List<AppQuotaGroup> updated = new ArrayList<>();
              for (AppQuotaGroup g : existingGroups) {
                if (!g.id.equals(selected.id)) {
                  updated.add(g);
                }
              }
              requestUpdateQuotaGroups(existingGroups, updated);
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showQuotaGroupEditorDialog(
      List<AppQuotaGroup> existingGroups, AppQuotaGroup editingGroupOrNull) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<String> allPkgs = new ArrayList<>(SelfControlManager.getLauncherPackageList(activity));
    if (editingGroupOrNull != null) {
      for (String pkg : editingGroupOrNull.packages) {
        if (!allPkgs.contains(pkg)) {
          allPkgs.add(pkg);
        }
      }
    }
    String[] labels = new String[allPkgs.size()];
    boolean[] checked = new boolean[allPkgs.size()];
    for (int i = 0; i < allPkgs.size(); i++) {
      String pkg = allPkgs.get(i);
      labels[i] = SelfControlManager.getAppLabel(activity, pkg);
      if (editingGroupOrNull != null && editingGroupOrNull.packages.contains(pkg)) {
        checked[i] = true;
      }
    }

    new AlertDialog.Builder(activity)
        .setTitle(
            editingGroupOrNull == null
                ? "Select 1+ Apps for Daily Quota"
                : "Edit Apps in Quota Group")
        .setMultiChoiceItems(
            labels,
            checked,
            (dialog, which, isChecked) -> checked[which] = isChecked)
        .setPositiveButton(
            "Next",
            (dialog, which) -> {
              Set<String> selectedPkgs = new HashSet<>();
              for (int i = 0; i < allPkgs.size(); i++) {
                if (checked[i]) {
                  selectedPkgs.add(allPkgs.get(i));
                }
              }
              if (selectedPkgs.isEmpty()) {
                Toast.makeText(activity, "Select at least 1 app", Toast.LENGTH_SHORT).show();
                return;
              }
              showQuotaGroupDetailsDialog(existingGroups, editingGroupOrNull, selectedPkgs);
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showQuotaGroupDetailsDialog(
      List<AppQuotaGroup> existingGroups,
      AppQuotaGroup editingGroupOrNull,
      Set<String> selectedPkgs) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (18 * activity.getResources().getDisplayMetrics().density);
    layout.setPadding(pad, pad, pad, pad);

    final EditText nameInput = new EditText(activity);
    nameInput.setInputType(InputType.TYPE_CLASS_TEXT);
    nameInput.setHint(
        selectedPkgs.size() > 1
            ? "Group name (optional, e.g. Social Media)"
            : "Label (optional)");
    if (editingGroupOrNull != null && !editingGroupOrNull.name.isEmpty()) {
      nameInput.setText(editingGroupOrNull.name);
    }
    layout.addView(nameInput);

    final int[] presetMins = {10, 15, 20, 30, 45, 60, 90, 120};
    final String[] minLabels = {
      "10 minutes / day",
      "15 minutes / day",
      "20 minutes / day",
      "30 minutes / day",
      "45 minutes / day",
      "60 minutes (1 hour) / day",
      "90 minutes / day",
      "120 minutes (2 hours) / day",
      "Custom minutes…"
    };

    final Spinner limitSpinner = new Spinner(activity);
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(activity, android.R.layout.simple_spinner_dropdown_item, minLabels);
    limitSpinner.setAdapter(adapter);
    int defaultSelection = 3; // 30 minutes
    if (editingGroupOrNull != null) {
      boolean matchedPreset = false;
      for (int i = 0; i < presetMins.length; i++) {
        if (presetMins[i] == editingGroupOrNull.limitMinutes) {
          defaultSelection = i;
          matchedPreset = true;
          break;
        }
      }
      if (!matchedPreset) {
        defaultSelection = presetMins.length;
      }
    }
    limitSpinner.setSelection(defaultSelection);
    layout.addView(limitSpinner);

    new AlertDialog.Builder(activity)
        .setTitle(
            selectedPkgs.size() > 1
                ? "Shared Daily Limit (" + selectedPkgs.size() + " apps combined)"
                : "Max Daily Usage for "
                    + SelfControlManager.getAppLabel(activity, selectedPkgs.iterator().next()))
        .setView(layout)
        .setPositiveButton(
            "Save",
            (d2, w2) -> {
              String groupName = nameInput.getText().toString().trim();
              int sel = limitSpinner.getSelectedItemPosition();
              if (sel == presetMins.length) {
                showCustomQuotaMinutesDialog(
                    existingGroups, editingGroupOrNull, selectedPkgs, groupName);
              } else {
                saveQuotaGroupEdit(
                    existingGroups,
                    editingGroupOrNull,
                    selectedPkgs,
                    groupName,
                    presetMins[sel]);
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showCustomQuotaMinutesDialog(
      List<AppQuotaGroup> existingGroups,
      AppQuotaGroup editingGroupOrNull,
      Set<String> selectedPkgs,
      String groupName) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    final EditText input = new EditText(activity);
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    input.setHint("Minutes per day (e.g. 25)");
    if (editingGroupOrNull != null) {
      input.setText(String.valueOf(editingGroupOrNull.limitMinutes));
    }
    new AlertDialog.Builder(activity)
        .setTitle("Custom Daily Limit (Minutes)")
        .setView(input)
        .setPositiveButton(
            "Save",
            (dialog, which) -> {
              String valStr = input.getText().toString().trim();
              try {
                int mins = Integer.parseInt(valStr);
                if (mins <= 0) {
                  Toast.makeText(activity, "Enter at least 1 minute", Toast.LENGTH_SHORT).show();
                  return;
                }
                saveQuotaGroupEdit(
                    existingGroups, editingGroupOrNull, selectedPkgs, groupName, mins);
              } catch (NumberFormatException e) {
                Toast.makeText(activity, "Enter a valid number of minutes", Toast.LENGTH_SHORT)
                    .show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void saveQuotaGroupEdit(
      List<AppQuotaGroup> existingGroups,
      AppQuotaGroup editingGroupOrNull,
      Set<String> selectedPkgs,
      String groupName,
      int limitMinutes) {
    String id =
        editingGroupOrNull != null
            ? editingGroupOrNull.id
            : ("grp_" + System.currentTimeMillis());
    AppQuotaGroup saved = new AppQuotaGroup(id, groupName, selectedPkgs, limitMinutes);
    List<AppQuotaGroup> updated = new ArrayList<>();
    boolean replaced = false;
    for (AppQuotaGroup g : existingGroups) {
      if (editingGroupOrNull != null && g.id.equals(editingGroupOrNull.id)) {
        updated.add(saved);
        replaced = true;
      } else {
        updated.add(g);
      }
    }
    if (!replaced) {
      updated.add(saved);
    }
    requestUpdateQuotaGroups(existingGroups, updated);
  }

  private void requestUpdateQuotaGroups(
      List<AppQuotaGroup> oldGroups, List<AppQuotaGroup> updatedGroups) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    String json = AppQuotaManager.serializeGroups(updatedGroups);
    boolean isTightening = AppQuotaManager.isUpdateStrictlyTighter(oldGroups, updatedGroups);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_DAILY_QUOTAS, "");

    if ((isTightening && instantAllowed) || delayMin == 0) {
      AppQuotaManager.setDailyQuotasDirect(context, json);
      Toast.makeText(context, "Daily app & group quotas updated", Toast.LENGTH_SHORT).show();
      refreshAllUi();
    } else {
      AppQuotaManager.LabelResolver labelResolver = pkg -> SelfControlManager.getAppLabel(context, pkg);
      String inlineSummary =
          AppQuotaManager.formatGroupsDiffInline(oldGroups, updatedGroups, labelResolver);
      String pendingTitle =
          getString(R.string.self_control_pending_daily_quotas)
              + (TextUtils.isEmpty(inlineSummary) ? "" : ": " + inlineSummary);
      confirmAndQueuePendingChange(
          SelfControlManager.ACTION_TYPE_SET_DAILY_QUOTAS, "", json, pendingTitle);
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
                  activity, actionType, actionType, targetKey, targetValue, displayTitle);
              Toast.makeText(
                      activity, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG)
                  .show();
              refreshAllUi();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }
}
