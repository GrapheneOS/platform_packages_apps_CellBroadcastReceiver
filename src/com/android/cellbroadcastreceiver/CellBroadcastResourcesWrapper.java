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

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.content.res.XmlResourceParser;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;

import com.android.internal.annotations.VisibleForTesting;

import java.io.InputStream;
import java.util.List;
import java.util.Locale;

/**
 * A wrapper for {@link Resources} that intercepts resource calls to provide
 * dynamic overrides.
 */
public class CellBroadcastResourcesWrapper extends Resources {
    private static final String TAG = "CBResourcesWrapper";
    private static final boolean VDBG = Log.isLoggable(TAG, Log.VERBOSE);
    private final Context mContext;
    private final Resources mBaseResources;
    private final DynamicConfigCache mCache;
    private final int mBaseApexCookie;
    private Resources mDefaultResources;
    private Configuration mLastDefaultConfig;
    private String mCachedRawMccMnc = "";
    private String mCachedResolvedMccMnc = "";
    private String mCachedRawMcc = "";
    private String mCachedResolvedMcc = "";

    public CellBroadcastResourcesWrapper(Context context, Resources base) {
        super(getAssetsSafe(base), getDisplayMetricsSafe(base), getConfigurationSafe(base));
        Context appContext = null;
        try {
            appContext = context.getApplicationContext();
        } catch (Exception e) {
            if (VDBG) {
                Log.d(TAG, "Failed to get application context, using base context", e);
            }
        }
        mContext = appContext != null ? appContext : context;
        mBaseResources = base;
        mCache = DynamicConfigCache.getInstance();
        mBaseApexCookie = findBaseApexCookie();
    }

    private synchronized void initializeDefaultResources() {
        Configuration currentConfig = mBaseResources != null
                ? mBaseResources.getConfiguration() : null;
        if (mDefaultResources == null || needsNewDefaultResources(currentConfig)) {
            Configuration defaultConfig = new Configuration(currentConfig != null
                    ? currentConfig : new Configuration());
            defaultConfig.setLocale(Locale.ROOT);
            mDefaultResources = mContext.createConfigurationContext(defaultConfig).getResources();
            mLastDefaultConfig = defaultConfig;
        }
    }

    private boolean needsNewDefaultResources(Configuration currentConfig) {
        if (mLastDefaultConfig == null || currentConfig == null) {
            return true;
        }
        return mLastDefaultConfig.mcc != currentConfig.mcc
                || mLastDefaultConfig.mnc != currentConfig.mnc;
    }

    /**
     * Sets the default resources. Used for testing to mock default resources.
     *
     * @param res the default resources to set
     */
    @VisibleForTesting
    public void setDefaultResources(Resources res) {
        mDefaultResources = res;
        if (res != null) {
            try {
                Configuration config = res.getConfiguration();
                if (config != null) {
                    mLastDefaultConfig = new Configuration(config);
                } else {
                    mLastDefaultConfig = null;
                }
            } catch (Exception e) {
                mLastDefaultConfig = null;
            }
        } else {
            mLastDefaultConfig = null;
        }
    }

    private boolean apkHasTranslation(int id) {
        try {
            initializeDefaultResources();
            if (mDefaultResources == null) {
                return false;
            }
            CharSequence currentVal = mBaseResources.getText(id);
            CharSequence defaultVal = mDefaultResources.getText(id);
            return !TextUtils.equals(currentVal, defaultVal);
        } catch (Exception e) {
            Log.w(TAG, "Failed to check translation for " + id, e);
            return false;
        }
    }

    private static android.content.res.AssetManager getAssetsSafe(Resources base) {
        try {
            android.content.res.AssetManager am = base.getAssets();
            return am == null ? Resources.getSystem().getAssets() : am;
        } catch (Exception e) {
            return Resources.getSystem().getAssets();
        }
    }

    private static android.util.DisplayMetrics getDisplayMetricsSafe(Resources base) {
        try {
            android.util.DisplayMetrics dm = base.getDisplayMetrics();
            return dm == null ? Resources.getSystem().getDisplayMetrics() : dm;
        } catch (Exception e) {
            return Resources.getSystem().getDisplayMetrics();
        }
    }

