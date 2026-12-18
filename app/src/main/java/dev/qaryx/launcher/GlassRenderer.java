package dev.qaryx.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.TextureView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/** Renders cropped optical surfaces into textures composited alongside the launcher UI. */
final class GlassRenderer {
    private static final String PREFIX = "liquidglass/";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final FloatBuffer QUAD = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    static {
        QUAD.put(new float[]{-1,-1, 1,-1, -1,1, 1,1}).position(0);
        // Filled from the actual shelf geometry before rendering.
    }

    private final Context context;
    private final Bitmap wallpaper;
    private final float density;
    private int backdropColor;
    private int screenWidth, screenHeight;
    private int imageTexture, sceneTexture, blurTextureX, framebuffer;
    private int backgroundProgram, blurProgram, lensProgram, opticsProgram, composeProgram;
    private volatile int preparedControlProgram;
    private volatile boolean compilingControls;
    private int shiftMap, lightMap, mapWidth, mapHeight, mapScreenHeight;
    private String vertexSource, lensSource;
    private java.io.File pendingOpticsSave;
    private final Runnable saveOpticsAfterIdle = this::saveOptics;
    private final java.util.Map<Integer, java.util.Map<String, Integer>> uniformLocations =
            new java.util.HashMap<>();
    private static final class BlurCache {
        int texture, generation, left, bottom, width, height;

        boolean covers(int generation, int left, int bottom, int width, int height) {
            return this.generation == generation && this.left <= left && this.bottom <= bottom
                    && this.left + this.width >= left + width && this.bottom + this.height >= bottom + height;
        }
    }

    private final BlurCache shelfBlur = new BlurCache();
    private final BlurCache alternateShelfBlur = new BlurCache();
    private boolean replaceAlternateShelfBlur;
    private final BlurCache controlsBlur = new BlurCache();
    private int sceneGeneration;
    private int activeBlurTexture;
    private boolean backgroundReady;
    private final Runnable onSetupFailure;
    private int colorType = GLES20.GL_UNSIGNED_BYTE;
    private int colorInternalFormat = GLES20.GL_RGBA;
    private int blurLeft, blurBottom, blurWidth, blurHeight;
    private static final class Contour {
        final float[] horizontal, vertical;
        final float[] quarter = new float[33 * 4];
        int segments;

        Contour(float[] horizontal, float[] vertical) {
            this.horizontal = horizontal;
            this.vertical = vertical;
        }
    }

    private static final class ContourPoint {
        final double x, y, length;

        ContourPoint(double x, double y, double length) {
            this.x = x;
            this.y = y;
            this.length = length;
        }
    }

    private static final class ContourSegment {
        final int start, end, split;
        final double error;

        ContourSegment(int start, int end, int split, double error) {
            this.start = start;
            this.end = end;
            this.split = split;
            this.error = error;
        }
    }

    private final android.util.LruCache<Long, Contour> contours = new android.util.LruCache<>(12);
    private float contourDensity;
    private final java.util.Map<Integer, Long> targetSizes = new java.util.HashMap<>();

    private static final int DOCK = 1;
    private static final int CONTROLS = 2;
    private final HandlerThread renderThread = new HandlerThread("qaryx-glass");
    private final Handler renderHandler;
    private final java.util.concurrent.atomic.AtomicInteger dirty = new java.util.concurrent.atomic.AtomicInteger();
    private final Slot dock = new Slot(DOCK);
    private final Slot controls = new Slot(CONTROLS);
    private volatile boolean closed;
    private volatile boolean failed;
    private volatile int requestedBackdrop;
    private android.opengl.EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private android.opengl.EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface currentSurface = EGL14.EGL_NO_SURFACE;
    private EGLConfig eglConfig;
    private Rect targetRegion;

    private static final class Geometry {
        final int width, height;
        final Rect region;
        final List<Rect> controls;
        final Runnable presented;
        final DockFrame frame;

        Geometry(int width, int height, Rect region, List<Rect> controls, Runnable presented, DockFrame frame) {
            this.width = width;
            this.height = height;
            this.region = region;
            this.controls = controls;
            this.presented = presented;
            this.frame = frame;
        }
    }

    private static final class Slot {
        final int mask;
        volatile Geometry geometry;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        SurfaceTexture texture;
        SurfaceTexture activeTexture;  // UI thread.
        SurfaceTexture updatedTexture; // UI thread, after a buffer was latched.
        volatile SurfaceTexture swappedTexture;
        java.util.function.Consumer<Boolean> readiness;
        Geometry submitted;

        Slot(int mask) {
            this.mask = mask;
        }
    }

    GlassRenderer(Context context, Bitmap wallpaper, Runnable onSetupFailure) {
        this.context = context.getApplicationContext();
        this.wallpaper = wallpaper;
        this.density = context.getResources().getDisplayMetrics().density;
        this.onSetupFailure = onSetupFailure;
        renderThread.start();
        renderHandler = new Handler(renderThread.getLooper());
    }

    TextureView createDockTexture(Context owner, java.util.function.Consumer<Boolean> readiness) {
        return createTexture(owner, dock, readiness);
    }

    TextureView createControlTexture(Context owner) {
        return createTexture(owner, controls, null);
    }

