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

package com.android.cellbroadcastreceiver.unit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import android.content.Context;
import android.content.res.Resources;
import com.android.cellbroadcastreceiver.R;

import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.DynamicConfigSnapshot;
import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.RegionalConfig;
import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.StringArray;
import com.android.cellbroadcastreceiver.DynamicConfigCache;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import java.util.List;

@RunWith(JUnit4.class)
public class DynamicConfigCacheTest {

    private DynamicConfigCache mCache;
    private Context mMockContext;
    private Resources mMockResources;

    @Before
    public void setUp() {
        mMockContext = mock(Context.class);
        mMockResources = mock(Resources.class);
        when(mMockContext.getResources()).thenReturn(mMockResources);
        when(mMockResources.getStringArray(R.array.dynamic_config_aliases))
                .thenReturn(new String[]{"mcc311:mcc310"});
        mCache = DynamicConfigCache.getInstance();
        mCache.clear();
    }

    @Test
    public void testGetInstance_returnsSameSingleton() {
        DynamicConfigCache instance1 = DynamicConfigCache.getInstance();
        DynamicConfigCache instance2 = DynamicConfigCache.getInstance();
        assertSame("getInstance should return the same singleton object", instance1, instance2);
    }

    @Test
    public void testUpdateFromSnapshot_populatesAllMaps() {
        StringArray stringArray =
                StringArray.newBuilder()
                .addValues("val1").addValues("val2").build();

        RegionalConfig config =
                RegionalConfig.newBuilder()
                .setMcc("310")
                .putBoolConfigs("test_bool", true)
                .putStringConfigs("test_string", "config_value")
                .putIntConfigs("test_int", 42)
                .putStringOverrides("test_override", "override_value")
                .putStringArrayConfigs("test_array", stringArray)
                .build();

        DynamicConfigSnapshot snapshot =
                DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(config)
                .build();

        mCache.updateFromSnapshot(mMockContext, snapshot);

        assertTrue(mCache.getBoolean("310", "test_bool"));
        assertEquals("config_value", mCache.getString("310", "test_string"));
        assertEquals(Integer.valueOf(42), mCache.getInt("310", "test_int"));
        assertEquals("override_value", mCache.getStringOverride("310", "test_override"));

        List<String> cachedArray = mCache.getStringArray("310", "test_array");
        assertNotNull(cachedArray);
        assertEquals(2, cachedArray.size());
        assertEquals("val1", cachedArray.get(0));
    }

    @Test
    public void testUpdateFromSnapshot_withNull_doesNotCrash() {
        // First populate
        RegionalConfig config =
                RegionalConfig.newBuilder()
                .setMcc("310")
                .putBoolConfigs("test_bool", true)
                .build();
        DynamicConfigSnapshot snapshot =
                DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(config)
                .build();
        mCache.updateFromSnapshot(mMockContext, snapshot);
        assertNotNull(mCache.getBoolean("310", "test_bool"));

        // Then update with null (should just return safely)
        mCache.updateFromSnapshot(mMockContext, null);

        // Verify still there
        assertNotNull(mCache.getBoolean("310", "test_bool"));
    }

    @Test
    public void testClear_removesAllEntries() {
        RegionalConfig config =
                RegionalConfig.newBuilder()
                .setMcc("310")
                .putBoolConfigs("test_bool", true)
                .putStringConfigs("test_string", "config_value")
                .build();
        DynamicConfigSnapshot snapshot =
                DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(config)
                .build();
        mCache.updateFromSnapshot(mMockContext, snapshot);

        mCache.clear();

        assertNull(mCache.getBoolean("310", "test_bool"));
        assertNull(mCache.getString("310", "test_string"));
        assertNull(mCache.getInt("310", "test_int"));
        assertNull(mCache.getStringOverride("310", "test_override"));
        assertNull(mCache.getStringArray("310", "test_array"));
    }

    @Test
    public void testUpdateFromSnapshot_clearsOldData() {
        // Populate with initial snapshot containing "old_key"
        RegionalConfig config1 = RegionalConfig.newBuilder()
                .setMcc("310")
                .putBoolConfigs("old_key", true)
                .build();
        mCache.updateFromSnapshot(mMockContext, DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(config1).build());

        assertTrue(mCache.getBoolean("310", "old_key"));

        // Populate with new snapshot containing only "new_key"
        RegionalConfig config2 = RegionalConfig.newBuilder()
                .setMcc("310")
                .putBoolConfigs("new_key", true)
                .build();
        mCache.updateFromSnapshot(mMockContext, DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(config2).build());

        // Verify "old_key" was cleared out and "new_key" exists
        assertNull(mCache.getBoolean("310", "old_key"));
        assertTrue(mCache.getBoolean("310", "new_key"));
    }

    @Test
    public void testGetters_returnNullForMissingKeys() {
        assertNull(mCache.getBoolean("310", "missing_key"));
        assertNull(mCache.getString("310", "missing_key"));
        assertNull(mCache.getInt("310", "missing_key"));
        assertNull(mCache.getStringOverride("310", "missing_key"));
        assertNull(mCache.getStringArray("310", "missing_key"));
    }

    @Test
    public void testGetAnyStringOverride_returnsOverrideFirst() {
        RegionalConfig config = RegionalConfig.newBuilder()
                .setMcc("310")
                .putStringOverrides("test_res", "OverrideValue")
                .putStringConfigs("test_res", "StringConfigValue")
                .build();
        DynamicConfigSnapshot snapshot = DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(config)
                .build();
        mCache.updateFromSnapshot(mMockContext, snapshot);

        // Should return override because it takes precedence
        assertEquals("OverrideValue", mCache.getAnyStringOverride("310", "test_res"));
    }

    @Test
    public void testGetAnyStringOverride_fallsBackToStringConfig() {
        RegionalConfig config = RegionalConfig.newBuilder()
                .setMcc("310")
                // No string override defined
                .putStringConfigs("test_res", "StringConfigValue")
                .build();
        DynamicConfigSnapshot snapshot = DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(config)
                .build();
        mCache.updateFromSnapshot(mMockContext, snapshot);

        // Should fall back to string config
        assertEquals("StringConfigValue", mCache.getAnyStringOverride("310", "test_res"));
    }

    @Test
    public void testGetVersion_returnsCorrectVersion() {
        DynamicConfigSnapshot snapshot = DynamicConfigSnapshot.newBuilder()
                .setVersion("3740_12345")
                .build();
        mCache.updateFromSnapshot(mMockContext, snapshot);

        assertEquals("3740_12345", mCache.getVersion());
    }

    @Test
    public void testClear_removesVersion() {
        DynamicConfigSnapshot snapshot = DynamicConfigSnapshot.newBuilder()
                .setVersion("3740_12345")
                .build();
        mCache.updateFromSnapshot(mMockContext, snapshot);
        assertEquals("3740_12345", mCache.getVersion());

        mCache.clear();
        assertEquals("", mCache.getVersion());
    }
}
