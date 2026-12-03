package net.polarsystems.polarbot.tickets

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.Route
import net.dv8tion.jda.api.utils.data.DataObject
import net.dv8tion.jda.internal.requests.RestActionImpl
import java.util.function.BiFunction
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.moderation.mapDiscord
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.tickets.Jda")

private const val BUTTON_LABEL_MAX = 80
private const val UNKNOWN_CHANNEL = 10003
private val GET_CHANNEL = Route.get("channels/{channel_id}")
private val PUT_THREAD_MEMBER = Route.put("channels/{channel_id}/thread-members/{user_id}")
private const val MEMBER_LOOKUP_TIMEOUT_MS = 10_000L

/** The JDA implementation: every call is mapped to a [ModException] like the moderation gateways do. */
class JdaTicketGateway(private val jda: JDA) : TicketGateway {
    override val botUserId: Long get() = jda.selfUser.idLong

    override suspend fun botPermissions(guild: Long, channel: Long): Long? {
        val c = jda.getTextChannelById(channel) ?: return null
        if (c.guild.idLong != guild) return null
        return Permission.getRaw(c.guild.selfMember.getPermissions(c))
    }

    override suspend fun postPanel(channel: Long, text: String, buttonLabel: String, customId: String): Long = mapDiscord {
        val c = jda.getTextChannelById(channel) ?: throw ModException("err-ticket-channel-no-access")
        val message = MessageCreateBuilder()
            .setContent(text)
            .setComponents(ActionRow.of(Button.primary(customId, fitUtf16(buttonLabel, BUTTON_LABEL_MAX))))
            .setAllowedMentions(emptyList())
            .build()
        c.sendMessage(message).submit().await().idLong
    }

    override suspend fun createTicketThread(guild: Long, channel: Long, name: String, opener: Long, text: String, pingRoles: List<Long>): Long = mapDiscord {
        val c = jda.getTextChannelById(channel) ?: throw ModException("err-ticket-channel-no-access")
        if (c.guild.idLong != guild) throw ModException("err-ticket-channel-no-access")
        val thread = c.createThreadChannel(name, true)
            .setInvitable(false) // only moderators (Manage Threads) add people
            .setAutoArchiveDuration(ThreadChannel.AutoArchiveDuration.TIME_1_WEEK)
            .submit().await()
        try {
            thread.addThreadMemberById(opener).submit().await()
            thread.sendMessage(text).setAllowedMentions(emptyList()).mentionRoles(*pingRoles.toLongArray()).submit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            try {
                thread.delete().submit().await()
            } catch (e2: CancellationException) {
                throw e2
            } catch (e2: Exception) {
                log.warn("could not delete a half-made ticket thread thread={} error={}", thread.idLong, e2.toString())
            }
            throw e
        }
        thread.idLong
    }

    private fun thread(guild: Long, thread: Long): ThreadChannel? =
        jda.getThreadChannelById(thread)?.takeIf { it.guild.idLong == guild }

    override suspend fun deleteThread(guild: Long, thread: Long) = mapDiscord {
        thread(guild, thread)?.delete()?.submit()?.await()
        Unit
    }

    override suspend fun threadGone(guild: Long, thread: Long): Boolean {
        if (thread(guild, thread) != null) return false
        return try {
            mapDiscord {
                RestActionImpl<DataObject>(jda, GET_CHANNEL.compile(thread.toString()), BiFunction { response, _ -> response.getObject() }).submit().await()
            }
            false
        } catch (e: ModException) {
            // Unknown Channel (10003), which JDA's error mapping reports as a plain Discord failure carrying the code.
            (e.cause as? ErrorResponseException)?.errorCode == UNKNOWN_CHANNEL
        }
    }

    override suspend fun roleMembers(guild: Long, roles: List<Long>): List<RoleMember> {
        val g = jda.getGuildById(guild) ?: return emptyList()
        val found = g.roles.filter { it.idLong in roles }
        if (found.isEmpty()) return emptyList()
        // Not the member cache (policy NONE): a gateway member chunk request, bounded in time.
        val members = withTimeout(MEMBER_LOOKUP_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val task = g.findMembersWithRoles(found)
                task.onSuccess { cont.resume(it) }
                task.onError { cont.resumeWithException(it) }
                cont.invokeOnCancellation { task.cancel() }
            }
        }
        return members.map { RoleMember(it.idLong, it.user.isBot) }
    }

    override suspend fun addThreadMember(guild: Long, thread: Long, user: Long): Unit = mapDiscord {
        RestActionImpl<Void?>(jda, PUT_THREAD_MEMBER.compile(thread.toString(), user.toString()), BiFunction { _, _ -> null }).submit().await()
        Unit
    }

    override suspend fun addMember(guild: Long, thread: Long, user: Long) = mapDiscord {
        val t = thread(guild, thread) ?: throw ModException("err-ticket-thread-unavailable")
        t.addThreadMemberById(user).submit().await()
        Unit
    }

    override suspend fun closeThread(guild: Long, thread: Long, text: String) = mapDiscord {
        val t = thread(guild, thread) ?: throw ModException("err-ticket-thread-unavailable")
        t.sendMessage(text).setAllowedMentions(emptyList()).submit().await()
        t.manager.setLocked(true).setArchived(true).submit().await()
        Unit
    }

    override suspend fun postModlog(channel: Long, embed: MessageEmbed) {
        val c = jda.getChannelById(MessageChannel::class.java, channel)
            ?: throw IllegalStateException("log channel $channel is not visible to the bot")
        c.sendMessageEmbeds(embed).setAllowedMentions(emptyList()).submit().await()
    }
}
