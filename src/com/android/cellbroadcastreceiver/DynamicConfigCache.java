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

        expandConfigAliases(context);

        Log.d(TAG, "Cache updated with " + snapshot.getRegionalConfigsCount() + " regions");
    }

    private void expandConfigAliases(Context context) {
        if (context == null) return;
        Resources res = context.getResources();
        if (res == null) return;

        String[] aliases = null;
        try {
            aliases = res.getStringArray(R.array.dynamic_config_aliases);
        } catch (Exception e) {
            // Fallback for mocked contexts in unit tests missing resource configurations
            Log.d(TAG, "Skipping alias expansion, resources unavailable: " + e);
            return;
        }
        if (aliases == null) return;

        for (String alias : aliases) {
            if (alias == null || alias.trim().isEmpty()) continue;
            try {
                String[] parts = alias.split(":");
                if (parts.length == 2) {
                    String aliasRegion = parts[0].replace("mcc", "").replace("-mnc", "-");
                    String targetRegion = parts[1].replace("mcc", "").replace("-mnc", "-");
                    boolean applied = false;

                    if (mRegionalBoolConfigs.containsKey(targetRegion)) {
                        applied = true;
                        Map<String, Boolean> aliasMap = mRegionalBoolConfigs
                                .computeIfAbsent(aliasRegion, k -> new HashMap<>());
                        for (Map.Entry<String, Boolean> e : mRegionalBoolConfigs
                                .get(targetRegion).entrySet()) {
                            aliasMap.putIfAbsent(e.getKey(), e.getValue());
                        }
                    }
                    if (mRegionalStringConfigs.containsKey(targetRegion)) {
                        applied = true;
                        Map<String, String> aliasMap = mRegionalStringConfigs
                                .computeIfAbsent(aliasRegion, k -> new HashMap<>());
                        for (Map.Entry<String, String> e : mRegionalStringConfigs
                                .get(targetRegion).entrySet()) {
                            aliasMap.putIfAbsent(e.getKey(), e.getValue());
                        }
                    }
                    if (mRegionalIntConfigs.containsKey(targetRegion)) {
                        applied = true;
                        Map<String, Integer> aliasMap = mRegionalIntConfigs
                                .computeIfAbsent(aliasRegion, k -> new HashMap<>());
                        for (Map.Entry<String, Integer> e : mRegionalIntConfigs
                                .get(targetRegion).entrySet()) {
                            aliasMap.putIfAbsent(e.getKey(), e.getValue());
                        }
                    }
                    if (mRegionalStringOverrides.containsKey(targetRegion)) {
                        applied = true;
                        Map<String, String> aliasMap = mRegionalStringOverrides
                                .computeIfAbsent(aliasRegion, k -> new HashMap<>());
                        for (Map.Entry<String, String> e : mRegionalStringOverrides
                                .get(targetRegion).entrySet()) {
                            aliasMap.putIfAbsent(e.getKey(), e.getValue());
                        }
                    }
                    if (mRegionalStringArrayConfigs.containsKey(targetRegion)) {
                        applied = true;
                        Map<String, List<String>> aliasMap = mRegionalStringArrayConfigs
                                .computeIfAbsent(aliasRegion, k -> new HashMap<>());
                        for (Map.Entry<String, List<String>> e : mRegionalStringArrayConfigs
                                .get(targetRegion).entrySet()) {
                            aliasMap.putIfAbsent(e.getKey(), e.getValue());
                        }
                    }
                    if (applied) {
                        Log.d(TAG, "Copied dynamic config from " + targetRegion
                                + " to alias " + aliasRegion);
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Error applying dynamic config alias: " + alias, e);
            }
        }
        Log.d(TAG, "Expanded configurations for " + aliases.length + " symlinked aliases.");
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