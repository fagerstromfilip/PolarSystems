package net.polarsystems.polarbot.scanner

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.Component
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.buttons.ButtonStyle as JdaStyle
import net.dv8tion.jda.api.utils.data.DataObject
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditBuilder
import net.polarsystems.polarbot.permissions.effectivePermissions
import org.slf4j.LoggerFactory

/*
 * The JDA side of cards and buttons: converts between JDA's entities and the plain card model of Card.kt/Components.kt.
 * Needs live JDA objects, so it is not unit-tested; everything it feeds is.
 */

private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.scanner.JdaCards")

private fun styleOf(s: ButtonStyle): JdaStyle = when (s) {
    ButtonStyle.PRIMARY -> JdaStyle.PRIMARY
    ButtonStyle.SECONDARY -> JdaStyle.SECONDARY
    ButtonStyle.SUCCESS -> JdaStyle.SUCCESS
    ButtonStyle.DANGER -> JdaStyle.DANGER
}

private fun styleOf(s: JdaStyle): ButtonStyle = when (s) {
    JdaStyle.SUCCESS -> ButtonStyle.SUCCESS
    JdaStyle.DANGER -> ButtonStyle.DANGER
    JdaStyle.SECONDARY -> ButtonStyle.SECONDARY
    else -> ButtonStyle.PRIMARY
}

internal fun toJdaRows(rows: List<ComponentRow>): List<ActionRow> =
    rows.filter { it.buttons.isNotEmpty() }.map { r ->
        ActionRow.of(r.buttons.map { b -> Button.of(styleOf(b.style), b.customId!!, b.label).withDisabled(b.disabled) })
    }

internal fun toJdaEmbed(e: CardEmbed): MessageEmbed {
    val b = EmbedBuilder()
    if (e.url != null) b.setTitle(e.title, e.url) else e.title?.let { b.setTitle(it) }
    e.color?.let { b.setColor(it) }
    for (f in e.fields) b.addField(f.name, f.value, f.inline)
    return b.build()
}

/** A card as a JDA message: no mention parses at all, except the mod role of [Card.mentionRoles]. */
internal fun toCreateData(card: Card): MessageCreateData {
    val b = MessageCreateBuilder()
    card.content?.let { b.setContent(it) }
    b.setEmbeds(toJdaEmbed(card.embed))
    b.setComponents(toJdaRows(card.rows))
    b.setAllowedMentions(emptyList())
    b.mentionRoles(card.mentionRoles.map { uns(it) })
    return b.build()
}

private fun fromJdaEmbed(e: MessageEmbed) = CardEmbed(
    title = e.title,
    url = e.url,
    color = e.colorRaw.takeIf { it != net.dv8tion.jda.api.entities.Role.DEFAULT_COLOR_RAW },
    fields = e.fields.map { EmbedFieldData(it.name.orEmpty(), it.value.orEmpty(), it.isInline) },
)

private fun fromJdaRows(m: Message): List<ComponentRow> =
    m.components.filter { it.type == Component.Type.ACTION_ROW }.map { top ->
        ComponentRow(
            top.asActionRow().components.filter { it.type == Component.Type.BUTTON }.map { it.asButton() }.filter { it.url == null && it.customId != null }
                .map { ComponentButton(it.customId, it.label, styleOf(it.style), it.isDisabled) },
        )
    }

/** The buttons of a message's raw JSON (`components`: action rows of buttons). */
internal fun rawComponentRows(message: DataObject): List<ComponentRow> {
    val rows = message.optArray("components").orElse(null) ?: return emptyList()
    return (0 until rows.length()).mapNotNull { i ->
        val row = rows.getObject(i)
        if (row.getInt("type", 0) != 1) return@mapNotNull null
        val items = row.optArray("components").orElse(null) ?: return@mapNotNull ComponentRow(emptyList())
        ComponentRow(
            (0 until items.length()).map { items.getObject(it) }.filter { it.getInt("type", 0) == 2 }.map {
                ComponentButton(it.getString("custom_id", null), it.getString("label", ""), ButtonStyle.PRIMARY, it.getBoolean("disabled", false))
            },
        )
    }
}

/** A `scan:` button press as [ButtonPress]. */
class JdaButtonPress(private val event: ButtonInteractionEvent) : ButtonPress {
    override val customId: String get() = event.componentId
    override val guildId: Long? get() = if (event.isFromGuild) event.guild?.idLong else null
    override val guildLocale: String? get() = if (event.isFromGuild) event.guildLocale.locale else null

    // JDA drops role ids it has not cached; the handler reads the raw ones over HTTP (see CardButtons).
    override val presser: Presser? = event.member?.let {
        Presser(it.idLong, it.user.name, it.roles.map { r -> r.idLong }, effectivePermissions(it))
    }

    override val message: PressMessage = event.message.let { m ->
        PressMessage(
            id = m.idLong,
            channelId = m.channelIdLong,
            authorId = m.author.idLong,
            guildId = if (m.isFromGuild) m.guildIdLong else null,
            content = m.contentRaw,
            embed = m.embeds.firstOrNull()?.let(::fromJdaEmbed),
            rows = fromJdaRows(m),
            timestampSecs = m.timeCreated.toEpochSecond(),
        )
    }

    override suspend fun acknowledge(): Boolean = try {
        event.deferEdit().submit().await()
        true
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn("failed to acknowledge card button interaction={} error={}", event.interaction.id, e.toString())
        false
    }

    override suspend fun update(content: String?, embed: CardEmbed?, rows: List<ComponentRow>) {
        try {
            val b = MessageEditBuilder().setAllowedMentions(emptyList()).setComponents(toJdaRows(rows))
            content?.let { b.setContent(it) }
            embed?.let { b.setEmbeds(toJdaEmbed(it)) }
            event.hook.editOriginal(b.build()).submit().await()
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("failed to update the card interaction={} error={}", event.interaction.id, e.toString())
        }
    }

    override suspend fun followup(text: String, rows: List<ComponentRow>) {
        try {
            val b = MessageCreateBuilder().setContent(text).setAllowedMentions(emptyList()).setComponents(toJdaRows(rows))
            event.hook.sendMessage(b.build()).setEphemeral(true).submit().await()
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("failed to send follow-up interaction={} error={}", event.interaction.id, e.toString())
        }
    }
}
