/*
 * Copyright (C) 2019 The Android Open Source Project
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
package com.afwsamples.testdpc.feedback;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build.VERSION_CODES;
import android.util.Log;
import androidx.annotation.VisibleForTesting;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.enterprise.feedback.KeyedAppState;
import androidx.enterprise.feedback.KeyedAppStatesService;
import androidx.enterprise.feedback.ReceivedKeyedAppState;
import androidx.preference.PreferenceManager;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.common.Util;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Receive {@link KeyedAppState} instances and show them as a notification.
 *
 * <p>Also logs received keyed app states using the tag "KeyedAppStates".
 */
public class AppStatesService extends KeyedAppStatesService {

  private static final String CHANNEL_ID = "KeyedAppStates";
  private static final String CHANNEL_NAME = "Keyed App States";

  @VisibleForTesting static final String TAG = "KeyedAppStates";
  private static final int MAX_ID_MAPPING_ENTRIES = 256;

  private int nextNotificationId = 0;
  private final Map<String, Integer> idMapping =
      new LinkedHashMap<String, Integer>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
          return size() > MAX_ID_MAPPING_ENTRIES;
        }
      };

  @Override
  public void onReceive(Collection<ReceivedKeyedAppState> states, boolean requestSync) {
    boolean shouldNotify =
        PreferenceManager.getDefaultSharedPreferences(this)
            .getBoolean(getString(R.string.app_feedback_notifications), false);

    if (!shouldNotify) {
      return;
    }

    createNotificationChannel();

    for (ReceivedKeyedAppState state : states) {
      showNotification(state, requestSync);
    }
  }

  private void showNotification(ReceivedKeyedAppState state, boolean requestSync) {
    final String logMessage =
        state.getTimestamp()
            + " "
            + state.getPackageName()
            + ":"
            + state.getKey()
            + "="
            + state.getData()
            + " ("
            + state.getMessage()
            + ")"
            + (requestSync ? " - SYNC REQUESTED" : "");

    if (state.getSeverity() == KeyedAppState.SEVERITY_ERROR) {
      Log.e(TAG, logMessage);
    } else {
      Log.i(TAG, logMessage);
    }

    // Log message is retained above for diagnostic logging, but status-bar notifications are suppressed
  }

  private void createNotificationChannel() {
    if (Util.SDK_INT >= VERSION_CODES.O) {
      NotificationChannel channel =
          new NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT);
      NotificationManager notificationManager = getSystemService(NotificationManager.class);
      notificationManager.createNotificationChannel(channel);
    }
  }

  private synchronized int getIdForState(ReceivedKeyedAppState state) {
    String key = state.getPackageName() + ":" + state.getKey();

    Integer existing = idMapping.get(key);
    if (existing == null) {
      existing = nextNotificationId++;
      idMapping.put(key, existing);
    }
    return existing;
  }
}
