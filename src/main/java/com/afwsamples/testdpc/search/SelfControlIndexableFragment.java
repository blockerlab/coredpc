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
    indices.add(new PreferenceIndex("lock_default_apps", "Default Browser, Launcher & App Locks", fragmentName));
    indices.add(new PreferenceIndex("browser_disable_incognito", context.getString(R.string.self_control_browser_incognito_title), fragmentName));
    indices.add(new PreferenceIndex("browser_lock_history", context.getString(R.string.self_control_browser_history_title), fragmentName));
    indices.add(new PreferenceIndex("browser_extensions", context.getString(R.string.self_control_browser_extensions_title), fragmentName));
    indices.add(new PreferenceIndex("app_shield_hub", "App Shield & Trusted Apps (Per-App Tiers, Mini-Browsers & Exempt Apps)", fragmentName));
    indices.add(new PreferenceIndex("keyword_exempt_apps", "Built-in Pack Exceptions (Allowed Sites & Words)", fragmentName));
    indices.add(new PreferenceIndex("whitelist_center", "Allowed Websites, Pages & Ignored Words", fragmentName));
    indices.add(new PreferenceIndex("install_mode", context.getString(R.string.self_control_install_mode_title), fragmentName));
    indices.add(new PreferenceIndex("manage_suspended_apps", context.getString(R.string.self_control_manage_suspended_title), fragmentName));
    indices.add(new PreferenceIndex("manage_hidden_apps", context.getString(R.string.self_control_manage_hidden_title), fragmentName));
    indices.add(new PreferenceIndex("protected_companions", context.getString(R.string.self_control_companion_guardian_title), fragmentName));
    indices.add(new PreferenceIndex("accessibility_guard", "Accessibility Guard & Special App Access", fragmentName));
    indices.add(new PreferenceIndex("blocked_keywords", "Custom Blocked Websites & On-Screen Keywords", fragmentName));
    indices.add(new PreferenceIndex("blocked_events_log", "Block Action Feedback & Blocked Events Audit Log", fragmentName));
    indices.add(new PreferenceIndex("vpn_security_guard", context.getString(R.string.self_control_vpn_guard_title), fragmentName));
    indices.add(new PreferenceIndex("no_config_date_time", context.getString(R.string.self_control_disallow_set_time_title), fragmentName));
    indices.add(new PreferenceIndex("no_control_apps", context.getString(R.string.self_control_disallow_apps_control_title), fragmentName));
    indices.add(new PreferenceIndex("no_safe_boot", context.getString(R.string.self_control_disallow_safe_boot_title), fragmentName));
    indices.add(new PreferenceIndex("no_install_unknown_sources", context.getString(R.string.self_control_disallow_unknown_sources_title), fragmentName));
    indices.add(new PreferenceIndex("no_config_default_apps", "OS Lock: Prevent Changing Default Apps (Android 14+)", fragmentName));
    indices.add(new PreferenceIndex("no_user_switch", "OS Lock: Prevent User Account Switching", fragmentName));
    indices.add(new PreferenceIndex("no_add_private_profile", "OS Lock: Block Android Private Space (Android 15+)", fragmentName));
    indices.add(new PreferenceIndex("blocked_settings_sections", "Settings Screen Blocker (Accessibility Guard)", fragmentName));
    indices.add(new PreferenceIndex("custom_element_blocker", context.getString(R.string.self_control_custom_elements_title), fragmentName));
    indices.add(new PreferenceIndex("orange_trap_box", "Orange Trap Box, Red Shield Box & Block Page Escalating Delay", fragmentName));
    indices.add(new PreferenceIndex("no_network_reset", context.getString(R.string.self_control_disallow_network_reset_title), fragmentName));
    indices.add(new PreferenceIndex("no_config_tethering", context.getString(R.string.self_control_disallow_tethering_title), fragmentName));
    indices.add(new PreferenceIndex("no_add_user", context.getString(R.string.self_control_disallow_add_user_title), fragmentName));
    indices.add(new PreferenceIndex("no_add_managed_profile", context.getString(R.string.self_control_disallow_add_managed_profile_title), fragmentName));
    indices.add(new PreferenceIndex("onboarding_wizard", "App Tour & Starter Setup Wizard", fragmentName));
    return indices;
  }
}
