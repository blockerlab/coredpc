package com.afwsamples.testdpc.search;

import android.content.Context;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlFocusFragment;
import java.util.ArrayList;
import java.util.List;

public class SelfControlFocusIndexableFragment extends BaseIndexableFragment {
  public SelfControlFocusIndexableFragment() {
    super(SelfControlFocusFragment.class);
  }

  @Override
  public List<PreferenceIndex> index(Context context) {
    List<PreferenceIndex> indices = new ArrayList<>();
    indices.add(
        new PreferenceIndex(
            "panic_session_pref",
            "Timed App Blocklist / Panic Lock Session (Quick Tile)",
            fragmentName));
    indices.add(
        new PreferenceIndex(
            "config_panic_apps_pref",
            "Choose Distraction Apps to Block (Blocklist)",
            fragmentName));
    indices.add(
        new PreferenceIndex(
            "kiosk_session_pref",
            "Start Strict Kiosk Pinning Session",
            fragmentName));
    indices.add(
        new PreferenceIndex(
            "config_kiosk_apps_pref",
            "Choose ONLY Apps Allowed in Kiosk (Allowlist)",
            fragmentName));
    indices.add(
        new PreferenceIndex(
            "named_schedules",
            "Recurring Time Windows (Bedtime, Work, Study Hours)",
            fragmentName));
    indices.add(
        new PreferenceIndex(
            "daily_quotas",
            "Daily App & Group Quotas (Shared Time Limits)",
            fragmentName));
    return indices;
  }
}
