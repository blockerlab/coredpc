package com.afwsamples.testdpc.policy.selfcontrol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Pure-JDK helper for CoreDPC's App Inbox, new-app install mode strictness ranking, and Custom
 * Tab / in-app browser activity detection. Kept free of Android framework APIs so Bazel {@code
 * java_test} targets can test it directly.
 */
public final class AppInboxHelper {

  public static final String STATUS_NEW_BROWSER_BLOCKED = "new_browser_blocked";
  public static final String STATUS_NEW_APP_SUSPENDED = "new_app_suspended";
  public static final String STATUS_IN_APP_BROWSER_BLOCKED = "in_app_browser_blocked";

  public static final int MAX_ENTRIES = 120;

  private AppInboxHelper() {}

  public static final class InboxEntry {
    public final String packageName;
    public final String appLabel;
    public final String status;
    public final boolean dismissed;
    public final long firstSeenAt;
    public final long lastEventAt;
    public final int blockedHits;
    public final String lastReason;

    public InboxEntry(
        String packageName,
        String appLabel,
        String status,
        boolean dismissed,
        long firstSeenAt,
        long lastEventAt,
        int blockedHits,
        String lastReason) {
      this.packageName = packageName != null ? packageName : "";
      this.appLabel = appLabel != null && !appLabel.isEmpty() ? appLabel : this.packageName;
      this.status = status != null ? status : STATUS_IN_APP_BROWSER_BLOCKED;
      this.dismissed = dismissed;
      this.firstSeenAt = firstSeenAt;
      this.lastEventAt = lastEventAt;
      this.blockedHits = Math.max(0, blockedHits);
      this.lastReason = lastReason != null ? lastReason : "";
    }

    public JSONObject toJson() throws JSONException {
      JSONObject obj = new JSONObject();
      obj.put("packageName", packageName);
      obj.put("appLabel", appLabel);
      obj.put("status", status);
      obj.put("dismissed", dismissed);
      obj.put("firstSeenAt", firstSeenAt);
      obj.put("lastEventAt", lastEventAt);
      obj.put("blockedHits", blockedHits);
      obj.put("lastReason", lastReason);
      return obj;
    }

    public static InboxEntry fromJson(JSONObject obj) {
      if (obj == null) {
        return null;
      }
      String pkg = obj.optString("packageName", "").trim();
      if (pkg.isEmpty()) {
        return null;
      }
      return new InboxEntry(
          pkg,
          obj.optString("appLabel", pkg),
          obj.optString("status", STATUS_IN_APP_BROWSER_BLOCKED),
          obj.optBoolean("dismissed", false),
          obj.optLong("firstSeenAt", 0L),
          obj.optLong("lastEventAt", 0L),
          obj.optInt("blockedHits", 0),
          obj.optString("lastReason", ""));
    }
  }

  public static List<InboxEntry> parseEntries(String json) {
    List<InboxEntry> result = new ArrayList<>();
    if (json == null || json.trim().isEmpty()) {
      return result;
    }
    try {
      JSONArray arr = new JSONArray(json);
      for (int i = 0; i < arr.length(); i++) {
        InboxEntry entry = InboxEntry.fromJson(arr.optJSONObject(i));
        if (entry != null) {
          result.add(entry);
        }
      }
    } catch (JSONException ignored) {
      return new ArrayList<>();
    }
    sortNewestFirst(result);
    return result;
  }

  public static String serializeEntries(List<InboxEntry> entries) {
    List<InboxEntry> copy = entries != null ? new ArrayList<>(entries) : new ArrayList<>();
    sortNewestFirst(copy);
    if (copy.size() > MAX_ENTRIES) {
      copy = copy.subList(0, MAX_ENTRIES);
    }
    JSONArray arr = new JSONArray();
    for (InboxEntry e : copy) {
      if (e == null || e.packageName.isEmpty()) {
        continue;
      }
      try {
        arr.put(e.toJson());
      } catch (JSONException ignored) {
      }
    }
    return arr.toString();
  }

  public static String upsertEntry(
      String json,
      String packageName,
      String appLabel,
      String status,
      String reason,
      long nowMillis,
      boolean undismissOnEscalation) {
    if (packageName == null || packageName.trim().isEmpty()) {
      return json != null ? json : "[]";
    }
    String pkg = packageName.trim();
    List<InboxEntry> entries = parseEntries(json);
    InboxEntry existing = null;
    int existingIdx = -1;
    for (int i = 0; i < entries.size(); i++) {
      if (pkg.equals(entries.get(i).packageName)) {
        existing = entries.get(i);
        existingIdx = i;
        break;
      }
    }
    String safeLabel =
        appLabel != null && !appLabel.trim().isEmpty()
            ? appLabel.trim()
            : (existing != null ? existing.appLabel : pkg);
    String safeStatus = status != null && !status.trim().isEmpty() ? status : STATUS_IN_APP_BROWSER_BLOCKED;
    String safeReason = reason != null ? reason.trim() : "";

    boolean dismissed = false;
    long firstSeen = nowMillis;
    int hits = 0;
    if (existing != null) {
      firstSeen = existing.firstSeenAt > 0L ? existing.firstSeenAt : nowMillis;
      hits = existing.blockedHits;
      boolean statusChanged = !safeStatus.equals(existing.status);
      if (undismissOnEscalation && statusChanged) {
        dismissed = false;
      } else {
        dismissed = existing.dismissed;
      }
      if (safeReason.isEmpty()) {
        safeReason = existing.lastReason;
      }
    }

    InboxEntry updated =
        new InboxEntry(pkg, safeLabel, safeStatus, dismissed, firstSeen, nowMillis, hits, safeReason);
    if (existingIdx >= 0) {
      entries.set(existingIdx, updated);
    } else {
      entries.add(updated);
    }
    return serializeEntries(entries);
  }

