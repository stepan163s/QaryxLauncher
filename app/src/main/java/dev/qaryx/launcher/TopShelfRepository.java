package dev.qaryx.launcher;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;
import android.util.Log;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Reads recommendations already published by Android TV apps. It never invents content. */
final class TopShelfRepository {
    private static final String TAG = "QaryxTopShelf";
    static final class Shelf {
        final List<Section> sections = new ArrayList<>();

        boolean sameContent(Shelf other) {
            if (other == null || sections.size() != other.sections.size()) return false;
            for (int i = 0; i < sections.size(); i++) {
                Section left = sections.get(i);
                Section right = other.sections.get(i);
                if (left.watchNext != right.watchNext || !left.title.equals(right.title)
                        || left.cards.size() != right.cards.size()) return false;
                for (int j = 0; j < left.cards.size(); j++) {
                    if (!left.cards.get(j).sameContent(right.cards.get(j))) return false;
                }
            }
            return true;
        }
    }

    static final class Section {
        final String title;
        final List<Card> cards;
        final boolean watchNext;

        Section(String title, List<Card> cards, boolean watchNext) {
            this.title = title;
            this.cards = cards;
            this.watchNext = watchNext;
        }
    }

    private static void addSection(Map<String, Shelf> shelves, String packageName, Section section) {
        shelves.computeIfAbsent(packageName, key -> new Shelf()).sections.add(section);
    }

    static final class Card {
        final String title;
        final String description;
        final Uri poster;
        final String intentUri;
        final String packageName;
        final long lastEngagement;

        final float artRatio;

        Card(String title, String description, Uri poster, String intentUri, String packageName,
             long lastEngagement, float artRatio) {
            this.title = title;
            this.description = description;
            this.poster = poster;
            this.intentUri = intentUri;
            this.packageName = packageName;
            this.lastEngagement = lastEngagement;
            this.artRatio = artRatio;
        }

        boolean sameContent(Card other) {
            return title.equals(other.title) && intentUri.equals(other.intentUri) && artRatio == other.artRatio
                    && Objects.equals(description, other.description) && Objects.equals(poster, other.poster);
        }
    }

    private static final String[] CHANNEL_COLUMNS = {
            TvContract.Channels._ID,
            TvContract.Channels.COLUMN_PACKAGE_NAME,
            TvContract.Channels.COLUMN_DISPLAY_NAME
    };
    private static final String[] PROGRAM_COLUMNS = {
            TvContract.PreviewPrograms._ID,
            TvContract.PreviewPrograms.COLUMN_TITLE,
            TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION,
            TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI,
            TvContract.PreviewPrograms.COLUMN_THUMBNAIL_URI,
            TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
            TvContract.PreviewPrograms.COLUMN_THUMBNAIL_ASPECT_RATIO,
            TvContract.PreviewPrograms.COLUMN_INTENT_URI
    };
    private static final String[] WATCH_NEXT_COLUMNS = {
            TvContract.WatchNextPrograms._ID,
            TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME,
            TvContract.WatchNextPrograms.COLUMN_TITLE,
            TvContract.WatchNextPrograms.COLUMN_SHORT_DESCRIPTION,
            TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI,
            TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_URI,
            TvContract.WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
            TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_ASPECT_RATIO,
            TvContract.WatchNextPrograms.COLUMN_INTENT_URI,
            TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS,
            TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE
    };

    private static Cursor queryPrograms(ContentResolver resolver, Uri uri, String[] columns,
                                        String posterRatio, String thumbnailRatio) {
        try {
            return resolver.query(uri, columns, null, null, null);
        } catch (IllegalArgumentException unsupportedProjection) {
            // Some OEM providers omit the optional aspect ratio columns.
            List<String> compatible = new ArrayList<>(java.util.Arrays.asList(columns));
            compatible.remove(posterRatio);
            compatible.remove(thumbnailRatio);
            return resolver.query(uri, compatible.toArray(new String[0]), null, null, null);
        }
    }