    private TextureView createTexture(Context owner, Slot slot, java.util.function.Consumer<Boolean> readiness) {
        slot.readiness = readiness;
        TextureView view = new TextureView(owner);
        view.setOpaque(false);
        view.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
                if (closed || failed) return;
                slot.updatedTexture = null;
                slot.activeTexture = texture;
                if (readiness != null) readiness.accept(false);
                renderHandler.post(() -> {
                    if (closed || failed) return;
                    try {
                        initEgl();
                        destroySurface(slot);
                        slot.surface = EGL14.eglCreateWindowSurface(display, eglConfig, texture,
                                new int[]{EGL14.EGL_NONE}, 0);
                        if (slot.surface == EGL14.EGL_NO_SURFACE) {
                            throw eglFailure("create window surface");
                        }
                        slot.texture = texture;
                        requestFrame(slot.mask);
                    } catch (IllegalStateException unavailable) {
                        fail(unavailable);
                    }
                });
            }

            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
                requestFrame(slot.mask);
            }

            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
                if (slot.activeTexture == texture) {
                    slot.activeTexture = null;
                    slot.updatedTexture = null;
                    if (readiness != null) {
                        cancelDockFrame();
                        readiness.accept(false);
                    }
                }
                if (closed) return true;
                boolean queued = renderHandler.post(() -> {
                    if (slot.texture == texture) destroySurface(slot);
                    texture.release();
                });
                return !queued;
            }

            @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {
                if (readiness == null || texture != slot.activeTexture) return;
                if (slot.updatedTexture == null) android.util.Log.i("QaryxGlass", "Dock buffer latched");
                slot.updatedTexture = texture;
                confirmDockBuffer(texture);
            }
        });
        return view;
    }

    private void confirmDockBuffer(SurfaceTexture texture) {
        if (!closed && !failed && dock.activeTexture == texture && dock.updatedTexture == texture
                && dock.swappedTexture == texture) dock.readiness.accept(true);
    }

    void setDockBounds(int screenWidth, int screenHeight, Rect area) {
        Geometry previous = dock.geometry;
        if (previous != null && previous.width == screenWidth && previous.height == screenHeight
                && previous.region.equals(area)) return;
        cancelDockFrame();
        dock.geometry = new Geometry(screenWidth, screenHeight, area, java.util.Collections.emptyList(), null, new DockFrame());
        if (failed || closed) {
            dock.geometry.frame.finish(DockFrame.Outcome.SKIPPED);
            return;
        }
        requestFrame(DOCK);
    }

    void redrawRetainedDock(TextureView view) {
        // Wake can preserve the window and texture without preserving its visible buffer.
        if (closed || failed || !view.isAvailable() || view.getSurfaceTexture() != dock.activeTexture) return;
        dock.updatedTexture = null;
        requestFrame(DOCK);
        android.util.Log.i("QaryxGlass", "Redrawing retained dock");
    }

    void cancelDockFrame() {
        Geometry geometry = dock.geometry;
        if (geometry != null) geometry.frame.finish(DockFrame.Outcome.CANCELLED);
    }

    void setControlBounds(int screenWidth, int screenHeight, Rect area, List<Rect> tiles, Runnable presented) {
        controls.geometry = new Geometry(screenWidth, screenHeight, area, tiles, presented, null);
        requestFrame(CONTROLS);
    }

    void clearControls() {
        controls.geometry = null;
    }

    void setBackdropColor(int color) {
        if (requestedBackdrop == color) return;
        requestedBackdrop = color;
        requestFrame(DOCK | CONTROLS);
    }

    private void requestFrame(int mask) {
        if (!closed && !failed && dirty.getAndUpdate(value -> value | mask) == 0) {
            renderHandler.post(this::drawPending);
        }
    }

    private void drawPending() {
        int mask = dirty.getAndSet(0);
        if (closed || failed) return;
        try {
            if ((mask & DOCK) != 0) drawTarget(dock);
            if ((mask & CONTROLS) != 0) drawTarget(controls);
        } catch (IOException | IllegalStateException unavailable) {
            fail(unavailable);
        }
    }

    private void initEgl() {
        if (display != EGL14.EGL_NO_DISPLAY) return;
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, new int[1], 0, new int[1], 0)) {
            throw eglFailure("initialize display");
        }
        EGLConfig[] configurations = new EGLConfig[1];
        int[] count = new int[1];
        int[] attributes = {
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 0, EGL14.EGL_STENCIL_SIZE, 0, EGL14.EGL_NONE};
        if (!EGL14.eglChooseConfig(display, attributes, 0, configurations, 0, 1, count, 0) || count[0] == 0) {
            throw eglFailure("choose RGBA config");
        }
        eglConfig = configurations[0];
        eglContext = EGL14.eglCreateContext(display, eglConfig, EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) throw eglFailure("create context");
    }

    private IllegalStateException eglFailure(String action) {
        return new IllegalStateException(action + " (EGL 0x" + Integer.toHexString(EGL14.eglGetError()) + ")");
    }

    private void initGl() throws IOException {
        GLES20.glDisable(GLES20.GL_DITHER);
        String extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS);
        if (extensions != null && extensions.contains("GL_OES_texture_half_float")
                && extensions.contains("GL_OES_texture_half_float_linear")
                && extensions.contains("GL_EXT_color_buffer_half_float")) {
            colorType = 0x8D61;
            colorInternalFormat = 0x881A;
        }
        vertexSource = load("vertex.glsl");
        lensSource = expand(load("lens.glsl"));
        backgroundProgram = program(vertexSource, backgroundShader());
        blurProgram = program(vertexSource, load("blur.glsl"));
        composeProgram = program(vertexSource, "#define SAMPLE_OPTICS 1\n" + lensSource);
        imageTexture = texture();
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexture);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, wallpaper, 0);
        sceneTexture = texture();
        shiftMap = opticsTexture();
        lightMap = opticsTexture();
        blurTextureX = texture();
        shelfBlur.texture = texture();
        controlsBlur.texture = texture();
        shelfBlur.generation = controlsBlur.generation = -1;
        alternateShelfBlur.generation = -1;
        int[] ids = new int[1];
        GLES20.glGenFramebuffers(1, ids, 0);
        framebuffer = ids[0];
        prepareControlProgram();
        android.util.Log.i("QaryxGlass", "EGL textures ready");
    }

    private void prepareControlProgram() {
        compilingControls = true;
        // Linking the larger control shader on the dock's thread would stall scrolling.
        new Thread(() -> {
            android.opengl.EGLContext compiler = EGL14.EGL_NO_CONTEXT;
            EGLSurface scratch = EGL14.EGL_NO_SURFACE;
            try {
                compiler = EGL14.eglCreateContext(display, eglConfig, eglContext,
                        new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
                scratch = EGL14.eglCreatePbufferSurface(display, eglConfig,
                        new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
                if (compiler != EGL14.EGL_NO_CONTEXT && scratch != EGL14.EGL_NO_SURFACE
                        && EGL14.eglMakeCurrent(display, scratch, scratch, compiler)) {
                    preparedControlProgram = program(vertexSource, lensSource);
                }
            } catch (IllegalStateException unavailable) {
                android.util.Log.w("QaryxGlass", "Shared shader compilation unavailable", unavailable);
            } finally {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (scratch != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, scratch);
                if (compiler != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, compiler);
                EGL14.eglReleaseThread();
                compilingControls = false;
                requestFrame(CONTROLS);
            }
        }, "qaryx-glass-compile").start();
    }

    private void drawTarget(Slot slot) throws IOException {
        Geometry geometry = slot.geometry;
        if (geometry == null) return;
        if (slot.surface == EGL14.EGL_NO_SURFACE
                || geometry.width == 0 || geometry.height == 0 || geometry.region.isEmpty()) {
            if (slot == dock) geometry.frame.finish(DockFrame.Outcome.SKIPPED);
            return;
        }
        if (geometry.region.bottom <= 0 || geometry.region.top >= geometry.height) {
            if (slot == dock) geometry.frame.finish(DockFrame.Outcome.SKIPPED);
            return;
        }
        if (currentSurface != slot.surface) {
            if (!EGL14.eglMakeCurrent(display, slot.surface, slot.surface, eglContext)) {
                int error = EGL14.eglGetError();
                throw new IllegalStateException("make current (EGL 0x" + Integer.toHexString(error) + ")");
            }
            currentSurface = slot.surface;
            EGL14.eglSwapInterval(display, 0);
        }
        if (composeProgram == 0) initGl();
        int color = requestedBackdrop;
        if (screenWidth != geometry.width || screenHeight != geometry.height || backdropColor != color) {
            screenWidth = geometry.width;
            screenHeight = geometry.height;
            backdropColor = color;
            backgroundReady = false;
        }
        if (slot.mask == CONTROLS && lensProgram == 0) {
            if (compilingControls) return;
            lensProgram = preparedControlProgram != 0 ? preparedControlProgram : program(vertexSource, lensSource);
        }
        prepareBackground();
        targetRegion = geometry.region;
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glClearColor(0, 0, 0, 0);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (slot.mask == DOCK) {
            drawDock();
        } else {
            prepareBlurRegion(targetRegion.centerX(), screenHeight - targetRegion.centerY(),
                    targetRegion.width(), targetRegion.height(), true);
            for (Rect tile : geometry.controls) {
                drawLens(tile.centerX(), screenHeight - tile.centerY(), tile.width(), tile.height(), true);
            }
        }
        if (!EGL14.eglSwapBuffers(display, slot.surface)) throw eglFailure("swap buffers");
        if (slot == dock) {
            geometry.frame.finish(DockFrame.Outcome.PRESENTED);
            SurfaceTexture texture = slot.texture;
            if (slot.swappedTexture != texture) {
                slot.swappedTexture = texture;
                MAIN.post(() -> confirmDockBuffer(texture));
            }
        }
        reportPresented(slot, geometry);
        if (pendingOpticsSave != null) {
            renderHandler.removeCallbacks(saveOpticsAfterIdle);
            renderHandler.postDelayed(saveOpticsAfterIdle, 950);
        }
    }

    private void reportPresented(Slot slot, Geometry geometry) {
        if (slot.submitted != geometry && geometry.presented != null) {
            MAIN.post(() -> {
                if (!closed && !failed && slot.geometry == geometry) geometry.presented.run();
            });
        }
        slot.submitted = geometry;
    }

    private void prepareBackground() {
        if (backgroundReady) return;
        if (backdropColor == 0) {
            allocate(sceneTexture, screenWidth, screenHeight);
            GLES20.glViewport(0, 0, screenWidth, screenHeight);
            attach(sceneTexture);
            GLES20.glUseProgram(backgroundProgram);
            bindTexture(backgroundProgram, "u_bgTexture", imageTexture, 0);
            uniform2f(backgroundProgram, "u_resolution", screenWidth, screenHeight);
            uniform1f(backgroundProgram, "u_bgTextureRatio", (float) wallpaper.getWidth() / wallpaper.getHeight());
            drawQuad(backgroundProgram);
        } else {
            allocate(sceneTexture, 1, 1);
            attach(sceneTexture);
            clearSolidBackdrop();
        }
        sceneGeneration++;
        backgroundReady = true;
    }

    private void destroySurface(Slot slot) {
        if (slot.surface == EGL14.EGL_NO_SURFACE) return;
        if (currentSurface == slot.surface) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            currentSurface = EGL14.EGL_NO_SURFACE;
        }
        EGL14.eglDestroySurface(display, slot.surface);
        slot.surface = EGL14.EGL_NO_SURFACE;
        slot.texture = null;
        slot.swappedTexture = null;
        slot.submitted = null;
    }

    private void fail(Exception unavailable) {
        if (failed || closed) return;
        failed = true;
        Geometry geometry = dock.geometry;
        if (geometry != null) geometry.frame.finish(DockFrame.Outcome.SKIPPED);
        android.util.Log.e("QaryxGlass", "Renderer unavailable", unavailable);
        MAIN.post(onSetupFailure);
    }

    void release() {
        if (closed) return;
        closed = true;
        cancelDockFrame();
        renderHandler.post(this::releaseEgl);
    }

    private void releaseEgl() {
        destroySurface(dock);
        destroySurface(controls);
        if (compilingControls) {
            renderHandler.postDelayed(this::releaseEgl, 50);
            return;
        }
        if (display != EGL14.EGL_NO_DISPLAY) {
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext);
            EGL14.eglTerminate(display);
            EGL14.eglReleaseThread();
        }
        renderThread.quitSafely();
    }

    private void clearSolidBackdrop() {
        GLES20.glClearColor(android.graphics.Color.red(backdropColor) / 255f,
                android.graphics.Color.green(backdropColor) / 255f,
                android.graphics.Color.blue(backdropColor) / 255f, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
    }

    private void prepareBlurRegion(int x, int y, int width, int height, boolean control) {
        if (backdropColor != 0) {
            activeBlurTexture = sceneTexture;
            blurLeft = blurBottom = 0;
            blurWidth = screenWidth;
            blurHeight = screenHeight;
            return;
        }
        updateBlurRegion(x, y, width, height, control ? .006f : .05f, control ? 4f : 1f);
        BlurCache cache = control ? controlsBlur : selectShelfBlur();
        activeBlurTexture = cache.texture;
        if (cache.covers(sceneGeneration, blurLeft, blurBottom, blurWidth, blurHeight)) {
            blurLeft = cache.left;
            blurBottom = cache.bottom;
            blurWidth = cache.width;
            blurHeight = cache.height;
            return;
        }
        if (!control) {
            // Reuse the sampled strip while the dock scrolls through nearby rows.
            int margin = Math.min(height, screenHeight / 5);
            int top = Math.min(screenHeight, blurBottom + blurHeight + margin);
            blurBottom = Math.max(0, blurBottom - margin);
            blurHeight = top - blurBottom;
        }
        blur(blurTextureX, sceneTexture, 1, 0, true, control);
        blur(cache.texture, blurTextureX, 0, 1, false, control);
        cache.generation = sceneGeneration;
        cache.left = blurLeft;
        cache.bottom = blurBottom;
        cache.width = blurWidth;
        cache.height = blurHeight;
    }

    private BlurCache selectShelfBlur() {
        if (shelfBlur.covers(sceneGeneration, blurLeft, blurBottom, blurWidth, blurHeight)) return shelfBlur;
        if (alternateShelfBlur.covers(sceneGeneration, blurLeft, blurBottom, blurWidth, blurHeight)) {
            return alternateShelfBlur;
        }
        // Keep both shelf heights for the current backdrop. A new backdrop replaces stale entries first.
        if (shelfBlur.generation != sceneGeneration) return shelfBlur;
        if (alternateShelfBlur.texture == 0) alternateShelfBlur.texture = texture();
        if (alternateShelfBlur.generation != sceneGeneration) return alternateShelfBlur;
        BlurCache replacement = replaceAlternateShelfBlur ? alternateShelfBlur : shelfBlur;
        replaceAlternateShelfBlur = !replaceAlternateShelfBlur;
        return replacement;
    }

    private void drawDock() {
        int width = targetRegion.width();
        int height = targetRegion.height();
        if (width != mapWidth || height != mapHeight || screenHeight != mapScreenHeight) {
            buildOptics(width, height);
        }
        prepareBlurRegion(targetRegion.centerX(), screenHeight - targetRegion.centerY(), width, height, false);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(-targetRegion.left, targetRegion.bottom - screenHeight, screenWidth, screenHeight);
        GLES20.glUseProgram(composeProgram);
        bindTexture(composeProgram, "u_blurredBg", activeBlurTexture, 0);
        bindTexture(composeProgram, "u_shiftMap", shiftMap, 1);
        bindTexture(composeProgram, "u_lightMap", lightMap, 2);
        uniform2f(composeProgram, "u_resolution", screenWidth, screenHeight);
        uniform4f(composeProgram, "u_blurRegion", blurLeft, blurBottom, blurWidth, blurHeight);
        uniform2f(composeProgram, "u_mapSize", width, height);
        uniform2f(composeProgram, "u_mouseSpring", width / 2, height - height / 2);
        uniform2f(composeProgram, "u_flatHalfSize",
                width * .5f - height * .25f - 24f * density, height * .5f - 24f * density);
        uniform1f(composeProgram, "u_refDispersion", 7);
        uniform1f(composeProgram, "u_fresnelFactor", .06f);
        setOpticsEncoding(composeProgram);
        drawQuad(composeProgram);
    }

    private void buildOptics(int width, int height) {
        mapWidth = width;
        mapHeight = height;
        mapScreenHeight = screenHeight;
        java.io.File cache = OpticsCache.file(context.getCacheDir(), width, height, screenHeight, density);
        if (cache.isFile()) {
            ByteBuffer shift = ByteBuffer.allocateDirect(width * height * 4);
            ByteBuffer light = ByteBuffer.allocateDirect(width * height * 4);
            if (OpticsCache.load(cache, shift, light)) {
                uploadOptics(shiftMap, width, height, shift);
                uploadOptics(lightMap, width, height, light);
                pendingOpticsSave = null;
                android.util.Log.i("QaryxGlass", "Loaded dock optics from the geometry cache");
                return;
            }
        }
        allocateOptics(shiftMap, width, height);
        allocateOptics(lightMap, width, height);
        if (opticsProgram == 0) opticsProgram = program(vertexSource, "#define BUILD_OPTICS 1\n" + lensSource);
        GLES20.glViewport(0, 0, width, height);
        GLES20.glUseProgram(opticsProgram);
        configureLens(opticsProgram, width / 2, height - height / 2, width, height, false);
        setOpticsEncoding(opticsProgram);
        attach(shiftMap);
        uniform1i(opticsProgram, "u_mapPass", 0);
        drawQuad(opticsProgram);
        attach(lightMap);
        uniform1i(opticsProgram, "u_mapPass", 1);
        drawQuad(opticsProgram);
        pendingOpticsSave = cache;
    }

    private void uploadOptics(int texture, int width, int height, ByteBuffer pixels) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
    }

    private void saveOptics() {
        java.io.File file = pendingOpticsSave;
        if (file == null || closed || failed || currentSurface == EGL14.EGL_NO_SURFACE) return;
        pendingOpticsSave = null;
        ByteBuffer shift = ByteBuffer.allocateDirect(mapWidth * mapHeight * 4);
        ByteBuffer light = ByteBuffer.allocateDirect(mapWidth * mapHeight * 4);
        attach(shiftMap);
        GLES20.glReadPixels(0, 0, mapWidth, mapHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, shift);
        attach(lightMap);
        GLES20.glReadPixels(0, 0, mapWidth, mapHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, light);
        if (GLES20.glGetError() == GLES20.GL_NO_ERROR) {
            new Thread(() -> OpticsCache.save(file, shift, light), "qaryx-optics-cache").start();
        }
    }

    private void setOpticsEncoding(int program) {
        uniform1f(program, "u_shiftPrecision", 16f / Math.max(1f, density));
        uniform1f(program, "u_magnitudeScale", Math.max(4f, 2400f / screenHeight));
    }

    private int opticsTexture() {
        int texture = texture();
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        return texture;
    }

    private void allocateOptics(int texture, int width, int height) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        attach(texture);
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("Optical map framebuffer unavailable");
        }
    }

    private void drawLens(int shelfX, int shelfY, int shelfWidth, int shelfHeight, boolean control) {
        if (shelfWidth <= 0 || shelfHeight <= 0) return;
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        int originX = targetRegion.left;
        int originY = screenHeight - targetRegion.bottom;
        GLES20.glViewport(-originX, -originY, screenWidth, screenHeight);
        int edge = Math.max(2, Math.round(2 * density));
        int left = Math.max(originX, shelfX - shelfWidth / 2 - edge);
        int bottom = Math.max(originY, shelfY - shelfHeight / 2 - edge);
        int right = Math.min(targetRegion.right, shelfX + shelfWidth / 2 + edge);
        int top = Math.min(screenHeight - targetRegion.top, shelfY + shelfHeight / 2 + edge);
        if (right <= left || top <= bottom) return;
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        GLES20.glScissor(left - originX, bottom - originY, right - left, top - bottom);
        GLES20.glUseProgram(lensProgram);
        bindTexture(lensProgram, "u_blurredBg", activeBlurTexture, 0);
        uniform2f(lensProgram, "u_renderOrigin", originX, originY);
        uniform4f(lensProgram, "u_blurRegion", blurLeft, blurBottom, blurWidth, blurHeight);
        configureLens(lensProgram, shelfX, shelfY, shelfWidth, shelfHeight, control);
        drawQuad(lensProgram);
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
    }

    private void configureLens(int program, int x, int y, int width, int height, boolean control) {
        float dpr = density;
        boolean power = control && height == Math.round(ControlCenterDialog.POWER_HEIGHT_DP * dpr);
        float radius = power ? Math.round(ControlCenterDialog.POWER_CORNER_DP * dpr) / (float) height
                : control ? .48f : .25f;
        Contour contour = contour(width, height, dpr, radius, power ? 2 : control ? 1 : 0);
        uniform2f(program, "u_resolution", screenWidth, screenHeight);
        uniform1f(program, "u_dpr", dpr);
        uniform2f(program, "u_mouseSpring", x, y);
        uniform1f(program, "u_shapeWidth", width / dpr);
        uniform1f(program, "u_shapeHeight", height / dpr);
        uniform1f(program, "u_shapeRadius", height * radius / dpr);
        uniform4fv(program, "u_cornerHorizontal", contour.horizontal, 1);
        uniform4fv(program, "u_cornerVertical", contour.vertical, 1);
        uniform1i(program, "u_showShape1", 0);
        uniform1f(program, "u_mergeRate", .05f);
        float thickness = control ? 5 : 20;
        uniform1f(program, "u_refThickness", thickness);
        float margin = (thickness + 4f) * dpr;
        uniform2f(program, "u_flatHalfSize", width * .5f - height * radius - margin, height * .5f - margin);
        uniform1f(program, "u_refFactor", 1.4f);
        uniform1f(program, "u_refDispersion", control ? 2 : 7);
        uniform1f(program, "u_glareAngle", 0);
        uniform1f(program, "u_glareFactor", control ? .14f : .30f);
        uniform1f(program, "u_fresnelFactor", control ? .025f : .06f);
        uniform1f(program, "u_refDistance", control ? .006f : .05f);
        uniform1f(program, "u_rimLight", control ? .16f : 0f);
        uniform1i(program, "u_segments", contour.segments);
        uniform4fv(program, "u_quarter", contour.quarter, contour.segments + 1);
    }

    private void blur(int target, int source, float x, float y, boolean firstPass, boolean control) {
        allocate(target, blurWidth, blurHeight);
        attach(target);
        GLES20.glViewport(firstPass ? -blurLeft : 0, firstPass ? -blurBottom : 0,
                firstPass ? screenWidth : blurWidth, firstPass ? screenHeight : blurHeight);
        GLES20.glUseProgram(blurProgram);
        bindTexture(blurProgram, "u_prevPassTexture", source, 0);
        uniform2f(blurProgram, "u_step", x / screenWidth, y / blurHeight);
        uniform1i(blurProgram, "u_smoothControl", control ? 1 : 0);
        uniform2f(blurProgram, "u_weights", .9782649f, .01086754f);
        drawQuad(blurProgram);
    }

    private void allocate(int texture, int width, int height) {
        long size = ((long) width << 32) | height;
        if (java.util.Objects.equals(targetSizes.get(texture), size)) return;
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, colorInternalFormat, width, height, 0,
                GLES20.GL_RGBA, colorType, null);
        attach(texture);
        int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            if (colorType != GLES20.GL_UNSIGNED_BYTE) {
                colorType = GLES20.GL_UNSIGNED_BYTE;
                colorInternalFormat = GLES20.GL_RGBA;
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, colorInternalFormat, width, height, 0,
                        GLES20.GL_RGBA, colorType, null);
                status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
            }
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE)
                throw new IllegalStateException("RGBA8 framebuffer unsupported: 0x" + Integer.toHexString(status));
        }
        targetSizes.put(texture, size);
    }

    private void attach(int texture) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, texture, 0);
    }

    private int texture() {
        int[] id = new int[1]; GLES20.glGenTextures(1,id,0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,id[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);
        return id[0];
    }

    private void drawQuad(int program) {
        int position = 0; // Bound before linking all programs.
        QUAD.position(0); GLES20.glEnableVertexAttribArray(position);
        GLES20.glVertexAttribPointer(position,2,GLES20.GL_FLOAT,false,0,QUAD);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);
        GLES20.glDisableVertexAttribArray(position);
    }

    private int program(String vertex, String fragment) {
        int vs = compile(GLES20.GL_VERTEX_SHADER, vertex), fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment);
        int id = GLES20.glCreateProgram(); GLES20.glAttachShader(id,vs); GLES20.glAttachShader(id,fs);
        GLES20.glBindAttribLocation(id,0,"a_position"); GLES20.glLinkProgram(id);
        int[] status = new int[1]; GLES20.glGetProgramiv(id,GLES20.GL_LINK_STATUS,status,0);
        if(status[0]==0) throw new IllegalStateException(GLES20.glGetProgramInfoLog(id));
        GLES20.glDeleteShader(vs); GLES20.glDeleteShader(fs); return id;
    }
    private int compile(int type,String source) {
        int id=GLES20.glCreateShader(type); GLES20.glShaderSource(id,source); GLES20.glCompileShader(id);
        int[] status=new int[1]; GLES20.glGetShaderiv(id,GLES20.GL_COMPILE_STATUS,status,0);
        if(status[0]==0) throw new IllegalStateException(GLES20.glGetShaderInfoLog(id)); return id;
    }
    private String load(String name) throws IOException {
        InputStream input=context.getAssets().open(PREFIX+name); ByteArrayOutputStream output=new ByteArrayOutputStream();
        byte[] chunk=new byte[4096]; int count; while((count=input.read(chunk))!=-1) output.write(chunk,0,count);
        input.close(); String text = new String(output.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);
        if ("vertex.glsl".equals(name)) return text.replace("#version 300 es", "").replace("in vec4 a_position;", "attribute vec4 a_position;").replace("out vec2 v_uv;", "varying vec2 v_uv;");
        return text;
    }
    private String expand(String source) throws IOException {
        for(String name:new String[]{"sdf.glsl","color.glsl"}) source=source.replace("#include './lib/"+name+"'",load("lib/"+name));
        return source;
    }
    private String backgroundShader() {
        return """
                precision highp float;
                varying vec2 v_uv;
                uniform sampler2D u_bgTexture;
                uniform vec2 u_resolution;
                uniform float u_bgTextureRatio;
                void main() {
                    vec2 uv = v_uv;
                    float ratio = u_resolution.x / u_resolution.y;
                    if (ratio > u_bgTextureRatio) uv.y = (uv.y - .5) * u_bgTextureRatio / ratio + .5;
                    else uv.x = (uv.x - .5) * ratio / u_bgTextureRatio + .5;
                    gl_FragColor = texture2D(u_bgTexture, vec2(uv.x, 1.0-uv.y));
                }
                """;
    }

    private void updateBlurRegion(int shelfX, int shelfY, int shelfWidth, int shelfHeight, float refDistance, float blurStep) {
        float dpr = density;
        float bend = (float) Math.sqrt(1.4 * 1.4 - 1.0);
        int reach = (int) Math.ceil(Math.sqrt(2) * 1000 * refDistance * bend * dpr * (1 + .02 * 7));
        int padding = reach + (int) Math.ceil(.001 * screenHeight + blurStep) + 2;
        blurWidth = Math.min(screenWidth, shelfWidth + 2 * padding + 2);
        blurHeight = Math.min(screenHeight, shelfHeight + 2 * padding + 2);
        blurLeft = Math.max(0, Math.min(screenWidth - blurWidth, shelfX - shelfWidth / 2 - padding));
        blurBottom = Math.max(0, Math.min(screenHeight - blurHeight, shelfY - shelfHeight / 2 - padding));
    }

    private Contour contour(int pixelWidth, int pixelHeight, float dpr, float ratio, int kind) {
        if (dpr != contourDensity) {
            contours.evictAll();
            contourDensity = dpr;
        }
        long key = ((long) kind << 48) | ((long) pixelWidth << 24) | pixelHeight;
        Contour cached = contours.get(key);
        if (cached != null) return cached;
        Contour contour = buildContour(pixelWidth, pixelHeight, dpr, ratio,
                kind == 2 ? 0.0 : kind == 1 ? .35 : 1.0);
        contours.put(key, contour);
        return contour;
    }

    private Contour buildContour(int shelfWidth, int shelfHeight, float dpr, float cornerRatio, double smoothing) {
        double width = shelfWidth / dpr, height = shelfHeight / dpr;
        double radius = Math.min(height * cornerRatio, Math.min(width / 2, height / 2));
        double[] horizontal = fitTransition(radius > 0 ? Math.max(0, width / 2 / radius - 1) : 0, smoothing);
        double[] vertical = fitTransition(radius > 0 ? Math.max(0, height / 2 / radius - 1) : 0, smoothing);
        Contour contour = new Contour(floats(horizontal), floats(vertical));
        ArrayList<ContourPoint> points = new ArrayList<>();
        points.add(new ContourPoint(width / 2, 0, 0));
        append(points, width / 2, Math.max(0, height / 2 - radius * (1 + vertical[3])));
        if (vertical[2] > 0) for (int i = 1; i <= 64; i++) {
            double[] p = transitionPoint(i / 64.0, vertical);
            append(points, width / 2 - radius * p[1], height / 2 - radius * (1 + vertical[3]) + radius * p[0]);
        }
        double from = vertical[2] > 0 ? Math.atan2(vertical[2], vertical[1]) : 0;
        double to = Math.PI / 2 - (horizontal[2] > 0 ? Math.atan2(horizontal[2], horizontal[1]) : 0);
        for (int i = 0; i <= 64; i++) {
            double angle = from + (to - from) * i / 64.0;
            append(points, width / 2 - radius + radius * Math.cos(angle), height / 2 - radius + radius * Math.sin(angle));
        }
        if (horizontal[2] > 0) for (int i = 63; i >= 0; i--) {
            double[] p = transitionPoint(i / 64.0, horizontal);
            append(points, width / 2 - radius * (1 + horizontal[3]) + radius * p[0], height / 2 - radius * p[1]);
        }
        append(points, 0, height / 2);
        ArrayList<ContourSegment> segments = new ArrayList<>();
        segments.add(fitSegment(points, 0, points.size() - 1));
        while (segments.size() < 32) {
            int worst = -1;
            double largestError = .1;
            for (int i = 0; i < segments.size(); i++) {
                double error = segments.get(i).error;
                if (error > largestError) {
                    largestError = error;
                    worst = i;
                }
            }
            if (worst < 0) break;
            ContourSegment segment = segments.get(worst);
            segments.set(worst, fitSegment(points, segment.start, segment.split));
            segments.add(worst + 1, fitSegment(points, segment.split, segment.end));
        }
        double perimeterQuarter = points.get(points.size() - 1).length;
        float inverseQuarter = perimeterQuarter > 0 ? (float) (1 / perimeterQuarter) : 1;
        for (int i = 0; i < segments.size(); i++) {
            ContourPoint point = points.get(segments.get(i).start);
            contour.quarter[4*i] = (float) point.x;
            contour.quarter[4*i+1] = (float) point.y;
            contour.quarter[4*i+2] = perimeterQuarter > 0 ? (float) (point.length / (4 * perimeterQuarter)) : 0;
            contour.quarter[4*i+3] = inverseQuarter;
        }
        contour.quarter[4*segments.size()] = 0;
        contour.quarter[4*segments.size()+1] = (float) (height / 2);
        contour.quarter[4*segments.size()+2] = .25f;
        contour.quarter[4*segments.size()+3] = inverseQuarter;
        contour.segments = segments.size();
        return contour;
    }

    private static double[] fitTransition(double available, double smoothing) {
        double low = 0, high = smoothing * Math.PI / 4;
        if (transition(high)[3] <= available) return transition(high);
        for (int i = 0; i < 32; i++) {
            double mid = (low + high) / 2;
            if (transition(mid)[3] > available) high = mid; else low = mid;
        }
        return transition(low);
    }
    private static double[] transition(double angle) {
        if (angle < .0001) return new double[]{0,0,0,0};
        double sine = Math.sin(angle), d = 2 * Math.pow(Math.sin(angle / 2), 2);
        double c = d / Math.tan(angle), b = 3 * d * d / (2 * sine * sine * sine);
        return new double[]{b,c,d,3*b+c-sine};
    }
    private static double[] transitionPoint(double t, double[] k) {
        return new double[]{k[0]*(6*t-3*t*t)+k[1]*t*t*t,k[2]*t*t*t};
    }
    private static void append(ArrayList<ContourPoint> points, double x, double y) {
        ContourPoint previous = points.get(points.size() - 1);
        double distance = Math.hypot(x - previous.x, y - previous.y);
        if (distance > .000001) {
            points.add(new ContourPoint(x, y, previous.length + distance));
        }
    }
    private static ContourSegment fitSegment(ArrayList<ContourPoint> points, int first, int last) {
        ContourPoint start = points.get(first);
        ContourPoint end = points.get(last);
        double span = end.length - start.length;
        double error = 0;
        int split = first;
        for (int i = first + 1; i < last; i++) {
            ContourPoint point = points.get(i);
            double t = (point.length - start.length) / span;
            double deviation = Math.hypot(point.x - start.x - (end.x - start.x) * t,
                    point.y - start.y - (end.y - start.y) * t);
            if (deviation > error) {
                error = deviation;
                split = i;
            }
        }
        return new ContourSegment(first, last, split, error);
    }
    private static float[] floats(double[] values) {
        return new float[]{(float)values[0],(float)values[1],(float)values[2],(float)values[3]};
    }
    private int location(int program, String name) {
        java.util.Map<String, Integer> locations = uniformLocations.get(program);
        if (locations == null) {
            locations = new java.util.HashMap<>();
            uniformLocations.put(program, locations);
        }
        Integer location = locations.get(name);
        if (location != null) return location;
        int value = GLES20.glGetUniformLocation(program, name);
        locations.put(name, value);
        return value;
    }

    private void bindTexture(int p,String n,int tex,int unit){GLES20.glActiveTexture(GLES20.GL_TEXTURE0+unit);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,tex);int l=location(p,n);if(l>=0)GLES20.glUniform1i(l,unit);}
    private void uniform1f(int p,String n,float v){int l=location(p,n);if(l>=0)GLES20.glUniform1f(l,v);}
    private void uniform1i(int p,String n,int v){int l=location(p,n);if(l>=0)GLES20.glUniform1i(l,v);}
    private void uniform2f(int p,String n,float a,float b){int l=location(p,n);if(l>=0)GLES20.glUniform2f(l,a,b);}
    private void uniform4f(int p,String n,float a,float b,float c,float d){int l=location(p,n);if(l>=0)GLES20.glUniform4f(l,a,b,c,d);}
    private void uniform4fv(int p,String n,float[] v,int count){int l=location(p,n);if(l>=0)GLES20.glUniform4fv(l,count,v,0);}
}
