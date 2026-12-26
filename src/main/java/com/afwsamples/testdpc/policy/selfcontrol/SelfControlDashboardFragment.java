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
import android.app.Fragment;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.afwsamples.testdpc.DeviceAdminReceiver;
import com.afwsamples.testdpc.PolicyManagementActivity;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.PackageInstallationUtils;
import com.afwsamples.testdpc.common.Util;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Calm, glanceable Home Dashboard displaying:
 * <ul>
 *   <li>Live Shield &amp; Authority Health (Device Owner / Profile Owner / Standard)
 *   <li>Profile Owner Guidance Card (when not Device Owner)
 *   <li>Active Cooldown Pending Changes &amp; Running Focus Session status
 *   <li>Quick Actions (Pick Element, App Tour &amp; Setup, Blocked Log, Focus Mode)
 * </ul>
 */
public class SelfControlDashboardFragment extends Fragment {

  public static final String FRAGMENT_TAG = "SelfControlDashboardFragment";
  private static boolean sCheckedOnboardingThisProcess = false;

  private final Handler mUiHandler = new Handler(Looper.getMainLooper());
  private float mDensity = 1f;
  private boolean mIsDarkTheme;

  private LinearLayout mMigrationCard;
  private TextView mMigrationTitle;
  private TextView mMigrationDetails;
  private Button mMigrationBtn;

  private LinearLayout mPostMigrationCard;
  private TextView mPostMigrationTitle;
  private TextView mPostMigrationDetails;
  private Button mPostMigrationBtn;

  private LinearLayout mHealthCard;
  private TextView mHealthTitle;
  private TextView mHealthDetails;
  private Button mHealthFixBtn;

  private LinearLayout mAuthorityGuideCard;
  private TextView mAuthorityGuideTitle;
  private TextView mAuthorityGuideDetails;
  private Button mAuthorityGuideBtn;

  private LinearLayout mPendingCard;
  private TextView mPendingTitle;
  private TextView mPendingDetails;

  private LinearLayout mAppInboxCard;
  private TextView mAppInboxTitle;
  private TextView mAppInboxDetails;

  private LinearLayout mFocusMiniCard;
  private TextView mFocusMiniText;

  private LinearLayout mRecentActivityCard;
  private TextView mRecentActivityTitle;
  private TextView mRecentActivityDetails;

  private final Runnable mTickRunnable =
      new Runnable() {
        @Override
        public void run() {
          if (isAdded() && getActivity() != null) {
            refreshLiveCards();
            mUiHandler.postDelayed(this, 1000L);
          }
        }
      };

  @Override
  public View onCreateView(
      LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
    Activity activity = getActivity();
    mDensity = activity.getResources().getDisplayMetrics().density;
    mIsDarkTheme = SelfControlDialogUi.isDarkTheme(activity);

    ScrollView scroll = new ScrollView(activity);
    scroll.setBackgroundColor(mIsDarkTheme ? 0xFF0F172A : 0xFFF1F5F9);
    scroll.setFillViewport(true);

    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = dp(14);
    root.setPadding(pad, pad, pad, pad);
    scroll.addView(root);

    // 0A. Legacy Bridge Mandatory Migration Card (com.afwsamples.testdpc -> com.blockerlab.coredpc)
    mMigrationCard =
        createTintedCardContainer(
            activity,
            mIsDarkTheme ? 0xFF292011 : 0xFFFEF3C7,
            mIsDarkTheme ? 0xFFB45309 : 0xFFF59E0B);
    mMigrationTitle = createTitleTv(activity, 15.5f, mIsDarkTheme ? 0xFFFDE68A : 0xFF92400E);
    mMigrationDetails = createBodyTv(activity, 13f, mIsDarkTheme ? 0xFFFCD34D : 0xFF78350F);
    mMigrationDetails.setPadding(0, dp(4), 0, dp(8));
    mMigrationBtn = createSubtleButton(activity, "🚀 Upgrade & Transfer Ownership →");
    mMigrationBtn.setOnClickListener(v -> showMigrationWizardDialog());
    mMigrationCard.addView(mMigrationTitle);
    mMigrationCard.addView(mMigrationDetails);
    mMigrationCard.addView(mMigrationBtn);
    mMigrationCard.setVisibility(View.GONE);
    root.addView(mMigrationCard, cardParams());

    // 0B. Post-Migration Checklist Card on com.blockerlab.coredpc
    mPostMigrationCard =
        createTintedCardContainer(
            activity,
            mIsDarkTheme ? 0xFF0F291E : 0xFFECFDF5,
            mIsDarkTheme ? 0xFF15803D : 0xFF10B981);
    mPostMigrationTitle = createTitleTv(activity, 15.5f, mIsDarkTheme ? 0xFFA7F3D0 : 0xFF065F46);
    mPostMigrationDetails = createBodyTv(activity, 13f, mIsDarkTheme ? 0xFF6EE7B7 : 0xFF047857);
    mPostMigrationDetails.setPadding(0, dp(4), 0, dp(8));
    mPostMigrationBtn = createSubtleButton(activity, "✅ Finish Migration & Remove Old App →");
    mPostMigrationBtn.setOnClickListener(v -> showPostMigrationChecklistDialog());
    mPostMigrationCard.addView(mPostMigrationTitle);
    mPostMigrationCard.addView(mPostMigrationDetails);
    mPostMigrationCard.addView(mPostMigrationBtn);
    mPostMigrationCard.setVisibility(View.GONE);
    root.addView(mPostMigrationCard, cardParams());

    // 1. Live Shield Health Hero Card
    mHealthCard = createCardContainer(activity);
    mHealthTitle = createTitleTv(activity, 17f, mIsDarkTheme ? 0xFFF8FAFC : 0xFF0F172A);
    mHealthDetails = createBodyTv(activity, 13f, mIsDarkTheme ? 0xFFCBD5E1 : 0xFF475569);
    mHealthDetails.setPadding(0, dp(4), 0, dp(4));
    mHealthFixBtn = createSubtleButton(activity, "Enable Accessibility Guard…");
    mHealthFixBtn.setOnClickListener(
        v -> {
          try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
          } catch (Exception e) {
            Toast.makeText(
                    activity,
                    "Open Android Settings → Accessibility → CoreDPC",
                    Toast.LENGTH_LONG)
                .show();
          }
        });
    mHealthCard.addView(mHealthTitle);
    mHealthCard.addView(mHealthDetails);
    mHealthCard.addView(mHealthFixBtn);
    root.addView(mHealthCard, cardParams());

