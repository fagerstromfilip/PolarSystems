package net.polarsystems.polarbot.community

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.community.Press")

/**
 * One button press on a message of the bot (role menu buttons and the ticket panel), as the handlers need it. The JDA
 * implementation is [JdaPress]; tests use a fake. A press is acknowledged first (Discord's 3 s), the work follows, and the answer
 * is an ephemeral follow-up that never pings.
 */
interface SimplePress {
    val customId: String

    /** `null` outside a guild. */
    val guildId: Long?

    /** The channel the button's message is in (for a ticket panel: the channel the ticket thread is made in). */
    val channelId: Long

    /** The message the button is on, and who wrote it. */
    val messageId: Long
    val messageAuthorId: Long

    /** The member who pressed; `null` outside a guild. */
    val userId: Long?
    val userName: String

    /** Acknowledges without changing the message, within Discord's 3 s; `false` when Discord refused. */
    suspend fun acknowledge(): Boolean

    /** An ephemeral follow-up to the member; never pings. */
    suspend fun followup(text: String)
}

/** A button press from JDA. */
class JdaPress(private val event: ButtonInteractionEvent) : SimplePress {
    override val customId: String get() = event.componentId
    override val guildId: Long? get() = if (event.isFromGuild) event.guild?.idLong else null
    override val channelId: Long get() = event.channelIdLong
    override val messageId: Long get() = event.messageIdLong
    override val messageAuthorId: Long get() = event.message.author.idLong
    override val userId: Long? get() = event.member?.idLong
    override val userName: String get() = event.user.name

    override suspend fun acknowledge(): Boolean = try {
        event.deferEdit().submit().await()
        true
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("failed to acknowledge button interaction={} error={}", event.interaction.id, e.toString())
        false
    }

    override suspend fun followup(text: String) {
        try {
            event.hook.sendMessage(text).setEphemeral(true).setAllowedMentions(emptyList()).submit().await()
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("failed to answer a button press interaction={} error={}", event.interaction.id, e.toString())
        }
    }
}
