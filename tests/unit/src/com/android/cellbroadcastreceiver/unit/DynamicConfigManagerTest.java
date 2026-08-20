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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;

import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_FAILURE_REASON_CRC32_MISMATCH;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_FAILURE_REASON_NONE;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_FAILURE_REASON_SIZE_DISCREPANCY;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_FAILURE_REASON_UNKNOWN;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_FAILURE_REASON_VERSION_MISMATCH;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.CONFIG_UPDATE_PROCESS_OUTCOME_SUCCESS;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.PAYLOAD_PRESENCE_STATE_HAS_CONTENT;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.PAYLOAD_PRESENCE_STATE_NO_CONTENT_DEFAULT;
import static com.android.cellbroadcastservice.CellBroadcastMetrics.PAYLOAD_PRESENCE_STATE_UNKNOWN;

import com.android.cellbroadcastreceiver.CellBroadcastReceiverMetrics;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ModuleInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.UserManager;

import androidx.test.core.app.ApplicationProvider;

import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.DynamicConfigSnapshot;
import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.RegionalConfig;
import com.android.cellbroadcastreceiver.CellBroadcastDynamicConfigProto.StringArray;
import com.android.cellbroadcastreceiver.DynamicConfigManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Collections;
import java.util.zip.CRC32;
import java.lang.reflect.Field;
import static org.mockito.ArgumentMatchers.anyString;

public class DynamicConfigManagerTest extends CellBroadcastTest {
    private android.test.mock.MockContentResolver mMockContentResolver;
    @Mock
    private CellBroadcastReceiverMetrics mMockMetrics;
    private TestContentProvider mTestContentProvider;

    private Context mContextForManager;
    private File mTestFilesDir;
    private File mTestDeFilesDir;

    @Mock
    private UserManager mUserManager;

    private FakeSharedPreferences mFakeSharedPreferences = new FakeSharedPreferences();
    private FakeSharedPreferences mFakeDeSharedPreferences = new FakeSharedPreferences();

    public class TestContext extends android.content.ContextWrapper {
        private final Context mMockContext;
        private final File mFilesDir;
        private final File mDeFilesDir;
        private final android.content.SharedPreferences mPrefs;
        private final android.content.SharedPreferences mDePrefs;
        private final Context mDeContext;

        public class DeContextWrapper extends android.content.ContextWrapper {
            public DeContextWrapper(Context base) {
                super(base);
            }
            @Override
            public android.content.ComponentName startService(android.content.Intent service) {
                return mMockContext.startService(service);
            }
        }

        public TestContext(Context base, Context mockContext, File filesDir, File deFilesDir,
                android.content.SharedPreferences prefs,
                android.content.SharedPreferences dePrefs) {
            super(base);
            mMockContext = mockContext;
            mFilesDir = filesDir;
            mDeFilesDir = deFilesDir;
            mPrefs = prefs;
            mDePrefs = dePrefs;
            mDeContext = org.mockito.Mockito.spy(new DeContextWrapper(base));
            org.mockito.Mockito.doReturn(mDeFilesDir).when(mDeContext).getFilesDir();
            org.mockito.Mockito.doReturn(mDePrefs).when(mDeContext).getSharedPreferences(
                    org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.anyInt());
            org.mockito.Mockito.doReturn(mDeContext).when(mDeContext).getApplicationContext();
        }

        @Override
        public PackageManager getPackageManager() {
            PackageManager pm = mMockContext.getPackageManager();
            return pm != null ? pm : super.getPackageManager();
        }

        @Override
        public ContentResolver getContentResolver() {
            return mMockContentResolver;
        }

        @Override
        public File getFilesDir() {
            return mFilesDir;
        }

        @Override
        public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
            return mPrefs;
        }

        @Override
        public Context createDeviceProtectedStorageContext() {
            return mDeContext;
        }

        @Override
        public Object getSystemService(String name) {
            Object service = mMockContext.getSystemService(name);
            return service != null ? service : super.getSystemService(name);
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public android.content.ComponentName startService(android.content.Intent service) {
            return mMockContext.startService(service);
        }

        @Override
        public void sendBroadcast(android.content.Intent intent) {
            mMockContext.sendBroadcast(intent);
        }
    }

