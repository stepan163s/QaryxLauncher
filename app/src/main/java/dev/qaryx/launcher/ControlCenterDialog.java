package dev.qaryx.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.app.SearchManager;
import android.provider.Settings;
import android.widget.Toast;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import java.util.ArrayList;
import java.util.List;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

final class ControlCenterDialog {
    private static final int SHORTCUT_SIZE_DP = 55;
    static final int POWER_CORNER_DP = 16;
    static final int POWER_HEIGHT_DP = 112;
    interface Listener {
        void onHome(float screenX);
        void onOpenPage(int page);
        default void onThemeChanged(boolean dark) { }
    }

    private final Activity activity;
    private final Listener listener;
    private GlassRenderer glass;
    private final FrameLayout host;
    private final List<TextView> glassTiles = new ArrayList<>();
    private Dialog dialog;
    private FrameLayout overlay;
    private LinearLayout panel;
    private FrameLayout panelHost;
    private android.view.TextureView panelGlass;
    private View dim;
    private ControlTile theme;
    private int opening;
    private TextView power;
    private View previousFocus;

    private ControlCenterDialog(Activity activity, FrameLayout host, Listener listener) {
        this.activity = activity;
        this.host = host;
        this.listener = listener;
    }

    static void show(Activity activity, Listener listener) {
        new ControlCenterDialog(activity, null, listener).show();
    }

    static ControlCenterDialog create(Activity activity, FrameLayout host, Listener listener) {
        return new ControlCenterDialog(activity, host, listener);
    }

