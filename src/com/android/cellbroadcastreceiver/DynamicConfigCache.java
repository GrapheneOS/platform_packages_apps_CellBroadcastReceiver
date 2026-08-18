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

import android.content.Context;
import android.content.res.Resources;
import android.util.Log;

import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.DynamicConfigSnapshot;
import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.RegionalConfig;
import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.StringArray;
import com.android.internal.annotations.VisibleForTesting;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A thread-safe static cache that stores dynamic configurations for all countries/carriers.
 */
public class DynamicConfigCache {
    private static final String TAG = "DynamicConfigCache";
    private static final boolean VDBG = Log.isLoggable(TAG, Log.VERBOSE);

    private static DynamicConfigCache sInstance;

    // Outer Map key: region (MCC or MCC-MNC), Inner Map key: resource entry name
    private final Map<String, Map<String, Boolean>> mRegionalBoolConfigs = new HashMap<>();
    private final Map<String, Map<String, String>> mRegionalStringConfigs = new HashMap<>();
    private final Map<String, Map<String, Integer>> mRegionalIntConfigs = new HashMap<>();
    private final Map<String, Map<String, String>> mRegionalStringOverrides = new HashMap<>();
    private final Map<String, Map<String, List<String>>> mRegionalStringArrayConfigs =
        new HashMap<>();
    private String mVersion = "";

    private DynamicConfigCache() {}

    public static synchronized DynamicConfigCache getInstance() {
        if (sInstance == null) {
            sInstance = new DynamicConfigCache();
        }
        return sInstance;
    }

    public synchronized void updateFromSnapshot(Context context,
            DynamicConfigSnapshot snapshot) {
        if (snapshot == null) return;

        clear();
        mVersion = snapshot.getVersion();

        for (RegionalConfig config : snapshot.getRegionalConfigsList()) {
            String region = config.getMcc();

            mRegionalBoolConfigs.computeIfAbsent(region, k -> new HashMap<>())
                    .putAll(config.getBoolConfigsMap());
            mRegionalStringConfigs.computeIfAbsent(region, k -> new HashMap<>())
                    .putAll(config.getStringConfigsMap());
            mRegionalIntConfigs.computeIfAbsent(region, k -> new HashMap<>())
                    .putAll(config.getIntConfigsMap());
            mRegionalStringOverrides.computeIfAbsent(region, k -> new HashMap<>())
                    .putAll(config.getStringOverridesMap());

            Map<String, List<String>> stringArrays = mRegionalStringArrayConfigs
                    .computeIfAbsent(region, k -> new HashMap<>());
            for (Map.Entry<String, StringArray> entry :
                    config.getStringArrayConfigsMap().entrySet()) {
                stringArrays.put(entry.getKey(), new ArrayList<>(entry.getValue().getValuesList()));
            }

            Log.d(TAG, "Merged config for region: " + region);
        }

        if (VDBG) {
            Log.v(TAG, "mRegionalBoolConfigs: " + mRegionalBoolConfigs);
            Log.v(TAG, "mRegionalStringConfigs: " + mRegionalStringConfigs);
            Log.v(TAG, "mRegionalIntConfigs: " + mRegionalIntConfigs);
            Log.v(TAG, "mRegionalStringOverrides: " + mRegionalStringOverrides);
            Log.v(TAG, "mRegionalStringArrayConfigs: " + mRegionalStringArrayConfigs);
        }

        Log.d(TAG, "Cache updated with " + snapshot.getRegionalConfigsCount() + " regions");
    }

    @VisibleForTesting
    public synchronized void clear() {
        mRegionalBoolConfigs.clear();
        mRegionalStringConfigs.clear();
        mRegionalIntConfigs.clear();
        mRegionalStringOverrides.clear();
        mRegionalStringArrayConfigs.clear();
        mVersion = "";
        Log.d(TAG, "Cache cleared");
    }

    @VisibleForTesting
    public synchronized Boolean getBoolean(String region, String key) {
        Map<String, Boolean> config = mRegionalBoolConfigs.get(region);
        return (config != null) ? config.get(key) : null;
    }

    @VisibleForTesting
    public synchronized String getString(String region, String key) {
        Map<String, String> config = mRegionalStringConfigs.get(region);
        return (config != null) ? config.get(key) : null;
    }

    @VisibleForTesting
    public synchronized Integer getInt(String region, String key) {
        Map<String, Integer> config = mRegionalIntConfigs.get(region);
        return (config != null) ? config.get(key) : null;
    }

    @VisibleForTesting
    public synchronized String getStringOverride(String region, String resName) {
        Map<String, String> config = mRegionalStringOverrides.get(region);
        return (config != null) ? config.get(resName) : null;
    }

    @VisibleForTesting
    public synchronized List<String> getStringArray(String region, String key) {
        Map<String, List<String>> config = mRegionalStringArrayConfigs.get(region);
        return (config != null) ? config.get(key) : null;
    }

    public synchronized String getAnyStringOverride(String region, String resName) {
        String override = getStringOverride(region, resName);
        if (override != null) return override;
        return getString(region, resName);
    }

    public synchronized String getVersion() {
        return mVersion;
    }
}