  public static String recordWebViewHit(
      String json, String packageName, String appLabel, String reason, long nowMillis) {
    if (packageName == null || packageName.trim().isEmpty()) {
      return json != null ? json : "[]";
    }
    String pkg = packageName.trim();
    List<InboxEntry> entries = parseEntries(json);
    InboxEntry existing = null;
    int existingIdx = -1;
    for (int i = 0; i < entries.size(); i++) {
      if (pkg.equals(entries.get(i).packageName)) {
        existing = entries.get(i);
        existingIdx = i;
        break;
      }
    }
    String safeLabel =
        appLabel != null && !appLabel.trim().isEmpty()
            ? appLabel.trim()
            : (existing != null ? existing.appLabel : pkg);
    String safeReason = reason != null ? reason.trim() : "In-app browser blocked";
    String status =
        existing != null ? existing.status : STATUS_IN_APP_BROWSER_BLOCKED;
    boolean dismissed = existing != null && existing.dismissed;
    long firstSeen = existing != null && existing.firstSeenAt > 0L ? existing.firstSeenAt : nowMillis;
    int nextHits = (existing != null ? existing.blockedHits : 0) + 1;

    InboxEntry updated =
        new InboxEntry(pkg, safeLabel, status, dismissed, firstSeen, nowMillis, nextHits, safeReason);
    if (existingIdx >= 0) {
      entries.set(existingIdx, updated);
    } else {
      entries.add(updated);
    }
    return serializeEntries(entries);
  }

  public static String setDismissed(String json, String packageName, boolean dismissed) {
    if (packageName == null || packageName.trim().isEmpty()) {
      return json != null ? json : "[]";
    }
    String pkg = packageName.trim();
    List<InboxEntry> entries = parseEntries(json);
    for (int i = 0; i < entries.size(); i++) {
      InboxEntry e = entries.get(i);
      if (pkg.equals(e.packageName)) {
        entries.set(
            i,
            new InboxEntry(
                e.packageName,
                e.appLabel,
                e.status,
                dismissed,
                e.firstSeenAt,
                e.lastEventAt,
                e.blockedHits,
                e.lastReason));
        break;
      }
    }
    return serializeEntries(entries);
  }

  public static String removeEntry(String json, String packageName) {
    if (packageName == null || packageName.trim().isEmpty()) {
      return json != null ? json : "[]";
    }
    String pkg = packageName.trim();
    List<InboxEntry> entries = parseEntries(json);
    List<InboxEntry> kept = new ArrayList<>();
    for (InboxEntry e : entries) {
      if (!pkg.equals(e.packageName)) {
        kept.add(e);
      }
    }
    return serializeEntries(kept);
  }

  public static String removeEntriesByStatus(String json, String status) {
    if (status == null || status.trim().isEmpty()) {
      return json != null ? json : "[]";
    }
    List<InboxEntry> entries = parseEntries(json);
    List<InboxEntry> kept = new ArrayList<>();
    for (InboxEntry e : entries) {
      if (!status.equals(e.status)) {
        kept.add(e);
      }
    }
    return serializeEntries(kept);
  }

  public static int countUnreviewed(String json) {
    int count = 0;
    for (InboxEntry e : parseEntries(json)) {
      if (!e.dismissed) {
        count++;
      }
    }
    return count;
  }

  public static List<InboxEntry> getVisibleEntries(String json, boolean includeDismissed) {
    List<InboxEntry> all = parseEntries(json);
    if (includeDismissed) {
      return all;
    }
    List<InboxEntry> visible = new ArrayList<>();
    for (InboxEntry e : all) {
      if (!e.dismissed) {
        visible.add(e);
      }
    }
    return visible;
  }

  /**
   * Maps install mode constants to monotonic strictness rank:
   * OFF (0) -> 0, SMART_BROWSERS_ONLY (3) -> 1, SMART (1) -> 2, HARD (2) -> 3.
   */
  public static int getInstallModeStrictnessRank(int mode) {
    switch (mode) {
      case 0: // INSTALL_MODE_OFF
        return 0;
      case 3: // INSTALL_MODE_SMART_BROWSERS_ONLY
        return 1;
      case 1: // INSTALL_MODE_SMART
        return 2;
      case 2: // INSTALL_MODE_HARD
        return 3;
      default:
        return 0;
    }
  }

  /**
   * Returns {@code true} when an activity class name looks like a Custom Tab, Auth Tab, or
   * embedded in-app browser sheet rather than a browser's main tabbed window.
   */
  public static boolean isCustomTabActivityClass(String className) {
    if (className == null || className.trim().isEmpty()) {
      return false;
    }
    String lower = className.trim().toLowerCase(Locale.ROOT);
    if (lower.contains("chrometabbedactivity")) {
      return false;
    }
    return lower.contains("customtab")
        || lower.contains("authtab")
        || lower.contains("externalappbrowseractivity")
        || lower.contains("inappbrowseractivity")
        || lower.contains("browseractivity");
  }

  private static void sortNewestFirst(List<InboxEntry> entries) {
    Collections.sort(
        entries,
        new Comparator<InboxEntry>() {
          @Override
          public int compare(InboxEntry a, InboxEntry b) {
            int cmp = Long.compare(b.lastEventAt, a.lastEventAt);
            if (cmp != 0) {
              return cmp;
            }
            return a.packageName.compareToIgnoreCase(b.packageName);
          }
        });
  }
}
