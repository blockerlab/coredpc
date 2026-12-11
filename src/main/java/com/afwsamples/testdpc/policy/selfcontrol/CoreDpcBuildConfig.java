/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.afwsamples.testdpc.policy.selfcontrol;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.TextUtils;

/**
 * Compile-time / manifest-injected build flavor configuration shared across CoreDPC binaries:
 *
 * <ul>
 *   <li>{@link #FLAVOR_DIRECT}: {@code com.blockerlab.coredpc} with GitLab self-updater enabled.
 *   <li>{@link #FLAVOR_FDROID}: {@code com.blockerlab.coredpc} with self-updater disabled for
 *       IzzyOnDroid / F-Droid.
 *   <li>{@link #FLAVOR_LEGACY_BRIDGE}: {@code com.afwsamples.testdpc} transitional bridge APK that
 *       guides existing users through Device Owner transfer to {@code com.blockerlab.coredpc}.
 * </ul>
 */
public final class CoreDpcBuildConfig {

  public static final String LEGACY_PACKAGE_NAME = "com.afwsamples.testdpc";
  public static final String TARGET_PACKAGE_NAME = "com.blockerlab.coredpc";

  public static final String FLAVOR_DIRECT = "direct";
  public static final String FLAVOR_FDROID = "fdroid";
  public static final String FLAVOR_LEGACY_BRIDGE = "legacy_bridge";

  private static final String META_FLAVOR = "coredpc.flavor";
  private static final String META_SELF_UPDATER_ENABLED = "coredpc.self_updater_enabled";
  private static final String META_IS_LEGACY_BRIDGE = "coredpc.is_legacy_bridge";

  private static volatile String sCachedFlavor;
  private static volatile Boolean sCachedSelfUpdaterEnabled;
  private static volatile Boolean sCachedLegacyBridge;

  // Test overrides for unit tests running without an Android PackageManager.
  private static volatile String sTestFlavorOverride;
  private static volatile Boolean sTestSelfUpdaterOverride;
  private static volatile Boolean sTestLegacyBridgeOverride;

  private CoreDpcBuildConfig() {}

  static void setTestOverrides(
      Boolean selfUpdaterEnabled, Boolean isLegacyBridge, String flavor) {
    sTestSelfUpdaterOverride = selfUpdaterEnabled;
    sTestLegacyBridgeOverride = isLegacyBridge;
    sTestFlavorOverride = flavor;
  }

  static void clearTestOverrides() {
    sTestSelfUpdaterOverride = null;
    sTestLegacyBridgeOverride = null;
    sTestFlavorOverride = null;
  }

  private static Bundle readMetaData(Context context) {
    if (context == null) {
      return null;
    }
    try {
      PackageManager pm = context.getPackageManager();
      if (pm == null) {
        return null;
      }
      ApplicationInfo appInfo =
          pm.getApplicationInfo(context.getPackageName(), PackageManager.GET_META_DATA);
      return appInfo != null ? appInfo.metaData : null;
    } catch (Throwable ignored) {
      return null;
    }
  }

  public static String getBuildFlavor(Context context) {
    String override = sTestFlavorOverride;
    if (override != null) {
      return override;
    }
    String cached = sCachedFlavor;
    if (cached != null) {
      return cached;
    }
    String resolved = FLAVOR_DIRECT;
    Bundle meta = readMetaData(context);
    if (meta != null) {
      Object val = meta.get(META_FLAVOR);
      if (val != null) {
        String s = String.valueOf(val).trim();
        if (!TextUtils.isEmpty(s) && !s.startsWith("${")) {
          resolved = s;
        }
      }
    }
    if (context != null && FLAVOR_DIRECT.equals(resolved)) {
      if (isLegacyBridge(context)) {
        resolved = FLAVOR_LEGACY_BRIDGE;
      } else if (!isSelfUpdaterEnabled(context)) {
        resolved = FLAVOR_FDROID;
      }
    }
    if (context != null) {
      sCachedFlavor = resolved;
    }
    return resolved;
  }

  public static boolean isSelfUpdaterEnabled(Context context) {
    Boolean override = sTestSelfUpdaterOverride;
    if (override != null) {
      return override;
    }
    Boolean cached = sCachedSelfUpdaterEnabled;
    if (cached != null) {
      return cached;
    }
    boolean enabled = true;
    Bundle meta = readMetaData(context);
    if (meta != null && meta.containsKey(META_SELF_UPDATER_ENABLED)) {
      Object val = meta.get(META_SELF_UPDATER_ENABLED);
      if (val instanceof Boolean) {
        enabled = (Boolean) val;
      } else if (val != null) {
        String s = String.valueOf(val).trim();
        if (!s.isEmpty() && !s.startsWith("${")) {
          enabled = !"false".equalsIgnoreCase(s);
        }
      }
    }
    if (meta != null && meta.containsKey(META_FLAVOR)) {
      Object flavorVal = meta.get(META_FLAVOR);
      if (flavorVal != null && FLAVOR_FDROID.equalsIgnoreCase(String.valueOf(flavorVal).trim())) {
        enabled = false;
      }
    }
    if (context != null) {
      sCachedSelfUpdaterEnabled = enabled;
    }
    return enabled;
  }

  public static boolean isLegacyBridge(Context context) {
    Boolean override = sTestLegacyBridgeOverride;
    if (override != null) {
      return override;
    }
    Boolean cached = sCachedLegacyBridge;
    if (cached != null) {
      return cached;
    }
    boolean bridge = false;
    Bundle meta = readMetaData(context);
    if (meta != null && meta.containsKey(META_IS_LEGACY_BRIDGE)) {
      Object val = meta.get(META_IS_LEGACY_BRIDGE);
      if (val instanceof Boolean) {
        bridge = (Boolean) val;
      } else if (val != null) {
        String s = String.valueOf(val).trim();
        if (!s.isEmpty() && !s.startsWith("${")) {
          bridge = "true".equalsIgnoreCase(s);
        }
      }
    }
    if (!bridge && context != null) {
      try {
        if (LEGACY_PACKAGE_NAME.equals(context.getPackageName())) {
          bridge = true;
        }
      } catch (Throwable ignored) {
      }
    }
    if (context != null) {
      sCachedLegacyBridge = bridge;
    }
    return bridge;
  }

  public static boolean isFdroidFlavor(Context context) {
    return !isSelfUpdaterEnabled(context) || FLAVOR_FDROID.equals(getBuildFlavor(context));
  }
}
