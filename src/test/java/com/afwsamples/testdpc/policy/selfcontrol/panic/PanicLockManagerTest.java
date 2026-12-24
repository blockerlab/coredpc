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

import static com.google.common.truth.Truth.assertThat;

import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class PanicLockManagerTest {

  @Test
  public void computeRemainingMillis_clampsAtZero() {
    assertThat(PanicLockManager.computeRemainingMillis(5_000L, 2_000L)).isEqualTo(3_000L);
    assertThat(PanicLockManager.computeRemainingMillis(5_000L, 5_000L)).isEqualTo(0L);
    assertThat(PanicLockManager.computeRemainingMillis(5_000L, 9_000L)).isEqualTo(0L);
  }

  @Test
  public void computeExtendedEndMillis_handlesActiveExpiredAndMinClamp() {
    long now = 10_000_000L;
    long activeEnd = now + TimeUnit.MINUTES.toMillis(30);
    assertThat(PanicLockManager.computeExtendedEndMillis(activeEnd, now, 15))
        .isEqualTo(now + TimeUnit.MINUTES.toMillis(45));

    long expiredEnd = now - TimeUnit.MINUTES.toMillis(20);
    assertThat(PanicLockManager.computeExtendedEndMillis(expiredEnd, now, 30))
        .isEqualTo(now + TimeUnit.MINUTES.toMillis(30));

    assertThat(PanicLockManager.computeExtendedEndMillis(0L, now, 0))
        .isEqualTo(now + TimeUnit.MINUTES.toMillis(1));
    assertThat(PanicLockManager.computeExtendedEndMillis(0L, now, -5))
        .isEqualTo(now + TimeUnit.MINUTES.toMillis(1));
  }

  @Test
  public void clampQuickTileDurationMinutes_respectsBounds() {
    assertThat(PanicLockManager.clampQuickTileDurationMinutes(0)).isEqualTo(1);
    assertThat(PanicLockManager.clampQuickTileDurationMinutes(-10)).isEqualTo(1);
    assertThat(PanicLockManager.clampQuickTileDurationMinutes(60)).isEqualTo(60);
    assertThat(PanicLockManager.clampQuickTileDurationMinutes(1440)).isEqualTo(1440);
    assertThat(PanicLockManager.clampQuickTileDurationMinutes(9999)).isEqualTo(1440);
  }

  @Test
  public void computeEarlyUnlockDelayMillis_enforcesHard15MinFloor() {
    long min15 = TimeUnit.MINUTES.toMillis(15);
    long min30 = TimeUnit.MINUTES.toMillis(30);
    long min60 = TimeUnit.MINUTES.toMillis(60);

    assertThat(PanicLockManager.computeEarlyUnlockDelayMillis(0L, 0L)).isEqualTo(min15);
    assertThat(
            PanicLockManager.computeEarlyUnlockDelayMillis(
                TimeUnit.MINUTES.toMillis(5), TimeUnit.MINUTES.toMillis(10)))
        .isEqualTo(min15);
    assertThat(PanicLockManager.computeEarlyUnlockDelayMillis(min30, min15)).isEqualTo(min30);
    assertThat(PanicLockManager.computeEarlyUnlockDelayMillis(min30, min60)).isEqualTo(min60);
  }

  @Test
  public void formatCompactMinutesAndQuickTileSubtitle() {
    assertThat(PanicLockManager.formatCompactMinutes(15)).isEqualTo("15m");
    assertThat(PanicLockManager.formatCompactMinutes(60)).isEqualTo("1h");
    assertThat(PanicLockManager.formatCompactMinutes(90)).isEqualTo("1h 30m");
    assertThat(PanicLockManager.formatCompactMinutes(1440)).isEqualTo("24h");

    assertThat(PanicLockManager.formatQuickTileSubtitle(false, false, 0L, 60))
        .isEqualTo("Setup needed");
    assertThat(PanicLockManager.formatQuickTileSubtitle(true, false, 0L, 60))
        .isEqualTo("Tap to lock (1h)");
    assertThat(PanicLockManager.formatQuickTileSubtitle(true, false, 0L, 0))
        .isEqualTo("Tap to lock (1m)");
    assertThat(
            PanicLockManager.formatQuickTileSubtitle(
                true, true, TimeUnit.MINUTES.toMillis(12), 60))
        .endsWith(" left");
  }
}
