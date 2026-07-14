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

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;

import androidx.annotation.VisibleForTesting;
import androidx.preference.PreferenceManager;

import com.android.cellbroadcastreceiver.flags.Flags;

/**
 * Helper class to manage Wear OS restricted mode policy and job scheduling.
 */
public class CellBroadcastRestrictedModeHelper {
    private static final String TAG = "CBRestrictedModeHelper";

    public static final String SETTING_TETHERED_CONFIG_STATE = "tethered_config_state";
    public static final int TETHERED_CONFIG_UNKNOWN = 0;
    public static final int TETHERED_CONFIG_RESTRICTED = 3;

    private static final int TETHERED_CONFIG_JOB_ID = 1099;

    private static final String[] SUB_TOGGLE_KEYS = {
        CellBroadcastSettings.KEY_ENABLE_CMAS_SEVERE_THREAT_ALERTS,
        CellBroadcastSettings.KEY_ENABLE_CMAS_EXTREME_THREAT_ALERTS,
        CellBroadcastSettings.KEY_ENABLE_CMAS_AMBER_ALERTS,
        CellBroadcastSettings.KEY_ENABLE_AREA_UPDATE_INFO_ALERTS,
        CellBroadcastSettings.KEY_ENABLE_EMERGENCY_ALERTS,
        CellBroadcastSettings.KEY_ENABLE_PUBLIC_SAFETY_MESSAGES,
        CellBroadcastSettings.KEY_ENABLE_STATE_LOCAL_TEST_ALERTS,
        CellBroadcastSettings.KEY_ENABLE_TEST_ALERTS,
        CellBroadcastSettings.KEY_ENABLE_EXERCISE_ALERTS,
        CellBroadcastSettings.KEY_OPERATOR_DEFINED_ALERTS
    };

    @VisibleForTesting
    public static SettingsHelper sSettingsHelper = new SettingsHelper();

    /**
     * Check if the device is in restricted tethering mode.
     */
    public static boolean isRestrictedMode(Context context) {
        if (!Flags.enableWearRestrictedModeAlertsDefaults()) {
            return false;
        }
        if (context == null) {
            return false;
        }
        PackageManager pm = context.getPackageManager();
        if (pm == null || !pm.hasSystemFeature(PackageManager.FEATURE_WATCH)) {
            return false;
        }
        int tetherConfig = sSettingsHelper.getGlobalInt(
                context.getContentResolver(),
                SETTING_TETHERED_CONFIG_STATE,
                TETHERED_CONFIG_UNKNOWN);
        return tetherConfig == TETHERED_CONFIG_RESTRICTED;
    }

    /**
     * Syncs the master toggle preference with the current restricted mode state,
     * respecting the user's explicit preference if they have set one.
     */
    public static void syncRestrictedModePolicy(Context context) {
        if (context == null) {
            return;
        }
        if (!Flags.enableWearRestrictedModeAlertsDefaults()) {
            return;
        }
        PackageManager pm = context.getPackageManager();
        if (pm == null || !pm.hasSystemFeature(PackageManager.FEATURE_WATCH)) {
            return;
        }

        // Schedule the job to monitor future changes
        scheduleTetheredConfigJob(context);

        boolean restricted = isRestrictedMode(context);
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(context);

        // If the user has explicitly changed any preference, respect it and don't override.
        if (CellBroadcastSettings.hasAnyPreferenceChanged(context)) {
            Log.d(TAG, "syncRestrictedModePolicy: User has changed preferences. Not overwriting.");
            return;
        }

        // No user preference exists, apply defaults based on restricted mode
        boolean currentVal = sp.getBoolean(
                CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, true);
        if (restricted) {
            if (currentVal) {
                Log.d(TAG, "syncRestrictedModePolicy: Restricted mode. Disabling alerts.");
                sp.edit().putBoolean(
                        CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, false).apply();
                CellBroadcastReceiver.startConfigService(context,
                        CellBroadcastConfigService.ACTION_ENABLE_CHANNELS);
            }
        } else {
            Resources res = CellBroadcastSettings.getResourcesForDefaultSubId(context);
            boolean defaultValue = res.getBoolean(R.bool.master_toggle_enabled_default);
            if (currentVal != defaultValue) {
                Log.d(TAG, "syncRestrictedModePolicy: Normal mode. Restoring default: "
                        + defaultValue);
                sp.edit().putBoolean(
                        CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, defaultValue)
                        .apply();
                enableSubToggles(context, sp);
                CellBroadcastReceiver.startConfigService(context,
                        CellBroadcastConfigService.ACTION_ENABLE_CHANNELS);
            }
        }
    }

