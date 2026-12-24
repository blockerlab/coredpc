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

import static com.google.common.truth.Truth.assertThat;

import com.afwsamples.testdpc.policy.selfcontrol.quota.AppQuotaManager.AppQuotaGroup;
import com.afwsamples.testdpc.policy.selfcontrol.quota.AppQuotaManager.LabelResolver;
import com.afwsamples.testdpc.policy.selfcontrol.quota.AppQuotaManager.UsageEventSample;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class AppQuotaManagerTest {

  private static final LabelResolver LABELS =
      pkg -> {
        if ("com.instagram.android".equals(pkg)) return "Instagram";
        if ("com.zhiliaoapp.musically".equals(pkg)) return "TikTok";
        if ("com.reddit.frontpage".equals(pkg)) return "Reddit";
        if ("com.google.android.youtube".equals(pkg)) return "YouTube";
        return pkg;
      };

  private static Set<String> setOf(String... pkgs) {
    return new HashSet<>(Arrays.asList(pkgs));
  }

  @Test
  public void parseGroupsJson_migratesLegacyMapAndSkipsZeroEntries() {
    String legacy = "{\"com.reddit.frontpage\": 25, \"com.zero\": 0, \"com.instagram.android\": 15}";
    List<AppQuotaGroup> groups = AppQuotaManager.parseGroupsJson(legacy);

    assertThat(groups).hasSize(2);
    assertThat(groups.get(0).id).isEqualTo("legacy_com.instagram.android");
    assertThat(groups.get(0).packages).containsExactly("com.instagram.android");
    assertThat(groups.get(0).limitMinutes).isEqualTo(15);
    assertThat(groups.get(1).id).isEqualTo("legacy_com.reddit.frontpage");
    assertThat(groups.get(1).packages).containsExactly("com.reddit.frontpage");
    assertThat(groups.get(1).limitMinutes).isEqualTo(25);
  }

  @Test
  public void serializeAndParseGroups_roundTripsAndFiltersInvalid() {
    AppQuotaGroup social =
        new AppQuotaGroup(
            "g_social",
            " Social ",
            setOf("com.reddit.frontpage", "com.instagram.android", " com.instagram.android "),
            25);
    AppQuotaGroup yt =
        new AppQuotaGroup("g_yt", "", setOf("com.google.android.youtube"), 40);

    String json = AppQuotaManager.serializeGroups(Arrays.asList(social, yt));
    List<AppQuotaGroup> parsed = AppQuotaManager.parseGroupsJson(json);

    assertThat(parsed).hasSize(2);
    assertThat(parsed.get(0).id).isEqualTo("g_social");
    assertThat(parsed.get(0).name).isEqualTo("Social");
    assertThat(parsed.get(0).packages)
        .containsExactly("com.instagram.android", "com.reddit.frontpage")
        .inOrder();
    assertThat(parsed.get(0).limitMinutes).isEqualTo(25);
    assertThat(parsed.get(0).getDisplayName(LABELS)).isEqualTo("Social");

    assertThat(parsed.get(1).getDisplayName(LABELS)).isEqualTo("YouTube");

    AppQuotaGroup unnamedMulti =
        new AppQuotaGroup(
            "g_multi",
            "",
            setOf("com.instagram.android", "com.reddit.frontpage", "com.zhiliaoapp.musically"),
            30);
    assertThat(unnamedMulti.getDisplayName(LABELS)).isEqualTo("Instagram +2");

    // Invalid JSON array entries are ignored.
    String withInvalid =
        "[{\"id\":\"\",\"packages\":[],\"limitMinutes\":10},"
            + "{\"packages\":[\"com.a\"],\"limitMinutes\":0},"
            + "{\"packages\":[\"com.b\"],\"limitMinutes\":12}]";
    List<AppQuotaGroup> cleaned = AppQuotaManager.parseGroupsJson(withInvalid);
    assertThat(cleaned).hasSize(1);
    assertThat(cleaned.get(0).id).isEqualTo("grp_2");
    assertThat(cleaned.get(0).packages).containsExactly("com.b");
    assertThat(cleaned.get(0).limitMinutes).isEqualTo(12);
  }

  @Test
  public void isUpdateStrictlyTighter_enforcesAntiBypassRules() {
    AppQuotaGroup a20 = new AppQuotaGroup("a", "", setOf("A"), 20);
    AppQuotaGroup b20 = new AppQuotaGroup("b", "", setOf("B"), 20);
    AppQuotaGroup a15 = new AppQuotaGroup("a", "", setOf("A"), 15);
    AppQuotaGroup ab20 = new AppQuotaGroup("ab", "Social", setOf("A", "B"), 20);
    AppQuotaGroup ab15 = new AppQuotaGroup("ab", "Social", setOf("A", "B"), 15);
    AppQuotaGroup ab25 = new AppQuotaGroup("ab", "Social", setOf("A", "B"), 25);
    AppQuotaGroup a25 = new AppQuotaGroup("a", "", setOf("A"), 25);
    AppQuotaGroup b25 = new AppQuotaGroup("b", "", setOf("B"), 25);
    AppQuotaGroup aRenamed = new AppQuotaGroup("a", "Main A", setOf("A"), 20);

    // Adding a new group is tighter.
    assertThat(AppQuotaManager.isUpdateStrictlyTighter(Collections.emptyList(), Arrays.asList(a20)))
        .isTrue();
    // Lowering limit is tighter.
    assertThat(AppQuotaManager.isUpdateStrictlyTighter(Arrays.asList(a20), Arrays.asList(a15)))
        .isTrue();
    // Adding another app into an existing group at same/lower limit is tighter.
    assertThat(AppQuotaManager.isUpdateStrictlyTighter(Arrays.asList(a20), Arrays.asList(ab20)))
        .isTrue();
    // Merging {A} 20m + {B} 20m into {A, B} 20m is tighter.
    assertThat(
            AppQuotaManager.isUpdateStrictlyTighter(
                Arrays.asList(a20, b20), Arrays.asList(ab20)))
        .isTrue();
    // Merging {A} 15m + {B} 20m into {A, B} 20m loosens A!
    assertThat(
            AppQuotaManager.isUpdateStrictlyTighter(
                Arrays.asList(a15, b20), Arrays.asList(ab20)))
        .isFalse();
    // Merging {A} 15m + {B} 20m into {A, B} 15m is tighter.
    assertThat(
            AppQuotaManager.isUpdateStrictlyTighter(
                Arrays.asList(a15, b20), Arrays.asList(ab15)))
        .isTrue();
    // Splitting {A, B} 25m into {A} 25m + {B} 25m loosens!
    assertThat(
            AppQuotaManager.isUpdateStrictlyTighter(
                Arrays.asList(ab25), Arrays.asList(a25, b25)))
        .isFalse();
    // Removing an app from a group, raising a limit, or removing a group loosens!
    assertThat(AppQuotaManager.isUpdateStrictlyTighter(Arrays.asList(ab20), Arrays.asList(a20)))
        .isFalse();
    assertThat(AppQuotaManager.isUpdateStrictlyTighter(Arrays.asList(a20), Arrays.asList(a25)))
        .isFalse();
    assertThat(AppQuotaManager.isUpdateStrictlyTighter(Arrays.asList(a20), Collections.emptyList()))
        .isFalse();
    // Renaming without changing packages or limit is allowed immediately.
    assertThat(AppQuotaManager.isUpdateStrictlyTighter(Arrays.asList(a20), Arrays.asList(aRenamed)))
        .isTrue();
  }

  @Test
  public void computeForegroundMillisFromEvents_clampsMidnightAndHandlesOpenAndDuplicateEvents() {
    long startOfDay = 1_000_000L;
    long now = startOfDay + 600_000L; // +10 min

    List<UsageEventSample> events =
        Arrays.asList(
            // Out-of-window events ignored
            new UsageEventSample("A", UsageEventSample.EVENT_RESUMED, startOfDay - 50_000L),
            new UsageEventSample("A", UsageEventSample.EVENT_PAUSED, startOfDay - 10_000L),
            // B was open across midnight: paused at +2 min -> credits 2 min
            new UsageEventSample("B", UsageEventSample.EVENT_PAUSED, startOfDay + 120_000L),
            // A resumes at +1m, duplicate resume at +2m, paused at +4m -> credits 3 min
            new UsageEventSample("A", UsageEventSample.EVENT_RESUMED, startOfDay + 60_000L),
            new UsageEventSample("A", UsageEventSample.EVENT_RESUMED, startOfDay + 120_000L),
            new UsageEventSample("A", UsageEventSample.EVENT_PAUSED, startOfDay + 240_000L),
            // Duplicate pause ignored
            new UsageEventSample("A", UsageEventSample.EVENT_PAUSED, startOfDay + 300_000L),
            // C still open at now: resumed at +7m -> credits 3 min
            new UsageEventSample("C", UsageEventSample.EVENT_RESUMED, startOfDay + 420_000L),
            // Future event ignored
            new UsageEventSample("C", UsageEventSample.EVENT_STOPPED, now + 30_000L));

    Map<String, Long> totals =
        AppQuotaManager.computeForegroundMillisFromEvents(events, startOfDay, now);

    assertThat(totals.get("A")).isEqualTo(180_000L);
    assertThat(totals.get("B")).isEqualTo(120_000L);
    assertThat(totals.get("C")).isEqualTo(180_000L);
  }

  @Test
  public void computeExceededPackages_accumulatesSubMinuteSlicesAndHandlesOverlap() {
    AppQuotaGroup social = new AppQuotaGroup("s", "Social", setOf("A", "B", "C"), 2);
    AppQuotaGroup work = new AppQuotaGroup("w", "Work", setOf("C", "D"), 10);

    Map<String, Long> usage = new HashMap<>();
    usage.put("A", 40_000L);
    usage.put("B", 40_000L);
    usage.put("C", 40_000L); // 3 * 40s = 120s = 2m >= 2m limit
    usage.put("D", 60_000L); // Work total = 100s = 1m < 10m limit

    assertThat(AppQuotaManager.computeGroupUsedMillis(social, usage)).isEqualTo(120_000L);
    assertThat(AppQuotaManager.computeGroupUsedMillis(work, usage)).isEqualTo(100_000L);

    Set<String> exceeded = AppQuotaManager.computeExceededPackages(Arrays.asList(social, work), usage);
    assertThat(exceeded).containsExactly("A", "B", "C");
  }

  @Test
  public void formatGroupsDiff_inlineAndDetail() {
    AppQuotaGroup oldSocial =
        new AppQuotaGroup("s", "Social", setOf("com.instagram.android", "com.reddit.frontpage"), 25);
    AppQuotaGroup newSocial =
        new AppQuotaGroup("s", "Social", setOf("com.instagram.android", "com.reddit.frontpage"), 40);
    AppQuotaGroup oldYt =
        new AppQuotaGroup("y", "", setOf("com.google.android.youtube"), 30);
    AppQuotaGroup addedTk =
        new AppQuotaGroup("t", "", setOf("com.zhiliaoapp.musically"), 15);

    String inline =
        AppQuotaManager.formatGroupsDiffInline(
            Arrays.asList(oldSocial, oldYt), Arrays.asList(newSocial, addedTk), LABELS);
    assertThat(inline).contains("Social (25m → 40m)");
    assertThat(inline).contains("Remove YouTube");
    assertThat(inline).contains("(+1 more)");

    String detail =
        AppQuotaManager.formatGroupsDiffDetail(
            Arrays.asList(oldSocial, oldYt), Arrays.asList(newSocial, addedTk), LABELS);
    assertThat(detail).contains("Modified:");
    assertThat(detail).contains("Social: 25 min/day → 40 min/day");
    assertThat(detail).contains("Added:");
    assertThat(detail).contains("TikTok (15 min/day: TikTok)");
    assertThat(detail).contains("Removed:");
    assertThat(detail).contains("YouTube (30 min/day: YouTube)");

    assertThat(
            AppQuotaManager.formatGroupsDiffInline(
                Arrays.asList(oldSocial), Arrays.asList(oldSocial), LABELS))
        .isEqualTo("No net change vs. active quotas");
  }
}
