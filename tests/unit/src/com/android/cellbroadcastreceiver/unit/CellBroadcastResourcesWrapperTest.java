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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.TypedValue;

import androidx.test.platform.app.InstrumentationRegistry;

import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.DynamicConfigSnapshot;
import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.RegionalConfig;
import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.StringArray;
import com.android.cellbroadcastreceiver.CellBroadcastResourcesWrapper;
import com.android.cellbroadcastreceiver.DynamicConfigCache;
import com.android.cellbroadcastreceiver.R;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class CellBroadcastResourcesWrapperTest {

    private Context mContext;
    private Resources mMockResources;
    private DynamicConfigCache mCache;
    private CellBroadcastResourcesWrapper mWrapper;

    private static final int BASE_COOKIE = 100;
    private static final int RRO_COOKIE = 200;

    @Before
    public void setUp() throws Exception {
        mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context context = mContext;
        mMockResources = spy(context.getResources());

        Configuration mockConfig = new Configuration();
        mockConfig.mcc = 310;
        mockConfig.mnc = 999;
        mockConfig.locale = java.util.Locale.US;
        doReturn(mockConfig).when(mMockResources).getConfiguration();

        mCache = DynamicConfigCache.getInstance();
        mCache.clear();

        // Setup base apex cookie resolution using the non-overlayable resource
        doAnswer(invocation -> {
            TypedValue tv = invocation.getArgument(1);
            tv.assetCookie = BASE_COOKIE;
            return null;
        }).when(mMockResources).getValue(eq(R.bool.master_toggle_enabled_default),
            any(TypedValue.class), anyBoolean());

        mWrapper = spy(new CellBroadcastResourcesWrapper(mContext, mMockResources));
        mWrapper.setDefaultResources(mMockResources);
    }

    @After
    public void tearDown() {
        if (mCache != null) {
            mCache.clear();
        }
    }

    private void mockResourceValue(int resId, int cookie, Object val) {
        doAnswer(invocation -> {
            TypedValue tv = invocation.getArgument(1);
            tv.assetCookie = cookie;
            return null;
        }).when(mMockResources).getValue(eq(resId), any(TypedValue.class), anyBoolean());

        if (val instanceof Boolean) {
            doReturn((Boolean) val).when(mMockResources).getBoolean(resId);
        } else if (val instanceof String) {
            doReturn((String) val).when(mMockResources).getString(resId);
            doReturn((CharSequence) val).when(mMockResources).getText(resId);
        } else if (val instanceof Integer) {
            doReturn((Integer) val).when(mMockResources).getInteger(resId);
        }
    }

    private void updateCacheWithSnapshot(RegionalConfig config) {
        DynamicConfigSnapshot snapshot =
            DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(config)
                .build();
        mCache.updateFromSnapshot(mContext, snapshot);
    }

    @Test
    public void testGetBoolean_OemRroTakesPriority() {
        int resId = R.bool.show_main_switch_settings;
        // Mock OEM RRO overriding the boolean to false
        mockResourceValue(resId, RRO_COOKIE, false);

        // Populate cache to try and override it to true
        doReturn("show_main_switch_settings").when(mMockResources).getResourceEntryName(resId);
        RegionalConfig config =
            RegionalConfig.newBuilder()
                .setMcc("310")
                .putBoolConfigs("show_main_switch_settings", true)
                .build();
        updateCacheWithSnapshot(config);

        // Verify the wrapper ignores the cache and returns the OEM RRO value
        assertFalse(mWrapper.getBoolean(resId));
    }

    @Test
    public void testGetBoolean_DynamicConfigOverridesBase() {
        int resId = R.bool.show_main_switch_settings;
        // Mock Base APK having the boolean as false
        mockResourceValue(resId, BASE_COOKIE, false);

        // Populate cache to override it to true
        doReturn("show_main_switch_settings").when(mMockResources).getResourceEntryName(resId);
        RegionalConfig config =
            RegionalConfig.newBuilder()
                .setMcc("310")
                .putBoolConfigs("show_main_switch_settings", true)
                .build();
        updateCacheWithSnapshot(config);

        // Verify the wrapper returns the dynamic config value
        assertTrue(mWrapper.getBoolean(resId));
    }

    @Test
    public void testGetBoolean_FallbackToBase() {
        int resId = R.bool.show_main_switch_settings;
        // Mock Base APK having the boolean as true
        mockResourceValue(resId, BASE_COOKIE, true);

        // Ensure cache is empty
        doReturn("show_main_switch_settings").when(mMockResources).getResourceEntryName(resId);

        // Verify the wrapper falls back to the base value
        assertTrue(mWrapper.getBoolean(resId));
    }

    @Test
    public void testGetString_DynamicConfigOverridesBase() {
        int resId = R.string.button_dismiss;
        mockResourceValue(resId, BASE_COOKIE, "Default Title");

        RegionalConfig config =
            RegionalConfig.newBuilder()
                .setMcc("310-999-en")
                .putStringConfigs("button_dismiss", "Cloud Title")
                .build();
        updateCacheWithSnapshot(config);

        assertEquals("Cloud Title", mWrapper.getString(resId));
    }

    @Test
    public void testGetString_FallbackHierarchyRespected() {
        int resId = R.string.button_dismiss;
        mockResourceValue(resId, BASE_COOKIE, "Default Title");

        Configuration mockConfig = new Configuration();
        mockConfig.mcc = 310;
        mockConfig.mnc = 999;
        mockConfig.locale = java.util.Locale.ENGLISH;
        doReturn(mockConfig).when(mMockResources).getConfiguration();

        RegionalConfig mccConfig = RegionalConfig.newBuilder()
                .setMcc("310").putStringOverrides("button_dismiss", "MCC Level").build();
        RegionalConfig mccMncConfig = RegionalConfig.newBuilder()
                .setMcc("310-999").putStringOverrides("button_dismiss", "MCC-MNC Level").build();
        RegionalConfig mccLangConfig = RegionalConfig.newBuilder()
                .setMcc("310-en").putStringOverrides("button_dismiss", "MCC-Lang Level").build();
        RegionalConfig fullConfig = RegionalConfig.newBuilder()
                .setMcc("310-999-en").putStringOverrides("button_dismiss", "Full Level").build();

        // 1. Only MCC is present -> Should return MCC value
        mCache.updateFromSnapshot(mContext, DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(mccConfig).build());
        assertEquals("MCC Level", mWrapper.getString(resId));

        // 2. Add MCC-MNC -> Should return MCC-MNC value
        mCache.updateFromSnapshot(mContext, DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(mccConfig).addRegionalConfigs(mccMncConfig).build());
        assertEquals("MCC-MNC Level", mWrapper.getString(resId));

        // 3. Add MCC-Language -> Should return MCC-Language value
        mCache.updateFromSnapshot(mContext, DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(mccConfig).addRegionalConfigs(mccMncConfig)
                .addRegionalConfigs(mccLangConfig).build());
        assertEquals("MCC-Lang Level", mWrapper.getString(resId));

        // 4. Add MCC-MNC-Language -> Should return MCC-MNC-Language value
        mCache.updateFromSnapshot(mContext, DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(mccConfig).addRegionalConfigs(mccMncConfig)
                .addRegionalConfigs(mccLangConfig).addRegionalConfigs(fullConfig).build());
        assertEquals("Full Level", mWrapper.getString(resId));
    }

    @Test
    public void testGetInteger_DynamicConfigOverridesBase() {
        int resId = R.integer.first_reminder_interval_in_min;
        mockResourceValue(resId, BASE_COOKIE, 10);

        doReturn("first_reminder_interval_in_min").when(mMockResources).getResourceEntryName(resId);
        RegionalConfig config =
            RegionalConfig.newBuilder()
                .setMcc("310")
                .putIntConfigs("first_reminder_interval_in_min", 20)
                .build();
        updateCacheWithSnapshot(config);

        assertEquals(20, mWrapper.getInteger(resId));
    }

    @Test
    public void testGetStringArray_DynamicConfigOverridesBase() {
        int resId = R.array.additional_cbs_channels_strings;
        String[] baseArray = new String[]{"100"};
        doAnswer(invocation -> {
            TypedValue tv = invocation.getArgument(1);
            tv.assetCookie = BASE_COOKIE;
            return null;
        }).when(mMockResources).getValue(eq(resId), any(TypedValue.class), anyBoolean());
        doReturn(baseArray).when(mMockResources).getStringArray(resId);

        doReturn("additional_cbs_channels_strings")
            .when(mMockResources).getResourceEntryName(resId);
        StringArray dynamicArray =
            StringArray.newBuilder()
                .addValues("200").addValues("300").build();
        RegionalConfig config =
            RegionalConfig.newBuilder()
                .setMcc("310")
                .putStringArrayConfigs("additional_cbs_channels_strings", dynamicArray)
                .build();
        updateCacheWithSnapshot(config);

        String[] result = mWrapper.getStringArray(resId);
        assertEquals(2, result.length);
        assertEquals("200", result[0]);
        assertEquals("300", result[1]);
    }

    @Test
    public void testGetText_StringOverrideTakesPriorityOverString() {
        int resId = R.string.button_dismiss;
        mockResourceValue(resId, BASE_COOKIE, "Default Title");

        // Put both an override AND a normal string in cache
        RegionalConfig config =
            RegionalConfig.newBuilder()
                .setMcc("310-999")
                .putStringConfigs("button_dismiss", "Normal Cloud String")
                .putStringOverrides("button_dismiss", "Urgent Cloud Override")
                .build();
        updateCacheWithSnapshot(config);

        // getText should return the StringOverride if present
        assertEquals("Urgent Cloud Override", mWrapper.getText(resId).toString());
    }

    @Test
    public void testGetText_FallbackToString() {
        int resId = R.string.button_dismiss;
        mockResourceValue(resId, BASE_COOKIE, "Default Title");

        // Put ONLY a normal string in cache, no override
        RegionalConfig config =
            RegionalConfig.newBuilder()
                .setMcc("310")
                .putStringConfigs("button_dismiss", "Normal Cloud String")
                .build();
        updateCacheWithSnapshot(config);

        // getText should return the normal string if override is not present
        assertEquals("Normal Cloud String", mWrapper.getText(resId).toString());
    }

    @Test
    public void testIsOemRroActive_BaseResourceNotFound_ReturnsFalse() {
        int resId = R.bool.show_main_switch_settings;

        // Populate cache to override it to true
        doReturn("show_main_switch_settings").when(mMockResources).getResourceEntryName(resId);
        RegionalConfig config =
            RegionalConfig.newBuilder()
                .setMcc("310")
                .putBoolConfigs("show_main_switch_settings", true)
                .build();
        updateCacheWithSnapshot(config);

        doThrow(new Resources.NotFoundException()).when(mMockResources)
            .getValue(eq(resId), any(TypedValue.class), anyBoolean());
        // Verify it falls back to cache since OEM check failed gracefully
        assertTrue(mWrapper.getBoolean(resId));
    }

    @Test
    public void testGetString_FallbackToApkTranslationWhenAvailable() {
        int resId = R.string.button_dismiss;
        mockResourceValue(resId, BASE_COOKIE, "Default Dismiss (EN)");

        // Mock current locale to Japanese
        Configuration mockConfig = new Configuration();
        mockConfig.mcc = 450;
        mockConfig.locale = java.util.Locale.JAPANESE;
        doReturn(mockConfig).when(mMockResources).getConfiguration();
        doReturn("Japanese Dismiss").when(mMockResources).getString(resId);
        doReturn("Japanese Dismiss").when(mMockResources).getText(resId);

        // Mock default resources (representing Locale.ROOT / English fallback in APK)
        Resources mockDefaultResources = mock(Resources.class);
        Configuration mockDefaultConfig = new Configuration(mockConfig);
        mockDefaultConfig.setLocale(java.util.Locale.ROOT);
        doReturn(mockDefaultConfig).when(mockDefaultResources).getConfiguration();
        doReturn("Default Dismiss (EN)").when(mockDefaultResources).getText(resId);
        mWrapper.setDefaultResources(mockDefaultResources);

        // Mock PB overrides: only generic "450" has override, no "450-ja"
        doReturn("button_dismiss").when(mMockResources).getResourceEntryName(resId);
        RegionalConfig config = RegionalConfig.newBuilder()
                .setMcc("450")
                .putStringOverrides("button_dismiss", "Generic Override (EN)")
                .build();
        updateCacheWithSnapshot(config);

        // Since APK has translation ("Japanese Dismiss" != "Default Dismiss (EN)"),
        // it should skip generic "450" override and return APK's Japanese translation.
        assertEquals("Japanese Dismiss", mWrapper.getString(resId));
    }

    @Test
    public void testGetString_FallbackToGenericOverrideWhenApkTranslationNotAvailable() {
        int resId = R.string.button_dismiss;
        mockResourceValue(resId, BASE_COOKIE, "Default Dismiss (EN)");

        // Mock current locale to Japanese
        Configuration mockConfig = new Configuration();
        mockConfig.mcc = 450;
        mockConfig.locale = java.util.Locale.JAPANESE;
        doReturn(mockConfig).when(mMockResources).getConfiguration();

        // Mock APK behavior when translation is NOT available:
        // mBaseResources.getString() falls back to default English string in APK.
        doReturn("Default Dismiss (EN)").when(mMockResources).getString(resId);
        doReturn("Default Dismiss (EN)").when(mMockResources).getText(resId);

        // Mock default resources (also returns default English string)
        Resources mockDefaultResources = mock(Resources.class);
        Configuration mockDefaultConfig = new Configuration(mockConfig);
        mockDefaultConfig.setLocale(java.util.Locale.ROOT);
        doReturn(mockDefaultConfig).when(mockDefaultResources).getConfiguration();
        doReturn("Default Dismiss (EN)").when(mockDefaultResources).getText(resId);
        mWrapper.setDefaultResources(mockDefaultResources);

        // Mock PB overrides: generic "450" has override
        doReturn("button_dismiss").when(mMockResources).getResourceEntryName(resId);
        RegionalConfig config = RegionalConfig.newBuilder()
                .setMcc("450")
                .putStringOverrides("button_dismiss", "Generic Override (EN)")
                .build();
        updateCacheWithSnapshot(config);

        // Since APK does NOT have translation ("Default Dismiss (EN)" == "Default Dismiss (EN)"),
        // it should fallback to generic "450" override and return "Generic Override (EN)".
        assertEquals("Generic Override (EN)", mWrapper.getString(resId));
    }

    @Test
    public void testGetBoolean_EvaluatesDynamicConfigAlias_MccMnc() {
        // mcc310-mnc150 is aliased to mcc310-mnc410 natively in config.xml
        Configuration mockConfig = new Configuration();
        mockConfig.mcc = 310;
        mockConfig.mnc = 150;
        doReturn(mockConfig).when(mMockResources).getConfiguration();

        mockResourceValue(R.bool.show_cmas_messages_in_priority_order, BASE_COOKIE, false);
        doReturn("show_cmas_messages_in_priority_order").when(mMockResources).getResourceEntryName(
                R.bool.show_cmas_messages_in_priority_order);

        RegionalConfig config = RegionalConfig.newBuilder()
                .setMcc("310-410")
                .putBoolConfigs("show_cmas_messages_in_priority_order", true)
                .build();
        mCache.updateFromSnapshot(mContext, DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(config).build());

        CellBroadcastResourcesWrapper freshWrapper = new CellBroadcastResourcesWrapper(
                mContext, mMockResources);
        freshWrapper.setDefaultResources(mMockResources);
        assertTrue(freshWrapper.getBoolean(R.bool.show_cmas_messages_in_priority_order));
    }

    @Test
    public void testGetString_EvaluatesDynamicConfigAlias_Mcc() {
        // mcc308 is aliased to mcc208 natively in config.xml
        Configuration mockConfig = new Configuration();
        mockConfig.mcc = 308;
        mockConfig.mnc = Configuration.MNC_ZERO;
        doReturn(mockConfig).when(mMockResources).getConfiguration();

        mockResourceValue(R.string.cmas_amber_alert, BASE_COOKIE, "Base String");
        doReturn("cmas_amber_alert").when(mMockResources)
                .getResourceEntryName(R.string.cmas_amber_alert);

        RegionalConfig config = RegionalConfig.newBuilder()
                .setMcc("208")
                .putStringConfigs("cmas_amber_alert", "Overridden Alias String")
                .build();
        mCache.updateFromSnapshot(mContext, DynamicConfigSnapshot.newBuilder()
                .addRegionalConfigs(config).build());

        CellBroadcastResourcesWrapper freshWrapper = new CellBroadcastResourcesWrapper(
                mContext, mMockResources);
        freshWrapper.setDefaultResources(mMockResources);
        assertEquals("Overridden Alias String", freshWrapper.getString(R.string.cmas_amber_alert));
    }
}