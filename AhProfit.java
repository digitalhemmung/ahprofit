package de.ahprofit;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Properties;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class AhProfit implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("ahprofit");

    private static final int MIN_OFFERS = 3;

    private record Price(double value, int offers, int screen, long time) {
        boolean safe() {
            return offers >= MIN_OFFERS;
        }
    }

    private final Map<String, Price> ah = new HashMap<>();      // typischer Preis der billigsten Angebote
    private final Map<String, Price> order = new HashMap<>();   // typischer Preis der hoechsten Orders
    private final Properties config = new Properties();
    private boolean debug;

    @Override
    public void onInitializeClient() {
        loadConfig();

        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (screen instanceof AbstractContainerScreen<?> container) {
                int[] ticks = {0};
                ScreenEvents.afterTick(screen).register(s -> {
                    // Server fuellt das Menue verzoegert, darum regelmaessig neu lesen
                    if (++ticks[0] % 10 == 0) readByTitle(container);
                });
            }
        });

        ItemTooltipCallback.EVENT.register((stack, context, type, lines) -> {
            if (isSpecial(stack)) return;
            String id = id(stack);
            Price a = fresh(ah.get(id));
            Price o = fresh(order.get(id));
            if (a != null) lines.add(Component.literal("§7AH: §f" + money(a.value) + " /Stk" + warning(a)));
            if (o != null) lines.add(Component.literal("§7Order: §f" + money(o.value) + " /Stk" + warning(o)));
            if (a != null && o != null) {
                lines.add(Component.literal("§7Order → AH: " + signed(flip(a.value, o.value))));
                lines.add(Component.literal("§7AH → Order: " + signed(reverse(a.value, o.value))));
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registries) -> dispatcher.register(
            ClientCommands.literal("ahp")
                .then(ClientCommands.literal("top").executes(c -> {
                    List<String> rows = top();
                    if (rows.isEmpty()) rows = List.of("Noch keine sicheren Daten. Oeffne /ah und /order fuer dasselbe Item (je mind. 3 Angebote).");
                    rows.forEach(r -> c.getSource().sendFeedback(Component.literal(r)));
                    return 1;
                }))
                .then(ClientCommands.literal("clear").executes(c -> {
                    ah.clear();
                    order.clear();
                    c.getSource().sendFeedback(Component.literal("Preise geloescht."));
                    return 1;
                }))
                .then(ClientCommands.literal("debug").executes(c -> {
                    debug = !debug;
                    c.getSource().sendFeedback(Component.literal("Debug " + (debug ? "an (siehe latest.log)" : "aus")));
                    return 1;
                }))
                .then(ClientCommands.literal("reload").executes(c -> {
                    loadConfig();
                    c.getSource().sendFeedback(Component.literal("Config neu geladen."));
                    return 1;
                }))));
    }

    private void readByTitle(AbstractContainerScreen<?> screen) {
        String title = screen.getTitle().getString().toLowerCase(Locale.ROOT);
        boolean isOrder = title.matches(config.getProperty("orderTitle"));
        boolean isAh = !isOrder && title.matches(config.getProperty("ahTitle"));
        if (debug) LOG.info("Menue-Titel: '{}' (order={}, ah={})", title, isOrder, isAh);
        if (isOrder || isAh) read(screen, isAh);
    }

    private void read(AbstractContainerScreen<?> screen, boolean isAh) {
        Map<String, List<Double>> seen = new HashMap<>();
        for (Slot slot : screen.getMenu().slots) {
            if (slot.container instanceof Inventory) continue;   // eigenes Inventar
            ItemStack stack = slot.getItem();
            if (stack.isEmpty() || isSpecial(stack)) continue;

            ItemLore lore = stack.get(DataComponents.LORE);
            if (lore == null) continue;
            List<String> lines = lore.lines().stream().map(Component::getString).toList();
            if (debug) LOG.info("{} x{}: {}", id(stack), stack.getCount(), lines);

            OptionalDouble found = PriceParser.find(lines);
            if (found.isEmpty()) continue;
            double price = found.getAsDouble();
            boolean perStack = Boolean.parseBoolean(config.getProperty(isAh ? "ahPriceIsPerStack" : "orderPriceIsPerStack"));
            if (perStack) price /= stack.getCount();
            seen.computeIfAbsent(id(stack), k -> new ArrayList<>()).add(price);
        }

        Map<String, Price> map = isAh ? ah : order;
        int screenId = System.identityHashCode(screen);
        long now = System.currentTimeMillis();
        seen.forEach((id, prices) -> {
            prices.sort(isAh ? Comparator.<Double>naturalOrder() : Comparator.<Double>reverseOrder());
            // Zweitbester Preis = Median der besten 3, ein einzelner Ausreisser zaehlt nicht
            Price next = new Price(prices.get(Math.min(1, prices.size() - 1)), prices.size(), screenId, now);
            Price old = fresh(map.get(id));
            // Neu geoeffnetes Menue ersetzt alte Preise; beim Blaettern bleibt der beste
            boolean replace = old == null || old.screen != screenId || (next.safe() && !old.safe())
                || (next.safe() == old.safe() && (isAh ? next.value <= old.value : next.value >= old.value));
            if (replace) map.put(id, next);
        });
    }

    /** Per Order einkaufen (inkl. Erstellgebuehr), auf /ah verkaufen (Einstellgebuehr + Steuer). */
    private double flip(double ahPrice, double orderPrice) {
        double income = ahPrice * (1 - percent("ahListingFeePercent") - tax("ahTaxTiers", ahPrice));
        return income - orderPrice * (1 + percent("orderCreateFeePercent"));
    }

    /** Auf /ah kaufen, in eine Order liefern (Liefersteuer). */
    private double reverse(double ahPrice, double orderPrice) {
        return orderPrice * (1 - tax("orderTaxTiers", orderPrice)) - ahPrice;
    }

    private double tax(String key, double amount) {
        return TaxTable.percent(config.getProperty(key), amount) / 100.0;
    }

    private List<String> top() {
        List<Map.Entry<String, Double>> profits = new ArrayList<>();
        ah.forEach((id, a) -> {
            Price o = order.get(id);
            if (fresh(a) != null && fresh(o) != null && a.safe() && o.safe()) profits.add(Map.entry(id, flip(a.value, o.value)));
        });
        profits.sort(Map.Entry.comparingByValue(Comparator.reverseOrder()));
        return profits.stream().limit(10).map(e -> "§7" + e.getKey().replace("minecraft:", "")
            + "§7: Order " + money(order.get(e.getKey()).value)
            + " → AH " + money(ah.get(e.getKey()).value)
            + " = " + signed(e.getValue()) + "§7 /Stk").toList();
    }

    private static String warning(Price p) {
        return p.safe() ? "" : " §e(unsicher: nur " + p.offers + ")";
    }

    private Price fresh(Price p) {
        double minutes = Double.parseDouble(config.getProperty("maxAgeMinutes"));
        return p != null && System.currentTimeMillis() - p.time < minutes * 60_000 ? p : null;
    }

    private double percent(String key) {
        return Double.parseDouble(config.getProperty(key)) / 100.0;
    }

    /** Verzauberte, beschaedigte und befuellbare Items sind nicht vergleichbar. */
    private static boolean isSpecial(ItemStack stack) {
        return stack.isEnchanted() || stack.isDamaged()
            || stack.has(DataComponents.STORED_ENCHANTMENTS) || stack.has(DataComponents.CONTAINER);
    }

    private static String id(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private static String money(double v) {
        return String.format(Locale.GERMANY, "%,.2f $", v);
    }

    private static String signed(double v) {
        return (v > 0 ? "§a+" : "§c") + money(v);
    }

    private void loadConfig() {
        config.setProperty("ahTitle", ".*(auktion|auction|\\bah\\b).*");
        config.setProperty("orderTitle", ".*(order|auftr).*");
        config.setProperty("ahPriceIsPerStack", "true");
        config.setProperty("orderPriceIsPerStack", "false");
        // Steuerstufen: "bisBetrag:Prozent,...", "*" = alles darueber
        config.setProperty("ahListingFeePercent", "1");
        config.setProperty("ahTaxTiers", "10000:1,*:1");
        config.setProperty("orderCreateFeePercent", "0");
        config.setProperty("orderTaxTiers", "*:0");
        config.setProperty("maxAgeMinutes", "30");
        Path file = FabricLoader.getInstance().getConfigDir().resolve("ahprofit.properties");
        try {
            if (Files.exists(file)) {
                try (Reader in = Files.newBufferedReader(file)) { config.load(in); }
            } else {
                try (Writer out = Files.newBufferedWriter(file)) { config.store(out, "AH Profit"); }
            }
        } catch (IOException e) {
            LOG.warn("Config nicht lesbar", e);
        }
    }
}
