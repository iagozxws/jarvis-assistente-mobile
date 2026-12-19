package com.jarvis.assistant.ai

enum class ChatRole { USER, ASSISTANT }

data class ChatTurn(val role: ChatRole, val text: String)

/**
 * Template oficial do Llama 3.2 Instruct. Com histórico vazio, o resultado é EXATAMENTE:
 *
 * <|begin_of_text|><|start_header_id|>system<|end_header_id|>\n\n{system_prompt}<|eot_id|>
 * <|start_header_id|>user<|end_header_id|>\n\n{user_message}<|eot_id|>
 * <|start_header_id|>assistant<|end_header_id|>\n\n
 *
 * (sem quebras de linha entre os blocos). Com histórico, cada turno anterior entra no
 * mesmo formato, terminando em <|eot_id|>, antes da mensagem atual.
 */
object Llama3Prompt {

    private const val BEGIN_OF_TEXT = "<|begin_of_text|>"
    private const val EOT = "<|eot_id|>"

    private fun header(role: String): String = "<|start_header_id|>$role<|end_header_id|>\n\n"

    fun build(systemPrompt: String, history: List<ChatTurn>, userMessage: String): String =
        buildString {
            append(BEGIN_OF_TEXT)

            append(header("system"))
            append(sanitize(systemPrompt))
            append(EOT)

            for (turn in history) {
                append(header(if (turn.role == ChatRole.USER) "user" else "assistant"))
                append(sanitize(turn.text))
                append(EOT)
            }

            append(header("user"))
            append(sanitize(userMessage))
            append(EOT)

            append(header("assistant"))
        }

    /**
     * O llama.cpp interpreta "<|...|>" como token especial. Textos vindos do usuário ou do
     * próprio modelo nunca podem injetar tokens de controle, então quebramos a sequência.
     */
    private fun sanitize(text: String): String = text.trim().replace("<|", "< |")
}
