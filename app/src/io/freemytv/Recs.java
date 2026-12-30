package io.freemytv;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Home screen picks ("This morning / afternoon / tonight"): what's trending this week plus recent releases, only from
 * the streaming apps installed on the TV (Netflix, Prime Video, Disney+, Max, Apple TV, Hulu, Paramount+, Peacock,
 * Globoplay...), via TMDB (an open movie database that knows what streams where in each country). Three per hour.
 * "Watch" opens the service's app.
 *
 * Each person uses their own free TMDB key (config.properties "tmdb_key", built into the app). It never goes to the log.
 * The family edition is a public download, so it has no key: it reads the picks a workflow publishes (fetchFeed).
 */
final class Recs {
    static final class Pick {
        int id;
        String kind;            // "movie" or "tv"
        String title, backdrop, meta = "", app, pkg;
        String label;           // the caption's small line; null = the time of day ("TONIGHT")
        double rating;          // TMDB's average (0 to 10), 0 = too few votes to mean anything
        int fresh;              // 1 = out in the last 30 days, 2 = a new season in the last 30 days
        boolean detailed;
        String trailer = "";    // YouTube id, when the published picks came with one
    }

    interface Listener { void onRecs(); }

    private static final String API = "https://api.themoviedb.org/3";
    private static final String IMAGES = "https://image.tmdb.org/t/p/original";
    private static final long LIST_EVERY = 6 * 3600_000L;
    /** Bump when what is saved for each title changes (the saved list is discarded and fetched again). */
    private static final int CACHE_VERSION = 5;
    private static final int MANHA = 0, TARDE = 1, NOITE = 2;
    static final String[] PERIOD_LABEL = {"PARA ESTA MANHÃ", "PARA ESTA TARDE", "PARA ESTA NOITE"};
    static final String[] PERIOD_LABEL_RU = {"ЭТИМ УТРОМ", "СЕГОДНЯ ДНЁМ", "СЕГОДНЯ ВЕЧЕРОМ"};
    static final String[] PERIOD_LABEL_EN = {"THIS MORNING", "THIS AFTERNOON", "TONIGHT"};
    static final String[] PERIOD_LABEL_ES = {"PARA ESTA MAÑANA", "PARA ESTA TARDE", "PARA ESTA NOCHE"};
    static final String[] PERIOD_LABEL_DE = {"HEUTE MORGEN", "HEUTE NACHMITTAG", "HEUTE ABEND"};
    static final String[] PERIOD_LABEL_FR = {"CE MATIN", "CET APRÈS-MIDI", "CE SOIR"};
    /** Service name on TMDB (part of the name, lowercase) → TV app (HomeApps key, package). */
    private static final String[][] SERVICES = {
        // TMDB's provider name (lower case, contained), our key, the app's packages (Google TV | Fire TV | other).
        {"netflix", "netflix", "com.netflix.ninja"},
        {"prime video", "prime", "com.amazon.amazonvideo.livingroom|com.amazon.firebat|com.amazon.avod.thirdpartyclient"},
        {"disney", "disney", "com.disney.disneyplus"},
        {"hulu", "hulu", "com.hulu.livingroomplus"},
        {"paramount", "paramount", "com.cbs.ott"},
        {"peacock", "peacock", "com.peacocktv.peacockandroid"},
        {"globoplay", "globoplay", "com.globo.globotv"},
        {"max", "max", "com.wbd.stream"},
        {"apple tv", "appletv", "com.apple.atve.androidtv.appletv|com.apple.atve.amazon.appletv"},
        {"canal+", "canal", "com.canal.android.canal|com.canal.android.canalplus"},
        {"tf1", "tf1", "fr.tf1.mytf1|fr.tf1.mytf1.tv"},
    };
    private static final Map<String, String> SERVICE_NAME = new HashMap<>();
    static {
        SERVICE_NAME.put("netflix", "Netflix");
        SERVICE_NAME.put("prime", "Prime Video");
        SERVICE_NAME.put("disney", "Disney+");
        SERVICE_NAME.put("hulu", "Hulu");
        SERVICE_NAME.put("paramount", "Paramount+");
        SERVICE_NAME.put("peacock", "Peacock");
        SERVICE_NAME.put("globoplay", "Globoplay");
        SERVICE_NAME.put("max", "Max");
        SERVICE_NAME.put("appletv", "Apple TV");
        SERVICE_NAME.put("canal", "CANAL+");
        SERVICE_NAME.put("tf1", "TF1+");
    }
    /** Country for "what streams where" (config.properties "tmdb_region", e.g. US, GB, BR). */
    private static final String REGION = Config.TMDB_REGION.trim().toUpperCase(Locale.ROOT);

    private static Recs instance;

