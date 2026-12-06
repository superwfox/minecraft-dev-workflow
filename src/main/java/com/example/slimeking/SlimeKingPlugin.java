package com.example.slimeking;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class SlimeKingPlugin extends JavaPlugin {
   public void onEnable() {
      PluginCommand command = this.getCommand("spawnslimeking");
      if (command == null) {
         this.getLogger().severe("plugin.yml 中缺少 /spawnslimeking 指令声明，插件将停用。");
         this.getServer().getPluginManager().disablePlugin(this);
      } else {
         command.setExecutor(new SpawnSlimeKingCommand(this));
      }
   }

   public void onDisable() {
      SlimeBossAI.shutdownAll(this);
   }
}
