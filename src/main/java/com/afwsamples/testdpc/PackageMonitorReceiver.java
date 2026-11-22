package com.afwsamples.testdpc;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.text.TextUtils;
import androidx.core.app.NotificationCompat;
import com.afwsamples.testdpc.common.NotificationUtil;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager;

public class PackageMonitorReceiver extends BroadcastReceiver {
  private static final String TAG = "PackageMonitorReceiver";
  private static final int PACKAGE_CHANGED_NOTIIFICATION_ID = 34857;

  @Override
  public void onReceive(Context context, Intent intent) {
    if (context == null || intent == null) {
      return;
    }
    String action = intent.getAction();
    if (action == null) {
      return;
    }
    Context appContext =
        context.getApplicationContext() != null ? context.getApplicationContext() : context;
    if (Intent.ACTION_PACKAGE_REPLACED.equals(action)) {
      String updated = getPackageNameFromIntent(intent);
      if (!TextUtils.isEmpty(updated)) {
        SelfControlManager.onProtectedPackageUpdated(appContext, updated);
      }
      SelfControlManager.applyBrowserAndWebViewPolicies(appContext);
      SelfControlManager.reconcileUnmanagedBrowsers(appContext);
      SelfControlManager.reconcileSmartInstallPackages(appContext);
      return;
    }
    if (!Intent.ACTION_PACKAGE_ADDED.equals(action)
        && !Intent.ACTION_PACKAGE_REMOVED.equals(action)) {
      return;
    }
    String packageName = getPackageNameFromIntent(intent);
    if (TextUtils.isEmpty(packageName)) {
      return;
    }
    boolean replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false);
    if (replacing) {
      return;
    }
    if (Intent.ACTION_PACKAGE_ADDED.equals(action)) {
      SelfControlManager.onNewPackageInstalled(appContext, packageName);
    } else if (Intent.ACTION_PACKAGE_REMOVED.equals(action)) {
      SelfControlManager.applyBrowserAndWebViewPolicies(appContext);
      SelfControlManager.reconcileUnmanagedBrowsers(appContext);
      SelfControlManager.reconcileSmartInstallPackages(appContext);
    }
    // Suppress developer diagnostic "package changed/added" notifications from status bar
  }

  private String getPackageNameFromIntent(Intent intent) {
    if (intent.getData() == null) {
      return null;
    }
    return intent.getData().getSchemeSpecificPart();
  }

  private String buildNotificationText(Context context, String pkgName, String action) {
    int res =
        Intent.ACTION_PACKAGE_ADDED.equals(action)
            ? R.string.package_added_notification_text
            : R.string.package_removed_notification_text;
    return context.getString(res, pkgName);
  }
}
