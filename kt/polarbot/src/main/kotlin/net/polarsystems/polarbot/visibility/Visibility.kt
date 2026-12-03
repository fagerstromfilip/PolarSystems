package net.polarsystems.polarbot.visibility

import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.polarsystems.polarbot.commands.Commands
import net.polarsystems.polarbot.permissions.Level

/**
 * Commands that stay visible to everyone: `/about`, `/privacy` and `/help` (also in DMs), and `/ticket`, which any member may use to close
 * their own ticket (its `panel` and `add` subcommands are refused by the level check in the bot).
 */
val ALWAYS_VISIBLE: List<String> = listOf("about", "privacy", "help", "ticket", "verify", "unverify")

/** [ALWAYS_VISIBLE] and the open commands: everyone sees them. */
fun alwaysVisible(name: String): Boolean = name in ALWAYS_VISIBLE || Commands.isOpen(name)

/**
 * Applied to `Commands.all()` before registration: `default_member_permissions = 0` for every command that is
 * not [alwaysVisible] (hidden from everyone but Administrators until per-role overrides exist, phase 4).
 * Returns the same command objects, modified.
 */
fun prepareCommands(commands: List<CommandData>): List<CommandData> = commands.map { cmd ->
    if (!alwaysVisible(cmd.name)) cmd.setDefaultPermissions(DefaultMemberPermissions.DISABLED) else cmd
}

/**
 * The level a command needs for a role to see it, `null` for always-visible and unknown commands.
 * Must match the in-bot checks (the moderation commands' Mod requirement, `/setup` `/config` `/perms` Admin,
 * `/scanner` and its menu command and `/raid` Mod for the lowest subcommand, `/welcome` and `/rolemenu` Admin).
 */
fun requiredLevel(command: String): Level? = when (command) {
    "ban", "unban", "kick", "timeout", "untimeout", "warn", "warnings", "modlog", "lookup", "purge", "slowmode", "lock", "unlock", "note" -> Level.MOD
    "scanner", "Analyze with PolarBot", "raid", "server" -> Level.MOD
    "setup", "config", "perms", "welcome", "rolemenu", "link" -> Level.ADMIN
    else -> null
}
