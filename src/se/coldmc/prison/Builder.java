package se.coldmc.prison;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.function.mask.RegionMask;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.function.pattern.RandomPattern;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.session.ClipboardHolder;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockTypes;
import com.sk89q.worldedit.world.World;
import org.bukkit.Bukkit;

import java.io.File;
import java.io.FileInputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Every WorldEdit job: paste a prison, box it in barriers, fill its mining cube, undo an old automatic cube. */
final class Builder {
    private final Prison plugin;

    private final File schematics, directory;
    private final Map<String, BlockState> custom = new HashMap<>();
    private Map<String, List<String>> floorRuns;

    Builder(Prison plugin) {
        this.plugin = plugin;
        directory = plugin.getDataFolder();
        schematics = new File(Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit").getDataFolder(), "schematics");
    }

    // Only called on the server thread, before handing work to the single active editor.
    static World adapt(org.bukkit.World world) { return BukkitAdapter.adapt(world); }

    void prepareMix(List<Mine> mines) {
        custom.clear();
        for (Mine mine : mines) {
            if (!mine.hasCube()) continue;
            for (String[] row : mine.mix) {
                String id = row[0];
                if (!id.startsWith("nexo:") || custom.containsKey(id)) continue;
                var data = Hooks.nexoBlockData(id.substring(5));
                if (data != null) custom.put(id, BukkitAdapter.adapt(data));
            }
        }
    }

    Refills.Fill prepareFill(org.bukkit.World world, Mine mine) {
        World editWorld = adapt(world);
        prepareMix(List.of(mine));
        return () -> fill(editWorld, mine);
    }

    // Floor runs are only used by build/floors. Parse the large file once, on that worker.
    private Map<String, List<String>> floors() throws Exception {
        if (floorRuns != null) return floorRuns;
        Map<String, List<String>> runs = new HashMap<>();
        if (new File(directory, "floors.yml").exists()) {
            var yaml = PrisonData.read(directory, "floors.yml");
            for (String key : yaml.getKeys(false)) runs.put(key, List.copyOf(yaml.getStringList(key)));
        }
        floorRuns = Map.copyOf(runs);
        return floorRuns;
    }

    private EditSession session(World w) {
        // No undo history and no neighbour updates: a prison is millions of blocks, and keeping their
        // history on a 2 GB heap stalled the first build for hours (2026-11-24).
        return WorldEdit.getInstance().newEditSessionBuilder().world(w)
                .changeSetNull().fastMode(true).limitUnlimited().build();
    }

    private static BlockVector3 v(int[] a) {
        return BlockVector3.at(a[0], a[1], a[2]);
    }

    /** Paste the schematic so its lowest corner lands on paste[], then the barrier box, then fill the
     *  cube if the owner has marked one. */
    void build(World w, Mine m, boolean paste) throws Exception {
        try (EditSession es = session(w)) {
            if (paste) pasteSchematic(es, m, null);
        }
        if (paste) floors(w, m);
        try (EditSession es = session(w)) {
            es.makeFaces(new CuboidRegion(w, v(m.boxMin), v(m.boxMax)),
                    BlockTypes.BARRIER.getDefaultState());
        }
        if (m.hasCube()) fill(w, m);
    }

    /** The whole schematic, or only the tiles that reach into `only` (with a mask, nothing outside it changes). */
    private void pasteSchematic(EditSession es, Mine m, CuboidRegion only) throws Exception {
        if (only != null) es.setMask(new RegionMask(only));
        if (m.tiles.isEmpty()) {
            pasteOne(es, m.schematic, v(m.paste));
            return;
        }
        for (String[] t : m.tiles) {
            // each tile has its origin at its own min corner and is TILE wide
            int dx = Integer.parseInt(t[1]), dz = Integer.parseInt(t[2]);
            int x0 = m.paste[0] + dx, z0 = m.paste[2] + dz;
            if (only != null && (x0 > only.getMaximumPoint().x() || x0 + TILE - 1 < only.getMinimumPoint().x()
                    || z0 > only.getMaximumPoint().z() || z0 + TILE - 1 < only.getMinimumPoint().z())) continue;
            pasteOne(es, t[0], v(m.paste).add(dx, 0, dz));
            es.flushQueue();
        }
    }

    static final int TILE = 128;

    /** The ground the original export lacks (floors.yml, find_prison_floors.py): under plants, water and
     *  sand left floating, and a floor in the old mine pits. the owner, 2026-11-25. */
    void floors(World w, Mine m) throws Exception {
        String f = m.schematic.substring(m.schematic.lastIndexOf('/') + 1);
        List<String> runs = floors().get(f.endsWith(".schematic") ? f.substring(0, f.length() - 10) : f);
        if (runs == null || runs.isEmpty()) return;
        Map<String, BlockState> states = new HashMap<>();
        int bad = 0;
        try (EditSession es = session(w)) {
            for (String r : runs) {
                String[] p = r.split(" ");
                BlockState st = states.computeIfAbsent(p[4], this::state);
                if (st == null) {
                    bad++;
                    continue;
                }
                // block by block into one edit: a setBlocks per run made FAWE start (and wait for) a parallel
                // apply every time, about one run a second (2026-11-25)
                int y = m.paste[1] + Integer.parseInt(p[0]), z = m.paste[2] + Integer.parseInt(p[1]);
                for (int x = m.paste[0] + Integer.parseInt(p[2]); x <= m.paste[0] + Integer.parseInt(p[3]); x++)
                    es.setBlock(x, y, z, st);
            }
        }
        if (bad > 0) plugin.getLogger().warning(m.id + ": " + bad + " floor runs with an unknown block");
    }

    /** Undo the automatic cube of 2026-11-24 (the owner: "wrong placed mineable blocks surrounded by bedrock"):
     *  empty the cube and its one-block bedrock shell, then paste the original build back into exactly
     *  that space. Everything outside it is untouched. */
    void clearAuto(World w, Mine m) throws Exception {
        if (m.autoMin == null) return;
        int[] a = m.autoMin, b = m.autoMax;
        CuboidRegion r = new CuboidRegion(w, BlockVector3.at(a[0] - 1, a[1] - 1, a[2] - 1),
                BlockVector3.at(b[0] + 1, b[1], b[2] + 1));
        try (EditSession es = session(w)) {
            es.setBlocks((com.sk89q.worldedit.regions.Region) r, BlockTypes.AIR.getDefaultState());
        }
        try (EditSession es = session(w)) {
            pasteSchematic(es, m, r);
        }
    }

    /** A Raid Dungeon: the whole schematic (its chests and their loot included), then its barrier box. */
    void buildRaid(World w, Raid r) throws Exception {
        try (EditSession es = session(w)) {
            pasteOne(es, r.schematic, v(r.paste));
        }
        try (EditSession es = session(w)) {
            es.makeFaces(new CuboidRegion(w, v(r.boxMin), v(r.boxMax)),
                    BlockTypes.BARRIER.getDefaultState());
        }
    }

    private void pasteOne(EditSession es, String schematic, BlockVector3 minCorner) throws Exception {
        File f = new File(schematics, schematic);
        ClipboardFormat fmt = ClipboardFormats.findByFile(f);
        if (fmt == null) throw new IllegalStateException("unknown schematic format: " + f);
        Clipboard cb;
        try (ClipboardReader r = fmt.getReader(new FileInputStream(f))) {
            cb = r.read();
        }
        try (cb) {
            BlockVector3 to = minCorner.add(cb.getOrigin().subtract(cb.getRegion().getMinimumPoint()));
            Operations.complete(new ClipboardHolder(cb).createPaste(es).to(to).ignoreAirBlocks(true).build());
        }
    }

    /** A fresh random mix in the whole cube. Nexo ores go in as the note-block state Nexo reads them by. */
    void fill(World w, Mine m) throws Exception {
        RandomPattern rp = new RandomPattern();
        int n = 0;
        for (String[] e : m.mix) {
            BlockState s = state(e[0]);
            if (s == null) {
                plugin.getLogger().warning(m.id + ": unknown block in mix: " + e[0]);
                continue;
            }
            rp.add(s, Double.parseDouble(e[1]));
            n++;
        }
        if (n == 0) rp.add(BlockTypes.STONE.getDefaultState(), 1);
        try (EditSession es = session(w)) {
            // the owner, 2026-11-25: the mine is only the minable part - bedrock (and barrier) inside the cube stays
            es.setMask(com.sk89q.worldedit.function.mask.Masks.negate(
                    new com.sk89q.worldedit.function.mask.BlockTypeMask(es, BlockTypes.BEDROCK, BlockTypes.BARRIER)));
            es.setBlocks((com.sk89q.worldedit.regions.Region) new CuboidRegion(w, v(m.cubeMin), v(m.cubeMax)), (com.sk89q.worldedit.function.pattern.Pattern) rp);
        }
    }

    /** Shave off every outer face of a selection that is (almost) all bedrock or barrier, so the cube is
     *  only the minable inside (the owner, 2026-11-25). Returns null if nothing minable is left. */
    int[][] trimBedrock(World world, int[] a0, int[] b0) {
        try (EditSession edit = session(world)) {
            return trimBedrock((x, y, z) -> {
                var type = edit.getBlock(BlockVector3.at(x, y, z)).getBlockType();
                return type == BlockTypes.BEDROCK || type == BlockTypes.BARRIER;
            }, a0, b0);
        }
    }

    interface HardBlock { boolean test(int x, int y, int z); }

    static int[][] trimBedrock(HardBlock w, int[] a0, int[] b0) {
        int[] a = a0.clone(), b = b0.clone();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int axis = 0; axis < 3; axis++) {
                for (int side = 0; side < 2; side++) {
                    if (a[axis] > b[axis]) return null;
                    int at = side == 0 ? a[axis] : b[axis];
                    if (hard(w, a, b, axis, at) >= 0.9) {
                        if (side == 0) a[axis]++;
                        else b[axis]--;
                        changed = true;
                    }
                }
            }
        }
        return a[0] <= b[0] && a[1] <= b[1] && a[2] <= b[2] ? new int[][]{a, b} : null;
    }

    private static double hard(HardBlock w, int[] a, int[] b, int axis, int at) {
        int n = 0, hard = 0;
        int[] lo = a.clone(), hi = b.clone();
        lo[axis] = hi[axis] = at;
        for (int x = lo[0]; x <= hi[0]; x++)
            for (int y = lo[1]; y <= hi[1]; y++)
                for (int z = lo[2]; z <= hi[2]; z++) {
                    n++;
                    if (w.test(x, y, z)) hard++;
                }
        return n == 0 ? 1 : (double) hard / n;
    }

    private BlockState state(String id) {
        if (id.startsWith("nexo:")) return custom.get(id);
        String key = id.toLowerCase(Locale.ROOT);
        var type = BlockTypes.get(key.indexOf(':') < 0 ? "minecraft:" + key : key);
        return type == null ? null : type.getDefaultState();
    }
}
