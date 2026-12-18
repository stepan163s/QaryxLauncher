package dev.qaryx.launcher;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

public final class HomeChecks extends Instrumentation {
    private boolean checkTvSettings;

    @Override public void onCreate(Bundle args) {
        checkTvSettings = args != null && Boolean.parseBoolean(args.getString("tvSettings"));
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        try {
            if (checkTvSettings) {
                settingsPages(report);
                finish(Activity.RESULT_OK, report);
                return;
            }
            posters();
            surface();
            shelfModes();
            failedSurface(false);
            runOnMainSync(home::finish);
            waitForIdleSync();
            launchHome();
            failedSurface(true);
            report.putString("stream", "Poster retries, surface recreation, shelf modes, themes and EGL fallback passed");
            finish(Activity.RESULT_OK, report);
        } catch (Throwable failure) {
            report.putString("stream", android.util.Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, report);
        }
    }

    // Exercise the ordinary APK on a TV image without granting privileged permissions.
    private void settingsPages(Bundle report) {
        StringBuilder result = new StringBuilder();
        for (int page : new int[]{SettingsActivity.GENERAL, SettingsActivity.ACCOUNTS,
                SettingsActivity.VIDEO_AUDIO, SettingsActivity.SCREENSAVER, SettingsActivity.REMOTES,
                SettingsActivity.ACCESSIBILITY, SettingsActivity.APPS, SettingsActivity.NETWORK,
                SettingsActivity.SYSTEM}) {
            Intent intent = new Intent(getTargetContext(), SettingsActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(SettingsActivity.EXTRA_PAGE, page);
            SettingsActivity screen = (SettingsActivity) startActivitySync(intent);
            waitForIdleSync();
            try {
                require(TvSettingsRoutes.useTvMenu(screen), "TV not detected");
                java.util.List<SettingsActivity.SettingRow> rows = new java.util.ArrayList<>();
                runOnMainSync(() -> new TvControls(screen).populate(page, rows));
                require(rows.stream().anyMatch(row -> row.control != null), "No action on page " + page);
                result.append("\n").append(page);
                for (SettingsActivity.SettingRow row : rows) {
                    if (row.control == null) continue;
                    if (page != SettingsActivity.APPS) result.append(" / ").append(row.label);
                    for (int blocked : new int[]{R.string.tv_backlight, R.string.tv_brightness,
                            R.string.tv_cec, R.string.tv_auto_time, R.string.tv_high_contrast}) {
                        require(!row.label.equals(screen.getString(blocked)), "Unexpected control " + row.label);
                    }
                }
                Intent system = TvSettingsRoutes.available(screen, new Intent(android.provider.Settings.ACTION_SETTINGS));
                require(system != null && !system.getComponent().getPackageName().equals(screen.getPackageName()),
                        "Missing external settings route");
                require(TvSettingsRoutes.available(screen, new Intent("dev.qaryx.MISSING_PANEL")) == null,
                        "Nonexistent panel was exposed");
            } finally {
                runOnMainSync(screen::finish);
                waitForIdleSync();
            }
        }
        report.putString("stream", result.toString());
    }

    private static void require(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }

    private final class Delivery {
        final CountDownLatch delivered = new CountDownLatch(1);
        boolean success;
        ImageView image;

        Delivery(int id, BiFunction<Context, Uri, Bitmap> reader) {
            runOnMainSync(() -> {
                Context context = getTargetContext();
                image = new ImageView(context);
                TopShelfImageLoader.load(context, Uri.parse("content://fixture/" + id),
                        image, new ImageView(context), ok -> {
                            success = ok;
                            delivered.countDown();
                        }, reader);
            });
        }

        boolean result() throws InterruptedException {
            require(delivered.await(6, TimeUnit.SECONDS), "Poster callback missing");
            return success;
        }
    }

    private void posters() throws Exception {
        Bitmap poster = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
        AtomicInteger reads = new AtomicInteger();
        BiFunction<Context, Uri, Bitmap> transientFailure =
                (ctx, uri) -> reads.incrementAndGet() == 1 ? null : poster;
        require(!new Delivery(1, transientFailure).result(), "First read should fail");
        require(new Delivery(1, transientFailure).result(), "Retry after read failure");

        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch occupied = new CountDownLatch(2);
        Delivery[] busy = new Delivery[18];
        try {
            for (int i = 0; i < busy.length; i++) {
                busy[i] = new Delivery(10 + i, (ctx, uri) -> {
                    occupied.countDown();
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                    return poster;
                });
                if (i == 1) require(occupied.await(4, TimeUnit.SECONDS), "Workers did not start");
            }
            require(!new Delivery(100, (ctx, uri) -> poster).result(), "Full queue should reject");
        } finally {
            release.countDown();
        }
        for (Delivery item : busy) require(item.result(), "Queued read failed");
        require(new Delivery(100, (ctx, uri) -> poster).result(), "Retry after queue drained");
    }

    private HomeActivity home;
    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private boolean ready() {
        AtomicBoolean result = new AtomicBoolean();
        runOnMainSync(() -> {
            try {
                result.set((boolean) field(home, "glassDrawn"));
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        });
        return result.get();
    }

    private void awaitReady() {
        long end = SystemClock.uptimeMillis() + 20000;
        while (!ready() && SystemClock.uptimeMillis() < end) SystemClock.sleep(50);
        require(ready(), "Dock did not present a frame");
    }

    private void launchHome() {
        Intent launch = new Intent(getTargetContext(), HomeActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        home = (HomeActivity) startActivitySync(launch);
        awaitReady();
    }

    private void surface() throws Exception {
        launchHome();
        TextureView texture = (TextureView) field(home, "dockGlass");
        ViewGroup parent = (ViewGroup) texture.getParent();
        android.graphics.SurfaceTexture old = texture.getSurfaceTexture();
        runOnMainSync(() -> parent.removeView(texture));
        require(!ready(), "Detached surface still ready");
        AtomicBoolean staleReady = new AtomicBoolean();
        runOnMainSync(() -> {
            parent.addView(texture, 0);
            texture.getSurfaceTextureListener().onSurfaceTextureUpdated(old);
            try {
                staleReady.set((boolean) field(home, "glassDrawn"));
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        });
        require(!staleReady.get(), "Old surface hid fallback");
        awaitReady();
        require(old != texture.getSurfaceTexture(), "Surface was not replaced");
    }

    private void shelfModes() throws Exception {
        TopShelfRepository.Card card = new TopShelfRepository.Card("Episode", "", null,
                "https://example.org/", "fixture", 1, 1);
        TopShelfRepository.Shelf shelf = new TopShelfRepository.Shelf();
        shelf.sections.add(new TopShelfRepository.Section("", java.util.Collections.singletonList(card), true));
        java.lang.reflect.Method render = HomeActivity.class.getDeclaredMethod("renderTopShelfCards",
                TopShelfRepository.Shelf.class);
        render.setAccessible(true);
        Field theme = HomeActivity.class.getDeclaredField("darkShelf");
        Field mode = HomeActivity.class.getDeclaredField("topShelfMode");
        theme.setAccessible(true);
        mode.setAccessible(true);
        TopShelfRepository.Shelf longRow = new TopShelfRepository.Shelf();
        longRow.sections.add(new TopShelfRepository.Section("", java.util.Collections.nCopies(40, card), true));
        AtomicBoolean reused = new AtomicBoolean();
        runOnMainSync(() -> {
            try {
                mode.set(home, TopShelfMode.ALL);
                render.invoke(home, longRow);
                ViewGroup cards = (ViewGroup) field(home, "topShelfCards");
                android.view.View first = cards.getChildAt(0);
                int initial = cards.getChildCount();
                render.invoke(home, (Object) null);
                render.invoke(home, longRow);
                ViewGroup restored = (ViewGroup) field(home, "topShelfCards");
                reused.set(initial > 0 && initial < 40 && restored.getChildAt(0) == first);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        });
        require(reused.get(), "Returning to the dock rebuilt the first screen of posters");
        for (boolean dark : new boolean[]{true, false}) {
            for (TopShelfMode selected : TopShelfMode.values()) {
                AtomicBoolean passed = new AtomicBoolean();
                runOnMainSync(() -> {
                    try {
                        theme.setBoolean(home, dark);
                        mode.set(home, selected);
                        render.invoke(home, shelf);
                        ViewGroup cards = (ViewGroup) field(home, "topShelfCards");
                        int count = selected == TopShelfMode.RECOMMENDATIONS ? 0 : 1;
                        int color = count == 0 ? 0 : dark ? 0xff202124 : 0xffe0e2e9;
                        android.view.View first = cards.getChildAt(0);
                        render.invoke(home, shelf);
                        passed.set(cards.getChildCount() == count && first == cards.getChildAt(0)
                                && (int) field(home, "backdropColor") == color);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
                require(passed.get(), "Shelf mode " + selected + ", dark=" + dark);
            }
        }
    }

    private void failedSurface(boolean swap) throws Exception {
        Object renderer = field(home, "glassRenderer");
        android.os.Handler handler = (android.os.Handler) field(renderer, "renderHandler");
        Object slot = field(renderer, "dock");
        android.opengl.EGLDisplay display = (android.opengl.EGLDisplay) field(renderer, "display");
        Field current = renderer.getClass().getDeclaredField("currentSurface");
        current.setAccessible(true);
        CountDownLatch invalidated = new CountDownLatch(1);
        handler.post(() -> {
            try {
                if (swap) {
                    // Keep GL draws valid but give the next swap a destroyed window.
                    android.opengl.EGLSurface scratch = android.opengl.EGL14.eglCreatePbufferSurface(display,
                            (android.opengl.EGLConfig) field(renderer, "eglConfig"), new int[]{
                            android.opengl.EGL14.EGL_WIDTH, 8, android.opengl.EGL14.EGL_HEIGHT, 8,
                            android.opengl.EGL14.EGL_NONE}, 0);
                    android.opengl.EGL14.eglMakeCurrent(display, scratch, scratch,
                            (android.opengl.EGLContext) field(renderer, "eglContext"));
                    // EGL defers destruction while the pbuffer is current.
                    android.opengl.EGL14.eglDestroySurface(display, scratch);
                } else {
                    android.opengl.EGL14.eglMakeCurrent(display, android.opengl.EGL14.EGL_NO_SURFACE,
                            android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT);
                    current.set(renderer, android.opengl.EGL14.EGL_NO_SURFACE);
                }
                android.opengl.EGL14.eglDestroySurface(display, (android.opengl.EGLSurface) field(slot, "surface"));
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            } finally {
                invalidated.countDown();
            }
        });
        require(invalidated.await(2, TimeUnit.SECONDS), "Could not invalidate EGL window");
        runOnMainSync(() -> ((GlassRenderer) renderer).setDockBounds(home.getWindow().getDecorView().getWidth(),
                home.getWindow().getDecorView().getHeight(), new android.graphics.Rect(10, 10, 550, 170)));
        long until = SystemClock.uptimeMillis() + 3000;
        AtomicBoolean fallback = new AtomicBoolean();
        while (!fallback.get() && SystemClock.uptimeMillis() < until) {
            runOnMainSync(() -> {
                try {
                    fallback.set((boolean) field(home, "glassFailed"));
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
            });
            SystemClock.sleep(20);
        }
        require(fallback.get(), "EGL error did not enable ordinary dock");
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN);
        SystemClock.sleep(300);
        android.widget.GridView grid = (android.widget.GridView) field(home, "grid");
        if (grid.getCount() > 0) require(grid.hasFocus() && grid.getSelectedView() != null,
                "Remote selection failed after EGL error");
    }
}
