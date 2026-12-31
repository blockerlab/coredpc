/*
 * Copyright (C) 2017 The Android Open Source Project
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
package com.afwsamples.testdpc;

import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.LauncherApps;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build.VERSION;
import android.os.Build.VERSION_CODES;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;
import androidx.annotation.RequiresApi;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager;
import com.afwsamples.testdpc.policy.selfcontrol.alerts.AccountabilityAlertManager;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Persistent Device Owner service hardened against OEM battery optimizations and Ultra Power Saving
 * modes using:
 * 1. Direct Binder IPC {@link LauncherApps.Callback} (bypasses delayed broadcast queues).
 * 2. Event-driven triggers on {@code ACTION_SCREEN_ON}, {@code ACTION_USER_PRESENT},
 *    {@code ACTION_TIME_TICK}, and {@code ACTION_POWER_SAVE_MODE_CHANGED}.
 * 3. Exact {@code AlarmManager.setExactAndAllowWhileIdle} wakeups for leases and schedules.
 * 4. Low-priority Foreground Service shield when active background policies are enabled.
 *
 * @see {@link android.app.admin.DeviceAdminService}
 */
@RequiresApi(api = VERSION_CODES.O)
public class DeviceAdminService extends android.app.admin.DeviceAdminService {

  private static final String TAG = "DeviceAdminService";
  private static final long RECONCILE_INTERVAL_MS = 60_000L;
  private static final long FAST_RECOVER_INTERVAL_MS = 10_000L;
  private static final long BANKING_WATCHDOG_INTERVAL_MS = 500L;
  private static final String GUARD_CHANNEL_ID = "self_control_guard_channel";
  private static final int GUARD_NOTIFICATION_ID = 9941;
  private static volatile DeviceAdminService sInstance;

  private BroadcastReceiver mPackageChangedReceiver;
  private BroadcastReceiver mSystemEventReceiver;
  private LauncherApps mLauncherApps;
  private LauncherApps.Callback mLauncherAppsCallback;
  private ContentObserver mAccessibilitySettingObserver;
  private AppOpsManager.OnOpChangedListener mAppOpsListener;
  private ConnectivityManager.NetworkCallback mWifiNetworkCallback;

  private final Handler mHeartbeatHandler = new Handler(Looper.getMainLooper());
  private final Runnable mBankingWatchdogRunnable =
      new Runnable() {
        @Override
        public void run() {
          try {
            Context appCtx = getApplicationContext();
            if (SelfControlManager.checkBankingA11yPauseWatchdog(appCtx)) {
              mHeartbeatHandler.postDelayed(this, BANKING_WATCHDOG_INTERVAL_MS);
            }
          } catch (Throwable t) {
            Log.w(TAG, "Error in banking accessibility pause watchdog", t);
          }
        }
      };

  private void startBankingWatchdog() {
    mHeartbeatHandler.removeCallbacks(mBankingWatchdogRunnable);
    mHeartbeatHandler.postDelayed(mBankingWatchdogRunnable, 500L);
  }

  private void stopBankingWatchdog() {
    mHeartbeatHandler.removeCallbacks(mBankingWatchdogRunnable);
  }

  public static void notifyBankingPauseStarted(Context context) {
    DeviceAdminService svc = sInstance;
    if (svc != null) {
      svc.mHeartbeatHandler.post(
          () -> {
            svc.startBankingWatchdog();
            svc.updateForegroundGuardState();
          });
    }
  }

  public static void notifyBankingPauseEnded(Context context) {
    DeviceAdminService svc = sInstance;
    if (svc != null) {
      svc.mHeartbeatHandler.post(
          () -> {
            svc.stopBankingWatchdog();
            svc.updateForegroundGuardState();
          });
    }
  }
  private final Runnable mDebouncedPackageReconcileRunnable =
      () -> {
        try {
          SelfControlManager.reconcileSmartInstallPackages(getApplicationContext());
        } catch (Throwable t) {
          Log.w(TAG, "Error in debounced package reconciliation", t);
        }
      };

  private void scheduleDebouncedPackageReconcile() {
    mHeartbeatHandler.removeCallbacks(mDebouncedPackageReconcileRunnable);
    mHeartbeatHandler.postDelayed(mDebouncedPackageReconcileRunnable, 800L);
  }

