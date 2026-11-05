package com.afwsamples.testdpc.search;

import com.afwsamples.testdpc.common.BaseSearchablePolicyPreferenceFragment;
import java.util.ArrayList;
import java.util.List;

/**
 * Stores all the indexable fragments for BlockerDPC.
 *
 * <p>To index a newly added fragment, make the fragment extend
 * {@link BaseSearchablePolicyPreferenceFragment} and add it to this class.
 */
public class IndexableFragments {
  private static final List<BaseIndexableFragment> sIndexableFragments = new ArrayList<>();

  static {
    sIndexableFragments.add(new SelfControlIndexableFragment());
    sIndexableFragments.add(new SelfControlFocusIndexableFragment());
    sIndexableFragments.add(new SelfControlSettingsIndexableFragment());
  }

  public static List<BaseIndexableFragment> values() {
    return new ArrayList<>(sIndexableFragments);
  }
}
