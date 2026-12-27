package dev.donutmarket;

import java.util.*;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Sidebar on the left, scrolling panel on the right. */
public class MarketScreen extends Screen {
    private static final String[] TABS = {"Metas", "New meta", "Old meta", "Beginner meta",
        "Baltop meta", "Flips", "Spikes & dips", "Crafts", "My farms", "How to scan"};
    private static String tab = "Metas";            // remembered between openings

    private final DonutMarketClient mod;
    private final Market market;
    private List<String> lines = List.of();
    private List<FormattedCharSequence> wrapped = new ArrayList<>();
    private List<Integer> colors = new ArrayList<>();
    private int scroll, request;
    private int left, top, w, h;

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
        show(content(tab));
    }

    private DonutMarketClient.Job content(String name) {
        return switch (name) {
            case "Metas" -> market::metas;
            case "New meta" -> () -> market.moving(true);
            case "Old meta" -> () -> market.moving(false);
            case "Beginner meta" -> market::beginner;
            case "Baltop meta" -> market::rich;
            case "Flips" -> market::flips;
            case "Spikes & dips" -> market::trends;
            case "Crafts" -> market::crafts;
            case "My farms" -> () -> market.data.farms.isEmpty()
                ? List.of("No farms saved. Use /market farm add <name> <buildCost>, then output and input.")
                : market.data.farms.keySet().stream().flatMap(n -> market.farm(n).stream()).toList();
            default -> () -> List.of("1. Type /ah.", "2. Flip through pages. Searching kelp, bone block and so on helps.", "3. Close it and press J.", "", market.status());
        };
    }

    private void show(DonutMarketClient.Job job) {
        int mine = ++request;               // ignore answers for a tab you already left
        set(List.of("Loading..."));
        mod.load(job, result -> {
            if (mine == request) set(result.isEmpty() ? List.of("Nothing yet. Open /ah first.") : result);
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

    private int panelTop() { return top + 30; }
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
