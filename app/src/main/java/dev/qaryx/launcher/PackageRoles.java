package dev.qaryx.launcher;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

final class PackageRoles {
    private static final Set<String> SERVICES = new HashSet<>(Arrays.asList(
            "youtube", "lampa", "лампа", "кинопоиск", "kinopoisk", "ivi", "иви", "окко", "okko",
            "wink", "kion", "премьер", "premier", "start", "more.tv", "amediateka", "рутуб",
            "rutube", "смотрёшка", "megogo", "мтс тв"));
    static boolean media(String pkg, String label) {
        return pkg.equals("top.rootu.lampa") || pkg.equals("com.google.android.youtube.tv") || pkg.equals("com.google.android.youtube.tv.morphe")
                || pkg.equals("ru.mts.mtstv") || SERVICES.contains(label.trim().toLowerCase(Locale.ROOT));
    }

    static boolean utility(String pkg, String label) {
        return pkg.startsWith("com.android.") || pkg.startsWith("com.droidlogic.")
                || Arrays.asList("aptoide tv", "aerial views", "calendar", "календарь", "contacts",
                "контакты", "play store", "музыка", "файлы", "file manager", "browser", "браузер",
                "live tv", "display sink").contains(label.trim().toLowerCase(Locale.ROOT));
    }
}
