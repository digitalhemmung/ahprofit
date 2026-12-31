package de.ahprofit;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class AhProfit implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("ahprofit");

    private final Properties config = new Properties();
    private Map<String, Market.Row> prices = Map.of();
    private long loadedAt;
    private boolean loading;
    private boolean sortPerPiece;
    private String status = "";

    private record Deal(String id, double cost, double sell, double profit, long sold) {}

    @Override
    public void onInitializeClient() {
        loadConfig();

        // Aenderbar unter Optionen > Steuerung > Tastenbelegung > Sonstiges
        KeyMapping openKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "AH Profit öffnen", InputConstants.Type.KEYBOARD, InputConstants.KEY_K, KeyMapping.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openKey.consumeClick()) open(client);
        });

        ItemTooltipCallback.EVENT.register((stack, context, type, lines) -> {
            if (isSpecial(stack)) return;
            Market.Row row = prices.get(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath());
            if (row == null) return;
            lines.add(Component.literal("§7Verkauft zu: §f" + money(row.sold()) + " §7(gestern " + row.soldYesterday() + " Stk)"));
            lines.add(Component.literal("§7Angebote ab: §f" + money(row.offer()) + " §7Orders bis: §f" + money(row.order())));
            if (sellPrice(row) > 0 && row.order() > 0) {
                lines.add(Component.literal("§7Order → AH: " + signed(profit(row)) + " §7/Stk"));
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registries) -> dispatcher.register(
            ClientCommands.literal("ahp")
                .executes(c -> {
                    show(text -> c.getSource().sendFeedback(Component.literal(text)));
                    return 1;
                })
                .then(ClientCommands.literal("top").executes(c -> {
                    show(text -> c.getSource().sendFeedback(Component.literal(text)));
                    return 1;
                }))
                .then(ClientCommands.literal("update").executes(c -> {
                    load(text -> c.getSource().sendFeedback(Component.literal(text)), false);
                    return 1;
                }))
                .then(ClientCommands.literal("reload").executes(c -> {
                    loadConfig();
                    c.getSource().sendFeedback(Component.literal("Config neu geladen."));
                    return 1;
                }))));
    }

    private void open(Minecraft client) {
        AhScreen screen = new AhScreen();
        if (System.currentTimeMillis() - loadedAt > (long) (number("maxAgeMinutes") * 60_000)) reload(client);
        client.gui.setScreen(screen);
    }

    private void reload(Minecraft client) {
        load(message -> {
            status = message;
            if (client.gui.screen() instanceof AhScreen current) current.refresh();
        }, false);
    }

    private class AhScreen extends Screen {
        AhScreen() {
            super(Component.literal("AH Profit"));
        }

        void refresh() {
            rebuildWidgets();
        }

        @Override
        protected void init() {
            int left = Math.max(10, width / 2 - 200);
            line(left, 10, "§lAH Profit §r§7- per Order kaufen, im AH verkaufen");
            line(left, 22, "§7" + status);
            int y = 36;
            for (String row : prices.isEmpty() ? List.of("Noch keine Preise geladen.") : top()) {
                line(left, y, row);
                y += 14;
            }
            button(width / 2 - 155, "Aktualisieren", () -> reload(minecraft));
            button(width / 2 - 50, sortPerPiece ? "Sortiert: je Stück" : "Sortiert: gesamt", () -> {
                sortPerPiece = !sortPerPiece;
                refresh();
            });
            button(width / 2 + 55, "Schließen", () -> onClose());
        }

        private void line(int x, int y, String text) {
            addRenderableWidget(new StringWidget(x, y, width - x, 10, Component.literal(text), font));
        }

        private void button(int x, String text, Runnable action) {
            addRenderableWidget(Button.builder(Component.literal(text), b -> action.run())
                .bounds(x, height - 28, 100, 20).build());
        }

        @Override
        public boolean isPauseScreen() {
            return false;
        }
    }

    /** Zeigt die Top 10, laedt vorher neu wenn die Preise alt sind. */
    private void show(Consumer<String> chat) {
        long maxAge = (long) (number("maxAgeMinutes") * 60_000);
        if (System.currentTimeMillis() - loadedAt > maxAge) load(chat, true);
        else top().forEach(chat);
    }

    private void load(Consumer<String> chat, boolean thenShow) {
        if (loading) {
            chat.accept("Preise werden noch geladen...");
            return;
        }
        loading = true;
        chat.accept("Lade Marktpreise (ca. 20 Sekunden)...");
        Thread thread = new Thread(() -> {
            try {
                Map<String, Market.Row> result = Market.download();
                Minecraft.getInstance().execute(() -> {
                    prices = result;
                    loadedAt = System.currentTimeMillis();
                    loading = false;
                    chat.accept(result.size() + " Preise geladen.");
                    if (thenShow) top().forEach(chat);
                });
            } catch (Exception e) {
                LOG.warn("Markt nicht geladen", e);
                Minecraft.getInstance().execute(() -> {
                    loading = false;
                    chat.accept("§cMarkt nicht erreichbar: " + e.getMessage());
                });
            }
        }, "ahprofit-market");
        thread.setDaemon(true);
        thread.start();
    }

    /** Vorsichtig: der kleinere Wert aus echtem Verkaufspreis und billigstem Angebot. */
    private static double sellPrice(Market.Row row) {
        if (row.sold() <= 0) return -1;
        return row.offer() > 0 ? Math.min(row.sold(), row.offer()) : row.sold();
    }

    /** Per Order einkaufen (inkl. Erstellgebuehr), auf /ah verkaufen (Einstellgebuehr + Steuer). */
    private double profit(Market.Row row) {
        double sell = sellPrice(row);
        double tax = TaxTable.percent(config.getProperty("ahTaxTiers"), sell);
        return sell * (1 - (number("ahListingFeePercent") + tax) / 100) - row.order() * (1 + number("orderCreateFeePercent") / 100);
    }

    private List<String> top() {
        List<Deal> deals = new ArrayList<>();
        prices.forEach((id, row) -> {
            if (row.order() <= 0 || sellPrice(row) <= 0 || row.soldYesterday() < number("minSoldYesterday")) return;
            if (row.order() > number("maxBuyPrice")) return;
            double profit = profit(row);
            if (profit > 0) deals.add(new Deal(id, row.order(), sellPrice(row), profit, row.soldYesterday()));
        });
        // Gewinn mal Verkaufszahl: lohnend UND gefragt
        Comparator<Deal> order = Comparator.comparingDouble((Deal d) -> sortPerPiece ? d.profit : d.profit * d.sold);
        deals.sort(order.reversed());
        if (deals.isEmpty()) return List.of("Gerade kein Item mit Gewinn.");
        return deals.stream().limit(10).map(d -> "§f" + d.id + "§7: Order " + money(d.cost) + " → AH " + money(d.sell)
            + " = " + signed(d.profit) + " §7(" + d.sold + " verkauft)").toList();
    }

    /** Verzauberte, beschaedigte und befuellbare Items sind nicht vergleichbar. */
    private static boolean isSpecial(ItemStack stack) {
        return stack.isEnchanted() || stack.isDamaged()
            || stack.has(DataComponents.STORED_ENCHANTMENTS) || stack.has(DataComponents.CONTAINER);
    }

    private static String money(double v) {
        return v < 0 ? "-" : String.format(Locale.GERMANY, "%,.0f $", v);
    }

    private static String signed(double v) {
        return (v > 0 ? "§a+" : "§c") + String.format(Locale.GERMANY, "%,.0f $", v);
    }

    private double number(String key) {
        return Double.parseDouble(config.getProperty(key));
    }

    private void loadConfig() {
        // Steuerstufen: "bisBetrag:Prozent,...", "*" = alles darueber
        config.setProperty("ahListingFeePercent", "1");
        config.setProperty("ahTaxTiers", "10000:1,*:1");
        config.setProperty("orderCreateFeePercent", "0");
        config.setProperty("minSoldYesterday", "50");
        config.setProperty("maxBuyPrice", "1000000000000");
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
