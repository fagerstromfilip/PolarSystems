package net.polarsystems.polarbot.permissions

import net.dv8tion.jda.api.Permission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PermissionsTest {
    private val mapped10Mod11Admin = listOf(10L to Level.MOD, 11L to Level.ADMIN)

    @Test
    fun administratorIsOwner() {
        assertEquals(Level.OWNER, effectiveLevel(setOf(Permission.ADMINISTRATOR), emptyList(), emptyList()))
        assertEquals(
            Level.OWNER,
            effectiveLevel(setOf(Permission.ADMINISTRATOR, Permission.KICK_MEMBERS), listOf(10L), listOf(10L to Level.MOD)),
        )
    }

    @Test
    fun highestMappedRoleWins() {
        assertEquals(Level.ADMIN, effectiveLevel(emptySet(), listOf(10L, 11L), mapped10Mod11Admin))
        assertEquals(Level.ADMIN, effectiveLevel(emptySet(), listOf(11L, 10L), mapped10Mod11Admin))
    }

    @Test
    fun unmappedIsUser() {
        assertEquals(Level.USER, effectiveLevel(setOf(Permission.BAN_MEMBERS), listOf(10L), emptyList()))
        assertEquals(Level.USER, effectiveLevel(emptySet(), emptyList(), emptyList()))
    }

    @Test
    fun mappedRolesMemberLacksAreIgnored() {
        val mapped = listOf(10L to Level.MOD, 99L to Level.ADMIN, 10L to Level.MOD)
        assertEquals(Level.MOD, effectiveLevel(emptySet(), listOf(10L, 12L), mapped))
        assertEquals(Level.USER, effectiveLevel(emptySet(), listOf(12L), mapped))
    }

    private fun member(user: Long, pos: Long) = HierarchyMember(user, pos)
    private val owner = 1L
    private val bot = 2L

    @Test
    fun cannotTargetSelf() {
        val a = member(5, 10)
        assertEquals(HierarchyError.SELF_TARGET, checkHierarchy(a, a, member(bot, 20), owner))
        // The self check comes before the owner check.
        val o = member(owner, 1)
        assertEquals(HierarchyError.SELF_TARGET, checkHierarchy(o, o, member(bot, 20), owner))
    }

    @Test
    fun cannotTargetOwner() {
        assertEquals(HierarchyError.TARGET_IS_OWNER, checkHierarchy(member(5, 10), member(owner, 0), member(bot, 20), owner))
    }

    @Test
    fun cannotTargetBot() {
        assertEquals(HierarchyError.TARGET_IS_BOT, checkHierarchy(member(5, 30), member(bot, 20), member(bot, 20), owner))
    }

    @Test
    fun equalRankIsRefused() {
        assertEquals(HierarchyError.TARGET_OUTRANKS_ACTOR, checkHierarchy(member(5, 5), member(6, 5), member(bot, 20), owner))
        assertEquals(HierarchyError.TARGET_OUTRANKS_ACTOR, checkHierarchy(member(5, 5), member(6, 7), member(bot, 20), owner))
    }

    @Test
    fun ownerActorSkipsRankCheckButNotBotCheck() {
        val o = member(owner, 1)
        assertNull(checkHierarchy(o, member(6, 3), member(bot, 10), owner))
        assertEquals(HierarchyError.TARGET_OUTRANKS_BOT, checkHierarchy(o, member(6, 10), member(bot, 10), owner))
    }

    @Test
    fun lowerTargetOk() {
        assertNull(checkHierarchy(member(5, 8), member(6, 3), member(bot, 10), owner))
        // The actor outranks the target but the bot does not.
        assertEquals(HierarchyError.TARGET_OUTRANKS_BOT, checkHierarchy(member(5, 15), member(6, 12), member(bot, 10), owner))
    }

    @Test
    fun topRolePositionFailsClosedOnUnknownRoles() {
        val positions = mapOf(10L to 3L, 11L to 7L, 12L to 5L)
        assertEquals(0L, topRolePosition(emptyList(), positions))
        assertNull(topRolePosition(listOf(99L), positions))
        assertNull(topRolePosition(listOf(10L, 99L, 12L), positions))
        assertEquals(5L, topRolePosition(listOf(10L, 12L), positions))
        assertEquals(7L, topRolePosition(listOf(10L, 11L), positions))
    }

    @Test
    fun levelRankRequiresActorAboveTarget() {
        assertNull(checkLevelRank(Level.ADMIN, Level.MOD, false))
        assertNull(checkLevelRank(Level.MOD, Level.USER, false))
        assertEquals(HierarchyError.TARGET_OUTRANKS_ACTOR, checkLevelRank(Level.MOD, Level.MOD, false))
        assertEquals(HierarchyError.TARGET_OUTRANKS_ACTOR, checkLevelRank(Level.MOD, Level.ADMIN, false))
        // Two administrators (both Owner level): only the guild owner may act.
        assertEquals(HierarchyError.TARGET_OUTRANKS_ACTOR, checkLevelRank(Level.OWNER, Level.OWNER, false))
        assertNull(checkLevelRank(Level.OWNER, Level.OWNER, true))
        assertNull(checkLevelRank(Level.MOD, Level.OWNER, true))
    }
}
