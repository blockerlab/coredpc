/*
 * Copyright (C) 2016 The Android Open Source Project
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

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import android.util.Log;
import com.afwsamples.testdpc.common.Util;
import com.afwsamples.testdpc.comp.BindDeviceAdminServiceHelper;
import com.afwsamples.testdpc.comp.DeviceOwnerService;
import com.afwsamples.testdpc.comp.IDeviceOwnerService;
import com.afwsamples.testdpc.policy.selfcontrol.CoreDpcBuildConfig;
import com.afwsamples.testdpc.policy.selfcontrol.GitHubUpdateManager;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager;

public class BootReceiver extends BroadcastReceiver {

  @Override
  public void onReceive(Context context, Intent intent) {
    if (context == null || intent == null) {
      return;
    }
    if (SelfControlManager.isMigratedDormantLegacy(context)) {
      return;
    }
    final String action = intent.getAction();
    final boolean isBootAction =
        Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
            || Intent.ACTION_BOOT_COMPLETED.equals(action)
            || "android.intent.action.QUICKBOOT_POWERON".equals(action);
    final boolean isReconcileAction =
        isBootAction
            || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
            || SelfControlManager.ACTION_ALARM_RECONCILE.equals(action);

    if (isReconcileAction) {
      final Context safeContext =
          context.getApplicationContext() != null ? context.getApplicationContext() : context;
      final PendingResult pendingResult = goAsync();
      new Thread(
              () -> {
                try {
                  SelfControlManager.reconcileSmartInstallPackages(safeContext);
                  SelfControlManager.scheduleNextExactReconcileAlarm(safeContext);
                  SelfControlManager.applyBrowserAndWebViewPolicies(safeContext);
                  if (isBootAction && SelfControlManager.isBankingA11yPauseActive(safeContext)) {
                    SelfControlManager.endBankingA11yPause(safeContext, "System reboot");
                  }
                  if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
                    boolean shouldBounceSelf =
                        SelfControlManager.isLockAccessibilityInSettingsEnabled(safeContext)
                            || SelfControlManager.isAccessibilityGuardServiceEnabled(safeContext);
                    SelfControlManager.healStuckAccessibilityServices(
                        safeContext, shouldBounceSelf, "ACTION_MY_PACKAGE_REPLACED");
                    if (isUserUnlockedCompat(safeContext)
                        && SelfControlManager.consumePendingRelaunchAfterUpdate(
                            safeContext, System.currentTimeMillis())) {
                      try {
                        Intent relaunch = new Intent(safeContext, PolicyManagementActivity.class);
                        relaunch.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                        safeContext.startActivity(relaunch);
                      } catch (Exception e) {
                        Log.w("BootReceiver", "Could not relaunch UI after update", e);
                      }
                    }
                  } else {
                    SelfControlManager.reconcileAccessibilityTamperGuard(safeContext);
                    if (!SelfControlAccessibilityService.isServiceConnected()
                        && !SelfControlManager.isBankingA11yPauseActive(safeContext)) {
                      SelfControlManager.healStuckAccessibilityServices(
                          safeContext, false, String.valueOf(action));
                    }
                  }
                  SelfControlManager.checkAndNotifyZeroDelay(safeContext);
                  if (isUserUnlockedCompat(safeContext)
                      && CoreDpcBuildConfig.isLegacyBridge(safeContext)
                      && !SelfControlManager.isMigratedToNewPackage(safeContext)) {
                    SelfControlManager.postOneTimeLegacyMigrationNotificationIfNeeded(safeContext);
                  }
                  if (isUserUnlockedCompat(safeContext)
                      && CoreDpcBuildConfig.isSelfUpdaterEnabled(safeContext)
                      && !CoreDpcBuildConfig.isLegacyBridge(safeContext)) {
                    GitHubUpdateManager.checkAndAutoUpdateIfDue(safeContext);
                  }
                  if (isBootAction && SelfControlManager.isCaptivePortalAssistActive(safeContext)) {
                    SelfControlManager.finishCaptivePortalAssist(safeContext, "System reboot");
                  }
                } catch (Throwable t) {
                  Log.w("BootReceiver", "Error during boot/alarm reconciliation", t);
                } finally {
                  if (pendingResult != null) {
                    pendingResult.finish();
                  }
                }
              },
              "BootReceiverReconcile")
          .start();
    }
    if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
      if (!Util.isProfileOwner(context)
          || Util.getBindDeviceAdminTargetUsers(context).size() == 0) {
        return;
      }
      // We are a profile owner and can bind to the device owner - let's notify the device
      // owner that we are up and running (i.e. our user was just started and/or unlocked)
      UserHandle targetUser = Util.getBindDeviceAdminTargetUsers(context).get(0);
      BindDeviceAdminServiceHelper<IDeviceOwnerService> helper =
          createBindDeviceOwnerServiceHelper(context, targetUser);
      helper.crossUserCall(service -> service.notifyUserIsUnlocked(Process.myUserHandle()));
    }
  }

  private static boolean isUserUnlockedCompat(Context context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
      return true;
    }
    UserManager um = context.getSystemService(UserManager.class);
    return um != null && um.isUserUnlocked();
  }

  private BindDeviceAdminServiceHelper<IDeviceOwnerService> createBindDeviceOwnerServiceHelper(
      Context context, UserHandle targetUserHandle) {
    return new BindDeviceAdminServiceHelper<>(
        context, DeviceOwnerService.class, IDeviceOwnerService.Stub::asInterface, targetUserHandle);
  }
}
