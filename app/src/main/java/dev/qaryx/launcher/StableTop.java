package dev.qaryx.launcher;

import java.util.List;
import java.util.function.ToLongFunction;

final class StableTop {
    static <T> void add(List<T> items, int limit, ToLongFunction<T> time, T item) {
        int position = items.size();
        long value = time.applyAsLong(item);
        while (position > 0 && value > time.applyAsLong(items.get(position - 1))) position--;
        if (position == limit) return;
        if (items.size() == limit) items.remove(limit - 1);
        items.add(position, item);
    }
}
