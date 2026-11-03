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
    indices.add(new PreferenceIndex("protection_preset", context.getString(R.string.self_control_preset_title), fragmentName));
    indices.add(new PreferenceIndex("panic_lock", context.getString(R.string.self_control_panic_lock_title), fragmentName));
    indices.add(new PreferenceIndex("panic_apps", context.getString(R.string.self_control_panic_apps_title), fragmentName));
    indices.add(new PreferenceIndex("install_mode", context.getString(R.string.self_control_install_mode_title), fragmentName));
    indices.add(new PreferenceIndex("suspend_app", context.getString(R.string.self_control_suspend_app_title), fragmentName));
    indices.add(new PreferenceIndex("unsuspend_app", context.getString(R.string.self_control_unsuspend_app_title), fragmentName));
    indices.add(new PreferenceIndex("hide_app", context.getString(R.string.self_control_hide_app_title), fragmentName));
    indices.add(new PreferenceIndex("unhide_app", context.getString(R.string.self_control_unhide_app_title), fragmentName));
    indices.add(new PreferenceIndex("lease", context.getString(R.string.self_control_lease_title), fragmentName));
    indices.add(new PreferenceIndex("schedule_enable", context.getString(R.string.self_control_schedule_enable_title), fragmentName));
    indices.add(new PreferenceIndex("schedule_hours", context.getString(R.string.self_control_schedule_hours_title), fragmentName));
    indices.add(new PreferenceIndex("schedule_apps", context.getString(R.string.self_control_schedule_apps_title), fragmentName));
    indices.add(new PreferenceIndex("named_schedules", context.getString(R.string.self_control_named_schedules_title), fragmentName));
    indices.add(new PreferenceIndex("daily_quotas", context.getString(R.string.self_control_daily_quotas_title), fragmentName));
    indices.add(new PreferenceIndex("browser_blocklist", context.getString(R.string.self_control_browser_blocklist_title), fragmentName));
    indices.add(new PreferenceIndex("browser_doh", context.getString(R.string.self_control_browser_doh_title), fragmentName));
    indices.add(new PreferenceIndex("browser_extensions", context.getString(R.string.self_control_browser_extensions_title), fragmentName));
    indices.add(new PreferenceIndex("private_dns", context.getString(R.string.self_control_dns_title), fragmentName));
    indices.add(new PreferenceIndex("captive_portal_assist", context.getString(R.string.self_control_captive_portal_title), fragmentName));
    indices.add(new PreferenceIndex("accessibility_guard", context.getString(R.string.self_control_accessibility_status_title), fragmentName));
    indices.add(new PreferenceIndex("shorts_reels", context.getString(R.string.self_control_shorts_reels_title), fragmentName));
    indices.add(new PreferenceIndex("telegram_adult_shield", context.getString(R.string.self_control_telegram_shield_title), fragmentName));
    indices.add(new PreferenceIndex("telegram_global_search", context.getString(R.string.self_control_telegram_search_title), fragmentName));
    indices.add(new PreferenceIndex("telegram_whitelist", context.getString(R.string.self_control_telegram_whitelist_title), fragmentName));
    indices.add(new PreferenceIndex("builtin_adult_pack", context.getString(R.string.self_control_builtin_pack_title), fragmentName));
    indices.add(new PreferenceIndex("customize_pack", context.getString(R.string.self_control_pack_customize_title), fragmentName));
    indices.add(new PreferenceIndex("pack_exceptions", context.getString(R.string.self_control_pack_exceptions_title), fragmentName));
    indices.add(new PreferenceIndex("lock_accessibility", context.getString(R.string.self_control_lock_accessibility_title), fragmentName));
    indices.add(new PreferenceIndex("keyword_exempt_apps", context.getString(R.string.self_control_keyword_exempt_title), fragmentName));
    indices.add(new PreferenceIndex("protected_companions", context.getString(R.string.self_control_companion_guardian_title), fragmentName));
    indices.add(new PreferenceIndex("toast_mode", context.getString(R.string.self_control_toast_mode_title), fragmentName));
    indices.add(new PreferenceIndex("blocked_events_log", context.getString(R.string.self_control_blocked_logs_title), fragmentName));
    indices.add(new PreferenceIndex("blocked_keywords", context.getString(R.string.self_control_keywords_title), fragmentName));
    indices.add(new PreferenceIndex("blocked_settings_sections", context.getString(R.string.self_control_settings_sections_title), fragmentName));
    indices.add(new PreferenceIndex("kiosk_apps", context.getString(R.string.self_control_kiosk_apps_title), fragmentName));
    indices.add(new PreferenceIndex("kiosk_start", context.getString(R.string.self_control_kiosk_start_title), fragmentName));
    indices.add(new PreferenceIndex("kiosk_stop", context.getString(R.string.self_control_kiosk_stop_title), fragmentName));
    indices.add(new PreferenceIndex("browser_incognito", context.getString(R.string.self_control_browser_incognito_title), fragmentName));
    indices.add(new PreferenceIndex("browser_safesearch", context.getString(R.string.self_control_browser_safesearch_title), fragmentName));
    indices.add(new PreferenceIndex("browser_history", context.getString(R.string.self_control_browser_history_title), fragmentName));
    indices.add(new PreferenceIndex("smart_webview", context.getString(R.string.self_control_smart_webview_title), fragmentName));
    indices.add(new PreferenceIndex("lock_browser", context.getString(R.string.self_control_lock_browser_title), fragmentName));
    indices.add(new PreferenceIndex("edge_plucky", context.getString(R.string.self_control_edge_plucky_title), fragmentName));
    indices.add(new PreferenceIndex("no_config_date_time", context.getString(R.string.self_control_disallow_set_time_title), fragmentName));
    indices.add(new PreferenceIndex("no_safe_boot", context.getString(R.string.self_control_disallow_safe_boot_title), fragmentName));
    indices.add(new PreferenceIndex("no_install_unknown_sources", context.getString(R.string.self_control_disallow_unknown_sources_title), fragmentName));
    indices.add(new PreferenceIndex("no_control_apps", context.getString(R.string.self_control_disallow_apps_control_title), fragmentName));
    return indices;
  }
}
