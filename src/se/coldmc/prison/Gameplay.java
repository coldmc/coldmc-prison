package se.coldmc.prison;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** One spatial index, shared by mining, chest access, encounter checks and the existing heartbeat. */
final class Gameplay {
    static final List<String> PUBLIC = List.of("mines", "progress", "mastery", "prestige", "contracts", "weekly",
            "collect", "chest", "modifiers", "rush", "raids", "help");
    final Prison plugin;
    final Rules rules;
    final Map<Long, List<Dungeon>> cells = new HashMap<>();
    final List<Dungeon> destinations = new ArrayList<>();
    final List<Mine> ordered;
    private List<Mine> ready;
    private final Map<Mine, Mine> previous = new HashMap<>(), next = new HashMap<>();
    final Encounters encounters;
    RaidSpawners spawners;
    final Mining mining;
    final Menus menus;
    private boolean lastRush;
    private record Wave(Mine mine, List<Player> players) {}
    private final ArrayDeque<Wave> waves = new ArrayDeque<>();

    Gameplay(Prison plugin, Rules rules) {
        this.plugin = plugin;
        this.rules = rules;
        ordered = plugin.mines.values().stream().sorted(Comparator.comparingInt(m -> m.index)).toList();
        destinations.addAll(ordered);
        destinations.addAll(plugin.raids.values());
        for (Dungeon d : destinations)
            for (int x = d.boxMin[0] >> 6; x <= d.boxMax[0] >> 6; x++)
                for (int z = d.boxMin[2] >> 6; z <= d.boxMax[2] >> 6; z++)
                    cells.computeIfAbsent(cell(x, z), ignored -> new ArrayList<>()).add(d);
        refresh();
        lastRush = rules.rush(System.currentTimeMillis());
        encounters = new Encounters(this);
        mining = new Mining(this);
        menus = new Menus(this);
    }

    void refresh() {
        ready = ordered.stream().filter(Mine::hasCube).toList();
        previous.clear();
        next.clear();
        for (int i = 1; i < ready.size(); i++) {
            previous.put(ready.get(i), ready.get(i - 1));
            next.put(ready.get(i - 1), ready.get(i));
        }
    }

    Mine next(Mine m) { return next.get(m); }
    boolean unlocked(Progress progress, Mine m) {
        Mine prior = previous.get(m);
        return m.hasCube() && (prior == null || progress.blocks(prior) >= rules.unlock
                || progress.blocks(m) > 0 || progress.get("unlocked." + m.id) != 0);
    }

    String access(Progress p, Mine m) {
        if (!m.hasCube()) return "§8Waiting for a mining area";
        if (unlocked(p, m)) return "§aClick to travel";
        Mine prior = previous.get(m);
        return "§cMine " + (rules.unlock - p.blocks(prior)) + " more blocks in " + prior.title();
    }

    private static long cell(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }
    Dungeon at(Location l) {
        if (l.getWorld() == null || !l.getWorld().getName().equals(plugin.worldName)) return null;
        List<Dungeon> options = cells.get(cell(l.getBlockX() >> 6, l.getBlockZ() >> 6));
        if (options != null) for (Dungeon d : options) if (d.inBox(l)) return d;
        return null;
    }

    Map<Dungeon, List<Player>> occupied(World w, long now) {
        Map<Dungeon, List<Player>> occupied = new HashMap<>();
        boolean rush = rules.rush(now);
        for (Player p : w.getPlayers()) {
            Dungeon d = at(p.getLocation());
            if (d == null || p.isDead() || !Progress.eligible(p)) continue;
            occupied.computeIfAbsent(d, ignored -> new ArrayList<>()).add(p);
            if (d instanceof Mine && rush != lastRush) p.sendMessage(rushText(now));
        }
        lastRush = rush;
        return occupied;
    }

    // Multiple occupied mines can be due on one heartbeat. Keep collision probes and mob
    // creation on the server thread, at most one mine per tick, with no idle timer.
    void queueWave(Mine mine, List<Player> players) {
        waves.addLast(new Wave(mine, players));
        if (waves.size() == 1) plugin.onMain(this::runWave);
    }

    private void runWave() {
        if (plugin.game != this) return;
        Wave wave = waves.removeFirst();
        if (!waves.isEmpty()) plugin.onMain(this::runWave);
        World w = plugin.world();
        if (w == null || wave.mine.filling || plugin.busy.get()) return;
        var here = wave.players.stream().filter(p -> p.isOnline() && !p.isDead() && Progress.eligible(p)
                && at(p.getLocation()) == wave.mine).toList();
        if (!here.isEmpty()) plugin.wave(w, wave.mine, here);
    }

    String rushText(long now) {
        return "§6Golden Rush " + (rules.rush(now) ? "ends" : "starts") + " in "
                + ((rules.changeIn(now) + 59999) / 60000) + " min. §7Double vein chance and 1 gold every "
                + rules.goldEvery + " blocks.";
    }

    Progress progress(Player p) { return new Progress(p, rules, System.currentTimeMillis()); }

