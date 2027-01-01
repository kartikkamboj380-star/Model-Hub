package com.modelhub.app.core

import com.modelhub.app.core.gguf.GgufParser
import com.modelhub.app.core.tokenizer.ChatTemplate
import com.modelhub.app.core.tokenizer.ChatTemplates
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ChatTemplateTest {

    private fun render(
        template: String,
        messages: List<Map<String, String>>,
        addGenerationPrompt: Boolean = true,
        bos: String? = null,
        eos: String? = null,
    ): String = ChatTemplate.render(template, messages, addGenerationPrompt, bos, eos)

    @Test
    fun rendersSimpleChatmlPreset() {
        val out = render(
            ChatTemplates.CHATML,
            listOf(mapOf("role" to "user", "content" to "Hi")),
        )
        assertEquals("<|im_start|>user\nHi<|im_end|>\n<|im_start|>assistant\n", out)
    }

    @Test
    fun rendersLlama3Preset() {
        val out = render(
            ChatTemplates.LLAMA3,
            listOf(mapOf("role" to "user", "content" to "Hi")),
        )
        assertEquals(
            "<|begin_of_text|><|start_header_id|>user<|end_header_id|>\n\nHi<|eot_id|>" +
                "<|start_header_id|>assistant<|end_header_id|>\n\n",
            out,
        )
    }

    @Test
    fun rendersMistralPresetWithStripMethod() {
        val out = render(
            ChatTemplates.MISTRAL,
            listOf(
                mapOf("role" to "user", "content" to "Hi"),
                mapOf("role" to "assistant", "content" to " Yo "),
            ),
            addGenerationPrompt = false,
            bos = "<s>",
            eos = "</s>",
        )
        assertEquals("<s>[INST] Hi [/INST] Yo </s>", out)
    }

    @Test
    fun rendersRealQwen25TemplateFromApi() {
        // Verbatim Qwen2.5-0.5B-Instruct-GGUF chat template (from the HF API),
        // with tools undefined: exercises nested if/elif, loop.first,
        // messages[0]['role'] indexing and string concatenation.
        val template = QWEN_TEMPLATE
        val out = render(
            template,
            listOf(
                mapOf("role" to "system", "content" to "You are helpful."),
                mapOf("role" to "user", "content" to "Hello"),
            ),
        )
        assertEquals(
            "<|im_start|>system\nYou are helpful.<|im_end|>\n" +
                "<|im_start|>user\nHello<|im_end|>\n" +
                "<|im_start|>assistant\n\n",
            out,
        )
    }

    @Test
    fun rendersQwenTemplateWithoutSystemMessage() {
        val out = render(
            QWEN_TEMPLATE,
            listOf(mapOf("role" to "user", "content" to "Hello")),
        )
        assertEquals(
            "<|im_start|>system\nYou are Qwen, created by Alibaba Cloud. You are a helpful assistant.<|im_end|>\n" +
                "<|im_start|>user\nHello<|im_end|>\n" +
                "<|im_start|>assistant\n\n",
            out,
        )
    }

    @Test
    fun rendersMultiTurnHistory() {
        val out = render(
            QWEN_TEMPLATE,
            listOf(
                mapOf("role" to "user", "content" to "Hi"),
                mapOf("role" to "assistant", "content" to "Hello!"),
                mapOf("role" to "user", "content" to "How are you?"),
            ),
        )
        assertEquals(
            "<|im_start|>system\nYou are Qwen, created by Alibaba Cloud. You are a helpful assistant.<|im_end|>\n" +
                "<|im_start|>user\nHi<|im_end|>\n" +
                "<|im_start|>assistant\nHello!<|im_end|>\n" +
                "<|im_start|>user\nHow are you?<|im_end|>\n" +
                "<|im_start|>assistant\n\n",
            out,
        )
    }

    @Test
    fun honoursWhitespaceControl() {
        val out = ChatTemplate.render("a  \n  {{- 'b' -}}  \n  c", emptyMap())
        assertEquals("abc", out)
        val out2 = ChatTemplate.render("x\n{%- if true %}\ny\n{%- endif %}\nz", emptyMap())
        assertEquals("x\ny\nz", out2)
    }

    @Test
    fun undefinedVariablesAreLenient() {
        val out = ChatTemplate.render(
            "{% if tools %}T{% else %}F{% endif %}{{ missing.deep.value }}",
            emptyMap(),
        )
        assertEquals("F", out)
    }

    @Test
    fun setAndLoopVariablesWork() {
        val out = render(
            "{% set ms = messages %}{% for m in ms %}{{ loop.index }}:{{ m.role }};{% endfor %}",
            listOf(
                mapOf("role" to "user", "content" to "a"),
                mapOf("role" to "assistant", "content" to "b"),
            ),
            addGenerationPrompt = false,
        )
        assertEquals("1:user;2:assistant;", out)
    }

    @Test
    fun fixtureTemplateRenders() {
        val bytes = javaClass.getResourceAsStream("/fixtures/tiny-qwen2-bpe-quants.gguf")!!.readBytes()
        val file = GgufParser.parse(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
        val template = file.metadata["tokenizer.chat_template"]!!.asString()
        val out = render(template, listOf(mapOf("role" to "user", "content" to "hello model")))
        assertEquals("<|im_start|>user\nhello model<|im_end|>\n<|im_start|>assistant\n", out)
    }

    @Test
    fun unsupportedSyntaxThrowsForFallback() {
        assertThrows(com.modelhub.app.core.tokenizer.ChatTemplateException::class.java) {
            ChatTemplate.render("{% macro foo() %}x{% endmacro %}", emptyMap())
        }
        assertThrows(com.modelhub.app.core.tokenizer.ChatTemplateException::class.java) {
            ChatTemplate.render("{{ x | nosuchfilter }}", mapOf("x" to "a"))
        }
        assertTrue(true)
    }

    private companion object {
        // Qwen2.5 chat template exactly as served in GGUF metadata (tools branch included).
        const val QWEN_TEMPLATE: String =
            "{%- if tools %}\n" +
                "    {{- '<|im_start|>system\\n' }}\n" +
                "    {%- if messages[0]['role'] == 'system' %}\n" +
                "        {{- messages[0]['content'] }}\n" +
                "    {%- else %}\n" +
                "        {{- 'You are Qwen, created by Alibaba Cloud. You are a helpful assistant.' }}\n" +
                "    {%- endif %}\n" +
                "    {{- \"\\n\\n# Tools\\n\\nYou may call one or more functions to assist with the user query.\\n\\nYou are provided with function signatures within  XML tags:\\n\" }}\n" +
                "    {%- for tool in tools %}\n" +
                "        {{- \"\\n\" }}\n" +
                "        {{- tool | tojson }}\n" +
                "    {%- endfor %}\n" +
                "    {{- \"\\n\\n\\nFor each function call, return a json object with function name and arguments within  XML tags:\\n\\n{{\\\"name\\\": , \\\"arguments\\\": }}\\n<|im_end|>\\n\" }}\n" +
                "{%- else %}\n" +
                "    {%- if messages[0]['role'] == 'system' %}\n" +
                "        {{- '<|im_start|>system\\n' + messages[0]['content'] + '<|im_end|>\\n' }}\n" +
                "    {%- else %}\n" +
                "        {{- '<|im_start|>system\\nYou are Qwen, created by Alibaba Cloud. You are a helpful assistant.<|im_end|>\\n' }}\n" +
                "    {%- endif %}\n" +
                "{%- endif %}\n" +
                "{%- for message in messages %}\n" +
                "    {%- if (message.role == \"user\") or (message.role == \"system\" and not loop.first) or (message.role == \"assistant\" and not message.tool_calls) %}\n" +
                "        {{- '<|im_start|>' + message.role + '\\n' + message.content + '<|im_end|>' + '\\n' }}\n" +
                "    {%- elif message.role == \"assistant\" %}\n" +
                "        {{- '<|im_start|>' + message.role }}\n" +
                "        {%- if message.content %}\n" +
                "            {{- '\\n' + message.content }}\n" +
                "        {%- endif %}\n" +
                "        {%- for tool_call in message.tool_calls %}\n" +
                "            {%- if tool_call.function is defined %}\n" +
                "                {%- set tool_call = tool_call.function %}\n" +
                "            {%- endif %}\n" +
                "            {{- '\\n\\n{\"name\": \"' }}\n" +
                "            {{- tool_call.name }}\n" +
                "            {{- '\", \"arguments\": ' }}\n" +
                "            {{- tool_call.arguments | tojson }}\n" +
                "            {{- '}\\n' }}\n" +
                "        {%- endfor %}\n" +
                "        {{- '<|im_end|>\\n' }}\n" +
                "    {%- elif message.role == \"tool\" %}\n" +
                "        {%- if (loop.index0 == 0) or (messages[loop.index0 - 1].role != \"tool\") %}\n" +
                "            {{- '<|im_start|>user' }}\n" +
                "        {%- endif %}\n" +
                "        {{- '\\n\\n' }}\n" +
                "        {{- message.content }}\n" +
                "        {{- '\\n' }}\n" +
                "        {%- if loop.last or (messages[loop.index0 + 1].role != \"tool\") %}\n" +
                "            {{- '<|im_end|>\\n' }}\n" +
                "        {%- endif %}\n" +
                "    {%- endif %}\n" +
                "{%- endfor %}\n" +
                "{%- if add_generation_prompt %}\n" +
                "    {{- '<|im_start|>assistant\\n' }}\n" +
                "{%- endif %}\n"
    }
}
