/*
 * Copyright (C) 2015 The Android Open Source Project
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

package com.afwsamples.testdpc;

import android.Manifest;
import android.R.id;
import android.app.Fragment;
import android.app.FragmentManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Build;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.afwsamples.testdpc.common.DumpableActivity;
import com.afwsamples.testdpc.common.OnBackPressedHandler;
import com.afwsamples.testdpc.policy.PolicyManagementFragment;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlDashboardFragment;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlFocusFragment;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlFragment;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager;
import com.afwsamples.testdpc.search.PolicySearchFragment;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.Arrays;

/**
 * An entry activity that shows a profile setup fragment if the app is not a profile or device
 * owner. Otherwise, a policy management fragment is shown.
 */
public class PolicyManagementActivity extends DumpableActivity
    implements FragmentManager.OnBackStackChangedListener {

  private static final String TAG = PolicyManagementActivity.class.getSimpleName();

  public static final String EXTRA_QUICK_ACTION = "com.afwsamples.testdpc.EXTRA_QUICK_ACTION";
  public static final String QUICK_ACTION_OPEN_SHIELDS = "open_shields";
  public static final String QUICK_ACTION_OPEN_FOCUS = "open_focus";
  public static final String QUICK_ACTION_OPEN_PICKER = "open_picker";
  public static final String QUICK_ACTION_OPEN_LOG = "open_log";
  public static final String QUICK_ACTION_OPEN_MIGRATION = "open_migration";
  public static final String QUICK_ACTION_OPEN_POST_MIGRATION = "open_post_migration";
  public static final String QUICK_ACTION_OPEN_APP_INBOX = "open_app_inbox";

  private static final String ACTION_SHORTCUT_PICK_ELEMENT =
      "com.afwsamples.testdpc.SHORTCUT_PICK_ELEMENT";
  private static final String ACTION_SHORTCUT_QUICK_FOCUS =
      "com.afwsamples.testdpc.SHORTCUT_QUICK_FOCUS";
  private static final String ACTION_SHORTCUT_BLOCKED_LOG =
      "com.afwsamples.testdpc.SHORTCUT_BLOCKED_LOG";

  private static final int TAB_HOME = 0;
  private static final int TAB_SHIELDS = 1;
  private static final int TAB_FOCUS = 2;

  private static final String CMD_LOCK_TASK_MODE = "lock-task-mode";
  private static final String LOCK_MODE_ACTION_START = "start";
  private static final String LOCK_MODE_ACTION_STATUS = "status";
  private static final String LOCK_MODE_ACTION_STOP = "stop";

  private static final String PREF_NOTIFICATION_PERMISSION_ASKED =
      "pref_notification_permission_asked";

  private boolean mLockTaskMode;
  private boolean mAskedNotificationPermissionThisSession;
  private boolean mIsBankingSafeLaunchTrampoline;
  private boolean mSkipNextResumeSetup;
  private View mTabStrip;
  private TextView mTabHome;
  private TextView mTabPolicies;
  private TextView mTabFocus;
  private int mCurrentTab = TAB_HOME;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    if (handleBankingSafeLaunchIntentIfPresent(getIntent(), true)) {
      mIsBankingSafeLaunchTrampoline = true;
      return;
    }
    setContentView(R.layout.activity_main);

    mTabStrip = findViewById(R.id.main_tab_strip);
    mTabHome = (TextView) findViewById(R.id.tab_home);
    mTabPolicies = (TextView) findViewById(R.id.tab_policies);
    mTabFocus = (TextView) findViewById(R.id.tab_focus);

    if (mTabHome != null) {
      mTabHome.setOnClickListener(v -> switchToHomeTab());
    }
    if (mTabPolicies != null) {
      mTabPolicies.setOnClickListener(v -> switchToPoliciesTab());
    }
    if (mTabFocus != null) {
      mTabFocus.setOnClickListener(v -> switchToFocusTab());
    }

    if (savedInstanceState == null) {
      mCurrentTab = TAB_HOME;
      getFragmentManager()
          .beginTransaction()
          .add(
              R.id.container,
              new SelfControlDashboardFragment(),
              SelfControlDashboardFragment.FRAGMENT_TAG)
          .commit();
      updateTabIndicators();
    }
    getFragmentManager().addOnBackStackChangedListener(this);
    registerDynamicShortcuts();
  }

  private void registerDynamicShortcuts() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) {
      return;
    }
    try {
      ShortcutManager sm = getSystemService(ShortcutManager.class);
      if (sm == null) {
        return;
      }
      ShortcutInfo pickShortcut =
          new ShortcutInfo.Builder(this, "pick_element")
              .setShortLabel(getString(R.string.self_control_shortcut_pick_short))
              .setLongLabel(getString(R.string.self_control_shortcut_pick_long))
              .setIcon(Icon.createWithResource(this, android.R.drawable.ic_menu_crop))
              .setIntent(
                  new Intent(ACTION_SHORTCUT_PICK_ELEMENT)
                      .setClassName(getPackageName(), PolicyManagementActivity.class.getName()))
              .build();
      ShortcutInfo focusShortcut =
          new ShortcutInfo.Builder(this, "quick_focus")
              .setShortLabel(getString(R.string.self_control_shortcut_focus_short))
              .setLongLabel(getString(R.string.self_control_shortcut_focus_long))
              .setIcon(Icon.createWithResource(this, android.R.drawable.ic_lock_idle_lock))
              .setIntent(
                  new Intent(ACTION_SHORTCUT_QUICK_FOCUS)
                      .setClassName(getPackageName(), PolicyManagementActivity.class.getName()))
              .build();
      ShortcutInfo logShortcut =
          new ShortcutInfo.Builder(this, "blocked_log")
              .setShortLabel(getString(R.string.self_control_shortcut_log_short))
              .setLongLabel(getString(R.string.self_control_shortcut_log_long))
              .setIcon(Icon.createWithResource(this, android.R.drawable.ic_menu_recent_history))
              .setIntent(
                  new Intent(ACTION_SHORTCUT_BLOCKED_LOG)
                      .setClassName(getPackageName(), PolicyManagementActivity.class.getName()))
              .build();
      sm.setDynamicShortcuts(Arrays.asList(pickShortcut, focusShortcut, logShortcut));
    } catch (Throwable t) {
      Log.w(TAG, "Failed registering dynamic app shortcuts", t);
    }
  }

  public void switchToHomeTab() {
    while (getFragmentManager().getBackStackEntryCount() > 0) {
      getFragmentManager().popBackStackImmediate();
    }
    if (mCurrentTab == TAB_HOME
        && getFragmentManager().findFragmentById(R.id.container)
            instanceof SelfControlDashboardFragment) {
      updateTabIndicators();
      return;
    }
    mCurrentTab = TAB_HOME;
    updateTabIndicators();
    getFragmentManager()
        .beginTransaction()
        .replace(
            R.id.container,
            new SelfControlDashboardFragment(),
            SelfControlDashboardFragment.FRAGMENT_TAG)
        .commit();
  }

  public void switchToPoliciesTab() {
    while (getFragmentManager().getBackStackEntryCount() > 0) {
      getFragmentManager().popBackStackImmediate();
    }
    if (mCurrentTab == TAB_SHIELDS
        && getFragmentManager().findFragmentById(R.id.container) instanceof SelfControlFragment) {
      updateTabIndicators();
      return;
    }
    mCurrentTab = TAB_SHIELDS;
    updateTabIndicators();
    getFragmentManager()
        .beginTransaction()
        .replace(R.id.container, new SelfControlFragment(), SelfControlFragment.FRAGMENT_TAG)
        .commit();
  }

  public void switchToFocusTab() {
    while (getFragmentManager().getBackStackEntryCount() > 0) {
      getFragmentManager().popBackStackImmediate();
    }
    if (mCurrentTab == TAB_FOCUS
        && getFragmentManager().findFragmentById(R.id.container)
            instanceof SelfControlFocusFragment) {
      updateTabIndicators();
      return;
    }
    mCurrentTab = TAB_FOCUS;
    updateTabIndicators();
    getFragmentManager()
        .beginTransaction()
        .replace(
            R.id.container,
            new SelfControlFocusFragment(),
            SelfControlFocusFragment.FRAGMENT_TAG)
        .commit();
  }

  private void updateTabIndicators() {
    if (mTabPolicies == null || mTabFocus == null) {
      return;
    }
    applyTabStyle(mTabHome, mCurrentTab == TAB_HOME);
    applyTabStyle(mTabPolicies, mCurrentTab == TAB_SHIELDS);
    applyTabStyle(mTabFocus, mCurrentTab == TAB_FOCUS);
  }

  private static void applyTabStyle(TextView tab, boolean active) {
    if (tab == null) {
      return;
    }
    tab.setTextColor(active ? Color.WHITE : Color.parseColor("#B3FFFFFF"));
    tab.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
  }

  public void openElementPickerFromAnywhere() {
    switchToPoliciesTab();
    getFragmentManager().executePendingTransactions();
    Fragment f = getFragmentManager().findFragmentById(R.id.container);
    if (f instanceof SelfControlFragment) {
      ((SelfControlFragment) f).openCustomElementPickerFromUi();
    }
  }

  public void openBlockedLogFromAnywhere() {
    switchToPoliciesTab();
    getFragmentManager().executePendingTransactions();
    Fragment f = getFragmentManager().findFragmentById(R.id.container);
    if (f instanceof SelfControlFragment) {
      ((SelfControlFragment) f).openBlockedAuditLog();
    }
  }

  @Override
  public boolean onCreateOptionsMenu(Menu menu) {
    MenuItem searchItem = menu.add(Menu.NONE, R.id.action_show_search, Menu.NONE, R.string.menu_search_title);
    searchItem.setIcon(R.drawable.ic_search);
    searchItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);

    MenuItem settingsItem = menu.add(Menu.NONE, 9999, Menu.NONE, "Settings");
    settingsItem.setIcon(R.drawable.ic_settings_gear);
    settingsItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
    return true;
  }

  @Override
  public boolean onPrepareOptionsMenu(Menu menu) {
    Fragment currFragment = getFragmentManager().findFragmentById(R.id.container);
    boolean isSearching = currFragment instanceof com.afwsamples.testdpc.search.PolicySearchFragment;
    MenuItem searchItem = menu.findItem(R.id.action_show_search);
    if (searchItem != null) {
      searchItem.setVisible(!isSearching);
    }
    MenuItem settingsItem = menu.findItem(9999);
    if (settingsItem != null) {
      boolean isAlreadyInSettings =
          currFragment instanceof com.afwsamples.testdpc.policy.selfcontrol.SelfControlSettingsFragment;
      settingsItem.setVisible(!isAlreadyInSettings && !isSearching);
    }
    return super.onPrepareOptionsMenu(menu);
  }

  @Override
  public boolean onMenuItemSelected(int featureId, MenuItem item) {
    int itemId = item.getItemId();
    if (itemId == id.home) {
      getFragmentManager().popBackStack();
      return true;
    } else if (itemId == R.id.action_show_search) {
      Fragment currFragment = getFragmentManager().findFragmentById(R.id.container);
      if (!(currFragment instanceof com.afwsamples.testdpc.search.PolicySearchFragment)) {
        getFragmentManager()
            .beginTransaction()
            .addToBackStack("search")
            .replace(R.id.container, com.afwsamples.testdpc.search.PolicySearchFragment.newInstance())
            .commit();
      }
      return true;
    } else if (itemId == 9999) {
      Fragment currFragment = getFragmentManager().findFragmentById(R.id.container);
      if (!(currFragment instanceof com.afwsamples.testdpc.policy.selfcontrol.SelfControlSettingsFragment)) {
        getFragmentManager()
            .beginTransaction()
            .addToBackStack(com.afwsamples.testdpc.policy.selfcontrol.SelfControlSettingsFragment.FRAGMENT_TAG)
            .replace(R.id.container, new com.afwsamples.testdpc.policy.selfcontrol.SelfControlSettingsFragment())
            .commit();
      }
      return true;
    }
    return false;
  }

  private boolean handleBankingSafeLaunchIntentIfPresent(Intent intent, boolean finishAfterLaunch) {
    if (intent == null
        || !SelfControlManager.ACTION_BANKING_SAFE_LAUNCH.equals(intent.getAction())) {
      return false;
    }
    String pkg = intent.getStringExtra(SelfControlManager.EXTRA_BANKING_SAFE_LAUNCH_PKG);
    intent.setAction(null);
    intent.removeExtra(SelfControlManager.EXTRA_BANKING_SAFE_LAUNCH_PKG);
    boolean started = SelfControlManager.launchBankingAppSafelyAsync(this, pkg, finishAfterLaunch);
    if (!started && finishAfterLaunch) {
      finish();
    }
    return true;
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    if (handleBankingSafeLaunchIntentIfPresent(intent, mIsBankingSafeLaunchTrampoline)) {
      mSkipNextResumeSetup = true;
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (mIsBankingSafeLaunchTrampoline) {
      return;
    }
    if (mSkipNextResumeSetup) {
      mSkipNextResumeSetup = false;
      return;
    }

    Intent intent = getIntent();
    if (intent != null) {
      String lockModeCommand = intent.getStringExtra(CMD_LOCK_TASK_MODE);
      if (lockModeCommand != null) {
        intent.removeExtra(CMD_LOCK_TASK_MODE);
        boolean isInternalCaller = getPackageName().equals(getCallingPackage());
        boolean blockedByKiosk =
            LOCK_MODE_ACTION_STOP.equals(lockModeCommand)
                && SelfControlManager.isKioskSessionActive(this);
        if (!blockedByKiosk
            && (isInternalCaller || !SelfControlManager.isSelfControlGuardActive(this))) {
          setLockTaskMode(lockModeCommand);
        } else {
          Log.w(TAG, "Blocked guarded/external CMD_LOCK_TASK_MODE: " + lockModeCommand);
        }
      }
      if (intent.getBooleanExtra(SelfControlManager.EXTRA_OPEN_CUSTOM_ELEMENT_REVIEW, false)) {
        intent.removeExtra(SelfControlManager.EXTRA_OPEN_CUSTOM_ELEMENT_REVIEW);
        switchToPoliciesTab();
        getFragmentManager().executePendingTransactions();
        Fragment f = getFragmentManager().findFragmentById(R.id.container);
        if (f instanceof SelfControlFragment) {
          ((SelfControlFragment) f).openLastCapturedElementReviewIfPresent();
        }
      } else {
        handleQuickActionsFromIntent(intent);
      }
    }

    askNotificationPermission();
  }

  private void handleQuickActionsFromIntent(Intent intent) {
    String action = intent.getAction();
    String quickExtra = intent.getStringExtra(EXTRA_QUICK_ACTION);
    if (ACTION_SHORTCUT_PICK_ELEMENT.equals(action) || QUICK_ACTION_OPEN_PICKER.equals(quickExtra)) {
      intent.setAction(null);
      intent.removeExtra(EXTRA_QUICK_ACTION);
      openElementPickerFromAnywhere();
    } else if (ACTION_SHORTCUT_QUICK_FOCUS.equals(action) || QUICK_ACTION_OPEN_FOCUS.equals(quickExtra)) {
      intent.setAction(null);
      intent.removeExtra(EXTRA_QUICK_ACTION);
      switchToFocusTab();
    } else if (ACTION_SHORTCUT_BLOCKED_LOG.equals(action) || QUICK_ACTION_OPEN_LOG.equals(quickExtra)) {
      intent.setAction(null);
      intent.removeExtra(EXTRA_QUICK_ACTION);
      openBlockedLogFromAnywhere();
    } else if (QUICK_ACTION_OPEN_SHIELDS.equals(quickExtra)) {
      intent.removeExtra(EXTRA_QUICK_ACTION);
      switchToPoliciesTab();
    } else if (QUICK_ACTION_OPEN_MIGRATION.equals(quickExtra)) {
      intent.removeExtra(EXTRA_QUICK_ACTION);
      switchToHomeTab();
      getFragmentManager().executePendingTransactions();
      Fragment f = getFragmentManager().findFragmentById(R.id.container);
      if (f instanceof SelfControlDashboardFragment) {
        ((SelfControlDashboardFragment) f).openMigrationWizardFromIntent();
      }
    } else if (QUICK_ACTION_OPEN_POST_MIGRATION.equals(quickExtra)) {
      intent.removeExtra(EXTRA_QUICK_ACTION);
      switchToHomeTab();
      getFragmentManager().executePendingTransactions();
      Fragment f = getFragmentManager().findFragmentById(R.id.container);
      if (f instanceof SelfControlDashboardFragment) {
        ((SelfControlDashboardFragment) f).openPostMigrationChecklistFromIntent();
      }
    } else if (QUICK_ACTION_OPEN_APP_INBOX.equals(quickExtra)) {
      intent.removeExtra(EXTRA_QUICK_ACTION);
      switchToHomeTab();
      getFragmentManager().executePendingTransactions();
      Fragment f = getFragmentManager().findFragmentById(R.id.container);
      Runnable onDone =
          f instanceof SelfControlDashboardFragment
              ? ((SelfControlDashboardFragment) f)::refreshAllCards
              : null;
      SelfControlFragment.showAppInboxDialog(this, onDone);
    }
  }

  @Override
  public void onBackStackChanged() {
    int count = getFragmentManager().getBackStackEntryCount();
    // Show the up button in actionbar if back stack has any entry.
    if (getActionBar() != null) {
      getActionBar().setDisplayHomeAsUpEnabled(count > 0);
    }
    if (mTabStrip != null) {
      mTabStrip.setVisibility(count > 0 ? View.GONE : View.VISIBLE);
    }
    if (count == 0) {
      Fragment curr = getFragmentManager().findFragmentById(R.id.container);
      if (curr instanceof SelfControlFocusFragment) {
        mCurrentTab = TAB_FOCUS;
      } else if (curr instanceof SelfControlFragment) {
        mCurrentTab = TAB_SHIELDS;
      } else {
        mCurrentTab = TAB_HOME;
      }
      updateTabIndicators();
    }
    invalidateOptionsMenu();
  }

  @Override
  public void onBackPressed() {
    Fragment currFragment = getFragmentManager().findFragmentById(R.id.container);
    boolean onBackPressHandled = false;
    if (currFragment != null && currFragment instanceof OnBackPressedHandler) {
      onBackPressHandled = ((OnBackPressedHandler) currFragment).onBackPressed();
    }
    if (!onBackPressHandled) {
      if (getFragmentManager().getBackStackEntryCount() > 0) {
        getFragmentManager().popBackStack();
      } else {
        super.onBackPressed();
      }
    }
  }

  @Override
  public void onDestroy() {
    super.onDestroy();
    getFragmentManager().removeOnBackStackChangedListener(this);
  }

  @Override
  public void dump(String prefix, FileDescriptor fd, PrintWriter pw, String[] args) {
    if (args != null && args.length > 0 && args[0].equals(CMD_LOCK_TASK_MODE)) {
      String action = args.length == 1 ? LOCK_MODE_ACTION_STATUS : args[1];
      switch (action) {
        case LOCK_MODE_ACTION_START:
          pw.println("Starting lock-task mode");
          startLockTaskMode();
          break;
        case LOCK_MODE_ACTION_STOP:
          pw.println("Stopping lock-task mode");
          stopLockTaskMode();
          break;
        case LOCK_MODE_ACTION_STATUS:
          dumpLockModeStatus(pw);
          break;
        default:
          pw.printf("Invalid lock-task mode action: %s\n", action);
      }
      return;
    }
    pw.print(prefix);
    dumpLockModeStatus(pw);

    super.dump(prefix, fd, pw, args);
  }

  private void startLockTaskMode() {
    if (mLockTaskMode) Log.w(TAG, "startLockTaskMode(): mLockTaskMode already true");
    mLockTaskMode = true;

    Log.i(TAG, "startLockTaskMode(): calling Activity.startLockTask()");
    startLockTask();
  }

  private void stopLockTaskMode() {
    if (!shouldAllowStopLockTask(SelfControlManager.isKioskSessionActive(this))) {
      Log.w(TAG, "stopLockTaskMode(): blocked while SelfControl Kiosk session is active");
      return;
    }
    if (!mLockTaskMode) Log.w(TAG, "startLockTaskMode(): mLockTaskMode already false");
    mLockTaskMode = false;

    Log.i(TAG, "stopLockTaskMode(): calling Activity.stopLockTask()");
    stopLockTask();
  }

  public static boolean shouldAllowStopLockTask(boolean isKioskSessionActive) {
    return !isKioskSessionActive;
  }

  private void dumpLockModeStatus(PrintWriter pw) {
    pw.printf("lock-task mode: %b\n", mLockTaskMode);
  }

  private void setLockTaskMode(String action) {
    switch (action) {
      case LOCK_MODE_ACTION_START:
        startLockTaskMode();
        break;
      case LOCK_MODE_ACTION_STOP:
        stopLockTaskMode();
        break;
      case LOCK_MODE_ACTION_STATUS:
        Log.d(TAG, "lock-task mode status: " + mLockTaskMode);
        break;
      default:
        Log.e(TAG, "invalid lock-task action: " + action);
    }
  }

  private void askNotificationPermission() {
    // This is only necessary for API level >= 33 (TIRAMISU)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
          == PackageManager.PERMISSION_GRANTED) {
        Log.d(TAG, "Notification permission granted");
      } else if (!mAskedNotificationPermissionThisSession) {
        mAskedNotificationPermissionThisSession = true;
        android.content.SharedPreferences prefs =
            getSharedPreferences("policy_management_ui_prefs", MODE_PRIVATE);
        if (prefs.getBoolean(PREF_NOTIFICATION_PERMISSION_ASKED, false)) {
          return;
        }
        prefs.edit().putBoolean(PREF_NOTIFICATION_PERMISSION_ASKED, true).apply();
        Log.w(TAG, "Notification permission missing; requesting once");
        ActivityCompat.requestPermissions(
            this, new String[] {Manifest.permission.POST_NOTIFICATIONS}, 101);
      }
    }
  }
}
