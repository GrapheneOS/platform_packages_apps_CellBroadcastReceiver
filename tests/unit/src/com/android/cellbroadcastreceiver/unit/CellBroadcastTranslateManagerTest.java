/*
 * Copyright (C) 2025 The Android Open Source Project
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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.icu.util.ULocale;
import android.os.Build;
import android.view.textclassifier.TextClassifier;
import android.view.textclassifier.TextLanguage;
import com.android.cellbroadcastreceiver.CellBroadcastTranslateManager.DefaultTextClassifierWrapper;
import android.platform.test.annotations.RequiresFlagsEnabled;
import android.util.SparseArray;
import android.view.autofill.AutofillId;
import android.view.translation.TranslationCapability;
import android.view.translation.TranslationContext;
import android.view.translation.TranslationResponse;
import android.view.translation.TranslationResponseValue;
import android.view.translation.TranslationSpec;
import android.view.translation.Translator;
import android.view.translation.ViewTranslationRequest;
import android.view.translation.ViewTranslationResponse;
import android.widget.TextView;

import androidx.test.core.app.ApplicationProvider;

import com.android.cellbroadcastreceiver.CellBroadcastTranslateManager;
import com.android.cellbroadcastreceiver.CellBroadcastTranslateManager.TextClassifierWrapper;
import com.android.cellbroadcastreceiver.flags.Flags;
import com.android.cellbroadcastservice.CellBroadcastMetrics;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public class CellBroadcastTranslateManagerTest {

    @Mock private CellBroadcastTranslateManager.TranslateManagerCallback mMockCallback;
    @Mock private CellBroadcastTranslateManager.TranslationManagerWrapper mMockWrapper;
    @Mock private Translator mMockTranslator;
    @Mock private Consumer<ULocale> mMockLocaleConsumer;
    @Mock private Consumer<Boolean> mMockBooleanConsumer;
    @Mock private TextClassifierWrapper mMockTextClassifierWrapper;
    @Mock private PackageManager mMockPackageManager;

    @Captor private ArgumentCaptor<Consumer<Translator>> mConsumerCaptor;
    @Captor private ArgumentCaptor<List<ULocale>> mLocaleListCaptor;

    private Context mContext;
    private CellBroadcastTranslateManager mTranslateManager;
    private final Executor mDirectExecutor = Runnable::run;

    private static final String TEST_PKG = "com.test.translator";
    private static final String TEST_TEXT = "Hello";
    private static final String TARGET_LANG_KO = "ko";
    private static final String PERMISSION_ACCESS_CELL_BROADCAST =
            "android.permission.ACCESS_CELL_BROADCAST";

    @Before
    public void setUp() throws Exception {
        MockitoAnnotations.initMocks(this);
        mContext = spy(ApplicationProvider.getApplicationContext());
        doReturn(mContext).when(mContext).getApplicationContext();
        doReturn(mMockPackageManager).when(mContext).getPackageManager();
        doReturn(new ArrayList<>()).when(mMockPackageManager).queryIntentServices(any(), anyInt());
        doReturn(PackageManager.PERMISSION_GRANTED)
                .when(mMockPackageManager)
                .checkPermission(anyString(), anyString());
        doReturn(null).when(mMockPackageManager).getPackageInfo(anyString(), anyInt());

        mTranslateManager =
                new CellBroadcastTranslateManager(
                        mDirectExecutor,
                        mMockCallback,
                        mMockWrapper,
                        mMockTextClassifierWrapper,
                        mDirectExecutor);
    }

    @After
    public void tearDown() throws Exception {
        if (mTranslateManager != null) {
            mTranslateManager.destroy(mContext);
        }
    }

    private void setupInstalledPackages(
            String packageName, String[] permissions, boolean isSystem) {
        PackageInfo pi = new PackageInfo();
        pi.packageName = packageName;
        pi.requestedPermissions = permissions;
        pi.applicationInfo = new ApplicationInfo();
        if (isSystem) {
            pi.applicationInfo.flags |= ApplicationInfo.FLAG_SYSTEM;
        }
        List<PackageInfo> list = Collections.singletonList(pi);
        doReturn(list)
                .when(mMockPackageManager)
                .getInstalledPackages(eq(PackageManager.GET_PERMISSIONS));
    }

    /**
     * Tests that {@link CellBroadcastTranslateManager#isTranslationManagerAvailable()} returns
     * {@code true} when the underlying wrapper reports that the service is available.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testIsTranslationManagerAvailableTrue() {
        doReturn(true).when(mMockWrapper).isAvailable();
        assertTrue(mTranslateManager.isTranslationManagerAvailable());
    }

    /**
     * Tests that {@link CellBroadcastTranslateManager#isTranslationManagerAvailable()} returns
     * {@code false} when the underlying wrapper reports that the service is not available.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testIsTranslationManagerAvailableFalse() {
        doReturn(false).when(mMockWrapper).isAvailable();
        assertFalse(mTranslateManager.isTranslationManagerAvailable());
    }

    /**
     * Tests the successful initialization of the translator. Verifies that {@link
     * CellBroadcastTranslateManager.TranslateManagerCallback#onTranslatorCreated(boolean)} is
     * called with {@code true} and that the translator is marked as ready.
     */
    @SuppressWarnings("unchecked")
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testInitializeTranslatorSuccess() throws Exception {
        doReturn(true).when(mMockWrapper).isAvailable();
        doAnswer(
                        invocation -> {
                            Executor executor = invocation.getArgument(1);
                            Consumer<Translator> callback = invocation.getArgument(2);
                            executor.execute(() -> callback.accept(mMockTranslator));
                            return null;
                        })
                .when(mMockWrapper)
                .createOnDeviceTranslator(
                        any(TranslationContext.class),
                        any(Executor.class),
                        mConsumerCaptor.capture());

        mTranslateManager.initializeTranslator(ULocale.KOREAN, ULocale.ENGLISH);

        verify(mMockWrapper)
                .createOnDeviceTranslator(
                        any(TranslationContext.class),
                        eq(mDirectExecutor),
                        mConsumerCaptor.capture());
        verify(mMockCallback).onTranslatorCreated(eq(true));
        assertTrue(mTranslateManager.isTranslatorReady());
    }

    /**
     * Tests the failed initialization of the translator where the wrapper returns a null
     * translator. Verifies that {@link
     * CellBroadcastTranslateManager.TranslateManagerCallback#onTranslatorCreated(boolean)} is
     * called with {@code false} and that the translator is not marked as ready.
     */
    @SuppressWarnings("unchecked")
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testInitializeTranslatorFailure() throws Exception {
        doReturn(true).when(mMockWrapper).isAvailable();
        doAnswer(
                        invocation -> {
                            Executor executor = invocation.getArgument(1);
                            Consumer<Translator> callback = invocation.getArgument(2);
                            executor.execute(() -> callback.accept(null));
                            return null;
                        })
                .when(mMockWrapper)
                .createOnDeviceTranslator(
                        any(TranslationContext.class),
                        any(Executor.class),
                        mConsumerCaptor.capture());

        mTranslateManager.initializeTranslator(ULocale.KOREAN, ULocale.ENGLISH);
        verify(mMockCallback).onTranslatorCreated(eq(false));
        assertFalse(mTranslateManager.isTranslatorReady());
    }

    /**
     * Tests that an exception during translator creation is handled gracefully. Verifies that
     * {@link CellBroadcastTranslateManager.TranslateManagerCallback#onTranslatorCreated(boolean)}
     * is called with {@code false}.
     */
    @SuppressWarnings("unchecked")
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testInitializeTranslatorWrapperException() throws Exception {
        doReturn(true).when(mMockWrapper).isAvailable();
        doThrow(new RuntimeException("Wrapper Exception"))
                .when(mMockWrapper)
                .createOnDeviceTranslator(
                        any(TranslationContext.class),
                        any(Executor.class),
                        mConsumerCaptor.capture());

        mTranslateManager.initializeTranslator(ULocale.KOREAN, ULocale.ENGLISH);
        verify(mMockCallback).onTranslatorCreated(eq(false));
        assertFalse(mTranslateManager.isTranslatorReady());
    }

    /**
     * Tests that {@link CellBroadcastTranslateManager#getSettingsIntent()} successfully returns the
     * {@link PendingIntent} provided by the wrapper.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testGetSettingsIntentSuccess() throws Exception {
        doReturn(true).when(mMockWrapper).isAvailable();
        Intent intent = new Intent("TEST_ACTION");
        PendingIntent realPendingIntent =
                PendingIntent.getActivity(mContext, 0, intent, PendingIntent.FLAG_IMMUTABLE);
        doReturn(realPendingIntent)
                .when(mMockWrapper)
                .getOnDeviceTranslationSettingsActivityIntent();

        PendingIntent result = mTranslateManager.getSettingsIntent();
        assertEquals(realPendingIntent, result);
    }

    /**
     * Tests that {@link CellBroadcastTranslateManager#getSettingsIntent()} returns {@code null}
     * when the wrapper throws an exception.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testGetSettingsIntentException() throws Exception {
        doReturn(true).when(mMockWrapper).isAvailable();
        doThrow(new RuntimeException("Settings Exception"))
                .when(mMockWrapper)
                .getOnDeviceTranslationSettingsActivityIntent();
        assertNull(mTranslateManager.getSettingsIntent());
    }

    /**
     * Tests that {@link CellBroadcastTranslateManager#getSettingsIntent()} returns {@code null}
     * when the translation service is not available.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testGetSettingsIntentNotAvailable() throws Exception {
        doReturn(false).when(mMockWrapper).isAvailable();
        assertNull(mTranslateManager.getSettingsIntent());
    }

    /**
     * Tests that calling {@link CellBroadcastTranslateManager#startOnDeviceTranslation(String,
     * android.view.autofill.AutofillId)} when the translator is not ready results in an immediate
     * failure callback.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testStartOnDeviceTranslationNotReady() {
        doReturn(true).when(mMockWrapper).isAvailable();
        mTranslateManager.startOnDeviceTranslation("Test text", null);
        verify(mMockCallback).onTranslationCompleted(eq(null), eq(
                CellBroadcastMetrics.ERRTYPE_TRANSLATION_UNKNOWN));
    }

    /**
     * Tests that calling {@link CellBroadcastTranslateManager#startOnDeviceTranslation(String,
     * android.view.autofill.AutofillId)} with a null AutofillId results in an immediate failure
     * callback, even if the translator is ready.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testStartOnDeviceTranslationNullAutofillId() {
        doReturn(true).when(mMockWrapper).isAvailable();
        doAnswer(
                        invocation -> {
                            Executor executor = invocation.getArgument(1);
                            Consumer<Translator> callback = invocation.getArgument(2);
                            executor.execute(() -> callback.accept(mMockTranslator));
                            return null;
                        })
                .when(mMockWrapper)
                .createOnDeviceTranslator(
                        any(TranslationContext.class), any(Executor.class), any());
        mTranslateManager.initializeTranslator(ULocale.KOREAN, ULocale.ENGLISH);
        assertTrue(mTranslateManager.isTranslatorReady());

        mTranslateManager.startOnDeviceTranslation("Test text", null);
        verify(mMockCallback).onTranslationCompleted(eq(null), eq(
                CellBroadcastMetrics.ERRTYPE_TRANSLATION_UNKNOWN));
    }

    /**
     * Tests the successful language detection flow. Verifies that {@link
     * CellBroadcastTranslateManager.TranslateManagerCallback#onLanguageDetectionCompleted(
     * Optional)} is called with the correctly detected {@link ULocale}.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testDetectLanguageDetectionSuccess() {
        List<ULocale> detectedLocales = Collections.singletonList(ULocale.forLanguageTag("es"));
        doReturn(detectedLocales).when(mMockTextClassifierWrapper).detectLanguage("Hola");

        mTranslateManager.detectLanguage("Hola");

        ArgumentCaptor<List<ULocale>> captor = mLocaleListCaptor;
        verify(mMockCallback).onLanguageDetectionCompleted(captor.capture());

        List<ULocale> capturedList = captor.getValue();
        assertFalse("List should not be empty on success", capturedList.isEmpty());
        assertEquals(
                "Detected language should be Spanish", "es", capturedList.get(0).getLanguage());
    }

    /**
     * Tests the failed language detection flow. Verifies that {@link
     * CellBroadcastTranslateManager.TranslateManagerCallback#onLanguageDetectionCompleted(
     * Optional)} is called with an empty {@link Optional}.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testDetectLanguageDetectionFailed() {
        doReturn(Collections.emptyList())
                .when(mMockTextClassifierWrapper)
                .detectLanguage(any(String.class));

        mTranslateManager.detectLanguage("...?");

        ArgumentCaptor<List<ULocale>> captor = mLocaleListCaptor;
        verify(mMockCallback).onLanguageDetectionCompleted(captor.capture());

        assertTrue("List should be empty on failure", captor.getValue().isEmpty());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testLanguageDetection_SingleLanguageHighConfidence_ReturnsSingleLanguage() {
        TextClassifier mockClassifier = mock(TextClassifier.class);
        ULocale es = ULocale.forLanguageTag("es");
        ULocale fr = ULocale.forLanguageTag("fr");
        TextLanguage textLanguage = new TextLanguage.Builder()
                .putLocale(es, 0.90f)
                .putLocale(fr, 0.05f)
                .build();
        doReturn(textLanguage).when(mockClassifier)
                .detectLanguage(any(TextLanguage.Request.class));

        DefaultTextClassifierWrapper wrapper =
                new DefaultTextClassifierWrapper(mockClassifier);
        List<ULocale> locales = wrapper.detectLanguage("Hola");
        assertEquals(1, locales.size());
        assertEquals("es", locales.get(0).getLanguage());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testLanguageDetection_DualLanguage_LowScore_OffersTranslation() {
        TextClassifier mockClassifier = mock(TextClassifier.class);
        ULocale es = ULocale.forLanguageTag("es");
        ULocale fr = ULocale.forLanguageTag("fr");
        TextLanguage textLanguage = new TextLanguage.Builder()
                .putLocale(es, 0.30f)
                .putLocale(fr, 0.20f)
                .build();
        doReturn(textLanguage).when(mockClassifier)
                .detectLanguage(any(TextLanguage.Request.class));

        DefaultTextClassifierWrapper wrapper =
                new DefaultTextClassifierWrapper(mockClassifier);
        List<ULocale> locales = wrapper.detectLanguage("Low score multi text");
        assertEquals(2, locales.size());
        assertEquals("es", locales.get(0).getLanguage());
        assertEquals("fr", locales.get(1).getLanguage());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testLanguageDetection_SingleLanguage_FollowsStrictThreshold() {
        TextClassifier mockClassifier = mock(TextClassifier.class);
        ULocale es = ULocale.forLanguageTag("es");
        TextLanguage textLanguage = new TextLanguage.Builder()
                .putLocale(es, 0.70f)
                .build();
        doReturn(textLanguage).when(mockClassifier)
                .detectLanguage(any(TextLanguage.Request.class));

        DefaultTextClassifierWrapper wrapper =
                new DefaultTextClassifierWrapper(mockClassifier);
        List<ULocale> locales = wrapper.detectLanguage("Hola");
        assertTrue(locales.isEmpty());
    }


    /**
     * Tests that calling {@link CellBroadcastTranslateManager#destroy(Context)} successfully
     * destroys the translator instance and nullifies the internal reference.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testDestroyDestroysAndNullifiesTranslator() throws Exception {
        doReturn(true).when(mMockWrapper).isAvailable();
        doAnswer(
                        invocation -> {
                            Executor executor = invocation.getArgument(1);
                            Consumer<Translator> callback = invocation.getArgument(2);
                            executor.execute(() -> callback.accept(mMockTranslator));
                            return null;
                        })
                .when(mMockWrapper)
                .createOnDeviceTranslator(
                        any(TranslationContext.class),
                        any(Executor.class),
                        mConsumerCaptor.capture());

        mTranslateManager.initializeTranslator(ULocale.KOREAN, ULocale.ENGLISH);

        // Verify that the translator is ready.
        assertTrue(
                "Precondition failed: Translator should be ready.",
                mTranslateManager.isTranslatorReady());
        verify(mMockCallback).onTranslatorCreated(eq(true));

        mTranslateManager.destroy(mContext);

        // Verify that the translator's destroy() method was called
        // and the translator instance within the manager is now null.
        verify(mMockTranslator, times(1)).destroy();
        assertFalse(
                "Translator should be null after being destroyed.",
                mTranslateManager.isTranslatorReady());
    }

    /**
     * Verifies that onTranslatorCreated(false) is called when the TranslationManager is unavailable
     * during initialization.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testInitializeTranslatorWhenManagerUnavailable() {
        doReturn(false).when(mMockWrapper).isAvailable();

        mTranslateManager =
                new CellBroadcastTranslateManager(
                        mDirectExecutor,
                        mMockCallback,
                        mMockWrapper,
                        mMockTextClassifierWrapper,
                        mDirectExecutor);

        mTranslateManager.initializeTranslator(ULocale.KOREAN, ULocale.ENGLISH);

        verify(mMockCallback).onTranslatorCreated(eq(false));
        verify(mMockWrapper, never()).createOnDeviceTranslator(any(), any(), any());
    }

    /**
     * Tests language detection behavior with a low-confidence score. Verifies that it's treated as
     * a detection failure.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testDetectLanguageLowConfidence() {
        doReturn(Collections.emptyList())
                .when(mMockTextClassifierWrapper)
                .detectLanguage(anyString());

        mTranslateManager.detectLanguage("Hola");

        ArgumentCaptor<List<ULocale>> captor = mLocaleListCaptor;
        verify(mMockCallback).onLanguageDetectionCompleted(captor.capture());

        assertTrue(
                "List should be empty for low-confidence results",
                captor.getValue().isEmpty());
    }

    /**
     * Tests language detection behavior when an exception occurs. Verifies that the failure is
     * handled gracefully.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testDetectLanguageExceptionHandling() {
        doThrow(new RuntimeException("Detection Exception"))
                .when(mMockTextClassifierWrapper)
                .detectLanguage(anyString());

        mTranslateManager.detectLanguage("Exception test");

        ArgumentCaptor<List<ULocale>> captor = mLocaleListCaptor;
        verify(mMockCallback).onLanguageDetectionCompleted(captor.capture());
        assertTrue(
                "List should be empty when an exception occurs", captor.getValue().isEmpty());
    }

    /** Tests the translation flow when the service returns a null response. */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testStartOnDeviceTranslationNullResponse() {
        doReturn(true).when(mMockWrapper).isAvailable();
        doAnswer(
                        invocation -> {
                            Consumer<Translator> callback = invocation.getArgument(2);
                            callback.accept(mMockTranslator);
                            return null;
                        })
                .when(mMockWrapper)
                .createOnDeviceTranslator(any(), any(), any());
        mTranslateManager.initializeTranslator(ULocale.KOREAN, ULocale.ENGLISH);
        assertTrue(mTranslateManager.isTranslatorReady());

        doAnswer(
                        invocation -> {
                            Consumer<TranslationResponse> consumer = invocation.getArgument(3);
                            consumer.accept(null);
                            return null;
                        })
                .when(mMockTranslator)
                .translate(any(), any(), any(), any());

        AutofillId realAutofillId = new TextView(mContext).getAutofillId();

        mTranslateManager.startOnDeviceTranslation("Test text", realAutofillId);

        verify(mMockCallback).onTranslationCompleted(eq(null), eq(
                CellBroadcastMetrics.ERRTYPE_TRANSLATION_UNKNOWN));
    }

    /**
     * Tests the translation flow when the service returns a response with a failure status code.
     */
    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testStartOnDeviceTranslationFailureStatusCode() {
        doReturn(true).when(mMockWrapper).isAvailable();
        doAnswer(
                        invocation -> {
                            Consumer<Translator> callback = invocation.getArgument(2);
                            callback.accept(mMockTranslator);
                            return null;
                        })
                .when(mMockWrapper)
                .createOnDeviceTranslator(any(), any(), any());
        mTranslateManager.initializeTranslator(ULocale.KOREAN, ULocale.ENGLISH);
        assertTrue(mTranslateManager.isTranslatorReady());

        AutofillId realAutofillId = new TextView(mContext).getAutofillId();

        TranslationResponse failureResponse =
                createMockTranslationResponse(null, false, realAutofillId);

        doAnswer(
                        invocation -> {
                            Consumer<TranslationResponse> consumer = invocation.getArgument(3);
                            consumer.accept(failureResponse);
                            return null;
                        })
                .when(mMockTranslator)
                .translate(any(), any(), any(), any());

        mTranslateManager.startOnDeviceTranslation("Test text", realAutofillId);

        verify(mMockCallback).onTranslationCompleted(eq(null), eq(
                CellBroadcastMetrics.ERRTYPE_TRANSLATION_UNKNOWN));
    }

    // The createMockTranslationResponse helper method is also modified to accept an AutofillId
    // as an argument.
    private TranslationResponse createMockTranslationResponse(
            String translatedText, boolean success, AutofillId autofillId) {
        ViewTranslationResponse viewResponse =
                new ViewTranslationResponse.Builder(autofillId)
                        .setValue(
                                ViewTranslationRequest.ID_TEXT,
                                new TranslationResponseValue.Builder(
                                                success
                                                        ? TranslationResponseValue.STATUS_SUCCESS
                                                        : TranslationResponseValue.STATUS_ERROR)
                                        .setText(translatedText)
                                        .build())
                        .build();

        SparseArray<ViewTranslationResponse> sparseArray = new SparseArray<>();
        sparseArray.put(0, viewResponse);
        return new TranslationResponse.Builder(TranslationResponse.TRANSLATION_STATUS_SUCCESS)
                .setViewTranslationResponses(sparseArray)
                .build();
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testResolveTargetLanguageSystemZhTwNoCapReturnsSystemLocale() {
        Locale systemLocale = Locale.TAIWAN;
        doReturn(true).when(mMockWrapper).isAvailable();
        PendingIntent mockPendingIntent =
                PendingIntent.getActivity(mContext, 0, new Intent(), PendingIntent.FLAG_IMMUTABLE);
        doReturn(mockPendingIntent)
                .when(mMockWrapper)
                .getOnDeviceTranslationSettingsActivityIntent();
        doReturn(Collections.emptySet())
                .when(mMockWrapper)
                .getOnDeviceTranslationCapabilities(anyInt(), anyInt());

        Consumer<ULocale> mockCallback = mMockLocaleConsumer;
        mTranslateManager.resolveTargetLanguage(systemLocale, mockCallback);

        ArgumentCaptor<ULocale> captor = ArgumentCaptor.forClass(ULocale.class);
        verify(mockCallback).accept(captor.capture());
        assertEquals(systemLocale.getLanguage(), captor.getValue().getName());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testResolveTargetLanguageSystemZhHkNoCapReturnsSystemLocale() {
        Locale systemLocale = new Locale("zh", "HK");
        doReturn(true).when(mMockWrapper).isAvailable();
        PendingIntent mockPendingIntent =
                PendingIntent.getActivity(mContext, 0, new Intent(), PendingIntent.FLAG_IMMUTABLE);
        doReturn(mockPendingIntent)
                .when(mMockWrapper)
                .getOnDeviceTranslationSettingsActivityIntent();
        doReturn(Collections.emptySet())
                .when(mMockWrapper)
                .getOnDeviceTranslationCapabilities(anyInt(), anyInt());

        Consumer<ULocale> mockCallback = mMockLocaleConsumer;
        mTranslateManager.resolveTargetLanguage(systemLocale, mockCallback);

        ArgumentCaptor<ULocale> captor = ArgumentCaptor.forClass(ULocale.class);
        verify(mockCallback).accept(captor.capture());
        assertEquals(systemLocale.getLanguage(), captor.getValue().getName());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testResolveTargetLanguageSystemZhCnNoCapReturnsSystemLocale() {
        Locale systemLocale = Locale.CHINA;
        doReturn(true).when(mMockWrapper).isAvailable();
        doReturn(Collections.emptySet())
                .when(mMockWrapper)
                .getOnDeviceTranslationCapabilities(anyInt(), anyInt());

        Consumer<ULocale> mockCallback = mMockLocaleConsumer;
        mTranslateManager.resolveTargetLanguage(systemLocale, mockCallback);

        ArgumentCaptor<ULocale> captor = ArgumentCaptor.forClass(ULocale.class);
        verify(mockCallback).accept(captor.capture());
        assertEquals(systemLocale.getLanguage(), captor.getValue().getName());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testResolveTargetLanguageWithCapabilityReturnsSupportedLocale() {
        setupMockTranslationCapability("zh_Hant");

        Consumer<ULocale> mockCallback = mMockLocaleConsumer;
        mTranslateManager.resolveTargetLanguage(Locale.TAIWAN, mockCallback);

        ArgumentCaptor<ULocale> captor = ArgumentCaptor.forClass(ULocale.class);
        verify(mockCallback).accept(captor.capture());

        assertEquals("zh_Hant", captor.getValue().getName());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testResolveTargetLanguageWithCapabilityReturnsZhTw() {
        setupMockTranslationCapability("zh_TW");

        Consumer<ULocale> mockCallback = mMockLocaleConsumer;
        mTranslateManager.resolveTargetLanguage(Locale.TAIWAN, mockCallback);

        ArgumentCaptor<ULocale> captor = ArgumentCaptor.forClass(ULocale.class);
        verify(mockCallback).accept(captor.capture());
        assertEquals("zh_TW", captor.getValue().getName());
    }

    private void setupMockTranslationCapability(String targetLanguageTag) {
        TranslationSpec sourceSpec =
                new TranslationSpec(ULocale.ENGLISH, TranslationSpec.DATA_FORMAT_TEXT);
        TranslationSpec targetSpec =
                new TranslationSpec(
                        new ULocale(targetLanguageTag), TranslationSpec.DATA_FORMAT_TEXT);

        TranslationCapability capability =
                new TranslationCapability(
                        TranslationCapability.STATE_ON_DEVICE,
                        sourceSpec,
                        targetSpec,
                        true, /* uiTranslationEnabled */
                        0 /* supportedTranslationFlags */);
        Set<TranslationCapability> capabilities = new HashSet<>();
        capabilities.add(capability);

        PendingIntent mockPendingIntent =
                PendingIntent.getActivity(mContext, 0, new Intent(), PendingIntent.FLAG_IMMUTABLE);
        doReturn(mockPendingIntent)
                .when(mMockWrapper)
                .getOnDeviceTranslationSettingsActivityIntent();
        doReturn(true).when(mMockWrapper).isAvailable();
        doReturn(capabilities)
                .when(mMockWrapper)
                .getOnDeviceTranslationCapabilities(anyInt(), anyInt());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testIsOnDeviceTranslationSupportedNoCapabilitiesReturnsFalse() {
        doReturn(true).when(mMockWrapper).isAvailable();
        PendingIntent mockPendingIntent =
                PendingIntent.getActivity(mContext, 0, new Intent(), PendingIntent.FLAG_IMMUTABLE);
        doReturn(mockPendingIntent)
                .when(mMockWrapper)
                .getOnDeviceTranslationSettingsActivityIntent();
        doReturn(Collections.emptySet())
                .when(mMockWrapper)
                .getOnDeviceTranslationCapabilities(anyInt(), anyInt());
        Consumer<Boolean> mockCallback = mMockBooleanConsumer;

        mTranslateManager.checkOnDeviceTranslationCapability(mockCallback);

        verify(mockCallback).accept(false);
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testCheckOnDeviceTranslationCapabilityAllConditionsMetReturnsTrue() {
        doReturn(true).when(mMockWrapper).isAvailable();
        PendingIntent mockPendingIntent =
                PendingIntent.getActivity(mContext, 0, new Intent(), PendingIntent.FLAG_IMMUTABLE);
        doReturn(mockPendingIntent)
                .when(mMockWrapper)
                .getOnDeviceTranslationSettingsActivityIntent();
        TranslationCapability capability =
                new TranslationCapability(
                        TranslationCapability.STATE_ON_DEVICE,
                        new TranslationSpec(ULocale.ENGLISH, TranslationSpec.DATA_FORMAT_TEXT),
                        new TranslationSpec(ULocale.FRENCH, TranslationSpec.DATA_FORMAT_TEXT),
                        true,
                        0);
        doReturn(Collections.singleton(capability))
                .when(mMockWrapper)
                .getOnDeviceTranslationCapabilities(anyInt(), anyInt());
        Consumer<Boolean> mockCallback = mMockBooleanConsumer;
        mTranslateManager.checkOnDeviceTranslationCapability(mockCallback);

        verify(mockCallback).accept(true);
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testCheckOnDeviceTranslationCapabilityIgnoresDuplicateRequests() {
        Executor mockExecutor = mock(Executor.class);
        mTranslateManager =
                new CellBroadcastTranslateManager(
                        mDirectExecutor,
                        mMockCallback,
                        mMockWrapper,
                        mMockTextClassifierWrapper,
                        mockExecutor);
        doReturn(true).when(mMockWrapper).isAvailable();
        Consumer<Boolean> mockCallback = mMockBooleanConsumer;

        mTranslateManager.checkOnDeviceTranslationCapability(mockCallback);

        ArgumentCaptor<Runnable> runnableCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(mockExecutor, times(1)).execute(runnableCaptor.capture());

        mTranslateManager.checkOnDeviceTranslationCapability(mockCallback);

        verify(mockExecutor, times(1)).execute(any());

        runnableCaptor.getValue().run();
        mTranslateManager.checkOnDeviceTranslationCapability(mockCallback);

        verify(mockExecutor, times(2)).execute(any());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testResolveTargetLanguageIgnoresDuplicateRequests() {
        Executor mockExecutor = mock(Executor.class);
        mTranslateManager =
                new CellBroadcastTranslateManager(
                        mDirectExecutor,
                        mMockCallback,
                        mMockWrapper,
                        mMockTextClassifierWrapper,
                        mockExecutor);
        Locale systemLocale = Locale.KOREAN;
        Consumer<ULocale> mockCallback = mMockLocaleConsumer;

        mTranslateManager.resolveTargetLanguage(systemLocale, mockCallback);

        ArgumentCaptor<Runnable> runnableCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(mockExecutor, times(1)).execute(runnableCaptor.capture());

        mTranslateManager.resolveTargetLanguage(systemLocale, mockCallback);

        verify(mockExecutor, times(1)).execute(any());

        runnableCaptor.getValue().run();
        mTranslateManager.resolveTargetLanguage(systemLocale, mockCallback);

        verify(mockExecutor, times(2)).execute(any());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testCheckOnDeviceTranslationCapabilityExceptionReturnsFalse() {
        doReturn(true).when(mMockWrapper).isAvailable();
        doThrow(new RuntimeException("Service failure"))
                .when(mMockWrapper)
                .getOnDeviceTranslationCapabilities(anyInt(), anyInt());

        Consumer<Boolean> mockCallback = mMockBooleanConsumer;
        mTranslateManager.checkOnDeviceTranslationCapability(mockCallback);

        verify(mockCallback).accept(false);
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testResolveTargetLanguageExceptionReturnsDefault() {
        Locale systemLocale = Locale.TAIWAN;
        doReturn(true).when(mMockWrapper).isAvailable();
        doThrow(new RuntimeException("Service failure"))
                .when(mMockWrapper)
                .getOnDeviceTranslationCapabilities(anyInt(), anyInt());

        Consumer<ULocale> mockCallback = mMockLocaleConsumer;
        mTranslateManager.resolveTargetLanguage(systemLocale, mockCallback);

        ArgumentCaptor<ULocale> captor = ArgumentCaptor.forClass(ULocale.class);
        verify(mockCallback).accept(captor.capture());
        assertEquals(systemLocale.getLanguage(), captor.getValue().getName());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testCheckOnDeviceTranslationCapabilityTimeoutCancelsTask() throws Exception {
        ExecutorService mockExecutorService = mock(ExecutorService.class);
        Future mockFuture = mock(Future.class);
        doReturn(mockFuture).when(mockExecutorService).submit(any(Runnable.class));
        mTranslateManager =
                new CellBroadcastTranslateManager(
                        mDirectExecutor,
                        mMockCallback,
                        mMockWrapper,
                        mMockTextClassifierWrapper,
                        mockExecutorService);
        doReturn(true).when(mMockWrapper).isAvailable();

        Consumer<Boolean> mockCallback = mMockBooleanConsumer;
        mTranslateManager.checkOnDeviceTranslationCapability(mockCallback);

        verify(mockExecutorService).submit(any(Runnable.class));

        Thread.sleep(500);

        verify(mockCallback).accept(false);
        verify(mockFuture).cancel(true);
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_TRANSLATION)
    public void testResolveTargetLanguageTimeoutCancelsTask() throws Exception {
        ExecutorService mockExecutorService = mock(ExecutorService.class);
        Future mockFuture = mock(Future.class);
        doReturn(mockFuture).when(mockExecutorService).submit(any(Runnable.class));

        mTranslateManager =
                new CellBroadcastTranslateManager(
                        mDirectExecutor,
                        mMockCallback,
                        mMockWrapper,
                        mMockTextClassifierWrapper,
                        mockExecutorService);

        Consumer<ULocale> mockCallback = mMockLocaleConsumer;
        Locale systemLocale = Locale.TAIWAN;

        mTranslateManager.resolveTargetLanguage(systemLocale, mockCallback);

        verify(mockExecutorService).submit(any(Runnable.class));

        Thread.sleep(500);

        ArgumentCaptor<ULocale> captor = ArgumentCaptor.forClass(ULocale.class);
        verify(mockCallback).accept(captor.capture());
        assertEquals(systemLocale.getLanguage(), captor.getValue().getName());

        verify(mockFuture).cancel(true);
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationSendsCorrectIntent() {
        String sourceText = "Help me!";

        PackageManager mockPm = mock(PackageManager.class);
        doReturn(mockPm).when(mContext).getPackageManager();

        List<ResolveInfo> mockReceivers = new ArrayList<>();
        ResolveInfo ri = new ResolveInfo();
        ri.activityInfo = new android.content.pm.ActivityInfo();
        ri.activityInfo.packageName = "com.system.translator";
        mockReceivers.add(ri);
        doReturn(mockReceivers).when(mockPm).queryBroadcastReceivers(any(Intent.class), anyInt());

        mTranslateManager.startIntentTranslation(mContext, sourceText, TARGET_LANG_KO);

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);

        verify(mContext).sendBroadcast(intentCaptor.capture());

        Intent capturedIntent = intentCaptor.getValue();
        assertEquals(
                CellBroadcastTranslateManager.ACTION_CB_TRANSLATION_REQUEST,
                capturedIntent.getAction());
        assertEquals(
                sourceText,
                capturedIntent.getStringExtra(CellBroadcastTranslateManager.EXTRA_SOURCE_TEXT));
        assertEquals(
                TARGET_LANG_KO,
                capturedIntent.getStringExtra(CellBroadcastTranslateManager.EXTRA_TARGET_LANGUAGE));
        assertNotNull(capturedIntent.getPackage());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testOnReceiveTranslationResult() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.BAKLAVA);
        String translatedText = "도와주세요!";

        PackageManager mockPm = mock(PackageManager.class);
        doReturn(mockPm).when(mContext).getPackageManager();
        List<ResolveInfo> mockReceivers = new ArrayList<>();
        ResolveInfo ri = new ResolveInfo();
        ri.activityInfo = new android.content.pm.ActivityInfo();
        ri.activityInfo.packageName = "com.system.translator";
        mockReceivers.add(ri);
        doReturn(mockReceivers).when(mockPm).queryBroadcastReceivers(any(Intent.class), anyInt());

        mTranslateManager.startIntentTranslation(mContext, "Help me!", TARGET_LANG_KO);

        ArgumentCaptor<BroadcastReceiver> receiverCaptor =
                ArgumentCaptor.forClass(BroadcastReceiver.class);
        verify(mContext)
                .registerReceiver(
                        receiverCaptor.capture(),
                        any(IntentFilter.class),
                        anyString(),
                        any(),
                        anyInt());

        BroadcastReceiver receiver = receiverCaptor.getValue();
        Intent resultIntent =
                new Intent(CellBroadcastTranslateManager.ACTION_CB_TRANSLATION_RESULT);

        Field idField = CellBroadcastTranslateManager.class.getDeclaredField("mCurrentRequestId");
        idField.setAccessible(true);
        AtomicReference<Long> idRef = (AtomicReference<Long>) idField.get(mTranslateManager);
        resultIntent.putExtra(CellBroadcastTranslateManager.EXTRA_MESSAGE_ID, idRef.get());
        resultIntent.putExtra(CellBroadcastTranslateManager.EXTRA_TRANSLATED_TEXT, translatedText);
        resultIntent.putExtra(CellBroadcastTranslateManager.EXTRA_TRANSLATION_SUCCESS, true);

        receiver.onReceive(mContext, resultIntent);

        verify(mMockCallback).onTranslationCompleted(eq(translatedText), eq(
                CellBroadcastMetrics.ERRTYPE_TRANSLATION_NONE));
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testOnReceiveTranslationResultMismatchId() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.BAKLAVA);
        PackageManager mockPm = mock(PackageManager.class);
        doReturn(mockPm).when(mContext).getPackageManager();
        List<ResolveInfo> mockReceivers = new ArrayList<>();
        ResolveInfo ri = new ResolveInfo();
        ri.activityInfo = new android.content.pm.ActivityInfo();
        ri.activityInfo.packageName = "com.system.translator";
        mockReceivers.add(ri);
        doReturn(mockReceivers).when(mockPm).queryBroadcastReceivers(any(Intent.class), anyInt());

        mTranslateManager.startIntentTranslation(mContext, "Help", TARGET_LANG_KO);

        ArgumentCaptor<BroadcastReceiver> receiverCaptor =
                ArgumentCaptor.forClass(BroadcastReceiver.class);
        verify(mContext)
                .registerReceiver(
                        receiverCaptor.capture(),
                        any(IntentFilter.class),
                        anyString(),
                        any(),
                        anyInt());

        BroadcastReceiver receiver = receiverCaptor.getValue();
        Intent resultIntent =
                new Intent(CellBroadcastTranslateManager.ACTION_CB_TRANSLATION_RESULT);
        resultIntent.putExtra(CellBroadcastTranslateManager.EXTRA_MESSAGE_ID, 999L);
        resultIntent.putExtra(CellBroadcastTranslateManager.EXTRA_TRANSLATED_TEXT, "Fail");

        receiver.onReceive(mContext, resultIntent);

        verify(mMockCallback, never()).onTranslationCompleted(anyString(), anyInt());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationNoReceivers() {
        PackageManager mockPm = mock(PackageManager.class);
        doReturn(mockPm).when(mContext).getPackageManager();
        doReturn(new ArrayList<>())
                .when(mockPm)
                .queryBroadcastReceivers(any(Intent.class), anyInt());

        mTranslateManager.startIntentTranslation(mContext, "Help", TARGET_LANG_KO);

        verify(mMockCallback).onTranslationCompleted(eq(null), eq(
                CellBroadcastMetrics.ERRTYPE_TRANSLATION_PACKAGE_NOT_FOUND));
    }

    @Test
    public void testIsLanguageTranslationAvailableSystemOnlyCheck() {
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.BAKLAVA);

        PackageManager mockPm = mock(PackageManager.class);
        doReturn(mockPm).when(mContext).getPackageManager();
        ResolveInfo ri = createResolveInfo(TEST_PKG, true);
        List<ResolveInfo> mockReceivers = Collections.singletonList(ri);

        doReturn(mockReceivers)
                .when(mockPm)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));

        doReturn(PackageManager.PERMISSION_GRANTED)
                .when(mockPm)
                .checkPermission(eq(PERMISSION_ACCESS_CELL_BROADCAST), eq(TEST_PKG));

        assertTrue(mTranslateManager.canHandleTranslationRequest(mContext));
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationAndroidCWithPermissionSuccess() {
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.BAKLAVA);

        PackageManager mockPm = mock(PackageManager.class);
        doReturn(mockPm).when(mContext).getPackageManager();
        ResolveInfo ri = createResolveInfo(TEST_PKG, true);
        doReturn(Collections.singletonList(ri))
                .when(mockPm)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));

        doReturn(PackageManager.PERMISSION_GRANTED)
                .when(mockPm)
                .checkPermission(eq(PERMISSION_ACCESS_CELL_BROADCAST), eq(TEST_PKG));

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext).sendBroadcast(intentCaptor.capture());
        assertEquals(TEST_PKG, intentCaptor.getValue().getPackage());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationAndroidCNoPermissionButPreloadUnrequestedFallbackSuccess()
            throws Exception {
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.BAKLAVA);

        doReturn(mContext).when(mContext).getApplicationContext();
        PackageManager mockPm = mock(PackageManager.class);
        doReturn(mockPm).when(mContext).getPackageManager();
        ResolveInfo ri = createResolveInfo(TEST_PKG, true);
        doReturn(Collections.singletonList(ri))
                .when(mockPm)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));
        doReturn(PackageManager.PERMISSION_DENIED)
                .when(mockPm)
                .checkPermission(eq(PERMISSION_ACCESS_CELL_BROADCAST), eq(TEST_PKG));
        int preloadCheckFlags = PackageManager.GET_PERMISSIONS | PackageManager.MATCH_FACTORY_ONLY;
        PackageInfo pi = new PackageInfo();
        pi.packageName = TEST_PKG;
        pi.requestedPermissions = new String[] {"android.permission.INTERNET"};
        doReturn(pi).when(mockPm).getPackageInfo(eq(TEST_PKG), eq(preloadCheckFlags));

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        verify(mContext).sendBroadcast(any(Intent.class));
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationPreAndroidCUniqueSystemAppSuccess() {
        assumeTrue(Build.VERSION.SDK_INT <= Build.VERSION_CODES.BAKLAVA);

        PackageManager mockPm = mock(PackageManager.class);
        doReturn(mockPm).when(mContext).getPackageManager();

        ResolveInfo ri = createResolveInfo(TEST_PKG, true);
        doReturn(Collections.singletonList(ri))
                .when(mockPm)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        verify(mContext).sendBroadcast(any(Intent.class));
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslation_AmbiguousReceivers_Failure() {
        PackageManager mockPm = mock(PackageManager.class);
        doReturn(mockPm).when(mContext).getPackageManager();

        List<ResolveInfo> receivers = new ArrayList<>();
        receivers.add(createResolveInfo("pkg1", true));
        receivers.add(createResolveInfo("pkg2", true));

        doReturn(receivers)
                .when(mockPm)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));

        doReturn(PackageManager.PERMISSION_DENIED)
                .when(mockPm)
                .checkPermission(anyString(), anyString());

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        verify(mContext, never()).sendBroadcast(any(Intent.class));
        verify(mMockCallback).onTranslationCompleted(eq(null), eq(
                CellBroadcastMetrics.ERRTYPE_TRANSLATION_PACKAGE_NOT_FOUND));
    }

    /** Helper to create mock ResolveInfo with ApplicationInfo flags */
    private ResolveInfo createResolveInfo(String packageName, boolean isSystem) {
        ResolveInfo ri = new ResolveInfo();
        ri.activityInfo = new android.content.pm.ActivityInfo();
        ri.activityInfo.packageName = packageName;
        ri.activityInfo.name = "TestTranslationReceiver";

        ri.activityInfo.applicationInfo = new android.content.pm.ApplicationInfo();
        ri.activityInfo.applicationInfo.packageName = packageName;

        if (isSystem) {
            ri.activityInfo.applicationInfo.flags |= android.content.pm.ApplicationInfo.FLAG_SYSTEM;
        }
        return ri;
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testNewIntentUnregistersExistingReceiver() throws Exception {
        PackageManager mockPm = mock(PackageManager.class);
        doReturn(mockPm).when(mContext).getPackageManager();
        ResolveInfo ri = createResolveInfo(TEST_PKG, true);
        doReturn(Collections.singletonList(ri))
                .when(mockPm)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));
        doReturn(PackageManager.PERMISSION_GRANTED)
                .when(mockPm)
                .checkPermission(eq(PERMISSION_ACCESS_CELL_BROADCAST), eq(TEST_PKG));

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);
        mTranslateManager.destroy(mContext);

        verify(mContext, atLeastOnce()).unregisterReceiver(any(BroadcastReceiver.class));

        Field receiverField =
                CellBroadcastTranslateManager.class.getDeclaredField("mResultReceiver");
        receiverField.setAccessible(true);
        assertNull("Receiver should be null after destroy", receiverField.get(mTranslateManager));
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationSendsCorrectIntentWithToken() {
        String sourceText = "Help me!";
        List<ResolveInfo> mockReceivers =
                Collections.singletonList(createResolveInfo(TEST_PKG, true));
        doReturn(mockReceivers)
                .when(mMockPackageManager)
                .queryBroadcastReceivers(any(Intent.class), anyInt());

        mTranslateManager.startIntentTranslation(mContext, sourceText, TARGET_LANG_KO);

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext).sendBroadcast(intentCaptor.capture());

        Intent capturedIntent = intentCaptor.getValue();
        assertEquals(
                CellBroadcastTranslateManager.ACTION_CB_TRANSLATION_REQUEST,
                capturedIntent.getAction());
        assertNotNull(
                capturedIntent.getParcelableExtra(
                        CellBroadcastTranslateManager.EXTRA_TRANSLATION_AUTH_TOKEN));
        assertNull(capturedIntent.getStringExtra("android.telephony.extra.SENDER_PACKAGE"));
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testOnReceiveTranslationResultSuccess() throws Exception {
        String translatedText = "도와주세요!";

        List<ResolveInfo> mockReceivers =
                Collections.singletonList(createResolveInfo(TEST_PKG, true));
        doReturn(mockReceivers)
                .when(mMockPackageManager)
                .queryBroadcastReceivers(any(Intent.class), anyInt());

        ArgumentCaptor<BroadcastReceiver> receiverCaptor =
                ArgumentCaptor.forClass(BroadcastReceiver.class);
        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        verify(mContext)
                .registerReceiver(
                        receiverCaptor.capture(), any(IntentFilter.class), any(), any(), anyInt());
        BroadcastReceiver receiver = receiverCaptor.getValue();

        Intent resultIntent =
                new Intent(CellBroadcastTranslateManager.ACTION_CB_TRANSLATION_RESULT);
        long messageId = getRequestId();
        resultIntent.putExtra(CellBroadcastTranslateManager.EXTRA_MESSAGE_ID, messageId);
        resultIntent.putExtra(CellBroadcastTranslateManager.EXTRA_TRANSLATED_TEXT, translatedText);
        resultIntent.putExtra(CellBroadcastTranslateManager.EXTRA_TRANSLATION_SUCCESS, true);

        PendingIntent mockToken =
                PendingIntent.getBroadcast(mContext, 0, new Intent(), PendingIntent.FLAG_IMMUTABLE);
        resultIntent.putExtra(
                CellBroadcastTranslateManager.EXTRA_TRANSLATION_AUTH_TOKEN, mockToken);

        ApplicationInfo info = new ApplicationInfo();
        info.flags = ApplicationInfo.FLAG_SYSTEM;
        doReturn(info).when(mMockPackageManager).getApplicationInfo(anyString(), anyInt());

        receiver.onReceive(mContext, resultIntent);

        verify(mMockCallback).onTranslationCompleted(eq(translatedText),
                eq(CellBroadcastMetrics.ERRTYPE_TRANSLATION_NONE));
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testOnReceiveTranslationResultNoTokenFailure() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT <= Build.VERSION_CODES.BAKLAVA);

        ResolveInfo ri = createResolveInfo(TEST_PKG, true);
        doReturn(Collections.singletonList(ri))
                .when(mMockPackageManager)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));

        doReturn(PackageManager.PERMISSION_GRANTED)
                .when(mMockPackageManager)
                .checkPermission(anyString(), anyString());

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        ArgumentCaptor<BroadcastReceiver> receiverCaptor =
                ArgumentCaptor.forClass(BroadcastReceiver.class);
        verify(mContext).registerReceiver(receiverCaptor.capture(), any(), any(), any(), anyInt());

        Intent resultIntent =
                new Intent(CellBroadcastTranslateManager.ACTION_CB_TRANSLATION_RESULT);
        resultIntent.putExtra(CellBroadcastTranslateManager.EXTRA_MESSAGE_ID, getRequestId());

        receiverCaptor.getValue().onReceive(mContext, resultIntent);

        verify(mMockCallback, never()).onTranslationCompleted(any(), anyInt());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testOnReceiveTranslationResultNonSystemAppFailure() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT <= Build.VERSION_CODES.BAKLAVA);

        ResolveInfo ri = createResolveInfo(TEST_PKG, true);
        doReturn(Collections.singletonList(ri))
                .when(mMockPackageManager)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));
        doReturn(PackageManager.PERMISSION_GRANTED)
                .when(mMockPackageManager)
                .checkPermission(anyString(), anyString());

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        ArgumentCaptor<BroadcastReceiver> receiverCaptor =
                ArgumentCaptor.forClass(BroadcastReceiver.class);
        verify(mContext).registerReceiver(receiverCaptor.capture(), any(), any(), any(), anyInt());

        Intent resultIntent =
                new Intent(CellBroadcastTranslateManager.ACTION_CB_TRANSLATION_RESULT);
        resultIntent.putExtra(CellBroadcastTranslateManager.EXTRA_MESSAGE_ID, getRequestId());
        PendingIntent mockToken =
                PendingIntent.getBroadcast(mContext, 0, new Intent(), PendingIntent.FLAG_IMMUTABLE);
        resultIntent.putExtra(
                CellBroadcastTranslateManager.EXTRA_TRANSLATION_AUTH_TOKEN, mockToken);

        ApplicationInfo info = new ApplicationInfo();
        info.flags = 0; // NOT FLAG_SYSTEM
        doReturn(info).when(mMockPackageManager).getApplicationInfo(anyString(), anyInt());

        receiverCaptor.getValue().onReceive(mContext, resultIntent);

        verify(mMockCallback, never()).onTranslationCompleted(any(), anyInt());
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationAndroidCWithPermissionEnforced() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.BAKLAVA);

        ResolveInfo ri = createResolveInfo(TEST_PKG, true);
        doReturn(Collections.singletonList(ri))
                .when(mMockPackageManager)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));

        doReturn(PackageManager.PERMISSION_GRANTED)
                .when(mMockPackageManager)
                .checkPermission(eq(PERMISSION_ACCESS_CELL_BROADCAST), eq(TEST_PKG));

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        verify(mContext)
                .registerReceiver(
                        any(BroadcastReceiver.class),
                        any(IntentFilter.class),
                        eq(PERMISSION_ACCESS_CELL_BROADCAST),
                        isNull(),
                        eq(Context.RECEIVER_EXPORTED));
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationAndroidCWithoutPermissionPreloadFallback()
            throws Exception {
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.BAKLAVA);

        ResolveInfo ri = createResolveInfo(TEST_PKG, true);
        doReturn(Collections.singletonList(ri))
                .when(mMockPackageManager)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));

        doReturn(PackageManager.PERMISSION_DENIED)
                .when(mMockPackageManager)
                .checkPermission(eq(PERMISSION_ACCESS_CELL_BROADCAST), eq(TEST_PKG));

        int preloadCheckFlags = PackageManager.GET_PERMISSIONS | PackageManager.MATCH_FACTORY_ONLY;
        PackageInfo pi = new PackageInfo();
        pi.packageName = TEST_PKG;
        pi.requestedPermissions = new String[] {"some.other.permission"};
        doReturn(pi).when(mMockPackageManager).getPackageInfo(eq(TEST_PKG), eq(preloadCheckFlags));

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        verify(mContext)
                .registerReceiver(
                        any(BroadcastReceiver.class),
                        any(IntentFilter.class),
                        isNull(),
                        isNull(),
                        eq(Context.RECEIVER_EXPORTED));
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationPermissionCheckException() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.BAKLAVA);

        List<ResolveInfo> receivers = new ArrayList<>();
        receivers.add(createResolveInfo("crash.pkg", true));
        receivers.add(createResolveInfo(TEST_PKG, true));

        doReturn(receivers)
                .when(mMockPackageManager)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));

        doThrow(new RuntimeException("PM Crash"))
                .when(mMockPackageManager)
                .checkPermission(eq(PERMISSION_ACCESS_CELL_BROADCAST), eq("crash.pkg"));

        doReturn(PackageManager.PERMISSION_DENIED)
                .when(mMockPackageManager)
                .checkPermission(eq(PERMISSION_ACCESS_CELL_BROADCAST), eq(TEST_PKG));

        int preloadCheckFlags = PackageManager.GET_PERMISSIONS | PackageManager.MATCH_FACTORY_ONLY;
        PackageInfo pi = new PackageInfo();
        pi.packageName = TEST_PKG;
        pi.requestedPermissions = new String[] {"android.permission.OTHER"};
        doReturn(pi).when(mMockPackageManager).getPackageInfo(eq(TEST_PKG), eq(preloadCheckFlags));

        doAnswer(
                        invocation -> {
                            return Collections.singletonList(createResolveInfo(TEST_PKG, true));
                        })
                .when(mMockPackageManager)
                .queryBroadcastReceivers(any(Intent.class), eq(PackageManager.MATCH_SYSTEM_ONLY));

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        verify(mContext)
                .registerReceiver(
                        any(BroadcastReceiver.class),
                        any(IntentFilter.class),
                        isNull(),
                        isNull(),
                        eq(Context.RECEIVER_EXPORTED));
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationAddsForegroundFlag() {
        ResolveInfo ri = createResolveInfo(TEST_PKG, true);
        doReturn(Collections.singletonList(ri))
                .when(mMockPackageManager)
                .queryBroadcastReceivers(any(Intent.class), anyInt());

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        ArgumentCaptor<Intent> intentCaptor = ArgumentCaptor.forClass(Intent.class);
        verify(mContext).sendBroadcast(intentCaptor.capture());

        assertTrue(
                "Intent should have FLAG_RECEIVER_FOREGROUND",
                (intentCaptor.getValue().getFlags() & Intent.FLAG_RECEIVER_FOREGROUND) != 0);
    }

    @Test
    @RequiresFlagsEnabled(Flags.FLAG_ENABLE_CELLBROADCAST_LANGUAGE_TRANSLATION)
    public void testStartIntentTranslationTargetNotFoundFailure() {
        doReturn(new ArrayList<>())
                .when(mMockPackageManager)
                .queryBroadcastReceivers(any(Intent.class), anyInt());

        mTranslateManager.startIntentTranslation(mContext, TEST_TEXT, TARGET_LANG_KO);

        verify(mMockCallback).onTranslationCompleted(eq(null),
                eq(CellBroadcastMetrics.ERRTYPE_TRANSLATION_PACKAGE_NOT_FOUND));
        verify(mContext, never()).registerReceiver(any(), any(), any(), any(), anyInt());
    }

    private long getRequestId() throws Exception {
        Field idField = CellBroadcastTranslateManager.class.getDeclaredField("mCurrentRequestId");
        idField.setAccessible(true);
        AtomicReference<Long> idRef = (AtomicReference<Long>) idField.get(mTranslateManager);
        return idRef.get();
    }
}
