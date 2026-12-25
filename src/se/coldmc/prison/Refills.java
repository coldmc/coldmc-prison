package se.coldmc.prison;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** Main-thread FIFO. A reset storm costs at most one active FAWE job and one entry per mine. */
final class Refills {
    interface Fill { void run() throws Exception; }
    interface Factory { Fill prepare(World world, Mine mine); }
    private final Prison plugin;
    private final Factory factory;
    private final LinkedHashMap<Mine, Boolean> waiting = new LinkedHashMap<>();
    private Mine current;
    private boolean scheduled;

    Refills(Prison plugin, Factory factory) {
        this.plugin = plugin;
        this.factory = factory;
    }

    boolean active() { return current != null || !waiting.isEmpty(); }
    void cancelWaiting() { waiting.clear(); }

    boolean request(Mine mine, boolean announce) {
        if (plugin.closing || plugin.busy.get() || !mine.hasCube() || mine.filling) return false;
        boolean added = !waiting.containsKey(mine);
        waiting.merge(mine, announce, Boolean::logicalOr);
        schedule();
        return added;
    }

    private void schedule() {
        if (plugin.closing || current != null || scheduled || waiting.isEmpty()) return;
        scheduled = true;
        Bukkit.getScheduler().runTask(plugin, () -> {
            scheduled = false;
            if (plugin.closing || waiting.isEmpty()) return;
            var entry = waiting.pollFirstEntry();
            Mine m = entry.getKey();
            current = m;
            m.filling = true;
            prepare(m, entry.getValue(), false);
        });
    }

    private void prepare(Mine m, boolean announce, boolean requestedChunk) {
        if (plugin.closing || current != m) return;
        try {
            World w = plugin.world();
            if (w == null || plugin.mines.get(m.id) != m || !m.hasCube()) {
                finish(m, "mine or world unavailable");
                return;
            }
            Location spawn = m.spawnAt(w);
            List<Player> present = new ArrayList<>();
            for (Player p : w.getPlayers()) {
                Location at = p.getLocation();
                if (m.inBox(at)) present.add(p);
                if (!m.inCube(at) && !m.inCube(at.add(0, 1, 0))) continue;
                // The safety lift must complete before FAWE starts. Never wait for chunk I/O in a tick.
                if (!spawn.isChunkLoaded()) {
                    if (requestedChunk) { finish(m, "spawn chunk unavailable"); return; }
                    w.getChunkAtAsync(spawn, false).whenComplete((chunk, error) -> plugin.onMain(() -> {
                        if (error != null || chunk == null) finish(m, "spawn chunk unavailable");
                        else prepare(m, announce, true);
                    }));
                    return;
                }
                if (!p.teleport(spawn)) { finish(m, "player lift cancelled"); return; }
                p.sendMessage(plugin.msg("lifted"));
            }
            if (plugin.game != null) plugin.game.mining.reset(m);
            Fill fill = factory.prepare(w, m);
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                if (plugin.closing) return;
                try {
                    fill.run();
                } catch (Exception | LinkageError failure) {
                    plugin.onMain(() -> finish(m, failure.toString()));
                    return;
                }
                plugin.onMain(() -> {
                    if (current != m) return;
                    m.broken = 0;
                    m.lastReset = System.currentTimeMillis();
                    m.resets++;
                    finish(m, null);
                    if (plugin.world() != w) return;
                    boolean occupied = false;
                    for (Player p : present) {
                        if (!p.isOnline() || p.getWorld() != w || !m.inBox(p.getLocation())) continue;
                        occupied = true;
                        if (announce) p.sendMessage(plugin.msg("reset", "%mine%", m.title()));
                    }
                    int every = plugin.settings.getInt("boss-every-resets", 12);
                    if (occupied && every > 0 && m.resets % every == 0 && !plugin.bossAlive(m)) plugin.spawnBoss(m);
                });
            });
        } catch (RuntimeException | LinkageError failure) {
            finish(m, failure.toString());
        }
    }

    private void finish(Mine m, String error) {
        if (current != m) return;
        current = null;
        m.filling = false;
        if (error != null) {
            m.retryAfter = System.currentTimeMillis() + 30000;
            plugin.getLogger().warning("Reset of " + m.id + " skipped: " + error);
        } else m.retryAfter = 0;
        schedule();
    }
}
