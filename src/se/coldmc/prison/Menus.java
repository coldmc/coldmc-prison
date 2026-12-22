package se.coldmc.prison;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Menus are immutable snapshots. Only explicit clicks rebuild or navigate them. */
final class Menus implements Listener {
    private final Gameplay game;
    private final Prison plugin;

    Menus(Gameplay game) { this.game = game; plugin = game.plugin; }

    private static final class Page implements InventoryHolder {
        final Inventory inventory;
        final UUID owner;
        final boolean admin;
        final Map<Integer, Runnable> actions = new HashMap<>();
        boolean pending;

        Page(Player player, String title, int size, boolean admin) {
            this.owner = player.getUniqueId();
            this.admin = admin;
            inventory = Bukkit.createInventory(this, size, title);
        }

        public Inventory getInventory() { return inventory; }

        void button(int slot, Material icon, String name, Runnable action, String... lines) {
            ItemStack stack = new ItemStack(icon);
            ItemMeta meta = stack.getItemMeta();
            meta.setDisplayName(name);
            meta.setLore(List.of(lines));
            stack.setItemMeta(meta);
            inventory.setItem(slot, stack);
            if (action != null) actions.put(slot, action);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void click(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Page page)) return;
        boolean denied = e.isCancelled();
        e.setCancelled(true);
        if (denied || page.pending || !(e.getWhoClicked() instanceof Player p) || !p.getUniqueId().equals(page.owner)
                || e.getClick() != ClickType.LEFT || e.getRawSlot() < 0 || e.getRawSlot() >= page.inventory.getSize()) return;
        Runnable action = page.actions.get(e.getRawSlot());
        if (action == null) return;
        page.pending = true;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline() || p.getOpenInventory().getTopInventory().getHolder(false) != page) return;
            p.closeInventory();
            if (game == plugin.game && (!page.admin || Prison.admin(p))) action.run();
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void drag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Page) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void open(InventoryOpenEvent e) {
        Inventory inv = e.getInventory();
        if (!(e.getPlayer() instanceof Player p) || !p.getWorld().getName().equals(plugin.worldName)
                || (inv.getType() != InventoryType.CHEST && inv.getType() != InventoryType.BARREL)) return;
        Location l = inv.getLocation();
        if (l == null || !(game.at(l) instanceof Raid raid)) return;
        // Never put personal loot into the world container, including either half of a double chest.
        e.setCancelled(true);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && plugin.game == game && game.at(p.getLocation()) == raid) cache(p, raid);
        });
    }

    void close(Player p) {
        if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof Page) p.closeInventory();
    }

    void cache(Player p, Raid r) {
        if (!Progress.eligible(p) || p.isDead() || game.at(p.getLocation()) != r) {
            p.sendMessage("§7Open this cache in survival or adventure mode inside " + r.name + ".");
            return;
        }
        Progress state = game.progress(p);
        Page page = new Page(p, "Personal cache • " + r.name, 9, false);
        if (!state.available(r)) page.button(4, Material.CLOCK, "§7Claimed today", null, "§fReturns at 00:00 UTC.");
        else {
            Rules.Loot loot = game.rules.cache(p.getUniqueId(), r, state.day);
            page.button(4, loot.type(), "§6Claim " + loot.amount() + " × "
                    + loot.type().name().toLowerCase(java.util.Locale.ROOT).replace('_', ' '), () -> {
                if (Progress.eligible(p) && !p.isDead() && game.at(p.getLocation()) == r)
                    game.progress(p).claim(r, state.day);
            }, "§7One personal cache per raid each day.", "§aClick to take your reward.");
        }
        p.openInventory(page.inventory);
    }

    void raids(Player p) {
        Page page = new Page(p, "Raid Dungeons • Always open", 18, false);
        Progress state = game.progress(p);
        int slot = 0;
        for (Raid r : plugin.raids.values()) {
            Rules.Modifier mod = Rules.modifier(r, state.day);
            page.button(slot++, Material.ENDER_CHEST, "§6" + r.name, () -> {
                if (plugin.world() != null) {
                    p.teleportAsync(r.spawnAt(plugin.world()));
                    p.sendMessage("§6" + r.name + " §7• " + mod.description + " • /prison chest");
                }
            }, "§7" + mod.name + " • " + mod.description, game.encounters.status(r),
                    state.available(r) ? "§aPersonal cache ready" : "§7Cache returns at 00:00 UTC", "§eClick to travel");
        }
        p.openInventory(page.inventory);
    }

    void list(Player p, boolean admin, int number) {
        List<? extends Dungeon> all = admin ? game.destinations : game.ordered;
        int pages = Math.max(1, (all.size() + 44) / 45);
        int page = Math.clamp(number, 0, pages - 1);
        Page ui = new Page(p, (admin ? "Dungeon editor" : "Prison mastery") + " • " + (page + 1) + "/" + pages, 54, admin);
        Progress state = game.progress(p);
        for (int i = page * 45; i < Math.min(all.size(), (page + 1) * 45); i++) {
            Dungeon d = all.get(i);
            Rules.Modifier mod = Rules.modifier(d, state.day);
            if (admin) {
                boolean ready = !(d instanceof Mine m) || m.hasCube();
                ui.button(i % 45, d instanceof Raid ? Material.ENDER_CHEST : ready ? Material.DIAMOND_PICKAXE : Material.GRAY_DYE,
                        "§e" + d.title(), () -> detail(p, d, page), "§7" + d.id,
                        d instanceof Raid r ? game.encounters.status(r) : ready ? "§aCube marked" : "§cNeeds cube",
                        d.spawn == d.defaultSpawn ? "§7Original spawn" : "§aCustom spawn", "§7Today • " + mod.name);
            } else if (d instanceof Mine m) {
                int blocks = state.blocks(m);
                ui.button(i % 45, !m.hasCube() ? Material.GRAY_DYE : game.unlocked(state, m) ? Material.IRON_PICKAXE : Material.IRON_BARS,
                        "§6" + m.title(), () -> game.travel(p, m), "§7" + m.newMaterial,
                        "§f" + Rules.rankName(game.rules.rank(blocks)) + " • " + blocks + " blocks",
                        "§6" + Rules.coins(game.rules.price(m, state.prestige())) + " coins per block",
                        "§7" + mod.description, game.access(state, m));
            }
        }
        if (page > 0) ui.button(45, Material.ARROW, "§ePrevious", () -> list(p, admin, page - 1));
        if (page + 1 < pages) ui.button(53, Material.ARROW, "§eNext", () -> list(p, admin, page + 1));
        if (!admin) ui.button(50, Material.NETHER_STAR, "§6Prestige " + state.prestige(),
                () -> game.command(p, "prestige", new String[]{"prestige"}), "§7Check progress and next bonus");
        if (admin) ui.button(49, Material.ENDER_CHEST, "§eJump to raids", () -> list(p, true, game.ordered.size() / 45));
        else ui.button(49, Material.BOOK, "§6My progress", () -> game.show(p, new String[]{"progress"}));
        p.openInventory(ui.inventory);
    }

    void detail(Player p, Dungeon d, int page) {
        Page ui = new Page(p, "Edit • " + d.id, 27, true);
        String prefix = d instanceof Raid ? "raid " : "";
        ui.button(0, Material.ARROW, "§eBack", () -> list(p, true, page));
        ui.button(10, Material.ENDER_PEARL, "§aVisit " + d.title(), () -> command(p, prefix + "tp " + d.id),
                "§7" + d.spawn.getBlockX() + ", " + d.spawn.getBlockY() + ", " + d.spawn.getBlockZ());
        ui.button(11, Material.COMPASS, "§eSave my position and facing", () -> confirm(p, d, page, prefix + "setspawn " + d.id));
        ui.button(12, Material.RECOVERY_COMPASS, "§cRestore original arrival", () -> confirm(p, d, page, prefix + "unsetspawn " + d.id));
        ui.button(14, Material.WITHER_SKELETON_SKULL, "§cAwaken boss", () -> confirm(p, d, page, prefix + "boss " + d.id),
                d instanceof Raid r ? game.encounters.status(r) : "§7" + String.join(", ", ((Mine) d).bosses));
        if (d instanceof Mine m) {
            ui.button(15, Material.WOODEN_AXE, "§eMark and fill WorldEdit selection", () -> confirm(p, d, page, "setcube " + m.id),
                    m.hasCube() ? "§7" + Prison.str(m.cubeMin) + " to " + Prison.str(m.cubeMax) : "§7Select the mining area with //wand first.");
            if (m.hasCube()) {
                ui.button(16, Material.GOLDEN_PICKAXE, "§eRefill cube", () -> confirm(p, d, page, "reset " + m.id));
                ui.button(24, Material.BARRIER, "§cUnmark cube", () -> confirm(p, d, page, "unsetcube " + m.id));
            }
            ui.button(22, Material.BOOK, "§eChoose guardian", () -> guardians(p, m, page), "§7Or use /prison setboss " + m.id + " <id>");
            ui.button(23, Material.RED_DYE, "§cClear guardian list", () -> confirm(p, d, page, "clearboss " + m.id));
        } else {
            if (game.spawners != null) {
                for (String role : RaidSpawners.ROLES) {
                    int slot = 20 + RaidSpawners.ROLES.indexOf(role);
                    ui.button(slot, Material.SPAWNER, "§eMove " + role + " here",
                            () -> confirm(p, d, page, "raid movespawner " + d.id + " " + role),
                            game.spawners.describe((Raid) d, role), "§7Stand at the new point first.");
                }
            }
            ui.button(16, Material.CHEST, "§6Personal cache", () -> cache(p, (Raid) d), "§7Preview your own cache while inside.");
        }
        p.openInventory(ui.inventory);
    }

    private void guardians(Player p, Mine mine, int page) {
        Page ui = new Page(p, "Select guardian • " + mine.id, 18, true);
        int i = 0;
        for (String id : new java.util.TreeSet<>(game.rules.templates.values())) {
            if (i == 17) break;
            ui.button(i++, Material.ZOMBIE_HEAD, "§6" + id, () -> confirm(p, mine, page, "setboss " + mine.id + " " + id),
                    "§7Normal stats in prisons. Replaces current list.");
        }
        ui.button(17, Material.ARROW, "§eBack", () -> detail(p, mine, page));
        p.openInventory(ui.inventory);
    }

    private void confirm(Player p, Dungeon d, int page, String action) {
        Page ui = new Page(p, "Confirm • " + d.id, 9, true);
        ui.button(2, Material.LIME_DYE, "§aConfirm", () -> command(p, action), "§f/prison " + action);
        ui.button(6, Material.RED_DYE, "§cCancel", () -> detail(p, d, page));
        p.openInventory(ui.inventory);
    }

    private void command(Player p, String action) {
        if (Prison.admin(p)) plugin.onCommand(p, plugin.getCommand("prison"), "prison", action.split(" "));
    }
}
