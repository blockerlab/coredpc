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

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

/**
 * uBlock Origin–inspired interactive visual element picker and DOM/hierarchy fine-tuner rendered
 * via {@link WindowManager.LayoutParams#TYPE_ACCESSIBILITY_OVERLAY}. Works across both browser
 * webpages and native Android apps without forwarding the inspection tap to underlying controls.
 */
final class SmartElementPickerOverlay {

  private static final String TAG = "SmartElementPicker";

  private static final String[] ELEMENT_PICKER_ACTIONS = {
    SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH,
    SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD,
    SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB,
    SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_HOME
  };

  private static final String[] ELEMENT_PICKER_ACTION_LABELS = {
    "🟠 Orange Trap Box (Recommended)",
    "🔒 Red Box (Shield Element Only)",
    "🛑 Block Whole Page (Close Tab / Back)",
    "⛔ Block Whole Page (Go Home + Lockout)"
  };

  private static final String[] SWITCH_PICKER_ACTIONS = {
    SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON,
    SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_OFF,
    SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH,
    SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD
  };

  private static final String[] SWITCH_PICKER_ACTION_LABELS = {
    "🔒+🔄 Lock Switch ON",
    "🔒+🔄 Lock Switch OFF",
    "🟠 Orange Trap Box (Punish Tap)",
    "🔒 Red Box Only (Freeze As-Is)"
  };

  private static final class HitCandidate {
    final AccessibilityNodeInfo node;
    final Rect bounds;
    final double score;
    final int depth;

    HitCandidate(AccessibilityNodeInfo node, Rect bounds, double score, int depth) {
      this.node = node;
      this.bounds = bounds;
      this.score = score;
      this.depth = depth;
    }
  }

  private final SelfControlAccessibilityService mService;
  private final Handler mHandler = new Handler(Looper.getMainLooper());

  private WindowManager mWindowManager;
  private View mPillView;
  private WindowManager.LayoutParams mPillLp;
  private View mAimView;
  private FrameLayout mHighlightContainer;
  private View mHighlightBox;
  private View mPanelView;
  private WindowManager.LayoutParams mPanelLp;

  // Panel controls updated live when sliding up/down the element hierarchy
  private TextView mScopeTv;
  private TextView mTargetTitleTv;
  private TextView mMatchDetailsTv;
  private TextView mDepthTv;
  private SeekBar mDepthSeekBar;
  private TextView mModeCycleBtn;
  private TextView mQuickBlockPageBtn;
  private TextView mModeHelpTv;

  private final List<AccessibilityNodeInfo> mChain = new ArrayList<>();
  private String mTargetPackage = "";
  private String mBrowserHost = "";
  private int mSelectedIndex = 0;
  private int mSelectedActionIndex = 0;
  private boolean mCurrentDraftIsCheckable = false;
  private JSONObject mCurrentDraftJson;
  private boolean mActive = false;

  SmartElementPickerOverlay(SelfControlAccessibilityService service) {
    mService = service;
  }

  boolean isActive() {
    return mActive;
  }