    // 2. Profile Owner / Non-DO Protection Guide (shown when DO isn't active)
    mAuthorityGuideCard =
        createTintedCardContainer(
            activity,
            mIsDarkTheme ? 0xFF172554 : 0xFFEFF6FF,
            mIsDarkTheme ? 0xFF1D4ED8 : 0xFFBFDBFE);
    mAuthorityGuideTitle = createTitleTv(activity, 15f, mIsDarkTheme ? 0xFFBFDBFE : 0xFF1E3A8A);
    mAuthorityGuideDetails = createBodyTv(activity, 12.5f, mIsDarkTheme ? 0xFF93C5FD : 0xFF1E40AF);
    mAuthorityGuideDetails.setPadding(0, dp(3), 0, dp(6));
    mAuthorityGuideBtn = createSubtleButton(activity, "Configure Fallback Protections →");
    mAuthorityGuideBtn.setOnClickListener(
        v -> {
          if (getActivity() instanceof PolicyManagementActivity) {
            ((PolicyManagementActivity) getActivity()).switchToPoliciesTab();
          }
        });
    mAuthorityGuideCard.addView(mAuthorityGuideTitle);
    mAuthorityGuideCard.addView(mAuthorityGuideDetails);
    mAuthorityGuideCard.addView(mAuthorityGuideBtn);
    root.addView(mAuthorityGuideCard, cardParams());

    // 3. Active Pending Countdown Card (visible only when changes queued)
    mPendingCard =
        createTintedCardContainer(
            activity,
            mIsDarkTheme ? 0xFF292011 : 0xFFFFFBEB,
            mIsDarkTheme ? 0xFFB45309 : 0xFFFDE68A);
    mPendingTitle = createTitleTv(activity, 15f, mIsDarkTheme ? 0xFFFDE68A : 0xFF92400E);
    mPendingDetails = createBodyTv(activity, 13f, mIsDarkTheme ? 0xFFFCD34D : 0xFF78350F);
    mPendingDetails.setPadding(0, dp(3), 0, 0);
    mPendingCard.addView(mPendingTitle);
    mPendingCard.addView(mPendingDetails);
    mPendingCard.setOnClickListener(
        v ->
            SelfControlFragment.showPendingChangesListDialog(
                getActivity(), this::refreshAllCards));
    root.addView(mPendingCard, cardParams());

    // 3b. App Inbox Live Triage Card (hidden when empty)
    mAppInboxCard =
        createTintedCardContainer(
            activity,
            mIsDarkTheme ? 0xFF0F2A38 : 0xFFEFF6FF,
            mIsDarkTheme ? 0xFF0284C7 : 0xFFBFDBFE);
    mAppInboxTitle = createTitleTv(activity, 15f, mIsDarkTheme ? 0xFFBAE6FD : 0xFF1E3A8A);
    mAppInboxDetails = createBodyTv(activity, 13f, mIsDarkTheme ? 0xFF7DD3FC : 0xFF1D4ED8);
    mAppInboxDetails.setPadding(0, dp(3), 0, 0);
    mAppInboxCard.addView(mAppInboxTitle);
    mAppInboxCard.addView(mAppInboxDetails);
    mAppInboxCard.setOnClickListener(
        v ->
            SelfControlFragment.showAppInboxDialog(
                getActivity(), this::refreshAllCards));
    mAppInboxCard.setVisibility(View.GONE);
    root.addView(mAppInboxCard, cardParams());

    // 4. Running Focus / Kiosk Mini Card (visible only when active)
    mFocusMiniCard =
        createTintedCardContainer(
            activity,
            mIsDarkTheme ? 0xFF1E1B4B : 0xFFEEF2FF,
            mIsDarkTheme ? 0xFF4338CA : 0xFFC7D2FE);
    mFocusMiniText = createTitleTv(activity, 14f, mIsDarkTheme ? 0xFFC7D2FE : 0xFF312E81);
    mFocusMiniCard.addView(mFocusMiniText);
    mFocusMiniCard.setOnClickListener(
        v -> {
          if (getActivity() instanceof PolicyManagementActivity) {
            ((PolicyManagementActivity) getActivity()).switchToFocusTab();
          }
        });
    root.addView(mFocusMiniCard, cardParams());

    // 5. Recent Activity (Live Triage card -> 1-tap drill-down to Blocked Events Log)
    mRecentActivityCard = createCardContainer(activity);
    mRecentActivityTitle = createTitleTv(activity, 15f, mIsDarkTheme ? 0xFFF8FAFC : 0xFF0F172A);
    mRecentActivityDetails = createBodyTv(activity, 12.5f, mIsDarkTheme ? 0xFFCBD5E1 : 0xFF475569);
    mRecentActivityDetails.setPadding(0, dp(4), 0, 0);
    mRecentActivityCard.addView(mRecentActivityTitle);
    mRecentActivityCard.addView(mRecentActivityDetails);
    mRecentActivityCard.setOnClickListener(
        v -> {
          if (getActivity() instanceof PolicyManagementActivity) {
            ((PolicyManagementActivity) getActivity()).openBlockedLogFromAnywhere();
          }
        });
    root.addView(mRecentActivityCard, cardParams());

    // 6. Quick Tools (single sleek row — Focus is already a top-level tab; Log is above)
    LinearLayout actionsCard = createCardContainer(activity);
    TextView actionsHeader = createTitleTv(activity, 15f, mIsDarkTheme ? 0xFFF8FAFC : 0xFF0F172A);
    actionsHeader.setText("Quick Tools");
    actionsHeader.setPadding(0, 0, 0, dp(8));
    actionsCard.addView(actionsHeader);

