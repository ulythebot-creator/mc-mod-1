package dev.donutmarket;

import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** All market logic. No Minecraft classes in here. */
public class Market {
    public static class Farm {
        double buildCost;
        Map<String, Double> out = new TreeMap<>(), in = new TreeMap<>();
    }
    public static class Data {
        String key = "";
        Map<String, Farm> farms = new TreeMap<>();
        Map<String, Double> manual = new TreeMap<>();      // your own /sell or /order prices
        List<Map<String, Double>> history = new ArrayList<>(); // one price snapshot per scan
        List<Long> times = new ArrayList<>();                      // when each snapshot was taken
    }
    record Sale(String item, double unit, int count, String seller) {}
    record Recipe(String out, int outN, Map<String, Integer> in) {}

    static final String[] METAS = {"kelp", "dried_kelp_block", "bone", "bone_meal", "bone_block", "redstone",
        "redstone_block", "sugar_cane", "cactus", "iron_ingot", "gold_ingot", "gold_nugget", "gunpowder",
        "ender_pearl", "totem_of_undying", "cobblestone", "pink_petals", "wildflowers", "nether_wart",
        "leather", "emerald", "wither_skeleton_skull", "ghast_tear", "sweet_berries"};

    static final List<Recipe> RECIPES = new ArrayList<>();
    static void r(String out, int n, Object... in) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i < in.length; i += 2) m.put((String) in[i], (Integer) in[i + 1]);
        RECIPES.add(new Recipe(out, n, m));
    }
    static {
        r("bone_meal", 3, "bone", 1);
        r("bone_block", 1, "bone_meal", 9);      r("bone_meal", 9, "bone_block", 1);
        r("dried_kelp_block", 1, "dried_kelp", 9); r("dried_kelp", 9, "dried_kelp_block", 1);
        r("redstone_block", 1, "redstone", 9);   r("redstone", 9, "redstone_block", 1);
        r("iron_block", 1, "iron_ingot", 9);     r("iron_ingot", 9, "iron_block", 1);
        r("gold_ingot", 1, "gold_nugget", 9);    r("gold_nugget", 9, "gold_ingot", 1);
        r("gold_block", 1, "gold_ingot", 9);     r("emerald_block", 1, "emerald", 9);
        r("paper", 3, "sugar_cane", 3);          r("sugar", 1, "sugar_cane", 1);
        r("book", 1, "paper", 3, "leather", 1);  r("tnt", 1, "gunpowder", 5, "sand", 4);
        r("ender_eye", 1, "ender_pearl", 1, "blaze_powder", 1);
        r("melon", 1, "melon_slice", 9);         r("hay_block", 1, "wheat", 9);
    }

    private final Path file;
    private final Gson gson = new Gson();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    Data data = new Data();
    private List<Sale> sold = List.of(), listed = List.of();
    private Map<String, Double> prices = Map.of();

    Market(Path file) {
        this.file = file;
        try {
            if (Files.exists(file)) data = gson.fromJson(Files.readString(file), new TypeToken<Data>() {}.getType());
        } catch (Exception e) {
            try { Files.copy(file, file.resolveSibling("donutmarket.broken.json"), StandardCopyOption.REPLACE_EXISTING); }
            catch (IOException ignored) {}
        }
        if (data == null) data = new Data();
    }

    synchronized void save() {
        try { Files.writeString(file, gson.toJson(data)); } catch (IOException ignored) {}
    }

    static String id(String s) {
        return s.toLowerCase(Locale.ROOT).trim().replace("minecraft:", "").replace(' ', '_');
    }

    private JsonElement get(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.donutsmp.net/v1/" + path))
            .timeout(Duration.ofSeconds(15))
            .header("Authorization", "Bearer " + data.key).header("Accept", "application/json").build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) throw new IOException("API said HTTP " + res.statusCode()
            + (res.statusCode() == 401 ? " (bad key, get a new one with /api)" : ""));
        return JsonParser.parseString(res.body()).getAsJsonObject().get("result");
    }

    static List<Sale> parse(JsonElement result) {
        List<Sale> out = new ArrayList<>();
        if (result == null || !result.isJsonArray()) return out;
        for (JsonElement e : result.getAsJsonArray()) {
            try {
                JsonObject o = e.getAsJsonObject(), item = o.getAsJsonObject("item");
                String name = id(item.get("id").getAsString());
                if (name.contains("shulker_box")) continue;              // price is for the contents
                if (item.has("enchants") && item.get("enchants").toString().contains("level")) continue;
                int count = Math.max(1, item.get("count").getAsInt());
                String seller = o.getAsJsonObject("seller").get("name").getAsString();
                out.add(new Sale(name, o.get("price").getAsDouble() / count, count, seller));
            } catch (RuntimeException ignored) {} // skip odd entries
        }
        return out;
    }

    static double median(List<Double> v) {
        List<Double> s = v.stream().sorted().toList();
        int n = s.size();
        return n == 0 ? 0 : (s.get((n - 1) / 2) + s.get(n / 2)) / 2;
    }

    /** Slow (network). Call off the game thread. About 30 requests, API limit is 250 a minute. */
    synchronized List<String> scan() throws Exception {
        List<Sale> s = new ArrayList<>(), l = new ArrayList<>();
        for (int p = 1; p <= 10; p++) s.addAll(parse(get("auction/transactions/" + p)));
        for (int p = 1; p <= 20; p++) l.addAll(parse(get("auction/list/" + p)));
        return load(s, l);
    }

    List<String> load(List<Sale> s, List<Sale> l) {
        sold = s; listed = l;
        Map<String, List<Double>> by = new HashMap<>();
        for (Sale x : s) by.computeIfAbsent(x.item, k -> new ArrayList<>()).add(x.unit);
        Map<String, Double> now = new HashMap<>();
        by.forEach((k, v) -> { if (v.size() >= 3) now.put(k, median(v)); });
        prices = now;
        while (data.times.size() < data.history.size()) data.times.add(0L);
        data.history.add(now);
        data.times.add(System.currentTimeMillis());
        while (data.history.size() > 500) { data.history.remove(0); data.times.remove(0); }
        save();
        return trends();
    }

    double price(String item) {
        Double m = data.manual.get(item);
        if (m != null) return m;
        return prices.getOrDefault(item, 0.0);
    }

    double usual(String item) {
        List<Double> old = new ArrayList<>();
        for (int i = 0; i < data.history.size() - 1; i++) {
            Double v = data.history.get(i).get(item);
            if (v != null) old.add(v);
        }
        return old.size() < 3 ? 0 : median(old);
    }

    static String money(double v) {
        String sign = v < 0 ? "-" : "";
        double a = Math.abs(v);
        if (a >= 1e9) return sign + String.format(Locale.ROOT, "$%.2fB", a / 1e9);
        if (a >= 1e6) return sign + String.format(Locale.ROOT, "$%.2fM", a / 1e6);
        if (a >= 1e3) return sign + String.format(Locale.ROOT, "$%.1fK", a / 1e3);
        return sign + String.format(Locale.ROOT, "$%.1f", a);
    }

    String priceLine(String item) {
        double p = price(item), u = usual(item);
        if (p == 0) return item + ": no data (use /market setprice)";
        String change = u > 0 && !data.manual.containsKey(item)
            ? String.format(Locale.ROOT, " (%+.0f%% vs usual)", (p / u - 1) * 100) : "";
        return item + ": " + money(p) + " each" + (data.manual.containsKey(item) ? " (your price)" : "") + change;
    }

    record Meta(String name, String item, boolean beginner, String about) {}
    static final List<Meta> GUIDE = List.of(
        new Meta("Kelp", "dried_kelp_block", true, "Kelp is bone mealed, harvested by pistons, smoked and packed into blocks. AFK. Big bases use thousands of smokers."),
        new Meta("Bone meal / bone blocks", "bone_block", true, "Skeleton spawners or composters. Sells well because kelp and moss farms burn bone meal."),
        new Meta("Cobblestone", "cobblestone", true, "Cheap generator. Low skill, modest money."),
        new Meta("Sugar cane", "sugar_cane", true, "Simple observer and piston farm. A cheap way to learn redstone."),
        new Meta("Gold", "gold_nugget", false, "Nether portal gold farm. One December tier list ranks it first."),
        new Meta("Pink petals", "pink_petals", false, "Dispensers bone meal grass and water sweeps up petals. Needs a bone meal supply."),
        new Meta("Raid farm", "totem_of_undying", false, "Repeated raids for totems, plus emeralds and redstone. Harder to build."));

    /** Rough read of the saved price history. Not a prediction. */
    String outlook(String item) {
        List<double[]> pts = new ArrayList<>();
        int offset = data.history.size() - data.times.size();
        for (int i = 0; i < data.times.size(); i++) {
            Double v = data.history.get(i + offset).get(item);
            if (v != null && data.times.get(i) > 0) pts.add(new double[] {data.times.get(i), v});
        }
        double days = pts.size() < 6 ? 0 : (pts.get(pts.size() - 1)[0] - pts.get(0)[0]) / 86_400_000.0;
        if (days < 1) return "Outlook: not enough history yet (needs scans spread over a day or more).";
        int third = pts.size() / 3;
        double before = median(pts.subList(0, third).stream().map(x -> x[1]).toList());
        double after = median(pts.subList(pts.size() - third, pts.size()).stream().map(x -> x[1]).toList());
        double change = after / before - 1;
        if (change > 0.10) return "Outlook: GROWING. No sign of ending yet, but that can flip fast.";
        if (change >= -0.10) return "Outlook: STEADY. Likely to hold for now.";
        double toGo = 0.30 / (-change / days);
        return "Outlook: FADING. If the slide keeps up, another 30% drop in about "
            + (toGo > 14 ? "2+ weeks." : Math.max(1, Math.round(toGo)) + " day(s).");
    }

    private void card(List<String> out, Meta m) {
        out.add("== " + m.name + " ==");
        out.add(m.about);
        out.add(priceLine(m.item));
        out.add(outlook(m.item));
        out.add("");
    }

    List<String> metas() {
        List<String> out = new ArrayList<>(List.of("Guide notes are from December 2026. Prices and outlook are from your scans.", ""));
        GUIDE.forEach(m -> card(out, m));
        out.add("== Other prices ==");
        for (String item : METAS) out.add(priceLine(item));
        return out;
    }

    List<String> beginner() {
        List<String> out = new ArrayList<>(List.of("Start small. Guides put a first kelp farm anywhere from $1M to $50M, so check the design's cost.", ""));
        GUIDE.stream().filter(Meta::beginner).forEach(m -> card(out, m));
        return out;
    }

    /** rising=true lists new metas, false lists ones going out of style. */
    List<String> moving(boolean rising) {
        List<String> out = new ArrayList<>();
        for (String item : METAS) {
            double u = usual(item), p = price(item);
            String o = outlook(item);
            boolean trend = o.contains(rising ? "GROWING" : "FADING");
            boolean jump = u > 0 && p > 0 && (rising ? p / u > 1.15 : p / u < 0.85);
            if (trend || jump) out.addAll(List.of(priceLine(item), o, ""));
        }
        if (out.isEmpty()) out.add(rising ? "No rising meta spotted in your scans yet." : "No fading meta spotted in your scans yet.");
        if (!rising) out.add("A mid-2026 guide also called sweet berry farms dead.");
        return out;
    }

    List<String> farm(String name) {
        Farm f = data.farms.get(name);
        if (f == null) return List.of("No farm called " + name);
        List<String> out = new ArrayList<>(List.of("== " + name + " =="));
        double income = 0, cost = 0, normal = 0;
        boolean missing = false;
        for (var e : f.out.entrySet()) {
            double p = price(e.getKey()), u = usual(e.getKey());
            if (p == 0) missing = true;
            income += p * e.getValue();
            normal += (u > 0 ? u : p) * e.getValue();
            out.add(priceLine(e.getKey()));
        }
        for (var e : f.in.entrySet()) {
            double p = price(e.getKey());
            if (p == 0) missing = true;
            cost += p * e.getValue();
            out.add("input " + priceLine(e.getKey()));
        }
        if (f.out.isEmpty()) { out.add("Add outputs first: /market farm output " + name + " <item> <perHour>"); return out; }
        if (missing) { out.add("Can't judge: a price is missing."); return out; }
        double profit = income - cost;
        out.add((profit > 0 ? "PROFIT " : "LOSING ") + money(profit) + " per hour of output");
        if (profit > 0 && income < normal * 0.9) out.add("Prices are 10%+ under usual. Consider holding.");
        else if (profit > 0 && income > normal * 1.1) out.add("Prices are 10%+ over usual. Good time to sell.");
        if (f.buildCost > 0 && profit > 0)
            out.add(String.format(Locale.ROOT, "Build pays back in %.1f farm hours", f.buildCost / profit));
        return out;
    }

    List<String> flips() {
        Map<String, Integer> volume = new HashMap<>();
        for (Sale x : sold) volume.merge(x.item, 1, Integer::sum);
        record Flip(String text, double gain) {}
        List<Flip> found = new ArrayList<>();
        for (Sale x : listed) {
            double p = prices.getOrDefault(x.item, 0.0);
            if (volume.getOrDefault(x.item, 0) < 5 || x.unit > p * 0.7) continue;
            double gain = (p - x.unit) * x.count;
            if (gain >= 10_000) found.add(new Flip(x.count + "x " + x.item + " from " + x.seller + " for "
                + money(x.unit * x.count) + ", sells around " + money(p * x.count) + " (" + volume.get(x.item)
                + " recent sales)", gain));
        }
        return found.stream().sorted(Comparator.comparingDouble(Flip::gain).reversed()).limit(8).map(Flip::text).toList();
    }

    List<String> crafts() {
        record Deal(String text, double pct) {}
        List<Deal> found = new ArrayList<>();
        for (Recipe r : RECIPES) {
            double cost = 0;
            boolean ok = price(r.out) > 0;
            for (var e : r.in.entrySet()) {
                ok &= price(e.getKey()) > 0;
                cost += price(e.getKey()) * e.getValue();
            }
            double value = price(r.out) * r.outN;
            if (ok && value > cost * 1.1) found.add(new Deal("Craft " + r.in + " -> " + r.outN + " " + r.out
                + ": " + money(cost) + " becomes " + money(value), value / cost));
        }
        return found.stream().sorted(Comparator.comparingDouble(Deal::pct).reversed()).limit(8).map(Deal::text).toList();
    }

    List<String> trends() {
        List<String> out = new ArrayList<>();
        for (String item : prices.keySet()) {
            double u = usual(item), p = prices.get(item);
            if (u <= 0 || Math.abs(p / u - 1) < 0.25) continue;
            Set<String> linked = new TreeSet<>();
            for (Recipe r : RECIPES) {
                if (r.in.containsKey(item)) linked.add(r.out);
                if (r.out.equals(item)) linked.addAll(r.in.keySet());
            }
            out.add((p > u ? "SPIKE " : "DIP ") + priceLine(item)
                + (linked.isEmpty() ? "" : " | recipe links: " + String.join(", ", linked)));
        }
        return out;
    }

    /** Guesses only: the API does not say what farm anyone owns. */
    synchronized List<String> rich() throws Exception {
        List<String> out = new ArrayList<>();
        JsonArray top = get("leaderboards/money/1").getAsJsonArray();
        for (int i = 0; i < Math.min(10, top.size()); i++) {
            JsonObject p = top.get(i).getAsJsonObject();
            String name = p.get("username").getAsString();
            Map<String, Double> sales = new HashMap<>();
            for (List<Sale> list : List.of(sold, listed))
                for (Sale x : list) if (x.seller.equalsIgnoreCase(name)) sales.merge(x.item, x.unit * x.count, Double::sum);
            String guess;
            if (!sales.isEmpty()) {
                guess = "selling " + String.join(", ", sales.entrySet().stream()
                    .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(3).map(Map.Entry::getKey).toList());
            } else {
                JsonObject s = get("stats/" + name).getAsJsonObject();
                double hours = Math.max(1, num(s, "playtime") / 3_600_000);
                if (num(s, "mobs_killed") / hours > 500) guess = "maybe mob or spawner farms (very high mob kills)";
                else if (num(s, "broken_blocks") / hours > 2000) guess = "maybe mining or block farms (very high blocks broken)";
                else if (num(s, "money_made_from_sell") > num(s, "money")) guess = "maybe /sell farming";
                else guess = "unclear, could be trading or payments";
            }
            out.add((i + 1) + ". " + name + " " + money(p.get("value").getAsDouble()) + ": " + guess);
        }
        return out;
    }

    static double num(JsonObject o, String key) {
        try { return o.get(key).getAsDouble(); } catch (RuntimeException e) { return 0; }
    }
}
