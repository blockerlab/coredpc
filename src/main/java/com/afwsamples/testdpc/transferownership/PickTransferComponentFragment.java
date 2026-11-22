/*
 * Copyright (C) 2018 The Android Open Source Project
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

package com.afwsamples.testdpc.transferownership;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Fragment;
import android.app.FragmentManager;
import android.app.admin.DeviceAdminInfo;
import android.app.admin.DeviceAdminReceiver;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build.VERSION_CODES;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.Toast;
import androidx.annotation.Nullable;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@TargetApi(VERSION_CODES.P)
public class PickTransferComponentFragment extends Fragment {

  private static final Set<String> UNSAFE_NON_DPC_PACKAGES =
      new HashSet<>(
          Arrays.asList(
              "com.google.android.gms",
              "com.google.android.gm",
              "com.google.android.apps.adm",
              "com.google.android.apps.work.clouddpc",
              "com.android.settings",
              "com.android.managedprovisioning",
              "com.android.vending"));

  private DevicePolicyManager mDevicePolicyManager;

  @Override
  public void onCreate(@Nullable Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    mDevicePolicyManager =
        (DevicePolicyManager) getActivity().getSystemService(Context.DEVICE_POLICY_SERVICE);
  }

  private boolean isUnsafeTargetPackage(String pkg) {
    if (pkg == null) {
      return true;
    }
    if (pkg.equals(getActivity().getPackageName())) {
      return true;
    }
    if (UNSAFE_NON_DPC_PACKAGES.contains(pkg)) {
      return true;
    }
    return pkg.startsWith("com.android.")
        || pkg.startsWith("android.")
        || pkg.startsWith("com.google.android.gms");
  }

  @Override
  public View onCreateView(
      LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
    final ViewGroup rootView =
        (ViewGroup) inflater.inflate(R.layout.transfer_ownership_dialog, container, false);
    final ListView listView = rootView.findViewById(R.id.list);
    final EditText componentName = rootView.findViewById(R.id.component_name);
    final EditText result = rootView.findViewById(R.id.result);
    final Button transferButton = rootView.findViewById(R.id.transfer_btn);

    final Intent intent = new Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED);
    final List<String> displayItems = new ArrayList<>();
    final List<String> componentValues = new ArrayList<>();
    final PackageManager packageManager = getActivity().getPackageManager();
    final List<ResolveInfo> resolveInfos =
        packageManager.queryBroadcastReceivers(intent, PackageManager.GET_META_DATA);
    for (ResolveInfo resolveInfo : resolveInfos) {
      ActivityInfo activityInfo = resolveInfo.activityInfo;
      if (activityInfo == null) {
        continue;
      }
      String pkg = activityInfo.packageName;
      if (isUnsafeTargetPackage(pkg)) {
        continue;
      }
      // Also skip pre-installed system apps that are not dedicated user-installed DPCs
      if (activityInfo.applicationInfo != null
          && (activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0) {
        continue;
      }
      boolean supportsTransfer = false;
      try {
        DeviceAdminInfo adminInfo = new DeviceAdminInfo(getActivity(), resolveInfo);
        supportsTransfer = adminInfo.supportsTransferOwnership();
      } catch (Exception ignored) {
      }
      String flat = pkg + "/" + activityInfo.name;
      CharSequence appLabel =
          activityInfo.applicationInfo != null
              ? packageManager.getApplicationLabel(activityInfo.applicationInfo)
              : pkg;
      if (supportsTransfer) {
        displayItems.add("✅ " + appLabel + " (Supports Transfer)\n" + flat);
        componentValues.add(flat);
      } else {
        displayItems.add(
            "⚠️ " + appLabel + " (No <support-transfer-ownership/> — Cannot Receive DO)\n" + flat);
        componentValues.add("");
      }
    }

    if (displayItems.isEmpty()) {
      displayItems.add(
          "ℹ️ No compatible third-party DPC apps found on this device.\n"
              + "(System apps like Google Play Services / Gmail are automatically hidden to prevent accidental lockout.)");
      componentValues.add("");
    }

    final ListAdapter adapter =
        new ArrayAdapter<>(getActivity(), android.R.layout.simple_list_item_1, displayItems);
    listView.setAdapter(adapter);
    listView.setOnItemClickListener(
        (adapterView, view1, i, __) -> {
          String val = componentValues.get(i);
          if (val == null || val.isEmpty()) {
            Toast.makeText(
                    getActivity(),
                    "This app does not support Android Enterprise ownership transfer.",
                    Toast.LENGTH_LONG)
                .show();
            return;
          }
          componentName.setText(val);
        });

    transferButton.setOnClickListener(
        view -> {
          Activity activity = getActivity();
          if (activity == null) {
            return;
          }
          if (!canProceedWithTransfer(activity)) {
            Toast.makeText(
                    activity,
                    R.string.self_control_raw_bypass_blocked_toast,
                    Toast.LENGTH_LONG)
                .show();
            return;
          }
          ComponentName target =
              ComponentName.unflattenFromString(componentName.getText().toString().trim());
          if (target == null) {
            result.setText(R.string.transfer_ownership_invalid_target_format);
            return;
          }
          if (isUnsafeTargetPackage(target.getPackageName())) {
            new AlertDialog.Builder(activity)
                .setTitle("Blocked Unsafe Target")
                .setMessage(
                    "Transferring Device Ownership to '"
                        + target.getPackageName()
                        + "' is blocked because it is a system/Google service without a Device Owner management UI, which would permanently lock your device.")
                .setPositiveButton(android.R.string.ok, null)
                .show();
            return;
          }
          if (!targetSupportsTransferOwnership(activity, target)) {
            new AlertDialog.Builder(activity)
                .setTitle("Incompatible Target DPC")
                .setMessage(
                    "The target receiver '"
                        + target.flattenToString()
                        + "' is missing or does not declare <support-transfer-ownership/> in its device admin metadata.")
                .setPositiveButton(android.R.string.ok, null)
                .show();
            return;
          }
          new AlertDialog.Builder(activity)
              .setTitle("Confirm Ownership Transfer")
              .setMessage(
                  "Are you sure you want to transfer Device Owner authority from CoreDPC to:\n\n"
                      + target.flattenToString()
                      + "\n\nCoreDPC will immediately lose Device Owner privileges and the target app will become the sole Device Owner.")
              .setPositiveButton(
                  "Transfer Now",
                  (d, w) -> result.setText(performTransfer(target)))
              .setNegativeButton(android.R.string.cancel, null)
              .show();
        });

    Activity activity = getActivity();
    if (activity != null && !canProceedWithTransfer(activity)) {
      transferButton.setEnabled(false);
      result.setText(R.string.self_control_raw_bypass_blocked_toast);
    }

    return rootView;
  }

  private boolean canProceedWithTransfer(Context context) {
    if (!SelfControlManager.isSelfControlGuardActive(context)
        || SelfControlManager.isTransferOwnershipWindowActive(context)) {
      return true;
    }
    FragmentManager fm = getFragmentManager();
    if (fm != null) {
      int count = fm.getBackStackEntryCount();
      if (count > 0
          && PickTransferComponentFragment.class
              .getName()
              .equals(fm.getBackStackEntryAt(count - 1).getName())) {
        return true;
      }
    }
    return false;
  }

  private boolean targetSupportsTransferOwnership(Context context, ComponentName target) {
    if (context == null || target == null) {
      return false;
    }
    PackageManager pm = context.getPackageManager();
    Intent queryIntent = new Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED);
    queryIntent.setComponent(target);
    List<ResolveInfo> matches =
        pm.queryBroadcastReceivers(queryIntent, PackageManager.GET_META_DATA);
    if (matches == null || matches.isEmpty()) {
      return false;
    }
    for (ResolveInfo info : matches) {
      try {
        DeviceAdminInfo adminInfo = new DeviceAdminInfo(context, info);
        if (adminInfo.supportsTransferOwnership()) {
          return true;
        }
      } catch (Exception ignored) {
      }
    }
    return false;
  }

  private String performTransfer(ComponentName target) {
    Activity activity = getActivity();
    if (activity == null || !canProceedWithTransfer(activity)) {
      return "Blocked by Self-Control guard.";
    }
    if (!targetSupportsTransferOwnership(activity, target)) {
      return "Blocked: target does not support ownership transfer.";
    }
    ComponentName source =
        com.afwsamples.testdpc.DeviceAdminReceiver.getComponentName(activity);
    Log.i(getClass().getName(), "Transferring ownership from " + source + " to target " + target);
    try {
      PersistableBundle persistableBundle = new PersistableBundle();
      persistableBundle.putString("random_key", "random_value");
      mDevicePolicyManager.transferOwnership(source, target, persistableBundle);
      return "Success!";
    } catch (Exception e) {
      Throwable cause = e.getCause();
      if (cause instanceof InvocationTargetException) {
        return getStackTrace(((InvocationTargetException) cause).getTargetException());
      }
      return getStackTrace(cause != null ? cause : e);
    }
  }

  private String getStackTrace(Throwable throwable) {
    if (throwable == null) {
      return "Unknown error";
    }
    StringWriter stringWriter = new StringWriter();
    PrintWriter printWriter = new PrintWriter(stringWriter);
    throwable.printStackTrace(printWriter);
    return stringWriter.toString();
  }
}
