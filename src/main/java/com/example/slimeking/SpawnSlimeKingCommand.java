package com.example.slimeking;

import java.util.Collections;
import java.util.List;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

public final class SpawnSlimeKingCommand implements CommandExecutor, TabCompleter {
   private static final String PERMISSION = "slimeking.spawn";
   private final Plugin plugin;

   public SpawnSlimeKingCommand(Plugin plugin) {
      this.plugin = plugin;
   }

   public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
      if (!sender.hasPermission(PERMISSION)) {
         sender.sendMessage(ChatColor.RED + "你没有权限执行这个指令。");
         return true;
      }
      if (!(sender instanceof Player player)) {
         sender.sendMessage(ChatColor.RED + "只有玩家可以执行这个指令。");
         return true;
      }
      if (!player.isOnline() || !player.isValid() || player.isDead()) {
         player.sendMessage(ChatColor.RED + "无法获取有效的玩家位置。");
         return true;
      }
      Location spawnLocation = player.getLocation();
      if (spawnLocation == null || spawnLocation.getWorld() == null) {
         player.sendMessage(ChatColor.RED + "无法获取生成位置。");
         return true;
      }
      if (SlimeBossAI.spawnSlimeKing(spawnLocation, this.plugin) == null) {
         player.sendMessage(ChatColor.RED + "史莱姆王生成失败。请查看服务器控制台。");
         return true;
      }
      player.sendMessage(ChatColor.GREEN + "史莱姆王已在你脚下生成。");
      return true;
   }

   public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
      return Collections.emptyList();
   }
}