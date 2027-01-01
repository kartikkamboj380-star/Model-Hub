package com.modelhub.app.core.prompts

/**
 * The prompt helper (brief §7.4): one central, translatable file of task
 * templates. Each template lists its fields in fill order and builds the
 * final prompt ("This is what will be sent"). Blank optional fields are
 * skipped; every builder ends with clear output instructions so small models
 * stay on task.
 */
enum class PromptTemplateId {
    WRITE_MESSAGE,
    EXPLAIN,
    SUMMARIZE,
    TRANSLATE,
    QUIZ,
    IDEAS,
    CODE_HELP,
    PLAN,
}

data class PromptField(
    val key: String,
    val label: String,
    val hint: String,
    val optional: Boolean = false,
)

data class PromptTemplate(
    val id: PromptTemplateId,
    val title: String,
    val fields: List<PromptField>,
    val build: (Map<String, String>) -> String,
)

object PromptTemplates {

    private fun v(values: Map<String, String>, key: String): String =
        values[key]?.trim().orEmpty()

    val all: List<PromptTemplate> = listOf(
        PromptTemplate(
            id = PromptTemplateId.WRITE_MESSAGE,
            title = "Write a message",
            fields = listOf(
                PromptField("to", "To", "Who is it for?"),
                PromptField("points", "What should it say", "One point per line"),
                PromptField("tone", "Tone", "friendly, formal, short…"),
            ),
            build = { values ->
                val tone = v(values, "tone").ifBlank { "friendly" }
                "Write a $tone message to ${v(values, "to")}. It should say: ${v(values, "points")}. " +
                    "Return only the message."
            },
        ),
        PromptTemplate(
            id = PromptTemplateId.EXPLAIN,
            title = "Explain something",
            fields = listOf(
                PromptField("topic", "Topic", "What should be explained?"),
                PromptField("level", "My level", "e.g. a beginner, a student, a professional"),
            ),
            build = { values ->
                "Explain ${v(values, "topic")} to someone who is ${v(values, "level")}. " +
                    "Use simple words and one everyday example. Say if you are not sure."
            },
        ),
        PromptTemplate(
            id = PromptTemplateId.SUMMARIZE,
            title = "Summarize",
            fields = listOf(
                PromptField("text", "Text", "Paste the text"),
                PromptField("length", "Length", "one sentence, a short paragraph…"),
            ),
            build = { values ->
                "Summarize the text below in ${v(values, "length").ifBlank { "a short paragraph" }}. " +
                    "Use only what the text says. Text: ${v(values, "text")}"
            },
        ),
        PromptTemplate(
            id = PromptTemplateId.TRANSLATE,
            title = "Translate",
            fields = listOf(
                PromptField("text", "Text", "Paste the text"),
                PromptField("language", "Language", "Translate into…"),
            ),
            build = { values ->
                "Translate the text below into ${v(values, "language")}. Keep the meaning and tone. " +
                    "Return only the translation. Text: ${v(values, "text")}"
            },
        ),
        PromptTemplate(
            id = PromptTemplateId.QUIZ,
            title = "Quiz me",
            fields = listOf(
                PromptField("topic", "Topic", "What should the quiz be about?"),
                PromptField("count", "Questions", "e.g. 5"),
            ),
            build = { values ->
                "Quiz me on ${v(values, "topic")} with ${v(values, "count").ifBlank { "5" }} questions. " +
                    "Ask one at a time and wait for my answer. Then say whether I was right and why."
            },
        ),
        PromptTemplate(
            id = PromptTemplateId.IDEAS,
            title = "Ideas",
            fields = listOf(
                PromptField("subject", "Subject", "What do you need ideas for?"),
                PromptField("count", "How many", "e.g. 5"),
            ),
            build = { values ->
                "Give me ${v(values, "count").ifBlank { "5" }} different, practical ideas for ${v(values, "subject")}. " +
                    "One line each."
            },
        ),
        PromptTemplate(
            id = PromptTemplateId.CODE_HELP,
            title = "Code help",
            fields = listOf(
                PromptField("language", "Language", "e.g. Kotlin, Python"),
                PromptField("goal", "Goal", "What should the code do?"),
                PromptField("code", "Code", "Paste the code (optional)", optional = true),
            ),
            build = { values ->
                val code = v(values, "code")
                "Help with this ${v(values, "language")} code. Goal: ${v(values, "goal")}. " +
                    "Explain the problem, then show the corrected code." +
                    if (code.isBlank()) "" else " Code: $code"
            },
        ),
        PromptTemplate(
            id = PromptTemplateId.PLAN,
            title = "Plan",
            fields = listOf(
                PromptField("goal", "Goal", "What do you want to achieve?"),
                PromptField("deadline", "Deadline", "e.g. this weekend", optional = true),
                PromptField("limits", "Limits", "time, budget, tools…", optional = true),
            ),
            build = { values ->
                val deadline = v(values, "deadline")
                val limits = v(values, "limits")
                "Make a step-by-step plan for ${v(values, "goal")}." +
                    (if (deadline.isBlank()) "" else " Deadline: $deadline.") +
                    (if (limits.isBlank()) "" else " Limits: $limits.") +
                    " Keep each step short."
            },
        ),
    )

    fun byId(id: PromptTemplateId): PromptTemplate = all.first { it.id == id }

    /** Builds the prompt; throws IllegalArgumentException when a required field is blank. */
    fun build(id: PromptTemplateId, values: Map<String, String>): String {
        val template = byId(id)
        template.fields.filter { !it.optional }.forEach { field ->
            require(v(values, field.key).isNotBlank()) { "${field.label} is required." }
        }
        return template.build(values)
    }
}
