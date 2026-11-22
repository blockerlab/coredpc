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

import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.os.Build.VERSION_CODES;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import com.afwsamples.testdpc.PolicyManagementActivity;

/**
 * Quick Settings Tile ("CoreDPC Shield") for Android 7.0+ (API 24+):
 * <ul>
 *   <li>Displays live active status and today's blocked-trigger count.
 *   <li>Single tap launches the floating Element Picker overlay directly over the underlying app
 *       when Accessibility Guard is running, or opens CoreDPC when setup is needed.
 * </ul>
 */
@TargetApi(VERSION_CODES.N)
public class SelfControlQuickTileService extends TileService {

  @Override
  public void onStartListening() {
    super.onStartListening();
    updateTileState();
  }

  @Override
  public void onTileAdded() {
    super.onTileAdded();
    updateTileState();
  }

  @Override
  public void onClick() {
    super.onClick();
    if (SelfControlAccessibilityService.startSmartElementPickerFromQuickTile()) {
      updateTileState();
      return;
    }
    Runnable launchAction =
        () -> {
          Intent intent = new Intent(this, PolicyManagementActivity.class);
          intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
          intent.putExtra(
              PolicyManagementActivity.EXTRA_QUICK_ACTION,
              PolicyManagementActivity.QUICK_ACTION_OPEN_SHIELDS);
          if (Build.VERSION.SDK_INT >= VERSION_CODES.UPSIDE_DOWN_CAKE) {
            PendingIntent pendingIntent =
                PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            startActivityAndCollapse(pendingIntent);
          } else {
            startActivityAndCollapse(intent);
          }
        };
    if (isLocked()) {
      unlockAndRun(launchAction);
    } else {
      launchAction.run();
    }
  }

  private void updateTileState() {
    Tile tile = getQsTile();
    if (tile == null) {
      return;
    }
    boolean guardRunning = SelfControlManager.isAccessibilityGuardServiceRunning(this);
    boolean hasPolicies = SelfControlManager.hasAnyActiveSelfControlPolicies(this);
    int todayCount = SelfControlManager.getTodayBlockedCount(this);
    tile.setLabel("Pick Element");
    if (Build.VERSION.SDK_INT >= VERSION_CODES.Q) {
      String status = guardRunning ? "Shield Active" : "Tap to Open";
      if (todayCount > 0) {
        status = status + " • " + todayCount + " blocked";
      }
      tile.setSubtitle(status);
    }
    tile.setState((guardRunning && hasPolicies) ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
    tile.updateTile();
  }
}
