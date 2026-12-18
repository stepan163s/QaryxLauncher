package dev.qaryx.launcher;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.Settings;
import android.service.dreams.DreamService;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntPredicate;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

import dev.qaryx.launcher.SettingsActivity.SettingRow;

final class TvControls {
    interface Control {
        void bind(View row, TextView value);
    }

    private static final boolean MTK_PANEL = "ST5461D18-2".equals(Build.PRODUCT)
            && "m7332_eu".equals(Build.BOARD);
    private final SettingsActivity activity;
    private final ContentResolver resolver;
    private final PackageManager packages;

    TvControls(SettingsActivity activity) {
        this.activity = activity;
        resolver = activity.getContentResolver();
        packages = activity.getPackageManager();
    }

    void populate(int page, List<SettingRow> rows) {
        // Recheck on return from system Settings. No permission prompts at startup.
        boolean secureAccess = activity.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
        boolean systemAccess = Settings.System.canWrite(activity);
        boolean panel = MTK_PANEL && secureAccess;

        switch (page) {
            case SettingsActivity.GENERAL -> {
                ResolveInfo home = packages.resolveActivity(new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
                Intent changeHome = TvSettingsRoutes.available(activity, new Intent(Settings.ACTION_HOME_SETTINGS));
                if (changeHome != null) resolvedLink(rows, text(R.string.tv_home), changeHome);
                else if (home != null) info(rows, R.string.tv_home, home.loadLabel(packages).toString());
                link(rows, R.string.tv_language, Settings.ACTION_LOCALE_SETTINGS);
                link(rows, R.string.tv_keyboard, Settings.ACTION_INPUT_METHOD_SETTINGS);
                if (secureAccess || systemAccess) rows.add(SettingRow.header(text(R.string.tv_time)));
                if (secureAccess) {
                    flag(rows, R.string.tv_auto_time, Settings.Global.AUTO_TIME, 1);
                    flag(rows, R.string.tv_auto_zone, Settings.Global.AUTO_TIME_ZONE, 1);
                }
                if (systemAccess) toggle(rows, R.string.tv_24hour, () -> android.text.format.DateFormat.is24HourFormat(activity),
                        on -> Settings.System.putString(resolver, Settings.System.TIME_12_24, on ? "24" : "12"));
                link(rows, R.string.tv_time, TvSettingsRoutes.tvPanel("system.DateTimeActivity"),
                        new Intent(Settings.ACTION_DATE_SETTINGS));
            }
            case SettingsActivity.ACCOUNTS -> {
                link(rows, R.string.page_accounts, Settings.ACTION_SYNC_SETTINGS);
                if (TvSettingsRoutes.available(activity, new Intent(Settings.ACTION_ADD_ACCOUNT)) == null) break;
                int before = rows.size();
                rows.add(SettingRow.header(text(R.string.tv_add_account)));
                for (android.accounts.AuthenticatorDescription provider :
                        android.accounts.AccountManager.get(activity).getAuthenticatorTypes()) {
                    String label = provider.type;
                    try {
                        label = packages.getResourcesForApplication(provider.packageName).getString(provider.labelId);
                    } catch (PackageManager.NameNotFoundException | android.content.res.Resources.NotFoundException ignored) {
                        // The account type remains usable if its label is missing.
                    }
                    link(rows, label, new Intent(Settings.ACTION_ADD_ACCOUNT)
                            .putExtra(Settings.EXTRA_ACCOUNT_TYPES, new String[]{provider.type}));
                }
                if (rows.size() == before + 1) {
                    rows.remove(before);
                    link(rows, R.string.tv_add_account, Settings.ACTION_ADD_ACCOUNT);
                }
            }
            case SettingsActivity.VIDEO_AUDIO -> {
                rows.add(SettingRow.header(text(R.string.tv_picture)));
                // On this panel Android's SCREEN_BRIGHTNESS is binary. TvSettingsPlus
                // observes each of these Global keys and applies it to the TV driver.
                if (panel) {
                    global(rows, R.string.tv_backlight, "picture_backlight", 1, 100);
                    global(rows, R.string.tv_brightness, "picture_brightness", 0, 100);
                    global(rows, R.string.tv_contrast, "picture_contrast", 0, 100);
                    global(rows, R.string.tv_color, "picture_saturation", 0, 100);
                    global(rows, R.string.tv_sharpness, "picture_sharpness", 0, 100);
                }
                if (rows.size() == 1) {
                    rows.clear();
                    link(rows, R.string.tv_picture, Settings.ACTION_DISPLAY_SETTINGS);
                }
                rows.add(SettingRow.header(text(R.string.tv_sound)));
                AudioManager audio = activity.getSystemService(AudioManager.class);
                int stream = AudioManager.STREAM_MUSIC;
                if (audio != null && !audio.isVolumeFixed()) {
                    level(rows, R.string.media_volume, Build.VERSION.SDK_INT >= 28 ? audio.getStreamMinVolume(stream) : 0,
                            audio.getStreamMaxVolume(stream), () -> audio.getStreamVolume(stream), n -> {
                                audio.setStreamVolume(stream, n, 0);
                                return true;
                            });
                }
                if (panel) {
                    global(rows, R.string.tv_bass, "sound_bass", 0, 100);
                    global(rows, R.string.tv_treble, "sound_treble", 0, 100);
                    global(rows, R.string.tv_balance, "sound_balance", -50, 50);
                    flag(rows, R.string.tv_auto_volume, "sound_auto_volume_control", 0);
                }
                link(rows, panel ? R.string.tv_sound_more : R.string.page_video_audio,
                        new Intent(Settings.ACTION_SOUND_SETTINGS),
                        Build.VERSION.SDK_INT >= 29 ? new Intent(Settings.Panel.ACTION_VOLUME) : null);
            }
            case SettingsActivity.SCREENSAVER -> {
                if (secureAccess) {
                    secure(rows, R.string.page_screensaver, "screensaver_enabled", 1);
                    dreams(rows);
                } else dreamSettings(rows);
                if (systemAccess) timeout(rows);
                link(rows, R.string.tv_timer, TvSettingsRoutes.timerPanel());
            }
            case SettingsActivity.REMOTES -> remotes(rows);
            case SettingsActivity.ACCESSIBILITY -> {
                if (secureAccess) {
                    secure(rows, R.string.tv_captions, "accessibility_captioning_enabled", 0);
                    secure(rows, R.string.tv_high_contrast, "high_text_contrast_enabled", 0);
                    float scale = Settings.Secure.getFloat(resolver, "accessibility_captioning_font_scale", 1f);
                    List<String> sizes = java.util.Arrays.asList("50%", "75%", "100%", "125%", "150%", "200%");
                    float[] scales = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
                    String current = Math.round(scale * 100) + "%";
                    picker(rows, R.string.tv_caption_size, sizes, sizes.indexOf(current), current,
                            i -> Settings.Secure.putFloat(resolver, "accessibility_captioning_font_scale", scales[i]));
                }
                link(rows, R.string.page_accessibility, Settings.ACTION_ACCESSIBILITY_SETTINGS);
                link(rows, R.string.tv_caption_style, Settings.ACTION_CAPTIONING_SETTINGS);
            }
            case SettingsActivity.APPS -> {
                link(rows, R.string.tv_manage, Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS);
                for (AppCatalog.Entry app : AppCatalog.load(packages, activity.getPackageName(),
                        true, java.util.Collections.emptyList(), java.util.Collections.emptySet())) {
                    rows.add(new SettingRow(app.label, "", -1, true, false, (row, value) ->
                            row.setOnClickListener(v -> appDetails(app))));
                }
            }
            case SettingsActivity.NETWORK -> {
                if (activity.checkSelfPermission(android.Manifest.permission.ACCESS_NETWORK_STATE)
                        == PackageManager.PERMISSION_GRANTED) connection(rows);
                WifiManager wifi = activity.getApplicationContext().getSystemService(WifiManager.class);
                if (wifi != null && Build.VERSION.SDK_INT <= 28 && packages.hasSystemFeature(PackageManager.FEATURE_WIFI)) {
                    radio(rows, R.string.wifi_radio, wifi::isWifiEnabled, wifi::setWifiEnabled);
                }
                link(rows, R.string.tv_network, new Intent(Settings.ACTION_WIFI_SETTINGS),
                        new Intent(Settings.ACTION_WIRELESS_SETTINGS),
                        Build.VERSION.SDK_INT >= 29 ? new Intent(Settings.Panel.ACTION_WIFI) : null);
            }
            case SettingsActivity.SYSTEM -> {
                info(rows, R.string.tv_model, MTK_PANEL ? Build.PRODUCT : Build.MODEL);
                info(rows, R.string.tv_version, Build.VERSION.RELEASE);
                info(rows, R.string.tv_build, Build.ID);
                android.os.StatFs storage = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
                info(rows, R.string.tv_free, android.text.format.Formatter.formatFileSize(activity, storage.getAvailableBytes()));
                link(rows, R.string.tv_storage, Settings.ACTION_INTERNAL_STORAGE_SETTINGS);
                link(rows, R.string.tv_about, Settings.ACTION_DEVICE_INFO_SETTINGS);
                if (panel) {
                    rows.add(SettingRow.header("HDMI"));
                    flag(rows, R.string.tv_cec, "hdmi_control_enabled", 1);
                    flag(rows, R.string.tv_wakeup, "hdmi_control_auto_wakeup_enabled", 1);
                    flag(rows, R.string.tv_device_off, "hdmi_control_auto_device_off_enabled", 1);
                    flag(rows, R.string.tv_audio_control, "hdmi_system_audio_control_enabled", 1);
                    flag(rows, R.string.tv_arc, "hdmi_arc_control_enabled", 1);
                }
            }
            default -> { }
        }
        for (int i = rows.size() - 1; i >= 0; i--) {
            if (rows.get(i).header && (i == rows.size() - 1 || rows.get(i + 1).header)) rows.remove(i);
        }
        boolean noAction = rows.stream().noneMatch(r -> !r.header && r.destination != -2);
        if (noAction || (page == SettingsActivity.SYSTEM && !panel)) {
            link(rows, R.string.device_settings, Settings.ACTION_SETTINGS);
        }
        if (rows.isEmpty()) info(rows, R.string.settings_unavailable, "");
    }

    @SuppressLint("MissingPermission") // ACCESS_NETWORK_STATE is in the TV manifest.
    private void connection(List<SettingRow> rows) {
        android.net.ConnectivityManager manager = activity.getSystemService(android.net.ConnectivityManager.class);
        if (manager == null) return;
        android.net.Network network = manager.getActiveNetwork();
        android.net.NetworkCapabilities caps = manager.getNetworkCapabilities(network);
        String type = caps == null ? text(R.string.tv_offline)
                : caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ? "Ethernet"
                : caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ? text(R.string.wifi_radio)
                : text(R.string.tv_connected);
        info(rows, R.string.tv_connection, type);
        if (network == null) return;
        android.net.LinkProperties links = manager.getLinkProperties(network);
        if (links == null) return;
        for (android.net.LinkAddress address : links.getLinkAddresses()) {
            if (address.getAddress() instanceof java.net.Inet4Address) {
                info(rows, R.string.tv_ip, address.getAddress().getHostAddress());
                break;
            }
        }
    }

    private String text(int id) { return activity.getString(id); }

    private void appDetails(AppCatalog.Entry app) {
        String name = app.component.getPackageName();
        try {
            android.content.pm.PackageInfo pkg = packages.getPackageInfo(name, 0);
            List<SettingRow> details = new ArrayList<>();
            info(details, R.string.tv_app_version, pkg.versionName == null ? "—" : pkg.versionName);
            info(details, R.string.tv_package, name);
            Intent launch = packages.getLeanbackLaunchIntentForPackage(name);
            if (launch == null) launch = packages.getLaunchIntentForPackage(name);
            if (launch != null && !name.equals("com.android.tv.settings")) link(details, R.string.tv_launch, launch);
            link(details, R.string.tv_app_control, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", name, null)));
            activity.showOptions(app.label, details, 2);
        } catch (PackageManager.NameNotFoundException gone) {
            unavailable();
        }
    }

    private void unavailable() {
        Toast.makeText(activity, R.string.settings_unavailable, Toast.LENGTH_SHORT).show();
    }

    private void info(List<SettingRow> rows, int title, String value) {
        rows.add(new SettingRow(text(title), value, -2, false, false));
    }

    private void link(List<SettingRow> rows, int title, String action) {
        link(rows, title, new Intent(action));
    }

    private void link(List<SettingRow> rows, int title, Intent... intents) {
        link(rows, text(title), intents);
    }

    private void link(List<SettingRow> rows, String title, Intent... intents) {
        Intent intent = TvSettingsRoutes.available(activity, intents);
        if (intent != null) resolvedLink(rows, title, intent);
    }

    private void resolvedLink(List<SettingRow> rows, String title, Intent intent) {
        rows.add(new SettingRow(title, "", -1, true, false, (row, value) ->
                row.setOnClickListener(v -> {
                    if (!TvSettingsRoutes.open(activity, intent)) unavailable();
                })));
    }

    private void global(List<SettingRow> rows, int title, String key, int min, int max) {
        level(rows, title, min, max, () -> Settings.Global.getInt(resolver, key, Integer.MIN_VALUE),
                n -> Settings.Global.putInt(resolver, key, n));
    }

    private void level(List<SettingRow> rows, int title, int min, int max, IntSupplier read, IntPredicate write) {
        int initial = read.getAsInt();
        if (initial < min || initial > max) return;
        rows.add(new SettingRow(text(title), arrows(initial), -1, false, false, (row, value) -> {
            row.setOnKeyListener((v, key, event) -> {
                if (key != KeyEvent.KEYCODE_DPAD_LEFT && key != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    int old = read.getAsInt();
                    if (old < min || old > max) return true;
                    int next = old + (key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    if (next >= min && next <= max) {
                        try {
                            if (!write.test(next)) unavailable();
                        } catch (SecurityException denied) {
                            unavailable();
                        }
                    }
                    value.setText(arrows(read.getAsInt()));
                }
                return true;
            });
            row.setOnClickListener(v -> Toast.makeText(activity, R.string.tv_adjust_hint, Toast.LENGTH_SHORT).show());
        }));
    }

    private static String arrows(int n) { return "‹   " + n + "   ›"; }

    private String state(boolean enabled) { return text(enabled ? R.string.radio_on : R.string.radio_off); }

    private void secure(List<SettingRow> rows, int title, String key, int fallback) {
        toggle(rows, title, () -> Settings.Secure.getInt(resolver, key, fallback) != 0,
                on -> Settings.Secure.putInt(resolver, key, on ? 1 : 0));
    }

    private void flag(List<SettingRow> rows, int title, String key, int fallback) {
        toggle(rows, title, () -> Settings.Global.getInt(resolver, key, fallback) != 0,
                on -> Settings.Global.putInt(resolver, key, on ? 1 : 0));
    }

    private void toggle(List<SettingRow> rows, int title, BooleanSupplier enabled, Predicate<Boolean> write) {
        rows.add(new SettingRow(text(title), state(enabled.getAsBoolean()), -1, false, false, (row, value) ->
                row.setOnClickListener(v -> {
                    try {
                        if (!write.test(!enabled.getAsBoolean())) unavailable();
                        value.setText(state(enabled.getAsBoolean()));
                    } catch (SecurityException denied) {
                        unavailable();
                    }
                })));
    }

    @SuppressLint("MissingPermission") // Legacy BLUETOOTH and BLUETOOTH_ADMIN through API 30.
    private void remotes(List<SettingRow> rows) {
        BluetoothManager manager = activity.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter != null && Build.VERSION.SDK_INT <= 30) {
            radio(rows, R.string.bluetooth_radio, adapter::isEnabled, on -> on ? adapter.enable() : adapter.disable());
            for (android.bluetooth.BluetoothDevice device : adapter.getBondedDevices()) {
                if (device.getName() != null) info(rows, R.string.tv_paired, device.getName());
            }
        }
        link(rows, R.string.tv_pair, new Intent("com.google.android.intent.action.CONNECT_INPUT"),
                new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
    }

    private void radio(List<SettingRow> rows, int title, BooleanSupplier read, Predicate<Boolean> write) {
        rows.add(new SettingRow(text(title), state(read.getAsBoolean()), -1, false, false, (row, value) ->
                row.setOnClickListener(v -> {
                    boolean target = !read.getAsBoolean();
                    new AlertDialog.Builder(activity).setTitle(title)
                            .setMessage(target ? R.string.radio_enable : R.string.tv_disconnect)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(target ? R.string.radio_enable : R.string.radio_disable, (dialog, button) -> {
                                try {
                                    if (!write.test(target)) unavailable();
                                    value.postDelayed(() -> value.setText(state(read.getAsBoolean())), 2000);
                                } catch (SecurityException denied) {
                                    unavailable();
                                }
                            }).show();
                })));
    }

    private void dreamSettings(List<SettingRow> rows) {
        link(rows, R.string.tv_dream, new Intent(Settings.ACTION_DREAM_SETTINGS),
                TvSettingsRoutes.tvPanel("device.display.daydream.DaydreamActivity"));
    }

    private void dreams(List<SettingRow> rows) {
        String key = "screensaver_components";
        String current = Settings.Secure.getString(resolver, key);
        List<String> names = new ArrayList<>();
        List<String> components = new ArrayList<>();
        int selected = -1;
        for (ResolveInfo service : packages.queryIntentServices(new Intent(DreamService.SERVICE_INTERFACE), 0)) {
            if (!"android.permission.BIND_DREAM_SERVICE".equals(service.serviceInfo.permission)
                    || !service.serviceInfo.exported) continue;
            ComponentName name = new ComponentName(service.serviceInfo.packageName, service.serviceInfo.name);
            if (current != null && name.equals(ComponentName.unflattenFromString(current.split(",", -1)[0]))) {
                selected = names.size();
            }
            names.add(service.loadLabel(packages).toString());
            components.add(name.flattenToString());
        }
        if (names.isEmpty()) {
            dreamSettings(rows);
            return;
        }
        picker(rows, R.string.tv_dream, names, selected, text(R.string.tv_missing),
                i -> Settings.Secure.putString(resolver, key, components.get(i)));
    }

    private void timeout(List<SettingRow> rows) {
        String key = Settings.System.SCREEN_OFF_TIMEOUT;
        int current = Settings.System.getInt(resolver, key, -1);
        int[] minutes = { 1, 2, 5, 10, 15, 30, 60 };
        List<String> labels = new ArrayList<>();
        int selected = -1;
        for (int n : minutes) {
            if (current == n * 60000) selected = labels.size();
            labels.add(activity.getString(R.string.tv_minutes, n));
        }
        picker(rows, R.string.tv_timeout, labels, selected, "—",
                i -> Settings.System.putInt(resolver, key, minutes[i] * 60000));
    }

    private void picker(List<SettingRow> rows, int title, List<String> labels, int selected,
                        String fallback, IntPredicate save) {
        String initial = selected < 0 ? fallback : labels.get(selected);
        rows.add(new SettingRow(text(title), initial, -1, true, false, (row, value) ->
                row.setOnClickListener(v -> {
                    List<SettingRow> choices = new ArrayList<>();
                    for (int i = 0; i < labels.size(); i++) {
                        int index = i;
                        choices.add(new SettingRow(labels.get(i), i == selected ? "✓" : "", -1, false, false,
                                (item, mark) -> item.setOnClickListener(clicked -> {
                                    try {
                                        if (save.test(index)) activity.goBack();
                                        else unavailable();
                                    } catch (SecurityException denied) {
                                        unavailable();
                                    }
                                })));
                    }
                    activity.showOptions(text(title), choices, selected);
                })));
    }
}
