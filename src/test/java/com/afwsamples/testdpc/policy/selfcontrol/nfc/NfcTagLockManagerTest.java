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

import static com.google.common.truth.Truth.assertThat;

import com.afwsamples.testdpc.policy.selfcontrol.nfc.NfcTagLockManager.RegisteredNfcTag;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class NfcTagLockManagerTest {

  @Test
  public void hashTagUid_isDeterministicAndRejectsNullOrEmpty() {
    assertThat(NfcTagLockManager.hashTagUid(null)).isNull();
    assertThat(NfcTagLockManager.hashTagUid(new byte[0])).isNull();

    String h1 = NfcTagLockManager.hashTagUid(new byte[] {0x04, 0x1A, 0x2B, 0x3C});
    String h2 = NfcTagLockManager.hashTagUid(new byte[] {0x04, 0x1A, 0x2B, 0x3C});
    String h3 = NfcTagLockManager.hashTagUid(new byte[] {0x04, 0x1A, 0x2B, 0x3D});

    assertThat(h1).isNotNull();
    assertThat(h1).hasLength(64);
    assertThat(h1).isEqualTo(h2);
    assertThat(h1).isNotEqualTo(h3);
    assertThat(h1).isEqualTo(h1.toLowerCase());
  }

  @Test
  public void serializeAndParseTags_roundTripsDeduplicatesAndFiltersInvalid() {
    String hashA = NfcTagLockManager.hashTagUid(new byte[] {1, 2, 3, 4});
    String hashB = NfcTagLockManager.hashTagUid(new byte[] {5, 6, 7, 8});

    RegisteredNfcTag t1 = new RegisteredNfcTag("t1", " Fridge Sticker ", hashA, 100L);
    RegisteredNfcTag t1Dup = new RegisteredNfcTag("t1_dup", "Duplicate", hashA, 200L);
    RegisteredNfcTag t2 = new RegisteredNfcTag("t2", "", hashB, 300L);
    RegisteredNfcTag invalid = new RegisteredNfcTag("bad", "Bad", "not-a-hash", 400L);

    String json = NfcTagLockManager.serializeTags(Arrays.asList(t1, t1Dup, t2, invalid));
    List<RegisteredNfcTag> parsed = NfcTagLockManager.parseTagsJson(json);

    assertThat(parsed).hasSize(2);
    assertThat(parsed.get(0).id).isEqualTo("t1");
    assertThat(parsed.get(0).label).isEqualTo("Fridge Sticker");
    assertThat(parsed.get(0).uidSha256).isEqualTo(hashA);
    assertThat(parsed.get(0).addedAtMillis).isEqualTo(100L);
    assertThat(parsed.get(1).id).isEqualTo("t2");
    assertThat(parsed.get(1).label).isEqualTo("NFC Tag");
    assertThat(parsed.get(1).uidSha256).isEqualTo(hashB);

    assertThat(NfcTagLockManager.parseTagsJson("")).isEmpty();
    assertThat(NfcTagLockManager.parseTagsJson("{}")).isEmpty();
  }

  @Test
  public void findMatchingTag_matchesExactHashCaseInsensitively() {
    String hashA = NfcTagLockManager.hashTagUid(new byte[] {9, 8, 7, 6});
    String hashOther = NfcTagLockManager.hashTagUid(new byte[] {1, 1, 1, 1});
    List<RegisteredNfcTag> tags =
        Collections.singletonList(new RegisteredNfcTag("t1", "Desk", hashA, 50L));

    assertThat(NfcTagLockManager.findMatchingTag(tags, hashA.toUpperCase())).isNotNull();
    assertThat(NfcTagLockManager.findMatchingTag(tags, hashA).label).isEqualTo("Desk");
    assertThat(NfcTagLockManager.findMatchingTag(tags, hashOther)).isNull();
    assertThat(NfcTagLockManager.findMatchingTag(tags, null)).isNull();
    assertThat(NfcTagLockManager.findMatchingTag(tags, "")).isNull();
  }

  @Test
  public void canModifyTagsNow_blocksWhenAnyNfcLockIsActive() {
    assertThat(NfcTagLockManager.canModifyTagsNow(false, false)).isTrue();
    assertThat(NfcTagLockManager.canModifyTagsNow(true, false)).isFalse();
    assertThat(NfcTagLockManager.canModifyTagsNow(false, true)).isFalse();
    assertThat(NfcTagLockManager.canModifyTagsNow(true, true)).isFalse();
  }

  @Test
  public void addOrUpdateAndRemoveTag_workCleanly() {
    String hashA = NfcTagLockManager.hashTagUid(new byte[] {10, 20, 30, 40});
    String hashB = NfcTagLockManager.hashTagUid(new byte[] {50, 60, 70, 80});

    List<RegisteredNfcTag> list =
        NfcTagLockManager.addOrUpdateTag(Collections.emptyList(), "Fridge", hashA, 1000L);
    assertThat(list).hasSize(1);
    String firstId = list.get(0).id;

    // Renaming same UID updates in place without duplicating
    list = NfcTagLockManager.addOrUpdateTag(list, "Kitchen Fridge", hashA, 2000L);
    assertThat(list).hasSize(1);
    assertThat(list.get(0).id).isEqualTo(firstId);
    assertThat(list.get(0).label).isEqualTo("Kitchen Fridge");

    // Adding a second tag appends
    list = NfcTagLockManager.addOrUpdateTag(list, "Car Key", hashB, 3000L);
    assertThat(list).hasSize(2);

    // Invalid hash is ignored
    list = NfcTagLockManager.addOrUpdateTag(list, "Bad", "xyz", 4000L);
    assertThat(list).hasSize(2);

    // Remove by id
    list = NfcTagLockManager.removeTagById(list, firstId);
    assertThat(list).hasSize(1);
    assertThat(list.get(0).label).isEqualTo("Car Key");
  }
}
