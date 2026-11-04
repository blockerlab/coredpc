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

import static com.google.common.truth.Truth.assertThat;

import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager.PendingChange;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Automated test suite verifying the security-critical cooldown queue, timer logic,
 * expiration windows, JSON serialization, priority sorting, and duration formatting.
 */
@RunWith(JUnit4.class)
public class PendingChangeTest {

  @Test
  public void pendingChange_beforeCooldownExpires_isNotReadyAndCalculatesRemaining() {
    long requestedAt = 1_000_000L;
    long delayMillis = TimeUnit.MINUTES.toMillis(15);
    long readyAt = requestedAt + delayMillis;

    PendingChange change =
        new PendingChange(
            "test_change_1",
            SelfControlManager.ACTION_TYPE_UNSUSPEND_APP,
            "com.example.distraction",
            "0",
            "Unsuspend com.example.distraction",
            requestedAt,
            readyAt);

    long nowDuringCooldown = requestedAt + TimeUnit.MINUTES.toMillis(5);

    assertThat(change.isReady(nowDuringCooldown)).isFalse();
    assertThat(change.isExpired(nowDuringCooldown)).isFalse();
    assertThat(change.getRemainingMillis(nowDuringCooldown))
        .isEqualTo(TimeUnit.MINUTES.toMillis(10));
  }

  @Test
  public void pendingChange_exactCooldownElapsed_becomesReady() {
    long requestedAt = 1_000_000L;
    long delayMillis = TimeUnit.MINUTES.toMillis(15);
    long readyAt = requestedAt + delayMillis;

    PendingChange change =
        new PendingChange(
            "test_change_2",
            SelfControlManager.ACTION_TYPE_SET_DELAY,
            "",
            "5",
            "Set Cooldown Delay to 5m",
            requestedAt,
            readyAt);

    assertThat(change.isReady(readyAt)).isTrue();
    assertThat(change.isExpired(readyAt)).isFalse();
    assertThat(change.getRemainingMillis(readyAt)).isEqualTo(0L);
  }

  @Test
  public void pendingChange_withinApplyWindow_staysReadyAndHasRemainingWindow() {
    long requestedAt = 1_000_000L;
    long readyAt = requestedAt + TimeUnit.MINUTES.toMillis(15);

    PendingChange change =
        new PendingChange(
            "test_change_3",
            SelfControlManager.ACTION_TYPE_UNSUSPEND_APP,
            "com.example.app",
            "30",
            "Unsuspend with 30m lease",
            requestedAt,
            readyAt);

    // Apply window is 60 minutes; at 20 minutes after ready, it must still be ready to apply
    long twentyMinutesAfterReady = readyAt + TimeUnit.MINUTES.toMillis(20);

    assertThat(change.isReady(twentyMinutesAfterReady)).isTrue();
    assertThat(change.isExpired(twentyMinutesAfterReady)).isFalse();
    assertThat(change.getRemainingApplyWindowMillis(twentyMinutesAfterReady))
        .isEqualTo(SelfControlManager.APPLY_WINDOW_MILLIS - TimeUnit.MINUTES.toMillis(20));
  }

  @Test
  public void pendingChange_past60MinuteApplyWindow_expiresAndCannotBeApplied() {
    long requestedAt = 1_000_000L;
    long readyAt = requestedAt + TimeUnit.MINUTES.toMillis(15);

    PendingChange change =
        new PendingChange(
            "test_change_4",
            SelfControlManager.ACTION_TYPE_SET_DELAY,
            "",
            "0",
            "Set Cooldown Delay to 0m",
            requestedAt,
            readyAt);

    long afterApplyWindow = readyAt + SelfControlManager.APPLY_WINDOW_MILLIS + 1000L;

    assertThat(change.isExpired(afterApplyWindow)).isTrue();
    // Security check: Once expired, isReady MUST return false so it cannot be executed
    assertThat(change.isReady(afterApplyWindow)).isFalse();
    assertThat(change.getRemainingApplyWindowMillis(afterApplyWindow)).isEqualTo(0L);
  }

  @Test
  public void pendingChange_zeroDelay_isImmediatelyReady() {
    long requestedAt = 5_000_000L;
    long readyAt = requestedAt; // 0 delay

    PendingChange change =
        new PendingChange(
            "test_change_zero_delay",
            SelfControlManager.ACTION_TYPE_SET_INSTANT_TIGHTENING,
            "",
            "true",
            "Enable Instant Tightening",
            requestedAt,
            readyAt);

    assertThat(change.isReady(requestedAt)).isTrue();
    assertThat(change.isExpired(requestedAt)).isFalse();
    assertThat(change.getRemainingMillis(requestedAt)).isEqualTo(0L);
  }

