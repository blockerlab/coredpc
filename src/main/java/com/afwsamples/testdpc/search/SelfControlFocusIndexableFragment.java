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
            context.getString(R.string.self_control_panic_lock_title),
            fragmentName));
    indices.add(
        new PreferenceIndex(
            "config_panic_apps_pref",
            "Apps Blocked During Lockdown",
            fragmentName));
    indices.add(
        new PreferenceIndex(
            "kiosk_session_pref",
            "Start Deep-Focus Kiosk Session",
            fragmentName));
    indices.add(
        new PreferenceIndex(
            "config_kiosk_apps_pref",
            "Apps Allowed in Kiosk Mode",
            fragmentName));
    indices.add(
        new PreferenceIndex(
            "named_schedules",
            context.getString(R.string.self_control_named_schedules_title),
            fragmentName));
    indices.add(
        new PreferenceIndex(
            "daily_quotas",
            context.getString(R.string.self_control_daily_quotas_title),
            fragmentName));
    return indices;
  }
}
