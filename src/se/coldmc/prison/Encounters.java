package se.coldmc.prison;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Shared, non-persistent encounters. Only defeated bosses start the world-wide saved cooldown. */
final class Encounters implements Listener {
    private static final class Fight {
        final Dungeon home;
        final LivingEntity boss;
        final Set<UUID> contributors = new HashSet<>();
        String guard;
        long emptySince;
        int phases;
        Fight(Dungeon home, LivingEntity boss) { this.home = home; this.boss = boss; }
    }

    private final Gameplay game;
    private final Prison plugin;
    private final Map<UUID, Fight> fights = new HashMap<>();
    private final Map<Raid, Fight> raids = new HashMap<>();
    private final Map<String, Fight> guards = new HashMap<>();
    private final List<Raid> rotation;
    private int cursor;

    Encounters(Gameplay game) {
        this.game = game;
        plugin = game.plugin;
        rotation = new ArrayList<>(plugin.raids.values());
    }

    void guardian(Mine m, LivingEntity e) { fights.put(e.getUniqueId(), new Fight(m, e)); }
    void close() {
        for (Fight f : List.copyOf(fights.values())) remove(f);
    }

    private void remove(Fight f) {
        fights.remove(f.boss.getUniqueId());
        if (f.guard != null) guards.remove(f.guard, f);
        else if (f.home instanceof Raid r) raids.remove(r, f);
        else if (f.home instanceof Mine m && f.boss.getUniqueId().equals(m.boss)) m.boss = null;
        if (f.boss.isValid() && !f.boss.isDead()) {
            if (f.home instanceof Raid && game.spawners != null) game.spawners.despawn(f.boss);
            else f.boss.remove();
        }
    }

    private long remaining(World w, Raid r, long now) {
        return Math.max(0, w.getPersistentDataContainer().getOrDefault(Progress.key("respawn." + r.id),
                PersistentDataType.LONG, 0L) - now);
    }

    String status(Raid r) {
        Fight live = raids.get(r);
        if (live != null) {
            Location pos = live.boss.getLocation();
            return "§cBoss at " + pos.getBlockX() + ", " + pos.getBlockY() + ", " + pos.getBlockZ()
                    + " • " + (int) Math.ceil(live.boss.getHealth()) + " HP";
        }
        World world = plugin.world();
        if (world == null || game.rules.raidTemplate(r) == null) return "§7Boss unavailable";
        long left = remaining(world, r, System.currentTimeMillis());
        if (left > 0) return "§7Boss returns in " + ((left + 59999) / 60000) + " min";
        return raids.size() >= game.rules.maxActive ? "§7Other bosses are active" : "§eBoss can awaken";
    }

    void heartbeat(World world, Map<Dungeon, List<Player>> occupied, long now) {
        for (Fight f : List.copyOf(fights.values())) {
            if (!f.boss.isValid() || f.boss.isDead() || game.at(f.boss.getLocation()) != f.home) {
                remove(f);
            } else if (f.home instanceof Raid) {
                if (occupied.containsKey(f.home)) f.emptySince = 0;
                else if (f.emptySince == 0) f.emptySince = now;
                else if (now - f.emptySince >= game.rules.idle * 1000L) remove(f);
            }
        }
        // Visit one occupied raid each second, including when all boss slots are taken.
        if (rotation.isEmpty() || game.spawners == null || plugin.busy.get() || occupied.isEmpty()) return;
        for (int i = 0; i < rotation.size(); i++) {
            Raid raid = rotation.get(cursor);
            cursor = (cursor + 1) % rotation.size();
            List<Player> here = occupied.get(raid);
            if (here == null) continue;
            if (raids.size() < game.rules.maxActive && !raids.containsKey(raid) && remaining(world, raid, now) == 0)
                awaken(raid, here);
            // Stagger the guards. The native spawner handles cooldowns and warmup.
            String role = RaidSpawners.ROLES.get(1 + raid.guardCursor);
            raid.guardCursor = (raid.guardCursor + 1) % 3;
            if (!guards.containsKey(RaidSpawners.name(raid, role))) game.spawners.activate(raid, role, here);
            break;
        }
    }

    String awaken(Raid r, List<Player> here) {
        World w = plugin.world();
        if (w == null || plugin.busy.get() || here.isEmpty()) return "§7Needs an occupied raid and no active build.";
        if (raids.containsKey(r) || raids.size() >= game.rules.maxActive || remaining(w, r, System.currentTimeMillis()) > 0)
            return status(r);
        return game.spawners == null ? "§cMythicMobs unavailable" : game.spawners.activate(r, "boss", here);
    }