    void travel(Player p, Mine m) {
        Progress state = progress(p);
        if (!unlocked(state, m)) {
            p.sendMessage(access(state, m));
            return;
        }
        World w = plugin.world();
        if (w == null) { p.sendMessage("§cDungeon world unavailable."); return; }
        p.teleportAsync(m.spawnAt(w));
        p.sendMessage("§6" + m.title() + " §7• " + Rules.modifier(m, state.day).description);
        if (rules.rush(System.currentTimeMillis())) p.sendMessage(rushText(System.currentTimeMillis()));
    }

    private void prestige(Player p, String[] args) {
        Progress state = progress(p);
        int level = state.prestige();
        long mastered = ordered.stream().filter(m -> state.blocks(m) >= rules.master).count();
        p.sendMessage("§6Prestige " + level + "/" + rules.prestigeLimit + " §f• +" + level * rules.prestigeBonus
                + "% mining coins • " + mastered + "/" + ordered.size() + " mastered");
        if (level >= rules.prestigeLimit) { p.sendMessage("§aMaximum prestige reached."); return; }
        if (ordered.size() < 92 || mastered != ordered.size()) {
            p.sendMessage("§7Master all 92 prisons to prestige. Each level adds " + rules.prestigeBonus + "% mining coins.");
            return;
        }
        if (args.length != 2 || !args[1].equalsIgnoreCase("confirm")) {
            p.sendMessage("§ePrestiging clears every mining rank and unlock. Your money, banked gold, raid rewards and contracts stay.");
            p.sendMessage("§6Type /prison prestige confirm to start over with +" + (level + 1) * rules.prestigeBonus + "% mining coins.");
            return;
        }
        if (state.prestige(ordered))
            p.sendMessage("§aPrestige " + state.prestige() + "! +" + state.prestige() * rules.prestigeBonus + "% mining coins. Start again in /prison mines.");
    }

    void show(Player p, String[] a) {
        Progress progress = progress(p);
        int cleared = 0, mastered = 0;
        Mine current = null;
        for (Mine m : ordered) {
            int mined = progress.blocks(m);
            if (mined >= rules.unlock) cleared++;
            if (mined >= rules.master) mastered++;
            if (current == null && m.hasCube() && mined < rules.unlock) current = m;
        }
        p.sendMessage("§6Prisons §f" + cleared + "/" + ordered.size() + " cleared • " + mastered
                + " mastered • " + ready.size() + " open §7(/prison mines)");
        p.sendMessage("§6Prestige " + progress.prestige() + " §7• +" + progress.prestige() * rules.prestigeBonus
                + "% mining coins • " + Rules.coins(progress.pending()) + " pending • /prison prestige");
        if (a.length > 1) current = plugin.mines.get(a[1].toLowerCase(Locale.ROOT));
        else if (at(p.getLocation()) instanceof Mine here) current = here;
        if (current == null) {
            p.sendMessage(a.length > 1 ? "§cUnknown mine." : ready.isEmpty()
                    ? "§7The first mining area is being prepared. All raids are open."
                    : "§aAll open mines cleared! Return to earn Master rank.");
        } else {
            int n = progress.blocks(current);
            p.sendMessage("§f" + current.title() + " §7• " + n + " blocks • " + Rules.rankName(rules.rank(n))
                    + " • " + Rules.coins(rules.price(current, progress.prestige())) + " coins per block"
                    + (unlocked(progress, current) ? "" : " • " + access(progress, current)));
        }
        p.sendMessage("§7Unlock the next mine at " + rules.unlock + " blocks. Expert " + rules.expert
                + " • Master " + rules.master + ". Each rank improves vein chances.");
    }

    boolean command(CommandSender s, String sub, String[] a) {
        if (!PUBLIC.contains(sub)) return false;
        if (sub.equals("help")) {
            s.sendMessage("§6/prison mines | progress [id] | mastery [id] | prestige | contracts | weekly | collect | rush | modifiers | raids | chest");
            return !Prison.admin(s);
        }
        if (sub.equals("rush")) { s.sendMessage(rushText(System.currentTimeMillis())); return true; }
        if (!(s instanceof Player p)) { s.sendMessage("§7Use this command in game."); return true; }
        switch (sub) {
            case "prestige" -> prestige(p, a);
            case "mines" -> menus.list(p, false, 0);
            case "progress", "mastery" -> show(p, a);
            case "contracts", "weekly" -> progress(p).board(sub.equals("weekly"));
            case "collect" -> {
                if (Progress.eligible(p) && at(p.getLocation()) != null) {
                    mining.pay(p, true);
                    progress(p).collect();
                } else p.sendMessage("§7Collect gold inside a dungeon in survival or adventure mode.");
            }
            case "chest" -> {
                if (at(p.getLocation()) instanceof Raid r) menus.cache(p, r);
                else p.sendMessage("§7Use this inside a Raid Dungeon.");
            }
            case "modifiers" -> {
                Dungeon d = at(p.getLocation());
                if (d == null) { p.sendMessage("§7See today's effects in /prison mines or /prison raids."); break; }
                Rules.Modifier mod = Rules.modifier(d, Rules.day(System.currentTimeMillis()));
                p.sendMessage("§6" + d.title() + " • " + mod.name + " §f" + mod.description + " §7(until 00:00 UTC)");
            }
            case "raids" -> menus.raids(p);
        }
        return true;
    }
}
