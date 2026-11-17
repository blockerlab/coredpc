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
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Bridges Device-Protected Self Control configuration with Android's Google Account Auto-Backup
 * service. Only restores automatically when current cooldown delay is 0 (fresh setup) to prevent
 * ADB restore bypasses.
 */
public class SelfControlBackupAgent extends BackupAgent {
  private static final String TAG = "SelfControlBackupAgent";
  private static final String BACKUP_ENTITY_KEY = "self_control_config_json";

  @Override
  public void onBackup(
      ParcelFileDescriptor oldState, BackupDataOutput data, ParcelFileDescriptor newState)
      throws IOException {
    String json = SelfControlManager.exportConfigToJson(this);
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    data.writeEntityHeader(BACKUP_ENTITY_KEY, bytes.length);
    data.writeEntityData(bytes, bytes.length);
  }

  @Override
  public void onRestore(
      BackupDataInput data, int appVersionCode, ParcelFileDescriptor newState)
      throws IOException {
    while (data.readNextHeader()) {
      String key = data.getKey();
      int dataSize = data.getDataSize();
      if (BACKUP_ENTITY_KEY.equals(key) && dataSize > 0) {
        byte[] buffer = new byte[dataSize];
        data.readEntityData(buffer, 0, dataSize);
        String json = new String(buffer, StandardCharsets.UTF_8);
        if (SelfControlManager.getEffectiveDelayMinutesForAction(
                this, SelfControlManager.ACTION_TYPE_RESTORE_BACKUP, "")
            == 0) {
          SelfControlManager.applyImportedConfigJsonDirect(this, json);
          Log.i(TAG, "Restored Self Control config from Google Account Backup");
        } else {
          SelfControlManager.saveCloudRestoredSnapshotPending(this, json);
          Log.i(TAG, "Saved Google Account Backup snapshot for delayed restore");
        }
      } else {
        data.skipEntityData();
      }
    }
  }
}
