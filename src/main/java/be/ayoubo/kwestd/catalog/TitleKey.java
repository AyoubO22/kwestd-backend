package be.ayoubo.kwestd.catalog;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Same game, different spellings: "Call of Duty®: Black Ops" and "call of duty black ops" share a key. */
public final class TitleKey {

    // Steam lists the two halves of some games separately.
    private static final Pattern MODE = Pattern.compile("\\s+-\\s+(multiplayer|singleplayer|single player)$");
    private static final Pattern MARKS = Pattern.compile("[™®©]");
    private static final Pattern NOT_ALPHANUMERIC = Pattern.compile("[^\\p{L}\\p{N}]");

    private TitleKey() {}

    /** Empty when the title has no letter or digit. */
    public static String of(String title) {
        // Before NFKD, which would turn ™ into the letters "TM".
        String key = MARKS.matcher(title).replaceAll("").strip().toLowerCase(Locale.ROOT);
        key = MODE.matcher(key).replaceFirst("").replace("&", "and");
        return NOT_ALPHANUMERIC.matcher(Normalizer.normalize(key, Normalizer.Form.NFKD)).replaceAll("");
    }
}
