/*
 * Copyright (C) 2020 The Android Open Source Project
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

import static com.google.common.truth.Truth.assertThat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.SQLException;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Bundle;
import android.os.UserManager;
import android.provider.Telephony;
import android.provider.Telephony.CellBroadcasts;
import android.telephony.CbGeoUtils.Circle;
import android.telephony.CbGeoUtils.Geometry;
import android.telephony.CbGeoUtils.LatLng;
import android.telephony.SmsCbCmasInfo;
import android.telephony.SmsCbEtwsInfo;
import android.telephony.SmsCbLocation;
import android.telephony.SmsCbMessage;
import android.telephony.SubscriptionManager;
import android.test.mock.MockContentResolver;
import android.test.mock.MockContext;
import android.util.Log;

import androidx.preference.PreferenceManager;
import androidx.test.InstrumentationRegistry;

import com.android.cellbroadcastreceiver.CbGeoUtils;
import com.android.cellbroadcastreceiver.CellBroadcastDatabaseHelper;
import com.android.cellbroadcastreceiver.R;
import com.android.modules.utils.build.SdkLevel;

import junit.framework.TestCase;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class CellBroadcastContentProviderTest extends TestCase {
    private static final String TAG = CellBroadcastContentProviderTest.class.getSimpleName();

    public static final Uri CONTENT_URI = Uri.parse("content://cellbroadcasts-app");

    private static final int GEO_SCOPE = 1;
    private static final String PLMN = "123456";
    private static final int LAC = 13;
    private static final int CID = 123;
    private static final int SERIAL_NUMBER = 17984;
    private static final int SERVICE_CATEGORY = 4379;
    private static final String LANGUAGE_CODE = "en";
    private static final String MESSAGE_BODY = "AMBER Alert: xxxx";
    private static final int MESSAGE_FORMAT = 1;
    private static final int MESSAGE_PRIORITY = 3;
    private static final int ETWS_WARNING_TYPE = 1;
    private static final int CMAS_MESSAGE_CLASS = 1;
    private static final int CMAS_CATEGORY = 6;
    private static final int CMAS_RESPONSE_TYPE = 1;
    private static final int CMAS_SEVERITY = 2;
    private static final int CMAS_URGENCY = 3;
    private static final int CMAS_CERTAINTY = 4;

    private CellBroadcastContentProviderTestable mCellBroadcastProviderTestable;
    private MockContextWithProvider mContext;
    private MockContentResolver mContentResolver;
    @Mock
    UserManager mUserManager;
    @Mock
    SubscriptionManager mSubManager;
    @Mock
    ContentProvider mMockSmsProvider;
    @Mock
    Resources mMockResource;
    @Mock
    Context mMockContext;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockitoAnnotations.initMocks(this);

        mCellBroadcastProviderTestable = new CellBroadcastContentProviderTestable();
        mContext = new MockContextWithProvider(mCellBroadcastProviderTestable);
        mContentResolver = mContext.getContentResolver();
    }

    @Override
    protected void tearDown() throws Exception {
        mCellBroadcastProviderTestable.closeDatabase();
        super.tearDown();
    }

    @Test
    @InstrumentationTest
    // This test requires the content provider from the cell broadcast module, so it is disabled for
    // OEM testing because it is not a true unit test
    public void testInsert() {
        try {
            ContentValues msg = new ContentValues();
            msg.put(CellBroadcasts.SERIAL_NUMBER, SERIAL_NUMBER);
            mContentResolver.insert(CONTENT_URI, msg);
            fail();
        } catch (UnsupportedOperationException ex) {
            // pass the test
        }
    }

    @Test
    @InstrumentationTest
    // This test requires the content provider from the cell broadcast module, so it is disabled for
    // OEM testing because it is not a true unit test
    public void testDelete() {
        try {
            mContentResolver.delete(CONTENT_URI, null, null);
            fail();
        } catch (UnsupportedOperationException ex) {
            // pass the test
        }
    }

    @Test
    @InstrumentationTest
    // This test requires the content provider from the cell broadcast module, so it is disabled for
    // OEM testing because it is not a true unit test
    public void testUpdate() {
        try {
            mContentResolver.update(CONTENT_URI, null, null);
            fail();
        } catch (UnsupportedOperationException ex) {
            // pass the test
        }
    }

    @Test
    @InstrumentationTest
    // This test requires the content provider from the cell broadcast module, so it is disabled for
    // OEM testing because it is not a true unit test
    public void testDeleteAll() {
        // Insert a cell broadcast message
        mCellBroadcastProviderTestable.insertNewBroadcast(fakeSmsCbMessage(null));
        // Verify that the record is inserted into the database correctly.
        Cursor cursor = mContentResolver.query(CONTENT_URI,
                CellBroadcastDatabaseHelper.QUERY_COLUMNS, null, null, null);
        assertThat(cursor.getCount()).isEqualTo(1);
        // delete all
        mCellBroadcastProviderTestable.deleteAllBroadcasts();
        cursor = mContentResolver.query(CONTENT_URI, CellBroadcastDatabaseHelper.QUERY_COLUMNS,
                null, null, null);
        assertThat(cursor.getCount()).isEqualTo(0);
    }

    @Test
    @InstrumentationTest
    // This test requires the content provider from the cell broadcast module, so it is disabled for
    // OEM testing because it is not a true unit test
    public void testDeleteBroadcast() {
        // Insert two cell broadcast message
        mCellBroadcastProviderTestable.insertNewBroadcast(fakeSmsCbMessage(null));
        mCellBroadcastProviderTestable.insertNewBroadcast(fakeSmsCbMessage(null));
        // Verify that the record is inserted into the database correctly.
        Cursor cursor = mContentResolver.query(CONTENT_URI,
                CellBroadcastDatabaseHelper.QUERY_COLUMNS, null, null, null);
        assertThat(cursor.getCount()).isEqualTo(2);
        // delete one message
        mCellBroadcastProviderTestable.deleteBroadcast(1);
        cursor = mContentResolver.query(CONTENT_URI, CellBroadcastDatabaseHelper.QUERY_COLUMNS,
                null, null, null);
        assertThat(cursor.getCount()).isEqualTo(1);
    }

    @Test
    @InstrumentationTest
    public void testMarkSmsSyncPending() {
        SmsCbMessage msg = fakeSmsCbMessage(null);
        long deliveryTime = msg.getReceivedTime();
        mCellBroadcastProviderTestable.insertNewBroadcast(msg);
        // Verify that there is no record with smsSyncPending set
        Cursor cursor = mContentResolver.query(CONTENT_URI,
                CellBroadcastDatabaseHelper.QUERY_COLUMNS,
                CellBroadcastDatabaseHelper.SMS_SYNC_PENDING + "=1" , null, null);
        assertThat(cursor.getCount()).isEqualTo(0);
        mCellBroadcastProviderTestable.markBroadcastSmsSyncPending(
                CellBroadcasts.DELIVERY_TIME,
                deliveryTime, true);
        cursor = mContentResolver.query(CONTENT_URI,
                CellBroadcastDatabaseHelper.QUERY_COLUMNS,
                CellBroadcastDatabaseHelper.SMS_SYNC_PENDING + "=1" , null, null);
        assertThat(cursor.getCount()).isEqualTo(1);
    }

    @Test
    @InstrumentationTest
    public void testWriteSmsInboxBeforeUserUnlock() {
        doReturn(false).when(mUserManager).isUserUnlocked();
        if (SdkLevel.isAtLeastU()) {
            doReturn(true).when(mUserManager).isMainUser();
        } else {
            doReturn(true).when(mUserManager).isSystemUser();
        }
        SmsCbMessage msg = fakeSmsCbMessage(null);
        mCellBroadcastProviderTestable.insertNewBroadcast(msg);
        // verify does not write message to SMS db
        mCellBroadcastProviderTestable.writeMessageToSmsInbox(msg, mContext);
        // Verify that there is a record with smsSyncPending set
        Cursor cursor = mContentResolver.query(CONTENT_URI,
                CellBroadcastDatabaseHelper.QUERY_COLUMNS,
                CellBroadcastDatabaseHelper.SMS_SYNC_PENDING + "=1" , null, null);
        assertThat(cursor.getCount()).isEqualTo(1);
        verify(mMockSmsProvider, times(0)).insert(any(), any());
    }

    @Test
    @InstrumentationTest
    public void testWriteSmsInboxNonSystemUser() {
        doReturn(false).when(mUserManager).isSystemUser();
        SmsCbMessage msg = fakeSmsCbMessage(null);
        // verify does not write message to SMS db
        mCellBroadcastProviderTestable.writeMessageToSmsInbox(msg, mContext);
        verify(mMockSmsProvider, times(0)).insert(any(), any());
    }

    @Test
    @InstrumentationTest
    // This test requires the content provider from the cell broadcast module, so it is disabled for
    // OEM testing because it is not a true unit test
    public void testInsertQuery() {
        // Insert a cell broadcast message
        mCellBroadcastProviderTestable.insertNewBroadcast(fakeSmsCbMessage(null));

        // Verify that the record is inserted into the database correctly.
        Cursor cursor = mContentResolver.query(CONTENT_URI,
                CellBroadcastDatabaseHelper.QUERY_COLUMNS, null, null, null);
        assertThat(cursor.getCount()).isEqualTo(1);

        cursor.moveToNext();
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.GEOGRAPHICAL_SCOPE)))
                .isEqualTo(GEO_SCOPE);
        assertThat(cursor.getString(cursor.getColumnIndexOrThrow(CellBroadcasts.PLMN)))
                .isEqualTo(PLMN);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.LAC))).isEqualTo(LAC);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.CID))).isEqualTo(CID);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.SERIAL_NUMBER)))
                .isEqualTo(SERIAL_NUMBER);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.SERVICE_CATEGORY)))
                .isEqualTo(SERVICE_CATEGORY);
        assertThat(cursor.getString(cursor.getColumnIndexOrThrow(CellBroadcasts.LANGUAGE_CODE)))
                .isEqualTo(LANGUAGE_CODE);
        assertThat(cursor.getString(cursor.getColumnIndexOrThrow(CellBroadcasts.MESSAGE_BODY)))
                .isEqualTo(MESSAGE_BODY);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.MESSAGE_PRIORITY)))
                .isEqualTo(MESSAGE_PRIORITY);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.ETWS_WARNING_TYPE)))
                .isEqualTo(ETWS_WARNING_TYPE);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.CMAS_MESSAGE_CLASS)))
                .isEqualTo(CMAS_MESSAGE_CLASS);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.CMAS_CATEGORY)))
                .isEqualTo(CMAS_CATEGORY);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.CMAS_RESPONSE_TYPE)))
                .isEqualTo(CMAS_RESPONSE_TYPE);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.CMAS_SEVERITY)))
                .isEqualTo(CMAS_SEVERITY);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.CMAS_URGENCY)))
                .isEqualTo(CMAS_URGENCY);
        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.CMAS_CERTAINTY)))
                .isEqualTo(CMAS_CERTAINTY);
    }

    @Test
    @InstrumentationTest
    public void testDbUpdateOperationsWhenStorageFull() {
        ExceptionThrowingDatabaseHelper exceptionHelper =
                new ExceptionThrowingDatabaseHelper(mContext, new SQLException());
        mCellBroadcastProviderTestable.mOpenHelper = exceptionHelper;

        SmsCbMessage msg = fakeSmsCbMessage(null);
        long deliveryTime = msg.getReceivedTime();

        try {
            mCellBroadcastProviderTestable.markBroadcastRead(CellBroadcasts.DELIVERY_TIME,
                    deliveryTime);
        } catch (SQLException e) {
            fail("must handle the SQLException that occurs when the database is full.");
        }

        try {
            mCellBroadcastProviderTestable.markBroadcastSmsSyncPending(CellBroadcasts.DELIVERY_TIME,
                    deliveryTime, true);
        } catch (SQLException e) {
            fail("must handle the SQLException that occurs when the database is full.");
        }
    }

    @Test
    @InstrumentationTest
    public void testInsertQueryWithGeometries() {
        final String cellbroadcastGeometriesColumn = CellBroadcasts.GEOMETRIES;
        List<Geometry> geometries = new ArrayList<>();
        geometries.add(new Circle(new LatLng(10, 10), 3000));
        geometries.add(new Circle(new LatLng(12, 10), 3000));
        geometries.add(new Circle(new LatLng(40, 40), 3000));

        SmsCbMessage message = fakeSmsCbMessage(geometries);
        mCellBroadcastProviderTestable.insertNewBroadcast(message);

        String[] projection = CellBroadcastDatabaseHelper.QUERY_COLUMNS;
        String[] projectionWithGeometries = Arrays.copyOf(projection, projection.length + 1);
        projectionWithGeometries[projection.length] = cellbroadcastGeometriesColumn;

        Cursor cursor = mContentResolver.query(CONTENT_URI, projectionWithGeometries,
                CellBroadcasts.SERIAL_NUMBER + "=?",
                new String[]{String.valueOf(message.getSerialNumber())}, null);

        assertThat(cursor).isNotNull();
        assertThat(cursor.getCount()).isEqualTo(1);
        cursor.moveToNext();

        assertThat(cursor.getInt(cursor.getColumnIndexOrThrow(CellBroadcasts.SERIAL_NUMBER)))
                .isEqualTo(SERIAL_NUMBER);
        assertThat(cursor.getString(cursor.getColumnIndexOrThrow(CellBroadcasts.MESSAGE_BODY)))
                .isEqualTo(MESSAGE_BODY);

        assertThat(cursor.getString(cursor.getColumnIndexOrThrow(cellbroadcastGeometriesColumn)))
                .isEqualTo(CbGeoUtils.encodeGeometriesToString(geometries));

        cursor.close();
    }

    @Test
    public void testCallGetPreference_Enabled() {
        when(mMockContext.getResources()).thenReturn(mMockResource);
        when(mMockResource.getConfiguration()).thenReturn(new Configuration());
        when(mMockResource.getBoolean(R.bool.show_main_switch_settings)).thenReturn(true);
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(
                InstrumentationRegistry.getTargetContext());
        sp.edit().putBoolean("enable_alerts_master_toggle", true).commit();

        Bundle result = mContentResolver.call(CONTENT_URI,
                "get_preference", "enable_alerts_master_toggle", null);
        assertThat(result).isNotNull();
        assertThat(result.getBoolean("enable_alerts_master_toggle")).isTrue();
    }

    @Test
    public void testCallGetPreference_Disabled() {
        when(mMockContext.getResources()).thenReturn(mMockResource);
        when(mMockResource.getConfiguration()).thenReturn(new Configuration());
        when(mMockResource.getBoolean(R.bool.show_main_switch_settings)).thenReturn(true);
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(
                InstrumentationRegistry.getTargetContext());
        sp.edit().putBoolean("enable_alerts_master_toggle", false).commit();

        Bundle result = mContentResolver.call(CONTENT_URI,
                "get_preference", "enable_alerts_master_toggle", null);
        assertThat(result).isNotNull();
        assertThat(result.getBoolean("enable_alerts_master_toggle")).isFalse();
    }

    @Test
    public void testCallGetPreference_Unsupported() {
        when(mMockContext.getResources()).thenReturn(mMockResource);
        when(mMockResource.getConfiguration()).thenReturn(new Configuration());
        when(mMockResource.getBoolean(R.bool.show_main_switch_settings)).thenReturn(false);
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(
                InstrumentationRegistry.getTargetContext());
        sp.edit().putBoolean("enable_alerts_master_toggle", true).commit();

        Bundle result = mContentResolver.call(CONTENT_URI,
                "get_preference", "enable_alerts_master_toggle", null);
        assertThat(result).isNotNull();
        assertThat(result.containsKey("enable_alerts_master_toggle")).isFalse();
    }

    @Test
    public void testCallGetPreference_WrongName() {
        Bundle result = mContentResolver.call(CONTENT_URI,
                "get_preference", "wrong_preference_name", null);
        assertThat(result).isNull();
    }

    /**
     * This is used to give the CellBroadcastContentProviderTest a mocked context which takes a
     * CellBroadcastProvider and attaches it to the ContentResolver.
     */
    private class MockContextWithProvider extends MockContext {
        private final MockContentResolver mResolver;

        MockContextWithProvider(CellBroadcastContentProviderTestable cellBroadcastProvider) {
            mResolver = new MockContentResolver();
            cellBroadcastProvider.initializeForTesting(this);

            // Add given cellBroadcastProvider to mResolver, so that mResolver can send queries
            // to the provider.
            mResolver.addProvider("cellbroadcasts-app", cellBroadcastProvider);

            ProviderInfo smsProviderInfo = new ProviderInfo();
            smsProviderInfo.authority = "sms";
            FakeSmsProvider smsProvider = new FakeSmsProvider();
            smsProvider.attachInfoForTesting(
                    InstrumentationRegistry.getTargetContext(), smsProviderInfo);
            mResolver.addProvider("sms", smsProvider);

            ProviderInfo mmsSmsProviderInfo = new ProviderInfo();
            mmsSmsProviderInfo.authority = "mms-sms";
            FakeSmsProvider mmsSmsProvider = new FakeSmsProvider();
            mmsSmsProvider.attachInfoForTesting(
                    InstrumentationRegistry.getTargetContext(), mmsSmsProviderInfo);
            mResolver.addProvider("mms-sms", mmsSmsProvider);
        }

        @Override
        public Resources getResources() {
            return mMockResource;
        }

        @Override
        public Context createConfigurationContext(Configuration overrideConfiguration) {
            return mMockContext;
        }

        @Override
        public MockContentResolver getContentResolver() {
            return mResolver;
        }


        @Override
        public Object getSystemService(String name) {
            switch(name) {
                case Context.USER_SERVICE:
                    return mUserManager;
                case Context.TELEPHONY_SUBSCRIPTION_SERVICE:
                    return mSubManager;
                default:
                    Log.d(TAG, "getSystemService: returning null");
                    return null;
            }
        }

        @Override
        public String getSystemServiceName(Class<?> serviceClass) {
            if (UserManager.class.equals(serviceClass)) {
                return Context.USER_SERVICE;
            }
            return super.getSystemServiceName(serviceClass);
        }


        @Override
        public int checkCallingOrSelfPermission(String permission) {
            return PackageManager.PERMISSION_GRANTED;
        }

        @Override
        public void enforceCallingOrSelfPermission(String permission, String message) {
            // do nothing
        }

        @Override
        public String getPackageName() {
            return InstrumentationRegistry.getTargetContext().getPackageName();
        }

        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            return InstrumentationRegistry.getTargetContext().getSharedPreferences(name, mode);
        }
    }

    private SmsCbMessage fakeSmsCbMessage(List<Geometry> geometries) {
        return new SmsCbMessage(MESSAGE_FORMAT, GEO_SCOPE, SERIAL_NUMBER,
                new SmsCbLocation(PLMN, LAC, CID), SERVICE_CATEGORY, LANGUAGE_CODE, 0,
                MESSAGE_BODY, MESSAGE_PRIORITY, new SmsCbEtwsInfo(ETWS_WARNING_TYPE, false,
                false, false, null),
                new SmsCbCmasInfo(CMAS_MESSAGE_CLASS, CMAS_CATEGORY, CMAS_RESPONSE_TYPE,
                        CMAS_SEVERITY, CMAS_URGENCY, CMAS_CERTAINTY), 0, geometries,
                System.currentTimeMillis(), 1, SubscriptionManager.INVALID_SUBSCRIPTION_ID);
    }

    static class ExceptionThrowingDatabaseHelper extends CellBroadcastDatabaseHelper {
        private final SQLException mExceptionToThrow;

        ExceptionThrowingDatabaseHelper(Context context, SQLException exception) {
            super(context, false /* isTestMode */);
            this.mExceptionToThrow = exception;
        }

        @Override
        public SQLiteDatabase getWritableDatabase() {
            if (mExceptionToThrow != null) {
                throw mExceptionToThrow;
            }
            return super.getWritableDatabase();
        }

        @Override
        public SQLiteDatabase getReadableDatabase() {
            if (mExceptionToThrow != null) {
                throw mExceptionToThrow;
            }
            return super.getReadableDatabase();
        }
    }

    @Test
    @InstrumentationTest
    public void testWriteSmsInboxWithReadRestriction() {
        when(mMockContext.getResources()).thenReturn(mMockResource);
        when(mMockResource.getConfiguration()).thenReturn(new Configuration());
        when(mMockResource.getText(anyInt())).thenReturn("CellBroadcast");
        doReturn(true).when(mUserManager).isUserUnlocked();
        if (SdkLevel.isAtLeastU()) {
            doReturn(true).when(mUserManager).isMainUser();
        } else {
            doReturn(true).when(mUserManager).isSystemUser();
        }
        SmsCbMessage msg = fakeSmsCbMessage(null);
        mCellBroadcastProviderTestable.writeMessageToSmsInbox(msg, mContext);

        if (SdkLevel.isAtLeastC()) {
            ArgumentCaptor<ContentValues> valuesCaptor =
                    ArgumentCaptor.forClass(ContentValues.class);
            verify(mMockSmsProvider, times(1)).insert(any(), valuesCaptor.capture());
            ContentValues capturedValues = valuesCaptor.getValue();
            assertThat(capturedValues.getAsBoolean(
                    Telephony.ReadRestriction.RESTRICTED)).isFalse();
        } else {
            verify(mMockSmsProvider, times(1)).insert(any(), any());
        }
    }

    private class FakeSmsProvider extends ContentProvider {
        @Override
        public boolean onCreate() {
            return true;
        }

        @Override
        public Cursor query(Uri uri, String[] projection, String selection,
                String[] selectionArgs, String sortOrder) {
            if (uri.toString().startsWith("content://mms-sms/threadID")) {
                MatrixCursor cursor = new MatrixCursor(
                        new String[]{android.provider.BaseColumns._ID});
                cursor.addRow(new Object[]{123L});
                return cursor;
            }
            return mMockSmsProvider.query(uri, projection, selection, selectionArgs,
                    sortOrder);
        }

        @Override
        public Uri insert(Uri uri, ContentValues values) {
            return mMockSmsProvider.insert(uri, values);
        }

        @Override
        public int delete(Uri uri, String selection, String[] selectionArgs) {
            return mMockSmsProvider.delete(uri, selection, selectionArgs);
        }

        @Override
        public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
            return mMockSmsProvider.update(uri, values, selection, selectionArgs);
        }

        @Override
        public String getType(Uri uri) {
            return mMockSmsProvider.getType(uri);
        }
    }
}
