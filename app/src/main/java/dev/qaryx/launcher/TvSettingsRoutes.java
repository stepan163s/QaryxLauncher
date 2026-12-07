package dev.qaryx.launcher;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;

final class TvSettingsRoutes {

    private TvSettingsRoutes() { }

    static boolean open(Activity activity, Intent... routes) {
        for (Intent route : routes) {
            try {
                activity.startActivity(route);
                return true;
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                // TV firmware can omit or restrict individual Settings activities.
            }
        }
        return false;
    }

    static boolean system(Activity activity) {
        return open(activity, new Intent(Settings.ACTION_SETTINGS));
    }

    static boolean wifi(Activity activity) {
        if (Build.VERSION.SDK_INT >= 29
                && open(activity, new Intent(Settings.Panel.ACTION_WIFI))) return true;
        return open(activity, new Intent(Settings.ACTION_WIFI_SETTINGS),
                new Intent(Settings.ACTION_WIRELESS_SETTINGS));
    }

    static boolean bluetooth(Activity activity) {
        return open(activity, new Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                new Intent("com.google.android.intent.action.CONNECT_INPUT"));
    }

    static boolean display(Activity activity) {
        return open(activity, new Intent(Settings.ACTION_DISPLAY_SETTINGS));
    }

    static boolean sound(Activity activity) {
        if (Build.VERSION.SDK_INT >= 29
                && open(activity, new Intent(Settings.Panel.ACTION_VOLUME))) return true;
        return open(activity, new Intent(Settings.ACTION_SOUND_SETTINGS));
    }

}
