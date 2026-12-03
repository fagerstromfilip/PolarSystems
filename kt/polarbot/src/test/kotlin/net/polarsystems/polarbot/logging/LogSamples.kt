package net.polarsystems.polarbot.logging

import net.polarsystems.polarbot.db.ModActionKind
import net.polarsystems.polarbot.logging.LogEvent.*

/** Number of `LogEvent` variants (Rust `VARIANTS`). */
const val VARIANTS = 31

/** Position of the variant in the declaration order (the exhaustive `when` makes a new variant a compile error). */
fun variantIndex(e: LogEvent): Int = when (e) {
    is ScannerAction -> 0
    is BotModeration -> 1
    is MessageFlagged -> 2
    is BanAdd -> 3
    is BanRemove -> 4
    is NativeTimeout -> 5
    is NativeKick -> 6
    is AutoModExecution -> 7
    is MemberJoin -> 8
    is MemberLeave -> 9
    is InviteCreate -> 10
    is InviteDelete -> 11
    is InviteUse -> 12
    is MessageDelete -> 13
    is MessageBulkDelete -> 14
    is MessageEdit -> 15
    is GuildObjectChange -> 16
    is NicknameChange -> 17
    is AvatarChange -> 18
    is MemberRoles -> 19
    is UsernameChange -> 20
    is Voice -> 21
    is Reaction -> 22
    is ThreadChange -> 23
    is PinsUpdate -> 24
    is ScanScore -> 25
    is MessageCreate -> 26
    is Presence -> 27
    is Typing -> 28
    is Interaction -> 29
    is Gateway -> 30
    // Log everything (0.5.0): not in the 0.4.0 goldens, tested in LogEverythingTest.
    is FullMessage -> 31
    is EverythingGateway -> 32
    is Own -> 33
}

/**
 * One event of every variant; every text field is [text] (so callers can test hostile or huge input), every list has
 * [listLen] items (Rust `samples`).
 */
fun samples(text: String, listLen: Int): List<LogEvent> {
    val ch = 100L
    val msg = 200L
    val user = 300L
    val modr = 400L
    fun list() = List(listLen) { text }
    return listOf(
        ScannerAction(ch, user, ScannerPunishment.HACKED, 99, list(), text),
        BotModeration(modr, user, ModActionKind.TIMEOUT.asStr(), text, 3600),
        MessageFlagged(ch, msg, user, 72, list()),
        BanAdd(user, modr, text),
        BanRemove(user, null),
        NativeTimeout(user, modr, 1_900_000_000, text),
        NativeKick(user, modr, text),
        AutoModExecution(user, ch, 9, text, text),
        MemberJoin(user, 1_600_000_000),
        MemberLeave(user),
        InviteCreate(text, ch, user, 5, 0),
        InviteDelete(text, ch),
        InviteUse(text, user),
        MessageDelete(ch, msg, user, text),
        MessageBulkDelete(ch, 42),
        MessageEdit(ch, msg, user, text, text),
        GuildObjectChange(GuildObject.ROLE, ChangeKind.UPDATE, 55, text, text),
        NicknameChange(user, text, text),
        AvatarChange(user),
        MemberRoles(user, (1..listLen).map { it.toLong() }, (1..listLen).map { it.toLong() }),
        UsernameChange(user, text, text),
        Voice(user, VoiceChange.MOVE, 101, ch),
        Reaction(ch, msg, user, text, 77, true),
        ThreadChange(102, ch, ChangeKind.CREATE, text),
        PinsUpdate(ch),
        ScanScore(ch, msg, user, 3, list()),
        MessageCreate(ch, msg, user, text, list()),
        Presence(user, text, text),
        Typing(ch, user),
        Interaction(user, ch, text),
        Gateway(text),
    )
}
