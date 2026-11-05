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
    indices.add(new PreferenceIndex("instant_tightening", context.getString(R.string.self_control_instant_tightening_title), fragmentName));
    indices.add(new PreferenceIndex("lease", context.getString(R.string.self_control_lease_title), fragmentName));
    indices.add(new PreferenceIndex("baseline_floor", context.getString(R.string.self_control_baseline_floor_title), fragmentName));
    indices.add(new PreferenceIndex("baseline_policies", context.getString(R.string.self_control_baseline_policies_title), fragmentName));
    indices.add(new PreferenceIndex("google_drive_link", "Backup, Export & Import Configuration", fragmentName));
    indices.add(new PreferenceIndex("partner_passcode", context.getString(R.string.self_control_passcode_title), fragmentName));
    indices.add(new PreferenceIndex("transfer_ownership", context.getString(R.string.self_control_transfer_ownership_title), fragmentName));
    indices.add(new PreferenceIndex("remove_device_owner", "Revoke Admin Privileges & Unenroll", fragmentName));
    indices.add(new PreferenceIndex("emergency_reset", context.getString(R.string.self_control_emergency_reset_title), fragmentName));
    indices.add(new PreferenceIndex("no_debugging_features", context.getString(R.string.self_control_disallow_debugging_title), fragmentName));
    indices.add(new PreferenceIndex("no_factory_reset", context.getString(R.string.self_control_disallow_factory_reset_title), fragmentName));
    indices.add(new PreferenceIndex("frp_policy", context.getString(R.string.self_control_frp_policy_title), fragmentName));
    indices.add(new PreferenceIndex("pref_github_repo_slug", "App Updates & GitHub Releases", fragmentName));
    return indices;
  }
}
