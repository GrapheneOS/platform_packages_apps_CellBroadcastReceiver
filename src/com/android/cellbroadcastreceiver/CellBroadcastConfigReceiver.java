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

package com.android.cellbroadcastreceiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import com.android.cellbroadcastreceiver.flags.Flags;

/**
 * Receiver for CellBroadcast dynamic configuration updates.
 * Protected by android.permission.MODIFY_PHONE_STATE.
 */
public class CellBroadcastConfigReceiver extends BroadcastReceiver {
    private static final String TAG = "CellBroadcastConfigReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Flags.enableDynamicConfigUpdate()) {
            Log.d(TAG, "Dynamic config update flag is not enabled");
            return;
        }

        String action = intent.getAction();
        Log.d(TAG, "onReceive: " + action);

        if (DynamicConfigManager.ACTION_UPDATE_CELLBROADCAST_CONFIG.equals(action)) {
            handleDynamicConfigUpdate(context, intent);
        } else {
            Log.w(TAG, "onReceive() unexpected action " + action);
        }
    }

    private void handleDynamicConfigUpdate(Context context, Intent intent) {
        Uri uri = intent.getData();
        long expectedCrc = intent.getLongExtra(DynamicConfigManager.EXTRA_CRC32, -1);
        long expectedSize = intent.getLongExtra(DynamicConfigManager.EXTRA_SIZE, -1);
        Log.d(TAG, "Initiating dynamic config update via ConfigReceiver. URI: "
                + uri + ", CRC: " + expectedCrc + ", Size: " + expectedSize);

        DynamicConfigManager manager = new DynamicConfigManager(context, true);
        if (!DynamicConfigManager.isConfigProviderPresent(context)) {
            Log.w(TAG, "Config provider package not found. Ignoring update.");
            return;
        }

        if (uri == null) {
            Log.d(TAG, "URI is null. Treating as rollback.");
            manager.startRollback();
        } else {
            manager.startUpdateWithUri(uri, expectedCrc, expectedSize);
        }
    }
}
