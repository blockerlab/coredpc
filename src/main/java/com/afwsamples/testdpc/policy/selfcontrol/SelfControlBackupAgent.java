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

import android.app.backup.BackupAgent;
import android.app.backup.BackupDataInput;
import android.app.backup.BackupDataOutput;
import android.app.backup.FullBackupDataOutput;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * Bridges Device-Protected Self Control configuration with Android's Google Account Auto-Backup
 * service. Only restores automatically when current cooldown delay is 0 (fresh setup) to prevent
 * ADB restore bypasses.
 */
public class SelfControlBackupAgent extends BackupAgent {
  private static final String TAG = "SelfControlBackupAgent";
  private static final String BACKUP_ENTITY_KEY = "self_control_config_json";
  private static final int MAX_BACKUP_DATA_BYTES = 4 * 1024 * 1024;
  private static final int SHA256_BYTES = 32;

  @Override
  public void onBackup(
      ParcelFileDescriptor oldState, BackupDataOutput data, ParcelFileDescriptor newState)
      throws IOException {
    String json = SelfControlManager.exportConfigToJson(this);
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_BACKUP_DATA_BYTES) {
      Log.w(TAG, "Backup payload exceeds size limit (" + bytes.length + " bytes); skipping upload");
      return;
    }

    byte[] currentHash = sha256(bytes);
    byte[] previousHash = readStateHash(oldState);
    if (currentHash != null && previousHash != null && Arrays.equals(previousHash, currentHash)) {
      writeStateHash(newState, currentHash);
      return;
    }

    data.writeEntityHeader(BACKUP_ENTITY_KEY, bytes.length);
    data.writeEntityData(bytes, bytes.length);
    if (currentHash != null) {
      writeStateHash(newState, currentHash);
    }
  }

  @Override
  public void onRestore(
      BackupDataInput data, int appVersionCode, ParcelFileDescriptor newState)
      throws IOException {
    while (data.readNextHeader()) {
      String key = data.getKey();
      int dataSize = data.getDataSize();
      if (BACKUP_ENTITY_KEY.equals(key) && dataSize > 0 && dataSize <= MAX_BACKUP_DATA_BYTES) {
        byte[] buffer = new byte[dataSize];
        int bytesRead = data.readEntityData(buffer, 0, dataSize);
        int len = Math.max(0, Math.min(bytesRead, dataSize));
        String json = new String(buffer, 0, len, StandardCharsets.UTF_8);
        if (SelfControlManager.getEffectiveDelayMinutesForAction(
                this, SelfControlManager.ACTION_TYPE_RESTORE_BACKUP, "")
            == 0) {
          SelfControlManager.applyImportedConfigJsonDirect(this, json);
          Log.i(TAG, "Restored Self Control config from Google Account Backup");
        } else {
          SelfControlManager.saveCloudRestoredSnapshotPending(this, json);
          SelfControlManager.queuePendingChange(
              this,
              SelfControlManager.ACTION_TYPE_RESTORE_BACKUP,
              "",
              json,
              "Restore Self Control configuration from Cloud Backup");
          Log.i(TAG, "Queued Google Account Backup snapshot for delayed restore");
        }
      } else {
        if (dataSize > MAX_BACKUP_DATA_BYTES) {
          Log.w(TAG, "Rejected oversized backup entity (" + dataSize + " bytes)");
        }
        data.skipEntityData();
      }
    }
  }

  @Override
  public void onFullBackup(FullBackupDataOutput data) throws IOException {
    // Intentionally no-op: Self Control config is backed up exclusively via key-value JSON
    // so full-file Auto Backup / D2D transfers cannot bypass cooldown delays on prefs files.
  }

  @Override
  public void onRestoreFile(
      ParcelFileDescriptor data,
      long size,
      File destination,
      int type,
      long mode,
      long mtime)
      throws IOException {
    if (SelfControlManager.isSelfControlGuardActive(this)) {
      Log.w(
          TAG,
          "Blocked raw full-file restore to "
              + (destination != null ? destination.getName() : "unknown")
              + " while Self Control guard is active");
      return;
    }
    super.onRestoreFile(data, size, destination, type, mode, mtime);
  }

  private static byte[] sha256(byte[] input) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(input);
    } catch (NoSuchAlgorithmException e) {
      return null;
    }
  }

  private static byte[] readStateHash(ParcelFileDescriptor oldState) {
    if (oldState == null) {
      return null;
    }
    try {
      FileInputStream fis = new FileInputStream(oldState.getFileDescriptor());
      byte[] buf = new byte[SHA256_BYTES];
      int total = 0;
      while (total < SHA256_BYTES) {
        int r = fis.read(buf, total, SHA256_BYTES - total);
        if (r < 0) {
          break;
        }
        total += r;
      }
      return total == SHA256_BYTES ? buf : null;
    } catch (IOException e) {
      return null;
    }
  }

  private static void writeStateHash(ParcelFileDescriptor newState, byte[] hash) {
    if (newState == null || hash == null) {
      return;
    }
    try {
      FileOutputStream fos = new FileOutputStream(newState.getFileDescriptor());
      fos.write(hash);
      fos.flush();
    } catch (IOException e) {
      Log.w(TAG, "Failed writing backup state hash", e);
    }
  }
}
