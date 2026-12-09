package fixture.plugins;

import java.util.Locale;
import java.util.regex.Pattern;

/** Reachable only through members that a blanket registration turns into roots. */
public final class Unused {
    private Unused() {}

    public static String repeat(String text, int times) {
        return Pattern.compile("(?<=.)").splitAsStream(text.repeat(Math.max(times, 0))).reduce("", String::concat);
    }

    public static String format(String pattern, Object value) {
        return String.format(Locale.ROOT, pattern, value);
    }
}
