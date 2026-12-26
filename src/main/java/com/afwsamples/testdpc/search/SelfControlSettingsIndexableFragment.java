package com.afwsamples.testdpc.search;

import android.content.Context;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlSettingsFragment;
import java.util.ArrayList;
import java.util.List;

public class SelfControlSettingsIndexableFragment extends BaseIndexableFragment {
  public SelfControlSettingsIndexableFragment() {
    super(SelfControlSettingsFragment.class);
  }

  @Override
  public List<PreferenceIndex> index(Context context) {
    List<PreferenceIndex> indices = new ArrayList<>();
    indices.add(new PreferenceIndex("management_mode_status", "System Permissions & Authority Health", fragmentName));
    indices.add(new PreferenceIndex("cooldown_delay_card", context.getString(R.string.self_control_delay_title), fragmentName));
    indices.add(new PreferenceIndex("unlock_pause", "Unlock Pause & Reminder Note (0s–60s)", fragmentName));
    indices.add(new PreferenceIndex("instant_tightening", context.getString(R.string.self_control_instant_tightening_title), fragmentName));
    indices.add(new PreferenceIndex("baseline_floor", context.getString(R.string.self_control_baseline_floor_title), fragmentName));
    indices.add(new PreferenceIndex("toast_mode", context.getString(R.string.self_control_toast_mode_title), fragmentName));
    indices.add(new PreferenceIndex("block_page_delay", "Mandatory Block Page Wait Delay (Escalating)", fragmentName));
    indices.add(new PreferenceIndex("baseline_policies", context.getString(R.string.self_control_baseline_policies_title), fragmentName));
    indices.add(new PreferenceIndex("google_drive_link", "Backup, Export & Import Configuration (Auto-Sync & Drive)", fragmentName));
    indices.add(new PreferenceIndex("partner_passcode", context.getString(R.string.self_control_passcode_title), fragmentName));
    indices.add(new PreferenceIndex("accountability_alerts", "Accountability Partner Alerts (ntfy / Webhook)", fragmentName));
    indices.add(new PreferenceIndex("emergency_reset", "Reset, Unenroll & Transfer Ownership", fragmentName));
    indices.add(new PreferenceIndex("no_debugging_features", context.getString(R.string.self_control_disallow_debugging_title), fragmentName));
    indices.add(new PreferenceIndex("no_factory_reset", context.getString(R.string.self_control_disallow_factory_reset_title), fragmentName));
    indices.add(new PreferenceIndex("frp_policy", context.getString(R.string.self_control_frp_policy_title), fragmentName));
    indices.add(new PreferenceIndex("pref_github_repo_slug", "App Updates & GitLab Releases", fragmentName));
    return indices;
  }
}
