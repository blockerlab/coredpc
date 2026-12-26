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

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Strictly opt-in, zero-cloud accountability alerts via {@code ntfy.sh} (or self-hosted ntfy) and
 * generic HTTPS JSON webhooks (Discord/Slack/custom).
 *
 * <p>Privacy &amp; anti-bypass guarantees:
 *
 * <ul>
 *   <li>Disabled by default — zero outbound network traffic unless explicitly enabled.
 *   <li>Metadata-only payloads (cooldown requests/confirmations, Emergency Override Passcode use,
 *       tamper attempts) — never browsing URLs, keywords, or screen contents.
 *   <li>Persisted offline retry outbox in Device-Protected storage so toggling Airplane Mode cannot
 *       suppress alerts.
 *   <li>Once enabled, disabling or changing the endpoint, token, or triggers requires Cooldown
 *       Delay (and Baseline Vault minimum floor).
 * </ul>
 */
public final class AccountabilityAlertManager {

  private static final String TAG = "AccountabilityAlerts";
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  public static final String FORMAT_NTFY = "ntfy";
  public static final String FORMAT_JSON_WEBHOOK = "json";

  public static final String EVENT_COOLDOWN_REQUESTED = "cooldown_requested";
  public static final String EVENT_COOLDOWN_CONFIRMED = "cooldown_confirmed";
  public static final String EVENT_PASSCODE_USED = "passcode_used";
  public static final String EVENT_TAMPER_ATTEMPT = "tamper_attempt";
  public static final String EVENT_TEST = "test";

  public static final int MAX_OUTBOX_SIZE = 50;
  public static final long MAX_OUTBOX_AGE_MS = TimeUnit.DAYS.toMillis(7);
  public static final int MAX_ATTEMPTS = 20;
  public static final long TAMPER_THROTTLE_MS = TimeUnit.MINUTES.toMillis(5);
  public static final int MAX_URL_LENGTH = 512;
  public static final int MAX_METADATA_LEN = 160;
  private static final int HTTP_TIMEOUT_MS = 8000;

