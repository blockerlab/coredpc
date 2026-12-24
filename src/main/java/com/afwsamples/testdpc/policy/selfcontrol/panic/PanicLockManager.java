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

package com.afwsamples.testdpc.policy.selfcontrol.panic;

import android.annotation.TargetApi;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Build.VERSION_CODES;
import android.service.quicksettings.TileService;
import android.util.Log;
import com.afwsamples.testdpc.DeviceAdminReceiver;
import com.afwsamples.testdpc.common.Util;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Manages One-Tap Immediate Device Lockdown (Panic Lock) sessions, target app sets,
 * Quick Settings Tile preset duration, and tile refresh signaling.
 */
public final class PanicLockManager {

  private static final String TAG = "PanicLockManager";

  public static final int DEFAULT_QUICK_TILE_DURATION_MINUTES = 60;
  public static final int MIN_DURATION_MINUTES = 1;
  public static final int MAX_QUICK_TILE_DURATION_MINUTES = 1440;
  private static final long MIN_EARLY_UNLOCK_DELAY_MILLIS = TimeUnit.MINUTES.toMillis(15);

  private PanicLockManager() {}

  // --- Pure Testable Helpers ---

  public static long computeRemainingMillis(long endMillis, long nowMillis) {
    return Math.max(0L, endMillis - nowMillis);
  }

  public static long computeExtendedEndMillis(
      long currentEndMillis, long nowMillis, int addMinutes) {
    long base = Math.max(nowMillis, currentEndMillis);
    return base + TimeUnit.MINUTES.toMillis(Math.max(MIN_DURATION_MINUTES, addMinutes));
  }

  public static int clampQuickTileDurationMinutes(int minutes) {
    if (minutes < MIN_DURATION_MINUTES) {
      return MIN_DURATION_MINUTES;
    }
    if (minutes > MAX_QUICK_TILE_DURATION_MINUTES) {
      return MAX_QUICK_TILE_DURATION_MINUTES;
    }
    return minutes;
  }

  public static long computeEarlyUnlockDelayMillis(
      long generalDelayMillis, long baselineFloorMillis) {
    long configured = Math.max(generalDelayMillis, baselineFloorMillis);
    return Math.max(MIN_EARLY_UNLOCK_DELAY_MILLIS, configured);
  }

  public static String formatCompactMinutes(int minutes) {
    int safe = Math.max(MIN_DURATION_MINUTES, minutes);
    if (safe < 60) {
      return safe + "m";
    }
    int hours = safe / 60;
    int remMinutes = safe % 60;
    if (remMinutes == 0) {
      return hours + "h";
    }
    return hours + "h " + remMinutes + "m";
  }

  public static String formatQuickTileSubtitle(
      boolean hasAdmin, boolean active, long remainingMillis, int defaultDurationMinutes) {
    if (!hasAdmin) {
      return "Setup needed";
    }
    if (active) {
      return SelfControlManager.formatDuration(remainingMillis) + " left";
    }
    return "Tap to lock ("
        + formatCompactMinutes(clampQuickTileDurationMinutes(defaultDurationMinutes))
        + ")";
  }

  // --- State & Target Apps ---

  public static long getPanicLockEndMillis(Context context) {
    return SelfControlManager.getPrefs(context)
        .getLong(SelfControlManager.KEY_PANIC_LOCK_END_MILLIS, 0L);
  }

  public static long getPanicLockRemainingMillis(Context context) {
    return computeRemainingMillis(getPanicLockEndMillis(context), System.currentTimeMillis());
  }

  public static boolean isPanicLockActive(Context context) {
    return getPanicLockRemainingMillis(context) > 0L;
  }

  public static Set<String> getPanicLockPackages(Context context) {
    Set<String> saved =
        SelfControlManager.getPrefs(context)
            .getStringSet(SelfControlManager.KEY_PANIC_LOCK_PACKAGES, Collections.emptySet());
    if (!saved.isEmpty()) {
      return new HashSet<>(saved);
    }
    // Default Panic Lock targets: all installed browsers + common social/video apps
    Set<String> defaults =
        new HashSet<>(SelfControlManager.getDefaultBrowserPackagesForLockdown(context));
    defaults.add("com.google.android.youtube");
    defaults.add("com.instagram.android");
    defaults.add("com.zhiliaoapp.musically");
    defaults.add("com.ss.android.ugc.trill");
    defaults.add("com.twitter.android");
    defaults.add("com.reddit.frontpage");
    defaults.add("org.telegram.messenger");
    defaults.add("org.telegram.messenger.web");
    return defaults;
  }

  public static void setPanicLockPackagesDirect(Context context, Set<String> packages) {
    Set<String> copy = packages == null ? Collections.emptySet() : new HashSet<>(packages);
    SelfControlManager.getPrefs(context)
        .edit()
        .putStringSet(SelfControlManager.KEY_PANIC_LOCK_PACKAGES, copy)
        .apply();
  }

  public static int getQuickTileDurationMinutes(Context context) {
    int stored =
        SelfControlManager.getPrefs(context)
            .getInt(
                SelfControlManager.KEY_PANIC_TILE_DURATION_MINUTES,
                DEFAULT_QUICK_TILE_DURATION_MINUTES);
    return clampQuickTileDurationMinutes(stored);
  }