    private static class TestContentProvider extends android.content.ContentProvider {
        private byte[] mPayload;

        void setPayload(byte[] payload) {
            mPayload = payload;
        }

        @Override
        public android.content.res.AssetFileDescriptor openAssetFile(Uri uri, String mode)
                throws java.io.FileNotFoundException {
            if (mPayload == null) {
                throw new java.io.FileNotFoundException("Payload is null");
            }
            try {
                File tempFile = File.createTempFile("mock_cp", ".pb",
                        androidx.test.core.app.ApplicationProvider.getApplicationContext()
                                .getCacheDir());
                java.nio.file.Files.write(tempFile.toPath(), mPayload);
                return new android.content.res.AssetFileDescriptor(
                        android.os.ParcelFileDescriptor.open(tempFile,
                                android.os.ParcelFileDescriptor.MODE_READ_ONLY),
                        0, android.content.res.AssetFileDescriptor.UNKNOWN_LENGTH);
            } catch (Exception e) {
                throw new java.io.FileNotFoundException(e.getMessage());
            }
        }

        @Override
        public boolean onCreate() {
            return true;
        }
        @Override
        public android.database.Cursor query(
                Uri u, String[] p, String s, String[] a, String so) {
            return null;
        }
        @Override
        public String getType(Uri u) {
            return null;
        }
        @Override
        public Uri insert(Uri u, android.content.ContentValues v) {
            return null;
        }
        @Override
        public int delete(Uri u, String s, String[] a) {
            return 0;
        }
        @Override
        public int update(Uri u, android.content.ContentValues v, String s, String[] a) {
            return 0;
        }
    }

    @Before
    public void setUp() throws Exception {
        super.setUp(this.getClass().getSimpleName());
        MockitoAnnotations.initMocks(this);

        mTestFilesDir = java.nio.file.Files.createTempDirectory("test_ce_files").toFile();
        mTestDeFilesDir = java.nio.file.Files.createTempDirectory("test_de_files").toFile();

        mMockContentResolver = new android.test.mock.MockContentResolver(
                ApplicationProvider.getApplicationContext());
        mTestContentProvider = new TestContentProvider();
        android.content.pm.ProviderInfo providerInfo = new android.content.pm.ProviderInfo();
        providerInfo.authority = "mock";
        mTestContentProvider.attachInfo(ApplicationProvider.getApplicationContext(), providerInfo);
        mMockContentResolver.addProvider("mock", mTestContentProvider);

        mContextForManager = new TestContext(
                ApplicationProvider.getApplicationContext(), mContext,
                mTestFilesDir, mTestDeFilesDir, mFakeSharedPreferences, mFakeDeSharedPreferences);

        doReturn(mPackageManager).when(mContext).getPackageManager();
        doReturn(mMockContentResolver).when(mContext).getContentResolver();
        doReturn(mUserManager).when(mContext).getSystemService(Context.USER_SERVICE);
        doReturn(Context.USER_SERVICE).when(mContext).getSystemServiceName(UserManager.class);
        doReturn(mContextForManager).when(mContext).createDeviceProtectedStorageContext();

        // Default: unlocked
        doReturn(true).when(mUserManager).isUserUnlocked();

        // Setup mock package info for version matching (default "3720")
        PackageInfo pkgInfo = new PackageInfo();
        pkgInfo.setLongVersionCode(372000000L);
        doReturn(pkgInfo).when(mPackageManager).getPackageInfo(eq("com.android.cellbroadcast"),
                anyInt());

        // Mock getInstalledModules to return our APEX package
        ModuleInfo mockModule = new ModuleInfo().setPackageName("com.android.cellbroadcast");
        doReturn(Collections.singletonList(mockModule)).when(mPackageManager).getInstalledModules(
                anyInt());

        setupMockProviderResolution("com.android.providers.config");
        Field metricsField = CellBroadcastReceiverMetrics.class.getDeclaredField("sCbrMetrics");
        metricsField.setAccessible(true);
        metricsField.set(null, mMockMetrics);

        resetState();
    }

    @After
    public void tearDown() throws Exception {
        deleteDir(mTestFilesDir);
        resetState();
        Field metricsField = CellBroadcastReceiverMetrics.class.getDeclaredField("sCbrMetrics");
        metricsField.setAccessible(true);
        metricsField.set(null, null);
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        super.tearDown();
    }

