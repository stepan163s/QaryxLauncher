package dev.qaryx.launcher;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.os.Build;
import android.provider.Settings;

final class TvSettingsRoutes {

    private TvSettingsRoutes() { }

    static boolean useTvMenu(Activity activity) {
        return activity.getResources().getBoolean(R.bool.tv_integration)
                || (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK)
                    == Configuration.UI_MODE_TYPE_TELEVISION
                || activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK);
    }

    // Resolve only the requested section. Pin the target so a Settings alias
    // (including Qaryx itself) cannot redirect a fallback back into this menu.
    static Intent available(Activity activity, Intent... candidates) {
        for (Intent candidate : candidates) {
            if (candidate == null) continue;
            for (ResolveInfo match : activity.getPackageManager().queryIntentActivities(
                    candidate, PackageManager.MATCH_DEFAULT_ONLY)) {
                ActivityInfo info = match.activityInfo;
                if (info == null || !info.exported || !info.enabled
                        || activity.getPackageName().equals(info.packageName)
                        || info.name.endsWith(".EmptyStubActivity")) continue;
                if (!Intent.ACTION_MAIN.equals(candidate.getAction())
                        && (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0) continue;
                if (info.permission != null && activity.checkSelfPermission(info.permission)
                        != PackageManager.PERMISSION_GRANTED) continue;
                return new Intent(candidate).setClassName(info.packageName, info.name);
            }
        }
        return null;
    }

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
        if (activity.getResources().getBoolean(R.bool.tv_integration)) {
            return open(activity, new Intent(activity, SettingsActivity.class));
        }
        return open(activity, new Intent(Settings.ACTION_SETTINGS));
    }

    static Intent timerPanel() {
        return tvPanel("partnercustomizer.timer.TimerActivity");
    }

    static Intent tvPanel(String name) {
        return new Intent().setClassName("com.android.tv.settings", "com.android.tv.settings." + name);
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
