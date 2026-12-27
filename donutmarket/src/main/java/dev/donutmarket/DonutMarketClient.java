package dev.donutmarket;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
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

    private int ticks;

    /** Only looks at an auction page you opened yourself. Never clicks or sends anything. */
    private void readAuction(Minecraft client) {
        var server = client.getCurrentServer();
        if (server == null || !server.ip.toLowerCase().contains("donutsmp")) return;
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> screen)) return;
        if (!screen.getTitle().getString().toLowerCase().contains("auction")) return;
        var slots = screen.getMenu().slots;
        List<Market.Sale> page = new ArrayList<>();
        for (int i = 0; i < slots.size() - 36; i++) {       // skip your own inventory
            ItemStack stack = slots.get(i).getItem();
            ItemLore lore = stack.get(DataComponents.LORE);
            if (stack.isEmpty() || lore == null || stack.isEnchanted()) continue;
            String item = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            List<String> lines = lore.lines().stream().map(Component::getString).toList();
            double total = Market.readPrice(lines);
            if (total <= 0 || item.contains("shulker_box")) continue;
            page.add(new Market.Sale(item, total / stack.getCount(), stack.getCount(), Market.readSeller(lines)));
        }
        if (page.isEmpty()) return;
        worker.submit(() -> {
            List<String> alerts = market.observe(page).stream().limit(5).toList();
            client.execute(() -> {
                if (client.player != null)
                    alerts.forEach(a -> client.player.sendSystemMessage(Component.literal("[Market] " + a)));
            });
        });
    }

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
            if (++ticks % 10 == 0) readAuction(client);
            while (open.consumeClick()) {
                if (client.gui.screen() == null) client.gui.setScreen(new MarketScreen(this, market));
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(literal("market")
            .then(simple("seen", () -> List.of(market.status())))
            .then(simple("metas", () -> market.metas()))
            .then(simple("trends", () -> market.trends()))
            .then(simple("flips", () -> market.flips()))
            .then(simple("crafts", () -> market.crafts()))
            .then(simple("rich", () -> market.rich())
                .then(argument("item", StringArgumentType.word()).executes(c -> run(c, () -> {
                    market.data.rich.add(word(c, "item"));
                    market.save();
                    return List.of("Added.");
                }))))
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

    }
}