    private static void trace(String message) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, message);
    }

    private TopShelfRepository() { }

    static Map<String, Shelf> load(Context context) {
        ContentResolver resolver = context.getContentResolver();
        Map<Long, String[]> channels = new LinkedHashMap<>();
        Map<String, Shelf> result = new LinkedHashMap<>();
        try (Cursor cursor = resolver.query(TvContract.Channels.CONTENT_URI,
                CHANNEL_COLUMNS, null, null, null)) {
            if (cursor != null) {
                int idColumn = cursor.getColumnIndex(TvContract.Channels._ID);
                int packageColumn = cursor.getColumnIndex(TvContract.Channels.COLUMN_PACKAGE_NAME);
                int nameColumn = cursor.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NAME);
                while (cursor.moveToNext()) {
                    long id = cursor.getLong(idColumn);
                    channels.put(id, new String[]{cursor.getString(packageColumn), cursor.getString(nameColumn)});
                }
            }
        } catch (RuntimeException unavailable) {
            trace("Channel query rejected: " + unavailable.getClass().getSimpleName());
        }
        trace("Visible channels: " + channels.size());

        for (Map.Entry<Long, String[]> channel : channels.entrySet()) {
            String packageName = channel.getValue()[0];
            if (packageName == null || packageName.isEmpty()) continue;
            Uri programs = TvContract.buildPreviewProgramsUriForChannel(channel.getKey());
            // TvProvider's strict projection map rejects COLUMN_WEIGHT as a sort key
            // on common Android TV builds. Keep its native row order instead.
            try (Cursor cursor = queryPrograms(resolver, programs, PROGRAM_COLUMNS,
                    TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
                    TvContract.PreviewPrograms.COLUMN_THUMBNAIL_ASPECT_RATIO)) {
                if (cursor == null) continue;
                int titleColumn = cursor.getColumnIndex(TvContract.PreviewPrograms.COLUMN_TITLE);
                int descriptionColumn = cursor.getColumnIndex(TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION);
                int posterColumn = cursor.getColumnIndex(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI);
                int thumbnailColumn = cursor.getColumnIndex(TvContract.PreviewPrograms.COLUMN_THUMBNAIL_URI);
                int posterRatioColumn = cursor.getColumnIndex(TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO);
                int thumbnailRatioColumn = cursor.getColumnIndex(TvContract.PreviewPrograms.COLUMN_THUMBNAIL_ASPECT_RATIO);
                int intentColumn = cursor.getColumnIndex(TvContract.PreviewPrograms.COLUMN_INTENT_URI);
                List<Card> cards = new ArrayList<>(6);
                while (cursor.moveToNext() && cards.size() < 12) {
                    String title = cursor.getString(titleColumn);
                    String intent = cursor.getString(intentColumn);
                    if (title == null || title.trim().isEmpty() || intent == null || intent.isEmpty()) continue;
                    String poster = cursor.getString(posterColumn);
                    boolean thumbnail = poster == null || poster.isEmpty();
                    if (thumbnail) poster = cursor.getString(thumbnailColumn);
                    Uri posterUri = poster == null || poster.isEmpty() ? null : Uri.parse(poster);
                    String description = cursor.getString(descriptionColumn);
                    cards.add(new Card(title, description, posterUri, intent, packageName, 0L,
                            artRatio(cursor, thumbnail, posterRatioColumn, thumbnailRatioColumn)));
                }
                String title = channel.getValue()[1];
                boolean watching = isContinueChannel(title);
                if (Log.isLoggable(TAG, Log.DEBUG)) {
                    trace(packageName + " preview rows=" + cursor.getCount() + " usable=" + cards.size()
                            + " resume=" + watching);
                }
                if (!cards.isEmpty()) {
                    addSection(result, packageName, new Section(title == null ? "" : title, cards, watching));
                }
            } catch (RuntimeException unavailable) {
                trace(packageName + " preview query rejected: " + unavailable.getClass().getSimpleName());
            }
        }
        loadWatchNext(resolver, result);
        for (Shelf shelf : result.values()) {
            shelf.sections.sort((left, right) -> Boolean.compare(right.watchNext, left.watchNext));
        }
        return result;
    }

    private static boolean isContinueChannel(String title) {
        if (title == null) return false;
        String name = title.trim().toLowerCase(java.util.Locale.ROOT);
        // Some TV apps publish a resume row as a preview channel instead of Watch Next.
        return name.startsWith("продолжить просмотр") || name.startsWith("продолжить смотреть")
                || name.startsWith("продолжение следует") || name.equals("continued")
                || name.startsWith("continue watching") || name.startsWith("resume watching");
    }

    private static float artRatio(Cursor cursor, boolean thumbnail, int posterColumn, int thumbnailColumn) {
        int column = thumbnail ? thumbnailColumn : posterColumn;
        if (column >= 0 && !cursor.isNull(column)) {
            switch (cursor.getInt(column)) {
                case TvContract.PreviewPrograms.ASPECT_RATIO_16_9: return 16f / 9;
                case TvContract.PreviewPrograms.ASPECT_RATIO_3_2: return 3f / 2;
                case TvContract.PreviewPrograms.ASPECT_RATIO_4_3: return 4f / 3;
                case TvContract.PreviewPrograms.ASPECT_RATIO_1_1: return 1f;
                case TvContract.PreviewPrograms.ASPECT_RATIO_2_3: return 2f / 3;
                default: break;
            }
        }
        return thumbnail ? 16f / 9 : 2f / 3;
    }

    private static void loadWatchNext(ContentResolver resolver, Map<String, Shelf> result) {
        try (Cursor cursor = queryPrograms(resolver, TvContract.WatchNextPrograms.CONTENT_URI,
                WATCH_NEXT_COLUMNS, TvContract.WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
                TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_ASPECT_RATIO)) {
            if (cursor == null) return;
            trace("Visible Watch Next rows: " + cursor.getCount());
            int packageColumn = cursor.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME);
            int titleColumn = cursor.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_TITLE);
            int descriptionColumn = cursor.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_SHORT_DESCRIPTION);
            int posterColumn = cursor.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI);
            int thumbnailColumn = cursor.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_URI);
            int posterRatioColumn = cursor.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO);
            int thumbnailRatioColumn = cursor.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_THUMBNAIL_ASPECT_RATIO);
            int intentColumn = cursor.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_INTENT_URI);
            int engagementColumn = cursor.getColumnIndex(
                    TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS);
            int typeColumn = cursor.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE);
            if (packageColumn < 0 || titleColumn < 0 || intentColumn < 0) return;

            Map<String, List<Card>> cardsByPackage = new LinkedHashMap<>();
            while (cursor.moveToNext()) {
                String packageName = cursor.getString(packageColumn);
                String title = cursor.getString(titleColumn);
                String intent = cursor.getString(intentColumn);
                if (packageName == null || packageName.isEmpty()
                        || title == null || title.trim().isEmpty()
                        || intent == null || intent.isEmpty()) continue;
                if (typeColumn >= 0) {
                    int type = cursor.getInt(typeColumn);
                    if (type != TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE
                            && type != TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT) continue;
                }
                List<Card> cards = cardsByPackage.get(packageName);
                if (cards == null) {
                    cards = new ArrayList<>(4);
                    cardsByPackage.put(packageName, cards);
                }
                String poster = posterColumn < 0 ? null : cursor.getString(posterColumn);
                boolean thumbnail = poster == null || poster.isEmpty();
                if (thumbnail && thumbnailColumn >= 0) {
                    poster = cursor.getString(thumbnailColumn);
                }
                Uri posterUri = poster == null || poster.isEmpty() ? null : Uri.parse(poster);
                String description = descriptionColumn < 0 ? null : cursor.getString(descriptionColumn);
                long engagement = engagementColumn < 0 ? 0L : cursor.getLong(engagementColumn);
                cards.add(new Card(title, description, posterUri, intent, packageName, engagement,
                        artRatio(cursor, thumbnail, posterRatioColumn, thumbnailRatioColumn)));
            }
            for (Map.Entry<String, List<Card>> entry : cardsByPackage.entrySet()) {
                List<Card> cards = entry.getValue();
                cards.sort((left, right) -> Long.compare(right.lastEngagement, left.lastEngagement));
                addSection(result, entry.getKey(), new Section("", cards.subList(0, Math.min(12, cards.size())), true));
            }
        } catch (RuntimeException unavailable) {
            trace("Watch Next query rejected: " + unavailable.getClass().getSimpleName());
        }
    }
}
