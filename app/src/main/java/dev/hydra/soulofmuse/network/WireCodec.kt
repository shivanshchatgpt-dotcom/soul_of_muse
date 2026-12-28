package dev.hydra.soulofmuse.network

import dev.hydra.soulofmuse.crypto.AgentHello
import dev.hydra.soulofmuse.crypto.E2eeProtocol
import dev.hydra.soulofmuse.crypto.PhoneConfirm
import dev.hydra.soulofmuse.crypto.PhoneHello

/**
 * Minimal pure-Kotlin codec for handshake JSON envelopes (no `org.json`
 * dependency so JVM unit tests exercise the exact wire format).
 */
object WireCodec {

    fun encodeFlatJson(fields: Map<String, String>): String = buildString {
        append('{')
        fields.entries.forEachIndexed { idx, (k, v) ->
            if (idx > 0) append(',')
            append('"').append(escape(k)).append("\":\"").append(escape(v)).append('"')
        }
        append('}')
    }

    fun decodeFlatJson(json: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var i = 0
        val n = json.length
        fun skipWs() {
            while (i < n && json[i].isWhitespace()) i++
        }
        fun readString(): String {
            skipWs()
            require(i < n && json[i] == '"') { "Expected string quote at $i" }
            i++
            val sb = StringBuilder()
            while (i < n) {
                val ch = json[i++]
                when {
                    ch == '\\' && i < n -> {
                        when (val esc = json[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(i + 4 <= n) { "Truncated unicode escape" }
                                val code = json.substring(i, i + 4).toInt(16)
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    ch == '"' -> return sb.toString()
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        skipWs()
        require(i < n && json[i] == '{') { "Expected JSON object" }
        i++
        skipWs()
        if (i < n && json[i] == '}') return result
        while (i < n) {
            val key = readString()
            skipWs()
            require(i < n && json[i] == ':') { "Expected ':' at $i" }
            i++
            val value = readString()
            result[key] = value
            skipWs()
            if (i < n && json[i] == ',') {
                i++
                continue
            }
            if (i < n && json[i] == '}') break
            throw IllegalArgumentException("Expected ',' or '}' at $i")
        }
        return result
    }

    fun encodePhoneHello(hello: PhoneHello): String = encodeFlatJson(
        linkedMapOf(
            "t" to "PHONE_HELLO",
            "v" to hello.version.toString(),
            "m" to hello.mailboxId,
            "e" to hello.pairingEpoch.toString(),
            "id" to E2eeProtocol.b64(hello.phoneIdentityPub),
            "ep" to E2eeProtocol.b64(hello.phoneEphemeralPub),
            "n" to E2eeProtocol.b64(hello.phoneNonce),
        ),
    )

    fun decodePhoneHello(json: String): PhoneHello {
        val m = decodeFlatJson(json)
        require(m["t"] == "PHONE_HELLO") { "Not PHONE_HELLO" }
        return PhoneHello(
            version = m.getValue("v").toInt(),
            mailboxId = m.getValue("m"),
            pairingEpoch = m.getValue("e").toLong(),
            phoneIdentityPub = E2eeProtocol.unb64(m.getValue("id")),
            phoneEphemeralPub = E2eeProtocol.unb64(m.getValue("ep")),
            phoneNonce = E2eeProtocol.unb64(m.getValue("n")),
        )
    }

    fun encodeAgentHello(hello: AgentHello): String = encodeFlatJson(
        linkedMapOf(
            "t" to "AGENT_HELLO",
            "v" to hello.version.toString(),
            "m" to hello.mailboxId,
            "label" to hello.agentLabel,
            "id" to E2eeProtocol.b64(hello.agentIdentityPub),
            "ep" to E2eeProtocol.b64(hello.agentEphemeralPub),
            "n" to E2eeProtocol.b64(hello.agentNonce),
            "sig" to E2eeProtocol.b64(hello.agentSignature),
            "mac" to E2eeProtocol.b64(hello.pairingMac),
        ),
    )

    fun decodeAgentHello(json: String): AgentHello {
        val m = decodeFlatJson(json)
        require(m["t"] == "AGENT_HELLO") { "Not AGENT_HELLO" }
        return AgentHello(
            version = m.getValue("v").toInt(),
            mailboxId = m.getValue("m"),
            agentLabel = m.getValue("label").take(64),
            agentIdentityPub = E2eeProtocol.unb64(m.getValue("id")),
            agentEphemeralPub = E2eeProtocol.unb64(m.getValue("ep")),
            agentNonce = E2eeProtocol.unb64(m.getValue("n")),
            agentSignature = E2eeProtocol.unb64(m.getValue("sig")),
            pairingMac = E2eeProtocol.unb64(m.getValue("mac")),
        )
    }

    fun encodePhoneConfirm(confirm: PhoneConfirm): String = encodeFlatJson(
        linkedMapOf(
            "t" to "PHONE_CONFIRM",
            "sig" to E2eeProtocol.b64(confirm.phoneSignature),
            "mac" to E2eeProtocol.b64(confirm.phoneMac),
        ),
    )

    fun decodePhoneConfirm(json: String): PhoneConfirm {
        val m = decodeFlatJson(json)
        require(m["t"] == "PHONE_CONFIRM") { "Not PHONE_CONFIRM" }
        return PhoneConfirm(
            phoneSignature = E2eeProtocol.unb64(m.getValue("sig")),
            phoneMac = E2eeProtocol.unb64(m.getValue("mac")),
        )
    }

    fun escape(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }
}