    private void resetState() throws Exception {
        DynamicConfigManager.sIsUpdating.set(false);
        DynamicConfigManager.sCachedApexVersionPrefix = null;

        mFakeSharedPreferences.edit().clear().commit();
        mFakeSharedPreferences.edit().clear().commit();
    }

    private void deleteDir(File dir) {
        if (dir.exists()) {
            for (File file : dir.listFiles()) {
                if (file.isDirectory()) {
                    deleteDir(file);
                } else {
                    file.delete();
                }
            }
            dir.delete();
        }
    }

    private byte[] createTestConfigPayload(String version) {
        return DynamicConfigSnapshot.newBuilder()
                .setVersion(version)
                .build()
                .toByteArray();
    }

    private byte[] createTestConfigPayloadWithChannels(String version, String channelRange) {
        StringArray ranges = StringArray.newBuilder().addValues(channelRange).build();
        RegionalConfig regionalConfig = RegionalConfig.newBuilder()
                .putStringArrayConfigs("additional_cbs_channels_strings", ranges)
                .build();
        return DynamicConfigSnapshot.newBuilder()
                .setVersion(version)
                .addRegionalConfigs(regionalConfig)
                .build()
                .toByteArray();
    }

    private void setupMockProviderResolution(String pkgName) {
        ResolveInfo ri = new ResolveInfo();
        ri.activityInfo = new ActivityInfo();
        ri.activityInfo.packageName = pkgName;
        doReturn(Collections.singletonList(ri)).when(mPackageManager)
                .queryBroadcastReceivers(any(Intent.class), anyInt());
    }

    @Test
    public void testLoadOrRequestConfig_NoFile_StateUnknown_RequestsConfig() throws Exception {
        setupMockProviderResolution("com.android.providers.config");
        mFakeSharedPreferences.edit().putInt("config_state", 0).commit(); // STATE_UNKNOWN

        DynamicConfigManager.loadOrRequestConfig(mContextForManager);

        // Verify request was sent with a timeout
        verify(mContext, org.mockito.Mockito.timeout(500)).sendBroadcast(any(Intent.class));
    }

    @Test
    public void testLoadOrRequestConfig_NoFile_StateEmpty_NoRequest() throws Exception {
        mFakeSharedPreferences.edit().putInt("config_state", 1).commit(); // STATE_EMPTY

        DynamicConfigManager.loadOrRequestConfig(mContextForManager);

        verify(mContext, org.mockito.Mockito.after(200).never()).sendBroadcast(any(Intent.class));
    }

    @Test
    public void testLoadOrRequestConfig_WithValidFile_LoadsCache() throws Exception {
        byte[] payload = createTestConfigPayload("3720_1234567890");
        File file = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(payload);
        }

        mFakeSharedPreferences.edit().putInt("config_state", 2).commit(); // STATE_APPLIED

        DynamicConfigManager.loadOrRequestConfig(mContextForManager);

