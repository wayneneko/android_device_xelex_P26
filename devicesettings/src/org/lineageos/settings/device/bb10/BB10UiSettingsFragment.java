/*
 * SPDX-FileCopyrightText: 2026 Zinwa P26 Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.device.bb10;

import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.ContentObserver;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.android.settingslib.widget.MainSwitchPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import org.lineageos.internal.util.FileUtils;
import org.lineageos.settings.device.R;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class BB10UiSettingsFragment extends SettingsBasePreferenceFragment {

    private static final String TAG = "BB10UiSettingsFragment";

    private static final String KEY_BB10_UI_ENABLED = "bb10_ui_enabled";
    private static final String KEY_BB10_SWIPE_TO_WAKE = "bb10_swipe_to_wake";
    private static final String KEY_BB10_SWIPE_WAKE_POWER_MODE = "bb10_swipe_wake_power_mode";
    private static final String KEY_BB10_ICON_PACK = "bb10_icon_pack";
    private static final String KEY_BB10_LAUNCHER_SETTINGS = "bb10_launcher_settings";

    private static final String SECURE_KEY_BB10_UI_ENABLED = "bb10_ui_enabled";
    public static final String SECURE_KEY_BB10_SWIPE_TO_WAKE = "bb10_swipe_to_wake";
    public static final String SECURE_KEY_BB10_SWIPE_WAKE_POWER_MODE =
            "bb10_swipe_wake_power_mode";
    public static final String SECURE_KEY_BB10_ICON_PACK = "bb10_icon_pack";

    private static final int DEFAULT_SWIPE_WAKE_POWER_MODE_SEC = 300;
    private static final int[] SWIPE_WAKE_POWER_MODE_VALUES = new int[] {
            300,
            120,
            900,
            0,
            -1,
    };

    private static final String TOUCH_SWIPE_WAKEUP_NODE =
            "/sys/devices/platform/soc/11e00000.i2c/i2c-0/0-0067/swipe_wakeup_enable";
    private static final String TOUCH_DISPLAY_INPUT_DIR =
            "/sys/devices/platform/soc/11e00000.i2c/i2c-0/0-0067/input";
    private static final String SWIPE_WAKEUP_NODE_NAME = "swipe_wakeup_enable";

    private static final String BB10_LAUNCHER_PACKAGE = "org.p26.bb10launcher";
    private static final String LAUNCHER_3_PACKAGE = "com.android.launcher3";
    private static final String BB10_LAUNCHER_SETTINGS_ACTIVITY =
            "org.p26.bb10launcher.ui.settings.LauncherSettingsActivity";

    private static final String[] ICON_PACK_INTENT_ACTIONS = new String[] {
            "org.adw.launcher.THEMES",
            "com.novalauncher.THEME",
            "com.anddoes.launcher.THEME",
            "com.teslacoilsw.launcher.THEME",
            "com.gau.go.launcherex.theme",
            "com.fede.launcher.THEME_ICONPACK",
            "net.oneplus.launcher.icons.ACTION_PICK_ICON",
            "ginlemon.smartlauncher.THEMES",
            "ch.deletescape.lawnchair.ICONPACK",
            "app.lawnchair.icons.THEMED_ICON",
    };

    private static final class IconPackOption {
        final String packageName;
        final String label;
        final Drawable icon;

        IconPackOption(@NonNull String packageName, @NonNull String label,
                @Nullable Drawable icon) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
        }
    }

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private MainSwitchPreference mMainSwitch;
    private SwitchPreferenceCompat mSwipeToWakePref;
    private Preference mSwipeWakePowerModePref;
    private Preference mIconPackPref;
    private Preference mLauncherSettingsPref;
    private AlertDialog mIconPackDialog;
    private AlertDialog mPowerModeDialog;
    private boolean mPackageReceiverRegistered;
    private boolean mUpdatingUi;

    private final ContentObserver mSettingObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
            refreshUiState();
        }
    };

    private final BroadcastReceiver mPackageChangeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshUiState();
        }
    };

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.bb10_ui_panel, rootKey);

        mMainSwitch = findPreference(KEY_BB10_UI_ENABLED);
        mSwipeToWakePref = findPreference(KEY_BB10_SWIPE_TO_WAKE);
        mSwipeWakePowerModePref = findPreference(KEY_BB10_SWIPE_WAKE_POWER_MODE);
        mIconPackPref = findPreference(KEY_BB10_ICON_PACK);
        mLauncherSettingsPref = findPreference(KEY_BB10_LAUNCHER_SETTINGS);

        if (mMainSwitch != null) {
            mMainSwitch.setOnPreferenceChangeListener((preference, newValue) -> {
                if (mUpdatingUi) {
                    return true;
                }
                final Context context = getContext();
                if (context == null) {
                    return false;
                }
                final boolean enabled = Boolean.TRUE.equals(newValue);
                if (!writeBB10UiEnabled(context, enabled)) {
                    return false;
                }
                final boolean installed = isBB10LauncherInstalled(context);
                final boolean swipeToWakeEnabled = readBB10SwipeToWakeEnabled(context);
                updateDependentPreferences(enabled, installed, swipeToWakeEnabled);
                syncSwipeWakeupNode(installed && enabled && swipeToWakeEnabled);
                return true;
            });
        }

        if (mSwipeToWakePref != null) {
            mSwipeToWakePref.setOnPreferenceChangeListener((preference, newValue) -> {
                if (mUpdatingUi) {
                    return true;
                }
                final Context context = getContext();
                if (context == null) {
                    return false;
                }
                final boolean installed = isBB10LauncherInstalled(context);
                final boolean uiEnabled = installed && readBB10UiEnabled(context);
                if (!uiEnabled) {
                    return false;
                }
                final boolean swipeEnabled = Boolean.TRUE.equals(newValue);
                if (!writeBB10SwipeToWakeEnabled(context, swipeEnabled)) {
                    return false;
                }
                updateDependentPreferences(uiEnabled, installed, swipeEnabled);
                syncSwipeWakeupNode(uiEnabled && swipeEnabled);
                return true;
            });
        }

        if (mSwipeWakePowerModePref != null) {
            mSwipeWakePowerModePref.setOnPreferenceClickListener(preference -> {
                showSwipeWakePowerModeDialog();
                return true;
            });
        }

        if (mIconPackPref != null) {
            mIconPackPref.setOnPreferenceClickListener(preference -> {
                showIconPackPickerDialog();
                return true;
            });
        }

        if (mLauncherSettingsPref != null) {
            mLauncherSettingsPref.setOnPreferenceClickListener(preference -> {
                launchBB10LauncherSettings();
                return true;
            });
        }

        refreshUiState();
    }

    @Override
    public void onStart() {
        super.onStart();
        final Context context = getContext();
        if (context != null) {
            try {
                context.getContentResolver().registerContentObserver(
                        Settings.Secure.getUriFor(SECURE_KEY_BB10_UI_ENABLED),
                        false,
                        mSettingObserver);
                context.getContentResolver().registerContentObserver(
                        Settings.Secure.getUriFor(SECURE_KEY_BB10_SWIPE_TO_WAKE),
                        false,
                        mSettingObserver);
                context.getContentResolver().registerContentObserver(
                        Settings.Secure.getUriFor(SECURE_KEY_BB10_SWIPE_WAKE_POWER_MODE),
                        false,
                        mSettingObserver);
                context.getContentResolver().registerContentObserver(
                        Settings.Secure.getUriFor(SECURE_KEY_BB10_ICON_PACK),
                        false,
                        mSettingObserver);
            } catch (Exception e) {
                Log.w(TAG, "Failed to register BB10 UI settings ContentObserver", e);
            }
            registerPackageChangeReceiver(context);
        }
        refreshUiState();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshUiState();
    }

    @Override
    public void onStop() {
        dismissIconPackDialog();
        dismissPowerModeDialog();
        final Context context = getContext();
        if (context != null) {
            try {
                context.getContentResolver().unregisterContentObserver(mSettingObserver);
            } catch (Exception e) {
                Log.w(TAG, "Failed to unregister BB10 UI settings ContentObserver", e);
            }
            unregisterPackageChangeReceiver(context);
        }
        super.onStop();
    }

    private void registerPackageChangeReceiver(@NonNull Context context) {
        if (mPackageReceiverRegistered) {
            return;
        }
        try {
            final IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_PACKAGE_ADDED);
            filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
            filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
            filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
            filter.addDataScheme("package");
            context.registerReceiver(mPackageChangeReceiver, filter, Context.RECEIVER_EXPORTED);
            mPackageReceiverRegistered = true;
        } catch (Exception e) {
            Log.w(TAG, "Failed to register package change receiver", e);
        }
    }

    private void unregisterPackageChangeReceiver(@NonNull Context context) {
        if (!mPackageReceiverRegistered) {
            return;
        }
        try {
            context.unregisterReceiver(mPackageChangeReceiver);
        } catch (Exception e) {
            Log.w(TAG, "Failed to unregister package change receiver", e);
        } finally {
            mPackageReceiverRegistered = false;
        }
    }

    private void dismissIconPackDialog() {
        if (mIconPackDialog != null) {
            try {
                if (mIconPackDialog.isShowing()) {
                    mIconPackDialog.dismiss();
                }
            } catch (Exception ignored) {
            } finally {
                mIconPackDialog = null;
            }
        }
    }

    private void dismissPowerModeDialog() {
        if (mPowerModeDialog != null) {
            try {
                if (mPowerModeDialog.isShowing()) {
                    mPowerModeDialog.dismiss();
                }
            } catch (Exception ignored) {
            } finally {
                mPowerModeDialog = null;
            }
        }
    }

    private void refreshUiState() {
        final Context context = getContext();
        if (context == null) {
            return;
        }
        final boolean installed = isBB10LauncherInstalled(context);
        final boolean enabled = installed && readBB10UiEnabled(context);
        final boolean swipeToWakeEnabled = readBB10SwipeToWakeEnabled(context);
        final String powerModeSummary = resolveSwipeWakePowerModeSummary(context);
        final String iconPackSummary = resolveActiveIconPackSummary(context);

        mUpdatingUi = true;
        try {
            if (mMainSwitch != null) {
                mMainSwitch.setEnabled(installed);
                if (mMainSwitch.isChecked() != enabled) {
                    mMainSwitch.setChecked(enabled);
                }
            }
            if (mSwipeWakePowerModePref != null) {
                mSwipeWakePowerModePref.setSummary(powerModeSummary);
            }
            if (mIconPackPref != null) {
                mIconPackPref.setEnabled(installed);
                mIconPackPref.setSummary(iconPackSummary);
            }
            updateDependentPreferences(enabled, installed, swipeToWakeEnabled);
        } finally {
            mUpdatingUi = false;
        }
        syncSwipeWakeupNode(installed && enabled && swipeToWakeEnabled);
    }

    private void updateDependentPreferences(boolean enabled, boolean installed,
            boolean swipeToWakeEnabled) {
        final boolean prevUpdating = mUpdatingUi;
        mUpdatingUi = true;
        try {
            if (mSwipeToWakePref != null) {
                final boolean active = installed && enabled;
                mSwipeToWakePref.setEnabled(active);
                final boolean checked = active && swipeToWakeEnabled;
                if (mSwipeToWakePref.isChecked() != checked) {
                    mSwipeToWakePref.setChecked(checked);
                }
            }
            if (mSwipeWakePowerModePref != null) {
                mSwipeWakePowerModePref.setEnabled(installed && enabled && swipeToWakeEnabled);
            }
            if (mLauncherSettingsPref != null) {
                mLauncherSettingsPref.setEnabled(installed && enabled);
            }
        } finally {
            mUpdatingUi = prevUpdating;
        }
    }

    private void showSwipeWakePowerModeDialog() {
        final Context context = getActivity();
        if (context == null) {
            return;
        }
        dismissPowerModeDialog();

        final CharSequence[] labels = new CharSequence[] {
                context.getString(R.string.bb10_swipe_wake_power_mode_300),
                context.getString(R.string.bb10_swipe_wake_power_mode_120),
                context.getString(R.string.bb10_swipe_wake_power_mode_900),
                context.getString(R.string.bb10_swipe_wake_power_mode_0),
                context.getString(R.string.bb10_swipe_wake_power_mode_always),
        };

        final int currentMode = readBB10SwipeWakePowerMode(context);
        int checkedIndex = -1;
        if (currentMode < 0) {
            checkedIndex = 4;
        } else {
            for (int i = 0; i < SWIPE_WAKE_POWER_MODE_VALUES.length; i++) {
                if (SWIPE_WAKE_POWER_MODE_VALUES[i] == currentMode) {
                    checkedIndex = i;
                    break;
                }
            }
        }

        final AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(R.string.bb10_swipe_wake_power_mode_title)
                .setSingleChoiceItems(labels, checkedIndex, (d, which) -> {
                    if (which >= 0 && which < SWIPE_WAKE_POWER_MODE_VALUES.length) {
                        writeBB10SwipeWakePowerMode(context, SWIPE_WAKE_POWER_MODE_VALUES[which]);
                        refreshUiState();
                    }
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        dialog.setOnDismissListener(d -> {
            if (mPowerModeDialog == d) {
                mPowerModeDialog = null;
            }
        });
        mPowerModeDialog = dialog;
        dialog.show();
    }

    @NonNull
    private String resolveSwipeWakePowerModeSummary(@NonNull Context context) {
        final int modeSec = readBB10SwipeWakePowerMode(context);
        if (modeSec < 0) {
            return context.getString(R.string.bb10_swipe_wake_power_mode_always);
        }
        switch (modeSec) {
            case 300:
                return context.getString(R.string.bb10_swipe_wake_power_mode_300);
            case 120:
                return context.getString(R.string.bb10_swipe_wake_power_mode_120);
            case 900:
                return context.getString(R.string.bb10_swipe_wake_power_mode_900);
            case 0:
                return context.getString(R.string.bb10_swipe_wake_power_mode_0);
            default:
                return context.getString(R.string.bb10_swipe_wake_power_mode_custom, modeSec);
        }
    }

    private void showIconPackPickerDialog() {
        final Context context = getActivity();
        if (context == null) {
            return;
        }
        dismissIconPackDialog();

        final PackageManager pm = context.getPackageManager();
        final List<IconPackOption> options = discoverIconPacks(context, pm);
        final String rawSelected = readSelectedIconPack(context);
        final String effectiveSelected = (!rawSelected.isEmpty()
                && isPackageInstalledAndEnabled(pm, rawSelected)) ? rawSelected : "";

        final boolean showEmptyHint = options.size() <= 1;
        final ArrayAdapter<IconPackOption> adapter =
                new ArrayAdapter<IconPackOption>(context, 0, options) {
                    @NonNull
                    @Override
                    public View getView(int position, @Nullable View convertView,
                            @NonNull ViewGroup parent) {
                        final Context viewContext = parent.getContext();
                        final IconPackOption item = getItem(position);
                        final RowHolder holder;
                        final View rowView;
                        if (convertView != null && convertView.getTag() instanceof RowHolder) {
                            rowView = convertView;
                            holder = (RowHolder) convertView.getTag();
                        } else {
                            holder = createPickerRow(viewContext);
                            rowView = holder.root;
                            rowView.setTag(holder);
                        }
                        if (item != null) {
                            holder.iconView.setImageDrawable(item.icon);
                            holder.titleView.setText(item.label);
                            if (showEmptyHint && position == 0) {
                                holder.summaryView.setText(R.string.bb10_icon_pack_empty_hint);
                                holder.summaryView.setVisibility(View.VISIBLE);
                            } else {
                                holder.summaryView.setVisibility(View.GONE);
                            }
                            holder.radioButton.setChecked(
                                    TextUtils.equals(item.packageName, effectiveSelected));
                        }
                        return rowView;
                    }
                };

        final AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(R.string.bb10_icon_pack_title)
                .setAdapter(adapter, (d, which) -> {
                    if (which >= 0 && which < options.size()) {
                        final IconPackOption chosen = options.get(which);
                        writeSelectedIconPack(context, chosen.packageName);
                        refreshUiState();
                    }
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        dialog.setOnDismissListener(d -> {
            if (mIconPackDialog == d) {
                mIconPackDialog = null;
            }
        });
        mIconPackDialog = dialog;
        dialog.show();
    }

    private static final class RowHolder {
        final LinearLayout root;
        final ImageView iconView;
        final TextView titleView;
        final TextView summaryView;
        final RadioButton radioButton;

        RowHolder(LinearLayout root, ImageView iconView, TextView titleView,
                TextView summaryView, RadioButton radioButton) {
            this.root = root;
            this.iconView = iconView;
            this.titleView = titleView;
            this.summaryView = summaryView;
            this.radioButton = radioButton;
        }
    }

    @NonNull
    private static RowHolder createPickerRow(@NonNull Context context) {
        final float density = context.getResources().getDisplayMetrics().density;
        final int padH = Math.round(24f * density);
        final int padV = Math.round(12f * density);
        final int iconSize = Math.round(36f * density);
        final int iconGap = Math.round(16f * density);
        final int summaryTopGap = Math.round(4f * density);
        final int minHeight = Math.round(56f * density);

        final LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setMinimumHeight(minHeight);
        root.setPaddingRelative(padH, padV, padH, padV);

        final TypedValue selectableBg = new TypedValue();
        if (context.getTheme().resolveAttribute(
                android.R.attr.selectableItemBackground, selectableBg, true)) {
            root.setBackgroundResource(selectableBg.resourceId);
        }

        final ImageView iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        final LinearLayout.LayoutParams iconLp =
                new LinearLayout.LayoutParams(iconSize, iconSize);
        iconLp.setMarginEnd(iconGap);
        root.addView(iconView, iconLp);

        final LinearLayout textColumn = new LinearLayout(context);
        textColumn.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout.LayoutParams textColLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textColLp.setMarginEnd(iconGap);

        final TextView titleView = new TextView(context);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        final TypedValue primaryColor = new TypedValue();
        if (context.getTheme().resolveAttribute(
                android.R.attr.textColorPrimary, primaryColor, true)) {
            if (primaryColor.resourceId != 0) {
                titleView.setTextColor(context.getColor(primaryColor.resourceId));
            } else {
                titleView.setTextColor(primaryColor.data);
            }
        }
        textColumn.addView(titleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView summaryView = new TextView(context);
        summaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        summaryView.setVisibility(View.GONE);
        final TypedValue secondaryColor = new TypedValue();
        if (context.getTheme().resolveAttribute(
                android.R.attr.textColorSecondary, secondaryColor, true)) {
            if (secondaryColor.resourceId != 0) {
                summaryView.setTextColor(context.getColor(secondaryColor.resourceId));
            } else {
                summaryView.setTextColor(secondaryColor.data);
            }
        }
        final LinearLayout.LayoutParams summaryLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        summaryLp.topMargin = summaryTopGap;
        textColumn.addView(summaryView, summaryLp);

        root.addView(textColumn, textColLp);

        final RadioButton radioButton = new RadioButton(context);
        radioButton.setClickable(false);
        radioButton.setFocusable(false);
        radioButton.setFocusableInTouchMode(false);
        root.addView(radioButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return new RowHolder(root, iconView, titleView, summaryView, radioButton);
    }

    @NonNull
    private List<IconPackOption> discoverIconPacks(@NonNull Context context,
            @NonNull PackageManager pm) {
        final Map<String, IconPackOption> discoveredByPkg = new LinkedHashMap<>();
        for (String action : ICON_PACK_INTENT_ACTIONS) {
            final List<ResolveInfo> matches;
            try {
                matches = pm.queryIntentActivities(new Intent(action), 0);
            } catch (Exception e) {
                Log.w(TAG, "Failed querying icon packs for action=" + action, e);
                continue;
            }
            if (matches == null) {
                continue;
            }
            for (ResolveInfo ri : matches) {
                final ActivityInfo ai = ri != null ? ri.activityInfo : null;
                final ApplicationInfo appInfo = ai != null ? ai.applicationInfo : null;
                if (appInfo == null || !appInfo.enabled) {
                    continue;
                }
                final String pkg = appInfo.packageName;
                if (TextUtils.isEmpty(pkg)
                        || BB10_LAUNCHER_PACKAGE.equals(pkg)
                        || LAUNCHER_3_PACKAGE.equals(pkg)
                        || discoveredByPkg.containsKey(pkg)) {
                    continue;
                }
                CharSequence rawLabel = pm.getApplicationLabel(appInfo);
                if (TextUtils.isEmpty(rawLabel)) {
                    rawLabel = ri.loadLabel(pm);
                }
                final String label = !TextUtils.isEmpty(rawLabel) ? rawLabel.toString().trim() : pkg;
                Drawable icon = null;
                try {
                    icon = pm.getApplicationIcon(appInfo);
                } catch (Exception ignored) {
                }
                if (icon == null) {
                    try {
                        icon = ri.loadIcon(pm);
                    } catch (Exception ignored) {
                    }
                }
                discoveredByPkg.put(pkg, new IconPackOption(pkg, label, icon));
            }
        }

        final List<IconPackOption> sortedPacks = new ArrayList<>(discoveredByPkg.values());
        final Collator collator = Collator.getInstance();
        collator.setStrength(Collator.PRIMARY);
        sortedPacks.sort((a, b) -> {
            final int cmp = collator.compare(a.label, b.label);
            return cmp != 0 ? cmp : a.packageName.compareTo(b.packageName);
        });

        final List<IconPackOption> result = new ArrayList<>(sortedPacks.size() + 1);
        result.add(new IconPackOption(
                "",
                context.getString(R.string.bb10_icon_pack_default),
                loadDefaultOptionIcon(context, pm)));
        result.addAll(sortedPacks);
        return result;
    }

    @Nullable
    private Drawable loadDefaultOptionIcon(@NonNull Context context, @NonNull PackageManager pm) {
        try {
            return pm.getApplicationIcon(BB10_LAUNCHER_PACKAGE);
        } catch (Exception ignored) {
        }
        try {
            return context.getApplicationInfo().loadIcon(pm);
        } catch (Exception ignored) {
            return null;
        }
    }

    @NonNull
    private String resolveActiveIconPackSummary(@NonNull Context context) {
        final String defaultLabel = context.getString(R.string.bb10_icon_pack_default);
        final String selectedPkg = readSelectedIconPack(context);
        if (selectedPkg.isEmpty()) {
            return defaultLabel;
        }
        final PackageManager pm = context.getPackageManager();
        try {
            final ApplicationInfo appInfo = pm.getApplicationInfo(selectedPkg, 0);
            if (!appInfo.enabled) {
                return defaultLabel;
            }
            final CharSequence label = pm.getApplicationLabel(appInfo);
            return !TextUtils.isEmpty(label) ? label.toString() : selectedPkg;
        } catch (PackageManager.NameNotFoundException e) {
            return defaultLabel;
        } catch (Exception e) {
            Log.w(TAG, "Failed resolving label for icon pack " + selectedPkg, e);
            return defaultLabel;
        }
    }

    private boolean isPackageInstalledAndEnabled(@NonNull PackageManager pm,
            @NonNull String packageName) {
        try {
            final ApplicationInfo appInfo = pm.getApplicationInfo(packageName, 0);
            return appInfo != null && appInfo.enabled;
        } catch (Exception e) {
            return false;
        }
    }

    @NonNull
    private String readSelectedIconPack(@NonNull Context context) {
        try {
            final String value = Settings.Secure.getString(
                    context.getContentResolver(),
                    SECURE_KEY_BB10_ICON_PACK);
            return value != null ? value.trim() : "";
        } catch (Exception e) {
            Log.w(TAG, "Failed to read bb10_icon_pack", e);
            return "";
        }
    }

    private boolean writeSelectedIconPack(@NonNull Context context, @Nullable String packageName) {
        final String normalized = packageName != null ? packageName.trim() : "";
        try {
            return Settings.Secure.putString(
                    context.getContentResolver(),
                    SECURE_KEY_BB10_ICON_PACK,
                    normalized);
        } catch (Exception e) {
            Log.e(TAG, "Failed to write bb10_icon_pack=" + normalized, e);
            return false;
        }
    }

    private boolean readBB10UiEnabled(@NonNull Context context) {
        try {
            return Settings.Secure.getInt(
                    context.getContentResolver(),
                    SECURE_KEY_BB10_UI_ENABLED,
                    0) != 0;
        } catch (Exception e) {
            Log.w(TAG, "Failed to read bb10_ui_enabled", e);
            return false;
        }
    }

    private boolean writeBB10UiEnabled(@NonNull Context context, boolean enabled) {
        try {
            return Settings.Secure.putInt(
                    context.getContentResolver(),
                    SECURE_KEY_BB10_UI_ENABLED,
                    enabled ? 1 : 0);
        } catch (Exception e) {
            Log.e(TAG, "Failed to write bb10_ui_enabled=" + enabled, e);
            return false;
        }
    }

    private boolean readBB10SwipeToWakeEnabled(@NonNull Context context) {
        try {
            return Settings.Secure.getInt(
                    context.getContentResolver(),
                    SECURE_KEY_BB10_SWIPE_TO_WAKE,
                    1) != 0;
        } catch (Exception e) {
            Log.w(TAG, "Failed to read bb10_swipe_to_wake", e);
            return true;
        }
    }

    private boolean writeBB10SwipeToWakeEnabled(@NonNull Context context, boolean enabled) {
        try {
            return Settings.Secure.putInt(
                    context.getContentResolver(),
                    SECURE_KEY_BB10_SWIPE_TO_WAKE,
                    enabled ? 1 : 0);
        } catch (Exception e) {
            Log.e(TAG, "Failed to write bb10_swipe_to_wake=" + enabled, e);
            return false;
        }
    }

    private int readBB10SwipeWakePowerMode(@NonNull Context context) {
        try {
            return Settings.Secure.getIntForUser(
                    context.getContentResolver(),
                    SECURE_KEY_BB10_SWIPE_WAKE_POWER_MODE,
                    DEFAULT_SWIPE_WAKE_POWER_MODE_SEC,
                    UserHandle.USER_CURRENT);
        } catch (Exception e) {
            Log.w(TAG, "Failed to read bb10_swipe_wake_power_mode", e);
            return DEFAULT_SWIPE_WAKE_POWER_MODE_SEC;
        }
    }

    private boolean writeBB10SwipeWakePowerMode(@NonNull Context context, int modeSec) {
        try {
            return Settings.Secure.putIntForUser(
                    context.getContentResolver(),
                    SECURE_KEY_BB10_SWIPE_WAKE_POWER_MODE,
                    modeSec,
                    UserHandle.USER_CURRENT);
        } catch (Exception e) {
            Log.e(TAG, "Failed to write bb10_swipe_wake_power_mode=" + modeSec, e);
            return false;
        }
    }

    @Nullable
    private static String resolveSwipeWakeupNode() {
        if (FileUtils.isFileWritable(TOUCH_SWIPE_WAKEUP_NODE)) {
            return TOUCH_SWIPE_WAKEUP_NODE;
        }
        final File[] inputs = new File(TOUCH_DISPLAY_INPUT_DIR).listFiles(
                (dir, name) -> name.startsWith("input"));
        if (inputs != null) {
            for (File inputDir : inputs) {
                final String candidate = new File(inputDir, SWIPE_WAKEUP_NODE_NAME).getPath();
                if (FileUtils.isFileWritable(candidate)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static void syncSwipeWakeupNode(boolean effectiveEnabled) {
        final String node = resolveSwipeWakeupNode();
        if (node == null) {
            return;
        }
        final String desired = effectiveEnabled ? "1" : "0";
        if (FileUtils.isFileReadable(node)) {
            final String current = FileUtils.readOneLine(node);
            if (current != null && TextUtils.equals(current.trim(), desired)) {
                return;
            }
        }
        if (!FileUtils.writeLine(node, desired)) {
            Log.w(TAG, "Failed to write swipe_wakeup_enable=" + desired + " to " + node);
        }
    }

    private boolean isBB10LauncherInstalled(@NonNull Context context) {
        try {
            context.getPackageManager().getPackageInfo(BB10_LAUNCHER_PACKAGE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void launchBB10LauncherSettings() {
        final Intent intent = new Intent();
        intent.setComponent(new ComponentName(
                BB10_LAUNCHER_PACKAGE,
                BB10_LAUNCHER_SETTINGS_ACTIVITY));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "Unable to launch BB10Launcher settings", e);
        }
    }
}
