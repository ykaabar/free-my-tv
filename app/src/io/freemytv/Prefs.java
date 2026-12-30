package io.freemytv;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Settings changed on the TV itself (Free My TV > Settings). config.properties only gives the first
 * values; anything the user changes here wins. Read from the :home process (home screen, screensaver, settings).
 */
final class Prefs {
    private Prefs() {}

    /** Remote keys we handle, with the app each opens until the user picks another. Codes read from the TCL's log. */
    static final int KEY_NETFLIX = 4062, KEY_YOUTUBE = 190, KEY_PRIME = 4099, KEY_TCL_CHANNEL = 4020;
    /** Vestel's Netflix button: STEM_1, which the TV hands to its Netflix key receiver (dumpsys window policy). */
    static final int KEY_VESTEL_NETFLIX = KeyEvent.KEYCODE_STEM_1;
    static final int[] KEYS = RemoteKeys.VESTEL ? new int[] {KEY_VESTEL_NETFLIX}
            : new int[] {KEY_NETFLIX, KEY_YOUTUBE, KEY_PRIME, KEY_TCL_CHANNEL};

    /** Bumped by every change: screens compare it to know when to redraw. */
    static volatile int version;

    private static Context app;

    static void init(Context c) {
        app = c.getApplicationContext();
        migrateKeys();   // before anything reads the button choices
        Ui.applyLanguage();   // the language picked on the TV, now that it can be read
    }

