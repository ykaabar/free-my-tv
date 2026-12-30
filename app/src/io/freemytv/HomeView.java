package io.freemytv;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.content.Intent;
import android.net.Uri;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.tv.TvInputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The home screen, styled after the Apple TV app with the macOS 27 glass:
 *  - at the top left, the "For You" title and the tabs (Explore, Movies, Shows); at the top right, icon-only glass
 *    buttons (Live TV, HDMI Inputs, Settings), with the focused one's name below it, and the small crypto quotes
 *    (logo + price) at the right end of the tab row;
 *  - three cards with the titles recommended for right now in the selected tab (Recs, from TMDB); the background is
 *    the first card's photo, heavily blurred and almost white (Backdrop); without one, a light gradient;
 *  - at the bottom, the glass shelf with the apps (icons in each brand's color, like the tvOS Dock; the focused one
 *    grows);
 *  - ↓ on the shelf: everything moves up and the bottom drawer appears (inputs, shortcuts, weather for the next hours
 *    with rain, air and pollen, quotes with the 24 h change, today's quote and a child's age, and your photos from an
 *    iCloud shared album); the background lightens (darkens at night). ↑ or Back closes it;
 *  - from sunset to sunrise, a night look: dark background, smoked glass and white text.
 * Measurements are in a 1920×1080 space (k = width / 1920). The screen is split into layers so the TV's weak GPU only
 * redraws what changed.
 */
final class HomeView extends ViewGroup implements Choreographer.FrameCallback, HomeData.Listener, Recs.Listener, Album.Listener {
    // tvOS grid (Human Interface Guidelines): content inside the safe area, 80 px from the sides and 60 from top and
    // bottom; 40 px between items; 7 columns of 217 px (the apps). The shelf glass extends 36 px past the tiles (the
    // same padding on all four sides) and the tile corners are concentric with it (glass radius = radius + padding).
    private static final float MARGIN = 80, CONTENT_R = 1840;
    // Hero, anchored at the bottom (a two-line title grows upward).
    private static final float HERO_TITLE_W = 900;
    // Shelf: tiles with corners concentric with the glass (glass radius = tile radius + padding).
    // Shelf like the tvOS 27 Dock: 5:3 icons (210 × 126) in each brand's color, 48 apart, and the glass bar hugging
    // them with 40 of padding (the focused icon grows 20% without touching its edge).
    private static final float SHELF_PAD = 40, TILE_GAP = 48;
    private static final float TILE_RADIUS = 22, TILE_MAX_W = 270;
    // Tile focus (Apple TV style): it grows from the center and its shadow drops (it "rises" toward the viewer).
    private static final float FOCUS_GROW = 0.2f;
    // Corner capsule.
    // Corner capsule: the height and top offset of the tvOS tab bar (68 and 46).
    private static final float CAPSULE_TOP = 46, CAPSULE_H = 68, BUTTON = 56;
    // Bottom drawer (measured with it open; everything moves up by SHIFT).
    private static final float SHIFT = 560, ROW_TITLE = 518, ROW_TOP = 540, ROW_H = 126, CARDS_TOP = 708, CARDS_H = 300;
    // "All Apps" sheet.
    private static final int COLUMNS = 5, VISIBLE_ROWS = 3;
    private static final float GRID_W = 300, GRID_H = 169, GRID_GAP = 40, GRID_ROW = 239, GRID_TOP = 196, GRID_RADIUS = 22;
    private static final int SMOKE = 0xFF111113, INK = 0xFF1C1C1E, WHITE = 0xFFF5F5F7;
    private static final int UP_COLOR = 0xFF30D158, DOWN_COLOR = 0xFFFF453A;
    private static final long TOAST_MS = 6000, FADE_MS = 800;
    /** Blur radii of the shadow and shadowDeep paints (Shadows needs them to draw the same blur on older TVs). */
    private static final float SHADOW_BLUR = 26, DEEP_BLUR = 30;
    private static final int SKY = 0, HERO = 1, STATUS = 2, PLATTER = 3, TILES = 4, DRAWER = 5, SHEET = 6, TOAST = 7, PANEL = 8, WEATHER = 9, FG = 10;
    private static final int Z_STATUS = 0, Z_HERO = 1, Z_SHELF = 2, Z_DRAWER = 3;
    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor();
    // Light design (the L_ constants): title, tab bar, three recommendation cards and the shelf.
    // The tab bar is a 68 px capsule; the cards sit on the 5-column grid (the wide one spans 3).
    private static final float L_TITLE_BASE = 130, L_TABBAR_TOP = 158, L_TABBAR_H = 68, L_CARDS_TOP = 262, L_CARD_H = 442;
    private static final float L_TALL_W = 320, L_CARD_GAP = 40, L_BUTTON = 68, L_BUTTON_GAP = 20, L_BUTTON_CY = 103;
    private static final float L_PLATTER_TOP = 814, L_TILE_H = 126;
    private static final float L_DATE_BASE = 330, L_CLOCK_BASE = 540, L_WEATHER_BASE = 626, L_QUOTES_BASE = 694;
    private static final int L_INK = 0xFF1D1D1F, L_DIM = 0xFF6E6E73, L_FAINT = 0xFF8E8E93;
    private static final String[] TABS = {"Explorar", "Filmes", "Séries"};
    private static final String[] TABS_RU = {"Обзор", "Фильмы", "Сериалы"};
    private static final String[] TABS_EN = {"Explore", "Movies", "Shows"};
    private static final String[] TABS_ES = {"Explorar", "Películas", "Series"};
    private static final String[] TABS_DE = {"Entdecken", "Filme", "Serien"};
    private static final String[] TABS_FR = {"Découvrir", "Films", "Séries"};
    private static final String[] TAB_KIND = {null, "movie", "tv"};
    private static final int Z_TOP = 4, Z_CARDS = 5;

    private final Activity activity;
    private final Scene scene = new Scene();
    private final HomeData data;
    private final Recs recs;
    final Click click;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SharedPreferences ui;
    private final TvInputManager tvInputs;
    private final Spoken spoken = new Spoken(this, new Spoken.Source() {
        @Override public void items(List<Integer> out) { a11yItems(out); }
        @Override public String text(int id) { return a11yText(id); }
        @Override public boolean bounds(int id, Rect out) { return a11yBounds(id, out); }
        @Override public int focused() { return a11yFocused(); }
        @Override public void focus(int id) { a11yFocus(id); }
        @Override public void click(int id) { activate(); }
        @Override public boolean clickable(int id) { return (id - 1) / 1000 != WallView.A_WEATHER && (id - 1) / 1000 != WIDGETS || (id - 1) % 1000 == 3; }   // the photo opens
    });
    private final RectF a11yRect = new RectF();
    private final Layer sky, heroLayer, status, platter, tiles, drawerLayer, sheetLayer, toastLayer, lightsLayer, weatherLayer, fgLayer;
    private int zone = Z_SHELF;
    /** The photo wall (Prefs.wall), over the rest of this screen; null with any other theme. */
    private final WallView wall;

    // Night look (like Apple's "Automatic" appearance): darker from sunset to sunrise, with a 2 s transition.
    private static final long NIGHT_MS = 2000;
    private boolean nightTarget;
    private float night, nightFrom;     // 0 = day, 1 = night
    private long nightAt;
    private final int[] glassNight = new int[Backdrop.GW * Backdrop.GH], frostNight = new int[Backdrop.FW * Backdrop.FH];
    private final int[] neutralGlassPx = new int[Backdrop.GW * Backdrop.GH], neutralFrostPx = new int[Backdrop.FW * Backdrop.FH];
    private boolean nightPair;          // the glass holds both photos (day and night), blended by `night`
    private Shader nightGradient;

    // At the top: tabs (0 to 2) and icon-only buttons (3 to 5); the three cards
    private int tab, topIndex, cardIndex;
    private int widgetIndex;    // with TalkBack on, the drawer's weather (0) or quotes (1) card can take the focus
    private List<Recs.Pick> cards = new ArrayList<>();
    // Three tabs, then up to four round buttons (sleep timer, live TV, inputs, settings).
    private final Spring[] topFocus = new Spring[10];   // 3 tabs, up to 7 buttons
    private final RectF[] topRects = new RectF[10];
    private final Spring[] cardFocus = new Spring[3];
    /** How wide each card is: 1 = the wide one (the focused card), 0 = tall. They always add up to one wide card. */
    private final Spring[] cardWide = new Spring[3];
    private int followedCard;
    // Header clock (with the picks): time, date and weather, centered between the tabs and the corner buttons.
    private Paint hClock, hDate, hTemp;
    private final android.graphics.Matrix shaderMatrix = new android.graphics.Matrix();
    private final Rect coverSrc = new Rect();
    private LinearGradient unitSheen, unitRim;
    private final RectF[] cardRects = new RectF[3];
    private final List<HomeApps.Item> lightButtons = new ArrayList<>();
    private Paint lTitle, lTab, lTabOn, lCardTitle, lCardMeta, lQuote, lTip, lDate, lClock, lWeather, lClockQuote;
    private Shader lightGradient;

    // Shelf
    private List<HomeApps.Item> shelf = new ArrayList<>();
    private Spring[] tileFocus = new Spring[0];
    private RectF[] tileRects = new RectF[0];
    private final Map<String, Bitmap> crispLogos = new HashMap<>();   // logos already sized for the focused tile
    /** Each app's tile like its Apple TV icon: brand colors (top, bottom) and logo (0 = as is, 1 = white, 2 = dark). */
    private static final Map<String, int[]> TILE_STYLE = new HashMap<>();
    static {
        TILE_STYLE.put("netflix", new int[] {0xFF0A0A0A, 0xFF000000, 0});
        TILE_STYLE.put("youtube", new int[] {0xFF1C1C1E, 0xFF09090A, 0});
        TILE_STYLE.put("globoplay", new int[] {0xFFFF8A1F, 0xFFFF2D5A, 1});
        TILE_STYLE.put("prime", new int[] {0xFF2AA8FF, 0xFF0A68D4, 1});
        TILE_STYLE.put("disney", new int[] {0xFF173584, 0xFF08143F, 0});
        TILE_STYLE.put("max", new int[] {0xFF5C30E8, 0xFF221684, 0});
        TILE_STYLE.put("appletv", new int[] {0xFF1C1C1E, 0xFF000000, 0});
    }
    private final android.graphics.PorterDuffColorFilter whiteLogo =
            new android.graphics.PorterDuffColorFilter(0xFFFFFFFF, android.graphics.PorterDuff.Mode.SRC_IN);
    private final RectF platterRect = new RectF();
    private int shelfIndex;

    // Moving apps on the shelf (as on Apple TV): hold OK on a tile, then ← → move it, OK drops it, Back cancels. The
    // lifted tile wiggles; the others slide to their new places (each slot's x offset is a spring that returns to 0).
    private static final long HOLD_MS = 500, WIGGLE_MS = 300;
    private static final float LIFT_GROW = 0.08f, WIGGLE_DEG = 1.5f;
    private boolean reordering, reorderAnim, okHeld, holdArmed;
    private int liftIndex = -1;
    private long reorderAt;
    private float wiggle;
    private Spring[] tileSlide = new Spring[0];
    private final Spring moveLift = new Spring(0.3f, 0.72f, 0);
    private List<HomeApps.Item> reorderOrigin;
    private final Runnable holdStart = () -> { if (this.okDown && this.holdArmed) onHold(); };
    /** The background follows the wide card, a moment after the focus settles (a quick pass doesn't fade it). */
    private final Runnable followCard = this::backdropForWideCard;

    // Corner capsule
    private List<HomeApps.Item> statusItems = new ArrayList<>();
    private Spring[] statusFocus = new Spring[0];
    private RectF[] statusRects = new RectF[0];
    private final RectF capsuleRect = new RectF();
    private float capsuleInfoW;
    private int statusIndex;

    // Hero and background
    private List<Recs.Pick> picks = new ArrayList<>();
    private int pickIndex, heroSlide = 1;
    private Hero hero, heroFrom;
    private long heroFadeAt, bgFadeAt;
    private final Spring heroFocus = new Spring(0.28f, 0.85f, 0);
    private final RectF heroButton = new RectF();
    private Backdrop bgFrom, bgTo;     // null = gradient (no photo)
    private final int[] frostMix = new int[Backdrop.FW * Backdrop.FH];

    // Bottom drawer
    private List<HomeApps.Item> drawerItems = new ArrayList<>();
    private int drawerInputs;          // how many leading items are inputs (the rest are shortcuts)
    private Spring[] drawerFocus = new Spring[0];
    private RectF[] drawerRects = new RectF[0];
    private final RectF weatherCard = new RectF(), quotesCard = new RectF(), todayCard = new RectF(), photoCard = new RectF();
    private boolean todayOn, photoOn, quotesOn;   // the drawer cards laid out (room allowing)
    private int weatherHours = 6;
    // The photo card: the photo shown, the one fading out, and when the next one is due.
    private static final long PHOTO_EVERY = 60_000, PHOTO_FADE = 900;
    private Bitmap photoNow, photoOld;
    private BitmapShader photoNowShader, photoOldShader;
    private long photoFadeAt, photoNextAt;
    private boolean photoLoading;
    private final Album album;
    private final Spring drawer = new Spring(0.46f, 0.92f, 0);
    private boolean drawerOpen;
    private int drawerIndex;

    // "All Apps" sheet
    private List<HomeApps.Item> others = new ArrayList<>();
    private Spring[] gridFocus = new Spring[0];
    private String[] gridLabels;
    private final Spring sheet = new Spring(0.38f, 0.9f, 0);
    private final Spring scroll = new Spring(0.34f, 1f, 0);
    private final RectF focusedCell = new RectF();
    private boolean sheetOpen;
    private int gridIndex;

    // Toasts
    private final ArrayDeque<String> toasts = new ArrayDeque<>();
    private StaticLayout toast;
    private long toastAt;

    // Frames
    private boolean running, tilesDirty, statusDirty, heroDirty, drawerDirty, gridDirty, motionDirty = true;
    private boolean drawerWasMoving, idle;
    private long lastNanos, resumedAt, lastStep;
    private int w, h;
    private float k = 1;
    private String clockText = "", dateText = "", weatherLine = "";
    private long weatherLineAt = -1;
    private int weatherLinePrefs = -1;
    private String weatherLineLanguage = "";
    private long clockMinute = -1;
    private boolean okDown, backDown;

    private Paint labelPaint, metaPaint, clockPaint, buttonPaint, capsuleText, tipPaint, quotePaint, staleQuote;
    private Paint rowTitle, drawerLabel, cardTitle, cardText, cardDim, cardDimRight, bigTemp, hourPaint, hourTemp;
    private Paint pricePaint, changePaint, sheetTitle;
    private TextPaint titlePaint, gridLabel, toastPaint;
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowSoft = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowDeep = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shadows shadows = new Shadows();
    private final Map<Bitmap, BitmapShader> imageShaders = new WeakHashMap<>();
    private final Matrix imageMatrix = new Matrix();
    private final Paint imageFill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint veil = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tileFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final RectF tmp = new RectF(), cell = new RectF(), screen = new RectF();
    private final TextPaint fitPaint = new TextPaint();
    private final RectF gridCell = new RectF();
    private LinearGradient[] tileShaders = new LinearGradient[0];
    private LinearGradient tileGlow, cardSheen;
    private float tileShaderH, cardSheenH;
    private android.graphics.ColorFilter veilFilter;
    private float veilAmount = -1;
    private int veilColor;
    private HomeData.Weather textWeather;
    private long textPricesAt = -1, textMinute = -1;
    private int textPrefs = -1;
    private String textLanguage;
    private String weatherTitle, nowTemp, highLow, sunriseText, sunsetText, staleText;
    private final String[] hourText = new String[6], hourTempText = new String[6];
    private final String[] priceText = new String[HomeData.COINS.length], changeText = new String[HomeData.COINS.length];

    /** What the hero shows: a recommendation or, without any, the date, the time and the weather. */
    private static final class Hero {
        String label = "", title = "", meta = "";
        boolean clock, button;
        int dots, dot;
        StaticLayout titleLayout;

        boolean sameText(Hero o) {
            return o != null && clock == o.clock && label.equals(o.label) && title.equals(o.title) && meta.equals(o.meta);
        }
    }

    /** One layer of the screen. It draws in full-screen coordinates: the glass needs each pixel's real position. */
    private final class Layer extends View {
        private final int kind;

        Layer(Context c, int kind) {
            super(c);
            this.kind = kind;
        }

        /**
         * Ambiance: the top fades without an offscreen copy of the whole screen (each part fades on its own). That copy
         * is what made the drawer stutter on a Fire TV stick, where layers aren't cached on the GPU.
         */
        @Override public boolean hasOverlappingRendering() {
            return !(amb && kind == HERO);
        }

        @Override protected void onDraw(Canvas c) {
            if (labelPaint == null) return;
            c.translate(-getLeft(), -getTop());
            // The layer may be shifted (bottom drawer): the glass reads the background from where it really is. The
            // drawer and the top buttons are always drawn as if resting in place (they are only visible there and are
            // not redrawn while they move).
            scene.setOffset(0, kind == DRAWER || kind == STATUS ? 0 : getTranslationY());
            switch (kind) {
                case SKY: drawSky(c); break;
                case HERO: if (amb) drawAmbianceTop(c); else drawLightTop(c); break;
                case STATUS: drawLightButtons(c); break;
                case PLATTER: drawPlatter(c); break;
                case TILES: drawTiles(c); break;
                case DRAWER: drawDrawer(c); break;
                case SHEET: drawSheet(c); break;
                case PANEL: drawLightsPanel(c); break;
                case WEATHER: drawWeather(c); break;
                case FG: if (amb) drawAmbianceFg(c); break;
                default: drawToast(c); break;
            }
            scene.setOffset(0, 0);
        }
    }

    private final Runnable reloadSoon = this::reload;

    private final TvInputManager.TvInputCallback inputCallback = new TvInputManager.TvInputCallback() {
        @Override public void onInputStateChanged(String inputId, int state) { reloadSoon(); }
        @Override public void onInputAdded(String inputId) { reloadSoon(); }
        @Override public void onInputRemoved(String inputId) { reloadSoon(); }
    };

    private void reloadSoon() {
        handler.removeCallbacks(reloadSoon);
        handler.postDelayed(reloadSoon, 500);
    }

