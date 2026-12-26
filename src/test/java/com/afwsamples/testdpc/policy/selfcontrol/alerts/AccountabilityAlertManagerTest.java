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

package com.afwsamples.testdpc.policy.selfcontrol.alerts;

import static com.google.common.truth.Truth.assertThat;

import com.afwsamples.testdpc.policy.selfcontrol.alerts.AccountabilityAlertManager.AlertConfig;
import com.afwsamples.testdpc.policy.selfcontrol.alerts.AccountabilityAlertManager.QueuedAlert;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class AccountabilityAlertManagerTest {

  @Test
  public void isValidHttpsEndpointUrl_enforcesHttpsAndRejectsMalformed() {
    assertThat(AccountabilityAlertManager.isValidHttpsEndpointUrl("https://ntfy.sh/coredpc-abc123"))
        .isTrue();
    assertThat(
            AccountabilityAlertManager.isValidHttpsEndpointUrl(
                "https://discord.com/api/webhooks/123/abc"))
        .isTrue();

    assertThat(AccountabilityAlertManager.isValidHttpsEndpointUrl("http://ntfy.sh/topic"))
        .isFalse();
    assertThat(AccountabilityAlertManager.isValidHttpsEndpointUrl("https://")).isFalse();
    assertThat(AccountabilityAlertManager.isValidHttpsEndpointUrl("https://ntfy.sh/bad topic"))
        .isFalse();
    assertThat(AccountabilityAlertManager.isValidHttpsEndpointUrl("")).isFalse();
    assertThat(AccountabilityAlertManager.isValidHttpsEndpointUrl(null)).isFalse();

    StringBuilder tooLong = new StringBuilder("https://ntfy.sh/");
    for (int i = 0; i < 600; i++) {
      tooLong.append('a');
    }
    assertThat(AccountabilityAlertManager.isValidHttpsEndpointUrl(tooLong.toString())).isFalse();
  }

  @Test
  public void generatePrivateNtfyUrl_producesUniqueHighEntropyTopic() {
    String u1 = AccountabilityAlertManager.generatePrivateNtfyUrl();
    String u2 = AccountabilityAlertManager.generatePrivateNtfyUrl();

    assertThat(u1).startsWith("https://ntfy.sh/coredpc-");
    assertThat(u1).matches("^https://ntfy\\.sh/coredpc-[0-9a-f]{32}$");
    assertThat(u1).isNotEqualTo(u2);
  }

  @Test
  public void alertConfigJsonRoundTrip_stripsTokenWhenExcluded() {
    AlertConfig cfg =
        new AlertConfig(
            true,
            "https://ntfy.example.org/alerts",
            "secret-bearer-token-123",
            AccountabilityAlertManager.FORMAT_JSON_WEBHOOK,
            "Pixel 9",
            true,
            false,
            true,
            true);

    String withSecret = cfg.toJson(true);
    AlertConfig parsedWithSecret = AlertConfig.fromJson(withSecret);
    assertThat(parsedWithSecret.enabled).isTrue();
    assertThat(parsedWithSecret.endpointUrl).isEqualTo("https://ntfy.example.org/alerts");
    assertThat(parsedWithSecret.bearerToken).isEqualTo("secret-bearer-token-123");
    assertThat(parsedWithSecret.payloadFormat)
        .isEqualTo(AccountabilityAlertManager.FORMAT_JSON_WEBHOOK);
    assertThat(parsedWithSecret.notifyCooldownConfirmed).isFalse();
    assertThat(parsedWithSecret.countEnabledTriggers()).isEqualTo(3);

    String withoutSecret = cfg.toJson(false);
    assertThat(withoutSecret).doesNotContain("secret-bearer-token-123");
    AlertConfig parsedWithoutSecret = AlertConfig.fromJson(withoutSecret);
    assertThat(parsedWithoutSecret.bearerToken).isEmpty();
  }

  @Test
  public void isConfigUpdateStrictlyTighter_protectsEnabledEndpointTokenAndTriggers() {
    AlertConfig off = AlertConfig.defaults();
    AlertConfig on =
        new AlertConfig(
            true,
            "https://ntfy.sh/coredpc-11111111111111111111111111111111",
            "tok1",
            AccountabilityAlertManager.FORMAT_NTFY,
            "Phone",
            true,
            false,
            true,
            true);

    // Turning on or staying off is tighter
    assertThat(AccountabilityAlertManager.isConfigUpdateStrictlyTighter(off, on)).isTrue();
    assertThat(AccountabilityAlertManager.isConfigUpdateStrictlyTighter(off, off)).isTrue();

    // Turning off is loosening
    assertThat(AccountabilityAlertManager.isConfigUpdateStrictlyTighter(on, off)).isFalse();

    // Changing endpoint or token is loosening
    AlertConfig newUrl =
        new AlertConfig(
            true,
            "https://ntfy.sh/coredpc-22222222222222222222222222222222",
            "tok1",
            AccountabilityAlertManager.FORMAT_NTFY,
            "Phone",
            true,
            false,
            true,
            true);
    assertThat(AccountabilityAlertManager.isConfigUpdateStrictlyTighter(on, newUrl)).isFalse();

    AlertConfig newTok =
        new AlertConfig(
            true,
            on.endpointUrl,
            "tok2",
            AccountabilityAlertManager.FORMAT_NTFY,
            "Phone",
            true,
            false,
            true,
            true);
    assertThat(AccountabilityAlertManager.isConfigUpdateStrictlyTighter(on, newTok)).isFalse();

    // Disabling a trigger is loosening
    AlertConfig dropTamper =
        new AlertConfig(
            true,
            on.endpointUrl,
            "tok1",
            AccountabilityAlertManager.FORMAT_NTFY,
            "Phone",
            true,
            false,
            true,
            false);
    assertThat(AccountabilityAlertManager.isConfigUpdateStrictlyTighter(on, dropTamper)).isFalse();

    // Enabling an extra trigger or renaming device label is tighter
    AlertConfig addConfirmAndRename =
        new AlertConfig(
            true,
            on.endpointUrl,
            "tok1",
            AccountabilityAlertManager.FORMAT_NTFY,
            "Work Pixel",
            true,
            true,
            true,
            true);
    assertThat(
            AccountabilityAlertManager.isConfigUpdateStrictlyTighter(on, addConfirmAndRename))
        .isTrue();
  }

  @Test
  public void pruneAndAppendOutbox_dropsExpiredAndMaxAttemptsAndCapsSize() {
    long now = 10_000_000_000L;
    List<QueuedAlert> current = new ArrayList<>();
    current.add(
        new QueuedAlert(
            "expired",
            AccountabilityAlertManager.EVENT_TAMPER_ATTEMPT,
            "Old",
            "Old",
            "high",
            now - AccountabilityAlertManager.MAX_OUTBOX_AGE_MS - 1_000L,
            0));
    current.add(
        new QueuedAlert(
            "exhausted",
            AccountabilityAlertManager.EVENT_TAMPER_ATTEMPT,
            "RetryMax",
            "RetryMax",
            "high",
            now - 1_000L,
            AccountabilityAlertManager.MAX_ATTEMPTS));
    for (int i = 0; i < AccountabilityAlertManager.MAX_OUTBOX_SIZE; i++) {
      current.add(
          new QueuedAlert(
              "q_" + i,
              AccountabilityAlertManager.EVENT_COOLDOWN_REQUESTED,
              "Title",
              "Body",
              "high",
              now - 5_000L + i,
              1));
    }
    QueuedAlert newest =
        new QueuedAlert(
            "newest",
            AccountabilityAlertManager.EVENT_PASSCODE_USED,
            "Passcode",
            "Used",
            "urgent",
            now,
            0);

    List<QueuedAlert> pruned = AccountabilityAlertManager.pruneAndAppendOutbox(current, newest, now);
    assertThat(pruned).hasSize(AccountabilityAlertManager.MAX_OUTBOX_SIZE);
    assertThat(pruned.get(0).id).isEqualTo("q_1"); // q_0 dropped as oldest
    assertThat(pruned.get(pruned.size() - 1).id).isEqualTo("newest");
  }

  @Test
  public void shouldThrottle_respectsWindow() {
    Map<String, Long> map = new HashMap<>();
    long now = 1_000_000L;
    long window = TimeUnit.MINUTES.toMillis(5);
    assertThat(AccountabilityAlertManager.shouldThrottle(map, "safe_mode", now, window)).isFalse();

    map.put("safe_mode", now);
    assertThat(
            AccountabilityAlertManager.shouldThrottle(
                map, "safe_mode", now + TimeUnit.MINUTES.toMillis(4), window))
        .isTrue();
    assertThat(AccountabilityAlertManager.shouldThrottle(map, "safe_mode", now + window, window))
        .isFalse();
  }

  @Test
  public void sanitizePayloadAndDiff_stripControlCharsAndNeverLeakToken() throws Exception {
    assertThat(AccountabilityAlertManager.sanitizeMetadataText("Line1\r\nLine2\t  Test"))
        .isEqualTo("Line1 Line2 Test");

    AlertConfig cur =
        new AlertConfig(
            true,
            "https://ntfy.sh/coredpc-old",
            "super-secret-value",
            AccountabilityAlertManager.FORMAT_JSON_WEBHOOK,
            "Pixel\n9",
            true,
            true,
            true,
            true);
    QueuedAlert alert =
        new QueuedAlert(
            "a1",
            AccountabilityAlertManager.EVENT_COOLDOWN_REQUESTED,
            "Cooldown\nRequested",
            "DNS Shield\t(waits 1h)",
            "high",
            123456L,
            0);

    JSONObject json = new JSONObject(AccountabilityAlertManager.buildJsonWebhookPayload(cur, alert));
    assertThat(json.getString("source")).isEqualTo("CoreDPC");
    assertThat(json.getString("device")).isEqualTo("Pixel 9");
    assertThat(json.getString("title")).isEqualTo("Cooldown Requested");
    assertThat(json.getString("content")).contains("[CoreDPC · Pixel 9] Cooldown Requested");
    assertThat(json.getString("text")).isEqualTo(json.getString("content"));

    AlertConfig req =
        new AlertConfig(
            true,
            "https://ntfy.sh/coredpc-new",
            "another-secret-value",
            AccountabilityAlertManager.FORMAT_JSON_WEBHOOK,
            "Pixel 9",
            true,
            true,
            true,
            false);
    String diff = AccountabilityAlertManager.formatConfigDiffSummary(cur, req);
    assertThat(diff).contains("Change webhook endpoint");
    assertThat(diff).contains("Update auth token");
    assertThat(diff).contains("Disable tamper alerts");
    assertThat(diff).doesNotContain("super-secret-value");
    assertThat(diff).doesNotContain("another-secret-value");
  }

  @Test
  public void extractNtfyTopicAndInferFormat_handleSupportedAndInvalidUrls() {
    assertThat(AccountabilityAlertManager.extractNtfyTopic("https://ntfy.sh/coredpc-abc123"))
        .isEqualTo("coredpc-abc123");
    assertThat(AccountabilityAlertManager.extractNtfyTopic("https://ntfy.example.com/my-topic/"))
        .isEqualTo("my-topic");
    assertThat(AccountabilityAlertManager.extractNtfyTopic("http://ntfy.sh/insecure")).isNull();
    assertThat(AccountabilityAlertManager.extractNtfyTopic("https://ntfy.sh/")).isNull();
    assertThat(AccountabilityAlertManager.extractNtfyTopic("https://ntfy.sh/a/b")).isNull();
    assertThat(AccountabilityAlertManager.extractNtfyTopic("https://example.com/topic")).isNull();

    assertThat(
            AccountabilityAlertManager.inferPayloadFormatForUrl(
                "https://discord.com/api/webhooks/123/abc"))
        .isEqualTo(AccountabilityAlertManager.FORMAT_JSON_WEBHOOK);
    assertThat(
            AccountabilityAlertManager.inferPayloadFormatForUrl(
                "https://hooks.slack.com/services/T00/B00/XXX"))
        .isEqualTo(AccountabilityAlertManager.FORMAT_JSON_WEBHOOK);
    assertThat(AccountabilityAlertManager.inferPayloadFormatForUrl("https://ntfy.sh/coredpc-xyz"))
        .isEqualTo(AccountabilityAlertManager.FORMAT_NTFY);
    assertThat(AccountabilityAlertManager.inferPayloadFormatForUrl("https://example.com/hook"))
        .isNull();
  }
}
