package com.kyrox.antiraid;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class KyroxAntiRaid extends JavaPlugin implements Listener {

    // ---- settings ----
    private static final int WINDOW_MS = 5000;     // detection window
    private static final int TOGGLE_LIMIT = 50;    // toggles per window at ONE block
    private static final long BC_COOLDOWN_MS = 10000;
    private static final Set<String> WATCHED = new HashSet<String>(Arrays.asList(
            "op", "deop", "gamemode", "give", "execute", "fill", "setblock"));
    private static final String TITLE = ChatColor.GREEN + "KYROX SMP "
            + ChatColor.GRAY + "Anti-Raid System " + ChatColor.YELLOW + "\u26A0";

    // ---- data ----
    private static class Machine {
        final String type;
        final Location loc;
        final long time;
        Machine(String type, Location loc, long time) {
            this.type = type;
            this.loc = loc;
            this.time = time;
        }
    }

    private static class MenuHolder implements InventoryHolder {
        private Inventory inv;
        @Override
        public Inventory getInventory() { return inv; }
    }

    private final List<Machine> machines = new ArrayList<Machine>();
    private final Set<String> frozen = new HashSet<String>();
    private final Map<Location, long[]> clocks = new HashMap<Location, long[]>();
    private final Map<UUID, Long> lastBroadcast = new HashMap<UUID, Long>();
    private boolean lavaAlerts = true;
    private boolean cmdMonitor = true;

    // ---- lifecycle ----
    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, new Runnable() {
            @Override
            public void run() { clocks.clear(); }
        }, 600L, 600L);
        getLogger().info("Kyrox Anti-Raid enabled.");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("This command is in-game only.");
            return true;
        }
        Player p = (Player) sender;
        if (!p.hasPermission("kyrox.antiraid")) {
            p.sendMessage(ChatColor.RED + "No permission.");
            return true;
        }
        openMenu(p);
        return true;
    }

    // ---- helpers ----
    private String chunkKey(Location l) {
        return l.getWorld().getName() + ":" + (l.getBlockX() >> 4) + ":" + (l.getBlockZ() >> 4);
    }

    private String ago(long t) {
        long s = (System.currentTimeMillis() - t) / 1000;
        if (s < 60) return s + "s ago";
        if (s < 3600) return (s / 60) + "m ago";
        return (s / 3600) + "h ago";
    }

    private String state(boolean on) {
        return on ? ChatColor.GREEN + "ACTIVE" : ChatColor.RED + "OFF";
    }

    private void alert(String msg) {
        String m = ChatColor.DARK_RED + "[AntiRaid] " + ChatColor.YELLOW + msg;
        Bukkit.getConsoleSender().sendMessage(m);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasPermission("kyrox.antiraid")) p.sendMessage(m);
        }
    }

    private ItemStack item(Material mat, String name, String... lore) {
        ItemStack it = new ItemStack(mat);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            meta.setLore(Arrays.asList(lore));
            it.setItemMeta(meta);
        }
        return it;
    }

    // ---- menu ----
    private void openMenu(Player p) {
        MenuHolder holder = new MenuHolder();
        Inventory inv = Bukkit.createInventory(holder, 36, TITLE);
        holder.inv = inv;

        ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < 36; i++) inv.setItem(i, filler);

        // Lag machine detector panel
        List<String> lore = new ArrayList<String>();
        if (machines.isEmpty()) {
            lore.add(ChatColor.GRAY + "No lag machines detected.");
        }
        for (int i = 0; i < machines.size(); i++) {
            Machine m = machines.get(i);
            Location l = m.loc;
            lore.add(ChatColor.GREEN + "#" + (i + 1) + " " + m.type
                    + ChatColor.YELLOW + " <" + l.getBlockX() + ", " + l.getBlockY()
                    + ", " + l.getBlockZ() + "> "
                    + ChatColor.GREEN + l.getWorld().getName()
                    + ChatColor.GRAY + " (" + ago(m.time) + ")");
        }
        lore.add(ChatColor.GREEN + "Frozen chunks: " + ChatColor.YELLOW + frozen.size());
        inv.setItem(4, item(Material.CLOCK,
                ChatColor.YELLOW + "\u26A0 Lag Machines " + ChatColor.GRAY + "(detector ON)",
                lore.toArray(new String[0])));

        // Row 1
        inv.setItem(10, item(Material.ENDER_PEARL, ChatColor.GREEN + "Teleport",
                ChatColor.GRAY + "Go to the newest lag machine"));
        inv.setItem(13, item(Material.PACKED_ICE, ChatColor.GREEN + "Unfreeze All",
                ChatColor.GRAY + "Release every frozen chunk"));
        inv.setItem(16, item(Material.BARRIER, ChatColor.GREEN + "Clear History",
                ChatColor.GRAY + "Wipe detected machines"));
        // Row 2
        inv.setItem(19, item(Material.COMPASS, ChatColor.GREEN + "Refresh"));
        inv.setItem(22, item(Material.LAVA_BUCKET, ChatColor.GREEN + "Lava Alerts",
                ChatColor.GRAY + "Status: " + state(lavaAlerts),
                ChatColor.GRAY + "Click to toggle"));
        inv.setItem(25, item(Material.COMMAND_BLOCK, ChatColor.GREEN + "Command Monitor",
                ChatColor.GRAY + "Status: " + state(cmdMonitor),
                ChatColor.GRAY + "Click to toggle"));

        // Status line
        inv.setItem(31, item(Material.PAPER, ChatColor.GREEN + "Status",
                ChatColor.GRAY + "Anti-Lava: " + state(lavaAlerts),
                ChatColor.GRAY + "Anti-BC Spam: " + state(true),
                ChatColor.GRAY + "/lp Locked: " + ChatColor.GREEN + "CONSOLE ONLY"));

        p.openInventory(inv);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof MenuHolder)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player)) return;
        Player p = (Player) e.getWhoClicked();
        if (!p.hasPermission("kyrox.antiraid")) return;
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getInventory()) return;

        int slot = e.getSlot();
        if (slot == 10) {
            if (machines.isEmpty()) {
                p.sendMessage(ChatColor.RED + "No lag machines to teleport to.");
                return;
            }
            Location l = machines.get(0).loc.clone().add(0.5, 1, 0.5);
            p.closeInventory();
            p.teleport(l);
            return;
        } else if (slot == 13) {
            frozen.clear();
        } else if (slot == 16) {
            machines.clear();
            frozen.clear();
        } else if (slot == 22) {
            lavaAlerts = !lavaAlerts;
        } else if (slot == 25) {
            cmdMonitor = !cmdMonitor;
        } else if (slot != 19) {
            return; // filler or info item
        }
        openMenu(p); // Refresh + redraw after any button
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof MenuHolder) e.setCancelled(true);
    }

    // ---- lag machine detector ----
    @EventHandler
    public void onRedstone(BlockRedstoneEvent e) {
        Location l = e.getBlock().getLocation();
        if (frozen.contains(chunkKey(l))) {
            e.setNewCurrent(e.getOldCurrent()); // freeze
            return;
        }
        long now = System.currentTimeMillis();
        long[] d = clocks.get(l);
        if (d == null) {
            d = new long[]{0, now};
            clocks.put(l, d);
        }
        if (now - d[1] > WINDOW_MS) {
            d[0] = 0;
            d[1] = now;
        }
        d[0]++;
        if (d[0] > TOGGLE_LIMIT) {
            clocks.remove(l);
            machines.add(0, new Machine("REDSTONE CLOCK", l, now));
            while (machines.size() > 10) machines.remove(machines.size() - 1);
            frozen.add(chunkKey(l));
            alert("Redstone clock at " + l.getBlockX() + ", " + l.getBlockY() + ", "
                    + l.getBlockZ() + " in " + l.getWorld().getName() + ". Chunk frozen.");
        }
    }

    // ---- anti-lava ----
    @EventHandler
    public void onLava(PlayerBucketEmptyEvent e) {
        if (!lavaAlerts || e.getBucket() != Material.LAVA_BUCKET) return;
        Player p = e.getPlayer();
        if (p.hasPermission("kyrox.bypass")) return;
        e.setCancelled(true);
        alert(p.getName() + " tried to place lava at " + e.getBlock().getX() + ", "
                + e.getBlock().getY() + ", " + e.getBlock().getZ());
    }

    // ---- commands: /lp lock, broadcast spam, monitor ----
    @EventHandler
    public void onCommandUse(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        String raw = e.getMessage().substring(1).split(" ")[0].toLowerCase();
        int colon = raw.indexOf(':');
        if (colon >= 0) raw = raw.substring(colon + 1); // blocks luckperms:lp tricks

        if (raw.equals("lp") || raw.equals("luckperms")) {
            e.setCancelled(true);
            p.sendMessage(ChatColor.RED + "/lp is locked to console only.");
            alert(p.getName() + " tried: " + e.getMessage());
            return;
        }

        if (raw.equals("bc") || raw.equals("broadcast") || raw.equals("say")) {
            long now = System.currentTimeMillis();
            Long last = lastBroadcast.get(p.getUniqueId());
            if (last != null && now - last < BC_COOLDOWN_MS && !p.hasPermission("kyrox.bypass")) {
                e.setCancelled(true);
                p.sendMessage(ChatColor.RED + "Slow down. Broadcast cooldown is 10 seconds.");
                return;
            }
            lastBroadcast.put(p.getUniqueId(), now);
        }

        if (cmdMonitor && WATCHED.contains(raw) && !p.isOp()) {
            alert(p.getName() + " ran: " + e.getMessage());
        }
    }
}