  private static final ExecutorService RECONCILE_EXECUTOR =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "CoreDPC-Reconcile");
            t.setDaemon(true);
            return t;
          });
  private volatile long mLastReconcileElapsedMs = 0L;

  private void runReconcileAsync(Context appContext, boolean force) {
    long nowElapsed = SystemClock.elapsedRealtime();
    if (!force && mLastReconcileElapsedMs > 0L && (nowElapsed - mLastReconcileElapsedMs) < 45_000L) {
      return;
    }
    mLastReconcileElapsedMs = nowElapsed;
    RECONCILE_EXECUTOR.execute(
        () -> {
          try {
            if (SelfControlManager.isMigratedDormantLegacy(appContext)) {
              return;
            }
            SelfControlManager.reconcileSmartInstallPackages(appContext);
            SelfControlManager.scheduleNextExactReconcileAlarm(appContext);
            if (!com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService
                    .isServiceConnected()
                && !SelfControlManager.isBankingA11yPauseActive(appContext)) {
              SelfControlManager.healStuckAccessibilityServices(
                  appContext, false, "HeartbeatWatchdog");
            }
            mHeartbeatHandler.post(this::updateForegroundGuardState);
          } catch (Throwable t) {
            Log.w(TAG, "Error in background reconciliation", t);
          }
        });
  }

  private final Runnable mReconcileRunnable =
      new Runnable() {
        @Override
        public void run() {
          try {
            Context appContext = getApplicationContext();
            if (SelfControlManager.isMigratedDormantLegacy(appContext)) {
              stopSelf();
              return;
            }
            runReconcileAsync(appContext, false);
          } catch (Throwable t) {
            Log.w(TAG, "Error in heartbeat reconciliation", t);
          } finally {
            long nextDelay = RECONCILE_INTERVAL_MS;
            try {
              Context appContext = getApplicationContext();
              if (!com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService
                      .isServiceConnected()
                  && !SelfControlManager.isBankingA11yPauseActive(appContext)
                  && SelfControlManager.isLockAccessibilityInSettingsEnabled(appContext)) {
                nextDelay = FAST_RECOVER_INTERVAL_MS;
              }
            } catch (Throwable ignored) {
            }
            mHeartbeatHandler.postDelayed(this, nextDelay);
          }
        }
      };

  @Override
  public void onCreate() {
    super.onCreate();
    sInstance = this;
    updateForegroundGuardState();
    registerPackageChangesReceiver();
    registerDirectBinderLauncherCallback();
    registerSystemEventReceiver();
    registerAccessibilitySettingObserver();
    registerAppOpsWatchdog();
    registerWifiNetworkCallback();
    SelfControlManager.applyBrowserAndWebViewPolicies(this);
    if (SelfControlManager.isMigratedDormantLegacy(this)) {
      stopSelf();
      return;
    }
    SelfControlManager.reconcileAccessibilityTamperGuard(this);
    if (SelfControlManager.isBankingA11yPauseActive(this)) {
      startBankingWatchdog();
    }
    if (SelfControlManager.isCaptivePortalAssistActive(this)) {
      SelfControlManager.finishCaptivePortalAssist(this, "Service start");
    }
    mHeartbeatHandler.post(mReconcileRunnable);
    mHeartbeatHandler.postDelayed(
        () -> {
          Context appContext = getApplicationContext();
          if (!com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService
                  .isServiceConnected()
              && !SelfControlManager.isBankingA11yPauseActive(appContext)) {
            SelfControlManager.healStuckAccessibilityServices(
                appContext, true, "DeviceAdminService.onCreate");
          }
        },
        900L);
  }

  @Override
  public void onDestroy() {
    super.onDestroy();
    if (sInstance == this) {
      sInstance = null;
    }
    stopBankingWatchdog();
    mHeartbeatHandler.removeCallbacks(mReconcileRunnable);
    mHeartbeatHandler.removeCallbacks(mDebouncedPackageReconcileRunnable);
    unregisterPackageChangesReceiver();
    unregisterDirectBinderLauncherCallback();
    unregisterSystemEventReceiver();
    unregisterAccessibilitySettingObserver();
    unregisterAppOpsWatchdog();
    unregisterWifiNetworkCallback();
  }

  private void registerAccessibilitySettingObserver() {
    try {
      mAccessibilitySettingObserver =
          new ContentObserver(mHeartbeatHandler) {
            @Override
            public void onChange(boolean selfChange) {
              Log.i(TAG, "Accessibility Setting Observer triggered (selfChange=" + selfChange + ")");
              Context ctx = getApplicationContext();
              SelfControlManager.reconcileAccessibilityTamperGuard(ctx);
              SelfControlManager.reconcileCompanionGuardian(ctx);
            }
          };
      getContentResolver()
          .registerContentObserver(
              Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
              false,
              mAccessibilitySettingObserver);
    } catch (Exception ignored) {
    }
  }

  private void unregisterAccessibilitySettingObserver() {
    if (mAccessibilitySettingObserver != null) {
      try {
        getContentResolver().unregisterContentObserver(mAccessibilitySettingObserver);
      } catch (Exception ignored) {
      }
      mAccessibilitySettingObserver = null;
    }
  }

  private void registerAppOpsWatchdog() {
    try {
      AppOpsManager appOps = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
      if (appOps != null) {
        mAppOpsListener =
            new AppOpsManager.OnOpChangedListener() {
              @Override
              public void onOpChanged(String op, String packageName) {
                if (AppOpsManager.OPSTR_GET_USAGE_STATS.equals(op)) {
                  Log.i(TAG, "AppOps changed for OPSTR_GET_USAGE_STATS on package: " + packageName);
                  Context appCtx = getApplicationContext();
                  SelfControlManager.reconcileUsageStatsGuard(appCtx, packageName);
                  if (SelfControlManager.isBankingA11yPauseActive(appCtx)
                      && !SelfControlManager.hasUsageStatsPermission(appCtx)) {
                    SelfControlManager.endBankingA11yPause(appCtx, "Usage access revoked");
                  }
                }
              }
            };
        appOps.startWatchingMode(AppOpsManager.OPSTR_GET_USAGE_STATS, null, mAppOpsListener);
        Log.i(TAG, "Registered AppOps watchdog for Usage Access");
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed registering AppOps watchdog", e);
    }
  }

  private void unregisterAppOpsWatchdog() {
    if (mAppOpsListener != null) {
      try {
        AppOpsManager appOps = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
        if (appOps != null) {
          appOps.stopWatchingMode(mAppOpsListener);
        }
      } catch (Exception ignored) {
      }
      mAppOpsListener = null;
    }
  }

  private void updateForegroundGuardState() {
    try {
      Context context = getApplicationContext();
      if (!SelfControlManager.needsActiveBackgroundGuard(context)) {
        if (VERSION.SDK_INT >= VERSION_CODES.N) {
          stopForeground(Service.STOP_FOREGROUND_REMOVE);
        } else {
          stopForeground(true);
        }
        return;
      }
      NotificationManager nm =
          (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
      if (nm != null && nm.getNotificationChannel(GUARD_CHANNEL_ID) == null) {
        NotificationChannel channel =
            new NotificationChannel(
                GUARD_CHANNEL_ID,
                "Protection Service",
                NotificationManager.IMPORTANCE_MIN);
        channel.setShowBadge(false);
        channel.setDescription("Keeps protection active.");
        nm.createNotificationChannel(channel);
      }
      Notification notification =
          new Notification.Builder(this, GUARD_CHANNEL_ID)
              .setSmallIcon(R.drawable.ic_launcher)
              .setContentTitle(getString(R.string.notification_app_name))
              .setContentText("Active")
              .setOngoing(true)
              .setCategory(Notification.CATEGORY_SERVICE)
              .build();
      startForeground(GUARD_NOTIFICATION_ID, notification);
    } catch (Exception ignored) {
      // Fallback gracefully if foreground promotion is restricted in a particular boot phase
    }
  }

  private void registerDirectBinderLauncherCallback() {
    try {
      mLauncherApps = (LauncherApps) getSystemService(Context.LAUNCHER_APPS_SERVICE);
      if (mLauncherApps == null) {
        return;
      }
      mLauncherAppsCallback =
          new LauncherApps.Callback() {
            @Override
            public void onPackageRemoved(String packageName, UserHandle user) {}

            @Override
            public void onPackageAdded(String packageName, UserHandle user) {
              if (SelfControlManager.isSelfInitiatedPackageChangeRecent(packageName)) {
                return;
              }
              Context appContext = getApplicationContext();
              SelfControlManager.onNewPackageInstalled(appContext, packageName);
              scheduleDebouncedPackageReconcile();
            }

            @Override
            public void onPackageChanged(String packageName, UserHandle user) {
              if (SelfControlManager.isSelfInitiatedPackageChangeRecent(packageName)) {
                return;
              }
              // Only reconcile existing rules (leases/schedules). Never treat changed packages as new installs!
              scheduleDebouncedPackageReconcile();
            }

            @Override
            public void onPackagesAvailable(
                String[] packageNames, UserHandle user, boolean replacing) {
              scheduleDebouncedPackageReconcile();
            }

            @Override
            public void onPackagesUnavailable(
                String[] packageNames, UserHandle user, boolean replacing) {}
          };
      mLauncherApps.registerCallback(mLauncherAppsCallback, mHeartbeatHandler);
    } catch (Exception ignored) {
    }
  }

  private void unregisterDirectBinderLauncherCallback() {
    if (mLauncherApps != null && mLauncherAppsCallback != null) {
      try {
        mLauncherApps.unregisterCallback(mLauncherAppsCallback);
      } catch (Exception ignored) {
      }
      mLauncherAppsCallback = null;
    }
  }

  private void registerPackageChangesReceiver() {
    IntentFilter intentFilter = new IntentFilter();
    intentFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
    intentFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
    intentFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
    intentFilter.addDataScheme("package");
    mPackageChangedReceiver = new PackageMonitorReceiver();
    Context appContext = getApplicationContext();
    if (VERSION.SDK_INT >= VERSION_CODES.TIRAMISU) {
      appContext.registerReceiver(mPackageChangedReceiver, intentFilter, Context.RECEIVER_NOT_EXPORTED);
    } else {
      appContext.registerReceiver(mPackageChangedReceiver, intentFilter);
    }
  }

  private void unregisterPackageChangesReceiver() {
    if (mPackageChangedReceiver != null) {
      try {
        getApplicationContext().unregisterReceiver(mPackageChangedReceiver);
      } catch (IllegalArgumentException ignored) {
      }
      mPackageChangedReceiver = null;
    }
  }

  private void registerSystemEventReceiver() {
    IntentFilter filter = new IntentFilter();
    filter.addAction(Intent.ACTION_SCREEN_ON);
    filter.addAction(Intent.ACTION_SCREEN_OFF);
    filter.addAction(Intent.ACTION_USER_PRESENT);
    filter.addAction(Intent.ACTION_TIME_TICK);
    filter.addAction(Intent.ACTION_TIME_CHANGED);
    filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
    filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
    if (VERSION.SDK_INT >= VERSION_CODES.M) {
      filter.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
    }
    mSystemEventReceiver =
        new BroadcastReceiver() {
          @Override
          public void onReceive(Context context, Intent intent) {
            try {
              Context appContext = context.getApplicationContext();
              String action = intent != null ? intent.getAction() : null;
              if (Intent.ACTION_SCREEN_OFF.equals(action)
                  && SelfControlManager.isBankingA11yPauseActive(appContext)) {
                SelfControlManager.endBankingA11yPause(appContext, "Screen turned off");
              }
              boolean force = !Intent.ACTION_TIME_TICK.equals(action);
              runReconcileAsync(appContext, force);
            } catch (Throwable t) {
              Log.w(TAG, "Error handling system event broadcast", t);
            }
          }
        };
    Context appContext = getApplicationContext();
    if (VERSION.SDK_INT >= VERSION_CODES.TIRAMISU) {
      appContext.registerReceiver(mSystemEventReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
    } else {
      appContext.registerReceiver(mSystemEventReceiver, filter);
    }
  }

  private void unregisterSystemEventReceiver() {
    if (mSystemEventReceiver != null) {
      try {
        getApplicationContext().unregisterReceiver(mSystemEventReceiver);
      } catch (IllegalArgumentException ignored) {
      }
      mSystemEventReceiver = null;
    }
  }

  private void registerWifiNetworkCallback() {
    if (VERSION.SDK_INT < VERSION_CODES.Q) {
      return;
    }
    try {
      ConnectivityManager cm = getSystemService(ConnectivityManager.class);
      if (cm == null) {
        return;
      }
      NetworkRequest request =
          new NetworkRequest.Builder()
              .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
              .build();
      mWifiNetworkCallback =
          new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
              SelfControlManager.onWifiNetworkCapabilitiesChanged(
                  getApplicationContext(), network, capabilities);
            }

            @Override
            public void onLost(Network network) {
              SelfControlManager.onWifiNetworkLost(getApplicationContext(), network);
            }
          };
      cm.registerNetworkCallback(request, mWifiNetworkCallback);
    } catch (Exception e) {
      // Ignore if network callback registration is restricted
    }
  }

  private void unregisterWifiNetworkCallback() {
    if (mWifiNetworkCallback != null) {
      try {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm != null) {
          cm.unregisterNetworkCallback(mWifiNetworkCallback);
        }
      } catch (Exception ignored) {
      }
      mWifiNetworkCallback = null;
    }
  }

  @Override
  protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
    if (writer != null) {
      writer.println("CoreDPC DeviceAdminService: shell command interface disabled for security.");
    }
  }
}
