package dev.qaryx.launcher;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class AppFolders {
    static final class Folder {
        String name;
        boolean utilities;
        final List<String> members = new ArrayList<>();

        Folder(String name) {
            this.name = name;
        }
    }

    final List<Folder> folders = new ArrayList<>();
    private final SharedPreferences preferences;

    AppFolders(SharedPreferences preferences) {
        this.preferences = preferences;
        try {
            JSONArray saved = new JSONArray(preferences.getString("app_folders", "[]"));
            for (int i = 0; i < saved.length(); i++) {
                JSONObject record = saved.getJSONObject(i);
                Folder folder = new Folder(record.getString("name"));
                folder.utilities = record.optBoolean("utilities");
                JSONArray members = record.getJSONArray("members");
                for (int j = 0; j < members.length(); j++) folder.members.add(members.getString(j));
                if (!folder.members.isEmpty()) folders.add(folder);
            }
        } catch (org.json.JSONException invalidPreferences) {
            folders.clear();
        }
    }

    Folder containing(String key) {
        for (Folder folder : folders) if (folder.members.contains(key)) return folder;
        return null;
    }

    void save() {
        JSONArray records = new JSONArray();
        for (Folder folder : folders) {
            JSONObject record = new JSONObject();
            try {
                record.put("name", folder.name);
                if (folder.utilities) record.put("utilities", true);
                record.put("members", new JSONArray(folder.members));
            } catch (org.json.JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
            records.put(record);
        }
        preferences.edit().putString("app_folders", records.toString()).apply();
    }
}
