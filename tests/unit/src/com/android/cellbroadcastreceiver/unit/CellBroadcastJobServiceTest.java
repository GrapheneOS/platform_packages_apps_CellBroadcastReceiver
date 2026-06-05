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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.UserHandle;
import android.os.UserManager;
import android.platform.test.annotations.EnableFlags;
import android.platform.test.flag.junit.SetFlagsRule;

import com.android.cellbroadcastreceiver.CellBroadcastReceiver;
import com.android.cellbroadcastreceiver.CellBroadcastRestrictedModeHelper;
import com.android.cellbroadcastreceiver.CellBroadcastSettings;
import com.android.cellbroadcastreceiver.R;
import com.android.cellbroadcastreceiver.flags.Flags;
import com.android.modules.utils.build.SdkLevel;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.Mock;

public class CellBroadcastJobServiceTest extends CellBroadcastTest {

    @Rule
    public final SetFlagsRule mSetFlagsRule = new SetFlagsRule();

    private CellBroadcastRestrictedModeHelper.CellBroadcastJobService mJobService;

    @Mock
    private JobParameters mJobParams;
    @Mock
    private JobScheduler mJobScheduler;
    @Mock
    private PackageManager mPackageManager;
    @Mock
    private UserManager mUserManager;
    @Mock
    private ContentResolver mContentResolver;
    @Mock
    private CellBroadcastRestrictedModeHelper.SettingsHelper mMockSettingsHelper;

    private FakeSharedPreferences mFakeSharedPreferences = new FakeSharedPreferences();
    private CellBroadcastReceiver.ActivityManagerProxy mTestActivityManagerProxy;
    private CellBroadcastReceiver.ActivityManagerProxy mBackupActivityManagerProxy;

    @Before
    public void setUp() throws Exception {
        super.setUp(this.getClass().getSimpleName());
        mJobService = new CellBroadcastRestrictedModeHelper.CellBroadcastJobService() {
            @Override
            public Context getApplicationContext() {
                return mContext;
            }
        };

        doReturn(Context.JOB_SCHEDULER_SERVICE)
                .when(mContext).getSystemServiceName(JobScheduler.class);
        doReturn(mJobScheduler).when(mContext).getSystemService(Context.JOB_SCHEDULER_SERVICE);
        doReturn(mPackageManager).when(mContext).getPackageManager();
        doReturn(mUserManager).when(mContext).getSystemService(Context.USER_SERVICE);
        doReturn(mFakeSharedPreferences).when(mContext).getSharedPreferences(anyString(), anyInt());

        mBackupActivityManagerProxy = CellBroadcastReceiver.sActivityManagerProxy;
        mTestActivityManagerProxy = mock(CellBroadcastReceiver.ActivityManagerProxy.class);
        CellBroadcastReceiver.sActivityManagerProxy = mTestActivityManagerProxy;
        CellBroadcastRestrictedModeHelper.sSettingsHelper = mMockSettingsHelper;

        setCurrentUser(true);
    }

    private void setCurrentUser(boolean currentUser) {
        if (SdkLevel.isAtLeastT()) {
            int userId = currentUser ? UserHandle.myUserId() : UserHandle.myUserId() + 1;
            doReturn(userId).when(mTestActivityManagerProxy).getCurrentUser();
        } else {
            doReturn(currentUser).when(mUserManager).isSystemUser();
        }
    }