        // Verify no request sent
        verify(mContext, org.mockito.Mockito.after(200).never()).sendBroadcast(any(Intent.class));
    }

    @Test
    public void testLoadOrRequestConfig_WithInvalidVersionFile_DeletesAndRequests()
            throws Exception {
        setupMockProviderResolution("com.android.providers.config");
        byte[] payload = createTestConfigPayload("3710_1234567890"); // Old version
        File file = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(payload);
        }

        mFakeSharedPreferences.edit().putInt("config_state", 2).commit(); // STATE_APPLIED

        DynamicConfigManager.loadOrRequestConfig(mContextForManager);

        // Wait for broadcast to indicate worker thread is done
        verify(mContext, org.mockito.Mockito.timeout(500)).sendBroadcast(any(Intent.class));
        assertFalse(file.exists());
        assertEquals(0, mFakeSharedPreferences.getInt("config_state", -1)); // STATE_UNKNOWN
    }

    @Test
    public void testLoadOrRequestConfig_DeviceLocked_DefersRequest() throws Exception {
        doReturn(false).when(mUserManager).isUserUnlocked();
        mFakeSharedPreferences.edit().putInt("config_state", 0).commit(); // STATE_UNKNOWN

        DynamicConfigManager.loadOrRequestConfig(mContextForManager);

        verify(mContext, org.mockito.Mockito.after(200).never()).sendBroadcast(any(Intent.class));
    }

    @Test
    public void testLoadOrRequestConfig_ProviderMissing_DeletesCache() throws Exception {
        // Mock queryBroadcastReceivers to return empty list (no provider)
        doReturn(Collections.emptyList()).when(mPackageManager)
                .queryBroadcastReceivers(any(Intent.class), anyInt());

        // Create a fake cache file
        byte[] payload = createTestConfigPayload("3720");
        File file = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(payload);
        }
        assertTrue(file.exists());

        mFakeSharedPreferences.edit().putInt("config_state", 2).commit(); // STATE_APPLIED

        DynamicConfigManager.loadOrRequestConfig(mContextForManager);

        // Poll for file deletion
        int retries = 50;
        while (file.exists() && retries > 0) {
            Thread.sleep(100);
            retries--;
        }

        assertFalse(file.exists());
        assertEquals(0, mFakeSharedPreferences.getInt("config_state", -1)); // STATE_UNKNOWN
    }

    @Test
    public void testStartUpdateWithUri_ValidConfig_AppliesSuccessfully() throws Exception {
        setupMockProviderResolution("com.android.providers.config");
        byte[] payload = createTestConfigPayload("3720_1234567890");
        Uri mockUri = Uri.parse("content://mock/config.pb");

        mTestContentProvider.setPayload(payload);

        CRC32 crc32 = new CRC32();
        crc32.update(payload);
        long expectedCrc = crc32.getValue();
        long expectedSize = payload.length;

        new DynamicConfigManager(mContextForManager, true).startUpdateWithUri(mockUri, expectedCrc,
                expectedSize);

        // Verify applied result sent to config provider, wait for worker thread to complete
        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext, org.mockito.Mockito.timeout(2000)).sendBroadcast(intentCaptor.capture());
        Intent resultIntent = intentCaptor.getValue();
        assertEquals(1, resultIntent.getIntExtra(
                DynamicConfigManager.EXTRA_CLIENT_EVENT_TYPE, -1)); // EVENT_TYPE_APPLIED

        File finalFile = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        assertTrue(finalFile.exists());
        assertEquals(2, mFakeSharedPreferences.getInt("config_state", -1)); // STATE_APPLIED
        verify(mMockMetrics).logDynamicConfigUpdated(
                eq(CONFIG_UPDATE_PROCESS_OUTCOME_SUCCESS),
                eq(PAYLOAD_PRESENCE_STATE_HAS_CONTENT),
                eq(CONFIG_UPDATE_FAILURE_REASON_NONE),
                eq(3720), eq(1234567890));
    }

    @Test
    public void testStartUpdateWithUri_SizeMismatch_Fails() throws Exception {
        setupMockProviderResolution("com.android.providers.config");
        byte[] payload = createTestConfigPayload("3720_1234567890");
        Uri mockUri = Uri.parse("content://mock/config.pb");

        mTestContentProvider.setPayload(payload);

        CRC32 crc32 = new CRC32();
        crc32.update(payload);
        long expectedCrc = crc32.getValue();

        new DynamicConfigManager(mContextForManager, true).startUpdateWithUri(mockUri, expectedCrc,
                payload.length + 1);

        // Verify failed result sent to config provider
        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext, org.mockito.Mockito.timeout(2000)).sendBroadcast(intentCaptor.capture());
        Intent resultIntent = intentCaptor.getValue();
        assertEquals(2, resultIntent.getIntExtra(
                DynamicConfigManager.EXTRA_CLIENT_EVENT_TYPE, -1)); // EVENT_TYPE_FAILED

        File finalFile = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        assertFalse(finalFile.exists());
        verify(mMockMetrics).logDynamicConfigUpdated(
                eq(CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE),
                eq(PAYLOAD_PRESENCE_STATE_UNKNOWN),
                eq(CONFIG_UPDATE_FAILURE_REASON_SIZE_DISCREPANCY),
                eq(0), eq(0));
    }

    @Test
    public void testStartUpdateWithUri_ZeroSize_RollbackApplies() throws Exception {
        setupMockProviderResolution("com.android.providers.config");
        Uri mockUri = Uri.parse("content://mock/config.pb");

        // Open input stream returns empty stream (0 bytes)
        mTestContentProvider.setPayload(new byte[0]);

        // Existing file that should be deleted
        File finalFile = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        finalFile.createNewFile();

        new DynamicConfigManager(mContextForManager, true).startUpdateWithUri(mockUri, 0, 0);

        // Verify applied result (success) sent to config provider
        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext, org.mockito.Mockito.timeout(2000)).sendBroadcast(intentCaptor.capture());
        Intent resultIntent = intentCaptor.getValue();
        assertEquals(1, resultIntent.getIntExtra(
                DynamicConfigManager.EXTRA_CLIENT_EVENT_TYPE, -1)); // EVENT_TYPE_APPLIED

        assertFalse(finalFile.exists());
        assertEquals(1, mFakeSharedPreferences.getInt("config_state", -1)); // STATE_EMPTY
        verify(mMockMetrics).logDynamicConfigUpdated(
                eq(CONFIG_UPDATE_PROCESS_OUTCOME_SUCCESS),
                eq(PAYLOAD_PRESENCE_STATE_NO_CONTENT_DEFAULT),
                eq(CONFIG_UPDATE_FAILURE_REASON_NONE),
                eq(0), eq(0));
    }

    @Test
    public void testStartUpdateWithUri_ValidConfigContent_AppliesSuccessfully() throws Exception {
        setupMockProviderResolution("com.android.providers.config");
        // A perfectly formatted string
        byte[] payload = createTestConfigPayloadWithChannels(
                "3720_1234567890", "4370:type=area, emergency=true");
        Uri mockUri = Uri.parse("content://mock/config.pb");

        mTestContentProvider.setPayload(payload);

        CRC32 crc32 = new CRC32();
        crc32.update(payload);
        long expectedCrc = crc32.getValue();
        long expectedSize = payload.length;

        new DynamicConfigManager(mContextForManager, true).startUpdateWithUri(mockUri, expectedCrc,
                expectedSize);

        // Verify applied result sent to config provider
        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext, org.mockito.Mockito.timeout(2000)).sendBroadcast(intentCaptor.capture());
        Intent resultIntent = intentCaptor.getValue();
        assertEquals(1, resultIntent.getIntExtra(
                DynamicConfigManager.EXTRA_CLIENT_EVENT_TYPE, -1)); // EVENT_TYPE_APPLIED

        File finalFile = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        assertTrue(finalFile.exists());
        verify(mMockMetrics).logDynamicConfigUpdated(
                eq(CONFIG_UPDATE_PROCESS_OUTCOME_SUCCESS),
                eq(PAYLOAD_PRESENCE_STATE_HAS_CONTENT),
                eq(CONFIG_UPDATE_FAILURE_REASON_NONE),
                eq(3720), eq(1234567890));
    }

    @Test
    public void testStartUpdateWithUri_InvalidVersion_Fails() throws Exception {
        setupMockProviderResolution("com.android.providers.config");
        byte[] payload = createTestConfigPayload("5000_1234567890");
        Uri mockUri = Uri.parse("content://mock/config.pb");

        mTestContentProvider.setPayload(payload);

        CRC32 crc = new CRC32();
        crc.update(payload);
        long expectedCrc = crc.getValue();
        long expectedSize = payload.length;

        PackageInfo pkgInfo = new PackageInfo();
        pkgInfo.setLongVersionCode(3710_00000L);
        doReturn(pkgInfo).when(mPackageManager)
                .getPackageInfo(anyString(), anyInt());

        new DynamicConfigManager(mContextForManager, true)
                .startUpdateWithUri(mockUri, expectedCrc, expectedSize);

        verify(mMockMetrics, org.mockito.Mockito.timeout(2000)).logDynamicConfigUpdated(
                eq(CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE),
                eq(PAYLOAD_PRESENCE_STATE_HAS_CONTENT),
                eq(CONFIG_UPDATE_FAILURE_REASON_VERSION_MISMATCH),
                eq(5000), eq(1234567890));
    }

    @Test
    public void testStartUpdateWithUri_InvalidConfigContent_Fails() throws Exception {
        setupMockProviderResolution("com.android.providers.config");
        // Malformed string (invalid alert type 'abcd')
        byte[] payload = createTestConfigPayloadWithChannels(
                "3720_1234567890", "4370:type=abcd, emergency=true");
        Uri mockUri = Uri.parse("content://mock/config.pb");

        mTestContentProvider.setPayload(payload);

        CRC32 crc32 = new CRC32();
        crc32.update(payload);
        long expectedCrc = crc32.getValue();
        long expectedSize = payload.length;

        new DynamicConfigManager(mContextForManager, true).startUpdateWithUri(mockUri, expectedCrc,
                expectedSize);

        // Verify failed result sent to config provider due to content validation failure
        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext, org.mockito.Mockito.timeout(2000)).sendBroadcast(intentCaptor.capture());
        Intent resultIntent = intentCaptor.getValue();
        assertEquals(2, resultIntent.getIntExtra(
                DynamicConfigManager.EXTRA_CLIENT_EVENT_TYPE, -1)); // EVENT_TYPE_FAILED

        File finalFile = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        assertFalse(finalFile.exists());
        verify(mMockMetrics).logDynamicConfigUpdated(
                eq(CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE),
                eq(PAYLOAD_PRESENCE_STATE_HAS_CONTENT),
                eq(CONFIG_UPDATE_FAILURE_REASON_UNKNOWN),
                eq(3720), eq(1234567890));
    }

    @Test
    public void testRealCellBroadcastApexVersionCodeFormat() throws Exception {
        // Use real context instead of mocked mContext to access the real PackageManager
        Context realContext = ApplicationProvider.getApplicationContext();
        PackageManager pm = realContext.getPackageManager();
        org.junit.Assert.assertNotNull("PackageManager should not be null", pm);

        // Use the exposed method to get the real APEX package name
        String apexPkg = DynamicConfigManager.getCellBroadcastApexPackage(realContext);
        org.junit.Assert.assertNotNull(
                "CellBroadcast APEX package name should not be null", apexPkg);

        PackageInfo pkgInfo = pm.getPackageInfo(apexPkg, PackageManager.MATCH_APEX);
        org.junit.Assert.assertNotNull(
                "PackageInfo for " + apexPkg + " should not be null", pkgInfo);

        long versionCode = pkgInfo.getLongVersionCode();
        String versionStr = String.valueOf(versionCode);

        // Enforce that the version code must be exactly 9 digits.
        // Mainline version code format is typically 9 digits: MMyyxxxxx (e.g. 372010000)
        assertEquals("CellBroadcast APEX versionCode (" + versionCode
                + ") does not match expected 9-digit format (MMyyxxxxx). "
                + "If the version code format has intentionally changed, "
                + "please update the parsing logic in DynamicConfigManager.java and this test.",
                9, versionStr.length());

        // Verify that getApexVersionPrefix returns the expected 4-digit prefix
        // We must pass the realContext here to bypass the mock in mContext
        String prefix = DynamicConfigManager.getApexVersionPrefix(realContext);
        assertEquals("Extracted prefix length should be 4", 4, prefix.length());
        assertEquals("Extracted prefix should match the first 4 digits of version code",
                versionStr.substring(0, 4), prefix);
    }

    @Test
    public void testStartUpdateWithUri_CrcMismatch_Fails() throws Exception {
        setupMockProviderResolution("com.android.providers.config");
        byte[] payload = createTestConfigPayload("3720_1234567890");
        Uri mockUri = Uri.parse("content://mock/config.pb");

        mTestContentProvider.setPayload(payload);

        CRC32 crc32 = new CRC32();
        crc32.update(payload);
        long expectedCrc = crc32.getValue() + 1; // Mismatch CRC
        long expectedSize = payload.length;

        new DynamicConfigManager(mContextForManager, true).startUpdateWithUri(mockUri, expectedCrc,
                expectedSize);

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext, org.mockito.Mockito.timeout(2000)).sendBroadcast(intentCaptor.capture());
        Intent resultIntent = intentCaptor.getValue();
        assertEquals(2, resultIntent.getIntExtra(
                DynamicConfigManager.EXTRA_CLIENT_EVENT_TYPE, -1)); // EVENT_TYPE_FAILED

        File finalFile = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        assertFalse(finalFile.exists());
        verify(mMockMetrics).logDynamicConfigUpdated(
                eq(CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE),
                eq(PAYLOAD_PRESENCE_STATE_UNKNOWN),
                eq(CONFIG_UPDATE_FAILURE_REASON_CRC32_MISMATCH),
                eq(0), eq(0));
    }

    @Test
    public void testStartUpdateWithUri_MalformedProtobuf_Fails() throws Exception {
        setupMockProviderResolution("com.android.providers.config");
        byte[] payload = "invalid protobuf binary stream".getBytes();
        Uri mockUri = Uri.parse("content://mock/config.pb");

        mTestContentProvider.setPayload(payload);

        CRC32 crc32 = new CRC32();
        crc32.update(payload);
        long expectedCrc = crc32.getValue();
        long expectedSize = payload.length;

        new DynamicConfigManager(mContextForManager, true).startUpdateWithUri(mockUri, expectedCrc,
                expectedSize);

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext, org.mockito.Mockito.timeout(2000)).sendBroadcast(intentCaptor.capture());
        Intent resultIntent = intentCaptor.getValue();
        assertEquals(2, resultIntent.getIntExtra(
                DynamicConfigManager.EXTRA_CLIENT_EVENT_TYPE, -1)); // EVENT_TYPE_FAILED

        File finalFile = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        assertFalse(finalFile.exists());
        verify(mMockMetrics).logDynamicConfigUpdated(
                eq(CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE),
                eq(PAYLOAD_PRESENCE_STATE_HAS_CONTENT),
                eq(CONFIG_UPDATE_FAILURE_REASON_UNKNOWN), // Used for ParseException
                eq(0), eq(0));
    }

    @Test
    public void testStartUpdateWithUri_SizeExceeds5MB_Fails() throws Exception {
        setupMockProviderResolution("com.android.providers.config");

        // Generate a payload larger than 5MB to trigger the exact exception branch
        byte[] payload = new byte[5 * 1024 * 1024 + 10]; // 5MB + 10 bytes
        mTestContentProvider.setPayload(payload);

        Uri mockUri = Uri.parse("content://mock/config.pb");

        CRC32 crc32 = new CRC32();
        crc32.update(payload);
        long expectedCrc = crc32.getValue();
        long expectedSize = payload.length;

        new DynamicConfigManager(mContextForManager, true).startUpdateWithUri(mockUri, expectedCrc,
                expectedSize);

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext, org.mockito.Mockito.timeout(2000)).sendBroadcast(intentCaptor.capture());
        assertEquals(2, intentCaptor.getValue().getIntExtra(
                DynamicConfigManager.EXTRA_CLIENT_EVENT_TYPE, -1)); // EVENT_TYPE_FAILED

        File finalFile = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        assertFalse(finalFile.exists());

        verify(mMockMetrics).logDynamicConfigUpdated(
                eq(CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE),
                eq(PAYLOAD_PRESENCE_STATE_UNKNOWN),
                eq(CONFIG_UPDATE_FAILURE_REASON_SIZE_DISCREPANCY),
                eq(0), eq(0));
    }

    @Test
    public void testStartUpdateWithUri_InputStreamNull_Fails() throws Exception {
        setupMockProviderResolution("com.android.providers.config");

        // Simulating ContentResolver failing to open file (returns null)
        mTestContentProvider.setPayload(null);

        Uri mockUri = Uri.parse("content://mock/config.pb");

        new DynamicConfigManager(mContextForManager, true).startUpdateWithUri(mockUri, 1234,
                5678);

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext, org.mockito.Mockito.timeout(2000)).sendBroadcast(intentCaptor.capture());
        assertEquals(2, intentCaptor.getValue().getIntExtra(
                DynamicConfigManager.EXTRA_CLIENT_EVENT_TYPE, -1)); // EVENT_TYPE_FAILED

        File finalFile = new File(mTestFilesDir, "cellbroadcast_dynamic_config.pb");
        assertFalse(finalFile.exists());

        verify(mMockMetrics).logDynamicConfigUpdated(
                eq(CONFIG_UPDATE_PROCESS_OUTCOME_FAILURE),
                eq(PAYLOAD_PRESENCE_STATE_UNKNOWN),
                eq(CONFIG_UPDATE_FAILURE_REASON_UNKNOWN),
                eq(0), eq(0));
    }
}