  public static void setQuickTileDurationMinutes(Context context, int minutes) {
    int clamped = clampQuickTileDurationMinutes(minutes);
    SelfControlManager.getPrefs(context)
        .edit()
        .putInt(SelfControlManager.KEY_PANIC_TILE_DURATION_MINUTES, clamped)
        .apply();
    notifyQuickTileStateChanged(context);
  }

  public static int autoPopulatePanicLockTargets(Context context) {
    Set<String> detected = SelfControlManager.autoDetectDistractionApps(context);
    setPanicLockPackagesDirect(context, detected);
    return detected.size();
  }

  // --- Enforcement & Lifecycle ---

  @TargetApi(VERSION_CODES.N)
  public static void startPanicLockDirect(Context context, int durationMinutes) {
    startPanicLockInternal(context, durationMinutes, false);
  }

  @TargetApi(VERSION_CODES.N)
  public static void startNfcPanicLockDirect(Context context, int durationMinutes) {
    startPanicLockInternal(context, durationMinutes, true);
  }

  @TargetApi(VERSION_CODES.N)
  private static void startPanicLockInternal(
      Context context, int durationMinutes, boolean allowNfcUnlock) {
    long endMillis =
        System.currentTimeMillis()
            + TimeUnit.MINUTES.toMillis(Math.max(MIN_DURATION_MINUTES, durationMinutes));
    SelfControlManager.getPrefs(context)
        .edit()
        .putLong(SelfControlManager.KEY_PANIC_LOCK_END_MILLIS, endMillis)
        .putBoolean(SelfControlManager.KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED, allowNfcUnlock)
        .apply();
    reconcilePanicLock(context);
    SelfControlManager.scheduleNextExactReconcileAlarm(context);
    notifyQuickTileStateChanged(context);
  }

  @TargetApi(VERSION_CODES.N)
  public static void extendPanicLockDirect(Context context, int durationMinutes) {
    long now = System.currentTimeMillis();
    long newEnd = computeExtendedEndMillis(getPanicLockEndMillis(context), now, durationMinutes);
    SelfControlManager.getPrefs(context)
        .edit()
        .putLong(SelfControlManager.KEY_PANIC_LOCK_END_MILLIS, newEnd)
        .apply();
    reconcilePanicLock(context);
    SelfControlManager.scheduleNextExactReconcileAlarm(context);
    notifyQuickTileStateChanged(context);
  }

  @TargetApi(VERSION_CODES.N)
  public static void setPanicLockEndMillisDirect(Context context, long endMillis) {
    SelfControlManager.getPrefs(context)
        .edit()
        .putLong(SelfControlManager.KEY_PANIC_LOCK_END_MILLIS, Math.max(0L, endMillis))
        .apply();
    reconcilePanicLock(context);
    SelfControlManager.scheduleNextExactReconcileAlarm(context);
    notifyQuickTileStateChanged(context);
  }

  @TargetApi(VERSION_CODES.N)
  public static void clearPanicLockDirect(Context context) {
    SelfControlManager.getPrefs(context)
        .edit()
        .putLong(SelfControlManager.KEY_PANIC_LOCK_END_MILLIS, 0L)
        .putBoolean(SelfControlManager.KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED, false)
        .apply();
    reconcilePanicLock(context);
    SelfControlManager.scheduleNextExactReconcileAlarm(context);
    notifyQuickTileStateChanged(context);
  }

  @TargetApi(VERSION_CODES.N)
  public static void reconcilePanicLock(Context context) {
    if (Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    SharedPreferences prefs = SelfControlManager.getPrefs(context);
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);
    Set<String> suspendedByPanic =
        new HashSet<>(
            prefs.getStringSet(
                SelfControlManager.KEY_PANIC_CURRENTLY_SUSPENDED, Collections.emptySet()));

    if (isPanicLockActive(context)) {
      for (String pkg : getPanicLockPackages(context)) {
        if (SelfControlManager.isExemptSystemPackage(context, pkg)) {
          continue;
        }
        try {
          if (!dpm.isPackageSuspended(admin, pkg)) {
            dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
          }
          suspendedByPanic.add(pkg);
        } catch (Exception e) {
          Log.w(TAG, "Failed suspending panic target pkg: " + pkg, e);
        }
      }
      prefs
          .edit()
          .putStringSet(SelfControlManager.KEY_PANIC_CURRENTLY_SUSPENDED, suspendedByPanic)
          .apply();
    } else if (!suspendedByPanic.isEmpty()) {
      prefs
          .edit()
          .putStringSet(SelfControlManager.KEY_PANIC_CURRENTLY_SUSPENDED, Collections.emptySet())
          .putLong(SelfControlManager.KEY_PANIC_LOCK_END_MILLIS, 0L)
          .putBoolean(SelfControlManager.KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED, false)
          .apply();
      SelfControlManager.unsuspendPackagesIfUnheld(context, suspendedByPanic);
      notifyQuickTileStateChanged(context);
    }
  }

  public static void notifyQuickTileStateChanged(Context context) {
    if (context == null || Build.VERSION.SDK_INT < VERSION_CODES.N) {
      return;
    }
    try {
      TileService.requestListeningState(
          context, new ComponentName(context, PanicLockQuickTileService.class));
    } catch (Exception ignored) {
    }
  }
}
