package dev.qaryx.launcher;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.text.Collator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class AppCatalog {
    static final class Entry {
        final ResolveInfo info;
        final ComponentName component;
        final String key;
        final String label;
        final boolean tv;
        android.graphics.drawable.Drawable icon;
        android.graphics.drawable.Drawable banner;
        volatile boolean artworkLoaded;

        Entry(PackageManager pm, ResolveInfo info, boolean tv) {
            this.info = info;
            this.tv = tv;
            component = new ComponentName(info.activityInfo.packageName, info.activityInfo.name);
            key = component.flattenToShortString();
            CharSequence name = info.loadLabel(pm);
            label = name == null || name.length() == 0 ? component.getPackageName() : name.toString();
        }

        // Catalog worker only; publish both drawables before notifying the adapter.
        void loadArtwork(PackageManager pm) {
            if (artworkLoaded) return;
            icon = info.loadIcon(pm);
            banner = info.activityInfo.loadBanner(pm);
            artworkLoaded = true;
        }
    }

    static List<Entry> load(PackageManager pm, String ownPackage, boolean television,
                            List<Entry> previous, Set<String> changedPackages) {
        Map<String, Entry> reusable = new java.util.HashMap<>();
        for (Entry entry : previous) {
            if (!changedPackages.contains(entry.component.getPackageName())) reusable.put(entry.key, entry);
        }
        Map<String, Entry> apps = new LinkedHashMap<>();
        String first = television ? Intent.CATEGORY_LEANBACK_LAUNCHER : Intent.CATEGORY_LAUNCHER;
        String second = television ? Intent.CATEGORY_LAUNCHER : Intent.CATEGORY_LEANBACK_LAUNCHER;
        collect(pm, apps, reusable, ownPackage, first);
        collect(pm, apps, reusable, ownPackage, second);
        Collator collator = Collator.getInstance();
        List<Entry> result = new ArrayList<>(apps.values());
        result.sort((left, right) -> {
            int order = collator.compare(left.label, right.label);
            return order == 0 ? left.key.compareTo(right.key) : order;
        });
        return result;
    }

    private static void collect(PackageManager pm, Map<String, Entry> apps, Map<String, Entry> reusable,
                                String ownPackage, String category) {
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
        for (ResolveInfo info : pm.queryIntentActivities(query, 0)) {
            String name = info.activityInfo.packageName;
            if (!name.equals(ownPackage) && info.activityInfo.exported && !apps.containsKey(name)) {
                boolean tv = Intent.CATEGORY_LEANBACK_LAUNCHER.equals(category);
                ComponentName component = new ComponentName(name, info.activityInfo.name);
                Entry cached = reusable.get(component.flattenToShortString());
                apps.put(name, cached != null && cached.tv == tv ? cached : new Entry(pm, info, tv));
            }
        }
    }
}
