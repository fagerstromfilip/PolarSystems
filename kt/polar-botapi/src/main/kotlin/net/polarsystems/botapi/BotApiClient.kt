package net.polarsystems.botapi

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.file.Path

/** The bot did not answer properly: timeout, refused connection, a refusal or a malformed answer. */
class BotUnavailable(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Calls the bot's internal API over its Unix socket: one signed request per connection. */
class BotApiClient(private val socket: Path, private val key: ByteArray, private val timeoutMs: Long = 3000) {
    suspend fun level(guild: Long, user: Long): LevelAnswer =
        decode(LevelAnswer.serializer(), call("GET", "/v1/level", mapOf("guild" to "$guild", "user" to "$user")))

    suspend fun guilds(user: Long): List<GuildSummary> =
        decode(ListSerializer(GuildSummary.serializer()), call("GET", "/v1/guilds", mapOf("user" to "$user")))

    suspend fun settings(guild: Long, actor: Long): List<SettingDto> =
        decode(ListSerializer(SettingDto.serializer()), call("GET", "/v1/settings", mapOf("guild" to "$guild", "user" to "$actor")))

    suspend fun directory(guild: Long, actor: Long): DirectoryAnswer =
        decode(DirectoryAnswer.serializer(), call("GET", "/v1/directory", mapOf("guild" to "$guild", "user" to "$actor")))

    suspend fun applySettings(guild: Long, actor: Long, changes: List<Change>): ApplyAnswer {
        val body = BotProtocol.json.encodeToJsonElement(ApplyRequest.serializer(), ApplyRequest(actor, changes))
        return decode(ApplyAnswer.serializer(), call("POST", "/v1/settings", mapOf("guild" to "$guild"), body))
    }

    suspend fun myData(user: Long): JsonObject =
        (call("GET", "/v1/my-data", mapOf("user" to "$user")) as? JsonObject) ?: throw BotUnavailable("bad answer")

    private fun <T> decode(s: kotlinx.serialization.KSerializer<T>, e: JsonElement): T = try {
        BotProtocol.json.decodeFromJsonElement(s, e)
    } catch (ex: IllegalArgumentException) {
        throw BotUnavailable("bad answer", ex)
    }

    private suspend fun call(method: String, path: String, query: Map<String, String>, body: JsonElement? = null): JsonElement =
        try {
            withTimeout(timeoutMs) { runInterruptible(Dispatchers.IO) { exchange(method, path, query, body) } }
        } catch (e: TimeoutCancellationException) {
            throw BotUnavailable("timeout", e)
        } catch (e: BotUnavailable) {
            throw e
        } catch (e: java.io.IOException) {
            throw BotUnavailable("unreachable: ${e.javaClass.simpleName}", e)
        } catch (e: IllegalArgumentException) { // malformed JSON, including SerializationException
            throw BotUnavailable("bad answer", e)
        }

    private fun exchange(method: String, path: String, query: Map<String, String>, body: JsonElement?): JsonElement {
        val nonce = BotProtocol.nonce()
        val request = BotProtocol.request(key, method, path, query, body, nonce = nonce)
        SocketChannel.open(StandardProtocolFamily.UNIX).use { ch ->
            ch.connect(UnixDomainSocketAddress.of(socket))
            val out = Channels.newOutputStream(ch)
            BotProtocol.writeFrame(out, request.toString().toByteArray(Charsets.UTF_8))
            val answer = BotProtocol.parseBounded(
                BotProtocol.readFrame(Channels.newInputStream(ch), BotProtocol.MAX_ANSWER).toString(Charsets.UTF_8),
            ).jsonObject
            if (!BotProtocol.verifyResponse(key, nonce, answer)) throw BotUnavailable("bad answer mac")
            val status = answer["status"]?.jsonPrimitive?.int ?: throw BotUnavailable("bad answer")
            if (status != 200) throw BotUnavailable("status $status")
            return answer["body"] ?: JsonNull
        }
    }
}
