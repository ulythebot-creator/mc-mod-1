package dev.donutmarket;

import java.util.*;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Sidebar on the left, scrolling panel on the right. */
public class MarketScreen extends Screen {
    private static final String[] TABS = {"Metas", "New meta", "Old meta", "Beginner meta",
        "Baltop meta", "Flips", "Spikes & dips", "Crafts", "My farms", "Setup"};
    private static String tab = "Metas";            // remembered between openings

    private final DonutMarketClient mod;
    private final Market market;
    private List<String> lines = List.of();
    private List<FormattedCharSequence> wrapped = new ArrayList<>();
    private List<Integer> colors = new ArrayList<>();
    private int scroll, request;
    private int left, top, w, h;
    private EditBox keyBox;

    MarketScreen(DonutMarketClient mod, Market market) {
        super(Component.literal("Donut Market"));
        this.mod = mod;
        this.market = market;
    }

    @Override
    protected void init() {
        w = Math.min(width - 16, 440);
        h = Math.min(height - 16, 260);
        left = (width - w) / 2;
        top = (height - h) / 2;
        int step = Math.min(20, (h - 30) / TABS.length);
        for (int i = 0; i < TABS.length; i++) {
            String name = TABS[i];
            Button b = Button.builder(Component.literal(name), x -> { tab = name; rebuildWidgets(); })
                .pos(left + 6, top + 24 + i * step).size(92, step - 1).build();
            b.active = !name.equals(tab);
            addRenderableWidget(b);
        }
        addRenderableWidget(Button.builder(Component.literal("Scan"), x -> show(() -> {
            market.scan();
            return List.of("Scan done. Pick a tab.");
        })).pos(left + w - 56, top + 4).size(50, 16).build());

        keyBox = null;
        if (tab.equals("Setup")) {
            keyBox = new EditBox(font, left + 110, top + 80, w - 126, 18, Component.literal("API key"));
            keyBox.setMaxLength(200);
            addRenderableWidget(keyBox);
            addRenderableWidget(Button.builder(Component.literal("Save key and scan"), x -> {
                String key = keyBox.getValue().trim();
                if (key.isEmpty()) return;
                keyBox.setValue("");
                show(() -> {
                    market.data.key = key;
                    market.save();
                    market.scan();
                    return List.of("Key saved and scan done.");
                });
            }).pos(left + 110, top + 104).size(120, 18).build());
        }
        show(content(tab));
    }

    private DonutMarketClient.Job content(String name) {
        return switch (name) {
            case "Metas" -> market::metas;
            case "New meta" -> () -> market.moving(true);
            case "Old meta" -> () -> market.moving(false);
            case "Beginner meta" -> market::beginner;
            case "Baltop meta" -> () -> market.data.key.isEmpty() ? List.of("Add your API key in Setup first.") : market.rich();
            case "Flips" -> market::flips;
            case "Spikes & dips" -> market::trends;
            case "Crafts" -> market::crafts;
            case "My farms" -> () -> market.data.farms.isEmpty()
                ? List.of("No farms saved. Use /market farm add <name> <buildCost>, then output and input.")
                : market.data.farms.keySet().stream().flatMap(n -> market.farm(n).stream()).toList();
            default -> () -> List.of("Run /api in game, paste the key in the box, then press the button.");
        };
    }

    private void show(DonutMarketClient.Job job) {
        int mine = ++request;               // ignore answers for a tab you already left
        set(List.of("Loading..."));
        mod.load(job, result -> {
            if (mine == request) set(result.isEmpty() ? List.of("Nothing yet. Press Scan.") : result);
        });
    }

    private void set(List<String> text) {
        lines = text;
        scroll = 0;
        wrapped = new ArrayList<>();
        colors = new ArrayList<>();
        for (String line : lines) {
            int color = line.startsWith("==") ? 0xFFFFC94D
                : line.startsWith("LOSING") || line.contains("FADING") || line.startsWith("DIP") || line.startsWith("Error") ? 0xFFFF6B6B
                : line.startsWith("PROFIT") || line.contains("GROWING") || line.startsWith("SPIKE") ? 0xFF6BE58A
                : 0xFFE8E8E8;
            if (line.isEmpty()) {
                wrapped.add(FormattedCharSequence.EMPTY);
                colors.add(color);
                continue;
            }
            for (FormattedCharSequence part : font.split(Component.literal(line), w - 122)) {
                wrapped.add(part);
                colors.add(color);
            }
        }
    }

    private int panelTop() { return top + (tab.equals("Setup") ? 130 : 30); }
    private int rows() { return Math.max(1, (top + h - 8 - panelTop()) / 11); }

    @Override
    public boolean mouseScrolled(double x, double y, double dx, double dy) {
        scroll = Math.max(0, Math.min(wrapped.size() - rows(), scroll - (int) Math.signum(dy) * 3));
        return true;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        g.fill(left, top, left + w, top + h, 0xF0141018);          // window
        g.fill(left, top, left + w, top + 2, 0xFFFF9F1C);          // orange top bar
        g.fill(left + 102, top + 24, left + w - 6, top + h - 6, 0xFF221C28); // right panel
        g.text(font, "Donut Market: " + tab, left + 8, top + 8, 0xFFFFC94D);
        int first = Math.max(0, scroll);
        for (int i = first; i < Math.min(wrapped.size(), first + rows()); i++)
            g.text(font, wrapped.get(i), left + 110, panelTop() + (i - first) * 11, colors.get(i));
        super.extractRenderState(g);                               // buttons and text box on top
    }

    @Override
    public boolean isPauseScreen() { return false; }
}
