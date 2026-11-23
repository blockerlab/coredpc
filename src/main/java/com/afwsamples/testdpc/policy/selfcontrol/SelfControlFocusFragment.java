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
    mPanicCategory.setTitle("🚫 Timed App Blocklist Session (Block Selected Distractions)");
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
    mKioskCategory.setTitle("🔒 Strict Kiosk Pinning Mode (Allow ONLY Selected Apps)");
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
    schedulesCategory.setTitle("📅 Automated Focus Schedules (Time-of-Day Windows)");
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
    quotasCategory.setTitle("⏳ Daily Screen-Time Quotas (Max Minutes/Day)");
    screen.addPreference(quotasCategory);

    mDailyQuotasPreference =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    getString(R.string.self_control_daily_quotas_title),
                    getString(R.string.self_control_daily_quotas_info)));
    mDailyQuotasPreference.setTitle("Daily App Usage Limits (Auto-Suspend Until Midnight)");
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
      Map<String, Integer> quotas = SelfControlManager.getDailyQuotasMap(context);
      if (quotas.isEmpty()) {
        mDailyQuotasPreference.setSummary(R.string.self_control_daily_quotas_summary);
      } else {
        boolean hasUsage = SelfControlManager.hasUsageStatsPermission(context);
        if (!hasUsage) {
          mDailyQuotasPreference.setSummary(
              "⚠️ " + quotas.size() + " app quota limit(s) — Usage Access MISSING (Tap to grant)");
        } else {
          mDailyQuotasPreference.setSummary(quotas.size() + " app quota limit(s) configured");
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
      List<String> options = new ArrayList<>();
      List<Runnable> actions = new ArrayList<>();

      options.add("Extend Session… (Add More Time)");
      actions.add(this::showExtendKioskDialog);

      options.add("Exit Deep-Focus Kiosk Early…");
      actions.add(this::tryStopKioskSession);

      new AlertDialog.Builder(activity)
          .setTitle("Deep-Focus Kiosk ACTIVE (" + remainingStr + " left)")
          .setMessage(
              "Hardware Lock-Task Kiosk Mode is currently pinning the device.\n\n"
                  + "• Only permitted essential tools can run.\n"
                  + "• Select an action below:")
          .setItems(
              options.toArray(new String[0]),
              (dialog, which) -> {
                if (which >= 0 && which < actions.size()) {
                  actions.get(which).run();
                }
              })
          .setNegativeButton("Keep Pinned", null)
          .show();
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
      List<String> options = new ArrayList<>();
      List<Runnable> actions = new ArrayList<>();

      options.add("Extend Session… (Add More Time)");
      actions.add(() -> showPanicDurationPicker(true));

      options.add("Request Early Unlock (with Cooldown Delay)…");
      actions.add(() -> promptEarlyUnlockWithDelay(remainingMillis));

      if (SelfControlManager.hasPartnerPasscode(activity)) {
        options.add("Use Emergency Override Passcode");
        actions.add(this::promptPartnerPasscodeToStopPanic);
      }

      new AlertDialog.Builder(activity)
          .setTitle("Active Lockdown Session (" + remaining + " remaining)")
          .setMessage(
              "Immediate Device Lockdown is currently ACTIVE.\n\n"
                  + "• Target distraction apps and browsers are currently suspended.\n"
                  + "• Choose an action below:")
          .setItems(
              options.toArray(new String[0]),
              (dialog, which) -> {
                if (which >= 0 && which < actions.size()) {
                  actions.get(which).run();
                }
              })
          .setNegativeButton("Keep Locked", null)
          .show();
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
    String[] labels = {
      "15 minutes (Express Session)",
      "30 minutes",
      "1 hour",
      "2 hours",
      "4 hours",
      "8 hours",
      "24 hours (Full Day Lockdown)",
      "Custom Duration (Minutes, Hours, or Days)…"
    };

    new AlertDialog.Builder(activity)
        .setTitle(
            isExtending
                ? "Extend Lockdown Session"
                : getString(R.string.self_control_panic_lock_title))
        .setItems(
            labels,
            (dialog, which) -> {
              if (which == labels.length - 1) {
                showCustomPanicLockPrompt(isExtending);
              } else {
                int mins = durationsMin[which];
                applyPanicLockDuration(mins, labels[which], isExtending);
              }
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
    long configuredDelayMillis =
        Math.max(
            SelfControlManager.getDelayMillis(activity),
            SelfControlManager.getBaselineFloorMillis(activity));
    long delayToApply = Math.max(TimeUnit.MINUTES.toMillis(15), configuredDelayMillis);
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
    String[] options = {
      "15 minutes",
      "30 minutes",
      "1 hour",
      "2 hours",
      "4 hours"
    };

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
              int durationMin = PRESET_KIOSK_MINUTES[which];
              try {
                SelfControlManager.startTimedKioskSession(activity, durationMin);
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
    Map<String, Integer> quotas =
        new LinkedHashMap<>(SelfControlManager.getDailyQuotasMap(activity));
    List<String> keys = new ArrayList<>(quotas.keySet());
    String[] items = new String[keys.size() + 1];
    for (int i = 0; i < keys.size(); i++) {
      String pkg = keys.get(i);
      items[i] =
          SelfControlManager.getAppLabel(activity, pkg)
              + " — Max "
              + quotas.get(pkg)
              + " min/day (Tap to remove)";
    }
    items[keys.size()] = "+ Add / Update Daily App Time Quota…";

    new AlertDialog.Builder(activity)
        .setTitle(R.string.self_control_daily_quotas_title)
        .setItems(
            items,
            (dialog, which) -> {
              if (which == keys.size()) {
                showAddDailyQuotaAppPicker(quotas);
              } else {
                String pkgToRemove = keys.get(which);
                quotas.remove(pkgToRemove);
                requestUpdateDailyQuotas(quotas, false);
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void showAddDailyQuotaAppPicker(Map<String, Integer> quotas) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    List<String> allPkgs = SelfControlManager.getLauncherPackageList(activity);
    String[] labels = new String[allPkgs.size()];
    for (int i = 0; i < allPkgs.size(); i++) {
      String pkg = allPkgs.get(i);
      Integer cur = quotas.get(pkg);
      labels[i] =
          SelfControlManager.getAppLabel(activity, pkg)
              + (cur != null ? " [Current: " + cur + "m/day]" : "");
    }

    new AlertDialog.Builder(activity)
        .setTitle("Select App for Daily Quota")
        .setItems(
            labels,
            (dialog, which) -> {
              String selectedPkg = allPkgs.get(which);
              int[] presetMins = {10, 15, 20, 30, 45, 60, 90, 120};
              String[] minLabels = {
                "10 minutes / day",
                "15 minutes / day",
                "20 minutes / day",
                "30 minutes / day",
                "45 minutes / day",
                "60 minutes (1 hour) / day",
                "90 minutes / day",
                "120 minutes (2 hours) / day"
              };
              new AlertDialog.Builder(activity)
                  .setTitle("Max Daily Usage for " + SelfControlManager.getAppLabel(activity, selectedPkg))
                  .setItems(
                      minLabels,
                      (d2, w2) -> {
                        int newLim = presetMins[w2];
                        Integer oldLim = quotas.get(selectedPkg);
                        boolean tighter = (oldLim == null || newLim <= oldLim);
                        quotas.put(selectedPkg, newLim);
                        requestUpdateDailyQuotas(quotas, tighter);
                      })
                  .setNegativeButton(android.R.string.cancel, null)
                  .show();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void requestUpdateDailyQuotas(
      Map<String, Integer> updated, boolean isTightening) {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    String json = SelfControlManager.serializeDailyQuotasMap(updated);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            context, SelfControlManager.ACTION_TYPE_SET_DAILY_QUOTAS, "");

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setDailyQuotasDirect(context, json);
      Toast.makeText(context, "Daily screen-time quotas updated", Toast.LENGTH_SHORT).show();
      refreshAllUi();
    } else {
      Map<String, Integer> curQuotas = SelfControlManager.getDailyQuotasMap(context);
      Set<String> changedPkgs = new HashSet<>();
      for (String p : curQuotas.keySet()) {
        if (!updated.containsKey(p) || !curQuotas.get(p).equals(updated.get(p))) {
          changedPkgs.add(p);
        }
      }
      for (String p : updated.keySet()) {
        if (!curQuotas.containsKey(p)) {
          changedPkgs.add(p);
        }
      }
      String pendingTitle =
          SelfControlManager.buildDescriptivePendingTitle(
              getString(R.string.self_control_pending_daily_quotas),
              "Update Daily Quota",
              Collections.emptySet(),
              changedPkgs,
              pkg -> SelfControlManager.getAppLabel(context, pkg));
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
