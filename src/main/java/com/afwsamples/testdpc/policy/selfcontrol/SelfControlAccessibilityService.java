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

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.app.ActivityManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import com.afwsamples.testdpc.policy.selfcontrol.alerts.AccountabilityAlertManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * High-performance Accessibility Service capable of matching 50,000+ blocked keywords, actor names,
 * and phrases in O(TextLength) time (~0.05ms per screen) using a pre-compiled in-memory
 * {@link CompiledKeywordIndex} (O(1) HashSet for single words + O(1) first-word HashMap for
 * multi-word names/phrases).
 */
public class SelfControlAccessibilityService extends AccessibilityService {

  private static final String TAG = "SelfCtrlA11y";

  private static final ExecutorService BG_EXECUTOR =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "SelfCtrlBg");
            t.setDaemon(true);
            return t;
          });

  private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");
  private static final Pattern NON_ALNUM_RUN = Pattern.compile("[^\\p{L}\\p{N}]+");
  private static final Pattern COMMA_OR_NEWLINE = Pattern.compile("[,\\n]+");
  private static final Pattern ERROR_PAGE_HOST_SPLIT = Pattern.compile("[\\s/\"'<>(),]+");

  private static final long MIN_BACK_ACTION_INTERVAL_MS = 750L;
  private static final long ESCALATE_TO_HOME_WINDOW_MS = 20000L;
  private static final long SCROLL_SCAN_DEBOUNCE_MS = 300L;
  private static final long CONTENT_CHANGE_DEBOUNCE_MS = 250L;
  private static final long SETTINGS_CONTENT_CHANGE_DEBOUNCE_MS = 60L;
  private static final long CONSECUTIVE_LOCKOUT_WINDOW_MS = 45000L;
  private static final long SAME_LOCKOUT_ECHO_WINDOW_MS = 1200L;
  private static final long ACTIVE_SCROLL_SHIELD_WINDOW_MS = 400L;
  private static final long ACTIVE_SCROLL_FULL_SCAN_DEBOUNCE_MS = 180L;
  private static final long SETTINGS_SCROLL_FULL_SCAN_DEBOUNCE_MS = 140L;
  private static final int MAX_MICRO_SHIELD_SLOTS = 12;
  private static final long SHIELD_SNAPSHOT_TTL_MS = 10L * 60_000L;
  private static final int SCROLL_LEAD_FORWARD_DP = 100;
  private static final int SCROLL_LEAD_MAX_DP = 160;
  private static final int SCROLL_LEAD_TRAILING_DP = 24;
  private static final int SCROLL_SETTLE_PAD_DP = 24;
  private static final long BROWSER_SCROLL_SYNC_CURTAIN_MS = 130L;
  private static final long MAX_BROWSER_CURTAIN_BURST_MS = 320L;
  private static final long CURTAIN_REARM_COOLDOWN_MS = 180L;
  private static final long BROWSER_MATCH_SCROLL_GRACE_MS = 3000L;

  private long mLastBackActionMillis = 0L;
  private long mLastScrollScanMillis = 0L;
  private long mLastContentChangeScanMillis = 0L;
  private long mLastSettingsContentChangeMillis = 0L;
  private long mLastSettingsScrollMillis = 0L;
  private int mLastSettingsScrollY = -1;
  private int mLastSettingsScrollDir = 0;
  private int mLastSettingsScrollStepPx = 0;
  private boolean mHasPendingSettingsBurstScan = false;
  private boolean mHasPendingContentBurstScan = false;
  private long mLastShieldSyncMillis = 0L;
  private long mLastNonSettingsScrollMillis = 0L;
  private int mLastNonSettingsScrollY = -1;
  private int mLastNonSettingsScrollDir = 0;
  private int mLastNonSettingsScrollStepPx = 0;
  private boolean mHasPendingTrailingShieldSync = false;
  private boolean mHasPendingLoadingBurstScan = false;
  private String mCachedScrollScreenTextPkg = "";
  private String mCachedScrollScreenText = "";
  private long mCachedScrollScreenTextMillis = 0L;
  private final List<AccessibilityNodeInfo> mCachedShieldNodes = new ArrayList<>(12);
  private final List<SelfControlManager.CustomElementRule> mCachedShieldRules = new ArrayList<>(12);
  private final List<String> mCachedShieldRuleIds = new ArrayList<>(12);
  private final List<String> mCachedShieldLabels = new ArrayList<>(12);
  private String mCachedShieldPkg = "";
  private String mLastBlockedPackage = "";
  private int mConsecutiveBlocksInPackage = 0;
  private String mCurrentActivity = "";
  private String mCurrentPackage = "";
  private String mPendingWindowTransitionPkg = "";
  private long mPendingWindowTransitionUntilMs = 0L;
  private long mLastCrossPkgResolveMillis = 0L;
  private String mLastKnownBrowserPkg = "";
  private String mLastKnownBrowserHost = "";
  private long mLastKnownBrowserHostUpdatedMs = 0L;
  private String mLastKnownBrowserUrl = "";
  private long mLastKnownBrowserUrlUpdatedMs = 0L;
  private String mLastInspectedProtectedCompanionPkg = "";
  private volatile Set<String> mCachedImeAndLauncherPackages = Collections.emptySet();
  private volatile long mCachedImeAndLauncherAtMs = 0L;
  private long mLastInspectedProtectedCompanionMs = 0L;
  private String mActiveProtectedAppInfoPkg = "";
  private String mActiveProtectedAppInfoLabel = "";
  private long mTentativeAppInfoUntilMs = 0L;
  private String mPendingSnapshotVerifyPkg = "";
  private long mPendingSnapshotVerifyUntilMs = 0L;
  private String mCachedDpmStatusPkg = "";
  private long mCachedDpmStatusMs = 0L;
  private boolean mCachedDpmUserControlDisabled = false;
  private boolean mCachedDpmUninstallBlocked = false;
  private long mLastInstalledA11ySubmenuMs = 0L;

  // Full-screen TYPE_ACCESSIBILITY_OVERLAY shield state for Settings & high-risk anti-tamper lockout
  private View mLockoutOverlayView = null;
  private TextView mOverlayReasonView = null;
  private TextView mOverlayAttemptBadgeView = null;
  private TextView mOverlayCountdownView = null;
  private Button mOverlayHomeBtn = null;
  private boolean mIsLockoutOverlayShowing = false;
  private boolean mOverlayEvacuateToHome = true;
  private boolean mLockoutOverlayTriggeredBySettings = false;
  private String mLockoutEvacuatePackage = "";
  private long mOverlayUnlockAtMillis = 0L;
  private long mLastLockoutTriggerMillis = 0L;
  private long mLastLockoutCompletedMillis = 0L;
  private int mConsecutiveSettingsLockouts = 0;
  private boolean mLastLockoutWasTrapPenalty = false;

  // Cached compiled indexes so SharedPreferences strings are never re-split on every scroll event
  private static String sCachedUserKeywordsRaw = null;
  private static CompiledKeywordIndex sCachedUserKeywordsIndex = null;
  private static String sCachedBrainStrictTopicsRaw = null;
  private static CompiledKeywordIndex sCachedBrainStrictTopicsIndex = null;

  // Cached Custom UI Element rules keyed by target package for O(1) lookup
  private static String sCachedCustomRulesRaw = null;
  private static Map<String, List<SelfControlManager.CustomElementRule>> sCachedCustomRulesByPkg =
      new HashMap<>();
  private static List<SelfControlManager.CustomElementRule> sCachedCustomWildcardRules =
      Collections.emptyList();

  private static class MicroShieldSlot {
    View view;
    TextView labelView;
    GradientDrawable bgDrawable;
    WindowManager.LayoutParams lp;
    boolean attached;
    boolean visible;
    String currentRuleName = "";
    String currentRuleId = "";
    String currentAction = SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD;
    boolean isSnapshotOnly = false;
  }

  private static class ShieldSnapshot {
    final String pkg;
    final String activity;
    final List<Rect> rects;
    final List<String> labels;
    final List<String> ruleIds;
    final List<String> actions;
    final String appInfoPkg;
    final String appInfoLabel;
    final long capturedMs;

    ShieldSnapshot(
        String pkg,
        String activity,
        List<Rect> rects,
        List<String> labels,
        List<String> ruleIds,
        List<String> actions,
        String appInfoPkg,
        String appInfoLabel,
        long capturedMs) {
      this.pkg = pkg != null ? pkg : "";
      this.activity = activity != null ? activity : "";
      this.rects = rects;
      this.labels = labels;
      this.ruleIds = ruleIds;
      this.actions = actions;
      this.appInfoPkg = appInfoPkg != null ? appInfoPkg : "";
      this.appInfoLabel = appInfoLabel != null ? appInfoLabel : "";
      this.capturedMs = capturedMs;
    }
  }

  private final List<MicroShieldSlot> mMicroShieldSlots = new ArrayList<>();
  private final Map<String, ShieldSnapshot> mLastShieldSnapshotByPkg =
      new java.util.LinkedHashMap<String, ShieldSnapshot>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ShieldSnapshot> eldest) {
          return size() > 8;
        }
      };
  private final Map<String, Long> mLastSwitchRevertMillis = new HashMap<>();
  private long mLastMicroShieldToastMillis = 0L;
  private String mLastNonBrowserPackage = "";
  private long mLastNonBrowserForegroundMillis = 0L;
  private static final long CUSTOM_TAB_ATTRIBUTION_WINDOW_MS = 15_000L;

  // Ephemeral viewport curtain during browser scroll deceleration to block fling+tap races
  private View mScrollSyncCurtainView = null;
  private WindowManager.LayoutParams mScrollSyncCurtainLp = null;
  private boolean mScrollSyncCurtainAttached = false;
  private boolean mScrollSyncCurtainActive = false;
  private long mScrollSyncCurtainShownAtMs = 0L;
  private long mSuppressCurtainUntilMs = 0L;
  private float mCurtainTouchStartX = 0f;
  private float mCurtainTouchStartY = 0f;
  private long mCurtainTouchStartMs = 0L;
  private float mCurtainMoveSampleX = 0f;
  private float mCurtainMoveSampleY = 0f;
  private long mCurtainMoveSampleMs = 0L;
  private String mLastMatchedBrowserShieldPkg = "";
  private String mLastMatchedBrowserShieldHost = "";
  private long mLastMatchedBrowserShieldMs = 0L;
  private final Rect mLastBrowserViewportRect = new Rect();
  private String mLastBrowserViewportPkg = "";
  private long mLastBrowserViewportCapturedMs = 0L;
  private long mLastOutsideTouchSyncMs = 0L;
  private long mLastScrollCurtainToastMs = 0L;
  private final Runnable mDismissScrollCurtainRunnable =
      () -> {
        // Sync full shields BEFORE dropping the curtain so there is 0ms unguarded handoff gap.
        syncActiveShieldsImmediate(false);
        dismissBrowserScrollSyncCurtain();
        if (!TextUtils.isEmpty(mCurrentPackage)) {
          scheduleTrailingContentScan(mCurrentPackage);
        }
      };
  private final Runnable mOutsideTouchEarlySyncRunnable =
      () -> {
        if (!TextUtils.isEmpty(mCurrentPackage)
            && isBrowserPackage(mCurrentPackage)
            && hasActiveShieldRulesForPackage(mCurrentPackage)) {
          syncActiveShieldsImmediate();
        }
      };

  private static String sCachedUrlBlocklistSig = null;
  private static CompiledKeywordIndex sCachedUrlBlocklistIndex = null;

  private static String sCachedDirectUrlBlocklistSig = null;
  private static CompiledKeywordIndex sCachedDirectUrlBlocklistIndex = null;

  private static String sCachedCascadeUrlBlocklistSig = null;
  private static CompiledKeywordIndex sCachedCascadeUrlBlocklistIndex = null;

  private static String sCachedSettingsSectionsRaw = null;
  private static CompiledKeywordIndex sCachedSettingsSectionsIndex = null;

  private static String sCachedTelegramWhitelistRaw = null;
  private static CompiledKeywordIndex sCachedTelegramWhitelistIndex = null;

  private static String sCachedBuiltinPackSig = null;
  private static CompiledKeywordIndex sBuiltinNsfwIndex = null;
  private static CompiledKeywordIndex sTelegramGlobalSearchIndex = null;
  private static CompiledKeywordIndex sAccessibilitySelfLockIndex = null;

  private static String sCachedCompanionAppsSig = null;
  private static Map<String, Set<String>> sCachedCompanionLabelsMap = new HashMap<>();

  private static volatile boolean sIsServiceConnected = false;
  private static SelfControlAccessibilityService sInstance = null;
  private SmartElementPickerOverlay mSmartPicker;

  public static boolean isServiceConnected() {
    return sIsServiceConnected;
  }

  /** Launches the native uBlock-style interactive element picker overlay if connected. */
  public static boolean startSmartElementPicker() {
    SelfControlAccessibilityService svc = sInstance;
    if (svc == null || !sIsServiceConnected) {
      return false;
    }
    svc.getLockoutHandler().post(
        () -> {
          if (svc.mSmartPicker == null) {
            svc.mSmartPicker = new SmartElementPickerOverlay(svc);
          }
          svc.dismissMicroShieldOverlays();
          svc.mSmartPicker.start();
        });
    return true;
  }

  /**
   * Launches the Element Picker directly from the Quick Settings Tile, collapsing the notification
   * shade on Android 12+ so the target app beneath is immediately interactive.
   */
  public static boolean startSmartElementPickerFromQuickTile() {
    SelfControlAccessibilityService svc = sInstance;
    if (svc == null || !sIsServiceConnected) {
      return false;
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      try {
        svc.performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE);
      } catch (Exception ignored) {
      }
      svc.getLockoutHandler()
          .postDelayed(SelfControlAccessibilityService::startSmartElementPicker, 180L);
    } else {
      startSmartElementPicker();
    }
    return true;
  }

  private static final String[] YOUTUBE_SHORTS_VIEW_IDS = {
    "com.google.android.youtube:id/reel_recycler",
    "com.google.android.youtube:id/reel_player_page_container",
    "com.google.android.youtube:id/reel_watch_fragment_root"
  };

  private static final String[] INSTAGRAM_REELS_VIEW_IDS = {
    "com.instagram.android:id/clips_viewer_view_pager",
    "com.instagram.android:id/clips_video_container"
  };

  private static final Set<String> TELEGRAM_PACKAGES =
      new HashSet<>(
          Arrays.asList(
              "org.telegram.messenger",
              "org.telegram.messenger.web",
              "org.telegram.messenger.beta",
              "org.telegram.plus",
              "org.thunderdog.challegram",
              "tw.nekomimi.nekogram",
              "app.nicegram",
              "com.iMe.android",
              "uz.unnarsx.cherrygram"));

  private static final Set<String> DEFAULT_PRODUCTIVITY_SAFE_APPS =
      new HashSet<>(
          Arrays.asList(
              // Messaging & Calling
              "com.whatsapp",
              "com.whatsapp.w4b",
              "org.thoughtcrime.securesms", // Signal
              "com.google.android.apps.messaging",
              "com.google.android.dialer",
              "com.android.dialer",
              "com.google.android.contacts",
              "com.android.contacts",
              "com.google.android.apps.tachyon", // Meet
              // Notes & Productivity
              "com.google.android.keep",
              "com.google.android.apps.tasks",
              "com.microsoft.office.onenote",
              "com.microsoft.todos",
              "notion.id",
              "md.obsidian",
              "com.evernote",
              "net.cozic.joplin",
              "com.automattic.simplenote",
              "com.standardnotes",
              "com.ticktick.task",
              "com.todoist",
              // OEM Notes Apps (Samsung, Xiaomi, OnePlus, OPPO, Huawei)
              "com.samsung.android.app.notes",
              "com.samsung.android.app.notes.addons",
              "com.miui.notes",
              "com.coloros.note",
              "com.oppo.quicknote",
              "com.oneplus.note",
              "com.huawei.notepad",
              "com.hihonor.notepad",
              // Documents & Storage
              "com.google.android.apps.docs",
              "com.google.android.apps.docs.editors.docs",
              "com.google.android.apps.docs.editors.sheets",
              "com.google.android.apps.docs.editors.slides",
              "com.microsoft.office.officehubrow",
              "com.microsoft.office.word",
              "com.microsoft.office.excel",
              "com.microsoft.office.powerpoint",
              "com.adobe.reader",
              // Email
              "com.google.android.gm",
              "com.microsoft.office.outlook",
              "ch.protonmail.android",
              // AI Assistants & Productivity
              "com.google.android.apps.bard", // Google Gemini
              "com.openai.chatgpt",
              "com.anthropic.claude"));

  /**
   * Base64-encoded built-in adult/NSFW word-boundary tokens for the Telegram Adult Shield.
   */
  private static final String BUILTIN_NSFW_TOKENS_B64 =
      "cG9ybixwb3Jubyx4bnh4LHh2aWRlb3MscG9ybmh1Yixuc2Z3LG9ubHlmYW5zLGZhbnNseSxoZW50YWks"
          + "Y2FtZ2lybCxjaGF0dXJiYXRlLHJlZGdpZnMsYnJhenplcnMsYmxvd2pvYixidWtrYWtlLGRlZXB0"
          + "aHJvYXQsZmxlc2hsaWdodA==";

  /**
   * Pre-compiled O(1) keyword & multi-word actor/phrase index.
   * Scanning a screen of W words takes O(W) hash lookups regardless of whether the index contains
   * 10 keywords or 100,000 actor names.
   */
  public static final class CompiledKeywordIndex {
    private static final Set<String> MULTI_PART_TLDS =
        new HashSet<>(
            Arrays.asList(
                "co.uk", "org.uk", "me.uk", "ac.uk", "gov.uk", "ltd.uk", "plc.uk", "net.uk", "sch.uk",
                "com.au", "net.au", "org.au", "edu.au", "gov.au", "id.au", "asn.au",
                "com.br", "org.br", "edu.br", "gov.br", "net.br", "blog.br",
                "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp", "ed.jp", "ad.jp", "gr.jp",
                "co.kr", "or.kr", "ac.kr", "go.kr", "ne.kr", "re.kr",
                "co.nz", "net.nz", "org.nz", "ac.nz", "govt.nz", "school.nz",
                "co.za", "org.za", "net.za", "ac.za", "gov.za", "edu.za",
                "com.mx", "org.mx", "edu.mx", "gob.mx", "net.mx",
                "com.tr", "gen.tr", "org.tr", "edu.tr", "gov.tr", "net.tr", "bel.tr", "pol.tr",
                "com.tw", "org.tw", "edu.tw", "gov.tw", "net.tw", "idv.tw",
                "com.hk", "org.hk", "edu.hk", "gov.hk", "net.hk",
                "com.sg", "org.sg", "edu.sg", "gov.sg", "net.sg",
                "com.ar", "org.ar", "edu.ar", "gov.ar", "net.ar",
                "co.in", "ac.in", "edu.in", "gov.in", "nic.in", "org.in", "net.in", "ind.in",
                "co.il", "org.il", "ac.il", "gov.il", "net.il", "k12.il",
                "com.cn", "net.cn", "org.cn", "edu.cn", "gov.cn", "ac.cn",
                "com.pl", "net.pl", "org.pl", "edu.pl", "gov.pl", "za.pl",
                "com.ua", "net.ua", "org.ua", "edu.ua", "gov.ua", "pp.ua", "dp.ua", "co.ua", "ltd.ua", "mk.ua", "kiev.ua",
                "com.ru", "net.ru", "org.ru", "edu.ru", "gov.ru",
                "co.id", "ac.id", "or.id", "go.id", "sch.id", "web.id", "my.id",
                "co.th", "ac.th", "or.th", "go.th", "in.th", "mi.th",
                "com.my", "edu.my", "gov.my", "org.my", "net.my",
                "com.pk", "edu.pk", "org.pk", "gov.pk", "net.pk",
                "com.ec", "edu.ec", "org.ec", "gov.ec",
                "com.sa", "edu.sa", "gov.sa", "org.sa",
                "com.eg", "edu.eg", "gov.eg", "org.eg", "sci.eg",
                "com.ae", "ac.ae", "gov.ae", "org.ae", "sch.ae",
                "com.pt", "edu.pt", "org.pt", "gov.pt",
                "com.es", "org.es", "edu.es", "gob.es", "nom.es",
                "com.co", "edu.co", "org.co", "gov.co", "net.co",
                "com.pe", "edu.pe", "org.pe", "net.pe", "gob.pe",
                "co.at", "or.at", "ac.at", "gv.at",
                "co.ro", "com.ro", "org.ro",
                "co.zw", "org.zw", "ac.zw",
                "co.ke", "or.ke", "ac.ke", "go.ke",
                "com.ng", "edu.ng", "org.ng", "gov.ng",
                "com.de", "eu.org", "za.org", "za.net", "us.com", "jp.net", "de.vu", "tr.gg", "8u.cz", "wc.lt"));

    final Set<String> singleWords = new HashSet<>();
    final Map<String, List<String[]>> phrasesByFirstWord = new HashMap<>();
    final List<String> prefixWildcards = new ArrayList<>();
    final List<String> urlPathBlockPrefixes = new ArrayList<>();
    final Set<String> exactBlockedHosts = new HashSet<>();
    final Set<String> explicitBlockedRoots = new HashSet<>();
    final List<String> highYieldSubstrings = new ArrayList<>();
    boolean isEmpty = true;
    private boolean imageSearchGuardEnabled = false;
    private Set<String> imageSearchExceptions = Collections.emptySet();
    private Set<String> ignoredKeywords = Collections.emptySet();

    public void setIgnoredKeywords(Collection<String> exceptions) {
      if (exceptions == null || exceptions.isEmpty()) {
        this.ignoredKeywords = Collections.emptySet();
        return;
      }
      Set<String> norm = new HashSet<>();
      for (String raw : exceptions) {
        if (raw == null) continue;
        String clean = foldDiacriticsAndHomoglyphs(stripInvisibleFormatting(raw).trim().toLowerCase(Locale.ROOT));
        if (!clean.isEmpty()) {
          norm.add(clean);
          String leet = foldLeetspeakToken(clean);
          if (!leet.equals(clean)) {
            norm.add(leet);
          }
        }
      }
      this.ignoredKeywords = norm.isEmpty() ? Collections.emptySet() : norm;
    }

    private boolean isIgnoredCandidate(String candidate) {
      if (ignoredKeywords.isEmpty() || candidate == null || candidate.isEmpty()) {
        return false;
      }
      if (ignoredKeywords.contains(candidate)) {
        return true;
      }
      String folded = foldDiacriticsAndHomoglyphs(candidate);
      return ignoredKeywords.contains(folded) || ignoredKeywords.contains(foldLeetspeakToken(folded));
    }

    private static final Set<String> BENIGN_EXCLUSIONS =
        new HashSet<>(
            Arrays.asList(
                "home", "back", "next", "more", "menu", "info", "help", "free", "open", "play",
                "view", "page", "site", "main", "work", "time", "chat", "news", "mail", "file",
                "save", "edit", "copy", "link", "send", "call", "text", "read", "find", "book",
                "note", "apps", "data", "wifi", "sync", "dark", "lock", "safe", "test", "core",
                "search", "settings", "account", "support", "start", "phone", "delay", "move",
                "hide", "power", "private", "now", "net", "land", "men", "adult", "alt", "angel",
                "aurora", "bedroom", "bun", "crypt", "dim", "din", "dispute", "east", "express",
                "firefly", "freedom", "gauge", "herein", "homestead", "lender", "literally",
                "mandatory", "maxim", "moral", "mysterious", "nifty", "onion", "orca", "pan",
                "passion", "pawn", "plush", "pluto", "polaris", "priced", "prior", "proxy", "pub",
                "radical", "recipe", "restrict", "ribbon", "google", "youtube", "android", "chrome",
                "sidebar", "avatars", "webdata", "bannerlink", "bannerrotation", "clicktrack",
                "clickheat", "flashservice", "personalfirewall", "characterlibrary", "modelcenter",
                "baseguru", "newtour", "angelsupport", "updatenationwide", "adventuretime", "rateme",
                "nicewow", "netbulb", "overdistracted", "farmingideas", "underground1970",
                "dailybasis", "mixtape", "deviantart", "eonline", "justjared", "keepersecurity",
                "hollywoodlife", "missioncollege", "virginradio", "virginriver", "wickedlocal",
                "foliovision", "skimlinks", "winsite", "whowhere", "cartoonvalley", "bookmarklinks",
                "freeimage", "postimage", "easypic", "funpic", "newsfilter", "qualitypage",
                "famousboard",
                "facebook", "articles", "article", "signup", "signin", "login", "tools", "users",
                "user", "profiles", "profile", "projects", "project", "groups", "group", "styles",
                "style", "previews", "preview", "redirects", "redirect", "recruits", "recruit",
                "ranks", "rank", "rabbits", "rabbit", "queens", "queen", "lyrics", "lyric",
                "lives", "life", "exits", "exit", "creatives", "creative", "clicks", "click",
                "auctions", "auction", "animals", "animal", "shared", "share", "hosted", "host",
                "stats", "stat", "thumbs", "thumb", "women", "woman", "openx", "badoo", "celeb",
                "deeper", "avalon", "best10", "skype", "imgur", "comodo", "fantasti", "fantastic",
                "fastsurf", "fastpic", "fastpics", "faithweb", "list", "nicole",
                "artwork", "bloggers", "mainstream", "tracking", "webmasters",
                "alisa", "angelika", "colette", "jasmin", "leanna", "sonia", "bunnie", "gratuit",
                "xxx", "xxxx", "xxxxx", "xxxxxx", "cvv", "cvc", "iban", "visa", "mastercard", "nude",
                "twisty", "mogo", "atoll"));

    private static final Set<String> SENSITIVE_IMAGE_SEARCH_TERMS_SET =
        new HashSet<>(
            Arrays.asList(
                "bikini", "bikinis", "lingerie", "swimsuit", "swimsuits", "swimwear",
                "nude", "nudes", "divas", "cleavage", "babes", "underwear",
                "thong", "thongs", "panties", "panty", "models", "glamour", "topless", "sheer"));

    public void setImageSearchGuard(boolean enabled, Set<String> exceptions) {
      this.imageSearchGuardEnabled = enabled;
      this.imageSearchExceptions =
          exceptions != null && !exceptions.isEmpty()
              ? new HashSet<>(exceptions)
              : Collections.emptySet();
      if (enabled) {
        this.isEmpty = false;
      }
    }

    static String normalizeUrlPercentEscapes(String lowerText) {
      if (lowerText == null || lowerText.isEmpty() || lowerText.indexOf('%') == -1) {
        return lowerText;
      }
      int len = lowerText.length();
      StringBuilder sb = new StringBuilder(len);
      for (int i = 0; i < len; i++) {
        char c = lowerText.charAt(i);
        if (c == '%'
            && i + 2 < len
            && isHexChar(lowerText.charAt(i + 1))
            && isHexChar(lowerText.charAt(i + 2))) {
          int val = (hexVal(lowerText.charAt(i + 1)) << 4) | hexVal(lowerText.charAt(i + 2));
          if (val == 0x20) {
            sb.append(' ');
          } else if (val >= 0x21 && val <= 0x7E) {
            char decoded = (char) val;
            if (decoded >= 'A' && decoded <= 'Z') {
              decoded = (char) (decoded + ('a' - 'A'));
            }
            sb.append(decoded);
          } else {
            sb.append(' ');
          }
          i += 2;
        } else {
          sb.append(c);
        }
      }
      return sb.toString();
    }

    private static boolean isHexChar(char c) {
      return (c >= '0' && c <= '9')
          || (c >= 'a' && c <= 'f')
          || (c >= 'A' && c <= 'F');
    }

    private static int hexVal(char c) {
      if (c >= '0' && c <= '9') {
        return c - '0';
      }
      if (c >= 'a' && c <= 'f') {
        return 10 + (c - 'a');
      }
      return 10 + (c - 'A');
    }

    private String matchSensitiveImageSearchTerm(String cleanedUrlText) {
      String decoded = normalizeUrlPercentEscapes(cleanedUrlText);
      List<String> queryTokens = tokenizeWords(decoded);
      for (int i = 0; i < queryTokens.size(); i++) {
        String token = queryTokens.get(i);
        if (SENSITIVE_IMAGE_SEARCH_TERMS_SET.contains(token)
            && !imageSearchExceptions.contains(token)) {
          return token + " (image search)";
        }
      }
      return null;
    }

    private static boolean isImageSearchUrl(String text) {
      if (text.indexOf('.') == -1) {
        return false;
      }
      if (text.contains("udm=2")
          || text.contains("tbm=isch")
          || text.contains("/imghp")
          || text.contains("images.google.")) {
        return text.contains("google.") || text.contains("search");
      }
      if (text.contains("bing.com") && (text.contains("/images") || text.contains("form=hdrsc2"))) {
        return true;
      }
      if (text.contains("duckduckgo.com")
          && (text.contains("iar=images") || text.contains("iax=images"))) {
        return true;
      }
      if (text.contains("images.search.yahoo.")
          || (text.contains("search.yahoo.") && text.contains("images"))) {
        return true;
      }
      if (text.contains("yandex.") && text.contains("/images")) {
        return true;
      }
      return false;
    }

    public void addDomainPack(
        Set<String> roots, Set<String> exactSubdomains, List<String> substrings) {
      if (roots != null && !roots.isEmpty()) {
        for (String r : roots) {
          if (r != null) {
            String clean = r.trim().toLowerCase(Locale.ROOT);
            if (!clean.isEmpty() && !MULTI_PART_TLDS.contains(clean)) {
              explicitBlockedRoots.add(clean);
              exactBlockedHosts.add(clean);
              isEmpty = false;
            }
          }
        }
      }
      if (exactSubdomains != null && !exactSubdomains.isEmpty()) {
        for (String s : exactSubdomains) {
          if (s != null) {
            String clean = s.trim().toLowerCase(Locale.ROOT);
            if (!clean.isEmpty() && !MULTI_PART_TLDS.contains(clean)) {
              exactBlockedHosts.add(clean);
              isEmpty = false;
            }
          }
        }
      }
      if (substrings != null && !substrings.isEmpty()) {
        highYieldSubstrings.addAll(substrings);
        isEmpty = false;
      }
    }

    public static CompiledKeywordIndex compile(String rawInput) {
      return compile(rawInput, false);
    }

    public static CompiledKeywordIndex compile(String rawInput, boolean filterBenignExclusions) {
      CompiledKeywordIndex idx = new CompiledKeywordIndex();
      if (filterBenignExclusions) {
        idx.setImageSearchGuard(true, null);
      }
      if (rawInput == null || rawInput.isEmpty()) {
        return idx;
      }
      int len = rawInput.length();
      int start = 0;
      for (int i = 0; i <= len; i++) {
        char c = i < len ? rawInput.charAt(i) : ',';
        if (c == ',' || c == '\n' || c == '\r') {
          if (i > start) {
            idx.addRule(rawInput.substring(start, i), filterBenignExclusions);
          }
          start = i + 1;
        }
      }
      return idx;
    }

    private static String stripInvisibleFormatting(String s) {
      int len = s.length();
      StringBuilder sb = null;
      for (int i = 0; i < len; i++) {
        char c = s.charAt(i);
        if (c == '\u00AD'
            || (c >= '\u200B' && c <= '\u200F')
            || c == '\u2060'
            || c == '\uFEFF') {
          if (sb == null) {
            sb = new StringBuilder(len);
            sb.append(s, 0, i);
          }
        } else if (sb != null) {
          sb.append(c);
        }
      }
      return sb != null ? sb.toString() : s;
    }

    private static char mapConfusableChar(char c) {
      switch (c) {
        case '\u0430': case '\u0410': case '\u03B1': case '\u0391': return 'a'; // Cyrillic/Greek a
        case '\u0435': case '\u0415': case '\u03B5': case '\u0395': return 'e'; // e
        case '\u043E': case '\u041E': case '\u03BF': case '\u039F': return 'o'; // o
        case '\u0440': case '\u0420': case '\u03C1': case '\u03A1': return 'p'; // p
        case '\u0441': case '\u0421': return 'c'; // c
        case '\u0445': case '\u0425': case '\u03C7': case '\u03A7': return 'x'; // x
        case '\u0443': case '\u0423': return 'y'; // y
        case '\u0456': case '\u0406': case '\u0457': case '\u03B9': case '\u0399': return 'i'; // i
        case '\u0458': case '\u0408': return 'j'; // j
        case '\u0455': case '\u0405': return 's'; // s
        case '\u0501': return 'd'; // d
        case '\u0261': return 'g'; // g
        case '\u03B2': case '\u0392': return 'b'; // beta
        case '\u03BA': case '\u039A': return 'k'; // kappa
        case '\u03BD': return 'v'; // nu
        case '\u03C5': return 'u'; // upsilon
        case '\u03C4': case '\u03A4': return 't'; // tau
        default: return c;
      }
    }

    static String foldDiacriticsAndHomoglyphs(String s) {
      if (s == null || s.isEmpty()) {
        return s;
      }
      boolean allAscii = true;
      int len = s.length();
      for (int i = 0; i < len; i++) {
        if (s.charAt(i) >= 0x80) {
          allAscii = false;
          break;
        }
      }
      if (allAscii) {
        return s;
      }
      String decomposed = Normalizer.normalize(s, Normalizer.Form.NFKD);
      StringBuilder sb = new StringBuilder(decomposed.length());
      for (int i = 0; i < decomposed.length(); i++) {
        char c = decomposed.charAt(i);
        int type = Character.getType(c);
        if (type == Character.NON_SPACING_MARK
            || type == Character.COMBINING_SPACING_MARK
            || type == Character.ENCLOSING_MARK) {
          continue;
        }
        sb.append(mapConfusableChar(c));
      }
      return sb.toString();
    }

    static String foldLeetspeakToken(String token) {
      if (token == null || token.length() < 2) {
        return token;
      }
      boolean hasLetter = false;
      boolean hasLeet = false;
      int len = token.length();
      for (int i = 0; i < len; i++) {
        char c = token.charAt(i);
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
          hasLetter = true;
        } else if (c == '0' || c == '1' || c == '3' || c == '4' || c == '5' || c == '7' || c == '$') {
          hasLeet = true;
        }
      }
      if (!hasLetter || !hasLeet) {
        return token;
      }
      char[] out = token.toCharArray();
      for (int i = 0; i < out.length; i++) {
        switch (out[i]) {
          case '0': out[i] = 'o'; break;
          case '1': out[i] = 'i'; break;
          case '3': out[i] = 'e'; break;
          case '4': out[i] = 'a'; break;
          case '5': out[i] = 's'; break;
          case '7': out[i] = 't'; break;
          case '$': out[i] = 's'; break;
          default: break;
        }
      }
      return new String(out);
    }

    void addRule(String rawRule) {
      addRule(rawRule, false);
    }

    void addRule(String rawRule, boolean filterBenignExclusions) {
      String rule =
          foldDiacriticsAndHomoglyphs(stripInvisibleFormatting(rawRule).trim().toLowerCase(Locale.ROOT));
      if (rule.isEmpty()) {
        return;
      }
      isEmpty = false;

      if (rule.endsWith("*") && rule.length() > 1) {
        prefixWildcards.add(rule.substring(0, rule.length() - 1));
        return;
      }

      if (rule.indexOf('.') > 0 && rule.indexOf(' ') == -1) {
        String cleanHost = rule;
        if (cleanHost.startsWith("https://")) {
          cleanHost = cleanHost.substring(8);
        } else if (cleanHost.startsWith("http://")) {
          cleanHost = cleanHost.substring(7);
        }
        if (cleanHost.startsWith("www.")) {
          cleanHost = cleanHost.substring(4);
        }
        int slashIdx = cleanHost.indexOf('/');
        if (slashIdx > 0) {
          cleanHost = cleanHost.substring(0, slashIdx);
        }
        if (cleanHost.indexOf('.') > 0 && (!filterBenignExclusions || !MULTI_PART_TLDS.contains(cleanHost))) {
          exactBlockedHosts.add(cleanHost);
        }
      }

      List<String> tokens = tokenizeWords(rule);
      if (tokens.isEmpty()) {
        return;
      }
      if (tokens.size() == 1) {
        String word = tokens.get(0);
        if (filterBenignExclusions && BENIGN_EXCLUSIONS.contains(word)) {
          return;
        }
        singleWords.add(word);
        // Pre-insert simple plural & singular variants for words >= 4 chars so lookup stays O(1)
        int wLen = word.length();
        if (wLen >= 4) {
          if (!word.endsWith("s")) {
            singleWords.add(word + "s");
            if (word.endsWith("ch")
                || word.endsWith("sh")
                || word.endsWith("x")
                || word.endsWith("z")) {
              singleWords.add(word + "es");
            } else if (word.endsWith("y") && wLen >= 5) {
              char prev = word.charAt(wLen - 2);
              if (prev != 'a' && prev != 'e' && prev != 'i' && prev != 'o' && prev != 'u') {
                singleWords.add(word.substring(0, wLen - 1) + "ies");
              }
            }
          } else if (wLen >= 5
              && !word.endsWith("ss")
              && !word.endsWith("us")
              && !word.endsWith("is")) {
            String singular = word.substring(0, wLen - 1);
            if (!filterBenignExclusions || !BENIGN_EXCLUSIONS.contains(singular)) {
              singleWords.add(singular);
            }
          }
        }
      } else {
        String first = tokens.get(0);
        String[] phraseArr = tokens.toArray(new String[0]);
        List<String[]> bucket = phrasesByFirstWord.get(first);
        if (bucket == null) {
          bucket = new ArrayList<>(2);
          phrasesByFirstWord.put(first, bucket);
        }
        bucket.add(phraseArr);
      }
    }

    public void addPathRule(String pathRule) {
      String norm = SelfControlManager.normalizeUrlPatternForPolicy(pathRule).toLowerCase(Locale.ROOT);
      if (!norm.isEmpty()
          && (norm.contains("/") || norm.contains("?"))
          && !urlPathBlockPrefixes.contains(norm)) {
        urlPathBlockPrefixes.add(norm);
        isEmpty = false;
      }
    }

    private static boolean isMatchSuppressed(String candidate, Set<String> suppressedMatches) {
      if (suppressedMatches == null || suppressedMatches.isEmpty() || candidate == null) {
        return false;
      }
      if (suppressedMatches.contains(candidate)) {
        return true;
      }
      return candidate.indexOf(' ') != -1
          && suppressedMatches.contains(candidate.replace(' ', '.'));
    }

    /**
     * Matches any single word, multi-word actor name/phrase, or prefix wildcard in O(TextWords)
     * time.
     */
    public String match(String rawText) {
      return match(rawText, null);
    }

    public String match(String rawText, Set<String> suppressedMatches) {
      if (isEmpty || rawText == null || rawText.isEmpty()) {
        return null;
      }
      String cleaned = stripInvisibleFormatting(rawText).toLowerCase(Locale.ROOT);

      // 0. Check explicit URL path rules (e.g. reddit.com/r/shorts) before domain/word matching
      if (!urlPathBlockPrefixes.isEmpty()
          && cleaned.indexOf('.') != -1
          && (cleaned.indexOf('/') != -1 || cleaned.indexOf('?') != -1)) {
        String matchedPath = matchUrlPathCandidates(cleaned, suppressedMatches);
        if (matchedPath != null) {
          return matchedPath;
        }
      }

      // 1. O(1) Exact Subdomain & Root Domain lookup when text contains a dot (URL bars, links)
      if ((!exactBlockedHosts.isEmpty()
              || !explicitBlockedRoots.isEmpty()
              || !highYieldSubstrings.isEmpty())
          && cleaned.indexOf('.') != -1) {
        String matchedHost = matchHostCandidates(cleaned, suppressedMatches);
        if (matchedHost != null) {
          return matchedHost;
        }
      }

      // 1c. Search Engine Image Tab Guard: intercept Google/Bing/Yahoo/DDG Images for sensitive
      // body/clothing terms using whole-word tokens (and honoring user whitelist exceptions).
      if (imageSearchGuardEnabled && isImageSearchUrl(cleaned)) {
        String imgHit = matchSensitiveImageSearchTerm(cleaned);
        if (imgHit != null && !isMatchSuppressed(imgHit, suppressedMatches)) {
          return imgHit;
        }
      }

      // 2. Tokenize text once into word tokens and perform O(1) HashSet / HashMap lookups
      String foldedForTokens = foldDiacriticsAndHomoglyphs(cleaned);
      List<String> words = tokenizeWordsForMatching(foldedForTokens);
      int wordCount = words.size();
      for (int i = 0; i < wordCount; i++) {
        String w = words.get(i);
        if (isMaskedPlaceholderToken(w) || isIgnoredCandidate(w)) {
          continue;
        }

        // O(1) single-word lookup
        if (singleWords.contains(w) && !isMatchSuppressed(w, suppressedMatches)) {
          return w;
        }
        String leetW = foldLeetspeakToken(w);
        if (!leetW.equals(w)
            && !isIgnoredCandidate(leetW)
            && singleWords.contains(leetW)
            && !isMatchSuppressed(leetW, suppressedMatches)) {
          return leetW;
        }

        // O(1) first-word lookup for multi-word actor names & phrases
        String phraseHit = matchCandidatePhrases(phrasesByFirstWord.get(w), words, i, wordCount);
        if (phraseHit != null
            && !isIgnoredCandidate(phraseHit)
            && !isMatchSuppressed(phraseHit, suppressedMatches)) {
          return phraseHit;
        }
        if (w.length() >= 4 && w.endsWith("s")) {
          phraseHit =
              matchCandidatePhrases(
                  phrasesByFirstWord.get(w.substring(0, w.length() - 1)), words, i, wordCount);
          if (phraseHit != null
              && !isIgnoredCandidate(phraseHit)
              && !isMatchSuppressed(phraseHit, suppressedMatches)) {
            return phraseHit;
          }
        } else if (w.length() >= 3 && !w.endsWith("s")) {
          phraseHit =
              matchCandidatePhrases(
                  phrasesByFirstWord.get(w + "s"), words, i, wordCount);
          if (phraseHit != null
              && !isIgnoredCandidate(phraseHit)
              && !isMatchSuppressed(phraseHit, suppressedMatches)) {
            return phraseHit;
          }
        }

        // Check explicit prefix* rules if any exist
        for (int p = 0; p < prefixWildcards.size(); p++) {
          String prefix = prefixWildcards.get(p);
          String fullPat = prefix + "*";
          if ((w.startsWith(prefix) || (!leetW.equals(w) && leetW.startsWith(prefix)))
              && !isIgnoredCandidate(w)
              && !isIgnoredCandidate(prefix)
              && !isMatchSuppressed(fullPat, suppressedMatches)) {
            return fullPat;
          }
        }
      }
      return null;
    }

    private String matchUrlPathCandidates(String cleanedLower, Set<String> suppressedMatches) {
      String decodedLower = normalizeUrlPercentEscapes(cleanedLower);
      String directUrl = SelfControlManager.extractNormalizedUrlFromOmniboxText(cleanedLower);
      String directDecodedUrl =
          decodedLower.equals(cleanedLower)
              ? ""
              : SelfControlManager.extractNormalizedUrlFromOmniboxText(decodedLower);
      for (int i = 0; i < urlPathBlockPrefixes.size(); i++) {
        String pat = urlPathBlockPrefixes.get(i);
        if (suppressedMatches != null && suppressedMatches.contains(pat)) {
          continue;
        }
        if ((!directUrl.isEmpty() && SelfControlManager.matchesUrlPattern(directUrl, pat))
            || (!directDecodedUrl.isEmpty()
                && SelfControlManager.matchesUrlPattern(directDecodedUrl, pat))) {
          return pat;
        }
      }
      int len = cleanedLower.length();
      int start = -1;
      for (int i = 0; i <= len; i++) {
        char c = i < len ? cleanedLower.charAt(i) : ' ';
        if (!Character.isWhitespace(c)) {
          if (start == -1) {
            start = i;
          }
        } else if (start != -1) {
          String tok = cleanedLower.substring(start, i);
          if (tok.indexOf('.') != -1
              && (tok.indexOf('/') != -1 || tok.indexOf('?') != -1 || tok.indexOf('%') != -1)) {
            String tokUrl = SelfControlManager.extractNormalizedUrlFromOmniboxText(tok);
            String decodedTok = normalizeUrlPercentEscapes(tok);
            String decodedTokUrl =
                decodedTok.equals(tok)
                    ? ""
                    : SelfControlManager.extractNormalizedUrlFromOmniboxText(decodedTok);
            for (int p = 0; p < urlPathBlockPrefixes.size(); p++) {
              String pat = urlPathBlockPrefixes.get(p);
              if (suppressedMatches != null && suppressedMatches.contains(pat)) {
                continue;
              }
              if ((!tokUrl.isEmpty() && SelfControlManager.matchesUrlPattern(tokUrl, pat))
                  || (!decodedTokUrl.isEmpty()
                      && SelfControlManager.matchesUrlPattern(decodedTokUrl, pat))) {
                return pat;
              }
            }
          }
          start = -1;
        }
      }
      return null;
    }

    /**
     * Returns true if the token is a masked payment/card/reference placeholder (e.g. "xxx", "xxxx",
     * "xxxx1234", "1234xxxx" from "XXXX-XXXX-XXXX-1234" on Visa/checkout pages).
     */
    private static boolean isMaskedPlaceholderToken(String token) {
      int len = token.length();
      if (len < 2) {
        return false;
      }
      int xCount = 0;
      for (int i = 0; i < len; i++) {
        char c = token.charAt(i);
        if (c == 'x') {
          xCount++;
        } else if (c < '0' || c > '9') {
          return false;
        }
      }
      return xCount >= 2;
    }

    private static String matchCandidatePhrases(
        List<String[]> candidatePhrases, List<String> words, int startIdx, int wordCount) {
      if (candidatePhrases == null) {
        return null;
      }
      for (int p = 0; p < candidatePhrases.size(); p++) {
        String[] phrase = candidatePhrases.get(p);
        if (startIdx + phrase.length <= wordCount) {
          boolean allMatch = true;
          for (int k = 1; k < phrase.length; k++) {
            String screenWord = words.get(startIdx + k);
            String targetWord = phrase[k];
            if (!screenWord.equals(targetWord)
                && !(targetWord.length() >= 3 && screenWord.equals(targetWord + "s"))
                && !(screenWord.length() >= 4
                    && screenWord.endsWith("s")
                    && targetWord.equals(screenWord.substring(0, screenWord.length() - 1)))
                && !(targetWord.length() >= 4
                    && targetWord.endsWith("s")
                    && screenWord.equals(targetWord.substring(0, targetWord.length() - 1)))) {
              allMatch = false;
              break;
            }
          }
          if (allMatch) {
            StringBuilder sb = new StringBuilder();
            for (int w = 0; w < phrase.length; w++) {
              if (w > 0) {
                sb.append(' ');
              }
              sb.append(phrase[w]);
            }
            return sb.toString();
          }
        }
      }
      return null;
    }

    /**
     * Tokenizes text for matching while keeping `@handles` and `%XX` URL escape sequences intact
     * (so conservative leetspeak folding never corrupts `%20` or `@user` handles).
     */
    private static List<String> tokenizeWordsForMatching(String lowerText) {
      List<String> tokens = new ArrayList<>();
      int len = lowerText.length();
      int tokenStart = -1;
      for (int i = 0; i < len; i++) {
        char c = lowerText.charAt(i);
        if (Character.isLetterOrDigit(c) || c == '$') {
          if (tokenStart == -1) {
            tokenStart = i;
          }
        } else if (tokenStart != -1) {
          boolean precededByPercentOrAt =
              tokenStart > 0 && (lowerText.charAt(tokenStart - 1) == '%' || lowerText.charAt(tokenStart - 1) == '@');
          String rawTok = lowerText.substring(tokenStart, i);
          tokens.add(precededByPercentOrAt ? rawTok : rawTok);
          tokenStart = -1;
        }
      }
      if (tokenStart != -1) {
        tokens.add(lowerText.substring(tokenStart));
      }
      return tokens;
    }

    private static List<String> tokenizeWords(String lowerText) {
      List<String> tokens = new ArrayList<>();
      int len = lowerText.length();
      int tokenStart = -1;
      for (int i = 0; i < len; i++) {
        char c = lowerText.charAt(i);
        if (Character.isLetterOrDigit(c)) {
          if (tokenStart == -1) {
            tokenStart = i;
          }
        } else if (tokenStart != -1) {
          tokens.add(lowerText.substring(tokenStart, i));
          tokenStart = -1;
        }
      }
      if (tokenStart != -1) {
        tokens.add(lowerText.substring(tokenStart));
      }
      return tokens;
    }

    private String matchHostCandidates(String lowerText, Set<String> suppressedMatches) {
      int len = lowerText.length();
      int start = -1;
      boolean hasDot = false;
      for (int i = 0; i <= len; i++) {
        char c = i < len ? lowerText.charAt(i) : ' ';
        if (Character.isLetterOrDigit(c) || c == '-' || c == '.') {
          if (start == -1) {
            start = i;
            hasDot = false;
          }
          if (c == '.') {
            hasDot = true;
          }
        } else if (start != -1) {
          if (hasDot && (i - start) >= 4) {
            String hit = checkSingleHostCandidate(lowerText.substring(start, i), suppressedMatches);
            if (hit != null) {
              return hit;
            }
          }
          start = -1;
          hasDot = false;
        }
      }
      return null;
    }

    private String checkSingleHostCandidate(String candidate, Set<String> suppressedMatches) {
      int s = 0;
      int e = candidate.length();
      while (s < e && (candidate.charAt(s) == '.' || candidate.charAt(s) == '-')) {
        s++;
      }
      while (e > s && (candidate.charAt(e - 1) == '.' || candidate.charAt(e - 1) == '-')) {
        e--;
      }
      if (e - s < 4) {
        return null;
      }
      String host = candidate.substring(s, e);
      if (host.indexOf('.') == -1) {
        return null;
      }
      String cleanHost = host.startsWith("www.") ? host.substring(4) : host;
      if (suppressedMatches != null
          && (suppressedMatches.contains(host) || suppressedMatches.contains(cleanHost))) {
        return null;
      }
      // 1. Exact hostname/subdomain match (blocks specific subdomains like xyz.tumblr.com without
      // blocking tumblr.com!)
      if (exactBlockedHosts.contains(host)) {
        return host;
      }
      if (exactBlockedHosts.contains(cleanHost)) {
        return cleanHost;
      }
      // 2. Explicit adult & proxy root-domain match (blocks any *.blockedroot.com)
      if (!explicitBlockedRoots.isEmpty()) {
        String root = extractRootDomain(cleanHost);
        if (suppressedMatches != null && suppressedMatches.contains(root)) {
          return null;
        }
        if (explicitBlockedRoots.contains(root)) {
          return root;
        }
      }
      // 3. High-yield hostname substring match (blocks any adult or web-proxy hostname)
      if (!highYieldSubstrings.isEmpty()) {
        for (int i = 0; i < highYieldSubstrings.size(); i++) {
          String sub = highYieldSubstrings.get(i);
          if (cleanHost.contains(sub)
              && (suppressedMatches == null || !suppressedMatches.contains(sub))) {
            return sub;
          }
        }
      }
      return null;
    }

    static String extractRootDomain(String host) {
      if (host == null || host.isEmpty()) {
        return "";
      }
      int lastDot = host.lastIndexOf('.');
      if (lastDot <= 0) {
        return host;
      }
      int secondLastDot = host.lastIndexOf('.', lastDot - 1);
      if (secondLastDot <= 0) {
        return host;
      }
      String lastTwo = host.substring(secondLastDot + 1);
      if (MULTI_PART_TLDS.contains(lastTwo)) {
        int thirdLastDot = host.lastIndexOf('.', secondLastDot - 1);
        return thirdLastDot <= 0 ? host : host.substring(thirdLastDot + 1);
      }
      return lastTwo;
    }
  }

  private CompiledKeywordIndex getBuiltinNsfwIndex() {
    String sig = SelfControlManager.getBuiltinPackConfigSignature(this);
    if (sBuiltinNsfwIndex == null || !TextUtils.equals(sig, sCachedBuiltinPackSig)) {
      try {
        String packCsv = SelfControlManager.getBuiltinAdultPackKeywordsCsv(this);
        String inputCsv;
        if (!TextUtils.isEmpty(packCsv)) {
          inputCsv = packCsv;
        } else {
          String fallbackCsv =
              new String(
                  Base64.decode(BUILTIN_NSFW_TOKENS_B64, Base64.DEFAULT), StandardCharsets.UTF_8);
          inputCsv = fallbackCsv;
        }
        CompiledKeywordIndex idx =
            CompiledKeywordIndex.compile(inputCsv, /* filterBenignExclusions= */ true);
        idx.addDomainPack(
            SelfControlManager.getBuiltinAdultPackRootDomains(this),
            SelfControlManager.getBuiltinAdultPackSubdomains(this),
            SelfControlManager.getBuiltinAdultPackSubstrings(this));
        Set<String> packExceptions = SelfControlManager.getBuiltinPackExceptionsSet(this);
        idx.setImageSearchGuard(true, packExceptions);
        idx.setIgnoredKeywords(packExceptions);
        sBuiltinNsfwIndex = idx;
        sCachedBuiltinPackSig = sig;
      } catch (Exception e) {
        sBuiltinNsfwIndex = CompiledKeywordIndex.compile("nsfw");
        sCachedBuiltinPackSig = sig;
      }
    }
    return sBuiltinNsfwIndex;
  }

  private static CompiledKeywordIndex getAccessibilitySelfLockIndex() {
    if (sAccessibilitySelfLockIndex == null) {
      sAccessibilitySelfLockIndex =
          CompiledKeywordIndex.compile(
              "use coredpc service,turn off coredpc service,stop coredpc service,"
                  + "use coredpc,turn off coredpc,stop coredpc,"
                  + "use core dpc,turn off core dpc,stop core dpc,"
                  + "use blockerdpc guard,turn off blockerdpc guard,stop blockerdpc guard,"
                  + "use blockerdpc,turn off blockerdpc,stop blockerdpc,"
                  + "use blocker dpc,turn off blocker dpc,stop blocker dpc,"
                  + "use aegis policy guard,turn off aegis policy guard,stop aegis policy guard,"
                  + "use aegis guard,turn off aegis guard,stop aegis guard,"
                  + "use testdpc policy guard,turn off testdpc policy guard,stop testdpc policy guard,"
                  + "use testdpc screen guard,turn off testdpc screen guard,stop testdpc screen guard,"
                  + "use system policy screen guard,turn off system policy screen guard,stop system policy screen guard");
    }
    return sAccessibilitySelfLockIndex;
  }

  private static CompiledKeywordIndex getTelegramGlobalSearchIndex() {
    if (sTelegramGlobalSearchIndex == null) {
      sTelegramGlobalSearchIndex =
          CompiledKeywordIndex.compile("global search,global results,channels and bots");
    }
    return sTelegramGlobalSearchIndex;
  }

  private CompiledKeywordIndex getUserKeywordsIndex() {
    String raw =
        SelfControlManager.getBlockedKeywordsRaw(this)
            + "||"
            + SelfControlManager.getBuiltinPackExceptionsRaw(this);
    if (!TextUtils.equals(raw, sCachedUserKeywordsRaw) || sCachedUserKeywordsIndex == null) {
      sCachedUserKeywordsRaw = raw;
      Set<String> exceptions = SelfControlManager.getBuiltinPackExceptionsSet(this);
      CompiledKeywordIndex idx = new CompiledKeywordIndex();
      for (String kw : SelfControlManager.getBlockedKeywords(this)) {
        if (!exceptions.contains(kw)) {
          idx.addRule(kw);
        }
      }
      idx.setIgnoredKeywords(exceptions);
      sCachedUserKeywordsIndex = idx;
    }
    return sCachedUserKeywordsIndex;
  }

  private CompiledKeywordIndex getBrainStrictTopicsIndex() {
    String raw = SelfControlManager.getBrainStrictTopicsRaw(this);
    if (!TextUtils.equals(raw, sCachedBrainStrictTopicsRaw)
        || sCachedBrainStrictTopicsIndex == null) {
      sCachedBrainStrictTopicsRaw = raw;
      CompiledKeywordIndex idx = new CompiledKeywordIndex();
      for (String topic : SelfControlManager.getBrainStrictTopics(this)) {
        idx.addRule(topic);
      }
      sCachedBrainStrictTopicsIndex = idx;
    }
    return sCachedBrainStrictTopicsIndex;
  }

  private static String collectBoundedScreenText(
      AccessibilityNodeInfo root, int maxNodes, int maxChars) {
    if (root == null || maxNodes <= 0 || maxChars <= 0) {
      return "";
    }
    StringBuilder sb = new StringBuilder(Math.min(maxChars, 1024));
    ArrayList<AccessibilityNodeInfo> stack = new ArrayList<>();
    ArrayList<AccessibilityNodeInfo> owned = new ArrayList<>();
    stack.add(root);
    int visited = 0;
    try {
      while (!stack.isEmpty() && visited < maxNodes && sb.length() < maxChars) {
        AccessibilityNodeInfo node = stack.remove(stack.size() - 1);
        if (node == null) {
          continue;
        }
        visited++;
        CharSequence t = node.getText();
        if (t != null && t.length() > 0) {
          if (sb.length() > 0) sb.append(' ');
          sb.append(t);
        }
        CharSequence cd = node.getContentDescription();
        if (cd != null && cd.length() > 0 && sb.length() < maxChars) {
          if (sb.length() > 0) sb.append(' ');
          sb.append(cd);
        }
        int childCount = node.getChildCount();
        for (int i = childCount - 1; i >= 0 && owned.size() < maxNodes * 2; i--) {
          AccessibilityNodeInfo child = node.getChild(i);
          if (child != null) {
            owned.add(child);
            stack.add(child);
          }
        }
      }
    } catch (Exception ignored) {
      // Stale AccessibilityNodeInfo during rapid scrolling — fail closed below.
    } finally {
      for (int i = 0; i < owned.size(); i++) {
        try {
          owned.get(i).recycle();
        } catch (Exception ignored) {
        }
      }
    }
    if (sb.length() > maxChars) {
      return sb.substring(0, maxChars);
    }
    return sb.toString();
  }

  private boolean shouldSuppressKeywordHitWithContextBrain(
      String pkg,
      String activePageUrl,
      AccessibilityNodeInfo scanRoot,
      SearchScanContext searchCtx,
      String matchedKeyword) {
    if (matchedKeyword == null || !SelfControlManager.isContextBrainEnabled(this)) {
      return false;
    }
    if (searchCtx != null
        && (searchCtx.isSearchResults
            || searchCtx.isSearchEntry
            || searchCtx.isBrowserUrlBarFocused)) {
      return false;
    }
    if (ContextBrain.isSearchQueryUrl(activePageUrl)) {
      return false;
    }
    String norm = matchedKeyword.trim().toLowerCase(Locale.ROOT);
    if (!ContextBrain.AMBIGUOUS_KEYWORDS.contains(norm)) {
      return false;
    }
    String screenText = collectBoundedScreenText(scanRoot, 40, 2000);
    String windowTitle = extractActiveWindowTitle(scanRoot);
    ContextBrain.Evaluation eval =
        ContextBrain.evaluateNativeAppContext(
            pkg,
            windowTitle,
            activePageUrl,
            screenText,
            Collections.singletonList(norm),
            false,
            SelfControlManager.getBrainStrictTopics(this),
            SelfControlManager.getBrainAllowedContextNotes(this));
    return eval.verdict == ContextBrain.Verdict.ALLOW;
  }

  private String extractActiveWindowTitle(AccessibilityNodeInfo scanRoot) {
    try {
      if (scanRoot != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
        AccessibilityWindowInfo win = scanRoot.getWindow();
        if (win != null && win.getTitle() != null) {
          String t = win.getTitle().toString().trim();
          if (!t.isEmpty()) {
            return t;
          }
        }
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        List<AccessibilityWindowInfo> windows = getWindows();
        if (windows != null) {
          for (AccessibilityWindowInfo w : windows) {
            if (w != null && w.isActive() && w.getTitle() != null) {
              String t = w.getTitle().toString().trim();
              if (!t.isEmpty()) {
                return t;
              }
            }
          }
        }
      }
    } catch (Throwable ignored) {
    }
    return "";
  }

  private static final java.util.Set<String> PROACTIVE_SKIP_PACKAGES =
      new java.util.HashSet<>(
          java.util.Arrays.asList(
              "com.android.systemui",
              "com.android.settings",
              "com.sec.android.app.launcher",
              "com.google.android.apps.nexuslauncher",
              "com.android.launcher",
              "com.android.launcher3",
              "com.samsung.android.honeyboard",
              "com.google.android.inputmethod.latin",
              "com.android.phone",
              "com.android.incallui"));

  private final java.util.LinkedHashMap<String, Long> mProactiveScanCache =
      new java.util.LinkedHashMap<String, Long>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<String, Long> eldest) {
          return size() > 64;
        }
      };

  private boolean evaluateProactiveBrainIfNeeded(
      String pkg,
      String activePageUrl,
      AccessibilityNodeInfo scanRoot,
      SearchScanContext searchCtx,
      boolean forceHomeOnBlock) {
    if (!SelfControlManager.isContextBrainEnabled(this) || pkg == null) {
      return false;
    }
    if (pkg.equals(getPackageName()) || PROACTIVE_SKIP_PACKAGES.contains(pkg)) {
      return false;
    }
    String screenText = collectBoundedScreenText(scanRoot, 40, 1500);
    String windowTitle = extractActiveWindowTitle(scanRoot);
    String urlSafe = activePageUrl != null ? activePageUrl : "";
    String key = pkg + "|" + urlSafe + "|" + windowTitle.hashCode() + "|" + screenText.hashCode();
    long nowMs = android.os.SystemClock.elapsedRealtime();
    synchronized (mProactiveScanCache) {
      Long prev = mProactiveScanCache.get(key);
      if (prev != null && (nowMs - prev) < 15000L) {
        return false;
      }
      mProactiveScanCache.put(key, nowMs);
    }
    boolean isSearch =
        (searchCtx != null && (searchCtx.isSearchResults || searchCtx.isSearchEntry))
            || ContextBrain.isSearchQueryUrl(activePageUrl);
    final Set<String> strictTopics = new HashSet<>(SelfControlManager.getBrainStrictTopics(this));
    final Set<String> allowedNotes = new HashSet<>(SelfControlManager.getBrainAllowedContextNotes(this));
    final String finalPkg = pkg;
    final String finalUrl = urlSafe;
    final String finalTitle = windowTitle;
    final String finalText = screenText;
    final boolean finalIsSearch = isSearch;
    final boolean finalForceHome = forceHomeOnBlock;
    BG_EXECUTOR.execute(
        () -> {
          try {
            ContextBrain.Evaluation eval =
                ContextBrain.evaluateProactiveContext(
                    finalPkg,
                    finalUrl,
                    finalTitle,
                    finalText,
                    finalIsSearch,
                    strictTopics,
                    allowedNotes);
            // Never hard-kick on unconfirmed BORDERLINE hits; only enforce high-confidence BLOCK.
            if (eval.verdict == ContextBrain.Verdict.BLOCK) {
              final String detail = humanSmartShieldDetail(eval.reason);
              getLockoutHandler()
                  .post(
                      () -> {
                        if (isServiceConnected()
                            && TextUtils.equals(finalPkg, mCurrentPackage)) {
                          triggerSmartExit(
                              finalPkg,
                              "Smart Shield blocked unsafe content",
                              detail,
                              finalForceHome);
                        }
                      });
            }
          } catch (Throwable t) {
            Log.w(TAG, "Proactive Smart Shield background scan failed", t);
          }
        });
    return false;
  }

  private static String humanSmartShieldDetail(String reason) {
    if ("user_strict_topic".equals(reason) || "telegram_user_strict_topic".equals(reason)) {
      return "Blocked topic matched";
    }
    if ("proactive_search_intent".equals(reason)
        || "search_query_strict".equals(reason)
        || "typed_input_strict".equals(reason)) {
      return "Sensitive search blocked";
    }
    if ("ml_proactive_high_risk".equals(reason) || "proactive_high_risk".equals(reason)) {
      return "Explicit content detected";
    }
    return "Unsafe page content";
  }

  static CompiledKeywordIndex buildDirectUrlBlocklistIndex(
      List<String> directUrls, Set<String> exceptions) {
    CompiledKeywordIndex idx = new CompiledKeywordIndex();
    Set<String> exc = exceptions != null ? exceptions : Collections.emptySet();
    if (directUrls != null && !directUrls.isEmpty()) {
      Set<String> roots = new HashSet<>();
      Set<String> subs = new HashSet<>();
      for (String u : directUrls) {
        String rawLower = u != null ? u.trim().toLowerCase(Locale.ROOT) : "";
        if ("*".equals(rawLower)) {
          continue;
        }
        String normPat = SelfControlManager.normalizeUrlPatternForPolicy(u);
        String normPatLower = normPat.toLowerCase(Locale.ROOT);
        String clean = SelfControlManager.normalizeBlockedUrlEntry(u);
        if (clean.isEmpty()
            || exc.contains(rawLower)
            || exc.contains(clean)
            || (!normPatLower.isEmpty() && exc.contains(normPatLower))) {
          continue;
        }
        if (!normPatLower.isEmpty() && (normPatLower.contains("/") || normPatLower.contains("?"))) {
          idx.addPathRule(normPatLower);
          continue;
        }
        if (clean.contains(".")) {
          roots.add(clean);
          subs.add(clean);
        }
      }
      idx.addDomainPack(roots, subs, null);
    }
    idx.setIgnoredKeywords(exc);
    return idx;
  }

  static CompiledKeywordIndex buildCascadeAndScreenUrlIndex(
      List<String> directUrls,
      List<String> cascadeUrls,
      boolean asKeywords,
      Set<String> exceptions) {
    CompiledKeywordIndex idx = new CompiledKeywordIndex();
    Set<String> exc = exceptions != null ? exceptions : Collections.emptySet();
    boolean hasAny = false;
    Set<String> roots = new HashSet<>();
    Set<String> subs = new HashSet<>();

    if (cascadeUrls != null && !cascadeUrls.isEmpty()) {
      hasAny = true;
      for (String u : cascadeUrls) {
        String rawLower = u != null ? u.trim().toLowerCase(Locale.ROOT) : "";
        if ("*".equals(rawLower)) {
          continue;
        }
        String normPat = SelfControlManager.normalizeUrlPatternForPolicy(u);
        String normPatLower = normPat.toLowerCase(Locale.ROOT);
        String clean = SelfControlManager.normalizeBlockedUrlEntry(u);
        if (clean.isEmpty()
            || exc.contains(rawLower)
            || exc.contains(clean)
            || (!normPatLower.isEmpty() && exc.contains(normPatLower))) {
          continue;
        }
        if (!normPatLower.isEmpty() && (normPatLower.contains("/") || normPatLower.contains("?"))) {
          idx.addPathRule(normPatLower);
          continue;
        }
        if (clean.contains(".")) {
          roots.add(clean);
          subs.add(clean);
          if (asKeywords) {
            String hostNoWww = clean.startsWith("www.") ? clean.substring(4) : clean;
            int dot = hostNoWww.indexOf('.');
            if (dot > 0) {
              String stem = hostNoWww.substring(0, dot);
              if (SelfControlManager.shouldIndexUrlStemAsKeyword(stem) && !exc.contains(stem)) {
                idx.addRule(stem);
              }
            }
          }
        } else {
          idx.addRule(clean);
        }
      }
    }

    if (directUrls != null && !directUrls.isEmpty()) {
      hasAny = true;
      for (String u : directUrls) {
        String rawLower = u != null ? u.trim().toLowerCase(Locale.ROOT) : "";
        if ("*".equals(rawLower)) {
          continue;
        }
        String normPat = SelfControlManager.normalizeUrlPatternForPolicy(u);
        String normPatLower = normPat.toLowerCase(Locale.ROOT);
        String clean = SelfControlManager.normalizeBlockedUrlEntry(u);
        if (clean.isEmpty()
            || exc.contains(rawLower)
            || exc.contains(clean)
            || (!normPatLower.isEmpty() && exc.contains(normPatLower))) {
          continue;
        }
        if (!normPatLower.isEmpty() && (normPatLower.contains("/") || normPatLower.contains("?"))) {
          continue;
        }
        if (clean.contains(".")) {
          if (asKeywords) {
            String hostNoWww = clean.startsWith("www.") ? clean.substring(4) : clean;
            int dot = hostNoWww.indexOf('.');
            if (dot > 0) {
              String stem = hostNoWww.substring(0, dot);
              if (SelfControlManager.shouldIndexUrlStemAsKeyword(stem) && !exc.contains(stem)) {
                idx.addRule(stem);
              }
            }
          }
        } else {
          idx.addRule(clean);
        }
      }
    }

    if (hasAny) {
      idx.addDomainPack(roots, subs, null);
      // Also detect Chromium's ERR_BLOCKED_BY_ADMINISTRATOR page so browser URL blocks are logged
      idx.addRule("err_blocked_by_administrator");
    }
    idx.setIgnoredKeywords(exc);
    return idx;
  }

  static CompiledKeywordIndex buildAllCustomUrlIndex(
      List<String> directUrls,
      List<String> cascadeUrls,
      boolean asKeywords,
      Set<String> exceptions) {
    CompiledKeywordIndex idx = new CompiledKeywordIndex();
    Set<String> exc = exceptions != null ? exceptions : Collections.emptySet();
    List<String> combined = SelfControlManager.mergeCustomBlockedUrlLists(directUrls, cascadeUrls);
    if (!combined.isEmpty()) {
      Set<String> roots = new HashSet<>();
      Set<String> subs = new HashSet<>();
      for (String u : combined) {
        String rawLower = u != null ? u.trim().toLowerCase(Locale.ROOT) : "";
        if ("*".equals(rawLower)) {
          continue;
        }
        String normPat = SelfControlManager.normalizeUrlPatternForPolicy(u);
        String normPatLower = normPat.toLowerCase(Locale.ROOT);
        String clean = SelfControlManager.normalizeBlockedUrlEntry(u);
        if (clean.isEmpty()
            || exc.contains(rawLower)
            || exc.contains(clean)
            || (!normPatLower.isEmpty() && exc.contains(normPatLower))) {
          continue;
        }
        if (!normPatLower.isEmpty() && (normPatLower.contains("/") || normPatLower.contains("?"))) {
          idx.addPathRule(normPatLower);
          continue;
        }
        if (clean.contains(".")) {
          roots.add(clean);
          subs.add(clean);
          if (asKeywords) {
            String hostNoWww = clean.startsWith("www.") ? clean.substring(4) : clean;
            int dot = hostNoWww.indexOf('.');
            if (dot > 0) {
              String stem = hostNoWww.substring(0, dot);
              if (SelfControlManager.shouldIndexUrlStemAsKeyword(stem) && !exc.contains(stem)) {
                idx.addRule(stem);
              }
            }
          }
        } else {
          idx.addRule(clean);
        }
      }
      idx.addDomainPack(roots, subs, null);
      // Also detect Chromium's ERR_BLOCKED_BY_ADMINISTRATOR page so browser URL blocks are logged
      idx.addRule("err_blocked_by_administrator");
    }
    idx.setIgnoredKeywords(exc);
    return idx;
  }

  private CompiledKeywordIndex getDirectUrlBlocklistIndex() {
    String rawUrls = SelfControlManager.getBrowserUrlBlocklistRaw(this);
    String excRaw = SelfControlManager.getBuiltinPackExceptionsRaw(this);
    String sig = rawUrls + "||" + excRaw;
    if (!TextUtils.equals(sig, sCachedDirectUrlBlocklistSig)
        || sCachedDirectUrlBlocklistIndex == null) {
      sCachedDirectUrlBlocklistSig = sig;
      sCachedDirectUrlBlocklistIndex =
          buildDirectUrlBlocklistIndex(
              SelfControlManager.getBrowserUrlBlocklist(this),
              SelfControlManager.getBuiltinPackExceptionsSet(this));
    }
    return sCachedDirectUrlBlocklistIndex;
  }

  private CompiledKeywordIndex getCascadeAndScreenUrlIndex() {
    String rawUrls = SelfControlManager.getBrowserUrlBlocklistRaw(this);
    String rawCascade = SelfControlManager.getCascadeBlockedSitesRaw(this);
    boolean asKeywords = SelfControlManager.isUrlBlocklistAsKeywordsEnabled(this);
    String excRaw = SelfControlManager.getBuiltinPackExceptionsRaw(this);
    String sig = rawUrls + "||" + rawCascade + "||" + asKeywords + "||" + excRaw;
    if (!TextUtils.equals(sig, sCachedCascadeUrlBlocklistSig)
        || sCachedCascadeUrlBlocklistIndex == null) {
      sCachedCascadeUrlBlocklistSig = sig;
      sCachedCascadeUrlBlocklistIndex =
          buildCascadeAndScreenUrlIndex(
              SelfControlManager.getBrowserUrlBlocklist(this),
              SelfControlManager.getCascadeBlockedSites(this),
              asKeywords,
              SelfControlManager.getBuiltinPackExceptionsSet(this));
    }
    return sCachedCascadeUrlBlocklistIndex;
  }

  private CompiledKeywordIndex getUrlBlocklistIndex() {
    String rawUrls = SelfControlManager.getBrowserUrlBlocklistRaw(this);
    String rawCascade = SelfControlManager.getCascadeBlockedSitesRaw(this);
    boolean asKeywords = SelfControlManager.isUrlBlocklistAsKeywordsEnabled(this);
    String excRaw = SelfControlManager.getBuiltinPackExceptionsRaw(this);
    String sig = rawUrls + "||" + rawCascade + "||" + asKeywords + "||" + excRaw;
    if (!TextUtils.equals(sig, sCachedUrlBlocklistSig) || sCachedUrlBlocklistIndex == null) {
      sCachedUrlBlocklistSig = sig;
      sCachedUrlBlocklistIndex =
          buildAllCustomUrlIndex(
              SelfControlManager.getBrowserUrlBlocklist(this),
              SelfControlManager.getCascadeBlockedSites(this),
              asKeywords,
              SelfControlManager.getBuiltinPackExceptionsSet(this));
    }
    return sCachedUrlBlocklistIndex;
  }

  private CompiledKeywordIndex getSettingsSectionsIndex() {
    String raw = SelfControlManager.getBlockedSettingsSectionsRaw(this);
    if (!TextUtils.equals(raw, sCachedSettingsSectionsRaw) || sCachedSettingsSectionsIndex == null) {
      sCachedSettingsSectionsRaw = raw;
      String expanded = expandBlockedSettingsAliases(raw);
      sCachedSettingsSectionsIndex = CompiledKeywordIndex.compile(expanded);
    }
    return sCachedSettingsSectionsIndex;
  }

  static String expandBlockedSettingsAliases(String raw) {
    if (raw == null || raw.isEmpty()) {
      return "";
    }
    // Keep bare "proxy" and "ip settings" out of the generic visibleScreen index:
    // Wi-Fi details screens passively display "Proxy: None" and "IP settings: DHCP",
    // which would otherwise lock users out of Wi-Fi Settings altogether. Those two
    // controls are matched strictly by matchTargetedWifiSubcontrolScreen/Click().
    StringBuilder filtered = new StringBuilder();
    for (String part : COMMA_OR_NEWLINE.split(raw)) {
      String trimmed = part.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      String tokenLower = trimmed.toLowerCase(Locale.ROOT);
      if ("proxy".equals(tokenLower)
          || "wi-fi proxy".equals(tokenLower)
          || "wifi proxy".equals(tokenLower)
          || "ip settings".equals(tokenLower)) {
        continue;
      }
      if (filtered.length() > 0) {
        filtered.append(',');
      }
      filtered.append(trimmed);
    }
    if (filtered.length() == 0) {
      return "";
    }
    StringBuilder sb = new StringBuilder(filtered.toString());
    String lower = filtered.toString().toLowerCase(Locale.ROOT);
    if (lower.contains("developer options") || lower.contains("developer settings")) {
      sb.append(",developer options,developer settings,usb debugging,wireless debugging,oem unlocking");
    }
    if (lower.contains("date & time") || lower.contains("date and time")) {
      sb.append(",date & time,date and time,automatic date and time,set time automatically");
    }
    if (lower.contains("private dns")) {
      sb.append(",private dns,private dns provider,private dns mode");
    }
    if (lower.contains("vpn")) {
      sb.append(",vpn,always-on vpn,vpn settings");
    }
    if (lower.contains("default apps")) {
      sb.append(",default apps,choose default apps,browser app,home app,digital assistant app");
    }
    if (lower.contains("opening links")) {
      sb.append(",opening links,open supported links,supported web addresses");
    }
    if (lower.contains("multiple users")) {
      sb.append(",multiple users,guest user,add user,multi-user");
    }
    if (lower.contains("device admin")) {
      sb.append(",device admin apps,device admin,device administrators,phone administrators,admin apps");
    }
    if (lower.contains("install unknown apps") || lower.contains("unknown apps")) {
      sb.append(",install unknown apps,unknown apps,install other apps");
    }
    if (lower.contains("special app access") || lower.contains("special access")) {
      sb.append(",special app access,special access,special app permissions");
    }
    if (lower.contains("language") || lower.contains("keyboard")) {
      sb.append(",language & keyboard,languages & input,on-screen keyboard,manage keyboards,keyboard list and default,virtual keyboard,default keyboard");
    }
    if (lower.contains("wi-fi") || lower.contains("wifi")) {
      sb.append(",wi-fi,wifi,internet,saved networks,wi-fi preferences,network preferences");
    }
    if (lower.contains("bluetooth")) {
      sb.append(",bluetooth,pair new device,paired devices");
    }
    if (lower.contains("mobile network")) {
      sb.append(",mobile network,mobile networks,sims,sim cards,sim card manager,cellular networks");
    }
    if (lower.contains("access point names")) {
      sb.append(",access point names,apns");
    }
    if (lower.contains("data usage")) {
      sb.append(",data usage,data saver,mobile data usage,billing cycle");
    }
    if (lower.contains("airplane mode")) {
      sb.append(",airplane mode,flight mode");
    }
    if (lower.contains("hotspot") || lower.contains("tethering")) {
      sb.append(",hotspot,tethering,mobile hotspot,portable hotspot,hotspot & tethering,mobile hotspot and tethering");
    }
    if (lower.contains("nfc")) {
      sb.append(",nfc,contactless payments,nfc and contactless payments");
    }
    if (lower.contains("cast")) {
      sb.append(",cast,smart view,wireless display,screen cast");
    }
    if (lower.contains("quick share")) {
      sb.append(",quick share,nearby share,android auto");
    }
    if (lower.contains("manage apps")) {
      sb.append(",manage apps,all apps,app management,app info");
    }
    if (lower.contains("dual apps")) {
      sb.append(",dual apps,dual messenger,app cloner,parallel apps,clone apps");
    }
    if (lower.contains("lock screen & biometrics") || lower.contains("lock screen")) {
      sb.append(",screen lock,screen lock type,lock screen,fingerprint,face recognition,face unlock,biometrics,biometrics and security");
    }
    if (lower.contains("passwords & accounts")) {
      sb.append(",passwords & accounts,passwords & passkeys,passkeys & accounts,manage accounts,users & accounts,accounts and backup,autofill service,add account");
    }
    if (lower.contains("secure folder")
        || lower.contains("second space")
        || lower.contains("private space")) {
      sb.append(",secure folder,second space,private space,private safe,app lock");
    }
    if (lower.contains("reset options") || lower.contains("factory reset")) {
      sb.append(",reset options,factory reset,erase all data,reset wi-fi,reset network settings,reset all settings,reset accessibility settings,reset mobile network settings");
    }
    if (lower.contains("battery optimization")) {
      sb.append(",battery optimization,app battery usage,background usage limits,never auto sleeping apps,deep sleeping apps");
    }
    return sb.toString();
  }

  private static boolean hasSettingsSectionToken(String rawSections, String... targets) {
    if (rawSections == null || rawSections.isEmpty() || targets == null) {
      return false;
    }
    for (String part : COMMA_OR_NEWLINE.split(rawSections)) {
      String token = part.trim().toLowerCase(Locale.ROOT);
      for (String target : targets) {
        if (target.equals(token)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Matches Wi-Fi Proxy / IP settings only when their actual configuration dialog or edit fields
   * are active — never when "Proxy: None" or "IP settings: DHCP" is passively displayed on a Wi-Fi
   * network details screen.
   */
  static String matchTargetedWifiSubcontrolScreen(
      String rawSections, String toolbarTitle, String visibleScreen) {
    if (rawSections == null || rawSections.isEmpty()) {
      return null;
    }
    String tTitle = toolbarTitle == null ? "" : toolbarTitle.trim().toLowerCase(Locale.ROOT);
    String screen = visibleScreen == null ? "" : visibleScreen.toLowerCase(Locale.ROOT);

    if (hasSettingsSectionToken(rawSections, "proxy", "wi-fi proxy", "wifi proxy")) {
      if ("proxy".equals(tTitle) || "wi-fi proxy".equals(tTitle) || "wifi proxy".equals(tTitle)) {
        return "proxy";
      }
      if (screen.contains("proxy hostname")
          || screen.contains("proxy host name")
          || screen.contains("proxy port")
          || screen.contains("bypass proxy for")
          || screen.contains("proxy auto-config")
          || screen.contains("pac url")
          || (screen.contains("proxy")
              && screen.contains("manual")
              && screen.contains("none")
              && !screen.contains("forget")
              && !screen.contains("auto-reconnect")
              && !screen.contains("mac address")
              && !screen.contains("ip settings"))) {
        return "proxy";
      }
    }

    if (hasSettingsSectionToken(rawSections, "ip settings")) {
      if ("ip settings".equals(tTitle)) {
        return "ip settings";
      }
      if ((screen.contains("dhcp") && screen.contains("static"))
          || (screen.contains("gateway")
              && (screen.contains("network prefix length") || screen.contains("dns 1")))) {
        return "ip settings";
      }
    }
    return null;
  }

  /**
   * Matches taps specifically targeting the "Proxy" or "IP settings" preference rows inside
   * Settings, ignoring Wi-Fi network rows or outer container nodes.
   */
  static String matchTargetedWifiSubcontrolClick(String rawSections, String clicked) {
    if (rawSections == null || rawSections.isEmpty() || clicked == null) {
      return null;
    }
    String c = WHITESPACE_RUN.matcher(clicked.trim().toLowerCase(Locale.ROOT)).replaceAll(" ");
    if (c.isEmpty()
        || c.length() > 72
        || c.contains("forget")
        || c.contains("mac address")
        || c.contains("auto-reconnect")) {
      return null;
    }
    if ((c.startsWith("wi-fi ") && !c.startsWith("wi-fi proxy"))
        || c.startsWith("wifi ") && !c.startsWith("wifi proxy")
        || c.startsWith("internet")
        || c.startsWith("connections")
        || c.startsWith("network")) {
      return null;
    }
    if (hasSettingsSectionToken(rawSections, "proxy", "wi-fi proxy", "wifi proxy")) {
      if ("proxy".equals(c)
          || "wi-fi proxy".equals(c)
          || "wifi proxy".equals(c)
          || c.startsWith("proxy ")
          || c.startsWith("proxy,")
          || c.startsWith("proxy:")) {
        return "proxy";
      }
    }
    if (hasSettingsSectionToken(rawSections, "ip settings")) {
      if ("ip settings".equals(c)
          || c.startsWith("ip settings ")
          || c.startsWith("ip settings,")
          || c.startsWith("ip settings:")) {
        return "ip settings";
      }
    }
    return null;
  }

  private CompiledKeywordIndex getTelegramWhitelistIndex() {
    String raw = SelfControlManager.getTelegramWhitelistRaw(this);
    if (!TextUtils.equals(raw, sCachedTelegramWhitelistRaw)
        || sCachedTelegramWhitelistIndex == null) {
      sCachedTelegramWhitelistRaw = raw;
      sCachedTelegramWhitelistIndex = CompiledKeywordIndex.compile(raw);
    }
    return sCachedTelegramWhitelistIndex;
  }

  private Map<String, Set<String>> getCompanionLabelsCached(Set<String> companions) {
    if (companions == null || companions.isEmpty()) {
      return java.util.Collections.emptyMap();
    }
    String sig = TextUtils.join(",", companions) + "|" + Locale.getDefault().toLanguageTag();
    if (!TextUtils.equals(sig, sCachedCompanionAppsSig) || sCachedCompanionLabelsMap == null) {
      Map<String, Set<String>> map = new HashMap<>();
      for (String pkg : companions) {
        Set<String> labels = SelfControlManager.getCompanionLabels(this, pkg);
        String appLabel = SelfControlManager.getAppLabel(this, pkg).toLowerCase(Locale.ROOT);
        if (appLabel.length() >= 3) {
          labels.add(appLabel);
        }
        labels.add(pkg.toLowerCase(Locale.ROOT));
        if (getPackageName().equals(pkg)) {
          labels.add("coredpc");
          labels.add("core dpc");
          labels.add("testdpc");
          labels.add("test dpc");
          labels.add("coredpc service");
        }
        if ("com.microsoft.appmanager".equals(pkg)) {
          labels.add("link to windows");
          labels.add("com.samsung.android.mdx");
        }
        map.put(pkg, labels);
      }
      sCachedCompanionLabelsMap = map;
      sCachedCompanionAppsSig = sig;
    }
    return sCachedCompanionLabelsMap;
  }

  @Override
  protected void onServiceConnected() {
    super.onServiceConnected();
    sInstance = this;
    sIsServiceConnected = true;
    Log.i(TAG, "SelfControlAccessibilityService connected!");
    try {
      AccessibilityServiceInfo info = getServiceInfo();
      if (info != null) {
        info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_ENHANCED_WEB_ACCESSIBILITY;
        info.notificationTimeout = 80L;
        setServiceInfo(info);
      }
    } catch (Throwable t) {
      Log.w(TAG, "Error configuring AccessibilityServiceInfo flags", t);
    }
    try {
      SelfControlManager.checkAndNotifyZeroDelay(this);
      SelfControlManager.applyBrowserAndWebViewPolicies(this);
      // Auto-enable only on initial setup before the user has explicitly saved a preference
      if (!SelfControlManager.hasLockAccessibilityInSettingsPreference(this)
          && !SelfControlManager.isLockAccessibilityInSettingsEnabled(this)
          && !SelfControlManager.hasPendingChange(
              this, SelfControlManager.ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS)) {
        SelfControlManager.setLockAccessibilityInSettingsDirect(this, true);
        Log.i(TAG, "Auto-enabled Lock Accessibility in Settings on initial setup");
      }

      // Ensure private communication apps (WhatsApp, Signal, SMS) are never trapped in Full Scan tiers
      Set<String> ugc = SelfControlManager.getHighRiskUgcPackages(this);
      boolean modified = false;
      java.util.Iterator<String> it = ugc.iterator();
      while (it.hasNext()) {
        String p = it.next();
        if (SelfControlManager.isPrivateCommunicationApp(p)) {
          it.remove();
          modified = true;
        }
      }
      if (modified) {
        SelfControlManager.setHighRiskUgcPackagesDirect(this, ugc);
      }
      dismissSettingsLockoutOverlayImmediate();
      getLockoutHandler()
          .postDelayed(
              () -> {
                if (sIsServiceConnected
                    && !SelfControlManager.isBankingA11yPauseActive(
                        SelfControlAccessibilityService.this)) {
                  runTrailingActiveWindowScan(false);
                }
              },
              180L);
    } catch (Throwable t) {
      Log.w(TAG, "Error in onServiceConnected", t);
    }
  }

  /**
   * Immediately requests AccessibilityManagerService to unbind this service before launching or
   * settling a banking session, avoiding SettingsObserver latency.
   */
  public static boolean disableSelfForBankingPause() {
    SelfControlAccessibilityService svc = sInstance;
    if (svc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      try {
        svc.disableSelf();
        return true;
      } catch (Throwable t) {
        Log.w(TAG, "disableSelfForBankingPause failed", t);
      }
    }
    return false;
  }

  @Override
  public boolean onUnbind(Intent intent) {
    sIsServiceConnected = false;
    dismissSettingsLockoutOverlayImmediate();
    detachAllPooledOverlays();
    Log.w(TAG, "SelfControlAccessibilityService unbound!");
    try {
      final Context appCtx = getApplicationContext();
      if (!SelfControlManager.isHealingAccessibility()
          && !SelfControlManager.isBankingA11yPauseActive(appCtx)
          && SelfControlManager.isLockAccessibilityInSettingsEnabled(appCtx)) {
        getLockoutHandler()
            .postDelayed(
                () -> {
                  if (!sIsServiceConnected
                      && !SelfControlManager.isBankingA11yPauseActive(appCtx)
                      && SelfControlManager.isLockAccessibilityInSettingsEnabled(appCtx)) {
                    SelfControlManager.healStuckAccessibilityServices(
                        appCtx, false, "onUnbind-watchdog");
                  }
                },
                1500L);
      }
    } catch (Throwable ignored) {
    }
    return super.onUnbind(intent);
  }

  @Override
  public void onDestroy() {
    sIsServiceConnected = false;
    if (sInstance == this) {
      sInstance = null;
    }
    if (mSmartPicker != null) {
      mSmartPicker.stop();
    }
    dismissBrowserScrollSyncCurtain();
    dismissSettingsLockoutOverlayImmediate();
    detachAllPooledOverlays();
    clearCachedShieldNodes();
    mLastSwitchRevertMillis.clear();
    if (mLockoutHandler != null) {
      mLockoutHandler.removeCallbacksAndMessages(null);
    }
    super.onDestroy();
  }

  @Override
  public void onAccessibilityEvent(AccessibilityEvent event) {
    if (SelfControlManager.isMigratedDormantLegacy(this)) {
      disableSelfForBankingPause();
      return;
    }
    if (event == null) {
      return;
    }
    PowerManager pm = getSystemService(PowerManager.class);
    if (pm != null && !pm.isInteractive()) {
      return;
    }
    try {
      handleAccessibilityEventInternal(event);
    } catch (Throwable t) {
      Log.w(TAG, "Recovered from unexpected exception in onAccessibilityEvent", t);
    }
  }

  private long mLastMultiWindowScanMillis = 0L;
  private long mLastOverlayWindowMutationMs = 0L;
  private Set<String> mCachedLauncherPkgs = Collections.emptySet();
  private long mCachedLauncherPkgsMs = 0L;
  private Map<String, String> mCachedBankingLabels = Collections.emptyMap();
  private Set<String> mCachedBankingPkgs = Collections.emptySet();
  private long mCachedBankingLabelsMs = 0L;

  private Map<String, String> getCachedBankingAppLabels() {
    Set<String> bankingPkgs = SelfControlManager.getBankingA11yPausePackages(this);
    if (bankingPkgs.isEmpty()) {
      mCachedBankingPkgs = Collections.emptySet();
      mCachedBankingLabels = Collections.emptyMap();
      return mCachedBankingLabels;
    }
    long now = System.currentTimeMillis();
    if (bankingPkgs.equals(mCachedBankingPkgs)
        && !mCachedBankingLabels.isEmpty()
        && (now - mCachedBankingLabelsMs) < 30_000L) {
      return mCachedBankingLabels;
    }
    Map<String, String> labels = new HashMap<>();
    for (String pkg : bankingPkgs) {
      if (!SelfControlManager.isEligibleForBankingA11yPause(this, pkg)) {
        continue;
      }
      String label = SelfControlManager.getAppLabel(this, pkg);
      if (!TextUtils.isEmpty(label)) {
        labels.put(pkg, label.trim());
      }
    }
    mCachedBankingPkgs = new HashSet<>(bankingPkgs);
    mCachedBankingLabels = labels;
    mCachedBankingLabelsMs = now;
    return mCachedBankingLabels;
  }

  private Set<String> getCachedLauncherPackages() {
    long now = System.currentTimeMillis();
    if (mCachedLauncherPkgs.isEmpty() || (now - mCachedLauncherPkgsMs) > 30_000L) {
      mCachedLauncherPkgs = SelfControlManager.getInstalledLauncherPackages(this);
      mCachedLauncherPkgsMs = now;
    }
    return mCachedLauncherPkgs;
  }

  private boolean isHomeLauncherPackage(String pkg) {
    if (TextUtils.isEmpty(pkg)) {
      return false;
    }
    return getCachedLauncherPackages().contains(pkg);
  }

  private boolean hasOtherInteractiveAppWindow(String allowedPkg) {
    try {
      List<AccessibilityWindowInfo> windows = getWindows();
      if (windows == null || windows.isEmpty()) {
        return false;
      }
      Set<String> launchers = getCachedLauncherPackages();
      String selfPkg = getPackageName();
      for (AccessibilityWindowInfo w : windows) {
        if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
          continue;
        }
        Rect bounds = new Rect();
        w.getBoundsInScreen(bounds);
        if (bounds.width() < 200 || bounds.height() < 200) {
          continue;
        }
        AccessibilityNodeInfo root = null;
        try {
          root = w.getRoot();
          if (root != null && root.getPackageName() != null) {
            String winPkg = root.getPackageName().toString();
            if (!TextUtils.isEmpty(winPkg)
                && !winPkg.equals(allowedPkg)
                && !winPkg.equals(selfPkg)
                && !"com.android.systemui".equals(winPkg)
                && !"com.samsung.android.app.cocktailbarservice".equals(winPkg)
                && !"com.samsung.android.app.smartcapture".equals(winPkg)
                && !"com.samsung.android.app.clipboardedge".equals(winPkg)
                && !"com.samsung.android.lool".equals(winPkg)
                && !winPkg.contains("inputmethod")
                && !winPkg.contains("keyboard")
                && !launchers.contains(winPkg)) {
              return true;
            }
          }
        } catch (Throwable ignored) {
        } finally {
          if (root != null) {
            try {
              root.recycle();
            } catch (Exception ignored) {
            }
          }
        }
      }
    } catch (Throwable ignored) {
    }
    return false;
  }

  private void collectNodeTextCandidates(
      AccessibilityNodeInfo node, List<String> candidates, int depth, int[] visitedCount) {
    if (node == null || depth > 3 || visitedCount[0] >= 20) {
      return;
    }
    visitedCount[0]++;
    if (node.getText() != null) {
      String t = node.getText().toString().trim();
      if (!t.isEmpty()) {
        candidates.add(t);
      }
    }
    if (node.getContentDescription() != null) {
      String cd = node.getContentDescription().toString().trim();
      if (!cd.isEmpty()) {
        candidates.add(cd);
      }
    }
    if (depth == 3) {
      return;
    }
    int childCount = node.getChildCount();
    for (int i = 0; i < childCount && visitedCount[0] < 20; i++) {
      AccessibilityNodeInfo child = null;
      try {
        child = node.getChild(i);
        if (child != null) {
          collectNodeTextCandidates(child, candidates, depth + 1, visitedCount);
        }
      } catch (Throwable ignored) {
      } finally {
        if (child != null) {
          try {
            child.recycle();
          } catch (Exception ignored) {
          }
        }
      }
    }
  }

  private String matchBankingAppFromLauncherClick(AccessibilityEvent event) {
    if (event == null || !SelfControlManager.canUseBankingA11yPause(this)) {
      return null;
    }
    Map<String, String> bankingLabels = getCachedBankingAppLabels();
    if (bankingLabels.isEmpty()) {
      return null;
    }
    List<String> candidates = new ArrayList<>();
    if (event.getContentDescription() != null) {
      String cd = event.getContentDescription().toString().trim();
      if (!cd.isEmpty()) {
        candidates.add(cd);
      }
    }
    if (event.getText() != null) {
      for (CharSequence cs : event.getText()) {
        if (cs != null) {
          String t = cs.toString().trim();
          if (!t.isEmpty()) {
            candidates.add(t);
          }
        }
      }
    }
    AccessibilityNodeInfo source = null;
    try {
      source = event.getSource();
      if (source != null) {
        collectNodeTextCandidates(source, candidates, 0, new int[] {0});
      }
    } catch (Throwable ignored) {
    } finally {
      if (source != null) {
        try {
          source.recycle();
        } catch (Exception ignored) {
        }
      }
    }
    if (candidates.isEmpty()) {
      return null;
    }
    for (Map.Entry<String, String> entry : bankingLabels.entrySet()) {
      String trimmedLabel = entry.getValue();
      for (String cand : candidates) {
        if (SelfControlManager.matchesAppLabelCandidate(trimmedLabel, cand)) {
          return entry.getKey();
        }
      }
    }
    return null;
  }

  private static boolean isGenericLayoutClassName(String cls) {
    if (cls == null || cls.isEmpty()) {
      return true;
    }
    return cls.startsWith("android.widget.")
        || cls.startsWith("android.view.")
        || cls.startsWith("androidx.recyclerview.")
        || cls.startsWith("androidx.viewpager")
        || cls.startsWith("androidx.core.widget.")
        || cls.equals("android.app.Dialog");
  }

  private void transitionForegroundPackage(
      String nextPkg, String nextActivity, boolean isExplicitActivityTransition) {
    if (TextUtils.isEmpty(nextPkg) || getPackageName().equals(nextPkg)) {
      return;
    }
    String sanitizedActivity =
        !isGenericLayoutClassName(nextActivity) ? nextActivity : "";
    boolean pkgChanged = !TextUtils.equals(mCurrentPackage, nextPkg);
    if (!pkgChanged) {
      if (!sanitizedActivity.isEmpty()) {
        mCurrentActivity = sanitizedActivity;
      }
      return;
    }
    mCachedScrollScreenTextMillis = 0L;
    mLastSettingsContentChangeMillis = 0L;
    mLastContentChangeScanMillis = 0L;
    mPendingSnapshotVerifyPkg = "";
    mPendingSnapshotVerifyUntilMs = 0L;
    clearCachedShieldNodes();
    if (!shouldPreserveActiveAppInfoOnPackage(nextPkg)) {
      clearActiveProtectedAppInfo();
    }
    dismissBrowserScrollSyncCurtain();
    dismissMicroShieldOverlays();
    mCurrentPackage = nextPkg;
    mCurrentActivity = sanitizedActivity;
    if (!isBrowserPackage(nextPkg)
        && !"com.android.systemui".equals(nextPkg)
        && !isRegisteredImeOrLauncherPackage(nextPkg)
        && !isSettingsPackage(nextPkg)) {
      mLastNonBrowserPackage = nextPkg;
      mLastNonBrowserForegroundMillis = System.currentTimeMillis();
    }
    if (isExplicitActivityTransition && !sanitizedActivity.isEmpty()) {
      mPendingWindowTransitionPkg = nextPkg;
      mPendingWindowTransitionUntilMs = System.currentTimeMillis() + 300L;
    } else if (!TextUtils.equals(mPendingWindowTransitionPkg, nextPkg)) {
      mPendingWindowTransitionPkg = "";
      mPendingWindowTransitionUntilMs = 0L;
    }
    tryRestoreShieldSnapshotOnPackageReturn(nextPkg, sanitizedActivity);
  }

  private void handleAccessibilityEventInternal(AccessibilityEvent event) {
    String eventPkg = event.getPackageName() != null ? event.getPackageName().toString() : "";
    int eventType = event.getEventType();

    // Ignore events originating from our own AccessibilityService overlay window
    if (getPackageName().equals(eventPkg)) {
      return;
    }
    if (eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        && TextUtils.isEmpty(eventPkg)
        && (System.currentTimeMillis() - mLastOverlayWindowMutationMs) < 65L) {
      return;
    }

    // Pre-emptive Banking Auto-Pause on Launcher / Recents / Edge Panel icon tap BEFORE any heavier work
    if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
        && (isHomeLauncherPackage(eventPkg)
            || "com.sec.android.app.launcher".equals(eventPkg)
            || "com.samsung.android.app.cocktailbarservice".equals(eventPkg))) {
      try {
        String bankingPkg = matchBankingAppFromLauncherClick(event);
        if (bankingPkg != null && !hasOtherInteractiveAppWindow(bankingPkg)) {
          SelfControlManager.startBankingA11yPause(this, bankingPkg, true, "Launcher tap");
          return;
        }
      } catch (Throwable t) {
        Log.w(TAG, "Banking launcher click pre-pause failed", t);
      }
    }

    // Immediate Banking Auto-Pause if ANY window or content event arrives directly from a banking app
    if ((eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            || eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED)
        && !TextUtils.isEmpty(eventPkg)
        && getCachedBankingAppLabels().containsKey(eventPkg)
        && SelfControlManager.canUseBankingA11yPause(this)
        && !hasOtherInteractiveAppWindow(eventPkg)) {
      SelfControlManager.startBankingA11yPause(this, eventPkg, false, "Window launch");
      return;
    }

    // 0. Always update mCurrentActivity / mCurrentPackage FIRST on window state changes
    //    (including launcher/SystemUI transitions) so mCurrentActivity is never stale when returning to Settings!
    if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !TextUtils.isEmpty(eventPkg)) {
      if (!isSettingsPackage(eventPkg)
          && !"android".equals(eventPkg)
          && !getPackageName().equals(eventPkg)
          && !"com.android.systemui".equals(eventPkg)
          && !eventPkg.contains("inputmethod")
          && !eventPkg.contains("keyboard")) {
        SelfControlManager.clearSafeSpecialPermissionPass();
      }
      CharSequence clsSeqEarly = event.getClassName();
      String candClsEarly = clsSeqEarly != null ? clsSeqEarly.toString() : "";
      if (!isTransientSystemOverlay(eventPkg, candClsEarly)) {
        transitionForegroundPackage(eventPkg, candClsEarly, !isGenericLayoutClassName(candClsEarly));
        if (SelfControlManager.isBankingA11yPausePackage(this, eventPkg)
            && SelfControlManager.canUseBankingA11yPause(this)
            && !hasOtherInteractiveAppWindow(eventPkg)) {
          SelfControlManager.startBankingA11yPause(this, eventPkg, false, "Window launch");
          return;
        }
      }
    }

    // Text changes: schedule debounced trailing scan so when user types or pauses,
    // the full window and active search input are evaluated without interrupting keystroke rendering!
    if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
      if (isBrowserPackage(eventPkg)) {
        mLastMatchedBrowserShieldMs = 0L;
        mCachedScrollScreenTextMillis = 0L;
      }
      if (!isSettingsPackage(eventPkg) && !isScanExemptPackage(eventPkg)) {
        scheduleTrailingContentScan(eventPkg);
      }
      return;
    }

    // Custom UI Element Button/Switch Blocker (applies to both Settings and third-party apps)
    if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
      try {
        if (handleCustomElementClick(event, eventPkg)) {
          return;
        }
      } catch (Throwable t) {
        Log.w(TAG, "Custom element click guard failed", t);
      }
    }

    // Pre-emptive click guard for non-Settings apps (search results, links, suggestions).
    if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && !isSettingsPackage(eventPkg)) {
      try {
        if (handleBlockedClick(event, eventPkg)) {
          return;
        }
      } catch (Throwable t) {
        Log.w(TAG, "Click guard failed", t);
      }
    }

    // Pre-emptive click ejection: the moment the user taps a protected app's row in Settings
    // (Accessibility list, Apps list...), eject BEFORE the detail page is even created.
    if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && isSettingsPackage(eventPkg)) {
      try {
        if (handlePreemptiveProtectedClick(event, eventPkg)) {
          return;
        }
      } catch (Throwable t) {
        Log.w(TAG, "Preemptive click check failed", t);
      }
    }

    boolean isSettingsEvent = isSettingsPackage(eventPkg) || "android".equals(eventPkg);

    // Debounce high-frequency content changes and scroll events BEFORE making Binder IPC calls
    // (getRootInActiveWindow / getSource) so rapid consecutive trials or animations never backlog the main looper!
    // Note: TYPE_WINDOW_STATE_CHANGED and TYPE_VIEW_CLICKED always execute with 0ms lag.
    long nowEarly = System.currentTimeMillis();
    if (isSettingsEvent) {
      if (eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
        if (nowEarly - mLastSettingsScrollMillis > ACTIVE_SCROLL_SHIELD_WINDOW_MS) {
          mLastSettingsScrollY = -1;
          mLastSettingsScrollDir = 0;
          mLastSettingsScrollStepPx = 0;
        }
        mLastSettingsScrollMillis = nowEarly;
        int scrollDeltaY = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? event.getScrollDeltaY() : 0;
        int scrollDeltaX = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? event.getScrollDeltaX() : 0;
        int scrollY = event.getScrollY();
        int stepPx = computeScrollStepPx(scrollDeltaY, scrollDeltaX, scrollY, mLastSettingsScrollY);
        if (stepPx >= 0) {
          mLastSettingsScrollStepPx = stepPx;
        }
        int detectedDir =
            detectScrollElementDirection(scrollDeltaY, scrollY, mLastSettingsScrollY, -1, -1);
        if (detectedDir != 0) {
          mLastSettingsScrollDir = detectedDir;
        }
        if (scrollY >= 0) {
          mLastSettingsScrollY = scrollY;
        }
        if (hasActiveShieldRulesForPackage(eventPkg)) {
          scheduleScrollShieldSettleSyncs(eventPkg);
        }
        if (nowEarly - mLastSettingsContentChangeMillis < SETTINGS_SCROLL_FULL_SCAN_DEBOUNCE_MS) {
          if (hasActiveShieldRulesForPackage(eventPkg)) {
            syncActiveShieldsAtFrameRate(eventPkg, nowEarly);
          }
          scheduleTrailingSettingsScan();
          return;
        }
        mLastSettingsContentChangeMillis = nowEarly;
      } else if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
        boolean samePkg = TextUtils.equals(eventPkg, mCurrentPackage);
        boolean allowCrossPkgResolve =
            !samePkg && (nowEarly - mLastCrossPkgResolveMillis >= 50L);
        if (allowCrossPkgResolve) {
          mLastCrossPkgResolveMillis = nowEarly;
        }
        boolean inActiveSettingsScroll =
            (nowEarly - mLastSettingsScrollMillis < ACTIVE_SCROLL_SHIELD_WINDOW_MS);
        long settingsDebounceMs =
            inActiveSettingsScroll
                ? SETTINGS_SCROLL_FULL_SCAN_DEBOUNCE_MS
                : (!TextUtils.isEmpty(mActiveProtectedAppInfoPkg)
                    ? 28L
                    : SETTINGS_CONTENT_CHANGE_DEBOUNCE_MS);
        if (!allowCrossPkgResolve
            && nowEarly - mLastSettingsContentChangeMillis < settingsDebounceMs) {
          if (inActiveSettingsScroll && hasActiveShieldRulesForPackage(eventPkg)) {
            syncActiveShieldsAtFrameRate(eventPkg, nowEarly);
          }
          scheduleTrailingSettingsScan();
          return;
        }
        mLastSettingsContentChangeMillis = nowEarly;
      }
    } else {
      boolean hasShields = hasActiveShieldRulesForPackage(eventPkg);
      if (eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
        if (nowEarly - mLastNonSettingsScrollMillis > 450L) {
          mLastNonSettingsScrollY = -1;
          mLastNonSettingsScrollDir = 0;
          mLastNonSettingsScrollStepPx = 0;
        }
        mLastNonSettingsScrollMillis = nowEarly;
        int scrollDeltaY = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? event.getScrollDeltaY() : 0;
        int scrollDeltaX = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? event.getScrollDeltaX() : 0;
        int scrollY = event.getScrollY();
        int stepPx = computeScrollStepPx(scrollDeltaY, scrollDeltaX, scrollY, mLastNonSettingsScrollY);
        if (stepPx >= 0) {
          mLastNonSettingsScrollStepPx = stepPx;
        }
        int detectedDir =
            detectScrollElementDirection(scrollDeltaY, scrollY, mLastNonSettingsScrollY, -1, -1);
        if (detectedDir != 0) {
          mLastNonSettingsScrollDir = detectedDir;
        }
        if (scrollY >= 0) {
          mLastNonSettingsScrollY = scrollY;
        }
        if (hasShields) {
          boolean strictBrowserScrollLock =
              isBrowserPackage(eventPkg)
                  && SelfControlManager.isBrowserScrollSyncLockEnabled(this)
                  && doesCurrentBrowserPageNeedScrollLock(eventPkg);
          boolean fastOrUnknownFling = stepPx < 0 || stepPx >= dpToPx(12);
          if (strictBrowserScrollLock
              && (mScrollSyncCurtainActive
                  || (fastOrUnknownFling && nowEarly >= mSuppressCurtainUntilMs))) {
            captureBrowserScrollEventViewport(event, eventPkg, nowEarly);
            showOrRefreshBrowserScrollSyncCurtain(eventPkg, scrollDeltaY, scrollDeltaX, nowEarly);
            // Curtain protects the entire web viewport: skip 60Hz Binder walks/relayouts mid-scroll.
            return;
          }
          scheduleScrollShieldSettleSyncs(eventPkg);
        }
        long scrollFullDebounce = hasShields ? ACTIVE_SCROLL_FULL_SCAN_DEBOUNCE_MS : SCROLL_SCAN_DEBOUNCE_MS;
        if (nowEarly - mLastScrollScanMillis < scrollFullDebounce) {
          if (hasShields) {
            syncActiveShieldsAtFrameRate(eventPkg, nowEarly);
          }
          scheduleTrailingContentScan(eventPkg);
          return;
        }
        mLastScrollScanMillis = nowEarly;
      } else if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
        if (mScrollSyncCurtainActive && isBrowserPackage(eventPkg)) {
          return;
        }
        boolean samePkg = TextUtils.equals(eventPkg, mCurrentPackage);
        boolean allowCrossPkgResolve =
            !samePkg && (nowEarly - mLastCrossPkgResolveMillis >= 50L);
        if (allowCrossPkgResolve) {
          mLastCrossPkgResolveMillis = nowEarly;
        }
        boolean inActiveScroll =
            hasShields && (nowEarly - mLastNonSettingsScrollMillis < ACTIVE_SCROLL_SHIELD_WINDOW_MS);
        long contentDebounce =
            inActiveScroll ? ACTIVE_SCROLL_FULL_SCAN_DEBOUNCE_MS : CONTENT_CHANGE_DEBOUNCE_MS;
        if (!allowCrossPkgResolve && nowEarly - mLastContentChangeScanMillis < contentDebounce) {
          if (hasShields) {
            syncActiveShieldsAtFrameRate(eventPkg, nowEarly);
          }
          scheduleTrailingContentScan(eventPkg);
          return;
        }
        mLastContentChangeScanMillis = nowEarly;
      }
    }

    // Fast path: obtain activeRoot once and only request event.getSource() if activeRoot is null or from a different package
    AccessibilityNodeInfo activeRoot = getRootInActiveWindow();
    boolean activeRootFromActiveWindow = (activeRoot != null);
    AccessibilityNodeInfo eventSource = null;
    if (activeRoot == null) {
      eventSource = event.getSource();
      activeRoot = eventSource;
      eventSource = null;
    }

    try {
      // 0. Instant Activity Bypass Shield (In-App Browsers, OEM Task Killers, Assistant bypasses)
      if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
        CharSequence clsSeq = event.getClassName();
        if (clsSeq != null) {
          String eventCls = clsSeq.toString();
          if (AppInboxHelper.isCustomTabActivityClass(eventCls)
              && !TextUtils.isEmpty(mLastNonBrowserPackage)
              && (System.currentTimeMillis() - mLastNonBrowserForegroundMillis)
                  <= CUSTOM_TAB_ATTRIBUTION_WINDOW_MS
              && SelfControlManager.isPackageNewAppWebViewGuarded(this, mLastNonBrowserPackage)) {
            String hostPkg = mLastNonBrowserPackage;
            SelfControlManager.recordAppInboxWebViewBlock(this, hostPkg, "In-app Custom Tab");
            performGlobalAction(GLOBAL_ACTION_BACK);
            SelfControlManager.logBlockedEvent(
                this,
                hostPkg,
                "In-app browser blocked — native app stays usable (review in App Inbox)",
                "new_app_custom_tab");
            showBlockToast(
                "In-app browser blocked — review in App Inbox", "new_app_custom_tab");
            return;
          }
          if (checkActivityBypassShield(eventPkg, eventCls, activeRoot)) {
            return;
          }
        }
      }

      if (activeRoot != null) {
        String activePkg =
            activeRoot.getPackageName() != null
                ? activeRoot.getPackageName().toString()
                : eventPkg;
        if (getPackageName().equals(activePkg)) {
          return;
        }
        String candEventCls =
            (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    && TextUtils.equals(eventPkg, activePkg)
                    && event.getClassName() != null)
                ? event.getClassName().toString()
                : "";
        boolean isTransientOrPassiveSystemUi =
            isTransientSystemOverlay(activePkg, candEventCls)
                || ("com.android.systemui".equals(activePkg)
                    && !hasNotificationShadeOrKeyguardNode(activeRoot, 0));
        boolean holdPendingTransition =
            !TextUtils.isEmpty(mPendingWindowTransitionPkg)
                && !TextUtils.equals(activePkg, mPendingWindowTransitionPkg)
                && System.currentTimeMillis() < mPendingWindowTransitionUntilMs;
        if (activeRootFromActiveWindow
            && !isTransientOrPassiveSystemUi
            && !holdPendingTransition
            && !TextUtils.isEmpty(activePkg)
            && !getPackageName().equals(activePkg)) {
          if (!TextUtils.equals(mCurrentPackage, activePkg)) {
            transitionForegroundPackage(
                activePkg, candEventCls, !TextUtils.isEmpty(candEventCls));
          }
          if (!TextUtils.equals(activePkg, mLastKnownBrowserPkg)) {
            mLastKnownBrowserHost = "";
            mLastKnownBrowserHostUpdatedMs = 0L;
            mLastKnownBrowserUrl = "";
            mLastKnownBrowserUrlUpdatedMs = 0L;
            mLastMatchedBrowserShieldMs = 0L;
            mCachedScrollScreenTextMillis = 0L;
          }
        }
        if (holdPendingTransition) {
          if (isSettingsPackage(mPendingWindowTransitionPkg)) {
            scheduleTrailingSettingsScan();
          } else {
            scheduleTrailingContentScan(mPendingWindowTransitionPkg);
          }
          return;
        }
        boolean treatAsActiveWindow =
            activeRootFromActiveWindow && !isTransientOrPassiveSystemUi;
        if (inspectWindowRoot(activeRoot, activePkg, treatAsActiveWindow)) {
          return;
        }
        if (isSettingsPackage(activePkg)) {
          scheduleTrailingSettingsScan();
        } else if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            || event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
          scheduleTrailingContentScan(activePkg);
        }
        // Only inspect eventSource separately if eventPkg differs from activePkg
        if (!TextUtils.isEmpty(eventPkg) && !TextUtils.equals(activePkg, eventPkg)) {
          eventSource = event.getSource();
          if (eventSource != null) {
            String srcPkg =
                eventSource.getPackageName() != null
                    ? eventSource.getPackageName().toString()
                    : eventPkg;
            if (!TextUtils.equals(activePkg, srcPkg) && inspectWindowRoot(eventSource, srcPkg, false)) {
              return;
            }
          }
        }
      } else if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
          || eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
        if (isSettingsEvent || isSettingsPackage(mCurrentPackage)) {
          scheduleTrailingSettingsScan();
        } else {
          scheduleTrailingContentScan(eventPkg);
        }
      }
    } finally {
      if (activeRoot != null) {
        try {
          activeRoot.recycle();
        } catch (Exception ignored) {
        }
      }
      if (eventSource != null) {
        try {
          eventSource.recycle();
        } catch (Exception ignored) {
        }
      }
    }

    // Secondary path: Multi-Window / Split-Screen / Samsung Pop-up View Defense
    // Throttle getWindows() IPC on content-change storms so the main looper stays at < 0.5ms latency.
    long now = System.currentTimeMillis();
    if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        || eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        || (now - mLastMultiWindowScanMillis >= 300L)) {
      mLastMultiWindowScanMillis = now;
      try {
        List<AccessibilityWindowInfo> windows = getWindows();
        if (windows != null && windows.size() > 1) {
          for (int i = 0; i < windows.size(); i++) {
            AccessibilityWindowInfo win = windows.get(i);
            if (win == null || win.isActive()) {
              continue;
            }
            int winType = win.getType();
            if (winType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                || winType == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                || winType == AccessibilityWindowInfo.TYPE_SYSTEM) {
              continue;
            }
            Rect winBounds = new Rect();
            win.getBoundsInScreen(winBounds);
            if (winBounds.width() <= 0 || winBounds.height() <= 0) {
              continue;
            }
            AccessibilityNodeInfo winRoot = win.getRoot();
            if (winRoot != null) {
              try {
                String winPkg =
                    winRoot.getPackageName() != null
                        ? winRoot.getPackageName().toString()
                        : eventPkg;
                if (inspectWindowRoot(winRoot, winPkg, false)) {
                  return;
                }
              } finally {
                try {
                  winRoot.recycle();
                } catch (Exception ignored) {
                }
              }
            }
          }
        }
      } catch (Exception e) {
        Log.w(TAG, "Error inspecting accessibility window hierarchy", e);
      }
    }
  }

  private boolean isSettingsPackage(String pkg) {
    if (TextUtils.isEmpty(pkg)) {
      return false;
    }
    return "com.android.settings".equals(pkg)
        || pkg.contains(".settings")
        || pkg.endsWith(".settings")
        || pkg.contains("permissioncontroller")
        || "com.google.android.permissioncontroller".equals(pkg)
        || "com.android.permissioncontroller".equals(pkg)
        || "com.samsung.android.permissioncontroller".equals(pkg)
        || "com.android.packageinstaller".equals(pkg)
        || "com.google.android.packageinstaller".equals(pkg)
        || "com.samsung.android.packageinstaller".equals(pkg)
        || "com.miui.packageinstaller".equals(pkg)
        || "com.miui.global.packageinstaller".equals(pkg)
        || "com.oplus.packageinstaller".equals(pkg)
        || "com.coloros.packageinstaller".equals(pkg)
        || "com.vivo.packageinstaller".equals(pkg)
        || "com.huawei.packageinstaller".equals(pkg)
        || "com.samsung.accessibility".equals(pkg)
        || "com.android.settings.intelligence".equals(pkg)
        || (pkg.contains("accessibility") && !getPackageName().equals(pkg))
        || "com.miui.securitycenter".equals(pkg)
        || "com.miui.securityadd".equals(pkg)
        || "com.miui.permcenter".equals(pkg)
        || "com.miui.cleanmaster".equals(pkg)
        || "com.samsung.android.sm".equals(pkg)
        || "com.samsung.android.lool".equals(pkg)
        || "com.samsung.android.sm_cn".equals(pkg)
        || "com.coloros.safecenter".equals(pkg)
        || "com.coloros.securitypermission".equals(pkg)
        || "com.oplus.battery".equals(pkg)
        || "com.oplus.safecenter".equals(pkg)
        || "com.nearme.safecenter".equals(pkg)
        || "com.huawei.systemmanager".equals(pkg)
        || "com.iqoo.secure".equals(pkg)
        || "com.vivo.permissionmanager".equals(pkg)
        || "com.transsion.phonemaster".equals(pkg)
        || "com.asus.mobilemanager".equals(pkg);
  }

  /**
   * Inspects a single window's root node and returns {@code true} if a block action was triggered.
   */
  private boolean inspectWindowRoot(AccessibilityNodeInfo root, String pkg) {
    return inspectWindowRoot(root, pkg, true);
  }

  private long mLastSafeModeDismissMs = 0L;

  private boolean checkAndDismissSystemUiSafeModePrompt(AccessibilityNodeInfo root) {
    if (root == null) {
      return false;
    }
    if (hasNotificationShadeOrKeyguardNode(root, 0)) {
      return false;
    }
    StringBuilder sb = new StringBuilder();
    collectSafeModeDialogText(root, sb, 0, new int[] {0});
    String text = sb.toString().toLowerCase(Locale.US);
    if (text.isEmpty()) {
      return false;
    }
    boolean isSafeModePrompt =
        text.contains("reboot to safe mode")
            || text.contains("restart in safe mode")
            || text.contains("restart to safe mode")
            || text.contains("boot into safe mode")
            || (text.contains("safe mode")
                && (text.contains("disable all third-party")
                    || text.contains("downloaded apps")
                    || text.contains("power off")
                    || text.contains("restart")));
    if (!isSafeModePrompt) {
      return false;
    }
    long now = System.currentTimeMillis();
    if (now - mLastSafeModeDismissMs < 600L) {
      return true;
    }
    mLastSafeModeDismissMs = now;
    SelfControlManager.logBlockedEvent(
        this,
        root.getPackageName() != null ? root.getPackageName().toString() : "com.android.systemui",
        "Safe Mode reboot prompt blocked by Accessibility Guard",
        "safe_mode_prompt");
    AccountabilityAlertManager.notifyTamperAttempt(
        this,
        "safe_mode_prompt",
        "Safe Mode reboot prompt blocked by Accessibility Guard");
    performGlobalAction(GLOBAL_ACTION_BACK);
    getLockoutHandler().postDelayed(() -> performGlobalAction(GLOBAL_ACTION_BACK), 120L);
    return true;
  }

  private static boolean hasNotificationShadeOrKeyguardNode(
      AccessibilityNodeInfo node, int depth) {
    if (node == null || depth > 5) {
      return false;
    }
    String vid = node.getViewIdResourceName();
    if (vid != null) {
      String lower = vid.toLowerCase(Locale.US);
      if (lower.contains("notification_stack_scroller")
          || lower.contains("notification_container_parent")
          || lower.contains("qs_panel")
          || lower.contains("quick_qs_panel")
          || lower.contains("keyguard_bouncer")
          || lower.contains("pinentry")
          || lower.contains("passwordentry")) {
        return true;
      }
    }
    int count = Math.min(node.getChildCount(), 12);
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        boolean found = hasNotificationShadeOrKeyguardNode(child, depth + 1);
        child.recycle();
        if (found) {
          return true;
        }
      }
    }
    return false;
  }

  private static void collectSafeModeDialogText(
      AccessibilityNodeInfo node, StringBuilder sb, int depth, int[] count) {
    if (node == null || depth > 8 || count[0] >= 40) {
      return;
    }
    count[0]++;
    CharSequence t = node.getText();
    if (t != null && t.length() > 0 && t.length() <= 160) {
      sb.append(t).append(' ');
    }
    CharSequence cd = node.getContentDescription();
    if (cd != null && cd.length() > 0 && cd.length() <= 160) {
      sb.append(cd).append(' ');
    }
    int n = Math.min(node.getChildCount(), 16);
    for (int i = 0; i < n; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        collectSafeModeDialogText(child, sb, depth + 1, count);
        child.recycle();
      }
    }
  }

  /**
   * Inspects a single window's root node and returns {@code true} if a block action was triggered.
   * Inactive background windows must not clear foreground App Info / overlay state.
   */
  private boolean inspectWindowRoot(
      AccessibilityNodeInfo root, String pkg, boolean isActiveWindow) {
    if (root == null || TextUtils.isEmpty(pkg)) {
      return false;
    }

    // Never interfere with TestDPC itself, keyboards, or launchers; inspect SystemUI strictly for Safe Mode prompts
    if ("com.android.systemui".equals(pkg)) {
      if (isActiveWindow
          && TextUtils.equals(pkg, mCurrentPackage)
          && hasNotificationShadeOrKeyguardNode(root, 0)) {
        dismissMicroShieldOverlays();
      }
      if (SelfControlManager.isAccessibilitySafeModeGuardEnabled(this)) {
        return checkAndDismissSystemUiSafeModePrompt(root);
      }
      return false;
    }

    if (getPackageName().equals(pkg) || isRegisteredImeOrLauncherPackage(pkg)) {
      if (isActiveWindow && TextUtils.equals(pkg, mCurrentPackage)) {
        dismissMicroShieldOverlays();
      }
      return false;
    }

    // 1. Check Android Settings Section Guard & Anti-Tamper Hardening (0ms cooldown, multi-window hardened)
    if (isSettingsPackage(pkg) || "android".equals(pkg)) {
      if ("android".equals(pkg)
          && SelfControlManager.isAccessibilitySafeModeGuardEnabled(this)
          && checkAndDismissSystemUiSafeModePrompt(root)) {
        return true;
      }
      boolean lockA11ySelf = SelfControlManager.isLockAccessibilityInSettingsEnabled(this);
      boolean lockSpecialAccess = SelfControlManager.isLockSpecialAccessSettingsEnabled(this);
      Set<String> companions = SelfControlManager.getExpandedProtectedCompanionPackages(this);

      // CoreDPC self-protection against App Info & Permissions tampering in Settings is always active
      if (true) {
        SettingsScreenInfo settingsInfo = collectSettingsScreenInfo(root, pkg, isActiveWindow);
        if (settingsInfo.isSearchScreen) {
          if (isActiveWindow) {
            clearActiveProtectedAppInfo();
          }
          // Allow searching and browsing search results within Android Settings freely,
          // while still shielding any specifically targeted buttons/switches rendered inline.
          return evaluateCustomElementRulesOnWindow(root, pkg, false, isActiveWindow);
        }
        String visibleScreen = settingsInfo.visibleScreen;

        boolean isDetailsActivity =
            mCurrentActivity != null
                && (mCurrentActivity.contains("AccessibilityDetails")
                    || mCurrentActivity.contains("SecAccessibilityDetails")
                    || mCurrentActivity.contains("SecUseServiceToggle")
                    || mCurrentActivity.contains("InstalledServiceToggle")
                    || mCurrentActivity.contains("A11yService")
                    || mCurrentActivity.contains("ToggleAccessibility")
                    || mCurrentActivity.contains("InstalledServiceDetails")
                    || mCurrentActivity.contains("AccessibilityDialog"));

        boolean isCoreDpcToolbarTitle =
            !settingsInfo.hasInstalledA11yHeaderTitle
                && (settingsInfo.toolbarTitle.contains("coredpc")
                    || settingsInfo.toolbarTitle.contains("core dpc")
                    || settingsInfo.toolbarTitle.contains("blockerdpc")
                    || settingsInfo.toolbarTitle.contains("aegis")
                    || settingsInfo.toolbarTitle.contains("testdpc"));

        boolean isMainAccessibilityMenu =
            !settingsInfo.hasInstalledA11yHeaderTitle
                && !isDetailsActivity
                && !isCoreDpcToolbarTitle
                && (settingsInfo.toolbarTitle.equals("accessibility")
                    || settingsInfo.toolbarTitle.equals("إمكانية الوصول")
                    || visibleScreen.contains("vision enhancements")
                    || visibleScreen.contains("visibility enhancements")
                    || visibleScreen.contains("hearing enhancements")
                    || visibleScreen.contains("interaction and dexterity")
                    || visibleScreen.contains("display size and text")
                    || visibleScreen.contains("color and motion")
                    || visibleScreen.contains("advanced settings")
                    || visibleScreen.contains("recommended for you")
                    || visibleScreen.contains("about accessibility")
                    || visibleScreen.contains("spoken assistance")
                    || (mCurrentActivity != null
                        && (mCurrentActivity.contains("AccessibilitySettings")
                            || mCurrentActivity.contains("SecAccessibilitySettings"))));

        // Detail markers: disclaimers, On/Off toggle, confirmation words.
        // Never triggers on the main Accessibility menu or Apps overview lists!
        boolean isAppsListActivity =
            mCurrentActivity != null
                && (mCurrentActivity.contains("ManageApplications")
                    || mCurrentActivity.contains("ManageApps"));
        boolean isAppsListOverviewScreen =
            isAppsListOrOverviewToolbarTitle(settingsInfo.toolbarTitle)
                || (isAppsListActivity && !settingsInfo.hasSwitch);

        boolean isA11yStopConfirmDialog =
            (visibleScreen.contains("turn off") || visibleScreen.contains("stop "))
                && visibleScreen.contains("cancel");

        boolean isA11yDetailContext =
            isDetailsActivity
                || isA11yStopConfirmDialog
                || ("com.samsung.accessibility".equals(pkg)
                    && !isMainAccessibilityMenu
                    && !settingsInfo.hasInstalledA11yHeaderTitle)
                || (settingsInfo.hasSwitch && visibleScreen.contains("shortcut"))
                || visibleScreen.contains("full control")
                || visibleScreen.contains("view and control")
                || visibleScreen.contains("perform actions")
                || visibleScreen.contains("use service")
                || visibleScreen.contains("accessibility shortcut")
                || visibleScreen.contains("use coredpc")
                || visibleScreen.contains("allow coredpc");

        boolean isA11yToggleDetailScreen =
            !isMainAccessibilityMenu
                && !isAppsListOverviewScreen
                && (settingsInfo.hasSwitch
                    || isDetailsActivity
                    || (!settingsInfo.hasInstalledA11yHeaderTitle
                        && !TextUtils.isEmpty(settingsInfo.toolbarTitle)
                        && !isAppsListOrOverviewToolbarTitle(settingsInfo.toolbarTitle))
                    || visibleScreen.contains("full control")
                    || visibleScreen.contains("view and control")
                    || visibleScreen.contains("perform actions")
                    || visibleScreen.contains("turn off")
                    || visibleScreen.contains("stop")
                    || visibleScreen.contains("use service")
                    || visibleScreen.contains("use coredpc")
                    || visibleScreen.contains("allow coredpc")
                    || (visibleScreen.contains("allow") && visibleScreen.contains("control")));

        if (lockA11ySelf) {
          // A. Accessibility Guard Self-Lock (Samsung One UI, Xiaomi HyperOS, Pixel & AOSP hardened)
          boolean isCoreDpcMentioned =
              visibleScreen.contains("coredpc")
                  || visibleScreen.contains("core dpc")
                  || visibleScreen.contains("blockerdpc")
                  || visibleScreen.contains("blocker dpc")
                  || visibleScreen.contains("aegis guard")
                  || visibleScreen.contains("aegis policy")
                  || visibleScreen.contains("testdpc")
                  || visibleScreen.contains("test dpc");

          boolean isCoreDpcDetail =
              !isMainAccessibilityMenu
                  && (isCoreDpcToolbarTitle
                      || (isCoreDpcMentioned
                          && isA11yToggleDetailScreen
                          && !settingsInfo.hasInstalledA11yHeaderTitle));

          String selfHit = getAccessibilitySelfLockIndex().match(visibleScreen);
          boolean isExplicitCoreDpcStopPrompt =
              visibleScreen.contains("turn off coredpc")
                  || visibleScreen.contains("stop coredpc")
                  || visibleScreen.contains("turn off testdpc")
                  || visibleScreen.contains("stop testdpc");
          boolean allowSelfHitOnCurrentScreen =
              selfHit != null
                  && (!settingsInfo.hasInstalledA11yHeaderTitle || isExplicitCoreDpcStopPrompt);
          if (allowSelfHitOnCurrentScreen || isCoreDpcDetail) {
            Log.i(
                TAG,
                "Instant 0ms ejection triggered for CoreDPC accessibility detail screen (hasSwitch="
                    + settingsInfo.hasSwitch
                    + ", isDetails="
                    + isDetailsActivity
                    + ", toolbarTitle="
                    + settingsInfo.toolbarTitle
                    + ", hit="
                    + selfHit
                    + ")");
            triggerHardenedSettingsLockout(
                root,
                "Accessibility Guard locked in Settings",
                selfHit != null ? selfHit : "coredpc_a11y_detail_lock");
            return true;
          }

          // B1. TestDPC Usage Access Protection (prevent revoking Usage Access)
          boolean safePassActive = SelfControlManager.isSafeSpecialPermissionPassActive(this);
          if (SelfControlManager.hasUsageStatsPermission(this)) {
            boolean isUsageScreen =
                settingsInfo.toolbarTitle.equals("usage data access")
                    || settingsInfo.toolbarTitle.equals("usage access")
                    || visibleScreen.contains("usage access")
                    || visibleScreen.contains("usage data")
                    || visibleScreen.contains("permit usage")
                    || visibleScreen.contains("allow usage")
                    || visibleScreen.contains("track what other apps")
                    || visibleScreen.contains("allows an app to track");
            boolean isTestDpc =
                visibleScreen.contains("coredpc")
                    || visibleScreen.contains("core dpc")
                    || visibleScreen.contains("blockerdpc")
                    || visibleScreen.contains("blocker dpc")
                    || visibleScreen.contains("aegis guard")
                    || visibleScreen.contains("aegis policy")
                    || visibleScreen.contains("testdpc")
                    || visibleScreen.contains("testdpc policy");
            boolean isTestDpcDetailHeader =
                settingsInfo.toolbarTitle.contains("coredpc")
                    || settingsInfo.toolbarTitle.contains("core dpc")
                    || settingsInfo.toolbarTitle.contains("testdpc");
            boolean isUsageDetail =
                settingsInfo.hasSwitch
                    || visibleScreen.contains("permit")
                    || visibleScreen.contains("allow")
                    || visibleScreen.contains("tracking");
            if (isUsageScreen
                && isTestDpc
                && isUsageDetail
                && (!safePassActive || isTestDpcDetailHeader)) {
              SelfControlManager.clearSafeSpecialPermissionPass();
              triggerHardenedSettingsLockout(
                  root, "Usage Access locked to prevent tamper", "testdpc_usage_access");
              return true;
            }
          }
        }

        // B1.4. Granular Special App Access Permissions & Installed Apps Accessibility Submenu Lock
        // (Blocks selected flat toggle lists on Samsung, Xiaomi, Pixel + the "Installed apps" Accessibility submenu)
        boolean safeSpecialPassActive = SelfControlManager.isSafeSpecialPermissionPassActive(this);
        Set<String> lockedSpecialPerms = SelfControlManager.getLockedSpecialPermissions(this);
        boolean lockSpecialHub = lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_HUB);
        boolean lockInstalledA11y =
            SelfControlManager.isLockAccessibilityInstalledAppsEnabled(this) || lockSpecialHub;
        if (!lockedSpecialPerms.isEmpty() || lockInstalledA11y) {
          boolean isSpecialAccessHub =
              !safeSpecialPassActive
                  && lockSpecialHub
                  && (settingsInfo.toolbarTitle.equals("special access")
                      || settingsInfo.toolbarTitle.equals("special app access")
                      || ((visibleScreen.contains("special app access")
                              || visibleScreen.contains("special access"))
                          && (visibleScreen.contains("display over other apps")
                              || visibleScreen.contains("appear on top")
                              || visibleScreen.contains("usage access")
                              || visibleScreen.contains("usage data access")
                              || visibleScreen.contains("modify system settings")
                              || visibleScreen.contains("change system settings")
                              || visibleScreen.contains("all files access")
                              || visibleScreen.contains("notification access")
                              || visibleScreen.contains("device & app notifications"))));

          String tTitle = settingsInfo.toolbarTitle;
          boolean hasToggleContext =
              settingsInfo.hasSwitch
                  || !tTitle.equals("special access") && !tTitle.equals("special app access") && !tTitle.equals("apps")
                  || visibleScreen.contains("allow")
                  || visibleScreen.contains("permit")
                  || visibleScreen.contains("not allowed")
                  || visibleScreen.contains("deactivate");

          boolean isLockedUsageScreen =
              !safeSpecialPassActive
                  && (lockSpecialHub || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_USAGE_ACCESS))
                  && (tTitle.equals("usage data access")
                      || tTitle.equals("usage access")
                      || (!isSpecialAccessHub
                          && hasToggleContext
                          && (visibleScreen.contains("usage access")
                              || visibleScreen.contains("usage data access")
                              || visibleScreen.contains("track what other apps"))));

          boolean isLockedOverlayScreen =
              !safeSpecialPassActive
                  && (lockSpecialHub || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_OVERLAY))
                  && (tTitle.equals("appear on top")
                      || tTitle.equals("display over other apps")
                      || (!isSpecialAccessHub
                          && hasToggleContext
                          && (visibleScreen.contains("display over other apps")
                              || visibleScreen.contains("appear on top"))));

          boolean isLockedDeviceAdminScreen =
              (lockSpecialHub || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_DEVICE_ADMIN))
                  && (tTitle.equals("device admin apps")
                      || tTitle.equals("device administrators")
                      || (!isSpecialAccessHub
                          && hasToggleContext
                          && (visibleScreen.contains("device admin apps")
                              || visibleScreen.contains("device administrators"))));

          boolean isLockedAlarmsScreen =
              !safeSpecialPassActive
                  && (lockSpecialHub || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_ALARMS))
                  && (tTitle.equals("alarms and reminders")
                      || tTitle.equals("alarms & reminders")
                      || (!isSpecialAccessHub
                          && hasToggleContext
                          && (visibleScreen.contains("alarms & reminders")
                              || visibleScreen.contains("alarms and reminders"))));

          boolean isLockedModifySettingsScreen =
              !safeSpecialPassActive
                  && (lockSpecialHub || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_MODIFY_SETTINGS))
                  && (tTitle.equals("change system settings")
                      || tTitle.equals("modify system settings")
                      || (!isSpecialAccessHub
                          && hasToggleContext
                          && (visibleScreen.contains("modify system settings")
                              || visibleScreen.contains("change system settings"))));

          boolean isLockedNotifAccessScreen =
              !safeSpecialPassActive
                  && (lockSpecialHub || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_NOTIFICATION_ACCESS))
                  && (tTitle.equals("notification access")
                      || tTitle.equals("device & app notifications")
                      || tTitle.equals("do not disturb permission")
                      || (!isSpecialAccessHub
                          && hasToggleContext
                          && (visibleScreen.contains("notification access")
                              || visibleScreen.contains("device & app notifications"))));

          boolean isLockedAllFilesOrUnknownScreen =
              !safeSpecialPassActive
                  && (lockSpecialHub || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_ALL_FILES_AND_UNKNOWN))
                  && (tTitle.equals("all files access")
                      || tTitle.equals("install unknown apps")
                      || (!isSpecialAccessHub
                          && hasToggleContext
                          && (visibleScreen.contains("all files access")
                              || visibleScreen.contains("install unknown apps"))));

          boolean isSpecialAccessToggleScreen =
              isLockedUsageScreen
                  || isLockedOverlayScreen
                  || isLockedDeviceAdminScreen
                  || isLockedAlarmsScreen
                  || isLockedModifySettingsScreen
                  || isLockedNotifAccessScreen
                  || isLockedAllFilesOrUnknownScreen;

          // Also lock the "Installed apps" / "Downloaded apps" / "Installed services" Accessibility
          // submenu AND any child Accessibility service toggle/detail page on Samsung, Xiaomi, and AOSP
          // while leaving the main Accessibility menu accessible!
          boolean isMainAppsDashboard =
              visibleScreen.contains("default apps")
                  || visibleScreen.contains("special app access")
                  || visibleScreen.contains("special access")
                  || visibleScreen.contains("unused apps");

          boolean isSamsungInstalledA11yActivity =
              mCurrentActivity != null
                  && (mCurrentActivity.contains("InstalledAppsPreferenceFragment")
                      || mCurrentActivity.contains("AccessibilityInstalled"));

          boolean hasInstalledAppsPhrase =
              visibleScreen.contains("installed apps")
                  || visibleScreen.contains("downloaded apps")
                  || visibleScreen.contains("installed services")
                  || visibleScreen.contains("downloaded services")
                  || visibleScreen.contains("التطبيقات المثبتة")
                  || visibleScreen.contains("الخدمات التي تم تنزيلها");

          boolean isInstalledA11ySubmenu =
              lockInstalledA11y
                  && !isMainAccessibilityMenu
                  && !isMainAppsDashboard
                  && (settingsInfo.hasInstalledA11yHeaderTitle
                      || isSamsungInstalledA11yActivity
                      || (hasInstalledAppsPhrase
                          && (System.currentTimeMillis() - mLastInstalledA11ySubmenuMs < 6000L)));

          // If the user fast-tapped an app inside "Installed apps" during a transition animation,
          // also lock the child Accessibility Service detail / toggle / stop confirmation screen!
          boolean hasA11yServiceDetailMarkers =
              visibleScreen.contains("full control")
                  || visibleScreen.contains("view and control")
                  || visibleScreen.contains("perform actions")
                  || visibleScreen.contains("use service")
                  || (settingsInfo.hasSwitch
                      && visibleScreen.contains("shortcut")
                      && (System.currentTimeMillis() - mLastInstalledA11ySubmenuMs < 15000L));

          boolean isLockedInstalledA11yDetailScreen =
              lockInstalledA11y
                  && !isMainAccessibilityMenu
                  && (isDetailsActivity || hasA11yServiceDetailMarkers);

          if (isInstalledA11ySubmenu) {
            mLastInstalledA11ySubmenuMs = System.currentTimeMillis();
          }

          if (isSpecialAccessHub
              || isSpecialAccessToggleScreen
              || isInstalledA11ySubmenu
              || isLockedInstalledA11yDetailScreen) {
            boolean isA11yLock = isInstalledA11ySubmenu || isLockedInstalledA11yDetailScreen;
            triggerHardenedSettingsLockout(
                root,
                isA11yLock
                    ? "Installed Apps Accessibility submenu locked by policy"
                    : "Special App Access locked by policy",
                isA11yLock ? "installed_a11y_submenu_lock" : "special_access_lock");
            return true;
          }
        }

        // B1.5. Default Apps & Links Anti-Tamper Guard
        if (SelfControlManager.isLockDefaultBrowserEnabled(this)
            && SelfControlManager.isLockDefaultAppsSettingsEnabled(this)) {
          boolean isDefaultAppsScreen =
              (visibleScreen.contains("default apps")
                  || visibleScreen.contains("default app")
                  || visibleScreen.contains("default applications"))
              && (visibleScreen.contains("browser app")
                  || visibleScreen.contains("home app")
                  || visibleScreen.contains("opening links")
                  || visibleScreen.contains("choose default apps")
                  || visibleScreen.contains("digital assistant app"));
          if (isDefaultAppsScreen) {
            triggerHardenedSettingsLockout(
                root, "Default Apps settings locked to prevent tamper", "default_apps_lock");
            return true;
          }
        }

        // B1.6. Private DNS Anti-Tamper Guard (Hardens OEM Settings such as Xiaomi/MIUI that ignore DISALLOW_CONFIG_PRIVATE_DNS)
        String lockedDns = SelfControlManager.getLockedPrivateDnsHost(this);
        if (!TextUtils.isEmpty(lockedDns)) {
          boolean isPrivateDnsScreen =
              visibleScreen.contains("private dns")
                  || visibleScreen.contains("private_dns")
                  || (visibleScreen.contains("dns")
                      && (visibleScreen.contains("hostname")
                          || visibleScreen.contains("provider")
                          || visibleScreen.contains("opportunistic")));
          if (isPrivateDnsScreen) {
            triggerHardenedSettingsLockout(
                root, "Private DNS settings locked to prevent tamper", "private_dns_lock");
            return true;
          }
        }

        // B1.7. Network Reset Anti-Tamper Guard (Hardens OEM Settings such as Xiaomi/HyperOS when DISALLOW_NETWORK_RESET is active)
        android.os.UserManager um = getSystemService(android.os.UserManager.class);
        if (um != null && um.hasUserRestriction(android.os.UserManager.DISALLOW_NETWORK_RESET)) {
          boolean isNetworkResetScreen =
              visibleScreen.contains("reset wi-fi, mobile")
                  || visibleScreen.contains("reset network settings")
                  || (visibleScreen.contains("reset all network settings")
                      && visibleScreen.contains("bluetooth"));
          if (isNetworkResetScreen) {
            triggerHardenedSettingsLockout(
                root, "Network Settings Reset locked by policy", "network_reset_lock");
            return true;
          }
        }

        // B1.8. Date & Time / Clock Manipulation Anti-Tamper Guard
        // Prevents fast-forwarding the system clock to bypass pending cooldown timers or active schedules
        boolean disallowDateTime =
            (um != null && um.hasUserRestriction(android.os.UserManager.DISALLOW_CONFIG_DATE_TIME))
                || SelfControlManager.isScheduleEnabled(this)
                || !SelfControlManager.getPendingChanges(this).isEmpty();
        if (disallowDateTime) {
          boolean isDateTimeScreen =
              settingsInfo.toolbarTitle.equals("date & time")
                  || settingsInfo.toolbarTitle.equals("date and time")
                  || ((visibleScreen.contains("automatic date and time")
                          || visibleScreen.contains("set time automatically")
                          || visibleScreen.contains("use network-provided time"))
                      && (visibleScreen.contains("set date")
                          || visibleScreen.contains("set time")
                          || visibleScreen.contains("select time zone")
                          || visibleScreen.contains("time zone")));
          if (isDateTimeScreen) {
            triggerHardenedSettingsLockout(
                root, "Date & Time locked to prevent cooldown/schedule tamper", "date_time_lock");
            return true;
          }
        }

        // B1.9. Factory Reset / Erase All Data Anti-Tamper Guard (OS restriction OR A11y fallback for PO)
        boolean enforceFactoryResetLock =
            (um != null && um.hasUserRestriction(android.os.UserManager.DISALLOW_FACTORY_RESET))
                || SelfControlManager.isAccessibilityFactoryResetGuardEnabled(this);
        if (enforceFactoryResetLock) {
          boolean isResetScreen =
              settingsInfo.toolbarTitle.equals("factory reset")
                  || settingsInfo.toolbarTitle.equals("factory data reset")
                  || settingsInfo.toolbarTitle.equals("erase all data")
                  || settingsInfo.toolbarTitle.equals("reset options")
                  || (visibleScreen.contains("erase all data")
                      && visibleScreen.contains("factory reset"))
                  || (visibleScreen.contains("factory data reset")
                      && visibleScreen.contains("all data will be erased"));
          if (isResetScreen) {
            triggerHardenedSettingsLockout(
                root, "Factory Reset / Erase Data locked by policy", "factory_reset_lock");
            return true;
          }
        }

        // Storage Sub-Screen Guard for CoreDPC itself (Guardian companion Storage screens allow
        // inspection while micro-shielding Clear data / Clear cache directly).
        if (!TextUtils.isEmpty(mLastInspectedProtectedCompanionPkg)
            && getPackageName().equals(mLastInspectedProtectedCompanionPkg)
            && (System.currentTimeMillis() - mLastInspectedProtectedCompanionMs < 5000L)) {
          boolean isStorageScreen =
              (visibleScreen.contains("clear data") || visibleScreen.contains("clear storage"))
                  && visibleScreen.contains("clear cache");
          if (isStorageScreen) {
            triggerHardenedSettingsLockout(
                root, "Protected App Storage locked", mLastInspectedProtectedCompanionPkg);
            return true;
          }
        }

        // B2. Protected Apps (Guardian Mode: self full lockout; companions targeted App Info +
        // Permissions + Uninstall Dialog + Accessibility lock)
        Set<String> allProtectedTargets = new java.util.LinkedHashSet<>(companions);
        allProtectedTargets.add(getPackageName());

        Map<String, Set<String>> cachedLabelsMap = getCompanionLabelsCached(allProtectedTargets);
        boolean isEffectiveAppOverview =
            isEffectiveAppOverviewScreen(
                settingsInfo.toolbarTitle, visibleScreen, isAppsListOverviewScreen);
        boolean isAppInfoScreen =
            isAppInfoScreenContent(
                mCurrentActivity,
                settingsInfo.toolbarTitle,
                visibleScreen,
                isEffectiveAppOverview);
        boolean isStorageSubscreen =
            isAppStorageSubscreenContent(
                settingsInfo.toolbarTitle, visibleScreen, isEffectiveAppOverview);
        boolean isClearDataConfirm = isClearDataConfirmationDialog(visibleScreen);
        boolean isBatterySubscreenContext =
            isAppBatterySubscreenContent(
                visibleScreen, isEffectiveAppOverview, isAppInfoScreen);

        DisplayMetrics screenDm = getResources().getDisplayMetrics();
        String stickyResolvedPkg =
            resolveAndUpdateActiveAppInfoTargetPkg(
                root,
                settingsInfo.toolbarTitle,
                visibleScreen,
                isEffectiveAppOverview,
                isAppInfoScreen,
                isStorageSubscreen,
                isClearDataConfirm,
                isBatterySubscreenContext,
                cachedLabelsMap,
                screenDm.heightPixels,
                isActiveWindow);

        boolean isPermissionControllerPkg = pkg.contains("permissioncontroller");
        boolean isPackageInstallerPkg = pkg.contains("packageinstaller");

        for (String compPkg : allProtectedTargets) {
          Set<String> companionLabels = cachedLabelsMap.get(compPkg);
          boolean matchesCompanion = false;
          String matchedLabel = compPkg;
          if (companionLabels != null) {
            for (String cLabel : companionLabels) {
              if (cLabel.length() >= 3
                  && (visibleScreen.contains(cLabel)
                      || settingsInfo.toolbarTitle.contains(cLabel))) {
                matchesCompanion = true;
                matchedLabel = cLabel;
                break;
              }
            }
          }
          boolean matchesStickyApp =
              !matchesCompanion
                  && !TextUtils.isEmpty(stickyResolvedPkg)
                  && TextUtils.equals(compPkg, stickyResolvedPkg)
                  && (isAppInfoScreen
                      || isStorageSubscreen
                      || isClearDataConfirm
                      || isBatterySubscreenContext);
          if (matchesStickyApp && !TextUtils.isEmpty(mActiveProtectedAppInfoLabel)) {
            matchedLabel = mActiveProtectedAppInfoLabel;
          }
          if (!matchesCompanion && !matchesStickyApp) {
            continue;
          }

          boolean isProtectedTargetToolbar =
              !TextUtils.isEmpty(settingsInfo.toolbarTitle)
                  && (settingsInfo.toolbarTitle.contains(matchedLabel)
                      || settingsInfo.toolbarTitle.contains(compPkg));

          // 1. App Info, Storage & Direct Launcher Uninstall Confirmation Dialog
          boolean isInstalledAppDetails = isAppInfoActivityName(mCurrentActivity);

          boolean isUninstallDialog =
              (isPackageInstallerPkg
                      && (visibleScreen.contains("uninstall")
                          || visibleScreen.contains("delete")))
                  || visibleScreen.contains("do you want to uninstall")
                  || visibleScreen.contains("uninstall this app");

          // Never lock out the whole Settings -> Apps list just because a protected app appears as a list row.
          if (isAppsListOverviewScreen
              && !isProtectedTargetToolbar
              && !isInstalledAppDetails
              && !isUninstallDialog
              && !matchesStickyApp) {
            continue;
          }

          boolean isSelf = getPackageName().equals(compPkg);
          boolean lockAppInfo =
              isSelf
                  || SelfControlManager.hasGuardianAppOption(
                      this, compPkg, SelfControlManager.GUARDIAN_OPT_APP_INFO);
          boolean lockUninstall =
              isSelf
                  || SelfControlManager.hasGuardianAppOption(
                      this, compPkg, SelfControlManager.GUARDIAN_OPT_UNINSTALL);
          boolean lockPerms =
              isSelf
                  || SelfControlManager.hasGuardianAppOption(
                      this, compPkg, SelfControlManager.GUARDIAN_OPT_PERMISSIONS);
          boolean lockA11y =
              !isSelf
                  && SelfControlManager.hasGuardianAppOption(
                      this, compPkg, SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG);

          boolean isSelfAppInfoOrStorage =
              isSelf
                  && (isInstalledAppDetails
                      || isAppInfoScreen
                      || isStorageSubscreen
                      || visibleScreen.contains("force stop")
                      || visibleScreen.contains("clear storage")
                      || visibleScreen.contains("clear data")
                      || visibleScreen.contains("clear cache")
                      || visibleScreen.contains("uninstall updates")
                      || visibleScreen.contains("storage usage"));

          if (isSelfAppInfoOrStorage
              || (lockUninstall && isUninstallDialog)
              || (lockAppInfo && isClearDataConfirm)) {
            mLastInspectedProtectedCompanionPkg = compPkg;
            mLastInspectedProtectedCompanionMs = System.currentTimeMillis();
            triggerHardenedSettingsLockout(
                root,
                isUninstallDialog
                    ? "Protected App uninstall blocked: " + matchedLabel
                    : (isClearDataConfirm
                        ? "Protected App data clear blocked: " + matchedLabel
                        : "Protected App settings locked: " + matchedLabel),
                compPkg);
            return true;
          }

          // 2. Permissions, Usage Access, Overlay, Battery & Special Access Screens
          boolean isPermissionScreen =
              isPermissionControllerPkg
                  || visibleScreen.contains("app permissions")
                  || (visibleScreen.contains("permissions")
                      && (visibleScreen.contains("allowed")
                          || visibleScreen.contains("not allowed")
                          || visibleScreen.contains("don't allow")
                          || visibleScreen.contains("remove permissions")));
          boolean isUsageScreen =
              visibleScreen.contains("usage access")
                  || visibleScreen.contains("usage data")
                  || visibleScreen.contains("permit usage")
                  || visibleScreen.contains("allow usage")
                  || visibleScreen.contains("track what other apps")
                  || visibleScreen.contains("allows an app to track");
          boolean isOverlayScreen =
              visibleScreen.contains("display over other apps")
                  || visibleScreen.contains("appear on top")
                  || visibleScreen.contains("draw over other apps");
          boolean isBatteryScreen = isBatterySubscreenContext;
          boolean isOtherSpecialAccess =
              visibleScreen.contains("modify system settings")
                  || visibleScreen.contains("change system settings")
                  || visibleScreen.contains("alarms & reminders")
                  || visibleScreen.contains("all files access")
                  || visibleScreen.contains("notification access")
                  || visibleScreen.contains("device & app notifications");

          boolean allowSubscreenSpecialLock =
              isPermissionControllerPkg
                  || !isAppInfoScreen
                  || isStorageSubscreen
                  || isBatteryScreen;
          boolean shouldLockSpecialOrBattery =
              allowSubscreenSpecialLock
                  && ((isStorageSubscreen && lockAppInfo)
                      || (isBatteryScreen && (lockAppInfo || lockPerms))
                      || (lockPerms
                          && (isPermissionScreen
                              || isUsageScreen
                              || isOverlayScreen
                              || isOtherSpecialAccess)));

          if (shouldLockSpecialOrBattery
              && (!safeSpecialPassActive
                  || (!TextUtils.isEmpty(settingsInfo.toolbarTitle)
                      && (settingsInfo.toolbarTitle.contains(matchedLabel)
                          || settingsInfo.toolbarTitle.contains(compPkg))))) {
            SelfControlManager.clearSafeSpecialPermissionPass();
            String lockMsg =
                isStorageSubscreen
                    ? "Protected App storage settings locked: " + matchedLabel
                    : (isBatteryScreen
                        ? "Protected App battery settings locked: " + matchedLabel
                        : "Protected App permissions locked: " + matchedLabel);
            triggerGentleSubscreenBackLockout(lockMsg, compPkg);
            return true;
          }

          // 3. Accessibility Detail Screen (hardened across Samsung, Xiaomi & AOSP)
          boolean isCompanionA11yDetail =
              !matchesStickyApp
                  && !isAppInfoScreen
                  && !isStorageSubscreen
                  && !isClearDataConfirm
                  && !settingsInfo.hasInstalledA11yHeaderTitle
                  && !isAppsListOverviewScreen
                  && !isPermissionScreen
                  && !isUsageScreen
                  && !isOverlayScreen
                  && !isBatteryScreen
                  && !isOtherSpecialAccess
                  && (isProtectedTargetToolbar
                      || (isA11yToggleDetailScreen && isA11yDetailContext));

          if (lockA11y && isCompanionA11yDetail) {
              Log.i(
                  TAG,
                  "Instant 0ms ejection triggered for protected companion accessibility detail screen: "
                      + matchedLabel
                      + " (pkg="
                      + compPkg
                      + ", toolbarTitle="
                      + settingsInfo.toolbarTitle
                      + ", hasSwitch="
                      + settingsInfo.hasSwitch
                      + ", isDetails="
                      + isDetailsActivity
                      + ")");
              triggerHardenedSettingsLockout(
                  root, "Protected App Accessibility locked: " + matchedLabel, compPkg);
              return true;
            }
          }

        if (isSettingsPackage(pkg)) {
          String rawSections = SelfControlManager.getBlockedSettingsSectionsRaw(this);
          String wifiSubMatch =
              matchTargetedWifiSubcontrolScreen(rawSections, settingsInfo.toolbarTitle, visibleScreen);
          if (wifiSubMatch != null) {
            triggerHardenedSettingsLockout(root, "Settings section locked", wifiSubMatch);
            return true;
          }
          CompiledKeywordIndex secIdx = getSettingsSectionsIndex();
          if (!secIdx.isEmpty) {
            String tTitle = settingsInfo.toolbarTitle;
            if (!TextUtils.isEmpty(tTitle)) {
              String titleMatch = secIdx.match(tTitle);
              if (titleMatch != null) {
                triggerHardenedSettingsLockout(root, "Settings section locked", titleMatch);
                return true;
              }
            }
            boolean isRootSettingsDashboard =
                !settingsInfo.hasSwitch
                    && ("settings".equals(tTitle)
                        || "connections".equals(tTitle)
                        || "network & internet".equals(tTitle)
                        || "system".equals(tTitle)
                        || "general management".equals(tTitle)
                        || "additional settings".equals(tTitle)
                        || "apps".equals(tTitle)
                        || "more connection settings".equals(tTitle)
                        || "connection & sharing".equals(tTitle)
                        || (TextUtils.isEmpty(tTitle)
                            && visibleScreen.contains("display")
                            && visibleScreen.contains("battery")));
            if (!isRootSettingsDashboard) {
              String matchedSection = secIdx.match(visibleScreen);
              if (matchedSection != null) {
                triggerHardenedSettingsLockout(root, "Settings section locked", matchedSection);
                return true;
              }
            }
          }
          return evaluateCustomElementRulesOnWindow(root, pkg, false, isActiveWindow);
        }
      }
    }

    // 1.5 Custom UI Button / Switch / Element Firewall (for any non-Settings app or system dialog)
    if (evaluateCustomElementRulesOnWindow(root, pkg, false, isActiveWindow)) {
      return true;
    }

    // 2. Check In-App YouTube Shorts & Instagram Reels Blocker (Optional, OFF by default)
    if (SelfControlManager.isShortsAndReelsBlocked(this)) {
      if ("com.google.android.youtube".equals(pkg) && hasAnyViewId(root, YOUTUBE_SHORTS_VIEW_IDS)) {
        triggerSmartExit(pkg, "YouTube Shorts restricted", "shorts");
        return true;
      }
      if ("com.instagram.android".equals(pkg) && hasAnyViewId(root, INSTAGRAM_REELS_VIEW_IDS)) {
        triggerSmartExit(pkg, "Instagram Reels restricted", "reels");
        return true;
      }
    }

    // 3. Check Telegram Adult & NSFW Shield (Optional, OFF by default)
    boolean isTelegram = isTelegramPackage(pkg);
    boolean isWhitelistedTelegramChannel = false;
    if (isTelegram) {
      CompiledKeywordIndex whitelistIdx = getTelegramWhitelistIndex();
      isWhitelistedTelegramChannel =
          !whitelistIdx.isEmpty && findCompiledMatchInTree(root, whitelistIdx, false, 0, pkg) != null;
    }

    if (isTelegram
        && !isWhitelistedTelegramChannel
        && SelfControlManager.isTelegramAdultShieldEnabled(this)) {
      if (SelfControlManager.isTelegramGlobalSearchBlocked(this)) {
        String gsHit = findCompiledMatchInTree(root, getTelegramGlobalSearchIndex(), true, 0, pkg);
        if (gsHit != null) {
          triggerSmartExit(pkg, "Telegram Public/Global Channel Search blocked", gsHit, true);
          return true;
        }
      }
      String nsfwHit = findCompiledMatchInTree(root, getBuiltinNsfwIndex(), true, 0, pkg);
      if (nsfwHit != null) {
        if (SelfControlManager.isContextBrainEnabled(this)) {
          String screenText = collectBoundedScreenText(root, 40, 2000);
          ContextBrain.Evaluation eval = ContextBrain.evaluateTelegramChannelContext(
              "",
              "",
              Collections.emptyList(),
              screenText,
              SelfControlManager.getBrainStrictTopics(this),
              SelfControlManager.getBrainAllowedContextNotes(this));
          if (eval.verdict == ContextBrain.Verdict.ALLOW) {
            nsfwHit = null;
          }
        }
        if (nsfwHit != null) {
          triggerSmartExit(pkg, "Telegram Adult & NSFW Shield triggered", nsfwHit, true);
          return true;
        }
      }
    }

    // 3. Targeted Surface Scanning & 3-Tier App Shield Evaluation:
    // Reuse a single embedded WebView node lookup across both in-app browser blocking and Tier 2 scanning.
    int appTier = SelfControlManager.getEffectiveAppTier(this, pkg);
    AccessibilityNodeInfo webNode = null;
    boolean searchedWebNode = false;

    boolean blockAllInApp = SelfControlManager.isBlockInAppBrowsersEnabled(this);
    Set<String> targetedClosePkgs = SelfControlManager.getBlockedInAppWebViewPackages(this);
    boolean isNewAppWebViewGuarded = SelfControlManager.isPackageNewAppWebViewGuarded(this, pkg);
    boolean shouldCloseThisAppMiniBrowser =
        blockAllInApp || targetedClosePkgs.contains(pkg) || isNewAppWebViewGuarded;
    if (shouldCloseThisAppMiniBrowser && !isExcludedFromWebViewBlock(pkg)) {
      if (!DEFAULT_PRODUCTIVITY_SAFE_APPS.contains(pkg)
          && !SelfControlManager.getKeywordExemptPackages(this).contains(pkg)
          && !isGeminiUi(root, pkg)) {
        webNode = findEmbeddedWebViewNode(root, 0, new int[]{60});
        searchedWebNode = true;
        if (webNode != null) {
          if (webNode != root) {
            webNode.recycle();
          }
          if (isNewAppWebViewGuarded) {
            SelfControlManager.recordAppInboxWebViewBlock(this, pkg, "Embedded WebView");
            triggerSmartExit(
                pkg, "In-app browser blocked — review in App Inbox", "new_app_in_app_webview");
          } else {
            triggerSmartExit(pkg, "In-app browser restricted", "in_app_webview");
          }
          return true;
        }
      }
    }

    // 4. 3-Tier App Shield Evaluation:
    if (appTier == SelfControlManager.APP_TIER_EXEMPT) {
      return false; // Tier 3: Whitelisted / completely exempt app
    }

    boolean isBrowser = isBrowserPackage(pkg);
    boolean isFullScan = (appTier == SelfControlManager.APP_TIER_FULL_SCAN);

    AccessibilityNodeInfo scanRoot = root;
    if (!isFullScan) {
      // Tier 2: Web-Only Shield (Default for everyday apps & uncategorized apps).
      // Native text (Notes, Emails, Banking, Docs) is 100% exempt from keyword scanning.
      // However, any embedded in-app browser (WebView) is strictly filtered like a browser!
      if (!searchedWebNode) {
        webNode = findEmbeddedWebViewNode(root, 0, new int[]{60});
      }
      if (webNode == null) {
        // Pure native app UI (Notes, Emails, WhatsApp, Docs, Banking): do not scan screen text.
        // Only auto-dismiss Settings lockouts when safely outside Settings so Web/App Block Page countdowns finish.
        if (mIsLockoutOverlayShowing
            && mLockoutOverlayTriggeredBySettings
            && !isSettingsPackage(pkg)
            && System.currentTimeMillis() >= mOverlayUnlockAtMillis) {
          mLastLockoutCompletedMillis = System.currentTimeMillis();
          dismissSettingsLockoutOverlayImmediate();
        }
        return false;
      }
      scanRoot = webNode;
    }
    boolean isSafeAppDomainOnly =
        !isBrowser && !isFullScan && SelfControlManager.isSafeAppsDomainOnlyEnabled(this);
    boolean forceHomeOnBlock = isBrowser || isFullScan;

    try {
      // 4a. Check Search Engine Domain & SafeSearch Restrictions FIRST (before search-box focus check,
      // because search engine homepages auto-focus their <input type="search"> box on page load!)
      if (SearchEngineCatalog.getSearchEngineMode(this) != SearchEngineCatalog.MODE_UNRESTRICTED
          || SelfControlManager.isBrowserSafeSearchForced(this)) {
        String seHit = findBlockedSearchEngineInTree(scanRoot, 0, isBrowser);
        if (seHit != null) {
          triggerSmartExit(pkg, "Search Engine / SafeSearch restriction triggered", seHit, forceHomeOnBlock);
          return true;
        }
      }

      // Extract active loaded URL (host/path) for search-entry vs search-results detection,
      // subpage allowlist & Allowlist-Only ('*') checks
      String activePageUrl = "";
      boolean usedStaleUrlFallback = false;
      boolean seenBrowserUrlNode = false;
      if (isBrowser) {
        boolean[] seenUrlNode = new boolean[] {false};
        activePageUrl = extractUnfocusedBrowserUrlFromTree(scanRoot, seenUrlNode);
        seenBrowserUrlNode = seenUrlNode[0];
        long nowUrlMs = System.currentTimeMillis();
        if (!activePageUrl.isEmpty()) {
          mLastKnownBrowserPkg = pkg;
          mLastKnownBrowserUrl = activePageUrl;
          mLastKnownBrowserUrlUpdatedMs = nowUrlMs;
        } else if (!seenUrlNode[0]
            && TextUtils.equals(pkg, mLastKnownBrowserPkg)
            && !TextUtils.isEmpty(mLastKnownBrowserUrl)
            && (nowUrlMs - mLastKnownBrowserUrlUpdatedMs) < 15_000L) {
          activePageUrl = mLastKnownBrowserUrl;
          usedStaleUrlFallback = true;
        }
      } else if (scanRoot != root) {
        activePageUrl = extractWebViewUrlFromTree(scanRoot, 0, new int[] {320});
      }

      if (SelfControlManager.isBrowserSafeSearchForced(this) && !activePageUrl.isEmpty()) {
        String urlSeHit = findSafeSearchBypassToken(activePageUrl);
        if (urlSeHit != null) {
          triggerSmartExit(
              pkg, "Search Engine / SafeSearch restriction triggered", urlSeHit, forceHomeOnBlock);
          return true;
        }
      }

      boolean isSearchResults = isSearchResultsWindow(scanRoot, pkg);
      int searchFocusKind = getFocusedSearchInputKind(scanRoot, pkg);
      boolean isBrowserUrlBarFocused = (searchFocusKind == SEARCH_FOCUS_BROWSER_URL_BAR);
      boolean isSearchEntry = !isSearchResults && (searchFocusKind != SEARCH_FOCUS_NONE);
      boolean isDedicatedSearchEntryUrl =
          isSearchEntry
              && !isSearchResults
              && isDedicatedSearchEntryUrl(activePageUrl.toLowerCase(Locale.ROOT));
      SearchScanContext searchCtx =
          new SearchScanContext(
              isSearchResults,
              isSearchEntry,
              isBrowserUrlBarFocused,
              isDedicatedSearchEntryUrl);

      List<String> exceptionEntries =
          !activePageUrl.isEmpty()
              ? SelfControlManager.getBuiltinPackExceptionsPreservingCase(this)
              : Collections.emptyList();
      String matchedAllowRule =
          !activePageUrl.isEmpty()
              ? SelfControlManager.findMatchingUrlAllowlistRule(activePageUrl, exceptionEntries)
              : null;

      // 4b-pre. Allowlist-Only Web Mode ('*' in Website URL Blocklist) across all browsers & WebViews
      if (SelfControlManager.hasCustomBlocklistWildcardAll(this)
          && !activePageUrl.isEmpty()
          && matchedAllowRule == null) {
        String activeHost = SelfControlManager.extractDomainHostFromUrlText(activePageUrl);
        triggerSmartExit(
            pkg,
            "Allowlist-Only Web: site not on whitelist",
            !activeHost.isEmpty() ? activeHost : activePageUrl,
            forceHomeOnBlock);
        return true;
      }

      Set<String> suppressedUrlTokens = null;
      Set<String> suppressedBuiltinHostTokens = null;
      boolean skipKeywordsOnThisPage = false;
      if (matchedAllowRule != null) {
        int allowScore = SelfControlManager.getUrlPatternSpecificity(matchedAllowRule);
        int blockScore =
            SelfControlManager.findLongestBlockedUrlMatchLength(
                activePageUrl, SelfControlManager.getEffectiveCustomBlockedUrls(this));
        if (allowScore >= blockScore) {
          suppressedUrlTokens =
              SelfControlManager.buildAllowlistSuppressionTokens(
                  matchedAllowRule, SelfControlManager.isUrlBlocklistAsKeywordsEnabled(this));
          skipKeywordsOnThisPage =
              !usedStaleUrlFallback
                  && SelfControlManager.shouldSkipKeywordsOnMatchedUrl(
                      SelfControlManager.isAllowlistExemptsKeywordsEnabled(this),
                      matchedAllowRule,
                      allowScore,
                      blockScore);
        }
        suppressedBuiltinHostTokens =
            SelfControlManager.buildAllowlistSuppressionTokens(matchedAllowRule, false);
      }

      // 4b-1. Check Direct-Only Custom Website URL Blocklist against active URL / native chrome
      // (never triggers on links/embeds inside unrelated WebView DOM pages).
      CompiledKeywordIndex directIdx = getDirectUrlBlocklistIndex();
      if (!directIdx.isEmpty) {
        String matchedDirect = null;
        if (!activePageUrl.isEmpty()) {
          matchedDirect = directIdx.match(activePageUrl, suppressedUrlTokens);
        } else if ((isBrowser && !seenBrowserUrlNode) || (!isBrowser && scanRoot != root)) {
          // Unrecognized third-party browser URL bar or in-app WebView without extras("url"):
          // scan only native chrome/toolbar outside the WebView DOM (never webpage body links).
          matchedDirect =
              findCompiledMatchInTree(
                  root, directIdx, true, 0, pkg, searchCtx, suppressedUrlTokens, true);
        }
        if (matchedDirect != null) {
          triggerSmartExit(
              pkg, "Website URL Blocklist triggered", matchedDirect, forceHomeOnBlock);
          return true;
        }
      }

      // 4b-2. Check Cascade-Blocked Websites (host + any page loading/linking to them),
      // optional 5+ letter brand stems, and Chromium ERR_BLOCKED_BY_ADMINISTRATOR pages.
      CompiledKeywordIndex cascadeIdx = getCascadeAndScreenUrlIndex();
      if (!cascadeIdx.isEmpty) {
        String matchedCascade =
            findCompiledMatchInTree(
                scanRoot, cascadeIdx, true, 0, pkg, searchCtx, suppressedUrlTokens);
        if (matchedCascade != null) {
          boolean isAdminErr = "err_blocked_by_administrator".equalsIgnoreCase(matchedCascade);
          boolean isDomainOrPath = matchedCascade.contains(".") || matchedCascade.contains("/");
          String reason =
              (!isAdminErr && isDomainOrPath)
                  ? "Cascade Block: page loads or links to blocked site"
                  : "Website URL Blocklist triggered";
          triggerSmartExit(pkg, reason, matchedCascade, forceHomeOnBlock);
          return true;
        }
      }

      // Never eject the user on an active trash/delete confirmation dialog so they can confirm deletion
      if (isDeleteOrTrashConfirmationDialog(scanRoot)) {
        return false;
      }

      // 5. Check Built-in Adult, Proxy & Keyword Pack Device-Wide
      if (SelfControlManager.isBuiltinAdultPackEnabled(this)
          && !(isTelegram && isWhitelistedTelegramChannel)) {
        String builtinHit =
            findCompiledMatchInTree(
                scanRoot,
                getBuiltinNsfwIndex(),
                true,
                0,
                pkg,
                searchCtx,
                suppressedBuiltinHostTokens);
        if (builtinHit != null) {
          boolean isDomainHit =
              builtinHit.contains(".")
                  || builtinHit.contains("/")
                  || getBuiltinNsfwIndex().exactBlockedHosts.contains(builtinHit)
                  || getBuiltinNsfwIndex().explicitBlockedRoots.contains(builtinHit);
          if (!(skipKeywordsOnThisPage && !isDomainHit)
              && (!isSafeAppDomainOnly || isDomainHit)) {
            if (!isDomainHit
                && shouldSuppressKeywordHitWithContextBrain(
                    pkg, activePageUrl, scanRoot, searchCtx, builtinHit)) {
              // Suppress clear false positive on ambiguous word (medical/dev/art context).
            } else {
              String builtinReason =
                  isDomainHit ? "Built-in Domain Shield triggered" : "Built-in Keyword Shield triggered";
              triggerSmartExit(pkg, builtinReason, builtinHit, forceHomeOnBlock);
              return true;
            }
          }
        }
      }

      // 6. Check User-Configured On-Screen Keyword & Actor Name Blocker (O(1) HashSet/HashMap)
      // In Safe Apps Domain-Only Mode (or when an allowed page explicitly skips keywords), skip plain-text keyword scanning.
      if (!isSafeAppDomainOnly && !skipKeywordsOnThisPage) {
        CompiledKeywordIndex kwIdx = getUserKeywordsIndex();
        if (!kwIdx.isEmpty) {
          String matchedKeyword =
              findCompiledMatchInTree(
                  scanRoot,
                  kwIdx,
                  true,
                  0,
                  pkg,
                  searchCtx,
                  suppressedUrlTokens);
          if (matchedKeyword != null) {
            if (!shouldSuppressKeywordHitWithContextBrain(
                pkg, activePageUrl, scanRoot, searchCtx, matchedKeyword)) {
              triggerSmartExit(
                  pkg, "Blocked keyword detected on screen", matchedKeyword, forceHomeOnBlock);
              return true;
            }
          }
        }
        CompiledKeywordIndex strictIdx = getBrainStrictTopicsIndex();
        if (!strictIdx.isEmpty && SelfControlManager.isContextBrainEnabled(this)) {
          String strictHit =
              findCompiledMatchInTree(
                  scanRoot,
                  strictIdx,
                  true,
                  0,
                  pkg,
                  searchCtx,
                  suppressedUrlTokens);
          if (strictHit != null) {
            triggerSmartExit(
                pkg, "Smart Shield blocked topic", strictHit, forceHomeOnBlock);
            return true;
          }
        }
        if (evaluateProactiveBrainIfNeeded(
            pkg, activePageUrl, scanRoot, searchCtx, forceHomeOnBlock)) {
          return true;
        }
      }

      // 7. Passive Audit Logging for Browser Policy & DNS Web Filter Blocks
      if (isBrowserPackage(pkg)) {
        checkAndLogBrowserOrDnsErrorPage(pkg, scanRoot);
      }
    } finally {
      if (scanRoot != root && scanRoot != null) {
        scanRoot.recycle();
      }
    }
    return false;
  }

  /**
   * Checks incoming window activities against known bypass vectors from the curated bypass catalog
   * (159 in-app browser activities, 16 OEM task killers, 15 assistant search portals, and YouTube settings).
   */
  private boolean checkActivityBypassShield(String pkg, String cls, AccessibilityNodeInfo root) {
    if (TextUtils.isEmpty(pkg) || TextUtils.isEmpty(cls)) {
      return false;
    }
    // Never block TestDPC itself, SystemUI, or registered keyboards / home launchers
    if (getPackageName().equals(pkg)
        || "com.android.systemui".equals(pkg)
        || isRegisteredImeOrLauncherPackage(pkg)) {
      return false;
    }

    String fullComponent = pkg + "/" + cls;

    // 1. OEM Task Killer / Battery Saver Screen Protection (guards Accessibility Guard from being killed)
    if (SelfControlManager.isLockAccessibilityInSettingsEnabled(this)) {
      Set<String> oemKillers = SelfControlManager.getOemKillerActivities(this);
      if (oemKillers.contains(fullComponent) || oemKillers.contains(cls)) {
        triggerHardenedSettingsLockout(root, "OEM Task Killer locked to protect Accessibility Guard", cls);
        return true;
      }
    }

    // 2. In-App Browser & Embedded WebView Interception
    if (SelfControlManager.isSmartWebViewEnforcementEnabled(this)) {
      if (!SelfControlManager.getKeywordExemptPackages(this).contains(pkg)
          && !DEFAULT_PRODUCTIVITY_SAFE_APPS.contains(pkg)
          && !isGeminiUi(root, pkg)) {
        // 2. In-App Browser & Embedded WebView Interception
        Set<String> inAppActivities = SelfControlManager.getInAppBrowserActivities(this);
        if (inAppActivities.contains(fullComponent) || (!cls.equals(pkg) && inAppActivities.contains(cls))) {
          triggerSmartExit(pkg, "In-app browser restricted", "in_app_browser");
          return true;
        }

        // 3. AI / Voice Assistant Web Search Bypass
        Set<String> assistantActivities = SelfControlManager.getAssistantSearchActivities(this);
        if (assistantActivities.contains(fullComponent) || (!cls.equals(pkg) && assistantActivities.contains(cls))) {
          triggerSmartExit(pkg, "Assistant web search restricted", "assistant_search");
          return true;
        }

        // 4. Instant Apps Ephemeral Browser Bypass
        Set<String> instantActivities = SelfControlManager.getInstantAppActivities(this);
        if (instantActivities.contains(fullComponent) || (!cls.equals(pkg) && instantActivities.contains(cls))) {
          triggerSmartExit(pkg, "Instant app restricted", "instant_app");
          return true;
        }
      }
    }

    // 5. YouTube Settings Restriction Bypass Protection
    if (SelfControlManager.getYouTubeRestrictedMode(this) > SelfControlManager.YOUTUBE_RESTRICT_OFF) {
      Set<String> ytSettings = SelfControlManager.getYoutubeSettingsActivities(this);
      if (ytSettings.contains(fullComponent) || ytSettings.contains(cls)) {
        triggerSmartExit(pkg, "YouTube settings locked to preserve Restricted Mode", "youtube_settings");
        return true;
      }
    }

    return false;
  }

  /**
   * Hardened zero-cooldown lockout for Android Settings & Accessibility Self-Lock.
   * Defeats:
   * 1. Fast fingers / rapid tapping (0ms cooldown + programmatic Cancel button click on confirmation dialogs).
   * 2. Slowed animations in Developer Options (wipes the Settings task stack via Intent instead of waiting for Back animation).
   * 3. Split-Screen & Samsung Pop-up View floating windows (replaces the Settings activity inside the floating/split window itself).
   */
  private Handler mLockoutHandler = null;

  private Handler getLockoutHandler() {
    if (mLockoutHandler == null) {
      mLockoutHandler = new Handler(Looper.getMainLooper());
    }
    return mLockoutHandler;
  }

  private static void appendNodeTexts(AccessibilityNodeInfo node, StringBuilder sb, int depth) {
    if (node == null || depth > 4 || sb.length() > 600) {
      return;
    }
    CharSequence t = node.getText();
    if (t != null) {
      sb.append(t).append(' ');
    }
    CharSequence d = node.getContentDescription();
    if (d != null) {
      sb.append(d).append(' ');
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          appendNodeTexts(c, sb, depth + 1);
        } finally {
          try {
            c.recycle();
          } catch (Exception ignored) {
          }
        }
      }
    }
  }

  private static boolean containsWholePhrase(String haystack, String needle) {
    int pos = haystack.indexOf(needle);
    while (pos != -1) {
      boolean startOk = (pos == 0) || !Character.isLetterOrDigit(haystack.charAt(pos - 1));
      int end = pos + needle.length();
      boolean endOk =
          (end == haystack.length()) || !Character.isLetterOrDigit(haystack.charAt(end));
      if (startOk && endOk) {
        return true;
      }
      pos = haystack.indexOf(needle, pos + 1);
    }
    return false;
  }

  static boolean isScrollableContainerClassName(String cls) {
    if (cls == null || cls.isEmpty()) {
      return false;
    }
    return cls.contains("RecyclerView")
        || cls.contains("ListView")
        || cls.contains("ScrollView")
        || cls.contains("WebView")
        || cls.contains("ContentView")
        || cls.contains("GeckoView");
  }

  private static boolean isScrollableListContainer(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    if (node.isScrollable() || isWebViewContainerNode(node)) {
      return true;
    }
    CharSequence cls = node.getClassName();
    return cls != null && isScrollableContainerClassName(cls.toString());
  }

  /** Ejects instantly when a protected app's row is tapped inside Settings. */
  private boolean handlePreemptiveProtectedClick(AccessibilityEvent event, String settingsPkg) {
    // Only skip if the user is actively inside the Settings Search intelligence package
    // or a dedicated Settings Search activity — and NEVER skip if they tapped the "Installed apps"
    // Accessibility row itself!
    StringBuilder sb = new StringBuilder();
    if (event.getText() != null) {
      for (CharSequence cs : event.getText()) {
        if (cs != null) {
          sb.append(cs).append(' ');
        }
      }
    }
    CharSequence eventDesc = event.getContentDescription();
    if (eventDesc != null) {
      sb.append(eventDesc).append(' ');
    }
    String clickedPrimaryLabel = "";
    AccessibilityNodeInfo src = event.getSource();
    if (src != null) {
      // If src is not already a clickable row container, climb up to the enclosing clickable row
      // (stopping before RecyclerView/ListView/ScrollView) so tapping a child text/icon/switch
      // captures the row's title without climbing above the row container into the whole screen.
      AccessibilityNodeInfo rowRoot = src;
      if (!src.isClickable()) {
        for (int i = 0; i < 4; i++) {
          AccessibilityNodeInfo parent = rowRoot.getParent();
          if (parent == null) {
            break;
          }
          if (isScrollableListContainer(parent)) {
            parent.recycle();
            break;
          }
          if (rowRoot != src) {
            rowRoot.recycle();
          }
          rowRoot = parent;
          if (rowRoot.isClickable()) {
            break;
          }
        }
      }
      try {
        appendNodeTexts(rowRoot, sb, 0);
        clickedPrimaryLabel = extractCleanPrimaryLabel(rowRoot, 90).toLowerCase(Locale.ROOT);
      } finally {
        if (rowRoot != src) {
          rowRoot.recycle();
        }
        src.recycle();
      }
    }
    String clicked = sb.toString().toLowerCase(Locale.ROOT).trim();
    if (clicked.isEmpty()) {
      return false;
    }

    // Preemptively block "Installed apps" / "Installed services" submenu row tap ONLY when explicitly
    // locking the whole Installed Apps Accessibility submenu or Special App Access Main Hub.
    boolean lockInstalledA11yTap =
        SelfControlManager.isLockAccessibilityInstalledAppsEnabled(this)
            || SelfControlManager.getLockedSpecialPermissions(this)
                .contains(SelfControlManager.SPECIAL_PERM_HUB);
    if (lockInstalledA11yTap) {
      if (containsWholePhrase(clicked, "installed apps")
          || containsWholePhrase(clicked, "installed services")
          || containsWholePhrase(clicked, "downloaded apps")
          || containsWholePhrase(clicked, "downloaded services")
          || containsWholePhrase(clicked, "more downloaded services")
          || clicked.contains("التطبيقات المثبتة")
          || clicked.contains("الخدمات التي تم تنزيلها")
          || containsWholePhrase(clicked, "applications installées")
          || containsWholePhrase(clicked, "installierte apps")
          || containsWholePhrase(clicked, "aplicaciones instaladas")
          || containsWholePhrase(clicked, "yüklü uygulamalar")
          || clicked.contains("설치된 앱")) {
        mLastInstalledA11ySubmenuMs = System.currentTimeMillis();
        triggerHardenedSettingsLockout(
            null, "Installed Apps Accessibility submenu locked by policy", "installed_a11y_submenu_lock");
        return true;
      }
    }

    // Never intercept general Settings search results for app names.
    if (isSettingsSearchEnvironment(settingsPkg, mCurrentActivity)) {
      return false;
    }
    Set<String> lockedSpecialPerms = SelfControlManager.getLockedSpecialPermissions(this);
    if (!lockedSpecialPerms.isEmpty()) {
      boolean lockHub = lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_HUB);
      boolean hitSpecialPerm = false;
      if (lockHub
          && (containsWholePhrase(clicked, "special access")
              || containsWholePhrase(clicked, "special app access"))) {
        hitSpecialPerm = true;
      } else if ((lockHub
              || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_USAGE_ACCESS))
          && (containsWholePhrase(clicked, "usage data access")
              || containsWholePhrase(clicked, "usage access"))) {
        hitSpecialPerm = true;
      } else if ((lockHub
              || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_OVERLAY))
          && (containsWholePhrase(clicked, "appear on top")
              || containsWholePhrase(clicked, "display over other apps"))) {
        hitSpecialPerm = true;
      } else if ((lockHub
              || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_DEVICE_ADMIN))
          && (containsWholePhrase(clicked, "device admin apps")
              || containsWholePhrase(clicked, "device administrators"))) {
        hitSpecialPerm = true;
      } else if ((lockHub
              || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_ALARMS))
          && (containsWholePhrase(clicked, "alarms and reminders")
              || containsWholePhrase(clicked, "alarms & reminders"))) {
        hitSpecialPerm = true;
      } else if ((lockHub
              || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_MODIFY_SETTINGS))
          && (containsWholePhrase(clicked, "change system settings")
              || containsWholePhrase(clicked, "modify system settings"))) {
        hitSpecialPerm = true;
      } else if ((lockHub
              || lockedSpecialPerms.contains(SelfControlManager.SPECIAL_PERM_NOTIFICATION_ACCESS))
          && (containsWholePhrase(clicked, "notification access")
              || containsWholePhrase(clicked, "device & app notifications")
              || containsWholePhrase(clicked, "do not disturb permission"))) {
        hitSpecialPerm = true;
      } else if ((lockHub
              || lockedSpecialPerms.contains(
                  SelfControlManager.SPECIAL_PERM_ALL_FILES_AND_UNKNOWN))
          && (containsWholePhrase(clicked, "all files access")
              || containsWholePhrase(clicked, "install unknown apps"))) {
        hitSpecialPerm = true;
      }
      if (hitSpecialPerm) {
        triggerHardenedSettingsLockout(
            null, "Special App Access locked by policy", "special_access_lock");
        return true;
      }
    }

    // Obtain active window root once for Settings header / App Info failsafe resolution.
    AccessibilityNodeInfo rootForClick = getRootInActiveWindow();
    String preemptToolbarLower = "";
    if (rootForClick != null) {
      try {
        preemptToolbarLower = collectToolbarAndHeaderLower(rootForClick);
        // Cold-open failsafe: if mActiveProtectedAppInfoPkg was not resolved yet during the
        // first milliseconds of opening App Info, resolve it directly from the header right now.
        if (TextUtils.isEmpty(mActiveProtectedAppInfoPkg)
            && !isAppsListOrOverviewToolbarTitle(preemptToolbarLower)) {
          DisplayMetrics dm = getResources().getDisplayMetrics();
          Set<String> allTargets = new java.util.LinkedHashSet<>(
              SelfControlManager.getExpandedProtectedCompanionPackages(this));
          allTargets.add(getPackageName());
          Map<String, Set<String>> hdrLabels = getCompanionLabelsCached(allTargets);
          String hdrText = collectAppInfoHeaderTextLower(rootForClick, dm.heightPixels);
          for (Map.Entry<String, Set<String>> entry : hdrLabels.entrySet()) {
            for (String lbl : entry.getValue()) {
              if (matchesProtectedAppLabel(hdrText, lbl)) {
                mActiveProtectedAppInfoPkg = entry.getKey();
                mActiveProtectedAppInfoLabel = lbl;
                break;
              }
            }
            if (!TextUtils.isEmpty(mActiveProtectedAppInfoPkg)) {
              break;
            }
          }
        }
      } finally {
        rootForClick.recycle();
      }
    }

    // Failsafe behind micro-shields when inside a guarded app's App Info / Storage / Battery page.
    if (!TextUtils.isEmpty(mActiveProtectedAppInfoPkg)) {
      String activePkg = mActiveProtectedAppInfoPkg;
      boolean isSelfActive = getPackageName().equals(activePkg);
      boolean lockAppInfo =
          isSelfActive
              || SelfControlManager.hasGuardianAppOption(
                  this, activePkg, SelfControlManager.GUARDIAN_OPT_APP_INFO);
      boolean lockUninstall =
          isSelfActive
              || SelfControlManager.hasGuardianAppOption(
                  this, activePkg, SelfControlManager.GUARDIAN_OPT_UNINSTALL);
      boolean lockPerms =
          isSelfActive
              || SelfControlManager.hasGuardianAppOption(
                  this, activePkg, SelfControlManager.GUARDIAN_OPT_PERMISSIONS);
      boolean osUserControlDisabled =
          !isSelfActive
              && SelfControlManager.isOsUserControlDisabledForPackage(this, activePkg);
      boolean osUninstallBlocked =
          !isSelfActive
              && SelfControlManager.isOsUninstallBlockedForPackage(this, activePkg);
      String controlCheckLabel =
          !TextUtils.isEmpty(clickedPrimaryLabel) ? clickedPrimaryLabel : clicked;
      if (shouldShieldAppPageControl(
          controlCheckLabel,
          isSelfActive,
          lockAppInfo,
          lockUninstall && !osUninstallBlocked,
          lockPerms,
          osUserControlDisabled)) {
        if (isSelfActive) {
          triggerHardenedSettingsLockout(
              null, "Protected App control locked: " + controlCheckLabel, activePkg);
        } else {
          triggerGentleSubscreenBackLockout(
              "Protected App control locked: " + controlCheckLabel, activePkg);
        }
        return true;
      }
    }

    // Check active Settings header/screen to avoid blocking companion rows in Settings > Apps list.
    boolean isA11yOrSpecialList =
        "com.samsung.accessibility".equals(settingsPkg)
            || preemptToolbarLower.contains("accessibility")
            || preemptToolbarLower.contains("installed apps")
            || preemptToolbarLower.contains("installed services")
            || preemptToolbarLower.contains("downloaded")
            || preemptToolbarLower.contains("special access")
            || preemptToolbarLower.contains("usage")
            || preemptToolbarLower.contains("appear on top")
            || preemptToolbarLower.contains("display over other")
            || preemptToolbarLower.contains("modify system settings")
            || preemptToolbarLower.contains("change system settings")
            || preemptToolbarLower.contains("notification access")
            || preemptToolbarLower.contains("device admin")
            || (mCurrentActivity != null
                && (mCurrentActivity.contains("Accessibility")
                    || mCurrentActivity.contains("UsageAccess")
                    || mCurrentActivity.contains("DrawOverlay")));

    Set<String> targets = new java.util.LinkedHashSet<>(
        SelfControlManager.getExpandedProtectedCompanionPackages(this));
    targets.add(getPackageName());
    Map<String, Set<String>> labelsMap = getCompanionLabelsCached(targets);
    for (String compPkg : targets) {
      boolean isSelf = getPackageName().equals(compPkg);
      boolean locked =
          isSelf
              || (isA11yOrSpecialList
                  && (SelfControlManager.hasGuardianAppOption(
                          this, compPkg, SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG)
                      || SelfControlManager.hasGuardianAppOption(
                          this, compPkg, SelfControlManager.GUARDIAN_OPT_PERMISSIONS)));
      if (!locked) {
        continue;
      }
      Set<String> labels = labelsMap.get(compPkg);
      if (labels == null) {
        continue;
      }
      for (String label : labels) {
        // Word-boundary match on the tapped row so leading status/icon text on Samsung One UI never misses
        if (label.length() >= 3 && containsWholePhrase(clicked, label)) {
          Log.i(TAG, "Preemptive click ejection for protected row: " + label);
          SelfControlManager.clearSafeSpecialPermissionPass();
          mLastInspectedProtectedCompanionPkg = compPkg;
          mLastInspectedProtectedCompanionMs = System.currentTimeMillis();
          triggerHardenedSettingsLockout(null, "Protected App locked: " + label, compPkg);
          return true;
        }
      }
    }

    // Also preemptively block tapping a row that matches a user-configured Blocked Settings Section
    String rawSections = SelfControlManager.getBlockedSettingsSectionsRaw(this);
    String wifiSubClickMatch = matchTargetedWifiSubcontrolClick(rawSections, clicked);
    if (wifiSubClickMatch != null) {
      triggerHardenedSettingsLockout(null, "Settings section locked", wifiSubClickMatch);
      return true;
    }
    CompiledKeywordIndex secIdx = getSettingsSectionsIndex();
    if (!secIdx.isEmpty) {
      String matchedSection = secIdx.match(clicked);
      if (matchedSection != null) {
        triggerHardenedSettingsLockout(null, "Settings section locked", matchedSection);
        return true;
      }
    }
    return false;
  }

  /**
   * Gentle lockout for guarded companion-app sub-screens (e.g. Appear on top, Battery, Permissions):
   * pops back once to App Info without booting to Home or killing Settings.
   */
  private void triggerGentleSubscreenBackLockout(String reasonToast, String matchedRule) {
    triggerGentleSubscreenBackLockout(reasonToast, matchedRule, /* isTrapPenalty= */ false);
  }

  private void triggerGentleSubscreenBackLockout(
      String reasonToast, String matchedRule, boolean isTrapPenalty) {
    showSettingsLockoutOverlay(
        reasonToast, /* evacuateToHome= */ true, /* firstAttemptCooldownMs= */ 0L, isTrapPenalty);
    performGlobalAction(GLOBAL_ACTION_BACK);
    recordAndToastSettingsBlock(reasonToast, matchedRule);
  }

  private void recordAndToastSettingsBlock(String reasonToast, String matchedRule) {
    long now = System.currentTimeMillis();
    if (now - mLastBackActionMillis >= 800L) {
      mLastBackActionMillis = now;
      SelfControlManager.logBlockedEvent(
          this, "com.android.settings", reasonToast, matchedRule);
      showBlockToast(reasonToast, matchedRule);
    }
  }

  private void triggerHardenedSettingsLockout(
      AccessibilityNodeInfo root, String reasonToast, String matchedRule) {
    triggerHardenedSettingsLockout(root, reasonToast, matchedRule, /* isTrapPenalty= */ false);
  }

  private void triggerHardenedSettingsLockout(
      AccessibilityNodeInfo root, String reasonToast, String matchedRule, boolean isTrapPenalty) {
    // 0. Immediately attach the full-screen touch-consuming TYPE_ACCESSIBILITY_OVERLAY shield (<1ms)
    //    so rapid consecutive taps physically cannot reach any app row or toggle switch underneath!
    showSettingsLockoutOverlay(
        reasonToast, /* evacuateToHome= */ true, /* firstAttemptCooldownMs= */ 0L, isTrapPenalty);

    // 1. If a "Stop / Turn off Accessibility?" dialog is open, programmatically click its Cancel button
    if (root != null) {
      clickCancelButtonIfPresent(root);
    }

    // 2. Send user to Home cleanly (avoiding BACK+HOME in the same tick which can drop HOME),
    //    then follow up if Settings remains active underneath.
    performGlobalAction(GLOBAL_ACTION_HOME);

    // 3. Multi-stage follow-up while the overlay shield covers the screen to crush any late SubSettings
    //    transition queued by RecyclerView clicks and purge the Settings task stack in the background.
    try {
      Handler h = getLockoutHandler();
      h.postDelayed(() -> {
        if (isSettingsPackage(mCurrentPackage) || isSettingsWindowActiveUnderneath()) {
          performGlobalAction(GLOBAL_ACTION_BACK);
          performGlobalAction(GLOBAL_ACTION_HOME);
        }
      }, 45L);
      h.postDelayed(() -> {
        if (isSettingsWindowActiveUnderneath()) {
          performGlobalAction(GLOBAL_ACTION_BACK);
          performGlobalAction(GLOBAL_ACTION_HOME);
        }
        BG_EXECUTOR.execute(
            () -> {
              try {
                ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                  am.killBackgroundProcesses("com.android.settings");
                  am.killBackgroundProcesses("com.samsung.accessibility");
                }
              } catch (Exception ignored) {
              }
            });
      }, 150L);
    } catch (Throwable t) {
      Log.w(TAG, "Failed scheduling background settings purge", t);
    }

    recordAndToastSettingsBlock(reasonToast, matchedRule);
  }

  private boolean isSettingsWindowActiveUnderneath() {
    try {
      AccessibilityNodeInfo root = getRootInActiveWindow();
      if (root != null) {
        try {
          String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
          if (isSettingsPackage(pkg)) {
            return true;
          }
        } finally {
          try {
            root.recycle();
          } catch (Exception ignored) {
          }
        }
      }
      List<AccessibilityWindowInfo> windows = getWindows();
      if (windows != null) {
        for (int i = 0; i < windows.size(); i++) {
          AccessibilityWindowInfo win = windows.get(i);
          if (win == null) {
            continue;
          }
          AccessibilityNodeInfo winRoot = win.getRoot();
          if (winRoot != null) {
            try {
              String wPkg =
                  winRoot.getPackageName() != null ? winRoot.getPackageName().toString() : "";
              if (isSettingsPackage(wPkg)) {
                return true;
              }
            } finally {
              try {
                winRoot.recycle();
              } catch (Exception ignored) {
              }
            }
          }
        }
      }
    } catch (Throwable ignored) {
    }
    return false;
  }

  /**
   * Computes mandatory Block Page wait duration in ms. Standard block pages escalate linearly
   * (1x..6x base), while Orange Trap Box taps apply a stricter floor and steeper penalty (2x..12x base).
   */
  static long computeBlockPageLockoutDelayMs(
      int baseDelaySeconds, int consecutiveAttempts, boolean isTrapPenalty) {
    long baseMs = SelfControlManager.clampBlockPageBaseDelaySeconds(baseDelaySeconds) * 1000L;
    int attempt = Math.max(1, consecutiveAttempts);
    int mult = Math.min(6, attempt);
    if (isTrapPenalty) {
      long trapBaseMs = Math.max(baseMs * 2L, 5000L);
      return Math.min(180_000L, trapBaseMs * mult);
    }
    return Math.min(120_000L, baseMs * mult);
  }

  private void updateLockoutCountdownUi(long remMs) {
    if (remMs > 0L) {
      int secs = (int) Math.max(1L, (remMs + 999L) / 1000L);
      if (mOverlayCountdownView != null) {
        mOverlayCountdownView.setText("Mandatory wait: " + secs + "s...");
      }
      if (mOverlayHomeBtn != null) {
        mOverlayHomeBtn.setEnabled(false);
        mOverlayHomeBtn.setAlpha(0.5f);
        if (mLastLockoutWasTrapPenalty) {
          mOverlayHomeBtn.setText("\uD83D\uDFE0 Trap Penalty (" + secs + "s)");
        } else if (!mOverlayEvacuateToHome && mConsecutiveSettingsLockouts <= 1) {
          mOverlayHomeBtn.setText("Returning to app (" + secs + "s)");
        } else {
          mOverlayHomeBtn.setText("\u23F3 Mandatory Wait (" + secs + "s)");
        }
      }
      return;
    }
    if (mOverlayCountdownView != null) {
      mOverlayCountdownView.setText("Wait complete — returning Home");
    }
    if (mOverlayHomeBtn != null) {
      mOverlayHomeBtn.setEnabled(true);
      mOverlayHomeBtn.setAlpha(1.0f);
      mOverlayHomeBtn.setText("Return to Home");
    }
  }

  private final Runnable mOverlayTickRunnable =
      new Runnable() {
        @Override
        public void run() {
          if (!mIsLockoutOverlayShowing) {
            return;
          }
          long now = System.currentTimeMillis();
          long remMs = mOverlayUnlockAtMillis - now;

          // Continuously ensure Settings (or a hard-locked package during active countdown) is evacuated
          boolean settingsActive = isSettingsWindowActiveUnderneath();
          boolean lockedPkgActive =
              !settingsActive
                  && remMs > 0
                  && !TextUtils.isEmpty(mLockoutEvacuatePackage)
                  && TextUtils.equals(mLockoutEvacuatePackage, mCurrentPackage);
          if (mOverlayEvacuateToHome && (settingsActive || lockedPkgActive)) {
            performGlobalAction(GLOBAL_ACTION_BACK);
            performGlobalAction(GLOBAL_ACTION_HOME);
          }

          if (remMs > 0) {
            updateLockoutCountdownUi(remMs);
            getLockoutHandler().postDelayed(this, 200L);
          } else {
            // Never lift the shield if Settings is still visible underneath (e.g. split screen or slow transition)
            if (mOverlayEvacuateToHome && isSettingsWindowActiveUnderneath()) {
              performGlobalAction(GLOBAL_ACTION_BACK);
              performGlobalAction(GLOBAL_ACTION_HOME);
              mOverlayUnlockAtMillis = now + 700L;
              updateLockoutCountdownUi(700L);
              getLockoutHandler().postDelayed(this, 200L);
              return;
            }
            updateLockoutCountdownUi(0L);
            mLastLockoutCompletedMillis = now;
            dismissSettingsLockoutOverlayImmediate();
          }
        }
      };

  private void showSettingsLockoutOverlay(String reasonToast) {
    showSettingsLockoutOverlay(
        reasonToast,
        /* evacuateToHome= */ true,
        /* firstAttemptCooldownMs= */ 0L,
        /* isTrapPenalty= */ false);
  }

  private void showSettingsLockoutOverlay(
      String reasonToast, boolean evacuateToHome, long firstAttemptCooldownMs) {
    showSettingsLockoutOverlay(
        reasonToast, evacuateToHome, firstAttemptCooldownMs, /* isTrapPenalty= */ false);
  }

  private void showSettingsLockoutOverlay(
      String reasonToast,
      boolean evacuateToHome,
      long firstAttemptCooldownMs,
      boolean isTrapPenalty) {
    if (!SelfControlManager.isLockoutOverlayEnabled(this)) {
      return;
    }
    if (Looper.myLooper() != Looper.getMainLooper()) {
      getLockoutHandler()
          .post(
              () ->
                  showSettingsLockoutOverlay(
                      reasonToast, evacuateToHome, firstAttemptCooldownMs, isTrapPenalty));
      return;
    }
    try {
      long now = System.currentTimeMillis();
      boolean withinPostDismissEcho =
          mLastLockoutCompletedMillis >= mLastLockoutTriggerMillis
              && (now - mLastLockoutCompletedMillis < 450L);
      boolean withinActiveEcho =
          mLastLockoutCompletedMillis < mLastLockoutTriggerMillis
              && (now - mLastLockoutTriggerMillis < SAME_LOCKOUT_ECHO_WINDOW_MS);
      boolean isSameLockoutEcho =
          mIsLockoutOverlayShowing || withinPostDismissEcho || withinActiveEcho;

      int baseDelaySec = SelfControlManager.getBlockPageBaseDelaySeconds(this);
      if (!isSameLockoutEcho) {
        if (mLastLockoutCompletedMillis > 0L
            && (now - mLastLockoutCompletedMillis < CONSECUTIVE_LOCKOUT_WINDOW_MS)) {
          mConsecutiveSettingsLockouts = Math.min(mConsecutiveSettingsLockouts + 1, 6);
        } else {
          mConsecutiveSettingsLockouts = 1;
        }
        mLastLockoutWasTrapPenalty = isTrapPenalty;
        long calculatedMs =
            computeBlockPageLockoutDelayMs(
                baseDelaySec, mConsecutiveSettingsLockouts, isTrapPenalty);
        long effectiveCooldownMs = Math.max(calculatedMs, Math.max(1000L, firstAttemptCooldownMs));
        if (mConsecutiveSettingsLockouts >= 2 || isTrapPenalty) {
          mOverlayEvacuateToHome = true;
          if (!evacuateToHome) {
            performGlobalAction(GLOBAL_ACTION_HOME);
          }
        } else {
          mOverlayEvacuateToHome = evacuateToHome;
        }
        mOverlayUnlockAtMillis = now + effectiveCooldownMs;
      } else {
        if (evacuateToHome) {
          mOverlayEvacuateToHome = true;
        }
        if (isTrapPenalty && !mLastLockoutWasTrapPenalty) {
          mLastLockoutWasTrapPenalty = true;
          mOverlayEvacuateToHome = true;
          long trapMs =
              computeBlockPageLockoutDelayMs(
                  baseDelaySec, Math.max(1, mConsecutiveSettingsLockouts), true);
          mOverlayUnlockAtMillis = Math.max(mOverlayUnlockAtMillis, now + trapMs);
        }
      }
      mLockoutOverlayTriggeredBySettings = isSettingsPackage(mCurrentPackage);
      if (!mOverlayEvacuateToHome || mLockoutOverlayTriggeredBySettings) {
        mLockoutEvacuatePackage = "";
      }
      mLastLockoutTriggerMillis = now;

      if (mLockoutOverlayView == null) {
        mLockoutOverlayView = buildSettingsLockoutOverlayView();
      }

      if (mOverlayReasonView != null) {
        String cleanReason =
            !TextUtils.isEmpty(reasonToast)
                ? reasonToast
                : "This screen is restricted by CoreDPC policy.";
        mOverlayReasonView.setText(cleanReason);
      }

      if (mOverlayAttemptBadgeView != null) {
        if (mLastLockoutWasTrapPenalty) {
          mOverlayAttemptBadgeView.setVisibility(View.VISIBLE);
          mOverlayAttemptBadgeView.setText(
              "\uD83D\uDFE0 Trap Box Penalty — Attempt #"
                  + mConsecutiveSettingsLockouts
                  + " (Increasing mandatory wait)");
        } else if (mConsecutiveSettingsLockouts >= 2) {
          mOverlayAttemptBadgeView.setVisibility(View.VISIBLE);
          mOverlayAttemptBadgeView.setText(
              "Repeated attempt #"
                  + mConsecutiveSettingsLockouts
                  + " — Extended mandatory wait enforced");
        } else {
          mOverlayAttemptBadgeView.setVisibility(View.GONE);
        }
      }

      updateLockoutCountdownUi(Math.max(1000L, mOverlayUnlockAtMillis - now));

      if (!mIsLockoutOverlayShowing) {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
          WindowManager.LayoutParams lp =
              new WindowManager.LayoutParams(
                  WindowManager.LayoutParams.MATCH_PARENT,
                  WindowManager.LayoutParams.MATCH_PARENT,
                  WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                  WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                      | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                      | WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR
                      | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                  PixelFormat.TRANSLUCENT);
          lp.gravity = Gravity.CENTER;
          wm.addView(mLockoutOverlayView, lp);
          mIsLockoutOverlayShowing = true;
        }
      }

      Handler h = getLockoutHandler();
      h.removeCallbacks(mOverlayTickRunnable);
      h.postDelayed(mOverlayTickRunnable, 200L);
    } catch (Throwable t) {
      Log.w(TAG, "Failed showing settings lockout overlay", t);
      mLockoutOverlayView = null;
      mIsLockoutOverlayShowing = false;
    }
  }

  private void dismissSettingsLockoutOverlayImmediate() {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      getLockoutHandler().post(this::dismissSettingsLockoutOverlayImmediate);
      return;
    }
    try {
      getLockoutHandler().removeCallbacks(mOverlayTickRunnable);
      if (mIsLockoutOverlayShowing && mLockoutOverlayView != null) {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
          wm.removeViewImmediate(mLockoutOverlayView);
        }
      }
    } catch (Throwable ignored) {
    } finally {
      mIsLockoutOverlayShowing = false;
      mLockoutOverlayTriggeredBySettings = false;
      mLastLockoutWasTrapPenalty = false;
      mLockoutEvacuatePackage = "";
    }
  }

  private int dpToPx(int dp) {
    return (int)
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics());
  }

  private View buildSettingsLockoutOverlayView() {
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setGravity(Gravity.CENTER);
    root.setBackgroundColor(Color.parseColor("#F50B1120"));
    int padOuter = dpToPx(24);
    root.setPadding(padOuter, padOuter, padOuter, padOuter);
    // Consume 100% of touch events so taps cannot pass through to Settings
    root.setClickable(true);
    root.setFocusable(false);
    root.setOnTouchListener((v, event) -> true);

    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setGravity(Gravity.CENTER_HORIZONTAL);
    int padCard = dpToPx(24);
    card.setPadding(padCard, padCard, padCard, padCard);
    GradientDrawable cardBg = new GradientDrawable();
    cardBg.setColor(Color.parseColor("#1E293B"));
    cardBg.setCornerRadius(dpToPx(20));
    cardBg.setStroke(dpToPx(1), Color.parseColor("#334155"));
    card.setBackground(cardBg);

    TextView iconView = new TextView(this);
    iconView.setText("\uD83D\uDEE1\uFE0F");
    iconView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
    iconView.setGravity(Gravity.CENTER);
    card.addView(iconView);

    TextView titleView = new TextView(this);
    titleView.setText("Protected by CoreDPC Policy");
    titleView.setTextColor(Color.WHITE);
    titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
    titleView.setTypeface(Typeface.DEFAULT_BOLD);
    titleView.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams titleLp =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    titleLp.topMargin = dpToPx(12);
    card.addView(titleView, titleLp);

    mOverlayReasonView = new TextView(this);
    mOverlayReasonView.setTextColor(Color.parseColor("#CBD5E1"));
    mOverlayReasonView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
    mOverlayReasonView.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams reasonLp =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    reasonLp.topMargin = dpToPx(8);
    card.addView(mOverlayReasonView, reasonLp);

    mOverlayAttemptBadgeView = new TextView(this);
    mOverlayAttemptBadgeView.setTextColor(Color.parseColor("#FCA5A5"));
    mOverlayAttemptBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    mOverlayAttemptBadgeView.setTypeface(Typeface.DEFAULT_BOLD);
    mOverlayAttemptBadgeView.setGravity(Gravity.CENTER);
    GradientDrawable badgeBg = new GradientDrawable();
    badgeBg.setColor(Color.parseColor("#450A0A"));
    badgeBg.setCornerRadius(dpToPx(8));
    badgeBg.setStroke(dpToPx(1), Color.parseColor("#7F1D1D"));
    mOverlayAttemptBadgeView.setBackground(badgeBg);
    int padH = dpToPx(12);
    int padV = dpToPx(6);
    mOverlayAttemptBadgeView.setPadding(padH, padV, padH, padV);
    mOverlayAttemptBadgeView.setVisibility(View.GONE);
    LinearLayout.LayoutParams badgeLp =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    badgeLp.topMargin = dpToPx(12);
    card.addView(mOverlayAttemptBadgeView, badgeLp);

    mOverlayCountdownView = new TextView(this);
    mOverlayCountdownView.setTextColor(Color.parseColor("#38BDF8"));
    mOverlayCountdownView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
    mOverlayCountdownView.setTypeface(Typeface.DEFAULT_BOLD);
    mOverlayCountdownView.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams cdLp =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    cdLp.topMargin = dpToPx(16);
    card.addView(mOverlayCountdownView, cdLp);

    mOverlayHomeBtn = new Button(this);
    mOverlayHomeBtn.setText("Return to Home");
    mOverlayHomeBtn.setAllCaps(false);
    mOverlayHomeBtn.setTextColor(Color.WHITE);
    mOverlayHomeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
    GradientDrawable btnBg = new GradientDrawable();
    btnBg.setColor(Color.parseColor("#2563EB"));
    btnBg.setCornerRadius(dpToPx(12));
    mOverlayHomeBtn.setBackground(btnBg);
    mOverlayHomeBtn.setPadding(dpToPx(24), dpToPx(10), dpToPx(24), dpToPx(10));
    mOverlayHomeBtn.setOnClickListener(
        v -> {
          long now = System.currentTimeMillis();
          if (now < mOverlayUnlockAtMillis) {
            return;
          }
          performGlobalAction(GLOBAL_ACTION_BACK);
          performGlobalAction(GLOBAL_ACTION_HOME);
          if (!isSettingsWindowActiveUnderneath()) {
            mLastLockoutCompletedMillis = now;
            dismissSettingsLockoutOverlayImmediate();
          }
        });
    LinearLayout.LayoutParams btnLp =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    btnLp.topMargin = dpToPx(18);
    card.addView(mOverlayHomeBtn, btnLp);

    LinearLayout.LayoutParams cardLp =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    root.addView(card, cardLp);
    return root;
  }

  private void clickCancelButtonIfPresent(AccessibilityNodeInfo root) {
    if (root == null) {
      return;
    }
    try {
      // Standard Android AlertDialog negative ("Cancel" / "Keep on") button ID
      boolean clicked = false;
      List<AccessibilityNodeInfo> cancelBtns =
          root.findAccessibilityNodeInfosByViewId("android:id/button2");
      if (cancelBtns != null) {
        for (AccessibilityNodeInfo btn : cancelBtns) {
          if (btn != null) {
            if (btn.isClickable()) {
              btn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
              clicked = true;
            }
            btn.recycle();
          }
        }
      }
      if (clicked) {
        return;
      }
      // Fallback: look for button text "Cancel" or "Keep on" in case OEM altered button IDs
      List<AccessibilityNodeInfo> byText = root.findAccessibilityNodeInfosByText("Keep on");
      if (byText != null) {
        for (AccessibilityNodeInfo node : byText) {
          if (node != null) {
            if (node.isClickable()) {
              node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            node.recycle();
          }
        }
      }
      List<AccessibilityNodeInfo> byCancel = root.findAccessibilityNodeInfosByText("Cancel");
      if (byCancel != null) {
        for (AccessibilityNodeInfo node : byCancel) {
          if (node != null) {
            if (node.isClickable()) {
              node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            node.recycle();
          }
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Error inspecting accessibility window hierarchy", e);
    }
  }

  private boolean isDeleteOrTrashConfirmationDialog(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    StringBuilder sb = new StringBuilder(128);
    collectVisibleTextInTree(node, sb, 0);
    String lower = sb.toString().toLowerCase(Locale.ROOT);
    boolean hasDeleteWord =
        lower.contains("delete")
            || lower.contains("trash")
            || lower.contains("remove")
            || lower.contains("discard")
            || lower.contains("حذف")
            || lower.contains("إزالة")
            || lower.contains("مهملات");
    boolean hasConfirmButton =
        lower.contains("cancel")
            || lower.contains("confirm")
            || lower.contains("ok")
            || lower.contains("yes")
            || lower.contains("discard");
    return hasDeleteWord && hasConfirmButton && lower.length() < 350;
  }

  private boolean isGeminiUi(AccessibilityNodeInfo root, String pkg) {
    if ("com.google.android.apps.bard".equals(pkg)) {
      return true;
    }
    if ("com.google.android.googlequicksearchbox".equals(pkg)) {
      if (mCurrentActivity != null && mCurrentActivity.contains("robin")) {
        return true;
      }
      if (root != null) {
        List<AccessibilityNodeInfo> nodes =
            root.findAccessibilityNodeInfosByViewId(
                "com.google.android.googlequicksearchbox:id/assistant_robin_main_activity");
        if (nodes != null && !nodes.isEmpty()) {
          for (AccessibilityNodeInfo n : nodes) {
            n.recycle();
          }
          return true;
        }
        nodes =
            root.findAccessibilityNodeInfosByViewId(
                "com.google.android.googlequicksearchbox:id/assistant_robin_side_nav_host_content_container");
        if (nodes != null && !nodes.isEmpty()) {
          for (AccessibilityNodeInfo n : nodes) {
            n.recycle();
          }
          return true;
        }
      }
    }
    return false;
  }

  private boolean isTelegramPackage(String pkg) {
    if (TELEGRAM_PACKAGES.contains(pkg)) {
      return true;
    }
    String lower = pkg.toLowerCase(Locale.ROOT);
    return lower.contains("telegram")
        || lower.contains("challegram")
        || lower.contains("nekogram")
        || lower.contains("nicegram");
  }

  private boolean hasAnyViewId(AccessibilityNodeInfo root, String[] viewIds) {
    for (String id : viewIds) {
      List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
      if (nodes != null && !nodes.isEmpty()) {
        boolean anyVisible = false;
        for (AccessibilityNodeInfo n : nodes) {
          if (n != null) {
            if (!anyVisible && n.isVisibleToUser()) {
              anyVisible = true;
            }
            n.recycle();
          }
        }
        if (anyVisible) {
          return true;
        }
      }
    }
    return false;
  }

  private static class SettingsScreenInfo {
    final String visibleScreen;
    final boolean hasSwitch;
    final boolean isSearchScreen;
    final boolean hasInstalledA11yHeaderTitle;
    final String toolbarTitle;

    SettingsScreenInfo(
        String visibleScreen,
        boolean hasSwitch,
        boolean isSearchScreen,
        boolean hasInstalledA11yHeaderTitle,
        String toolbarTitle) {
      this.visibleScreen = visibleScreen;
      this.hasSwitch = hasSwitch;
      this.isSearchScreen = isSearchScreen;
      this.hasInstalledA11yHeaderTitle = hasInstalledA11yHeaderTitle;
      this.toolbarTitle = toolbarTitle != null ? toolbarTitle : "";
    }
  }

  private boolean isSettingsSearchEnvironment(String pkg, String currentActivity) {
    if (pkg != null
        && (pkg.contains("settings.intelligence")
            || "com.android.settings.intelligence".equals(pkg)
            || "com.google.android.settings.intelligence".equals(pkg)
            || "com.samsung.android.settings.intelligence".equals(pkg))) {
      return true;
    }
    if (currentActivity != null) {
      String lowerAct = currentActivity.toLowerCase(Locale.ROOT);
      if (lowerAct.contains("searchactivity")
          || lowerAct.contains("settingssearch")
          || lowerAct.contains("dynamicsearch")
          || lowerAct.contains("searchresults")
          || lowerAct.contains("intelligence")) {
        return true;
      }
    }
    return false;
  }

  static boolean isGenericSearchToolbarTitle(String toolbarTitleLower) {
    if (toolbarTitleLower == null) {
      return true;
    }
    String trimmed = toolbarTitleLower.trim();
    return trimmed.isEmpty()
        || "settings".equals(trimmed)
        || "search".equals(trimmed)
        || "search settings".equals(trimmed)
        || "find".equals(trimmed)
        || "find settings".equals(trimmed)
        || "البحث".equals(trimmed);
  }

  /**
   * Returns true only when the window represents an actual Settings Search screen rather than an
   * OEM sub-screen / two-pane screen embedding a search bar or a stale search activity name.
   */
  static boolean isTrueSettingsSearchScreen(
      boolean isSearchEnvPkgOrAct,
      boolean hasSearchWidget,
      boolean hasSwitch,
      boolean hasInstalledA11yTitle,
      String toolbarTitleLower) {
    if (hasSwitch || hasInstalledA11yTitle || !isGenericSearchToolbarTitle(toolbarTitleLower)) {
      return false;
    }
    return isSearchEnvPkgOrAct || hasSearchWidget;
  }

  private SettingsScreenInfo mLastCachedSettingsInfo = null;
  private String mLastCachedSettingsInfoPkg = "";
  private long mLastCachedSettingsInfoMs = 0L;
  private int mLastCachedSettingsInfoWindowId = -1;
  private int mLastCachedSettingsInfoRootIdentity = 0;
  private boolean mLastCachedSettingsInfoMutated = false;

  private SettingsScreenInfo collectSettingsScreenInfo(
      AccessibilityNodeInfo root, String pkg, boolean canMutateActivityState) {
    long now = System.currentTimeMillis();
    int rootWindowId = root != null ? root.getWindowId() : -1;
    int rootIdentity = System.identityHashCode(root);
    if (root != null
        && mLastCachedSettingsInfo != null
        && TextUtils.equals(pkg, mLastCachedSettingsInfoPkg)
        && rootWindowId == mLastCachedSettingsInfoWindowId
        && rootIdentity == mLastCachedSettingsInfoRootIdentity
        && (!canMutateActivityState || mLastCachedSettingsInfoMutated)
        && (now - mLastCachedSettingsInfoMs) >= 0L
        && (now - mLastCachedSettingsInfoMs) <= 10L) {
      return mLastCachedSettingsInfo;
    }
    StringBuilder sb = new StringBuilder(512);
    boolean[] hasSwitch = new boolean[1];
    boolean[] hasSearchWidget = new boolean[1];
    boolean[] hasInstalledA11yTitle = new boolean[1];
    String[] toolbarTitle = new String[1];
    int screenH = getResources().getDisplayMetrics().heightPixels;
    int topHeaderCutoffY = Math.max(550, Math.round(screenH * 0.42f));
    collectSettingsTree(
        root,
        sb,
        hasSwitch,
        hasSearchWidget,
        hasInstalledA11yTitle,
        toolbarTitle,
        false,
        0,
        topHeaderCutoffY);
    String sbLower = sb.toString().toLowerCase(Locale.ROOT);
    String titleLower =
        toolbarTitle[0] != null ? toolbarTitle[0].toLowerCase(Locale.ROOT).trim() : "";
    boolean isEnvSearch = isSettingsSearchEnvironment(pkg, mCurrentActivity);
    boolean hasAppInfoActionMarkers =
        sbLower.contains("force stop")
            || sbLower.contains("open by default")
            || sbLower.contains("clear cache")
            || sbLower.contains("clear storage")
            || sbLower.contains("clear data");
    boolean hasProtectedSettingsTarget =
        containsProtectedSettingsTarget(titleLower, sbLower);
    boolean trueSearch =
        !hasAppInfoActionMarkers
            && !hasProtectedSettingsTarget
            && isTrueSettingsSearchScreen(
                isEnvSearch,
                hasSearchWidget[0],
                hasSwitch[0],
                hasInstalledA11yTitle[0],
                titleLower);
    if (canMutateActivityState
        && !trueSearch
        && isEnvSearch
        && (pkg == null || !pkg.contains("settings.intelligence"))) {
      // Clear stale Settings search activity left over after fragment navigation.
      mCurrentActivity = "";
    }
    SettingsScreenInfo info =
        new SettingsScreenInfo(
            sbLower,
            hasSwitch[0],
            trueSearch,
            hasInstalledA11yTitle[0],
            titleLower);
    mLastCachedSettingsInfo = info;
    mLastCachedSettingsInfoPkg = pkg != null ? pkg : "";
    mLastCachedSettingsInfoMs = now;
    mLastCachedSettingsInfoWindowId = rootWindowId;
    mLastCachedSettingsInfoRootIdentity = rootIdentity;
    mLastCachedSettingsInfoMutated = canMutateActivityState;
    return info;
  }

  private static boolean containsProtectedSettingsTarget(
      String toolbarTitleLower, String visibleScreenLower) {
    String[] titleTargets = {
      "app info",
      "accessibility",
      "private dns",
      "factory data reset",
      "reset options",
      "developer options",
      "device admin",
      "special app access"
    };
    for (String target : titleTargets) {
      if (toolbarTitleLower.contains(target)) {
        return true;
      }
    }
    String[] actionMarkers = {
      "private dns provider hostname",
      "revoke usb debugging",
      "erase all data",
      "deactivate this device admin",
      "use coredpc"
    };
    for (String marker : actionMarkers) {
      if (visibleScreenLower.contains(marker)) {
        return true;
      }
    }
    return false;
  }

  private void collectSettingsTree(
      AccessibilityNodeInfo node,
      StringBuilder sb,
      boolean[] hasSwitch,
      boolean[] isSearch,
      boolean[] hasInstalledA11yTitle,
      String[] toolbarTitle,
      boolean inToolbar,
      int depth,
      int topHeaderCutoffY) {
    if (node == null || depth > 25) {
      return;
    }
    CharSequence text = node.getText();
    if (!TextUtils.isEmpty(text)) {
      sb.append(text).append(' ');
    }
    CharSequence desc = node.getContentDescription();
    if (!TextUtils.isEmpty(desc)) {
      sb.append(desc).append(' ');
    }
    CharSequence cls = node.getClassName();
    String clsStr = cls != null ? cls.toString() : "";
    CharSequence vid = node.getViewIdResourceName();
    String vidStr = vid != null ? vid.toString().toLowerCase(Locale.ROOT) : "";

    Rect nodeBounds = new Rect();
    node.getBoundsInScreen(nodeBounds);
    boolean inTopHeaderRegion = nodeBounds.top >= 0 && nodeBounds.top < topHeaderCutoffY;

    boolean isToolbar = inToolbar
        || (inTopHeaderRegion
            && !isScrollableListContainer(node)
            && !vidStr.contains("recycler")
            && !vidStr.contains("list")
            && (vidStr.contains("action_bar")
                || vidStr.contains("toolbar")
                || vidStr.contains("app_bar")
                || vidStr.contains("collapsing")
                || vidStr.contains("sub_action_bar")
                || clsStr.contains("Toolbar")
                || clsStr.contains("ActionBar")
                || clsStr.contains("AppBarLayout")));

    if (isToolbar) {
      boolean inHeaderOrToolbar = inTopHeaderRegion || inToolbar;
      String t = text != null ? text.toString().toLowerCase(Locale.ROOT).trim() : "";
      String d = desc != null ? desc.toString().toLowerCase(Locale.ROOT).trim() : "";
      boolean isInstalledTitleNode =
          inHeaderOrToolbar
              && (t.equals("installed apps")
                  || t.equals("downloaded apps")
                  || t.equals("installed services")
                  || t.equals("downloaded services")
                  || t.equals("more downloaded services")
                  || t.equals("التطبيقات المثبتة")
                  || t.equals("الخدمات التي تم تنزيلها")
                  || t.equals("applications installées")
                  || t.equals("installierte apps")
                  || t.equals("aplicaciones instaladas")
                  || t.equals("yüklü uygulamalar")
                  || t.equals("설치된 앱")
                  || d.equals("installed apps")
                  || d.equals("downloaded apps")
                  || d.equals("installed services")
                  || d.equals("التطبيقات المثبتة")
                  || d.startsWith("installed apps,")
                  || d.startsWith("installed apps "));
      if (isInstalledTitleNode) {
        hasInstalledA11yTitle[0] = true;
        toolbarTitle[0] = !t.isEmpty() ? t : "installed apps";
      } else if ((t.equals("accessibility") || d.equals("accessibility"))
          && !hasInstalledA11yTitle[0]) {
        toolbarTitle[0] = "accessibility";
      } else if (!hasInstalledA11yTitle[0] && !"accessibility".equals(toolbarTitle[0])) {
        if (toolbarTitle[0] == null
            && inHeaderOrToolbar
            && (clsStr.endsWith("TextView")
                || clsStr.contains("CollapsingToolbar")
                || vidStr.contains("collapsing")
                || vidStr.contains("action_bar")
                || vidStr.contains("toolbar"))) {
          String cand = !t.isEmpty() ? t : d;
          if (!cand.isEmpty()
              && !cand.equals("navigate up")
              && !cand.equals("back")
              && !cand.equals("search")
              && !cand.equals("search settings")
              && !cand.equals("more options")) {
            toolbarTitle[0] = cand;
          }
        }
      }
    }
    if (!isSearch[0]) {
      if (vidStr.contains("search_src_text")
          || vidStr.contains("search_edit_text")
          || vidStr.contains("open_search_view_edit_text")
          || vidStr.contains("search_plate")
          || (node.isEditable()
              && (vidStr.contains("search")
                  || clsStr.contains("SearchView")
                  || (node.getHintText() != null
                      && node.getHintText().toString().toLowerCase(Locale.ROOT).contains("search"))))) {
        isSearch[0] = true;
      }
    }
    if (!hasSwitch[0]) {
      if (node.isCheckable()) {
        hasSwitch[0] = true;
      }
      if (cls != null) {
        if (clsStr.contains("Switch")
            || clsStr.equals("android.widget.CompoundButton")
            || clsStr.endsWith(".SeslSwitchBar")
            || clsStr.endsWith(".MainSwitchBar")
            || clsStr.contains("SecMainSwitchBar")
            || clsStr.contains("SettingsMainSwitchBar")) {
          hasSwitch[0] = true;
        }
      }
      if (!hasSwitch[0]) {
        if (vidStr.contains("switch") || vidStr.contains("toggle") || vidStr.contains("check")) {
          hasSwitch[0] = true;
        }
      }
    }
    boolean isList = isScrollableListContainer(node);
    boolean nextInToolbar = isToolbar && !isList;
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        try {
          collectSettingsTree(
              child,
              sb,
              hasSwitch,
              isSearch,
              hasInstalledA11yTitle,
              toolbarTitle,
              nextInToolbar,
              depth + 1,
              topHeaderCutoffY);
        } finally {
          child.recycle();
        }
      }
    }
  }

  private void collectVisibleTextInTree(AccessibilityNodeInfo node, StringBuilder sb, int depth) {
    collectVisibleTextInTree(node, sb, depth, new int[] {0}, 25, 600);
  }

  private void collectVisibleTextInTree(
      AccessibilityNodeInfo node,
      StringBuilder sb,
      int depth,
      int[] visited,
      int maxDepth,
      int maxVisited) {
    if (node == null || depth > maxDepth || visited[0] >= maxVisited) {
      return;
    }
    visited[0]++;
    CharSequence text = node.getText();
    if (!TextUtils.isEmpty(text)) {
      sb.append(text).append(' ');
    }
    CharSequence desc = node.getContentDescription();
    if (!TextUtils.isEmpty(desc)) {
      sb.append(desc).append(' ');
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      if (visited[0] >= maxVisited) {
        break;
      }
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        collectVisibleTextInTree(child, sb, depth + 1, visited, maxDepth, maxVisited);
        child.recycle();
      }
    }
  }

  private void runTrailingActiveWindowScan(boolean settingsOnly) {
    try {
      AccessibilityNodeInfo root = getRootInActiveWindow();
      if (root == null) {
        return;
      }
      try {
        String pkg =
            root.getPackageName() != null
                ? root.getPackageName().toString()
                : mCurrentPackage;
        if (TextUtils.isEmpty(pkg) || getPackageName().equals(pkg)) {
          return;
        }
        boolean isTransientOrPassiveSystemUi =
            isTransientSystemOverlay(pkg, "")
                || ("com.android.systemui".equals(pkg)
                    && !hasNotificationShadeOrKeyguardNode(root, 0));
        if (isTransientOrPassiveSystemUi) {
          return;
        }
        if (!TextUtils.equals(mCurrentPackage, pkg)) {
          transitionForegroundPackage(pkg, "", false);
        }
        if (isSettingsPackage(pkg) || "android".equals(pkg)) {
          inspectWindowRoot(root, pkg, true);
        } else if (!settingsOnly) {
          int tier =
              SelfControlManager.getEffectiveAppTier(SelfControlAccessibilityService.this, pkg);
          if (tier == SelfControlManager.APP_TIER_FULL_SCAN
              || isBrowserPackage(pkg)
              || !getActiveCustomRulesForPackage(pkg).isEmpty()) {
            inspectWindowRoot(root, pkg, true);
          }
        }
      } finally {
        try {
          root.recycle();
        } catch (Exception ignored) {
        }
      }
    } catch (Throwable ignored) {
    }
  }

  private final Runnable mTrailingSettingsScanRunnable =
      new Runnable() {
        @Override
        public void run() {
          runTrailingActiveWindowScan(true);
        }
      };

  private final Runnable mTrailingSettingsBurstScanRunnable =
      new Runnable() {
        @Override
        public void run() {
          mHasPendingSettingsBurstScan = false;
          runTrailingActiveWindowScan(false);
        }
      };

  private void scheduleTrailingSettingsScan() {
    Handler h = getLockoutHandler();
    // Non-starving fast burst tick: never push back the 20ms verification check during transitions.
    if (!mHasPendingSettingsBurstScan) {
      mHasPendingSettingsBurstScan = true;
      h.postDelayed(mTrailingSettingsBurstScanRunnable, 20L);
    }
    h.removeCallbacks(mTrailingSettingsScanRunnable);
    h.postDelayed(mTrailingSettingsScanRunnable, 110L);
    h.postDelayed(mTrailingSettingsScanRunnable, 280L);
  }

  private final Runnable mTrailingContentScanRunnable =
      new Runnable() {
        @Override
        public void run() {
          runTrailingActiveWindowScan(false);
        }
      };

  private final Runnable mTrailingShieldSyncRunnable =
      new Runnable() {
        @Override
        public void run() {
          mHasPendingTrailingShieldSync = false;
          long lastScrollMs =
              isSettingsPackage(mCurrentPackage)
                  ? mLastSettingsScrollMillis
                  : mLastNonSettingsScrollMillis;
          boolean fullSync =
              shouldRunFullSyncOnContentUpdate(
                  System.currentTimeMillis(), lastScrollMs, ACTIVE_SCROLL_SHIELD_WINDOW_MS);
          syncActiveShieldsImmediate(!fullSync);
        }
      };

  private final Runnable mLoadingBurstScanRunnable =
      new Runnable() {
        @Override
        public void run() {
          mHasPendingLoadingBurstScan = false;
          mTrailingContentScanRunnable.run();
        }
      };

  private final Runnable mScrollSettleShieldSyncRunnable =
      new Runnable() {
        @Override
        public void run() {
          syncActiveShieldsImmediate(false);
        }
      };

  private void syncActiveShieldsImmediate() {
    syncActiveShieldsImmediate(true);
  }

  private void syncActiveShieldsImmediate(boolean lightweightScrollSync) {
    try {
      AccessibilityNodeInfo root = getRootInActiveWindow();
      if (root == null) {
        return;
      }
      try {
        String pkg =
            root.getPackageName() != null ? root.getPackageName().toString() : mCurrentPackage;
        if (!TextUtils.isEmpty(pkg) && !getPackageName().equals(pkg)) {
          boolean isTransientOrPassiveSystemUi =
              isTransientSystemOverlay(pkg, "")
                  || ("com.android.systemui".equals(pkg)
                      && !hasNotificationShadeOrKeyguardNode(root, 0));
          if (isTransientOrPassiveSystemUi) {
            return;
          }
          mCurrentPackage = pkg;
          if (hasActiveShieldRulesForPackage(pkg)) {
            evaluateCustomElementRulesOnWindow(root, pkg, lightweightScrollSync);
          }
        }
      } finally {
        try {
          root.recycle();
        } catch (Exception ignored) {
        }
      }
    } catch (Throwable ignored) {
    }
  }

  static boolean isAppsListOrOverviewToolbarTitle(String toolbarTitleLower) {
    if (toolbarTitleLower == null || toolbarTitleLower.isEmpty()) {
      return false;
    }
    String t = toolbarTitleLower.trim().toLowerCase(Locale.ROOT);
    return t.equals("settings")
        || t.equals("accessibility")
        || t.equals("apps")
        || t.equals("all apps")
        || t.equals("your apps")
        || t.equals("manage apps")
        || t.equals("app management")
        || t.equals("installed apps")
        || t.equals("default apps")
        || t.equals("choose default apps")
        || t.equals("special access")
        || t.equals("special app access")
        || t.equals("permissions")
        || t.equals("permission manager")
        || t.equals("notifications")
        || t.equals("battery")
        || t.equals("storage")
        || t.equals("search");
  }

  static boolean isEffectiveAppOverviewScreen(
      String toolbarTitleLower,
      String visibleScreenLower,
      boolean baseIsAppsListOverview) {
    if (!baseIsAppsListOverview) {
      return false;
    }
    String t = toolbarTitleLower != null ? toolbarTitleLower.trim().toLowerCase(Locale.ROOT) : "";
    if ("storage".equals(t)
        || "storage & cache".equals(t)
        || "storage usage".equals(t)
        || "battery".equals(t)
        || "battery usage".equals(t)
        || "app battery usage".equals(t)
        || "permissions".equals(t)
        || "notifications".equals(t)) {
      return false;
    }
    String v = visibleScreenLower != null ? visibleScreenLower : "";
    if (v.contains("force stop")
        || v.contains("clear cache")
        || v.contains("clear data")
        || v.contains("clear storage")
        || v.contains("open by default")
        || v.contains("app details in store")
        || (v.contains("permissions") && v.contains("storage") && v.contains("battery"))) {
      return false;
    }
    return true;
  }

  static boolean isAppBatterySubscreenContent(
      String visibleScreenLower, boolean isOverviewScreen, boolean isAppInfoScreen) {
    if (isOverviewScreen || visibleScreenLower == null) {
      return false;
    }
    if (!visibleScreenLower.contains("battery") && !visibleScreenLower.contains("power")) {
      return false;
    }
    boolean hasBatteryModes =
        (visibleScreenLower.contains("unrestricted")
                && (visibleScreenLower.contains("optimized")
                    || visibleScreenLower.contains("optimised")))
            || (visibleScreenLower.contains("restricted")
                && (visibleScreenLower.contains("optimized")
                    || visibleScreenLower.contains("optimised")))
            || visibleScreenLower.contains("optimize battery")
            || visibleScreenLower.contains("optimise battery")
            || visibleScreenLower.contains("allow background")
            || visibleScreenLower.contains("allow auto launch")
            || visibleScreenLower.contains("no restrictions")
            || visibleScreenLower.contains("restrict background")
            || visibleScreenLower.contains("background usage")
            || visibleScreenLower.contains("put app to sleep")
            || visibleScreenLower.contains("auto-launch")
            || visibleScreenLower.contains("autostart");
    if (!hasBatteryModes) {
      return false;
    }
    // Samsung One UI pins "Force stop" & "Uninstall" at the bottom of Battery subscreen too,
    // which triggers isAppInfoScreen=true. Only suppress when main App Info sections appear.
    if (isAppInfoScreen
        && (visibleScreenLower.contains("permissions") || visibleScreenLower.contains("mobile data"))) {
      return false;
    }
    return true;
  }

  static boolean isAppInfoActivityName(String activityName) {
    if (activityName == null || activityName.isEmpty()) {
      return false;
    }
    return activityName.contains("InstalledAppDetails")
        || activityName.contains("AppInfoDashboard")
        || activityName.contains("InstalledAppDetailsTop")
        || activityName.contains("SecAppInfo")
        || activityName.contains("AppInfoActivity")
        || activityName.contains("ApplicationsDetailsActivity");
  }

  static boolean isAppInfoScreenContent(
      String activityName,
      String toolbarTitleLower,
      String visibleScreenLower,
      boolean isOverviewScreen) {
    if (isOverviewScreen) {
      return false;
    }
    if (isAppInfoActivityName(activityName)) {
      return true;
    }
    String t = toolbarTitleLower != null ? toolbarTitleLower.trim().toLowerCase(Locale.ROOT) : "";
    String v = visibleScreenLower != null ? visibleScreenLower : "";
    if (v.contains("force stop")
        || v.contains("open by default")
        || v.contains("app details in store")) {
      return true;
    }
    boolean hasAppInfoHdr =
        t.equals("app info")
            || t.equals("app details")
            || v.contains("app info")
            || v.contains("app details");
    boolean hasAppInfoSection =
        v.contains("uninstall")
            || v.contains("disable")
            || v.contains("permissions")
            || v.contains("storage")
            || v.contains("battery")
            || v.contains("notifications");
    if (hasAppInfoHdr && hasAppInfoSection) {
      return true;
    }
    return v.contains("permissions")
        && v.contains("notifications")
        && v.contains("storage")
        && v.contains("battery");
  }

  /**
   * Returns true only when an explicit overview/hub toolbar title indicates the user returned to
   * Settings home, Apps list, Accessibility overview, Special access, or Search. App Info
   * sub-screens (e.g. Mobile data, Notifications, Permissions) and empty collapsing toolbars do NOT
   * clear the active target package.
   */
  static boolean shouldClearProtectedAppInfoForToolbarTitle(String toolbarTitleLower) {
    if (toolbarTitleLower == null) {
      return false;
    }
    String t = toolbarTitleLower.trim().toLowerCase(Locale.ROOT);
    if (t.isEmpty()
        || "notifications".equals(t)
        || "permissions".equals(t)
        || "battery".equals(t)
        || "storage".equals(t)) {
      return false;
    }
    return isAppsListOrOverviewToolbarTitle(t)
        || "search settings".equals(t)
        || "installed services".equals(t)
        || "downloaded services".equals(t)
        || "downloaded apps".equals(t);
  }

  static boolean isAppStorageSubscreenContent(
      String toolbarTitleLower, String visibleScreenLower, boolean isOverviewScreen) {
    if (isOverviewScreen) {
      return false;
    }
    String t = toolbarTitleLower != null ? toolbarTitleLower.trim().toLowerCase(Locale.ROOT) : "";
    String v = visibleScreenLower != null ? visibleScreenLower : "";
    boolean hasStorageActions =
        v.contains("clear data") || v.contains("clear storage") || v.contains("clear cache");
    boolean hasStorageContext =
        t.equals("storage")
            || t.equals("storage & cache")
            || t.equals("storage usage")
            || v.contains("user data")
            || v.contains("total")
            || v.contains("cache");
    return hasStorageActions && hasStorageContext;
  }

  static boolean isClearDataConfirmationDialog(String visibleScreenLower) {
    if (visibleScreenLower == null || visibleScreenLower.isEmpty()) {
      return false;
    }
    return (visibleScreenLower.contains("delete app data")
            || visibleScreenLower.contains("clear all data")
            || visibleScreenLower.contains("all of this app's data"))
        && (visibleScreenLower.contains("delete")
            || visibleScreenLower.contains("ok")
            || visibleScreenLower.contains("clear"));
  }

  static boolean shouldShieldAppPageControl(
      String primaryLower,
      boolean isSelf,
      boolean lockAppInfo,
      boolean lockUninstall,
      boolean lockPerms) {
    return shouldShieldAppPageControl(
        primaryLower, isSelf, lockAppInfo, lockUninstall, lockPerms, false);
  }

  static boolean shouldShieldAppPageControl(
      String primaryLower,
      boolean isSelf,
      boolean lockAppInfo,
      boolean lockUninstall,
      boolean lockPerms,
      boolean skipOsUserControlledButtons) {
    if (primaryLower == null) {
      return false;
    }
    String p = WHITESPACE_RUN.matcher(primaryLower).replaceAll(" ").trim().toLowerCase(Locale.ROOT);
    if (p.isEmpty()) {
      return false;
    }
    if ((isSelf || lockUninstall) && p.contains("uninstall")) {
      return true;
    }
    if (isSelf || lockAppInfo) {
      if (!skipOsUserControlledButtons
          && (p.contains("force stop")
              || p.equals("disable")
              || p.startsWith("disable ")
              || p.contains("deactivate")
              || p.equals("turn off")
              || p.startsWith("turn off "))) {
        return true;
      }
      if (p.equals("storage")
          || p.startsWith("storage ")
          || p.contains("storage usage")
          || p.contains("storage & cache")
          || p.contains("battery")
          || p.contains("autostart")
          || p.contains("auto-start")
          || p.contains("auto launch")
          || p.contains("clear data")
          || p.contains("clear storage")
          || p.contains("clear user data")
          || p.contains("clear cache")
          || p.contains("manage space")
          || p.contains("manage storage")
          || p.contains("unrestricted")
          || p.equals("no restrictions")
          || p.equals("optimized")
          || p.equals("optimised")
          || p.equals("restricted")
          || p.contains("restrict background")
          || p.contains("allow background")
          || p.contains("allow auto launch")) {
        return true;
      }
    }
    if (isSelf || lockPerms) {
      if (p.contains("pause app activity")
          || p.contains("remove permissions")
          || p.contains("put app to sleep")
          || p.contains("manage app if unused")
          || p.contains("manage permissions if unused")
          || p.contains("appear on top")
          || p.contains("display over other apps")
          || p.contains("change system settings")
          || p.contains("modify system settings")) {
        return true;
      }
    }
    return false;
  }

  static int computeScrollStepPx(int scrollDeltaY, int scrollDeltaX, int scrollY, int prevScrollY) {
    int absY = Math.abs(scrollDeltaY);
    int absX = Math.abs(scrollDeltaX);
    if (absY > 0 || absX > 0) {
      return Math.max(absY, absX);
    }
    if (prevScrollY >= 0 && scrollY >= 0) {
      return Math.abs(scrollY - prevScrollY);
    }
    return -1;
  }

  static int computeDynamicScrollLeadDp(
      int baseLeadDp, int stepPx, int fastThresholdPx, int maxLeadDp) {
    if (stepPx <= 0 || fastThresholdPx <= 0) {
      return baseLeadDp;
    }
    if (stepPx < fastThresholdPx) {
      return baseLeadDp;
    }
    int extraDp = (stepPx - fastThresholdPx) / 4;
    return Math.min(maxLeadDp, baseLeadDp + Math.max(0, extraDp));
  }

  static int detectScrollElementDirection(
      int scrollDeltaY, int scrollY, int prevScrollY, int nodeCenterY, int prevNodeCenterY) {
    if (scrollDeltaY > 0) {
      return -1;
    }
    if (scrollDeltaY < 0) {
      return 1;
    }
    if (prevScrollY >= 0 && scrollY >= 0 && scrollY != prevScrollY) {
      return scrollY > prevScrollY ? -1 : 1;
    }
    if (prevNodeCenterY >= 0 && nodeCenterY >= 0 && Math.abs(nodeCenterY - prevNodeCenterY) >= 4) {
      return nodeCenterY < prevNodeCenterY ? -1 : 1;
    }
    return 0;
  }

  static boolean shouldRunFullSyncOnContentUpdate(
      long nowMs, long lastNonSettingsScrollMs, long activeScrollWindowMs) {
    return lastNonSettingsScrollMs <= 0L
        || nowMs < lastNonSettingsScrollMs
        || (nowMs - lastNonSettingsScrollMs) >= activeScrollWindowMs;
  }

  static long computeShieldSyncMinIntervalMs(boolean fullSyncOnLoad, boolean hasCachedNodes) {
    if (fullSyncOnLoad) {
      return 28L;
    }
    return hasCachedNodes ? 28L : 140L;
  }

  static long computeShieldSyncDelayMs(boolean fullSyncOnLoad, boolean hasCachedNodes) {
    if (fullSyncOnLoad) {
      return 30L;
    }
    return hasCachedNodes ? 30L : 150L;
  }

  private void syncActiveShieldsAtFrameRate(String eventPkg, long nowMs) {
    boolean hasCachedNodes = !mCachedShieldNodes.isEmpty();
    long lastScrollMs =
        isSettingsPackage(eventPkg) ? mLastSettingsScrollMillis : mLastNonSettingsScrollMillis;
    boolean fullSyncOnLoad =
        shouldRunFullSyncOnContentUpdate(nowMs, lastScrollMs, ACTIVE_SCROLL_SHIELD_WINDOW_MS);
    long minInterval = computeShieldSyncMinIntervalMs(fullSyncOnLoad, hasCachedNodes);
    long delayMs = computeShieldSyncDelayMs(fullSyncOnLoad, hasCachedNodes);
    if (nowMs - mLastShieldSyncMillis >= minInterval) {
      mLastShieldSyncMillis = nowMs;
      syncActiveShieldsImmediate(!fullSyncOnLoad);
    } else if (!mHasPendingTrailingShieldSync) {
      mHasPendingTrailingShieldSync = true;
      getLockoutHandler().postDelayed(mTrailingShieldSyncRunnable, delayMs);
    }
  }

  private void scheduleScrollShieldSettleSyncs(String pkg) {
    Handler h = getLockoutHandler();
    h.removeCallbacks(mScrollSettleShieldSyncRunnable);
    if (!hasActiveShieldRulesForPackage(pkg)) {
      return;
    }
    h.postDelayed(mScrollSettleShieldSyncRunnable, 60L);
    h.postDelayed(mScrollSettleShieldSyncRunnable, 160L);
    h.postDelayed(mScrollSettleShieldSyncRunnable, 415L);
  }

  private final Runnable mContentBurstScanRunnable =
      new Runnable() {
        @Override
        public void run() {
          mHasPendingContentBurstScan = false;
          mTrailingContentScanRunnable.run();
        }
      };

  private void scheduleTrailingContentScan(String pkg) {
    Handler h = getLockoutHandler();
    if (!mHasPendingLoadingBurstScan && hasActiveShieldRulesForPackage(pkg)) {
      mHasPendingLoadingBurstScan = true;
      h.postDelayed(mLoadingBurstScanRunnable, 45L);
    }
    if (!mHasPendingContentBurstScan) {
      mHasPendingContentBurstScan = true;
      h.postDelayed(mContentBurstScanRunnable, 90L);
    }
    h.removeCallbacks(mTrailingContentScanRunnable);
    h.postDelayed(mTrailingContentScanRunnable, 180L);
    h.postDelayed(mTrailingContentScanRunnable, 420L);
  }

  private boolean isInputMethodWindowVisible() {
    try {
      List<AccessibilityWindowInfo> windows = getWindows();
      if (windows != null) {
        for (int i = 0; i < windows.size(); i++) {
          AccessibilityWindowInfo win = windows.get(i);
          if (win != null && win.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
            return true;
          }
        }
      }
    } catch (Exception ignored) {
    }
    return false;
  }

  /**
   * Returns {@code true} when the user is actively viewing an exclusive "Recent searches" /
   * "Search history" deletion screen (e.g. tapping 'X' to clear search history).
   * Note: Actively focused search input boxes are already exempt individually from passive
   * keyword scans by findCompiledMatchInTreeInternal so typing never causes screen ejections.
   */
  private boolean isActivelyInSearchEntryOrRecentSearches(AccessibilityNodeInfo root) {
    if (root == null) {
      return false;
    }
    boolean[] flags = new boolean[4]; // [0]=unused, [1]=unused, [2]=isSearchBox, [3]=recentHdr
    int[] budget = new int[] {700};
    scanSearchEntryState(root, 0, false, flags, budget);
    return flags[2] && flags[3];
  }

  private void scanSearchEntryState(
      AccessibilityNodeInfo node,
      int depth,
      boolean inWebView,
      boolean[] flags,
      int[] budget) {
    if (node == null || depth > 48 || budget[0] <= 0 || (flags[2] && flags[3])) {
      return;
    }
    budget[0]--;

    boolean currentInWebView = inWebView;
    String chromeRole = null;
    Bundle extras = node.getExtras();
    if (extras != null) {
      CharSequence roleCs = extras.getCharSequence("AccessibilityNodeInfo.chromeRole");
      if (roleCs != null) {
        chromeRole = roleCs.toString().toLowerCase(Locale.ROOT);
        currentInWebView = true;
      }
    }
    if (!currentInWebView) {
      CharSequence cls = node.getClassName();
      if (cls != null) {
        String cStr = cls.toString();
        if (cStr.contains("WebView")
            || cStr.contains("ContentView")
            || cStr.contains("GeckoView")) {
          currentInWebView = true;
        }
      }
    }

    if (!flags[2]) {
      boolean isSearchBox =
          (chromeRole != null && (chromeRole.equals("searchbox") || chromeRole.contains("search")))
              || isSearchIdentifierOrHint(node);
      if (isSearchBox) {
        flags[2] = true;
      }
    }

    if (!flags[3]) {
      CharSequence t = node.getText();
      CharSequence d = node.getContentDescription();
      String s =
          (!TextUtils.isEmpty(t) ? t.toString() : (!TextUtils.isEmpty(d) ? d.toString() : ""))
              .trim()
              .toLowerCase(Locale.ROOT);
      if (!s.isEmpty() && s.length() <= 40) {
        if (s.equals("recent searches")
            || s.equals("search history")
            || s.equals("clear recent searches")
            || s.equals("clear search history")
            || s.startsWith("recent searches")
            || s.startsWith("search history")
            || s.equals("عمليات البحث الأخيرة")
            || s.equals("سجل البحث")) {
          flags[3] = true;
        }
      }
    }

    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      if (budget[0] <= 0 || (flags[2] && flags[3])) {
        break;
      }
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        scanSearchEntryState(child, depth + 1, currentInWebView, flags, budget);
        child.recycle();
      }
    }
  }

  private static boolean isSearchIdentifierOrHint(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    String id = node.getViewIdResourceName();
    if (id != null) {
      String lower = id.toLowerCase(Locale.ROOT);
      if (lower.contains("search") || lower.contains("query") || lower.contains("find")) {
        return true;
      }
    }
    CharSequence hint = node.getHintText();
    if (hint != null) {
      String hStr = hint.toString().toLowerCase(Locale.ROOT);
      if (hStr.contains("search") || hStr.contains("بحث")) {
        return true;
      }
    }
    return false;
  }

  private static boolean isNodeScannable(AccessibilityNodeInfo node, boolean inWebView) {
    if (node == null) {
      return false;
    }
    if (inWebView || node.isVisibleToUser()) {
      return true;
    }
    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    // If explicit screen bounds exist, ensure they are not scrolled completely off-screen
    if (bounds.width() > 0 && bounds.height() > 0) {
      return bounds.bottom > 0 && bounds.right > 0 && bounds.top < 3500 && bounds.left < 2500;
    }
    // Fallback for custom virtual view hierarchies (Litho ComponentHost in Facebook/Instagram, React Native, Compose):
    // If sub-node bounds are [0,0][0,0], allow scanning if the node carries text or content description.
    return !TextUtils.isEmpty(node.getText()) || !TextUtils.isEmpty(node.getContentDescription());
  }

  private static final int SEARCH_FOCUS_NONE = 0;
  private static final int SEARCH_FOCUS_WEB_OR_APP = 1;
  private static final int SEARCH_FOCUS_BROWSER_URL_BAR = 2;

  private static final class SearchScanContext {
    final boolean isSearchResults;
    final boolean isSearchEntry;
    final boolean isBrowserUrlBarFocused;
    final boolean isDedicatedSearchEntryUrl;

    SearchScanContext(
        boolean isSearchResults,
        boolean isSearchEntry,
        boolean isBrowserUrlBarFocused,
        boolean isDedicatedSearchEntryUrl) {
      this.isSearchResults = isSearchResults;
      this.isSearchEntry = isSearchEntry;
      this.isBrowserUrlBarFocused = isBrowserUrlBarFocused;
      this.isDedicatedSearchEntryUrl = isDedicatedSearchEntryUrl;
    }

    static final SearchScanContext EMPTY =
        new SearchScanContext(false, false, false, false);
  }

  private boolean isSearchResultsWindow(AccessibilityNodeInfo root, String pkg) {
    if (root == null) {
      return false;
    }
    if (isBrowserPackage(pkg) && hasUnfocusedSearchResultsUrlBar(root, pkg)) {
      return true;
    }
    int[] budget = new int[] {320};
    return scanSearchResultsIndicators(root, 0, budget);
  }

  static boolean isSearchResultsUrlText(String urlTextLower) {
    if (urlTextLower == null || urlTextLower.isEmpty()) {
      return false;
    }
    if (urlTextLower.contains("?q=")
        || urlTextLower.contains("&q=")
        || urlTextLower.contains("?p=")
        || urlTextLower.contains("&p=")
        || urlTextLower.contains("?query=")
        || urlTextLower.contains("&query=")
        || urlTextLower.contains("bing.com/images")
        || urlTextLower.contains("bing.com/videos")
        || urlTextLower.contains("google.com/search")) {
      return true;
    }
    int searchIdx = urlTextLower.indexOf("/search");
    while (searchIdx >= 0) {
      int after = searchIdx + "/search".length();
      if (after < urlTextLower.length()) {
        char next = urlTextLower.charAt(after);
        if (next == '?') {
          if (hasSearchQueryParam(urlTextLower.substring(after + 1))) {
            return true;
          }
        } else if (next == '/') {
          int subStart = after + 1;
          int qMark = urlTextLower.indexOf('?', subStart);
          int hash = urlTextLower.indexOf('#', subStart);
          int end = urlTextLower.length();
          if (qMark >= 0 && qMark < end) {
            end = qMark;
          }
          if (hash >= 0 && hash < end) {
            end = hash;
          }
          String subPath = urlTextLower.substring(subStart, end).trim();
          if (!subPath.isEmpty()) {
            return true;
          }
          if (qMark >= 0 && hasSearchQueryParam(urlTextLower.substring(qMark + 1))) {
            return true;
          }
        }
      }
      searchIdx = urlTextLower.indexOf("/search", after);
    }
    return false;
  }

  static boolean isDedicatedSearchEntryUrl(String urlTextLower) {
    if (urlTextLower == null || urlTextLower.isEmpty() || isSearchResultsUrlText(urlTextLower)) {
      return false;
    }
    int searchIdx = urlTextLower.indexOf("/search");
    while (searchIdx >= 0) {
      int after = searchIdx + "/search".length();
      if (after == urlTextLower.length()) {
        return true;
      }
      char next = urlTextLower.charAt(after);
      if (next == '/' || next == '?' || next == '#') {
        return true;
      }
      searchIdx = urlTextLower.indexOf("/search", after);
    }
    return false;
  }

  private static boolean hasSearchQueryParam(String query) {
    if (query == null || query.isEmpty()) {
      return false;
    }
    return query.startsWith("q=")
        || query.contains("&q=")
        || query.startsWith("p=")
        || query.contains("&p=")
        || query.startsWith("query=")
        || query.contains("&query=")
        || query.startsWith("s=")
        || query.contains("&s=")
        || query.startsWith("term=")
        || query.contains("&term=")
        || query.startsWith("keyword=")
        || query.contains("&keyword=");
  }

  private boolean hasUnfocusedSearchResultsUrlBar(AccessibilityNodeInfo root, String pkg) {
    for (String idSuffix : BROWSER_URL_VIEW_IDS) {
      List<AccessibilityNodeInfo> urlNodes =
          root.findAccessibilityNodeInfosByViewId(pkg + ":id/" + idSuffix);
      if (urlNodes == null || urlNodes.isEmpty()) {
        continue;
      }
      boolean matched = false;
      for (AccessibilityNodeInfo u : urlNodes) {
        if (u != null) {
          try {
            if (!matched && !u.isFocused()) {
              CharSequence t = u.getText();
              if (!TextUtils.isEmpty(t)
                  && isSearchResultsUrlText(t.toString().toLowerCase(Locale.ROOT))) {
                matched = true;
              }
            }
          } finally {
            u.recycle();
          }
        }
      }
      if (matched) {
        return true;
      }
    }
    return false;
  }

  private boolean scanSearchResultsIndicators(AccessibilityNodeInfo node, int depth, int[] budget) {
    if (node == null || depth > 14 || budget[0] <= 0) {
      return false;
    }
    budget[0]--;

    String id = node.getViewIdResourceName();
    if (id != null) {
      String lowerId = id.toLowerCase(Locale.ROOT);
      if (lowerId.contains("search_results")
          || lowerId.contains("search_result")
          || lowerId.contains("search_feed")
          || lowerId.contains("results_list")) {
        return true;
      }
    }

    CharSequence desc = node.getContentDescription();
    if (desc != null) {
      String d = desc.toString().trim().toLowerCase(Locale.ROOT);
      if (d.contains("search results")
          || d.contains("نتائج البحث")
          || d.contains("results for")
          || d.contains("related searches")
          || d.contains("visual search")
          || d.contains("filter all")
          || d.contains("see all people")
          || d.contains("search filter")
          || d.contains("search filters")) {
        return true;
      }
    }

    CharSequence cls = node.getClassName();
    if (cls != null) {
      String c = cls.toString();
      if (c.contains("TabWidget")
          || c.contains("TabLayout")
          || c.contains("HorizontalScrollView")
          || c.contains("RecyclerView")
          || c.contains("ComponentHost")) {
        if (hasSearchResultTabChildren(node)) {
          return true;
        }
      }
    }

    CharSequence text = node.getText();
    if (text != null) {
      String t = text.toString().trim().toLowerCase(Locale.ROOT);
      if (t.startsWith("results for ")
          || t.startsWith("showing results for ")
          || t.startsWith("نتائج عن ")
          || t.startsWith("نتائج البحث عن ")) {
        return true;
      }
    }

    int count = node.getChildCount();
    for (int i = 0; i < count && i < 12; i++) {
      if (budget[0] <= 0) {
        break;
      }
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        boolean res = scanSearchResultsIndicators(child, depth + 1, budget);
        child.recycle();
        if (res) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean hasSearchResultTabChildren(AccessibilityNodeInfo tabContainer) {
    if (tabContainer == null || hasSocialPostActionChildren(tabContainer)) {
      return false;
    }
    int count = tabContainer.getChildCount();
    List<String> labels = new ArrayList<>(Math.min(count, 12));
    for (int i = 0; i < count && i < 12; i++) {
      AccessibilityNodeInfo child = tabContainer.getChild(i);
      if (child != null) {
        CharSequence d = child.getContentDescription();
        CharSequence t = child.getText();
        String combined =
            ((d != null ? d.toString() : "") + " " + (t != null ? t.toString() : "")).trim();
        child.recycle();
        if (!combined.isEmpty()) {
          labels.add(combined);
        }
      }
    }
    return isSearchResultTabSet(labels);
  }

  private static final Set<String> SEARCH_RESULT_TAB_CATEGORIES =
      new HashSet<>(
          Arrays.asList(
              "images",
              "posts",
              "groups",
              "reels",
              "people",
              "photos",
              "videos",
              "news",
              "shopping",
              "pages",
              "channels",
              "shorts",
              "accounts",
              "منشورات",
              "أشخاص",
              "مجموعات",
              "ريلز",
              "صفحات",
              "فيديوهات"));

  static boolean isSearchResultTabSet(List<String> tabLabels) {
    if (tabLabels == null || tabLabels.isEmpty()) {
      return false;
    }
    boolean hasAll = false;
    Set<String> matchedCategories = new HashSet<>();
    for (String raw : tabLabels) {
      if (raw == null) {
        continue;
      }
      String s = raw.trim().toLowerCase(Locale.ROOT);
      if (s.isEmpty() || s.length() > 48) {
        continue;
      }
      if (s.contains("search results") || s.contains("filter all") || s.contains("نتائج البحث")) {
        return true;
      }
      String[] tokens = NON_ALNUM_RUN.split(s);
      for (String tok : tokens) {
        if ("all".equals(tok) || "الكل".equals(tok)) {
          hasAll = true;
        } else if (SEARCH_RESULT_TAB_CATEGORIES.contains(tok)) {
          matchedCategories.add(tok);
        }
      }
    }
    return (hasAll && !matchedCategories.isEmpty()) || matchedCategories.size() >= 3;
  }

  private int getFocusedSearchInputKind(AccessibilityNodeInfo root, String pkg) {
    if (root == null) {
      return SEARCH_FOCUS_NONE;
    }
    // Only treat the window as active query-entry mode when a search/URL bar is actually focused;
    // otherwise unfocused URL bars or page search boxes on results pages would suppress blocking.
    try {
      AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
      if (focused != null) {
        try {
          if (isBrowserPackage(pkg) && isBrowserNativeUrlBarNode(focused)) {
            return SEARCH_FOCUS_BROWSER_URL_BAR;
          }
          if (isSearchInputNode(focused)) {
            return SEARCH_FOCUS_WEB_OR_APP;
          }
        } finally {
          focused.recycle();
        }
      }
    } catch (Exception ignored) {
    }
    return SEARCH_FOCUS_NONE;
  }

  private static boolean isBrowserNativeUrlBarNode(AccessibilityNodeInfo node) {
    if (node == null || !node.isEditable()) {
      return false;
    }
    String id = node.getViewIdResourceName();
    if (id == null) {
      return false;
    }
    String lower = id.toLowerCase(Locale.ROOT);
    return lower.contains(":id/")
        && (lower.contains("url_bar")
            || lower.contains("location_bar")
            || lower.contains("omnibox")
            || lower.contains("address_bar")
            || lower.contains("search_box"));
  }

  private static boolean isSearchInputNode(AccessibilityNodeInfo node) {
    if (node == null || !node.isEditable()) {
      return false;
    }
    if (isSearchIdentifierOrHint(node)) {
      return true;
    }
    Bundle extras = node.getExtras();
    if (extras != null) {
      CharSequence roleCs = extras.getCharSequence("AccessibilityNodeInfo.chromeRole");
      if (roleCs != null) {
        String role = roleCs.toString().toLowerCase(Locale.ROOT);
        if ("searchbox".equals(role) || role.contains("search")) {
          return true;
        }
      }
    }
    CharSequence desc = node.getContentDescription();
    if (desc != null) {
      String d = desc.toString().toLowerCase(Locale.ROOT);
      if (d.contains("search") || d.contains("بحث") || d.contains("query") || d.contains("find")) {
        return true;
      }
    }
    CharSequence text = node.getText();
    if (text != null) {
      String t = text.toString().toLowerCase(Locale.ROOT);
      if (t.contains("search") || t.contains("بحث")) {
        return true;
      }
    }
    CharSequence hint = node.getHintText();
    if (hint != null) {
      String h = hint.toString().toLowerCase(Locale.ROOT);
      if (h.contains("search") || h.contains("بحث")) {
        return true;
      }
    }
    String id = node.getViewIdResourceName();
    if (id != null) {
      String lowerId = id.toLowerCase(Locale.ROOT);
      if (lowerId.contains("search")
          || lowerId.contains("query")
          || lowerId.contains("find")
          || lowerId.contains("url")
          || lowerId.contains("omnibox")
          || lowerId.contains("location_bar")) {
        return true;
      }
    }
    AccessibilityNodeInfo parent = node.getParent();
    if (parent != null) {
      boolean parentSearch = isSearchIdentifierOrHint(parent);
      parent.recycle();
      if (parentSearch) {
        return true;
      }
    }
    return false;
  }

  private boolean isSearchHistoryRowWithClearAction(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    // Social feed posts have like/comment/share actions; they are never search history rows!
    if (hasSocialPostActionChildren(node)) {
      return false;
    }
    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    int h = bounds.height();
    int w = bounds.width();
    // Compact single row (height <= 450px, width >= 200px)
    if (!node.isScrollable() && h > 0 && h <= 450 && w >= 200) {
      if (hasDeleteOrClearActionDescendant(node, 0)) {
        return true;
      }
    }
    return false;
  }

  static boolean isSearchSuggestionLabelText(String rawLower) {
    if (rawLower == null || rawLower.isEmpty() || rawLower.length() > 160) {
      return false;
    }
    return rawLower.contains("search suggestion")
        || rawLower.contains("recent search")
        || rawLower.contains("search history")
        || rawLower.startsWith("search for ")
        || rawLower.startsWith("see results for ")
        || rawLower.startsWith("بحث عن ");
  }

  private static boolean isWebSearchSuggestionRole(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    Bundle extras = node.getExtras();
    if (extras == null) {
      return false;
    }
    CharSequence roleCs = extras.getCharSequence("AccessibilityNodeInfo.chromeRole");
    if (roleCs == null) {
      return false;
    }
    String role = roleCs.toString().toLowerCase(Locale.ROOT);
    return "listbox".equals(role) || "option".equals(role) || "search".equals(role);
  }

  private boolean isRecentSearchOrSuggestionContainer(
      AccessibilityNodeInfo node, String pkg, boolean isSearchEntry) {
    if (node == null) {
      return false;
    }
    // Active search/URL input bars are NEVER suggestion dropdown rows!
    if (node.isEditable() || hasEditableChild(node, 0)) {
      return false;
    }
    // Social feed posts with like/comment/share actions are NEVER suggestions!
    if (hasSocialPostActionChildren(node)) {
      return false;
    }
    // Compact history row with clear/delete button is always a valid history item
    if (isSearchHistoryRowWithClearAction(node)) {
      return true;
    }
    if (isBrowserOmniboxSuggestionNode(node)) {
      return true;
    }
    if (isSearchEntry && isWebSearchSuggestionRole(node)) {
      return true;
    }
    // Check autocomplete / search suggestion / recent search containers across all apps
    String id = node.getViewIdResourceName();
    if (id != null) {
      String lowerId = id.toLowerCase(Locale.ROOT);
      if (lowerId.contains("search_suggestions")
          || lowerId.contains("recent_searches")
          || lowerId.contains("search_history")
          || lowerId.contains("typeahead")
          || lowerId.contains("search_query_item")
          || lowerId.equals("sa_ul")
          || lowerId.equals("sb_form_q")) {
        return true;
      }
    }
    CharSequence cls = node.getClassName();
    if (cls != null) {
      String c = cls.toString();
      if (c.contains("Suggestion") || c.contains("Typeahead")) {
        return true;
      }
    }
    CharSequence desc = node.getContentDescription();
    if (desc != null) {
      String d = desc.toString().trim().toLowerCase(Locale.ROOT);
      if (d.contains("search suggestion")
          || d.contains("recent search")
          || d.contains("search for ")
          || d.contains("see results for ")
          || d.contains("بحث عن")
          || d.contains("search history")) {
        return true;
      }
    }
    CharSequence text = node.getText();
    if (text != null && isSearchSuggestionLabelText(text.toString().trim().toLowerCase(Locale.ROOT))) {
      return true;
    }
    return false;
  }

  private boolean hasDeleteOrClearActionDescendant(AccessibilityNodeInfo node, int depth) {
    if (node == null || depth > 4) {
      return false;
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 12; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        boolean del =
            !child.isEditable()
                && (isDeleteOrClearActionButton(child)
                    || hasDeleteOrClearActionDescendant(child, depth + 1));
        child.recycle();
        if (del) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean isInsideSearchSuggestionOrHistoryRow(
      AccessibilityNodeInfo node, String pkg, boolean isSearchEntry) {
    if (node == null) {
      return false;
    }
    if (hasSocialPostActionChildren(node)) {
      return false;
    }
    if (isSearchHistoryRowWithClearAction(node)) {
      return true;
    }
    AccessibilityNodeInfo parent = node.getParent();
    for (int i = 0; i < 5 && parent != null; i++) {
      if (hasSocialPostActionChildren(parent)) {
        parent.recycle();
        return false;
      }
      if (isSearchHistoryRowWithClearAction(parent)) {
        parent.recycle();
        return true;
      }
      if (isRecentSearchOrSuggestionContainer(parent, pkg, isSearchEntry)) {
        parent.recycle();
        return true;
      }
      AccessibilityNodeInfo next = parent.getParent();
      parent.recycle();
      parent = next;
    }
    if (parent != null) {
      parent.recycle();
    }
    return isRecentSearchOrSuggestionContainer(node, pkg, isSearchEntry);
  }

  private static boolean matchesSocialOrResultKeywords(CharSequence cs) {
    if (cs == null) {
      return false;
    }
    String s = cs.toString().toLowerCase(Locale.ROOT);
    return s.contains("members")
        || s.contains("member")
        || s.contains("public ·")
        || s.contains("group")
        || s.contains("groups")
        || s.contains("join")
        || s.contains("follow")
        || s.contains("followers")
        || s.contains("friend")
        || s.contains("friends")
        || s.contains("likes")
        || s.contains("posts")
        || s.contains("people")
        || s.contains("photos")
        || s.contains("videos")
        || s.contains("reels")
        || s.contains("مجموعة")
        || s.contains("مجموعات")
        || s.contains("أعضاء")
        || s.contains("عضو")
        || s.contains("انضمام")
        || s.contains("متابعة")
        || s.contains("صديق")
        || s.contains("أصدقاء")
        || s.contains("منشورات")
        || s.contains("أشخاص")
        || s.contains("فيديوهات");
  }

  private static boolean hasSearchResultOrSocialContentCharacteristics(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    if (matchesSocialOrResultKeywords(node.getContentDescription())
        || matchesSocialOrResultKeywords(node.getText())) {
      return true;
    }
    if (hasSocialPostActionChildren(node)) {
      return true;
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 14; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        boolean match =
            matchesSocialOrResultKeywords(child.getContentDescription())
                || matchesSocialOrResultKeywords(child.getText());
        child.recycle();
        if (match) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean hasSocialPostActionChildren(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 10; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        CharSequence desc = child.getContentDescription();
        CharSequence text = child.getText();
        String s = ((desc != null ? desc.toString() : "") + " " + (text != null ? text.toString() : "")).toLowerCase(Locale.ROOT);
        child.recycle();
        if (s.contains("like")
            || s.contains("comment")
            || s.contains("share")
            || s.contains("follow")
            || s.contains("إعجاب")
            || s.contains("تعليق")
            || s.contains("مشاركة")
            || s.contains("متابعة")) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean hasEditableChild(AccessibilityNodeInfo node, int depth) {
    if (node == null || depth > 3) {
      return false;
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 8; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        boolean ed = child.isEditable() || hasEditableChild(child, depth + 1);
        child.recycle();
        if (ed) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean isBrowserOmniboxSuggestionNode(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    String id = node.getViewIdResourceName();
    if (id != null) {
      String lower = id.toLowerCase(Locale.ROOT);
      // Only match native Android resource IDs (containing ":id/"), never HTML DOM element IDs.
      if (lower.contains(":id/")
          && (lower.contains("omnibox_suggestions")
              || lower.contains("omnibox_results")
              || lower.contains("suggestion")
              || lower.contains("search_plate")
              || lower.contains("zero_suggest")
              || lower.endsWith(":id/line_1")
              || lower.endsWith(":id/line_2"))) {
        return true;
      }
    }
    CharSequence cls = node.getClassName();
    if (cls != null) {
      String c = cls.toString();
      if (c.contains("OmniboxSuggestions") || c.contains("SuggestionView")) {
        return true;
      }
    }
    return false;
  }

  private boolean hasFocusedEditableInBar(AccessibilityNodeInfo node, int depth) {
    if (node == null || depth > 7) {
      return false;
    }
    if (node.isEditable() && (node.isFocused() || node.isAccessibilityFocused())) {
      return true;
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 16; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        boolean found = hasFocusedEditableInBar(child, depth + 1);
        child.recycle();
        if (found) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean hasAncestorWithSocialPostActions(AccessibilityNodeInfo node, int maxHops) {
    if (node == null) {
      return false;
    }
    AccessibilityNodeInfo parent = node.getParent();
    for (int i = 0; i < maxHops && parent != null; i++) {
      if (hasSocialPostActionChildren(parent)) {
        parent.recycle();
        return true;
      }
      AccessibilityNodeInfo next = parent.getParent();
      parent.recycle();
      parent = next;
    }
    if (parent != null) {
      parent.recycle();
    }
    return false;
  }

  private boolean isCompactSearchEntrySuggestionNode(AccessibilityNodeInfo node) {
    if (node == null || node.isScrollable() || hasSocialPostActionChildren(node)) {
      return false;
    }
    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    if (bounds.height() <= 0 || bounds.height() > 450) {
      return false;
    }
    return !hasAncestorWithSocialPostActions(node, 3);
  }

  private boolean isDedicatedSearchEntrySuggestion(
      AccessibilityNodeInfo node, SearchScanContext searchCtx, boolean currentInWebView) {
    return searchCtx.isSearchEntry
        && !searchCtx.isSearchResults
        && searchCtx.isDedicatedSearchEntryUrl
        && currentInWebView
        && isCompactSearchEntrySuggestionNode(node);
  }

  private boolean shouldExemptMatchedNode(
      AccessibilityNodeInfo node,
      String windowPkg,
      SearchScanContext searchCtx,
      boolean currentInWebView) {
    if (node.isEditable() && (node.isFocused() || node.isAccessibilityFocused())) {
      return true;
    }
    if (searchCtx.isSearchResults) {
      return false;
    }
    if (node.isEditable() && searchCtx.isSearchEntry) {
      return true;
    }
    if (isInsideSearchSuggestionOrHistoryRow(node, windowPkg, searchCtx.isSearchEntry)) {
      return true;
    }
    return isDedicatedSearchEntrySuggestion(node, searchCtx, currentInWebView);
  }

  private static boolean isWebBlockBoundaryNode(AccessibilityNodeInfo node) {
    if (node.isScrollable()) {
      return true;
    }
    Bundle extras = node.getExtras();
    if (extras != null) {
      CharSequence roleCs = extras.getCharSequence("AccessibilityNodeInfo.chromeRole");
      if (roleCs != null) {
        String r = roleCs.toString().toLowerCase(Locale.ROOT);
        if (r.equals("strong")
            || r.equals("emphasis")
            || r.equals("statictext")
            || r.equals("inlinetextbox")
            || r.equals("link")
            || r.equals("mark")) {
          return false;
        }
        if (r.equals("listitem")
            || r.equals("paragraph")
            || r.equals("heading")
            || r.equals("article")
            || r.equals("region")
            || r.equals("row")
            || r.equals("cell")) {
          return true;
        }
      }
      CharSequence displayCs = extras.getCharSequence("AccessibilityNodeInfo.cssDisplay");
      if (displayCs != null) {
        String d = displayCs.toString().toLowerCase(Locale.ROOT);
        if (d.equals("block")
            || d.equals("list-item")
            || d.equals("table")
            || d.equals("table-row")
            || d.equals("table-cell")) {
          return true;
        }
      }
    }
    return false;
  }

  private void clearUnfocusedEditablesInTree(AccessibilityNodeInfo node, int depth) {
    if (node == null || depth > 12) {
      return;
    }
    if (node.isEditable() && !node.isFocused() && !node.isAccessibilityFocused()) {
      clearEditableNodeText(node);
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 10; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        clearUnfocusedEditablesInTree(child, depth + 1);
        child.recycle();
      }
    }
  }

  private String findCompiledMatchInTree(
      AccessibilityNodeInfo node,
      CompiledKeywordIndex index,
      boolean clearEditableOnMatch,
      int depth) {
    return findCompiledMatchInTree(node, index, clearEditableOnMatch, depth, mCurrentPackage, SearchScanContext.EMPTY, null);
  }

  private String findCompiledMatchInTree(
      AccessibilityNodeInfo node,
      CompiledKeywordIndex index,
      boolean clearEditableOnMatch,
      int depth,
      String pkg) {
    return findCompiledMatchInTree(node, index, clearEditableOnMatch, depth, pkg, SearchScanContext.EMPTY, null);
  }

  private String findCompiledMatchInTree(
      AccessibilityNodeInfo node,
      CompiledKeywordIndex index,
      boolean clearEditableOnMatch,
      int depth,
      String pkg,
      SearchScanContext searchCtx,
      Set<String> suppressedMatches) {
    return findCompiledMatchInTree(
        node, index, clearEditableOnMatch, depth, pkg, searchCtx, suppressedMatches, false);
  }

  private String findCompiledMatchInTree(
      AccessibilityNodeInfo node,
      CompiledKeywordIndex index,
      boolean clearEditableOnMatch,
      int depth,
      String pkg,
      SearchScanContext searchCtx,
      Set<String> suppressedMatches,
      boolean skipWebViewDom) {
    SearchScanContext effectiveCtx = searchCtx != null ? searchCtx : SearchScanContext.EMPTY;
    int[] budget = new int[] {3000};
    StringBuilder inlineFlowSb = new StringBuilder(512);
    String directHit =
        findCompiledMatchInTreeInternal(
            node,
            index,
            clearEditableOnMatch,
            depth,
            false,
            budget,
            inlineFlowSb,
            pkg,
            effectiveCtx,
            suppressedMatches,
            skipWebViewDom);
    if (directHit != null) {
      return directHit;
    }
    if (!effectiveCtx.isSearchEntry && inlineFlowSb.length() >= 4) {
      String flowHit = index.match(inlineFlowSb.toString(), suppressedMatches);
      if (flowHit != null) {
        if (clearEditableOnMatch) {
          clearUnfocusedEditablesInTree(node, 0);
        }
        return flowHit;
      }
    }
    return null;
  }

  private String findCompiledMatchInTreeInternal(
      AccessibilityNodeInfo node,
      CompiledKeywordIndex index,
      boolean clearEditableOnMatch,
      int depth,
      boolean inWebView,
      int[] budget,
      StringBuilder inlineFlowSb,
      String windowPkg,
      SearchScanContext searchCtx,
      Set<String> suppressedMatches,
      boolean skipWebViewDom) {
    if (node == null || depth > 64 || budget[0] <= 0) {
      return null;
    }
    budget[0]--;

    // Actively focused editable inputs (search bars, URL bars, page inputs) and their internal
    // children are always exempt while typing, even if a search results page is open behind them.
    if (node.isEditable() && (node.isFocused() || node.isAccessibilityFocused())) {
      return null;
    }

    // Skip passive screen-ejection on browser autocomplete/history suggestion dropdowns
    // (if the user actually taps a blocked suggestion, handleBlockedClick blocks it).
    // Never skips non-omnibox content on a search results page!
    if (!searchCtx.isSearchResults
        && isRecentSearchOrSuggestionContainer(node, windowPkg, searchCtx.isSearchEntry)) {
      return null;
    }
    if (isBrowserPackage(windowPkg)) {
      if (searchCtx.isBrowserUrlBarFocused && isBrowserOmniboxSuggestionNode(node)) {
        return null;
      }
      // If the user is actively typing/editing inside a browser URL bar container, skip scanning
      // the bar subtree to prevent Edge/Chrome inline-autocomplete phantom overlays.
      String nodeViewId = node.getViewIdResourceName();
      if (nodeViewId != null) {
        String lowerId = nodeViewId.toLowerCase(Locale.ROOT);
        if (lowerId.contains(":id/")
            && (lowerId.contains("location_bar")
                || lowerId.contains("url_bar")
                || lowerId.contains("omnibox")
                || lowerId.contains("address_bar")
                || lowerId.contains("search_box"))
            && hasFocusedEditableInBar(node, 0)) {
          return null;
        }
      }
    }

    boolean currentInWebView = inWebView;
    if (!currentInWebView) {
      CharSequence cls = node.getClassName();
      if (cls != null) {
        String cStr = cls.toString();
        if (cStr.contains("WebView")
            || cStr.contains("ContentView")
            || cStr.contains("GeckoView")) {
          currentInWebView = true;
        }
      }
      if (!currentInWebView) {
        Bundle extras = node.getExtras();
        if (extras != null && extras.containsKey("AccessibilityNodeInfo.chromeRole")) {
          currentInWebView = true;
        }
      }
    }
    if (skipWebViewDom && currentInWebView) {
      return null;
    }

    boolean isBlock = isWebBlockBoundaryNode(node);
    if (isBlock && inlineFlowSb.length() > 0 && inlineFlowSb.length() < 8000) {
      inlineFlowSb.append(" zzzblock ");
    }

    if (isNodeScannable(node, currentInWebView)) {
      CharSequence text = node.getText();
      if (!TextUtils.isEmpty(text)) {
        String textStr = text.toString();
        String matched = index.match(textStr, suppressedMatches);
        if (matched != null) {
          Rect matchBounds = new Rect();
          node.getBoundsInScreen(matchBounds);
          Log.i(
              TAG,
              "MATCH_HIT_TEXT: matched="
                  + matched
                  + ", text="
                  + textStr
                  + ", class="
                  + node.getClassName()
                  + ", bounds="
                  + matchBounds
                  + ", isSearchResults="
                  + searchCtx.isSearchResults
                  + ", isSearchEntry="
                  + searchCtx.isSearchEntry
                  + ", isFocused="
                  + node.isFocused()
                  + ", isEditable="
                  + node.isEditable());
          if (shouldExemptMatchedNode(node, windowPkg, searchCtx, currentInWebView)) {
            return null;
          }
          return matched;
        }
        if (!node.isEditable()
            && !isDedicatedSearchEntrySuggestion(node, searchCtx, currentInWebView)
            && inlineFlowSb.length() < 8000) {
          inlineFlowSb.append(textStr).append(' ');
        }
      }
      CharSequence desc = node.getContentDescription();
      if (!TextUtils.isEmpty(desc)) {
        String descStr = desc.toString();
        String matched = index.match(descStr, suppressedMatches);
        if (matched != null) {
          Rect matchBounds = new Rect();
          node.getBoundsInScreen(matchBounds);
          Log.i(
              TAG,
              "MATCH_HIT_DESC: matched="
                  + matched
                  + ", desc="
                  + descStr
                  + ", class="
                  + node.getClassName()
                  + ", bounds="
                  + matchBounds
                  + ", isSearchResults="
                  + searchCtx.isSearchResults
                  + ", isSearchEntry="
                  + searchCtx.isSearchEntry
                  + ", isFocused="
                  + node.isFocused());
          if (shouldExemptMatchedNode(node, windowPkg, searchCtx, currentInWebView)) {
            return null;
          }
          return matched;
        }
        if (TextUtils.isEmpty(text)
            && !node.isEditable()
            && !isDedicatedSearchEntrySuggestion(node, searchCtx, currentInWebView)
            && inlineFlowSb.length() < 8000) {
          inlineFlowSb.append(descStr).append(' ');
        }
      }
      CharSequence hint = node.getHintText();
      if (!TextUtils.isEmpty(hint)) {
        String hintStr = hint.toString();
        String matched = index.match(hintStr, suppressedMatches);
        if (matched != null) {
          if (shouldExemptMatchedNode(node, windowPkg, searchCtx, currentInWebView)) {
            return null;
          }
          return matched;
        }
      }
      if (currentInWebView) {
        Bundle extras = node.getExtras();
        if (extras != null) {
          CharSequence targetUrl = extras.getCharSequence("AccessibilityNodeInfo.targetUrl");
          if (!TextUtils.isEmpty(targetUrl)) {
            String matched = index.match(targetUrl.toString(), suppressedMatches);
            if (matched != null
                && !shouldExemptMatchedNode(node, windowPkg, searchCtx, currentInWebView)) {
              return matched;
            }
          }
          CharSequence pageUrl = extras.getCharSequence("url");
          if (!TextUtils.isEmpty(pageUrl)) {
            String matched = index.match(pageUrl.toString(), suppressedMatches);
            if (matched != null
                && !shouldExemptMatchedNode(node, windowPkg, searchCtx, currentInWebView)) {
              return matched;
            }
          }
        }
      }
    }

    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      if (budget[0] <= 0) {
        break;
      }
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        String found =
            findCompiledMatchInTreeInternal(
                child,
                index,
                clearEditableOnMatch,
                depth + 1,
                currentInWebView,
                budget,
                inlineFlowSb,
                windowPkg,
                searchCtx,
                suppressedMatches,
                skipWebViewDom);
        child.recycle();
        if (found != null) {
          return found;
        }
      }
    }

    if (isBlock && inlineFlowSb.length() > 0 && inlineFlowSb.length() < 8000) {
      inlineFlowSb.append(" zzzblock ");
    }
    return null;
  }

  static String findSafeSearchBypassToken(String urlOrText) {
    if (urlOrText == null || urlOrText.isEmpty()) {
      return null;
    }
    String lower = urlOrText.toLowerCase(Locale.ROOT);
    if (lower.contains("safe=off")
        || lower.contains("safe=images")
        || lower.contains("adlt=off")
        || lower.contains("adlt=demote")
        || lower.contains("kp=-2")
        || lower.contains("safesearch=off")
        || lower.contains("safesearch=0")
        || lower.contains("google.com/safesearch")
        || lower.contains("duckduckgo.com/settings")) {
      return "safesearch_bypass_url";
    }
    return null;
  }

  private String matchBlockedSearchEngineInNodeField(AccessibilityNodeInfo node, CharSequence cs) {
    if (TextUtils.isEmpty(cs)) {
      return null;
    }
    String str = cs.toString().trim();
    if (!str.contains(".")) {
      return null;
    }
    String seHit = SearchEngineCatalog.findBlockedSearchEngineDomainInText(this, str);
    if (seHit != null) {
      if (node.isEditable()) {
        clearEditableNodeText(node);
      }
      return seHit;
    }
    if (SelfControlManager.isBrowserSafeSearchForced(this)) {
      String bypassHit = findSafeSearchBypassToken(str);
      if (bypassHit != null) {
        if (node.isEditable()) {
          clearEditableNodeText(node);
        }
        return bypassHit;
      }
    }
    return null;
  }

  private String findBlockedSearchEngineInTree(
      AccessibilityNodeInfo node, int depth, boolean skipWebViewDom) {
    if (node == null || depth > 28) {
      return null;
    }
    if (isBrowserOmniboxSuggestionNode(node)) {
      return null;
    }
    // Inside dedicated browsers, inspect native URL/address bars instead of HTML DOM search result
    // cards (so Google results citing links like finance.yahoo.com don't falsely close Google).
    if (skipWebViewDom) {
      if (isWebViewContainerNode(node)) {
        return null;
      }
      Bundle extras = node.getExtras();
      if (extras != null && extras.containsKey("AccessibilityNodeInfo.chromeRole")) {
        return null;
      }
    }
    if (isNodeScannable(node, false)) {
      String hit = matchBlockedSearchEngineInNodeField(node, node.getText());
      if (hit != null) {
        return hit;
      }
      hit = matchBlockedSearchEngineInNodeField(node, node.getContentDescription());
      if (hit != null) {
        return hit;
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        String found = findBlockedSearchEngineInTree(child, depth + 1, skipWebViewDom);
        child.recycle();
        if (found != null) {
          return found;
        }
      }
    }
    return null;
  }

  private long mLastBrowserErrorLogMillis = 0L;
  private String mLastBrowserErrorLogKey = "";

  private void checkAndLogBrowserOrDnsErrorPage(String pkg, AccessibilityNodeInfo root) {
    if (root == null) {
      return;
    }
    StringBuilder sb = new StringBuilder();
    collectVisibleTextInTree(root, sb, 0);
    String lower = sb.toString().toLowerCase(Locale.ROOT);
    String blockType = null;
    if (lower.contains("err_blocked_by_administrator")
        || lower.contains("blocked by your administrator")) {
      blockType = "Browser URL Blocklist";
    } else if (lower.contains("dns_probe_finished_nxdomain")
        || lower.contains("err_name_not_resolved")
        || lower.contains("dns_probe_possible")) {
      blockType = "DNS / Web Filter Block";
    }
    if (blockType == null) {
      return;
    }
    // Extract the first domain-like token from the visible text to include in the Audit Log
    String detectedHost = "blocked-site";
    for (String tok : ERROR_PAGE_HOST_SPLIT.split(lower)) {
      if (tok.length() >= 4
          && tok.contains(".")
          && !tok.startsWith(".")
          && !tok.endsWith(".")
          && !tok.contains("err_")
          && !tok.contains("dns_")) {
        detectedHost = tok;
        break;
      }
    }
    long now = System.currentTimeMillis();
    String key = pkg + ":" + blockType + ":" + detectedHost;
    if (key.equals(mLastBrowserErrorLogKey) && (now - mLastBrowserErrorLogMillis) < 10000L) {
      return;
    }
    mLastBrowserErrorLogKey = key;
    mLastBrowserErrorLogMillis = now;
    SelfControlManager.logBlockedEvent(this, pkg, blockType, detectedHost);
  }

  private void clearEditableNodeText(AccessibilityNodeInfo editableNode) {
    try {
      Bundle args = new Bundle();
      args.putCharSequence(
          AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "");
      editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    } catch (Exception e) {
      Log.w(TAG, "Failed clearing editable node text", e);
    }
  }

  private boolean isTier1Package(String pkg) {
    if (TextUtils.isEmpty(pkg)) {
      return false;
    }
    return SelfControlManager.getEffectiveAppTier(this, pkg) == SelfControlManager.APP_TIER_FULL_SCAN;
  }

  boolean isBrowserPackage(String pkg) {
    if (pkg == null) {
      return false;
    }
    // Check known managed browsers and webview providers
    for (String managed : SelfControlManager.BROWSER_AND_WEBVIEW_PACKAGES) {
      if (pkg.equalsIgnoreCase(managed)) {
        return true;
      }
    }
    // Check known unmanaged browsers list
    for (String unmanaged : SelfControlManager.KNOWN_UNMANAGED_OR_PROXY_BROWSERS) {
      if (pkg.equalsIgnoreCase(unmanaged)) {
        return true;
      }
    }
    // Check curated catalog of unmanaged browsers
    if (SelfControlManager.getAllKnownUnmanagedBrowsers(this).contains(pkg)) {
      return true;
    }
    // Prefix / pattern matches for known browser vendors
    return pkg.startsWith("com.android.chrome")
        || pkg.startsWith("com.chrome.")
        || pkg.startsWith("org.mozilla.")
        || pkg.startsWith("com.opera.")
        || pkg.startsWith("com.brave.")
        || pkg.startsWith("com.microsoft.emmx")
        || pkg.startsWith("com.duckduckgo.")
        || pkg.equals("org.cromite.cromite")
        || pkg.equals("com.sec.android.app.sbrowser")
        || pkg.equals("com.yandex.browser");
  }

  private boolean isExcludedFromWebViewBlock(String pkg) {
    if (pkg == null) {
      return true;
    }
    // Always exclude browsers and web engines (Edge, Chrome, Brave, etc.)
    if (isBrowserPackage(pkg)) {
      return true;
    }
    // Exclude system UI, registered keyboards/launchers, dialers, SMS, and setup
    if ("com.android.systemui".equals(pkg)
        || "android".equals(pkg)
        || "com.android.settings".equals(pkg)
        || pkg.endsWith(".settings")
        || isRegisteredImeOrLauncherPackage(pkg)
        || pkg.contains("dialer")
        || pkg.contains("captiveportallogin")
        || "com.google.android.gms".equals(pkg)
        || "com.android.vending".equals(pkg)
        || getPackageName().equals(pkg)) {
      return true;
    }
    return false;
  }

  static boolean isNonLauncherHomePackageOrActivity(
      String pkg, String activityName, String selfPkg) {
    if (pkg == null || pkg.isEmpty()) {
      return true;
    }
    if ("com.android.settings".equals(pkg)
        || "com.samsung.accessibility".equals(pkg)
        || "com.android.settings.intelligence".equals(pkg)
        || "android".equals(pkg)
        || "com.android.systemui".equals(pkg)
        || (selfPkg != null && selfPkg.equals(pkg))
        || pkg.endsWith(".settings")
        || pkg.contains("permissioncontroller")
        || pkg.contains("packageinstaller")
        || pkg.contains("setupwizard")) {
      return true;
    }
    if (activityName != null && activityName.contains("FallbackHome")) {
      return true;
    }
    return false;
  }

  private boolean isRegisteredImeOrLauncherPackage(String pkg) {
    if (TextUtils.isEmpty(pkg)
        || isBrowserPackage(pkg)
        || isSettingsPackage(pkg)
        || isNonLauncherHomePackageOrActivity(pkg, null, getPackageName())) {
      return false;
    }
    long now = System.currentTimeMillis();
    if (now - mCachedImeAndLauncherAtMs > 60_000L) {
      Set<String> resolved = new HashSet<>();
      try {
        InputMethodManager imm =
            (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
          for (InputMethodInfo info : imm.getEnabledInputMethodList()) {
            if (info != null && !TextUtils.isEmpty(info.getPackageName())) {
              resolved.add(info.getPackageName());
            }
          }
        }
      } catch (Exception ignored) {
      }
      try {
        PackageManager pm = getPackageManager();
        if (pm != null) {
          Intent homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
          for (ResolveInfo ri : pm.queryIntentActivities(homeIntent, 0)) {
            if (ri != null && ri.activityInfo != null) {
              String candPkg = ri.activityInfo.packageName;
              String candAct = ri.activityInfo.name;
              if (!TextUtils.isEmpty(candPkg)
                  && !isSettingsPackage(candPkg)
                  && !isNonLauncherHomePackageOrActivity(candPkg, candAct, getPackageName())) {
                resolved.add(candPkg);
              }
            }
          }
        }
      } catch (Exception ignored) {
      }
      String currentHome = SelfControlManager.getCurrentHomeLauncherPackage(this);
      if (!TextUtils.isEmpty(currentHome)
          && !isSettingsPackage(currentHome)
          && !isNonLauncherHomePackageOrActivity(currentHome, null, getPackageName())) {
        resolved.add(currentHome);
      }
      mCachedImeAndLauncherPackages = resolved;
      mCachedImeAndLauncherAtMs = now;
    }
    return mCachedImeAndLauncherPackages.contains(pkg);
  }

  private AccessibilityNodeInfo findEmbeddedWebViewNode(
      AccessibilityNodeInfo node, int depth, int[] remainingBudget) {
    if (node == null || depth > 10 || remainingBudget[0] <= 0) {
      return null;
    }
    remainingBudget[0] -= 1;
    CharSequence cls = node.getClassName();
    if (cls != null) {
      String cStr = cls.toString();
      if (cStr.contains("WebView") || cStr.contains("GeckoView")) {
        return node;
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && remainingBudget[0] > 0; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        AccessibilityNodeInfo found = findEmbeddedWebViewNode(child, depth + 1, remainingBudget);
        if (found != null) {
          if (found != child) {
            child.recycle();
          }
          return found;
        }
        child.recycle();
      }
    }
    return null;
  }

  private boolean isScanExemptPackage(String pkg) {
    if (TextUtils.isEmpty(pkg)
        || getPackageName().equals(pkg)
        || "com.android.systemui".equals(pkg)
        || isRegisteredImeOrLauncherPackage(pkg)
        || isSettingsPackage(pkg)
        || isTelegramPackage(pkg)) {
      return true;
    }
    int tier = SelfControlManager.getEffectiveAppTier(this, pkg);
    return tier != SelfControlManager.APP_TIER_FULL_SCAN;
  }

  /** Returns {rule, kind} for the first blocked match in text (kind: domain|keyword|search), or null. */
  private String[] matchBlockedText(String text) {
    if (TextUtils.isEmpty(text)) {
      return null;
    }
    if (SelfControlManager.isBuiltinAdultPackEnabled(this)) {
      String hit = getBuiltinNsfwIndex().match(text);
      if (hit != null) {
        return new String[] {hit, "domain"};
      }
    }
    CompiledKeywordIndex urlIdx = getUrlBlocklistIndex();
    if (!urlIdx.isEmpty) {
      String hit = urlIdx.match(text);
      if (hit != null) {
        return new String[] {hit, "domain"};
      }
    }
    CompiledKeywordIndex kwIdx = getUserKeywordsIndex();
    if (!kwIdx.isEmpty) {
      String hit = kwIdx.match(text);
      if (hit != null) {
        return new String[] {hit, "keyword"};
      }
    }
    if (SelfControlManager.isContextBrainEnabled(this)) {
      CompiledKeywordIndex strictIdx = getBrainStrictTopicsIndex();
      if (!strictIdx.isEmpty) {
        String strictHit = strictIdx.match(text);
        if (strictHit != null) {
          return new String[] {strictHit, "smart_shield"};
        }
      }
    }
    if (SearchEngineCatalog.getSearchEngineMode(this) != SearchEngineCatalog.MODE_UNRESTRICTED
        || SelfControlManager.isBrowserSafeSearchForced(this)) {
      String seHit = SearchEngineCatalog.findBlockedSearchEngineDomainInText(this, text);
      if (seHit != null) {
        return new String[] {seHit, "search"};
      }
    }
    return null;
  }

  private long mLastTypingBlockMillis = 0L;

  private void handleBlockedTyping(AccessibilityEvent event, String pkg) {
    if (event.isPassword() || isScanExemptPackage(pkg)) {
      return;
    }
    StringBuilder sb = new StringBuilder();
    if (event.getText() != null) {
      for (CharSequence cs : event.getText()) {
        if (cs != null) {
          sb.append(cs).append(' ');
        }
      }
    }
    if (sb.length() < 3) {
      return;
    }
    String typed = sb.toString();
    String[] hit = matchBlockedText(typed);
    if (hit == null && SelfControlManager.isContextBrainEnabled(this) && !PROACTIVE_SKIP_PACKAGES.contains(pkg)) {
      ContextBrain.Evaluation eval =
          ContextBrain.evaluateProactiveContext(
              pkg,
              "",
              "",
              typed,
              true,
              SelfControlManager.getBrainStrictTopics(this),
              SelfControlManager.getBrainAllowedContextNotes(this));
      if (eval.verdict == ContextBrain.Verdict.BLOCK) {
        hit = new String[] {humanSmartShieldDetail(eval.reason), "smart_shield"};
      }
    }
    if (hit == null) {
      return;
    }
    AccessibilityNodeInfo src = event.getSource();
    if (src != null) {
      if (src.isEditable()) {
        clearEditableNodeText(src);
      }
      src.recycle();
    } else {
      AccessibilityNodeInfo focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
      if (focused != null) {
        if (focused.isEditable()) {
          clearEditableNodeText(focused);
        }
        focused.recycle();
      }
    }
    long now = System.currentTimeMillis();
    if (now - mLastTypingBlockMillis > 1500L) {
      mLastTypingBlockMillis = now;
      SelfControlManager.logBlockedEvent(this, pkg, "Blocked text typed", hit[0]);
      showBlockToast("Blocked text cleared", hit[0]);
    }
  }

  private boolean isSearchOrUrlBar(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    if (node.isEditable()) {
      return true;
    }
    Bundle extras = node.getExtras();
    if (extras != null) {
      CharSequence roleCs = extras.getCharSequence("AccessibilityNodeInfo.chromeRole");
      if (roleCs != null && "searchbox".equals(roleCs.toString().toLowerCase(Locale.ROOT))) {
        return true;
      }
    }
    String viewId = node.getViewIdResourceName();
    if (viewId != null) {
      String lower = viewId.toLowerCase(Locale.ROOT);
      if (lower.contains("url_bar")
          || lower.contains("location_bar")
          || lower.contains("omnibox")
          || lower.contains("address_bar")
          || lower.contains("search_bar")
          || lower.contains("search_box")
          || lower.contains("search_src_text")
          || lower.contains("search_edit_frame")) {
        return true;
      }
    }
    return hasEditableChild(node, 0);
  }

  private void clearIfBlockedEditable(AccessibilityNodeInfo node) {
    if (node == null) {
      return;
    }
    if (node.isEditable()) {
      CharSequence text = node.getText();
      if (!TextUtils.isEmpty(text) && matchBlockedText(text.toString()) != null) {
        clearEditableNodeText(node);
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 6; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        if (child.isEditable()) {
          CharSequence text = child.getText();
          if (!TextUtils.isEmpty(text) && matchBlockedText(text.toString()) != null) {
            clearEditableNodeText(child);
          }
        }
        child.recycle();
      }
    }
  }

  private boolean isDeleteOrClearActionButton(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    CharSequence desc = node.getContentDescription();
    if (desc != null) {
      String d = desc.toString().trim().toLowerCase(Locale.ROOT);
      if (d.contains("clear")
          || d.contains("delete")
          || d.contains("remove")
          || d.contains("dismiss")
          || d.contains("trash")
          || d.contains("discard")
          || d.contains("bin")
          || d.contains("recycle")
          || d.contains("more options about")
          || d.contains("options about")
          || d.equals("×")
          || d.equals("✕")
          || d.equals("✖")
          || d.contains("حذف")
          || d.contains("إزالة")
          || d.contains("مهملات")
          || d.contains("مسح")) {
        return true;
      }
    }
    CharSequence txt = node.getText();
    if (txt != null) {
      String t = txt.toString().trim().toLowerCase(Locale.ROOT);
      if (t.equals("×")
          || t.equals("✕")
          || t.equals("✖")
          || t.equals("x")
          || t.equals("remove")
          || t.equals("delete")
          || t.equals("trash")
          || t.equals("discard")
          || t.equals("clear")) {
        return true;
      }
    }
    String id = node.getViewIdResourceName();
    if (id != null) {
      String lower = id.toLowerCase(Locale.ROOT);
      if (lower.contains("delete")
          || (lower.contains("remove") && !lower.contains("name removed"))
          || lower.contains("clear")
          || lower.contains("trash")
          || lower.contains("discard")
          || lower.contains("bin")
          || lower.contains("close_btn")
          || lower.contains("dismiss")) {
        return true;
      }
    }
    return false;
  }

  private boolean isDeleteOrClearActionNodeOrAncestor(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    if (isDeleteOrClearActionButton(node)) {
      return true;
    }
    AccessibilityNodeInfo parent = node.getParent();
    for (int i = 0; i < 3 && parent != null; i++) {
      if (isDeleteOrClearActionButton(parent)) {
        parent.recycle();
        return true;
      }
      AccessibilityNodeInfo next = parent.getParent();
      parent.recycle();
      parent = next;
    }
    if (parent != null) {
      parent.recycle();
    }
    return false;
  }

  /** Ejects before a blocked result/link finishes loading when its row text is tapped. */
  private boolean handleBlockedClick(AccessibilityEvent event, String pkg) {
    if (isScanExemptPackage(pkg)) {
      return false;
    }
    AccessibilityNodeInfo src = event.getSource();
    if (src != null) {
      if (src.isEditable() || isSearchOrUrlBar(src) || isDeleteOrClearActionNodeOrAncestor(src)) {
        // User tapped the search bar / URL input to edit, or tapped Clear/Remove/Delete.
        // Never eject to Home on editable or clear/delete clicks!
        src.recycle();
        return false;
      }
    }
    StringBuilder sb = new StringBuilder();
    if (event.getText() != null) {
      for (CharSequence cs : event.getText()) {
        if (cs != null) {
          sb.append(cs).append(' ');
        }
      }
    }
    if (src != null) {
      appendNodeTexts(src, sb, 0);
      AccessibilityNodeInfo p = src.getParent();
      for (int i = 0; i < 3 && p != null; i++) {
        CharSequence t = p.getText();
        if (t != null) {
          sb.append(t).append(' ');
        }
        CharSequence d = p.getContentDescription();
        if (d != null) {
          sb.append(d).append(' ');
        }
        AccessibilityNodeInfo nextP = p.getParent();
        p.recycle();
        p = nextP;
      }
      if (p != null) {
        p.recycle();
      }
      src.recycle();
    }
    String clickedText = sb.toString();
    String[] hit = matchBlockedText(clickedText);
    if (hit == null
        && isBrowserPackage(pkg)
        && mCurrentActivity != null
        && (mCurrentActivity.contains("Settings") || mCurrentActivity.contains("Preference"))) {
      String lowerClicked = clickedText.toLowerCase(Locale.ROOT);
      for (String blockedEngineName : SearchEngineCatalog.getBlockedEnginePickerNames(this)) {
        if (containsWholePhrase(lowerClicked, blockedEngineName)) {
          hit = new String[] {blockedEngineName, "search"};
          break;
        }
      }
    }
    if (hit == null) {
      return false;
    }
    Log.i(TAG, "Preemptive click block (" + hit[1] + "): " + hit[0]);
    triggerSmartExit(pkg, "Blocked content tapped", hit[0], true);
    return true;
  }

  private static boolean isRestrictedInAppFeatureRule(String matchedRule) {
    if (TextUtils.isEmpty(matchedRule)) {
      return false;
    }
    return "shorts".equals(matchedRule)
        || "reels".equals(matchedRule)
        || "in_app_webview".equals(matchedRule)
        || "in_app_browser".equals(matchedRule)
        || "assistant_search".equals(matchedRule)
        || "instant_app".equals(matchedRule)
        || "youtube_settings".equals(matchedRule);
  }

  private void triggerSmartExit(String pkg, String reasonToast, String matchedRule) {
    triggerSmartExit(pkg, reasonToast, matchedRule, false);
  }

  private void triggerSmartExit(
      String pkg, String reasonToast, String matchedRule, boolean forceHome) {
    triggerSmartExit(pkg, reasonToast, matchedRule, forceHome, /* isTrapPenalty= */ false);
  }

  private void triggerSmartExit(
      String pkg,
      String reasonToast,
      String matchedRule,
      boolean forceHome,
      boolean isTrapPenalty) {
    Log.i(
        TAG,
        "TRIGGER_SMART_EXIT: pkg="
            + pkg
            + ", reason="
            + reasonToast
            + ", matchedRule="
            + matchedRule
            + ", forceHome="
            + forceHome
            + ", isTrapPenalty="
            + isTrapPenalty);
    long now = System.currentTimeMillis();
    boolean isBrowser = isBrowserPackage(pkg);
    boolean isInAppFeature = isRestrictedInAppFeatureRule(matchedRule);

    // Non-browser immediate overlay protection for in-app features (Reels, Shorts, Assistant)
    // or anti-tamper / trap box enforcement requiring immediate ejection:
    if (!isBrowser) {
      if (forceHome || isTrapPenalty) {
        if (!TextUtils.isEmpty(pkg) && !isSettingsPackage(pkg)) {
          mLockoutEvacuatePackage = pkg;
        }
        showSettingsLockoutOverlay(
            reasonToast, /* evacuateToHome= */ true, /* firstAttemptCooldownMs= */ 0L, isTrapPenalty);
      } else if (isInAppFeature) {
        showSettingsLockoutOverlay(
            reasonToast,
            /* evacuateToHome= */ false,
            /* firstAttemptCooldownMs= */ 0L,
            /* isTrapPenalty= */ false);
      }
    }

    if (now - mLastBackActionMillis < MIN_BACK_ACTION_INTERVAL_MS) {
      return;
    }
    if (TextUtils.equals(pkg, mLastBlockedPackage) && (now - mLastBackActionMillis) < ESCALATE_TO_HOME_WINDOW_MS) {
      mConsecutiveBlocksInPackage++;
    } else {
      mLastBlockedPackage = pkg;
      mConsecutiveBlocksInPackage = 1;
    }
    mLastBackActionMillis = now;

    if (isBrowser) {
      // Browser Webpage Shield:
      // 1st hit: step Back out of the dirty history entry and replace tab with about:blank while
      // holding the mandatory Block Page countdown so fast Back-taps cannot slip straight back onto it.
      // 2nd+ hit within ESCALATE_TO_HOME_WINDOW_MS (20s) OR an Orange Trap tap: evacuate straight to Home + mandatory increasing wait!
      if (mConsecutiveBlocksInPackage >= 2 || isTrapPenalty) {
        performGlobalAction(GLOBAL_ACTION_BACK);
        performGlobalAction(GLOBAL_ACTION_HOME);
        mLockoutEvacuatePackage = pkg != null ? pkg : "";
        showSettingsLockoutOverlay(
            reasonToast,
            /* evacuateToHome= */ true,
            /* firstAttemptCooldownMs= */ 0L,
            isTrapPenalty);
      } else {
        performGlobalAction(GLOBAL_ACTION_BACK);
        redirectToCleanTab(pkg);
        showSettingsLockoutOverlay(
            reasonToast,
            /* evacuateToHome= */ false,
            /* firstAttemptCooldownMs= */ 0L,
            /* isTrapPenalty= */ false);
      }
    } else if (forceHome || isTrapPenalty) {
      performGlobalAction(GLOBAL_ACTION_BACK);
      performGlobalAction(GLOBAL_ACTION_HOME);
      mConsecutiveBlocksInPackage = 0;
    } else if (mConsecutiveBlocksInPackage >= 2) {
      // Tier 3 Escalation: 2nd+ consecutive keyword block activates the full-screen overlay + Home evacuation
      if (!TextUtils.isEmpty(pkg) && !isSettingsPackage(pkg)) {
        mLockoutEvacuatePackage = pkg;
      }
      showSettingsLockoutOverlay(
          reasonToast,
          /* evacuateToHome= */ true,
          /* firstAttemptCooldownMs= */ 0L,
          /* isTrapPenalty= */ false);
      performGlobalAction(GLOBAL_ACTION_BACK);
      performGlobalAction(GLOBAL_ACTION_HOME);
      mConsecutiveBlocksInPackage = 0;
    } else {
      performGlobalAction(GLOBAL_ACTION_BACK);
    }

    SelfControlManager.logBlockedEvent(this, pkg, reasonToast, matchedRule);
    showBlockToast(reasonToast, matchedRule);
  }

  private void redirectToCleanTab(String pkg) {
    if (TextUtils.isEmpty(pkg)) {
      return;
    }
    try {
      Intent cleanTab = new Intent(Intent.ACTION_VIEW, Uri.parse("about:blank"));
      cleanTab.setPackage(pkg);
      cleanTab.putExtra("com.android.browser.application_id", pkg);
      cleanTab.putExtra("create_new_tab", false);
      cleanTab.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
      startActivity(cleanTab);
      Log.i(TAG, "Redirected blocked browser tab to about:blank in " + pkg);
    } catch (Exception e) {
      Log.w(TAG, "Failed launching clean tab in " + pkg + ", falling back to BACK", e);
      performGlobalAction(GLOBAL_ACTION_BACK);
    }
  }

  private void showBlockToast(String reasonToast, String matchedRule) {
    int toastMode = SelfControlManager.getScreenBlockToastMode(this);
    if (toastMode == SelfControlManager.TOAST_MODE_SILENT) {
      return;
    } else if (toastMode == SelfControlManager.TOAST_MODE_CHECK_LOGS) {
      Toast.makeText(getApplicationContext(), "Restricted by Device Policy", Toast.LENGTH_SHORT).show();
    } else if (toastMode == SelfControlManager.TOAST_MODE_CUSTOM) {
      String custom = SelfControlManager.getCustomToastMessage(this);
      String msg = TextUtils.isEmpty(custom) ? "Restricted by Device Policy" : custom;
      Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    } else if (toastMode == SelfControlManager.TOAST_MODE_DISCREET) {
      Toast.makeText(getApplicationContext(), "Restricted by Device Policy", Toast.LENGTH_SHORT).show();
    } else {
      String masked = maskRule(matchedRule);
      String msg = TextUtils.isEmpty(masked) ? reasonToast : (reasonToast + " [" + masked + "]");
      Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }
  }

  private static String maskRule(String rule) {
    if (TextUtils.isEmpty(rule)) {
      return "";
    }
    if (rule.length() <= 2) {
      return rule;
    }
    return rule.substring(0, 2) + "***";
  }

  // =========================================================================
  // Custom UI Button / Switch / Element Blocker Engine & Tap Capture
  // =========================================================================

  private List<SelfControlManager.CustomElementRule> getActiveCustomRulesForPackage(String pkg) {
    if (TextUtils.isEmpty(pkg)) {
      return Collections.emptyList();
    }
    String raw = SelfControlManager.getCustomElementRulesRaw(this);
    if (!TextUtils.equals(raw, sCachedCustomRulesRaw)) {
      sCachedCustomRulesRaw = raw;
      Map<String, List<SelfControlManager.CustomElementRule>> byPkg = new HashMap<>();
      List<SelfControlManager.CustomElementRule> wildcards = new ArrayList<>();
      for (SelfControlManager.CustomElementRule r :
          SelfControlManager.parseCustomElementRulesJson(raw)) {
        if (!r.enabled || !r.isSafeAndValid()) {
          continue;
        }
        if ("*".equals(r.targetPackage)) {
          wildcards.add(r);
        } else {
          List<SelfControlManager.CustomElementRule> list = byPkg.get(r.targetPackage);
          if (list == null) {
            list = new ArrayList<>();
            byPkg.put(r.targetPackage, list);
          }
          list.add(r);
        }
      }
      sCachedCustomRulesByPkg = byPkg;
      sCachedCustomWildcardRules = wildcards;
    }
    String lowerPkg = pkg.toLowerCase(Locale.ROOT);
    List<SelfControlManager.CustomElementRule> pkgList = sCachedCustomRulesByPkg.get(lowerPkg);
    if ((pkgList == null || pkgList.isEmpty()) && sCachedCustomWildcardRules.isEmpty()) {
      return Collections.emptyList();
    }
    long now = System.currentTimeMillis();
    List<SelfControlManager.CustomElementRule> active = new ArrayList<>();
    if (pkgList != null) {
      for (SelfControlManager.CustomElementRule r : pkgList) {
        if (r.isEffectiveNow(now)) {
          active.add(r);
        }
      }
    }
    for (SelfControlManager.CustomElementRule r : sCachedCustomWildcardRules) {
      if (r.isEffectiveNow(now)) {
        active.add(r);
      }
    }
    return active;
  }

  private boolean hasActiveShieldRulesForPackage(String pkg) {
    if (isProtectedSettingsOrSystemUiPackage(pkg)) {
      return true;
    }
    for (SelfControlManager.CustomElementRule r : getActiveCustomRulesForPackage(pkg)) {
      if (shouldOverlayElementRule(r)) {
        return true;
      }
    }
    return false;
  }

  private static boolean shouldOverlayElementRule(SelfControlManager.CustomElementRule rule) {
    if (rule == null) {
      return false;
    }
    return SelfControlManager.isElementShieldAction(rule.action)
        || SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH.equals(rule.action);
  }

  JSONObject buildCapturedElementJson(
      AccessibilityNodeInfo src, String eventPkg, String browserHost) {
    JSONObject captured = new JSONObject();
    if (src == null) {
      return captured;
    }
    try {
      String vid = src.getViewIdResourceName() != null ? src.getViewIdResourceName().trim() : "";
      String text =
          src.getText() != null ? collapseWhitespacePreservingCase(src.getText()) : "";
      String desc =
          src.getContentDescription() != null
              ? collapseWhitespacePreservingCase(src.getContentDescription())
              : "";
      if (text.isEmpty() && desc.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        CharSequence tip = src.getTooltipText();
        if (tip != null) {
          desc = collapseWhitespacePreservingCase(tip);
        }
      }
      String cls = src.getClassName() != null ? src.getClassName().toString() : "";

      boolean isCheckable = src.isCheckable();
      boolean isChecked = src.isChecked();
      String switchVid = isCheckable ? vid : "";
      if (!isCheckable) {
        AccessibilityNodeInfo switchChild = findFirstCheckableDescendant(src, 0);
        if (switchChild != null) {
          isCheckable = true;
          isChecked = switchChild.isChecked();
          if (switchChild.getViewIdResourceName() != null) {
            switchVid = switchChild.getViewIdResourceName().trim();
          }
          switchChild.recycle();
        }
      }

      AccessibilityNodeInfo rowContainer = findEnclosingListRowNode(src);
      String directClean;
      String rowPrimaryLabel = "";
      String effectiveVid = !switchVid.isEmpty() ? switchVid : vid;
      try {
        directClean = !text.isEmpty() ? text : desc;
        if (directClean.isEmpty()) {
          directClean = extractCleanPrimaryLabel(src, 80);
        } else {
          directClean = truncateAtWordBoundary(directClean, 80);
        }
        if (rowContainer != null) {
          rowPrimaryLabel = extractCleanPrimaryLabel(rowContainer, 80);
        }
      } finally {
        if (rowContainer != null) {
          rowContainer.recycle();
        }
      }

      String finalTextMatch;
      String finalRowContextText;
      if (isCheckable || cls.contains("Switch") || cls.contains("CheckBox")) {
        // Checkable controls (like Settings Switch rows) often leave text/desc empty on Switch itself
        // or duplicate the title across TextView + Switch.contentDescription. Anchor on rowContextText.
        String anchor = !rowPrimaryLabel.isEmpty() ? rowPrimaryLabel : directClean;
        if (!anchor.isEmpty() || effectiveVid.isEmpty()) {
          finalTextMatch = "";
          finalRowContextText = anchor;
        } else {
          finalTextMatch = directClean;
          finalRowContextText = "";
        }
      } else {
        finalTextMatch = directClean;
        // On webpages, surrounding clickable <div>s hold changing sibling text/ads; screenText
        // (host) + textMatch/viewId is more resilient than fragile rowContextText wrappers.
        if (!isWebContentNode(src, vid)
            && !rowPrimaryLabel.isEmpty()
            && !rowPrimaryLabel.equalsIgnoreCase(directClean)
            && !directClean
                .toLowerCase(Locale.ROOT)
                .contains(rowPrimaryLabel.toLowerCase(Locale.ROOT))) {
          finalRowContextText = rowPrimaryLabel;
        } else {
          finalRowContextText = "";
        }
      }

      boolean isWebNode = isWebContentNode(src, vid);
      String storedVid = effectiveVid;
      String droppedDynamicDomId = "";
      if (isWebNode
          && !storedVid.isEmpty()
          && !finalTextMatch.isEmpty()
          && isLikelyEphemeralDomId(storedVid)) {
        droppedDynamicDomId = storedVid;
        storedVid = "";
      }

      String suggestedAction =
          isCheckable
              ? (isChecked
                  ? SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON
                  : SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_OFF)
              : SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH;
      String labelSource =
          !rowPrimaryLabel.isEmpty()
              ? rowPrimaryLabel
              : (!finalTextMatch.isEmpty()
                  ? finalTextMatch
                  : (!storedVid.isEmpty() ? storedVid : cls));
      String label = truncateAtWordBoundary(labelSource, 60);

      captured.put("name", label);
      captured.put("targetPackage", eventPkg != null ? eventPkg : "");
      captured.put("viewId", storedVid);
      captured.put("textMatch", finalTextMatch);
      captured.put("rowContextText", finalRowContextText);
      if (!droppedDynamicDomId.isEmpty()) {
        captured.put("droppedDynamicDomId", droppedDynamicDomId);
      }
      if (browserHost != null && !browserHost.isEmpty() && isWebNode) {
        captured.put("screenText", browserHost);
      }
      captured.put("action", suggestedAction);
      captured.put("checkable", isCheckable);
      captured.put("checked", isChecked);
      captured.put("className", cls);
    } catch (Throwable t) {
      Log.w(TAG, "Error building captured JSON", t);
    }
    return captured;
  }

  boolean applyPickerPreviewRuleAndRefresh(SelfControlManager.CustomElementRule previewRule) {
    if (previewRule == null || !previewRule.isSafeAndValid()) {
      return false;
    }
    List<SelfControlManager.CustomElementRule> list =
        new ArrayList<>(SelfControlManager.getCustomElementRules(this));
    list.add(previewRule);
    String json = SelfControlManager.serializeCustomElementRules(list);
    SelfControlManager.setCustomElementRulesDirect(this, json);
    if (!TextUtils.isEmpty(previewRule.targetPackage)) {
      mCurrentPackage = previewRule.targetPackage;
      if (!previewRule.screenText.isEmpty() && isBrowserPackage(previewRule.targetPackage)) {
        mLastKnownBrowserPkg = previewRule.targetPackage;
        mLastKnownBrowserHost = previewRule.screenText;
        mLastKnownBrowserHostUpdatedMs = System.currentTimeMillis();
        mLastKnownBrowserUrl = "";
        mLastKnownBrowserUrlUpdatedMs = 0L;
      }
    }
    Toast.makeText(
            getApplicationContext(),
            "🧪 5-min test active for \"" + previewRule.name + "\"!",
            Toast.LENGTH_SHORT)
        .show();
    Runnable refreshPreview =
        () -> {
          AccessibilityNodeInfo root = getRootInActiveWindow();
          if (root != null) {
            try {
              String rootPkg =
                  root.getPackageName() != null ? root.getPackageName().toString() : "";
              if (!TextUtils.isEmpty(rootPkg)) {
                evaluateCustomElementRulesOnWindow(root, rootPkg);
              }
            } finally {
              root.recycle();
            }
          }
        };
    Handler h = getLockoutHandler();
    h.postDelayed(refreshPreview, 50L);
    h.postDelayed(refreshPreview, 220L);
    return true;
  }

  void openCoreDpcElementReview(JSONObject captured) {
    if (captured != null) {
      SelfControlManager.setLastCapturedElementJson(this, captured.toString());
    }
    Intent i = new Intent(this, com.afwsamples.testdpc.PolicyManagementActivity.class);
    i.addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    i.putExtra(SelfControlManager.EXTRA_OPEN_CUSTOM_ELEMENT_REVIEW, true);
    try {
      startActivity(i);
    } catch (Throwable t) {
      Log.w(TAG, "Failed launching CoreDPC review screen", t);
    }
  }

  private static String extractEventTextLower(AccessibilityEvent event) {
    if (event == null) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    if (event.getText() != null) {
      for (CharSequence cs : event.getText()) {
        if (!TextUtils.isEmpty(cs)) {
          if (sb.length() > 0) {
            sb.append(' ');
          }
          sb.append(cs);
        }
      }
    }
    CharSequence desc = event.getContentDescription();
    if (!TextUtils.isEmpty(desc)) {
      if (sb.length() > 0) {
        sb.append(' ');
      }
      sb.append(desc);
    }
    return sb.toString().toLowerCase(Locale.ROOT).trim();
  }

  private boolean handleCustomElementClick(AccessibilityEvent event, String pkg) {
    List<SelfControlManager.CustomElementRule> rules = getActiveCustomRulesForPackage(pkg);
    if (rules.isEmpty()) {
      return false;
    }
    String eventText = extractEventTextLower(event);
    AccessibilityNodeInfo src = event.getSource();
    if (src == null && eventText.isEmpty()) {
      return false;
    }
    try {
      String rowContext = src != null ? extractRowContextText(src) : "";
      String directAndChildText = src != null ? extractNodeAndChildTextsLower(src) : "";
      if (directAndChildText.isEmpty()) {
        directAndChildText = eventText;
      }
      String vid =
          (src != null && src.getViewIdResourceName() != null)
              ? src.getViewIdResourceName().toLowerCase(Locale.ROOT).trim()
              : "";
      String parentVid = "";
      if (src != null) {
        AccessibilityNodeInfo parentNode = src.getParent();
        if (parentNode != null) {
          try {
            if (parentNode.getViewIdResourceName() != null) {
              parentVid = parentNode.getViewIdResourceName().toLowerCase(Locale.ROOT).trim();
            }
          } finally {
            parentNode.recycle();
          }
        }
      }

      // Also check child checkable node's viewId if a row container wrapping a switch was tapped
      String childCheckableVid = "";
      AccessibilityNodeInfo childCheckable =
          (src == null || src.isCheckable()) ? null : findFirstCheckableDescendant(src, 0);
      if (childCheckable != null) {
        if (childCheckable.getViewIdResourceName() != null) {
          childCheckableVid = childCheckable.getViewIdResourceName().toLowerCase(Locale.ROOT).trim();
        }
        childCheckable.recycle();
      }

      String lazyScreenText = null;
      for (SelfControlManager.CustomElementRule rule : rules) {
        if (!rule.screenText.isEmpty() && lazyScreenText == null) {
          AccessibilityNodeInfo root = getRootInActiveWindow();
          if (root != null) {
            try {
              lazyScreenText = buildScreenTextLowerIfNeeded(root, rules, pkg);
            } finally {
              root.recycle();
            }
          } else if (TextUtils.equals(pkg, mCachedScrollScreenTextPkg)) {
            lazyScreenText = mCachedScrollScreenText;
          } else {
            lazyScreenText = "";
          }
        }
        if (!rule.screenText.isEmpty()
            && (lazyScreenText == null || !lazyScreenText.contains(rule.screenText))) {
          continue;
        }

        if (src == null && (!rule.viewId.isEmpty() || !rule.rowContextText.isEmpty() || rule.textMatch.isEmpty())) {
          continue;
        }

        boolean matchedVid =
            rule.viewId.isEmpty()
                || matchesViewIdSpec(vid, rule.viewId)
                || (!parentVid.isEmpty() && matchesViewIdSpec(parentVid, rule.viewId))
                || (!childCheckableVid.isEmpty()
                    && matchesViewIdSpec(childCheckableVid, rule.viewId))
                || (src != null && subtreeHasMatchingViewId(src, rule.viewId, dmMaxRowHeightPx()));
        if (!matchedVid) {
          continue;
        }
        String collapsedDirect = collapseWhitespaceLower(directAndChildText);
        String collapsedRow = collapseWhitespaceLower(rowContext);
        if (!rule.textMatch.isEmpty()
            && !collapsedDirect.contains(rule.textMatch)
            && !collapsedRow.contains(rule.textMatch)) {
          continue;
        }
        if (!rule.rowContextText.isEmpty()
            && !collapsedRow.contains(rule.rowContextText)
            && !collapsedDirect.contains(rule.rowContextText)) {
          continue;
        }

        // Match confirmed!
        Boolean wantOn = SelfControlManager.getElementDesiredSwitchState(rule.action);
        if (wantOn != null) {
          scheduleCustomSwitchCheckAndRevert(pkg, rule, wantOn);
          return false;
        }

        boolean isTrapPenalty =
            SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH.equals(rule.action);
        String msgPrefix =
            isTrapPenalty ? "\uD83D\uDFE0 Trap Box triggered: " : "Protected control: ";
        Log.i(TAG, "Custom element click blocked: " + rule.name + " in " + pkg);
        SelfControlManager.logBlockedEvent(
            this,
            pkg,
            (isTrapPenalty ? "Orange Trap Box triggered: " : "Protected control blocked: ")
                + rule.name,
            rule.id);
        if (isSettingsPackage(pkg)) {
          triggerHardenedSettingsLockout(null, msgPrefix + rule.name, rule.id, isTrapPenalty);
        } else {
          triggerSmartExit(pkg, msgPrefix + rule.name, rule.id, true, isTrapPenalty);
        }
        return true;
      }
      return false;
    } finally {
      if (src != null) {
        src.recycle();
      }
    }
  }

  private void scheduleCustomSwitchCheckAndRevert(
      String pkg, SelfControlManager.CustomElementRule rule, boolean wantOn) {
    final List<SelfControlManager.CustomElementRule> singleRuleList =
        java.util.Collections.singletonList(rule);
    Runnable revertCheck =
        () -> {
          AccessibilityNodeInfo root = getRootInActiveWindow();
          if (root == null) {
            return;
          }
          try {
            String rootPkg =
                root.getPackageName() != null ? root.getPackageName().toString() : "";
            if (!TextUtils.equals(pkg, rootPkg)) {
              return;
            }
            if (!rule.screenText.isEmpty()) {
              String scrText = buildScreenTextLowerIfNeeded(root, singleRuleList, pkg);
              if (scrText == null || !scrText.contains(rule.screenText)) {
                return;
              }
            }
            List<AccessibilityNodeInfo> matches = findMatchingNodesForRule(root, rule, null);
            try {
              for (AccessibilityNodeInfo m : matches) {
                if (m.isCheckable()) {
                  if (m.isChecked() != wantOn) {
                    enforceSwitchStateIfNeeded(m, pkg, rule, wantOn);
                  }
                } else {
                  AccessibilityNodeInfo childSw = findFirstCheckableDescendant(m, 0);
                  if (childSw != null) {
                    try {
                      if (childSw.isChecked() != wantOn) {
                        enforceSwitchStateIfNeeded(childSw, pkg, rule, wantOn);
                      }
                    } finally {
                      childSw.recycle();
                    }
                  }
                }
              }
            } finally {
              recycleNodeList(matches, null);
            }
          } finally {
            root.recycle();
          }
        };
    Handler h = getLockoutHandler();
    h.postDelayed(revertCheck, 45L);
    h.postDelayed(revertCheck, 160L);
    h.postDelayed(revertCheck, 380L);
  }

  private int dmMaxRowHeightPx() {
    return dpToPx(160);
  }

  private static boolean subtreeHasMatchingViewId(
      AccessibilityNodeInfo node, String specLower, int maxHeightPx) {
    if (node == null || TextUtils.isEmpty(specLower)) {
      return false;
    }
    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    if (bounds.height() > maxHeightPx) {
      return false;
    }
    return subtreeHasMatchingViewIdDfs(node, specLower, 0, new int[] {0});
  }

  private static boolean subtreeHasMatchingViewIdDfs(
      AccessibilityNodeInfo node, String specLower, int depth, int[] visited) {
    if (node == null || depth > 3 || visited[0] > 14) {
      return false;
    }
    visited[0]++;
    if (depth > 0) {
      String childVid =
          node.getViewIdResourceName() != null
              ? node.getViewIdResourceName().toLowerCase(Locale.ROOT).trim()
              : "";
      if (!childVid.isEmpty() && matchesViewIdSpec(childVid, specLower)) {
        return true;
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 8; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          if (subtreeHasMatchingViewIdDfs(c, specLower, depth + 1, visited)) {
            return true;
          }
        } finally {
          c.recycle();
        }
      }
    }
    return false;
  }

  private boolean evaluateCustomElementRulesOnWindow(AccessibilityNodeInfo root, String pkg) {
    return evaluateCustomElementRulesOnWindow(root, pkg, false, true);
  }

  private boolean evaluateCustomElementRulesOnWindow(
      AccessibilityNodeInfo root, String pkg, boolean lightweightScrollSync) {
    return evaluateCustomElementRulesOnWindow(root, pkg, lightweightScrollSync, true);
  }

  private boolean evaluateCustomElementRulesOnWindow(
      AccessibilityNodeInfo root,
      String pkg,
      boolean lightweightScrollSync,
      boolean isActiveWindow) {
    if (mSmartPicker != null && mSmartPicker.isActive()) {
      dismissBrowserScrollSyncCurtain();
      dismissMicroShieldOverlays();
      return false;
    }
    List<SelfControlManager.CustomElementRule> rules = getActiveCustomRulesForPackage(pkg);
    boolean isProtectedSurface = isProtectedSettingsOrSystemUiPackage(pkg);
    if (rules.isEmpty() && !isProtectedSurface) {
      if (isActiveWindow && TextUtils.equals(pkg, mCurrentPackage)) {
        dismissBrowserScrollSyncCurtain();
        dismissMicroShieldOverlays();
      }
      return false;
    }

    long nowMs = System.currentTimeMillis();
    if (isBrowserPackage(pkg)) {
      if (!SelfControlManager.isBrowserScrollSyncLockEnabled(this)) {
        dismissBrowserScrollSyncCurtain();
      } else if (!lightweightScrollSync) {
        updateBrowserViewportBoundsIfNeeded(root, pkg, nowMs);
      }
    }
    String lazyScreenText = null;
    if (!rules.isEmpty()) {
      boolean inActiveScroll =
          !shouldRunFullSyncOnContentUpdate(
              nowMs, mLastNonSettingsScrollMillis, ACTIVE_SCROLL_SHIELD_WINDOW_MS);
      if (lightweightScrollSync
          && inActiveScroll
          && TextUtils.equals(pkg, mCachedScrollScreenTextPkg)
          && (nowMs - mCachedScrollScreenTextMillis) < 600L) {
        lazyScreenText = mCachedScrollScreenText;
      } else {
        lazyScreenText = buildScreenTextLowerIfNeeded(root, rules, pkg);
        if (lazyScreenText != null) {
          mCachedScrollScreenTextPkg = pkg != null ? pkg : "";
          mCachedScrollScreenText = lazyScreenText;
          mCachedScrollScreenTextMillis = nowMs;
        }
      }
    }

    List<Rect> shieldRects = new ArrayList<>();
    List<String> shieldLabels = new ArrayList<>();
    List<String> shieldRuleIds = new ArrayList<>();
    List<String> shieldActions = new ArrayList<>();

    Rect windowBounds = new Rect();
    root.getBoundsInScreen(windowBounds);
    DisplayMetrics dm = getResources().getDisplayMetrics();
    int screenW = dm.widthPixels;
    int screenH = dm.heightPixels;

    // Fast O(1) active-scroll tracking: refresh already-matched AccessibilityNodeInfos in place
    // (<1ms Binder call per slot, 0 tree walk) across both apps and Settings so overlays stay
    // pinned smoothly during scrolls and flings.
    boolean settingsSafePassActive =
        isProtectedSurface && SelfControlManager.isSafeSpecialPermissionPassActive(this);
    if (lightweightScrollSync
        && !settingsSafePassActive
        && !mCachedShieldNodes.isEmpty()
        && TextUtils.equals(pkg, mCachedShieldPkg)
        && TextUtils.equals(pkg, mCurrentPackage)) {
      boolean anyRefreshFailed = false;
      Rect prevNodeRect = new Rect();
      Rect newNodeRect = new Rect();
      for (int i = 0; i < mCachedShieldNodes.size(); i++) {
        AccessibilityNodeInfo cached = mCachedShieldNodes.get(i);
        SelfControlManager.CustomElementRule cRule = mCachedShieldRules.get(i);
        if (cached == null) {
          anyRefreshFailed = true;
          continue;
        }
        if (i == 0) {
          cached.getBoundsInScreen(prevNodeRect);
        }
        if (!cached.refresh()) {
          anyRefreshFailed = true;
          continue;
        }
        if (i == 0) {
          cached.getBoundsInScreen(newNodeRect);
          if (!prevNodeRect.isEmpty() && !newNodeRect.isEmpty()) {
            int movedDir =
                detectScrollElementDirection(
                    0, -1, -1, newNodeRect.centerY(), prevNodeRect.centerY());
            if (movedDir != 0) {
              if (isProtectedSurface) {
                mLastSettingsScrollDir = movedDir;
              } else {
                mLastNonSettingsScrollDir = movedDir;
              }
            }
          }
        }
        if (!cRule.screenText.isEmpty()
            && (lazyScreenText == null || !lazyScreenText.contains(cRule.screenText))) {
          continue;
        }
        if (!cached.isVisibleToUser()) {
          continue;
        }
        Rect r = computeShieldRectForNode(cached, cRule, windowBounds, screenW, screenH);
        if (r != null) {
          shieldRects.add(r);
          String lbl = i < mCachedShieldLabels.size() ? mCachedShieldLabels.get(i) : cRule.name;
          String rId = i < mCachedShieldRuleIds.size() ? mCachedShieldRuleIds.get(i) : cRule.id;
          shieldLabels.add(lbl);
          shieldRuleIds.add(rId);
          shieldActions.add(cRule.action);
        }
      }
      if (!anyRefreshFailed && !shieldRects.isEmpty()) {
        long nowSyncMs = System.currentTimeMillis();
        mLastShieldSyncMillis = nowSyncMs;
        mPendingSnapshotVerifyPkg = "";
        mPendingSnapshotVerifyUntilMs = 0L;
        if (isBrowserPackage(pkg)) {
          mLastMatchedBrowserShieldPkg = pkg;
          mLastMatchedBrowserShieldHost = mLastKnownBrowserHost != null ? mLastKnownBrowserHost : "";
          mLastMatchedBrowserShieldMs = nowSyncMs;
        }
        syncMicroShieldOverlays(shieldRects, shieldLabels, shieldRuleIds, shieldActions, false);
        return false;
      }
      // If cached nodes disappeared or moved offscreen, fall through to re-scan newly visible nodes.
      shieldRects.clear();
      shieldLabels.clear();
      shieldRuleIds.clear();
      shieldActions.clear();
      clearCachedShieldNodes();
    }

    List<AccessibilityNodeInfo> freshCachedNodes = new ArrayList<>(MAX_MICRO_SHIELD_SLOTS);
    List<SelfControlManager.CustomElementRule> freshCachedRules =
        new ArrayList<>(MAX_MICRO_SHIELD_SLOTS);
    List<String> freshCachedRuleIds = new ArrayList<>(MAX_MICRO_SHIELD_SLOTS);
    List<String> freshCachedLabels = new ArrayList<>(MAX_MICRO_SHIELD_SLOTS);

    for (SelfControlManager.CustomElementRule rule : rules) {
      if (!rule.screenText.isEmpty()
          && (lazyScreenText == null || !lazyScreenText.contains(rule.screenText))) {
        continue;
      }

      List<AccessibilityNodeInfo> matches =
          findMatchingNodesForRule(root, rule, lazyScreenText, !lightweightScrollSync);
      try {
        boolean isAutoPageBlock =
            SelfControlManager.isElementAutoPageBlockAction(rule.action);
        if (isAutoPageBlock
            && !matches.isEmpty()
            && !(isProtectedSurface && settingsSafePassActive)) {
          if (freshCachedNodes != null) {
            recycleNodeList(freshCachedNodes, null);
          }
          triggerAutoWholePageBlockFromElement(root, pkg, rule);
          return true;
        }
        Boolean wantOn = SelfControlManager.getElementDesiredSwitchState(rule.action);
        boolean wantShield = shouldOverlayElementRule(rule);
        for (AccessibilityNodeInfo match : matches) {
          if (wantOn != null) {
            enforceSwitchOnMatchedNodeOrChild(match, pkg, rule, wantOn);
          }
          if (wantShield && shieldRects.size() < MAX_MICRO_SHIELD_SLOTS) {
            Rect r = computeShieldRectForNode(match, rule, windowBounds, screenW, screenH);
            if (r != null) {
              shieldRects.add(r);
              shieldLabels.add(rule.name);
              shieldRuleIds.add(rule.id);
              shieldActions.add(rule.action);
              if (freshCachedNodes != null && freshCachedNodes.size() < MAX_MICRO_SHIELD_SLOTS) {
                freshCachedNodes.add(AccessibilityNodeInfo.obtain(match));
                freshCachedRules.add(rule);
                freshCachedRuleIds.add(rule.id);
                freshCachedLabels.add(rule.name);
              }
            }
          }
        }
      } finally {
        recycleNodeList(matches, null);
      }
    }

    if (isProtectedSurface && shieldRects.size() < MAX_MICRO_SHIELD_SLOTS) {
      collectProtectedAppsSettingsShieldsAndLocks(
          root,
          pkg,
          isActiveWindow,
          shieldRects,
          shieldLabels,
          shieldRuleIds,
          shieldActions,
          freshCachedNodes,
          freshCachedRules,
          freshCachedRuleIds,
          freshCachedLabels,
          windowBounds,
          screenW,
          screenH);
    }

    if (isActiveWindow && TextUtils.equals(pkg, mCurrentPackage)) {
      long nowDoneMs = System.currentTimeMillis();
      mLastShieldSyncMillis = nowDoneMs;
      // Anti-flicker fallback: if a full scan momentarily returned 0 rects on the same package
      // while previously cached shield nodes are still attached and visible on screen, keep them!
      if (shieldRects.isEmpty()
          && !settingsSafePassActive
          && !mCachedShieldNodes.isEmpty()
          && TextUtils.equals(pkg, mCachedShieldPkg)
          && (!isProtectedSurface
              || !TextUtils.isEmpty(mActiveProtectedAppInfoPkg)
              || "com.samsung.accessibility".equals(pkg))) {
        for (int i = 0; i < mCachedShieldNodes.size(); i++) {
          AccessibilityNodeInfo cached = mCachedShieldNodes.get(i);
          SelfControlManager.CustomElementRule cRule = mCachedShieldRules.get(i);
          if (cached == null || !cached.refresh() || !cached.isVisibleToUser()) {
            continue;
          }
          Rect r = computeShieldRectForNode(cached, cRule, windowBounds, screenW, screenH);
          if (r != null) {
            shieldRects.add(r);
            String lbl = i < mCachedShieldLabels.size() ? mCachedShieldLabels.get(i) : cRule.name;
            String rId = i < mCachedShieldRuleIds.size() ? mCachedShieldRuleIds.get(i) : cRule.id;
            shieldLabels.add(lbl);
            shieldRuleIds.add(rId);
            shieldActions.add(cRule.action);
            if (freshCachedNodes != null && freshCachedNodes.size() < MAX_MICRO_SHIELD_SLOTS) {
              freshCachedNodes.add(AccessibilityNodeInfo.obtain(cached));
              freshCachedRules.add(cRule);
              freshCachedRuleIds.add(rId);
              freshCachedLabels.add(lbl);
            }
          }
        }
      }
      if (freshCachedNodes != null) {
        clearCachedShieldNodes();
        if (!freshCachedNodes.isEmpty()) {
          mCachedShieldNodes.addAll(freshCachedNodes);
          mCachedShieldRules.addAll(freshCachedRules);
          mCachedShieldRuleIds.addAll(freshCachedRuleIds);
          mCachedShieldLabels.addAll(freshCachedLabels);
          mCachedShieldPkg = pkg != null ? pkg : "";
        }
      }
      if (shieldRects.isEmpty()) {
        boolean holdPendingSnapshot =
            TextUtils.equals(pkg, mPendingSnapshotVerifyPkg)
                && nowDoneMs < mPendingSnapshotVerifyUntilMs
                && (!isProtectedSurface || !TextUtils.isEmpty(mActiveProtectedAppInfoPkg))
                && hasAttachedMicroShields();
        // Do not wipe currently visible overlays during a mid-scroll lightweight scan or a
        // mid-animation window switch restore before the full pass finishes.
        if (!holdPendingSnapshot && (!lightweightScrollSync || !hasAttachedMicroShields())) {
          mPendingSnapshotVerifyPkg = "";
          mPendingSnapshotVerifyUntilMs = 0L;
          dismissMicroShieldOverlays();
        }
      } else {
        mPendingSnapshotVerifyPkg = "";
        mPendingSnapshotVerifyUntilMs = 0L;
        if (isBrowserPackage(pkg)) {
          mLastMatchedBrowserShieldPkg = pkg;
          mLastMatchedBrowserShieldHost = mLastKnownBrowserHost != null ? mLastKnownBrowserHost : "";
          mLastMatchedBrowserShieldMs = nowDoneMs;
        }
        syncMicroShieldOverlays(shieldRects, shieldLabels, shieldRuleIds, shieldActions, false);
      }
    } else {
      if (freshCachedNodes != null) {
        recycleNodeList(freshCachedNodes, null);
      }
      // Split-screen companion pane: apply non-empty shields from another package without
      // clearing the active window's cached state when empty.
      if (!isActiveWindow
          && !shieldRects.isEmpty()
          && !TextUtils.equals(pkg, mCurrentPackage)) {
        syncMicroShieldOverlays(shieldRects, shieldLabels, shieldRuleIds, shieldActions, false);
      }
    }
    return false;
  }

  private void triggerAutoWholePageBlockFromElement(
      AccessibilityNodeInfo root, String pkg, SelfControlManager.CustomElementRule rule) {
    dismissBrowserScrollSyncCurtain();
    dismissMicroShieldOverlays();
    boolean hardHome =
        SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_HOME.equals(rule.action);
    if (isSettingsPackage(pkg)) {
      if (hardHome) {
        triggerHardenedSettingsLockout(root, "Whole page blocked: " + rule.name, rule.id);
      } else {
        triggerGentleSubscreenBackLockout("Whole page blocked: " + rule.name, rule.id);
      }
      return;
    }
    if (hardHome) {
      long now = System.currentTimeMillis();
      if (now - mLastBackActionMillis >= MIN_BACK_ACTION_INTERVAL_MS) {
        mLastBackActionMillis = now;
        mLockoutEvacuatePackage = pkg != null ? pkg : "";
        performGlobalAction(GLOBAL_ACTION_BACK);
        performGlobalAction(GLOBAL_ACTION_HOME);
        showSettingsLockoutOverlay(
            "Whole page blocked: " + rule.name,
            /* evacuateToHome= */ true,
            /* firstAttemptCooldownMs= */ 2500L);
        SelfControlManager.logBlockedEvent(
            this, pkg, "Whole page blocked (Hard Lockout): " + rule.name, rule.id);
        showBlockToast("Whole page blocked: " + rule.name, rule.id);
      }
      return;
    }
    mLockoutEvacuatePackage = "";
    triggerSmartExit(
        pkg,
        "Whole page blocked: " + rule.name,
        rule.id,
        /* forceHome= */ !isBrowserPackage(pkg));
  }

  private void enforceSwitchOnMatchedNodeOrChild(
      AccessibilityNodeInfo match,
      String pkg,
      SelfControlManager.CustomElementRule rule,
      boolean wantOn) {
    if (match.isCheckable()) {
      enforceSwitchStateIfNeeded(match, pkg, rule, wantOn);
      return;
    }
    AccessibilityNodeInfo childSw = findFirstCheckableDescendant(match, 0);
    if (childSw != null) {
      try {
        enforceSwitchStateIfNeeded(childSw, pkg, rule, wantOn);
      } finally {
        childSw.recycle();
      }
    }
  }

  private boolean isProtectedSettingsOrSystemUiPackage(String pkg) {
    return isSettingsPackage(pkg)
        || "android".equals(pkg)
        || pkg.contains("permissioncontroller")
        || pkg.contains("packageinstaller");
  }

  private boolean shouldPreserveActiveAppInfoOnPackage(String pkg) {
    return isProtectedSettingsOrSystemUiPackage(pkg)
        || shouldPreserveActiveAppInfoOnSystemPackage(pkg, getPackageName());
  }

  static boolean shouldPreserveActiveAppInfoOnSystemPackage(String pkg, String selfPkg) {
    if (pkg == null || pkg.isEmpty()) {
      return false;
    }
    return "com.android.systemui".equals(pkg)
        || "android".equals(pkg)
        || (selfPkg != null && selfPkg.equals(pkg))
        || pkg.contains("inputmethod")
        || pkg.contains("keyboard")
        || pkg.contains("launcher")
        || pkg.contains("cocktailbarservice");
  }

  private void clearActiveProtectedAppInfo() {
    mActiveProtectedAppInfoPkg = "";
    mActiveProtectedAppInfoLabel = "";
    mTentativeAppInfoUntilMs = 0L;
  }

  private String resolveAndUpdateActiveAppInfoTargetPkg(
      AccessibilityNodeInfo root,
      String toolbarTitleLower,
      String visibleScreenLower,
      boolean isEffectiveAppOverview,
      boolean isAppInfoScreen,
      boolean isStorageSubscreen,
      boolean isClearDataConfirm,
      boolean isBatterySubscreen,
      Map<String, Set<String>> labelsMap,
      int screenH,
      boolean canMutateStickyState) {
    if (isEffectiveAppOverview || "settings".equals(toolbarTitleLower)) {
      if (canMutateStickyState) {
        clearActiveProtectedAppInfo();
      }
      return "";
    }
    if (!isAppInfoScreen
        && !isStorageSubscreen
        && !isClearDataConfirm
        && !isBatterySubscreen) {
      if (canMutateStickyState) {
        if (shouldClearProtectedAppInfoForToolbarTitle(toolbarTitleLower)) {
          clearActiveProtectedAppInfo();
        } else if (mTentativeAppInfoUntilMs > 0L && System.currentTimeMillis() > mTentativeAppInfoUntilMs) {
          clearActiveProtectedAppInfo();
        }
      }
      return mActiveProtectedAppInfoPkg;
    }

    String headerLower = collectAppInfoHeaderTextLower(root, screenH);
    String matchedPkg = "";
    String matchedLabel = "";
    if (!headerLower.isEmpty() && labelsMap != null) {
      for (Map.Entry<String, Set<String>> entry : labelsMap.entrySet()) {
        for (String lbl : entry.getValue()) {
          if (matchesProtectedAppLabel(headerLower, lbl)) {
            matchedPkg = entry.getKey();
            matchedLabel = lbl;
            break;
          }
        }
        if (!matchedPkg.isEmpty()) {
          break;
        }
      }
    }

    // Fallback for deep OEM App Info layouts (e.g. Samsung One UI SplitPane/CollapsingToolbar)
    // where the header DFS budget didn't reach the app title node: scan full visibleScreen text.
    if (matchedPkg.isEmpty()
        && isAppInfoScreen
        && !TextUtils.isEmpty(visibleScreenLower)
        && labelsMap != null) {
      for (Map.Entry<String, Set<String>> entry : labelsMap.entrySet()) {
        for (String lbl : entry.getValue()) {
          if (lbl.length() >= 4 && containsWholePhrase(visibleScreenLower, lbl)) {
            matchedPkg = entry.getKey();
            matchedLabel = lbl;
            break;
          }
        }
        if (!matchedPkg.isEmpty()) {
          break;
        }
      }
    }

    if (!matchedPkg.isEmpty()) {
      if (canMutateStickyState) {
        mActiveProtectedAppInfoPkg = matchedPkg;
        mActiveProtectedAppInfoLabel = matchedLabel;
        mTentativeAppInfoUntilMs = 0L;
      }
      return matchedPkg;
    }

    // If an explicit app-entity header is visible at the top of App Info and did NOT match any
    // protected app, clear sticky state so an unprotected app never inherits previous shields.
    if (isAppInfoScreen && hasExplicitNonMatchingAppEntityHeader(root, screenH, labelsMap)) {
      if (canMutateStickyState) {
        clearActiveProtectedAppInfo();
      }
      return "";
    }
    // We confirmed this window IS App Info / Storage / Battery without a conflicting app header
    // (e.g. header scrolled off above viewport). Disarm the tentative deadline so switching apps
    // while scrolled down never drops shields after 500ms.
    if (canMutateStickyState && mTentativeAppInfoUntilMs > 0L) {
      mTentativeAppInfoUntilMs = 0L;
    }
    return mActiveProtectedAppInfoPkg;
  }

  private static int computeWindowTopRegionCutoffY(AccessibilityNodeInfo root, int screenH, float fraction) {
    if (root != null) {
      Rect winBounds = new Rect();
      root.getBoundsInScreen(winBounds);
      if (!winBounds.isEmpty() && winBounds.height() > 100) {
        return winBounds.top + Math.max(Math.round(winBounds.height() * fraction), 260);
      }
    }
    return screenH > 0 ? Math.max(dpToPxStaticFallback(screenH, fraction), 320) : 950;
  }

  private static String collectAppInfoHeaderTextLower(AccessibilityNodeInfo root, int screenH) {
    StringBuilder sb = new StringBuilder(192);
    collectTopHeadersDfs(root, 0, new int[] {0}, false, sb);
    int topCutoffY = computeWindowTopRegionCutoffY(root, screenH, 0.50f);
    collectAppInfoTopRegionDfs(root, 0, new int[] {0}, topCutoffY, sb);
    return sb.toString().toLowerCase(Locale.ROOT).trim();
  }

  private static int dpToPxStaticFallback(int screenH, float fraction) {
    return Math.round(screenH * fraction);
  }

  private static void collectAppInfoTopRegionDfs(
      AccessibilityNodeInfo node, int depth, int[] visited, int topCutoffY, StringBuilder sb) {
    if (node == null || depth > 18 || visited[0] > 300 || sb.length() > 700) {
      return;
    }
    visited[0]++;
    if (!node.isVisibleToUser() || node.isEditable()) {
      return;
    }
    CharSequence txt = node.getText();
    if (txt != null && txt.length() > 0) {
      Rect b = new Rect();
      node.getBoundsInScreen(b);
      if (b.bottom > 0 && b.top <= topCutoffY) {
        sb.append(txt).append(' ');
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 14; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          collectAppInfoTopRegionDfs(c, depth + 1, visited, topCutoffY, sb);
        } finally {
          c.recycle();
        }
      }
    }
  }

  private static boolean hasExplicitNonMatchingAppEntityHeader(
      AccessibilityNodeInfo root, int screenH, Map<String, Set<String>> labelsMap) {
    if (root == null) {
      return false;
    }
    int topCutoffY = computeWindowTopRegionCutoffY(root, screenH, 0.42f);
    List<AccessibilityNodeInfo> headerNodes = new ArrayList<>();
    findEntityHeaderTitleNodesDfs(root, 0, new int[] {0}, topCutoffY, headerNodes);
    try {
      for (AccessibilityNodeInfo h : headerNodes) {
        CharSequence t = h.getText();
        if (t == null) {
          continue;
        }
        String hl = t.toString().toLowerCase(Locale.ROOT).trim();
        if (hl.length() < 2
            || "app info".equals(hl)
            || "app details".equals(hl)
            || "storage".equals(hl)
            || "battery".equals(hl)
            || "installed".equals(hl)) {
          continue;
        }
        boolean matchesAnyProtected = false;
        if (labelsMap != null) {
          for (Set<String> lbls : labelsMap.values()) {
            for (String lbl : lbls) {
              if (matchesProtectedAppLabel(hl, lbl)) {
                matchesAnyProtected = true;
                break;
              }
            }
            if (matchesAnyProtected) {
              break;
            }
          }
        }
        if (!matchesAnyProtected) {
          return true;
        }
      }
      return false;
    } finally {
      recycleNodeList(headerNodes, null);
    }
  }

  private static void findEntityHeaderTitleNodesDfs(
      AccessibilityNodeInfo node,
      int depth,
      int[] visited,
      int topCutoffY,
      List<AccessibilityNodeInfo> out) {
    if (node == null || depth > 14 || visited[0] > 90 || out.size() >= 4) {
      return;
    }
    visited[0]++;
    if (!node.isVisibleToUser()) {
      return;
    }
    String vid = node.getViewIdResourceName() != null ? node.getViewIdResourceName() : "";
    if ((vid.contains("entity_header_title") || vid.endsWith(":id/app_name"))
        && node.getText() != null) {
      Rect b = new Rect();
      node.getBoundsInScreen(b);
      if (b.bottom > 0 && b.top <= topCutoffY) {
        out.add(AccessibilityNodeInfo.obtain(node));
        return;
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 14; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          findEntityHeaderTitleNodesDfs(c, depth + 1, visited, topCutoffY, out);
        } finally {
          c.recycle();
        }
      }
    }
  }

  private void collectProtectedAppsSettingsShieldsAndLocks(
      AccessibilityNodeInfo root,
      String pkg,
      boolean isActiveWindow,
      List<Rect> shieldRects,
      List<String> shieldLabels,
      List<String> shieldRuleIds,
      List<String> shieldActions,
      List<AccessibilityNodeInfo> freshCachedNodes,
      List<SelfControlManager.CustomElementRule> freshCachedRules,
      List<String> freshCachedRuleIds,
      List<String> freshCachedLabels,
      Rect windowBounds,
      int screenW,
      int screenH) {
    if (SelfControlManager.isSafeSpecialPermissionPassActive(this)) {
      return;
    }
    Set<String> companions = SelfControlManager.getExpandedProtectedCompanionPackages(this);
    Set<String> allProtectedTargets = new java.util.LinkedHashSet<>(companions);
    allProtectedTargets.add(getPackageName());
    Map<String, Set<String>> labelsMap = getCompanionLabelsCached(allProtectedTargets);
    if (labelsMap.isEmpty()) {
      return;
    }

    SettingsScreenInfo settingsInfo = collectSettingsScreenInfo(root, pkg, isActiveWindow);
    if (settingsInfo.isSearchScreen) {
      if (isActiveWindow) {
        clearActiveProtectedAppInfo();
      }
      return;
    }
    String headerLower = collectToolbarAndHeaderLower(root);
    boolean isA11yScreen =
        "com.samsung.accessibility".equals(pkg)
            || settingsInfo.hasInstalledA11yHeaderTitle
            || settingsInfo.toolbarTitle.contains("accessibility")
            || settingsInfo.toolbarTitle.contains("installed apps")
            || settingsInfo.toolbarTitle.contains("installed services")
            || settingsInfo.toolbarTitle.contains("downloaded")
            || headerLower.contains("accessibility")
            || headerLower.contains("installed apps")
            || headerLower.contains("installed services")
            || headerLower.contains("downloaded");
    boolean lockA11ySelf = SelfControlManager.isLockAccessibilityInSettingsEnabled(this);

    boolean isAppsListActivity =
        mCurrentActivity != null
            && (mCurrentActivity.contains("ManageApplications")
                || mCurrentActivity.contains("ManageApps"));
    boolean baseAppsOverview =
        isAppsListOrOverviewToolbarTitle(settingsInfo.toolbarTitle)
            || (isAppsListActivity && !settingsInfo.hasSwitch);
    boolean isAppsListOverviewScreen =
        isEffectiveAppOverviewScreen(
            settingsInfo.toolbarTitle, settingsInfo.visibleScreen, baseAppsOverview);

    boolean isAppInfoScreen =
        isAppInfoScreenContent(
            mCurrentActivity,
            settingsInfo.toolbarTitle,
            settingsInfo.visibleScreen,
            isAppsListOverviewScreen);
    boolean isStorageSubscreen =
        isAppStorageSubscreenContent(
            settingsInfo.toolbarTitle, settingsInfo.visibleScreen, isAppsListOverviewScreen);
    boolean isClearDataConfirm = isClearDataConfirmationDialog(settingsInfo.visibleScreen);
    boolean isBatterySubscreen =
        isAppBatterySubscreenContent(
            settingsInfo.visibleScreen, isAppsListOverviewScreen, isAppInfoScreen);

    String activeTargetPkg =
        resolveAndUpdateActiveAppInfoTargetPkg(
            root,
            settingsInfo.toolbarTitle,
            settingsInfo.visibleScreen,
            isAppsListOverviewScreen,
            isAppInfoScreen,
            isStorageSubscreen,
            isClearDataConfirm,
            isBatterySubscreen,
            labelsMap,
            screenH,
            isActiveWindow);
    String activeTargetLabel =
        !TextUtils.isEmpty(mActiveProtectedAppInfoLabel)
            ? mActiveProtectedAppInfoLabel
            : activeTargetPkg;

    boolean allowAppButtonShields =
        !TextUtils.isEmpty(activeTargetPkg)
            && !isA11yScreen
            && !isAppsListOverviewScreen
            && (isAppInfoScreen || isStorageSubscreen || isBatterySubscreen);

    // If we are inside a specific protected Accessibility Service detail page or "Turn off?" dialog
    // (not the main Accessibility menu or Installed Apps list), also shield its On/Off switch bar
    // and Turn off / Stop buttons directly!
    boolean isMainA11yDashboard =
        "accessibility".equals(settingsInfo.toolbarTitle)
            || "إمكانية الوصول".equals(settingsInfo.toolbarTitle)
            || settingsInfo.visibleScreen.contains("vision enhancements")
            || settingsInfo.visibleScreen.contains("visibility enhancements")
            || settingsInfo.visibleScreen.contains("hearing enhancements")
            || settingsInfo.visibleScreen.contains("interaction and dexterity");
    if (isA11yScreen
        && !settingsInfo.hasInstalledA11yHeaderTitle
        && !isMainA11yDashboard
        && !isAppsListOverviewScreen) {
      for (Map.Entry<String, Set<String>> entry : labelsMap.entrySet()) {
        String candPkg = entry.getKey();
        boolean candSelf = getPackageName().equals(candPkg);
        boolean candGuardA11y =
            candSelf
                ? lockA11ySelf
                : SelfControlManager.hasGuardianAppOption(
                    this, candPkg, SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG);
        if (!candGuardA11y) {
          continue;
        }
        for (String lbl : entry.getValue()) {
          if (lbl.length() >= 3
              && (matchesProtectedAppLabel(settingsInfo.toolbarTitle, lbl)
                  || matchesProtectedAppLabel(headerLower, lbl)
                  || containsWholePhrase(settingsInfo.visibleScreen, lbl))) {
            activeTargetPkg = candPkg;
            activeTargetLabel = lbl;
            allowAppButtonShields = true;
            break;
          }
        }
        if (allowAppButtonShields) {
          break;
        }
      }
    }

    boolean activeIsSelf = getPackageName().equals(activeTargetPkg);
    boolean activeLockAppInfo =
        activeIsSelf
            || (!TextUtils.isEmpty(activeTargetPkg)
                && SelfControlManager.hasGuardianAppOption(
                    this, activeTargetPkg, SelfControlManager.GUARDIAN_OPT_APP_INFO));
    boolean activeLockUninstall =
        activeIsSelf
            || (!TextUtils.isEmpty(activeTargetPkg)
                && SelfControlManager.hasGuardianAppOption(
                    this, activeTargetPkg, SelfControlManager.GUARDIAN_OPT_UNINSTALL));
    boolean activeLockPerms =
        activeIsSelf
            || (!TextUtils.isEmpty(activeTargetPkg)
                && SelfControlManager.hasGuardianAppOption(
                    this, activeTargetPkg, SelfControlManager.GUARDIAN_OPT_PERMISSIONS));

    boolean skipOsUserControl = false;
    if (!activeIsSelf && !TextUtils.isEmpty(activeTargetPkg)) {
      refreshDpmStatusCacheIfNeeded(activeTargetPkg);
      skipOsUserControl = mCachedDpmUserControlDisabled;
      if (mCachedDpmUninstallBlocked) {
        activeLockUninstall = false;
      }
    }

    int[] dfsVisited = new int[] {0};
    boolean[] dfsHitCap = new boolean[] {false};
    collectProtectedRowsDfs(
        root,
        0,
        dfsVisited,
        dfsHitCap,
        pkg,
        labelsMap,
        isA11yScreen,
        lockA11ySelf,
        allowAppButtonShields ? activeTargetPkg : "",
        activeTargetLabel,
        activeIsSelf,
        activeLockAppInfo,
        activeLockUninstall,
        activeLockPerms,
        skipOsUserControl,
        shieldRects,
        shieldLabels,
        shieldRuleIds,
        shieldActions,
        freshCachedNodes,
        freshCachedRules,
        freshCachedRuleIds,
        freshCachedLabels,
        windowBounds,
        screenW,
        screenH);

    // Fallback to findAccessibilityNodeInfosByText only when DFS hit a depth/node budget or found
    // nothing, avoiding redundant Binder IPC tree searches on every Settings frame.
    if (allowAppButtonShields
        && shieldRects.size() < MAX_MICRO_SHIELD_SLOTS
        && (shieldRects.isEmpty() || dfsVisited[0] > 700 || dfsHitCap[0])) {
      collectAppInfoButtonsByText(
          root,
          pkg,
          activeTargetPkg,
          activeTargetLabel,
          activeIsSelf,
          activeLockAppInfo,
          activeLockUninstall,
          activeLockPerms,
          skipOsUserControl,
          shieldRects,
          shieldLabels,
          shieldRuleIds,
          shieldActions,
          freshCachedNodes,
          freshCachedRules,
          freshCachedRuleIds,
          freshCachedLabels,
          windowBounds,
          screenW,
          screenH);
    }
  }

  private void refreshDpmStatusCacheIfNeeded(String targetPkg) {
    long now = System.currentTimeMillis();
    if (TextUtils.equals(mCachedDpmStatusPkg, targetPkg) && now - mCachedDpmStatusMs < 2000L) {
      return;
    }
    mCachedDpmStatusPkg = targetPkg;
    mCachedDpmStatusMs = now;
    mCachedDpmUserControlDisabled =
        SelfControlManager.isOsUserControlDisabledForPackage(this, targetPkg);
    mCachedDpmUninstallBlocked =
        SelfControlManager.isOsUninstallBlockedForPackage(this, targetPkg);
  }

  private void collectAppInfoButtonsByText(
      AccessibilityNodeInfo root,
      String pkg,
      String activePkg,
      String activeLabel,
      boolean isSelf,
      boolean lockAppInfo,
      boolean lockUninstall,
      boolean lockPerms,
      boolean skipOsUserControl,
      List<Rect> shieldRects,
      List<String> shieldLabels,
      List<String> shieldRuleIds,
      List<String> shieldActions,
      List<AccessibilityNodeInfo> freshCachedNodes,
      List<SelfControlManager.CustomElementRule> freshCachedRules,
      List<String> freshCachedRuleIds,
      List<String> freshCachedLabels,
      Rect windowBounds,
      int screenW,
      int screenH) {
    if (root == null || shieldRects.size() >= MAX_MICRO_SHIELD_SLOTS) {
      return;
    }
    List<String> keywords = new ArrayList<>(12);
    if (lockAppInfo) {
      if (!skipOsUserControl) {
        keywords.add("Force stop");
        keywords.add("Disable");
        keywords.add("Deactivate");
        keywords.add("Turn off");
      }
      keywords.add("Storage");
      keywords.add("Battery");
      keywords.add("Autostart");
      keywords.add("Auto-start");
      keywords.add("Auto launch");
      keywords.add("Clear data");
      keywords.add("Clear storage");
      keywords.add("Clear cache");
      keywords.add("Manage space");
      keywords.add("Manage storage");
    }
    if (lockUninstall) {
      keywords.add("Uninstall");
    }
    if (lockPerms) {
      keywords.add("Manage app if unused");
      keywords.add("Pause app activity");
      keywords.add("Remove permissions");
      keywords.add("Put app to sleep");
      keywords.add("Appear on top");
      keywords.add("Display over other apps");
      keywords.add("Change system settings");
      keywords.add("Modify system settings");
    }
    for (String kw : keywords) {
      if (shieldRects.size() >= MAX_MICRO_SHIELD_SLOTS) {
        break;
      }
      List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByText(kw);
      if (found == null || found.isEmpty()) {
        continue;
      }
      try {
        for (AccessibilityNodeInfo hit : found) {
          if (hit == null || shieldRects.size() >= MAX_MICRO_SHIELD_SLOTS || !hit.isVisibleToUser()) {
            continue;
          }
          AccessibilityNodeInfo target = null;
          if ((hit.isClickable() || hit.isCheckable()) && !isScrollableListContainer(hit)) {
            target = AccessibilityNodeInfo.obtain(hit);
          } else {
            target = findEnclosingClickableRow(hit);
          }
          if (target == null) {
            continue;
          }
          try {
            if (isScrollableListContainer(target)
                || isProtectedSearchField(target)
                || !target.isVisibleToUser()) {
              continue;
            }
            Rect b = new Rect();
            target.getBoundsInScreen(b);
            if (b.height() < dpToPx(20) || b.height() > dpToPx(170)) {
              continue;
            }
            String primaryLower = extractCleanPrimaryLabel(target, 90).toLowerCase(Locale.ROOT);
            if (shouldShieldAppPageControl(
                primaryLower, isSelf, lockAppInfo, lockUninstall, lockPerms, skipOsUserControl)) {
              applyShieldAndSwitchProtectionForNode(
                  target,
                  pkg,
                  "Protected (" + activeLabel + "): " + primaryLower,
                  "guard_btn_" + activePkg,
                  primaryLower,
                  shieldRects,
                  shieldLabels,
                  shieldRuleIds,
                  shieldActions,
                  freshCachedNodes,
                  freshCachedRules,
                  freshCachedRuleIds,
                  freshCachedLabels,
                  windowBounds,
                  screenW,
                  screenH);
            }
          } finally {
            target.recycle();
          }
        }
      } finally {
        recycleNodeList(found, null);
      }
    }
  }

  private void collectProtectedRowsDfs(
      AccessibilityNodeInfo node,
      int depth,
      int[] visited,
      boolean[] hitCap,
      String pkg,
      Map<String, Set<String>> labelsMap,
      boolean isA11yScreen,
      boolean lockA11ySelf,
      String activeHeaderPkg,
      String activeHeaderLabel,
      boolean activeIsSelf,
      boolean activeLockAppInfo,
      boolean activeLockUninstall,
      boolean activeLockPerms,
      boolean skipOsUserControl,
      List<Rect> shieldRects,
      List<String> shieldLabels,
      List<String> shieldRuleIds,
      List<String> shieldActions,
      List<AccessibilityNodeInfo> freshCachedNodes,
      List<SelfControlManager.CustomElementRule> freshCachedRules,
      List<String> freshCachedRuleIds,
      List<String> freshCachedLabels,
      Rect windowBounds,
      int screenW,
      int screenH) {
    if (node == null || shieldRects.size() >= MAX_MICRO_SHIELD_SLOTS) {
      return;
    }
    if (depth > 26 || visited[0] > 750) {
      hitCap[0] = true;
      return;
    }
    visited[0]++;
    if (!node.isVisibleToUser()) {
      return;
    }

    if ((node.isClickable() || node.isCheckable()) && !isScrollableListContainer(node)) {
      Rect b = new Rect();
      node.getBoundsInScreen(b);
      if (b.height() >= dpToPx(20) && b.height() <= dpToPx(170)) {
        String primaryLower = extractCleanPrimaryLabel(node, 90).toLowerCase(Locale.ROOT);
        if (!primaryLower.isEmpty()) {
          String matchedPkg = "";
          String matchedLabel = "";

          // Check row primary title against CoreDPC & Guardian Apps
          for (Map.Entry<String, Set<String>> entry : labelsMap.entrySet()) {
            for (String lbl : entry.getValue()) {
              if (matchesProtectedAppLabel(primaryLower, lbl)) {
                matchedPkg = entry.getKey();
                matchedLabel = lbl;
                break;
              }
            }
            if (!matchedPkg.isEmpty()) {
              break;
            }
          }

          boolean protectFromRowMatch = false;
          if (!matchedPkg.isEmpty()) {
            boolean isSelf = getPackageName().equals(matchedPkg);
            if (isA11yScreen) {
              protectFromRowMatch =
                  isSelf
                      ? lockA11ySelf
                      : SelfControlManager.hasGuardianAppOption(
                          this, matchedPkg, SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG);
            } else {
              // On Settings > Apps list, only shield CoreDPC itself; Guardian Companion Apps are
              // inspectable and guarded on their dangerous App Info / Storage / Battery controls.
              protectFromRowMatch = isSelf;
            }
          }

          boolean protectDangerousButtonOnAppPage =
              !activeHeaderPkg.isEmpty()
                  && !isProtectedSearchField(node)
                  && (shouldShieldAppPageControl(
                          primaryLower,
                          activeIsSelf,
                          activeLockAppInfo,
                          activeLockUninstall,
                          activeLockPerms,
                          skipOsUserControl)
                      || (isA11yScreen
                          && (node.isCheckable()
                              || primaryLower.equals("on")
                              || primaryLower.equals("off")
                              || primaryLower.equals("turn off")
                              || primaryLower.startsWith("turn off ")
                              || primaryLower.equals("stop")
                              || primaryLower.startsWith("use "))));

          if (protectFromRowMatch || protectDangerousButtonOnAppPage) {
            String guardTitle =
                protectFromRowMatch
                    ? ("Protected: " + matchedLabel)
                    : ("Protected (" + activeHeaderLabel + "): " + primaryLower);
            String ruleId =
                protectFromRowMatch ? ("guard_" + matchedPkg) : ("guard_btn_" + activeHeaderPkg);
            if (applyShieldAndSwitchProtectionForNode(
                node,
                pkg,
                guardTitle,
                ruleId,
                primaryLower,
                shieldRects,
                shieldLabels,
                shieldRuleIds,
                shieldActions,
                freshCachedNodes,
                freshCachedRules,
                freshCachedRuleIds,
                freshCachedLabels,
                windowBounds,
                screenW,
                screenH)) {
              return;
            }
          }
        }
      }
    }

    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          collectProtectedRowsDfs(
              c,
              depth + 1,
              visited,
              hitCap,
              pkg,
              labelsMap,
              isA11yScreen,
              lockA11ySelf,
              activeHeaderPkg,
              activeHeaderLabel,
              activeIsSelf,
              activeLockAppInfo,
              activeLockUninstall,
              activeLockPerms,
              skipOsUserControl,
              shieldRects,
              shieldLabels,
              shieldRuleIds,
              shieldActions,
              freshCachedNodes,
              freshCachedRules,
              freshCachedRuleIds,
              freshCachedLabels,
              windowBounds,
              screenW,
              screenH);
        } finally {
          c.recycle();
        }
      }
    }
  }

  private boolean applyShieldAndSwitchProtectionForNode(
      AccessibilityNodeInfo node,
      String pkg,
      String guardTitle,
      String ruleId,
      String primaryLower,
      List<Rect> shieldRects,
      List<String> shieldLabels,
      List<String> shieldRuleIds,
      List<String> shieldActions,
      List<AccessibilityNodeInfo> freshCachedNodes,
      List<SelfControlManager.CustomElementRule> freshCachedRules,
      List<String> freshCachedRuleIds,
      List<String> freshCachedLabels,
      Rect windowBounds,
      int screenW,
      int screenH) {
    AccessibilityNodeInfo sw =
        node.isCheckable()
            ? AccessibilityNodeInfo.obtain(node)
            : findFirstCheckableDescendant(node, 0);
    if (sw != null) {
      try {
        boolean wantOn = shouldProtectedRowSwitchStayOn(primaryLower);
        SelfControlManager.CustomElementRule syntheticRule =
            new SelfControlManager.CustomElementRule(
                ruleId,
                guardTitle,
                pkg,
                "",
                "",
                primaryLower,
                "",
                wantOn
                    ? SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON
                    : SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_OFF,
                true,
                0L);
        enforceSwitchStateIfNeeded(sw, pkg, syntheticRule, wantOn);
      } finally {
        sw.recycle();
      }
    }
    String guardBoxAction = SelfControlManager.getProtectedGuardBoxAction(this);
    SelfControlManager.CustomElementRule shieldRule =
        new SelfControlManager.CustomElementRule(
            ruleId,
            guardTitle,
            pkg,
            "",
            "",
            "",
            "",
            guardBoxAction,
            true,
            0L);
    Rect r = computeShieldRectForNode(node, shieldRule, windowBounds, screenW, screenH);
    if (r != null
        && addUniqueShieldRect(
            shieldRects, shieldLabels, shieldRuleIds, shieldActions, r, guardTitle, ruleId, shieldRule.action)) {
      if (freshCachedNodes != null && freshCachedNodes.size() < MAX_MICRO_SHIELD_SLOTS) {
        freshCachedNodes.add(AccessibilityNodeInfo.obtain(node));
        freshCachedRules.add(shieldRule);
        freshCachedRuleIds.add(ruleId);
        freshCachedLabels.add(guardTitle);
      }
      return true;
    }
    return false;
  }

  private static boolean addUniqueShieldRect(
      List<Rect> shieldRects,
      List<String> shieldLabels,
      List<String> shieldRuleIds,
      List<String> shieldActions,
      Rect candidate,
      String label,
      String ruleId,
      String action) {
    if (candidate == null || candidate.isEmpty()) {
      return false;
    }
    for (Rect existing : shieldRects) {
      if (Math.abs(existing.centerX() - candidate.centerX()) <= 24
          && Math.abs(existing.centerY() - candidate.centerY()) <= 24
          && Math.abs(existing.width() - candidate.width()) <= 48
          && Math.abs(existing.height() - candidate.height()) <= 36) {
        return false;
      }
    }
    shieldRects.add(candidate);
    shieldLabels.add(label);
    shieldRuleIds.add(ruleId);
    shieldActions.add(action);
    return true;
  }

  private static boolean isProtectedSearchField(AccessibilityNodeInfo node) {
    if (node == null || node.isEditable()) {
      return true;
    }
    String vid = node.getViewIdResourceName();
    return vid != null && vid.toLowerCase(Locale.ROOT).contains("search");
  }

  private static boolean shouldProtectedRowSwitchStayOn(String rowPrimaryLower) {
    if (rowPrimaryLower == null) {
      return true;
    }
    return !(rowPrimaryLower.contains("pause")
        || rowPrimaryLower.contains("sleep")
        || rowPrimaryLower.contains("remove permissions")
        || rowPrimaryLower.contains("unused")
        || rowPrimaryLower.contains("revoke")
        || rowPrimaryLower.contains("restrict"));
  }

  private static boolean matchesProtectedAppLabel(String rowLower, String label) {
    if (TextUtils.isEmpty(rowLower) || TextUtils.isEmpty(label) || label.length() < 3) {
      return false;
    }
    if (rowLower.equals(label)
        || rowLower.startsWith(label + " ")
        || rowLower.startsWith(label + "\n")
        || rowLower.startsWith(label + ",")
        || rowLower.startsWith(label + ":")) {
      return true;
    }
    if ("coredpc".equals(label) || "core dpc".equals(label) || "testdpc".equals(label)) {
      return rowLower.contains(label);
    }
    int idx = rowLower.indexOf(label);
    if (idx < 0) {
      return false;
    }
    boolean startOk = idx == 0 || !Character.isLetterOrDigit(rowLower.charAt(idx - 1));
    int end = idx + label.length();
    boolean endOk =
        end >= rowLower.length() || !Character.isLetterOrDigit(rowLower.charAt(end));
    return startOk && endOk;
  }

  private static String collectToolbarAndHeaderLower(AccessibilityNodeInfo root) {
    StringBuilder sb = new StringBuilder(128);
    collectTopHeadersDfs(root, 0, new int[] {0}, false, sb);
    return sb.toString().toLowerCase(Locale.ROOT).trim();
  }

  private static void collectTopHeadersDfs(
      AccessibilityNodeInfo node,
      int depth,
      int[] visited,
      boolean inHeader,
      StringBuilder sb) {
    if (node == null || depth > 14 || visited[0] > 180 || sb.length() > 360) {
      return;
    }
    visited[0]++;
    CharSequence cls = node.getClassName();
    String clsStr = cls != null ? cls.toString() : "";
    String vid =
        node.getViewIdResourceName() != null
            ? node.getViewIdResourceName().toLowerCase(Locale.ROOT)
            : "";
    boolean isList = isScrollableListContainer(node) || vid.contains("recycler") || vid.contains("list");
    boolean isToolbarOrHeader =
        !isList
            && (inHeader
                || clsStr.contains("Toolbar")
                || clsStr.contains("ActionBar")
                || clsStr.contains("AppBarLayout")
                || vid.contains("action_bar")
                || vid.contains("toolbar")
                || vid.contains("app_bar")
                || vid.contains("sub_action_bar")
                || vid.contains("collapsing")
                || vid.contains("entity_header")
                || depth <= 4);
    if (isToolbarOrHeader && node.isVisibleToUser()) {
      if (node.getText() != null) {
        sb.append(node.getText()).append(' ');
      } else if (node.getContentDescription() != null) {
        sb.append(node.getContentDescription()).append(' ');
      }
    }
    boolean nextInHeader = isToolbarOrHeader && !isList;
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 14; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          collectTopHeadersDfs(c, depth + 1, visited, nextInHeader, sb);
        } finally {
          c.recycle();
        }
      }
    }
  }

  private void enforceSwitchStateIfNeeded(
      AccessibilityNodeInfo switchNode,
      String pkg,
      SelfControlManager.CustomElementRule rule,
      boolean wantOn) {
    if (switchNode == null || !switchNode.isCheckable() || switchNode.isChecked() == wantOn) {
      return;
    }
    long now = System.currentTimeMillis();
    Long lastMs = mLastSwitchRevertMillis.get(rule.id);
    if (lastMs != null && (now - lastMs) < 90L) {
      return;
    }
    mLastSwitchRevertMillis.put(rule.id, now);
    boolean clicked = switchNode.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    if (!clicked) {
      AccessibilityNodeInfo parent = switchNode.getParent();
      if (parent != null) {
        try {
          if (parent.isClickable()) {
            clicked = parent.performAction(AccessibilityNodeInfo.ACTION_CLICK);
          }
        } finally {
          parent.recycle();
        }
      }
    }
    Log.i(
        TAG,
        "Switch auto-revert ("
            + (wantOn ? "ON" : "OFF")
            + ") clicked="
            + clicked
            + " for rule="
            + rule.name);
    SelfControlManager.logBlockedEvent(
        this,
        pkg,
        "Switch locked " + (wantOn ? "ON" : "OFF") + ": " + rule.name,
        rule.id);
    Toast.makeText(
            getApplicationContext(),
            "Locked " + (wantOn ? "ON" : "OFF") + ": " + rule.name,
            Toast.LENGTH_SHORT)
        .show();
  }

  private List<AccessibilityNodeInfo> findMatchingNodesForRule(
      AccessibilityNodeInfo root,
      SelfControlManager.CustomElementRule rule,
      String screenTextLower) {
    return findMatchingNodesForRule(root, rule, screenTextLower, true);
  }

  /**
   * Returns {@code true} for auto-generated/ephemeral HTML element IDs (such as MediaWiki Parsoid
   * short hashes {@code mwBg}/{@code mwBw} or CSS-in-JS tokens) that rotate between reloads.
   */
  static boolean isLikelyEphemeralDomId(String viewId) {
    if (viewId == null || viewId.isEmpty() || viewId.contains(":id/")) {
      return false;
    }
    String clean = viewId.trim();
    if (clean.length() < 2) {
      return true;
    }
    if (clean.length() <= 6
        && (clean.startsWith("mw") || clean.startsWith("MW"))
        && !clean.contains("-")) {
      return true;
    }
    String lower = clean.toLowerCase(Locale.ROOT);
    return lower.startsWith("css-")
        || lower.startsWith("sc-")
        || lower.startsWith("radix-")
        || lower.startsWith("ember")
        || lower.startsWith(":r");
  }

  private static boolean hasNonEmptyOnScreenBounds(AccessibilityNodeInfo node) {
    if (node == null) {
      return false;
    }
    Rect b = new Rect();
    node.getBoundsInScreen(b);
    return b.width() > 0 && b.height() > 0;
  }

  private List<AccessibilityNodeInfo> findMatchingNodesForRule(
      AccessibilityNodeInfo root,
      SelfControlManager.CustomElementRule rule,
      String screenTextLower,
      boolean allowSlowDfs) {
    List<AccessibilityNodeInfo> results = new ArrayList<>();
    if (root == null) {
      return results;
    }

    boolean isWebTree = isWebWindowTree(root);

    // Fast path: Binder ViewId lookup when viewId is provided
    if (!rule.viewId.isEmpty()) {
      List<String> viewIdCandidates = new ArrayList<>(4);
      if (rule.viewId.contains(":id/")) {
        viewIdCandidates.add(rule.viewId);
      } else {
        if (isWebTree) {
          viewIdCandidates.add(rule.viewId);
        }
        if (!"*".equals(rule.targetPackage)) {
          viewIdCandidates.add(rule.targetPackage + ":id/" + rule.viewId);
        }
        viewIdCandidates.add("android:id/" + rule.viewId);
        if (!isWebTree) {
          viewIdCandidates.add(rule.viewId);
        }
      }
      for (String candId : viewIdCandidates) {
        List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByViewId(candId);
        if (found != null && !found.isEmpty()) {
          for (AccessibilityNodeInfo n : found) {
            if (n == null) {
              continue;
            }
            if (results.size() < 6
                && n.isVisibleToUser()
                && hasNonEmptyOnScreenBounds(n)
                && nodeMatchesTextAndRow(n, rule)) {
              results.add(n);
            } else {
              n.recycle();
            }
          }
          if (!results.isEmpty()) {
            return results;
          }
        }
      }
    }

    // Fast path #2: in-process Binder text search before falling back to deep cross-process DFS.
    // Avoids traversing large Chromium DOM trees when matching visible text nodes.
    if (!rule.textMatch.isEmpty()) {
      List<AccessibilityNodeInfo> foundByText = root.findAccessibilityNodeInfosByText(rule.textMatch);
      if (foundByText != null && !foundByText.isEmpty()) {
        for (AccessibilityNodeInfo n : foundByText) {
          if (n == null) {
            continue;
          }
          if (results.size() < 6
              && n.isVisibleToUser()
              && hasNonEmptyOnScreenBounds(n)
              && nodeMatchesRuleDirect(n, rule)) {
            results.add(n);
          } else {
            n.recycle();
          }
        }
        if (!results.isEmpty()) {
          return results;
        }
      }
    }

    if (!allowSlowDfs) {
      // If findByText missed a label exposed only via contentDescription/tooltipText/stateDescription,
      // allow a bounded DFS during scroll so ARIA-labeled web controls keep protection.
      if (rule.textMatch.isEmpty() && rule.rowContextText.isEmpty()) {
        return results;
      }
      int[] visitedFast = new int[] {0};
      findMatchingNodesDfs(
          root, rule, results, 0, visitedFast, isWebTree ? 48 : 18, isWebTree ? 650 : 140);
      return results;
    }

    // Fallback: bounded DFS traversal for nodes without an exact ViewId or indexed text match.
    // Real Chromium pages expose 1,000-2,500+ nodes across deep DOM trees.
    int maxDepth = isWebTree ? 64 : 22;
    int maxVisited = isWebTree ? 2400 : 180;
    int[] visited = new int[] {0};
    findMatchingNodesDfs(root, rule, results, 0, visited, maxDepth, maxVisited);
    return results;
  }

  private void findMatchingNodesDfs(
      AccessibilityNodeInfo node,
      SelfControlManager.CustomElementRule rule,
      List<AccessibilityNodeInfo> results,
      int depth,
      int[] visited,
      int maxDepth,
      int maxVisited) {
    if (node == null || depth > maxDepth || visited[0] > maxVisited || results.size() >= 6) {
      return;
    }
    visited[0]++;
    boolean visible = node.isVisibleToUser();
    int childCount = node.getChildCount();
    if (!visible && childCount == 0) {
      return;
    }
    boolean hasBounds = hasNonEmptyOnScreenBounds(node);
    if (visible && hasBounds && nodeMatchesRuleDirect(node, rule)) {
      results.add(AccessibilityNodeInfo.obtain(node));
      // Don't descend into an already-matched button/row subtree
      return;
    }
    for (int i = 0; i < childCount; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        try {
          findMatchingNodesDfs(child, rule, results, depth + 1, visited, maxDepth, maxVisited);
        } finally {
          child.recycle();
        }
      }
    }
  }

  private boolean nodeMatchesRuleDirect(
      AccessibilityNodeInfo node, SelfControlManager.CustomElementRule rule) {
    if (!rule.viewId.isEmpty()) {
      String vid =
          node.getViewIdResourceName() != null
              ? node.getViewIdResourceName().toLowerCase(Locale.ROOT).trim()
              : "";
      if (!matchesViewIdSpec(vid, rule.viewId)) {
        return false;
      }
    }
    return nodeMatchesTextAndRow(node, rule);
  }

  private boolean nodeMatchesTextAndRow(
      AccessibilityNodeInfo node, SelfControlManager.CustomElementRule rule) {
    if (!rule.textMatch.isEmpty()) {
      StringBuilder ownSb = new StringBuilder();
      appendNodeLabels(node, ownSb);
      String own = collapseWhitespaceLower(ownSb);
      if (!own.contains(rule.textMatch)) {
        boolean matchedText = false;
        if ((node.isClickable() || node.isCheckable())
            && node.getChildCount() > 0
            && node.getChildCount() <= 8
            && !isScrollableListContainer(node)
            && !isWebViewContainerNode(node)) {
          Rect nodeBounds = new Rect();
          node.getBoundsInScreen(nodeBounds);
          if (nodeBounds.height() <= dpToPx(220)) {
            String childTxt = extractNodeAndChildTextsLower(node);
            matchedText = childTxt.contains(rule.textMatch);
          }
        } else if (node.isCheckable() && rule.rowContextText.isEmpty()) {
          // For Switch/CheckBox leaves whose label lives in the enclosing preference row,
          // allow textMatch to anchor against the row context when rowContextText is empty.
          String rowCtx = extractRowContextText(node);
          matchedText = rowCtx.contains(rule.textMatch);
        }
        if (!matchedText) {
          return false;
        }
      }
    }
    if (!rule.rowContextText.isEmpty()) {
      String rowCtx = collapseWhitespaceLower(extractRowContextText(node));
      if (!rowCtx.contains(rule.rowContextText)) {
        return false;
      }
    }
    return true;
  }

  private static void appendNodeLabels(AccessibilityNodeInfo node, StringBuilder sb) {
    if (node == null || sb == null) {
      return;
    }
    if (node.getText() != null) {
      sb.append(node.getText()).append(' ');
    }
    if (node.getContentDescription() != null) {
      sb.append(node.getContentDescription()).append(' ');
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && node.getTooltipText() != null) {
      sb.append(node.getTooltipText()).append(' ');
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && node.getStateDescription() != null) {
      sb.append(node.getStateDescription()).append(' ');
    }
  }

  static String collapseWhitespacePreservingCase(CharSequence cs) {
    if (cs == null) {
      return "";
    }
    int len = cs.length();
    if (len == 0) {
      return "";
    }
    StringBuilder sb = new StringBuilder(len);
    boolean prevSpace = true;
    for (int i = 0; i < len; i++) {
      char c = cs.charAt(i);
      if (c <= ' ' || Character.isWhitespace(c)) {
        if (!prevSpace) {
          sb.append(' ');
          prevSpace = true;
        }
      } else {
        sb.append(c);
        prevSpace = false;
      }
    }
    int outLen = sb.length();
    if (outLen > 0 && sb.charAt(outLen - 1) == ' ') {
      sb.setLength(outLen - 1);
    }
    return sb.toString();
  }

  static String collapseWhitespaceLower(CharSequence cs) {
    String clean = collapseWhitespacePreservingCase(cs);
    return clean.isEmpty() ? "" : clean.toLowerCase(Locale.ROOT);
  }

  private String buildScreenTextLowerIfNeeded(
      AccessibilityNodeInfo root,
      List<SelfControlManager.CustomElementRule> rules,
      String pkg) {
    boolean needScreenText = false;
    for (SelfControlManager.CustomElementRule rule : rules) {
      if (!rule.screenText.isEmpty()) {
        needScreenText = true;
        break;
      }
    }
    if (!needScreenText || root == null) {
      return null;
    }
    boolean isWeb = isWebWindowTree(root);
    StringBuilder sb = new StringBuilder(512);
    if (isBrowserPackage(pkg)) {
      String host = extractBrowserHostFromTree(root, 0, new int[] {0});
      long nowMs = System.currentTimeMillis();
      if (!host.isEmpty()) {
        if (!TextUtils.equals(mLastKnownBrowserHost, host)) {
          mLastMatchedBrowserShieldMs = 0L;
          mLastKnownBrowserUrl = "";
          mLastKnownBrowserUrlUpdatedMs = 0L;
        }
        mLastKnownBrowserPkg = pkg;
        mLastKnownBrowserHost = host;
        mLastKnownBrowserHostUpdatedMs = nowMs;
        sb.append(host).append(' ');
      } else if (TextUtils.equals(pkg, mLastKnownBrowserPkg)
          && !TextUtils.isEmpty(mLastKnownBrowserHost)
          && (nowMs - mLastKnownBrowserHostUpdatedMs) < 15_000L) {
        sb.append(mLastKnownBrowserHost).append(' ');
      }
    }
    collectVisibleTextInTree(
        root, sb, 0, new int[] {0}, isWeb ? 36 : 25, isWeb ? 1800 : 600);
    return sb.toString().toLowerCase(Locale.ROOT);
  }

  boolean isWebWindowTree(AccessibilityNodeInfo root) {
    if (root == null) {
      return false;
    }
    CharSequence rootPkg = root.getPackageName();
    if (rootPkg != null && isBrowserPackage(rootPkg.toString())) {
      return true;
    }
    AccessibilityNodeInfo web = findEmbeddedWebViewNode(root, 0, new int[]{60});
    if (web != null) {
      if (web != root) {
        web.recycle();
      }
      return true;
    }
    return false;
  }

  private static boolean isWebViewContainerNode(AccessibilityNodeInfo node) {
    if (node == null || node.getClassName() == null) {
      return false;
    }
    String c = node.getClassName().toString();
    return c.contains("WebView") || c.contains("ContentView") || c.contains("GeckoView");
  }

  private static boolean isWebContentNode(AccessibilityNodeInfo node, String vid) {
    if (node == null) {
      return false;
    }
    if (vid == null || !vid.contains(":id/")) {
      return true;
    }
    Bundle extras = node.getExtras();
    if (extras != null && extras.containsKey("AccessibilityNodeInfo.chromeRole")) {
      return true;
    }
    AccessibilityNodeInfo curr = AccessibilityNodeInfo.obtain(node);
    try {
      for (int i = 0; i < 10; i++) {
        AccessibilityNodeInfo p = curr.getParent();
        curr.recycle();
        if (p == null) {
          curr = null;
          break;
        }
        curr = p;
        if (isWebViewContainerNode(curr)) {
          return true;
        }
      }
    } finally {
      if (curr != null) {
        curr.recycle();
      }
    }
    return false;
  }

  private static final String[] BROWSER_URL_VIEW_IDS = {
    "url_bar",
    "location_bar_edit_text",
    "location_bar_text",
    "location_bar",
    "toolbar_url_text",
    "url_bar_text",
    "url_field",
    "omnibox_text",
    "address_bar_edit_text",
    "address_bar",
    "mozac_browser_toolbar_url_view"
  };

  private static String extractUrlFromNodeTextOrDesc(
      AccessibilityNodeInfo node, boolean extractFullUrl) {
    if (node == null) {
      return "";
    }
    CharSequence t = node.getText();
    if (!TextUtils.isEmpty(t)) {
      String resolved =
          extractFullUrl
              ? SelfControlManager.extractNormalizedUrlFromOmniboxText(t.toString())
              : SelfControlManager.extractDomainHostFromUrlText(t.toString());
      if (!resolved.isEmpty()) {
        return resolved;
      }
    }
    CharSequence desc = node.getContentDescription();
    if (!TextUtils.isEmpty(desc)) {
      return extractFullUrl
          ? SelfControlManager.extractNormalizedUrlFromOmniboxText(desc.toString())
          : SelfControlManager.extractDomainHostFromUrlText(desc.toString());
    }
    return "";
  }

  static String extractBrowserHostFromTree(
      AccessibilityNodeInfo node, int depth, int[] visited) {
    return extractBrowserUrlInternal(node, depth, visited, false, false, null);
  }

  private static String extractUnfocusedBrowserUrlFromTree(
      AccessibilityNodeInfo node, boolean[] urlNodeSeenOut) {
    return extractBrowserUrlInternal(node, 0, new int[] {0}, true, true, urlNodeSeenOut);
  }

  private static String extractBrowserUrlInternal(
      AccessibilityNodeInfo node,
      int depth,
      int[] visited,
      boolean skipFocused,
      boolean extractFullUrl,
      boolean[] urlNodeSeenOut) {
    if (node == null || depth > 24 || visited[0] > 240) {
      return "";
    }
    if (depth == 0 && visited[0] == 0) {
      CharSequence pkgCs = node.getPackageName();
      if (!TextUtils.isEmpty(pkgCs)) {
        String pkg = pkgCs.toString();
        for (String idSuffix : BROWSER_URL_VIEW_IDS) {
          List<AccessibilityNodeInfo> urlNodes =
              node.findAccessibilityNodeInfosByViewId(pkg + ":id/" + idSuffix);
          if (urlNodes != null && !urlNodes.isEmpty()) {
            if (urlNodeSeenOut != null && urlNodeSeenOut.length > 0) {
              urlNodeSeenOut[0] = true;
            }
            String resolved = "";
            for (AccessibilityNodeInfo u : urlNodes) {
              if (u != null) {
                try {
                  if (resolved.isEmpty() && (!skipFocused || !u.isFocused())) {
                    resolved = extractUrlFromNodeTextOrDesc(u, extractFullUrl);
                  }
                } finally {
                  u.recycle();
                }
              }
            }
            if (!resolved.isEmpty()) {
              return resolved;
            }
          }
        }
      }
    }
    if (depth > 0 && isWebViewContainerNode(node)) {
      return "";
    }
    visited[0]++;
    String vid = node.getViewIdResourceName();
    if (vid != null) {
      String lowerId = vid.toLowerCase(Locale.ROOT);
      if (lowerId.contains(":id/")
          && (lowerId.contains("url_bar")
              || lowerId.contains("location_bar")
              || lowerId.contains("toolbar_url")
              || lowerId.contains("url_field")
              || lowerId.contains("omnibox_text")
              || lowerId.contains("address_bar")
              || lowerId.contains("mozac_browser_toolbar_url_view"))) {
        if (urlNodeSeenOut != null && urlNodeSeenOut.length > 0) {
          urlNodeSeenOut[0] = true;
        }
        if (!skipFocused || !node.isFocused()) {
          String resolved = extractUrlFromNodeTextOrDesc(node, extractFullUrl);
          if (!resolved.isEmpty()) {
            return resolved;
          }
        }
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        try {
          String found =
              extractBrowserUrlInternal(
                  child, depth + 1, visited, skipFocused, extractFullUrl, urlNodeSeenOut);
          if (!found.isEmpty()) {
            return found;
          }
        } finally {
          child.recycle();
        }
      }
    }
    return "";
  }

  private static String extractWebViewUrlFromTree(
      AccessibilityNodeInfo node, int depth, int[] budget) {
    if (node == null || depth > 24 || budget[0] <= 0) {
      return "";
    }
    budget[0]--;
    Bundle extras = node.getExtras();
    if (extras != null) {
      CharSequence pageUrl = extras.getCharSequence("url");
      if (!TextUtils.isEmpty(pageUrl)) {
        String u = SelfControlManager.extractNormalizedUrlFromOmniboxText(pageUrl.toString());
        if (!u.isEmpty()) {
          return u;
        }
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      if (budget[0] <= 0) {
        break;
      }
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        try {
          String found = extractWebViewUrlFromTree(child, depth + 1, budget);
          if (!found.isEmpty()) {
            return found;
          }
        } finally {
          child.recycle();
        }
      }
    }
    return "";
  }

  private static boolean matchesViewIdSpec(String actualVidLower, String specLower) {
    if (TextUtils.isEmpty(actualVidLower) || TextUtils.isEmpty(specLower)) {
      return false;
    }
    return actualVidLower.equals(specLower)
        || actualVidLower.endsWith(":id/" + specLower)
        || actualVidLower.endsWith("/" + specLower);
  }

  private static String extractNodeAndChildTextsLower(AccessibilityNodeInfo node) {
    return extractCleanSubtreeTextLower(node);
  }

  private static boolean isItemizedListContainer(AccessibilityNodeInfo node) {
    if (node == null || node.getClassName() == null) {
      return false;
    }
    String c = node.getClassName().toString();
    return c.contains("RecyclerView")
        || c.contains("ListView")
        || c.contains("GridView")
        || c.contains("ExpandableListView")
        || c.contains("AbsListView");
  }

  private static boolean isScrollViewContainer(AccessibilityNodeInfo node) {
    if (node == null || node.getClassName() == null) {
      return false;
    }
    String c = node.getClassName().toString();
    return c.contains("ScrollView");
  }

  private static void addUniqueTrimmedText(List<String> out, CharSequence cs) {
    String trimmed = collapseWhitespacePreservingCase(cs);
    if (trimmed.isEmpty()) {
      return;
    }
    for (String existing : out) {
      if (existing.equalsIgnoreCase(trimmed)) {
        return;
      }
    }
    out.add(trimmed);
  }

  private static void collectUniqueNodeTexts(
      AccessibilityNodeInfo node, List<String> out, int depth, int maxDepth) {
    if (node == null || depth > maxDepth || out.size() >= 12) {
      return;
    }
    addUniqueTrimmedText(out, node.getText());
    addUniqueTrimmedText(out, node.getContentDescription());
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      addUniqueTrimmedText(out, node.getTooltipText());
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          collectUniqueNodeTexts(c, out, depth + 1, maxDepth);
        } finally {
          try {
            c.recycle();
          } catch (Exception ignored) {
          }
        }
      }
    }
  }

  private static String extractCleanSubtreeTextLower(AccessibilityNodeInfo node) {
    if (node == null) {
      return "";
    }
    List<String> parts = new ArrayList<>();
    collectUniqueNodeTexts(node, parts, 0, 6);
    if (parts.isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < parts.size(); i++) {
      if (i > 0) {
        sb.append(' ');
      }
      sb.append(parts.get(i));
    }
    return sb.toString().toLowerCase(Locale.ROOT).trim();
  }

  private static String findPreferredRowTitleText(AccessibilityNodeInfo node, int depth) {
    if (node == null || depth > 6) {
      return "";
    }
    String vid = node.getViewIdResourceName();
    if (vid != null && ("android:id/title".equals(vid) || vid.endsWith(":id/title"))) {
      CharSequence t = node.getText();
      if (t != null && !t.toString().trim().isEmpty()) {
        return t.toString().trim();
      }
      CharSequence d = node.getContentDescription();
      if (d != null && !d.toString().trim().isEmpty()) {
        return d.toString().trim();
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          String found = findPreferredRowTitleText(c, depth + 1);
          if (!found.isEmpty()) {
            return found;
          }
        } finally {
          try {
            c.recycle();
          } catch (Exception ignored) {
          }
        }
      }
    }
    return "";
  }

  private static String truncateAtWordBoundary(String text, int maxLen) {
    if (text == null) {
      return "";
    }
    String trimmed = text.trim();
    if (trimmed.length() <= maxLen) {
      return trimmed;
    }
    int cut = trimmed.lastIndexOf(' ', maxLen);
    if (cut >= Math.max(12, maxLen / 2)) {
      return trimmed.substring(0, cut).trim();
    }
    return trimmed.substring(0, maxLen).trim();
  }

  private static String extractCleanPrimaryLabel(AccessibilityNodeInfo container, int maxLen) {
    if (container == null) {
      return "";
    }
    String title = findPreferredRowTitleText(container, 0);
    if (!title.isEmpty()) {
      return truncateAtWordBoundary(title, maxLen);
    }
    List<String> parts = new ArrayList<>();
    collectUniqueNodeTexts(container, parts, 0, 6);
    if (parts.isEmpty()) {
      return "";
    }
    String chosen = parts.get(0);
    if (chosen.length() <= 3 && parts.size() > 1) {
      chosen = chosen + " " + parts.get(1);
    }
    return truncateAtWordBoundary(chosen, maxLen);
  }

  private AccessibilityNodeInfo findEnclosingListRowNode(AccessibilityNodeInfo node) {
    if (node == null) {
      return null;
    }
    AccessibilityNodeInfo curr = AccessibilityNodeInfo.obtain(node);
    AccessibilityNodeInfo clickableAncestor = null;
    try {
      int maxRowHeight = dpToPx(220);
      for (int i = 0; i < 7; i++) {
        AccessibilityNodeInfo parent = curr.getParent();
        if (parent == null) {
          break;
        }
        if (isItemizedListContainer(parent)) {
          parent.recycle();
          AccessibilityNodeInfo row = curr;
          curr = null;
          return row;
        }
        if (isScrollViewContainer(parent)) {
          parent.recycle();
          break;
        }
        curr.recycle();
        curr = parent;
        if (clickableAncestor == null && curr.isClickable()) {
          Rect bounds = new Rect();
          curr.getBoundsInScreen(bounds);
          if (bounds.height() > 0 && bounds.height() <= maxRowHeight) {
            clickableAncestor = AccessibilityNodeInfo.obtain(curr);
          }
        }
      }
      if (clickableAncestor != null) {
        AccessibilityNodeInfo res = clickableAncestor;
        clickableAncestor = null;
        return res;
      }
      AccessibilityNodeInfo self = AccessibilityNodeInfo.obtain(node);
      return self;
    } finally {
      if (curr != null) {
        curr.recycle();
      }
      if (clickableAncestor != null) {
        clickableAncestor.recycle();
      }
    }
  }

  private String extractRowContextText(AccessibilityNodeInfo node) {
    AccessibilityNodeInfo rowTarget = findEnclosingListRowNode(node);
    if (rowTarget == null) {
      return "";
    }
    try {
      return extractCleanSubtreeTextLower(rowTarget);
    } finally {
      rowTarget.recycle();
    }
  }

  private static AccessibilityNodeInfo findFirstCheckableDescendant(
      AccessibilityNodeInfo node, int depth) {
    if (node == null || depth > 4) {
      return null;
    }
    if (node.isCheckable()) {
      return AccessibilityNodeInfo.obtain(node);
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          AccessibilityNodeInfo found = findFirstCheckableDescendant(c, depth + 1);
          if (found != null) {
            return found;
          }
        } finally {
          c.recycle();
        }
      }
    }
    return null;
  }

  static int[] expandVerticalScrollBounds(
      int top, int bottom, int clipTop, int clipBottom, int padPx) {
    return expandVerticalScrollBounds(top, bottom, clipTop, clipBottom, padPx, padPx);
  }

  static int[] expandVerticalScrollBounds(
      int top, int bottom, int clipTop, int clipBottom, int padTopPx, int padBottomPx) {
    if ((padTopPx <= 0 && padBottomPx <= 0) || bottom <= top) {
      return new int[] {top, bottom};
    }
    int expandedTop = Math.max(clipTop, top - Math.max(0, padTopPx));
    int expandedBottom = Math.min(clipBottom, bottom + Math.max(0, padBottomPx));
    if (expandedBottom <= expandedTop) {
      return new int[] {top, bottom};
    }
    return new int[] {expandedTop, expandedBottom};
  }

  private Rect computeShieldRectForNode(
      AccessibilityNodeInfo node,
      SelfControlManager.CustomElementRule rule,
      Rect windowBounds,
      int screenW,
      int screenH) {
    Rect out = new Rect();
    AccessibilityNodeInfo targetNode = AccessibilityNodeInfo.obtain(node);
    try {
      // Snap inner leaves (TextViews/Switches/buttons) up to their single-purpose enclosing
      // clickable preference row container so tapping anywhere on the row hitbox cannot bypass.
      AccessibilityNodeInfo rowParent = findEnclosingClickableRow(node);
      if (rowParent != null) {
        Rect rowRect = new Rect();
        rowParent.getBoundsInScreen(rowRect);
        boolean shouldSnapRow =
            rowRect.height() > 0
                && rowRect.height() <= dpToPx(170)
                && (!rule.rowContextText.isEmpty()
                    || !node.isClickable()
                    || (rowRect.height() <= dpToPx(150)
                        && countInteractiveDescendants(rowParent, 0, new int[] {0}) <= 2));
        if (shouldSnapRow) {
          targetNode.recycle();
          targetNode = rowParent;
        } else {
          rowParent.recycle();
        }
      }

      Rect clipBounds = new Rect(0, 0, screenW, screenH);
      if (!windowBounds.isEmpty() && !clipBounds.intersect(windowBounds)) {
        return null;
      }

      // Intersect clipBounds with any scrollable container ancestor so scrolled shields stay
      // strictly inside the scroll viewport and never overlap top/bottom toolbars.
      // Deep web DOM trees place the scrollable WebView well beyond 8 ancestors.
      boolean isSettings = isSettingsPackage(mCurrentPackage);
      boolean insideScrollable = false;
      int maxScrollAncestors = isSettings ? 8 : 24;
      AccessibilityNodeInfo curr = AccessibilityNodeInfo.obtain(targetNode);
      try {
        for (int i = 0; i < maxScrollAncestors; i++) {
          AccessibilityNodeInfo p = curr.getParent();
          curr.recycle();
          if (p == null) {
            curr = null;
            break;
          }
          curr = p;
          if (isScrollableListContainer(curr)) {
            insideScrollable = true;
            Rect listBounds = new Rect();
            curr.getBoundsInScreen(listBounds);
            if (!listBounds.isEmpty() && !clipBounds.intersect(listBounds)) {
              return null;
            }
          }
        }
      } finally {
        if (curr != null) {
          curr.recycle();
        }
      }

      targetNode.getBoundsInScreen(out);
      if (!out.intersect(clipBounds)) {
        return null;
      }
      if (!isCompactShieldTargetRect(out, screenW, screenH, dpToPx(14))) {
        return null;
      }
      // Expand scroll bounds ahead of travel direction whenever scrolling is active without the
      // browser curtain (covers slow native scrolls, Settings App Info scrolls, and flings).
      long lastScrollMs = isSettings ? mLastSettingsScrollMillis : mLastNonSettingsScrollMillis;
      int lastScrollStepPx =
          isSettings ? mLastSettingsScrollStepPx : mLastNonSettingsScrollStepPx;
      int lastScrollDir = isSettings ? mLastSettingsScrollDir : mLastNonSettingsScrollDir;
      boolean applyDirectionalLeadPadding =
          insideScrollable
              && !(isBrowserPackage(mCurrentPackage) && mScrollSyncCurtainActive)
              && (System.currentTimeMillis() - lastScrollMs) < ACTIVE_SCROLL_SHIELD_WINDOW_MS;
      if (applyDirectionalLeadPadding) {
        int forwardDp =
            computeDynamicScrollLeadDp(
                SCROLL_LEAD_FORWARD_DP,
                lastScrollStepPx,
                dpToPx(12),
                SCROLL_LEAD_MAX_DP);
        int padTopPx;
        int padBottomPx;
        if (lastScrollDir < 0) {
          padTopPx = dpToPx(forwardDp);
          padBottomPx = dpToPx(SCROLL_LEAD_TRAILING_DP);
        } else if (lastScrollDir > 0) {
          padTopPx = dpToPx(SCROLL_LEAD_TRAILING_DP);
          padBottomPx = dpToPx(forwardDp);
        } else {
          padTopPx = dpToPx(SCROLL_SETTLE_PAD_DP);
          padBottomPx = dpToPx(SCROLL_SETTLE_PAD_DP);
        }
        int[] padded =
            expandVerticalScrollBounds(
                out.top, out.bottom, clipBounds.top, clipBounds.bottom, padTopPx, padBottomPx);
        out.top = padded[0];
        out.bottom = padded[1];
      }
      if (out.width() < dpToPx(14) || out.height() < dpToPx(14)) {
        return null;
      }
      return out;
    } finally {
      targetNode.recycle();
    }
  }

  static boolean isCompactShieldTargetRect(Rect out, int screenW, int screenH, int minPx) {
    if (out == null) {
      return false;
    }
    return isCompactShieldTargetSize(out.width(), out.height(), screenW, screenH, minPx);
  }

  static boolean isCompactShieldTargetSize(
      int w, int h, int screenW, int screenH, int minPx) {
    if (w < minPx || h < minPx) {
      return false;
    }
    if (screenH > 0 && h > Math.round(screenH * 0.45f)) {
      return false;
    }
    if (screenW > 0
        && screenH > 0
        && w >= Math.round(screenW * 0.94f)
        && h >= Math.round(screenH * 0.35f)) {
      return false;
    }
    return true;
  }

  private static int countInteractiveDescendants(
      AccessibilityNodeInfo node, int depth, int[] visited) {
    if (node == null || depth > 3 || visited[0] > 20) {
      return 0;
    }
    visited[0]++;
    int total = 0;
    if (depth > 0 && (node.isClickable() || node.isCheckable())) {
      total++;
    }
    int count = node.getChildCount();
    for (int i = 0; i < count && i < 10; i++) {
      AccessibilityNodeInfo c = node.getChild(i);
      if (c != null) {
        try {
          total += countInteractiveDescendants(c, depth + 1, visited);
          if (total > 2) {
            return total;
          }
        } finally {
          c.recycle();
        }
      }
    }
    return total;
  }

  private AccessibilityNodeInfo findEnclosingClickableRow(AccessibilityNodeInfo node) {
    AccessibilityNodeInfo curr = AccessibilityNodeInfo.obtain(node);
    try {
      for (int i = 0; i < 7; i++) {
        AccessibilityNodeInfo p = curr.getParent();
        curr.recycle();
        if (p == null) {
          curr = null;
          return null;
        }
        curr = p;
        if (isScrollableListContainer(curr)) {
          curr.recycle();
          curr = null;
          return null;
        }
        if (curr.isClickable()) {
          AccessibilityNodeInfo match = curr;
          curr = null;
          return match;
        }
      }
      return null;
    } finally {
      if (curr != null) {
        curr.recycle();
      }
    }
  }

  private static void recycleNodeList(
      List<AccessibilityNodeInfo> list, AccessibilityNodeInfo skip) {
    if (list == null) {
      return;
    }
    for (AccessibilityNodeInfo n : list) {
      if (n != null && n != skip) {
        try {
          n.recycle();
        } catch (Exception ignored) {
        }
      }
    }
  }

  static boolean isTransientSystemOverlay(String eventPkg, String clsName) {
    if (eventPkg == null || eventPkg.isEmpty()) {
      return false;
    }
    if ("android".equals(eventPkg)
        || "com.samsung.android.app.galaxyregistry".equals(eventPkg)
        || eventPkg.contains("cocktailbarservice")
        || eventPkg.contains("edgelighting")
        || eventPkg.contains("inputmethod")
        || eventPkg.contains("keyboard")
        || eventPkg.contains("honeyboard")) {
      return true;
    }
    if (clsName != null && !clsName.isEmpty()) {
      if (clsName.contains("Toast")
          || clsName.contains("inputmethod")
          || clsName.contains("SoftInputWindow")
          || clsName.contains("CocktailBar")
          || clsName.contains("RecentsTransitionOverlay")) {
        return true;
      }
      if ("com.android.systemui".equals(eventPkg)
          && (clsName.contains("Volume")
              || clsName.contains("ScreenDecor")
              || clsName.contains("NavigationBar")
              || clsName.contains("Edge")
              || clsName.contains("Gesture"))) {
        return true;
      }
    }
    return false;
  }

  private static boolean isOverviewOrHomepageSettingsActivity(String activityCls) {
    if (activityCls == null || activityCls.isEmpty()) {
      return false;
    }
    return activityCls.contains("SettingsHomepageActivity")
        || activityCls.contains("ManageApplications")
        || activityCls.contains("ManageApps")
        || activityCls.contains("AppDashboardActivity")
        || activityCls.contains("Search");
  }

  static boolean shouldRestoreShieldSnapshot(
      String snapshotPkg,
      String snapshotActivity,
      long snapshotAgeMs,
      String targetPkg,
      String targetActivity,
      boolean isSettingsTarget) {
    if (snapshotPkg == null
        || snapshotPkg.isEmpty()
        || targetPkg == null
        || targetPkg.isEmpty()
        || !snapshotPkg.equals(targetPkg)) {
      return false;
    }
    if (snapshotAgeMs < 0L || snapshotAgeMs > SHIELD_SNAPSHOT_TTL_MS) {
      return false;
    }
    if (isSettingsTarget && isOverviewOrHomepageSettingsActivity(targetActivity)) {
      return false;
    }
    if (snapshotActivity != null
        && !snapshotActivity.isEmpty()
        && targetActivity != null
        && !targetActivity.isEmpty()
        && !isGenericLayoutClassName(snapshotActivity)
        && !isGenericLayoutClassName(targetActivity)
        && !snapshotActivity.equals(targetActivity)) {
      return false;
    }
    return true;
  }

  private void tryRestoreShieldSnapshotOnPackageReturn(String nextPkg, String nextActivity) {
    if (TextUtils.isEmpty(nextPkg)
        || getPackageName().equals(nextPkg)
        || "com.android.systemui".equals(nextPkg)
        || nextPkg.contains("launcher")
        || nextPkg.contains("inputmethod")
        || nextPkg.contains("keyboard")) {
      return;
    }
    if (isSettingsPackage(nextPkg) && SelfControlManager.isSafeSpecialPermissionPassActive(this)) {
      return;
    }
    ShieldSnapshot snap = mLastShieldSnapshotByPkg.get(nextPkg);
    if (snap == null || snap.rects.isEmpty()) {
      return;
    }
    long now = System.currentTimeMillis();
    if (!shouldRestoreShieldSnapshot(
        snap.pkg,
        snap.activity,
        now - snap.capturedMs,
        nextPkg,
        nextActivity,
        isSettingsPackage(nextPkg))) {
      return;
    }
    if (!TextUtils.isEmpty(snap.appInfoPkg) && TextUtils.isEmpty(mActiveProtectedAppInfoPkg)) {
      mActiveProtectedAppInfoPkg = snap.appInfoPkg;
      mActiveProtectedAppInfoLabel = snap.appInfoLabel;
      mTentativeAppInfoUntilMs = now + 500L;
    }
    mPendingSnapshotVerifyPkg = nextPkg;
    mPendingSnapshotVerifyUntilMs = now + 450L;
    syncMicroShieldOverlays(snap.rects, snap.labels, snap.ruleIds, snap.actions, true);
  }

  private void syncMicroShieldOverlays(List<Rect> rects, List<String> labels) {
    syncMicroShieldOverlays(rects, labels, null, null, false);
  }

  private void syncMicroShieldOverlays(
      List<Rect> rects,
      List<String> labels,
      List<String> ruleIds,
      List<String> actions,
      boolean fromSnapshot) {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      List<Rect> copyRects = new ArrayList<>(rects.size());
      for (Rect r : rects) {
        copyRects.add(new Rect(r));
      }
      List<String> copyLabels = new ArrayList<>(labels);
      List<String> copyIds = ruleIds != null ? new ArrayList<>(ruleIds) : null;
      List<String> copyActions = actions != null ? new ArrayList<>(actions) : null;
      getLockoutHandler()
          .post(
              () ->
                  syncMicroShieldOverlays(copyRects, copyLabels, copyIds, copyActions, fromSnapshot));
      return;
    }
    try {
      WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
      if (wm == null) {
        return;
      }
      int count = Math.min(rects.size(), MAX_MICRO_SHIELD_SLOTS);
      if (!fromSnapshot && count > 0 && !TextUtils.isEmpty(mCurrentPackage)) {
        List<Rect> snapRects = new ArrayList<>(count);
        List<String> snapLabels = new ArrayList<>(count);
        List<String> snapIds = new ArrayList<>(count);
        List<String> snapActions = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
          snapRects.add(new Rect(rects.get(i)));
          snapLabels.add(i < labels.size() ? labels.get(i) : "Protected control");
          snapIds.add(ruleIds != null && i < ruleIds.size() ? ruleIds.get(i) : "");
          snapActions.add(
              actions != null && i < actions.size()
                  ? actions.get(i)
                  : SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD);
        }
        mLastShieldSnapshotByPkg.put(
            mCurrentPackage,
            new ShieldSnapshot(
                mCurrentPackage,
                mCurrentActivity,
                snapRects,
                snapLabels,
                snapIds,
                snapActions,
                mActiveProtectedAppInfoPkg,
                mActiveProtectedAppInfoLabel,
                System.currentTimeMillis()));
      }
      for (int i = 0; i < count; i++) {
        Rect r = rects.get(i);
        String label = i < labels.size() ? labels.get(i) : "Protected control";
        String ruleId = ruleIds != null && i < ruleIds.size() ? ruleIds.get(i) : label;
        String action =
            actions != null && i < actions.size()
                ? actions.get(i)
                : SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD;
        boolean isEject = SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH.equals(action);
        MicroShieldSlot slot;
        if (i < mMicroShieldSlots.size()) {
          slot = mMicroShieldSlots.get(i);
        } else {
          slot = createMicroShieldSlot();
          mMicroShieldSlots.add(slot);
        }
        int targetW = r.width();
        int targetH = r.height();
        if (slot.visible
            && Math.abs(slot.lp.width - targetW) < 4
            && Math.abs(slot.lp.height - targetH) < 4) {
          // Ignore 1-3px WebView subpixel rounding jitter so GraphicBuffers aren't reallocated.
          targetW = slot.lp.width;
          targetH = slot.lp.height;
        }
        int nextFlags =
            (slot.lp.flags & ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                & ~WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        if (i == 0
            && isBrowserPackage(mCurrentPackage)
            && !SelfControlManager.isBrowserScrollSyncLockEnabled(this)) {
          nextFlags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        }
        boolean layoutChanged =
            !slot.attached
                || !slot.visible
                || slot.lp.x != r.left
                || slot.lp.y != r.top
                || slot.lp.width != targetW
                || slot.lp.height != targetH
                || slot.lp.flags != nextFlags;
        slot.currentRuleName = label;
        slot.currentRuleId = ruleId;
        slot.currentAction = action;
        slot.isSnapshotOnly = fromSnapshot;
        slot.lp.x = r.left;
        slot.lp.y = r.top;
        slot.lp.width = targetW;
        slot.lp.height = targetH;
        slot.lp.flags = nextFlags;
        if (slot.bgDrawable != null) {
          slot.bgDrawable.setColor(isEject ? 0x66431407 : 0x550F172A);
          slot.bgDrawable.setStroke(dpToPx(isEject ? 2 : 1), isEject ? 0xCCEA580C : 0xAAE11D48);
        }
        if (slot.labelView != null) {
          String nextText;
          if (isEject) {
            nextText = targetW >= dpToPx(140) ? "\uD83D\uDFE0 Trap Box (Do Not Tap)" : "\uD83D\uDFE0";
          } else {
            nextText = targetW >= dpToPx(140) ? "🔒 Protected by CoreDPC" : "🔒";
          }
          CharSequence prevText = slot.labelView.getText();
          if (prevText == null || !nextText.equals(prevText.toString())) {
            slot.labelView.setText(nextText);
          }
        }
        if (slot.view.getVisibility() != View.VISIBLE) {
          slot.view.setVisibility(View.VISIBLE);
        }
        slot.visible = true;
        if (!slot.attached) {
          mLastOverlayWindowMutationMs = System.currentTimeMillis();
          wm.addView(slot.view, slot.lp);
          slot.attached = true;
        } else if (layoutChanged) {
          mLastOverlayWindowMutationMs = System.currentTimeMillis();
          wm.updateViewLayout(slot.view, slot.lp);
        }
      }
      for (int i = count; i < mMicroShieldSlots.size(); i++) {
        hideMicroShieldSlot(wm, mMicroShieldSlots.get(i));
      }
    } catch (Throwable t) {
      Log.w(TAG, "Error syncing micro-shield overlays", t);
    }
  }

  static void applyOverlayCutoutAndInsetFlags(WindowManager.LayoutParams lp) {
    if (lp == null) {
      return;
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      lp.layoutInDisplayCutoutMode =
          WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
      lp.setFitInsetsTypes(0);
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      lp.layoutInDisplayCutoutMode =
          WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
    }
  }

  private void clearCachedShieldNodes() {
    for (AccessibilityNodeInfo n : mCachedShieldNodes) {
      if (n != null) {
        try {
          n.recycle();
        } catch (Exception ignored) {
        }
      }
    }
    mCachedShieldNodes.clear();
    mCachedShieldRules.clear();
    mCachedShieldRuleIds.clear();
    mCachedShieldLabels.clear();
    mCachedShieldPkg = "";
    mLastNonSettingsScrollY = -1;
    mLastNonSettingsScrollDir = 0;
    mLastSettingsScrollY = -1;
    mLastSettingsScrollDir = 0;
  }

  private boolean hasAttachedMicroShields() {
    for (int i = 0; i < mMicroShieldSlots.size(); i++) {
      MicroShieldSlot slot = mMicroShieldSlots.get(i);
      if (slot.attached && slot.visible) {
        return true;
      }
    }
    return false;
  }

  private void hideMicroShieldSlot(WindowManager wm, MicroShieldSlot slot) {
    if (slot == null || !slot.attached || !slot.visible) {
      return;
    }
    slot.visible = false;
    mLastOverlayWindowMutationMs = System.currentTimeMillis();
    slot.lp.flags =
        (slot.lp.flags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            & ~WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
    if (slot.view.getVisibility() != View.GONE) {
      slot.view.setVisibility(View.GONE);
    }
    if (wm != null) {
      try {
        wm.updateViewLayout(slot.view, slot.lp);
      } catch (Exception ignored) {
      }
    }
  }

  private void hideMicroShieldOverlaysForScrollCurtain() {
    try {
      WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
      for (int i = 0; i < mMicroShieldSlots.size(); i++) {
        hideMicroShieldSlot(wm, mMicroShieldSlots.get(i));
      }
    } catch (Throwable ignored) {
    }
  }

  private void dismissMicroShieldOverlays() {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      getLockoutHandler().post(this::dismissMicroShieldOverlays);
      return;
    }
    clearCachedShieldNodes();
    try {
      WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
      for (MicroShieldSlot slot : mMicroShieldSlots) {
        hideMicroShieldSlot(wm, slot);
      }
    } catch (Throwable t) {
      Log.w(TAG, "Error dismissing micro-shield overlays", t);
    }
  }

  private void detachAllPooledOverlays() {
    Handler handler = getLockoutHandler();
    handler.removeCallbacks(mDismissScrollCurtainRunnable);
    handler.removeCallbacks(mOutsideTouchEarlySyncRunnable);
    clearCachedShieldNodes();
    try {
      WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
      if (wm == null) {
        return;
      }
      for (MicroShieldSlot slot : mMicroShieldSlots) {
        if (slot.attached) {
          try {
            wm.removeViewImmediate(slot.view);
          } catch (Exception ignored) {
          }
          slot.attached = false;
          slot.visible = false;
        }
      }
      if (mScrollSyncCurtainAttached && mScrollSyncCurtainView != null) {
        try {
          wm.removeViewImmediate(mScrollSyncCurtainView);
        } catch (Exception ignored) {
        }
        mScrollSyncCurtainAttached = false;
        mScrollSyncCurtainActive = false;
      }
    } catch (Throwable t) {
      Log.w(TAG, "Error detaching pooled overlays", t);
    }
  }

  private void onMicroShieldTapped(MicroShieldSlot slot) {
    if (slot == null) {
      return;
    }
    String pkg = mCurrentPackage != null ? mCurrentPackage : "";
    String ruleId = !TextUtils.isEmpty(slot.currentRuleId) ? slot.currentRuleId : slot.currentRuleName;
    if (SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH.equals(slot.currentAction)) {
      SelfControlManager.logBlockedEvent(
          this, pkg, "Orange Trap Box tapped: " + slot.currentRuleName, ruleId);
      String reason = "\uD83D\uDFE0 Trap Box triggered: " + slot.currentRuleName;
      if (isSettingsPackage(pkg)) {
        triggerHardenedSettingsLockout(null, reason, ruleId, /* isTrapPenalty= */ true);
      } else {
        triggerSmartExit(pkg, reason, ruleId, /* forceHome= */ true, /* isTrapPenalty= */ true);
      }
      return;
    }
    long now = System.currentTimeMillis();
    if (now - mLastMicroShieldToastMillis >= 1100L) {
      mLastMicroShieldToastMillis = now;
      SelfControlManager.logBlockedEvent(
          this,
          pkg,
          "Shielded button/switch blocked: " + slot.currentRuleName,
          ruleId);
      Toast.makeText(
              getApplicationContext(),
              "Locked by CoreDPC: " + slot.currentRuleName,
              Toast.LENGTH_SHORT)
          .show();
    }
  }

  private MicroShieldSlot createMicroShieldSlot() {
    MicroShieldSlot slot = new MicroShieldSlot();
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.HORIZONTAL);
    box.setGravity(Gravity.CENTER);
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(0x550F172A);
    bg.setCornerRadius(dpToPx(10));
    bg.setStroke(dpToPx(1), 0xAAE11D48);
    box.setBackground(bg);

    TextView tv = new TextView(this);
    tv.setText("🔒");
    tv.setTextColor(0xFFF8FAFC);
    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
    tv.setTypeface(Typeface.DEFAULT_BOLD);
    tv.setPadding(dpToPx(8), dpToPx(2), dpToPx(8), dpToPx(2));
    box.addView(tv);

    box.setOnClickListener(v -> onMicroShieldTapped(slot));

    box.setOnTouchListener(
        new View.OnTouchListener() {
          private long downMs = 0L;

          @Override
          public boolean onTouch(View v, MotionEvent ev) {
            if (ev == null) {
              return false;
            }
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_OUTSIDE) {
              onBrowserOutsideTouchDown();
              return false;
            }
            if (action == MotionEvent.ACTION_DOWN) {
              downMs = System.currentTimeMillis();
              return true;
            }
            if (action == MotionEvent.ACTION_UP) {
              long elapsed = System.currentTimeMillis() - downMs;
              if (elapsed < 900L) {
                onMicroShieldTapped(slot);
              }
              return true;
            }
            return true;
          }
        });

    WindowManager.LayoutParams lp =
        new WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
    lp.gravity = Gravity.TOP | Gravity.START;
    applyOverlayCutoutAndInsetFlags(lp);
    slot.view = box;
    slot.labelView = tv;
    slot.bgDrawable = bg;
    slot.lp = lp;
    slot.attached = false;
    slot.visible = false;
    return slot;
  }

  private void onBrowserOutsideTouchDown() {
    String pkg = mCurrentPackage;
    if (TextUtils.isEmpty(pkg)
        || !isBrowserPackage(pkg)
        || mScrollSyncCurtainActive
        || mCachedShieldNodes.isEmpty()
        || !hasActiveShieldRulesForPackage(pkg)) {
      return;
    }
    if (SelfControlManager.isBrowserScrollSyncLockEnabled(this)
        && doesCurrentBrowserPageNeedScrollLock(pkg)) {
      return;
    }
    long now = System.currentTimeMillis();
    if (now - mLastOutsideTouchSyncMs < 110L) {
      return;
    }
    mLastOutsideTouchSyncMs = now;
    Handler h = getLockoutHandler();
    h.removeCallbacks(mOutsideTouchEarlySyncRunnable);
    h.postDelayed(mOutsideTouchEarlySyncRunnable, 55L);
  }

  static boolean isBrowserPageEligibleForScrollLock(
      boolean hasVisibleOrCachedShields,
      String eventPkg,
      String lastMatchedPkg,
      String currentHost,
      String lastMatchedHost,
      long nowMs,
      long lastMatchedMs,
      long activeMatchGraceMs) {
    if (hasVisibleOrCachedShields) {
      return true;
    }
    if (eventPkg == null
        || eventPkg.isEmpty()
        || !eventPkg.equals(lastMatchedPkg)
        || lastMatchedMs <= 0L
        || (nowMs - lastMatchedMs) > activeMatchGraceMs) {
      return false;
    }
    if (currentHost != null
        && !currentHost.isEmpty()
        && lastMatchedHost != null
        && !lastMatchedHost.isEmpty()
        && !currentHost.equals(lastMatchedHost)) {
      return false;
    }
    return true;
  }

  private boolean doesCurrentBrowserPageNeedScrollLock(String eventPkg) {
    if (mIsLockoutOverlayShowing || (mSmartPicker != null && mSmartPicker.isActive())) {
      return false;
    }
    boolean hasActiveShield = !mCachedShieldNodes.isEmpty() || hasAttachedMicroShields();
    return isBrowserPageEligibleForScrollLock(
        hasActiveShield,
        eventPkg,
        mLastMatchedBrowserShieldPkg,
        mLastKnownBrowserHost,
        mLastMatchedBrowserShieldHost,
        System.currentTimeMillis(),
        mLastMatchedBrowserShieldMs,
        BROWSER_MATCH_SCROLL_GRACE_MS);
  }

  private void captureBrowserScrollEventViewport(
      AccessibilityEvent event, String pkg, long nowMs) {
    if (TextUtils.equals(pkg, mLastBrowserViewportPkg)
        && !mLastBrowserViewportRect.isEmpty()
        && (nowMs - mLastBrowserViewportCapturedMs) < 4000L) {
      return;
    }
    AccessibilityNodeInfo src = event.getSource();
    if (src == null) {
      return;
    }
    try {
      if (isScrollableListContainer(src)) {
        Rect r = new Rect();
        src.getBoundsInScreen(r);
        if (r.width() >= dpToPx(200) && r.height() >= dpToPx(200)) {
          mLastBrowserViewportRect.set(r);
          mLastBrowserViewportPkg = pkg != null ? pkg : "";
          mLastBrowserViewportCapturedMs = nowMs;
        }
      }
    } finally {
      src.recycle();
    }
  }

  private void updateBrowserViewportBoundsIfNeeded(
      AccessibilityNodeInfo root, String pkg, long nowMs) {
    if (root == null) {
      return;
    }
    if (TextUtils.equals(pkg, mLastBrowserViewportPkg)
        && !mLastBrowserViewportRect.isEmpty()
        && (nowMs - mLastBrowserViewportCapturedMs) < 1500L) {
      return;
    }
    Rect found = new Rect();
    if (findPrimaryWebViewBounds(root, found, dpToPx(200), dpToPx(200), 0, new int[] {0})) {
      mLastBrowserViewportRect.set(found);
      mLastBrowserViewportPkg = pkg != null ? pkg : "";
      mLastBrowserViewportCapturedMs = nowMs;
    }
  }

  private static boolean findPrimaryWebViewBounds(
      AccessibilityNodeInfo node,
      Rect outRect,
      int minWidthPx,
      int minHeightPx,
      int depth,
      int[] visited) {
    if (node == null || depth > 10 || visited[0] >= 70) {
      return false;
    }
    visited[0]++;
    if (isWebViewContainerNode(node)) {
      Rect r = new Rect();
      node.getBoundsInScreen(r);
      if (r.width() >= minWidthPx && r.height() >= minHeightPx) {
        outRect.set(r);
        return true;
      }
    }
    int count = node.getChildCount();
    for (int i = 0; i < count; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        try {
          if (findPrimaryWebViewBounds(child, outRect, minWidthPx, minHeightPx, depth + 1, visited)) {
            return true;
          }
        } finally {
          child.recycle();
        }
      }
    }
    return false;
  }

  static int[] computeBrowserCurtainViewport(
      int webLeft,
      int webTop,
      int webRight,
      int webBottom,
      boolean hasWebBounds,
      int screenW,
      int screenH,
      int fallbackTopPx,
      int fallbackBottomPadPx) {
    int safeW = Math.max(1, screenW);
    int safeH = Math.max(1, screenH);
    if (hasWebBounds && webRight - webLeft >= 100 && webBottom - webTop >= 100) {
      int l = Math.max(0, Math.min(safeW, webLeft));
      int t = Math.max(0, Math.min(safeH - 1, webTop));
      int r = Math.max(l + 1, Math.min(safeW, webRight));
      int b = Math.max(t + 1, Math.min(safeH, webBottom));
      if (r - l >= 100 && b - t >= 100) {
        return new int[] {l, t, r, b};
      }
    }
    int fallbackTop = Math.max(0, Math.min(safeH / 2, fallbackTopPx));
    int fallbackBottom = Math.max(fallbackTop + 1, safeH - Math.max(0, fallbackBottomPadPx));
    return new int[] {0, fallbackTop, safeW, fallbackBottom};
  }

  static long computeBrowserCurtainExtendDelayMs(
      boolean alreadyAttached,
      int scrollDeltaY,
      int scrollDeltaX,
      long nowMs,
      long shownAtMs,
      int microThresholdPx,
      long idleTimeoutMs,
      long maxContinuousMs) {
    if (!alreadyAttached) {
      return idleTimeoutMs;
    }
    long elapsed = Math.max(0L, nowMs - shownAtMs);
    if (elapsed >= maxContinuousMs) {
      return -1L;
    }
    if (elapsed >= 120L
        && Math.abs(scrollDeltaY) < microThresholdPx
        && Math.abs(scrollDeltaX) < microThresholdPx) {
      return -1L;
    }
    long remainingBudget = maxContinuousMs - elapsed;
    return Math.min(idleTimeoutMs, remainingBudget);
  }

  static float[] computeProjectedSwipeGesture(
      float startX,
      float startY,
      float sampleX,
      float sampleY,
      long sampleMs,
      float endX,
      float endY,
      long endMs,
      float minX,
      float maxX,
      float minY,
      float maxY) {
    float sx = Math.max(minX, Math.min(maxX, startX));
    float sy = Math.max(minY, Math.min(maxY, startY));
    float ex = Math.max(minX, Math.min(maxX, endX));
    float ey = Math.max(minY, Math.min(maxY, endY));

    float vecX = ex - sampleX;
    float vecY = ey - sampleY;
    long vecDt = endMs - sampleMs;
    if (vecDt < 8L || (vecX * vecX + vecY * vecY) < 64f) {
      vecX = ex - sx;
      vecY = ey - sy;
      vecDt = Math.max(16L, endMs - sampleMs);
    }
    float targetX = Math.max(minX, Math.min(maxX, ex + vecX * 0.45f));
    float targetY = Math.max(minY, Math.min(maxY, ey + vecY * 0.45f));
    long replayMs = Math.max(45L, Math.min(95L, vecDt));
    return new float[] {sx, sy, targetX, targetY, (float) replayMs};
  }

  private void showOrRefreshBrowserScrollSyncCurtain(
      String pkg, int scrollDeltaY, int scrollDeltaX, long nowMs) {
    if (mIsLockoutOverlayShowing || (mSmartPicker != null && mSmartPicker.isActive())) {
      return;
    }
    if (Looper.myLooper() != Looper.getMainLooper()) {
      getLockoutHandler()
          .post(() -> showOrRefreshBrowserScrollSyncCurtain(pkg, scrollDeltaY, scrollDeltaX, nowMs));
      return;
    }
    try {
      long delayMs =
          computeBrowserCurtainExtendDelayMs(
              mScrollSyncCurtainActive,
              scrollDeltaY,
              scrollDeltaX,
              nowMs,
              mScrollSyncCurtainShownAtMs,
              dpToPx(3),
              BROWSER_SCROLL_SYNC_CURTAIN_MS,
              MAX_BROWSER_CURTAIN_BURST_MS);
      if (delayMs < 0L) {
        return;
      }

      WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
      if (wm == null) {
        return;
      }
      DisplayMetrics dm = getResources().getDisplayMetrics();
      boolean hasWebRect =
          TextUtils.equals(pkg, mLastBrowserViewportPkg) && !mLastBrowserViewportRect.isEmpty();
      int[] box =
          computeBrowserCurtainViewport(
              mLastBrowserViewportRect.left,
              mLastBrowserViewportRect.top,
              mLastBrowserViewportRect.right,
              mLastBrowserViewportRect.bottom,
              hasWebRect,
              dm.widthPixels,
              dm.heightPixels,
              dpToPx(112),
              dpToPx(48));
      int x = box[0];
      int y = box[1];
      int w = box[2] - box[0];
      int h = box[3] - box[1];

      if (mScrollSyncCurtainView == null) {
        View curtain = new View(this);
        curtain.setWillNotDraw(true);
        curtain.setOnTouchListener(
            (v, ev) -> {
              if (ev == null) {
                return true;
              }
              int action = ev.getActionMasked();
              if (action == MotionEvent.ACTION_DOWN) {
                float rawX = ev.getRawX();
                float rawY = ev.getRawY();
                long downMs = System.currentTimeMillis();
                mCurtainTouchStartX = rawX;
                mCurtainTouchStartY = rawY;
                mCurtainTouchStartMs = downMs;
                mCurtainMoveSampleX = rawX;
                mCurtainMoveSampleY = rawY;
                mCurtainMoveSampleMs = downMs;
                return true;
              }
              if (action == MotionEvent.ACTION_MOVE) {
                long moveMs = System.currentTimeMillis();
                if (moveMs - mCurtainMoveSampleMs >= 45L) {
                  mCurtainMoveSampleX = ev.getRawX();
                  mCurtainMoveSampleY = ev.getRawY();
                  mCurtainMoveSampleMs = moveMs;
                }
                return true;
              }
              if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                float endX = ev.getRawX();
                float endY = ev.getRawY();
                float dx = endX - mCurtainTouchStartX;
                float dy = endY - mCurtainTouchStartY;
                float distSq = dx * dx + dy * dy;
                float slopPx = dpToPx(12);
                if (distSq >= slopPx * slopPx && action == MotionEvent.ACTION_UP) {
                  forwardCurtainSwipeGesture(
                      mCurtainTouchStartX,
                      mCurtainTouchStartY,
                      mCurtainTouchStartMs,
                      mCurtainMoveSampleX,
                      mCurtainMoveSampleY,
                      mCurtainMoveSampleMs,
                      endX,
                      endY,
                      System.currentTimeMillis());
                  return true;
                }
                if (action == MotionEvent.ACTION_UP) {
                  long nowToast = System.currentTimeMillis();
                  if (nowToast - mLastScrollCurtainToastMs >= 2500L) {
                    mLastScrollCurtainToastMs = nowToast;
                    Toast.makeText(
                            getApplicationContext(),
                            "🔒 Stabilizing blocked controls...",
                            Toast.LENGTH_SHORT)
                        .show();
                  }
                }
                return true;
              }
              return true;
            });
        WindowManager.LayoutParams lp =
            new WindowManager.LayoutParams(
                w,
                h,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        applyOverlayCutoutAndInsetFlags(lp);
        mScrollSyncCurtainView = curtain;
        mScrollSyncCurtainLp = lp;
      }

      boolean sizeChanged =
          mScrollSyncCurtainLp.x != x
              || mScrollSyncCurtainLp.y != y
              || Math.abs(mScrollSyncCurtainLp.width - w) >= 4
              || Math.abs(mScrollSyncCurtainLp.height - h) >= 4;
      int targetFlags = mScrollSyncCurtainLp.flags & ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
      boolean needsActivate = !mScrollSyncCurtainActive || mScrollSyncCurtainLp.flags != targetFlags;

      if (!mScrollSyncCurtainAttached) {
        mScrollSyncCurtainLp.flags = targetFlags;
        mScrollSyncCurtainLp.x = x;
        mScrollSyncCurtainLp.y = y;
        mScrollSyncCurtainLp.width = w;
        mScrollSyncCurtainLp.height = h;
        mScrollSyncCurtainView.setVisibility(View.VISIBLE);
        wm.addView(mScrollSyncCurtainView, mScrollSyncCurtainLp);
        mScrollSyncCurtainAttached = true;
        mScrollSyncCurtainActive = true;
        mScrollSyncCurtainShownAtMs = nowMs;
        hideMicroShieldOverlaysForScrollCurtain();
      } else if (needsActivate || sizeChanged) {
        mScrollSyncCurtainLp.flags = targetFlags;
        if (sizeChanged) {
          mScrollSyncCurtainLp.x = x;
          mScrollSyncCurtainLp.y = y;
          mScrollSyncCurtainLp.width = w;
          mScrollSyncCurtainLp.height = h;
        }
        if (mScrollSyncCurtainView.getVisibility() != View.VISIBLE) {
          mScrollSyncCurtainView.setVisibility(View.VISIBLE);
        }
        wm.updateViewLayout(mScrollSyncCurtainView, mScrollSyncCurtainLp);
        if (!mScrollSyncCurtainActive) {
          mScrollSyncCurtainActive = true;
          mScrollSyncCurtainShownAtMs = nowMs;
          hideMicroShieldOverlaysForScrollCurtain();
        }
      }

      Handler handler = getLockoutHandler();
      handler.removeCallbacks(mDismissScrollCurtainRunnable);
      handler.postDelayed(mDismissScrollCurtainRunnable, delayMs);
    } catch (Throwable t) {
      Log.w(TAG, "Error showing browser scroll-sync curtain", t);
    }
  }

  private void forwardCurtainSwipeGesture(
      float startX,
      float startY,
      long startMs,
      float sampleX,
      float sampleY,
      long sampleMs,
      float endX,
      float endY,
      long endMs) {
    DisplayMetrics dm = getResources().getDisplayMetrics();
    float maxX = Math.max(2f, dm.widthPixels - 2f);
    float maxY = Math.max(2f, dm.heightPixels - 2f);
    long effectiveSampleMs = sampleMs > startMs ? sampleMs : startMs;
    float effectiveSampleX = sampleMs > startMs ? sampleX : startX;
    float effectiveSampleY = sampleMs > startMs ? sampleY : startY;
    float[] proj =
        computeProjectedSwipeGesture(
            startX,
            startY,
            effectiveSampleX,
            effectiveSampleY,
            effectiveSampleMs,
            endX,
            endY,
            endMs,
            2f,
            maxX,
            2f,
            maxY);
    long durationMs = (long) proj[4];
    // Pause re-curtaining while the replayed stroke injects, then re-sync cleanly.
    mSuppressCurtainUntilMs = System.currentTimeMillis() + durationMs + 45L;
    dismissBrowserScrollSyncCurtain();
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
      return;
    }

    getLockoutHandler()
        .post(
            () -> {
              try {
                Path path = new Path();
                path.moveTo(proj[0], proj[1]);
                path.lineTo(proj[2], proj[3]);
                GestureDescription.Builder builder = new GestureDescription.Builder();
                builder.addStroke(new GestureDescription.StrokeDescription(path, 0L, durationMs));
                dispatchGesture(
                    builder.build(),
                    new AccessibilityService.GestureResultCallback() {
                      @Override
                      public void onCompleted(GestureDescription gestureDescription) {
                        syncActiveShieldsImmediate(false);
                      }

                      @Override
                      public void onCancelled(GestureDescription gestureDescription) {
                        syncActiveShieldsImmediate(false);
                      }
                    },
                    null);
              } catch (Throwable ignored) {
              }
            });
  }

  private void dismissBrowserScrollSyncCurtain() {
    Handler handler = getLockoutHandler();
    handler.removeCallbacks(mDismissScrollCurtainRunnable);
    handler.removeCallbacks(mOutsideTouchEarlySyncRunnable);
    if (Looper.myLooper() != Looper.getMainLooper()) {
      handler.post(this::dismissBrowserScrollSyncCurtain);
      return;
    }
    if (!mScrollSyncCurtainAttached || !mScrollSyncCurtainActive || mScrollSyncCurtainView == null) {
      return;
    }
    long now = System.currentTimeMillis();
    if (now > mSuppressCurtainUntilMs) {
      mSuppressCurtainUntilMs = now + CURTAIN_REARM_COOLDOWN_MS;
    }
    mScrollSyncCurtainActive = false;
    mScrollSyncCurtainLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
    if (mScrollSyncCurtainView.getVisibility() != View.GONE) {
      mScrollSyncCurtainView.setVisibility(View.GONE);
    }
    try {
      WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
      if (wm != null) {
        wm.updateViewLayout(mScrollSyncCurtainView, mScrollSyncCurtainLp);
      }
    } catch (Exception ignored) {
    }
  }

  @Override
  public void onInterrupt() {}
}
