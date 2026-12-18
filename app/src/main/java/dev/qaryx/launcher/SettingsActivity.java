package dev.qaryx.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SettingsActivity extends Activity {
    static final String EXTRA_PAGE = "page";

    private static final int SETTINGS = 0;
    static final int GENERAL = 1;
    static final int ACCOUNTS = 2;
    static final int VIDEO_AUDIO = 3;
    static final int SCREENSAVER = 4;
    static final int REMOTES = 7;
    static final int ACCESSIBILITY = 8;
    static final int APPS = 9;
    static final int NETWORK = 10;
    static final int SYSTEM = 11;
    private static final int BRIGHTNESS = 22;
    private static final int TOP_SHELF_MODE = 23;
    private static final int TOP_SHELF_REFRESH = 24;
    private static final int SYSTEM_WIFI = -10;
    private static final int SYSTEM_BLUETOOTH = -11;
    private static final int SYSTEM_DISPLAY = -12;
    private static final int SYSTEM_SOUND = -13;
    private static final int SYSTEM_APPS = -14;
    private static final int SYSTEM_ACCESSIBILITY = -15;
    private static final int SYSTEM_SETTINGS = -16;
    private static final int SYSTEM_DEVICE_INFO = -17;
    private static final int SYSTEM_HOME_APP = -18;
    private static final int SYSTEM_SCREENSAVER = -19;
    private static final int SYSTEM_ACCOUNTS = -20;
    private static final int REQUEST_WRITE_SETTINGS = 801;

    private final ArrayDeque<Integer> history = new ArrayDeque<>();
    private final Map<Integer, Integer> focusedRows = new HashMap<>();
    private static final int OPTIONS = 25;
    private List<SettingRow> options;
    private String optionsTitle;
    private TvControls tv;
    private boolean refreshOnReturn;
    private int page;
    private LinearLayout standardRoot;
    private LinearLayout standardRows;
    private ScrollView standardScroll;
    private TextView standardTitle;
    private TextView standardDescription;
    private boolean showingStandard;
    private boolean brightnessEditing;
    private boolean pendingBrightnessSave;
    private boolean brightnessSelectDown;
    private int brightnessInitialPercent;
    private int brightnessPending;
    private TextView brightnessPercent;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (TvSettingsRoutes.useTvMenu(this)) tv = new TvControls(this);
        // Only internal navigation accepts a page. The exported alias opens the root.
        page = getComponentName().getClassName().equals(SettingsActivity.class.getName())
                ? getIntent().getIntExtra(EXTRA_PAGE, SETTINGS) : SETTINGS;
        if (state != null) {
            page = state.getInt("page", page);
            if (page == OPTIONS) page = SETTINGS;
            brightnessEditing = state.getBoolean("brightnessEditing");
            pendingBrightnessSave = state.getBoolean("pendingBrightnessSave");
            brightnessInitialPercent = state.getInt("brightnessInitialPercent");
            brightnessPending = state.getInt("brightnessPending");
        }
        render();
        if (brightnessEditing) {
            standardDescription.setText(R.string.brightness_edit_hint);
            refreshBrightnessText();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (Settings.ACTION_SETTINGS.equals(intent.getAction())) {
            history.clear();
            page = SETTINGS;
            render();
        }
    }

    @Override protected void onPause() {
        refreshOnReturn = tv != null;
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (refreshOnReturn && !brightnessEditing) render();
        refreshOnReturn = false;
    }

    private void render() {
        if (standardRoot == null) createStandardPage();
        if (page == OPTIONS) standardTitle.setText(optionsTitle);
        else standardTitle.setText(titleForPage());
        standardDescription.setText(descriptionForPage());
        standardRows.removeAllViews();
        List<SettingRow> pageRows = rowsForPage();
        for (int index = 0; index < pageRows.size(); index++) {
            addSettingRow(standardRows, pageRows.get(index), index);
        }
        standardScroll.scrollTo(0, 0);
        if (!showingStandard) {
            setContentView(standardRoot);
            showingStandard = true;
        }

        int renderedPage = page;
        standardScroll.post(() -> {
            if (!showingStandard || page != renderedPage) return;
            int preferredIndex = focusedRows.getOrDefault(renderedPage, -1);
            View firstFocusable = null;
            for (int index = 0; index < standardRows.getChildCount(); index++) {
                View child = standardRows.getChildAt(index);
                if (!child.isFocusable()) continue;
                if (firstFocusable == null) firstFocusable = child;
                if (index == preferredIndex) {
                    child.requestFocus();
                    return;
                }
            }
            if (firstFocusable != null) firstFocusable.requestFocus();
        });
    }

    private void createStandardPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF101010);
        root.setPadding(dp(36), dp(14), dp(36), dp(16));

        FrameLayout top = new FrameLayout(this);
        TextView back = button(getString(R.string.settings_back));
        FrameLayout.LayoutParams backLayout = new FrameLayout.LayoutParams(-2, dp(42), Gravity.START | Gravity.CENTER_VERTICAL);
        top.addView(back, backLayout);
        back.setOnClickListener(view -> goBack());

        standardTitle = label("", 25, Color.WHITE, true);
        standardTitle.setGravity(Gravity.CENTER);
        top.addView(standardTitle, new FrameLayout.LayoutParams(-1, dp(52)));

        TextView control = button(getString(R.string.control_center));
        FrameLayout.LayoutParams controlLayout = new FrameLayout.LayoutParams(-2, dp(42), Gravity.END | Gravity.CENTER_VERTICAL);
        top.addView(control, controlLayout);
        control.setOnClickListener(view -> showControlCenter());
        root.addView(top, new LinearLayout.LayoutParams(-1, dp(58)));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(Gravity.CENTER);
        TextView emblem = label("TV", 68, 0xFF777777, true);
        emblem.setGravity(Gravity.CENTER);
        GradientDrawable emblemBackground = shape(0xFF282828, 24);
        emblemBackground.setStroke(dp(1), 0xFF3B3B3B);
        emblem.setBackground(emblemBackground);
        info.addView(emblem, new LinearLayout.LayoutParams(dp(220), dp(220)));
        standardDescription = label("", 14, 0xFFAAAAAA, false);
        standardDescription.setGravity(Gravity.CENTER);
        standardDescription.setPadding(dp(14), dp(18), dp(14), 0);
        info.addView(standardDescription, new LinearLayout.LayoutParams(-1, -2));
        content.addView(info, new LinearLayout.LayoutParams(0, -1, 1));

        standardScroll = new ScrollView(this);
        standardScroll.setFillViewport(true);
        standardRows = new LinearLayout(this);
        standardRows.setOrientation(LinearLayout.VERTICAL);
        standardRows.setPadding(dp(2), dp(2), dp(2), dp(8));
        standardScroll.addView(standardRows);
        content.addView(standardScroll, new LinearLayout.LayoutParams(dp(390), -1));
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        standardRoot = root;
    }

    private void addSettingRow(LinearLayout parent, SettingRow setting, int rowIndex) {
        if (setting.header) {
            TextView heading = label(setting.label, 14, 0xFF888888, true);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.setPadding(dp(12), dp(6), dp(8), 0);
            parent.addView(heading, new LinearLayout.LayoutParams(-1, dp(32)));
            return;
        }

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(setting.destination != -2);
        row.setFocusableInTouchMode(setting.destination != -2);
        row.setClickable(setting.destination != -2);
        row.setPadding(dp(14), 0, dp(12), 0);
        row.setBackground(selectionBackground());
        TextView name = label(setting.label, 14, Color.WHITE, false);
        name.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        row.addView(name, new LinearLayout.LayoutParams(0, -1, 1));
        TextView value = label(setting.value, 13, 0xFFAAAAAA, false);
        value.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        value.setMaxWidth(dp(190));
        if (!setting.value.isEmpty()) row.addView(value, new LinearLayout.LayoutParams(-2, -1));
        if (setting.chevron) {
            TextView chevron = label("›", 27, 0xFFAAAAAA, false);
            chevron.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams chevronLayout = new LinearLayout.LayoutParams(dp(28), -1);
            row.addView(chevron, chevronLayout);
        }
        int ownerPage = page;
        row.setOnFocusChangeListener((view, focused) -> {
            name.setTextColor(focused ? Color.BLACK : Color.WHITE);
            value.setTextColor(focused ? Color.BLACK : 0xFFAAAAAA);
            if (focused) focusedRows.put(ownerPage, rowIndex);
        });
        LinearLayout.LayoutParams rowLayout = new LinearLayout.LayoutParams(-1, dp(34));
        rowLayout.bottomMargin = dp(4);
        parent.addView(row, rowLayout);

        if (setting.control != null) {
            setting.control.bind(row, value);
            return;
        }
        if (setting.destination == BRIGHTNESS) brightnessPercent = value;
        if (setting.destination != -2) {
            row.setOnClickListener(view -> {
                if (setting.destination == BRIGHTNESS) {
                    if (brightnessEditing) saveBrightness();
                    else beginBrightnessEditing();
                } else if (setting.destination == TOP_SHELF_MODE) {
                    showTopShelfMode(value);
                } else if (setting.destination == TOP_SHELF_REFRESH) {
                    requestTopShelfChannels(view);
                } else if (isSystemSettingsDestination(setting.destination)) {
                    openSystemSettings(setting.destination);
                } else if (setting.destination >= 0) {
                    openPage(setting.destination);
                }
            });
        }
    }

    private void openSystemSettings(int destination) {
        boolean opened = switch (destination) {
            case SYSTEM_WIFI -> TvSettingsRoutes.wifi(this);
            case SYSTEM_BLUETOOTH -> TvSettingsRoutes.bluetooth(this);
            case SYSTEM_DISPLAY -> TvSettingsRoutes.display(this);
            case SYSTEM_SOUND -> TvSettingsRoutes.sound(this);
            default -> TvSettingsRoutes.open(this, new Intent(switch (destination) {
                case SYSTEM_APPS -> Settings.ACTION_APPLICATION_SETTINGS;
                case SYSTEM_ACCESSIBILITY -> Settings.ACTION_ACCESSIBILITY_SETTINGS;
                case SYSTEM_DEVICE_INFO -> Settings.ACTION_DEVICE_INFO_SETTINGS;
                case SYSTEM_HOME_APP -> Settings.ACTION_HOME_SETTINGS;
                case SYSTEM_SCREENSAVER -> Settings.ACTION_DREAM_SETTINGS;
                case SYSTEM_ACCOUNTS -> Settings.ACTION_SYNC_SETTINGS;
                default -> Settings.ACTION_SETTINGS;
            }));
        };
        if (!opened && !TvSettingsRoutes.system(this)) showNotice(R.string.settings_unavailable);
    }

    private boolean isSystemSettingsDestination(int destination) {
        return destination <= SYSTEM_WIFI && destination >= SYSTEM_ACCOUNTS;
    }

    private void beginBrightnessEditing() {
        brightnessInitialPercent = brightnessToPercent(getBrightness());
        brightnessPending = brightnessInitialPercent;
        brightnessEditing = true;
        standardDescription.setText(R.string.brightness_edit_hint);
        refreshBrightnessText();
    }

    private void finishBrightnessEditing() {
        pendingBrightnessSave = false;
        brightnessEditing = false;
        brightnessSelectDown = false;
        restoreBrightnessPreview();
        standardDescription.setText(descriptionForPage());
        brightnessPending = brightnessToPercent(getBrightness());
        refreshBrightnessText();
    }

    private int getBrightness() {
        try {
            return Math.max(1, Math.min(255,
                    Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS)));
        } catch (Settings.SettingNotFoundException exception) {
            return 1;
        }
    }

    private int brightnessToPercent(int raw) {
        return Math.max(1, Math.min(100, Math.round(1f + (raw - 1) * 99f / 254f)));
    }

    private int percentToBrightness(int percent) {
        return Math.max(1, Math.min(255, Math.round(1f + (percent - 1) * 254f / 99f)));
    }

    private void refreshBrightnessText() {
        if (brightnessPercent != null) {
            brightnessPercent.setText(getString(R.string.brightness_value, brightnessPending));
        }
    }

    private void previewBrightness() {
        WindowManager.LayoutParams attributes = getWindow().getAttributes();
        attributes.screenBrightness = brightnessPending / 100f;
        getWindow().setAttributes(attributes);
    }

    private void restoreBrightnessPreview() {
        WindowManager.LayoutParams attributes = getWindow().getAttributes();
        attributes.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(attributes);
    }

    private void saveBrightness() {
        if (brightnessPending == brightnessInitialPercent) {
            finishBrightnessEditing();
            return;
        }
        if (!Settings.System.canWrite(this)) {
            requestBrightnessPermission();
            return;
        }
        try {
            int originalMode = Settings.System.getInt(getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            boolean modeChanged = originalMode != Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL;
            if (modeChanged && !Settings.System.putInt(getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)) {
                showNotice(R.string.brightness_write_failed);
                return;
            }
            if (!Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS,
                    percentToBrightness(brightnessPending))) {
                if (modeChanged) Settings.System.putInt(getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE, originalMode);
                showNotice(R.string.brightness_write_failed);
                return;
            }
            finishBrightnessEditing();
        } catch (SecurityException exception) {
            showNotice(R.string.brightness_permission_hint);
        }
    }

    private void requestBrightnessPermission() {
        restoreBrightnessPreview();
        Intent permissions = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS);
        Intent appPermissions = new Intent(permissions).setData(Uri.fromParts("package", getPackageName(), null));
        for (Intent route : new Intent[]{appPermissions, permissions}) {
            try {
                pendingBrightnessSave = true;
                startActivityForResult(route, REQUEST_WRITE_SETTINGS);
                return;
            } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                pendingBrightnessSave = false;
            }
        }
        showNotice(R.string.brightness_permission_unavailable);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_WRITE_SETTINGS && pendingBrightnessSave) {
            pendingBrightnessSave = false;
            if (brightnessEditing && Settings.System.canWrite(this)) saveBrightness();
            else if (brightnessEditing) standardDescription.setText(R.string.brightness_permission_hint);
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("page", page);
        state.putBoolean("brightnessEditing", brightnessEditing);
        state.putBoolean("pendingBrightnessSave", pendingBrightnessSave);
        state.putInt("brightnessInitialPercent", brightnessInitialPercent);
        state.putInt("brightnessPending", brightnessPending);
    }

    private void showTopShelfMode(TextView value) {
        android.content.SharedPreferences home = getSharedPreferences("home", MODE_PRIVATE);
        TopShelfMode current = TopShelfMode.read(home);
        TopShelfMode[] modes = TopShelfMode.values();
        CharSequence[] labels = new CharSequence[modes.length];
        for (int i = 0; i < modes.length; i++) labels[i] = getText(modes[i].label);
        new AlertDialog.Builder(this).setTitle(R.string.shelf_mode)
                .setSingleChoiceItems(labels, current.ordinal(), (dialog, position) -> {
                    TopShelfMode selected = modes[position];
                    selected.save(home);
                    value.setText(selected.label);
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void requestTopShelfChannels(View row) {
        android.content.Context app = getApplicationContext();
        String dock = getSharedPreferences("home", MODE_PRIVATE).getString("dock_order", "");
        row.setEnabled(false);
        new Thread(() -> {
            Set<String> packages = new HashSet<>();
            int requested = 0;
            for (String key : dock.split("\n")) {
                android.content.ComponentName tile = android.content.ComponentName.unflattenFromString(key);
                if (tile == null || !packages.add(tile.getPackageName())) continue;
                Intent init = new Intent(android.media.tv.TvContract.ACTION_INITIALIZE_PROGRAMS)
                        .setPackage(tile.getPackageName());
                for (android.content.pm.ResolveInfo receiver : app.getPackageManager().queryBroadcastReceivers(init, 0)) {
                    android.content.pm.ActivityInfo info = receiver.activityInfo;
                    if (info == null || !info.exported || (info.permission != null
                            && app.checkSelfPermission(info.permission) != android.content.pm.PackageManager.PERMISSION_GRANTED)) {
                        continue;
                    }
                    try {
                        app.sendBroadcast(new Intent(init).setComponent(
                                new android.content.ComponentName(info.packageName, info.name)));
                        requested++;
                    } catch (SecurityException unavailable) {
                        // Firmware can restrict the initialization broadcast to the system.
                    }
                }
            }
            boolean sent = requested > 0;
            runOnUiThread(() -> {
                row.setEnabled(true);
                if (!isFinishing() && !isDestroyed()) {
                    android.widget.Toast.makeText(this, sent ? R.string.shelf_refresh_sent
                            : R.string.shelf_refresh_unavailable, android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        }, "qaryx-shelf-refresh").start();
    }

    private List<SettingRow> rowsForPage() {
        if (page == OPTIONS) return options;
        int array = arrayForPage();
        String[] encodedRows = getResources().getStringArray(array);
        List<SettingRow> rows = new ArrayList<>(encodedRows.length + 1);
        if (page == APPS) {
            TopShelfMode mode = TopShelfMode.read(getSharedPreferences("home", MODE_PRIVATE));
            rows.add(new SettingRow(getString(R.string.shelf_mode), getString(mode.label), TOP_SHELF_MODE, true, false));
            rows.add(new SettingRow(getString(R.string.shelf_refresh), "", TOP_SHELF_REFRESH, false, false));
        }
        if (tv != null && page != SETTINGS) {
            tv.populate(page, rows);
            return rows;
        }
        for (String encoded : encodedRows) {
            String[] parts = encoded.split("\\|", -1);
            if (parts[0].startsWith("#")) {
                rows.add(SettingRow.header(parts[0].substring(1)));
            } else {
                int destination = parts.length > 2 ? Integer.parseInt(parts[2]) : -1;
                String value = parts.length > 1 ? parts[1] : "";
                if (destination == BRIGHTNESS) {
                    rows.add(new SettingRow(parts[0],
                            getString(R.string.brightness_value, brightnessToPercent(getBrightness())),
                            destination, false, false));
                    continue;
                }
                boolean chevron = destination >= 0
                        || destination != -2 && parts.length > 2
                        || destination != -2 && !value.isEmpty();
                rows.add(new SettingRow(parts[0], value, destination, chevron, false));
            }
        }
        return rows;
    }

    private int arrayForPage() {
        switch (page) {
            case GENERAL: return R.array.settings_general;
            case ACCOUNTS: return R.array.settings_accounts;
            case VIDEO_AUDIO: return R.array.settings_video_audio;
            case SCREENSAVER: return R.array.settings_screensaver;
            case REMOTES: return R.array.settings_remotes;
            case ACCESSIBILITY: return R.array.settings_accessibility;
            case APPS: return R.array.settings_apps;
            case NETWORK: return R.array.settings_network;
            case SYSTEM: return R.array.settings_system;
            default: return R.array.settings_menu;
        }
    }

    private int titleForPage() {
        switch (page) {
            case GENERAL: return R.string.page_general;
            case ACCOUNTS: return R.string.page_accounts;
            case VIDEO_AUDIO: return R.string.page_video_audio;
            case SCREENSAVER: return R.string.page_screensaver;
            case REMOTES: return R.string.page_remotes;
            case ACCESSIBILITY: return R.string.page_accessibility;
            case APPS: return R.string.page_apps;
            case NETWORK: return R.string.page_network;
            case SYSTEM: return R.string.page_system;
            default: return R.string.page_settings;
        }
    }

    private int descriptionForPage() {
        if (tv != null) return page == VIDEO_AUDIO ? R.string.tv_adjust_hint : R.string.settings_hint;
        switch (page) {
            case ACCOUNTS: return R.string.accounts_hint;
            case VIDEO_AUDIO: return R.string.video_audio_hint;
            case SCREENSAVER: return R.string.screensaver_hint;
            default: return R.string.settings_hint;
        }
    }

    void showOptions(String title, List<SettingRow> items, int selected) {
        optionsTitle = title;
        options = items;
        focusedRows.put(OPTIONS, selected);
        openPage(OPTIONS);
    }

    private void openPage(int target) {
        history.push(page);
        page = target;
        render();
    }

    void goBack() {
        if (history.isEmpty()) {
            finish();
            return;
        }
        page = history.pop();
        render();
    }

    private void showControlCenter() {
        ControlCenterDialog.show(this, new ControlCenterDialog.Listener() {
            @Override public void onHome(float screenX) {
                finish();
            }

            @Override public void onOpenPage(int target) {
                if (target == SETTINGS) {
                    history.clear();
                    page = SETTINGS;
                    render();
                } else if (target != page) {
                    if (page == OPTIONS) goBack();
                    if (page != target) openPage(target);
                }
            }


        });
    }



    private void showNotice(int message) {
        new AlertDialog.Builder(this)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Override public void onBackPressed() {
        if (brightnessEditing) finishBrightnessEditing();
        else goBack();
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (brightnessEditing) {
            int key = event.getKeyCode();
            if (key == android.view.KeyEvent.KEYCODE_DPAD_UP
                    || key == android.view.KeyEvent.KEYCODE_DPAD_DOWN) return true;
            if (key == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                    || key == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                    int delta = key == android.view.KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                    int next = Math.max(1, Math.min(100, brightnessPending + delta));
                    if (next != brightnessPending) {
                        brightnessPending = next;
                        refreshBrightnessText();
                        previewBrightness();
                    }
                }
                return true;
            }
            if (key == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                    || key == android.view.KeyEvent.KEYCODE_ENTER
                    || key == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                    brightnessSelectDown = true;
                    return true;
                }
                if (event.getAction() == android.view.KeyEvent.ACTION_UP && brightnessSelectDown) {
                    brightnessSelectDown = false;
                    saveBrightness();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private TextView button(String text) {
        TextView view = label(text, 15, Color.WHITE, false);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), 0, dp(12), 0);
        view.setBackground(selectionBackground());
        view.setFocusable(true);
        view.setClickable(true);
        view.setOnFocusChangeListener((focusedView, focused) ->
                view.setTextColor(focused ? Color.BLACK : Color.WHITE));
        return view;
    }

    private TextView label(String text, int size, int color, boolean medium) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setMaxLines(2);
        view.setEllipsize(android.text.TextUtils.TruncateAt.END);
        view.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return view;
    }

    private StateListDrawable selectionBackground() {
        StateListDrawable states = new StateListDrawable();
        GradientDrawable focused = shape(Color.WHITE, 16);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{}, shape(0xFF292C2B, 16));
        return states;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    static final class SettingRow {
        final TvControls.Control control;
        final String label;
        final String value;
        final int destination;
        final boolean chevron;
        final boolean header;

        SettingRow(String label, String value, int destination, boolean chevron, boolean header) {
            this(label, value, destination, chevron, header, null);
        }

        SettingRow(String label, String value, int destination, boolean chevron, boolean header,
                   TvControls.Control control) {
            this.control = control;
            this.label = label;
            this.value = value;
            this.destination = destination;
            this.chevron = chevron;
            this.header = header;
        }

        static SettingRow header(String label) {
            return new SettingRow(label, "", -1, false, true);
        }
    }
}
