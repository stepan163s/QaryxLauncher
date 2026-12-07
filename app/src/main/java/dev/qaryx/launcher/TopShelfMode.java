package dev.qaryx.launcher;

import android.content.SharedPreferences;

enum TopShelfMode {
    CONTINUE(R.string.shelf_only_continue),
    RECOMMENDATIONS(R.string.shelf_only_recommendations),
    ALL(R.string.shelf_all);

    private static final String PREFERENCE = "top_shelf_mode";
    final int label;

    TopShelfMode(int label) {
        this.label = label;
    }

    static TopShelfMode read(SharedPreferences preferences) {
        String saved = preferences.getString(PREFERENCE, ALL.name());
        for (TopShelfMode mode : values()) if (mode.name().equals(saved)) return mode;
        return ALL;
    }

    void save(SharedPreferences preferences) {
        preferences.edit().putString(PREFERENCE, name()).apply();
    }

    boolean includes(TopShelfRepository.Section section) {
        return this == ALL || (this == CONTINUE && section.watchNext)
                || (this == RECOMMENDATIONS && !section.watchNext);
    }
}
