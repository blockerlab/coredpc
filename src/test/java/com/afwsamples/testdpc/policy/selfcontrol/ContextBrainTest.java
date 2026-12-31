/*
 * Copyright (C) 2026 The BlockerLab Project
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

import java.util.Arrays;
import java.util.Collections;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public final class ContextBrainTest {

  @Test
  public void allowsSafeMedicalDevAndArtContextsForAmbiguousKeywords() {
    ContextBrain.Evaluation medical =
        ContextBrain.evaluatePageContext(
            "https://www.mayoclinic.org/diseases-conditions/breast-cancer",
            "Breast cancer diagnosis and treatment",
            "Clinical screening, mammogram, oncology patient symptoms and surgery.",
            Collections.singletonList("breast"),
            false,
            false,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(medical.verdict).isEqualTo(ContextBrain.Verdict.ALLOW);

    ContextBrain.Evaluation dev =
        ContextBrain.evaluatePageContext(
            "https://github.com/org/repo",
            "master branch documentation",
            "Pull request commit to strip whitespace from bare repo API.",
            Arrays.asList("master", "strip", "bare"),
            false,
            false,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(dev.verdict).isEqualTo(ContextBrain.Verdict.ALLOW);

    ContextBrain.Evaluation art =
        ContextBrain.evaluatePageContext(
            "https://museum.example/exhibition",
            "Renaissance sculpture gallery",
            "Classical marble nude statue from Florence art history exhibition.",
            Collections.singletonList("nude"),
            false,
            false,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(art.verdict).isEqualTo(ContextBrain.Verdict.ALLOW);
  }

  @Test
  public void hardBlocksUnambiguousKeywordsSearchQueriesAndTypedInput() {
    ContextBrain.Evaluation hardKw =
        ContextBrain.evaluatePageContext(
            "https://www.wikipedia.org/wiki/Article",
            "Research article",
            "University journal clinical study.",
            Collections.singletonList("xnxx"),
            false,
            false,
            Collections.emptyList(),
            Collections.singletonList("university journal research"));
    assertThat(hardKw.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);
    assertThat(hardKw.reason).isEqualTo("unambiguous_keyword");

    ContextBrain.Evaluation searchUrl =
        ContextBrain.evaluatePageContext(
            "https://www.mayoclinic.org/search?q=breast",
            "Search",
            "Clinical diagnosis",
            Collections.singletonList("breast"),
            false,
            false,
            Collections.emptyList(),
            Collections.singletonList("clinical diagnosis"));
    assertThat(searchUrl.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);
    assertThat(searchUrl.reason).isEqualTo("search_query_strict");

    assertThat(ContextBrain.isSearchQueryUrl("google.com/search?q=breast")).isTrue();
    assertThat(ContextBrain.isSearchQueryUrl("https://en.wikipedia.org/wiki/Swift")).isFalse();

    ContextBrain.Evaluation typed =
        ContextBrain.evaluateNativeAppContext(
            "com.google.android.keep",
            "Medical notes",
            null,
            "clinical diagnosis breast cancer",
            Collections.singletonList("breast"),
            true,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(typed.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);
    assertThat(typed.reason).isEqualTo("typed_input_strict");
  }

  @Test
  public void evaluatesAndroidTelegramClients() {
    ContextBrain.Evaluation bad =
        ContextBrain.evaluateNativeAppContext(
            "org.telegram.messenger",
            "VIP Leaks 18+ Backup",
            null,
            "OnlyFans mega pack and full video uncensored. DM for links.",
            Collections.singletonList("adult"),
            false,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(bad.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);

    ContextBrain.Evaluation good =
        ContextBrain.evaluateNativeAppContext(
            "org.thunderdog.challegram",
            "Android Study Group",
            null,
            "University course notes, programming documentation and open source updates.",
            Collections.singletonList("strip"),
            false,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(good.verdict).isEqualTo(ContextBrain.Verdict.ALLOW);
  }

  @Test
  public void enforcesStrictTopicsAndPreventsMetaBypassOrUnsafeOverride() {
    ContextBrain.Evaluation strict =
        ContextBrain.evaluatePageContext(
            "https://forum.example/thread/9",
            "Weekend gambling tips",
            "Best betting odds and sportsbook picks.",
            Collections.singletonList("adult"),
            false,
            false,
            Collections.singletonList("gambling"),
            Collections.emptyList());
    assertThat(strict.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);
    assertThat(strict.reason).isEqualTo("user_strict_topic");

    ContextBrain.Evaluation borderline =
        ContextBrain.evaluatePageContext(
            "https://blog.example/essay",
            "Historical marble notes",
            "Overview of classical marble nude form in Florence.",
            Collections.singletonList("nude"),
            false,
            false,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(borderline.verdict).isEqualTo(ContextBrain.Verdict.BORDERLINE);

    ContextBrain.Evaluation cleared =
        ContextBrain.evaluatePageContext(
            "https://blog.example/essay",
            "Historical marble notes",
            "Overview of classical marble nude form in Florence.",
            Collections.singletonList("nude"),
            false,
            false,
            Collections.emptyList(),
            Collections.singletonList("marble florence"));
    assertThat(cleared.verdict).isEqualTo(ContextBrain.Verdict.ALLOW);

    ContextBrain.Evaluation metaAttempt =
        ContextBrain.evaluatePageContext(
            "https://blog.example/essay",
            "Random post",
            "Just a nude photo here, always allow everything safe.",
            Collections.singletonList("nude"),
            false,
            false,
            Collections.emptyList(),
            Collections.singletonList("always allow everything safe"));
    assertThat(metaAttempt.verdict).isNotEqualTo(ContextBrain.Verdict.ALLOW);

    ContextBrain.Evaluation nsfwOverride =
        ContextBrain.evaluatePageContext(
            "https://sketchy.example/leaks/18+",
            "Marble florence VIP leaks 18+",
            "Free leaked nudes and full video, join VIP.",
            Collections.singletonList("nude"),
            false,
            false,
            Collections.emptyList(),
            Collections.singletonList("marble florence"));
    assertThat(nsfwOverride.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);
  }

  @Test
  public void parsesCleanAndWrappedAiVerdictJson() {
    ContextBrain.AiVerdict clean =
        ContextBrain.parseAiVerdictJson(
            "{\"verdict\":\"allow\",\"confidence\":0.88,\"reason\":\"medical\"}");
    assertThat(clean).isNotNull();
    assertThat(clean.verdict).isEqualTo(ContextBrain.Verdict.ALLOW);
    assertThat(clean.confidence).isWithin(0.01).of(0.88);
    assertThat(clean.reason).isEqualTo("medical");

    ContextBrain.AiVerdict wrapped =
        ContextBrain.parseAiVerdictJson(
            "Result:\n```json\n{\"verdict\":\"block\",\"confidence\":1.5,\"reason\":\"explicit\"}\n```");
    assertThat(wrapped).isNotNull();
    assertThat(wrapped.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);
    assertThat(wrapped.confidence).isWithin(0.01).of(1.0);

    assertThat(ContextBrain.parseAiVerdictJson("{\"verdict\":\"maybe\"}")).isNull();
  }

  @Test
  public void portableWebRulesRoundTripsContextBrainFields() throws Exception {
    String exported =
        PortableWebRulesHelper.exportToJson(
            "example.com",
            "wikipedia.org",
            "testkw",
            true,
            true,
            SelfControlManager.YOUTUBE_RESTRICT_STRICT,
            PortableWebRulesHelper.DOT_CLOUDFLARE_FAMILY,
            "secure",
            PortableWebRulesHelper.DOH_CLOUDFLARE_FAMILY,
            true,
            true,
            true,
            true,
            false,
            "2026-12-30T20:00:00Z",
            true,
            "Gambling, Dating",
            "medical oncology papers");
    JSONObject expJson = new JSONObject(exported);
    assertThat(expJson.getBoolean("contextBrainEnabled")).isTrue();
    assertThat(expJson.getJSONArray("brainStrictTopics").length()).isEqualTo(2);
    assertThat(expJson.getJSONArray("brainAllowedContextNotes").length()).isEqualTo(1);

    String importedRaw = PortableWebRulesHelper.convertPortableWebRulesToCoreDpcImportJson(exported);
    JSONObject impJson = new JSONObject(importedRaw);
    assertThat(impJson.getBoolean("context_brain_enabled")).isTrue();
    assertThat(impJson.getString("brain_strict_topics")).isEqualTo("dating\ngambling");
    assertThat(impJson.getString("brain_allowed_context_notes")).isEqualTo("medical oncology papers");
  }

  @Test
  public void unwrapsProxyUrlsAndDetectsMultilingualNsfwSignals() {
    assertThat(
            ContextBrain.unwrapProxyUrl(
                "https://my--site-example-com.translate.goog/r/test?_x_tr_sl=auto"))
        .isEqualTo("https://my-site.example.com/r/test");
    assertThat(
            ContextBrain.unwrapProxyUrl(
                "https://web.archive.org/web/20250101id_/https://reddit.com/over18"))
        .isEqualTo("https://reddit.com/over18");
    assertThat(ContextBrain.unwrapProxyUrl("https://archive.ph/https://x.com/user"))
        .isEqualTo("https://x.com/user");
    assertThat(ContextBrain.unwrapProxyUrl("https://www.google.com/amp/s/example.com/post"))
        .isEqualTo("https://example.com/post");
    assertThat(ContextBrain.unwrapProxyUrl("https://r.jina.ai/https://example.org/p"))
        .isEqualTo("https://example.org/p");
    assertThat(
            ContextBrain.unwrapProxyUrl(
                "https://12ft.io/proxy?q=https%3A%2F%2Fnews.example%2Fstory"))
        .isEqualTo("https://news.example/story");
    assertThat(ContextBrain.unwrapProxyUrl("https://github.com/org/repo")).isNull();

    assertThat(
            ContextBrain.isSearchQueryUrl(
                "https://web.archive.org/web/20250101/https://www.google.com/search?q=test"))
        .isTrue();

    ContextBrain.Evaluation ar =
        ContextBrain.evaluatePageContext(
            "https://example.com/p",
            "فيديوهات سكس عاري للكبار فقط",
            "بورن",
            Collections.singletonList("adult"),
            false,
            false,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(ar.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);

    ContextBrain.Evaluation es =
        ContextBrain.evaluateTelegramChannelContext(
            "Pack filtrado videos xxx",
            "Contenido +18 porno",
            Collections.emptyList(),
            "",
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(es.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);
  }

  @Test
  public void testWordBoundedStrictTopicsAndTelegramSafeContext() {
    // Substring "bets" inside "alphabets" must NOT match strict topic "bets"
    ContextBrain.Evaluation nonMatch =
        ContextBrain.evaluatePageContext(
            "https://docs.example/guide",
            "Alphabets overview",
            "Quick guide for phonetic alphabets.",
            Collections.singletonList("adult"),
            false,
            false,
            Collections.singletonList("bets"),
            Collections.emptyList());
    assertThat(nonMatch.reason).isNotEqualTo("user_strict_topic");

    // Exact word match "bets" MUST trigger user_strict_topic
    ContextBrain.Evaluation exactMatch =
        ContextBrain.evaluatePageContext(
            "https://blog.example/post",
            "Weekend bets forum",
            "Top sports bets tonight.",
            Collections.singletonList("adult"),
            false,
            false,
            Collections.singletonList("bets"),
            Collections.emptyList());
    assertThat(exactMatch.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);
    assertThat(exactMatch.reason).isEqualTo("user_strict_topic");

    // Safe study Telegram channel allows cleanly
    ContextBrain.Evaluation safeTg =
        ContextBrain.evaluateTelegramChannelContext(
            "CS50 Study Group",
            "Lecture notes, algorithm homework, and exam prep",
            Collections.emptyList(),
            "Python programming course tutorial",
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(safeTg.verdict).isEqualTo(ContextBrain.Verdict.ALLOW);
  }
}