    static synchronized Recs get(Context c) {
        if (instance == null) instance = new Recs(c.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final SharedPreferences cache;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    /** The cards' images: on their own thread, or they'd wait for the ~50 requests of a new list on `io`. */
    private final ExecutorService imageIo = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private final Map<String, Backdrop> images = new LinkedHashMap<>();   // this hour's, built and ready to draw
    private final java.util.Set<String> pending = new java.util.HashSet<>();
    private volatile List<Pick> picks = new ArrayList<>();
    /** Per service (our key → its picks): what "Tonight" shows while an app of that service is focused (Ambience). */
    private volatile Map<String, List<Pick>> byApp = new HashMap<>();
    private volatile int period = -1;
    private volatile long listAt;
    private volatile boolean fetching;
    private volatile String error = "";
    private volatile boolean light;     // light design: builds only the cards (all three tabs' cards fit in memory)
    private volatile long failedAt, keyStamp;
    private volatile String listLanguage = "";   // language used for the saved titles, genres and texts

    private Recs(Context c) {
        context = c;
        cache = c.getSharedPreferences("recs", Context.MODE_PRIVATE);
        if (cache.getInt("version", 0) != CACHE_VERSION) cache.edit().clear().putInt("version", CACHE_VERSION).apply();
        try {
            String saved = cache.getString("picks", null);
            if (saved != null) picks = parse(new JSONArray(saved));
            String apps = cache.getString("byApp", null);
            if (apps != null) {
                JSONObject o = new JSONObject(apps);
                Map<String, List<Pick>> m = new HashMap<>();
                for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                    String key = it.next();
                    m.put(key, parse(o.getJSONArray(key)));
                }
                byApp = m;
            }
            period = cache.getInt("period", -1);
            listAt = cache.getLong("listAt", 0);
            listLanguage = cache.getString("language", cache.getBoolean("english", false) ? "en" : "pt");
            keyStamp = cache.getLong("keyStamp", 0);
        } catch (Exception ignored) {
        }
    }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    /** There are picks to show: from TMDB with the person's key, or the published ones. */
    static boolean available() {
        return !Config.TMDB_KEY.trim().isEmpty() || feed();
    }

    /** No key in this build, but a published list to read. */
    private static boolean feed() {
        return Config.TMDB_KEY.trim().isEmpty() && !Config.PICKS.trim().isEmpty();
    }

    /** Last fetch, for the settings screen: {count, error, at}. Written by the home screen (another process). */
    static JSONObject status(Context c) {
        File f = new File(c.getFilesDir(), "recs-status.json");
        if (!f.exists() || !available()) return new JSONObject();
        try (FileInputStream in = new FileInputStream(f)) {
            return new JSONObject(read(in));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void writeStatus() {
        try (FileOutputStream out = new FileOutputStream(new File(context.getFilesDir(), "recs-status.json"))) {
            out.write(new JSONObject().put("count", picks.size()).put("error", error).put("at", System.currentTimeMillis())
                    .toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    String error() { return error; }

    static String periodLabel() {
        return (Ui.fr ? PERIOD_LABEL_FR : Ui.ru ? PERIOD_LABEL_RU : Ui.es ? PERIOD_LABEL_ES : Ui.de ? PERIOD_LABEL_DE : Ui.en ? PERIOD_LABEL_EN : PERIOD_LABEL)
                [period(System.currentTimeMillis())];
    }

    private static int period(long now) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        return hour >= 5 && hour < 12 ? MANHA : hour >= 12 && hour < 18 ? TARDE : NOITE;
    }

    /** This hour's picks (the first is the featured one; the arrows switch to the others). */
    List<Pick> now() {
        return now(null);
    }

    /** This hour's 3, movies only ("movie") or shows only ("tv"); null = both (the home screen tabs). */
    List<Pick> now(String kind) {
        List<Pick> list = new ArrayList<>();
        if (!available()) return list;    // no TMDB key, nor published picks: no recommendations
        Map<String, Boolean> have = new HashMap<>();   // one look per app, not per title (this runs every 15 s)
        for (Pick p : picks) {
            if ((kind == null || kind.equals(p.kind)) && (p.app == null || Prefs.pickApp(p.app))   // turned off: skip
                    && (!p.detailed || (p.pkg != null && have.computeIfAbsent(p.pkg, this::installed)))) list.add(p);   // app missing: skip
        }
        return threeForThisHour(list);
    }

    /** Three per hour, never two from the same franchise ("Law & Order" and "Law & Order: Special…"). */
    private static List<Pick> threeForThisHour(List<Pick> list) {
        if (list.isEmpty()) return list;
        long hour = System.currentTimeMillis() / 3600_000L;
        List<Pick> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < list.size() && out.size() < 3; i++) {
            Pick p = list.get((int) ((hour * 3 + i) % list.size()));
            if (seen.add(franchise(p.title))) out.add(p);
        }
        return out;
    }

    /** "Law & Order: Special Victims Unit" → "law & order" (what comes before ":" or " - "). */
    private static String franchise(String title) {
        String t = title == null ? "" : title.toLowerCase(Locale.ROOT);
        int cut = t.indexOf(':');
        if (cut < 0) cut = t.indexOf(" - ");
        return (cut > 0 ? t.substring(0, cut) : t).trim();
    }

    /**
     * This hour's three on the service of the app `pkg` (Canal+ focused: Canal+'s), or null when that app is no streaming
     * service we know, is turned off for "Tonight" or has nothing yet: then the caller shows the mix.
     */
    List<Pick> forApp(String pkg) {
        String key = serviceKey(pkg);
        if (key == null || !available() || !Prefs.pickApp(key)) return null;
        List<Pick> list = byApp.get(key);
        if (list == null || list.isEmpty()) return null;
        List<Pick> out = threeForThisHour(new ArrayList<>(list));
        return out.isEmpty() ? null : out;
    }

    /** Our key of the service whose app is `pkg` ("canal" for Canal+'s app), or null. */
    static String serviceKey(String pkg) {
        if (pkg == null) return null;
        for (String[] s : SERVICES) for (String p : s[2].split("\\|")) if (p.equals(pkg)) return s[1];
        return null;
    }

    static String serviceName(String key) {
        String name = key == null ? null : SERVICE_NAME.get(key);
        return name == null ? "" : name;
    }

    /** The streaming services with their app on this TV, as {key, name}: the settings' "Tonight" list. */
    static List<String[]> installedServices(Context c) {
        List<String[]> out = new ArrayList<>();
        if (tvConfigured()) out.add(new String[] {TV, Ui.tr("Na TV", "On TV", "En la tele")});
        for (String[] s : SERVICES) {
            for (String pkg : s[2].split("\\|")) {
                if (HomeApps.launchIntent(c.getPackageManager(), pkg) != null) {
                    out.add(new String[] {s[1], SERVICE_NAME.get(s[1])});
                    break;
                }
            }
        }
        return out;
    }

    /** Name of the service the pick is on ("Netflix"), or empty. */
    static String serviceName(Pick p) {
        String name = p == null || p.app == null ? null : SERVICE_NAME.get(p.app);
        return name == null ? "" : name;
    }

    /** The pick's ready backdrop (or null: builds it in the background and notifies when it's ready). */
    Backdrop backdrop(Pick p) {
        if (p == null || p.backdrop == null) return null;
        final String key = p.backdrop;    // the details may swap the image midway
        synchronized (images) {
            Backdrop b = images.get(key);
            if (b != null) return b;
            if (!pending.add(key)) return null;
        }
        final String title = p.title;
        imageIo.execute(() -> {
            try {
                loadImage(key, title);
            } finally {
                synchronized (images) { pending.remove(key); }
            }
        });
        return null;
    }

    private boolean hasImage(Pick p) {
        return p.backdrop != null && imageFile(p.backdrop).exists();
    }

    private File imageFile(String backdrop) {
        String name = backdrop.startsWith("https://") ? "tv" + Integer.toHexString(backdrop.hashCode()) + ".jpg"
                : backdrop.replace("/", "");
        return new File(new File(context.getCacheDir(), "recs"), name);
    }

    /** With a key: fetches the list if stale or the time of day (morning/afternoon/night) changed; then the details. */
    void refreshIfStale() {
        refreshTv();
        if (!available() || fetching) return;
        long now = System.currentTimeMillis();
        long stamp = sourceStamp();   // a new key, country or installed streaming-app set refetches
        boolean newKey = stamp != keyStamp;
        long sinceFail = now - failedAt;    // negative = the clock went back: don't wait
        if (!newKey && failedAt != 0 && sinceFail >= 0 && sinceFail < 10 * 60_000L) return;
        int p = period(now);
        boolean stale = newKey || p != period || now - listAt > LIST_EVERY || now < listAt || picks.isEmpty()
                || !listLanguage.equals(Ui.language);
        boolean missing = false;
        for (Pick pick : wanted()) missing |= !pick.detailed || !hasImage(pick);
        if (!stale && !missing) return;
        keyStamp = stamp;
        fetching = true;
        io.execute(() -> {
            try {
                if (stale) {
                    if (feed()) fetchFeed(p);
                    else fetchList(p);
                }
                // One failing title doesn't stop the others; whatever has no app on the TV is not downloaded.
                int failures = 0, tried = 0;
                String last = "";
                for (List<Pick> list : byApp.values()) {   // the per-app cards' photos, so focusing an app is quick
                    for (Pick pick : threeForThisHour(new ArrayList<>(list))) {
                        try {
                            download(pick.backdrop);
                        } catch (Exception ignored) {
                        }
                    }
                }
                for (Pick pick : wanted()) {
                    tried++;
                    try {
                        if (!pick.detailed) fetchDetails(pick);
                        if (pick.pkg != null) download(pick.backdrop);
                    } catch (Exception e) {
                        failures++;
                        last = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                }
                save();
                if (tried > 0 && failures == tried) throw new IOException(last);
                error = "";
                failedAt = 0;
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                failedAt = System.currentTimeMillis();
                AppLog.w("recommendations: " + error);
            } finally {
                fetching = false;
                writeStatus();
                notifyListeners();
            }
        });
    }

    /** Home screen design: the ready images are rebuilt for it (the light design uses cards, not the whole photo). */
    void setLight(boolean value) {
        if (value == light) return;
        light = value;
        synchronized (images) {
            images.clear();
        }
    }

    /**
     * Screensaver: the picks with an app on the TV and an image already on disk, starting with this hour's (the
     * featured one first), never two from the same franchise.
     */
    List<Pick> showcase() {
        List<Pick> out = new ArrayList<>();
        if (!available()) return out;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Pick p : wanted()) if (hasImage(p) && seen.add(franchise(p.title))) out.add(p);
        Map<String, Boolean> have = new HashMap<>();
        for (Pick p : picks) {
            if (p.detailed && p.pkg != null && have.computeIfAbsent(p.pkg, this::installed) && hasImage(p)
                    && seen.add(franchise(p.title))) out.add(p);
        }
        return out;
    }

    /** The pick's original image if it's already on disk (the screensaver loads it in its own way), or null. */
    File readyImage(Pick p) {
        return hasImage(p) ? imageFile(p.backdrop) : null;
    }

    /**
     * While the screensaver is showing: details and image for every pick in the list (not just this hour's), one at a
     * time in the background, so it has more photos. Not used otherwise.
     */
    void prefetchAll() {
        if (!available() || fetching) return;
        long sinceFail = System.currentTimeMillis() - failedAt;
        if (failedAt != 0 && sinceFail >= 0 && sinceFail < 10 * 60_000L) return;
        List<Pick> todo = new ArrayList<>();
        for (Pick p : picks) if (!p.detailed || (p.pkg != null && !hasImage(p))) todo.add(p);
        if (todo.isEmpty()) return;
        fetching = true;
        io.execute(() -> {
            int failures = 0;
            String last = "";
            try {
                // One failing title (gone from TMDB, an image that won't download) doesn't stop the others.
                for (Pick p : todo) {
                    try {
                        if (!p.detailed) fetchDetails(p);
                        if (p.pkg != null) download(p.backdrop);
                    } catch (Exception e) {
                        failures++;
                        last = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                }
                save();
                if (failures == todo.size()) {
                    error = last;
                    failedAt = System.currentTimeMillis();
                    AppLog.w("recommendations (screensaver): " + last);
                }
            } finally {
                fetching = false;
                notifyListeners();
            }
        });
    }

    /** This hour's picks for the three tabs (Explore, Movies, Shows), without repeats. */
    List<Pick> wanted() {
        List<Pick> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String kind : new String[] {null, "movie", "tv"}) {
            for (Pick p : now(kind)) if (seen.add(key(p))) out.add(p);
        }
        return out;
    }

    /** Movies and shows are numbered separately on TMDB: a pick is identified by type + number. */
    static String key(Pick p) {
        return p.kind + ":" + p.id;
    }

    private void notifyListeners() {
        main.post(() -> { for (Listener l : new ArrayList<>(listeners)) l.onRecs(); });
    }

    // MARK: - TMDB

    private void fetchList(int p) throws Exception {
        // The services the TV has, by their TMDB ids in your region.
        Map<Integer, String[]> services = new HashMap<>();
        JSONArray providers = get("/watch/providers/movie?language=" + lang() + "&watch_region=" + REGION).getJSONArray("results");
        for (int i = 0; i < providers.length(); i++) {
            JSONObject o = providers.getJSONObject(i);
            String[] s = service(o.optString("provider_name"));
            if (s != null && usable(s)) services.put(o.getInt("provider_id"), s);
        }
        if (services.isEmpty()) throw new IOException("none of the TV's streaming services are on TMDB");
        StringBuilder ids = new StringBuilder();
        for (int id : services.keySet()) ids.append(ids.length() == 0 ? "" : "|").append(id);
        String common = "&language=" + lang() + "&watch_region=" + REGION + "&with_watch_monetization_types=flatrate&include_adult=false"
                + "&sort_by=popularity.desc&with_watch_providers=" + URLEncoder.encode(ids.toString(), "UTF-8");
        // 1. Trending this week (TMDB goes by what people are watching and searching for right now), only what is
        //    on one of the TV's services: the details say where (and are then ready).
        List<Pick> hotMovies = new ArrayList<>(), hotShows = new ArrayList<>();
        for (String kind : new String[] {"movie", "tv"}) {
            JSONArray hot = get("/trending/" + kind + "/week?language=" + lang()).getJSONArray("results");
            List<Pick> candidates = new ArrayList<>();
            for (int i = 0; i < hot.length() && i < 20; i++) add(candidates, hot.getJSONObject(i), kind);
            for (Pick pick : candidates) {
                try {
                    fetchDetails(pick);
                } catch (Exception e) {
                    continue;
                }
                if (pick.pkg != null) (kind.equals("movie") ? hotMovies : hotShows).add(pick);
            }
        }
        // 2. Recent releases on the TV's services: movies from the past year and shows with a new episode in the
        //    past 3 months.
        JSONArray movies = get("/discover/movie?vote_count.gte=30&primary_release_date.gte=" + day(-365)
                + "&primary_release_date.lte=" + day(0) + common).getJSONArray("results");
        JSONArray shows = get("/discover/tv?vote_count.gte=20&air_date.gte=" + day(-90) + "&air_date.lte=" + day(0)
                + common).getJSONArray("results");
        List<Pick> newMovies = new ArrayList<>(), newShows = new ArrayList<>();
        for (int i = 0; i < movies.length(); i++) add(newMovies, movies.getJSONObject(i), "movie");
        for (int i = 0; i < shows.length(); i++) add(newShows, shows.getJSONObject(i), "tv");
        // Trending first, then the new releases; movies and shows alternating, without repeats, up to 24.
        List<Pick> list = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        alternate(list, seen, hotMovies, hotShows, 24);
        alternate(list, seen, newMovies, newShows, 24);
        if (list.isEmpty()) throw new IOException("TMDB returned no recommendations");
        // 3. For each service, its own list (shown while its app is focused): its trending titles first, then what's
        //    popular on it, movies and shows alternating. TMDB's list already says the service: no details needed.
        Map<String, List<Pick>> apps = new HashMap<>();
        for (Map.Entry<Integer, String[]> e : services.entrySet()) {
            String key = e.getValue()[1], pkg = app(e.getValue());
            if (apps.containsKey(key)) continue;
            StringBuilder same = new StringBuilder();   // a service listed twice on TMDB (with and without ads): both
            for (Map.Entry<Integer, String[]> x : services.entrySet())
                if (key.equals(x.getValue()[1])) same.append(same.length() == 0 ? "" : "%7C").append(x.getKey());
            String only = "&language=" + lang() + "&watch_region=" + REGION + "&with_watch_monetization_types=flatrate"
                    + "&include_adult=false&sort_by=popularity.desc&with_watch_providers=" + same;
            List<Pick> own = new ArrayList<>(), ownMovies = new ArrayList<>(), ownShows = new ArrayList<>();
            java.util.Set<String> ownSeen = new java.util.HashSet<>();
            for (Pick q : list) if (key.equals(q.app) && ownSeen.add(key(q))) own.add(q);
            try {
                JSONArray m = get("/discover/movie?vote_count.gte=50" + only).getJSONArray("results");
                JSONArray t = get("/discover/tv?vote_count.gte=30" + only).getJSONArray("results");
                for (int i = 0; i < m.length() && i < 8; i++) addOn(ownMovies, m.getJSONObject(i), "movie", key, pkg);
                for (int i = 0; i < t.length() && i < 8; i++) addOn(ownShows, t.getJSONObject(i), "tv", key, pkg);
            } catch (Exception ex) {
                AppLog.w("recommendations for " + key + ": " + ex.getMessage());
            }
            alternate(own, ownSeen, ownMovies, ownShows, 9);
            if (!own.isEmpty()) apps.put(key, own);
        }
        byApp = apps;
        picks = list;
        period = p;
        listAt = System.currentTimeMillis();
        listLanguage = Ui.language;
    }

    // MARK: - Published picks (tools/picks.py, by the "Tonight on TV" workflow): for a build without a key

    private void fetchFeed(int p) throws Exception {
        JSONObject o = new JSONObject(published(Config.PICKS, "picks.json"));
        // shortcut: one country and one language (France, in French); publish a file per country when a TV needs it.
        if (!REGION.equals(o.optString("region"))) throw new IOException("the published picks are for " + o.optString("region"));
        Map<String, String[]> usable = new HashMap<>();
        for (String[] s : SERVICES) if (usable(s)) usable.put(s[1], s);
        JSONObject titles = o.getJSONObject("titles");
        List<Pick> list = new ArrayList<>();
        JSONArray mix = o.getJSONArray("mix");
        for (int i = 0; i < mix.length() && list.size() < 24; i++) {
            JSONObject t = titles.getJSONObject(mix.getString(i));
            JSONArray on = t.getJSONArray("apps");
            for (int j = 0; j < on.length(); j++) {
                String[] s = usable.get(on.getString(j));
                if (s == null) continue;
                list.add(published(t, s));
                break;
            }
        }
        if (list.isEmpty()) throw new IOException("none of the published picks are on the TV's services");
        Map<String, List<Pick>> apps = new HashMap<>();
        JSONObject byService = o.getJSONObject("byApp");
        for (String[] s : usable.values()) {
            List<Pick> own = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Pick q : list) if (s[1].equals(q.app) && seen.add(key(q))) own.add(q);
            JSONArray more = byService.optJSONArray(s[1]);
            for (int i = 0; more != null && i < more.length() && own.size() < 9; i++) {
                Pick q = published(titles.getJSONObject(more.getString(i)), s);
                if (seen.add(key(q))) own.add(q);
            }
            if (!own.isEmpty()) apps.put(s[1], own);
        }
        byApp = apps;
        picks = list;
        period = p;
        listAt = System.currentTimeMillis();
        listLanguage = Ui.language;
    }

    private Pick published(JSONObject t, String[] service) {
        Pick p = new Pick();
        p.id = t.optInt("id");
        p.kind = t.optString("kind");
        p.title = t.optString("title");
        p.backdrop = t.optString("backdrop");
        p.rating = t.optDouble("rating", 0);
        p.fresh = t.optInt("fresh");
        p.trailer = t.optString("trailer");
        p.app = service[1];
        p.pkg = app(service);
        p.meta = meta(p.kind, t.optString("genre"), t.optInt("minutes"), t.optInt("seasons"), p.app);
        p.detailed = true;
        return p;
    }

    /** A file the workflow keeps on the repo's "tv" branch. */
    private static String published(String repo, String name) throws IOException {
        String url = "https://raw.githubusercontent.com/" + repo.trim() + "/tv/" + name;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            return read(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    /** Language of titles and genres; the services come from the region. */
    private static String lang() {
        if (Ui.ru) return "ru-RU";
        if (Ui.es) return "ES".equals(java.util.Locale.getDefault().getCountry()) ? "es-ES" : "es-MX";
        if (Ui.de) return "de-DE";
        if (Ui.fr) return "CA".equals(java.util.Locale.getDefault().getCountry()) ? "fr-CA" : "fr-FR";   // TMDB's de-AT and de-CH have few translations of their own
        return Ui.en ? "en-US" : "pt-BR";
    }

    private static void alternate(List<Pick> out, java.util.Set<String> seen, List<Pick> a, List<Pick> b, int max) {
        for (int i = 0; i < Math.max(a.size(), b.size()) && out.size() < max; i++) {
            if (i < a.size() && seen.add(key(a.get(i)))) out.add(a.get(i));
            if (i < b.size() && out.size() < max && seen.add(key(b.get(i)))) out.add(b.get(i));
        }
    }

    /** The date `offset` days from today, as "2026-10-19" (negative = in the past). */
    private static String day(int offset) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, offset);
        return String.format(Locale.US, "%04d-%02d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    private static void add(List<Pick> list, JSONObject o, String kind) {
        String backdrop = o.optString("backdrop_path", "");
        if (backdrop.isEmpty() || "null".equals(backdrop)) return;
        Pick p = new Pick();
        p.id = o.optInt("id");
        p.kind = kind;
        p.title = o.optString(kind.equals("movie") ? "title" : "name");
        p.backdrop = backdrop;
        list.add(p);
    }

    /** A title from one service's list: the service is known, and the list has the rating (no details to fetch). */
    private static void addOn(List<Pick> list, JSONObject o, String kind, String key, String pkg) {
        int before = list.size();
        add(list, o, kind);
        if (list.size() == before) return;
        Pick p = list.get(before);
        p.app = key;
        p.pkg = pkg;
        p.rating = o.optInt("vote_count") >= 30 ? o.optDouble("vote_average", 0) : 0;
        long first = isoDay(o.optString("release_date", o.optString("first_air_date", "")));
        long now = System.currentTimeMillis();
        p.fresh = first > 0 && now - first < 30L * 86_400_000L && first <= now + 86_400_000L ? 1 : 0;
        p.meta = SERVICE_NAME.get(key);
        p.detailed = true;
    }

    /** Genre, runtime (or seasons) and the service it's on, among the ones the TV has. */
    private void fetchDetails(Pick p) throws Exception {
        JSONObject o = get("/" + p.kind + "/" + p.id
                + "?language=" + lang() + "&append_to_response=watch/providers,images&include_image_language=null," + Ui.language + ",en");
        p.title = title(p, o);
        p.rating = o.optInt("vote_count") >= 30 ? o.optDouble("vote_average", 0) : 0;
        p.fresh = freshness(o);
        String best = bestBackdrop(o.optJSONObject("images"));
        if (best != null) p.backdrop = best;
        JSONArray genres = o.optJSONArray("genres");
        String genre = genres != null && genres.length() > 0 ? genres.getJSONObject(0).optString("name") : "";
        JSONObject wp = o.optJSONObject("watch/providers");
        JSONObject br = wp == null ? null : wp.optJSONObject("results") == null ? null : wp.optJSONObject("results").optJSONObject(REGION);
        JSONArray flat = br == null ? null : br.optJSONArray("flatrate");
        for (int i = 0; flat != null && i < flat.length() && p.app == null; i++) {
            String[] s = service(flat.getJSONObject(i).optString("provider_name"));
            if (s != null && usable(s)) {
                p.app = s[1];
                p.pkg = app(s);
            }
        }
        p.meta = meta(p.kind, genre, o.optInt("runtime"), o.optInt("number_of_seasons"), p.app);
        p.detailed = true;
    }

    /** "Series · Drama · 3 seasons · Netflix" */
    private static String meta(String kind, String genre, int minutes, int seasons, String app) {
        List<String> parts = new ArrayList<>();
        if (kind.equals("tv")) parts.add(Ui.tr("Série", "Series"));
        if (!genre.isEmpty()) parts.add(Ui.en ? genre : genre(genre));
        if (kind.equals("movie")) {
            if (minutes > 0 && Ui.ru) parts.add(minutes >= 60 ? (minutes / 60) + " ч " + (minutes % 60) + " мин" : minutes + " мин");
            else if (minutes > 0 && Ui.en) parts.add(minutes >= 60 ? (minutes / 60) + "h " + (minutes % 60) + "m" : minutes + "m");
            else if (minutes > 0) parts.add(minutes >= 60 ? (minutes / 60) + " h " + (minutes % 60) + " min" : minutes + " min");
        } else {
            if (seasons > 0 && Ui.ru) parts.add(Russian.count(seasons, "сезон", "сезона", "сезонов"));
            else if (seasons > 0 && Ui.en) parts.add(seasons == 1 ? "1 season" : seasons + " seasons");
            else if (seasons > 0 && Ui.de) parts.add(seasons == 1 ? "1 Staffel" : seasons + " Staffeln");
            else if (seasons > 0 && Ui.fr) parts.add(seasons == 1 ? "1 saison" : seasons + " saisons");
            else if (seasons > 0) parts.add(seasons == 1 ? "1 temporada" : seasons + " temporadas");
        }
        if (app != null) parts.add(SERVICE_NAME.get(app));
        return String.join(" · ", parts);
    }

    /**
     * Without a title in the TV's language TMDB answers with the original one, so a Korean series on a German TV reads
     * "닥터X: 하얀 마피아의 시대". Then the English title, when TMDB has one (one more request, only for those).
     */
    private String title(Pick p, JSONObject o) {
        String field = p.kind.equals("movie") ? "title" : "name";
        String own = o.optString(field, p.title);
        String original = o.optString("original_language");
        if (Ui.en || own.isEmpty() || !own.equals(o.optString("original_" + field))
                || Ui.language.equals(original) || "en".equals(original)) return own;
        try {
            String english = get("/" + p.kind + "/" + p.id + "?language=en-US").optString(field);
            return english.isEmpty() ? own : english;
        } catch (Exception e) {
            return own;
        }
    }

    /** TV genres that TMDB returns in English even in pt-BR. */
    private static final String[][] GENRES_PT = {
        {"Action & Adventure", "Ação e Aventura"}, {"Sci-Fi & Fantasy", "Ficção Científica e Fantasia"},
        {"War & Politics", "Guerra e Política"}, {"Kids", "Infantil"}, {"News", "Notícias"}, {"Soap", "Novela"},
        {"Talk", "Entrevistas"},
    };
    private static final String[][] GENRES_ES = {
        {"Action & Adventure", "Acción y Aventura"}, {"Sci-Fi & Fantasy", "Ciencia ficción y Fantasía"},
        {"War & Politics", "Guerra y Política"}, {"Kids", "Infantil"}, {"News", "Noticias"},
        {"Soap", "Telenovela"}, {"Talk", "Entrevistas"},
    };
    private static final String[][] GENRES_DE = {
        {"Action & Adventure", "Action & Abenteuer"}, {"War & Politics", "Krieg & Politik"}, {"Kids", "Kinder"},
        {"News", "Nachrichten"}, {"Soap", "Seifenoper"}, {"Talk", "Talkshow"},
    };

    private static String genre(String name) {
        if (Ui.ru) return Russian.text(name);
        if (Ui.fr) return French.text(name);
        for (String[] g : Ui.es ? GENRES_ES : Ui.de ? GENRES_DE : GENRES_PT) if (g[0].equalsIgnoreCase(name)) return g[1];
        return name;
    }

    /**
     * The title's best backdrop: no text written over it (our own text goes on top of it), the closest to 1920 wide
     * (larger only costs download, disk and decoding) and, on a tie, the highest rated.
     */
    private static String bestBackdrop(JSONObject images) {
        JSONArray list = images == null ? null : images.optJSONArray("backdrops");
        String best = null;
        double bestScore = -1;
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject b = list.optJSONObject(i);
            if (b == null || b.optString("file_path", "").isEmpty()) continue;
            boolean textless = b.isNull("iso_639_1");
            int width = b.optInt("width");
            double score = (textless ? 1e7 : 0) + Math.min(width, 1920) * 100 - Math.max(0, width - 1920) + b.optDouble("vote_average", 0);
            if (score > bestScore) {
                bestScore = score;
                best = b.optString("file_path");
            }
        }
        return best;
    }

    static String[] service(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String[] s : SERVICES) {
            boolean match;
            if (s[0].equals("max")) match = n.matches("(hbo )?max\\b.*");   // not "Action Max", "TFOU Max"
            else match = n.contains(s[0]);
            if (match) return s;
        }
        return null;
    }

    /** The service's app installed on this TV (its Google TV or its Fire TV package), or null. */
    private String app(String[] service) {
        for (String pkg : service[2].split("\\|")) if (installed(pkg)) return pkg;
        return null;
    }

    /** On the TV and not turned off for "Tonight" in the settings. */
    private boolean usable(String[] service) {
        return Prefs.pickApp(service[1]) && app(service) != null;
    }

    /** Asked many times a minute, on the UI thread: remembered until refreshInstalled. */
    private boolean installed(String pkg) {
        return installed.computeIfAbsent(pkg, p -> HomeApps.launchIntent(context.getPackageManager(), p) != null);
    }

    private volatile Map<String, Boolean> installed = new java.util.concurrent.ConcurrentHashMap<>();

    /** Looks again at which streaming apps the TV has. In the background, each time the home screen comes back. */
    void refreshInstalled() {
        Map<String, Boolean> now = new java.util.concurrent.ConcurrentHashMap<>();
        for (String[] s : SERVICES) {
            for (String pkg : s[2].split("\\|")) now.put(pkg, HomeApps.launchIntent(context.getPackageManager(), pkg) != null);
        }
        installed = now;
    }

    private long sourceStamp() {
        long stamp = Config.TMDB_KEY.hashCode() * 31L + REGION.hashCode();
        for (String[] service : SERVICES) {
            String pkg = app(service);
            stamp = stamp * 31L + (pkg != null && Prefs.pickApp(service[1]) ? pkg.hashCode() : 0);
        }
        return stamp;
    }

    private JSONObject get(String path) throws IOException, org.json.JSONException {
        String key = readKey();
        if (key == null) throw new IOException("no TMDB key");
        boolean bearer = key.startsWith("eyJ");   // read access token (v4) or API key (v3)
        String url = API + path + (bearer ? "" : (path.contains("?") ? "&" : "?") + "api_key=" + URLEncoder.encode(key, "UTF-8"));
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("Accept", "application/json");
        if (bearer) c.setRequestProperty("Authorization", "Bearer " + key);
        try {
            int code = c.getResponseCode();
            if (code == 401) throw new IOException("TMDB rejected the key");
            if (code != 200) throw new IOException("TMDB returned HTTP " + code);
            return new JSONObject(read(c.getInputStream()));
        } finally {
            c.disconnect();
        }
    }

    private String readKey() {
        String key = Config.TMDB_KEY.trim();
        return key.isEmpty() ? null : key;
    }

    // MARK: - Images (TMDB originals on disk, up to 24 so the whole list fits; this hour's kept ready in memory)

    private void download(String backdrop) throws IOException {
        File f = imageFile(backdrop);
        if (f.exists()) return;
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        File part = new File(f.getPath() + "." + Thread.currentThread().getId() + ".part");   // io and imageIo may want the same one
        String url = backdrop.startsWith("https://") ? backdrop : IMAGES + backdrop;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw e;
        } finally {
            c.disconnect();
        }
        if (!part.renameTo(f)) throw new IOException("couldn't save the image");
        prune(f.getParentFile());
    }

    /** Reads the original (≥ 1920 wide) and builds the backdrop (Backdrop: cards plus frosted and glass versions). */
    private void loadImage(String key, String title) {
        synchronized (images) {
            if (images.containsKey(key)) return;
        }
        File f = imageFile(key);
        try {
            download(key);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), bounds);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 1;
            while (bounds.outWidth / (opts.inSampleSize * 2) >= Backdrop.W) opts.inSampleSize *= 2;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), opts);
            if (b == null) throw new IOException("unreadable image");
            AppLog.w("backdrop \u201c" + title + "\u201d: " + bounds.outWidth + "×" + bounds.outHeight);
            boolean forLight = light;
            Backdrop backdrop = Backdrop.make(b, forLight);
            if (forLight != light) return;   // the design changed midway: this one is stale
            synchronized (images) {
                images.put(key, backdrop);
                while (images.size() > (forLight ? 10 : 4)) images.remove(images.keySet().iterator().next());
            }
            notifyListeners();
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            AppLog.w("recommendation image: " + e.getMessage());
        }
    }

    void trim() {
        // Explore's picks stay: the home screen opens on that tab, so its cards are never gray when you come back.
        java.util.Set<String> keep = new java.util.HashSet<>();
        for (Pick p : now(null)) if (p.backdrop != null) keep.add(p.backdrop);
        synchronized (images) {
            images.keySet().retainAll(keep);
        }
    }

    /** The mix's 24 and each service's few. */
    private static final int KEEP_FILES = 48;

    private static void prune(File dir) {
        // A download cut off when the system stopped the app leaves its .part behind.
        long stale = System.currentTimeMillis() - 10 * 60_000L;
        File[] parts = dir.listFiles((d, name) -> name.endsWith(".part"));
        for (int i = 0; parts != null && i < parts.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            if (parts[i].lastModified() < stale) parts[i].delete();
        }
        File[] files = dir.listFiles((d, name) -> !name.endsWith(".part"));
        if (files == null || files.length <= KEEP_FILES) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (int i = 0; i < files.length - KEEP_FILES; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    // MARK: - List cache

    private void save() {
        try {
            JSONObject apps = new JSONObject();
            for (Map.Entry<String, List<Pick>> e : byApp.entrySet()) apps.put(e.getKey(), toJson(e.getValue()));
            cache.edit().putString("picks", toJson(picks).toString()).putString("byApp", apps.toString()).putInt("period", period).putLong("listAt", listAt)
                    .putString("language", listLanguage)
                    .putLong("keyStamp", keyStamp).putInt("version", CACHE_VERSION).apply();
        } catch (Exception ignored) {
        }
    }

    private static JSONArray toJson(List<Pick> list) throws org.json.JSONException {
        JSONArray a = new JSONArray();
        for (Pick p : list) {
            a.put(new JSONObject().put("id", p.id).put("kind", p.kind).put("title", p.title).put("backdrop", p.backdrop)
                    .put("meta", p.meta).put("app", p.app == null ? "" : p.app).put("pkg", p.pkg == null ? "" : p.pkg)
                    .put("detailed", p.detailed).put("rating", p.rating).put("fresh", p.fresh).put("trailer", p.trailer));
        }
        return a;
    }

    private static List<Pick> parse(JSONArray a) {
        List<Pick> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Pick p = new Pick();
            p.id = o.optInt("id");
            p.kind = o.optString("kind");
            p.title = o.optString("title");
            p.backdrop = o.optString("backdrop");
            p.meta = o.optString("meta");
            p.app = o.optString("app").isEmpty() ? null : o.optString("app");
            p.pkg = o.optString("pkg").isEmpty() ? null : o.optString("pkg");
            p.detailed = o.optBoolean("detailed");
            p.rating = o.optDouble("rating", 0);
            p.fresh = o.optInt("fresh", 0);
            p.trailer = o.optString("trailer");
            out.add(p);
        }
        return out;
    }

    /** 1 if it came out in the last 30 days, 2 if a show's new season did, else 0. */
    private static int freshness(JSONObject o) {
        long month = 30L * 86_400_000L, now = System.currentTimeMillis();
        long first = isoDay(o.optString("release_date", o.optString("first_air_date", "")));
        if (first > 0 && now - first < month && first <= now + 86_400_000L) return 1;
        JSONObject last = o.optJSONObject("last_episode_to_air");
        if (last != null && last.optInt("episode_number") == 1 && last.optInt("season_number") > 1) {
            long aired = isoDay(last.optString("air_date", ""));
            if (aired > 0 && now - aired < month) return 2;
        }
        return 0;
    }

    private static long isoDay(String s) {
        if (s == null || !s.matches("\\d{4}-\\d{2}-\\d{2}")) return 0;
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
            return f.parse(s).getTime();
        } catch (java.text.ParseException e) {
            return 0;
        }
    }

    // MARK: - Tonight on TV (France: TF1, France 2, M6, Arte, TMC, W9)

    /** Our key for "Tonight on TV" in the settings' list of services (Prefs.pickApp). */
    static final String TV = "tv";
    /** Each channel: the words in its app's name on the TV, then the apps' packages (Google TV | Fire TV | other). */
    private static final String[][] CHANNEL_APPS = {
        {"TF1", "\\btf1\\b", "fr.tf1.mytf1|fr.tf1.mytf1.tv"},
        {"TMC", "\\btf1\\b", "fr.tf1.mytf1|fr.tf1.mytf1.tv"},
        {"France 2", "france\\.?\\s?tv", "fr.francetv.pluzz|fr.francetv.androidtv"},
        {"M6", "\\bm6\\b", "fr.m6.m6replay.by|fr.m6.m6replay|fr.m6.m6replay.tv"},
        {"W9", "\\bm6\\b", "fr.m6.m6replay.by|fr.m6.m6replay|fr.m6.m6replay.tv"},
        {"Arte", "\\barte\\b", "tv.arte.plus7|tv.arte.plus7.tv"},
    };
    private static final long TV_EVERY = 3 * 3600_000L;
    private volatile List<Pick> tv = new ArrayList<>();
    private volatile String tvDate = "";
    private volatile long tvAt, tvEnd;
    private volatile boolean tvFetching, tvLoaded;
    private volatile java.util.Set<String> channelPkgs = new java.util.HashSet<>();

    static boolean tvConfigured() {
        return !Config.TV_GUIDE.trim().isEmpty();
    }

    /**
     * Tonight's programmes on the channels, from 5 pm until the last one ends, when "Tonight on TV" is on; else null.
     * Six programmes: the home screen shows them three at a time.
     */
    List<Pick> tonightOnTv() {
        if (!tvConfigured() || !Prefs.pickApp(TV) || tv.isEmpty()) return null;
        return onAir(tvDate, tvEnd, System.currentTimeMillis()) ? tv : null;
    }

    /** From 5 pm on `date` ("2026-12-30") to `end`, which may be past midnight. */
    static boolean onAir(String date, long end, long now) {
        long day = isoDay(date);
        if (day == 0) return false;
        Calendar from = Calendar.getInstance();
        from.setTimeInMillis(day);
        from.set(Calendar.HOUR_OF_DAY, 17);
        return now >= from.getTimeInMillis() && now < end;
    }

    /** A channel's app (TF1+, M6+, france.tv, ARTE): focused on the shelf, "Tonight" shows the TV's evening. */
    boolean isChannelApp(String pkg) {
        return pkg != null && channelPkgs.contains(pkg);
    }

    /** The small file the "Tonight on TV" workflow writes, every 3 hours at most, in the background. */
    private void refreshTv() {
        if (!tvConfigured() || tvFetching) return;
        long now = System.currentTimeMillis(), since = now - tvAt;
        // Today's file: again every 3 hours. Yesterday's or none: again 10 minutes after a failed try.
        if (tvLoaded && since >= 0 && since < (tvDate.equals(day(0)) ? TV_EVERY : 10 * 60_000L)) return;
        tvFetching = true;
        io.execute(() -> {
            try {
                if (!tvLoaded) {
                    tvLoaded = true;
                    loadTv(cache.getString("tv", null));   // the last file, at once (the apps' lookup is off the UI thread)
                    tvAt = cache.getLong("tvAt", 0);
                    long age = System.currentTimeMillis() - tvAt;
                    if (tvDate.equals(day(0)) && age >= 0 && age < TV_EVERY) return;
                }
                String body = published(Config.TV_GUIDE, "tonight.json");
                loadTv(body);
                tvAt = System.currentTimeMillis();
                cache.edit().putString("tv", body).putLong("tvAt", tvAt).apply();
                for (Pick p : tv) {
                    try {
                        if (p.backdrop != null) download(p.backdrop);
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception e) {
                tvAt = System.currentTimeMillis();
                AppLog.w("tonight on TV: " + e.getMessage());
            } finally {
                tvFetching = false;
                notifyListeners();
            }
        });
    }

    private void loadTv(String json) {
        if (json == null) return;
        try {
            JSONObject o = new JSONObject(json);
            JSONArray items = o.getJSONArray("items");
            Map<String, String> apps = channelApps();
            java.util.Set<String> pkgs = new java.util.HashSet<>(apps.values());
            List<Pick> list = new ArrayList<>();
            long end = 0;
            java.text.DateFormat hm = android.text.format.DateFormat.getTimeFormat(context);
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                Pick p = new Pick();
                p.id = it.optInt("tmdb");
                p.kind = it.optString("kind", "tv");
                p.title = it.optString("title");
                String b = it.optString("backdrop", "");
                p.backdrop = b.isEmpty() ? null : b;
                String ch = it.optString("ch");
                StringBuilder meta = new StringBuilder(ch).append(" · ").append(hm.format(new java.util.Date(it.optLong("start"))));
                String cat = it.optString("cat", "");
                if (!cat.isEmpty()) meta.append(" · ").append(cat);
                p.meta = meta.toString();
                p.trailer = it.optString("trailer");
                p.app = TV;
                p.pkg = apps.get(ch);
                p.detailed = true;
                end = Math.max(end, it.optLong("stop"));
                list.add(p);
            }
            tv = list;
            tvDate = o.optString("date");
            tvEnd = end;
            channelPkgs = pkgs;
        } catch (Exception e) {
            AppLog.w("tonight on TV: " + e.getMessage());
        }
    }

    /** Each channel's app on this TV: a known package first, else an app whose name says it (TF1+, M6+, france.tv). */
    private Map<String, String> channelApps() {
        Map<String, String> out = new HashMap<>();
        android.content.pm.PackageManager pm = context.getPackageManager();
        List<android.content.pm.ResolveInfo> all = new ArrayList<>();
        for (String category : new String[] {"android.intent.category.LEANBACK_LAUNCHER", android.content.Intent.CATEGORY_LAUNCHER}) {
            try {
                all.addAll(pm.queryIntentActivities(new android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(category), 0));
            } catch (RuntimeException ignored) {
            }
        }
        for (String[] ch : CHANNEL_APPS) {
            String found = null;
            for (String pkg : ch[2].split("\\|")) if (installed(pkg)) { found = pkg; break; }
            if (found == null) {
                java.util.regex.Pattern words = java.util.regex.Pattern.compile(ch[1]);
                for (android.content.pm.ResolveInfo r : all) {
                    CharSequence label = r.loadLabel(pm);
                    if (label != null && words.matcher(label.toString().toLowerCase(Locale.ROOT)).find()) {
                        found = r.activityInfo.packageName;
                        break;
                    }
                }
            }
            if (found != null) out.put(ch[0], found);
        }
        return out;
    }

    // MARK: - Trailers

    /**
     * The pick's trailer on YouTube, in the background: the YouTube video id (or null) comes back on the main thread.
     * A trailer in the TV's language first, then in English; official ones first, then any teaser.
     */
    void trailer(Pick p, java.util.function.Consumer<String> done) {
        if (feed()) {   // no key to ask TMDB with: the published picks bring theirs
            main.post(() -> done.accept(p.trailer.isEmpty() ? null : p.trailer));
            return;
        }
        new Thread(() -> {
            String found = null;
            try {
                JSONObject o = get("/" + p.kind + "/" + p.id + "/videos?language=" + lang()
                        + "&include_video_language=" + Ui.language + ",en,null");
                JSONArray list = o.optJSONArray("results");
                int best = -1;
                for (int i = 0; list != null && i < list.length(); i++) {
                    JSONObject v = list.optJSONObject(i);
                    if (v == null || !"YouTube".equals(v.optString("site")) || v.optString("key", "").isEmpty()) continue;
                    String type = v.optString("type");
                    int score = ("Trailer".equals(type) ? 8 : "Teaser".equals(type) ? 4 : 0)
                            + (v.optBoolean("official") ? 2 : 0) + (Ui.language.equals(v.optString("iso_639_1")) ? 1 : 0);
                    if (score >= 4 && score > best) {
                        best = score;
                        found = v.optString("key");
                    }
                }
            } catch (Exception e) {
                AppLog.w("trailer: " + e.getMessage());
            }
            final String key = found;
            main.post(() -> done.accept(key));
        }, "trailer").start();
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }
}