    LinearLayout qaRow1 = createHorizontalRow(activity);
    addQuickActionTile(
        activity,
        qaRow1,
        "🎯 Pick Element",
        "Block any UI button",
        v -> {
          if (getActivity() instanceof PolicyManagementActivity) {
            ((PolicyManagementActivity) getActivity()).openElementPickerFromAnywhere();
          }
        });
    addQuickActionTile(
        activity,
        qaRow1,
        "📖 App Tour & Setup",
        "Walkthrough & presets",
        v -> SelfControlOnboardingDialog.show(getActivity(), this::refreshAllCards));
    actionsCard.addView(qaRow1);
    root.addView(actionsCard, cardParams());

    return scroll;
  }

  @Override
  public void onResume() {
    super.onResume();
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    if (activity.getActionBar() != null) {
      activity.getActionBar().setTitle(R.string.app_name);
    }
    SelfControlManager.checkAndNotifyZeroDelay(activity);
    refreshAllCards();

    if (!sCheckedOnboardingThisProcess) {
      sCheckedOnboardingThisProcess = true;
      if (SelfControlManager.shouldShowGuidedOnboarding(activity)) {
        mUiHandler.post(
            () -> {
              if (isAdded() && getActivity() != null && !getActivity().isFinishing()) {
                SelfControlOnboardingDialog.show(getActivity(), this::refreshAllCards);
              }
            });
      }
    }

    mUiHandler.removeCallbacks(mTickRunnable);
    mUiHandler.post(mTickRunnable);
  }

  @Override
  public void onPause() {
    super.onPause();
    mUiHandler.removeCallbacks(mTickRunnable);
  }

  public void refreshAllCards() {
    Activity activity = getActivity();
    if (activity == null || !isAdded()) {
      return;
    }

    boolean hasPolicies = SelfControlManager.hasAnyActiveSelfControlPolicies(activity);
    boolean a11yRunning = SelfControlManager.isAccessibilityGuardServiceRunning(activity);
    int authMode = SelfControlManager.getAuthorityMode(activity);
    boolean isDo = (authMode == SelfControlManager.AUTHORITY_DEVICE_OWNER);
    int delayMin = SelfControlManager.getDelayMinutes(activity);
    String dnsHost = SelfControlManager.getLockedPrivateDnsHost(activity);
    boolean adultPack = SelfControlManager.isBuiltinAdultPackEnabled(activity);
    String authShort =
        isDo
            ? "Device Owner"
            : (authMode == SelfControlManager.AUTHORITY_PERSONAL_PO
                ? "Personal Profile Owner"
                : (authMode == SelfControlManager.AUTHORITY_WORK_PROFILE_PO
                    ? "Work Profile Owner"
                    : "Standard / Accessibility"));

    if (!hasPolicies) {
      applyCardStyle(
          mHealthCard,
          mIsDarkTheme ? 0xFF1E293B : Color.WHITE,
          mIsDarkTheme ? 0xFF334155 : 0xFFE2E8F0);
      mHealthTitle.setTextColor(mIsDarkTheme ? 0xFFF8FAFC : 0xFF0F172A);
      mHealthDetails.setTextColor(mIsDarkTheme ? 0xFFCBD5E1 : 0xFF475569);
      mHealthTitle.setText("⚙️ Ready for Setup");
      mHealthDetails.setText(
          "Mode: "
              + authShort
              + "\nNo filters active yet. Tap 📖 App Tour & Setup below to understand every tool and pick a starter setup.\n• VPN Slot: Left Free for Your Apps");
      mHealthFixBtn.setVisibility(View.GONE);
    } else if (!a11yRunning) {
      applyCardStyle(
          mHealthCard,
          mIsDarkTheme ? 0xFF2B240E : 0xFFFEFCE8,
          mIsDarkTheme ? 0xFFCA8A04 : 0xFFFACC15);
      mHealthTitle.setTextColor(mIsDarkTheme ? 0xFFFEF08A : 0xFF854D0E);
      mHealthDetails.setTextColor(mIsDarkTheme ? 0xFFFDE047 : 0xFF713F12);
      mHealthTitle.setText("🟡 Shields Partial — Accessibility Off");
      mHealthDetails.setText(
          "Enterprise Browser & OS filters stay enforced ("
              + authShort
              + "), while on-screen keyword, Safe Mode prompt, and element blocking needs Accessibility Guard.");
      mHealthFixBtn.setVisibility(View.VISIBLE);
    } else {
      if (delayMin == 0) {
        applyCardStyle(
            mHealthCard,
            mIsDarkTheme ? 0xFF292011 : 0xFFFFFBEB,
            mIsDarkTheme ? 0xFFB45309 : 0xFFF59E0B);
        mHealthTitle.setTextColor(mIsDarkTheme ? 0xFFFDE68A : 0xFF92400E);
        mHealthDetails.setTextColor(mIsDarkTheme ? 0xFFFCD34D : 0xFF78350F);
        mHealthTitle.setText("⚠️ Protection Active (0m Cooldown)");
      } else {
        applyCardStyle(
            mHealthCard,
            mIsDarkTheme ? 0xFF0F291E : 0xFFF0FDF4,
            mIsDarkTheme ? 0xFF15803D : 0xFF86EFAC);
        mHealthTitle.setTextColor(mIsDarkTheme ? 0xFFA7F3D0 : 0xFF065F46);
        mHealthDetails.setTextColor(mIsDarkTheme ? 0xFF6EE7B7 : 0xFF047857);
        mHealthTitle.setText("✅ Protection Active");
      }
      String cooldownStr =
          delayMin == 0
              ? "0m Testing Mode — Open ⚙ Settings → Cooldown Delay to lock"
              : (delayMin >= 60 ? (delayMin / 60) + "h Cooldown" : delayMin + "m Cooldown");
      String dnsStr =
          isDo ? (TextUtils.isEmpty(dnsHost) ? "Unlocked" : dnsHost) : "Set in Android Settings (PO Mode)";
      mHealthDetails.setText(
          authShort
              + " • Guard Running • "
              + cooldownStr
              + "\n• Adult Pack: "
              + (adultPack ? "22,300+ ON" : "Off")
              + " • DNS: "
              + dnsStr
              + "\n• Personal VPN Slot: Free");
      mHealthFixBtn.setVisibility(View.GONE);
    }

    if (authMode == SelfControlManager.AUTHORITY_WORK_PROFILE_PO) {
      mAuthorityGuideCard.setVisibility(View.VISIBLE);
      mAuthorityGuideTitle.setText("⚠️ Running Inside a Work Profile Only");
      mAuthorityGuideDetails.setText(
          "Work Profiles only restrict apps inside the work tab—your personal browser and apps remain unfiltered, and the profile can be deleted in Settings.\nFor full device protection on non-DO devices (e.g. Knox-tripped), use Personal User-0 Profile Owner via ADB + Accessibility Guard.");
      mAuthorityGuideBtn.setVisibility(View.VISIBLE);
    } else if (authMode == SelfControlManager.AUTHORITY_PERSONAL_PO) {
      mAuthorityGuideCard.setVisibility(View.VISIBLE);
      boolean safeModeFallback = SelfControlManager.isAccessibilitySafeModeGuardEnabled(activity);
      boolean resetFallback = SelfControlManager.isAccessibilityFactoryResetGuardEnabled(activity);
      mAuthorityGuideTitle.setText("ℹ️ Personal Profile Owner Mode (PO)");
      mAuthorityGuideDetails.setText(
          "Works: Browser blocklists, SafeSearch, Unmanaged browser suspend, Guardian App Locks, & full Accessibility blocking.\nOS Device-Owner-only locks (Safe Boot, OS Reset, DoT DNS): use Accessibility Fallbacks instead — Safe Mode Prompt Guard ("
              + (safeModeFallback ? "ON ✅" : "Off")
              + "), Reset Screen Guard ("
              + (resetFallback ? "ON ✅" : "Off")
              + "), & set Private DNS manually in Settings then lock that screen.");
      mAuthorityGuideBtn.setVisibility(View.VISIBLE);
    } else if (authMode == SelfControlManager.AUTHORITY_NONE
        || authMode == SelfControlManager.AUTHORITY_ADMIN_ONLY) {
      mAuthorityGuideCard.setVisibility(View.VISIBLE);
      mAuthorityGuideTitle.setText("⚠️ No Owner Privileges Active");
      mAuthorityGuideDetails.setText(
          "Accessibility Guard & Custom Element Blocker still work, while Browser Enterprise URLBlocklists and App Locks require Device Owner or Personal Profile Owner (see Settings → Authority Health).");
      mAuthorityGuideBtn.setVisibility(View.GONE);
    } else {
      mAuthorityGuideCard.setVisibility(View.GONE);
    }

    if (mMigrationCard != null) {
      boolean showLegacyBridgeCard =
          CoreDpcBuildConfig.isLegacyBridge(activity)
              && !SelfControlManager.isMigratedToNewPackage(activity)
              && (authMode == SelfControlManager.AUTHORITY_DEVICE_OWNER
                  || authMode == SelfControlManager.AUTHORITY_PERSONAL_PO
                  || authMode == SelfControlManager.AUTHORITY_WORK_PROFILE_PO);
      if (showLegacyBridgeCard) {
        mMigrationCard.setVisibility(View.VISIBLE);
        boolean newInstalled =
            SelfControlManager.isPackageInstalled(
                activity, CoreDpcBuildConfig.TARGET_PACKAGE_NAME);
        mMigrationTitle.setText("📦 CoreDPC Moved to New App ID — Action Needed");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          mMigrationDetails.setText(
              "CoreDPC now uses com.blockerlab.coredpc so it can live cleanly on IzzyOnDroid / F-Droid without colliding with Google's TestDPC.\n\n"
                  + (newInstalled
                      ? "✅ New CoreDPC is already installed! Tap below to transfer Device Owner, policies, schedules & locks automatically — zero factory reset needed."
                      : "All settings, blocklists, schedules & active locks transfer automatically in 1 tap on Android 9+ — zero factory reset needed."));
        } else {
          mMigrationDetails.setText(
              "CoreDPC moved to com.blockerlab.coredpc. Tap below for Android 8 manual backup & re-provisioning instructions.");
        }
      } else {
        mMigrationCard.setVisibility(View.GONE);
      }
    }

    if (mPostMigrationCard != null) {
      if (SelfControlManager.isPostMigrationChecklistPending(activity)) {
        mPostMigrationCard.setVisibility(View.VISIBLE);
        boolean legacyStillInstalled =
            SelfControlManager.isPackageInstalled(
                activity, CoreDpcBuildConfig.LEGACY_PACKAGE_NAME);
        boolean a11yOk = SelfControlManager.isAccessibilityGuardServiceRunning(activity);
        mPostMigrationTitle.setText("✅ Upgraded to New CoreDPC");
        mPostMigrationDetails.setText(
            "All policies, schedules, and locks are active on com.blockerlab.coredpc.\n"
                + (a11yOk ? "• Accessibility Guard: Running ✅\n" : "• Accessibility Guard: Needs 1-tap toggle ⚠️\n")
                + (legacyStillInstalled
                    ? "• Legacy app (com.afwsamples.testdpc) can now be safely uninstalled."
                    : "• Tap below to verify permissions and dismiss."));
      } else {
        mPostMigrationCard.setVisibility(View.GONE);
      }
    }

    refreshRecentActivityCard(activity);
    refreshLiveCards();
  }

  private void refreshRecentActivityCard(Activity activity) {
    if (mRecentActivityCard == null || mRecentActivityTitle == null || mRecentActivityDetails == null) {
      return;
    }
    int todayCount = SelfControlManager.getTodayBlockedCount(activity);
    mRecentActivityTitle.setText(
        todayCount > 0
            ? ("📋 Recent Activity (" + todayCount + " blocked today)")
            : "📋 Recent Activity");

    List<SelfControlManager.BlockedEvent> logs = SelfControlManager.getBlockedEventsLog(activity);
    if (logs == null || logs.isEmpty()) {
      mRecentActivityDetails.setText(
          "No recent blocks recorded. Tap to open Blocked Events Audit Log.");
      return;
    }
    long now = System.currentTimeMillis();
    StringBuilder sb = new StringBuilder();
    int count = Math.min(3, logs.size());
    for (int i = 0; i < count; i++) {
      SelfControlManager.BlockedEvent ev = logs.get(i);
      if (i > 0) {
        sb.append('\n');
      }
      String relTime = formatRelativeAge(Math.max(0L, now - ev.timestamp));
      String reason = TextUtils.isEmpty(ev.reason) ? "Blocked" : ev.reason.trim();
      String detail = ev.detail == null ? "" : ev.detail.replace('\n', ' ').trim();
      if (detail.length() > 48) {
        detail = detail.substring(0, 47) + "…";
      }
      sb.append("• ").append(relTime).append(" — ").append(reason);
      if (!detail.isEmpty()) {
        sb.append(": ").append(detail);
      }
    }
    sb.append("\nTap to inspect full log & allowlist false positives →");
    mRecentActivityDetails.setText(sb.toString());
  }

  private static String formatRelativeAge(long ageMillis) {
    long secs = ageMillis / 1000L;
    if (secs < 60L) {
      return "just now";
    }
    long mins = secs / 60L;
    if (mins < 60L) {
      return mins + "m ago";
    }
    long hrs = mins / 60L;
    if (hrs < 24L) {
      return hrs + "h ago";
    }
    return (hrs / 24L) + "d ago";
  }

  public void openMigrationWizardFromIntent() {
    Activity activity = getActivity();
    if (activity != null && !activity.isFinishing() && isAdded()) {
      showMigrationWizardDialog();
    }
  }

  public void openPostMigrationChecklistFromIntent() {
    Activity activity = getActivity();
    if (activity != null && !activity.isFinishing() && isAdded()) {
      showPostMigrationChecklistDialog();
    }
  }

  private void showMigrationWizardDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      new AlertDialog.Builder(activity)
          .setTitle("Upgrade to com.blockerlab.coredpc (Android 8)")
          .setMessage(
              "Android 9+ is required for 1-tap automatic Device Owner transfer.\n\n"
                  + "On Android 8:\n"
                  + "1. Open CoreDPC Settings -> Export Backup JSON to save your config.\n"
                  + "2. Clear Device Owner in Settings.\n"
                  + "3. Run the updated setup.bat / setup.sh (or ADB setup) to install com.blockerlab.coredpc.\n"
                  + "4. Import your saved Backup JSON.")
          .setPositiveButton(android.R.string.ok, null)
          .show();
      return;
    }

    boolean newInstalled =
        SelfControlManager.isPackageInstalled(activity, CoreDpcBuildConfig.TARGET_PACKAGE_NAME);
    boolean sameCert =
        newInstalled
            && SelfControlManager.isSameDeveloperSignedPackage(
                activity, CoreDpcBuildConfig.TARGET_PACKAGE_NAME);

    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();
    if (newInstalled && sameCert) {
      items.add(
          new SelfControlDialogUi.ActionItem(
              "⚡ Transfer Ownership Now (Recommended)",
              CoreDpcBuildConfig.TARGET_PACKAGE_NAME + " is installed & signature-verified",
              false,
              () -> executeVerifiedTransferFromUi(activity)));
    } else if (newInstalled) {
      items.add(
          new SelfControlDialogUi.ActionItem(
              "⚠️ Signature Mismatch on Installed Target",
              CoreDpcBuildConfig.TARGET_PACKAGE_NAME + " uses a different signing key — reinstall official release first",
              false,
              () -> startAutoMigrationDownload(activity, false)));
    } else {
      items.add(
          new SelfControlDialogUi.ActionItem(
              "🚀 Migrate Automatically (Direct GitLab Build)",
              "Downloads & installs com.blockerlab.coredpc silently, then transfers ownership & locks",
              false,
              () -> startAutoMigrationDownload(activity, false)));
      items.add(
          new SelfControlDialogUi.ActionItem(
              "📦 Migrate Automatically (F-Droid / IzzyOnDroid Build)",
              "Same policies & transfer, with in-app self-updater disabled for IzzyOnDroid users",
              false,
              () -> startAutoMigrationDownload(activity, true)));
    }
    items.add(
        new SelfControlDialogUi.ActionItem(
            "🔄 Check if I Already Installed New CoreDPC",
            "Re-check for com.blockerlab.coredpc (e.g., after installing via IzzyOnDroid / Neo Store)",
            false,
            () -> {
              if (!SelfControlManager.isPackageInstalled(
                  activity, CoreDpcBuildConfig.TARGET_PACKAGE_NAME)) {
                Toast.makeText(
                        activity,
                        CoreDpcBuildConfig.TARGET_PACKAGE_NAME + " is not installed yet.",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              if (!SelfControlManager.isSameDeveloperSignedPackage(
                  activity, CoreDpcBuildConfig.TARGET_PACKAGE_NAME)) {
                new AlertDialog.Builder(activity)
                    .setTitle("Signing Certificate Mismatch")
                    .setMessage(
                        "The installed "
                            + CoreDpcBuildConfig.TARGET_PACKAGE_NAME
                            + " does not match this APK's release signing key. Install the official release or build before transferring.")
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
                return;
              }
              executeVerifiedTransferFromUi(activity);
            }));
    items.add(
        new SelfControlDialogUi.ActionItem(
            "💻 Migrate via PC (setup.bat / setup.sh)",
            "Plug into your computer and run the updated setup script",
            false,
            () ->
                new AlertDialog.Builder(activity)
                    .setTitle("Migrate via PC CLI (setup.bat / setup.sh)")
                    .setMessage(
                        "1. Connect your phone via USB or Wireless Debugging.\n"
                            + "2. Run setup.bat (Windows) or ./setup.sh (macOS / Linux) from CoreDPC.\n"
                            + "3. The script detects legacy com.afwsamples.testdpc automatically, grants WRITE_SECURE_SETTINGS to com.blockerlab.coredpc, triggers this transfer with zero wipe, swaps Accessibility, and cleans up the old app.")
                    .setPositiveButton(android.R.string.ok, null)
                    .show()));

    SelfControlDialogUi.showActionMenuDialog(
        activity,
        "Upgrade to com.blockerlab.coredpc",
        "Your policies, blocklists, cooldowns, and active locks stay intact across transfer.",
        null,
        false,
        items,
        "Later");
  }

  private void startAutoMigrationDownload(Activity activity, boolean preferFdroid) {
    if (!isAdded() || activity == null || activity.isFinishing()) {
      return;
    }
    final ProgressDialog progress = new ProgressDialog(activity);
    progress.setTitle("Upgrading CoreDPC");
    progress.setMessage("Checking GitLab release for com.blockerlab.coredpc…");
    progress.setProgressStyle(ProgressDialog.STYLE_SPINNER);
    progress.setCancelable(false);
    progress.show();

    GitHubUpdateManager.checkForMigrationRelease(
        activity,
        preferFdroid,
        new GitHubUpdateManager.CheckCallback() {
          @Override
          public void onSuccess(GitHubUpdateManager.ReleaseInfo release) {
            if (!isAdded() || activity.isFinishing()) {
              progress.dismiss();
              return;
            }
            if (release == null || TextUtils.isEmpty(release.downloadUrl)) {
              progress.dismiss();
              Toast.makeText(
                      activity,
                      "Could not find new CoreDPC APK in latest release.",
                      Toast.LENGTH_LONG)
                  .show();
              return;
            }
            progress.setMessage("Downloading " + (release.apkFileName != null ? release.apkFileName : "CoreDPC") + "…");
            GitHubUpdateManager.downloadUpdateForMigration(
                activity,
                release,
                new GitHubUpdateManager.DownloadCallback() {
                  @Override
                  public void onProgress(int percent, long downloadedBytes, long totalBytes) {
                    if (isAdded() && !activity.isFinishing()) {
                      progress.setMessage(
                          String.format(
                              Locale.ROOT,
                              "Downloading com.blockerlab.coredpc… %d%%",
                              percent));
                    }
                  }

                  @Override
                  public void onSuccess(File downloadedApk) {
                    if (!isAdded() || activity.isFinishing()) {
                      progress.dismiss();
                      return;
                    }
                    progress.setMessage("Verifying signature & installing side-by-side…");
                    GitHubUpdateManager.installNewPackageForMigration(
                        activity,
                        downloadedApk,
                        new GitHubUpdateManager.InstallCallback() {
                          @Override
                          public void onSuccess() {
                            progress.dismiss();
                            if (!isAdded() || activity.isFinishing()) {
                              return;
                            }
                            executeVerifiedTransferFromUi(activity);
                          }

                          @Override
                          public void onError(String error) {
                            progress.dismiss();
                            if (isAdded() && !activity.isFinishing()) {
                              new AlertDialog.Builder(activity)
                                  .setTitle("Migration Install Failed")
                                  .setMessage(error)
                                  .setPositiveButton(android.R.string.ok, null)
                                  .show();
                            }
                          }
                        });
                  }

                  @Override
                  public void onError(String error) {
                    progress.dismiss();
                    if (isAdded() && !activity.isFinishing()) {
                      new AlertDialog.Builder(activity)
                          .setTitle("Migration Download Failed")
                          .setMessage(error)
                          .setPositiveButton(android.R.string.ok, null)
                          .show();
                    }
                  }
                });
          }

          @Override
          public void onError(String error) {
            progress.dismiss();
            if (isAdded() && !activity.isFinishing()) {
              new AlertDialog.Builder(activity)
                  .setTitle("Release Lookup Failed")
                  .setMessage(error)
                  .setPositiveButton(android.R.string.ok, null)
                  .show();
            }
          }
        });
  }

  private void executeVerifiedTransferFromUi(Activity activity) {
    if (!isAdded() || activity == null || activity.isFinishing()
        || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      return;
    }
    SelfControlManager.MigrationTransferResult res =
        SelfControlManager.executeVerifiedMigrationTransfer(activity);
    if (!res.success) {
      new AlertDialog.Builder(activity)
          .setTitle(res.payloadTooLarge ? "Config Too Large for Automatic Bundle" : "Transfer Failed")
          .setMessage(res.errorMessage)
          .setPositiveButton(android.R.string.ok, null)
          .show();
      return;
    }

    refreshAllCards();
    Intent launchNew = new Intent();
    launchNew.setClassName(
        CoreDpcBuildConfig.TARGET_PACKAGE_NAME, PolicyManagementActivity.class.getName());
    launchNew.addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    launchNew.putExtra(
        PolicyManagementActivity.EXTRA_QUICK_ACTION,
        PolicyManagementActivity.QUICK_ACTION_OPEN_POST_MIGRATION);
    try {
      activity.startActivity(launchNew);
      Toast.makeText(
              activity,
              "Ownership transferred to " + CoreDpcBuildConfig.TARGET_PACKAGE_NAME + "!",
              Toast.LENGTH_LONG)
          .show();
      activity.finish();
    } catch (Exception e) {
      new AlertDialog.Builder(activity)
          .setTitle("Transfer Complete")
          .setMessage(
              "Device Owner transferred to CoreDPC ("
                  + CoreDpcBuildConfig.TARGET_PACKAGE_NAME
                  + "). Please open the new CoreDPC app to finish setup and uninstall this legacy copy.")
          .setPositiveButton(android.R.string.ok, null)
          .show();
    }
  }

  private void showPostMigrationChecklistDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    boolean isOwner = Util.isDeviceOwner(activity) || Util.isProfileOwner(activity);
    boolean a11yOk = SelfControlManager.isAccessibilityGuardServiceRunning(activity);
    boolean usageOk = SelfControlManager.hasUsageStatsPermission(activity);
    boolean wssOk = SelfControlManager.hasWriteSecureSettingsPermission(activity);
    boolean legacyInstalled =
        SelfControlManager.isPackageInstalled(activity, CoreDpcBuildConfig.LEGACY_PACKAGE_NAME);

    List<SelfControlDialogUi.ActionItem> items = new ArrayList<>();
    items.add(
        new SelfControlDialogUi.ActionItem(
            (isOwner ? "✅ " : "⚠️ ")
                + "Device Owner: "
                + activity.getPackageName(),
            isOwner
                ? "Policies, blocklists, schedules & active locks transferred"
                : "Not currently owner",
            false,
            () -> {}));
    items.add(
        new SelfControlDialogUi.ActionItem(
            (a11yOk ? "✅ " : "⚠️ ") + "Accessibility Screen Guard",
            a11yOk
                ? "Running cleanly on new CoreDPC"
                : "Tap to enable CoreDPC in Android Accessibility Settings",
            false,
            () -> {
              try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
              } catch (Exception e) {
                Toast.makeText(activity, "Open Settings -> Accessibility -> CoreDPC", Toast.LENGTH_LONG)
                    .show();
              }
            }));
    items.add(
        new SelfControlDialogUi.ActionItem(
            (usageOk ? "✅ " : "⚠️ ") + "Usage Access (Quotas & Banking Guard)",
            usageOk ? "Granted" : "Tap to grant Usage Access to CoreDPC",
            false,
            () -> {
              try {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
              } catch (Exception e) {
                Toast.makeText(activity, "Open Settings -> Apps -> Usage access", Toast.LENGTH_LONG)
                    .show();
              }
            }));
    items.add(
        new SelfControlDialogUi.ActionItem(
            (wssOk ? "✅ " : "ℹ️ ") + "PC / ADB Auto-Recovery (WRITE_SECURE_SETTINGS)",
            wssOk
                ? "Granted on new package ID"
                : "Optional — Android doesn't carry ADB grants across package IDs. Tap to copy ADB 1-liner (or plug into PC & run setup.bat / setup.sh).",
            false,
            () -> {
              String pkg = activity.getPackageName();
              String cmd =
                  "adb shell \"pm grant "
                      + pkg
                      + " android.permission.WRITE_SECURE_SETTINGS && appops set "
                      + pkg
                      + " GET_USAGE_STATS allow\"";
              try {
                ClipboardManager cm =
                    (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                  cm.setPrimaryClip(ClipData.newPlainText("CoreDPC ADB Grants", cmd));
                }
              } catch (Exception ignored) {
              }
              new AlertDialog.Builder(activity)
                  .setTitle("Re-grant ADB Permissions (Copied!)")
                  .setMessage(
                      "Run either option below on your computer (command copied to clipboard):\n\n"
                          + "Option A (Fastest): Plug phone in and run updated setup.bat / setup.sh.\n\n"
                          + "Option B (Manual 1-liner):\n"
                          + cmd)
                  .setPositiveButton(android.R.string.ok, null)
                  .show();
            }));
    if (legacyInstalled && isOwner) {
      items.add(
          new SelfControlDialogUi.ActionItem(
              "🗑️ Uninstall Legacy CoreDPC (" + CoreDpcBuildConfig.LEGACY_PACKAGE_NAME + ")",
              "Remove the old com.afwsamples.testdpc icon cleanly",
              false,
              () -> {
                try {
                  PackageInstallationUtils.uninstallPackage(
                      activity, CoreDpcBuildConfig.LEGACY_PACKAGE_NAME);
                  Toast.makeText(
                          activity,
                          "Requested silent uninstall of legacy CoreDPC…",
                          Toast.LENGTH_SHORT)
                      .show();
                  mUiHandler.postDelayed(this::refreshAllCards, 1200L);
                } catch (Exception e) {
                  Toast.makeText(
                          activity,
                          "Uninstall failed: " + e.getMessage(),
                          Toast.LENGTH_LONG)
                      .show();
                }
              }));
    }
    items.add(
        new SelfControlDialogUi.ActionItem(
            "✓ Dismiss Checklist",
            legacyInstalled
                ? "You can also uninstall legacy com.afwsamples.testdpc later"
                : "Everything is complete",
            false,
            () -> {
              SelfControlManager.dismissPostMigrationChecklist(activity);
              refreshAllCards();
            }));

    SelfControlDialogUi.showActionMenuDialog(
        activity,
        "Post-Migration Checklist",
        SelfControlManager.didLegacyHaveWriteSecureSettings(activity) && !wssOk
            ? "Note: Your old install had WRITE_SECURE_SETTINGS. Run setup.bat / setup.sh or the copied ADB 1-liner to re-grant it on com.blockerlab.coredpc."
            : "Verify everything is active on com.blockerlab.coredpc:",
        null,
        false,
        items,
        "Close");
  }

  private void refreshLiveCards() {
    Activity activity = getActivity();
    if (activity == null || !isAdded()) {
      return;
    }
    long now = System.currentTimeMillis();
    List<SelfControlManager.PendingChange> pending =
        SelfControlManager.getPendingChanges(activity);
    if (pending.isEmpty()) {
      mPendingCard.setVisibility(View.GONE);
    } else {
      mPendingCard.setVisibility(View.VISIBLE);
      int readyCount = 0;
      long soonestUnlock = Long.MAX_VALUE;
      SelfControlManager.PendingChange earliest = pending.get(0);
      for (SelfControlManager.PendingChange pc : pending) {
        if (pc.isReady(now)) {
          readyCount++;
        } else if (pc.readyAtMillis < soonestUnlock) {
          soonestUnlock = pc.readyAtMillis;
        }
        if (pc.readyAtMillis < earliest.readyAtMillis) {
          earliest = pc;
        }
      }
      String detail = SelfControlManager.formatPendingChangeInlineSummary(activity, earliest);
      String detailSuffix = !TextUtils.isEmpty(detail) ? (" (" + detail + ")") : "";
      mPendingTitle.setText("⏳ " + pending.size() + " Pending Change(s) — Tap to Review");
      if (readyCount > 0) {
        mPendingDetails.setText(
            "✅ " + readyCount + " ready — " + earliest.displayTitle + detailSuffix);
      } else {
        mPendingDetails.setText(
            "Next in "
                + formatCountdown(soonestUnlock - now)
                + ": "
                + earliest.displayTitle
                + detailSuffix);
      }
    }

    if (mAppInboxCard != null) {
      List<AppInboxHelper.InboxEntry> unreviewed =
          SelfControlManager.getAppInboxEntries(activity, false);
      if (unreviewed.isEmpty()) {
        mAppInboxCard.setVisibility(View.GONE);
      } else {
        mAppInboxCard.setVisibility(View.VISIBLE);
        AppInboxHelper.InboxEntry latest = unreviewed.get(0);
        String badge;
        if (AppInboxHelper.STATUS_NEW_BROWSER_BLOCKED.equals(latest.status)) {
          badge = "New Browser Blocked";
        } else if (AppInboxHelper.STATUS_NEW_APP_SUSPENDED.equals(latest.status)) {
          badge = "Suspended New App";
        } else {
          badge =
              latest.blockedHits > 0
                  ? ("In-App Browser Blocked • ×" + latest.blockedHits)
                  : "In-App Browser Blocked";
        }
        mAppInboxTitle.setText(
            "📥 App Inbox • " + unreviewed.size() + " app(s) to review");
        mAppInboxDetails.setText(latest.appLabel + " — " + badge + " (Tap to allow or dismiss)");
      }
    }

    boolean panicActive = SelfControlManager.isPanicLockActive(activity);
    boolean kioskActive = SelfControlManager.isKioskSessionActive(activity);
    if (!panicActive && !kioskActive) {
      mFocusMiniCard.setVisibility(View.GONE);
    } else {
      mFocusMiniCard.setVisibility(View.VISIBLE);
      if (kioskActive) {
        long rem = Math.max(0L, SelfControlManager.getKioskEndMillis(activity) - now);
        mFocusMiniText.setText("📌 Kiosk Pinning Active — " + formatCountdown(rem) + " left (Tap to manage)");
      } else {
        long rem = Math.max(0L, SelfControlManager.getPanicLockEndMillis(activity) - now);
        mFocusMiniText.setText("🔒 Focus Lockdown Active — " + formatCountdown(rem) + " left (Tap to manage)");
      }
    }
  }

  private static String formatCountdown(long millis) {
    long totalSec = Math.max(0L, millis / 1000L);
    long hrs = TimeUnit.SECONDS.toHours(totalSec);
    long mins = TimeUnit.SECONDS.toMinutes(totalSec) % 60;
    long secs = totalSec % 60;
    if (hrs > 0) {
      return hrs + "h " + mins + "m " + secs + "s";
    }
    return mins + "m " + secs + "s";
  }

  private int dp(int val) {
    return (int) (val * mDensity);
  }

  private LinearLayout createCardContainer(Activity activity) {
    return createTintedCardContainer(
        activity,
        mIsDarkTheme ? 0xFF1E293B : Color.WHITE,
        mIsDarkTheme ? 0xFF334155 : 0xFFE2E8F0);
  }

  private LinearLayout createTintedCardContainer(
      Activity activity, int fillColor, int strokeColor) {
    LinearLayout card = new LinearLayout(activity);
    card.setOrientation(LinearLayout.VERTICAL);
    applyCardStyle(card, fillColor, strokeColor);
    card.setElevation(dp(1));
    int p = dp(14);
    card.setPadding(p, p, p, p);
    return card;
  }

  private void applyCardStyle(LinearLayout card, int fillColor, int strokeColor) {
    if (card == null) {
      return;
    }
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(fillColor);
    bg.setCornerRadius(dp(12));
    bg.setStroke(Math.max(1, dp(1)), strokeColor);
    card.setBackground(bg);
  }

  private LinearLayout.LayoutParams cardParams() {
    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(10);
    return lp;
  }

  private TextView createTitleTv(Activity activity, float sizeSp, int color) {
    TextView tv = new TextView(activity);
    tv.setTextSize(sizeSp);
    tv.setTypeface(null, Typeface.BOLD);
    tv.setTextColor(color);
    return tv;
  }

  private TextView createBodyTv(Activity activity, float sizeSp, int color) {
    TextView tv = new TextView(activity);
    tv.setTextSize(sizeSp);
    tv.setTextColor(color);
    return tv;
  }

  private Button createSubtleButton(Activity activity, String label) {
    Button btn = new Button(activity);
    btn.setAllCaps(false);
    btn.setText(label);
    return btn;
  }

  private LinearLayout createHorizontalRow(Activity activity) {
    LinearLayout row = new LinearLayout(activity);
    row.setOrientation(LinearLayout.HORIZONTAL);
    return row;
  }

  private void addQuickActionTile(
      Activity activity,
      LinearLayout row,
      String title,
      String subtitle,
      View.OnClickListener clickListener) {
    LinearLayout tile = new LinearLayout(activity);
    tile.setOrientation(LinearLayout.VERTICAL);
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(mIsDarkTheme ? 0xFF0F172A : 0xFFF8FAFC);
    bg.setCornerRadius(dp(10));
    bg.setStroke(Math.max(1, dp(1)), mIsDarkTheme ? 0xFF334155 : 0xFFE2E8F0);
    tile.setBackground(bg);
    tile.setPadding(dp(12), dp(10), dp(12), dp(10));
    tile.setOnClickListener(clickListener);

    TextView t = createTitleTv(activity, 13.5f, mIsDarkTheme ? 0xFFF8FAFC : 0xFF0F172A);
    t.setText(title);
    TextView s = createBodyTv(activity, 11.5f, mIsDarkTheme ? 0xFF94A3B8 : 0xFF64748B);
    s.setText(subtitle);
    s.setPadding(0, dp(2), 0, 0);
    tile.addView(t);
    tile.addView(s);

    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    if (row.getChildCount() == 0) {
      lp.setMarginEnd(dp(8));
    }
    row.addView(tile, lp);
  }
}
