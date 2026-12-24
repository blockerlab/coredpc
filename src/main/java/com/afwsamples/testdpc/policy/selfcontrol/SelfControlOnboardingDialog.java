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

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build.VERSION_CODES;
import android.os.Bundle;
import android.os.UserManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.afwsamples.testdpc.common.Util;

/**
 * Calm, skippable 5-step Guided Setup Wizard for first-time setup or quick reconfiguration:
 * <ol>
 *   <li>Authority &amp; Readiness Check (Device Owner + Accessibility Guard + VPN slot note)
 *   <li>Web, Search &amp; Smart App Scanning Overview
 *   <li>UI Element Blocker &amp; Blocked Log Overview
 *   <li>Anti-Tamper Layers, Guardian Mode &amp; Focus Tab
 *   <li>Starter Protection Profile &amp; Comfort Cooldown Delay
 * </ol>
 */
public final class SelfControlOnboardingDialog {

  private SelfControlOnboardingDialog() {}

  public static void show(Activity activity, Runnable onComplete) {
    if (activity == null || activity.isFinishing()) {
      return;
    }

    final boolean isDark = SelfControlDialogUi.isDarkTheme(activity);
    final float density = activity.getResources().getDisplayMetrics().density;
    final int pad = (int) (18 * density);
    final int[] step = {0}; // 0..4 (5 interactive walkthrough steps)
    final int[] selectedProfile = {0}; // 0=Balanced, 1=Strict, 2=Manual
    final int currentDelay = SelfControlManager.getDelayMinutes(activity);
    final int[] selectedDelay = {currentDelay};

    ScrollView scroll = new ScrollView(activity);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(pad, (int) (12 * density), pad, (int) (12 * density));
    scroll.addView(root);

    TextView stepBadge = new TextView(activity);
    stepBadge.setTextSize(12f);
    stepBadge.setTypeface(null, Typeface.BOLD);
    stepBadge.setTextColor(isDark ? 0xFF93C5FD : 0xFF1D4ED8);
    root.addView(stepBadge);

    TextView stepTitle = new TextView(activity);
    stepTitle.setTextSize(18f);
    stepTitle.setTypeface(null, Typeface.BOLD);
    stepTitle.setTextColor(isDark ? 0xFFF1F5F9 : 0xFF0F172A);
    stepTitle.setPadding(0, (int) (4 * density), 0, (int) (8 * density));
    root.addView(stepTitle);

    LinearLayout bodyContainer = new LinearLayout(activity);
    bodyContainer.setOrientation(LinearLayout.VERTICAL);
    root.addView(bodyContainer);

    final AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setView(scroll)
            .setPositiveButton("Next →", null)
            .setNegativeButton("Skip", null)
            .setNeutralButton("← Back", null)
            .create();

    final Runnable renderStep =
        new Runnable() {
          @Override
          public void run() {
            bodyContainer.removeAllViews();
            boolean a11yRunning =
                SelfControlManager.isAccessibilityGuardServiceRunning(activity);
            int authMode = SelfControlManager.getAuthorityMode(activity);
            boolean isDo = (authMode == SelfControlManager.AUTHORITY_DEVICE_OWNER);
            String authSummary;
            if (isDo) {
              authSummary = "✅ Device Owner Active (Full OS + Browser + App Locks)";
            } else if (authMode == SelfControlManager.AUTHORITY_PERSONAL_PO) {
              authSummary =
                  "ℹ️ Personal Profile Owner Mode: Browser enterprise locks, app locks, and Accessibility shields all work! For DO-only OS locks (Safe Boot, Factory Reset, Private DNS), CoreDPC uses Accessibility Fallbacks.";
            } else if (authMode == SelfControlManager.AUTHORITY_WORK_PROFILE_PO) {
              authSummary =
                  "⚠️ Work Profile Detected: Only apps inside the work tab are managed. For whole-phone protection on non-DO devices, use Personal User-0 Profile Owner via ADB.";
            } else {
              authSummary =
                  "⚠️ No Owner Mode Active: Accessibility blocking still works; enable Device Owner or Personal Profile Owner via ADB for browser & OS enforcement.";
            }

            if (step[0] == 0) {
              stepBadge.setText("STEP 1 OF 5 • READINESS & ARCHITECTURE");
              stepTitle.setText("Welcome to CoreDPC");

              addInfoCard(
                  activity,
                  bodyContainer,
                  density,
                  authSummary
                      + "\n\n"
                      + (a11yRunning
                          ? "✅ Accessibility Guard Active\n\n"
                          : "⚠️ Accessibility Guard Off (Required for on-screen keyword, settings & UI element blocking)\n\n")
                      + "🔓 VPN Slot Left Free: CoreDPC filters URLs via Chrome policies, Private DNS, & Accessibility index—keeping your Android VPN slot free for work/privacy VPNs.");

              if (!a11yRunning) {
                Button a11yBtn = new Button(activity);
                a11yBtn.setAllCaps(false);
                a11yBtn.setText("Enable Accessibility Guard in Settings…");
                a11yBtn.setOnClickListener(
                    v -> {
                      try {
                        activity.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                      } catch (Exception e) {
                        Toast.makeText(
                                activity,
                                "Open Android Settings → Accessibility → CoreDPC",
                                Toast.LENGTH_LONG)
                            .show();
                      }
                    });
                bodyContainer.addView(a11yBtn);
              }
            } else if (step[0] == 1) {
              stepBadge.setText("STEP 2 OF 5 • WEB, SEARCH & APP SCANNING");
              stepTitle.setText("How Content Filtering Works");

              addInfoCard(
                  activity,
                  bodyContainer,
                  density,
                  "🌐 DNS, SafeSearch & Browser Rules:\n"
                      + "• CleanBrowsing DNS + Chrome URLBlocklist block 22,300+ adult/proxy sites & enforce Incognito Off, SafeSearch, and Browser YouTube Restricted Mode.\n"
                      + "• Search Engine Control: Blocks 720+ unfiltered/proxy search engines by default while keeping SafeSearch-locked major engines (or switch to Strict Allowlist to allow only the engines you pick).");

              addInfoCard(
                  activity,
                  bodyContainer,
                  density,
                  "📱 Smart App Scanning & Mini-Browsers:\n"
                      + "• Full Scan: Scans social/UGC apps & browsers.\n"
                      + "• Mini-Browsers Only (Default): Everyday apps (Notes, Mail, Banking) stay untouched; only embedded mini-browsers are scanned.\n"
                      + "• Specific-App Mini-Browser Block: Force-close in-app links inside distracting apps so browsing stays in your protected main browser.");
            } else if (step[0] == 2) {
              stepBadge.setText("STEP 3 OF 5 • UI ELEMENT BLOCKER");
              stepTitle.setText("Smart Element Picker & Trap Boxes");

              addInfoCard(
                  activity,
                  bodyContainer,
                  density,
                  "🎯 Block Any Button, Toggle, or Web Section:\n"
                      + "Launch 🎯 Pick Element from Home, Shields, or the Quick Settings Tile to tap any button or switch across apps & Settings.\n\n"
                      + "• 🟧 Orange Punishing Box (Recommended): Covers a tempting control cleanly. Trying to tap through it opens a full block screen with an escalating mandatory delay.\n"
                      + "• 🟥 Red Shield / Auto-Revert Switch: Covers dangerous controls or snaps protected switches right back ON/OFF automatically.");

              addInfoCard(
                  activity,
                  bodyContainer,
                  density,
                  "📋 Fast False-Positive Tuning:\n"
                      + "Every blocked action appears in Home → 📋 Blocked Log. Tap any event to see why it triggered and allowlist legitimate study/work pages in one tap.");
            } else if (step[0] == 3) {
              stepBadge.setText("STEP 4 OF 5 • ANTI-TAMPER, GUARDIAN & FOCUS");
              stepTitle.setText("Locking Your Setup & Focus Tools");

              addInfoCard(
                  activity,
                  bodyContainer,
                  density,
                  "🔐 Two Anti-Tamper Layers:\n"
                      + "• OS Device Locks (DPC): Enforced by Android itself (Safe Boot, Network Reset, Hotspot, Multi-User/Private Space, Default Apps, Unknown Sources).\n"
                      + "• Settings Screen Guard (Accessibility): Closes specific Settings menus—including Safe Mode Prompt & Factory Reset fallbacks for Profile Owner devices.");

              addInfoCard(
                  activity,
                  bodyContainer,
                  density,
                  "🛡️ Guardian Mode, ⏱️ Focus & Accountability:\n"
                      + "• Guardian Mode: Protects companion blocker/accountability apps against uninstall, force-stop, or revoking permissions.\n"
                      + "• ⏱️ Focus Tab, Quick Tile & NFC Lock: Set recurring schedules, shared App-Group Quotas (e.g. 25m combined across social apps), Strict Kiosk mode, Physical NFC Tag Lock/Unlock, or tap the Panic Lock Quick Settings Tile.\n"
                      + "• ⚙️ Settings (gear icon): Set Minimum Delays, opt-in ntfy.sh / Webhook accountability alerts, and export/restore JSON or Drive backups.");
            } else {
              stepBadge.setText("STEP 5 OF 5 • STARTER SETUP & TESTING DELAY");
              stepTitle.setText("Choose Starter Profile & Cooldown");

              TextView profileHeader = new TextView(activity);
              profileHeader.setText("Starter Shield Preset:");
              profileHeader.setTypeface(null, Typeface.BOLD);
              profileHeader.setTextSize(13.5f);
              profileHeader.setTextColor(isDark ? 0xFFF1F5F9 : 0xFF0F172A);
              bodyContainer.addView(profileHeader);

              final int radioTextColor = isDark ? 0xFFE2E8F0 : 0xFF0F172A;
              RadioGroup rg = new RadioGroup(activity);
              rg.setOrientation(RadioGroup.VERTICAL);
              RadioButton rbBalanced = new RadioButton(activity);
              rbBalanced.setId(View.generateViewId());
              rbBalanced.setTextColor(radioTextColor);
              rbBalanced.setText(
                  "🛡️ Balanced Essential (Recommended)\nAdult Pack (22,300+), CleanBrowsing DNS, SafeSearch + Browser YT Moderate, Incognito Off, & In-App Mini-Browser Filtering.");
              rbBalanced.setPadding(0, (int) (4 * density), 0, (int) (8 * density));
              rg.addView(rbBalanced);

              RadioButton rbStrict = new RadioButton(activity);
              rbStrict.setId(View.generateViewId());
              rbStrict.setTextColor(radioTextColor);
              rbStrict.setText(
                  "🔒 Strict Maximum Shield\nBalanced + Browser History Lock, Block 3rd-Party VPNs, Multi-User/Private Space Locks, & "
                      + (isDo ? "OS Hardening" : "PO Safe Mode + Reset Accessibility Fallbacks")
                      + ".");
              rbStrict.setPadding(0, (int) (4 * density), 0, (int) (8 * density));
              rg.addView(rbStrict);

              RadioButton rbManual = new RadioButton(activity);
              rbManual.setId(View.generateViewId());
              rbManual.setTextColor(radioTextColor);
              rbManual.setText("⚙️ Explore Only (Leave Settings As-Is)");
              rbManual.setPadding(0, (int) (4 * density), 0, (int) (8 * density));
              rg.addView(rbManual);

              if (selectedProfile[0] == 0) rbBalanced.setChecked(true);
              else if (selectedProfile[0] == 1) rbStrict.setChecked(true);
              else rbManual.setChecked(true);

              rg.setOnCheckedChangeListener(
                  (group, checkedId) -> {
                    if (checkedId == rbBalanced.getId()) selectedProfile[0] = 0;
                    else if (checkedId == rbStrict.getId()) selectedProfile[0] = 1;
                    else selectedProfile[0] = 2;
                  });
              bodyContainer.addView(rg);

              TextView hint = new TextView(activity);
              hint.setText(
                  currentDelay > 0
                      ? ("Cooldown Delay (Currently "
                          + currentDelay
                          + "m — raising applies immediately; lowering queues in Pending Changes):")
                      : "Cooldown Delay Tip: Start with 0 minutes while testing your apps and fine-tuning shields. Once comfortable with your setup, raise your Cooldown Delay (or add Partner Passcode) in ⚙️ Settings:");
              hint.setTextSize(13f);
              hint.setTextColor(isDark ? 0xFF94A3B8 : 0xFF475569);
              hint.setPadding(0, (int) (6 * density), 0, (int) (6 * density));
              bodyContainer.addView(hint);

              final int[] delayOptions = {0, 15, 60, 1440};
              final String[] delayLabels = {
                "0 minutes (Recommended while testing & exploring first)",
                "15 minutes (Gentle buffer once setup feels good)",
                "1 hour (Solid everyday lock — set once comfortable)",
                "24 hours (Deep commitment lock)"
              };
              RadioGroup dg = new RadioGroup(activity);
              dg.setOrientation(RadioGroup.VERTICAL);
              for (int i = 0; i < delayOptions.length; i++) {
                final int dVal = delayOptions[i];
                RadioButton rb = new RadioButton(activity);
                rb.setId(View.generateViewId());
                rb.setTextColor(radioTextColor);
                rb.setText(delayLabels[i]);
                rb.setPadding(0, (int) (4 * density), 0, (int) (4 * density));
                if (selectedDelay[0] == dVal) {
                  rb.setChecked(true);
                }
                rb.setOnClickListener(v -> selectedDelay[0] = dVal);
                dg.addView(rb);
              }
              bodyContainer.addView(dg);
            }

            Button posBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            Button neuBtn = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            if (posBtn != null) {
              posBtn.setText(step[0] == 4 ? "Finish & Apply" : "Next →");
            }
            if (neuBtn != null) {
              neuBtn.setVisibility(step[0] == 0 ? View.GONE : View.VISIBLE);
            }
          }
        };

    dialog.setOnShowListener(
        d -> {
          Button posBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
          Button negBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
          Button neuBtn = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);

          renderStep.run();

          posBtn.setOnClickListener(
              v -> {
                if (step[0] < 4) {
                  step[0]++;
                  renderStep.run();
                } else {
                  applyOnboardingSelections(
                      activity, selectedProfile[0], selectedDelay[0]);
                  SelfControlManager.setOnboardingCompleted(activity, true);
                  dialog.dismiss();
                  if (onComplete != null) {
                    onComplete.run();
                  }
                }
              });

          neuBtn.setOnClickListener(
              v -> {
                if (step[0] > 0) {
                  step[0]--;
                  renderStep.run();
                }
              });

          negBtn.setOnClickListener(
              v -> {
                SelfControlManager.setOnboardingCompleted(activity, true);
                dialog.dismiss();
                if (onComplete != null) {
                  onComplete.run();
                }
              });
        });

