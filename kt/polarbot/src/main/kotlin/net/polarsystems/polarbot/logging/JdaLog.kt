package net.polarsystems.polarbot.logging

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder

/** [LogGateway] over JDA. [jda] is read per call: JDA exists only once connected. */
class JdaLogGateway(private val jda: () -> JDA) : LogGateway {
    override suspend fun post(channel: Long, text: String?, embeds: List<MessageEmbed>) {
        val target = jda().getChannelById(MessageChannel::class.java, channel)
            ?: throw IllegalStateException("log channel $channel is not visible to the bot")
        val b = MessageCreateBuilder()
        text?.let { b.setContent(it) }
        // The embeds were fitted to the UTF-16 limits by sendableMessages; mentions never ping (defence in depth).
        b.setEmbeds(embeds)
        b.setAllowedMentions(emptyList())
        target.sendMessage(b.build()).submit().await()
    }

    override fun threadParent(channel: Long): Long? {
        val thread = jda().getChannelById(ThreadChannel::class.java, channel) ?: return null
        return try {
            thread.parentChannel.idLong
        } catch (e: IllegalStateException) {
            null
        }
    }
}