    void show() {
        if (isShowing()) return;
        previousFocus = activity.getCurrentFocus();
        HomeActivity home = activity instanceof HomeActivity ? (HomeActivity) activity : null;
        glass = home == null ? null : home.glassSurface();
        if (host != null) {
            if (overlay == null) createOverlay();
            int generation = ++opening;
            if (glass != null && panelGlass == null) {
                panelGlass = glass.createControlTexture(activity);
                panelGlass.setAlpha(.82f);
                panelHost.addView(panelGlass, 0, new FrameLayout.LayoutParams(-1, -1));
                for (TextView tile : glassTiles) {
                    tile.setBackground(selectionBackground(tileRadius(((ControlTile) tile).action), true));
                }
            }
            panelHost.setAlpha(.01f);
            panel.setAlpha(0f);
            dim.setAlpha(0f);
            panelHost.setTranslationX(0f);
            panelHost.setTranslationY(0f);
            overlay.setVisibility(View.VISIBLE);
            panelHost.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    panelHost.getViewTreeObserver().removeOnPreDrawListener(this);
                    if (generation == opening && isShowing()) prepareGlass(generation);
                    return true;
                }
            });
            return;
        }
        if (dialog == null) createDialog();
        Window window = dialog.getWindow();
        dialog.show();
        if (window != null) window.setLayout(dp(260), WindowManager.LayoutParams.WRAP_CONTENT);
        animatePanel();
    }

    void dismiss() {
        dismiss(true);
    }

    private void dismiss(boolean restorePreviousFocus) {
        if (overlay != null && overlay.getVisibility() == View.VISIBLE) {
            opening++;
            overlay.setVisibility(View.GONE);
            dim.animate().cancel();
            panelHost.animate().cancel();
            if (glass != null) glass.clearControls();
            if (restorePreviousFocus && activity.hasWindowFocus()
                    && previousFocus != null && previousFocus.isShown()) {
                previousFocus.requestFocus();
            }
        } else if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    boolean isShowing() {
        return overlay != null ? overlay.getVisibility() == View.VISIBLE
                : dialog != null && dialog.isShowing();
    }

    private void animatePanel() {
        updateThemeButton();
        View animated = panelHost == null ? panel : panelHost;
        animated.animate().cancel();
        animated.setTranslationX(dp(8));
        animated.setTranslationY(dp(-3));
        animated.setAlpha(0f);
        if (panelHost != null) panel.setAlpha(1f);
        if (dim != null) {
            dim.animate().cancel();
            dim.animate().alpha(1f).setDuration(155).start();
        }
        animated.animate().translationX(0).translationY(0).alpha(1f).setDuration(155)
                .setInterpolator(new DecelerateInterpolator()).start();
        power.requestFocus();
    }

    private int tileRadius(int action) {
        if (action == -1) return POWER_CORNER_DP;
        return action >= 4 ? (SHORTCUT_SIZE_DP + 1) / 2 : 21;
    }

    private void updateThemeButton() {
        if (theme == null) return;
        boolean dark = activity.getSharedPreferences("home", Activity.MODE_PRIVATE)
                .getBoolean(HomeActivity.DARK_SHELF, true);
        theme.setActivated(dark);
        theme.setContentDescription(activity.getText(dark ? R.string.dark_theme_on : R.string.dark_theme_off));
        theme.invalidate();
    }

    private void createDialog() {
        Dialog dialog = new Dialog(activity);
        LinearLayout panel = createPanel();
        dialog.setContentView(panel);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams params = window.getAttributes();
            params.width = dp(260);
            params.height = WindowManager.LayoutParams.WRAP_CONTENT;
            params.gravity = Gravity.END | Gravity.TOP;
            params.x = dp(26);
            params.y = dp(79);
            params.dimAmount = 0.27f;
            window.setAttributes(params);
        }
        this.dialog = dialog;
        this.panel = panel;
    }

    private void createOverlay() {
        overlay = new FrameLayout(activity);
        overlay.setVisibility(View.GONE);
        dim = new View(activity);
        dim.setBackgroundColor(0x45000000);
        dim.setOnClickListener(view -> dismiss());
        overlay.addView(dim, new FrameLayout.LayoutParams(-1, -1));
        panel = createPanel();
        panelHost = new FrameLayout(activity);
        panelHost.setClipChildren(false);
        panelHost.addView(panel, new FrameLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams panelLayout = new FrameLayout.LayoutParams(dp(260), -2,
                Gravity.END | Gravity.TOP);
        panelLayout.topMargin = dp(79);
        panelLayout.rightMargin = dp(26);
        overlay.addView(panelHost, panelLayout);
        host.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
    }

    private LinearLayout createPanel() {
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(5), 0, dp(5), dp(5));
        String[] controls = activity.getResources().getStringArray(R.array.control_center_items);
        LinearLayout primary = new LinearLayout(activity);
        primary.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams primaryLayout = new LinearLayout.LayoutParams(-1, dp(POWER_HEIGHT_DP));
        primaryLayout.topMargin = dp(12);
        panel.addView(primary, primaryLayout);
        TextView power = controlTile(activity.getString(R.string.power_off), -1, -1);
        power.setTextSize(15);
        primary.addView(power, new LinearLayout.LayoutParams(0, -1, 1));
        this.power = power;
        LinearLayout status = new LinearLayout(activity);
        status.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams statusLayout = new LinearLayout.LayoutParams(0, -1, 1);
        statusLayout.setMarginStart(dp(8));
        primary.addView(status, statusLayout);
        status.addView(controlTile(controls[0], 0, dp(58)),
                new LinearLayout.LayoutParams(-1, 0, 1));
        TextView bluetooth = controlTile(controls[1], 1, dp(58));
        LinearLayout.LayoutParams bluetoothLayout = new LinearLayout.LayoutParams(-1, 0, 1);
        bluetoothLayout.topMargin = dp(8);
        status.addView(bluetooth, bluetoothLayout);

        addControlPair(panel, controls, 2, 3);
        LinearLayout footer = new LinearLayout(activity);
        LinearLayout.LayoutParams footerLayout = new LinearLayout.LayoutParams(-1, dp(SHORTCUT_SIZE_DP));
        footerLayout.topMargin = dp(8);
        panel.addView(footer, footerLayout);
        addShortcut(footer, controls[4], 4);
        addShortcut(footer, activity.getString(R.string.settings), 5);
        addShortcut(footer, activity.getString(R.string.profile), 6);
        addShortcut(footer, controls[7], 7);
        return panel;
    }

    private void prepareGlass(int generation) {
        if (glass == null) {
            animatePanel();
            return;
        }
        int[] origin = new int[2];
        int[] position = new int[2];
        host.getLocationOnScreen(origin);
        panelHost.getLocationOnScreen(position);
        int left = position[0] - origin[0], top = position[1] - origin[1];
        Rect area = new Rect(left, top, left + panelHost.getWidth(), top + panelHost.getHeight());
        List<Rect> bounds = new ArrayList<>(glassTiles.size());
        for (TextView tile : glassTiles) {
            tile.getLocationOnScreen(position);
            int x = position[0] - origin[0], y = position[1] - origin[1];
            bounds.add(new Rect(x, y, x + tile.getWidth(), y + tile.getHeight()));
        }
        glass.setControlBounds(host.getWidth(), host.getHeight(), area, bounds, () -> {
            if (generation == opening && isShowing()) animatePanel();
        });
    }

    private void addControlPair(LinearLayout panel, String[] controls, int left, int right) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLayout = new LinearLayout.LayoutParams(-1, dp(54));
        rowLayout.topMargin = dp(8);
        panel.addView(row, rowLayout);
        row.addView(controlTile(controls[left], left, dp(54)),
                new LinearLayout.LayoutParams(0, -1, 1));
        TextView second = controlTile(controls[right], right, dp(54));
        LinearLayout.LayoutParams secondLayout = new LinearLayout.LayoutParams(0, -1, 1);
        secondLayout.setMarginStart(dp(8));
        row.addView(second, secondLayout);
    }

    private void addShortcut(LinearLayout row, String name, int action) {
        if (row.getChildCount() > 0) {
            row.addView(new android.widget.Space(activity), new LinearLayout.LayoutParams(0, 1, 1));
        }
        TextView view = controlTile(name, action, SHORTCUT_SIZE_DP);
        view.setContentDescription(name);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(dp(SHORTCUT_SIZE_DP), dp(SHORTCUT_SIZE_DP));
        row.addView(view, layout);
    }

    private TextView controlTile(String text, int action, int height) {
        boolean screensaver = action == 3 && TvSettingsRoutes.useTvMenu(activity)
                && TvSettingsRoutes.available(activity, TvSettingsRoutes.timerPanel()) == null;
        if (screensaver) text = activity.getString(R.string.page_screensaver);
        TextView item = button(text, action);
        item.setContentDescription(text.replace('\n', ' '));
        if (height > 0) item.setMinHeight(height);
        item.setOnClickListener(view -> {
            if (action == 4) {
                android.content.SharedPreferences prefs = activity.getSharedPreferences("home", Activity.MODE_PRIVATE);
                boolean dark = !prefs.getBoolean(HomeActivity.DARK_SHELF, true);
                prefs.edit().putBoolean(HomeActivity.DARK_SHELF, dark).apply();
                updateThemeButton();
                listener.onThemeChanged(dark);
                return;
            }
            dismiss();
            boolean integrated = TvSettingsRoutes.useTvMenu(activity);
            switch (action) {
                case -1:
                    showUnavailable(R.string.tv_power_remote);
                    break;
                case 0:
                    if (integrated) listener.onOpenPage(SettingsActivity.NETWORK);
                    else openWifi();
                    break;
                case 1:
                    if (integrated) listener.onOpenPage(SettingsActivity.REMOTES);
                    else openBluetooth();
                    break;
                case 2: openVolume(); break;
                case 3:
                    if (screensaver) listener.onOpenPage(SettingsActivity.SCREENSAVER);
                    else if (!TvSettingsRoutes.open(activity, TvSettingsRoutes.timerPanel())) {
                        showUnavailable(R.string.tv_sleep_timer_unavailable);
                    }
                    break;
                case 5:
                    listener.onOpenPage(0);
                    break;
                case 6:
                    if (integrated) listener.onOpenPage(SettingsActivity.ACCOUNTS);
                    else openSystemSettings(Settings.ACTION_SYNC_SETTINGS);
                    break;
                case 7: openSystemSettings(SearchManager.INTENT_ACTION_GLOBAL_SEARCH); break;
            }
        });
        return item;
    }

    private void showUnavailable(int message) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
    }

    private void openSystemSettings(String action) {
        if (!TvSettingsRoutes.open(activity, new Intent(action)) && !TvSettingsRoutes.system(activity)) {
            showUnavailable(R.string.settings_unavailable);
        }
    }

    private boolean openWifiSettings() {
        return TvSettingsRoutes.wifi(activity) || TvSettingsRoutes.system(activity);
    }

    private boolean openBluetoothSettings() {
        return TvSettingsRoutes.bluetooth(activity) || TvSettingsRoutes.system(activity);
    }

    private void openWifi() {
        if (android.os.Build.VERSION.SDK_INT <= 28) {
            android.net.wifi.WifiManager wifi = activity.getApplicationContext()
                    .getSystemService(android.net.wifi.WifiManager.class);
            if (wifi != null && showRadioDialog(R.string.wifi_radio, wifi::isWifiEnabled, wifi::setWifiEnabled,
                    this::openWifiSettings)) return;
        }
        if (!openWifiSettings()) showUnavailable(R.string.settings_unavailable);
    }

    @android.annotation.SuppressLint("MissingPermission") // The legacy permissions apply through API 30.
    private void openBluetooth() {
        if (android.os.Build.VERSION.SDK_INT <= 30) {
            android.bluetooth.BluetoothManager manager = activity.getSystemService(android.bluetooth.BluetoothManager.class);
            android.bluetooth.BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (adapter != null && showRadioDialog(R.string.bluetooth_radio, adapter::isEnabled,
                    enabled -> enabled ? adapter.enable() : adapter.disable(),
                    this::openBluetoothSettings)) return;
        }
        if (!openBluetoothSettings()) showUnavailable(R.string.settings_unavailable);
    }

    private boolean showRadioDialog(int title, java.util.function.BooleanSupplier enabled,
                                    java.util.function.Predicate<Boolean> change,
                                    java.util.function.BooleanSupplier openSettings) {
        try {
            boolean current = enabled.getAsBoolean();
            new android.app.AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setMessage(current ? R.string.radio_on : R.string.radio_off)
                    .setPositiveButton(current ? R.string.radio_disable : R.string.radio_enable, (dialog, button) -> {
                        try {
                            if (RadioTarget.apply(!current, enabled, change)) return;
                        } catch (SecurityException unavailable) {
                            // Fall back to the device's network or accessory screen.
                        }
                        if (!openSettings.getAsBoolean()) showUnavailable(R.string.settings_unavailable);
                    })
                    .setNeutralButton(R.string.radio_settings, (dialog, button) -> {
                        if (!openSettings.getAsBoolean()) showUnavailable(R.string.settings_unavailable);
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        } catch (SecurityException unavailable) {
            return false;
        }
    }

    private void openVolume() {
        android.media.AudioManager audio = activity.getSystemService(android.media.AudioManager.class);
        if (audio == null || audio.isVolumeFixed()) {
            if (!TvSettingsRoutes.sound(activity)) showUnavailable(R.string.settings_unavailable);
            return;
        }
        try {
            showVolumeDialog(audio);
        } catch (RuntimeException unavailable) {
            if (!TvSettingsRoutes.sound(activity)) showUnavailable(R.string.settings_unavailable);
        }
    }

    private void showVolumeDialog(android.media.AudioManager audio) {
        int stream = android.media.AudioManager.STREAM_MUSIC;
        int min = android.os.Build.VERSION.SDK_INT >= 28 ? audio.getStreamMinVolume(stream) : 0;
        int max = audio.getStreamMaxVolume(stream);
        android.widget.SeekBar volume = new android.widget.SeekBar(activity);
        volume.setMin(min);
        volume.setMax(max);
        volume.setKeyProgressIncrement(Math.max(1, (max - min) / 20));
        volume.setContentDescription(activity.getString(R.string.media_volume));
        volume.setProgress(audio.getStreamVolume(stream));
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(12), dp(20), dp(8));
        content.addView(volume, new LinearLayout.LayoutParams(-1, -2));
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(activity)
                .setTitle(R.string.media_volume)
                .setView(content)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.media_mute, null)
                .create();
        volume.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                try {
                    audio.setStreamVolume(stream, value, 0);
                    bar.setProgress(audio.getStreamVolume(stream));
                    updateMuteLabel(dialog, audio, stream);
                } catch (SecurityException unavailable) {
                    dialog.dismiss();
                    if (!TvSettingsRoutes.sound(activity)) showUnavailable(R.string.settings_unavailable);
                }
            }

            @Override public void onStartTrackingTouch(android.widget.SeekBar bar) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar bar) { }
        });
        dialog.show();
        updateMuteLabel(dialog, audio, stream);
        dialog.getButton(Dialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            try {
                audio.adjustStreamVolume(stream, android.media.AudioManager.ADJUST_TOGGLE_MUTE, 0);
                volume.setProgress(audio.getStreamVolume(stream));
                updateMuteLabel(dialog, audio, stream);
            } catch (SecurityException unavailable) {
                dialog.dismiss();
                if (!TvSettingsRoutes.sound(activity)) showUnavailable(R.string.settings_unavailable);
            }
        });
        volume.requestFocus();
    }

    private void updateMuteLabel(android.app.AlertDialog dialog, android.media.AudioManager audio, int stream) {
        dialog.getButton(Dialog.BUTTON_NEUTRAL).setText(
                audio.isStreamMute(stream) ? R.string.media_unmute : R.string.media_mute);
    }

    private TextView button(String text, int action) {
        TextView view = new ControlTile(action);
        view.setText(action < 0 ? text : "");
        if (action >= 0 && action < 4) ((ControlTile) view).setLabel(text);
        view.setTextSize(action == 3 ? 13 : 14);
        view.setMaxLines(2);
        view.setTextColor(Color.WHITE);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setEllipsize(android.text.TextUtils.TruncateAt.END);
        view.setGravity(Gravity.CENTER_VERTICAL | (action == -1 ? Gravity.CENTER_HORIZONTAL : Gravity.START));
        if (action == -1) view.setPadding(dp(6), dp(64), dp(6), 0);
        view.setBackground(selectionBackground(tileRadius(action), glass != null));
        glassTiles.add(view);
        if (action == 4) theme = (ControlTile) view;
        view.setFocusable(true);
        view.setOnFocusChangeListener((focusedView, focused) -> {
            view.setTextColor(focused ? 0xFF14232B : Color.WHITE);
            view.invalidate();
            if (!focused && host != null && overlay != null) {
                overlay.postOnAnimation(() -> {
                    if (isShowing() && !containsView(overlay, activity.getCurrentFocus())) {
                        int[] location = new int[2];
                        focusedView.getLocationOnScreen(location);
                        float exitX = location[0] + focusedView.getWidth() * .5f;
                        dismiss(false);
                        listener.onHome(exitX);
                    }
                });
            }
        });
        return view;
    }

    private boolean containsView(View root, View candidate) {
        if (candidate == null) return false;
        if (candidate == root) return true;
        ViewParent parent = candidate.getParent();
        while (parent != null) {
            if (parent == root) return true;
            parent = parent.getParent();
        }
        return false;
    }

    private final class ControlTile extends TextView {
        private final Drawable icon;
        private final Drawable lightThemeIcon;
        private final int action;
        private String label = "";

        ControlTile(int action) {
            super(activity);
            this.action = action;
            int resource = switch (action) {
                case -1 -> R.drawable.ic_control_power;
                case 0 -> R.drawable.ic_control_wifi;
                case 1 -> R.drawable.ic_control_bluetooth;
                case 2 -> R.drawable.ic_audio;
                case 3 -> R.drawable.ic_control_timer;
                case 4 -> R.drawable.ic_control_moon;
                case 5 -> R.drawable.ic_control_settings;
                case 6 -> R.drawable.ic_control_person;
                case 7 -> R.drawable.ic_control_search;
                default -> throw new IllegalArgumentException("Unknown control");
            };
            icon = activity.getDrawable(resource).mutate();
            lightThemeIcon = action == 4 ? activity.getDrawable(R.drawable.ic_control_sun).mutate() : null;
        }

        void setLabel(String text) {
            label = text;
        }

        @Override protected void onDraw(Canvas canvas) {
            if (action < 0 || action >= 4) super.onDraw(canvas);
            int size = dp(action == -1 ? 46 : 21);
            int x;
            int y;
            if (action >= 0 && action < 4) {
                getPaint().setColor(isFocused() ? 0xFF14232B : Color.WHITE);
                android.graphics.Paint.FontMetrics metrics = getPaint().getFontMetrics();
                String[] lines = label.split("\\n", -1);
                float labelWidth = 0;
                for (String line : lines) labelWidth = Math.max(labelWidth, getPaint().measureText(line));
                float lineHeight = getLineHeight();
                float textHeight = lineHeight * lines.length;
                float groupWidth = size + dp(8) + labelWidth;
                float groupHeight = Math.max(size, textHeight);
                float groupLeft = (getWidth() - groupWidth) * .5f;
                float groupTop = (getHeight() - groupHeight) * .5f;
                x = Math.round(groupLeft);
                y = Math.round(groupTop + (groupHeight - size) * .5f);
                float baseline = groupTop + (groupHeight - textHeight) * .5f - metrics.ascent;
                for (String line : lines) {
                    canvas.drawText(line, groupLeft + size + dp(8), baseline, getPaint());
                    baseline += lineHeight;
                }
            } else {
                x = action == -1 || action >= 4 ? (getWidth() - size) / 2 : dp(9);
                y = action == -1 ? dp(17) : (getHeight() - size) / 2;
            }
            Drawable artwork = lightThemeIcon != null && !isActivated() ? lightThemeIcon : icon;
            artwork.setTint(isFocused() ? 0xFF14232B : action == 0 ? 0xFF7CD9FF : Color.WHITE);
            artwork.setBounds(x, y, x + size, y + size);
            artwork.draw(canvas);
        }
    }

    private StateListDrawable selectionBackground(int radius, boolean nativeGlass) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, shape(0xFFF0F7F6, radius));
        GradientDrawable normal = shape(nativeGlass ? Color.TRANSPARENT : 0x29233C4C, radius);
        if (!nativeGlass) normal.setStroke(dp(1), 0x54B3D8E8);
        states.addState(new int[]{}, normal);
        return states;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
