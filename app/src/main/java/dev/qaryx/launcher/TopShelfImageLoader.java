package dev.qaryx.launcher;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;
import android.view.View;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;

/** Small asynchronous image loader for TV preview art. */
final class TopShelfImageLoader {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16));
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private static final Map<String, Request> WAITING = new HashMap<>();

    private static final class Target {
        final String key;
        final WeakReference<ImageView> image;
        final WeakReference<View> fallback;
        final java.util.function.Consumer<Boolean> completion;

        Target(String key, ImageView image, View fallback, java.util.function.Consumer<Boolean> completion) {
            this.key = key;
            this.completion = completion;
            this.image = new WeakReference<>(image);
            this.fallback = new WeakReference<>(fallback);
        }
    }

    private static final class Request implements Runnable {
        final Context context;
        final Uri uri;
        final String key;
        final java.util.function.BiFunction<Context, Uri, Bitmap> reader;
        final List<Target> targets = new ArrayList<>();

        Request(Context context, Uri uri, java.util.function.BiFunction<Context, Uri, Bitmap> reader) {
            this.context = context.getApplicationContext();
            this.uri = uri;
            this.reader = reader;
            this.key = uri.toString();
        }

        private Bitmap readBitmap() {
            try {
                return reader.apply(context, uri);
            } catch (RuntimeException unavailable) {
                return null;
            }
        }

        @Override public void run() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            Bitmap bitmap = readBitmap();
            if (bitmap != null) bitmap.prepareToDraw();
            List<Target> completed;
            synchronized (WAITING) {
                WAITING.remove(key);
                if (bitmap != null) CACHE.put(key, bitmap);
                completed = new ArrayList<>(targets);
            }
            MAIN.post(() -> {
                for (Target target : completed) {
                    ImageView image = target.image.get();
                    if (image != null && target == image.getTag()) {
                        display(image, target.fallback.get(), bitmap, bitmap != null && image.isShown());
                        target.completion.accept(bitmap != null);
                    }
                }
            });
        }
    }

    private TopShelfImageLoader() { }

    static void load(Context context, Uri uri, ImageView image, View fallback, java.util.function.Consumer<Boolean> completion) {
        load(context, uri, image, fallback, completion, TopShelfImageLoader::decode);
    }

    static void load(Context context, Uri uri, ImageView image, View fallback,
                     java.util.function.Consumer<Boolean> completion,
                     java.util.function.BiFunction<Context, Uri, Bitmap> reader) {
        cancel(image);
        if (uri == null) {
            fallback.setVisibility(View.VISIBLE);
            return;
        }
        String key = uri.toString();
        Target target = new Target(key, image, fallback, completion);
        image.setTag(target);
        synchronized (WAITING) {
            Bitmap cached = CACHE.get(key);
            if (cached != null) {
                display(image, fallback, cached, false);
                completion.accept(true);
                return;
            }
            Request request = WAITING.get(key);
            if (request != null) {
                request.targets.add(target);
                return;
            }
            request = new Request(context, uri, reader);
            request.targets.add(target);
            WAITING.put(key, request);
            try {
                WORKER.execute(request);
            } catch (RejectedExecutionException fullQueue) {
                WAITING.remove(key);
                display(image, fallback, null, false);
                completion.accept(false);
            }
        }
    }

    static void cancel(ImageView image) {
        if (!(image.getTag() instanceof Target)) return;
        String key = ((Target) image.getTag()).key;
        image.setTag(null);
        image.animate().cancel();
        synchronized (WAITING) {
            Request request = WAITING.get(key);
            if (request == null) return;
            request.targets.removeIf(target -> target.image.get() == null || target.image.get() == image);
            if (request.targets.isEmpty() && WORKER.remove(request)) WAITING.remove(key);
        }
    }

    private static void display(ImageView image, View fallback, Bitmap bitmap, boolean animate) {
        if (fallback != null) fallback.setVisibility(bitmap == null ? View.VISIBLE : View.INVISIBLE);
        if (bitmap == null) return;
        image.setAlpha(animate ? 0f : 1f);
        image.setImageBitmap(bitmap);
        if (animate) image.animate().alpha(1f).setDuration(150).start();
    }

    private static Bitmap decode(Context context, Uri uri) {
        byte[] bytes = read(context.getContentResolver(), uri);
        if (bytes == null || bytes.length == 0) return null;

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inSampleSize = 1;
        float scale = Math.min(832f / bounds.outWidth, 540f / bounds.outHeight);
        while (scale * options.inSampleSize <= .5f) options.inSampleSize *= 2;
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null || (bitmap.getWidth() <= 832 && bitmap.getHeight() <= 540)) return bitmap;
        Bitmap resized = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bounds.outWidth * scale)),
                Math.max(1, Math.round(bounds.outHeight * scale)), true);
        if (resized != bitmap) bitmap.recycle();
        return resized;
    }

    private static byte[] read(ContentResolver resolver, Uri uri) {
        URLConnection connection = null;
        try {
            String scheme = uri.getScheme();
            if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                connection = new URL(uri.toString()).openConnection();
                connection.setConnectTimeout(2500);
                connection.setReadTimeout(3000);
                connection.setUseCaches(true);
                if (connection instanceof HttpURLConnection
                        && ((HttpURLConnection) connection).getResponseCode() >= 400) return null;
                try (InputStream stream = connection.getInputStream()) {
                    return readImageBytes(stream);
                }
            }
            if ("content".equals(scheme) || "android.resource".equals(scheme)) {
                try (InputStream stream = resolver.openInputStream(uri)) {
                    return stream == null ? null : readImageBytes(stream);
                }
            }
            return null;
        } catch (Exception unavailable) {
            return null;
        } finally {
            if (connection instanceof HttpURLConnection) {
                ((HttpURLConnection) connection).disconnect();
            }
        }
    }

    private static byte[] readImageBytes(InputStream stream) throws java.io.IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int count;
        while ((count = stream.read(buffer)) != -1) {
            if (output.size() + count > MAX_BYTES) return null;
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }
}
