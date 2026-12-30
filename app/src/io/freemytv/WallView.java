package io.freemytv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The photo wall (Home Settings → Theme → Photo wall): a painted wall with five framed prints from the iCloud album,
 * the time painted on it, the weather in one sentence and the apps as words. The light on the wall is the room's: the
 * LED strip's own colour, the sun through a window when it shines, a flat light when it's cloudy.
 *  - OK on a photo opens it whole (← → go through the album);
 *  - "Light" turns the wall into the strip's remote: ← → colour, ↑ ↓ brightness, OK on or off, OK held for its panel.
 * HomeView hosts it and keeps what isn't drawn here: opening apps, All Apps, the LED panel, the messages.
 * The wall, its shadows and its light are one picture, made in the background when something changes; a frame only
 * draws that picture and the words. Measurements are in a 1920×1080 space (tools/preview_wall.py draws the same).
 */
final class WallView extends View {
    private static final float M = 96, PITCH = 56, PILL = 30, BASE = 984;
    private static final int PAINT = 0xFFA84634;
    /** The prints: x, y, width, height, white border included. */
    private static final float[][] SLOTS = {
        {650, 150, 370, 520}, {1070, 96, 500, 350}, {1070, 494, 300, 330}, {1418, 494, 406, 290}, {1618, 150, 206, 296}};
    private static final float BORDER = 18;
    /** Which slot chooses its photo first, and the shape it wants: 1 landscape, -1 portrait, 0 either. */
    private static final int[] ORDER = {0, 1, 3, 4, 2}, SHAPE = {-1, 1, 0, 1, -1};
    private static final String[] SCENES = {"day", "sunset", "dawn", "night"};   // without an album
    private static final long HOLD_MS = 500, FADE = 900, BROWSE = 260;
    /** One light value every 4 units; between two, a straight line. */
    private static final int CELL = 4, GW = 1920 / CELL + 2, GH = 1080 / CELL + 2;
    private static final float CLOCK_X = 60, CLOCK_Y = 130, CLOCK_W = 590, CLOCK_H = 690;
    private static final float SMALL = 92, BIG = 300, LIGHT_Y = 470;
    /** TalkBack's groups (HomeView uses 0 to 9). */
    static final int A_WORD = 10, A_PHOTO = 11, A_WEATHER = 12, A_OPEN = 13;

    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
        // Below the drawing: making a new wall must not make the focus stutter.
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        r.run();
    }, "wall"));

    private final HomeView home;
    private final HomeData data;
    private final Album album;
    private float k;

    // The finished wall, the one it replaces while it fades in, and what goes with it
    private static final class Wall {
        Bitmap lit, light, soft;
        String[] photos = new String[SLOTS.length];   // null: nothing hangs there
        String state;
    }
    private Wall wall, before;
    private long wallAt, checkedAt;
    private String making = "";
    private Bitmap clock;
    private String hours = "", minutes = "", sentence = "";
    private final Map<String, Float> shapes = new HashMap<>();   // only on the loader

    // Focus: a word of the bottom row, or a print
    private List<HomeApps.Item> words = new ArrayList<>();
    private float[] wordX = new float[0], wordW = new float[0];
    private boolean onPhotos;
    private int word, print;
    private final Spring pillX = new Spring(0.26f, 0.85f, 0), pillW = new Spring(0.26f, 0.85f, 0),
            pillOn = new Spring(0.2f, 1, 1), scroll = new Spring(0.35f, 0.95f, 0);
    private final Spring[] lift = new Spring[SLOTS.length];
    private boolean okDown, held, backDown, dirty = true;
    private float veil;     // All Apps over the wall: 0 to 1

    // A photo open
    private final Spring open = new Spring(0.32f, 0.95f, 0);
    private List<String> all = new ArrayList<>();
    private int at;
    private Bitmap photo, photoBefore;
    private long photoAt;
    private String photoDate = "", time = "";
    private int loading;

    // The strip's wall
    private final Spring lamp = new Spring(0.3f, 1, 0);
    private final Spring[] spots = new Spring[Lights.SWATCH_RGB.length];
    private int swatch, bright;
    private boolean lampOn;
    private String lampName = "", lampPercent = "", hint = "";
    private Bitmap spot, shadow;

    private final Paint image = new Paint(Paint.FILTER_BITMAP_FLAG), glow = new Paint(Paint.FILTER_BITMAP_FLAG),
            fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Paint text, big;
    private final ColorFilter[] tints = new ColorFilter[Lights.SWATCH_RGB.length];
    private final RectF rect = new RectF(), tmp = new RectF();
    private final Rect src = new Rect();

    private final Runnable hold = this::holding;

    private void holding() {
        boolean onLight = !onPhotos && word < words.size() && words.get(word).kind == HomeApps.LIGHTS;
        if (!okDown || open.target > 0 || (lamp.target == 0 && !onLight)) return;
        held = true;      // the release does nothing
        home.openLights();
    }

    WallView(Context c, HomeView home) {
        super(c);
        this.home = home;
        data = HomeData.get(c);
        album = Album.get(c);
        for (int i = 0; i < lift.length; i++) lift[i] = new Spring(0.28f, 0.8f, 0);
        for (int i = 0; i < spots.length; i++) {
            spots[i] = new Spring(0.34f, 0.85f, 0);
            tints[i] = new PorterDuffColorFilter(rgb(i), PorterDuff.Mode.SRC_IN);
        }
        // A lit print is brighter than the others: this makes it the picture you look at.
        float b = 1.3f;
        glow.setColorFilter(new ColorMatrixColorFilter(new ColorMatrix(
                new float[] {b, 0, 0, 0, 0, 0, b, 0, 0, 0, 0, 0, b, 0, 0, 0, 0, 0, 1, 0})));
        edge.setStyle(Paint.Style.STROKE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);   // read through HomeView's Spoken
    }

    private static int rgb(int swatch) {
        return Lights.SWATCH_RGB[swatch];
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        k = w / 1920f;
        text = Ui.text(Ui.ru ? Ui.semibold : Ui.wall, 50 * k, Color.WHITE);
        big = Ui.text(Ui.wallClock, 380 * k, Color.WHITE);   // its fixed-width 1 has a foot
        spot = spotImage();
        shadow = shadowImage();
        edge.setStrokeWidth(8 * k);
        dirty = true;
        setWords(words);
        minute();
        refresh();
    }

    // MARK: - What HomeView tells it

    /** Coming back to the home screen, new photos, new weather: is the wall still right? */
    void refresh() {
        checkedAt = 0;
        sentence = sentence(data.weather);
        invalidate();
    }

    /** Home pressed: the wall as it opens, on the first app. */
    void reset() {
        open.target = lamp.target = 0;
        onPhotos = false;
        word = 0;
        okDown = held = backDown = false;
        focus(false);
    }

    /** Memory is short and another app is on screen. */
    void trim() {
        wall = before = null;
        clock = photo = photoBefore = null;
        making = "";
        open.snap(0);
    }

    void setWords(List<HomeApps.Item> list) {
        String key = word < words.size() ? words.get(word).key : null;
        words = list;
        word = Math.max(0, Math.min(word, list.size() - 1));
        for (int i = 0; i < list.size(); i++) if (list.get(i).key.equals(key)) word = i;
        if (k == 0) return;
        text.setTextSize(50 * k);
        wordX = new float[list.size()];
        wordW = new float[list.size()];
        float x = M;
        for (int i = 0; i < wordX.length; i++) {
            wordX[i] = x;
            wordW[i] = text.measureText(list.get(i).label) / k;
            x += wordW[i] + PITCH;
        }
        focus(pillW.value == 0);
    }

    void veil(float v) {
        if (v == veil) return;
        veil = v;
        invalidate();
    }

    /** A new minute: the clock is painted again, in the light the wall has where it stands. */
    void minute() {
        long now = System.currentTimeMillis();
        time = Ui.clock(now);
        int colon = time.indexOf(':');
        hours = time.substring(0, colon);
        minutes = time.substring(colon + 1);
        sentence = sentence(data.weather);
        paintClock();
        invalidate();
    }

    private void paintClock() {
        if (k == 0) return;
        final String hh = hours, mm = minutes;
        final Wall on = wall;
        LOADER.execute(() -> {
            Bitmap b = Bitmap.createBitmap(Math.round(CLOCK_W * k), Math.round(CLOCK_H * k), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            c.translate(-CLOCK_X * k, -CLOCK_Y * k);
            Paint p = new Paint(big);
            if (on != null) {
                BitmapShader s = new BitmapShader(on.light, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix m = new Matrix();
                m.setScale(CELL * k, CELL * k);
                s.setLocalMatrix(m);
                p.setShader(s);
            }
            c.drawText(hh, (M - 8) * k, 440 * k, p);
            c.drawText(mm, (M - 8) * k, 790 * k, p);
            Bitmap done = Backdrop.gpu(b);
            post(() -> {
                if (!hh.equals(hours) || !mm.equals(minutes) || on != wall) return;   // a newer one is coming
                clock = done;
                invalidate();
            });
        });
    }

    /** "2°, rain around 20:40", else "2°, cloudy". */
    private static String sentence(HomeData.Weather w) {
        if (!Prefs.weather() || Double.isNaN(w.temp)) return "";
        String s = HomeData.rainText(w);
        if (s.isEmpty()) s = HomeData.condition(w.code, w.isDay);
        if (s.isEmpty()) return HomeData.degrees(w.temp);
        if (!Ui.de) s = s.substring(0, 1).toLowerCase(Ui.locale()) + s.substring(1);   // German nouns keep their capital
        return HomeData.degrees(w.temp) + ", " + s;
    }

    /** One step of the animations; true while something moves. Once a second when nothing does. */
    boolean frame(float dt, long up) {
        if (k == 0) return false;
        boolean moving = pillX.step(dt) | pillW.step(dt) | pillOn.step(dt) | scroll.step(dt) | open.step(dt) | lamp.step(dt);
        for (Spring s : lift) moving |= s.step(dt);
        for (Spring s : spots) moving |= s.step(dt);
        moving |= up - wallAt <= FADE || photoBefore != null || up - photoAt <= BROWSE;
        if (before != null && up - wallAt > FADE) before = null;
        if (photoBefore != null && up - photoAt > BROWSE) photoBefore = null;
        if (open.target == 0 && open.value < 0.002f) photo = photoBefore = null;
        // Under the strip's wall the room's light waits: made once, when it closes.
        if (up - checkedAt > 2000 && lamp.target == 0) {
            checkedAt = up;
            check();
        }
        if (moving || dirty) invalidate();
        dirty = false;
        return moving;
    }

    // MARK: - The picture of the wall

    /** What the light depends on, read on the UI thread; the picture is made from it in the background. */
    private static final class Room {
        boolean night, sun, strip;
        float sunX, sunPower, day = 1;
        int swatch, bright;
    }

    private void check() {
        Room r = new Room();
        long now = System.currentTimeMillis(), t = Shaders.timeOfDay(now, 0), min = 60_000L;
        HomeData.Weather w = data.weather;
        long rise = Shaders.timeOfDay(w.sunrise, 7 * 60 * min), set = Shaders.timeOfDay(w.sunset, 18 * 60 * min);
        r.night = t < rise || t >= set;
        // The sun moves by half-hours: a new picture each time, not one a minute.
        long half = t / (30 * min) * 30 * min;
        r.sun = !r.night && w.code >= 0 && w.code <= 2;
        r.sunX = (half - 10.4f * 3600_000L) / 3600_000f * 90;
        r.sunPower = Ui.clamp(Math.min(half + 30 * min - rise, set - half) / (75f * min));
        r.day = w.code >= 51 || w.code == 45 || w.code == 48 ? 0.78f : 0.9f;
        r.strip = Lights.configured() && Lights.on(getContext());
        r.swatch = Math.max(0, Lights.swatch(getContext()));
        r.bright = Lights.brightness(getContext());
        List<String> ready = Prefs.photos() ? album.ready() : new ArrayList<>();
        long turn = now / (Prefs.wallEvery() * min);
        String state = Config.BUILD + "/" + getWidth() + "/" + (r.night ? "night" : r.sun ? half : r.day) + "/" + (r.strip ? r.swatch * 1000 + r.bright : -1) + "/"
                + turn + "/" + ready.hashCode();
        if (state.equals(making)) return;
        making = state;
        final boolean bare = wall == null;
        LOADER.execute(() -> {
            if (bare) {   // a cold start: the last wall at once, right or not, from the disk
                Wall last = load();
                if (last != null) post(() -> { if (wall == null) hang(last); });
                if (last != null && last.state.equals(state)) return;
            }
            long from = SystemClock.uptimeMillis();
            try {
                Wall made = make(r, ready, turn, state);
                AppLog.w("wall: made in " + (SystemClock.uptimeMillis() - from) + " ms");
                post(() -> { if (state.equals(making)) hang(made); });
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                AppLog.w("wall: " + e);   // the wall in place stays; the next change tries again
            }
        });
    }

    private void hang(Wall w) {
        before = wall;
        wall = w;
        wallAt = SystemClock.uptimeMillis();
        if (onPhotos && w.photos[print] == null) onPhotos = false;
        focus(false);
        paintClock();
    }

    private File file(String name) {
        return new File(new File(getContext().getCacheDir(), "wall"), name);
    }

    /** Keeps the finished wall; its description goes last, so half a wall is never read back. */
    private void save(Wall w, Bitmap lit) {
        //noinspection ResultOfMethodCallIgnored
        file("about").delete();
        //noinspection ResultOfMethodCallIgnored
        file("about").getParentFile().mkdirs();
        StringBuilder about = new StringBuilder(w.state);
        for (String p : w.photos) about.append('\n').append(p == null ? "-" : p);
        try (FileOutputStream a = new FileOutputStream(file("lit.jpg")); FileOutputStream b = new FileOutputStream(file("light.png"))) {
            if (!lit.compress(Bitmap.CompressFormat.JPEG, 93, a) || !w.light.compress(Bitmap.CompressFormat.PNG, 100, b)) return;
        } catch (IOException e) {
            AppLog.w("wall: not kept: " + e.getMessage());
            return;
        }
        try (FileOutputStream c = new FileOutputStream(file("about"))) {
            c.write(about.toString().getBytes("UTF-8"));
        } catch (IOException e) {
            AppLog.w("wall: not kept: " + e.getMessage());
        }
    }

    private Wall load() {
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(file("about")), "UTF-8"))) {
            Wall w = new Wall();
            w.state = in.readLine();
            for (int i = 0; i < SLOTS.length; i++) {
                String p = in.readLine();
                if (p != null && !p.equals("-") && album.file(p).exists()) w.photos[i] = p;
            }
            Bitmap lit = BitmapFactory.decodeFile(file("lit.jpg").getPath());
            w.light = BitmapFactory.decodeFile(file("light.png").getPath());
            if (w.state == null || lit == null || w.light == null || lit.getWidth() != Math.round(1920 * k)) return null;
            finish(w, lit);
            return w;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return null;   // the first time, or a cleared cache
        }
    }

    private static void finish(Wall w, Bitmap lit) {
        // Tiny, then drawn over the screen with filtering: the wall out of focus, behind an open photo.
        Bitmap mid = Bitmap.createScaledBitmap(lit, 96, 54, true);
        w.soft = Bitmap.createScaledBitmap(mid, 32, 18, true);
        mid.recycle();
        w.lit = Backdrop.gpu(lit);
    }

    /**
     * The photo for each slot (its index, -1 = none left), starting at `start` in the album and going round: a print
     * takes the next photo of its own shape, so faces aren't cut, else the next one there is.
     */
    static int[] choose(float[] shapes, int start) {
        int n = shapes.length;
        int[] out = {-1, -1, -1, -1, -1};
        boolean[] used = new boolean[n];
        for (int slot : ORDER) {
            int pick = -1;
            for (int i = 0; i < n && pick < 0; i++) {
                int j = (int) (((long) start + i) % n);
                if (!used[j] && (SHAPE[slot] == 0 || (shapes[j] >= 1) == (SHAPE[slot] > 0))) pick = j;
            }
            for (int i = 0; i < n && pick < 0; i++) {
                int j = (int) (((long) start + i) % n);
                if (!used[j]) pick = j;
            }
            if (pick < 0) break;
            used[pick] = true;
            out[slot] = pick;
        }
        return out;
    }

    private Wall make(Room r, List<String> ready, long turn, String state) throws IOException {
        int w = Math.round(1920 * k), h = Math.round(1080 * k);
        Wall out = new Wall();
        out.state = state;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(k, k);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawColor(PAINT);
        Bitmap grain = grain();
        c.drawBitmap(grain, null, new RectF(0, 0, 1920, 1080), p);
        grain.recycle();

        float[] forms = new float[ready.size()];
        for (int i = 0; i < forms.length; i++) forms[i] = shape(ready.get(i));
        int[] pick = choose(forms, forms.length == 0 ? 0 : (int) (turn * SLOTS.length % forms.length));
        // The shadows fall away from the light: down from the strip or the lamp, aside from the sun.
        boolean sun = r.sun;
        Paint dark = new Paint(Paint.ANTI_ALIAS_FLAG);
        dark.setColor(Ui.alpha(0xFF000000, sun ? 0.6f : 0.55f));
        dark.setMaskFilter(new BlurMaskFilter((sun ? 20 : 34) * k, BlurMaskFilter.Blur.NORMAL));
        for (int i = 0; i < SLOTS.length; i++) {
            Bitmap ph;
            float[] s = SLOTS[i];
            if (ready.isEmpty()) {
                if (i >= SCENES.length) continue;
                BitmapFactory.Options half = new BitmapFactory.Options();
                half.inSampleSize = 2;
                try (InputStream in = getContext().getAssets().open("scenes/" + SCENES[i] + ".jpg")) {
                    ph = BitmapFactory.decodeStream(in, null, half);
                }
            } else {
                if (pick[i] < 0) continue;
                ph = album.fit(ready.get(pick[i]), Math.round(s[2] * k), Math.round(s[3] * k));
                if (ph != null) out.photos[i] = ready.get(pick[i]);
            }
            if (ph == null) continue;
            RectF f = new RectF(s[0], s[1], s[0] + s[2], s[1] + s[3]);
            c.save();
            c.translate(sun ? 26 : 0, sun ? 30 : 34);
            c.drawRect(f, dark);
            c.restore();
            p.setColor(0xFFFAFAF8);
            c.drawRect(f, p);
            f.inset(BORDER, BORDER);
            c.drawBitmap(ph, crop(ph, f.width() / f.height()), f, p);
            ph.recycle();
        }

        float[][] light = light(r);
        shine(b, light);
        out.light = lightImage(light);
        save(out, b);
        finish(out, b);
        return out;
    }

    /** Width over height; read once per photo. */
    private float shape(String guid) {
        Float known = shapes.get(guid);
        if (known != null) return known;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(album.file(guid).getPath(), o);
        float f = o.outHeight <= 0 ? 1 : (float) o.outWidth / o.outHeight;
        shapes.put(guid, f);
        return f;
    }

    /** The part of the photo that fills a print; what goes comes more from the bottom: faces are in the upper part. */
    private static Rect crop(Bitmap b, float form) {
        int w = Math.min(b.getWidth(), Math.round(b.getHeight() * form)), h = Math.min(b.getHeight(), Math.round(w / form));
        int x = (b.getWidth() - w) / 2, y = Math.round((b.getHeight() - h) * 0.35f);
        return new Rect(x, y, x + w, y + h);
    }

    /** Plaster: soft, barely darker spots. */
    private static Bitmap grain() {
        int w = 160, h = 90;
        int[] px = new int[w * h];
        Random r = new Random(4);
        for (int i = 0; i < px.length; i++) px[i] = r.nextInt(16) << 24;
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    /** How much red, green and blue light falls on each point of the wall (1 = the paint's own colour). */
    private float[][] light(Room r) {
        float[][] l = new float[3][GW * GH];
        float[] sun = r.sun ? window(r.sunX) : null;
        int c = rgb(r.swatch);
        float[] tone = r.strip ? new float[] {Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f} : new float[] {1, 0.85f, 0.66f};
        // By day the strip is only a hint of colour at the edges; with it off, an evening lamp above the wall.
        float power = r.strip ? (0.35f + 0.65f * r.bright / 100) * (r.night ? 1 : 0.35f) : r.night ? 0.3f : 0;
        for (int gy = 0; gy < GH; gy++) {
            float y = gy * CELL;
            float top = (float) Math.exp(-y / 330) * 1.25f, bottom = (float) Math.exp(-Math.max(0, 1080 - y) / 120) * 0.25f;
            for (int gx = 0; gx < GW; gx++) {
                float x = gx * CELL;
                float side = (float) Math.exp(-Math.max(0, Math.min(x, 1920 - x)) / 230) * 0.55f;
                float g = (r.strip ? top + side + bottom : top) * power;
                int i = gy * GW + gx;
                float red, green, blue;
                if (r.night) {
                    red = green = blue = r.strip ? 0.5f : 0.58f;
                } else if (sun != null) {
                    float s = sun[i] * r.sunPower;
                    red = 0.70f + s * 0.50f;
                    green = 0.71f + s * (0.36f + 0.08f * r.sunPower);   // lower sun, warmer light
                    blue = 0.76f + s * (0.12f + 0.18f * r.sunPower);
                } else {
                    float fall = r.day * (1.04f - 0.16f * y / 1080);
                    red = fall * 0.97f;
                    green = fall * 0.99f;
                    blue = fall * 1.02f;
                }
                l[0][i] = red + g * tone[0];
                l[1][i] = green + g * tone[1];
                l[2][i] = blue + g * tone[2];
            }
        }
        return l;
    }

    /** The sun through a window: nine panes on the wall, soft at the edges, moving with the day. */
    private static float[] window(float shift) {
        Bitmap b = Bitmap.createBitmap(GW, GH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(1f / CELL, 1f / CELL);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setMaskFilter(new BlurMaskFilter(3.5f, BlurMaskFilter.Blur.NORMAL));   // in the small picture's pixels
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                float x = 640 + i * 400 - j * 150 + shift, y = -190 + j * 400 + i * 92;
                Path pane = new Path();
                pane.moveTo(x, y);
                pane.lineTo(x + 350, y + 80);
                pane.lineTo(x + 215, y + 440);
                pane.lineTo(x - 135, y + 360);
                pane.close();
                c.drawPath(pane, p);
            }
        }
        int[] px = new int[GW * GH];
        b.getPixels(px, 0, GW, 0, 0, GW, GH);
        b.recycle();
        float[] out = new float[px.length];
        for (int i = 0; i < px.length; i++) out[i] = (px[i] >>> 24) / 255f;
        return out;
    }

    /** The picture times the light, with a grain of noise: a slow gradient would show bands on a TV. */
    private void shine(Bitmap b, float[][] light) {
        int w = b.getWidth(), h = b.getHeight(), seed = 0x2545F491;
        int[] row = new int[w], cell = new int[w];
        float[] part = new float[w], line = new float[GW * 3];
        for (int x = 0; x < w; x++) {
            float g = x / k / CELL;
            cell[x] = (int) g;
            part[x] = g - cell[x];
        }
        for (int y = 0; y < h; y++) {
            float g = y / k / CELL;
            int at = (int) g * GW;
            g -= (int) g;
            for (int ch = 0; ch < 3; ch++) {
                float[] l = light[ch];
                for (int i = 0; i < GW; i++) line[ch * GW + i] = l[at + i] + (l[at + GW + i] - l[at + i]) * g;
            }
            b.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                seed ^= seed << 13;
                seed ^= seed >>> 17;
                seed ^= seed << 5;
                float noise = (seed & 255) / 256f, f = part[x];
                int i = cell[x], px = row[x];
                float r = line[i] + (line[i + 1] - line[i]) * f;
                float gr = line[GW + i] + (line[GW + i + 1] - line[GW + i]) * f;
                float bl = line[2 * GW + i] + (line[2 * GW + i + 1] - line[2 * GW + i]) * f;
                int red = Math.min(255, (int) ((px >> 16 & 255) * r + noise));
                int green = Math.min(255, (int) ((px >> 8 & 255) * gr + noise));
                int blue = Math.min(255, (int) ((px & 255) * bl + noise));
                row[x] = 0xFF000000 | red << 16 | green << 8 | blue;
            }
            b.setPixels(row, 0, w, 0, y, w, 1);
        }
    }

    /** The light itself, as white paint shows it: the clock is painted with it. */
    private static Bitmap lightImage(float[][] l) {
        int[] px = new int[GW * GH];
        for (int i = 0; i < px.length; i++) {
            px[i] = Color.rgb(Math.min(255, (int) (l[0][i] * 255)), Math.min(255, (int) (l[1][i] * 255)), Math.min(255, (int) (l[2][i] * 255)));
        }
        return Bitmap.createBitmap(px, GW, GH, Bitmap.Config.ARGB_8888);
    }

    /** A round light on a wall, in white: a soft-edged disc of radius 100 in its halo. */
    private static Bitmap spotImage() {
        int n = 512;
        int[] px = new int[n * n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                float d = (float) Math.hypot(x - 255.5f, y - 255.5f) / 100;
                double disc = 1 / (1 + Math.exp((d - 1) / 0.08)), halo = Math.exp(-(d / 1.3) * (d / 1.3));
                px[y * n + x] = Math.min(255, (int) (255 * (0.82 * disc + 0.18 * halo))) << 24 | 0xFFFFFF;
            }
        }
        return Backdrop.gpu(Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888));
    }

    /** The shadow of a lifted print: a blurred square of 128 in 256, stretched to the print. */
    private static Bitmap shadowImage() {
        Bitmap b = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888);
        Paint p = new Paint();
        p.setColor(0xB0000000);
        p.setMaskFilter(new BlurMaskFilter(30, BlurMaskFilter.Blur.NORMAL));
        new Canvas(b).drawRect(32, 32, 224, 224, p);
        return Backdrop.gpu(b);
    }

    // MARK: - Drawing

    @Override protected void onDraw(Canvas c) {
        if (k == 0) return;
        long up = SystemClock.uptimeMillis();
        int w = getWidth(), h = getHeight();
        rect.set(0, 0, w, h);
        float in = Ui.clamp((up - wallAt) / (float) FADE);
        if (wall == null || (before == null && in < 1)) c.drawColor(0xFF54231A);   // a cold start: the bare wall
        if (before != null) {
            image.setAlpha(255);
            c.drawBitmap(before.lit, null, rect, image);
        }
        if (wall != null) {
            image.setAlpha(Math.round(255 * in));
            c.drawBitmap(wall.lit, null, rect, image);
            image.setAlpha(255);
            for (int i = 0; i < SLOTS.length; i++) if (lift[i].value > 0.004f) drawLifted(c, i);
        }
        if (clock != null) c.drawBitmap(clock, CLOCK_X * k, CLOCK_Y * k, image);
        text.setColor(Color.WHITE);
        text.setTextSize(50 * k);
        c.drawText(sentence, M * k, 126 * k, text);
        drawWords(c);
        float back = Math.max(veil, Ui.clamp(open.value));
        if (back > 0.002f) drawSoft(c, back);
        if (open.value > 0.002f) drawPhoto(c, up);
        if (lamp.value > 0.002f) drawLamp(c, Ui.clamp(lamp.value));
    }

    private void drawSoft(Canvas c, float alpha) {
        if (wall != null) {
            image.setAlpha(Math.round(255 * alpha));
            rect.set(0, 0, getWidth(), getHeight());
            c.drawBitmap(wall.soft, null, rect, image);
            image.setAlpha(255);
        }
        c.drawColor(Ui.alpha(0xFF000000, (wall == null ? 0.8f : 0.45f) * alpha));
    }

    private void drawShadow(Canvas c, RectF r, float alpha) {
        float dx = r.width() / 6, dy = r.height() / 6;
        tmp.set(r.left - dx, r.top - dy + 26 * k, r.right + dx, r.bottom + dy + 26 * k);
        image.setAlpha(Math.round(255 * alpha));
        c.drawBitmap(shadow, null, tmp, image);
        image.setAlpha(255);
    }

    /** The focused print comes off the wall: larger, better lit, with a white edge. */
    private void drawLifted(Canvas c, int i) {
        float[] s = SLOTS[i];
        float f = lift[i].value, a = Ui.clamp(f), grow = 0.07f * f;
        src.set(Math.round(s[0] * k), Math.round(s[1] * k), Math.round((s[0] + s[2]) * k), Math.round((s[1] + s[3]) * k));
        rect.set(src);
        rect.inset(-rect.width() * grow / 2, -rect.height() * grow / 2);
        drawShadow(c, rect, a);
        c.drawBitmap(wall.lit, src, rect, image);
        glow.setAlpha(Math.round(255 * a));
        c.drawBitmap(wall.lit, src, rect, glow);
        edge.setColor(Ui.alpha(0xFFFFFFFF, a));
        c.drawRect(rect, edge);
    }

    private void drawWords(Canvas c) {
        if (words.isEmpty()) return;
        c.save();
        c.translate(-scroll.value * k, 0);
        for (int i = 0; i < wordX.length; i++) c.drawText(words.get(i).label, wordX[i] * k, BASE * k, text);
        float a = Ui.clamp(pillOn.value);
        if (a > 0.004f) {
            fill.setColor(Ui.alpha(0xFFFFFFFF, a));
            rect.set((pillX.value - PILL) * k, 920 * k, (pillX.value + pillW.value + PILL) * k, 1010 * k);
            c.drawRoundRect(rect, 45 * k, 45 * k, fill);
            c.clipRect(rect);
            text.setColor(blend(Color.WHITE, 0xFF8F3626, a));
            for (int i = 0; i < wordX.length; i++) c.drawText(words.get(i).label, wordX[i] * k, BASE * k, text);
        }
        c.restore();
    }

    private void drawPhoto(Canvas c, long up) {
        float v = Ui.clamp(open.value), in = photo == null ? 0 : Ui.clamp((up - photoAt) / (float) BROWSE);
        if (photoBefore != null) drawPrint(c, photoBefore, v * (1 - in), 1);
        if (photo != null) drawPrint(c, photo, v * in, 0.94f + 0.06f * Math.min(v, in));
        text.setColor(Ui.alpha(0xFFFFFFFF, v));
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTextSize(96 * k);
        c.drawText(time, (1920 - M) * k, 170 * k, text);
        text.setTextSize(40 * k);
        c.drawText(photoDate, (1920 - M) * k, BASE * k, text);
        text.setTextAlign(Paint.Align.LEFT);
    }

    /** Whole, on white paper, in the 1400 × 850 on the left. */
    private void drawPrint(Canvas c, Bitmap b, float alpha, float scale) {
        if (alpha <= 0.004f) return;
        float s = Math.min(1340f / b.getWidth(), 790f / b.getHeight()) * scale;
        float hw = (b.getWidth() * s / 2 + 30) * k, hh = (b.getHeight() * s / 2 + 30) * k;
        rect.set(796 * k - hw, 505 * k - hh, 796 * k + hw, 505 * k + hh);
        drawShadow(c, rect, alpha);
        fill.setColor(Ui.alpha(0xFFFAFAF8, alpha));
        c.drawRect(rect, fill);
        rect.inset(30 * k, 30 * k);
        image.setAlpha(Math.round(255 * alpha));
        c.drawBitmap(b, null, rect, image);
        image.setAlpha(255);
    }

    private void drawLamp(Canvas c, float a) {
        c.drawColor(Ui.alpha(0xFF0A0A0A, a));
        float x = M, power = lampOn ? 0.35f + 0.65f * bright / 100 : 0.2f;
        for (int i = 0; i < spots.length; i++) {
            float s = Ui.clamp(spots[i].value), r = SMALL + (BIG - SMALL) * s, cx = x + r;
            float half = r * 2.56f * k;   // the image's half side, for a disc of r
            rect.set(cx * k - half, LIGHT_Y * k - half, cx * k + half, LIGHT_Y * k + half);
            glow(c, i, a * power);
            if (i == swatch && s > 0.3f) {
                int rgb = rgb(i);
                boolean pale = lampOn && bright >= 30 && Color.red(rgb) * 0.3f + Color.green(rgb) * 0.59f + Color.blue(rgb) * 0.11f > 140;
                text.setColor(Ui.alpha(pale ? 0xFF1C1512 : 0xFFFFFFFF, a * (s - 0.3f) / 0.7f));
                text.setTextAlign(Paint.Align.CENTER);
                fit(lampName, 120, BIG * 1.6f);
                c.drawText(lampName, cx * k, 490 * k, text);
                text.setTextSize(60 * k);
                c.drawText(lampPercent, cx * k, 575 * k, text);
                text.setTextAlign(Paint.Align.LEFT);
            }
            float next = i + 1 < spots.length ? Ui.clamp(spots[i + 1].value) : 0;
            x += 2 * r + 16 + 60 * Math.max(s, next);
        }
        text.setColor(Ui.alpha(0xFFFFFFFF, a));
        fit(hint, 42, 1920 - 2 * M);
        c.drawText(hint, M * k, BASE * k, text);
    }

    private void glow(Canvas c, int i, float alpha) {
        image.setColorFilter(tints[i]);
        image.setAlpha(Math.round(255 * alpha));
        c.drawBitmap(spot, null, rect, image);
        image.setColorFilter(null);
        image.setAlpha(255);
    }

    /** The text's size, smaller when it wouldn't fit. */
    private void fit(String s, float size, float width) {
        text.setTextSize(size * k);
        float w = text.measureText(s);
        if (w > width * k) text.setTextSize(size * k * width * k / w);
    }

    private static int blend(int a, int b, float f) {
        return Color.rgb(Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * f),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * f),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f));
    }

    // MARK: - The remote

    boolean onKey(int code, boolean down, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: if (down) move(-1, 0); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (down) move(1, 0); break;
            case KeyEvent.KEYCODE_DPAD_UP: if (down) move(0, -1); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (down) move(0, 1); break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                // On release, and only if the press happened here (HomeView.onKey does the same).
                removeCallbacks(hold);
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        okDown = true;
                        held = false;
                    }
                    if (okDown && !held) {   // a timer or the remote's own long press, whichever comes first
                        if (e.isLongPress()) holding();
                        else postDelayed(hold, Math.max(0, HOLD_MS - (e.getEventTime() - e.getDownTime())));
                    }
                } else {
                    if (okDown && !held && !e.isCanceled() && home.keyClick()) activate();
                    okDown = held = false;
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
        if (down) {
            okDown = false;   // another key while OK is held: neither a press nor a hold
            removeCallbacks(hold);
        }
        return true;
    }

    private void back() {
        if (open.target > 0) open.target = 0;
        else if (lamp.target > 0) lamp.target = 0;
        else if (onPhotos) onPhotos = false;
        else return;
        focus(false);
        home.click.move();
    }

    private void move(int dx, int dy) {
        if (open.target > 0) {
            if (dx == 0 || all.size() < 2) return;
            show(at + dx);
        } else if (lamp.target > 0) {
            if (dx != 0) {
                int next = Math.max(0, Math.min(spots.length - 1, swatch + dx));
                if (next == swatch) return;
                Lights.setSwatch(getContext(), next, home.lightsError);
            } else {
                int next = Math.max(10, Math.min(100, (bright + 5) / 10 * 10 - 10 * dy));
                if (next == bright && lampOn) return;
                Lights.setBrightness(getContext(), next, home.lightsError);
            }
            readLamp(false);
        } else if (onPhotos) {
            int next = next(print, dx, dy, hung());
            if (next >= 0) print = next;
            else if (dy > 0) onPhotos = false;
            else return;
        } else if (dx != 0) {
            int next = Math.max(0, Math.min(words.size() - 1, word + dx));
            if (next == word) return;
            word = next;
        } else if (dy < 0) {
            int next = above(word < wordX.length ? wordX[word] + wordW[word] / 2 - scroll.target : 960, hung());
            if (next < 0) return;
            print = next;
            onPhotos = true;
        } else {
            return;
        }
        focus(false);
        home.click.move();
    }

    /** The prints with a photo of the album: without an album the wall shows landscapes, only there to be seen. */
    private boolean[] hung() {
        boolean[] on = new boolean[SLOTS.length];
        for (int i = 0; i < on.length; i++) on[i] = wall != null && wall.photos[i] != null;
        return on;
    }

    /** The print in that direction: the nearest one more ahead than aside, or -1. */
    static int next(int from, int dx, int dy, boolean[] on) {
        int best = -1;
        float least = Float.MAX_VALUE;
        for (int i = 0; i < SLOTS.length; i++) {
            if (i == from || !on[i]) continue;
            float x = center(i, 0) - center(from, 0), y = center(i, 1) - center(from, 1);
            float ahead = x * dx + y * dy, aside = Math.abs(x * dy) + Math.abs(y * dx);
            if (ahead <= 0 || aside > ahead || ahead + 2 * aside >= least) continue;
            least = ahead + 2 * aside;
            best = i;
        }
        return best;
    }

    /** ↑ from the words: the nearest print over that point. */
    static int above(float x, boolean[] on) {
        int best = -1;
        float least = Float.MAX_VALUE;
        for (int i = 0; i < SLOTS.length; i++) {
            float d = Math.abs(center(i, 0) - x) * 2 + BASE - center(i, 1);
            if (!on[i] || d >= least) continue;
            least = d;
            best = i;
        }
        return best;
    }

    private static float center(int slot, int axis) {
        return SLOTS[slot][axis] + SLOTS[slot][axis + 2] / 2;
    }

    /** OK (TalkBack's click too). */
    void activate() {
        if (open.target > 0) {
            back();
        } else if (lamp.target > 0) {
            Lights.toggle(getContext(), home.lightsError);
            home.click.open();
            readLamp(false);
            focus(false);
        } else if (onPhotos) {
            if (wall == null || wall.photos[print] == null) return;
            home.click.open();
            all = album.ready();
            open.target = 1;
            show(Math.max(0, all.indexOf(wall.photos[print])));
            focus(false);
        } else if (word < words.size()) {
            HomeApps.Item it = words.get(word);
            home.click.open();
            if (it.kind == HomeApps.LIGHTS) {
                readLamp(true);
                lamp.target = 1;
                focus(false);
                return;
            }
            float x = (wordX[word] - scroll.value) * k;
            rect.set(x - PILL * k, 920 * k, x + (wordW[word] + PILL) * k, 1010 * k);
            home.open(it, new RectF(rect));
        }
    }

    /** Opens the album's photo number `n`, once decoded. */
    private void show(int n) {
        if (all.isEmpty()) return;
        at = Math.floorMod(n, all.size());
        final String guid = all.get(at);
        final int id = ++loading;
        long taken = album.takenAt(guid);
        final String date = taken <= 0 ? "" : DateFormat.getDateInstance(DateFormat.LONG, Ui.locale()).format(new Date(taken));
        LOADER.execute(() -> {
            if (id != loading) return;   // moved on: ← → pressed quickly
            Bitmap b = album.fit(guid, Math.round(1340 * k), Math.round(790 * k));
            if (b == null) return;
            final Bitmap ready = Backdrop.gpu(b);
            post(() -> {
                if (id != loading || open.target == 0) return;
                photoBefore = photo;
                photo = ready;
                photoDate = date;
                photoAt = SystemClock.uptimeMillis();
                home.wallMoved();
            });
        });
    }

    /** The strip as it is now, for its wall. */
    private void readLamp(boolean snap) {
        Context c = getContext();
        swatch = Math.max(0, Lights.swatch(c));   // the evening's own amber is nearest to the warm white
        bright = Lights.brightness(c);
        lampOn = Lights.on(c);
        lampName = Lights.swatchName(swatch);
        lampPercent = lampOn ? bright + " %" : Ui.tr("Desligada", "Turned off", "Apagada");
        hint = Ui.tr("Cima e baixo: brilho", "Up and down: brightness", "Arriba y abajo: brillo") + "     "
                + Ui.tr("Lados: cor", "Left and right: colour", "Lados: color") + "     "
                + (lampOn ? Ui.tr("OK: apagar", "OK: turn off", "OK: apagar") : Ui.tr("OK: acender", "OK: turn on", "OK: encender")) + "     "
                + Ui.tr("Segurar OK: ambientes", "Hold OK: moods", "Mantener OK: ambientes");
        for (int i = 0; i < spots.length; i++) {
            spots[i].target = i == swatch ? 1 : 0;
            if (snap) spots[i].snap(spots[i].target);
        }
    }

    /** Sends the springs where the focus is now. */
    private void focus(boolean snap) {
        for (int i = 0; i < lift.length; i++) lift[i].target = onPhotos && i == print ? 1 : 0;
        pillOn.target = onPhotos ? 0 : 1;
        if (word < wordX.length) {
            pillX.target = wordX[word];
            pillW.target = wordW[word];
            // The row slides just enough to keep the word on screen; the last ones never leave a hole after them.
            int last = wordX.length - 1;
            float most = Math.max(0, wordX[last] + wordW[last] + M - 1920);
            float from = scroll.target;
            from = Math.min(from, wordX[word] - M);
            from = Math.max(from, wordX[word] + wordW[word] + M - 1920);
            scroll.target = Math.max(0, Math.min(most, from));
        }
        if (snap) for (Spring s : new Spring[] {pillX, pillW, pillOn, scroll}) s.snap(s.target);
        dirty = true;
        home.wallMoved();
    }

    // MARK: - TalkBack (HomeView's Spoken asks)

    private static int id(int group, int i) {
        return group * 1000 + i + 1;
    }

    void a11yItems(List<Integer> out) {
        if (open.target > 0 || lamp.target > 0) {
            out.add(id(A_OPEN, 0));
            return;
        }
        if (!sentence.isEmpty()) out.add(id(A_WEATHER, 0));
        boolean[] on = hung();
        for (int i = 0; i < on.length; i++) if (on[i]) out.add(id(A_PHOTO, i));
        for (int i = 0; i < words.size(); i++) out.add(id(A_WORD, i));
    }

    String a11yText(int id) {
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        if (group == A_WEATHER) return time + ". " + home.weatherText();
        if (group == A_PHOTO) return Ui.tr("Foto ", "Photo ", "Foto ") + (i + 1);
        if (group == A_WORD) return i < words.size() ? words.get(i).label : "";
        if (group != A_OPEN) return "";
        return lamp.target > 0 ? lampName + ", " + lampPercent + ". " + hint
                : Ui.tr("Foto ", "Photo ", "Foto ") + (at + 1) + Ui.tr(" de ", " of ") + all.size() + ". " + photoDate;
    }

    boolean a11yBounds(int id, Rect out) {
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        if (group == A_WEATHER) {
            rect.set(M * k, 70 * k, 640 * k, 800 * k);
        } else if (group == A_PHOTO && i < SLOTS.length) {
            float[] s = SLOTS[i];
            rect.set(s[0] * k, s[1] * k, (s[0] + s[2]) * k, (s[1] + s[3]) * k);
        } else if (group == A_WORD && i < wordX.length) {
            float x = wordX[i] - scroll.target;
            rect.set(x * k, 920 * k, (x + wordW[i]) * k, 1010 * k);
            // Off screen: a thin strip at that edge, so TalkBack's arrows still reach it.
            if (rect.left >= getWidth() - 24 * k) rect.set(getWidth() - 24 * k, rect.top, getWidth(), rect.bottom);
            else if (rect.right <= 24 * k) rect.set(0, rect.top, 24 * k, rect.bottom);
        } else if (group == A_OPEN) {
            rect.set(0, 0, getWidth(), getHeight());
        } else {
            return false;
        }
        rect.round(out);
        return true;
    }

    int a11yFocused() {
        if (open.target > 0 || lamp.target > 0) return id(A_OPEN, 0);
        return onPhotos ? id(A_PHOTO, print) : words.isEmpty() ? -1 : id(A_WORD, word);
    }

    void a11yFocus(int id) {
        int group = (id - 1) / 1000, i = (id - 1) % 1000;
        if (open.target > 0 || lamp.target > 0) return;
        if (group == A_PHOTO && i < SLOTS.length && hung()[i]) {
            onPhotos = true;
            print = i;
        } else if (group == A_WORD && i < words.size()) {
            onPhotos = false;
            word = i;
        } else {
            return;
        }
        focus(false);
        home.click.move();
    }
}
