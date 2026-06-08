/*
 * Copyright (C) 2016 The Android Open Source Project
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

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.os.PersistableBundle;
import android.os.RemoteException;
import android.telephony.CarrierConfigManager;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.util.SparseArray;

import com.android.cellbroadcastreceiver.CellBroadcastChannelManager;
import com.android.internal.telephony.ISub;

import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

public abstract class CellBroadcastTest {

    protected static String TAG;

    private SparseArray<PersistableBundle> mBundles = new SparseArray<>();

    MockedServiceManager mMockedServiceManager;

    @Mock
    Context mContext;
    @Mock
    CarrierConfigManager mCarrierConfigManager;
    @Mock
    TelephonyManager mTelephonyManager;
    @Mock
    Resources mResources;
    @Mock
    ISub.Stub mSubService;
    @Mock
    SharedPreferences mSharedPreferences;
    @Mock
    android.content.pm.PackageManager mPackageManager;

    protected void setUp(String tag) throws Exception {
        TAG = tag;
        MockitoAnnotations.initMocks(this);
        doReturn(mSharedPreferences).when(mContext).getSharedPreferences(anyString(), anyInt());
        SharedPreferences.Editor mockEditor =
                org.mockito.Mockito.mock(SharedPreferences.Editor.class);
        doReturn(mockEditor).when(mSharedPreferences).edit();
        doReturn(mockEditor).when(mockEditor).putInt(anyString(), anyInt());
        doReturn(mockEditor).when(mockEditor).putString(anyString(), anyString());
        doReturn(mockEditor).when(mockEditor).putBoolean(anyString(),
                org.mockito.ArgumentMatchers.anyBoolean());
        doReturn(mockEditor).when(mockEditor).remove(anyString());
        doReturn(null).when(mSharedPreferences).getString(anyString(), anyString());
        doReturn(true).when(mSharedPreferences).getBoolean(
                org.mockito.ArgumentMatchers.eq(
                        androidx.preference.PreferenceManager.KEY_HAS_SET_DEFAULT_VALUES),
                org.mockito.ArgumentMatchers.anyBoolean());
        // A hack to return mResources from static method
        // CellBroadcastSettings.getResources(context).
        doReturn(mSubService).when(mSubService).queryLocalInterface(anyString());
        doReturn(mSubService).when(mSubService).asBinder();

        mockDefaultSubId(SubscriptionManager.INVALID_SUBSCRIPTION_ID);
        mMockedServiceManager = new MockedServiceManager();
        mMockedServiceManager.replaceService("isub", mSubService);
        TelephonyManager.disableServiceHandleCaching();
        SubscriptionManager.clearCaches();
        SubscriptionManager.disableCaching();

        initContext();
        CellBroadcastChannelManager.clearAllCellBroadcastChannelRanges();
    }

    private void initContext() {
        doReturn(mCarrierConfigManager).when(mContext)
                .getSystemService(eq(Context.CARRIER_CONFIG_SERVICE));
        doReturn(Context.TELEPHONY_SERVICE).when(mContext).getSystemServiceName(
                TelephonyManager.class);
        doReturn(mTelephonyManager).when(mContext).getSystemService(Context.TELEPHONY_SERVICE);
        doReturn(Context.TELEPHONY_SUBSCRIPTION_SERVICE).when(mContext).getSystemServiceName(
                android.telephony.SubscriptionManager.class);
        android.telephony.SubscriptionManager mSubscriptionManager =
                org.mockito.Mockito.mock(android.telephony.SubscriptionManager.class);
        doReturn(mSubscriptionManager).when(mContext).getSystemService(
                Context.TELEPHONY_SUBSCRIPTION_SERVICE);
        android.telephony.SubscriptionInfo mSubInfo =
                org.mockito.Mockito.mock(android.telephony.SubscriptionInfo.class);
        doReturn(mSubInfo).when(mSubscriptionManager).getActiveSubscriptionInfo(anyInt());
        doReturn(mResources).when(mContext).getResources();
        doReturn(new android.content.res.Configuration()).when(mResources).getConfiguration();
        doReturn(mContext).when(mContext)
                .createConfigurationContext(org.mockito.ArgumentMatchers.any());
        try {
            doReturn(mContext).when(mContext).createPackageContextAsUser(
                    org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.anyInt(),
                    org.mockito.ArgumentMatchers.any());
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {}
        android.content.res.XmlResourceParser mockXml =
                org.mockito.Mockito.mock(android.content.res.XmlResourceParser.class);
        try {
            org.mockito.Mockito.doReturn(1).when(mockXml).next();
        } catch (Exception ignored) { }
        doReturn(mTelephonyManager).when(mTelephonyManager).createForSubscriptionId(
                org.mockito.ArgumentMatchers.anyInt());
        doReturn(TelephonyManager.UNKNOWN_CARRIER_ID).when(mTelephonyManager).getSimCarrierId();
        doReturn(mockXml).when(mResources).getXml(anyInt());
        doReturn(mContext).when(mContext).getApplicationContext();
        doReturn(mContext).when(mContext).createConfigurationContext(
                org.mockito.ArgumentMatchers.any());

        Context mockDeContext = org.mockito.Mockito.mock(Context.class);
        doReturn(mockDeContext).when(mContext).createDeviceProtectedStorageContext();

        doReturn(mPackageManager).when(mContext).getPackageManager();
        doReturn(new java.util.ArrayList<>()).when(mPackageManager).queryBroadcastReceivers(
                org.mockito.ArgumentMatchers.any(android.content.Intent.class),
                org.mockito.ArgumentMatchers.anyInt());
        doReturn(new java.util.ArrayList<>()).when(mPackageManager).queryIntentServices(
                org.mockito.ArgumentMatchers.any(android.content.Intent.class),
                org.mockito.ArgumentMatchers.anyInt());

        java.io.File targetFilesDir = androidx.test.platform.app.InstrumentationRegistry
                .getInstrumentation().getContext().getFilesDir();
        java.io.File targetCacheDir = androidx.test.platform.app.InstrumentationRegistry
                .getInstrumentation().getContext().getCacheDir();
        doReturn(targetFilesDir).when(mContext).getFilesDir();
        doReturn(targetCacheDir).when(mContext).getCacheDir();
        doReturn(targetFilesDir).when(mockDeContext).getFilesDir();
        doReturn(targetCacheDir).when(mockDeContext).getCacheDir();
        doReturn(mSharedPreferences).when(mockDeContext).getSharedPreferences(anyString(),
                anyInt());

        doReturn("0").when(mResources).getString(anyInt());
        doReturn(new String[]{""}).when(mResources).getStringArray(anyInt());
    }

    protected void mockDefaultSubId(int subId) throws RemoteException {
        try {
            // Only exist after U-QPR2, so the reflection amounts to a QPR version check.
            ISub.Stub.class.getMethod("getDefaultSubIdAsUser", int.class);
            doReturn(subId).when(mSubService).getDefaultSubIdAsUser(anyInt());
            doReturn(subId).when(mSubService).getDefaultSmsSubIdAsUser(anyInt());
        } catch (Exception methodNotFound) {
            logd("need to check if SubscriptionManagerService.getDefaultSubIdAsUser exist");
            doReturn(subId).when(mSubService).getDefaultSubId();
            doReturn(subId).when(mSubService).getDefaultSmsSubId();
        }
    }

    void carrierConfigSetStringArray(int subId, String key, String[] values) {
        if (mBundles.get(subId) == null) {
            mBundles.put(subId, new PersistableBundle());
        }
        mBundles.get(subId).putStringArray(key, values);
        doReturn(mBundles.get(subId)).when(mCarrierConfigManager).getConfigForSubId(eq(subId));
    }

    void putResources(int id, String[] values) {
        doReturn(values).when(mResources).getStringArray(eq(id));
    }

    void putResources(int id, boolean values) {
        doReturn(values).when(mResources).getBoolean(eq(id));
    }

    protected void tearDown() throws Exception {
        if (mMockedServiceManager != null) {
            mMockedServiceManager.restoreAllServices();
        }
        CellBroadcastChannelManager.clearAllCellBroadcastChannelRanges();
    }

    protected static void logd(String s) {
        Log.d(TAG, s);
    }
}
