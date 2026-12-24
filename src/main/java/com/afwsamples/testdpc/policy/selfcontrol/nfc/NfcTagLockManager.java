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

package com.afwsamples.testdpc.policy.selfcontrol.nfc;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.SharedPreferences;
import android.nfc.NfcAdapter;
import android.os.Build.VERSION_CODES;
import android.util.Log;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager;
import com.afwsamples.testdpc.policy.selfcontrol.panic.PanicLockManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Manages Physical NFC Tag registration and unlock verification for Panic Lock and Kiosk Mode.
 *
 * <p>Tag UIDs are stored strictly as SHA-256 hex digests (no raw UIDs). Registered tags cannot be
 * added, renamed, or removed while an NFC-locked Panic or Kiosk session is active, preventing
 * opportunistic bypasses by scanning a random card.
 */
public final class NfcTagLockManager {

  private static final String TAG = "NfcTagLockManager";
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private NfcTagLockManager() {}

  /** Immutable entry representing a registered physical NFC tag. */
  public static final class RegisteredNfcTag {
    public final String id;
    public final String label;
    public final String uidSha256;
    public final long addedAtMillis;

    public RegisteredNfcTag(String id, String label, String uidSha256, long addedAtMillis) {
      String cleanId = id == null ? "" : id.trim();
      this.id = cleanId.isEmpty() ? "nfc_tag" : cleanId;
      String cleanLabel = label == null ? "" : label.trim();
      this.label = cleanLabel.isEmpty() ? "NFC Tag" : cleanLabel;
      this.uidSha256 =
          uidSha256 == null ? "" : uidSha256.trim().toLowerCase(Locale.ROOT);
      this.addedAtMillis = Math.max(0L, addedAtMillis);
    }
  }

  // --- Pure Testable Helpers ---

