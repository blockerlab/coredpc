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

  private PreferenceCategory mActiveCategory;
  private SelfControlFragment.InfoPreference mActivePanicPref;
  private SelfControlFragment.InfoPreference mActiveKioskPref;

  private PreferenceCategory mPanicCategory;
  private SelfControlFragment.InfoPreference mStartPanicPref;
  private SelfControlFragment.InfoPreference mConfigPanicAppsPref;
  private SelfControlFragment.InfoPreference mAutoDetectPanicPref;

  private PreferenceCategory mKioskCategory;
  private SelfControlFragment.InfoPreference mStartKioskPref;
  private SelfControlFragment.InfoPreference mConfigKioskAppsPref;
  private SelfControlFragment.InfoPreference mAutoDetectKioskPref;
  private SelfControlFragment.InfoPreference mExitKioskPref;

  private PreferenceCategory mAccountabilityCategory;
  private SelfControlFragment.InfoPreference mCooldownDelayPref;
  private SelfControlFragment.InfoPreference mPartnerPasscodePref;

  private PreferenceCategory mRoutinesCategory;
  private SelfControlFragment.InfoPreference mNamedSchedulesPreference;
  private SelfControlFragment.InfoPreference mDailyQuotasPreference;
  private SelfControlFragment.InfoPreference mLeasePreference;

  private static final int[] PRESET_LEASE_MINUTES = {0, 5, 10, 15, 30, 45, 60, 120, 240, 480};

  @Override
  public boolean isAvailable(Context context) {
    return true;
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    Context prefContext = getPreferenceManager().getContext();
    PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(prefContext);
    setPreferenceScreen(screen);

    // 1. Active Focus Sessions Cockpit
    mActiveCategory = new PreferenceCategory(prefContext);
    mActiveCategory.setKey("active_sessions_category");
    mActiveCategory.setTitle("⚡ Active Focus Sessions");
    screen.addPreference(mActiveCategory);

    mActivePanicPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Immediate Device Lockdown Session",
                    "Provides rapid session-based app suspension:\n\n• Instantly suspends configured target applications (browsers, social media, games, entertainment) at the OS level.\n• Launcher icons are grayed out and cannot be opened.\n• Early exit requires waiting out your cooldown delay or entering your Accountability Partner Passcode.\n\nTap this row to extend the session or request early unlock."));
    mActivePanicPref.setKey("active_panic_pref");
    mActivePanicPref.setIcon(android.R.drawable.ic_lock_power_off);
    mActivePanicPref.setOnPreferenceClickListener(
        pref -> {
          showPanicLockDialog();
          return true;
        });
    mActiveCategory.addPreference(mActivePanicPref);

    mActiveKioskPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Deep-Focus Kiosk Mode",
                    "Provides hardware-level device lockdown using Android Enterprise Lock-Task pinning:\n\n• Locks the device into a dedicated distraction-free environment showing only essential tools.\n• Restricts system navigation, notification shade, and status bar access.\n• Exiting early requires your Accountability Partner Passcode or waiting out the session timer.\n\nTap this row to exit early with your passcode."));
    mActiveKioskPref.setKey("active_kiosk_pref");
    mActiveKioskPref.setIcon(android.R.drawable.ic_lock_idle_lock);
    mActiveKioskPref.setOnPreferenceClickListener(
        pref -> {
          tryStopKioskSession();
          return true;
        });
    mActiveCategory.addPreference(mActiveKioskPref);

    // 2. Immediate Device Lockdown
    mPanicCategory = new PreferenceCategory(prefContext);
    mPanicCategory.setKey("panic_category");
    mPanicCategory.setTitle("🛑 Immediate Device Lockdown");
    screen.addPreference(mPanicCategory);

    mStartPanicPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Start Immediate Lockdown",
                    "Immediately suspends all designated distraction applications for your selected focus duration (15m to 24h or custom).\n\nOnce active, target applications cannot be launched until the timer expires or early unlock cooldown finishes."));
    mStartPanicPref.setKey("start_panic_pref");
    mStartPanicPref.setTitle("Start Immediate Lockdown Session…");
    mStartPanicPref.setSummary("Instantly grays out and suspends target distraction apps for a set focus time.");
    mStartPanicPref.setOnPreferenceClickListener(
        pref -> {
          showPanicLockDialog();
          return true;
        });
    mPanicCategory.addPreference(mStartPanicPref);

    mConfigPanicAppsPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Lockdown Target Apps",
                    "Configure which applications and browsers are suspended during an Immediate Device Lockdown session.\n\nUse the Auto-Detect button to automatically select detected games, social media, video, and catalog browsers."));
    mConfigPanicAppsPref.setKey("config_panic_apps_pref");
    mConfigPanicAppsPref.setTitle("Configure Lockdown Target Apps");
    mConfigPanicAppsPref.setOnPreferenceClickListener(
        pref -> {
          showPanicAppsPickerDialog();
          return true;
        });
    mPanicCategory.addPreference(mConfigPanicAppsPref);

    mAutoDetectPanicPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Auto-Detect Distraction Apps",
                    "Automatically scans your installed applications against Android OS categories (Games, Social, Video, News) and all 1,267 curated catalog browsers, populating your lockdown list in one tap."));
    mAutoDetectPanicPref.setKey("autodetect_panic_pref");
    mAutoDetectPanicPref.setTitle("⚡ Auto-Detect & Populate Distraction Apps");
    mAutoDetectPanicPref.setSummary("Scans for games, social media, video, news, and all 1,267+ catalog browsers.");
    mAutoDetectPanicPref.setOnPreferenceClickListener(
        pref -> {
          runAutoDetectDistractions();
          return true;
        });
    mPanicCategory.addPreference(mAutoDetectPanicPref);

    // 3. Timed Deep-Focus Kiosk Sessions
    mKioskCategory = new PreferenceCategory(prefContext);
    mKioskCategory.setKey("kiosk_category");
    mKioskCategory.setTitle("🔒 Timed Deep-Focus Kiosk Mode");
    screen.addPreference(mKioskCategory);

    mStartKioskPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Start Deep-Focus Kiosk",
                    "Engages enterprise hardware lock-task pinning to restrict the device solely to designated essential tools (such as Phone, Calculator, Calendar, and Maps).\n\nAll other applications and settings are completely unreachable."));
    mStartKioskPref.setKey("start_kiosk_pref");
    mStartKioskPref.setTitle("Start Deep-Focus Kiosk Session…");
    mStartKioskPref.setSummary("Locks the device into a distraction-free environment showing only essential tools.");
    mStartKioskPref.setOnPreferenceClickListener(
        pref -> {
          showStartKioskSessionDialog();
          return true;
        });
    mKioskCategory.addPreference(mStartKioskPref);

    mConfigKioskAppsPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Allowed Essential Apps",
                    "Select the specific productivity and utility tools allowed to launch during Deep-Focus Kiosk mode.\n\nUse Auto-Detect Essentials to instantly include basic device utilities."));
    mConfigKioskAppsPref.setKey("config_kiosk_apps_pref");
    mConfigKioskAppsPref.setTitle("Configure Allowed Essential Apps");
    mConfigKioskAppsPref.setOnPreferenceClickListener(
        pref -> {
          showKioskAllowedAppsDialog();
          return true;
        });
    mKioskCategory.addPreference(mConfigKioskAppsPref);

    mAutoDetectKioskPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Auto-Detect Essential Tools",
                    "Scans your device for core system intents: Default Phone Dialer, Default SMS, Clock/Alarm, Calculator, Calendar, Camera, and Maps, and automatically adds them to the kiosk whitelist."));
    mAutoDetectKioskPref.setKey("autodetect_kiosk_pref");
    mAutoDetectKioskPref.setTitle("⚡ Auto-Detect & Populate Essential Tools");
    mAutoDetectKioskPref.setSummary("Scans for default Phone, SMS, Clock/Alarm, Calculator, Calendar, Camera, and Maps.");
    mAutoDetectKioskPref.setOnPreferenceClickListener(
        pref -> {
          runAutoDetectEssentials();
          return true;
        });
    mKioskCategory.addPreference(mAutoDetectKioskPref);

    mExitKioskPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Exit Deep-Focus Kiosk",
                    "Terminates active hardware lock-task kiosk mode.\n\nIf an Accountability Partner Passcode is configured, entering the passcode is required to exit before the session timer expires."));
    mExitKioskPref.setKey("exit_kiosk_pref");
    mExitKioskPref.setTitle("Exit Deep-Focus Kiosk Early");
    mExitKioskPref.setSummary("Requires your Accountability Partner Passcode if active.");
    mExitKioskPref.setOnPreferenceClickListener(
        pref -> {
          tryStopKioskSession();
          return true;
        });
    mKioskCategory.addPreference(mExitKioskPref);

    // 4. Accountability & Early Exit Safety
    mAccountabilityCategory = new PreferenceCategory(prefContext);
    mAccountabilityCategory.setKey("accountability_category");
    mAccountabilityCategory.setTitle("🛡️ Accountability & Early Unlock Protection");
    screen.addPreference(mAccountabilityCategory);

    mCooldownDelayPref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Cooldown Delay Protection",
                    "Sets the mandatory cooling-off waiting period required to exit or shorten an active lockdown session early.\n\nIncreasing this delay can take effect immediately; reducing it requires waiting out your current delay."));
    mCooldownDelayPref.setKey("cooldown_delay_pref");
    mCooldownDelayPref.setTitle("Emergency Cooldown Delay");
    mAccountabilityCategory.addPreference(mCooldownDelayPref);

    mPartnerPasscodePref =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    "Accountability Partner Passcode",
                    "A secondary authorization PIN that can instantly unlock an active lockdown or kiosk session without waiting out the cooldown timer.\n\nShare this passcode with an accountability partner or family member."));
    mPartnerPasscodePref.setKey("partner_passcode_pref");
    mPartnerPasscodePref.setTitle("Accountability Partner Passcode");
    mAccountabilityCategory.addPreference(mPartnerPasscodePref);

    // 5. Scheduled Routines, Daily Quotas & Auto-Relock Leases
    mRoutinesCategory = new PreferenceCategory(prefContext);
    mRoutinesCategory.setKey("routines_category");
    mRoutinesCategory.setTitle("📅 Scheduled Routines & Daily Quotas");
    screen.addPreference(mRoutinesCategory);

    mNamedSchedulesPreference =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    getString(R.string.self_control_named_schedules_title),
                    getString(R.string.self_control_named_schedules_info)));
    mNamedSchedulesPreference.setTitle(R.string.self_control_named_schedules_title);
    mNamedSchedulesPreference.setKey("named_schedules");
    mNamedSchedulesPreference.setOnPreferenceClickListener(
        pref -> {
          showNamedSchedulesManagerDialog();
          return true;
        });
    mRoutinesCategory.addPreference(mNamedSchedulesPreference);

    mDailyQuotasPreference =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    getString(R.string.self_control_daily_quotas_title),
                    getString(R.string.self_control_daily_quotas_info)));
    mDailyQuotasPreference.setTitle(R.string.self_control_daily_quotas_title);
    mDailyQuotasPreference.setKey("daily_quotas");
    mDailyQuotasPreference.setOnPreferenceClickListener(
        pref -> {
          showDailyQuotasManagerDialog();
          return true;
        });
    mRoutinesCategory.addPreference(mDailyQuotasPreference);

    mLeasePreference =
        new SelfControlFragment.InfoPreference(
            prefContext,
            false,
            () ->
                showInfoDialog(
                    getString(R.string.self_control_lease_title),
                    getString(R.string.self_control_lease_info)));
    mLeasePreference.setTitle(R.string.self_control_lease_title);
    mLeasePreference.setKey("lease");
    mLeasePreference.setOnPreferenceClickListener(
        pref -> {
          showLeaseSelectionDialog();
          return true;
        });
    mRoutinesCategory.addPreference(mLeasePreference);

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
    mConfigPanicAppsPref.setSummary(panicTargets.size() + " distraction apps designated for suspension.");

    Set<String> kioskTargets = SelfControlManager.getKioskAllowedPackages(context);
    mConfigKioskAppsPref.setSummary(kioskTargets.size() + " essential tools permitted in Kiosk mode.");

    // Cooldown Delay
    int delayMin = SelfControlManager.getDelayMinutes(context);
    if (delayMin > 0) {
      mCooldownDelayPref.setSummary(
          "Configured: "
              + SelfControlManager.formatDuration(TimeUnit.MINUTES.toMillis(delayMin))
              + " delay required for early unlock.");
    } else {
      mCooldownDelayPref.setSummary("No delay configured in Settings (15m safety cooldown applies).");
    }

    // Partner Passcode
    if (SelfControlManager.hasPartnerPasscode(context)) {
      mPartnerPasscodePref.setSummary("Configured and armed. Partner can unlock instantly anytime.");
    } else {
      mPartnerPasscodePref.setSummary("Not configured. Tap Settings gear at top right to set partner passcode.");
    }

    // Leases & Routines
    if (mLeasePreference != null) {
      int leaseMin = SelfControlManager.getUnlockLeaseMinutes(context);
      mLeasePreference.setSummary(
          leaseMin == 0
              ? getString(R.string.self_control_lease_unlimited)
              : getString(R.string.self_control_lease_minutes_format, leaseMin));
    }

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
        mDailyQuotasPreference.setSummary(quotas.size() + " app quota limit(s) configured");
      }
    }
  }

  private void refreshCountdownTimers() {
    Context context = getActivity();
    if (context == null) {
      return;
    }
    long now = System.currentTimeMillis();

    // 1. Panic Lock Status
    long panicEnd = SelfControlManager.getPanicLockEndMillis(context);
    if (panicEnd > now) {
      String remaining = SelfControlManager.formatDuration(panicEnd - now);
      mActivePanicPref.setTitle("🛑 Immediate Lockdown ACTIVE (" + remaining + " left)");
      mActivePanicPref.setSummary("Distraction apps are suspended. Tap to extend session or request early unlock.");
    } else {
      mActivePanicPref.setTitle("Immediate Lockdown: Inactive");
      mActivePanicPref.setSummary("No active lockdown session. Tap below to start an immediate lockdown session.");
    }

    // 2. Kiosk Status
    long kioskEnd = SelfControlManager.getKioskEndMillis(context);
    if (kioskEnd > now) {
      String remaining = SelfControlManager.formatDuration(kioskEnd - now);
      mActiveKioskPref.setTitle("🔒 Deep Focus Kiosk ACTIVE (" + remaining + " left)");
      mActiveKioskPref.setSummary("Single-purpose kiosk mode active. Tap to exit.");
    } else {
      mActiveKioskPref.setTitle("Deep Focus Kiosk: Inactive");
      mActiveKioskPref.setSummary("Device is in normal launcher mode. Tap below to enter Deep Focus.");
    }
  }

  private void runAutoDetectDistractions() {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    int count = SelfControlManager.autoPopulatePanicLockTargets(activity);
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
        options.add("Partner Passcode Instant Unlock");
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
    long configuredDelayMillis = SelfControlManager.getDelayMillis(activity);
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
    input.setHint("Enter Partner Passcode");

    new AlertDialog.Builder(activity)
        .setTitle("End Lockdown Early")
        .setMessage("Enter your Accountability Partner Passcode to lift the active lockdown session:")
        .setView(input)
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              if (SelfControlManager.verifyPartnerPasscode(activity, input.getText().toString())) {
                SelfControlManager.clearPanicLockDirect(activity);
                Toast.makeText(activity, "Lockdown session ended early", Toast.LENGTH_SHORT).show();
                refreshAllUi();
              } else {
                Toast.makeText(activity, "Invalid Partner Passcode", Toast.LENGTH_SHORT).show();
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
    List<String> allPkgs = SelfControlManager.getLauncherPackageList(activity);
    Set<String> current = new HashSet<>(SelfControlManager.getPanicLockPackages(activity));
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
              if (isChecked) {
                current.add(allPkgs.get(which));
              } else {
                current.remove(allPkgs.get(which));
              }
            })
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              SelfControlManager.setPanicLockPackagesDirect(activity, current);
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
              Set<String> autoDistractions = SelfControlManager.autoDetectDistractionApps(activity);
              SelfControlManager.setPanicLockPackagesDirect(activity, autoDistractions);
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

  private void showKioskAllowedAppsDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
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
              int durationMin = PRESET_KIOSK_MINUTES[which];
              SelfControlManager.startTimedKioskSession(activity, durationMin);
              activity.startLockTask();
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
      long remaining = SelfControlManager.getKioskEndMillis(activity) - System.currentTimeMillis();
      if (SelfControlManager.hasPartnerPasscode(activity)) {
        final EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint("Partner Passcode");
        new AlertDialog.Builder(activity)
            .setTitle("Exit Deep-Focus Session Early")
            .setMessage("Deep Focus session is active (" + SelfControlManager.formatDuration(remaining) + " remaining).\nEnter Partner Passcode to exit:")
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
        Toast.makeText(
                activity,
                "Deep-Focus session is locked for another "
                    + SelfControlManager.formatDuration(remaining)
                    + "!",
                Toast.LENGTH_LONG)
            .show();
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
            (dialog, which) -> {
              boolean isTightening = chosen.size() >= target.packages.size();
              SelfControlManager.NamedSchedule updated =
                  new SelfControlManager.NamedSchedule(
                      target.id,
                      target.name,
                      target.startMin,
                      target.endMin,
                      target.daysMask,
                      chosen,
                      target.enabled);
              schedules.set(index, updated);
              requestUpdateNamedSchedules(schedules, isTightening);
            })
        .setNeutralButton(
            "⚡ Auto-Detect Distractions",
            (dialog, which) -> {
              Set<String> autoDistractions = SelfControlManager.autoDetectDistractionApps(activity);
              SelfControlManager.NamedSchedule updated =
                  new SelfControlManager.NamedSchedule(
                      target.id,
                      target.name,
                      target.startMin,
                      target.endMin,
                      target.daysMask,
                      autoDistractions,
                      target.enabled);
              schedules.set(index, updated);
              requestUpdateNamedSchedules(schedules, true);
              Toast.makeText(
                      activity,
                      "Target apps set to " + autoDistractions.size() + " detected distractions",
                      Toast.LENGTH_SHORT)
                  .show();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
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
              int startM = 22 * 60 + 30;
              int endM = 6 * 60 + 30;
              String rawHours = hoursInput.getText().toString().trim();
              String[] parts = rawHours.split("[-–]");
              if (parts.length == 2) {
                try {
                  String[] sParts = parts[0].trim().split(":");
                  String[] eParts = parts[1].trim().split(":");
                  startM = Integer.parseInt(sParts[0]) * 60 + Integer.parseInt(sParts[1]);
                  endM = Integer.parseInt(eParts[0]) * 60 + Integer.parseInt(eParts[1]);
                } catch (Exception ignored) {
                }
              }
              showNamedScheduleAppPicker(
                  existingSchedules, name, startM, endM, presetMasks[selectedMaskIdx[0]]);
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
    String json = SelfControlManager.serializeNamedSchedules(updated);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin = SelfControlManager.getDelayMinutes(context);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setNamedSchedulesDirect(context, json);
      Toast.makeText(context, "Schedule profiles updated", Toast.LENGTH_SHORT).show();
    } else {
      SelfControlManager.queuePendingChange(
          context,
          SelfControlManager.ACTION_TYPE_SET_NAMED_SCHEDULES,
          SelfControlManager.ACTION_TYPE_SET_NAMED_SCHEDULES,
          "",
          json,
          getString(R.string.self_control_pending_named_schedules));
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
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
              "To track how many minutes an app has been used today and automatically suspend it when its daily quota is reached, please enable Usage Access for TestDPC.")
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
    String json = SelfControlManager.serializeDailyQuotasMap(updated);
    boolean instantAllowed = SelfControlManager.isInstantTighteningAllowed(context);
    int delayMin = SelfControlManager.getDelayMinutes(context);

    if ((isTightening && instantAllowed) || delayMin == 0) {
      SelfControlManager.setDailyQuotasDirect(context, json);
      Toast.makeText(context, "Daily screen-time quotas updated", Toast.LENGTH_SHORT).show();
    } else {
      SelfControlManager.queuePendingChange(
          context,
          SelfControlManager.ACTION_TYPE_SET_DAILY_QUOTAS,
          SelfControlManager.ACTION_TYPE_SET_DAILY_QUOTAS,
          "",
          json,
          getString(R.string.self_control_pending_daily_quotas));
      Toast.makeText(context, R.string.self_control_change_queued_toast, Toast.LENGTH_LONG).show();
    }
    refreshAllUi();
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
      refreshAllUi();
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
    refreshAllUi();
  }
}
