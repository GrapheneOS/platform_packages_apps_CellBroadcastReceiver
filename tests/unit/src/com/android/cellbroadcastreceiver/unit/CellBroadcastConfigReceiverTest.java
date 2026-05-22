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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import android.content.Intent;
import android.net.Uri;

import com.android.cellbroadcastreceiver.CellBroadcastConfigReceiver;
import com.android.cellbroadcastreceiver.DynamicConfigManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class CellBroadcastConfigReceiverTest extends CellBroadcastTest {
    private CellBroadcastConfigReceiver mReceiver;

    @Before
    public void setUp() throws Exception {
        super.setUp(this.getClass().getSimpleName());
        mReceiver = new CellBroadcastConfigReceiver();
    }

    @After
    public void tearDown() throws Exception {
        super.tearDown();
    }

    @Test
    public void testOnReceive_UnexpectedAction() throws Exception {
        Intent intent = new Intent("com.example.UNEXPECTED_ACTION");

        mReceiver.onReceive(mContext, intent);

        // Verify DynamicConfigManager is never invoked (startService never called)
        verify(mContext, never()).startService(any());
        verify(mContext, never()).sendBroadcast(any());
    }

    @Test
    public void testOnReceive_UpdateWithUri() throws Exception {
        Intent intent = new Intent(DynamicConfigManager.ACTION_UPDATE_CELLBROADCAST_CONFIG);
        intent.setData(Uri.parse("content://test/config.pb"));
        intent.putExtra(DynamicConfigManager.EXTRA_CRC32, 12345L);
        intent.putExtra(DynamicConfigManager.EXTRA_SIZE, 1024L);

        mReceiver.onReceive(mContext, intent);
    }

    @Test
    public void testOnReceive_NullUri_Rollback() throws Exception {
        Intent intent = new Intent(DynamicConfigManager.ACTION_UPDATE_CELLBROADCAST_CONFIG);
        // Null Uri explicitly represents a rollback request

        mReceiver.onReceive(mContext, intent);
    }
}
