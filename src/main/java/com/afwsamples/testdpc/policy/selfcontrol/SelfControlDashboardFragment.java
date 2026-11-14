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
import android.app.Fragment;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
import com.afwsamples.testdpc.PolicyManagementActivity;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.Util;
import java.util.List;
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

  private LinearLayout mFocusMiniCard;
  private TextView mFocusMiniText;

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

    ScrollView scroll = new ScrollView(activity);
    scroll.setBackgroundColor(0xFFF1F5F9);
    scroll.setFillViewport(true);

    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = dp(14);
    root.setPadding(pad, pad, pad, pad);
    scroll.addView(root);

    // 1. Live Shield Health Hero Card
    mHealthCard = createCardContainer(activity);
    mHealthTitle = createTitleTv(activity, 17f, 0xFF0F172A);
    mHealthDetails = createBodyTv(activity, 13f, 0xFF475569);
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
    mAuthorityGuideCard = createTintedCardContainer(activity, 0xFFEFF6FF, 0xFFBFDBFE);
    mAuthorityGuideTitle = createTitleTv(activity, 15f, 0xFF1E3A8A);
    mAuthorityGuideDetails = createBodyTv(activity, 12.5f, 0xFF1E40AF);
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
    mPendingCard = createTintedCardContainer(activity, 0xFFFFFBEB, 0xFFFDE68A);
    mPendingTitle = createTitleTv(activity, 15f, 0xFF92400E);
    mPendingDetails = createBodyTv(activity, 13f, 0xFF78350F);
    mPendingDetails.setPadding(0, dp(3), 0, 0);
    mPendingCard.addView(mPendingTitle);
    mPendingCard.addView(mPendingDetails);
    mPendingCard.setOnClickListener(
        v ->
            SelfControlFragment.showPendingChangesListDialog(
                getActivity(), this::refreshAllCards));
    root.addView(mPendingCard, cardParams());

    // 4. Running Focus / Kiosk Mini Card (visible only when active)
    mFocusMiniCard = createTintedCardContainer(activity, 0xFFEEF2FF, 0xFFC7D2FE);
    mFocusMiniText = createTitleTv(activity, 14f, 0xFF312E81);
    mFocusMiniCard.addView(mFocusMiniText);
    mFocusMiniCard.setOnClickListener(
        v -> {
          if (getActivity() instanceof PolicyManagementActivity) {
            ((PolicyManagementActivity) getActivity()).switchToFocusTab();
          }
        });
    root.addView(mFocusMiniCard, cardParams());

    // 5. Quick Actions 2x2 Grid
    LinearLayout actionsCard = createCardContainer(activity);
    TextView actionsHeader = createTitleTv(activity, 15f, 0xFF0F172A);
    actionsHeader.setText("Quick Actions");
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

    LinearLayout qaRow2 = createHorizontalRow(activity);
    LinearLayout.LayoutParams qa2Lp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    qa2Lp.topMargin = dp(8);
    addQuickActionTile(
        activity,
        qaRow2,
        "📋 Blocked Log",
        "Inspect & whitelist",
        v -> {
          if (getActivity() instanceof PolicyManagementActivity) {
            ((PolicyManagementActivity) getActivity()).openBlockedLogFromAnywhere();
          }
        });
    addQuickActionTile(
        activity,
        qaRow2,
        "⏱️ Focus Now",
        "Timers & Kiosk mode",
        v -> {
          if (getActivity() instanceof PolicyManagementActivity) {
            ((PolicyManagementActivity) getActivity()).switchToFocusTab();
          }
        });
    actionsCard.addView(qaRow2, qa2Lp);
    root.addView(actionsCard, cardParams());

    // 6. All Shields Navigation Card
    Button allShieldsBtn = new Button(activity);
    allShieldsBtn.setAllCaps(false);
    allShieldsBtn.setText("🛡️ Open All Shields & Fine-Tuning →");
    allShieldsBtn.setTextSize(14f);
    allShieldsBtn.setTypeface(null, Typeface.BOLD);
    allShieldsBtn.setTextColor(Color.WHITE);
    GradientDrawable btnBg = new GradientDrawable();
    btnBg.setColor(0xFF3367D6);
    btnBg.setCornerRadius(dp(12));
    allShieldsBtn.setBackground(btnBg);
    allShieldsBtn.setPadding(dp(16), dp(14), dp(16), dp(14));
    allShieldsBtn.setOnClickListener(
        v -> {
          if (getActivity() instanceof PolicyManagementActivity) {
            ((PolicyManagementActivity) getActivity()).switchToPoliciesTab();
          }
        });
    root.addView(allShieldsBtn, cardParams());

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
      applyCardStyle(mHealthCard, Color.WHITE, 0xFFE2E8F0);
      mHealthTitle.setTextColor(0xFF0F172A);
      mHealthTitle.setText("⚙️ Ready for Setup");
      mHealthDetails.setText(
          "Mode: "
              + authShort
              + "\nNo filters active yet. Tap 📖 App Tour & Setup below to understand every tool and pick a starter setup.\n• VPN Slot: Left Free for Your Apps");
      mHealthFixBtn.setVisibility(View.GONE);
    } else if (!a11yRunning) {
      applyCardStyle(mHealthCard, 0xFFFEFCE8, 0xFFFACC15);
      mHealthTitle.setTextColor(0xFF854D0E);
      mHealthTitle.setText("🟡 Shields Partial — Accessibility Off");
      mHealthDetails.setText(
          "Enterprise Browser & OS filters stay enforced ("
              + authShort
              + "), while on-screen keyword, Safe Mode prompt, and element blocking needs Accessibility Guard.");
      mHealthFixBtn.setVisibility(View.VISIBLE);
    } else {
      if (delayMin == 0) {
        applyCardStyle(mHealthCard, 0xFFFFFBEB, 0xFFF59E0B);
        mHealthTitle.setTextColor(0xFF92400E);
        mHealthTitle.setText("⚠️ Protection Active (0m Cooldown)");
      } else {
        applyCardStyle(mHealthCard, 0xFFF0FDF4, 0xFF86EFAC);
        mHealthTitle.setTextColor(0xFF065F46);
        mHealthTitle.setText("✅ Protection Active");
      }
      String cooldownStr =
          delayMin == 0
              ? "0m Testing Mode — Tap Cooldown on Shields to lock"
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

    refreshLiveCards();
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
      for (SelfControlManager.PendingChange pc : pending) {
        if (pc.isReady(now)) {
          readyCount++;
        } else if (pc.readyAtMillis < soonestUnlock) {
          soonestUnlock = pc.readyAtMillis;
        }
      }
      mPendingTitle.setText("⏳ " + pending.size() + " Pending Change(s) — Tap to Review");
      if (readyCount > 0) {
        mPendingDetails.setText("✅ " + readyCount + " ready to Apply or Cancel now");
      } else {
        mPendingDetails.setText(
            "Next unlocks in " + formatCountdown(soonestUnlock - now));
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
    return createTintedCardContainer(activity, Color.WHITE, 0xFFE2E8F0);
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

  private TextView createStatChip(Activity activity, LinearLayout parent) {
    TextView tv = new TextView(activity);
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(0xFFF8FAFC);
    bg.setCornerRadius(dp(8));
    bg.setStroke(Math.max(1, dp(1)), 0xFFE2E8F0);
    tv.setBackground(bg);
    tv.setPadding(dp(10), dp(8), dp(10), dp(8));
    tv.setTextSize(12.5f);
    tv.setTextColor(0xFF1E293B);
    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    if (parent.getChildCount() == 0) {
      lp.rightMargin = dp(6);
    }
    parent.addView(tv, lp);
    return tv;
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
    bg.setColor(0xFFF8FAFC);
    bg.setCornerRadius(dp(10));
    bg.setStroke(Math.max(1, dp(1)), 0xFFE2E8F0);
    tile.setBackground(bg);
    tile.setPadding(dp(12), dp(10), dp(12), dp(10));
    tile.setOnClickListener(clickListener);

    TextView t = createTitleTv(activity, 13.5f, 0xFF0F172A);
    t.setText(title);
    TextView s = createBodyTv(activity, 11.5f, 0xFF64748B);
    s.setText(subtitle);
    s.setPadding(0, dp(2), 0, 0);
    tile.addView(t);
    tile.addView(s);

    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    if (row.getChildCount() == 0) {
      lp.rightMargin = dp(8);
    }
    row.addView(tile, lp);
  }
}
