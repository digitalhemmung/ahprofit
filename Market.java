package de.ahprofit;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Liest die Preistabelle des offiziellen HugoSMP-Markts (hugosmp.net/en/market). */
public final class Market {
    /** Preise pro Stueck, -1 = keine Angabe. */
    public record Row(double sold, double offer, double order, long soldYesterday) {}

    private static final String URL = "https://www.hugosmp.net/en/market/?page=";
    private static final Pattern ROW = Pattern.compile("(?s)<tr[^>]*>\\s*<th[^>]*>\\s*<a[^>]*href=\"[^\"]*/market/([a-z0-9-]+)/\"(.*?)</tr>");
    private static final Pattern CELL = Pattern.compile("(?s)<td[^>]*>(.*?)</td>");

    public static Map<String, Row> parse(String html) {
        Map<String, Row> rows = new HashMap<>();
        Matcher m = ROW.matcher(html);
        while (m.find()) {
            List<String> cells = new ArrayList<>();
            Matcher c = CELL.matcher(m.group(2));
            while (c.find()) cells.add(c.group(1).replaceAll("<[^>]*>", "").trim());
            if (cells.size() < 4) continue;
            // Slug "golden-apple" entspricht der Item-ID "golden_apple"
            rows.put(m.group(1).replace('-', '_'), new Row(number(cells.get(0)), number(cells.get(1)),
                number(cells.get(2)), (long) Math.max(0, number(cells.get(3)))));
        }
        return rows;
    }

    /** "$1.05B", "$20,000", "13,241", "none" */
    static double number(String text) {
        String t = text.replace("$", "").replace(",", "").trim();
        if (t.isEmpty()) return -1;
        double factor = switch (t.charAt(t.length() - 1)) {
            case 'K' -> 1e3;
            case 'M' -> 1e6;
            case 'B' -> 1e9;
            default -> 1;
        };
        if (factor > 1) t = t.substring(0, t.length() - 1);
        try {
            return Double.parseDouble(t) * factor;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Laedt alle Seiten. Blockiert, also nie im Spiel-Thread aufrufen. */
    public static Map<String, Row> download() throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
        Map<String, Row> all = new HashMap<>();
        for (int page = 1; page <= 30; page++) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(URL + page))
                .header("User-Agent", "ahprofit-mod/2.0").timeout(Duration.ofSeconds(15)).build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
            Map<String, Row> rows = parse(response.body());
            all.putAll(rows);
            if (rows.isEmpty() || !response.body().contains("page=" + (page + 1))) break;
            Thread.sleep(500);   // die Seite nicht belasten
        }
        if (all.isEmpty()) throw new IOException("Keine Preise gefunden, Seite wurde wohl umgebaut");
        return all;
    }
}
