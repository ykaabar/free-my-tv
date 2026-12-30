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
        System.out.println("app: ok");
    }
}
