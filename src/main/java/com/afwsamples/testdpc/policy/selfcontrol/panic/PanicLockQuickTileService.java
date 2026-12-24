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
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.os.Build.VERSION_CODES;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;
import com.afwsamples.testdpc.PolicyManagementActivity;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.Util;

/**
 * Dedicated Quick Settings Tile ("Panic Lock") for Android 7.0+ (API 24+):
 *
 * <ul>
 *   <li>Single tap when inactive immediately engages Panic Lock for the configured preset duration
 *       (safe tightening even from the lockscreen).
 *   <li>Single tap when active opens the Focus tab so users can extend, start a cooldown-gated
 *       early unlock, or enter their Accountability Partner Passcode (never unlocks directly).
 * </ul>
 */
@TargetApi(VERSION_CODES.N)
public class PanicLockQuickTileService extends TileService {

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
    boolean hasAdmin = Util.isDeviceOwner(this) || Util.isProfileOwner(this);
    if (!hasAdmin) {
      openFocusTab();
      return;
    }
    if (!PanicLockManager.isPanicLockActive(this)) {
      int durationMinutes = PanicLockManager.getQuickTileDurationMinutes(this);
      PanicLockManager.startPanicLockDirect(this, durationMinutes);
      updateTileState();
      Toast.makeText(
              this,
              getString(
                  R.string.self_control_panic_tile_started_toast,
                  PanicLockManager.formatCompactMinutes(durationMinutes)),
              Toast.LENGTH_SHORT)
          .show();
      return;
    }
    // Never allow unlocking directly from the Quick Settings tile.
    openFocusTab();
  }

  private void openFocusTab() {
    Runnable launchAction =
        () -> {
          Intent intent = new Intent(this, PolicyManagementActivity.class);
          intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
          intent.putExtra(
              PolicyManagementActivity.EXTRA_QUICK_ACTION,
              PolicyManagementActivity.QUICK_ACTION_OPEN_FOCUS);
          if (Build.VERSION.SDK_INT >= VERSION_CODES.UPSIDE_DOWN_CAKE) {
            PendingIntent pendingIntent =
                PendingIntent.getActivity(
                    this,
                    1,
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
    boolean hasAdmin = Util.isDeviceOwner(this) || Util.isProfileOwner(this);
    long remainingMillis = hasAdmin ? PanicLockManager.getPanicLockRemainingMillis(this) : 0L;
    boolean active = remainingMillis > 0L;
    int defaultMinutes = PanicLockManager.getQuickTileDurationMinutes(this);

    tile.setLabel(getString(R.string.self_control_panic_tile_label));
    if (Build.VERSION.SDK_INT >= VERSION_CODES.Q) {
      tile.setSubtitle(
          PanicLockManager.formatQuickTileSubtitle(
              hasAdmin, active, remainingMillis, defaultMinutes));
    }
    if (!hasAdmin) {
      tile.setState(Tile.STATE_UNAVAILABLE);
    } else {
      tile.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
    }
    tile.updateTile();
  }
}