    /** The screensaver's landscapes and animals, fetched while the home screen is up so they're ready when it starts. */
    private void refreshNature() {
        if (!"films".equals(Prefs.screensaver())) Nature.get(getContext()).refreshIfStale();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            wake();
            data.refreshIfStale();
            recs.refreshIfStale();
            refreshNature();
            album.refreshIfStale();
            checkNotices();
            updatePalette();
            checkNight(true);
            updatePicks();      // three new ones every hour
            if (amb && ambianceDue(SystemClock.uptimeMillis())) nextAmbiancePhoto();
            handler.postDelayed(this, 15_000);
        }
    };

    HomeView(Activity a) {
        super(a);
        activity = a;
        data = HomeData.get(a);
        recs = Recs.get(a);
        album = Album.get(a);
        click = new Click(a);
        ui = a.getSharedPreferences("home-ui", Context.MODE_PRIVATE);
        tvInputs = (TvInputManager) a.getSystemService(Context.TV_INPUT_SERVICE);
        setFocusable(true);
        // The focus is drawn here: Android's own highlight would be a grey veil over the whole screen.
        if (android.os.Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false);
        sky = new Layer(a, SKY);
        weatherLayer = new Layer(a, WEATHER);   // rain or snow over the scenery, redrawn alone on every frame
        heroLayer = new Layer(a, HERO);
        fgLayer = new Layer(a, FG);   // Ambience: the mountain in front of the clock, fixed on the photo (see drawAmbianceFg)
        status = new Layer(a, STATUS);
        platter = new Layer(a, PLATTER);
        tiles = new Layer(a, TILES);
        drawerLayer = new Layer(a, DRAWER);
        sheetLayer = new Layer(a, SHEET);
        toastLayer = new Layer(a, TOAST);
        lightsLayer = new Layer(a, PANEL);
        // Hardware layers on the GPU: only the one that changed is redrawn; moving, fading and scaling stay cheap.
        // Not on Android 9 to 11: on older GPUs (a Mi Box 3's Mali-450) redrawing and compositing a big layer on every
        // frame cost more than drawing straight to the screen (measured: focus on the picks 33 → 12 ms a frame, the
        // drawer 19 → 17 ms).
        // Fire TV sticks run Android 11 too, on a newer GPU: there the cached layers keep the drawer and the dock smooth
        // (without them every frame replayed the whole photo and the scenery).
        boolean layers = !Ui.LEGACY || HomeMode.FIRE;
        for (View v : new View[] {heroLayer, status, platter, tiles, drawerLayer, sheetLayer, lightsLayer}) v.setLayerType(layers ? LAYER_TYPE_HARDWARE : LAYER_TYPE_NONE, null);
        for (View v : new View[] {sky, weatherLayer, heroLayer, fgLayer, status, platter, tiles, drawerLayer, sheetLayer, lightsLayer, toastLayer}) {
            v.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);   // TalkBack reads the items (Spoken)
            addView(v);
        }
        wall = Prefs.wall() ? new WallView(a, this) : null;   // a new theme starts this screen over (HomeActivity)
        if (wall != null) addView(wall, indexOfChild(sheetLayer));
        setContentDescription("Free My TV");
        drawerLayer.setVisibility(INVISIBLE);
        lightsLayer.setVisibility(INVISIBLE);
        for (int i = 0; i < topFocus.length; i++) {
            topFocus[i] = new Spring(0.26f, 0.85f, 0);
            topRects[i] = new RectF();
        }
        for (int i = 0; i < 3; i++) {
            cardFocus[i] = new Spring(0.32f, 0.78f, 0);
            cardWide[i] = new Spring(0.42f, 0.9f, i == 0 ? 1 : 0);
            cardRects[i] = new RectF();
        }
        makeLightButtons();
        recs.setLight(true);
        checkNight(false);
        sheetLayer.setVisibility(INVISIBLE);
        scene.setMotion(0.6f, 0f);
        updatePalette();
        // First time: right away (a cold start opens with the apps already there); missing logos come from reload().
        setShelf(HomeApps.shelf(a, false));
        setStatusItems(statusList(a));
        setDrawerItems(drawerList(a));
        if (wall != null) wall.setWords(wallWords());
    }

    // MARK: - Lifecycle (called by HomeActivity)

    void resume() {
        if (running) return;
        running = true;
        checkStyle();
        if (amb && ambNow == null) nextAmbiancePhoto();
        ambLift.snap(ambPicks() ? 1 : 0);   // coming back to the home screen: already in place
        Updater.maybeCheck(getContext());   // the family edition: a newer build on GitHub?
        makeLightButtons();
        layoutLight();
        checkNight(false);
        resumedAt = SystemClock.uptimeMillis();
        lastNanos = 0;
        lastStep = 0;
        data.addListener(this);
        recs.addListener(this);
        data.refreshIfStale();
        recs.refreshIfStale();
        refreshNature();
        album.addListener(this);
        album.refreshIfStale();
        Nature.get(getContext()).addListener(this);
        if (wall != null) wall.refresh();
        else if (photoNow == null) nextPhoto();
        if (tvInputs != null) tvInputs.registerCallback(inputCallback, handler);
        handler.postDelayed(tick, 15_000);
        checkNotices();
        reload();
        updatePalette();
        updatePicks();
        if (sheetOpen) closeSheet();
        sheet.snap(sheet.target);
        motionDirty = true;
        invalidateAll();
        idle = false;
        Choreographer.getInstance().postFrameCallback(this);
        spoken.readAgain();
    }

    void pause() {
        if (!running) return;
        running = false;
        cancelReorder(true);
        handler.removeCallbacks(holdStart);
        okHeld = holdArmed = false;
        Choreographer.getInstance().removeFrameCallback(this);
        handler.removeCallbacks(tick);
        handler.removeCallbacks(reloadSoon);
        data.removeListener(this);
        recs.removeListener(this);
        album.removeListener(this);
        Nature.get(getContext()).removeListener(this);
        if (tvInputs != null) tvInputs.unregisterCallback(inputCallback);
    }

    /** Memory is short and another app is on screen: the Ambience photos go; resume() loads them again. */
    void trim() {
        if (running) return;
        if (wall != null) wall.trim();
        if (amb) dropAmbiance();
    }

    private void dropAmbiance() {
        ambNow = ambOld = ambFrost = ambFrostOld = ambFg = ambFgOld = null;
        sceneCachePhoto = sceneCacheGlass = sceneCacheFg = null;   // ~20 MB
        sceneCacheKey = "";
        ambFrostShader = ambFrostOldShader = null;
        ambKey = ambCredit = ambShownFor = "";
        ambFadeAt = 0;
    }

    void destroy() {
        pause();
        click.release();
    }

    /** Starting state (Home pressed while the home screen is showing): first app focused, drawer and sheet closed. */
    void reset(boolean animated) {
        wake();
        cancelReorder(!animated);
        if (lightsOpen) closeLights();
        if (wall != null) wall.reset();
        zone = Z_SHELF;
        shelfIndex = 0;
        sheetOpen = false;
        drawerOpen = false;
        if (animated) {
            sheet.target = 0;
            drawer.target = 0;
        } else {
            sheet.snap(0);
            drawer.snap(0);
        }
        if (pickIndex != 0 && !picks.isEmpty()) {
            pickIndex = 0;
            updatePicks();
        }
        if (tab != 0) selectTab(0);
        retarget(!animated);
        motionDirty = true;
    }

    /** The three corner buttons, with their names in the current language. */
    private void makeLightButtons() {
        lightButtons.clear();
        lightButtons.add(HomeApps.action(HomeApps.SLEEP, "sleep", Ui.tr("Timer", "Sleep timer", "Temporizador"), "bedtime"));
        if (amb && picksOn()) lightButtons.add(HomeApps.action(HomeApps.PICKS, "picks", Ui.tr("Hoje à noite", "Tonight", "Esta noche"), "sparkles"));
        if (Lights.configured()) lightButtons.add(HomeApps.action(HomeApps.LIGHTS, "lights", Ui.tr("Fita de LED", "LED strip", "Tira LED"), "lightbulb"));
        if (!Prefs.kidMode() && !HomeMode.FIRE) {   // a Fire TV stick has no tuner and no HDMI inputs
            lightButtons.add(HomeApps.action(HomeApps.LIVE_TV, "live", Ui.tr("TV aberta", "Live TV"), "live_tv"));
            lightButtons.add(HomeApps.action(HomeApps.INPUTS, "inputs", Ui.tr("Entradas HDMI", "HDMI Inputs"), "hdmi"));
        }
        lightButtons.add(HomeApps.action(HomeApps.SETTINGS, "settings", Ui.tr("Configurações", "Settings"), "settings"));
        if (topIndex >= 3 + lightButtons.size()) topIndex = 2 + lightButtons.size();
    }

    /** The sleep button's name: "Sleep timer", or what's left ("Standby in 27 min"). */
    private String sleepLabel() {
        int left = Sleep.minutesLeft(getContext());
        return left == 0 ? Ui.tr("Timer", "Sleep timer", "Temporizador")
                : Ui.tr("Desliga em ", "Standby in ", "Se apaga en ") + left + " min";
    }

    private static String[] tabs() {
        return Ui.fr ? TABS_FR : Ui.ru ? TABS_RU : Ui.es ? TABS_ES : Ui.de ? TABS_DE : Ui.en ? TABS_EN : TABS;
    }

    @Override public void onData() {
        wake();
        updatePalette();
        checkNight(true);
        if (wall != null) wall.refresh();
        layoutStatus();
        heroDirty = statusDirty = drawerDirty = true;
        platter.invalidate();
    }

    @Override public void onRecs() {
        wake();
        updatePicks();
        // Unsplash's photos for this weather just came in (a stand-in was showing).
        if (amb && ambShownFor.endsWith(FALLBACK)) nextAmbiancePhoto();
    }

    @Override public void onAlbum() {
        wake();
        if (wall != null) {
            wall.refresh();
            return;
        }
        boolean was = photoOn;
        layoutDrawer();
        if (photoNow == null || was != photoOn) nextPhoto();
    }

    private void invalidateAll() {
        for (View v : new View[] {sky, heroLayer, status, platter, tiles, drawerLayer}) v.invalidate();
    }

    // MARK: - Size and layers

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
        float kk = width / 1920f;
        measure(sky, width, height);
        measure(weatherLayer, width, height);
        measure(heroLayer, width, Math.round(860 * kk));
        measure(status, Math.round(1160 * kk), Math.round(240 * kk));
        // Sized to what they draw (the glass and its shadow; the grown tiles and their shadows): smaller layers are
        // cheaper for the GPU to composite on every frame of the drawer animation.
        measure(platter, width, Math.round(320 * kk));
        measure(tiles, width, Math.round(270 * kk));
        measure(drawerLayer, width, Math.round(600 * kk));
        if (wall != null) measure(wall, width, height);
        measure(sheetLayer, width, height);
        measure(lightsLayer, width, height);
        measure(toastLayer, Math.round(1000 * kk), Math.round(220 * kk));
        setMeasuredDimension(width, height);
    }

    private static void measure(View v, int width, int height) {
        v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int width = r - l, height = b - t;
        float kk = width / 1920f;
        sky.layout(0, 0, width, height);
        weatherLayer.layout(0, 0, width, height);
        place(heroLayer, 0, 0);
        fgLayer.layout(0, 0, width, height);
        place(status, width - status.getMeasuredWidth(), 0);
        place(platter, 0, Math.round(750 * kk));
        place(tiles, 0, Math.round(790 * kk));
        place(drawerLayer, 0, Math.round(470 * kk));
        if (wall != null) wall.layout(0, 0, width, height);
        sheetLayer.layout(0, 0, width, height);
        lightsLayer.layout(0, 0, width, height);
        lightsLayer.setPivotX(width / 2f);
        lightsLayer.setPivotY(height / 2f);
        sheetLayer.setPivotX(width / 2f);
        sheetLayer.setPivotY(height / 2f);
        place(toastLayer, (width - toastLayer.getMeasuredWidth()) / 2, 0);
    }

    private static void place(View v, int x, int y) {
        v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight());
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        w = width;
        h = height;
        k = w / 1920f;
        // resume() came before the first layout (w was 0) and couldn't load the background: now, not at the next tick.
        if (amb && ambNow == null && w > 0) handler.post(this::nextAmbiancePhoto);
        screen.set(0, 0, w, h);
        scene.setSize(w, h);
        makePaints();
        checkStyle();
        gridLabels = null;
        clockMinute = -1;
        updateClock();
        layoutShelf();
        layoutStatus();
        layoutDrawer();
        layoutLight();
        hero = null;
        heroFrom = null;
        updatePicks();
        motionDirty = true;
        wake();
    }

    private void makePaints() {
        labelPaint = Ui.text(Ui.medium, 25 * k, 0xC7FFFFFF);
        labelPaint.setLetterSpacing(0.1f);
        titlePaint = new TextPaint(Ui.text(Ui.displayMedium, 76 * k, 0xFFFFFFFF));
        titlePaint.setLetterSpacing(0.005f);
        metaPaint = Ui.text(Ui.medium, 29 * k, 0xD1FFFFFF);
        metaPaint.setLetterSpacing(0.014f);
        clockPaint = Ui.numbers(Ui.thin, 176 * k, 0xFFFFFFFF);
        clockPaint.setLetterSpacing(-0.01f);
        for (Paint p : new Paint[] {labelPaint, titlePaint, metaPaint, clockPaint}) p.setShadowLayer(22 * k, 0, 2 * k, 0x59000000);
        lTitle = Ui.text(Ui.displaySemibold, 76 * k, L_INK);
        hClock = Ui.numbers(Ui.light, 84 * k, L_INK);
        badge = Ui.numbers(Ui.semibold, 24 * k, 0xFFFFFFFF);
        badge.setLetterSpacing(0.04f);
        hDate = Ui.text(Ui.semibold, 27 * k, L_DIM);
        hTemp = Ui.numbers(Ui.medium, 30 * k, L_INK);
        lTitle.setLetterSpacing(0.004f);
        lTab = Ui.text(Ui.medium, 30 * k, L_DIM);
        lTabOn = Ui.text(Ui.semibold, 30 * k, L_INK);
        lCardTitle = Ui.text(Ui.semibold, 31 * k, L_INK);
        lCardTitle.setLetterSpacing(0.012f);
        lCardMeta = Ui.text(Ui.medium, 25 * k, L_DIM);
        lQuote = Ui.numbers(Ui.regular, 21 * k, L_FAINT);
        lTip = Ui.text(Ui.semibold, 25 * k, L_INK);
        lTip.setTextAlign(Paint.Align.CENTER);
        lDate = Ui.text(Ui.semibold, 34 * k, L_DIM);
        lClock = Ui.numbers(Ui.light, 200 * k, L_INK);
        lClock.setLetterSpacing(-0.01f);
        lWeather = Ui.text(Ui.medium, 34 * k, L_DIM);
        lClockQuote = Ui.numbers(Ui.medium, 28 * k, L_DIM);
        lightGradient = null;
        makeAmbiancePaints();
        buttonPaint = Ui.text(Ui.semibold, 29 * k, INK);
        capsuleText = Ui.numbers(Ui.medium, 29 * k, 0xF2FFFFFF);
        tipPaint = Ui.text(Ui.semibold, 25 * k, 0xF2FFFFFF);
        tipPaint.setTextAlign(Paint.Align.CENTER);
        tipPaint.setShadowLayer(16 * k, 0, 1 * k, 0x99000000);
        // Quotes: a subtle detail, smaller and dimmer than the rest.
        quotePaint = Ui.numbers(Ui.regular, 21 * k, 0xB8FFFFFF);
        quotePaint.setShadowLayer(14 * k, 0, 1 * k, 0x99000000);
        staleQuote = Ui.text(Ui.medium, 21 * k, 0x99FFFFFF);
        staleQuote.setTextAlign(Paint.Align.RIGHT);
        rowTitle = Ui.text(Ui.semibold, 25 * k, 0xB3FFFFFF);
        drawerLabel = Ui.text(Ui.medium, 23 * k, 0xEBFFFFFF);
        drawerLabel.setTextAlign(Paint.Align.CENTER);
        cardTitle = Ui.text(Ui.semibold, 25 * k, 0xB3FFFFFF);
        cardText = Ui.text(Ui.medium, 29 * k, 0xF2FFFFFF);
        cardDim = Ui.numbers(Ui.medium, 23 * k, 0xADFFFFFF);
        cardDimRight = Ui.text(Ui.medium, 21 * k, 0x99FFFFFF);
        cardDimRight.setTextAlign(Paint.Align.RIGHT);
        bigTemp = Ui.numbers(Ui.light, 100 * k, 0xFFFFFFFF);
        hourPaint = Ui.numbers(Ui.medium, 22 * k, 0xADFFFFFF);
        hourPaint.setTextAlign(Paint.Align.CENTER);
        hourTemp = Ui.numbers(Ui.medium, 26 * k, 0xF2FFFFFF);
        hourTemp.setTextAlign(Paint.Align.CENTER);
        pricePaint = Ui.numbers(Ui.medium, 26 * k, 0xF2FFFFFF);
        pricePaint.setTextAlign(Paint.Align.RIGHT);
        changePaint = Ui.numbers(Ui.semibold, 21 * k, 0xFFFFFFFF);
        changePaint.setTextAlign(Paint.Align.CENTER);
        sheetTitle = Ui.text(Ui.displaySemibold, 40 * k, 0xFFFFFFFF);
        sheetTitle.setTextAlign(Paint.Align.CENTER);
        gridLabel = new TextPaint(Ui.text(Ui.medium, 24 * k, 0x99FFFFFF));
        gridLabel.setTextAlign(Paint.Align.CENTER);
        toastPaint = new TextPaint(Ui.text(Ui.medium, 26 * k, 0xF2FFFFFF));
        shadow.setMaskFilter(new BlurMaskFilter(SHADOW_BLUR * k, BlurMaskFilter.Blur.NORMAL));
        shadowSoft.setMaskFilter(new BlurMaskFilter(12 * k, BlurMaskFilter.Blur.NORMAL));
        shadowDeep.setMaskFilter(new BlurMaskFilter(DEEP_BLUR * k, BlurMaskFilter.Blur.NORMAL));
        halo.setMaskFilter(new BlurMaskFilter(22 * k, BlurMaskFilter.Blur.NORMAL));
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(2 * k);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(2.5f * k);
    }

    // MARK: - Frames: 60 per second while something moves; nothing is redrawn when still

    @Override public void doFrame(long frameTimeNanos) {
        if (!running) return;
        float dt = lastNanos == 0 ? 1 / 60f : Math.min(0.05f, (frameTimeNanos - lastNanos) / 1e9f);
        lastNanos = frameTimeNanos;
        long up = SystemClock.uptimeMillis();

        boolean tilesMoving = step(tileFocus, dt);
        if (reorderAnim) tilesMoving |= stepReorder(dt, up);
        boolean statusMoving = step(statusFocus, dt);
        boolean heroMoving = heroFocus.step(dt);
        for (int i = 0; i < 3; i++) cardWide[i].target = i == Math.min(cardIndex, Math.max(0, cards.size() - 1)) ? 1 : 0;
        boolean widening = step(cardWide, dt);
        if (widening) layoutCards();
        boolean topMoving = step(topFocus, dt), cardsMoving = step(cardFocus, dt) | widening;
        if (topMoving) status.invalidate();
        heroMoving |= topMoving | cardsMoving;
        boolean drawerItemsMoving = step(drawerFocus, dt);
        boolean gridMoving = step(gridFocus, dt) | scroll.step(dt);
        boolean drawerMoving = drawer.step(dt);
        boolean sheetMoving = sheet.step(dt);
        boolean toastFading = tickToast(up);
        boolean heroFading = tickHeroFade(up);
        boolean bgFading = tickBackgroundFade(up);
        boolean nightMoving = tickNight(up);
        boolean photoFading = tickPhoto(up);
        boolean ambFading = tickAmbiance(up);
        ambLift.target = ambPicks() ? 1 : 0;
        boolean weatherMoving = tickWeather(dt);
        if (weatherMoving) weatherLayer.invalidate();
        heroMoving |= ambLift.step(dt) | (ambFading && ambFg != null);   // the cut-out fades with the light

        boolean wallMoving = wall != null && wall.frame(dt, up);

        if (drawerMoving || sheetMoving || motionDirty) updateMotion();
        // Opening and closing the drawer only moves the cached layers: redrawing the glass on every frame made the TV
        // drop frames (measured: ~50 ms of GPU per frame). The app tiles have no glass; the top buttons fade out as
        // they rise; the drawer is drawn resting in place; the glass shelf is redrawn once the drawer stops, so the
        // glass shows the background where it ended up.
        if (tilesMoving || tilesDirty) tiles.invalidate();
        if (statusMoving || statusDirty || bgFading) status.invalidate();
        if (heroMoving || heroDirty || heroFading) invalidateHero();
        if (drawerItemsMoving || drawerDirty || bgFading || photoFading) drawerLayer.invalidate();
        if (gridMoving || gridDirty) sheetLayer.invalidate();
        if (drawerMoving || bgFading || ambFading) sky.invalidate();
        if (bgFading || ambFading || (drawerWasMoving && !drawerMoving)) platter.invalidate();
        drawerWasMoving = drawerMoving;
        tilesDirty = statusDirty = heroDirty = drawerDirty = gridDirty = motionDirty = false;
        if (updateClock()) {
            if (wall != null) wallMinute();
            layoutStatus();
            status.invalidate();
            if (hero != null && hero.clock) {
                refreshHero(false);
                invalidateHero();
            }
            if (!picksOn() || amb) invalidateHero();
        }

        // Busy: something is moving (rain and snow too: idle, frames come once a second and they'd jump), or the
        // sheet or the drawer is open.
        boolean busy = wallMoving || weatherMoving || tilesMoving || statusMoving || heroMoving || drawerItemsMoving || gridMoving || drawerMoving
                || sheetMoving || toastFading || heroFading || bgFading || ambFading || nightMoving || sheetOpen || sheet.value > 0.001f
                || drawerOpen || drawer.value > 0.001f || toast != null || !toasts.isEmpty();
        idle = !busy;
        if (busy) Choreographer.getInstance().postFrameCallback(this);
        else Choreographer.getInstance().postFrameCallbackDelayed(this, 1000);
    }

    private void wake() {
        if (!running || !idle) return;
        idle = false;
        lastNanos = 0;
        Choreographer.getInstance().removeFrameCallback(this);
        Choreographer.getInstance().postFrameCallback(this);
    }

    private static boolean step(Spring[] springs, float dt) {
        boolean moving = false;
        for (Spring s : springs) moving |= s.step(dt);
        return moving;
    }

    /** Drawer and sheet: the layers' positions and opacity (without redrawing their content). */
    private void updateMotion() {
        float d = drawer.value, dc = Ui.clamp(d), s = Ui.clamp(sheet.value);
        float home = 1 - s, top = home * (1 - smoothstep(0, 0.32f, dc));
        float shift = SHIFT * k;
        float lift = -d * shift;
        show(heroLayer, top, lift);
        // The cut-out stays on the photo (which doesn't move), opaque: it is the photo itself, so it only hides the clock
        // behind the summit, whatever the clock's opacity. Redrawn as the drawer moves: it follows the clock's band and
        // the photo's veil.
        fgLayer.setVisibility(amb && top > 0.002f ? VISIBLE : INVISIBLE);
        fgLayer.invalidate();
        show(status, top, lift);
        show(platter, home, lift);
        show(tiles, home, lift);
        if (wall != null) {   // nothing of the rest shows under it
            for (View v : new View[] {sky, weatherLayer, heroLayer, fgLayer, status, platter, tiles}) v.setVisibility(INVISIBLE);
            wall.veil(s);
        }
        float da = home * smoothstep(0.1f, 0.6f, dc);
        drawerLayer.setTranslationY((1 - d) * shift);
        drawerLayer.setAlpha(da);
        drawerLayer.setVisibility(da > 0.002f ? VISIBLE : INVISIBLE);
        sheetLayer.setVisibility(s > 0.001f || sheetOpen ? VISIBLE : INVISIBLE);
        sheetLayer.setAlpha(s);
        float scale = 1.04f - 0.04f * s;
        sheetLayer.setScaleX(scale);
        sheetLayer.setScaleY(scale);
    }

    private void invalidateHero() {
        heroLayer.invalidate();
        fgLayer.invalidate();
    }

    private static void show(View v, float alpha, float translationY) {
        v.setAlpha(alpha);
        v.setTranslationY(translationY);
        v.setVisibility(alpha > 0.002f ? VISIBLE : INVISIBLE);
    }

    private boolean updateClock() {
        long now = System.currentTimeMillis();
        long minute = now / 60_000;
        if (minute == clockMinute || clockPaint == null) return false;
        clockMinute = minute;
        clockText = Ui.clock(now);
        dateText = Ui.date(now);
        return true;
    }

    private void updatePalette() {
        HomeData.Weather wx = data.weather;
        Shaders.sky(scene.palette, System.currentTimeMillis(), wx.sunrise, wx.sunset);
        scene.applyPalette();
    }

    // MARK: - Recommendations: hero and background

    private Recs.Pick currentPick() {
        return picks.isEmpty() ? null : picks.get(Math.min(pickIndex, picks.size() - 1));
    }

    /** This hour's picks: the cards and the background image (called when Recs notifies and every 15 s). */
    private void updatePicks() {
        if (labelPaint == null || wall != null) return;   // the wall has no picks
        updateCards();
    }

    private static boolean samePicks(List<Recs.Pick> a, List<Recs.Pick> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!Recs.key(a.get(i)).equals(Recs.key(b.get(i)))) return false;
        return true;
    }

    /**
     * Rebuilds the hero. With `animate`, a different title slides in while the previous one slides out; details that
     * arrive later (genre, runtime) just appear.
     */
    private void refreshHero(boolean animate) {
        Hero next = makeHero();
        if (next.sameText(hero) && hero.dots == next.dots && hero.dot == next.dot && hero.button == next.button) return;
        boolean other = hero != null && (hero.clock != next.clock || !hero.title.equals(next.title));
        if (animate && other) {
            heroFrom = hero;
            heroFadeAt = SystemClock.uptimeMillis();
        }
        boolean layoutChanged = hero == null || hero.clock != next.clock;
        hero = next;
        heroDirty = true;
        if (layoutChanged) layoutStatus();
    }

    private Hero makeHero() {
        Hero h = new Hero();
        Recs.Pick p = currentPick();
        if (p == null) {
            h.clock = true;
            h.label = Ui.date(System.currentTimeMillis()).toUpperCase(Ui.locale());
            return h;
        }
        h.label = Recs.periodLabel();
        h.title = p.title == null ? "" : p.title;
        h.meta = p.meta == null ? "" : p.meta;
        h.button = p.pkg != null;
        h.dots = picks.size();
        h.dot = pickIndex;
        h.titleLayout = StaticLayout.Builder.obtain(h.title, 0, h.title.length(), titlePaint, Math.max(1, Math.round(HERO_TITLE_W * k)))
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setLineSpacing(0, 0.94f)
                .setIncludePad(false)
                .build();
        return h;
    }

    /** ←/→ on the hero: the next (or previous) of this hour's picks. */
    private boolean browse(int dir) {
        if (picks.size() < 2) return false;
        int next = pickIndex;
        for (int i = 0; i < picks.size(); i++) {
            next = (next + dir + picks.size()) % picks.size();
            if (zone != Z_HERO || picks.get(next).pkg != null) break;
        }
        if (next == pickIndex) return false;
        pickIndex = next;
        heroSlide = dir;
        refreshHero(true);
        Backdrop b = recs.backdrop(currentPick());
        if (b != null) showBackdrop(b);
        spoken.focusMoved();
        return true;
    }

    /** Swaps the background with a cross-fade (from one image to another, from the gradient to an image, or back). */
    private void showBackdrop(Backdrop b) {
        if (b == bgTo) return;
        long up = SystemClock.uptimeMillis();
        // In the middle of another swap, start from whichever is more visible.
        if (bgFadeAt == 0 || fadeEase(bgFadeAt, up) >= 0.5f) bgFrom = bgTo;
        bgTo = b;
        bgFadeAt = up;
        nightPair = false;
        if (b == null || glassOf(b) == null) return;
        if (bgFrom == null || glassOf(bgFrom) == null) {
            scene.setFrost(frostOf(b));
            scene.setGlassImage(glassOf(b));
        } else {
            scene.setGlassImages(glassOf(bgFrom), glassOf(b));
        }
    }

    /** What the glass shows: the photo lightened (by day), darkened (at night) or blended in between. */
    private int[] glassOf(Backdrop b) {
        if (b.nightGlass == null || night <= 0.001f) return b.lightGlass;
        if (night >= 0.999f) return b.nightGlass;
        // During the transition, the blend (only for the current background; a photo fading in uses the nearer side).
        if (b != bgTo) return night < 0.5f ? b.lightGlass : b.nightGlass;
        for (int i = 0; i < glassNight.length; i++) glassNight[i] = mix(b.lightGlass[i], b.nightGlass[i], night);
        return glassNight;
    }

    /** No photo: the glass reads the background's own gray (not Scene's default aurora, which isn't on screen). */
    private void neutralGlass() {
        int color = blend(0xFFEBEBF0, 0xFF141416, night);
        java.util.Arrays.fill(neutralFrostPx, color);
        java.util.Arrays.fill(neutralGlassPx, color);
        scene.setFrost(neutralFrostPx);
        scene.setGlassImage(neutralGlassPx);
        nightPair = false;
    }

    /** What the frosted glass shows (drawer, toasts): the blurred photo, darkened at night. */
    private int[] frostOf(Backdrop b) {
        if (b.nightFrost == null || night <= 0.001f) return b.frost;
        if (night >= 0.999f) return b.nightFrost;
        if (b != bgTo) return night < 0.5f ? b.frost : b.nightFrost;
        for (int i = 0; i < frostNight.length; i++) frostNight[i] = mix(b.frost[i], b.nightFrost[i], night);
        return frostNight;
    }

    // MARK: - Night look

    /** Day or night right now (from the sun at your location); `animate`: with the transition. */
    private void checkNight(boolean animate) {
        // Ambiance: dark glass everywhere (buttons, drawer), as couch-tv's scenes.
        boolean want = amb || data.isNight(System.currentTimeMillis());
        if (want == nightTarget) return;
        nightTarget = want;
        if (animate && running) {
            nightFrom = night;
            nightAt = SystemClock.uptimeMillis();
        } else {
            night = want ? 1 : 0;
            nightAt = 0;
            nightChanged();
        }
    }

    /** Advances the day ⇄ night transition; true while it runs. */
    private boolean tickNight(long up) {
        if (nightAt == 0) return false;
        float t = Ui.clamp((up - nightAt) / NIGHT_MS), to = nightTarget ? 1 : 0;
        night = nightFrom + (to - nightFrom) * t * t * (3 - 2 * t);
        if (t >= 1) {
            night = to;
            nightAt = 0;
        }
        nightChanged();
        return true;
    }

    /** Redraws for the current night value (the glass now reads the lightened, blended or darkened photo). */
    private void nightChanged() {
        if (bgFadeAt == 0 && bgTo != null && bgTo.lightGlass != null) {
            scene.setFrost(frostOf(bgTo));
            if (nightAt != 0 && bgTo.nightGlass != null) {
                if (!nightPair) {
                    scene.setGlassImages(bgTo.lightGlass, bgTo.nightGlass);
                    nightPair = true;
                }
                scene.setGlassMix(night);
            } else {
                scene.setGlassImage(glassOf(bgTo));
                nightPair = false;
            }
        } else if (bgFadeAt == 0 && bgTo == null) {
            neutralGlass();
        }
        heroDirty = statusDirty = tilesDirty = drawerDirty = true;
        sky.invalidate();
        platter.invalidate();
    }

    /** How dark it is: 0 = day, 1 = night (in between during the transition). */
    private float dark() {
        return night;
    }

    /** The day color or the night color, depending on the night value (blended during the transition). */
    private int tone(int onLight, int onDark) {
        return blend(onLight, onDark, dark());
    }

    private float tone(float onLight, float onDark) {
        return onLight + (onDark - onLight) * dark();
    }

    /** Text colors for the current night value (dark by day, white at night). */
    private void applyTone() {
        lTitle.setColor(tone(L_INK, WHITE));
        lTab.setColor(tone(L_DIM, 0xFF8E8E93));
        lTabOn.setColor(tone(L_INK, WHITE));
        lCardTitle.setColor(tone(L_INK, WHITE));
        lCardMeta.setColor(tone(L_DIM, 0xFF98989D));
        lQuote.setColor(tone(L_FAINT, 0xB8FFFFFF));
        lTip.setColor(tone(L_INK, WHITE));
        lDate.setColor(tone(L_DIM, 0xFF98989D));
        lClock.setColor(tone(L_INK, WHITE));
        lWeather.setColor(tone(L_DIM, 0xFF98989D));
        lClockQuote.setColor(tone(L_DIM, 0xFF98989D));
        staleQuote.setColor(tone(L_FAINT, 0x99FFFFFF));
    }

    private boolean tickBackgroundFade(long up) {
        if (bgFadeAt == 0) return false;
        float e = fadeEase(bgFadeAt, up);
        if (bgTo != null && bgFrom != null && glassOf(bgFrom) != null && glassOf(bgTo) != null) {
            if (drawerLayer.getVisibility() == VISIBLE || toast != null) {
                int[] from = frostOf(bgFrom), to = frostOf(bgTo);
                for (int i = 0; i < frostMix.length; i++) frostMix[i] = mix(from[i], to[i], e);
                scene.setFrost(frostMix);
            }
            scene.setGlassMix(e);
        }
        if (e >= 1) {
            bgFadeAt = 0;
            bgFrom = null;
            if (bgTo == null) {
                neutralGlass();
            } else {
                scene.setFrost(frostOf(bgTo));
                if (glassOf(bgTo) != null) scene.setGlassImage(glassOf(bgTo));
            }
        }
        return true;
    }

    private boolean tickHeroFade(long up) {
        if (heroFadeAt == 0) return false;
        if (fadeEase(heroFadeAt, up) >= 1) {
            heroFadeAt = 0;
            heroFrom = null;
        }
        return true;
    }

    private float fadeEase(long start, long up) {
        return fadeEase(start, up, FADE_MS);
    }

    private static float fadeEase(long start, long up, float duration) {
        float t = Ui.clamp((up - start) / duration);
        return t * t * (3 - 2 * t);
    }

    private static int mix(int a, int b, float f) {
        int r = Math.round(((a >> 16) & 255) * (1 - f) + ((b >> 16) & 255) * f);
        int g = Math.round(((a >> 8) & 255) * (1 - f) + ((b >> 8) & 255) * f);
        int bl = Math.round((a & 255) * (1 - f) + (b & 255) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    // MARK: - Background

    private void drawSky(Canvas c) {
        if (amb) drawAmbianceSky(c);
        else drawLightSky(c);
    }

    /** Blends a color on top (the drawer's veil) as part of drawing the image, without another layer. */
    private android.graphics.ColorFilter veil(float amount, int color) {
        if (amount <= 0.002f) return null;
        amount = Math.round(amount * 255) / 255f;
        if (amount == veilAmount && color == veilColor) return veilFilter;
        veilAmount = amount;
        veilColor = color;
        float keep = 1 - amount;
        return veilFilter = new android.graphics.ColorMatrixColorFilter(new float[] {
            keep, 0, 0, 0, ((color >> 16) & 255) * amount,
            0, keep, 0, 0, ((color >> 8) & 255) * amount,
            0, 0, keep, 0, (color & 255) * amount,
            0, 0, 0, 1, 0});
    }

    private void drawImage(Canvas c, Bitmap image, float alpha) {
        if (image == null || alpha <= 0.004f) return;
        imagePaint.setAlpha(Math.round(255 * Math.min(1, alpha)));
        c.drawBitmap(image, null, screen, imagePaint);
    }

    // MARK: - Hero

    private static void text(Canvas c, String s, float x, float y, Paint p, int color, float alpha) {
        if (s == null || s.isEmpty()) return;
        p.setColor(Ui.alpha(color, alpha));
        c.drawText(s, x, y, p);
    }

    // MARK: - Corner capsule: time and weather (when the hero shows a recommendation) and icon-only buttons

    /** Live TV, the inputs with a device on, All Apps and Settings. */
    private static List<HomeApps.Item> statusList(Context c) {
        List<HomeApps.Item> list = new ArrayList<>();
        list.addAll(HomeApps.shortcuts(c));
        list.add(HomeApps.settings());
        return list;
    }

    private void setStatusItems(List<HomeApps.Item> list) {
        boolean same = list.size() == statusItems.size();
        for (int i = 0; same && i < list.size(); i++) same = list.get(i).key.equals(statusItems.get(i).key);
        String focusedKey = statusIndex < statusItems.size() ? statusItems.get(statusIndex).key : null;
        statusItems = list;
        if (!same || statusFocus.length != list.size()) {
            statusFocus = new Spring[list.size()];
            statusRects = new RectF[list.size()];
            int index = Math.min(statusIndex, Math.max(0, list.size() - 1));
            for (int i = 0; i < statusFocus.length; i++) {
                statusFocus[i] = new Spring(0.26f, 0.85f, 0);
                statusRects[i] = new RectF();
                if (list.get(i).key.equals(focusedKey)) index = i;   // a device came on: keep focus on the same button
            }
            statusIndex = index;
            if (zone == Z_STATUS && list.isEmpty()) zone = Z_SHELF;
            aim(statusFocus, zone == Z_STATUS ? statusIndex : -1, true);   // only the capsule's springs
            statusDirty = true;
        }
        layoutStatus();
    }

    private boolean showInfo() {
        return hero != null && !hero.clock;
    }

    private void layoutStatus() {
        if (capsuleText == null) return;
        int n = statusItems.size();
        float b = BUTTON * k, gap = 4 * k, pad = 6 * k;
        float info = 0;
        if (showInfo()) {
            info = 26 * k + capsuleText.measureText(clockText);
            HomeData.Weather wx = data.weather;
            if (!Double.isNaN(wx.temp) && Prefs.weather()) {
                info += 22 * k + Symbols.width(getContext(), Symbols.weather(wx.code, wx.isDay), 24 * k) + 8 * k
                        + capsuleText.measureText(HomeData.degrees(wx.temp));
            }
            info += 22 * k;
        }
        capsuleInfoW = info;
        float buttons = n * b + Math.max(0, n - 1) * gap;
        float right = CONTENT_R * k, top = CAPSULE_TOP * k;
        float left = right - pad - buttons - (info > 0 ? info + 12 * k : pad);
        capsuleRect.set(left, top, right, top + CAPSULE_H * k);
        float x = right - pad - buttons, cy = capsuleRect.centerY();
        for (int i = 0; i < n; i++) {
            statusRects[i].set(x, cy - b / 2, x + b, cy + b / 2);
            x += b + gap;
        }
        statusDirty = true;
    }

    // MARK: - Quotes and shelf

    private void setShelf(List<HomeApps.Item> list) {
        wake();
        cancelReorder(true);    // the list changed under the move (an app installed or removed)
        tileShaders = new LinearGradient[0];
        boolean same = list.size() == shelf.size();
        for (int i = 0; same && i < list.size(); i++) same = list.get(i).key.equals(shelf.get(i).key);
        shelf = list;
        if (!same || tileFocus.length != list.size()) {
            tileFocus = new Spring[list.size()];
            tileSlide = new Spring[list.size()];
            tileRects = new RectF[list.size()];
            for (int i = 0; i < tileFocus.length; i++) {
                tileFocus[i] = new Spring(0.34f, 0.74f, 0);
                tileSlide[i] = new Spring(0.32f, 0.86f, 0);
                tileRects[i] = new RectF();
            }
            shelfIndex = Math.min(shelfIndex, Math.max(0, list.size() - 1));
            retarget(true);
            layoutShelf();
        }
        tilesDirty = true;
        platter.invalidate();
    }

    private void layoutShelf() {
        int n = shelf.size();
        ambTileShaders = new LinearGradient[n];
        // Ambiance uses the same row as the glass design (it only looks different), so the apps keep their size.
        float pad = SHELF_PAD * k, gap = TILE_GAP * k, th = L_TILE_H * k;
        float full = (CONTENT_R - MARGIN) * k;
        float tw = Math.min(TILE_MAX_W * k, (full - Math.max(0, n - 1) * gap) / Math.max(1, n));
        float width = n * tw + Math.max(0, n - 1) * gap, left = (w - width) / 2f;
        float top = L_PLATTER_TOP * k;
        platterRect.set(left - pad, top, left + width + pad, top + th + 2 * pad);
        float x = left, y = top + pad;
        for (int i = 0; i < n; i++) {
            tileRects[i].set(x, y, x + tw, y + th);
            x += tw + gap;
        }
        crispLogos.clear();
    }

    /** Shelf layer: the glass bar and its shadow (it only changes with the background). */
    private void drawPlatter(Canvas c) {
        if (shelf.isEmpty()) return;
        if (amb) {
            drawGallery(c);
            return;
        }
        float radius = (TILE_RADIUS + SHELF_PAD) * k;
        tmp.set(platterRect);
        tmp.offset(0, 18 * k);
        shadow.setColor(tone(0x1F000000, 0x52000000));
        shadows.draw(c, tmp, radius, SHADOW_BLUR * k, shadow);
        // White glass by day; smoked glass at night.
        scene.liquid(c, platterRect, radius, tone(0xFFFFFFFF, SMOKE), tone(0.42f, 0.12f), tone(0.03f, 0.08f),
                tone(30, 34) * k, tone(22, 28) * k, tone(0.65f, 0.95f), 1);
    }

    /** The quotes row's text and sizes, for one set of coins, prices and text size. */
    private final class Quotes {
        final int[] coins;
        final double[] prices;
        final float size, cap, halfCap;
        final String[] values;
        final float[] glyphs, widths;

        Quotes(int[] coins, double[] all, Paint text) {
            this.coins = coins;
            size = text.getTextSize();
            cap = Ui.cap(text);
            halfCap = Ui.halfCap(text);
            int n = coins.length;
            prices = new double[n];
            values = new String[n];
            glyphs = new float[n];
            widths = new float[n];
            for (int i = 0; i < n; i++) {
                prices[i] = all[coins[i]];
                values[i] = HomeData.compact(prices[i]);
                glyphs[i] = Glyphs.width(getContext(), HomeData.COINS[coins[i]], cap);
                widths[i] = text.measureText(values[i]);
            }
        }

        boolean matches(int[] now, double[] all, float textSize) {
            if (now != coins || textSize != size) return false;
            for (int i = 0; i < coins.length; i++) if (Double.compare(all[coins[i]], prices[i]) != 0) return false;
            return true;
        }
    }

    private Quotes quotes;

    /** Coin logo + price in the configured currency, in a row at the right end of the tab bar. */
    private void drawQuotes(Canvas c) {
        boolean clock = !picksOn();
        float right = platterRect.isEmpty() ? CONTENT_R * k : platterRect.right - SHELF_PAD * k;
        applyTone();
        Paint text = clock ? lClockQuote : lQuote;
        // The corner buttons' names appear in this row: the quotes fade out while one of them has focus.
        float fade = 1;
        for (int i = 3; i < 3 + lightButtons.size() && !clock; i++) fade = Math.min(fade, 1 - Ui.clamp(topFocus[i].value));
        if (fade <= 0.01f) return;
        int textColor = text.getColor();
        text.setColor(Ui.alpha(textColor, fade));
        int n = HomeData.coinCount();
        if (n == 0) { text.setColor(textColor); return; }
        // Measured once per set of prices: this row is redrawn on every frame of the cards' focus animation, and
        // measuring text there cost ~3 ms a frame on a Mi Box 3.
        int[] coins = HomeData.active();
        Quotes q = quotes;
        if (q == null || !q.matches(coins, data.prices, text.getTextSize())) {
            q = quotes = new Quotes(coins, data.prices, text);
        }
        // On the tab row, at the right.
        float base = clock ? L_QUOTES_BASE * k : (L_TABBAR_TOP + L_TABBAR_H / 2) * k + q.halfCap;
        float cap = q.cap, gap = (clock ? 8 : 6) * k, spacing = (clock ? 32 : 24) * k;
        float total = spacing * (n - 1);
        for (int i = 0; i < n; i++) total += q.glyphs[i] + gap + q.widths[i];
        float x = clock ? MARGIN * k : right - total;
        int coinColor = clock ? text.getColor() : Ui.alpha(tone(0xB38E8E93, 0x8CFFFFFF), fade);
        for (int i = 0; i < n; i++) {
            Glyphs.coin(getContext(), c, HomeData.COINS[coins[i]], x + q.glyphs[i] / 2, base - cap / 2, cap, coinColor);
            x += q.glyphs[i] + gap;
            c.drawText(q.values[i], x, base, text);
            x += q.widths[i] + spacing;
        }
        text.setColor(textColor);
        String stale = HomeData.staleness(data.pricesAt, 5 * 60_000L);
        if (stale.isEmpty()) return;
        if (clock) c.drawText(stale, x - spacing + 24 * k + staleQuote.measureText(stale), base, staleQuote);
        else c.drawText(stale, right - total - 24 * k, base, staleQuote);
    }

    private void drawTiles(Canvas c) {
        // The focused one last: it grows over its neighbors without being covered by them.
        int top = -1;
        float most = 0.02f;
        for (int i = 0; i < shelf.size(); i++) {
            if (tileFocus[i].value > most) {
                most = tileFocus[i].value;
                top = i;
            }
        }
        if (liftIndex >= 0 && liftIndex < shelf.size() && moveLift.value > 0.02f) top = liftIndex;
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < shelf.size(); i++) {
                if ((pass == 0) == (i == top)) continue;
                // Moving apps: the tile slides from where it was and the lifted one wiggles (only then: no extra work
                // otherwise).
                float dx = i < tileSlide.length ? tileSlide[i].value : 0;
                float angle = i == liftIndex ? wiggle * moveLift.value : 0;
                if (dx == 0 && angle == 0) {
                    drawShelfTile(c, i);
                    continue;
                }
                c.save();
                c.translate(dx, 0);
                c.rotate(angle, tileRects[i].centerX(), tileRects[i].centerY());
                drawShelfTile(c, i);
                c.restore();
            }
        }
    }

    /**
     * App icon like the ones in the tvOS 27 Dock: the brand color edge to edge (a soft gradient) with the logo.
     * Focused: it grows 20% from the center, with a deep shadow (it "rises" toward the viewer) and a subtle glow at the
     * top. No border and no reflection, as Apple does it.
     */
    private void drawShelfTile(Canvas c, int i) {
        HomeApps.Item it = shelf.get(i);
        // Lifted to be moved: a little bigger than focused, with a deeper shadow.
        float l = i == liftIndex ? Math.max(0, moveLift.value) : 0;
        float f = tileFocus[i].value, fc = Ui.clamp(f), s = 1 + grow() * f + LIFT_GROW * l;
        RectF base = tileRects[i];
        float bw = base.width(), bh = base.height(), r0 = TILE_RADIUS * k;
        float cx = base.centerX(), cy = base.centerY();
        cell.set(cx - bw * s / 2, cy - bh * s / 2, cx + bw * s / 2, cy + bh * s / 2);
        float r = r0 * s;
        if (amb) {
            drawGalleryTile(c, i, it, s, fc);
            return;
        }
        // Shadow at the resting icon size, enlarged by the transform (so the blur stays cached): short at rest, deep
        // and lower when focused.
        c.save();
        c.translate(cx, cy);
        c.scale(s, s);
        tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
        tmp.offset(0, (4 + 14 * f + 6 * l) * k);
        shadowDeep.setColor(Ui.alpha(0xFF000000, tone(0.14f, 0.3f) + tone(0.18f, 0.3f) * fc + 0.14f * Ui.clamp(l)));
        shadows.draw(c, tmp, r0, DEEP_BLUR * k, shadowDeep);
        c.restore();
        int[] style = TILE_STYLE.get(it.key);
        if (it.logo != null && style != null) {
            if (tileShaders.length != shelf.size() || tileShaderH != bh) {
                tileShaders = new LinearGradient[shelf.size()];
                tileShaderH = bh;
                tileGlow = new LinearGradient(0, -bh / 2, 0, 0, 0x14FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
            }
            if (tileShaders[i] == null) {
                tileShaders[i] = new LinearGradient(0, -bh / 2, 0, bh / 2, style[0], style[1], Shader.TileMode.CLAMP);
            }
            c.save();
            c.translate(cx, cy);
            c.scale(s, s);
            tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
            tileFill.setShader(tileShaders[i]);
            tileFill.setAlpha(255);
            c.drawRoundRect(tmp, r0, r0, tileFill);
            if (fc > 0.01f) {
                tileFill.setShader(tileGlow);
                tileFill.setAlpha(Math.round(255 * fc));
                c.drawRoundRect(tmp, r0, r0, tileFill);
                tileFill.setAlpha(255);
            }
            tileFill.setShader(null);
            c.restore();
            drawLogo(c, it, cell, s, style[2]);
        } else if (it.logo != null) {
            tileFill.setShader(null);
            tileFill.setColor(0xFF161618);
            c.drawRoundRect(cell, r, r, tileFill);
            drawLogo(c, it, cell, s, 0);
        } else {
            if (it.tile != null) roundImage(c, it.tile, cell, r);
        }
    }

    /**
     * `image` stretched over `cell`, with corners of radius `r`. Android 12+ clips to the rounded shape; on Android 9 to
     * 11 that anti-aliased clip costs the GPU a mask on every frame of a focus animation (measured on a Mi Box 3: most of
     * a 49 ms frame), so there the image is the shader of a rounded rectangle instead, which looks the same.
     */
    private void roundImage(Canvas c, Bitmap image, RectF cell, float r) {
        if (!Ui.LEGACY) {
            clip.reset();
            clip.addRoundRect(cell, r, r, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            c.drawBitmap(image, null, cell, bitmapPaint);
            c.restore();
            return;
        }
        BitmapShader shader = imageShaders.get(image);
        if (shader == null) {
            shader = new BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            imageShaders.put(image, shader);
        }
        imageMatrix.setScale(cell.width() / image.getWidth(), cell.height() / image.getHeight());
        imageMatrix.postTranslate(cell.left, cell.top);
        shader.setLocalMatrix(imageMatrix);
        imageFill.setShader(shader);
        c.drawRoundRect(cell, r, r, imageFill);
        imageFill.setShader(null);
    }

    /**
     * Logo at its "optical" size (all with the same amount of ink, plus each one's own adjustment, never past 80% × 62%
     * of the tile), centered and already filtered down to the focused tile size: when focused it is drawn pixel for
     * pixel, without resampling.
     */
    private void drawLogo(Canvas c, HomeApps.Item it, RectF box, float s, int mode) {
        Bitmap logo = crispLogo(it, mode == 2 && it.logoDark != null);
        if (logo == null) return;
        float scale = s / (1 + grow());
        float dw = logo.getWidth() * scale, dh = logo.getHeight() * scale;
        float left = box.centerX() - dw / 2, top = box.centerY() - dh / 2;
        if (scale > 0.998f) {
            left = Math.round(left);
            top = Math.round(top);
        }
        tmp.set(left, top, left + dw, top + dh);
        bitmapPaint.setColorFilter(mode == 1 ? whiteLogo : null);
        c.drawBitmap(logo, null, tmp, bitmapPaint);
        bitmapPaint.setColorFilter(null);
    }

    private Bitmap crispLogo(HomeApps.Item it, boolean dark) {
        Bitmap src = dark ? it.logoDark : it.logo;
        if (tileRects.length == 0) return src;
        String key = it.key + "@" + System.identityHashCode(src) + "@" + Math.round(tileRects[0].width());
        Bitmap cached = crispLogos.get(key);
        if (cached != null) return cached;
        float bw = tileRects[0].width() * (1 + grow()), bh = tileRects[0].height() * (1 + grow());
        float lw = src.getWidth(), lh = src.getHeight();
        float scale = (float) Math.sqrt(bw * bh * 0.085f / (lw * lh * Math.max(0.08f, it.logoInk))) * it.logoScale;
        scale = Math.min(scale, Math.min(bw * 0.76f / lw, bh * 0.58f / lh));
        Bitmap out = downscale(src, Math.round(lw * scale), Math.round(lh * scale));
        crispLogos.put(key, out);
        return out;
    }

    /** Halves the size while it can (a 2×2 average, no aliasing), then finishes at the exact size. */
    private static Bitmap downscale(Bitmap src, int w, int h) {
        w = Math.max(1, w);
        h = Math.max(1, h);
        Bitmap b = src;
        while (b.getWidth() / 2 >= w && b.getHeight() / 2 >= h) {
            Bitmap half = Bitmap.createScaledBitmap(b, b.getWidth() / 2, b.getHeight() / 2, true);
            if (b != src) b.recycle();
            b = half;
        }
        Bitmap out = Bitmap.createScaledBitmap(b, w, h, true);
        if (b != src && b != out) b.recycle();
        return out;
    }

    // MARK: - Bottom drawer

    private static List<HomeApps.Item> drawerList(Context c) {
        List<HomeApps.Item> list = HomeApps.allInputs(c);
        list.addAll(HomeApps.drawerShortcuts());
        return list;
    }

    private void setDrawerItems(List<HomeApps.Item> list) {
        int inputs = 0;
        while (inputs < list.size() && (list.get(inputs).kind == HomeApps.INPUT || list.get(inputs).kind == HomeApps.LIVE_TV)) inputs++;
        boolean same = list.size() == drawerItems.size();
        for (int i = 0; same && i < list.size(); i++) {
            same = list.get(i).key.equals(drawerItems.get(i).key) && list.get(i).connected == drawerItems.get(i).connected;
        }
        drawerItems = list;
        drawerInputs = inputs;
        if (drawerFocus.length != list.size()) {
            drawerFocus = new Spring[list.size()];
            drawerRects = new RectF[list.size()];
            for (int i = 0; i < drawerFocus.length; i++) {
                drawerFocus[i] = new Spring(0.28f, 0.85f, 0);
                drawerRects[i] = new RectF();
            }
            drawerIndex = Math.min(drawerIndex, Math.max(0, list.size() - 1));
            retarget(true);
        }
        layoutDrawer();
        if (!same) drawerDirty = true;
    }

    private void layoutDrawer() {
        int n = drawerItems.size();
        float left = MARGIN * k, right = CONTENT_R * k;
        float gap = 18 * k, groupGap = 56 * k;
        int groups = drawerInputs > 0 && drawerInputs < n ? 2 : 1;
        float tw = Math.min(230 * k, (right - left - Math.max(0, n - groups) * gap - (groups - 1) * groupGap) / Math.max(1, n));
        float x = left, top = ROW_TOP * k;
        for (int i = 0; i < n; i++) {
            if (i == drawerInputs && i > 0) x += groupGap - gap;
            drawerRects[i].set(x, top, x + tw, top + ROW_H * k);
            x += tw + gap;
        }
        float cardsTop = CARDS_TOP * k, bottom = cardsTop + CARDS_H * k, cardGap = 32 * k;
        boolean wx = Prefs.weather();
        quotesOn = Prefs.quotes() && HomeData.active().length > 0;
        todayOn = Prefs.daily() || (!Prefs.childName().isEmpty() && Daily.age(Prefs.childBirth(), System.currentTimeMillis()) != null);
        photoOn = Prefs.photos() && Album.configured() && album.count() > 0;
        // Fixed widths for the quotes, today and photo (square) cards; the weather takes the rest. When the row is
        // too full, the photo goes first, then today's card.
        float quotesW = 640 * k, todayW = 560 * k, photoW = CARDS_H * k, minWeather = 600 * k;
        for (int pass = 0; pass < 3; pass++) {
            float fixed = (quotesOn ? quotesW + cardGap : 0) + (todayOn ? todayW + cardGap : 0) + (photoOn ? photoW + cardGap : 0);
            if (!wx || right - left - fixed >= minWeather) break;
            if (photoOn) photoOn = false;
            else if (todayOn) todayOn = false;
        }
        float cx = left;
        float weatherW = (right - left) - (quotesOn ? quotesW + cardGap : 0) - (todayOn ? todayW + cardGap : 0) - (photoOn ? photoW + cardGap : 0);
        if (wx) {
            weatherCard.set(cx, cardsTop, cx + weatherW, bottom);
            cx += weatherW + cardGap;
        }
        if (!wx && !todayOn && !photoOn) quotesW = right - left;   // alone, it takes the whole row
        if (quotesOn) {
            quotesCard.set(cx, cardsTop, cx + quotesW, bottom);
            cx += quotesW + cardGap;
        }
        if (todayOn) {
            if (!wx && !photoOn) todayW = right - cx;
            todayCard.set(cx, cardsTop, cx + todayW, bottom);
            cx += todayW + cardGap;
        }
        if (photoOn) photoCard.set(right - photoW, cardsTop, right, bottom);
        // The hours that fit beside the current conditions (6 on a wide card, fewer on a narrow one).
        weatherHours = Math.max(2, Math.min(6, (int) ((weatherCard.width() - 422 * k) / (72 * k))));
        drawerDirty = true;
    }

    private void openDrawer() {
        if (drawerItems.isEmpty() || Prefs.kidMode()) return;
        drawerOpen = true;
        drawer.target = 1;
        zone = Z_DRAWER;
        drawerIndex = shelf.isEmpty() ? 0 : nearest(drawerRects, tileRects[shelfIndex].centerX());
        for (int i = 0; i < drawerFocus.length; i++) drawerFocus[i].snap(i == drawerIndex ? 1 : 0);
        drawerDirty = true;
    }

    private void closeDrawer() {
        drawerOpen = false;
        drawer.target = 0;
        zone = Z_SHELF;
        for (Spring f : drawerFocus) f.snap(0);   // the drawer goes away: its focus doesn't need to animate
        if (!shelf.isEmpty() && drawerIndex < drawerRects.length) shelfIndex = nearest(tileRects, drawerRects[drawerIndex].centerX());
    }

    /** Color for the drawer's text and symbols: dark by day, white at night. */
    private int drawerInk(float alpha) {
        return Ui.alpha(tone(L_INK, 0xFFFFFFFF), alpha);
    }

    /** Glass for a drawer card or button: white by day, smoked at night (both during the transition). */
    private void drawerGlass(Canvas c, RectF r, float radius, float lightTint, int shadowColor, float drop) {
        float dk = dark();
        if (dk < 0.999f) {
            tmp.set(r);
            tmp.offset(0, drop);
            shadow.setColor(Ui.alpha(shadowColor, 1 - dk));
            shadows.draw(c, tmp, radius, SHADOW_BLUR * k, shadow);
            scene.glass(c, r, radius, 0xFFFFFFFF, lightTint, 0, 0, 0.02f, 1, 1 - dk);
        }
        if (dk > 0.001f) scene.glass(c, r, radius, SMOKE, 0.4f, 0, 0, 0.02f, 1, dk);
    }

    private void drawerCard(Canvas c, RectF r) {
        drawerGlass(c, r, 30 * k, 0.72f, 0x1A000000, 10 * k);
    }

    private void drawDrawer(Canvas c) {
        if (drawerItems.isEmpty()) return;
        rowTitle.setColor(tone(L_DIM, 0xB3FFFFFF));
        cardTitle.setColor(tone(L_DIM, 0xB3FFFFFF));
        cardText.setColor(drawerInk(0.95f));
        cardDim.setColor(tone(L_DIM, 0xADFFFFFF));
        cardDimRight.setColor(tone(L_FAINT, 0x99FFFFFF));
        bigTemp.setColor(drawerInk(1));
        hourPaint.setColor(tone(L_DIM, 0xADFFFFFF));
        hourTemp.setColor(drawerInk(0.95f));
        pricePaint.setColor(drawerInk(0.95f));
        float titleBase = ROW_TITLE * k;
        if (drawerInputs > 0) c.drawText(Ui.tr("Entradas", "Inputs"), drawerRects[0].left + 4 * k, titleBase, rowTitle);
        if (drawerInputs < drawerItems.size()) c.drawText(Ui.tr("Atalhos", "Shortcuts"), drawerRects[drawerInputs].left + 4 * k, titleBase, rowTitle);
        int top = -1;
        for (int i = 0; i < drawerItems.size(); i++) if (drawerFocus[i].value > 0.02f && (top < 0 || drawerFocus[i].value > drawerFocus[top].value)) top = i;
        for (int i = 0; i < drawerItems.size(); i++) if (i != top) drawDrawerTile(c, i);
        if (top >= 0) drawDrawerTile(c, top);
        if (Prefs.weather()) drawWeatherCard(c, weatherCard);
        if (quotesOn) drawQuotesCard(c, quotesCard);
        if (todayOn) drawTodayCard(c, todayCard);
        if (photoOn) drawPhotoCard(c, photoCard);
    }

    /** Square drawer button: symbol and name; an input with no device is dimmed. Focused: white, with dark text. */
    private void drawDrawerTile(Canvas c, int i) {
        HomeApps.Item it = drawerItems.get(i);
        float f = Ui.clamp(drawerFocus[i].value), s = 1 + 0.07f * f;
        RectF base = drawerRects[i];
        float cx = base.centerX(), cy = base.centerY();
        cell.set(cx - base.width() * s / 2, cy - base.height() * s / 2, cx + base.width() * s / 2, cy + base.height() * s / 2);
        float r = 20 * k * s;
        if (f > 0.01f) {
            tmp.set(cell);
            tmp.offset(0, 12 * k * f);
            shadow.setColor(Ui.alpha(0xFF000000, 0.45f * f));
            shadows.draw(c, tmp, r, SHADOW_BLUR * k, shadow);
        }
        if (f < 0.99f) drawerGlass(c, cell, r, 0.7f, 0x14000000, 6 * k);
        if (f > 0.01f) {
            fill.setShader(null);
            fill.setColor(Ui.alpha(WHITE, f));
            c.drawRoundRect(cell, r, r, fill);
        }
        boolean off = it.kind == HomeApps.INPUT && !it.connected;
        int ink = blend(tone(off ? 0xFF8E8E93 : L_INK, off ? 0x6BFFFFFF : 0xF2FFFFFF), INK, f);
        Symbols.draw(getContext(), c, it.symbol, cx, cell.top + cell.height() * 0.4f, 34 * k * s, ink);
        drawerLabel.setColor(ink);
        drawerLabel.setTextSize(23 * k * s);
        float room = cell.width() - 16 * k, wide = drawerLabel.measureText(it.label);
        // A long name ("Home Settings", an input you renamed) shrinks a little before it gets cut.
        if (wide > room) drawerLabel.setTextSize(Math.max(18 * k * s, 23 * k * s * room / wide));
        fitPaint.set(drawerLabel);
        String label = TextUtils.ellipsize(it.label, fitPaint, room, TextUtils.TruncateAt.END).toString();
        c.drawText(label, cx, cell.top + cell.height() * 0.8f, drawerLabel);
        drawerLabel.setTextSize(23 * k);
    }

    /** Weather for your location: now (large), the next 6 hours, and sunrise and sunset. */
    private void drawWeatherCard(Canvas c, RectF r) {
        drawerCard(c, r);
        if (Ui.LEGACY) weatherSnapshot.draw(c, r, drawerCardsKey(), cc -> drawWeather(cc, r));
        else drawWeather(c, r);
    }

    private void drawWeather(Canvas c, RectF r) {
        refreshDrawerText();
        float x = r.left + 34 * k;
        c.drawText(weatherTitle, x, r.top + 54 * k, cardTitle);
        HomeData.Weather wx = textWeather;
        if (Double.isNaN(wx.temp)) {
            c.drawText(Ui.tr("Sem dados do clima agora.", "No weather data right now."), x, r.top + 120 * k, cardDim);
            return;
        }
        String symbol = Symbols.weather(wx.code, wx.isDay);
        float sw = Symbols.width(getContext(), symbol, 52 * k);
        Symbols.draw(getContext(), c, symbol, x + sw / 2, r.top + 132 * k, 52 * k, drawerInk(0.95f));
        c.drawText(nowTemp, x + sw + 18 * k - Ui.leftBearing(bigTemp, nowTemp), r.top + 170 * k, bigTemp);
        c.drawText(HomeData.condition(wx.code, wx.isDay), x, r.top + 220 * k, cardText);
        c.drawText(highLow, x, r.top + 258 * k, cardDim);
        float split = r.left + 392 * k;
        fill.setShader(null);
        fill.setColor(tone(0x1A000000, 0x24FFFFFF));
        c.drawRoundRect(split - k, r.top + 34 * k, split + k, r.bottom - 34 * k, k, k, fill);
        float hx = split + 30 * k, hw = (r.right - 30 * k - hx) / weatherHours;
        for (int i = 0; i < wx.hours.size() && i < weatherHours; i++) {
            float hc = hx + hw * (i + 0.5f);
            c.drawText(hourText[i], hc, r.top + 96 * k, hourPaint);
            Symbols.draw(getContext(), c, Symbols.weather(wx.hourCode.get(i), wx.hourDay.get(i)), hc, r.top + 142 * k, 30 * k, drawerInk(0.9f));
            c.drawText(hourTempText[i], hc, r.top + 196 * k, hourTemp);
        }
        // Bottom line: rain soon, pollen and air first (what changes plans), then sunrise and sunset, as room allows.
        float sx = hx, base = r.top + 258 * k, end = r.right - 30 * k, sep = 36 * k;
        for (String extra : new String[] {rainText, pollenText, airText}) {
            if (extra.isEmpty() || sx + cardDim.measureText(extra) > end) continue;
            c.drawText(extra, sx, base, cardDim);
            sx += cardDim.measureText(extra) + sep;
        }
        if (wx.sunrise != 0 && sx + sunWidth(sunriseText) <= end) sx = sunItem(c, "sunrise", sunriseText, sx, base) + sep;
        if (wx.sunset != 0 && sx + sunWidth(sunsetText) <= end) sunItem(c, "sunset", sunsetText, sx, base);
    }

    private float sunWidth(String label) {
        return Symbols.width(getContext(), "sunrise", 22 * k) + 10 * k + cardDim.measureText(label);
    }

    private void refreshDrawerText() {
        HomeData.Weather wx = data.weather;
        rainText = HomeData.rainText(wx);   // "around 20:40" turns into "any minute": every time
        boolean settings = Prefs.version != textPrefs || !Ui.language.equals(textLanguage);
        textPrefs = Prefs.version;
        textLanguage = Ui.language;
        if (wx != textWeather || settings) {
            textWeather = wx;
            weatherTitle = Prefs.city().isEmpty() ? Ui.tr("Clima", "Weather") : Prefs.city();
            nowTemp = HomeData.degrees(wx.temp);
            highLow = Ui.ru ? "Макс. " + HomeData.degrees(wx.max) + "   Мин. " + HomeData.degrees(wx.min)
                    : Ui.fr ? "Max. " + HomeData.degrees(wx.max) + "   Min. " + HomeData.degrees(wx.min)
                    : Ui.en ? "H:" + HomeData.degrees(wx.max) + "   L:" + HomeData.degrees(wx.min)
                    : Ui.de ? "H:" + HomeData.degrees(wx.max) + "   T:" + HomeData.degrees(wx.min)
                    : "Máx. " + HomeData.degrees(wx.max) + "   Mín. " + HomeData.degrees(wx.min);
            for (int i = 0; i < wx.hours.size() && i < 6; i++) {
                hourText[i] = HomeData.hour(wx.hours.get(i));
                hourTempText[i] = HomeData.degrees(wx.hourTemp.get(i));
            }
            airText = HomeData.airText(wx);
            pollenText = HomeData.pollenText(wx);
            sunriseText = Ui.tr("Nascer ", "Sunrise ") + Ui.time(wx.sunrise);
            sunsetText = Ui.tr("Pôr do sol ", "Sunset ") + Ui.time(wx.sunset);
        }
        long minute = System.currentTimeMillis() / 60_000;
        if (data.pricesAt != textPricesAt || minute != textMinute || settings) {
            textPricesAt = data.pricesAt;
            textMinute = minute;
            String stale = HomeData.staleness(data.pricesAt, 5 * 60_000L);
            staleText = stale.isEmpty() ? Ui.tr("variação em 24 h", "24h change") : Ui.tr("de ", "", "de ") + stale;
            for (int i = 0; i < HomeData.COINS.length; i++) {
                priceText[i] = HomeData.brl(data.prices[i]);
                changeText[i] = HomeData.change(data.changes[i]);
            }
        }
    }

    private float sunItem(Canvas c, String symbol, String label, float x, float base) {
        float size = 22 * k, sw = Symbols.width(getContext(), symbol, size);
        Symbols.draw(getContext(), c, symbol, x + sw / 2, base - Ui.halfCap(cardDim), size, tone(L_DIM, 0xB3FFFFFF));
        c.drawText(label, x + sw + 10 * k, base, cardDim);
        return x + sw + 10 * k + cardDim.measureText(label);
    }

    /** Prices in the configured currency with the 24 h change (green/red, like Apple's Stocks app). */
    private void drawQuotesCard(Canvas c, RectF r) {
        drawerCard(c, r);
        if (Ui.LEGACY) quotesSnapshot.draw(c, r, drawerCardsKey(), cc -> drawPrices(cc, r));
        else drawPrices(c, r);
    }

    /**
     * What the drawer cards show depends on: the data, the settings, the language, day or night, and the minute (the
     * sunrise and sunset, "12 min ago").
     */
    private String drawerCardsKey() {
        return data.weatherAt + "|" + data.pricesAt + "|" + Prefs.version + "|" + Ui.language + "|"
                + Float.floatToIntBits(dark()) + "|" + System.currentTimeMillis() / 60_000;
    }

    /**
     * Android 9 to 11: a drawer card's content (its text and symbols, not its glass) kept as a bitmap. The drawer is
     * redrawn on every frame of its focus animation, and laying that text out again took ~15 ms a frame on a Mi Box 3.
     */
    private static final class Snapshot {
        private Bitmap bitmap;
        private String key = "";

        void draw(Canvas c, RectF r, String key, Consumer<Canvas> content) {
            int left = Math.round(r.left), top = Math.round(r.top);
            int w = Math.max(1, Math.round(r.right) - left), h = Math.max(1, Math.round(r.bottom) - top);
            if (bitmap == null || bitmap.getWidth() != w || bitmap.getHeight() != h) {
                bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                this.key = "";
            }
            if (!key.equals(this.key)) {
                bitmap.eraseColor(0);
                Canvas cc = new Canvas(bitmap);
                cc.translate(-left, -top);
                content.accept(cc);
                this.key = key;
            }
            c.drawBitmap(bitmap, left, top, null);
        }
    }

    private final Snapshot weatherSnapshot = new Snapshot(), quotesSnapshot = new Snapshot(), todaySnapshot = new Snapshot();
    private String rainText = "", airText = "", pollenText = "";

    private void drawPrices(Canvas c, RectF r) {
        float x = r.left + 34 * k, right = r.right - 34 * k;
        refreshDrawerText();
        c.drawText(Ui.tr("Cotações", "Crypto"), x, r.top + 54 * k, cardTitle);
        c.drawText(staleText, right, r.top + 54 * k, cardDimRight);
        float cap = Ui.cap(cardText);
        int[] coins = HomeData.active();
        for (int j = 0; j < coins.length; j++) {
            int i = coins[j];
            float base = r.top + (110 + 52 * j) * k, mid = base - cap / 2;
            float gw = Glyphs.width(getContext(), HomeData.COINS[i], cap);
            Glyphs.coin(getContext(), c, HomeData.COINS[i], x + 14 * k, mid, cap, tone(L_DIM, 0xCCFFFFFF));
            c.drawText(HomeData.coinName(i), x + Math.max(gw, 28 * k) / 2 + 30 * k, base, cardText);
            c.drawText(priceText[i], right - 128 * k, base, pricePaint);
            double change = data.changes[i];
            if (Double.isNaN(change)) continue;
            int color = change >= 0 ? tone(0xFF248A3D, UP_COLOR) : tone(0xFFD70015, DOWN_COLOR);
            tmp.set(right - 108 * k, mid - 17 * k, right, mid + 17 * k);
            fill.setShader(null);
            fill.setColor(Ui.alpha(color, 0.2f));
            c.drawRoundRect(tmp, 17 * k, 17 * k, fill);
            changePaint.setColor(color);
            c.drawText(changeText[i], tmp.centerX(), mid + Ui.halfCap(changePaint), changePaint);
        }
    }

    // MARK: - Today card: the quote of the day and the age counter

    private void drawTodayCard(Canvas c, RectF r) {
        drawerCard(c, r);
        if (Ui.LEGACY) todaySnapshot.draw(c, r, drawerCardsKey(), cc -> drawToday(cc, r));
        else drawToday(c, r);
    }

    private void drawToday(Canvas c, RectF r) {
        float x = r.left + 34 * k, room = r.width() - 68 * k;
        long now = System.currentTimeMillis();
        c.drawText(Ui.tr("Hoje", "Today", "Hoy"), x, r.top + 54 * k, cardTitle);
        float top = r.top + 76 * k;
        int[] age = Daily.age(Prefs.childBirth(), now);
        String name = Prefs.childName();
        if (age != null && !name.isEmpty()) {
            fitPaint.set(cardText);
            fitPaint.setTypeface(Ui.semibold);
            String line = TextUtils.ellipsize(Daily.ageLine(name, age), fitPaint, room, TextUtils.TruncateAt.END).toString();
            c.drawText(line, x, top + 30 * k, fitPaint);
            top += 44 * k;
            String mark = Daily.milestone(age);
            if (!mark.isEmpty()) {
                c.drawText(mark, x, top + 22 * k, cardDim);
                top += 34 * k;
            }
            top += 14 * k;
        }
        if (!Prefs.daily()) return;
        String[] q = Daily.quote(now);
        float bottom = r.bottom - 30 * k;
        boolean author = !q[1].isEmpty();
        float authorH = author ? 34 * k : 0;
        quoteText.set(cardText);
        quoteText.setColor(drawerInk(0.9f));
        quoteText.setTextSize((top > r.top + 100 * k ? 24 : 27) * k);
        int lines = Math.max(1, (int) ((bottom - authorH - top) / (quoteText.getTextSize() * 1.3f)));
        String text = "« " + q[0] + " »";
        StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), quoteText, Math.round(room))
                .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0, 1.08f)
                .setIncludePad(false).build();
        c.save();
        c.translate(x, top);
        layout.draw(c);
        c.restore();
        if (author) c.drawText("— " + q[1], x, top + layout.getHeight() + 30 * k, cardDim);
    }

    // MARK: - Photo card: an iCloud shared album, one photo a minute with a crossfade

    private void openPhotos() {
        click.open();
        Intent i = new Intent(activity, PhotosActivity.class).putExtra(PhotosActivity.START, album.shownIndex());
        try {
            activity.startActivity(i);
        } catch (RuntimeException e) {
            showToast(Ui.tr("Não deu para abrir as fotos.", "Couldn't open the photos.", "No se pudieron abrir las fotos."));
        }
    }

    /** Loads the next photo in the background; it fades in once decoded. */
    private void nextPhoto() {
        if (photoLoading || !Prefs.photos() || !Album.configured()) return;
        int size = Math.round(CARDS_H * k);
        if (size <= 0) return;
        photoLoading = true;
        photoNextAt = SystemClock.uptimeMillis() + PHOTO_EVERY;
        LOADER.execute(() -> {
            Bitmap b = album.nextSquare(size);
            handler.post(() -> {
                photoLoading = false;
                if (b == null) return;
                if (photoOld != null) photoOld.recycle();
                photoOld = photoNow;
                photoOldShader = photoNowShader;
                photoNow = b;
                photoNowShader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                photoFadeAt = SystemClock.uptimeMillis();
                if (!photoOn) layoutDrawer();
                drawerDirty = true;
                wake();
            });
        });
    }

    /** True while a photo is fading in; also starts the next photo when it's due (only with the drawer open). */
    private boolean tickPhoto(long up) {
        if (!photoOn) return false;
        if (drawerOpen && !photoLoading && up >= photoNextAt) nextPhoto();
        return photoNow != null && up - photoFadeAt < PHOTO_FADE;
    }

    private void drawPhotoCard(Canvas c, RectF r) {
        float radius = 30 * k;
        drawerCard(c, r);
        float t = photoNow == null ? 0 : Ui.clamp((SystemClock.uptimeMillis() - photoFadeAt) / (float) PHOTO_FADE);
        t = t * t * (3 - 2 * t);
        if (photoOldShader != null && t < 1) drawPhoto(c, r, radius, photoOldShader, 1);
        if (photoNowShader != null) drawPhoto(c, r, radius, photoNowShader, t);
        if (zone == WIDGETS && widgetIndex == 3 && !sheetOpen) {
            // Focused (↓ from the drawer's buttons): a white ring, as on the other focused items.
            photoRing.setStrokeWidth(5 * k);
            c.drawRoundRect(r.left + 2.5f * k, r.top + 2.5f * k, r.right - 2.5f * k, r.bottom - 2.5f * k, radius, radius, photoRing);
        }
    }

    private final Paint photoRing = makeRing();

    private static Paint makeRing() {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(0xFFFFFFFF);
        return p;
    }

    /** The photo in the card's rounded shape: a shader, not a clip (cheaper on older GPUs). */
    private void drawPhoto(Canvas c, RectF r, float radius, BitmapShader shader, float alpha) {
        photoMatrix.setTranslate(r.left, r.top);
        shader.setLocalMatrix(photoMatrix);
        photoPaint.setShader(shader);
        photoPaint.setAlpha(Math.round(255 * alpha));
        c.drawRoundRect(r, radius, radius, photoPaint);
        photoPaint.setShader(null);
    }

    private final Paint photoPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.Matrix photoMatrix = new android.graphics.Matrix();
    private final TextPaint quoteText = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    // MARK: - Focus

    /** Sets the springs' targets from the current focus (snap: no animation). */
    private void retarget(boolean snap) {
        if (amb && zone == Z_SHELF && !sheetOpen) {
            // "Tonight" follows the focused app, once the focus rests a moment (racing along the shelf loads nothing).
            handler.removeCallbacks(followShelf);
            handler.postDelayed(followShelf, 250);
        }
        if (cardIndex != followedCard) {
            followedCard = cardIndex;
            handler.removeCallbacks(followCard);
            handler.postDelayed(followCard, 700);
        }
        // Only the group whose focus changed is redrawn (moving along the shelf doesn't redraw the hero or capsule).
        boolean tilesChanged = aim(tileFocus, !sheetOpen && zone == Z_SHELF ? shelfIndex : -1, snap);
        boolean statusChanged = aim(statusFocus, !sheetOpen && zone == Z_STATUS ? statusIndex : -1, snap);
        boolean drawerChanged = aim(drawerFocus, !sheetOpen && zone == Z_DRAWER ? drawerIndex : -1, snap);
        boolean heroChanged = heroFocus.target != (!sheetOpen && zone == Z_HERO ? 1 : 0);
        heroFocus.target = !sheetOpen && zone == Z_HERO ? 1 : 0;
        if (snap) heroFocus.snap(heroFocus.target);
        boolean topChanged = aim(topFocus, !sheetOpen && zone == Z_TOP ? topIndex : -1, snap);
        heroChanged |= aim(cardFocus, !sheetOpen && zone == Z_CARDS ? cardIndex : -1, snap) | topChanged;
        statusChanged |= topChanged;
        tilesDirty |= snap || tilesChanged;
        statusDirty |= snap || statusChanged;
        heroDirty |= snap || heroChanged;
        drawerDirty |= snap || drawerChanged;
        spoken.focusMoved();
    }

    /** Aims a group's springs (only `focused` at 1); returns true if any target changed. */
    private static boolean aim(Spring[] springs, int focused, boolean snap) {
        boolean changed = false;
        for (int i = 0; i < springs.length; i++) {
            float target = i == focused ? 1 : 0;
            changed |= springs[i].target != target;
            springs[i].target = target;
            if (snap) springs[i].snap(target);
        }
        return changed;
    }

    // MARK: - "All Apps" sheet

    private void setOthers(List<HomeApps.Item> list) {
        others = list;
        gridFocus = new Spring[list.size()];
        for (int i = 0; i < gridFocus.length; i++) gridFocus[i] = new Spring(0.3f, 0.82f, 0);
        gridLabels = null;
        gridIndex = Math.min(gridIndex, Math.max(0, list.size() - 1));
        retargetGrid(true);
        gridDirty = true;
    }

    private void openSheet() {
        sheetOpen = true;
        gridIndex = 0;
        scroll.snap(0);
        retargetGrid(true);
        retarget(false);
        sheet.target = 1;
        gridDirty = true;
    }

    private void closeSheet() {
        sheetOpen = false;
        sheet.target = 0;
        retarget(false);
    }

    private void retargetGrid(boolean snap) {
        for (int i = 0; i < gridFocus.length; i++) {
            gridFocus[i].target = sheetOpen && i == gridIndex ? 1 : 0;
            if (snap) gridFocus[i].snap(gridFocus[i].target);
        }
        int rows = Math.max(1, (others.size() + COLUMNS - 1) / COLUMNS);
        int visible = Math.min(rows, VISIBLE_ROWS);
        int r = gridIndex / COLUMNS;
        float target = scroll.target;
        if (r < target) target = r;
        else if (r > target + visible - 1) target = r - visible + 1;
        scroll.target = Math.max(0, Math.min(rows - visible, target));
        if (snap) scroll.snap(scroll.target);
        spoken.focusMoved();
    }

    private void drawSheet(Canvas c) {
        c.drawColor(0xA8000000);
        float shift = scroll.value * GRID_ROW * k;
        c.drawText(Ui.tr("Todos os Apps", "All Apps"), w / 2f, 124 * k - shift, sheetTitle);
        int n = others.size();
        if (gridLabels == null || gridLabels.length != n) {
            gridLabels = new String[n];
            for (int i = 0; i < n; i++) {
                gridLabels[i] = TextUtils.ellipsize(others.get(i).label, gridLabel, (GRID_W - 10) * k, TextUtils.TruncateAt.END).toString();
            }
        }
        float gridWidth = COLUMNS * GRID_W + (COLUMNS - 1) * GRID_GAP;
        float left = (1920 - gridWidth) / 2 * k;
        float gridTop = GRID_TOP * k;
        for (int i = 0; i < n; i++) {
            int r = i / COLUMNS, col = i % COLUMNS;
            float y = gridTop + r * GRID_ROW * k - shift;
            if (y > h || y + GRID_ROW * k < 0) continue;
            float x = left + col * (GRID_W + GRID_GAP) * k;
            gridCell.set(x, y, x + GRID_W * k, y + GRID_H * k);
            float f = gridFocus[i].value;
            drawCard(c, others.get(i).tile, gridCell, GRID_RADIUS * k, f, 0.08f);
            if (sheetOpen && i == gridIndex) focusedCell.set(cell);
            gridLabel.setColor(blend(0x99FFFFFF, 0xFFFFFFFF, Ui.clamp(f)));
            c.drawText(gridLabels[i], gridCell.centerX(), gridCell.bottom + (40 + 6 * f) * k, gridLabel);
        }
    }

    /** 16:9 sheet card. Focused (the shelf's subtle focus): it grows, with a shadow, a soft sheen and a thin border. */
    private void drawCard(Canvas c, Bitmap image, RectF base, float radius, float f, float grow) {
        float s = 1 + grow * f;
        float cx = base.centerX(), cy = base.centerY();
        cell.set(cx - base.width() * s / 2, cy - base.height() * s / 2, cx + base.width() * s / 2, cy + base.height() * s / 2);
        float r = radius * s;
        float fc = Ui.clamp(f);
        if (f > 0.01f) {
            tmp.set(cell);
            tmp.offset(0, 16 * k * f);
            shadow.setColor(Ui.alpha(0xFF000000, 0.55f * fc));
            shadows.draw(c, tmp, r, SHADOW_BLUR * k, shadow);
        }
        if (image != null) roundImage(c, image, cell, r);
        if (f > 0.01f) {
            float bh = base.height();
            if (cardSheen == null || cardSheenH != bh) {
                cardSheen = new LinearGradient(0, -bh / 2, 0, 0, 0x1AFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
                cardSheenH = bh;
            }
            c.save();
            c.translate(cx, cy);
            c.scale(s, s);
            tmp.set(-base.width() / 2, -bh / 2, base.width() / 2, bh / 2);
            sheen.setShader(cardSheen);
            sheen.setAlpha(Math.round(255 * fc));
            c.drawRoundRect(tmp, radius, radius, sheen);
            sheen.setAlpha(255);
            c.restore();
        }
        if (fc < 0.99f) {
            veil.setColor(Ui.alpha(0xFF000000, 0.08f * (1 - fc)));
            c.drawRoundRect(cell, r, r, veil);
        }
        border.setColor(0x14FFFFFF);
        c.drawRoundRect(cell, r, r, border);
        if (f > 0.01f) {
            rim.setShader(null);
            rim.setColor(Ui.alpha(0xFFFFFFFF, 0.4f * fc));
            rim.setStrokeWidth(1.5f * k);
            c.drawRoundRect(cell, r, r, rim);
            rim.setStrokeWidth(2.5f * k);
        }
    }

    // MARK: - Toasts

    void showToast(String text) {
        toasts.add(text);
        announceForAccessibility(text);
        wake();
    }

    /** Advances the toast queue; returns true while a toast fades in or out (animation). */
    private boolean tickToast(long up) {
        if (toast != null && up - toastAt > TOAST_MS) {
            toast = null;
            toastLayer.invalidate();
        }
        if (toast == null && toastPaint != null) {
            String next = toasts.poll();
            if (next != null) {
                toast = layout(next);
                toastAt = up;
            }
        }
        if (toast == null) return false;
        long age = up - toastAt;
        boolean fading = age < 350 || age > TOAST_MS - 450;
        if (fading) toastLayer.invalidate();
        return fading;
    }

    private void drawToast(Canvas c) {
        if (toast == null) return;
        float age = (SystemClock.uptimeMillis() - toastAt) / 1000f;
        float a = Math.min(Ui.clamp(age / 0.3f), Ui.clamp((TOAST_MS / 1000f - age) / 0.4f));
        if (a <= 0) return;
        float padX = 28 * k, padY = 18 * k, icon = 26 * k, iconW = Symbols.width(getContext(), "bell", icon);
        float tw = toast.getWidth() + iconW + 16 * k, th = toast.getHeight();
        float toastTop = 64 * k - (1 - a) * 16 * k;
        tmp.set((w - tw) / 2f - padX, toastTop, (w + tw) / 2f + padX, toastTop + th + 2 * padY);
        int save = c.saveLayerAlpha(tmp.left - 4, tmp.top - 4, tmp.right + 4, tmp.bottom + 4, Math.round(255 * a));
        scene.glass(c, tmp, Math.min(tmp.height() / 2, 32 * k), SMOKE, 0.55f, 0, 0, 0.02f, 1);
        Symbols.draw(getContext(), c, "bell", tmp.left + padX + iconW / 2, tmp.centerY(), icon, 0xEBFFFFFF);
        c.translate(tmp.left + padX + iconW + 16 * k, tmp.top + padY);
        toast.draw(c);
        c.restoreToCount(save);
    }

    private StaticLayout layout(String text) {
        int max = Math.round(720 * k);
        int width = (int) Math.min(max, Math.ceil(Layout.getDesiredWidth(text, toastPaint)));
        return StaticLayout.Builder.obtain(text, 0, text.length(), toastPaint, Math.max(1, width))
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build();
    }

    /** New notices from the main process (mode switches, the check after the TV boots): those from the last 24 h. */
    private void checkNotices() {
        final Context c = getContext().getApplicationContext();
        LOADER.execute(() -> {
            JSONArray list = HomeMode.state(c).optJSONArray("notices");
            if (list == null) return;
            long seen = ui.getLong("seenNotice", 0), newest = seen;
            long cutoff = System.currentTimeMillis() - 24 * 3600_000L;
            final List<String> fresh = new ArrayList<>();
            for (int i = list.length() - 1; i >= 0; i--) {   // the list comes newest first
                JSONObject o = list.optJSONObject(i);
                if (o == null) continue;
                long at = o.optLong("at");
                if (at <= seen || at < cutoff) continue;
                fresh.add(o.optString("text"));
                newest = Math.max(newest, at);
            }
            if (newest > seen) ui.edit().putLong("seenNotice", newest).apply();
            if (!fresh.isEmpty()) handler.post(() -> { for (String t : fresh) showToast(t); });
        });
    }

    // MARK: - Lists (in the background, so returning to the home screen isn't delayed)

    private void reload() {
        final Context c = getContext().getApplicationContext();
        LOADER.execute(() -> {
            final List<HomeApps.Item> s = HomeApps.shelf(c, true);
            final List<HomeApps.Item> st = statusList(c);
            final List<HomeApps.Item> d = drawerList(c);
            final List<HomeApps.Item> o = HomeApps.others(c);
            recs.refreshInstalled();
            handler.post(() -> {
                recs.refreshIfStale();   // a streaming app came or went: a new list
                setShelf(s);
                setStatusItems(st);
                setDrawerItems(d);
                if (!sheetOpen) setOthers(o);
                if (wall != null) wall.setWords(wallWords());
            });
        });
    }

    // MARK: - Keys: only the arrows, OK and Back (system keys pass through to the system)

    boolean onKey(KeyEvent e) {
        wake();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (reordering) return reorderKey(e, down);
        int code = e.getKeyCode();
        if (lightsOpen) return lightsKey(code, down, e);
        if (wall != null && !sheetOpen) return wall.onKey(code, down, e);
        if (down && code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER
                && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
            holdArmed = false;      // another key while OK is held: no move mode
            handler.removeCallbacks(holdStart);
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (down) move(-1, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) move(1, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down) move(0, -1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) move(0, 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                // Opens on release, and only if the press happened here: the release of an OK pressed inside another
                // app opens nothing.
                // Held on a shelf app (~0.5 s): move mode. A timer, since not every remote repeats a held key, or the
                // long-press repeat, whichever comes first; the release after a hold opens nothing.
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        okDown = true;
                        okHeld = false;
                        handler.removeCallbacks(holdStart);
                        holdArmed = canReorder() || canTrailer() || canLightsPanel();
                        if (holdArmed) handler.postDelayed(holdStart, HOLD_MS);
                    } else if (okDown && holdArmed && e.isLongPress()) {
                        onHold();
                    }
                } else {
                    holdArmed = false;
                    handler.removeCallbacks(holdStart);
                    if (okDown && !okHeld && !e.isCanceled() && spoken.keyClick()) activate();
                    okDown = okHeld = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down) {
                    if (e.getRepeatCount() == 0) backDown = true;
                } else {
                    if (backDown && !e.isCanceled()) back();
                    backDown = false;
                }
                return true;
            default:
                return false;
        }
    }

    private void back() {
        if (sheetOpen) {
            closeSheet();
        } else if (zone == Z_DRAWER || zone == WIDGETS) {
            closeDrawer();
            retarget(false);
        } else if (zone != Z_SHELF) {
            zone = Z_SHELF;
            retarget(false);
        } else {
            return;
        }
        click.move();
    }

    private void move(int dx, int dy) {
        if (sheetOpen) {
            moveGrid(dx, dy);
            return;
        }
        if (moveLight(dx, dy)) return;
        switch (zone) {
            case Z_SHELF:
                if (dx != 0) {
                    int next = Math.max(0, Math.min(shelf.size() - 1, shelfIndex + dx));
                    if (next == shelfIndex) return;
                    shelfIndex = next;
                } else if (dy < 0) {
                    if (hero != null && hero.button) {
                        zone = Z_HERO;
                    } else if (!statusItems.isEmpty()) {
                        zone = Z_STATUS;
                        statusIndex = shelf.isEmpty() ? 0 : nearest(statusRects, tileRects[shelfIndex].centerX());
                    } else {
                        return;
                    }
                } else {
                    if (drawerItems.isEmpty()) return;
                    openDrawer();
                }
                break;
            case Z_HERO:
                if (dx != 0) {
                    if (!browse(dx)) return;
                } else if (dy < 0) {
                    if (statusItems.isEmpty()) return;
                    zone = Z_STATUS;
                    statusIndex = 0;
                } else {
                    zone = Z_SHELF;
                }
                break;
            case Z_STATUS:
                if (dx != 0) {
                    int next = Math.max(0, Math.min(statusItems.size() - 1, statusIndex + dx));
                    if (next == statusIndex) return;
                    statusIndex = next;
                } else if (dy > 0) {
                    if (hero != null && hero.button) {
                        zone = Z_HERO;
                    } else {
                        zone = Z_SHELF;
                        if (!shelf.isEmpty()) shelfIndex = nearest(tileRects, statusRects[statusIndex].centerX());
                    }
                } else {
                    return;
                }
                break;
            case WIDGETS: {
                List<Integer> on = widgets();
                int at = on.indexOf(widgetIndex);
                if (dy < 0 || at < 0) {
                    zone = Z_DRAWER;
                } else if (dx != 0 && talkBack() && at + dx >= 0 && at + dx < on.size()) {
                    widgetIndex = on.get(at + dx);
                } else {
                    return;
                }
                break;
            }
            default:
                if (dx != 0) {
                    int next = Math.max(0, Math.min(drawerItems.size() - 1, drawerIndex + dx));
                    if (next == drawerIndex) return;
                    drawerIndex = next;
                } else if (dy < 0) {
                    closeDrawer();
                } else if (photoOn && !talkBack()) {
                    // ↓ from the drawer's buttons: the photo card (OK opens the album full screen).
                    zone = WIDGETS;
                    widgetIndex = 3;
                } else if (talkBack() && !widgets().isEmpty()) {
                    // Only with TalkBack: the widgets are there to be read, and this is how it gets to them.
                    zone = WIDGETS;
                    widgetIndex = widgets().get(0);
                } else {
                    return;
                }
                break;
        }
        retarget(false);
        click.move();
    }

    private static int nearest(RectF[] rects, float x) {
        int best = 0;
        float bestDistance = Float.MAX_VALUE;
        for (int i = 0; i < rects.length; i++) {
            float d = Math.abs(rects[i].centerX() - x);
            if (d < bestDistance) {
                bestDistance = d;
                best = i;
            }
        }
        return best;
    }

    private void moveGrid(int dx, int dy) {
        int n = others.size();
        if (n == 0) return;
        int r = gridIndex / COLUMNS, col = gridIndex % COLUMNS;
        int rows = (n + COLUMNS - 1) / COLUMNS;
        int next = gridIndex;
        if (dx != 0) {
            int candidate = gridIndex + dx;
            if (candidate >= 0 && candidate < n && candidate / COLUMNS == r) next = candidate;
        } else {
            int targetRow = r + dy;
            if (targetRow >= 0 && targetRow < rows) next = Math.min(n - 1, targetRow * COLUMNS + col);
        }
        if (next == gridIndex) return;
        gridIndex = next;
        retargetGrid(false);
        click.move();
        gridDirty = true;
    }

    private void activate() {
        wake();
        if (reordering) {   // TalkBack's click while moving an app: drop it
            dropReorder();
            return;
        }
        if (wall != null && !sheetOpen) {
            wall.activate();
            return;
        }
        HomeApps.Item it;
        RectF r;
        if (!sheetOpen && zone == WIDGETS) {   // a widget is only read; the photo opens the album
            if (widgetIndex == 3 && photoOn) openPhotos();
            return;
        }
        if (sheetOpen) {
            if (others.isEmpty()) return;
            it = others.get(gridIndex);
            r = focusedCell;
        } else if (zone == Z_HERO) {
            Recs.Pick p = currentPick();
            if (p == null || p.pkg == null) return;
            it = HomeApps.app(p.pkg, Recs.serviceName(p));
            r = heroButton;
        } else if (zone == Z_STATUS) {
            if (statusItems.isEmpty()) return;
            it = statusItems.get(statusIndex);
            r = statusRects[statusIndex];
        } else if (zone == Z_DRAWER) {
            if (drawerItems.isEmpty()) return;
            it = drawerItems.get(drawerIndex);
            r = drawerRects[drawerIndex];
        } else if (zone == Z_TOP) {
            if (topIndex < 3) {
                selectTab(topIndex);
                return;
            }
            it = lightButtons.get(topIndex - 3);
            r = topRects[topIndex];
        } else if (zone == Z_CARDS) {
            Recs.Pick p = cardIndex < cards.size() ? cards.get(cardIndex) : null;
            if (p == null || p.pkg == null) return;
            it = HomeApps.app(p.pkg, Recs.serviceName(p));
            r = cardRects[cardIndex];
        } else {
            if (shelf.isEmpty()) return;
            it = shelf.get(shelfIndex);
            r = tileRects[shelfIndex];
        }
        click.open();
        open(it, r);
    }

    /** What OK does on an item; `r` is where it is on screen (the app opens out of it). */
    void open(HomeApps.Item it, RectF r) {
        if (it.kind == HomeApps.PICKS) {
            boolean on = !Prefs.ambiancePicks();
            Prefs.setAmbiancePicks(on);
            layoutCards();
            heroDirty = statusDirty = true;
            invalidateHero();
            return;
        }
        if (it.kind == HomeApps.LIGHTS) {
            Lights.toggle(getContext(), lightsError);
            statusDirty = true;
            status.invalidate();
            return;
        }
        if (it.kind == HomeApps.SLEEP) {
            int minutes = Sleep.cycle(getContext());
            showToast(minutes == 0 ? Ui.tr("Timer desligado.", "Sleep timer off.", "Temporizador apagado.")
                    : Ui.tr("A TV desliga em ", "The TV goes to standby in ", "La TV se apaga en ") + minutes + " min.");
            statusDirty = true;
            if (wall != null) wallMinute();
            return;
        }
        if (Prefs.kidMode() && it.kind == HomeApps.SETTINGS) {
            askKidCode();
            return;
        }
        if (it.kind == HomeApps.ALL_APPS) {
            if (Prefs.kidMode()) return;
            openSheet();
            return;
        }
        if (it.kind == HomeApps.INPUTS) {
            openDrawer();
            for (int i = 0; i < drawerItems.size(); i++) {
                if (drawerItems.get(i).kind == HomeApps.INPUT) {
                    drawerIndex = i;
                    break;
                }
            }
            retarget(false);
            return;
        }
        boolean opened = HomeApps.open(activity, it, this, Math.round(r.left), Math.round(r.top),
                Math.round(r.width()), Math.round(r.height()));
        if (!opened) showToast(Ui.tr("Não deu para abrir ", "Couldn't open ") + it.label + ".");
    }

    // MARK: - The photo wall (WallView)

    /** Its words: the shelf's apps, live TV and inputs, All Apps, then the light, the sleep timer and the settings. */
    private List<HomeApps.Item> wallWords() {
        List<HomeApps.Item> list = new ArrayList<>(shelf);
        if (!Prefs.kidMode()) for (HomeApps.Item it : statusItems) {
            if (it.kind == HomeApps.ALL_APPS) list.add(HomeApps.action(it.kind, it.key, Ui.tr("Tudo", "Everything", "Todo"), it.symbol));
            else if (it.kind != HomeApps.SETTINGS) list.add(it);
        }
        if (Lights.configured()) list.add(HomeApps.action(HomeApps.LIGHTS, "lights", Ui.tr("Luz", "Lights", "Luz"), "lightbulb"));
        list.add(HomeApps.action(HomeApps.SLEEP, "sleep", sleepLabel(), "bedtime"));
        list.add(HomeApps.settings());
        return list;
    }

    /** The clock, and the minutes left on the sleep timer. */
    private void wallMinute() {
        wall.setWords(wallWords());
        wall.minute();
    }

    /** Its focus or its picture changed: frames again, and TalkBack reads it. */
    void wallMoved() {
        wake();
        spoken.focusMoved();
    }

    /** The remote's OK: false if TalkBack already clicked for this press. */
    boolean keyClick() { return spoken.keyClick(); }

    // MARK: - Moving apps on the shelf

    /** OK held: on a shelf app, move mode; on a pick, its trailer. */
    private void onHold() {
        if (canLightsPanel()) {
            handler.removeCallbacks(holdStart);
            holdArmed = false;
            okHeld = true;      // the release toggles nothing
            openLights();
            return;
        }
        if (canReorder()) {
            startReorder();
            return;
        }
        handler.removeCallbacks(holdStart);
        holdArmed = false;
        if (!canTrailer()) return;
        okHeld = true;      // the release opens nothing
        Recs.Pick p = cards.get(cardIndex);
        click.open();
        showToast(Ui.tr("Procurando o trailer…", "Looking for the trailer…", "Buscando el tráiler…"));
        recs.trailer(p, key -> {
            if (key == null) {
                showToast(Ui.tr("Sem trailer para ", "No trailer for ", "Sin tráiler para ") + p.title + ".");
                return;
            }
            Uri video = Uri.parse("https://www.youtube.com/watch?v=" + key);
            Intent yt = new Intent(Intent.ACTION_VIEW, video).setPackage("com.google.android.youtube.tv")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                activity.startActivity(yt);
            } catch (RuntimeException e) {
                try {
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, video).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException e2) {
                    showToast(Ui.tr("O YouTube não está instalado.", "YouTube isn't installed.", "YouTube no está instalado."));
                }
            }
        });
    }

    /** Kid profile: the gear asks for the code; the right one turns the profile off. */
    private void askKidCode() {
        android.widget.EditText field = new android.widget.EditText(activity);
        field.setSingleLine(true);
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        field.setHint(Ui.tr("Código", "Code", "Código"));
        new android.app.AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(Ui.tr("Sair do perfil infantil", "Leave the kid profile", "Salir del perfil infantil"))
                .setView(field)
                .setPositiveButton("OK", (d, w) -> {
                    if (!field.getText().toString().equals(Prefs.kidCode())) {
                        showToast(Ui.tr("Código incorreto.", "Wrong code.", "Código incorrecto."));
                        return;
                    }
                    Prefs.setKidMode(false);
                    makeLightButtons();
                    layoutLight();
                    reload();
                    updateCards();
                    showToast(Ui.tr("Perfil infantil desligado.", "Kid profile off.", "Perfil infantil desactivado."));
                })
                .setNegativeButton(Ui.tr("Cancelar", "Cancel"), null)
                .show();
    }

    private boolean canTrailer() {
        return !sheetOpen && zone == Z_CARDS && cardIndex < cards.size() && Recs.available()
                && cards.get(cardIndex).id != 0;   // a TV programme TMDB doesn't know has no trailer
    }

    /** Fades the background to the wide card's photo (once it's ready). */
    private void backdropForWideCard() {
        if (cards.isEmpty() || !picksOn() || amb) return;
        Backdrop b = recs.backdrop(cards.get(Math.min(cardIndex, cards.size() - 1)));
        if (b != null) showBackdrop(b);
    }

    private boolean canReorder() {
        if (sheetOpen || zone != Z_SHELF || shelfIndex >= shelf.size() || shelf.size() < 2 || Prefs.kidMode()) return false;
        HomeApps.Item it = shelf.get(shelfIndex);
        return it.kind == HomeApps.APP && it.pkg != null;
    }

    private void startReorder() {
        handler.removeCallbacks(holdStart);
        holdArmed = false;
        if (reordering || !canReorder()) return;
        wake();
        reordering = reorderAnim = okHeld = true;
        reorderOrigin = new ArrayList<>(shelf);
        liftIndex = shelfIndex;
        reorderAt = SystemClock.uptimeMillis();
        moveLift.target = 1;
        click.open();
        showToast(Ui.tr("← → para mover · OK para soltar · Voltar para cancelar",
                "← → to move · OK to drop · Back to cancel"));
        retarget(false);    // TalkBack reads "Moving <app>, position i of n"
    }

    /** Keys while moving an app: nothing else on the home screen gets them (system keys still go to the system). */
    private boolean reorderKey(KeyEvent e, boolean down) {
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) shiftReorder(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                // The press that lifted the app is still held: its repeats and release do nothing; a new press drops it.
                if (down && e.getRepeatCount() == 0) {
                    okDown = okHeld = false;
                    dropReorder();
                } else if (!down) {
                    okDown = okHeld = false;
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down) {
                    if (e.getRepeatCount() == 0) backDown = true;
                } else {
                    if (backDown && !e.isCanceled()) {
                        cancelReorder(false);
                        click.move();
                    }
                    backDown = false;
                }
                return true;
            default:
                return false;
        }
    }

    /** Swaps the lifted app with its neighbor; both slide from where they are to their new slots. */
    private void shiftReorder(int dx) {
        int i = shelfIndex, j = i + dx;
        if (j < 0 || j >= shelf.size()) return;
        HomeApps.Item it = shelf.get(i);
        shelf.set(i, shelf.get(j));
        shelf.set(j, it);
        Spring f = tileFocus[i];
        tileFocus[i] = tileFocus[j];
        tileFocus[j] = f;
        Spring s = tileSlide[i];
        tileSlide[i] = tileSlide[j];
        tileSlide[j] = s;
        float d = tileRects[i].left - tileRects[j].left;
        tileSlide[j].value += d;
        tileSlide[i].value -= d;
        if (tileShaders.length == shelf.size()) {
            LinearGradient g = tileShaders[i];
            tileShaders[i] = tileShaders[j];
            tileShaders[j] = g;
        }
        shelfIndex = liftIndex = j;
        reorderAnim = true;
        wake();
        retarget(false);
        click.move();
    }

    /** OK: drops the app where it is and saves the shelf's new order. */
    private void dropReorder() {
        if (!reordering) return;
        reordering = false;
        moveLift.target = 0;
        boolean changed = false;
        for (int i = 0; i < shelf.size() && !changed; i++) changed = shelf.get(i) != reorderOrigin.get(i);
        reorderOrigin = null;
        click.open();
        retarget(false);
        if (!changed) return;
        final List<String> order = new ArrayList<>();
        for (HomeApps.Item it : shelf) order.add(it.pkg);
        final Context c = getContext().getApplicationContext();
        LOADER.execute(() -> {
            // The saved list may hold more than the shelf shows (apps not installed, past the limit): the shown ones
            // take their new order in the same slots, the others stay where they were.
            List<String> all = HomeApps.shelfPackages(c), out = new ArrayList<>(all);
            int next = 0;
            for (int s = 0; s < out.size() && next < order.size(); s++) {
                if (order.contains(out.get(s))) out.set(s, order.get(next++));
            }
            if (next < order.size()) {
                out = new ArrayList<>(order);
                for (String p : all) if (!order.contains(p)) out.add(p);
            }
            final List<String> save = out;
            handler.post(() -> Prefs.saveShelfOrder(save));
        });
    }

    /** Back, or leaving the home screen: the original order comes back (sliding, unless `snap`). */
    private void cancelReorder(boolean snap) {
        if (!reordering && !reorderAnim) return;
        if (reordering) {
            reordering = false;
            moveLift.target = 0;
            int n = shelf.size();
            if (reorderOrigin != null && reorderOrigin.size() == n) {
                HomeApps.Item lifted = shelf.get(shelfIndex);
                Spring[] focus = new Spring[n], slide = new Spring[n];
                LinearGradient[] shaders = tileShaders.length == n ? new LinearGradient[n] : tileShaders;
                for (int a = 0; a < n; a++) {
                    int b = shelf.indexOf(reorderOrigin.get(a));
                    focus[a] = tileFocus[b];
                    slide[a] = tileSlide[b];
                    slide[a].value += tileRects[b].left - tileRects[a].left;
                    if (shaders != tileShaders) shaders[a] = tileShaders[b];
                }
                shelf = reorderOrigin;
                tileFocus = focus;
                tileSlide = slide;
                tileShaders = shaders;
                shelfIndex = liftIndex = shelf.indexOf(lifted);
            }
            reorderOrigin = null;
            retarget(snap);
        }
        if (snap) {
            moveLift.snap(0);
            for (Spring s : tileSlide) s.snap(0);
            wiggle = 0;
            liftIndex = -1;
            reorderAnim = false;
            tilesDirty = true;
        } else {
            wake();
        }
    }

    /** One frame of the move: the slides, the lift and the wiggle. Returns true while any of them moves. */
    private boolean stepReorder(float dt, long up) {
        boolean moving = step(tileSlide, dt) | moveLift.step(dt);
        if (reordering || moveLift.value > 0.001f) {
            wiggle = WIGGLE_DEG * (float) Math.sin((up - reorderAt) * (2 * Math.PI / WIGGLE_MS));
            moving = true;
        } else {
            wiggle = 0;
        }
        reorderAnim = moving;
        return moving;
    }

    // MARK: - TalkBack: every reachable item as a virtual node (Spoken). Id = group * 1000 + index + 1.

    /** The drawer's weather (0), quotes (1), today (2) and photo (3) cards: read by TalkBack, never focused by the remote. */
    private static final int GRID = 9, WIDGETS = 8;

    private static int a11yId(int group, int index) {
        return group * 1000 + index + 1;
    }

    @Override public AccessibilityNodeProvider getAccessibilityNodeProvider() {
        return spoken;
    }

    private void a11yItems(List<Integer> out) {
        if (sheetOpen) {
            for (int i = 0; i < others.size(); i++) out.add(a11yId(GRID, i));
            return;
        }
        if (wall != null) {
            wall.a11yItems(out);
            return;
        }
        for (int i = picksOn() && !amb ? 0 : 3; i < 3 + lightButtons.size(); i++) out.add(a11yId(Z_TOP, i));
        for (int i = 0; i < Math.min(3, cards.size()); i++) out.add(a11yId(Z_CARDS, i));
        for (int i = 0; i < shelf.size(); i++) out.add(a11yId(Z_SHELF, i));
        for (int i = 0; i < drawerItems.size(); i++) out.add(a11yId(Z_DRAWER, i));
        for (int i : widgets()) out.add(a11yId(WIDGETS, i));
    }

    private String a11yText(int id) {
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        switch (group) {
            case GRID:
                if (i >= others.size()) return "";
                return label(others, i) + ", " + (i + 1) + Ui.tr(" de ", " of ") + others.size();
            case Z_TOP:
                if (i >= 3) return label(lightButtons, i - 3);
                return tabs()[i] + Ui.tr(", aba ", ", tab ") + (i + 1) + Ui.tr(" de 3", " of 3");
            case Z_CARDS: return i < cards.size() ? pickText(cards.get(i)) : "";
            case Z_SHELF:
                if (reordering && i == shelfIndex) {
                    return Ui.tr("Movendo ", "Moving ", "Moviendo ") + label(shelf, i)
                            + Ui.tr(", posição ", ", position ", ", posición ") + (i + 1) + Ui.tr(" de ", " of ") + shelf.size();
                }
                return label(shelf, i);
            case Z_DRAWER: return label(drawerItems, i);
            case WIDGETS: return i == 0 ? weatherText() : i == 1 ? quotesText() : i == 2 ? todayText() : Ui.tr("Fotos", "Photos", "Fotos");
            default: return wall == null ? "" : wall.a11yText(id);
        }
    }

    /**
     * Where the item is now. Items off screen (the closed drawer, the sheet's hidden rows, the top while the drawer is
     * open) get a thin strip at that edge, so TalkBack's arrows can still reach them; going there brings them in.
     */
    private boolean a11yBounds(int id, Rect out) {
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        float dy;
        switch (group) {
            case GRID: {
                if (!sheetOpen || i >= others.size()) return false;
                float gridWidth = COLUMNS * GRID_W + (COLUMNS - 1) * GRID_GAP;
                float x = ((1920 - gridWidth) / 2 + (i % COLUMNS) * (GRID_W + GRID_GAP)) * k;
                float y = (GRID_TOP + (i / COLUMNS - scroll.target) * GRID_ROW) * k;
                a11yRect.set(x, y, x + GRID_W * k, y + GRID_H * k);
                dy = 0;
                break;
            }
            case Z_TOP:
                if (i >= 3 + lightButtons.size()) return false;
                a11yRect.set(topRects[i]);
                dy = (i < 3 ? heroLayer : status).getTranslationY();
                break;
            case Z_CARDS:
                if (i >= Math.min(3, cards.size())) return false;
                a11yRect.set(cardRects[i]);
                dy = heroLayer.getTranslationY();
                break;
            case Z_SHELF:
                if (i >= tileRects.length) return false;
                a11yRect.set(tileRects[i]);
                dy = tiles.getTranslationY();
                break;
            case Z_DRAWER:
                if (i >= drawerRects.length) return false;
                a11yRect.set(drawerRects[i]);
                dy = drawerOpen ? 0 : h;
                break;
            case WIDGETS:
                if (!drawerOpen) return false;
                a11yRect.set(i == 0 ? weatherCard : i == 1 ? quotesCard : i == 2 ? todayCard : photoCard);
                dy = 0;
                break;
            default:
                return wall != null && !sheetOpen && wall.a11yBounds(id, out);
        }
        a11yRect.offset(0, dy);
        float edge = 24 * k;
        if (a11yRect.top >= h - edge) a11yRect.set(a11yRect.left, h - edge, a11yRect.right, h);
        else if (a11yRect.bottom <= edge) a11yRect.set(a11yRect.left, 0, a11yRect.right, edge);
        a11yRect.round(out);
        return out.width() > 0 && out.height() > 0;
    }

    private int a11yFocused() {
        if (sheetOpen) return others.isEmpty() ? -1 : a11yId(GRID, gridIndex);
        if (wall != null) return wall.a11yFocused();
        switch (zone) {
            case Z_TOP: return a11yId(Z_TOP, topIndex);
            case Z_CARDS: return cardIndex < cards.size() ? a11yId(Z_CARDS, cardIndex) : -1;
            case Z_SHELF: return shelf.isEmpty() ? -1 : a11yId(Z_SHELF, shelfIndex);
            case Z_DRAWER: return drawerItems.isEmpty() ? -1 : a11yId(Z_DRAWER, drawerIndex);
            case WIDGETS: return a11yId(WIDGETS, widgetIndex);
            default: return -1;
        }
    }

    /** The drawer's widgets that are on (0 weather, 1 quotes), with the drawer open. */
    private List<Integer> widgets() {
        List<Integer> out = new ArrayList<>();
        if (!drawerOpen) return out;
        if (Prefs.weather()) out.add(0);
        if (quotesOn) out.add(1);
        if (todayOn) out.add(2);
        if (photoOn) out.add(3);
        return out;
    }

    /** What TalkBack reads on the Today card: the age, then the quote and its author. */
    private String todayText() {
        StringBuilder sb = new StringBuilder(Ui.tr("Hoje", "Today", "Hoy"));
        int[] age = Daily.age(Prefs.childBirth(), System.currentTimeMillis());
        if (age != null && !Prefs.childName().isEmpty()) sb.append(". ").append(Daily.ageLine(Prefs.childName(), age));
        if (Prefs.daily()) {
            String[] q = Daily.quote(System.currentTimeMillis());
            sb.append(". ").append(q[0]);
            if (!q[1].isEmpty()) sb.append(" ").append(q[1]);
        }
        return sb.toString();
    }

    /** A spoken-feedback service (TalkBack) is on. */
    private boolean talkBack() {
        AccessibilityManager am = (AccessibilityManager) getContext().getSystemService(Context.ACCESSIBILITY_SERVICE);
        return am != null && am.isEnabled()
                && !am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isEmpty();
    }

    /** TalkBack moved to an item: the remote's focus goes there (opening or closing the drawer on the way). */
    private void a11yFocus(int id) {
        wake();
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        if (group == GRID) {
            if (!sheetOpen || i >= others.size()) return;
            gridIndex = i;
            retargetGrid(false);
            gridDirty = true;
            click.move();
            return;
        }
        if (sheetOpen || reordering) return;
        if (wall != null) {
            wall.a11yFocus(id);
            return;
        }
        switch (group) {
            case Z_DRAWER:
                if (i >= drawerItems.size()) return;
                if (!drawerOpen) openDrawer();
                drawerIndex = i;
                break;
            case WIDGETS:
                if (!widgets().contains(i)) return;
                widgetIndex = i;
                break;
            case Z_TOP:
                if (i >= 3 + lightButtons.size() || (i < 3 && !picksOn())) return;
                if (drawerOpen) closeDrawer();
                topIndex = i;
                if (i < 3) selectTab(i);
                break;
            case Z_CARDS:
                if (i >= cards.size()) return;
                if (drawerOpen) closeDrawer();
                cardIndex = i;
                break;
            case Z_SHELF:
                if (i >= shelf.size()) return;
                if (drawerOpen) closeDrawer();
                shelfIndex = i;
                break;
            default:
                return;
        }
        zone = group;
        retarget(false);
        click.move();
    }

    private static String label(List<HomeApps.Item> list, int i) {
        return i >= 0 && i < list.size() && list.get(i).label != null ? list.get(i).label : "";
    }

    /** A recommendation: title, details and the app that plays it. */
    private static String pickText(Recs.Pick p) {
        if (p == null) return "";
        StringBuilder s = new StringBuilder(p.title == null ? "" : p.title);
        if (p.meta != null && !p.meta.isEmpty()) s.append(", ").append(p.meta);
        String app = Recs.serviceName(p);
        if (app != null && !app.isEmpty()) s.append(". App: ").append(app);
        return s.toString();
    }

    /** The weather card as TalkBack reads it: what it shows, in the same words and units. */
    String weatherText() {
        StringBuilder s = new StringBuilder(Prefs.city().isEmpty() ? Ui.tr("Clima", "Weather") : Prefs.city());
        HomeData.Weather wx = data.weather;
        if (Double.isNaN(wx.temp)) return s.append(". ").append(Ui.tr("Sem dados do clima agora.", "No weather data right now.")).toString();
        s.append(". ").append(HomeData.degrees(wx.temp)).append(", ").append(HomeData.condition(wx.code, wx.isDay))
                .append(Ui.tr(". Máxima ", ". High ")).append(HomeData.degrees(wx.max))
                .append(Ui.tr(", mínima ", ", low ")).append(HomeData.degrees(wx.min)).append('.');
        int hours = Math.min(6, wx.hours.size());
        if (hours > 0) s.append(Ui.tr(" Próximas horas: ", " Next hours: "));
        for (int i = 0; i < hours; i++) {
            s.append(HomeData.hour(wx.hours.get(i))).append(' ').append(HomeData.degrees(wx.hourTemp.get(i))).append(i < hours - 1 ? ", " : ".");
        }
        if (wx.sunrise != 0) s.append(Ui.tr(" Nascer do sol ", " Sunrise ")).append(Ui.time(wx.sunrise)).append('.');
        if (wx.sunset != 0) s.append(Ui.tr(" Pôr do sol ", " Sunset ")).append(Ui.time(wx.sunset)).append('.');
        return s.toString();
    }

    /** The quotes card as TalkBack reads it: each coin with its price and 24 h change. */
    private String quotesText() {
        StringBuilder s = new StringBuilder(Ui.tr("Cotações", "Crypto"));
        String stale = HomeData.staleness(data.pricesAt, 5 * 60_000L);
        s.append(", ").append(stale.isEmpty() ? Ui.tr("variação em 24 h", "24h change") : Ui.tr("de ", "", "de ") + stale).append('.');
        for (int i : HomeData.active()) {
            s.append(' ').append(HomeData.coinName(i)).append(' ').append(HomeData.brl(data.prices[i]));
            if (!Double.isNaN(data.changes[i])) s.append(", ").append(HomeData.change(data.changes[i]));
            s.append('.');
        }
        return s.toString();
    }

    // MARK: - Light design: title, tabs, cards and icon-only buttons

    private void layoutLight() {
        if (lTab == null) return;
        // Text tabs; the focus pill extends 26 px past the text (the first tab's text starts at the margin).
        float pad = 26 * k, tabTop = L_TABBAR_TOP * k, tabBottom = (L_TABBAR_TOP + L_TABBAR_H) * k;
        float x = MARGIN * k - pad;
        for (int i = 0; i < 3; i++) {
            float tw = Math.max(lTabOn.measureText(tabs()[i]), lTab.measureText(tabs()[i]));
            topRects[i].set(x, tabTop, x + tw + 2 * pad, tabBottom);
            x = topRects[i].right + 4 * k;
        }
        float b = L_BUTTON * k, right = CONTENT_R * k, cy = L_BUTTON_CY * k;
        for (int i = lightButtons.size() - 1; i >= 0; i--) {
            topRects[3 + i].set(right - b, cy - b / 2, right, cy + b / 2);
            right -= b + L_BUTTON_GAP * k;
        }
        layoutCards();
        heroDirty = statusDirty = true;
    }

    /**
     * Three cards in one row: two tall ones and a wide one. The wide one is the focused card (cardWide): moving the
     * focus widens the new one while the old one narrows, and the row keeps its total width.
     */
    private void layoutCards() {
        if (amb) {
            if (ambPicks()) layoutTonight();
            return;
        }
        float top = L_CARDS_TOP * k, ch = L_CARD_H * k, g = L_CARD_GAP * k, tall = L_TALL_W * k;
        float extra = (CONTENT_R - MARGIN) * k - 3 * tall - 2 * g;   // what the wide card has beyond a tall one
        float sum = 0;
        for (Spring s : cardWide) sum += Math.max(0, s.value);
        float x = MARGIN * k;
        for (int i = 0; i < 3; i++) {
            float w = tall + (sum > 0 ? extra * Math.max(0, cardWide[i].value) / sum : (i == 0 ? extra : 0));
            cardRects[i].set(x, top, x + w, top + ch);
            x += w + g;
        }
        heroDirty = true;
    }

    /** The photo centered in the card's shape at any width (the card's own crop of the wide photo). */
    private void coverImage(Canvas c, Bitmap image, RectF cell, float r) {
        float scale = Math.max(cell.width() / image.getWidth(), cell.height() / image.getHeight());
        if (!Ui.LEGACY) {
            float sw = cell.width() / scale, sh = cell.height() / scale;
            int sx = Math.round((image.getWidth() - sw) / 2), sy = Math.round((image.getHeight() - sh) / 2);
            coverSrc.set(sx, sy, Math.round(sx + sw), Math.round(sy + sh));
            clip.reset();
            clip.addRoundRect(cell, r, r, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            c.drawBitmap(image, coverSrc, cell, bitmapPaint);
            c.restore();
            return;
        }
        BitmapShader shader = imageShaders.get(image);
        if (shader == null) {
            shader = new BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            imageShaders.put(image, shader);
        }
        imageMatrix.setScale(scale, scale);
        imageMatrix.postTranslate(cell.centerX() - image.getWidth() * scale / 2, cell.centerY() - image.getHeight() * scale / 2);
        shader.setLocalMatrix(imageMatrix);
        imageFill.setShader(shader);
        c.drawRoundRect(cell, r, r, imageFill);
        imageFill.setShader(null);
    }

    /** The three cards of the current tab (Explore, Movies, Shows) and the background taken from the first one. */
    private void updateCards() {
        // Ambience: the focused app's service (Canal+ focused: tonight on Canal+); any other app, the mix.
        List<Recs.Pick> list = amb && picksPkg != null ? recs.forApp(picksPkg) : null;
        String service = list == null ? null : Recs.serviceKey(picksPkg);
        // The evening on TV (France), from 5 pm: in place of the mix, and for a channel's app (TF1+, M6+…). Six
        // programmes, three at a time: → past the last card shows the next three.
        List<Recs.Pick> onTv = amb ? recs.tonightOnTv() : null;
        if (onTv != null && (list == null || recs.isChannelApp(picksPkg))) {
            tvAll = onTv;
            int pages = (onTv.size() + 2) / 3;
            tvPage = Math.max(0, Math.min(tvPage, pages - 1));
            list = new ArrayList<>(onTv.subList(tvPage * 3, Math.min(onTv.size(), tvPage * 3 + 3)));
            service = null;
        } else {
            tvAll = null;
            tvPage = 0;
            if (list == null) list = recs.now(TAB_KIND[tab]);
        }
        if (amb) {
            String head = tvAll != null ? Ui.tr("Hoje à noite na TV", "Tonight on TV", "Esta noche en la tele")
                    : service == null ? Ui.tr("Hoje à noite", "Tonight", "Esta noche")
                    : Ui.tr("Hoje à noite no", "Tonight on", "Esta noche en") + " " + Recs.serviceName(service);
            if (tvAll != null && tvAll.size() > 3) head += "   " + (tvPage + 1) + "/" + ((tvAll.size() + 2) / 3);
            ambHead = head.toUpperCase(Ui.locale());
        }
        if (!samePicks(list, cards)) {
            cards = list;
            cardIndex = Math.min(cardIndex, Math.max(0, list.size() - 1));
            if (zone == Z_CARDS && list.isEmpty()) {
                zone = Z_SHELF;
                retarget(false);
            }
        }
        if (amb) for (Recs.Pick p : cards) recs.backdrop(p);
        else for (Recs.Pick p : recs.wanted()) recs.backdrop(p);   // all three tabs preloaded: switching tabs is instant
        boolean none = cards.isEmpty() || !picksOn();
        Backdrop b = none ? null : recs.backdrop(cards.get(Math.min(cardIndex, cards.size() - 1)));
        if (!amb && (none || b != null)) showBackdrop(b);
        if (amb) ambianceMeta(service != null);
        heroDirty = true;
        spoken.focusMoved();    // new picks under the focused card
    }

    private void selectTab(int index) {
        if (index == tab) return;
        tab = index;
        if (zone != Z_CARDS) cardIndex = 0;   // a new tab opens on its first card, wide
        updateCards();
        heroDirty = true;
    }

    /**
     * Background: the first card's photo, heavily blurred and almost white; without it, a light gradient. At night, the
     * same photo almost black (or a dark gradient), drawn on top during the transition.
     */
    private void drawLightSky(Canvas c) {
        long up = SystemClock.uptimeMillis();
        float e = bgFadeAt == 0 ? 1 : fadeEase(bgFadeAt, up);
        boolean fading = bgFadeAt != 0;
        // Drawer open: the background lightens (by day) or darkens (at night), as a filter on the drawing itself.
        android.graphics.ColorFilter v = veil(tone(0.32f, 0.42f) * Ui.clamp(drawer.value), blend(0xFFFFFFFF, 0xFF000000, night));
        if (bgTo == null || (fading && bgFrom == null)) {
            if (lightGradient == null) lightGradient = new LinearGradient(0, 0, 0, h, 0xFFF5F5F7, 0xFFE2E2E7, Shader.TileMode.CLAMP);
            if (nightGradient == null) nightGradient = new LinearGradient(0, 0, 0, h, 0xFF1C1C1E, 0xFF0B0B0D, Shader.TileMode.CLAMP);
            fill.setColorFilter(v);
            fill.setColor(0xFF000000);
            if (night < 0.999f) {
                fill.setShader(lightGradient);
                c.drawRect(screen, fill);
            }
            if (night > 0.001f) {
                fill.setShader(nightGradient);
                fill.setAlpha(Math.round(255 * night));
                c.drawRect(screen, fill);
                fill.setAlpha(255);
            }
            fill.setShader(null);
            fill.setColorFilter(null);
        }
        imagePaint.setColorFilter(v);
        if (fading && bgFrom != null) drawLightImage(c, bgFrom, bgTo == null ? 1 - e : 1);
        if (bgTo != null) drawLightImage(c, bgTo, fading ? e : 1);
        imagePaint.setColorFilter(null);
    }

    private void drawLightImage(Canvas c, Backdrop b, float alpha) {
        if (night < 0.999f || b.nightImage == null) drawImage(c, b.lightImage, alpha);
        if (night > 0.001f) drawImage(c, b.nightImage, alpha * night);
    }

    private void drawLightTop(Canvas c) {
        applyTone();
        if (!picksOn()) {
            drawClock(c);
            if (HomeData.coinCount() > 0) drawQuotes(c);
            return;
        }
        String hello = Ui.tr("Para você", "For You");
        c.drawText(hello, MARGIN * k - Ui.leftBearing(lTitle, hello), L_TITLE_BASE * k, lTitle);
        // Text tabs (the selected one in bold, in the main text color); with focus on the tabs, the selected one gets
        // the white pill with a shadow and grows a little (the tvOS focus).
        float focus = Ui.clamp(topFocus[tab].value);
        for (int i = 0; i < 3; i++) {
            RectF r = topRects[i];
            if (i == tab && focus > 0.01f) {
                float s = 1 + 0.05f * focus;
                cell.set(r.centerX() - r.width() * s / 2, r.centerY() - r.height() * s / 2,
                        r.centerX() + r.width() * s / 2, r.centerY() + r.height() * s / 2);
                float rr = cell.height() / 2;
                if (focus > 0.01f) {
                    tmp.set(cell);
                    tmp.offset(0, 8 * k * focus);
                    shadow.setColor(Ui.alpha(0xFF000000, tone(0.22f, 0.4f) * focus));
                    shadows.draw(c, tmp, rr, SHADOW_BLUR * k, shadow);
                }
                fill.setShader(null);
                fill.setColor(Ui.alpha(0xFFFFFFFF, focus));
                c.drawRoundRect(cell, rr, rr, fill);
            }
            Paint p = i == tab ? lTabOn : lTab;
            if (i == tab) lTabOn.setColor(blend(tone(L_INK, WHITE), L_INK, focus));   // always dark on the white pill
            c.drawText(tabs()[i], r.centerX() - p.measureText(tabs()[i]) / 2, r.centerY() + Ui.halfCap(p), p);
        }
        int top = -1;
        for (int i = 0; i < 3; i++) if (cardFocus[i].value > 0.02f && (top < 0 || cardFocus[i].value > cardFocus[top].value)) top = i;
        for (int i = 0; i < 3; i++) if (i != top) drawLightCard(c, i);
        if (top >= 0) drawLightCard(c, top);
        if (HomeData.coinCount() > 0) drawQuotes(c);
    }

    private boolean picksOn() {
        return Recs.available() && !Prefs.kidMode() && wall == null;   // the kid profile shows only its apps
    }

    private void drawClock(Canvas c) {
        float x = MARGIN * k;
        c.drawText(dateText, x - Ui.leftBearing(lDate, dateText), L_DATE_BASE * k, lDate);
        c.drawText(clockText, x - Ui.leftBearing(lClock, clockText), L_CLOCK_BASE * k, lClock);
        HomeData.Weather wx = data.weather;
        if (!Prefs.weather() || Double.isNaN(wx.temp)) return;
        if (data.weatherAt != weatherLineAt || Prefs.version != weatherLinePrefs || !Ui.language.equals(weatherLineLanguage)) {
            weatherLineAt = data.weatherAt;
            weatherLinePrefs = Prefs.version;
            weatherLineLanguage = Ui.language;
            weatherLine = HomeData.degrees(wx.temp) + "  " + HomeData.condition(wx.code, wx.isDay) + "   "
                    + (Ui.ru ? "Макс. " + HomeData.degrees(wx.max) + "  Мин. " + HomeData.degrees(wx.min)
                    : Ui.fr ? "Max. " + HomeData.degrees(wx.max) + "  Min. " + HomeData.degrees(wx.min)
                    : Ui.en ? "H:" + HomeData.degrees(wx.max) + "  L:" + HomeData.degrees(wx.min)
                    : Ui.de ? "H:" + HomeData.degrees(wx.max) + "  T:" + HomeData.degrees(wx.min)
                    : "Máx. " + HomeData.degrees(wx.max) + "  Mín. " + HomeData.degrees(wx.min));
        }
        float size = 40 * k, base = L_WEATHER_BASE * k;
        String symbol = Symbols.weather(wx.code, wx.isDay);
        float sw = Symbols.width(getContext(), symbol, size);
        Symbols.draw(getContext(), c, symbol, x + sw / 2, base - Ui.halfCap(lWeather), size, lWeather.getColor());
        c.drawText(weatherLine, x + sw + 16 * k, base, lWeather);
    }

    /**
     * Recommendation card: the title's photo (already at the focused card size, so it stays sharp), rounded corners and
     * a soft shadow; when focused, it grows 5%, rises and lights up its border. Below it, the title (and on the large
     * card, genre · runtime · service).
     */
    private void drawLightCard(Canvas c, int i) {
        RectF base = cardRects[i];
        Recs.Pick p = i < cards.size() ? cards.get(i) : null;
        float v = cardFocus[i].value, f = Ui.clamp(v), s = 1 + 0.05f * v;
        float bw = base.width(), bh = base.height(), r0 = 18 * k;
        float cx = base.centerX(), cy = base.centerY() - 6 * k * v;
        cell.set(cx - bw * s / 2, cy - bh * s / 2, cx + bw * s / 2, cy + bh * s / 2);
        float r = r0 * s;
        c.save();
        c.translate(cx, cy);
        c.scale(s, s);
        tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
        tmp.offset(0, (10 + 14 * f) * k);
        shadowDeep.setColor(Ui.alpha(0xFF000000, tone(0.14f, 0.32f) + tone(0.2f, 0.28f) * f));
        shadows.draw(c, tmp, r0, DEEP_BLUR * k, shadowDeep);
        c.restore();
        Backdrop b = p == null ? null : recs.backdrop(p);
        // The wide version, cropped to the card's current shape: one photo for every width the card goes through.
        Bitmap img = b == null ? null : b.wide != null ? b.wide : b.tall;
        if (img != null) {
            coverImage(c, img, cell, r);
        } else {
            fill.setShader(null);
            fill.setColor(tone(0xFFDADADF, 0xFF2C2C2E));
            c.drawRoundRect(cell, r, r, fill);
        }
        if (f > 0.01f) {
            // Made once for a 1 × 1 card and scaled to this one: the width changes while the cards widen.
            if (unitSheen == null) {
                unitSheen = new LinearGradient(-0.5f, -0.5f, 0, 0.5f, 0x38FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
                unitRim = new LinearGradient(0, -0.5f, 0, 0.5f, 0xE6FFFFFF, 0x59FFFFFF, Shader.TileMode.CLAMP);
            }
            shaderMatrix.setScale(bw, bh);
            unitSheen.setLocalMatrix(shaderMatrix);
            unitRim.setLocalMatrix(shaderMatrix);
            int alpha = Math.round(255 * f);
            c.save();
            c.translate(cx, cy);
            c.scale(s, s);
            tmp.set(-bw / 2, -bh / 2, bw / 2, bh / 2);
            sheen.setShader(unitSheen);
            sheen.setAlpha(alpha);
            c.drawRoundRect(tmp, r0, r0, sheen);
            sheen.setAlpha(255);
            rim.setShader(unitRim);
            rim.setAlpha(alpha);
            rim.setStrokeWidth(2.5f * k / s);
            c.drawRoundRect(tmp, r0, r0, rim);
            rim.setStrokeWidth(2.5f * k);
            rim.setAlpha(255);
            c.restore();
        }
        if (p != null && img != null) drawBadges(c, p, cell, s);
        if (p == null) return;
        fitPaint.set(lCardTitle);
        c.drawText(TextUtils.ellipsize(p.title, fitPaint, bw, TextUtils.TruncateAt.END).toString(), base.left, base.bottom + 46 * k, lCardTitle);
        // Genre · runtime · service under the wide card, fading in as it widens.
        float wide = Ui.clamp(cardWide[i].value * 2 - 1);
        if (wide > 0.01f && p.meta != null && !p.meta.isEmpty()) {
            fitPaint.set(lCardMeta);
            fitPaint.setAlpha(Math.round(lCardMeta.getAlpha() * wide));
            c.drawText(TextUtils.ellipsize(p.meta, fitPaint, bw, TextUtils.TruncateAt.END).toString(), base.left, base.bottom + 80 * k, fitPaint);
        }
    }

    /** On the photo: "NEW" (or "NEW SEASON") at the top left, the rating at the bottom right, on dark glass pills. */
    private void drawBadges(Canvas c, Recs.Pick p, RectF cell, float s) {
        float pad = 14 * k * s, h = 42 * k * s, r = h / 2;
        badge.setTextSize(24 * k * s);
        if (p.fresh > 0) {
            String text = p.fresh == 2 ? Ui.tr("NOVA TEMPORADA", "NEW SEASON", "NUEVA TEMPORADA") : Ui.tr("NOVO", "NEW", "NUEVO");
            float w = badge.measureText(text) + 28 * k * s;
            tmp.set(cell.left + pad, cell.top + pad, cell.left + pad + w, cell.top + pad + h);
            fill.setShader(null);
            fill.setColor(0xE6FF453A);
            c.drawRoundRect(tmp, r, r, fill);
            badge.setColor(0xFFFFFFFF);
            c.drawText(text, tmp.centerX() - badge.measureText(text) / 2, tmp.centerY() + Ui.halfCap(badge), badge);
        }
        if (p.rating >= 1) {
            String text = "★ " + String.format(Ui.locale(), "%.1f", p.rating);
            float w = badge.measureText(text) + 26 * k * s;
            tmp.set(cell.right - pad - w, cell.bottom - pad - h, cell.right - pad, cell.bottom - pad);
            fill.setShader(null);
            fill.setColor(0x99000000);
            c.drawRoundRect(tmp, r, r, fill);
            badge.setColor(0xFFFFFFFF);
            c.drawText(text, tmp.centerX() - badge.measureText(text) / 2, tmp.centerY() + Ui.halfCap(badge), badge);
        }
    }

    private Paint badge;

    /**
     * Live TV, HDMI Inputs and Settings: icon-only glass circles (light by day, smoked at night); the focused one turns
     * white with a dark icon (the tvOS focus) and its name appears below it.
     */
    private void drawLightButtons(Canvas c) {
        applyTone();
        if (picksOn() && !amb) drawHeaderClock(c);
        for (int i = 0; i < lightButtons.size(); i++) {
            RectF r = topRects[3 + i];
            boolean sleeping = (lightButtons.get(i).kind == HomeApps.SLEEP && Sleep.at(getContext()) != 0)
                    || (lightButtons.get(i).kind == HomeApps.PICKS && Prefs.ambiancePicks())   // on: orange, like a timer
                    || (lightButtons.get(i).kind == HomeApps.LIGHTS && Lights.on(getContext()));
            float f = Ui.clamp(topFocus[3 + i].value), s = 1 + 0.1f * f, rad = r.width() / 2 * s;
            cell.set(r.centerX() - rad, r.centerY() - rad, r.centerX() + rad, r.centerY() + rad);
            tmp.set(cell);
            tmp.offset(0, (6 + 8 * f) * k);
            shadow.setColor(Ui.alpha(0xFF000000, tone(0.1f, 0.3f) + tone(0.14f, 0.2f) * f));
            shadows.draw(c, tmp, rad, SHADOW_BLUR * k, shadow);
            scene.liquid(c, cell, rad, tone(0xFFFFFFFF, SMOKE), tone(0.55f, 0.5f), tone(0.02f, 0.01f), 12 * k, 8 * k,
                    tone(0.6f, 0.45f), 1 - f);
            if (f > 0.01f) {
                fill.setShader(null);
                fill.setColor(Ui.alpha(0xFFFFFFFF, f));
                c.drawCircle(cell.centerX(), cell.centerY(), rad, fill);
            }
            // A running timer shows as an orange moon.
            Symbols.draw(getContext(), c, lightButtons.get(i).symbol, cell.centerX(), cell.centerY(), 27 * k * s,
                    sleeping ? 0xFFFF9F0A : blend(tone(L_INK, 0xEBFFFFFF), L_INK, f));
            if (f > 0.01f) {
                String label = lightButtons.get(i).kind == HomeApps.SLEEP ? sleepLabel() : lightButtons.get(i).label;
                float half = lTip.measureText(label) / 2;
                float x = Math.min(r.centerX(), CONTENT_R * k - half);
                lTip.setAlpha(Math.round(255 * f));
                c.drawText(label, x, r.bottom + (40 + 4 * f) * k, lTip);
            }
        }
    }

    /**
     * With the picks: the time, the date and the weather (symbol and temperature), centered in the room between the
     * tabs and the corner buttons, at the height of the title and tabs.
     */
    private void drawHeaderClock(Canvas c) {
        float from = topRects[2].right, to = topRects[3].left;
        if (to - from < 360 * k) return;
        hClock.setColor(tone(L_INK, WHITE));
        hDate.setColor(tone(L_DIM, 0xFF98989D));
        hTemp.setColor(tone(L_INK, WHITE));
        HomeData.Weather wx = data.weather;
        boolean weather = Prefs.weather() && !Double.isNaN(wx.temp);
        String temp = weather ? HomeData.degrees(wx.temp) : "";
        String symbol = weather ? Symbols.weather(wx.code, wx.isDay) : null;
        float symbolSize = 34 * k, sw = weather ? Symbols.width(getContext(), symbol, symbolSize) : 0;
        float clockW = hClock.measureText(clockText), lead = Ui.leftBearing(hClock, clockText);
        float rightW = Math.max(hDate.measureText(dateText), weather ? sw + 10 * k + hTemp.measureText(temp) : 0);
        float gap = 28 * k, total = clockW - lead + 2 * gap + rightW;
        float x = (from + to) / 2 - total / 2;
        float mid = ((L_TITLE_BASE - 52) + (L_TABBAR_TOP + L_TABBAR_H)) / 2f * k;   // between the title's top and the tabs' bottom
        c.drawText(clockText, x - lead, mid + Ui.halfCap(hClock), hClock);
        float dx = x + clockW - lead + gap;
        fill.setShader(null);
        fill.setColor(tone(0x26000000, 0x33FFFFFF));
        c.drawRect(dx, mid - 30 * k, dx + 2 * k, mid + 30 * k, fill);
        float tx = dx + gap;
        if (!weather) {
            c.drawText(dateText, tx, mid + Ui.halfCap(hDate), hDate);
            return;
        }
        c.drawText(dateText, tx, mid - 8 * k, hDate);
        float base = mid + 8 * k + Ui.cap(hTemp);
        Symbols.draw(getContext(), c, symbol, tx + sw / 2, base - Ui.halfCap(hTemp), symbolSize, hTemp.getColor());
        c.drawText(temp, tx + sw + 10 * k, base, hTemp);
    }

    private boolean moveLight(int dx, int dy) {
        if (amb) return moveAmbiance(dx, dy);
        switch (zone) {
            case Z_SHELF:
                if (dy >= 0 || shelf.isEmpty()) return false;
                if (cards.isEmpty() || !picksOn()) {
                    zone = Z_TOP;
                    topIndex = picksOn() ? tab : 3;
                } else {
                    zone = Z_CARDS;
                    cardIndex = nearest(cardRects, cards.size(), tileRects[shelfIndex].centerX());
                }
                break;
            case Z_CARDS:
                if (dx != 0) {
                    int next = Math.max(0, Math.min(cards.size() - 1, cardIndex + dx));
                    if (next == cardIndex) return true;
                    cardIndex = next;
                } else if (dy < 0) {
                    zone = Z_TOP;
                    topIndex = tab;     // as on Apple TV: moving up to the tabs focuses the selected tab
                } else {
                    zone = Z_SHELF;
                    if (!shelf.isEmpty()) shelfIndex = nearest(tileRects, tileRects.length, cardRects[cardIndex].centerX());
                }
                break;
            case Z_TOP:
                if (dx != 0) {
                    int next = Math.max(picksOn() ? 0 : 3, Math.min(2 + lightButtons.size(), topIndex + dx));
                    if (next == topIndex) return true;
                    topIndex = next;
                    if (topIndex < 3) selectTab(topIndex);   // like Apple TV tabs: focusing a tab selects it
                } else if (dy > 0) {
                    if (cards.isEmpty() || !picksOn()) {
                        zone = Z_SHELF;
                    } else {
                        zone = Z_CARDS;
                        cardIndex = nearest(cardRects, cards.size(), topRects[topIndex].centerX());
                    }
                } else {
                    return true;
                }
                break;
            default:
                return false;
        }
        retarget(false);
        click.move();
        return true;
    }

    private static int nearest(RectF[] rects, int count, float x) {
        int best = 0;
        float bestDistance = Float.MAX_VALUE;
        for (int i = 0; i < Math.min(count, rects.length); i++) {
            float d = Math.abs(rects[i].centerX() - x);
            if (d < bestDistance) {
                bestDistance = d;
                best = i;
            }
        }
        return best;
    }

    // MARK: - Helpers

    private static float smoothstep(float e0, float e1, float x) {
        float t = Ui.clamp((x - e0) / (e1 - e0));
        return t * t * (3 - 2 * t);
    }

    private static int blend(int a, int b, float f) {
        int aa = a >>> 24, ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int ba = b >>> 24, br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return (Math.round(aa + (ba - aa) * f) << 24) | (Math.round(ar + (br - ar) * f) << 16)
                | (Math.round(ag + (bg - ag) * f) << 8) | Math.round(ab + (bb - ab) * f);
    }

    // MARK: - Ambiance design (after couch-tv's scenes, MIT): a scene full screen with a big glass clock that sits
    // behind the scenery, the date and weather on one line above it, today's line, and the apps in a glass dock

    /**
     * The backgrounds, one per time of day (assets/scenes, Unsplash photos chosen by the owner): the photo and a
     * blurred copy for the clock's glass. Per photo, in the 1920 × 1080 space: the date's top, the clock's top and
     * size, its left edge (-1 = centered), dark ink, the glass fill (0 = as is, 1 = brighter, 2 = darker, 3 = light
     * frosted) and whether a cut-out goes over the clock (none of these photos has one).
     */
    /** One mountain in four lights (the same frame, aligned to the pixel): only the light changes through the day. */
    private static final String[] SCENES = {"night", "dawn", "day", "sunset"};
    private static final float[][] SCENE_AT = {
        // date top, clock top, size, left, dark ink, fill, has a cut-out: the same place on all four, over the summit
        // A big clock, low enough for the summit to cross its last digits (behind it, as on iOS): one cut-out outline
        // for all four (they're aligned), each with its own light.
        {190, 240, 440, -1, 0, 3, 1},    // night: light frosted glass on the dark sky
        {190, 240, 440, -1, 0, 0, 1},
        {190, 240, 440, -1, 0, 0, 1},
        {190, 240, 440, -1, 0, 0, 1},
    };
    private static final int[] SCENE_RIM = {0x8CFFFFFF, 0x8CFFFFFF, 0x8CFFFFFF, 0x8CFFFFFF};
    private static final int[] SCENE_SHADE_TOP = {0x40000000, 0x40000000, 0x40000000, 0x40000000};

    // Tonight's picks over the shelf, when shown (1920 × 1080): card size and gap.
    private static final float A_CARD_W = 400, A_CARD_H = 225, A_CARD_GAP = 40;
    private static final long AMB_EVERY = 5 * 60_000L, AMB_FADE = 1500, SCENE_FADE = 8000, AMB_RETRY = 60_000L;
    private static final String FALLBACK = "#stand-in";

    private boolean amb;
    private String ambSource = "", ambShownFor = "";
    private Bitmap ambNow, ambOld, ambFrost, ambFrostOld, ambFg, ambFgOld;
    private BitmapShader ambFrostShader, ambFrostOldShader;
    private int ambScene = -1;                      // index in SCENES, or -1 for a photo
    private boolean ambTopLight, ambBottomLight;    // the shown photo where the clock and the dock sit
    private boolean ambLate;                        // after 9 pm: the scene dims a little
    private long ambFadeAt, ambNextAt;
    private float ambFadeLen = AMB_FADE;
    /** "Tonight" shown: the date and the clock rise to make room for the cards (0 resting, 1 risen). */
    private final Spring ambLift = new Spring(0.5f, 1f, 0);
    private static final float AMB_LIFT = 110;
    private float ambShiftY;                        // the clock's glass follows it while it's risen            // shorter for the first photo: nothing to cross-fade from
    // The last scene, decoded: the home screen built again (the activity recreated) shows it at once.
    private static Bitmap sceneCachePhoto, sceneCacheGlass, sceneCacheFg;
    private static String sceneCacheKey = "";
    private boolean ambLoading;
    private String ambKey = "", ambCredit = "";
    private final java.util.Random ambRandom = new java.util.Random();
    private Paint aDate, aWx, aClock, aClockRim, aClockShade, aClockSheen, aToday, aLabel, aCredit;
    private TextPaint aQuote;
    private final Paint ambRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ambGlass = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint ambFgPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.Rect ambSrc = new android.graphics.Rect();
    private final RectF ambDst = new RectF();
    /** Each banner's background color (its left edge), so the whole banner fits in a square on that color. */
    private final java.util.WeakHashMap<Bitmap, Integer> bannerColors = new java.util.WeakHashMap<>();
    private final Matrix ambMatrix = new Matrix();
    private Shader ambShade, ambFallback, ambSheen;
    private String ambSheenKey = "", ambQuote = "", ambQuoteKey = "", ambWeather = "", ambWeatherKey = "";
    private android.graphics.ColorFilter clockLight, clockBright, clockDark;

    /** The theme changed in Home Settings (Ambiance on or off, or its photo source): lay everything out again. */
    private void checkStyle() {
        boolean want = Prefs.ambiance();
        String source = want ? Prefs.ambianceSource() : "";
        if (want == amb && source.equals(ambSource)) return;
        boolean was = amb;
        amb = want;
        ambSource = source;
        if (amb) {
            if (!was) {
                if (tab != 0) selectTab(0);
                showBackdrop(null);
            }
            ambKey = "";
            nextAmbiancePhoto();
        } else {
            dropAmbiance();
            ambScene = -1;
            ambTopLight = ambBottomLight = false;
        }
        if (zone == Z_CARDS || (zone == Z_TOP && topIndex < 3)) zone = Z_SHELF;
        makeLightButtons();
        layoutShelf();
        layoutLight();
        updateCards();
        checkNight(false);
        retarget(true);
        tilesDirty = heroDirty = statusDirty = true;
        platter.invalidate();
        invalidateAll();
    }

    private float grow() {
        return FOCUS_GROW;
    }

    private void makeAmbiancePaints() {
        aDate = Ui.text(Ui.medium, 34 * k, 0xFFFFFFFF);
        aWx = Ui.text(Ui.regular, 34 * k, 0xC7FFFFFF);
        aClock = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        aClock.setTypeface(Ui.clock);
        aClock.setLetterSpacing(-0.02f);
        aClockRim = new Paint(aClock);
        aClockRim.setStyle(Paint.Style.STROKE);
        aClockRim.setStrokeWidth(1.5f * k);
        aClockShade = new Paint(aClock);
        aClockShade.setMaskFilter(new BlurMaskFilter(28 * k, BlurMaskFilter.Blur.NORMAL));
        aClockSheen = new Paint(aClock);
        aToday = Ui.text(Ui.semibold, 26 * k, 0xFFFFFFFF);
        aToday.setTextAlign(Paint.Align.CENTER);
        aQuote = new TextPaint(Ui.text(Ui.regular, 23 * k, 0xE6FFFFFF));
        aQuote.setTextSkewX(-0.18f);    // italics, from the regular face
        aQuote.setTextAlign(Paint.Align.CENTER);
        aLabel = Ui.text(Ui.medium, 25 * k, 0xFFFFFFFF);
        aLabel.setTextAlign(Paint.Align.CENTER);
        aCredit = Ui.text(Ui.medium, 22 * k, 0xB3FFFFFF);
        aCredit.setTextAlign(Paint.Align.RIGHT);
        for (Paint p : new Paint[] {aToday, aQuote, aLabel, aCredit}) p.setShadowLayer(14 * k, 0, 2 * k, 0x8C000000);
        clockLight = new android.graphics.LightingColorFilter(0xB4B4B4, 0x4E4E4E);
        clockBright = new android.graphics.LightingColorFilter(0xFFFFFF, 0x1A1A1A);
        clockDark = new android.graphics.LightingColorFilter(0x757575, 0x000000);
        ambRing.setStyle(Paint.Style.STROKE);
        ambShade = ambFallback = ambSheen = null;
        ambSheenKey = ambQuoteKey = ambWeatherKey = "";
        ambInk();
    }

    /** The date's ink: white with a soft shadow, or dark on a light sky (the Fog scene, a light photo). */
    private void ambInk() {
        if (aDate == null) return;
        boolean dark = ambScene >= 0 ? SCENE_AT[ambScene][4] == 1 : ambTopLight;
        int shade = dark ? 0x00000000 : 0x40000000;
        aDate.setColor(dark ? 0xFF16201D : 0xFFFFFFFF);
        aWx.setColor(dark ? 0xB816201D : 0xC7FFFFFF);
        aDate.setShadowLayer(18 * k, 0, 2 * k, shade);
        aWx.setShadowLayer(18 * k, 0, 2 * k, shade);
        aCredit.setColor(0xB3FFFFFF);
        ambWeatherKey = "";
    }

    // Which background

    /** What to show now: the photo for the time of day, Unsplash's mountains, or the album. */
    private String ambWanted() {
        if (ambSource.equals("album")) return "album";
        if (ambSource.equals("landscape")) return "landscape";
        return "scene:" + SCENES[sceneFor()];
    }

    /**
     * The light for the sun where the TV is (today's sunrise and sunset, from the weather): dawn from 45 min before
     * sunrise to 1 h 30 after, day, sunset from 1 h before sunset to 40 min after, then night. Without weather yet,
     * 7 am and 6 pm.
     */
    private int sceneFor() {
        long t = Shaders.timeOfDay(System.currentTimeMillis(), 0), min = 60_000L;
        HomeData.Weather wx = data.weather;
        long rise = Shaders.timeOfDay(wx.sunrise, 7 * 60 * min), set = Shaders.timeOfDay(wx.sunset, 18 * 60 * min);
        if (t < rise - 45 * min || t >= set + 40 * min) return 0;
        if (t < rise + 90 * min) return 1;
        return t >= set - 60 * min ? 3 : 2;
    }

    /** Time for another background: the scene (or the source) changed, or a photo has been shown for a while. */
    private boolean ambianceDue(long up) {
        boolean late = isLate();
        if (late != ambLate) {
            ambLate = late;
            heroDirty = true;
            sky.invalidate();
        }
        if (ambLoading) return false;
        if (ambNow == null || up >= ambNextAt) return true;
        return !ambShownFor.startsWith(ambWanted());
    }

    private static boolean isLate() {
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        return h >= 21 || h < 6;
    }

    /**
     * The next background, loaded in the background: a scene (photo, cut-out, glass copy) from the app, or a photo
     * from the iCloud album (portraits shown whole) or Unsplash's mountains (credited, as Unsplash asks), with its
     * frosted copy and how light it is where the clock and the dock sit.
     */
    private void nextAmbiancePhoto() {
        if (!amb || ambLoading || w == 0) return;
        final String wanted = ambWanted();
        long up = SystemClock.uptimeMillis();
        if (wanted.startsWith("scene:")) {
            final int scene = sceneFor();
            if (ambScene == scene && ambNow != null) {
                ambShownFor = wanted;
                ambNextAt = up + AMB_EVERY;
                return;
            }
            loadScene(scene, wanted);
            return;
        }
        java.io.File file = null;
        String key = "", credit = "", shownFor = wanted;
        boolean fit = false;
        if (ambSource.equals("album")) {
            List<String> guids = Album.configured() ? album.ready() : new ArrayList<String>();
            if (!guids.isEmpty()) {
                key = guids.get(ambRandom.nextInt(guids.size()));
                if (key.equals(ambKey) && guids.size() > 1) key = guids.get((guids.indexOf(key) + 1) % guids.size());
                file = album.file(key);
                fit = true;
            }
        } else {
            Nature nature = Nature.get(getContext());
            List<Recs.Pick> list = nature.mood("mountain landscape");
            boolean standIn = list.isEmpty();
            if (standIn) {
                list = nature.showcase();
                shownFor = wanted + FALLBACK;
            }
            if (!list.isEmpty()) {
                Recs.Pick p = list.get(ambRandom.nextInt(list.size()));
                if (p.backdrop.equals(ambKey) && list.size() > 1) p = list.get((list.indexOf(p) + 1) % list.size());
                file = standIn ? nature.readyImage(p) : nature.moodImage(p);
                key = p.backdrop;
                credit = (p.title == null || p.title.isEmpty() ? "" : p.title + "  ·  ") + p.meta
                        + (p.meta.equals("Unsplash") ? "" : " / Unsplash");
            }
        }
        if (file == null) {
            ambNextAt = up + AMB_RETRY;
            return;
        }
        if (key.equals(ambKey) && ambNow != null) {
            ambShownFor = shownFor;
            ambNextAt = up + AMB_EVERY;
            return;
        }
        ambLoading = true;
        final java.io.File f = file;
        final String k2 = key, credit2 = credit, for2 = shownFor;
        final boolean fit2 = fit;
        final int width = w, height = h;
        LOADER.execute(() -> {
            Bitmap photo = null, frost = null;
            float top = 0, bottom = 0;
            try {
                Bitmap[] r = Backdrop.photo(f, width, height, null, fit2);
                photo = r[0];
                frost = r.length > 1 ? r[1] : null;
                if (frost != null) {
                    top = luminance(frost, 0.08f, 0.5f);
                    bottom = luminance(frost, 0.78f, 0.98f);
                }
            } catch (Exception | OutOfMemoryError ignored) {
            }
            final Bitmap p2 = photo, f2 = frost;
            final float top2 = top, bottom2 = bottom;
            handler.post(() -> showAmbiance(p2, f2, null, -1, k2, credit2, for2, top2 > 0.62f, bottom2 > 0.6f));
        });
    }

    private void loadScene(final int scene, final String wanted) {
        ambLoading = true;
        final android.content.res.AssetManager assets = getContext().getAssets();
        final int width = w, height = h;
        final String name = "scenes/" + SCENES[scene];
        final boolean cutOut = SCENE_AT[scene][6] == 1;
        final String cacheKey = name + "@" + width + "x" + height;
        if (cacheKey.equals(sceneCacheKey) && sceneCachePhoto != null) {
            showAmbiance(sceneCachePhoto, sceneCacheGlass, sceneCacheFg, scene, "scene:" + scene, "", wanted, false, false);
            return;
        }
        LOADER.execute(() -> {
            Bitmap photo = null, glass = null, fg = null;
            try {
                photo = sized(asset(assets, name + ".jpg", 1), width, height);
                glass = asset(assets, name + "-glass.jpg", 1);     // already a half-size blur
                if (cutOut) fg = sized(asset(assets, name + "-fg.webp", 1), width, height);
            } catch (Exception | OutOfMemoryError e) {
                AppLog.w("scene " + name + ": " + e);
            }
            final Bitmap p2 = photo, g2 = glass, f2 = fg;
            handler.post(() -> {
                if (p2 != null && (f2 != null || !cutOut) && amb) {
                    sceneCachePhoto = p2;
                    sceneCacheGlass = g2;
                    sceneCacheFg = f2;
                    sceneCacheKey = cacheKey;
                }
                showAmbiance(p2, g2, f2, scene, "scene:" + scene, "", wanted, false, false);
            });
        });
    }

    private static Bitmap asset(android.content.res.AssetManager assets, String path, int sample) throws java.io.IOException {
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inSampleSize = sample;
        try (java.io.InputStream in = assets.open(path)) {
            Bitmap b = android.graphics.BitmapFactory.decodeStream(in, null, o);
            if (b == null) throw new java.io.IOException("can't decode " + path);
            return b;
        }
    }

    /** The scenes are 1920 × 1080: scaled when the screen draws at another size. */
    private static Bitmap sized(Bitmap b, int width, int height) {
        if (b == null || (b.getWidth() == width && b.getHeight() == height)) return b;
        Bitmap s = Bitmap.createScaledBitmap(b, width, height, true);
        if (s != b) b.recycle();
        return s;
    }

    private void showAmbiance(Bitmap photo, Bitmap frost, Bitmap fg, int scene, String key, String credit, String shownFor,
                              boolean topLight, boolean bottomLight) {
        ambLoading = false;
        ambNextAt = SystemClock.uptimeMillis() + (photo == null ? AMB_RETRY : AMB_EVERY);
        if (photo == null || !amb) return;
        ambOld = ambNow;
        ambFgOld = ambFg;
        ambFrostOld = ambFrost;
        ambFrostOldShader = ambFrostShader;
        ambNow = photo;
        ambFrost = frost;
        ambFrostShader = frost == null ? null : new BitmapShader(frost, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        ambFg = fg;
        ambScene = scene;
        ambKey = key;
        ambCredit = credit;
        ambShownFor = shownFor;
        ambTopLight = scene >= 0 ? SCENE_AT[scene][4] == 1 : topLight;
        ambBottomLight = bottomLight;
        ambShade = null;
        ambSheenKey = "";
        ambFadeAt = SystemClock.uptimeMillis();
        // The first photo: nothing to fade from. One light to the next on the same mountain: slowly, like the sky.
        ambFadeLen = ambOld == null ? 450 : scene >= 0 ? SCENE_FADE : AMB_FADE;
        ambInk();
        checkNight(true);
        heroDirty = tilesDirty = statusDirty = true;
        sky.invalidate();
        platter.invalidate();
        wake();
    }

    /** Average brightness (0 to 1) of a band of rows, every other pixel. Loader thread. */
    private static float luminance(Bitmap b, float from, float to) {
        int bw = b.getWidth(), bh = b.getHeight();
        int[] row = new int[bw];
        long sum = 0;
        int n = 0;
        for (int y = Math.round(bh * from); y < Math.min(bh, Math.round(bh * to)); y += 2) {
            b.getPixels(row, 0, bw, 0, y, bw, 1);
            for (int x = 0; x < bw; x += 2) {
                int c = row[x];
                sum += (((c >> 16) & 255) * 299 + ((c >> 8) & 255) * 587 + (c & 255) * 114) / 1000;
                n++;
            }
        }
        return n == 0 ? 0 : sum / (255f * n);
    }

    private boolean tickAmbiance(long up) {
        if (ambFadeAt == 0) return false;
        if (up - ambFadeAt >= ambFadeLen) {
            ambFadeAt = 0;
            ambOld = null;
            ambFgOld = null;
            ambFrostOld = null;
            ambFrostOldShader = null;
        }
        return true;
    }

    // Background

    /** The photo (cross-fading to the next one), its scene's shade, dimmer late at night and with the drawer open. */
    private void drawAmbianceSky(Canvas c) {
        if (ambShade == null) {
            int top = ambScene >= 0 ? SCENE_SHADE_TOP[ambScene] : 0x40000000;
            ambShade = new LinearGradient(0, 0, 0, h * 0.58f, top, top & 0x00FFFFFF, Shader.TileMode.CLAMP);
            ambFallback = new LinearGradient(0, 0, 0, h, new int[] {0xFF22344A, 0xFF4A5560, 0xFF6E6152, 0xFF262624, 0xFF0F1113},
                    new float[] {0, 0.38f, 0.62f, 0.82f, 1}, Shader.TileMode.CLAMP);
        }
        android.graphics.ColorFilter v = graded(Math.max(0.62f * Ui.clamp(drawer.value), ambDim()));
        float e = ambFadeAt == 0 ? 1 : fadeEase(ambFadeAt, SystemClock.uptimeMillis(), ambFadeLen);
        if (ambNow == null || (e < 1 && ambOld == null)) {
            fill.setColorFilter(v);
            fill.setColor(0xFF000000);
            fill.setShader(ambFallback);
            c.drawRect(screen, fill);
            fill.setShader(null);
            fill.setColorFilter(null);
        }
        imagePaint.setColorFilter(v);
        if (e < 1 && ambOld != null) drawImage(c, ambOld, 1);
        if (ambNow != null) drawImage(c, ambNow, e);
        imagePaint.setColorFilter(null);
        fill.setColor(0xFF000000);
        fill.setShader(ambShade);
        c.drawRect(0, 0, w, h * 0.58f, fill);
        fill.setShader(null);
        drawWeatherVeils(c);
    }

    /** After 9 pm a photo dims a little (the night one is dark already). */
    private float ambDim() {
        return ambLate && ambScene != 0 ? 0.28f : 0;   // the night photo is dark enough already
    }

    /** The frosted copy of the photo, lined up with the photo on screen (it's 1/6 of its size). */
    private BitmapShader frostShader(BitmapShader shader, Bitmap frost) {
        ambMatrix.setScale((float) w / frost.getWidth(), (float) h / frost.getHeight());
        ambMatrix.postTranslate(0, ambShiftY);
        shader.setLocalMatrix(ambMatrix);
        return shader;
    }

    // Clock, date, weather and today

    private void drawAmbianceTop(Canvas c) {
        float[] at = ambScene >= 0 ? SCENE_AT[ambScene] : SCENE_AT[0];
        boolean left = at[3] >= 0;
        float x = left ? at[3] * k : w / 2f;
        float lift = ambLift.value * AMB_LIFT * k;
        c.save();
        c.translate(0, -lift);
        ambShiftY = lift;    // the glass shows what's really behind the risen clock
        drawAmbianceDate(c, x, at[0] * k, left);
        drawGlassClock(c, at, left);
        ambShiftY = 0;
        c.restore();
        if (ambPicks()) drawTonight(c);
        else drawAmbianceToday(c);
    }

    /**
     * The scenery in front of the clock: the peaks cross the digits. Only the clock's band is drawn (elsewhere the
     * cut-out is the photo itself), where the clock really is on screen (risen for the picks, shifted by the drawer), in
     * the photo's light and veil.
     */
    private void drawAmbianceFg(Canvas c) {
        if (ambFg == null || ambScene < 0) return;
        float[] at = SCENE_AT[ambScene];
        float lift = ambLift.value * AMB_LIFT * k - heroLayer.getTranslationY();
        if (lift >= at[2] * 0.5f * k + SHIFT * k * 0.35f) return;   // risen past the summit: nothing left to cross
        float top = Math.max(0, at[1] * k - lift), bottom = (at[1] + 0.82f * at[2]) * k - lift;
        if (bottom <= top) return;
        float sy = (float) ambFg.getHeight() / h;
        ambSrc.set(0, Math.round(top * sy), ambFg.getWidth(), Math.min(ambFg.getHeight(), Math.round(bottom * sy)));
        ambDst.set(0, ambSrc.top / sy, w, ambSrc.bottom / sy);
        ambFgPaint.setColorFilter(graded(Math.max(0.62f * Ui.clamp(drawer.value), ambDim())));   // as drawSky
        // One light to the next: the old cut-out stays whole under the new one fading in, as the photos do.
        if (ambFadeAt != 0 && ambFgOld != null) {
            ambFgPaint.setAlpha(255);
            c.drawBitmap(ambFgOld, ambSrc, ambDst, ambFgPaint);
        }
        ambFgPaint.setAlpha(ambFadeAt == 0 ? 255 : Math.round(255 * fadeEase(ambFadeAt, SystemClock.uptimeMillis(), ambFadeLen)));
        c.drawBitmap(ambFg, ambSrc, ambDst, ambFgPaint);
    }

    /** "Wednesday 18 November   ☁ 8° Cloudy", on one line, centered (left-aligned on the Fog scene). */
    private void drawAmbianceDate(Canvas c, float x, float top, boolean left) {
        float base = top + 30 * k;
        HomeData.Weather wx = data.weather;
        boolean weather = Prefs.weather() && !Double.isNaN(wx.temp);
        if (weather) {
            String key = data.weatherAt + "|" + Prefs.version + "|" + Ui.language + "|" + clockMinute / 10;
            if (!key.equals(ambWeatherKey)) {
                ambWeatherKey = key;
                ambWeather = HomeData.degrees(wx.temp) + " " + HomeData.condition(wx.code, wx.isDay);
            }
        }
        float dw = aDate.measureText(dateText), gap = 26 * k, size = 34 * k;
        String symbol = weather ? Symbols.weather(wx.code, wx.isDay) : null;
        float sw = weather ? Symbols.width(getContext(), symbol, size) : 0;
        float ww = weather ? aWx.measureText(ambWeather) : 0;
        float total = dw + (weather ? gap + sw + 10 * k + ww : 0);
        float sx = left ? x : x - total / 2;
        c.drawText(dateText, sx, base, aDate);
        if (!weather) return;
        float wxX = sx + dw + gap;
        Symbols.draw(getContext(), c, symbol, wxX + sw / 2, base - Ui.halfCap(aDate), size, aWx.getColor());
        c.drawText(ambWeather, wxX + sw + 10 * k, base, aWx);
    }

    /**
     * The time in glass: the scene's blurred copy fills each digit (lined up with the photo), with a thin bright rim,
     * a sheen from the top left and a soft shadow, as couch-tv draws it.
     */
    private void drawGlassClock(Canvas c, float[] at, boolean left) {
        // couch-tv's sizes are CSS font sizes; Antonio's digits come out at 82% of that on a Canvas.
        float size = at[2] * 0.82f * k;
        aClock.setTextSize(size);
        aClockRim.setTextSize(size);
        aClockShade.setTextSize(size);
        aClockSheen.setTextSize(size);
        float tw = aClock.measureText(clockText);
        float x = left ? at[3] * k : w / 2f - tw / 2, base = (at[1] + 0.76f * at[2]) * k;
        int fill = ambScene >= 0 ? (int) at[5] : -1;
        if (fill != 2) {
            aClockShade.setColor(0x29000000);
            c.drawText(clockText, x, base + 6 * k, aClockShade);
        }
        if (ambFrostShader != null) {
            aClock.setShader(frostShader(ambFrostShader, ambFrost));
            aClock.setColorFilter(fill == 1 ? clockBright : fill == 2 ? clockDark : fill == 3 ? clockLight : fill == 0 ? graded(0) : (ambTopLight ? clockDark : clockLight));   // plain glass takes the weather's light too
            aClock.setColor(0xFFFFFFFF);
            aClock.setAlpha(fill == 2 ? 204 : fill == 1 ? 230 : 255);
        } else {
            aClock.setShader(null);
            aClock.setColorFilter(null);
            aClock.setColor(0xD9FFFFFF);
        }
        c.drawText(clockText, x, base, aClock);
        aClock.setShader(null);
        aClock.setColorFilter(null);
        // The sheen: light from the top left, fading through the middle (not on the Fog scene's dark glass).
        if (fill != 2) {
            String key = Math.round(x) + "|" + Math.round(base) + "|" + Math.round(tw);
            if (!key.equals(ambSheenKey)) {
                ambSheenKey = key;
                float top = base - 0.86f * size;
                ambSheen = new LinearGradient(x, top, x + tw * 0.5f, top + size * 0.9f,
                        new int[] {0x8CFFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x38FFFFFF}, new float[] {0, 0.38f, 0.7f, 1}, Shader.TileMode.CLAMP);
            }
            aClockSheen.setShader(ambSheen);
            c.drawText(clockText, x, base, aClockSheen);
            aClockSheen.setShader(null);
        }
        aClockRim.setColor(ambScene >= 0 ? SCENE_RIM[ambScene] : 0x8CFFFFFF);
        c.drawText(clockText, x, base, aClockRim);
    }

    /** Above the dock: the child's age (and a milestone), then the quote of the day, one line each. */
    private void drawAmbianceToday(Canvas c) {
        long now = System.currentTimeMillis();
        float cx = w / 2f, base = platterRect.top - 34 * k;
        if (Prefs.daily()) {
            String[] q = Daily.quote(now);
            String key = q[0] + "|" + q[1] + "|" + Ui.language;
            if (!key.equals(ambQuoteKey)) {
                ambQuoteKey = key;
                String text = "« " + q[0] + " »" + (q[1].isEmpty() ? "" : "  — " + q[1]);
                ambQuote = TextUtils.ellipsize(text, aQuote, 1500 * k, TextUtils.TruncateAt.END).toString();
            }
            c.drawText(ambQuote, cx, base, aQuote);
            base -= 40 * k;
        }
        int[] age = Daily.age(Prefs.childBirth(), now);
        String name = Prefs.childName();
        if (age != null && !name.isEmpty()) {
            String mark = Daily.milestone(age), line = Daily.ageLine(name, age);
            c.drawText(mark.isEmpty() ? line : line + "  ·  " + mark, cx, base, aToday);
        }
    }

    // The apps in a glass dock

    /** The dock's glass: the photo behind it, blurred and darkened, with a thin warm rim and a soft shadow. */
    private void drawGallery(Canvas c) {
        float r = (TILE_RADIUS + SHELF_PAD) * k;
        tmp.set(platterRect);
        tmp.offset(0, 18 * k);
        shadow.setColor(0x47000000);
        shadows.draw(c, tmp, r, SHADOW_BLUR * k, shadow);
        float e = ambFadeAt == 0 ? 1 : fadeEase(ambFadeAt, SystemClock.uptimeMillis(), ambFadeLen);
        boolean drawn = false;
        if (e < 1 && ambFrostOldShader != null) {
            ambGlass.setShader(frostShader(ambFrostOldShader, ambFrostOld));
            ambGlass.setAlpha(255);
            c.drawRoundRect(platterRect, r, r, ambGlass);
            drawn = true;
        }
        if (ambFrostShader != null) {
            ambGlass.setShader(frostShader(ambFrostShader, ambFrost));
            ambGlass.setAlpha(Math.round(255 * (drawn ? e : 1)));
            c.drawRoundRect(platterRect, r, r, ambGlass);
            ambGlass.setAlpha(255);
            drawn = true;
        }
        ambGlass.setShader(null);
        fill.setShader(null);
        fill.setColor(drawn ? 0x7A1E141C : 0xB3141218);
        c.drawRoundRect(platterRect, r, r, fill);
        border.setColor(0x29FFD2DC);
        c.drawRoundRect(platterRect, r, r, border);
        if (!ambCredit.isEmpty() && ambFadeAt == 0) c.drawText(ambCredit, CONTENT_R * k, platterRect.bottom + 30 * k, aCredit);
    }

    private LinearGradient[] ambTileShaders = new LinearGradient[0];

    /**
     * One app in the dock: a rounded square (the brand's colors and logo, or the middle of its banner), a little dim at
     * rest. Focused: it grows and rises, at full brightness, with a white ring and its name under it.
     */
    private void drawGalleryTile(Canvas c, int i, HomeApps.Item it, float s, float fc) {
        cell.offset(0, -10 * k * fc);
        float r = TILE_RADIUS * k * s;
        if (fc > 0.01f) {
            tmp.set(cell);
            tmp.offset(0, 14 * k);
            shadowDeep.setColor(Ui.alpha(0xFF000000, 0.4f * fc));
            shadows.draw(c, tmp, r, DEEP_BLUR * k, shadowDeep);
        }
        int[] style = TILE_STYLE.get(it.key);
        if (it.logo != null) {
            if (style != null) {
                if (ambTileShaders.length != shelf.size()) ambTileShaders = new LinearGradient[shelf.size()];
                if (ambTileShaders[i] == null) {
                    RectF t = tileRects[i];
                    ambTileShaders[i] = new LinearGradient(0, t.top, 0, t.bottom, style[0], style[1], Shader.TileMode.CLAMP);
                }
                tileFill.setShader(ambTileShaders[i]);
            } else {
                tileFill.setShader(null);
                tileFill.setColor(0xFF2A2A30);
            }
            c.drawRoundRect(cell, r, r, tileFill);
            tileFill.setShader(null);
            galleryLogo(c, it, s, style != null ? style[2] : 0, 1);
        } else if (it.tile != null) {
            bannerSquare(c, it.tile, r);
        } else {
            fill.setShader(null);
            fill.setColor(0x24FFFFFF);
            c.drawRoundRect(cell, r, r, fill);
        }
        if (fc < 0.99f) {
            fill.setShader(null);
            fill.setColor(Ui.alpha(0xFF000000, 0.18f * (1 - fc)));
            c.drawRoundRect(cell, r, r, fill);
        }
        if (fc > 0.01f) {
            float o = 0;
            tmp.set(cell.left - o, cell.top - o, cell.right + o, cell.bottom + o);
            ambRing.setColor(Ui.alpha(0xFFFFFFFF, fc));
            ambRing.setStrokeWidth(4 * k);
            c.drawRoundRect(tmp, r, r, ambRing);
            aLabel.setAlpha(Math.round(255 * fc));
            c.drawText(it.label == null ? "" : it.label, cell.centerX(), cell.bottom + 40 * k, aLabel);
            aLabel.setAlpha(255);
        }
    }

    /** The logo (as drawLogo), 0 = as is, 1 = white, 2 = dark, at an opacity. */
    private void galleryLogo(Canvas c, HomeApps.Item it, float s, int mode, float alpha) {
        if (alpha <= 0.01f) return;
        Bitmap logo = crispLogo(it, mode == 2 && it.logoDark != null);
        if (logo == null) return;
        float scale = s / (1 + grow()), dw = logo.getWidth() * scale, dh = logo.getHeight() * scale;
        tmp.set(cell.centerX() - dw / 2, cell.centerY() - dh / 2, cell.centerX() + dw / 2, cell.centerY() + dh / 2);
        bitmapPaint.setColorFilter(mode == 1 ? whiteLogo : null);
        bitmapPaint.setAlpha(Math.round(255 * Math.min(1, alpha)));
        c.drawBitmap(logo, null, tmp, bitmapPaint);
        bitmapPaint.setColorFilter(null);
        bitmapPaint.setAlpha(255);
    }

    /** An app's banner whole in its tile: the tile takes the banner's own background color around it. */
    private void bannerSquare(Canvas c, Bitmap banner, float r) {
        Integer color = bannerColors.get(banner);
        if (color == null) {
            int px = 0;
            try {
                px = banner.getPixel(Math.min(2, banner.getWidth() - 1), banner.getHeight() / 2);
            } catch (IllegalStateException ignored) {   // a hardware bitmap can't be read: neutral grey
            }
            color = android.graphics.Color.alpha(px) < 200 ? 0xFF2A2A30 : px | 0xFF000000;
            bannerColors.put(banner, color);
        }
        fill.setShader(null);
        fill.setColor(color);
        c.drawRoundRect(cell, r, r, fill);
        float scale = Math.min(cell.width() * 0.94f / Math.max(1, banner.getWidth()), cell.height() * 0.94f / Math.max(1, banner.getHeight()));
        float bw = banner.getWidth() * scale, bh = banner.getHeight() * scale;
        tmp.set(cell.centerX() - bw / 2, cell.centerY() - bh / 2, cell.centerX() + bw / 2, cell.centerY() + bh / 2);
        c.drawBitmap(banner, null, tmp, bitmapPaint);
    }

    /** An app's banner cropped to the cell (its middle), through a color filter or none, at an opacity. */
    private void bannerImage(Canvas c, Bitmap image, float r, android.graphics.ColorFilter filter, float alpha) {
        int a = Math.round(255 * Math.min(1, alpha));
        bitmapPaint.setColorFilter(filter);
        bitmapPaint.setAlpha(a);
        imageFill.setColorFilter(filter);
        imageFill.setAlpha(a);
        coverImage(c, image, cell, r);
        bitmapPaint.setColorFilter(null);
        bitmapPaint.setAlpha(255);
        imageFill.setColorFilter(null);
        imageFill.setAlpha(255);
    }

    // Focus: the corner buttons at the top right, the apps at the bottom

    private boolean moveAmbiance(int dx, int dy) {
        int n = ambPicks() ? Math.min(3, cards.size()) : 0;
        switch (zone) {
            case Z_SHELF:
                if (dy >= 0 || shelf.isEmpty()) return false;
                if (n > 0) {
                    zone = Z_CARDS;
                    cardIndex = Math.min(cardIndex, n - 1);
                } else {
                    zone = Z_TOP;
                    topIndex = 2 + lightButtons.size();
                }
                break;
            case Z_CARDS:
                if (dx != 0) {
                    int next = Math.max(0, Math.min(n - 1, cardIndex + dx));
                    if (next == cardIndex) {
                        // Tonight on TV: past the edge, the next (or previous) three programmes.
                        int pages = tvAll == null ? 1 : (tvAll.size() + 2) / 3, page = tvPage + dx;
                        if (page < 0 || page >= pages) return true;
                        tvPage = page;
                        updateCards();
                        cardIndex = dx > 0 ? 0 : Math.max(0, Math.min(3, cards.size()) - 1);
                        retarget(false);
                        click.move();
                        return true;
                    }
                    cardIndex = next;
                } else if (dy < 0) {
                    zone = Z_TOP;
                    topIndex = 2 + lightButtons.size();
                } else {
                    zone = Z_SHELF;
                }
                break;
            case Z_TOP:
                if (dx != 0) {
                    int next = Math.max(3, Math.min(2 + lightButtons.size(), topIndex + dx));
                    if (next == topIndex) return true;
                    topIndex = next;
                } else if (dy > 0) {
                    if (n > 0) {
                        zone = Z_CARDS;
                        cardIndex = Math.min(cardIndex, n - 1);
                    } else {
                        zone = Z_SHELF;
                    }
                } else {
                    return true;
                }
                break;
            default:
                return false;
        }
        retarget(false);
        click.move();
        return true;
    }

    // Tonight's picks over the apps (Ambiance, with the sparkles button on)

    private boolean ambPicks() {
        return amb && picksOn() && Prefs.ambiancePicks() && !cards.isEmpty();
    }

    private final String[] ambMeta = {"", "", ""};
    private List<Recs.Pick> tvAll;      // tonight on TV, all of it (Ambience), or null; the cards show page tvPage
    private int tvPage;
    private String picksPkg;            // the app "Tonight" follows (Ambience): the last one focused on the shelf
    private String ambHead = "";
    private final Runnable followShelf = () -> {
        String pkg = zone == Z_SHELF && shelfIndex < shelf.size() ? shelf.get(shelfIndex).pkg : picksPkg;
        if (pkg == null ? picksPkg == null : pkg.equals(picksPkg)) return;
        picksPkg = pkg;
        updateCards();
    };
    private Paint aCardTitle, aCardMeta, aCardHead;
    private LinearGradient ambCardShade;

    private void layoutTonight() {
        int n = Math.min(3, cards.size());
        float cw = A_CARD_W * k, ch = A_CARD_H * k, gap = A_CARD_GAP * k;
        float left = (w - (n * cw + (n - 1) * gap)) / 2f, bottom = platterRect.top - 48 * k;
        for (int i = 0; i < 3; i++) {
            float x = left + i * (cw + gap);
            cardRects[i].set(x, bottom - ch, x + cw, bottom);
        }
        heroDirty = true;
    }

    /** "★ 7.8 · Prime Video · New season" for each pick, built when the picks change (not while drawing). */
    private void ambianceMeta(boolean onService) {
        for (int i = 0; i < 3; i++) {
            Recs.Pick p = i < cards.size() ? cards.get(i) : null;
            StringBuilder sb = new StringBuilder();
            if (p != null) {
                if (Recs.TV.equals(p.app)) sb.append(p.meta);   // "TF1 · 21:10 · Film"
                if (p.rating >= 1) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append("★ ").append(String.format(Ui.locale(), "%.1f", p.rating));
                }
                // Not when the heading already says it ("Tonight on Netflix").
                String app = Recs.TV.equals(p.app) || onService ? "" : Recs.serviceName(p);
                if (!app.isEmpty()) sb.append(sb.length() > 0 ? " · " : "").append(app);
                // Last: what a long line loses first.
                String fresh = p.fresh == 2 ? Ui.tr("Nova temporada", "New season", "Nueva temporada")
                        : p.fresh == 1 ? Ui.tr("Novo", "New", "Nuevo") : "";
                if (!fresh.isEmpty()) sb.append(sb.length() > 0 ? " · " : "").append(fresh);
            }
            ambMeta[i] = sb.toString();
        }
        if (amb) layoutCards();
    }

    private void drawTonight(Canvas c) {
        if (aCardTitle == null) {
            aCardTitle = Ui.text(Ui.semibold, 28 * k, 0xFFFFFFFF);
            aCardMeta = Ui.text(Ui.medium, 24 * k, 0xD9FFFFFF);
            aCardHead = Ui.text(Ui.semibold, 25 * k, 0xE6FFFFFF);
            aCardHead.setLetterSpacing(0.12f);
            aCardHead.setTextAlign(Paint.Align.CENTER);
            aCardHead.setShadowLayer(6 * k, 0, 2 * k, 0xF2000000);   // tight and dark: it crosses the snowy summit
            ambCardShade = new LinearGradient(0, 0, 0, 1, 0x00000000, 0xD9000000, Shader.TileMode.CLAMP);
        }
        int n = Math.min(3, cards.size());
        if (ambHead.isEmpty()) ambHead = Ui.tr("Hoje à noite", "Tonight", "Esta noche").toUpperCase(Ui.locale());   // once
        c.drawText(ambHead, w / 2f, cardRects[0].top - 22 * k, aCardHead);
        for (int i = 0; i < n; i++) drawTonightCard(c, i);
    }

    /** One pick: its picture, its title and line over a shade; focused, it grows a little with a white ring. */
    private void drawTonightCard(Canvas c, int i) {
        Recs.Pick p = cards.get(i);
        RectF base = cardRects[i];
        float f = Ui.clamp(cardFocus[i].value), s = 1 + 0.06f * cardFocus[i].value;
        float bw = base.width() * s, bh = base.height() * s, r = 18 * k * s;
        cell.set(base.centerX() - bw / 2, base.centerY() - bh / 2, base.centerX() + bw / 2, base.centerY() + bh / 2);
        if (f > 0.01f) {
            tmp.set(cell);
            tmp.offset(0, 14 * k);
            shadowDeep.setColor(Ui.alpha(0xFF000000, 0.45f * f));
            shadows.draw(c, tmp, r, DEEP_BLUR * k, shadowDeep);
        }
        Backdrop b = recs.backdrop(p);
        Bitmap img = b == null ? null : b.wide != null ? b.wide : b.tall;
        if (img != null) {
            ambThumb.set(cell);
            coverImage(c, img, ambThumb, r);
        } else {
            fill.setShader(null);
            fill.setColor(0xFF22222A);
            c.drawRoundRect(cell, r, r, fill);
        }
        float shadeTop = cell.top + cell.height() * 0.4f;
        ambMatrix.setScale(1, cell.bottom - shadeTop);
        ambMatrix.postTranslate(0, shadeTop);
        ambCardShade.setLocalMatrix(ambMatrix);
        fill.setShader(ambCardShade);
        tmp.set(cell.left, shadeTop, cell.right, cell.bottom);
        c.drawRoundRect(tmp, r, r, fill);
        fill.setShader(null);
        float tx = cell.left + 18 * k, room = cell.width() - 36 * k;
        fitPaint.set(aCardTitle);
        c.drawText(TextUtils.ellipsize(p.title == null ? "" : p.title, fitPaint, room, TextUtils.TruncateAt.END).toString(),
                tx, cell.bottom - (ambMeta[i].isEmpty() ? 18 : 50) * k, aCardTitle);
        if (!ambMeta[i].isEmpty()) {
            fitPaint.set(aCardMeta);
            c.drawText(TextUtils.ellipsize(ambMeta[i], fitPaint, room, TextUtils.TruncateAt.END).toString(),
                    tx, cell.bottom - 16 * k, aCardMeta);
        }
        if (f > 0.01f) {
            float o = 6 * k;
            tmp.set(cell.left - o, cell.top - o, cell.right + o, cell.bottom + o);
            ambRing.setColor(Ui.alpha(0xFFFFFFFF, f));
            ambRing.setStrokeWidth(4 * k);
            c.drawRoundRect(tmp, r + o, r + o, ambRing);
        }
    }

    private final RectF ambThumb = new RectF();

    // MARK: - The LED strip's panel (OK held on the light button)

    private boolean lightsOpen, lightsOkDown;
    private int lightsRow, lightsSwatch, lightsMood;   // the row focused (0 switch, 1 brightness, 2 colour, 3 moods, 4-5 automations)
    private Paint lpTitle, lpSub, lpLabel, lpValue, lpPill, lpPillOn, lpHint;
    private final Paint lpFill = new Paint(Paint.ANTI_ALIAS_FLAG), lpRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF lpCard = new RectF(), lpBox = new RectF();
    private LinearGradient lpBar;
    private String lpPercent = "";
    private int lpPercentFor = -1;
    // The panel's layout, at 1920 × 1080 (tools/preview_ambiance.py draws the same).
    private static final float LP_W = 1040, LP_H = 820, LP_PAD = 44;

    final Lights.Done lightsError = error -> showToast(Ui.tr("A fita de LED não responde: ",
            "The LED strip isn't answering: ", "La tira LED no responde: ") + error);

    /** OK held on a mood: it keeps the strip's colour and brightness (or goes back to its own, see Lights.keepMood). */
    private static final long MOOD_HOLD_MS = 800;
    private boolean lightsHeld;
    private String lightsSaved;          // "Saved in Cinema", in place of the hint for a moment
    private long lightsSavedAt;
    private final Runnable lightsHold = this::moodHeld;
    private final Runnable lightsSavedEnd = this::savedEnd;

    private void savedEnd() { if (lightsOpen) lightsLayer.invalidate(); }

    private void moodHeld() {
        if (!lightsOpen || !lightsOkDown || lightsRow != 3) return;
        lightsHeld = true;
        String name = Lights.moodName(lightsMood);
        boolean kept = Lights.keepMood(getContext(), lightsMood);
        lightsSaved = (kept ? Ui.tr("Guardado em ", "Saved in ", "Guardado en ")
                : Ui.tr("De volta ao original: ", "Back to the original: ", "De vuelta al original: ")) + name;
        lightsSavedAt = SystemClock.uptimeMillis();
        handler.postDelayed(lightsSavedEnd, 2600);
        click.open();
        lightsLayer.invalidate();
        statusDirty = true;
        status.invalidate();
    }

    private boolean canLightsPanel() {
        return !sheetOpen && zone == Z_TOP && topIndex >= 3 && topIndex - 3 < lightButtons.size()
                && lightButtons.get(topIndex - 3).kind == HomeApps.LIGHTS;
    }

    void openLights() {
        lightsOpen = true;
        lightsOkDown = false;
        lightsRow = 0;
        lightsSwatch = Math.max(0, Lights.swatch(getContext()));
        lightsMood = Math.max(0, Lights.mood(getContext()));
        click.open();
        lightsLayer.invalidate();
        lightsLayer.animate().cancel();
        lightsLayer.setAlpha(0);
        lightsLayer.setScaleX(0.96f);
        lightsLayer.setScaleY(0.96f);
        lightsLayer.setVisibility(VISIBLE);
        lightsLayer.animate().alpha(1).scaleX(1).scaleY(1).setDuration(220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).withEndAction(null).start();
    }

    private void closeLights() {
        lightsOpen = false;
        handler.removeCallbacks(lightsHold);
        click.move();
        lightsLayer.animate().cancel();
        lightsLayer.animate().alpha(0).scaleX(0.97f).scaleY(0.97f).setDuration(160)
                .withEndAction(() -> { if (!lightsOpen) lightsLayer.setVisibility(INVISIBLE); }).start();
        statusDirty = true;
        status.invalidate();
    }

    /** ↑ ↓ rows; ← → the switch, the brightness (10 % steps), the colour and the mood focused; OK applies; Back closes. */
    private boolean lightsKey(int code, boolean down, KeyEvent e) {
        Context c = getContext();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                if (!down) return true;
                int next = Math.max(0, Math.min(5, lightsRow + (code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1)));
                if (next != lightsRow) {
                    lightsRow = next;
                    click.move();
                }
                break;
            }
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT: {
                if (!down) return true;
                int dx = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                if (lightsRow == 0) {
                    if (Lights.on(c) != (dx > 0)) Lights.setOn(c, dx > 0, lightsError);
                } else if (lightsRow == 1) {
                    int b = Lights.brightness(c), next = Math.max(10, Math.min(100, (b + 5) / 10 * 10 + 10 * dx));
                    if (next != b || !Lights.on(c)) Lights.setBrightness(c, next, lightsError);
                } else if (lightsRow == 2) {
                    lightsSwatch = Math.max(0, Math.min(Lights.SWATCH_RGB.length - 1, lightsSwatch + dx));
                } else if (lightsRow == 3) {
                    lightsMood = Math.max(0, Math.min(Lights.MOODS - 1, lightsMood + dx));
                } else if (lightsRow == 4) {
                    Lights.setAutoOn(c, dx > 0);
                } else {
                    Lights.setOffDelay(c, Lights.nextOffDelay(Lights.offDelay(c), dx));
                }
                click.move();
                break;
            }
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        lightsOkDown = true;   // the release of the hold that opened it does nothing
                        lightsHeld = false;
                        handler.removeCallbacks(lightsHold);
                        if (lightsRow == 3) handler.postDelayed(lightsHold, MOOD_HOLD_MS);
                    }
                    return true;
                }
                handler.removeCallbacks(lightsHold);
                if (!lightsOkDown || lightsHeld) {
                    lightsOkDown = lightsHeld = false;
                    return true;
                }
                lightsOkDown = false;
                if (lightsRow == 0) Lights.toggle(c, lightsError);
                else if (lightsRow == 2) Lights.setSwatch(c, lightsSwatch, lightsError);
                else if (lightsRow == 3) Lights.setMood(c, lightsMood, lightsError);
                else if (lightsRow == 4) Lights.setAutoOn(c, !Lights.autoOn(c));
                else if (lightsRow == 5) Lights.setOffDelay(c, Lights.nextOffDelay(Lights.offDelay(c), 1));
                click.open();
                break;
            case KeyEvent.KEYCODE_BACK:
                if (!down && !e.isCanceled()) closeLights();
                return true;
            default:
                return false;
        }
        lightsLayer.invalidate();
        statusDirty = true;
        status.invalidate();
        return true;
    }

    private void drawLightsPanel(Canvas c) {
        if (lpTitle == null) {
            lpTitle = Ui.text(Ui.semibold, 36 * k, 0xFFF5F3EE);
            lpSub = Ui.text(Ui.regular, 22 * k, 0xFFA3A6AE);
            lpLabel = Ui.text(Ui.medium, 22 * k, 0xFFC9CBD1);
            lpValue = Ui.text(Ui.medium, 22 * k, 0xFFC9CBD1);
            lpValue.setTextAlign(Paint.Align.RIGHT);
            lpHint = Ui.text(Ui.regular, 18 * k, 0xFFA3A6AE);
            lpPill = Ui.text(Ui.medium, 22 * k, 0xFFF5F3EE);
            lpPill.setTextAlign(Paint.Align.CENTER);
            lpPillOn = Ui.text(Ui.semibold, 22 * k, 0xFF0B0D12);
            lpPillOn.setTextAlign(Paint.Align.CENTER);
            lpRing.setStyle(Paint.Style.STROKE);
            lpRing.setColor(0xFFF5F3EE);
            lpRing.setStrokeWidth(4 * k);
        }
        Context ctx = getContext();
        boolean on = Lights.on(ctx);
        int bright = Lights.brightness(ctx), swatch = Lights.swatch(ctx), mood = Lights.mood(ctx);
        lpFill.setShader(null);
        lpFill.setColor(0x99000000);
        c.drawRect(0, 0, w, h, lpFill);
        float L = (1920 - LP_W) / 2 * k, T = (1080 - LP_H) / 2 * k;
        lpCard.set(L, T, L + LP_W * k, T + LP_H * k);
        lpFill.setColor(0xFA161A22);
        c.drawRoundRect(lpCard, 36 * k, 36 * k, lpFill);
        lpRing.setStrokeWidth(1.5f * k);
        lpRing.setColor(0x26F5F3EE);
        c.drawRoundRect(lpCard, 36 * k, 36 * k, lpRing);
        lpRing.setColor(0xFFF5F3EE);
        lpRing.setStrokeWidth(4 * k);
        float x = L + LP_PAD * k, right = lpCard.right - LP_PAD * k;

        // The switch, beside the title.
        c.drawText(Ui.tr("Fita de LED", "LED strip", "Tira LED"), x, T + 80 * k, lpTitle);
        c.drawText(Ui.tr("Atrás da TV", "Behind the TV", "Detrás de la TV"), x, T + 116 * k, lpSub);
        lpBox.set(right - 132 * k, T + 50 * k, right, T + 120 * k);
        lpFill.setColor(on ? 0xFFFFB547 : 0x33F5F3EE);
        c.drawRoundRect(lpBox, 35 * k, 35 * k, lpFill);
        lpFill.setColor(on ? 0xFF0B0D12 : 0xFFF5F3EE);
        c.drawCircle(on ? lpBox.right - 35 * k : lpBox.left + 35 * k, lpBox.centerY(), 28 * k, lpFill);
        if (lightsRow == 0) {
            lpBox.inset(-9 * k, -9 * k);
            c.drawRoundRect(lpBox, 44 * k, 44 * k, lpRing);
        }

        // Brightness.
        float y = T + 190 * k;
        lpLabel.setColor(lightsRow == 1 ? 0xFFF5F3EE : 0xFFC9CBD1);
        c.drawText(Ui.tr("Brilho", "Brightness", "Brillo"), x, y, lpLabel);
        if (bright != lpPercentFor) {
            lpPercentFor = bright;
            lpPercent = bright + " %";
        }
        c.drawText(lpPercent, right, y, lpValue);
        float barY = y + 30 * k, barW = right - x;
        lpBox.set(x, barY, right, barY + 18 * k);
        lpFill.setColor(0x1FF5F3EE);
        c.drawRoundRect(lpBox, 9 * k, 9 * k, lpFill);
        if (lpBar == null) lpBar = new LinearGradient(0, 0, 1, 0, 0xFF8A5A1E, 0xFFFFB547, Shader.TileMode.CLAMP);
        ambMatrix.setScale(barW, 1);
        ambMatrix.postTranslate(x, 0);
        lpBar.setLocalMatrix(ambMatrix);
        float knob = x + barW * bright / 100f;
        lpBox.set(x, barY, Math.max(x + 18 * k, knob), barY + 18 * k);
        lpFill.setShader(lpBar);
        c.drawRoundRect(lpBox, 9 * k, 9 * k, lpFill);
        lpFill.setShader(null);
        lpFill.setColor(0xFFF5F3EE);
        knob = Math.max(x + 18 * k, Math.min(right - 18 * k, knob));
        c.drawCircle(knob, barY + 9 * k, 18 * k, lpFill);
        if (lightsRow == 1) {
            c.drawCircle(knob, barY + 9 * k, 26 * k, lpRing);
            c.drawText(Ui.tr("← → para ajustar", "← → to adjust", "← → para ajustar"), x, barY + 58 * k, lpHint);
        }

        // Colours: the one in use has a dark inner ring, the focused one a white outer ring.
        y = T + 340 * k;
        lpLabel.setColor(lightsRow == 2 ? 0xFFF5F3EE : 0xFFC9CBD1);
        c.drawText(Ui.tr("Cor", "Colour", "Color"), x, y, lpLabel);
        if (lightsRow == 2) c.drawText(Lights.swatchName(lightsSwatch), right, y, lpValue);
        float cy = y + 60 * k;
        for (int i = 0; i < Lights.SWATCH_RGB.length; i++) {
            float cx = x + 36 * k + i * 90 * k;
            lpFill.setColor(Lights.SWATCH_RGB[i]);
            c.drawCircle(cx, cy, 36 * k, lpFill);
            if (i == swatch && on && mood != Lights.EVENING) {
                lpRing.setColor(0xFF0B0D12);
                lpRing.setStrokeWidth(3 * k);
                c.drawCircle(cx, cy, 30 * k, lpRing);
                lpRing.setColor(0xFFF5F3EE);
                lpRing.setStrokeWidth(4 * k);
            }
            if (lightsRow == 2 && i == lightsSwatch) c.drawCircle(cx, cy, 45 * k, lpRing);
        }

        // Moods: the one in use filled, the focused one ringed.
        y = T + 500 * k;
        lpLabel.setColor(lightsRow == 3 ? 0xFFF5F3EE : 0xFFC9CBD1);
        c.drawText(Ui.tr("Ambientes", "Moods", "Ambientes"), x, y, lpLabel);
        float px = x, top = y + 22 * k;
        for (int i = 0; i < Lights.MOODS; i++) {
            String name = Lights.moodName(i);
            boolean current = on && i == mood;
            float pw = (current ? lpPillOn : lpPill).measureText(name) + 56 * k;
            lpBox.set(px, top, px + pw, top + 64 * k);
            lpFill.setColor(current ? 0xFFF5F3EE : 0x14F5F3EE);
            c.drawRoundRect(lpBox, 16 * k, 16 * k, lpFill);
            c.drawText(name, lpBox.centerX(), lpBox.centerY() + 8 * k, current ? lpPillOn : lpPill);
            if (lightsRow == 3 && i == lightsMood) {
                lpBox.inset(-7 * k, -7 * k);
                c.drawRoundRect(lpBox, 22 * k, 22 * k, lpRing);
            }
            px += pw + 14 * k;
        }
        boolean saved = lightsSaved != null && SystemClock.uptimeMillis() - lightsSavedAt < 2500;
        if (saved) {
            lpHint.setColor(0xFFFFB547);
            c.drawText(lightsSaved, x, top + 92 * k, lpHint);
            lpHint.setColor(0xFFA3A6AE);
        } else if (lightsRow == 3) c.drawText(Ui.tr("OK segurado: guardar a cor e o brilho atuais neste ambiente",
                "Hold OK: keep the colour and brightness in use in this mood",
                "OK mantenido: guardar el color y el brillo actuales en este ambiente"), x, top + 92 * k, lpHint);

        // Automations: two small switches.
        lpFill.setColor(0x1AF5F3EE);
        c.drawRect(x, T + 630 * k, right, T + 631.5f * k, lpFill);
        drawAutoRow(c, 4, T + 690 * k, x, right, Ui.tr("Acende à noite com a TV", "On in the evening with the TV",
                "Se enciende de noche con la TV"), Ui.tr("Depois do pôr do sol, 30 min antes se chover",
                "After sunset, 30 min before if it rains", "Tras la puesta de sol, 30 min antes si llueve"), Lights.autoOn(ctx));
        drawDelayRow(c, 5, T + 770 * k, x, right, Ui.tr("Apaga com a TV", "Off with the TV", "Se apaga con la TV"),
                Lights.offDelay(ctx));
    }

    /** A value picked with ← →: "‹ After 5 min ›" on the right, in amber unless it's "Never". */
    private void drawDelayRow(Canvas c, int row, float y, float x, float right, String label, int minutes) {
        lpLabel.setColor(lightsRow == row ? 0xFFF5F3EE : 0xFFC9CBD1);
        c.drawText(label, x, y, lpLabel);
        String value = Lights.offDelayName(minutes);
        lpValue.setColor(minutes < 0 ? 0xFFA3A6AE : 0xFFFFB547);
        float vw = lpValue.measureText(value), cy = y - 8 * k;
        lpBox.set(right - vw - 88 * k, cy - 24 * k, right, cy + 24 * k);
        lpFill.setColor(0x14F5F3EE);
        c.drawRoundRect(lpBox, 24 * k, 24 * k, lpFill);
        c.drawText(value, right - 44 * k, y, lpValue);
        if (lightsRow == row) {
            lpValue.setColor(0xFFF5F3EE);
            c.drawText("›", right - 16 * k, y, lpValue);
            c.drawText("‹", lpBox.left + 30 * k, y, lpValue);
            lpBox.inset(-7 * k, -7 * k);
            c.drawRoundRect(lpBox, 31 * k, 31 * k, lpRing);
        }
        lpValue.setColor(0xFFC9CBD1);
    }

    private void drawAutoRow(Canvas c, int row, float y, float x, float right, String label, String hint, boolean on) {
        lpLabel.setColor(lightsRow == row ? 0xFFF5F3EE : 0xFFC9CBD1);
        c.drawText(label, x, y, lpLabel);
        if (hint != null) c.drawText(hint, x, y + 28 * k, lpHint);
        float cy = y - 8 * k + (hint != null ? 14 * k : 0);
        lpBox.set(right - 88 * k, cy - 24 * k, right, cy + 24 * k);
        lpFill.setColor(on ? 0xFFFFB547 : 0x33F5F3EE);
        c.drawRoundRect(lpBox, 24 * k, 24 * k, lpFill);
        lpFill.setColor(on ? 0xFF0B0D12 : 0xFFF5F3EE);
        c.drawCircle(on ? lpBox.right - 24 * k : lpBox.left + 24 * k, cy, 18 * k, lpFill);
        if (lightsRow == row) {
            lpBox.inset(-7 * k, -7 * k);
            c.drawRoundRect(lpBox, 31 * k, 31 * k, lpRing);
        }
    }

    // MARK: - Weather over the scenery (Ambience by time of day)

    /** The weather the mountain shows: clear, cloudy, fog, rain, snow, storm (Open-Meteo's code, and the rain now). */
    private static final int WX_CLEAR = 0, WX_CLOUDY = 1, WX_FOG = 2, WX_RAIN = 3, WX_SNOW = 4, WX_STORM = 5;
    // Per weather: saturation, brightness, and a colour the photo leans towards (with how much).
    private static final float[] WX_SAT = {1, 0.62f, 0.5f, 0.5f, 0.6f, 0.42f};
    private static final float[] WX_BRIGHT = {1, 0.9f, 0.97f, 0.78f, 1.0f, 0.64f};
    private static final int[] WX_TINT = {0, 0xFF8A939C, 0xFFB4BCC4, 0xFF5A6878, 0xFFDCE6F2, 0xFF3A4250};
    private static final float[] WX_TINT_AMOUNT = {0, 0.08f, 0.2f, 0.12f, 0.14f, 0.15f};

    private int gradedKey = -1;
    private android.graphics.ColorFilter gradedFilter;
    private LinearGradient wxTop, wxBottom;
    private int wxVeilsFor = -1;
    private final Paint wxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float[] wxX, wxY, wxV, wxLen, wxLines;
    private boolean wxShown;
    private int wxLastKind = -1;
    private float wxTime;

    private int wxKind() {
        if (!amb || ambScene < 0) return WX_CLEAR;    // only the mountain: the other sources are real photos
        HomeData.Weather wx = data.weather;
        int code = wx.code;
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return WX_SNOW;
        if (code >= 95) return WX_STORM;
        if (wx.raining || (code >= 51 && code <= 67) || (code >= 80 && code <= 82)) return WX_RAIN;
        if (code == 45 || code == 48) return WX_FOG;
        if (code == 3) return WX_CLOUDY;
        return WX_CLEAR;
    }

    /** The photo's colour for the weather, then the drawer's (or the late evening's) veil: one filter, cached. */
    private android.graphics.ColorFilter graded(float veilAmount) {
        int kind = wxKind();
        if (kind == WX_CLEAR) return veil(veilAmount, 0xFF000000);
        int key = kind * 1000 + Math.round(veilAmount * 255);
        if (key == gradedKey) return gradedFilter;
        android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
        m.setSaturation(WX_SAT[kind]);
        float b = WX_BRIGHT[kind], a = WX_TINT_AMOUNT[kind], keep = (1 - a) * b;
        int t = WX_TINT[kind];
        m.postConcat(new android.graphics.ColorMatrix(new float[] {
            keep, 0, 0, 0, ((t >> 16) & 255) * a,
            0, keep, 0, 0, ((t >> 8) & 255) * a,
            0, 0, keep, 0, (t & 255) * a,
            0, 0, 0, 1, 0}));
        if (veilAmount > 0.002f) {
            float k2 = 1 - veilAmount;
            m.postConcat(new android.graphics.ColorMatrix(new float[] {k2, 0, 0, 0, 0, 0, k2, 0, 0, 0, 0, 0, k2, 0, 0, 0, 0, 0, 1, 0}));
        }
        gradedKey = key;
        return gradedFilter = new android.graphics.ColorMatrixColorFilter(m);
    }

    /** Fog in the valley; a grey sky for clouds, rain and storms; a pale one for snow. */
    private void drawWeatherVeils(Canvas c) {
        int kind = wxKind();
        if (kind == WX_CLEAR) return;
        if (wxVeilsFor != kind * 10000 + h) {
            wxVeilsFor = kind * 10000 + h;
            int top = kind == WX_SNOW ? 0x40E0E8F0 : kind == WX_FOG ? 0x30C8D0D8 : kind == WX_STORM ? 0x80404852 : 0x66505862;
            wxTop = new LinearGradient(0, 0, 0, h * 0.5f, top, top & 0x00FFFFFF, Shader.TileMode.CLAMP);
            wxBottom = kind == WX_FOG ? new LinearGradient(0, h * 0.42f, 0, h * 0.86f, 0x00C8D0D8, 0x9CC8D0D8, Shader.TileMode.CLAMP) : null;
        }
        fill.setColor(0xFF000000);
        fill.setAlpha(Math.round(255 * (1 - 0.62f * Ui.clamp(drawer.value))));
        fill.setShader(wxTop);
        c.drawRect(0, 0, w, h * 0.5f, fill);
        if (wxBottom != null) {
            fill.setShader(wxBottom);
            c.drawRect(0, h * 0.42f, w, h, fill);
        }
        fill.setShader(null);
        fill.setAlpha(255);
    }

    /** Moves the rain or the snow; true while there's something to draw (or to clear once). */
    private boolean tickWeather(float dt) {
        int kind = wxKind();
        if (kind != wxLastKind) {    // the weather changed (or the scene): the photo and its cut-out in the new light
            wxLastKind = kind;
            sky.invalidate();
            invalidateHero();
        }
        boolean want = (kind == WX_RAIN || kind == WX_STORM || kind == WX_SNOW) && drawer.value < 0.98f && w > 0;
        if (!want) {
            if (!wxShown) return false;
            wxShown = false;
            return true;    // one last frame, empty
        }
        boolean snow = kind == WX_SNOW;
        if (wxX == null) {
            int n = Ui.LEGACY && !HomeMode.FIRE ? 60 : 120;    // the older TVs' GPUs get fewer
            wxX = new float[n];
            wxY = new float[n];
            wxV = new float[n];
            wxLen = new float[n];
            wxLines = new float[n * 4];
            java.util.Random r = new java.util.Random(7);
            for (int i = 0; i < n; i++) {
                wxX[i] = r.nextFloat() * w;
                wxY[i] = r.nextFloat() * h;
                wxV[i] = r.nextFloat();      // 0-1: each drop's speed and size, scaled when drawn
                wxLen[i] = r.nextFloat() * 6.28f;
            }
        }
        wxTime += dt;
        for (int i = 0; i < wxX.length; i++) {
            float v = snow ? (50 + 70 * wxV[i]) * k : (1100 + 450 * wxV[i]) * k;
            wxY[i] += v * dt;
            wxX[i] += snow ? (float) Math.sin(wxTime * 0.9f + wxLen[i]) * 22 * k * dt : v * 0.16f * dt;
            if (wxY[i] > h + 40 * k) {
                wxY[i] = -40 * k;
                wxX[i] = ((wxX[i] * 7919 + 1543 * k) % (w * 1.15f)) - (snow ? 0 : 0.15f * w);
            }
            if (wxX[i] > w + 20 * k) wxX[i] -= w + 40 * k;
        }
        wxShown = true;
        return true;
    }

    private void drawWeather(Canvas c) {
        if (!wxShown || wxX == null) return;
        int kind = wxKind();
        float a = 1 - Ui.clamp(drawer.value);
        if (kind == WX_SNOW) {
            wxPaint.setStyle(Paint.Style.FILL);
            wxPaint.setColor(0xFFFFFFFF);
            for (int i = 0; i < wxX.length; i++) {
                wxPaint.setAlpha(Math.round((110 + 90 * wxV[i]) * a));
                c.drawCircle(wxX[i], wxY[i], (1.8f + 2.6f * wxV[i]) * k, wxPaint);
            }
            return;
        }
        wxPaint.setStyle(Paint.Style.STROKE);
        wxPaint.setStrokeWidth(1.6f * k);
        wxPaint.setColor(kind == WX_STORM ? 0xFFD8E0EA : 0xFFE8EEF4);
        wxPaint.setAlpha(Math.round((kind == WX_STORM ? 80 : 60) * a));
        for (int i = 0; i < wxX.length; i++) {
            float len = (26 + 22 * wxV[i]) * k;
            wxLines[i * 4] = wxX[i];
            wxLines[i * 4 + 1] = wxY[i];
            wxLines[i * 4 + 2] = wxX[i] - len * 0.16f;
            wxLines[i * 4 + 3] = wxY[i] - len;
        }
        c.drawLines(wxLines, wxPaint);
    }
}