    @After
    public void tearDown() throws Exception {
        CellBroadcastReceiver.sActivityManagerProxy = mBackupActivityManagerProxy;
        CellBroadcastRestrictedModeHelper.sSettingsHelper =
                new CellBroadcastRestrictedModeHelper.SettingsHelper();
        super.tearDown();
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_WEAR_RESTRICTED_MODE_ALERTS_DEFAULTS)
    public void testOnStartJob_restricted() {
        doReturn(true).when(mPackageManager).hasSystemFeature(PackageManager.FEATURE_WATCH);
        doReturn(mContentResolver).when(mContext).getContentResolver();
        doReturn(CellBroadcastRestrictedModeHelper.TETHERED_CONFIG_RESTRICTED)
                .when(mMockSettingsHelper).getGlobalInt(
                        eq(mContentResolver),
                        eq(CellBroadcastRestrictedModeHelper.SETTING_TETHERED_CONFIG_STATE),
                        anyInt());

        mFakeSharedPreferences.putBoolean(
                CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, true);

        boolean result = mJobService.onStartJob(mJobParams);

        // Verify result is false (job finished)
        assertFalse(result);

        // Verify preference was set to false
        assertFalse(mFakeSharedPreferences.getBoolean(
                CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, true));

        // Verify config service was started
        verify(mContext).startService(any(Intent.class));

        // Verify job was rescheduled
        verify(mJobScheduler).schedule(any(JobInfo.class));
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_WEAR_RESTRICTED_MODE_ALERTS_DEFAULTS)
    public void testOnStartJob_exitingRestricted() {
        doReturn(true).when(mPackageManager).hasSystemFeature(PackageManager.FEATURE_WATCH);
        doReturn(mContentResolver).when(mContext).getContentResolver();
        doReturn(CellBroadcastRestrictedModeHelper.TETHERED_CONFIG_UNKNOWN)
                .when(mMockSettingsHelper).getGlobalInt(
                        eq(mContentResolver),
                        eq(CellBroadcastRestrictedModeHelper.SETTING_TETHERED_CONFIG_STATE),
                        anyInt());

        putResources(R.bool.master_toggle_enabled_default, true);

        // Force preference to false (as if it was restricted before)
        mFakeSharedPreferences.putBoolean(
                CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, false);
        // Force sub-preferences to false
        mFakeSharedPreferences.putBoolean(
                CellBroadcastSettings.KEY_ENABLE_CMAS_AMBER_ALERTS, false);
        mFakeSharedPreferences.putBoolean(
                CellBroadcastSettings.KEY_ENABLE_CMAS_SEVERE_THREAT_ALERTS, false);

        boolean result = mJobService.onStartJob(mJobParams);

        // Verify result is false (job finished)
        assertFalse(result);

        // Verify preference was restored to default (true)
        assertTrue(mFakeSharedPreferences.getBoolean(
                CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, false));

        // Verify sub-preferences were restored to true
        assertTrue(mFakeSharedPreferences.getBoolean(
                CellBroadcastSettings.KEY_ENABLE_CMAS_AMBER_ALERTS, false));
        assertTrue(mFakeSharedPreferences.getBoolean(
                CellBroadcastSettings.KEY_ENABLE_CMAS_SEVERE_THREAT_ALERTS, false));

        // Verify config service was started
        verify(mContext).startService(any(Intent.class));

        // Verify area info update broadcast was sent
        verify(mContext).sendBroadcastAsUser(any(Intent.class), eq(UserHandle.SYSTEM), anyString());

        // Verify job was rescheduled
        verify(mJobScheduler).schedule(any(JobInfo.class));
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_WEAR_RESTRICTED_MODE_ALERTS_DEFAULTS)
    public void testOnStartJob_restricted_withUserPref() {
        // Setup watch and restricted mode
        doReturn(true).when(mPackageManager).hasSystemFeature(PackageManager.FEATURE_WATCH);
        doReturn(mContentResolver).when(mContext).getContentResolver();
        doReturn(CellBroadcastRestrictedModeHelper.TETHERED_CONFIG_RESTRICTED)
                .when(mMockSettingsHelper).getGlobalInt(
                        eq(mContentResolver),
                        eq(CellBroadcastRestrictedModeHelper.SETTING_TETHERED_CONFIG_STATE),
                        anyInt());

        // User explicitly changed a preference
        mFakeSharedPreferences.putBoolean(
                CellBroadcastSettings.ANY_PREFERENCE_CHANGED_BY_USER, true);
        mFakeSharedPreferences.putBoolean(
                CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, true);

        boolean result = mJobService.onStartJob(mJobParams);

        assertFalse(result);

        // Verify preference was NOT set to false (it should stay true because of user pref)
        assertTrue(mFakeSharedPreferences.getBoolean(
                CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, false));
    }

    @Test
    @EnableFlags(Flags.FLAG_ENABLE_WEAR_RESTRICTED_MODE_ALERTS_DEFAULTS)
    public void testOnStartJob_exitingRestricted_withUserPref() {
        // Setup watch and NOT restricted mode
        doReturn(true).when(mPackageManager).hasSystemFeature(PackageManager.FEATURE_WATCH);
        doReturn(mContentResolver).when(mContext).getContentResolver();
        doReturn(CellBroadcastRestrictedModeHelper.TETHERED_CONFIG_UNKNOWN)
                .when(mMockSettingsHelper).getGlobalInt(
                        eq(mContentResolver),
                        eq(CellBroadcastRestrictedModeHelper.SETTING_TETHERED_CONFIG_STATE),
                        anyInt());

        // User explicitly changed a preference
        mFakeSharedPreferences.putBoolean(
                CellBroadcastSettings.ANY_PREFERENCE_CHANGED_BY_USER, true);
        mFakeSharedPreferences.putBoolean(
                CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, false);

        boolean result = mJobService.onStartJob(mJobParams);

        assertFalse(result);

        // Verify preference was NOT restored to default (it should stay false because of user pref)
        assertFalse(mFakeSharedPreferences.getBoolean(
                CellBroadcastSettings.KEY_ENABLE_ALERTS_MASTER_TOGGLE, true));
    }
}