    private static android.content.res.Configuration getConfigurationSafe(Resources base) {
        try {
            android.content.res.Configuration config = base.getConfiguration();
            return config == null ? Resources.getSystem().getConfiguration() : config;
        } catch (Exception e) {
            return Resources.getSystem().getConfiguration();
        }
    }

    private int findBaseApexCookie() {
        TypedValue tv = new TypedValue();
        try {
            mBaseResources.getValue(R.bool.master_toggle_enabled_default, tv, true);
            Log.d(TAG, "findBaseApexCookie: baseline cookie=" + tv.assetCookie);
            return tv.assetCookie;
        } catch (NotFoundException e) {
            return -1;
        }
    }

    private boolean isOemRroActive(int id) {
        if (mBaseApexCookie == -1)
            return false;
        TypedValue tv = new TypedValue();
        int cookie = -1;
        String entryName = "unknown";
        try {
            entryName = getResourceEntryName(id);
        } catch (Exception e) {
            Log.d(TAG, "isOemRroActive: getResourceEntryName failed for " + id, e);
        }

        try {
            mBaseResources.getValue(id, tv, true);
            cookie = tv.assetCookie;
        } catch (NotFoundException e) {
            try (TypedArray ta = mBaseResources.obtainTypedArray(id)) {
                if (ta != null && ta.length() > 0) {
                    ta.getValue(0, tv);
                    cookie = tv.assetCookie;
                }
            } catch (Exception ex) {
                Log.d(TAG, "isOemRroActive: fallback failed for " + entryName + ": "
                        + ex.getMessage());
            }
        }

        if (cookie == -1) {
            return false;
        }

        boolean isActive = cookie != mBaseApexCookie;
        if (VDBG) {
            Log.v(TAG, "isOemRroActive: " + (isActive ? "YES" : "NO") + " for " + entryName
                    + ", cookie=" + cookie + ", baseCookie=" + mBaseApexCookie);
        }
        return isActive;
    }

    private synchronized String getCurrentMccMnc() {
        Configuration config = getConfiguration();
        String mcc = String.format(Locale.US, "%03d", config.mcc);
        String mnc = (config.mnc == Configuration.MNC_ZERO)
                ? "00"
                : String.format(Locale.US, "%02d", config.mnc);
        String currentRaw = mcc + "-" + mnc;
        if (!currentRaw.equals(mCachedRawMccMnc)) {
            mCachedRawMccMnc = currentRaw;
            mCachedResolvedMccMnc = resolveAlias(currentRaw);
            if (VDBG) {
                Log.d(TAG, "getCurrentMccMnc updated: raw=" + mCachedRawMccMnc
                        + " resolved=" + mCachedResolvedMccMnc);
            }
        }
        return mCachedResolvedMccMnc;
    }

    private synchronized String getCurrentMcc() {
        String currentRaw = String.format(Locale.US, "%03d", getConfiguration().mcc);
        if (!currentRaw.equals(mCachedRawMcc)) {
            mCachedRawMcc = currentRaw;
            mCachedResolvedMcc = resolveAlias(currentRaw);
            if (VDBG) {
                Log.d(TAG, "getCurrentMcc updated: raw=" + mCachedRawMcc
                        + " resolved=" + mCachedResolvedMcc);
            }
        }
        return mCachedResolvedMcc;
    }

