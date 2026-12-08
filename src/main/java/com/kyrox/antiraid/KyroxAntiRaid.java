package com.kyrox.antiraid;

import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class KyroxAntiRaid extends JavaPlugin implements Listener {

    private static final String TITLE = ChatColor.DARK_RED + "" + ChatColor.BOLD + "KYROX SMP "
            + ChatColor.RED + "Anti-Raid " + ChatColor.YELLOW + "\u26A0";
    private static final long BC_COOLDOWN_MS = 10000L;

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
    private final Map<String, Long> cbSeen = new HashMap<String, Long>();

    // ---- settings (loaded from config.yml) ----
    private boolean freezeMode, lavaAlerts, cmdMonitor, blockCbExec;
    private int toggleLimit;
    private long windowMs;
    private Set<String> locked = new HashSet<String>();
    private Set<String> consoleOnly = new HashSet<String>();
    private Set<String> protectCmds = new HashSet<String>();
    private Set<String> watched = new HashSet<String>();

    // ================= lifecycle =================
    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadSettings();
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, new Runnable() {
            @Override
            public void run() {
                clocks.clear();
                cbSeen.clear();
            }
        }, 600L, 600L);
        Bukkit.getScheduler().runTaskTimer(this, new Runnable() {
            @Override
            public void run() {
                scanInventories();
            }
        }, 40L, 20L);
        getLogger().info("Kyrox Anti-Raid enabled.");
    }

    private void loadSettings() {
        reloadConfig();
        FileConfiguration c = getConfig();
        freezeMode = c.getBoolean("freeze-mode", false);
        lavaAlerts = c.getBoolean("lava-alerts", true);
        cmdMonitor = c.getBoolean("command-monitor", true);
        blockCbExec = c.getBoolean("block-command-block-execution", false);
        toggleLimit = c.getInt("toggle-limit", 50);
        windowMs = c.getInt("window-seconds", 5) * 1000L;
        locked = lowerSet(c.getStringList("locked-commands"));
        consoleOnly = lowerSet(c.getStringList("console-only-commands"));
        protectCmds = lowerSet(c.getStringList("protect-commands"));
        watched = lowerSet(c.getStringList("watched-commands"));
    }

    private void save(String path, Object value) {
        getConfig().set(path, value);
        saveConfig();
    }

    // ================= console commands =================
    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (s instanceof Player) {
            Player p = (Player) s;
            if (!p.hasPermission("kyrox.antiraid")) {
                p.sendMessage(ChatColor.RED + "No permission.");
                return true;
            }
            openMenu(p);
            return true;
        }
        if (!(s instanceof ConsoleCommandSender) && !(s instanceof RemoteConsoleCommandSender)) {
            return true; // command blocks etc. can't use this
        }
        if (a.length >= 1 && a[0].equalsIgnoreCase("reload")) {
            loadSettings();
            s.sendMessage("Kyrox Anti-Raid config reloaded.");
            return true;
        }
        if (a.length >= 2 && (a[0].equalsIgnoreCase("owner") || a[0].equalsIgnoreCase("unbannable"))) {
            String path = a[0].equalsIgnoreCase("owner") ? "owners" : "unbannable";
            List<String> list = new ArrayList<String>(getConfig().getStringList(path));
            if (a[1].equalsIgnoreCase("list")) {
                s.sendMessage(path + ": " + list);
                return true;
            }
            if (a.length >= 3) {
                String name = a[2];
                if (a[1].equalsIgnoreCase("add")) {
                    list.add(name);
                    save(path, list);
                    s.sendMessage("Added " + name + " to " + path + ".");
                    return true;
                }
                if (a[1].equalsIgnoreCase("remove")) {
                    List<String> out = new ArrayList<String>();
                    for (String x : list) {
                        if (!x.equalsIgnoreCase(name)) out.add(x);
                    }
                    save(path, out);
                    s.sendMessage("Removed " + name + " from " + path + ".");
                    return true;
                }
            }
        }
        s.sendMessage("Console usage: antiraid owner|unbannable add|remove|list [name]  |  antiraid reload");
        return true;
    }

    // ================= helpers =================
    private Set<String> lowerSet(List<String> in) {
        Set<String> out = new HashSet<String>();
        for (String x : in) {
            out.add(x.toLowerCase().replaceFirst("^/+", "").trim());
        }
        return out;
    }

    private boolean matches(List<String> list, Player p) {
        for (String x : list) {
            if (x.equalsIgnoreCase(p.getName()) || x.equalsIgnoreCase(p.getUniqueId().toString())) {
                return true;
            }
        }
        return false;
    }

    private boolean isOwner(Player p) {
        return matches(getConfig().getStringList("owners"), p);
    }

    private boolean isProtected(Player p) {
        return isOwner(p) || matches(getConfig().getStringList("unbannable"), p);
    }

    private boolean isProtectedToken(String t) {
        List<String> all = new ArrayList<String>(getConfig().getStringList("owners"));
        all.addAll(getConfig().getStringList("unbannable"));
        for (String x : all) {
            if (x.equalsIgnoreCase(t)) return true;
        }
        for (Player op : Bukkit.getOnlinePlayers()) {
            if (isProtected(op) && op.getAddress() != null && op.getAddress().getAddress() != null
                    && op.getAddress().getAddress().getHostAddress().equals(t)) {
                return true;
            }
        }
        return false;
    }

    private boolean isCb(Material m) {
        return m != null && m.name().contains("COMMAND_BLOCK");
    }

    /** "minecraft:Stop" -> "stop" */
    private String base(String s) {
        s = s.toLowerCase();
        int i = s.lastIndexOf(':');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    /** Splits a command, and also pulls out anything after "run" in /execute chains. */
    private List<String[]> expand(String msg) {
        List<String[]> out = new ArrayList<String[]>();
        String[] t = msg.trim().replaceFirst("^/+", "").trim().split("\\s+");
        out.add(t);
        if (base(t[0]).equals("execute")) {
            for (int i = 0; i < t.length - 1; i++) {
                if (t[i].equalsIgnoreCase("run")) {
                    out.add(Arrays.copyOfRange(t, i + 1, t.length));
                }
            }
        }
        return out;
    }

    private String chunkKey(Location l) {
        return l.getWorld().getName() + ":" + (l.getBlockX() >> 4) + ":" + (l.getBlockZ() >> 4);
    }

    private String blockKey(Location l) {
        return l.getWorld().getName() + ":" + l.getBlockX() + ":" + l.getBlockY() + ":" + l.getBlockZ();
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

    private void deny(Cancellable e, Player p, String reason, String cmd) {
        e.setCancelled(true);
        p.sendMessage(ChatColor.RED + reason);
        alert(p.getName() + " was blocked: " + cmd);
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

    private ItemStack glow(ItemStack it) {
        ItemMeta m = it.getItemMeta();
        if (m != null) {
            m.addEnchant(Enchantment.LURE, 1, true);
            m.addItemFlags(ItemFlag.HIDE_ENCHANTS);
            it.setItemMeta(m);
        }
        return it;
    }

    private String green(String s) {
        return ChatColor.GREEN + "" + ChatColor.BOLD + s;
    }

    // ================= GUI =================
    private void openMenu(Player p) {
        MenuHolder holder = new MenuHolder();
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inv = inv;

        ItemStack dark = item(Material.BLACK_STAINED_GLASS_PANE, " ");
        ItemStack red = item(Material.RED_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < 54; i++) {
            int row = i / 9;
            int col = i % 9;
            boolean edge = row == 0 || row == 5 || col == 0 || col == 8;
            inv.setItem(i, edge ? red : dark);
        }

        // Lag machine detector panel
        List<String> lore = new ArrayList<String>();
        if (machines.isEmpty()) {
            lore.add(ChatColor.GRAY + "No lag machines detected.");
        }
        for (int i = 0; i < machines.size(); i++) {
            Machine m = machines.get(i);
            Location l = m.loc;
            lore.add(ChatColor.GREEN + "#" + (i + 1) + " " + m.type
                    + ChatColor.YELLOW + " <" + l.getBlockX() + ", " + l.getBlockY() + ", " + l.getBlockZ() + "> "
                    + ChatColor.GREEN + l.getWorld().getName() + ChatColor.GRAY + " (" + ago(m.time) + ")");
        }
        lore.add("");
        lore.add(ChatColor.GREEN + "Frozen chunks: " + ChatColor.YELLOW + frozen.size());
        inv.setItem(4, glow(item(Material.CLOCK,
                ChatColor.YELLOW + "" + ChatColor.BOLD + "\u26A0 Lag Machines " + ChatColor.GRAY + "(detector ON)",
                lore.toArray(new String[0]))));

        // Row 1 buttons
        inv.setItem(20, item(Material.ENDER_PEARL, green("Teleport"),
                ChatColor.GRAY + "Go to the newest lag machine"));
        inv.setItem(22, item(Material.PACKED_ICE, green("Unfreeze All"),
                ChatColor.GRAY + "Release every frozen chunk"));
        inv.setItem(24, item(Material.BARRIER, green("Clear History"),
                ChatColor.GRAY + "Wipe detected machines"));

        // Row 2 buttons
        inv.setItem(29, item(Material.COMPASS, green("Refresh"), ChatColor.GRAY + "Redraw this menu"));
        ItemStack lava = item(Material.LAVA_BUCKET, green("Lava Alerts"),
                ChatColor.GRAY + "Status: " + state(lavaAlerts), ChatColor.GRAY + "Click to toggle");
        inv.setItem(31, lavaAlerts ? glow(lava) : lava);
        ItemStack cm = item(Material.COMMAND_BLOCK, green("Command Monitor"),
                ChatColor.GRAY + "Status: " + state(cmdMonitor), ChatColor.GRAY + "Click to toggle");
        inv.setItem(33, cmdMonitor ? glow(cm) : cm);

        // Row 3: mode + info
        String modeText = freezeMode
                ? ChatColor.AQUA + "FREEZE CHUNK"
                : ChatColor.GREEN + "ALERT ONLY (farms safe)";
        inv.setItem(38, glow(item(freezeMode ? Material.PACKED_ICE : Material.REPEATER, green("Detection Mode"),
                ChatColor.GRAY + "Current: " + modeText,
                ChatColor.GRAY + "Alert only: staff teleport, nothing freezes",
                ChatColor.GRAY + "Freeze: the whole chunk's redstone stops",
                ChatColor.YELLOW + "Click to switch")));
        inv.setItem(40, item(Material.COMMAND_BLOCK, ChatColor.RED + "" + ChatColor.BOLD + "Anti Command Block",
                ChatColor.GRAY + "Status: " + state(true),
                ChatColor.GRAY + "Nobody can get or place them,",
                ChatColor.GRAY + "even with OP."));
        inv.setItem(42, item(Material.SHIELD, ChatColor.GOLD + "" + ChatColor.BOLD + "Protected Players",
                ChatColor.GRAY + "Owners: " + ChatColor.YELLOW + getConfig().getStringList("owners").size(),
                ChatColor.GRAY + "Unbannable: " + ChatColor.YELLOW + getConfig().getStringList("unbannable").size(),
                ChatColor.GRAY + "Edit in console or config.yml"));

        // Status line
        inv.setItem(49, item(Material.PAPER, green("Status"),
                ChatColor.GRAY + "Anti-Lava: " + state(lavaAlerts),
                ChatColor.GRAY + "Anti-BC Spam: " + state(true),
                ChatColor.GRAY + "/lp Locked: " + ChatColor.GREEN + "CONSOLE ONLY",
                ChatColor.GRAY + "/stop /restart /give /tpall: " + ChatColor.GREEN + "OWNERS ONLY"));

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
        if (slot == 20) {
            if (machines.isEmpty()) {
                p.sendMessage(ChatColor.RED + "No lag machines to teleport to.");
                return;
            }
            Location target = machines.get(0).loc.clone().add(0.5, 1, 0.5);
            p.closeInventory();
            p.teleport(target);
            return;
        } else if (slot == 22) {
            frozen.clear();
        } else if (slot == 24) {
            machines.clear();
            frozen.clear();
        } else if (slot == 29) {
            // refresh only
        } else if (slot == 31) {
            lavaAlerts = !lavaAlerts;
            save("lava-alerts", lavaAlerts);
        } else if (slot == 33) {
            cmdMonitor = !cmdMonitor;
            save("command-monitor", cmdMonitor);
        } else if (slot == 38) {
            freezeMode = !freezeMode;
            if (!freezeMode) frozen.clear();
            save("freeze-mode", freezeMode);
        } else {
            return;
        }
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 1f);
        openMenu(p);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof MenuHolder) e.setCancelled(true);
    }

    // ================= lag machine detector =================
    @EventHandler
    public void onRedstone(BlockRedstoneEvent e) {
        Location l = e.getBlock().getLocation();
        if (!frozen.isEmpty() && frozen.contains(chunkKey(l))) {
            e.setNewCurrent(e.getOldCurrent());
            return;
        }
        long now = System.currentTimeMillis();
        long[] d = clocks.get(l);
        if (d == null) {
            d = new long[]{0, now};
            clocks.put(l, d);
        }
        if (now - d[1] > windowMs) {
            d[0] = 0;
            d[1] = now;
        }
        d[0]++;
        if (d[0] <= toggleLimit) return;

        clocks.remove(l);
        Machine old = null;
        for (int i = 0; i < machines.size(); i++) {
            Machine m = machines.get(i);
            if (m.loc.getWorld().equals(l.getWorld()) && m.loc.getBlockX() == l.getBlockX()
                    && m.loc.getBlockY() == l.getBlockY() && m.loc.getBlockZ() == l.getBlockZ()) {
                old = m;
                machines.remove(i);
                break;
            }
        }
        machines.add(0, new Machine("REDSTONE CLOCK", l, now));
        while (machines.size() > 10) {
            machines.remove(machines.size() - 1);
        }
        if (freezeMode) frozen.add(chunkKey(l));

        if (old == null || now - old.time > 60000L) {
            alert("Lag machine at " + l.getBlockX() + ", " + l.getBlockY() + ", " + l.getBlockZ()
                    + " in " + l.getWorld().getName() + ". "
                    + (freezeMode ? "Chunk frozen." : "Not frozen. Use /antiraid > Teleport."));
        }
    }

    // ================= anti-lava =================
    @EventHandler
    public void onLava(PlayerBucketEmptyEvent e) {
        if (!lavaAlerts || e.getBucket() != Material.LAVA_BUCKET) return;
        Player p = e.getPlayer();
        if (p.hasPermission("kyrox.bypass")) return;
        e.setCancelled(true);
        alert(p.getName() + " tried to place lava at " + e.getBlock().getX() + ", "
                + e.getBlock().getY() + ", " + e.getBlock().getZ());
    }

    // ================= anti command block =================
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlace(BlockPlaceEvent e) {
        if (isCb(e.getBlockPlaced().getType()) || isCb(e.getItemInHand().getType())) {
            e.setCancelled(true);
            e.getPlayer().getInventory().setItemInMainHand(null);
            alert(e.getPlayer().getName() + " tried to place a command block.");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCreative(InventoryCreativeEvent e) {
        if (e.getCursor() != null && isCb(e.getCursor().getType())) {
            e.setCancelled(true);
            alert(e.getWhoClicked().getName() + " tried to take a command block from creative.");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player && isCb(e.getItem().getItemStack().getType())) {
            e.setCancelled(true);
            e.getItem().remove();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK && b != null && isCb(b.getType())
                && !isOwner(e.getPlayer())) {
            e.setCancelled(true);
        }
    }

    private void scanInventories() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            PlayerInventory inv = p.getInventory();
            ItemStack[] c = inv.getContents();
            boolean found = false;
            for (int i = 0; i < c.length; i++) {
                if (c[i] != null && isCb(c[i].getType())) {
                    inv.setItem(i, null);
                    found = true;
                }
            }
            ItemStack cur = p.getItemOnCursor();
            if (cur != null && isCb(cur.getType())) {
                p.setItemOnCursor(null);
                found = true;
            }
            if (found) alert("Removed a command block item from " + p.getName());
        }
    }

    // ================= player commands =================
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCommandUse(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        String msg = e.getMessage();

        // Command blocks can't be given/placed/filled by any command, even for OPs.
        if (msg.toLowerCase().contains("command_block")) {
            deny(e, p, "Command blocks are disabled.", msg);
            return;
        }

        boolean owner = isOwner(p);
        List<String[]> cmds = expand(msg);

        for (String[] t : cmds) {
            String b = base(t[0]);

            if (consoleOnly.contains(b)) {
                deny(e, p, "/" + b + " is locked to console only.", msg);
                return;
            }
            if (locked.contains(b) && !owner) {
                deny(e, p, "You are not allowed to use /" + b + ".", msg);
                return;
            }
            if (protectCmds.contains(b)) {
                for (int i = 1; i < t.length; i++) {
                    if (isProtectedToken(t[i]) || (!owner && t[i].startsWith("@"))) {
                        deny(e, p, "That player is protected.", msg);
                        return;
                    }
                }
            }
        }

        String first = base(cmds.get(0)[0]);
        if (first.equals("bc") || first.equals("broadcast") || first.equals("say")) {
            long now = System.currentTimeMillis();
            Long last = lastBroadcast.get(p.getUniqueId());
            if (last != null && now - last < BC_COOLDOWN_MS && !p.hasPermission("kyrox.bypass")) {
                e.setCancelled(true);
                p.sendMessage(ChatColor.RED + "Slow down. Broadcast cooldown is 10 seconds.");
                return;
            }
            lastBroadcast.put(p.getUniqueId(), now);
        }

        if (cmdMonitor && !owner) {
            for (String[] t : cmds) {
                if (watched.contains(base(t[0]))) {
                    alert(p.getName() + " ran: " + msg);
                    break;
                }
            }
        }
    }

    // Hide locked commands from tab-complete for non-owners
    @EventHandler
    public void onCommandSend(PlayerCommandSendEvent e) {
        if (isOwner(e.getPlayer())) return;
        Collection<String> cmds = e.getCommands();
        for (String x : locked) {
            cmds.remove(x);
            cmds.remove("minecraft:" + x);
            cmds.remove("bukkit:" + x);
        }
    }

    // ================= command blocks / minecarts =================
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onServerCommand(ServerCommandEvent e) {
        CommandSender s = e.getSender();
        if (s instanceof ConsoleCommandSender || s instanceof RemoteConsoleCommandSender) return;

        String cmd = e.getCommand();
        boolean bad = cmd.toLowerCase().contains("command_block");
        List<String[]> cmds = expand(cmd);
        for (String[] t : cmds) {
            String b = base(t[0]);
            if (locked.contains(b) || consoleOnly.contains(b) || b.equals("antiraid")) {
                bad = true;
            }
        }
        if (bad) {
            e.setCancelled(true);
            alert("Blocked a command from a command block/minecart: " + cmd);
            return;
        }

        if (s instanceof BlockCommandSender) {
            if (blockCbExec) {
                e.setCancelled(true);
                return;
            }
            if (!cmdMonitor) return;
            for (String[] t : cmds) {
                if (watched.contains(base(t[0]))) {
                    Location l = ((BlockCommandSender) s).getBlock().getLocation();
                    String key = blockKey(l);
                    long now = System.currentTimeMillis();
                    Long last = cbSeen.get(key);
                    if (last == null || now - last > 10000L) {
                        cbSeen.put(key, now);
                        alert("Command block at " + l.getBlockX() + ", " + l.getBlockY() + ", "
                                + l.getBlockZ() + " (" + l.getWorld().getName() + ") ran: " + cmd);
                    }
                    break;
                }
            }
        }
    }

    // ================= ban protection (extra layer) =================
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLogin(PlayerLoginEvent e) {
        if (e.getResult() != PlayerLoginEvent.Result.KICK_BANNED) return;
        Player p = e.getPlayer();
        if (!isProtected(p)) return;
        Bukkit.getBanList(BanList.Type.NAME).pardon(p.getName());
        if (e.getAddress() != null) {
            Bukkit.getBanList(BanList.Type.IP).pardon(e.getAddress().getHostAddress());
        }
        e.allow();
        alert("Someone banned protected player " + p.getName() + ". The ban was removed.");
    }
}
