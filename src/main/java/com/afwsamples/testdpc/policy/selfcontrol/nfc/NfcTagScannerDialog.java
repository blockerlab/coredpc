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

package com.afwsamples.testdpc.policy.selfcontrol.nfc;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.provider.Settings;
import android.widget.Toast;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight in-app NFC tag reader dialog using {@link NfcAdapter#enableReaderMode}. Requires no
 * extra Activity in AndroidManifest and hashes tag UIDs immediately off the binder thread.
 */
public final class NfcTagScannerDialog {

  private static final int READER_FLAGS =
      NfcAdapter.FLAG_READER_NFC_A
          | NfcAdapter.FLAG_READER_NFC_B
          | NfcAdapter.FLAG_READER_NFC_F
          | NfcAdapter.FLAG_READER_NFC_V
          | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK;

  private NfcTagScannerDialog() {}

  public interface ScanCallback {
    void onTagScanned(String uidSha256);
  }

  public static void show(
      Activity activity, String title, String message, ScanCallback callback) {
    if (activity == null || activity.isFinishing() || callback == null) {
      return;
    }
    NfcAdapter nfcAdapter;
    try {
      nfcAdapter = NfcAdapter.getDefaultAdapter(activity);
    } catch (Exception e) {
      nfcAdapter = null;
    }
    if (nfcAdapter == null) {
      new AlertDialog.Builder(activity)
          .setTitle("NFC Not Available")
          .setMessage("This device does not have NFC hardware.")
          .setPositiveButton(android.R.string.ok, null)
          .show();
      return;
    }
    if (!nfcAdapter.isEnabled()) {
      new AlertDialog.Builder(activity)
          .setTitle("Turn On NFC")
          .setMessage("Enable NFC in Android Settings to scan your physical tag or sticker.")
          .setPositiveButton(
              "Open NFC Settings",
              (dialog, which) -> {
                try {
                  activity.startActivity(new Intent(Settings.ACTION_NFC_SETTINGS));
                } catch (Exception e) {
                  Toast.makeText(activity, "Could not open NFC Settings", Toast.LENGTH_SHORT)
                      .show();
                }
              })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
      return;
    }

    final NfcAdapter adapter = nfcAdapter;
    final AtomicBoolean delivered = new AtomicBoolean(false);
    final AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .create();

    dialog.setOnDismissListener(
        d -> {
          try {
            adapter.disableReaderMode(activity);
          } catch (Exception ignored) {
          }
        });

    dialog.show();
    try {
      adapter.enableReaderMode(
          activity,
          (Tag tag) -> {
            if (tag == null) {
              return;
            }
            String hash = NfcTagLockManager.hashTagUid(tag.getId());
            if (hash == null || !delivered.compareAndSet(false, true)) {
              return;
            }
            activity.runOnUiThread(
                () -> {
                  try {
                    adapter.disableReaderMode(activity);
                  } catch (Exception ignored) {
                  }
                  if (dialog.isShowing()) {
                    try {
                      dialog.dismiss();
                    } catch (Exception ignored) {
                    }
                  }
                  if (!activity.isFinishing()) {
                    callback.onTagScanned(hash);
                  }
                });
          },
          READER_FLAGS,
          null);
    } catch (Exception e) {
      if (dialog.isShowing()) {
        dialog.dismiss();
      }
      Toast.makeText(activity, "Could not start NFC reader", Toast.LENGTH_SHORT).show();
    }
  }
}