    private static void enableSubToggles(Context context, SharedPreferences sp) {
        SharedPreferences.Editor editor = sp.edit();
        Resources res = CellBroadcastSettings.getResourcesForDefaultSubId(context);
        boolean resetCarrierDefault = res.getBoolean(R.bool.restore_sub_toggle_to_carrier_default);

        for (String key : SUB_TOGGLE_KEYS) {
            boolean value = true;
            if (resetCarrierDefault) {
                int resId = CellBroadcastSettings.getResourcesIdForDefaultPrefValue(key);
                value = resId != 0 ? res.getBoolean(resId) : true;
            }
            editor.putBoolean(key, value);
        }
        editor.apply();

        // Notify the system that Area Info updates are enabled
        boolean areaInfoEnabled = resetCarrierDefault
                ? res.getBoolean(R.bool.area_update_info_alerts_enabled_default)
                : true;
        CellBroadcastSettings.notifyAreaInfoUpdate(context, areaInfoEnabled);
    }

    /**
     * Schedule a JobService to monitor tethered_config_state changes.
     */
    public static void scheduleTetheredConfigJob(Context context) {
        if (context == null) {
            return;
        }
        if (!Flags.enableWearRestrictedModeAlertsDefaults()) {
            return;
        }
        PackageManager pm = context.getPackageManager();
        if (pm == null || !pm.hasSystemFeature(PackageManager.FEATURE_WATCH)) {
            return;
        }

        JobScheduler jobScheduler = context.getSystemService(JobScheduler.class);
        if (jobScheduler == null) {
            Log.e(TAG, "JobScheduler is null, cannot schedule tethered config job");
            return;
        }

        ComponentName componentName = new ComponentName(context, CellBroadcastJobService.class);
        JobInfo.Builder builder = new JobInfo.Builder(TETHERED_CONFIG_JOB_ID, componentName);

        Uri uri = Settings.Global.getUriFor(SETTING_TETHERED_CONFIG_STATE);
        builder.addTriggerContentUri(new JobInfo.TriggerContentUri(uri, 0));
        builder.setTriggerContentUpdateDelay(500); // 500ms
        builder.setTriggerContentMaxDelay(1000); // 1s

        int result = jobScheduler.schedule(builder.build());
        if (result == JobScheduler.RESULT_SUCCESS) {
            Log.d(TAG, "Scheduled tethered config job successfully");
        } else {
            Log.e(TAG, "Failed to schedule tethered config job");
        }
    }

    /**
     * Helper class to wrap static Settings calls for testing.
     */
    public static class SettingsHelper {
        public int getGlobalInt(ContentResolver cr, String name, int def) {
            return Settings.Global.getInt(cr, name, def);
        }
    }

    /**
     * JobService to handle Wear OS restricted mode transitions in the background.
     */
    public static class CellBroadcastJobService extends JobService {
        private static final String JOB_TAG = "CellBroadcastJobService";

        @Override
        public boolean onStartJob(JobParameters params) {
            Context context = getApplicationContext();
            Log.d(JOB_TAG, "onStartJob triggered.");

            syncRestrictedModePolicy(context);
            return false; // Job finished executing
        }

        @Override
        public boolean onStopJob(JobParameters params) {
            Log.d(JOB_TAG, "onStopJob triggered");
            return false; // Don't reschedule
        }
    }
}