  @Test
  public void pendingChange_jsonSerializationRoundTrip_preservesAllAttributes() throws Exception {
    PendingChange original =
        new PendingChange(
            "unsuspend:com.social.app",
            SelfControlManager.ACTION_TYPE_UNSUSPEND_APP,
            "com.social.app",
            "45",
            "Unlock Social App for 45m",
            1_600_000_000_000L,
            1_600_000_900_000L);

    JSONObject json = original.toJson();
    PendingChange restored = PendingChange.fromJson(json);

    assertThat(restored.id).isEqualTo(original.id);
    assertThat(restored.actionType).isEqualTo(original.actionType);
    assertThat(restored.targetKey).isEqualTo(original.targetKey);
    assertThat(restored.targetValue).isEqualTo(original.targetValue);
    assertThat(restored.displayTitle).isEqualTo(original.displayTitle);
    assertThat(restored.requestedAtMillis).isEqualTo(original.requestedAtMillis);
    assertThat(restored.readyAtMillis).isEqualTo(original.readyAtMillis);
  }

  @Test
  public void pendingChange_priorityQueueSorting_sortsEarliestReadyFirst() {
    PendingChange early =
        new PendingChange("id1", "type", "key", "val", "Early", 1000L, 2000L);
    PendingChange middle =
        new PendingChange("id2", "type", "key", "val", "Middle", 1000L, 5000L);
    PendingChange late =
        new PendingChange("id3", "type", "key", "val", "Late", 1000L, 9000L);

    List<PendingChange> list = new ArrayList<>();
    list.add(late);
    list.add(early);
    list.add(middle);

    Collections.sort(list);

    assertThat(list.get(0)).isEqualTo(early);
    assertThat(list.get(1)).isEqualTo(middle);
    assertThat(list.get(2)).isEqualTo(late);
  }

  @Test
  public void formatDuration_correctlyFormatsAllTimeRanges() {
    assertThat(SelfControlManager.formatDuration(0)).isEqualTo("0s");
    assertThat(SelfControlManager.formatDuration(-1000)).isEqualTo("0s");
    assertThat(SelfControlManager.formatDuration(45_000)).isEqualTo("45s");
    assertThat(SelfControlManager.formatDuration(90_000)).isEqualTo("1m 30s");
    assertThat(
            SelfControlManager.formatDuration(
                TimeUnit.HOURS.toMillis(2) + TimeUnit.MINUTES.toMillis(15) + 3000))
        .isEqualTo("2h 15m 3s");
    assertThat(
            SelfControlManager.formatDuration(
                TimeUnit.DAYS.toMillis(3)
                    + TimeUnit.HOURS.toMillis(4)
                    + TimeUnit.MINUTES.toMillis(5)
                    + 6000))
        .isEqualTo("3d 4h 5m 6s");
  }

  @Test
  public void baselineSafetyVault_defaultPoliciesAndActionMapping_areAccurate() {
    assertThat(SelfControlManager.DEFAULT_BASELINE_FLOOR_MINUTES).isEqualTo(15);

    java.util.Set<String> defaults = SelfControlManager.getDefaultBaselinePolicies();
    assertThat(defaults).contains(SelfControlManager.BASELINE_POLICY_ADULT_PACK);
    assertThat(defaults).contains(SelfControlManager.BASELINE_POLICY_SAFESEARCH);
    assertThat(defaults).contains(SelfControlManager.BASELINE_POLICY_PRIVATE_DNS);
    assertThat(defaults).contains(SelfControlManager.BASELINE_POLICY_LOCK_ACCESSIBILITY);
    assertThat(defaults).contains(SelfControlManager.BASELINE_POLICY_DATE_TIME);
    assertThat(defaults).contains(SelfControlManager.BASELINE_POLICY_SAFE_BOOT);
    assertThat(defaults).contains(SelfControlManager.BASELINE_POLICY_UNMANAGED_BROWSERS);

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_BLOCK_UNMANAGED_BROWSERS, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_UNMANAGED_BROWSERS);

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_ALLOWED_UNMANAGED_BROWSERS, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_UNMANAGED_BROWSERS);

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION,
                android.os.UserManager.DISALLOW_CONFIG_DATE_TIME))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_DATE_TIME);

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION,
                android.os.UserManager.DISALLOW_SAFE_BOOT))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_SAFE_BOOT);

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_BUILTIN_ADULT_PACK, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_ADULT_PACK);

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_BROWSER_POLICY, "ForceGoogleSafeSearch"))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_SAFESEARCH);

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_PRIVATE_DNS, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_PRIVATE_DNS);

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_LOCK_ACCESSIBILITY_SETTINGS, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_LOCK_ACCESSIBILITY);

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_BASELINE_FLOOR, ""))
        .isEqualTo("baseline_vault_self");

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_UNSUSPEND_APP, "com.example.distraction"))
        .isNull();
  }
}
