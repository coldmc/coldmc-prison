package se.coldmc.prison;

import io.lumine.mythic.bukkit.BukkitAdapter;
import io.lumine.mythic.bukkit.MythicBukkit;
import io.lumine.mythic.bukkit.events.MythicMobSpawnEvent;
import io.lumine.mythic.core.spawning.spawners.MythicSpawner;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Native MythicMobs points. The existing occupancy heartbeat is their only activation clock. */
final class RaidSpawners implements Listener {
    static final List<String> ROLES = List.of("boss", "guard1", "guard2", "guard3");
    private final Gameplay game;
    private final Set<String> names = new HashSet<>();
    private MythicSpawner activating;

    RaidSpawners(Gameplay game) {
        this.game = game;
        for (Raid raid : game.plugin.raids.values())
            for (String role : ROLES) names.add(name(raid, role));
    }

    static String name(Raid r, String role) { return "prison_" + r.id + "_" + role; }

    private MythicSpawner find(Raid r, String role) {
        if (!Hooks.on("MythicMobs")) return null;
        return MythicBukkit.inst().getSpawnerManager().getSpawnerByName(name(r, role));
    }

    // Do not let a second timer, cached mob count or external activation bypass the encounter limits.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void spawning(MythicMobSpawnEvent event) {
        MythicSpawner source = event.getMythicSpawner();
        if (source != null && source != activating && names.contains(source.getName())) event.setCancelled(true);
    }

    private String template(Raid r, String role) {
        return role.equals("boss") ? game.rules.raidTemplate(r) : game.rules.templates.get(r.id);
    }

    // MythicMobs 5.11.2 clamps RadiusY to at least 1 on load. Its fixed-anchor branch
    // accepts both 0 (in-game edits) and 1 (loaded files) when the horizontal radius is 0.
    static boolean fixed(double xz, double y) { return xz == 0 && y >= 0 && y <= 1; }

    private String problem(MythicSpawner sp, Raid r, String role) {
        if (sp == null) return "Missing spawner";
        if (!game.plugin.worldName.equals(sp.getWorldName())) return "Wrong world";
        if (sp.getTypeName() == null || !sp.getTypeName().equals(template(r, role))) return "Wrong mob";
        if (sp.getUseTimer() || !fixed(sp.getSpawnRadius(), sp.getSpawnRadiusY())
                || sp.getMobsPerSpawn() != 1 || sp.getMaxMobs().get(sp) != 1) return "Expected one fixed, triggered spawn";
        return null;
    }

    // MythicMobs stores the support block, then offsets by (.5, 1, .5) at zero radius.
    private Location feet(MythicSpawner sp, World w) {
        return new Location(w, sp.getBlockX() + .5, sp.getBlockY() + 1, sp.getBlockZ() + .5);
    }

    private Raid.Space space(Raid r, String role) {
        String type = Hooks.mythicType(template(r, role));
        if (type == null) return null;
        return role.equals("boss") ? Raid.Space.forType(type) : Raid.Space.normal(type);
    }

    private static String coords(Location l) {
        return l.getBlockX() + ", " + l.getBlockY() + ", " + l.getBlockZ();
    }

    String describe(Raid r, String role) {
        MythicSpawner sp = find(r, role);
        String error = problem(sp, r, role);
        if (error != null) return "§c" + error;
        Location at = feet(sp, game.plugin.world());
        return "§f" + coords(at) + " §7• " + sp.getTypeName() + " • " + sp.getNumberOfMobs() + "/1";
    }

    void list(CommandSender sender, Raid r) {
        for (String role : ROLES) sender.sendMessage("§6" + name(r, role) + " §7• " + describe(r, role));
    }

    void move(Player player, Raid r, String role) {
        if (!ROLES.contains(role) || game.plugin.busy.get() || game.at(player.getLocation()) != r) {
            player.sendMessage("§cStand in the selected raid while no build is active.");
            return;
        }
        MythicSpawner sp = find(r, role);
        if (sp == null) { player.sendMessage("§cMissing " + name(r, role)); return; }
        Location at = player.getLocation().getBlock().getLocation().add(.5, 0, .5);
        Raid.Space shape = space(r, role);
        if (shape == null || !r.safePoint(at, shape)) {
            player.sendMessage("§cChoose clear dry ground at least eight blocks from the arrival with room for this mob.");
            return;
        }
        for (String other : ROLES) {
            if (other.equals(role)) continue;
            MythicSpawner next = find(r, other);
            if (next != null && feet(next, at.getWorld()).distanceSquared(at) < 64) {
                player.sendMessage("§cStay at least eight blocks from " + other + ".");
                return;
            }
        }
        Location floor = at.clone().subtract(.5, 1, .5);
        floor.setYaw(player.getLocation().getYaw());
        if (!MythicBukkit.inst().getSpawnerManager().moveSpawner(sp, BukkitAdapter.adapt(floor))) {
            player.sendMessage("§cMythicMobs could not move that spawner.");
            return;
        }
        player.sendMessage("§aMoved " + sp.getName() + " to " + coords(at) + " for its next spawn.");
    }

    String activate(Raid r, String role, List<Player> here) {
        MythicSpawner sp = find(r, role);
        String error = problem(sp, r, role);
        if (error != null) return "§c" + error + " • " + name(r, role);
        World w = game.plugin.world();
        if (w == null || activating != null) return "§7Spawner unavailable.";
        Location at = feet(sp, w);
        double range = sp.getActivationRange();
        if (here.stream().noneMatch(p -> p.getLocation().distanceSquared(at) <= range * range))
            return "§7Move closer to " + coords(at);
        if (sp.isOnCooldown() || sp.isOnWarmup()) return "§7Spawner resting.";
        Raid.Space shape = space(r, role);
        if (shape == null || !r.safePoint(at, shape)) return "§7Needs clear, loaded ground at " + coords(at);
        for (Player p : here) if (shape.at(at).overlaps(p.getBoundingBox())) return "§7Move off the spawner.";
        // Worlds may load after MythicMobs has bound a temporary default world.
        if (!sp.reattachToWorld()) return "§7Spawner world unavailable.";
        // ActivateSpawner honours native conditions, cooldown, warmup and the one-mob cap.
        activating = sp;
        try {
            sp.ActivateSpawner();
        } finally {
            activating = null;
        }
        for (var id : sp.getAssociatedMobs()) {
            if (!(Bukkit.getEntity(id) instanceof LivingEntity mob) || !mob.isValid() || mob.isDead()) continue;
            if (mob.getWorld() != w || mob.getLocation().distanceSquared(at) > 1) continue;
            return game.encounters.register(r, role, mob, at, shape, here);
        }
        return "§7Waiting for " + sp.getName();
    }

    void despawn(LivingEntity mob) {
        if (Hooks.on("MythicMobs")) {
            var active = MythicBukkit.inst().getMobManager().getActiveMob(mob.getUniqueId());
            if (active.isPresent()) { active.get().despawn(); return; }
        }
        mob.remove();
    }
}
