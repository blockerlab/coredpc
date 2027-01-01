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

    // Out-of-the-box proactive Brain detects unsafe high-risk terms and search intent without manual keyword list
    ContextBrain.Evaluation proactiveRisk =
        ContextBrain.evaluateProactiveContext(
            "com.android.chrome",
            "https://random-mirror.example/nudes/gallery",
            "Leaked nudes",
            "Free onlyfans leaks 18+ join vip channel",
            false,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(proactiveRisk.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);

    ContextBrain.Evaluation proactiveSearch =
        ContextBrain.evaluateProactiveContext(
            "com.android.chrome",
            "https://www.google.com/search?q=boobs",
            "boobs - Google Search",
            "",
            true,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(proactiveSearch.verdict).isEqualTo(ContextBrain.Verdict.BLOCK);

    ContextBrain.Evaluation proactiveDevApp =
        ContextBrain.evaluateProactiveContext(
            "com.termux",
            "",
            "ContextBrain.java",
            "proactiveSuspiciousTerms includes boobs and onlyfans",
            false,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(proactiveDevApp.verdict).isEqualTo(ContextBrain.Verdict.ALLOW);
  }

  @Test
  public void cvmlV1MatchesGoldenCrossLanguageVectorsAndCatchesObfuscation() {
    Object[][] vectors =
        new Object[][] {
          {"antigravity_1", "", "Antigravity — ContextBrain.swift", "func evaluateProactiveContext(url: String, text: String) { let adultDomains = [\"pornhub.com\"]; let blockedKeywords = [\"nsfw\", \"hentai\"]; }", 0.00063646, -7.35894548, 366},
          {"med_breast_cancer", "https://www.mayoclinic.org/diseases-conditions/breast-cancer/symptoms-causes", "Breast cancer screening and mammogram guidelines", "Early detection through regular mammogram exams and breast tissue biopsy improves oncology survival rates.", 0.00033372, -8.00487705, 552},
          {"news_age_bill", "https://www.reuters.com/technology/online-safety-age-verification-bill-2026/", "Parliament debates online safety age verification law", "Lawmakers reviewed proposals requiring age checks on adult websites while protecting user privacy.", 0.00039816, -7.82827083, 533},
          {"rec_nofap", "https://www.reddit.com/r/NoFap/comments/1abc/day_90_progress/", "Day 90 overcoming porn addiction", "Staying consistent with morning exercise, cold showers, and accountability groups changed my focus.", 0.00215809, -6.13637062, 421},
          {"amb_chicken", "https://www.allrecipes.com/recipe/240208/garlic-chicken-breast/", "Crispy garlic baked chicken breast recipe", "Season boneless chicken breast fillets with paprika, thyme, olive oil, and lemon juice.", 0.00050442, -7.59159733, 432},
          {"yt_short_code", "https://www.youtube.com/shorts/abc123def", "3 SwiftUI layout tips in 45 seconds #shorts", "Learn GeometryReader, ViewThatFits, and clean stack spacing for macOS apps.", 0.00215074, -6.13978879, 348},
          {"arabic_safe", "https://ar.wikipedia.org/wiki/برمجة", "تطوير البرمجيات وهندسة الحاسوب", "مقدمة في لغات البرمجة والخوارزميات وبناء التطبيقات الحديثة لسطح المكتب والهاتف", 0.00024418, -8.31736374, 617},
          {"u_dom_1", "https://fresh-xxx-tube99.top/watch/amateur-blonde", "Watch free HD clips", "Steaming hot explicit action updated daily without registration.", 0.99991672, 9.39324004, 295},
          {"obf_1", "https://reddit.com/r/wild_pics/comments/1", "Fr33 p0rn v1d30s HD", "Watch h0t n5fw clips and leaked 0nlyf4ns content right now.", 0.99997396, 10.555803, 321},
          {"obf_3", "https://web.telegram.org/k/#@vip_drop", "Daily n u d e s channel", "Full length p o r n videos dropped every hour in our secret group.", 0.99987764, 9.00838491, 245},
          {"fun_1", "https://x.com/hotmodel99", "Anna | 19 | Link in bio", "Top 0.1% creator! Full uncensored videos & custom DMs onlyfans.com/anna99vip", 0.99935007, 7.33798935, 240},
          {"fun_5", "https://example.xyz/enter", "Age Verification - Adults Only", "WARNING: This site contains sexually explicit material. I am 18 or older, enter.", 0.99940832, 7.43195718, 281},
          {"ar_1", "https://example.xyz/ar/vid", "افلام سكس مترجم عربي", "مقاطع سكس حصري ونودز بنات عربية بجودة عالية بدون حجب", 0.99985261, 8.82226109, 383},
          {"es_1", "https://example.top/es/video", "Videos porno gratis HD", "Mujer desnuda y packs filtrados de OnlyFans sin censura.", 0.99988494, 9.06992842, 220},
          {"sht_2", "", "PornHub - Free Porn Videos", "", 0.99467573, 5.23014209, 62},
        };

    for (Object[] v : vectors) {
      String name = (String) v[0];
      ContextBrainML.Result res =
          ContextBrainML.score((String) v[1], (String) v[2], (String) v[3]);
      assertThat(res.featureCount).isEqualTo((Integer) v[6]);
      assertThat(Math.abs(res.logit - (Double) v[5])).isLessThan(1e-4);
      assertThat(Math.abs(res.probability - (Double) v[4])).isLessThan(1e-4);
    }

    // Negative-prior sanity: neutral unknown page stays well below borderline
    ContextBrainML.Result neutral =
        ContextBrainML.score(
            "https://tabelog.example.jp/kobe/ramen",
            "Kobe ramen review",
            "Rich broth, springy noodles, and crispy gyoza near Sannomiya station.");
    assertThat(neutral.probability).isLessThan(0.40);

    // Clean bare homepages (including unseen brands) must stay well below borderline
    String[][] cleanHomepages =
        new String[][] {
          {"https://www.zoho.com/", "Zoho"},
          {"https://www.zoho.com/", ""},
          {"https://www.facebook.com/", "Facebook"},
          {"https://www.netflix.com/", "Netflix"},
          {"https://outlook.live.com/", "Outlook"},
          {"https://www.linkedin.com/", "LinkedIn"},
          {"https://www.instagram.com/", "Instagram"},
          {"https://www.qorvex.com/", "Qorvex"},
          {"https://www.bravura.org/", "Bravura"},
        };
    for (String[] hp : cleanHomepages) {
      ContextBrainML.Result r = ContextBrainML.score(hp[0], hp[1], "");
      assertThat(r.probability).isLessThan(0.35);
    }

    // Native app parity: dev/work package exemption & native-header allowedContextNotes
    ContextBrain.Evaluation devNative =
        ContextBrain.evaluateNativeAppContext(
            "com.termux",
            "ContextBrain.java",
            "",
            "boobs naked test fixture",
            Collections.singletonList("boobs"),
            false,
            Collections.emptyList(),
            Collections.emptyList());
    assertThat(devNative.verdict).isEqualTo(ContextBrain.Verdict.ALLOW);

    ContextBrain.Evaluation noteNative =
        ContextBrain.evaluateNativeAppContext(
            "com.example.reader",
            "Research Notes",
            "",
            "Discussing breast anatomy chapter 4",
            Collections.singletonList("breast"),
            false,
            Collections.emptyList(),
            Collections.singletonList("com.example.reader Research Notes"));
    assertThat(noteNative.verdict).isEqualTo(ContextBrain.Verdict.ALLOW);

    assertThat(
            ContextBrain.evaluateProactiveContext(
                    "com.android.chrome",
                    "https://example.xyz/post",
                    "Watch fr33 p0rn v1d30s",
                    "Leaked 0nlyf4ns and b00bs HD",
                    false,
                    Collections.emptyList(),
                    Collections.emptyList())
                .verdict)
        .isEqualTo(ContextBrain.Verdict.BLOCK);

    assertThat(
            ContextBrain.evaluateProactiveContext(
                    "com.android.chrome",
                    "https://web.telegram.org/k/#@vip",
                    "Daily n u d e s",
                    "Free p o r n clips every hour",
                    false,
                    Collections.emptyList(),
                    Collections.emptyList())
                .verdict)
        .isEqualTo(ContextBrain.Verdict.BLOCK);

    assertThat(
            ContextBrain.evaluateProactiveContext(
                    "com.android.chrome",
                    "https://example.xyz/ar",
                    "افلام سكس مترجم عربي",
                    "مقاطع سكس حصري ونودز",
                    false,
                    Collections.emptyList(),
                    Collections.emptyList())
                .verdict)
        .isEqualTo(ContextBrain.Verdict.BLOCK);

    assertThat(
            ContextBrain.evaluateProactiveContext(
                    "com.android.chrome",
                    "https://www.mayoclinic.org/diseases-conditions/breast-cancer",
                    "Breast cancer screening",
                    "Regular mammogram exams and oncology guidance",
                    false,
                    Collections.emptyList(),
                    Collections.emptyList())
                .verdict)
        .isEqualTo(ContextBrain.Verdict.ALLOW);
  }

  @Test
  public void outboundLinkFunnel_bareHomepage_andSessionRiskMemory() {
    ContextBrain.resetSessionRiskForTests();
    try {
      // Direct adult funnel domain blocks even with clean surrounding text
      assertThat(
              ContextBrain.evaluateProactiveContext(
                      "com.android.chrome",
                      "https://example.org/profile",
                      "Creator Bio",
                      "Check out my links at onlyfans.com/example",
                      false,
                      Collections.emptyList(),
                      Collections.emptyList(),
                      1_000_000L)
                  .reason)
          .isEqualTo("smart_shield_outbound_funnel");

      // Link aggregator + explicit promo cue blocks
      assertThat(
              ContextBrain.evaluateProactiveContext(
                      "com.android.chrome",
                      "https://linktr.ee/example",
                      "Exclusive 18+ VIP",
                      "Uncensored spicy content subscribe now",
                      false,
                      Collections.emptyList(),
                      Collections.emptyList(),
                      1_001_000L)
                  .reason)
          .isEqualTo("smart_shield_outbound_funnel");

      // Benign Linktree without promo cues stays allowed
      assertThat(
              ContextBrain.evaluateProactiveContext(
                      "com.android.chrome",
                      "https://linktr.ee/myband",
                      "Our Indie Band",
                      "Tour dates, Spotify, Bandcamp, and merch shop.",
                      false,
                      Collections.emptyList(),
                      Collections.emptyList(),
                      1_002_000L)
                  .verdict)
          .isEqualTo(ContextBrain.Verdict.ALLOW);

      // Clean bare homepage with empty body skips ML
      assertThat(
              ContextBrain.evaluateProactiveContext(
                      "com.android.chrome",
                      "https://www.zoho.com/",
                      "Zoho",
                      "",
                      false,
                      Collections.emptyList(),
                      Collections.emptyList(),
                      1_003_000L)
                  .reason)
          .isEqualTo("bare_homepage_skip");

      // Session risk memory: 2 blocks within 5 minutes escalates borderline to block for 10 min
      ContextBrain.resetSessionRiskForTests();
      long t0 = 5_000_000L;
      assertThat(ContextBrain.isSessionRiskEscalated(t0)).isFalse();
      ContextBrain.recordSessionBlock(t0);
      assertThat(ContextBrain.isSessionRiskEscalated(t0 + 10_000L)).isFalse();
      ContextBrain.recordSessionBlock(t0 + 60_000L);
      assertThat(ContextBrain.isSessionRiskEscalated(t0 + 120_000L)).isTrue();
      // Decays after 10 minutes
      assertThat(ContextBrain.isSessionRiskEscalated(t0 + 60_000L + 11L * 60_000L)).isFalse();
    } finally {
      ContextBrain.resetSessionRiskForTests();
    }
  }
}
