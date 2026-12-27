package dev.donutmarket;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

/** Chat commands only. The mod never clicks, moves, buys or sells anything. */
public class DonutMarketClient implements ClientModInitializer {
    private Market market;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "donutmarket");
        t.setDaemon(true);
        return t;
    });

    interface Job { List<String> run() throws Exception; }

    /** Runs market work off the game thread, then hands the text back to it. */
    void load(Job job, Consumer<List<String>> done) {
        worker.submit(() -> {
            List<String> result;
            try { result = job.run(); }
            catch (Exception e) { result = List.of("Error: " + e.getMessage()); }
            List<String> lines = result;
            Minecraft.getInstance().execute(() -> done.accept(lines));
        });
    }

    private static void say(FabricClientCommandSource src, List<String> lines) {
        if (lines.isEmpty()) src.sendFeedback(Component.literal("[Market] Nothing found yet. Run /market scan."));
        for (String line : lines) src.sendFeedback(Component.literal("[Market] " + line));
    }

    private int run(CommandContext<FabricClientCommandSource> c, Job job) {
        FabricClientCommandSource src = c.getSource();
        load(job, lines -> say(src, lines));
        return 1;
    }

    private static String word(CommandContext<FabricClientCommandSource> c, String name) {
        return StringArgumentType.getString(c, name);
    }

    private static double number(CommandContext<FabricClientCommandSource> c) {
        return DoubleArgumentType.getDouble(c, "number");
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> simple(String name, Job job) {
        return literal(name).executes(c -> run(c, job));
    }

    private LiteralArgumentBuilder<FabricClientCommandSource> farmLine(String name, boolean output) {
        return literal(name).then(argument("farm", StringArgumentType.word())
            .then(argument("item", StringArgumentType.word())
            .then(argument("number", DoubleArgumentType.doubleArg(0)).executes(c -> run(c, () -> {
                Market.Farm f = market.data.farms.get(word(c, "farm"));
                if (f == null) return List.of("Make it first: /market farm add <name> <buildCost>");
                var map = output ? f.out : f.in;
                map.put(Market.id(word(c, "item")), number(c));
                market.save();
                return List.of("Saved.");
            })))));
    }

    @Override
    public void onInitializeClient() {
        market = new Market(FabricLoader.getInstance().getConfigDir().resolve("donutmarket.json"));

        KeyMapping open = KeyMappingHelper.registerKeyMapping(
            new KeyMapping("key.donutmarket.open", InputConstants.KEY_J, KeyMapping.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (open.consumeClick()) {
                if (client.gui.screen() == null) client.gui.setScreen(new MarketScreen(this, market));
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(literal("market")
            .then(literal("key").then(argument("key", StringArgumentType.greedyString()).executes(c -> run(c, () -> {
                market.data.key = word(c, "key").trim();
                market.save();
                return List.of("Key saved. Now run /market scan");
            }))))
            .then(simple("scan", () -> {
                List<String> t = market.scan();
                return t.isEmpty() ? List.of("Scan done. Spikes need 4+ scans of history.") : t;
            }))
            .then(simple("metas", () -> market.metas()))
            .then(simple("trends", () -> market.trends()))
            .then(simple("flips", () -> market.flips()))
            .then(simple("crafts", () -> market.crafts()))
            .then(simple("rich", () -> market.rich()))
            .then(literal("price").then(argument("item", StringArgumentType.word())
                .executes(c -> run(c, () -> List.of(market.priceLine(Market.id(word(c, "item"))))))))
            .then(literal("setprice").then(argument("item", StringArgumentType.word())
                .then(argument("number", DoubleArgumentType.doubleArg(0)).executes(c -> run(c, () -> {
                    String item = Market.id(word(c, "item"));
                    if (number(c) == 0) market.data.manual.remove(item);
                    else market.data.manual.put(item, number(c));
                    market.save();
                    return List.of(market.priceLine(item));
                })))))
            .then(literal("farm")
                .then(literal("add").then(argument("farm", StringArgumentType.word())
                    .then(argument("number", DoubleArgumentType.doubleArg(0)).executes(c -> run(c, () -> {
                        market.data.farms.computeIfAbsent(word(c, "farm"), k -> new Market.Farm()).buildCost = number(c);
                        market.save();
                        return List.of("Farm saved. Add outputs and inputs next.");
                    })))))
                .then(farmLine("output", true))
                .then(farmLine("input", false))
                .then(literal("remove").then(argument("farm", StringArgumentType.word()).executes(c -> run(c, () -> {
                    market.data.farms.remove(word(c, "farm"));
                    market.save();
                    return List.of("Removed.");
                }))))
                .then(literal("check").executes(c -> run(c, () -> market.data.farms.keySet().stream()
                        .flatMap(n -> market.farm(n).stream()).toList()))
                    .then(argument("farm", StringArgumentType.word())
                        .executes(c -> run(c, () -> market.farm(word(c, "farm")))))))
        ));

        // Rescan every 10 minutes and announce spikes and dips.
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "donutmarket-timer");
            t.setDaemon(true);
            return t;
        });
        timer.scheduleWithFixedDelay(() -> worker.submit(() -> {
            Minecraft mc = Minecraft.getInstance();
            var server = mc.getCurrentServer();
            if (market.data.key.isEmpty() || server == null || !server.ip.toLowerCase().contains("donutsmp")) return;
            try {
                List<String> alerts = market.scan().stream().limit(5).toList();
                mc.execute(() -> {
                    if (mc.player != null) alerts.forEach(a -> mc.player.sendSystemMessage(Component.literal("[Market] " + a)));
                });
            } catch (Exception ignored) {} // try again next round
        }), 10, 10, TimeUnit.MINUTES);
    }
}
