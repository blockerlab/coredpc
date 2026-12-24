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

package com.afwsamples.testdpc.policy.selfcontrol.quota;

import android.annotation.TargetApi;
import android.app.admin.DevicePolicyManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build.VERSION_CODES;
import android.util.Log;
import com.afwsamples.testdpc.DeviceAdminReceiver;
import com.afwsamples.testdpc.common.Util;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Manages daily screen-time quotas supporting both single-app limits and shared multi-app group
 * budgets (e.g. "Social Media: 25 min combined across Instagram, TikTok, and Reddit").
 *
 * <p>Daily usage is computed via midnight-clamped {@link UsageEvents} with a safe clamped fallback
 * to {@link UsageStatsManager#queryAndAggregateUsageStats(long, long)} for OEMs with sparse event
 * logs.
 */
public final class AppQuotaManager {

  private static final String TAG = "AppQuotaManager";

  private AppQuotaManager() {}

  /** Minimal API-21-compatible label resolver (avoids java.util.function on minSdk 21). */
  public interface LabelResolver {
    String resolve(String packageName);
  }

  /** Immutable representation of a daily quota covering one or more apps. */
  public static final class AppQuotaGroup {
    public final String id;
    public final String name;
    public final Set<String> packages;
    public final int limitMinutes;

    public AppQuotaGroup(String id, String name, Set<String> packages, int limitMinutes) {
      String cleanId = id == null ? "" : id.trim();
      this.id = cleanId.isEmpty() ? "grp" : cleanId;
      this.name = name == null ? "" : name.trim();
      TreeSet<String> sorted = new TreeSet<>();
      if (packages != null) {
        for (String pkg : packages) {
          if (pkg != null) {
            String trimmed = pkg.trim();
            if (!trimmed.isEmpty()) {
              sorted.add(trimmed);
            }
          }
        }
      }
      this.packages = Collections.unmodifiableSet(sorted);
      this.limitMinutes = Math.max(1, limitMinutes);
    }

    public String getDisplayName(LabelResolver resolver) {
      if (!name.isEmpty()) {
        return name;
      }
      if (packages.isEmpty()) {
        return "Quota Group";
      }
      String firstPkg = packages.iterator().next();
      String firstLabel = resolver != null ? resolver.resolve(firstPkg) : firstPkg;
      if (firstLabel == null || firstLabel.trim().isEmpty()) {
        firstLabel = firstPkg;
      }
      if (packages.size() == 1) {
        return firstLabel;
      }
      return firstLabel + " +" + (packages.size() - 1);
    }
  }

  /** Pure-Java snapshot of an Android {@link UsageEvents.Event} for deterministic testing. */
  public static final class UsageEventSample {
    public static final int EVENT_RESUMED = 1;
    public static final int EVENT_PAUSED = 2;
    public static final int EVENT_STOPPED = 23;

    public final String packageName;
    public final int eventType;
    public final long timestampMs;

    public UsageEventSample(String packageName, int eventType, long timestampMs) {
      this.packageName = packageName;
      this.eventType = eventType;
      this.timestampMs = timestampMs;
    }
  }

  // --- Serialization & Migration ---

  public static String serializeGroups(List<AppQuotaGroup> groups) {
    JSONArray arr = new JSONArray();
    if (groups == null) {
      return arr.toString();
    }
    for (AppQuotaGroup g : groups) {
      if (g == null || g.packages.isEmpty() || g.limitMinutes <= 0) {
        continue;
      }
      try {
        JSONObject obj = new JSONObject();
        obj.put("id", g.id);
        obj.put("name", g.name);
        JSONArray pkgs = new JSONArray();
        for (String pkg : g.packages) {
          pkgs.put(pkg);
        }
        obj.put("packages", pkgs);
        obj.put("limitMinutes", g.limitMinutes);
        arr.put(obj);
      } catch (JSONException e) {
        Log.w(TAG, "Failed serializing quota group " + g.id, e);
      }
    }
    return arr.toString();
  }

  public static List<AppQuotaGroup> parseGroupsJson(String rawJson) {
    List<AppQuotaGroup> result = new ArrayList<>();
    if (rawJson == null) {
      return result;
    }
    String trimmed = rawJson.trim();
    if (trimmed.isEmpty()) {
      return result;
    }
    try {
      if (trimmed.startsWith("[")) {
        JSONArray arr = new JSONArray(trimmed);
        for (int i = 0; i < arr.length(); i++) {
          JSONObject obj = arr.optJSONObject(i);
          if (obj == null) {
            continue;
          }
          String id = obj.optString("id", "").trim();
          if (id.isEmpty()) {
            id = "grp_" + i;
          }
          String name = obj.optString("name", "").trim();
          int limitMinutes = obj.optInt("limitMinutes", 0);
          JSONArray pkgsArr = obj.optJSONArray("packages");
          TreeSet<String> pkgs = new TreeSet<>();
          if (pkgsArr != null) {
            for (int j = 0; j < pkgsArr.length(); j++) {
              String pkg = pkgsArr.optString(j, "").trim();
              if (!pkg.isEmpty()) {
                pkgs.add(pkg);
              }
            }
          }
          if (!pkgs.isEmpty() && limitMinutes > 0) {
            result.add(new AppQuotaGroup(id, name, pkgs, limitMinutes));
          }
        }
      } else if (trimmed.startsWith("{")) {
        JSONObject obj = new JSONObject(trimmed);
        TreeSet<String> sortedKeys = new TreeSet<>();
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
          String k = keys.next();
          if (k != null && !k.trim().isEmpty()) {
            sortedKeys.add(k.trim());
          }
        }
        for (String pkg : sortedKeys) {
          int mins = obj.optInt(pkg, 0);
          if (mins > 0) {
            result.add(
                new AppQuotaGroup("legacy_" + pkg, "", Collections.singleton(pkg), mins));
          }
        }
      }
    } catch (JSONException e) {
      Log.w(TAG, "Failed parsing quota groups JSON", e);
      return new ArrayList<>();
    }
    return result;
  }

  public static String serializeLegacyDailyQuotasMap(Map<String, Integer> map) {
    JSONObject obj = new JSONObject();
    if (map == null) {
      return obj.toString();
    }
    for (Map.Entry<String, Integer> e : map.entrySet()) {
      if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
        try {
          obj.put(e.getKey(), e.getValue());
        } catch (JSONException err) {
          Log.w(TAG, "Failed serializing daily quota for " + e.getKey(), err);
        }
      }
    }
    return obj.toString();
  }

  public static Map<String, Integer> buildSingleAppMirrorMap(List<AppQuotaGroup> groups) {
    Map<String, Integer> singleMap = new LinkedHashMap<>();
    if (groups == null) {
      return singleMap;
    }
    for (AppQuotaGroup g : groups) {
      if (g != null && g.packages.size() == 1 && g.limitMinutes > 0) {
        String pkg = g.packages.iterator().next();
        Integer existing = singleMap.get(pkg);
        if (existing == null || g.limitMinutes < existing) {
          singleMap.put(pkg, g.limitMinutes);
        }
      }
    }
    return singleMap;
  }

  public static Map<String, Integer> buildEffectiveDailyQuotasMap(List<AppQuotaGroup> groups) {
    Map<String, Integer> map = new HashMap<>();
    if (groups == null) {
      return map;
    }
    for (AppQuotaGroup g : groups) {
      if (g == null || g.limitMinutes <= 0) {
        continue;
      }
      for (String pkg : g.packages) {
        Integer existing = map.get(pkg);
        if (existing == null || g.limitMinutes < existing) {
          map.put(pkg, g.limitMinutes);
        }
      }
    }
    return map;
  }

  public static List<AppQuotaGroup> getQuotaGroups(Context context) {
    SharedPreferences prefs = SelfControlManager.getPrefs(context);
    String groupsRaw = prefs.getString(SelfControlManager.KEY_QUOTA_GROUPS_JSON, null);
    if (groupsRaw != null) {
      return parseGroupsJson(groupsRaw);
    }
    String legacyRaw = prefs.getString(SelfControlManager.KEY_DAILY_QUOTAS_JSON, "{}");
    return parseGroupsJson(legacyRaw);
  }

  public static Map<String, Integer> getEffectiveDailyQuotasMap(Context context) {
    return buildEffectiveDailyQuotasMap(getQuotaGroups(context));
  }

  public static void setDailyQuotasDirect(Context context, String rawJson) {
    List<AppQuotaGroup> groups = parseGroupsJson(rawJson);
    String serializedGroups = serializeGroups(groups);
    String legacyMirror = serializeLegacyDailyQuotasMap(buildSingleAppMirrorMap(groups));
    SelfControlManager.getPrefs(context)
        .edit()
        .putString(SelfControlManager.KEY_QUOTA_GROUPS_JSON, serializedGroups)
        .putString(SelfControlManager.KEY_DAILY_QUOTAS_JSON, legacyMirror)
        .apply();
    SelfControlManager.removePendingChange(context, SelfControlManager.ACTION_TYPE_SET_DAILY_QUOTAS);
    reconcileDailyQuotas(context);
    SelfControlManager.scheduleNextExactReconcileAlarm(context);
  }

  // --- Anti-Bypass Tightening Evaluation ---

  /**
   * Returns {@code true} iff every existing quota group is dominated by at least one group in
   * {@code newGroups} covering all of its packages with an equal or lower daily minute limit.
   */
  public static boolean isUpdateStrictlyTighter(
      List<AppQuotaGroup> oldGroups, List<AppQuotaGroup> newGroups) {
    if (oldGroups == null || oldGroups.isEmpty()) {
      return true;
    }
    if (newGroups == null || newGroups.isEmpty()) {
      return false;
    }
    for (AppQuotaGroup oldG : oldGroups) {
      if (oldG == null || oldG.packages.isEmpty()) {
        continue;
      }
      boolean dominated = false;
      for (AppQuotaGroup newG : newGroups) {
        if (newG == null || newG.packages.isEmpty()) {
          continue;
        }
        if (newG.packages.containsAll(oldG.packages) && newG.limitMinutes <= oldG.limitMinutes) {
          dominated = true;
          break;
        }
      }
      if (!dominated) {
        return false;
      }
    }
    return true;
  }

  // --- Midnight-Clamped UsageEvents Computation ---

  public static Map<String, Long> computeForegroundMillisFromEvents(
      List<UsageEventSample> events, long startOfDayMs, long nowMs) {
    Map<String, Long> totalsMs = new HashMap<>();
    if (events == null || events.isEmpty() || nowMs <= startOfDayMs) {
      return totalsMs;
    }
    Map<String, Long> openStartMs = new HashMap<>();
    Set<String> seenPackages = new HashSet<>();

    for (UsageEventSample sample : events) {
      if (sample == null || sample.packageName == null || sample.packageName.isEmpty()) {
        continue;
      }
      long ts = sample.timestampMs;
      if (ts < startOfDayMs || ts > nowMs) {
        continue;
      }
      String pkg = sample.packageName;
      if (sample.eventType == UsageEventSample.EVENT_RESUMED) {
        seenPackages.add(pkg);
        if (!openStartMs.containsKey(pkg)) {
          openStartMs.put(pkg, ts);
        }
      } else if (sample.eventType == UsageEventSample.EVENT_PAUSED
          || sample.eventType == UsageEventSample.EVENT_STOPPED) {
        Long openStart = openStartMs.remove(pkg);
        if (openStart != null) {
          addUsageMillis(totalsMs, pkg, Math.max(0L, ts - openStart));
        } else if (!seenPackages.contains(pkg)) {
          // Session started before midnight and ended today: clamp start to midnight.
          addUsageMillis(totalsMs, pkg, Math.max(0L, ts - startOfDayMs));
        }
        seenPackages.add(pkg);
      }
    }

    for (Map.Entry<String, Long> entry : openStartMs.entrySet()) {
      addUsageMillis(totalsMs, entry.getKey(), Math.max(0L, nowMs - entry.getValue()));
    }
    return totalsMs;
  }

  private static void addUsageMillis(Map<String, Long> totalsMs, String pkg, long deltaMs) {
    if (deltaMs <= 0L) {
      return;
    }
    Long existing = totalsMs.get(pkg);
    totalsMs.put(pkg, (existing == null ? 0L : existing) + deltaMs);
  }

  public static long computeGroupUsedMillis(
      AppQuotaGroup group, Map<String, Long> usageMillisByPackage) {
    if (group == null || usageMillisByPackage == null || usageMillisByPackage.isEmpty()) {
      return 0L;
    }
    long sum = 0L;
    for (String pkg : group.packages) {
      Long used = usageMillisByPackage.get(pkg);
      if (used != null && used > 0L) {
        sum += used;
      }
    }
    return sum;
  }

  public static long millisToWholeMinutes(long millis) {
    return Math.max(0L, millis) / 60_000L;
  }

  public static Set<String> computeExceededPackages(
      List<AppQuotaGroup> groups, Map<String, Long> usageMillisByPackage) {
    Set<String> exceeded = new HashSet<>();
    if (groups == null || groups.isEmpty()) {
      return exceeded;
    }
    for (AppQuotaGroup g : groups) {
      if (g == null || g.packages.isEmpty() || g.limitMinutes <= 0) {
        continue;
      }
      long usedMin = millisToWholeMinutes(computeGroupUsedMillis(g, usageMillisByPackage));
      if (usedMin >= g.limitMinutes) {
        exceeded.addAll(g.packages);
      }
    }
    return exceeded;
  }

  public static Map<String, Long> queryTodayForegroundMillisByPackage(Context context) {
    UsageStatsManager usm =
        (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
    if (usm == null) {
      return new HashMap<>();
    }
    Calendar cal = Calendar.getInstance();
    cal.set(Calendar.HOUR_OF_DAY, 0);
    cal.set(Calendar.MINUTE, 0);
    cal.set(Calendar.SECOND, 0);
    cal.set(Calendar.MILLISECOND, 0);
    long startOfDay = cal.getTimeInMillis();
    long now = System.currentTimeMillis();
    if (now <= startOfDay) {
      return new HashMap<>();
    }

    List<UsageEventSample> samples = new ArrayList<>();
    try {
      UsageEvents usageEvents = usm.queryEvents(startOfDay, now);
      if (usageEvents != null) {
        UsageEvents.Event event = new UsageEvents.Event();
        while (usageEvents.hasNextEvent()) {
          usageEvents.getNextEvent(event);
          int type = event.getEventType();
          if (type == UsageEventSample.EVENT_RESUMED
              || type == UsageEventSample.EVENT_PAUSED
              || type == UsageEventSample.EVENT_STOPPED) {
            samples.add(
                new UsageEventSample(event.getPackageName(), type, event.getTimeStamp()));
          }
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed querying UsageEvents; falling back to aggregated stats", e);
    }

    Map<String, Long> result = computeForegroundMillisFromEvents(samples, startOfDay, now);
    if (!result.isEmpty()) {
      return result;
    }

    // OEM fallback when queryEvents returns no activity transitions.
    long maxWindowMs = Math.max(0L, now - startOfDay);
    try {
      Map<String, UsageStats> stats = usm.queryAndAggregateUsageStats(startOfDay, now);
      if (stats != null) {
        for (Map.Entry<String, UsageStats> entry : stats.entrySet()) {
          UsageStats us = entry.getValue();
          if (us != null) {
            long fg = Math.min(Math.max(0L, us.getTotalTimeInForeground()), maxWindowMs);
            if (fg > 0L) {
              result.put(entry.getKey(), fg);
            }
          }
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Failed querying aggregated UsageStats", e);
    }
    return result;
  }

  public static long getTodayForegroundMinutes(Context context, String packageName) {
    if (packageName == null || packageName.isEmpty()) {
      return 0L;
    }
    Map<String, Long> usageByPkg = queryTodayForegroundMillisByPackage(context);
    Long millis = usageByPkg.get(packageName);
    return millis == null ? 0L : millisToWholeMinutes(millis);
  }

  // --- Enforcement Reconciliation ---

  @TargetApi(VERSION_CODES.N)
  public static void reconcileDailyQuotas(Context context) {
    if (Util.SDK_INT < VERSION_CODES.N) {
      return;
    }
    if (!Util.isDeviceOwner(context) && !Util.isProfileOwner(context)) {
      return;
    }
    SharedPreferences prefs = SelfControlManager.getPrefs(context);
    List<AppQuotaGroup> groups = getQuotaGroups(context);
    Set<String> prevSuspended =
        new HashSet<>(
            prefs.getStringSet(
                SelfControlManager.KEY_QUOTA_SUSPENDED_TODAY, Collections.emptySet()));
    DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
    ComponentName admin = DeviceAdminReceiver.getComponentName(context);

    if (groups.isEmpty()) {
      if (!prevSuspended.isEmpty()) {
        prefs
            .edit()
            .putStringSet(SelfControlManager.KEY_QUOTA_SUSPENDED_TODAY, Collections.emptySet())
            .apply();
        SelfControlManager.unsuspendPackagesIfUnheld(context, prevSuspended);
      }
      return;
    }

    if (!SelfControlManager.hasUsageStatsPermission(context)) {
      Log.w(
          TAG,
          "Daily Quotas active but Usage Access permission is missing! "
              + "Retaining suspensions to prevent quota bypass.");
      return;
    }

    Map<String, Long> usageByPkg = queryTodayForegroundMillisByPackage(context);
    Set<String> exceeded = computeExceededPackages(groups, usageByPkg);
    Set<String> newSuspended = new HashSet<>();

    for (String pkg : exceeded) {
      if (SelfControlManager.isExemptSystemPackage(context, pkg)) {
        continue;
      }
      try {
        if (!dpm.isPackageSuspended(admin, pkg)) {
          dpm.setPackagesSuspended(admin, new String[] {pkg}, true);
        }
        newSuspended.add(pkg);
      } catch (Exception e) {
        Log.w(TAG, "Failed suspending quota-exceeded package: " + pkg, e);
      }
    }

    List<String> toRelease = new ArrayList<>();
    for (String prevPkg : prevSuspended) {
      if (!newSuspended.contains(prevPkg)) {
        toRelease.add(prevPkg);
      }
    }
    prefs
        .edit()
        .putStringSet(SelfControlManager.KEY_QUOTA_SUSPENDED_TODAY, newSuspended)
        .apply();
    SelfControlManager.unsuspendPackagesIfUnheld(context, toRelease);
  }

  // --- PendingChange Diff Formatting ---

  public static String formatGroupsDiffInline(
      List<AppQuotaGroup> cur, List<AppQuotaGroup> req, LabelResolver resolver) {
    List<AppQuotaGroup> safeCur = cur == null ? Collections.emptyList() : cur;
    List<AppQuotaGroup> safeReq = req == null ? Collections.emptyList() : req;

    Map<String, AppQuotaGroup> curById = new LinkedHashMap<>();
    for (AppQuotaGroup g : safeCur) {
      curById.put(g.id, g);
    }
    Map<String, AppQuotaGroup> reqById = new LinkedHashMap<>();
    for (AppQuotaGroup g : safeReq) {
      reqById.put(g.id, g);
    }

    Set<String> matchedCurIds = new HashSet<>();
    Set<String> matchedReqIds = new HashSet<>();
    List<String> changes = new ArrayList<>();

    for (AppQuotaGroup r : safeReq) {
      AppQuotaGroup match = curById.get(r.id);
      if (match == null) {
        for (AppQuotaGroup c : safeCur) {
          if (!matchedCurIds.contains(c.id) && c.packages.equals(r.packages)) {
            match = c;
            break;
          }
        }
      }
      if (match != null) {
        matchedCurIds.add(match.id);
        matchedReqIds.add(r.id);
        boolean limitChanged = match.limitMinutes != r.limitMinutes;
        boolean pkgsChanged = !match.packages.equals(r.packages);
        boolean nameChanged = !match.name.equals(r.name);
        if (limitChanged && pkgsChanged) {
          changes.add(
              r.getDisplayName(resolver)
                  + " ("
                  + match.limitMinutes
                  + "m → "
                  + r.limitMinutes
                  + "m, "
                  + match.packages.size()
                  + " → "
                  + r.packages.size()
                  + " apps)");
        } else if (limitChanged) {
          changes.add(
              r.getDisplayName(resolver)
                  + " ("
                  + match.limitMinutes
                  + "m → "
                  + r.limitMinutes
                  + "m)");
        } else if (pkgsChanged) {
          changes.add(
              r.getDisplayName(resolver)
                  + " ("
                  + match.packages.size()
                  + " → "
                  + r.packages.size()
                  + " apps)");
        } else if (nameChanged) {
          changes.add(
              match.getDisplayName(resolver) + " → " + r.getDisplayName(resolver));
        }
      }
    }

    for (AppQuotaGroup c : safeCur) {
      if (!matchedCurIds.contains(c.id)) {
        changes.add("Remove " + c.getDisplayName(resolver));
      }
    }
    for (AppQuotaGroup r : safeReq) {
      if (!matchedReqIds.contains(r.id)) {
        String prefix =
            r.packages.size() > 1
                ? "(" + r.packages.size() + " apps, +" + r.limitMinutes + "m)"
                : "(+" + r.limitMinutes + "m)";
        changes.add(r.getDisplayName(resolver) + " " + prefix);
      }
    }

    if (changes.isEmpty()) {
      return "No net change vs. active quotas";
    }
    if (changes.size() <= 2) {
      return joinWithComma(changes, changes.size());
    }
    return joinWithComma(changes, 2) + " (+" + (changes.size() - 2) + " more)";
  }

  public static String formatGroupsDiffDetail(
      List<AppQuotaGroup> cur, List<AppQuotaGroup> req, LabelResolver resolver) {
    List<AppQuotaGroup> safeCur = cur == null ? Collections.emptyList() : cur;
    List<AppQuotaGroup> safeReq = req == null ? Collections.emptyList() : req;

    Map<String, AppQuotaGroup> curById = new LinkedHashMap<>();
    for (AppQuotaGroup g : safeCur) {
      curById.put(g.id, g);
    }

    Set<String> matchedCurIds = new HashSet<>();
    Set<String> matchedReqIds = new HashSet<>();
    List<String> addedLines = new ArrayList<>();
    List<String> removedLines = new ArrayList<>();
    List<String> modifiedLines = new ArrayList<>();

    for (AppQuotaGroup r : safeReq) {
      AppQuotaGroup match = curById.get(r.id);
      if (match == null) {
        for (AppQuotaGroup c : safeCur) {
          if (!matchedCurIds.contains(c.id) && c.packages.equals(r.packages)) {
            match = c;
            break;
          }
        }
      }
      if (match != null) {
        matchedCurIds.add(match.id);
        matchedReqIds.add(r.id);
        if (match.limitMinutes != r.limitMinutes
            || !match.packages.equals(r.packages)
            || !match.name.equals(r.name)) {
          StringBuilder line = new StringBuilder();
          line.append("• ").append(r.getDisplayName(resolver)).append(": ");
          if (match.limitMinutes != r.limitMinutes) {
            line.append(match.limitMinutes)
                .append(" min/day → ")
                .append(r.limitMinutes)
                .append(" min/day");
          } else {
            line.append(r.limitMinutes).append(" min/day");
          }
          if (!match.packages.equals(r.packages)) {
            line.append(" (apps: ")
                .append(formatPackagesLabel(match.packages, resolver))
                .append(" → ")
                .append(formatPackagesLabel(r.packages, resolver))
                .append(")");
          } else if (r.packages.size() > 1) {
            line.append(" (").append(formatPackagesLabel(r.packages, resolver)).append(")");
          }
          modifiedLines.add(line.toString());
        }
      }
    }

    for (AppQuotaGroup c : safeCur) {
      if (!matchedCurIds.contains(c.id)) {
        removedLines.add(
            "• "
                + c.getDisplayName(resolver)
                + " ("
                + c.limitMinutes
                + " min/day: "
                + formatPackagesLabel(c.packages, resolver)
                + ")");
      }
    }
    for (AppQuotaGroup r : safeReq) {
      if (!matchedReqIds.contains(r.id)) {
        addedLines.add(
            "• "
                + r.getDisplayName(resolver)
                + " ("
                + r.limitMinutes
                + " min/day: "
                + formatPackagesLabel(r.packages, resolver)
                + ")");
      }
    }

    if (addedLines.isEmpty() && removedLines.isEmpty() && modifiedLines.isEmpty()) {
      return "No net change vs. active quotas.";
    }

    StringBuilder sb = new StringBuilder();
    if (!modifiedLines.isEmpty()) {
      sb.append("Modified:\n");
      for (String l : modifiedLines) {
        sb.append(l).append('\n');
      }
    }
    if (!addedLines.isEmpty()) {
      if (sb.length() > 0) {
        sb.append('\n');
      }
      sb.append("Added:\n");
      for (String l : addedLines) {
        sb.append(l).append('\n');
      }
    }
    if (!removedLines.isEmpty()) {
      if (sb.length() > 0) {
        sb.append('\n');
      }
      sb.append("Removed:\n");
      for (String l : removedLines) {
        sb.append(l).append('\n');
      }
    }
    return sb.toString().trim();
  }

  private static String formatPackagesLabel(Set<String> packages, LabelResolver resolver) {
    List<String> labels = new ArrayList<>();
    for (String pkg : packages) {
      String label = resolver != null ? resolver.resolve(pkg) : pkg;
      labels.add((label == null || label.trim().isEmpty()) ? pkg : label);
    }
    return joinWithComma(labels, labels.size());
  }

  private static String joinWithComma(List<String> items, int count) {
    StringBuilder sb = new StringBuilder();
    int limit = Math.min(items.size(), count);
    for (int i = 0; i < limit; i++) {
      if (i > 0) {
        sb.append(", ");
      }
      sb.append(items.get(i));
    }
    return sb.toString();
  }
}
