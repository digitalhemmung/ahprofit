package de.ahprofit;

import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Liest Geldbetraege wie "7.680 $", "$1,5k" oder "Preis: 2.5M" aus Lore-Zeilen. */
public final class PriceParser {
    private static final String NUM = "(\\d+(?:[.,]\\d+)*)\\s?((?i:mio|mrd|[kmb])(?![\\p{L}]))?";
    private static final Pattern DOLLAR = Pattern.compile("\\$\\s?" + NUM + "|" + NUM + "\\s?\\$");
    private static final Pattern KEYWORD = Pattern.compile("(?i)(?:preis|price)\\D{0,12}?" + NUM);
    // Summen und Guthaben sind nicht der Stueckpreis
    private static final Pattern IGNORE = Pattern.compile("(?i)gesamt|total|bezahlt|paid|guthaben|steuer|tax");

    public static OptionalDouble find(List<String> lines) {
        for (Pattern p : new Pattern[] {KEYWORD, DOLLAR}) {
            for (String raw : lines) {
                String line = raw.replaceAll("\u00a7.", "");
                if (IGNORE.matcher(line).find()) continue;
                Matcher m = p.matcher(line);
                if (!m.find()) continue;
                int g = m.group(1) != null ? 1 : 3;
                return OptionalDouble.of(number(m.group(g), m.group(g + 1)));
            }
        }
        return OptionalDouble.empty();
    }

    static double number(String digits, String suffix) {
        if (suffix == null) {
            // "7.680" und "7,680" sind Tausender, "12,5" ist eine Kommazahl
            if (digits.matches("\\d{1,3}([.,]\\d{3})+")) return Double.parseDouble(digits.replaceAll("[.,]", ""));
            int cut = Math.max(digits.lastIndexOf('.'), digits.lastIndexOf(','));
            if (cut < 0) return Double.parseDouble(digits);
            return Double.parseDouble(digits.substring(0, cut).replaceAll("[.,]", "") + "." + digits.substring(cut + 1));
        }
        double value = Double.parseDouble(digits.replace(',', '.'));
        return value * switch (suffix.toLowerCase(Locale.ROOT)) {
            case "k" -> 1e3;
            case "m", "mio" -> 1e6;
            default -> 1e9;
        };
    }
}
