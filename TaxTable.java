package de.ahprofit;

/** Format: "10000:1,100000:2,*:3" = bis 10.000 $ 1 %, bis 100.000 $ 2 %, darueber 3 %. */
public final class TaxTable {
    public static double percent(String tiers, double amount) {
        double last = 0;
        for (String tier : tiers.split(",")) {
            String[] parts = tier.split(":");
            last = Double.parseDouble(parts[1].trim());
            String limit = parts[0].trim();
            if (limit.equals("*") || amount <= Double.parseDouble(limit)) break;
        }
        return last;
    }
}
