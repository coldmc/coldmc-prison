package se.coldmc.prison;
import java.io.*;
import java.util.*;
import java.util.logging.Logger;
import java.nio.file.*;
import java.lang.reflect.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.scheduler.BukkitScheduler;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.plugin.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.util.BoundingBox;
import org.objenesis.ObjenesisStd;
import net.bytebuddy.ByteBuddy;
import net.bytebuddy.implementation.InvocationHandlerAdapter;
import static net.bytebuddy.matcher.ElementMatchers.namedOneOf;

public final class PrisonCheck {
    static <T> T stub(Class<T> type, InvocationHandler handle, String... names) throws Exception {
        return new ByteBuddy().subclass(Object.class).implement(type)
            .method(namedOneOf(names)).intercept(InvocationHandlerAdapter.of(handle))
            .make().load(PrisonCheck.class.getClassLoader()).getLoaded().asSubclass(type).getConstructor().newInstance();
    }
    static void put(Class<?> type, Object obj, String name, Object value) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        f.set(obj,value);
    }
    static Prison prison;
    static Player player;
    static ConsoleCommandSender console;
    static World world;
    static boolean admin=true;
    static boolean blocked, floor=true, liquid, loaded=true, queued, chunkLoaded=true, allowLift=true;
    static final Thread primary=Thread.currentThread();
    static final Queue<Runnable> main=new ArrayDeque<>(), workers=new ArrayDeque<>();
    static java.util.concurrent.CompletableFuture<Chunk> chunk;
    static final List<String> fills=new ArrayList<>();
    static boolean failFill;
    static void worker() {
        var task=new java.util.concurrent.FutureTask<Void>(workers.remove(),null);
        Thread.ofPlatform().start(task);
        try {task.get(10, java.util.concurrent.TimeUnit.SECONDS);} catch(Exception e) {throw new AssertionError(e);}
    }
    static void drain() {
        int count=0;
        while(!workers.isEmpty() || !main.isEmpty()){
            assert workers.size()<=1;
            if(++count>1000)throw new AssertionError("queue stuck");
            if(!workers.isEmpty())worker(); else main.remove().run();
        }
    }
    static void requireMain() {assert Thread.currentThread()==primary : "worker touched live server state";}
    static Location standing, arrival;
    static List<String> messages = new ArrayList<>();
    static String run(CommandSender sender, String line) {
        messages.clear(); arrival=null;
        if(!prison.onCommand(sender, null, "prison", line.split(" "))) throw new AssertionError(line);
        drain();
        return String.join(" ",messages);
    }
    static void expect(CommandSender sender, String line, String expected) {
        String result=run(sender,line);
        if (!result.contains(expected)) throw new AssertionError(line+" -> "+result+" expected "+expected);
    }
    static void tp(CommandSender sender, String line, Location expected) {
        String result=run(sender,line);
        if (arrival==null || !arrival.equals(expected)) throw new AssertionError(line+" -> "+result+" "+arrival+" expected "+expected);
    }
    static List<String> complete(String... args) {
        return prison.onTabComplete(player,null,"prison",args);
    }
    static Player account() throws Exception {
        Map<NamespacedKey,Object> map=new HashMap<>();
        var data=stub(org.bukkit.persistence.PersistentDataContainer.class,(o,m,a)->switch(m.getName()){
            case "getOrDefault" -> map.getOrDefault((NamespacedKey)a[0],a[2]);
            case "set" -> {map.put((NamespacedKey)a[0],a[2]);yield null;}
            default -> throw new AssertionError(m);
        },"set","getOrDefault");
        UUID uuid=UUID.randomUUID();
        return stub(Player.class,(o,m,a)->switch(m.getName()){
            case "getPersistentDataContainer" -> data;
            case "getUniqueId" -> uuid;
            case "isOnline" -> true;
            case "sendMessage" -> null;
            default -> throw new AssertionError(m);
        },"getPersistentDataContainer","getUniqueId","sendMessage","isOnline");
    }
    static void gameplay(Gameplay game, Rules rules) throws Exception {
        Player first=account(), other=account();
        long sunday=java.time.Instant.parse("2026-12-20T23:59:59Z").toEpochMilli();
        Progress p=new Progress(first,rules,sunday), q=new Progress(other,rules,sunday);
        Progress monday=new Progress(first,rules,sunday+1000);
        assert monday.day==p.day+1 && Rules.week(monday.day)==Rules.week(p.day)+1;
        assert rules.rush(sunday+1000) && !rules.rush(sunday);
        assert rules.rush(sunday+600999) && !rules.rush(sunday+601000);
        assert rules.changeIn(sunday+1000)==600000;
        assert rules.templates.keySet().equals(prison.raids.keySet());
        assert rules.maxActive==3;
        var templates = YamlConfiguration.loadConfiguration(new File("mythic/coldmc_prison_raids.yml"));
        var pack = YamlConfiguration.loadConfiguration(new File("mythic/Packs/PrisonWorldVariants/Mobs/world_variants.yml"));
        assert pack.getKeys(false).size() == 10 && templates.getKeys(false).size() == 10;
        assert RaidSpawners.fixed(0,0) && RaidSpawners.fixed(0,1);
        assert !RaidSpawners.fixed(1,1) && !RaidSpawners.fixed(0,2);
        File directory = new File("mythic/spawners");
        assert directory.listFiles((dir, name) -> name.endsWith(".yml")).length == 40;
        for (Raid raid : prison.raids.values()) {
            String base = rules.templates.get(raid.id), boosted = rules.raidTemplate(raid);
            List<Location> seen=new ArrayList<>();
            for(String role:RaidSpawners.ROLES) {
                String k=RaidSpawners.name(raid,role);
                var points = YamlConfiguration.loadConfiguration(new File(directory, k + ".yml"));
                assert points.getKeys(false).equals(Set.of(k));
                var config=points.getConfigurationSection(k);
                assert config!=null && config.getString("World").equals(prison.worldName);
                assert config.getString("MobName").equals(role.equals("boss")?boosted:base);
                assert !config.getBoolean("UseTimer",true) && config.getBoolean("CheckForPlayers");
                assert config.getInt("MobsPerSpawn")==1 && config.getString("MaxMobs").equals("1");
                assert config.getInt("Radius")==0 && config.getInt("RadiusY")==0;
                Location spot=new Location(world,config.getInt("X")+.5,config.getInt("Y")+1,config.getInt("Z")+.5);
                assert game.at(spot)==raid && spot.distanceSquared(raid.spawnAt(world))>=64;
                assert seen.stream().noneMatch(pt->pt.distanceSquared(spot)<64);
                seen.add(spot);
            }
            assert boosted.equals("worldvariant_" + base) && !templates.contains(boosted);
            assert templates.getDouble(base + ".Health") > 0 && templates.getDouble(base + ".Damage") > 0;
            assert pack.getDouble(boosted + ".Health") == templates.getDouble(base + ".Health") * 10;
            assert pack.getDouble(boosted + ".Damage") == templates.getDouble(base + ".Damage") * 2;
            assert pack.getDouble(boosted + ".Options.Scale") == 4 && !templates.contains(base + ".Options.Scale");
            assert !pack.contains(boosted + ".Skills") && !pack.contains(boosted + ".BossBar");
            String type = pack.getString(boosted + ".Type");
            assert type.equals(templates.getString(base + ".Type"));
            Raid.Space space = Raid.Space.forType(type);
            assert space.height() >= (type.equals("SPIDER") ? 3.6 : type.equals("ZOGLIN") ? 5.6 : 7.8);
            assert space.radius() >= (type.equals("SPIDER") || type.equals("ZOGLIN") ? 2.8 : 1.2);
        }
        System.out.println("PASS: 40 distinct native MythicMobs points, 3 guards and 1 boss per raid, inside bounds and separated.");
        Set<String> chunks = new HashSet<>();
        World sparse = stub(World.class,(obj,method,args) -> {
            String key = args[0] + "," + args[1];
            chunks.add(key);
            return !key.equals("1,1");
        }, "isChunkLoaded");
        assert !Raid.Space.forType("SPIDER").loaded(sparse,13,13);
        assert chunks.size()==4;
        assert Raid.Space.forType("ZOMBIE").loaded(sparse,13,13);
        System.out.println("PASS: all worldvariant_ copies have 10x HP, 2x damage, scale 4 and size-aware loaded chunk checks.");
        for(Raid r:prison.raids.values()){
            assert p.available(r) && q.available(r);
            Rules.Loot preview=rules.cache(first.getUniqueId(),r,p.day);
            assert preview.equals(rules.cache(first.getUniqueId(),r,p.day));
            assert preview.amount()>0 && preview.amount()<=64;
            p.set("cache."+r.id,p.day);
            assert !p.available(r) && q.available(r) && monday.available(r);
            assert Rules.modifier(r,p.day)!=Rules.modifier(r,p.day+1);
            assert Rules.modifier(r,p.day)==Rules.modifier(r,p.day+3);
        }
        for(var goal:Rules.Goal.values()) p.advance(goal,9999);
        int payout=rules.tasks.stream().mapToInt(Rules.Task::reward).sum();
        assert p.bank()==payout;
        for(var goal:Rules.Goal.values()) p.advance(goal,9999);
        assert p.bank()==payout && q.bank()==0;
        for(var task:rules.tasks) assert p.count(task)==task.target() && monday.count(task)==0;
        monday.advance(Rules.Goal.BOSSES,1);
        assert monday.bank()==payout+3;
        Progress tuesday=new Progress(first,rules,sunday+86401000);
        for(var task:rules.tasks) if(task.goal()==Rules.Goal.BOSSES) assert tuesday.count(task)==(task.weekly()?1:0);
        System.out.println("PASS: daily cache isolation for 10 raids, UTC Sunday/Monday rollover, weekly carry, one payout and Rush boundaries.");
        for(Mine mine:game.ordered) assert !game.unlocked(q,mine);
        for(Mine mine:game.ordered) {mine.cubeMin=mine.autoMin;mine.cubeMax=mine.autoMax;}
        game.refresh();
        for(Mine m:game.ordered){
            Mine n=game.next(m);
            assert game.unlocked(q,m) && (n==null || !game.unlocked(q,n));
            for(int i=1;i<=rules.unlock;i++) {
                q.mined(m,n,Rules.Modifier.RICH,false);
                assert n==null || game.unlocked(q,n)==(i==rules.unlock);
            }
            assert q.blocks(m)==128 && rules.rank(q.blocks(m))==1 && p.blocks(m)==0;
        }
        Mine a=game.ordered.getFirst(), b=game.ordered.get(1);
        int before=q.bank();
        for(int i=rules.unlock;i<rules.master;i++) q.mined(a,b,Rules.Modifier.RICH,true);
        assert rules.rank(q.blocks(a))==3 && q.bank()==before+5+(rules.master-rules.unlock)/rules.goldEvery;
        assert new Progress(other,rules,sunday+1000).blocks(a)==rules.master;
        assert !q.prestige(game.ordered) && q.prestige()==0;
        assert rules.price(a,0)==2000 && rules.price(b,0)==2200 && rules.price(game.ordered.getLast(),0)==20200;
        q.credit(a); q.credit(b);
        assert q.pay(d->false)==-1 && q.pending()==4200;
        assert new Progress(other,rules,sunday+1000).pending()==4200;
        assert q.pay(d->d==.42)==4200 && q.pay(d->{throw new AssertionError();})==0;
        assert p.pending()==0 && q.pending()==0;
        for (Mine m:game.ordered) q.set("mined."+m.id,rules.master);
        q.set("cache.mushroom_hollow",q.day);
        q.credit(a);
        int savedGold=q.bank(),savedDaily=q.get("daily.blocks");
        assert q.prestige(game.ordered) && q.prestige()==1;
        assert q.pending()==2000 && savedGold==q.bank() && savedDaily==q.get("daily.blocks");
        assert !q.available(prison.raids.get("mushroom_hollow"));
        assert game.unlocked(q,a) && !game.unlocked(q,b) && !q.prestige(game.ordered);
        for (Mine m:game.ordered) assert q.blocks(m)==0 && q.get("unlocked."+m.id)==0;
        q.credit(b);
        assert q.pay(d->d==.43)==4300 && q.pending()==10;
        for (int i=0;i<9;i++)q.credit(b);
        assert q.pay(d->d==2.08)==20800 && q.pending()==0;
        q.set("prestige",rules.prestigeLimit);
        for (Mine m:game.ordered) q.set("mined."+m.id,rules.master);
        assert !q.prestige(game.ordered) && q.blocks(b)==rules.master;
        System.out.println("PASS: tiered coins, failed deposit recovery, exact fractions, prestige reset, retained rewards and cap.");
        a.cubeMin=null;
        game.refresh();
        assert !game.unlocked(p,a) && game.unlocked(p,b);
        System.out.println("PASS: all 92 unlocks, mastery rewards, Golden Rush gold, inactive cube skips and persistent per-account counters.");
        prison.load();
    }

    public static void main(String[] args) throws Exception {
        Path data=Files.createTempDirectory(Path.of(args[1]), "run-");
        for (String file : List.of("mines.yml","raids.yml","config.yml","floors.yml"))
            Files.createSymbolicLink(data.resolve(file),Path.of(args[0],file).toAbsolutePath());
        Path file=data.resolve("overrides.yml");
        prison = new ObjenesisStd().newInstance(Prison.class);
        put(JavaPlugin.class, prison,"dataFolder", data.toFile());
        put(Prison.class, prison, "busy", new AtomicBoolean());
        put(JavaPlugin.class, prison,"configFile", data.resolve("config.yml").toFile());
        put(JavaPlugin.class, prison,"classLoader", PrisonCheck.class.getClassLoader());
        put(JavaPlugin.class, prison,"logger",Logger.getLogger("Offline"));
        for (String field : List.of("mines","raids","extraExp","nexoExp")) put(Prison.class,prison,field,new LinkedHashMap<>());
        put(Prison.class,prison,"cancel",new AtomicBoolean());
        prison.refills=new Refills(prison,(w,m)->{
            requireMain();
            return () -> {
                assert Thread.currentThread()!=primary;
                if(failFill){failFill=false;throw new IOException("test failure");}
                fills.add(m.id);
            };
        });
        Block block=stub(Block.class,(o,m,a)-> liquid,"isLiquid");
        world=stub(World.class,(o,m,a)-> {requireMain(); return switch(m.getName()){
            case "getName" -> "world_prison";
            case "getPlayers" -> List.of(player);
            case "isChunkLoaded" -> chunkLoaded;
            case "getChunkAtAsync" -> chunk=new java.util.concurrent.CompletableFuture<Chunk>();
            case "hasCollisionsIn" -> blocked || (floor && ((BoundingBox)a[0]).getMinY()<standing.getY());
            case "getBlockAt" -> block;
            default -> throw new AssertionError(m);
        };},"getName","hasCollisionsIn","getBlockAt","getPlayers","isChunkLoaded","getChunkAtAsync");
        player=stub(Player.class,(o,m,a)-> {requireMain();return switch(m.getName()){
            case "getLocation" -> standing.clone();
            case "hasPermission" -> admin;
            case "teleport" -> { if(allowLift)arrival=((Location)a[0]).clone(); yield allowLift; }
            case "teleportAsync" -> { arrival=((Location)a[0]).clone(); yield java.util.concurrent.CompletableFuture.completedFuture(true); }
            case "getWorld" -> world;
            case "isOnline" -> true;
            case "sendMessage" -> {messages.add((String)a[0]); yield null;}
            default -> throw new AssertionError(m);
        };},"getLocation","teleport","teleportAsync","sendMessage","hasPermission","getWorld","isOnline");
        console=stub(ConsoleCommandSender.class,(o,m,a)->{messages.add((String)a[0]);return null;},"sendMessage");
        PluginManager pm=stub(PluginManager.class,(o,m,a)->false,"isPluginEnabled");
        BukkitScheduler scheduler=stub(BukkitScheduler.class,(o,m,a)->{
            if(m.getName().equals("runTaskAsynchronously")){requireMain();queued=true;workers.add((Runnable)a[1]);}
            else main.add((Runnable)a[1]);
            return null;
        },"runTaskAsynchronously","runTask");
        Server server=stub(Server.class,(o,m,a)->switch(m.getName()){
            case "getWorld" -> loaded && a[0].equals("world_prison")?world:null;
            case "getPlayerExact" -> a[0].equals("Miner") ? player:null;
            case "getPluginManager" -> pm;
            case "getScheduler" -> scheduler;
            default -> throw new AssertionError(m);
        },"getWorld","getPlayerExact","getPluginManager","getScheduler");
        put(Bukkit.class,null,"server",server);
        prison.load();
        assert prison.mines.size()==92 && prison.raids.size()==10;
        System.out.println("Loaded all 102 locations.");
        admin=false;
        for(String line:List.of("tp a","raid tp cyan_vault","reload","edit","boss a","setspawn a","raid build all","build all","clearcubes","setcube a","raid boss cyan_vault","raid movespawner cyan_vault boss","raid spawners cyan_vault"))
            expect(player,line,"requires prison.admin");
        assert !complete("").contains("edit") && complete("raid","set").isEmpty();
        assert complete("progress","").size()==92;
        admin=true;
        assert complete("edit","").size()==102;
        assert complete("raid","movespawner","").size()==10;
        assert complete("raid","movespawner","cyan_vault","guard").size()==3;
        assert complete("pre").contains("prestige");
        System.out.println("PASS: permission boundary, editor coverage, and non-admin completions.");
        Rules rules = new Rules(YamlConfiguration.loadConfiguration(new File("res/gameplay.yml")));
        Gameplay game = new Gameplay(prison,rules);
        for(Dungeon d : game.destinations) assert game.at(d.spawnAt(world))==d;
        System.out.println("PASS: 102 indexed arrival points.");
        gameplay(game, rules);
        assert complete("sets").equals(List.of("setspawn"));
        assert complete("raid","set").equals(List.of("setspawn"));
        assert complete("setspawn","").size()==92;
        assert complete("raid","setspawn","").size()==10;
        assert complete("raid","unsetspawn","MU").equals(List.of("mushroom_hollow"));
        assert complete("raid","build","").contains("all");
        assert !complete("raid","tp","").contains("all");
        expect(console,"setspawn a","as a player");
        expect(console,"raid setspawn mushroom_hollow","as a player");
        expect(player,"setspawn","<id>");
        expect(player,"setspawn all","Unknown prison");
        expect(player,"raid setspawn all","Unknown raid");
        expect(player,"raid setspawn mushroom_hollow all","<id>");
        expect(player,"tp a Miner","<id>");
        assert arrival==null;
        expect(console,"tp a Missing","offline");
        standing = new Location(null,30.5,91,3282.5);
        expect(player,"setspawn a","world_prison");
        standing.setWorld(world);
        expect(player,"raid setspawn mushroom_hollow","inside");
        expect(player,"setspawn b","inside");
        loaded=false; expect(player,"setspawn a","not loaded"); loaded=true;
        blocked=true; expect(player,"setspawn a","upright"); blocked=false;
        floor=false; expect(player,"setspawn a","dry ground"); floor=true;
        liquid=true; expect(player,"setspawn a","dry ground"); liquid=false;
        assert Files.notExists(file);
        boolean[] applied={false};
        prison.saveOverride(player,"a.bosses",List.of("mythic:First"),()->{requireMain();applied[0]=true;});
        assert !applied[0] && Files.notExists(file) && prison.busy.get();
        prison.saveOverride(player,"a.bosses",List.of("mythic:Second"),()->{throw new AssertionError();});
        assert workers.size()==1 && messages.getLast().contains("Wait");
        worker();
        assert Files.readString(file).contains("mythic:First") && !applied[0] && prison.busy.get();
        drain();
        assert applied[0] && !prison.busy.get();
        System.out.println("PASS: serialized atomic saves on worker, server thread acknowledgement after success.");
        System.out.println("PASS: completion, validation, wrong world, box, blocked, floating and liquid checks.");
        Files.writeString(file,"a:\n  bosses: ['mythic:KeepMe']\n  cube:\n    min: [40, 81, 3287]\n    max: [48, 89, 3295]\n");
        prison.load();
        standing=new Location(world,40.5,89,3290.5);
        expect(player,"setspawn a","mining cube");
        standing.setY(90);
        expect(player,"setspawn a","mining cube");
        standing=new Location(world,39.9,88,3290.5);
        expect(player,"setspawn a","mining cube");
        List<Dungeon> destinations=new ArrayList<>(prison.mines.values());
        destinations.addAll(prison.raids.values());
        Map<String,Location> originals = new HashMap<>(), saved = new HashMap<>();
        for(Dungeon d : destinations) {
            String prefix=d instanceof Raid ? "raid ":"";
            assert d.spawnProblem(d.defaultSpawn)==null : d.id+" problem: "+d.spawnProblem(d.defaultSpawn);
            Location original=d.spawnAt(world); originals.put(d.spawnKey,original);
            assert original.getPitch()==0;
            standing=original.clone().add(0.125,0.5,-0.25);
            standing.setYaw(-67.375f);standing.setPitch(21.75f);
            saved.put(d.spawnKey,standing);
            expect(player,prefix+"setspawn "+d.id.toUpperCase(Locale.ROOT),"§aSpawn");
            tp(player,prefix+"tp "+d.id,standing);
            tp(console,prefix+"tp "+d.id+" Miner",standing);
        }
        System.out.println("PASS: setspawn and both tp forms for every mine/raid.");
        prison.load();
        assert prison.mines.get("a").hasCube();
        standing=new Location(world,40.5,89,3290.5);
        expect(player,"reset a","Queued 1");
        assert queued && fills.equals(List.of("a")) && !prison.mines.get("a").filling;
        assert arrival.equals(saved.get("a.spawn")) : "refill sent the player to the wrong spawn";
        System.out.println("PASS: refill relocated the miner to the saved spawn and scheduled the fill.");
        expect(player,"unsetcube a","has no cube");
        prison.load();
        assert !prison.mines.get("a").hasCube();
        assert prison.mines.get("a").bosses.equals(List.of("mythic:KeepMe"));
        for(Dungeon d:destinations){
            String prefix=d instanceof Raid ? "raid ":"";
            tp(player,prefix+"tp "+d.id,saved.get(d.spawnKey));
            expect(player,prefix+"unsetspawn "+d.id,"Restored");
            tp(player,prefix+"tp "+d.id,originals.get(d.spawnKey));
        }
        prison.load();
        for(Dungeon d:destinations) tp(player,(d instanceof Raid?"raid ":"")+"tp "+d.id,originals.get(d.spawnKey));
        System.out.println("PASS: saved full position, yaw/pitch, independent restore and reload for all 102, retained bosses on unsetcube.");
        prison.saveOverride(player, "a.cube", Map.of("min",List.of(33,88,3284),"max",List.of(35,90,3286)),()->{});
        drain();
        standing=saved.get("a.spawn").clone().add(5,0,0);
        expect(player,"setspawn a","§aSpawn");
        prison.load();
        assert prison.mines.get("a").hasCube() && prison.mines.get("a").cubeMin[0]==33;
        expect(player,"unsetspawn a","Cannot restore");
        tp(player,"tp a",standing);
        expect(player,"unsetcube a","has no cube");
        expect(player,"unsetspawn a","Restored");
        expect(player,"setboss a vanilla:ZOMBIE","boss:");
        assert prison.mines.get("a").bosses.equals(List.of("vanilla:ZOMBIE"));
        prison.load();
        assert prison.mines.get("a").bosses.equals(List.of("vanilla:ZOMBIE"));
        expect(player,"clearboss a","no boss");
        prison.load();
        assert prison.mines.get("a").bosses.isEmpty();
        System.out.println("PASS: cube persistence, overlapping default protection, boss set/clear and reload.");
        standing=saved.get("a.spawn");
        String bad="a: [broken";
        Files.writeString(file,bad);
        expect(player,"setspawn a","Could not save");
        assert Files.readString(file).equals(bad);
        tp(player,"tp a",originals.get("a.spawn"));
        Files.writeString(file,"a:\n  spawn: [1, 2, banana]\nraids:\n  cyan_vault:\n    spawn: [1, 2, 3, 0, 0]\n");
        prison.load();
        tp(player,"tp a",originals.get("a.spawn"));
        tp(player,"raid tp cyan_vault",originals.get("raids.cyan_vault.spawn"));
        System.out.println("PASS: malformed file stays intact. Invalid overrides fall back to generated spawns.");
        asyncChecks(data, rules);
    }

    static void asyncChecks(Path dir, Rules rules) throws Exception {
        var before=prison.mines.get("a");
        Files.writeString(dir.resolve("gameplay.yml"),"bad: [config");
        expect(console,"reload","Could not reload");
        assert !prison.busy.get() && before==prison.mines.get("a");
        int[] lo={0,0,0},hi={7,7,7};
        int[][] inside=Builder.trimBedrock((x,y,z)->x==0 || x==7 || y==0 || z==7,lo,hi);
        assert Arrays.equals(inside[0],new int[]{1,1,0}) && Arrays.equals(inside[1],new int[]{6,7,6});
        assert lo[0]==0 && hi[2]==7;
        assert Builder.trimBedrock((x,y,z)->true,lo,hi)==null;
        System.out.println("PASS: failed worker reload retained the live layout and selection trim kept the original corners.");
        Mine a=before, b=prison.mines.get("b");
        a.cubeMin=new int[]{40,81,3287};a.cubeMax=new int[]{48,89,3295};
        a.broken=10;
        standing=new Location(world,40.5,89,3290.5);
        fills.clear();
        chunkLoaded=false;
        assert prison.refills.request(a,true);
        assert !prison.refills.request(a,true);
        main.remove().run();
        assert a.filling && workers.isEmpty() && chunk!=null && !chunk.isDone();
        chunk.complete(null);drain();
        assert !a.filling && fills.isEmpty() && a.broken==10;
        chunkLoaded=true;
        allowLift=false;
        assert prison.refills.request(a,true);
        drain();
        assert !a.filling && fills.isEmpty() && a.broken==10;
        allowLift=true;
        System.out.println("PASS: chunk waits never block and failed loads or cancelled lifts prevent a fill.");
        for(Mine mine:prison.mines.values()){
            mine.cubeMin=mine.boxMin.clone();mine.cubeMax=mine.boxMin.clone();
            assert prison.refills.request(mine,true);
        }
        assert main.size()==1 && workers.isEmpty();
        main.remove().run();
        assert workers.size()==1 && a.filling && !b.filling;
        assert !prison.refills.request(a,true);
        worker();
        assert a.filling && !b.filling;
        drain();
        assert fills.equals(new ArrayList<>(prison.mines.keySet()));
        assert !prison.refills.active() && a.broken==0 && !a.filling;
        fills.clear(); failFill=true;
        a.broken=19;
        prison.refills.request(a,true);prison.refills.request(b,true);drain();
        assert fills.equals(List.of("b")) && !a.filling && a.broken==19 && !prison.refills.active();
        prison.refills.request(a,true);prison.refills.cancelWaiting();drain();
        assert fills.equals(List.of("b"));
        System.out.println("PASS: 92 queued resets in order, one worker at a time, failure recovery and cancellation.");
        var game=new Gameplay(prison,rules);
        prison.game=game;
        game.queueWave(a,List.of());
        game.queueWave(b,List.of());
        assert main.size()==1;
        main.remove().run();
        assert main.size()==1;
        drain();
        System.out.println("PASS: coincident waves drain one per tick and discard empty encounters.");
        var field=Mining.class.getDeclaredField("payouts");field.setAccessible(true);
        @SuppressWarnings("unchecked") Set<Player> payments=(Set<Player>)field.get(game.mining);
        for(int i=0;i<19;i++)payments.add(account());
        game.mining.startPayments();
        assert payments.size()==11 && main.size()==1;
        main.remove().run();
        assert payments.size()==3 && main.size()==1;
        drain();assert payments.isEmpty();
        prison.onMain(()->{throw new AssertionError("stale callback");});
        prison.closing=true;drain();
        System.out.println("PASS: processed 19 simulated miners in batches of 8/8/3, discarded callbacks after disable.");
    }
}
