package se.coldmc.prison;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Breaks share a single verification task per tick, including Nexo's custom break path. */
final class Mining implements Listener {
    private static final BlockFace[] SIDES = {BlockFace.DOWN, BlockFace.EAST, BlockFace.WEST,
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.UP};
    private final Gameplay game;
    private final Prison plugin;
    private Map<Block, Broken> pending = new HashMap<>();
    private final Set<Player> payouts = new LinkedHashSet<>();
    private static final int PAYMENTS_PER_TICK = 8;
    private boolean paying;
    private boolean paymentWarning;
    private final Map<Mine, Set<Pos>> veins = new HashMap<>();
    private record Broken(Mine mine, Player player, String id, boolean custom) {}
    private record Pos(int x, int y, int z) {
        Pos(Block b) { this(b.getX(), b.getY(), b.getZ()); }
    }

    Mining(Gameplay game) { this.game = game; plugin = game.plugin; }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void place(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        if (!b.getWorld().getName().equals(plugin.worldName)) return;
        Location at = b.getLocation();
        if (game.at(at) instanceof Mine mine && mine.inCube(at)) e.setCancelled(true);
    }

    private boolean locked(Block block, Player player) {
        if (!block.getWorld().getName().equals(plugin.worldName) || !Progress.eligible(player)) return false;
        Location l = block.getLocation();
        if (!(game.at(l) instanceof Mine mine) || !mine.inCube(l)) return false;
        if (mine.filling) return true;
        return !game.unlocked(game.progress(player), mine) && !Prison.admin(player);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void authorize(BlockBreakEvent e) {
        if (locked(e.getBlock(), e.getPlayer())) e.setCancelled(true);
    }

    private boolean inMine(Block b, Player p) {
        if (!b.getWorld().getName().equals(plugin.worldName) || !Progress.eligible(p)) return false;
        Location l = b.getLocation();
        return game.at(l) instanceof Mine m && m.inCube(l);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drops(BlockBreakEvent e) {
        if (inMine(e.getBlock(), e.getPlayer())) e.setDropItems(false);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void extraDrops(BlockDropItemEvent e) {
        if (inMine(e.getBlock(), e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void broken(BlockBreakEvent e) {
        Block b = e.getBlock();
        record(b, e.getPlayer(), null);
    }

    // Only registered if Nexo is installed. A cancelled vanilla event alone cannot award anything.
    static final class NexoBreaks implements Listener {
        private final Mining mining;
        NexoBreaks(Mining mining) { this.mining = mining; }
        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void authorize(com.nexomc.nexo.api.events.custom_block.NexoBlockBreakEvent e) {
            if (mining.locked(e.getBlock(), e.getPlayer())) e.setCancelled(true);
        }
        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void drops(com.nexomc.nexo.api.events.custom_block.NexoBlockBreakEvent e) {
            if (mining.inMine(e.getBlock(), e.getPlayer()))
                e.setDrop(com.nexomc.nexo.utils.drops.Drop.Companion.emptyDrop());
        }
        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void broken(com.nexomc.nexo.api.events.custom_block.NexoBlockBreakEvent e) {
            mining.record(e.getBlock(), e.getPlayer(), e.getMechanic().getItemID());
        }
    }

    private void record(Block b, Player p, String custom) {
        if (!b.getWorld().getName().equals(plugin.worldName) || !Progress.eligible(p)) return;
        Location loc = b.getLocation();
        if (!(game.at(loc) instanceof Mine m) || !m.inCube(loc) || m.filling || pending.containsKey(b)) return;
        if (custom == null) custom = Hooks.nexoId(b);
        var type = b.getType();
        if (custom == null && (type.isAir() || type == org.bukkit.Material.BARRIER
                || type == org.bukkit.Material.BEDROCK)) return;
        if (pending.isEmpty()) Bukkit.getScheduler().runTask(plugin, () -> verify());
        pending.put(b, new Broken(m, p, custom == null ? type.name() : "nexo:" + custom, custom != null));
    }

    void pay(Player player, boolean report) {
        payouts.remove(player);
        Progress state = game.progress(player);
        long amount = state.pay(coins -> Hooks.deposit(player, coins));
        if (amount < 0 && !paymentWarning) {
            plugin.getLogger().warning("Coin deposit failed. Pending payments are saved for the next break or /prison collect.");
            paymentWarning = true;
        } else if (amount > 0) paymentWarning = false;
        if (report && amount != 0) player.sendMessage(amount < 0
                ? "§eCoin payment unavailable. Your balance is saved."
                : "§6Deposited " + Rules.coins(amount) + " coins.");
    }

    // Vault and player data belong on the server thread. Drain only the miners in this second's batch.
    void startPayments() {
        if (paying || payouts.isEmpty()) return;
        paying = true;
        payBatch(new ArrayList<>(payouts), 0);
    }

    private void payBatch(List<Player> batch, int start) {
        if (plugin.game != game) return;
        int end = Math.min(batch.size(), start + PAYMENTS_PER_TICK);
        for (int i = start; i < end; i++) {
            Player player = batch.get(i);
            if (!player.isOnline()) payouts.remove(player);
            else if (payouts.contains(player)) pay(player, false);
        }
        if (end < batch.size()) plugin.onMain(() -> payBatch(batch, end));
        else paying = false;
    }

    void flush() {
        if (!payouts.isEmpty()) for (Player p : Set.copyOf(payouts)) pay(p, false);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void quit(PlayerQuitEvent e) {
        Player player = e.getPlayer();
        if (!pending.isEmpty()) verify(player);
        if (payouts.contains(player)) pay(player, false);
    }

    void close() {
        if (!pending.isEmpty()) verify();
        flush();
    }

    void reset(Mine mine) {
        if (!pending.isEmpty()) verify();
        veins.remove(mine);
    }

    private void verify() { verify(null); }

    private void verify(Player leaving) {
        if (plugin.game != game) return;
        if (pending.isEmpty()) return;
        Map<Block, Broken> batch = pending;
        if (leaving == null) pending = new HashMap<>();
        else {
            batch = new HashMap<>();
            var it = pending.entrySet().iterator();
            while (it.hasNext()) {
                var hit = it.next();
                if (hit.getValue().player != leaving) continue;
                batch.put(hit.getKey(), hit.getValue());
                it.remove();
            }
        }
        long now = System.currentTimeMillis();
        boolean rush = game.rules.rush(now);
        Map<Player, Progress> states = new HashMap<>();
        for (var entry : batch.entrySet()) {
            Block b = entry.getKey();
            Broken hit = entry.getValue();
            Mine mine = hit.mine;
            Player p = hit.player;
            if (!b.getWorld().isChunkLoaded(b.getX() >> 4, b.getZ() >> 4) || !b.getType().isAir()) continue;
            mine.broken++;
            Set<Pos> nodes = veins.get(mine);
            boolean treasure = nodes != null && nodes.remove(new Pos(b));
            if (leaving == null && !p.isOnline()) continue;
            Progress state = states.computeIfAbsent(p, player -> new Progress(player, game.rules, now));
            state.credit(mine);
            payouts.add(p);
            if (!mine.materials.contains(hit.id) || !game.unlocked(state, mine)) continue;
            double xp = hit.custom ? plugin.nexoExp.getOrDefault(hit.id.substring(5), 0.0)
                    : plugin.extraExp.getOrDefault(hit.id, 0.0);
            if (leaving == null) Hooks.miningExp(p, xp, b.getLocation());
            Rules.Modifier mod = Rules.modifier(mine, state.day);
            state.mined(mine, game.next(mine), mod, rush);
            if (treasure) {
                int amount = mod == Rules.Modifier.DEEP ? 2 : 1;
                state.gold(amount);
                p.sendMessage("§6Treasure vein! +" + amount + " gold §7(/prison collect)");
                highlight(b);
                for (BlockFace side : SIDES) {
                    Pos pos = new Pos(b.getX() + side.getModX(), b.getY() + side.getModY(), b.getZ() + side.getModZ());
                    if (nodes.contains(pos) && b.getWorld().isChunkLoaded(pos.x >> 4, pos.z >> 4)) {
                        highlight(b.getRelative(side));
                        p.sendMessage("§eFollow the vein to " + pos.x + ", " + pos.y + ", " + pos.z);
                        break;
                    }
                }
            } else {
                double chance = game.rules.chance * (1 + game.rules.rank(state.blocks(mine)) * 0.25)
                        * (rush ? 2 : 1) * (mod == Rules.Modifier.RICH ? 2 : 1);
                if (plugin.rnd.nextDouble() < chance) reveal(p, mine, b);
            }
        }
    }

    private void highlight(Block b) {
        b.getWorld().spawnParticle(Particle.WAX_ON, b.getLocation().add(.5, .5, .5), 12, .42, .42, .42, .02);
    }

    /** At most six neighbours per step, in already loaded chunks. No block or schematic is replaced. */
    private void reveal(Player p, Mine mine, Block start) {
        Set<Pos> nodes = veins.computeIfAbsent(mine, ignored -> new HashSet<>());
        World world = start.getWorld();
        Block from = start;
        int found = 0;
        Pos first = null;
        while (found < game.rules.length && nodes.size() < game.rules.limit) {
            int offset = plugin.rnd.nextInt(SIDES.length);
            Block chosen = null;
            for (int i = 0; i < SIDES.length; i++) {
                BlockFace side = SIDES[(offset + i) % SIDES.length];
                int x = from.getX() + side.getModX(), z = from.getZ() + side.getModZ();
                if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
                Block b = from.getRelative(side);
                if (!mine.inCube(b.getLocation()) || b.getType().isAir() || nodes.contains(new Pos(b))) continue;
                String custom = Hooks.nexoId(b);
                if (!mine.materials.contains(custom == null ? b.getType().name() : "nexo:" + custom)) continue;
                chosen = b;
                break;
            }
            if (chosen == null) break;
            from = chosen;
            Pos pos = new Pos(chosen);
            if (first == null) first = pos;
            nodes.add(pos);
            highlight(chosen);
            found++;
        }
        if (first != null) p.sendMessage("§6Treasure vein • " + found + " blocks! §fStart at "
                + first.x + ", " + first.y + ", " + first.z + " before the refill.");
    }
}