    private String resolveAlias(String rawRegion) {
        if (mBaseResources == null) return rawRegion;
        String[] aliases;
        try {
            aliases = mBaseResources.getStringArray(R.array.dynamic_config_aliases);
        } catch (Exception e) {
            Log.e(TAG, "resolveAlias: failed to load dynamic_config_aliases array", e);
            return rawRegion;
        }
        if (aliases == null) return rawRegion;

        for (String alias : aliases) {
            if (alias == null || alias.trim().isEmpty()) continue;
            try {
                String[] parts = alias.split(":");
                if (parts.length == 2) {
                    String sourceRegion = parts[0].replace("mcc", "").replace("-mnc", "-");
                    String targetRegion = parts[1].replace("mcc", "").replace("-mnc", "-");
                    if (rawRegion.equals(sourceRegion)) {
                        if (VDBG) {
                            Log.d(TAG, "resolveAlias: mapped " + sourceRegion
                                    + " to target alias " + targetRegion);
                        }
                        return targetRegion;
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Error resolving dynamic config alias: " + alias, e);
            }
        }
        return rawRegion;
    }

    @Override
    public boolean getBoolean(int id) throws NotFoundException {
        if (isOemRroActive(id)) {
            return mBaseResources.getBoolean(id);
        }

        String entryName = mBaseResources.getResourceEntryName(id);
        if (entryName == null) {
            return mBaseResources.getBoolean(id);
        }
        String mccMnc = getCurrentMccMnc();
        String mcc = getCurrentMcc();

        Boolean override = mCache.getBoolean(mccMnc, entryName);
        if (override == null) {
            override = mCache.getBoolean(mcc, entryName);
        }

        if (override != null) {
            return override;
        }
        return mBaseResources.getBoolean(id);
    }

    @NonNull
    @Override
    public String getString(int id) throws NotFoundException {
        if (isOemRroActive(id)) {
            return mBaseResources.getString(id);
        }

        String entryName = mBaseResources.getResourceEntryName(id);
        if (entryName == null) {
            return mBaseResources.getString(id);
        }
        String mccMnc = getCurrentMccMnc();
        String mcc = getCurrentMcc();
        Configuration config = getConfiguration();
        String language = (config != null && config.locale != null)
                ? config.locale.getLanguage() : "";

        // 1. Check MCC-MNC-Language (e.g., "450-05-ko")
        if (VDBG) {
            Log.v(TAG, "getString: Resolving " + entryName
                    + " | mccMnc: " + mccMnc + " | language: " + language);
        }

        String override = mCache.getAnyStringOverride(mccMnc + "-" + language, entryName);

        // 2. Check MCC-Language (e.g., "450-ko")
        if (override == null) {
            override = mCache.getAnyStringOverride(mcc + "-" + language, entryName);
        }

        // Fallback to generic overrides (MCC-MNC or MCC)
        if (override == null) {
            String genericOverride = mCache.getAnyStringOverride(mccMnc, entryName);
            if (genericOverride == null) {
                genericOverride = mCache.getAnyStringOverride(mcc, entryName);
            }
            if (genericOverride != null) {
                if (apkHasTranslation(id)) {
                    return mBaseResources.getString(id);
                }
                override = genericOverride;
            }
        }

        if (override != null) {
            return override;
        }
        return mBaseResources.getString(id);
    }

    @Override
    public int getInteger(int id) throws NotFoundException {
        if (isOemRroActive(id)) {
            return mBaseResources.getInteger(id);
        }

        String entryName = mBaseResources.getResourceEntryName(id);
        if (entryName == null) {
            return mBaseResources.getInteger(id);
        }
        String mccMnc = getCurrentMccMnc();
        String mcc = getCurrentMcc();

        Integer override = mCache.getInt(mccMnc, entryName);
        if (override == null) {
            override = mCache.getInt(mcc, entryName);
        }

        if (override != null) {
            return override;
        }
        return mBaseResources.getInteger(id);
    }

    @NonNull
    @Override
    public String[] getStringArray(int id) throws NotFoundException {
        if (isOemRroActive(id)) {
            return mBaseResources.getStringArray(id);
        }

        String entryName = mBaseResources.getResourceEntryName(id);
        if (entryName == null) {
            return mBaseResources.getStringArray(id);
        }
        String mccMnc = getCurrentMccMnc();
        String mcc = getCurrentMcc();

        List<String> override = mCache.getStringArray(mccMnc, entryName);
        if (override == null) {
            override = mCache.getStringArray(mcc, entryName);
        }

        if (override != null) {
            return override.toArray(new String[0]);
        }
        return mBaseResources.getStringArray(id);
    }

    @NonNull
    @Override
    public CharSequence getText(int id) throws NotFoundException {
        if (isOemRroActive(id)) {
            return mBaseResources.getText(id);
        }

        String entryName = mBaseResources.getResourceEntryName(id);
        if (entryName == null) {
            return mBaseResources.getText(id);
        }
        String mccMnc = getCurrentMccMnc();
        String mcc = getCurrentMcc();
        Configuration config = getConfiguration();
        String language = (config != null && config.locale != null)
                ? config.locale.getLanguage() : "";

        if (VDBG) {
            Log.v(TAG, "getText: Resolving " + entryName
                    + " | mccMnc: " + mccMnc + " | language: " + language);
        }

        // Same fallback logic as getString
        String override = mCache.getAnyStringOverride(mccMnc + "-" + language, entryName);
        if (override == null) {
            override = mCache.getAnyStringOverride(mcc + "-" + language, entryName);
        }

        // Fallback to generic overrides (MCC-MNC or MCC)
        if (override == null) {
            String genericOverride = mCache.getAnyStringOverride(mccMnc, entryName);
            if (genericOverride == null) {
                genericOverride = mCache.getAnyStringOverride(mcc, entryName);
            }
            if (genericOverride != null) {
                if (apkHasTranslation(id)) {
                    return mBaseResources.getText(id);
                }
                override = genericOverride;
            }
        }

        if (override != null) {
            return override;
        }
        return mBaseResources.getText(id);
    }

    @Override
    public Configuration getConfiguration() {
        return mBaseResources.getConfiguration();
    }

    // -------------------------------------------------------------
    // Proxy methods for Resources to bypass fallback system assets.
    // -------------------------------------------------------------

    @NonNull
    @Override
    public int[] getIntArray(int id) throws NotFoundException {
        return mBaseResources.getIntArray(id);
    }

    @Override
    public int getColor(int id, @Nullable Theme theme) throws NotFoundException {
        return mBaseResources.getColor(id, theme);
    }

    @NonNull
    @Override
    public ColorStateList getColorStateList(int id, @Nullable Theme theme)
            throws NotFoundException {
        return mBaseResources.getColorStateList(id, theme);
    }

    @Override
    public float getDimension(int id) throws NotFoundException {
        return mBaseResources.getDimension(id);
    }

    @Override
    public int getDimensionPixelOffset(int id) throws NotFoundException {
        return mBaseResources.getDimensionPixelOffset(id);
    }

    @Override
    public int getDimensionPixelSize(int id) throws NotFoundException {
        return mBaseResources.getDimensionPixelSize(id);
    }

    @Override
    public float getFraction(int id, int base, int pbase) {
        return mBaseResources.getFraction(id, base, pbase);
    }

    @NonNull
    @Override
    public InputStream openRawResource(int id, @Nullable TypedValue value)
            throws NotFoundException {
        return mBaseResources.openRawResource(id, value);
    }

    @Override
    public void getValue(int id, TypedValue outValue, boolean resolveRefs)
            throws NotFoundException {
        mBaseResources.getValue(id, outValue, resolveRefs);
    }

    @Override
    public AssetFileDescriptor openRawResourceFd(int id) throws NotFoundException {
        return mBaseResources.openRawResourceFd(id);
    }

    @NonNull
    @Override
    public String getString(int id, Object... formatArgs) throws NotFoundException {
        return mBaseResources.getString(id, formatArgs);
    }

    @NonNull
    @Override
    public String getQuantityString(int id, int quantity, Object... formatArgs)
            throws NotFoundException {
        return mBaseResources.getQuantityString(id, quantity, formatArgs);
    }

    @NonNull
    @Override
    public String getQuantityString(int id, int quantity) throws NotFoundException {
        return mBaseResources.getQuantityString(id, quantity);
    }

    @NonNull
    @Override
    public CharSequence getQuantityText(int id, int quantity) throws NotFoundException {
        return mBaseResources.getQuantityText(id, quantity);
    }

    @NonNull
    @Override
    public XmlResourceParser getLayout(int id) throws NotFoundException {
        return mBaseResources.getLayout(id);
    }

    @NonNull
    @Override
    public XmlResourceParser getAnimation(int id) throws NotFoundException {
        return mBaseResources.getAnimation(id);
    }

    @NonNull
    @Override
    public XmlResourceParser getXml(int id) throws NotFoundException {
        return mBaseResources.getXml(id);
    }

    @Override
    public int getIdentifier(String name, String defType, String defPackage) {
        return mBaseResources.getIdentifier(name, defType, defPackage);
    }

    @NonNull
    @Override
    public String getResourceName(int id) throws NotFoundException {
        return mBaseResources.getResourceName(id);
    }

    @NonNull
    @Override
    public String getResourcePackageName(int id) throws NotFoundException {
        return mBaseResources.getResourcePackageName(id);
    }

    @NonNull
    @Override
    public String getResourceTypeName(int id) throws NotFoundException {
        return mBaseResources.getResourceTypeName(id);
    }

    @NonNull
    @Override
    public String getResourceEntryName(int id) throws NotFoundException {
        return mBaseResources.getResourceEntryName(id);
    }
}