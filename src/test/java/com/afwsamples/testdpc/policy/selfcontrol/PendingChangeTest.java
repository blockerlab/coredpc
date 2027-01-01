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

import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager.BankingWatchdogEvent;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager.BankingWatchdogResult;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager.PendingChange;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    long twentyMinutesAfterReady = readyAt + TimeUnit.MINUTES.toMillis(20);

    assertThat(change.isReady(twentyMinutesAfterReady)).isTrue();
    assertThat(change.isExpired(twentyMinutesAfterReady)).isFalse();
  }

  @Test
  public void pendingChange_afterHours_doesNotAutoRelockOrExpireIfUserForgets() {
    long requestedAt = 1_000_000L;
    long readyAt = requestedAt + TimeUnit.MINUTES.toMillis(60);

    PendingChange change =
        new PendingChange(
            "test_change_4",
            SelfControlManager.ACTION_TYPE_SET_DELAY,
            "",
            "0",
            "Set Cooldown Delay to 0m",
            requestedAt,
            readyAt,
            true);

    long hoursLater = readyAt + TimeUnit.HOURS.toMillis(5);

    assertThat(change.isExpired(hoursLater)).isFalse();
    assertThat(change.isReady(hoursLater)).isTrue();
    assertThat(change.autoApplyWhenReady).isTrue();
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
    assertThat(restored.autoApplyWhenReady).isFalse();

    PendingChange explicitFalse =
        new PendingChange(
            "unsuspend:com.social.app:false",
            SelfControlManager.ACTION_TYPE_UNSUSPEND_APP,
            "com.social.app",
            "30",
            "Unlock Social App for 30m",
            1_600_000_000_000L,
            1_600_000_900_000L,
            false);
    PendingChange restoredFalse = PendingChange.fromJson(explicitFalse.toJson());
    assertThat(restoredFalse.autoApplyWhenReady).isFalse();

    PendingChange withAutoApply =
        new PendingChange(
            "unsuspend:com.social.app:true",
            SelfControlManager.ACTION_TYPE_UNSUSPEND_APP,
            "com.social.app",
            "45",
            "Unlock Social App for 45m",
            1_600_000_000_000L,
            1_600_000_900_000L,
            true);
    PendingChange restoredTrue = PendingChange.fromJson(withAutoApply.toJson());
    assertThat(restoredTrue.id).isEqualTo(withAutoApply.id);
    assertThat(restoredTrue.autoApplyWhenReady).isTrue();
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
    assertThat(SelfControlManager.DEFAULT_BASELINE_FLOOR_MINUTES).isEqualTo(0);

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

  @Test
  public void compiledKeywordIndex_blocksCompoundPhrasesWithoutOverblockingSingleWords() {
    String rules = "women bikini\n"
        + "bikini top\n"
        + "bikini set\n"
        + "bikini photos\n"
        + "bikini try on\n"
        + "micro bikini\n"
        + "lingerie collection\n"
        + "calvin klein lingerie\n"
        + "lingerie photoshoot\n"
        + "sheer lingerie\n"
        + "nude pics\n"
        + "send nudes\n"
        + "wwe divas\n"
        + "girl in bikini\n"
        + "r bikinibridge\n"
        + "microbikini\n"
        + "gravure idol\n"
        + "lana rhoades\n";
    SelfControlAccessibilityService.CompiledKeywordIndex idx =
        SelfControlAccessibilityService.CompiledKeywordIndex.compile(rules, true);

    // 1. Standalone single words in unrelated contexts do NOT cause false positives
    assertThat(idx.match("history of bikini atoll islands")).isNull();
    assertThat(idx.match("sephora.com/product/nude-lipstick-shades")).isNull();
    assertThat(idx.match("new machine learning models for vision")).isNull();
    assertThat(idx.match("visa card placeholder xxxx-xxxx-xxxx-1234")).isNull();
    assertThat(idx.match("driving on a twisty mountain road")).isNull();
    assertThat(idx.match("reading a twisty mystery novel")).isNull();

    // 2. All compound phrases (including shopping, apparel, styles, and media compounds) ARE blocked!
    assertThat(idx.match("buy women bikini on amazon")).isNotNull();
    assertThat(idx.match("bikini top size medium sale")).isNotNull();
    assertThat(idx.match("calvin klein lingerie collection black")).isNotNull();
    assertThat(idx.match("hot bikini photos")).isNotNull();
    assertThat(idx.match("micro bikini haul")).isNotNull();
    assertThat(idx.match("bikini try-on haul")).isNotNull();
    assertThat(idx.match("sheer lingerie try on")).isNotNull();
    assertThat(idx.match("scarlett nude pics download")).isNotNull();
    assertThat(idx.match("send nudes now")).isNotNull();
    assertThat(idx.match("wwe divas photos")).isNotNull();
    assertThat(idx.match("pretty girl in bikini at beach")).isNotNull();
    assertThat(idx.match("https://www.reddit.com/r/bikinibridge/")).isNotNull();
    assertThat(idx.match("instagram tag #microbikini")).isNotNull();
    assertThat(idx.match("japanese gravure idol photo")).isNotNull();

    // 2b. Exact performer match on web results (e.g. Bing result titles with "Lana Rhoades") ARE blocked!
    assertThat(idx.match("lana rhoades")).isNotNull();
    assertThat(idx.match("Lana Rhoades - Official Videos and Pictures")).isNotNull();
    assertThat(idx.match("https://www.bing.com/search?q=lana+rhoades")).isNotNull();

    // 3. Image Search Guard: searching Google/Bing/DDG Images for sensitive terms is blocked!
    assertThat(idx.match("https://www.google.com/search?q=bikini&udm=2")).isNotNull();
    assertThat(idx.match("https://www.google.com/search?q=lingerie&tbm=isch")).isNotNull();
    assertThat(idx.match("https://www.bing.com/images/search?q=models")).isNotNull();
    assertThat(idx.match("https://duckduckgo.com/?q=nude&iar=images")).isNotNull();
  }

  @Test
  public void customElementRule_multiFormatImporter_parsesXmlJsonAndPipeRules() {
    String xmlInput =
        "<node index=\"0\" text=\"Force stop &amp; exit\" resource-id=\"com.android.settings:id/button1\" "
            + "class=\"android.widget.Button\" package=\"com.android.settings\" checkable=\"false\" />\n"
            + "<node index=\"1\" text=\"\" content-desc=\"Wi-Fi Calling\" resource-id=\"android:id/switch_widget\" "
            + "class=\"android.widget.Switch\" package=\"com.android.settings\" checkable=\"true\" checked=\"true\" />";
    List<SelfControlManager.CustomElementRule> xmlRules =
        SelfControlManager.parseImportedCustomRules(xmlInput);
    assertThat(xmlRules).hasSize(2);
    assertThat(xmlRules.get(0).targetPackage).isEqualTo("com.android.settings");
    assertThat(xmlRules.get(0).viewId).isEqualTo("com.android.settings:id/button1");
    assertThat(xmlRules.get(0).textMatch).isEqualTo("force stop & exit");
    assertThat(xmlRules.get(0).action)
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD);
    assertThat(xmlRules.get(1).textMatch).isEqualTo("wi-fi calling");
    assertThat(xmlRules.get(1).action)
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_ON);

    String jsonInput =
        "[{\"packageName\":\"com.example.social\",\"viewIdResourceName\":\"com.example.social:id/del_btn\","
            + "\"contentDescription\":\"Delete Account\",\"action\":\"EJECT_ON_MATCH\"}]";
    List<SelfControlManager.CustomElementRule> jsonRules =
        SelfControlManager.parseImportedCustomRules(jsonInput);
    assertThat(jsonRules).hasSize(1);
    assertThat(jsonRules.get(0).targetPackage).isEqualTo("com.example.social");
    assertThat(jsonRules.get(0).viewId).isEqualTo("com.example.social:id/del_btn");
    assertThat(jsonRules.get(0).textMatch).isEqualTo("delete account");
    assertThat(jsonRules.get(0).action)
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH);

    String pipeInput = "com.android.settings | switch_widget | | USB debugging | PROACTIVE_SHIELD";
    List<SelfControlManager.CustomElementRule> pipeRules =
        SelfControlManager.parseImportedCustomRules(pipeInput);
    assertThat(pipeRules).hasSize(1);
    assertThat(pipeRules.get(0).rowContextText).isEqualTo("usb debugging");
    assertThat(pipeRules.get(0).viewId).isEqualTo("switch_widget");
  }

  @Test
  public void customElementRule_safetyAndTighteningGuards_workAsExpected() {
    SelfControlManager.CustomElementRule selfTarget =
        new SelfControlManager.CustomElementRule(
            "r1", "Bad Self Lock", "com.afwsamples.testdpc", "btn", "save", "", "", "PROACTIVE_SHIELD", true, 0L);
    assertThat(selfTarget.isSafeAndValid()).isFalse();

    SelfControlManager.CustomElementRule unsafeGlobalId =
        new SelfControlManager.CustomElementRule(
            "r2", "Unsafe Global Switch", "*", "android:id/switch_widget", "", "", "", "PROACTIVE_SHIELD", true, 0L);
    assertThat(unsafeGlobalId.isSafeAndValid()).isFalse();

    SelfControlManager.CustomElementRule unsafeSettingsSwitch =
        new SelfControlManager.CustomElementRule(
            "r2b",
            "Unsafe Generic Switch Without Row Anchor",
            "com.android.settings",
            "android:id/switch_widget",
            "",
            "",
            "advanced features",
            "PROACTIVE_SHIELD",
            true,
            0L);
    assertThat(unsafeSettingsSwitch.isSafeAndValid()).isFalse();
    assertThat(
            SelfControlManager.parseCustomElementRulesJson(
                "[{\"id\":\"bad\",\"targetPackage\":\"com.android.settings\","
                    + "\"viewId\":\"android:id/switch_widget\",\"textMatch\":\"\",\"rowContextText\":\"\"}]"))
        .isEmpty();

    SelfControlManager.CustomElementRule oneHandedRule =
        new SelfControlManager.CustomElementRule(
            "r_onehanded",
            "One-handed mode",
            "com.android.settings",
            "android:id/switch_widget",
            "",
            "One-handed mode",
            "",
            "PROACTIVE_SHIELD",
            true,
            0L);
    assertThat(oneHandedRule.isSafeAndValid()).isTrue();

    SelfControlManager.CustomElementRule superHdrRule =
        new SelfControlManager.CustomElementRule(
            "r_superhdr",
            "Super HDR",
            "com.android.settings",
            "android:id/switch_widget",
            "",
            "Super HDR",
            "",
            "PROACTIVE_SHIELD",
            true,
            0L);
    assertThat(superHdrRule.isSafeAndValid()).isTrue();

    SelfControlManager.CustomElementRule safeRule =
        new SelfControlManager.CustomElementRule(
            "r3", "USB Debug", "com.android.settings", "switch_widget", "", "usb debugging", "", "PROACTIVE_SHIELD", true, 0L);
    assertThat(safeRule.isSafeAndValid()).isTrue();

    SelfControlManager.CustomElementRule secondRule =
        new SelfControlManager.CustomElementRule(
            "r4", "Force Stop", "com.android.settings", "", "force stop", "", "", "EJECT_ON_MATCH", true, 0L);

    List<SelfControlManager.CustomElementRule> oldList = Collections.singletonList(safeRule);
    List<SelfControlManager.CustomElementRule> expandedList = new ArrayList<>();
    expandedList.add(safeRule);
    expandedList.add(secondRule);
    assertThat(SelfControlManager.isCustomElementRulesTightening(oldList, expandedList)).isTrue();
    assertThat(SelfControlManager.isCustomElementRulesTightening(expandedList, oldList)).isFalse();
  }

  @Test
  public void compiledKeywordIndex_imageSearchGuard_enforcesWordBoundariesAndExceptions() {
    SelfControlAccessibilityService.CompiledKeywordIndex plainIdx =
        SelfControlAccessibilityService.CompiledKeywordIndex.compile("example.com");
    // Without imageSearchGuard enabled, generic image search terms must NOT match custom indices
    assertThat(plainIdx.match("google.com/search?q=bikini+models&udm=2")).isNull();

    SelfControlAccessibilityService.CompiledKeywordIndex adultIdx =
        SelfControlAccessibilityService.CompiledKeywordIndex.compile("bikini model,hot bikini");
    adultIdx.setImageSearchGuard(true, Collections.singleton("swimwear"));

    // Whole words in decoded or %20-encoded image search URLs still trigger protection
    assertThat(adultIdx.match("google.com/search?q=bikini%20models&udm=2"))
        .isEqualTo("bikini (image search)");
    // Substrings inside unrelated compound words must NOT false-positive (e.g. "remodels" vs "models")
    assertThat(adultIdx.match("google.com/search?q=home+remodels&tbm=isch")).isNull();
    // Explicit user exceptions bypass the image search guard
    assertThat(adultIdx.match("bing.com/images/search?q=swimwear")).isNull();
  }

  @Test
  public void extractDomainHostFromUrlText_extractsDomainsAndIgnoresSearches() {
    assertThat(SelfControlManager.extractDomainHostFromUrlText("https://www.youtube.com/shorts/123"))
        .isEqualTo("youtube.com");
    assertThat(SelfControlManager.extractDomainHostFromUrlText("m.youtube.com/watch?v=abc"))
        .isEqualTo("m.youtube.com");
    assertThat(SelfControlManager.extractDomainHostFromUrlText("http://example.com:8080/page"))
        .isEqualTo("example.com");
    assertThat(
            SelfControlManager.extractDomainHostFromUrlText(
                "en.wikipedia.org/wiki/Main_Page. Connection is secure"))
        .isEqualTo("en.wikipedia.org");
    assertThat(
            SelfControlManager.extractDomainHostFromUrlText(
                "example.com, Connection is not secure"))
        .isEqualTo("example.com");
    assertThat(SelfControlManager.extractDomainHostFromUrlText("best phones Connection is secure"))
        .isEmpty();
    assertThat(SelfControlManager.extractDomainHostFromUrlText("Search or type URL")).isEmpty();
    assertThat(SelfControlManager.extractDomainHostFromUrlText("about:blank")).isEmpty();
    assertThat(SelfControlManager.extractDomainHostFromUrlText("chrome://settings")).isEmpty();
    assertThat(SelfControlManager.extractDomainHostFromUrlText("")).isEmpty();
  }

  @Test
  public void customElementRule_wholePageBlockModesStrictnessAndEphemeralDomIdDetection() {
    assertThat(SelfControlManager.normalizeElementAction("block_page"))
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB);
    assertThat(SelfControlManager.normalizeElementAction("hard_block_page"))
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_HOME);

    assertThat(
            SelfControlManager.isElementAutoPageBlockAction(
                SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB))
        .isTrue();
    assertThat(
            SelfControlManager.isElementAutoPageBlockAction(
                SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_HOME))
        .isTrue();
    assertThat(
            SelfControlManager.isElementAutoPageBlockAction(
                SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD))
        .isFalse();
    assertThat(
            SelfControlManager.isElementAutoPageBlockAction(
                SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH))
        .isFalse();

    assertThat(
            SelfControlManager.isElementActionAtLeastAsStrict(
                SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD,
                SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB))
        .isTrue();
    assertThat(
            SelfControlManager.isElementActionAtLeastAsStrict(
                SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB,
                SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_HOME))
        .isTrue();
    assertThat(
            SelfControlManager.isElementActionAtLeastAsStrict(
                SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_HOME,
                SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB))
        .isFalse();

    assertThat(
            SelfControlManager.formatElementActionSummary(
                SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_CLEAN_TAB))
        .contains("about:blank");
    assertThat(
            SelfControlManager.formatElementActionSummary(
                SelfControlManager.ELEMENT_ACTION_BLOCK_PAGE_HOME))
        .contains("Home");

    assertThat(SelfControlAccessibilityService.isLikelyEphemeralDomId("mwBg")).isTrue();
    assertThat(SelfControlAccessibilityService.isLikelyEphemeralDomId("mwCA")).isTrue();
    assertThat(SelfControlAccessibilityService.isLikelyEphemeralDomId("css-1abc2de")).isTrue();
    assertThat(SelfControlAccessibilityService.isLikelyEphemeralDomId("sc-bdVaJa")).isTrue();
    assertThat(SelfControlAccessibilityService.isLikelyEphemeralDomId("searchIcon")).isFalse();
    assertThat(SelfControlAccessibilityService.isLikelyEphemeralDomId("mw-content-text")).isFalse();
    assertThat(SelfControlAccessibilityService.isLikelyEphemeralDomId("com.android.chrome:id/url_bar"))
        .isFalse();
  }

  @Test
  public void customElementRule_unlimitedPreviewDoesNotWeakenPermanentRules() {
    SelfControlManager.CustomElementRule perm =
        new SelfControlManager.CustomElementRule(
            "perm1",
            "Force Stop",
            "com.android.settings",
            "",
            "force stop",
            "",
            "",
            "EJECT_ON_MATCH",
            true,
            0L);
    SelfControlManager.CustomElementRule unlimitedTest =
        new SelfControlManager.CustomElementRule(
            "test1",
            "Shorts Button",
            "com.microsoft.emmx",
            "",
            "shorts",
            "",
            "youtube.com",
            "PROACTIVE_SHIELD",
            true,
            SelfControlManager.ELEMENT_PREVIEW_UNLIMITED_MILLIS);

    assertThat(unlimitedTest.isPreviewRule()).isTrue();
    assertThat(unlimitedTest.isUnlimitedPreviewRule()).isTrue();
    assertThat(unlimitedTest.isEffectiveNow(System.currentTimeMillis())).isTrue();
    assertThat(perm.isPreviewRule()).isFalse();
    assertThat(perm.isUnlimitedPreviewRule()).isFalse();

    List<SelfControlManager.CustomElementRule> withTest = Arrays.asList(perm, unlimitedTest);
    List<SelfControlManager.CustomElementRule> onlyPerm = Collections.singletonList(perm);
    // Stopping/removing a test preview rule does not relax permanent protection
    assertThat(SelfControlManager.isCustomElementRulesTightening(withTest, onlyPerm)).isTrue();

    // Downgrading an active permanent rule into an unlimited test rule must NOT count as tightening
    SelfControlManager.CustomElementRule downgradedPerm =
        new SelfControlManager.CustomElementRule(
            perm.id,
            perm.name,
            perm.targetPackage,
            perm.viewId,
            perm.textMatch,
            perm.rowContextText,
            perm.screenText,
            perm.action,
            true,
            SelfControlManager.ELEMENT_PREVIEW_UNLIMITED_MILLIS);
    assertThat(
            SelfControlManager.isCustomElementRulesTightening(
                onlyPerm, Collections.singletonList(downgradedPerm)))
        .isFalse();
  }

  @Test
  public void customElementRule_shieldAndSwitchComboModesAndStrictness() {
    assertThat(SelfControlManager.normalizeElementAction("shield_on"))
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON);
    assertThat(SelfControlManager.normalizeElementAction("SHIELD_AND_REVERT_OFF"))
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_OFF);

    assertThat(
            SelfControlManager.isElementShieldAction(
                SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON))
        .isTrue();
    assertThat(
            SelfControlManager.isElementShieldAction(
                SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_OFF))
        .isTrue();
    assertThat(
            SelfControlManager.isElementShieldAction(
                SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_ON))
        .isFalse();

    assertThat(
            SelfControlManager.getElementDesiredSwitchState(
                SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON))
        .isEqualTo(Boolean.TRUE);
    assertThat(
            SelfControlManager.getElementDesiredSwitchState(
                SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_OFF))
        .isEqualTo(Boolean.FALSE);
    assertThat(
            SelfControlManager.getElementDesiredSwitchState(
                SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD))
        .isNull();

    // Upgrading Lock Switch ON -> Padlock Shield + Lock ON is tightening
    SelfControlManager.CustomElementRule switchOnlyOn =
        new SelfControlManager.CustomElementRule(
            "s1",
            "USB Debug",
            "com.android.settings",
            "",
            "",
            "usb debugging",
            "",
            SelfControlManager.ELEMENT_ACTION_REVERT_SWITCH_ON,
            true,
            0L);
    SelfControlManager.CustomElementRule comboOn =
        new SelfControlManager.CustomElementRule(
            "s1",
            "USB Debug",
            "com.android.settings",
            "",
            "",
            "usb debugging",
            "",
            SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON,
            true,
            0L);
    assertThat(
            SelfControlManager.isCustomElementRulesTightening(
                Collections.singletonList(switchOnlyOn), Collections.singletonList(comboOn)))
        .isTrue();
    // Downgrading combo -> single action must NOT count as tightening
    assertThat(
            SelfControlManager.isCustomElementRulesTightening(
                Collections.singletonList(comboOn), Collections.singletonList(switchOnlyOn)))
        .isFalse();
  }

  @Test
  public void customElementRule_legacyHideNormalizesAndEdgeExtensionSettingsJson() throws Exception {
    assertThat(SelfControlManager.normalizeElementAction("hide_overlay"))
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD);
    assertThat(SelfControlManager.normalizeElementAction("HIDE"))
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD);

    String json =
        SelfControlManager.buildEdgeExtensionSettingsJson(
            Arrays.asList(
                "odfafepnkmbhccpbejgmiehpchacaeak;https://edge.microsoft.com/extensionwebstorebase/v1/crx",
                "mbiehjpcjnckjbpegnahbjgeddpmeigj;https://edge.microsoft.com/extensionwebstorebase/v1/crx"));
    org.json.JSONObject parsed = new org.json.JSONObject(json);
    assertThat(parsed.has("odfafepnkmbhccpbejgmiehpchacaeak")).isTrue();
    assertThat(
            parsed
                .getJSONObject("odfafepnkmbhccpbejgmiehpchacaeak")
                .getString("installation_mode"))
        .isEqualTo("force_installed");
    assertThat(
            parsed
                .getJSONObject("mbiehjpcjnckjbpegnahbjgeddpmeigj")
                .getString("update_url"))
        .isEqualTo("https://edge.microsoft.com/extensionwebstorebase/v1/crx");
  }

  @Test
  public void customElementPresets_allValidUniqueAndUseComboSwitchLocks() {
    List<SelfControlManager.CustomElementRule> presets =
        SelfControlManager.getBuiltInCustomElementPresets();
    assertThat(presets.size()).isAtLeast(12);
    java.util.Set<String> ids = new java.util.HashSet<>();
    java.util.Set<String> sigs = new java.util.HashSet<>();
    SelfControlManager.CustomElementRule usbPreset = null;
    SelfControlManager.CustomElementRule autoTimePreset = null;
    for (SelfControlManager.CustomElementRule r : presets) {
      assertThat(r.isSafeAndValid()).isTrue();
      assertThat(r.id.startsWith("preset_youtube_")).isFalse();
      assertThat(ids.add(r.id)).isTrue();
      assertThat(sigs.add(r.getMatchSignature())).isTrue();
      if ("preset_usb_debugging_switch".equals(r.id)) {
        usbPreset = r;
      } else if ("preset_auto_time_switch".equals(r.id)) {
        autoTimePreset = r;
      }
    }
    assertThat(usbPreset).isNotNull();
    assertThat(usbPreset.action)
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_OFF);
    assertThat(usbPreset.viewId).isEmpty();
    assertThat(autoTimePreset).isNotNull();
    assertThat(autoTimePreset.action)
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_SHIELD_AND_REVERT_ON);
  }

  @Test
  public void browserSearchResultsUrlDetection_catchesBingAndGoogleQueries() {
    assertThat(
            SelfControlAccessibilityService.isSearchResultsUrlText(
                "https://www.bing.com/images/search?q=test&form=hdrsc2"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isSearchResultsUrlText(
                "https://www.google.com/search?q=something"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isSearchResultsUrlText(
                "https://m.facebook.com/search/top?q=cats"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isSearchResultsUrlText(
                "https://m.facebook.com/search/posts/?q=cats"))
        .isTrue();
    assertThat(SelfControlAccessibilityService.isSearchResultsUrlText("https://www.bing.com/"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isSearchResultsUrlText(
                "https://m.facebook.com/search"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isSearchResultsUrlText(
                "https://m.facebook.com/search/"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isSearchResultsUrlText(
                "https://m.facebook.com/search/?wtsid=rdr_123"))
        .isFalse();
    assertThat(SelfControlAccessibilityService.isSearchResultsUrlText("")).isFalse();
  }

  @Test
  public void dedicatedSearchEntryUrl_matchesEmptySearchPagesOnly() {
    assertThat(
            SelfControlAccessibilityService.isDedicatedSearchEntryUrl(
                "https://m.facebook.com/search"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isDedicatedSearchEntryUrl(
                "https://m.facebook.com/search/"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isDedicatedSearchEntryUrl(
                "https://m.facebook.com/search/?wtsid=rdr_123"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isDedicatedSearchEntryUrl(
                "https://m.facebook.com/search/top?q=cats"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isDedicatedSearchEntryUrl(
                "https://m.facebook.com/"))
        .isFalse();
  }

  @Test
  public void searchResultTabSet_avoidsFacebookHomeAndEdgeFeedFalsePositives() {
    assertThat(
            SelfControlAccessibilityService.isSearchResultTabSet(
                Arrays.asList("Home", "Friends", "Video", "Marketplace", "Groups")))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isSearchResultTabSet(
                Collections.singletonList("Reels, tab 2 of 6")))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isSearchResultTabSet(
                Arrays.asList("News", "Shopping")))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isSearchResultTabSet(
                Arrays.asList("All", "Posts", "People", "Photos", "Videos", "Groups")))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isSearchResultTabSet(
                Arrays.asList("All", "Images", "Videos", "News", "Shopping")))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isSearchResultTabSet(
                Arrays.asList("Shorts", "Videos", "Channels")))
        .isTrue();
  }

  @Test
  public void searchSuggestionLabelText_matchesLiveSearchPromptsWithoutOverblockingProse() {
    assertThat(
            SelfControlAccessibilityService.isSearchSuggestionLabelText("search for example"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isSearchSuggestionLabelText(
                "see results for example"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isSearchSuggestionLabelText(
                "search suggestion: example"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isSearchSuggestionLabelText(
                "how to search for jobs in a normal article"))
        .isFalse();
  }

  @Test
  public void settingsSearchScreen_neverDisablesAntiTamperOnSwitchOrDetailScreens() {
    assertThat(
            SelfControlAccessibilityService.isTrueSettingsSearchScreen(
                true, true, false, false, "search settings"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isTrueSettingsSearchScreen(
                false, true, false, false, ""))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isTrueSettingsSearchScreen(
                true, true, true, false, "search"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isTrueSettingsSearchScreen(
                true, true, false, true, "installed apps"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isTrueSettingsSearchScreen(
                true, true, false, false, "developer options"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isTrueSettingsSearchScreen(
                true, false, false, false, "coredpc"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isTrueSettingsSearchScreen(
                false, false, false, false, ""))
        .isFalse();
  }

  @Test
  public void sharedSuspensionReconciliation_retainsSuspensionUntilAllOwnersRelease() {
    Set<String> schedule = Collections.singleton("com.android.chrome");
    Set<String> quota = Collections.singleton("com.google.android.youtube");
    Set<String> panic = Collections.singleton("com.android.chrome");
    Set<String> empty = Collections.emptySet();

    assertThat(
            SelfControlManager.shouldPackageRemainSuspended(
                "com.android.chrome", false, false, schedule, quota, panic, empty, empty, empty))
        .isTrue();
    assertThat(
            SelfControlManager.getFirstSuspensionReason(
                "com.android.chrome", false, false, empty, quota, panic, empty, empty, empty))
        .isEqualTo("Panic Lock");
    assertThat(
            SelfControlManager.getFirstSuspensionReason(
                "com.google.android.youtube",
                false,
                false,
                empty,
                quota,
                empty,
                empty,
                empty,
                empty))
        .isEqualTo("Daily Quota");
    assertThat(
            SelfControlManager.shouldPackageRemainSuspended(
                "com.android.chrome", true, false, empty, empty, empty, empty, empty, empty))
        .isTrue();
    assertThat(
            SelfControlManager.shouldPackageRemainSuspended(
                "com.android.chrome", false, true, empty, empty, empty, empty, empty, empty))
        .isTrue();
    assertThat(
            SelfControlManager.shouldPackageRemainSuspended(
                "com.android.chrome", false, false, empty, empty, empty, empty, empty, empty))
        .isFalse();
  }

  @Test
  public void isSetTightening_rejectsSwappingOrRemovingExistingEntries() {
    Set<String> current = new java.util.HashSet<>(Arrays.asList("a", "b"));
    Set<String> added = new java.util.HashSet<>(Arrays.asList("a", "b", "c"));
    Set<String> swapped = new java.util.HashSet<>(Arrays.asList("a", "c"));
    Set<String> shrunk = Collections.singleton("a");

    assertThat(SelfControlManager.isSetTightening(current, added)).isTrue();
    assertThat(SelfControlManager.isSetTightening(current, new java.util.HashSet<>(current)))
        .isTrue();
    assertThat(SelfControlManager.isSetTightening(current, swapped)).isFalse();
    assertThat(SelfControlManager.isSetTightening(current, shrunk)).isFalse();
    assertThat(SelfControlManager.isSetTightening(Collections.emptySet(), Collections.singleton("x")))
        .isTrue();
  }

  @Test
  public void namedSchedule_validatesHoursAndSupportsAllDayWindow() {
    assertThat(SelfControlManager.NamedSchedule.parseHoursRange("09:00-17:30"))
        .isEqualTo(new int[] {540, 1050});
    assertThat(SelfControlManager.NamedSchedule.parseHoursRange("22:30–06:30"))
        .isEqualTo(new int[] {1350, 390});
    assertThat(SelfControlManager.NamedSchedule.parseHoursRange("00:00-00:00"))
        .isEqualTo(new int[] {0, 0});
    assertThat(SelfControlManager.NamedSchedule.parseHoursRange("25:00-06:00")).isNull();
    assertThat(SelfControlManager.NamedSchedule.parseHoursRange("09:99-17:00")).isNull();
    assertThat(SelfControlManager.NamedSchedule.parseHoursRange("invalid")).isNull();

    SelfControlManager.NamedSchedule allDay =
        new SelfControlManager.NamedSchedule(
            "id", "AllDay", 0, 0, 0x7F, Collections.singleton("com.android.chrome"), true);
    assertThat(allDay.isCurrentlyActiveNow()).isTrue();
  }

  @Test
  public void searchEngineCatalog_yahooScopedToSearchSubdomains() {
    SearchEngineCatalog.MajorEngine yahoo = null;
    for (SearchEngineCatalog.MajorEngine e : SearchEngineCatalog.MAJOR_ENGINES) {
      if ("yahoo".equals(e.id)) {
        yahoo = e;
        break;
      }
    }
    assertThat(yahoo).isNotNull();
    List<String> domains = Arrays.asList(yahoo.domains);
    assertThat(domains).contains("search.yahoo.com");
    assertThat(domains).doesNotContain("yahoo.com");
    assertThat(domains).doesNotContain("finance.yahoo.com");
  }

  @Test
  public void expandVerticalScrollBounds_clampsToViewportAndHonorsZeroPad() {
    assertThat(SelfControlAccessibilityService.expandVerticalScrollBounds(200, 260, 150, 900, 28))
        .isEqualTo(new int[] {172, 288});
    assertThat(SelfControlAccessibilityService.expandVerticalScrollBounds(160, 220, 150, 900, 28))
        .isEqualTo(new int[] {150, 248});
    assertThat(SelfControlAccessibilityService.expandVerticalScrollBounds(860, 895, 150, 900, 28))
        .isEqualTo(new int[] {832, 900});
    assertThat(SelfControlAccessibilityService.expandVerticalScrollBounds(200, 260, 150, 900, 0))
        .isEqualTo(new int[] {200, 260});
    assertThat(
            SelfControlAccessibilityService.expandVerticalScrollBounds(200, 260, 150, 900, 100, 20))
        .isEqualTo(new int[] {150, 280});
  }

  @Test
  public void detectScrollElementDirection_infersDirectionFromDeltasAndNodeMotion() {
    assertThat(SelfControlAccessibilityService.detectScrollElementDirection(40, -1, -1, -1, -1))
        .isEqualTo(-1);
    assertThat(SelfControlAccessibilityService.detectScrollElementDirection(-35, -1, -1, -1, -1))
        .isEqualTo(1);
    assertThat(SelfControlAccessibilityService.detectScrollElementDirection(0, 400, 250, -1, -1))
        .isEqualTo(-1);
    assertThat(SelfControlAccessibilityService.detectScrollElementDirection(0, 120, 250, -1, -1))
        .isEqualTo(1);
    assertThat(SelfControlAccessibilityService.detectScrollElementDirection(0, -1, -1, 300, 420))
        .isEqualTo(-1);
    assertThat(SelfControlAccessibilityService.detectScrollElementDirection(0, -1, -1, -1, -1))
        .isEqualTo(0);
  }

  @Test
  public void isAppsListOrOverviewToolbarTitle_matchesListScreensNotAppDetail() {
    assertThat(SelfControlAccessibilityService.isAppsListOrOverviewToolbarTitle("apps")).isTrue();
    assertThat(SelfControlAccessibilityService.isAppsListOrOverviewToolbarTitle("manage apps"))
        .isTrue();
    assertThat(SelfControlAccessibilityService.isAppsListOrOverviewToolbarTitle("special access"))
        .isTrue();
    assertThat(SelfControlAccessibilityService.isAppsListOrOverviewToolbarTitle("accessibility"))
        .isTrue();
    assertThat(SelfControlAccessibilityService.isAppsListOrOverviewToolbarTitle("coredpc"))
        .isFalse();
    assertThat(SelfControlAccessibilityService.isAppsListOrOverviewToolbarTitle("alarmy"))
        .isFalse();
    assertThat(SelfControlAccessibilityService.isAppsListOrOverviewToolbarTitle("")).isFalse();
    assertThat(SelfControlAccessibilityService.isAppsListOrOverviewToolbarTitle(null)).isFalse();
  }

  @Test
  public void computeBrowserCurtainViewport_clampsWebViewAndFallsBackSafely() {
    assertThat(
            SelfControlAccessibilityService.computeBrowserCurtainViewport(
                0, 210, 1080, 2260, true, 1080, 2400, 300, 140))
        .isEqualTo(new int[] {0, 210, 1080, 2260});
    assertThat(
            SelfControlAccessibilityService.computeBrowserCurtainViewport(
                -20, -10, 1200, 2500, true, 1080, 2400, 300, 140))
        .isEqualTo(new int[] {0, 0, 1080, 2400});
    assertThat(
            SelfControlAccessibilityService.computeBrowserCurtainViewport(
                0, 0, 0, 0, false, 1080, 2400, 300, 140))
        .isEqualTo(new int[] {0, 300, 1080, 2260});
  }

  @Test
  public void isScrollableContainerClassName_recognizesWebViewsAndLists() {
    assertThat(SelfControlAccessibilityService.isScrollableContainerClassName("android.webkit.WebView"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isScrollableContainerClassName(
                "org.chromium.content.browser.ContentView"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isScrollableContainerClassName(
                "androidx.recyclerview.widget.RecyclerView"))
        .isTrue();
    assertThat(SelfControlAccessibilityService.isScrollableContainerClassName("android.widget.Button"))
        .isFalse();
    assertThat(SelfControlAccessibilityService.isScrollableContainerClassName(null)).isFalse();
  }

  @Test
  public void computeBrowserCurtainExtendDelayMs_capsBurstAndIgnoresMicroTicks() {
    assertThat(
            SelfControlAccessibilityService.computeBrowserCurtainExtendDelayMs(
                false, 0, 0, 1000L, 1000L, 9, 140L, 260L))
        .isEqualTo(140L);
    assertThat(
            SelfControlAccessibilityService.computeBrowserCurtainExtendDelayMs(
                true, 2, 0, 1080L, 1000L, 9, 140L, 260L))
        .isEqualTo(140L);
    assertThat(
            SelfControlAccessibilityService.computeBrowserCurtainExtendDelayMs(
                true, 2, 0, 1180L, 1000L, 9, 140L, 260L))
        .isEqualTo(-1L);
    assertThat(
            SelfControlAccessibilityService.computeBrowserCurtainExtendDelayMs(
                true, 20, 0, 1200L, 1000L, 9, 140L, 260L))
        .isEqualTo(60L);
    assertThat(
            SelfControlAccessibilityService.computeBrowserCurtainExtendDelayMs(
                true, 20, 0, 1265L, 1000L, 9, 140L, 260L))
        .isEqualTo(-1L);
  }

  @Test
  public void isBrowserPageEligibleForScrollLock_scopesToMatchedPageNotEntireHost() {
    assertThat(
            SelfControlAccessibilityService.isBrowserPageEligibleForScrollLock(
                true, "com.android.chrome", "", "google.com", "", 5000L, 0L, 3000L))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isBrowserPageEligibleForScrollLock(
                false, "com.android.chrome", "com.android.chrome", "google.com", "google.com",
                5000L, 3500L, 3000L))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isBrowserPageEligibleForScrollLock(
                false, "com.android.chrome", "com.android.chrome", "google.com", "google.com",
                8000L, 3500L, 3000L))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isBrowserPageEligibleForScrollLock(
                false, "com.android.chrome", "com.android.chrome", "youtube.com", "google.com",
                5000L, 4500L, 3000L))
        .isFalse();
  }

  @Test
  public void computeProjectedSwipeGesture_clampsBoundsAndProjectsMomentum() {
    float[] proj =
        SelfControlAccessibilityService.computeProjectedSwipeGesture(
            500f, 1500f, 500f, 1300f, 100L, 500f, 1000f, 160L, 2f, 1078f, 2f, 2398f);
    assertThat(proj[0]).isEqualTo(500f);
    assertThat(proj[1]).isEqualTo(1500f);
    assertThat(proj[2]).isEqualTo(500f);
    assertThat(proj[3]).isLessThan(1000f);
    assertThat(proj[4]).isEqualTo(60f);
  }

  @Test
  public void computeScrollStepAndDynamicLead_scalesWithVelocitySafely() {
    assertThat(SelfControlAccessibilityService.computeScrollStepPx(45, 0, 100, 100)).isEqualTo(45);
    assertThat(SelfControlAccessibilityService.computeScrollStepPx(0, 0, 260, 200)).isEqualTo(60);
    assertThat(SelfControlAccessibilityService.computeScrollStepPx(0, 0, -1, -1)).isEqualTo(-1);

    assertThat(SelfControlAccessibilityService.computeDynamicScrollLeadDp(130, 12, 36, 220))
        .isEqualTo(130);
    assertThat(SelfControlAccessibilityService.computeDynamicScrollLeadDp(130, 156, 36, 220))
        .isEqualTo(160);
    assertThat(SelfControlAccessibilityService.computeDynamicScrollLeadDp(130, 900, 36, 220))
        .isEqualTo(220);
  }

  @Test
  public void loadingContentSyncPolicy_runsFullFastDiscoveryWhenNotActivelyScrolling() {
    assertThat(
            SelfControlAccessibilityService.shouldRunFullSyncOnContentUpdate(10_000L, 0L, 400L))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldRunFullSyncOnContentUpdate(
                10_500L, 10_000L, 400L))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldRunFullSyncOnContentUpdate(
                10_120L, 10_000L, 400L))
        .isFalse();

    assertThat(SelfControlAccessibilityService.computeShieldSyncMinIntervalMs(true, false))
        .isEqualTo(28L);
    assertThat(SelfControlAccessibilityService.computeShieldSyncDelayMs(true, false))
        .isEqualTo(30L);
    assertThat(SelfControlAccessibilityService.computeShieldSyncMinIntervalMs(false, false))
        .isEqualTo(140L);
  }

  @Test
  public void appInfoAndStorageClassification_distinguishesOverviewFromSubSettings() {
    assertThat(
            SelfControlAccessibilityService.isEffectiveAppOverviewScreen(
                "apps", "apps youtube coredpc", true))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isEffectiveAppOverviewScreen(
                "manage apps", "youtube open force stop uninstall", true))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isEffectiveAppOverviewScreen(
                "storage", "clear data clear cache total 120 mb", true))
        .isFalse();

    assertThat(
            SelfControlAccessibilityService.isAppInfoScreenContent(
                "com.android.settings.SubSettings",
                "app info",
                "youtube notifications permissions storage battery force stop",
                false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isAppStorageSubscreenContent(
                "storage", "storage app 45 mb data 12 mb cache 8 mb clear data clear cache", false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isAppBatterySubscreenContent(
                "youtube notifications permissions battery optimized storage", false, true))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isAppBatterySubscreenContent(
                "battery usage unrestricted optimized restricted", false, false))
        .isTrue();
  }

  @Test
  public void shouldShieldAppPageControl_shieldsStorageBatteryForceStopDisableAndClearButtons() {
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "storage", false, true, true, true))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "storage usage", false, true, false, false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "clear data", false, true, false, false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "clear\ncache", false, true, false, false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "force stop", false, true, false, false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "disable", false, true, false, false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "turn off", false, true, false, false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "autostart", false, true, false, false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "no restrictions", false, true, false, false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "battery", false, true, false, false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "notifications", false, true, true, true))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "uninstall", false, true, false, false))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "uninstall", false, false, true, false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "pause app activity if unused", false, false, false, true))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "force stop", false, true, true, true, true))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "disable", false, true, true, true, true))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "storage", false, true, false, true, true))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "battery", false, true, false, true, true))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "appear on top", false, false, false, true, true))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "change system settings", false, false, false, true, true))
        .isTrue();
  }

  @Test
  public void testScrolledDownSamsungAppInfo_remainsAppInfoAndNotSearch() {
    assertThat(
            SelfControlAccessibilityService.shouldClearProtectedAppInfoForToolbarTitle(""))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.shouldClearProtectedAppInfoForToolbarTitle(
                "app info"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.shouldClearProtectedAppInfoForToolbarTitle(
                "mobile data"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.shouldClearProtectedAppInfoForToolbarTitle(
                "apps"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldClearProtectedAppInfoForToolbarTitle(
                "settings"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isTrueSettingsSearchScreen(
                false, false, false, false, ""))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isAppInfoScreenContent(
                "com.android.settings.applications.InstalledAppDetails",
                "",
                "defaults set as default mobile data battery storage uninstall force stop",
                false))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldPreserveActiveAppInfoOnSystemPackage(
                "com.android.systemui", "com.afwsamples.testdpc"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldPreserveActiveAppInfoOnSystemPackage(
                "com.afwsamples.testdpc", "com.afwsamples.testdpc"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldPreserveActiveAppInfoOnSystemPackage(
                "com.sec.android.app.launcher", "com.afwsamples.testdpc"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldPreserveActiveAppInfoOnSystemPackage(
                "com.whatsapp", "com.afwsamples.testdpc"))
        .isFalse();
  }

  @Test
  public void testBulletproofElementShieldHelpers() {
    assertThat(SelfControlAccessibilityService.collapseWhitespaceLower("Turn  on\n\tIncognito "))
        .isEqualTo("turn on incognito");
    assertThat(SelfControlAccessibilityService.collapseWhitespaceLower("   Clear\ncache  "))
        .isEqualTo("clear cache");

    assertThat(
            SelfControlAccessibilityService.isTransientSystemOverlay(
                "com.android.systemui", "com.android.systemui.volume.VolumeDialogImpl"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isTransientSystemOverlay(
                "com.samsung.android.honeyboard", "android.inputmethodservice.SoftInputWindow"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isTransientSystemOverlay(
                "com.android.settings", "com.android.settings.applications.InstalledAppDetails"))
        .isFalse();

    assertThat(
            SelfControlAccessibilityService.shouldRestoreShieldSnapshot(
                "com.android.settings",
                "com.android.settings.applications.InstalledAppDetails",
                1500L,
                "com.android.settings",
                "com.android.settings.applications.InstalledAppDetails",
                true))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.shouldRestoreShieldSnapshot(
                "com.android.settings",
                "com.android.settings.applications.InstalledAppDetails",
                1500L,
                "com.android.settings",
                "com.android.settings.homepage.SettingsHomepageActivity",
                true))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.shouldRestoreShieldSnapshot(
                "com.google.android.youtube",
                "com.google.android.apps.youtube.app.watchwhile.WatchWhileActivity",
                20L * 60_000L,
                "com.google.android.youtube",
                "com.google.android.apps.youtube.app.watchwhile.WatchWhileActivity",
                false))
        .isFalse();

    assertThat(
            SelfControlAccessibilityService.isCompactShieldTargetSize(480, 120, 1080, 2400, 28))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isCompactShieldTargetSize(1060, 1200, 1080, 2400, 28))
        .isFalse();

    assertThat(
            SelfControlAccessibilityService.isTransientSystemOverlay(
                "com.sec.android.app.launcher",
                "com.samsung.app.honeyspace.edge.edgepanel.app.CocktailBarService"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isTransientSystemOverlay(
                "com.samsung.android.app.galaxyregistry", "android.widget.FrameLayout"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isAppBatterySubscreenContent(
                "battery alarmy unrestricted optimised restricted uninstall force stop",
                false,
                true))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isAppBatterySubscreenContent(
                "permissions mobile data battery storage unrestricted optimised force stop",
                false,
                true))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "optimised", false, true, false, false))
        .isTrue();
  }

  @Test
  public void blockPageMandatoryDelayAndOrangeTrapBoxEscalation() {
    // Standard escalation with default 3s base: 3s -> 6s -> 9s -> 18s (capped at 6x / 120s)
    assertThat(SelfControlAccessibilityService.computeBlockPageLockoutDelayMs(3, 1, false))
        .isEqualTo(3000L);
    assertThat(SelfControlAccessibilityService.computeBlockPageLockoutDelayMs(3, 2, false))
        .isEqualTo(6000L);
    assertThat(SelfControlAccessibilityService.computeBlockPageLockoutDelayMs(3, 3, false))
        .isEqualTo(9000L);
    assertThat(SelfControlAccessibilityService.computeBlockPageLockoutDelayMs(3, 8, false))
        .isEqualTo(18000L);
    assertThat(SelfControlAccessibilityService.computeBlockPageLockoutDelayMs(120, 4, false))
        .isEqualTo(120_000L);

    // Orange Trap Box penalty: 2x base (min 5s) and escalates faster up to 180s cap
    assertThat(SelfControlAccessibilityService.computeBlockPageLockoutDelayMs(1, 1, true))
        .isEqualTo(5000L);
    assertThat(SelfControlAccessibilityService.computeBlockPageLockoutDelayMs(3, 1, true))
        .isEqualTo(6000L);
    assertThat(SelfControlAccessibilityService.computeBlockPageLockoutDelayMs(3, 2, true))
        .isEqualTo(12000L);
    assertThat(SelfControlAccessibilityService.computeBlockPageLockoutDelayMs(10, 3, true))
        .isEqualTo(60000L);
    assertThat(SelfControlAccessibilityService.computeBlockPageLockoutDelayMs(60, 4, true))
        .isEqualTo(180_000L);

    // Custom delay clamping and tightening direction checks
    assertThat(SelfControlManager.clampBlockPageBaseDelaySeconds(0)).isEqualTo(1);
    assertThat(SelfControlManager.clampBlockPageBaseDelaySeconds(999)).isEqualTo(120);
    assertThat(SelfControlManager.isBlockPageDelayTightening(3, 10)).isTrue();
    assertThat(SelfControlManager.isBlockPageDelayTightening(10, 3)).isFalse();

    // Orange Trap Box copy & strictness hierarchy
    assertThat(
            SelfControlManager.formatElementActionLabel(
                SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH))
        .contains("Orange Trap Box (Recommended");
    assertThat(
            SelfControlManager.formatElementActionSummary(
                SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH))
        .contains("escalating wait penalty");
    assertThat(
            SelfControlManager.isElementActionAtLeastAsStrict(
                SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD,
                SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH))
        .isTrue();
    assertThat(
            SelfControlManager.isElementActionAtLeastAsStrict(
                SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH,
                SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD))
        .isFalse();
  }

  @Test
  public void extensionListSetDiffPreventsLengthPaddingBypass() {
    String original = "cjpalhdlnbpafiamejdnhcphjbkeiagm;https://edge.microsoft.com/update\nexttwo;https://u";
    // Same length or longer replacement that drops original IDs must still count as loosening
    String paddedBypass = "fakeext1234567890123456789012345678901234567890;https://example.com/extremely_long_padding_url";
    assertThat(paddedBypass.length()).isGreaterThan(original.length());
    assertThat(SelfControlManager.areExtensionListsLoosened(original, paddedBypass)).isTrue();

    // Pure addition (tightening) or reordering is NOT loosening
    String reorderedAndAdded =
        "  EXTTWO;https://u \n"
            + "cjpalhdlnbpafiamejdnhcphjbkeiagm;https://edge.microsoft.com/update\n"
            + "newext;https://u2";
    assertThat(SelfControlManager.areExtensionListsLoosened(original, reorderedAndAdded)).isFalse();
    assertThat(SelfControlManager.areExtensionListsLoosened("", "newext;https://u2")).isFalse();
    assertThat(SelfControlManager.areExtensionListsLoosened(original, "")).isTrue();
  }

  @Test
  public void baselineActionMappingsAndStatsHelpers() {
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_BUILTIN_DOMAINS_AS_KEYWORDS, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_ADULT_PACK);
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_URL_BLOCKLIST_AS_KEYWORDS, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_URL_BLOCKLIST);

    assertThat(SelfControlManager.classifyBlockEventCategory("Custom Element Orange Trap"))
        .isEqualTo(SelfControlManager.STAT_CATEGORY_ELEMENT);
    assertThat(SelfControlManager.classifyBlockEventCategory("Blocked Keyword in WebView"))
        .isEqualTo(SelfControlManager.STAT_CATEGORY_KEYWORD);
    assertThat(SelfControlManager.classifyBlockEventCategory("Built-in Keyword Shield triggered"))
        .isEqualTo(SelfControlManager.STAT_CATEGORY_KEYWORD);
    assertThat(SelfControlManager.classifyBlockEventCategory("Built-in Domain Shield triggered"))
        .isEqualTo(SelfControlManager.STAT_CATEGORY_URL);
    assertThat(SelfControlManager.classifyBlockEventCategory("Built-in Keyword/Domain Shield triggered"))
        .isEqualTo(SelfControlManager.STAT_CATEGORY_URL);
    assertThat(SelfControlManager.classifyBlockEventCategory("Custom URL Blocklist"))
        .isEqualTo(SelfControlManager.STAT_CATEGORY_URL);
    assertThat(SelfControlManager.classifyBlockEventCategory("YouTube Shorts restricted"))
        .isEqualTo(SelfControlManager.STAT_CATEGORY_KEYWORD);
    assertThat(SelfControlManager.classifyBlockEventCategory("App daily quota reached"))
        .isEqualTo(SelfControlManager.STAT_CATEGORY_APP);

    long dayMs = 24L * 60L * 60L * 1000L;
    assertThat(SelfControlManager.computeElapsedDays(0L, 1000L)).isEqualTo(0);
    assertThat(SelfControlManager.computeElapsedDays(10_000L, 10_000L + dayMs - 1)).isEqualTo(0);
    assertThat(SelfControlManager.computeElapsedDays(10_000L, 10_000L + 3 * dayMs)).isEqualTo(3);

    assertThat(
            SelfControlManager.hasAnyActivePolicyFlags(
                false, false, false, false, false, false, false))
        .isFalse();
    assertThat(
            SelfControlManager.hasAnyActivePolicyFlags(
                false, false, false, false, true, false, false))
        .isTrue();

    SelfControlManager.BlockedEvent urlEv =
        new SelfControlManager.BlockedEvent(
            1000L, "com.android.chrome", "Blocked Domain (Pack)", "https://Example.com/path/abc");
    SelfControlManager.ExceptionCandidate urlCand =
        SelfControlManager.extractExceptionCandidateFromBlockedEvent(urlEv);
    assertThat(urlCand).isNotNull();
    assertThat(urlCand.actionType)
        .isEqualTo(SelfControlManager.ExceptionCandidate.ACTION_WHITELIST_TERM);
    assertThat(urlCand.value).isEqualTo("example.com");

    SelfControlManager.BlockedEvent appEv =
        new SelfControlManager.BlockedEvent(
            1000L, "com.example.reader", "In-app browser restricted", "");
    SelfControlManager.ExceptionCandidate appCand =
        SelfControlManager.extractExceptionCandidateFromBlockedEvent(appEv);
    assertThat(appCand).isNotNull();
    assertThat(appCand.actionType)
        .isEqualTo(SelfControlManager.ExceptionCandidate.ACTION_EXEMPT_APP);
    assertThat(appCand.value).isEqualTo("com.example.reader");
  }

  @Test
  public void deviceOwnerOnlyRestrictionsAndAuthorityConstantsTest() {
    String[] doOnlyKeys = {
      android.os.UserManager.DISALLOW_SAFE_BOOT,
      android.os.UserManager.DISALLOW_FACTORY_RESET,
      android.os.UserManager.DISALLOW_CONFIG_DATE_TIME,
      android.os.UserManager.DISALLOW_ADD_USER,
      android.os.UserManager.DISALLOW_USER_SWITCH,
      "no_add_managed_profile",
      "no_add_private_profile",
      android.os.UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY,
      "disallow_config_private_dns",
      android.os.UserManager.DISALLOW_NETWORK_RESET,
      android.os.UserManager.DISALLOW_CONFIG_TETHERING
    };
    for (String key : doOnlyKeys) {
      assertThat(SelfControlManager.isDeviceOwnerOnlyRestriction(key)).isTrue();
    }

    String[] nonDoOnlyKeys = {
      android.os.UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
      "disallow_config_default_apps",
      android.os.UserManager.DISALLOW_APPS_CONTROL,
      "",
      null
    };
    for (String key : nonDoOnlyKeys) {
      assertThat(SelfControlManager.isDeviceOwnerOnlyRestriction(key)).isFalse();
    }

    assertThat(SelfControlManager.AUTHORITY_NONE).isEqualTo(0);
    assertThat(SelfControlManager.AUTHORITY_ADMIN_ONLY).isEqualTo(1);
    assertThat(SelfControlManager.AUTHORITY_WORK_PROFILE_PO).isEqualTo(2);
    assertThat(SelfControlManager.AUTHORITY_PERSONAL_PO).isEqualTo(3);
    assertThat(SelfControlManager.AUTHORITY_DEVICE_OWNER).isEqualTo(4);

    assertThat(SelfControlManager.ACTION_TYPE_SET_A11Y_SAFE_MODE_GUARD)
        .isEqualTo("set_a11y_safe_mode_guard");
    assertThat(SelfControlManager.ACTION_TYPE_SET_A11Y_FACTORY_RESET_GUARD)
        .isEqualTo("set_a11y_factory_reset_guard");
  }

  @Test
  public void shouldIndexUrlStemAsKeyword_filtersShortAndGenericWebStems() {
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword(null)).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("   ")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("box")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("red")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("hub")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("news")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("about")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("search")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("video")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("index")).isFalse();

    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("reddit")).isTrue();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("onlyfans")).isTrue();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("pornhub")).isTrue();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("  Twitter  ")).isTrue();

    // Generic university/portal/doc subdomain stems should stay URL-exact rather than screen keywords
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("library")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("portal")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("forum")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("campus")).isFalse();
    assertThat(SelfControlManager.shouldIndexUrlStemAsKeyword("student")).isFalse();
  }

  @Test
  public void compiledKeywordIndex_publicSuffixAndSubstrings_avoidFalsePositivesWhileBlockingRealTargets() {
    SelfControlAccessibilityService.CompiledKeywordIndex idx =
        SelfControlAccessibilityService.CompiledKeywordIndex.compile("porn,xvideo.com", true);
    Set<String> roots = new HashSet<>(Arrays.asList("badsite.edu.pl", "edu.cn", "com.pl", "pornhub.com"));
    Set<String> subs = new HashSet<>(Arrays.asList("badproxy.herokuapp.com"));
    List<String> substrings = Arrays.asList("xvideo", "pornhub");
    idx.addDomainPack(roots, subs, substrings);

    // Academic, shared public-suffix, and open-source codec domains must NOT false-positive
    assertThat(idx.match("https://www.ualberta.ca/index.html")).isNull();
    assertThat(idx.match("https://cs.pku.edu.cn/courses")).isNull();
    assertThat(idx.match("https://www.pw.edu.pl/admissions")).isNull();
    assertThat(idx.match("https://www.example.com.pl/pricing")).isNull();
    assertThat(idx.match("https://www.xvid.org/downloads/")).isNull();
    assertThat(idx.match("https://safeapp.herokuapp.com/")).isNull();

    // Real blocked multi-part ccTLD roots, exact proxy subdomains, and xvideo* hosts DO block
    assertThat(idx.match("https://sub.badsite.edu.pl/login")).isEqualTo("badsite.edu.pl");
    assertThat(idx.match("https://badproxy.herokuapp.com/")).isEqualTo("badproxy.herokuapp.com");
    assertThat(idx.match("https://m.xvideos.com/video123")).isEqualTo("xvideo");
    assertThat(idx.match("https://www.pornhub.com/")).isEqualTo("pornhub.com");
  }

  @Test
  public void efrpIsValidAccountId_requiresExact21AsciiDigits() {
    assertThat(
            com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment.isValidAccountId(
                "123456789012345678901"))
        .isTrue();
    assertThat(
            com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment.isValidAccountId(
                "000000000000000000000"))
        .isTrue();

    assertThat(
            com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment.isValidAccountId(
                null))
        .isFalse();
    assertThat(
            com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment.isValidAccountId(
                ""))
        .isFalse();
    assertThat(
            com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment.isValidAccountId(
                "12345678901234567890"))
        .isFalse();
    assertThat(
            com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment.isValidAccountId(
                "1234567890123456789012"))
        .isFalse();
    assertThat(
            com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment.isValidAccountId(
                "12345678901234567890a"))
        .isFalse();
    assertThat(
            com.afwsamples.testdpc.policy.FactoryResetProtectionPolicyFragment.isValidAccountId(
                "1234567890 2345678901"))
        .isFalse();
  }

  @Test
  public void builtInPresets_forceStopAndUninstall_defaultToOrangeTrapBox() {
    List<SelfControlManager.CustomElementRule> presets =
        SelfControlManager.getBuiltInCustomElementPresets();
    int forceStopCount = 0;
    int uninstallCount = 0;
    for (SelfControlManager.CustomElementRule rule : presets) {
      if (rule.id != null && rule.id.startsWith("preset_force_stop_btn")) {
        forceStopCount++;
        assertThat(rule.action).isEqualTo(SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH);
      } else if (rule.id != null && rule.id.startsWith("preset_uninstall_btn")) {
        uninstallCount++;
        assertThat(rule.action).isEqualTo(SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH);
      }
    }
    assertThat(forceStopCount).isGreaterThan(0);
    assertThat(uninstallCount).isGreaterThan(0);
  }

  @Test
  public void protectedGuardBoxAction_defaultsToOrangeTrapBox_andSupportsRedShieldOverride() {
    InMemorySharedPreferences prefs = new InMemorySharedPreferences();
    assertThat(SelfControlManager.getProtectedGuardBoxAction(prefs))
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH);

    SelfControlManager.setProtectedGuardBoxActionInPrefs(
        prefs, SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD);
    assertThat(SelfControlManager.getProtectedGuardBoxAction(prefs))
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_PROACTIVE_SHIELD);

    SelfControlManager.setProtectedGuardBoxActionInPrefs(prefs, "UNKNOWN_VALUE");
    assertThat(SelfControlManager.getProtectedGuardBoxAction(prefs))
        .isEqualTo(SelfControlManager.ELEMENT_ACTION_EJECT_ON_MATCH);
  }

  @Test
  public void accessibilitySettingsLock_keepsInstalledAppsSubmenuOpen_andMigratesLegacyFlag() {
    InMemorySharedPreferences prefs = new InMemorySharedPreferences();
    // Simulate legacy install that silently had Installed Apps lock stored without v2 migration.
    prefs.edit().putBoolean("lock_accessibility_installed_apps", true).apply();

    assertThat(SelfControlManager.isLockAccessibilityInstalledAppsEnabled(prefs)).isFalse();
    SelfControlManager.applyLockAccessibilityInSettingsPrefs(prefs, true);
    assertThat(prefs.getBoolean("lock_accessibility_in_settings", false)).isTrue();
    assertThat(SelfControlManager.isLockAccessibilityInstalledAppsEnabled(prefs)).isFalse();

    // Explicit opt-in after migration must persist as true.
    prefs.edit().putBoolean("lock_accessibility_installed_apps", true).apply();
    assertThat(SelfControlManager.isLockAccessibilityInstalledAppsEnabled(prefs)).isTrue();
  }

  @Test
  public void resolveEffectiveAppTier_honorsPerAppOverridesUnderBothSmartAndStrictModes() {
    Set<String> exempt = Collections.singleton("com.safe.notes");
    Set<String> customWeb = Collections.singleton("com.work.slack");
    Set<String> customFull = Collections.singleton("com.risky.app");
    Set<String> ugc = Collections.singleton("com.social.feed");

    // Smart Mode
    assertThat(
            SelfControlManager.resolveEffectiveAppTier(
                "com.safe.notes",
                SelfControlManager.APP_SHIELD_MODE_SMART,
                exempt,
                customWeb,
                customFull,
                true,
                ugc,
                false,
                false,
                SelfControlManager.APP_TIER_WEB_ONLY))
        .isEqualTo(SelfControlManager.APP_TIER_EXEMPT);
    assertThat(
            SelfControlManager.resolveEffectiveAppTier(
                "com.work.slack",
                SelfControlManager.APP_SHIELD_MODE_SMART,
                exempt,
                customWeb,
                customFull,
                true,
                ugc,
                false,
                false,
                SelfControlManager.APP_TIER_FULL_SCAN))
        .isEqualTo(SelfControlManager.APP_TIER_WEB_ONLY);
    assertThat(
            SelfControlManager.resolveEffectiveAppTier(
                "com.risky.app",
                SelfControlManager.APP_SHIELD_MODE_SMART,
                exempt,
                customWeb,
                customFull,
                true,
                Collections.emptySet(),
                false,
                false,
                SelfControlManager.APP_TIER_WEB_ONLY))
        .isEqualTo(SelfControlManager.APP_TIER_FULL_SCAN);

    // Strict Mode must ALSO honor Trusted Exempt and explicit Links-Only overrides
    assertThat(
            SelfControlManager.resolveEffectiveAppTier(
                "com.safe.notes",
                SelfControlManager.APP_SHIELD_MODE_STRICT,
                exempt,
                customWeb,
                customFull,
                true,
                ugc,
                false,
                false,
                SelfControlManager.APP_TIER_WEB_ONLY))
        .isEqualTo(SelfControlManager.APP_TIER_EXEMPT);
    assertThat(
            SelfControlManager.resolveEffectiveAppTier(
                "com.work.slack",
                SelfControlManager.APP_SHIELD_MODE_STRICT,
                exempt,
                customWeb,
                customFull,
                true,
                ugc,
                false,
                false,
                SelfControlManager.APP_TIER_WEB_ONLY))
        .isEqualTo(SelfControlManager.APP_TIER_WEB_ONLY);
    assertThat(
            SelfControlManager.resolveEffectiveAppTier(
                "com.unlisted.app",
                SelfControlManager.APP_SHIELD_MODE_STRICT,
                exempt,
                customWeb,
                customFull,
                true,
                Collections.emptySet(),
                false,
                false,
                SelfControlManager.APP_TIER_WEB_ONLY))
        .isEqualTo(SelfControlManager.APP_TIER_FULL_SCAN);
  }

  @Test
  public void applyExclusiveBrowserModePrefs_autoEnablesLockDefaultBrowser() {
    InMemorySharedPreferences prefs = new InMemorySharedPreferences();
    SelfControlManager.applyExclusiveBrowserModePrefs(prefs, true);

    assertThat(prefs.getBoolean("exclusive_browser_mode", false)).isTrue();
    assertThat(prefs.getBoolean("lock_default_browser", false)).isTrue();

    // Disabling Exclusive Mode does not crash and toggles the exclusive flag off.
    SelfControlManager.applyExclusiveBrowserModePrefs(prefs, false);
    assertThat(prefs.getBoolean("exclusive_browser_mode", false)).isFalse();

    // Legacy prefs where exclusive_browser_mode=true but lock_default_browser wasn't persisted
    // must still resolve Lock Default Browser as enabled so summary and reconciler stay aligned.
    InMemorySharedPreferences legacyExclusive = new InMemorySharedPreferences();
    legacyExclusive.edit().putBoolean("exclusive_browser_mode", true).apply();
    assertThat(SelfControlManager.isLockDefaultBrowserEnabled(legacyExclusive)).isTrue();
  }

  @Test
  public void computeUrlBlocklistQuotaInfo_computesTotalUsedAndPrioritySlotsLeft() {
    SelfControlManager.UrlBlocklistQuotaInfo quota =
        SelfControlManager.computeUrlBlocklistQuotaInfo(25, 10, 915);
    assertThat(quota.customCount).isEqualTo(25);
    assertThat(quota.systemReservedCount).isEqualTo(10);
    assertThat(quota.adultPackCount).isEqualTo(915);
    assertThat(quota.totalUsed).isEqualTo(950);
    assertThat(quota.maxLimit).isEqualTo(SelfControlManager.CHROMIUM_URL_BLOCKLIST_MAX);
    assertThat(quota.customPrioritySlotsLeft).isEqualTo(950 - 25 - 10);

    SelfControlManager.UrlBlocklistQuotaInfo fullCustom =
        SelfControlManager.computeUrlBlocklistQuotaInfo(980, 30, 50);
    assertThat(fullCustom.totalUsed).isEqualTo(SelfControlManager.CHROMIUM_URL_BLOCKLIST_MAX);
    assertThat(fullCustom.customPrioritySlotsLeft).isEqualTo(0);
  }

  @Test
  public void selfInitiatedPackageChange_preventsUnhideReinstallLoop() {
    String pkg = "com.example.test.browser";
    assertThat(SelfControlManager.isSelfInitiatedPackageChangeRecent(pkg)).isFalse();
    SelfControlManager.markSelfInitiatedPackageChange(pkg);
    assertThat(SelfControlManager.isSelfInitiatedPackageChangeRecent(pkg)).isTrue();
    assertThat(SelfControlManager.isSelfInitiatedPackageChangeRecent("com.other.pkg")).isFalse();
    assertThat(SelfControlManager.isSelfInitiatedPackageChangeRecent(null)).isFalse();
  }

  @Test
  public void gitLabRepoNormalization_resolvesEndpointsAndEnforcesHttps() {
    assertThat(GitHubUpdateManager.DEFAULT_REPO_SLUG).isEqualTo("blockerlab/coredpc");
    assertThat(GitHubUpdateManager.normalizeRepoSlug("")).isEqualTo("blockerlab/coredpc");
    assertThat(GitHubUpdateManager.normalizeRepoSlug("blockerlab/coredpc.git"))
        .isEqualTo("blockerlab/coredpc");
    assertThat(GitHubUpdateManager.normalizeRepoSlug("blockerguy/coredpc.git"))
        .isEqualTo("blockerlab/coredpc");

    GitHubUpdateManager.RepoEndpoint gl =
        GitHubUpdateManager.resolveRepoEndpoint("http://gitlab.com/blockerlab/coredpc/-/releases");
    assertThat(gl.isGitHub).isFalse();
    assertThat(gl.slug).isEqualTo("blockerlab/coredpc");
    assertThat(gl.apiUrl)
        .isEqualTo("https://gitlab.com/api/v4/projects/blockerlab%2Fcoredpc/releases?per_page=5");
    assertThat(gl.webBaseUrl).isEqualTo("https://gitlab.com/blockerlab/coredpc");

    GitHubUpdateManager.RepoEndpoint legacyGl =
        GitHubUpdateManager.resolveRepoEndpoint("http://gitlab.com/blockerguy/coredpc/-/releases");
    assertThat(legacyGl.slug).isEqualTo("blockerlab/coredpc");

    GitHubUpdateManager.RepoEndpoint gh =
        GitHubUpdateManager.resolveRepoEndpoint("https://github.com/example-org/custom-dpc");
    assertThat(gh.isGitHub).isTrue();
    assertThat(gh.slug).isEqualTo("example-org/custom-dpc");
    assertThat(gh.apiUrl).isEqualTo("https://api.github.com/repos/example-org/custom-dpc/releases/latest");
  }

  @Test
  public void gitLabReleaseParser_rejectsInsecureHttpApkUrls() throws Exception {
    String insecureJson =
        "[{\"tag_name\":\"v9.0.19\",\"name\":\"Release 9.0.19\","
            + "\"assets\":{\"links\":[{\"name\":\"TestDPC-Policy-Release.apk\","
            + "\"direct_asset_url\":\"http://gitlab.com/blockerlab/coredpc/-/releases/v9.0.19/downloads/TestDPC-Policy-Release.apk\"}]}}]";
    boolean threw = false;
    try {
      GitHubUpdateManager.parseReleaseJson(
          insecureJson, "https://gitlab.com/blockerlab/coredpc", "9.0.18");
    } catch (java.io.IOException expected) {
      threw = true;
    }
    assertThat(threw).isTrue();
  }

  @Test
  public void gitLabReleaseParser_supportsAssetLinksAndMarkdownUploads() throws Exception {
    String gitlabJson =
        "[{\"tag_name\":\"v9.0.18\",\"name\":\"CoreDPC v9.0.18\",\"description\":\"Changelog line\","
            + "\"assets\":{\"links\":[{\"name\":\"TestDPC-Policy-Release.apk\","
            + "\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.0.18/downloads/TestDPC-Policy-Release.apk\"}]}}]";
    GitHubUpdateManager.ReleaseInfo rel =
        GitHubUpdateManager.parseReleaseJson(
            gitlabJson, "https://gitlab.com/blockerlab/coredpc", "9.0.17");
    assertThat(rel.tagName).isEqualTo("v9.0.18");
    assertThat(rel.changelog).isEqualTo("Changelog line");
    assertThat(rel.isNewer).isTrue();
    assertThat(rel.downloadUrl)
        .isEqualTo(
            "https://gitlab.com/blockerlab/coredpc/-/releases/v9.0.18/downloads/TestDPC-Policy-Release.apk");

    String markdownUploadJson =
        "[{\"tag_name\":\"v9.0.19\",\"name\":\"Release 9.0.19\","
            + "\"description\":\"Download: [APK](/uploads/abc123def/TestDPC-Policy-Release.apk)\"}]";
    GitHubUpdateManager.ReleaseInfo mdRel =
        GitHubUpdateManager.parseReleaseJson(
            markdownUploadJson, "https://gitlab.com/blockerlab/coredpc", "9.0.18");
    assertThat(mdRel.isNewer).isTrue();
    assertThat(mdRel.downloadUrl)
        .isEqualTo("https://gitlab.com/blockerlab/coredpc/uploads/abc123def/TestDPC-Policy-Release.apk");
  }

  @Test
  public void expandBlockedSettingsAliases_coversNewGuardsWithoutBroadPasswordsMatch() {
    String expanded =
        SelfControlAccessibilityService.expandBlockedSettingsAliases(
            "Device admin apps, Install unknown apps, Special app access, Passwords & accounts, Secure folder, Language & keyboard");
    SelfControlAccessibilityService.CompiledKeywordIndex idx =
        SelfControlAccessibilityService.CompiledKeywordIndex.compile(expanded);
    assertThat(idx.match("device administrators")).isNotNull();
    assertThat(idx.match("install unknown apps")).isNotNull();
    assertThat(idx.match("special app access")).isNotNull();
    assertThat(idx.match("private space")).isNotNull();
    assertThat(idx.match("on-screen keyboard")).isNotNull();
    assertThat(idx.match("passwords & accounts")).isNotNull();
    assertThat(idx.match("passwords & passkeys")).isNotNull();
    // Ensure comma-free alias expansion never extracts bare "passwords"
    assertThat(idx.match("saved passwords")).isNull();
  }

  @Test
  public void shouldAutoEnableLockAccessibilityInSettings_preservesExplicitOptOutAcrossUpdates() {
    InMemorySharedPreferences prefs = new InMemorySharedPreferences();
    // Unset preference auto-enables on first service connect when no pending change exists
    assertThat(SelfControlManager.shouldAutoEnableLockAccessibilityInSettings(prefs, false))
        .isTrue();
    // Pending change still suppresses auto-enable
    assertThat(SelfControlManager.shouldAutoEnableLockAccessibilityInSettings(prefs, true))
        .isFalse();
    // Explicit user opt-out (false persisted after cooldown) must survive updates/reconnects
    prefs.edit().putBoolean("lock_accessibility_in_settings", false).apply();
    assertThat(SelfControlManager.shouldAutoEnableLockAccessibilityInSettings(prefs, false))
        .isFalse();
    // Explicit true also does not need re-enabling
    prefs.edit().putBoolean("lock_accessibility_in_settings", true).apply();
    assertThat(SelfControlManager.shouldAutoEnableLockAccessibilityInSettings(prefs, false))
        .isFalse();
  }

  @Test
  public void filterBlockedUrlsByExceptions_alignsBrowserBlocklistWithWhitelist() {
    java.util.List<String> custom =
        java.util.Arrays.asList(
            "https://reddit.com/r/android",
            "*.example.com/*",
            "youtube.com",
            "sub.badsite.org",
            "bad.org/badpath");
    java.util.Set<String> exceptions =
        new java.util.HashSet<>(
            java.util.Arrays.asList("reddit.com", "example.com", "bad.org/badpath"));
    java.util.List<String> filtered =
        SelfControlManager.filterBlockedUrlsByExceptions(custom, exceptions);
    assertThat(filtered).containsExactly("youtube.com", "sub.badsite.org").inOrder();
  }

  @Test
  public void urlAllowlist_matchesDomainSubpageExactAndWildcardPrecedence() {
    // Domain & subdomain + path boundary checks
    assertThat(SelfControlManager.matchesUrlPattern("https://en.wikipedia.org/wiki/Java", "wikipedia.org"))
        .isTrue();
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "https://m.reddit.com/r/learnprogramming/comments/123",
                "reddit.com/r/learnprogramming"))
        .isTrue();
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "https://reddit.com/r/articles/top", "reddit.com/r/art"))
        .isFalse();
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "https://sub.example.com/home", ".example.com"))
        .isFalse();
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "https://example.com/home", ".example.com"))
        .isTrue();
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "https://www.youtube.com/watch?v=AbC123", "youtube.com/watch?v=AbC123"))
        .isTrue();
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "https://www.youtube.com/watch?v=abc123", "youtube.com/watch?v=AbC123"))
        .isFalse();

    // Specificity / Allowlist-Only Web (*) precedence: allow >= block wins
    java.util.List<String> allowlist =
        java.util.Arrays.asList("reddit.com/r/learnprogramming", "docs.python.org");
    java.util.List<String> blocklist =
        java.util.Arrays.asList("*", "reddit.com", "reddit.com/r/shorts");

    String allowedUrl = "https://www.reddit.com/r/learnprogramming/wiki/index";
    String matchedAllow = SelfControlManager.findMatchingUrlAllowlistRule(allowedUrl, allowlist);
    assertThat(matchedAllow).isEqualTo("reddit.com/r/learnprogramming");
    int allowScore =
        SelfControlManager.getUrlPatternSpecificity(
            SelfControlManager.normalizeUrlPatternForPolicy(matchedAllow));
    int blockScore =
        SelfControlManager.findLongestBlockedUrlMatchLength(allowedUrl, blocklist);
    assertThat(allowScore).isAtLeast(blockScore);

    String blockedSubpage = "https://www.reddit.com/r/shorts/abc";
    assertThat(SelfControlManager.findMatchingUrlAllowlistRule(blockedSubpage, allowlist))
        .isNull();
    assertThat(SelfControlManager.findLongestBlockedUrlMatchLength(blockedSubpage, blocklist))
        .isGreaterThan(0);

    // Non-domain plain keywords are excluded from URLAllowlist generation, '*' & paths stay intact
    java.util.List<String> effectiveAllowed =
        SelfControlManager.buildEffectiveAllowedUrlsFromEntries(
            java.util.Arrays.asList(
                "breast cancer",
                "docs.python.org/3/*",
                "youtube.com/watch?v=AbCdEf123",
                "ualberta.ca"));
    assertThat(effectiveAllowed)
        .containsExactly("docs.python.org/3", "youtube.com/watch?v=AbCdEf123", "ualberta.ca")
        .inOrder();
  }

  @Test
  public void omniboxExtractorAndEventCandidate_handlesCleanedHostsAndErrors() {
    assertThat(
            SelfControlManager.extractNormalizedUrlFromOmniboxText(
                "https://reddit.com/r/learnprogramming?sort=top"))
        .isEqualTo("reddit.com/r/learnprogramming?sort=top");
    SelfControlManager.BlockedEvent urlEv =
        new SelfControlManager.BlockedEvent(
            1000L, "com.android.chrome", "Blocked Domain (Pack)", "https://Example.com/path/abc");
    SelfControlManager.ExceptionCandidate urlCand =
        SelfControlManager.extractExceptionCandidateFromBlockedEvent(urlEv);
    assertThat(urlCand).isNotNull();
    assertThat(urlCand.value).isEqualTo("example.com");

    SelfControlManager.BlockedEvent errEv =
        new SelfControlManager.BlockedEvent(
            1000L, "com.android.chrome", "Blocked URL", "ERR_BLOCKED_BY_ADMINISTRATOR");
    SelfControlManager.ExceptionCandidate errCand =
        SelfControlManager.extractExceptionCandidateFromBlockedEvent(errEv);
    if (errCand != null) {
      assertThat(errCand.actionType)
          .isNotEqualTo(SelfControlManager.ExceptionCandidate.ACTION_WHITELIST_TERM);
    }

    SelfControlManager.BlockedEvent blockedSiteEv =
        new SelfControlManager.BlockedEvent(1000L, "", "Blocked URL", "blocked-site");
    assertThat(SelfControlManager.extractExceptionCandidateFromBlockedEvent(blockedSiteEv))
        .isNull();
  }

  @Test
  public void compiledKeywordIndex_supportsPathRulesAndAllowlistSuppression() {
    SelfControlAccessibilityService.CompiledKeywordIndex idx =
        new SelfControlAccessibilityService.CompiledKeywordIndex();
    idx.addPathRule("reddit.com/r/shorts");
    assertThat(idx.match("https://reddit.com/r/shorts/watch")).isEqualTo("reddit.com/r/shorts");
    assertThat(idx.match("https://reddit.com/r/learnprogramming")).isNull();

    SelfControlAccessibilityService.CompiledKeywordIndex hostIdx =
        SelfControlAccessibilityService.CompiledKeywordIndex.compile("wikipedia.org");
    java.util.Set<String> suppressed =
        SelfControlManager.buildAllowlistSuppressionTokens("en.wikipedia.org/wiki/Biology", false);
    assertThat(suppressed).contains("wikipedia.org");
    assertThat(hostIdx.match("https://en.wikipedia.org/wiki/Biology", suppressed)).isNull();
  }

  @Test
  public void shouldSkipKeywordsOnMatchedUrl_requiresToggleAndWinningAllowlistRule() {
    assertThat(
            SelfControlManager.shouldSkipKeywordsOnMatchedUrl(
                false, "reddit.com/r/learnprogramming", 30, 0))
        .isFalse();
    assertThat(
            SelfControlManager.shouldSkipKeywordsOnMatchedUrl(
                true, null, 0, 0))
        .isFalse();
    // Explicit child block (reddit.com/r/shorts, longer score) must beat parent allow (reddit.com)
    assertThat(
            SelfControlManager.shouldSkipKeywordsOnMatchedUrl(
                true, "reddit.com", 10, 19))
        .isFalse();
    // Equal or more specific allow rule with toggle ON skips blocked-word checks on that page
    assertThat(
            SelfControlManager.shouldSkipKeywordsOnMatchedUrl(
                true, "reddit.com/r/learnprogramming", 30, 10))
        .isTrue();
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_ALLOWLIST_EXEMPTS_KEYWORDS, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_ADULT_PACK);
  }

  @Test
  public void baselineVault_protectsGlobalResetUnenrollRestoreAndTransferWhenPoliciesActive() {
    Set<String> defaults = SelfControlManager.getDefaultBaselinePolicies();

    // Fresh unconfigured device (no active policies, 0m general delay): allow instant onboarding/unenroll.
    assertThat(
            SelfControlManager.getEffectiveDelayMinutesForAction(
                0,
                2880,
                defaults,
                false,
                SelfControlManager.ACTION_TYPE_RESTORE_BACKUP,
                ""))
        .isEqualTo(0);
    assertThat(
            SelfControlManager.getEffectiveDelayMinutesForAction(
                0,
                2880,
                defaults,
                false,
                SelfControlManager.ACTION_TYPE_REMOVE_DEVICE_OWNER,
                ""))
        .isEqualTo(0);

    // Unified single Cooldown Delay: all actions honor the single generalDelayMinutes directly
    // (0m means 0m everywhere; no separate Critical Delay floor overrides it).
    for (String action :
        Arrays.asList(
            SelfControlManager.ACTION_TYPE_EMERGENCY_RESET,
            SelfControlManager.ACTION_TYPE_REMOVE_DEVICE_OWNER,
            SelfControlManager.ACTION_TYPE_RESTORE_BACKUP,
            SelfControlManager.ACTION_TYPE_TRANSFER_OWNERSHIP)) {
      assertThat(
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  0, 2880, defaults, true, action, ""))
          .isEqualTo(0);
      assertThat(
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  15, 2880, defaults, true, action, ""))
          .isEqualTo(15);
    }

    // Lock Default Apps maps to baseline accessibility policy.
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_LOCK_DEFAULT_APPS, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_LOCK_ACCESSIBILITY);
    assertThat(
            SelfControlManager.getEffectiveDelayMinutesForAction(
                45,
                1440,
                defaults,
                true,
                SelfControlManager.ACTION_TYPE_SET_LOCK_DEFAULT_APPS,
                ""))
        .isEqualTo(45);

    // Self-control guard is active when baseline floor protects active policies even if general delay is 0.
    assertThat(SelfControlManager.isSelfControlGuardActive(0, 2880, defaults, true)).isTrue();
    assertThat(SelfControlManager.isSelfControlGuardActive(0, 2880, defaults, false)).isFalse();
    assertThat(SelfControlManager.isSelfControlGuardActive(5, 0, Collections.emptySet(), false))
        .isTrue();
  }

  @Test
  public void guardianMaskAndKioskAndPasscodeHardening_preventBypass() {
    // Guardian mask: prevents unchecking active bits when effective delay > 0, allows adding bits.
    int orig =
        SelfControlManager.GUARDIAN_OPT_UNINSTALL | SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG;
    int weakened = SelfControlManager.GUARDIAN_OPT_UNINSTALL; // attempted removal of A11Y watchdog
    assertThat(SelfControlManager.computeGuardedGuardianMask(orig, weakened, 15)).isEqualTo(orig);
    assertThat(SelfControlManager.computeGuardedGuardianMask(orig, weakened, 0))
        .isEqualTo(weakened);
    int tightened = orig | SelfControlManager.GUARDIAN_OPT_APP_INFO;
    assertThat(SelfControlManager.computeGuardedGuardianMask(orig, tightened, 15))
        .isEqualTo(tightened);

    // Kiosk stopLockTask intent/dumpsys blocked while active, and cooldown early stop respects delay.
    assertThat(com.afwsamples.testdpc.PolicyManagementActivity.shouldAllowStopLockTask(true))
        .isFalse();
    assertThat(com.afwsamples.testdpc.PolicyManagementActivity.shouldAllowStopLockTask(false))
        .isTrue();
    long now = 1_000_000L;
    long twoHoursLater = now + TimeUnit.MINUTES.toMillis(120);
    assertThat(SelfControlManager.computeKioskEarlyStopEndMillis(now, twoHoursLater, 15))
        .isEqualTo(now + TimeUnit.MINUTES.toMillis(15));
    assertThat(
            SelfControlManager.computeKioskEarlyStopEndMillis(
                now, now + TimeUnit.MINUTES.toMillis(5), 15))
        .isEqualTo(now + TimeUnit.MINUTES.toMillis(5));
    assertThat(SelfControlManager.computeKioskEarlyStopEndMillis(now, twoHoursLater, 0))
        .isEqualTo(0L);

    // Partner passcode hashing: salted PBKDF2 produces unique hashes, verifies, and preserves legacy compatibility.
    String h1 = SelfControlManager.hashPartnerPasscode("secret-987");
    String h2 = SelfControlManager.hashPartnerPasscode("secret-987");
    assertThat(h1).isNotEqualTo(h2);
    assertThat(h1).startsWith("pbkdf2_");
    assertThat(SelfControlManager.verifyPartnerPasscodeHash("secret-987", h1)).isTrue();
    assertThat(SelfControlManager.verifyPartnerPasscodeHash("wrong", h1)).isFalse();

    String legacy = SelfControlManager.legacySha256("legacy-code");
    assertThat(SelfControlManager.verifyPartnerPasscodeHash("legacy-code", legacy)).isTrue();
    assertThat(SelfControlManager.verifyPartnerPasscodeHash("wrong", legacy)).isFalse();
  }

  private static final class InMemorySharedPreferences
      implements android.content.SharedPreferences {
    private final java.util.Map<String, Object> map = new java.util.HashMap<>();

    @Override
    public java.util.Map<String, ?> getAll() {
      return new java.util.HashMap<>(map);
    }

    @Override
    public String getString(String key, String defValue) {
      Object v = map.get(key);
      return v instanceof String ? (String) v : defValue;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Set<String> getStringSet(String key, Set<String> defValues) {
      Object v = map.get(key);
      return v instanceof Set ? (Set<String>) v : defValues;
    }

    @Override
    public int getInt(String key, int defValue) {
      Object v = map.get(key);
      return v instanceof Integer ? (Integer) v : defValue;
    }

    @Override
    public long getLong(String key, long defValue) {
      Object v = map.get(key);
      return v instanceof Long ? (Long) v : defValue;
    }

    @Override
    public float getFloat(String key, float defValue) {
      Object v = map.get(key);
      return v instanceof Float ? (Float) v : defValue;
    }

    @Override
    public boolean getBoolean(String key, boolean defValue) {
      Object v = map.get(key);
      return v instanceof Boolean ? (Boolean) v : defValue;
    }

    @Override
    public boolean contains(String key) {
      return map.containsKey(key);
    }

    @Override
    public Editor edit() {
      return new Editor() {
        private final java.util.Map<String, Object> staged = new java.util.HashMap<>();
        private final Set<String> removed = new java.util.HashSet<>();
        private boolean clearAll = false;

        @Override
        public Editor putString(String key, String value) {
          staged.put(key, value);
          return this;
        }

        @Override
        public Editor putStringSet(String key, Set<String> values) {
          staged.put(key, values == null ? null : new java.util.HashSet<>(values));
          return this;
        }

        @Override
        public Editor putInt(String key, int value) {
          staged.put(key, value);
          return this;
        }

        @Override
        public Editor putLong(String key, long value) {
          staged.put(key, value);
          return this;
        }

        @Override
        public Editor putFloat(String key, float value) {
          staged.put(key, value);
          return this;
        }

        @Override
        public Editor putBoolean(String key, boolean value) {
          staged.put(key, value);
          return this;
        }

        @Override
        public Editor remove(String key) {
          removed.add(key);
          return this;
        }

        @Override
        public Editor clear() {
          clearAll = true;
          return this;
        }

        @Override
        public boolean commit() {
          apply();
          return true;
        }

        @Override
        public void apply() {
          if (clearAll) {
            map.clear();
          }
          for (String r : removed) {
            map.remove(r);
          }
          map.putAll(staged);
        }
      };
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(
        OnSharedPreferenceChangeListener listener) {}

    @Override
    public void unregisterOnSharedPreferenceChangeListener(
        OnSharedPreferenceChangeListener listener) {}
  }

  @Test
  public void wifiProxyAndIpSettings_doNotBlockNormalWifiScreens() {
    String raw = "Developer options, Proxy, IP settings";
    String expanded = SelfControlAccessibilityService.expandBlockedSettingsAliases(raw);
    assertThat(expanded.toLowerCase()).contains("developer options");
    assertThat(expanded.toLowerCase()).doesNotContain("proxy");
    assertThat(expanded.toLowerCase()).doesNotContain("ip settings");

    // Passive Wi-Fi network details screen showing "Proxy: None" and "IP settings: DHCP"
    String wifiDetailsScreen =
        "home_wifi connected forget share auto-reconnect mac address type randomized mac "
            + "view more ip settings dhcp proxy none ip address 192.168.1.10";
    assertThat(
            SelfControlAccessibilityService.matchTargetedWifiSubcontrolScreen(
                raw, "home_wifi", wifiDetailsScreen))
        .isNull();
    assertThat(
            SelfControlAccessibilityService.matchTargetedWifiSubcontrolScreen(
                raw, "wi-fi", "wi-fi on saved networks home_wifi connected"))
        .isNull();

    // Tapping Wi-Fi row or outer details container should not trigger
    assertThat(SelfControlAccessibilityService.matchTargetedWifiSubcontrolClick(raw, "Wi-Fi"))
        .isNull();
    assertThat(
            SelfControlAccessibilityService.matchTargetedWifiSubcontrolClick(
                raw, "Wi-Fi Connected to home_wifi"))
        .isNull();

    // Actual Proxy / IP settings dialogs and preference rows MUST trigger
    assertThat(
            SelfControlAccessibilityService.matchTargetedWifiSubcontrolScreen(
                raw, "home_wifi", "proxy none manual proxy auto-config"))
        .isEqualTo("proxy");
    assertThat(
            SelfControlAccessibilityService.matchTargetedWifiSubcontrolScreen(
                raw, "home_wifi", "proxy hostname proxy port bypass proxy for"))
        .isEqualTo("proxy");
    assertThat(
            SelfControlAccessibilityService.matchTargetedWifiSubcontrolScreen(
                raw, "home_wifi", "ip settings dhcp static"))
        .isEqualTo("ip settings");
    assertThat(
            SelfControlAccessibilityService.matchTargetedWifiSubcontrolScreen(
                raw, "home_wifi", "ip address gateway network prefix length dns 1"))
        .isEqualTo("ip settings");

    assertThat(
            SelfControlAccessibilityService.matchTargetedWifiSubcontrolClick(raw, "Proxy, None"))
        .isEqualTo("proxy");
    assertThat(
            SelfControlAccessibilityService.matchTargetedWifiSubcontrolClick(
                raw, "IP settings, DHCP"))
        .isEqualTo("ip settings");
  }

  @Test
  public void urlNormalizationAndPatternMatching_hardensTraversalPercentIdnUserinfoAndGlobs() {
    // Path traversal canonicalization prevents "../" allowlist bypasses
    assertThat(
            SelfControlManager.extractNormalizedUrlFromOmniboxText(
                "https://allowed.com/ok/../bad"))
        .isEqualTo("allowed.com/bad");
    assertThat(
            SelfControlManager.matchesUrlPattern("allowed.com/ok/../bad", "allowed.com/ok"))
        .isFalse();
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "example.com/ok/../blocked", "example.com/blocked"))
        .isTrue();

    // Case-insensitive & percent-encoded path matching
    assertThat(SelfControlManager.matchesUrlPattern("reddit.com/R/shorts", "reddit.com/r/shorts"))
        .isTrue();
    assertThat(
            SelfControlManager.matchesUrlPattern("reddit.com/r/%73horts", "reddit.com/r/shorts"))
        .isTrue();

    // Authority userinfo '@' extraction takes the real destination host, not spoofed userinfo
    assertThat(
            SelfControlManager.extractNormalizedUrlFromOmniboxText(
                "https://allowed.com@evil.com/page"))
        .isEqualTo("evil.com/page");

    // Unicode IDN normalization via IDN.toASCII (punycode)
    assertThat(SelfControlManager.extractNormalizedUrlFromOmniboxText("https://münchen.de/test"))
        .isEqualTo("xn--mnchen-3ya.de/test");

    // Wildcard glob matching
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "google.com/search?q=test&safe=off", "google.com/*safe=off*"))
        .isTrue();
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "duckduckgo.com/?q=test&kp=-2", "duckduckgo.com/?*kp=-2*"))
        .isTrue();
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "bing.com/search?q=test&adlt=off", "bing.com/*adlt=off*"))
        .isTrue();
    assertThat(
            SelfControlManager.matchesUrlPattern(
                "youtube.com/shorts/abc", "youtube.com/short*"))
        .isTrue();
  }

  @Test
  public void resolveEffectiveAppTier_defaultsBrowsersToFullScanAndAllowsExplicitUserExemption() {
    Set<String> exempt =
        new HashSet<>(
            Arrays.asList("com.android.chrome", "com.microsoft.emmx", "org.mozilla.firefox"));
    for (String browserPkg : exempt) {
      // By default (without explicit Tier 3 exemption), browsers always default to Full Scan.
      assertThat(
              SelfControlManager.resolveEffectiveAppTier(
                  browserPkg,
                  SelfControlManager.APP_SHIELD_MODE_SMART,
                  Collections.emptySet(),
                  Collections.emptySet(),
                  Collections.emptySet(),
                  false,
                  Collections.emptySet(),
                  false,
                  true,
                  SelfControlManager.APP_TIER_WEB_ONLY))
          .isEqualTo(SelfControlManager.APP_TIER_FULL_SCAN);

      // When explicitly exempted by the user (after warning + cooldown), customization is respected.
      assertThat(
              SelfControlManager.resolveEffectiveAppTier(
                  browserPkg,
                  SelfControlManager.APP_SHIELD_MODE_STRICT,
                  exempt,
                  Collections.emptySet(),
                  Collections.emptySet(),
                  false,
                  Collections.emptySet(),
                  false,
                  true,
                  SelfControlManager.APP_TIER_WEB_ONLY))
          .isEqualTo(SelfControlManager.APP_TIER_EXEMPT);
    }
  }

  @Test
  public void baselineSafetyVault_coversAllSecurityCriticalActionsAndRestrictions() {
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES, ""))
        .isNotNull();
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_CUSTOM_TIER_PACKAGES, ""))
        .isNotNull();
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_APP_SHIELD_MODE, ""))
        .isNotNull();
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_BLOCKED_KEYWORDS, ""))
        .isNotNull();
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_BLOCKED_SETTINGS_SECTIONS, ""))
        .isNotNull();
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_CLEAR_PASSCODE, ""))
        .isNotNull();
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_GITHUB_UPDATE_CONFIG, ""))
        .isNull();

    for (String restriction :
        Arrays.asList(
            android.os.UserManager.DISALLOW_FACTORY_RESET,
            android.os.UserManager.DISALLOW_DEBUGGING_FEATURES,
            android.os.UserManager.DISALLOW_APPS_CONTROL,
            android.os.UserManager.DISALLOW_UNINSTALL_APPS,
            android.os.UserManager.DISALLOW_CONFIG_PRIVATE_DNS,
            android.os.UserManager.DISALLOW_ADD_USER)) {
      assertThat(
              SelfControlManager.getBaselinePolicyKeyForAction(
                  SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION, restriction))
          .isNotNull();
    }
  }

  @Test
  public void parseCsvOrJsonArrayToSet_parsesCsvAndLegacyJsonArrayCleanly() {
    Set<String> fromCsv =
        SelfControlManager.parseCsvOrJsonArrayToSet("special_perm_hub, special_perm_overlay, ");
    assertThat(fromCsv)
        .containsExactly(
            SelfControlManager.SPECIAL_PERM_HUB, SelfControlManager.SPECIAL_PERM_OVERLAY);

    Set<String> fromLegacyJson =
        SelfControlManager.parseCsvOrJsonArrayToSet(
            "[\"special_perm_hub\",\"special_perm_overlay\"]");
    assertThat(fromLegacyJson)
        .containsExactly(
            SelfControlManager.SPECIAL_PERM_HUB, SelfControlManager.SPECIAL_PERM_OVERLAY);

    assertThat(SelfControlManager.parseCsvOrJsonArrayToSet(null)).isEmpty();
    assertThat(SelfControlManager.parseCsvOrJsonArrayToSet("")).isEmpty();
  }

  @Test
  public void gitHubUpdateManager_versionComparisonAndPrereleaseFiltering_workAccurately()
      throws Exception {
    assertThat(GitHubUpdateManager.isVersionNewer("9.0.19", "9.0.100")).isTrue();
    assertThat(GitHubUpdateManager.isVersionNewer("9.0.19", "9.0.19-beta.1")).isFalse();
    assertThat(GitHubUpdateManager.isVersionNewer("9.0.20-rc1", "9.0.20")).isTrue();
    assertThat(GitHubUpdateManager.isVersionNewer("9.0.19+build1", "9.0.19")).isFalse();
    assertThat(GitHubUpdateManager.isVersionNewer(null, "9.0.19")).isFalse();
    assertThat(GitHubUpdateManager.isVersionNewer("9.0.19", null)).isFalse();

    // Release list parsing skips GitHub draft/prerelease and GitLab upcoming_release entries.
    String mixedReleasesJson =
        "["
            + "{\"tag_name\":\"v9.0.22-draft\",\"draft\":true,"
            + "\"assets\":[{\"name\":\"TestDPC.apk\",\"browser_download_url\":\"https://github.com/o/r/releases/download/v9.0.22-draft/TestDPC.apk\"}]},"
            + "{\"tag_name\":\"v9.0.21-rc1\",\"prerelease\":true,"
            + "\"assets\":[{\"name\":\"TestDPC.apk\",\"browser_download_url\":\"https://github.com/o/r/releases/download/v9.0.21-rc1/TestDPC.apk\"}]},"
            + "{\"tag_name\":\"v9.0.20-upcoming\",\"upcoming_release\":true,"
            + "\"assets\":{\"links\":[{\"name\":\"TestDPC.apk\",\"direct_asset_url\":\"https://gitlab.com/o/r/-/releases/v9.0.20/TestDPC.apk\"}]}},"
            + "{\"tag_name\":\"v9.0.19\",\"name\":\"Stable 9.0.19\","
            + "\"assets\":[{\"name\":\"TestDPC.apk\",\"browser_download_url\":\"https://github.com/o/r/releases/download/v9.0.19/TestDPC.apk\"}]}"
            + "]";
    GitHubUpdateManager.ReleaseInfo selected =
        GitHubUpdateManager.parseReleaseJson(
            mixedReleasesJson, "https://github.com/o/r", "9.0.18");
    assertThat(selected.tagName).isEqualTo("v9.0.19");
    assertThat(selected.isNewer).isTrue();
    assertThat(selected.downloadUrl)
        .isEqualTo("https://github.com/o/r/releases/download/v9.0.19/TestDPC.apk");

    // Single prerelease object is rejected.
    boolean singlePrereleaseRejected = false;
    try {
      GitHubUpdateManager.parseReleaseJson(
          "{\"tag_name\":\"v9.0.21-beta.1\",\"prerelease\":true}",
          "https://github.com/o/r",
          "9.0.19");
    } catch (java.io.IOException expected) {
      singlePrereleaseRejected = true;
    }
    assertThat(singlePrereleaseRejected).isTrue();
  }

  @Test
  public void searchEngineCatalog_hardeningPreventsFalsePositivesAndMatchesSubdomains() {
    InMemorySharedPreferences prefs = new InMemorySharedPreferences();
    prefs.edit().putInt(SearchEngineCatalog.KEY_SEARCH_ENGINE_MODE, SearchEngineCatalog.MODE_BLOCK_ALTERNATIVES).apply();
    prefs.edit().putBoolean("browser_safe_search", true).apply();

    // Previously over-broad entries must NOT be blocked
    for (String benign :
        Arrays.asList(
            "gsc.q",
            "ne.jp",
            "ucr.edu",
            "avast.com",
            "lenovo.com",
            "verizon.com",
            "creativecommons.org")) {
      assertThat(SearchEngineCatalog.findBlockedSearchEngineDomainInText(prefs, benign)).isNull();
      assertThat(
              SearchEngineCatalog.findBlockedSearchEngineDomainInText(
                  prefs, "https://www." + benign + "/page"))
          .isNull();
    }

    // "searx.work" has no leading space and matches cleanly
    SearchEngineCatalog.MajorEngine searxEngine = null;
    SearchEngineCatalog.MajorEngine braveEngine = null;
    for (SearchEngineCatalog.MajorEngine e : SearchEngineCatalog.MAJOR_ENGINES) {
      if ("searx".equals(e.id)) {
        searxEngine = e;
      } else if ("brave".equals(e.id)) {
        braveEngine = e;
      }
    }
    assertThat(searxEngine).isNotNull();
    assertThat(Arrays.asList(searxEngine.domains)).contains("searx.work");
    for (String d : searxEngine.domains) {
      assertThat(d).isEqualTo(d.trim());
    }
    assertThat(
            SearchEngineCatalog.findBlockedSearchEngineDomainInText(
                prefs, "https://searx.work/search?q=test"))
        .isEqualTo("searx.work");

    // Brave safeSearchUrlTemplate enforces safesearch=strict
    assertThat(braveEngine).isNotNull();
    assertThat(braveEngine.safeSearchUrlTemplate).contains("safesearch=strict");

    // Subdomain matching under SafeSearch / Block Alternatives
    assertThat(
            SearchEngineCatalog.findBlockedSearchEngineDomainInText(
                prefs, "https://sub.yandex.ru/search?text=test"))
        .isEqualTo("sub.yandex.ru");

    // Subdomain matching under Strict Allowlist
    prefs
        .edit()
        .putInt(
            SearchEngineCatalog.KEY_SEARCH_ENGINE_MODE,
            SearchEngineCatalog.MODE_STRICT_ALLOWLIST)
        .putStringSet(
            SearchEngineCatalog.KEY_ALLOWED_MAJOR_ENGINES, Collections.singleton("google"))
        .apply();
    assertThat(
            SearchEngineCatalog.findBlockedSearchEngineDomainInText(
                prefs, "https://search.brave.com/search?q=test"))
        .isEqualTo("search.brave.com");
    assertThat(
            SearchEngineCatalog.findBlockedSearchEngineDomainInText(
                prefs, "https://www.google.com/search?q=test"))
        .isNull();

    // Empty allowedIds in strict allowlist mode returns null for primary engine
    prefs
        .edit()
        .putStringSet(SearchEngineCatalog.KEY_ALLOWED_MAJOR_ENGINES, Collections.emptySet())
        .apply();
    assertThat(SearchEngineCatalog.getPrimaryAllowedEngine(prefs)).isNull();
  }

  @Test
  public void accessibilityServiceHelpers_normalizeEscapesDetectBypassExtractRootsAndMatchWifiProxy() {
    assertThat(
            SelfControlAccessibilityService.CompiledKeywordIndex.normalizeUrlPercentEscapes(
                "bi%6bini"))
        .contains("bikini");
    assertThat(
            SelfControlAccessibilityService.CompiledKeywordIndex.normalizeUrlPercentEscapes(
                "%73horts"))
        .contains("shorts");

    assertThat(
            SelfControlAccessibilityService.findSafeSearchBypassToken(
                "https://www.google.com/search?q=cat&safe=off"))
        .isNotNull();
    assertThat(
            SelfControlAccessibilityService.findSafeSearchBypassToken(
                "https://www.google.com/search?q=cat&safe=active"))
        .isNull();

    assertThat(
            SelfControlAccessibilityService.CompiledKeywordIndex.extractRootDomain(
                "sub.114.za.net"))
        .isEqualTo("114.za.net");

    assertThat(
            SelfControlAccessibilityService.matchTargetedWifiSubcontrolScreen(
                "Proxy", "home_wifi", "proxy host name\nproxy port"))
        .isEqualTo("proxy");
  }

  @Test
  public void preferenceIndex_buildSanitizedFtsQuery_stripsOperatorsAndHandlesEmpty() {
    String sanitized =
        com.afwsamples.testdpc.search.PreferenceIndexSqliteOpenHelper.buildSanitizedFtsQuery(
            "-test (query)*: \"hello\"");
    assertThat(sanitized).isEqualTo("test* query* hello*");
    assertThat(sanitized).doesNotContain("-");
    assertThat(sanitized).doesNotContain("(");
    assertThat(sanitized).doesNotContain(")");
    assertThat(sanitized).doesNotContain(":");
    assertThat(sanitized).doesNotContain("\"");

    assertThat(
            com.afwsamples.testdpc.search.PreferenceIndexSqliteOpenHelper.buildSanitizedFtsQuery(
                "---***()"))
        .isNull();
    assertThat(
            com.afwsamples.testdpc.search.PreferenceIndexSqliteOpenHelper.buildSanitizedFtsQuery(
                null))
        .isNull();
  }

  @Test
  public void accessibilityService_excludesFallbackHomeSettingsAndCoversManageAppIfUnused() {
    assertThat(
            SelfControlAccessibilityService.isNonLauncherHomePackageOrActivity(
                "com.android.settings",
                "com.android.settings.FallbackHome",
                "com.afwsamples.testdpc"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isNonLauncherHomePackageOrActivity(
                "com.android.settings", null, "com.afwsamples.testdpc"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isNonLauncherHomePackageOrActivity(
                "com.samsung.accessibility", null, "com.afwsamples.testdpc"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isNonLauncherHomePackageOrActivity(
                "com.afwsamples.testdpc", null, "com.afwsamples.testdpc"))
        .isTrue();
    assertThat(
            SelfControlAccessibilityService.isNonLauncherHomePackageOrActivity(
                "com.sec.android.app.launcher",
                "com.sec.android.app.launcher.activities.LauncherActivity",
                "com.afwsamples.testdpc"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.isNonLauncherHomePackageOrActivity(
                "bitpit.launcher",
                "bitpit.launcher.ui.HomeActivity",
                "com.afwsamples.testdpc"))
        .isFalse();
    assertThat(
            SelfControlAccessibilityService.shouldShieldAppPageControl(
                "manage app if unused", false, false, false, true))
        .isTrue();
  }

  @Test
  public void bankingA11yPause_removesOnlySelfAndPreservesOtherServices() {
    String selfFull =
        "com.afwsamples.testdpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService";
    String selfShort = "com.afwsamples.testdpc/.policy.selfcontrol.SelfControlAccessibilityService";

    assertThat(
            SelfControlManager.removeComponentFromAccessibilityServicesList(
                selfFull, selfFull, selfShort))
        .isEmpty();

    assertThat(
            SelfControlManager.removeComponentFromAccessibilityServicesList(
                selfShort, selfFull, selfShort))
        .isEmpty();

    String mixed = "com.other/Svc1:" + selfFull + ":com.third/Svc2";
    assertThat(
            SelfControlManager.removeComponentFromAccessibilityServicesList(
                mixed, selfFull, selfShort))
        .isEqualTo("com.other/Svc1:com.third/Svc2");

    String mixedShort = "com.other/Svc1:" + selfShort + ":com.third/Svc2";
    assertThat(
            SelfControlManager.removeComponentFromAccessibilityServicesList(
                mixedShort, selfFull, selfShort))
        .isEqualTo("com.other/Svc1:com.third/Svc2");
  }

  @Test
  public void bankingA11yPause_eligibilityBlocksBrowsersSettingsAndLaunchers() {
    Set<String> browsers = new HashSet<>(Arrays.asList("com.custom.browser"));
    Set<String> launchers = new HashSet<>(Arrays.asList("com.sec.android.app.launcher"));
    String selfPkg = "com.afwsamples.testdpc";

    assertThat(
            SelfControlManager.isBankingA11yPauseForbiddenPackage(
                "com.android.settings", selfPkg, browsers, launchers))
        .isTrue();
    assertThat(
            SelfControlManager.isBankingA11yPauseForbiddenPackage(
                "com.android.chrome", selfPkg, browsers, launchers))
        .isTrue();
    assertThat(
            SelfControlManager.isBankingA11yPauseForbiddenPackage(
                "com.custom.browser", selfPkg, browsers, launchers))
        .isTrue();
    assertThat(
            SelfControlManager.isBankingA11yPauseForbiddenPackage(
                "com.android.vending", selfPkg, browsers, launchers))
        .isTrue();
    assertThat(
            SelfControlManager.isBankingA11yPauseForbiddenPackage(
                selfPkg, selfPkg, browsers, launchers))
        .isTrue();
    assertThat(
            SelfControlManager.isBankingA11yPauseForbiddenPackage(
                "com.sec.android.app.launcher", selfPkg, browsers, launchers))
        .isTrue();
    assertThat(
            SelfControlManager.isBankingA11yPauseForbiddenPackage(
                "com.egyptianbanks.instapay", selfPkg, browsers, launchers))
        .isFalse();
  }

  @Test
  public void bankingA11yPause_baselineVaultCoversBankingAction() {
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_BANKING_A11Y_PAUSE_PACKAGES, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_LOCK_ACCESSIBILITY);
  }

  @Test
  public void bankingA11yPause_watchdogDetectsAppExitTimeoutScreenAndAllowsBiometrics() {
    String bankingPkg = "com.egyptianbanks.instapay";
    String selfPkg = "com.afwsamples.testdpc";
    Set<String> launchers = new HashSet<>(Arrays.asList("com.sec.android.app.launcher"));
    long start = 10_000L;
    long grace = start + 3_500L;
    long until = start + 600_000L;

    // 1. Staying in banking app keeps pause active and marks sawForeground=true
    List<BankingWatchdogEvent> activeEvents =
        Arrays.asList(new BankingWatchdogEvent(1, bankingPkg, start + 200L));
    BankingWatchdogResult r1 =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg, selfPkg, launchers, start, grace, until, false, 0L, start + 1_000L, activeEvents);
    assertThat(r1.shouldEnd).isFalse();
    assertThat(r1.sawForeground).isTrue();

    // 2. Biometric prompt over banking app keeps pause active
    List<BankingWatchdogEvent> biometricEvents =
        Arrays.asList(
            new BankingWatchdogEvent(1, bankingPkg, start + 200L),
            new BankingWatchdogEvent(1, "com.samsung.android.biometrics.app.setting", start + 1_500L));
    BankingWatchdogResult r2 =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg, selfPkg, launchers, start, grace, until, true, start + 200L, start + 2_000L, biometricEvents);
    assertThat(r2.shouldEnd).isFalse();

    // 3. Switching to Launcher, Settings, or Chrome ends immediately
    for (String switchedPkg :
        Arrays.asList("com.sec.android.app.launcher", "com.android.settings", "com.android.chrome")) {
      List<BankingWatchdogEvent> switchEvents =
          Arrays.asList(
              new BankingWatchdogEvent(1, bankingPkg, start + 200L),
              new BankingWatchdogEvent(1, switchedPkg, start + 2_000L));
      BankingWatchdogResult rSwitch =
          SelfControlManager.evaluateBankingWatchdogEvents(
              bankingPkg, selfPkg, launchers, start, grace, until, true, 0L, start + 2_100L, switchEvents);
      assertThat(rSwitch.shouldEnd).isTrue();
    }

    // 4. Pre-emptive tap where banking app never entered foreground past graceUntilMs ends
    BankingWatchdogResult rMissed =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            false,
            0L,
            grace + 100L,
            Collections.singletonList(
                new BankingWatchdogEvent(1, "com.sec.android.app.launcher", start + 100L)));
    assertThat(rMissed.shouldEnd).isTrue();

    // 5. Banking app ACTIVITY_STOPPED (23) for >= 600ms ends
    List<BankingWatchdogEvent> stoppedEvents =
        Arrays.asList(
            new BankingWatchdogEvent(1, bankingPkg, start + 200L),
            new BankingWatchdogEvent(23, bankingPkg, start + 3_000L));
    BankingWatchdogResult rStopped =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg, selfPkg, launchers, start, grace, until, true, 0L, start + 3_650L, stoppedEvents);
    assertThat(rStopped.shouldEnd).isTrue();

    // 6. Max session timer expiry ends
    BankingWatchdogResult rExpired =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg, selfPkg, launchers, start, grace, until, true, 0L, until, Collections.emptyList());
    assertThat(rExpired.shouldEnd).isTrue();
  }

  @Test
  public void bankingA11yPause_multiActivityTransitionAndLauncherGraceAndHelpers() {
    String bankingPkg = "com.egyptianbanks.instapay";
    String selfPkg = "com.afwsamples.testdpc";
    Set<String> launchers =
        new HashSet<>(Arrays.asList("com.sec.android.app.launcher", "bitpit.launcher"));
    long start = 10_000L;
    long grace = start + 5_000L;
    long until = start + 600_000L;

    // 1. Multi-activity transition (SplashActivity -> LanguageActivity -> SplashActivity STOPPED)
    //    must keep banking pause active.
    List<BankingWatchdogEvent> transitionEvents =
        Arrays.asList(
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.SplashActivity", 1, start + 100L),
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.LanguageActivity", 2, start + 400L),
            new BankingWatchdogEvent(
                23, bankingPkg, "com.olive.insta_pay.activity.SplashActivity", 1, start + 500L));
    BankingWatchdogResult rTransition =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            0L,
            start + 2_000L,
            transitionEvents);
    assertThat(rTransition.shouldEnd).isFalse();
    assertThat(rTransition.sawForeground).isTrue();

    // 2. Stopping ALL active banking activities (both SplashActivity & LanguageActivity) ends after 600ms.
    List<BankingWatchdogEvent> allStoppedEvents =
        Arrays.asList(
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.SplashActivity", 1, start + 100L),
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.LanguageActivity", 2, start + 400L),
            new BankingWatchdogEvent(
                23, bankingPkg, "com.olive.insta_pay.activity.SplashActivity", 1, start + 500L),
            new BankingWatchdogEvent(
                23, bankingPkg, "com.olive.insta_pay.activity.LanguageActivity", 2, start + 1_200L));
    BankingWatchdogResult rAllStopped =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            0L,
            start + 1_900L,
            allStoppedEvents);
    assertThat(rAllStopped.shouldEnd).isTrue();
    assertThat(rAllStopped.endReason).isEqualTo("Banking app closed");

    // 3. Launcher ACTIVITY_RESUMED during launch grace before banking enters foreground does NOT end;
    //    switching to a non-launcher app during grace DOES end immediately.
    List<BankingWatchdogEvent> launcherSettleEvents =
        Arrays.asList(new BankingWatchdogEvent(1, "bitpit.launcher", start + 900L));
    BankingWatchdogResult rLauncherGrace =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            false,
            0L,
            start + 1_000L,
            launcherSettleEvents);
    assertThat(rLauncherGrace.shouldEnd).isFalse();
    assertThat(rLauncherGrace.sawForeground).isFalse();

    List<BankingWatchdogEvent> chromeSwitchEvents =
        Arrays.asList(new BankingWatchdogEvent(1, "com.android.chrome", start + 900L));
    BankingWatchdogResult rChrome =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            false,
            0L,
            start + 1_000L,
            chromeSwitchEvents);
    assertThat(rChrome.shouldEnd).isTrue();
    assertThat(rChrome.endReason).isEqualTo("Switched away to com.android.chrome");

    // 4. Stale pre-startedMs banking RESUMED (startedMs - 400ms) does not poison sawForeground.
    List<BankingWatchdogEvent> staleAndLauncherEvents =
        Arrays.asList(
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.SplashActivity", 1, start - 400L),
            new BankingWatchdogEvent(1, "bitpit.launcher", start + 50L));
    BankingWatchdogResult rStale =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            false,
            0L,
            start + 200L,
            staleAndLauncherEvents);
    assertThat(rStale.shouldEnd).isFalse();
    assertThat(rStale.sawForeground).isFalse();

    // 5. Label candidate matching (including Niagara badge/accessibility text, excluding prefixes like InstaPayment)
    assertThat(SelfControlManager.matchesAppLabelCandidate("InstaPay", "InstaPay")).isTrue();
    assertThat(SelfControlManager.matchesAppLabelCandidate("InstaPay", "instapay")).isTrue();
    assertThat(
            SelfControlManager.matchesAppLabelCandidate("InstaPay", "InstaPay, 1 notification"))
        .isTrue();
    assertThat(SelfControlManager.matchesAppLabelCandidate("InstaPay", "InstaPay \u2022 Work"))
        .isTrue();
    assertThat(SelfControlManager.matchesAppLabelCandidate("InstaPay", "InstaPayment")).isFalse();
    assertThat(SelfControlManager.matchesAppLabelCandidate("InstaPay", "")).isFalse();

    // 6. Accessibility service list union & deduplication
    String alarmy = "droom.sleepIfUCan/com.alarmy.shutdownblocker.feature.main.ShutdownBlockerService";
    String selfSvc =
        "com.afwsamples.testdpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService";
    assertThat(SelfControlManager.mergeAccessibilityServicesLists(alarmy, alarmy + ":" + selfSvc))
        .isEqualTo(alarmy + ":" + selfSvc);
    assertThat(SelfControlManager.mergeAccessibilityServicesLists("", selfSvc)).isEqualTo(selfSvc);
  }

  @Test
  public void guardianMaskToLabelSet_mapsAllBitsAndFormatsCooldownDiffCleanly() {
    assertThat(SelfControlManager.guardianMaskToLabelSet(0)).isEmpty();
    Set<String> allLabels =
        SelfControlManager.guardianMaskToLabelSet(SelfControlManager.GUARDIAN_OPT_ALL);
    assertThat(allLabels)
        .containsExactly("No-Uninstall", "No-ForceStop", "Lock-Perms", "A11y-Watchdog")
        .inOrder();

    int withoutWatchdog =
        SelfControlManager.GUARDIAN_OPT_ALL & ~SelfControlManager.GUARDIAN_OPT_A11Y_WATCHDOG;
    Set<String> reducedLabels = SelfControlManager.guardianMaskToLabelSet(withoutWatchdog);
    assertThat(reducedLabels).containsExactly("No-Uninstall", "No-ForceStop", "Lock-Perms").inOrder();

    assertThat(
            SelfControlManager.formatSetDiffInline(
                allLabels, reducedLabels, null, "Enabling", "Disabling"))
        .isEqualTo("Disabling: A11y-Watchdog");
    assertThat(
            SelfControlManager.buildDescriptivePendingTitle(
                "Fallback",
                "Disable Guardian Lock (Alarmy)",
                allLabels,
                reducedLabels,
                null))
        .isEqualTo("Disable Guardian Lock (Alarmy): A11y-Watchdog");
  }

  @Test
  public void pendingChangeDetails_formatsSetDiffsMapDiffsTiersAndPackSubCategories() {
    SelfControlManager.ItemLabelResolver appNameOnly =
        pkg -> "com.egyptianbanks.instapay".equals(pkg) ? "InstaPay" : pkg;
    SelfControlManager.ItemLabelResolver appNameAndPkg =
        pkg ->
            "com.egyptianbanks.instapay".equals(pkg)
                ? "InstaPay (com.egyptianbanks.instapay)"
                : pkg;

    Set<String> empty = Collections.emptySet();
    Set<String> singleApp = new HashSet<>(Arrays.asList("com.egyptianbanks.instapay"));

    assertThat(
            SelfControlManager.formatSetDiffInline(
                empty, singleApp, appNameOnly, "Adding", "Removing"))
        .isEqualTo("Adding: InstaPay");

    assertThat(
            SelfControlManager.formatSetDiffDetailBlock(empty, singleApp, appNameAndPkg, 15))
        .contains("• InstaPay (com.egyptianbanks.instapay)");

    assertThat(
            SelfControlManager.buildDescriptivePendingTitle(
                "Fallback", "Exempt from Keyword Scanner", empty, singleApp, appNameOnly))
        .isEqualTo("Exempt from Keyword Scanner: InstaPay");
    assertThat(
            SelfControlManager.buildDescriptivePendingTitle(
                "Fallback",
                "Update Blocked Keywords",
                new HashSet<>(Arrays.asList("old1")),
                new HashSet<>(Arrays.asList("new1")),
                null))
        .isEqualTo("Update Blocked Keywords: +new1, -old1");

    // Multiple keywords added & removed
    Set<String> curKw = new HashSet<>(Arrays.asList("alpha", "beta", "gamma"));
    Set<String> reqKw = new HashSet<>(Arrays.asList("alpha", "delta", "epsilon"));
    String kwInline =
        SelfControlManager.formatSetDiffInline(curKw, reqKw, null, "Adding", "Removing");
    assertThat(kwInline).contains("Adding 2: delta, epsilon");
    assertThat(kwInline).contains("Removing 2: beta, gamma");

    // Map diff (daily quotas)
    Map<String, Integer> curQuotas = new HashMap<>();
    curQuotas.put("com.youtube", 30);
    curQuotas.put("com.reddit", 15);
    Map<String, Integer> reqQuotas = new HashMap<>();
    reqQuotas.put("com.youtube", 60);
    reqQuotas.put("com.discord", 20);
    String quotaDetail =
        SelfControlManager.formatMapDiffDetailBlock(curQuotas, reqQuotas, null, "min/day");
    assertThat(quotaDetail).contains("com.discord: 20 min/day");
    assertThat(quotaDetail).contains("com.youtube: 30 min/day → 60 min/day");
    assertThat(quotaDetail).contains("com.reddit (was 15 min/day)");

    // Custom tier diff
    Set<String> curFull = new HashSet<>(Arrays.asList("com.reddit"));
    Set<String> reqWeb = new HashSet<>(Arrays.asList("com.reddit"));
    String tierDiff =
        SelfControlManager.formatCustomTierDiffDetailBlock(
            curFull, empty, empty, reqWeb, null);
    assertThat(tierDiff).contains("com.reddit: Full Scan → Links-Only");

    // Pack sub-categories diff
    boolean[] curPack = {true, true, true, true, true};
    boolean[] reqPack = {true, true, false, true, true};
    assertThat(SelfControlManager.formatPackSubCategoriesDiff(curPack, reqPack))
        .contains("Proxies & VPNs: ON → OFF");

    // No-op diff
    assertThat(
            SelfControlManager.formatSetDiffInline(
                singleApp, singleApp, appNameOnly, "Adding", "Removing"))
        .contains("No net change");
    assertThat(
            SelfControlManager.buildDescriptivePendingTitle(
                "Fallback", "Exempt from Keyword Scanner", singleApp, singleApp, appNameOnly))
        .isEqualTo("Fallback");
  }

  @Test
  public void guardianActions_alwaysEnforceBaselineFloorEvenWhenGeneralDelayZeroAndA11yPolicyUnchecked() {
    for (String guardianAction :
        Arrays.asList(
            SelfControlManager.ACTION_TYPE_SET_PROTECTED_COMPANIONS,
            SelfControlManager.ACTION_TYPE_SET_GUARDIAN_APP_OPTIONS,
            SelfControlManager.ACTION_TYPE_SET_PROTECTED_GUARD_BOX_ACTION)) {
      assertThat(
              SelfControlManager.getBaselinePolicyKeyForAction(guardianAction, "droom.sleepIfUCan"))
          .isEqualTo("baseline_vault_self");
      assertThat(
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  0,
                  30,
                  Collections.emptySet(),
                  true,
                  guardianAction,
                  "droom.sleepIfUCan"))
          .isEqualTo(0);
      assertThat(
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  12,
                  30,
                  Collections.emptySet(),
                  true,
                  guardianAction,
                  "droom.sleepIfUCan"))
          .isEqualTo(12);
    }
  }

  @Test
  public void newlyHardenedSecurityActions_enforceBaselineVaultFloor() {
    Set<String> fullVault = new HashSet<>(SelfControlManager.getDefaultBaselinePolicies());
    fullVault.add(SelfControlManager.BASELINE_POLICY_UNKNOWN_SOURCES);

    for (String actionType :
        Arrays.asList(
            SelfControlManager.ACTION_TYPE_SET_BANKING_A11Y_PAUSE_ALL_SERVICES,
            SelfControlManager.ACTION_TYPE_SET_INSTALL_MODE,
            SelfControlManager.ACTION_TYPE_SET_DEFAULT_BROWSER_PKG,
            SelfControlManager.ACTION_TYPE_SET_LOCK_LAUNCHER,
            SelfControlManager.ACTION_TYPE_SET_BROWSER_EXTENSIONS,
            SelfControlManager.ACTION_TYPE_SET_LOCKOUT_OVERLAY,
            SelfControlManager.ACTION_TYPE_SET_BLOCK_PAGE_DELAY_SECONDS,
            SelfControlManager.ACTION_TYPE_SET_BROWSER_SCROLL_SYNC_LOCK,
            SelfControlManager.ACTION_TYPE_SET_SAFE_APPS_DOMAIN_ONLY,
            SelfControlManager.ACTION_TYPE_SET_SCRUB_EDITABLE_TEXT,
            SelfControlManager.ACTION_TYPE_SET_SMART_APP_SHIELD,
            SelfControlManager.ACTION_TYPE_SET_DEFAULT_UNCATEGORIZED_TIER)) {
      assertThat(SelfControlManager.getBaselinePolicyKeyForAction(actionType, "")).isNotNull();
      assertThat(
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  0, 20, fullVault, true, actionType, ""))
          .isEqualTo(0);
      assertThat(
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  25, 20, fullVault, true, actionType, ""))
          .isEqualTo(25);
    }

    for (String restriction :
        Arrays.asList(
            "no_config_default_apps", android.os.UserManager.DISALLOW_NETWORK_RESET)) {
      assertThat(
              SelfControlManager.getBaselinePolicyKeyForAction(
                  SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION, restriction))
          .isNotNull();
      assertThat(
              SelfControlManager.getEffectiveDelayMinutesForAction(
                  0,
                  20,
                  fullVault,
                  true,
                  SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION,
                  restriction))
          .isEqualTo(0);
    }
  }

  @Test
  public void accessibilityAutoReEnableRespectsLockAndDisableActionUsesBaselineVault() {
    assertThat(SelfControlManager.shouldAutoReEnableSelfAccessibility(false, false)).isFalse();
    assertThat(SelfControlManager.shouldAutoReEnableSelfAccessibility(true, false)).isTrue();
    assertThat(SelfControlManager.shouldAutoReEnableSelfAccessibility(false, true)).isTrue();

    assertThat(SelfControlManager.shouldWriteAccessibilityEnabledFlag(false, false, 0)).isFalse();
    assertThat(SelfControlManager.shouldWriteAccessibilityEnabledFlag(false, true, 0)).isTrue();
    assertThat(SelfControlManager.shouldWriteAccessibilityEnabledFlag(false, true, 1)).isFalse();
    assertThat(SelfControlManager.shouldWriteAccessibilityEnabledFlag(true, false, 0)).isTrue();

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE, ""))
        .isEqualTo("baseline_vault_self");
    assertThat(
            SelfControlManager.getEffectiveDelayMinutesForAction(
                0,
                20,
                Collections.emptySet(),
                true,
                SelfControlManager.ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE,
                ""))
        .isEqualTo(0);
    assertThat(
            SelfControlManager.getEffectiveDelayMinutesForAction(
                20,
                0,
                Collections.emptySet(),
                true,
                SelfControlManager.ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE,
                ""))
        .isEqualTo(20);
    assertThat(
            SelfControlManager.getEffectiveDelayMinutesForAction(
                0,
                0,
                Collections.emptySet(),
                true,
                SelfControlManager.ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE,
                ""))
        .isEqualTo(0);

    SelfControlManager.PendingChange disableChange =
        new SelfControlManager.PendingChange(
            SelfControlManager.ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE,
            SelfControlManager.ACTION_TYPE_DISABLE_ACCESSIBILITY_SERVICE,
            "",
            "true",
            "Disable CoreDPC Accessibility Service & Auto-Recovery",
            1000L,
            2000L,
            false);
    assertThat(SelfControlManager.getPendingActionCategoryLabel(disableChange))
        .isEqualTo("Disable CoreDPC Accessibility Service");
  }

  @Test
  public void bankingA11yPause_transientAuthAllowsPinBiometricAndRejectsSettingsBypass() {
    // Allowed transient auth prompts during banking login
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent(
                "com.android.settings",
                "com.android.settings.password.ConfirmDeviceCredentialActivity"))
        .isTrue();
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent(
                "com.android.settings",
                "com.android.settings.password.ConfirmLockPassword$InternalActivity"))
        .isTrue();
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent(
                "com.android.settings", "com.android.settings.password.ConfirmLockPattern"))
        .isTrue();
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent(
                "com.samsung.android.biometrics.app.setting", "BiometricPrompt"))
        .isTrue();
    assertThat(SelfControlManager.isTransientBankingAuthEvent("com.android.systemui", ""))
        .isTrue();
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent("com.samsung.android.samsungpass", ""))
        .isTrue();
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent("com.android.credentialmanager", ""))
        .isTrue();
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent(
                "com.google.android.permissioncontroller",
                "com.android.permissioncontroller.permission.ui.GrantPermissionsActivity"))
        .isTrue();

    // Forbidden Settings, Permission management, and Browser pages MUST NOT be treated as transient
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent(
                "com.android.settings",
                "com.android.settings.Settings$AccessibilitySettingsActivity"))
        .isFalse();
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent(
                "com.android.settings", "com.android.settings.SubSettings"))
        .isFalse();
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent(
                "com.android.settings",
                "com.android.settings.applications.InstalledAppDetails"))
        .isFalse();
    assertThat(SelfControlManager.isTransientBankingAuthEvent("com.android.settings", ""))
        .isFalse();
    assertThat(
            SelfControlManager.isTransientBankingAuthEvent(
                "com.google.android.permissioncontroller",
                "com.android.permissioncontroller.permission.ui.ManagePermissionsActivity"))
        .isFalse();
    assertThat(SelfControlManager.isTransientBankingAuthEvent("com.android.chrome", "")).isFalse();
  }

  @Test
  public void bankingA11yPause_watchdogSurvivesPinPromptAndSamsungRecentsFlicker() {
    String bankingPkg = "com.egyptianbanks.instapay";
    String selfPkg = "com.afwsamples.testdpc";
    Set<String> launchers =
        new HashSet<>(Arrays.asList("com.sec.android.app.launcher", "bitpit.launcher"));
    long start = 10_000L;
    long grace = start + 5_000L;
    long until = start + 600_000L;

    // 1. Exact InstaPay PIN unlock trace: LoginActivity stops behind full-screen
    //    ConfirmDeviceCredentialActivity for 3 seconds (> 600ms), then returns to LoginActivity -> MainActivity.
    List<BankingWatchdogEvent> pinPromptActiveEvents =
        Arrays.asList(
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.LoginActivity", 1, start + 200L),
            new BankingWatchdogEvent(
                1,
                "com.android.settings",
                "com.android.settings.password.ConfirmDeviceCredentialActivity",
                2,
                start + 1_000L),
            new BankingWatchdogEvent(
                23, bankingPkg, "com.olive.insta_pay.activity.LoginActivity", 1, start + 1_200L));
    BankingWatchdogResult rDuringPin =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            0L,
            start + 4_000L,
            pinPromptActiveEvents);
    assertThat(rDuringPin.shouldEnd).isFalse();
    assertThat(rDuringPin.sawForeground).isTrue();

    // After PIN prompt completes and MainActivity opens, still active; stopping MainActivity later ends.
    List<BankingWatchdogEvent> afterPinEvents = new ArrayList<>(pinPromptActiveEvents);
    afterPinEvents.add(
        new BankingWatchdogEvent(
            1, bankingPkg, "com.olive.insta_pay.activity.MainActivity", 3, start + 4_200L));
    afterPinEvents.add(
        new BankingWatchdogEvent(
            23,
            "com.android.settings",
            "com.android.settings.password.ConfirmDeviceCredentialActivity",
            2,
            start + 4_400L));
    BankingWatchdogResult rAfterPin =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            0L,
            start + 5_000L,
            afterPinEvents);
    assertThat(rAfterPin.shouldEnd).isFalse();

    // Opening Accessibility Settings during banking STILL ends immediately
    List<BankingWatchdogEvent> settingsTamperEvents =
        Arrays.asList(
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.LoginActivity", 1, start + 200L),
            new BankingWatchdogEvent(
                1,
                "com.android.settings",
                "com.android.settings.Settings$AccessibilitySettingsActivity",
                2,
                start + 1_000L));
    BankingWatchdogResult rSettingsTamper =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            0L,
            start + 1_050L,
            settingsTamperEvents);
    assertThat(rSettingsTamper.shouldEnd).isTrue();
    assertThat(rSettingsTamper.endReason).isEqualTo("Switched away to com.android.settings");

    // 2. Samsung One UI RecentsActivity flicker between LanguageActivity and TutorialActivity
    List<BankingWatchdogEvent> recentsFlickerSameBatch =
        Arrays.asList(
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.LanguageActivity", 1, start + 500L),
            new BankingWatchdogEvent(
                1,
                "com.sec.android.app.launcher",
                "com.android.quickstep.RecentsActivity",
                2,
                start + 1_000L),
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.TutorialActivity", 3, start + 1_120L));
    BankingWatchdogResult rFlickerBatch =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            0L,
            start + 1_500L,
            recentsFlickerSameBatch);
    assertThat(rFlickerBatch.shouldEnd).isFalse();

    // Mid-flicker poll (< 700ms after RecentsActivity) waits briefly before ending
    List<BankingWatchdogEvent> recentsOnlyEvents =
        Arrays.asList(
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.LanguageActivity", 1, start + 500L),
            new BankingWatchdogEvent(
                1,
                "com.sec.android.app.launcher",
                "com.android.quickstep.RecentsActivity",
                2,
                start + 1_000L));
    BankingWatchdogResult rRecentsBrief =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            0L,
            start + 1_300L,
            recentsOnlyEvents);
    assertThat(rRecentsBrief.shouldEnd).isFalse();

    // Staying in Recents >= 700ms DOES end the pause
    BankingWatchdogResult rRecentsSustained =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            0L,
            start + 1_750L,
            recentsOnlyEvents);
    assertThat(rRecentsSustained.shouldEnd).isTrue();
    assertThat(rRecentsSustained.endReason)
        .isEqualTo("Switched away to com.sec.android.app.launcher");

    // Swiping through Recents into Chrome ends IMMEDIATELY (no 700ms delay for Chrome)
    List<BankingWatchdogEvent> recentsToChrome = new ArrayList<>(recentsOnlyEvents);
    recentsToChrome.add(new BankingWatchdogEvent(1, "com.android.chrome", start + 1_150L));
    BankingWatchdogResult rRecentsChrome =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            0L,
            start + 1_200L,
            recentsToChrome);
    assertThat(rRecentsChrome.shouldEnd).isTrue();
    assertThat(rRecentsChrome.endReason).isEqualTo("Switched away to com.android.chrome");
  }

  @Test
  public void bankingA11yPause_autoRetryOnlyFiresOnceForFastNonRestrictedStartupCrash() {
    String selfPkg = "com.afwsamples.testdpc";
    Set<String> browsers = new HashSet<>(Arrays.asList("com.custom.browser"));
    long start = 10_000L;

    // Fast crash back to launcher, WhatsApp, or stopped -> auto-retries once
    assertThat(
            SelfControlManager.shouldAutoRetryCrashedBankingLaunch(
                true, false, true, start, start + 600L, "Switched away to bitpit.launcher", selfPkg, browsers))
        .isTrue();
    assertThat(
            SelfControlManager.shouldAutoRetryCrashedBankingLaunch(
                true, false, true, start, start + 800L, "Switched away to com.whatsapp", selfPkg, browsers))
        .isTrue();
    assertThat(
            SelfControlManager.shouldAutoRetryCrashedBankingLaunch(
                true, false, true, start, start + 900L, "Banking app closed", selfPkg, browsers))
        .isTrue();

    // Direct safe launch (not retry-eligible), already retried, never saw foreground, or > 3s -> NEVER retries
    assertThat(
            SelfControlManager.shouldAutoRetryCrashedBankingLaunch(
                false, false, true, start, start + 600L, "Switched away to bitpit.launcher", selfPkg, browsers))
        .isFalse();
    assertThat(
            SelfControlManager.shouldAutoRetryCrashedBankingLaunch(
                true, true, true, start, start + 600L, "Switched away to bitpit.launcher", selfPkg, browsers))
        .isFalse();
    assertThat(
            SelfControlManager.shouldAutoRetryCrashedBankingLaunch(
                true, false, false, start, start + 600L, "Switched away to bitpit.launcher", selfPkg, browsers))
        .isFalse();
    assertThat(
            SelfControlManager.shouldAutoRetryCrashedBankingLaunch(
                true, false, true, start, start + 3_500L, "Switched away to bitpit.launcher", selfPkg, browsers))
        .isFalse();

    // Switching to Settings, Chrome, custom browser, Play Store, or CoreDPC -> NEVER retries
    for (String restricted :
        Arrays.asList(
            "com.android.settings",
            "com.android.chrome",
            "com.custom.browser",
            "com.android.vending",
            selfPkg)) {
      assertThat(
              SelfControlManager.shouldAutoRetryCrashedBankingLaunch(
                  true,
                  false,
                  true,
                  start,
                  start + 500L,
                  "Switched away to " + restricted,
                  selfPkg,
                  browsers))
          .isFalse();
    }
  }

  @Test
  public void bankingA11yPause_replayDoesNotPoisonPreLaunchLauncherEventsAndDetectsPreStartCrash() {
    String bankingPkg = "com.egyptianbanks.instapay";
    String selfPkg = "com.afwsamples.testdpc";
    Set<String> launchers =
        new HashSet<>(Arrays.asList("com.sec.android.app.launcher", "bitpit.launcher"));
    long start = 10_000L;
    long grace = start + 5_000L;
    long until = start + 600_000L;

    // Exact live trace (22:39:53 - 22:39:58): bitpit.launcher resumed during grace BEFORE
    // InstaPay opened; poll #1 saw sawForeground=true and saved it; poll #2 (prevSawForeground=true)
    // MUST NOT replay the earlier bitpit.launcher event as a switch-away!
    List<BankingWatchdogEvent> preLaunchLauncherThenBanking =
        Arrays.asList(
            new BankingWatchdogEvent(
                1, "bitpit.launcher", "bitpit.launcher.ui.HomeActivity", 1, start + 2_900L),
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.SplashActivity", 2, start + 4_500L),
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.LanguageActivity", 3, start + 4_600L));

    BankingWatchdogResult poll1 =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            false,
            0L,
            start + 4_750L,
            preLaunchLauncherThenBanking);
    assertThat(poll1.shouldEnd).isFalse();
    assertThat(poll1.sawForeground).isTrue();

    BankingWatchdogResult poll2 =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            poll1.lastEventMs,
            start + 5_250L,
            preLaunchLauncherThenBanking);
    assertThat(poll2.shouldEnd).isFalse();
    assertThat(poll2.sawForeground).isTrue();

    // Pressing Home AFTER InstaPay opened (even while still inside grace!) MUST still end immediately
    List<BankingWatchdogEvent> returnedHomeAfterBanking =
        new ArrayList<>(preLaunchLauncherThenBanking);
    returnedHomeAfterBanking.add(
        new BankingWatchdogEvent(
            1, "bitpit.launcher", "bitpit.launcher.ui.HomeActivity", 1, start + 4_900L));
    BankingWatchdogResult pollExit =
        SelfControlManager.evaluateBankingWatchdogEvents(
            bankingPkg,
            selfPkg,
            launchers,
            start,
            grace,
            until,
            true,
            poll1.lastEventMs,
            start + 4_950L,
            returnedHomeAfterBanking);
    assertThat(pollExit.shouldEnd).isTrue();
    assertThat(pollExit.endReason).isEqualTo("Switched away to bitpit.launcher");

    // Pre-start crash detection (SplashActivity crashed 333ms before startBankingA11yPause)
    List<BankingWatchdogEvent> preStartCrash =
        Arrays.asList(
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.SplashActivity", 1, start - 333L),
            new BankingWatchdogEvent(
                23, bankingPkg, "com.olive.insta_pay.activity.SplashActivity", 1, start - 250L));
    assertThat(SelfControlManager.hasRecentStartupCrashInEvents(bankingPkg, start, preStartCrash))
        .isTrue();

    // Samsung AppErrorDialogActivity crash dialog after MainActivity crash
    List<BankingWatchdogEvent> samsungCrashDialog =
        Arrays.asList(
            new BankingWatchdogEvent(
                1, bankingPkg, "com.olive.insta_pay.activity.MainActivity", 1, start - 1_700L),
            new BankingWatchdogEvent(
                1,
                "com.samsung.android.lool",
                "com.samsung.android.sm.iafd.dialog.AppErrorDialogActivity",
                2,
                start + 850L));
    assertThat(
            SelfControlManager.hasRecentStartupCrashInEvents(bankingPkg, start, samsungCrashDialog))
        .isTrue();

    // If banking app subsequently resumed cleanly and stayed active, NOT a crash
    List<BankingWatchdogEvent> recoveredCleanly = new ArrayList<>(preStartCrash);
    recoveredCleanly.add(
        new BankingWatchdogEvent(
            1, bankingPkg, "com.olive.insta_pay.activity.LanguageActivity", 2, start + 200L));
    assertThat(
            SelfControlManager.hasRecentStartupCrashInEvents(bankingPkg, start, recoveredCleanly))
        .isFalse();
  }

  @Test
  public void sharedHostDohBypassPatternsBlockWholeSharedHostsAndCustomPathsWhenLocked() {
    List<String> cbFamilySecure =
        SelfControlManager.buildSharedHostDohBypassBlockPatterns(
            "family-filter-dns.cleanbrowsing.org",
            "secure",
            "https://doh.cleanbrowsing.org/doh/family-filter{?dns}");
    assertThat(cbFamilySecure).contains("doh.cleanbrowsing.org");
    assertThat(cbFamilySecure).contains("freedns.controld.com");
    assertThat(cbFamilySecure).contains("dns.google");
    assertThat(cbFamilySecure).contains("dns.nextdns.io");
    assertThat(cbFamilySecure).doesNotContain("my.cleanbrowsing.org");

    List<String> customCleanBrowsingSecure =
        SelfControlManager.buildSharedHostDohBypassBlockPatterns(
            "",
            "secure",
            "https://doh.cleanbrowsing.org/doh/my-custom-profile/{?dns}");
    assertThat(customCleanBrowsingSecure).contains("doh.cleanbrowsing.org");
    assertThat(customCleanBrowsingSecure).contains("dns.nextdns.io");

    List<String> dotOnlyBrowserDohOff =
        SelfControlManager.buildSharedHostDohBypassBlockPatterns(
            "family-filter-dns.cleanbrowsing.org", "off", "");
    assertThat(dotOnlyBrowserDohOff).contains("doh.cleanbrowsing.org");
    assertThat(dotOnlyBrowserDohOff).contains("dns.nextdns.io");

    List<String> unlocked =
        SelfControlManager.buildSharedHostDohBypassBlockPatterns("", "off", "");
    assertThat(unlocked).isEmpty();
  }

  @Test
  public void buildConfig_testOverridesVerifyFlavorAndUpdaterGating() {
    try {
      CoreDpcBuildConfig.setTestOverrides(Boolean.FALSE, Boolean.FALSE, CoreDpcBuildConfig.FLAVOR_FDROID);
      assertThat(CoreDpcBuildConfig.getBuildFlavor(null)).isEqualTo(CoreDpcBuildConfig.FLAVOR_FDROID);
      assertThat(CoreDpcBuildConfig.isSelfUpdaterEnabled(null)).isFalse();
      assertThat(CoreDpcBuildConfig.isLegacyBridge(null)).isFalse();

      CoreDpcBuildConfig.setTestOverrides(Boolean.TRUE, Boolean.FALSE, CoreDpcBuildConfig.FLAVOR_DIRECT);
      assertThat(CoreDpcBuildConfig.getBuildFlavor(null)).isEqualTo(CoreDpcBuildConfig.FLAVOR_DIRECT);
      assertThat(CoreDpcBuildConfig.isSelfUpdaterEnabled(null)).isTrue();
      assertThat(CoreDpcBuildConfig.isLegacyBridge(null)).isFalse();

      CoreDpcBuildConfig.setTestOverrides(Boolean.TRUE, Boolean.TRUE, CoreDpcBuildConfig.FLAVOR_LEGACY_BRIDGE);
      assertThat(CoreDpcBuildConfig.getBuildFlavor(null))
          .isEqualTo(CoreDpcBuildConfig.FLAVOR_LEGACY_BRIDGE);
      assertThat(CoreDpcBuildConfig.isSelfUpdaterEnabled(null)).isTrue();
      assertThat(CoreDpcBuildConfig.isLegacyBridge(null)).isTrue();
    } finally {
      CoreDpcBuildConfig.clearTestOverrides();
    }
  }

  @Test
  public void parseSha256SumsMap_parsesStandardAndBinaryLinesCaseInsensitively() {
    String shaDirect = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    String shaFdroid = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    String shaBridge = "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC";
    String body =
        "# Release digests\n"
            + shaDirect + "  CoreDPC-v9.1.0-direct.apk\n"
            + shaFdroid + " *./dist/CoreDPC-v9.1.0-fdroid.apk\n"
            + "\n"
            + shaBridge + "  TestDPC-Policy-Release.apk\n"
            + "not-a-valid-hash  ignored.apk\n";
    java.util.Map<String, String> map = GitHubUpdateManager.parseSha256SumsMap(body);
    assertThat(map.get("coredpc-v9.1.0-direct.apk")).isEqualTo(shaDirect);
    assertThat(map.get("coredpc-v9.1.0-fdroid.apk")).isEqualTo(shaFdroid);
    assertThat(map.get("testdpc-policy-release.apk")).isEqualTo(shaBridge.toLowerCase(java.util.Locale.ROOT));
    assertThat(map).hasSize(3);
  }

  @Test
  public void multiFlavorReleaseSelection_andLegacyV9020ZeroWaitCompatibility() throws Exception {
    // GitLab returns assets.links[] in id DESC order (last uploaded link appears FIRST in JSON).
    // publish_github_release.sh attaches TestDPC-Policy-Release.apk FIRST so it sits LAST among .apk links.
    String simulatedV910Json =
        "[{"
            + "\"tag_name\":\"v9.1.0\","
            + "\"name\":\"CoreDPC v9.1.0\","
            + "\"description\":\"Zero-wait bridge release\","
            + "\"assets\":{\"links\":["
            + "{\"name\":\"SHA256SUMS.txt\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/SHA256SUMS.txt\"},"
            + "{\"name\":\"CoreDPC-v9.1.0-fdroid.apk\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/CoreDPC-v9.1.0-fdroid.apk\"},"
            + "{\"name\":\"CoreDPC-v9.1.0-direct.apk\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/CoreDPC-v9.1.0-direct.apk\"},"
            + "{\"name\":\"TestDPC-Policy-Release.apk.sha256\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/TestDPC-Policy-Release.apk.sha256\"},"
            + "{\"name\":\"TestDPC-Policy-Release.apk\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/TestDPC-Policy-Release.apk\"}"
            + "]}"
            + "}]";

    // 1. Legacy v9.0.17–v9.0.20 updater sees ONLY TestDPC-Policy-Release.apk + TestDPC-Policy-Release.apk.sha256
    GitHubUpdateManager.SelectedAssets legacyPicked =
        GitHubUpdateManager.simulateLegacyV9020AssetSelection(
            simulatedV910Json, "https://gitlab.com/blockerlab/coredpc");
    assertThat(legacyPicked.apkName).isEqualTo("TestDPC-Policy-Release.apk");
    assertThat(legacyPicked.apkUrl).endsWith("/TestDPC-Policy-Release.apk");
    assertThat(legacyPicked.perFileSha256Url).endsWith("/TestDPC-Policy-Release.apk.sha256");

    // 2. New v9.1.0+ direct client picks CoreDPC-v9.1.0-direct.apk + SHA256SUMS.txt (and never Bridge's .sha256)
    GitHubUpdateManager.ReleaseInfo directInfo =
        GitHubUpdateManager.parseReleaseJsonForFlavor(
            simulatedV910Json,
            "https://gitlab.com/blockerlab/coredpc",
            "9.0.20",
            CoreDpcBuildConfig.FLAVOR_DIRECT,
            false);
    assertThat(directInfo.apkFileName).isEqualTo("CoreDPC-v9.1.0-direct.apk");
    assertThat(directInfo.downloadUrl).endsWith("/CoreDPC-v9.1.0-direct.apk");
    assertThat(directInfo.sha256SumsUrl).endsWith("/SHA256SUMS.txt");
    assertThat(directInfo.sha256Url).isNull();

    // 3. Legacy Bridge targeting -direct vs -fdroid during 1-tap migration
    GitHubUpdateManager.ReleaseInfo bridgeToDirect =
        GitHubUpdateManager.parseReleaseJsonForFlavor(
            simulatedV910Json,
            "https://gitlab.com/blockerlab/coredpc",
            "0.0.0",
            CoreDpcBuildConfig.FLAVOR_LEGACY_BRIDGE,
            false);
    assertThat(bridgeToDirect.apkFileName).isEqualTo("CoreDPC-v9.1.0-direct.apk");

    GitHubUpdateManager.ReleaseInfo bridgeToFdroid =
        GitHubUpdateManager.parseReleaseJsonForFlavor(
            simulatedV910Json,
            "https://gitlab.com/blockerlab/coredpc",
            "0.0.0",
            CoreDpcBuildConfig.FLAVOR_LEGACY_BRIDGE,
            true);
    assertThat(bridgeToFdroid.apkFileName).isEqualTo("CoreDPC-v9.1.0-fdroid.apk");

    // 4. Multi-flavor release WITHOUT -direct.apk must NOT silently fall back to -fdroid or TestDPC-Policy-Release.apk
    String fdroidOnlyMultiFlavorJson =
        "[{\"tag_name\":\"v9.1.1\",\"assets\":{\"links\":["
            + "{\"name\":\"CoreDPC-v9.1.1-fdroid.apk\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/CoreDPC-v9.1.1-fdroid.apk\"},"
            + "{\"name\":\"TestDPC-Policy-Release.apk\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/TestDPC-Policy-Release.apk\"}"
            + "]}}]";
    boolean threwNoDirect = false;
    try {
      GitHubUpdateManager.parseReleaseJsonForFlavor(
          fdroidOnlyMultiFlavorJson,
          "https://gitlab.com/blockerlab/coredpc",
          "9.1.0",
          CoreDpcBuildConfig.FLAVOR_DIRECT,
          false);
    } catch (java.io.IOException expected) {
      threwNoDirect = expected.getMessage() != null && expected.getMessage().contains("direct");
    }
    assertThat(threwNoDirect).isTrue();
    GitHubUpdateManager.SelectedAssets directNone =
        GitHubUpdateManager.selectAssetsForFlavor(
            java.util.Arrays.asList(
                new GitHubUpdateManager.ReleaseAsset(
                    "CoreDPC-v9.1.1-fdroid.apk",
                    "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/CoreDPC-v9.1.1-fdroid.apk",
                    0L),
                new GitHubUpdateManager.ReleaseAsset(
                    "TestDPC-Policy-Release.apk",
                    "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/TestDPC-Policy-Release.apk",
                    0L)),
            CoreDpcBuildConfig.FLAVOR_DIRECT,
            false);
    assertThat(directNone.apkUrl).isNull();

    // 5. Legacy single-APK repo (TestDPC-Policy-Release.apk only) still works for backward compatibility
    String singleLegacyJson =
        "[{\"tag_name\":\"v9.0.19\",\"assets\":{\"links\":["
            + "{\"name\":\"TestDPC-Policy-Release.apk\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.0.19/downloads/TestDPC-Policy-Release.apk\"}"
            + "]}}]";
    GitHubUpdateManager.ReleaseInfo singleLegacy =
        GitHubUpdateManager.parseReleaseJsonForFlavor(
            singleLegacyJson,
            "https://gitlab.com/blockerlab/coredpc",
            "9.0.18",
            CoreDpcBuildConfig.FLAVOR_DIRECT,
            false);
    assertThat(singleLegacy.apkFileName).isEqualTo("TestDPC-Policy-Release.apk");

    // 6. Cleaned 2-APK GitLab Release JSON (no -fdroid.apk; direct under Packages, bridge under Other last)
    String cleanedTwoApkV910Json =
        "[{"
            + "\"tag_name\":\"v9.1.0\","
            + "\"name\":\"CoreDPC v9.1.0\","
            + "\"assets\":{\"links\":["
            + "{\"name\":\"SHA256SUMS.txt\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/SHA256SUMS.txt\"},"
            + "{\"name\":\"CoreDPC-v9.1.0-direct.apk\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/CoreDPC-v9.1.0-direct.apk\"},"
            + "{\"name\":\"TestDPC-Policy-Release.apk.sha256\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/TestDPC-Policy-Release.apk.sha256\"},"
            + "{\"name\":\"TestDPC-Policy-Release.apk\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/TestDPC-Policy-Release.apk\"}"
            + "]}}]";
    GitHubUpdateManager.SelectedAssets legacyPickedClean =
        GitHubUpdateManager.simulateLegacyV9020AssetSelection(
            cleanedTwoApkV910Json, "https://gitlab.com/blockerlab/coredpc");
    assertThat(legacyPickedClean.apkName).isEqualTo("TestDPC-Policy-Release.apk");
    assertThat(legacyPickedClean.perFileSha256Url).endsWith("/TestDPC-Policy-Release.apk.sha256");
    GitHubUpdateManager.ReleaseInfo directPickedClean =
        GitHubUpdateManager.parseReleaseJsonForFlavor(
            cleanedTwoApkV910Json,
            "https://gitlab.com/blockerlab/coredpc",
            "9.0.20",
            CoreDpcBuildConfig.FLAVOR_DIRECT,
            false);
    assertThat(directPickedClean.apkFileName).isEqualTo("CoreDPC-v9.1.0-direct.apk");
    assertThat(directPickedClean.sha256SumsUrl).endsWith("/SHA256SUMS.txt");

    // 7. Forward compatibility: plain CoreDPC-v9.1.1.apk paired with TestDPC-Policy-Release.apk skips Bridge
    String plainCoreDpcPlusBridgeJson =
        "[{"
            + "\"tag_name\":\"v9.1.1\","
            + "\"name\":\"CoreDPC v9.1.1\","
            + "\"assets\":{\"links\":["
            + "{\"name\":\"SHA256SUMS.txt\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/SHA256SUMS.txt\"},"
            + "{\"name\":\"CoreDPC-v9.1.1.apk\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/CoreDPC-v9.1.1.apk\"},"
            + "{\"name\":\"TestDPC-Policy-Release.apk.sha256\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/TestDPC-Policy-Release.apk.sha256\"},"
            + "{\"name\":\"TestDPC-Policy-Release.apk\",\"direct_asset_url\":\"https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/TestDPC-Policy-Release.apk\"}"
            + "]}}]";
    GitHubUpdateManager.ReleaseInfo plainPicked =
        GitHubUpdateManager.parseReleaseJsonForFlavor(
            plainCoreDpcPlusBridgeJson,
            "https://gitlab.com/blockerlab/coredpc",
            "9.1.0",
            CoreDpcBuildConfig.FLAVOR_DIRECT,
            false);
    assertThat(plainPicked.apkFileName).isEqualTo("CoreDPC-v9.1.1.apk");
    assertThat(plainPicked.downloadUrl).endsWith("/CoreDPC-v9.1.1.apk");
  }

  @Test
  public void migrationPayloadRoundTrip_verifiesChecksumPreservesLocksAndEnforcesSizeGuard() {
    String sampleEnvelope =
        "{\"migration_version\":1,\"config_json\":\"{\\\"baseline_vault\\\":true}\","
            + "\"active_locks\":{\"pending_changes_json\":\"{\\\"foo\\\":123}\","
            + "\"panic_lock_end_millis\":9999999999999,\"accessibility_tamper_armed\":true}}";
    SelfControlManager.EncodedMigrationPayload encoded =
        SelfControlManager.encodeMigrationPayload(sampleEnvelope);
    assertThat(encoded.tooLarge).isFalse();
    assertThat(encoded.gzipBase64).isNotEmpty();
    assertThat(encoded.sha256Hex).hasLength(64);

    String decoded =
        SelfControlManager.decodeAndVerifyMigrationPayload(encoded.gzipBase64, encoded.sha256Hex);
    assertThat(decoded).isEqualTo(sampleEnvelope);

    // Wrong SHA-256 or corrupted base64 must fail verification cleanly
    String badSha = "0".equals(encoded.sha256Hex.substring(0, 1))
        ? "1" + encoded.sha256Hex.substring(1)
        : "0" + encoded.sha256Hex.substring(1);
    assertThat(SelfControlManager.decodeAndVerifyMigrationPayload(encoded.gzipBase64, badSha))
        .isNull();
    assertThat(
            SelfControlManager.decodeAndVerifyMigrationPayload(
                encoded.gzipBase64.substring(0, 8), encoded.sha256Hex))
        .isNull();

    // Size guard (>180 KB compressed) using deterministic incompressible PRNG bytes
    java.util.Random rng = new java.util.Random(42L);
    byte[] rawBytes = new byte[280_000];
    rng.nextBytes(rawBytes);
    StringBuilder incompressible = new StringBuilder(rawBytes.length);
    for (byte b : rawBytes) {
      incompressible.append((char) ('!' + (b & 0x3F)));
    }
    SelfControlManager.EncodedMigrationPayload definitelyTooLarge =
        SelfControlManager.encodeMigrationPayload(incompressible.toString());
    assertThat(definitelyTooLarge.tooLarge).isTrue();
    assertThat(definitelyTooLarge.compressedBytes)
        .isGreaterThan(SelfControlManager.MIGRATION_MAX_COMPRESSED_BYTES);
  }

  @Test
  public void migrationTargetExemptionAndAccessibilitySwap_requireExactCertAndPreserveServices() {
    assertThat(
            SelfControlManager.isVerifiedMigrationTargetExempt(
                CoreDpcBuildConfig.TARGET_PACKAGE_NAME,
                CoreDpcBuildConfig.TARGET_PACKAGE_NAME,
                true))
        .isTrue();
    assertThat(
            SelfControlManager.isVerifiedMigrationTargetExempt(
                CoreDpcBuildConfig.TARGET_PACKAGE_NAME,
                CoreDpcBuildConfig.TARGET_PACKAGE_NAME,
                false))
        .isFalse();
    assertThat(
            SelfControlManager.isVerifiedMigrationTargetExempt(
                "com.evil.spoof", CoreDpcBuildConfig.TARGET_PACKAGE_NAME, true))
        .isFalse();

    String alarmy = "com.urbandroid.sleep/.SleepAccessibilityService";
    String oldFull =
        "com.afwsamples.testdpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService";
    String oldShort = "com.afwsamples.testdpc/.policy.selfcontrol.SelfControlAccessibilityService";
    String newFull =
        "com.blockerlab.coredpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService";

    assertThat(
            SelfControlManager.replaceAccessibilityComponentInList(
                alarmy + ":" + oldFull, oldFull, oldShort, newFull))
        .isEqualTo(alarmy + ":" + newFull);
    assertThat(
            SelfControlManager.replaceAccessibilityComponentInList(
                oldShort + ":" + alarmy + ":" + newFull, oldFull, oldShort, newFull))
        .isEqualTo(newFull + ":" + alarmy);
  }

  @Test
  public void browserExtensionHelper_presetsSmartParsingAndMigration_areAccurate() {
    // Canonical preset IDs & store URLs
    assertThat(BrowserExtensionHelper.EXT_ID_UBLOCK_LITE_EDGE)
        .isEqualTo("cimighlppcgcoapaliogpjjdehbnofhn");
    assertThat(BrowserExtensionHelper.EXT_ID_ADGUARD_EDGE)
        .isEqualTo("pdffkfellgipmhklpdmokmckkkfcopbh");
    assertThat(BrowserExtensionHelper.EXT_ID_BLOCKSITE_CHROME)
        .isEqualTo("eiimnmioipafcokbfikbljfdeojpcgbh");
    assertThat(BrowserExtensionHelper.EXT_ID_BLOCKSI_CHROME)
        .isEqualTo("celjchjgliegnlalhjegfcaacphgdkij");

    // Preset name resolution
    BrowserExtensionHelper.ParsedExtension uboLite =
        BrowserExtensionHelper.parseForEdge("uBlock Origin Lite", null);
    assertThat(uboLite).isNotNull();
    assertThat(uboLite.forceListEntry)
        .isEqualTo(
            "cimighlppcgcoapaliogpjjdehbnofhn;" + BrowserExtensionHelper.EXT_STORE_URL_EDGE);
    assertThat(uboLite.mappedFromPreset).isTrue();

    // Chrome Web Store URL for known preset auto-maps to Edge ID
    BrowserExtensionHelper.ParsedExtension fromCws =
        BrowserExtensionHelper.parseForEdge(
            "https://chromewebstore.google.com/detail/ublock-origin-lite/ddkjiahejlhfcafbddmgiahcphecmpfh",
            null);
    assertThat(fromCws).isNotNull();
    assertThat(fromCws.extensionId).isEqualTo("cimighlppcgcoapaliogpjjdehbnofhn");
    assertThat(fromCws.updateUrl).isEqualTo(BrowserExtensionHelper.EXT_STORE_URL_EDGE);
    assertThat(fromCws.mappedFromPreset).isTrue();

    // BlockSite resolves to Chrome Web Store update URL on Edge
    BrowserExtensionHelper.ParsedExtension blocksite =
        BrowserExtensionHelper.parseForEdge("BlockSite", null);
    assertThat(blocksite).isNotNull();
    assertThat(blocksite.forceListEntry)
        .isEqualTo(
            "eiimnmioipafcokbfikbljfdeojpcgbh;" + BrowserExtensionHelper.EXT_STORE_URL_CHROME);

    // Arbitrary Chrome Web Store URL extracts ID, CWS URL, and friendly display name
    BrowserExtensionHelper.ParsedExtension customCws =
        BrowserExtensionHelper.parseForEdge(
            "https://chromewebstore.google.com/detail/focus-helper/abcdefghijklmnopabcdefghijklmnop",
            null);
    assertThat(customCws).isNotNull();
    assertThat(customCws.extensionId).isEqualTo("abcdefghijklmnopabcdefghijklmnop");
    assertThat(customCws.updateUrl).isEqualTo(BrowserExtensionHelper.EXT_STORE_URL_CHROME);
    assertThat(customCws.displayName).isEqualTo("Focus Helper");
    assertThat(customCws.mappedFromPreset).isFalse();

    // Edge Add-ons URL
    BrowserExtensionHelper.ParsedExtension customEdge =
        BrowserExtensionHelper.parseForEdge(
            "https://microsoftedge.microsoft.com/addons/detail/calm-reader/ponmlkjihgfedcbaponmlkjihgfedcba",
            null);
    assertThat(customEdge).isNotNull();
    assertThat(customEdge.extensionId).isEqualTo("ponmlkjihgfedcbaponmlkjihgfedcba");
    assertThat(customEdge.updateUrl).isEqualTo(BrowserExtensionHelper.EXT_STORE_URL_EDGE);
    assertThat(customEdge.displayName).isEqualTo("Calm Reader");

    // Bare 32-char ID & id;url pair
    BrowserExtensionHelper.ParsedExtension bare =
        BrowserExtensionHelper.parseForEdge("abcdefghijklmnopabcdefghijklmnop", null);
    assertThat(bare).isNotNull();
    assertThat(bare.updateUrl).isEqualTo(BrowserExtensionHelper.EXT_STORE_URL_CHROME);

    BrowserExtensionHelper.ParsedExtension pair =
        BrowserExtensionHelper.parseForEdge(
            "abcdefghijklmnopabcdefghijklmnop;https://example.com/update.xml", null);
    assertThat(pair).isNotNull();
    assertThat(pair.updateUrl).isEqualTo("https://example.com/update.xml");

    // Invalid inputs return null
    assertThat(BrowserExtensionHelper.parseForEdge("", null)).isNull();
    assertThat(BrowserExtensionHelper.parseForEdge("not-an-extension", null)).isNull();
    assertThat(BrowserExtensionHelper.parseForEdge("https://example.com/foo/bar", null)).isNull();

    // Legacy migration heals Plucky typos, broken AdGuard, broken BlockSite, and Edge-URL BlockSite
    String legacy =
        "nemgienpeebhleeegccbofplfafcbbhl;"
            + BrowserExtensionHelper.EXT_STORE_URL_EDGE
            + "\n"
            + BrowserExtensionHelper.LEGACY_BROKEN_ADGUARD_ID
            + ";"
            + BrowserExtensionHelper.EXT_STORE_URL_EDGE
            + "\n"
            + BrowserExtensionHelper.LEGACY_BROKEN_BLOCKSITE_ID
            + ";"
            + BrowserExtensionHelper.EXT_STORE_URL_EDGE
            + "\n"
            + BrowserExtensionHelper.EXT_ID_BLOCKSITE_CHROME
            + ";"
            + BrowserExtensionHelper.EXT_STORE_URL_EDGE
            + "\nabcdefghijklmnopabcdefghijklmnop;https://example.com/custom.xml";
    String migrated = BrowserExtensionHelper.migrateLegacyExtensionRaw(legacy);
    assertThat(migrated)
        .contains(
            BrowserExtensionHelper.EXT_ID_PLUCKY_EDGE
                + ";"
                + BrowserExtensionHelper.EXT_STORE_URL_EDGE);
    assertThat(migrated)
        .contains(
            BrowserExtensionHelper.EXT_ID_ADGUARD_EDGE
                + ";"
                + BrowserExtensionHelper.EXT_STORE_URL_EDGE);
    assertThat(migrated)
        .contains(
            BrowserExtensionHelper.EXT_ID_BLOCKSITE_CHROME
                + ";"
                + BrowserExtensionHelper.EXT_STORE_URL_CHROME);
    assertThat(migrated).doesNotContain(BrowserExtensionHelper.LEGACY_BROKEN_ADGUARD_ID);
    assertThat(migrated).doesNotContain(BrowserExtensionHelper.LEGACY_BROKEN_BLOCKSITE_ID);
    assertThat(migrated)
        .doesNotContain(
            BrowserExtensionHelper.EXT_ID_BLOCKSITE_CHROME
                + ";"
                + BrowserExtensionHelper.EXT_STORE_URL_EDGE);
    assertThat(migrated)
        .contains("abcdefghijklmnopabcdefghijklmnop;https://example.com/custom.xml");

    // Clean config stays untouched
    String clean =
        BrowserExtensionHelper.EXT_ID_COREVETO_EDGE
            + ";"
            + BrowserExtensionHelper.EXT_STORE_URL_EDGE;
    assertThat(BrowserExtensionHelper.migrateLegacyExtensionRaw(clean)).isEqualTo(clean);
  }

  @Test
  public void unlockPauseHelpers_normalizeSanitizeTighteningAndScope_areAccurate() {
    // Clamping & 5-second rounding
    assertThat(SelfControlManager.normalizeUnlockPauseSeconds(-10)).isEqualTo(0);
    assertThat(SelfControlManager.normalizeUnlockPauseSeconds(0)).isEqualTo(0);
    assertThat(SelfControlManager.normalizeUnlockPauseSeconds(7)).isEqualTo(5);
    assertThat(SelfControlManager.normalizeUnlockPauseSeconds(8)).isEqualTo(10);
    assertThat(SelfControlManager.normalizeUnlockPauseSeconds(15)).isEqualTo(15);
    assertThat(SelfControlManager.normalizeUnlockPauseSeconds(95)).isEqualTo(60);

    // Note sanitization
    assertThat(SelfControlManager.sanitizeCommitmentNote("  Stay\nfocused\t\ton goals  "))
        .isEqualTo("Stay focused on goals");
    StringBuilder longNote = new StringBuilder();
    for (int i = 0; i < 320; i++) {
      longNote.append('a');
    }
    assertThat(SelfControlManager.sanitizeCommitmentNote(longNote.toString()).length())
        .isEqualTo(SelfControlManager.MAX_COMMITMENT_NOTE_LENGTH);

    // Tightening vs loosening rules
    assertThat(SelfControlManager.isUnlockPauseConfigTighter(0, true, 15, true)).isTrue();
    assertThat(SelfControlManager.isUnlockPauseConfigTighter(15, true, 30, true)).isTrue();
    assertThat(SelfControlManager.isUnlockPauseConfigTighter(15, true, 15, false)).isTrue();
    assertThat(SelfControlManager.isUnlockPauseConfigTighter(15, true, 10, true)).isFalse();
    assertThat(SelfControlManager.isUnlockPauseConfigTighter(15, true, 0, true)).isFalse();
    assertThat(SelfControlManager.isUnlockPauseConfigTighter(15, false, 15, true)).isFalse();

    // Critical vs everyday scope gating
    assertThat(SelfControlManager.shouldRequireUnlockPause(0, false, true)).isFalse();
    assertThat(
            SelfControlManager.shouldRequireUnlockPause(
                15,
                true,
                SelfControlManager.isActionCriticalForUnlockPause(
                    SelfControlManager.ACTION_TYPE_REMOVE_DEVICE_OWNER, "")))
        .isTrue();
    assertThat(
            SelfControlManager.shouldRequireUnlockPause(
                15,
                true,
                SelfControlManager.isActionCriticalForUnlockPause(
                    SelfControlManager.ACTION_TYPE_EMERGENCY_RESET, "")))
        .isTrue();
    assertThat(
            SelfControlManager.shouldRequireUnlockPause(
                15,
                true,
                SelfControlManager.isActionCriticalForUnlockPause(
                    SelfControlManager.ACTION_TYPE_SET_BUILTIN_ADULT_PACK, "")))
        .isTrue();
    assertThat(
            SelfControlManager.shouldRequireUnlockPause(
                15,
                true,
                SelfControlManager.isActionCriticalForUnlockPause(
                    SelfControlManager.ACTION_TYPE_SET_PRIVATE_DNS, "")))
        .isTrue();
    assertThat(
            SelfControlManager.shouldRequireUnlockPause(
                15,
                true,
                SelfControlManager.isActionCriticalForUnlockPause(
                    SelfControlManager.ACTION_TYPE_SET_UNLOCK_PAUSE, "")))
        .isTrue();
    assertThat(
            SelfControlManager.shouldRequireUnlockPause(
                15,
                true,
                SelfControlManager.isActionCriticalForUnlockPause(
                    SelfControlManager.ACTION_TYPE_SET_DELAY, "")))
        .isTrue();

    // Everyday tweaks / false-positive allowlists skipped when criticalOnly=true, paused when false
    String[] nonCriticalActions = {
      SelfControlManager.ACTION_TYPE_SET_BUILTIN_PACK_EXCEPTIONS,
      SelfControlManager.ACTION_TYPE_SET_KEYWORD_EXEMPT_PACKAGES,
      SelfControlManager.ACTION_TYPE_SET_BLOCKED_KEYWORDS,
      SelfControlManager.ACTION_TYPE_SET_URL_BLOCKLIST
    };
    for (String action : nonCriticalActions) {
      boolean isCritical = SelfControlManager.isActionCriticalForUnlockPause(action, "");
      assertThat(SelfControlManager.shouldRequireUnlockPause(15, true, isCritical)).isFalse();
      assertThat(SelfControlManager.shouldRequireUnlockPause(15, false, isCritical)).isTrue();
    }

    // Baseline Vault floor protects Unlock Pause itself
    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_UNLOCK_PAUSE, ""))
        .isEqualTo("baseline_vault_self");
  }

  @Test
  public void gitHubFallbackEndpoint_andPortableWebRulesJson_workCrossPlatform() throws Exception {
    // Fallback endpoint resolves only for default/legacy Blocker Lab GitLab slug
    GitHubUpdateManager.RepoEndpoint ghFallback =
        GitHubUpdateManager.resolveFallbackRepoEndpoint(GitHubUpdateManager.DEFAULT_REPO_SLUG);
    assertThat(ghFallback).isNotNull();
    assertThat(ghFallback.isGitHub).isTrue();
    assertThat(ghFallback.apiUrl)
        .isEqualTo("https://api.github.com/repos/blockerlab/coredpc/releases/latest");
    assertThat(GitHubUpdateManager.resolveFallbackRepoEndpoint("blockerguy/coredpc")).isNotNull();
    assertThat(GitHubUpdateManager.resolveFallbackRepoEndpoint("someone/custom-fork")).isNull();

    // GitHub releases/latest JSON parses cleanly into direct flavor ReleaseInfo
    String ghJson =
        "{"
            + "\"tag_name\":\"v9.3.0\","
            + "\"draft\":false,"
            + "\"prerelease\":false,"
            + "\"assets\":["
            + "{\"name\":\"CoreDPC-v9.3.0-direct.apk\",\"browser_download_url\":\"https://github.com/blockerlab/coredpc/releases/download/v9.3.0/CoreDPC-v9.3.0-direct.apk\"},"
            + "{\"name\":\"SHA256SUMS.txt\",\"browser_download_url\":\"https://github.com/blockerlab/coredpc/releases/download/v9.3.0/SHA256SUMS.txt\"}"
            + "]}";
    GitHubUpdateManager.ReleaseInfo parsedRel =
        GitHubUpdateManager.parseReleaseJsonForFlavor(
            ghJson,
            "https://github.com/blockerlab/coredpc",
            "9.2.0",
            CoreDpcBuildConfig.FLAVOR_DIRECT,
            false);
    assertThat(parsedRel.isNewer).isTrue();
    assertThat(parsedRel.downloadUrl).contains("CoreDPC-v9.3.0-direct.apk");
    assertThat(parsedRel.sha256SumsUrl).contains("SHA256SUMS.txt");

    // Golden Portable Web-Rules JSON v1 (exported from macOS/Windows) -> partial CoreDPC import
    String golden =
        "{"
            + "\"format\":\"coreveto-web-rules\","
            + "\"schemaVersion\":1,"
            + "\"exportedAt\":\"2026-12-26T22:00:00Z\","
            + "\"sourcePlatform\":\"macos\","
            + "\"blockedSites\":[\"example.com\",\"reddit.com/r/shorts\"],"
            + "\"allowedSites\":[\"wikipedia.org\",\"reddit.com/r/learnprogramming\"],"
            + "\"blockedKeywords\":[\"badword\"],"
            + "\"ignoredKeywords\":[\"harmlessword\"],"
            + "\"allowlistExemptsKeywords\":true,"
            + "\"safeSearch\":true,"
            + "\"youtubeMode\":\"moderate\","
            + "\"dnsPreset\":\"cloudflare_family\","
            + "\"customDohUrl\":null,"
            + "\"categoryPacks\":{\"adult\":true,\"proxies\":true,\"aiNsfw\":false,\"anonViewers\":true}"
            + "}";
    assertThat(PortableWebRulesHelper.isPortableWebRulesJson(golden)).isTrue();
    String converted = PortableWebRulesHelper.convertPortableWebRulesToCoreDpcImportJson(golden);
    org.json.JSONObject out = new org.json.JSONObject(converted);
    assertThat(out.getString("browser_url_blocklist")).contains("example.com");
    assertThat(out.getString("browser_url_blocklist")).contains("reddit.com/r/shorts");
    assertThat(out.getString("builtin_pack_exceptions")).contains("wikipedia.org");
    assertThat(out.getString("builtin_pack_exceptions")).contains("harmlessword");
    assertThat(out.getString("blocked_keywords")).isEqualTo("badword");
    assertThat(out.getBoolean("allowlist_exempts_keywords")).isTrue();
    assertThat(out.getBoolean("browser_safe_search")).isTrue();
    assertThat(out.getInt("youtube_restricted_mode"))
        .isEqualTo(SelfControlManager.YOUTUBE_RESTRICT_MODERATE);
    assertThat(out.getBoolean("builtin_adult_pack_enabled")).isTrue();
    assertThat(out.getBoolean("pack_sub_adult_domains")).isTrue();
    assertThat(out.getBoolean("pack_sub_proxies")).isTrue();
    assertThat(out.getBoolean("pack_sub_ai_nsfw")).isFalse();
    assertThat(out.getBoolean("pack_sub_anon_viewers")).isTrue();
    assertThat(out.getString("locked_private_dns_host"))
        .isEqualTo(PortableWebRulesHelper.DOT_CLOUDFLARE_FAMILY);
    assertThat(out.getString("browser_doh_template"))
        .isEqualTo(PortableWebRulesHelper.DOH_CLOUDFLARE_FAMILY);
    // Partial import must NOT include non-web keys like delay_minutes or safe_restrictions
    assertThat(out.has("delay_minutes")).isFalse();
    assertThat(out.has("safe_restrictions")).isFalse();

    // Round-trip export splits sites vs plain ignored keywords cleanly
    String exported =
        PortableWebRulesHelper.exportToJson(
            "example.com\nreddit.com/r/shorts",
            "wikipedia.org\nharmlessword",
            "badword",
            true,
            true,
            SelfControlManager.YOUTUBE_RESTRICT_MODERATE,
            PortableWebRulesHelper.DOT_CLOUDFLARE_FAMILY,
            "secure",
            PortableWebRulesHelper.DOH_CLOUDFLARE_FAMILY,
            true,
            true,
            true,
            false,
            true,
            "2026-12-26T22:00:00Z");
    org.json.JSONObject expObj = new org.json.JSONObject(exported);
    assertThat(expObj.getString("format")).isEqualTo("coreveto-web-rules");
    assertThat(expObj.getString("sourcePlatform")).isEqualTo("android");
    assertThat(expObj.getString("dnsPreset")).isEqualTo("cloudflare_family");
    assertThat(expObj.getString("youtubeMode")).isEqualTo("moderate");
    assertThat(expObj.getJSONArray("allowedSites").toString()).contains("wikipedia.org");
    assertThat(expObj.getJSONArray("allowedSites").toString()).doesNotContain("harmlessword");
    assertThat(expObj.getJSONArray("ignoredKeywords").toString()).contains("harmlessword");

    // Reject bad format, bad schemaVersion, and insecure customDohUrl
    assertThat(PortableWebRulesHelper.isPortableWebRulesJson("{\"format\":\"other\"}")).isFalse();
    boolean rejectedBadSchema = false;
    try {
      PortableWebRulesHelper.convertPortableWebRulesToCoreDpcImportJson(
          "{\"format\":\"coreveto-web-rules\",\"schemaVersion\":2}");
    } catch (IllegalArgumentException expected) {
      rejectedBadSchema = true;
    }
    assertThat(rejectedBadSchema).isTrue();

    boolean rejectedHttpDoh = false;
    try {
      PortableWebRulesHelper.convertPortableWebRulesToCoreDpcImportJson(
          "{\"format\":\"coreveto-web-rules\",\"schemaVersion\":1,\"dnsPreset\":\"custom_doh\",\"customDohUrl\":\"http://bad.example/dns-query\"}");
    } catch (IllegalArgumentException expected) {
      rejectedHttpDoh = true;
    }
    assertThat(rejectedHttpDoh).isTrue();
  }

  @Test
  public void appInboxHelper_tracksNewAppsWebViewHitsDismissalsRanksAndCustomTabs() {
    String json = "[]";
    json =
        AppInboxHelper.upsertEntry(
            json,
            "com.example.shop",
            "ShopApp",
            AppInboxHelper.STATUS_IN_APP_BROWSER_BLOCKED,
            "Native app allowed; in-app browsers blocked",
            1000L,
            true);
    json =
        AppInboxHelper.recordWebViewHit(
            json, "com.example.shop", "ShopApp", "In-app Custom Tab", 2000L);
    json =
        AppInboxHelper.recordWebViewHit(
            json, "com.example.shop", "ShopApp", "Embedded WebView", 3000L);
    assertThat(AppInboxHelper.countUnreviewed(json)).isEqualTo(1);
    AppInboxHelper.InboxEntry shop = AppInboxHelper.parseEntries(json).get(0);
    assertThat(shop.blockedHits).isEqualTo(2);
    assertThat(shop.lastReason).isEqualTo("Embedded WebView");

    // Dismiss hides from unreviewed list while preserving the entry for "Show Dismissed"
    json = AppInboxHelper.setDismissed(json, "com.example.shop", true);
    assertThat(AppInboxHelper.countUnreviewed(json)).isEqualTo(0);
    assertThat(AppInboxHelper.getVisibleEntries(json, false)).isEmpty();
    assertThat(AppInboxHelper.getVisibleEntries(json, true)).hasSize(1);

    // Subsequent WebView hit does not re-open a dismissed entry
    json =
        AppInboxHelper.recordWebViewHit(
            json, "com.example.shop", "ShopApp", "Embedded WebView", 4000L);
    assertThat(AppInboxHelper.countUnreviewed(json)).isEqualTo(0);
    assertThat(AppInboxHelper.parseEntries(json).get(0).blockedHits).isEqualTo(3);

    // Install mode strictness order: OFF(0) < SMART_BROWSERS_ONLY(3) < SMART(1) < HARD(2)
    assertThat(AppInboxHelper.getInstallModeStrictnessRank(SelfControlManager.INSTALL_MODE_OFF))
        .isLessThan(
            AppInboxHelper.getInstallModeStrictnessRank(
                SelfControlManager.INSTALL_MODE_SMART_BROWSERS_ONLY));
    assertThat(
            AppInboxHelper.getInstallModeStrictnessRank(
                SelfControlManager.INSTALL_MODE_SMART_BROWSERS_ONLY))
        .isLessThan(
            AppInboxHelper.getInstallModeStrictnessRank(SelfControlManager.INSTALL_MODE_SMART));
    assertThat(AppInboxHelper.getInstallModeStrictnessRank(SelfControlManager.INSTALL_MODE_SMART))
        .isLessThan(
            AppInboxHelper.getInstallModeStrictnessRank(SelfControlManager.INSTALL_MODE_HARD));

    // Remove by status clears only IN_APP_BROWSER_BLOCKED entries
    json =
        AppInboxHelper.upsertEntry(
            json,
            "com.example.browser",
            "MiniBrowser",
            AppInboxHelper.STATUS_NEW_BROWSER_BLOCKED,
            "Standalone browser blocked",
            5000L,
            true);
    json = AppInboxHelper.removeEntriesByStatus(json, AppInboxHelper.STATUS_IN_APP_BROWSER_BLOCKED);
    assertThat(AppInboxHelper.parseEntries(json)).hasSize(1);
    assertThat(AppInboxHelper.parseEntries(json).get(0).packageName)
        .isEqualTo("com.example.browser");

    // Custom Tab activity detection excludes main ChromeTabbedActivity
    assertThat(
            AppInboxHelper.isCustomTabActivityClass(
                "org.chromium.chrome.browser.customtabs.CustomTabActivity"))
        .isTrue();
    assertThat(
            AppInboxHelper.isCustomTabActivityClass(
                "org.chromium.chrome.browser.customtabs.AuthTabActivity"))
        .isTrue();
    assertThat(
            AppInboxHelper.isCustomTabActivityClass(
                "org.chromium.chrome.browser.ChromeTabbedActivity"))
        .isFalse();
    assertThat(AppInboxHelper.isCustomTabActivityClass("com.example.app.MainActivity")).isFalse();
  }

  @Test
  public void compiledKeywordIndex_normalizesHomoglyphsDiacriticsLeetspeakAndIgnoredWords() {
    SelfControlAccessibilityService.CompiledKeywordIndex idx =
        SelfControlAccessibilityService.CompiledKeywordIndex.compile("casino,gamble*");
    // Cyrillic 'а' and 'о' homoglyphs
    assertThat(idx.match("visit c\u0430sin\u043E tonight")).isEqualTo("casino");
    // Diacritics (accented Latin)
    assertThat(idx.match("play c\u00E1sino online")).isEqualTo("casino");
    // Conservative leetspeak (mixed letters + digits)
    assertThat(idx.match("check c4s1n0 bonus")).isEqualTo("casino");
    // Pure digits remain untouched (never falsely matched)
    assertThat(idx.match("order 45100 shipped")).isNull();
    // Token-level ignoredKeywords suppresses wildcard/exact matches
    idx.setIgnoredKeywords(java.util.Arrays.asList("gambling", "casino"));
    assertThat(idx.match("visit casino")).isNull();
    assertThat(idx.match("gambling research")).isNull();
  }

  @Test
  public void relaunchAfterUpdateWindow_enforcesFiveMinuteTtl() {
    long start = 1_000_000L;
    assertThat(SelfControlManager.isRelaunchWindowValid(0L, start)).isFalse();
    assertThat(SelfControlManager.isRelaunchWindowValid(start, start)).isTrue();
    assertThat(SelfControlManager.isRelaunchWindowValid(start, start + 5L * 60L * 1000L)).isTrue();
    assertThat(SelfControlManager.isRelaunchWindowValid(start, start + 5L * 60L * 1000L + 1L))
        .isFalse();
    assertThat(SelfControlManager.isRelaunchWindowValid(start + 1000L, start)).isFalse();
  }

  @Test
  public void cascadeBlock_separatesDirectOnlyFromCascadeHostPageMatching() {
    List<String> direct = java.util.Arrays.asList("reddit.com", "news.example/video", "*");
    List<String> cascade = java.util.Arrays.asList("adultcdn.example", "proxy.example/go");
    Set<String> exceptions = new HashSet<>(java.util.Collections.singletonList("allowed.example"));

    SelfControlAccessibilityService.CompiledKeywordIndex directIdx =
        SelfControlAccessibilityService.buildDirectUrlBlocklistIndex(direct, exceptions);
    assertThat(directIdx.match("https://www.reddit.com/r/all")).isNotNull();
    assertThat(directIdx.match("news.example/video/123")).isNotNull();
    assertThat(directIdx.match("https://safe.example/page")).isNull();
    assertThat(directIdx.match("https://allowed.example")).isNull();
    assertThat(directIdx.match("err_blocked_by_administrator")).isNull();

    SelfControlAccessibilityService.CompiledKeywordIndex cascadeNoStems =
        SelfControlAccessibilityService.buildCascadeAndScreenUrlIndex(
            direct, cascade, false, exceptions);
    assertThat(cascadeNoStems.match("adultcdn.example")).isNotNull();
    assertThat(cascadeNoStems.match("https://sub.adultcdn.example/embed")).isNotNull();
    assertThat(cascadeNoStems.match("proxy.example/go/1")).isNotNull();
    assertThat(cascadeNoStems.match("https://reddit.com/r/android")).isNull();
    assertThat(cascadeNoStems.match("reddit")).isNull();
    assertThat(cascadeNoStems.match("err_blocked_by_administrator")).isNotNull();

    SelfControlAccessibilityService.CompiledKeywordIndex cascadeWithStems =
        SelfControlAccessibilityService.buildCascadeAndScreenUrlIndex(
            direct, cascade, true, exceptions);
    assertThat(cascadeWithStems.match("reddit")).isNotNull();
    assertThat(cascadeWithStems.match("https://reddit.com/r/android")).isNotNull();

    SelfControlAccessibilityService.CompiledKeywordIndex allIdx =
        SelfControlAccessibilityService.buildAllCustomUrlIndex(
            direct, cascade, false, exceptions);
    assertThat(allIdx.match("https://www.reddit.com/r/all")).isNotNull();
    assertThat(allIdx.match("https://sub.adultcdn.example/embed")).isNotNull();
    assertThat(allIdx.match("proxy.example/go/1")).isNotNull();
  }

  @Test
  public void cascadeBlock_tighteningLooseningAndMergingRules() {
    List<String> merged =
        SelfControlManager.mergeCustomBlockedUrlLists(
            java.util.Arrays.asList("reddit.com", "AdultCdn.example", "*"),
            java.util.Arrays.asList("adultcdn.example", "proxy.example", "*"));
    assertThat(merged)
        .containsExactly("adultcdn.example", "proxy.example", "reddit.com", "*")
        .inOrder();

    Set<String> curDirect = new HashSet<>(java.util.Arrays.asList("reddit.com", "news.example"));
    Set<String> curCascade = new HashSet<>(java.util.Collections.singletonList("adultcdn.example"));

    // Upgrading news.example from Direct -> Cascade is tightening for both lists
    Set<String> movedDirect = new HashSet<>(java.util.Collections.singletonList("reddit.com"));
    Set<String> movedCascade =
        new HashSet<>(java.util.Arrays.asList("adultcdn.example", "news.example"));
    assertThat(SelfControlManager.isCascadeBlockedSitesTightening(curCascade, movedCascade))
        .isTrue();
    assertThat(
            SelfControlManager.isDirectUrlBlocklistTightening(
                curDirect, movedDirect, movedCascade))
        .isTrue();

    // Downgrading adultcdn.example from Cascade -> Direct is loosening
    Set<String> downgradedCascade = new HashSet<>();
    assertThat(SelfControlManager.isCascadeBlockedSitesTightening(curCascade, downgradedCascade))
        .isFalse();

    // Removing news.example from Direct without moving to Cascade is loosening
    assertThat(
            SelfControlManager.isDirectUrlBlocklistTightening(
                curDirect, movedDirect, curCascade))
        .isFalse();

    assertThat(
            SelfControlManager.getBaselinePolicyKeyForAction(
                SelfControlManager.ACTION_TYPE_SET_CASCADE_BLOCKED_SITES, ""))
        .isEqualTo(SelfControlManager.BASELINE_POLICY_URL_BLOCKLIST);
    assertThat(
            SelfControlManager.isActionCriticalForUnlockPause(
                SelfControlManager.ACTION_TYPE_SET_CASCADE_BLOCKED_SITES, ""))
        .isEqualTo(
            SelfControlManager.isActionCriticalForUnlockPause(
                SelfControlManager.ACTION_TYPE_SET_URL_BLOCKLIST, ""));
  }

  @Test
  public void portableWebRules_exportsUnionAndImportsCascadeAndFleeAliases() throws Exception {
    String exported =
        PortableWebRulesHelper.exportToJson(
            "reddit.com\n*",
            "wikipedia.org",
            "badword",
            true,
            true,
            SelfControlManager.YOUTUBE_RESTRICT_OFF,
            "",
            "off",
            "",
            false,
            false,
            false,
            false,
            false,
            "2027-01-01T00:00:00Z",
            true,
            "",
            "",
            "adultcdn.example\nproxy.example\n*");
    org.json.JSONObject expObj = new org.json.JSONObject(exported);
    assertThat(expObj.getInt("schemaVersion")).isEqualTo(1);
    assertThat(expObj.getJSONArray("blockedSites").toString())
        .isEqualTo("[\"*\",\"adultcdn.example\",\"proxy.example\",\"reddit.com\"]");
    assertThat(expObj.getJSONArray("cascadeBlockedSites").toString())
        .isEqualTo("[\"adultcdn.example\",\"proxy.example\"]");

    org.json.JSONObject roundTripped =
        new org.json.JSONObject(
            PortableWebRulesHelper.convertPortableWebRulesToCoreDpcImportJson(exported));
    assertThat(roundTripped.getString("browser_url_blocklist")).isEqualTo("*\nreddit.com");
    assertThat(roundTripped.getString("cascade_blocked_sites"))
        .isEqualTo("adultcdn.example\nproxy.example");

    // Alias 'fleeHosts' imports cleanly and strips duplicates from direct blocklist
    String aliasJson =
        "{"
            + "\"format\":\"coreveto-web-rules\","
            + "\"schemaVersion\":1,"
            + "\"blockedSites\":[\"evil.example\",\"reddit.com\"],"
            + "\"fleeHosts\":[\"evil.example\"]"
            + "}";
    org.json.JSONObject aliasOut =
        new org.json.JSONObject(
            PortableWebRulesHelper.convertPortableWebRulesToCoreDpcImportJson(aliasJson));
    assertThat(aliasOut.getString("browser_url_blocklist")).isEqualTo("reddit.com");
    assertThat(aliasOut.getString("cascade_blocked_sites")).isEqualTo("evil.example");

    // Legacy v1 JSON without cascade/flee keys omits cascade_blocked_sites to preserve local rules
    String legacyJson =
        "{"
            + "\"format\":\"coreveto-web-rules\","
            + "\"schemaVersion\":1,"
            + "\"blockedSites\":[\"reddit.com\"]"
            + "}";
    org.json.JSONObject legacyOut =
        new org.json.JSONObject(
            PortableWebRulesHelper.convertPortableWebRulesToCoreDpcImportJson(legacyJson));
    assertThat(legacyOut.getString("browser_url_blocklist")).isEqualTo("reddit.com");
    assertThat(legacyOut.has("cascade_blocked_sites")).isFalse();
  }
}