  private static final SecureRandom SECURE_RANDOM = new SecureRandom();
  private static final Object OUTBOX_LOCK = new Object();
  private static final ExecutorService EXECUTOR =
      Executors.newSingleThreadExecutor(
          new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
              Thread t = new Thread(r, "coredpc-alerts");
              t.setDaemon(true);
              return t;
            }
          });

  private AccountabilityAlertManager() {}

  public interface TestResultCallback {
    void onResult(boolean ok, String detail);
  }

  /** Immutable accountability alert configuration. */
  public static final class AlertConfig {
    public final boolean enabled;
    public final String endpointUrl;
    public final String bearerToken;
    public final String payloadFormat;
    public final String deviceLabel;
    public final boolean notifyCooldownRequested;
    public final boolean notifyCooldownConfirmed;
    public final boolean notifyPasscodeUsed;
    public final boolean notifyTamperAttempt;

    public AlertConfig(
        boolean enabled,
        String endpointUrl,
        String bearerToken,
        String payloadFormat,
        String deviceLabel,
        boolean notifyCooldownRequested,
        boolean notifyCooldownConfirmed,
        boolean notifyPasscodeUsed,
        boolean notifyTamperAttempt) {
      this.enabled = enabled;
      this.endpointUrl = endpointUrl == null ? "" : endpointUrl.trim();
      this.bearerToken = bearerToken == null ? "" : bearerToken.trim();
      this.payloadFormat =
          FORMAT_JSON_WEBHOOK.equals(payloadFormat) ? FORMAT_JSON_WEBHOOK : FORMAT_NTFY;
      String cleanLabel = sanitizeMetadataText(deviceLabel);
      this.deviceLabel = cleanLabel.isEmpty() ? "CoreDPC Device" : cleanLabel;
      this.notifyCooldownRequested = notifyCooldownRequested;
      this.notifyCooldownConfirmed = notifyCooldownConfirmed;
      this.notifyPasscodeUsed = notifyPasscodeUsed;
      this.notifyTamperAttempt = notifyTamperAttempt;
    }

    public static AlertConfig defaults() {
      return new AlertConfig(false, "", "", FORMAT_NTFY, "CoreDPC Device", true, true, true, true);
    }

    public int countEnabledTriggers() {
      int count = 0;
      if (notifyCooldownRequested) count++;
      if (notifyCooldownConfirmed) count++;
      if (notifyPasscodeUsed) count++;
      if (notifyTamperAttempt) count++;
      return count;
    }

    public String toJson(boolean includeSecretToken) {
      JSONObject obj = new JSONObject();
      try {
        obj.put("enabled", enabled);
        obj.put("endpointUrl", endpointUrl);
        if (includeSecretToken && !bearerToken.isEmpty()) {
          obj.put("bearerToken", bearerToken);
        }
        obj.put("payloadFormat", payloadFormat);
        obj.put("deviceLabel", deviceLabel);
        obj.put("notifyCooldownRequested", notifyCooldownRequested);
        obj.put("notifyCooldownConfirmed", notifyCooldownConfirmed);
        obj.put("notifyPasscodeUsed", notifyPasscodeUsed);
        obj.put("notifyTamperAttempt", notifyTamperAttempt);
      } catch (JSONException e) {
        Log.w(TAG, "Failed serializing alert config", e);
      }
      return obj.toString();
    }

    public static AlertConfig fromJson(String rawJson) {
      if (rawJson == null || rawJson.trim().isEmpty()) {
        return defaults();
      }
      try {
        JSONObject obj = new JSONObject(rawJson);
        return new AlertConfig(
            obj.optBoolean("enabled", false),
            obj.optString("endpointUrl", ""),
            obj.optString("bearerToken", ""),
            obj.optString("payloadFormat", FORMAT_NTFY),
            obj.optString("deviceLabel", "CoreDPC Device"),
            obj.optBoolean("notifyCooldownRequested", true),
            obj.optBoolean("notifyCooldownConfirmed", true),
            obj.optBoolean("notifyPasscodeUsed", true),
            obj.optBoolean("notifyTamperAttempt", true));
      } catch (JSONException e) {
        return defaults();
      }
    }
  }

  /** Persisted alert waiting for delivery in the offline retry outbox. */
  public static final class QueuedAlert {
    public final String id;
    public final String eventType;
    public final String title;
    public final String body;
    public final String priority;
    public final long createdAtMillis;
    public final int attemptCount;

    public QueuedAlert(
        String id,
        String eventType,
        String title,
        String body,
        String priority,
        long createdAtMillis,
        int attemptCount) {
      this.id = (id == null || id.trim().isEmpty()) ? ("al_" + createdAtMillis) : id.trim();
      this.eventType = eventType == null ? EVENT_TEST : eventType;
      this.title = sanitizeMetadataText(title);
      this.body = sanitizeMetadataText(body);
      this.priority = (priority == null || priority.trim().isEmpty()) ? "default" : priority.trim();
      this.createdAtMillis = Math.max(0L, createdAtMillis);
      this.attemptCount = Math.max(0, attemptCount);
    }

    public QueuedAlert withIncrementedAttempts() {
      return new QueuedAlert(
          id, eventType, title, body, priority, createdAtMillis, attemptCount + 1);
    }

    public JSONObject toJson() {
      JSONObject obj = new JSONObject();
      try {
        obj.put("id", id);
        obj.put("eventType", eventType);
        obj.put("title", title);
        obj.put("body", body);
        obj.put("priority", priority);
        obj.put("createdAtMillis", createdAtMillis);
        obj.put("attemptCount", attemptCount);
      } catch (JSONException ignored) {
      }
      return obj;
    }

    public static QueuedAlert fromJson(JSONObject obj) {
      if (obj == null) {
        return null;
      }
      return new QueuedAlert(
          obj.optString("id", ""),
          obj.optString("eventType", EVENT_TEST),
          obj.optString("title", "CoreDPC Alert"),
          obj.optString("body", ""),
          obj.optString("priority", "default"),
          obj.optLong("createdAtMillis", 0L),
          obj.optInt("attemptCount", 0));
    }
  }

  // --- Pure Testable Logic ---

  public static boolean isValidHttpsEndpointUrl(String url) {
    if (url == null) {
      return false;
    }
    String trimmed = url.trim();
    if (trimmed.isEmpty() || trimmed.length() > MAX_URL_LENGTH) {
      return false;
    }
    for (int i = 0; i < trimmed.length(); i++) {
      char c = trimmed.charAt(i);
      if (c <= 0x20 || c == 0x7F) {
        return false;
      }
    }
    if (!trimmed.toLowerCase(Locale.ROOT).startsWith("https://")) {
      return false;
    }
    try {
      URI uri = URI.create(trimmed);
      String host = uri.getHost();
      return host != null && !host.trim().isEmpty();
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  public static String generatePrivateNtfyUrl() {
    byte[] bytes = new byte[16];
    SECURE_RANDOM.nextBytes(bytes);
    char[] chars = new char[bytes.length * 2];
    for (int i = 0; i < bytes.length; i++) {
      int v = bytes[i] & 0xFF;
      chars[i * 2] = HEX[v >>> 4];
      chars[i * 2 + 1] = HEX[v & 0x0F];
    }
    return "https://ntfy.sh/coredpc-" + new String(chars);
  }

  public static String sanitizeMetadataText(String raw) {
    if (raw == null) {
      return "";
    }
    StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_METADATA_LEN));
    boolean lastWasSpace = true;
    for (int i = 0; i < raw.length(); i++) {
      char c = raw.charAt(i);
      if (c < 0x20 || c == 0x7F) {
        if (!lastWasSpace) {
          sb.append(' ');
          lastWasSpace = true;
        }
      } else if (c == ' ') {
        if (!lastWasSpace) {
          sb.append(' ');
          lastWasSpace = true;
        }
      } else {
        sb.append(c);
        lastWasSpace = false;
      }
      if (sb.length() >= MAX_METADATA_LEN) {
        break;
      }
    }
    return sb.toString().trim();
  }

  public static boolean isConfigUpdateStrictlyTighter(AlertConfig oldCfg, AlertConfig newCfg) {
    if (oldCfg == null || !oldCfg.enabled) {
      return true;
    }
    if (newCfg == null || !newCfg.enabled) {
      return false;
    }
    if (!oldCfg.endpointUrl.equals(newCfg.endpointUrl)) {
      return false;
    }
    if (!oldCfg.bearerToken.equals(newCfg.bearerToken)) {
      return false;
    }
    if (oldCfg.notifyCooldownRequested && !newCfg.notifyCooldownRequested) {
      return false;
    }
    if (oldCfg.notifyCooldownConfirmed && !newCfg.notifyCooldownConfirmed) {
      return false;
    }
    if (oldCfg.notifyPasscodeUsed && !newCfg.notifyPasscodeUsed) {
      return false;
    }
    if (oldCfg.notifyTamperAttempt && !newCfg.notifyTamperAttempt) {
      return false;
    }
    return true;
  }

  public static List<QueuedAlert> pruneAndAppendOutbox(
      List<QueuedAlert> current, QueuedAlert toAdd, long nowMs) {
    List<QueuedAlert> result = new ArrayList<>();
    if (current != null) {
      for (QueuedAlert alert : current) {
        if (alert == null) {
          continue;
        }
        if (alert.attemptCount >= MAX_ATTEMPTS) {
          continue;
        }
        if (nowMs > alert.createdAtMillis && (nowMs - alert.createdAtMillis) > MAX_OUTBOX_AGE_MS) {
          continue;
        }
        result.add(alert);
      }
    }
    if (toAdd != null) {
      result.add(toAdd);
    }
    while (result.size() > MAX_OUTBOX_SIZE) {
      result.remove(0);
    }
    return result;
  }

  public static boolean shouldThrottle(
      Map<String, Long> lastSentByKey, String throttleKey, long nowMs, long windowMs) {
    if (lastSentByKey == null || throttleKey == null || windowMs <= 0L) {
      return false;
    }
    Long lastSent = lastSentByKey.get(throttleKey);
    if (lastSent == null) {
      return false;
    }
    return nowMs >= lastSent && (nowMs - lastSent) < windowMs;
  }

  /**
   * Extracts the single-segment topic name from an HTTPS {@code ntfy} endpoint URL (for example
   * {@code https://ntfy.sh/coredpc-abc123} → {@code coredpc-abc123}). Returns {@code null} for
   * non-HTTPS, non-ntfy, empty-path, or multi-segment URLs.
   */
  public static String extractNtfyTopic(String endpointUrl) {
    if (endpointUrl == null) {
      return null;
    }
    String trimmed = endpointUrl.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    try {
      java.net.URI uri = new java.net.URI(trimmed);
      String scheme = uri.getScheme();
      String host = uri.getHost();
      if (scheme == null || !"https".equalsIgnoreCase(scheme) || host == null) {
        return null;
      }
      if (!host.toLowerCase(Locale.US).contains("ntfy")) {
        return null;
      }
      String path = uri.getPath();
      if (path == null) {
        return null;
      }
      while (path.startsWith("/")) {
        path = path.substring(1);
      }
      while (path.endsWith("/")) {
        path = path.substring(0, path.length() - 1);
      }
      if (path.isEmpty() || path.contains("/")) {
        return null;
      }
      for (int i = 0; i < path.length(); i++) {
        if (Character.isWhitespace(path.charAt(i))) {
          return null;
        }
      }
      return path;
    } catch (Exception e) {
      return null;
    }
  }

  /**
   * Infers payload format from well-known webhook URLs (Discord, Slack, ntfy). Returns
   * {@code null} when unknown so custom self-hosted URLs keep the user's explicit selection.
   */
  public static String inferPayloadFormatForUrl(String endpointUrl) {
    if (endpointUrl == null) {
      return null;
    }
    String lower = endpointUrl.trim().toLowerCase(Locale.US);
    if (lower.isEmpty()) {
      return null;
    }
    if (lower.contains("discord.com/api/webhooks")
        || lower.contains("discordapp.com/api/webhooks")
        || lower.contains("hooks.slack.com")) {
      return FORMAT_JSON_WEBHOOK;
    }
    if (extractNtfyTopic(endpointUrl) != null) {
      return FORMAT_NTFY;
    }
    return null;
  }

  public static String buildJsonWebhookPayload(AlertConfig cfg, QueuedAlert alert) {
    AlertConfig safeCfg = cfg == null ? AlertConfig.defaults() : cfg;
    JSONObject obj = new JSONObject();
    try {
      String fullContent = "[CoreDPC · " + safeCfg.deviceLabel + "] " + alert.title;
      if (!alert.body.isEmpty()) {
        fullContent = fullContent + " — " + alert.body;
      }
      obj.put("source", "CoreDPC");
      obj.put("device", safeCfg.deviceLabel);
      obj.put("eventType", alert.eventType);
      obj.put("title", alert.title);
      obj.put("message", alert.body);
      obj.put("content", fullContent);
      obj.put("text", fullContent);
      obj.put("createdAtMillis", alert.createdAtMillis);
    } catch (JSONException ignored) {
    }
    return obj.toString();
  }

  /** Never includes {@code bearerToken} so secrets are never shown in pending-change diffs. */
  public static String formatConfigDiffSummary(AlertConfig cur, AlertConfig req) {
    AlertConfig safeCur = cur == null ? AlertConfig.defaults() : cur;
    AlertConfig safeReq = req == null ? AlertConfig.defaults() : req;
    List<String> parts = new ArrayList<>();

    if (safeCur.enabled && !safeReq.enabled) {
      return "Disable accountability alerts";
    }
    if (!safeCur.enabled && safeReq.enabled) {
      parts.add("Enable alerts (" + safeReq.payloadFormat + ")");
    }
    if (!safeCur.endpointUrl.equals(safeReq.endpointUrl)) {
      parts.add("Change webhook endpoint");
    }
    if (!safeCur.bearerToken.equals(safeReq.bearerToken)) {
      parts.add("Update auth token");
    }
    if (safeCur.notifyCooldownRequested != safeReq.notifyCooldownRequested) {
      parts.add(
          (safeReq.notifyCooldownRequested ? "Enable" : "Disable") + " cooldown-request alerts");
    }
    if (safeCur.notifyCooldownConfirmed != safeReq.notifyCooldownConfirmed) {
      parts.add(
          (safeReq.notifyCooldownConfirmed ? "Enable" : "Disable") + " cooldown-confirm alerts");
    }
    if (safeCur.notifyPasscodeUsed != safeReq.notifyPasscodeUsed) {
      parts.add((safeReq.notifyPasscodeUsed ? "Enable" : "Disable") + " passcode alerts");
    }
    if (safeCur.notifyTamperAttempt != safeReq.notifyTamperAttempt) {
      parts.add((safeReq.notifyTamperAttempt ? "Enable" : "Disable") + " tamper alerts");
    }
    if (parts.isEmpty()) {
      return "No net change vs. active alert settings";
    }
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < parts.size(); i++) {
      if (i > 0) {
        sb.append(", ");
      }
      sb.append(parts.get(i));
    }
    return sb.toString();
  }

  // --- Persistent Config & Outbox ---

  public static AlertConfig getConfig(Context context) {
    try {
      String raw =
          SelfControlManager.getPrefs(context)
              .getString(SelfControlManager.KEY_ACCOUNTABILITY_ALERTS_JSON, "");
      return AlertConfig.fromJson(raw);
    } catch (RuntimeException e) {
      return AlertConfig.defaults();
    }
  }

  public static void setConfigDirect(Context context, String rawJson) {
    AlertConfig cfg = AlertConfig.fromJson(rawJson);
    SelfControlManager.getPrefs(context)
        .edit()
        .putString(SelfControlManager.KEY_ACCOUNTABILITY_ALERTS_JSON, cfg.toJson(true))
        .apply();
    SelfControlManager.removePendingChange(
        context, SelfControlManager.ACTION_TYPE_SET_ACCOUNTABILITY_ALERTS);
    if (cfg.enabled) {
      flushPendingAlertsAsync(context);
    }
  }

  public static String getDefaultDeviceLabel() {
    try {
      String model = Build.MODEL;
      if (model != null && !model.trim().isEmpty()) {
        return sanitizeMetadataText(model);
      }
    } catch (Throwable ignored) {
    }
    return "CoreDPC Device";
  }

  public static int getPendingOutboxCount(Context context) {
    try {
      synchronized (OUTBOX_LOCK) {
        return loadOutboxLocked(context).size();
      }
    } catch (RuntimeException e) {
      return 0;
    }
  }

  private static List<QueuedAlert> loadOutboxLocked(Context context) {
    List<QueuedAlert> list = new ArrayList<>();
    String raw =
        SelfControlManager.getPrefs(context)
            .getString(SelfControlManager.KEY_ACCOUNTABILITY_ALERT_OUTBOX_JSON, "[]");
    if (raw == null || raw.trim().isEmpty() || !raw.trim().startsWith("[")) {
      return list;
    }
    try {
      JSONArray arr = new JSONArray(raw);
      for (int i = 0; i < arr.length(); i++) {
        QueuedAlert alert = QueuedAlert.fromJson(arr.optJSONObject(i));
        if (alert != null) {
          list.add(alert);
        }
      }
    } catch (JSONException ignored) {
    }
    return list;
  }

  private static void saveOutboxLocked(Context context, List<QueuedAlert> list) {
    JSONArray arr = new JSONArray();
    for (QueuedAlert alert : list) {
      if (alert != null) {
        arr.put(alert.toJson());
      }
    }
    SelfControlManager.getPrefs(context)
        .edit()
        .putString(SelfControlManager.KEY_ACCOUNTABILITY_ALERT_OUTBOX_JSON, arr.toString())
        .apply();
  }

  private static Map<String, Long> loadThrottleMap(SharedPreferences prefs) {
    Map<String, Long> map = new HashMap<>();
    String raw = prefs.getString(SelfControlManager.KEY_ACCOUNTABILITY_ALERT_THROTTLE_JSON, "{}");
    try {
      JSONObject obj = new JSONObject(raw);
      Iterator<String> keys = obj.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        map.put(key, obj.optLong(key, 0L));
      }
    } catch (JSONException ignored) {
    }
    return map;
  }

  private static void saveThrottleMap(SharedPreferences prefs, Map<String, Long> map) {
    JSONObject obj = new JSONObject();
    for (Map.Entry<String, Long> e : map.entrySet()) {
      try {
        obj.put(e.getKey(), e.getValue());
      } catch (JSONException ignored) {
      }
    }
    prefs
        .edit()
        .putString(SelfControlManager.KEY_ACCOUNTABILITY_ALERT_THROTTLE_JSON, obj.toString())
        .apply();
  }

  // --- Event Triggers (safe no-ops when disabled or in pure-JVM tests) ---

  public static void notifyCooldownRequested(
      Context context, String actionTitle, long delayMillis) {
    try {
      AlertConfig cfg = getConfig(context);
      if (!cfg.enabled || !cfg.notifyCooldownRequested || !isValidHttpsEndpointUrl(cfg.endpointUrl)) {
        return;
      }
      String waitText = SelfControlManager.formatDuration(Math.max(0L, delayMillis));
      enqueueAndFlush(
          context,
          EVENT_COOLDOWN_REQUESTED,
          "Cooldown Requested",
          sanitizeMetadataText(actionTitle) + " (waits " + waitText + ")",
          "high");
    } catch (RuntimeException ignored) {
    }
  }

  public static void notifyCooldownConfirmed(Context context, String actionTitle) {
    try {
      AlertConfig cfg = getConfig(context);
      if (!cfg.enabled || !cfg.notifyCooldownConfirmed || !isValidHttpsEndpointUrl(cfg.endpointUrl)) {
        return;
      }
      enqueueAndFlush(
          context,
          EVENT_COOLDOWN_CONFIRMED,
          "Cooldown Change Applied",
          sanitizeMetadataText(actionTitle),
          "high");
    } catch (RuntimeException ignored) {
    }
  }

  public static void notifyPasscodeUsed(Context context, String reason) {
    try {
      AlertConfig cfg = getConfig(context);
      if (!cfg.enabled || !cfg.notifyPasscodeUsed || !isValidHttpsEndpointUrl(cfg.endpointUrl)) {
        return;
      }
      enqueueAndFlush(
          context,
          EVENT_PASSCODE_USED,
          "Override Passcode Used",
          sanitizeMetadataText(reason),
          "urgent");
    } catch (RuntimeException ignored) {
    }
  }

  public static void notifyTamperAttempt(
      Context context, String throttleKey, String description) {
    try {
      AlertConfig cfg = getConfig(context);
      if (!cfg.enabled || !cfg.notifyTamperAttempt || !isValidHttpsEndpointUrl(cfg.endpointUrl)) {
        return;
      }
      long now = System.currentTimeMillis();
      SharedPreferences prefs = SelfControlManager.getPrefs(context);
      Map<String, Long> throttle = loadThrottleMap(prefs);
      if (shouldThrottle(throttle, throttleKey, now, TAMPER_THROTTLE_MS)) {
        return;
      }
      throttle.put(throttleKey, now);
      saveThrottleMap(prefs, throttle);
      enqueueAndFlush(
          context,
          EVENT_TAMPER_ATTEMPT,
          "Tamper Attempt Detected",
          sanitizeMetadataText(description),
          "urgent");
    } catch (RuntimeException ignored) {
    }
  }

  /**
   * Reads config synchronously before {@code prefs.edit().clear()} executes during break-glass
   * reset, then fires a single best-effort alert using the snapshotted config.
   */
  public static void notifyEmergencyResetBeforePrefsClear(Context context) {
    try {
      final AlertConfig cfg = getConfig(context);
      if (!cfg.enabled || !isValidHttpsEndpointUrl(cfg.endpointUrl)) {
        return;
      }
      final QueuedAlert alert =
          new QueuedAlert(
              "reset_" + System.currentTimeMillis(),
              EVENT_COOLDOWN_CONFIRMED,
              "Emergency Reset Executed",
              "CoreDPC policies were cleared via Break-Glass Reset",
              "urgent",
              System.currentTimeMillis(),
              0);
      EXECUTOR.execute(
          () -> {
            try {
              postAlert(cfg, alert);
            } catch (Exception ignored) {
            }
          });
    } catch (RuntimeException ignored) {
    }
  }

  private static void enqueueAndFlush(
      Context context, String eventType, String title, String body, String priority) {
    long now = System.currentTimeMillis();
    QueuedAlert alert =
        new QueuedAlert("al_" + now + "_" + Math.abs(SECURE_RANDOM.nextInt(10000)),
            eventType, title, body, priority, now, 0);
    synchronized (OUTBOX_LOCK) {
      List<QueuedAlert> current = loadOutboxLocked(context);
      saveOutboxLocked(context, pruneAndAppendOutbox(current, alert, now));
    }
    flushPendingAlertsAsync(context);
  }

  public static void flushPendingAlertsAsync(Context context) {
    try {
      final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
      final AlertConfig cfg = getConfig(appCtx);
      if (!cfg.enabled || !isValidHttpsEndpointUrl(cfg.endpointUrl)) {
        return;
      }
      if (getPendingOutboxCount(appCtx) == 0) {
        return;
      }
      EXECUTOR.execute(() -> flushPendingAlertsSync(appCtx));
    } catch (RuntimeException ignored) {
    }
  }

  private static void flushPendingAlertsSync(Context context) {
    AlertConfig cfg = getConfig(context);
    if (!cfg.enabled || !isValidHttpsEndpointUrl(cfg.endpointUrl)) {
      return;
    }
    long now = System.currentTimeMillis();
    List<QueuedAlert> queue;
    synchronized (OUTBOX_LOCK) {
      queue = pruneAndAppendOutbox(loadOutboxLocked(context), null, now);
      saveOutboxLocked(context, queue);
    }
    if (queue.isEmpty()) {
      return;
    }
    List<QueuedAlert> remaining = new ArrayList<>();
    boolean networkFailed = false;
    for (QueuedAlert alert : queue) {
      if (networkFailed) {
        remaining.add(alert);
        continue;
      }
      int status = postAlert(cfg, alert);
      if (status >= 200 && status < 300) {
        // Delivered; omit from remaining outbox.
      } else {
        remaining.add(alert.withIncrementedAttempts());
        networkFailed = true;
      }
    }
    synchronized (OUTBOX_LOCK) {
      saveOutboxLocked(context, pruneAndAppendOutbox(remaining, null, System.currentTimeMillis()));
    }
  }

  public static void sendTestAlertAsync(
      Context context, AlertConfig testCfg, TestResultCallback callback) {
    final Handler mainHandler = new Handler(Looper.getMainLooper());
    if (testCfg == null || !isValidHttpsEndpointUrl(testCfg.endpointUrl)) {
      mainHandler.post(
          () -> {
            if (callback != null) {
              callback.onResult(false, "Enter a valid https:// endpoint URL");
            }
          });
      return;
    }
    final QueuedAlert testAlert =
        new QueuedAlert(
            "test_" + System.currentTimeMillis(),
            EVENT_TEST,
            "CoreDPC Test Alert",
            "Connection verified (metadata-only alerts enabled)",
            "default",
            System.currentTimeMillis(),
            0);
    EXECUTOR.execute(
        () -> {
          int code = postAlert(testCfg, testAlert);
          final boolean ok = code >= 200 && code < 300;
          final String detail =
              ok
                  ? "Test alert sent (HTTP " + code + ")"
                  : (code > 0 ? "Endpoint returned HTTP " + code : "Network error sending alert");
          mainHandler.post(
              () -> {
                if (callback != null) {
                  callback.onResult(ok, detail);
                }
              });
        });
  }

  private static int postAlert(AlertConfig cfg, QueuedAlert alert) {
    if (!isValidHttpsEndpointUrl(cfg.endpointUrl)) {
      return -1;
    }
    HttpURLConnection conn = null;
    try {
      URL url = new URL(cfg.endpointUrl);
      conn = (HttpURLConnection) url.openConnection();
      conn.setRequestMethod("POST");
      conn.setDoOutput(true);
      conn.setUseCaches(false);
      conn.setConnectTimeout(HTTP_TIMEOUT_MS);
      conn.setReadTimeout(HTTP_TIMEOUT_MS);
      if (!cfg.bearerToken.isEmpty()) {
        conn.setRequestProperty("Authorization", "Bearer " + cfg.bearerToken);
      }

      byte[] payloadBytes;
      if (FORMAT_JSON_WEBHOOK.equals(cfg.payloadFormat)) {
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        payloadBytes = buildJsonWebhookPayload(cfg, alert).getBytes(StandardCharsets.UTF_8);
      } else {
        conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
        conn.setRequestProperty("Title", sanitizeMetadataText(alert.title));
        conn.setRequestProperty("Priority", alert.priority);
        conn.setRequestProperty("Tags", "shield");
        String textBody = cfg.deviceLabel + ": " + alert.body;
        payloadBytes = textBody.getBytes(StandardCharsets.UTF_8);
      }
      conn.setFixedLengthStreamingMode(payloadBytes.length);
      try (OutputStream os = conn.getOutputStream()) {
        os.write(payloadBytes);
        os.flush();
      }
      return conn.getResponseCode();
    } catch (Exception e) {
      Log.w(TAG, "Failed delivering accountability alert: " + e.getMessage());
      return -1;
    } finally {
      if (conn != null) {
        conn.disconnect();
      }
    }
  }
}
