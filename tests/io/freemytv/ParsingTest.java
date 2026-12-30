package io.freemytv;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** What the home screen makes of the outside world's answers, without a TV: tests/run.sh. */
public class ParsingTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static String service(String name) {
        String[] s = Recs.service(name);
        return s == null ? "" : s[1];
    }

    /** Open-Meteo's answer with these 15-minute rains, the first quarter having begun at `now`. */
    private static HomeData.Weather weather(long now, double... rain) throws Exception {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("Europe/Paris"));
        StringBuilder times = new StringBuilder(), mm = new StringBuilder();
        for (int i = 0; i < rain.length; i++) {
            times.append(i == 0 ? "" : ",").append('"').append(f.format(new Date(now + i * 900_000L))).append('"');
            mm.append(i == 0 ? "" : ",").append(rain[i]);
        }
        return HomeData.parseWeather("{\"timezone\":\"Europe/Paris\",\"current\":{\"temperature_2m\":8.4,\"weather_code\":3,\"is_day\":0},"
                + "\"daily\":{\"temperature_2m_max\":[9],\"temperature_2m_min\":[2],\"sunrise\":[\"2026-12-30T08:43\"],\"sunset\":[\"2026-12-30T17:03\"]},"
                + "\"minutely_15\":{\"time\":[" + times + "],\"precipitation\":[" + mm + "]}}");
    }

    public static void main(String[] args) throws Exception {
        long now = System.currentTimeMillis() / 60_000 * 60_000;
        HomeData.Weather dry = weather(now, 0, 0, 0), soon = weather(now, 0, 0, 0.4), wet = weather(now, 0.4, 0.2, 0);
        check(dry.temp == 8.4 && dry.code == 3 && !dry.isDay, "current weather");
        check(dry.sunset == 1798646580_000L, "sunset is in the city's time, not the TV's: " + dry.sunset);
        check(!dry.raining && dry.rainStarts == 0 && dry.rainStops == 0, "dry");
        check(!soon.raining && soon.rainStarts == now + 1_800_000, "rain in 30 min");
        check(wet.raining && wet.rainStops == now + 1_800_000, "rain stops in 30 min");

        check(service("Netflix Standard with Ads").equals("netflix"), "Netflix with ads");
        check(service("HBO Max").equals("max") && service("TFOU Max Amazon Channel").isEmpty(), "Max, not TFOU Max");
        check(service("Apple TV+").equals("appletv") && service("Apple TV").equals("appletv"), "Apple TV, by both its names");

        SimpleDateFormat local = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        long end = local.parse("2026-12-31 00:20").getTime();
        check(!Recs.onAir("2026-12-30", end, local.parse("2026-12-30 16:59").getTime()), "TV: before 5 pm");
        check(Recs.onAir("2026-12-30", end, local.parse("2026-12-30 17:00").getTime()), "TV: from 5 pm");
        check(Recs.onAir("2026-12-30", end, local.parse("2026-12-31 00:10").getTime()), "TV: past midnight");
        check(!Recs.onAir("2026-12-30", end, end), "TV: over");
        check(!Recs.onAir("", end, end - 1), "TV: no file yet");
        // The photo wall: slots 0 and 4 are portraits, 1 and 3 landscapes, 2 takes either.
        int[] five = WallView.choose(new float[] {1.5f, 0.75f, 1.5f, 0.75f, 1f}, 0);
        check(java.util.Arrays.equals(five, new int[] {1, 0, 4, 2, 3}), "wall: each print its shape: " + java.util.Arrays.toString(five));
        int[] two = WallView.choose(new float[] {1.5f, 1.5f}, 1);
        check(java.util.Arrays.equals(two, new int[] {1, 0, -1, -1, -1}), "wall: an album of two: " + java.util.Arrays.toString(two));
        check(WallView.choose(new float[0], 0)[0] == -1, "wall: an empty album");
        boolean[] all = {true, true, true, true, true}, none = new boolean[5];
        check(WallView.next(0, 1, 0, all) == 1 && WallView.next(1, 0, 1, all) == 2 && WallView.next(2, 1, 0, all) == 3
                && WallView.next(3, 0, -1, all) == 4 && WallView.next(4, -1, 0, all) == 1, "wall: the arrows");
        check(WallView.next(0, 0, 1, all) == -1 && WallView.next(3, 0, 1, all) == -1, "wall: down to the words");
        check(WallView.above(120, all) == 0 && WallView.above(1700, all) == 3 && WallView.above(120, none) == -1, "wall: up from the words");
        check(Album.day("2026-08-14T10:20:30Z") == 1786702830_000L && Album.day("") == 0, "album: dates");
        System.out.println("app: ok");
    }
}