  void start() {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mHandler.post(this::start);
      return;
    }
    stop();
    mWindowManager = (WindowManager) mService.getSystemService(Context.WINDOW_SERVICE);
    if (mWindowManager == null) {
      return;
    }
    mActive = true;
    showBrowsingPill();
  }

  void stop() {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mHandler.post(this::stop);
      return;
    }
    mHandler.removeCallbacksAndMessages(null);
    mActive = false;
    removeOverlayView(mPillView);
    mPillView = null;
    mPillLp = null;
    removeOverlayView(mAimView);
    mAimView = null;
    removeOverlayView(mHighlightContainer);
    mHighlightContainer = null;
    mHighlightBox = null;
    removeOverlayView(mPanelView);
    mPanelView = null;
    mPanelLp = null;
    clearSelectionChain();
    mCurrentDraftJson = null;
  }

  void onConfigurationChanged() {
    if (!mActive || mWindowManager == null) {
      return;
    }
    DisplayMetrics dm = mService.getResources().getDisplayMetrics();
    if (mPillView != null && mPillLp != null) {
      int pillW = mPillView.getWidth() > 0 ? mPillView.getWidth() : dp(180);
      int pillH = mPillView.getHeight() > 0 ? mPillView.getHeight() : dp(48);
      int maxX = Math.max(0, dm.widthPixels - pillW);
      int maxY = Math.max(0, dm.heightPixels - pillH);
      mPillLp.x = Math.max(0, Math.min(maxX, mPillLp.x));
      mPillLp.y = Math.max(0, Math.min(maxY, mPillLp.y));
      try {
        mWindowManager.updateViewLayout(mPillView, mPillLp);
      } catch (Exception ignored) {
      }
    }
    if (mPanelView != null && mPanelLp != null) {
      mPanelLp.width = Math.max(dp(280), dm.widthPixels - dp(20));
      try {
        mWindowManager.updateViewLayout(mPanelView, mPanelLp);
      } catch (Exception ignored) {
      }
    }
    if (!mChain.isEmpty() && mSelectedIndex >= 0 && mSelectedIndex < mChain.size()) {
      AccessibilityNodeInfo node = mChain.get(mSelectedIndex);
      if (node != null) {
        try {
          node.refresh();
          Rect rect = new Rect();
          node.getBoundsInScreen(rect);
          updateHighlightBoxBounds(rect);
        } catch (Exception ignored) {
        }
      }
    }
  }

  private void removeOverlayView(View v) {
    if (v != null && mWindowManager != null) {
      try {
        mWindowManager.removeViewImmediate(v);
      } catch (Exception ignored) {
      }
    }
  }

  private void clearSelectionChain() {
    for (AccessibilityNodeInfo n : mChain) {
      if (n != null) {
        try {
          n.recycle();
        } catch (Exception ignored) {
        }
      }
    }
    mChain.clear();
    mSelectedIndex = 0;
  }

  private void showBrowsingPill() {
    removeOverlayView(mAimView);
    mAimView = null;
    removeOverlayView(mHighlightContainer);
    mHighlightContainer = null;
    mHighlightBox = null;
    removeOverlayView(mPanelView);
    mPanelView = null;
    clearSelectionChain();

    if (mPillView != null) {
      return;
    }
    DisplayMetrics dm = mService.getResources().getDisplayMetrics();

    LinearLayout pill = new LinearLayout(mService);
    pill.setOrientation(LinearLayout.HORIZONTAL);
    pill.setGravity(Gravity.CENTER_VERTICAL);
    pill.setPadding(dp(12), dp(8), dp(10), dp(8));
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(0xEE0F172A);
    bg.setCornerRadius(dp(24));
    bg.setStroke(dp(2), 0xFF38BDF8);
    pill.setBackground(bg);
    pill.setElevation(dp(8));

    TextView pickBtn = new TextView(mService);
    pickBtn.setText("🎯 Pick Element");
    pickBtn.setTextColor(0xFFF8FAFC);
    pickBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
    pickBtn.setTypeface(Typeface.DEFAULT_BOLD);
    pickBtn.setPadding(dp(4), dp(2), dp(10), dp(2));
    pill.addView(pickBtn);

    TextView closeBtn = new TextView(mService);
    closeBtn.setText("✕");
    closeBtn.setTextColor(0xFF94A3B8);
    closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
    closeBtn.setTypeface(Typeface.DEFAULT_BOLD);
    closeBtn.setPadding(dp(8), dp(2), dp(6), dp(2));
    closeBtn.setOnClickListener(v -> stop());
    pill.addView(closeBtn);

    mPillLp =
        new WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT);
    mPillLp.gravity = Gravity.TOP | Gravity.START;
    mPillLp.x = Math.max(dp(12), dm.widthPixels - dp(195));
    mPillLp.y = dp(90);

    // Drag to reposition OR tap "Pick Element" to enter aiming mode
    pickBtn.setOnTouchListener(
        new View.OnTouchListener() {
          private float downRawX;
          private float downRawY;
          private int startX;
          private int startY;
          private boolean dragged;

          @Override
          public boolean onTouch(View v, MotionEvent event) {
            if (mPillLp == null || mPillView == null) {
              return false;
            }
            switch (event.getActionMasked()) {
              case MotionEvent.ACTION_DOWN:
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                startX = mPillLp.x;
                startY = mPillLp.y;
                dragged = false;
                return true;
              case MotionEvent.ACTION_MOVE:
                int dx = (int) (event.getRawX() - downRawX);
                int dy = (int) (event.getRawY() - downRawY);
                if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                  dragged = true;
                  DisplayMetrics curDm = mService.getResources().getDisplayMetrics();
                  int pillW =
                      mPillView.getWidth() > 0 ? mPillView.getWidth() : v.getWidth();
                  int pillH =
                      mPillView.getHeight() > 0 ? mPillView.getHeight() : v.getHeight();
                  int maxX = Math.max(0, curDm.widthPixels - pillW);
                  int maxY = Math.max(0, curDm.heightPixels - pillH);
                  mPillLp.x = Math.max(0, Math.min(maxX, startX + dx));
                  mPillLp.y = Math.max(0, Math.min(maxY, startY + dy));
                  try {
                    mWindowManager.updateViewLayout(mPillView, mPillLp);
                  } catch (Exception ignored) {
                  }
                }
                return true;
              case MotionEvent.ACTION_UP:
                if (!dragged) {
                  enterAimingMode();
                }
                return true;
              default:
                return false;
            }
          }
        });

    try {
      mWindowManager.addView(pill, mPillLp);
      mPillView = pill;
    } catch (Throwable t) {
      Log.w(TAG, "Failed attaching picker HUD pill", t);
    }
  }

  private void enterAimingMode() {
    removeOverlayView(mPillView);
    mPillView = null;
    removeOverlayView(mHighlightContainer);
    mHighlightContainer = null;
    mHighlightBox = null;
    removeOverlayView(mPanelView);
    mPanelView = null;
    clearSelectionChain();

    FrameLayout aimOverlay = new FrameLayout(mService);
    aimOverlay.setBackgroundColor(0x28000000);

    LinearLayout banner = new LinearLayout(mService);
    banner.setOrientation(LinearLayout.HORIZONTAL);
    banner.setGravity(Gravity.CENTER_VERTICAL);
    banner.setPadding(dp(14), dp(10), dp(12), dp(10));
    GradientDrawable bannerBg = new GradientDrawable();
    bannerBg.setColor(0xF00F172A);
    bannerBg.setCornerRadius(dp(14));
    bannerBg.setStroke(dp(1), 0xFFE11D48);
    banner.setBackground(bannerBg);

    TextView msg = new TextView(mService);
    msg.setText("🎯 Tap any button, switch, or webpage element to inspect");
    msg.setTextColor(0xFFF8FAFC);
    msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
    msg.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    banner.addView(msg);

    TextView cancel = new TextView(mService);
    cancel.setText("Cancel");
    cancel.setTextColor(0xFFFCA5A5);
    cancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
    cancel.setTypeface(Typeface.DEFAULT_BOLD);
    cancel.setPadding(dp(10), dp(4), dp(4), dp(4));
    cancel.setOnClickListener(v -> showBrowsingPill());
    banner.addView(cancel);

    FrameLayout.LayoutParams bannerLp =
        new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    bannerLp.gravity = Gravity.TOP;
    bannerLp.setMargins(dp(14), dp(42), dp(14), 0);
    aimOverlay.addView(banner, bannerLp);

    aimOverlay.setOnTouchListener(
        (v, event) -> {
          if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            int rawX = Math.round(event.getRawX());
            int rawY = Math.round(event.getRawY());
            handleTouchInspectAtPoint(rawX, rawY);
            return true;
          }
          return true;
        });

    WindowManager.LayoutParams lp =
        new WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
    SelfControlAccessibilityService.applyOverlayCutoutAndInsetFlags(lp);
    try {
      mWindowManager.addView(aimOverlay, lp);
      mAimView = aimOverlay;
    } catch (Throwable t) {
      Log.w(TAG, "Failed attaching aiming overlay", t);
      showBrowsingPill();
    }
  }

  private void handleTouchInspectAtPoint(int x, int y) {
    removeOverlayView(mAimView);
    mAimView = null;

    AccessibilityNodeInfo targetRoot = findTargetWindowRootAtPoint(x, y);
    if (targetRoot == null) {
      Toast.makeText(
              mService.getApplicationContext(),
              "Could not read window hierarchy here — try again.",
              Toast.LENGTH_SHORT)
          .show();
      showBrowsingPill();
      return;
    }

    try {
      String pkg =
          targetRoot.getPackageName() != null ? targetRoot.getPackageName().toString() : "";
      if (TextUtils.isEmpty(pkg) || mService.getPackageName().equals(pkg)) {
        Toast.makeText(
                mService.getApplicationContext(),
                "Switch to your target app or browser first, then pick an element.",
                Toast.LENGTH_SHORT)
            .show();
        showBrowsingPill();
        return;
      }

      Rect rootBounds = new Rect();
      targetRoot.getBoundsInScreen(rootBounds);
      boolean deepWeb = mService.isWebWindowTree(targetRoot);
      List<HitCandidate> hits = new ArrayList<>();
      collectHitNodesAtPoint(
          targetRoot,
          x,
          y,
          rootBounds,
          0,
          deepWeb ? 64 : 32,
          deepWeb ? 2200 : 650,
          new int[] {0},
          hits);

      if (hits.isEmpty()) {
        Toast.makeText(
                mService.getApplicationContext(),
                "No element detected at that point.",
                Toast.LENGTH_SHORT)
            .show();
        showBrowsingPill();
        return;
      }

      // Prefer the best-scoring deep candidate so inner labels/icons/switches under the finger are
      // always reachable via Narrower -> Wider without getting skipped by an outer wrapper bonus.
      HitCandidate best = hits.get(0);
      for (int i = 1; i < hits.size(); i++) {
        HitCandidate c = hits.get(i);
        if (c.score < best.score || (Math.abs(c.score - best.score) < 1.0 && c.depth > best.depth)) {
          best = c;
        }
      }

      buildHierarchyChain(best.node, hits);
      mTargetPackage = pkg;
      mBrowserHost =
          mService.isBrowserPackage(pkg)
              ? SelfControlAccessibilityService.extractBrowserHostFromTree(
                  targetRoot, 0, new int[] {0})
              : "";

      if (mChain.isEmpty()) {
        showBrowsingPill();
        return;
      }
      mSelectedIndex = pickSmartDefaultChainIndex();
      showFineTuneOverlays();
    } finally {
      try {
        targetRoot.recycle();
      } catch (Exception ignored) {
      }
    }
  }

  private AccessibilityNodeInfo findTargetWindowRootAtPoint(int x, int y) {
    AccessibilityNodeInfo bestRoot = null;
    try {
      List<AccessibilityWindowInfo> windows = mService.getWindows();
      if (windows != null) {
        int bestLayer = Integer.MIN_VALUE;
        for (AccessibilityWindowInfo w : windows) {
          if (w == null || w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
            continue;
          }
          Rect b = new Rect();
          w.getBoundsInScreen(b);
          if (!b.contains(x, y)) {
            continue;
          }
          AccessibilityNodeInfo r = w.getRoot();
          if (r == null) {
            continue;
          }
          String rPkg = r.getPackageName() != null ? r.getPackageName().toString() : "";
          boolean skipSelf = mService.getPackageName().equals(rPkg);
          if (skipSelf) {
            r.recycle();
            continue;
          }
          if (w.getLayer() >= bestLayer) {
            bestLayer = w.getLayer();
            if (bestRoot != null) {
              try {
                bestRoot.recycle();
              } catch (Exception ignored) {
              }
            }
            bestRoot = r;
          } else {
            r.recycle();
          }
        }
        if (bestRoot != null) {
          return bestRoot;
        }
      }
    } catch (Throwable ignored) {
      if (bestRoot != null) {
        try {
          bestRoot.recycle();
        } catch (Exception ignored2) {
        }
      }
    }
    return mService.getRootInActiveWindow();
  }

  private void collectHitNodesAtPoint(
      AccessibilityNodeInfo node,
      int x,
      int y,
      Rect windowBounds,
      int depth,
      int maxDepth,
      int maxVisited,
      int[] visited,
      List<HitCandidate> out) {
    if (node == null || depth > maxDepth || visited[0] >= maxVisited || out.size() >= 220) {
      return;
    }
    visited[0]++;
    if (!node.isVisibleToUser()) {
      return;
    }
    Rect b = new Rect();
    node.getBoundsInScreen(b);
    if (b.isEmpty() || !b.contains(x, y)) {
      return;
    }

    long area = (long) Math.max(1, b.width()) * Math.max(1, b.height());
    long winArea =
        (long) Math.max(1, windowBounds.width()) * Math.max(1, windowBounds.height());
    boolean nearlyFullWindow =
        b.width() >= (windowBounds.width() * 0.92f)
            && b.height() >= (windowBounds.height() * 0.85f);

    if (!nearlyFullWindow && b.width() >= 4 && b.height() >= 4) {
      double score = area;
      boolean hasText =
          !TextUtils.isEmpty(node.getText())
              || !TextUtils.isEmpty(node.getContentDescription())
              || (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P
                  && !TextUtils.isEmpty(node.getTooltipText()));
      boolean hasVid = !TextUtils.isEmpty(node.getViewIdResourceName());
      boolean interactive = node.isClickable() || node.isCheckable();
      if (interactive) {
        score *= 0.72;
      }
      if (hasText || hasVid) {
        score *= 0.80;
      }
      // Slight preference for deeper semantic nodes over outer wrappers of identical size
      score -= Math.min(depth * 2.0, winArea * 0.01);
      if (interactive || hasText || hasVid || out.size() < 60) {
        out.add(new HitCandidate(AccessibilityNodeInfo.obtain(node), b, score, depth));
      }
    }

    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          collectHitNodesAtPoint(
              c, x, y, windowBounds, depth + 1, maxDepth, maxVisited, visited, out);
        } finally {
          c.recycle();
        }
      }
    }
  }

  private void buildHierarchyChain(AccessibilityNodeInfo bestLeaf, List<HitCandidate> allHits) {
    clearSelectionChain();
    AccessibilityNodeInfo curr = AccessibilityNodeInfo.obtain(bestLeaf);
    try {
      Rect prevBounds = null;
      for (int i = 0; i < 16 && curr != null; i++) {
        Rect b = new Rect();
        curr.getBoundsInScreen(b);
        boolean isDuplicateWrapper =
            prevBounds != null
                && b.equals(prevBounds)
                && !curr.isClickable()
                && !curr.isCheckable()
                && TextUtils.isEmpty(curr.getViewIdResourceName())
                && TextUtils.isEmpty(curr.getText())
                && TextUtils.isEmpty(curr.getContentDescription());
        if (!isDuplicateWrapper && !b.isEmpty()) {
          mChain.add(AccessibilityNodeInfo.obtain(curr));
          prevBounds = b;
        }
        AccessibilityNodeInfo parent = curr.getParent();
        curr.recycle();
        curr = parent;
        if (mChain.size() >= 10) {
          break;
        }
      }
    } finally {
      if (curr != null) {
        try {
          curr.recycle();
        } catch (Exception ignored) {
        }
      }
      for (HitCandidate hc : allHits) {
        try {
          hc.node.recycle();
        } catch (Exception ignored) {
        }
      }
    }
  }

  private int pickSmartDefaultChainIndex() {
    // Prefer the narrowest clickable or checkable row/button within the first 4 levels
    for (int i = 0; i < Math.min(4, mChain.size()); i++) {
      AccessibilityNodeInfo n = mChain.get(i);
      if (n.isCheckable() || n.isClickable()) {
        return i;
      }
    }
    return 0;
  }

  private void showFineTuneOverlays() {
    ensureHighlightOverlay();
    if (!mActive) {
      return;
    }
    ensurePanelOverlay();
    if (!mActive) {
      return;
    }
    applySelectionAtIndex(mSelectedIndex);
  }

  private void ensureHighlightOverlay() {
    if (mHighlightContainer != null) {
      return;
    }
    FrameLayout container = new FrameLayout(mService);
    View box = new View(mService);
    GradientDrawable gd = new GradientDrawable();
    gd.setColor(0x44E11D48);
    gd.setStroke(dp(2), 0xFFF43F5E);
    gd.setCornerRadius(dp(8));
    box.setBackground(gd);
    container.addView(box, new FrameLayout.LayoutParams(1, 1));

    WindowManager.LayoutParams lp =
        new WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
    lp.gravity = Gravity.TOP | Gravity.START;
    SelfControlAccessibilityService.applyOverlayCutoutAndInsetFlags(lp);
    try {
      mWindowManager.addView(container, lp);
      mHighlightContainer = container;
      mHighlightBox = box;
    } catch (Throwable t) {
      Log.e(TAG, "Failed attaching highlight overlay", t);
      stop();
      return;
    }
  }

  private void ensurePanelOverlay() {
    if (mPanelView != null) {
      return;
    }
    DisplayMetrics dm = mService.getResources().getDisplayMetrics();

    LinearLayout card = new LinearLayout(mService);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(dp(14), dp(12), dp(14), dp(12));
    GradientDrawable cardBg = new GradientDrawable();
    cardBg.setColor(0xF50F172A);
    cardBg.setCornerRadius(dp(16));
    cardBg.setStroke(dp(2), 0xFF38BDF8);
    card.setBackground(cardBg);
    card.setElevation(dp(12));

    // Row 1: Title + Scope + Close
    LinearLayout headerRow = new LinearLayout(mService);
    headerRow.setOrientation(LinearLayout.HORIZONTAL);
    headerRow.setGravity(Gravity.CENTER_VERTICAL);

    mScopeTv = new TextView(mService);
    mScopeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
    mScopeTv.setTextColor(0xFF38BDF8);
    mScopeTv.setTypeface(Typeface.DEFAULT_BOLD);
    mScopeTv.setLayoutParams(
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    headerRow.addView(mScopeTv);

    TextView closeBtn = new TextView(mService);
    closeBtn.setText("✕");
    closeBtn.setTextColor(0xFF94A3B8);
    closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
    closeBtn.setTypeface(Typeface.DEFAULT_BOLD);
    closeBtn.setPadding(dp(10), dp(2), dp(4), dp(2));
    closeBtn.setOnClickListener(v -> stop());
    headerRow.addView(closeBtn);
    card.addView(headerRow);

    // Row 2: Target title + match preview
    mTargetTitleTv = new TextView(mService);
    mTargetTitleTv.setTextColor(0xFFF8FAFC);
    mTargetTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
    mTargetTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
    mTargetTitleTv.setPadding(0, dp(4), 0, dp(2));
    card.addView(mTargetTitleTv);

    mMatchDetailsTv = new TextView(mService);
    mMatchDetailsTv.setTextColor(0xFFCBD5E1);
    mMatchDetailsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
    mMatchDetailsTv.setPadding(0, 0, 0, dp(6));
    card.addView(mMatchDetailsTv);

    // Row 3: uBlock-style Narrower / SeekBar / Wider fine-tuner
    mDepthTv = new TextView(mService);
    mDepthTv.setTextColor(0xFFE2E8F0);
    mDepthTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
    mDepthTv.setPadding(0, dp(2), 0, dp(2));
    card.addView(mDepthTv);

    LinearLayout sliderRow = new LinearLayout(mService);
    sliderRow.setOrientation(LinearLayout.HORIZONTAL);
    sliderRow.setGravity(Gravity.CENTER_VERTICAL);

    TextView narrowerBtn = makeSmallChipButton("▼ Narrower", 0xFF1E293B, 0xFFF8FAFC);
    narrowerBtn.setOnClickListener(
        v -> {
          if (mSelectedIndex > 0) {
            applySelectionAtIndex(mSelectedIndex - 1);
          }
        });
    sliderRow.addView(narrowerBtn);

    mDepthSeekBar = new SeekBar(mService);
    LinearLayout.LayoutParams sbLp =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    sbLp.setMargins(dp(6), 0, dp(6), 0);
    mDepthSeekBar.setLayoutParams(sbLp);
    mDepthSeekBar.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          @Override
          public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
            if (fromUser && progress != mSelectedIndex && progress < mChain.size()) {
              applySelectionAtIndex(progress);
            }
          }

          @Override
          public void onStartTrackingTouch(SeekBar seekBar) {}

          @Override
          public void onStopTrackingTouch(SeekBar seekBar) {}
        });
    sliderRow.addView(mDepthSeekBar);

    TextView widerBtn = makeSmallChipButton("▲ Wider", 0xFF1E293B, 0xFFF8FAFC);
    widerBtn.setOnClickListener(
        v -> {
          if (mSelectedIndex + 1 < mChain.size()) {
            applySelectionAtIndex(mSelectedIndex + 1);
          }
        });
    sliderRow.addView(widerBtn);
    card.addView(sliderRow);

    // Row 4: Mode Cycle Pill + 1-tap Block Whole Page shortcut + plain-English explanation
    LinearLayout modeRow = new LinearLayout(mService);
    modeRow.setOrientation(LinearLayout.HORIZONTAL);
    modeRow.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams modeRowLp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    modeRowLp.setMargins(0, dp(8), 0, dp(3));
    modeRow.setLayoutParams(modeRowLp);

    mModeCycleBtn = makeSmallChipButton("", 0xFF1E293B, 0xFFFDE68A);
    mModeCycleBtn.setGravity(Gravity.CENTER);
    mModeCycleBtn.setOnClickListener(
        v -> {
          int count =
              mCurrentDraftIsCheckable ? SWITCH_PICKER_ACTIONS.length : ELEMENT_PICKER_ACTIONS.length;
          mSelectedActionIndex = (mSelectedActionIndex + 1) % count;
          updateModeAndDraftAction();
        });
    modeRow.addView(
        mModeCycleBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    mQuickBlockPageBtn = makeSmallChipButton("🛑 Block Page", 0xFF1E293B, 0xFFFCA5A5);
    LinearLayout.LayoutParams pageLp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    pageLp.setMargins(dp(6), 0, 0, 0);
    mQuickBlockPageBtn.setLayoutParams(pageLp);
    mQuickBlockPageBtn.setGravity(Gravity.CENTER);
    mQuickBlockPageBtn.setOnClickListener(
        v -> {
          if (mCurrentDraftIsCheckable) {
            return;
          }
          // Toggle between Block Whole Page (Close Tab / Back) and Block Whole Page (Go Home)
          mSelectedActionIndex = (mSelectedActionIndex == 2) ? 3 : 2;
          updateModeAndDraftAction();
        });
    modeRow.addView(mQuickBlockPageBtn);
    card.addView(modeRow);

    mModeHelpTv = new TextView(mService);
    mModeHelpTv.setTextColor(0xFF93C5FD);
    mModeHelpTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
    mModeHelpTv.setPadding(dp(2), 0, dp(2), dp(8));
    card.addView(mModeHelpTv);

    // Row 5: Action buttons (Re-Pick | Test 5m Here | Customize in App)
    LinearLayout btnRow = new LinearLayout(mService);
    btnRow.setOrientation(LinearLayout.HORIZONTAL);
    btnRow.setGravity(Gravity.CENTER);

    TextView repickBtn = makeActionBtn("🎯 Re-Pick", 0xFF334155);
    repickBtn.setOnClickListener(v -> enterAimingMode());
    btnRow.addView(repickBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    View sp1 = new View(mService);
    btnRow.addView(sp1, new LinearLayout.LayoutParams(dp(6), 1));

    TextView testBtn = makeActionBtn("🧪 Test 5m", 0xFF0284C7);
    testBtn.setOnClickListener(v -> applyLive5MinTest());
    btnRow.addView(testBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    View sp2 = new View(mService);
    btnRow.addView(sp2, new LinearLayout.LayoutParams(dp(6), 1));

    TextView saveBtn = makeActionBtn("✏️ Customize", 0xFFE11D48);
    saveBtn.setOnClickListener(v -> openInCoreDpcDialog());
    btnRow.addView(saveBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f));

    card.addView(btnRow);

    mPanelLp =
        new WindowManager.LayoutParams(
            Math.max(dp(280), dm.widthPixels - dp(20)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT);
    mPanelLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
    mPanelLp.y = dp(24);
    try {
      mWindowManager.addView(card, mPanelLp);
      mPanelView = card;
    } catch (Throwable t) {
      Log.e(TAG, "Failed attaching picker panel overlay", t);
      stop();
      return;
    }
  }

  private void applySelectionAtIndex(int index) {
    if (mChain.isEmpty() || index < 0 || index >= mChain.size()) {
      return;
    }
    mSelectedIndex = index;
    AccessibilityNodeInfo node = mChain.get(index);
    Rect rect = new Rect();
    node.getBoundsInScreen(rect);

    updateHighlightBoxBounds(rect);
    if (mHighlightContainer != null) {
      final Rect deferredRect = new Rect(rect);
      mHighlightContainer.post(
          () -> {
            if (mActive && mSelectedIndex == index) {
              updateHighlightBoxBounds(deferredRect);
            }
          });
    }

    // Reposition card to opposite half of screen so highlighted node stays clearly visible
    DisplayMetrics dm = mService.getResources().getDisplayMetrics();
    if (mPanelView != null && mPanelLp != null) {
      int centerY = rect.centerY();
      mPanelLp.gravity =
          (centerY > dm.heightPixels / 2 ? Gravity.TOP : Gravity.BOTTOM)
              | Gravity.CENTER_HORIZONTAL;
      mPanelLp.y = dp(28);
      try {
        mWindowManager.updateViewLayout(mPanelView, mPanelLp);
      } catch (Exception ignored) {
      }
    }

    mCurrentDraftJson =
        mService.buildCapturedElementJson(node, mTargetPackage, mBrowserHost);

    // Auto-select smart default enforcement mode:
    // Switches -> Lock Box + Switch Guard (ON/OFF);
    // all other elements -> Orange Trap Box (Recommended — punish tap with increasing Block Page delay).
    boolean checkable = mCurrentDraftJson.optBoolean("checkable", false);
    boolean checked = mCurrentDraftJson.optBoolean("checked", false);
    mCurrentDraftIsCheckable = checkable;
    if (checkable) {
      mSelectedActionIndex = checked ? 0 : 1; // Lock Switch ON / Lock Switch OFF
    } else {
      mSelectedActionIndex = 0; // Orange Trap Box (Recommended)
    }
    updateModeAndDraftAction();

    if (mDepthSeekBar != null) {
      mDepthSeekBar.setMax(Math.max(0, mChain.size() - 1));
      mDepthSeekBar.setProgress(mSelectedIndex);
    }
    if (mDepthTv != null) {
      mDepthTv.setText(
          String.format(
              Locale.ROOT,
              "Hierarchy Level %d / %d  (%d×%d px — slide to widen/narrow)",
              mSelectedIndex + 1,
              mChain.size(),
              rect.width(),
              rect.height()));
    }

    String scope =
        !mBrowserHost.isEmpty() ? (mTargetPackage + " @ " + mBrowserHost) : mTargetPackage;
    if (mScopeTv != null) {
      mScopeTv.setText("🎯 " + scope);
    }
    String name = mCurrentDraftJson.optString("name", "UI Element");
    if (mTargetTitleTv != null) {
      mTargetTitleTv.setText(
          name + (checkable ? (checked ? "  [Switch: ON]" : "  [Switch: OFF]") : ""));
    }

    if (mMatchDetailsTv != null) {
      String vid = mCurrentDraftJson.optString("viewId", "");
      String droppedDomId = mCurrentDraftJson.optString("droppedDynamicDomId", "");
      String txt = mCurrentDraftJson.optString("textMatch", "");
      String row = mCurrentDraftJson.optString("rowContextText", "");
      String scr = mCurrentDraftJson.optString("screenText", "");
      StringBuilder details = new StringBuilder();
      if (!vid.isEmpty()) {
        details.append("ID: ").append(vid).append("  ");
      }
      if (!txt.isEmpty()) {
        details.append("Text: \"").append(txt).append("\"  ");
      }
      if (!row.isEmpty()) {
        details.append("Row: \"").append(row).append("\"  ");
      }
      if (!scr.isEmpty()) {
        details.append("Site/Screen: ").append(scr);
      } else if (mService.isBrowserPackage(mTargetPackage)) {
        details.append(
            "\n⚠️ URL bar not visible right now — scroll up slightly if you want to limit this rule to this website only.");
      }
      if (!droppedDomId.isEmpty()) {
        details
            .append("\n⚡ Ignored dynamic HTML ID \"")
            .append(droppedDomId)
            .append("\" so reloads won't break this rule.");
      }
      SelfControlManager.CustomElementRule checkRule =
          SelfControlManager.CustomElementRule.fromJson(mCurrentDraftJson);
      if (checkRule == null || !checkRule.isSafeAndValid()) {
        details.append(
            "\n⚠️ Empty container — tap ▼ Narrower / ▲ Wider onto a unique title or button (pick a unique page heading + '🛑 Block Page' to block this whole screen).");
      } else if (mService.isBrowserPackage(mTargetPackage)) {
        details.append(
            "\n💡 Default: Orange Trap Box. Whole page: tap '🛑 Block Page'. Hide webpage HTML completely: enforce uBlock Origin or Plucky in Edge.");
      } else {
        details.append(
            "\n💡 Default: Orange Trap Box. Want to block this whole page instead? Tap '🛑 Block Page'.");
      }
      mMatchDetailsTv.setText(details.toString().trim());
    }
  }

  private void updateHighlightBoxBounds(Rect rect) {
    if (mHighlightBox == null || mHighlightContainer == null || rect == null) {
      return;
    }
    int[] origin = new int[2];
    mHighlightContainer.getLocationOnScreen(origin);
    FrameLayout.LayoutParams lp =
        new FrameLayout.LayoutParams(Math.max(1, rect.width()), Math.max(1, rect.height()));
    lp.leftMargin = rect.left - origin[0];
    lp.topMargin = rect.top - origin[1];
    mHighlightBox.setLayoutParams(lp);
  }

  private void updateModeAndDraftAction() {
    String[] actions = mCurrentDraftIsCheckable ? SWITCH_PICKER_ACTIONS : ELEMENT_PICKER_ACTIONS;
    String[] labels =
        mCurrentDraftIsCheckable ? SWITCH_PICKER_ACTION_LABELS : ELEMENT_PICKER_ACTION_LABELS;
    if (mSelectedActionIndex < 0 || mSelectedActionIndex >= actions.length) {
      mSelectedActionIndex = 0;
    }
    String action = actions[mSelectedActionIndex];
    if (mModeCycleBtn != null) {
      mModeCycleBtn.setText(
          "Mode: " + labels[mSelectedActionIndex] + "  (Tap to Change)");
    }
    if (mQuickBlockPageBtn != null) {
      if (mCurrentDraftIsCheckable) {
        mQuickBlockPageBtn.setVisibility(View.GONE);
      } else {
        mQuickBlockPageBtn.setVisibility(View.VISIBLE);
        boolean pageMode = mSelectedActionIndex >= 2;
        if (mQuickBlockPageBtn.getBackground() instanceof GradientDrawable) {
          ((GradientDrawable) mQuickBlockPageBtn.getBackground())
              .setColor(pageMode ? 0xFF991B1B : 0xFF1E293B);
        }
        mQuickBlockPageBtn.setText(pageMode ? "⛔ Switch Page Mode" : "🛑 Block Page");
      }
    }
    if (mModeHelpTv != null) {
      mModeHelpTv.setText(SelfControlManager.formatElementActionSummary(action));
    }
    if (mCurrentDraftJson != null) {
      try {
        mCurrentDraftJson.put("action", action);
      } catch (Exception ignored) {
      }
    }
  }

  private void applyLive5MinTest() {
    if (mCurrentDraftJson == null) {
      return;
    }
    try {
      mCurrentDraftJson.put(
          "previewExpiresAtMillis", System.currentTimeMillis() + (5L * 60_000L));
    } catch (Exception ignored) {
    }
    SelfControlManager.CustomElementRule rule =
        SelfControlManager.CustomElementRule.fromJson(mCurrentDraftJson);
    if (rule == null || !rule.isSafeAndValid()) {
      Toast.makeText(
              mService.getApplicationContext(),
              "Selection too generic — slide ▼ Narrower / ▲ Wider onto a labeled control.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    if (mService.applyPickerPreviewRuleAndRefresh(rule)) {
      stop();
    }
  }

  private void openInCoreDpcDialog() {
    if (mCurrentDraftJson == null) {
      return;
    }
    JSONObject copy;
    try {
      copy = new JSONObject(mCurrentDraftJson.toString());
    } catch (Exception e) {
      copy = mCurrentDraftJson;
    }
    stop();
    mService.openCoreDpcElementReview(copy);
  }

  private TextView makeSmallChipButton(String label, int bgColor, int fgColor) {
    TextView tv = new TextView(mService);
    tv.setText(label);
    tv.setTextColor(fgColor);
    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
    tv.setTypeface(Typeface.DEFAULT_BOLD);
    tv.setPadding(dp(10), dp(7), dp(10), dp(7));
    GradientDrawable gd = new GradientDrawable();
    gd.setColor(bgColor);
    gd.setCornerRadius(dp(10));
    gd.setStroke(dp(1), 0xFF475569);
    tv.setBackground(gd);
    return tv;
  }

  private TextView makeActionBtn(String label, int bgColor) {
    TextView tv = new TextView(mService);
    tv.setText(label);
    tv.setTextColor(0xFFFFFFFF);
    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
    tv.setTypeface(Typeface.DEFAULT_BOLD);
    tv.setGravity(Gravity.CENTER);
    tv.setPadding(dp(8), dp(10), dp(8), dp(10));
    GradientDrawable gd = new GradientDrawable();
    gd.setColor(bgColor);
    gd.setCornerRadius(dp(10));
    tv.setBackground(gd);
    return tv;
  }

  private int dp(int dpVal) {
    return Math.round(
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dpVal, mService.getResources().getDisplayMetrics()));
  }
}
