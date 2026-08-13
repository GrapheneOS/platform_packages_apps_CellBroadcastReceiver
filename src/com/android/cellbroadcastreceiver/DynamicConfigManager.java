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

import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_FAILURE_REASON_CRC32_MISMATCH;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_FAILURE_REASON_NONE;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_FAILURE_REASON_SIZE_DISCREPANCY;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_FAILURE_REASON_UNKNOWN;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_FAILURE_REASON_VERSION_MISMATCH;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_PROCESS_OUTCOME_SUCCESS;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_PROCESS_OUTCOME_UNKNOWN;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.PAYLOAD_PRESENCE_STATE_HAS_CONTENT;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.PAYLOAD_PRESENCE_STATE_NO_CONTENT_DEFAULT;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.PAYLOAD_PRESENCE_STATE_UNKNOWN;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ModuleInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemProperties;
import android.os.Trace;
import android.telephony.SubscriptionManager;
import android.util.Log;

import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.DynamicConfigSnapshot;
import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.RegionalConfig;
import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.StringArray;
import com.android.cellbroadcastreceiver.flags.Flags;
import com.android.internal.annotations.VisibleForTesting;
import com.android.modules.utils.build.SdkLevel;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;

/**
 * Manages the retrieval and caching of dynamic configurations.
 */
public class DynamicConfigManager {
    private static final String TAG = "DynamicConfigManager";

    public static final String ACTION_UPDATE_CELLBROADCAST_CONFIG =
            "android.telephony.action.CB_DYNAMIC_CONFIG_UPDATED";

    public static final String ACTION_CB_DYNAMIC_CONFIG_REQUEST =
            "android.telephony.action.CB_DYNAMIC_CONFIG_REQUEST";

    public static final String ACTION_CB_DYNAMIC_CONFIG_UPDATE_RESULT =
            "android.telephony.action.CB_DYNAMIC_CONFIG_UPDATE_RESULT";

    private static final String PERMISSION_ACCESS_CELL_BROADCAST =
            "android.permission.ACCESS_CELL_BROADCAST";

    public static final String EXTRA_CRC32 = "extra_crc32";
    public static final String EXTRA_SIZE = "extra_size";
    public static final String EXTRA_CONFIG_UPDATE_AUTH_TOKEN = "config_update_auth_token";

    public static final String EXTRA_CLIENT_EVENT_TYPE = "extra_client_event_type";
    public static final int EVENT_TYPE_APPLIED = 1;
    public static final int EVENT_TYPE_FAILED = 2;
    public static final int EVENT_TYPE_REQUEST = 3;
    public static final String EXTRA_FAILURE_REASON = "extra_failure_reason";

    private static final String PREF_NAME = "dynamic_config_prefs";
    private static final String KEY_CONFIG_STATE = "config_state";
    public static final int STATE_UNKNOWN = 0;
    public static final int STATE_EMPTY = 1;
    public static final int STATE_APPLIED = 2;

    public static volatile boolean sIsCarrierConfigUpdated = false;

    @VisibleForTesting
    public static final AtomicBoolean sIsUpdating = new AtomicBoolean(false);

    private static final String CONFIG_FILE_NAME = "cellbroadcast_dynamic_config.pb";

    private static final String TEST_CONFIG_UPDATE_PROPERTY_KEY =
            "persist.cellbroadcast.test.config_update";

    @VisibleForTesting
    public static volatile String sCachedApexVersionPrefix = null;

    private final Context mContext;
    private final boolean mIsLiveUpdate;

    private static HandlerThread sWorkerThread;
    private static Handler sWorkerHandler;

    public DynamicConfigManager(Context context) {
        this(context, false);
    }

    public DynamicConfigManager(Context context, boolean isLiveUpdate) {
        mContext =
                context.getApplicationContext() != null ? context.getApplicationContext() : context;
        mIsLiveUpdate = isLiveUpdate;
        initializeWorkerThread();
    }

    private static synchronized void initializeWorkerThread() {
        if (sWorkerThread == null) {
            sWorkerThread = new HandlerThread("DynamicConfigWorker");
            sWorkerThread.start();
            sWorkerHandler = new Handler(sWorkerThread.getLooper());
        }
    }

