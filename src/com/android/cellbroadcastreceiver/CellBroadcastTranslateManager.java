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
package com.android.cellbroadcastreceiver;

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
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.view.autofill.AutofillId;
import android.view.textclassifier.TextClassificationManager;
import android.view.textclassifier.TextClassifier;
import android.view.textclassifier.TextLanguage;
import android.view.translation.TranslationCapability;
import android.view.translation.TranslationContext;
import android.view.translation.TranslationManager;
import android.view.translation.TranslationRequest;
import android.view.translation.TranslationRequestValue;
import android.view.translation.TranslationResponseValue;
import android.view.translation.TranslationSpec;
import android.view.translation.Translator;
import android.view.translation.ViewTranslationRequest;
import android.view.translation.ViewTranslationResponse;

import androidx.annotation.RequiresApi;

import com.android.cellbroadcastservice.CellBroadcastMetrics;
import com.android.internal.annotations.VisibleForTesting;
import com.android.modules.utils.build.SdkLevel;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public class CellBroadcastTranslateManager {

    private static final String TAG = "CellBroadcastTranslateManager";
    private static final long INTENT_TRANSLATION_TIMEOUT_MS = 10000;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private Runnable mTimeoutRunnable;
    private static final String PERMISSION_ACCESS_CELL_BROADCAST =
            "android.permission.ACCESS_CELL_BROADCAST";

    /** Intent action for requesting translation from the system translation service. */
    @VisibleForTesting
    public static final String ACTION_CB_TRANSLATION_REQUEST =
            "android.telephony.action.CB_TRANSLATION_REQUEST";

    /** Intent action for receiving translation result from the system translation service. */
    public static final String ACTION_CB_TRANSLATION_RESULT =
            "android.telephony.action.CB_TRANSLATION_RESULT";

    /** Extra for the source text to be translated. */
    @VisibleForTesting
    public static final String EXTRA_SOURCE_TEXT = "android.telephony.extra.SOURCE_TEXT";

    /** Extra for the target language code. */
    @VisibleForTesting
    public static final String EXTRA_TARGET_LANGUAGE = "android.telephony.extra.TARGET_LANGUAGE";

    /** Extra for the translated text result. */
    public static final String EXTRA_TRANSLATED_TEXT = "android.telephony.extra.TRANSLATED_TEXT";

    /** Extra indicating if the translation operation was successful. */
    public static final String EXTRA_TRANSLATION_SUCCESS =
            "android.telephony.extra.TRANSLATION_SUCCESS";

    /** Extra for the unique message ID to track requests and responses. */
    @VisibleForTesting
    public static final String EXTRA_MESSAGE_ID = "android.telephony.extra.MESSAGE_ID";

    /** Extra for the authentication token used to verify the translation request. */
    @VisibleForTesting
    public static final String EXTRA_TRANSLATION_AUTH_TOKEN = "translation_auth_token";

    private final TranslationManagerWrapper mTranslationManagerWrapper;
    private final TextClassifierWrapper mTextClassifierWrapper;
    private Translator mTranslator;
    private final Executor mMainExecutor;
    private final Executor mExecutor;
    private final TranslateManagerCallback mCallback;
    //  language detection confidence threshold.
    private static final float MIN_LANGUAGE_DETECTION_CONFIDENCE_THRESHOLD = 0.85f;
    private final AtomicBoolean mIsCapabilityCheckInProgress = new AtomicBoolean(false);
    private final AtomicBoolean mIsResolvingTargetLanguage = new AtomicBoolean(false);
    // Timeout duration for translation checks (to prevent UI hanging)
    private static final long TRANSLATION_CHECK_TIMEOUT_MS = 400;
    private final AtomicReference<Long> mCurrentRequestId = new AtomicReference<>(-1L);
    private BroadcastReceiver mResultReceiver;

    /**
     * A callback interface for {@link CellBroadcastTranslateManager} to communicate results back to
     * the UI thread, such as within an Activity or Dialog.
     */
    public interface TranslateManagerCallback {

        /**
         * Called when language detection is complete.
         *
         * @param detectedLocales List of detected source languages.
         */
        void onLanguageDetectionCompleted(List<ULocale> detectedLocales);

        /**
         * Called when the on-device translator creation process is complete. This is invoked on the
         * main thread.
         *
         * @param success {@code true} if the translator was created successfully and is ready to
         *     use; {@code false} otherwise (e.g., if language packs are missing).
         */
        void onTranslatorCreated(boolean success);

        /**
         * Called when the translation process is complete. This is invoked on the main thread.
         *
         * @param translatedText The translated text if the operation was successful; {@code null}
         *     otherwise.
         * @param errorType The error type from {@link CellBroadcastMetrics}.
         */
        void onTranslationCompleted(CharSequence translatedText, int errorType);
    }

    /**
     * An interface that wraps the static {@link TranslationManager} to facilitate testing. This
     * allows for injecting a mock implementation during unit tests to simulate the behavior of the
     * actual TranslationManager service.
     */
    public interface TranslationManagerWrapper {

        /**
         * Checks if the underlying {@link TranslationManager} service is available on the device.
         *
         * @return {@code true} if the service is available, {@code false} otherwise.
         */
        boolean isAvailable();

        /**
         * A wrapper method for {@link
         * TranslationManager#createOnDeviceTranslator(TranslationContext, Executor, Consumer)}.
         * Asynchronously creates an on-device translator.
         *
         * @param translationContext The context defining the translation session, including source
         *     and target specs.
         * @param executor The executor on which to dispatch callback events.
         * @param callback A consumer that will receive the created {@link Translator} or {@code
         *     null} if creation fails.
         */
        void createOnDeviceTranslator(
                TranslationContext translationContext,
                Executor executor,
                Consumer<Translator> callback);

        /**
         * A wrapper method for {@link
         * TranslationManager#getOnDeviceTranslationSettingsActivityIntent()}. Returns a {@link
         * PendingIntent} to launch the system's translation settings screen.
         *
         * @return A {@link PendingIntent} for the settings activity, or {@code null} if
         *     unavailable.
         */
        PendingIntent getOnDeviceTranslationSettingsActivityIntent();

        /**
         * A wrapper method for {@link TranslationManager#getOnDeviceTranslationCapabilities(int,
         * int)}. Returns a set of {@link TranslationCapability} describing the supported
         * translation capabilities.
         *
         * @param sourceFormat The data format for the source data.
         * @param targetFormat The data format for the target data.
         * @return A set of supported capabilities.
         */
        @RequiresApi(Build.VERSION_CODES.S)
        Set<TranslationCapability> getOnDeviceTranslationCapabilities(
                int sourceFormat, int targetFormat);
    }

    // Default implementation using real TranslationManager
    @VisibleForTesting
    public static class DefaultTranslationManagerWrapper implements TranslationManagerWrapper {

        private final TranslationManager mManager;

        DefaultTranslationManagerWrapper(Context context) {
            mManager = context.getSystemService(TranslationManager.class);
        }

        @Override
        public boolean isAvailable() {
            return mManager != null;
        }

        @Override
        public void createOnDeviceTranslator(
                TranslationContext translationContext,
                Executor executor,
                Consumer<Translator> callback) {
            if (mManager != null) {
                mManager.createOnDeviceTranslator(translationContext, executor, callback);
            } else {
                Log.e(TAG, "DefaultTranslationManagerWrapper: TranslationManager is null");
                if (callback != null) {
                    executor.execute(() -> callback.accept(null));
                }
            }
        }

        @Override
        public PendingIntent getOnDeviceTranslationSettingsActivityIntent() {
            return (mManager != null)
                    ? mManager.getOnDeviceTranslationSettingsActivityIntent()
                    : null;
        }

        @Override
        @RequiresApi(Build.VERSION_CODES.S)
        public Set<TranslationCapability> getOnDeviceTranslationCapabilities(
                int sourceFormat, int targetFormat) {
            if (mManager != null && SdkLevel.isAtLeastS()) {
                return mManager.getOnDeviceTranslationCapabilities(sourceFormat, targetFormat);
            }
            return Collections.emptySet();
        }
    }

    /**
     * An interface that wraps the {@link TextClassifier} to facilitate testing.
     *
     * <p>This allows for injecting a mock implementation during unit tests to simulate the behavior
     * of the actual {@code TextClassifier}, which is a final class and cannot be directly mocked.
     */
    @VisibleForTesting
    public interface TextClassifierWrapper {

        /**
         * Detects the languages of the given text.
         *
         * @param text The input string to detect the language from.
         * @return A {@link List} containing the detected {@link ULocale}s.
         */
        List<ULocale> detectLanguage(String text);
    }

    @VisibleForTesting
    public static class DefaultTextClassifierWrapper implements TextClassifierWrapper {

        private final TextClassifier mTextClassifier;

        DefaultTextClassifierWrapper(Context context) {
            TextClassificationManager tcm =
                    context.getSystemService(TextClassificationManager.class);
            mTextClassifier = (tcm != null) ? tcm.getTextClassifier() : null;
        }

        @VisibleForTesting
        public DefaultTextClassifierWrapper(TextClassifier textClassifier) {
            mTextClassifier = textClassifier;
        }

        @Override
        public List<ULocale> detectLanguage(String text) {
            if (mTextClassifier == null) {
                Log.e(TAG, "TextClassifier is not available.");
                return new java.util.ArrayList<>();
            }
            try {
                TextLanguage.Request request = new TextLanguage.Request.Builder(text).build();
                TextLanguage result = mTextClassifier.detectLanguage(request);

                if (result != null) {
                    List<ULocale> locales = new java.util.ArrayList<>();
                    int count = result.getLocaleHypothesisCount();
                    if (count > 0) {
                            ULocale top1 = null;
                            float score1 = 0f;
                            ULocale top2 = null;
                            float score2 = 0f;

                            for (int i = 0; i < count; i++) {
                                ULocale locale = result.getLocale(i);
                                if (locale == null) continue;
                                float score = result.getConfidenceScore(locale);
                                if (score > score1) {
                                    top2 = top1;
                                    score2 = score1;
                                    top1 = locale;
                                    score1 = score;
                                } else if (score > score2) {
                                    top2 = locale;
                                    score2 = score;
                                }
                            }

                            if (top1 != null
                                    && score1 >= MIN_LANGUAGE_DETECTION_CONFIDENCE_THRESHOLD) {
                                locales.add(top1);
                                Log.d(TAG, "detectLanguage: single language top1 score=" + score1);
                                return locales;
                            } else if (top1 != null && top2 != null) {
                                locales.add(top1);
                                locales.add(top2);
                                Log.d(TAG, "detectLanguage: multi-language detected -> top1="
                                        + top1 + ", top2=" + top2);
                                return locales;
                            }
                            Log.d(TAG, "Raw ML detect scores -> top1: " + top1 + "=" + score1
                                    + " | top2: " + top2 + "=" + score2);
                    }
                    return locales;
                }
            } catch (Exception e) {
                Log.e(TAG, "Exception during language detection.", e);
            }
            return new java.util.ArrayList<>();
        }
    }

    /**
     * Constructs a new CellBroadcastTranslateManager.
     *
     * @param context The application or activity context.
     * @param mainExecutor The main thread executor for posting results back to the UI thread.
     * @param callback The callback to report results to. This is typically the calling Activity or
     *     Dialog that implements {@link TranslateManagerCallback}.
     */
    public CellBroadcastTranslateManager(
            Context context, Executor mainExecutor, TranslateManagerCallback callback) {
        this(
                mainExecutor,
                callback,
                new DefaultTranslationManagerWrapper(context),
                new DefaultTextClassifierWrapper(context),
                Executors.newSingleThreadExecutor());
    }

    // Constructor for testing
    public CellBroadcastTranslateManager(
            Executor mainExecutor,
            TranslateManagerCallback callback,
            TranslationManagerWrapper wrapper,
            TextClassifierWrapper textClassifierWrapper,
            Executor backgroundExecutor) {
        mCallback = callback;
        mMainExecutor = mainExecutor;
        mTranslationManagerWrapper = wrapper;
        mTextClassifierWrapper = textClassifierWrapper;
        mExecutor = backgroundExecutor;
        if (!mTranslationManagerWrapper.isAvailable()) {
            Log.e(TAG, "CellBroadcastTranslateManager: TranslationManagerWrapper is not available");
        }
    }

    /**
     * Checks if the system's {@link TranslationManager} service is available on the device. The
     * translation feature should be hidden if this returns {@code false}.
     *
     * @return {@code true} if the TranslationManager service is available, {@code false} otherwise.
     */
    public boolean isTranslationManagerAvailable() {
        return mTranslationManagerWrapper != null && mTranslationManagerWrapper.isAvailable();
    }

    /**
     * Asynchronously detects the language of the given text. The result is delivered via the
     * onLanguageDetectionCompleted callback.
     *
     * @param text The text for language detection.
     */
    public void detectLanguage(String text) {
        mExecutor.execute(
                () -> {
                    try {
                        List<ULocale> detectionResult =
                                mTextClassifierWrapper.detectLanguage(text);

                        if (!detectionResult.isEmpty()) {
                            Log.d(
                                    TAG,
                                    "Languages detected: " + detectionResult.size());
                        } else {
                            Log.w(TAG, "Language detection failed.");
                        }
                        mMainExecutor.execute(
                                () -> mCallback.onLanguageDetectionCompleted(detectionResult));

                    } catch (Exception e) {
                        Log.e(TAG, "Exception during detectLanguage execution", e);
                        mMainExecutor.execute(
                                () -> mCallback.onLanguageDetectionCompleted(
                                        Collections.emptyList()));
                    }
                });
    }

    /**
     * Asynchronously initializes an on-device {@link Translator} for the given language pair. The
     * result of this operation is delivered via the {@link
     * TranslateManagerCallback#onTranslatorCreated(boolean)} callback.
     *
     * @param sourceLocale The source language to translate from.
     * @param targetLocale The target language to translate to.
     */
    public void initializeTranslator(ULocale sourceLocale, ULocale targetLocale) {
        Log.d(
                TAG,
                "initializeTranslator: sourceLocale="
                        + sourceLocale
                        + " , targetLocale="
                        + targetLocale);
        if (!isTranslationManagerAvailable()) {
            Log.e(TAG, "initializeTranslator: TranslationManager not available");
            mMainExecutor.execute(() -> mCallback.onTranslatorCreated(false));
            return;
        }

        mExecutor.execute(
                () -> {
                    try {
                        final TranslationSpec sourceSpec =
                                new TranslationSpec(sourceLocale, TranslationSpec.DATA_FORMAT_TEXT);
                        final TranslationSpec targetSpec =
                                new TranslationSpec(targetLocale, TranslationSpec.DATA_FORMAT_TEXT);
                        final TranslationContext translationContext =
                                new TranslationContext.Builder(sourceSpec, targetSpec).build();

                        mTranslationManagerWrapper.createOnDeviceTranslator(
                                translationContext,
                                mMainExecutor,
                                translator -> {
                                    mTranslator = translator;
                                    boolean success = translator != null;
                                    if (!success) {
                                        Log.e(
                                                TAG,
                                                "initializeTranslator: createOnDeviceTranslator"
                                                        + " returned null");
                                    }
                                    mCallback.onTranslatorCreated(success);
                                });
                    } catch (Exception e) {
                        Log.e(TAG, "Exception during initializeTranslator", e);
                        mMainExecutor.execute(() -> mCallback.onTranslatorCreated(false));
                    }
                });
    }

    /**
     * Checks if the {@link Translator} has been successfully initialized and is ready for use.
     *
     * @return {@code true} if the translator is ready, {@code false} otherwise.
     */
    @VisibleForTesting
    public boolean isTranslatorReady() {
        return mTranslator != null;
    }

    /**
     * Asynchronously starts the translation process for the given text. This should only be called
     * after {@link #isTranslatorReady()} returns {@code true}. The result is delivered via the
     * {@link TranslateManagerCallback#onTranslationCompleted(CharSequence, boolean)} callback.
     *
     * @param textToTranslate The original text to be translated.
     * @param autofillId The {@link AutofillId} of the view containing the text, required for the
     *     translation request.
     */
    public void startOnDeviceTranslation(String textToTranslate, AutofillId autofillId) {
        Log.d(TAG, "startOnDeviceTranslation: textToTranslate:" + textToTranslate);
        if (!isTranslatorReady()) {
            Log.e(TAG, "startOnDeviceTranslation: Translator not ready.");
            mMainExecutor.execute(() -> mCallback.onTranslationCompleted(null,
                    CellBroadcastMetrics.ERRTYPE_TRANSLATION_UNKNOWN));
            return;
        }

        if (autofillId == null) {
            Log.e(TAG, "startOnDeviceTranslation: AutofillId is null, cannot start translation.");
            mMainExecutor.execute(() -> mCallback.onTranslationCompleted(null,
                    CellBroadcastMetrics.ERRTYPE_TRANSLATION_UNKNOWN));
            return;
        }

        mExecutor.execute(
                () -> {
                    try {
                        ViewTranslationRequest viewRequest =
                                new ViewTranslationRequest.Builder(autofillId)
                                        .setValue(
                                                ViewTranslationRequest.ID_TEXT,
                                                TranslationRequestValue.forText(textToTranslate))
                                        .build();
                        TranslationRequest request =
                                new TranslationRequest.Builder()
                                        .setViewTranslationRequests(
                                                Collections.singletonList(viewRequest))
                                        .build();

                        mTranslator.translate(
                                request,
                                null,
                                mMainExecutor,
                                response -> {
                                    try {
                                        if (response == null) {
                                            Log.e(TAG, "Translation failed: Response is null.");
                                            mCallback.onTranslationCompleted(
                                                    null,
                                                    CellBroadcastMetrics
                                                            .ERRTYPE_TRANSLATION_UNKNOWN);
                                            return;
                                        }
                                        final SparseArray<ViewTranslationResponse> viewResponses =
                                                response.getViewTranslationResponses();
                                        if (viewResponses != null && viewResponses.size() > 0) {
                                            final ViewTranslationResponse viewResponse =
                                                    viewResponses.valueAt(0);
                                            if (viewResponse != null) {
                                                final TranslationResponseValue result =
                                                        viewResponse.getValue(
                                                                ViewTranslationRequest.ID_TEXT);
                                                if (result != null
                                                        && result.getStatusCode()
                                                                == TranslationResponseValue
                                                                        .STATUS_SUCCESS) {
                                                    Log.d(
                                                            TAG,
                                                            "Translation successful. "
                                                                    + result.getText());
                                                    mCallback.onTranslationCompleted(
                                                            result.getText(),
                                                            CellBroadcastMetrics
                                                                    .ERRTYPE_TRANSLATION_NONE);
                                                } else {
                                                    int statusCode =
                                                            (result != null)
                                                                    ? result.getStatusCode()
                                                                    : -1;
                                                    Log.e(
                                                            TAG,
                                                            "Translation failed. Status: "
                                                                    + statusCode);
                                                    mCallback.onTranslationCompleted(
                                                            null,
                                                            CellBroadcastMetrics
                                                                    .ERRTYPE_TRANSLATION_UNKNOWN);
                                                }
                                            } else {
                                                Log.e(
                                                        TAG,
                                                        "Translation failed:"
                                                            + " ViewTranslationResponse is null.");
                                                mCallback.onTranslationCompleted(
                                                        null,
                                                        CellBroadcastMetrics
                                                                .ERRTYPE_TRANSLATION_UNKNOWN);
                                            }
                                        } else {
                                            Log.e(TAG, "Translation failed: No response values.");
                                            mCallback.onTranslationCompleted(
                                                    null,
                                                    CellBroadcastMetrics
                                                            .ERRTYPE_TRANSLATION_UNKNOWN);
                                        }
                                    } catch (Exception e) {
                                        Log.e(TAG, "Exception in translation response consumer", e);
                                        mCallback.onTranslationCompleted(
                                                null,
                                                CellBroadcastMetrics
                                                        .ERRTYPE_TRANSLATION_UNKNOWN);
                                    }
                                });
                    } catch (Exception e) {
                        Log.e(TAG, "Exception during startOnDeviceTranslation", e);
                        mMainExecutor.execute(() -> mCallback.onTranslationCompleted(null,
                                CellBroadcastMetrics.ERRTYPE_TRANSLATION_UNKNOWN));
                    }
                });
    }

    private void destroyTranslator() {
        if (mTranslator != null) {
            Log.d(TAG, "Destroying translator.");
            mTranslator.destroy();
            mTranslator = null;
        }
    }

    /**
     * Returns a {@link PendingIntent} that can be used to launch the system's on-device translation
     * settings screen. This is typically used to guide the user to download missing language packs.
     *
     * @return A {@link PendingIntent} to the settings activity, or {@code null} if the intent is
     *     not available.
     */
    public PendingIntent getSettingsIntent() {
        if (!isTranslationManagerAvailable()) {
            return null;
        }
        try {
            return mTranslationManagerWrapper.getOnDeviceTranslationSettingsActivityIntent();
        } catch (Exception e) {
            Log.e(TAG, "Exception in getSettingsIntent", e);
            return null;
        }
    }

    /**
     * Checks if the system's TranslationManager service is available AND supports on-device
     * translation asynchronously with a timeout.
     *
     * @param callback The callback to receive the result (true if supported) on the main thread.
     */
    public void checkOnDeviceTranslationCapability(Consumer<Boolean> callback) {
        if (!isTranslationManagerAvailable()) {
            mMainExecutor.execute(() -> callback.accept(false));
            return;
        }

        if (mIsCapabilityCheckInProgress.getAndSet(true)) {
            Log.d(TAG, "checkOnDeviceTranslationCapability: Already in progress, ignoring it");
            return;
        }

        AtomicBoolean hasResponded = new AtomicBoolean(false);
        final AtomicReference<Future<?>> futureRef = new AtomicReference<>();

        Runnable timeoutRunnable =
                () -> {
                    if (hasResponded.compareAndSet(false, true)) {
                        Log.w(TAG, "checkOnDeviceTranslationCapability: Timed out.");
                        mIsCapabilityCheckInProgress.set(false); // Release lock
                        callback.accept(false); // Default to unsupported on timeout

                        Future<?> future = futureRef.get();
                        if (future != null) {
                            future.cancel(true);
                        }
                    }
                };

        mMainHandler.postDelayed(timeoutRunnable, TRANSLATION_CHECK_TIMEOUT_MS);

        Runnable task =
                () -> {
                    boolean isSupported = false;
                    try {
                        if (SdkLevel.isAtLeastS()) {
                            try {
                                if (Thread.currentThread().isInterrupted()) {
                                    return;
                                }

                                Set<TranslationCapability> capabilities =
                                        mTranslationManagerWrapper
                                                .getOnDeviceTranslationCapabilities(
                                                        TranslationSpec.DATA_FORMAT_TEXT,
                                                        TranslationSpec.DATA_FORMAT_TEXT);
                                if (capabilities != null && !capabilities.isEmpty()) {
                                    isSupported = true;
                                } else {
                                    Log.w(TAG, "checkOnDeviceTranslationCapability: empty.");
                                }
                            } catch (Exception e) {
                                Log.e(TAG, "Error checking translation capabilities", e);
                            }
                        }
                    } finally {
                        final boolean finalResult = isSupported;
                        mMainExecutor.execute(
                                () -> {
                                    if (hasResponded.compareAndSet(false, true)) {
                                        mMainHandler.removeCallbacks(timeoutRunnable);
                                        mIsCapabilityCheckInProgress.set(false);
                                        callback.accept(finalResult);
                                    }
                                });
                    }
                };

        if (mExecutor instanceof ExecutorService) {
            futureRef.set(((ExecutorService) mExecutor).submit(task));
        } else {
            mExecutor.execute(task);
        }
    }

    /** Checks if the system locale is Traditional Chinese (Taiwan, Hong Kong, or Hant script). */
    private boolean isTraditionalChinese(Locale locale) {
        if (locale == null) {
            return false;
        }
        if ("zh".equalsIgnoreCase(locale.getLanguage())) {
            return "Hant".equalsIgnoreCase(locale.getScript())
                    || "TW".equalsIgnoreCase(locale.getCountry())
                    || "HK".equalsIgnoreCase(locale.getCountry());
        }
        return false;
    }

    /**
     * Resolves the target ULocale for translation based on the system locale asynchronously with a
     * timeout.
     *
     * @param systemLocale The device's system locale.
     * @param callback The callback to receive the resolved target ULocale on the main thread.
     */
    public void resolveTargetLanguage(Locale systemLocale, Consumer<ULocale> callback) {
        if (systemLocale == null) {
            mMainExecutor.execute(() -> callback.accept(ULocale.getDefault()));
            return;
        }

        if (mIsResolvingTargetLanguage.getAndSet(true)) {
            Log.d(TAG, "resolveTargetLanguage: Already in progress, ignoring it.");
            return;
        }

        AtomicBoolean hasResponded = new AtomicBoolean(false);
        ULocale defaultFallback = new ULocale(systemLocale.getLanguage());
        final AtomicReference<Future<?>> futureRef = new AtomicReference<>();

        Runnable timeoutRunnable =
                () -> {
                    if (hasResponded.compareAndSet(false, true)) {
                        Log.w(TAG, "resolveTargetLanguage: Timed out.");
                        mIsResolvingTargetLanguage.set(false);
                        callback.accept(defaultFallback);
                        Future<?> future = futureRef.get();
                        if (future != null) {
                            future.cancel(true);
                        }
                    }
                };

        mMainHandler.postDelayed(timeoutRunnable, TRANSLATION_CHECK_TIMEOUT_MS);

        Runnable task =
                () -> {
                    ULocale targetLocale = defaultFallback;
                    try {
                        if (Thread.currentThread().isInterrupted()) {
                            return;
                        }
                        boolean isTraditional = isTraditionalChinese(systemLocale);
                        if (isTraditional) {
                            if (SdkLevel.isAtLeastS()
                                    && isTranslationManagerAvailable()
                                    && getSettingsIntent() != null) {
                                try {
                                    Set<TranslationCapability> capabilities =
                                            mTranslationManagerWrapper
                                                    .getOnDeviceTranslationCapabilities(
                                                            TranslationSpec.DATA_FORMAT_TEXT,
                                                            TranslationSpec.DATA_FORMAT_TEXT);
                                    if (capabilities != null) {
                                        for (TranslationCapability capability : capabilities) {
                                            if (capability == null) {
                                                continue;
                                            }
                                            TranslationSpec targetSpec = capability.getTargetSpec();
                                            if (targetSpec == null) {
                                                continue;
                                            }
                                            ULocale locale = targetSpec.getLocale();
                                            if (locale != null
                                                    && isTraditionalChinese(locale.toLocale())) {
                                                targetLocale = locale;
                                                break;
                                            }
                                        }
                                    }
                                } catch (Exception e) {
                                    Log.e(
                                            TAG,
                                            "Exception in getOnDeviceTranslationCapabilities",
                                            e);
                                }
                            }
                        }
                    } finally {
                        final ULocale finalTargetLocale = targetLocale;
                        mMainExecutor.execute(
                                () -> {
                                    if (hasResponded.compareAndSet(false, true)) {
                                        mMainHandler.removeCallbacks(timeoutRunnable);
                                        mIsResolvingTargetLanguage.set(false);
                                        callback.accept(finalTargetLocale);
                                    }
                                });
                    }
                };

        if (mExecutor instanceof ExecutorService) {
            futureRef.set(((ExecutorService) mExecutor).submit(task));
        } else {
            mExecutor.execute(task);
        }
    }

    /**
     * Checks if the translation service is available by resolving the intent and verifying security
     * requirements.
     */
    public boolean canHandleTranslationRequest(Context context) {
        Intent intent = new Intent(ACTION_CB_TRANSLATION_REQUEST);
        return getTranslationTargetPackage(context, intent) != null;
    }

    /**
     * Finds a target system package to handle the translation intent and verifies security. Logic
     * optimized for IntentOperation (Service-based) lookup.
     */
    private String getTranslationTargetPackage(Context context, Intent intent) {
        PackageManager pm = context.getPackageManager();
        List<ResolveInfo> receivers =
                pm.queryBroadcastReceivers(intent, PackageManager.MATCH_SYSTEM_ONLY);

        if (receivers == null || receivers.isEmpty()) {
            Log.d(TAG, "getTranslationTargetPackage: No system receivers found.");
            return null;
        }

        if (SdkLevel.isAtLeastC()) {
            boolean foundAppNotRequestingPermission = false;
            for (ResolveInfo ri : receivers) {
                if (ri.activityInfo == null) {
                    continue;
                }

                String pkgName = ri.activityInfo.packageName;
                try {
                    if (pm.checkPermission(PERMISSION_ACCESS_CELL_BROADCAST, pkgName)
                            == PackageManager.PERMISSION_GRANTED) {
                        Log.d(TAG, "Found secure system translator on C+: " + pkgName);
                        return pkgName;
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Error checking permission for " + pkgName, e);
                    continue;
                }

                if (!isPermissionRequestedByPreload(
                        context, pkgName, PERMISSION_ACCESS_CELL_BROADCAST)) {
                    foundAppNotRequestingPermission = true;
                }
            }

            if (foundAppNotRequestingPermission) {
                Log.d(TAG, "Fallback to unique handler check on C+.");
                return getUniqueTargetPackage(receivers, "C+");
            }
            return null;
        }

        return getUniqueTargetPackage(receivers, "pre-C");
    }

    private String getUniqueTargetPackage(List<ResolveInfo> resolvers, String tag) {
        if (resolvers.size() == 1
                && resolvers.get(0) != null
                && resolvers.get(0).activityInfo != null) {
            String pkg = resolvers.get(0).activityInfo.packageName;
            Log.d(TAG, "Found unique target package on " + tag + ": " + pkg);
            return pkg;
        } else if (resolvers.size() > 1) {
            Log.e(TAG, "Ambiguous target on " + tag + ": " + resolvers.size() + " resolvers.");
        }
        return null;
    }

    private boolean isPermissionRequestedByPreload(
            Context context, String packageName, String permissionName) {
        Log.d(
                TAG,
                "isPermissionRequestedByPreload: Checking pkg="
                        + packageName
                        + ", targetPermission="
                        + permissionName);
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo systemPackageInfo =
                    pm.getPackageInfo(
                            packageName,
                            PackageManager.GET_PERMISSIONS | PackageManager.MATCH_FACTORY_ONLY);
            if (systemPackageInfo != null && systemPackageInfo.requestedPermissions != null) {
                for (String requested : systemPackageInfo.requestedPermissions) {
                    if (permissionName.equals(requested)) {
                        Log.d(
                                TAG,
                                "isPermissionRequestedByPreload: Found match! "
                                        + packageName
                                        + " requests "
                                        + permissionName);
                        return true;
                    }
                }
                Log.d(
                        TAG,
                        "isPermissionRequestedByPreload: target permission not found in"
                                + " requested list for "
                                + packageName
                                + ". Requested list size: "
                                + systemPackageInfo.requestedPermissions.length);
            } else {
                Log.d(
                        TAG,
                        "isPermissionRequestedByPreload: requestedPermissions is null for "
                                + packageName);
            }
        } catch (PackageManager.NameNotFoundException e) {
            Log.d(TAG, "Package not found for preload check: " + packageName);
        } catch (Exception e) {
            Log.e(TAG, "Unexpected error during preload check for " + packageName, e);
        }
        Log.d(TAG, "isPermissionRequestedByPreload: Result=false for " + packageName);
        return false;
    }

    /**
     * Asynchronously starts the translation process using Intent Broadcast to the system
     * translation provider.
     *
     * @param textToTranslate The original text to be translated.
     * @param targetLanguage The target language code.
     */
    public void startIntentTranslation(
            Context context, String textToTranslate, String targetLanguage) {
        Log.d(
                TAG,
                "startIntentTranslation: textToTranslate="
                        + textToTranslate
                        + ", targetLanguage="
                        + targetLanguage);
        cancelTimeout();
        long messageId = ThreadLocalRandom.current().nextLong(0, Long.MAX_VALUE);
        mCurrentRequestId.set(messageId);

        Intent intent = new Intent(ACTION_CB_TRANSLATION_REQUEST);
        intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        intent.putExtra(EXTRA_SOURCE_TEXT, textToTranslate);
        intent.putExtra(EXTRA_TARGET_LANGUAGE, targetLanguage);
        intent.putExtra(EXTRA_MESSAGE_ID, messageId);
        PendingIntent token =
                PendingIntent.getBroadcast(context, 0, new Intent(), PendingIntent.FLAG_IMMUTABLE);
        intent.putExtra(EXTRA_TRANSLATION_AUTH_TOKEN, token);
        Log.d(TAG, "Added auth_token to request");
        String targetPkg = getTranslationTargetPackage(context, intent);
        if (targetPkg == null) {
            Log.e(TAG, "Readiness/Security check failed. Target not verified.");
            mMainExecutor.execute(
                    () ->
                            mCallback.onTranslationCompleted(
                                    null,
                                    CellBroadcastMetrics.ERRTYPE_TRANSLATION_PACKAGE_NOT_FOUND));
            return;
        }
        intent.setPackage(targetPkg);

        unregisterResultReceiver(context);
        mResultReceiver =
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent resultIntent) {
                        if (ACTION_CB_TRANSLATION_RESULT.equals(resultIntent.getAction())) {
                            boolean isAuthTokenCheckRequired = !SdkLevel.isAtLeastC();

                            if (SdkLevel.isAtLeastC()) {
                                try {
                                    int permissionCheck =
                                            context.getPackageManager()
                                                    .checkPermission(
                                                            PERMISSION_ACCESS_CELL_BROADCAST,
                                                            targetPkg);

                                    if (permissionCheck != PackageManager.PERMISSION_GRANTED) {
                                        isAuthTokenCheckRequired = true;
                                        Log.d(
                                                TAG,
                                                "C+ but permission not granted. Manual security"
                                                    + " check required.");
                                    }
                                } catch (Exception e) {
                                    Log.e(TAG, "Error during receiver permission check", e);
                                    isAuthTokenCheckRequired = true;
                                }
                            }
                            if (isAuthTokenCheckRequired) {
                                Log.d(TAG, "isAuthTokenCheckRequired");
                                PendingIntent token =
                                        SdkLevel.isAtLeastT()
                                                ? resultIntent.getParcelableExtra(
                                                        EXTRA_TRANSLATION_AUTH_TOKEN,
                                                        PendingIntent.class)
                                                : (PendingIntent)
                                                        resultIntent.getParcelableExtra(
                                                                EXTRA_TRANSLATION_AUTH_TOKEN);
                                if (token == null) {
                                    Log.e(TAG, "Security Check Failed: No auth_token found.");
                                    return;
                                }

                                String senderPkg = token.getCreatorPackage();
                                if (senderPkg == null) {
                                    Log.e(
                                            TAG,
                                            "Security Check Failed: Could not determine sender"
                                                    + " package.");
                                    return;
                                }
                                try {
                                    PackageManager pm = context.getPackageManager();
                                    ApplicationInfo info = pm.getApplicationInfo(senderPkg, 0);
                                    if ((info.flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
                                        Log.e(
                                                TAG,
                                                "Security Check Failed: Sender ("
                                                        + senderPkg
                                                        + ") is not a system app.");
                                        return;
                                    }
                                } catch (Exception e) {
                                    Log.e(TAG, "Error verifying legacy sender identity", e);
                                    return;
                                }
                            }

                            long receivedId = resultIntent.getLongExtra(EXTRA_MESSAGE_ID, -1L);
                            long expectedId = mCurrentRequestId.get();

                            if (receivedId == expectedId) {
                                cancelTimeout();
                                String translatedText =
                                        resultIntent.getStringExtra(EXTRA_TRANSLATED_TEXT);
                                boolean isSuccess =
                                        resultIntent.getBooleanExtra(
                                                EXTRA_TRANSLATION_SUCCESS, false);

                                int errorType;
                                if (isSuccess) {
                                    if (TextUtils.isEmpty(translatedText)) {
                                        errorType =
                                                CellBroadcastMetrics
                                                        .ERRTYPE_TRANSLATION_PARSING_FAILED;
                                    } else {
                                        errorType = CellBroadcastMetrics.ERRTYPE_TRANSLATION_NONE;
                                    }
                                } else {
                                    errorType = CellBroadcastMetrics.ERRTYPE_TRANSLATION_UNKNOWN;
                                }

                                Log.d(
                                        TAG,
                                        "Received translation result for ID: "
                                                + receivedId
                                                + ", errorType="
                                                + errorType);
                                mCallback.onTranslationCompleted(translatedText, errorType);
                                unregisterResultReceiver(context);
                            } else {
                                Log.w(TAG, "Received translation result with mismatching ID.");
                            }
                        }
                    }
                };

        mTimeoutRunnable =
                () -> {
                    if (mResultReceiver != null) {
                        Log.w(
                                TAG,
                                "Translation request timed out for ID: " + mCurrentRequestId.get());
                        mCallback.onTranslationCompleted(
                                null,
                                CellBroadcastMetrics.ERRTYPE_TRANSLATION_NETWORK_EXCEPTION);
                        unregisterResultReceiver(context);
                    }
                };
        mMainHandler.postDelayed(mTimeoutRunnable, INTENT_TRANSLATION_TIMEOUT_MS);

        IntentFilter filter = new IntentFilter(ACTION_CB_TRANSLATION_RESULT);
        Context appContext = context.getApplicationContext();

        String receiverPermission = null;
        if (SdkLevel.isAtLeastC()) {
            try {
                int permissionCheck =
                        context.getPackageManager()
                                .checkPermission(PERMISSION_ACCESS_CELL_BROADCAST, targetPkg);

                if (permissionCheck == PackageManager.PERMISSION_GRANTED) {
                    receiverPermission = PERMISSION_ACCESS_CELL_BROADCAST;
                    Log.d(TAG, "Security: Registered receiver with permission enforced.");
                }
            } catch (Exception e) {
                Log.e(TAG, "Error during receiver permission check", e);
            }
        }
        appContext.registerReceiver(
                mResultReceiver, filter, receiverPermission, null, Context.RECEIVER_EXPORTED);

        Log.d(TAG, "Broadcasting translation request with ID: " + messageId + " to " + targetPkg);
        appContext.sendBroadcast(intent);
    }

    private void cancelTimeout() {
        if (mTimeoutRunnable != null) {
            mMainHandler.removeCallbacks(mTimeoutRunnable);
            mTimeoutRunnable = null;
        }
    }

    private void unregisterResultReceiver(Context context) {
        synchronized (this) {
            cancelTimeout();
            if (mResultReceiver != null) {
                try {
                    Log.d(TAG, "Unregistering result receiver");
                    context.getApplicationContext().unregisterReceiver(mResultReceiver);
                } catch (IllegalArgumentException e) {
                    Log.w(TAG, "Receiver was already unregistered or never registered.");
                } catch (Exception e) {
                    Log.w(TAG, "Error unregistering result receiver", e);
                }
                mResultReceiver = null;
            }
        }
    }

    /** Cleans up resources. */
    public void destroy(Context context) {
        destroyTranslator();
        unregisterResultReceiver(context);
    }
}