    String register(Raid r, String role, LivingEntity boss, Location spot, Raid.Space space, List<Player> here) {
        if (fights.containsKey(boss.getUniqueId())) return status(r);
        if (!role.equals("boss")) {
            Fight guard = new Fight(r, boss);
            guard.guard = RaidSpawners.name(r, role);
            if (!space.at(spot).contains(boss.getBoundingBox()) || guards.putIfAbsent(guard.guard, guard) != null) {
                game.spawners.despawn(boss);
                return "§cUnexpected guard at " + guard.guard;
            }
            boss.setPersistent(false);
            fights.put(boss.getUniqueId(), guard);
            return "§aGuard active";
        }
        // Scale is absolute. Some adapters apply the template one tick later.
        AttributeInstance scale = boss.getAttribute(Attribute.SCALE);
        if (scale != null && scale.getBaseValue() != 4.0) scale.setBaseValue(4.0);
        if (scale == null || Math.abs(scale.getValue() - 4.0) > .001
                || !space.at(spot).contains(boss.getBoundingBox())) {
            game.spawners.despawn(boss);
            return "§cIncompatible size for " + r.name;
        }
        boss.setPersistent(false);
        boss.setRemoveWhenFarAway(false);
        Fight f = new Fight(r, boss);
        fights.put(boss.getUniqueId(), f);
        raids.put(r, f);
        for (Player p : here) p.sendMessage("§6" + r.name + " • " + status(r) + " §7• /prison modifiers");
        return status(r);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void teleport(EntityTeleportEvent e) {
        if (raids.isEmpty() && guards.isEmpty()) return;
        Fight f = fights.get(e.getEntity().getUniqueId());
        if (f != null && f.home instanceof Raid && (e.getTo() == null || game.at(e.getTo()) != f.home))
            e.setCancelled(true);
    }

    // The Mythic variant already has 2x damage. Only enforce the encounter boundary here.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void outgoing(EntityDamageByEntityEvent e) {
        if (raids.isEmpty() && guards.isEmpty()) return;
        Entity source = e.getDamageSource().getCausingEntity();
        if (source == null) source = e.getDamager();
        Fight f = fights.get(source.getUniqueId());
        if (f == null || !(f.home instanceof Raid)) return;
        if (game.at(e.getEntity().getLocation()) != f.home) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void hit(EntityDamageEvent e) {
        if (fights.isEmpty()) return;
        Fight f = fights.get(e.getEntity().getUniqueId());
        if (f == null || f.guard != null || e.getFinalDamage() <= 0) return;
        if (e.getDamageSource().getCausingEntity() instanceof Player p && Progress.eligible(p)
                && game.at(p.getLocation()) == f.home) f.contributors.add(p.getUniqueId());
        double after = f.boss.getHealth() - e.getFinalDamage();
        AttributeInstance hp = f.boss.getAttribute(Attribute.MAX_HEALTH);
        if (after <= 0 || hp == null || f.phases >= 2 || after > hp.getValue() * (f.phases == 0 ? .66 : .33)) return;
        f.phases++;
        warn(f);
    }

    /** Two warnings per fight, each followed by one avoidable slowing pulse at the marked spot. */
    private void warn(Fight f) {
        Location center = f.boss.getLocation();
        boolean wide = Rules.modifier(f.home, Rules.day(System.currentTimeMillis())) == Rules.Modifier.TREMORS;
        int radius = wide ? 7 : 5;
        for (Player p : center.getNearbyPlayers(16)) if (game.at(p.getLocation()) == f.home)
            p.sendMessage("§cShockwave in 3 seconds! Move " + radius + " blocks from the ring's centre.");
        for (int i = 0; i < 24; i++) {
            double angle = i * Math.PI / 12;
            center.getWorld().spawnParticle(Particle.FLAME, center.clone().add(radius * Math.cos(angle), .3,
                    radius * Math.sin(angle)), 2, .08, .08, .08, .01);
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!f.boss.isValid() || fights.get(f.boss.getUniqueId()) != f || !center.isChunkLoaded()) return;
            for (Player p : center.getNearbyPlayers(radius)) if (Progress.eligible(p) && game.at(p.getLocation()) == f.home
                    && p.getLocation().distanceSquared(center) <= radius * radius)
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 60, 1));
        }, 60L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void died(EntityDeathEvent e) {
        if (fights.isEmpty()) return;
        Fight f = fights.remove(e.getEntity().getUniqueId());
        if (f == null) return;
        if (f.guard != null) { guards.remove(f.guard, f); return; }
        if (f.home instanceof Mine m) { m.boss = null; return; }
        Raid r = (Raid) f.home;
        raids.remove(r);
        long now = System.currentTimeMillis();
        Location end = f.boss.getLocation();
        end.getWorld().getPersistentDataContainer().set(Progress.key("respawn." + r.id), PersistentDataType.LONG,
                now + game.rules.cooldown * 60000L);
        Rules.Modifier mod = Rules.modifier(r, Rules.day(now));
        int reward = switch (mod) {
            case SPOILS -> game.rules.bounty * 2;
            case TREMORS -> game.rules.bounty + 1;
            default -> game.rules.bounty;
        };
        for (UUID id : f.contributors) {
            Player p = Bukkit.getPlayer(id);
            if (p == null || p.isDead() || !Progress.eligible(p) || game.at(p.getLocation()) != r
                    || p.getLocation().distanceSquared(end) > 64 * 64) continue;
            Progress state = new Progress(p, game.rules, now);
            state.gold(reward);
            state.advance(Rules.Goal.BOSSES, 1);
            p.sendMessage("§6" + r.name + " defeated! +" + reward + " gold §7• /prison collect");
        }
    }
}