    private static SharedPreferences sp() {
        return app.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    private static void put(String key, String value) {
        sp().edit().putString(key, value).apply();
        version++;
    }

    private static void put(String key, boolean value) {
        sp().edit().putBoolean(key, value).apply();
        version++;
    }

    // MARK: - Language and units

    /** "auto", "pt", "en", "es", "de", "ru" or "fr". */
    static String language() {
        String v = app == null ? Config.LANGUAGE : sp().getString("language", Config.LANGUAGE);
        v = v.trim().toLowerCase(Locale.ROOT);
        return v.startsWith("fr") ? "fr" : v.startsWith("ru") ? "ru" : v.startsWith("pt") ? "pt" : v.startsWith("es") ? "es" : v.startsWith("de") ? "de"
                : v.startsWith("en") ? "en" : "auto";
    }

    static void setLanguage(String v) { put("language", v); Ui.applyLanguage(); }

    /** "auto", "C" or "F". */
    static String temperature() {
        String v = sp().getString("temperature", Config.TEMPERATURE).trim().toUpperCase(Locale.ROOT);
        return v.startsWith("F") ? "F" : v.startsWith("C") ? "C" : "auto";
    }

    static void setTemperature(String v) { put("temperature", v); }

    /** "auto" (dark from sunset to sunrise), "light" or "dark". */
    static String theme() {
        String v = sp().getString("theme", "auto");
        if (v.equals("ambiance-album") && !Album.configured()) return "ambiance";
        if (v.equals("ambiance-landscape") && !Nature.hasKey()) return "ambiance";   // a build without Unsplash's key
        return v.equals("light") || v.equals("dark") || v.equals("wall") || v.startsWith("ambiance") ? v : "auto";
    }

    /** The Ambiance home screen: a photo full screen, a big glass clock, the apps in a glass gallery. */
    static boolean ambiance() { return theme().startsWith("ambiance"); }

    /** The photo wall (WallView). */
    static boolean wall() { return theme().equals("wall"); }

    /** Its photo: "weather" (a landscape that matches the weather and the time), "landscape" (mountains) or "album". */
    static String ambianceSource() {
        String t = theme();
        return t.equals("ambiance-landscape") ? "landscape" : t.equals("ambiance-album") ? "album" : "weather";
    }

    static void setTheme(String v) { put("theme", v); }

    // MARK: - City

    static String city() { return sp().getString("city", Config.CITY).trim(); }
    static String latitude() { return sp().getString("latitude", Config.LATITUDE); }
    static String longitude() { return sp().getString("longitude", Config.LONGITUDE); }

    static void setCity(String name, String latitude, String longitude) {
        sp().edit().putString("city", name).putString("latitude", latitude).putString("longitude", longitude).apply();
        version++;
    }

    // MARK: - Widgets and coins

    static boolean weather() { return sp().getBoolean("weather", true); }
    static void setWeather(boolean on) { put("weather", on); }

    /** What the screensaver shows: "nature" (Unsplash), "films" (the picks' images), "both", or "album" (iCloud). */
    static String screensaver() {
        String v = sp().getString("screensaver", "");
        if ((v.equals("nature") || v.equals("both")) && Nature.hasKey()) return v;
        if (v.equals("films")) return v;
        if (v.equals("album") && Album.configured()) return v;
        return Nature.hasKey() ? "nature" : "films";
    }
    static void setScreensaver(String v) { put("screensaver", v); }

    /** The drawer's "Today" card: the quote of the day. */
    static boolean daily() { return sp().getBoolean("daily", true); }

    /** Ambiance: tonight's picks over the apps (the sparkles button in the corner turns them on and off). */
    static boolean ambiancePicks() { return sp().getBoolean("ambiancePicks", false); }
    /** No version bump: the home screen, which asks, already shows it (a bump would rebuild it at the next return). */
    static void setAmbiancePicks(boolean on) { sp().edit().putBoolean("ambiancePicks", on).apply(); }

    /** "Tonight" leaves out the services turned off here (our keys, e.g. "netflix": installed, no subscription). */
    static boolean pickApp(String key) {
        if (app == null || key == null) return true;
        return !("," + sp().getString("picksOff", "") + ",").contains("," + key + ",");
    }

    static void setPickApp(String key, boolean on) {
        List<String> off = new ArrayList<>();
        for (String k : sp().getString("picksOff", "").split(",")) if (!k.isEmpty() && !k.equals(key)) off.add(k);
        if (!on) off.add(key);
        put("picksOff", String.join(",", off));
    }
    static void setDaily(boolean on) { put("daily", on); }

    /** The age counter: a first name and a "yyyy-MM-dd" birth date, set on the TV ("" = off). Only on the TV. */
    static String childName() { return sp().getString("childName", ""); }
    static String childBirth() { return sp().getString("childBirth", ""); }
    static void setChild(String name, String birth) {
        sp().edit().putString("childName", name).putString("childBirth", birth).apply();
        version++;
    }

    /** The drawer's photo card (an iCloud shared album, Album). */
    static boolean photos() { return sp().getBoolean("photos", true); }
    static void setPhotos(boolean on) { put("photos", on); }

    /** How often the photo wall changes its prints, in minutes. */
    static final int[] WALL_EVERY = {5, 10, 15, 30, 60};
    static int wallEvery() { return Math.max(5, Math.min(60, sp().getInt("wallEvery", 60))); }
    static void setWallEvery(int minutes) {
        sp().edit().putInt("wallEvery", minutes).apply();
        version++;
    }

    static boolean quotes() { return sp().getBoolean("quotes", Config.SHOW_CRYPTO); }
    static void setQuotes(boolean on) { put("quotes", on); }

    static boolean coin(int i) { return sp().getBoolean("coin" + i, true); }
    static void setCoin(int i, boolean on) { put("coin" + i, on); }

    // MARK: - Shelf

    /** Packages on the home shelf, in order; null until the user edits it (then the built-in list applies). */
    // MARK: - Kid profile

    /** On: the home screen shows only the kid profile's apps, no picks, drawer or All Apps; the gear asks for the code. */
    static boolean kidMode() { return app != null && sp().getBoolean("kidMode", false); }
    static void setKidMode(boolean on) { put("kidMode", on); }
    static String kidCode() { return sp().getString("kidCode", ""); }
    static void setKidCode(String code) { put("kidCode", code); }
    /** Settings is editing the kid profile's apps: shelf() and setShelf() work on that list meanwhile. */
    static volatile boolean editingKid;

    private static String shelfKey() {
        return kidMode() || editingKid ? "kidShelf" : "shelf";
    }

    static List<String> shelf() {
        String v = sp().getString(shelfKey(), null);
        if (v == null && !shelfKey().equals("shelf")) v = sp().getString("shelf", null);   // until set: the usual apps
        if (v == null) return null;
        List<String> out = new ArrayList<>();
        for (String p : v.split(",")) if (!p.isEmpty()) out.add(p);
        return out;
    }

    static void setShelf(List<String> packages) {
        put(shelfKey(), String.join(",", packages));
    }

    /** The order the home screen just made and already shows: no version bump, as setAmbiancePicks. */
    static void saveShelfOrder(List<String> packages) {
        sp().edit().putString(shelfKey(), String.join(",", packages)).apply();
    }

    // MARK: - Remote buttons

    private static String defaultApp(int keyCode) {
        switch (keyCode) {
            case KEY_NETFLIX: case KEY_VESTEL_NETFLIX: return "com.netflix.ninja";
            case KEY_YOUTUBE: return "com.google.android.youtube.tv";
            case KEY_PRIME: return "com.amazon.amazonvideo.livingroom";
            case KEY_TCL_CHANNEL: return "";
            default: return "";
        }
    }

    // The key service runs in its own small process (:keys), so that a busy home screen can never delay the TV's keys.
    // SharedPreferences are not shared between processes, so these few values live in a tiny file both processes read.
    // The service asks on every key: the values stay in memory and the file is read again only when it changes.
    private static File keysFile() {
        return new File(app.getFilesDir(), "remote-keys.txt");
    }

    private static final String[] keyApps = new String[KEYS.length];   // null = the default
    private static long keysStamp = Long.MIN_VALUE;

    /** A temporary file per process (two can start together after an update), synced before it replaces the old one. */
    private static boolean writeKeys(String text) {
        File tmp = new File(app.getFilesDir(), "remote-keys." + android.os.Process.myPid() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        return tmp.renameTo(keysFile());
    }

    /** Choices saved before they moved to the file (in SharedPreferences) are copied there once. */
    private static void migrateKeys() {
        if (keysFile().exists()) return;
        SharedPreferences old = sp();
        boolean any = false;
        for (int key : KEYS) any |= old.contains("key" + key);
        if (!any) return;
        StringBuilder sb = new StringBuilder();
        for (int key : KEYS) sb.append(key).append('=').append(old.getString("key" + key, defaultApp(key))).append('\n');
        writeKeys(sb.toString());
    }

    /** Package the key opens ("" = nothing). */
    static String keyApp(int keyCode) {
        synchronized (keyApps) {
            File f = keysFile();
            long stamp = f.lastModified() * 31 + f.length();   // 0 without the file: every key opens its default
            if (stamp != keysStamp) {
                keysStamp = stamp;
                java.util.Arrays.fill(keyApps, null);
                if (stamp != 0) {
                    try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                        String line;
                        while ((line = r.readLine()) != null) {
                            for (int i = 0; i < KEYS.length; i++) {
                                String prefix = KEYS[i] + "=";
                                if (line.startsWith(prefix)) keyApps[i] = line.substring(prefix.length());
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
            }
            for (int i = 0; i < KEYS.length; i++) if (KEYS[i] == keyCode && keyApps[i] != null) return keyApps[i];
            return defaultApp(keyCode);
        }
    }

    static void setKeyApp(int keyCode, String pkg) {
        StringBuilder sb = new StringBuilder();
        for (int key : KEYS) sb.append(key).append('=').append(key == keyCode ? pkg : keyApp(key)).append('\n');
        if (writeKeys(sb.toString())) version++;
    }
}