    private static SharedPreferences getSharedPrefs(Context context) {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static int getConfigState(Context context) {
        return getSharedPrefs(context).getInt(KEY_CONFIG_STATE, STATE_UNKNOWN);
    }

    public static void setConfigState(Context context, int state) {
        getSharedPrefs(context).edit().putInt(KEY_CONFIG_STATE, state).apply();
    }

    public static File getLocalConfigFile(Context context) {
        if (context == null) return null;
        File filesDir = context.getFilesDir();
        if (filesDir == null) return null;
        return new File(filesDir, CONFIG_FILE_NAME);
    }

    public static void loadOrRequestConfig(Context context) {
        if (context == null) {
            Log.e(TAG, "loadOrRequestConfig: context is null");
            return;
        }
        initializeWorkerThread();
        sWorkerHandler.post(() -> {
            try {
                if (!isConfigProviderPresent(context)) {
                    Log.w(TAG, "Dynamic config provider package not found. Deleting cache.");
                    File file = getLocalConfigFile(context);
                    if (file != null && file.exists()) {
                        file.delete();
                    }
                    DynamicConfigCache.getInstance().clear();
                    setConfigState(context, STATE_UNKNOWN);
                    return;
                }

                File file = getLocalConfigFile(context);
                if (file != null && file.exists()) {
                    Log.d(TAG, "Config file exists. Loading from disk.");
                    try (FileInputStream fis = new FileInputStream(file)) {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        byte[] buffer = new byte[16384];
                        int len;
                        while ((len = fis.read(buffer)) != -1) {
                            baos.write(buffer, 0, len);
                        }
                        DynamicConfigSnapshot snapshot =
                                DynamicConfigSnapshot.parseFrom(baos.toByteArray());
                        if (validateApexVersion(context, snapshot)) {
                            DynamicConfigCache.getInstance().updateFromSnapshot(context, snapshot);
                            Log.d(TAG, "Successfully loaded config from disk cache.");
                            new Handler(Looper.getMainLooper()).post(() ->
                                    new DynamicConfigManager(context, false).refreshAppState());
                        } else {
                            Log.e(TAG, "Cached config version mismatch. Deleting cache.");
                            file.delete();
                            setConfigState(context, STATE_UNKNOWN);
                            triggerRequestIfUnlocked(context);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error loading cached config", e);
                        file.delete();
                        setConfigState(context, STATE_UNKNOWN);
                        triggerRequestIfUnlocked(context);
                    }
                } else {
                    int state = getConfigState(context);
                    Log.d(TAG, "Config file does not exist. Current state: " + state);
                    if (state == STATE_UNKNOWN) {
                        triggerRequestIfUnlocked(context);
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Error in loadOrRequestConfig worker thread", e);
            }
        });
    }

    private static void triggerRequestIfUnlocked(Context context) {
        android.os.UserManager um = context.getSystemService(android.os.UserManager.class);
        if (um != null && um.isUserUnlocked()) {
            Log.d(TAG, "Device is unlocked. Triggering request to config provider.");
            requestConfigFromProvider(context);
        } else {
            Log.d(TAG, "Device is locked. Deferring request until unlock.");
        }
    }

    private static boolean validateApexVersion(Context context, DynamicConfigSnapshot snapshot) {
        Trace.beginSection("DynamicConfig:ValidateApexVersion");
        try {
            if (Flags.dynamicConfigTestModeForTest()
                || SystemProperties.getBoolean(TEST_CONFIG_UPDATE_PROPERTY_KEY, false)) {
                Log.d(TAG, "validateApexVersion: bypass flag enabled, skipping check.");
                return true;
            }
            String runningVersion = getApexVersionPrefix(context);
            String targetVersion = snapshot.getVersion().length() >= 4
                ? snapshot.getVersion().substring(0, 4) : snapshot.getVersion();
            Log.d(TAG, "validateApexVersion: running=" + runningVersion
                    + ", target=" + targetVersion);
            return runningVersion.equals(targetVersion);
        } finally {
            Trace.endSection();
        }
    }

    private static boolean validateConfigContent(Context context, DynamicConfigSnapshot snapshot) {
        if (context == null || snapshot == null) {
          return false;
        }
        Resources res = context.getResources();
        if (res == null) return false;
        for (RegionalConfig config : snapshot.getRegionalConfigsList()) {
            for (Map.Entry<String, StringArray> entry :
                    config.getStringArrayConfigsMap().entrySet()) {
                String key = entry.getKey();
                if (CellBroadcastChannelManager.isChannelRangeResourceKey(context, key)) {
                    for (String rangeStr : entry.getValue().getValuesList()) {
                        try {
                            new CellBroadcastChannelManager.CellBroadcastChannelRange(
                                    context, -1, res, rangeStr);
                        } catch (Exception e) {
                            Log.e(TAG, "Parsing failed for: " + rangeStr, e);
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    public static String getApexVersionPrefix(Context context) {
        if (sCachedApexVersionPrefix != null) {
            return sCachedApexVersionPrefix;
        }
        try {
            String apexPkg = getCellBroadcastApexPackage(context);
            long versionCode = context.getPackageManager()
                    .getPackageInfo(apexPkg, PackageManager.MATCH_APEX)
                    .getLongVersionCode();
            String versionStr = String.valueOf(versionCode);
            if (versionStr.length() >= 4) {
                Log.d(TAG, "Real CellBroadcast version: " + versionStr);
                sCachedApexVersionPrefix = versionStr.substring(0, 4);
                return sCachedApexVersionPrefix;
            }
        } catch (PackageManager.NameNotFoundException e) {
            Log.e(TAG, "CellBroadcast module not found", e);
        }
        return "0000";
    }

    /**
     * Returns the package name of the CellBroadcast APEX.
     *
     * @param context the context to use for package manager queries
     * @return the package name of the CellBroadcast APEX, or
     *         "com.android.cellbroadcast" as fallback
     */
    @VisibleForTesting
    public static String getCellBroadcastApexPackage(Context context) {
        PackageManager pm = context.getPackageManager();
        if (pm == null) return "com.android.cellbroadcast";
        try {
            List<ModuleInfo> modules = pm.getInstalledModules(0);
            for (ModuleInfo info : modules) {
                String pkg = info.getPackageName();
                if (pkg != null && pkg.endsWith("cellbroadcast")) {
                    Log.d(TAG, "Found CellBroadcast APEX package: " + pkg);
                    return pkg;
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to get installed modules", e);
        }
        // Fallback package name if modules query fails
        return "com.android.cellbroadcast";
    }

    public void startUpdateWithUri(Uri uri, long expectedCrc, long expectedSize) {
        if (!sIsUpdating.compareAndSet(false, true)) {
            Log.d(TAG, "Update is already in progress. Skipping.");
            return;
        }
        Log.d(TAG, "Starting update with URI: " + uri);
        initializeWorkerThread();
        sWorkerHandler.post(() -> {
            Trace.beginSection("CBR_DynamicConfigUpdate");
            boolean success = false;
            String failureReason = "unknown";
            try {
                success = copyAndVerifyConfig(uri, expectedCrc, expectedSize);
                if (!success) {
                    failureReason = "integrity_or_version_validation_failed";
                }
            } catch (Exception e) {
                Log.e(TAG, "Exception during copy and verify", e);
                failureReason = "exception: " + e.getMessage();
                CellBroadcastReceiverMetrics.getInstance().logDynamicConfigUpdated(
                        CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE,
                        PAYLOAD_PRESENCE_STATE_UNKNOWN,
                        CONFIG_UPDATE_FAILURE_REASON_UNKNOWN, 0, 0);
            } finally {
                sIsUpdating.set(false);
                notifyProviderOfResult(success, failureReason);
                Trace.endSection();
            }
        });
    }

    private boolean copyAndVerifyConfig(Uri uri, long expectedCrc, long expectedSize) {
        File filesDir = mContext.getFilesDir();
        if (filesDir == null) {
            Log.e(TAG, "getFilesDir() is null. Cannot copy config.");
            return false;
        }
        File tempFile = new File(filesDir, "temp_config.pb");
        if (tempFile.exists()) {
            tempFile.delete();
        }

        long calculatedSize = 0;
        long calculatedCrc = 0;
        int payloadPresence = PAYLOAD_PRESENCE_STATE_UNKNOWN;
        int targetApexVersion = 0;
        int configVersion = 0;
        DynamicConfigSnapshot snapshot = null;

        Trace.beginSection("DynamicConfig:CopyAndVerify");
        try {
            try (java.io.InputStream is = mContext.getContentResolver().openInputStream(uri);
                 FileOutputStream fos = new FileOutputStream(tempFile)) {

                if (is == null) {
                    Log.e(TAG, "Failed to open input stream for URI: " + uri);
                    CellBroadcastReceiverMetrics.getInstance().logDynamicConfigUpdated(
                            CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE,
                            PAYLOAD_PRESENCE_STATE_UNKNOWN,
                            CONFIG_UPDATE_FAILURE_REASON_UNKNOWN, 0, 0);
                    return false;
                }

                CRC32 crc = new CRC32();
                byte[] buffer = new byte[16384];
                int len;
                while ((len = is.read(buffer)) != -1) {
                    fos.write(buffer, 0, len);
                    crc.update(buffer, 0, len);
                    calculatedSize += len;
                    if (calculatedSize > 5 * 1024 * 1024) {
                        throw new IOException("Config size limit exceeded");
                    }
                }
                calculatedCrc = crc.getValue();
            } catch (IOException e) {
                Log.e(TAG, "Error copying file from URI", e);
                if (tempFile.exists()) {
                    tempFile.delete();
                }
                int failRsn = e.getMessage() != null && e.getMessage().contains("limit exceeded")
                        ? CONFIG_UPDATE_FAILURE_REASON_SIZE_DISCREPANCY
                        : CONFIG_UPDATE_FAILURE_REASON_UNKNOWN;
                CellBroadcastReceiverMetrics.getInstance().logDynamicConfigUpdated(
                        CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE, payloadPresence,
                        failRsn, 0, 0);
                return false;
            }
        } finally {
            Trace.endSection();
        }

        Log.d(TAG, "Copy finished. Expected Size: " + expectedSize + ", Calculated: "
                + calculatedSize
                + ", Expected CRC: " + expectedCrc + ", Calculated: " + calculatedCrc);

        if (calculatedSize != expectedSize || calculatedCrc != expectedCrc) {
            Log.e(TAG, "Integrity check failed. Deleting temp file.");
            if (tempFile.exists()) {
                tempFile.delete();
            }
            int failRsn = calculatedSize != expectedSize
                    ? CONFIG_UPDATE_FAILURE_REASON_SIZE_DISCREPANCY
                    : CONFIG_UPDATE_FAILURE_REASON_CRC32_MISMATCH;
            CellBroadcastReceiverMetrics.getInstance().logDynamicConfigUpdated(
                    CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE, payloadPresence, failRsn, 0, 0);
            return false;
        }

        if (calculatedSize == 0) {
            Log.d(TAG, "Empty config received. Applying rollback.");
            if (tempFile.exists()) {
                tempFile.delete();
            }
            applyRollback();
            CellBroadcastReceiverMetrics.getInstance().logDynamicConfigUpdated(
                    CONFIG_UPDATE_PROCESS_OUTCOME_SUCCESS,
                    PAYLOAD_PRESENCE_STATE_NO_CONTENT_DEFAULT,
                    CONFIG_UPDATE_FAILURE_REASON_NONE, 0, 0);
            return true;
        }

        Trace.beginSection("DynamicConfig:ParseProto");
        try {
            try (FileInputStream fis = new FileInputStream(tempFile)) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buffer = new byte[16384];
                int len;
                while ((len = fis.read(buffer)) != -1) {
                    baos.write(buffer, 0, len);
                }
                snapshot = DynamicConfigSnapshot.parseFrom(baos.toByteArray());
            } catch (Exception e) {
                Log.e(TAG, "Failed to parse proto from temp file", e);
                if (tempFile.exists()) {
                    tempFile.delete();
                }
                CellBroadcastReceiverMetrics.getInstance().logDynamicConfigUpdated(
                        CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE,
                        PAYLOAD_PRESENCE_STATE_HAS_CONTENT,
                        CONFIG_UPDATE_FAILURE_REASON_UNKNOWN, 0, 0);
                return false;
            }
        } finally {
            Trace.endSection();
        }

        payloadPresence = PAYLOAD_PRESENCE_STATE_HAS_CONTENT;
        String versionStr = snapshot.getVersion();
        if (!versionStr.isEmpty()) {
            String[] parts = versionStr.split("_");
            if (parts.length >= 1) {
                try {
                    targetApexVersion = Integer.parseInt(parts[0]);
                } catch (NumberFormatException e) {
                    targetApexVersion = 0;
                }
            }
            if (parts.length >= 2) {
                try {
                    configVersion = Integer.parseInt(parts[1]);
                } catch (NumberFormatException e) {
                    configVersion = 0;
                }
            }
        }

        if (!validateApexVersion(mContext, snapshot)) {
            Log.e(TAG, "Version mismatch. Deleting temp file.");
            if (tempFile.exists()) {
                tempFile.delete();
            }
            CellBroadcastReceiverMetrics.getInstance().logDynamicConfigUpdated(
                    CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE, payloadPresence,
                    CONFIG_UPDATE_FAILURE_REASON_VERSION_MISMATCH,
                    targetApexVersion, configVersion);
            return false;
        }

        if (!validateConfigContent(mContext, snapshot)) {
            Log.e(TAG, "Content validation failed. Discarding update.");
            if (tempFile.exists()) {
                tempFile.delete();
            }
            CellBroadcastReceiverMetrics.getInstance().logDynamicConfigUpdated(
                    CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE, payloadPresence,
                    CONFIG_UPDATE_FAILURE_REASON_UNKNOWN,
                    targetApexVersion, configVersion);
            return false;
        }

        Trace.beginSection("DynamicConfig:WriteDiskCache");
        try {
            File finalFile = getLocalConfigFile(mContext);
            if (finalFile == null) {
                Log.e(TAG, "Failed to get local config file path");
                if (tempFile.exists()) {
                    tempFile.delete();
                }
                return false;
            }
            if (finalFile.exists()) {
                finalFile.delete();
            }
            if (!tempFile.renameTo(finalFile)) {
                Log.e(TAG, "Failed to rename temp file to final file");
                if (tempFile.exists()) {
                    tempFile.delete();
                }
                CellBroadcastReceiverMetrics.getInstance().logDynamicConfigUpdated(
                        CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE, payloadPresence,
                        CONFIG_UPDATE_FAILURE_REASON_UNKNOWN,
                        targetApexVersion, configVersion);
                return false;
            }
        } finally {
            Trace.endSection();
        }

        Log.d(TAG, "Successfully applied new config. Version: " + snapshot.getVersion());
        DynamicConfigCache.getInstance().updateFromSnapshot(mContext, snapshot);
        setConfigState(mContext, STATE_APPLIED);

        CellBroadcastReceiverMetrics.getInstance().logDynamicConfigUpdated(
                CONFIG_UPDATE_PROCESS_OUTCOME_SUCCESS, payloadPresence,
                CONFIG_UPDATE_FAILURE_REASON_NONE,
                targetApexVersion, configVersion);

        new Handler(Looper.getMainLooper()).post(this::refreshAppState);
        return true;
    }

    void startRollback() {
        Log.d(TAG, "Starting rollback process");
        initializeWorkerThread();
        sWorkerHandler.post(() -> {
            applyRollback();
            notifyProviderOfResult(true, "rollback_applied");
        });
    }

    private void applyRollback() {
        File file = getLocalConfigFile(mContext);
        if (file != null && file.exists()) {
            file.delete();
        }
        DynamicConfigCache.getInstance().clear();
        setConfigState(mContext, STATE_EMPTY);
        new Handler(Looper.getMainLooper()).post(this::refreshAppState);
    }

    private void notifyProviderOfResult(boolean success, String reason) {
        Intent intent = new Intent(ACTION_CB_DYNAMIC_CONFIG_UPDATE_RESULT);
        intent.putExtra(EXTRA_CLIENT_EVENT_TYPE, success ? EVENT_TYPE_APPLIED : EVENT_TYPE_FAILED);
        if (!success) {
            intent.putExtra(EXTRA_FAILURE_REASON, reason);
        }

        String providerPkg = getConfigProviderPackage(intent);
        if (providerPkg == null) {
            Log.e(TAG, "Config provider package not found for notification");
            return;
        }
        intent.setPackage(providerPkg);

        try {
            Log.d(TAG, "Sending result notification to provider: success=" + success
                    + ", reason=" + reason);
            mContext.sendBroadcast(intent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start config provider service for notification", e);
        }
    }

    public static void requestConfigFromProvider(Context context) {
        Log.d(TAG, "Requesting config from provider");
        Intent intent = new Intent(ACTION_CB_DYNAMIC_CONFIG_REQUEST);

        DynamicConfigManager manager = new DynamicConfigManager(context);
        String providerPkg = manager.getConfigProviderPackage(intent);
        if (providerPkg == null) {
            Log.e(TAG, "Config provider package not found for request");
            return;
        }
        intent.setPackage(providerPkg);

        try {
            context.sendBroadcast(intent);
            Log.d(TAG, "Successfully sent request broadcast intent to config provider");
        } catch (Exception e) {
            Log.e(TAG, "Failed to start config provider service for request", e);
        }
    }

    private String getConfigProviderPackage(Intent intent) {
        PackageManager pm = mContext.getPackageManager();
        if (pm == null) return null;
        List<ResolveInfo> receivers =
            pm.queryBroadcastReceivers(intent, PackageManager.MATCH_SYSTEM_ONLY);
        if (receivers == null || receivers.isEmpty()) {
            Log.e(TAG, "Receiver for intent is not found");
            return null;
        }

        boolean requestedByAnyPreload = false;
        if (SdkLevel.isAtLeastC()) {
            for (ResolveInfo ri : receivers) {
                if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) {
                    continue;
                }
                String pkg = ri.activityInfo.packageName;
                if (CellBroadcastReceiver.isPermissionRequestedByPreload(mContext, pkg,
                        PERMISSION_ACCESS_CELL_BROADCAST)) {
                    requestedByAnyPreload = true;
                    if (pm.checkPermission(PERMISSION_ACCESS_CELL_BROADCAST, pkg)
                            == PackageManager.PERMISSION_GRANTED) {
                        Log.d(TAG, "Found package " + pkg + " with permission granted.");
                        return pkg;
                    } else {
                        Log.e(TAG, "Security Exception: Package " + pkg
                                + " requested permission in preload but does not hold it.");
                        return null;
                    }
                }
            }
        }

        if (!requestedByAnyPreload) {
            if (receivers.size() == 1) {
                ResolveInfo ri = receivers.get(0);
                if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                    String pkg = ri.activityInfo.packageName;
                    Log.d(TAG, "Fallback: using single resolved package " + pkg);
                    return pkg;
                }
            } else {
                Log.e(TAG, "Security Exception: Cannot resolve single system config service. "
                        + "Found " + receivers.size() + " services.");
            }
        }
        return null;
    }

    /**
     * Checks if the dynamic config provider package is present and enabled.
     *
     * @param context the context to use for package manager queries
     * @return true if the provider package is present, false otherwise
     */
    public static boolean isConfigProviderPresent(Context context) {
        if (context == null) return false;
        try {
            Intent intent = new Intent(ACTION_CB_DYNAMIC_CONFIG_REQUEST);
            return new DynamicConfigManager(context).getConfigProviderPackage(intent) != null;
        } catch (Exception e) {
            Log.e(TAG, "isConfigProviderPresent: failed", e);
            return false;
        }
    }

    private void refreshAppState() {
        Log.d(TAG, "Refreshing application state with new dynamic configurations");

        CellBroadcastChannelManager.clearAllCellBroadcastChannelRanges();

        if (!mIsLiveUpdate && !sIsCarrierConfigUpdated) {
            Log.d(TAG,
                "Not a live update and not a carrier config change. Skipping eager execution.");
            return;
        }

        int subId = SubscriptionManager.getDefaultSubscriptionId();
        // If there is no valid SIM information, execution is deferred.
        if (subId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            Log.w(TAG, "Invalid subscription ID. Deferring state refresh until SIM is ready.");
            return;
        }

        Log.d(TAG,
            "Carrier config updated first and SIM is ready. Running platform initialization.");

        // 2. Synchronize updated default values into SharedPreferences.
        new CellBroadcastReceiver().initializeSharedPreference(mContext, subId);

        // 3. Notify telephony stack to re-register channels with the modem.
        CellBroadcastReceiver.startConfigServiceToEnableChannels(mContext);

        // Reset the flag after execution
        sIsCarrierConfigUpdated = false;

        Log.d(TAG, "Application state refresh complete");
    }
}