  public static String hashTagUid(byte[] uidBytes) {
    if (uidBytes == null || uidBytes.length == 0) {
      return null;
    }
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] digest = md.digest(uidBytes);
      char[] chars = new char[digest.length * 2];
      for (int i = 0; i < digest.length; i++) {
        int v = digest[i] & 0xFF;
        chars[i * 2] = HEX[v >>> 4];
        chars[i * 2 + 1] = HEX[v & 0x0F];
      }
      return new String(chars);
    } catch (Exception e) {
      return null;
    }
  }

  private static boolean isValidSha256Hex(String value) {
    if (value == null || value.length() != 64) {
      return false;
    }
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      boolean isHex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
      if (!isHex) {
        return false;
      }
    }
    return true;
  }

  public static String serializeTags(List<RegisteredNfcTag> tags) {
    JSONArray arr = new JSONArray();
    if (tags == null) {
      return arr.toString();
    }
    Set<String> seenHashes = new HashSet<>();
    for (RegisteredNfcTag tag : tags) {
      if (tag == null || !isValidSha256Hex(tag.uidSha256) || !seenHashes.add(tag.uidSha256)) {
        continue;
      }
      try {
        JSONObject obj = new JSONObject();
        obj.put("id", tag.id);
        obj.put("label", tag.label);
        obj.put("uidSha256", tag.uidSha256);
        obj.put("addedAtMillis", tag.addedAtMillis);
        arr.put(obj);
      } catch (JSONException e) {
        Log.w(TAG, "Failed serializing NFC tag " + tag.id, e);
      }
    }
    return arr.toString();
  }

  public static List<RegisteredNfcTag> parseTagsJson(String rawJson) {
    List<RegisteredNfcTag> result = new ArrayList<>();
    if (rawJson == null) {
      return result;
    }
    String trimmed = rawJson.trim();
    if (trimmed.isEmpty() || !trimmed.startsWith("[")) {
      return result;
    }
    Set<String> seenHashes = new HashSet<>();
    try {
      JSONArray arr = new JSONArray(trimmed);
      for (int i = 0; i < arr.length(); i++) {
        JSONObject obj = arr.optJSONObject(i);
        if (obj == null) {
          continue;
        }
        String hash = obj.optString("uidSha256", "").trim().toLowerCase(Locale.ROOT);
        if (!isValidSha256Hex(hash) || !seenHashes.add(hash)) {
          continue;
        }
        String id = obj.optString("id", "").trim();
        if (id.isEmpty()) {
          id = "nfc_" + i;
        }
        String label = obj.optString("label", "").trim();
        long addedAt = obj.optLong("addedAtMillis", 0L);
        result.add(new RegisteredNfcTag(id, label, hash, addedAt));
      }
    } catch (JSONException e) {
      Log.w(TAG, "Failed parsing registered NFC tags JSON", e);
      return new ArrayList<>();
    }
    return result;
  }

  public static RegisteredNfcTag findMatchingTag(
      List<RegisteredNfcTag> tags, String scannedUidSha256) {
    if (tags == null || tags.isEmpty() || scannedUidSha256 == null) {
      return null;
    }
    String normalized = scannedUidSha256.trim().toLowerCase(Locale.ROOT);
    if (!isValidSha256Hex(normalized)) {
      return null;
    }
    byte[] scannedBytes = normalized.getBytes(StandardCharsets.UTF_8);
    for (RegisteredNfcTag tag : tags) {
      if (tag == null || !isValidSha256Hex(tag.uidSha256)) {
        continue;
      }
      byte[] candidateBytes = tag.uidSha256.getBytes(StandardCharsets.UTF_8);
      if (MessageDigest.isEqual(scannedBytes, candidateBytes)) {
        return tag;
      }
    }
    return null;
  }

  public static boolean canModifyTagsNow(
      boolean panicNfcLockActive, boolean kioskNfcLockActive) {
    return !panicNfcLockActive && !kioskNfcLockActive;
  }

  public static List<RegisteredNfcTag> addOrUpdateTag(
      List<RegisteredNfcTag> existing, String label, String uidSha256, long nowMillis) {
    List<RegisteredNfcTag> updated = new ArrayList<>();
    String normalized = uidSha256 == null ? "" : uidSha256.trim().toLowerCase(Locale.ROOT);
    if (!isValidSha256Hex(normalized)) {
      if (existing != null) {
        updated.addAll(existing);
      }
      return updated;
    }
    boolean replaced = false;
    if (existing != null) {
      for (RegisteredNfcTag tag : existing) {
        if (tag == null) {
          continue;
        }
        if (tag.uidSha256.equals(normalized)) {
          updated.add(new RegisteredNfcTag(tag.id, label, normalized, tag.addedAtMillis));
          replaced = true;
        } else {
          updated.add(tag);
        }
      }
    }
    if (!replaced) {
      String id = "nfc_" + nowMillis + "_" + normalized.substring(0, 8);
      updated.add(new RegisteredNfcTag(id, label, normalized, nowMillis));
    }
    return updated;
  }

  public static List<RegisteredNfcTag> removeTagById(
      List<RegisteredNfcTag> existing, String tagId) {
    List<RegisteredNfcTag> updated = new ArrayList<>();
    if (existing == null) {
      return updated;
    }
    for (RegisteredNfcTag tag : existing) {
      if (tag != null && !tag.id.equals(tagId)) {
        updated.add(tag);
      }
    }
    return updated;
  }

  // --- Android Hardware & Persistent State ---

  public static boolean isNfcSupported(Context context) {
    if (context == null) {
      return false;
    }
    try {
      return NfcAdapter.getDefaultAdapter(context) != null;
    } catch (Exception e) {
      return false;
    }
  }

  public static boolean isNfcEnabled(Context context) {
    if (context == null) {
      return false;
    }
    try {
      NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
      return adapter != null && adapter.isEnabled();
    } catch (Exception e) {
      return false;
    }
  }

  public static List<RegisteredNfcTag> getRegisteredTags(Context context) {
    SharedPreferences prefs = SelfControlManager.getPrefs(context);
    return parseTagsJson(prefs.getString(SelfControlManager.KEY_NFC_REGISTERED_TAGS_JSON, "[]"));
  }

  public static void saveRegisteredTags(Context context, List<RegisteredNfcTag> tags) {
    SelfControlManager.getPrefs(context)
        .edit()
        .putString(SelfControlManager.KEY_NFC_REGISTERED_TAGS_JSON, serializeTags(tags))
        .apply();
  }

  public static boolean isPanicNfcUnlockAllowed(Context context) {
    return PanicLockManager.isPanicLockActive(context)
        && SelfControlManager.getPrefs(context)
            .getBoolean(SelfControlManager.KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED, false);
  }

  public static void setPanicNfcUnlockAllowed(Context context, boolean allowed) {
    SelfControlManager.getPrefs(context)
        .edit()
        .putBoolean(SelfControlManager.KEY_PANIC_LOCK_NFC_UNLOCK_ENABLED, allowed)
        .apply();
  }

  public static boolean isKioskNfcUnlockAllowed(Context context) {
    return SelfControlManager.isKioskSessionActive(context)
        && SelfControlManager.getPrefs(context)
            .getBoolean(SelfControlManager.KEY_KIOSK_NFC_UNLOCK_ENABLED, false);
  }

  public static void setKioskNfcUnlockAllowed(Context context, boolean allowed) {
    SelfControlManager.getPrefs(context)
        .edit()
        .putBoolean(SelfControlManager.KEY_KIOSK_NFC_UNLOCK_ENABLED, allowed)
        .apply();
  }

  public static boolean canModifyTagsNow(Context context) {
    return canModifyTagsNow(isPanicNfcUnlockAllowed(context), isKioskNfcUnlockAllowed(context));
  }

  @TargetApi(VERSION_CODES.N)
  public static boolean startNfcPanicLock(Context context, int durationMinutes) {
    if (getRegisteredTags(context).isEmpty()) {
      return false;
    }
    PanicLockManager.startNfcPanicLockDirect(context, durationMinutes);
    return true;
  }

  @TargetApi(VERSION_CODES.N)
  public static RegisteredNfcTag tryUnlockPanicWithTag(
      Context context, String scannedUidSha256) {
    if (!isPanicNfcUnlockAllowed(context)) {
      return null;
    }
    RegisteredNfcTag matched = findMatchingTag(getRegisteredTags(context), scannedUidSha256);
    if (matched == null) {
      return null;
    }
    PanicLockManager.clearPanicLockDirect(context);
    return matched;
  }

  public static RegisteredNfcTag tryUnlockKioskWithTag(
      Context context, String scannedUidSha256) {
    if (!isKioskNfcUnlockAllowed(context)) {
      return null;
    }
    RegisteredNfcTag matched = findMatchingTag(getRegisteredTags(context), scannedUidSha256);
    if (matched == null) {
      return null;
    }
    SelfControlManager.clearKioskSession(context);
    return matched;
  }
}
