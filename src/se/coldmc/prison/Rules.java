package se.coldmc.prison;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.UUID;

/** Parsed once per reload. Calendar changes are evaluated on use, never by polling players. */
final class Rules {
    enum Goal {
        BLOCKS("Mine blocks"), CACHES("Open personal caches"), BOSSES("Defeat raid bosses");
        final String label;
        Goal(String label) { this.label = label; }
    }

    enum Modifier {
        RICH("Rich seams", "Double the chance to reveal treasure"),
        DEEP("Deep pockets", "Treasure blocks pay double gold"),
        INDUSTRY("Industry", "Double mining contract credit"),
        BOUNTIFUL("Bountiful", "One extra item per personal cache"),
        SPOILS("Spoils", "Double world boss gold"),
        TREMORS("Tremors", "Wider boss shockwaves and one extra gold per victory");
        final String name, description;
        Modifier(String name, String description) { this.name = name; this.description = description; }
    }

    record Task(String key, Goal goal, boolean weekly, int target, int reward) {}
    record Loot(Material type, int amount) {}
    final List<Task> tasks = new ArrayList<>();
    final List<Loot> loot = new ArrayList<>();
    final Map<String, String> templates = new HashMap<>();
    final int unlock, expert, master, length, limit, interval, duration, goldEvery;
    final int maxActive, cooldown, idle, bounty;
    final double chance;
    final int firstCents, stepCents, prestigeBonus, prestigeLimit;

    // Hundredths of a cent keep fractional prestige bonuses across payout batches.
    long price(Mine mine, int prestige) {
        long cents = firstCents + (long) Math.max(0, mine.index - 1) * stepCents;
        return cents * (100L + (long) Math.min(prestigeLimit, prestige) * prestigeBonus);
    }

    static String coins(long units) {
        return java.math.BigDecimal.valueOf(units, 4).stripTrailingZeros().toPlainString();
    }

    private static int bounded(ConfigurationSection c, String key, int fallback, int min, int max) {
        String path = "mining-coins." + key;
        if (!c.contains(path)) return fallback;
        int n = c.getInt(path);
        if (!c.isInt(path) || n < min || n > max) throw new IllegalArgumentException("Invalid " + path);
        return n;
    }

    Rules(ConfigurationSection c) {
        firstCents = bounded(c, "first-mine-cents", 20, 1, 100000);
        stepCents = bounded(c, "extra-cents-per-mine", 2, 0, 10000);
        prestigeBonus = bounded(c, "prestige-bonus-percent", 5, 1, 100);
        prestigeLimit = bounded(c, "prestige-limit", 10, 1, 100);
        unlock = positive(c, "progress.unlock");
        expert = positive(c, "progress.expert");
        master = positive(c, "progress.master");
        if (unlock >= expert || expert >= master) throw new IllegalArgumentException("Expected unlock < expert < master");
        chance = c.getDouble("treasure.chance", -1);
        if (!(chance >= 0 && chance <= 1)) throw new IllegalArgumentException("Invalid treasure chance");
        length = Math.min(8, positive(c, "treasure.blocks"));
        limit = Math.min(128, positive(c, "treasure.max-marked-per-mine"));
        interval = positive(c, "golden-rush.interval-minutes");
        duration = Math.min(interval, positive(c, "golden-rush.duration-minutes"));
        goldEvery = positive(c, "golden-rush.gold-every-blocks");
        maxActive = Math.min(10, positive(c, "world-boss.max-active"));
        cooldown = positive(c, "world-boss.cooldown-minutes");
        idle = positive(c, "world-boss.idle-seconds");
        bounty = positive(c, "world-boss.reward-gold");
        ConfigurationSection mobs = c.getConfigurationSection("world-boss.templates");
        if (mobs != null) for (String id : mobs.getKeys(false)) templates.put(id, mobs.getString(id, ""));
        for (boolean week : List.of(false, true)) for (Goal g : Goal.values()) {
            String k = (week ? "weekly." : "daily.") + g.name().toLowerCase(java.util.Locale.ROOT);
            List<Integer> row = c.getIntegerList(k);
            if (row.size() != 2 || row.get(0) < 1 || row.get(1) < 1)
                throw new IllegalArgumentException("Expected [target, gold] at " + k);
            tasks.add(new Task(k, g, week, row.get(0), row.get(1)));
        }
        for (Object row : c.getList("cache-loot", List.of())) {
            if (!(row instanceof List<?> pair) || pair.size() != 2 || !(pair.get(1) instanceof Number n))
                throw new IllegalArgumentException("Expected [material, amount] in cache-loot");
            Material m = Material.valueOf(String.valueOf(pair.getFirst()));
            if (n.intValue() < 1 || n.intValue() >= 64)
                throw new IllegalArgumentException("Invalid cache reward " + row);
            loot.add(new Loot(m, n.intValue()));
        }
        if (loot.isEmpty()) throw new IllegalArgumentException("No cache-loot");
    }

    private static int positive(ConfigurationSection c, String key) {
        int n = c.getInt(key);
        if (n <= 0) throw new IllegalArgumentException("Expected a positive value for " + key);
        return n;
    }

    String raidTemplate(Raid raid) {
        String base = templates.get(raid.id);
        return base == null || base.isBlank() ? null : "worldvariant_" + base;
    }

    static int day(long now) { return (int) Math.floorDiv(now, 86400000L); }
    static int week(int day) { return Math.floorDiv(day + 3, 7); } // 1970-01-01 was Thursday
    private static final Modifier[] MODIFIERS = Modifier.values();
    static Modifier modifier(Dungeon d, int day) {
        int rotation = Math.floorMod(day + d.id.hashCode(), 3);
        return MODIFIERS[rotation + (d instanceof Raid ? 3 : 0)];
    }

    Loot cache(UUID owner, Raid raid, int day) {
        Loot item = loot.get(Math.floorMod(Objects.hash(owner, raid.id, day), loot.size()));
        return new Loot(item.type, item.amount + (modifier(raid, day) == Modifier.BOUNTIFUL ? 1 : 0));
    }

    int rank(int blocks) { return blocks >= master ? 3 : blocks >= expert ? 2 : blocks >= unlock ? 1 : 0; }
    static String rankName(int rank) { return List.of("Apprentice", "Journeyman", "Expert", "Master").get(rank); }

    long cycle(long now) { return Math.floorMod(now, interval * 60000L); }
    boolean rush(long now) { return cycle(now) < duration * 60000L; }
    long changeIn(long now) { return (rush(now) ? duration : interval) * 60000L - cycle(now); }
}