    dialog.show();
  }

  private static void addInfoCard(
      Activity activity, LinearLayout parent, float density, String text) {
    boolean isDark = SelfControlDialogUi.isDarkTheme(activity);
    TextView card = new TextView(activity);
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(isDark ? 0xFF1E293B : 0xFFF8FAFC);
    bg.setCornerRadius(10 * density);
    bg.setStroke((int) Math.max(1, density), isDark ? 0xFF334155 : 0xFFE2E8F0);
    card.setBackground(bg);
    int p = (int) (14 * density);
    card.setPadding(p, p, p, p);
    card.setTextSize(13f);
    card.setTextColor(isDark ? 0xFFE2E8F0 : 0xFF1E293B);
    card.setText(text);
    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = (int) (10 * density);
    parent.addView(card, lp);
  }

  private static void applyOnboardingSelections(
      Activity activity, int profileIdx, int delayMinutes) {
    boolean isDo = Util.isDeviceOwner(activity);
    if (profileIdx == 0 || profileIdx == 1) {
      if (isDo && Util.SDK_INT >= VERSION_CODES.Q) {
        if (TextUtils.isEmpty(SelfControlManager.getLockedPrivateDnsHost(activity))) {
          SelfControlManager.setLockedPrivateDnsHostDirect(
              activity, "family-filter-dns.cleanbrowsing.org");
        }
      }
      if ("off".equals(SelfControlManager.getBrowserDohMode(activity))) {
        SelfControlManager.setBrowserDohDirect(
            activity, "secure", "https://doh.cleanbrowsing.org/doh/family-filter{?dns}");
      }
      SelfControlManager.setBuiltinAdultPackEnabledDirect(activity, true);
      SelfControlManager.setBrowserPolicyBooleanDirect(
          activity, SelfControlManager.getBrowserSafeSearchKey(), true);
      if (SearchEngineCatalog.getSearchEngineMode(activity)
          == SearchEngineCatalog.MODE_UNRESTRICTED) {
        SearchEngineCatalog.setSearchEngineModeDirect(
            activity, SearchEngineCatalog.MODE_BLOCK_ALTERNATIVES);
      }
      if (SelfControlManager.getYouTubeRestrictedMode(activity)
          == SelfControlManager.YOUTUBE_RESTRICT_OFF) {
        SelfControlManager.setYouTubeRestrictedModeDirect(
            activity, SelfControlManager.YOUTUBE_RESTRICT_MODERATE);
      }
      SelfControlManager.setBrowserPolicyBooleanDirect(
          activity, SelfControlManager.getBrowserIncognitoKey(), true);
      SelfControlManager.setBrowserPolicyBooleanDirect(
          activity, SelfControlManager.getSmartWebViewEnforcementKey(), true);

      if (profileIdx == 1) {
        SelfControlManager.setBrowserPolicyBooleanDirect(
            activity, SelfControlManager.getBrowserLockHistoryKey(), true);
        SelfControlManager.requestSetVpnGuard(
            activity, SelfControlManager.VPN_GUARD_MODE_BLOCK_ALL, null);
        if (isDo) {
          SelfControlManager.applyUserRestrictionSafe(
              activity, UserManager.DISALLOW_ADD_USER, true);
          if (Util.SDK_INT >= VERSION_CODES.O) {
            SelfControlManager.applyUserRestrictionSafe(
                activity, "no_add_managed_profile", true);
          }
          if (Util.SDK_INT >= 35) {
            SelfControlManager.applyUserRestrictionSafe(
                activity, "no_add_private_profile", true);
          }
        } else {
          // Profile Owner / Standard complete-protection fallback
          SelfControlManager.setAccessibilitySafeModeGuardDirect(activity, true);
          SelfControlManager.setAccessibilityFactoryResetGuardDirect(activity, true);
        }
      }
    }

    int curDelay = SelfControlManager.getDelayMinutes(activity);
    if (delayMinutes > curDelay || (delayMinutes == 0 && curDelay == 0)) {
      SelfControlManager.setDelayMinutesDirect(activity, delayMinutes);
    } else if (delayMinutes < curDelay) {
      String delayLabel =
          delayMinutes == 0
              ? activity.getString(com.afwsamples.testdpc.R.string.self_control_delay_zero)
              : (delayMinutes >= 60 && delayMinutes % 60 == 0
                  ? (delayMinutes / 60 == 1 ? "1 hour" : (delayMinutes / 60) + " hours")
                  : delayMinutes + " minutes");
      String pendingTitle =
          activity.getString(
              com.afwsamples.testdpc.R.string.self_control_pending_set_delay_title, delayLabel);
      SelfControlManager.queuePendingChange(
          activity,
          SelfControlManager.ACTION_TYPE_SET_DELAY,
          "",
          String.valueOf(delayMinutes),
          pendingTitle);
      Toast.makeText(
              activity,
              com.afwsamples.testdpc.R.string.self_control_change_queued_toast,
              Toast.LENGTH_LONG)
          .show();
    }
    SelfControlManager.ensureProtectionStartRecorded(activity);
    Toast.makeText(activity, "CoreDPC starter protection ready!", Toast.LENGTH_SHORT).show();
  }
}
