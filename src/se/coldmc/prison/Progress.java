package se.coldmc.prison;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;

import java.util.HashMap;
import java.util.Map;

import static org.bukkit.persistence.PersistentDataType.INTEGER;

/** Account-bound counters travel with vanilla player saves. No per-break file IO or player cache. */
final class Progress {
    private static final Map<String, NamespacedKey> KEYS = new HashMap<>();
    private final Player player;
    private final PersistentDataContainer data;
    private final Rules rules;
    final int day;

    Progress(Player player, Rules rules, long now) {
        this.player = player;
        data = player.getPersistentDataContainer();
        this.rules = rules;
        day = Rules.day(now);
    }

    static boolean eligible(Player player) {
        return player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.ADVENTURE;
    }

    static NamespacedKey key(String name) {
        return KEYS.computeIfAbsent(name, n -> new NamespacedKey("prison", n));
    }

    int get(String name) { return data.getOrDefault(key(name), INTEGER, 0); }
    void set(String name, int n) { data.set(key(name), INTEGER, n); }
    int blocks(Mine mine) { return get("mined." + mine.id); }
    int prestige() { return get("prestige"); }

    boolean prestige(java.util.List<Mine> mines) {
        if (mines.size() < 92 || prestige() >= rules.prestigeLimit
                || mines.stream().anyMatch(m -> blocks(m) < rules.master)) return false;
        for (Mine mine : mines) {
            set("mined." + mine.id, 0);
            set("unlocked." + mine.id, 0);
        }
        set("prestige", prestige() + 1);
        return true;
    }

    private static final NamespacedKey COINS = key("coins.pending");
    long pending() { return data.getOrDefault(COINS, org.bukkit.persistence.PersistentDataType.LONG, 0L); }
    private void pending(long n) { data.set(COINS, org.bukkit.persistence.PersistentDataType.LONG, n); }
    void credit(Mine mine) { pending(Math.addExact(pending(), rules.price(mine, prestige()))); }

    // Only clear confirmed deposits. Unpaid amounts and fractions survive relogs and prestige.
    long pay(java.util.function.DoublePredicate deposit) {
        long due = pending() / 100 * 100;
        if (due == 0) return 0;
        if (!deposit.test(due / 10000.0)) return -1;
        pending(pending() - due);
        return due;
    }

    int bank() { return get("gold"); }
    void gold(int n) { set("gold", (int) Math.min(Integer.MAX_VALUE, (long) bank() + n)); }

    void collect() {
        int amount = Math.min(64, bank());
        if (amount == 0) {
            player.sendMessage("§7No gold waiting. Complete contracts or find treasure veins.");
            return;
        }
        int slot = player.getInventory().firstEmpty();
        if (slot < 0) {
            player.sendMessage("§eMake room in your inventory first. Your gold is saved.");
            return;
        }
        player.getInventory().setItem(slot, new ItemStack(Material.GOLD_INGOT, amount));
        set("gold", bank() - amount);
        player.sendMessage("§6Collected " + amount + " gold. §7Remaining: " + bank());
    }

    boolean available(Raid r) { return get("cache." + r.id) < day; }
    void claim(Raid r, int previewDay) {
        if (day != previewDay || !available(r)) {
            player.sendMessage("§7That cache has changed. Check /prison chest.");
            return;
        }
        int slot = player.getInventory().firstEmpty();
        if (slot < 0) {
            player.sendMessage("§eFree a slot and reopen the chest. Your loot is waiting.");
            return;
        }
        Rules.Loot loot = rules.cache(player.getUniqueId(), r, day);
        player.getInventory().setItem(slot, new ItemStack(loot.type(), loot.amount()));
        set("cache." + r.id, day);
        advance(Rules.Goal.CACHES, 1);
        player.sendMessage("§aClaimed your " + r.name + " cache. §7Returns at midnight UTC.");
    }

    int period(Rules.Task t) { return t.weekly() ? Rules.week(day) : day; }
    int count(Rules.Task t) { return get(t.key() + ".period") == period(t) ? get(t.key()) : 0; }

    void advance(Rules.Goal goal, int amount) {
        for (Rules.Task t : rules.tasks) {
            if (t.goal() != goal) continue;
            int current = count(t);
            if (current >= t.target() || get(t.key() + ".paid") >= period(t)) continue;
            int next = (int) Math.min(t.target(), (long) current + amount);
            if (current == 0) set(t.key() + ".period", period(t));
            set(t.key(), next);
            if (next == t.target()) {
                set(t.key() + ".paid", period(t));
                gold(t.reward());
                player.sendMessage("§6" + (t.weekly() ? "Weekly challenge" : "Daily contract") + " complete! §f"
                        + goal.label + " §6+" + t.reward() + " gold §7(/prison collect)");
            }
        }
    }

    void board(boolean weekly) {
        player.sendMessage(weekly ? "§6Weekly challenges §7• Monday 00:00 UTC" : "§6Daily contracts §7• 00:00 UTC");
        for (Rules.Task t : rules.tasks) if (t.weekly() == weekly) {
            player.sendMessage("§f" + t.goal().label + " §7" + count(t) + "/" + t.target()
                    + " §6+" + t.reward() + " gold" + (get(t.key() + ".paid") == period(t) ? " §a✓" : ""));
        }
        player.sendMessage("§6" + bank() + " gold waiting §7• /prison collect");
    }

    void mined(Mine mine, Mine next, Rules.Modifier mod, boolean rush) {
        int before = blocks(mine);
        int after = before == Integer.MAX_VALUE ? before : before + 1;
        set("mined." + mine.id, after);
        if (rules.rank(before) < rules.rank(after)) {
            int rank = rules.rank(after);
            gold(rank);
            if (rank == 1 && next != null) set("unlocked." + next.id, 1);
            player.sendMessage("§6" + mine.title() + " • " + Rules.rankName(rank) + " §f+" + rank + " gold"
                    + (rank == 1 && next != null ? " §aUnlocked " + next.title() + " via /prison mines." : ""));
        }
        advance(Rules.Goal.BLOCKS, mod == Rules.Modifier.INDUSTRY ? 2 : 1);
        if (rush) {
            int run = get("rush.blocks") + 1;
            if (run >= rules.goldEvery) gold(1);
            set("rush.blocks", run >= rules.goldEvery ? 0 : run);
        }
    }
}
