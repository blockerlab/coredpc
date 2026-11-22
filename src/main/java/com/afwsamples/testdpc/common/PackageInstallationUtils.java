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

package com.afwsamples.testdpc.common;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageInstaller;
import android.os.Build;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicInteger;

/** Utility class for various operations necessary to package installation. */
public class PackageInstallationUtils {

  public static final String ACTION_INSTALL_COMPLETE = "com.afwsamples.testdpc.INSTALL_COMPLETE";
  private static final String ACTION_UNINSTALL_COMPLETE =
      "com.afwsamples.testdpc.UNINSTALL_COMPLETE";

  public static boolean installPackage(Context context, InputStream in, String packageName)
      throws IOException {
    installPackageReturningSessionId(context, in, packageName, null);
    return true;
  }

  /**
   * Streams an APK into a {@link PackageInstaller} session and commits it, returning the session ID.
   *
   * <p>If {@code outSessionId} is non-null, it is populated with the created session ID prior to
   * {@link PackageInstaller.Session#commit(IntentSender)} so broadcast receivers can match
   * {@link PackageInstaller#EXTRA_SESSION_ID} race-free.
   */
  public static int installPackageReturningSessionId(
      Context context, InputStream in, String packageName, AtomicInteger outSessionId)
      throws IOException {
    final PackageInstaller packageInstaller = context.getPackageManager().getPackageInstaller();
    final PackageInstaller.SessionParams params =
        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
    params.setAppPackageName(packageName);
    final int sessionId = packageInstaller.createSession(params);
    if (outSessionId != null) {
      outSessionId.set(sessionId);
    }
    PackageInstaller.Session session = null;
    OutputStream out = null;
    boolean committed = false;
    try {
      session = packageInstaller.openSession(sessionId);
      out = session.openWrite("TestDPC", 0, -1);
      final byte[] buffer = new byte[65536];
      int c;
      while ((c = in.read(buffer)) != -1) {
        out.write(buffer, 0, c);
      }
      session.fsync(out);
      out.close();
      out = null;
      in.close();
      session.commit(createInstallIntentSender(context, sessionId));
      committed = true;
      return sessionId;
    } finally {
      if (out != null) {
        try {
          out.close();
        } catch (IOException ignored) {
        }
      }
      if (!committed) {
        if (session != null) {
          try {
            session.abandon();
          } catch (Exception ignored) {
          }
        } else {
          try {
            packageInstaller.abandonSession(sessionId);
          } catch (Exception ignored) {
          }
        }
      }
      if (session != null) {
        session.close();
      }
    }
  }

  public static void uninstallPackage(Context context, String packageName) {
    final PackageInstaller packageInstaller = context.getPackageManager().getPackageInstaller();
    packageInstaller.uninstall(packageName, createUninstallIntentSender(context, packageName));
  }

  private static IntentSender createInstallIntentSender(Context context, int sessionId) {
    final Intent intent = new Intent(ACTION_INSTALL_COMPLETE);
    intent.setPackage(context.getPackageName());
    final int flags =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            ? (PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
            : PendingIntent.FLAG_UPDATE_CURRENT;
    final PendingIntent pendingIntent =
        PendingIntent.getBroadcast(context, sessionId, intent, flags);
    return pendingIntent.getIntentSender();
  }

  private static IntentSender createUninstallIntentSender(Context context, String packageName) {
    final Intent intent = new Intent(ACTION_UNINSTALL_COMPLETE);
    intent.setPackage(context.getPackageName());
    intent.putExtra(Intent.EXTRA_PACKAGE_NAME, packageName);
    final int flags =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            ? (PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
            : PendingIntent.FLAG_UPDATE_CURRENT;
    final PendingIntent pendingIntent = PendingIntent.getBroadcast(context, 0, intent, flags);
    return pendingIntent.getIntentSender();
  }
}
