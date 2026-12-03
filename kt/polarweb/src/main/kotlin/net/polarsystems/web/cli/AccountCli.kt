package net.polarsystems.web.cli

import net.polarsystems.web.Deps
import net.polarsystems.web.account.awaitMails
import net.polarsystems.web.account.normaliseEmail
import net.polarsystems.web.account.sendMail
import net.polarsystems.web.audit.AuditAction
import net.polarsystems.web.audit.AuditResult
import net.polarsystems.web.auth.CodePurpose
import net.polarsystems.web.db.AccountRow
import net.polarsystems.web.db.GAME_ID
import net.polarsystems.web.db.GrantResult
import net.polarsystems.web.db.Roles
import net.polarsystems.web.mail.MailKind
import java.io.PrintStream

const val ACCOUNT_USAGE = "usage: polarweb account make-owner|demote-owner|recover <email> | " +
    "role grant|revoke <email> game_admin [--game ID]"

private const val CLI_WHERE = "cli"

/**
 * `polarweb account ...` and `polarweb role ...`, run by the owner as the service user against the same database and
 * secrets. Prints no secret and no address except what the operator typed; every change is audited. Returns the exit
 * code: 0 done, 1 refused or not found, 2 usage.
 */
suspend fun runAccountCli(deps: Deps, args: List<String>, out: PrintStream, err: PrintStream): Int {
    fun fail(message: String, code: Int = 1): Int { err.println("polarweb: $message"); return code }
    fun usage() = fail(ACCOUNT_USAGE, 2)
    fun audit(id: ByteArray, action: AuditAction, result: AuditResult, target: String) =
        deps.audit.record(id, action, target, result, CLI_WHERE, CLI_WHERE)

    val command = args.take(2)
    if (command !in listOf(listOf("account", "make-owner"), listOf("account", "demote-owner"), listOf("account", "recover"), listOf("role", "grant"), listOf("role", "revoke"))) return usage()
    val email = args.getOrNull(2) ?: return usage()
    val norm = normaliseEmail(email) ?: return fail("not a valid email address")
    val account: AccountRow = deps.accounts.findByEmail(norm)?.takeIf { it.deletedAt == null } ?: return fail("no such account")

    when (command) {
        listOf("account", "make-owner") -> {
            if (args.size != 3) return usage()
            deps.accounts.setOwner(account.id)
            audit(account.id, AuditAction.ROLE_GRANT, AuditResult.OK, "owner")
        }
        listOf("account", "demote-owner") -> {
            if (args.size != 3) return usage()
            if (!deps.accounts.clearOwner(account.id)) return fail("that account is not an owner")
            audit(account.id, AuditAction.ROLE_REVOKE, AuditResult.OK, "owner")
        }
        listOf("account", "recover") -> {
            if (args.size != 3) return usage()
            if (account.verifiedAt == null) return fail("that account's address is not verified")
            // Factors and password go in one transaction, then every sign-in; the person gets a reset link at the verified address.
            deps.accounts.clearCredentials(account.id)
            deps.sessions.endAllExcept(account.id, null)
            val issued = deps.emailCodes.issue(account.id, CodePurpose.RESET)
            deps.sendMail(MailKind.RESET, account.emailDisplay, mapOf("code" to issued.code8, "token" to issued.linkToken))
            audit(account.id, AuditAction.ACCOUNT_RECOVER, AuditResult.OK, "recover")
            awaitMails() // the process ends right after: wait for the mail
        }
        listOf("role", "grant"), listOf("role", "revoke") -> {
            if (args.getOrNull(3) != "game_admin") return usage()
            val game = when (args.size) {
                4 -> null
                5 -> args[4].takeIf { it.startsWith("--game=") }?.removePrefix("--game=") ?: return usage()
                6 -> if (args[4] == "--game") args[5] else return usage()
                else -> return usage()
            }
            if (game != null && !GAME_ID.matches(game)) return fail("not a valid game id (lowercase letters, digits, - and _, up to 32)")
            val target = if (game == null) "game_admin" else "game_admin:$game"
            val roles = Roles(deps.db)
            if (command[1] == "grant") {
                when (roles.grantGameAdmin(account.id, game, deps.clock())) {
                    GrantResult.NEEDS_FACTOR -> {
                        audit(account.id, AuditAction.ROLE_GRANT, AuditResult.DENIED, target)
                        return fail("needs a passkey or authenticator app")
                    }
                    GrantResult.ALREADY -> return fail("already granted")
                    GrantResult.GRANTED -> Unit
                }
                audit(account.id, AuditAction.ROLE_GRANT, AuditResult.OK, target)
            } else {
                if (!roles.revokeGameAdmin(account.id, game)) return fail("not granted")
                audit(account.id, AuditAction.ROLE_REVOKE, AuditResult.OK, target)
            }
        }
        else -> return usage()
    }
    out.println("done")
    return 0
}
