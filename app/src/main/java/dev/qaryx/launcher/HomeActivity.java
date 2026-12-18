package dev.qaryx.launcher;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.app.role.RoleManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ContentUris;
import android.database.ContentObserver;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.widget.ImageView;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class HomeActivity extends Activity {
    private static final int INK = 0xFFF5FAFF;
    private static final int MUTED = 0xFFCBDEEE;
    static final String DARK_SHELF = "dark_shelf";
    private static final int LIGHT_BACKDROP = 0xFFE0E2E9;
    private static final int DARK_BACKDROP = 0xFF202124;
    private static final android.view.animation.Interpolator TILE_MOTION =
            new android.view.animation.PathInterpolator(.22f, .66f, .30f, 1f);
    private static final int REQUEST_TV_LISTINGS = 7301;

    private final ExecutorService catalogWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService artworkWorker = Executors.newFixedThreadPool(2);
    private final Map<AppCatalog.Entry, Set<Tile>> artworkTargets = new HashMap<>();

    private void requestArtwork(AppCatalog.Entry item, Tile tile) {
        if (item.artworkLoaded || closed) return;
        Set<Tile> waiting = artworkTargets.get(item);
        if (waiting != null) {
            waiting.add(tile);
            return;
        }
        Set<Tile> targets = new HashSet<>();
        targets.add(tile);
        artworkTargets.put(item, targets);
        artworkWorker.execute(() -> {
            Drawable icon;
            Drawable banner;
            try {
                icon = item.info.loadIcon(getPackageManager());
                banner = item.info.activityInfo.loadBanner(getPackageManager());
            } catch (RuntimeException unavailable) {
                android.util.Log.w("QaryxHome", "Artwork unavailable for " + item.key, unavailable);
                runOnUiThread(() -> {
                    if (artworkTargets.get(item) == targets) artworkTargets.remove(item);
                });
                return;
            }
            runOnUiThread(() -> {
                if (closed || artworkTargets.get(item) != targets) return;
                artworkTargets.remove(item);
                item.icon = icon;
                item.banner = banner;
                item.artworkLoaded = true;
                for (Tile target : targets) {
                    if (target.entry == item || (target.boundGroup != null && target.boundGroup.members.contains(item.key))) {
                        target.bind(target.entry, target.boundGroup);
                    }
                }
                if (preview == item) heroTitle.setPreview(item.label, item.icon);
            });
        });
    }

    private final ExecutorService topShelfWorker = Executors.newSingleThreadExecutor();
    private final Map<String, TopShelfRepository.Shelf> topShelfCache = new HashMap<>();
    private final List<AppCatalog.Entry> apps = new ArrayList<>();
    private final List<AppCatalog.Entry> libraryApps = new ArrayList<>();
    private final Set<String> dockKeys = new HashSet<>();
    private final List<String> dockOrder = new ArrayList<>();
    private final List<Tile> shortcuts = new ArrayList<>();
    private List<AppCatalog.Entry> workerCatalog = java.util.Collections.emptyList(); // Catalog worker only.
    private final Set<String> changedPackages = new HashSet<>();
    private final Runnable refresh = () -> loadApps(false);
    private final BroadcastReceiver packageChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                    && Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())) return;
            if (intent.getData() != null) changedPackages.add(intent.getData().getSchemeSpecificPart());
            grid.removeCallbacks(refresh);
            grid.postDelayed(refresh, 150);
        }
    };

    private SharedPreferences preferences;
    private AppFolders appFolders;
    private final Map<String, AppFolders.Folder> folderTiles = new HashMap<>();
    private final List<String> libraryOrder = new ArrayList<>();
    private Set<String> favorites;
    private List<AppCatalog.Entry> catalog = new ArrayList<>();
    private AppCatalog.Entry recent;
    private FrameLayout hero;
    private FrameLayout rootView;
    private View statusControl;
    private View statusOrigin;
    private TextView brand;
    private TextView moveHint;
    private PreviewTitle heroTitle;
    private LinearLayout topShelfPanel;
    private static final int WARM_SHELVES = 2;
    private final List<ShelfRow> shelfRows = new ArrayList<>();
    private ShelfRow activeRow;
    private final Runnable warmShelf = this::prepareNextCard;
    private ShelfArtwork pendingPrefetch;
    private HorizontalScrollView topShelfScroll;
    private int topShelfArtMaxHeight;
    private int backdropColor;
    private boolean darkShelf;
    private final Runnable loadShelfArtwork = this::loadVisibleShelfArtwork;
    private int topShelfCardGap;
    private LinearLayout topShelfCards;
    private TopShelfRepository.Shelf renderedTopShelf;
    private TopShelfMode topShelfMode;
    private TopShelfMode renderedTopShelfMode;
    private int topShelfOrigin = -1;
    private AppCatalog.Entry preview;
    private LinearLayout dock;
    private GlassRenderer glassRenderer;
    private FrameLayout dockHost;
    private android.view.TextureView dockGlass;
    private boolean glassDrawn;
    private boolean glassFailed;
    private final int[] dockPositionOnScreen = new int[2];
    private final int[] glassPositionOnScreen = new int[2];
    private ControlCenterDialog controlCenter;
    private GridView grid;
    private FrameLayout gridContent;
    private ScrollView homeScroll;
    private ValueAnimator homeScrollMotion;
    private int homeScrollTarget;


    private int libraryViewportHeight;
    private Tile libraryDockOrigin;
    private int libraryOriginColumn = -1;
    private TextView empty;
    private AppsAdapter adapter;
    private boolean television;
    private boolean closed;
    private boolean isStarted;
    private boolean initialHomeDrawn;
    private ImageView wallpaperView;
    private Bitmap readyWallpaper;
    private final Runnable startInitialTopShelf = this::startTopShelf;
    private boolean interacted;
    private boolean firstCatalog = true;
    private int columns;
    private int maxColumns;
    private int tileHeight;
    private int dockTileGap;
    private int dockTileWidth;
    private int dockContentWidth;
    private int gridViewportWidth;
    private int activeDockTileWidth;
    private int activeDockTileHeight;
    private int activeDockTileGap;
    private int loadGeneration;
    private final RefreshGate shelfReads = new RefreshGate();
    private long lastTopShelfLoadAt;
    private boolean topShelfPermissionRequested;
    private boolean refreshTopShelfOnReturn;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ContentObserver topShelfObserver;
    private final Runnable refreshTopShelfAfterProviderChange = () -> loadTopShelfData(true);
    private Tile pressedTile;
    private boolean suppressSelectUp;
    private boolean confirmMoveDown;
    private boolean moveActionsRequested;
    private final Runnable holdMoveActions = () -> moveActionsRequested = true;
    private boolean moveMode;
    private boolean movingFromDock;
    private boolean movingFolder;
    private boolean moveTargetDock;
    private boolean dockOrderConfigured;
    private int moveSourceDockIndex = -1;
    private int moveSourceLibraryIndex = -1;
    private Tile movePreview;
    private Tile displacedDockTile;
    private Tile displacedPreview;
    private int libraryTargetBeforeDock;
    private final int[] moveTargetPosition = new int[2];
    private final int[] moveRootPosition = new int[2];
    private final android.graphics.Rect moveVisibleArea = new android.graphics.Rect();
    private final Runnable updateMovePreview = this::updateMovePreview;
    private int moveTargetIndex;
    private Tile movingTile;
    private AppCatalog.Entry movingEntry;
    private final Runnable beginMovePress = this::beginHeldMove;

    private void beginHeldMove() {
        Tile tile = pressedTile;
        if (tile == null || !tile.isShown() || !isTileFocused(tile)) return;
        mainHandler.removeCallbacks(beginMovePress);
        pressedTile = null;
        tile.setPressed(false);
        suppressSelectUp = true;
        beginMove(tile);
    }

    private boolean isTileFocused(Tile tile) {
        return tile != null && (tile.hasFocus()
                || (!tile.shelfTile && grid != null && grid.hasFocus()
                && grid.getSelectedView() == tile));
    }

    private Tile selectedTile() {
        View focused = getCurrentFocus();
        if (focused instanceof Tile) return (Tile) focused;
        if (grid != null && grid.hasFocus() && grid.getSelectedView() instanceof Tile) {
            return (Tile) grid.getSelectedView();
        }
        return null;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        android.util.Log.i("QaryxHome", "Activity created " + System.identityHashCode(this));
        UiModeManager mode = getSystemService(UiModeManager.class);
        television = mode.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
        if (television) getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        preferences = getSharedPreferences("home", MODE_PRIVATE);
        appFolders = new AppFolders(preferences);
        darkShelf = preferences.getBoolean(DARK_SHELF, true);
        String savedLibrary = preferences.getString("library_order", "");
        if (!savedLibrary.isEmpty()) java.util.Collections.addAll(libraryOrder, savedLibrary.split("\n"));
        favorites = new HashSet<>(preferences.getStringSet("favorites", new HashSet<>()));
        String savedDockOrder = preferences.getString("dock_order", null);
        dockOrderConfigured = savedDockOrder != null;
        if (savedDockOrder != null && !savedDockOrder.isEmpty()) {
            for (String key : savedDockOrder.split("\\n")) if (!key.isEmpty()) dockOrder.add(key);
        }
        loadApps(true);
        buildHome();

        IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(packageChanges, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(packageChanges, filter);
        }
    }

    private void ensureTopShelfPermission() {
        if (television && !topShelfPermissionRequested
                && checkSelfPermission("android.permission.READ_TV_LISTINGS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            topShelfPermissionRequested = true;
            requestPermissions(new String[]{"android.permission.READ_TV_LISTINGS"}, REQUEST_TV_LISTINGS);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (isStarted && requestCode == REQUEST_TV_LISTINGS && results.length > 0
                && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            observeTopShelfProvider();
            loadTopShelfData(true);
        }
    }

    private void observeTopShelfProvider() {
        if (topShelfObserver != null) return;
        topShelfObserver = new ContentObserver(mainHandler) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                mainHandler.removeCallbacks(refreshTopShelfAfterProviderChange);
                mainHandler.postDelayed(refreshTopShelfAfterProviderChange, 600);
            }
        };
        for (Uri uri : new Uri[]{TvContract.Channels.CONTENT_URI,
                TvContract.PreviewPrograms.CONTENT_URI, TvContract.WatchNextPrograms.CONTENT_URI}) {
            try {
                getContentResolver().registerContentObserver(uri, true, topShelfObserver);
            } catch (IllegalArgumentException | SecurityException unavailable) {
                // Some TV builds omit a provider table or restrict observations to the system home app.
            }
        }
    }

    private void stopObservingTopShelfProvider() {
        if (topShelfObserver == null) return;
        getContentResolver().unregisterContentObserver(topShelfObserver);
        topShelfObserver = null;
        mainHandler.removeCallbacks(refreshTopShelfAfterProviderChange);
    }

    private void loadTopShelfData(boolean force) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (!force && lastTopShelfLoadAt != 0 && now - lastTopShelfLoadAt < 5000) return;
        lastTopShelfLoadAt = now;
        if (!isStarted || !shelfReads.request()) return;
        topShelfWorker.execute(() -> {
            Map<String, TopShelfRepository.Shelf> result = TopShelfRepository.load(this);
            runOnUiThread(() -> {
                boolean repeat = shelfReads.finish();
                if (closed || !isStarted) return;
                if (repeat) {
                    loadTopShelfData(true);
                    return;
                }
                boolean cardsHadFocus = topShelfCards.hasFocus();
                for (Map.Entry<String, TopShelfRepository.Shelf> entry : result.entrySet()) {
                    TopShelfRepository.Shelf previous = topShelfCache.get(entry.getKey());
                    if (entry.getValue().sameContent(previous)) entry.setValue(previous);
                }
                topShelfCache.clear();
                topShelfCache.putAll(result);
                scheduleWarmup();
                Tile selected = selectedTile();
                if (selected != null && selected.shelfTile) {
                    showPreview(selected.entry);
                } else if (cardsHadFocus && preview != null) {
                    showPreview(preview);

                }
            });
        });
    }

    private void buildHome() {
        Configuration config = getResources().getConfiguration();
        boolean wide = config.screenWidthDp >= 600;
        boolean shortScreen = config.screenHeightDp < 480;
        int horizontal = wide ? dp(config.screenWidthDp * .021f) : dp(16);
        gridViewportWidth = dp(config.screenWidthDp) - 2 * horizontal;
        columns = wide ? 6 : config.screenWidthDp >= 420 ? 4 : 3;
        maxColumns = columns;
        tileHeight = wide ? dp(config.screenHeightDp * .139f) : dp(shortScreen ? 58 : 70);
        int dockInset = wide ? dp(config.screenWidthDp * .025f) : dp(10);
        dockContentWidth = dp(config.screenWidthDp) - 2 * horizontal - 2 * dockInset;
        dockTileGap = wide ? dp(config.screenWidthDp * .024f) : dp(8);
        dockTileWidth = Math.max(dp(48), (dp(config.screenWidthDp) - 2 * horizontal
                - 2 * dockInset - (columns - 1) * dockTileGap) / columns);
        activeDockTileWidth = dockTileWidth;
        activeDockTileHeight = tileHeight;
        activeDockTileGap = dockTileGap;
        int gap = dp(wide ? 12 : 8);
        FrameLayout root = new FrameLayout(this);
        rootView = root;
        root.setBackgroundColor(0xFF101010);
        wallpaperView = new ImageView(this);
        wallpaperView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        wallpaperView.setImageResource(R.drawable.wallpaper);
        readyWallpaper = ((BitmapDrawable) wallpaperView.getDrawable()).getBitmap();
        root.addView(wallpaperView, matchFrame());

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setClipChildren(false);
        page.setClipToPadding(false);
        page.setPadding(horizontal, dp(shortScreen ? 12 : 26), horizontal,
                wide ? dp(config.screenHeightDp * .06f) : dp(8));
        if (wide) {
            homeScroll = new ScrollView(this) {
                @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) {
                    // Remote navigation scrolls to a whole row in selectLibraryIndex.
                    return isInTouchMode() ? super.computeScrollDeltaToGetChildRectOnScreen(rect) : 0;
                }
            };
            homeScroll.setFillViewport(true);
            homeScroll.setVerticalScrollBarEnabled(false);
            homeScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            homeScroll.setClipChildren(false);
            homeScroll.setClipToPadding(false);
            homeScroll.addView(page, new ScrollView.LayoutParams(-1, -2));
            homeScroll.setOnScrollChangeListener((View view, int scrollX, int scrollY,
                                                  int oldScrollX, int oldScrollY) -> updateGlassBounds());
            root.addView(homeScroll, matchFrame());
        } else {
            root.addView(page, matchFrame());
        }

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        brand = label(18, INK, true);
        brand.setText(R.string.brand);
        brand.setLetterSpacing(.065f);
        top.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));

        LinearLayout status = new LinearLayout(this);
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setPadding(dp(13), 0, dp(4), 0);
        status.setBackground(statusBackground());
        status.setFocusable(true);
        status.setId(View.generateViewId());
        statusControl = status;
        status.setContentDescription(getString(R.string.control_center));
        status.setOnClickListener(view -> showControlCenter());
        top.addView(status, new LinearLayout.LayoutParams(-2, dp(34)));

        TextClock clock = new TextClock(this);
        clock.setTextColor(INK);
        clock.setTextSize(15);
        clock.setGravity(Gravity.CENTER);
        status.addView(clock, new LinearLayout.LayoutParams(-2, -1));

        TextView avatar = label(13, 0xFF132D39, true);
        avatar.setText("Q");
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(round(0xFFB6E3DF, 50));
        avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams avatarLayout = new LinearLayout.LayoutParams(dp(26), dp(26));
        avatarLayout.setMarginStart(dp(8));
        status.addView(avatar, avatarLayout);
        page.addView(top, new LinearLayout.LayoutParams(-1, dp(44)));

        hero = new FrameLayout(this);
        hero.setForegroundGravity(Gravity.FILL);
        LinearLayout copy = new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        copy.setPadding(dp(2), dp(14), dp(8), dp(12));
        copy.setGravity(Gravity.CENTER);
        heroTitle = new PreviewTitle(shortScreen ? 32 : 46);
        copy.addView(heroTitle, new LinearLayout.LayoutParams(-1, dp(72)));
        topShelfArtMaxHeight = wide
                ? dp(Math.min(config.screenHeightDp * .46f, config.screenHeightDp * .60f - 77))
                : dp(config.screenHeightDp * .23f);
        topShelfCardGap = dp(wide ? config.screenWidthDp * .014f : 10);
        topShelfPanel = new LinearLayout(this);
        topShelfPanel.setOrientation(LinearLayout.VERTICAL);
        // Heading, poster and caption occupy separate bands. Avoid a full-width
        // offscreen layer just to fade this row over the wallpaper.
        topShelfPanel.forceHasOverlappingRendering(false);
        topShelfPanel.setVisibility(View.GONE);
        topShelfScroll = new HorizontalScrollView(this);
        topShelfScroll.setHorizontalScrollBarEnabled(false);
        topShelfScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        topShelfScroll.setFocusable(false);
        topShelfScroll.setOnScrollChangeListener((View view, int x, int y, int oldX, int oldY) ->
                scheduleShelfArtwork());
        topShelfPanel.addView(topShelfScroll, new LinearLayout.LayoutParams(-1, -2));

        topShelfCards = new LinearLayout(this);
        topShelfScroll.addView(topShelfCards, new FrameLayout.LayoutParams(-2, -2));
        FrameLayout.LayoutParams shelfLayout = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL);
        hero.addView(copy, matchFrame());
        hero.addView(topShelfPanel, shelfLayout);
        hero.setOnClickListener(view -> {
            if (preview != null) open(preview);
        });
        hero.setOnFocusChangeListener((view, focused) -> heroTitle.setAlpha(focused ? 1f : .85f));
        hero.setAlpha(0f);
        hero.setClickable(false);
        hero.setFocusable(false);
        LinearLayout.LayoutParams heroLayout = wide
                ? new LinearLayout.LayoutParams(-1, dp(config.screenHeightDp * .60f))
                : new LinearLayout.LayoutParams(-1, 0, 1);
        page.addView(hero, heroLayout);

        dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setPadding(dockInset, 0, dockInset, 0);
        dock.setGravity(Gravity.CENTER);
        dock.setClipChildren(false);
        dock.setClipToPadding(false);
        dock.setBackground(simpleDockBackground());
        dock.setVisibility(View.VISIBLE);
        LinearLayout.LayoutParams dockLayout = new LinearLayout.LayoutParams(-1,
                wide ? dp(config.screenHeightDp * .212f) : tileHeight + dp(28));
        dockHost = new FrameLayout(this);
        dockHost.setClipChildren(false);
        dockHost.setVisibility(View.VISIBLE);
        dockHost.addView(dock, matchFrame());
        if (!wide) page.addView(dockHost, dockLayout);

        FrameLayout library = new FrameLayout(this);
        grid = new GridView(this);
        grid.setNumColumns(columns);
        grid.setStretchMode(wide ? GridView.NO_STRETCH : GridView.STRETCH_COLUMN_WIDTH);
        if (wide) {
            grid.setColumnWidth(dockTileWidth);
            grid.setGravity(Gravity.CENTER_HORIZONTAL);
            grid.setHorizontalSpacing(dockTileGap);
            int rowWidth = columns * dockTileWidth + (columns - 1) * dockTileGap;
            int sideInset = Math.max(0, (gridViewportWidth - rowWidth) / 2);
            grid.setPadding(sideInset, 0, sideInset, 0);
        } else {
            grid.setGravity(Gravity.CENTER);
            grid.setHorizontalSpacing(gap);
        }
        grid.setVerticalSpacing(dp(10));
        grid.setDrawSelectorOnTop(true);
        grid.setSelector(focusStroke(13));
        grid.setVerticalScrollBarEnabled(false);
        grid.setOverScrollMode(View.OVER_SCROLL_NEVER);
        grid.setFocusable(true);
        grid.setFocusableInTouchMode(false);
        adapter = new AppsAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> openLibraryEntry(libraryApps.get(position)));
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (view instanceof Tile) beginMove((Tile) view);
            return true;
        });
        empty = label(16, MUTED, false);
        empty.setGravity(Gravity.CENTER);
        empty.setText(R.string.loading);
        gridContent = new FrameLayout(this);
        gridContent.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        library.addView(gridContent, new FrameLayout.LayoutParams(-1, -2));
        library.addView(empty, matchFrame());
        int libraryTileHeight = television ? tileHeight : tileHeight + dp(23);
        int expandedHeight = libraryTileHeight + dp(29);
        int libraryHeight = Math.max(expandedHeight, (int) (config.screenHeightDp * getResources().getDisplayMetrics().density * .52f));
        libraryViewportHeight = libraryHeight;
        LinearLayout.LayoutParams libraryLayout = wide
                ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(-1, libraryHeight);
        libraryLayout.topMargin = wide ? dp(config.screenHeightDp * .037f) : dp(12);
        if (wide) page.addView(dockHost, dockLayout);
        page.addView(library, libraryLayout);
        dock.addOnLayoutChangeListener((view, left, topEdge, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> updateGlassBounds());
        root.addOnLayoutChangeListener((view, left, topEdge, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> updateGlassBounds());
        moveHint = label(12, INK, true);
        moveHint.setGravity(Gravity.CENTER);
        moveHint.setPadding(dp(18), dp(8), dp(18), dp(8));
        moveHint.setBackground(round(0xE0202B35, 22));
        moveHint.setFocusable(false);
        moveHint.setVisibility(View.GONE);
        FrameLayout.LayoutParams moveHintLayout = new FrameLayout.LayoutParams(-2, -2,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        moveHintLayout.topMargin = dp(68);
        root.addView(moveHint, moveHintLayout);
        setContentView(root);
        root.post(this::updateGlassBounds);
    }

    private void updateGlassBounds() {
        if (glassRenderer == null || glassFailed || dockHost.getVisibility() != View.VISIBLE
                || dockHost.getWidth() == 0) return;
        glassRenderer.setDockBounds(rootView.getWidth(), rootView.getHeight(), dockArea());
    }

    private android.graphics.Rect dockArea() {
        dockHost.getLocationOnScreen(dockPositionOnScreen);
        rootView.getLocationOnScreen(glassPositionOnScreen);
        int left = dockPositionOnScreen[0] - glassPositionOnScreen[0];
        int top = dockPositionOnScreen[1] - glassPositionOnScreen[1];
        return new android.graphics.Rect(left, top,
                left + dockHost.getWidth(), top + dockHost.getHeight());
    }

    // Bluetooth remotes can disappear and reappear during wake. The layout
    // does not depend on hardware keyboard presence or visibility.
    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        android.util.Log.i("QaryxHome", "Input configuration " + System.identityHashCode(this)
                + " keyboard=" + config.keyboard + " hidden=" + config.hardKeyboardHidden);
    }

    @Override protected void onStart() {
        super.onStart();
        android.util.Log.i("QaryxHome", "Activity started " + System.identityHashCode(this));
        isStarted = true;
        topShelfMode = TopShelfMode.read(preferences);
        darkShelf = preferences.getBoolean(DARK_SHELF, true);
        if (preview != null) showPreview(preview);
        scheduleShelfArtwork();
        scheduleWarmup();
        if (glassRenderer != null) glassRenderer.redrawRetainedDock(dockGlass);
        if (initialHomeDrawn) startTopShelf();
        attachGlassIfReady();
    }

    private void startTopShelf() {
        if (!isStarted || !television) return;
        if (checkSelfPermission("android.permission.READ_TV_LISTINGS")
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            observeTopShelfProvider();
            loadTopShelfData(refreshTopShelfOnReturn);
        } else {
            ensureTopShelfPermission();
        }
        refreshTopShelfOnReturn = false;
    }

    private void afterInitialHomeDraw() {
        if (closed) return;
        initialHomeDrawn = true;
        reportFullyDrawn();
        android.util.Log.i("QaryxHome", "Catalog drawn, tiles interactive");
        mainHandler.post(startInitialTopShelf);
        wallpaperView.post(this::attachGlassIfReady);
    }

    private void attachGlassIfReady() {
        if (closed || !isStarted || !initialHomeDrawn || glassFailed || glassRenderer != null || readyWallpaper == null) return;
        glassRenderer = new GlassRenderer(this, readyWallpaper, this::onGlassSetupFailure);
        readyWallpaper = null;
        glassRenderer.setBackdropColor(backdropColor);
        dockGlass = glassRenderer.createDockTexture(this, ready -> {
            if (closed || glassFailed || glassDrawn == ready) return;
            glassDrawn = ready;
            dock.setBackground(ready ? null : simpleDockBackground());
            android.util.Log.i("QaryxHome", "Dock surface ready=" + ready);
        });
        dockHost.addView(dockGlass, 0, matchFrame());
        updateGlassBounds();
    }

    @Override protected void onStop() {
        android.util.Log.i("QaryxHome", "Activity stopped " + System.identityHashCode(this));
        isStarted = false;
        rootView.removeCallbacks(warmShelf);
        if (glassRenderer != null) glassRenderer.cancelDockFrame();
        lastTopShelfLoadAt = 0;
        if (homeScrollMotion != null) homeScrollMotion.cancel();
        mainHandler.removeCallbacks(startInitialTopShelf);
        stopObservingTopShelfProvider();
        mainHandler.removeCallbacks(beginMovePress);
        if (pressedTile != null) pressedTile.setPressed(false);
        pressedTile = null;
        suppressSelectUp = false;
        if (moveMode) clearMoveMode();
        if (controlCenter != null) controlCenter.dismiss();
        super.onStop();
    }

    private void loadApps(boolean reloadAssets) {
        Set<String> invalidated = new HashSet<>(changedPackages);
        changedPackages.clear();
        int generation = ++loadGeneration;
        catalogWorker.execute(() -> {
            android.content.pm.PackageManager pm = getPackageManager();
            List<AppCatalog.Entry> result = AppCatalog.load(pm, getPackageName(), television,
                    reloadAssets ? java.util.Collections.emptyList() : workerCatalog, invalidated);
            workerCatalog = result;
            runOnUiThread(() -> {
                if (closed || generation != loadGeneration) return;
                artworkTargets.clear();
                catalog = result;
                empty.setText(R.string.no_apps);
                updateApps(null);
                if (firstCatalog && !interacted && !shortcuts.isEmpty() && !grid.isInTouchMode()) {
                    shortcuts.get(0).requestFocus();
                }
                if (firstCatalog) {
                    firstCatalog = false;
                    rootView.getViewTreeObserver().addOnDrawListener(new android.view.ViewTreeObserver.OnDrawListener() {
                        private boolean posted;

                        @Override public void onDraw() {
                            if (posted) return;
                            posted = true;
                            rootView.postOnAnimation(() -> {
                                if (rootView.getViewTreeObserver().isAlive()) {
                                    rootView.getViewTreeObserver().removeOnDrawListener(this);
                                }
                                afterInitialHomeDraw();
                            });
                        }
                    });
                }
            });
        });
    }

    private void updateApps(String keep) {
        if (moveMode) cancelMove();
        int oldPosition = grid.getSelectedItemPosition();
        if (keep == null && oldPosition >= 0 && oldPosition < libraryApps.size()) {
            keep = libraryApps.get(oldPosition).key;
        }
        View focused = getCurrentFocus();
        boolean restoreDock = shortcuts.contains(focused);
        if (restoreDock && focused instanceof Tile) keep = ((Tile) focused).entry.key;
        apps.clear();
        apps.addAll(catalog);
        apps.sort((left, right) -> Boolean.compare(isFavorite(right), isFavorite(left)));
        rebuildDock(keep, restoreDock);
        groupNewUtilities();
        libraryApps.clear();
        folderTiles.clear();
        Set<AppFolders.Folder> visibleFolders = new HashSet<>();
        ArrayList<AppCatalog.Entry> ordered = new ArrayList<>(apps);
        Map<String, Integer> ranks = new HashMap<>();
        for (int i = 0; i < libraryOrder.size(); i++) ranks.put(libraryOrder.get(i), i);
        ordered.sort((left, right) -> Integer.compare(
                ranks.getOrDefault(left.key, Integer.MAX_VALUE),
                ranks.getOrDefault(right.key, Integer.MAX_VALUE)));
        for (AppCatalog.Entry entry : ordered) {
            if (dockKeys.contains(entry.key)) continue;
            AppFolders.Folder folder = appFolders.containing(entry.key);
            if (folder == null) {
                libraryApps.add(entry);
            } else if (visibleFolders.add(folder)) {
                folderTiles.put(entry.key, folder);
                libraryApps.add(entry);
            }
        }
        empty.setVisibility(libraryApps.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
        updateGridContentHeight();
        int position = 0;
        for (int index = 0; index < libraryApps.size(); index++) {
            String itemKey = libraryApps.get(index).key;
            AppFolders.Folder folder = folderTiles.get(itemKey);
            if (itemKey.equals(keep) || (folder != null && folder.members.contains(keep))) {
                position = index;
                break;
            }
        }
        if (!libraryApps.isEmpty()) grid.setSelection(position);
        updateRecent();
        if (focused == null || (libraryApps.isEmpty() && focused == grid)) {
            if (shortcuts.isEmpty()) statusFocus();
            else shortcuts.get(0).requestFocus();
        }
    }

    private void rebuildDock(String keep, boolean restoreFocus) {
        shortcuts.clear();
        dockKeys.clear();
        dock.removeAllViews();
        dock.setVisibility(View.VISIBLE);
        dockHost.setVisibility(View.VISIBLE);
        java.util.Map<String, AppCatalog.Entry> entriesByKey = new java.util.HashMap<>();
        for (AppCatalog.Entry entry : apps) entriesByKey.put(entry.key, entry);
        if (!dockOrderConfigured) {
            dockOrder.clear();
            for (AppCatalog.Entry entry : apps) {
                if (dockOrder.size() == maxColumns) break;
                if (isMediaApp(entry) && appFolders.containing(entry.key) == null) dockOrder.add(entry.key);
            }
            dockOrderConfigured = true;
            persistDockOrder();
        } else {
            boolean changed = dockOrder.removeIf(key -> !entriesByKey.containsKey(key));
            if (changed) persistDockOrder();
        }
        int count = dockOrder.size();
        float scale = 1f;
        int unscaledWidth = count * dockTileWidth + Math.max(0, count - 1) * dockTileGap;
        if (count > maxColumns && unscaledWidth > dockContentWidth && unscaledWidth > 0) {
            // Leave a pixel of rounding headroom so the last tile never clips the glass edge.
            scale = Math.max(0f, dockContentWidth - dp(1)) / (float) unscaledWidth;
        }
        activeDockTileWidth = Math.max(1, (int) (dockTileWidth * scale));
        activeDockTileHeight = Math.max(1, (int) (tileHeight * scale));
        activeDockTileGap = Math.max(0, (int) (dockTileGap * scale));
        for (String key : dockOrder) {
            AppCatalog.Entry entry = entriesByKey.get(key);
            if (entry == null) continue;
            Tile tile = new Tile(true);
            tile.bind(entry);
            tile.setFocusable(true);
            tile.setOnClickListener(view -> open(entry));
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(
                    activeDockTileWidth, activeDockTileHeight);
            if (!shortcuts.isEmpty()) layout.setMarginStart(activeDockTileGap);
            dock.addView(tile, layout);
            shortcuts.add(tile);
            dockKeys.add(entry.key);
        }
        if (restoreFocus) {
            for (Tile shortcut : shortcuts) {
                if (shortcut.entry.key.equals(keep)) {
                    shortcut.requestFocus();
                    return;
                }
            }
            if (!shortcuts.isEmpty()) shortcuts.get(0).requestFocus();
            else statusFocus();
        }
    }

    private void groupNewUtilities() {
        Set<String> seen = new HashSet<>(preferences.getStringSet("grouped_utilities", java.util.Collections.emptySet()));
        AppFolders.Folder utilities = null;
        for (AppFolders.Folder folder : appFolders.folders) {
            if (folder.utilities) {
                utilities = folder;
                break;
            }
        }
        boolean seenChanged = false;
        boolean folderChanged = false;
        for (AppCatalog.Entry entry : apps) {
            if (isMediaApp(entry) || !isSystemUtility(entry) || !seen.add(entry.key)) continue;
            seenChanged = true;
            if (dockKeys.contains(entry.key) || isFavorite(entry) || libraryOrder.contains(entry.key)
                    || appFolders.containing(entry.key) != null) continue;
            if (utilities == null) {
                utilities = new AppFolders.Folder(getString(R.string.utilities_folder));
                utilities.utilities = true;
                appFolders.folders.add(utilities);
            }
            utilities.members.add(entry.key);
            folderChanged = true;
        }
        if (folderChanged) appFolders.save();
        if (seenChanged) preferences.edit().putStringSet("grouped_utilities", seen).apply();
    }

    private boolean isSystemUtility(AppCatalog.Entry entry) {
        String pkg = entry.component.getPackageName().toLowerCase(java.util.Locale.ROOT);
        if (pkg.equals(getPackageName())) return true;
        if (isDeviceSettings(entry)) return true;
        int appFlags = entry.info.activityInfo.applicationInfo.flags;
        if ((appFlags & (android.content.pm.ApplicationInfo.FLAG_SYSTEM
                | android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) return true;
        return PackageRoles.utility(pkg, entry.label);
    }

    private boolean isMediaApp(AppCatalog.Entry entry) {
        return PackageRoles.media(entry.component.getPackageName(), entry.label);
    }

    private boolean isDeviceSettings(AppCatalog.Entry entry) {
        String packageName = entry.component.getPackageName();
        return "com.android.settings".equals(packageName)
                || "com.android.tv.settings".equals(packageName)
                || "com.google.android.tv.settings".equals(packageName);
    }

    private boolean isFavorite(AppCatalog.Entry entry) {
        return favorites.contains(entry.component.getPackageName());
    }

    private void persistDockOrder() {
        preferences.edit().putString("dock_order", TextUtils.join("\n", dockOrder)).apply();
    }

    private void beginMove(Tile tile) {
        if (moveMode || tile.entry == null || tile.getWidth() == 0) return;
        movingTile = tile;
        movingFromDock = tile.shelfTile;
        movingFolder = !tile.shelfTile && folderTiles.containsKey(tile.entry.key);
        movingEntry = tile.entry;
        moveSourceDockIndex = movingFromDock ? shortcuts.indexOf(tile) : -1;
        moveSourceLibraryIndex = movingFromDock ? -1 : grid.getSelectedItemPosition();
        moveTargetDock = movingFromDock;
        moveTargetIndex = Math.max(0, movingFromDock ? moveSourceDockIndex : moveSourceLibraryIndex);
        moveMode = true;

        movePreview = new Tile(true);
        movePreview.bind(movingEntry, movingFolder ? folderTiles.get(movingEntry.key) : null);
        movePreview.setFocusable(false);
        movePreview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        GradientDrawable rim = round(Color.TRANSPARENT, 13);
        rim.setStroke(dp(2), 0xFFB6E3DF);
        movePreview.setForeground(rim);
        movePreview.setTranslationZ(dp(10));
        movePreview.setScaleX(.94f);
        movePreview.setScaleY(.94f);
        rootView.addView(movePreview, new FrameLayout.LayoutParams(dockTileWidth, tileHeight));
        movingTile.setAlpha(.38f);
        moveHint.setVisibility(View.VISIBLE);
        updateMoveHint();
        renderMoveTarget();
    }

    private boolean canMoveIntoDock() {
        return !movingFolder;
    }

    private void updateMoveHint() {
        int hint = isReplacingDockTile() ? R.string.move_hint_dock_swap
                : moveTargetDock ? R.string.move_hint_dock
                : canMoveIntoDock() ? R.string.move_hint_library : R.string.move_hint_grid_only;
        moveHint.setText(hint);
    }

    private boolean isReplacingDockTile() {
        return moveTargetDock && !movingFromDock && dockOrder.size() >= maxColumns;
    }

    private void renderMoveTarget() {
        if (!moveMode || movePreview == null) return;
        rootView.getLocationOnScreen(moveRootPosition);
        int width = dockTileWidth;
        int height = tileHeight;
        float centerX;
        float centerY;
        if (moveTargetDock) {
            dock.getLocationOnScreen(moveTargetPosition);
            boolean fixedCount = movingFromDock || isReplacingDockTile();
            int count = dockOrder.size() + (fixedCount ? 0 : 1);
            width = fixedCount ? activeDockTileWidth : dockTileWidth;
            height = fixedCount ? activeDockTileHeight : tileHeight;
            int gap = fixedCount ? activeDockTileGap : dockTileGap;
            int rowWidth = count * width + Math.max(0, count - 1) * gap;
            int visualIndex = dock.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL
                    ? count - 1 - moveTargetIndex : moveTargetIndex;
            centerX = moveTargetPosition[0] + (dock.getWidth() - rowWidth) / 2f
                    + visualIndex * (width + gap) + width / 2f;
            centerY = moveTargetPosition[1] + dock.getHeight() / 2f;
        } else {
            int childIndex = moveTargetIndex - grid.getFirstVisiblePosition();
            View child = childIndex >= 0 && childIndex < grid.getChildCount() ? grid.getChildAt(childIndex) : null;
            if (child != null) {
                child.getLocationOnScreen(moveTargetPosition);
                width = child.getWidth();
                height = child.getHeight();
                centerX = moveTargetPosition[0] + width / 2f;
                centerY = moveTargetPosition[1] + height / 2f;
            } else {
                if (!libraryApps.isEmpty()) return;
                gridContent.getLocationOnScreen(moveTargetPosition);
                int start = grid.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL
                        ? grid.getWidth() - grid.getPaddingRight() - width : grid.getPaddingLeft();
                centerX = moveTargetPosition[0] + start + width / 2f;
                centerY = moveTargetPosition[1] + height / 2f;
            }
        }
        float x = centerX - moveRootPosition[0] - dockTileWidth / 2f;
        float y = centerY - moveRootPosition[1] - tileHeight / 2f;
        float scaleX = 1.04f * width / dockTileWidth;
        float scaleY = 1.04f * height / tileHeight;
        if (movePreview.getWidth() == 0) {
            movePreview.setTranslationX(x);
            movePreview.setTranslationY(y);
        }
        boolean crossesRows = Math.abs(y - movePreview.getTranslationY()) > dp(42);
        boolean hasCounterpart = displacedPreview != null && displacedPreview.getAlpha() > 0;
        animateMovingTile(movePreview, x, y, scaleX, scaleY,
                crossesRows, crossesRows && hasCounterpart ? -1 : 0, null);
    }

    private void moveTarget(boolean toDock) {
        boolean wasReplacing = isReplacingDockTile();
        moveTargetDock = toDock;
        if (toDock) {
            libraryTargetBeforeDock = moveTargetIndex;
            moveTargetIndex = isReplacingDockTile() ? dockOrder.size() - 1
                    : Math.min(dockOrder.size() - (movingFromDock ? 1 : 0), moveTargetIndex % columns);
            if (isReplacingDockTile()) {
                // Keep both rows in view so the displaced tile can be seen landing.
                moveVisibleArea.set(0, 0, dock.getWidth(), dock.getHeight());
                dock.requestRectangleOnScreen(moveVisibleArea, true);
                showDisplacedTile();
            } else if (homeScroll != null) {
                homeScroll.scrollTo(0, 0);
            }
            renderMoveTarget();
        } else {
            if (wasReplacing) {
                moveTargetIndex = libraryTargetBeforeDock;
            } else {
                moveTargetIndex = Math.min(Math.max(0, libraryApps.size() - 1), moveTargetIndex);
            }
            revealMoveTarget();
        }
        updateMoveHint();
    }

    private void showDisplacedTile() {
        displacedDockTile = shortcuts.get(shortcuts.size() - 1);
        rootView.getLocationOnScreen(moveRootPosition);
        if (displacedPreview == null) {
            displacedPreview = new Tile(true);
            displacedPreview.bind(displacedDockTile.entry);
            displacedPreview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            displacedPreview.setTranslationZ(dp(8));
            rootView.addView(displacedPreview, new FrameLayout.LayoutParams(dockTileWidth, tileHeight));
            displacedPreview.setAlpha(0f);
        }
        if (displacedPreview.getAlpha() == 0f) {
            displacedDockTile.getLocationOnScreen(moveTargetPosition);
            displacedPreview.setTranslationX(moveTargetPosition[0] - moveRootPosition[0]
                    + (displacedDockTile.getWidth() - dockTileWidth) / 2f);
            displacedPreview.setTranslationY(moveTargetPosition[1] - moveRootPosition[1]
                    + (displacedDockTile.getHeight() - tileHeight) / 2f);
            displacedPreview.setScaleX(displacedDockTile.getWidth() / (float) dockTileWidth);
            displacedPreview.setScaleY(displacedDockTile.getHeight() / (float) tileHeight);
        }
        displacedPreview.setAlpha(1f);
        displacedDockTile.setAlpha(0f);
        if (movingTile != null && movingTile.isAttachedToWindow()) {
            movingTile.setAlpha(0f);
            animateDisplacedTile(movingTile, false);
        } else {
            displacedPreview.setAlpha(0f);
        }
        shiftDockForReplacement();
    }

    private void returnDisplacedTile() {
        if (displacedPreview == null) return;
        if (movingTile != null) movingTile.setAlpha(.38f);
        shiftDockForReplacement();
        animateDisplacedTile(displacedDockTile, true);
    }

    private void animateDisplacedTile(Tile destination, boolean returning) {
        rootView.getLocationOnScreen(moveRootPosition);
        destination.getLocationOnScreen(moveTargetPosition);
        float x = moveTargetPosition[0] - moveRootPosition[0]
                + (destination.getWidth() - dockTileWidth) / 2f;
        float y = moveTargetPosition[1] - moveRootPosition[1]
                + (destination.getHeight() - tileHeight) / 2f;
        Tile preview = displacedPreview;
        animateMovingTile(preview, x, y, destination.getWidth() / (float) dockTileWidth,
                destination.getHeight() / (float) tileHeight, true, 1, () -> {
                    if (returning && displacedPreview == preview && !moveTargetDock) restoreDisplacedTile();
                });
    }

    private void animateMovingTile(Tile tile, float x, float y, float scaleX, float scaleY,
                                   boolean crossesRows, int arcSide, Runnable onEnd) {
        tile.cancelTravel();
        float startX = tile.getTranslationX();
        float startY = tile.getTranslationY();
        float dx = x - startX;
        float dy = y - startY;
        float distance = (float) Math.hypot(dx, dy);
        long duration = crossesRows
                ? Math.min(245, 155 + Math.round(90 * distance / Math.max(1, rootView.getWidth() * .72f)))
                : 135;
        android.view.ViewPropertyAnimator motion = tile.animate().scaleX(scaleX).scaleY(scaleY)
                .setInterpolator(TILE_MOTION).setDuration(duration).withEndAction(onEnd);
        if (arcSide != 0 && distance > dp(68)) {
            float bow = arcSide * Math.min(dp(94), distance * .25f);
            float midX = (startX + x) * .5f;
            float midY = (startY + y) * .5f;
            if (Math.abs(dx) >= dp(90)) midY += bow;
            else midX += bow;
            Path path = new Path();
            path.moveTo(startX, startY);
            path.quadTo(midX, midY, x, y);
            tile.travel = ObjectAnimator.ofFloat(tile, View.TRANSLATION_X, View.TRANSLATION_Y, path);
            tile.travel.setDuration(duration);
            tile.travel.setInterpolator(TILE_MOTION);
            tile.travel.start();
        } else {
            motion.translationX(x).translationY(y);
        }
        motion.start();
    }

    private void shiftDockForReplacement() {
        int step = activeDockTileWidth + activeDockTileGap;
        if (dock.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) step = -step;
        boolean replacing = isReplacingDockTile();
        for (int i = 0; i + 1 < shortcuts.size(); i++) {
            Tile tile = shortcuts.get(i);
            float offset = replacing && i >= moveTargetIndex ? step : 0;
            tile.animate().cancel();
            if (tile.getTranslationX() != offset) {
                tile.animate().translationX(offset).setDuration(135).setInterpolator(TILE_MOTION).start();
            }
        }
    }

    private void restoreDisplacedTile() {
        displacedPreview.setAlpha(0f);
        if (displacedDockTile != null) {
            displacedDockTile.setAlpha(1f);
            displacedDockTile = null;
        }
        for (Tile shortcut : shortcuts) {
            shortcut.animate().cancel();
            shortcut.setTranslationX(0);
        }
    }

    private void clearDisplacedTile() {
        if (displacedPreview == null) return;
        displacedPreview.cancelTravel();
        restoreDisplacedTile();
        rootView.removeView(displacedPreview);
        displacedPreview = null;
    }

    private void updateMovePreview() {
        if (!moveMode || moveTargetDock) return;
        int childIndex = moveTargetIndex - grid.getFirstVisiblePosition();
        if (homeScroll != null) {
            scrollLibraryRow(moveTargetIndex);
        } else if (childIndex >= 0 && childIndex < grid.getChildCount()) {
            View child = grid.getChildAt(childIndex);
            moveVisibleArea.set(0, 0, child.getWidth(), child.getHeight());
            child.requestRectangleOnScreen(moveVisibleArea, true);
        }
        renderMoveTarget();
        if (displacedPreview != null && (movingTile == null || movingTile.getAlpha() == 0f)) returnDisplacedTile();
    }

    private void revealMoveTarget() {
        if (!libraryApps.isEmpty()) grid.setSelection(moveTargetIndex);
        grid.removeCallbacks(updateMovePreview);
        grid.post(updateMovePreview);
        if (libraryApps.isEmpty()) {
            moveVisibleArea.set(0, 0, gridContent.getWidth(), tileHeight);
            gridContent.requestRectangleOnScreen(moveVisibleArea, true);
        }
    }

    private void stepMoveTarget(int delta) {
        int last = moveTargetDock ? dockOrder.size() - (movingFromDock || isReplacingDockTile() ? 1 : 0)
                : Math.max(0, libraryApps.size() - 1);
        int target = Math.max(0, Math.min(last, moveTargetIndex + delta));
        if (target == moveTargetIndex) return;
        moveTargetIndex = target;
        if (moveTargetDock) {
            if (isReplacingDockTile()) shiftDockForReplacement();
            renderMoveTarget();
        } else revealMoveTarget();
    }

    private void commitMove() {
        if (!moveMode || movingEntry == null) return;
        AppCatalog.Entry entry = movingEntry;
        boolean placedInDock = moveTargetDock;
        boolean replacing = isReplacingDockTile();
        String displacedKey = replacing ? dockOrder.remove(dockOrder.size() - 1) : null;
        if (movingFromDock) dockOrder.remove(entry.key);
        if (placedInDock) dockOrder.add(Math.min(moveTargetIndex, dockOrder.size()), entry.key);
        SharedPreferences.Editor change = preferences.edit()
                .putString("dock_order", TextUtils.join("\n", dockOrder));
        if (!placedInDock || replacing) {
            ArrayList<String> order = new ArrayList<>();
            for (AppCatalog.Entry item : libraryApps) {
                if (!item.key.equals(entry.key)) order.add(item.key);
                else if (replacing) order.add(displacedKey);
            }
            if (!placedInDock) order.add(Math.min(moveTargetIndex, order.size()), entry.key);
            // Keep the relative ranks of hidden folder members for later extraction.
            for (String key : libraryOrder) {
                if (!key.equals(displacedKey) && !key.equals(entry.key) && !order.contains(key)) order.add(key);
            }
            libraryOrder.clear();
            libraryOrder.addAll(order);
            change.putString("library_order", TextUtils.join("\n", libraryOrder));
        }
        change.apply();
        clearMoveMode();
        updateApps(entry.key);
        if (placedInDock) {
            for (Tile shortcut : shortcuts) {
                if (shortcut.entry.key.equals(entry.key)) {
                    shortcut.requestFocus();
                    break;
                }
            }
            if (homeScroll != null) homeScroll.scrollTo(0, 0);
        } else {
            int index = 0;
            for (int i = 0; i < libraryApps.size(); i++) {
                if (libraryApps.get(i).key.equals(entry.key)) { index = i; break; }
            }
            selectLibraryIndex(index);
        }
    }

    private void cancelMove() {
        int sourceIndex = moveSourceLibraryIndex;
        Tile source = movingTile;
        boolean fromDock = movingFromDock;
        clearMoveMode();
        if (fromDock && source != null && source.isShown()) {
            source.requestFocus();
            if (homeScroll != null) homeScroll.scrollTo(0, 0);
        } else if (sourceIndex >= 0 && !libraryApps.isEmpty()) {
            selectLibraryIndex(Math.min(sourceIndex, libraryApps.size() - 1));
        }
    }

    private void openMoveActions() {
        if (!moveMode) return;
        AppCatalog.Entry entry = movingEntry;
        cancelMove();
        grid.postOnAnimation(() -> {
            Tile source = selectedTile();
            if (source != null && source.entry == entry) showTileActions(source);
        });
    }

    private void clearMoveMode() {
        mainHandler.removeCallbacks(holdMoveActions);
        confirmMoveDown = false;
        moveActionsRequested = false;
        clearDisplacedTile();
        if (movingTile != null) movingTile.setAlpha(1f);
        if (movePreview != null) {
            movePreview.cancelTravel();
            rootView.removeView(movePreview);
            movePreview = null;
        }
        grid.removeCallbacks(updateMovePreview);
        moveMode = false;
        movingFromDock = false;
        movingFolder = false;
        moveTargetDock = false;
        moveSourceDockIndex = -1;
        moveSourceLibraryIndex = -1;
        moveTargetIndex = 0;
        movingTile = null;
        movingEntry = null;
        moveHint.setVisibility(View.GONE);
    }

    private boolean handleMoveKey(int key) {
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int direction = key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
            if (getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) {
                direction = -direction;
            }
            stepMoveTarget(direction);
        } else if (key == KeyEvent.KEYCODE_DPAD_UP) {
            if (!moveTargetDock && moveTargetIndex >= columns) stepMoveTarget(-columns);
            else if (!moveTargetDock && canMoveIntoDock()) moveTarget(true);
        } else if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (moveTargetDock) moveTarget(false);
            else if (moveTargetIndex + columns < libraryApps.size()) stepMoveTarget(columns);
        } else {
            return false;
        }
        return true;
    }

    private void updateRecent() {
        String key = preferences.getString("recent", "");
        recent = null;
        for (AppCatalog.Entry entry : apps) {
            if (entry.key.equals(key)) {
                recent = entry;
                break;
            }
        }
        if (preview == null) showPreview(recent);
    }

    private void showPreview(AppCatalog.Entry entry) {
        boolean changed = preview != entry;
        preview = entry;
        TopShelfRepository.Shelf shelf = entry == null ? null
                : topShelfCache.get(entry.component.getPackageName());
        if (entry != null && entry.component.getPackageName().contains("youtube")) shelf = null;
        renderTopShelfCards(shelf);
        if (!changed) return;
        hero.setAlpha(entry == null ? 0f : 1f);
        heroTitle.setPreview(entry == null ? "" : entry.label,
                entry == null ? null : entry.icon);
        hero.setContentDescription(entry == null ? null : entry.label);
    }

    // Keep only the first screen of inactive rows. A shelf keeps its identity
    // across provider refreshes only when all displayed content is unchanged.
    private final class ShelfRow {
        final TopShelfRepository.Shelf shelf;
        final TopShelfMode mode = topShelfMode;
        final LinearLayout cards = new LinearLayout(HomeActivity.this);
        final List<ShelfArtwork> artwork = new ArrayList<>();
        final List<TopShelfRepository.Section> sections = new ArrayList<>();
        final int artHeight;
        int count, sectionIndex, cardIndex, width, firstScreen;

        ShelfRow(TopShelfRepository.Shelf shelf) {
            this.shelf = shelf;
            cards.setClipChildren(false);
            for (TopShelfRepository.Section section : shelf.sections) {
                if (!mode.includes(section) || section.cards.isEmpty()) continue;
                sections.add(section);
                count += section.cards.size();
            }
            artHeight = Math.round(topShelfArtMaxHeight * (count >= 7 ? .80f : count >= 4 ? .90f : 1f));
            cards.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (activeRow == this) scheduleShelfArtwork();
            });
        }

        boolean needsFirstScreen() {
            return artwork.size() < count && width < gridViewportWidth;
        }

        void append() {
            TopShelfRepository.Section section = sections.get(sectionIndex);
            TopShelfRepository.Card card = section.cards.get(cardIndex);
            String heading = "";
            int headingWidth = 0;
            if (cardIndex == 0) {
                heading = section.watchNext ? getString(R.string.shelf_continue)
                        : section.title.isEmpty() ? getString(R.string.shelf_recommendations) : section.title;
                for (TopShelfRepository.Card member : section.cards) {
                    headingWidth += Math.round(artHeight * member.artRatio) + topShelfCardGap;
                }
                headingWidth = Math.min(gridViewportWidth, headingWidth - topShelfCardGap);
            }
            addShelfCard(this, card, heading, headingWidth, artHeight);
            width += Math.round(artHeight * card.artRatio) + topShelfCardGap;
            if (++cardIndex == section.cards.size()) {
                cardIndex = 0;
                sectionIndex++;
            }
            if (firstScreen == 0 && !needsFirstScreen()) firstScreen = artwork.size();
        }

        void trim(int keep) {
            while (artwork.size() > keep) {
                ShelfArtwork art = artwork.remove(artwork.size() - 1);
                if (art.retry != null) topShelfScroll.removeCallbacks(art.retry);
                if (pendingPrefetch == art) pendingPrefetch = null;
                art.request.cancel();
                TopShelfImageLoader.cancel(art.poster);
                cards.removeView(art.item);
                width -= art.item.getLayoutParams().width + topShelfCardGap;
                if (cardIndex == 0) cardIndex = sections.get(--sectionIndex).cards.size();
                cardIndex--;
            }
        }
    }

    private ShelfRow rowFor(TopShelfRepository.Shelf shelf) {
        for (ShelfRow row : shelfRows) {
            if (row.shelf == shelf && row.mode == topShelfMode) return row;
        }
        ShelfRow row = new ShelfRow(shelf);
        if (row.count > 0) {
            if (shelfRows.size() >= WARM_SHELVES + 1) {
                ShelfRow oldest = shelfRows.remove(shelfRows.get(0) == activeRow ? 1 : 0);
                oldest.trim(0);
            }
            shelfRows.add(row);
        }
        return row;
    }

    private void scheduleWarmup() {
        rootView.removeCallbacks(warmShelf);
        if (isStarted && !closed) rootView.postOnAnimation(warmShelf);
    }

    private void attachRow(ShelfRow row) {
        if (row == activeRow) return;
        topShelfScroll.removeView(topShelfCards);
        if (activeRow != null) activeRow.trim(activeRow.firstScreen);
        activeRow = row;
        topShelfCards = row.cards;
        topShelfScroll.addView(topShelfCards, new FrameLayout.LayoutParams(-2, -2));
    }

    private void prepareNextCard() {
        if (!isStarted || closed || gridViewportWidth <= 0) return;
        int candidates = 0;
        ShelfArtwork nextPoster = null;
        for (Tile tile : shortcuts) {
            String pkg = tile.entry.component.getPackageName();
            TopShelfRepository.Shelf shelf = topShelfCache.get(pkg);
            if (shelf == null || pkg.contains("youtube") || shelf == renderedTopShelf) continue;
            if (++candidates > WARM_SHELVES) break;
            ShelfRow row = rowFor(shelf);
            if (row.needsFirstScreen()) {
                row.append();
                View item = row.artwork.get(row.artwork.size() - 1).item;
                item.measure(View.MeasureSpec.makeMeasureSpec(item.getLayoutParams().width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                scheduleWarmup();
                return;
            }
            if (row.count == 0) continue;
            // Keep the hidden row measured so entering it only changes visibility.
            if (renderedTopShelf == null && (activeRow == null || activeRow.count == 0
                    || activeRow.mode != topShelfMode || !topShelfCache.containsValue(activeRow.shelf))) {
                topShelfPanel.setVisibility(View.INVISIBLE);
                attachRow(row);
            }
            if (pendingPrefetch != null || nextPoster != null) continue;
            for (ShelfArtwork art : row.artwork) {
                if (art.uri != null && art.request.canBegin(android.os.SystemClock.uptimeMillis())) {
                    nextPoster = art;
                    break;
                }
            }
        }
        if (nextPoster != null) loadPoster(nextPoster, true);
    }

    private void renderTopShelfCards(TopShelfRepository.Shelf shelf) {
        if (renderedTopShelf == shelf && renderedTopShelfMode == topShelfMode) {
            updateBackdrop();
            return;
        }
        boolean hadFocus = topShelfCards.hasFocus();
        int focusedCard = hadFocus ? topShelfCards.indexOfChild(getCurrentFocus()) : -1;
        renderedTopShelf = shelf;
        renderedTopShelfMode = topShelfMode;
        topShelfScroll.removeCallbacks(loadShelfArtwork);
        topShelfScroll.scrollTo(0, 0);
        if (shelf == null && activeRow != null) {
            activeRow.trim(activeRow.firstScreen);
        }
        if (shelf != null) {
            ShelfRow row = rowFor(shelf);
            while (row.needsFirstScreen() || (row.artwork.size() <= focusedCard
                    && row.artwork.size() < row.count)) row.append();
            attachRow(row);
        }
        boolean emptyRow = shelf == null || activeRow.count == 0;
        topShelfPanel.setVisibility(emptyRow ? View.INVISIBLE : View.VISIBLE);
        heroTitle.setVisibility(emptyRow ? View.VISIBLE : View.INVISIBLE);
        updateBackdrop();
        if (hadFocus) {
            if (emptyRow) returnFocusToTopShelfOrigin();
            else topShelfCards.getChildAt(Math.max(0, Math.min(focusedCard, activeRow.count - 1))).requestFocus();
        }
        scheduleShelfArtwork();
        scheduleWarmup();
    }

    private android.animation.ObjectAnimator wallpaperFade;

    private void updateBackdrop() {
        int color = topShelfPanel.getVisibility() == View.VISIBLE
                ? (darkShelf ? DARK_BACKDROP : LIGHT_BACKDROP) : 0;
        if (backdropColor == color) return;
        backdropColor = color;
        if (wallpaperFade != null) {
            wallpaperFade.removeAllListeners();
            wallpaperFade.cancel();
        }
        if (color != 0) wallpaperView.setBackgroundColor(color);
        int targetAlpha = color == 0 ? 255 : 0;
        if (initialHomeDrawn && wallpaperView.getImageAlpha() != targetAlpha) {
            wallpaperFade = android.animation.ObjectAnimator.ofInt(wallpaperView, "imageAlpha", targetAlpha);
            wallpaperFade.setDuration(220);
            if (color != 0) {
                wallpaperFade.addUpdateListener(animation ->
                        topShelfPanel.setAlpha(1f - wallpaperView.getImageAlpha() / 255f));
            }
            wallpaperFade.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator animation) {
                    topShelfPanel.setAlpha(1f);
                    android.util.Log.i("QaryxHome", "Backdrop transition ended");
                }
            });
            wallpaperFade.start();
        } else {
            wallpaperView.setImageAlpha(targetAlpha);
            topShelfPanel.setAlpha(1f);
        }
        int ink = shelfInk();
        brand.setTextColor(ink);
        statusControl.setBackground(statusBackground());
        for (ShelfRow row : shelfRows) {
            for (ShelfArtwork art : row.artwork) {
                if (art.heading != null) art.heading.setTextColor(ink);
                art.fallback.setTextColor(ink);
                art.title.setTextColor(ink);
            }
        }
        if (glassRenderer != null) glassRenderer.setBackdropColor(color);
    }

    private int shelfInk() {
        return backdropColor == LIGHT_BACKDROP ? 0xFF252832 : INK;
    }

    private static final class ShelfArtwork {
        final View item;
        final TextView fallback, heading, title;
        final ImageView poster;
        final Uri uri;
        final PosterRequest request = new PosterRequest();
        Runnable retry;

        ShelfArtwork(View item, TextView fallback, TextView heading, TextView title, ImageView poster, Uri uri) {
            this.item = item;
            this.fallback = fallback;
            this.heading = heading;
            this.title = title;
            this.poster = poster;
            this.uri = uri;
        }
    }

    private void scheduleShelfArtwork() {
        topShelfScroll.removeCallbacks(loadShelfArtwork);
        topShelfScroll.postOnAnimation(loadShelfArtwork);
    }

    private void loadVisibleShelfArtwork() {
        if (activeRow == null || !isStarted || !topShelfPanel.isShown() || topShelfScroll.getWidth() == 0) return;
        int viewport = topShelfScroll.getWidth();
        int start = topShelfScroll.getScrollX() - viewport / 3;
        int end = topShelfScroll.getScrollX() + viewport + viewport / 3;
        if ((topShelfScroll.getScrollX() > 0 || topShelfCards.hasFocus())
                && activeRow.width < end && activeRow.artwork.size() < activeRow.count) {
            activeRow.append();
        }
        for (ShelfArtwork art : activeRow.artwork) {
            if (art.uri == null || art.item.getWidth() == 0
                    || art.item.getRight() < start || art.item.getLeft() > end) continue;
            loadPoster(art, false);
        }
    }

    private void loadPoster(ShelfArtwork art, boolean speculative) {
        if (!art.request.begin(android.os.SystemClock.uptimeMillis())) return;
        if (speculative) pendingPrefetch = art;
        TopShelfImageLoader.load(this, art.uri, art.poster, art.fallback, success -> {
            if (pendingPrefetch == art) {
                pendingPrefetch = null;
                scheduleWarmup();
            }
            if (art.request.finish(success, android.os.SystemClock.uptimeMillis()) && isStarted) {
                art.retry = this::scheduleShelfArtwork;
                topShelfScroll.postDelayed(art.retry, PosterRequest.RETRY_MS);
            }
        });
    }

    private void cancelShelfArtwork() {
        rootView.removeCallbacks(warmShelf);
        topShelfScroll.removeCallbacks(loadShelfArtwork);
        for (ShelfRow row : shelfRows) row.trim(0);
        shelfRows.clear();
    }

    private void addShelfCard(ShelfRow row, TopShelfRepository.Card card, String heading, int headingWidth, int artHeight) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setClipChildren(false);
        item.setFocusable(true);
        item.setContentDescription(card.title);
        item.setOnClickListener(v -> openTopShelfCard(card));

        FrameLayout headingSlot = new FrameLayout(this);
        headingSlot.setClipChildren(false);
        TextView sectionTitle = null;
        if (!heading.isEmpty()) {
            sectionTitle = label(17, shelfInk(), true);
            sectionTitle.setText(heading);
            sectionTitle.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            headingSlot.addView(sectionTitle, new FrameLayout.LayoutParams(headingWidth, -1, Gravity.START));
        }
        item.addView(headingSlot, new LinearLayout.LayoutParams(-1, dp(36)));

        FrameLayout art = new FrameLayout(this);
        art.setBackground(round(0x162E3440, 10));
        art.setClipToOutline(true);
        TextView fallback = label(15, INK, true);
        fallback.setText(card.title);
        fallback.setTextColor(shelfInk());
        fallback.setVisibility(card.poster == null ? View.VISIBLE : View.INVISIBLE);
        fallback.setGravity(Gravity.CENTER);
        fallback.setPadding(dp(8), dp(8), dp(8), dp(8));
        art.addView(fallback, matchFrame());
        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.addView(poster, matchFrame());
        FrameLayout artSlot = new FrameLayout(this);
        artSlot.addView(art, new FrameLayout.LayoutParams(-1, artHeight, Gravity.CENTER));
        item.addView(artSlot, new LinearLayout.LayoutParams(-1, artHeight + dp(16)));

        TextView title = label(15, shelfInk(), true);
        title.setText(card.title);
        title.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setVisibility(View.INVISIBLE);
        item.addView(title, new LinearLayout.LayoutParams(-1, dp(30)));

        GradientDrawable highlight = round(Color.TRANSPARENT, 10);
        highlight.setStroke(dp(2), 0xFFD8F4FF);
        art.setScaleX(.96f);
        art.setScaleY(.96f);
        item.setOnFocusChangeListener((view, focused) -> {
            art.setForeground(focused ? highlight : null);
            art.animate().cancel();
            float scale = focused ? 1f : .96f;
            art.animate().scaleX(scale).scaleY(scale).setDuration(105).start();
            title.setVisibility(focused ? View.VISIBLE : View.INVISIBLE);
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                Math.round(artHeight * card.artRatio), -2);
        if (row.cards.getChildCount() != 0) params.setMarginStart(topShelfCardGap);
        row.cards.addView(item, params);
        row.artwork.add(new ShelfArtwork(item, fallback, sectionTitle, title, poster, card.poster));
    }

    private void returnFocusToTopShelfOrigin() {
        if (!shortcuts.isEmpty()) {
            int origin = Math.max(0, Math.min(topShelfOrigin, shortcuts.size() - 1));
            shortcuts.get(origin).requestFocus();
        }
    }

    private void openTopShelfCard(TopShelfRepository.Card card) {
        try {
            Intent intent = Intent.parseUri(card.intentUri, Intent.URI_INTENT_SCHEME);
            // Treat provider records as links supplied by the publishing app.
            if (intent.getSelector() != null
                    || (intent.getComponent() != null
                    && !card.packageName.equals(intent.getComponent().getPackageName()))) {
                throw new ActivityNotFoundException();
            }
            intent.setPackage(card.packageName);
            refreshTopShelfOnReturn = true;
            startActivity(intent);
        } catch (java.net.URISyntaxException | ActivityNotFoundException | SecurityException ignored) {
            refreshTopShelfOnReturn = false;
            Toast.makeText(this, R.string.launch_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /** Fixed size so selecting a new title does not relayout the page. */
    private final class PreviewTitle extends View {
        private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint.FontMetrics metrics = new Paint.FontMetrics();
        private final int iconSize = dp(62);
        private final int iconGap = dp(16);
        private String title = "";
        private String visibleTitle = "";
        private Drawable icon;
        private float contentWidth;

        PreviewTitle(int textSize) {
            super(HomeActivity.this);
            paint.setTextSize(android.util.TypedValue.applyDimension(
                    android.util.TypedValue.COMPLEX_UNIT_SP, textSize, getResources().getDisplayMetrics()));
            paint.setColor(INK);
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            paint.setShadowLayer(dp(9), 0, dp(2), 0xD0000000);
            paint.getFontMetrics(metrics);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setPreview(String title, Drawable icon) {
            this.title = title;
            this.icon = copyDrawable(icon);
            if (this.icon != null) this.icon.setBounds(0, 0, iconSize, iconSize);
            updateContent();
            invalidate();
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            updateContent();
        }

        private void updateContent() {
            int prefix = icon == null ? 0 : iconSize + iconGap;
            visibleTitle = TextUtils.ellipsize(title, paint, Math.max(0, getWidth() - prefix),
                    TextUtils.TruncateAt.END).toString();
            contentWidth = prefix + paint.measureText(visibleTitle);
        }

        @Override protected void onDraw(Canvas canvas) {
            float x = (getWidth() - contentWidth) * .5f;
            float y = getHeight() * .5f;
            if (icon != null) {
                int save = canvas.save();
                canvas.translate(x, y - iconSize * .5f);
                icon.draw(canvas);
                canvas.restoreToCount(save);
                x += iconSize + iconGap;
            }
            canvas.drawText(visibleTitle, x, y - (metrics.ascent + metrics.descent) * .5f, paint);
        }
    }

    private void styleDockFocus(View view, boolean focused) {
        float scale = focused ? 1.06f : 1f;
        view.animate().cancel();
        view.animate().scaleX(scale).scaleY(scale).setDuration(95).start();
    }

    private android.graphics.drawable.Drawable copyDrawable(android.graphics.drawable.Drawable asset) {
        return asset == null ? null : asset.getConstantState() == null
                ? null : asset.getConstantState().newDrawable(getResources()).mutate();
    }

    private void open(AppCatalog.Entry entry) {
        if (isDeviceSettings(entry) && TvSettingsRoutes.useTvMenu(this)) {
            showSettings();
            return;
        }
        Intent launch = Intent.makeMainActivity(entry.component)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        launch.removeCategory(Intent.CATEGORY_LAUNCHER);
        launch.addCategory(entry.tv ? Intent.CATEGORY_LEANBACK_LAUNCHER : Intent.CATEGORY_LAUNCHER);
        try {
            refreshTopShelfOnReturn = true;
            if (!openKionWithTopShelf(entry)) startActivity(launch);
            preferences.edit().putString("recent", entry.key).apply();
            updateRecent();
        } catch (ActivityNotFoundException | SecurityException exception) {
            refreshTopShelfOnReturn = false;
            Toast.makeText(this, R.string.launch_failed, Toast.LENGTH_SHORT).show();
            loadApps(true);
        }
    }

    private boolean openKionWithTopShelf(AppCatalog.Entry entry) {
        if (!"ru.mts.mtstv".equals(entry.component.getPackageName())) return false;
        // KION's alternate home screen publishes its cards to Android TV Provider.
        Intent launch = new Intent().setClassName(entry.component.getPackageName(),
                "ru.mts.mtstv.ui.LauncherActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(launch);
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    private void openLibraryEntry(AppCatalog.Entry entry) {
        AppFolders.Folder folder = folderTiles.get(entry.key);
        if (folder == null) {
            open(entry);
            return;
        }
        showFolder(folder);
    }

    private void showFolder(AppFolders.Folder folder) {
        List<AppCatalog.Entry> members = folderMembers(folder);
        if (members.isEmpty()) return;
        android.app.Dialog dialog = new android.app.Dialog(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(12), dp(20), dp(20));
        panel.setBackground(round(0xFF182532, 20));
        TextView heading = label(23, INK, true);
        heading.setText(folder.name);
        heading.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        heading.setPadding(dp(12), 0, dp(12), 0);
        heading.setBackground(appTileBackground(0xFF24384A));
        heading.setFocusable(true);
        heading.setOnClickListener(v -> promptFolderName(R.string.folder_rename, folder.name, name -> {
            folder.name = name;
            heading.setText(name);
            saveFolders(members.get(0).key);
        }));
        panel.addView(heading, new LinearLayout.LayoutParams(-1, dp(42)));

        GridView contents = new GridView(this);
        int folderColumns = rootView.getWidth() >= dp(620) && members.size() > 3 ? 4 : 3;
        contents.setNumColumns(folderColumns);
        contents.setFocusable(true);
        contents.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        contents.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        contents.setHorizontalSpacing(dp(8));
        contents.setVerticalSpacing(dp(8));
        contents.setPadding(0, dp(12), 0, dp(2));
        contents.setSelector(focusStroke(12));
        contents.setDrawSelectorOnTop(true);
        BaseAdapter folderAdapter = new BaseAdapter() {
            @Override public int getCount() { return members.size(); }
            @Override public AppCatalog.Entry getItem(int position) { return members.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                Tile tile = recycled instanceof Tile ? (Tile) recycled : new Tile(false);
                tile.bind(getItem(position), null);
                tile.setLayoutParams(new GridView.LayoutParams(-1, dp(76)));
                return tile;
            }
        };
        contents.setAdapter(folderAdapter);
        contents.setOnItemClickListener((parent, view, position, id) -> open(members.get(position)));
        contents.setOnItemLongClickListener((parent, view, position, id) -> {
            AppCatalog.Entry member = members.get(position);
            new AlertDialog.Builder(this).setTitle(member.label)
                    .setItems(new CharSequence[]{getText(R.string.folder_home)}, (menu, action) -> {
                        folder.members.remove(member.key);
                        if (folder.members.isEmpty()) appFolders.folders.remove(folder);
                        dialog.dismiss();
                        saveFolders(member.key);
                    }).show();
            return true;
        });
        int rows = (members.size() + folderColumns - 1) / folderColumns;
        panel.addView(contents, new LinearLayout.LayoutParams(-1, dp(14 + 84 * Math.min(rows, 3))));
        dialog.setContentView(panel);
        if (dialog.getWindow() != null) dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setLayout(
                Math.min(rootView.getWidth() - dp(32), dp(40 + 136 * folderColumns)), -2);
        contents.requestFocus();
    }

    private List<AppCatalog.Entry> folderMembers(AppFolders.Folder folder) {
        List<AppCatalog.Entry> members = new ArrayList<>();
        for (AppCatalog.Entry item : apps) if (folder.members.contains(item.key)) members.add(item);
        return members;
    }

    private void showTileActions(Tile tile) {
        AppCatalog.Entry entry = tile.entry;
        if (entry == null) return;
        AppFolders.Folder folder = tile.shelfTile ? null : folderTiles.get(entry.key);
        if (folder != null) {
            CharSequence[] options = {getText(R.string.folder_rename), getText(R.string.folder_remove),
                    getText(R.string.folder_dissolve), getText(R.string.app_move)};
            new AlertDialog.Builder(this).setTitle(folder.name).setItems(options, (dialog, action) -> {
                if (action == 0) {
                    promptFolderName(R.string.folder_rename, folder.name, name -> {
                        folder.name = name;
                        saveFolders(entry.key);
                    });
                } else if (action == 1) {
                    List<AppCatalog.Entry> members = folderMembers(folder);
                    CharSequence[] labels = members.stream().map(item -> item.label).toArray(CharSequence[]::new);
                    new AlertDialog.Builder(this).setTitle(R.string.folder_remove).setItems(labels, (picker, index) -> {
                        String key = members.get(index).key;
                        folder.members.remove(key);
                        if (folder.members.isEmpty()) appFolders.folders.remove(folder);
                        saveFolders(key);
                    }).show();
                } else if (action == 2) {
                    appFolders.folders.remove(folder);
                    saveFolders(entry.key);
                } else if (tile.isShown()) {
                    beginMove(tile);
                }
            }).show();
            return;
        }
        List<CharSequence> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(getText(R.string.app_move));
        actions.add(() -> {
            Tile current = selectedTile();
            if (current != null && current.entry == entry) beginMove(current);
        });
        labels.add(getText(R.string.folder_add));
        actions.add(() -> chooseFolder(entry));
        labels.add(getText(R.string.app_info));
        actions.add(() -> showActions(entry));
        new AlertDialog.Builder(this).setTitle(entry.label)
                .setItems(labels.toArray(new CharSequence[0]), (dialog, action) -> actions.get(action).run()).show();
    }

    private void chooseFolder(AppCatalog.Entry entry) {
        List<AppFolders.Folder> folders = new ArrayList<>(appFolders.folders);
        List<CharSequence> names = new ArrayList<>();
        names.add(getText(R.string.folder_new));
        for (AppFolders.Folder folder : folders) names.add(folder.name);
        new AlertDialog.Builder(this).setTitle(R.string.folder_add)
                .setItems(names.toArray(new CharSequence[0]), (dialog, choice) -> {
                    AppFolders.Folder folder;
                    if (choice == 0) {
                        folder = new AppFolders.Folder(getString(R.string.folder_new));
                        appFolders.folders.add(folder);
                    } else {
                        folder = folders.get(choice - 1);
                    }
                    if (dockOrder.remove(entry.key)) persistDockOrder();
                    if (!folder.members.contains(entry.key)) folder.members.add(entry.key);
                    saveFolders(entry.key);
                    if (choice == 0) showFolder(folder);
                }).show();
    }

    private void promptFolderName(int title, String value, java.util.function.Consumer<String> save) {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setText(value);
        new AlertDialog.Builder(this).setTitle(title).setView(input)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (!name.isEmpty()) save.accept(name);
                }).show();
    }

    private void saveFolders(String key) {
        appFolders.save();
        updateApps(key);
        grid.requestFocus();
        if (apps.stream().anyMatch(entry -> !entry.artworkLoaded && appFolders.containing(entry.key) == null)) {
            loadApps(false);
        }
    }

    private void showActions(AppCatalog.Entry entry) {
        boolean pinned = isFavorite(entry);
        new AlertDialog.Builder(this)
                .setTitle(entry.label)
                .setItems(new CharSequence[]{getText(pinned ? R.string.unpin : R.string.pin),
                        getText(R.string.app_info)}, (dialog, action) -> {
                    if (action == 0) {
                        String pkg = entry.component.getPackageName();
                        if (pinned) favorites.remove(pkg);
                        else favorites.add(pkg);
                        preferences.edit().putStringSet("favorites", new HashSet<>(favorites)).apply();
                        updateApps(entry.key);
                    } else {
                        openSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", entry.component.getPackageName(), null)));
                    }
                }).show();
    }

    private void showSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    private Drawable simpleDockBackground() {
        GradientDrawable background = round(0xA61B2D3A, 24);
        background.setStroke(dp(1), 0x55B6E3DF);
        return background;
    }

    private void onGlassSetupFailure() {
        if (closed || glassFailed) return;
        glassFailed = true;
        glassDrawn = false;
        dockGlass.setVisibility(View.GONE);
        dock.setBackground(simpleDockBackground());
        if (controlCenter != null) {
            controlCenter.dismiss();
            controlCenter = null;
        }
    }

    GlassRenderer glassSurface() {
        return glassFailed ? null : glassRenderer;
    }

    private void showControlCenter() {
        if (controlCenter == null) controlCenter = ControlCenterDialog.create(this, rootView, new ControlCenterDialog.Listener() {
            @Override public void onHome(float screenX) {
                Tile target = null;
                float nearestDistance = Float.MAX_VALUE;
                int[] location = new int[2];
                for (Tile shortcut : shortcuts) {
                    shortcut.getLocationOnScreen(location);
                    float centerX = location[0] + shortcut.getWidth() * .5f;
                    float distance = Math.abs(centerX - screenX);
                    if (distance < nearestDistance) {
                        target = shortcut;
                        nearestDistance = distance;
                    }
                }
                if (target != null) target.requestFocus();
                else statusFocus();
            }

            @Override public void onThemeChanged(boolean dark) {
                darkShelf = dark;
                updateBackdrop();
            }

            @Override public void onOpenPage(int target) {
                startActivity(new Intent(HomeActivity.this, SettingsActivity.class)
                        .putExtra(SettingsActivity.EXTRA_PAGE, target));
            }

        });
        controlCenter.show();
    }

    private void chooseHome() {
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager roles = getSystemService(RoleManager.class);
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME)
                    && !roles.isRoleHeld(RoleManager.ROLE_HOME)
                    && trySettings(roles.createRequestRoleIntent(RoleManager.ROLE_HOME))) return;
        }
        openSettings(new Intent(Settings.ACTION_HOME_SETTINGS));
    }

    private boolean trySettings(Intent intent) {
        try {
            startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException exception) {
            return false;
        }
    }

    private void openSettings(Intent intent) {
        if (!trySettings(intent)) {
            Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    private boolean isSelectKey(int key) {
        return key == KeyEvent.KEYCODE_DPAD_CENTER
                || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) interacted = true;
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (isSelectKey(key)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (pressedTile != null) {
                    if (event.isLongPress()) beginMovePress.run();
                    return true;
                }
                if (suppressSelectUp) return true;
                if (moveMode) {
                    if (!confirmMoveDown) {
                        confirmMoveDown = true;
                        moveActionsRequested = false;
                        mainHandler.postDelayed(holdMoveActions, ViewConfiguration.getLongPressTimeout());
                    } else if (event.isLongPress()) {
                        moveActionsRequested = true;
                    }
                    return true;
                }
                Tile selected = selectedTile();
                if (event.getRepeatCount() == 0 && selected != null) {
                    pressedTile = selected;
                    mainHandler.postDelayed(beginMovePress, ViewConfiguration.getLongPressTimeout());
                    return true;
                }
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                if (suppressSelectUp) {
                    suppressSelectUp = false;
                    return true;
                }
                if (confirmMoveDown) {
                    confirmMoveDown = false;
                    mainHandler.removeCallbacks(holdMoveActions);
                    if (moveMode && !event.isCanceled()) {
                        if (moveActionsRequested) openMoveActions();
                        else commitMove();
                    }
                    return true;
                }
                if (pressedTile != null) {
                    Tile tile = pressedTile;
                    mainHandler.removeCallbacks(beginMovePress);
                    pressedTile = null;
                    tile.setPressed(false);
                    if (!event.isCanceled() && isTileFocused(tile) && tile.entry != null) {
                        if (tile.shelfTile) open(tile.entry);
                        else openLibraryEntry(tile.entry);
                    }
                    return true;
                }
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            interacted = true;
            if (moveMode) {
                if (key == KeyEvent.KEYCODE_BACK) {
                    cancelMove();
                    return true;
                }
                if (handleMoveKey(key)) return true;
                if (key == KeyEvent.KEYCODE_MENU) {
                    if (event.getRepeatCount() == 0) openMoveActions();
                    return true;
                }
            }
            if (key == KeyEvent.KEYCODE_BACK && controlCenter != null && controlCenter.isShowing()) {
                controlCenter.dismiss();
                return true;
            }
            View focused = getCurrentFocus();
            int dockPosition = shortcuts.indexOf(focused);
            int selected = grid.getSelectedItemPosition();
            if (dockPosition >= 0 && key == KeyEvent.KEYCODE_DPAD_UP
                    && topShelfPanel.getVisibility() == View.VISIBLE
                    && topShelfCards.getChildCount() > 0) {
                topShelfOrigin = dockPosition;
                topShelfCards.getChildAt(0).requestFocus();
                scheduleShelfArtwork();
                return true;
            }
            if (topShelfCards != null && topShelfCards.hasFocus()) {
                if (key == KeyEvent.KEYCODE_DPAD_DOWN || key == KeyEvent.KEYCODE_BACK) {
                    returnFocusToTopShelfOrigin();
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_UP) {
                    if (event.getRepeatCount() == 0) statusFocus();
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int index = topShelfCards.indexOfChild(focused);
                    int direction = key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
                    if (topShelfCards.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) direction = -direction;
                    int next = index + direction;
                    if (next == topShelfCards.getChildCount() && next < activeRow.count) activeRow.append();
                    if (index >= 0 && next >= 0 && next < topShelfCards.getChildCount()) {
                        topShelfCards.getChildAt(next).requestFocus();
                    }
                    return true;
                }
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP && dockPosition >= 0) {
                // Moving up from the dock must remain ordinary focus navigation.
                // The Control Center is opened explicitly from the status pill with OK.
                statusFocus();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && focused == statusControl && !shortcuts.isEmpty()) {
                if (statusOrigin != null && statusOrigin.isShown()) statusOrigin.requestFocus();
                else shortcuts.get(0).requestFocus();
                return true;
            }
            if (grid.hasFocus() && selected >= 0) {
                if (key == KeyEvent.KEYCODE_DPAD_UP && selected < columns) {
                    scrollHomeTo(0);
                    focusDockFromLibrary(selected);
                    return true;
                }
                if (homeScroll != null && key == KeyEvent.KEYCODE_DPAD_UP) {
                    selectLibraryIndex(selected - columns);
                    return true;
                }
                if (homeScroll != null && key == KeyEvent.KEYCODE_DPAD_DOWN) {
                    int nextRow = (selected / columns + 1) * columns;
                    if (nextRow < libraryApps.size()) {
                        selectLibraryIndex(Math.min(selected + columns, libraryApps.size() - 1));
                    }
                    return true;
                }
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP && focused == hero) {
                View above = focused.focusSearch(View.FOCUS_UP);
                if (above != null) above.requestFocus();
                else statusFocus();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && focused == hero && !shortcuts.isEmpty()) {
                shortcuts.get(0).requestFocus();
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && dockPosition >= 0) {
                focusLibrary(dockPosition);
                return true;
            }
            if (key == KeyEvent.KEYCODE_MENU && event.getRepeatCount() == 0) {
                Tile tile = selectedTile();
                if (tile != null) showTileActions(tile);
                else return super.dispatchKeyEvent(event);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void focusLibrary(int position) {
        if (libraryApps.isEmpty()) return;
        int column = position;
        if (position >= 0 && position < shortcuts.size() && grid.getWidth() > 0) {
            Tile tile = shortcuts.get(position);
            int[] tileLocation = new int[2];
            int[] gridLocation = new int[2];
            tile.getLocationOnScreen(tileLocation);
            grid.getLocationOnScreen(gridLocation);
            int firstCenter = gridLocation[0] + grid.getPaddingLeft() + dockTileWidth / 2;
            if (grid.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) {
                firstCenter = gridLocation[0] + grid.getWidth() - grid.getPaddingRight() - dockTileWidth / 2;
            }
            int offset = tileLocation[0] + tile.getWidth() / 2 - firstCenter;
            if (grid.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) offset = -offset;
            column = Math.max(0, Math.min(columns - 1, Math.round(offset / (float) (dockTileWidth + dockTileGap))));
        }
        int target = Math.min(column, libraryApps.size() - 1);
        libraryDockOrigin = shortcuts.get(position);
        libraryOriginColumn = target;
        selectLibraryIndex(target);
    }

    private void focusDockFromLibrary(int column) {
        if (column == libraryOriginColumn && shortcuts.contains(libraryDockOrigin)) {
            libraryDockOrigin.requestFocus();
            return;
        }
        if (shortcuts.isEmpty()) {
            statusFocus();
            return;
        }
        grid.getLocationOnScreen(glassPositionOnScreen);
        int offset = dockTileWidth / 2 + column * (dockTileWidth + dockTileGap);
        int center = glassPositionOnScreen[0] + (grid.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL
                ? grid.getWidth() - grid.getPaddingRight() - offset : grid.getPaddingLeft() + offset);
        Tile nearest = shortcuts.get(0);
        int closest = Integer.MAX_VALUE;
        for (Tile shortcut : shortcuts) {
            shortcut.getLocationOnScreen(dockPositionOnScreen);
            int distance = Math.abs(center - (dockPositionOnScreen[0] + shortcut.getWidth() / 2));
            if (distance < closest) {
                closest = distance;
                nearest = shortcut;
            }
        }
        nearest.requestFocus();
    }

    private void selectLibraryIndex(int target) {
        if (grid.getSelectedItemPosition() != target) grid.setSelection(target);
        grid.requestFocus();
        if (homeScroll != null) scrollLibraryRow(target);
        else grid.post(() -> {
            View child = grid.getSelectedView();
            if (child != null) child.requestRectangleOnScreen(new android.graphics.Rect(0, 0,
                    child.getWidth(), child.getHeight()), true);
        });
    }

    private void scrollLibraryRow(int position) {
        android.graphics.Rect bounds = new android.graphics.Rect();
        homeScroll.offsetDescendantRectToMyCoords(grid, bounds);
        int rowTop = bounds.top + Math.min((position / columns) * (libraryRowHeight() + grid.getVerticalSpacing()),
                Math.max(0, grid.getHeight() - libraryRowHeight()));
        scrollHomeTo(rowTop + libraryRowHeight() + dp(22) - homeScroll.getHeight());
    }

    private void scrollHomeTo(int target) {
        if (homeScroll == null) return;
        int range = Math.max(0, homeScroll.getChildAt(0).getHeight() - homeScroll.getHeight());
        target = Math.max(0, Math.min(range, target));
        if (homeScrollMotion != null && homeScrollMotion.isRunning()) {
            if (homeScrollTarget == target) return;
            homeScrollMotion.cancel();
        }
        if (homeScroll.getScrollY() == target) return;
        homeScrollTarget = target;
        if (moveMode) {
            homeScroll.scrollTo(0, target);
            return;
        }
        if (homeScrollMotion == null) {
            homeScrollMotion = new ValueAnimator();
            homeScrollMotion.setDuration(155);
            homeScrollMotion.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            homeScrollMotion.addUpdateListener(animation -> {
                if (isStarted && !closed) homeScroll.scrollTo(0, (Integer) animation.getAnimatedValue());
            });
        }
        homeScrollMotion.setIntValues(homeScroll.getScrollY(), target);
        homeScrollMotion.start();
    }

    private int libraryRowHeight() {
        return television ? tileHeight : tileHeight + dp(23);
    }

    private void updateGridContentHeight() {
        if (gridContent == null) return;
        int rows = (libraryApps.size() + columns - 1) / columns;
        int contentHeight = rows == 0 ? libraryViewportHeight
                : rows * libraryRowHeight() + (rows - 1) * grid.getVerticalSpacing();
        contentHeight = Math.min(contentHeight, libraryViewportHeight);
        ViewGroup.LayoutParams params = gridContent.getLayoutParams();
        if (params != null && params.height != contentHeight) {
            params.height = contentHeight;
            gridContent.setLayoutParams(params);
        }
        ViewGroup.LayoutParams gridParams = grid.getLayoutParams();
        if (gridParams != null && gridParams.height != contentHeight) {
            gridParams.height = contentHeight;
            grid.setLayoutParams(gridParams);
        }
    }

    private void statusFocus() {
        if (statusControl == null) return;
        View focused = getCurrentFocus();
        if (focused != statusControl) {
            statusOrigin = shortcuts.contains(focused) || topShelfCards.indexOfChild(focused) >= 0 ? focused : null;
            statusControl.requestFocus();
        }
        scrollHomeTo(0);
    }

    @Override public void onBackPressed() {
        if (topShelfCards != null && topShelfCards.hasFocus()) returnFocusToTopShelfOrigin();
        else if (controlCenter != null && controlCenter.isShowing()) controlCenter.dismiss();
        else if (!isTaskRoot()) super.onBackPressed();
        else if (!shortcuts.isEmpty()) {
            shortcuts.get(0).requestFocus();
            scrollHomeTo(0);
        }
    }

    @Override public void onDestroy() {
        closed = true;
        cancelShelfArtwork();
        if (homeScrollMotion != null) homeScrollMotion.cancel();
        if (wallpaperFade != null) wallpaperFade.cancel();
        stopObservingTopShelfProvider();
        mainHandler.removeCallbacks(beginMovePress);
        if (moveMode) clearMoveMode();
        unregisterReceiver(packageChanges);
        grid.removeCallbacks(refresh);
        catalogWorker.shutdownNow();
        artworkWorker.shutdownNow();
        topShelfWorker.shutdownNow();
        if (glassRenderer != null) glassRenderer.release();
        super.onDestroy();
    }

    private class AppsAdapter extends BaseAdapter {
        @Override public int getCount() { return libraryApps.size(); }
        @Override public AppCatalog.Entry getItem(int position) { return libraryApps.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Tile tile = recycled instanceof Tile ? (Tile) recycled : new Tile(false);
            AppCatalog.Entry item = getItem(position);
            if (moveMode && !movingFromDock) {
                if (item == movingEntry) movingTile = tile;
                else if (tile == movingTile) movingTile = null;
            }
            tile.setAlpha(moveMode && item == movingEntry ? (isReplacingDockTile() ? 0f : .38f) : 1f);
            tile.bind(item);
            return tile;
        }
    }

    private final class Tile extends TextView {
        private AppCatalog.Entry entry;

        private final boolean shelfTile;
        private boolean boundFavorite;
        private boolean boundFolder;
        private boolean boundArtworkLoaded;
        private final List<Drawable> folderIcons = new ArrayList<>(4);
        private Drawable banner;
        private Drawable centeredIcon;
        private ObjectAnimator travel;

        void cancelTravel() {
            if (travel != null) {
                travel.cancel();
                travel = null;
            }
            animate().cancel();
        }

        Tile(boolean shelfTile) {
            super(HomeActivity.this);
            this.shelfTile = shelfTile;
            setTextSize(14);
            setTextColor(INK);
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            setGravity(Gravity.CENTER);
            setPadding(dp(8), dp(4), dp(8), dp(4));
            setMaxLines(2);
            setEllipsize(TextUtils.TruncateAt.END);
            setBackground(appTileBackground(0xFF25364C));
            setClipToOutline(true);
            setOnFocusChangeListener((view, focused) -> {
                if (focused && shelfTile) {
                    showPreview(entry);
                }
                if (shelfTile) styleDockFocus(view, focused);
            });
            setLayoutParams(new GridView.LayoutParams(-1,
                    television ? tileHeight : tileHeight + dp(23)));
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            if (banner != null) {
                int width = getWidth();
                int height = getHeight();
                float aspect = (float) Math.max(1, banner.getIntrinsicWidth()) / Math.max(1, banner.getIntrinsicHeight());
                if (width / (float) Math.max(1, height) > aspect) height = Math.round(width / aspect);
                else width = Math.round(height * aspect);
                int x = (getWidth() - width) / 2;
                int y = (getHeight() - height) / 2;
                banner.setBounds(x, y, x + width, y + height);
                banner.draw(canvas);
            } else if (centeredIcon != null) {
                int size = Math.round(Math.min(getWidth(), getHeight()) * .62f);
                int left = (getWidth() - size) / 2;
                int top = (getHeight() - size) / 2;
                centeredIcon.setBounds(left, top, left + size, top + size);
                centeredIcon.draw(canvas);
            }
            if (!folderIcons.isEmpty()) {
                int size = Math.min(dp(24), getHeight() / 4);
                int gap = dp(4);
                int left = (getWidth() - size * 2 - gap) / 2;
                int top = (getHeight() - size * 2 - gap - dp(22)) / 2;
                for (int i = 0; i < folderIcons.size(); i++) {
                    int x = left + (i % 2) * (size + gap);
                    int y = top + (i / 2) * (size + gap);
                    Drawable icon = folderIcons.get(i);
                    icon.setBounds(x, y, x + size, y + size);
                    icon.draw(canvas);
                }
            }
        }

        void bind(AppCatalog.Entry item) {
            bind(item, shelfTile ? null : folderTiles.get(item.key));
        }

        AppFolders.Folder boundGroup;

        void bind(AppCatalog.Entry item, AppFolders.Folder folder) {
            boundGroup = folder;
            if (folder == null) requestArtwork(item, this);
            boolean favorite = isFavorite(item);
            boolean artworkLoaded = item.artworkLoaded;
            if (entry == item && boundFavorite == favorite && boundArtworkLoaded == artworkLoaded
                    && folder == null && !boundFolder) return;
            boundArtworkLoaded = artworkLoaded;
            boundFolder = folder != null;
            entry = item;
            boundFavorite = favorite;
            String title = isDeviceSettings(item) ? getString(R.string.device_settings) : item.label;
            folderIcons.clear();
            centeredIcon = null;
            if (folder != null) {
                int requested = 0;
                for (AppCatalog.Entry member : folderMembers(folder)) {
                    if (requested++ == 4) break;
                    requestArtwork(member, this);
                    Drawable icon = copyDrawable(member.icon);
                    if (icon != null) folderIcons.add(icon);
                    if (folderIcons.size() == 4) break;
                }
                setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
                setText(folder.name);
                setContentDescription(folder.name);
                setCompoundDrawables(null, null, null, null);
                banner = null;
                invalidate();
                return;
            }
            setGravity(Gravity.CENTER);
            banner = copyDrawable(item.banner);
            Drawable icon = banner == null ? copyDrawable(item.icon) : null;
            if (television) {
                centeredIcon = icon;
                setText(icon == null && banner == null ? title : "");
                setCompoundDrawables(null, null, null, null);
            } else {
                setText(banner == null ? title : "");
                if (icon != null) icon.setBounds(0, 0, dp(36), dp(36));
                setCompoundDrawables(null, icon, null, null);
                setCompoundDrawablePadding(dp(5));
            }
            invalidate();
            setContentDescription(favorite ? getString(R.string.favorite_description, title) : title);
        }
    }

    private TextView label(int size, int color, boolean medium) {
        TextView text = new TextView(this);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setMaxLines(1);
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return text;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private StateListDrawable statusBackground() {
        StateListDrawable states = new StateListDrawable();
        GradientDrawable focused = round(0xB9325965, 50);
        focused.setStroke(dp(1), 0xFFE6F2FF);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        GradientDrawable normal = round(backdropColor == LIGHT_BACKDROP ? 0xAD344252 : 0x69244350, 50);
        normal.setStroke(dp(1), 0x45B6E3DF);
        states.addState(new int[]{}, normal);
        return states;
    }

    private StateListDrawable appTileBackground(int color) {
        StateListDrawable states = new StateListDrawable();
        GradientDrawable focused = round(color, 13);
        focused.setStroke(dp(2), 0xFFE6F2FF);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{}, round(color, 13));
        return states;
    }

    private StateListDrawable focusStroke(int radius) {
        StateListDrawable states = new StateListDrawable();
        GradientDrawable focused = round(Color.TRANSPARENT, radius);
        focused.setStroke(dp(2), Color.WHITE);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
        return states;
    }

    private FrameLayout.LayoutParams matchFrame() {
        return new FrameLayout.LayoutParams(-1, -1);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
