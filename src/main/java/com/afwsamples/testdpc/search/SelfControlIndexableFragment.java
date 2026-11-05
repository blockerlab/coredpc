package com.afwsamples.testdpc.search;

import android.content.Context;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlFragment;
import java.util.ArrayList;
import java.util.List;

public class SelfControlIndexableFragment extends BaseIndexableFragment {
  public SelfControlIndexableFragment() {
    super(SelfControlFragment.class);
  }

  @Override
  public List<PreferenceIndex> index(Context context) {
    List<PreferenceIndex> indices = new ArrayList<>();
    indices.add(new PreferenceIndex("cooldown_delay_card", context.getString(R.string.self_control_delay_title), fragmentName));
    indices.add(new PreferenceIndex("protection_preset", context.getString(R.string.self_control_preset_title), fragmentName));
    indices.add(new PreferenceIndex("private_dns", "Unified DNS Filtering (DoT & Browser DoH)", fragmentName));
    indices.add(new PreferenceIndex("builtin_content_filter", context.getString(R.string.self_control_builtin_pack_title), fragmentName));
    indices.add(new PreferenceIndex("browser_blocklist", context.getString(R.string.self_control_browser_blocklist_title), fragmentName));
    indices.add(new PreferenceIndex("search_engine_policy", context.getString(R.string.self_control_search_engine_title), fragmentName));
    indices.add(new PreferenceIndex("browser_safe_search", context.getString(R.string.self_control_browser_safesearch_title), fragmentName));
    indices.add(new PreferenceIndex("browser_youtube_restrict", context.getString(R.string.self_control_browser_youtube_restrict_title), fragmentName));
    indices.add(new PreferenceIndex("lock_default_apps", "Lock Default Browser & Link Handlers", fragmentName));
    indices.add(new PreferenceIndex("browser_disable_incognito", context.getString(R.string.self_control_browser_incognito_title), fragmentName));
    indices.add(new PreferenceIndex("browser_lock_history", context.getString(R.string.self_control_browser_history_title), fragmentName));
    indices.add(new PreferenceIndex("smart_webview_enforcement", context.getString(R.string.self_control_smart_webview_title), fragmentName));
    indices.add(new PreferenceIndex("block_unmanaged_browsers", context.getString(R.string.self_control_block_unmanaged_browsers_title), fragmentName));
    indices.add(new PreferenceIndex("browser_extensions", context.getString(R.string.self_control_browser_extensions_title), fragmentName));
    indices.add(new PreferenceIndex("block_in_app_browsers", context.getString(R.string.self_control_block_in_app_browsers_title), fragmentName));
    indices.add(new PreferenceIndex("install_mode", context.getString(R.string.self_control_install_mode_title), fragmentName));
    indices.add(new PreferenceIndex("manage_suspended_apps", context.getString(R.string.self_control_manage_suspended_title), fragmentName));
    indices.add(new PreferenceIndex("manage_hidden_apps", context.getString(R.string.self_control_manage_hidden_title), fragmentName));
    indices.add(new PreferenceIndex("protected_companions", context.getString(R.string.self_control_companion_guardian_title), fragmentName));
    indices.add(new PreferenceIndex("accessibility_guard", context.getString(R.string.self_control_accessibility_status_title), fragmentName));
    indices.add(new PreferenceIndex("lock_accessibility", context.getString(R.string.self_control_lock_accessibility_title), fragmentName));
    indices.add(new PreferenceIndex("blocked_keywords", context.getString(R.string.self_control_keywords_title), fragmentName));
    indices.add(new PreferenceIndex("keyword_exempt_apps", context.getString(R.string.self_control_keyword_exempt_title), fragmentName));
    indices.add(new PreferenceIndex("blocked_events_log", "Block Action Feedback & Audit Log", fragmentName));
    indices.add(new PreferenceIndex("vpn_security_guard", context.getString(R.string.self_control_vpn_guard_title), fragmentName));
    indices.add(new PreferenceIndex("no_config_date_time", context.getString(R.string.self_control_disallow_set_time_title), fragmentName));
    indices.add(new PreferenceIndex("no_control_apps", context.getString(R.string.self_control_disallow_apps_control_title), fragmentName));
    indices.add(new PreferenceIndex("no_safe_boot", context.getString(R.string.self_control_disallow_safe_boot_title), fragmentName));
    indices.add(new PreferenceIndex("no_install_unknown_sources", context.getString(R.string.self_control_disallow_unknown_sources_title), fragmentName));
    indices.add(new PreferenceIndex("blocked_settings_sections", context.getString(R.string.self_control_settings_sections_title), fragmentName));
    indices.add(new PreferenceIndex("no_network_reset", context.getString(R.string.self_control_disallow_network_reset_title), fragmentName));
    indices.add(new PreferenceIndex("no_config_tethering", context.getString(R.string.self_control_disallow_tethering_title), fragmentName));
    indices.add(new PreferenceIndex("captive_portal_assist", context.getString(R.string.self_control_captive_portal_title), fragmentName));
    return indices;
  }
}
