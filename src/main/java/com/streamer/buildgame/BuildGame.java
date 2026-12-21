package com.streamer.buildgame;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

public class BuildGame extends JavaPlugin implements Listener {

    private static final Material[] FLOOR_BLOCKS = {Material.IRON_BLOCK, Material.GOLD_BLOCK, Material.DIAMOND_BLOCK};
    private static final int FLOORS = FLOOR_BLOCKS.length;

    private final int[] floorCount = new int[FLOORS];
    private final Map<UUID, Long> sessionStart = new HashMap<>();
    private int pendingTnt = 0;
    private int countdown = -1;
    private int wins;
    private int coins;
    private YamlConfiguration data;
    private File dataFile;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        wins = data.getInt("wins", 0);
        coins = data.getInt("coins", 0);

        getServer().getPluginManager().registerEvents(this, this);
        scanFloors();

        for (Player p : Bukkit.getOnlinePlayers()) {
            sessionStart.put(p.getUniqueId(), System.currentTimeMillis());
            setupScoreboard(p);
        }
        Bukkit.getScheduler().runTaskTimer(this, this::tickSecond, 20L, 20L);
    }

    @Override
    public void onDisable() {
        for (UUID id : sessionStart.keySet()) {
            data.set("playtime." + id, totalSeconds(id));
        }
        saveData();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);

        if (name.equals("custom")) {
            if (args.length < 2 || !args[0].equalsIgnoreCase("win")) {
                sender.sendMessage(ChatColor.YELLOW + "Pakai: /custom win <1-25>");
                return true;
            }
            int target;
            try {
                target = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                sender.sendMessage(ChatColor.RED + "Angka tidak valid.");
                return true;
            }
            if (target < 1 || target > 25) {
                sender.sendMessage(ChatColor.RED + "Target win harus 1 sampai 25.");
                return true;
            }
            getConfig().set("win-target", target);
            saveConfig();
            sender.sendMessage(ChatColor.GREEN + "Target win diatur ke " + target);
            return true;
        }

        if (name.equals("buildarea")) {
            if (!(sender instanceof Player)) {
                sender.sendMessage(ChatColor.RED + "Perintah ini hanya untuk pemain.");
                return true;
            }
            Location loc = ((Player) sender).getLocation();
            Block b = loc.getBlock();
            getConfig().set("build.world", loc.getWorld().getName());
            getConfig().set("build.x", b.getX());
            getConfig().set("build.y", b.getY());
            getConfig().set("build.z", b.getZ());
            saveConfig();
            scanFloors();
            sender.sendMessage(ChatColor.GREEN + "Posisi gedung disimpan.");
            return true;
        }

        if (name.equals("buildcreate")) {
            if (!(sender instanceof Player)) {
                sender.sendMessage(ChatColor.RED + "Perintah ini hanya untuk pemain.");
                return true;
            }
            Block base = ((Player) sender).getLocation().getBlock();
            World w = base.getWorld();
            int ox = base.getX();
            int oy = base.getY();
            int oz = base.getZ();

            getConfig().set("build.world", w.getName());
            getConfig().set("build.x", ox);
            getConfig().set("build.y", oy);
            getConfig().set("build.z", oz);
            saveConfig();

            // Kotak luar 12 x 12 x 32: lantai dan langit-langit bedrock, dinding bedrock, bagian dalam 10 x 10 x 30 kosong.
            for (int x = ox - 1; x <= ox + 10; x++) {
                for (int y = oy - 1; y <= oy + 30; y++) {
                    for (int z = oz - 1; z <= oz + 10; z++) {
                        boolean shell = x == ox - 1 || x == ox + 10
                                || z == oz - 1 || z == oz + 10
                                || y == oy - 1 || y == oy + 30;
                        w.getBlockAt(x, y, z).setType(shell ? Material.BEDROCK : Material.AIR, false);
                    }
                }
            }
            scanFloors();
            sender.sendMessage(ChatColor.GREEN + "Kotak bedrock dibuat. Posisi gedung disimpan.");
            return true;
        }

        if (name.equals("gift")) {
            if (args.length < 1) {
                sender.sendMessage(ChatColor.YELLOW + "Pakai: /gift <nama> [jumlah]");
                return true;
            }
            int count = 1;
            int end = args.length;
            try {
                count = Integer.parseInt(args[args.length - 1]);
                end--;
            } catch (NumberFormatException ignored) { }
            if (end == 0) {
                sender.sendMessage(ChatColor.YELLOW + "Pakai: /gift <nama> [jumlah]");
                return true;
            }
            String gift = String.join(" ", Arrays.copyOfRange(args, 0, end));
            handleGift(gift, count);
            sender.sendMessage(ChatColor.GRAY + "Gift tes: " + gift + " x" + count);
            return true;
        }

        if (name.equals("buildreset")) {
            countdown = -1;
            resetBuild();
            sender.sendMessage(ChatColor.GREEN + "Bangunan direset.");
            return true;
        }
        return false;
    }

    public void handleGift(String giftName, int count) {
        String name = giftName.toLowerCase(Locale.ROOT).trim();

        cancelTimer();

        if (name.equals(getConfig().getString("reset-gift", "donat"))) {
            resetBuild();
            Bukkit.broadcastMessage(ChatColor.LIGHT_PURPLE + "Donat! Bangunan direset.");
            return;
        }

        int perGift = getConfig().getInt("gifts." + name, 0);
        if (perGift <= 0 || count <= 0) return;

        pendingTnt += perGift * count;
        Player streamer = Bukkit.getPlayerExact(getConfig().getString("streamer", ""));
        if (streamer != null) {
            streamer.sendMessage(ChatColor.YELLOW + "+" + (perGift * count) + " TNT");
        }
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent e) {
        if (e.isCancelled()) return;
        Block b = e.getBlockPlaced();
        if (b.getType() != Material.WHITE_WOOL || !inBuild(b)) return;

        int f = floorOf(b.getY());
        if (f < 0 || f >= FLOORS) return;

        b.setType(FLOOR_BLOCKS[f], false);
        floorCount[f]++;
        checkComplete();
    }

    @EventHandler
    public void onBreak(BlockBreakEvent e) {
        if (e.isCancelled()) return;
        if (inBuild(e.getBlock())) removeFloorCount(e.getBlock());
    }

    private void checkComplete() {
        if (countdown >= 0) return;
        int target = getConfig().getInt("floor-target", 10);
        for (int c : floorCount) {
            if (c < target) return;
        }
        countdown = getConfig().getInt("timer-seconds", 5);
        Bukkit.broadcastMessage(ChatColor.AQUA + "Gedung selesai! Diam di pojok kiri, timer dimulai.");
    }

    private void cancelTimer() {
        if (countdown < 0) return;
        countdown = -1;
        Bukkit.broadcastMessage(ChatColor.RED + "Timer dibatalkan!");
    }

    private void winRound() {
        countdown = -1;
        wins++;
        coins += getConfig().getInt("coin-per-win", 10);
        saveData();
        Bukkit.broadcastMessage(ChatColor.GREEN + "Menang! Win bertambah dan koin didapat.");
        if (getConfig().getBoolean("reset-after-win", true)) {
            resetBuild();
        }
    }

    private void resetBuild() {
        forEachBuildBlock(b -> {
            if (isFloorMaterial(b.getType())) b.setType(Material.AIR, false);
        });
        Arrays.fill(floorCount, 0);
    }

    private void scanFloors() {
        Arrays.fill(floorCount, 0);
        forEachBuildBlock(b -> {
            int f = floorOf(b.getY());
            if (f >= 0 && f < FLOORS && b.getType() == FLOOR_BLOCKS[f]) floorCount[f]++;
        });
    }

    private void removeFloorCount(Block b) {
        if (!inBuild(b)) return;
        int f = floorOf(b.getY());
        if (f >= 0 && f < FLOORS && b.getType() == FLOOR_BLOCKS[f] && floorCount[f] > 0) {
            floorCount[f]--;
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        if (!p.getName().equalsIgnoreCase(getConfig().getString("streamer", ""))) return;
        if (pendingTnt <= 0) return;

        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null) return;
        if (from.getBlockX() == to.getBlockX()
                && from.getBlockY() == to.getBlockY()
                && from.getBlockZ() == to.getBlockZ()) return;

        pendingTnt--;
        TNTPrimed tnt = p.getWorld().spawn(to, TNTPrimed.class);
        tnt.setFuseTicks(40);
        tnt.setYield((float) getConfig().getDouble("tnt-power", 2.0));
        tnt.setMetadata("buildgame", new FixedMetadataValue(this, true));
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) {
        if (!e.getEntity().hasMetadata("buildgame")) return;
        if (getConfig().getBoolean("protect-blocks", true)) {
            e.blockList().clear();
            return;
        }
        for (Block b : e.blockList()) {
            removeFloorCount(b);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        sessionStart.put(p.getUniqueId(), System.currentTimeMillis());
        setupScoreboard(p);
        p.getInventory().addItem(new ItemStack(Material.WHITE_WOOL, 64));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        data.set("playtime." + id, totalSeconds(id));
        sessionStart.remove(id);
        saveData();
    }

    private void setupScoreboard(Player p) {
        Scoreboard sb = Bukkit.getScoreboardManager().getNewScoreboard();
        Objective obj = sb.registerNewObjective("buildgame", "dummy",
                ChatColor.GOLD + "" + ChatColor.BOLD + "BUILD GAME");
        obj.setDisplaySlot(DisplaySlot.SIDEBAR);
        for (int i = 0; i < 4; i++) {
            String entry = ChatColor.values()[i].toString();
            Team team = sb.registerNewTeam("line" + i);
            team.addEntry(entry);
            obj.getScore(entry).setScore(4 - i);
        }
        p.setScoreboard(sb);
        updateBoard(p);
    }

    private void updateBoard(Player p) {
        Scoreboard sb = p.getScoreboard();
        if (sb.getObjective("buildgame") == null) return;

        String[] lines = {
                "Win: " + wins + "/" + getConfig().getInt("win-target", 10),
                "Waktu: " + formatTime(totalSeconds(p.getUniqueId())),
                "Koin: " + coins,
                "TNT: " + pendingTnt
        };
        for (int i = 0; i < lines.length; i++) {
            Team t = sb.getTeam("line" + i);
            if (t != null) t.setPrefix(lines[i]);
        }
    }

    private long totalSeconds(UUID id) {
        long s = data.getLong("playtime." + id, 0L);
        Long start = sessionStart.get(id);
        if (start != null) s += (System.currentTimeMillis() - start) / 1000L;
        return s;
    }

    private String formatTime(long s) {
        return (s / 3600) + "j " + ((s % 3600) / 60) + "m " + (s % 60) + "d";
    }

    private void tickSecond() {
        if (countdown >= 0) {
            if (countdown == 0) {
                winRound();
            } else {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    p.sendTitle(ChatColor.YELLOW + "Diam!", String.valueOf(countdown), 0, 25, 0);
                }
                countdown--;
            }
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            updateBoard(p);
        }
    }

    private boolean isBuildSet() {
        return getConfig().contains("build.x");
    }

    private World buildWorld() {
        return Bukkit.getWorld(getConfig().getString("build.world", "world"));
    }

    private boolean inBuild(Block b) {
        World w = buildWorld();
        if (!isBuildSet() || w == null || !b.getWorld().equals(w)) return false;

        int ox = getConfig().getInt("build.x");
        int oy = getConfig().getInt("build.y");
        int oz = getConfig().getInt("build.z");
        int width = getConfig().getInt("build.width", 10);
        int depth = getConfig().getInt("build.depth", 10);
        int height = getConfig().getInt("build.height", 30);

        return b.getX() >= ox && b.getX() < ox + width
                && b.getY() >= oy && b.getY() < oy + height
                && b.getZ() >= oz && b.getZ() < oz + depth;
    }

    private void forEachBuildBlock(Consumer<Block> action) {
        World w = buildWorld();
        if (!isBuildSet() || w == null) return;

        int ox = getConfig().getInt("build.x");
        int oy = getConfig().getInt("build.y");
        int oz = getConfig().getInt("build.z");
        int width = getConfig().getInt("build.width", 10);
        int depth = getConfig().getInt("build.depth", 10);
        int height = getConfig().getInt("build.height", 30);

        for (int x = ox; x < ox + width; x++) {
            for (int y = oy; y < oy + height; y++) {
                for (int z = oz; z < oz + depth; z++) {
                    action.accept(w.getBlockAt(x, y, z));
                }
            }
        }
    }

    private int floorOf(int y) {
        int floorHeight = Math.max(1, getConfig().getInt("build.floor-height", 10));
        return (y - getConfig().getInt("build.y")) / floorHeight;
    }

    private boolean isFloorMaterial(Material m) {
        return Arrays.asList(FLOOR_BLOCKS).contains(m);
    }

    private void saveData() {
        data.set("wins", wins);
        data.set("coins", coins);
        try {
            data.save(dataFile);
        } catch (IOException ex) {
            getLogger().warning("Gagal menyimpan data: " + ex.getMessage());
        }
    }
}
